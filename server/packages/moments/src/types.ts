import type {
  CardOrigin,
  Difficulty,
  LanguageCode,
  PartOfSpeech,
  TargetLanguageCode,
} from "@wordway/contracts";

export type AuthProvider = "EMAIL_OTP" | "GOOGLE" | "APPLE";

export type MomentVisibility = "DIRECT" | "PUBLIC";

export type DirectMomentTtl = "24h" | "7d" | "30d";

export type ModerationStatus = "PENDING" | "APPROVED" | "REJECTED" | "HIDDEN";

export type MomentsErrorCode =
  | "BAD_REQUEST"
  | "UNAUTHORIZED"
  | "FORBIDDEN"
  | "NOT_FOUND"
  | "ACCOUNT_NOT_FOUND"
  | "ACCOUNT_ALREADY_EXISTS"
  | "AGE_GATE_UNDER_16"
  | "ACCOUNT_SUSPENDED"
  | "CIRCLE_LIMIT_REACHED"
  | "MANUAL_CARD_NOT_ELIGIBLE_FOR_DISCOVER"
  | "PUBLIC_POSTING_SUSPENDED"
  | "DISCOVER_NOT_ENABLED"
  | "MOMENT_GONE"
  | "INVALID_MEDIA_DIMENSIONS"
  | "UNSUPPORTED_MEDIA_TYPE"
  | "RATE_LIMITED"
  | "INTERNAL_ERROR";

export interface MomentsErrorResponse {
  readonly code: MomentsErrorCode;
  readonly message: string;
}

export interface CreateAccountRequest {
  readonly auth_provider: AuthProvider;
  readonly provider_token: string;
  readonly provider_nonce?: string;
  readonly display_name: string;
  readonly date_of_birth: string;
  readonly age_attested_16_plus: true;
}

export interface CreateSessionRequest {
  readonly auth_provider: AuthProvider;
  readonly provider_token: string;
  readonly provider_nonce?: string;
}

export interface RefreshSessionRequest {
  readonly refresh_token: string;
}

export interface SignOutSessionResponse {
  readonly signed_out: true;
}

export interface AccountSummary {
  readonly account_id: string;
  readonly display_name: string;
  readonly discover_enabled: boolean;
  readonly circle_count: number;
  readonly circle_limit: 20;
  readonly created_at_utc: string;
}

export interface AuthSessionResponse {
  readonly access_token: string;
  readonly refresh_token: string;
  readonly expires_at_utc: string;
  readonly account: AccountSummary;
}

export interface DeleteAccountResponse {
  readonly deleted: true;
  readonly media_hard_delete_within_hours: 24;
}

export interface FriendInviteResponse {
  readonly invite_code: string;
  readonly invite_url: string;
  readonly expires_at_utc: string;
}

export interface FriendshipResponse {
  readonly friendship_id: string;
  readonly friend_account_id: string;
  readonly friend_display_name: string;
  readonly created_at_utc: string;
  readonly circle_count: number;
  readonly circle_limit: 20;
}

export interface MediaUploadRequest {
  readonly content_type: "image/webp" | "image/jpeg";
  readonly width_px: number;
  readonly height_px: number;
  readonly is_square: true;
  readonly byte_size: number;
  readonly sha256: string;
  readonly exif_stripped: true;
  readonly face_plate_blur_applied: boolean;
}

export interface MediaUploadResponse {
  readonly media_key: string;
  readonly upload_url: string;
  readonly expires_at_utc: string;
}

export interface CreateMomentRequest {
  readonly visibility: MomentVisibility;
  readonly card_origin: CardOrigin;
  readonly is_learner_edited: boolean;
  readonly term: string;
  readonly sense: string;
  readonly part_of_speech: PartOfSpeech;
  readonly phonetic: string;
  readonly topic: string;
  readonly difficulty: Difficulty;
  readonly target_language: TargetLanguageCode;
  readonly native_language: LanguageCode;
  readonly media_key: string;
  readonly recipient_account_ids?: readonly string[];
  readonly ttl?: DirectMomentTtl;
}

export interface UpdateMomentRequest {
  readonly ttl: DirectMomentTtl;
}

export interface MomentSummary {
  readonly moment_id: string;
  readonly sender_account_id: string | null;
  readonly sender_display_name: string;
  readonly visibility: MomentVisibility;
  readonly term: string;
  readonly sense: string;
  readonly part_of_speech: PartOfSpeech;
  readonly phonetic: string;
  readonly topic: string;
  readonly difficulty: Difficulty;
  readonly target_language: TargetLanguageCode;
  readonly native_language: LanguageCode;
  readonly photo_url: string;
  readonly moderation_status: ModerationStatus;
  readonly rejection_reason?: string | null;
  readonly is_official_seed: boolean;
  readonly created_at_utc: string;
  readonly expires_at_utc?: string | null;
}

export interface FriendSaveRecord {
  readonly account_id: string;
  readonly display_name: string;
  readonly saved_at_utc: string;
}

