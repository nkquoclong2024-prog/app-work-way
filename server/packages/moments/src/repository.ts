import type {
  CardOrigin,
  Difficulty,
  LanguageCode,
  PartOfSpeech,
  TargetLanguageCode,
} from "@wordway/contracts";
import type { SqlExecutor } from "./migrations.js";
import type {
  AuthProvider,
  MediaHardDeleteEntry,
  ModerationAuditEntry,
  ModerationCaseStatus,
  ModerationDecision,
  ModerationStatus,
  MomentVisibility,
  PushPlatform,
} from "./types.js";

export type AccountStatus = "ACTIVE" | "SUSPENDED" | "DELETED";

export interface PersistedAccountRecord {
  readonly accountId: string;
  readonly provider: AuthProvider;
  readonly providerSubject: string;
  readonly displayName: string;
  readonly dateOfBirth: string;
  readonly discoverEnabled: boolean;
  readonly status: AccountStatus;
  readonly warningCount: number;
  readonly publicPostingSuspendedUntilMs: number | null;
  readonly rejectionTimestampsMs: readonly number[];
  readonly createdAtMs: number;
  readonly updatedAtMs: number;
  readonly deletedAtMs: number | null;
}

export interface PersistedSessionRecord {
  readonly sessionId: string;
  readonly accountId: string;
  readonly accessTokenHash: string;
  readonly refreshTokenHash: string;
  readonly expiresAtMs: number;
  readonly createdAtMs: number;
  readonly revokedAtMs: number | null;
}

export interface EmailOtpChallengeRecord {
  readonly challengeId: string;
  readonly email: string;
  readonly otpHash: string;
  readonly salt: string;
  readonly expiresAtMs: number;
  readonly attempts: number;
  readonly consumedAtMs: number | null;
  readonly createdAtMs: number;
}

export interface PersistedInviteRecord {
  readonly code: string;
  readonly inviterAccountId: string;
  readonly expiresAtMs: number;
  readonly usedByAccountId: string | null;
  readonly usedAtMs: number | null;
  readonly createdAtMs: number;
}

export interface PersistedFriendshipRecord {
  readonly friendshipId: string;
  readonly accountA: string;
  readonly accountB: string;
  readonly createdAtMs: number;
}

export interface PersistedBlockRecord {
  readonly blockerId: string;
  readonly blockedId: string;
  readonly createdAtMs: number;
}

export interface PersistedMediaUploadRecord {
  readonly uploadId: string;
  readonly mediaKey: string;
  readonly ownerAccountId: string;
  readonly contentType: "image/webp" | "image/jpeg";
  readonly widthPx: number;
  readonly heightPx: number;
  readonly byteSize: number;
  readonly sha256: string;
  readonly exifStripped: true;
  readonly facePlateBlurApplied: boolean;
  readonly photoUrl: string;
  readonly scheduledForDeletion: boolean;
  readonly createdAtMs: number;
}

export interface PersistedMomentRecord {
  readonly momentId: string;
  readonly senderAccountId: string | null;
  readonly senderDisplayName: string;
  readonly visibility: MomentVisibility;
  readonly cardOrigin: CardOrigin;
  readonly isLearnerEdited: boolean;
  readonly term: string;
  readonly sense: string;
  readonly partOfSpeech: PartOfSpeech;
  readonly phonetic: string;
  readonly topic: string;
  readonly difficulty: Difficulty;
  readonly targetLanguage: TargetLanguageCode;
  readonly nativeLanguage: LanguageCode;
  readonly mediaKey: string;
  readonly photoUrl: string;
  readonly recipientAccountIds: readonly string[];
  readonly isOfficialSeed: boolean;
  readonly createdAtMs: number;
  readonly expiresAtMs: number | null;
  readonly approvedAtMs: number | null;
  readonly lastActivityAtMs: number;
  readonly moderationStatus: ModerationStatus;
  readonly rejectionReason: string | null;
  readonly withdrawnAtMs: number | null;
  readonly savesByAccount: Readonly<Record<string, number>>;
}

export interface PersistedPushTokenRecord {
  readonly accountId: string;
  readonly platform: PushPlatform;
  readonly token: string;
  readonly updatedAtMs: number;
}

export interface PersistedModerationCaseRecord {
  readonly caseId: string;
  readonly momentId: string;
  readonly senderAccountId: string;
  readonly status: ModerationCaseStatus;
  readonly reportCount: number;
  readonly decision: ModerationDecision | null;
  readonly publicReason: string | null;
  readonly createdAtMs: number;
  readonly resolvedAtMs: number | null;
}

export interface PersistedHardDeleteEntry extends MediaHardDeleteEntry {
  readonly queueId: string;
  readonly completedAtMs?: number | null;
}

export interface MomentsRepositorySnapshot {
  readonly accounts: readonly PersistedAccountRecord[];
  readonly sessions: readonly PersistedSessionRecord[];
  readonly invites: readonly PersistedInviteRecord[];
  readonly friendships: readonly PersistedFriendshipRecord[];
  readonly blocks: readonly PersistedBlockRecord[];
  readonly mediaUploads: readonly PersistedMediaUploadRecord[];
  readonly moments: readonly PersistedMomentRecord[];
  readonly pushTokens: readonly PersistedPushTokenRecord[];
  readonly moderationCases: readonly PersistedModerationCaseRecord[];
  readonly auditLog: readonly ModerationAuditEntry[];
  readonly mediaHardDeleteQueue: readonly PersistedHardDeleteEntry[];
}

export interface EmailOtpChallengeStore {
  saveEmailOtpChallenge(challenge: EmailOtpChallengeRecord): Promise<void>;
  findLatestActiveEmailOtpChallenge(normalizedEmail: string): Promise<EmailOtpChallengeRecord | null>;
  incrementEmailOtpAttempts(challengeId: string): Promise<number>;
  consumeEmailOtpChallenge(challengeId: string, consumedAtMs: number): Promise<void>;
}

/**
 * Durable persistence port for `@wordway/moments` (ADR-0004).
 * Implemented by `PostgresMomentsRepository` in production and `InMemoryMomentsRepository` in tests.
 */
export interface MomentsRepository extends EmailOtpChallengeStore {
  loadSnapshot(): Promise<MomentsRepositorySnapshot>;
  upsertAccount(account: PersistedAccountRecord): Promise<void>;
  findAccountById(accountId: string): Promise<PersistedAccountRecord | null>;
  findActiveAccountByProvider(
    provider: AuthProvider,
    providerSubject: string,
  ): Promise<PersistedAccountRecord | null>;

