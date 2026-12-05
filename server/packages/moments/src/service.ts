import { randomBytes, randomUUID } from "node:crypto";
import type {
  CardOrigin,
  Difficulty,
  LanguageCode,
  PartOfSpeech,
  TargetLanguageCode,
} from "@wordway/contracts";
import {
  InMemoryMomentsRepository,
  canonicalFriendshipPair,
  type AccountStatus,
  type MomentsRepository,
  type PersistedAccountRecord,
  type PersistedHardDeleteEntry,
  type PersistedMomentRecord,
} from "./repository.js";
import {
  createDefaultAutomatedModerator,
  type AutomatedModerationOutcome,
  type AutomatedModerator,
} from "./moderation.js";
import { OFFICIAL_DISCOVER_SEEDS, OFFICIAL_SEED_SENDER_NAME } from "./seeds.js";
import {
  LocalFallbackObjectStorage,
  type ObjectStorageAdapter,
} from "./storage.js";
import {
  NoopPushDispatcher,
  type DirectMomentPushPayload,
  type PushDispatcher,
  type PushTarget,
} from "./push.js";
import {
  calculateAgeYears,
  createDefaultProviderTokenVerifier,
  hashSessionToken,
  isValidEmailAddress,
  isValidSha256Hex,
  isValidUuid,
  parseBearerToken,
  type EmailOtpProvider,
  type EmailOtpRequestResponse,
  type ModeratorAuthVerifier,
  type ModeratorPrincipal,
  type ProviderTokenVerifier,
  type VerifiedProviderIdentity,
} from "./security.js";
import type {
  AccountSummary,
  AccountSuspensionResponse,
  AuthProvider,
  AuthSessionResponse,
  BlockAccountRequest,
  BlockAccountResponse,
  CreateAccountRequest,
  CreateMomentRequest,
  CreateReportRequest,
  CreateSessionRequest,
  DeleteAccountResponse,
  DirectMomentTtl,
  DiscoverBatchResponse,
  DiscoverMomentItem,
  DiscoverSettingRequest,
  FriendInviteResponse,
  FriendSaveRecord,
  FriendshipResponse,
  MediaHardDeleteDrainFailure,
  MediaHardDeleteDrainResult,
  MediaHardDeleteEntry,
  MediaUploadRequest,
  MediaUploadResponse,
  ModerationAuditEntry,
  ModerationCase,
  ModerationCaseListResponse,
  ModerationCaseStatus,
  ModerationDecision,
  ModerationDecisionRequest,
  ModerationStatus,
  MomentFeedResponse,
  MomentSummary,
  MomentVisibility,
  MomentsErrorCode,
  PushPlatform,
  RecordSaveResponse,
  RegisterPushTokenRequest,
  RegisterPushTokenResponse,
  ReportCreatedResponse,
  ReportReasonCode,
  SentMomentFeedResponse,
  SentMomentSummary,
  ServiceResult,
  SuspendAccountRequest,
  UpdateMomentRequest,
} from "./types.js";

const CIRCLE_LIMIT = 20 as const;
const MINIMUM_AGE_YEARS = 16;
const SESSION_TTL_MS = 24 * 60 * 60 * 1000;
const INVITE_TTL_MS = 7 * 24 * 60 * 60 * 1000;
const MEDIA_UPLOAD_URL_TTL_MS = 15 * 60 * 1000;
const HARD_DELETE_WINDOW_MS = 24 * 60 * 60 * 1000;
const PUBLIC_STRIKE_WINDOW_MS = 24 * 60 * 60 * 1000;
const PUBLIC_INACTIVITY_WINDOW_MS = 90 * 24 * 60 * 60 * 1000;
const PUBLIC_STRIKE_THRESHOLD = 3;

const ALLOWED_AUTH_PROVIDERS: ReadonlySet<string> = new Set<AuthProvider>([
  "EMAIL_OTP",
  "GOOGLE",
  "APPLE",
]);
const ALLOWED_TARGET_LANGUAGES: ReadonlySet<string> = new Set<TargetLanguageCode>([
  "en",
  "ja",
  "ko",
  "zh",
  "fr",
]);
const ALLOWED_NATIVE_LANGUAGES: ReadonlySet<string> = new Set<LanguageCode>([
  "vi",
  "en",
  "ja",
  "ko",
  "zh",
  "fr",
]);
const ALLOWED_DIFFICULTIES: ReadonlySet<string> = new Set<Difficulty>([
  "A1",
  "A2",
  "B1",
  "B2",
  "C1",
  "C2",
]);
const ALLOWED_PARTS_OF_SPEECH: ReadonlySet<string> = new Set<PartOfSpeech>([
  "noun",
  "verb",
  "adjective",
  "adverb",
  "phrase",
  "interjection",
  "preposition",
  "conjunction",
  "pronoun",
  "numeral",
  "other",
]);
const ALLOWED_CARD_ORIGINS: ReadonlySet<string> = new Set<CardOrigin>([
  "AI",
  "MANUAL",
  "MOMENT",
]);
const ALLOWED_TTLS: Readonly<Record<DirectMomentTtl, number>> = {
  "24h": 24 * 60 * 60 * 1000,
  "7d": 7 * 24 * 60 * 60 * 1000,
  "30d": 30 * 24 * 60 * 60 * 1000,
};
const ALLOWED_REPORT_REASONS: ReadonlySet<string> = new Set<ReportReasonCode>([
  "SPAM_OR_SCAM",
  "INAPPROPRIATE_IMAGE",
  "HARASSMENT_OR_HATE",
  "PERSONAL_DATA_EXPOSURE",
  "NON_LEARNING_CONTENT",
  "OTHER",
]);
const ALLOWED_DECISIONS: ReadonlySet<string> = new Set<ModerationDecision>([
  "APPROVE",
  "HIDE_MOMENT",
  "WARN_ACCOUNT",
]);
const ALLOWED_PUSH_PLATFORMS: ReadonlySet<string> = new Set<PushPlatform>([
  "ANDROID_FCM",
  "IOS_APNS",
]);

interface AccountRecord {
  readonly accountId: string;
  readonly provider: AuthProvider;
  readonly providerSubject: string;
  readonly providerKey: string;
  displayName: string;
  readonly dateOfBirth: string;
  discoverEnabled: boolean;
  suspended: boolean;
  deleted: boolean;
  warningCount: number;
  publicPostingSuspendedUntilMs: number | null;
  readonly rejectionTimestampsMs: number[];
  readonly createdAtMs: number;
  updatedAtMs: number;
  deletedAtMs: number | null;
}

interface SessionRecord {
  readonly sessionId: string;
  readonly accessTokenHash: string;
  readonly refreshTokenHash: string;
  readonly accountId: string;
  readonly expiresAtMs: number;
  readonly createdAtMs: number;
}

interface InviteRecord {
  readonly code: string;
  readonly inviterAccountId: string;
  readonly expiresAtMs: number;
  readonly createdAtMs: number;
  used: boolean;
  usedByAccountId: string | null;
  usedAtMs: number | null;
}

interface FriendshipRecord {
  readonly friendshipId: string;
  readonly accountA: string;
  readonly accountB: string;
  readonly createdAtMs: number;
}

interface UploadedMediaRecord {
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
  readonly createdAtMs: number;
  scheduledForDeletion: boolean;
}

interface MomentRecord {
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
  expiresAtMs: number | null;
  approvedAtMs: number | null;
  lastActivityAtMs: number;
  moderationStatus: ModerationStatus;
  rejectionReason: string | null;
  withdrawn: boolean;
  withdrawnAtMs: number | null;
  readonly savesByAccount: Map<string, number>;
}

interface ModerationCaseRecord {
  readonly caseId: string;
  readonly momentId: string;
  readonly senderAccountId: string;
  status: ModerationCaseStatus;
  reportCount: number;
  decision: ModerationDecision | null;
  publicReason: string | null;
  readonly createdAtMs: number;
  resolvedAtMs: number | null;
}

export interface MomentsServiceOptions {
  readonly repository?: MomentsRepository;
  readonly objectStorage?: ObjectStorageAdapter;
  readonly pushDispatcher?: PushDispatcher;
  readonly emailOtpProvider?: EmailOtpProvider;
  readonly moderatorAuthVerifier?: ModeratorAuthVerifier;
  readonly providerTokenVerifier?: ProviderTokenVerifier;
  readonly automatedModerator?: AutomatedModerator;
  readonly clock?: () => Date;
  readonly publicBaseUrl?: string;
  readonly includeOfficialSeeds?: boolean;
}

export interface FriendListItem {
  readonly friendship_id: string;
  readonly friend_account_id: string;
  readonly friend_display_name: string;
  readonly created_at_utc: string;
}

export interface FriendListResponse {
  readonly items: readonly FriendListItem[];
  readonly circle_count: number;
  readonly circle_limit: 20;
}

function fail(statusCode: number, code: MomentsErrorCode, message: string): ServiceResult<never> {
  return { statusCode, body: { code, message } };
}

function encodeCursor(offset: number): string {
  return Buffer.from(String(offset), "utf8").toString("base64url");
}

function decodeCursor(cursor: string | null | undefined): number {
  if (!cursor) {
    return 0;
  }
  const decoded = Buffer.from(cursor, "base64url").toString("utf8");
  const parsed = Number.parseInt(decoded, 10);
  return Number.isFinite(parsed) && parsed >= 0 ? parsed : 0;
}

function friendshipPairKey(a: string, b: string): string {
  const [first, second] = canonicalFriendshipPair(a, b);
  return `${first}:${second}`;
}

function providerLookupKey(provider: AuthProvider, subject: string): string {
  return `${provider}::${subject}`;
}

function isPromiseLike<T>(value: T | Promise<T>): value is Promise<T> {
  return (
    typeof value === "object" &&
    value !== null &&
    "then" in value &&
    typeof (value as { then?: unknown }).then === "function"
  );
}

export class MomentsService {
  private readonly repository: MomentsRepository;
  private readonly objectStorage: ObjectStorageAdapter;
  private readonly pushDispatcher: PushDispatcher;
  private readonly emailOtpProvider: EmailOtpProvider | undefined;
  private readonly moderatorAuthVerifier: ModeratorAuthVerifier;
  private readonly providerTokenVerifier: ProviderTokenVerifier;
  private readonly automatedModerator: AutomatedModerator;
  private readonly clock: () => Date;
  private readonly publicBaseUrl: string;
  private readonly includeOfficialSeeds: boolean;

  private writeChain: Promise<void> = Promise.resolve();
  private pendingWriteError: unknown = null;

  private readonly accounts = new Map<string, AccountRecord>();
  private readonly accountsByProviderKey = new Map<string, string>();
  private readonly sessions = new Map<string, SessionRecord>();
  private readonly invites = new Map<string, InviteRecord>();
  private readonly friendships = new Map<string, FriendshipRecord>();
  private readonly friendsByAccount = new Map<string, Set<string>>();
  private readonly blocksByAccount = new Map<string, Set<string>>();
  private readonly mediaUploads = new Map<string, UploadedMediaRecord>();
  private readonly moments = new Map<string, MomentRecord>();
  private readonly pushTokens = new Map<string, Map<PushPlatform, string>>();
  private readonly moderationCases = new Map<string, ModerationCaseRecord>();
  private readonly auditLog: ModerationAuditEntry[] = [];
  private readonly mediaHardDeleteQueue: PersistedHardDeleteEntry[] = [];

  constructor(options: MomentsServiceOptions = {}) {
    this.repository = options.repository ?? new InMemoryMomentsRepository();
    this.emailOtpProvider = options.emailOtpProvider;
    this.moderatorAuthVerifier = options.moderatorAuthVerifier ?? { verify: () => null };
    this.providerTokenVerifier =
      options.providerTokenVerifier ?? createDefaultProviderTokenVerifier();
    this.automatedModerator = options.automatedModerator ?? createDefaultAutomatedModerator();
    this.clock = options.clock ?? (() => new Date());
    this.publicBaseUrl = (options.publicBaseUrl ?? "https://cdn.wordway.app").replace(/\/+$/, "");
    this.objectStorage =
      options.objectStorage ??
      new LocalFallbackObjectStorage({
        publicBaseUrl: this.publicBaseUrl,
        clock: this.clock,
      });
    this.pushDispatcher = options.pushDispatcher ?? new NoopPushDispatcher();
    this.includeOfficialSeeds = options.includeOfficialSeeds ?? true;

    if (this.includeOfficialSeeds) {
      this.seedOfficialDiscoverMoments();
    }
  }