export interface SentMomentSummary {
  readonly moment: MomentSummary;
  readonly save_count: number;
  readonly saved_by_friends?: readonly FriendSaveRecord[];
}

export interface MomentFeedResponse {
  readonly items: readonly MomentSummary[];
  readonly next_cursor?: string | null;
  readonly has_more: boolean;
}

export interface SentMomentFeedResponse {
  readonly items: readonly SentMomentSummary[];
  readonly next_cursor?: string | null;
  readonly has_more: boolean;
}

export interface RecordSaveResponse {
  readonly moment_id: string;
  readonly saved: true;
  readonly saved_at_utc: string;
}

export interface DiscoverSettingRequest {
  readonly discover_enabled: boolean;
}

export interface DiscoverMomentItem {
  readonly moment_id: string;
  readonly sender_display_name: string;
  readonly term: string;
  readonly sense: string;
  readonly part_of_speech: PartOfSpeech;
  readonly phonetic: string;
  readonly topic: string;
  readonly difficulty: Difficulty;
  readonly target_language: TargetLanguageCode;
  readonly native_language: LanguageCode;
  readonly photo_url: string;
  readonly is_official_seed: boolean;
  readonly approved_at_utc: string;
  readonly save_count: number;
}

export interface DiscoverBatchResponse {
  readonly items: readonly DiscoverMomentItem[];
  readonly next_cursor?: string | null;
  readonly has_more: boolean;
}

export type ReportTargetType = "MOMENT" | "ACCOUNT";

export type ReportReasonCode =
  | "SPAM_OR_SCAM"
  | "INAPPROPRIATE_IMAGE"
  | "HARASSMENT_OR_HATE"
  | "PERSONAL_DATA_EXPOSURE"
  | "NON_LEARNING_CONTENT"
  | "OTHER";

export interface CreateReportRequest {
  readonly target_type: ReportTargetType;
  readonly target_id: string;
  readonly reason_code: ReportReasonCode;
  readonly details?: string | null;
}

export interface ReportCreatedResponse {
  readonly report_id: string;
  readonly queued_for_review: true;
}

export interface BlockAccountRequest {
  readonly target_account_id: string;
}

export interface BlockAccountResponse {
  readonly blocked_account_id: string;
  readonly friendship_severed: boolean;
}

export type PushPlatform = "ANDROID_FCM" | "IOS_APNS";

export interface RegisterPushTokenRequest {
  readonly platform: PushPlatform;
  readonly token: string;
}

export interface RegisterPushTokenResponse {
  readonly registered: true;
}

export type ModerationCaseStatus = "OPEN" | "RESOLVED";

export type ModerationDecision = "APPROVE" | "HIDE_MOMENT" | "WARN_ACCOUNT";

export interface ModerationCase {
  readonly case_id: string;
  readonly moment_id: string;
  readonly sender_account_id: string;
  readonly status: ModerationCaseStatus;
  readonly report_count: number;
  readonly decision?: ModerationDecision | null;
  readonly public_reason?: string | null;
  readonly created_at_utc: string;
  readonly resolved_at_utc?: string | null;
}

export interface ModerationCaseListResponse {
  readonly items: readonly ModerationCase[];
  readonly next_cursor?: string | null;
  readonly has_more: boolean;
}

export interface ModerationDecisionRequest {
  readonly decision: ModerationDecision;
  readonly public_reason?: string | null;
  readonly audit_notes: string;
}

export interface SuspendAccountRequest {
  readonly reason: string;
  readonly audit_notes: string;
}

export interface AccountSuspensionResponse {
  readonly account_id: string;
  readonly suspended: boolean;
  readonly moments_withdrawn: boolean;
  readonly updated_at_utc: string;
}

export interface ModerationAuditEntry {
  readonly audit_id: string;
  readonly moderator_subject: string;
  readonly action: "MODERATION_DECISION" | "SUSPEND_ACCOUNT" | "UNSUSPEND_ACCOUNT";
  readonly target_id: string;
  readonly detail: string;
  readonly audit_notes: string;
  readonly recorded_at_utc: string;
}

export interface MediaHardDeleteEntry {
  readonly media_key: string;
  readonly scheduled_at_utc: string;
  readonly purge_deadline_utc: string;
  readonly reason:
    | "MOMENT_WITHDRAWN"
    | "ACCOUNT_DELETED"
    | "ACCOUNT_SUSPENDED"
    | "MODERATION_HIDDEN"
    | "PUBLIC_INACTIVE_90D";
}

export interface MediaHardDeleteDrainFailure {
  readonly queue_id: string;
  readonly media_key: string;
  readonly error: string;
}

export interface MediaHardDeleteDrainResult {
  readonly checked: number;
  readonly deleted: number;
  readonly failed: number;
  readonly deleted_keys: readonly string[];
  readonly failures: readonly MediaHardDeleteDrainFailure[];
}

export interface ServiceResult<T> {
  readonly statusCode: number;
  readonly body: T | MomentsErrorResponse;
  readonly headers?: Readonly<Record<string, string>>;
}