  saveSession(session: PersistedSessionRecord): Promise<void>;
  findSessionByAccessTokenHash(accessTokenHash: string): Promise<PersistedSessionRecord | null>;
  revokeSessionsForAccount(accountId: string, revokedAtMs: number): Promise<void>;

  saveFriendInvite(invite: PersistedInviteRecord): Promise<void>;
  markFriendInviteUsed(code: string, usedByAccountId: string, usedAtMs: number): Promise<void>;

  createFriendship(friendship: PersistedFriendshipRecord): Promise<void>;
  deleteFriendship(accountA: string, accountB: string): Promise<boolean>;
  deleteAllFriendshipsForAccount(accountId: string): Promise<void>;
  listFriendsForAccount(accountId: string): Promise<readonly PersistedFriendshipRecord[]>;

  saveBlockAndSeverFriendship(
    blockerId: string,
    blockedId: string,
    createdAtMs: number,
  ): Promise<boolean>;

  saveMediaUpload(upload: PersistedMediaUploadRecord): Promise<void>;
  markMediaScheduledForDeletion(mediaKey: string): Promise<void>;

  saveMoment(moment: PersistedMomentRecord): Promise<void>;
  updateMoment(moment: PersistedMomentRecord): Promise<void>;
  saveMomentSave(
    momentId: string,
    saverAccountId: string,
    savedAtMs: number,
    refreshLastActive: boolean,
  ): Promise<void>;

  upsertPushToken(
    accountId: string,
    platform: PushPlatform,
    token: string,
    updatedAtMs: number,
  ): Promise<void>;
  deletePushTokensForAccount(accountId: string): Promise<void>;

  upsertModerationCase(record: PersistedModerationCaseRecord): Promise<void>;
  appendModerationAudit(entry: ModerationAuditEntry): Promise<void>;

  enqueueMediaHardDelete(entry: PersistedHardDeleteEntry): Promise<void>;
  listDueMediaHardDeletes(asOfMs: number, limit?: number): Promise<readonly PersistedHardDeleteEntry[]>;
  markMediaHardDeleteCompleted(queueId: string, completedAtMs: number): Promise<void>;
}

export function canonicalFriendshipPair(a: string, b: string): readonly [string, string] {
  return a < b ? [a, b] : [b, a];
}

function toTimestampMs(value: unknown): number {
  if (value instanceof Date) {
    return value.getTime();
  }
  if (typeof value === "number") {
    return value;
  }
  if (typeof value === "string") {
    const parsed = Date.parse(value);
    return Number.isFinite(parsed) ? parsed : 0;
  }
  return 0;
}

function toNullableTimestampMs(value: unknown): number | null {
  if (value === null || value === undefined) {
    return null;
  }
  return toTimestampMs(value);
}

function toIsoString(ms: number): string {
  return new Date(ms).toISOString();
}

function toNullableIsoString(ms: number | null): string | null {
  return ms === null ? null : new Date(ms).toISOString();
}

function toIsoDateOnly(value: unknown): string {
  if (value instanceof Date) {
    return value.toISOString().slice(0, 10);
  }
  return String(value).slice(0, 10);
}

function parseBigIntArray(value: unknown): readonly number[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value
    .map((entry) => Number(entry))
    .filter((entry) => Number.isFinite(entry));
}

function mapAccountRow(row: Record<string, unknown>): PersistedAccountRecord {
  return {
    accountId: String(row["account_id"]),
    provider: String(row["provider"]) as AuthProvider,
    providerSubject: String(row["provider_subject"]),
    displayName: String(row["display_name"]),
    dateOfBirth: toIsoDateOnly(row["date_of_birth"]),
    discoverEnabled: Boolean(row["discover_enabled"]),
    status: String(row["status"]) as AccountStatus,
    warningCount: Number(row["warning_count"] ?? 0),
    publicPostingSuspendedUntilMs: toNullableTimestampMs(row["public_posting_suspended_until"]),
    rejectionTimestampsMs: parseBigIntArray(row["recent_rejection_timestamps_ms"]),
    createdAtMs: toTimestampMs(row["created_at"]),
    updatedAtMs: toTimestampMs(row["updated_at"]),
    deletedAtMs: toNullableTimestampMs(row["deleted_at"]),
  };
}

function mapSessionRow(row: Record<string, unknown>): PersistedSessionRecord {
  return {
    sessionId: String(row["session_id"]),
    accountId: String(row["account_id"]),
    accessTokenHash: String(row["access_token_hash"]),
    refreshTokenHash: String(row["refresh_token_hash"]),
    expiresAtMs: toTimestampMs(row["expires_at"]),
    createdAtMs: toTimestampMs(row["created_at"]),
    revokedAtMs: toNullableTimestampMs(row["revoked_at"]),
  };
}

function mapEmailOtpChallengeRow(row: Record<string, unknown>): EmailOtpChallengeRecord {
  return {
    challengeId: String(row["challenge_id"]),
    email: String(row["email"]),
    otpHash: String(row["otp_hash"]),
    salt: String(row["salt"]),
    expiresAtMs: toTimestampMs(row["expires_at"]),
    attempts: Number(row["attempts"] ?? 0),
    consumedAtMs: toNullableTimestampMs(row["consumed_at"]),
    createdAtMs: toTimestampMs(row["created_at"]),
  };
}

function mapFriendshipRow(row: Record<string, unknown>): PersistedFriendshipRecord {
  return {
    friendshipId: String(row["friendship_id"]),
    accountA: String(row["account_a"]),
    accountB: String(row["account_b"]),
    createdAtMs: toTimestampMs(row["created_at"]),
  };
}

function mapHardDeleteRow(row: Record<string, unknown>): PersistedHardDeleteEntry {
  return {
    queueId: String(row["queue_id"]),
    media_key: String(row["media_key"]),
    scheduled_at_utc: toIsoString(toTimestampMs(row["scheduled_at"])),
    purge_deadline_utc: toIsoString(toTimestampMs(row["delete_after_at"])),
    reason: String(row["reason"]) as MediaHardDeleteEntry["reason"],
    completedAtMs: toNullableTimestampMs(row["completed_at"]),
  };
}

