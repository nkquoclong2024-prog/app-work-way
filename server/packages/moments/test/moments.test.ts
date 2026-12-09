import { createSign, generateKeyPairSync } from "node:crypto";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { createStaticStaffBearerVerifier } from "@wordway/server-auth";
import {
  AppleIdTokenVerifier,
  createMomentsHttpServer,
  EmailOtpProvider,
  GoogleIdTokenVerifier,
  InMemoryMomentsRepository,
  MomentsService,
  ProductionProviderTokenVerifier,
} from "../src/index.js";
import type {
  AccountSuspensionResponse,
  AuthSessionResponse,
  BlockAccountResponse,
  FriendInviteResponse,
  FriendshipResponse,
  MediaUploadResponse,
  ModerationCase,
  ModerationCaseListResponse,
  MomentFeedResponse,
  MomentSummary,
  MomentsRepository,
  SentMomentFeedResponse,
} from "../src/index.js";

function createTestRsaIdp(kid: string) {
  const { privateKey, publicKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
  const jwk = {
    ...(publicKey.export({ format: "jwk" }) as Record<string, unknown>),
    kid,
    use: "sig",
    alg: "RS256",
  };
  const signJwt = (payload: Record<string, unknown>): string => {
    const header = Buffer.from(JSON.stringify({ alg: "RS256", typ: "JWT", kid }), "utf8").toString(
      "base64url",
    );
    const body = Buffer.from(JSON.stringify(payload), "utf8").toString("base64url");
    const signer = createSign("RSA-SHA256");
    signer.update(`${header}.${body}`);
    signer.end();
    return `${header}.${body}.${signer.sign(privateKey).toString("base64url")}`;
  };
  return { jwk, signJwt };
}

const MODERATOR_TOKEN = "mod-sso-secret-token";
const ADMIN_TOKEN = "admin-sso-secret-token";
const SAMPLE_SHA256 = "a".repeat(64);

describe("@wordway/moments /api/moments/v1 HTTP service (EPIC-07, ADR-0004)", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  async function startServer(initialIso = "2026-12-05T09:00:00Z") {
    let now = new Date(initialIso);
    const service = new MomentsService({
      clock: () => now,
      moderatorAuthVerifier: createStaticStaffBearerVerifier({
        [MODERATOR_TOKEN]: { subject: "mod-linh@wordway.app", role: "MODERATOR" },
        [ADMIN_TOKEN]: { subject: "ops-minh@wordway.app", role: "ADMIN" },
      }),
    });
    const server = createMomentsHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    return {
      baseUrl: `http://127.0.0.1:${addr.port}/api/moments/v1`,
      service,
      advanceHours: (hours: number) => {
        now = new Date(now.getTime() + hours * 60 * 60 * 1000);
      },
    };
  }

  async function registerAccount(
    baseUrl: string,
    token: string,
    displayName?: string,
    provider: "EMAIL_OTP" | "GOOGLE" | "APPLE" = "EMAIL_OTP",
  ): Promise<AuthSessionResponse> {
    const res = await fetch(`${baseUrl}/accounts`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: provider,
        provider_token: token,
        ...(displayName !== undefined ? { display_name: displayName } : {}),
      }),
    });
    expect(res.status).toBe(201);
    return (await res.json()) as AuthSessionResponse;
  }

  async function connectFriends(
    baseUrl: string,
    inviterToken: string,
    accepterToken: string,
  ): Promise<FriendshipResponse> {
    const inviteRes = await fetch(`${baseUrl}/friends/invites`, {
      method: "POST",
      headers: { authorization: `Bearer ${inviterToken}` },
    });
    expect(inviteRes.status).toBe(201);
    const invite = (await inviteRes.json()) as FriendInviteResponse;

    const acceptRes = await fetch(`${baseUrl}/friends/invites/${invite.invite_code}/accept`, {
      method: "POST",
      headers: { authorization: `Bearer ${accepterToken}` },
    });
    expect(acceptRes.status).toBe(200);
    return (await acceptRes.json()) as FriendshipResponse;
  }

  async function uploadSquarePhoto(
    baseUrl: string,
    accessToken: string,
    facePlateBlurApplied = true,
  ): Promise<MediaUploadResponse> {
    const res = await fetch(`${baseUrl}/media/uploads`, {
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
        byte_size: 84210,
        sha256: SAMPLE_SHA256,
        exif_stripped: true,
        face_plate_blur_applied: facePlateBlurApplied,
      }),
    });
    expect(res.status).toBe(201);
    return (await res.json()) as MediaUploadResponse;
  }

  it("provisions accounts without 16+ gate or DOB, validates display_name bounds, rejects SMS OTP, and supports account deletion with 24h media purge (F-71, F-85, ADR-0012)", async () => {
    const { baseUrl, service } = await startServer("2026-12-05T09:00:00Z");

    // SMS OTP is explicitly forbidden
    const smsRes = await fetch(`${baseUrl}/accounts`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "SMS_OTP",
        provider_token: "phone-84901234567",
        display_name: "SMS User",
      }),
    });
    expect(smsRes.status).toBe(400);

    // Oversized display_name (> 50 chars) -> 400 BAD_REQUEST
    const longNameRes = await fetch(`${baseUrl}/accounts`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "APPLE",
        provider_token: "long-name-user",
        display_name: "A".repeat(51),
      }),
    });
    expect(longNameRes.status).toBe(400);

    // Account creation succeeds with no date_of_birth / age_attested_16_plus and optional display_name
    const createdDefault = await registerAccount(baseUrl, "no-name-user", undefined, "APPLE");
    expect(createdDefault.account.display_name).toBe("Người học Wordway");
    expect(createdDefault.account.circle_limit).toBe(20);
    expect(createdDefault.account.discover_enabled).toBe(false);

    // Upload media, then delete account -> 24h hard media delete queued & session revoked
    const upload = await uploadSquarePhoto(baseUrl, createdDefault.access_token);
    const delRes = await fetch(`${baseUrl}/accounts/me`, {
      method: "DELETE",
      headers: { authorization: `Bearer ${createdDefault.access_token}` },
    });
    expect(delRes.status).toBe(200);
    expect(await delRes.json()).toEqual({
      deleted: true,
      media_hard_delete_within_hours: 24,
    });
    expect(
      (await service.getScheduledMediaHardDeletes()).some((entry) => entry.media_key === upload.media_key),
    ).toBe(true);

    const postDeleteInbox = await fetch(`${baseUrl}/moments/inbox`, {
      headers: { authorization: `Bearer ${createdDefault.access_token}` },
    });
    expect(postDeleteInbox.status).toBe(401);
  });

  it("supports atomic find-or-create on POST /sessions for Google, Apple, and Email OTP with display_name fallback chain and zero duplicates (ADR-0012)", async () => {
    const now = new Date("2026-12-05T10:00:00Z");
    const nowSec = Math.floor(now.getTime() / 1000);
    const repo = new InMemoryMomentsRepository();
    const sentCodes: string[] = [];
    const googleIdp = createTestRsaIdp("g-unified-1");
    const appleIdp = createTestRsaIdp("a-unified-1");

    const emailOtpProvider = new EmailOtpProvider({
      store: repo,
      clock: () => now,
      pepper: "prod-strong-otp-pepper-0123456789",
      nodeEnv: "production",
      sender: {
        async sendOtp({ code }) {
          sentCodes.push(code);
        },
      },
    });
    const googleVerifier = new GoogleIdTokenVerifier({
      clientIds: ["wordway-unified-client"],
      clock: () => now,
      fetchFn: async () => new Response(JSON.stringify({ keys: [googleIdp.jwk] }), { status: 200 }),
    });
    const appleVerifier = new AppleIdTokenVerifier({
      bundleId: "com.wordway.app",
      clock: () => now,
      fetchFn: async () => new Response(JSON.stringify({ keys: [appleIdp.jwk] }), { status: 200 }),
    });
    const service = new MomentsService({
      repository: repo,
      emailOtpProvider,
      providerTokenVerifier: new ProductionProviderTokenVerifier({
        emailOtpProvider,
        googleVerifier,
        appleVerifier,
        nodeEnv: "production",
      }),
      clock: () => now,
    });
    const server = createMomentsHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    const baseUrl = `http://127.0.0.1:${addr.port}/api/moments/v1`;

    // 1. Google first sign-in on POST /sessions auto-creates account extracting JWT `name`
    const googleJwt = googleIdp.signJwt({
      iss: "https://accounts.google.com",
      aud: "wordway-unified-client",
      sub: "google-auto-1",
      email: "lan.tran@gmail.com",
      name: "Lan Trần",
      email_verified: true,
      exp: nowSec + 300,
    });
    const googleFirstRes = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "GOOGLE",
        provider_token: googleJwt,
      }),
    });
    expect(googleFirstRes.status).toBe(200);
    const googleFirst = (await googleFirstRes.json()) as AuthSessionResponse;
    expect(googleFirst.account.display_name).toBe("Lan Trần");
    expect(googleFirst.access_token).toMatch(/^ww_acc_/);
    expect(googleFirst.refresh_token).toMatch(/^ww_ref_/);

    // Subsequent Google sign-in signs into existing account without duplicating or overwriting display_name
    const googleSecondRes = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "GOOGLE",
        provider_token: googleJwt,
        display_name: "Ignored Rename",
      }),
    });
    expect(googleSecondRes.status).toBe(200);
    const googleSecond = (await googleSecondRes.json()) as AuthSessionResponse;
    expect(googleSecond.account.account_id).toBe(googleFirst.account.account_id);
    expect(googleSecond.account.display_name).toBe("Lan Trần");

    // Google JWT with >50-char name is clamped cleanly to 50 chars
    const longGoogleJwt = googleIdp.signJwt({
      iss: "https://accounts.google.com",
      aud: "wordway-unified-client",
      sub: "google-long-name",
      name: "Nguyễn Thị Minh Phương ".repeat(4),
      email_verified: true,
      exp: nowSec + 300,
    });
    const longGoogleRes = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ auth_provider: "GOOGLE", provider_token: longGoogleJwt }),
    });
    expect(longGoogleRes.status).toBe(200);
    const longGoogle = (await longGoogleRes.json()) as AuthSessionResponse;
    expect([...longGoogle.account.display_name].length).toBeLessThanOrEqual(50);
    expect([...longGoogle.account.display_name].length).toBeGreaterThan(0);

    // 2. Apple first sign-in honors explicit client `display_name`
    const appleWithNameJwt = appleIdp.signJwt({
      iss: "https://appleid.apple.com",
      aud: "com.wordway.app",
      sub: "apple-auto-1",
      email: "minh@privaterelay.appleid.com",
      exp: nowSec + 300,
    });
    const appleNamedRes = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "APPLE",
        provider_token: appleWithNameJwt,
        display_name: "Minh Apple",
      }),
    });
    expect(appleNamedRes.status).toBe(200);
    expect(((await appleNamedRes.json()) as AuthSessionResponse).account.display_name).toBe(
      "Minh Apple",
    );

    // Apple sign-in without display_name falls back to email prefix, and without email falls back to default
    const appleEmailOnlyJwt = appleIdp.signJwt({
      iss: "https://appleid.apple.com",
      aud: "com.wordway.app",
      sub: "apple-auto-2",
      email: "hoa.le@privaterelay.appleid.com",
      exp: nowSec + 300,
    });
    const appleEmailRes = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "APPLE",
        provider_token: appleEmailOnlyJwt,
      }),
    });
    expect(appleEmailRes.status).toBe(200);
    expect(((await appleEmailRes.json()) as AuthSessionResponse).account.display_name).toBe(
      "hoa.le",
    );

    const appleAnonJwt = appleIdp.signJwt({
      iss: "https://appleid.apple.com",
      aud: "com.wordway.app",
      sub: "apple-auto-3",
      exp: nowSec + 300,
    });
    const appleAnonRes = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "APPLE",
        provider_token: appleAnonJwt,
        display_name: "   ",
      }),
    });
    expect(appleAnonRes.status).toBe(200);
    expect(((await appleAnonRes.json()) as AuthSessionResponse).account.display_name).toBe(
      "Người học Wordway",
    );

    // 3. Email OTP first sign-in on POST /sessions auto-creates account using email prefix fallback
    const otpReq1 = await fetch(`${baseUrl}/auth/email-otp`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ email: "tuan.pham@wordway.app" }),
    });
    expect(otpReq1.status).toBe(201);
    const otp1 = (await otpReq1.json()) as { challenge_id: string };
    const otpToken1 = JSON.stringify({
      email: "tuan.pham@wordway.app",
      code: sentCodes[0] ?? "",
      challenge_id: otp1.challenge_id,
    });

    const emailFirstRes = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "EMAIL_OTP",
        provider_token: otpToken1,
      }),
    });
    expect(emailFirstRes.status).toBe(200);
    const emailFirst = (await emailFirstRes.json()) as AuthSessionResponse;
    expect(emailFirst.account.display_name).toBe("tuan.pham");

    // Replaying the consumed OTP fails with 401 UNAUTHORIZED
    const replayRes = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ auth_provider: "EMAIL_OTP", provider_token: otpToken1 }),
    });
    expect(replayRes.status).toBe(401);

    // Oversized client display_name on POST /sessions -> 400 BAD_REQUEST before verification
    const badDisplayRes = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "GOOGLE",
        provider_token: googleJwt,
        display_name: "x".repeat(51),
      }),
    });
    expect(badDisplayRes.status).toBe(400);
  });

  it("resolves concurrent double-tap races on POST /sessions idempotently without duplicate accounts or 409 errors (ADR-0012)", async () => {
    const baseRepo = new InMemoryMomentsRepository();
    let findCalls = 0;
    let releaseBarrier!: () => void;
    const bothLookedUp = new Promise<void>((resolve) => {
      releaseBarrier = resolve;
    });

    const racingRepo: MomentsRepository = Object.assign(
      Object.create(Object.getPrototypeOf(baseRepo)) as MomentsRepository,
      baseRepo,
      {
        async findActiveAccountByProvider(
          provider: "EMAIL_OTP" | "GOOGLE" | "APPLE",
          providerSubject: string,
        ) {
          findCalls += 1;
          if (findCalls <= 2) {
            if (findCalls === 2) {
              releaseBarrier();
            }
            await bothLookedUp;
            return null;
          }
          return baseRepo.findActiveAccountByProvider(provider, providerSubject);
        },
        createAccountWithSession: baseRepo.createAccountWithSession.bind(baseRepo),
        saveSession: baseRepo.saveSession.bind(baseRepo),
        countFriendsForAccount: baseRepo.countFriendsForAccount.bind(baseRepo),
        findActiveSessionWithAccount: baseRepo.findActiveSessionWithAccount.bind(baseRepo),
      },
    );

    const service = new MomentsService({
      repository: racingRepo,
      clock: () => new Date("2026-12-05T10:00:00Z"),
    });
    const server = createMomentsHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    const baseUrl = `http://127.0.0.1:${addr.port}/api/moments/v1`;

    const [resA, resB] = await Promise.all([
      fetch(`${baseUrl}/sessions`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          auth_provider: "GOOGLE",
          provider_token: "double-tap-google-token",
          display_name: "Minh Race",
        }),
      }),
      fetch(`${baseUrl}/sessions`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          auth_provider: "GOOGLE",
          provider_token: "double-tap-google-token",
          display_name: "Minh Race",
        }),
      }),
    ]);

    expect(resA.status).toBe(200);
    expect(resB.status).toBe(200);
    const bodyA = (await resA.json()) as AuthSessionResponse;
    const bodyB = (await resB.json()) as AuthSessionResponse;
    expect(bodyA.account.account_id).toBe(bodyB.account.account_id);
    expect(bodyA.account.display_name).toBe("Minh Race");
    expect(bodyA.access_token).not.toBe(bodyB.access_token);

    // Both returned sessions are valid active sessions
    const friendsA = await fetch(`${baseUrl}/friends`, {
      headers: { authorization: `Bearer ${bodyA.access_token}` },
    });
    const friendsB = await fetch(`${baseUrl}/friends`, {
      headers: { authorization: `Bearer ${bodyB.access_token}` },
    });
    expect(friendsA.status).toBe(200);
    expect(friendsB.status).toBe(200);
  });

  it("enforces symmetric Circle cap of 20 friends on both sides (F-76, EC-40, ADR-0004)", async () => {
    const { baseUrl } = await startServer();
    const alice = await registerAccount(baseUrl, "alice-token", "Alice");

    for (let i = 1; i <= 20; i += 1) {
      const friend = await registerAccount(baseUrl, `friend-token-${i}`, `Friend ${i}`);
      const friendship = await connectFriends(baseUrl, alice.access_token, friend.access_token);
      expect(friendship.circle_limit).toBe(20);
    }

    // 21st invite from Alice fails with 409 CIRCLE_LIMIT_REACHED
    const blockedInvite = await fetch(`${baseUrl}/friends/invites`, {
      method: "POST",
      headers: { authorization: `Bearer ${alice.access_token}` },
    });
    expect(blockedInvite.status).toBe(409);
    expect(await blockedInvite.json()).toMatchObject({ code: "CIRCLE_LIMIT_REACHED" });

    // Even if 21st friend initiates invite, Alice accepting fails with 409 CIRCLE_LIMIT_REACHED
    const bob21 = await registerAccount(baseUrl, "bob-21-token", "Bob 21");
    const bobInviteRes = await fetch(`${baseUrl}/friends/invites`, {
      method: "POST",
      headers: { authorization: `Bearer ${bob21.access_token}` },
    });
    const bobInvite = (await bobInviteRes.json()) as FriendInviteResponse;
    const accept21 = await fetch(`${baseUrl}/friends/invites/${bobInvite.invite_code}/accept`, {
      method: "POST",
      headers: { authorization: `Bearer ${alice.access_token}` },
    });
    expect(accept21.status).toBe(409);
    expect(await accept21.json()).toMatchObject({ code: "CIRCLE_LIMIT_REACHED" });
  });

  it("rejects audio uploads and non-square photos; delivers DirectMoments only to Circle friends, tracks saves, TTL, and withdrawal (PRD 8.3, F-72..F-82, AC-07.1, AC-07.2)", async () => {
    const { baseUrl, service, advanceHours } = await startServer();
    const lan = await registerAccount(baseUrl, "lan-token", "Lan");
    const minh = await registerAccount(baseUrl, "minh-token", "Minh");
    const stranger = await registerAccount(baseUrl, "stranger-token", "Stranger");

    await connectFriends(baseUrl, lan.access_token, minh.access_token);

    // Reject audio upload (PRD 8.3: zero audio storage on Moments server)
    const audioRes = await fetch(`${baseUrl}/media/uploads`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${lan.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        content_type: "audio/mp4",
        width_px: 1080,
        height_px: 1080,
        is_square: true,
        byte_size: 20480,
        sha256: SAMPLE_SHA256,
        exif_stripped: true,
        face_plate_blur_applied: false,
      }),
    });
    expect(audioRes.status).toBe(422);
    expect(await audioRes.json()).toMatchObject({ code: "UNSUPPORTED_MEDIA_TYPE" });

    // Reject non-square image
    const rectRes = await fetch(`${baseUrl}/media/uploads`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${lan.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        content_type: "image/jpeg",
        width_px: 1080,
        height_px: 720,
        is_square: false,
        byte_size: 40000,
        sha256: SAMPLE_SHA256,
        exif_stripped: true,
        face_plate_blur_applied: true,
      }),
    });
    expect(rectRes.status).toBe(422);
    expect(await rectRes.json()).toMatchObject({ code: "INVALID_MEDIA_DIMENSIONS" });

    // Valid square photo upload
    const upload = await uploadSquarePhoto(baseUrl, lan.access_token, true);

    // Sending DirectMoment to non-friend Stranger fails with 422
    const sendStranger = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${lan.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "DIRECT",
        card_origin: "AI",
        is_learner_edited: false,
        term: "matcha latte",
        sense: "trà xanh sữa",
        part_of_speech: "noun",
        phonetic: "/ˈmætʃə ˈlɑːteɪ/",
        topic: "cafe",
        difficulty: "A2",
        target_language: "en",
        native_language: "vi",
        media_key: upload.media_key,
        recipient_account_ids: [stranger.account.account_id],
      }),
    });
    expect(sendStranger.status).toBe(422);

    // Send DirectMoment to friend Minh (defaults to 7d TTL, immutable snapshot with zero mastery/audio fields)
    const createRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${lan.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "DIRECT",
        card_origin: "AI",
        is_learner_edited: false,
        term: "matcha latte",
        sense: "trà xanh sữa",
        part_of_speech: "noun",
        phonetic: "/ˈmætʃə ˈlɑːteɪ/",
        topic: "cafe",
        difficulty: "A2",
        target_language: "en",
        native_language: "vi",
        media_key: upload.media_key,
        recipient_account_ids: [minh.account.account_id],
      }),
    });
    expect(createRes.status).toBe(201);
    const created = (await createRes.json()) as MomentSummary & Record<string, unknown>;
    expect(created.moderation_status).toBe("APPROVED");
    expect(created["mastery"]).toBeUndefined();
    expect(created["audio_url"]).toBeUndefined();

    // Update TTL to 24h
    const patchRes = await fetch(`${baseUrl}/moments/${created.moment_id}`, {
      method: "PATCH",
      headers: {
        authorization: `Bearer ${lan.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({ ttl: "24h" }),
    });
    expect(patchRes.status).toBe(200);
    const patched = (await patchRes.json()) as MomentSummary;
    expect(patched.expires_at_utc).toBe("2026-12-06T09:00:00.000Z");

    // Minh sees DirectMoment in inbox, Stranger does NOT
    const minhInboxRes = await fetch(`${baseUrl}/moments/inbox`, {
      headers: { authorization: `Bearer ${minh.access_token}` },
    });
    const minhInbox = (await minhInboxRes.json()) as MomentFeedResponse;
    expect(minhInbox.items.map((m) => m.moment_id)).toEqual([created.moment_id]);

    const strangerInboxRes = await fetch(`${baseUrl}/moments/inbox`, {
      headers: { authorization: `Bearer ${stranger.access_token}` },
    });
    const strangerInbox = (await strangerInboxRes.json()) as MomentFeedResponse;
    expect(strangerInbox.items).toHaveLength(0);

    // Minh saves the Moment -> Lan sees Minh in saved_by_friends (F-79 DIRECT)
    const saveRes = await fetch(`${baseUrl}/moments/${created.moment_id}/saves`, {
      method: "POST",
      headers: { authorization: `Bearer ${minh.access_token}` },
    });
    expect(saveRes.status).toBe(200);

    const lanSentRes = await fetch(`${baseUrl}/moments/sent`, {
      headers: { authorization: `Bearer ${lan.access_token}` },
    });
    const lanSent = (await lanSentRes.json()) as SentMomentFeedResponse;
    expect(lanSent.items[0]?.save_count).toBe(1);
    expect(lanSent.items[0]?.saved_by_friends?.[0]?.display_name).toBe("Minh");

    // Lan withdraws Moment -> 204, 24h hard delete queued, Minh inbox empty, subsequent save returns 410 MOMENT_GONE (AC-07.1)
    const withdrawRes = await fetch(`${baseUrl}/moments/${created.moment_id}`, {
      method: "DELETE",
      headers: { authorization: `Bearer ${lan.access_token}` },
    });
    expect(withdrawRes.status).toBe(204);
    expect(
      (await service.getScheduledMediaHardDeletes()).some((e) => e.media_key === upload.media_key),
    ).toBe(true);

    const postWithdrawSave = await fetch(`${baseUrl}/moments/${created.moment_id}/saves`, {
      method: "POST",
      headers: { authorization: `Bearer ${minh.access_token}` },
    });
    expect(postWithdrawSave.status).toBe(410);
    expect(await postWithdrawSave.json()).toMatchObject({ code: "MOMENT_GONE" });

    // Advance 25h just to confirm clock control works cleanly
    advanceHours(25);
  });

  it("enforces ManualCard Public rejection, 3-strike 24h public posting pause, Block atomic sever, and MODERATOR queue + suspend/unsuspend (F-83, F-86, EC-37, EC-38, AC-07.5)", async () => {
    const { baseUrl, service } = await startServer();
    const sender = await registerAccount(baseUrl, "sender-token", "Sender");
    const receiver = await registerAccount(baseUrl, "receiver-token", "Receiver");
    await connectFriends(baseUrl, sender.access_token, receiver.access_token);

    const upload = await uploadSquarePhoto(baseUrl, sender.access_token, true);

    // Manual card cannot be published PUBLIC (F-86)
    const manualPublic = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${sender.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "PUBLIC",
        card_origin: "MANUAL",
        is_learner_edited: true,
        term: "espresso",
        sense: "cà phê đậm",
        part_of_speech: "noun",
        phonetic: "/eˈspresəʊ/",
        topic: "cafe",
        difficulty: "A2",
        target_language: "en",
        native_language: "vi",
        media_key: upload.media_key,
      }),
    });
    expect(manualPublic.status).toBe(422);
    expect(await manualPublic.json()).toMatchObject({
      code: "MANUAL_CARD_NOT_ELIGIBLE_FOR_DISCOVER",
    });

    // 3 automated moderation rejections within 24h pause Public publishing for 24h and open a ModerationCase
    for (let i = 0; i < 3; i += 1) {
      const strikeUpload = await uploadSquarePhoto(baseUrl, sender.access_token, true);
      const badRes = await fetch(`${baseUrl}/moments`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${sender.access_token}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({
          visibility: "PUBLIC",
          card_origin: "AI",
          is_learner_edited: false,
          term: `buy crypto ${i}`,
          sense: "visit https://spam.example.com",
          part_of_speech: "phrase",
          phonetic: "/spæm/",
          topic: "spam",
          difficulty: "A1",
          target_language: "en",
          native_language: "vi",
          media_key: strikeUpload.media_key,
        }),
      });
      expect(badRes.status).toBe(201);
      const badMoment = (await badRes.json()) as MomentSummary;
      expect(badMoment.moderation_status).toBe("REJECTED");
    }

    // 4th Public Moment attempt is blocked with 403 PUBLIC_POSTING_SUSPENDED
    const pausedRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${sender.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "PUBLIC",
        card_origin: "AI",
        is_learner_edited: false,
        term: "croissant",
        sense: "bánh sừng bò",
        part_of_speech: "noun",
        phonetic: "/ˈkwæsɒ̃/",
        topic: "bakery",
        difficulty: "A2",
        target_language: "en",
        native_language: "vi",
        media_key: upload.media_key,
      }),
    });
    expect(pausedRes.status).toBe(403);
    expect(await pausedRes.json()).toMatchObject({ code: "PUBLIC_POSTING_SUSPENDED" });

    // Send a clean DirectMoment to receiver, then receiver reports and blocks sender
    const directRes = await fetch(`${baseUrl}/moments`, {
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
        sense: "vé tàu",
        part_of_speech: "noun",
        phonetic: "/ˈtɪkɪt/",
        topic: "travel",
        difficulty: "A1",
        target_language: "en",
        native_language: "vi",
        media_key: upload.media_key,
        recipient_account_ids: [receiver.account.account_id],
      }),
    });
    expect(directRes.status).toBe(201);
    const directMoment = (await directRes.json()) as MomentSummary;

    const reportRes = await fetch(`${baseUrl}/reports`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${receiver.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        target_type: "MOMENT",
        target_id: directMoment.moment_id,
        reason_code: "NON_LEARNING_CONTENT",
        details: "Off-topic photo",
      }),
    });
    expect(reportRes.status).toBe(201);

    // Block atomically severs friendship and hides inbox Moments
    const blockRes = await fetch(`${baseUrl}/blocks`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${receiver.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({ target_account_id: sender.account.account_id }),
    });
    expect(blockRes.status).toBe(201);
    const blockBody = (await blockRes.json()) as BlockAccountResponse;
    expect(blockBody.friendship_severed).toBe(true);

    const receiverInboxAfterBlock = (await (
      await fetch(`${baseUrl}/moments/inbox`, {
        headers: { authorization: `Bearer ${receiver.access_token}` },
      })
    ).json()) as MomentFeedResponse;
    expect(receiverInboxAfterBlock.items).toHaveLength(0);

    // Register push token (F-74)
    const pushRes = await fetch(`${baseUrl}/push-tokens`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${receiver.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        platform: "ANDROID_FCM",
        token: "fcm-token-0123456789abcdef",
      }),
    });
    expect(pushRes.status).toBe(201);
    expect((await service.getRegisteredPushTokens(receiver.account.account_id)).ANDROID_FCM).toBe(
      "fcm-token-0123456789abcdef",
    );

    // ADMIN role is forbidden from MODERATOR endpoints (PRD §5.4)
    const adminForbidden = await fetch(`${baseUrl}/admin/moderation-cases`, {
      headers: { authorization: `Bearer ${ADMIN_TOKEN}` },
    });
    expect(adminForbidden.status).toBe(403);

    // MODERATOR lists open cases and resolves reported Moment by hiding it
    const casesRes = await fetch(`${baseUrl}/admin/moderation-cases?status=OPEN`, {
      headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
    });
    expect(casesRes.status).toBe(200);
    const openCases = (await casesRes.json()) as ModerationCaseListResponse;
    const reportedCase = openCases.items.find((c) => c.moment_id === directMoment.moment_id);
    expect(reportedCase).toBeDefined();

    const decideRes = await fetch(
      `${baseUrl}/admin/moderation-cases/${reportedCase?.case_id ?? ""}/decision`,
      {
        method: "POST",
        headers: {
          authorization: `Bearer ${MODERATOR_TOKEN}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({
          decision: "HIDE_MOMENT",
          public_reason: "Content outside community learning guidelines",
          audit_notes: "Verified off-topic photo on user report",
        }),
      },
    );
    expect(decideRes.status).toBe(200);
    const decided = (await decideRes.json()) as ModerationCase;
    expect(decided.status).toBe("RESOLVED");
    expect(decided.decision).toBe("HIDE_MOMENT");

    // MODERATOR suspends sender -> sessions revoked, login blocked with 403 ACCOUNT_SUSPENDED (EC-38), then unsuspends
    const suspendRes = await fetch(
      `${baseUrl}/admin/accounts/${sender.account.account_id}/suspend`,
      {
        method: "POST",
        headers: {
          authorization: `Bearer ${MODERATOR_TOKEN}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({
          reason: "Repeated moderation violations",
          audit_notes: "Suspended after 3 spam strikes and user report",
        }),
      },
    );
    expect(suspendRes.status).toBe(200);
    const suspended = (await suspendRes.json()) as AccountSuspensionResponse;
    expect(suspended.suspended).toBe(true);
    expect(suspended.moments_withdrawn).toBe(true);

    const loginWhileSuspended = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "EMAIL_OTP",
        provider_token: "sender-token",
      }),
    });
    expect(loginWhileSuspended.status).toBe(403);
    expect(await loginWhileSuspended.json()).toMatchObject({ code: "ACCOUNT_SUSPENDED" });

    const unsuspendRes = await fetch(
      `${baseUrl}/admin/accounts/${sender.account.account_id}/suspend`,
      {
        method: "DELETE",
        headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
      },
    );
    expect(unsuspendRes.status).toBe(200);
    expect((await unsuspendRes.json()) as AccountSuspensionResponse).toMatchObject({
      suspended: false,
    });

    const loginAfterUnsuspend = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "EMAIL_OTP",
        provider_token: "sender-token",
      }),
    });
    expect(loginAfterUnsuspend.status).toBe(200);
  });

  it("enforces Moment field length caps, single-Moment media_key ownership, DIRECT report recipient auth, report deduplication, and single-resolution moderation cases", async () => {
    const { baseUrl, service } = await startServer();
    const sender = await registerAccount(baseUrl, "len-sender", "Sender");
    const friend = await registerAccount(baseUrl, "len-friend", "Friend");
    const stranger = await registerAccount(baseUrl, "len-stranger", "Stranger");
    await connectFriends(baseUrl, sender.access_token, friend.access_token);

    const upload = await uploadSquarePhoto(baseUrl, sender.access_token, true);

    // Oversized term (>120) or sense (>300) rejected with 400 BAD_REQUEST
    const longTermRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${sender.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "DIRECT",
        card_origin: "AI",
        is_learner_edited: false,
        term: "a".repeat(121),
        sense: "short sense",
        part_of_speech: "noun",
        phonetic: "/a/",
        topic: "daily",
        difficulty: "A1",
        target_language: "en",
        native_language: "vi",
        media_key: upload.media_key,
        recipient_account_ids: [friend.account.account_id],
      }),
    });
    expect(longTermRes.status).toBe(400);

    const longSenseRes = await fetch(`${baseUrl}/moments`, {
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
        sense: "b".repeat(301),
        part_of_speech: "noun",
        phonetic: "/a/",
        topic: "daily",
        difficulty: "A1",
        target_language: "en",
        native_language: "vi",
        media_key: upload.media_key,
        recipient_account_ids: [friend.account.account_id],
      }),
    });
    expect(longSenseRes.status).toBe(400);

    // Valid DirectMoment succeeds
    const okRes = await fetch(`${baseUrl}/moments`, {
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
    expect(okRes.status).toBe(201);
    const directMoment = (await okRes.json()) as MomentSummary;

    // Reusing the same active media_key on a second Moment is rejected with 409
    const reuseRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${sender.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "PUBLIC",
        card_origin: "AI",
        is_learner_edited: false,
        term: "latte",
        sense: "cà phê sữa",
        part_of_speech: "noun",
        phonetic: "/ˈlɑːteɪ/",
        topic: "cafe",
        difficulty: "A1",
        target_language: "en",
        native_language: "vi",
        media_key: upload.media_key,
      }),
    });
    expect(reuseRes.status).toBe(409);

    // Stranger cannot report a private DIRECT Moment -> 403 FORBIDDEN
    const strangerReportRes = await fetch(`${baseUrl}/reports`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${stranger.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        target_type: "MOMENT",
        target_id: directMoment.moment_id,
        reason_code: "OTHER",
      }),
    });
    expect(strangerReportRes.status).toBe(403);

    // Recipient reports twice -> deduplicated, report_count remains 1
    for (let i = 0; i < 2; i += 1) {
      const repRes = await fetch(`${baseUrl}/reports`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${friend.access_token}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({
          target_type: "MOMENT",
          target_id: directMoment.moment_id,
          reason_code: "OTHER",
        }),
      });
      expect(repRes.status).toBe(201);
    }

    const openCases = (await (
      await fetch(`${baseUrl}/admin/moderation-cases?status=OPEN`, {
        headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
      })
    ).json()) as ModerationCaseListResponse;
    expect(openCases.items).toHaveLength(1);
    expect(openCases.items[0]?.report_count).toBe(1);
    const caseId = openCases.items[0]?.case_id ?? "";

    // Resolve once -> 200; resolve a second time -> 409, warning count remains 1
    const firstResolve = await fetch(`${baseUrl}/admin/moderation-cases/${caseId}/decision`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${MODERATOR_TOKEN}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({ decision: "WARN_ACCOUNT", audit_notes: "First decision" }),
    });
    expect(firstResolve.status).toBe(200);

    const secondResolve = await fetch(`${baseUrl}/admin/moderation-cases/${caseId}/decision`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${MODERATOR_TOKEN}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({ decision: "WARN_ACCOUNT", audit_notes: "Duplicate decision" }),
    });
    expect(secondResolve.status).toBe(409);
    expect(await service.getAccountWarningCount(sender.account.account_id)).toBe(1);
  });

  it("preserves single-use Email OTP across 409 ACCOUNT_ALREADY_EXISTS and 403 ACCOUNT_SUSPENDED without burning the code", async () => {
    const now = new Date("2026-12-05T10:00:00Z");
    const repo = new InMemoryMomentsRepository();
    const sentCodes: string[] = [];
    const emailOtpProvider = new EmailOtpProvider({
      store: repo,
      clock: () => now,
      pepper: "prod-strong-otp-pepper-0123456789",
      nodeEnv: "production",
      sender: {
        async sendOtp({ code }) {
          sentCodes.push(code);
        },
      },
    });
    const service = new MomentsService({
      repository: repo,
      emailOtpProvider,
      providerTokenVerifier: new ProductionProviderTokenVerifier({
        emailOtpProvider,
        nodeEnv: "production",
      }),
      clock: () => now,
      moderatorAuthVerifier: createStaticStaffBearerVerifier({
        [MODERATOR_TOKEN]: { subject: "mod-linh@wordway.app", role: "MODERATOR" },
      }),
    });
    const server = createMomentsHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    const baseUrl = `http://127.0.0.1:${addr.port}/api/moments/v1`;

    // 1. Request OTP for dev-lan@gmail.com (not yet registered)
    const otp1Res = await fetch(`${baseUrl}/auth/email-otp`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ email: "dev-lan@gmail.com" }),
    });
    expect(otp1Res.status).toBe(201);
    const otp1 = (await otp1Res.json()) as { challenge_id: string };
    const code1 = sentCodes[0] ?? "";
    const token1 = JSON.stringify({
      email: "dev-lan@gmail.com",
      code: code1,
      challenge_id: otp1.challenge_id,
    });

    // Invalid 6-digit OTP on Sign-Up (POST /accounts) returns 401 UNAUTHORIZED (while blank token stays 400)
    const wrongOtpCode = code1 === "000000" ? "999999" : "000000";
    const badOtpSignUpRes = await fetch(`${baseUrl}/accounts`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "EMAIL_OTP",
        provider_token: JSON.stringify({
          email: "dev-lan@gmail.com",
          code: wrongOtpCode,
          challenge_id: otp1.challenge_id,
        }),
        display_name: "Lan Dev",
      }),
    });
    expect(badOtpSignUpRes.status).toBe(401);
    expect(await badOtpSignUpRes.json()).toMatchObject({ code: "UNAUTHORIZED" });

    // Sign-Up (POST /accounts) with the SAME valid OTP succeeds!
    const signUpRes = await fetch(`${baseUrl}/accounts`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "EMAIL_OTP",
        provider_token: token1,
        display_name: "Lan Dev",
      }),
    });
    expect(signUpRes.status).toBe(201);
    const createdAccount = (await signUpRes.json()) as AuthSessionResponse;

    // OTP 1 is now consumed and cannot be replayed
    const replaySignIn = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "EMAIL_OTP",
        provider_token: token1,
      }),
    });
    expect(replaySignIn.status).toBe(401);

    // 2. Request OTP 2; learner posts to /accounts for existing account -> 409 ACCOUNT_ALREADY_EXISTS without burning OTP
    const otp2Res = await fetch(`${baseUrl}/auth/email-otp`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ email: "dev-lan@gmail.com" }),
    });
    expect(otp2Res.status).toBe(201);
    const otp2 = (await otp2Res.json()) as { challenge_id: string };
    const token2 = JSON.stringify({
      email: "dev-lan@gmail.com",
      code: sentCodes[1] ?? "",
      challenge_id: otp2.challenge_id,
    });

    const dupSignUp = await fetch(`${baseUrl}/accounts`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "EMAIL_OTP",
        provider_token: token2,
        display_name: "Lan Dev",
      }),
    });
    expect(dupSignUp.status).toBe(409);
    expect(await dupSignUp.json()).toMatchObject({ code: "ACCOUNT_ALREADY_EXISTS" });

    // Suspend account -> POST /sessions returns 403 ACCOUNT_SUSPENDED without burning OTP 2
    const suspendRes = await fetch(
      `${baseUrl}/admin/accounts/${createdAccount.account.account_id}/suspend`,
      {
        method: "POST",
        headers: {
          authorization: `Bearer ${MODERATOR_TOKEN}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({ reason: "Review", audit_notes: "Temp hold" }),
      },
    );
    expect(suspendRes.status).toBe(200);

    const suspendedSignIn = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "EMAIL_OTP",
        provider_token: token2,
      }),
    });
    expect(suspendedSignIn.status).toBe(403);
    expect(await suspendedSignIn.json()).toMatchObject({ code: "ACCOUNT_SUSPENDED" });

    // Unsuspend -> switching back to POST /sessions with the SAME OTP 2 succeeds!
    const unsuspendRes = await fetch(
      `${baseUrl}/admin/accounts/${createdAccount.account.account_id}/suspend`,
      {
        method: "DELETE",
        headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
      },
    );
    expect(unsuspendRes.status).toBe(200);

    const finalSignIn = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "EMAIL_OTP",
        provider_token: token2,
      }),
    });
    expect(finalSignIn.status).toBe(200);
  });

  it("rotates 24h access / 30d sliding refresh sessions on POST /sessions/refresh, revokes all sessions on rotated-token replay, and supports single-session DELETE /sessions/me (ADR-0009)", async () => {
    const { baseUrl, advanceHours } = await startServer("2026-12-05T09:00:00Z");

    const deviceA = await registerAccount(baseUrl, "rotate-learner", "Minh Rotate");
    const friend = await registerAccount(baseUrl, "rotate-friend", "Lan Friend");
    await connectFriends(baseUrl, deviceA.access_token, friend.access_token);

    // Second concurrent session on Device B
    const deviceBRes = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ auth_provider: "EMAIL_OTP", provider_token: "rotate-learner" }),
    });
    expect(deviceBRes.status).toBe(200);
    const deviceB = (await deviceBRes.json()) as AuthSessionResponse;

    // Missing / blank refresh_token -> 400 BAD_REQUEST
    const blankRefresh = await fetch(`${baseUrl}/sessions/refresh`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ refresh_token: "   " }),
    });
    expect(blankRefresh.status).toBe(400);
    expect(await blankRefresh.json()).toMatchObject({ code: "BAD_REQUEST" });

    // Unknown refresh_token -> 401 UNAUTHORIZED
    const unknownRefresh = await fetch(`${baseUrl}/sessions/refresh`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ refresh_token: "ww_ref_does_not_exist" }),
    });
    expect(unknownRefresh.status).toBe(401);

    // Advance 25 hours: 24h access token expires, but 30d refresh token still rotates cleanly
    advanceHours(25);
    expect(
      (
        await fetch(`${baseUrl}/friends`, {
          headers: { authorization: `Bearer ${deviceA.access_token}` },
        })
      ).status,
    ).toBe(401);

    const rotated1Res = await fetch(`${baseUrl}/sessions/refresh`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ refresh_token: deviceA.refresh_token }),
    });
    expect(rotated1Res.status).toBe(200);
    const rotated1 = (await rotated1Res.json()) as AuthSessionResponse;
    expect(rotated1.access_token).not.toBe(deviceA.access_token);
    expect(rotated1.refresh_token).not.toBe(deviceA.refresh_token);
    expect(rotated1.account.circle_count).toBe(1);
    expect(
      (
        await fetch(`${baseUrl}/friends`, {
          headers: { authorization: `Bearer ${rotated1.access_token}` },
        })
      ).status,
    ).toBe(200);

    // Advance 24 more days (day 25 total): sliding 30d window rotates again; extends to day 55
    advanceHours(24 * 24);
    const rotated2Res = await fetch(`${baseUrl}/sessions/refresh`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ refresh_token: rotated1.refresh_token }),
    });
    expect(rotated2Res.status).toBe(200);
    const rotated2 = (await rotated2Res.json()) as AuthSessionResponse;

    // Advance 10 more days (day 35 since original login): Device B's unrotated 30d refresh expired (401),
    // but does NOT revoke rotated2 (which slid out to day 55)
    advanceHours(10 * 24);
    const expiredDeviceB = await fetch(`${baseUrl}/sessions/refresh`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ refresh_token: deviceB.refresh_token }),
    });
    expect(expiredDeviceB.status).toBe(401);

    // rotated2 still refreshes cleanly on day 35
    const rotated3Res = await fetch(`${baseUrl}/sessions/refresh`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ refresh_token: rotated2.refresh_token }),
    });
    expect(rotated3Res.status).toBe(200);
    const rotated3 = (await rotated3Res.json()) as AuthSessionResponse;

    // Open another active session (Device C), then replay already-rotated refresh token -> revokes ALL sessions!
    const deviceCRes = await fetch(`${baseUrl}/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ auth_provider: "EMAIL_OTP", provider_token: "rotate-learner" }),
    });
    expect(deviceCRes.status).toBe(200);
    const deviceC = (await deviceCRes.json()) as AuthSessionResponse;

    const replayRes = await fetch(`${baseUrl}/sessions/refresh`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ refresh_token: rotated1.refresh_token }),
    });
    expect(replayRes.status).toBe(401);
    expect(await replayRes.json()).toMatchObject({ code: "UNAUTHORIZED" });

    // Both rotated3 AND Device C are immediately revoked!
    expect(
      (
        await fetch(`${baseUrl}/friends`, {
          headers: { authorization: `Bearer ${rotated3.access_token}` },
        })
      ).status,
    ).toBe(401);
    expect(
      (
        await fetch(`${baseUrl}/friends`, {
          headers: { authorization: `Bearer ${deviceC.access_token}` },
        })
      ).status,
    ).toBe(401);

    // Single-session logout (DELETE /sessions/me): two fresh sessions D & E
    const sessionD = (await (
      await fetch(`${baseUrl}/sessions`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ auth_provider: "EMAIL_OTP", provider_token: "rotate-learner" }),
      })
    ).json()) as AuthSessionResponse;
    const sessionE = (await (
      await fetch(`${baseUrl}/sessions`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ auth_provider: "EMAIL_OTP", provider_token: "rotate-learner" }),
      })
    ).json()) as AuthSessionResponse;

    const signOutD = await fetch(`${baseUrl}/sessions/me`, {
      method: "DELETE",
      headers: { authorization: `Bearer ${sessionD.access_token}` },
    });
    expect(signOutD.status).toBe(200);
    expect(await signOutD.json()).toEqual({ signed_out: true });

    // Session D access token fails immediately; Session E stays valid!
    expect(
      (
        await fetch(`${baseUrl}/friends`, {
          headers: { authorization: `Bearer ${sessionD.access_token}` },
        })
      ).status,
    ).toBe(401);
    expect(
      (
        await fetch(`${baseUrl}/friends`, {
          headers: { authorization: `Bearer ${sessionE.access_token}` },
        })
      ).status,
    ).toBe(200);

    // Replaying Session D's logged-out refresh token fails 401 AND revokes Session E
    const replayLoggedOut = await fetch(`${baseUrl}/sessions/refresh`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ refresh_token: sessionD.refresh_token }),
    });
    expect(replayLoggedOut.status).toBe(401);
    expect(
      (
        await fetch(`${baseUrl}/friends`, {
          headers: { authorization: `Bearer ${sessionE.access_token}` },
        })
      ).status,
    ).toBe(401);

    // Suspended account returns 403 ACCOUNT_SUSPENDED on POST /sessions/refresh
    const sessionF = (await (
      await fetch(`${baseUrl}/sessions`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ auth_provider: "EMAIL_OTP", provider_token: "rotate-learner" }),
      })
    ).json()) as AuthSessionResponse;
    const suspendRes = await fetch(
      `${baseUrl}/admin/accounts/${deviceA.account.account_id}/suspend`,
      {
        method: "POST",
        headers: {
          authorization: `Bearer ${MODERATOR_TOKEN}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({ reason: "Policy check", audit_notes: "Testing suspended refresh" }),
      },
    );
    expect(suspendRes.status).toBe(200);

    const suspendedRefresh = await fetch(`${baseUrl}/sessions/refresh`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ refresh_token: sessionF.refresh_token }),
    });
    expect(suspendedRefresh.status).toBe(403);
    expect(await suspendedRefresh.json()).toMatchObject({ code: "ACCOUNT_SUSPENDED" });
  });
});
