from typing import Any

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from wordway_inference import ComputeRuntime, WorkerConfig, evaluate_worker_readiness


def test_worker_readiness_passes_without_gpu_dependency() -> None:
    config = WorkerConfig(queue_name="wordway-cloud-asks")

    readiness = evaluate_worker_readiness(config)

    expected_runtime: ComputeRuntime = "cpu-only"
    assert readiness.ready is True
    assert readiness.queue_name == "wordway-cloud-asks"
    assert readiness.compute_runtime == expected_runtime
    assert readiness.persists_learner_media is False


def test_worker_readiness_reports_gpu_compute_runtime_when_required(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    config = WorkerConfig(queue_name="wordway-cloud-asks", require_gpu=True)

    monkeypatch.setattr("wordway_inference.worker._detect_local_gpu_available", lambda: False)
    unavailable = evaluate_worker_readiness(config)
    assert unavailable.ready is False
    assert unavailable.compute_runtime == "gpu"

    monkeypatch.setattr("wordway_inference.worker._detect_local_gpu_available", lambda: True)
    available = evaluate_worker_readiness(config)
    assert available.ready is True
    assert available.compute_runtime == "gpu"


def test_worker_readiness_honors_gpu_available_and_remote_accelerated_backends() -> None:
    fixture_gpu_cfg = WorkerConfig(queue_name="wordway-cloud-asks", require_gpu=True)
    assert evaluate_worker_readiness(fixture_gpu_cfg, gpu_available=True).ready is True
    assert evaluate_worker_readiness(fixture_gpu_cfg, gpu_available=False).ready is False

    for backend_kind in ("vllm", "openai_compat", "gemini"):
        remote_cfg = WorkerConfig(
            queue_name="wordway-cloud-asks",
            require_gpu=True,
            backend_kind=backend_kind,
        )
        remote_ready = evaluate_worker_readiness(remote_cfg)
        assert remote_ready.ready is True
        assert remote_ready.compute_runtime == "gpu"
        assert evaluate_worker_readiness(remote_cfg, gpu_available=False).ready is False


def test_worker_rejects_persisting_learner_media_per_adr_0001() -> None:
    with pytest.raises(ValueError, match="learner media"):
        WorkerConfig(queue_name="wordway-cloud-asks", persist_learner_media=True)


def test_worker_rejects_blank_queue_name() -> None:
    with pytest.raises(ValueError, match="queue_name"):
        WorkerConfig(queue_name="   ")


def test_worker_cli_entrypoint_builds_asgi_app_and_serves_healthz(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    import wordway_inference.__main__ as cli_main

    captured: dict[str, Any] = {}

    def _capture_uvicorn_run(app: FastAPI, **kwargs: Any) -> None:
        captured["app"] = app
        captured["kwargs"] = kwargs

    monkeypatch.setattr(cli_main.uvicorn, "run", _capture_uvicorn_run)
    monkeypatch.setenv("WORDWAY_ENV", "development")
    monkeypatch.setenv("WORDWAY_INFERENCE_BACKEND", "fixture")
    monkeypatch.setenv("WORDWAY_INFERENCE_HOST", "127.0.0.1")
    monkeypatch.setenv("WORDWAY_INFERENCE_PORT", "8099")

    cli_main.main()

    assert isinstance(captured["app"], FastAPI)
    assert captured["kwargs"]["host"] == "127.0.0.1"
    assert captured["kwargs"]["port"] == 8099
    assert captured["kwargs"]["access_log"] is False
    assert captured["kwargs"]["server_header"] is False

    with TestClient(captured["app"]) as client:
        resp = client.get("/healthz")
    assert resp.status_code == 200
    payload = resp.json()
    assert payload["status"] == "ok"
    assert payload["persists_learner_media"] is False


@pytest.mark.parametrize("bad_port", ["not-a-port", "0", "-1", "65536", "99999", ""])
def test_cli_entrypoint_exits_nonzero_on_invalid_port(
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
    bad_port: str,
) -> None:
    import wordway_inference.__main__ as cli_main

    def _fail_uvicorn(*_args: object, **_kwargs: object) -> None:
        pytest.fail("uvicorn.run must not be called when WORDWAY_INFERENCE_PORT is invalid")

    monkeypatch.setattr(cli_main.uvicorn, "run", _fail_uvicorn)
    monkeypatch.setenv("WORDWAY_ENV", "development")
    monkeypatch.setenv("WORDWAY_INFERENCE_BACKEND", "fixture")
    monkeypatch.setenv("WORDWAY_INFERENCE_PORT", bad_port)

    with pytest.raises(SystemExit) as exc_info:
        cli_main.main()

    assert exc_info.value.code == 1
    assert "WORDWAY_INFERENCE_PORT" in capsys.readouterr().err
