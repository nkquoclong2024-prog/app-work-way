from __future__ import annotations

import base64
import json
import math
import os
import re
import time
from collections.abc import Mapping
from dataclasses import dataclass
from typing import Any, Literal, Protocol, TypeGuard, get_args
from urllib.parse import urlparse

import httpx
from pydantic import BaseModel, ConfigDict, Field, ValidationError

from wordway_inference.contracts import (
    Band,
    CardCandidateContract,
    ContractValidator,
    Difficulty,
    LanguageCode,
    Level,
    PartOfSpeech,
    PhonemeErrorType,
    PronunciationAssessmentContract,
    ResponseContract,
    TargetLanguageCode,
    format_pydantic_error_summary,
)

BackendKind = Literal["fixture", "vllm", "openai_compat", "gemini"]

SUPPORTED_BACKENDS: tuple[BackendKind, ...] = (
    "fixture",
    "vllm",
    "openai_compat",
    "gemini",
)

DEFAULT_VLLM_MODEL = "google/gemma-4-e4b-it"
DEFAULT_OPENAI_BASE_URL = "https://api.openai.com/v1"
DEFAULT_OPENAI_MODEL = "gpt-4o-mini"
DEFAULT_GEMINI_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
DEFAULT_GEMINI_MODEL = "gemini-2.5-flash"
DEFAULT_TIMEOUT_SECONDS = 25.0

MAX_ASK_ID_LENGTH = 128
MAX_QUESTION_TEXT_LENGTH = 4_000
MAX_SESSION_CONTEXT_LENGTH = 32_000
MAX_MEDIA_B64_LENGTH = 7_000_000
MAX_REFERENCE_TERM_LENGTH = 256


class WorkerStartupError(RuntimeError):
    """Fail-fast configuration error preventing unsafe or misconfigured worker startup."""


class WorkerDomainError(Exception):
    """Domain-level inference rejection (e.g., policy violation or uncalibrated language)."""

    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


class InferAskRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    ask_id: str = Field(min_length=1, max_length=MAX_ASK_ID_LENGTH)
    native_language: LanguageCode = "vi"
    target_language: TargetLanguageCode = "en"
    level: Level = "A2"
    question_text: str | None = Field(default=None, max_length=MAX_QUESTION_TEXT_LENGTH)
    session_context: str | None = Field(default=None, max_length=MAX_SESSION_CONTEXT_LENGTH)
    battery_saver: bool = False
    photo_b64: str | None = Field(default=None, max_length=MAX_MEDIA_B64_LENGTH)
    audio_b64: str | None = Field(default=None, max_length=MAX_MEDIA_B64_LENGTH)


class InferPronunciationRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    reference_term: str = Field(min_length=1, max_length=MAX_REFERENCE_TERM_LENGTH)
    target_language: TargetLanguageCode
    native_language: LanguageCode = "vi"
    audio_b64: str = Field(min_length=1, max_length=MAX_MEDIA_B64_LENGTH)


@dataclass(frozen=True)
class BackendAskResult:
    response_payload: dict[str, Any]
    card_candidate_payloads: list[dict[str, Any]]
    estimated_cost_usd: float
    validated_response: ResponseContract | None = None
    validated_candidates: tuple[CardCandidateContract, ...] | None = None


@dataclass(frozen=True)
class BackendPronunciationResult:
    assessment_payload: dict[str, Any]
    estimated_cost_usd: float
    validated_assessment: PronunciationAssessmentContract | None = None


class InferenceBackend(Protocol):
    """Pluggable VLM & PAM backend port (ADR-0001, ADR-0006)."""

    @property
    def backend_kind(self) -> BackendKind: ...

    @property
    def model_version(self) -> str: ...

    def infer_ask(
        self,
        request: InferAskRequest,
        *,
        photo_buf: bytearray | None,
        audio_buf: bytearray | None,
    ) -> BackendAskResult: ...

    def infer_pronunciation(
        self,
        request: InferPronunciationRequest,
        *,
        audio_buf: bytearray,
    ) -> BackendPronunciationResult: ...

    def close(self) -> None: ...


@dataclass(frozen=True)
class _LanguageFixture:
    term: str
    canonical: str
    phonetic: str
    sense: str
    example_target: str
    example_native: str
    topic: str


_MULTILINGUAL_FIXTURES: dict[TargetLanguageCode, _LanguageFixture] = {
    "en": _LanguageFixture(
        term="cup",
        canonical="cup",
        phonetic="/kʌp/",
        sense="cái cốc, tách",
        example_target="Could I have a cup of tea, please?",
        example_native="Cho tôi xin một tách trà nhé?",
        topic="Dining",
    ),
    "ja": _LanguageFixture(
        term="お茶",
        canonical="お茶",
        phonetic="ocha",
        sense="trà",
        example_target="温かいお茶をください。",
        example_native="Cho tôi một ly trà nóng nhé.",
        topic="Dining",
    ),
    "ko": _LanguageFixture(
        term="커피",
        canonical="커피",
        phonetic="keopi",
        sense="cà phê",
        example_target="아이스 커피 한 잔 주세요.",
        example_native="Cho tôi một ly cà phê đá nhé.",
        topic="Cafe",
    ),
    "zh": _LanguageFixture(
        term="茶杯",
        canonical="茶杯",
        phonetic="chábēi",
        sense="tách trà",
        example_target="请给我一个干净的茶杯。",
        example_native="Làm ơn cho tôi một tách trà sạch.",
        topic="Dining",
    ),
    "fr": _LanguageFixture(
        term="tasse",
        canonical="tasse",
        phonetic="/tas/",
        sense="cái tách",
        example_target="Je voudrais une tasse de café.",
        example_native="Tôi muốn một tách cà phê.",
        topic="Cafe",
    ),
}


class FixtureInferenceBackend:
    """Deterministic multilingual test-only backend; rejected when production is active."""

    def __init__(
        self,
        model_version: str = "gemma4-worker-1.0.0",
        pam_model_version: str = "pam-en-worker-1.0.0",
    ) -> None:
        self._model_version = model_version
        self._pam_model_version = pam_model_version

    @property
    def backend_kind(self) -> BackendKind:
        return "fixture"

    @property
    def model_version(self) -> str:
        return self._model_version

    def infer_ask(
        self,
        request: InferAskRequest,
        *,
        photo_buf: bytearray | None,
        audio_buf: bytearray | None,
    ) -> BackendAskResult:
        fixture = _MULTILINGUAL_FIXTURES[request.target_language]
        response_id = f"worker-resp-{request.ask_id}"
        native_level = format_native_level(request.target_language, request.level)
        lead = f"Ở trình độ {native_level}, từ phù hợp là"
        response_payload: dict[str, Any] = {
            "response_id": response_id,
            "ask_id": request.ask_id,
            "native_language": request.native_language,
            "target_language": request.target_language,
            "processing_mode": "CLOUD",
            "confidence": 0.94,
            "is_low_confidence": False,
            "model_version": self._model_version,
            "segments": [
                {"seq": 0, "lang": request.native_language, "text": lead},
                {"seq": 1, "lang": request.target_language, "text": fixture.term},
                {"seq": 2, "lang": request.native_language, "text": "Ví dụ:"},
                {"seq": 3, "lang": request.target_language, "text": fixture.example_target},
            ],
            "follow_up_suggestion": "Bạn có muốn nghe đọc chậm lại không?",
        }
        candidate_payload: dict[str, Any] = {
            "term": fixture.term,
            "canonical_term": fixture.canonical,
            "part_of_speech": "noun",
            "sense": fixture.sense,
            "phonetic": fixture.phonetic,
            "example": {
                "target": fixture.example_target,
                "native": fixture.example_native,
            },
            "topic": fixture.topic,
            "difficulty": request.level,
            "target_language": request.target_language,
            "native_language": request.native_language,
            "confidence": 0.94,
        }
        return BackendAskResult(
            response_payload=response_payload,
            card_candidate_payloads=[candidate_payload],
            estimated_cost_usd=0.0018,
        )

    def infer_pronunciation(
        self,
        request: InferPronunciationRequest,
        *,
        audio_buf: bytearray,
    ) -> BackendPronunciationResult:
        payload: dict[str, Any] = {
            "overall": 87.0,
            "band": "GOOD",
            "confidence": 0.93,
            "model_version": self._pam_model_version,
            "words": [
                {
                    "text": request.reference_term.strip(),
                    "score": 87.0,
                    "phonemes": [
                        {"expected": "k", "heard": "k", "score": 90.0},
                        {"expected": "ʌ", "heard": "ʌ", "score": 84.0},
                        {"expected": "p", "heard": "p", "score": 87.0},
                    ],
                }
            ],
        }
        return BackendPronunciationResult(assessment_payload=payload, estimated_cost_usd=0.0009)

    def close(self) -> None:
        return None


