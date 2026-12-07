import { randomUUID } from "node:crypto";
import { describe, expect, it } from "vitest";
import {
  InMemoryMomentsRepository,
  PostgresMomentsRepository,
  loadMomentsMigrations,
  runMomentsMigrations,
  type MomentsRepository,
  type SqlExecutor,
  type SqlQueryResult,
} from "../src/index.js";
import { createInMemoryPostgresExecutor } from "./helpers/in-memory-postgres-executor.js";

function createMigrationTrackingExecutor(): {
  sql: SqlExecutor;
  executedStatements: string[];
  appliedRows: Map<string, { version: string; checksum: string; applied_at: string }>;
} {
  const executedStatements: string[] = [];
  const appliedRows = new Map<string, { version: string; checksum: string; applied_at: string }>();

  const sql: SqlExecutor = {
    async query<Row extends Record<string, unknown> = Record<string, unknown>>(
      text: string,
      params: readonly unknown[] = [],
    ): Promise<SqlQueryResult<Row>> {
      const normalized = text.trim();
      executedStatements.push(normalized);

      if (/^SELECT\s+version,\s*checksum\s+FROM\s+schema_migrations/i.test(normalized)) {
        return {
          rows: [...appliedRows.values()].map((r) => ({
            version: r.version,
            checksum: r.checksum,
          })) as unknown as Row[],
          rowCount: appliedRows.size,
        };
      }

      if (/^INSERT\s+INTO\s+schema_migrations/i.test(normalized)) {
        const version = String(params[0] ?? "");
        const checksum = String(params[1] ?? "");
        appliedRows.set(version, {
          version,
          checksum,
          applied_at: new Date().toISOString(),
        });
        return { rows: [], rowCount: 1 };
      }

      return { rows: [], rowCount: 0 };
    },
    async transaction<T>(fn: (tx: SqlExecutor) => Promise<T>): Promise<T> {
      return fn(sql);
    },
  };

  return { sql, executedStatements, appliedRows };
}

