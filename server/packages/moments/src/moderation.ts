import type { TargetLanguageCode } from "@wordway/contracts";
import type { CreateMomentRequest } from "./types.js";

export interface AutomatedModerationInput {
  readonly request: CreateMomentRequest;
  readonly mediaSha256: string;
  readonly facePlateBlurApplied: boolean;
  readonly photoUrl?: string;
}

export type AutomatedModerationDecision =
  | "APPROVED"
  | "PENDING"
  | "REVIEW_REQUIRED"
  | "REJECTED";

export interface AutomatedModerationOutcome {
  readonly approved: boolean;
  readonly decision?: AutomatedModerationDecision;
  readonly generalizedReason?: string;
}

/**
 * Automated text + photo safety gate run before delivering Moments (PRD F-83, F-90, F-91).
 * Returns generalized learner-safe reasons so internal policy rules are never leaked.
 */
export interface AutomatedModerator {
  evaluate(
    input: AutomatedModerationInput,
  ): AutomatedModerationOutcome | Promise<AutomatedModerationOutcome>;
}

export interface ExternalSafetyModerationProviderOptions {
  readonly apiUrl: string;
  readonly apiKey?: string;
  readonly model?: string;
  readonly timeoutMs?: number;
  readonly fetchImpl?: typeof fetch;
}

const DEFAULT_OPENAI_MODERATION_MODEL = "omni-moderation-latest";
const DEFAULT_MODERATION_TIMEOUT_MS = 5_000;

const GENERALIZED_POLICY_REASON =
  "Content does not meet Wordway community learning guidelines.";
const REVIEW_FALLBACK_REASON =
  "Automated safety verification is temporarily unavailable; queued for review.";

const EMAIL_PATTERN = /[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}/i;
const PHONE_PATTERN = /(?:\+?\d[\s-]?){9,15}/;
const URL_PATTERN = /(?:https?:\/\/|www\.|t\.me\/|bit\.ly\/)/i;
const REPEATED_SPAM_PATTERN = /(.)\1{6,}/;
const BLOCKED_KEYWORDS: readonly string[] = [
  "buy crypto",
  "casino",
  "scam",
  "hate speech",
  "nsfw",
  "explicit",
  "violence",
  "promo code",
  "zalo",
  "telegram",
  "cá độ",
  "lừa đảo",
  "khiêu dâm",
  "bạo lực",
  "kiếm tiền nhanh",
  "nhắn zalo",
];

function matchesTargetLanguageScript(term: string, targetLanguage: TargetLanguageCode): boolean {
  const trimmed = term.trim();
  switch (targetLanguage) {
    case "ja":
      return /[\u3040-\u30ff\u4e00-\u9fff]/.test(trimmed);
    case "ko":
      return /[\uac00-\ud7af\u1100-\u11ff]/.test(trimmed);
    case "zh":
      return /[\u4e00-\u9fff]/.test(trimmed);
    case "en":
    case "fr":
      return /[A-Za-zÀ-ÿ]/.test(trimmed);
  }
}

export function createDefaultAutomatedModerator(): AutomatedModerator {
  return {
    evaluate(input: AutomatedModerationInput): AutomatedModerationOutcome {
      const combined = `${input.request.term} ${input.request.sense} ${input.request.topic} ${input.request.phonetic}`;
      const lowered = combined.toLowerCase();

      if (EMAIL_PATTERN.test(combined) || PHONE_PATTERN.test(combined)) {
        return {
          approved: false,
          decision: "REJECTED",
          generalizedReason: "Content may contain personal contact information.",
        };
      }
      if (URL_PATTERN.test(combined)) {
        return {
          approved: false,
          decision: "REJECTED",
          generalizedReason: "External promotional links are not allowed in Moments.",
        };
      }
      if (BLOCKED_KEYWORDS.some((keyword) => lowered.includes(keyword))) {
        return {
          approved: false,
          decision: "REJECTED",
          generalizedReason: GENERALIZED_POLICY_REASON,
        };
      }

      // F-91: Extra spam & basic target-language check when learner edited Term/Sense on a PUBLIC Moment.
      if (input.request.visibility === "PUBLIC" && input.request.is_learner_edited) {
        if (REPEATED_SPAM_PATTERN.test(combined) || input.request.term.trim().length > 80) {
          return {
            approved: false,
            decision: "REJECTED",
            generalizedReason: "Edited public content failed quality verification.",
          };
        }
        if (!matchesTargetLanguageScript(input.request.term, input.request.target_language)) {
          return {
            approved: false,
            decision: "REJECTED",
            generalizedReason: "Term does not match the selected target language.",
          };
        }
      }

      return { approved: true, decision: "APPROVED" };
    },
  };
}

function isOpenAiModerationEndpoint(apiUrl: string): boolean {
  try {
    const parsed = new URL(apiUrl);
    return (
      parsed.pathname.toLowerCase().endsWith("/moderations") ||
      parsed.hostname.toLowerCase().includes("openai.com")
    );
  } catch {
    return false;
  }
}

function conservativeReviewFallback(): AutomatedModerationOutcome {
  return {
    approved: false,
    decision: "REVIEW_REQUIRED",
    generalizedReason: REVIEW_FALLBACK_REASON,
  };
}

