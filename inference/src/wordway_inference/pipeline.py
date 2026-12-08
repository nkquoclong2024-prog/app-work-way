from __future__ import annotations

import base64
import binascii
import logging
import os
from collections.abc import AsyncIterator, Iterator, Mapping
from contextlib import asynccontextmanager, contextmanager
from dataclasses import dataclass
from http import HTTPStatus
from typing import Any

import httpx
from fastapi import FastAPI, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from pydantic import ValidationError
from starlette.types import ASGIApp, Message, Receive, Scope, Send

from wordway_inference.backends import (
    FixtureInferenceBackend,
    InferAskRequest,
    InferenceBackend,
    InferPronunciationRequest,
    WorkerDomainError,
    WorkerStartupError,
    build_backend_from_env,
    is_production_env,
)
from wordway_inference.contracts import (
    CardCandidateContract,
    ContractValidator,
    PronunciationAssessmentContract,
    ResponseContract,
    format_pydantic_error_summary,
)
from wordway_inference.speech import (
    CompositeSpeechBackend,
    FixtureSpeechBackend,
    InferSpeechSynthesizeRequest,
    InferSpeechSynthesizeResponse,
    InferSpeechTranscribeRequest,
    InferSpeechTranscribeResponse,
    SpeechBackend,
    build_speech_backend_from_env,
)
from wordway_inference.worker import WorkerConfig, WorkerReadiness, evaluate_worker_readiness

_POLICY_BLOCK_TERMS: tuple[str, ...] = ("malware", "exploit")
_TEST_POLICY_BLOCK_TERMS: tuple[str, ...] = ("[policy-violation]",)
_LOGGER = logging.getLogger("wordway_inference.pipeline")
DEFAULT_MAX_REQUEST_BYTES = 10 * 1024 * 1024


class _PayloadTooLargeError(HTTPException):
    """Raised by the ASGI body-limit middleware when streamed chunks exceed the cap."""

    def __init__(self) -> None:
        super().__init__(
            status_code=HTTPStatus.REQUEST_ENTITY_TOO_LARGE,
            detail="Request body exceeds maximum allowed size.",
        )


def _parse_content_length(headers: Any) -> int | None:
    parsed_lengths: list[int] = []
    for raw_name, raw_value in headers:
        if raw_name.lower() != b"content-length":
            continue
        try:
            length = int(raw_value.decode("ascii").strip())
        except (UnicodeDecodeError, ValueError):
            continue
        if length >= 0:
            parsed_lengths.append(length)
    return max(parsed_lengths) if parsed_lengths else None


def _payload_too_large_response() -> JSONResponse:
    return JSONResponse(
        status_code=HTTPStatus.REQUEST_ENTITY_TOO_LARGE,
        content={
            "code": "PAYLOAD_TOO_LARGE",
            "message": "Request body exceeds maximum allowed size.",
        },
    )


class _MaxRequestBodySizeMiddleware:
    """ASGI middleware enforcing a hard request body cap before JSON parsing."""

    def __init__(self, app: ASGIApp, *, max_body_bytes: int) -> None:
        self._app = app
        self._max_body_bytes = max_body_bytes

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self._app(scope, receive, send)
            return

        content_length = _parse_content_length(scope.get("headers", ()))
        if content_length is not None and content_length > self._max_body_bytes:
            response = _payload_too_large_response()
            await response(scope, receive, send)
            return

        total_bytes = 0
        response_started = False

        async def limited_receive() -> Message:
            nonlocal total_bytes
            message = await receive()
            if message["type"] == "http.request":
                chunk = message.get("body", b"")
                total_bytes += len(chunk)
                if total_bytes > self._max_body_bytes:
                    raise _PayloadTooLargeError()
            return message

        async def tracked_send(message: Message) -> None:
            nonlocal response_started
            if message["type"] == "http.response.start":
                response_started = True
            await send(message)

        try:
            await self._app(scope, limited_receive, tracked_send)
        except _PayloadTooLargeError:
            if not response_started:
                response = _payload_too_large_response()
                await response(scope, receive, send)


@dataclass(frozen=True)
class InferAskOutput:
    response: ResponseContract
    card_candidates: list[CardCandidateContract]
    estimated_cost_usd: float


@dataclass(frozen=True)
class InferPronunciationOutput:
    assessment: PronunciationAssessmentContract
    estimated_cost_usd: float


@contextmanager
def ephemeral_media_buffer(raw_b64: str | None) -> Iterator[bytearray | None]:
    """Decodes incoming base64 media into an in-memory bytearray and zeroes every byte on exit.

    Enforces ADR-0001 / ADR-0003 / F-41: learner photos and audio never touch disk and are
    immediately wiped after the single inference turn finishes or errors.
    """
    if not raw_b64:
        yield None
        return

    try:
        decoded = base64.b64decode(raw_b64, validate=True)
    except (ValueError, binascii.Error) as exc:
        raise WorkerDomainError(400, "BAD_REQUEST", "Invalid base64 media payload.") from exc

    buf = bytearray(decoded)
    del decoded
    try:
        yield buf
    finally:
        for idx in range(len(buf)):
            buf[idx] = 0