  private enqueueWrite(op: () => Promise<void>): void {
    const next = this.writeChain.then(op);
    this.writeChain = next.catch((err: unknown) => {
      this.pendingWriteError = err;
    });
  }

  /**
   * Returns true when backed by a durable repository (e.g. PostgreSQL) rather than in-memory storage.
   */
  hasDurableRepository(): boolean {
    return !(this.repository instanceof InMemoryMomentsRepository);
  }

  /**
   * Awaits all pending durable repository writes triggered by service mutations.
   */
  async flush(): Promise<void> {
    await this.writeChain;
    if (this.pendingWriteError !== null) {
      const err = this.pendingWriteError;
      this.pendingWriteError = null;
      throw err;
    }
  }

  /**
   * Loads durable state from the configured `MomentsRepository` (e.g., PostgreSQL on boot/restart).
   */
  async hydrateFromRepository(): Promise<void> {
    await this.flush();
    const snapshot = await this.repository.loadSnapshot();

    this.accounts.clear();
    this.accountsByProviderKey.clear();
    this.sessions.clear();
    this.invites.clear();
    this.friendships.clear();
    this.friendsByAccount.clear();
    this.blocksByAccount.clear();
    this.mediaUploads.clear();
    this.moments.clear();
    this.pushTokens.clear();
    this.moderationCases.clear();
    this.auditLog.length = 0;
    this.mediaHardDeleteQueue.length = 0;

    if (this.includeOfficialSeeds) {
      this.seedOfficialDiscoverMoments();
    }

    for (const acc of snapshot.accounts) {
      const key = providerLookupKey(acc.provider, acc.providerSubject);
      const record: AccountRecord = {
        accountId: acc.accountId,
        provider: acc.provider,
        providerSubject: acc.providerSubject,
        providerKey: key,
        displayName: acc.displayName,
        dateOfBirth: acc.dateOfBirth,
        discoverEnabled: acc.discoverEnabled,
        suspended: acc.status === "SUSPENDED",
        deleted: acc.status === "DELETED" || acc.deletedAtMs !== null,
        warningCount: acc.warningCount,
        publicPostingSuspendedUntilMs: acc.publicPostingSuspendedUntilMs,
        rejectionTimestampsMs: [...acc.rejectionTimestampsMs],
        createdAtMs: acc.createdAtMs,
        updatedAtMs: acc.updatedAtMs,
        deletedAtMs: acc.deletedAtMs,
      };
      this.accounts.set(record.accountId, record);
      if (!record.deleted) {
        this.accountsByProviderKey.set(key, record.accountId);
      }
    }

    for (const sess of snapshot.sessions) {
      if (sess.revokedAtMs === null) {
        this.sessions.set(sess.accessTokenHash, {
          sessionId: sess.sessionId,
          accessTokenHash: sess.accessTokenHash,
          refreshTokenHash: sess.refreshTokenHash,
          accountId: sess.accountId,
          expiresAtMs: sess.expiresAtMs,
          createdAtMs: sess.createdAtMs,
        });
      }
    }

    for (const inv of snapshot.invites) {
      this.invites.set(inv.code, {
        code: inv.code,
        inviterAccountId: inv.inviterAccountId,
        expiresAtMs: inv.expiresAtMs,
        createdAtMs: inv.createdAtMs,
        used: inv.usedByAccountId !== null || inv.usedAtMs !== null,
        usedByAccountId: inv.usedByAccountId,
        usedAtMs: inv.usedAtMs,
      });
    }

    for (const fr of snapshot.friendships) {
      const [accountA, accountB] = canonicalFriendshipPair(fr.accountA, fr.accountB);
      this.friendships.set(friendshipPairKey(accountA, accountB), {
        friendshipId: fr.friendshipId,
        accountA,
        accountB,
        createdAtMs: fr.createdAtMs,
      });
      this.getFriendSet(accountA).add(accountB);
      this.getFriendSet(accountB).add(accountA);
    }

    for (const block of snapshot.blocks) {
      this.getBlockSet(block.blockerId).add(block.blockedId);
    }

    for (const media of snapshot.mediaUploads) {
      this.mediaUploads.set(media.mediaKey, {
        uploadId: media.uploadId,
        mediaKey: media.mediaKey,
        ownerAccountId: media.ownerAccountId,
        contentType: media.contentType,
        widthPx: media.widthPx,
        heightPx: media.heightPx,
        byteSize: media.byteSize,
        sha256: media.sha256,
        exifStripped: true,
        facePlateBlurApplied: media.facePlateBlurApplied,
        photoUrl: media.photoUrl,
        createdAtMs: media.createdAtMs,
        scheduledForDeletion: media.scheduledForDeletion,
      });
    }

    for (const m of snapshot.moments) {
      const saves = new Map<string, number>();
      for (const [saverId, savedAtMs] of Object.entries(m.savesByAccount)) {
        saves.set(saverId, savedAtMs);
      }
      this.moments.set(m.momentId, {
        momentId: m.momentId,
        senderAccountId: m.senderAccountId,
        senderDisplayName: m.senderDisplayName,
        visibility: m.visibility,
        cardOrigin: m.cardOrigin,
        isLearnerEdited: m.isLearnerEdited,
        term: m.term,
        sense: m.sense,
        partOfSpeech: m.partOfSpeech,
        phonetic: m.phonetic,
        topic: m.topic,
        difficulty: m.difficulty,
        targetLanguage: m.targetLanguage,
        nativeLanguage: m.nativeLanguage,
        mediaKey: m.mediaKey,
        photoUrl: m.photoUrl,
        recipientAccountIds: [...m.recipientAccountIds],
        isOfficialSeed: m.isOfficialSeed,
        createdAtMs: m.createdAtMs,
        expiresAtMs: m.expiresAtMs,
        approvedAtMs: m.approvedAtMs,
        lastActivityAtMs: m.lastActivityAtMs,
        moderationStatus: m.moderationStatus,
        rejectionReason: m.rejectionReason,
        withdrawn: m.withdrawnAtMs !== null,
        withdrawnAtMs: m.withdrawnAtMs,
        savesByAccount: saves,
      });
    }

    for (const pt of snapshot.pushTokens) {
      let map = this.pushTokens.get(pt.accountId);
      if (!map) {
        map = new Map<PushPlatform, string>();
        this.pushTokens.set(pt.accountId, map);
      }
      map.set(pt.platform, pt.token);
    }

    for (const c of snapshot.moderationCases) {
      this.moderationCases.set(c.caseId, {
        caseId: c.caseId,
        momentId: c.momentId,
        senderAccountId: c.senderAccountId,
        status: c.status,
        reportCount: c.reportCount,
        decision: c.decision,
        publicReason: c.publicReason,
        createdAtMs: c.createdAtMs,
        resolvedAtMs: c.resolvedAtMs,
      });
    }

    for (const entry of snapshot.auditLog) {
      this.auditLog.push({ ...entry });
    }

    for (const hd of snapshot.mediaHardDeleteQueue) {
      this.mediaHardDeleteQueue.push({
        queueId: hd.queueId,
        media_key: hd.media_key,
        scheduled_at_utc: hd.scheduled_at_utc,
        purge_deadline_utc: hd.purge_deadline_utc,
        reason: hd.reason,
        completedAtMs: hd.completedAtMs ?? null,
      });
    }
  }

  private toPersistedAccount(account: AccountRecord): PersistedAccountRecord {
    const status: AccountStatus = account.deleted
      ? "DELETED"
      : account.suspended
        ? "SUSPENDED"
        : "ACTIVE";
    return {
      accountId: account.accountId,
      provider: account.provider,
      providerSubject: account.providerSubject,
      displayName: account.displayName,
      dateOfBirth: account.dateOfBirth,
      discoverEnabled: account.discoverEnabled,
      status,
      warningCount: account.warningCount,
      publicPostingSuspendedUntilMs: account.publicPostingSuspendedUntilMs,
      rejectionTimestampsMs: [...account.rejectionTimestampsMs],
      createdAtMs: account.createdAtMs,
      updatedAtMs: account.updatedAtMs,
      deletedAtMs: account.deletedAtMs,
    };
  }

  private toPersistedMoment(record: MomentRecord): PersistedMomentRecord {
    const savesByAccount: Record<string, number> = {};
    for (const [accountId, ts] of record.savesByAccount.entries()) {
      savesByAccount[accountId] = ts;
    }
    return {
      momentId: record.momentId,
      senderAccountId: record.senderAccountId,
      senderDisplayName: record.senderDisplayName,
      visibility: record.visibility,
      cardOrigin: record.cardOrigin,
      isLearnerEdited: record.isLearnerEdited,
      term: record.term,
      sense: record.sense,
      partOfSpeech: record.partOfSpeech,
      phonetic: record.phonetic,
      topic: record.topic,
      difficulty: record.difficulty,
      targetLanguage: record.targetLanguage,
      nativeLanguage: record.nativeLanguage,
      mediaKey: record.mediaKey,
      photoUrl: record.photoUrl,
      recipientAccountIds: [...record.recipientAccountIds],
      isOfficialSeed: record.isOfficialSeed,
      createdAtMs: record.createdAtMs,
      expiresAtMs: record.expiresAtMs,
      approvedAtMs: record.approvedAtMs,
      lastActivityAtMs: record.lastActivityAtMs,
      moderationStatus: record.moderationStatus,
      rejectionReason: record.rejectionReason,
      withdrawnAtMs: record.withdrawnAtMs,
      savesByAccount,
    };
  }

  private seedOfficialDiscoverMoments(): void {
    const baseMs = Date.UTC(2026, 0, 1, 0, 0, 0);
    OFFICIAL_DISCOVER_SEEDS.forEach((seed, idx) => {
      const createdAtMs = baseMs + idx * 1000;
      const mediaKey = `official-seeds/${seed.photoSlug}`;
      this.moments.set(seed.seedId, {
        momentId: seed.seedId,
        senderAccountId: null,
        senderDisplayName: OFFICIAL_SEED_SENDER_NAME,
        visibility: "PUBLIC",
        cardOrigin: "AI",
        isLearnerEdited: false,
        term: seed.term,
        sense: seed.sense,
        partOfSpeech: seed.partOfSpeech,
        phonetic: seed.phonetic,
        topic: seed.topic,
        difficulty: seed.difficulty,
        targetLanguage: seed.targetLanguage,
        nativeLanguage: "vi",
        mediaKey,
        photoUrl: this.objectStorage.buildPublicUrl(mediaKey),
        recipientAccountIds: [],
        isOfficialSeed: true,
        createdAtMs,
        expiresAtMs: null,
        approvedAtMs: createdAtMs,
        lastActivityAtMs: createdAtMs,
        moderationStatus: "APPROVED",
        rejectionReason: null,
        withdrawn: false,
        withdrawnAtMs: null,
        savesByAccount: new Map<string, number>(),
      });
    });
  }

  private now(): Date {
    return this.clock();
  }

  private nowMs(): number {
    return this.now().getTime();
  }

  private getFriendSet(accountId: string): Set<string> {
    let set = this.friendsByAccount.get(accountId);
    if (!set) {
      set = new Set<string>();
      this.friendsByAccount.set(accountId, set);
    }
    return set;
  }

  private getBlockSet(accountId: string): Set<string> {
    let set = this.blocksByAccount.get(accountId);
    if (!set) {
      set = new Set<string>();
      this.blocksByAccount.set(accountId, set);
    }
    return set;
  }

  private isBlockedEitherWay(a: string, b: string): boolean {
    return this.getBlockSet(a).has(b) || this.getBlockSet(b).has(a);
  }

