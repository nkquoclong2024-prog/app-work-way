import { generateKeyPairSync, verify } from "node:crypto";
import http2 from "node:http2";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { createStaticStaffBearerVerifier } from "@wordway/server-auth";
import {
  ApnsPushDispatcher,
  CompositePushDispatcher,
  ExternalSafetyModerationProvider,
  FcmPushDispatcher,
  MomentsService,
  NoopPushDispatcher,
  createDefaultAutomatedModerator,
  createLayeredAutomatedModerator,
  createMomentsHttpServer,
} from "../src/index.js";
import type {
  AuthSessionResponse,
  DiscoverBatchResponse,
  FriendInviteResponse,
  MediaUploadResponse,
  ModerationCaseListResponse,
  MomentSummary,
} from "../src/index.js";

const SAMPLE_SHA = "d".repeat(64);
const MOD_TOKEN = "mod-slice3-secret-token";

describe("Slice 3: Pluggable automated safety/NSFW moderation hook layered with Vietnamese/multilingual rules", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  async function mountServer(service: MomentsService): Promise<string> {
    const server = createMomentsHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    return `http://127.0.0.1:${addr.port}/api/moments/v1`;
  }

  async function registerAndUpload(baseUrl: string, token: string, name: string) {
    const session = (await (
      await fetch(`${baseUrl}/accounts`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          auth_provider: "EMAIL_OTP",
          provider_token: token,
          display_name: name,
          date_of_birth: "2000-02-02",
          age_attested_16_plus: true,
        }),
      })
    ).json()) as AuthSessionResponse;

    await fetch(`${baseUrl}/settings/discover`, {
      method: "PUT",
      headers: {
        authorization: `Bearer ${session.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({ discover_enabled: true }),
    });

    const upload = (await (
      await fetch(`${baseUrl}/media/uploads`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${session.access_token}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({
          content_type: "image/webp",
          width_px: 1080,
          height_px: 1080,
          is_square: true,
          byte_size: 40000,
          sha256: SAMPLE_SHA,
          exif_stripped: true,
          face_plate_blur_applied: true,
        }),
      })
    ).json()) as MediaUploadResponse;

    return { session, upload };
  }

  it("blocks Vietnamese scam/NSFW text locally before calling external API, and calls OpenAI Moderation API for clean text+photo", async () => {
    const externalCalls: Array<{ url: string; auth: string | null; body: unknown }> = [];
    let flagExternal = false;

    const externalProvider = new ExternalSafetyModerationProvider({
      apiUrl: "https://api.openai.com/v1/moderations",
      apiKey: "sk-test-moderation-key",
      model: "omni-moderation-latest",
      timeoutMs: 1000,
      fetchImpl: async (input, init) => {
        const headers = new Headers(init?.headers);
        externalCalls.push({
          url: String(input),
          auth: headers.get("authorization"),
          body: JSON.parse(String(init?.body ?? "{}")),
        });
        return new Response(
          JSON.stringify({
            id: "modr-123",
            model: "omni-moderation-latest",
            results: [{ flagged: flagExternal, categories: { sexual: flagExternal } }],
          }),
          { status: 200, headers: { "content-type": "application/json" } },
        );
      },
    });

    const layered = createLayeredAutomatedModerator(
      createDefaultAutomatedModerator(),
      externalProvider,
    );

    const service = new MomentsService({
      automatedModerator: layered,
      moderatorAuthVerifier: createStaticStaffBearerVerifier({
        [MOD_TOKEN]: { subject: "mod@wordway.app", role: "MODERATOR" },
      }),
    });
    const baseUrl = await mountServer(service);
    const uploadPhoto = async (accessToken: string): Promise<MediaUploadResponse> =>
      (await (
        await fetch(`${baseUrl}/media/uploads`, {
          method: "POST",
          headers: {
            authorization: `Bearer ${accessToken}`,
            "content-type": "application/json",
          },
          body: JSON.stringify({
            content_type: "image/webp",
            width_px: 1080,
            height_px: 1080,
            is_square: true,
            byte_size: 40000,
            sha256: SAMPLE_SHA,
            exif_stripped: true,
            face_plate_blur_applied: true,
          }),
        })
      ).json()) as MediaUploadResponse;

    const { session, upload: spamUpload } = await registerAndUpload(baseUrl, "lan-mod-1", "Lan");
    const upload = await uploadPhoto(session.access_token);
    const flaggedUpload = await uploadPhoto(session.access_token);

    // 1. Vietnamese scam phrase blocked locally -> 0 external API calls
    const vnSpamRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${session.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "PUBLIC",
        card_origin: "AI",
        is_learner_edited: false,
        term: "bonus",
        sense: "cá độ kiếm tiền nhanh",
        part_of_speech: "noun",
        phonetic: "/ˈbəʊnəs/",
        topic: "finance",
        difficulty: "A1",
        target_language: "en",
        native_language: "vi",
        media_key: spamUpload.media_key,
      }),
    });
    expect(vnSpamRes.status).toBe(201);
    const vnSpam = (await vnSpamRes.json()) as MomentSummary;
    expect(vnSpam.moderation_status).toBe("REJECTED");
    expect(externalCalls).toHaveLength(0);

    // 2. Clean vocabulary card passes local rules -> calls OpenAI Moderation API with bearer auth & photo URL -> APPROVED
    const cleanRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${session.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "PUBLIC",
        card_origin: "AI",
        is_learner_edited: false,
        term: "croissant",
        sense: "bánh sừng bò",
        part_of_speech: "noun",
        phonetic: "/kʁwa.sɑ̃/",
        topic: "bakery",
        difficulty: "A1",
        target_language: "fr",
        native_language: "vi",
        media_key: upload.media_key,
      }),
    });
    expect(cleanRes.status).toBe(201);
    const cleanMoment = (await cleanRes.json()) as MomentSummary;
    expect(cleanMoment.moderation_status).toBe("APPROVED");
    expect(externalCalls).toHaveLength(1);
    expect(externalCalls[0]?.auth).toBe("Bearer sk-test-moderation-key");
    expect(JSON.stringify(externalCalls[0]?.body)).toContain("croissant");
    expect(JSON.stringify(externalCalls[0]?.body)).toContain(upload.media_key);

    // 3. External API flags NSFW photo -> REJECTED with generalized learner-safe reason
    flagExternal = true;
    const flaggedRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${session.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "PUBLIC",
        card_origin: "AI",
        is_learner_edited: false,
        term: "umbrella",
        sense: "cái ô",
        part_of_speech: "noun",
        phonetic: "/ʌmˈbrel.ə/",
        topic: "weather",
        difficulty: "A1",
        target_language: "en",
        native_language: "vi",
        media_key: flaggedUpload.media_key,
      }),
    });
    expect(flaggedRes.status).toBe(201);
    const flagged = (await flaggedRes.json()) as MomentSummary;
    expect(flagged.moderation_status).toBe("REJECTED");
    expect(flagged.rejection_reason).toBe(
      "Content does not meet Wordway community learning guidelines.",
    );
  });

  it("falls back conservatively to REVIEW_REQUIRED (PENDING + open ModerationCase, hidden from Discover) on external API timeout or HTTP 503", async () => {
    let behavior: "timeout" | "error503" = "timeout";

    const externalProvider = new ExternalSafetyModerationProvider({
      apiUrl: "https://safety.wordway.internal/webhook/moderate",
      apiKey: "whsec-internal-key",
      timeoutMs: 30,
      fetchImpl: async (_input, init) => {
        if (behavior === "timeout") {
          return new Promise<Response>((_resolve, reject) => {
            init?.signal?.addEventListener("abort", () => {
              reject(new DOMException("The operation was aborted", "AbortError"));
            });
          });
        }
        return new Response("service unavailable", { status: 503 });
      },
    });

    const service = new MomentsService({
      automatedModerator: createLayeredAutomatedModerator(
        createDefaultAutomatedModerator(),
        externalProvider,
      ),
      moderatorAuthVerifier: createStaticStaffBearerVerifier({
        [MOD_TOKEN]: { subject: "mod@wordway.app", role: "MODERATOR" },
      }),
    });
    const baseUrl = await mountServer(service);
    const { session, upload } = await registerAndUpload(baseUrl, "lan-mod-fallback", "Lan");
    const { session: viewer } = await registerAndUpload(baseUrl, "minh-mod-viewer", "Minh");

    // 1. Timeout -> conservative REVIEW_REQUIRED -> PENDING + open moderation case, hidden from Discover
    const timeoutRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${session.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "PUBLIC",
        card_origin: "AI",
        is_learner_edited: false,
        term: "lantern",
        sense: "đèn lồng",
        part_of_speech: "noun",
        phonetic: "/ˈlæn.tən/",
        topic: "culture",
        difficulty: "A2",
        target_language: "en",
        native_language: "vi",
        media_key: upload.media_key,
      }),
    });
    expect(timeoutRes.status).toBe(201);
    const pendingByTimeout = (await timeoutRes.json()) as MomentSummary;
    expect(pendingByTimeout.moderation_status).toBe("PENDING");

    // 2. Upstream 503 -> conservative REVIEW_REQUIRED -> PENDING + open moderation case
    behavior = "error503";
    const errUpload = (await (
      await fetch(`${baseUrl}/media/uploads`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${session.access_token}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({
          content_type: "image/webp",
          width_px: 1080,
          height_px: 1080,
          is_square: true,
          byte_size: 40000,
          sha256: SAMPLE_SHA,
          exif_stripped: true,
          face_plate_blur_applied: true,
        }),
      })
    ).json()) as MediaUploadResponse;
    const errRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${session.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "PUBLIC",
        card_origin: "AI",
        is_learner_edited: false,
        term: "teacup",
        sense: "chén trà",
        part_of_speech: "noun",
        phonetic: "/ˈtiː.kʌp/",
        topic: "dining",
        difficulty: "A1",
        target_language: "en",
        native_language: "vi",
        media_key: errUpload.media_key,
      }),
    });
    expect(errRes.status).toBe(201);
    const pendingBy503 = (await errRes.json()) as MomentSummary;
    expect(pendingBy503.moderation_status).toBe("PENDING");

    // Neither PENDING moment appears in Discover (AC-08.3)
    const discover = (await (
      await fetch(`${baseUrl}/discover?targetLanguage=en&limit=50`, {
        headers: { authorization: `Bearer ${viewer.access_token}` },
      })
    ).json()) as DiscoverBatchResponse;
    expect(discover.items.some((i) => i.moment_id === pendingByTimeout.moment_id)).toBe(false);
    expect(discover.items.some((i) => i.moment_id === pendingBy503.moment_id)).toBe(false);

    // Both entered the MODERATOR review queue
    const cases = (await (
      await fetch(`${baseUrl}/admin/moderation-cases?status=OPEN`, {
        headers: { authorization: `Bearer ${MOD_TOKEN}` },
      })
    ).json()) as ModerationCaseListResponse;
    expect(cases.items.map((c) => c.moment_id)).toEqual(
      expect.arrayContaining([pendingByTimeout.moment_id, pendingBy503.moment_id]),
    );
  });
});

describe("Slice 4: Real FCM HTTP v1 & APNs ES256 PushDispatcher wired to DirectMoments", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  async function mountServer(service: MomentsService): Promise<string> {
    const server = createMomentsHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    return `http://127.0.0.1:${addr.port}/api/moments/v1`;
  }

  it("FcmPushDispatcher exchanges service account RS256 JWT for OAuth token and posts FCM HTTP v1 widget refresh messages", async () => {
    const now = new Date("2026-12-05T14:00:00.000Z");
    const rsa = generateKeyPairSync("rsa", { modulusLength: 2048 });
    const privateKeyPem = rsa.privateKey.export({ format: "pem", type: "pkcs8" }).toString();
    const serviceAccountJson = JSON.stringify({
      project_id: "wordway-prod-42",
      client_email: "fcm-sender@wordway-prod-42.iam.gserviceaccount.com",
      private_key: privateKeyPem,
      token_uri: "https://oauth2.googleapis.com/token",
    });

    const fcmRequests: Array<{ url: string; auth: string | null; body: Record<string, unknown> }> =
      [];
    let oauthExchanges = 0;

    const fcm = new FcmPushDispatcher({
      serviceAccountJson,
      clock: () => now,
      fetchImpl: async (input, init) => {
        const url = String(input);
        if (url === "https://oauth2.googleapis.com/token") {
          oauthExchanges += 1;
          const params = new URLSearchParams(String(init?.body ?? ""));
          const assertion = params.get("assertion") ?? "";
          const parts = assertion.split(".");
          expect(parts).toHaveLength(3);
          const signingInput = `${parts[0]}.${parts[1]}`;
          const signature = Buffer.from(parts[2] ?? "", "base64url");
          expect(verify("RSA-SHA256", Buffer.from(signingInput, "utf8"), rsa.publicKey, signature)).toBe(
            true,
          );
          const claims = JSON.parse(Buffer.from(parts[1] ?? "", "base64url").toString("utf8")) as {
            iss: string;
            scope: string;
          };
          expect(claims.iss).toBe("fcm-sender@wordway-prod-42.iam.gserviceaccount.com");
          expect(claims.scope).toBe("https://www.googleapis.com/auth/firebase.messaging");
          return new Response(JSON.stringify({ access_token: "ya29.fcm-live-oauth-token", expires_in: 3600 }), {
            status: 200,
            headers: { "content-type": "application/json" },
          });
        }
        const headers = new Headers(init?.headers);
        fcmRequests.push({
          url,
          auth: headers.get("authorization"),
          body: JSON.parse(String(init?.body ?? "{}")) as Record<string, unknown>,
        });
        return new Response(JSON.stringify({ name: "projects/wordway-prod-42/messages/1" }), {
          status: 200,
        });
      },
    });

    const res = await fcm.sendDirectMomentPush(
      [
        {
          accountId: "acc-android-1",
          platform: "ANDROID_FCM",
          token: "fcm-device-token-0123456789abcdef",
        },
      ],
      {
        momentId: "mom-1",
        senderDisplayName: "Lan",
        term: "pho",
        targetLanguage: "en",
        widgetRefresh: true,
        createdAtUtc: now.toISOString(),
      },
    );

    expect(res).toMatchObject({ attempted: 1, delivered: 1, failed: 0, skipped: 0 });
    expect(oauthExchanges).toBe(1);
    expect(fcmRequests).toHaveLength(1);
    expect(fcmRequests[0]?.url).toBe(
      "https://fcm.googleapis.com/v1/projects/wordway-prod-42/messages:send",
    );
    expect(fcmRequests[0]?.auth).toBe("Bearer ya29.fcm-live-oauth-token");
    const msg = fcmRequests[0]?.body["message"] as {
      token: string;
      data: Record<string, string>;
    };
    expect(msg.token).toBe("fcm-device-token-0123456789abcdef");
    expect(msg.data["widget_refresh"]).toBe("true");
    expect(msg.data["moment_id"]).toBe("mom-1");
  });

  it("ApnsPushDispatcher signs verifiable ES256 (IEEE P1363) JWTs and posts APNs widget refresh payloads", async () => {
    const now = new Date("2026-12-05T14:00:00.000Z");
    const ec = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const privateKeyPem = ec.privateKey.export({ format: "pem", type: "pkcs8" }).toString();

    const apnsCalls: Array<{
      url: string;
      headers: Record<string, string>;
      body: Record<string, unknown>;
    }> = [];

    const apns = new ApnsPushDispatcher({
      keyId: "APNSKEY99",
      teamId: "TEAMID1234",
      privateKeyPem: privateKeyPem.replace(/\n/g, "\\n"),
      bundleId: "com.wordway.app",
      useSandbox: true,
      clock: () => now,
      fetchImpl: async (input, init) => {
        const headers: Record<string, string> = {};
        new Headers(init?.headers).forEach((v, k) => {
          headers[k.toLowerCase()] = v;
        });
        apnsCalls.push({
          url: String(input),
          headers,
          body: JSON.parse(String(init?.body ?? "{}")) as Record<string, unknown>,
        });
        return new Response(null, { status: 200 });
      },
    });

    const result = await apns.sendDirectMomentPush(
      [
        {
          accountId: "acc-ios-1",
          platform: "IOS_APNS",
          token: "apns-device-token-abcdef0123456789",
        },
      ],
      {
        momentId: "mom-2",
        senderDisplayName: "Minh",
        term: "bánh mì",
        targetLanguage: "fr",
        widgetRefresh: true,
        createdAtUtc: now.toISOString(),
      },
    );

    expect(result).toMatchObject({ attempted: 1, delivered: 1, failed: 0, skipped: 0 });
    expect(apnsCalls).toHaveLength(1);
    const call = apnsCalls[0];
    expect(call?.url).toBe(
      "https://api.sandbox.push.apple.com/3/device/apns-device-token-abcdef0123456789",
    );
    expect(call?.headers["apns-topic"]).toBe("com.wordway.app");
    expect(call?.headers["apns-push-type"]).toBe("alert");

    const authHeader = call?.headers["authorization"] ?? "";
    expect(authHeader.startsWith("bearer ")).toBe(true);
    const jwt = authHeader.slice("bearer ".length);
    const parts = jwt.split(".");
    expect(parts).toHaveLength(3);
    const headerObj = JSON.parse(Buffer.from(parts[0] ?? "", "base64url").toString("utf8")) as {
      alg: string;
      kid: string;
    };
    const payloadObj = JSON.parse(Buffer.from(parts[1] ?? "", "base64url").toString("utf8")) as {
      iss: string;
      iat: number;
    };
    expect(headerObj).toEqual({ alg: "ES256", kid: "APNSKEY99" });
    expect(payloadObj).toEqual({ iss: "TEAMID1234", iat: Math.floor(now.getTime() / 1000) });

    const sigBytes = Buffer.from(parts[2] ?? "", "base64url");
    expect(sigBytes.length).toBe(64); // RFC 7518 IEEE P1363 raw r||s for ES256
    const validSig = verify(
      "sha256",
      Buffer.from(`${parts[0]}.${parts[1]}`, "utf8"),
      { key: ec.publicKey, dsaEncoding: "ieee-p1363" },
      sigBytes,
    );
    expect(validSig).toBe(true);

    const noopLogs: string[] = [];
    const noop = new NoopPushDispatcher({ logger: (m) => noopLogs.push(m) });
    const noopRes = await noop.sendDirectMomentPush(
      [{ accountId: "acc-1", platform: "ANDROID_FCM", token: "secret-device-token-999999" }],
      {
        momentId: "mom-3",
        senderDisplayName: "Lan",
        term: "tea",
        targetLanguage: "en",
        widgetRefresh: true,
        createdAtUtc: now.toISOString(),
      },
    );
    expect(noopRes).toMatchObject({ attempted: 0, delivered: 0, failed: 0, skipped: 1 });
    expect(noopLogs[0]).not.toContain("secret-device-token-999999");
  });

  it("end-to-end HTTP DirectMoment routes ANDROID_FCM -> FCM and IOS_APNS -> APNs without exposing sender private data, and skips push for PublicMoments", async () => {
    const now = new Date("2026-12-05T15:00:00.000Z");
    const ec = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const apnsPem = ec.privateKey.export({ format: "pem", type: "pkcs8" }).toString();

    const fcmPayloads: string[] = [];
    const apnsPayloads: string[] = [];

    const composite = new CompositePushDispatcher({
      fcm: new FcmPushDispatcher({
        projectId: "wordway-live",
        accessToken: "ya29.static-test-token",
        fetchImpl: async (_url, init) => {
          fcmPayloads.push(String(init?.body ?? ""));
          return new Response(JSON.stringify({ name: "msg/1" }), { status: 200 });
        },
      }),
      apns: new ApnsPushDispatcher({
        keyId: "KEY1234567",
        teamId: "TEAM999999",
        privateKeyPem: apnsPem,
        bundleId: "com.wordway.app",
        clock: () => now,
        fetchImpl: async (_url, init) => {
          apnsPayloads.push(String(init?.body ?? ""));
          return new Response(null, { status: 200 });
        },
      }),
    });

    const service = new MomentsService({
      pushDispatcher: composite,
      clock: () => now,
    });
    const baseUrl = await mountServer(service);

    const register = async (token: string, name: string, dob: string) =>
      (await (
        await fetch(`${baseUrl}/accounts`, {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({
            auth_provider: "EMAIL_OTP",
            provider_token: token,
            display_name: name,
            date_of_birth: dob,
            age_attested_16_plus: true,
          }),
        })
      ).json()) as AuthSessionResponse;

    const lan = await register("lan-private-email@wordway.app", "Lan", "1998-07-19");
    const minh = await register("minh-android", "Minh", "2000-01-01");
    const hoa = await register("hoa-ios", "Hoa", "2001-01-01");

    // Connect Lan <-> Minh and Lan <-> Hoa
    for (const friend of [minh, hoa]) {
      const inv = (await (
        await fetch(`${baseUrl}/friends/invites`, {
          method: "POST",
          headers: { authorization: `Bearer ${lan.access_token}` },
        })
      ).json()) as FriendInviteResponse;
      expect(
        (
          await fetch(`${baseUrl}/friends/invites/${inv.invite_code}/accept`, {
            method: "POST",
            headers: { authorization: `Bearer ${friend.access_token}` },
          })
        ).status,
      ).toBe(200);
    }

    // Minh registers ANDROID_FCM, Hoa registers IOS_APNS
    expect(
      (
        await fetch(`${baseUrl}/push-tokens`, {
          method: "POST",
          headers: {
            authorization: `Bearer ${minh.access_token}`,
            "content-type": "application/json",
          },
          body: JSON.stringify({
            platform: "ANDROID_FCM",
            token: "minh-fcm-token-0123456789abcdef",
          }),
        })
      ).status,
    ).toBe(201);
    expect(
      (
        await fetch(`${baseUrl}/push-tokens`, {
          method: "POST",
          headers: {
            authorization: `Bearer ${hoa.access_token}`,
            "content-type": "application/json",
          },
          body: JSON.stringify({
            platform: "IOS_APNS",
            token: "hoa-apns-token-0123456789abcdef",
          }),
        })
      ).status,
    ).toBe(201);

    const uploadLanPhoto = async (): Promise<MediaUploadResponse> =>
      (await (
        await fetch(`${baseUrl}/media/uploads`, {
          method: "POST",
          headers: {
            authorization: `Bearer ${lan.access_token}`,
            "content-type": "application/json",
          },
          body: JSON.stringify({
            content_type: "image/webp",
            width_px: 1080,
            height_px: 1080,
            is_square: true,
            byte_size: 40000,
            sha256: SAMPLE_SHA,
            exif_stripped: true,
            face_plate_blur_applied: true,
          }),
        })
      ).json()) as MediaUploadResponse;

    const pubUpload = await uploadLanPhoto();
    const directUpload = await uploadLanPhoto();
    const rejectedUpload = await uploadLanPhoto();

    // 1. PublicMoment must NOT trigger DirectMoment push notifications
    const pubRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${lan.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "PUBLIC",
        card_origin: "AI",
        is_learner_edited: false,
        term: "bookstore",
        sense: "hiệu sách",
        part_of_speech: "noun",
        phonetic: "/ˈbʊk.stɔːr/",
        topic: "city",
        difficulty: "A1",
        target_language: "en",
        native_language: "vi",
        media_key: pubUpload.media_key,
      }),
    });
    expect(pubRes.status).toBe(201);
    expect(fcmPayloads).toHaveLength(0);
    expect(apnsPayloads).toHaveLength(0);

    // 2. DirectMoment sent to Minh (FCM) + Hoa (APNs) dispatches to both platforms without leaking sender private data
    const directRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${lan.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "DIRECT",
        card_origin: "AI",
        is_learner_edited: false,
        term: "matcha",
        sense: "trà xanh Nhật",
        part_of_speech: "noun",
        phonetic: "/ˈmætʃə/",
        topic: "cafe",
        difficulty: "A1",
        target_language: "en",
        native_language: "vi",
        media_key: directUpload.media_key,
        recipient_account_ids: [minh.account.account_id, hoa.account.account_id],
      }),
    });
    expect(directRes.status).toBe(201);
    const directMoment = (await directRes.json()) as MomentSummary;

    expect(fcmPayloads).toHaveLength(1);
    expect(apnsPayloads).toHaveLength(1);

    for (const rawPayload of [...fcmPayloads, ...apnsPayloads]) {
      expect(rawPayload).toContain(directMoment.moment_id);
      expect(rawPayload).toContain("Lan");
      expect(rawPayload).toContain("matcha");
      // Strictly NO sender private data (account ID, email/provider token, DOB, access token)
      expect(rawPayload).not.toContain(lan.account.account_id);
      expect(rawPayload).not.toContain("lan-private-email@wordway.app");
      expect(rawPayload).not.toContain("1998-07-19");
      expect(rawPayload).not.toContain(lan.access_token);
    }

    // 3. REJECTED DirectMoment must NOT trigger push notifications
    const rejectedRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${lan.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "DIRECT",
        card_origin: "AI",
        is_learner_edited: false,
        term: "buy crypto",
        sense: "visit https://spam.example.com",
        part_of_speech: "phrase",
        phonetic: "/spæm/",
        topic: "spam",
        difficulty: "A1",
        target_language: "en",
        native_language: "vi",
        media_key: rejectedUpload.media_key,
        recipient_account_ids: [minh.account.account_id],
      }),
    });
    expect(rejectedRes.status).toBe(201);
    expect(((await rejectedRes.json()) as MomentSummary).moderation_status).toBe("REJECTED");
    expect(fcmPayloads).toHaveLength(1);
    expect(apnsPayloads).toHaveLength(1);
  });

  it("keeps POST /moments succeeding (201) even when downstream FCM/APNs returns HTTP 500", async () => {
    const failingPush = new CompositePushDispatcher({
      fcm: new FcmPushDispatcher({
        projectId: "wordway-live",
        accessToken: "ya29.test",
        fetchImpl: async () => new Response("fcm unavailable", { status: 500 }),
      }),
    });
    const service = new MomentsService({ pushDispatcher: failingPush });
    const baseUrl = await mountServer(service);

    const register = async (token: string, name: string) =>
      (await (
        await fetch(`${baseUrl}/accounts`, {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({
            auth_provider: "EMAIL_OTP",
            provider_token: token,
            display_name: name,
            date_of_birth: "2000-01-01",
            age_attested_16_plus: true,
          }),
        })
      ).json()) as AuthSessionResponse;

    const sender = await register("sender-resilient", "Sender");
    const friend = await register("friend-resilient", "Friend");
    const inv = (await (
      await fetch(`${baseUrl}/friends/invites`, {
        method: "POST",
        headers: { authorization: `Bearer ${sender.access_token}` },
      })
    ).json()) as FriendInviteResponse;
    await fetch(`${baseUrl}/friends/invites/${inv.invite_code}/accept`, {
      method: "POST",
      headers: { authorization: `Bearer ${friend.access_token}` },
    });
    await fetch(`${baseUrl}/push-tokens`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${friend.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        platform: "ANDROID_FCM",
        token: "friend-fcm-token-0123456789abcdef",
      }),
    });
    const upload = (await (
      await fetch(`${baseUrl}/media/uploads`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${sender.access_token}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({
          content_type: "image/webp",
          width_px: 512,
          height_px: 512,
          is_square: true,
          byte_size: 20480,
          sha256: SAMPLE_SHA,
          exif_stripped: true,
          face_plate_blur_applied: true,
        }),
      })
    ).json()) as MediaUploadResponse;

    const res = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${sender.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "DIRECT",
        card_origin: "AI",
        is_learner_edited: false,
        term: "coffee",
        sense: "cà phê",
        part_of_speech: "noun",
        phonetic: "/ˈkɒfi/",
        topic: "cafe",
        difficulty: "A1",
        target_language: "en",
        native_language: "vi",
        media_key: upload.media_key,
        recipient_account_ids: [friend.account.account_id],
      }),
    });
    expect(res.status).toBe(201);
  });

  it("ApnsPushDispatcher uses Node node:http2 as its default HTTP/2 transport when no custom transport/fetchImpl is passed", async () => {
    const now = new Date("2026-12-05T16:00:00.000Z");
    const ec = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const privateKeyPem = ec.privateKey.export({ format: "pem", type: "pkcs8" }).toString();

    const receivedH2: Array<{
      method: string | undefined;
      path: string | undefined;
      topic: string | undefined;
      auth: string | undefined;
      body: string;
    }> = [];

    const h2Server = http2.createServer((req, res) => {
      const chunks: Buffer[] = [];
      req.on("data", (chunk: Buffer) => chunks.push(chunk));
      req.on("end", () => {
        receivedH2.push({
          method: req.headers[":method"] as string | undefined,
          path: req.headers[":path"] as string | undefined,
          topic: req.headers["apns-topic"] as string | undefined,
          auth: req.headers["authorization"] as string | undefined,
          body: Buffer.concat(chunks).toString("utf8"),
        });
        const isGone = String(req.headers[":path"] ?? "").includes("expired-token");
        res.writeHead(isGone ? 410 : 200, { "content-type": "application/json" });
        res.end(isGone ? JSON.stringify({ reason: "Unregistered" }) : "");
      });
    });

    await new Promise<void>((resolve) => h2Server.listen(0, "127.0.0.1", resolve));
    const port = (h2Server.address() as AddressInfo).port;
    try {
      const apns = new ApnsPushDispatcher({
        keyId: "H2KEY12345",
        teamId: "H2TEAM1234",
        privateKeyPem,
        bundleId: "com.wordway.app",
        apiBaseUrl: `http://127.0.0.1:${port}`,
        clock: () => now,
      });

      const result = await apns.sendDirectMomentPush(
        [
          {
            accountId: "acc-ios-h2-1",
            platform: "IOS_APNS",
            token: "valid-h2-device-token-0123456789",
          },
          {
            accountId: "acc-ios-h2-2",
            platform: "IOS_APNS",
            token: "expired-token-0123456789abcdef",
          },
        ],
        {
          momentId: "mom-h2-1",
          senderDisplayName: "Lan",
          term: "phở",
          targetLanguage: "en",
          widgetRefresh: true,
          createdAtUtc: now.toISOString(),
        },
      );

      expect(result).toMatchObject({ attempted: 2, delivered: 1, failed: 1, skipped: 0 });
      expect(result.failures[0]?.statusCode).toBe(410);
      expect(receivedH2).toHaveLength(2);
      expect(receivedH2[0]?.method).toBe("POST");
      expect(receivedH2[0]?.path).toBe("/3/device/valid-h2-device-token-0123456789");
      expect(receivedH2[0]?.topic).toBe("com.wordway.app");
      expect(receivedH2[0]?.auth?.startsWith("bearer ")).toBe(true);
      expect(receivedH2[0]?.body).toContain("mom-h2-1");
    } finally {
      await new Promise<void>((resolve) => h2Server.close(() => resolve()));
    }
  });

  it("ApnsPushDispatcher reuses a single HTTP/2 session per batch and FcmPushDispatcher fans out with bounded concurrency", async () => {
    const now = new Date("2026-12-05T16:00:00.000Z");
    const ec = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const privateKeyPem = ec.privateKey.export({ format: "pem", type: "pkcs8" }).toString();

    let sessionCount = 0;
    let streamCount = 0;
    const h2Server = http2.createServer((req, res) => {
      req.resume();
      req.on("end", () => {
        streamCount += 1;
        res.writeHead(200);
        res.end();
      });
    });
    h2Server.on("session", () => {
      sessionCount += 1;
    });

    await new Promise<void>((resolve) => h2Server.listen(0, "127.0.0.1", resolve));
    const port = (h2Server.address() as AddressInfo).port;
    try {
      const apns = new ApnsPushDispatcher({
        keyId: "H2BATCHKEY",
        teamId: "H2TEAM1234",
        privateKeyPem,
        bundleId: "com.wordway.app",
        apiBaseUrl: `http://127.0.0.1:${port}`,
        clock: () => now,
      });

      const iosTargets = Array.from({ length: 5 }, (_, idx) => ({
        accountId: `acc-ios-${idx}`,
        platform: "IOS_APNS" as const,
        token: `ios-batch-token-0123456789-${idx}`,
      }));

      const apnsResult = await apns.sendDirectMomentPush(iosTargets, {
        momentId: "mom-h2-batch",
        senderDisplayName: "Lan",
        term: "phở",
        targetLanguage: "en",
        widgetRefresh: true,
        createdAtUtc: now.toISOString(),
      });
      expect(apnsResult).toMatchObject({ attempted: 5, delivered: 5, failed: 0 });
      expect(streamCount).toBe(5);
      expect(sessionCount).toBe(1);
    } finally {
      await new Promise<void>((resolve) => h2Server.close(() => resolve()));
    }

    let inFlight = 0;
    let maxInFlight = 0;
    const fcm = new FcmPushDispatcher({
      projectId: "wordway-parallel",
      accessToken: "ya29.parallel",
      maxConcurrency: 3,
      fetchImpl: async () => {
        inFlight += 1;
        maxInFlight = Math.max(maxInFlight, inFlight);
        await new Promise((resolve) => setTimeout(resolve, 15));
        inFlight -= 1;
        return new Response(JSON.stringify({ name: "msg/ok" }), { status: 200 });
      },
    });
    const androidTargets = Array.from({ length: 7 }, (_, idx) => ({
      accountId: `acc-and-${idx}`,
      platform: "ANDROID_FCM" as const,
      token: `android-batch-token-0123456789-${idx}`,
    }));
    const fcmResult = await fcm.sendDirectMomentPush(androidTargets, {
      momentId: "mom-fcm-batch",
      senderDisplayName: "Lan",
      term: "tea",
      targetLanguage: "en",
      widgetRefresh: true,
      createdAtUtc: now.toISOString(),
    });
    expect(fcmResult).toMatchObject({ attempted: 7, delivered: 7, failed: 0 });
    expect(maxInFlight).toBeGreaterThan(1);
    expect(maxInFlight).toBeLessThanOrEqual(3);
  });

  it("Moments HTTP server honors X-HTTP-Method-Override: PATCH on POST /moments/:id for Android HttpURLConnection clients", async () => {
    const now = new Date("2026-12-05T16:00:00.000Z");
    const service = new MomentsService({ clock: () => now });
    const baseUrl = await mountServer(service);

    const register = async (token: string, name: string) =>
      (await (
        await fetch(`${baseUrl}/accounts`, {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({
            auth_provider: "EMAIL_OTP",
            provider_token: token,
            display_name: name,
            date_of_birth: "2000-01-01",
            age_attested_16_plus: true,
          }),
        })
      ).json()) as AuthSessionResponse;

    const sender = await register("sender-patch-override", "Sender");
    const friend = await register("friend-patch-override", "Friend");
    const inv = (await (
      await fetch(`${baseUrl}/friends/invites`, {
        method: "POST",
        headers: { authorization: `Bearer ${sender.access_token}` },
      })
    ).json()) as FriendInviteResponse;
    await fetch(`${baseUrl}/friends/invites/${inv.invite_code}/accept`, {
      method: "POST",
      headers: { authorization: `Bearer ${friend.access_token}` },
    });
    const upload = (await (
      await fetch(`${baseUrl}/media/uploads`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${sender.access_token}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({
          content_type: "image/webp",
          width_px: 512,
          height_px: 512,
          is_square: true,
          byte_size: 20480,
          sha256: SAMPLE_SHA,
          exif_stripped: true,
          face_plate_blur_applied: true,
        }),
      })
    ).json()) as MediaUploadResponse;

    const created = (await (
      await fetch(`${baseUrl}/moments`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${sender.access_token}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({
          visibility: "DIRECT",
          card_origin: "AI",
          is_learner_edited: false,
          term: "ticket",
          sense: "vé",
          part_of_speech: "noun",
          phonetic: "/ˈtɪk.ɪt/",
          topic: "travel",
          difficulty: "A1",
          target_language: "en",
          native_language: "vi",
          media_key: upload.media_key,
          recipient_account_ids: [friend.account.account_id],
          ttl: "24h",
        }),
      })
    ).json()) as MomentSummary;

    // Android HttpURLConnection sends POST + X-HTTP-Method-Override: PATCH
    const overrideRes = await fetch(`${baseUrl}/moments/${created.moment_id}`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${sender.access_token}`,
        "content-type": "application/json",
        "x-http-method-override": "PATCH",
      },
      body: JSON.stringify({ ttl: "30d" }),
    });
    expect(overrideRes.status).toBe(200);
    const updated = (await overrideRes.json()) as MomentSummary;
    expect(updated.expires_at_utc).toBe(
      new Date(now.getTime() + 30 * 24 * 60 * 60 * 1000).toISOString(),
    );
  });
});