_FENCE_RE = re.compile(r"```(?:json)?\s*(.*?)\s*```", re.DOTALL | re.IGNORECASE)
_TRAILING_COMMA_RE = re.compile(r",\s*([}\]])")
_SAFE_MODEL_ID_RE = re.compile(r"^[A-Za-z0-9._:/-]+$")
_GEMINI_MODEL_ID_RE = re.compile(r"^[A-Za-z0-9._-]+$")

_NATIVE_LEVEL_LABELS: dict[str, dict[str, str]] = {
    "en": {"A1": "A1", "A2": "A2", "B1": "B1", "B2": "B2", "C1": "C1"},
    "fr": {"A1": "A1", "A2": "A2", "B1": "B1", "B2": "B2", "C1": "C1"},
    "ja": {
        "A1": "JLPT N5",
        "A2": "JLPT N4",
        "B1": "JLPT N3",
        "B2": "JLPT N2",
        "C1": "JLPT N1",
    },
    "ko": {
        "A1": "TOPIK 1",
        "A2": "TOPIK 2",
        "B1": "TOPIK 3",
        "B2": "TOPIK 4",
        "C1": "TOPIK 5–6",
    },
    "zh": {
        "A1": "HSK 1",
        "A2": "HSK 2",
        "B1": "HSK 3",
        "B2": "HSK 4",
        "C1": "HSK 5",
    },
}

_CEFR_DIFFICULTY_MAP: dict[str, Difficulty] = {
    "A1": "A1",
    "A2": "A2",
    "B1": "B1",
    "B2": "B2",
    "C1": "C1",
    "C2": "C2",
}
_JLPT_DIFFICULTY_MAP: dict[str, Difficulty] = {
    "N5": "A1",
    "N4": "A2",
    "N3": "B1",
    "N2": "B2",
    "N1": "C1",
    "N1+": "C2",
}
_TOPIK_DIFFICULTY_MAP: dict[str, Difficulty] = {
    "1": "A1",
    "2": "A2",
    "3": "B1",
    "4": "B2",
    "5": "C1",
    "5-6": "C1",
    "6": "C2",
}
_HSK_DIFFICULTY_MAP: dict[str, Difficulty] = {
    "1": "A1",
    "2": "A2",
    "3": "B1",
    "4": "B2",
    "5": "C1",
    "6": "C2",
}

_CEFR_TOKEN_RE = re.compile(r"^(?:CEFR[\s_-]*)?(A1|A2|B1|B2|C1|C2)$")
_JLPT_TOKEN_RE = re.compile(r"^(?:JLPT[\s_-]*)?(N1\+|N[1-5])$")
_TOPIK_TOKEN_RE = re.compile(r"^TOPIK[\s_-]*(5[\s_-]*6|[1-6])(?:급)?$")
_HSK_TOKEN_RE = re.compile(r"^HSK[\s_-]*([1-6])$")


def format_native_level(target_language: str, level: str) -> str:
    """Project canonical Level (A1..C1) onto the Track's native proficiency label."""
    canonical = level.strip().upper()
    lang_map = _NATIVE_LEVEL_LABELS.get(target_language.strip().lower())
    if lang_map is None:
        return canonical
    return lang_map.get(canonical, canonical)


def _format_prompt_level(target_language: str, level: str) -> str:
    canonical = level.strip().upper()
    native = format_native_level(target_language, canonical)
    if native == canonical:
        return f"CEFR {canonical}"
    return f"{native} (canonical {canonical})"


def normalize_difficulty_token(raw: str) -> Difficulty | None:
    """Normalize canonical CEFR or native JLPT/TOPIK/HSK difficulty tokens to A1..C2."""
    cleaned = re.sub(r"\s+", " ", raw.strip()).replace("\u2013", "-").replace("\u2014", "-").upper()
    if not cleaned:
        return None
    if "(" in cleaned and cleaned.endswith(")"):
        cleaned = cleaned.split("(", 1)[0].strip()

    cefr_match = _CEFR_TOKEN_RE.fullmatch(cleaned)
    if cefr_match:
        return _CEFR_DIFFICULTY_MAP[cefr_match.group(1)]

    jlpt_match = _JLPT_TOKEN_RE.fullmatch(cleaned)
    if jlpt_match:
        return _JLPT_DIFFICULTY_MAP[jlpt_match.group(1)]

    topik_match = _TOPIK_TOKEN_RE.fullmatch(cleaned)
    if topik_match:
        group = topik_match.group(1)
        key = "5-6" if "5" in group and "6" in group else group
        return _TOPIK_DIFFICULTY_MAP[key]

    hsk_match = _HSK_TOKEN_RE.fullmatch(cleaned)
    if hsk_match:
        return _HSK_DIFFICULTY_MAP[hsk_match.group(1)]

    return None


def _validate_base_url(raw_url: str, *, label: str) -> str:
    cleaned = raw_url.strip()
    if not cleaned:
        raise WorkerStartupError(f"{label} must be a non-empty http:// or https:// URL.")
    parsed = urlparse(cleaned)
    if (
        parsed.scheme not in ("http", "https")
        or not parsed.netloc
        or not parsed.hostname
        or parsed.query
        or parsed.fragment
    ):
        raise WorkerStartupError(
            f"{label} must be a valid http:// or https:// URL without query or fragment."
        )
    return cleaned.rstrip("/")


def _validate_model_id(
    raw_model: str,
    *,
    label: str,
    allow_path_separators: bool = True,
) -> str:
    cleaned = raw_model.strip()
    pattern = _SAFE_MODEL_ID_RE if allow_path_separators else _GEMINI_MODEL_ID_RE
    if (
        not cleaned
        or ".." in cleaned
        or "//" in cleaned
        or cleaned.startswith("/")
        or cleaned.endswith("/")
        or not pattern.fullmatch(cleaned)
    ):
        raise WorkerStartupError(f"{label} must be a non-empty safe model identifier.")
    return cleaned


