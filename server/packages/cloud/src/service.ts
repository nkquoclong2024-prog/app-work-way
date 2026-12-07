import { randomUUID } from "node:crypto";
import type {
  LanguageCode,
  Level,
  PronunciationAssessmentContract,
  TargetLanguageCode,
} from "@wordway/contracts";
import {
  CloudInferenceError,
  createDeterministicMultilingualBackend,
  purgeMediaBuffers,
  type CloudInferenceBackend,
} from "./inference.js";
import {
  createStaticStaffBearerVerifier,
  isValidUuid,
  type StaffAuthVerifier,
} from "@wordway/server-auth";
import {
  compareSemver,
  createHmacAttestationVerifier,
  isValidSemver,
  type AppAttestationVerifier,
  type AttestationVerificationContext,
} from "./security.js";
import {
  InMemoryCloudStateStore,
  type CloudStateStore,
} from "./state-store.js";
import type {
  AdminMetricBucket,
  AdminMetricsResponse,
  AdminRuntimeConfig,
  AdminRuntimeConfigResponse,
  CancelAskResponse,
  CloudAskJobInput,
  CloudAskJobResult,
  CloudConfigResponse,
  CloudErrorCode,
  CloudErrorResponse,
  FeedbackAcceptedResponse,
  FeedbackRequest,
  MetricsEndpointName,
} from "./types.js";

export interface DeviceHeaders {
  readonly deviceId: string;
  readonly appVersion: string;
  readonly attestation: string;
  readonly attestationPlatform?: string;
  readonly idempotencyKey?: string;
  readonly clientIp?: string;
}

export interface ServiceResult<T> {
  readonly statusCode: number;
  readonly body: T | CloudErrorResponse;
}

export interface CloudRateLimitConfig {
  readonly perIpLimit: number;
  readonly perDeviceLimit: number;
  readonly windowMs: number;
}

interface AnonymousMetricSample {
  readonly date: string;
  readonly endpoint: MetricsEndpointName;
  readonly modelVersion: string;
  readonly appVersion: string | null;
  readonly latencyMs: number;
  readonly isError: boolean;
  readonly estimatedCostUsd: number;
}

export interface CloudServiceOptions {
  readonly attestationVerifier?: AppAttestationVerifier;
  readonly adminAuthVerifier?: StaffAuthVerifier;
  readonly backend?: CloudInferenceBackend;
  readonly stateStore?: CloudStateStore;
  readonly initialConfig?: AdminRuntimeConfig;
  readonly rateLimits?: Partial<CloudRateLimitConfig>;
  readonly idempotencyTtlSeconds?: number;
  readonly clock?: () => Date;
}

const DEFAULT_RATE_LIMITS: CloudRateLimitConfig = {
  perIpLimit: 120,
  perDeviceLimit: 60,
  windowMs: 60_000,
};

const DEFAULT_IDEMPOTENCY_TTL_SECONDS = 24 * 60 * 60;
const MAX_IN_MEMORY_BUFFER_ENTRIES = 2_000;

const DEFAULT_RUNTIME_CONFIG: AdminRuntimeConfig = {
  default_daily_asks: 30,
  first_day_bonus_asks: 20,
  default_daily_pam: 30,
  min_api_version: "1.0.0",
  min_app_version: "1.0.0",
  max_request_bytes: 5 * 1024 * 1024,
  device_tier_thresholds: {
    android: { tier_a_min_ram_gb: 8, tier_b_min_ram_gb: 6, min_free_storage_mb: 4096 },
    ios: { tier_a_min_ram_gb: 8, tier_b_min_ram_gb: 6, min_free_storage_mb: 4096 },
  },
  model_packs: [
    {
      id: "core-offline-v1",
      tier: "CORE_OFFLINE",
      target_language: null,
      version: "1.0.0",
      size_bytes: 2_588_147_712,
      checksum_sha256: "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
      download_url:
        "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
    },
    {
      id: "core-offline-e4b-v1",
      tier: "CORE_OFFLINE",
      target_language: null,
      version: "1.0.0",
      size_bytes: 3_659_530_240,
      checksum_sha256: "0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0",
      download_url:
        "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
    },
  ],
};

