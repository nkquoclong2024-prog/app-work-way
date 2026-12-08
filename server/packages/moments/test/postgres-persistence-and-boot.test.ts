import { createSign, generateKeyPairSync } from "node:crypto";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { createStaticStaffBearerVerifier } from "@wordway/server-auth";
import {
  AppleIdTokenVerifier,
  EmailOtpProvider,
  GoogleIdTokenVerifier,
  MomentsService,
  PostgresMomentsRepository,
  ProductionProviderTokenVerifier,
  ResendEmailOtpSender,
  assertProductionMomentsEnv,
  createMomentsHttpServer,
  parseMomentsEnv,
  runMomentsMigrations,
} from "../src/index.js";
import type {
  AuthSessionResponse,
  DiscoverBatchResponse,
  FriendInviteResponse,
  FriendListResponse,
  MediaUploadResponse,
  ModerationCaseListResponse,
  MomentSummary,
  SentMomentFeedResponse,
} from "../src/index.js";
import { createInMemoryPostgresExecutor } from "./helpers/in-memory-postgres-executor.js";

const MOD_TOKEN = "prod-mod-sso-9f8e7d6c5b4a3210";
const SAMPLE_SHA = "e".repeat(64);

function b64url(input: Buffer | string): string {
  return Buffer.from(input).toString("base64url");
}

