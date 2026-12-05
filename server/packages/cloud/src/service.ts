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
  compareSemver,
  createHmacAttestationVerifier,
  createStaticAdminBearerVerifier,
  isValidSemver,
  isValidUuid,
  type AdminAuthVerifier,
  type AppAttestationVerifier,
} from "./security.js";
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
  DailyQuotaStatus,
  FeedbackAcceptedResponse,
  FeedbackRequest,
  MetricsEndpointName,
} from "./types.js";

export interface DeviceHeaders {
  readonly deviceId: string;
  readonly appVersion: string;
  readonly attestation: string;
  readonly idempotencyKey?: string;
}

export interface ServiceResult<T> {
  readonly statusCode: number;
  readonly body: T | CloudErrorResponse;
}

interface DeviceQuotaUsage {
  readonly dayUtc: string;
  readonly firstSeenDayUtc: string;
  asksUsed: number;
  pamUsed: number;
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
  readonly adminAuthVerifier?: AdminAuthVerifier;
  readonly backend?: CloudInferenceBackend;
  readonly initialConfig?: AdminRuntimeConfig;
  readonly clock?: () => Date;
}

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
      size_bytes: 3_221_225_472,
      checksum_sha256: "0".repeat(64),
      download_url: "https://cdn.wordway.app/models/core-offline-v1.bin",
    },
  ],
};

function utcDateKey(now: Date): string {
  return now.toISOString().slice(0, 10);
}