function utcDateKey(now: Date): string {
  return now.toISOString().slice(0, 10);
}

function percentile(values: readonly number[], pct: number): number {
  if (values.length === 0) return 0;
  const sorted = [...values].sort((a, b) => a - b);
  const idx = Math.max(0, Math.min(sorted.length - 1, Math.ceil((pct / 100) * sorted.length) - 1));
  return sorted[idx] ?? 0;
}

/**
 * Stateless, accountless Wordway Cloud service implementing contracts/openapi/cloud-v1.yaml.
 * Enforces mandatory App Attestation, semver checks, per-device daily quotas, Idempotency-Key
 * deduplication, zero-retention media purging, and anonymous Admin metrics (ADR-0003, F-34..F-42).
 */
export class CloudService {
  private readonly attestationVerifier: AppAttestationVerifier;
  private readonly adminAuthVerifier: StaffAuthVerifier;
  private readonly backend: CloudInferenceBackend;
  private readonly stateStore: CloudStateStore;
  private readonly rateLimits: CloudRateLimitConfig;
  private readonly idempotencyTtlSeconds: number;
  private readonly clock: () => Date;

  private runtimeConfig: AdminRuntimeConfig;
  private configUpdatedAtUtc: string;
  private readonly inFlightAsks = new Map<string, AbortController>();
  private readonly anonymousMetrics: AnonymousMetricSample[] = [];
  private readonly storedFeedback: Array<{
    readonly id: string;
    readonly feedbackType: FeedbackRequest["feedback_type"];
    readonly helpful: boolean | null;
    readonly reasonCode: string | null;
    readonly modelVersion: string;
    readonly targetLanguage: TargetLanguageCode;
    readonly processingMode: FeedbackRequest["processing_mode"];
    readonly optionalComment: string | null;
  }> = [];

  constructor(options: CloudServiceOptions = {}) {
    this.attestationVerifier =
      options.attestationVerifier ?? createHmacAttestationVerifier("wordway-dev-attestation-secret");
    this.adminAuthVerifier =
      options.adminAuthVerifier ??
      createStaticStaffBearerVerifier({
        "admin-dev-token": { subject: "admin@wordway.local", role: "ADMIN" },
      });
    this.backend = options.backend ?? createDeterministicMultilingualBackend();
    this.stateStore = options.stateStore ?? new InMemoryCloudStateStore();
    this.rateLimits = {
      perIpLimit: options.rateLimits?.perIpLimit ?? DEFAULT_RATE_LIMITS.perIpLimit,
      perDeviceLimit: options.rateLimits?.perDeviceLimit ?? DEFAULT_RATE_LIMITS.perDeviceLimit,
      windowMs: options.rateLimits?.windowMs ?? DEFAULT_RATE_LIMITS.windowMs,
    };
    this.idempotencyTtlSeconds = options.idempotencyTtlSeconds ?? DEFAULT_IDEMPOTENCY_TTL_SECONDS;
    this.clock = options.clock ?? (() => new Date());
    this.runtimeConfig = options.initialConfig ?? DEFAULT_RUNTIME_CONFIG;
    this.configUpdatedAtUtc = this.clock().toISOString();
  }

  getCurrentRuntimeConfig(): AdminRuntimeConfigResponse {
    return {
      updated_at_utc: this.configUpdatedAtUtc,
      config: this.runtimeConfig,
    };
  }

  async loadRuntimeConfig(): Promise<AdminRuntimeConfigResponse> {
    const persisted = await this.stateStore.getRuntimeConfig();
    if (persisted) {
      this.runtimeConfig = persisted.config;
      this.configUpdatedAtUtc = persisted.updated_at_utc;
      return persisted;
    }
    return this.getCurrentRuntimeConfig();
  }

