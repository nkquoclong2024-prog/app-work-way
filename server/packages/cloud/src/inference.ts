import { createContractValidator } from "@wordway/contracts";
import type {
  CardCandidateContract,
  ContractValidator,
  LanguageCode,
  Level,
  PronunciationAssessmentContract,
  ResponseContract,
  TargetLanguageCode,
} from "@wordway/contracts";
import type { FetchLike } from "@wordway/server-auth";
import type {
  AsrBackendKind,
  CloudAskJobInput,
  CloudAskJobResult,
  CloudErrorCode,
  CloudPamJobInput,
  CloudPamJobResult,
  CloudSpeechSynthesizeJobInput,
  CloudSpeechSynthesizeJobResult,
  CloudSpeechTranscribeJobInput,
  CloudSpeechTranscribeJobResult,
  SpeechTranscribeResponse,
  TtsBackendKind,
} from "./types.js";

export class CloudInferenceError extends Error {
  readonly statusCode: number;
  readonly code: CloudErrorCode;
  readonly retryAfterSeconds: number | null;

  constructor(
    statusCode: number,
    code: CloudErrorCode,
    message: string,
    retryAfterSeconds: number | null = null,
  ) {
    super(message);
    this.statusCode = statusCode;
    this.code = code;
    this.retryAfterSeconds = retryAfterSeconds;
  }
}

export interface CloudInferenceBackend {
  runAsk(input: CloudAskJobInput): Promise<CloudAskJobResult>;
  runPronunciationAssessment(input: CloudPamJobInput): Promise<CloudPamJobResult>;
  runSpeechTranscribe(input: CloudSpeechTranscribeJobInput): Promise<CloudSpeechTranscribeJobResult>;
  runSpeechSynthesize(input: CloudSpeechSynthesizeJobInput): Promise<CloudSpeechSynthesizeJobResult>;
}

interface TargetWordFixture {
  readonly term: string;
  readonly canonical: string;
  readonly phonetic: string;
  readonly sense: string;
  readonly exampleTarget: string;
  readonly exampleNative: string;
  readonly topic: string;
}

const MULTILINGUAL_DEFAULTS: Readonly<Record<TargetLanguageCode, TargetWordFixture>> = {
  en: {
    term: "cup",
    canonical: "cup",
    phonetic: "/kʌp/",
    sense: "cái cốc, tách",
    exampleTarget: "Could I have a cup of tea, please?",
    exampleNative: "Cho tôi xin một tách trà nhé?",
    topic: "Dining",
  },
  ja: {
    term: "お茶",
    canonical: "お茶",
    phonetic: "ocha",
    sense: "trà",
    exampleTarget: "温かいお茶をください。",
    exampleNative: "Cho tôi một ly trà nóng nhé.",
    topic: "Dining",
  },
  ko: {
    term: "커피",
    canonical: "커피",
    phonetic: "keopi",
    sense: "cà phê",
    exampleTarget: "아이스 커피 한 잔 주세요.",
    exampleNative: "Cho tôi một ly cà phê đá nhé.",
    topic: "Cafe",
  },
  zh: {
    term: "茶杯",
    canonical: "茶杯",
    phonetic: "chábēi",
    sense: "tách trà",
    exampleTarget: "请给我一个干净的茶杯。",
    exampleNative: "Làm ơn cho tôi một tách trà sạch.",
    topic: "Dining",
  },
  fr: {
    term: "tasse",
    canonical: "tasse",
    phonetic: "/tas/",
    sense: "cái tách",
    exampleTarget: "Je voudrais une tasse de café.",
    exampleNative: "Tôi muốn một tách cà phê.",
    topic: "Cafe",
  },
};

const NATIVE_LEVEL_LABELS: Readonly<
  Record<TargetLanguageCode, Readonly<Record<Level, string>>>
> = {
  en: { A1: "A1", A2: "A2", B1: "B1", B2: "B2", C1: "C1" },
  fr: { A1: "A1", A2: "A2", B1: "B1", B2: "B2", C1: "C1" },
  ja: { A1: "JLPT N5", A2: "JLPT N4", B1: "JLPT N3", B2: "JLPT N2", C1: "JLPT N1" },
  ko: { A1: "TOPIK 1", A2: "TOPIK 2", B1: "TOPIK 3", B2: "TOPIK 4", C1: "TOPIK 5–6" },
  zh: { A1: "HSK 1", A2: "HSK 2", B1: "HSK 3", B2: "HSK 4", C1: "HSK 5" },
};

