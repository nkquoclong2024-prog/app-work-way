import { calculateAgeYears } from "../../src/index.js";
import type { SqlExecutor, SqlQueryResult } from "../../src/index.js";

interface TableStore {
  schema_migrations: Map<string, Record<string, unknown>>;
  accounts: Map<string, Record<string, unknown>>;
  sessions: Map<string, Record<string, unknown>>;
  email_otp_challenges: Map<string, Record<string, unknown>>;
  friend_invites: Map<string, Record<string, unknown>>;
  friendships: Map<string, Record<string, unknown>>;
  blocks: Map<string, Record<string, unknown>>;
  media_uploads: Map<string, Record<string, unknown>>;
  moments: Map<string, Record<string, unknown>>;
  moment_recipients: Map<string, Record<string, unknown>>;
  moment_saves: Map<string, Record<string, unknown>>;
  push_tokens: Map<string, Record<string, unknown>>;
  moderation_cases: Map<string, Record<string, unknown>>;
  moment_reports: Map<string, Record<string, unknown>>;
  moderation_audit: Map<string, Record<string, unknown>>;
  media_hard_delete_queue: Map<string, Record<string, unknown>>;
}

function emptyStore(): TableStore {
  return {
    schema_migrations: new Map(),
    accounts: new Map(),
    sessions: new Map(),
    email_otp_challenges: new Map(),
    friend_invites: new Map(),
    friendships: new Map(),
    blocks: new Map(),
    media_uploads: new Map(),
    moments: new Map(),
    moment_recipients: new Map(),
    moment_saves: new Map(),
    push_tokens: new Map(),
    moderation_cases: new Map(),
    moment_reports: new Map(),
    moderation_audit: new Map(),
    media_hard_delete_queue: new Map(),
  };
}

function cloneStore(store: TableStore): TableStore {
  const copy = emptyStore();
  for (const key of Object.keys(store) as Array<keyof TableStore>) {
    for (const [k, v] of store[key].entries()) {
      copy[key].set(k, structuredClone(v));
    }
  }
  return copy;
}

function toMs(value: unknown): number {
  if (value instanceof Date) return value.getTime();
  if (typeof value === "string") return Date.parse(value);
  if (typeof value === "number") return value;
  return 0;
}

function toIso(value: unknown): string | null {
  if (value === null || value === undefined) return null;
  if (value instanceof Date) return value.toISOString();
  if (typeof value === "string") return value;
  if (typeof value === "number") return new Date(value).toISOString();
  return null;
}

function pgUniqueError(constraint: string): Error {
  return Object.assign(new Error(`UNIQUE violation ${constraint}`), {
    code: "23505",
    constraint,
  });
}

function queryResult<Row extends Record<string, unknown>>(
  rows: readonly Record<string, unknown>[],
  rowCount: number = rows.length,
): SqlQueryResult<Row> {
  // Test-harness adapter boundary: map untyped in-memory row records to caller's Row generic.
  return { rows: rows as unknown as Row[], rowCount };
}

export interface InMemoryPostgresOptions {
  readonly clock?: () => Date;
}

export interface InMemoryPostgresHarness {
  readonly sql: SqlExecutor;
  readonly store: () => TableStore;
  readonly transactionCount: () => number;
  readonly executedQueries: readonly string[];
}

const DEFAULT_TEST_CLOCK = (): Date => new Date("2026-12-05T10:00:00.000Z");

/**
 * Relational PostgreSQL SQL contract harness for CI tests (no external daemon needed).
 * Enforces 001_moments_init.sql and 002_moments_hardening.sql invariants with atomic rollback.
 */