def _validate_timeout_seconds(value: float, *, label: str) -> float:
    if (
        isinstance(value, bool)
        or not isinstance(value, (int, float))
        or not math.isfinite(value)
        or value <= 0
    ):
        raise WorkerStartupError(f"{label} must be a finite positive number.")
    return float(value)


def _detect_image_mime(buf: bytearray) -> str:
    if len(buf) >= 3 and buf[:3] == b"\xff\xd8\xff":
        return "image/jpeg"
    if len(buf) >= 8 and buf[:8] == b"\x89PNG\r\n\x1a\n":
        return "image/png"
    return "image/webp"


def _detect_audio_mime_and_format(buf: bytearray) -> tuple[str, str]:
    if len(buf) >= 4 and buf[:4] == b"OggS":
        return ("audio/ogg", "ogg")
    if len(buf) >= 3 and (buf[:3] == b"ID3" or buf[:2] in (b"\xff\xfb", b"\xff\xf3", b"\xff\xf2")):
        return ("audio/mpeg", "mp3")
    if len(buf) >= 12 and buf[4:8] == b"ftyp":
        return ("audio/mp4", "mp4")
    return ("audio/wav", "wav")


def _extract_balanced_object(text: str) -> str | None:
    start = text.find("{")
    if start < 0:
        return None
    depth = 0
    in_string = False
    escaped = False
    for idx in range(start, len(text)):
        ch = text[idx]
        if in_string:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_string = False
            continue
        if ch == '"':
            in_string = True
        elif ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return text[start : idx + 1]
    return None


def _extract_json_object(raw_text: str) -> dict[str, Any]:
    """Extract and repair a JSON object from model text (handles fences & trailing commas)."""
    text = raw_text.strip()
    if not text:
        raise ValueError("Empty model response")

    candidates: list[str] = [text]
    fence_match = _FENCE_RE.search(text)
    if fence_match:
        candidates.insert(0, fence_match.group(1).strip())

    balanced = _extract_balanced_object(candidates[0])
    if balanced and balanced not in candidates:
        candidates.append(balanced)
    balanced_raw = _extract_balanced_object(text)
    if balanced_raw and balanced_raw not in candidates:
        candidates.append(balanced_raw)

    for candidate in candidates:
        for variant in (candidate, _TRAILING_COMMA_RE.sub(r"\1", candidate)):
            try:
                parsed = json.loads(variant)
                if isinstance(parsed, dict):
                    return parsed
            except json.JSONDecodeError:
                continue
    raise ValueError("payload: invalid_json_object")


def _build_ask_system_prompt(request: InferAskRequest) -> str:
    brevity = (
        "Keep explanations concise because BatterySaver is active."
        if request.battery_saver
        else "Keep explanations clear, natural, and learner-friendly."
    )
    prompt_level = _format_prompt_level(request.target_language, request.level)
    return (
        "You are Wordway's contextual bilingual language tutor. "
        f"The learner's native language is '{request.native_language}', "
        f"active target language is '{request.target_language}', "
        f"and proficiency Level is '{prompt_level}'. "
        f"{brevity} "
        "Return ONLY valid JSON with top-level keys 'response' and 'card_candidates'. "
        "'response' MUST include: confidence (0.0-1.0), is_low_confidence (boolean), "
        "segments (non-empty list of {seq: int starting at 0, lang: one of "
        f"'{request.native_language}' or '{request.target_language}', text: non-empty string}} "
        "alternating languages cleanly for voice switching), and optional follow_up_suggestion. "
        "'card_candidates' MUST be a list (0-3 items) where each item includes: "
        "term, canonical_term (trimmed lowercase), part_of_speech (one of noun, verb, adjective, "
        "adverb, phrase, interjection, preposition, conjunction, pronoun, numeral, other), "
        "sense (in native_language), phonetic, example ({target, native}), topic, "
        "difficulty (canonical A1-C2 enum), and optional confidence (0.0-1.0). "
        "If the photo or question is unclear, set is_low_confidence=true and explain uncertainty "
        "instead of fabricating an answer."
    )


def _build_ask_user_prompt(request: InferAskRequest, has_photo: bool, has_audio: bool) -> str:
    lines: list[str] = [
        f"ask_id: {request.ask_id}",
        f"native_language: {request.native_language}",
        f"target_language: {request.target_language}",
        f"level: {_format_prompt_level(request.target_language, request.level)}",
    ]
    if request.session_context:
        lines.append(f"session_context: {request.session_context}")
    if request.question_text:
        lines.append(f"question: {request.question_text.strip()}")
    if has_photo:
        lines.append("media: attached photo")
    if has_audio:
        lines.append("media: attached spoken audio")
    return "\n".join(lines)


def _build_pam_system_prompt() -> str:
    return (
        "You are Wordway's English PronunciationAssessment (PAM) evaluator. "
        "Perform phoneme-level evaluation against the expected English Term, strictly decoupled "
        "from ASR transcription confidence. "
        "Return ONLY valid JSON with keys: overall (number 0-100), "
        "band ('GOOD' | 'CLOSE' | 'NEEDS_PRACTICE'), confidence (number 0-1), and "
        "words (non-empty list of {text, score (0-100), phonemes: [{expected: string|null, "
        "heard: string|null, score (0-100), error?: 'omission'|'substitution'|'insertion'}]}). "
        "Omit 'error' when the phoneme matches cleanly. "
        "For 'omission', expected must be non-null and heard must be null. "
        "For 'insertion', expected must be null and heard must be non-null."
    )


def _build_pam_user_prompt(request: InferPronunciationRequest) -> str:
    return (
        f"Evaluate the attached English PronunciationAttempt for expected Term: "
        f"'{request.reference_term.strip()}' (target_language={request.target_language}, "
        f"native_language={request.native_language}). Return JSON only."
    )


def _band_from_overall(overall: float) -> str:
    if overall >= 80.0:
        return "GOOD"
    if overall >= 60.0:
        return "CLOSE"
    return "NEEDS_PRACTICE"


def _require_str(mapping: Mapping[str, Any], key: str, path: str) -> str:
    value = mapping.get(key)
    if not isinstance(value, str):
        raise ValueError(f"{path}: string_type")
    stripped = value.strip()
    if not stripped:
        raise ValueError(f"{path}: string_too_short")
    return stripped


def _is_valid_token_count(value: object) -> TypeGuard[int | float]:
    return (
        isinstance(value, (int, float))
        and not isinstance(value, bool)
        and math.isfinite(value)
        and value >= 0
    )


def _estimate_token_cost(
    usage: Any,
    *,
    prompt_key: str,
    completion_key: str,
    prompt_rate: float,
    completion_rate: float,
    fallback: float,
) -> float:
    if isinstance(usage, dict):
        prompt_tokens = usage.get(prompt_key)
        completion_tokens = usage.get(completion_key)
        if _is_valid_token_count(prompt_tokens) and _is_valid_token_count(completion_tokens):
            # Conservative low-cost Beta / L4 blended estimate
            cost = (float(prompt_tokens) * prompt_rate) + (
                float(completion_tokens) * completion_rate
            )
            if math.isfinite(cost):
                return round(max(cost, 0.0001), 6)
    return fallback