describe("Seam A: Moments PostgreSQL SQL migrations & schema invariants", () => {
  it("loads 001_moments_init.sql defining all durable tables, 16+ DOB check, symmetric friendships, square media, and hard-delete queue index", async () => {
    const migrations = await loadMomentsMigrations();
    expect(migrations.map((m) => m.version)).toContain("001_moments_init");

    const init = migrations.find((m) => m.version === "001_moments_init");
    expect(init).toBeDefined();
    const ddl = init?.sql ?? "";

    // All required durable tables
    const requiredTables = [
      "accounts",
      "sessions",
      "email_otp_challenges",
      "friend_invites",
      "friendships",
      "blocks",
      "media_uploads",
      "moments",
      "moment_recipients",
      "moment_saves",
      "push_tokens",
      "moderation_cases",
      "moderation_audit",
      "media_hard_delete_queue",
    ];
    for (const table of requiredTables) {
      expect(ddl, `Missing CREATE TABLE for ${table}`).toMatch(
        new RegExp(`CREATE\\s+TABLE\\s+IF\\s+NOT\\s+EXISTS\\s+${table}\\b`, "i"),
      );
    }

    // 16+ DOB constraint and provider allowlist (no SMS) on accounts
    expect(ddl).toMatch(/date_of_birth\s+DATE\s+NOT\s+NULL/i);
    expect(ddl).toMatch(/INTERVAL\s+'16 years'/i);
    expect(ddl).toMatch(/provider\s+TEXT\s+NOT\s+NULL\s+CHECK\s*\(\s*provider\s+IN\s*\(\s*'EMAIL_OTP',\s*'GOOGLE',\s*'APPLE'\s*\)\s*\)/i);
    expect(ddl).not.toMatch(/SMS_OTP/i);

    // Symmetric Circle canonical ordering & uniqueness on friendships (ADR-0004)
    expect(ddl).toMatch(/CHECK\s*\(\s*account_a\s*<\s*account_b\s*\)/i);
    expect(ddl).toMatch(/UNIQUE\s*\(\s*account_a\s*,\s*account_b\s*\)/i);

    // Square-only photo dimensions & face/plate blur column on media_uploads (PRD 8.3)
    expect(ddl).toMatch(/CHECK\s*\(\s*width_px\s*=\s*height_px\s*\)/i);
    expect(ddl).toMatch(/face_plate_blur_applied\s+BOOLEAN\s+NOT\s+NULL/i);
    expect(ddl).toMatch(/content_type\s+TEXT\s+NOT\s+NULL\s+CHECK\s*\(\s*content_type\s+IN\s*\(\s*'image\/webp',\s*'image\/jpeg'\s*\)\s*\)/i);

    // Moments visibility, card_origin, ManualCard+PUBLIC ban, moderation_status, lifecycle timestamps
    expect(ddl).toMatch(/visibility\s+TEXT\s+NOT\s+NULL\s+CHECK\s*\(\s*visibility\s+IN\s*\(\s*'DIRECT',\s*'PUBLIC'\s*\)\s*\)/i);
    expect(ddl).toMatch(/card_origin\s+TEXT\s+NOT\s+NULL\s+CHECK\s*\(\s*card_origin\s+IN\s*\(\s*'AI',\s*'MANUAL',\s*'MOMENT'\s*\)\s*\)/i);
    expect(ddl).toMatch(/NOT\s*\(\s*visibility\s*=\s*'PUBLIC'\s+AND\s+card_origin\s*=\s*'MANUAL'\s*\)/i);
    expect(ddl).toMatch(/last_active_at\s+TIMESTAMPTZ/i);
    expect(ddl).toMatch(/withdrawn_at\s+TIMESTAMPTZ/i);

    // Hard-delete queue indexed on delete_after_at
    expect(ddl).toMatch(/CREATE\s+INDEX\s+IF\s+NOT\s+EXISTS\s+\w+\s+ON\s+media_hard_delete_queue\s*\(\s*delete_after_at\s*\)/i);
  });

  it("applies migrations idempotently and fails fast on checksum drift", async () => {
    const { sql, appliedRows } = createMigrationTrackingExecutor();

    const firstRun = await runMomentsMigrations(sql);
    expect(firstRun.applied).toEqual(["001_moments_init"]);
    expect(firstRun.skipped).toEqual([]);
    expect(appliedRows.has("001_moments_init")).toBe(true);

    const secondRun = await runMomentsMigrations(sql);
    expect(secondRun.applied).toEqual([]);
    expect(secondRun.skipped).toEqual(["001_moments_init"]);

    // Tamper stored checksum -> must throw checksum mismatch error
    const tampered = appliedRows.get("001_moments_init");
    if (tampered) {
      appliedRows.set("001_moments_init", { ...tampered, checksum: "0".repeat(64) });
    }
    await expect(runMomentsMigrations(sql)).rejects.toThrow(/checksum mismatch/i);
  });
});

