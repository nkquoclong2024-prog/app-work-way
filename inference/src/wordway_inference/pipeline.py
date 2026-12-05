from __future__ import annotations

import base64
import json
from collections.abc import Iterator
from contextlib import contextmanager
from dataclasses import dataclass
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from pydantic import BaseModel, ConfigDict, Field

from wordway_inference.contracts import (
    CardCandidateContract,
    ContractValidator,
    LanguageCode,
    Level,
    PronunciationAssessmentContract,
    ResponseContract,
    TargetLanguageCode,
)
from wordway_inference.worker import WorkerConfig, evaluate_worker_readiness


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
class InferAskOutput:
    response: ResponseContract
    card_candidates: list[CardCandidateContract]
    estimated_cost_usd: float


@dataclass(frozen=True)
class InferPronunciationOutput:
    assessment: PronunciationAssessmentContract
    estimated_cost_usd: float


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


@contextmanager
def ephemeral_media_buffer(raw_b64: str | None) -> Iterator[bytearray | None]:
    """Decodes incoming base64 media into an in-memory bytearray and zeroes every byte on exit.

    Enforces ADR-0001 / ADR-0003 / F-41: learner photos and audio never touch disk and are
    immediately wiped after the single inference turn finishes or errors.
    """
    if not raw_b64:
        yield None
        return

    buf = bytearray(base64.b64decode(raw_b64))
    try:
        yield buf
    finally:
        for idx in range(len(buf)):
            buf[idx] = 0


