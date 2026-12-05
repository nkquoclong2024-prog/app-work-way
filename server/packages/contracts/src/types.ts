export type LanguageCode = "vi" | "en" | "ja" | "ko" | "zh" | "fr";

export type TargetLanguageCode = "en" | "ja" | "ko" | "zh" | "fr";

export type ProcessingMode = "OFFLINE" | "CLOUD";

export type DeviceTier = "A" | "B" | "C";

export type Level = "A1" | "A2" | "B1" | "B2" | "C1";

export type Difficulty = "A1" | "A2" | "B1" | "B2" | "C1" | "C2";

export type Mastery = "NEW" | "LEARNING" | "MASTERED";

export type RecallSource = "REVIEW" | "MINIGAME" | "PRONUNCIATION";

export type Band = "GOOD" | "CLOSE" | "NEEDS_PRACTICE";

export type ModelPackTier = "CORE_OFFLINE" | "TARGET_LANGUAGE" | "PRONUNCIATION_PAM";

export type CardOrigin = "AI" | "MANUAL" | "MOMENT";

export type PartOfSpeech =
  | "noun"
  | "verb"
  | "adjective"
  | "adverb"
  | "phrase"
  | "interjection"
  | "preposition"
  | "conjunction"
  | "pronoun"
  | "numeral"
  | "other";

export type PhonemeErrorType = "omission" | "substitution" | "insertion";

export interface ResponseSegment {
  readonly seq: number;
  readonly lang: LanguageCode;
  readonly text: string;
}

export interface ResponseContract {
  readonly response_id: string;
  readonly ask_id: string;
  readonly native_language: LanguageCode;
  readonly target_language: TargetLanguageCode;
  readonly processing_mode: ProcessingMode;
  readonly confidence: number;
  readonly is_low_confidence: boolean;
  readonly model_version: string;
  readonly segments: readonly ResponseSegment[];
  readonly follow_up_suggestion?: string | null;
}

export interface CardExample {
  readonly target: string;
  readonly native: string;
}

export interface CardCandidateContract {
  readonly term: string;
  readonly canonical_term: string;
  readonly part_of_speech: PartOfSpeech;
  readonly sense: string;
  readonly phonetic: string;
  readonly example: CardExample;
  readonly topic: string;
  readonly difficulty: Difficulty;
  readonly target_language: TargetLanguageCode;
  readonly native_language: LanguageCode;
  readonly confidence?: number | null;
}

export interface PhonemeAssessment {
  readonly expected: string | null;
  readonly heard: string | null;
  readonly score: number;
  readonly error?: PhonemeErrorType;
}

export interface WordAssessment {
  readonly text: string;
  readonly score: number;
  readonly phonemes: readonly PhonemeAssessment[];
}

export interface PronunciationAssessmentContract {
  readonly overall: number;
  readonly band: Band;
  readonly confidence: number;
  readonly model_version: string;
  readonly words: readonly WordAssessment[];
}

export type ContractName = "response" | "card-candidate" | "pronunciation-assessment";

export type OpenApiSpecName = "cloud-v1" | "moments-v1";

export interface ValidationResult {
  readonly valid: boolean;
  readonly errors: readonly string[];
}
