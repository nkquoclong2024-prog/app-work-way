import { randomBytes, randomUUID } from "node:crypto";
import type {
  CardOrigin,
  Difficulty,
  LanguageCode,
  PartOfSpeech,
  TargetLanguageCode,
} from "@wordway/contracts";
import { InMemoryMomentsRepository } from "./repository.js";
import type {
  MomentsRepository,
  PersistedAccountRecord,
  PersistedMediaUploadRecord,
  PersistedModerationCaseRecord,
  PersistedMomentRecord,
  PersistedSessionRecord,
} from "./repository.js";
import { createDefaultAutomatedModerator } from "./moderation.js";
import type { AutomatedModerator } from "./moderation.js";
import { OFFICIAL_DISCOVER_SEEDS, OFFICIAL_SEED_SENDER_NAME } from "./seeds.js";
import { LocalFallbackObjectStorage } from "./storage.js";
import type { ObjectStorageAdapter } from "./storage.js";
import { InMemoryMomentsRateLimiter } from "./rate-limiter.js";
import type { MomentsRateLimiter } from "./rate-limiter.js";
import { NoopPushDispatcher } from "./push.js";
import type { DirectMomentPushPayload, PushDispatcher } from "./push.js";
import {
  createDefaultProviderTokenVerifier,
  hashSessionToken,
  isValidEmailAddress,
  isValidSha256Hex,
  isValidUuid,
  parseBearerToken,
} from "./security.js";
import type {
  EmailOtpProvider,
  EmailOtpRequestResponse,
  ModeratorAuthVerifier,
  ModeratorPrincipal,
  PreparedProviderVerification,
  ProviderTokenVerifier,
  ProviderTokenVerifyOptions,
  VerifiedProviderIdentity,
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
  MomentsErrorCode,
  PushPlatform,
  RecordSaveResponse,
  RefreshSessionRequest,
  RegisterPushTokenRequest,
  RegisterPushTokenResponse,
  ReportCreatedResponse,
  ReportReasonCode,
  SentMomentFeedResponse,
  SentMomentSummary,
  ServiceResult,
  SignOutSessionResponse,
  SuspendAccountRequest,
  UpdateMomentRequest,
} from "./types.js";

const CIRCLE_LIMIT = 20 as const;
const DEFAULT_DISPLAY_NAME = "Người học Wordway";
const MAX_DISPLAY_NAME_LENGTH = 50;
const ACCESS_SESSION_TTL_MS = 24 * 60 * 60 * 1000;
const REFRESH_SESSION_TTL_MS = 30 * 24 * 60 * 60 * 1000;
const INVITE_TTL_MS = 7 * 24 * 60 * 60 * 1000;
const MEDIA_UPLOAD_URL_TTL_MS = 15 * 60 * 1000;
const HARD_DELETE_WINDOW_MS = 24 * 60 * 60 * 1000;
const PUBLIC_STRIKE_WINDOW_MS = 24 * 60 * 60 * 1000;
const PUBLIC_INACTIVITY_WINDOW_MS = 90 * 24 * 60 * 60 * 1000;
const PUBLIC_STRIKE_THRESHOLD = 3;
const MAX_MOMENT_SHORT_TEXT_LENGTH = 120;
const MAX_MOMENT_SENSE_LENGTH = 300;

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

export type MomentsRateLimitScope =
  | "email_otp"
  | "accounts"
  | "sessions"
  | "sessions_refresh"
  | "invite_create"
  | "invite_accept";

export interface MomentsRateLimitConfig {
  readonly windowMs: number;
  readonly emailOtpPerIpLimit: number;
  readonly emailOtpPerEmailLimit: number;
  readonly accountsPerIpLimit: number;
  readonly sessionsPerIpLimit: number;
  readonly sessionsRefreshPerIpLimit: number;
  readonly inviteCreatePerIpLimit: number;
  readonly inviteAcceptPerIpLimit: number;
}

const DEFAULT_RATE_LIMITS: MomentsRateLimitConfig = {
  windowMs: 60_000,
  emailOtpPerIpLimit: 10,
  emailOtpPerEmailLimit: 5,
  accountsPerIpLimit: 30,
  sessionsPerIpLimit: 30,
  sessionsRefreshPerIpLimit: 30,
  inviteCreatePerIpLimit: 30,
  inviteAcceptPerIpLimit: 30,
};