export function formatNativeLevel(targetLanguage: TargetLanguageCode, level: Level): string {
  return NATIVE_LEVEL_LABELS[targetLanguage][level];
}

const POLICY_BLOCK_TERMS = ["[policy-violation]", "malware", "exploit"] as const;

const SPEECH_TRANSCRIPT_DEFAULTS: Readonly<Record<LanguageCode, string>> = {
  vi: "Cái này trong tiếng Anh gọi là gì?",
  en: "Could I have a cup of tea, please?",
  ja: "温かいお茶をください。",
  ko: "아이스 커피 한 잔 주세요.",
  zh: "请给我一个干净的茶杯。",
  fr: "Je voudrais une tasse de café.",
};

const SPEECH_TONE_HZ: Readonly<Record<LanguageCode, number>> = {
  vi: 440,
  en: 493.88,
  ja: 523.25,
  ko: 587.33,
  zh: 659.25,
  fr: 392,
};

const ASR_MODEL_VERSIONS: Readonly<Record<AsrBackendKind, string>> = {
  fixture: "asr-fixture-1.0.0",
  parakeet_vi: "parakeet-ctc-0.6b-vi-v1",
  zipformer_vi: "zipformer-vi-30m-int8-v1",
  whisper_base: "whisper-base-int8-v1",
};

const TTS_MODEL_VERSIONS: Readonly<Record<TtsBackendKind, string>> = {
  fixture: "tts-fixture-1.0.0",
  supertonic3: "supertonic-3-multilang-v1",
  vieneu_nano: "vieneu-v3-nano-vi-v1",
};

const WORKER_ERROR_CODES: ReadonlySet<CloudErrorCode> = new Set([
  "BAD_REQUEST",
  "ATTESTATION_REQUIRED",
  "ATTESTATION_INVALID",
  "API_VERSION_UNSUPPORTED",
  "PAYLOAD_TOO_LARGE",
  "POLICY_VIOLATION",
  "QUOTA_EXCEEDED",
  "RATE_LIMITED",
  "AUDIO_QUALITY_LOW",
  "WORD_MISMATCH",
  "OUT_OF_LEXICON",
  "LANGUAGE_NOT_CALIBRATED",
  "SERVICE_UNAVAILABLE",
  "FORBIDDEN",
]);

function isCloudErrorCode(value: unknown): value is CloudErrorCode {
  return typeof value === "string" && WORKER_ERROR_CODES.has(value as CloudErrorCode);
}

function isAsrBackendKind(value: unknown): value is AsrBackendKind {
  return (
    value === "fixture" ||
    value === "parakeet_vi" ||
    value === "zipformer_vi" ||
    value === "whisper_base"
  );
}

function isTtsBackendKind(value: unknown): value is TtsBackendKind {
  return value === "fixture" || value === "supertonic3" || value === "vieneu_nano";
}

function synthesizeDeterministicWavBuffer(
  text: string,
  language: LanguageCode,
  speechRate: number,
  sampleRateHz = 16_000,
): Buffer {
  const baseSeconds = Math.min(0.6, Math.max(0.15, 0.12 + text.trim().length * 0.008));
  const durationSeconds = Math.max(0.1, baseSeconds / Math.max(0.5, speechRate));
  const frameCount = Math.max(160, Math.floor(sampleRateHz * durationSeconds));
  const dataBytes = frameCount * 2;
  const wav = Buffer.alloc(44 + dataBytes);

  wav.write("RIFF", 0, "ascii");
  wav.writeUInt32LE(36 + dataBytes, 4);
  wav.write("WAVE", 8, "ascii");
  wav.write("fmt ", 12, "ascii");
  wav.writeUInt32LE(16, 16);
  wav.writeUInt16LE(1, 20);
  wav.writeUInt16LE(1, 22);
  wav.writeUInt32LE(sampleRateHz, 24);
  wav.writeUInt32LE(sampleRateHz * 2, 28);
  wav.writeUInt16LE(2, 32);
  wav.writeUInt16LE(16, 34);
  wav.write("data", 36, "ascii");
  wav.writeUInt32LE(dataBytes, 40);

  const freqHz = SPEECH_TONE_HZ[language];
  const twoPiFreq = 2 * Math.PI * freqHz;
  const fadeSamples = Math.min(160, Math.floor(frameCount / 4));
  for (let i = 0; i < frameCount; i += 1) {
    let envelope = 1;
    if (fadeSamples > 0) {
      if (i < fadeSamples) {
        envelope = i / fadeSamples;
      } else if (i >= frameCount - fadeSamples) {
        envelope = (frameCount - 1 - i) / fadeSamples;
      }
    }
    const sample = Math.round(8000 * envelope * Math.sin((twoPiFreq * i) / sampleRateHz));
    wav.writeInt16LE(sample, 44 + i * 2);
  }
  return wav;
}