  private toAccountSummary(account: AccountRecord): AccountSummary {
    return {
      account_id: account.accountId,
      display_name: account.displayName,
      discover_enabled: account.discoverEnabled,
      circle_count: this.getFriendSet(account.accountId).size,
      circle_limit: CIRCLE_LIMIT,
      created_at_utc: new Date(account.createdAtMs).toISOString(),
    };
  }

  private issueSession(account: AccountRecord): AuthSessionResponse {
    const nowMs = this.nowMs();
    const expiresAtMs = nowMs + SESSION_TTL_MS;
    const sessionId = randomUUID();
    const accessToken = `ww_acc_${randomBytes(24).toString("hex")}`;
    const refreshToken = `ww_ref_${randomBytes(24).toString("hex")}`;
    const accessTokenHash = hashSessionToken(accessToken);
    const refreshTokenHash = hashSessionToken(refreshToken);

    const record: SessionRecord = {
      sessionId,
      accessTokenHash,
      refreshTokenHash,
      accountId: account.accountId,
      expiresAtMs,
      createdAtMs: nowMs,
    };
    this.sessions.set(accessTokenHash, record);
    this.enqueueWrite(() =>
      this.repository.saveSession({
        sessionId,
        accountId: account.accountId,
        accessTokenHash,
        refreshTokenHash,
        expiresAtMs,
        createdAtMs: nowMs,
        revokedAtMs: null,
      }),
    );

    return {
      access_token: accessToken,
      refresh_token: refreshToken,
      expires_at_utc: new Date(expiresAtMs).toISOString(),
      account: this.toAccountSummary(account),
    };
  }

  private revokeSessionsForAccount(accountId: string): void {
    for (const [tokenHash, session] of this.sessions.entries()) {
      if (session.accountId === accountId) {
        this.sessions.delete(tokenHash);
      }
    }
    const revokedAtMs = this.nowMs();
    this.enqueueWrite(() => this.repository.revokeSessionsForAccount(accountId, revokedAtMs));
  }

  private requireAccountSession(
    authorizationHeader: string | undefined,
  ): { account: AccountRecord } | { error: ServiceResult<never> } {
    const token = parseBearerToken(authorizationHeader);
    if (!token) {
      return { error: fail(401, "UNAUTHORIZED", "Missing or invalid session bearer token") };
    }
    const session = this.sessions.get(hashSessionToken(token));
    if (!session || session.expiresAtMs <= this.nowMs()) {
      return { error: fail(401, "UNAUTHORIZED", "Session expired or invalid") };
    }
    const account = this.accounts.get(session.accountId);
    if (!account || account.deleted) {
      return { error: fail(401, "UNAUTHORIZED", "Account no longer exists") };
    }
    if (account.suspended) {
      return { error: fail(403, "ACCOUNT_SUSPENDED", "Account is currently suspended") };
    }
    return { account };
  }

  private requireModerator(
    authorizationHeader: string | undefined,
  ): { principal: ModeratorPrincipal } | { error: ServiceResult<never> } {
    const principal = this.moderatorAuthVerifier.verify(authorizationHeader);
    if (isPromiseLike(principal)) {
      throw new Error(
        "Async ModeratorAuthVerifier configured; call the *Async moderation method or use the HTTP server",
      );
    }
    if (!principal) {
      return { error: fail(401, "UNAUTHORIZED", "Internal moderator SSO token required") };
    }
    if (principal.role !== "MODERATOR") {
      return {
        error: fail(403, "FORBIDDEN", "MODERATOR role is required for moderation endpoints"),
      };
    }
    return { principal };
  }

  private async requireModeratorAsync(
    authorizationHeader: string | undefined,
  ): Promise<{ principal: ModeratorPrincipal } | { error: ServiceResult<never> }> {
    const principal = await this.moderatorAuthVerifier.verify(authorizationHeader);
    if (!principal) {
      return { error: fail(401, "UNAUTHORIZED", "Internal moderator SSO token required") };
    }
    if (principal.role !== "MODERATOR") {
      return {
        error: fail(403, "FORBIDDEN", "MODERATOR role is required for moderation endpoints"),
      };
    }
    return { principal };
  }

  private scheduleMediaHardDelete(
    mediaKey: string,
    reason: MediaHardDeleteEntry["reason"],
    atMs?: number,
  ): void {
    const upload = this.mediaUploads.get(mediaKey);
    if (upload) {
      upload.scheduledForDeletion = true;
      this.enqueueWrite(() => this.repository.markMediaScheduledForDeletion(mediaKey));
    }
    const nowMs = atMs ?? this.nowMs();
    const queueId = randomUUID();
    const entry: PersistedHardDeleteEntry = {
      queueId,
      media_key: mediaKey,
      scheduled_at_utc: new Date(nowMs).toISOString(),
      purge_deadline_utc: new Date(nowMs + HARD_DELETE_WINDOW_MS).toISOString(),
      reason,
      completedAtMs: null,
    };
    this.mediaHardDeleteQueue.push(entry);
    this.enqueueWrite(() => this.repository.enqueueMediaHardDelete(entry));
  }

  private toMomentSummary(record: MomentRecord): MomentSummary {
    return {
      moment_id: record.momentId,
      sender_account_id: record.senderAccountId,
      sender_display_name: record.senderDisplayName,
      visibility: record.visibility,
      term: record.term,
      sense: record.sense,
      part_of_speech: record.partOfSpeech,
      phonetic: record.phonetic,
      topic: record.topic,
      difficulty: record.difficulty,
      target_language: record.targetLanguage,
      native_language: record.nativeLanguage,
      photo_url: record.photoUrl,
      moderation_status: record.moderationStatus,
      rejection_reason: record.rejectionReason,
      is_official_seed: record.isOfficialSeed,
      created_at_utc: new Date(record.createdAtMs).toISOString(),
      expires_at_utc:
        record.expiresAtMs !== null ? new Date(record.expiresAtMs).toISOString() : null,
    };
  }

  private toModerationCaseDto(record: ModerationCaseRecord): ModerationCase {
    return {
      case_id: record.caseId,
      moment_id: record.momentId,
      sender_account_id: record.senderAccountId,
      status: record.status,
      report_count: record.reportCount,
      decision: record.decision,
      public_reason: record.publicReason,
      created_at_utc: new Date(record.createdAtMs).toISOString(),
      resolved_at_utc:
        record.resolvedAtMs !== null ? new Date(record.resolvedAtMs).toISOString() : null,
    };
  }

  private openOrIncrementModerationCase(momentId: string, senderAccountId: string): ModerationCaseRecord {
    for (const existing of this.moderationCases.values()) {
      if (existing.momentId === momentId && existing.status === "OPEN") {
        existing.reportCount += 1;
        const snapshot = { ...existing };
        this.enqueueWrite(() => this.repository.upsertModerationCase(snapshot));
        return existing;
      }
    }
    const created: ModerationCaseRecord = {
      caseId: randomUUID(),
      momentId,
      senderAccountId,
      status: "OPEN",
      reportCount: 1,
      decision: null,
      publicReason: null,
      createdAtMs: this.nowMs(),
      resolvedAtMs: null,
    };
    this.moderationCases.set(created.caseId, created);
    const snapshot = { ...created };
    this.enqueueWrite(() => this.repository.upsertModerationCase(snapshot));
    return created;
  }

  private severFriendshipIfPresent(accountA: string, accountB: string): boolean {
    const key = friendshipPairKey(accountA, accountB);
    const existed = this.friendships.delete(key);
    this.getFriendSet(accountA).delete(accountB);
    this.getFriendSet(accountB).delete(accountA);
    return existed;
  }

  private isMomentExpired(record: MomentRecord, nowMs: number): boolean {
    if (record.visibility === "DIRECT") {
      return record.expiresAtMs !== null && record.expiresAtMs <= nowMs;
    }
    if (record.isOfficialSeed) {
      return false;
    }
    return nowMs - record.lastActivityAtMs >= PUBLIC_INACTIVITY_WINDOW_MS;
  }

  // --- Accounts & Auth (F-71, F-84, F-85, EC-38) ---

  async requestEmailOtpAsync(payload: unknown): Promise<ServiceResult<EmailOtpRequestResponse>> {
    if (!this.emailOtpProvider) {
      return fail(400, "BAD_REQUEST", "Email OTP delivery provider is not configured");
    }
    if (!payload || typeof payload !== "object") {
      return fail(400, "BAD_REQUEST", "Request body must be a JSON object");
    }
    const email = (payload as { email?: unknown }).email;
    if (typeof email !== "string" || !isValidEmailAddress(email)) {
      return fail(400, "BAD_REQUEST", "A valid email address is required");
    }
    const issued = await this.emailOtpProvider.requestOtp(email);
    return {
      statusCode: 201,
      body: issued,
    };
  }

  private validateCreateAccountInput(
    payload: unknown,
  ):
    | {
        readonly authProvider: AuthProvider;
        readonly providerToken: string;
        readonly displayName: string;
        readonly dateOfBirth: string;
        readonly now: Date;
      }
    | { readonly error: ServiceResult<never> } {
    if (!payload || typeof payload !== "object") {
      return { error: fail(400, "BAD_REQUEST", "Request body must be a JSON object") };
    }
    const req = payload as Partial<CreateAccountRequest>;
    if (typeof req.auth_provider !== "string" || !ALLOWED_AUTH_PROVIDERS.has(req.auth_provider)) {
      return {
        error: fail(
          400,
          "BAD_REQUEST",
          "auth_provider must be EMAIL_OTP, GOOGLE, or APPLE (SMS OTP is not supported)",
        ),
      };
    }
    if (typeof req.provider_token !== "string" || req.provider_token.trim().length === 0) {
      return { error: fail(400, "BAD_REQUEST", "provider_token is required") };
    }
    if (
      typeof req.display_name !== "string" ||
      req.display_name.trim().length < 1 ||
      req.display_name.trim().length > 50
    ) {
      return { error: fail(400, "BAD_REQUEST", "display_name must be between 1 and 50 characters") };
    }
    if (typeof req.date_of_birth !== "string") {
      return { error: fail(400, "BAD_REQUEST", "date_of_birth (YYYY-MM-DD) is required") };
    }

    const now = this.now();
    const ageYears = calculateAgeYears(req.date_of_birth, now);
    if (ageYears === null) {
      return { error: fail(400, "BAD_REQUEST", "date_of_birth must be a valid past YYYY-MM-DD date") };
    }
    if (ageYears < MINIMUM_AGE_YEARS || req.age_attested_16_plus !== true) {
      return {
        error: fail(
          403,
          "AGE_GATE_UNDER_16",
          "Wordway Moments requires learners to be at least 16 years old",
        ),
      };
    }

    return {
      authProvider: req.auth_provider as AuthProvider,
      providerToken: req.provider_token,
      displayName: req.display_name.trim(),
      dateOfBirth: req.date_of_birth.trim(),
      now,
    };
  }

  private completeCreateAccount(
    validated: {
      readonly displayName: string;
      readonly dateOfBirth: string;
      readonly now: Date;
    },
    verified: VerifiedProviderIdentity | null,
  ): ServiceResult<AuthSessionResponse> {
    if (!verified) {
      return fail(400, "BAD_REQUEST", "Invalid provider authentication token");
    }

    const key = providerLookupKey(verified.provider, verified.subject);
    const existingId = this.accountsByProviderKey.get(key);
    if (existingId) {
      const existingAccount = this.accounts.get(existingId);
      if (existingAccount && !existingAccount.deleted) {
        return fail(409, "BAD_REQUEST", "An account already exists for this sign-in identity");
      }
    }

    const accountId = randomUUID();
    const nowMs = validated.now.getTime();
    const record: AccountRecord = {
      accountId,
      provider: verified.provider,
      providerSubject: verified.subject,
      providerKey: key,
      displayName: validated.displayName,
      dateOfBirth: validated.dateOfBirth,
      discoverEnabled: false,
      suspended: false,
      deleted: false,
      warningCount: 0,
      publicPostingSuspendedUntilMs: null,
      rejectionTimestampsMs: [],
      createdAtMs: nowMs,
      updatedAtMs: nowMs,
      deletedAtMs: null,
    };
    this.accounts.set(accountId, record);
    this.accountsByProviderKey.set(key, accountId);

    const persistedAccount = this.toPersistedAccount(record);
    this.enqueueWrite(() => this.repository.upsertAccount(persistedAccount));

    return {
      statusCode: 201,
      body: this.issueSession(record),
    };
  }

