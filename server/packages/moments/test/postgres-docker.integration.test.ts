import { createHash, randomUUID } from "node:crypto";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import {
  createIoRedisNonceReplayClient,
  createIoRedisRateLimitClient,
  createPgSqlExecutor,
  EmailOtpProvider,
  PostgresMomentsRepository,
  RedisMomentsRateLimiter,
  RedisNonceReplayStore,
  runMomentsMigrations,
} from "../src/index.js";
import type {
  PersistedAccountRecord,
  PersistedMediaUploadRecord,
  PersistedMomentRecord,
  PersistedSessionRecord,
  SqlExecutor,
} from "../src/index.js";

const dbUrl = process.env["WORDWAY_TEST_DATABASE_URL"]?.trim() ?? "";
const redisUrl = process.env["WORDWAY_TEST_REDIS_URL"]?.trim() ?? "";

if (!dbUrl) {
  throw new Error(
    "WORDWAY_TEST_DATABASE_URL is required to run postgres-docker.integration.ts (boot Docker Postgres first).",
  );
}

const FIXED_NOW_MS = Date.parse("2026-12-05T12:00:00.000Z");

function makeAccount(
  accountId: string,
  subject: string,
  displayName: string,
  dateOfBirth = "2001-03-10",
): PersistedAccountRecord {
  return {
    accountId,
    provider: "EMAIL_OTP",
    providerSubject: subject,
    displayName,
    dateOfBirth,
    discoverEnabled: false,
    status: "ACTIVE",
    warningCount: 0,
    publicPostingSuspendedUntilMs: null,
    rejectionTimestampsMs: [],
    createdAtMs: FIXED_NOW_MS,
    updatedAtMs: FIXED_NOW_MS,
    deletedAtMs: null,
  };
}

function makeSession(accountId: string, saltHex: string): PersistedSessionRecord {
  const cleanHex = saltHex.toLowerCase().replace(/[^0-9a-f]/g, "");
  return {
    sessionId: randomUUID(),
    accountId,
    accessTokenHash: `${cleanHex}a`.padEnd(64, "0").slice(0, 64),
    refreshTokenHash: `${cleanHex}b`.padEnd(64, "1").slice(0, 64),
    expiresAtMs: FIXED_NOW_MS + 24 * 60 * 60 * 1000,
    refreshExpiresAtMs: FIXED_NOW_MS + 30 * 24 * 60 * 60 * 1000,
    rotatedAtMs: null,
    revokedAtMs: null,
    createdAtMs: FIXED_NOW_MS,
  };
}