async function runInTransaction<T>(
  sql: SqlExecutor,
  fn: (tx: SqlExecutor) => Promise<T>,
): Promise<T> {
  if (sql.transaction) {
    return sql.transaction(fn);
  }
  return fn(sql);
}

/**
 * Fast in-memory `MomentsRepository` strictly for unit tests and local dev without PostgreSQL.
 */
export class InMemoryMomentsRepository implements MomentsRepository {
  private readonly accounts = new Map<string, PersistedAccountRecord>();
  private readonly sessions = new Map<string, PersistedSessionRecord>();
  private readonly otpChallenges = new Map<string, EmailOtpChallengeRecord>();
  private readonly invites = new Map<string, PersistedInviteRecord>();
  private readonly friendships = new Map<string, PersistedFriendshipRecord>();
  private readonly blocks = new Map<string, PersistedBlockRecord>();
  private readonly mediaUploads = new Map<string, PersistedMediaUploadRecord>();
  private readonly moments = new Map<string, PersistedMomentRecord>();
  private readonly pushTokens = new Map<string, PersistedPushTokenRecord>();
  private readonly moderationCases = new Map<string, PersistedModerationCaseRecord>();
  private readonly auditLog: ModerationAuditEntry[] = [];
  private readonly hardDeleteQueue = new Map<string, PersistedHardDeleteEntry>();

  async loadSnapshot(): Promise<MomentsRepositorySnapshot> {
    return {
      accounts: [...this.accounts.values()].map((a) => ({
        ...a,
        rejectionTimestampsMs: [...a.rejectionTimestampsMs],
      })),
      sessions: [...this.sessions.values()].filter((s) => s.revokedAtMs === null),
      invites: [...this.invites.values()],
      friendships: [...this.friendships.values()],
      blocks: [...this.blocks.values()],
      mediaUploads: [...this.mediaUploads.values()],
      moments: [...this.moments.values()].map((m) => ({
        ...m,
        recipientAccountIds: [...m.recipientAccountIds],
        savesByAccount: { ...m.savesByAccount },
      })),
      pushTokens: [...this.pushTokens.values()],
      moderationCases: [...this.moderationCases.values()],
      auditLog: [...this.auditLog],
      mediaHardDeleteQueue: [...this.hardDeleteQueue.values()]
        .filter((e) => e.completedAtMs === null || e.completedAtMs === undefined)
        .sort((a, b) => Date.parse(a.scheduled_at_utc) - Date.parse(b.scheduled_at_utc)),
    };
  }

  async upsertAccount(account: PersistedAccountRecord): Promise<void> {
    this.accounts.set(account.accountId, {
      ...account,
      rejectionTimestampsMs: [...account.rejectionTimestampsMs],
    });
  }

  async findAccountById(accountId: string): Promise<PersistedAccountRecord | null> {
    return this.accounts.get(accountId) ?? null;
  }

  async findActiveAccountByProvider(
    provider: AuthProvider,
    providerSubject: string,
  ): Promise<PersistedAccountRecord | null> {
    for (const account of this.accounts.values()) {
      if (
        account.provider === provider &&
        account.providerSubject === providerSubject &&
        account.status !== "DELETED" &&
        account.deletedAtMs === null
      ) {
        return account;
      }
    }
    return null;
  }

  async saveSession(session: PersistedSessionRecord): Promise<void> {
    this.sessions.set(session.sessionId, { ...session });
  }

  async findSessionByAccessTokenHash(
    accessTokenHash: string,
  ): Promise<PersistedSessionRecord | null> {
    for (const session of this.sessions.values()) {
      if (session.accessTokenHash === accessTokenHash && session.revokedAtMs === null) {
        return session;
      }
    }
    return null;
  }

  async revokeSessionsForAccount(accountId: string, revokedAtMs: number): Promise<void> {
    for (const [id, session] of this.sessions.entries()) {
      if (session.accountId === accountId && session.revokedAtMs === null) {
        this.sessions.set(id, { ...session, revokedAtMs });
      }
    }
  }

  async saveEmailOtpChallenge(challenge: EmailOtpChallengeRecord): Promise<void> {
    const targetEmail = challenge.email.trim().toLowerCase();
    for (const [id, existing] of this.otpChallenges.entries()) {
      if (existing.email.toLowerCase() === targetEmail && existing.consumedAtMs === null) {
        this.otpChallenges.set(id, { ...existing, consumedAtMs: challenge.createdAtMs });
      }
    }
    this.otpChallenges.set(challenge.challengeId, { ...challenge, email: targetEmail });
  }

  async findLatestActiveEmailOtpChallenge(
    normalizedEmail: string,
  ): Promise<EmailOtpChallengeRecord | null> {
    const target = normalizedEmail.trim().toLowerCase();
    const matches = [...this.otpChallenges.values()]
      .filter((c) => c.email.toLowerCase() === target && c.consumedAtMs === null)
      .sort((a, b) => b.createdAtMs - a.createdAtMs);
    return matches[0] ?? null;
  }

  async incrementEmailOtpAttempts(challengeId: string): Promise<number> {
    const existing = this.otpChallenges.get(challengeId);
    if (!existing) {
      return 0;
    }
    const next = existing.attempts + 1;
    this.otpChallenges.set(challengeId, { ...existing, attempts: next });
    return next;
  }

  async consumeEmailOtpChallenge(challengeId: string, consumedAtMs: number): Promise<void> {
    const existing = this.otpChallenges.get(challengeId);
    if (existing) {
      this.otpChallenges.set(challengeId, { ...existing, consumedAtMs });
    }
  }

  async saveFriendInvite(invite: PersistedInviteRecord): Promise<void> {
    this.invites.set(invite.code, { ...invite });
  }

  async markFriendInviteUsed(
    code: string,
    usedByAccountId: string,
    usedAtMs: number,
  ): Promise<void> {
    const existing = this.invites.get(code);
    if (existing) {
      this.invites.set(code, { ...existing, usedByAccountId, usedAtMs });
    }
  }

  async createFriendship(friendship: PersistedFriendshipRecord): Promise<void> {
    const [accountA, accountB] = canonicalFriendshipPair(friendship.accountA, friendship.accountB);
    const key = `${accountA}:${accountB}`;
    if (!this.friendships.has(key)) {
      this.friendships.set(key, {
        friendshipId: friendship.friendshipId,
        accountA,
        accountB,
        createdAtMs: friendship.createdAtMs,
      });
    }
  }

