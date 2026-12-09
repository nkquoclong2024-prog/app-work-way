from __future__ import annotations

import base64
from collections.abc import Iterator
from typing import Any

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from wordway_inference.backends import (
    BackendAskResult,
    BackendKind,
    BackendPronunciationResult,
    FixtureInferenceBackend,
    InferAskRequest,
    InferPronunciationRequest,
    WorkerDomainError,
    WorkerStartupError,
)
from wordway_inference.pipeline import (
    StatelessInferenceWorker,
    create_inference_app,
    create_worker_from_env,
)
from wordway_inference.worker import WorkerConfig


class _SpyBackend:
    """Test double that records references to ephemeral media buffers and can inject faults."""

    def __init__(
        self,
        *,
        ask_exception: Exception | None = None,
        pam_exception: Exception | None = None,
        ask_result: BackendAskResult | None = None,
        pam_result: BackendPronunciationResult | None = None,
    ) -> None:
        self._ask_exception = ask_exception
        self._pam_exception = pam_exception
        self._ask_result = ask_result
        self._pam_result = pam_result
        self._delegate = FixtureInferenceBackend()
        self.seen_photo_bufs: list[bytearray] = []
        self.seen_audio_bufs: list[bytearray] = []

    @property
    def backend_kind(self) -> BackendKind:
        return "vllm"

    @property
    def model_version(self) -> str:
        return "spy-gemma4-1.0"

    def infer_ask(
        self,
        request: InferAskRequest,
        *,
        photo_buf: bytearray | None,
        audio_buf: bytearray | None,
    ) -> BackendAskResult:
        if photo_buf is not None:
            self.seen_photo_bufs.append(photo_buf)
            assert any(b != 0 for b in photo_buf)
        if audio_buf is not None:
            self.seen_audio_bufs.append(audio_buf)
            assert any(b != 0 for b in audio_buf)
        if self._ask_exception is not None:
            raise self._ask_exception
        if self._ask_result is not None:
            return self._ask_result
        return self._delegate.infer_ask(request, photo_buf=photo_buf, audio_buf=audio_buf)

    def infer_pronunciation(
        self,
        request: InferPronunciationRequest,
        *,
        audio_buf: bytearray,
    ) -> BackendPronunciationResult:
        self.seen_audio_bufs.append(audio_buf)
        assert any(b != 0 for b in audio_buf)
        if self._pam_exception is not None:
            raise self._pam_exception
        if self._pam_result is not None:
            return self._pam_result
        return self._delegate.infer_pronunciation(request, audio_buf=audio_buf)

    def close(self) -> None:
        return None