function nextUtcMidnightIso(now: Date): string {
  const next = new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), now.getUTCDate() + 1));
  return next.toISOString();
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
  private readonly adminAuthVerifier: AdminAuthVerifier;
  private readonly backend: CloudInferenceBackend;
  private readonly clock: () => Date;

  private runtimeConfig: AdminRuntimeConfig;
  private configUpdatedAtUtc: string;
  private readonly deviceUsage = new Map<string, DeviceQuotaUsage>();
  private readonly idempotencyAskCache = new Map<string, CloudAskJobResult>();
  private readonly idempotencyPamCache = new Map<string, PronunciationAssessmentContract>();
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
      createStaticAdminBearerVerifier({
        "admin-dev-token": { subject: "admin@wordway.local", role: "ADMIN" },
      });
    this.backend = options.backend ?? createDeterministicMultilingualBackend();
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

  getStoredFeedbackCount(): number {
    return this.storedFeedback.length;
  }

  getStoredFeedbackSnapshot() {
    return [...this.storedFeedback];
  }

  async getCloudConfig(headers: Partial<DeviceHeaders>): Promise<ServiceResult<CloudConfigResponse>> {
    const startMs = Date.now();
    const authErr = await this.validateDeviceHeaders(headers, false);
    if (authErr) {
      this.recordMetric("/config", "config", headers.appVersion ?? null, Date.now() - startMs, true, 0);
      return authErr;
    }

    const deviceId = (headers.deviceId ?? "").trim().toLowerCase();
    const quota = this.computeQuotaStatus(deviceId);
    this.recordMetric("/config", "config", headers.appVersion ?? null, Date.now() - startMs, false, 0);

    return {
      statusCode: 200,
      body: {
        min_api_version: this.runtimeConfig.min_api_version,
        min_app_version: this.runtimeConfig.min_app_version,
        max_request_bytes: this.runtimeConfig.max_request_bytes,
        daily_quota: quota,
        device_tier_thresholds: this.runtimeConfig.device_tier_thresholds,
        model_packs: this.runtimeConfig.model_packs,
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
      const authErr = await this.validateDeviceHeaders(headers, true);
      if (authErr) {
        this.recordMetric("/asks", "gateway", headers.appVersion ?? null, Date.now() - startMs, true, 0);
        return authErr;
      }

      if (payloadBytes > this.runtimeConfig.max_request_bytes) {
        this.recordMetric("/asks", "gateway", headers.appVersion ?? null, Date.now() - startMs, true, 0);
        return errorResult(
          413,
          "PAYLOAD_TOO_LARGE",
          `Payload ${payloadBytes} exceeds max_request_bytes (${this.runtimeConfig.max_request_bytes}).`,
        );
      }

      if (!input.questionText?.trim() && (!input.audioBuffer || input.audioBuffer.byteLength === 0)) {
        return errorResult(400, "BAD_REQUEST", "Either question_text or audio is required.");
      }

      const deviceId = (headers.deviceId ?? "").trim().toLowerCase();
      const idempotencyKey = `${deviceId}:${(headers.idempotencyKey ?? "").trim()}`;
      const cached = this.idempotencyAskCache.get(idempotencyKey);
      if (cached) {
        return { statusCode: 200, body: cached };
      }

      const quota = this.computeQuotaStatus(deviceId);
      if (quota.asks_remaining <= 0) {
        this.recordMetric("/asks", "gateway", headers.appVersion ?? null, Date.now() - startMs, true, 0);
        return errorResult(429, "QUOTA_EXCEEDED", "Daily Cloud Ask quota exceeded (F-40).", null, 3600);
      }

      const abortController = new AbortController();
      this.inFlightAsks.set(input.askId, abortController);
      try {
        const result = await this.backend.runAsk({
          ...input,
          signal: abortController.signal,
        });
        this.incrementAskUsage(deviceId);
        this.idempotencyAskCache.set(idempotencyKey, result);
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
    const authErr = await this.validateDeviceHeaders(headers, true);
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
      const authErr = await this.validateDeviceHeaders(headers, true);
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

      const deviceId = (headers.deviceId ?? "").trim().toLowerCase();
      const idempotencyKey = `${deviceId}:${(headers.idempotencyKey ?? "").trim()}`;
      const cached = this.idempotencyPamCache.get(idempotencyKey);
      if (cached) {
        return { statusCode: 200, body: cached };
      }

      const quota = this.computeQuotaStatus(deviceId);
      if (quota.pam_remaining <= 0) {
        this.recordMetric(
          "/pronunciation-assessments",
          "gateway",
          headers.appVersion ?? null,
          Date.now() - startMs,
          true,
          0,
        );
        return errorResult(429, "QUOTA_EXCEEDED", "Daily Cloud PAM quota exceeded.", null, 3600);
      }

      try {
        const result = await this.backend.runPronunciationAssessment(input);
        this.incrementPamUsage(deviceId);
        this.idempotencyPamCache.set(idempotencyKey, result.assessment);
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
    const authErr = await this.validateDeviceHeaders(headers, true);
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

    this.recordMetric("/feedback", payload.model_version, headers.appVersion ?? null, Date.now() - startMs, false, 0);
    return {
      statusCode: 202,
      body: {
        feedback_id: feedbackId,
        accepted: true,
      },
    };
  }

  updateAdminRuntimeConfig(
    authorizationHeader: string | undefined,
    idempotencyKey: string | undefined,
    update: AdminRuntimeConfig,
  ): ServiceResult<AdminRuntimeConfigResponse> {
    const adminErr = this.validateAdminAuth(authorizationHeader);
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

    this.runtimeConfig = update;
    this.configUpdatedAtUtc = this.clock().toISOString();
    return {
      statusCode: 200,
      body: {
        updated_at_utc: this.configUpdatedAtUtc,
        config: this.runtimeConfig,
      },
    };
  }

  getAdminMetrics(
    authorizationHeader: string | undefined,
    query: {
      readonly fromDate: string;
      readonly toDate: string;
      readonly appVersion?: string;
      readonly modelVersion?: string;
      readonly endpoint?: MetricsEndpointName;
    },
  ): ServiceResult<AdminMetricsResponse> {
    const adminErr = this.validateAdminAuth(authorizationHeader);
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

  private validateAdminAuth(authorizationHeader: string | undefined): ServiceResult<never> | null {
    if (!authorizationHeader) {
      return errorResult(401, "ATTESTATION_REQUIRED", "Missing InternalAdminSso Bearer token.");
    }
    const principal = this.adminAuthVerifier.verify(authorizationHeader);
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
  ): Promise<ServiceResult<never> | null> {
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

    const attestResult = await this.attestationVerifier.verify(deviceId, attestation);
    if (!attestResult.valid) {
      return errorResult(
        403,
        "ATTESTATION_INVALID",
        attestResult.reason ?? "Platform App Attestation failed (ADR-0003).",
      );
    }

    if (compareSemver(appVersion, this.runtimeConfig.min_app_version) < 0) {
      return errorResult(
        426,
        "API_VERSION_UNSUPPORTED",
        `App version ${appVersion} is below min_app_version ${this.runtimeConfig.min_app_version}.`,
        this.runtimeConfig.min_app_version,
      );
    }

    return null;
  }

  private getOrInitUsage(deviceId: string): DeviceQuotaUsage {
    const today = utcDateKey(this.clock());
    const existing = this.deviceUsage.get(deviceId);
    if (!existing) {
      const created: DeviceQuotaUsage = {
        dayUtc: today,
        firstSeenDayUtc: today,
        asksUsed: 0,
        pamUsed: 0,
      };
      this.deviceUsage.set(deviceId, created);
      return created;
    }
    if (existing.dayUtc !== today) {
      const reset: DeviceQuotaUsage = {
        dayUtc: today,
        firstSeenDayUtc: existing.firstSeenDayUtc,
        asksUsed: 0,
        pamUsed: 0,
      };
      this.deviceUsage.set(deviceId, reset);
      return reset;
    }
    return existing;
  }

  private computeQuotaStatus(deviceId: string): DailyQuotaStatus {
    const now = this.clock();
    const usage = this.getOrInitUsage(deviceId);
    const isFirstDay = usage.dayUtc === usage.firstSeenDayUtc;
    const bonus = isFirstDay ? this.runtimeConfig.first_day_bonus_asks : 0;
    const asksLimit = this.runtimeConfig.default_daily_asks + bonus;
    const pamLimit = this.runtimeConfig.default_daily_pam;

    return {
      asks_limit: asksLimit,
      asks_remaining: Math.max(0, asksLimit - usage.asksUsed),
      first_day_bonus_asks: bonus,
      pam_limit: pamLimit,
      pam_remaining: Math.max(0, pamLimit - usage.pamUsed),
      resets_at_utc: nextUtcMidnightIso(now),
    };
  }

  private incrementAskUsage(deviceId: string): void {
    const usage = this.getOrInitUsage(deviceId);
    usage.asksUsed += 1;
  }

  private incrementPamUsage(deviceId: string): void {
    const usage = this.getOrInitUsage(deviceId);
    usage.pamUsed += 1;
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