  async pingStateStore(): Promise<boolean> {
    try {
      return await this.stateStore.ping();
    } catch {
      return false;
    }
  }

  async close(): Promise<void> {
    await this.stateStore.close();
  }

  getStoredFeedbackCount(): number {
    return this.storedFeedback.length;
  }

  getStoredFeedbackSnapshot() {
    return [...this.storedFeedback];
  }

  async getCloudConfig(headers: Partial<DeviceHeaders>): Promise<ServiceResult<CloudConfigResponse>> {
    const startMs = Date.now();
    const activeConfig = (await this.loadRuntimeConfig()).config;
    const authErr = await this.validateDeviceHeaders(headers, false, activeConfig);
    if (authErr) {
      this.recordMetric("/config", "config", headers.appVersion ?? null, Date.now() - startMs, true, 0);
      return authErr;
    }

    const deviceId = (headers.deviceId ?? "").trim().toLowerCase();
    const quota = await this.stateStore.getDailyQuotaStatus(deviceId, activeConfig, this.clock());
    this.recordMetric("/config", "config", headers.appVersion ?? null, Date.now() - startMs, false, 0);

    return {
      statusCode: 200,
      body: {
        min_api_version: activeConfig.min_api_version,
        min_app_version: activeConfig.min_app_version,
        max_request_bytes: activeConfig.max_request_bytes,
        daily_quota: quota,
        device_tier_thresholds: activeConfig.device_tier_thresholds,
        model_packs: activeConfig.model_packs,
      },
    };
  }

  async handleAsk(
    headers: Partial<DeviceHeaders>,
    input: Omit<CloudAskJobInput, "signal">,
    payloadBytes: number,
  ): Promise<ServiceResult<CloudAskJobResult>> {
    const startMs = Date.now();
    try {
      const activeConfig = (await this.loadRuntimeConfig()).config;
      const authErr = await this.validateDeviceHeaders(headers, true, activeConfig);
      if (authErr) {
        this.recordMetric("/asks", "gateway", headers.appVersion ?? null, Date.now() - startMs, true, 0);
        return authErr;
      }

      if (payloadBytes > activeConfig.max_request_bytes) {
        this.recordMetric("/asks", "gateway", headers.appVersion ?? null, Date.now() - startMs, true, 0);
        return errorResult(
          413,
          "PAYLOAD_TOO_LARGE",
          `Payload ${payloadBytes} exceeds max_request_bytes (${activeConfig.max_request_bytes}).`,
        );
      }

      if (!input.questionText?.trim() && (!input.audioBuffer || input.audioBuffer.byteLength === 0)) {
        return errorResult(400, "BAD_REQUEST", "Either question_text or audio is required.");
      }

      const now = this.clock();
      const deviceId = (headers.deviceId ?? "").trim().toLowerCase();
      const idempotencyKey = `${deviceId}:${(headers.idempotencyKey ?? "").trim()}`;
      const cached = await this.stateStore.getIdempotentAsk(idempotencyKey, now);
      if (cached) {
        return { statusCode: 200, body: cached };
      }

      const quotaCheck = await this.stateStore.consumeDailyAskQuota(deviceId, activeConfig, now);
      if (!quotaCheck.allowed) {
        this.recordMetric("/asks", "gateway", headers.appVersion ?? null, Date.now() - startMs, true, 0);
        return errorResult(
          429,
          "QUOTA_EXCEEDED",
          "Daily Cloud Ask quota exceeded (F-40).",
          null,
          quotaCheck.retryAfterSeconds,
        );
      }

      const abortController = new AbortController();
      this.inFlightAsks.set(input.askId, abortController);
      try {
        const result = await this.backend.runAsk({
          ...input,
          signal: abortController.signal,
        });
        await this.stateStore.setIdempotentAsk(
          idempotencyKey,
          result,
          this.idempotencyTtlSeconds,
          now,
        );
        this.recordMetric(
          "/asks",
          result.response.model_version,
          headers.appVersion ?? null,
          Date.now() - startMs,
          false,
          result.estimatedCostUsd,
        );
        return { statusCode: 200, body: result };
      } catch (err) {
        await this.stateStore.refundDailyAskQuota(deviceId, now);
        this.recordMetric("/asks", "inference", headers.appVersion ?? null, Date.now() - startMs, true, 0);
        if (err instanceof CloudInferenceError) {
          return errorResult(err.statusCode, err.code, err.message, null, err.retryAfterSeconds);
        }
        return errorResult(503, "SERVICE_UNAVAILABLE", "GPU inference worker unavailable.", null, 15);
      } finally {
        this.inFlightAsks.delete(input.askId);
      }
    } finally {
      purgeMediaBuffers(input.photoBuffer, input.audioBuffer);
    }
  }