  async deleteFriendship(accountA: string, accountB: string): Promise<boolean> {
    const [a, b] = canonicalFriendshipPair(accountA, accountB);
    return this.friendships.delete(`${a}:${b}`);
  }

  async deleteAllFriendshipsForAccount(accountId: string): Promise<void> {
    for (const [key, row] of this.friendships.entries()) {
      if (row.accountA === accountId || row.accountB === accountId) {
        this.friendships.delete(key);
      }
    }
  }

  async listFriendsForAccount(accountId: string): Promise<readonly PersistedFriendshipRecord[]> {
    return [...this.friendships.values()].filter(
      (f) => f.accountA === accountId || f.accountB === accountId,
    );
  }

  async saveBlockAndSeverFriendship(
    blockerId: string,
    blockedId: string,
    createdAtMs: number,
  ): Promise<boolean> {
    const key = `${blockerId}:${blockedId}`;
    if (!this.blocks.has(key)) {
      this.blocks.set(key, { blockerId, blockedId, createdAtMs });
    }
    return this.deleteFriendship(blockerId, blockedId);
  }

  async saveMediaUpload(upload: PersistedMediaUploadRecord): Promise<void> {
    this.mediaUploads.set(upload.mediaKey, { ...upload });
  }

  async markMediaScheduledForDeletion(mediaKey: string): Promise<void> {
    const existing = this.mediaUploads.get(mediaKey);
    if (existing) {
      this.mediaUploads.set(mediaKey, { ...existing, scheduledForDeletion: true });
    }
  }

  async saveMoment(moment: PersistedMomentRecord): Promise<void> {
    this.moments.set(moment.momentId, {
      ...moment,
      recipientAccountIds: [...moment.recipientAccountIds],
      savesByAccount: { ...moment.savesByAccount },
    });
  }

  async updateMoment(moment: PersistedMomentRecord): Promise<void> {
    const existing = this.moments.get(moment.momentId);
    if (existing) {
      this.moments.set(moment.momentId, {
        ...existing,
        expiresAtMs: moment.expiresAtMs,
        approvedAtMs: moment.approvedAtMs,
        lastActivityAtMs: moment.lastActivityAtMs,
        moderationStatus: moment.moderationStatus,
        rejectionReason: moment.rejectionReason,
        withdrawnAtMs: moment.withdrawnAtMs,
      });
    }
  }

  async saveMomentSave(
    momentId: string,
    saverAccountId: string,
    savedAtMs: number,
    refreshLastActive: boolean,
  ): Promise<void> {
    const existing = this.moments.get(momentId);
    if (!existing) {
      return;
    }
    const nextSaves = { ...existing.savesByAccount };
    if (nextSaves[saverAccountId] === undefined) {
      nextSaves[saverAccountId] = savedAtMs;
    }
    const nextLastActive =
      refreshLastActive && savedAtMs > existing.lastActivityAtMs
        ? savedAtMs
        : existing.lastActivityAtMs;
    this.moments.set(momentId, {
      ...existing,
      lastActivityAtMs: nextLastActive,
      savesByAccount: nextSaves,
    });
  }

  async upsertPushToken(
    accountId: string,
    platform: PushPlatform,
    token: string,
    updatedAtMs: number,
  ): Promise<void> {
    this.pushTokens.set(`${accountId}:${platform}`, { accountId, platform, token, updatedAtMs });
  }

  async deletePushTokensForAccount(accountId: string): Promise<void> {
    for (const [key, row] of this.pushTokens.entries()) {
      if (row.accountId === accountId) {
        this.pushTokens.delete(key);
      }
    }
  }

  async upsertModerationCase(record: PersistedModerationCaseRecord): Promise<void> {
    this.moderationCases.set(record.caseId, { ...record });
  }

  async appendModerationAudit(entry: ModerationAuditEntry): Promise<void> {
    this.auditLog.push({ ...entry });
  }

  async enqueueMediaHardDelete(entry: PersistedHardDeleteEntry): Promise<void> {
    this.hardDeleteQueue.set(entry.queueId, { ...entry, completedAtMs: entry.completedAtMs ?? null });
  }

  async listDueMediaHardDeletes(
    asOfMs: number,
    limit = 100,
  ): Promise<readonly PersistedHardDeleteEntry[]> {
    return [...this.hardDeleteQueue.values()]
      .filter(
        (entry) =>
          (entry.completedAtMs === null || entry.completedAtMs === undefined) &&
          Date.parse(entry.purge_deadline_utc) <= asOfMs,
      )
      .sort((a, b) => Date.parse(a.purge_deadline_utc) - Date.parse(b.purge_deadline_utc))
      .slice(0, limit);
  }

  async markMediaHardDeleteCompleted(queueId: string, completedAtMs: number): Promise<void> {
    const existing = this.hardDeleteQueue.get(queueId);
    if (existing) {
      this.hardDeleteQueue.set(queueId, { ...existing, completedAtMs });
    }
  }
}

/**
 * Production PostgreSQL `MomentsRepository` backed by `001_moments_init.sql` via `SqlExecutor`.
 * Enforces canonical symmetric friendship ordering (`account_a < account_b`), hashed session tokens,
 * atomic block+sever transactions, and indexed 24-hour hard-delete queue queries.
 */
export class PostgresMomentsRepository implements MomentsRepository {
  constructor(private readonly sql: SqlExecutor) {}