class StatelessInferenceWorker:
    """Stateless ASGI inference worker validating all outputs against canonical contracts."""

    def __init__(
        self,
        config: WorkerConfig | None = None,
        validator: ContractValidator | None = None,
        backend: InferenceBackend | None = None,
        speech_backend: SpeechBackend | None = None,
    ) -> None:
        self.validator = validator or ContractValidator()
        self.backend: InferenceBackend = backend or FixtureInferenceBackend()
        if config is None:
            self.config = WorkerConfig(
                queue_name="wordway-cloud-infer",
                require_gpu=False,
                backend_kind=self.backend.backend_kind,
            )
            self.speech_backend: SpeechBackend = speech_backend or FixtureSpeechBackend()
        else:
            if config.is_production and self.backend.backend_kind == "fixture":
                raise WorkerStartupError(
                    "FixtureInferenceBackend is strictly forbidden in production."
                )
            if speech_backend is None:
                self.speech_backend = (
                    CompositeSpeechBackend(asr_backend=None, tts_backend=None)
                    if config.is_production
                    else FixtureSpeechBackend()
                )
            else:
                if config.is_production and (
                    speech_backend.asr_backend_kind == "fixture"
                    or speech_backend.tts_backend_kind == "fixture"
                ):
                    raise WorkerStartupError(
                        "FixtureSpeechBackend is strictly forbidden in production."
                    )
                self.speech_backend = speech_backend
            self.config = config

    def close(self) -> None:
        self.backend.close()
        self.speech_backend.close()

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

            if request.question_text:
                lower_q = request.question_text.lower()
                active_block_terms = (
                    _POLICY_BLOCK_TERMS
                    if self.config.is_production
                    else _POLICY_BLOCK_TERMS + _TEST_POLICY_BLOCK_TERMS
                )
                if any(term in lower_q for term in active_block_terms):
                    raise WorkerDomainError(
                        422,
                        "POLICY_VIOLATION",
                        "Request rejected by safety filter; ephemeral buffers purged.",
                    )

            raw = self.backend.infer_ask(request, photo_buf=photo_buf, audio_buf=audio_buf)

            if raw.validated_response is not None and raw.validated_candidates is not None:
                return InferAskOutput(
                    response=raw.validated_response,
                    card_candidates=list(raw.validated_candidates),
                    estimated_cost_usd=raw.estimated_cost_usd,
                )

            schema_errors = self.validator.validate_json_schema_summary(
                "response", raw.response_payload
            )
            if schema_errors:
                raise WorkerDomainError(
                    502,
                    "INFERENCE_CONTRACT_VIOLATION",
                    f"Backend emitted invalid Response ({'; '.join(schema_errors)}).",
                )
            try:
                response = self.validator.parse_response(raw.response_payload)
            except ValidationError as exc:
                raise WorkerDomainError(
                    502,
                    "INFERENCE_CONTRACT_VIOLATION",
                    f"Backend Response failed strict validation ({format_pydantic_error_summary(exc)}).",
                ) from exc
            except ValueError as exc:
                raise WorkerDomainError(
                    502,
                    "INFERENCE_CONTRACT_VIOLATION",
                    "Backend Response failed strict validation (payload: value_error).",
                ) from exc

            candidates: list[CardCandidateContract] = []
            for idx, cand_payload in enumerate(raw.card_candidate_payloads):
                cand_errors = self.validator.validate_json_schema_summary(
                    "card-candidate", cand_payload
                )
                if cand_errors:
                    raise WorkerDomainError(
                        502,
                        "INFERENCE_CONTRACT_VIOLATION",
                        f"Backend emitted invalid CardCandidate[{idx}] ({'; '.join(cand_errors)}).",
                    )
                try:
                    candidates.append(self.validator.parse_card_candidate(cand_payload))
                except ValidationError as exc:
                    raise WorkerDomainError(
                        502,
                        "INFERENCE_CONTRACT_VIOLATION",
                        f"Backend CardCandidate[{idx}] failed strict validation "
                        f"({format_pydantic_error_summary(exc)}).",
                    ) from exc
                except ValueError as exc:
                    raise WorkerDomainError(
                        502,
                        "INFERENCE_CONTRACT_VIOLATION",
                        f"Backend CardCandidate[{idx}] failed strict validation "
                        "(payload: value_error).",
                    ) from exc

            return InferAskOutput(
                response=response,
                card_candidates=candidates,
                estimated_cost_usd=raw.estimated_cost_usd,
            )

    def infer_pronunciation(self, request: InferPronunciationRequest) -> InferPronunciationOutput:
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

            raw = self.backend.infer_pronunciation(request, audio_buf=audio_buf)

            if raw.validated_assessment is not None:
                return InferPronunciationOutput(
                    assessment=raw.validated_assessment,
                    estimated_cost_usd=raw.estimated_cost_usd,
                )

            errors = self.validator.validate_json_schema_summary(
                "pronunciation-assessment", raw.assessment_payload
            )
            if errors:
                raise WorkerDomainError(
                    502,
                    "INFERENCE_CONTRACT_VIOLATION",
                    f"Backend emitted invalid PronunciationAssessment ({'; '.join(errors)}).",
                )
            try:
                assessment = self.validator.parse_pronunciation_assessment(raw.assessment_payload)
            except ValidationError as exc:
                raise WorkerDomainError(
                    502,
                    "INFERENCE_CONTRACT_VIOLATION",
                    "Backend PronunciationAssessment failed strict validation "
                    f"({format_pydantic_error_summary(exc)}).",
                ) from exc
            except ValueError as exc:
                raise WorkerDomainError(
                    502,
                    "INFERENCE_CONTRACT_VIOLATION",
                    "Backend PronunciationAssessment failed strict validation "
                    "(payload: value_error).",
                ) from exc

            return InferPronunciationOutput(
                assessment=assessment,
                estimated_cost_usd=raw.estimated_cost_usd,
            )

    def transcribe_speech(
        self,
        request: InferSpeechTranscribeRequest,
    ) -> InferSpeechTranscribeResponse:
        with ephemeral_media_buffer(request.audio_b64) as audio_buf:
            if not audio_buf or len(audio_buf) == 0:
                raise WorkerDomainError(
                    422,
                    "AUDIO_QUALITY_LOW",
                    "Audio sample is empty and cannot be transcribed.",
                )
            result = self.speech_backend.transcribe(request, audio_buf=audio_buf)
            return InferSpeechTranscribeResponse(
                text=result.text,
                language=result.language,
                backend_kind=result.backend_kind,
                model_version=result.model_version,
                duration_ms=result.duration_ms,
            )

    def synthesize_speech(
        self,
        request: InferSpeechSynthesizeRequest,
    ) -> InferSpeechSynthesizeResponse:
        result = self.speech_backend.synthesize(request)
        try:
            audio_b64 = base64.b64encode(result.wav_bytes).decode("ascii")
        finally:
            for idx in range(len(result.wav_bytes)):
                result.wav_bytes[idx] = 0
        return InferSpeechSynthesizeResponse(
            audio_b64=audio_b64,
            content_type="audio/wav",
            sample_rate_hz=result.sample_rate_hz,
            backend_kind=result.backend_kind,
            model_version=result.model_version,
        )