  async cancelAsk(
    headers: Partial<DeviceHeaders>,
    askId: string,
  ): Promise<ServiceResult<CancelAskResponse>> {
    const activeConfig = (await this.loadRuntimeConfig()).config;
    const authErr = await this.validateDeviceHeaders(headers, true, activeConfig);
    if (authErr) {
      return authErr;
    }
    const trimmedAskId = askId.trim();
    if (!trimmedAskId) {
      return errorResult(400, "BAD_REQUEST", "askId path parameter is required.");
    }
    const controller = this.inFlightAsks.get(trimmedAskId);
    const wasInFlight = controller !== undefined;
    if (controller) {
      controller.abort();
      this.inFlightAsks.delete(trimmedAskId);
    }
    return {
      statusCode: 200,
      body: {
        ask_id: trimmedAskId,
        cancelled: wasInFlight,
        media_purged: true,
        purged_at_utc: this.clock().toISOString(),
      },
    };
  }

  async handlePronunciationAssessment(
    headers: Partial<DeviceHeaders>,
    input: {
      readonly referenceTerm: string;
      readonly targetLanguage: TargetLanguageCode;
      readonly nativeLanguage: LanguageCode;
      readonly audioBuffer: Buffer;
    },
  ): Promise<ServiceResult<PronunciationAssessmentContract>> {
    const startMs = Date.now();
    try {
      const activeConfig = (await this.loadRuntimeConfig()).config;
      const authErr = await this.validateDeviceHeaders(headers, true, activeConfig);
      if (authErr) {
        this.recordMetric(
          "/pronunciation-assessments",
          "gateway",
          headers.appVersion ?? null,
          Date.now() - startMs,
          true,
          0,
        );
        return authErr;
      }

      if (!input.referenceTerm.trim()) {
        return errorResult(400, "BAD_REQUEST", "reference_term must be non-empty.");
      }

      const now = this.clock();
      const deviceId = (headers.deviceId ?? "").trim().toLowerCase();
      const idempotencyKey = `${deviceId}:${(headers.idempotencyKey ?? "").trim()}`;
      const cached = await this.stateStore.getIdempotentPam(idempotencyKey, now);
      if (cached) {
        return { statusCode: 200, body: cached };
      }

      const quotaCheck = await this.stateStore.consumeDailyPamQuota(deviceId, activeConfig, now);
      if (!quotaCheck.allowed) {
        this.recordMetric(
          "/pronunciation-assessments",
          "gateway",
          headers.appVersion ?? null,
          Date.now() - startMs,
          true,
          0,
        );
        return errorResult(
          429,
          "QUOTA_EXCEEDED",
          "Daily Cloud PAM quota exceeded.",
          null,
          quotaCheck.retryAfterSeconds,
        );
      }

      try {
        const result = await this.backend.runPronunciationAssessment(input);
        await this.stateStore.setIdempotentPam(
          idempotencyKey,
          result.assessment,
          this.idempotencyTtlSeconds,
          now,
        );
        this.recordMetric(
          "/pronunciation-assessments",
          result.assessment.model_version,
          headers.appVersion ?? null,
          Date.now() - startMs,
          false,
          result.estimatedCostUsd,
        );
        return { statusCode: 200, body: result.assessment };
      } catch (err) {
        await this.stateStore.refundDailyPamQuota(deviceId, now);
        this.recordMetric(
          "/pronunciation-assessments",
          "pam-inference",
          headers.appVersion ?? null,
          Date.now() - startMs,
          true,
          0,
        );
        if (err instanceof CloudInferenceError) {
          return errorResult(err.statusCode, err.code, err.message, null, err.retryAfterSeconds);
        }
        return errorResult(503, "SERVICE_UNAVAILABLE", "PAM worker unavailable.", null, 15);
      }
    } finally {
      purgeMediaBuffers(input.audioBuffer);
    }
  }

