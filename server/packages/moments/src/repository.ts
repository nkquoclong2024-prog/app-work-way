import { randomUUID } from "node:crypto";
import { TZDate } from "@date-fns/tz";
import { format } from "date-fns";
import {
  isValidUuid,
  pushBoundedEntry,
  resolveMaxEntries,
  setBoundedEntry,
} from "@wordway/server-auth";
import type {
  CardOrigin,
  Difficulty,
  LanguageCode,
  PartOfSpeech,
  TargetLanguageCode,
} from "@wordway/contracts";
import type { SqlExecutor } from "./migrations.js";
import type { PushTarget } from "./push.js";
import type {
  AuthProvider,
  MediaHardDeleteEntry,
  ModerationAuditEntry,
  ModerationCaseStatus,
  ModerationDecision,
  ModerationStatus,
  MomentVisibility,
  PushPlatform,
  ReportReasonCode,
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
  readonly refreshExpiresAtMs: number;
  readonly createdAtMs: number;
  readonly rotatedAtMs: number | null;
  readonly revokedAtMs: number | null;
}

export type RotateSessionRepoResult =
  | {
      readonly status: "OK";
      readonly account: PersistedAccountRecord;
      readonly circleCount: number;
    }
  | {
      readonly status:
        | "NOT_FOUND"
        | "REPLAY_REVOKED"
        | "EXPIRED"
        | "ACCOUNT_DELETED"
        | "ACCOUNT_SUSPENDED";
    };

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

export interface FriendWithAccountRow {
  readonly friendshipId: string;
  readonly friendAccountId: string;
  readonly friendDisplayName: string;
  readonly createdAtMs: number;
}

export interface SentMomentRow {
  readonly moment: PersistedMomentRecord;
  readonly saveCount: number;
  /** Populated for DIRECT Moments only (PRD F-79: never expose saver identities on PUBLIC Moments). */
  readonly savedByFriends: readonly {
    readonly accountId: string;
    readonly displayName: string;
    readonly savedAtMs: number;
  }[];
}

export interface DiscoverMomentRow {
  readonly moment: PersistedMomentRecord;
  readonly saveCount: number;
}

export type AcceptFriendInviteRepoResult =
  | {
      readonly status: "OK";
      readonly friendship: PersistedFriendshipRecord;
      readonly inviterAccountId: string;
      readonly inviterDisplayName: string;
      readonly accepterCircleCount: number;
    }
  | {
      readonly status:
        | "INVITE_INVALID"
        | "INVITER_UNAVAILABLE"
        | "SELF_INVITE"
        | "BLOCKED"
        | "CIRCLE_LIMIT_REACHED";
    };

export type ResolveModerationCaseResult =
  | { readonly status: "OK"; readonly record: PersistedModerationCaseRecord }
  | { readonly status: "NOT_FOUND" }
  | { readonly status: "ALREADY_RESOLVED" };

export interface EmailOtpChallengeStore {
  saveEmailOtpChallenge(challenge: EmailOtpChallengeRecord): Promise<void>;
  findLatestActiveEmailOtpChallenge(normalizedEmail: string): Promise<EmailOtpChallengeRecord | null>;
  findActiveEmailOtpChallengeById(
    challengeId: string,
    normalizedEmail: string,
  ): Promise<EmailOtpChallengeRecord | null>;
  incrementEmailOtpAttempts(
    challengeId: string,
    nowMs?: number,
    maxAttempts?: number,
  ): Promise<number>;
  consumeEmailOtpChallenge(
    challengeId: string,
    consumedAtMs: number,
    maxAttempts?: number,
  ): Promise<boolean>;
}

/**
 * Single source of truth persistence seam for `@wordway/moments` (ADR-0004, ADR-0006).
 * Implemented by `PostgresMomentsRepository` in production and `InMemoryMomentsRepository` in tests.
 */
export interface MomentsRepository extends EmailOtpChallengeStore {
  ping(): Promise<boolean>;
  ensureOfficialSeeds(seeds: readonly PersistedMomentRecord[]): Promise<void>;

  findAccountById(accountId: string): Promise<PersistedAccountRecord | null>;
  findActiveAccountByProvider(
    provider: AuthProvider,
    providerSubject: string,
  ): Promise<PersistedAccountRecord | null>;
  findActiveSessionWithAccount(
    accessTokenHash: string,
    nowMs: number,
  ): Promise<{
    readonly session: PersistedSessionRecord;
    readonly account: PersistedAccountRecord;
  } | null>;
  countFriendsForAccount(accountId: string): Promise<number>;
  listFriendsForAccount(accountId: string): Promise<readonly PersistedFriendshipRecord[]>;
  listFriendsWithAccounts(accountId: string): Promise<readonly FriendWithAccountRow[]>;
  areFriends(accountA: string, accountB: string): Promise<boolean>;
  isBlockedEitherWay(accountA: string, accountB: string): Promise<boolean>;
  getCircleAndBlockStatus(
    accountId: string,
    targetAccountIds: readonly string[],
  ): Promise<{
    readonly friendIds: ReadonlySet<string>;
    readonly blockedEitherWayIds: ReadonlySet<string>;
  }>;
  findMediaUploadByKey(mediaKey: string): Promise<PersistedMediaUploadRecord | null>;
  hasActiveMomentWithMediaKey(mediaKey: string): Promise<boolean>;
  findMomentById(momentId: string): Promise<PersistedMomentRecord | null>;
  findMomentsByIds(
    momentIds: readonly string[],
  ): Promise<ReadonlyMap<string, PersistedMomentRecord>>;
  findLatestMomentIdBySender(senderAccountId: string): Promise<string | null>;
  listInboxMoments(params: {
    readonly recipientAccountId: string;
    readonly nowMs: number;
    readonly offset: number;
    readonly limit: number;
  }): Promise<{ readonly items: readonly PersistedMomentRecord[]; readonly hasMore: boolean }>;
  listSentMoments(params: {
    readonly senderAccountId: string;
    readonly offset: number;
    readonly limit: number;
  }): Promise<{ readonly items: readonly SentMomentRow[]; readonly hasMore: boolean }>;
  listDiscoverMoments(params: {
    readonly viewerAccountId: string;
    readonly targetLanguage: TargetLanguageCode;
    readonly nowMs: number;
    readonly inactivityWindowMs: number;
    readonly offset: number;
    readonly limit: number;
  }): Promise<{ readonly items: readonly DiscoverMomentRow[]; readonly hasMore: boolean }>;
  listPushTokensForAccounts(accountIds: readonly string[]): Promise<readonly PushTarget[]>;
  listModerationCases(params: {
    readonly status: ModerationCaseStatus;
    readonly offset: number;
    readonly limit: number;
  }): Promise<{ readonly items: readonly PersistedModerationCaseRecord[]; readonly hasMore: boolean }>;
  findModerationCaseById(caseId: string): Promise<PersistedModerationCaseRecord | null>;
  listModerationAuditLog(limit?: number): Promise<readonly ModerationAuditEntry[]>;
  listDueMediaHardDeletes(asOfMs: number, limit?: number): Promise<readonly PersistedHardDeleteEntry[]>;
  listPendingMediaHardDeletes(): Promise<readonly PersistedHardDeleteEntry[]>;

  // Single-table writes
  saveSession(session: PersistedSessionRecord): Promise<void>;
  revokeSessionById(sessionId: string, revokedAtMs: number): Promise<boolean>;
  saveFriendInvite(invite: PersistedInviteRecord): Promise<void>;
  deleteFriendship(accountA: string, accountB: string): Promise<boolean>;
  saveMediaUpload(upload: PersistedMediaUploadRecord): Promise<void>;
  updateMomentExpiry(momentId: string, expiresAtMs: number): Promise<void>;
  updateAccountDiscoverEnabled(
    accountId: string,
    discoverEnabled: boolean,
    updatedAtMs: number,
  ): Promise<void>;
  upsertPushToken(
    accountId: string,
    platform: PushPlatform,
    token: string,
    updatedAtMs: number,
  ): Promise<void>;
  markMediaHardDeleteCompleted(queueId: string, completedAtMs: number): Promise<void>;

