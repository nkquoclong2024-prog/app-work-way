from __future__ import annotations

import json
import math
from pathlib import Path
from typing import Literal

from jsonschema import Draft202012Validator, FormatChecker
from jsonschema.exceptions import SchemaError
from pydantic import BaseModel, ConfigDict, Field, ValidationError, field_validator, model_validator

LanguageCode = Literal["vi", "en", "ja", "ko", "zh", "fr"]
TargetLanguageCode = Literal["en", "ja", "ko", "zh", "fr"]
ProcessingMode = Literal["OFFLINE", "CLOUD"]
DeviceTier = Literal["A", "B", "C"]
Level = Literal["A1", "A2", "B1", "B2", "C1"]
Difficulty = Literal["A1", "A2", "B1", "B2", "C1", "C2"]
Mastery = Literal["NEW", "LEARNING", "MASTERED"]
RecallSource = Literal["REVIEW", "MINIGAME", "PRONUNCIATION"]
Band = Literal["GOOD", "CLOSE", "NEEDS_PRACTICE"]
ModelPackTier = Literal["CORE_OFFLINE", "TARGET_LANGUAGE", "PRONUNCIATION_PAM"]
CardOrigin = Literal["AI", "MANUAL", "MOMENT"]
PartOfSpeech = Literal[
    "noun",
    "verb",
    "adjective",
    "adverb",
    "phrase",
    "interjection",
    "preposition",
    "conjunction",
    "pronoun",
    "numeral",
    "other",
]
PhonemeErrorType = Literal["omission", "substitution", "insertion"]

ContractName = Literal["response", "card-candidate", "pronunciation-assessment"]
OpenApiSpecName = Literal["cloud-v1", "moments-v1"]

SCHEMA_FILES: dict[ContractName, str] = {
    "response": "response.schema.json",
    "card-candidate": "card-candidate.schema.json",
    "pronunciation-assessment": "pronunciation-assessment.schema.json",
}

OPENAPI_FILES: dict[OpenApiSpecName, str] = {
    "cloud-v1": "cloud-v1.yaml",
    "moments-v1": "moments-v1.yaml",
}


def _require_non_blank(value: str, field_name: str) -> str:
    if not value.strip():
        raise ValueError(f"{field_name} must not be blank")
    return value


def _require_finite(value: float, field_name: str) -> float:
    if not math.isfinite(value):
        raise ValueError(f"{field_name} must be finite")
    return value


class ResponseSegment(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)

    seq: int = Field(ge=0)
    lang: LanguageCode
    text: str = Field(min_length=1)

    @field_validator("text")
    @classmethod
    def _validate_text(cls, value: str) -> str:
        return _require_non_blank(value, "text")


class ResponseContract(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)

    response_id: str = Field(min_length=1)
    ask_id: str = Field(min_length=1)
    native_language: LanguageCode
    target_language: TargetLanguageCode
    processing_mode: ProcessingMode
    confidence: float = Field(ge=0.0, le=1.0)
    is_low_confidence: bool
    model_version: str = Field(min_length=1)
    segments: list[ResponseSegment] = Field(min_length=1)
    follow_up_suggestion: str | None = None

    @field_validator("response_id", "ask_id", "model_version")
    @classmethod
    def _validate_required_strings(cls, value: str) -> str:
        return _require_non_blank(value, "string field")

    @field_validator("confidence")
    @classmethod
    def _validate_confidence(cls, value: float) -> float:
        return _require_finite(value, "confidence")

    @field_validator("follow_up_suggestion")
    @classmethod
    def _validate_follow_up(cls, value: str | None) -> str | None:
        if value is not None:
            _require_non_blank(value, "follow_up_suggestion")
        return value


class CardExample(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)

    target: str = Field(min_length=1)
    native: str = Field(min_length=1)

    @field_validator("target", "native")
    @classmethod
    def _validate_non_blank(cls, value: str) -> str:
        return _require_non_blank(value, "example field")


class CardCandidateContract(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)

    term: str = Field(min_length=1)
    canonical_term: str = Field(min_length=1)
    part_of_speech: PartOfSpeech
    sense: str = Field(min_length=1)
    phonetic: str = Field(min_length=1)
    example: CardExample
    topic: str = Field(min_length=1)
    difficulty: Difficulty
    target_language: TargetLanguageCode
    native_language: LanguageCode
    confidence: float | None = Field(default=None, ge=0.0, le=1.0)

    @field_validator("term", "sense", "phonetic", "topic")
    @classmethod
    def _validate_required_strings(cls, value: str) -> str:
        return _require_non_blank(value, "card candidate field")

    @field_validator("canonical_term")
    @classmethod
    def _validate_canonical_term(cls, value: str) -> str:
        _require_non_blank(value, "canonical_term")
        if value != value.strip():
            raise ValueError("canonical_term must not have leading or trailing whitespace")
        if value != value.lower():
            raise ValueError("canonical_term must be lowercased")
        return value

    @field_validator("confidence")
    @classmethod
    def _validate_confidence(cls, value: float | None) -> float | None:
        if value is not None:
            _require_finite(value, "confidence")
        return value