  async submitFeedback(
    headers: Partial<DeviceHeaders>,
    payload: FeedbackRequest,
  ): Promise<ServiceResult<FeedbackAcceptedResponse>> {
    const startMs = Date.now();
    const activeConfig = (await this.loadRuntimeConfig()).config;
    const authErr = await this.validateDeviceHeaders(headers, true, activeConfig);
    if (authErr) {
      return authErr;
    }

    const feedbackId = `fb-${randomUUID()}`;
    // F-15 / F-41: strip optional comment unless learner explicitly granted content consent.
    const safeComment =
      payload.include_content_consent && typeof payload.optional_comment === "string"
        ? payload.optional_comment.slice(0, 500)
        : null;

    this.storedFeedback.push({
      id: feedbackId,
      feedbackType: payload.feedback_type,
      helpful: payload.helpful ?? null,
      reasonCode: payload.reason_code ?? null,
      modelVersion: payload.model_version,
      targetLanguage: payload.target_language,
      processingMode: payload.processing_mode,
      optionalComment: safeComment,
    });
    if (this.storedFeedback.length > MAX_IN_MEMORY_BUFFER_ENTRIES) {
      this.storedFeedback.splice(0, this.storedFeedback.length - MAX_IN_MEMORY_BUFFER_ENTRIES);
    }

    this.recordMetric("/feedback", payload.model_version, headers.appVersion ?? null, Date.now() - startMs, false, 0);
    return {
      statusCode: 202,
      body: {
        feedback_id: feedbackId,
        accepted: true,
      },
    };
  }

  async updateAdminRuntimeConfig(
    authorizationHeader: string | undefined,
    idempotencyKey: string | undefined,
    update: AdminRuntimeConfig,
  ): Promise<ServiceResult<AdminRuntimeConfigResponse>> {
    const adminErr = await this.validateAdminAuth(authorizationHeader);
    if (adminErr) return adminErr;

    if (!idempotencyKey || idempotencyKey.trim().length < 8) {
      return errorResult(400, "BAD_REQUEST", "Valid Idempotency-Key header (>= 8 chars) is required.");
    }
    if (
      update.default_daily_asks < 1 ||
      update.first_day_bonus_asks < 0 ||
      update.default_daily_pam < 1 ||
      update.max_request_bytes < 1024 ||
      !isValidSemver(update.min_app_version) ||
      !isValidSemver(update.min_api_version)
    ) {
      return errorResult(400, "BAD_REQUEST", "Invalid AdminRuntimeConfigUpdateRequest values.");
    }

    const updated: AdminRuntimeConfigResponse = {
      updated_at_utc: this.clock().toISOString(),
      config: update,
    };
    this.runtimeConfig = updated.config;
    this.configUpdatedAtUtc = updated.updated_at_utc;
    await this.stateStore.setRuntimeConfig(updated);
    return {
      statusCode: 200,
      body: updated,
    };
  }