function makeRsaIdp(kid: string) {
  const { privateKey, publicKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
  const jwk = {
    ...(publicKey.export({ format: "jwk" }) as Record<string, unknown>),
    kid,
    use: "sig",
    alg: "RS256",
  };
  const sign = (payload: Record<string, unknown>): string => {
    const header = { alg: "RS256", typ: "JWT", kid };
    const input = `${b64url(JSON.stringify(header))}.${b64url(JSON.stringify(payload))}`;
    const signer = createSign("RSA-SHA256");
    signer.update(input);
    signer.end();
    return `${input}.${b64url(signer.sign(privateKey))}`;
  };
  return { jwk, sign };
}

describe("Seam D: HTTP PostgreSQL persistence across restarts & production boot guards", () => {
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

  it("persists Email OTP / Google / Apple accounts, hashed sessions, symmetric Circle, Moments, saves, moderation, push tokens, and hard-delete queue across full server restarts", async () => {
    const now = new Date("2026-12-05T11:00:00Z");
    const nowSec = Math.floor(now.getTime() / 1000);
    const harness = createInMemoryPostgresExecutor();
    await runMomentsMigrations(harness.sql);

    const googleIdp = makeRsaIdp("google-http-1");
    const appleIdp = makeRsaIdp("apple-http-1");
    const sentOtpEmails: string[] = [];

    const buildService = () => {
      const repo = new PostgresMomentsRepository(harness.sql);
      const emailOtpProvider = new EmailOtpProvider({
        store: repo,
        clock: () => now,
        sender: new ResendEmailOtpSender({
          apiKey: "re_live_http_test_key",
          fromAddress: "no-reply@wordway.app",
          fetchFn: async (_url, init) => {
            const body = JSON.parse(String(init?.body ?? "{}")) as { text?: string };
            sentOtpEmails.push(body.text ?? "");
            return new Response(JSON.stringify({ id: "mail_ok" }), { status: 200 });
          },
        }),
      });
      const providerTokenVerifier = new ProductionProviderTokenVerifier({
        emailOtpProvider,
        googleVerifier: new GoogleIdTokenVerifier({
          clientIds: ["wordway-client-1"],
          clock: () => now,
          fetchFn: async () => new Response(JSON.stringify({ keys: [googleIdp.jwk] }), { status: 200 }),
        }),
        appleVerifier: new AppleIdTokenVerifier({
          bundleId: "com.wordway.app",
          clock: () => now,
          fetchFn: async () => new Response(JSON.stringify({ keys: [appleIdp.jwk] }), { status: 200 }),
        }),
        nodeEnv: "production",
      });
      return new MomentsService({
        repository: repo,
        emailOtpProvider,
        providerTokenVerifier,
        clock: () => now,
        moderatorAuthVerifier: createStaticStaffBearerVerifier({
          [MOD_TOKEN]: { subject: "mod-prod@wordway.app", role: "MODERATOR" },
        }),
      });
    };

    // --- Boot Instance A (stateless: zero hydrateFromRepository) ---
    const serviceA = buildService();
    const baseUrlA = await mountServer(serviceA);

    // Synthetic dev token is rejected in production mode with 401 UNAUTHORIZED
    const rejectedDevRes = await fetch(`${baseUrlA}/accounts`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "GOOGLE",
        provider_token: "dev-synthetic-token",
        display_name: "Fake",
        date_of_birth: "2000-01-01",
        age_attested_16_plus: true,
      }),
    });
    expect(rejectedDevRes.status).toBe(401);
    expect(await rejectedDevRes.json()).toMatchObject({ code: "UNAUTHORIZED" });

    // 1. Lan registers via real Email OTP HTTP flow
    const otpReqRes = await fetch(`${baseUrlA}/auth/email-otp`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ email: "lan@wordway.app" }),
    });
    expect(otpReqRes.status).toBe(201);
    const lanCode = /\b(\d{6})\b/.exec(sentOtpEmails[0] ?? "")?.[1] ?? "";
    expect(lanCode).toHaveLength(6);

    const lanRes = await fetch(`${baseUrlA}/accounts`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "EMAIL_OTP",
        provider_token: `lan@wordway.app:${lanCode}`,
        display_name: "Lan",
        date_of_birth: "2001-03-10",
        age_attested_16_plus: true,
      }),
    });
    expect(lanRes.status).toBe(201);
    const lan = (await lanRes.json()) as AuthSessionResponse;

    // 2. Minh registers via real signed Google RS256 ID token
    const minhGoogleToken = googleIdp.sign({
      iss: "https://accounts.google.com",
      aud: "wordway-client-1",
      sub: "minh-google-sub",
      email_verified: true,
      exp: nowSec + 600,
    });
    const minhRes = await fetch(`${baseUrlA}/accounts`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "GOOGLE",
        provider_token: minhGoogleToken,
        display_name: "Minh",
        date_of_birth: "2000-07-15",
        age_attested_16_plus: true,
      }),
    });
    expect(minhRes.status).toBe(201);
    const minh = (await minhRes.json()) as AuthSessionResponse;

    // 3. Hoa registers via real signed Apple RS256 ID token
    const hoaAppleToken = appleIdp.sign({
      iss: "https://appleid.apple.com",
      aud: "com.wordway.app",
      sub: "hoa-apple-sub",
      exp: nowSec + 600,
    });
    const hoaRes = await fetch(`${baseUrlA}/accounts`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "APPLE",
        provider_token: hoaAppleToken,
        display_name: "Hoa",
        date_of_birth: "1999-11-20",
        age_attested_16_plus: true,
      }),
    });
    expect(hoaRes.status).toBe(201);
    const hoa = (await hoaRes.json()) as AuthSessionResponse;

    // Verify Postgres sessions table stores ONLY hashes, never raw bearer tokens
    const storedSessions = [...harness.store().sessions.values()];
    expect(storedSessions).toHaveLength(3);
    for (const row of storedSessions) {
      expect(String(row["access_token_hash"])).toMatch(/^[0-9a-f]{64}$/);
      expect(String(row["access_token_hash"])).not.toBe(lan.access_token);
      expect(String(row["access_token_hash"])).not.toBe(minh.access_token);
      expect(String(row["access_token_hash"])).not.toBe(hoa.access_token);
    }

    // Symmetric Circle: Lan <-> Minh
    const invRes = await fetch(`${baseUrlA}/friends/invites`, {
      method: "POST",
      headers: { authorization: `Bearer ${lan.access_token}` },
    });
    expect(invRes.status).toBe(201);
    const invite = (await invRes.json()) as FriendInviteResponse;

    const accRes = await fetch(`${baseUrlA}/friends/invites/${invite.invite_code}/accept`, {
      method: "POST",
      headers: { authorization: `Bearer ${minh.access_token}` },
    });
    expect(accRes.status).toBe(200);

    // Enable Discover for Hoa, upload square photo for Lan, publish PublicMoment & DirectMoment
    await fetch(`${baseUrlA}/settings/discover`, {
      method: "PUT",
      headers: {
        authorization: `Bearer ${hoa.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({ discover_enabled: true }),
    });

    const uploadLanSquarePhoto = async (): Promise<MediaUploadResponse> => {
      const res = await fetch(`${baseUrlA}/media/uploads`, {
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
          byte_size: 42000,
          sha256: SAMPLE_SHA,
          exif_stripped: true,
          face_plate_blur_applied: true,
        }),
      });
      expect(res.status).toBe(201);
      return (await res.json()) as MediaUploadResponse;
    };
    const pubUpload = await uploadLanSquarePhoto();
    const directUpload = await uploadLanSquarePhoto();

    const pubRes = await fetch(`${baseUrlA}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${lan.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "PUBLIC",
        card_origin: "AI",
        is_learner_edited: false,
        term: "matcha",
        sense: "trà xanh bột Nhật",
        part_of_speech: "noun",
        phonetic: "/ˈmætʃə/",
        topic: "cafe",
        difficulty: "A1",
        target_language: "en",
        native_language: "vi",
        media_key: pubUpload.media_key,
      }),
    });
    expect(pubRes.status).toBe(201);
    const pubMoment = (await pubRes.json()) as MomentSummary;

    const directRes = await fetch(`${baseUrlA}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${lan.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "DIRECT",
        card_origin: "AI",
        is_learner_edited: false,
        term: "receipt",
        sense: "hóa đơn",
        part_of_speech: "noun",
        phonetic: "/rɪˈsiːt/",
        topic: "shopping",
        difficulty: "A2",
        target_language: "en",
        native_language: "vi",
        media_key: directUpload.media_key,
        recipient_account_ids: [minh.account.account_id],
      }),
    });
    expect(directRes.status).toBe(201);
    const directMoment = (await directRes.json()) as MomentSummary;

    // Hoa saves PublicMoment; Minh registers push token & reports PublicMoment; Moderator warns Lan; Lan withdraws DirectMoment
    expect(
      (
        await fetch(`${baseUrlA}/moments/${pubMoment.moment_id}/saves`, {
          method: "POST",
          headers: { authorization: `Bearer ${hoa.access_token}` },
        })
      ).status,
    ).toBe(200);

    expect(
      (
        await fetch(`${baseUrlA}/push-tokens`, {
          method: "POST",
          headers: {
            authorization: `Bearer ${minh.access_token}`,
            "content-type": "application/json",
          },
          body: JSON.stringify({
            platform: "IOS_APNS",
            token: "apns-device-token-0123456789abcdef",
          }),
        })
      ).status,
    ).toBe(201);

    expect(
      (
        await fetch(`${baseUrlA}/reports`, {
          method: "POST",
          headers: {
            authorization: `Bearer ${minh.access_token}`,
            "content-type": "application/json",
          },
          body: JSON.stringify({
            target_type: "MOMENT",
            target_id: pubMoment.moment_id,
            reason_code: "OTHER",
            details: "Double-check caption",
          }),
        })
      ).status,
    ).toBe(201);

    const openCases = (await (
      await fetch(`${baseUrlA}/admin/moderation-cases?status=OPEN`, {
        headers: { authorization: `Bearer ${MOD_TOKEN}` },
      })
    ).json()) as ModerationCaseListResponse;
    expect(openCases.items).toHaveLength(1);
    const caseId = openCases.items[0]?.case_id ?? "";

    expect(
      (
        await fetch(`${baseUrlA}/admin/moderation-cases/${caseId}/decision`, {
          method: "POST",
          headers: {
            authorization: `Bearer ${MOD_TOKEN}`,
            "content-type": "application/json",
          },
          body: JSON.stringify({
            decision: "WARN_ACCOUNT",
            audit_notes: "Issued gentle warning",
          }),
        })
      ).status,
    ).toBe(200);

    expect(
      (
        await fetch(`${baseUrlA}/moments/${directMoment.moment_id}`, {
          method: "DELETE",
          headers: { authorization: `Bearer ${lan.access_token}` },
        })
      ).status,
    ).toBe(204);

    // --- Simulate full server restart: discard Instance A, boot Instance B on same PostgreSQL ---
    const serviceB = buildService();
    const baseUrlB = await mountServer(serviceB);

    // Original Bearer tokens authenticate seamlessly via stored SHA-256 hashes
    const lanFriendsB = (await (
      await fetch(`${baseUrlB}/friends`, {
        headers: { authorization: `Bearer ${lan.access_token}` },
      })
    ).json()) as FriendListResponse;
    expect(lanFriendsB.circle_count).toBe(1);
    expect(lanFriendsB.items[0]?.friend_account_id).toBe(minh.account.account_id);

    const minhFriendsB = (await (
      await fetch(`${baseUrlB}/friends`, {
        headers: { authorization: `Bearer ${minh.access_token}` },
      })
    ).json()) as FriendListResponse;
    expect(minhFriendsB.circle_count).toBe(1);
    expect(minhFriendsB.items[0]?.friend_account_id).toBe(lan.account.account_id);

    // Discover retains Hoa's opt-in and Lan's PublicMoment with save_count=1
    const discoverB = (await (
      await fetch(`${baseUrlB}/discover?targetLanguage=en&limit=50`, {
        headers: { authorization: `Bearer ${hoa.access_token}` },
      })
    ).json()) as DiscoverBatchResponse;
    const restoredPub = discoverB.items.find((i) => i.moment_id === pubMoment.moment_id);
    expect(restoredPub?.save_count).toBe(1);

    // Sent list reflects withdrawn DirectMoment and retained PublicMoment
    const lanSentB = (await (
      await fetch(`${baseUrlB}/moments/sent`, {
        headers: { authorization: `Bearer ${lan.access_token}` },
      })
    ).json()) as SentMomentFeedResponse;
    expect(lanSentB.items.map((i) => i.moment.moment_id)).toEqual([pubMoment.moment_id]);

    // Moderation case, warning count, audit log, push token, and hard-delete queue survived restart
    const resolvedCasesB = (await (
      await fetch(`${baseUrlB}/admin/moderation-cases?status=RESOLVED`, {
        headers: { authorization: `Bearer ${MOD_TOKEN}` },
      })
    ).json()) as ModerationCaseListResponse;
    expect(resolvedCasesB.items.map((c) => c.case_id)).toEqual([caseId]);
    expect(await serviceB.getAccountWarningCount(lan.account.account_id)).toBe(1);
    expect((await serviceB.getRegisteredPushTokens(minh.account.account_id)).IOS_APNS).toBe(
      "apns-device-token-0123456789abcdef",
    );
    expect(
      (await serviceB.getScheduledMediaHardDeletes()).some(
        (e) => e.media_key === directUpload.media_key,
      ),
    ).toBe(true);
    expect(
      (await serviceB.getScheduledMediaHardDeletes()).some(
        (e) => e.media_key === pubUpload.media_key,
      ),
    ).toBe(false);

    // Sign in again via POST /sessions with real Google RS256 token after restart
    const minhReloginRes = await fetch(`${baseUrlB}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "GOOGLE",
        provider_token: minhGoogleToken,
      }),
    });
    expect(minhReloginRes.status).toBe(200);
    const minhRelogin = (await minhReloginRes.json()) as AuthSessionResponse;
    expect(minhRelogin.account.account_id).toBe(minh.account.account_id);

    // Rotate Lan's session via POST /sessions/refresh on Instance B, then verify single-session logout across Instance C
    const lanRotatedRes = await fetch(`${baseUrlB}/sessions/refresh`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ refresh_token: lan.refresh_token }),
    });
    expect(lanRotatedRes.status).toBe(200);
    const lanRotated = (await lanRotatedRes.json()) as AuthSessionResponse;
    expect(lanRotated.access_token).not.toBe(lan.access_token);
    expect(
      (
        await fetch(`${baseUrlB}/friends`, {
          headers: { authorization: `Bearer ${lan.access_token}` },
        })
      ).status,
    ).toBe(401);
    expect(
      (
        await fetch(`${baseUrlB}/friends`, {
          headers: { authorization: `Bearer ${lanRotated.access_token}` },
        })
      ).status,
    ).toBe(200);

    // Single-session logout on Minh's first session leaves minhRelogin active
    const minhSignOutOld = await fetch(`${baseUrlB}/sessions/me`, {
      method: "DELETE",
      headers: { authorization: `Bearer ${minh.access_token}` },
    });
    expect(minhSignOutOld.status).toBe(200);
    expect(await minhSignOutOld.json()).toEqual({ signed_out: true });
    expect(
      (
        await fetch(`${baseUrlB}/friends`, {
          headers: { authorization: `Bearer ${minh.access_token}` },
        })
      ).status,
    ).toBe(401);

    // Block atomically severs friendship on both sides and persists across restart
    const blockRes = await fetch(`${baseUrlB}/blocks`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${minhRelogin.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({ target_account_id: lan.account.account_id }),
    });
    expect(blockRes.status).toBe(201);

    // Deleting Hoa's account persists session revocation across a third restart
    expect(
      (
        await fetch(`${baseUrlB}/accounts/me`, {
          method: "DELETE",
          headers: { authorization: `Bearer ${hoa.access_token}` },
        })
      ).status,
    ).toBe(200);

    const serviceC = buildService();
    const baseUrlC = await mountServer(serviceC);
    expect(
      (
        await fetch(`${baseUrlC}/friends`, {
          headers: { authorization: `Bearer ${hoa.access_token}` },
        })
      ).status,
    ).toBe(401);

    const lanFriendsC = (await (
      await fetch(`${baseUrlC}/friends`, {
        headers: { authorization: `Bearer ${lanRotated.access_token}` },
      })
    ).json()) as FriendListResponse;
    expect(lanFriendsC.circle_count).toBe(0);

    const minhFriendsC = (await (
      await fetch(`${baseUrlC}/friends`, {
        headers: { authorization: `Bearer ${minhRelogin.access_token}` },
      })
    ).json()) as FriendListResponse;
    expect(minhFriendsC.circle_count).toBe(0);
  });

  it("assertProductionMomentsEnv fails fast when NODE_ENV=production lacks DATABASE_URL, Google/Apple/Email OTP, or Moderator config or uses dev-... values", () => {
    const validProdEnv: NodeJS.ProcessEnv = {
      NODE_ENV: "production",
      PORT: "8082",
      DATABASE_URL: "postgresql://wordway_app:s3cur3P@ss@db.wordway.internal:5432/wordway_moments",
      REDIS_URL: "redis://:r3disS3cur3@redis.wordway.internal:6379",
      WORDWAY_MODERATOR_SSO_TOKEN: "prod-mod-sso-token-9f8e7d6c5b4a3210",
      WORDWAY_GOOGLE_CLIENT_IDS: "123456-android.apps.googleusercontent.com,123456-ios.apps.googleusercontent.com",
      WORDWAY_APPLE_BUNDLE_ID: "com.wordway.app",
      WORDWAY_RESEND_API_KEY: "re_live_production_key_987654321",
      WORDWAY_EMAIL_FROM: "no-reply@wordway.app",
      WORDWAY_EMAIL_OTP_PEPPER: "prod-otp-pepper-9f8e7d6c5b4a3210",
      WORDWAY_S3_ENDPOINT: "https://acct123.r2.cloudflarestorage.com",
      WORDWAY_S3_BUCKET: "wordway-moments-prod",
      WORDWAY_S3_ACCESS_KEY_ID: "r2_live_access_key_123456",
      WORDWAY_S3_SECRET_ACCESS_KEY: "r2_live_secret_key_abcdef0123456789",
      WORDWAY_PUBLIC_BASE_URL: "https://cdn.wordway.app",
    };

    // Valid production env (Resend) succeeds
    expect(() => assertProductionMomentsEnv(validProdEnv)).not.toThrow();
    const parsed = parseMomentsEnv(validProdEnv);
    expect(parsed.databaseUrl).toBe(validProdEnv["DATABASE_URL"]);
    expect(parsed.redisUrl).toBe(validProdEnv["REDIS_URL"]);
    expect(parsed.googleClientIds).toEqual([
      "123456-android.apps.googleusercontent.com",
      "123456-ios.apps.googleusercontent.com",
    ]);
    expect(parsed.appleBundleId).toBe("com.wordway.app");

    // Valid production env (SMTP + Moderator OIDC) also succeeds
    const validSmtpOidcEnv: NodeJS.ProcessEnv = {
      NODE_ENV: "production",
      DATABASE_URL: "postgres://wordway_app:s3cur3@pg.internal:5432/moments",
      REDIS_URL: "rediss://:r3disS3cur3@redis.internal:6380",
      WORDWAY_MODERATOR_OIDC_JWKS_URL: "https://sso.wordway.app/.well-known/jwks.json",
      WORDWAY_MODERATOR_OIDC_ISSUER: "https://sso.wordway.app",
      WORDWAY_MODERATOR_OIDC_AUDIENCE: "wordway-moderation",
      WORDWAY_GOOGLE_CLIENT_IDS: "123456-android.apps.googleusercontent.com",
      WORDWAY_APPLE_BUNDLE_ID: "com.wordway.app",
      WORDWAY_SMTP_HOST: "smtp.postmarkapp.com",
      WORDWAY_SMTP_PORT: "587",
      WORDWAY_SMTP_USER: "pm-server-user",
      WORDWAY_SMTP_PASS: "pm-server-secret-token",
      WORDWAY_EMAIL_FROM: "auth@wordway.app",
      WORDWAY_EMAIL_OTP_PEPPER: "prod-smtp-otp-pepper-abcdef0123456789",
      WORDWAY_S3_ENDPOINT: "https://acct123.r2.cloudflarestorage.com",
      WORDWAY_S3_BUCKET: "wordway-moments-prod",
      WORDWAY_S3_ACCESS_KEY_ID: "r2_live_access_key_123456",
      WORDWAY_S3_SECRET_ACCESS_KEY: "r2_live_secret_key_abcdef0123456789",
      WORDWAY_PUBLIC_BASE_URL: "https://cdn.wordway.app",
    };
    expect(() => assertProductionMomentsEnv(validSmtpOidcEnv)).not.toThrow();

    // Non-production skips production-only checks
    expect(() => assertProductionMomentsEnv({ NODE_ENV: "test" })).not.toThrow();

    // Missing DATABASE_URL
    expect(() =>
      assertProductionMomentsEnv({ ...validProdEnv, DATABASE_URL: "" }),
    ).toThrow(/DATABASE_URL/);

    // dev-... DATABASE_URL
    expect(() =>
      assertProductionMomentsEnv({
        ...validProdEnv,
        DATABASE_URL: "postgresql://dev-user:dev-pass@localhost:5432/moments",
      }),
    ).toThrow(/DATABASE_URL/);

    // Missing or dev-... Moderator secret
    expect(() =>
      assertProductionMomentsEnv({
        ...validProdEnv,
        WORDWAY_MODERATOR_SSO_TOKEN: "dev-mod-sso-token-change-in-prod",
      }),
    ).toThrow(/WORDWAY_MODERATOR_SSO_TOKEN/);
    expect(() =>
      assertProductionMomentsEnv({ ...validProdEnv, WORDWAY_MODERATOR_SSO_TOKEN: "" }),
    ).toThrow(/MODERATOR/i);

    // Missing or dev-... Google Client IDs
    expect(() =>
      assertProductionMomentsEnv({ ...validProdEnv, WORDWAY_GOOGLE_CLIENT_IDS: "" }),
    ).toThrow(/WORDWAY_GOOGLE_CLIENT_IDS/);
    expect(() =>
      assertProductionMomentsEnv({
        ...validProdEnv,
        WORDWAY_GOOGLE_CLIENT_IDS: "dev-google-client-id",
      }),
    ).toThrow(/WORDWAY_GOOGLE_CLIENT_IDS/);

    // Missing or dev-... Apple Bundle ID
    expect(() =>
      assertProductionMomentsEnv({ ...validProdEnv, WORDWAY_APPLE_BUNDLE_ID: "" }),
    ).toThrow(/WORDWAY_APPLE_BUNDLE_ID/);
    expect(() =>
      assertProductionMomentsEnv({ ...validProdEnv, WORDWAY_APPLE_BUNDLE_ID: "dev-apple-bundle" }),
    ).toThrow(/WORDWAY_APPLE_BUNDLE_ID/);

    // Missing or dev-... Email OTP config
    expect(() =>
      assertProductionMomentsEnv({ ...validProdEnv, WORDWAY_RESEND_API_KEY: "" }),
    ).toThrow(/Email OTP/i);
    expect(() =>
      assertProductionMomentsEnv({
        ...validProdEnv,
        WORDWAY_RESEND_API_KEY: "dev-resend-api-key",
      }),
    ).toThrow(/WORDWAY_RESEND_API_KEY/);

    // WORDWAY_ENV=production alone activates production guards (ADR-0006)
    const wordwayEnvOnly: NodeJS.ProcessEnv = {
      ...validProdEnv,
      NODE_ENV: "development",
      WORDWAY_ENV: "production",
    };
    expect(() => assertProductionMomentsEnv(wordwayEnvOnly)).not.toThrow();
    expect(parseMomentsEnv(wordwayEnvOnly).nodeEnv).toBe("production");
    expect(() =>
      assertProductionMomentsEnv({ WORDWAY_ENV: "production" }),
    ).toThrow(/DATABASE_URL/);

    // Rejects wordway-local-* and replace-with-* placeholders in DB URL, S3, and auth secrets
    expect(() =>
      assertProductionMomentsEnv({
        ...wordwayEnvOnly,
        DATABASE_URL: "postgresql://wordway:wordway-local-pg-pass@postgres:5432/wordway_moments",
      }),
    ).toThrow(/DATABASE_URL/);
    expect(() =>
      assertProductionMomentsEnv({
        ...wordwayEnvOnly,
        DATABASE_URL:
          "postgresql://wordway:replace-with-strong-postgres-password@postgres:5432/wordway_moments",
      }),
    ).toThrow(/DATABASE_URL/);
    expect(() =>
      assertProductionMomentsEnv({
        ...wordwayEnvOnly,
        WORDWAY_S3_ACCESS_KEY_ID: "replace-with-r2-access-key-id",
      }),
    ).toThrow(/WORDWAY_S3_ACCESS_KEY_ID/);
    expect(() =>
      assertProductionMomentsEnv({
        ...wordwayEnvOnly,
        WORDWAY_S3_SECRET_ACCESS_KEY: "replace-with-r2-secret-access-key",
      }),
    ).toThrow(/WORDWAY_S3_SECRET_ACCESS_KEY/);
    expect(() =>
      assertProductionMomentsEnv({
        ...wordwayEnvOnly,
        WORDWAY_MODERATOR_SSO_TOKEN: "wordway-local-moderator-token-1234",
      }),
    ).toThrow(/WORDWAY_MODERATOR_SSO_TOKEN/);

    // Production requires non-placeholder WORDWAY_EMAIL_OTP_PEPPER (>= 16 chars) and REDIS_URL
    expect(() =>
      assertProductionMomentsEnv({ ...validProdEnv, WORDWAY_EMAIL_OTP_PEPPER: "" }),
    ).toThrow(/WORDWAY_EMAIL_OTP_PEPPER/);
    expect(() =>
      assertProductionMomentsEnv({ ...validProdEnv, WORDWAY_EMAIL_OTP_PEPPER: "too-short" }),
    ).toThrow(/WORDWAY_EMAIL_OTP_PEPPER/);
    expect(() =>
      assertProductionMomentsEnv({
        ...validProdEnv,
        WORDWAY_EMAIL_OTP_PEPPER: "dev-otp-pepper-placeholder-12345",
      }),
    ).toThrow(/WORDWAY_EMAIL_OTP_PEPPER/);
    expect(() =>
      assertProductionMomentsEnv({ ...validProdEnv, REDIS_URL: "" }),
    ).toThrow(/REDIS_URL/);
    expect(() =>
      assertProductionMomentsEnv({
        ...validProdEnv,
        REDIS_URL: "redis://:replace-with-redis-pass@redis:6379",
      }),
    ).toThrow(/REDIS_URL/);
  });
});
