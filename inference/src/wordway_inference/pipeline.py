from __future__ import annotations

import base64
import binascii
import json
import os
from collections.abc import Iterator, Mapping
from contextlib import contextmanager
from dataclasses import dataclass
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

import httpx
from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from pydantic import ValidationError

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
)
from wordway_inference.worker import WorkerConfig, evaluate_worker_readiness

_POLICY_BLOCK_TERMS: tuple[str, ...] = ("malware", "exploit")
_TEST_POLICY_BLOCK_TERMS: tuple[str, ...] = ("[policy-violation]",)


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
    ) -> None:
        self.validator = validator or ContractValidator()
        self.backend: InferenceBackend = backend or FixtureInferenceBackend()
        if config is None:
            self.config = WorkerConfig(
                queue_name="wordway-cloud-infer",
                require_gpu=False,
                backend_kind=self.backend.backend_kind,
            )
        else:
            if config.is_production and self.backend.backend_kind == "fixture":
                raise WorkerStartupError(
                    "FixtureInferenceBackend is strictly forbidden in production."
                )
            self.config = config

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

            schema_errors = self.validator.validate_json_schema("response", raw.response_payload)
            if schema_errors:
                raise WorkerDomainError(
                    502,
                    "INFERENCE_CONTRACT_VIOLATION",
                    f"Backend emitted invalid Response: {schema_errors}",
                )
            try:
                response = self.validator.parse_response(raw.response_payload)
            except (ValidationError, ValueError) as exc:
                raise WorkerDomainError(
                    502,
                    "INFERENCE_CONTRACT_VIOLATION",
                    f"Backend Response failed strict validation: {exc}",
                ) from exc

            candidates: list[CardCandidateContract] = []
            for idx, cand_payload in enumerate(raw.card_candidate_payloads):
                cand_errors = self.validator.validate_json_schema("card-candidate", cand_payload)
                if cand_errors:
                    raise WorkerDomainError(
                        502,
                        "INFERENCE_CONTRACT_VIOLATION",
                        f"Backend emitted invalid CardCandidate[{idx}]: {cand_errors}",
                    )
                try:
                    candidates.append(self.validator.parse_card_candidate(cand_payload))
                except (ValidationError, ValueError) as exc:
                    raise WorkerDomainError(
                        502,
                        "INFERENCE_CONTRACT_VIOLATION",
                        f"Backend CardCandidate[{idx}] failed strict validation: {exc}",
                    ) from exc

            return InferAskOutput(
                response=response,
                card_candidates=candidates,
                estimated_cost_usd=raw.estimated_cost_usd,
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

            raw = self.backend.infer_pronunciation(request, audio_buf=audio_buf)

            errors = self.validator.validate_json_schema(
                "pronunciation-assessment", raw.assessment_payload
            )
            if errors:
                raise WorkerDomainError(
                    502,
                    "INFERENCE_CONTRACT_VIOLATION",
                    f"Backend emitted invalid PronunciationAssessment: {errors}",
                )
            try:
                assessment = self.validator.parse_pronunciation_assessment(raw.assessment_payload)
            except (ValidationError, ValueError) as exc:
                raise WorkerDomainError(
                    502,
                    "INFERENCE_CONTRACT_VIOLATION",
                    f"Backend PronunciationAssessment failed strict validation: {exc}",
                ) from exc

            return InferPronunciationOutput(
                assessment=assessment,
                estimated_cost_usd=raw.estimated_cost_usd,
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


def _health_payload(worker: StatelessInferenceWorker, status_label: str) -> dict[str, Any]:
    readiness = evaluate_worker_readiness(worker.config)
    return {
        "status": status_label,
        "ready": readiness.ready,
        "queue_name": readiness.queue_name,
        "compute_runtime": readiness.compute_runtime,
        "backend": worker.backend.backend_kind,
        "model_version": worker.backend.model_version,
        "persists_learner_media": readiness.persists_learner_media,
    }


def create_inference_app(worker: StatelessInferenceWorker | None = None) -> FastAPI:
    """Create the production FastAPI ASGI application for Wordway internal inference."""
    resolved_worker = worker or StatelessInferenceWorker()
    app = FastAPI(
        title="Wordway Stateless Inference Worker",
        version="0.2.0",
        docs_url=None,
        redoc_url=None,
        openapi_url=None,
    )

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
        _request: Request,
        _exc: Exception,
    ) -> JSONResponse:
        return JSONResponse(
            status_code=HTTPStatus.INTERNAL_SERVER_ERROR,
            content={"code": "INTERNAL_ERROR", "message": "Internal inference error."},
        )

    @app.get("/healthz")
    def healthz() -> dict[str, Any]:
        return _health_payload(resolved_worker, "ok")

    @app.get("/readyz")
    @app.get("/internal/v1/health")
    def readyz() -> JSONResponse:
        readiness = evaluate_worker_readiness(resolved_worker.config)
        status_code = HTTPStatus.OK if readiness.ready else HTTPStatus.SERVICE_UNAVAILABLE
        label = "ready" if readiness.ready else "not_ready"
        return JSONResponse(
            status_code=status_code,
            content=_health_payload(resolved_worker, label),
        )

    @app.post("/infer/ask")
    @app.post("/internal/v1/infer/ask")
    def infer_ask(req: InferAskRequest) -> dict[str, Any]:
        out = resolved_worker.infer_ask(req)
        return {
            "response": out.response.model_dump(exclude_none=True),
            "card_candidates": [c.model_dump(exclude_none=True) for c in out.card_candidates],
            "estimated_cost_usd": out.estimated_cost_usd,
        }

    @app.post("/infer/pronunciation")
    @app.post("/internal/v1/infer/pronunciation")
    def infer_pronunciation(req: InferPronunciationRequest) -> dict[str, Any]:
        out = resolved_worker.infer_pronunciation(req)
        return {
            "assessment": out.assessment.model_dump(exclude_none=True),
            "estimated_cost_usd": out.estimated_cost_usd,
        }

    return app


def create_app_from_env(
    env: Mapping[str, str] | None = None,
    *,
    validator: ContractValidator | None = None,
    transport: httpx.BaseTransport | None = None,
) -> FastAPI:
    """Create the FastAPI ASGI app from environment with production fail-fast startup guards."""
    worker = create_worker_from_env(env, validator=validator, transport=transport)
    return create_inference_app(worker)


def create_internal_worker_server(
    worker: StatelessInferenceWorker,
    host: str = "127.0.0.1",
    port: int = 0,
) -> ThreadingHTTPServer:
    """Legacy stdlib HTTP adapter retained for backwards-compatible synchronous test harnesses."""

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
            if self.path == "/healthz":
                self._write_json(HTTPStatus.OK, _health_payload(worker, "ok"))
                return
            if self.path in ("/internal/v1/health", "/readyz"):
                readiness = evaluate_worker_readiness(worker.config)
                status = HTTPStatus.OK if readiness.ready else HTTPStatus.SERVICE_UNAVAILABLE
                label = "ready" if readiness.ready else "not_ready"
                self._write_json(status, _health_payload(worker, label))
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
                if self.path in ("/infer/ask", "/internal/v1/infer/ask"):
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

                if self.path in ("/infer/pronunciation", "/internal/v1/infer/pronunciation"):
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
            except ValidationError as exc:
                self._write_json(
                    HTTPStatus.BAD_REQUEST,
                    {
                        "code": "BAD_REQUEST",
                        "message": "Invalid inference request payload.",
                        "errors": _sanitize_validation_errors(exc),
                    },
                )
                return
            except Exception:
                self._write_json(
                    HTTPStatus.INTERNAL_SERVER_ERROR,
                    {"code": "INTERNAL_ERROR", "message": "Internal inference error."},
                )
                return

            self._write_json(HTTPStatus.NOT_FOUND, {"code": "BAD_REQUEST", "message": "Not found"})

    return ThreadingHTTPServer((host, port), Handler)