class PhonemeAssessment(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)

    expected: str | None
    heard: str | None
    score: float = Field(ge=0.0, le=100.0)
    error: PhonemeErrorType | None = None

    @field_validator("score")
    @classmethod
    def _validate_score(cls, value: float) -> float:
        return _require_finite(value, "score")

    @field_validator("expected", "heard")
    @classmethod
    def _validate_phoneme_text(cls, value: str | None) -> str | None:
        if value is not None:
            _require_non_blank(value, "phoneme")
        return value

    @model_validator(mode="before")
    @classmethod
    def _reject_explicit_null_error(cls, data: object) -> object:
        if isinstance(data, dict) and "error" in data and data["error"] is None:
            raise ValueError("PhonemeAssessment.error must be omitted when absent, never null")
        return data

    @model_validator(mode="after")
    def _validate_error_invariants(self) -> PhonemeAssessment:
        if self.error == "omission":
            if self.expected is None or self.heard is not None:
                raise ValueError("Omission error requires non-null expected and null heard")
        elif self.error == "insertion":
            if self.expected is not None or self.heard is None:
                raise ValueError("Insertion error requires null expected and non-null heard")
        else:
            if self.expected is None or self.heard is None:
                raise ValueError("Clean or substitution phoneme requires non-null expected & heard")
        return self


class WordAssessment(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)

    text: str = Field(min_length=1)
    score: float = Field(ge=0.0, le=100.0)
    phonemes: list[PhonemeAssessment] = Field(min_length=1)

    @field_validator("text")
    @classmethod
    def _validate_text(cls, value: str) -> str:
        return _require_non_blank(value, "text")

    @field_validator("score")
    @classmethod
    def _validate_score(cls, value: float) -> float:
        return _require_finite(value, "score")


class PronunciationAssessmentContract(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)

    overall: float = Field(ge=0.0, le=100.0)
    band: Band
    confidence: float = Field(ge=0.0, le=1.0)
    model_version: str = Field(min_length=1)
    words: list[WordAssessment] = Field(min_length=1)

    @field_validator("overall", "confidence")
    @classmethod
    def _validate_numbers(cls, value: float) -> float:
        return _require_finite(value, "numeric field")

    @field_validator("model_version")
    @classmethod
    def _validate_model_version(cls, value: str) -> str:
        return _require_non_blank(value, "model_version")


ContractModel = ResponseContract | CardCandidateContract | PronunciationAssessmentContract


def locate_contracts_root(start_dir: Path | None = None) -> Path:
    current = (start_dir or Path(__file__).resolve().parent).resolve()
    while True:
        candidate = current / "contracts"
        if (candidate / "schemas").is_dir() and (candidate / "fixtures").is_dir():
            return candidate
        if current.parent == current:
            raise FileNotFoundError(f"Could not locate Wordway contracts directory from {current}")
        current = current.parent


def format_pydantic_error_summary(exc: ValidationError) -> str:
    """Summarize Pydantic validation errors as field paths + error types only (ADR-0003)."""
    parts: list[str] = []
    for err in exc.errors():
        loc = err.get("loc", ())
        field = ".".join(str(p) for p in loc if p != "body") or "payload"
        err_type = str(err.get("type", "validation_error"))
        parts.append(f"{field}: {err_type}")
    return "; ".join(parts) if parts else "payload: validation_error"


class ContractValidator:
    """Deep cross-stack validator over Wordway canonical JSON Schemas and OpenAPI 3.1 specs."""

    def __init__(self, contracts_root: Path | None = None) -> None:
        self.contracts_root = contracts_root or locate_contracts_root()
        self._schemas: dict[ContractName, dict[str, object]] = {}
        self._validators: dict[ContractName, Draft202012Validator] = {}

        for name, filename in SCHEMA_FILES.items():
            schema_path = self.contracts_root / "schemas" / filename
            schema = json.loads(schema_path.read_text(encoding="utf-8"))
            self._schemas[name] = schema
            self._validators[name] = Draft202012Validator(schema, format_checker=FormatChecker())

    def validate_all_schemas(self) -> list[str]:
        errors: list[str] = []
        for name, schema in self._schemas.items():
            try:
                Draft202012Validator.check_schema(schema)
            except SchemaError as exc:
                errors.append(f"{name}: {exc}")
        return errors

    def validate_json_schema(self, contract: ContractName, payload: object) -> list[str]:
        validator = self._validators[contract]
        return [
            f"{'/'.join(str(p) for p in err.absolute_path) or '/'}: {err.message}"
            for err in sorted(validator.iter_errors(payload), key=lambda e: list(e.absolute_path))
        ]

    def validate_json_schema_summary(self, contract: ContractName, payload: object) -> list[str]:
        """Return sanitized JSON Schema failures (field path + validator keyword only)."""
        validator = self._validators[contract]
        return [
            f"{'.'.join(str(p) for p in err.absolute_path) or 'payload'}: {err.validator}"
            for err in sorted(validator.iter_errors(payload), key=lambda e: list(e.absolute_path))
        ]

    def parse_response(self, payload: object) -> ResponseContract:
        return ResponseContract.model_validate(payload)

    def parse_card_candidate(self, payload: object) -> CardCandidateContract:
        return CardCandidateContract.model_validate(payload)

    def parse_pronunciation_assessment(self, payload: object) -> PronunciationAssessmentContract:
        return PronunciationAssessmentContract.model_validate(payload)

    def parse_payload(self, contract: ContractName, payload: object) -> ContractModel:
        if contract == "response":
            return self.parse_response(payload)
        if contract == "card-candidate":
            return self.parse_card_candidate(payload)
        if contract == "pronunciation-assessment":
            return self.parse_pronunciation_assessment(payload)
        raise ValueError(f"Unknown contract: {contract}")

    def validate_openapi_spec(self, spec_name: OpenApiSpecName) -> list[str]:
        import yaml
        from openapi_spec_validator import OpenAPIV31SpecValidator

        spec_path = (self.contracts_root / "openapi" / OPENAPI_FILES[spec_name]).resolve()
        if not spec_path.is_file():
            return [f"OpenAPI specification not found at {spec_path}"]

        spec_doc = yaml.safe_load(spec_path.read_text(encoding="utf-8"))
        validator = OpenAPIV31SpecValidator(spec_doc, base_uri=spec_path.as_uri())
        return [str(err) for err in validator.iter_errors()]