  async loadSnapshot(): Promise<MomentsRepositorySnapshot> {
    const [
      accountsRes,
      sessionsRes,
      invitesRes,
      friendshipsRes,
      blocksRes,
      mediaRes,
      momentsRes,
      recipientsRes,
      savesRes,
      pushTokensRes,
      casesRes,
      auditRes,
      hardDeleteRes,
    ] = await Promise.all([
      this.sql.query(
        `SELECT account_id, provider, provider_subject, display_name, date_of_birth,
                discover_enabled, status, warning_count, public_posting_suspended_until,
                recent_rejection_timestamps_ms, created_at, updated_at, deleted_at
         FROM accounts`,
      ),
      this.sql.query(
        `SELECT session_id, account_id, access_token_hash, refresh_token_hash,
                expires_at, created_at, revoked_at
         FROM sessions
         WHERE revoked_at IS NULL`,
      ),
      this.sql.query(
        `SELECT code, inviter_account_id, expires_at, used_by, used_at, created_at
         FROM friend_invites`,
      ),
      this.sql.query(
        `SELECT friendship_id, account_a, account_b, created_at
         FROM friendships`,
      ),
      this.sql.query(
        `SELECT blocker_id, blocked_id, created_at
         FROM blocks`,
      ),
      this.sql.query(
        `SELECT upload_id, object_key, owner_account_id, content_type, width_px, height_px,
                byte_size, sha256, exif_stripped, face_plate_blur_applied, photo_url,
                scheduled_for_deletion, created_at
         FROM media_uploads`,
      ),
      this.sql.query(
        `SELECT moment_id, sender_account_id, sender_display_name, visibility, card_origin,
                is_learner_edited, term, sense, part_of_speech, phonetic, topic, difficulty,
                target_language, native_language, media_key, photo_url, is_official_seed,
                moderation_status, rejection_reason, created_at, approved_at, expires_at,
                last_active_at, withdrawn_at
         FROM moments`,
      ),
      this.sql.query(
        `SELECT moment_id, recipient_account_id
         FROM moment_recipients`,
      ),
      this.sql.query(
        `SELECT moment_id, saver_account_id, saved_at
         FROM moment_saves`,
      ),
      this.sql.query(
        `SELECT account_id, platform, token, updated_at
         FROM push_tokens`,
      ),
      this.sql.query(
        `SELECT case_id, moment_id, sender_account_id, status, report_count,
                decision, public_reason, created_at, resolved_at
         FROM moderation_cases`,
      ),
      this.sql.query(
        `SELECT audit_id, moderator_subject, action, target_id, detail, audit_notes, recorded_at
         FROM moderation_audit
         ORDER BY recorded_at ASC`,
      ),
      this.sql.query(
        `SELECT queue_id, media_key, reason, scheduled_at, delete_after_at, completed_at
         FROM media_hard_delete_queue
         WHERE completed_at IS NULL
         ORDER BY scheduled_at ASC`,
      ),
    ]);

    const recipientsByMoment = new Map<string, string[]>();
    for (const row of recipientsRes.rows) {
      const momentId = String(row["moment_id"]);
      let list = recipientsByMoment.get(momentId);
      if (!list) {
        list = [];
        recipientsByMoment.set(momentId, list);
      }
      list.push(String(row["recipient_account_id"]));
    }

    const savesByMoment = new Map<string, Record<string, number>>();
    for (const row of savesRes.rows) {
      const momentId = String(row["moment_id"]);
      let saves = savesByMoment.get(momentId);
      if (!saves) {
        saves = {};
        savesByMoment.set(momentId, saves);
      }
      saves[String(row["saver_account_id"])] = toTimestampMs(row["saved_at"]);
    }

    return {
      accounts: accountsRes.rows.map(mapAccountRow),
      sessions: sessionsRes.rows.map(mapSessionRow),
      invites: invitesRes.rows.map((row) => ({
        code: String(row["code"]),
        inviterAccountId: String(row["inviter_account_id"]),
        expiresAtMs: toTimestampMs(row["expires_at"]),
        usedByAccountId:
          row["used_by"] !== null && row["used_by"] !== undefined ? String(row["used_by"]) : null,
        usedAtMs: toNullableTimestampMs(row["used_at"]),
        createdAtMs: toTimestampMs(row["created_at"]),
      })),
      friendships: friendshipsRes.rows.map(mapFriendshipRow),
      blocks: blocksRes.rows.map((row) => ({
        blockerId: String(row["blocker_id"]),
        blockedId: String(row["blocked_id"]),
        createdAtMs: toTimestampMs(row["created_at"]),
      })),
      mediaUploads: mediaRes.rows.map((row) => ({
        uploadId: String(row["upload_id"]),
        mediaKey: String(row["object_key"]),
        ownerAccountId: String(row["owner_account_id"]),
        contentType: String(row["content_type"]) as "image/webp" | "image/jpeg",
        widthPx: Number(row["width_px"]),
        heightPx: Number(row["height_px"]),
        byteSize: Number(row["byte_size"]),
        sha256: String(row["sha256"]),
        exifStripped: true,
        facePlateBlurApplied: Boolean(row["face_plate_blur_applied"]),
        photoUrl: String(row["photo_url"]),
        scheduledForDeletion: Boolean(row["scheduled_for_deletion"]),
        createdAtMs: toTimestampMs(row["created_at"]),
      })),
      moments: momentsRes.rows.map((row) => {
        const momentId = String(row["moment_id"]);
        return {
          momentId,
          senderAccountId:
            row["sender_account_id"] !== null && row["sender_account_id"] !== undefined
              ? String(row["sender_account_id"])
              : null,
          senderDisplayName: String(row["sender_display_name"]),
          visibility: String(row["visibility"]) as MomentVisibility,
          cardOrigin: String(row["card_origin"]) as CardOrigin,
          isLearnerEdited: Boolean(row["is_learner_edited"]),
          term: String(row["term"]),
          sense: String(row["sense"]),
          partOfSpeech: String(row["part_of_speech"]) as PartOfSpeech,
          phonetic: String(row["phonetic"]),
          topic: String(row["topic"]),
          difficulty: String(row["difficulty"]) as Difficulty,
          targetLanguage: String(row["target_language"]) as TargetLanguageCode,
          nativeLanguage: String(row["native_language"]) as LanguageCode,
          mediaKey: String(row["media_key"]),
          photoUrl: String(row["photo_url"]),
          recipientAccountIds: recipientsByMoment.get(momentId) ?? [],
          isOfficialSeed: Boolean(row["is_official_seed"]),
          createdAtMs: toTimestampMs(row["created_at"]),
          expiresAtMs: toNullableTimestampMs(row["expires_at"]),
          approvedAtMs: toNullableTimestampMs(row["approved_at"]),
          lastActivityAtMs: toTimestampMs(row["last_active_at"]),
          moderationStatus: String(row["moderation_status"]) as ModerationStatus,
          rejectionReason:
            row["rejection_reason"] !== null && row["rejection_reason"] !== undefined
              ? String(row["rejection_reason"])
              : null,
          withdrawnAtMs: toNullableTimestampMs(row["withdrawn_at"]),
          savesByAccount: savesByMoment.get(momentId) ?? {},
        };
      }),
      pushTokens: pushTokensRes.rows.map((row) => ({
        accountId: String(row["account_id"]),
        platform: String(row["platform"]) as PushPlatform,
        token: String(row["token"]),
        updatedAtMs: toTimestampMs(row["updated_at"]),
      })),
      moderationCases: casesRes.rows.map((row) => ({
        caseId: String(row["case_id"]),
        momentId: String(row["moment_id"]),
        senderAccountId: String(row["sender_account_id"]),
        status: String(row["status"]) as ModerationCaseStatus,
        reportCount: Number(row["report_count"]),
        decision:
          row["decision"] !== null && row["decision"] !== undefined
            ? (String(row["decision"]) as ModerationDecision)
            : null,
        publicReason:
          row["public_reason"] !== null && row["public_reason"] !== undefined
            ? String(row["public_reason"])
            : null,
        createdAtMs: toTimestampMs(row["created_at"]),
        resolvedAtMs: toNullableTimestampMs(row["resolved_at"]),
      })),
      auditLog: auditRes.rows.map((row) => ({
        audit_id: String(row["audit_id"]),
        moderator_subject: String(row["moderator_subject"]),
        action: String(row["action"]) as ModerationAuditEntry["action"],
        target_id: String(row["target_id"]),
        detail: String(row["detail"]),
        audit_notes: String(row["audit_notes"]),
        recorded_at_utc: toIsoString(toTimestampMs(row["recorded_at"])),
      })),
      mediaHardDeleteQueue: hardDeleteRes.rows.map(mapHardDeleteRow),
    };
  }