  createAccount(payload: unknown): ServiceResult<AuthSessionResponse> {
    const validated = this.validateCreateAccountInput(payload);
    if ("error" in validated) {
      return validated.error;
    }
    const verified = this.providerTokenVerifier.verify(
      validated.authProvider,
      validated.providerToken,
    );
    if (isPromiseLike(verified)) {
      throw new Error(
        "Async ProviderTokenVerifier configured; call createAccountAsync() or use the HTTP server",
      );
    }
    return this.completeCreateAccount(validated, verified);
  }

  async createAccountAsync(payload: unknown): Promise<ServiceResult<AuthSessionResponse>> {
    const validated = this.validateCreateAccountInput(payload);
    if ("error" in validated) {
      return validated.error;
    }
    const verified = await this.providerTokenVerifier.verify(
      validated.authProvider,
      validated.providerToken,
    );
    const result = this.completeCreateAccount(validated, verified);
    await this.flush();
    return result;
  }

  private validateCreateSessionInput(
    payload: unknown,
  ):
    | { readonly authProvider: AuthProvider; readonly providerToken: string }
    | { readonly error: ServiceResult<never> } {
    if (!payload || typeof payload !== "object") {
      return { error: fail(400, "BAD_REQUEST", "Request body must be a JSON object") };
    }
    const req = payload as Partial<CreateSessionRequest>;
    if (typeof req.auth_provider !== "string" || !ALLOWED_AUTH_PROVIDERS.has(req.auth_provider)) {
      return { error: fail(400, "BAD_REQUEST", "auth_provider must be EMAIL_OTP, GOOGLE, or APPLE") };
    }
    if (typeof req.provider_token !== "string" || req.provider_token.trim().length === 0) {
      return { error: fail(400, "BAD_REQUEST", "provider_token is required") };
    }
    return {
      authProvider: req.auth_provider as AuthProvider,
      providerToken: req.provider_token,
    };
  }

  private completeCreateSession(
    verified: VerifiedProviderIdentity | null,
  ): ServiceResult<AuthSessionResponse> {
    if (!verified) {
      return fail(401, "UNAUTHORIZED", "Invalid provider credentials");
    }
    const key = providerLookupKey(verified.provider, verified.subject);
    const accountId = this.accountsByProviderKey.get(key);
    if (!accountId) {
      return fail(401, "UNAUTHORIZED", "No Moments account registered for these credentials");
    }
    const account = this.accounts.get(accountId);
    if (!account || account.deleted) {
      return fail(401, "UNAUTHORIZED", "Account does not exist");
    }
    if (account.suspended) {
      return fail(403, "ACCOUNT_SUSPENDED", "Account is suspended");
    }
    return {
      statusCode: 200,
      body: this.issueSession(account),
    };
  }

  createSession(payload: unknown): ServiceResult<AuthSessionResponse> {
    const validated = this.validateCreateSessionInput(payload);
    if ("error" in validated) {
      return validated.error;
    }
    const verified = this.providerTokenVerifier.verify(
      validated.authProvider,
      validated.providerToken,
    );
    if (isPromiseLike(verified)) {
      throw new Error(
        "Async ProviderTokenVerifier configured; call createSessionAsync() or use the HTTP server",
      );
    }
    return this.completeCreateSession(verified);
  }

  async createSessionAsync(payload: unknown): Promise<ServiceResult<AuthSessionResponse>> {
    const validated = this.validateCreateSessionInput(payload);
    if ("error" in validated) {
      return validated.error;
    }
    const verified = await this.providerTokenVerifier.verify(
      validated.authProvider,
      validated.providerToken,
    );
    const result = this.completeCreateSession(verified);
    await this.flush();
    return result;
  }

  deleteMyAccount(authorizationHeader: string | undefined): ServiceResult<DeleteAccountResponse> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    const nowMs = this.nowMs();
    const account = auth.account;
    account.deleted = true;
    account.deletedAtMs = nowMs;
    account.updatedAtMs = nowMs;
    this.accountsByProviderKey.delete(account.providerKey);

    const persistedAccount = this.toPersistedAccount(account);
    this.enqueueWrite(() => this.repository.upsertAccount(persistedAccount));
    this.revokeSessionsForAccount(account.accountId);

    const friends = [...this.getFriendSet(account.accountId)];
    for (const friendId of friends) {
      this.severFriendshipIfPresent(account.accountId, friendId);
    }
    this.enqueueWrite(() => this.repository.deleteAllFriendshipsForAccount(account.accountId));

    for (const moment of this.moments.values()) {
      if (moment.senderAccountId === account.accountId && !moment.withdrawn) {
        moment.withdrawn = true;
        moment.withdrawnAtMs = nowMs;
        const persistedMoment = this.toPersistedMoment(moment);
        this.enqueueWrite(() => this.repository.updateMoment(persistedMoment));
        this.scheduleMediaHardDelete(moment.mediaKey, "ACCOUNT_DELETED");
      }
    }
    for (const media of this.mediaUploads.values()) {
      if (media.ownerAccountId === account.accountId && !media.scheduledForDeletion) {
        this.scheduleMediaHardDelete(media.mediaKey, "ACCOUNT_DELETED");
      }
    }
    this.pushTokens.delete(account.accountId);
    this.enqueueWrite(() => this.repository.deletePushTokensForAccount(account.accountId));