function parseExternalModerationResponse(payload: unknown): AutomatedModerationOutcome {
  if (!payload || typeof payload !== "object") {
    return conservativeReviewFallback();
  }
  const obj = payload as Record<string, unknown>;

  // OpenAI Moderation API response: { results: [{ flagged: boolean, ... }] }
  if (Array.isArray(obj["results"]) && obj["results"].length > 0) {
    const first = obj["results"][0];
    if (first && typeof first === "object" && typeof (first as Record<string, unknown>)["flagged"] === "boolean") {
      const flagged = (first as Record<string, unknown>)["flagged"] as boolean;
      if (flagged) {
        return {
          approved: false,
          decision: "REJECTED",
          generalizedReason: GENERALIZED_POLICY_REASON,
        };
      }
      return { approved: true, decision: "APPROVED" };
    }
    return conservativeReviewFallback();
  }

  // Generic safety webhook shape: { decision?, approved?, flagged?, reason? }
  const rawDecision = typeof obj["decision"] === "string" ? obj["decision"].toUpperCase() : undefined;
  if (rawDecision === "REVIEW_REQUIRED" || rawDecision === "PENDING") {
    return {
      approved: false,
      decision: "REVIEW_REQUIRED",
      generalizedReason: "Content is pending safety review.",
    };
  }
  if (rawDecision === "REJECTED" || obj["flagged"] === true) {
    return {
      approved: false,
      decision: "REJECTED",
      generalizedReason: GENERALIZED_POLICY_REASON,
    };
  }
  if (rawDecision === "APPROVED" || obj["approved"] === true) {
    return { approved: true, decision: "APPROVED" };
  }
  if (obj["approved"] === false) {
    return {
      approved: false,
      decision: "REJECTED",
      generalizedReason: GENERALIZED_POLICY_REASON,
    };
  }

  return conservativeReviewFallback();
}

/**
 * Pluggable external safety/NSFW moderation provider supporting the OpenAI Moderation API
 * (`/v1/moderations`) and generic HTTPS safety webhooks with strict timeout and
 * conservative `REVIEW_REQUIRED` fallback on error (never auto-approving on failure).
 */
export class ExternalSafetyModerationProvider implements AutomatedModerator {
  private readonly apiUrl: string;
  private readonly apiKey: string | undefined;
  private readonly model: string;
  private readonly timeoutMs: number;
  private readonly fetchImpl: typeof fetch;
  private readonly openAiFormat: boolean;

  constructor(options: ExternalSafetyModerationProviderOptions) {
    const trimmedUrl = options.apiUrl.trim();
    const parsed = new URL(trimmedUrl);
    if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
      throw new Error("Moderation API URL must use http:// or https://");
    }
    this.apiUrl = trimmedUrl;
    this.apiKey = options.apiKey?.trim() || undefined;
    this.model = options.model?.trim() || DEFAULT_OPENAI_MODERATION_MODEL;
    this.timeoutMs = options.timeoutMs ?? DEFAULT_MODERATION_TIMEOUT_MS;
    this.fetchImpl = options.fetchImpl ?? globalThis.fetch;
    this.openAiFormat = isOpenAiModerationEndpoint(trimmedUrl);
  }

  private buildRequestBody(input: AutomatedModerationInput): Record<string, unknown> {
    const textContent = [
      `Term: ${input.request.term}`,
      `Sense: ${input.request.sense}`,
      `Topic: ${input.request.topic}`,
      `Phonetic: ${input.request.phonetic}`,
    ].join("\n");

    if (this.openAiFormat) {
      const multimodalInput = input.photoUrl
        ? [
            { type: "text", text: textContent },
            { type: "image_url", image_url: { url: input.photoUrl } },
          ]
        : textContent;
      return {
        model: this.model,
        input: multimodalInput,
      };
    }

    return {
      visibility: input.request.visibility,
      term: input.request.term,
      sense: input.request.sense,
      topic: input.request.topic,
      phonetic: input.request.phonetic,
      target_language: input.request.target_language,
      native_language: input.request.native_language,
      is_learner_edited: input.request.is_learner_edited,
      media_sha256: input.mediaSha256,
      face_plate_blur_applied: input.facePlateBlurApplied,
      ...(input.photoUrl ? { photo_url: input.photoUrl } : {}),
    };
  }

  async evaluate(input: AutomatedModerationInput): Promise<AutomatedModerationOutcome> {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), this.timeoutMs);
    try {
      const headers: Record<string, string> = {
        "content-type": "application/json",
      };
      if (this.apiKey) {
        headers["authorization"] = `Bearer ${this.apiKey}`;
      }
      const response = await this.fetchImpl(this.apiUrl, {
        method: "POST",
        headers,
        body: JSON.stringify(this.buildRequestBody(input)),
        signal: controller.signal,
      });
      if (!response.ok) {
        return conservativeReviewFallback();
      }
      const parsed: unknown = await response.json();
      return parseExternalModerationResponse(parsed);
    } catch {
      return conservativeReviewFallback();
    } finally {
      clearTimeout(timer);
    }
  }
}

/**
 * Layers fast deterministic local Vietnamese/multilingual rule checks in front of an
 * external safety/NSFW provider so clear violations are rejected without external latency.
 */
export function createLayeredAutomatedModerator(
  ruleModerator: AutomatedModerator,
  externalModerator: AutomatedModerator,
): AutomatedModerator {
  return {
    async evaluate(input: AutomatedModerationInput): Promise<AutomatedModerationOutcome> {
      const localOutcome = await ruleModerator.evaluate(input);
      if (!localOutcome.approved || localOutcome.decision === "REJECTED" || localOutcome.decision === "REVIEW_REQUIRED" || localOutcome.decision === "PENDING") {
        return localOutcome;
      }
      return externalModerator.evaluate(input);
    },
  };
}