def test_asgi_healthz_and_readyz_report_readiness_and_zero_persistence(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr("wordway_inference.worker._detect_local_gpu_available", lambda: False)

    ready_app = create_inference_app(StatelessInferenceWorker())
    assert isinstance(ready_app, FastAPI)

    with TestClient(ready_app) as client:
        health = client.get("/healthz")
        assert health.status_code == 200
        health_body = health.json()
        assert health_body["status"] == "ok"
        assert health_body["ready"] is True
        assert health_body["backend"] == "fixture"
        assert health_body["persists_learner_media"] is False

        ready = client.get("/readyz")
        assert ready.status_code == 200
        assert ready.json()["status"] == "ready"
        assert ready.json()["ready"] is True

    gpu_not_ready_app = create_inference_app(
        StatelessInferenceWorker(
            config=WorkerConfig(queue_name="wordway-gpu-infer", require_gpu=True),
        )
    )
    with TestClient(gpu_not_ready_app) as client:
        ready = client.get("/readyz")
        assert ready.status_code == 503
        assert ready.json()["status"] == "not_ready"
        assert ready.json()["ready"] is False


@pytest.mark.parametrize("target_lang", ["en", "ja", "ko", "zh", "fr"])
def test_asgi_infer_ask_serves_multilingual_contract_valid_responses(
    target_lang: str,
) -> None:
    app = create_inference_app(StatelessInferenceWorker())
    photo_b64 = base64.b64encode(b"SECRET-PHOTO-BYTES-FOR-ASK").decode("ascii")

    with TestClient(app) as client:
        resp = client.post(
            "/internal/v1/infer/ask",
            json={
                "ask_id": f"asgi-ask-{target_lang}",
                "native_language": "vi",
                "target_language": target_lang,
                "level": "B1",
                "question_text": "Từ này dùng sao?",
                "photo_b64": photo_b64,
            },
        )
    assert resp.status_code == 200
    body = resp.json()
    assert body["response"]["processing_mode"] == "CLOUD"
    assert body["response"]["target_language"] == target_lang
    assert len(body["card_candidates"]) == 1
    assert body["card_candidates"][0]["target_language"] == target_lang
    assert body["estimated_cost_usd"] > 0


def test_asgi_infer_pronunciation_enforces_english_calibration_and_audio_length() -> None:
    app = create_inference_app(StatelessInferenceWorker())
    valid_audio = base64.b64encode(b"0123456789abcdef0123456789abcdef").decode("ascii")
    short_audio = base64.b64encode(b"short").decode("ascii")
    path = "/internal/v1/infer/pronunciation"

    with TestClient(app) as client:
        ok = client.post(
            path,
            json={
                "reference_term": "cup",
                "target_language": "en",
                "audio_b64": valid_audio,
            },
        )
        assert ok.status_code == 200
        assert ok.json()["assessment"]["band"] == "GOOD"

        non_en = client.post(
            path,
            json={
                "reference_term": "お茶",
                "target_language": "ja",
                "audio_b64": valid_audio,
            },
        )
        assert non_en.status_code == 422
        assert non_en.json()["code"] == "LANGUAGE_NOT_CALIBRATED"

        too_short = client.post(
            path,
            json={
                "reference_term": "cup",
                "target_language": "en",
                "audio_b64": short_audio,
            },
        )
        assert too_short.status_code == 422
        assert too_short.json()["code"] == "AUDIO_QUALITY_LOW"


def test_asgi_ephemeral_buffers_zeroed_on_success_and_on_backend_exceptions() -> None:
    photo_b64 = base64.b64encode(b"PRIVATE-PHOTO-SECRET-9876543210").decode("ascii")
    audio_b64 = base64.b64encode(b"PRIVATE-AUDIO-SECRET-0123456789").decode("ascii")

    ok_spy = _SpyBackend()
    with TestClient(create_inference_app(StatelessInferenceWorker(backend=ok_spy))) as client:
        res = client.post(
            "/internal/v1/infer/ask",
            json={
                "ask_id": "wipe-ok",
                "question_text": "What is this?",
                "photo_b64": photo_b64,
                "audio_b64": audio_b64,
            },
        )
    assert res.status_code == 200
    assert len(ok_spy.seen_photo_bufs) == 1
    assert len(ok_spy.seen_audio_bufs) == 1
    assert all(b == 0 for b in ok_spy.seen_photo_bufs[0])
    assert all(b == 0 for b in ok_spy.seen_audio_bufs[0])

    crash_spy = _SpyBackend(ask_exception=RuntimeError("gpu-oom-unexpected"))
    with TestClient(
        create_inference_app(StatelessInferenceWorker(backend=crash_spy)),
        raise_server_exceptions=False,
    ) as client:
        res = client.post(
            "/internal/v1/infer/ask",
            json={
                "ask_id": "wipe-crash",
                "question_text": "What is this?",
                "photo_b64": photo_b64,
                "audio_b64": audio_b64,
            },
        )
    assert res.status_code == 500
    assert photo_b64 not in res.text
    assert audio_b64 not in res.text
    assert "PRIVATE-PHOTO-SECRET" not in res.text
    assert len(crash_spy.seen_photo_bufs) == 1
    assert len(crash_spy.seen_audio_bufs) == 1
    assert all(b == 0 for b in crash_spy.seen_photo_bufs[0])
    assert all(b == 0 for b in crash_spy.seen_audio_bufs[0])

    pam_spy = _SpyBackend(
        pam_exception=WorkerDomainError(504, "INFERENCE_TIMEOUT", "PAM timed out")
    )
    with TestClient(create_inference_app(StatelessInferenceWorker(backend=pam_spy))) as client:
        res = client.post(
            "/internal/v1/infer/pronunciation",
            json={
                "reference_term": "cup",
                "target_language": "en",
                "audio_b64": audio_b64,
            },
        )
    assert res.status_code == 504
    assert res.json()["code"] == "INFERENCE_TIMEOUT"
    assert len(pam_spy.seen_audio_bufs) == 1
    assert all(b == 0 for b in pam_spy.seen_audio_bufs[0])


def test_asgi_rejects_contract_invalid_backend_outputs_with_502() -> None:
    bad_ask_payload: dict[str, Any] = {
        "response_id": "bad-1",
        "ask_id": "ask-bad",
        "native_language": "vi",
        "target_language": "en",
        "processing_mode": "CLOUD",
        "confidence": 1.5,
        "is_low_confidence": False,
        "model_version": "bad-model",
        "segments": [],
    }
    bad_ask_spy = _SpyBackend(
        ask_result=BackendAskResult(
            response_payload=bad_ask_payload,
            card_candidate_payloads=[],
            estimated_cost_usd=0.001,
        )
    )
    with TestClient(create_inference_app(StatelessInferenceWorker(backend=bad_ask_spy))) as client:
        res = client.post(
            "/internal/v1/infer/ask",
            json={"ask_id": "ask-bad", "question_text": "Hello?"},
        )
    assert res.status_code == 502
    assert res.json()["code"] == "INFERENCE_CONTRACT_VIOLATION"

    bad_pam_spy = _SpyBackend(
        pam_result=BackendPronunciationResult(
            assessment_payload={
                "overall": 70.0,
                "band": "CLOSE",
                "confidence": 0.9,
                "model_version": "bad-pam",
                "words": [
                    {
                        "text": "cup",
                        "score": 70.0,
                        "phonemes": [
                            {"expected": "k", "heard": "k", "score": 10.0, "error": "omission"}
                        ],
                    }
                ],
            },
            estimated_cost_usd=0.001,
        )
    )
    valid_audio = base64.b64encode(b"0123456789abcdef0123456789abcdef").decode("ascii")
    with TestClient(create_inference_app(StatelessInferenceWorker(backend=bad_pam_spy))) as client:
        res = client.post(
            "/internal/v1/infer/pronunciation",
            json={"reference_term": "cup", "target_language": "en", "audio_b64": valid_audio},
        )
    assert res.status_code == 502
    assert res.json()["code"] == "INFERENCE_CONTRACT_VIOLATION"


def test_create_worker_from_env_enforces_production_fail_fast() -> None:
    with pytest.raises(WorkerStartupError):
        create_worker_from_env(
            {
                "WORDWAY_ENV": "production",
                "WORDWAY_INFERENCE_BACKEND": "fixture",
            }
        )

    worker = create_worker_from_env(
        {
            "WORDWAY_ENV": "production",
            "WORDWAY_INFERENCE_BACKEND": "vllm",
            "WORDWAY_REQUIRE_GPU": "true",
            "WORDWAY_VLLM_BASE_URL": "http://vllm-gemma4.internal:8000",
            "WORDWAY_MODEL_VERSION": "google/gemma-4-e4b-it",
        }
    )
    app = create_inference_app(worker)
    with TestClient(app) as client:
        health = client.get("/healthz")
        assert health.status_code == 200
        body = health.json()
        assert body["backend"] == "vllm"
        assert body["model_version"] == "google/gemma-4-e4b-it"
        assert body["persists_learner_media"] is False

        ready = client.get("/readyz")
        assert ready.status_code == 200
        assert ready.json()["ready"] is True
        assert ready.json()["compute_runtime"] == "gpu"


def test_asgi_rejects_policy_violation_and_malformed_requests_without_leaking_media() -> None:
    secret_photo = base64.b64encode(b"ULTRA-SECRET-LEARNER-FACE-PHOTO").decode("ascii")
    spy = _SpyBackend()
    app = create_inference_app(StatelessInferenceWorker(backend=spy))

    with TestClient(app) as client:
        policy_res = client.post(
            "/internal/v1/infer/ask",
            json={
                "ask_id": "ask-policy-1",
                "question_text": "Tell me [policy-violation] details",
                "photo_b64": secret_photo,
            },
        )
        assert policy_res.status_code == 422
        assert policy_res.json()["code"] == "POLICY_VIOLATION"
        assert secret_photo not in policy_res.text
        assert "ULTRA-SECRET" not in policy_res.text
        assert spy.seen_photo_bufs == []

        empty_res = client.post(
            "/internal/v1/infer/ask",
            json={"ask_id": "ask-empty-1"},
        )
        assert empty_res.status_code == 400
        assert empty_res.json()["code"] == "BAD_REQUEST"

        bad_b64_res = client.post(
            "/internal/v1/infer/ask",
            json={
                "ask_id": "ask-bad-b64",
                "question_text": "Hello",
                "photo_b64": "!!!not-valid-base64!!!",
            },
        )
        assert bad_b64_res.status_code == 400
        assert bad_b64_res.json()["code"] == "BAD_REQUEST"

        extra_field_res = client.post(
            "/internal/v1/infer/ask",
            json={
                "ask_id": "ask-extra",
                "photo_b64": secret_photo,
                "unexpected_field": "nope",
            },
        )
        assert extra_field_res.status_code == 400
        extra_body = extra_field_res.json()
        assert extra_body["code"] == "BAD_REQUEST"
        assert secret_photo not in extra_field_res.text
        assert "nope" not in extra_field_res.text
        assert extra_body["errors"] == [{"field": "unexpected_field", "type": "extra_forbidden"}]

        removed_scenario_res = client.post(
            "/internal/v1/infer/ask",
            json={
                "ask_id": "ask-removed-scenario",
                "question_text": "Cái này là gì?",
                "scenario_id": "cafe_order",
            },
        )
        assert removed_scenario_res.status_code == 400
        removed_scenario_body = removed_scenario_res.json()
        assert removed_scenario_body["code"] == "BAD_REQUEST"
        assert "cafe_order" not in removed_scenario_res.text
        assert removed_scenario_body["errors"] == [
            {"field": "scenario_id", "type": "extra_forbidden"}
        ]


def test_cli_entrypoint_exits_nonzero_when_production_has_fixture_backend(
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
) -> None:
    import wordway_inference.__main__ as cli_main

    monkeypatch.setenv("WORDWAY_ENV", "production")
    monkeypatch.setenv("WORDWAY_INFERENCE_BACKEND", "fixture")

    with pytest.raises(SystemExit) as exc_info:
        cli_main.main()

    assert exc_info.value.code == 1
    captured = capsys.readouterr()
    assert "fixture" in captured.err.lower()


def test_asgi_rejects_oversized_body_via_content_length_and_chunked_stream_with_413() -> None:
    spy = _SpyBackend()
    app = create_inference_app(StatelessInferenceWorker(backend=spy), max_request_bytes=1024)
    oversized_body = ('{"ask_id":"ask-huge","question_text":"' + ("a" * 2048) + '"}').encode(
        "utf-8"
    )

    with TestClient(app) as client:
        cl_res = client.post(
            "/internal/v1/infer/ask",
            content=oversized_body,
            headers={"Content-Type": "application/json"},
        )
        assert cl_res.status_code == 413
        assert cl_res.json()["code"] == "PAYLOAD_TOO_LARGE"
        assert "aaaa" not in cl_res.text

        def _chunked_body() -> Iterator[bytes]:
            for idx in range(0, len(oversized_body), 256):
                yield oversized_body[idx : idx + 256]

        stream_res = client.post(
            "/internal/v1/infer/ask",
            content=_chunked_body(),
            headers={"Content-Type": "application/json"},
        )
        assert stream_res.status_code == 413
        assert stream_res.json()["code"] == "PAYLOAD_TOO_LARGE"
        assert "aaaa" not in stream_res.text

        ok_res = client.post(
            "/internal/v1/infer/ask",
            json={"ask_id": "ask-small", "question_text": "What is this?"},
        )
        assert ok_res.status_code == 200

    assert spy.seen_photo_bufs == []
    assert spy.seen_audio_bufs == []


@pytest.mark.parametrize(
    ("path", "payload", "expected_field"),
    [
        (
            "/internal/v1/infer/ask",
            {"ask_id": "ask-long-q", "question_text": "Q" * 4001},
            "question_text",
        ),
        (
            "/internal/v1/infer/ask",
            {
                "ask_id": "ask-long-ctx",
                "question_text": "ok",
                "session_context": "C" * 32001,
            },
            "session_context",
        ),
        (
            "/internal/v1/infer/ask",
            {
                "ask_id": "ask-long-photo",
                "question_text": "ok",
                "photo_b64": "A" * 7_000_001,
            },
            "photo_b64",
        ),
        (
            "/internal/v1/infer/ask",
            {
                "ask_id": "ask-long-audio",
                "audio_b64": "B" * 7_000_001,
            },
            "audio_b64",
        ),
        (
            "/internal/v1/infer/pronunciation",
            {
                "reference_term": "T" * 257,
                "target_language": "en",
                "audio_b64": base64.b64encode(b"0123456789abcdef0123456789abcdef").decode("ascii"),
            },
            "reference_term",
        ),
        (
            "/internal/v1/infer/pronunciation",
            {
                "reference_term": "cup",
                "target_language": "en",
                "audio_b64": "D" * 7_000_001,
            },
            "audio_b64",
        ),
    ],
)
def test_asgi_enforces_pydantic_field_max_length_without_echoing_input(
    path: str,
    payload: dict[str, Any],
    expected_field: str,
) -> None:
    app = create_inference_app(
        StatelessInferenceWorker(),
        max_request_bytes=12 * 1024 * 1024,
    )
    with TestClient(app) as client:
        res = client.post(path, json=payload)

    assert res.status_code == 400
    body = res.json()
    assert body["code"] == "BAD_REQUEST"
    assert {"field": expected_field, "type": "string_too_long"} in body["errors"]
    assert "QQQQQQQQ" not in res.text
    assert "CCCCCCCC" not in res.text
    assert "AAAAAAAA" not in res.text
    assert "BBBBBBBB" not in res.text
    assert "TTTTTTTT" not in res.text
    assert "DDDDDDDD" not in res.text


def test_asgi_502_sanitizes_contract_errors_and_500_emits_pii_free_structured_log(
    caplog: pytest.LogCaptureFixture,
) -> None:
    secret_payload = "SENSITIVE-MODEL-VALUE-7777"
    bad_ask_spy = _SpyBackend(
        ask_result=BackendAskResult(
            response_payload={
                "response_id": "bad-leak",
                "ask_id": "ask-bad-leak",
                "native_language": "vi",
                "target_language": secret_payload,
                "processing_mode": "CLOUD",
                "confidence": 0.9,
                "is_low_confidence": False,
                "model_version": "bad-model",
                "segments": [{"seq": 0, "lang": "vi", "text": "ok"}],
            },
            card_candidate_payloads=[],
            estimated_cost_usd=0.001,
        )
    )
    with TestClient(create_inference_app(StatelessInferenceWorker(backend=bad_ask_spy))) as client:
        res_502 = client.post(
            "/internal/v1/infer/ask",
            json={"ask_id": "ask-bad-leak", "question_text": "Hello"},
        )
    assert res_502.status_code == 502
    body_502 = res_502.json()
    assert body_502["code"] == "INFERENCE_CONTRACT_VIOLATION"
    assert secret_payload not in res_502.text
    assert "target_language" in body_502["message"]

    photo_b64 = base64.b64encode(b"ULTRA-SECRET-PHOTO-FOR-500-LOG").decode("ascii")
    crash_spy = _SpyBackend(ask_exception=RuntimeError("SECRET-INTERNAL-EXCEPTION-DETAIL"))
    caplog.clear()
    with (
        caplog.at_level("ERROR", logger="wordway_inference.pipeline"),
        TestClient(
            create_inference_app(StatelessInferenceWorker(backend=crash_spy)),
            raise_server_exceptions=False,
        ) as client,
    ):
        res_500 = client.post(
            "/internal/v1/infer/ask",
            json={
                "ask_id": "ask-500-log",
                "question_text": "PRIVATE-QUESTION-999",
                "photo_b64": photo_b64,
            },
            headers={"X-Secret-Header": "HEADER-TOKEN-XYZ"},
        )

    assert res_500.status_code == 500
    assert res_500.json()["code"] == "INTERNAL_ERROR"
    assert photo_b64 not in res_500.text
    assert "SECRET-INTERNAL-EXCEPTION-DETAIL" not in res_500.text
    assert len(caplog.records) == 1
    log_msg = caplog.records[0].getMessage()
    assert "RuntimeError" in log_msg
    assert "/internal/v1/infer/ask" in log_msg
    assert photo_b64 not in log_msg
    assert "PRIVATE-QUESTION-999" not in log_msg
    assert "HEADER-TOKEN-XYZ" not in log_msg
    assert "SECRET-INTERNAL-EXCEPTION-DETAIL" not in log_msg


def test_asgi_readyz_probes_readiness_once_and_lifespan_closes_backend(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    import wordway_inference.pipeline as pipeline_mod

    probe_calls = 0
    real_eval = pipeline_mod.evaluate_worker_readiness

    def _counting_eval(*args: Any, **kwargs: Any) -> Any:
        nonlocal probe_calls
        probe_calls += 1
        return real_eval(*args, **kwargs)

    monkeypatch.setattr(pipeline_mod, "evaluate_worker_readiness", _counting_eval)
    monkeypatch.setattr("wordway_inference.worker._detect_local_gpu_available", lambda: False)

    closed = False

    class _ClosableSpyBackend(_SpyBackend):
        def close(self) -> None:
            nonlocal closed
            closed = True

    spy = _ClosableSpyBackend()
    app = create_inference_app(StatelessInferenceWorker(backend=spy))
    with TestClient(app) as client:
        ready_res = client.get("/readyz")
        assert ready_res.status_code == 200
        assert probe_calls == 1
        assert closed is False

    assert closed is True


def test_worker_skips_duplicate_contract_validation_for_prevalidated_backend(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    import json

    import httpx

    from wordway_inference.backends import OpenAICompatibleBackend
    from wordway_inference.contracts import ContractValidator

    validator = ContractValidator()
    schema_calls = 0
    real_summary = validator.validate_json_schema_summary

    def _counting_summary(contract: Any, payload: object) -> list[str]:
        nonlocal schema_calls
        schema_calls += 1
        return real_summary(contract, payload)

    monkeypatch.setattr(validator, "validate_json_schema_summary", _counting_summary)

    model_json = {
        "response": {
            "confidence": 0.9,
            "is_low_confidence": False,
            "segments": [{"seq": 0, "lang": "vi", "text": "Từ này là cup."}],
        },
        "card_candidates": [
            {
                "term": "cup",
                "canonical_term": "cup",
                "part_of_speech": "noun",
                "sense": "cái tách",
                "phonetic": "/kʌp/",
                "example": {"target": "A cup of tea.", "native": "Một tách trà."},
                "topic": "Dining",
                "difficulty": "A1",
            }
        ],
    }
    backend = OpenAICompatibleBackend(
        backend_kind="vllm",
        base_url="http://vllm.internal:8000",
        validator=validator,
        transport=httpx.MockTransport(
            lambda _r: httpx.Response(
                200,
                json={"choices": [{"message": {"content": json.dumps(model_json)}}]},
            )
        ),
    )
    worker = StatelessInferenceWorker(validator=validator, backend=backend)
    with TestClient(create_inference_app(worker)) as client:
        res = client.post(
            "/internal/v1/infer/ask",
            json={"ask_id": "ask-single-val", "question_text": "What is this?"},
        )
    assert res.status_code == 200
    assert schema_calls == 2

    pam_schema_calls = 0
    pam_validator = ContractValidator()
    real_pam_summary = pam_validator.validate_json_schema_summary

    def _counting_pam_summary(contract: Any, payload: object) -> list[str]:
        nonlocal pam_schema_calls
        pam_schema_calls += 1
        return real_pam_summary(contract, payload)

    monkeypatch.setattr(pam_validator, "validate_json_schema_summary", _counting_pam_summary)
    pam_json = {
        "overall": 88.0,
        "band": "GOOD",
        "confidence": 0.91,
        "words": [
            {
                "text": "cup",
                "score": 88.0,
                "phonemes": [{"expected": "k", "heard": "k", "score": 88.0}],
            }
        ],
    }
    pam_backend = OpenAICompatibleBackend(
        backend_kind="vllm",
        base_url="http://vllm.internal:8000",
        validator=pam_validator,
        transport=httpx.MockTransport(
            lambda _r: httpx.Response(
                200,
                json={"choices": [{"message": {"content": json.dumps(pam_json)}}]},
            )
        ),
    )
    valid_audio = base64.b64encode(b"0123456789abcdef0123456789abcdef").decode("ascii")
    with TestClient(
        create_inference_app(StatelessInferenceWorker(validator=pam_validator, backend=pam_backend))
    ) as client:
        pam_res = client.post(
            "/internal/v1/infer/pronunciation",
            json={"reference_term": "cup", "target_language": "en", "audio_b64": valid_audio},
        )
    assert pam_res.status_code == 200
    assert pam_schema_calls == 1


def test_asgi_does_not_expose_removed_legacy_route_aliases() -> None:
    app = create_inference_app(StatelessInferenceWorker())
    with TestClient(app) as client:
        assert client.get("/internal/v1/health").status_code == 404
        assert (
            client.post("/infer/ask", json={"ask_id": "a1", "question_text": "hi"}).status_code
            == 404
        )
        assert (
            client.post(
                "/infer/pronunciation",
                json={"reference_term": "cup", "target_language": "en", "audio_b64": "AAAA"},
            ).status_code
            == 404
        )


def test_asgi_speech_endpoints_transcribe_synthesize_and_reject_unconfigured_prod_with_503() -> (
    None
):
    app = create_inference_app(StatelessInferenceWorker())
    audio_b64 = base64.b64encode(b"0123456789abcdef0123456789abcdef").decode("ascii")
    with TestClient(app) as client:
        asr_res = client.post(
            "/internal/v1/speech/transcribe",
            json={"audio_b64": audio_b64, "language": "vi"},
        )
        assert asr_res.status_code == 200
        asr_body = asr_res.json()
        assert asr_body["language"] == "vi"
        assert asr_body["backend_kind"] == "fixture"
        assert asr_body["text"]

        tts_res = client.post(
            "/internal/v1/speech/synthesize",
            json={"text": "Xin chào", "language": "vi"},
        )
        assert tts_res.status_code == 200
        tts_body = tts_res.json()
        assert tts_body["content_type"] == "audio/wav"
        assert base64.b64decode(tts_body["audio_b64"])[:4] == b"RIFF"

    prod_worker = create_worker_from_env(
        {
            "WORDWAY_ENV": "production",
            "WORDWAY_INFERENCE_BACKEND": "vllm",
            "WORDWAY_VLLM_BASE_URL": "http://vllm-gemma4.internal:8000",
        }
    )
    with TestClient(create_inference_app(prod_worker)) as client:
        assert (
            client.post(
                "/internal/v1/speech/transcribe",
                json={"audio_b64": audio_b64, "language": "vi"},
            ).status_code
            == 503
        )
        assert (
            client.post(
                "/internal/v1/speech/synthesize",
                json={"text": "Xin chào", "language": "vi"},
            ).status_code
            == 503
        )
