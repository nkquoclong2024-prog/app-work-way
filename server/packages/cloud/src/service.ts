import { createHash, randomUUID } from "node:crypto";
import type {
  LanguageCode,
  Level,
  ModelPackTier,
  ProcessingMode,
  PronunciationAssessmentContract,
  TargetLanguageCode,
} from "@wordway/contracts";
import {
  CloudInferenceError,
  createDeterministicBackend,
  purgeMediaBuffers,
} from "./inference.js";
import type { CloudInferenceBackend } from "./inference.js";
import { isValidUuid } from "@wordway/server-auth";
import type { StaffAuthVerifier } from "@wordway/server-auth";
import { compareSemver, isValidSemver } from "./security.js";
import type {
  AppAttestationVerifier,
  AttestationVerificationContext,
  AttestationVerificationResult,
} from "./security.js";
import { DEFAULT_DAILY_SPEECH_LIMIT, InMemoryCloudStateStore } from "./state-store.js";
import type { CloudStateStore } from "./state-store.js";
import type {
  AdminMetricBucket,
  AdminMetricsResponse,
  AdminRuntimeConfig,
  AdminRuntimeConfigResponse,
  CancelAskResponse,
  CloudAsrBackendKind,
  CloudAskJobInput,
  CloudAskJobResult,
  CloudConfigResponse,
  CloudErrorCode,
  CloudErrorResponse,
  CloudSpeechSynthesizeJobInput,
  CloudSpeechSynthesizeJobResult,
  CloudSpeechTranscribeJobInput,
  CloudTtsBackendKind,
  FeedbackAcceptedResponse,
  FeedbackRequest,
  FeedbackType,
  MetricsEndpointName,
  ModelPackManifest,
  PlatformDeviceTierThreshold,
  SpeechTranscribeResponse,
} from "./types.js";

export interface DeviceHeaders {
  readonly deviceId: string;
  readonly appVersion: string;
  readonly attestation: string;
  readonly attestationPlatform?: string;
  readonly idempotencyKey?: string;
  readonly clientIp?: string;
}