function runRepositoryContractSuite(
  label: string,
  createRepo: () => Promise<{ repo: MomentsRepository; inspectPg?: () => ReturnType<typeof createInMemoryPostgresExecutor> }>,
): void {
  describe(`Seam B: MomentsRepository contract (${label})`, () => {
    it("persists 16+ accounts with atomic sessions, single-use invite acceptance with canonical friendships, and atomic block+sever", async () => {
      const { repo, inspectPg } = await createRepo();
      const nowMs = Date.parse("2026-12-05T09:00:00Z");

      // Deliberately choose UUIDs where aliceId > bobId to prove canonical ordering (account_a < account_b)
      const aliceId = "ffffffff-0000-4000-8000-000000000002";
      const bobId = "00000000-0000-4000-8000-000000000001";
      const aliceAccessHash = "a".repeat(64);
      const bobAccessHash = "1".repeat(64);

      const aliceCreated = await repo.createAccountWithSession(
        {
          accountId: aliceId,
          provider: "GOOGLE",
          providerSubject: "google:alice-sub",
          displayName: "Alice",
          dateOfBirth: "2002-05-10",
          discoverEnabled: true,
          status: "ACTIVE",
          warningCount: 0,
          publicPostingSuspendedUntilMs: null,
          rejectionTimestampsMs: [],
          createdAtMs: nowMs,
          updatedAtMs: nowMs,
          deletedAtMs: null,
        },
        {
          sessionId: randomUUID(),
          accountId: aliceId,
          accessTokenHash: aliceAccessHash,
          refreshTokenHash: "b".repeat(64),
          expiresAtMs: nowMs + 86_400_000,
          createdAtMs: nowMs,
          revokedAtMs: null,
        },
      );
      expect(aliceCreated).toEqual({ ok: true });

      // Duplicate provider identity is rejected atomically
      const dupAlice = await repo.createAccountWithSession(
        {
          accountId: randomUUID(),
          provider: "GOOGLE",
          providerSubject: "google:alice-sub",
          displayName: "Alice Dup",
          dateOfBirth: "2002-05-10",
          discoverEnabled: false,
          status: "ACTIVE",
          warningCount: 0,
          publicPostingSuspendedUntilMs: null,
          rejectionTimestampsMs: [],
          createdAtMs: nowMs,
          updatedAtMs: nowMs,
          deletedAtMs: null,
        },
        {
          sessionId: randomUUID(),
          accountId: randomUUID(),
          accessTokenHash: "9".repeat(64),
          refreshTokenHash: "8".repeat(64),
          expiresAtMs: nowMs + 86_400_000,
          createdAtMs: nowMs,
          revokedAtMs: null,
        },
      );
      expect(dupAlice).toEqual({ ok: false, reason: "DUPLICATE_PROVIDER_IDENTITY" });

      expect(
        await repo.createAccountWithSession(
          {
            accountId: bobId,
            provider: "APPLE",
            providerSubject: "apple:bob-sub",
            displayName: "Bob",
            dateOfBirth: "2001-08-20",
            discoverEnabled: false,
            status: "ACTIVE",
            warningCount: 0,
            publicPostingSuspendedUntilMs: null,
            rejectionTimestampsMs: [],
            createdAtMs: nowMs,
            updatedAtMs: nowMs,
            deletedAtMs: null,
          },
          {
            sessionId: randomUUID(),
            accountId: bobId,
            accessTokenHash: bobAccessHash,
            refreshTokenHash: "2".repeat(64),
            expiresAtMs: nowMs + 86_400_000,
            createdAtMs: nowMs,
            revokedAtMs: null,
          },
        ),
      ).toEqual({ ok: true });

      const foundAlice = await repo.findActiveAccountByProvider("GOOGLE", "google:alice-sub");
      expect(foundAlice?.accountId).toBe(aliceId);
      expect(foundAlice?.discoverEnabled).toBe(true);
      expect((await repo.findActiveSessionWithAccount(aliceAccessHash, nowMs))?.account.accountId).toBe(
        aliceId,
      );

      // Atomic invite creation & acceptance with canonical symmetric friendship ordering (bobId < aliceId)
      const inviteCode = "wwinvite1234";
      await repo.saveFriendInvite({
        code: inviteCode,
        inviterAccountId: aliceId,
        expiresAtMs: nowMs + 86_400_000,
        usedByAccountId: null,
        usedAtMs: null,
        createdAtMs: nowMs,
      });
      const accepted = await repo.acceptFriendInviteAtomic({
        code: inviteCode,
        accepterAccountId: bobId,
        friendshipId: randomUUID(),
        nowMs: nowMs + 500,
        circleLimit: 20,
      });
      expect(accepted.status).toBe("OK");
      if (accepted.status === "OK") {
        expect(accepted.friendship.accountA).toBe(bobId);
        expect(accepted.friendship.accountB).toBe(aliceId);
        expect(accepted.accepterCircleCount).toBe(1);
      }

      // Single-use invite cannot be redeemed twice
      const reuse = await repo.acceptFriendInviteAtomic({
        code: inviteCode,
        accepterAccountId: bobId,
        friendshipId: randomUUID(),
        nowMs: nowMs + 600,
        circleLimit: 20,
      });
      expect(reuse.status).toBe("INVITE_INVALID");

      const aliceFriends = await repo.listFriendsForAccount(aliceId);
      const bobFriends = await repo.listFriendsForAccount(bobId);
      expect(aliceFriends).toHaveLength(1);
      expect(bobFriends).toHaveLength(1);
      expect(aliceFriends[0]?.accountA).toBe(bobId);
      expect(aliceFriends[0]?.accountB).toBe(aliceId);
      expect(await repo.areFriends(aliceId, bobId)).toBe(true);

      if (inspectPg) {
        const pgRow = [...inspectPg().store().friendships.values()][0];
        expect(pgRow?.["account_a"]).toBe(bobId);
        expect(pgRow?.["account_b"]).toBe(aliceId);
      }

      // Atomic block + friendship sever works regardless of argument order
      const severed = await repo.saveBlockAndSeverFriendship(aliceId, bobId, nowMs + 2000);
      expect(severed).toBe(true);
      expect(await repo.listFriendsForAccount(aliceId)).toHaveLength(0);
      expect(await repo.listFriendsForAccount(bobId)).toHaveLength(0);
      expect(await repo.isBlockedEitherWay(bobId, aliceId)).toBe(true);

      // Atomic account deletion revokes sessions cleanly
      expect(
        await repo.deleteAccountCascade({
          accountId: aliceId,
          deletedAtMs: nowMs + 3000,
          hardDeleteWindowMs: 24 * 3600_000,
        }),
      ).toBe(true);
      expect(await repo.findActiveSessionWithAccount(aliceAccessHash, nowMs + 3500)).toBeNull();
    });

    it("persists Email OTP challenges, Moments + saves + withdrawal, push tokens, moderation resolution, and due hard-delete queue", async () => {
      const { repo } = await createRepo();
      const nowMs = Date.parse("2026-12-05T10:00:00Z");
      const senderId = randomUUID();
      const friendId = randomUUID();

      await repo.createAccountWithSession(
        {
          accountId: senderId,
          provider: "EMAIL_OTP",
          providerSubject: "email:lan@wordway.app",
          displayName: "Lan",
          dateOfBirth: "2000-01-15",
          discoverEnabled: true,
          status: "ACTIVE",
          warningCount: 0,
          publicPostingSuspendedUntilMs: null,
          rejectionTimestampsMs: [],
          createdAtMs: nowMs,
          updatedAtMs: nowMs,
          deletedAtMs: null,
        },
        {
          sessionId: randomUUID(),
          accountId: senderId,
          accessTokenHash: "5".repeat(64),
          refreshTokenHash: "6".repeat(64),
          expiresAtMs: nowMs + 86_400_000,
          createdAtMs: nowMs,
          revokedAtMs: null,
        },
      );
      await repo.createAccountWithSession(
        {
          accountId: friendId,
          provider: "EMAIL_OTP",
          providerSubject: "email:minh@wordway.app",
          displayName: "Minh",
          dateOfBirth: "1999-03-22",
          discoverEnabled: false,
          status: "ACTIVE",
          warningCount: 0,
          publicPostingSuspendedUntilMs: null,
          rejectionTimestampsMs: [],
          createdAtMs: nowMs,
          updatedAtMs: nowMs,
          deletedAtMs: null,
        },
        {
          sessionId: randomUUID(),
          accountId: friendId,
          accessTokenHash: "7".repeat(64),
          refreshTokenHash: "4".repeat(64),
          expiresAtMs: nowMs + 86_400_000,
          createdAtMs: nowMs,
          revokedAtMs: null,
        },
      );

      // Email OTP challenge lifecycle
      const challengeId = randomUUID();
      await repo.saveEmailOtpChallenge({
        challengeId,
        email: "lan@wordway.app",
        otpHash: "c".repeat(64),
        salt: "0123456789abcdef",
        expiresAtMs: nowMs + 600_000,
        attempts: 0,
        consumedAtMs: null,
        createdAtMs: nowMs,
      });
      expect((await repo.findLatestActiveEmailOtpChallenge("LAN@wordway.app"))?.challengeId).toBe(
        challengeId,
      );
      expect(await repo.incrementEmailOtpAttempts(challengeId)).toBe(1);
      await repo.consumeEmailOtpChallenge(challengeId, nowMs + 5000);
      expect(await repo.findLatestActiveEmailOtpChallenge("lan@wordway.app")).toBeNull();

      // Square media + Moment + recipients + save + atomic withdrawal + hard-delete queue
      const mediaKey = `moments/${senderId}/photo.webp`;
      await repo.saveMediaUpload({
        uploadId: randomUUID(),
        mediaKey,
        ownerAccountId: senderId,
        contentType: "image/webp",
        widthPx: 1080,
        heightPx: 1080,
        byteSize: 64_000,
        sha256: "d".repeat(64),
        exifStripped: true,
        facePlateBlurApplied: true,
        photoUrl: `https://cdn.wordway.app/${mediaKey}`,
        scheduledForDeletion: false,
        createdAtMs: nowMs,
      });

      const momentId = randomUUID();
      await repo.createMomentWithModerationOutcome({
        moment: {
          momentId,
          senderAccountId: senderId,
          senderDisplayName: "Lan",
          visibility: "DIRECT",
          cardOrigin: "AI",
          isLearnerEdited: false,
          term: "bánh mì",
          sense: "Vietnamese baguette sandwich",
          partOfSpeech: "noun",
          phonetic: "/bɑːn miː/",
          topic: "food",
          difficulty: "A1",
          targetLanguage: "en",
          nativeLanguage: "vi",
          mediaKey,
          photoUrl: `https://cdn.wordway.app/${mediaKey}`,
          recipientAccountIds: [friendId],
          isOfficialSeed: false,
          createdAtMs: nowMs,
          expiresAtMs: nowMs + 7 * 86_400_000,
          approvedAtMs: nowMs,
          lastActivityAtMs: nowMs,
          moderationStatus: "APPROVED",
          rejectionReason: null,
          withdrawnAtMs: null,
          savesByAccount: {},
        },
      });

      await repo.recordMomentSave({
        momentId,
        saverAccountId: friendId,
        nowMs: nowMs + 30_000,
        refreshLastActive: false,
      });
      await repo.upsertPushToken(friendId, "ANDROID_FCM", "fcm-token-0123456789abcdef", nowMs);

      const loadedMoment = await repo.findMomentById(momentId);
      expect(loadedMoment?.recipientAccountIds).toEqual([friendId]);
      expect(loadedMoment?.savesByAccount[friendId]).toBe(nowMs + 30_000);
      expect(await repo.listPushTokensForAccounts([friendId])).toEqual([
        {
          accountId: friendId,
          platform: "ANDROID_FCM",
          token: "fcm-token-0123456789abcdef",
        },
      ]);

      // Atomic withdrawal queues 24h media hard-delete
      const queueId = randomUUID();
      expect(
        await repo.withdrawMomentAndScheduleMediaDelete({
          momentId,
          senderAccountId: senderId,
          nowMs: nowMs + 60_000,
          hardDeleteWindowMs: 24 * 3600_000,
          queueId,
        }),
      ).toBe("WITHDRAWN");

      const dueAt24h = await repo.listDueMediaHardDeletes(nowMs + 60_000 + 24 * 3600_000);
      expect(dueAt24h.map((d) => d.queueId)).toEqual([queueId]);
      await repo.markMediaHardDeleteCompleted(queueId, nowMs + 60_000 + 24 * 3600_000 + 1000);
      expect(await repo.listDueMediaHardDeletes(nowMs + 60_000 + 24 * 3600_000)).toEqual([]);
      expect(await repo.listPendingMediaHardDeletes()).toEqual([]);

      // Atomic moderation case open + resolve with audit trail
      const caseId = randomUUID();
      const opened = await repo.openOrIncrementModerationCase({
        caseId,
        momentId,
        senderAccountId: senderId,
        nowMs: nowMs + 70_000,
      });
      expect(opened.reportCount).toBe(1);
      const incremented = await repo.openOrIncrementModerationCase({
        caseId: randomUUID(),
        momentId,
        senderAccountId: senderId,
        nowMs: nowMs + 71_000,
      });
      expect(incremented.caseId).toBe(caseId);
      expect(incremented.reportCount).toBe(2);

      const resolved = await repo.resolveModerationCaseAtomic({
        caseId,
        decision: "WARN_ACCOUNT",
        publicReason: null,
        nowMs: nowMs + 75_000,
        hardDeleteWindowMs: 24 * 3600_000,
        queueId: randomUUID(),
        auditEntry: {
          audit_id: randomUUID(),
          moderator_subject: "mod@wordway.app",
          action: "MODERATION_DECISION",
          target_id: caseId,
          detail: "WARN_ACCOUNT",
          audit_notes: "First warning",
          recorded_at_utc: new Date(nowMs + 75_000).toISOString(),
        },
      });
      expect(resolved?.status).toBe("RESOLVED");
      expect((await repo.findAccountById(senderId))?.warningCount).toBe(1);
      expect((await repo.listModerationAuditLog())[0]?.audit_notes).toBe("First warning");
    });
  });
}

runRepositoryContractSuite("InMemoryMomentsRepository", async () => ({
  repo: new InMemoryMomentsRepository(),
}));

runRepositoryContractSuite("PostgresMomentsRepository", async () => {
  const harness = createInMemoryPostgresExecutor();
  await runMomentsMigrations(harness.sql);
  return {
    repo: new PostgresMomentsRepository(harness.sql),
    inspectPg: () => harness,
  };
});