export function createInMemoryPostgresExecutor(
  options: InMemoryPostgresOptions = {},
): InMemoryPostgresHarness {
  const clock = options.clock ?? DEFAULT_TEST_CLOCK;
  let state = emptyStore();
  let txCount = 0;
  const executedQueries: string[] = [];

  function runQuery<Row extends Record<string, unknown> = Record<string, unknown>>(
    target: TableStore,
    rawSql: string,
    params: readonly unknown[] = [],
  ): SqlQueryResult<Row> {
    const sql = rawSql.replace(/\s+/g, " ").trim();
    executedQueries.push(sql);

    if (/^SELECT\s+pg_advisory_(?:lock|unlock)\(/i.test(sql) || /^SELECT\s+1$/i.test(sql)) {
      return queryResult<Row>([{ ok: 1 }], 1);
    }

    if (
      /^(?:CREATE|DROP|ALTER)\s+(?:TABLE|INDEX|UNIQUE\s+INDEX)/i.test(sql) ||
      /^--/i.test(rawSql.trim())
    ) {
      return queryResult<Row>([], 0);
    }

    // schema_migrations
    if (/^SELECT version, checksum FROM schema_migrations/i.test(sql)) {
      const rows = [...target.schema_migrations.values()].sort((a, b) =>
        String(a["version"]).localeCompare(String(b["version"])),
      );
      return queryResult<Row>(rows);
    }
    if (/^INSERT INTO schema_migrations/i.test(sql)) {
      const version = String(params[0]);
      const checksum = String(params[1]);
      target.schema_migrations.set(version, {
        version,
        checksum,
        applied_at: clock().toISOString(),
      });
      return queryResult<Row>([], 1);
    }

    // accounts
    if (/^INSERT INTO accounts\b/i.test(sql)) {
      const [
        accountId,
        provider,
        providerSubject,
        displayName,
        dateOfBirth,
        ageAttested,
        status,
        discoverEnabled,
        warningCount,
        publicPostingSuspendedUntil,
        recentRejectionTimestampsMs,
        createdAt,
        updatedAt,
        deletedAt,
      ] = params;

      const prov = String(provider);
      if (!["EMAIL_OTP", "GOOGLE", "APPLE"].includes(prov)) {
        throw new Error(`CHECK violation: invalid provider ${prov}`);
      }
      const dob = String(dateOfBirth);
      const createdDate = new Date(toMs(createdAt));
      const age = calculateAgeYears(dob, createdDate);
      if (age === null || age < 16) {
        throw new Error(`CHECK violation accounts_age_16_plus_check: DOB ${dob} is under 16`);
      }
      if (ageAttested !== true) {
        throw new Error("CHECK violation: age_attested_16_plus must be TRUE");
      }
      const st = String(status);
      if (!["ACTIVE", "SUSPENDED", "DELETED"].includes(st)) {
        throw new Error(`CHECK violation: invalid account status ${st}`);
      }

      if (deletedAt === null && st !== "DELETED") {
        for (const existing of target.accounts.values()) {
          if (
            existing["account_id"] !== accountId &&
            existing["deleted_at"] === null &&
            existing["status"] !== "DELETED" &&
            existing["provider"] === prov &&
            existing["provider_subject"] === String(providerSubject)
          ) {
            throw pgUniqueError("idx_accounts_active_provider_subject");
          }
        }
      }

      target.accounts.set(String(accountId), {
        account_id: String(accountId),
        provider: prov,
        provider_subject: String(providerSubject),
        display_name: String(displayName),
        date_of_birth: dob,
        age_attested_16_plus: true,
        status: st,
        discover_enabled: Boolean(discoverEnabled),
        warning_count: Number(warningCount),
        public_posting_suspended_until: toIso(publicPostingSuspendedUntil),
        recent_rejection_timestamps_ms: Array.isArray(recentRejectionTimestampsMs)
          ? recentRejectionTimestampsMs.map((v) => String(v))
          : [],
        created_at: toIso(createdAt),
        updated_at: toIso(updatedAt),
        deleted_at: toIso(deletedAt),
      });
      return queryResult<Row>([], 1);
    }
    if (/^UPDATE accounts SET discover_enabled = \$2, updated_at = \$3 WHERE account_id = \$1/i.test(sql)) {
      const row = target.accounts.get(String(params[0]));
      if (row) {
        row["discover_enabled"] = Boolean(params[1]);
        row["updated_at"] = toIso(params[2]);
        return queryResult<Row>([], 1);
      }
      return queryResult<Row>([], 0);
    }
    if (/^SELECT .+ FROM accounts WHERE account_id = ANY\(\$1::uuid\[\]\)/i.test(sql)) {
      const ids = new Set((params[0] as readonly unknown[]).map(String));
      const rows = [...target.accounts.values()]
        .filter(
          (r) =>
            ids.has(String(r["account_id"])) &&
            r["deleted_at"] === null &&
            r["status"] !== "DELETED",
        )
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^SELECT .+ FROM accounts WHERE account_id = \$1(?:\s+FOR\s+UPDATE)?$/i.test(sql)) {
      const row = target.accounts.get(String(params[0]));
      return queryResult<Row>(row ? [structuredClone(row)] : []);
    }
    if (/^SELECT .+ FROM accounts WHERE provider = \$1 AND provider_subject = \$2/i.test(sql)) {
      const match = [...target.accounts.values()].find(
        (r) =>
          r["provider"] === String(params[0]) &&
          r["provider_subject"] === String(params[1]) &&
          r["deleted_at"] === null &&
          r["status"] !== "DELETED",
      );
      return queryResult<Row>(match ? [structuredClone(match)] : []);
    }
    if (/^SELECT .+ FROM accounts$/i.test(sql) || /^SELECT .+ FROM accounts ORDER BY/i.test(sql)) {
      const rows = [...target.accounts.values()].map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }

    // sessions
    if (/^INSERT INTO sessions\b/i.test(sql)) {
      const [
        sessionId,
        accountId,
        accessHash,
        refreshHash,
        expiresAt,
        refreshExpiresAt,
        createdAt,
        rotatedAt,
        revokedAt,
      ] = params;
      if (!target.accounts.has(String(accountId))) {
        throw new Error(`FK violation sessions.account_id=${String(accountId)}`);
      }
      if (!/^[0-9a-f]{64}$/.test(String(accessHash)) || !/^[0-9a-f]{64}$/.test(String(refreshHash))) {
        throw new Error("CHECK violation: session token hashes must be 64-char sha256 hex");
      }
      for (const s of target.sessions.values()) {
        if (s["access_token_hash"] === String(accessHash)) {
          throw pgUniqueError("sessions_access_token_hash_key");
        }
        if (s["refresh_token_hash"] === String(refreshHash)) {
          throw pgUniqueError("sessions_refresh_token_hash_key");
        }
      }
      target.sessions.set(String(sessionId), {
        session_id: String(sessionId),
        account_id: String(accountId),
        access_token_hash: String(accessHash),
        refresh_token_hash: String(refreshHash),
        expires_at: toIso(expiresAt),
        refresh_expires_at: toIso(refreshExpiresAt),
        created_at: toIso(createdAt),
        rotated_at: toIso(rotatedAt),
        revoked_at: toIso(revokedAt),
      });
      return queryResult<Row>([], 1);
    }
    if (/^SELECT .+ FROM sessions WHERE access_token_hash = \$1/i.test(sql)) {
      const match = [...target.sessions.values()].find(
        (s) => s["access_token_hash"] === String(params[0]) && s["revoked_at"] === null,
      );
      return queryResult<Row>(match ? [structuredClone(match)] : []);
    }
    if (/^SELECT .+ FROM sessions WHERE refresh_token_hash = \$1(?:\s+FOR\s+UPDATE)?$/i.test(sql)) {
      const match = [...target.sessions.values()].find(
        (s) => s["refresh_token_hash"] === String(params[0]),
      );
      return queryResult<Row>(match ? [structuredClone(match)] : []);
    }
    if (/^SELECT .+ FROM sessions WHERE revoked_at IS NULL/i.test(sql)) {
      const rows = [...target.sessions.values()]
        .filter((s) => s["revoked_at"] === null)
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^UPDATE sessions SET rotated_at = \$2, revoked_at = \$2 WHERE session_id = \$1/i.test(sql)) {
      const row = target.sessions.get(String(params[0]));
      if (row) {
        row["rotated_at"] = toIso(params[1]);
        row["revoked_at"] = toIso(params[1]);
        return queryResult<Row>([], 1);
      }
      return queryResult<Row>([], 0);
    }
    if (/^UPDATE sessions SET revoked_at = \$2 WHERE session_id = \$1/i.test(sql)) {
      const row = target.sessions.get(String(params[0]));
      if (row && row["revoked_at"] === null) {
        row["revoked_at"] = toIso(params[1]);
        return queryResult<Row>([{ session_id: row["session_id"] }], 1);
      }
      return queryResult<Row>([], 0);
    }
    if (/^UPDATE sessions SET revoked_at = \$2 WHERE account_id = \$1/i.test(sql)) {
      let count = 0;
      for (const s of target.sessions.values()) {
        if (s["account_id"] === String(params[0]) && s["revoked_at"] === null) {
          s["revoked_at"] = toIso(params[1]);
          count += 1;
        }
      }
      return queryResult<Row>([], count);
    }

    // email_otp_challenges
    if (/^UPDATE email_otp_challenges SET consumed_at = \$2 WHERE lower\(email\) = lower\(\$1\)/i.test(sql)) {
      const targetEmail = String(params[0]).toLowerCase();
      let count = 0;
      for (const row of target.email_otp_challenges.values()) {
        if (String(row["email"]).toLowerCase() === targetEmail && row["consumed_at"] === null) {
          row["consumed_at"] = toIso(params[1]);
          count += 1;
        }
      }
      return queryResult<Row>([], count);
    }
    if (/^INSERT INTO email_otp_challenges\b/i.test(sql)) {
      const [challengeId, email, otpHash, salt, expiresAt, attempts, consumedAt, createdAt] =
        params;
      if (!/^[0-9a-f]{64}$/.test(String(otpHash))) {
        throw new Error("CHECK violation: otp_hash must be 64-char sha256 hex");
      }
      target.email_otp_challenges.set(String(challengeId), {
        challenge_id: String(challengeId),
        email: String(email),
        otp_hash: String(otpHash),
        salt: String(salt),
        expires_at: toIso(expiresAt),
        attempts: Number(attempts),
        consumed_at: toIso(consumedAt),
        created_at: toIso(createdAt),
      });
      return queryResult<Row>([], 1);
    }
    if (/^SELECT .+ FROM email_otp_challenges WHERE challenge_id = \$1 AND lower\(email\) = lower\(\$2\)/i.test(sql)) {
      const targetId = String(params[0]);
      const targetEmail = String(params[1]).toLowerCase();
      const row = target.email_otp_challenges.get(targetId);
      if (row && String(row["email"]).toLowerCase() === targetEmail && row["consumed_at"] === null) {
        return queryResult<Row>([structuredClone(row)]);
      }
      return queryResult<Row>([]);
    }
    if (/^SELECT .+ FROM email_otp_challenges WHERE lower\(email\) = lower\(\$1\)/i.test(sql)) {
      const targetEmail = String(params[0]).toLowerCase();
      const matches = [...target.email_otp_challenges.values()]
        .filter(
          (c) => String(c["email"]).toLowerCase() === targetEmail && c["consumed_at"] === null,
        )
        .sort((a, b) => toMs(b["created_at"]) - toMs(a["created_at"]));
      const top = matches[0];
      return queryResult<Row>(top ? [structuredClone(top)] : []);
    }
    if (/^UPDATE email_otp_challenges SET attempts = attempts \+ 1 WHERE challenge_id = \$1/i.test(sql)) {
      const row = target.email_otp_challenges.get(String(params[0]));
      if (!row || row["consumed_at"] !== null) {
        return queryResult<Row>([], 0);
      }
      const maxAttempts = params[1] !== undefined ? Number(params[1]) : 5;
      if (Number(row["attempts"]) >= maxAttempts) {
        return queryResult<Row>([], 0);
      }
      if (params[2] !== undefined && toMs(row["expires_at"]) <= toMs(params[2])) {
        return queryResult<Row>([], 0);
      }
      const nextAttempts = Number(row["attempts"]) + 1;
      if (nextAttempts > 5) {
        throw new Error("CHECK violation email_otp_challenges.attempts <= 5");
      }
      row["attempts"] = nextAttempts;
      return queryResult<Row>([{ attempts: nextAttempts }], 1);
    }
    if (/^UPDATE email_otp_challenges SET consumed_at = \$2 WHERE challenge_id = \$1/i.test(sql)) {
      const row = target.email_otp_challenges.get(String(params[0]));
      if (!row || row["consumed_at"] !== null) {
        return queryResult<Row>([], 0);
      }
      const maxAttempts = params[2] !== undefined ? Number(params[2]) : 5;
      if (Number(row["attempts"]) >= maxAttempts) {
        return queryResult<Row>([], 0);
      }
      if (toMs(row["expires_at"]) <= toMs(params[1])) {
        return queryResult<Row>([], 0);
      }
      row["consumed_at"] = toIso(params[1]);
      return queryResult<Row>([{ challenge_id: row["challenge_id"] }], 1);
    }

    // friend_invites
    if (/^INSERT INTO friend_invites\b/i.test(sql)) {
      const [code, inviterAccountId, expiresAt, usedBy, usedAt, createdAt] = params;
      target.friend_invites.set(String(code), {
        code: String(code),
        inviter_account_id: String(inviterAccountId),
        expires_at: toIso(expiresAt),
        used_by: usedBy ? String(usedBy) : null,
        used_at: toIso(usedAt),
        created_at: toIso(createdAt),
      });
      return queryResult<Row>([], 1);
    }
    if (/^UPDATE friend_invites SET used_by = \$2, used_at = \$3 WHERE code = \$1/i.test(sql)) {
      const row = target.friend_invites.get(String(params[0]));
      if (!row) return queryResult<Row>([], 0);
      if (/AND used_by IS NULL/i.test(sql) && row["used_by"] !== null) {
        return queryResult<Row>([], 0);
      }
      row["used_by"] = String(params[1]);
      row["used_at"] = toIso(params[2]);
      return queryResult<Row>([{ code: row["code"] }], 1);
    }
    if (/^SELECT .+ FROM friend_invites WHERE code = \$1(?:\s+FOR\s+UPDATE)?$/i.test(sql)) {
      const row = target.friend_invites.get(String(params[0]));
      return queryResult<Row>(row ? [structuredClone(row)] : []);
    }
    if (/^SELECT .+ FROM friend_invites\b/i.test(sql)) {
      const rows = [...target.friend_invites.values()].map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }

    // friendships
    if (/^INSERT INTO friendships\b/i.test(sql)) {
      const [friendshipId, accountA, accountB, createdAt] = params;
      const a = String(accountA);
      const b = String(accountB);
      if (!(a < b)) {
        throw new Error(`CHECK violation friendships_canonical_order: ${a} < ${b} failed`);
      }
      const pairKey = `${a}:${b}`;
      if (target.friendships.has(pairKey)) {
        if (/ON CONFLICT/i.test(sql)) {
          return queryResult<Row>([], 0);
        }
        throw pgUniqueError("friendships_unique_pair");
      }
      target.friendships.set(pairKey, {
        friendship_id: String(friendshipId),
        account_a: a,
        account_b: b,
        created_at: toIso(createdAt),
      });
      return queryResult<Row>([], 1);
    }
    if (/^DELETE FROM friendships WHERE account_a = \$1 AND account_b = \$2/i.test(sql)) {
      const a = String(params[0]);
      const b = String(params[1]);
      const key = `${a}:${b}`;
      const existing = target.friendships.get(key);
      if (existing) {
        target.friendships.delete(key);
        return queryResult<Row>([{ friendship_id: existing["friendship_id"] }], 1);
      }
      return queryResult<Row>([], 0);
    }
    if (/^DELETE FROM friendships WHERE account_a = \$1 OR account_b = \$1/i.test(sql)) {
      const id = String(params[0]);
      let count = 0;
      for (const [key, row] of target.friendships.entries()) {
        if (row["account_a"] === id || row["account_b"] === id) {
          target.friendships.delete(key);
          count += 1;
        }
      }
      return queryResult<Row>([], count);
    }
    if (/^SELECT .+ FROM friendships WHERE account_a = \$1 AND account_b = \$2/i.test(sql)) {
      const row = target.friendships.get(`${String(params[0])}:${String(params[1])}`);
      return queryResult<Row>(row ? [structuredClone(row)] : []);
    }
    if (/^SELECT .+ FROM friendships WHERE account_a = \$1 OR account_b = \$1/i.test(sql)) {
      const id = String(params[0]);
      const rows = [...target.friendships.values()]
        .filter((r) => r["account_a"] === id || r["account_b"] === id)
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^SELECT .+ FROM friendships\b/i.test(sql)) {
      const rows = [...target.friendships.values()].map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }

    // blocks
    if (/^INSERT INTO blocks\b/i.test(sql)) {
      const [blockerId, blockedId, createdAt] = params;
      const blocker = String(blockerId);
      const blocked = String(blockedId);
      if (blocker === blocked) {
        throw new Error("CHECK violation blocks_no_self_block");
      }
      const key = `${blocker}:${blocked}`;
      if (!target.blocks.has(key)) {
        target.blocks.set(key, {
          blocker_id: blocker,
          blocked_id: blocked,
          created_at: toIso(createdAt),
        });
      }
      return queryResult<Row>([], 1);
    }
    if (/^SELECT blocker_id, blocked_id FROM blocks WHERE \(blocker_id = \$1 AND blocked_id = \$2\)/i.test(sql)) {
      const a = String(params[0]);
      const b = String(params[1]);
      const rows = [...target.blocks.values()]
        .filter(
          (r) =>
            (r["blocker_id"] === a && r["blocked_id"] === b) ||
            (r["blocker_id"] === b && r["blocked_id"] === a),
        )
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^SELECT blocker_id, blocked_id FROM blocks WHERE blocker_id = \$1 OR blocked_id = \$1/i.test(sql)) {
      const id = String(params[0]);
      const rows = [...target.blocks.values()]
        .filter((r) => r["blocker_id"] === id || r["blocked_id"] === id)
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^SELECT .+ FROM blocks\b/i.test(sql)) {
      const rows = [...target.blocks.values()].map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }

    // media_uploads
    if (/^INSERT INTO media_uploads\b/i.test(sql)) {
      const [
        uploadId,
        objectKey,
        ownerAccountId,
        contentType,
        widthPx,
        heightPx,
        byteSize,
        sha256,
        exifStripped,
        facePlateBlurApplied,
        photoUrl,
        scheduledForDeletion,
        createdAt,
      ] = params;
      if (contentType !== "image/webp" && contentType !== "image/jpeg") {
        throw new Error(`CHECK violation media_uploads.content_type=${String(contentType)}`);
      }
      if (Number(widthPx) !== Number(heightPx)) {
        throw new Error("CHECK violation media_uploads_square_check");
      }
      if (exifStripped !== true) {
        throw new Error("CHECK violation media_uploads.exif_stripped");
      }
      target.media_uploads.set(String(objectKey), {
        upload_id: String(uploadId),
        object_key: String(objectKey),
        owner_account_id: String(ownerAccountId),
        content_type: String(contentType),
        width_px: Number(widthPx),
        height_px: Number(heightPx),
        byte_size: Number(byteSize),
        sha256: String(sha256),
        exif_stripped: true,
        face_plate_blur_applied: Boolean(facePlateBlurApplied),
        photo_url: String(photoUrl),
        scheduled_for_deletion: Boolean(scheduledForDeletion),
        created_at: toIso(createdAt),
      });
      return queryResult<Row>([], 1);
    }
    if (/^UPDATE media_uploads SET scheduled_for_deletion = TRUE WHERE object_key = \$1/i.test(sql)) {
      const row = target.media_uploads.get(String(params[0]));
      if (row) {
        row["scheduled_for_deletion"] = true;
        return queryResult<Row>([], 1);
      }
      return queryResult<Row>([], 0);
    }
    if (/^SELECT .+ FROM media_uploads WHERE object_key = \$1/i.test(sql)) {
      const row = target.media_uploads.get(String(params[0]));
      return queryResult<Row>(row ? [structuredClone(row)] : []);
    }
    if (/^SELECT object_key FROM media_uploads WHERE owner_account_id = \$1 AND scheduled_for_deletion = FALSE/i.test(sql)) {
      const ownerId = String(params[0]);
      const rows = [...target.media_uploads.values()]
        .filter((r) => r["owner_account_id"] === ownerId && r["scheduled_for_deletion"] === false)
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^SELECT .+ FROM media_uploads\b/i.test(sql)) {
      const rows = [...target.media_uploads.values()].map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }

    // moments
    if (/^INSERT INTO moments\b/i.test(sql)) {
      const [
        momentId,
        senderAccountId,
        senderDisplayName,
        visibility,
        cardOrigin,
        isLearnerEdited,
        term,
        sense,
        partOfSpeech,
        phonetic,
        topic,
        difficulty,
        targetLanguage,
        nativeLanguage,
        mediaKey,
        photoUrl,
        isOfficialSeed,
        moderationStatus,
        rejectionReason,
        createdAt,
        approvedAt,
        expiresAt,
        lastActiveAt,
        withdrawnAt,
      ] = params;
      if (visibility === "PUBLIC" && cardOrigin === "MANUAL") {
        throw new Error("CHECK violation moments_no_manual_public");
      }
      if (/ON CONFLICT \(moment_id\) DO NOTHING/i.test(sql) && target.moments.has(String(momentId))) {
        return queryResult<Row>([], 0);
      }
      if (withdrawnAt === null || withdrawnAt === undefined) {
        for (const existing of target.moments.values()) {
          if (
            existing["moment_id"] !== String(momentId) &&
            existing["media_key"] === String(mediaKey) &&
            existing["withdrawn_at"] === null
          ) {
            throw pgUniqueError("idx_moments_active_media_key");
          }
        }
      }
      target.moments.set(String(momentId), {
        moment_id: String(momentId),
        sender_account_id: senderAccountId ? String(senderAccountId) : null,
        sender_display_name: String(senderDisplayName),
        visibility: String(visibility),
        card_origin: String(cardOrigin),
        is_learner_edited: Boolean(isLearnerEdited),
        term: String(term),
        sense: String(sense),
        part_of_speech: String(partOfSpeech),
        phonetic: String(phonetic),
        topic: String(topic),
        difficulty: String(difficulty),
        target_language: String(targetLanguage),
        native_language: String(nativeLanguage),
        media_key: String(mediaKey),
        photo_url: String(photoUrl),
        is_official_seed: Boolean(isOfficialSeed),
        moderation_status: String(moderationStatus),
        rejection_reason:
          rejectionReason !== null && rejectionReason !== undefined ? String(rejectionReason) : null,
        created_at: toIso(createdAt),
        approved_at: toIso(approvedAt),
        expires_at: toIso(expiresAt),
        last_active_at: toIso(lastActiveAt),
        withdrawn_at: toIso(withdrawnAt),
      });
      return queryResult<Row>([], 1);
    }
    if (/^UPDATE moments SET expires_at = \$2, approved_at = \$3/i.test(sql)) {
      const row = target.moments.get(String(params[0]));
      if (row) {
        row["expires_at"] = toIso(params[1]);
        row["approved_at"] = toIso(params[2]);
        row["last_active_at"] = toIso(params[3]);
        row["moderation_status"] = String(params[4]);
        row["rejection_reason"] =
          params[5] !== null && params[5] !== undefined ? String(params[5]) : null;
        row["withdrawn_at"] = toIso(params[6]);
        return queryResult<Row>([], 1);
      }
      return queryResult<Row>([], 0);
    }
    if (/^UPDATE moments SET expires_at = \$2 WHERE moment_id = \$1/i.test(sql)) {
      const row = target.moments.get(String(params[0]));
      if (row) {
        row["expires_at"] = toIso(params[1]);
        return queryResult<Row>([], 1);
      }
      return queryResult<Row>([], 0);
    }
    if (/^UPDATE moments SET withdrawn_at = \$2 WHERE moment_id = \$1/i.test(sql)) {
      const row = target.moments.get(String(params[0]));
      if (row) {
        row["withdrawn_at"] = toIso(params[1]);
        return queryResult<Row>([], 1);
      }
      return queryResult<Row>([], 0);
    }
    if (/^UPDATE moments SET last_active_at = GREATEST/i.test(sql)) {
      const row = target.moments.get(String(params[0]));
      if (row) {
        const currentMs = toMs(row["last_active_at"]);
        const nextMs = toMs(params[1]);
        if (nextMs > currentMs) {
          row["last_active_at"] = toIso(params[1]);
        }
        return queryResult<Row>([], 1);
      }
      return queryResult<Row>([], 0);
    }
    if (/^SELECT 1 FROM moments WHERE media_key = \$1 AND withdrawn_at IS NULL AND moderation_status <> 'HIDDEN'/i.test(sql)) {
      const mediaKey = String(params[0]);
      const found = [...target.moments.values()].some(
        (m) =>
          m["media_key"] === mediaKey &&
          m["withdrawn_at"] === null &&
          m["moderation_status"] !== "HIDDEN",
      );
      return queryResult<Row>(found ? [{ ok: 1 }] : []);
    }
    if (/^SELECT 1 FROM moments WHERE media_key = \$1 AND withdrawn_at IS NULL/i.test(sql)) {
      const mediaKey = String(params[0]);
      const found = [...target.moments.values()].some(
        (m) => m["media_key"] === mediaKey && m["withdrawn_at"] === null,
      );
      return queryResult<Row>(found ? [{ ok: 1 }] : []);
    }
    if (/^SELECT .+ FROM moments m INNER JOIN moment_recipients mr/i.test(sql)) {
      const recipientId = String(params[0]);
      const nowMs = toMs(params[1]);
      const limit = Number(params[2] ?? 21);
      const offset = Number(params[3] ?? 0);
      const rows = [...target.moments.values()]
        .filter((m) => {
          if (
            m["visibility"] !== "DIRECT" ||
            m["moderation_status"] !== "APPROVED" ||
            m["withdrawn_at"] !== null
          ) {
            return false;
          }
          if (m["expires_at"] !== null && toMs(m["expires_at"]) <= nowMs) return false;
          const momentId = String(m["moment_id"]);
          if (!target.moment_recipients.has(`${momentId}:${recipientId}`)) return false;
          const senderId = m["sender_account_id"] ? String(m["sender_account_id"]) : null;
          if (!senderId) return false;
          const sender = target.accounts.get(senderId);
          if (!sender || sender["status"] !== "ACTIVE" || sender["deleted_at"] !== null) return false;
          const pair = recipientId < senderId ? `${recipientId}:${senderId}` : `${senderId}:${recipientId}`;
          if (!target.friendships.has(pair)) return false;
          if (target.blocks.has(`${recipientId}:${senderId}`) || target.blocks.has(`${senderId}:${recipientId}`)) {
            return false;
          }
          return true;
        })
        .sort((a, b) => toMs(b["created_at"]) - toMs(a["created_at"]))
        .slice(offset, offset + limit)
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^SELECT .+ FROM moments m LEFT JOIN accounts sender/i.test(sql)) {
      const viewerId = String(params[0]);
      const targetLanguage = String(params[1]);
      const cutoffMs = toMs(params[2]);
      const limit = Number(params[3] ?? 51);
      const offset = Number(params[4] ?? 0);
      const rows = [...target.moments.values()]
        .filter((m) => {
          if (
            m["visibility"] !== "PUBLIC" ||
            m["moderation_status"] !== "APPROVED" ||
            m["withdrawn_at"] !== null ||
            m["target_language"] !== targetLanguage
          ) {
            return false;
          }
          if (!m["is_official_seed"] && toMs(m["last_active_at"]) <= cutoffMs) return false;
          const senderId = m["sender_account_id"] ? String(m["sender_account_id"]) : null;
          if (senderId) {
            const sender = target.accounts.get(senderId);
            if (!sender || sender["status"] !== "ACTIVE" || sender["deleted_at"] !== null) return false;
            if (target.blocks.has(`${viewerId}:${senderId}`) || target.blocks.has(`${senderId}:${viewerId}`)) {
              return false;
            }
          }
          return true;
        })
        .sort((a, b) => {
          const seedA = Boolean(a["is_official_seed"]);
          const seedB = Boolean(b["is_official_seed"]);
          if (seedA !== seedB) return seedA ? 1 : -1;
          const timeA = toMs(a["approved_at"] ?? a["created_at"]);
          const timeB = toMs(b["approved_at"] ?? b["created_at"]);
          return timeB - timeA;
        })
        .slice(offset, offset + limit)
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^SELECT m\.media_key FROM moments m INNER JOIN media_uploads u/i.test(sql)) {
      const rows = [...target.moments.values()]
        .filter((m) => {
          if (m["is_official_seed"] || m["withdrawn_at"] === null) return false;
          const u = target.media_uploads.get(String(m["media_key"]));
          return Boolean(u && u["scheduled_for_deletion"] === false);
        })
        .map((m) => ({ media_key: m["media_key"] }));
      return queryResult<Row>(rows);
    }
    if (/^SELECT moment_id, media_key FROM moments WHERE visibility = 'PUBLIC'/i.test(sql)) {
      const cutoffMs = toMs(params[0]);
      const rows = [...target.moments.values()]
        .filter(
          (m) =>
            m["visibility"] === "PUBLIC" &&
            m["moderation_status"] === "APPROVED" &&
            !m["is_official_seed"] &&
            m["withdrawn_at"] === null &&
            toMs(m["last_active_at"]) <= cutoffMs,
        )
        .map((m) => ({ moment_id: m["moment_id"], media_key: m["media_key"] }));
      return queryResult<Row>(rows);
    }
    if (/^SELECT .+ FROM moments WHERE moment_id = ANY\(\$1::uuid\[\]\)/i.test(sql)) {
      const ids = new Set((params[0] as readonly unknown[]).map(String));
      const rows = [...target.moments.values()]
        .filter((r) => ids.has(String(r["moment_id"])))
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^SELECT moment_id FROM moments WHERE sender_account_id = \$1 ORDER BY created_at DESC LIMIT 1/i.test(sql)) {
      const senderId = String(params[0]);
      const match = [...target.moments.values()]
        .filter((m) => m["sender_account_id"] === senderId)
        .sort((a, b) => toMs(b["created_at"]) - toMs(a["created_at"]))[0];
      return queryResult<Row>(match ? [{ moment_id: match["moment_id"] }] : []);
    }
    if (/^SELECT .+ FROM moments WHERE sender_account_id = \$1 AND withdrawn_at IS NULL ORDER BY created_at DESC LIMIT \$2 OFFSET \$3/i.test(sql)) {
      const senderId = String(params[0]);
      const limit = Number(params[1] ?? 21);
      const offset = Number(params[2] ?? 0);
      const rows = [...target.moments.values()]
        .filter((m) => m["sender_account_id"] === senderId && m["withdrawn_at"] === null)
        .sort((a, b) => toMs(b["created_at"]) - toMs(a["created_at"]))
        .slice(offset, offset + limit)
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^SELECT moment_id, media_key FROM moments WHERE sender_account_id = \$1 AND withdrawn_at IS NULL/i.test(sql)) {
      const senderId = String(params[0]);
      const rows = [...target.moments.values()]
        .filter((m) => m["sender_account_id"] === senderId && m["withdrawn_at"] === null)
        .map((m) => ({ moment_id: m["moment_id"], media_key: m["media_key"] }));
      return queryResult<Row>(rows);
    }
    if (/^SELECT .+ FROM moments WHERE moment_id = \$1(?:\s+FOR\s+UPDATE)?$/i.test(sql)) {
      const row = target.moments.get(String(params[0]));
      return queryResult<Row>(row ? [structuredClone(row)] : []);
    }
    if (/^SELECT .+ FROM moments\b/i.test(sql)) {
      const rows = [...target.moments.values()].map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }

    // moment_recipients
    if (/^INSERT INTO moment_recipients\b/i.test(sql)) {
      const [momentId, recipientAccountId, createdAt] = params;
      const key = `${String(momentId)}:${String(recipientAccountId)}`;
      if (!target.moment_recipients.has(key)) {
        target.moment_recipients.set(key, {
          moment_id: String(momentId),
          recipient_account_id: String(recipientAccountId),
          created_at: toIso(createdAt),
        });
      }
      return queryResult<Row>([], 1);
    }
    if (/^SELECT .+ FROM moment_recipients WHERE moment_id = ANY\(\$1::uuid\[\]\)/i.test(sql)) {
      const ids = new Set((params[0] as readonly unknown[]).map(String));
      const rows = [...target.moment_recipients.values()]
        .filter((r) => ids.has(String(r["moment_id"])))
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^SELECT .+ FROM moment_recipients\b/i.test(sql)) {
      const rows = [...target.moment_recipients.values()].map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }

    // moment_saves
    if (/^INSERT INTO moment_saves\b/i.test(sql)) {
      const [momentId, saverAccountId, savedAt] = params;
      const key = `${String(momentId)}:${String(saverAccountId)}`;
      if (!target.moment_saves.has(key)) {
        target.moment_saves.set(key, {
          moment_id: String(momentId),
          saver_account_id: String(saverAccountId),
          saved_at: toIso(savedAt),
        });
      }
      return queryResult<Row>([], 1);
    }
    if (/^SELECT saved_at FROM moment_saves WHERE moment_id = \$1 AND saver_account_id = \$2/i.test(sql)) {
      const row = target.moment_saves.get(`${String(params[0])}:${String(params[1])}`);
      return queryResult<Row>(row ? [structuredClone(row)] : []);
    }
    if (/^SELECT .+ FROM moment_saves WHERE moment_id = ANY\(\$1::uuid\[\]\)/i.test(sql)) {
      const ids = new Set((params[0] as readonly unknown[]).map(String));
      const rows = [...target.moment_saves.values()]
        .filter((r) => ids.has(String(r["moment_id"])))
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^SELECT .+ FROM moment_saves\b/i.test(sql)) {
      const rows = [...target.moment_saves.values()].map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }

    // push_tokens
    if (/^INSERT INTO push_tokens\b/i.test(sql)) {
      const [accountId, platform, token, updatedAt] = params;
      const key = `${String(accountId)}:${String(platform)}`;
      target.push_tokens.set(key, {
        account_id: String(accountId),
        platform: String(platform),
        token: String(token),
        updated_at: toIso(updatedAt),
      });
      return queryResult<Row>([], 1);
    }
    if (/^DELETE FROM push_tokens WHERE account_id = \$1/i.test(sql)) {
      const accountId = String(params[0]);
      let count = 0;
      for (const [key, row] of target.push_tokens.entries()) {
        if (row["account_id"] === accountId) {
          target.push_tokens.delete(key);
          count += 1;
        }
      }
      return queryResult<Row>([], count);
    }
    if (/^SELECT pt\.account_id, pt\.platform, pt\.token FROM push_tokens pt INNER JOIN accounts a/i.test(sql)) {
      const ids = new Set((params[0] as readonly unknown[]).map(String));
      const rows = [...target.push_tokens.values()]
        .filter((pt) => {
          const accId = String(pt["account_id"]);
          if (!ids.has(accId)) return false;
          const acc = target.accounts.get(accId);
          return Boolean(acc && acc["status"] === "ACTIVE" && acc["deleted_at"] === null);
        })
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^SELECT .+ FROM push_tokens\b/i.test(sql)) {
      const rows = [...target.push_tokens.values()].map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }

    // moment_reports
    if (/^INSERT INTO moment_reports\b/i.test(sql)) {
      const [reporterAccountId, momentId, reasonCode, createdAt] = params;
      const key = `${String(reporterAccountId)}:${String(momentId)}`;
      if (target.moment_reports.has(key)) {
        return queryResult<Row>([], 0);
      }
      const row = {
        reporter_account_id: String(reporterAccountId),
        moment_id: String(momentId),
        reason_code: String(reasonCode),
        created_at: toIso(createdAt),
      };
      target.moment_reports.set(key, row);
      return queryResult<Row>([{ reporter_account_id: row.reporter_account_id }], 1);
    }

    // moderation_cases
    if (/^INSERT INTO moderation_cases\b/i.test(sql) && /ON CONFLICT \(moment_id\) WHERE status = 'OPEN'/i.test(sql)) {
      const [caseId, momentId, senderAccountId, createdAt] = params;
      const existingOpen = [...target.moderation_cases.values()].find(
        (c) => c["moment_id"] === String(momentId) && c["status"] === "OPEN",
      );
      if (existingOpen) {
        existingOpen["report_count"] = Number(existingOpen["report_count"]) + 1;
        return queryResult<Row>([structuredClone(existingOpen)], 1);
      }
      const created: Record<string, unknown> = {
        case_id: String(caseId),
        moment_id: String(momentId),
        sender_account_id: String(senderAccountId),
        status: "OPEN",
        report_count: 1,
        decision: null,
        public_reason: null,
        created_at: toIso(createdAt),
        resolved_at: null,
      };
      target.moderation_cases.set(String(caseId), created);
      return queryResult<Row>([structuredClone(created)], 1);
    }
    if (/^INSERT INTO moderation_cases\b/i.test(sql)) {
      const [
        caseId,
        momentId,
        senderAccountId,
        status,
        reportCount,
        decision,
        publicReason,
        createdAt,
        resolvedAt,
      ] = params;
      target.moderation_cases.set(String(caseId), {
        case_id: String(caseId),
        moment_id: String(momentId),
        sender_account_id: String(senderAccountId),
        status: String(status),
        report_count: Number(reportCount),
        decision: decision !== null && decision !== undefined ? String(decision) : null,
        public_reason: publicReason !== null && publicReason !== undefined ? String(publicReason) : null,
        created_at: toIso(createdAt),
        resolved_at: toIso(resolvedAt),
      });
      return queryResult<Row>([], 1);
    }
    if (/^UPDATE moderation_cases SET status = 'RESOLVED'/i.test(sql)) {
      const row = target.moderation_cases.get(String(params[0]));
      if (!row || row["status"] !== "OPEN") {
        return queryResult<Row>([], 0);
      }
      row["status"] = "RESOLVED";
      row["decision"] = String(params[1]);
      row["public_reason"] = params[2] !== null && params[2] !== undefined ? String(params[2]) : null;
      row["resolved_at"] = toIso(params[3]);
      return queryResult<Row>([structuredClone(row)], 1);
    }
    if (/^SELECT .+ FROM moderation_cases WHERE moment_id = \$1 AND status = 'OPEN'/i.test(sql)) {
      const momentId = String(params[0]);
      const match = [...target.moderation_cases.values()].find(
        (c) => c["moment_id"] === momentId && c["status"] === "OPEN",
      );
      return queryResult<Row>(match ? [structuredClone(match)] : []);
    }
    if (/^SELECT .+ FROM moderation_cases WHERE moment_id = \$1 ORDER BY created_at DESC LIMIT 1/i.test(sql)) {
      const momentId = String(params[0]);
      const match = [...target.moderation_cases.values()]
        .filter((c) => c["moment_id"] === momentId)
        .sort((a, b) => toMs(b["created_at"]) - toMs(a["created_at"]))[0];
      return queryResult<Row>(match ? [structuredClone(match)] : []);
    }
    if (/^SELECT .+ FROM moderation_cases WHERE status = \$1 ORDER BY created_at DESC LIMIT \$2 OFFSET \$3/i.test(sql)) {
      const status = String(params[0]);
      const limit = Number(params[1] ?? 26);
      const offset = Number(params[2] ?? 0);
      const rows = [...target.moderation_cases.values()]
        .filter((c) => c["status"] === status)
        .sort((a, b) => toMs(b["created_at"]) - toMs(a["created_at"]))
        .slice(offset, offset + limit)
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^SELECT .+ FROM moderation_cases WHERE case_id = \$1(?:\s+FOR\s+UPDATE)?$/i.test(sql)) {
      const row = target.moderation_cases.get(String(params[0]));
      return queryResult<Row>(row ? [structuredClone(row)] : []);
    }
    if (/^SELECT .+ FROM moderation_cases\b/i.test(sql)) {
      const rows = [...target.moderation_cases.values()].map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }

    // moderation_audit
    if (/^INSERT INTO moderation_audit\b/i.test(sql)) {
      const [auditId, moderatorSubject, action, targetId, detail, auditNotes, recordedAt] = params;
      target.moderation_audit.set(String(auditId), {
        audit_id: String(auditId),
        moderator_subject: String(moderatorSubject),
        action: String(action),
        target_id: String(targetId),
        detail: String(detail),
        audit_notes: String(auditNotes),
        recorded_at: toIso(recordedAt),
      });
      return queryResult<Row>([], 1);
    }
    if (/^SELECT .+ FROM moderation_audit\b/i.test(sql)) {
      const desc = /ORDER BY recorded_at DESC/i.test(sql);
      let rows = [...target.moderation_audit.values()]
        .sort((a, b) =>
          desc
            ? toMs(b["recorded_at"]) - toMs(a["recorded_at"])
            : toMs(a["recorded_at"]) - toMs(b["recorded_at"]),
        )
        .map((r) => structuredClone(r));
      if (/LIMIT \$1/i.test(sql)) {
        rows = rows.slice(0, Number(params[0]));
      }
      return queryResult<Row>(rows);
    }

    // media_hard_delete_queue
    if (/^INSERT INTO media_hard_delete_queue\b/i.test(sql)) {
      const [queueId, mediaKey, reason, scheduledAt, deleteAfterAt] = params;
      target.media_hard_delete_queue.set(String(queueId), {
        queue_id: String(queueId),
        media_key: String(mediaKey),
        reason: String(reason),
        scheduled_at: toIso(scheduledAt),
        delete_after_at: toIso(deleteAfterAt),
        completed_at: null,
      });
      return queryResult<Row>([], 1);
    }
    if (/^SELECT .+ FROM media_hard_delete_queue WHERE completed_at IS NULL AND delete_after_at <= \$1/i.test(sql)) {
      const asOfMs = toMs(params[0]);
      const limit = Number(params[1] ?? 100);
      const rows = [...target.media_hard_delete_queue.values()]
        .filter((r) => r["completed_at"] === null && toMs(r["delete_after_at"]) <= asOfMs)
        .sort((a, b) => toMs(a["delete_after_at"]) - toMs(b["delete_after_at"]))
        .slice(0, limit)
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^SELECT .+ FROM media_hard_delete_queue WHERE completed_at IS NULL/i.test(sql)) {
      const rows = [...target.media_hard_delete_queue.values()]
        .filter((r) => r["completed_at"] === null)
        .sort((a, b) => toMs(a["scheduled_at"]) - toMs(b["scheduled_at"]))
        .map((r) => structuredClone(r));
      return queryResult<Row>(rows);
    }
    if (/^UPDATE media_hard_delete_queue SET completed_at = \$2 WHERE queue_id = \$1/i.test(sql)) {
      const row = target.media_hard_delete_queue.get(String(params[0]));
      if (row) {
        row["completed_at"] = toIso(params[1]);
        return queryResult<Row>([], 1);
      }
      return queryResult<Row>([], 0);
    }

    throw new Error(`InMemoryPostgresExecutor: unsupported SQL statement: ${sql}`);
  }

  const sql: SqlExecutor = {
    async query<Row extends Record<string, unknown> = Record<string, unknown>>(
      text: string,
      params?: readonly unknown[],
    ): Promise<SqlQueryResult<Row>> {
      return runQuery<Row>(state, text, params);
    },
    async transaction<T>(fn: (tx: SqlExecutor) => Promise<T>): Promise<T> {
      txCount += 1;
      const workingCopy = cloneStore(state);
      const txExecutor: SqlExecutor = {
        async query<Row extends Record<string, unknown> = Record<string, unknown>>(
          text: string,
          params?: readonly unknown[],
        ): Promise<SqlQueryResult<Row>> {
          return runQuery<Row>(workingCopy, text, params);
        },
      };
      const result = await fn(txExecutor);
      state = workingCopy;
      return result;
    },
  };

  return {
    sql,
    store: () => state,
    transactionCount: () => txCount,
    executedQueries,
  };
}