/**
 * Guarantees learner photo & audio buffers are zeroed in RAM immediately after processing (F-41).
 */
export function purgeMediaBuffers(...buffers: ReadonlyArray<Buffer | undefined>): void {
  for (const buf of buffers) {
    if (buf && buf.byteLength > 0) {
      buf.fill(0);
    }
  }
}

/**
 * Deterministic multilingual Cloud inference backend supporting all 5 target languages
 * (en/ja/ko/zh/fr), safety rejection (EC-26), and calibrated English PAM (F-65).
 * Validates every emitted contract through @wordway/contracts before returning.
 */
export function createDeterministicBackend(
  validator: ContractValidator = createContractValidator(),
): CloudInferenceBackend {
  return {
    async runAsk(input: CloudAskJobInput): Promise<CloudAskJobResult> {
      try {
        if (input.signal?.aborted) {
          throw new CloudInferenceError(499, "SERVICE_UNAVAILABLE", "Ask cancelled before inference");
        }
        const question = (input.questionText ?? "").trim();
        const lowerQ = question.toLowerCase();
        if (POLICY_BLOCK_TERMS.some((term) => lowerQ.includes(term))) {
          throw new CloudInferenceError(
            422,
            "POLICY_VIOLATION",
            "Request rejected by Wordway safety policy; media purged immediately.",
          );
        }

        const fixture = MULTILINGUAL_DEFAULTS[input.targetLanguage];
        const targetLangCode: LanguageCode = input.targetLanguage;
        const responseId = `cloud-resp-${input.askId}`;
        const nativeLevel = formatNativeLevel(input.targetLanguage, input.level);
        const responseLead = `Ở trình độ ${nativeLevel}, từ phù hợp nhất là`;

        const response: ResponseContract = validator.parseResponse({
          response_id: responseId,
          ask_id: input.askId,
          native_language: input.nativeLanguage,
          target_language: input.targetLanguage,
          processing_mode: "CLOUD",
          confidence: 0.94,
          is_low_confidence: false,
          model_version: "gemma4-cloud-1.0.0",
          segments: [
            { seq: 0, lang: input.nativeLanguage, text: responseLead },
            { seq: 1, lang: targetLangCode, text: fixture.term },
            { seq: 2, lang: input.nativeLanguage, text: "Ví dụ:" },
            { seq: 3, lang: targetLangCode, text: fixture.exampleTarget },
          ],
          follow_up_suggestion: "Bạn muốn nghe chậm lại hay hỏi thêm ví dụ khác không?",
        });

        const candidate: CardCandidateContract = validator.parseCardCandidate({
          term: fixture.term,
          canonical_term: fixture.canonical,
          part_of_speech: "noun",
          sense: fixture.sense,
          phonetic: fixture.phonetic,
          example: {
            target: fixture.exampleTarget,
            native: fixture.exampleNative,
          },
          topic: fixture.topic,
          difficulty: input.level,
          target_language: input.targetLanguage,
          native_language: input.nativeLanguage,
          confidence: 0.94,
        });

        return {
          response,
          cardCandidates: [candidate],
          estimatedCostUsd: 0.0018,
        };
      } finally {
        purgeMediaBuffers(input.photoBuffer, input.audioBuffer);
      }
    },

    async runPronunciationAssessment(input: CloudPamJobInput): Promise<CloudPamJobResult> {
      try {
        if (input.targetLanguage !== "en") {
          throw new CloudInferenceError(
            422,
            "LANGUAGE_NOT_CALIBRATED",
            "Pronunciation assessment in v1.0 is calibrated exclusively for English (F-65).",
          );
        }
        if (input.audioBuffer.byteLength < 16) {
          throw new CloudInferenceError(
            422,
            "AUDIO_QUALITY_LOW",
            "Recorded audio is too short or silent for phoneme scoring (EC-30).",
          );
        }

        const term = input.referenceTerm.trim();
        const assessment: PronunciationAssessmentContract = validator.parsePronunciationAssessment({
          overall: 86.5,
          band: "GOOD",
          confidence: 0.92,
          model_version: "pam-en-cloud-1.0.0",
          words: [
            {
              text: term,
              score: 86.5,
              phonemes: [
                { expected: "k", heard: "k", score: 91.0 },
                { expected: "ʌ", heard: "ʌ", score: 83.0 },
                { expected: "p", heard: "p", score: 85.5 },
              ],
            },
          ],
        });

        return {
          assessment,
          estimatedCostUsd: 0.0009,
        };
      } finally {
        purgeMediaBuffers(input.audioBuffer);
      }
    },

    async runSpeechTranscribe(
      input: CloudSpeechTranscribeJobInput,
    ): Promise<CloudSpeechTranscribeJobResult> {
      try {
        if (input.signal?.aborted) {
          throw new CloudInferenceError(499, "SERVICE_UNAVAILABLE", "Speech transcribe cancelled");
        }
        if (input.audioBuffer.byteLength === 0) {
          throw new CloudInferenceError(422, "AUDIO_QUALITY_LOW", "Audio buffer is empty.");
        }
        const backendKind: AsrBackendKind =
          input.asrBackend ?? (input.language === "vi" ? "parakeet_vi" : "whisper_base");
        if (
          (backendKind === "parakeet_vi" || backendKind === "zipformer_vi") &&
          input.language !== "vi"
        ) {
          throw new CloudInferenceError(
            422,
            "LANGUAGE_NOT_CALIBRATED",
            `ASR backend '${backendKind}' only supports Vietnamese ('vi').`,
          );
        }
        const durationMs = Math.max(1, Math.floor((input.audioBuffer.byteLength * 1000) / 32_000));
        return {
          response: {
            text: SPEECH_TRANSCRIPT_DEFAULTS[input.language],
            language: input.language,
            backend_kind: backendKind,
            model_version: ASR_MODEL_VERSIONS[backendKind],
            duration_ms: durationMs,
          },
          estimatedCostUsd: 0.0004,
        };
      } finally {
        purgeMediaBuffers(input.audioBuffer);
      }
    },

    async runSpeechSynthesize(
      input: CloudSpeechSynthesizeJobInput,
    ): Promise<CloudSpeechSynthesizeJobResult> {
      if (input.signal?.aborted) {
        throw new CloudInferenceError(499, "SERVICE_UNAVAILABLE", "Speech synthesize cancelled");
      }
      const trimmed = input.text.trim();
      if (!trimmed || trimmed.length > 600) {
        throw new CloudInferenceError(
          400,
          "BAD_REQUEST",
          "text must be non-empty and at most 600 characters.",
        );
      }
      const backendKind: TtsBackendKind = input.ttsBackend ?? "supertonic3";
      if (backendKind === "supertonic3" && input.language === "zh") {
        throw new CloudInferenceError(
          422,
          "LANGUAGE_NOT_CALIBRATED",
          "TTS backend 'supertonic3' supports ['vi', 'en', 'ja', 'ko', 'fr'], not 'zh'.",
        );
      }
      if (
        backendKind === "vieneu_nano" &&
        input.language !== "vi" &&
        input.language !== "en"
      ) {
        throw new CloudInferenceError(
          422,
          "LANGUAGE_NOT_CALIBRATED",
          "TTS backend 'vieneu_nano' only supports Vietnamese ('vi') and English ('en').",
        );
      }
      const audioBuffer = synthesizeDeterministicWavBuffer(
        trimmed,
        input.language,
        input.speechRate,
      );
      return {
        audioBuffer,
        contentType: "audio/wav",
        sampleRateHz: 16_000,
        backendKind,
        modelVersion: TTS_MODEL_VERSIONS[backendKind],
        estimatedCostUsd: 0.0003,
      };
    },
  };
}