  async getAdminMetrics(
    authorizationHeader: string | undefined,
    query: {
      readonly fromDate: string;
      readonly toDate: string;
      readonly appVersion?: string;
      readonly modelVersion?: string;
      readonly endpoint?: MetricsEndpointName;
    },
  ): Promise<ServiceResult<AdminMetricsResponse>> {
    const adminErr = await this.validateAdminAuth(authorizationHeader);
    if (adminErr) return adminErr;

    if (!/^\d{4}-\d{2}-\d{2}$/.test(query.fromDate) || !/^\d{4}-\d{2}-\d{2}$/.test(query.toDate)) {
      return errorResult(400, "BAD_REQUEST", "from_date and to_date must be YYYY-MM-DD.");
    }

    const filtered = this.anonymousMetrics.filter((sample) => {
      if (sample.date < query.fromDate || sample.date > query.toDate) return false;
      if (query.appVersion && sample.appVersion !== query.appVersion) return false;
      if (query.modelVersion && sample.modelVersion !== query.modelVersion) return false;
      if (query.endpoint && sample.endpoint !== query.endpoint) return false;
      return true;
    });

    const grouped = new Map<string, AnonymousMetricSample[]>();
    for (const sample of filtered) {
      const key = `${sample.date}|${sample.endpoint}|${sample.modelVersion}|${sample.appVersion ?? ""}`;
      const list = grouped.get(key);
      if (list) {
        list.push(sample);
      } else {
        grouped.set(key, [sample]);
      }
    }

    const buckets: AdminMetricBucket[] = [];
    for (const samples of grouped.values()) {
      const first = samples[0];
      if (!first) continue;
      const total = samples.length;
      const errors = samples.filter((s) => s.isError).length;
      const latencies = samples.map((s) => s.latencyMs);
      const totalCost = samples.reduce((acc, s) => acc + s.estimatedCostUsd, 0);
      buckets.push({
        date: first.date,
        endpoint: first.endpoint,
        model_version: first.modelVersion,
        app_version: first.appVersion,
        total_requests: total,
        error_rate: Number((errors / total).toFixed(4)),
        p50_latency_ms: percentile(latencies, 50),
        p90_latency_ms: percentile(latencies, 90),
        estimated_cost_per_request_usd: Number((totalCost / total).toFixed(6)),
      });
    }

    return { statusCode: 200, body: { buckets } };
  }

  private async validateAdminAuth(
    authorizationHeader: string | undefined,
  ): Promise<ServiceResult<never> | null> {
    if (!authorizationHeader) {
      return errorResult(401, "ATTESTATION_REQUIRED", "Missing InternalAdminSso Bearer token.");
    }
    const principal = await this.adminAuthVerifier.verify(authorizationHeader);
    if (!principal) {
      return errorResult(401, "ATTESTATION_INVALID", "Invalid or expired Admin Bearer token.");
    }
    if (principal.role !== "ADMIN") {
      return errorResult(403, "FORBIDDEN", "Endpoint requires ADMIN role (F-42).");
    }
    return null;
  }