describe("Docker PostgreSQL & Redis real concurrency + migration invariants (#86)", () => {
  let poolA: SqlExecutor;
  let poolB: SqlExecutor;
  let repoA: PostgresMomentsRepository;
  let repoB: PostgresMomentsRepository;

  beforeAll(() => {
    poolA = createPgSqlExecutor(dbUrl);
    poolB = createPgSqlExecutor(dbUrl);
    repoA = new PostgresMomentsRepository(poolA);
    repoB = new PostgresMomentsRepository(poolB);
  });

  afterAll(async () => {
    await Promise.allSettled([poolA.close?.(), poolB.close?.()]);
  });

  it("applies 001 + 002 + 003 migrations concurrently under pg_advisory_lock without 23505 races and enforces hardened schema indexes", async () => {
    const [resA, resB] = await Promise.all([
      runMomentsMigrations(poolA),
      runMomentsMigrations(poolB),
    ]);

    const totalApplied = [...resA.applied, ...resB.applied].sort();
    expect(totalApplied).toEqual([
      "001_moments_init",
      "002_moments_hardening",
      "003_moments_sessions_refresh",
    ]);

    // Subsequent run is a clean idempotent no-op
    const resC = await runMomentsMigrations(poolA);
    expect(resC.applied).toEqual([]);
    expect(resC.skipped).toEqual([
      "001_moments_init",
      "002_moments_hardening",
      "003_moments_sessions_refresh",
    ]);

    // Verify catalog indexes & constraints from 002_moments_hardening.sql and 003_moments_sessions_refresh.sql
    const indexes = await poolA.query<{ indexname: string; indexdef: string }>(
      `SELECT indexname, indexdef FROM pg_indexes WHERE schemaname = 'public' AND indexname IN ($1, $2, $3, $4, $5, $6)`,
      [
        "idx_moderation_cases_open_moment",
        "idx_moments_active_media_key",
        "idx_moments_media_key",
        "idx_moments_media_key_withdrawn",
        "sessions_refresh_token_hash_key",
        "idx_sessions_active_refresh_expiry",
      ],
    );
    const byName = new Map(indexes.rows.map((r) => [r.indexname, r.indexdef]));
    expect(byName.get("idx_moderation_cases_open_moment")).toContain("CREATE UNIQUE INDEX");
    expect(byName.get("idx_moments_active_media_key")).toContain("CREATE UNIQUE INDEX");
    expect(byName.get("idx_moments_media_key")).toBeDefined();
    expect(byName.get("idx_moments_media_key_withdrawn")).toBeDefined();
    expect(byName.get("sessions_refresh_token_hash_key")).toContain("CREATE UNIQUE INDEX");
    expect(byName.get("idx_sessions_active_refresh_expiry")).toBeDefined();

    const sessionCols = await poolA.query<{ column_name: string; is_nullable: string }>(
      `SELECT column_name, is_nullable
       FROM information_schema.columns
       WHERE table_schema = 'public' AND table_name = 'sessions'
         AND column_name IN ('refresh_expires_at', 'rotated_at')`,
    );
    const colNullable = new Map(sessionCols.rows.map((r) => [r.column_name, r.is_nullable]));
    expect(colNullable.get("refresh_expires_at")).toBe("NO");
    expect(colNullable.get("rotated_at")).toBe("YES");

    const droppedConstraint = await poolA.query<{ conname: string }>(
      `SELECT conname FROM pg_constraint WHERE conname = 'blocks_unique_pair'`,
    );
    expect(droppedConstraint.rows).toHaveLength(0);
  });

  it("pings PostgreSQL, maps concurrent 23505 provider races to DUPLICATE_PROVIDER_IDENTITY, and preserves exact date_of_birth under Asia/Ho_Chi_Minh", async () => {
    expect(await repoA.ping()).toBe(true);

    const id1 = randomUUID();
    const id2 = randomUUID();
    const dupSubject = `email:dup-race-${randomUUID()}@wordway.app`;

    const [r1, r2] = await Promise.all([
      repoA.createAccountWithSession(
        makeAccount(id1, dupSubject, "Linh One", "2001-03-10"),
        makeSession(id1, id1.replace(/-/g, "")),
      ),
      repoB.createAccountWithSession(
        makeAccount(id2, dupSubject, "Linh Two", "2001-03-10"),
        makeSession(id2, id2.replace(/-/g, "")),
      ),
    ]);

    const successes = [r1, r2].filter((r) => r.ok);
    const failures = [r1, r2].filter((r) => !r.ok);
    expect(successes).toHaveLength(1);
    expect(failures).toHaveLength(1);
    expect(failures[0]).toEqual({ ok: false, reason: "DUPLICATE_PROVIDER_IDENTITY" });

    const winnerId = r1.ok ? id1 : id2;
    const loaded = await repoA.findAccountById(winnerId);
    expect(loaded?.dateOfBirth).toBe("2001-03-10");
  });

  it("prevents double invite redemption and 20-friend Circle cap (EC-40) bypass under concurrent PostgreSQL transactions", async () => {
    const createPersistedAccount = async (label: string): Promise<string> => {
      const id = randomUUID();
      const res = await repoA.createAccountWithSession(
        makeAccount(id, `email:${label}-${id}@wordway.app`, label),
        makeSession(id, id.replace(/-/g, "")),
      );
      expect(res.ok).toBe(true);
      return id;
    };

    // Scenario A: single invite code raced by two acceptors
    const inviter1 = await createPersistedAccount("inviter-single");
    const accA = await createPersistedAccount("acc-single-a");
    const accB = await createPersistedAccount("acc-single-b");
    const singleCode = `ww${randomUUID().replace(/-/g, "").slice(0, 10)}`;
    await repoA.saveFriendInvite({
      code: singleCode,
      inviterAccountId: inviter1,
      expiresAtMs: FIXED_NOW_MS + 60_000,
      usedByAccountId: null,
      usedAtMs: null,
      createdAtMs: FIXED_NOW_MS,
    });

    const [single1, single2] = await Promise.all([
      repoA.acceptFriendInviteAtomic({
        code: singleCode,
        accepterAccountId: accA,
        friendshipId: randomUUID(),
        nowMs: FIXED_NOW_MS,
        circleLimit: 20,
      }),
      repoB.acceptFriendInviteAtomic({
        code: singleCode,
        accepterAccountId: accB,
        friendshipId: randomUUID(),
        nowMs: FIXED_NOW_MS,
        circleLimit: 20,
      }),
    ]);
    const singleStatuses = [single1.status, single2.status].sort();
    expect(singleStatuses).toEqual(["INVITE_INVALID", "OK"]);
    expect(await repoA.countFriendsForAccount(inviter1)).toBe(1);

    // Scenario B: inviter at 19 friends, TWO distinct invites raced simultaneously -> EC-40 cap strictly 20
    const inviter2 = await createPersistedAccount("inviter-cap20");
    for (let i = 0; i < 19; i += 1) {
      const friendId = await createPersistedAccount(`friend-${i}`);
      const code = `ww${randomUUID().replace(/-/g, "").slice(0, 10)}`;
      await repoA.saveFriendInvite({
        code,
        inviterAccountId: inviter2,
        expiresAtMs: FIXED_NOW_MS + 60_000,
        usedByAccountId: null,
        usedAtMs: null,
        createdAtMs: FIXED_NOW_MS,
      });
      const accepted = await repoA.acceptFriendInviteAtomic({
        code,
        accepterAccountId: friendId,
        friendshipId: randomUUID(),
        nowMs: FIXED_NOW_MS,
        circleLimit: 20,
      });
      expect(accepted.status).toBe("OK");
    }
    expect(await repoA.countFriendsForAccount(inviter2)).toBe(19);

    const cand20 = await createPersistedAccount("cand-20");
    const cand21 = await createPersistedAccount("cand-21");
    const code20 = `ww${randomUUID().replace(/-/g, "").slice(0, 10)}`;
    const code21 = `ww${randomUUID().replace(/-/g, "").slice(0, 10)}`;
    await repoA.saveFriendInvite({
      code: code20,
      inviterAccountId: inviter2,
      expiresAtMs: FIXED_NOW_MS + 60_000,
      usedByAccountId: null,
      usedAtMs: null,
      createdAtMs: FIXED_NOW_MS,
    });
    await repoA.saveFriendInvite({
      code: code21,
      inviterAccountId: inviter2,
      expiresAtMs: FIXED_NOW_MS + 60_000,
      usedByAccountId: null,
      usedAtMs: null,
      createdAtMs: FIXED_NOW_MS,
    });

    const [capRes1, capRes2] = await Promise.all([
      repoA.acceptFriendInviteAtomic({
        code: code20,
        accepterAccountId: cand20,
        friendshipId: randomUUID(),
        nowMs: FIXED_NOW_MS,
        circleLimit: 20,
      }),
      repoB.acceptFriendInviteAtomic({
        code: code21,
        accepterAccountId: cand21,
        friendshipId: randomUUID(),
        nowMs: FIXED_NOW_MS,
        circleLimit: 20,
      }),
    ]);
    expect([capRes1.status, capRes2.status].sort()).toEqual(["CIRCLE_LIMIT_REACHED", "OK"]);
    expect(await repoA.countFriendsForAccount(inviter2)).toBe(20);
  });

  it("enforces unique active media_key, atomic concurrent moderation case creation/dedup/resolution, and bounded audit log", async () => {
    const senderId = randomUUID();
    await repoA.createAccountWithSession(
      makeAccount(senderId, `email:sender-mod-${senderId}@wordway.app`, "Sender Mod"),
      makeSession(senderId, senderId.replace(/-/g, "")),
    );

    const uploadId = randomUUID();
    const mediaKey = `moments/${senderId}/${uploadId}.webp`;
    const upload: PersistedMediaUploadRecord = {
      uploadId,
      mediaKey,
      ownerAccountId: senderId,
      contentType: "image/webp",
      widthPx: 512,
      heightPx: 512,
      byteSize: 20480,
      sha256: "b".repeat(64),
      exifStripped: true,
      facePlateBlurApplied: true,
      photoUrl: `https://cdn.wordway.app/${mediaKey}`,
      createdAtMs: FIXED_NOW_MS,
      scheduledForDeletion: false,
    };
    await repoA.saveMediaUpload(upload);

    const makeMoment = (momentId: string): PersistedMomentRecord => ({
      momentId,
      senderAccountId: senderId,
      senderDisplayName: "Sender Mod",
      visibility: "PUBLIC",
      cardOrigin: "AI",
      isLearnerEdited: false,
      term: "cà phê",
      sense: "coffee",
      partOfSpeech: "noun",
      phonetic: "/ˈkɒf.i/",
      topic: "food",
      difficulty: "A1",
      targetLanguage: "en",
      nativeLanguage: "vi",
      mediaKey,
      photoUrl: upload.photoUrl,
      moderationStatus: "APPROVED",
      rejectionReason: null,
      isOfficialSeed: false,
      recipientAccountIds: [],
      createdAtMs: FIXED_NOW_MS,
      approvedAtMs: FIXED_NOW_MS,
      expiresAtMs: null,
      withdrawnAtMs: null,
      lastActivityAtMs: FIXED_NOW_MS,
      savesByAccount: {},
    });

    const m1Id = randomUUID();
    const m2Id = randomUUID();
    const [m1Res, m2Res] = await Promise.all([
      repoA.createMomentWithModerationOutcome({
        moment: makeMoment(m1Id),
      }),
      repoB.createMomentWithModerationOutcome({
        moment: makeMoment(m2Id),
      }),
    ]);
    expect([m1Res.ok, m2Res.ok].sort()).toEqual([false, true]);
    const winnerMomentId = m1Res.ok ? m1Id : m2Id;

    // 10 distinct reporters race to open/increment a moderation case on winnerMomentId
    const reporterIds: string[] = [];
    for (let i = 0; i < 10; i += 1) {
      const rId = randomUUID();
      await repoA.createAccountWithSession(
        makeAccount(rId, `email:rep-${i}-${rId}@wordway.app`, `Reporter ${i}`),
        makeSession(rId, rId.replace(/-/g, "")),
      );
      reporterIds.push(rId);
    }

    const reportResults = await Promise.all(
      reporterIds.map((reporterId, idx) =>
        (idx % 2 === 0 ? repoA : repoB).openOrIncrementModerationCase({
          caseId: randomUUID(),
          momentId: winnerMomentId,
          senderAccountId: senderId,
          nowMs: FIXED_NOW_MS + idx,
          reporterAccountId: reporterId,
          reasonCode: "SPAM_OR_SCAM",
        }),
      ),
    );
    const uniqueCaseIds = new Set(reportResults.map((r) => r.caseId));
    expect(uniqueCaseIds.size).toBe(1);
    const caseId = reportResults[0]?.caseId ?? "";

    // Duplicate report from reporter 0 must not increment count
    const firstReporter = reporterIds[0];
    expect(firstReporter).toBeDefined();
    const dupReport = await repoA.openOrIncrementModerationCase({
      caseId: randomUUID(),
      momentId: winnerMomentId,
      senderAccountId: senderId,
      nowMs: FIXED_NOW_MS + 100,
      reporterAccountId: firstReporter ?? "",
      reasonCode: "SPAM_OR_SCAM",
    });
    expect(dupReport.reportCount).toBe(10);

    // Concurrent resolution: strictly 1 OK and 1 ALREADY_RESOLVED, single warning!
    const [res1, res2] = await Promise.all([
      repoA.resolveModerationCaseAtomic({
        caseId,
        decision: "WARN_ACCOUNT",
        publicReason: "Policy violation",
        nowMs: FIXED_NOW_MS + 200,
        hardDeleteWindowMs: 24 * 60 * 60 * 1000,
        queueId: randomUUID(),
        auditEntry: {
          audit_id: randomUUID(),
          moderator_subject: "mod-a@wordway.app",
          action: "MODERATION_DECISION",
          target_id: caseId,
          detail: "WARN_ACCOUNT",
          audit_notes: "Moderator A decision",
          recorded_at_utc: new Date(FIXED_NOW_MS + 200).toISOString(),
        },
      }),
      repoB.resolveModerationCaseAtomic({
        caseId,
        decision: "WARN_ACCOUNT",
        publicReason: "Policy violation",
        nowMs: FIXED_NOW_MS + 201,
        hardDeleteWindowMs: 24 * 60 * 60 * 1000,
        queueId: randomUUID(),
        auditEntry: {
          audit_id: randomUUID(),
          moderator_subject: "mod-b@wordway.app",
          action: "MODERATION_DECISION",
          target_id: caseId,
          detail: "WARN_ACCOUNT",
          audit_notes: "Moderator B decision",
          recorded_at_utc: new Date(FIXED_NOW_MS + 201).toISOString(),
        },
      }),
    ]);
    expect([res1.status, res2.status].sort()).toEqual(["ALREADY_RESOLVED", "OK"]);

    const updatedSender = await repoA.findAccountById(senderId);
    expect(updatedSender?.warningCount).toBe(1);

    const boundedAudit = await repoA.listModerationAuditLog(1);
    expect(boundedAudit.length).toBeLessThanOrEqual(1);
  });

  it("consumes Email OTP atomically on PostgreSQL under 5-way concurrent replay", async () => {
    let issuedCode = "";
    const otpA = new EmailOtpProvider({
      sender: {
        async sendOtp(payload) {
          issuedCode = payload.code;
        },
      },
      store: repoA,
      clock: () => new Date(FIXED_NOW_MS),
      pepper: "pg-docker-strong-otp-pepper-0123456789",
      nodeEnv: "production",
    });
    const otpB = new EmailOtpProvider({
      sender: { async sendOtp() {} },
      store: repoB,
      clock: () => new Date(FIXED_NOW_MS),
      pepper: "pg-docker-strong-otp-pepper-0123456789",
      nodeEnv: "production",
    });

    const email = `otp-pg-race-${randomUUID()}@wordway.app`;
    await otpA.requestOtp(email);
    expect(issuedCode).toHaveLength(6);

    const results = await Promise.all([
      otpA.verifyToken(`${email}:${issuedCode}`),
      otpB.verifyToken(`${email}:${issuedCode}`),
      otpA.verifyToken(`${email}:${issuedCode}`),
      otpB.verifyToken(`${email}:${issuedCode}`),
      otpA.verifyToken(`${email}:${issuedCode}`),
    ]);
    const winners = results.filter((r) => r !== null);
    expect(winners).toHaveLength(1);
    expect(winners[0]).toEqual({ provider: "EMAIL_OTP", subject: `email:${email}` });
  });

  it("enforces atomic sliding-window rate limits via real Redis Lua EVAL when WORDWAY_TEST_REDIS_URL is set", async () => {
    if (!redisUrl) {
      return;
    }
    const limiter = new RedisMomentsRateLimiter(createIoRedisRateLimitClient(redisUrl), {
      keyPrefix: `wordway:t86:${randomUUID()}:`,
    });
    try {
      expect(await limiter.ping()).toBe(true);
      const key = "accounts:ip:198.51.100.42";
      const now = new Date(FIXED_NOW_MS);
      const results = await Promise.all(
        Array.from({ length: 5 }, () => limiter.check(key, 2, 60_000, now)),
      );
      const allowed = results.filter((r) => r.allowed);
      const blocked = results.filter((r) => !r.allowed);
      expect(allowed).toHaveLength(2);
      expect(blocked).toHaveLength(3);
      for (const b of blocked) {
        expect(b.retryAfterSeconds).toBeGreaterThanOrEqual(1);
      }
    } finally {
      await limiter.close();
    }
  });

  it("enforces ICT 16+ PostgreSQL CHECK constraint, atomic concurrent session refresh rotation/replay revocation, and single-session DELETE /sessions/me (#92)", async () => {
    // 1. ICT 16+ CHECK constraint: 2026-12-04T17:30:00Z == 2026-12-05T00:30:00+07:00
    const ictMidnightPlus30Ms = Date.parse("2026-12-04T17:30:00.000Z");
    const ictAllowedId = randomUUID();
    const ictAllowedRes = await repoA.createAccountWithSession(
      {
        ...makeAccount(ictAllowedId, `email:ict16-${ictAllowedId}@wordway.app`, "ICT 16", "2010-12-05"),
        createdAtMs: ictMidnightPlus30Ms,
        updatedAtMs: ictMidnightPlus30Ms,
      },
      {
        ...makeSession(ictAllowedId, ictAllowedId.replace(/-/g, "")),
        createdAtMs: ictMidnightPlus30Ms,
        expiresAtMs: ictMidnightPlus30Ms + 24 * 60 * 60 * 1000,
        refreshExpiresAtMs: ictMidnightPlus30Ms + 30 * 24 * 60 * 60 * 1000,
      },
    );
    expect(ictAllowedRes).toEqual({ ok: true });

    const ictUnder16Id = randomUUID();
    await expect(
      repoA.createAccountWithSession(
        {
          ...makeAccount(ictUnder16Id, `email:ict15-${ictUnder16Id}@wordway.app`, "ICT 15", "2010-12-06"),
          createdAtMs: ictMidnightPlus30Ms,
          updatedAtMs: ictMidnightPlus30Ms,
        },
        {
          ...makeSession(ictUnder16Id, ictUnder16Id.replace(/-/g, "")),
          createdAtMs: ictMidnightPlus30Ms,
          expiresAtMs: ictMidnightPlus30Ms + 24 * 60 * 60 * 1000,
          refreshExpiresAtMs: ictMidnightPlus30Ms + 30 * 24 * 60 * 60 * 1000,
        },
      ),
    ).rejects.toThrow(/accounts_age_16_plus_check/i);

    // 2. Concurrent refresh race under FOR UPDATE: 1 OK, 1 REPLAY_REVOKED revoking all sessions (including sibling)
    const siblingSess = makeSession(ictAllowedId, randomUUID().replace(/-/g, ""));
    await repoA.saveSession(siblingSess);
    const raceSess = makeSession(ictAllowedId, randomUUID().replace(/-/g, ""));
    await repoA.saveSession(raceSess);

    const nextA = {
      sessionId: randomUUID(),
      accessTokenHash: createHash("sha256").update(`acc-a-${randomUUID()}`).digest("hex"),
      refreshTokenHash: createHash("sha256").update(`ref-a-${randomUUID()}`).digest("hex"),
      expiresAtMs: FIXED_NOW_MS + 24 * 60 * 60 * 1000,
      refreshExpiresAtMs: FIXED_NOW_MS + 30 * 24 * 60 * 60 * 1000,
    };
    const nextB = {
      sessionId: randomUUID(),
      accessTokenHash: createHash("sha256").update(`acc-b-${randomUUID()}`).digest("hex"),
      refreshTokenHash: createHash("sha256").update(`ref-b-${randomUUID()}`).digest("hex"),
      expiresAtMs: FIXED_NOW_MS + 24 * 60 * 60 * 1000,
      refreshExpiresAtMs: FIXED_NOW_MS + 30 * 24 * 60 * 60 * 1000,
    };

    const [rot1, rot2] = await Promise.all([
      repoA.rotateSessionByRefreshToken({
        refreshTokenHash: raceSess.refreshTokenHash,
        nowMs: FIXED_NOW_MS + 1000,
        nextSession: nextA,
      }),
      repoB.rotateSessionByRefreshToken({
        refreshTokenHash: raceSess.refreshTokenHash,
        nowMs: FIXED_NOW_MS + 1001,
        nextSession: nextB,
      }),
    ]);
    expect([rot1.status, rot2.status].sort()).toEqual(["OK", "REPLAY_REVOKED"]);

    // Because replay occurred, sibling + winning rotated session are ALL revoked in PostgreSQL!
    expect(await repoA.findActiveSessionWithAccount(siblingSess.accessTokenHash, FIXED_NOW_MS + 2000)).toBeNull();
    expect(await repoA.findActiveSessionWithAccount(nextA.accessTokenHash, FIXED_NOW_MS + 2000)).toBeNull();
    expect(await repoA.findActiveSessionWithAccount(nextB.accessTokenHash, FIXED_NOW_MS + 2000)).toBeNull();

    // 3. Single-session logout (revokeSessionById) leaves sibling active until logged-out refresh token is replayed
    const sessC = makeSession(ictAllowedId, randomUUID().replace(/-/g, ""));
    const sessD = makeSession(ictAllowedId, randomUUID().replace(/-/g, ""));
    await repoA.saveSession(sessC);
    await repoA.saveSession(sessD);

    expect(await repoA.revokeSessionById(sessC.sessionId, FIXED_NOW_MS + 3000)).toBe(true);
    expect(await repoA.findActiveSessionWithAccount(sessC.accessTokenHash, FIXED_NOW_MS + 3500)).toBeNull();
    expect(await repoA.findActiveSessionWithAccount(sessD.accessTokenHash, FIXED_NOW_MS + 3500)).not.toBeNull();

    const loggedOutReplay = await repoB.rotateSessionByRefreshToken({
      refreshTokenHash: sessC.refreshTokenHash,
      nowMs: FIXED_NOW_MS + 4000,
      nextSession: {
        sessionId: randomUUID(),
        accessTokenHash: createHash("sha256").update(`acc-c-${randomUUID()}`).digest("hex"),
        refreshTokenHash: createHash("sha256").update(`ref-c-${randomUUID()}`).digest("hex"),
        expiresAtMs: FIXED_NOW_MS + 4000 + 24 * 60 * 60 * 1000,
        refreshExpiresAtMs: FIXED_NOW_MS + 4000 + 30 * 24 * 60 * 60 * 1000,
      },
    });
    expect(loggedOutReplay.status).toBe("REPLAY_REVOKED");
    expect(await repoA.findActiveSessionWithAccount(sessD.accessTokenHash, FIXED_NOW_MS + 4500)).toBeNull();
  });

  it("blocks concurrent OAuth provider_nonce replay atomically via real Redis SET PX NX when WORDWAY_TEST_REDIS_URL is set (#92)", async () => {
    if (!redisUrl) {
      return;
    }
    const store = new RedisNonceReplayStore(createIoRedisNonceReplayClient(redisUrl));
    try {
      const nonceHash = createHash("sha256").update(`nonce-${randomUUID()}`, "utf8").digest("hex");
      const googleKey = `wordway:moments:nonce:google:${nonceHash}`;
      const appleKey = `wordway:moments:nonce:apple:${nonceHash}`;

      const results = await Promise.all(
        Array.from({ length: 5 }, () => store.claimNonce(googleKey, 60_000, FIXED_NOW_MS)),
      );
      expect(results.filter(Boolean)).toHaveLength(1);
      expect(results.filter((ok) => !ok)).toHaveLength(4);

      // Distinct provider namespace is independent and succeeds once
      expect(await store.claimNonce(appleKey, 60_000, FIXED_NOW_MS)).toBe(true);
      expect(await store.claimNonce(appleKey, 60_000, FIXED_NOW_MS)).toBe(false);
    } finally {
      await store.close();
    }
  });
});