export interface HttpWorkerBackendOptions {
  readonly timeoutMs?: number;
  readonly fetchImpl?: FetchLike;
}

const DEFAULT_WORKER_TIMEOUT_MS = 30_000;

function buildWorkerSignal(callerSignal: AbortSignal | undefined, timeoutMs: number): AbortSignal {
  const timeoutSignal = AbortSignal.timeout(timeoutMs);
  return callerSignal ? AbortSignal.any([callerSignal, timeoutSignal]) : timeoutSignal;
}

async function parseWorkerError(
  res: Awaited<ReturnType<FetchLike>>,
  fallbackMessage: string,
): Promise<CloudInferenceError> {
  let code: CloudErrorCode = res.status >= 500 ? "SERVICE_UNAVAILABLE" : "BAD_REQUEST";
  let message = fallbackMessage;
  try {
    const parsed = (await res.json()) as Record<string, unknown>;
    if (isCloudErrorCode(parsed["code"])) {
      code = parsed["code"];
    }
    if (typeof parsed["message"] === "string" && parsed["message"].trim()) {
      message = parsed["message"].trim();
    }
  } catch {
    // Keep sanitized fallback message when worker body is not JSON.
  }
  const statusCode = res.status >= 500 ? 503 : res.status;
  if (statusCode === 503) {
    code = "SERVICE_UNAVAILABLE";
  }
  return new CloudInferenceError(statusCode, code, message);
}