  private async validateDeviceHeaders(
    headers: Partial<DeviceHeaders>,
    requireIdempotencyKey: boolean,
    activeConfig: AdminRuntimeConfig,
  ): Promise<ServiceResult<never> | null> {
    const now = this.clock();
    const clientIp = headers.clientIp?.trim();
    if (clientIp) {
      const ipLimit = await this.stateStore.checkRateLimit(
        `ip:${clientIp}`,
        this.rateLimits.perIpLimit,
        this.rateLimits.windowMs,
        now,
      );
      if (!ipLimit.allowed) {
        return errorResult(
          429,
          "RATE_LIMITED",
          "IP rate limit exceeded; retry after backoff (EC-25).",
          null,
          ipLimit.retryAfterSeconds,
        );
      }
    }

    const deviceId = headers.deviceId?.trim() ?? "";
    const appVersion = headers.appVersion?.trim() ?? "";
    const attestation = headers.attestation?.trim() ?? "";

    if (!deviceId || !appVersion || !attestation) {
      return errorResult(
        401,
        "ATTESTATION_REQUIRED",
        "X-Device-Id, X-App-Version, and X-App-Attestation headers are mandatory (ADR-0003).",
      );
    }
    if (!isValidUuid(deviceId)) {
      return errorResult(400, "BAD_REQUEST", "X-Device-Id must be a valid UUID.");
    }
    if (!isValidSemver(appVersion)) {
      return errorResult(400, "BAD_REQUEST", "X-App-Version must be valid semver.");
    }
    if (requireIdempotencyKey) {
      const key = headers.idempotencyKey?.trim() ?? "";
      if (key.length < 8 || key.length > 128) {
        return errorResult(400, "BAD_REQUEST", "Idempotency-Key header (8..128 chars) is required.");
      }
    }

    const attestContext: AttestationVerificationContext = {
      ...(headers.attestationPlatform ? { platform: headers.attestationPlatform } : {}),
      ...(appVersion ? { appVersion } : {}),
      ...(clientIp ? { clientIp } : {}),
    };
    const attestResult = await this.attestationVerifier.verify(deviceId, attestation, attestContext);
    if (!attestResult.valid) {
      return errorResult(
        403,
        "ATTESTATION_INVALID",
        attestResult.reason ?? "Platform App Attestation failed (ADR-0003).",
      );
    }

    if (compareSemver(appVersion, activeConfig.min_app_version) < 0) {
      return errorResult(
        426,
        "API_VERSION_UNSUPPORTED",
        `App version ${appVersion} is below min_app_version ${activeConfig.min_app_version}.`,
        activeConfig.min_app_version,
      );
    }

    const normalizedDeviceId = deviceId.toLowerCase();
    const deviceLimit = await this.stateStore.checkRateLimit(
      `device:${normalizedDeviceId}`,
      this.rateLimits.perDeviceLimit,
      this.rateLimits.windowMs,
      now,
    );
    if (!deviceLimit.allowed) {
      return errorResult(
        429,
        "RATE_LIMITED",
        "Device rate limit exceeded; retry after backoff (EC-25).",
        null,
        deviceLimit.retryAfterSeconds,
      );
    }

    return null;
  }

  private recordMetric(
    endpoint: MetricsEndpointName,
    modelVersion: string,
    appVersion: string | null,
    latencyMs: number,
    isError: boolean,
    estimatedCostUsd: number,
  ): void {
    this.anonymousMetrics.push({
      date: utcDateKey(this.clock()),
      endpoint,
      modelVersion,
      appVersion,
      latencyMs: Math.max(0, latencyMs),
      isError,
      estimatedCostUsd,
    });
    if (this.anonymousMetrics.length > MAX_IN_MEMORY_BUFFER_ENTRIES) {
      this.anonymousMetrics.splice(0, this.anonymousMetrics.length - MAX_IN_MEMORY_BUFFER_ENTRIES);
    }
  }
}

function errorResult(
  statusCode: number,
  code: CloudErrorCode,
  message: string,
  minSupportedAppVersion: string | null = null,
  retryAfterSeconds: number | null = null,
): ServiceResult<never> {
  return {
    statusCode,
    body: {
      code,
      message,
      min_supported_app_version: minSupportedAppVersion,
      retry_after_seconds: retryAfterSeconds,
    },
  };
}

export function isValidTargetLanguage(value: string): value is TargetLanguageCode {
  return value === "en" || value === "ja" || value === "ko" || value === "zh" || value === "fr";
}

export function isValidLanguageCode(value: string): value is LanguageCode {
  return value === "vi" || isValidTargetLanguage(value);
}

export function isValidLevel(value: string): value is Level {
  return value === "A1" || value === "A2" || value === "B1" || value === "B2" || value === "C1";
}