export interface AskExecutionOptions {
  readonly signal?: AbortSignal;
  readonly preAuthorized?: boolean;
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

const FAIL_CLOSED_ATTESTATION_VERIFIER: AppAttestationVerifier = {
  verify(): AttestationVerificationResult {
    return { valid: false, reason: "App attestation verifier is not configured." };
  },
};

const FAIL_CLOSED_ADMIN_VERIFIER: StaffAuthVerifier = {
  verify(): null {
    return null;
  },
};

const DEFAULT_RUNTIME_CONFIG: AdminRuntimeConfig = {
  default_daily_asks: 30,
  first_day_bonus_asks: 20,
  default_daily_pam: 30,
  default_daily_speech: DEFAULT_DAILY_SPEECH_LIMIT,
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

function hashSpeechSynthesizeRequest(
  trimmedText: string,
  input: Omit<CloudSpeechSynthesizeJobInput, "signal">,
): string {
  return createHash("sha256")
    .update(
      JSON.stringify({
        text: trimmedText,
        language: input.language,
        speech_rate: input.speechRate,
        voice_id: input.voiceId?.trim() ?? null,
        tts_backend: input.ttsBackend ?? null,
      }),
    )
    .digest("hex");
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
    this.attestationVerifier = options.attestationVerifier ?? FAIL_CLOSED_ATTESTATION_VERIFIER;
    this.adminAuthVerifier = options.adminAuthVerifier ?? FAIL_CLOSED_ADMIN_VERIFIER;
    this.backend = options.backend ?? createDeterministicBackend();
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

  async authorizeDeviceRequest(
    headers: Partial<DeviceHeaders>,
    requireIdempotencyKey: boolean,
    endpoint?: MetricsEndpointName,
  ): Promise<ServiceResult<never> | null> {
    const startMs = Date.now();
    const activeConfig = (await this.loadRuntimeConfig()).config;
    const authErr = await this.validateDeviceHeaders(headers, requireIdempotencyKey, activeConfig);
    if (authErr && endpoint) {
      this.recordMetric(endpoint, "gateway", headers.appVersion ?? null, Date.now() - startMs, true, 0);
    }
    return authErr;
  }

  async handleAsk(
    headers: Partial<DeviceHeaders>,
    input: Omit<CloudAskJobInput, "signal">,
    payloadBytes: number,
    options: AskExecutionOptions = {},
  ): Promise<ServiceResult<CloudAskJobResult>> {
    const startMs = Date.now();
    try {
      const activeConfig = (await this.loadRuntimeConfig()).config;
      if (!options.preAuthorized) {
        const authErr = await this.validateDeviceHeaders(headers, true, activeConfig);
        if (authErr) {
          this.recordMetric("/asks", "gateway", headers.appVersion ?? null, Date.now() - startMs, true, 0);
          return authErr;
        }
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

      const inFlightKey = `${deviceId}:${input.askId}`;
      const abortController = new AbortController();
      const combinedSignal = options.signal
        ? AbortSignal.any([abortController.signal, options.signal])
        : abortController.signal;
      this.inFlightAsks.set(inFlightKey, abortController);
      try {
        if (combinedSignal.aborted) {
          throw new CloudInferenceError(499, "SERVICE_UNAVAILABLE", "Ask cancelled before inference");
        }
        const result = await this.backend.runAsk({
          ...input,
          signal: combinedSignal,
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
        this.inFlightAsks.delete(inFlightKey);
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
    const deviceId = (headers.deviceId ?? "").trim().toLowerCase();
    const ownKey = `${deviceId}:${trimmedAskId}`;
    const controller = this.inFlightAsks.get(ownKey);
    if (controller) {
      controller.abort();
      this.inFlightAsks.delete(ownKey);
      return {
        statusCode: 200,
        body: {
          ask_id: trimmedAskId,
          cancelled: true,
          media_purged: true,
          purged_at_utc: this.clock().toISOString(),
        },
      };
    }

    const ownedByOtherDevice = [...this.inFlightAsks.keys()].some(
      (key) => key !== ownKey && key.endsWith(`:${trimmedAskId}`),
    );
    if (ownedByOtherDevice) {
      return errorResult(404, "BAD_REQUEST", "In-flight Ask not found for this device.");
    }

    return {
      statusCode: 200,
      body: {
        ask_id: trimmedAskId,
        cancelled: false,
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
    options: AskExecutionOptions = {},
  ): Promise<ServiceResult<PronunciationAssessmentContract>> {
    const startMs = Date.now();
    try {
      const activeConfig = (await this.loadRuntimeConfig()).config;
      if (!options.preAuthorized) {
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
        const result = await this.backend.runPronunciationAssessment({
          ...input,
          ...(options.signal ? { signal: options.signal } : {}),
        });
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

  private async prepareSpeechEndpointRequest(
    endpoint: "/speech/transcribe" | "/speech/synthesize",
    headers: Partial<DeviceHeaders>,
    payloadBytes: number,
    preAuthorized: boolean,
    startMs: number,
  ): Promise<
    | { readonly ok: false; readonly error: ServiceResult<never> }
    | {
        readonly ok: true;
        readonly activeConfig: AdminRuntimeConfig;
        readonly deviceId: string;
        readonly idempotencyKey: string;
        readonly now: Date;
      }
  > {
    const activeConfig = (await this.loadRuntimeConfig()).config;
    if (!preAuthorized) {
      const authErr = await this.validateDeviceHeaders(headers, true, activeConfig);
      if (authErr) {
        this.recordMetric(
          endpoint,
          "gateway",
          headers.appVersion ?? null,
          Date.now() - startMs,
          true,
          0,
        );
        return { ok: false, error: authErr };
      }
    }

    if (payloadBytes > activeConfig.max_request_bytes) {
      this.recordMetric(
        endpoint,
        "gateway",
        headers.appVersion ?? null,
        Date.now() - startMs,
        true,
        0,
      );
      return {
        ok: false,
        error: errorResult(
          413,
          "PAYLOAD_TOO_LARGE",
          `Payload ${payloadBytes} exceeds max_request_bytes (${activeConfig.max_request_bytes}).`,
        ),
      };
    }

    const now = this.clock();
    const deviceId = (headers.deviceId ?? "").trim().toLowerCase();
    const idempotencyKey = `${deviceId}:${(headers.idempotencyKey ?? "").trim()}`;
    return { ok: true, activeConfig, deviceId, idempotencyKey, now };
  }

  private async executeMeteredSpeechBackend<TRaw, TBody>(params: {
    readonly endpoint: "/speech/transcribe" | "/speech/synthesize";
    readonly errorModelLabel: "speech-asr" | "speech-tts";
    readonly unavailableMessage: string;
    readonly appVersion: string | null;
    readonly deviceId: string;
    readonly activeConfig: AdminRuntimeConfig;
    readonly now: Date;
    readonly startMs: number;
    readonly consumeQuota: boolean;
    readonly run: () => Promise<TRaw>;
    readonly onSuccess: (result: TRaw) => Promise<{
      readonly body: TBody;
      readonly modelVersion: string;
      readonly estimatedCostUsd: number;
    }>;
  }): Promise<ServiceResult<TBody>> {
    if (params.consumeQuota) {
      const quotaCheck = await this.stateStore.consumeDailySpeechQuota(
        params.deviceId,
        params.activeConfig,
        params.now,
      );
      if (!quotaCheck.allowed) {
        this.recordMetric(
          params.endpoint,
          "gateway",
          params.appVersion,
          Date.now() - params.startMs,
          true,
          0,
        );
        return errorResult(
          429,
          "QUOTA_EXCEEDED",
          "Daily Cloud speech quota exceeded.",
          null,
          quotaCheck.retryAfterSeconds,
        );
      }
    }

    try {
      const result = await params.run();
      const handled = await params.onSuccess(result);
      this.recordMetric(
        params.endpoint,
        handled.modelVersion,
        params.appVersion,
        Date.now() - params.startMs,
        false,
        handled.estimatedCostUsd,
      );
      return { statusCode: 200, body: handled.body };
    } catch (err) {
      if (params.consumeQuota) {
        await this.stateStore.refundDailySpeechQuota(params.deviceId, params.now);
      }
      this.recordMetric(
        params.endpoint,
        params.errorModelLabel,
        params.appVersion,
        Date.now() - params.startMs,
        true,
        0,
      );
      if (err instanceof CloudInferenceError) {
        return errorResult(err.statusCode, err.code, err.message, null, err.retryAfterSeconds);
      }
      return errorResult(503, "SERVICE_UNAVAILABLE", params.unavailableMessage, null, 15);
    }
  }

  async handleSpeechTranscribe(
    headers: Partial<DeviceHeaders>,
    input: Omit<CloudSpeechTranscribeJobInput, "signal">,
    payloadBytes: number,
    options: AskExecutionOptions = {},
  ): Promise<ServiceResult<SpeechTranscribeResponse>> {
    const startMs = Date.now();
    try {
      const prepared = await this.prepareSpeechEndpointRequest(
        "/speech/transcribe",
        headers,
        payloadBytes,
        options.preAuthorized === true,
        startMs,
      );
      if (!prepared.ok) {
        return prepared.error;
      }

      if (input.audioBuffer.byteLength === 0) {
        return errorResult(400, "BAD_REQUEST", "Non-empty audio payload is required.");
      }

      const cached = await this.stateStore.getIdempotentSpeechTranscribe(
        prepared.idempotencyKey,
        prepared.now,
      );
      if (cached) {
        return { statusCode: 200, body: cached };
      }

      return await this.executeMeteredSpeechBackend({
        endpoint: "/speech/transcribe",
        errorModelLabel: "speech-asr",
        unavailableMessage: "Speech ASR worker unavailable.",
        appVersion: headers.appVersion ?? null,
        deviceId: prepared.deviceId,
        activeConfig: prepared.activeConfig,
        now: prepared.now,
        startMs,
        consumeQuota: true,
        run: () =>
          this.backend.runSpeechTranscribe({
            ...input,
            ...(options.signal ? { signal: options.signal } : {}),
          }),
        onSuccess: async (result) => {
          await this.stateStore.setIdempotentSpeechTranscribe(
            prepared.idempotencyKey,
            result.response,
            this.idempotencyTtlSeconds,
            prepared.now,
          );
          return {
            body: result.response,
            modelVersion: result.response.model_version,
            estimatedCostUsd: result.estimatedCostUsd,
          };
        },
      });
    } finally {
      purgeMediaBuffers(input.audioBuffer);
    }
  }

  async handleSpeechSynthesize(
    headers: Partial<DeviceHeaders>,
    input: Omit<CloudSpeechSynthesizeJobInput, "signal">,
    payloadBytes: number,
    options: AskExecutionOptions = {},
  ): Promise<ServiceResult<CloudSpeechSynthesizeJobResult>> {
    const startMs = Date.now();
    const prepared = await this.prepareSpeechEndpointRequest(
      "/speech/synthesize",
      headers,
      payloadBytes,
      options.preAuthorized === true,
      startMs,
    );
    if (!prepared.ok) {
      return prepared.error;
    }

    const trimmedText = input.text.trim();
    if (!trimmedText || trimmedText.length > 600) {
      return errorResult(
        400,
        "BAD_REQUEST",
        "text must be non-empty and at most 600 characters.",
      );
    }
    if (!Number.isFinite(input.speechRate) || input.speechRate < 0.5 || input.speechRate > 1.5) {
      return errorResult(400, "BAD_REQUEST", "speech_rate must be between 0.5 and 1.5.");
    }
    if (
      input.voiceId !== undefined &&
      input.voiceId !== null &&
      (input.voiceId.trim().length === 0 || input.voiceId.length > 64)
    ) {
      return errorResult(400, "BAD_REQUEST", "voice_id must be 1..64 non-blank characters.");
    }

    const requestHash = hashSpeechSynthesizeRequest(trimmedText, input);
    const existingRecord = await this.stateStore.getIdempotentSpeechSynthesize(
      prepared.idempotencyKey,
      prepared.now,
    );
    if (existingRecord && existingRecord.requestHash !== requestHash) {
      return errorResult(
        400,
        "BAD_REQUEST",
        "Idempotency-Key reused with different speech synthesize request parameters.",
      );
    }

    const isQuotaIdempotentReplay = existingRecord !== null;
    return this.executeMeteredSpeechBackend({
      endpoint: "/speech/synthesize",
      errorModelLabel: "speech-tts",
      unavailableMessage: "Speech TTS worker unavailable.",
      appVersion: headers.appVersion ?? null,
      deviceId: prepared.deviceId,
      activeConfig: prepared.activeConfig,
      now: prepared.now,
      startMs,
      consumeQuota: !isQuotaIdempotentReplay,
      run: () =>
        this.backend.runSpeechSynthesize({
          ...input,
          text: trimmedText,
          ...(options.signal ? { signal: options.signal } : {}),
        }),
      onSuccess: async (result) => {
        if (!isQuotaIdempotentReplay) {
          // ADR-0003 zero-retention: persist ONLY non-media metadata (never WAV/audio bytes).
          await this.stateStore.setIdempotentSpeechSynthesize(
            prepared.idempotencyKey,
            {
              statusCode: 200,
              requestHash,
              backendKind: result.backendKind,
              modelVersion: result.modelVersion,
            },
            this.idempotencyTtlSeconds,
            prepared.now,
          );
        }
        return {
          body: isQuotaIdempotentReplay ? { ...result, estimatedCostUsd: 0 } : result,
          modelVersion: result.modelVersion,
          estimatedCostUsd: isQuotaIdempotentReplay ? 0 : result.estimatedCostUsd,
        };
      },
    });
  }

  async submitFeedback(
    headers: Partial<DeviceHeaders>,
    rawPayload: unknown,
  ): Promise<ServiceResult<FeedbackAcceptedResponse>> {
    const startMs = Date.now();
    const activeConfig = (await this.loadRuntimeConfig()).config;
    const authErr = await this.validateDeviceHeaders(headers, true, activeConfig);
    if (authErr) {
      return authErr;
    }

    const payload = parseFeedbackPayload(rawPayload);
    if (!payload) {
      return errorResult(400, "BAD_REQUEST", "Invalid FeedbackRequest payload.");
    }

    const now = this.clock();
    const deviceId = (headers.deviceId ?? "").trim().toLowerCase();
    const idempotencyKey = `${deviceId}:${(headers.idempotencyKey ?? "").trim()}`;
    const cached = await this.stateStore.getIdempotentFeedback(idempotencyKey, now);
    if (cached) {
      return { statusCode: 202, body: cached };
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

    const response: FeedbackAcceptedResponse = {
      feedback_id: feedbackId,
      accepted: true,
    };
    await this.stateStore.setIdempotentFeedback(
      idempotencyKey,
      response,
      this.idempotencyTtlSeconds,
      now,
    );

    this.recordMetric("/feedback", payload.model_version, headers.appVersion ?? null, Date.now() - startMs, false, 0);
    return {
      statusCode: 202,
      body: response,
    };
  }

  async updateAdminRuntimeConfig(
    authorizationHeader: string | undefined,
    idempotencyKey: string | undefined,
    rawUpdate: unknown,
  ): Promise<ServiceResult<AdminRuntimeConfigResponse>> {
    const adminErr = await this.validateAdminAuth(authorizationHeader);
    if (adminErr) return adminErr;

    const trimmedKey = idempotencyKey?.trim() ?? "";
    if (trimmedKey.length < 8 || trimmedKey.length > 128) {
      return errorResult(400, "BAD_REQUEST", "Valid Idempotency-Key header (8..128 chars) is required.");
    }

    const update = parseAdminRuntimeConfig(rawUpdate);
    if (!update) {
      return errorResult(400, "BAD_REQUEST", "Invalid AdminRuntimeConfigUpdateRequest values.");
    }

    const now = this.clock();
    const cached = await this.stateStore.getIdempotentAdminConfig(trimmedKey, now);
    if (cached) {
      return { statusCode: 200, body: cached };
    }

    const updated: AdminRuntimeConfigResponse = {
      updated_at_utc: now.toISOString(),
      config: update,
    };
    this.runtimeConfig = updated.config;
    this.configUpdatedAtUtc = updated.updated_at_utc;
    await this.stateStore.setRuntimeConfig(updated);
    await this.stateStore.setIdempotentAdminConfig(
      trimmedKey,
      updated,
      this.idempotencyTtlSeconds,
      now,
    );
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

export function isValidCloudAsrBackend(value: string): value is CloudAsrBackendKind {
  return value === "parakeet_vi" || value === "zipformer_vi" || value === "whisper_base";
}

export function isValidCloudTtsBackend(value: string): value is CloudTtsBackendKind {
  return value === "supertonic3" || value === "vieneu_nano";
}

const FEEDBACK_ALLOWED_KEYS = new Set([
  "feedback_type",
  "helpful",
  "reason_code",
  "model_version",
  "target_language",
  "processing_mode",
  "include_content_consent",
  "optional_comment",
]);

const ADMIN_CONFIG_ALLOWED_KEYS = new Set([
  "default_daily_asks",
  "first_day_bonus_asks",
  "default_daily_pam",
  "default_daily_speech",
  "min_api_version",
  "min_app_version",
  "max_request_bytes",
  "device_tier_thresholds",
  "model_packs",
]);

const PLATFORM_THRESHOLD_KEYS = new Set([
  "tier_a_min_ram_gb",
  "tier_b_min_ram_gb",
  "min_free_storage_mb",
]);

const MODEL_PACK_KEYS = new Set([
  "id",
  "tier",
  "target_language",
  "version",
  "size_bytes",
  "checksum_sha256",
  "download_url",
]);

const SHA256_HEX_REGEX = /^[0-9a-f]{64}$/;

function isPlainRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function hasOnlyAllowedKeys(obj: Record<string, unknown>, allowed: ReadonlySet<string>): boolean {
  return Object.keys(obj).every((k) => allowed.has(k));
}

function isValidHttpUri(value: string): boolean {
  try {
    const parsed = new URL(value);
    return parsed.protocol === "http:" || parsed.protocol === "https:";
  } catch {
    return false;
  }
}

function parseFeedbackType(value: unknown): FeedbackType | null {
  return value === "RESPONSE_HELPFUL" ||
    value === "RESPONSE_REPORT" ||
    value === "PRONUNCIATION_DISPUTE"
    ? value
    : null;
}

function parseProcessingMode(value: unknown): ProcessingMode | null {
  return value === "OFFLINE" || value === "CLOUD" ? value : null;
}

function parseModelPackTier(value: unknown): ModelPackTier | null {
  return value === "CORE_OFFLINE" ||
    value === "TARGET_LANGUAGE" ||
    value === "PRONUNCIATION_PAM"
    ? value
    : null;
}

function parseFeedbackPayload(raw: unknown): FeedbackRequest | null {
  if (!isPlainRecord(raw) || !hasOnlyAllowedKeys(raw, FEEDBACK_ALLOWED_KEYS)) {
    return null;
  }
  const feedbackType = parseFeedbackType(raw["feedback_type"]);
  const modelVersion = raw["model_version"];
  const targetLanguage = raw["target_language"];
  const processingMode = parseProcessingMode(raw["processing_mode"]);
  const includeContentConsent = raw["include_content_consent"];
  const helpful = raw["helpful"];
  const reasonCode = raw["reason_code"];
  const optionalComment = raw["optional_comment"];

  if (
    !feedbackType ||
    typeof modelVersion !== "string" ||
    modelVersion.trim().length === 0 ||
    typeof targetLanguage !== "string" ||
    !isValidTargetLanguage(targetLanguage) ||
    !processingMode ||
    typeof includeContentConsent !== "boolean"
  ) {
    return null;
  }
  if (helpful !== undefined && helpful !== null && typeof helpful !== "boolean") {
    return null;
  }
  if (reasonCode !== undefined && reasonCode !== null && typeof reasonCode !== "string") {
    return null;
  }
  if (
    optionalComment !== undefined &&
    optionalComment !== null &&
    (typeof optionalComment !== "string" || optionalComment.length > 500)
  ) {
    return null;
  }

  return {
    feedback_type: feedbackType,
    model_version: modelVersion,
    target_language: targetLanguage,
    processing_mode: processingMode,
    include_content_consent: includeContentConsent,
    ...(helpful !== undefined ? { helpful } : {}),
    ...(reasonCode !== undefined ? { reason_code: reasonCode } : {}),
    ...(optionalComment !== undefined ? { optional_comment: optionalComment } : {}),
  };
}

function parsePlatformThreshold(raw: unknown): PlatformDeviceTierThreshold | null {
  if (!isPlainRecord(raw) || !hasOnlyAllowedKeys(raw, PLATFORM_THRESHOLD_KEYS)) {
    return null;
  }
  const tierA = raw["tier_a_min_ram_gb"];
  const tierB = raw["tier_b_min_ram_gb"];
  const minStorage = raw["min_free_storage_mb"];
  if (
    typeof tierA !== "number" ||
    !Number.isFinite(tierA) ||
    tierA <= 0 ||
    typeof tierB !== "number" ||
    !Number.isFinite(tierB) ||
    tierB <= 0 ||
    typeof minStorage !== "number" ||
    !Number.isInteger(minStorage) ||
    minStorage < 512
  ) {
    return null;
  }
  return {
    tier_a_min_ram_gb: tierA,
    tier_b_min_ram_gb: tierB,
    min_free_storage_mb: minStorage,
  };
}

function parseModelPackManifest(raw: unknown): ModelPackManifest | null {
  if (!isPlainRecord(raw) || !hasOnlyAllowedKeys(raw, MODEL_PACK_KEYS)) {
    return null;
  }
  const id = raw["id"];
  const tier = parseModelPackTier(raw["tier"]);
  const targetLangRaw = raw["target_language"];
  const version = raw["version"];
  const sizeBytes = raw["size_bytes"];
  const checksum = raw["checksum_sha256"];
  const downloadUrl = raw["download_url"];
  if (
    typeof id !== "string" ||
    id.trim().length === 0 ||
    !tier ||
    typeof version !== "string" ||
    version.trim().length === 0 ||
    typeof sizeBytes !== "number" ||
    !Number.isInteger(sizeBytes) ||
    sizeBytes < 1 ||
    typeof checksum !== "string" ||
    !SHA256_HEX_REGEX.test(checksum) ||
    typeof downloadUrl !== "string" ||
    !isValidHttpUri(downloadUrl)
  ) {
    return null;
  }
  let targetLanguage: TargetLanguageCode | null = null;
  if (targetLangRaw !== undefined && targetLangRaw !== null) {
    if (typeof targetLangRaw !== "string" || !isValidTargetLanguage(targetLangRaw)) {
      return null;
    }
    targetLanguage = targetLangRaw;
  }
  return {
    id,
    tier,
    target_language: targetLanguage,
    version,
    size_bytes: sizeBytes,
    checksum_sha256: checksum,
    download_url: downloadUrl,
  };
}

function parseAdminRuntimeConfig(raw: unknown): AdminRuntimeConfig | null {
  if (!isPlainRecord(raw) || !hasOnlyAllowedKeys(raw, ADMIN_CONFIG_ALLOWED_KEYS)) {
    return null;
  }
  const dailyAsks = raw["default_daily_asks"];
  const bonusAsks = raw["first_day_bonus_asks"];
  const dailyPam = raw["default_daily_pam"];
  const dailySpeechRaw = raw["default_daily_speech"];
  const minApi = raw["min_api_version"];
  const minApp = raw["min_app_version"];
  const maxBytes = raw["max_request_bytes"];
  const thresholds = raw["device_tier_thresholds"];
  const packsRaw = raw["model_packs"];

  if (
    typeof dailyAsks !== "number" ||
    !Number.isInteger(dailyAsks) ||
    dailyAsks < 1 ||
    typeof bonusAsks !== "number" ||
    !Number.isInteger(bonusAsks) ||
    bonusAsks < 0 ||
    typeof dailyPam !== "number" ||
    !Number.isInteger(dailyPam) ||
    dailyPam < 1 ||
    (dailySpeechRaw !== undefined &&
      (typeof dailySpeechRaw !== "number" ||
        !Number.isInteger(dailySpeechRaw) ||
        dailySpeechRaw < 1)) ||
    typeof minApi !== "string" ||
    !isValidSemver(minApi) ||
    typeof minApp !== "string" ||
    !isValidSemver(minApp) ||
    typeof maxBytes !== "number" ||
    !Number.isInteger(maxBytes) ||
    maxBytes < 1024 ||
    !isPlainRecord(thresholds) ||
    Object.keys(thresholds).length !== 2 ||
    !Array.isArray(packsRaw)
  ) {
    return null;
  }

  const android = parsePlatformThreshold(thresholds["android"]);
  const ios = parsePlatformThreshold(thresholds["ios"]);
  if (!android || !ios) {
    return null;
  }

  const modelPacks: ModelPackManifest[] = [];
  for (const item of packsRaw) {
    const parsedPack = parseModelPackManifest(item);
    if (!parsedPack) {
      return null;
    }
    modelPacks.push(parsedPack);
  }

  return {
    default_daily_asks: dailyAsks,
    first_day_bonus_asks: bonusAsks,
    default_daily_pam: dailyPam,
    default_daily_speech: dailySpeechRaw ?? DEFAULT_DAILY_SPEECH_LIMIT,
    min_api_version: minApi,
    min_app_version: minApp,
    max_request_bytes: maxBytes,
    device_tier_thresholds: { android, ios },
    model_packs: modelPacks,
  };
}
