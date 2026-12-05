from __future__ import annotations

import base64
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
    create_app_from_env,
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


def test_asgi_healthz_and_readyz_report_readiness_and_zero_persistence() -> None:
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

        legacy = client.get("/internal/v1/health")
        assert legacy.status_code == 200
        assert legacy.json()["ready"] is True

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


@pytest.mark.parametrize("path", ["/infer/ask", "/internal/v1/infer/ask"])
@pytest.mark.parametrize("target_lang", ["en", "ja", "ko", "zh", "fr"])
def test_asgi_infer_ask_serves_multilingual_contract_valid_responses(
    path: str,
    target_lang: str,
) -> None:
    app = create_inference_app(StatelessInferenceWorker())
    photo_b64 = base64.b64encode(b"SECRET-PHOTO-BYTES-FOR-ASK").decode("ascii")

    with TestClient(app) as client:
        resp = client.post(
            path,
            json={
                "ask_id": f"asgi-ask-{target_lang}",
                "native_language": "vi",
                "target_language": target_lang,
                "level": "B1",
                "question_text": "Từ này dùng sao?",
                "scenario_id": "cafe_order",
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


@pytest.mark.parametrize("path", ["/infer/pronunciation", "/internal/v1/infer/pronunciation"])
def test_asgi_infer_pronunciation_enforces_english_calibration_and_audio_length(path: str) -> None:
    app = create_inference_app(StatelessInferenceWorker())
    valid_audio = base64.b64encode(b"0123456789abcdef0123456789abcdef").decode("ascii")
    short_audio = base64.b64encode(b"short").decode("ascii")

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

    # 1. Success path zeroes both photo and audio buffers
    ok_spy = _SpyBackend()
    with TestClient(create_inference_app(StatelessInferenceWorker(backend=ok_spy))) as client:
        res = client.post(
            "/infer/ask",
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

    # 2. Unexpected backend exception still zeroes both buffers and does not leak secret bytes
    crash_spy = _SpyBackend(ask_exception=RuntimeError("gpu-oom-unexpected"))
    with TestClient(
        create_inference_app(StatelessInferenceWorker(backend=crash_spy)),
        raise_server_exceptions=False,
    ) as client:
        res = client.post(
            "/infer/ask",
            json={
                "ask_id": "wipe-crash",
                "question_text": "What is this?",
                "photo_b64": photo_b64,
                "audio_b64": audio_b64,
            },
        )
    assert res.status_code == 500
    assert "PRIVATE-PHOTO-SECRET" not in res.text
    assert len(crash_spy.seen_photo_bufs) == 1
    assert len(crash_spy.seen_audio_bufs) == 1
    assert all(b == 0 for b in crash_spy.seen_photo_bufs[0])
    assert all(b == 0 for b in crash_spy.seen_audio_bufs[0])

    # 3. Domain timeout error during PAM zeroes audio buffer
    pam_spy = _SpyBackend(
        pam_exception=WorkerDomainError(504, "INFERENCE_TIMEOUT", "PAM timed out")
    )
    with TestClient(create_inference_app(StatelessInferenceWorker(backend=pam_spy))) as client:
        res = client.post(
            "/infer/pronunciation",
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
        "confidence": 1.5,  # violates schema maximum=1
        "is_low_confidence": False,
        "model_version": "bad-model",
        "segments": [],  # violates minItems=1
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
            "/infer/ask",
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
                            # omission MUST have heard=None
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
            "/infer/pronunciation",
            json={"reference_term": "cup", "target_language": "en", "audio_b64": valid_audio},
        )
    assert res.status_code == 502
    assert res.json()["code"] == "INFERENCE_CONTRACT_VIOLATION"


def test_create_worker_and_app_from_env_enforce_production_fail_fast() -> None:
    with pytest.raises(WorkerStartupError):
        create_worker_from_env(
            {
                "WORDWAY_ENV": "production",
                "WORDWAY_INFERENCE_BACKEND": "fixture",
            }
        )

    app = create_app_from_env(
        {
            "WORDWAY_ENV": "production",
            "WORDWAY_INFERENCE_BACKEND": "vllm",
            "WORDWAY_REQUIRE_GPU": "true",
            "WORDWAY_VLLM_BASE_URL": "http://vllm-gemma4.internal:8000",
            "WORDWAY_MODEL_VERSION": "google/gemma-4-e4b-it",
        }
    )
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
        # Safety policy violation rejects with 422 before calling backend and wipes buffer
        policy_res = client.post(
            "/infer/ask",
            json={
                "ask_id": "ask-policy-1",
                "question_text": "Tell me [policy-violation] details",
                "photo_b64": secret_photo,
            },
        )
        assert policy_res.status_code == 422
        assert policy_res.json()["code"] == "POLICY_VIOLATION"
        assert "ULTRA-SECRET" not in policy_res.text

        # Neither question_text nor audio_b64 -> 400 BAD_REQUEST
        empty_res = client.post(
            "/infer/ask",
            json={"ask_id": "ask-empty-1"},
        )
        assert empty_res.status_code == 400
        assert empty_res.json()["code"] == "BAD_REQUEST"

        # Invalid base64 -> 400 BAD_REQUEST without reflecting media
        bad_b64_res = client.post(
            "/infer/ask",
            json={
                "ask_id": "ask-bad-b64",
                "question_text": "Hello",
                "photo_b64": "!!!not-valid-base64!!!",
            },
        )
        assert bad_b64_res.status_code == 400
        assert bad_b64_res.json()["code"] == "BAD_REQUEST"

        # Schema-invalid request (extra forbidden field) -> 400 BAD_REQUEST without reflecting photo
        extra_field_res = client.post(
            "/infer/ask",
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