def _normalize_ask(
    parsed: dict[str, Any],
    request: InferAskRequest,
    model_version: str,
    validator: ContractValidator,
) -> tuple[
    dict[str, Any],
    list[dict[str, Any]],
    ResponseContract,
    tuple[CardCandidateContract, ...],
]:
    raw_resp = parsed.get("response")
    if not isinstance(raw_resp, dict):
        raise ValueError("response: object_type")

    raw_confidence = raw_resp.get("confidence", 0.85)
    if (
        not isinstance(raw_confidence, (int, float))
        or isinstance(raw_confidence, bool)
        or not math.isfinite(raw_confidence)
    ):
        raise ValueError("response.confidence: float_type")
    confidence = float(raw_confidence)

    raw_low_conf = raw_resp.get("is_low_confidence")
    is_low_conf = bool(raw_low_conf) if isinstance(raw_low_conf, bool) else confidence < 0.6

    raw_segments = raw_resp.get("segments")
    if not isinstance(raw_segments, list) or not raw_segments:
        raise ValueError("response.segments: list_min_length")

    segments: list[dict[str, Any]] = []
    for idx, seg in enumerate(raw_segments):
        if not isinstance(seg, dict):
            raise ValueError(f"response.segments.{idx}: object_type")
        seq = seg.get("seq", idx)
        if not isinstance(seq, int) or isinstance(seq, bool):
            seq = idx
        segments.append(
            {
                "seq": seq,
                "lang": _require_str(seg, "lang", f"response.segments.{idx}.lang"),
                "text": _require_str(seg, "text", f"response.segments.{idx}.text"),
            }
        )

    raw_resp_id = raw_resp.get("response_id")
    response_id = (
        raw_resp_id.strip()
        if isinstance(raw_resp_id, str) and raw_resp_id.strip()
        else f"worker-resp-{request.ask_id}"
    )

    response_payload: dict[str, Any] = {
        "response_id": response_id,
        "ask_id": request.ask_id,
        "native_language": request.native_language,
        "target_language": request.target_language,
        "processing_mode": "CLOUD",
        "confidence": confidence,
        "is_low_confidence": is_low_conf,
        "model_version": model_version,
        "segments": segments,
    }
    raw_follow_up = raw_resp.get("follow_up_suggestion")
    if isinstance(raw_follow_up, str) and raw_follow_up.strip():
        response_payload["follow_up_suggestion"] = raw_follow_up.strip()

    resp_errors = validator.validate_json_schema_summary("response", response_payload)
    if resp_errors:
        raise ValueError(f"response schema errors ({'; '.join(resp_errors)})")
    try:
        parsed_response = validator.parse_response(response_payload)
    except ValidationError as exc:
        raise ValueError(
            f"response validation errors ({format_pydantic_error_summary(exc)})"
        ) from exc

    raw_candidates = parsed.get("card_candidates", [])
    if not isinstance(raw_candidates, list):
        raise ValueError("card_candidates: list_type")

    normalized_candidates: list[dict[str, Any]] = []
    parsed_candidates: list[CardCandidateContract] = []
    for idx, item in enumerate(raw_candidates):
        if not isinstance(item, dict):
            raise ValueError(f"card_candidates.{idx}: object_type")
        prefix = f"card_candidates.{idx}"
        term = _require_str(item, "term", f"{prefix}.term")
        if "canonical_term" in item:
            canonical_term = _require_str(
                item, "canonical_term", f"{prefix}.canonical_term"
            ).lower()
        else:
            canonical_term = term.lower()
        raw_example = item.get("example")
        if not isinstance(raw_example, dict):
            raise ValueError(f"{prefix}.example: object_type")
        if "difficulty" in item:
            raw_difficulty = _require_str(item, "difficulty", f"{prefix}.difficulty")
            normalized_diff = normalize_difficulty_token(raw_difficulty)
            difficulty: str = (
                normalized_diff if normalized_diff is not None else raw_difficulty.upper()
            )
        else:
            difficulty = request.level

        cand_payload: dict[str, Any] = {
            "term": term,
            "canonical_term": canonical_term,
            "part_of_speech": _require_str(
                item, "part_of_speech", f"{prefix}.part_of_speech"
            ).lower(),
            "sense": _require_str(item, "sense", f"{prefix}.sense"),
            "phonetic": _require_str(item, "phonetic", f"{prefix}.phonetic"),
            "example": {
                "target": _require_str(raw_example, "target", f"{prefix}.example.target"),
                "native": _require_str(raw_example, "native", f"{prefix}.example.native"),
            },
            "topic": _require_str(item, "topic", f"{prefix}.topic"),
            "difficulty": difficulty,
            "target_language": request.target_language,
            "native_language": request.native_language,
        }
        cand_conf = item.get("confidence")
        if isinstance(cand_conf, (int, float)) and not isinstance(cand_conf, bool):
            cand_payload["confidence"] = float(cand_conf)

        cand_errors = validator.validate_json_schema_summary("card-candidate", cand_payload)
        if cand_errors:
            raise ValueError(f"{prefix} schema errors ({'; '.join(cand_errors)})")
        try:
            parsed_candidates.append(validator.parse_card_candidate(cand_payload))
        except ValidationError as exc:
            raise ValueError(
                f"{prefix} validation errors ({format_pydantic_error_summary(exc)})"
            ) from exc
        normalized_candidates.append(cand_payload)

    return response_payload, normalized_candidates, parsed_response, tuple(parsed_candidates)


def _normalize_pronunciation(
    parsed: dict[str, Any],
    request: InferPronunciationRequest,
    model_version: str,
    validator: ContractValidator,
) -> tuple[dict[str, Any], PronunciationAssessmentContract]:
    raw_overall = parsed.get("overall")
    if (
        not isinstance(raw_overall, (int, float))
        or isinstance(raw_overall, bool)
        or not math.isfinite(raw_overall)
    ):
        raise ValueError("overall: float_type")
    overall = float(raw_overall)

    raw_confidence = parsed.get("confidence", 0.85)
    if (
        not isinstance(raw_confidence, (int, float))
        or isinstance(raw_confidence, bool)
        or not math.isfinite(raw_confidence)
    ):
        raise ValueError("confidence: float_type")
    confidence = float(raw_confidence)

    raw_band = parsed.get("band")
    band = (
        raw_band.strip().upper()
        if isinstance(raw_band, str) and raw_band.strip()
        else _band_from_overall(overall)
    )

    raw_words = parsed.get("words")
    if not isinstance(raw_words, list) or not raw_words:
        raise ValueError("words: list_min_length")

    words: list[dict[str, Any]] = []
    for w_idx, raw_word in enumerate(raw_words):
        if not isinstance(raw_word, dict):
            raise ValueError(f"words.{w_idx}: object_type")
        raw_w_score = raw_word.get("score")
        if (
            not isinstance(raw_w_score, (int, float))
            or isinstance(raw_w_score, bool)
            or not math.isfinite(raw_w_score)
        ):
            raise ValueError(f"words.{w_idx}.score: float_type")
        raw_phonemes = raw_word.get("phonemes")
        if not isinstance(raw_phonemes, list) or not raw_phonemes:
            raise ValueError(f"words.{w_idx}.phonemes: list_min_length")

        phonemes: list[dict[str, Any]] = []
        for p_idx, raw_ph in enumerate(raw_phonemes):
            if not isinstance(raw_ph, dict):
                raise ValueError(f"words.{w_idx}.phonemes.{p_idx}: object_type")
            raw_p_score = raw_ph.get("score")
            if (
                not isinstance(raw_p_score, (int, float))
                or isinstance(raw_p_score, bool)
                or not math.isfinite(raw_p_score)
            ):
                raise ValueError(f"words.{w_idx}.phonemes.{p_idx}.score: float_type")
            ph_entry: dict[str, Any] = {
                "expected": raw_ph.get("expected"),
                "heard": raw_ph.get("heard"),
                "score": float(raw_p_score),
            }
            raw_err = raw_ph.get("error")
            if raw_err is not None:
                if not isinstance(raw_err, str):
                    raise ValueError(f"words.{w_idx}.phonemes.{p_idx}.error: string_type")
                if raw_err.strip():
                    ph_entry["error"] = raw_err.strip().lower()
            phonemes.append(ph_entry)

        word_text = (
            _require_str(raw_word, "text", f"words.{w_idx}.text")
            if "text" in raw_word
            else request.reference_term.strip()
        )
        words.append(
            {
                "text": word_text,
                "score": float(raw_w_score),
                "phonemes": phonemes,
            }
        )

    payload: dict[str, Any] = {
        "overall": overall,
        "band": band,
        "confidence": confidence,
        "model_version": model_version,
        "words": words,
    }
    schema_errors = validator.validate_json_schema_summary("pronunciation-assessment", payload)
    if schema_errors:
        raise ValueError(f"pronunciation schema errors ({'; '.join(schema_errors)})")
    try:
        parsed_assessment = validator.parse_pronunciation_assessment(payload)
    except ValidationError as exc:
        raise ValueError(
            f"pronunciation validation errors ({format_pydantic_error_summary(exc)})"
        ) from exc
    return payload, parsed_assessment