    return {
      statusCode: 200,
      body: {
        deleted: true,
        media_hard_delete_within_hours: 24,
      },
    };
  }

  // --- Symmetric Circle (F-76, EC-40, ADR-0004) ---

  createFriendInvite(authorizationHeader: string | undefined): ServiceResult<FriendInviteResponse> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (this.getFriendSet(auth.account.accountId).size >= CIRCLE_LIMIT) {
      return fail(
        409,
        "CIRCLE_LIMIT_REACHED",
        "Your Circle has reached the maximum of 20 friends",
      );
    }
    const nowMs = this.nowMs();
    const code = `ww${randomBytes(5).toString("hex")}`;
    const expiresAtMs = nowMs + INVITE_TTL_MS;
    const invite: InviteRecord = {
      code,
      inviterAccountId: auth.account.accountId,
      expiresAtMs,
      createdAtMs: nowMs,
      used: false,
      usedByAccountId: null,
      usedAtMs: null,
    };
    this.invites.set(code, invite);
    this.enqueueWrite(() =>
      this.repository.saveFriendInvite({
        code: invite.code,
        inviterAccountId: invite.inviterAccountId,
        expiresAtMs: invite.expiresAtMs,
        usedByAccountId: null,
        usedAtMs: null,
        createdAtMs: invite.createdAtMs,
      }),
    );
    return {
      statusCode: 201,
      body: {
        invite_code: code,
        invite_url: `https://wordway.app/invite/${code}`,
        expires_at_utc: new Date(expiresAtMs).toISOString(),
      },
    };
  }

  acceptFriendInvite(
    authorizationHeader: string | undefined,
    code: string,
  ): ServiceResult<FriendshipResponse> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    const invite = this.invites.get(code.trim());
    if (!invite || invite.used || invite.expiresAtMs <= this.nowMs()) {
      return fail(404, "NOT_FOUND", "Friend invite code is invalid or expired");
    }
    const inviter = this.accounts.get(invite.inviterAccountId);
    if (!inviter || inviter.deleted || inviter.suspended) {
      return fail(404, "NOT_FOUND", "Inviting account is no longer active");
    }
    const accepter = auth.account;
    if (inviter.accountId === accepter.accountId) {
      return fail(400, "BAD_REQUEST", "Cannot accept your own friend invite");
    }
    if (this.isBlockedEitherWay(inviter.accountId, accepter.accountId)) {
      return fail(403, "FORBIDDEN", "Cannot connect with a blocked account");
    }

    const pairKey = friendshipPairKey(inviter.accountId, accepter.accountId);
    const existing = this.friendships.get(pairKey);
    if (existing) {
      return {
        statusCode: 200,
        body: {
          friendship_id: existing.friendshipId,
          friend_account_id: inviter.accountId,
          friend_display_name: inviter.displayName,
          created_at_utc: new Date(existing.createdAtMs).toISOString(),
          circle_count: this.getFriendSet(accepter.accountId).size,
          circle_limit: CIRCLE_LIMIT,
        },
      };
    }

    if (
      this.getFriendSet(inviter.accountId).size >= CIRCLE_LIMIT ||
      this.getFriendSet(accepter.accountId).size >= CIRCLE_LIMIT
    ) {
      return fail(
        409,
        "CIRCLE_LIMIT_REACHED",
        "Circle limit of 20 friends reached on one or both accounts",
      );
    }

    const nowMs = this.nowMs();
    const [accountA, accountB] = canonicalFriendshipPair(inviter.accountId, accepter.accountId);
    const friendship: FriendshipRecord = {
      friendshipId: randomUUID(),
      accountA,
      accountB,
      createdAtMs: nowMs,
    };
    this.friendships.set(pairKey, friendship);
    this.getFriendSet(inviter.accountId).add(accepter.accountId);
    this.getFriendSet(accepter.accountId).add(inviter.accountId);
    invite.used = true;
    invite.usedByAccountId = accepter.accountId;
    invite.usedAtMs = nowMs;

    this.enqueueWrite(() => this.repository.createFriendship(friendship));
    this.enqueueWrite(() =>
      this.repository.markFriendInviteUsed(invite.code, accepter.accountId, nowMs),
    );

    return {
      statusCode: 200,
      body: {
        friendship_id: friendship.friendshipId,
        friend_account_id: inviter.accountId,
        friend_display_name: inviter.displayName,
        created_at_utc: new Date(nowMs).toISOString(),
        circle_count: this.getFriendSet(accepter.accountId).size,
        circle_limit: CIRCLE_LIMIT,
      },
    };
  }

  removeFriend(
    authorizationHeader: string | undefined,
    friendAccountId: string,
  ): ServiceResult<null> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!isValidUuid(friendAccountId)) {
      return fail(400, "BAD_REQUEST", "friend accountId must be a valid UUID");
    }
    const severed = this.severFriendshipIfPresent(auth.account.accountId, friendAccountId);
    if (!severed) {
      return fail(404, "NOT_FOUND", "Friendship not found");
    }
    const accountId = auth.account.accountId;
    this.enqueueWrite(async () => {
      await this.repository.deleteFriendship(accountId, friendAccountId);
    });
    return { statusCode: 204, body: null };
  }

  listFriends(authorizationHeader: string | undefined): ServiceResult<FriendListResponse> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    const friendIds = [...this.getFriendSet(auth.account.accountId)];
    const items: FriendListItem[] = [];
    for (const friendId of friendIds) {
      const friend = this.accounts.get(friendId);
      const record = this.friendships.get(friendshipPairKey(auth.account.accountId, friendId));
      if (friend && !friend.deleted && record) {
        items.push({
          friendship_id: record.friendshipId,
          friend_account_id: friend.accountId,
          friend_display_name: friend.displayName,
          created_at_utc: new Date(record.createdAtMs).toISOString(),
        });
      }
    }
    items.sort((a, b) => a.friend_display_name.localeCompare(b.friend_display_name));
    return {
      statusCode: 200,
      body: {
        items,
        circle_count: items.length,
        circle_limit: CIRCLE_LIMIT,
      },
    };
  }

  // --- Media Uploads (PRD 8.3, F-81, F-82) ---

  requestMediaUpload(
    authorizationHeader: string | undefined,
    payload: unknown,
  ): ServiceResult<MediaUploadResponse> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!payload || typeof payload !== "object") {
      return fail(400, "BAD_REQUEST", "Request body must be a JSON object");
    }
    const req = payload as Partial<MediaUploadRequest>;
    if (req.content_type !== "image/webp" && req.content_type !== "image/jpeg") {
      return fail(
        422,
        "UNSUPPORTED_MEDIA_TYPE",
        "Only image/webp and image/jpeg square photos are supported; audio uploads are prohibited",
      );
    }
    if (
      typeof req.width_px !== "number" ||
      typeof req.height_px !== "number" ||
      !Number.isInteger(req.width_px) ||
      !Number.isInteger(req.height_px) ||
      req.width_px < 256 ||
      req.width_px > 1080 ||
      req.height_px < 256 ||
      req.height_px > 1080 ||
      req.width_px !== req.height_px ||
      req.is_square !== true
    ) {
      return fail(
        422,
        "INVALID_MEDIA_DIMENSIONS",
        "Moment photos must be 1:1 square between 256px and 1080px",
      );
    }
    if (
      typeof req.byte_size !== "number" ||
      !Number.isInteger(req.byte_size) ||
      req.byte_size < 1024 ||
      req.byte_size > 1048576
    ) {
      return fail(400, "BAD_REQUEST", "byte_size must be between 1024 and 1048576 bytes");
    }
    if (typeof req.sha256 !== "string" || !isValidSha256Hex(req.sha256)) {
      return fail(400, "BAD_REQUEST", "sha256 must be a 64-character lowercase hex digest");
    }
    if (req.exif_stripped !== true) {
      return fail(400, "BAD_REQUEST", "EXIF/GPS metadata must be stripped on device prior to upload");
    }
    if (typeof req.face_plate_blur_applied !== "boolean") {
      return fail(400, "BAD_REQUEST", "face_plate_blur_applied boolean is required");
    }

    const ext = req.content_type === "image/webp" ? "webp" : "jpg";
    const uploadId = randomUUID();
    const mediaKey = `moments/${auth.account.accountId}/${uploadId}.${ext}`;
    const nowMs = this.nowMs();
    const signedUpload = this.objectStorage.createPresignedUploadUrl({
      objectKey: mediaKey,
      contentType: req.content_type,
      expiresInSeconds: Math.floor(MEDIA_UPLOAD_URL_TTL_MS / 1000),
      sha256: req.sha256,
    });
    const photoUrl = this.objectStorage.buildPublicUrl(mediaKey);
    const record: UploadedMediaRecord = {
      uploadId,
      mediaKey,
      ownerAccountId: auth.account.accountId,
      contentType: req.content_type,
      widthPx: req.width_px,
      heightPx: req.height_px,
      byteSize: req.byte_size,
      sha256: req.sha256,
      exifStripped: true,
      facePlateBlurApplied: req.face_plate_blur_applied,
      photoUrl,
      createdAtMs: nowMs,
      scheduledForDeletion: false,
    };
    this.mediaUploads.set(mediaKey, record);
    this.enqueueWrite(() => this.repository.saveMediaUpload({ ...record }));

    return {
      statusCode: 201,
      body: {
        media_key: mediaKey,
        upload_url: signedUpload.uploadUrl,
        expires_at_utc: signedUpload.expiresAtUtc,
      },
    };
  }

  // --- Moments (F-72..F-83, F-86, F-91, F-92, AC-07.1, AC-07.2) ---

  private validateCreateMomentInput(
    authorizationHeader: string | undefined,
    payload: unknown,
  ):
    | {
        readonly account: AccountRecord;
        readonly media: UploadedMediaRecord;
        readonly validatedRequest: CreateMomentRequest;
        readonly recipientIds: readonly string[];
        readonly expiresAtMs: number | null;
        readonly nowMs: number;
      }
    | { readonly error: ServiceResult<never> } {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return { error: auth.error };
    }
    if (!payload || typeof payload !== "object") {
      return { error: fail(400, "BAD_REQUEST", "Request body must be a JSON object") };
    }
    const req = payload as Partial<CreateMomentRequest>;
    if (req.visibility !== "DIRECT" && req.visibility !== "PUBLIC") {
      return { error: fail(400, "BAD_REQUEST", "visibility must be DIRECT or PUBLIC") };
    }
    if (typeof req.card_origin !== "string" || !ALLOWED_CARD_ORIGINS.has(req.card_origin)) {
      return { error: fail(400, "BAD_REQUEST", "card_origin must be AI, MANUAL, or MOMENT") };
    }
    if (typeof req.is_learner_edited !== "boolean") {
      return { error: fail(400, "BAD_REQUEST", "is_learner_edited boolean is required") };
    }
    if (
      typeof req.term !== "string" ||
      req.term.trim().length === 0 ||
      typeof req.sense !== "string" ||
      req.sense.trim().length === 0 ||
      typeof req.phonetic !== "string" ||
      req.phonetic.trim().length === 0 ||
      typeof req.topic !== "string" ||
      req.topic.trim().length === 0 ||
      typeof req.media_key !== "string" ||
      req.media_key.trim().length === 0
    ) {
      return {
        error: fail(400, "BAD_REQUEST", "term, sense, phonetic, topic, and media_key are required"),
      };
    }
    if (typeof req.part_of_speech !== "string" || !ALLOWED_PARTS_OF_SPEECH.has(req.part_of_speech)) {
      return { error: fail(400, "BAD_REQUEST", "Invalid part_of_speech") };
    }
    if (typeof req.difficulty !== "string" || !ALLOWED_DIFFICULTIES.has(req.difficulty)) {
      return { error: fail(400, "BAD_REQUEST", "Invalid difficulty") };
    }
    if (
      typeof req.target_language !== "string" ||
      !ALLOWED_TARGET_LANGUAGES.has(req.target_language)
    ) {
      return { error: fail(400, "BAD_REQUEST", "Invalid target_language") };
    }
    if (
      typeof req.native_language !== "string" ||
      !ALLOWED_NATIVE_LANGUAGES.has(req.native_language)
    ) {
      return { error: fail(400, "BAD_REQUEST", "Invalid native_language") };
    }

    const media = this.mediaUploads.get(req.media_key);
    if (!media || media.ownerAccountId !== auth.account.accountId || media.scheduledForDeletion) {
      return {
        error: fail(400, "BAD_REQUEST", "media_key is invalid or does not belong to this account"),
      };
    }

    const nowMs = this.nowMs();
    let recipientIds: string[] = [];
    let expiresAtMs: number | null = null;

    if (req.visibility === "PUBLIC") {
      if (req.card_origin === "MANUAL") {
        return {
          error: fail(
            422,
            "MANUAL_CARD_NOT_ELIGIBLE_FOR_DISCOVER",
            "Manual cards cannot be published publicly to Discover",
          ),
        };
      }
      if (req.recipient_account_ids && req.recipient_account_ids.length > 0) {
        return {
          error: fail(400, "BAD_REQUEST", "recipient_account_ids must be omitted for PUBLIC Moments"),
        };
      }
      if (
        auth.account.publicPostingSuspendedUntilMs !== null &&
        auth.account.publicPostingSuspendedUntilMs > nowMs
      ) {
        return {
          error: fail(
            403,
            "PUBLIC_POSTING_SUSPENDED",
            "Public Moment publishing is temporarily paused due to repeated moderation rejections",
          ),
        };
      }
      if (!media.facePlateBlurApplied) {
        return {
          error: fail(
            422,
            "INVALID_MEDIA_DIMENSIONS",
            "Public Moments require face and license-plate privacy blur on the photo",
          ),
        };
      }
    } else {
      if (
        !Array.isArray(req.recipient_account_ids) ||
        req.recipient_account_ids.length === 0 ||
        req.recipient_account_ids.length > CIRCLE_LIMIT
      ) {
        return {
          error: fail(
            400,
            "BAD_REQUEST",
            "DIRECT Moments require 1 to 20 Circle friend recipient_account_ids",
          ),
        };
      }
      const uniqueRecipients = [...new Set(req.recipient_account_ids)];
      const friendSet = this.getFriendSet(auth.account.accountId);
      for (const recipientId of uniqueRecipients) {
        if (typeof recipientId !== "string" || !isValidUuid(recipientId)) {
          return { error: fail(400, "BAD_REQUEST", "Each recipient_account_id must be a valid UUID") };
        }
        if (
          !friendSet.has(recipientId) ||
          this.isBlockedEitherWay(auth.account.accountId, recipientId)
        ) {
          return {
            error: fail(
              422,
              "FORBIDDEN",
              "DirectMoments can only be sent to active friends in your symmetric Circle",
            ),
          };
        }
      }
      const ttl: DirectMomentTtl = req.ttl ?? "7d";
      if (!(ttl in ALLOWED_TTLS)) {
        return { error: fail(400, "BAD_REQUEST", "ttl must be 24h, 7d, or 30d") };
      }
      recipientIds = uniqueRecipients;
      expiresAtMs = nowMs + ALLOWED_TTLS[ttl];
    }

    const validatedRequest: CreateMomentRequest = {
      visibility: req.visibility,
      card_origin: req.card_origin as CardOrigin,
      is_learner_edited: req.is_learner_edited,
      term: req.term.trim(),
      sense: req.sense.trim(),
      part_of_speech: req.part_of_speech as PartOfSpeech,
      phonetic: req.phonetic.trim(),
      topic: req.topic.trim(),
      difficulty: req.difficulty as Difficulty,
      target_language: req.target_language as TargetLanguageCode,
      native_language: req.native_language as LanguageCode,
      media_key: req.media_key,
      ...(recipientIds.length > 0 ? { recipient_account_ids: recipientIds } : {}),
      ...(req.ttl !== undefined ? { ttl: req.ttl } : {}),
    };

    return {
      account: auth.account,
      media,
      validatedRequest,
      recipientIds,
      expiresAtMs,
      nowMs,
    };
  }

  private completeCreateMoment(
    validated: {
      readonly account: AccountRecord;
      readonly media: UploadedMediaRecord;
      readonly validatedRequest: CreateMomentRequest;
      readonly recipientIds: readonly string[];
      readonly expiresAtMs: number | null;
      readonly nowMs: number;
    },
    moderation: AutomatedModerationOutcome,
  ): { readonly record: MomentRecord; readonly result: ServiceResult<MomentSummary> } {
    const { account, media, validatedRequest, recipientIds, expiresAtMs, nowMs } = validated;
    const momentId = randomUUID();
    const moderationStatus: ModerationStatus =
      moderation.decision === "REVIEW_REQUIRED" || moderation.decision === "PENDING"
        ? "PENDING"
        : moderation.decision === "REJECTED"
          ? "REJECTED"
          : moderation.decision === "APPROVED"
            ? "APPROVED"
            : moderation.approved
              ? "APPROVED"
              : "REJECTED";
    const rejectionReason =
      moderationStatus === "REJECTED"
        ? (moderation.generalizedReason ?? "Content did not meet community learning guidelines.")
        : null;

    const record: MomentRecord = {
      momentId,
      senderAccountId: account.accountId,
      senderDisplayName: account.displayName,
      visibility: validatedRequest.visibility,
      cardOrigin: validatedRequest.card_origin,
      isLearnerEdited: validatedRequest.is_learner_edited,
      term: validatedRequest.term,
      sense: validatedRequest.sense,
      partOfSpeech: validatedRequest.part_of_speech,
      phonetic: validatedRequest.phonetic,
      topic: validatedRequest.topic,
      difficulty: validatedRequest.difficulty,
      targetLanguage: validatedRequest.target_language,
      nativeLanguage: validatedRequest.native_language,
      mediaKey: media.mediaKey,
      photoUrl: media.photoUrl,
      recipientAccountIds: recipientIds,
      isOfficialSeed: false,
      createdAtMs: nowMs,
      expiresAtMs,
      approvedAtMs: moderationStatus === "APPROVED" ? nowMs : null,
      lastActivityAtMs: nowMs,
      moderationStatus,
      rejectionReason,
      withdrawn: false,
      withdrawnAtMs: null,
      savesByAccount: new Map<string, number>(),
    };
    this.moments.set(momentId, record);
    const persistedMoment = this.toPersistedMoment(record);
    this.enqueueWrite(() => this.repository.saveMoment(persistedMoment));

    if (moderation.decision === "REVIEW_REQUIRED") {
      this.openOrIncrementModerationCase(momentId, account.accountId);
    }

    if (moderationStatus === "REJECTED") {
      account.rejectionTimestampsMs.push(nowMs);
      account.updatedAtMs = nowMs;
      const windowStart = nowMs - PUBLIC_STRIKE_WINDOW_MS;
      const recentRejections = account.rejectionTimestampsMs.filter((ts) => ts >= windowStart);
      if (recentRejections.length >= PUBLIC_STRIKE_THRESHOLD) {
        account.publicPostingSuspendedUntilMs = nowMs + PUBLIC_STRIKE_WINDOW_MS;
        this.openOrIncrementModerationCase(momentId, account.accountId);
      }
      const persistedAccount = this.toPersistedAccount(account);
      this.enqueueWrite(() => this.repository.upsertAccount(persistedAccount));
    }

    return {
      record,
      result: {
        statusCode: 201,
        body: this.toMomentSummary(record),
      },
    };
  }

  private collectDirectMomentPushTargets(recipientIds: readonly string[]): PushTarget[] {
    const targets: PushTarget[] = [];
    for (const recipientId of recipientIds) {
      const recipient = this.accounts.get(recipientId);
      if (!recipient || recipient.deleted || recipient.suspended) {
        continue;
      }
      const platformTokens = this.pushTokens.get(recipientId);
      if (!platformTokens) {
        continue;
      }
      for (const [platform, token] of platformTokens.entries()) {
        targets.push({ accountId: recipientId, platform, token });
      }
    }
    return targets;
  }

  private async dispatchDirectMomentPushSafely(record: MomentRecord): Promise<void> {
    if (record.visibility !== "DIRECT" || record.moderationStatus !== "APPROVED") {
      return;
    }
    const targets = this.collectDirectMomentPushTargets(record.recipientAccountIds);
    if (targets.length === 0) {
      return;
    }
    const payload: DirectMomentPushPayload = {
      momentId: record.momentId,
      senderDisplayName: record.senderDisplayName,
      term: record.term,
      targetLanguage: record.targetLanguage,
      widgetRefresh: true,
      createdAtUtc: new Date(record.createdAtMs).toISOString(),
    };
    try {
      await this.pushDispatcher.sendDirectMomentPush(targets, payload);
    } catch {
      // Push delivery is best-effort notification/widget refresh and must never fail Moment creation.
    }
  }

  createMoment(
    authorizationHeader: string | undefined,
    payload: unknown,
  ): ServiceResult<MomentSummary> {
    const validated = this.validateCreateMomentInput(authorizationHeader, payload);
    if ("error" in validated) {
      return validated.error;
    }
    const moderation = this.automatedModerator.evaluate({
      request: validated.validatedRequest,
      mediaSha256: validated.media.sha256,
      facePlateBlurApplied: validated.media.facePlateBlurApplied,
      photoUrl: validated.media.photoUrl,
    });
    if (isPromiseLike(moderation)) {
      throw new Error(
        "Async AutomatedModerator configured; call createMomentAsync() or use the HTTP server",
      );
    }
    const completed = this.completeCreateMoment(validated, moderation);
    void this.dispatchDirectMomentPushSafely(completed.record);
    return completed.result;
  }

  async createMomentAsync(
    authorizationHeader: string | undefined,
    payload: unknown,
  ): Promise<ServiceResult<MomentSummary>> {
    const validated = this.validateCreateMomentInput(authorizationHeader, payload);
    if ("error" in validated) {
      return validated.error;
    }
    const moderation = await this.automatedModerator.evaluate({
      request: validated.validatedRequest,
      mediaSha256: validated.media.sha256,
      facePlateBlurApplied: validated.media.facePlateBlurApplied,
      photoUrl: validated.media.photoUrl,
    });
    const completed = this.completeCreateMoment(validated, moderation);
    await this.flush();
    await this.dispatchDirectMomentPushSafely(completed.record);
    return completed.result;
  }

  updateMomentTtl(
    authorizationHeader: string | undefined,
    momentId: string,
    payload: unknown,
  ): ServiceResult<MomentSummary> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!isValidUuid(momentId)) {
      return fail(400, "BAD_REQUEST", "momentId must be a valid UUID");
    }
    const record = this.moments.get(momentId);
    if (!record || record.withdrawn) {
      return fail(404, "NOT_FOUND", "Moment not found");
    }
    if (record.senderAccountId !== auth.account.accountId) {
      return fail(403, "FORBIDDEN", "Only the Moment sender can update its TTL");
    }
    if (record.visibility !== "DIRECT") {
      return fail(400, "BAD_REQUEST", "TTL can only be adjusted on DIRECT Moments");
    }
    if (!payload || typeof payload !== "object") {
      return fail(400, "BAD_REQUEST", "Request body must be a JSON object");
    }
    const req = payload as Partial<UpdateMomentRequest>;
    if (typeof req.ttl !== "string" || !(req.ttl in ALLOWED_TTLS)) {
      return fail(400, "BAD_REQUEST", "ttl must be 24h, 7d, or 30d");
    }
    const ttl = req.ttl as DirectMomentTtl;
    record.expiresAtMs = record.createdAtMs + ALLOWED_TTLS[ttl];
    const persistedMoment = this.toPersistedMoment(record);
    this.enqueueWrite(() => this.repository.updateMoment(persistedMoment));
    return {
      statusCode: 200,
      body: this.toMomentSummary(record),
    };
  }

  withdrawMoment(
    authorizationHeader: string | undefined,
    momentId: string,
  ): ServiceResult<null> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!isValidUuid(momentId)) {
      return fail(400, "BAD_REQUEST", "momentId must be a valid UUID");
    }
    const record = this.moments.get(momentId);
    if (!record || record.withdrawn) {
      return fail(404, "NOT_FOUND", "Moment not found");
    }
    if (record.senderAccountId !== auth.account.accountId) {
      return fail(403, "FORBIDDEN", "Only the Moment sender can withdraw it");
    }
    record.withdrawn = true;
    record.withdrawnAtMs = this.nowMs();
    const persistedMoment = this.toPersistedMoment(record);
    this.enqueueWrite(() => this.repository.updateMoment(persistedMoment));
    this.scheduleMediaHardDelete(record.mediaKey, "MOMENT_WITHDRAWN");
    return { statusCode: 204, body: null };
  }

  listInboxMoments(
    authorizationHeader: string | undefined,
    params: { readonly cursor?: string | null; readonly limit?: number } = {},
  ): ServiceResult<MomentFeedResponse> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    const limit = Math.min(Math.max(params.limit ?? 20, 1), 50);
    const offset = decodeCursor(params.cursor);
    const nowMs = this.nowMs();
    const myFriends = this.getFriendSet(auth.account.accountId);

    const eligible: MomentRecord[] = [];
    for (const record of this.moments.values()) {
      if (record.visibility !== "DIRECT" || record.withdrawn) continue;
      if (record.moderationStatus !== "APPROVED") continue;
      if (this.isMomentExpired(record, nowMs)) continue;
      if (!record.recipientAccountIds.includes(auth.account.accountId)) continue;
      const senderId = record.senderAccountId;
      if (!senderId || !myFriends.has(senderId)) continue;
      if (this.isBlockedEitherWay(auth.account.accountId, senderId)) continue;
      const sender = this.accounts.get(senderId);
      if (!sender || sender.deleted || sender.suspended) continue;
      eligible.push(record);
    }

    eligible.sort((a, b) => b.createdAtMs - a.createdAtMs);
    const slice = eligible.slice(offset, offset + limit);
    const hasMore = offset + limit < eligible.length;

    return {
      statusCode: 200,
      body: {
        items: slice.map((item) => this.toMomentSummary(item)),
        next_cursor: hasMore ? encodeCursor(offset + limit) : null,
        has_more: hasMore,
      },
    };
  }

  listSentMoments(
    authorizationHeader: string | undefined,
    params: { readonly cursor?: string | null; readonly limit?: number } = {},
  ): ServiceResult<SentMomentFeedResponse> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    const limit = Math.min(Math.max(params.limit ?? 20, 1), 50);
    const offset = decodeCursor(params.cursor);

    const mine: MomentRecord[] = [];
    for (const record of this.moments.values()) {
      if (record.senderAccountId === auth.account.accountId && !record.withdrawn) {
        mine.push(record);
      }
    }
    mine.sort((a, b) => b.createdAtMs - a.createdAtMs);
    const slice = mine.slice(offset, offset + limit);
    const hasMore = offset + limit < mine.length;

    const items: SentMomentSummary[] = slice.map((record) => {
      const summary = this.toMomentSummary(record);
      if (record.visibility === "DIRECT") {
        const savedByFriends: FriendSaveRecord[] = [];
        for (const [saverId, savedAtMs] of record.savesByAccount.entries()) {
          const saver = this.accounts.get(saverId);
          if (saver && !saver.deleted) {
            savedByFriends.push({
              account_id: saver.accountId,
              display_name: saver.displayName,
              saved_at_utc: new Date(savedAtMs).toISOString(),
            });
          }
        }
        savedByFriends.sort((a, b) => b.saved_at_utc.localeCompare(a.saved_at_utc));
        return {
          moment: summary,
          save_count: record.savesByAccount.size,
          saved_by_friends: savedByFriends,
        };
      }
      // F-79: Public Moments report total save_count only; never expose individual saver identities.
      return {
        moment: summary,
        save_count: record.savesByAccount.size,
      };
    });

    return {
      statusCode: 200,
      body: {
        items,
        next_cursor: hasMore ? encodeCursor(offset + limit) : null,
        has_more: hasMore,
      },
    };
  }

  recordMomentSave(
    authorizationHeader: string | undefined,
    momentId: string,
  ): ServiceResult<RecordSaveResponse> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!isValidUuid(momentId)) {
      return fail(400, "BAD_REQUEST", "momentId must be a valid UUID");
    }
    const record = this.moments.get(momentId);
    const nowMs = this.nowMs();
    if (
      !record ||
      record.withdrawn ||
      record.moderationStatus !== "APPROVED" ||
      this.isMomentExpired(record, nowMs)
    ) {
      return fail(
        410,
        "MOMENT_GONE",
        "Moment was withdrawn, expired, or removed by moderation",
      );
    }
    if (record.senderAccountId) {
      const sender = this.accounts.get(record.senderAccountId);
      if (!sender || sender.deleted || sender.suspended) {
        return fail(410, "MOMENT_GONE", "Moment is no longer available");
      }
      if (this.isBlockedEitherWay(auth.account.accountId, record.senderAccountId)) {
        return fail(410, "MOMENT_GONE", "Moment is no longer available");
      }
    }
    if (record.visibility === "DIRECT") {
      if (
        !record.recipientAccountIds.includes(auth.account.accountId) ||
        (record.senderAccountId !== null &&
          !this.getFriendSet(auth.account.accountId).has(record.senderAccountId))
      ) {
        return fail(403, "FORBIDDEN", "Not authorized to save this DirectMoment");
      }
    }

    const existingSaveMs = record.savesByAccount.get(auth.account.accountId);
    const savedAtMs = existingSaveMs ?? nowMs;
    if (existingSaveMs === undefined) {
      record.savesByAccount.set(auth.account.accountId, savedAtMs);
    }
    const refreshLastActive = record.visibility === "PUBLIC";
    if (refreshLastActive) {
      record.lastActivityAtMs = nowMs;
    }
    const saverAccountId = auth.account.accountId;
    if (record.isOfficialSeed) {
      const persistedSeed = this.toPersistedMoment(record);
      this.enqueueWrite(() => this.repository.saveMoment(persistedSeed));
    }
    this.enqueueWrite(() =>
      this.repository.saveMomentSave(record.momentId, saverAccountId, savedAtMs, refreshLastActive),
    );

    return {
      statusCode: 200,
      body: {
        moment_id: record.momentId,
        saved: true,
        saved_at_utc: new Date(savedAtMs).toISOString(),
      },
    };
  }

  // --- Discover (F-87, F-88, ADR-0004) ---

  updateDiscoverSetting(
    authorizationHeader: string | undefined,
    payload: unknown,
  ): ServiceResult<DiscoverSettingRequest> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!payload || typeof payload !== "object") {
      return fail(400, "BAD_REQUEST", "Request body must be a JSON object");
    }
    const req = payload as Partial<DiscoverSettingRequest>;
    if (typeof req.discover_enabled !== "boolean") {
      return fail(400, "BAD_REQUEST", "discover_enabled boolean is required");
    }
    auth.account.discoverEnabled = req.discover_enabled;
    auth.account.updatedAtMs = this.nowMs();
    const persistedAccount = this.toPersistedAccount(auth.account);
    this.enqueueWrite(() => this.repository.upsertAccount(persistedAccount));
    return {
      statusCode: 200,
      body: { discover_enabled: auth.account.discoverEnabled },
    };
  }

  fetchDiscoverBatch(
    authorizationHeader: string | undefined,
    params: {
      readonly targetLanguage: string | null | undefined;
      readonly cursor?: string | null;
      readonly limit?: number;
    },
  ): ServiceResult<DiscoverBatchResponse> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!auth.account.discoverEnabled) {
      return fail(403, "DISCOVER_NOT_ENABLED", "Opt in to Discover before browsing PublicMoments");
    }
    if (
      typeof params.targetLanguage !== "string" ||
      !ALLOWED_TARGET_LANGUAGES.has(params.targetLanguage)
    ) {
      return fail(400, "BAD_REQUEST", "targetLanguage query parameter must be en, ja, ko, zh, or fr");
    }
    const limit = Math.min(Math.max(params.limit ?? 50, 1), 50);
    const offset = decodeCursor(params.cursor);
    const nowMs = this.nowMs();

    const eligible: MomentRecord[] = [];
    for (const record of this.moments.values()) {
      if (record.visibility !== "PUBLIC" || record.withdrawn) continue;
      if (record.moderationStatus !== "APPROVED") continue;
      if (record.targetLanguage !== params.targetLanguage) continue;
      if (this.isMomentExpired(record, nowMs)) continue;
      if (record.senderAccountId) {
        if (this.isBlockedEitherWay(auth.account.accountId, record.senderAccountId)) continue;
        const sender = this.accounts.get(record.senderAccountId);
        if (!sender || sender.deleted || sender.suspended) continue;
      }
      eligible.push(record);
    }

    // EC-41: Naturally prioritize real community Moments ahead of official cold-start seeds.
    eligible.sort((a, b) => {
      if (a.isOfficialSeed !== b.isOfficialSeed) {
        return a.isOfficialSeed ? 1 : -1;
      }
      return (b.approvedAtMs ?? b.createdAtMs) - (a.approvedAtMs ?? a.createdAtMs);
    });
    const slice = eligible.slice(offset, offset + limit);
    const hasMore = offset + limit < eligible.length;

    const items: DiscoverMomentItem[] = slice.map((record) => ({
      moment_id: record.momentId,
      sender_display_name: record.senderDisplayName,
      term: record.term,
      sense: record.sense,
      part_of_speech: record.partOfSpeech,
      phonetic: record.phonetic,
      topic: record.topic,
      difficulty: record.difficulty,
      target_language: record.targetLanguage,
      native_language: record.nativeLanguage,
      photo_url: record.photoUrl,
      is_official_seed: record.isOfficialSeed,
      approved_at_utc: new Date(record.approvedAtMs ?? record.createdAtMs).toISOString(),
      save_count: record.savesByAccount.size,
    }));

    return {
      statusCode: 200,
      body: {
        items,
        next_cursor: hasMore ? encodeCursor(offset + limit) : null,
        has_more: hasMore,
      },
    };
  }

  // --- Safety & Push (F-74, F-83, EC-37, EC-39, AC-07.5) ---

  createReport(
    authorizationHeader: string | undefined,
    payload: unknown,
  ): ServiceResult<ReportCreatedResponse> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!payload || typeof payload !== "object") {
      return fail(400, "BAD_REQUEST", "Request body must be a JSON object");
    }
    const req = payload as Partial<CreateReportRequest>;
    if (req.target_type !== "MOMENT" && req.target_type !== "ACCOUNT") {
      return fail(400, "BAD_REQUEST", "target_type must be MOMENT or ACCOUNT");
    }
    if (typeof req.target_id !== "string" || !isValidUuid(req.target_id)) {
      return fail(400, "BAD_REQUEST", "target_id must be a valid UUID");
    }
    if (typeof req.reason_code !== "string" || !ALLOWED_REPORT_REASONS.has(req.reason_code)) {
      return fail(400, "BAD_REQUEST", "Invalid reason_code");
    }
    if (req.details !== undefined && req.details !== null) {
      if (typeof req.details !== "string" || req.details.length > 500) {
        return fail(400, "BAD_REQUEST", "details must be a string up to 500 characters");
      }
    }

    if (req.target_type === "MOMENT") {
      const moment = this.moments.get(req.target_id);
      if (!moment || !moment.senderAccountId) {
        return fail(404, "NOT_FOUND", "Reported Moment not found");
      }
      this.openOrIncrementModerationCase(moment.momentId, moment.senderAccountId);
    } else {
      const targetAccount = this.accounts.get(req.target_id);
      if (!targetAccount || targetAccount.deleted) {
        return fail(404, "NOT_FOUND", "Reported Account not found");
      }
      let latestMomentId = req.target_id;
      for (const moment of this.moments.values()) {
        if (moment.senderAccountId === targetAccount.accountId) {
          latestMomentId = moment.momentId;
          break;
        }
      }
      this.openOrIncrementModerationCase(latestMomentId, targetAccount.accountId);
    }

    return {
      statusCode: 201,
      body: {
        report_id: randomUUID(),
        queued_for_review: true,
      },
    };
  }

  blockAccount(
    authorizationHeader: string | undefined,
    payload: unknown,
  ): ServiceResult<BlockAccountResponse> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!payload || typeof payload !== "object") {
      return fail(400, "BAD_REQUEST", "Request body must be a JSON object");
    }
    const req = payload as Partial<BlockAccountRequest>;
    if (typeof req.target_account_id !== "string" || !isValidUuid(req.target_account_id)) {
      return fail(400, "BAD_REQUEST", "target_account_id must be a valid UUID");
    }
    if (req.target_account_id === auth.account.accountId) {
      return fail(400, "BAD_REQUEST", "Cannot block your own account");
    }
    const target = this.accounts.get(req.target_account_id);
    if (!target || target.deleted) {
      return fail(404, "NOT_FOUND", "Target account not found");
    }

    this.getBlockSet(auth.account.accountId).add(target.accountId);
    const friendshipSevered = this.severFriendshipIfPresent(
      auth.account.accountId,
      target.accountId,
    );
    const blockerId = auth.account.accountId;
    const blockedId = target.accountId;
    const blockedAtMs = this.nowMs();
    this.enqueueWrite(async () => {
      await this.repository.saveBlockAndSeverFriendship(blockerId, blockedId, blockedAtMs);
    });

    return {
      statusCode: 201,
      body: {
        blocked_account_id: target.accountId,
        friendship_severed: friendshipSevered,
      },
    };
  }

  registerPushToken(
    authorizationHeader: string | undefined,
    payload: unknown,
  ): ServiceResult<RegisterPushTokenResponse> {
    const auth = this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!payload || typeof payload !== "object") {
      return fail(400, "BAD_REQUEST", "Request body must be a JSON object");
    }
    const req = payload as Partial<RegisterPushTokenRequest>;
    if (typeof req.platform !== "string" || !ALLOWED_PUSH_PLATFORMS.has(req.platform)) {
      return fail(400, "BAD_REQUEST", "platform must be ANDROID_FCM or IOS_APNS");
    }
    if (typeof req.token !== "string" || req.token.trim().length < 16) {
      return fail(400, "BAD_REQUEST", "token must be at least 16 characters");
    }
    let accountTokens = this.pushTokens.get(auth.account.accountId);
    if (!accountTokens) {
      accountTokens = new Map<PushPlatform, string>();
      this.pushTokens.set(auth.account.accountId, accountTokens);
    }
    const platform = req.platform as PushPlatform;
    const trimmedToken = req.token.trim();
    accountTokens.set(platform, trimmedToken);
    const accountId = auth.account.accountId;
    const updatedAtMs = this.nowMs();
    this.enqueueWrite(() =>
      this.repository.upsertPushToken(accountId, platform, trimmedToken, updatedAtMs),
    );
    return {
      statusCode: 201,
      body: { registered: true },
    };
  }

  // --- Internal Moderator Queue & Actions (MODERATOR SSO ONLY, F-83, EC-38) ---

  private executeListModerationCases(
    params: {
      readonly status?: ModerationCaseStatus;
      readonly cursor?: string | null;
      readonly limit?: number;
    },
  ): ServiceResult<ModerationCaseListResponse> {
    const statusFilter: ModerationCaseStatus = params.status ?? "OPEN";
    if (statusFilter !== "OPEN" && statusFilter !== "RESOLVED") {
      return fail(400, "BAD_REQUEST", "status must be OPEN or RESOLVED");
    }
    const limit = Math.min(Math.max(params.limit ?? 25, 1), 50);
    const offset = decodeCursor(params.cursor);

    const matching: ModerationCaseRecord[] = [];
    for (const c of this.moderationCases.values()) {
      if (c.status === statusFilter) {
        matching.push(c);
      }
    }
    matching.sort((a, b) => b.createdAtMs - a.createdAtMs);
    const slice = matching.slice(offset, offset + limit);
    const hasMore = offset + limit < matching.length;

    return {
      statusCode: 200,
      body: {
        items: slice.map((item) => this.toModerationCaseDto(item)),
        next_cursor: hasMore ? encodeCursor(offset + limit) : null,
        has_more: hasMore,
      },
    };
  }

  listModerationCases(
    authorizationHeader: string | undefined,
    params: {
      readonly status?: ModerationCaseStatus;
      readonly cursor?: string | null;
      readonly limit?: number;
    } = {},
  ): ServiceResult<ModerationCaseListResponse> {
    const auth = this.requireModerator(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    return this.executeListModerationCases(params);
  }

  async listModerationCasesAsync(
    authorizationHeader: string | undefined,
    params: {
      readonly status?: ModerationCaseStatus;
      readonly cursor?: string | null;
      readonly limit?: number;
    } = {},
  ): Promise<ServiceResult<ModerationCaseListResponse>> {
    const auth = await this.requireModeratorAsync(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    return this.executeListModerationCases(params);
  }

  private executeSubmitModerationDecision(
    principal: ModeratorPrincipal,
    caseId: string,
    payload: unknown,
  ): ServiceResult<ModerationCase> {
    if (!isValidUuid(caseId)) {
      return fail(400, "BAD_REQUEST", "caseId must be a valid UUID");
    }
    const record = this.moderationCases.get(caseId);
    if (!record) {
      return fail(404, "NOT_FOUND", "Moderation case not found");
    }
    if (!payload || typeof payload !== "object") {
      return fail(400, "BAD_REQUEST", "Request body must be a JSON object");
    }
    const req = payload as Partial<ModerationDecisionRequest>;
    if (typeof req.decision !== "string" || !ALLOWED_DECISIONS.has(req.decision)) {
      return fail(400, "BAD_REQUEST", "decision must be APPROVE, HIDE_MOMENT, or WARN_ACCOUNT");
    }
    if (
      typeof req.audit_notes !== "string" ||
      req.audit_notes.trim().length < 1 ||
      req.audit_notes.trim().length > 1000
    ) {
      return fail(400, "BAD_REQUEST", "audit_notes must be 1 to 1000 characters");
    }
    if (req.public_reason !== undefined && req.public_reason !== null) {
      if (typeof req.public_reason !== "string" || req.public_reason.length > 200) {
        return fail(400, "BAD_REQUEST", "public_reason must be up to 200 characters");
      }
    }

    const decision = req.decision as ModerationDecision;
    const nowMs = this.nowMs();
    const publicReason =
      req.public_reason && req.public_reason.trim().length > 0
        ? req.public_reason.trim()
        : null;

    const moment = this.moments.get(record.momentId);
    if (decision === "APPROVE") {
      if (moment && !moment.withdrawn) {
        moment.moderationStatus = "APPROVED";
        moment.rejectionReason = null;
        moment.approvedAtMs = nowMs;
        const persistedMoment = this.toPersistedMoment(moment);
        this.enqueueWrite(() => this.repository.updateMoment(persistedMoment));
      }
    } else if (decision === "HIDE_MOMENT") {
      if (moment) {
        moment.moderationStatus = "HIDDEN";
        moment.rejectionReason =
          publicReason ?? "Hidden for violating community learning guidelines.";
        const persistedMoment = this.toPersistedMoment(moment);
        this.enqueueWrite(() => this.repository.updateMoment(persistedMoment));
        this.scheduleMediaHardDelete(moment.mediaKey, "MODERATION_HIDDEN");
      }
    } else {
      const sender = this.accounts.get(record.senderAccountId);
      if (sender) {
        sender.warningCount += 1;
        sender.updatedAtMs = nowMs;
        const persistedSender = this.toPersistedAccount(sender);
        this.enqueueWrite(() => this.repository.upsertAccount(persistedSender));
      }
    }

    record.status = "RESOLVED";
    record.decision = decision;
    record.publicReason = publicReason;
    record.resolvedAtMs = nowMs;
    const caseSnapshot = { ...record };
    this.enqueueWrite(() => this.repository.upsertModerationCase(caseSnapshot));

    const auditEntry: ModerationAuditEntry = {
      audit_id: randomUUID(),
      moderator_subject: principal.subject,
      action: "MODERATION_DECISION",
      target_id: record.caseId,
      detail: `${decision} on moment=${record.momentId}`,
      audit_notes: req.audit_notes.trim(),
      recorded_at_utc: new Date(nowMs).toISOString(),
    };
    this.auditLog.push(auditEntry);
    this.enqueueWrite(() => this.repository.appendModerationAudit(auditEntry));

    return {
      statusCode: 200,
      body: this.toModerationCaseDto(record),
    };
  }

  submitModerationDecision(
    authorizationHeader: string | undefined,
    caseId: string,
    payload: unknown,
  ): ServiceResult<ModerationCase> {
    const auth = this.requireModerator(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    return this.executeSubmitModerationDecision(auth.principal, caseId, payload);
  }

  async submitModerationDecisionAsync(
    authorizationHeader: string | undefined,
    caseId: string,
    payload: unknown,
  ): Promise<ServiceResult<ModerationCase>> {
    const auth = await this.requireModeratorAsync(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    return this.executeSubmitModerationDecision(auth.principal, caseId, payload);
  }

  private executeSuspendAccount(
    principal: ModeratorPrincipal,
    accountId: string,
    payload: unknown,
  ): ServiceResult<AccountSuspensionResponse> {
    if (!isValidUuid(accountId)) {
      return fail(400, "BAD_REQUEST", "accountId must be a valid UUID");
    }
    const account = this.accounts.get(accountId);
    if (!account || account.deleted) {
      return fail(404, "NOT_FOUND", "Account not found");
    }
    if (!payload || typeof payload !== "object") {
      return fail(400, "BAD_REQUEST", "Request body must be a JSON object");
    }
    const req = payload as Partial<SuspendAccountRequest>;
    if (
      typeof req.reason !== "string" ||
      req.reason.trim().length < 1 ||
      req.reason.trim().length > 200
    ) {
      return fail(400, "BAD_REQUEST", "reason must be 1 to 200 characters");
    }
    if (
      typeof req.audit_notes !== "string" ||
      req.audit_notes.trim().length < 1 ||
      req.audit_notes.trim().length > 1000
    ) {
      return fail(400, "BAD_REQUEST", "audit_notes must be 1 to 1000 characters");
    }

    const nowMs = this.nowMs();
    account.suspended = true;
    account.updatedAtMs = nowMs;
    const persistedAccount = this.toPersistedAccount(account);
    this.enqueueWrite(() => this.repository.upsertAccount(persistedAccount));
    this.revokeSessionsForAccount(account.accountId);

    for (const moment of this.moments.values()) {
      if (moment.senderAccountId === account.accountId && !moment.withdrawn) {
        moment.withdrawn = true;
        moment.withdrawnAtMs = nowMs;
        const persistedMoment = this.toPersistedMoment(moment);
        this.enqueueWrite(() => this.repository.updateMoment(persistedMoment));
        this.scheduleMediaHardDelete(moment.mediaKey, "ACCOUNT_SUSPENDED");
      }
    }

    const auditEntry: ModerationAuditEntry = {
      audit_id: randomUUID(),
      moderator_subject: principal.subject,
      action: "SUSPEND_ACCOUNT",
      target_id: account.accountId,
      detail: `Suspended: ${req.reason.trim()}`,
      audit_notes: req.audit_notes.trim(),
      recorded_at_utc: new Date(nowMs).toISOString(),
    };
    this.auditLog.push(auditEntry);
    this.enqueueWrite(() => this.repository.appendModerationAudit(auditEntry));

    return {
      statusCode: 200,
      body: {
        account_id: account.accountId,
        suspended: true,
        moments_withdrawn: true,
        updated_at_utc: new Date(nowMs).toISOString(),
      },
    };
  }

  suspendAccount(
    authorizationHeader: string | undefined,
    accountId: string,
    payload: unknown,
  ): ServiceResult<AccountSuspensionResponse> {
    const auth = this.requireModerator(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    return this.executeSuspendAccount(auth.principal, accountId, payload);
  }

  async suspendAccountAsync(
    authorizationHeader: string | undefined,
    accountId: string,
    payload: unknown,
  ): Promise<ServiceResult<AccountSuspensionResponse>> {
    const auth = await this.requireModeratorAsync(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    return this.executeSuspendAccount(auth.principal, accountId, payload);
  }

  private executeUnsuspendAccount(
    principal: ModeratorPrincipal,
    accountId: string,
  ): ServiceResult<AccountSuspensionResponse> {
    if (!isValidUuid(accountId)) {
      return fail(400, "BAD_REQUEST", "accountId must be a valid UUID");
    }
    const account = this.accounts.get(accountId);
    if (!account || account.deleted) {
      return fail(404, "NOT_FOUND", "Account not found");
    }
    const nowMs = this.nowMs();
    account.suspended = false;
    account.updatedAtMs = nowMs;
    const persistedAccount = this.toPersistedAccount(account);
    this.enqueueWrite(() => this.repository.upsertAccount(persistedAccount));

    const auditEntry: ModerationAuditEntry = {
      audit_id: randomUUID(),
      moderator_subject: principal.subject,
      action: "UNSUSPEND_ACCOUNT",
      target_id: account.accountId,
      detail: "Suspension lifted",
      audit_notes: "Account reinstated by moderator",
      recorded_at_utc: new Date(nowMs).toISOString(),
    };
    this.auditLog.push(auditEntry);
    this.enqueueWrite(() => this.repository.appendModerationAudit(auditEntry));

    return {
      statusCode: 200,
      body: {
        account_id: account.accountId,
        suspended: false,
        moments_withdrawn: false,
        updated_at_utc: new Date(nowMs).toISOString(),
      },
    };
  }

  unsuspendAccount(
    authorizationHeader: string | undefined,
    accountId: string,
  ): ServiceResult<AccountSuspensionResponse> {
    const auth = this.requireModerator(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    return this.executeUnsuspendAccount(auth.principal, accountId);
  }

  async unsuspendAccountAsync(
    authorizationHeader: string | undefined,
    accountId: string,
  ): Promise<ServiceResult<AccountSuspensionResponse>> {
    const auth = await this.requireModeratorAsync(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    return this.executeUnsuspendAccount(auth.principal, accountId);
  }

  // --- Diagnostics for tests & internal Web Moderation audit log ---

  getModerationAuditLog(
    authorizationHeader: string | undefined,
  ): ServiceResult<{ readonly entries: readonly ModerationAuditEntry[] }> {
    const auth = this.requireModerator(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    return {
      statusCode: 200,
      body: {
        entries: [...this.auditLog].reverse(),
      },
    };
  }

  async getModerationAuditLogAsync(
    authorizationHeader: string | undefined,
  ): Promise<ServiceResult<{ readonly entries: readonly ModerationAuditEntry[] }>> {
    const auth = await this.requireModeratorAsync(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    return {
      statusCode: 200,
      body: {
        entries: [...this.auditLog].reverse(),
      },
    };
  }

  /**
   * Sweeps PublicMoments inactive for >= 90 days (no new saves) and schedules 24h hard media delete (F-92).
   * Also ensures any already-withdrawn/retired Moment media key not yet queued is scheduled for hard deletion.
   */
  purgeInactivePublicMoments(nowMs?: number): number {
    const effectiveNowMs = nowMs ?? this.nowMs();
    let purged = 0;
    const queuedKeys = new Set(this.mediaHardDeleteQueue.map((entry) => entry.media_key));

    for (const record of this.moments.values()) {
      if (record.isOfficialSeed) {
        continue;
      }
      if (record.withdrawn) {
        const upload = this.mediaUploads.get(record.mediaKey);
        if (!queuedKeys.has(record.mediaKey) && upload && !upload.scheduledForDeletion) {
          this.scheduleMediaHardDelete(record.mediaKey, "MOMENT_WITHDRAWN", effectiveNowMs);
          queuedKeys.add(record.mediaKey);
        }
        continue;
      }
      if (record.visibility !== "PUBLIC" || record.moderationStatus !== "APPROVED") {
        continue;
      }
      if (effectiveNowMs - record.lastActivityAtMs >= PUBLIC_INACTIVITY_WINDOW_MS) {
        record.withdrawn = true;
        record.withdrawnAtMs = effectiveNowMs;
        const persistedMoment = this.toPersistedMoment(record);
        this.enqueueWrite(() => this.repository.updateMoment(persistedMoment));
        this.scheduleMediaHardDelete(record.mediaKey, "PUBLIC_INACTIVE_90D", effectiveNowMs);
        queuedKeys.add(record.mediaKey);
        purged += 1;
      }
    }
    return purged;
  }

  /**
   * Drains due entries (`delete_after_at <= nowMs`) from the 24-hour media hard-delete queue,
   * deleting objects via `ObjectStorageAdapter` and marking completed rows in the repository.
   */
  async drainMediaHardDeleteQueue(
    nowMs?: number,
    limit = 100,
  ): Promise<MediaHardDeleteDrainResult> {
    const effectiveNowMs = nowMs ?? this.nowMs();
    await this.flush();
    const dueEntries = await this.repository.listDueMediaHardDeletes(effectiveNowMs, limit);
    const deletedKeys: string[] = [];
    const failures: MediaHardDeleteDrainFailure[] = [];

    for (const entry of dueEntries) {
      try {
        await this.objectStorage.deleteObject(entry.media_key);
        await this.repository.markMediaHardDeleteCompleted(entry.queueId, effectiveNowMs);
        deletedKeys.push(entry.media_key);
        const idx = this.mediaHardDeleteQueue.findIndex((queued) => queued.queueId === entry.queueId);
        if (idx >= 0) {
          this.mediaHardDeleteQueue.splice(idx, 1);
        }
      } catch (err: unknown) {
        failures.push({
          queue_id: entry.queueId,
          media_key: entry.media_key,
          error: err instanceof Error ? err.message : String(err),
        });
      }
    }

    return {
      checked: dueEntries.length,
      deleted: deletedKeys.length,
      failed: failures.length,
      deleted_keys: deletedKeys,
      failures,
    };
  }

  getScheduledMediaHardDeletes(): readonly MediaHardDeleteEntry[] {
    return this.mediaHardDeleteQueue.map((entry) => ({
      media_key: entry.media_key,
      scheduled_at_utc: entry.scheduled_at_utc,
      purge_deadline_utc: entry.purge_deadline_utc,
      reason: entry.reason,
    }));
  }

  getRegisteredPushTokens(accountId: string): Readonly<Partial<Record<PushPlatform, string>>> {
    const tokens = this.pushTokens.get(accountId);
    if (!tokens) {
      return {};
    }
    const result: Partial<Record<PushPlatform, string>> = {};
    for (const [platform, token] of tokens.entries()) {
      result[platform] = token;
    }
    return result;
  }

  getMomentSnapshot(momentId: string): MomentSummary | null {
    const record = this.moments.get(momentId);
    return record ? this.toMomentSummary(record) : null;
  }

  getAccountWarningCount(accountId: string): number {
    return this.accounts.get(accountId)?.warningCount ?? 0;
  }
}
