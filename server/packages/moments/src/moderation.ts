import type { CreateMomentRequest } from "./types.js";

export interface AutomatedModerationInput {
  readonly request: CreateMomentRequest;
  readonly mediaSha256: string;
  readonly facePlateBlurApplied: boolean;
}

export interface AutomatedModerationOutcome {
  readonly approved: boolean;
  readonly generalizedReason?: string;
}

/**
 * Automated text + photo safety gate run before delivering Moments (PRD F-83, F-90).
 * Returns generalized learner-safe reasons so internal policy rules are never leaked.
 */
export interface AutomatedModerator {
  evaluate(input: AutomatedModerationInput): AutomatedModerationOutcome;
}

const EMAIL_PATTERN = /[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}/i;
const PHONE_PATTERN = /(?:\+?\d[\s-]?){9,15}/;
const URL_PATTERN = /(?:https?:\/\/|www\.|t\.me\/|bit\.ly\/)/i;
const BLOCKED_KEYWORDS: readonly string[] = [
  "buy crypto",
  "casino",
  "scam",
  "hate speech",
  "nsfw",
  "explicit",
  "violence",
];

export function createDefaultAutomatedModerator(): AutomatedModerator {
  return {
    evaluate(input: AutomatedModerationInput): AutomatedModerationOutcome {
      const combined = `${input.request.term} ${input.request.sense} ${input.request.topic} ${input.request.phonetic}`;
      const lowered = combined.toLowerCase();

      if (EMAIL_PATTERN.test(combined) || PHONE_PATTERN.test(combined)) {
        return {
          approved: false,
          generalizedReason: "Content may contain personal contact information.",
        };
      }
      if (URL_PATTERN.test(combined)) {
        return {
          approved: false,
          generalizedReason: "External promotional links are not allowed in Moments.",
        };
      }
      if (BLOCKED_KEYWORDS.some((keyword) => lowered.includes(keyword))) {
        return {
          approved: false,
          generalizedReason: "Content does not meet Wordway community learning guidelines.",
        };
      }
      return { approved: true };
    },
  };
}