_POOLED_HTTP_LIMITS = httpx.Limits(
    max_connections=32,
    max_keepalive_connections=16,
    keepalive_expiry=30.0,
)


def _build_pooled_client(
    timeout_seconds: float,
    transport: httpx.BaseTransport | None,
) -> httpx.Client:
    return httpx.Client(
        timeout=timeout_seconds,
        transport=transport,
        limits=_POOLED_HTTP_LIMITS,
    )


def _remaining_timeout(deadline: float, backend_kind: BackendKind) -> float:
    remaining = deadline - time.monotonic()
    if remaining <= 0:
        raise WorkerDomainError(
            504,
            "INFERENCE_TIMEOUT",
            f"Upstream {backend_kind} inference request timed out.",
        )
    return remaining


def _post_upstream_json(
    client: httpx.Client,
    *,
    backend_kind: BackendKind,
    url: str,
    headers: dict[str, str],
    body: dict[str, Any],
    timeout_seconds: float,
) -> httpx.Response:
    try:
        response = client.post(url, headers=headers, json=body, timeout=timeout_seconds)
    except httpx.TimeoutException as exc:
        raise WorkerDomainError(
            504,
            "INFERENCE_TIMEOUT",
            f"Upstream {backend_kind} inference request timed out.",
        ) from exc
    except httpx.HTTPError as exc:
        raise WorkerDomainError(
            503,
            "SERVICE_UNAVAILABLE",
            f"Upstream {backend_kind} inference endpoint is unavailable.",
        ) from exc

    if response.status_code == 429:
        raise WorkerDomainError(
            429,
            "RATE_LIMITED",
            f"Upstream {backend_kind} inference backend rate-limited the request.",
        )
    if response.status_code >= 500:
        raise WorkerDomainError(
            503,
            "SERVICE_UNAVAILABLE",
            f"Upstream {backend_kind} inference backend returned HTTP {response.status_code}.",
        )
    if response.status_code >= 400:
        raise WorkerDomainError(
            502,
            "INFERENCE_UPSTREAM_ERROR",
            f"Upstream {backend_kind} inference backend rejected the request "
            f"(HTTP {response.status_code}).",
        )
    return response


def _chat_completions_url(base_url: str) -> str:
    clean = base_url.rstrip("/")
    if clean.endswith("/chat/completions"):
        return clean
    if clean.endswith("/v1"):
        return f"{clean}/chat/completions"
    return f"{clean}/v1/chat/completions"


def _estimate_openai_cost(usage: Any, fallback: float) -> float:
    return _estimate_token_cost(
        usage,
        prompt_key="prompt_tokens",
        completion_key="completion_tokens",
        prompt_rate=0.00000015,
        completion_rate=0.00000060,
        fallback=fallback,
    )


