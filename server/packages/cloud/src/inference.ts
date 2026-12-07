import { createContractValidator } from "@wordway/contracts";
import type {
  CardCandidateContract,
  ContractValidator,
  LanguageCode,
  PronunciationAssessmentContract,
  ResponseContract,
  TargetLanguageCode,
} from "@wordway/contracts";
import type { FetchLike } from "@wordway/server-auth";
import type {
  CloudAskJobInput,
  CloudAskJobResult,
  CloudErrorCode,
  CloudPamJobInput,
  CloudPamJobResult,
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

const POLICY_BLOCK_TERMS = ["[policy-violation]", "malware", "exploit"] as const;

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
 * (en/ja/ko/zh/fr), Scenarios (F-14), safety rejection (EC-26), and calibrated English PAM (F-65).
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
        const scenarioLead = input.scenarioId
          ? `Trong hội thoại '${input.scenarioId}', bạn có thể nói:`
          : `Ở trình độ ${input.level}, từ phù hợp nhất là`;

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
            { seq: 0, lang: input.nativeLanguage, text: scenarioLead },
            { seq: 1, lang: targetLangCode, text: fixture.term },
            { seq: 2, lang: input.nativeLanguage, text: "Ví dụ:" },
            { seq: 3, lang: targetLangCode, text: fixture.exampleTarget },
          ],
          follow_up_suggestion: "Bạn muốn nghe chậm lại hay hỏi thêm tình huống tương tự không?",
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
            scenario_id: input.scenarioId ?? null,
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
  };
}
