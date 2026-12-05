import type { TargetLanguageCode } from "@wordway/contracts";
import type { CreateMomentRequest } from "./types.js";

export interface AutomatedModerationInput {
  readonly request: CreateMomentRequest;
  readonly mediaSha256: string;
  readonly facePlateBlurApplied: boolean;
}

export type AutomatedModerationDecision = "APPROVED" | "PENDING" | "REJECTED";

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
  evaluate(input: AutomatedModerationInput): AutomatedModerationOutcome;
}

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
          generalizedReason: "Content does not meet Wordway community learning guidelines.",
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