class OpenAICompatibleBackend:
    """Backend for self-hosted vLLM (GCP L4 Gemma 4) and managed OpenAI-compatible APIs."""

    def __init__(
        self,
        *,
        backend_kind: Literal["vllm", "openai_compat"],
        base_url: str,
        api_key: str | None = None,
        model: str = DEFAULT_OPENAI_MODEL,
        pam_model: str | None = None,
        timeout_seconds: float = DEFAULT_TIMEOUT_SECONDS,
        max_repair_attempts: int = 1,
        validator: ContractValidator | None = None,
        transport: httpx.BaseTransport | None = None,
    ) -> None:
        validated_base_url = _validate_base_url(base_url, label=f"{backend_kind} base_url")
        if backend_kind == "openai_compat" and not (api_key and api_key.strip()):
            raise WorkerStartupError(
                "openai_compat backend requires WORDWAY_OPENAI_API_KEY to be set"
            )
        validated_model = _validate_model_id(model, label=f"{backend_kind} model")
        validated_pam_model = (
            _validate_model_id(pam_model, label=f"{backend_kind} pam_model")
            if pam_model is not None
            else validated_model
        )
        validated_timeout = _validate_timeout_seconds(
            timeout_seconds,
            label=f"{backend_kind} timeout_seconds",
        )
        self._backend_kind: Literal["vllm", "openai_compat"] = backend_kind
        self._base_url = validated_base_url
        self._api_key = api_key.strip() if api_key else None
        self._model = validated_model
        self._pam_model = validated_pam_model
        self._timeout_seconds = validated_timeout
        self._max_repair_attempts = max(0, max_repair_attempts)
        self._validator = validator or ContractValidator()
        self._client = _build_pooled_client(validated_timeout, transport)

    def close(self) -> None:
        if not self._client.is_closed:
            self._client.close()

    @property
    def backend_kind(self) -> BackendKind:
        return self._backend_kind

    @property
    def model_version(self) -> str:
        return self._model

    def _post_chat_completion(
        self,
        *,
        model: str,
        messages: list[dict[str, Any]],
        deadline: float,
    ) -> tuple[str, Any]:
        url = _chat_completions_url(self._base_url)
        headers: dict[str, str] = {"Content-Type": "application/json"}
        if self._api_key:
            headers["Authorization"] = f"Bearer {self._api_key}"

        body: dict[str, Any] = {
            "model": model,
            "messages": messages,
            "temperature": 0.2,
            "response_format": {"type": "json_object"},
        }
        response = _post_upstream_json(
            self._client,
            backend_kind=self._backend_kind,
            url=url,
            headers=headers,
            body=body,
            timeout_seconds=_remaining_timeout(deadline, self._backend_kind),
        )

        try:
            data = response.json()
            if not isinstance(data, dict):
                raise ValueError("Response envelope must be a JSON object")
            choices = data["choices"]
            content = choices[0]["message"]["content"]
            if isinstance(content, list):
                text_parts = [
                    part["text"]
                    for part in content
                    if isinstance(part, dict)
                    and part.get("type") == "text"
                    and isinstance(part.get("text"), str)
                ]
                raw_text = "\n".join(text_parts)
            elif isinstance(content, str):
                raw_text = content
            else:
                raise ValueError("Unsupported message content type")
            return raw_text, data.get("usage")
        except (ValueError, KeyError, IndexError, TypeError) as exc:
            raise WorkerDomainError(
                502,
                "INFERENCE_UPSTREAM_ERROR",
                f"Malformed response envelope from {self._backend_kind} backend.",
            ) from exc

    def infer_ask(
        self,
        request: InferAskRequest,
        *,
        photo_buf: bytearray | None,
        audio_buf: bytearray | None,
    ) -> BackendAskResult:
        deadline = time.monotonic() + self._timeout_seconds
        system_prompt = _build_ask_system_prompt(request)
        user_prompt = _build_ask_user_prompt(
            request,
            has_photo=bool(photo_buf),
            has_audio=bool(audio_buf),
        )
        user_parts: list[dict[str, Any]] = [{"type": "text", "text": user_prompt}]
        if photo_buf and len(photo_buf) > 0:
            mime = _detect_image_mime(photo_buf)
            photo_b64 = base64.b64encode(photo_buf).decode("ascii")
            user_parts.append(
                {
                    "type": "image_url",
                    "image_url": {
                        "url": f"data:{mime};base64,{photo_b64}",
                        "detail": "low" if request.battery_saver else "auto",
                    },
                }
            )
        if audio_buf and len(audio_buf) > 0:
            _, audio_fmt = _detect_audio_mime_and_format(audio_buf)
            audio_b64 = base64.b64encode(audio_buf).decode("ascii")
            user_parts.append(
                {
                    "type": "input_audio",
                    "input_audio": {
                        "data": audio_b64,
                        "format": audio_fmt,
                    },
                }
            )

        messages: list[dict[str, Any]] = [
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": user_parts},
        ]
        repair_base: list[dict[str, Any]] = [
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": user_prompt},
        ]

        last_error = ""
        for attempt in range(self._max_repair_attempts + 1):
            raw_text, usage = self._post_chat_completion(
                model=self._model,
                messages=messages,
                deadline=deadline,
            )
            try:
                parsed = _extract_json_object(raw_text)
                (
                    response_payload,
                    candidate_payloads,
                    validated_response,
                    validated_candidates,
                ) = _normalize_ask(
                    parsed,
                    request,
                    self._model,
                    self._validator,
                )
                fallback_cost = 0.0012 if self._backend_kind == "vllm" else 0.0020
                return BackendAskResult(
                    response_payload=response_payload,
                    card_candidate_payloads=candidate_payloads,
                    estimated_cost_usd=_estimate_openai_cost(usage, fallback_cost),
                    validated_response=validated_response,
                    validated_candidates=validated_candidates,
                )
            except ValueError as exc:
                last_error = str(exc)
                if attempt < self._max_repair_attempts:
                    repair_base = [
                        *repair_base,
                        {"role": "assistant", "content": raw_text},
                        {
                            "role": "user",
                            "content": (
                                "Your previous output failed Wordway schema validation: "
                                f"{last_error}. Return ONLY a corrected valid JSON object."
                            ),
                        },
                    ]
                    messages = repair_base
                    continue
        raise WorkerDomainError(
            502,
            "INFERENCE_CONTRACT_VIOLATION",
            f"Upstream {self._backend_kind} output failed contract validation: {last_error}",
        )

    def infer_pronunciation(
        self,
        request: InferPronunciationRequest,
        *,
        audio_buf: bytearray,
    ) -> BackendPronunciationResult:
        deadline = time.monotonic() + self._timeout_seconds
        _, audio_fmt = _detect_audio_mime_and_format(audio_buf)
        audio_b64 = base64.b64encode(audio_buf).decode("ascii")
        system_prompt = _build_pam_system_prompt()
        user_prompt = _build_pam_user_prompt(request)

        messages: list[dict[str, Any]] = [
            {"role": "system", "content": system_prompt},
            {
                "role": "user",
                "content": [
                    {"type": "text", "text": user_prompt},
                    {
                        "type": "input_audio",
                        "input_audio": {
                            "data": audio_b64,
                            "format": audio_fmt,
                        },
                    },
                ],
            },
        ]
        repair_base: list[dict[str, Any]] = [
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": user_prompt},
        ]

        last_error = ""
        for attempt in range(self._max_repair_attempts + 1):
            raw_text, usage = self._post_chat_completion(
                model=self._pam_model,
                messages=messages,
                deadline=deadline,
            )
            try:
                parsed = _extract_json_object(raw_text)
                assessment_payload, validated_assessment = _normalize_pronunciation(
                    parsed,
                    request,
                    self._pam_model,
                    self._validator,
                )
                return BackendPronunciationResult(
                    assessment_payload=assessment_payload,
                    estimated_cost_usd=_estimate_openai_cost(usage, 0.0009),
                    validated_assessment=validated_assessment,
                )
            except ValueError as exc:
                last_error = str(exc)
                if attempt < self._max_repair_attempts:
                    repair_base = [
                        *repair_base,
                        {"role": "assistant", "content": raw_text},
                        {
                            "role": "user",
                            "content": (
                                "Your previous PronunciationAssessment JSON failed schema "
                                f"validation: {last_error}. Return ONLY valid JSON."
                            ),
                        },
                    ]
                    messages = repair_base
                    continue
        raise WorkerDomainError(
            502,
            "INFERENCE_CONTRACT_VIOLATION",
            f"Upstream {self._backend_kind} PAM output failed contract validation: {last_error}",
        )


_GEMINI_ASK_RESPONSE_SCHEMA: dict[str, Any] = {
    "type": "OBJECT",
    "required": ["response", "card_candidates"],
    "properties": {
        "response": {
            "type": "OBJECT",
            "required": ["confidence", "is_low_confidence", "segments"],
            "properties": {
                "confidence": {"type": "NUMBER"},
                "is_low_confidence": {"type": "BOOLEAN"},
                "segments": {
                    "type": "ARRAY",
                    "items": {
                        "type": "OBJECT",
                        "required": ["seq", "lang", "text"],
                        "properties": {
                            "seq": {"type": "INTEGER"},
                            "lang": {
                                "type": "STRING",
                                "enum": list(get_args(LanguageCode)),
                            },
                            "text": {"type": "STRING"},
                        },
                    },
                },
                "follow_up_suggestion": {"type": "STRING", "nullable": True},
            },
        },
        "card_candidates": {
            "type": "ARRAY",
            "items": {
                "type": "OBJECT",
                "required": [
                    "term",
                    "canonical_term",
                    "part_of_speech",
                    "sense",
                    "phonetic",
                    "example",
                    "topic",
                    "difficulty",
                ],
                "properties": {
                    "term": {"type": "STRING"},
                    "canonical_term": {"type": "STRING"},
                    "part_of_speech": {
                        "type": "STRING",
                        "enum": list(get_args(PartOfSpeech)),
                    },
                    "sense": {"type": "STRING"},
                    "phonetic": {"type": "STRING"},
                    "example": {
                        "type": "OBJECT",
                        "required": ["target", "native"],
                        "properties": {
                            "target": {"type": "STRING"},
                            "native": {"type": "STRING"},
                        },
                    },
                    "topic": {"type": "STRING"},
                    "difficulty": {
                        "type": "STRING",
                        "enum": list(get_args(Difficulty)),
                    },
                    "confidence": {"type": "NUMBER", "nullable": True},
                },
            },
        },
    },
}