  async upsertAccount(account: PersistedAccountRecord): Promise<void> {
    await this.sql.query(
      `INSERT INTO accounts (
         account_id, provider, provider_subject, display_name, date_of_birth,
         age_attested_16_plus, status, discover_enabled, warning_count,
         public_posting_suspended_until, recent_rejection_timestamps_ms,
         created_at, updated_at, deleted_at
       ) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13, $14)
       ON CONFLICT (account_id) DO UPDATE SET
         display_name = EXCLUDED.display_name,
         status = EXCLUDED.status,
         discover_enabled = EXCLUDED.discover_enabled,
         warning_count = EXCLUDED.warning_count,
         public_posting_suspended_until = EXCLUDED.public_posting_suspended_until,
         recent_rejection_timestamps_ms = EXCLUDED.recent_rejection_timestamps_ms,
         updated_at = EXCLUDED.updated_at,
         deleted_at = EXCLUDED.deleted_at`,
      [
        account.accountId,
        account.provider,
        account.providerSubject,
        account.displayName,
        account.dateOfBirth,
        true,
        account.status,
        account.discoverEnabled,
        account.warningCount,
        toNullableIsoString(account.publicPostingSuspendedUntilMs),
        [...account.rejectionTimestampsMs],
        toIsoString(account.createdAtMs),
        toIsoString(account.updatedAtMs),
        toNullableIsoString(account.deletedAtMs),
      ],
    );
  }

  async findAccountById(accountId: string): Promise<PersistedAccountRecord | null> {
    const result = await this.sql.query(
      `SELECT account_id, provider, provider_subject, display_name, date_of_birth,
              discover_enabled, status, warning_count, public_posting_suspended_until,
              recent_rejection_timestamps_ms, created_at, updated_at, deleted_at
       FROM accounts
       WHERE account_id = $1`,
      [accountId],
    );
    const row = result.rows[0];
    return row ? mapAccountRow(row) : null;
  }

  async findActiveAccountByProvider(
    provider: AuthProvider,
    providerSubject: string,
  ): Promise<PersistedAccountRecord | null> {
    const result = await this.sql.query(
      `SELECT account_id, provider, provider_subject, display_name, date_of_birth,
              discover_enabled, status, warning_count, public_posting_suspended_until,
              recent_rejection_timestamps_ms, created_at, updated_at, deleted_at
       FROM accounts
       WHERE provider = $1 AND provider_subject = $2 AND deleted_at IS NULL AND status <> 'DELETED'`,
      [provider, providerSubject],
    );
    const row = result.rows[0];
    return row ? mapAccountRow(row) : null;
  }

  async saveSession(session: PersistedSessionRecord): Promise<void> {
    await this.sql.query(
      `INSERT INTO sessions (
         session_id, account_id, access_token_hash, refresh_token_hash,
         expires_at, created_at, revoked_at
       ) VALUES ($1, $2, $3, $4, $5, $6, $7)`,
      [
        session.sessionId,
        session.accountId,
        session.accessTokenHash,
        session.refreshTokenHash,
        toIsoString(session.expiresAtMs),
        toIsoString(session.createdAtMs),
        toNullableIsoString(session.revokedAtMs),
      ],
    );
  }

  async findSessionByAccessTokenHash(
    accessTokenHash: string,
  ): Promise<PersistedSessionRecord | null> {
    const result = await this.sql.query(
      `SELECT session_id, account_id, access_token_hash, refresh_token_hash,
              expires_at, created_at, revoked_at
       FROM sessions
       WHERE access_token_hash = $1 AND revoked_at IS NULL`,
      [accessTokenHash],
    );
    const row = result.rows[0];
    return row ? mapSessionRow(row) : null;
  }

  async revokeSessionsForAccount(accountId: string, revokedAtMs: number): Promise<void> {
    await this.sql.query(
      `UPDATE sessions
       SET revoked_at = $2
       WHERE account_id = $1 AND revoked_at IS NULL`,
      [accountId, toIsoString(revokedAtMs)],
    );
  }

  async saveEmailOtpChallenge(challenge: EmailOtpChallengeRecord): Promise<void> {
    const normalizedEmail = challenge.email.trim().toLowerCase();
    const createdIso = toIsoString(challenge.createdAtMs);
    await runInTransaction(this.sql, async (tx) => {
      await tx.query(
        `UPDATE email_otp_challenges
         SET consumed_at = $2
         WHERE lower(email) = lower($1) AND consumed_at IS NULL`,
        [normalizedEmail, createdIso],
      );
      await tx.query(
        `INSERT INTO email_otp_challenges (
           challenge_id, email, otp_hash, salt, expires_at, attempts, consumed_at, created_at
         ) VALUES ($1, $2, $3, $4, $5, $6, $7, $8)`,
        [
          challenge.challengeId,
          normalizedEmail,
          challenge.otpHash,
          challenge.salt,
          toIsoString(challenge.expiresAtMs),
          challenge.attempts,
          toNullableIsoString(challenge.consumedAtMs),
          createdIso,
        ],
      );
    });
  }