/**
 * HTTP bridge forwarding stateless inference jobs to the internal Python GPU worker (ADR-0001).
 */
export function createHttpWorkerBackend(
  workerBaseUrl: string,
  validator: ContractValidator = createContractValidator(),
  options: HttpWorkerBackendOptions = {},
): CloudInferenceBackend {
  const base = workerBaseUrl.replace(/\/+$/, "");
  const fetchImpl: FetchLike = options.fetchImpl ?? ((input, init) => fetch(input, init));
  const timeoutMs =
    options.timeoutMs !== undefined && Number.isFinite(options.timeoutMs) && options.timeoutMs > 0
      ? options.timeoutMs
      : DEFAULT_WORKER_TIMEOUT_MS;

  return {
    async runAsk(input: CloudAskJobInput): Promise<CloudAskJobResult> {
      try {
        const res = await fetchImpl(`${base}/internal/v1/infer/ask`, {
          method: "POST",
          headers: { "content-type": "application/json" },
          signal: buildWorkerSignal(input.signal, timeoutMs),
          body: JSON.stringify({
            ask_id: input.askId,
            native_language: input.nativeLanguage,
            target_language: input.targetLanguage,
            level: input.level,
            question_text: input.questionText ?? null,
            session_context: input.sessionContext ?? null,
            battery_saver: input.batterySaver,
            photo_b64: input.photoBuffer ? input.photoBuffer.toString("base64") : null,
            audio_b64: input.audioBuffer ? input.audioBuffer.toString("base64") : null,
          }),
        });
        if (!res.ok) {
          throw new CloudInferenceError(
            res.status >= 500 ? 503 : res.status,
            res.status >= 500 ? "SERVICE_UNAVAILABLE" : "BAD_REQUEST",
            `Inference worker returned HTTP ${res.status}`,
          );
        }
        const payload = (await res.json()) as {
          response: unknown;
          card_candidates: unknown[];
          estimated_cost_usd?: number;
        };
        const response = validator.parseResponse(payload.response);
        const cardCandidates = (payload.card_candidates ?? []).map((c) =>
          validator.parseCardCandidate(c),
        );
        return {
          response,
          cardCandidates,
          estimatedCostUsd: Number(payload.estimated_cost_usd ?? 0.002),
        };
      } finally {
        purgeMediaBuffers(input.photoBuffer, input.audioBuffer);
      }
    },

    async runPronunciationAssessment(input: CloudPamJobInput): Promise<CloudPamJobResult> {
      try {
        const res = await fetchImpl(`${base}/internal/v1/infer/pronunciation`, {
          method: "POST",
          headers: { "content-type": "application/json" },
          signal: buildWorkerSignal(input.signal, timeoutMs),
          body: JSON.stringify({
            reference_term: input.referenceTerm,
            target_language: input.targetLanguage,
            native_language: input.nativeLanguage,
            audio_b64: input.audioBuffer.toString("base64"),
          }),
        });
        if (!res.ok) {
          throw new CloudInferenceError(
            res.status >= 500 ? 503 : res.status,
            res.status === 422 ? "LANGUAGE_NOT_CALIBRATED" : "SERVICE_UNAVAILABLE",
            `PAM inference worker returned HTTP ${res.status}`,
          );
        }
        const payload = (await res.json()) as {
          assessment: unknown;
          estimated_cost_usd?: number;
        };
        return {
          assessment: validator.parsePronunciationAssessment(payload.assessment),
          estimatedCostUsd: Number(payload.estimated_cost_usd ?? 0.001),
        };
      } finally {
        purgeMediaBuffers(input.audioBuffer);
      }
    },

    async runSpeechTranscribe(
      input: CloudSpeechTranscribeJobInput,
    ): Promise<CloudSpeechTranscribeJobResult> {
      try {
        const res = await fetchImpl(`${base}/internal/v1/speech/transcribe`, {
          method: "POST",
          headers: { "content-type": "application/json" },
          signal: buildWorkerSignal(input.signal, timeoutMs),
          body: JSON.stringify({
            audio_b64: input.audioBuffer.toString("base64"),
            language: input.language,
            ...(input.asrBackend ? { asr_backend: input.asrBackend } : {}),
          }),
        });
        if (!res.ok) {
          throw await parseWorkerError(
            res,
            `Speech transcribe worker returned HTTP ${res.status}`,
          );
        }
        const payload = (await res.json()) as Record<string, unknown>;
        const text = payload["text"];
        const language = payload["language"];
        const backendKind = payload["backend_kind"];
        const modelVersion = payload["model_version"];
        const durationMs = payload["duration_ms"];
        if (
          typeof text !== "string" ||
          typeof language !== "string" ||
          !isAsrBackendKind(backendKind) ||
          typeof modelVersion !== "string" ||
          modelVersion.trim().length === 0 ||
          typeof durationMs !== "number" ||
          !Number.isInteger(durationMs) ||
          durationMs < 0
        ) {
          throw new CloudInferenceError(
            503,
            "SERVICE_UNAVAILABLE",
            "Speech transcribe worker returned invalid contract payload.",
          );
        }
        const response: SpeechTranscribeResponse = {
          text,
          language: input.language,
          backend_kind: backendKind,
          model_version: modelVersion,
          duration_ms: durationMs,
        };
        return {
          response,
          estimatedCostUsd: 0.0004,
        };
      } finally {
        purgeMediaBuffers(input.audioBuffer);
      }
    },

    async runSpeechSynthesize(
      input: CloudSpeechSynthesizeJobInput,
    ): Promise<CloudSpeechSynthesizeJobResult> {
      const res = await fetchImpl(`${base}/internal/v1/speech/synthesize`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        signal: buildWorkerSignal(input.signal, timeoutMs),
        body: JSON.stringify({
          text: input.text,
          language: input.language,
          speech_rate: input.speechRate,
          ...(input.voiceId !== undefined ? { voice_id: input.voiceId } : {}),
          ...(input.ttsBackend ? { tts_backend: input.ttsBackend } : {}),
        }),
      });
      if (!res.ok) {
        throw await parseWorkerError(
          res,
          `Speech synthesize worker returned HTTP ${res.status}`,
        );
      }
      const payload = (await res.json()) as Record<string, unknown>;
      const audioB64 = payload["audio_b64"];
      const contentType = payload["content_type"];
      const sampleRateHz = payload["sample_rate_hz"];
      const backendKind = payload["backend_kind"];
      const modelVersion = payload["model_version"];
      if (
        typeof audioB64 !== "string" ||
        audioB64.trim().length === 0 ||
        contentType !== "audio/wav" ||
        typeof sampleRateHz !== "number" ||
        !Number.isInteger(sampleRateHz) ||
        sampleRateHz < 8_000 ||
        !isTtsBackendKind(backendKind) ||
        typeof modelVersion !== "string" ||
        modelVersion.trim().length === 0
      ) {
        throw new CloudInferenceError(
          503,
          "SERVICE_UNAVAILABLE",
          "Speech synthesize worker returned invalid contract payload.",
        );
      }
      const decoded = Buffer.from(audioB64, "base64");
      if (
        decoded.byteLength < 44 ||
        decoded.subarray(0, 4).toString("ascii") !== "RIFF" ||
        decoded.subarray(8, 12).toString("ascii") !== "WAVE"
      ) {
        purgeMediaBuffers(decoded);
        throw new CloudInferenceError(
          503,
          "SERVICE_UNAVAILABLE",
          "Speech synthesize worker returned malformed RIFF/WAVE payload.",
        );
      }
      return {
        audioBuffer: decoded,
        contentType: "audio/wav",
        sampleRateHz,
        backendKind,
        modelVersion,
        estimatedCostUsd: 0.0003,
      };
    },
  };
}