_GEMINI_PAM_RESPONSE_SCHEMA: dict[str, Any] = {
    "type": "OBJECT",
    "required": ["overall", "band", "confidence", "words"],
    "properties": {
        "overall": {"type": "NUMBER"},
        "band": {"type": "STRING", "enum": list(get_args(Band))},
        "confidence": {"type": "NUMBER"},
        "words": {
            "type": "ARRAY",
            "items": {
                "type": "OBJECT",
                "required": ["text", "score", "phonemes"],
                "properties": {
                    "text": {"type": "STRING"},
                    "score": {"type": "NUMBER"},
                    "phonemes": {
                        "type": "ARRAY",
                        "items": {
                            "type": "OBJECT",
                            "required": ["expected", "heard", "score"],
                            "properties": {
                                "expected": {"type": "STRING", "nullable": True},
                                "heard": {"type": "STRING", "nullable": True},
                                "score": {"type": "NUMBER"},
                                "error": {
                                    "type": "STRING",
                                    "enum": list(get_args(PhonemeErrorType)),
                                    "nullable": True,
                                },
                            },
                        },
                    },
                },
            },
        },
    },
}


def _estimate_gemini_cost(usage: Any, fallback: float) -> float:
    return _estimate_token_cost(
        usage,
        prompt_key="promptTokenCount",
        completion_key="candidatesTokenCount",
        prompt_rate=0.00000010,
        completion_rate=0.00000040,
        fallback=fallback,
    )


class GeminiApiBackend:
    """Backend for managed Gemini generateContent REST API with inline media & schema."""

    def __init__(
        self,
        *,
        api_key: str,
        model: str = DEFAULT_GEMINI_MODEL,
        base_url: str = DEFAULT_GEMINI_BASE_URL,
        timeout_seconds: float = DEFAULT_TIMEOUT_SECONDS,
        max_repair_attempts: int = 1,
        validator: ContractValidator | None = None,
        transport: httpx.BaseTransport | None = None,
    ) -> None:
        if not api_key.strip():
            raise WorkerStartupError("gemini backend requires WORDWAY_GEMINI_API_KEY to be set")
        self._api_key = api_key.strip()
        self._model = _validate_model_id(
            model,
            label="gemini model",
            allow_path_separators=False,
        )
        self._base_url = _validate_base_url(base_url, label="gemini base_url")
        self._timeout_seconds = _validate_timeout_seconds(
            timeout_seconds,
            label="gemini timeout_seconds",
        )
        self._max_repair_attempts = max(0, max_repair_attempts)
        self._validator = validator or ContractValidator()
        self._client = _build_pooled_client(self._timeout_seconds, transport)

    def close(self) -> None:
        if not self._client.is_closed:
            self._client.close()

    @property
    def backend_kind(self) -> BackendKind:
        return "gemini"

    @property
    def model_version(self) -> str:
        return self._model

    def _post_generate_content(
        self,
        *,
        system_prompt: str,
        contents: list[dict[str, Any]],
        response_schema: dict[str, Any],
        deadline: float,
    ) -> tuple[str, Any]:
        url = f"{self._base_url}/models/{self._model}:generateContent"
        headers = {
            "Content-Type": "application/json",
            "x-goog-api-key": self._api_key,
        }
        body: dict[str, Any] = {
            "systemInstruction": {"parts": [{"text": system_prompt}]},
            "contents": contents,
            "generationConfig": {
                "temperature": 0.2,
                "responseMimeType": "application/json",
                "responseSchema": response_schema,
            },
        }
        response = _post_upstream_json(
            self._client,
            backend_kind="gemini",
            url=url,
            headers=headers,
            body=body,
            timeout_seconds=_remaining_timeout(deadline, "gemini"),
        )

        try:
            data = response.json()
            if not isinstance(data, dict):
                raise ValueError("Response envelope must be a JSON object")
            candidates = data["candidates"]
            parts = candidates[0]["content"]["parts"]
            text_parts = [
                p["text"] for p in parts if isinstance(p, dict) and isinstance(p.get("text"), str)
            ]
            if not text_parts:
                raise ValueError("Missing text parts in Gemini candidate")
            return "\n".join(text_parts), data.get("usageMetadata")
        except (ValueError, KeyError, IndexError, TypeError) as exc:
            raise WorkerDomainError(
                502,
                "INFERENCE_UPSTREAM_ERROR",
                "Malformed response envelope from gemini backend.",
            ) from exc

    def infer_ask(
        self,
        request: InferAskRequest,
        *,
        photo_buf: bytearray | None,
        audio_buf: bytearray | None,
    ) -> BackendAskResult:
        deadline = time.monotonic() + self._timeout_seconds
        user_prompt = _build_ask_user_prompt(
            request,
            has_photo=bool(photo_buf),
            has_audio=bool(audio_buf),
        )
        user_parts: list[dict[str, Any]] = [{"text": user_prompt}]
        if photo_buf and len(photo_buf) > 0:
            user_parts.append(
                {
                    "inlineData": {
                        "mimeType": _detect_image_mime(photo_buf),
                        "data": base64.b64encode(photo_buf).decode("ascii"),
                    }
                }
            )
        if audio_buf and len(audio_buf) > 0:
            audio_mime, _ = _detect_audio_mime_and_format(audio_buf)
            user_parts.append(
                {
                    "inlineData": {
                        "mimeType": audio_mime,
                        "data": base64.b64encode(audio_buf).decode("ascii"),
                    }
                }
            )

        system_prompt = _build_ask_system_prompt(request)
        contents: list[dict[str, Any]] = [{"role": "user", "parts": user_parts}]
        repair_base: list[dict[str, Any]] = [{"role": "user", "parts": [{"text": user_prompt}]}]

        last_error = ""
        for attempt in range(self._max_repair_attempts + 1):
            raw_text, usage = self._post_generate_content(
                system_prompt=system_prompt,
                contents=contents,
                response_schema=_GEMINI_ASK_RESPONSE_SCHEMA,
                deadline=deadline,
            )
            try:
                parsed = _extract_json_object(raw_text)
                (
                    response_payload,
                    candidate_payloads,
                    validated_response,
                    validated_candidates,
                ) = _normalize_ask(
                    parsed,
                    request,
                    self._model,
                    self._validator,
                )
                return BackendAskResult(
                    response_payload=response_payload,
                    card_candidate_payloads=candidate_payloads,
                    estimated_cost_usd=_estimate_gemini_cost(usage, 0.0008),
                    validated_response=validated_response,
                    validated_candidates=validated_candidates,
                )
            except ValueError as exc:
                last_error = str(exc)
                if attempt < self._max_repair_attempts:
                    repair_base = [
                        *repair_base,
                        {"role": "model", "parts": [{"text": raw_text}]},
                        {
                            "role": "user",
                            "parts": [
                                {
                                    "text": (
                                        "Your previous JSON failed Wordway contract validation: "
                                        f"{last_error}. Return ONLY a corrected JSON object."
                                    )
                                }
                            ],
                        },
                    ]
                    contents = repair_base
                    continue
        raise WorkerDomainError(
            502,
            "INFERENCE_CONTRACT_VIOLATION",
            f"Upstream gemini output failed contract validation: {last_error}",
        )

    def infer_pronunciation(
        self,
        request: InferPronunciationRequest,
        *,
        audio_buf: bytearray,
    ) -> BackendPronunciationResult:
        deadline = time.monotonic() + self._timeout_seconds
        audio_mime, _ = _detect_audio_mime_and_format(audio_buf)
        user_prompt = _build_pam_user_prompt(request)
        user_parts: list[dict[str, Any]] = [
            {"text": user_prompt},
            {
                "inlineData": {
                    "mimeType": audio_mime,
                    "data": base64.b64encode(audio_buf).decode("ascii"),
                }
            },
        ]

        system_prompt = _build_pam_system_prompt()
        contents: list[dict[str, Any]] = [{"role": "user", "parts": user_parts}]
        repair_base: list[dict[str, Any]] = [{"role": "user", "parts": [{"text": user_prompt}]}]

        last_error = ""
        for attempt in range(self._max_repair_attempts + 1):
            raw_text, usage = self._post_generate_content(
                system_prompt=system_prompt,
                contents=contents,
                response_schema=_GEMINI_PAM_RESPONSE_SCHEMA,
                deadline=deadline,
            )
            try:
                parsed = _extract_json_object(raw_text)
                assessment_payload, validated_assessment = _normalize_pronunciation(
                    parsed,
                    request,
                    self._model,
                    self._validator,
                )
                return BackendPronunciationResult(
                    assessment_payload=assessment_payload,
                    estimated_cost_usd=_estimate_gemini_cost(usage, 0.0006),
                    validated_assessment=validated_assessment,
                )
            except ValueError as exc:
                last_error = str(exc)
                if attempt < self._max_repair_attempts:
                    repair_base = [
                        *repair_base,
                        {"role": "model", "parts": [{"text": raw_text}]},
                        {
                            "role": "user",
                            "parts": [
                                {
                                    "text": (
                                        "Your previous PronunciationAssessment JSON failed schema "
                                        f"validation: {last_error}. Return ONLY valid JSON."
                                    )
                                }
                            ],
                        },
                    ]
                    contents = repair_base
                    continue
        raise WorkerDomainError(
            502,
            "INFERENCE_CONTRACT_VIOLATION",
            f"Upstream gemini PAM output failed contract validation: {last_error}",
        )