class StatelessInferenceWorker:
    """Stateless GPU/CPU inference worker validating all outputs against canonical contracts."""

    def __init__(
        self,
        config: WorkerConfig | None = None,
        validator: ContractValidator | None = None,
    ) -> None:
        self.config = config or WorkerConfig(queue_name="wordway-cloud-infer", require_gpu=False)
        self.validator = validator or ContractValidator()

    def infer_ask(self, request: InferAskRequest) -> InferAskOutput:
        with (
            ephemeral_media_buffer(request.photo_b64) as photo_buf,
            ephemeral_media_buffer(request.audio_b64) as audio_buf,
        ):
            has_text = bool(request.question_text and request.question_text.strip())
            has_audio = bool(audio_buf and len(audio_buf) > 0)
            if not has_text and not has_audio:
                raise WorkerDomainError(
                    400, "BAD_REQUEST", "Either question_text or audio_b64 is required."
                )

            if request.question_text and "[policy-violation]" in request.question_text.lower():
                raise WorkerDomainError(
                    422,
                    "POLICY_VIOLATION",
                    "Request rejected by safety filter; ephemeral buffers purged.",
                )

            _ = len(photo_buf) if photo_buf is not None else 0
            fixture = _MULTILINGUAL_FIXTURES[request.target_language]
            response_id = f"worker-resp-{request.ask_id}"
            lead = (
                f"Trong tình huống '{request.scenario_id}', bạn có thể nói:"
                if request.scenario_id
                else f"Ở trình độ {request.level}, từ phù hợp là"
            )

            response_payload = {
                "response_id": response_id,
                "ask_id": request.ask_id,
                "native_language": request.native_language,
                "target_language": request.target_language,
                "processing_mode": "CLOUD",
                "confidence": 0.94,
                "is_low_confidence": False,
                "model_version": "gemma4-worker-1.0.0",
                "segments": [
                    {"seq": 0, "lang": request.native_language, "text": lead},
                    {"seq": 1, "lang": request.target_language, "text": fixture.term},
                    {"seq": 2, "lang": request.native_language, "text": "Ví dụ:"},
                    {"seq": 3, "lang": request.target_language, "text": fixture.example_target},
                ],
                "follow_up_suggestion": "Bạn có muốn nghe đọc chậm lại không?",
            }
            schema_errors = self.validator.validate_json_schema("response", response_payload)
            if schema_errors:
                raise RuntimeError(f"Worker emitted invalid Response: {schema_errors}")
            response = self.validator.parse_response(response_payload)

            candidate_payload = {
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
            cand_errors = self.validator.validate_json_schema("card-candidate", candidate_payload)
            if cand_errors:
                raise RuntimeError(f"Worker emitted invalid CardCandidate: {cand_errors}")
            candidate = self.validator.parse_card_candidate(candidate_payload)

            return InferAskOutput(
                response=response,
                card_candidates=[candidate],
                estimated_cost_usd=0.0018,
            )

    def infer_pronunciation(
        self, request: InferPronunciationRequest
    ) -> InferPronunciationOutput:
        with ephemeral_media_buffer(request.audio_b64) as audio_buf:
            if request.target_language != "en":
                raise WorkerDomainError(
                    422,
                    "LANGUAGE_NOT_CALIBRATED",
                    "Pronunciation assessment in v1.0 is calibrated exclusively for English.",
                )
            if not audio_buf or len(audio_buf) < 16:
                raise WorkerDomainError(
                    422,
                    "AUDIO_QUALITY_LOW",
                    "Audio sample is too short for phoneme assessment.",
                )

            payload = {
                "overall": 87.0,
                "band": "GOOD",
                "confidence": 0.93,
                "model_version": "pam-en-worker-1.0.0",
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
            errors = self.validator.validate_json_schema("pronunciation-assessment", payload)
            if errors:
                raise RuntimeError(f"Worker emitted invalid PronunciationAssessment: {errors}")
            assessment = self.validator.parse_pronunciation_assessment(payload)
            return InferPronunciationOutput(assessment=assessment, estimated_cost_usd=0.0009)


def create_internal_worker_server(
    worker: StatelessInferenceWorker,
    host: str = "127.0.0.1",
    port: int = 0,
) -> ThreadingHTTPServer:
    """Internal-only HTTP server for Cloud API -> GPU Worker bridge (never publicly exposed)."""

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: object) -> None:  # noqa: A002
            # Never log request payloads or learner text (ADR-0003).
            return

        def _write_json(self, status: int, body: dict[str, object]) -> None:
            encoded = json.dumps(body).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(encoded)))
            self.end_headers()
            self.wfile.write(encoded)

        def do_GET(self) -> None:  # noqa: N802
            if self.path in ("/internal/v1/health", "/healthz", "/readyz"):
                readiness = evaluate_worker_readiness(worker.config)
                self._write_json(
                    HTTPStatus.OK,
                    {
                        "status": "ok" if self.path == "/healthz" else "ready",
                        "ready": readiness.ready,
                        "queue_name": readiness.queue_name,
                        "compute_runtime": readiness.compute_runtime,
                        "persists_learner_media": readiness.persists_learner_media,
                    },
                )
                return
            self._write_json(HTTPStatus.NOT_FOUND, {"code": "BAD_REQUEST", "message": "Not found"})

        def do_POST(self) -> None:  # noqa: N802
            length = int(self.headers.get("Content-Length", "0"))
            raw = self.rfile.read(length)
            try:
                data = json.loads(raw.decode("utf-8"))
            except Exception:
                self._write_json(
                    HTTPStatus.BAD_REQUEST, {"code": "BAD_REQUEST", "message": "Invalid JSON"}
                )
                return

            try:
                if self.path == "/internal/v1/infer/ask":
                    req = InferAskRequest.model_validate(data)
                    out = worker.infer_ask(req)
                    self._write_json(
                        HTTPStatus.OK,
                        {
                            "response": out.response.model_dump(exclude_none=True),
                            "card_candidates": [
                                c.model_dump(exclude_none=True) for c in out.card_candidates
                            ],
                            "estimated_cost_usd": out.estimated_cost_usd,
                        },
                    )
                    return

                if self.path == "/internal/v1/infer/pronunciation":
                    req = InferPronunciationRequest.model_validate(data)
                    out = worker.infer_pronunciation(req)
                    self._write_json(
                        HTTPStatus.OK,
                        {
                            "assessment": out.assessment.model_dump(exclude_none=True),
                            "estimated_cost_usd": out.estimated_cost_usd,
                        },
                    )
                    return
            except WorkerDomainError as err:
                self._write_json(err.status_code, {"code": err.code, "message": err.message})
                return
            except Exception as exc:
                self._write_json(
                    HTTPStatus.BAD_REQUEST,
                    {"code": "BAD_REQUEST", "message": str(exc)},
                )
                return

            self._write_json(HTTPStatus.NOT_FOUND, {"code": "BAD_REQUEST", "message": "Not found"})

    return ThreadingHTTPServer((host, port), Handler)
