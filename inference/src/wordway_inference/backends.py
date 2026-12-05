from __future__ import annotations

import base64
import json
import os
import re
from collections.abc import Mapping
from dataclasses import dataclass
from typing import Any, Literal, Protocol

import httpx
from pydantic import BaseModel, ConfigDict, Field, ValidationError

from wordway_inference.contracts import (
    ContractValidator,
    LanguageCode,
    Level,
    TargetLanguageCode,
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

    ask_id: str = Field(min_length=1)
    native_language: LanguageCode = "vi"
    target_language: TargetLanguageCode = "en"
    level: Level = "A2"
    question_text: str | None = None
    scenario_id: str | None = None
    session_context: str | None = None
    battery_saver: bool = False
    photo_b64: str | None = None
    audio_b64: str | None = None


class InferPronunciationRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    reference_term: str = Field(min_length=1)
    target_language: TargetLanguageCode
    native_language: LanguageCode = "vi"
    audio_b64: str = Field(min_length=1)


@dataclass(frozen=True)
class BackendAskResult:
    response_payload: dict[str, Any]
    card_candidate_payloads: list[dict[str, Any]]
    estimated_cost_usd: float


@dataclass(frozen=True)
class BackendPronunciationResult:
    assessment_payload: dict[str, Any]
    estimated_cost_usd: float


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
        _ = len(photo_buf) if photo_buf is not None else 0
        _ = len(audio_buf) if audio_buf is not None else 0
        fixture = _MULTILINGUAL_FIXTURES[request.target_language]
        response_id = f"worker-resp-{request.ask_id}"
        lead = (
            f"Trong tình huống '{request.scenario_id}', bạn có thể nói:"
            if request.scenario_id
            else f"Ở trình độ {request.level}, từ phù hợp là"
        )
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
        _ = len(audio_buf)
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


_FENCE_RE = re.compile(r"```(?:json)?\s*(.*?)\s*```", re.DOTALL | re.IGNORECASE)
_TRAILING_COMMA_RE = re.compile(r",\s*([}\]])")


def _detect_image_mime(buf: bytearray) -> str:
    if len(buf) >= 3 and buf[:3] == b"\xff\xd8\xff":
        return "image/jpeg"
    if len(buf) >= 8 and buf[:8] == b"\x89PNG\r\n\x1a\n":
        return "image/png"
    if len(buf) >= 12 and buf[:4] == b"RIFF" and buf[8:12] == b"WEBP":
        return "image/webp"
    return "image/webp"


def _detect_audio_mime_and_format(buf: bytearray) -> tuple[str, str]:
    if len(buf) >= 12 and buf[:4] == b"RIFF" and buf[8:12] == b"WAVE":
        return ("audio/wav", "wav")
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


def extract_json_object(raw_text: str) -> dict[str, Any]:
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

    last_err: Exception | None = None
    for candidate in candidates:
        for variant in (candidate, _TRAILING_COMMA_RE.sub(r"\1", candidate)):
            try:
                parsed = json.loads(variant)
                if isinstance(parsed, dict):
                    return parsed
                last_err = ValueError("Top-level JSON value must be an object")
            except json.JSONDecodeError as exc:
                last_err = exc
    raise ValueError(f"Unable to parse JSON object from model output: {last_err}")


def _build_ask_system_prompt(request: InferAskRequest) -> str:
    brevity = (
        "Keep explanations concise because BatterySaver is active."
        if request.battery_saver
        else "Keep explanations clear, natural, and learner-friendly."
    )
    return (
        "You are Wordway's contextual bilingual language tutor. "
        f"The learner's native language is '{request.native_language}', "
        f"active target language is '{request.target_language}', "
        f"and CEFR Level is '{request.level}'. "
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
        "difficulty (A1-C2), and optional confidence (0.0-1.0). "
        "If the photo or question is unclear, set is_low_confidence=true and explain uncertainty "
        "instead of fabricating an answer."
    )


def _build_ask_user_prompt(request: InferAskRequest, has_photo: bool, has_audio: bool) -> str:
    lines: list[str] = [
        f"ask_id: {request.ask_id}",
        f"native_language: {request.native_language}",
        f"target_language: {request.target_language}",
        f"level: {request.level}",
    ]
    if request.scenario_id:
        lines.append(f"scenario_id: {request.scenario_id}")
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


def _normalize_and_validate_ask(
    parsed: dict[str, Any],
    request: InferAskRequest,
    model_version: str,
    validator: ContractValidator,
) -> tuple[dict[str, Any], list[dict[str, Any]]]:
    raw_resp = parsed.get("response")
    if not isinstance(raw_resp, dict):
        raise ValueError("Missing or non-object 'response' key in model JSON")

    raw_confidence = raw_resp.get("confidence", 0.85)
    if not isinstance(raw_confidence, (int, float)) or isinstance(raw_confidence, bool):
        raise ValueError("response.confidence must be numeric")
    confidence = float(raw_confidence)

    raw_low_conf = raw_resp.get("is_low_confidence")
    is_low_conf = bool(raw_low_conf) if isinstance(raw_low_conf, bool) else confidence < 0.6

    raw_segments = raw_resp.get("segments")
    if not isinstance(raw_segments, list) or not raw_segments:
        raise ValueError("response.segments must be a non-empty list")

    segments: list[dict[str, Any]] = []
    for idx, seg in enumerate(raw_segments):
        if not isinstance(seg, dict):
            raise ValueError(f"response.segments[{idx}] must be an object")
        seq = seg.get("seq", idx)
        if not isinstance(seq, int) or isinstance(seq, bool):
            seq = idx
        segments.append(
            {
                "seq": seq,
                "lang": str(seg.get("lang", "")).strip(),
                "text": str(seg.get("text", "")).strip(),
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

    resp_errors = validator.validate_json_schema("response", response_payload)
    if resp_errors:
        raise ValueError(f"Response contract schema errors: {resp_errors}")
    try:
        validator.parse_response(response_payload)
    except ValidationError as exc:
        raise ValueError(f"Response validation failed: {exc}") from exc

    raw_candidates = parsed.get("card_candidates", [])
    if not isinstance(raw_candidates, list):
        raise ValueError("'card_candidates' must be a list")

    normalized_candidates: list[dict[str, Any]] = []
    for idx, item in enumerate(raw_candidates):
        if not isinstance(item, dict):
            raise ValueError(f"card_candidates[{idx}] must be an object")
        term = str(item.get("term", "")).strip()
        raw_canonical = item.get("canonical_term")
        canonical_term = (
            raw_canonical.strip().lower()
            if isinstance(raw_canonical, str) and raw_canonical.strip()
            else term.lower()
        )
        raw_example = item.get("example")
        if not isinstance(raw_example, dict):
            raise ValueError(f"card_candidates[{idx}].example must be an object")

        cand_payload: dict[str, Any] = {
            "term": term,
            "canonical_term": canonical_term,
            "part_of_speech": str(item.get("part_of_speech", "")).strip().lower(),
            "sense": str(item.get("sense", "")).strip(),
            "phonetic": str(item.get("phonetic", "")).strip(),
            "example": {
                "target": str(raw_example.get("target", "")).strip(),
                "native": str(raw_example.get("native", "")).strip(),
            },
            "topic": str(item.get("topic", "")).strip(),
            "difficulty": str(item.get("difficulty", request.level)).strip().upper(),
            "target_language": request.target_language,
            "native_language": request.native_language,
        }
        cand_conf = item.get("confidence")
        if isinstance(cand_conf, (int, float)) and not isinstance(cand_conf, bool):
            cand_payload["confidence"] = float(cand_conf)

        cand_errors = validator.validate_json_schema("card-candidate", cand_payload)
        if cand_errors:
            raise ValueError(f"CardCandidate[{idx}] schema errors: {cand_errors}")
        try:
            validator.parse_card_candidate(cand_payload)
        except ValidationError as exc:
            raise ValueError(f"CardCandidate[{idx}] validation failed: {exc}") from exc
        normalized_candidates.append(cand_payload)

    return response_payload, normalized_candidates


def _normalize_and_validate_pronunciation(
    parsed: dict[str, Any],
    request: InferPronunciationRequest,
    model_version: str,
    validator: ContractValidator,
) -> dict[str, Any]:
    raw_overall = parsed.get("overall")
    if not isinstance(raw_overall, (int, float)) or isinstance(raw_overall, bool):
        raise ValueError("PronunciationAssessment.overall must be numeric")
    overall = float(raw_overall)

    raw_confidence = parsed.get("confidence", 0.85)
    if not isinstance(raw_confidence, (int, float)) or isinstance(raw_confidence, bool):
        raise ValueError("PronunciationAssessment.confidence must be numeric")
    confidence = float(raw_confidence)

    raw_band = parsed.get("band")
    band = (
        raw_band.strip().upper()
        if isinstance(raw_band, str) and raw_band.strip()
        else _band_from_overall(overall)
    )

    raw_words = parsed.get("words")
    if not isinstance(raw_words, list) or not raw_words:
        raise ValueError("PronunciationAssessment.words must be a non-empty list")

    words: list[dict[str, Any]] = []
    for w_idx, raw_word in enumerate(raw_words):
        if not isinstance(raw_word, dict):
            raise ValueError(f"words[{w_idx}] must be an object")
        raw_w_score = raw_word.get("score")
        if not isinstance(raw_w_score, (int, float)) or isinstance(raw_w_score, bool):
            raise ValueError(f"words[{w_idx}].score must be numeric")
        raw_phonemes = raw_word.get("phonemes")
        if not isinstance(raw_phonemes, list) or not raw_phonemes:
            raise ValueError(f"words[{w_idx}].phonemes must be a non-empty list")

        phonemes: list[dict[str, Any]] = []
        for p_idx, raw_ph in enumerate(raw_phonemes):
            if not isinstance(raw_ph, dict):
                raise ValueError(f"words[{w_idx}].phonemes[{p_idx}] must be an object")
            raw_p_score = raw_ph.get("score")
            if not isinstance(raw_p_score, (int, float)) or isinstance(raw_p_score, bool):
                raise ValueError(f"words[{w_idx}].phonemes[{p_idx}].score must be numeric")
            ph_entry: dict[str, Any] = {
                "expected": raw_ph.get("expected"),
                "heard": raw_ph.get("heard"),
                "score": float(raw_p_score),
            }
            raw_err = raw_ph.get("error")
            if isinstance(raw_err, str) and raw_err.strip():
                ph_entry["error"] = raw_err.strip().lower()
            phonemes.append(ph_entry)

        words.append(
            {
                "text": str(raw_word.get("text", request.reference_term)).strip(),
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
    schema_errors = validator.validate_json_schema("pronunciation-assessment", payload)
    if schema_errors:
        raise ValueError(f"PronunciationAssessment schema errors: {schema_errors}")
    try:
        validator.parse_pronunciation_assessment(payload)
    except ValidationError as exc:
        raise ValueError(f"PronunciationAssessment validation failed: {exc}") from exc
    return payload


def _chat_completions_url(base_url: str) -> str:
    clean = base_url.rstrip("/")
    if clean.endswith("/chat/completions"):
        return clean
    if clean.endswith("/v1"):
        return f"{clean}/chat/completions"
    return f"{clean}/v1/chat/completions"


def _estimate_openai_cost(usage: Any, fallback: float) -> float:
    if isinstance(usage, dict):
        prompt_tokens = usage.get("prompt_tokens")
        completion_tokens = usage.get("completion_tokens")
        if isinstance(prompt_tokens, (int, float)) and isinstance(completion_tokens, (int, float)):
            # Conservative low-cost Beta / L4 blended estimate
            cost = (float(prompt_tokens) * 0.00000015) + (float(completion_tokens) * 0.00000060)
            return round(max(cost, 0.0001), 6)
    return fallback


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
        if not base_url.strip():
            raise WorkerStartupError(f"{backend_kind} backend requires a non-empty base_url")
        if backend_kind == "openai_compat" and not (api_key and api_key.strip()):
            raise WorkerStartupError(
                "openai_compat backend requires WORDWAY_OPENAI_API_KEY to be set"
            )
        self._backend_kind: Literal["vllm", "openai_compat"] = backend_kind
        self._base_url = base_url.strip().rstrip("/")
        self._api_key = api_key.strip() if api_key else None
        self._model = model.strip()
        self._pam_model = (pam_model or model).strip()
        self._timeout_seconds = timeout_seconds
        self._max_repair_attempts = max(0, max_repair_attempts)
        self._validator = validator or ContractValidator()
        self._transport = transport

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

        try:
            with httpx.Client(
                timeout=self._timeout_seconds,
                transport=self._transport,
            ) as client:
                response = client.post(url, headers=headers, json=body)
        except httpx.TimeoutException as exc:
            raise WorkerDomainError(
                504,
                "INFERENCE_TIMEOUT",
                f"Upstream {self._backend_kind} inference request timed out.",
            ) from exc
        except httpx.HTTPError as exc:
            raise WorkerDomainError(
                503,
                "SERVICE_UNAVAILABLE",
                f"Upstream {self._backend_kind} inference endpoint is unavailable.",
            ) from exc

        if response.status_code == 429:
            raise WorkerDomainError(
                429,
                "RATE_LIMITED",
                f"Upstream {self._backend_kind} inference backend rate-limited the request.",
            )
        if response.status_code >= 500:
            raise WorkerDomainError(
                503,
                "SERVICE_UNAVAILABLE",
                f"Upstream {self._backend_kind} inference backend returned HTTP "
                f"{response.status_code}.",
            )
        if response.status_code >= 400:
            raise WorkerDomainError(
                502,
                "INFERENCE_UPSTREAM_ERROR",
                f"Upstream {self._backend_kind} inference backend rejected the request "
                f"(HTTP {response.status_code}).",
            )

        try:
            data = response.json()
            choices = data["choices"]
            content = choices[0]["message"]["content"]
            if isinstance(content, list):
                text_parts = [
                    part.get("text", "")
                    for part in content
                    if isinstance(part, dict) and part.get("type") == "text"
                ]
                raw_text = "\n".join(text_parts)
            elif isinstance(content, str):
                raw_text = content
            else:
                raise ValueError("Unsupported message content type")
            return raw_text, data.get("usage")
        except Exception as exc:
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
        user_parts: list[dict[str, Any]] = [
            {
                "type": "text",
                "text": _build_ask_user_prompt(
                    request,
                    has_photo=bool(photo_buf),
                    has_audio=bool(audio_buf),
                ),
            }
        ]
        if photo_buf and len(photo_buf) > 0:
            mime = _detect_image_mime(photo_buf)
            photo_b64 = base64.b64encode(bytes(photo_buf)).decode("ascii")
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
            audio_b64 = base64.b64encode(bytes(audio_buf)).decode("ascii")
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
            {"role": "system", "content": _build_ask_system_prompt(request)},
            {"role": "user", "content": user_parts},
        ]

        last_error: str = ""
        for attempt in range(self._max_repair_attempts + 1):
            raw_text, usage = self._post_chat_completion(model=self._model, messages=messages)
            try:
                parsed = extract_json_object(raw_text)
                response_payload, candidate_payloads = _normalize_and_validate_ask(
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
                )
            except ValueError as exc:
                last_error = str(exc)
                if attempt < self._max_repair_attempts:
                    messages = [
                        *messages,
                        {"role": "assistant", "content": raw_text},
                        {
                            "role": "user",
                            "content": (
                                "Your previous output failed Wordway schema validation: "
                                f"{last_error}. Return ONLY a corrected valid JSON object."
                            ),
                        },
                    ]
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
        _, audio_fmt = _detect_audio_mime_and_format(audio_buf)
        audio_b64 = base64.b64encode(bytes(audio_buf)).decode("ascii")

        messages: list[dict[str, Any]] = [
            {"role": "system", "content": _build_pam_system_prompt()},
            {
                "role": "user",
                "content": [
                    {"type": "text", "text": _build_pam_user_prompt(request)},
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

        last_error: str = ""
        for attempt in range(self._max_repair_attempts + 1):
            raw_text, usage = self._post_chat_completion(model=self._pam_model, messages=messages)
            try:
                parsed = extract_json_object(raw_text)
                assessment_payload = _normalize_and_validate_pronunciation(
                    parsed,
                    request,
                    self._pam_model,
                    self._validator,
                )
                return BackendPronunciationResult(
                    assessment_payload=assessment_payload,
                    estimated_cost_usd=_estimate_openai_cost(usage, 0.0009),
                )
            except ValueError as exc:
                last_error = str(exc)
                if attempt < self._max_repair_attempts:
                    messages = [
                        *messages,
                        {"role": "assistant", "content": raw_text},
                        {
                            "role": "user",
                            "content": (
                                "Your previous PronunciationAssessment JSON failed schema "
                                f"validation: {last_error}. Return ONLY valid JSON."
                            ),
                        },
                    ]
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
                                "enum": ["vi", "en", "ja", "ko", "zh", "fr"],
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
                        "enum": [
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
                        ],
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
                        "enum": ["A1", "A2", "B1", "B2", "C1", "C2"],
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
        "band": {"type": "STRING", "enum": ["GOOD", "CLOSE", "NEEDS_PRACTICE"]},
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
                                    "enum": ["omission", "substitution", "insertion"],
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
    if isinstance(usage, dict):
        prompt_tokens = usage.get("promptTokenCount")
        output_tokens = usage.get("candidatesTokenCount")
        if isinstance(prompt_tokens, (int, float)) and isinstance(output_tokens, (int, float)):
            cost = (float(prompt_tokens) * 0.00000010) + (float(output_tokens) * 0.00000040)
            return round(max(cost, 0.0001), 6)
    return fallback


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
        self._model = model.strip()
        self._base_url = base_url.strip().rstrip("/")
        self._timeout_seconds = timeout_seconds
        self._max_repair_attempts = max(0, max_repair_attempts)
        self._validator = validator or ContractValidator()
        self._transport = transport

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

        try:
            with httpx.Client(
                timeout=self._timeout_seconds,
                transport=self._transport,
            ) as client:
                response = client.post(url, headers=headers, json=body)
        except httpx.TimeoutException as exc:
            raise WorkerDomainError(
                504,
                "INFERENCE_TIMEOUT",
                "Upstream gemini inference request timed out.",
            ) from exc
        except httpx.HTTPError as exc:
            raise WorkerDomainError(
                503,
                "SERVICE_UNAVAILABLE",
                "Upstream gemini inference endpoint is unavailable.",
            ) from exc

        if response.status_code == 429:
            raise WorkerDomainError(
                429,
                "RATE_LIMITED",
                "Upstream gemini inference backend rate-limited the request.",
            )
        if response.status_code >= 500:
            raise WorkerDomainError(
                503,
                "SERVICE_UNAVAILABLE",
                f"Upstream gemini inference backend returned HTTP {response.status_code}.",
            )
        if response.status_code >= 400:
            raise WorkerDomainError(
                502,
                "INFERENCE_UPSTREAM_ERROR",
                f"Upstream gemini inference backend rejected the request "
                f"(HTTP {response.status_code}).",
            )

        try:
            data = response.json()
            candidates = data["candidates"]
            parts = candidates[0]["content"]["parts"]
            text_parts = [p["text"] for p in parts if isinstance(p, dict) and "text" in p]
            if not text_parts:
                raise ValueError("Missing text parts in Gemini candidate")
            return "\n".join(text_parts), data.get("usageMetadata")
        except Exception as exc:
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
        user_parts: list[dict[str, Any]] = [
            {
                "text": _build_ask_user_prompt(
                    request,
                    has_photo=bool(photo_buf),
                    has_audio=bool(audio_buf),
                )
            }
        ]
        if photo_buf and len(photo_buf) > 0:
            user_parts.append(
                {
                    "inlineData": {
                        "mimeType": _detect_image_mime(photo_buf),
                        "data": base64.b64encode(bytes(photo_buf)).decode("ascii"),
                    }
                }
            )
        if audio_buf and len(audio_buf) > 0:
            audio_mime, _ = _detect_audio_mime_and_format(audio_buf)
            user_parts.append(
                {
                    "inlineData": {
                        "mimeType": audio_mime,
                        "data": base64.b64encode(bytes(audio_buf)).decode("ascii"),
                    }
                }
            )

        system_prompt = _build_ask_system_prompt(request)
        contents: list[dict[str, Any]] = [{"role": "user", "parts": user_parts}]

        last_error = ""
        for attempt in range(self._max_repair_attempts + 1):
            raw_text, usage = self._post_generate_content(
                system_prompt=system_prompt,
                contents=contents,
                response_schema=_GEMINI_ASK_RESPONSE_SCHEMA,
            )
            try:
                parsed = extract_json_object(raw_text)
                response_payload, candidate_payloads = _normalize_and_validate_ask(
                    parsed,
                    request,
                    self._model,
                    self._validator,
                )
                return BackendAskResult(
                    response_payload=response_payload,
                    card_candidate_payloads=candidate_payloads,
                    estimated_cost_usd=_estimate_gemini_cost(usage, 0.0008),
                )
            except ValueError as exc:
                last_error = str(exc)
                if attempt < self._max_repair_attempts:
                    contents = [
                        *contents,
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
        audio_mime, _ = _detect_audio_mime_and_format(audio_buf)
        user_parts: list[dict[str, Any]] = [
            {"text": _build_pam_user_prompt(request)},
            {
                "inlineData": {
                    "mimeType": audio_mime,
                    "data": base64.b64encode(bytes(audio_buf)).decode("ascii"),
                }
            },
        ]

        system_prompt = _build_pam_system_prompt()
        contents: list[dict[str, Any]] = [{"role": "user", "parts": user_parts}]

        last_error = ""
        for attempt in range(self._max_repair_attempts + 1):
            raw_text, usage = self._post_generate_content(
                system_prompt=system_prompt,
                contents=contents,
                response_schema=_GEMINI_PAM_RESPONSE_SCHEMA,
            )
            try:
                parsed = extract_json_object(raw_text)
                assessment_payload = _normalize_and_validate_pronunciation(
                    parsed,
                    request,
                    self._model,
                    self._validator,
                )
                return BackendPronunciationResult(
                    assessment_payload=assessment_payload,
                    estimated_cost_usd=_estimate_gemini_cost(usage, 0.0006),
                )
            except ValueError as exc:
                last_error = str(exc)
                if attempt < self._max_repair_attempts:
                    contents = [
                        *contents,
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
    timeout_seconds = float(timeout_raw) if timeout_raw else DEFAULT_TIMEOUT_SECONDS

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
        base_url = source.get("WORDWAY_VLLM_BASE_URL", "").strip()
        if not base_url or not base_url.startswith(("http://", "https://")):
            raise WorkerStartupError(
                "WORDWAY_VLLM_BASE_URL (http:// or https://) is required "
                "when WORDWAY_INFERENCE_BACKEND=vllm."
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
        base_url = source.get("WORDWAY_OPENAI_BASE_URL", "").strip() or DEFAULT_OPENAI_BASE_URL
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

    # raw_kind == "gemini"
    api_key = source.get("WORDWAY_GEMINI_API_KEY", "").strip()
    if not api_key:
        raise WorkerStartupError(
            "WORDWAY_GEMINI_API_KEY is required when WORDWAY_INFERENCE_BACKEND=gemini."
        )
    base_url = source.get("WORDWAY_GEMINI_BASE_URL", "").strip() or DEFAULT_GEMINI_BASE_URL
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