def is_production_env(env: Mapping[str, str] | None = None) -> bool:
    source = os.environ if env is None else env
    wordway_env = source.get("WORDWAY_ENV", "").strip().lower()
    node_env = source.get("NODE_ENV", "").strip().lower()
    return wordway_env == "production" or node_env == "production"


def build_backend_from_env(
    env: Mapping[str, str] | None = None,
    *,
    validator: ContractValidator | None = None,
    transport: httpx.BaseTransport | None = None,
) -> InferenceBackend:
    """Resolve and validate the configured InferenceBackend with production fail-fast guards."""
    source = os.environ if env is None else env
    production = is_production_env(source)
    raw_kind = source.get("WORDWAY_INFERENCE_BACKEND", "").strip().lower()

    if not raw_kind:
        if production:
            raise WorkerStartupError(
                "WORDWAY_INFERENCE_BACKEND must be explicitly set to 'vllm', "
                "'openai_compat', or 'gemini' in production (fixture is forbidden)."
            )
        raw_kind = "fixture"

    if raw_kind not in SUPPORTED_BACKENDS:
        raise WorkerStartupError(
            f"Unsupported WORDWAY_INFERENCE_BACKEND='{raw_kind}'. "
            f"Expected one of: {', '.join(SUPPORTED_BACKENDS)}."
        )

    timeout_raw = source.get("WORDWAY_INFERENCE_TIMEOUT_SECONDS", "").strip()
    if timeout_raw:
        try:
            parsed_timeout = float(timeout_raw)
        except ValueError as exc:
            raise WorkerStartupError(
                "WORDWAY_INFERENCE_TIMEOUT_SECONDS must be a finite positive number."
            ) from exc
        timeout_seconds = _validate_timeout_seconds(
            parsed_timeout,
            label="WORDWAY_INFERENCE_TIMEOUT_SECONDS",
        )
    else:
        timeout_seconds = DEFAULT_TIMEOUT_SECONDS

    if raw_kind == "fixture":
        if production:
            raise WorkerStartupError(
                "WORDWAY_INFERENCE_BACKEND=fixture is test-only and strictly forbidden "
                "when WORDWAY_ENV=production or NODE_ENV=production."
            )
        return FixtureInferenceBackend(
            model_version=source.get("WORDWAY_MODEL_VERSION", "gemma4-worker-1.0.0").strip()
            or "gemma4-worker-1.0.0"
        )

    if raw_kind == "vllm":
        base_url = _validate_base_url(
            source.get("WORDWAY_VLLM_BASE_URL", ""),
            label="WORDWAY_VLLM_BASE_URL",
        )
        model = (
            source.get("WORDWAY_VLLM_MODEL", "").strip()
            or source.get("WORDWAY_MODEL_VERSION", "").strip()
            or DEFAULT_VLLM_MODEL
        )
        return OpenAICompatibleBackend(
            backend_kind="vllm",
            base_url=base_url,
            api_key=source.get("WORDWAY_VLLM_API_KEY"),
            model=model,
            pam_model=source.get("WORDWAY_PAM_MODEL", "").strip() or None,
            timeout_seconds=timeout_seconds,
            validator=validator,
            transport=transport,
        )

    if raw_kind == "openai_compat":
        api_key = source.get("WORDWAY_OPENAI_API_KEY", "").strip()
        if not api_key:
            raise WorkerStartupError(
                "WORDWAY_OPENAI_API_KEY is required when WORDWAY_INFERENCE_BACKEND=openai_compat."
            )
        base_url = _validate_base_url(
            source.get("WORDWAY_OPENAI_BASE_URL", "").strip() or DEFAULT_OPENAI_BASE_URL,
            label="WORDWAY_OPENAI_BASE_URL",
        )
        model = (
            source.get("WORDWAY_OPENAI_MODEL", "").strip()
            or source.get("WORDWAY_MODEL_VERSION", "").strip()
            or DEFAULT_OPENAI_MODEL
        )
        return OpenAICompatibleBackend(
            backend_kind="openai_compat",
            base_url=base_url,
            api_key=api_key,
            model=model,
            pam_model=source.get("WORDWAY_PAM_MODEL", "").strip() or None,
            timeout_seconds=timeout_seconds,
            validator=validator,
            transport=transport,
        )

    api_key = source.get("WORDWAY_GEMINI_API_KEY", "").strip()
    if not api_key:
        raise WorkerStartupError(
            "WORDWAY_GEMINI_API_KEY is required when WORDWAY_INFERENCE_BACKEND=gemini."
        )
    base_url = _validate_base_url(
        source.get("WORDWAY_GEMINI_BASE_URL", "").strip() or DEFAULT_GEMINI_BASE_URL,
        label="WORDWAY_GEMINI_BASE_URL",
    )
    model = (
        source.get("WORDWAY_GEMINI_MODEL", "").strip()
        or source.get("WORDWAY_MODEL_VERSION", "").strip()
        or DEFAULT_GEMINI_MODEL
    )
    return GeminiApiBackend(
        api_key=api_key,
        model=model,
        base_url=base_url,
        timeout_seconds=timeout_seconds,
        validator=validator,
        transport=transport,
    )