  // Atomic multi-table domain writes (Postgres transaction / InMemory atomic mirror)
  rotateSessionByRefreshToken(params: {
    readonly refreshTokenHash: string;
    readonly nowMs: number;
    readonly nextSession: {
      readonly sessionId: string;
      readonly accessTokenHash: string;
      readonly refreshTokenHash: string;
      readonly expiresAtMs: number;
      readonly refreshExpiresAtMs: number;
    };
  }): Promise<RotateSessionRepoResult>;
  createAccountWithSession(
    account: PersistedAccountRecord,
    session: PersistedSessionRecord,
  ): Promise<
    { readonly ok: true } | { readonly ok: false; readonly reason: "DUPLICATE_PROVIDER_IDENTITY" }
  >;
  deleteAccountCascade(params: {
    readonly accountId: string;
    readonly deletedAtMs: number;
    readonly hardDeleteWindowMs: number;
  }): Promise<boolean>;
  acceptFriendInviteAtomic(params: {
    readonly code: string;
    readonly accepterAccountId: string;
    readonly friendshipId: string;
    readonly nowMs: number;
    readonly circleLimit: number;
  }): Promise<AcceptFriendInviteRepoResult>;
  saveBlockAndSeverFriendship(
    blockerId: string,
    blockedId: string,
    createdAtMs: number,
  ): Promise<boolean>;
  createMomentWithModerationOutcome(params: {
    readonly moment: PersistedMomentRecord;
    readonly openCase?: { readonly caseId: string; readonly createdAtMs: number };
    readonly rejectionStrike?: {
      readonly accountId: string;
      readonly nowMs: number;
      readonly strikeWindowMs: number;
      readonly strikeThreshold: number;
      readonly strikeCaseId: string;
    };
  }): Promise<
    { readonly ok: true } | { readonly ok: false; readonly reason: "MEDIA_KEY_ALREADY_USED" }
  >;
  withdrawMomentAndQueueDelete(params: {
    readonly momentId: string;
    readonly senderAccountId: string;
    readonly nowMs: number;
    readonly hardDeleteWindowMs: number;
    readonly queueId: string;
  }): Promise<"WITHDRAWN" | "NOT_FOUND" | "FORBIDDEN">;
  recordMomentSave(params: {
    readonly momentId: string;
    readonly saverAccountId: string;
    readonly nowMs: number;
    readonly refreshLastActive: boolean;
  }): Promise<{ readonly savedAtMs: number }>;
  openOrIncrementModerationCase(params: {
    readonly caseId: string;
    readonly momentId: string;
    readonly senderAccountId: string;
    readonly nowMs: number;
    readonly reporterAccountId?: string;
    readonly reasonCode?: ReportReasonCode;
  }): Promise<PersistedModerationCaseRecord>;
  resolveModerationCaseAtomic(params: {
    readonly caseId: string;
    readonly decision: ModerationDecision;
    readonly publicReason: string | null;
    readonly nowMs: number;
    readonly hardDeleteWindowMs: number;
    readonly queueId: string;
    readonly auditEntry: ModerationAuditEntry;
  }): Promise<ResolveModerationCaseResult>;
  suspendAccountAtomic(params: {
    readonly accountId: string;
    readonly nowMs: number;
    readonly hardDeleteWindowMs: number;
    readonly auditEntry: ModerationAuditEntry;
  }): Promise<"SUSPENDED" | "NOT_FOUND">;
  unsuspendAccountAtomic(params: {
    readonly accountId: string;
    readonly nowMs: number;
    readonly auditEntry: ModerationAuditEntry;
  }): Promise<"UNSUSPENDED" | "NOT_FOUND">;
  purgeInactivePublicMomentsAtomic(params: {
    readonly nowMs: number;
    readonly inactivityWindowMs: number;
    readonly hardDeleteWindowMs: number;
  }): Promise<number>;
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

const ICT_TIME_ZONE = "Asia/Ho_Chi_Minh";

function toIsoDateOnly(value: unknown): string {
  if (value instanceof Date) {
    return format(new TZDate(value, ICT_TIME_ZONE), "yyyy-MM-dd");
  }
  return String(value).slice(0, 10);
}

function parseBigIntArray(value: unknown): readonly number[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.map((entry) => Number(entry)).filter((entry) => Number.isFinite(entry));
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

const DEFAULT_REFRESH_FALLBACK_TTL_MS = 30 * 24 * 60 * 60 * 1000;

function mapSessionRow(row: Record<string, unknown>): PersistedSessionRecord {
  const expiresAtMs = toTimestampMs(row["expires_at"]);
  const createdAtMs = toTimestampMs(row["created_at"]);
  const refreshExpiresAtMs =
    row["refresh_expires_at"] !== null && row["refresh_expires_at"] !== undefined
      ? toTimestampMs(row["refresh_expires_at"])
      : Math.max(expiresAtMs, createdAtMs + DEFAULT_REFRESH_FALLBACK_TTL_MS);
  return {
    sessionId: String(row["session_id"]),
    accountId: String(row["account_id"]),
    accessTokenHash: String(row["access_token_hash"]),
    refreshTokenHash: String(row["refresh_token_hash"]),
    expiresAtMs,
    refreshExpiresAtMs,
    createdAtMs,
    rotatedAtMs: toNullableTimestampMs(row["rotated_at"]),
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

function mapInviteRow(row: Record<string, unknown>): PersistedInviteRecord {
  return {
    code: String(row["code"]),
    inviterAccountId: String(row["inviter_account_id"]),
    expiresAtMs: toTimestampMs(row["expires_at"]),
    usedByAccountId:
      row["used_by"] !== null && row["used_by"] !== undefined ? String(row["used_by"]) : null,
    usedAtMs: toNullableTimestampMs(row["used_at"]),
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

function mapMediaUploadRow(row: Record<string, unknown>): PersistedMediaUploadRecord {
  return {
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
  };
}

function mapMomentRow(
  row: Record<string, unknown>,
  recipientAccountIds: readonly string[],
  savesByAccount: Readonly<Record<string, number>>,
): PersistedMomentRecord {
  return {
    momentId: String(row["moment_id"]),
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
    recipientAccountIds,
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
    savesByAccount,
  };
}

function mapModerationCaseRow(row: Record<string, unknown>): PersistedModerationCaseRecord {
  return {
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
  };
}

function mapAuditRow(row: Record<string, unknown>): ModerationAuditEntry {
  return {
    audit_id: String(row["audit_id"]),
    moderator_subject: String(row["moderator_subject"]),
    action: String(row["action"]) as ModerationAuditEntry["action"],
    target_id: String(row["target_id"]),
    detail: String(row["detail"]),
    audit_notes: String(row["audit_notes"]),
    recorded_at_utc: toIsoString(toTimestampMs(row["recorded_at"])),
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

const DEFAULT_AUDIT_LOG_LIMIT = 100;
const MAX_AUDIT_LOG_LIMIT = 1000;
function clampAuditLogLimit(limit: number | undefined): number {
  if (limit === undefined || !Number.isFinite(limit)) {
    return DEFAULT_AUDIT_LOG_LIMIT;
  }
  return Math.min(Math.max(Math.trunc(limit), 1), MAX_AUDIT_LOG_LIMIT);
}

function isPgUniqueViolation(err: unknown, expectedConstraint?: string): boolean {
  if (typeof err !== "object" || err === null) {
    return false;
  }
  const code = "code" in err ? err.code : undefined;
  if (code !== "23505") {
    return false;
  }
  if (!expectedConstraint) {
    return true;
  }
  const constraint = "constraint" in err && typeof err.constraint === "string" ? err.constraint : "";
  if (constraint === expectedConstraint) {
    return true;
  }
  const message = err instanceof Error ? err.message : "";
  return message.includes(expectedConstraint);
}

export interface InMemoryMomentsRepositoryOptions {
  readonly maxEntries?: number;
}

/**
 * Local-substitutable in-memory `MomentsRepository` stand-in for fast unit tests.
 */
export class InMemoryMomentsRepository implements MomentsRepository {
  private readonly maxEntries: number;
  private readonly accounts = new Map<string, PersistedAccountRecord>();
  private readonly sessions = new Map<string, PersistedSessionRecord>();
  private readonly accessHashToSessionId = new Map<string, string>();
  private readonly refreshHashToSessionId = new Map<string, string>();
  private readonly otpChallenges = new Map<string, EmailOtpChallengeRecord>();
  private readonly invites = new Map<string, PersistedInviteRecord>();
  private readonly friendships = new Map<string, PersistedFriendshipRecord>();
  private readonly blocks = new Map<string, PersistedBlockRecord>();
  private readonly mediaUploads = new Map<string, PersistedMediaUploadRecord>();
  private readonly moments = new Map<string, PersistedMomentRecord>();
  private readonly pushTokens = new Map<string, PersistedPushTokenRecord>();
  private readonly moderationCases = new Map<string, PersistedModerationCaseRecord>();
  private readonly momentReports = new Map<string, { readonly reasonCode: ReportReasonCode; readonly createdAtMs: number }>();
  private readonly auditLog: ModerationAuditEntry[] = [];
  private readonly hardDeleteQueue = new Map<string, PersistedHardDeleteEntry>();

  constructor(options: InMemoryMomentsRepositoryOptions = {}) {
    this.maxEntries = resolveMaxEntries(options.maxEntries);
  }

  async ping(): Promise<boolean> {
    return true;
  }

  private cloneMoment(m: PersistedMomentRecord): PersistedMomentRecord {
    return {
      ...m,
      recipientAccountIds: [...m.recipientAccountIds],
      savesByAccount: { ...m.savesByAccount },
    };
  }

  private hasActiveMediaReferenceSync(mediaKey: string): boolean {
    for (const m of this.moments.values()) {
      if (
        m.mediaKey === mediaKey &&
        m.withdrawnAtMs === null &&
        m.moderationStatus !== "HIDDEN"
      ) {
        return true;
      }
    }
    return false;
  }

  private scheduleHardDeleteSync(
    mediaKey: string,
    reason: MediaHardDeleteEntry["reason"],
    nowMs: number,
    hardDeleteWindowMs: number,
    queueId: string,
  ): void {
    if (this.hasActiveMediaReferenceSync(mediaKey)) {
      return;
    }
    const media = this.mediaUploads.get(mediaKey);
    if (media && !media.scheduledForDeletion) {
      setBoundedEntry(
        this.mediaUploads,
        mediaKey,
        { ...media, scheduledForDeletion: true },
        this.maxEntries,
      );
    }
    setBoundedEntry(
      this.hardDeleteQueue,
      queueId,
      {
        queueId,
        media_key: mediaKey,
        scheduled_at_utc: toIsoString(nowMs),
        purge_deadline_utc: toIsoString(nowMs + hardDeleteWindowMs),
        reason,
        completedAtMs: null,
      },
      this.maxEntries,
    );
  }

  private openOrIncrementCaseSync(
    caseId: string,
    momentId: string,
    senderAccountId: string,
    nowMs: number,
  ): PersistedModerationCaseRecord {
    for (const existing of this.moderationCases.values()) {
      if (existing.momentId === momentId && existing.status === "OPEN") {
        const updated: PersistedModerationCaseRecord = {
          ...existing,
          reportCount: existing.reportCount + 1,
        };
        setBoundedEntry(this.moderationCases, existing.caseId, updated, this.maxEntries);
        return { ...updated };
      }
    }
    const created: PersistedModerationCaseRecord = {
      caseId,
      momentId,
      senderAccountId,
      status: "OPEN",
      reportCount: 1,
      decision: null,
      publicReason: null,
      createdAtMs: nowMs,
      resolvedAtMs: null,
    };
    setBoundedEntry(this.moderationCases, caseId, created, this.maxEntries);
    return { ...created };
  }

  private isBlockedSync(a: string, b: string): boolean {
    return this.blocks.has(`${a}:${b}`) || this.blocks.has(`${b}:${a}`);
  }

  private countFriendsSync(accountId: string): number {
    let count = 0;
    for (const f of this.friendships.values()) {
      if (f.accountA === accountId || f.accountB === accountId) {
        count += 1;
      }
    }
    return count;
  }

  async ensureOfficialSeeds(seeds: readonly PersistedMomentRecord[]): Promise<void> {
    for (const seed of seeds) {
      if (!this.moments.has(seed.momentId)) {
        this.moments.set(seed.momentId, this.cloneMoment(seed));
      }
    }
  }

  async findAccountById(accountId: string): Promise<PersistedAccountRecord | null> {
    const row = this.accounts.get(accountId);
    return row ? { ...row, rejectionTimestampsMs: [...row.rejectionTimestampsMs] } : null;
  }

  async findActiveAccountByProvider(
    provider: AuthProvider,
    providerSubject: string,
  ): Promise<PersistedAccountRecord | null> {
    for (const acc of this.accounts.values()) {
      if (
        acc.provider === provider &&
        acc.providerSubject === providerSubject &&
        acc.status !== "DELETED" &&
        acc.deletedAtMs === null
      ) {
        return { ...acc, rejectionTimestampsMs: [...acc.rejectionTimestampsMs] };
      }
    }
    return null;
  }

  private storeSessionSync(session: PersistedSessionRecord): void {
    const existing = this.sessions.get(session.sessionId);
    if (existing) {
      this.accessHashToSessionId.delete(existing.accessTokenHash);
      this.refreshHashToSessionId.delete(existing.refreshTokenHash);
      this.sessions.delete(session.sessionId);
    } else if (this.sessions.size >= this.maxEntries) {
      const oldestKey = this.sessions.keys().next().value;
      if (oldestKey !== undefined) {
        const evicted = this.sessions.get(oldestKey);
        this.sessions.delete(oldestKey);
        if (evicted) {
          this.accessHashToSessionId.delete(evicted.accessTokenHash);
          this.refreshHashToSessionId.delete(evicted.refreshTokenHash);
        }
      }
    }
    this.sessions.set(session.sessionId, { ...session });
    this.accessHashToSessionId.set(session.accessTokenHash, session.sessionId);
    this.refreshHashToSessionId.set(session.refreshTokenHash, session.sessionId);
  }

  async findActiveSessionWithAccount(
    accessTokenHash: string,
    nowMs: number,
  ): Promise<{
    readonly session: PersistedSessionRecord;
    readonly account: PersistedAccountRecord;
  } | null> {
    const sessionId = this.accessHashToSessionId.get(accessTokenHash);
    const session = sessionId ? this.sessions.get(sessionId) : undefined;
    if (!session || session.revokedAtMs !== null || session.expiresAtMs <= nowMs) {
      return null;
    }
    const account = this.accounts.get(session.accountId);
    if (!account) {
      return null;
    }
    return {
      session: { ...session },
      account: { ...account, rejectionTimestampsMs: [...account.rejectionTimestampsMs] },
    };
  }

  async saveEmailOtpChallenge(challenge: EmailOtpChallengeRecord): Promise<void> {
    const normalizedEmail = challenge.email.trim().toLowerCase();
    for (const [id, existing] of this.otpChallenges.entries()) {
      if (existing.email === normalizedEmail && existing.consumedAtMs === null) {
        this.otpChallenges.set(id, { ...existing, consumedAtMs: challenge.createdAtMs });
      }
    }
    setBoundedEntry(
      this.otpChallenges,
      challenge.challengeId,
      { ...challenge, email: normalizedEmail },
      this.maxEntries,
    );
  }

  async findLatestActiveEmailOtpChallenge(
    normalizedEmail: string,
  ): Promise<EmailOtpChallengeRecord | null> {
    const target = normalizedEmail.trim().toLowerCase();
    const candidates = [...this.otpChallenges.values()]
      .filter((row) => row.email === target && row.consumedAtMs === null)
      .sort((a, b) => b.createdAtMs - a.createdAtMs);
    const latest = candidates[0];
    return latest ? { ...latest } : null;
  }

  async findActiveEmailOtpChallengeById(
    challengeId: string,
    normalizedEmail: string,
  ): Promise<EmailOtpChallengeRecord | null> {
    const existing = this.otpChallenges.get(challengeId.trim());
    const target = normalizedEmail.trim().toLowerCase();
    if (!existing || existing.email !== target || existing.consumedAtMs !== null) {
      return null;
    }
    return { ...existing };
  }

  async incrementEmailOtpAttempts(
    challengeId: string,
    nowMs?: number,
    maxAttempts = 5,
  ): Promise<number> {
    const existing = this.otpChallenges.get(challengeId);
    if (
      !existing ||
      existing.consumedAtMs !== null ||
      existing.attempts >= maxAttempts ||
      (nowMs !== undefined && existing.expiresAtMs <= nowMs)
    ) {
      return existing?.attempts ?? 0;
    }
    const next = existing.attempts + 1;
    this.otpChallenges.set(challengeId, { ...existing, attempts: next });
    return next;
  }

  async consumeEmailOtpChallenge(
    challengeId: string,
    consumedAtMs: number,
    maxAttempts = 5,
  ): Promise<boolean> {
    const existing = this.otpChallenges.get(challengeId);
    if (
      !existing ||
      existing.consumedAtMs !== null ||
      existing.attempts >= maxAttempts ||
      existing.expiresAtMs <= consumedAtMs
    ) {
      return false;
    }
    this.otpChallenges.set(challengeId, { ...existing, consumedAtMs });
    return true;
  }

  async countFriendsForAccount(accountId: string): Promise<number> {
    return this.countFriendsSync(accountId);
  }

  async listFriendsForAccount(accountId: string): Promise<readonly PersistedFriendshipRecord[]> {
    return [...this.friendships.values()]
      .filter((f) => f.accountA === accountId || f.accountB === accountId)
      .map((f) => ({ ...f }));
  }

  async listFriendsWithAccounts(accountId: string): Promise<readonly FriendWithAccountRow[]> {
    const rows: FriendWithAccountRow[] = [];
    for (const f of this.friendships.values()) {
      const friendId =
        f.accountA === accountId ? f.accountB : f.accountB === accountId ? f.accountA : null;
      if (!friendId) continue;
      const friend = this.accounts.get(friendId);
      if (friend && friend.status !== "DELETED" && friend.deletedAtMs === null) {
        rows.push({
          friendshipId: f.friendshipId,
          friendAccountId: friend.accountId,
          friendDisplayName: friend.displayName,
          createdAtMs: f.createdAtMs,
        });
      }
    }
    rows.sort((a, b) => a.friendDisplayName.localeCompare(b.friendDisplayName));
    return rows;
  }

  async areFriends(accountA: string, accountB: string): Promise<boolean> {
    const [a, b] = canonicalFriendshipPair(accountA, accountB);
    return this.friendships.has(`${a}:${b}`);
  }

  async isBlockedEitherWay(accountA: string, accountB: string): Promise<boolean> {
    return this.isBlockedSync(accountA, accountB);
  }

  async getCircleAndBlockStatus(
    accountId: string,
    targetAccountIds: readonly string[],
  ): Promise<{
    readonly friendIds: ReadonlySet<string>;
    readonly blockedEitherWayIds: ReadonlySet<string>;
  }> {
    const friendIds = new Set<string>();
    const blockedEitherWayIds = new Set<string>();
    for (const targetId of targetAccountIds) {
      const [a, b] = canonicalFriendshipPair(accountId, targetId);
      if (this.friendships.has(`${a}:${b}`)) {
        friendIds.add(targetId);
      }
      if (this.isBlockedSync(accountId, targetId)) {
        blockedEitherWayIds.add(targetId);
      }
    }
    return { friendIds, blockedEitherWayIds };
  }

  async findMediaUploadByKey(mediaKey: string): Promise<PersistedMediaUploadRecord | null> {
    const row = this.mediaUploads.get(mediaKey);
    return row ? { ...row } : null;
  }

  async hasActiveMomentWithMediaKey(mediaKey: string): Promise<boolean> {
    for (const m of this.moments.values()) {
      if (m.mediaKey === mediaKey && m.withdrawnAtMs === null) {
        return true;
      }
    }
    return false;
  }

  async findMomentById(momentId: string): Promise<PersistedMomentRecord | null> {
    const row = this.moments.get(momentId);
    return row ? this.cloneMoment(row) : null;
  }

  async findMomentsByIds(
    momentIds: readonly string[],
  ): Promise<ReadonlyMap<string, PersistedMomentRecord>> {
    const out = new Map<string, PersistedMomentRecord>();
    for (const id of momentIds) {
      const row = this.moments.get(id);
      if (row) {
        out.set(id, this.cloneMoment(row));
      }
    }
    return out;
  }

  async findLatestMomentIdBySender(senderAccountId: string): Promise<string | null> {
    const list = [...this.moments.values()]
      .filter((m) => m.senderAccountId === senderAccountId)
      .sort((a, b) => b.createdAtMs - a.createdAtMs);
    return list[0]?.momentId ?? null;
  }

  async listInboxMoments(params: {
    readonly recipientAccountId: string;
    readonly nowMs: number;
    readonly offset: number;
    readonly limit: number;
  }): Promise<{ readonly items: readonly PersistedMomentRecord[]; readonly hasMore: boolean }> {
    const eligible: PersistedMomentRecord[] = [];
    for (const m of this.moments.values()) {
      if (m.visibility !== "DIRECT" || m.withdrawnAtMs !== null) continue;
      if (m.moderationStatus !== "APPROVED") continue;
      if (m.expiresAtMs !== null && m.expiresAtMs <= params.nowMs) continue;
      if (!m.recipientAccountIds.includes(params.recipientAccountId)) continue;
      if (!m.senderAccountId) continue;
      const [a, b] = canonicalFriendshipPair(params.recipientAccountId, m.senderAccountId);
      if (!this.friendships.has(`${a}:${b}`)) continue;
      if (this.isBlockedSync(params.recipientAccountId, m.senderAccountId)) continue;
      const sender = this.accounts.get(m.senderAccountId);
      if (!sender || sender.status !== "ACTIVE" || sender.deletedAtMs !== null) continue;
      eligible.push(this.cloneMoment(m));
    }
    eligible.sort((a, b) => b.createdAtMs - a.createdAtMs);
    const items = eligible.slice(params.offset, params.offset + params.limit);
    return { items, hasMore: params.offset + params.limit < eligible.length };
  }

  async listSentMoments(params: {
    readonly senderAccountId: string;
    readonly offset: number;
    readonly limit: number;
  }): Promise<{ readonly items: readonly SentMomentRow[]; readonly hasMore: boolean }> {
    const mine = [...this.moments.values()]
      .filter((m) => m.senderAccountId === params.senderAccountId && m.withdrawnAtMs === null)
      .sort((a, b) => b.createdAtMs - a.createdAtMs);
    const slice = mine.slice(params.offset, params.offset + params.limit);
    const items: SentMomentRow[] = slice.map((m) => {
      const saveEntries = Object.entries(m.savesByAccount);
      if (m.visibility === "DIRECT") {
        const savedByFriends: Array<{
          readonly accountId: string;
          readonly displayName: string;
          readonly savedAtMs: number;
        }> = [];
        for (const [saverId, savedAtMs] of saveEntries) {
          const saver = this.accounts.get(saverId);
          if (saver && saver.status !== "DELETED" && saver.deletedAtMs === null) {
            savedByFriends.push({
              accountId: saver.accountId,
              displayName: saver.displayName,
              savedAtMs,
            });
          }
        }
        savedByFriends.sort((a, b) => b.savedAtMs - a.savedAtMs);
        return { moment: this.cloneMoment(m), saveCount: saveEntries.length, savedByFriends };
      }
      return { moment: this.cloneMoment(m), saveCount: saveEntries.length, savedByFriends: [] };
    });
    return { items, hasMore: params.offset + params.limit < mine.length };
  }

  async listDiscoverMoments(params: {
    readonly viewerAccountId: string;
    readonly targetLanguage: TargetLanguageCode;
    readonly nowMs: number;
    readonly inactivityWindowMs: number;
    readonly offset: number;
    readonly limit: number;
  }): Promise<{ readonly items: readonly DiscoverMomentRow[]; readonly hasMore: boolean }> {
    const eligible: PersistedMomentRecord[] = [];
    for (const m of this.moments.values()) {
      if (m.visibility !== "PUBLIC" || m.withdrawnAtMs !== null) continue;
      if (m.moderationStatus !== "APPROVED") continue;
      if (m.targetLanguage !== params.targetLanguage) continue;
      if (!m.isOfficialSeed && params.nowMs - m.lastActivityAtMs >= params.inactivityWindowMs) {
        continue;
      }
      if (m.senderAccountId) {
        if (this.isBlockedSync(params.viewerAccountId, m.senderAccountId)) continue;
        const sender = this.accounts.get(m.senderAccountId);
        if (!sender || sender.status !== "ACTIVE" || sender.deletedAtMs !== null) continue;
      }
      eligible.push(this.cloneMoment(m));
    }
    eligible.sort((a, b) => {
      if (a.isOfficialSeed !== b.isOfficialSeed) {
        return a.isOfficialSeed ? 1 : -1;
      }
      return (b.approvedAtMs ?? b.createdAtMs) - (a.approvedAtMs ?? a.createdAtMs);
    });
    const slice = eligible.slice(params.offset, params.offset + params.limit);
    return {
      items: slice.map((moment) => ({
        moment,
        saveCount: Object.keys(moment.savesByAccount).length,
      })),
      hasMore: params.offset + params.limit < eligible.length,
    };
  }

  async listPushTokensForAccounts(accountIds: readonly string[]): Promise<readonly PushTarget[]> {
    const idSet = new Set(accountIds);
    const out: PushTarget[] = [];
    for (const row of this.pushTokens.values()) {
      if (!idSet.has(row.accountId)) continue;
      const account = this.accounts.get(row.accountId);
      if (!account || account.status !== "ACTIVE" || account.deletedAtMs !== null) continue;
      out.push({ accountId: row.accountId, platform: row.platform, token: row.token });
    }
    return out;
  }

  async listModerationCases(params: {
    readonly status: ModerationCaseStatus;
    readonly offset: number;
    readonly limit: number;
  }): Promise<{ readonly items: readonly PersistedModerationCaseRecord[]; readonly hasMore: boolean }> {
    const matching = [...this.moderationCases.values()]
      .filter((c) => c.status === params.status)
      .sort((a, b) => b.createdAtMs - a.createdAtMs);
    const items = matching.slice(params.offset, params.offset + params.limit).map((c) => ({ ...c }));
    return { items, hasMore: params.offset + params.limit < matching.length };
  }

  async findModerationCaseById(caseId: string): Promise<PersistedModerationCaseRecord | null> {
    const row = this.moderationCases.get(caseId);
    return row ? { ...row } : null;
  }

  async listModerationAuditLog(limit?: number): Promise<readonly ModerationAuditEntry[]> {
    const effectiveLimit = clampAuditLogLimit(limit);
    return [...this.auditLog]
      .sort((a, b) => Date.parse(b.recorded_at_utc) - Date.parse(a.recorded_at_utc))
      .slice(0, effectiveLimit)
      .map((entry) => ({ ...entry }));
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

  async listPendingMediaHardDeletes(): Promise<readonly PersistedHardDeleteEntry[]> {
    return [...this.hardDeleteQueue.values()]
      .filter((entry) => entry.completedAtMs === null || entry.completedAtMs === undefined)
      .sort((a, b) => Date.parse(a.scheduled_at_utc) - Date.parse(b.scheduled_at_utc))
      .map((entry) => ({ ...entry }));
  }

  async saveSession(session: PersistedSessionRecord): Promise<void> {
    this.storeSessionSync(session);
  }

  async revokeSessionById(sessionId: string, revokedAtMs: number): Promise<boolean> {
    const existing = this.sessions.get(sessionId);
    if (!existing || existing.revokedAtMs !== null) {
      return false;
    }
    this.sessions.set(sessionId, { ...existing, revokedAtMs });
    return true;
  }

  async rotateSessionByRefreshToken(params: {
    readonly refreshTokenHash: string;
    readonly nowMs: number;
    readonly nextSession: {
      readonly sessionId: string;
      readonly accessTokenHash: string;
      readonly refreshTokenHash: string;
      readonly expiresAtMs: number;
      readonly refreshExpiresAtMs: number;
    };
  }): Promise<RotateSessionRepoResult> {
    const existingSessionId = this.refreshHashToSessionId.get(params.refreshTokenHash);
    const session = existingSessionId ? this.sessions.get(existingSessionId) : undefined;
    if (!session) {
      return { status: "NOT_FOUND" };
    }
    const account = this.accounts.get(session.accountId);
    if (!account || account.status === "DELETED" || account.deletedAtMs !== null) {
      return { status: "ACCOUNT_DELETED" };
    }
    if (account.status === "SUSPENDED") {
      return { status: "ACCOUNT_SUSPENDED" };
    }
    if (session.rotatedAtMs !== null || session.revokedAtMs !== null) {
      for (const [id, candidate] of this.sessions.entries()) {
        if (candidate.accountId === session.accountId && candidate.revokedAtMs === null) {
          this.sessions.set(id, { ...candidate, revokedAtMs: params.nowMs });
        }
      }
      return { status: "REPLAY_REVOKED" };
    }
    if (session.refreshExpiresAtMs <= params.nowMs) {
      return { status: "EXPIRED" };
    }

    this.sessions.set(session.sessionId, {
      ...session,
      rotatedAtMs: params.nowMs,
      revokedAtMs: params.nowMs,
    });
    this.storeSessionSync({
      sessionId: params.nextSession.sessionId,
      accountId: session.accountId,
      accessTokenHash: params.nextSession.accessTokenHash,
      refreshTokenHash: params.nextSession.refreshTokenHash,
      expiresAtMs: params.nextSession.expiresAtMs,
      refreshExpiresAtMs: params.nextSession.refreshExpiresAtMs,
      createdAtMs: params.nowMs,
      rotatedAtMs: null,
      revokedAtMs: null,
    });
    return {
      status: "OK",
      account: { ...account, rejectionTimestampsMs: [...account.rejectionTimestampsMs] },
      circleCount: this.countFriendsSync(account.accountId),
    };
  }

  async saveFriendInvite(invite: PersistedInviteRecord): Promise<void> {
    setBoundedEntry(this.invites, invite.code, { ...invite }, this.maxEntries);
  }

  async deleteFriendship(accountA: string, accountB: string): Promise<boolean> {
    const [a, b] = canonicalFriendshipPair(accountA, accountB);
    return this.friendships.delete(`${a}:${b}`);
  }

  async saveMediaUpload(upload: PersistedMediaUploadRecord): Promise<void> {
    setBoundedEntry(this.mediaUploads, upload.mediaKey, { ...upload }, this.maxEntries);
  }

  async updateMomentExpiry(momentId: string, expiresAtMs: number): Promise<void> {
    const existing = this.moments.get(momentId);
    if (existing) {
      this.moments.set(momentId, { ...existing, expiresAtMs });
    }
  }

  async updateAccountDiscoverEnabled(
    accountId: string,
    discoverEnabled: boolean,
    updatedAtMs: number,
  ): Promise<void> {
    const existing = this.accounts.get(accountId);
    if (existing) {
      this.accounts.set(accountId, { ...existing, discoverEnabled, updatedAtMs });
    }
  }

  async upsertPushToken(
    accountId: string,
    platform: PushPlatform,
    token: string,
    updatedAtMs: number,
  ): Promise<void> {
    setBoundedEntry(
      this.pushTokens,
      `${accountId}:${platform}`,
      { accountId, platform, token, updatedAtMs },
      this.maxEntries,
    );
  }

  async markMediaHardDeleteCompleted(queueId: string, completedAtMs: number): Promise<void> {
    const existing = this.hardDeleteQueue.get(queueId);
    if (existing) {
      this.hardDeleteQueue.set(queueId, { ...existing, completedAtMs });
    }
  }

  async createAccountWithSession(
    account: PersistedAccountRecord,
    session: PersistedSessionRecord,
  ): Promise<
    { readonly ok: true } | { readonly ok: false; readonly reason: "DUPLICATE_PROVIDER_IDENTITY" }
  > {
    for (const existing of this.accounts.values()) {
      if (
        existing.provider === account.provider &&
        existing.providerSubject === account.providerSubject &&
        existing.status !== "DELETED" &&
        existing.deletedAtMs === null
      ) {
        return { ok: false, reason: "DUPLICATE_PROVIDER_IDENTITY" };
      }
    }
    setBoundedEntry(
      this.accounts,
      account.accountId,
      {
        ...account,
        rejectionTimestampsMs: [...account.rejectionTimestampsMs],
      },
      this.maxEntries,
    );
    this.storeSessionSync(session);
    return { ok: true };
  }

  async deleteAccountCascade(params: {
    readonly accountId: string;
    readonly deletedAtMs: number;
    readonly hardDeleteWindowMs: number;
  }): Promise<boolean> {
    const existing = this.accounts.get(params.accountId);
    if (!existing || existing.status === "DELETED") {
      return false;
    }
    this.accounts.set(params.accountId, {
      ...existing,
      status: "DELETED",
      updatedAtMs: params.deletedAtMs,
      deletedAtMs: params.deletedAtMs,
    });
    for (const [tokenHash, s] of this.sessions.entries()) {
      if (s.accountId === params.accountId && s.revokedAtMs === null) {
        this.sessions.set(tokenHash, { ...s, revokedAtMs: params.deletedAtMs });
      }
    }
    for (const [pairKey, f] of this.friendships.entries()) {
      if (f.accountA === params.accountId || f.accountB === params.accountId) {
        this.friendships.delete(pairKey);
      }
    }
    const scheduledKeys = new Set<string>();
    for (const [momentId, m] of this.moments.entries()) {
      if (m.senderAccountId === params.accountId && m.withdrawnAtMs === null) {
        this.moments.set(momentId, { ...m, withdrawnAtMs: params.deletedAtMs });
        this.scheduleHardDeleteSync(
          m.mediaKey,
          "ACCOUNT_DELETED",
          params.deletedAtMs,
          params.hardDeleteWindowMs,
          randomUUID(),
        );
        scheduledKeys.add(m.mediaKey);
      }
    }
    for (const media of this.mediaUploads.values()) {
      if (
        media.ownerAccountId === params.accountId &&
        !media.scheduledForDeletion &&
        !scheduledKeys.has(media.mediaKey)
      ) {
        this.scheduleHardDeleteSync(
          media.mediaKey,
          "ACCOUNT_DELETED",
          params.deletedAtMs,
          params.hardDeleteWindowMs,
          randomUUID(),
        );
      }
    }
    for (const [key, pt] of this.pushTokens.entries()) {
      if (pt.accountId === params.accountId) {
        this.pushTokens.delete(key);
      }
    }
    return true;
  }

  async acceptFriendInviteAtomic(params: {
    readonly code: string;
    readonly accepterAccountId: string;
    readonly friendshipId: string;
    readonly nowMs: number;
    readonly circleLimit: number;
  }): Promise<AcceptFriendInviteRepoResult> {
    const invite = this.invites.get(params.code);
    if (!invite || invite.usedByAccountId !== null || invite.expiresAtMs <= params.nowMs) {
      return { status: "INVITE_INVALID" };
    }
    const inviter = this.accounts.get(invite.inviterAccountId);
    if (!inviter || inviter.status !== "ACTIVE" || inviter.deletedAtMs !== null) {
      return { status: "INVITER_UNAVAILABLE" };
    }
    if (inviter.accountId === params.accepterAccountId) {
      return { status: "SELF_INVITE" };
    }
    if (this.isBlockedSync(inviter.accountId, params.accepterAccountId)) {
      return { status: "BLOCKED" };
    }
    const [accountA, accountB] = canonicalFriendshipPair(inviter.accountId, params.accepterAccountId);
    const pairKey = `${accountA}:${accountB}`;
    const existing = this.friendships.get(pairKey);
    if (existing) {
      return {
        status: "OK",
        friendship: { ...existing },
        inviterAccountId: inviter.accountId,
        inviterDisplayName: inviter.displayName,
        accepterCircleCount: this.countFriendsSync(params.accepterAccountId),
      };
    }
    if (
      this.countFriendsSync(inviter.accountId) >= params.circleLimit ||
      this.countFriendsSync(params.accepterAccountId) >= params.circleLimit
    ) {
      return { status: "CIRCLE_LIMIT_REACHED" };
    }
    const friendship: PersistedFriendshipRecord = {
      friendshipId: params.friendshipId,
      accountA,
      accountB,
      createdAtMs: params.nowMs,
    };
    setBoundedEntry(this.friendships, pairKey, friendship, this.maxEntries);
    setBoundedEntry(
      this.invites,
      invite.code,
      {
        ...invite,
        usedByAccountId: params.accepterAccountId,
        usedAtMs: params.nowMs,
      },
      this.maxEntries,
    );
    return {
      status: "OK",
      friendship: { ...friendship },
      inviterAccountId: inviter.accountId,
      inviterDisplayName: inviter.displayName,
      accepterCircleCount: this.countFriendsSync(params.accepterAccountId),
    };
  }

  async saveBlockAndSeverFriendship(
    blockerId: string,
    blockedId: string,
    createdAtMs: number,
  ): Promise<boolean> {
    setBoundedEntry(
      this.blocks,
      `${blockerId}:${blockedId}`,
      { blockerId, blockedId, createdAtMs },
      this.maxEntries,
    );
    const [a, b] = canonicalFriendshipPair(blockerId, blockedId);
    return this.friendships.delete(`${a}:${b}`);
  }

  async createMomentWithModerationOutcome(params: {
    readonly moment: PersistedMomentRecord;
    readonly openCase?: { readonly caseId: string; readonly createdAtMs: number };
    readonly rejectionStrike?: {
      readonly accountId: string;
      readonly nowMs: number;
      readonly strikeWindowMs: number;
      readonly strikeThreshold: number;
      readonly strikeCaseId: string;
    };
  }): Promise<
    { readonly ok: true } | { readonly ok: false; readonly reason: "MEDIA_KEY_ALREADY_USED" }
  > {
    if (params.moment.withdrawnAtMs === null) {
      for (const existing of this.moments.values()) {
        if (
          existing.momentId !== params.moment.momentId &&
          existing.mediaKey === params.moment.mediaKey &&
          existing.withdrawnAtMs === null
        ) {
          return { ok: false, reason: "MEDIA_KEY_ALREADY_USED" };
        }
      }
    }
    setBoundedEntry(
      this.moments,
      params.moment.momentId,
      this.cloneMoment(params.moment),
      this.maxEntries,
    );
    if (params.openCase && params.moment.senderAccountId) {
      this.openOrIncrementCaseSync(
        params.openCase.caseId,
        params.moment.momentId,
        params.moment.senderAccountId,
        params.openCase.createdAtMs,
      );
    }
    if (params.rejectionStrike) {
      const { accountId, nowMs, strikeWindowMs, strikeThreshold, strikeCaseId } =
        params.rejectionStrike;
      const account = this.accounts.get(accountId);
      if (account) {
        const nextRejections = [...account.rejectionTimestampsMs, nowMs];
        const recent = nextRejections.filter((ts) => ts >= nowMs - strikeWindowMs);
        let nextSuspendedUntil = account.publicPostingSuspendedUntilMs;
        if (recent.length >= strikeThreshold) {
          nextSuspendedUntil = nowMs + strikeWindowMs;
          this.openOrIncrementCaseSync(strikeCaseId, params.moment.momentId, accountId, nowMs);
        }
        this.accounts.set(accountId, {
          ...account,
          rejectionTimestampsMs: nextRejections,
          publicPostingSuspendedUntilMs: nextSuspendedUntil,
          updatedAtMs: nowMs,
        });
      }
    }
    return { ok: true };
  }

  async withdrawMomentAndQueueDelete(params: {
    readonly momentId: string;
    readonly senderAccountId: string;
    readonly nowMs: number;
    readonly hardDeleteWindowMs: number;
    readonly queueId: string;
  }): Promise<"WITHDRAWN" | "NOT_FOUND" | "FORBIDDEN"> {
    const record = this.moments.get(params.momentId);
    if (!record || record.withdrawnAtMs !== null) {
      return "NOT_FOUND";
    }
    if (record.senderAccountId !== params.senderAccountId) {
      return "FORBIDDEN";
    }
    this.moments.set(params.momentId, { ...record, withdrawnAtMs: params.nowMs });
    this.scheduleHardDeleteSync(
      record.mediaKey,
      "MOMENT_WITHDRAWN",
      params.nowMs,
      params.hardDeleteWindowMs,
      params.queueId,
    );
    return "WITHDRAWN";
  }

  async recordMomentSave(params: {
    readonly momentId: string;
    readonly saverAccountId: string;
    readonly nowMs: number;
    readonly refreshLastActive: boolean;
  }): Promise<{ readonly savedAtMs: number }> {
    const existing = this.moments.get(params.momentId);
    if (!existing) {
      return { savedAtMs: params.nowMs };
    }
    const priorSavedMs = existing.savesByAccount[params.saverAccountId];
    const savedAtMs = priorSavedMs ?? params.nowMs;
    const nextSaves =
      priorSavedMs !== undefined
        ? existing.savesByAccount
        : { ...existing.savesByAccount, [params.saverAccountId]: savedAtMs };
    const nextLastActive =
      params.refreshLastActive && params.nowMs > existing.lastActivityAtMs
        ? params.nowMs
        : existing.lastActivityAtMs;
    this.moments.set(params.momentId, {
      ...existing,
      lastActivityAtMs: nextLastActive,
      savesByAccount: nextSaves,
    });
    return { savedAtMs };
  }

  async openOrIncrementModerationCase(params: {
    readonly caseId: string;
    readonly momentId: string;
    readonly senderAccountId: string;
    readonly nowMs: number;
    readonly reporterAccountId?: string;
    readonly reasonCode?: ReportReasonCode;
  }): Promise<PersistedModerationCaseRecord> {
    if (params.reporterAccountId) {
      const reportKey = `${params.reporterAccountId}:${params.momentId}`;
      if (this.momentReports.has(reportKey)) {
        const existingCases = [...this.moderationCases.values()]
          .filter((c) => c.momentId === params.momentId)
          .sort((a, b) => b.createdAtMs - a.createdAtMs);
        const existing = existingCases[0];
        if (existing) {
          return { ...existing };
        }
      }
      setBoundedEntry(
        this.momentReports,
        reportKey,
        { reasonCode: params.reasonCode ?? "OTHER", createdAtMs: params.nowMs },
        this.maxEntries,
      );
    }
    return this.openOrIncrementCaseSync(
      params.caseId,
      params.momentId,
      params.senderAccountId,
      params.nowMs,
    );
  }

  async resolveModerationCaseAtomic(params: {
    readonly caseId: string;
    readonly decision: ModerationDecision;
    readonly publicReason: string | null;
    readonly nowMs: number;
    readonly hardDeleteWindowMs: number;
    readonly queueId: string;
    readonly auditEntry: ModerationAuditEntry;
  }): Promise<ResolveModerationCaseResult> {
    const existing = this.moderationCases.get(params.caseId);
    if (!existing) {
      return { status: "NOT_FOUND" };
    }
    if (existing.status === "RESOLVED") {
      return { status: "ALREADY_RESOLVED" };
    }
    const moment = this.moments.get(existing.momentId);
    if (params.decision === "APPROVE") {
      if (moment && moment.withdrawnAtMs === null) {
        this.moments.set(moment.momentId, {
          ...moment,
          moderationStatus: "APPROVED",
          rejectionReason: null,
          approvedAtMs: params.nowMs,
        });
      }
    } else if (params.decision === "HIDE_MOMENT") {
      if (moment) {
        this.moments.set(moment.momentId, {
          ...moment,
          moderationStatus: "HIDDEN",
          rejectionReason:
            params.publicReason ?? "Hidden for violating community learning guidelines.",
        });
        this.scheduleHardDeleteSync(
          moment.mediaKey,
          "MODERATION_HIDDEN",
          params.nowMs,
          params.hardDeleteWindowMs,
          params.queueId,
        );
      }
    } else {
      const sender = this.accounts.get(existing.senderAccountId);
      if (sender) {
        this.accounts.set(sender.accountId, {
          ...sender,
          warningCount: sender.warningCount + 1,
          updatedAtMs: params.nowMs,
        });
      }
    }
    const resolved: PersistedModerationCaseRecord = {
      ...existing,
      status: "RESOLVED",
      decision: params.decision,
      publicReason: params.publicReason,
      resolvedAtMs: params.nowMs,
    };
    this.moderationCases.set(existing.caseId, resolved);
    pushBoundedEntry(this.auditLog, { ...params.auditEntry }, this.maxEntries);
    return { status: "OK", record: { ...resolved } };
  }

  async suspendAccountAtomic(params: {
    readonly accountId: string;
    readonly nowMs: number;
    readonly hardDeleteWindowMs: number;
    readonly auditEntry: ModerationAuditEntry;
  }): Promise<"SUSPENDED" | "NOT_FOUND"> {
    const account = this.accounts.get(params.accountId);
    if (!account || account.status === "DELETED" || account.deletedAtMs !== null) {
      return "NOT_FOUND";
    }
    this.accounts.set(account.accountId, {
      ...account,
      status: "SUSPENDED",
      updatedAtMs: params.nowMs,
    });
    for (const [tokenHash, s] of this.sessions.entries()) {
      if (s.accountId === account.accountId && s.revokedAtMs === null) {
        this.sessions.set(tokenHash, { ...s, revokedAtMs: params.nowMs });
      }
    }
    for (const [momentId, m] of this.moments.entries()) {
      if (m.senderAccountId === account.accountId && m.withdrawnAtMs === null) {
        this.moments.set(momentId, { ...m, withdrawnAtMs: params.nowMs });
        this.scheduleHardDeleteSync(
          m.mediaKey,
          "ACCOUNT_SUSPENDED",
          params.nowMs,
          params.hardDeleteWindowMs,
          randomUUID(),
        );
      }
    }
    pushBoundedEntry(this.auditLog, { ...params.auditEntry }, this.maxEntries);
    return "SUSPENDED";
  }

  async unsuspendAccountAtomic(params: {
    readonly accountId: string;
    readonly nowMs: number;
    readonly auditEntry: ModerationAuditEntry;
  }): Promise<"UNSUSPENDED" | "NOT_FOUND"> {
    const account = this.accounts.get(params.accountId);
    if (!account || account.status === "DELETED" || account.deletedAtMs !== null) {
      return "NOT_FOUND";
    }
    this.accounts.set(account.accountId, {
      ...account,
      status: "ACTIVE",
      updatedAtMs: params.nowMs,
    });
    pushBoundedEntry(this.auditLog, { ...params.auditEntry }, this.maxEntries);
    return "UNSUSPENDED";
  }

  async purgeInactivePublicMomentsAtomic(params: {
    readonly nowMs: number;
    readonly inactivityWindowMs: number;
    readonly hardDeleteWindowMs: number;
  }): Promise<number> {
    let purged = 0;
    const queuedKeys = new Set(
      [...this.hardDeleteQueue.values()]
        .filter((entry) => entry.completedAtMs === null || entry.completedAtMs === undefined)
        .map((entry) => entry.media_key),
    );
    for (const [momentId, m] of this.moments.entries()) {
      if (m.isOfficialSeed) continue;
      if (m.withdrawnAtMs !== null) {
        const upload = this.mediaUploads.get(m.mediaKey);
        if (!queuedKeys.has(m.mediaKey) && upload && !upload.scheduledForDeletion) {
          this.scheduleHardDeleteSync(
            m.mediaKey,
            "MOMENT_WITHDRAWN",
            params.nowMs,
            params.hardDeleteWindowMs,
            randomUUID(),
          );
          queuedKeys.add(m.mediaKey);
        }
        continue;
      }
      if (m.visibility !== "PUBLIC" || m.moderationStatus !== "APPROVED") continue;
      if (params.nowMs - m.lastActivityAtMs >= params.inactivityWindowMs) {
        this.moments.set(momentId, { ...m, withdrawnAtMs: params.nowMs });
        this.scheduleHardDeleteSync(
          m.mediaKey,
          "PUBLIC_INACTIVE_90D",
          params.nowMs,
          params.hardDeleteWindowMs,
          randomUUID(),
        );
        queuedKeys.add(m.mediaKey);
        purged += 1;
      }
    }
    return purged;
  }
}

/**
 * Production PostgreSQL `MomentsRepository` backed by `001_moments_init.sql` via `SqlExecutor`.
 * All reads hit indexed PostgreSQL queries directly; multi-table mutations commit atomically
 * inside `runInTransaction`, guaranteeing multi-instance consistency per ADR-0006.
 */
export class PostgresMomentsRepository implements MomentsRepository {
  constructor(private readonly sql: SqlExecutor) {}

  async ping(): Promise<boolean> {
    try {
      await this.sql.query("SELECT 1");
      return true;
    } catch {
      return false;
    }
  }

  private async scheduleHardDeleteTx(
    tx: SqlExecutor,
    mediaKey: string,
    reason: MediaHardDeleteEntry["reason"],
    nowMs: number,
    hardDeleteWindowMs: number,
    queueId: string,
  ): Promise<void> {
    const activeRefRes = await tx.query(
      `SELECT 1
       FROM moments
       WHERE media_key = $1 AND withdrawn_at IS NULL AND moderation_status <> 'HIDDEN'
       LIMIT 1`,
      [mediaKey],
    );
    if (activeRefRes.rows.length > 0) {
      return;
    }
    await tx.query(
      `UPDATE media_uploads
       SET scheduled_for_deletion = TRUE
       WHERE object_key = $1`,
      [mediaKey],
    );
    await tx.query(
      `INSERT INTO media_hard_delete_queue (
         queue_id, media_key, reason, scheduled_at, delete_after_at
       ) VALUES ($1, $2, $3, $4, $5)`,
      [queueId, mediaKey, reason, toIsoString(nowMs), toIsoString(nowMs + hardDeleteWindowMs)],
    );
  }

  private async openOrIncrementCaseTx(
    tx: SqlExecutor,
    caseId: string,
    momentId: string,
    senderAccountId: string,
    nowMs: number,
  ): Promise<PersistedModerationCaseRecord> {
    const res = await tx.query(
      `INSERT INTO moderation_cases (
         case_id, moment_id, sender_account_id, status, report_count,
         decision, public_reason, created_at, resolved_at
       ) VALUES ($1, $2, $3, 'OPEN', 1, NULL, NULL, $4, NULL)
       ON CONFLICT (moment_id) WHERE status = 'OPEN'
       DO UPDATE SET report_count = moderation_cases.report_count + 1
       RETURNING case_id, moment_id, sender_account_id, status, report_count,
                 decision, public_reason, created_at, resolved_at`,
      [caseId, momentId, senderAccountId, toIsoString(nowMs)],
    );
    const row = res.rows[0];
    if (!row) {
      throw new Error("Failed to open or increment moderation case");
    }
    return mapModerationCaseRow(row);
  }

  private async upsertAccountTx(tx: SqlExecutor, account: PersistedAccountRecord): Promise<void> {
    await tx.query(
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

  private async insertMomentTx(
    tx: SqlExecutor,
    moment: PersistedMomentRecord,
    doNothingOnConflict = false,
  ): Promise<void> {
    const conflictClause = doNothingOnConflict
      ? "ON CONFLICT (moment_id) DO NOTHING"
      : `ON CONFLICT (moment_id) DO UPDATE SET
           expires_at = EXCLUDED.expires_at,
           approved_at = EXCLUDED.approved_at,
           last_active_at = EXCLUDED.last_active_at,
           moderation_status = EXCLUDED.moderation_status,
           rejection_reason = EXCLUDED.rejection_reason,
           withdrawn_at = EXCLUDED.withdrawn_at`;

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
       ) ${conflictClause}`,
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
  }

  private async updateMomentTx(tx: SqlExecutor, moment: PersistedMomentRecord): Promise<void> {
    await tx.query(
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

  private async hydrateMomentsByRows(
    tx: SqlExecutor,
    rows: readonly Record<string, unknown>[],
  ): Promise<PersistedMomentRecord[]> {
    if (rows.length === 0) {
      return [];
    }
    const momentIds = rows.map((r) => String(r["moment_id"]));
    const [recipientsRes, savesRes] = await Promise.all([
      tx.query(
        `SELECT moment_id, recipient_account_id
         FROM moment_recipients
         WHERE moment_id = ANY($1::uuid[])`,
        [momentIds],
      ),
      tx.query(
        `SELECT moment_id, saver_account_id, saved_at
         FROM moment_saves
         WHERE moment_id = ANY($1::uuid[])`,
        [momentIds],
      ),
    ]);

    const recipientsByMoment = new Map<string, string[]>();
    for (const r of recipientsRes.rows) {
      const id = String(r["moment_id"]);
      let list = recipientsByMoment.get(id);
      if (!list) {
        list = [];
        recipientsByMoment.set(id, list);
      }
      list.push(String(r["recipient_account_id"]));
    }

    const savesByMoment = new Map<string, Record<string, number>>();
    for (const s of savesRes.rows) {
      const id = String(s["moment_id"]);
      let map = savesByMoment.get(id);
      if (!map) {
        map = {};
        savesByMoment.set(id, map);
      }
      map[String(s["saver_account_id"])] = toTimestampMs(s["saved_at"]);
    }

    return rows.map((row) => {
      const id = String(row["moment_id"]);
      return mapMomentRow(row, recipientsByMoment.get(id) ?? [], savesByMoment.get(id) ?? {});
    });
  }

  async ensureOfficialSeeds(seeds: readonly PersistedMomentRecord[]): Promise<void> {
    if (seeds.length === 0) return;
    await runInTransaction(this.sql, async (tx) => {
      for (const seed of seeds) {
        await this.insertMomentTx(tx, seed, true);
      }
    });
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

  async findActiveSessionWithAccount(
    accessTokenHash: string,
    nowMs: number,
  ): Promise<{
    readonly session: PersistedSessionRecord;
    readonly account: PersistedAccountRecord;
  } | null> {
    const sessRes = await this.sql.query(
      `SELECT session_id, account_id, access_token_hash, refresh_token_hash,
              expires_at, refresh_expires_at, created_at, rotated_at, revoked_at
       FROM sessions
       WHERE access_token_hash = $1 AND revoked_at IS NULL`,
      [accessTokenHash],
    );
    const sessRow = sessRes.rows[0];
    if (!sessRow) return null;
    const session = mapSessionRow(sessRow);
    if (session.expiresAtMs <= nowMs) {
      return null;
    }
    const account = await this.findAccountById(session.accountId);
    if (!account) return null;
    return { session, account };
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

  async findActiveEmailOtpChallengeById(
    challengeId: string,
    normalizedEmail: string,
  ): Promise<EmailOtpChallengeRecord | null> {
    const trimmedId = challengeId.trim();
    if (!isValidUuid(trimmedId)) {
      return null;
    }
    const result = await this.sql.query(
      `SELECT challenge_id, email, otp_hash, salt, expires_at, attempts, consumed_at, created_at
       FROM email_otp_challenges
       WHERE challenge_id = $1 AND lower(email) = lower($2) AND consumed_at IS NULL
       LIMIT 1`,
      [trimmedId, normalizedEmail.trim().toLowerCase()],
    );
    const row = result.rows[0];
    return row ? mapEmailOtpChallengeRow(row) : null;
  }

  async incrementEmailOtpAttempts(
    challengeId: string,
    nowMs?: number,
    maxAttempts = 5,
  ): Promise<number> {
    const result =
      nowMs !== undefined
        ? await this.sql.query<{ attempts: number }>(
            `UPDATE email_otp_challenges
             SET attempts = attempts + 1
             WHERE challenge_id = $1
               AND consumed_at IS NULL
               AND attempts < $2
               AND expires_at > $3
             RETURNING attempts`,
            [challengeId, maxAttempts, toIsoString(nowMs)],
          )
        : await this.sql.query<{ attempts: number }>(
            `UPDATE email_otp_challenges
             SET attempts = attempts + 1
             WHERE challenge_id = $1
               AND consumed_at IS NULL
               AND attempts < $2
             RETURNING attempts`,
            [challengeId, maxAttempts],
          );
    return Number(result.rows[0]?.attempts ?? 0);
  }

  async consumeEmailOtpChallenge(
    challengeId: string,
    consumedAtMs: number,
    maxAttempts = 5,
  ): Promise<boolean> {
    const result = await this.sql.query<{ challenge_id: string }>(
      `UPDATE email_otp_challenges
       SET consumed_at = $2
       WHERE challenge_id = $1
         AND consumed_at IS NULL
         AND attempts < $3
         AND expires_at > $2
       RETURNING challenge_id`,
      [challengeId, toIsoString(consumedAtMs), maxAttempts],
    );
    return result.rows.length > 0;
  }

  async countFriendsForAccount(accountId: string): Promise<number> {
    const friends = await this.listFriendsForAccount(accountId);
    return friends.length;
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

  async listFriendsWithAccounts(accountId: string): Promise<readonly FriendWithAccountRow[]> {
    const friendships = await this.listFriendsForAccount(accountId);
    if (friendships.length === 0) return [];
    const friendIds = friendships.map((f) =>
      f.accountA === accountId ? f.accountB : f.accountA,
    );
    const accountsRes = await this.sql.query(
      `SELECT account_id, display_name, status, deleted_at
       FROM accounts
       WHERE account_id = ANY($1::uuid[]) AND deleted_at IS NULL AND status <> 'DELETED'`,
      [friendIds],
    );
    const displayById = new Map<string, string>();
    for (const row of accountsRes.rows) {
      displayById.set(String(row["account_id"]), String(row["display_name"]));
    }
    const items: FriendWithAccountRow[] = [];
    for (const f of friendships) {
      const friendId = f.accountA === accountId ? f.accountB : f.accountA;
      const displayName = displayById.get(friendId);
      if (displayName !== undefined) {
        items.push({
          friendshipId: f.friendshipId,
          friendAccountId: friendId,
          friendDisplayName: displayName,
          createdAtMs: f.createdAtMs,
        });
      }
    }
    items.sort((a, b) => a.friendDisplayName.localeCompare(b.friendDisplayName));
    return items;
  }

  async areFriends(accountA: string, accountB: string): Promise<boolean> {
    const [a, b] = canonicalFriendshipPair(accountA, accountB);
    const res = await this.sql.query(
      `SELECT friendship_id
       FROM friendships
       WHERE account_a = $1 AND account_b = $2`,
      [a, b],
    );
    return res.rows.length > 0;
  }

  async isBlockedEitherWay(accountA: string, accountB: string): Promise<boolean> {
    const res = await this.sql.query(
      `SELECT blocker_id, blocked_id
       FROM blocks
       WHERE (blocker_id = $1 AND blocked_id = $2)
          OR (blocker_id = $2 AND blocked_id = $1)`,
      [accountA, accountB],
    );
    return res.rows.length > 0;
  }

  async getCircleAndBlockStatus(
    accountId: string,
    targetAccountIds: readonly string[],
  ): Promise<{
    readonly friendIds: ReadonlySet<string>;
    readonly blockedEitherWayIds: ReadonlySet<string>;
  }> {
    if (targetAccountIds.length === 0) {
      return { friendIds: new Set(), blockedEitherWayIds: new Set() };
    }
    const targetSet = new Set(targetAccountIds);
    const [friends, blocksRes] = await Promise.all([
      this.listFriendsForAccount(accountId),
      this.sql.query(
        `SELECT blocker_id, blocked_id
         FROM blocks
         WHERE blocker_id = $1 OR blocked_id = $1`,
        [accountId],
      ),
    ]);
    const friendIds = new Set<string>();
    for (const f of friends) {
      const other = f.accountA === accountId ? f.accountB : f.accountA;
      if (targetSet.has(other)) friendIds.add(other);
    }
    const blockedEitherWayIds = new Set<string>();
    for (const b of blocksRes.rows) {
      const blocker = String(b["blocker_id"]);
      const blocked = String(b["blocked_id"]);
      const other = blocker === accountId ? blocked : blocker;
      if (targetSet.has(other)) blockedEitherWayIds.add(other);
    }
    return { friendIds, blockedEitherWayIds };
  }

  async findMediaUploadByKey(mediaKey: string): Promise<PersistedMediaUploadRecord | null> {
    const res = await this.sql.query(
      `SELECT upload_id, object_key, owner_account_id, content_type, width_px, height_px,
              byte_size, sha256, exif_stripped, face_plate_blur_applied, photo_url,
              scheduled_for_deletion, created_at
       FROM media_uploads
       WHERE object_key = $1`,
      [mediaKey],
    );
    const row = res.rows[0];
    return row ? mapMediaUploadRow(row) : null;
  }

  async hasActiveMomentWithMediaKey(mediaKey: string): Promise<boolean> {
    const res = await this.sql.query(
      `SELECT 1
       FROM moments
       WHERE media_key = $1 AND withdrawn_at IS NULL
       LIMIT 1`,
      [mediaKey],
    );
    return res.rows.length > 0;
  }

  async findMomentById(momentId: string): Promise<PersistedMomentRecord | null> {
    const res = await this.sql.query(
      `SELECT moment_id, sender_account_id, sender_display_name, visibility, card_origin,
              is_learner_edited, term, sense, part_of_speech, phonetic, topic, difficulty,
              target_language, native_language, media_key, photo_url, is_official_seed,
              moderation_status, rejection_reason, created_at, approved_at, expires_at,
              last_active_at, withdrawn_at
       FROM moments
       WHERE moment_id = $1`,
      [momentId],
    );
    const hydrated = await this.hydrateMomentsByRows(this.sql, res.rows);
    return hydrated[0] ?? null;
  }

  async findMomentsByIds(
    momentIds: readonly string[],
  ): Promise<ReadonlyMap<string, PersistedMomentRecord>> {
    if (momentIds.length === 0) return new Map();
    const res = await this.sql.query(
      `SELECT moment_id, sender_account_id, sender_display_name, visibility, card_origin,
              is_learner_edited, term, sense, part_of_speech, phonetic, topic, difficulty,
              target_language, native_language, media_key, photo_url, is_official_seed,
              moderation_status, rejection_reason, created_at, approved_at, expires_at,
              last_active_at, withdrawn_at
       FROM moments
       WHERE moment_id = ANY($1::uuid[])`,
      [[...new Set(momentIds)]],
    );
    const hydrated = await this.hydrateMomentsByRows(this.sql, res.rows);
    const map = new Map<string, PersistedMomentRecord>();
    for (const item of hydrated) {
      map.set(item.momentId, item);
    }
    return map;
  }

  async findLatestMomentIdBySender(senderAccountId: string): Promise<string | null> {
    const res = await this.sql.query(
      `SELECT moment_id
       FROM moments
       WHERE sender_account_id = $1
       ORDER BY created_at DESC
       LIMIT 1`,
      [senderAccountId],
    );
    const row = res.rows[0];
    return row ? String(row["moment_id"]) : null;
  }

  async listInboxMoments(params: {
    readonly recipientAccountId: string;
    readonly nowMs: number;
    readonly offset: number;
    readonly limit: number;
  }): Promise<{ readonly items: readonly PersistedMomentRecord[]; readonly hasMore: boolean }> {
    const res = await this.sql.query(
      `SELECT m.moment_id, m.sender_account_id, m.sender_display_name, m.visibility, m.card_origin,
              m.is_learner_edited, m.term, m.sense, m.part_of_speech, m.phonetic, m.topic, m.difficulty,
              m.target_language, m.native_language, m.media_key, m.photo_url, m.is_official_seed,
              m.moderation_status, m.rejection_reason, m.created_at, m.approved_at, m.expires_at,
              m.last_active_at, m.withdrawn_at
       FROM moments m
       INNER JOIN moment_recipients mr
         ON mr.moment_id = m.moment_id AND mr.recipient_account_id = $1
       INNER JOIN accounts sender
         ON sender.account_id = m.sender_account_id AND sender.status = 'ACTIVE' AND sender.deleted_at IS NULL
       INNER JOIN friendships f
         ON (f.account_a = LEAST($1::uuid, m.sender_account_id) AND f.account_b = GREATEST($1::uuid, m.sender_account_id))
       LEFT JOIN blocks b
         ON (b.blocker_id = $1 AND b.blocked_id = m.sender_account_id)
         OR (b.blocker_id = m.sender_account_id AND b.blocked_id = $1)
       WHERE m.visibility = 'DIRECT'
         AND m.moderation_status = 'APPROVED'
         AND m.withdrawn_at IS NULL
         AND (m.expires_at IS NULL OR m.expires_at > $2)
         AND b.blocker_id IS NULL
       ORDER BY m.created_at DESC
       LIMIT $3 OFFSET $4`,
      [params.recipientAccountId, toIsoString(params.nowMs), params.limit + 1, params.offset],
    );
    const hasMore = res.rows.length > params.limit;
    const pageRows = hasMore ? res.rows.slice(0, params.limit) : res.rows;
    const items = await this.hydrateMomentsByRows(this.sql, pageRows);
    return { items, hasMore };
  }

  async listSentMoments(params: {
    readonly senderAccountId: string;
    readonly offset: number;
    readonly limit: number;
  }): Promise<{ readonly items: readonly SentMomentRow[]; readonly hasMore: boolean }> {
    const res = await this.sql.query(
      `SELECT moment_id, sender_account_id, sender_display_name, visibility, card_origin,
              is_learner_edited, term, sense, part_of_speech, phonetic, topic, difficulty,
              target_language, native_language, media_key, photo_url, is_official_seed,
              moderation_status, rejection_reason, created_at, approved_at, expires_at,
              last_active_at, withdrawn_at
       FROM moments
       WHERE sender_account_id = $1 AND withdrawn_at IS NULL
       ORDER BY created_at DESC
       LIMIT $2 OFFSET $3`,
      [params.senderAccountId, params.limit + 1, params.offset],
    );
    const hasMore = res.rows.length > params.limit;
    const pageRows = hasMore ? res.rows.slice(0, params.limit) : res.rows;
    const moments = await this.hydrateMomentsByRows(this.sql, pageRows);

    const directSaverIds = new Set<string>();
    for (const m of moments) {
      if (m.visibility === "DIRECT") {
        for (const saverId of Object.keys(m.savesByAccount)) {
          directSaverIds.add(saverId);
        }
      }
    }
    const saverDisplayById = new Map<string, string>();
    if (directSaverIds.size > 0) {
      const saversRes = await this.sql.query(
        `SELECT account_id, display_name, status, deleted_at
         FROM accounts
         WHERE account_id = ANY($1::uuid[]) AND deleted_at IS NULL AND status <> 'DELETED'`,
        [[...directSaverIds]],
      );
      for (const r of saversRes.rows) {
        saverDisplayById.set(String(r["account_id"]), String(r["display_name"]));
      }
    }

    const items: SentMomentRow[] = moments.map((moment) => {
      const saveEntries = Object.entries(moment.savesByAccount);
      if (moment.visibility === "DIRECT") {
        const savedByFriends: Array<{
          readonly accountId: string;
          readonly displayName: string;
          readonly savedAtMs: number;
        }> = [];
        for (const [saverId, savedAtMs] of saveEntries) {
          const displayName = saverDisplayById.get(saverId);
          if (displayName !== undefined) {
            savedByFriends.push({ accountId: saverId, displayName, savedAtMs });
          }
        }
        savedByFriends.sort((a, b) => b.savedAtMs - a.savedAtMs);
        return { moment, saveCount: saveEntries.length, savedByFriends };
      }
      return { moment, saveCount: saveEntries.length, savedByFriends: [] };
    });

    return { items, hasMore };
  }

  async listDiscoverMoments(params: {
    readonly viewerAccountId: string;
    readonly targetLanguage: TargetLanguageCode;
    readonly nowMs: number;
    readonly inactivityWindowMs: number;
    readonly offset: number;
    readonly limit: number;
  }): Promise<{ readonly items: readonly DiscoverMomentRow[]; readonly hasMore: boolean }> {
    const cutoffIso = toIsoString(params.nowMs - params.inactivityWindowMs);
    const res = await this.sql.query(
      `SELECT m.moment_id, m.sender_account_id, m.sender_display_name, m.visibility, m.card_origin,
              m.is_learner_edited, m.term, m.sense, m.part_of_speech, m.phonetic, m.topic, m.difficulty,
              m.target_language, m.native_language, m.media_key, m.photo_url, m.is_official_seed,
              m.moderation_status, m.rejection_reason, m.created_at, m.approved_at, m.expires_at,
              m.last_active_at, m.withdrawn_at
       FROM moments m
       LEFT JOIN accounts sender ON sender.account_id = m.sender_account_id
       LEFT JOIN blocks b
         ON m.sender_account_id IS NOT NULL
        AND (
          (b.blocker_id = $1 AND b.blocked_id = m.sender_account_id)
          OR (b.blocker_id = m.sender_account_id AND b.blocked_id = $1)
        )
       WHERE m.visibility = 'PUBLIC'
         AND m.moderation_status = 'APPROVED'
         AND m.withdrawn_at IS NULL
         AND m.target_language = $2
         AND (m.is_official_seed = TRUE OR m.last_active_at > $3)
         AND (m.sender_account_id IS NULL OR (sender.status = 'ACTIVE' AND sender.deleted_at IS NULL))
         AND b.blocker_id IS NULL
       ORDER BY m.is_official_seed ASC, COALESCE(m.approved_at, m.created_at) DESC
       LIMIT $4 OFFSET $5`,
      [params.viewerAccountId, params.targetLanguage, cutoffIso, params.limit + 1, params.offset],
    );
    const hasMore = res.rows.length > params.limit;
    const pageRows = hasMore ? res.rows.slice(0, params.limit) : res.rows;
    const moments = await this.hydrateMomentsByRows(this.sql, pageRows);
    return {
      items: moments.map((moment) => ({
        moment,
        saveCount: Object.keys(moment.savesByAccount).length,
      })),
      hasMore,
    };
  }

  async listPushTokensForAccounts(accountIds: readonly string[]): Promise<readonly PushTarget[]> {
    if (accountIds.length === 0) return [];
    const res = await this.sql.query(
      `SELECT pt.account_id, pt.platform, pt.token
       FROM push_tokens pt
       INNER JOIN accounts a
         ON a.account_id = pt.account_id AND a.status = 'ACTIVE' AND a.deleted_at IS NULL
       WHERE pt.account_id = ANY($1::uuid[])`,
      [[...new Set(accountIds)]],
    );
    return res.rows.map((row) => ({
      accountId: String(row["account_id"]),
      platform: String(row["platform"]) as PushPlatform,
      token: String(row["token"]),
    }));
  }

  async listModerationCases(params: {
    readonly status: ModerationCaseStatus;
    readonly offset: number;
    readonly limit: number;
  }): Promise<{ readonly items: readonly PersistedModerationCaseRecord[]; readonly hasMore: boolean }> {
    const res = await this.sql.query(
      `SELECT case_id, moment_id, sender_account_id, status, report_count,
              decision, public_reason, created_at, resolved_at
       FROM moderation_cases
       WHERE status = $1
       ORDER BY created_at DESC
       LIMIT $2 OFFSET $3`,
      [params.status, params.limit + 1, params.offset],
    );
    const hasMore = res.rows.length > params.limit;
    const pageRows = hasMore ? res.rows.slice(0, params.limit) : res.rows;
    return { items: pageRows.map(mapModerationCaseRow), hasMore };
  }

  async findModerationCaseById(caseId: string): Promise<PersistedModerationCaseRecord | null> {
    const res = await this.sql.query(
      `SELECT case_id, moment_id, sender_account_id, status, report_count,
              decision, public_reason, created_at, resolved_at
       FROM moderation_cases
       WHERE case_id = $1`,
      [caseId],
    );
    const row = res.rows[0];
    return row ? mapModerationCaseRow(row) : null;
  }

  async listModerationAuditLog(limit?: number): Promise<readonly ModerationAuditEntry[]> {
    const effectiveLimit = clampAuditLogLimit(limit);
    const res = await this.sql.query(
      `SELECT audit_id, moderator_subject, action, target_id, detail, audit_notes, recorded_at
       FROM moderation_audit
       ORDER BY recorded_at DESC
       LIMIT $1`,
      [effectiveLimit],
    );
    return res.rows.map(mapAuditRow);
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

  async listPendingMediaHardDeletes(): Promise<readonly PersistedHardDeleteEntry[]> {
    const result = await this.sql.query(
      `SELECT queue_id, media_key, reason, scheduled_at, delete_after_at, completed_at
       FROM media_hard_delete_queue
       WHERE completed_at IS NULL
       ORDER BY scheduled_at ASC`,
    );
    return result.rows.map(mapHardDeleteRow);
  }

  async saveSession(session: PersistedSessionRecord): Promise<void> {
    await this.sql.query(
      `INSERT INTO sessions (
         session_id, account_id, access_token_hash, refresh_token_hash,
         expires_at, refresh_expires_at, created_at, rotated_at, revoked_at
       ) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)`,
      [
        session.sessionId,
        session.accountId,
        session.accessTokenHash,
        session.refreshTokenHash,
        toIsoString(session.expiresAtMs),
        toIsoString(session.refreshExpiresAtMs),
        toIsoString(session.createdAtMs),
        toNullableIsoString(session.rotatedAtMs),
        toNullableIsoString(session.revokedAtMs),
      ],
    );
  }

  async revokeSessionById(sessionId: string, revokedAtMs: number): Promise<boolean> {
    const res = await this.sql.query<{ session_id: string }>(
      `UPDATE sessions
       SET revoked_at = $2
       WHERE session_id = $1 AND revoked_at IS NULL
       RETURNING session_id`,
      [sessionId, toIsoString(revokedAtMs)],
    );
    return res.rows.length > 0;
  }

  async rotateSessionByRefreshToken(params: {
    readonly refreshTokenHash: string;
    readonly nowMs: number;
    readonly nextSession: {
      readonly sessionId: string;
      readonly accessTokenHash: string;
      readonly refreshTokenHash: string;
      readonly expiresAtMs: number;
      readonly refreshExpiresAtMs: number;
    };
  }): Promise<RotateSessionRepoResult> {
    return runInTransaction(this.sql, async (tx) => {
      const sessRes = await tx.query(
        `SELECT session_id, account_id, access_token_hash, refresh_token_hash,
                expires_at, refresh_expires_at, created_at, rotated_at, revoked_at
         FROM sessions
         WHERE refresh_token_hash = $1
         FOR UPDATE`,
        [params.refreshTokenHash],
      );
      const sessRow = sessRes.rows[0];
      if (!sessRow) {
        return { status: "NOT_FOUND" };
      }
      const session = mapSessionRow(sessRow);

      const accRes = await tx.query(
        `SELECT account_id, provider, provider_subject, display_name, date_of_birth,
                discover_enabled, status, warning_count, public_posting_suspended_until,
                recent_rejection_timestamps_ms, created_at, updated_at, deleted_at
         FROM accounts
         WHERE account_id = $1`,
        [session.accountId],
      );
      const accRow = accRes.rows[0];
      if (!accRow) {
        return { status: "ACCOUNT_DELETED" };
      }
      const account = mapAccountRow(accRow);
      if (account.status === "DELETED" || account.deletedAtMs !== null) {
        return { status: "ACCOUNT_DELETED" };
      }
      if (account.status === "SUSPENDED") {
        return { status: "ACCOUNT_SUSPENDED" };
      }

      const nowIso = toIsoString(params.nowMs);
      if (session.rotatedAtMs !== null || session.revokedAtMs !== null) {
        await tx.query(
          `UPDATE sessions
           SET revoked_at = $2
           WHERE account_id = $1 AND revoked_at IS NULL`,
          [session.accountId, nowIso],
        );
        return { status: "REPLAY_REVOKED" };
      }
      if (session.refreshExpiresAtMs <= params.nowMs) {
        return { status: "EXPIRED" };
      }

      await tx.query(
        `UPDATE sessions
         SET rotated_at = $2, revoked_at = $2
         WHERE session_id = $1`,
        [session.sessionId, nowIso],
      );
      await tx.query(
        `INSERT INTO sessions (
           session_id, account_id, access_token_hash, refresh_token_hash,
           expires_at, refresh_expires_at, created_at, rotated_at, revoked_at
         ) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)`,
        [
          params.nextSession.sessionId,
          session.accountId,
          params.nextSession.accessTokenHash,
          params.nextSession.refreshTokenHash,
          toIsoString(params.nextSession.expiresAtMs),
          toIsoString(params.nextSession.refreshExpiresAtMs),
          nowIso,
          null,
          null,
        ],
      );
      const friendsRes = await tx.query(
        `SELECT friendship_id
         FROM friendships
         WHERE account_a = $1 OR account_b = $1`,
        [account.accountId],
      );
      return {
        status: "OK",
        account,
        circleCount: friendsRes.rows.length,
      };
    });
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

  async updateMomentExpiry(momentId: string, expiresAtMs: number): Promise<void> {
    await this.sql.query(
      `UPDATE moments
       SET expires_at = $2
       WHERE moment_id = $1`,
      [momentId, toIsoString(expiresAtMs)],
    );
  }

  async updateAccountDiscoverEnabled(
    accountId: string,
    discoverEnabled: boolean,
    updatedAtMs: number,
  ): Promise<void> {
    await this.sql.query(
      `UPDATE accounts
       SET discover_enabled = $2, updated_at = $3
       WHERE account_id = $1`,
      [accountId, discoverEnabled, toIsoString(updatedAtMs)],
    );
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

  async markMediaHardDeleteCompleted(queueId: string, completedAtMs: number): Promise<void> {
    await this.sql.query(
      `UPDATE media_hard_delete_queue
       SET completed_at = $2
       WHERE queue_id = $1`,
      [queueId, toIsoString(completedAtMs)],
    );
  }

  async createAccountWithSession(
    account: PersistedAccountRecord,
    session: PersistedSessionRecord,
  ): Promise<
    { readonly ok: true } | { readonly ok: false; readonly reason: "DUPLICATE_PROVIDER_IDENTITY" }
  > {
    try {
      return await runInTransaction(this.sql, async (tx) => {
        const existingRes = await tx.query(
          `SELECT account_id
           FROM accounts
           WHERE provider = $1 AND provider_subject = $2 AND deleted_at IS NULL AND status <> 'DELETED'`,
          [account.provider, account.providerSubject],
        );
        if (existingRes.rows.length > 0) {
          return { ok: false, reason: "DUPLICATE_PROVIDER_IDENTITY" };
        }
        await this.upsertAccountTx(tx, account);
        await tx.query(
          `INSERT INTO sessions (
             session_id, account_id, access_token_hash, refresh_token_hash,
             expires_at, refresh_expires_at, created_at, rotated_at, revoked_at
           ) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)`,
          [
            session.sessionId,
            session.accountId,
            session.accessTokenHash,
            session.refreshTokenHash,
            toIsoString(session.expiresAtMs),
            toIsoString(session.refreshExpiresAtMs),
            toIsoString(session.createdAtMs),
            toNullableIsoString(session.rotatedAtMs),
            toNullableIsoString(session.revokedAtMs),
          ],
        );
        return { ok: true };
      });
    } catch (err: unknown) {
      if (isPgUniqueViolation(err, "idx_accounts_active_provider_subject")) {
        return { ok: false, reason: "DUPLICATE_PROVIDER_IDENTITY" };
      }
      throw err;
    }
  }

  async deleteAccountCascade(params: {
    readonly accountId: string;
    readonly deletedAtMs: number;
    readonly hardDeleteWindowMs: number;
  }): Promise<boolean> {
    return runInTransaction(this.sql, async (tx) => {
      const accRes = await tx.query(
        `SELECT account_id, provider, provider_subject, display_name, date_of_birth,
                discover_enabled, status, warning_count, public_posting_suspended_until,
                recent_rejection_timestamps_ms, created_at, updated_at, deleted_at
         FROM accounts
         WHERE account_id = $1`,
        [params.accountId],
      );
      const row = accRes.rows[0];
      if (!row) return false;
      const account = mapAccountRow(row);
      if (account.status === "DELETED") return false;

      await this.upsertAccountTx(tx, {
        ...account,
        status: "DELETED",
        updatedAtMs: params.deletedAtMs,
        deletedAtMs: params.deletedAtMs,
      });
      await tx.query(
        `UPDATE sessions
         SET revoked_at = $2
         WHERE account_id = $1 AND revoked_at IS NULL`,
        [params.accountId, toIsoString(params.deletedAtMs)],
      );
      await tx.query(
        `DELETE FROM friendships
         WHERE account_a = $1 OR account_b = $1`,
        [params.accountId],
      );

      const momentsRes = await tx.query(
        `SELECT moment_id, media_key
         FROM moments
         WHERE sender_account_id = $1 AND withdrawn_at IS NULL`,
        [params.accountId],
      );
      const scheduledKeys = new Set<string>();
      for (const m of momentsRes.rows) {
        const momentId = String(m["moment_id"]);
        const mediaKey = String(m["media_key"]);
        await tx.query(
          `UPDATE moments
           SET withdrawn_at = $2
           WHERE moment_id = $1`,
          [momentId, toIsoString(params.deletedAtMs)],
        );
        await this.scheduleHardDeleteTx(
          tx,
          mediaKey,
          "ACCOUNT_DELETED",
          params.deletedAtMs,
          params.hardDeleteWindowMs,
          randomUUID(),
        );
        scheduledKeys.add(mediaKey);
      }

      const uploadsRes = await tx.query(
        `SELECT object_key
         FROM media_uploads
         WHERE owner_account_id = $1 AND scheduled_for_deletion = FALSE`,
        [params.accountId],
      );
      for (const u of uploadsRes.rows) {
        const mediaKey = String(u["object_key"]);
        if (!scheduledKeys.has(mediaKey)) {
          await this.scheduleHardDeleteTx(
            tx,
            mediaKey,
            "ACCOUNT_DELETED",
            params.deletedAtMs,
            params.hardDeleteWindowMs,
            randomUUID(),
          );
        }
      }

      await tx.query(`DELETE FROM push_tokens WHERE account_id = $1`, [params.accountId]);
      return true;
    });
  }

  async acceptFriendInviteAtomic(params: {
    readonly code: string;
    readonly accepterAccountId: string;
    readonly friendshipId: string;
    readonly nowMs: number;
    readonly circleLimit: number;
  }): Promise<AcceptFriendInviteRepoResult> {
    return runInTransaction(this.sql, async (tx) => {
      const inviteRes = await tx.query(
        `SELECT code, inviter_account_id, expires_at, used_by, used_at, created_at
         FROM friend_invites
         WHERE code = $1
         FOR UPDATE`,
        [params.code],
      );
      const inviteRow = inviteRes.rows[0];
      if (!inviteRow) return { status: "INVITE_INVALID" };
      const invite = mapInviteRow(inviteRow);
      if (invite.usedByAccountId !== null || invite.expiresAtMs <= params.nowMs) {
        return { status: "INVITE_INVALID" };
      }
      if (invite.inviterAccountId === params.accepterAccountId) {
        return { status: "SELF_INVITE" };
      }

      // Lock both account rows in canonical UUID order to prevent deadlocks and serialize Circle cap checks.
      const [accountA, accountB] = canonicalFriendshipPair(
        invite.inviterAccountId,
        params.accepterAccountId,
      );
      const lockedAccounts = new Map<string, PersistedAccountRecord>();
      for (const accountId of [accountA, accountB]) {
        const accRes = await tx.query(
          `SELECT account_id, provider, provider_subject, display_name, date_of_birth,
                  discover_enabled, status, warning_count, public_posting_suspended_until,
                  recent_rejection_timestamps_ms, created_at, updated_at, deleted_at
           FROM accounts
           WHERE account_id = $1
           FOR UPDATE`,
          [accountId],
        );
        const accRow = accRes.rows[0];
        if (accRow) {
          lockedAccounts.set(accountId, mapAccountRow(accRow));
        }
      }

      const inviter = lockedAccounts.get(invite.inviterAccountId);
      if (!inviter || inviter.status !== "ACTIVE" || inviter.deletedAtMs !== null) {
        return { status: "INVITER_UNAVAILABLE" };
      }
      const accepter = lockedAccounts.get(params.accepterAccountId);
      if (!accepter || accepter.status !== "ACTIVE" || accepter.deletedAtMs !== null) {
        return { status: "INVITER_UNAVAILABLE" };
      }

      const blockRes = await tx.query(
        `SELECT blocker_id, blocked_id
         FROM blocks
         WHERE (blocker_id = $1 AND blocked_id = $2)
            OR (blocker_id = $2 AND blocked_id = $1)`,
        [inviter.accountId, params.accepterAccountId],
      );
      if (blockRes.rows.length > 0) {
        return { status: "BLOCKED" };
      }

      const existingPairRes = await tx.query(
        `SELECT friendship_id, account_a, account_b, created_at
         FROM friendships
         WHERE account_a = $1 AND account_b = $2`,
        [accountA, accountB],
      );
      const accepterFriendsRes = await tx.query(
        `SELECT friendship_id, account_a, account_b, created_at
         FROM friendships
         WHERE account_a = $1 OR account_b = $1`,
        [params.accepterAccountId],
      );
      const existingRow = existingPairRes.rows[0];
      if (existingRow) {
        return {
          status: "OK",
          friendship: mapFriendshipRow(existingRow),
          inviterAccountId: inviter.accountId,
          inviterDisplayName: inviter.displayName,
          accepterCircleCount: accepterFriendsRes.rows.length,
        };
      }

      const inviterFriendsRes = await tx.query(
        `SELECT friendship_id, account_a, account_b, created_at
         FROM friendships
         WHERE account_a = $1 OR account_b = $1`,
        [inviter.accountId],
      );
      if (
        inviterFriendsRes.rows.length >= params.circleLimit ||
        accepterFriendsRes.rows.length >= params.circleLimit
      ) {
        return { status: "CIRCLE_LIMIT_REACHED" };
      }

      const redeemedRes = await tx.query(
        `UPDATE friend_invites
         SET used_by = $2, used_at = $3
         WHERE code = $1 AND used_by IS NULL
         RETURNING code`,
        [invite.code, params.accepterAccountId, toIsoString(params.nowMs)],
      );
      if (redeemedRes.rows.length === 0) {
        return { status: "INVITE_INVALID" };
      }

      const friendship: PersistedFriendshipRecord = {
        friendshipId: params.friendshipId,
        accountA,
        accountB,
        createdAtMs: params.nowMs,
      };
      await tx.query(
        `INSERT INTO friendships (friendship_id, account_a, account_b, created_at)
         VALUES ($1, $2, $3, $4)
         ON CONFLICT (account_a, account_b) DO NOTHING`,
        [friendship.friendshipId, accountA, accountB, toIsoString(params.nowMs)],
      );

      return {
        status: "OK",
        friendship,
        inviterAccountId: inviter.accountId,
        inviterDisplayName: inviter.displayName,
        accepterCircleCount: accepterFriendsRes.rows.length + 1,
      };
    });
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

  async createMomentWithModerationOutcome(params: {
    readonly moment: PersistedMomentRecord;
    readonly openCase?: { readonly caseId: string; readonly createdAtMs: number };
    readonly rejectionStrike?: {
      readonly accountId: string;
      readonly nowMs: number;
      readonly strikeWindowMs: number;
      readonly strikeThreshold: number;
      readonly strikeCaseId: string;
    };
  }): Promise<
    { readonly ok: true } | { readonly ok: false; readonly reason: "MEDIA_KEY_ALREADY_USED" }
  > {
    try {
      await runInTransaction(this.sql, async (tx) => {
        await this.insertMomentTx(tx, params.moment, false);
        if (params.openCase && params.moment.senderAccountId) {
          await this.openOrIncrementCaseTx(
            tx,
            params.openCase.caseId,
            params.moment.momentId,
            params.moment.senderAccountId,
            params.openCase.createdAtMs,
          );
        }
        if (params.rejectionStrike) {
          const { accountId, nowMs, strikeWindowMs, strikeThreshold, strikeCaseId } =
            params.rejectionStrike;
          const accRes = await tx.query(
            `SELECT account_id, provider, provider_subject, display_name, date_of_birth,
                    discover_enabled, status, warning_count, public_posting_suspended_until,
                    recent_rejection_timestamps_ms, created_at, updated_at, deleted_at
             FROM accounts
             WHERE account_id = $1
             FOR UPDATE`,
            [accountId],
          );
          const accRow = accRes.rows[0];
          if (accRow) {
            const account = mapAccountRow(accRow);
            const nextRejections = [...account.rejectionTimestampsMs, nowMs];
            const recent = nextRejections.filter((ts) => ts >= nowMs - strikeWindowMs);
            let nextSuspendedUntil = account.publicPostingSuspendedUntilMs;
            if (recent.length >= strikeThreshold) {
              nextSuspendedUntil = nowMs + strikeWindowMs;
              await this.openOrIncrementCaseTx(
                tx,
                strikeCaseId,
                params.moment.momentId,
                accountId,
                nowMs,
              );
            }
            await this.upsertAccountTx(tx, {
              ...account,
              rejectionTimestampsMs: nextRejections,
              publicPostingSuspendedUntilMs: nextSuspendedUntil,
              updatedAtMs: nowMs,
            });
          }
        }
      });
      return { ok: true };
    } catch (err: unknown) {
      if (isPgUniqueViolation(err, "idx_moments_active_media_key")) {
        return { ok: false, reason: "MEDIA_KEY_ALREADY_USED" };
      }
      throw err;
    }
  }

  async withdrawMomentAndQueueDelete(params: {
    readonly momentId: string;
    readonly senderAccountId: string;
    readonly nowMs: number;
    readonly hardDeleteWindowMs: number;
    readonly queueId: string;
  }): Promise<"WITHDRAWN" | "NOT_FOUND" | "FORBIDDEN"> {
    return runInTransaction(this.sql, async (tx) => {
      const res = await tx.query(
        `SELECT moment_id, sender_account_id, media_key, withdrawn_at
         FROM moments
         WHERE moment_id = $1
         FOR UPDATE`,
        [params.momentId],
      );
      const row = res.rows[0];
      if (!row || row["withdrawn_at"] !== null) {
        return "NOT_FOUND";
      }
      if (String(row["sender_account_id"]) !== params.senderAccountId) {
        return "FORBIDDEN";
      }
      await tx.query(
        `UPDATE moments
         SET withdrawn_at = $2
         WHERE moment_id = $1`,
        [params.momentId, toIsoString(params.nowMs)],
      );
      await this.scheduleHardDeleteTx(
        tx,
        String(row["media_key"]),
        "MOMENT_WITHDRAWN",
        params.nowMs,
        params.hardDeleteWindowMs,
        params.queueId,
      );
      return "WITHDRAWN";
    });
  }

  async recordMomentSave(params: {
    readonly momentId: string;
    readonly saverAccountId: string;
    readonly nowMs: number;
    readonly refreshLastActive: boolean;
  }): Promise<{ readonly savedAtMs: number }> {
    return runInTransaction(this.sql, async (tx) => {
      const existingRes = await tx.query(
        `SELECT saved_at
         FROM moment_saves
         WHERE moment_id = $1 AND saver_account_id = $2`,
        [params.momentId, params.saverAccountId],
      );
      const existingRow = existingRes.rows[0];
      const savedAtMs = existingRow ? toTimestampMs(existingRow["saved_at"]) : params.nowMs;
      if (!existingRow) {
        await tx.query(
          `INSERT INTO moment_saves (moment_id, saver_account_id, saved_at)
           VALUES ($1, $2, $3)
           ON CONFLICT (moment_id, saver_account_id) DO NOTHING`,
          [params.momentId, params.saverAccountId, toIsoString(savedAtMs)],
        );
      }
      if (params.refreshLastActive) {
        await tx.query(
          `UPDATE moments
           SET last_active_at = GREATEST(last_active_at, $2)
           WHERE moment_id = $1`,
          [params.momentId, toIsoString(params.nowMs)],
        );
      }
      return { savedAtMs };
    });
  }

  async openOrIncrementModerationCase(params: {
    readonly caseId: string;
    readonly momentId: string;
    readonly senderAccountId: string;
    readonly nowMs: number;
    readonly reporterAccountId?: string;
    readonly reasonCode?: ReportReasonCode;
  }): Promise<PersistedModerationCaseRecord> {
    return runInTransaction(this.sql, async (tx) => {
      if (params.reporterAccountId) {
        const reportInsert = await tx.query(
          `INSERT INTO moment_reports (reporter_account_id, moment_id, reason_code, created_at)
           VALUES ($1, $2, $3, $4)
           ON CONFLICT (reporter_account_id, moment_id) DO NOTHING
           RETURNING reporter_account_id`,
          [
            params.reporterAccountId,
            params.momentId,
            params.reasonCode ?? "OTHER",
            toIsoString(params.nowMs),
          ],
        );
        if (reportInsert.rows.length === 0) {
          const existingRes = await tx.query(
            `SELECT case_id, moment_id, sender_account_id, status, report_count,
                    decision, public_reason, created_at, resolved_at
             FROM moderation_cases
             WHERE moment_id = $1
             ORDER BY created_at DESC
             LIMIT 1`,
            [params.momentId],
          );
          const existingRow = existingRes.rows[0];
          if (existingRow) {
            return mapModerationCaseRow(existingRow);
          }
        }
      }
      return this.openOrIncrementCaseTx(
        tx,
        params.caseId,
        params.momentId,
        params.senderAccountId,
        params.nowMs,
      );
    });
  }

  async resolveModerationCaseAtomic(params: {
    readonly caseId: string;
    readonly decision: ModerationDecision;
    readonly publicReason: string | null;
    readonly nowMs: number;
    readonly hardDeleteWindowMs: number;
    readonly queueId: string;
    readonly auditEntry: ModerationAuditEntry;
  }): Promise<ResolveModerationCaseResult> {
    return runInTransaction(this.sql, async (tx) => {
      const caseRes = await tx.query(
        `SELECT case_id, moment_id, sender_account_id, status, report_count,
                decision, public_reason, created_at, resolved_at
         FROM moderation_cases
         WHERE case_id = $1
         FOR UPDATE`,
        [params.caseId],
      );
      const caseRow = caseRes.rows[0];
      if (!caseRow) return { status: "NOT_FOUND" };
      const existing = mapModerationCaseRow(caseRow);
      if (existing.status === "RESOLVED") {
        return { status: "ALREADY_RESOLVED" };
      }

      const updatedCaseRes = await tx.query(
        `UPDATE moderation_cases
         SET status = 'RESOLVED',
             decision = $2,
             public_reason = $3,
             resolved_at = $4
         WHERE case_id = $1 AND status = 'OPEN'
         RETURNING case_id, moment_id, sender_account_id, status, report_count,
                   decision, public_reason, created_at, resolved_at`,
        [params.caseId, params.decision, params.publicReason, toIsoString(params.nowMs)],
      );
      const updatedCaseRow = updatedCaseRes.rows[0];
      if (!updatedCaseRow) {
        return { status: "ALREADY_RESOLVED" };
      }

      if (params.decision === "APPROVE" || params.decision === "HIDE_MOMENT") {
        const mRes = await tx.query(
          `SELECT moment_id, sender_account_id, sender_display_name, visibility, card_origin,
                  is_learner_edited, term, sense, part_of_speech, phonetic, topic, difficulty,
                  target_language, native_language, media_key, photo_url, is_official_seed,
                  moderation_status, rejection_reason, created_at, approved_at, expires_at,
                  last_active_at, withdrawn_at
           FROM moments
           WHERE moment_id = $1
           FOR UPDATE`,
          [existing.momentId],
        );
        const mRow = mRes.rows[0];
        if (mRow) {
          const moment = mapMomentRow(mRow, [], {});
          if (params.decision === "APPROVE" && moment.withdrawnAtMs === null) {
            await this.updateMomentTx(tx, {
              ...moment,
              moderationStatus: "APPROVED",
              rejectionReason: null,
              approvedAtMs: params.nowMs,
            });
          } else if (params.decision === "HIDE_MOMENT") {
            await this.updateMomentTx(tx, {
              ...moment,
              moderationStatus: "HIDDEN",
              rejectionReason:
                params.publicReason ?? "Hidden for violating community learning guidelines.",
            });
            await this.scheduleHardDeleteTx(
              tx,
              moment.mediaKey,
              "MODERATION_HIDDEN",
              params.nowMs,
              params.hardDeleteWindowMs,
              params.queueId,
            );
          }
        }
      } else {
        const senderRes = await tx.query(
          `SELECT account_id, provider, provider_subject, display_name, date_of_birth,
                  discover_enabled, status, warning_count, public_posting_suspended_until,
                  recent_rejection_timestamps_ms, created_at, updated_at, deleted_at
           FROM accounts
           WHERE account_id = $1
           FOR UPDATE`,
          [existing.senderAccountId],
        );
        const senderRow = senderRes.rows[0];
        if (senderRow) {
          const sender = mapAccountRow(senderRow);
          await this.upsertAccountTx(tx, {
            ...sender,
            warningCount: sender.warningCount + 1,
            updatedAtMs: params.nowMs,
          });
        }
      }

      await tx.query(
        `INSERT INTO moderation_audit (
           audit_id, moderator_subject, action, target_id, detail, audit_notes, recorded_at
         ) VALUES ($1, $2, $3, $4, $5, $6, $7)`,
        [
          params.auditEntry.audit_id,
          params.auditEntry.moderator_subject,
          params.auditEntry.action,
          params.auditEntry.target_id,
          params.auditEntry.detail,
          params.auditEntry.audit_notes,
          params.auditEntry.recorded_at_utc,
        ],
      );
      return { status: "OK", record: mapModerationCaseRow(updatedCaseRow) };
    });
  }

  async suspendAccountAtomic(params: {
    readonly accountId: string;
    readonly nowMs: number;
    readonly hardDeleteWindowMs: number;
    readonly auditEntry: ModerationAuditEntry;
  }): Promise<"SUSPENDED" | "NOT_FOUND"> {
    return runInTransaction(this.sql, async (tx) => {
      const accRes = await tx.query(
        `SELECT account_id, provider, provider_subject, display_name, date_of_birth,
                discover_enabled, status, warning_count, public_posting_suspended_until,
                recent_rejection_timestamps_ms, created_at, updated_at, deleted_at
         FROM accounts
         WHERE account_id = $1`,
        [params.accountId],
      );
      const accRow = accRes.rows[0];
      if (!accRow) return "NOT_FOUND";
      const account = mapAccountRow(accRow);
      if (account.status === "DELETED" || account.deletedAtMs !== null) {
        return "NOT_FOUND";
      }
      await this.upsertAccountTx(tx, {
        ...account,
        status: "SUSPENDED",
        updatedAtMs: params.nowMs,
      });
      await tx.query(
        `UPDATE sessions
         SET revoked_at = $2
         WHERE account_id = $1 AND revoked_at IS NULL`,
        [account.accountId, toIsoString(params.nowMs)],
      );
      const momentsRes = await tx.query(
        `SELECT moment_id, media_key
         FROM moments
         WHERE sender_account_id = $1 AND withdrawn_at IS NULL`,
        [account.accountId],
      );
      for (const m of momentsRes.rows) {
        await tx.query(
          `UPDATE moments
           SET withdrawn_at = $2
           WHERE moment_id = $1`,
          [String(m["moment_id"]), toIsoString(params.nowMs)],
        );
        await this.scheduleHardDeleteTx(
          tx,
          String(m["media_key"]),
          "ACCOUNT_SUSPENDED",
          params.nowMs,
          params.hardDeleteWindowMs,
          randomUUID(),
        );
      }
      await tx.query(
        `INSERT INTO moderation_audit (
           audit_id, moderator_subject, action, target_id, detail, audit_notes, recorded_at
         ) VALUES ($1, $2, $3, $4, $5, $6, $7)`,
        [
          params.auditEntry.audit_id,
          params.auditEntry.moderator_subject,
          params.auditEntry.action,
          params.auditEntry.target_id,
          params.auditEntry.detail,
          params.auditEntry.audit_notes,
          params.auditEntry.recorded_at_utc,
        ],
      );
      return "SUSPENDED";
    });
  }

  async unsuspendAccountAtomic(params: {
    readonly accountId: string;
    readonly nowMs: number;
    readonly auditEntry: ModerationAuditEntry;
  }): Promise<"UNSUSPENDED" | "NOT_FOUND"> {
    return runInTransaction(this.sql, async (tx) => {
      const accRes = await tx.query(
        `SELECT account_id, provider, provider_subject, display_name, date_of_birth,
                discover_enabled, status, warning_count, public_posting_suspended_until,
                recent_rejection_timestamps_ms, created_at, updated_at, deleted_at
         FROM accounts
         WHERE account_id = $1`,
        [params.accountId],
      );
      const accRow = accRes.rows[0];
      if (!accRow) return "NOT_FOUND";
      const account = mapAccountRow(accRow);
      if (account.status === "DELETED" || account.deletedAtMs !== null) {
        return "NOT_FOUND";
      }
      await this.upsertAccountTx(tx, {
        ...account,
        status: "ACTIVE",
        updatedAtMs: params.nowMs,
      });
      await tx.query(
        `INSERT INTO moderation_audit (
           audit_id, moderator_subject, action, target_id, detail, audit_notes, recorded_at
         ) VALUES ($1, $2, $3, $4, $5, $6, $7)`,
        [
          params.auditEntry.audit_id,
          params.auditEntry.moderator_subject,
          params.auditEntry.action,
          params.auditEntry.target_id,
          params.auditEntry.detail,
          params.auditEntry.audit_notes,
          params.auditEntry.recorded_at_utc,
        ],
      );
      return "UNSUSPENDED";
    });
  }

  async purgeInactivePublicMomentsAtomic(params: {
    readonly nowMs: number;
    readonly inactivityWindowMs: number;
    readonly hardDeleteWindowMs: number;
  }): Promise<number> {
    const cutoffIso = toIsoString(params.nowMs - params.inactivityWindowMs);
    return runInTransaction(this.sql, async (tx) => {
      const pendingRes = await tx.query(
        `SELECT media_key
         FROM media_hard_delete_queue
         WHERE completed_at IS NULL`,
      );
      const queuedKeys = new Set(pendingRes.rows.map((r) => String(r["media_key"])));

      // Backfill any already-withdrawn Moment whose media was not yet queued.
      const unqueuedWithdrawn = await tx.query(
        `SELECT m.media_key
         FROM moments m
         INNER JOIN media_uploads u ON u.object_key = m.media_key
         WHERE m.is_official_seed = FALSE
           AND m.withdrawn_at IS NOT NULL
           AND u.scheduled_for_deletion = FALSE`,
      );
      for (const row of unqueuedWithdrawn.rows) {
        const mediaKey = String(row["media_key"]);
        if (!queuedKeys.has(mediaKey)) {
          await this.scheduleHardDeleteTx(
            tx,
            mediaKey,
            "MOMENT_WITHDRAWN",
            params.nowMs,
            params.hardDeleteWindowMs,
            randomUUID(),
          );
          queuedKeys.add(mediaKey);
        }
      }

      // Retire PublicMoments inactive for >= inactivityWindowMs.
      const inactiveRes = await tx.query(
        `SELECT moment_id, media_key
         FROM moments
         WHERE visibility = 'PUBLIC'
           AND moderation_status = 'APPROVED'
           AND is_official_seed = FALSE
           AND withdrawn_at IS NULL
           AND last_active_at <= $1`,
        [cutoffIso],
      );
      let purged = 0;
      for (const row of inactiveRes.rows) {
        const momentId = String(row["moment_id"]);
        const mediaKey = String(row["media_key"]);
        await tx.query(
          `UPDATE moments
           SET withdrawn_at = $2
           WHERE moment_id = $1`,
          [momentId, toIsoString(params.nowMs)],
        );
        await this.scheduleHardDeleteTx(
          tx,
          mediaKey,
          "PUBLIC_INACTIVE_90D",
          params.nowMs,
          params.hardDeleteWindowMs,
          randomUUID(),
        );
        queuedKeys.add(mediaKey);
        purged += 1;
      }
      return purged;
    });
  }
}