  async findLatestActiveEmailOtpChallenge(
    normalizedEmail: string,
  ): Promise<EmailOtpChallengeRecord | null> {
    const result = await this.sql.query(
      `SELECT challenge_id, email, otp_hash, salt, expires_at, attempts, consumed_at, created_at
       FROM email_otp_challenges
       WHERE lower(email) = lower($1) AND consumed_at IS NULL
       ORDER BY created_at DESC
       LIMIT 1`,
      [normalizedEmail.trim().toLowerCase()],
    );
    const row = result.rows[0];
    return row ? mapEmailOtpChallengeRow(row) : null;
  }

  async incrementEmailOtpAttempts(challengeId: string): Promise<number> {
    const result = await this.sql.query<{ attempts: number }>(
      `UPDATE email_otp_challenges
       SET attempts = attempts + 1
       WHERE challenge_id = $1
       RETURNING attempts`,
      [challengeId],
    );
    return Number(result.rows[0]?.attempts ?? 0);
  }

  async consumeEmailOtpChallenge(challengeId: string, consumedAtMs: number): Promise<void> {
    await this.sql.query(
      `UPDATE email_otp_challenges
       SET consumed_at = $2
       WHERE challenge_id = $1`,
      [challengeId, toIsoString(consumedAtMs)],
    );
  }

  async saveFriendInvite(invite: PersistedInviteRecord): Promise<void> {
    await this.sql.query(
      `INSERT INTO friend_invites (code, inviter_account_id, expires_at, used_by, used_at, created_at)
       VALUES ($1, $2, $3, $4, $5, $6)
       ON CONFLICT (code) DO UPDATE SET
         used_by = EXCLUDED.used_by,
         used_at = EXCLUDED.used_at`,
      [
        invite.code,
        invite.inviterAccountId,
        toIsoString(invite.expiresAtMs),
        invite.usedByAccountId,
        toNullableIsoString(invite.usedAtMs),
        toIsoString(invite.createdAtMs),
      ],
    );
  }

  async markFriendInviteUsed(
    code: string,
    usedByAccountId: string,
    usedAtMs: number,
  ): Promise<void> {
    await this.sql.query(
      `UPDATE friend_invites
       SET used_by = $2, used_at = $3
       WHERE code = $1`,
      [code, usedByAccountId, toIsoString(usedAtMs)],
    );
  }

  async createFriendship(friendship: PersistedFriendshipRecord): Promise<void> {
    const [accountA, accountB] = canonicalFriendshipPair(friendship.accountA, friendship.accountB);
    await this.sql.query(
      `INSERT INTO friendships (friendship_id, account_a, account_b, created_at)
       VALUES ($1, $2, $3, $4)
       ON CONFLICT (account_a, account_b) DO NOTHING`,
      [friendship.friendshipId, accountA, accountB, toIsoString(friendship.createdAtMs)],
    );
  }

  async deleteFriendship(accountA: string, accountB: string): Promise<boolean> {
    const [a, b] = canonicalFriendshipPair(accountA, accountB);
    const result = await this.sql.query(
      `DELETE FROM friendships
       WHERE account_a = $1 AND account_b = $2
       RETURNING friendship_id`,
      [a, b],
    );
    return result.rows.length > 0;
  }

  async deleteAllFriendshipsForAccount(accountId: string): Promise<void> {
    await this.sql.query(
      `DELETE FROM friendships
       WHERE account_a = $1 OR account_b = $1`,
      [accountId],
    );
  }

  async listFriendsForAccount(accountId: string): Promise<readonly PersistedFriendshipRecord[]> {
    const result = await this.sql.query(
      `SELECT friendship_id, account_a, account_b, created_at
       FROM friendships
       WHERE account_a = $1 OR account_b = $1`,
      [accountId],
    );
    return result.rows.map(mapFriendshipRow);
  }

  async saveBlockAndSeverFriendship(
    blockerId: string,
    blockedId: string,
    createdAtMs: number,
  ): Promise<boolean> {
    const [accountA, accountB] = canonicalFriendshipPair(blockerId, blockedId);
    return runInTransaction(this.sql, async (tx) => {
      await tx.query(
        `INSERT INTO blocks (blocker_id, blocked_id, created_at)
         VALUES ($1, $2, $3)
         ON CONFLICT (blocker_id, blocked_id) DO NOTHING`,
        [blockerId, blockedId, toIsoString(createdAtMs)],
      );
      const severed = await tx.query(
        `DELETE FROM friendships
         WHERE account_a = $1 AND account_b = $2
         RETURNING friendship_id`,
        [accountA, accountB],
      );
      return severed.rows.length > 0;
    });
  }

  async saveMediaUpload(upload: PersistedMediaUploadRecord): Promise<void> {
    await this.sql.query(
      `INSERT INTO media_uploads (
         upload_id, object_key, owner_account_id, content_type, width_px, height_px,
         byte_size, sha256, exif_stripped, face_plate_blur_applied, photo_url,
         scheduled_for_deletion, created_at
       ) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13)
       ON CONFLICT (object_key) DO UPDATE SET
         scheduled_for_deletion = EXCLUDED.scheduled_for_deletion`,
      [
        upload.uploadId,
        upload.mediaKey,
        upload.ownerAccountId,
        upload.contentType,
        upload.widthPx,
        upload.heightPx,
        upload.byteSize,
        upload.sha256,
        upload.exifStripped,
        upload.facePlateBlurApplied,
        upload.photoUrl,
        upload.scheduledForDeletion,
        toIsoString(upload.createdAtMs),
      ],
    );
  }

  async markMediaScheduledForDeletion(mediaKey: string): Promise<void> {
    await this.sql.query(
      `UPDATE media_uploads
       SET scheduled_for_deletion = TRUE
       WHERE object_key = $1`,
      [mediaKey],
    );
  }