def create_worker_from_env(
    env: Mapping[str, str] | None = None,
    *,
    validator: ContractValidator | None = None,
    transport: httpx.BaseTransport | None = None,
) -> StatelessInferenceWorker:
    """Build StatelessInferenceWorker from environment with production fail-fast checks."""
    source = os.environ if env is None else env
    resolved_validator = validator or ContractValidator()
    backend = build_backend_from_env(
        source,
        validator=resolved_validator,
        transport=transport,
    )
    speech_backend = build_speech_backend_from_env(
        source,
        allow_unconfigured_in_production=True,
    )
    queue_name = source.get("WORDWAY_INFERENCE_QUEUE", "wordway-cloud-infer").strip()
    require_gpu = source.get("WORDWAY_REQUIRE_GPU", "false").strip().lower() == "true"
    production = is_production_env(source)

    config = WorkerConfig(
        queue_name=queue_name or "wordway-cloud-infer",
        require_gpu=require_gpu,
        is_production=production,
        backend_kind=backend.backend_kind,
    )
    return StatelessInferenceWorker(
        config=config,
        validator=resolved_validator,
        backend=backend,
        speech_backend=speech_backend,
    )


def _sanitize_validation_errors(
    exc: ValidationError | RequestValidationError,
) -> list[dict[str, str]]:
    """Return only field paths and error types, never raw values or base64 media (ADR-0003)."""
    sanitized: list[dict[str, str]] = []
    for err in exc.errors():
        loc = err.get("loc", ())
        parts = [str(part) for part in loc if part != "body"]
        sanitized.append(
            {
                "field": ".".join(parts) if parts else "payload",
                "type": str(err.get("type", "validation_error")),
            }
        )
    return sanitized


