import type {
  CardCandidateContract,
  LanguageCode,
  Level,
  ModelPackTier,
  ProcessingMode,
  PronunciationAssessmentContract,
  ResponseContract,
  TargetLanguageCode,
} from "@wordway/contracts";

export type CloudErrorCode =
  | "BAD_REQUEST"
  | "ATTESTATION_REQUIRED"
  | "ATTESTATION_INVALID"
  | "API_VERSION_UNSUPPORTED"
  | "PAYLOAD_TOO_LARGE"
  | "POLICY_VIOLATION"
  | "QUOTA_EXCEEDED"
  | "RATE_LIMITED"
  | "AUDIO_QUALITY_LOW"
  | "WORD_MISMATCH"
  | "OUT_OF_LEXICON"
  | "LANGUAGE_NOT_CALIBRATED"
  | "SERVICE_UNAVAILABLE"
  | "FORBIDDEN";

export interface CloudErrorResponse {
  readonly code: CloudErrorCode;
  readonly message: string;
  readonly min_supported_app_version?: string | null;
  readonly retry_after_seconds?: number | null;
}

export interface PlatformDeviceTierThreshold {
  readonly tier_a_min_ram_gb: number;
  readonly tier_b_min_ram_gb: number;
  readonly min_free_storage_mb: number;
}

export interface DeviceTierThresholds {
  readonly android: PlatformDeviceTierThreshold;
  readonly ios: PlatformDeviceTierThreshold;
}

export interface ModelPackManifest {
  readonly id: string;
  readonly tier: ModelPackTier;
  readonly target_language: TargetLanguageCode | null;
  readonly version: string;
  readonly size_bytes: number;
  readonly checksum_sha256: string;
  readonly download_url: string;
}

export interface DailyQuotaStatus {
  readonly asks_limit: number;
  readonly asks_remaining: number;
  readonly first_day_bonus_asks: number;
  readonly pam_limit: number;
  readonly pam_remaining: number;
  readonly resets_at_utc: string;
}

export interface CloudConfigResponse {
  readonly min_api_version: string;
  readonly min_app_version: string;
  readonly max_request_bytes: number;
  readonly daily_quota: DailyQuotaStatus;
  readonly device_tier_thresholds: DeviceTierThresholds;
  readonly model_packs: readonly ModelPackManifest[];
}

export interface AdminRuntimeConfig {
  readonly default_daily_asks: number;
  readonly first_day_bonus_asks: number;
  readonly default_daily_pam: number;
  readonly min_api_version: string;
  readonly min_app_version: string;
  readonly max_request_bytes: number;
  readonly device_tier_thresholds: DeviceTierThresholds;
  readonly model_packs: readonly ModelPackManifest[];
}

export interface AdminRuntimeConfigResponse {
  readonly updated_at_utc: string;
  readonly config: AdminRuntimeConfig;
}

export type MetricsEndpointName =
  | "/asks"
  | "/pronunciation-assessments"
  | "/config"
  | "/feedback";

export interface AdminMetricBucket {
  readonly date: string;
  readonly endpoint: MetricsEndpointName;
  readonly model_version: string;
  readonly app_version: string | null;
  readonly total_requests: number;
  readonly error_rate: number;
  readonly p50_latency_ms: number;
  readonly p90_latency_ms: number;
  readonly estimated_cost_per_request_usd: number;
}

export interface AdminMetricsResponse {
  readonly buckets: readonly AdminMetricBucket[];
}

export interface CancelAskResponse {
  readonly ask_id: string;
  readonly cancelled: boolean;
  readonly media_purged: true;
  readonly purged_at_utc: string;
}

export type FeedbackType =
  | "RESPONSE_HELPFUL"
  | "RESPONSE_REPORT"
  | "PRONUNCIATION_DISPUTE";

export interface FeedbackRequest {
  readonly feedback_type: FeedbackType;
  readonly helpful?: boolean | null;
  readonly reason_code?: string | null;
  readonly model_version: string;
  readonly target_language: TargetLanguageCode;
  readonly processing_mode: ProcessingMode;
  readonly include_content_consent: boolean;
  readonly optional_comment?: string | null;
}

export interface FeedbackAcceptedResponse {
  readonly feedback_id: string;
  readonly accepted: true;
}

export interface CloudAskJobInput {
  readonly askId: string;
  readonly nativeLanguage: LanguageCode;
  readonly targetLanguage: TargetLanguageCode;
  readonly level: Level;
  readonly questionText?: string;
  readonly scenarioId?: string;
  readonly sessionContext?: string;
  readonly batterySaver: boolean;
  readonly photoBuffer?: Buffer;
  readonly audioBuffer?: Buffer;
  readonly signal?: AbortSignal;
}

export interface CloudAskJobResult {
  readonly response: ResponseContract;
  readonly cardCandidates: readonly CardCandidateContract[];
  readonly estimatedCostUsd: number;
}

export interface CloudPamJobInput {
  readonly referenceTerm: string;
  readonly targetLanguage: TargetLanguageCode;
  readonly nativeLanguage: LanguageCode;
  readonly audioBuffer: Buffer;
  readonly signal?: AbortSignal;
}

export interface CloudPamJobResult {
  readonly assessment: PronunciationAssessmentContract;
  readonly estimatedCostUsd: number;
}