  async saveMoment(moment: PersistedMomentRecord): Promise<void> {
    await runInTransaction(this.sql, async (tx) => {
      await tx.query(
        `INSERT INTO moments (
           moment_id, sender_account_id, sender_display_name, visibility, card_origin,
           is_learner_edited, term, sense, part_of_speech, phonetic, topic, difficulty,
           target_language, native_language, media_key, photo_url, is_official_seed,
           moderation_status, rejection_reason, created_at, approved_at, expires_at,
           last_active_at, withdrawn_at
         ) VALUES (
           $1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12,
           $13, $14, $15, $16, $17, $18, $19, $20, $21, $22, $23, $24
         )
         ON CONFLICT (moment_id) DO UPDATE SET
           expires_at = EXCLUDED.expires_at,
           approved_at = EXCLUDED.approved_at,
           last_active_at = EXCLUDED.last_active_at,
           moderation_status = EXCLUDED.moderation_status,
           rejection_reason = EXCLUDED.rejection_reason,
           withdrawn_at = EXCLUDED.withdrawn_at`,
        [
          moment.momentId,
          moment.senderAccountId,
          moment.senderDisplayName,
          moment.visibility,
          moment.cardOrigin,
          moment.isLearnerEdited,
          moment.term,
          moment.sense,
          moment.partOfSpeech,
          moment.phonetic,
          moment.topic,
          moment.difficulty,
          moment.targetLanguage,
          moment.nativeLanguage,
          moment.mediaKey,
          moment.photoUrl,
          moment.isOfficialSeed,
          moment.moderationStatus,
          moment.rejectionReason,
          toIsoString(moment.createdAtMs),
          toNullableIsoString(moment.approvedAtMs),
          toNullableIsoString(moment.expiresAtMs),
          toIsoString(moment.lastActivityAtMs),
          toNullableIsoString(moment.withdrawnAtMs),
        ],
      );
      for (const recipientId of moment.recipientAccountIds) {
        await tx.query(
          `INSERT INTO moment_recipients (moment_id, recipient_account_id, created_at)
           VALUES ($1, $2, $3)
           ON CONFLICT (moment_id, recipient_account_id) DO NOTHING`,
          [moment.momentId, recipientId, toIsoString(moment.createdAtMs)],
        );
      }
    });
  }

  async updateMoment(moment: PersistedMomentRecord): Promise<void> {
    await this.sql.query(
      `UPDATE moments
       SET expires_at = $2,
           approved_at = $3,
           last_active_at = $4,
           moderation_status = $5,
           rejection_reason = $6,
           withdrawn_at = $7
       WHERE moment_id = $1`,
      [
        moment.momentId,
        toNullableIsoString(moment.expiresAtMs),
        toNullableIsoString(moment.approvedAtMs),
        toIsoString(moment.lastActivityAtMs),
        moment.moderationStatus,
        moment.rejectionReason,
        toNullableIsoString(moment.withdrawnAtMs),
      ],
    );
  }

  async saveMomentSave(
    momentId: string,
    saverAccountId: string,
    savedAtMs: number,
    refreshLastActive: boolean,
  ): Promise<void> {
    await runInTransaction(this.sql, async (tx) => {
      await tx.query(
        `INSERT INTO moment_saves (moment_id, saver_account_id, saved_at)
         VALUES ($1, $2, $3)
         ON CONFLICT (moment_id, saver_account_id) DO NOTHING`,
        [momentId, saverAccountId, toIsoString(savedAtMs)],
      );
      if (refreshLastActive) {
        await tx.query(
          `UPDATE moments
           SET last_active_at = GREATEST(last_active_at, $2)
           WHERE moment_id = $1`,
          [momentId, toIsoString(savedAtMs)],
        );
      }
    });
  }

  async upsertPushToken(
    accountId: string,
    platform: PushPlatform,
    token: string,
    updatedAtMs: number,
  ): Promise<void> {
    await this.sql.query(
      `INSERT INTO push_tokens (account_id, platform, token, updated_at)
       VALUES ($1, $2, $3, $4)
       ON CONFLICT (account_id, platform) DO UPDATE SET
         token = EXCLUDED.token,
         updated_at = EXCLUDED.updated_at`,
      [accountId, platform, token, toIsoString(updatedAtMs)],
    );
  }

  async deletePushTokensForAccount(accountId: string): Promise<void> {
    await this.sql.query(`DELETE FROM push_tokens WHERE account_id = $1`, [accountId]);
  }

  async upsertModerationCase(record: PersistedModerationCaseRecord): Promise<void> {
    await this.sql.query(
      `INSERT INTO moderation_cases (
         case_id, moment_id, sender_account_id, status, report_count,
         decision, public_reason, created_at, resolved_at
       ) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)
       ON CONFLICT (case_id) DO UPDATE SET
         status = EXCLUDED.status,
         report_count = EXCLUDED.report_count,
         decision = EXCLUDED.decision,
         public_reason = EXCLUDED.public_reason,
         resolved_at = EXCLUDED.resolved_at`,
      [
        record.caseId,
        record.momentId,
        record.senderAccountId,
        record.status,
        record.reportCount,
        record.decision,
        record.publicReason,
        toIsoString(record.createdAtMs),
        toNullableIsoString(record.resolvedAtMs),
      ],
    );
  }

  async appendModerationAudit(entry: ModerationAuditEntry): Promise<void> {
    await this.sql.query(
      `INSERT INTO moderation_audit (
         audit_id, moderator_subject, action, target_id, detail, audit_notes, recorded_at
       ) VALUES ($1, $2, $3, $4, $5, $6, $7)`,
      [
        entry.audit_id,
        entry.moderator_subject,
        entry.action,
        entry.target_id,
        entry.detail,
        entry.audit_notes,
        entry.recorded_at_utc,
      ],
    );
  }

  async enqueueMediaHardDelete(entry: PersistedHardDeleteEntry): Promise<void> {
    await this.sql.query(
      `INSERT INTO media_hard_delete_queue (
         queue_id, media_key, reason, scheduled_at, delete_after_at
       ) VALUES ($1, $2, $3, $4, $5)`,
      [
        entry.queueId,
        entry.media_key,
        entry.reason,
        entry.scheduled_at_utc,
        entry.purge_deadline_utc,
      ],
    );
  }

  async listDueMediaHardDeletes(
    asOfMs: number,
    limit = 100,
  ): Promise<readonly PersistedHardDeleteEntry[]> {
    const result = await this.sql.query(
      `SELECT queue_id, media_key, reason, scheduled_at, delete_after_at, completed_at
       FROM media_hard_delete_queue
       WHERE completed_at IS NULL AND delete_after_at <= $1
       ORDER BY delete_after_at ASC
       LIMIT $2`,
      [toIsoString(asOfMs), limit],
    );
    return result.rows.map(mapHardDeleteRow);
  }

  async markMediaHardDeleteCompleted(queueId: string, completedAtMs: number): Promise<void> {
    await this.sql.query(
      `UPDATE media_hard_delete_queue
       SET completed_at = $2
       WHERE queue_id = $1`,
      [queueId, toIsoString(completedAtMs)],
    );
  }
}