export interface MomentsServiceOptions {
  readonly repository?: MomentsRepository;
  readonly objectStorage?: ObjectStorageAdapter;
  readonly pushDispatcher?: PushDispatcher;
  readonly emailOtpProvider?: EmailOtpProvider;
  readonly moderatorAuthVerifier?: ModeratorAuthVerifier;
  readonly providerTokenVerifier?: ProviderTokenVerifier;
  readonly automatedModerator?: AutomatedModerator;
  readonly rateLimiter?: MomentsRateLimiter;
  readonly rateLimits?: Partial<MomentsRateLimitConfig>;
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

function clampDisplayName(raw: string): string {
  const trimmed = raw.trim();
  if (trimmed.length === 0) {
    return "";
  }
  return [...trimmed].slice(0, MAX_DISPLAY_NAME_LENGTH).join("").trim();
}

export function resolveAccountDisplayName(
  requested?: string,
  verified?: VerifiedProviderIdentity,
): string {
  const requestedName = requested !== undefined ? clampDisplayName(requested) : "";
  if (requestedName.length > 0) {
    return requestedName;
  }

  const verifiedName = verified?.name !== undefined ? clampDisplayName(verified.name) : "";
  if (verifiedName.length > 0) {
    return verifiedName;
  }

  const email = verified?.email?.trim() ?? "";
  const atIndex = email.indexOf("@");
  if (atIndex > 0) {
    const emailPrefix = clampDisplayName(email.slice(0, atIndex));
    if (emailPrefix.length > 0) {
      return emailPrefix;
    }
  }

  return DEFAULT_DISPLAY_NAME;
}

function parseOptionalDisplayName(
  raw: unknown,
):
  | { readonly ok: true; readonly value: string | undefined }
  | { readonly ok: false; readonly error: ServiceResult<never> } {
  if (raw === undefined || raw === null) {
    return { ok: true, value: undefined };
  }
  if (typeof raw !== "string") {
    return {
      ok: false,
      error: fail(400, "BAD_REQUEST", "display_name must be a string between 1 and 50 characters"),
    };
  }
  const trimmed = raw.trim();
  if (trimmed.length === 0) {
    return { ok: true, value: undefined };
  }
  if ([...trimmed].length > MAX_DISPLAY_NAME_LENGTH) {
    return {
      ok: false,
      error: fail(400, "BAD_REQUEST", "display_name must be between 1 and 50 characters"),
    };
  }
  return { ok: true, value: trimmed };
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

function toMomentSummary(record: PersistedMomentRecord): MomentSummary {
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
    expires_at_utc: record.expiresAtMs !== null ? new Date(record.expiresAtMs).toISOString() : null,
  };
}

function toModerationCaseDto(record: PersistedModerationCaseRecord): ModerationCase {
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

/**
 * Stateless, repository-backed Moments domain module (ADR-0004, ADR-0006).
 * Every read and write queries `MomentsRepository` directly with zero process-local RAM mirrors.
 */
export class MomentsService {
  private readonly repository: MomentsRepository;
  private readonly objectStorage: ObjectStorageAdapter;
  private readonly pushDispatcher: PushDispatcher;
  private readonly emailOtpProvider: EmailOtpProvider | undefined;
  private readonly moderatorAuthVerifier: ModeratorAuthVerifier;
  private readonly providerTokenVerifier: ProviderTokenVerifier;
  private readonly automatedModerator: AutomatedModerator;
  private readonly rateLimiter: MomentsRateLimiter;
  private readonly rateLimits: MomentsRateLimitConfig;
  private readonly clock: () => Date;
  private readonly publicBaseUrl: string;
  private readonly includeOfficialSeeds: boolean;

  private seedsReadyPromise: Promise<void> | null = null;

  constructor(options: MomentsServiceOptions = {}) {
    this.repository = options.repository ?? new InMemoryMomentsRepository();
    this.emailOtpProvider = options.emailOtpProvider;
    this.moderatorAuthVerifier = options.moderatorAuthVerifier ?? { verify: () => null };
    this.providerTokenVerifier =
      options.providerTokenVerifier ?? createDefaultProviderTokenVerifier();
    this.automatedModerator = options.automatedModerator ?? createDefaultAutomatedModerator();
    this.rateLimiter = options.rateLimiter ?? new InMemoryMomentsRateLimiter();
    this.rateLimits = {
      ...DEFAULT_RATE_LIMITS,
      ...(options.rateLimits ?? {}),
    };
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
  }

  private now(): Date {
    return this.clock();
  }

  private nowMs(): number {
    return this.now().getTime();
  }

  private buildOfficialSeedRecords(): readonly PersistedMomentRecord[] {
    const baseMs = Date.UTC(2026, 0, 1, 0, 0, 0);
    return OFFICIAL_DISCOVER_SEEDS.map((seed, idx) => {
      const createdAtMs = baseMs + idx * 1000;
      const mediaKey = `official-seeds/${seed.photoSlug}`;
      return {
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
        withdrawnAtMs: null,
        savesByAccount: {},
      };
    });
  }

  private async ensureSeedsBootstrapped(): Promise<void> {
    if (!this.includeOfficialSeeds) {
      return;
    }
    if (!this.seedsReadyPromise) {
      this.seedsReadyPromise = this.repository
        .ensureOfficialSeeds(this.buildOfficialSeedRecords())
        .catch((err: unknown) => {
          this.seedsReadyPromise = null;
          throw err;
        });
    }
    await this.seedsReadyPromise;
  }

  private toAccountSummary(account: PersistedAccountRecord, circleCount: number): AccountSummary {
    return {
      account_id: account.accountId,
      display_name: account.displayName,
      discover_enabled: account.discoverEnabled,
      circle_count: circleCount,
      circle_limit: CIRCLE_LIMIT,
      created_at_utc: new Date(account.createdAtMs).toISOString(),
    };
  }

  private createSessionTokens(accountId: string, nowMs: number) {
    const expiresAtMs = nowMs + ACCESS_SESSION_TTL_MS;
    const refreshExpiresAtMs = nowMs + REFRESH_SESSION_TTL_MS;
    const sessionId = randomUUID();
    const accessToken = `ww_acc_${randomBytes(24).toString("hex")}`;
    const refreshToken = `ww_ref_${randomBytes(24).toString("hex")}`;
    return {
      accessToken,
      refreshToken,
      expiresAtMs,
      refreshExpiresAtMs,
      record: {
        sessionId,
        accountId,
        accessTokenHash: hashSessionToken(accessToken),
        refreshTokenHash: hashSessionToken(refreshToken),
        expiresAtMs,
        refreshExpiresAtMs,
        createdAtMs: nowMs,
        rotatedAtMs: null,
        revokedAtMs: null,
      },
    };
  }

  private async requireAccountSession(
    authorizationHeader: string | undefined,
  ): Promise<
    | { readonly account: PersistedAccountRecord; readonly session: PersistedSessionRecord }
    | { readonly error: ServiceResult<never> }
  > {
    const token = parseBearerToken(authorizationHeader);
    if (!token) {
      return { error: fail(401, "UNAUTHORIZED", "Missing or invalid session bearer token") };
    }
    const found = await this.repository.findActiveSessionWithAccount(
      hashSessionToken(token),
      this.nowMs(),
    );
    if (!found) {
      return { error: fail(401, "UNAUTHORIZED", "Session expired or invalid") };
    }
    if (found.account.status === "DELETED" || found.account.deletedAtMs !== null) {
      return { error: fail(401, "UNAUTHORIZED", "Account no longer exists") };
    }
    if (found.account.status === "SUSPENDED") {
      return { error: fail(403, "ACCOUNT_SUSPENDED", "Account is currently suspended") };
    }
    return { account: found.account, session: found.session };
  }

  private async requireModerator(
    authorizationHeader: string | undefined,
  ): Promise<{ readonly principal: ModeratorPrincipal } | { readonly error: ServiceResult<never> }> {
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

  private isMomentExpired(record: PersistedMomentRecord, nowMs: number): boolean {
    if (record.visibility === "DIRECT") {
      return record.expiresAtMs !== null && record.expiresAtMs <= nowMs;
    }
    if (record.isOfficialSeed) {
      return false;
    }
    return nowMs - record.lastActivityAtMs >= PUBLIC_INACTIVITY_WINDOW_MS;
  }

  async pingRepository(): Promise<boolean> {
    try {
      return await this.repository.ping();
    } catch {
      return false;
    }
  }

  async pingRateLimiter(): Promise<boolean> {
    try {
      return await this.rateLimiter.ping();
    } catch {
      return false;
    }
  }

  async close(): Promise<void> {
    await this.rateLimiter.close();
  }

  async checkEndpointRateLimit(
    scope: MomentsRateLimitScope,
    clientIp: string | undefined,
  ): Promise<ServiceResult<never> | null> {
    const normalizedIp = (clientIp ?? "unknown").trim().toLowerCase() || "unknown";
    const limit = this.resolveScopeLimit(scope);
    const decision = await this.rateLimiter.check(
      `${scope}:ip:${normalizedIp}`,
      limit,
      this.rateLimits.windowMs,
      this.now(),
    );
    if (!decision.allowed) {
      return {
        statusCode: 429,
        headers: { "retry-after": String(decision.retryAfterSeconds) },
        body: {
          code: "RATE_LIMITED",
          message: "Too many requests; please retry shortly",
        },
      };
    }
    return null;
  }

  private resolveScopeLimit(scope: MomentsRateLimitScope): number {
    switch (scope) {
      case "email_otp":
        return this.rateLimits.emailOtpPerIpLimit;
      case "accounts":
        return this.rateLimits.accountsPerIpLimit;
      case "sessions":
        return this.rateLimits.sessionsPerIpLimit;
      case "sessions_refresh":
        return this.rateLimits.sessionsRefreshPerIpLimit;
      case "invite_create":
        return this.rateLimits.inviteCreatePerIpLimit;
      case "invite_accept":
        return this.rateLimits.inviteAcceptPerIpLimit;
    }
  }

  async requestEmailOtp(payload: unknown): Promise<ServiceResult<EmailOtpRequestResponse>> {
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
    const normalizedEmail = email.trim().toLowerCase();
    const emailLimit = await this.rateLimiter.check(
      `email_otp:email:${normalizedEmail}`,
      this.rateLimits.emailOtpPerEmailLimit,
      this.rateLimits.windowMs,
      this.now(),
    );
    if (!emailLimit.allowed) {
      return {
        statusCode: 429,
        headers: { "retry-after": String(emailLimit.retryAfterSeconds) },
        body: {
          code: "RATE_LIMITED",
          message: "Too many verification code requests for this email; please retry shortly",
        },
      };
    }
    const issued = await this.emailOtpProvider.requestOtp(email);
    return { statusCode: 201, body: issued };
  }

  private async prepareProviderAuth(
    provider: AuthProvider,
    token: string,
    options?: ProviderTokenVerifyOptions,
  ): Promise<PreparedProviderVerification | null> {
    if (this.providerTokenVerifier.prepareVerification) {
      return this.providerTokenVerifier.prepareVerification(provider, token, options);
    }
    const identity = await this.providerTokenVerifier.verify(provider, token, options);
    if (!identity) {
      return null;
    }
    return {
      identity,
      commit: async () => true,
    };
  }

  async createAccount(payload: unknown): Promise<ServiceResult<AuthSessionResponse>> {
    if (!payload || typeof payload !== "object") {
      return fail(400, "BAD_REQUEST", "Request body must be a JSON object");
    }
    const req = payload as Partial<CreateAccountRequest>;
    if (typeof req.auth_provider !== "string" || !ALLOWED_AUTH_PROVIDERS.has(req.auth_provider)) {
      return fail(
        400,
        "BAD_REQUEST",
        "auth_provider must be EMAIL_OTP, GOOGLE, or APPLE (SMS OTP is not supported)",
      );
    }
    if (typeof req.provider_token !== "string" || req.provider_token.trim().length === 0) {
      return fail(400, "BAD_REQUEST", "provider_token is required");
    }
    let providerNonce: string | undefined;
    if (req.provider_nonce !== undefined) {
      if (typeof req.provider_nonce !== "string" || req.provider_nonce.trim().length === 0) {
        return fail(400, "BAD_REQUEST", "provider_nonce must be a non-empty string when provided");
      }
      providerNonce = req.provider_nonce.trim();
    }
    const parsedDisplayName = parseOptionalDisplayName(req.display_name);
    if (!parsedDisplayName.ok) {
      return parsedDisplayName.error;
    }

    const prepared = await this.prepareProviderAuth(
      req.auth_provider as AuthProvider,
      req.provider_token,
      providerNonce !== undefined ? { providerNonce } : undefined,
    );
    if (!prepared) {
      return fail(401, "UNAUTHORIZED", "Invalid provider authentication token");
    }
    const verified = prepared.identity;

    const existing = await this.repository.findActiveAccountByProvider(
      verified.provider,
      verified.subject,
    );
    if (existing) {
      return fail(
        409,
        "ACCOUNT_ALREADY_EXISTS",
        "An account already exists for this sign-in identity",
      );
    }

    const committed = await prepared.commit();
    if (!committed) {
      return fail(401, "UNAUTHORIZED", "Invalid provider authentication token");
    }

    const accountId = randomUUID();
    const nowMs = this.nowMs();
    const account: PersistedAccountRecord = {
      accountId,
      provider: verified.provider,
      providerSubject: verified.subject,
      displayName: resolveAccountDisplayName(parsedDisplayName.value, verified),
      discoverEnabled: false,
      status: "ACTIVE",
      warningCount: 0,
      publicPostingSuspendedUntilMs: null,
      rejectionTimestampsMs: [],
      createdAtMs: nowMs,
      updatedAtMs: nowMs,
      deletedAtMs: null,
    };
    const session = this.createSessionTokens(accountId, nowMs);
    const created = await this.repository.createAccountWithSession(account, session.record);
    if (!created.ok) {
      return fail(
        409,
        "ACCOUNT_ALREADY_EXISTS",
        "An account already exists for this sign-in identity",
      );
    }

    return {
      statusCode: 201,
      body: {
        access_token: session.accessToken,
        refresh_token: session.refreshToken,
        expires_at_utc: new Date(session.expiresAtMs).toISOString(),
        account: this.toAccountSummary(account, 0),
      },
    };
  }

  async createSession(payload: unknown): Promise<ServiceResult<AuthSessionResponse>> {
    if (!payload || typeof payload !== "object") {
      return fail(400, "BAD_REQUEST", "Request body must be a JSON object");
    }
    const req = payload as Partial<CreateSessionRequest>;
    if (typeof req.auth_provider !== "string" || !ALLOWED_AUTH_PROVIDERS.has(req.auth_provider)) {
      return fail(
        400,
        "BAD_REQUEST",
        "auth_provider must be EMAIL_OTP, GOOGLE, or APPLE (SMS OTP is not supported)",
      );
    }
    if (typeof req.provider_token !== "string" || req.provider_token.trim().length === 0) {
      return fail(400, "BAD_REQUEST", "provider_token is required");
    }
    let providerNonce: string | undefined;
    if (req.provider_nonce !== undefined) {
      if (typeof req.provider_nonce !== "string" || req.provider_nonce.trim().length === 0) {
        return fail(400, "BAD_REQUEST", "provider_nonce must be a non-empty string when provided");
      }
      providerNonce = req.provider_nonce.trim();
    }
    const parsedDisplayName = parseOptionalDisplayName(req.display_name);
    if (!parsedDisplayName.ok) {
      return parsedDisplayName.error;
    }

    const prepared = await this.prepareProviderAuth(
      req.auth_provider as AuthProvider,
      req.provider_token,
      providerNonce !== undefined ? { providerNonce } : undefined,
    );
    if (!prepared) {
      return fail(401, "UNAUTHORIZED", "Invalid provider credentials");
    }
    const verified = prepared.identity;

    const existing = await this.repository.findActiveAccountByProvider(
      verified.provider,
      verified.subject,
    );
    if (existing && existing.status === "SUSPENDED") {
      return fail(403, "ACCOUNT_SUSPENDED", "Account is suspended");
    }

    const committed = await prepared.commit();
    if (!committed) {
      return fail(401, "UNAUTHORIZED", "Invalid provider credentials");
    }

    const nowMs = this.nowMs();
    if (existing && existing.status === "ACTIVE" && existing.deletedAtMs === null) {
      const session = this.createSessionTokens(existing.accountId, nowMs);
      const [, circleCount] = await Promise.all([
        this.repository.saveSession(session.record),
        this.repository.countFriendsForAccount(existing.accountId),
      ]);
      return {
        statusCode: 200,
        body: {
          access_token: session.accessToken,
          refresh_token: session.refreshToken,
          expires_at_utc: new Date(session.expiresAtMs).toISOString(),
          account: this.toAccountSummary(existing, circleCount),
        },
      };
    }

    const accountId = randomUUID();
    const newAccount: PersistedAccountRecord = {
      accountId,
      provider: verified.provider,
      providerSubject: verified.subject,
      displayName: resolveAccountDisplayName(parsedDisplayName.value, verified),
      discoverEnabled: false,
      status: "ACTIVE",
      warningCount: 0,
      publicPostingSuspendedUntilMs: null,
      rejectionTimestampsMs: [],
      createdAtMs: nowMs,
      updatedAtMs: nowMs,
      deletedAtMs: null,
    };
    const newSession = this.createSessionTokens(accountId, nowMs);
    const created = await this.repository.createAccountWithSession(newAccount, newSession.record);
    if (created.ok) {
      return {
        statusCode: 200,
        body: {
          access_token: newSession.accessToken,
          refresh_token: newSession.refreshToken,
          expires_at_utc: new Date(newSession.expiresAtMs).toISOString(),
          account: this.toAccountSummary(newAccount, 0),
        },
      };
    }

    const racedAccount = await this.repository.findActiveAccountByProvider(
      verified.provider,
      verified.subject,
    );
    if (!racedAccount || racedAccount.status === "DELETED" || racedAccount.deletedAtMs !== null) {
      return fail(401, "UNAUTHORIZED", "Unable to establish session for this sign-in identity");
    }
    if (racedAccount.status === "SUSPENDED") {
      return fail(403, "ACCOUNT_SUSPENDED", "Account is suspended");
    }

    const fallbackSession = this.createSessionTokens(racedAccount.accountId, nowMs);
    const [, circleCount] = await Promise.all([
      this.repository.saveSession(fallbackSession.record),
      this.repository.countFriendsForAccount(racedAccount.accountId),
    ]);
    return {
      statusCode: 200,
      body: {
        access_token: fallbackSession.accessToken,
        refresh_token: fallbackSession.refreshToken,
        expires_at_utc: new Date(fallbackSession.expiresAtMs).toISOString(),
        account: this.toAccountSummary(racedAccount, circleCount),
      },
    };
  }

  async refreshSession(payload: unknown): Promise<ServiceResult<AuthSessionResponse>> {
    if (!payload || typeof payload !== "object") {
      return fail(400, "BAD_REQUEST", "Request body must be a JSON object");
    }
    const req = payload as Partial<RefreshSessionRequest>;
    if (typeof req.refresh_token !== "string" || req.refresh_token.trim().length === 0) {
      return fail(400, "BAD_REQUEST", "refresh_token is required");
    }

    const nowMs = this.nowMs();
    const nextSession = this.createSessionTokens("", nowMs);

    const rotated = await this.repository.rotateSessionByRefreshToken({
      refreshTokenHash: hashSessionToken(req.refresh_token.trim()),
      nowMs,
      nextSession: {
        sessionId: nextSession.record.sessionId,
        accessTokenHash: nextSession.record.accessTokenHash,
        refreshTokenHash: nextSession.record.refreshTokenHash,
        expiresAtMs: nextSession.expiresAtMs,
        refreshExpiresAtMs: nextSession.refreshExpiresAtMs,
      },
    });
    if (rotated.status === "ACCOUNT_SUSPENDED") {
      return fail(403, "ACCOUNT_SUSPENDED", "Account is suspended");
    }
    if (rotated.status !== "OK") {
      return fail(401, "UNAUTHORIZED", "Refresh token is invalid or expired");
    }

    return {
      statusCode: 200,
      body: {
        access_token: nextSession.accessToken,
        refresh_token: nextSession.refreshToken,
        expires_at_utc: new Date(nextSession.expiresAtMs).toISOString(),
        account: this.toAccountSummary(rotated.account, rotated.circleCount),
      },
    };
  }

  async signOutCurrentSession(
    authorizationHeader: string | undefined,
  ): Promise<ServiceResult<SignOutSessionResponse>> {
    const auth = await this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    await this.repository.revokeSessionById(auth.session.sessionId, this.nowMs());
    return {
      statusCode: 200,
      body: { signed_out: true },
    };
  }

  async deleteMyAccount(
    authorizationHeader: string | undefined,
  ): Promise<ServiceResult<DeleteAccountResponse>> {
    const auth = await this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    await this.repository.deleteAccountCascade({
      accountId: auth.account.accountId,
      deletedAtMs: this.nowMs(),
      hardDeleteWindowMs: HARD_DELETE_WINDOW_MS,
    });
    return {
      statusCode: 200,
      body: {
        deleted: true,
        media_hard_delete_within_hours: 24,
      },
    };
  }

  async createFriendInvite(
    authorizationHeader: string | undefined,
  ): Promise<ServiceResult<FriendInviteResponse>> {
    const auth = await this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    const friendCount = await this.repository.countFriendsForAccount(auth.account.accountId);
    if (friendCount >= CIRCLE_LIMIT) {
      return fail(
        409,
        "CIRCLE_LIMIT_REACHED",
        "Your Circle has reached the maximum of 20 friends",
      );
    }
    const nowMs = this.nowMs();
    const code = `ww${randomBytes(5).toString("hex")}`;
    const expiresAtMs = nowMs + INVITE_TTL_MS;
    await this.repository.saveFriendInvite({
      code,
      inviterAccountId: auth.account.accountId,
      expiresAtMs,
      usedByAccountId: null,
      usedAtMs: null,
      createdAtMs: nowMs,
    });
    return {
      statusCode: 201,
      body: {
        invite_code: code,
        invite_url: `https://wordway.app/invite/${code}`,
        expires_at_utc: new Date(expiresAtMs).toISOString(),
      },
    };
  }

  async acceptFriendInvite(
    authorizationHeader: string | undefined,
    code: string,
  ): Promise<ServiceResult<FriendshipResponse>> {
    const auth = await this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    const result = await this.repository.acceptFriendInviteAtomic({
      code: code.trim(),
      accepterAccountId: auth.account.accountId,
      friendshipId: randomUUID(),
      nowMs: this.nowMs(),
      circleLimit: CIRCLE_LIMIT,
    });
    if (result.status !== "OK") {
      if (result.status === "INVITE_INVALID") {
        return fail(404, "NOT_FOUND", "Friend invite code is invalid or expired");
      }
      if (result.status === "INVITER_UNAVAILABLE") {
        return fail(404, "NOT_FOUND", "Inviting account is no longer active");
      }
      if (result.status === "SELF_INVITE") {
        return fail(400, "BAD_REQUEST", "Cannot accept your own friend invite");
      }
      if (result.status === "BLOCKED") {
        return fail(403, "FORBIDDEN", "Cannot connect with a blocked account");
      }
      return fail(
        409,
        "CIRCLE_LIMIT_REACHED",
        "Circle limit of 20 friends reached on one or both accounts",
      );
    }

    return {
      statusCode: 200,
      body: {
        friendship_id: result.friendship.friendshipId,
        friend_account_id: result.inviterAccountId,
        friend_display_name: result.inviterDisplayName,
        created_at_utc: new Date(result.friendship.createdAtMs).toISOString(),
        circle_count: result.accepterCircleCount,
        circle_limit: CIRCLE_LIMIT,
      },
    };
  }

  async removeFriend(
    authorizationHeader: string | undefined,
    friendAccountId: string,
  ): Promise<ServiceResult<null>> {
    const auth = await this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!isValidUuid(friendAccountId)) {
      return fail(400, "BAD_REQUEST", "friend accountId must be a valid UUID");
    }
    const severed = await this.repository.deleteFriendship(auth.account.accountId, friendAccountId);
    if (!severed) {
      return fail(404, "NOT_FOUND", "Friendship not found");
    }
    return { statusCode: 204, body: null };
  }

  async listFriends(
    authorizationHeader: string | undefined,
  ): Promise<ServiceResult<FriendListResponse>> {
    const auth = await this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    const rows = await this.repository.listFriendsWithAccounts(auth.account.accountId);
    const items: FriendListItem[] = rows.map((row) => ({
      friendship_id: row.friendshipId,
      friend_account_id: row.friendAccountId,
      friend_display_name: row.friendDisplayName,
      created_at_utc: new Date(row.createdAtMs).toISOString(),
    }));
    return {
      statusCode: 200,
      body: {
        items,
        circle_count: items.length,
        circle_limit: CIRCLE_LIMIT,
      },
    };
  }

  async requestMediaUpload(
    authorizationHeader: string | undefined,
    payload: unknown,
  ): Promise<ServiceResult<MediaUploadResponse>> {
    const auth = await this.requireAccountSession(authorizationHeader);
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
      contentLength: req.byte_size,
      expiresInSeconds: Math.floor(MEDIA_UPLOAD_URL_TTL_MS / 1000),
      sha256: req.sha256,
    });
    const photoUrl = this.objectStorage.buildPublicUrl(mediaKey);
    const record: PersistedMediaUploadRecord = {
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
    await this.repository.saveMediaUpload(record);

    return {
      statusCode: 201,
      body: {
        media_key: mediaKey,
        upload_url: signedUpload.uploadUrl,
        expires_at_utc: signedUpload.expiresAtUtc,
      },
    };
  }

  private async dispatchDirectMomentPushSafely(record: PersistedMomentRecord): Promise<void> {
    if (record.visibility !== "DIRECT" || record.moderationStatus !== "APPROVED") {
      return;
    }
    const targets = await this.repository.listPushTokensForAccounts(record.recipientAccountIds);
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

  async createMoment(
    authorizationHeader: string | undefined,
    payload: unknown,
  ): Promise<ServiceResult<MomentSummary>> {
    const auth = await this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!payload || typeof payload !== "object") {
      return fail(400, "BAD_REQUEST", "Request body must be a JSON object");
    }
    const req = payload as Partial<CreateMomentRequest>;
    if (req.visibility !== "DIRECT" && req.visibility !== "PUBLIC") {
      return fail(400, "BAD_REQUEST", "visibility must be DIRECT or PUBLIC");
    }
    if (typeof req.card_origin !== "string" || !ALLOWED_CARD_ORIGINS.has(req.card_origin)) {
      return fail(400, "BAD_REQUEST", "card_origin must be AI, MANUAL, or MOMENT");
    }
    if (typeof req.is_learner_edited !== "boolean") {
      return fail(400, "BAD_REQUEST", "is_learner_edited boolean is required");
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
      return fail(400, "BAD_REQUEST", "term, sense, phonetic, topic, and media_key are required");
    }
    if (
      req.term.trim().length > MAX_MOMENT_SHORT_TEXT_LENGTH ||
      req.phonetic.trim().length > MAX_MOMENT_SHORT_TEXT_LENGTH ||
      req.topic.trim().length > MAX_MOMENT_SHORT_TEXT_LENGTH ||
      req.sense.trim().length > MAX_MOMENT_SENSE_LENGTH
    ) {
      return fail(
        400,
        "BAD_REQUEST",
        "term, phonetic, and topic must be at most 120 characters and sense at most 300 characters",
      );
    }
    if (typeof req.part_of_speech !== "string" || !ALLOWED_PARTS_OF_SPEECH.has(req.part_of_speech)) {
      return fail(400, "BAD_REQUEST", "Invalid part_of_speech");
    }
    if (typeof req.difficulty !== "string" || !ALLOWED_DIFFICULTIES.has(req.difficulty)) {
      return fail(400, "BAD_REQUEST", "Invalid difficulty");
    }
    if (
      typeof req.target_language !== "string" ||
      !ALLOWED_TARGET_LANGUAGES.has(req.target_language)
    ) {
      return fail(400, "BAD_REQUEST", "Invalid target_language");
    }
    if (
      typeof req.native_language !== "string" ||
      !ALLOWED_NATIVE_LANGUAGES.has(req.native_language)
    ) {
      return fail(400, "BAD_REQUEST", "Invalid native_language");
    }

    const media = await this.repository.findMediaUploadByKey(req.media_key);
    if (!media || media.ownerAccountId !== auth.account.accountId || media.scheduledForDeletion) {
      return fail(400, "BAD_REQUEST", "media_key is invalid or does not belong to this account");
    }
    if (await this.repository.hasActiveMomentWithMediaKey(media.mediaKey)) {
      return fail(409, "BAD_REQUEST", "media_key is already in use by another Moment");
    }

    const nowMs = this.nowMs();
    let recipientIds: string[] = [];
    let expiresAtMs: number | null = null;

    if (req.visibility === "PUBLIC") {
      if (req.card_origin === "MANUAL") {
        return fail(
          422,
          "MANUAL_CARD_NOT_ELIGIBLE_FOR_DISCOVER",
          "Manual cards cannot be published publicly to Discover",
        );
      }
      if (req.recipient_account_ids && req.recipient_account_ids.length > 0) {
        return fail(400, "BAD_REQUEST", "recipient_account_ids must be omitted for PUBLIC Moments");
      }
      if (
        auth.account.publicPostingSuspendedUntilMs !== null &&
        auth.account.publicPostingSuspendedUntilMs > nowMs
      ) {
        return fail(
          403,
          "PUBLIC_POSTING_SUSPENDED",
          "Public Moment publishing is temporarily paused due to repeated moderation rejections",
        );
      }
      if (!media.facePlateBlurApplied) {
        return fail(
          422,
          "INVALID_MEDIA_DIMENSIONS",
          "Public Moments require face and license-plate privacy blur on the photo",
        );
      }
    } else {
      if (
        !Array.isArray(req.recipient_account_ids) ||
        req.recipient_account_ids.length === 0 ||
        req.recipient_account_ids.length > CIRCLE_LIMIT
      ) {
        return fail(
          400,
          "BAD_REQUEST",
          "DIRECT Moments require 1 to 20 Circle friend recipient_account_ids",
        );
      }
      const uniqueRecipients = [...new Set(req.recipient_account_ids)];
      for (const recipientId of uniqueRecipients) {
        if (typeof recipientId !== "string" || !isValidUuid(recipientId)) {
          return fail(400, "BAD_REQUEST", "Each recipient_account_id must be a valid UUID");
        }
      }
      const { friendIds, blockedEitherWayIds } = await this.repository.getCircleAndBlockStatus(
        auth.account.accountId,
        uniqueRecipients,
      );
      for (const recipientId of uniqueRecipients) {
        if (!friendIds.has(recipientId) || blockedEitherWayIds.has(recipientId)) {
          return fail(
            422,
            "FORBIDDEN",
            "DirectMoments can only be sent to active friends in your symmetric Circle",
          );
        }
      }
      const ttl: DirectMomentTtl = req.ttl ?? "7d";
      if (!(ttl in ALLOWED_TTLS)) {
        return fail(400, "BAD_REQUEST", "ttl must be 24h, 7d, or 30d");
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

    const moderation = await this.automatedModerator.evaluate({
      request: validatedRequest,
      mediaSha256: media.sha256,
      facePlateBlurApplied: media.facePlateBlurApplied,
      photoUrl: media.photoUrl,
    });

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

    const record: PersistedMomentRecord = {
      momentId,
      senderAccountId: auth.account.accountId,
      senderDisplayName: auth.account.displayName,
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
      withdrawnAtMs: null,
      savesByAccount: {},
    };

    const saved = await this.repository.createMomentWithModerationOutcome({
      moment: record,
      ...(moderation.decision === "REVIEW_REQUIRED"
        ? { openCase: { caseId: randomUUID(), createdAtMs: nowMs } }
        : {}),
      ...(moderationStatus === "REJECTED"
        ? {
            rejectionStrike: {
              accountId: auth.account.accountId,
              nowMs,
              strikeWindowMs: PUBLIC_STRIKE_WINDOW_MS,
              strikeThreshold: PUBLIC_STRIKE_THRESHOLD,
              strikeCaseId: randomUUID(),
            },
          }
        : {}),
    });
    if (!saved.ok) {
      return fail(409, "BAD_REQUEST", "media_key is already in use by another Moment");
    }

    await this.dispatchDirectMomentPushSafely(record);

    return {
      statusCode: 201,
      body: toMomentSummary(record),
    };
  }

  async updateMomentTtl(
    authorizationHeader: string | undefined,
    momentId: string,
    payload: unknown,
  ): Promise<ServiceResult<MomentSummary>> {
    const auth = await this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!isValidUuid(momentId)) {
      return fail(400, "BAD_REQUEST", "momentId must be a valid UUID");
    }
    const record = await this.repository.findMomentById(momentId);
    if (!record || record.withdrawnAtMs !== null) {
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
    const nextExpiresAtMs = record.createdAtMs + ALLOWED_TTLS[ttl];
    await this.repository.updateMomentExpiry(record.momentId, nextExpiresAtMs);
    return {
      statusCode: 200,
      body: toMomentSummary({ ...record, expiresAtMs: nextExpiresAtMs }),
    };
  }

  async withdrawMoment(
    authorizationHeader: string | undefined,
    momentId: string,
  ): Promise<ServiceResult<null>> {
    const auth = await this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!isValidUuid(momentId)) {
      return fail(400, "BAD_REQUEST", "momentId must be a valid UUID");
    }
    const outcome = await this.repository.withdrawMomentAndQueueDelete({
      momentId,
      senderAccountId: auth.account.accountId,
      nowMs: this.nowMs(),
      hardDeleteWindowMs: HARD_DELETE_WINDOW_MS,
      queueId: randomUUID(),
    });
    if (outcome === "NOT_FOUND") {
      return fail(404, "NOT_FOUND", "Moment not found");
    }
    if (outcome === "FORBIDDEN") {
      return fail(403, "FORBIDDEN", "Only the Moment sender can withdraw it");
    }
    return { statusCode: 204, body: null };
  }

  async listInboxMoments(
    authorizationHeader: string | undefined,
    params: { readonly cursor?: string | null; readonly limit?: number } = {},
  ): Promise<ServiceResult<MomentFeedResponse>> {
    const auth = await this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    const limit = Math.min(Math.max(params.limit ?? 20, 1), 50);
    const offset = decodeCursor(params.cursor);
    const page = await this.repository.listInboxMoments({
      recipientAccountId: auth.account.accountId,
      nowMs: this.nowMs(),
      offset,
      limit,
    });
    return {
      statusCode: 200,
      body: {
        items: page.items.map(toMomentSummary),
        next_cursor: page.hasMore ? encodeCursor(offset + limit) : null,
        has_more: page.hasMore,
      },
    };
  }

  async listSentMoments(
    authorizationHeader: string | undefined,
    params: { readonly cursor?: string | null; readonly limit?: number } = {},
  ): Promise<ServiceResult<SentMomentFeedResponse>> {
    const auth = await this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    const limit = Math.min(Math.max(params.limit ?? 20, 1), 50);
    const offset = decodeCursor(params.cursor);
    const page = await this.repository.listSentMoments({
      senderAccountId: auth.account.accountId,
      offset,
      limit,
    });
    const items: SentMomentSummary[] = page.items.map((row) => {
      const summary = toMomentSummary(row.moment);
      if (row.moment.visibility === "DIRECT") {
        const savedByFriends: FriendSaveRecord[] = row.savedByFriends.map((f) => ({
          account_id: f.accountId,
          display_name: f.displayName,
          saved_at_utc: new Date(f.savedAtMs).toISOString(),
        }));
        return {
          moment: summary,
          save_count: row.saveCount,
          saved_by_friends: savedByFriends,
        };
      }
      // F-79: Public Moments report total save_count only; never expose individual saver identities.
      return {
        moment: summary,
        save_count: row.saveCount,
      };
    });

    return {
      statusCode: 200,
      body: {
        items,
        next_cursor: page.hasMore ? encodeCursor(offset + limit) : null,
        has_more: page.hasMore,
      },
    };
  }

  async recordMomentSave(
    authorizationHeader: string | undefined,
    momentId: string,
  ): Promise<ServiceResult<RecordSaveResponse>> {
    const auth = await this.requireAccountSession(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!isValidUuid(momentId)) {
      return fail(400, "BAD_REQUEST", "momentId must be a valid UUID");
    }
    await this.ensureSeedsBootstrapped();
    const record = await this.repository.findMomentById(momentId);
    const nowMs = this.nowMs();
    if (
      !record ||
      record.withdrawnAtMs !== null ||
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
      const [sender, blocked] = await Promise.all([
        this.repository.findAccountById(record.senderAccountId),
        this.repository.isBlockedEitherWay(auth.account.accountId, record.senderAccountId),
      ]);
      if (!sender || sender.status !== "ACTIVE" || sender.deletedAtMs !== null || blocked) {
        return fail(410, "MOMENT_GONE", "Moment is no longer available");
      }
    }
    if (record.visibility === "DIRECT") {
      const isRecipient = record.recipientAccountIds.includes(auth.account.accountId);
      const isFriend =
        record.senderAccountId === null
          ? true
          : await this.repository.areFriends(auth.account.accountId, record.senderAccountId);
      if (!isRecipient || !isFriend) {
        return fail(403, "FORBIDDEN", "Not authorized to save this DirectMoment");
      }
    }

    const { savedAtMs } = await this.repository.recordMomentSave({
      momentId: record.momentId,
      saverAccountId: auth.account.accountId,
      nowMs,
      refreshLastActive: record.visibility === "PUBLIC",
    });

    return {
      statusCode: 200,
      body: {
        moment_id: record.momentId,
        saved: true,
        saved_at_utc: new Date(savedAtMs).toISOString(),
      },
    };
  }

  async updateDiscoverSetting(
    authorizationHeader: string | undefined,
    payload: unknown,
  ): Promise<ServiceResult<DiscoverSettingRequest>> {
    const auth = await this.requireAccountSession(authorizationHeader);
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
    await this.repository.updateAccountDiscoverEnabled(
      auth.account.accountId,
      req.discover_enabled,
      this.nowMs(),
    );
    return {
      statusCode: 200,
      body: { discover_enabled: req.discover_enabled },
    };
  }

  async fetchDiscoverBatch(
    authorizationHeader: string | undefined,
    params: {
      readonly targetLanguage: string | null | undefined;
      readonly cursor?: string | null;
      readonly limit?: number;
    },
  ): Promise<ServiceResult<DiscoverBatchResponse>> {
    const auth = await this.requireAccountSession(authorizationHeader);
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
    await this.ensureSeedsBootstrapped();
    const limit = Math.min(Math.max(params.limit ?? 50, 1), 50);
    const offset = decodeCursor(params.cursor);
    const page = await this.repository.listDiscoverMoments({
      viewerAccountId: auth.account.accountId,
      targetLanguage: params.targetLanguage as TargetLanguageCode,
      nowMs: this.nowMs(),
      inactivityWindowMs: PUBLIC_INACTIVITY_WINDOW_MS,
      offset,
      limit,
    });

    const items: DiscoverMomentItem[] = page.items.map(({ moment, saveCount }) => ({
      moment_id: moment.momentId,
      sender_display_name: moment.senderDisplayName,
      term: moment.term,
      sense: moment.sense,
      part_of_speech: moment.partOfSpeech,
      phonetic: moment.phonetic,
      topic: moment.topic,
      difficulty: moment.difficulty,
      target_language: moment.targetLanguage,
      native_language: moment.nativeLanguage,
      photo_url: moment.photoUrl,
      is_official_seed: moment.isOfficialSeed,
      approved_at_utc: new Date(moment.approvedAtMs ?? moment.createdAtMs).toISOString(),
      save_count: saveCount,
    }));

    return {
      statusCode: 200,
      body: {
        items,
        next_cursor: page.hasMore ? encodeCursor(offset + limit) : null,
        has_more: page.hasMore,
      },
    };
  }

  async createReport(
    authorizationHeader: string | undefined,
    payload: unknown,
  ): Promise<ServiceResult<ReportCreatedResponse>> {
    const auth = await this.requireAccountSession(authorizationHeader);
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

    const reasonCode = req.reason_code as ReportReasonCode;
    if (req.target_type === "MOMENT") {
      const moment = await this.repository.findMomentById(req.target_id);
      if (!moment || !moment.senderAccountId) {
        return fail(404, "NOT_FOUND", "Reported Moment not found");
      }
      if (
        moment.visibility === "DIRECT" &&
        !moment.recipientAccountIds.includes(auth.account.accountId)
      ) {
        return fail(403, "FORBIDDEN", "Not authorized to report this DirectMoment");
      }
      await this.repository.openOrIncrementModerationCase({
        caseId: randomUUID(),
        momentId: moment.momentId,
        senderAccountId: moment.senderAccountId,
        reporterAccountId: auth.account.accountId,
        reasonCode,
        nowMs: this.nowMs(),
      });
    } else {
      const targetAccount = await this.repository.findAccountById(req.target_id);
      if (!targetAccount || targetAccount.status === "DELETED" || targetAccount.deletedAtMs !== null) {
        return fail(404, "NOT_FOUND", "Reported Account not found");
      }
      const latestMomentId =
        (await this.repository.findLatestMomentIdBySender(targetAccount.accountId)) ??
        req.target_id;
      await this.repository.openOrIncrementModerationCase({
        caseId: randomUUID(),
        momentId: latestMomentId,
        senderAccountId: targetAccount.accountId,
        reporterAccountId: auth.account.accountId,
        reasonCode,
        nowMs: this.nowMs(),
      });
    }

    return {
      statusCode: 201,
      body: {
        report_id: randomUUID(),
        queued_for_review: true,
      },
    };
  }

  async blockAccount(
    authorizationHeader: string | undefined,
    payload: unknown,
  ): Promise<ServiceResult<BlockAccountResponse>> {
    const auth = await this.requireAccountSession(authorizationHeader);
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
    const target = await this.repository.findAccountById(req.target_account_id);
    if (!target || target.status === "DELETED" || target.deletedAtMs !== null) {
      return fail(404, "NOT_FOUND", "Target account not found");
    }
    const friendshipSevered = await this.repository.saveBlockAndSeverFriendship(
      auth.account.accountId,
      target.accountId,
      this.nowMs(),
    );
    return {
      statusCode: 201,
      body: {
        blocked_account_id: target.accountId,
        friendship_severed: friendshipSevered,
      },
    };
  }

  async registerPushToken(
    authorizationHeader: string | undefined,
    payload: unknown,
  ): Promise<ServiceResult<RegisterPushTokenResponse>> {
    const auth = await this.requireAccountSession(authorizationHeader);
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
    await this.repository.upsertPushToken(
      auth.account.accountId,
      req.platform as PushPlatform,
      req.token.trim(),
      this.nowMs(),
    );
    return {
      statusCode: 201,
      body: { registered: true },
    };
  }

  async listModerationCases(
    authorizationHeader: string | undefined,
    params: {
      readonly status?: ModerationCaseStatus;
      readonly cursor?: string | null;
      readonly limit?: number;
    } = {},
  ): Promise<ServiceResult<ModerationCaseListResponse>> {
    const auth = await this.requireModerator(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    const statusFilter: ModerationCaseStatus = params.status ?? "OPEN";
    if (statusFilter !== "OPEN" && statusFilter !== "RESOLVED") {
      return fail(400, "BAD_REQUEST", "status must be OPEN or RESOLVED");
    }
    const limit = Math.min(Math.max(params.limit ?? 25, 1), 50);
    const offset = decodeCursor(params.cursor);
    const page = await this.repository.listModerationCases({
      status: statusFilter,
      offset,
      limit,
    });
    return {
      statusCode: 200,
      body: {
        items: page.items.map(toModerationCaseDto),
        next_cursor: page.hasMore ? encodeCursor(offset + limit) : null,
        has_more: page.hasMore,
      },
    };
  }

  async submitModerationDecision(
    authorizationHeader: string | undefined,
    caseId: string,
    payload: unknown,
  ): Promise<ServiceResult<ModerationCase>> {
    const auth = await this.requireModerator(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!isValidUuid(caseId)) {
      return fail(400, "BAD_REQUEST", "caseId must be a valid UUID");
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

    const existing = await this.repository.findModerationCaseById(caseId);
    if (!existing) {
      return fail(404, "NOT_FOUND", "Moderation case not found");
    }

    const decision = req.decision as ModerationDecision;
    const nowMs = this.nowMs();
    const publicReason =
      req.public_reason && req.public_reason.trim().length > 0
        ? req.public_reason.trim()
        : null;

    const auditEntry: ModerationAuditEntry = {
      audit_id: randomUUID(),
      moderator_subject: auth.principal.subject,
      action: "MODERATION_DECISION",
      target_id: existing.caseId,
      detail: `${decision} on moment=${existing.momentId}`,
      audit_notes: req.audit_notes.trim(),
      recorded_at_utc: new Date(nowMs).toISOString(),
    };

    const resolved = await this.repository.resolveModerationCaseAtomic({
      caseId,
      decision,
      publicReason,
      nowMs,
      hardDeleteWindowMs: HARD_DELETE_WINDOW_MS,
      queueId: randomUUID(),
      auditEntry,
    });
    if (resolved.status === "NOT_FOUND") {
      return fail(404, "NOT_FOUND", "Moderation case not found");
    }
    if (resolved.status === "ALREADY_RESOLVED") {
      return fail(409, "BAD_REQUEST", "Moderation case is already resolved");
    }

    return {
      statusCode: 200,
      body: toModerationCaseDto(resolved.record),
    };
  }

  async suspendAccount(
    authorizationHeader: string | undefined,
    accountId: string,
    payload: unknown,
  ): Promise<ServiceResult<AccountSuspensionResponse>> {
    const auth = await this.requireModerator(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!isValidUuid(accountId)) {
      return fail(400, "BAD_REQUEST", "accountId must be a valid UUID");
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
    const auditEntry: ModerationAuditEntry = {
      audit_id: randomUUID(),
      moderator_subject: auth.principal.subject,
      action: "SUSPEND_ACCOUNT",
      target_id: accountId,
      detail: `Suspended: ${req.reason.trim()}`,
      audit_notes: req.audit_notes.trim(),
      recorded_at_utc: new Date(nowMs).toISOString(),
    };
    const outcome = await this.repository.suspendAccountAtomic({
      accountId,
      nowMs,
      hardDeleteWindowMs: HARD_DELETE_WINDOW_MS,
      auditEntry,
    });
    if (outcome === "NOT_FOUND") {
      return fail(404, "NOT_FOUND", "Account not found");
    }
    return {
      statusCode: 200,
      body: {
        account_id: accountId,
        suspended: true,
        moments_withdrawn: true,
        updated_at_utc: new Date(nowMs).toISOString(),
      },
    };
  }

  async unsuspendAccount(
    authorizationHeader: string | undefined,
    accountId: string,
  ): Promise<ServiceResult<AccountSuspensionResponse>> {
    const auth = await this.requireModerator(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    if (!isValidUuid(accountId)) {
      return fail(400, "BAD_REQUEST", "accountId must be a valid UUID");
    }
    const nowMs = this.nowMs();
    const auditEntry: ModerationAuditEntry = {
      audit_id: randomUUID(),
      moderator_subject: auth.principal.subject,
      action: "UNSUSPEND_ACCOUNT",
      target_id: accountId,
      detail: "Suspension lifted",
      audit_notes: "Account reinstated by moderator",
      recorded_at_utc: new Date(nowMs).toISOString(),
    };
    const outcome = await this.repository.unsuspendAccountAtomic({
      accountId,
      nowMs,
      auditEntry,
    });
    if (outcome === "NOT_FOUND") {
      return fail(404, "NOT_FOUND", "Account not found");
    }
    return {
      statusCode: 200,
      body: {
        account_id: accountId,
        suspended: false,
        moments_withdrawn: false,
        updated_at_utc: new Date(nowMs).toISOString(),
      },
    };
  }

  async getModerationAuditLog(
    authorizationHeader: string | undefined,
  ): Promise<ServiceResult<{ readonly entries: readonly ModerationAuditEntry[] }>> {
    const auth = await this.requireModerator(authorizationHeader);
    if ("error" in auth) {
      return auth.error;
    }
    const entries = await this.repository.listModerationAuditLog();
    return {
      statusCode: 200,
      body: { entries },
    };
  }

  /**
   * Sweeps PublicMoments inactive for >= 90 days (no new saves) and schedules 24h hard media delete (F-92).
   */
  async purgeInactivePublicMoments(nowMs?: number): Promise<number> {
    return this.repository.purgeInactivePublicMomentsAtomic({
      nowMs: nowMs ?? this.nowMs(),
      inactivityWindowMs: PUBLIC_INACTIVITY_WINDOW_MS,
      hardDeleteWindowMs: HARD_DELETE_WINDOW_MS,
    });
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
    const dueEntries = await this.repository.listDueMediaHardDeletes(effectiveNowMs, limit);
    const deletedKeys: string[] = [];
    const failures: MediaHardDeleteDrainFailure[] = [];

    for (const entry of dueEntries) {
      try {
        await this.objectStorage.deleteObject(entry.media_key);
        await this.repository.markMediaHardDeleteCompleted(entry.queueId, effectiveNowMs);
        deletedKeys.push(entry.media_key);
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

  async getScheduledMediaHardDeletes(): Promise<readonly MediaHardDeleteEntry[]> {
    const pending = await this.repository.listPendingMediaHardDeletes();
    return pending.map((entry) => ({
      media_key: entry.media_key,
      scheduled_at_utc: entry.scheduled_at_utc,
      purge_deadline_utc: entry.purge_deadline_utc,
      reason: entry.reason,
    }));
  }

  async getRegisteredPushTokens(
    accountId: string,
  ): Promise<Readonly<Partial<Record<PushPlatform, string>>>> {
    const targets = await this.repository.listPushTokensForAccounts([accountId]);
    const result: Partial<Record<PushPlatform, string>> = {};
    for (const target of targets) {
      result[target.platform] = target.token;
    }
    return result;
  }

  async getMomentSnapshots(
    momentIds: readonly string[],
  ): Promise<ReadonlyMap<string, MomentSummary>> {
    const records = await this.repository.findMomentsByIds(momentIds);
    const out = new Map<string, MomentSummary>();
    for (const [id, rec] of records.entries()) {
      out.set(id, toMomentSummary(rec));
    }
    return out;
  }

  async getAccountWarningCount(accountId: string): Promise<number> {
    const account = await this.repository.findAccountById(accountId);
    return account?.warningCount ?? 0;
  }
}