def _health_payload(
    worker: StatelessInferenceWorker,
    status_label: str,
    readiness: WorkerReadiness,
) -> dict[str, Any]:
    return {
        "status": status_label,
        "ready": readiness.ready,
        "queue_name": readiness.queue_name,
        "compute_runtime": readiness.compute_runtime,
        "backend": worker.backend.backend_kind,
        "model_version": worker.backend.model_version,
        "persists_learner_media": readiness.persists_learner_media,
    }


def create_inference_app(
    worker: StatelessInferenceWorker | None = None,
    *,
    max_request_bytes: int = DEFAULT_MAX_REQUEST_BYTES,
) -> FastAPI:
    """Create the production FastAPI ASGI application for Wordway internal inference."""
    if isinstance(max_request_bytes, bool) or max_request_bytes <= 0:
        raise ValueError("max_request_bytes must be a positive integer.")

    resolved_worker = worker or StatelessInferenceWorker()

    @asynccontextmanager
    async def _lifespan(_app: FastAPI) -> AsyncIterator[None]:
        try:
            yield
        finally:
            resolved_worker.close()

    app = FastAPI(
        title="Wordway Stateless Inference Worker",
        version="0.2.0",
        docs_url=None,
        redoc_url=None,
        openapi_url=None,
        lifespan=_lifespan,
    )
    app.add_middleware(_MaxRequestBodySizeMiddleware, max_body_bytes=max_request_bytes)

    @app.exception_handler(_PayloadTooLargeError)
    async def _handle_payload_too_large(
        _request: Request,
        _exc: _PayloadTooLargeError,
    ) -> JSONResponse:
        return _payload_too_large_response()

    @app.exception_handler(WorkerDomainError)
    async def _handle_domain_error(
        _request: Request,
        exc: WorkerDomainError,
    ) -> JSONResponse:
        return JSONResponse(
            status_code=exc.status_code,
            content={"code": exc.code, "message": exc.message},
        )

    @app.exception_handler(RequestValidationError)
    async def _handle_validation_error(
        _request: Request,
        exc: RequestValidationError,
    ) -> JSONResponse:
        # Never reflect raw request fields/media bytes in validation error payloads (ADR-0003).
        return JSONResponse(
            status_code=HTTPStatus.BAD_REQUEST,
            content={
                "code": "BAD_REQUEST",
                "message": "Invalid inference request payload.",
                "errors": _sanitize_validation_errors(exc),
            },
        )

    @app.exception_handler(Exception)
    async def _handle_unexpected_error(
        request: Request,
        exc: Exception,
    ) -> JSONResponse:
        route_obj = request.scope.get("route")
        route_path = getattr(route_obj, "path", request.url.path)
        _LOGGER.error(
            "inference_unhandled_error route=%s error_class=%s",
            route_path,
            type(exc).__name__,
        )
        return JSONResponse(
            status_code=HTTPStatus.INTERNAL_SERVER_ERROR,
            content={"code": "INTERNAL_ERROR", "message": "Internal inference error."},
        )

    @app.get("/healthz")
    def healthz() -> dict[str, Any]:
        readiness = evaluate_worker_readiness(resolved_worker.config)
        return _health_payload(resolved_worker, "ok", readiness)

    @app.get("/readyz")
    def readyz() -> JSONResponse:
        readiness = evaluate_worker_readiness(resolved_worker.config)
        status_code = HTTPStatus.OK if readiness.ready else HTTPStatus.SERVICE_UNAVAILABLE
        label = "ready" if readiness.ready else "not_ready"
        return JSONResponse(
            status_code=status_code,
            content=_health_payload(resolved_worker, label, readiness),
        )

    @app.post("/internal/v1/infer/ask")
    def infer_ask(req: InferAskRequest) -> dict[str, Any]:
        out = resolved_worker.infer_ask(req)
        return {
            "response": out.response.model_dump(exclude_none=True),
            "card_candidates": [c.model_dump(exclude_none=True) for c in out.card_candidates],
            "estimated_cost_usd": out.estimated_cost_usd,
        }

    @app.post("/internal/v1/infer/pronunciation")
    def infer_pronunciation(req: InferPronunciationRequest) -> dict[str, Any]:
        out = resolved_worker.infer_pronunciation(req)
        return {
            "assessment": out.assessment.model_dump(exclude_none=True),
            "estimated_cost_usd": out.estimated_cost_usd,
        }

    @app.post("/internal/v1/speech/transcribe")
    def speech_transcribe(req: InferSpeechTranscribeRequest) -> dict[str, Any]:
        out = resolved_worker.transcribe_speech(req)
        return out.model_dump(exclude_none=True)

    @app.post("/internal/v1/speech/synthesize")
    def speech_synthesize(req: InferSpeechSynthesizeRequest) -> dict[str, Any]:
        out = resolved_worker.synthesize_speech(req)
        return out.model_dump(exclude_none=True)

    return app
