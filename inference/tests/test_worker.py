import pytest

from wordway_inference import ComputeRuntime, WorkerConfig, evaluate_worker_readiness


def test_worker_readiness_passes_without_gpu_dependency() -> None:
    config = WorkerConfig(queue_name="wordway-cloud-asks")

    readiness = evaluate_worker_readiness(config)

    expected_runtime: ComputeRuntime = "cpu-only"
    assert readiness.ready is True
    assert readiness.queue_name == "wordway-cloud-asks"
    assert readiness.compute_runtime == expected_runtime
    assert readiness.persists_learner_media is False


def test_worker_readiness_reports_gpu_compute_runtime_when_required() -> None:
    config = WorkerConfig(queue_name="wordway-cloud-asks", require_gpu=True)

    readiness = evaluate_worker_readiness(config)

    assert readiness.ready is False
    assert readiness.compute_runtime == "gpu"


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


def test_worker_cli_entrypoint_imports_and_serves_healthz() -> None:
    import json
    import threading
    import urllib.request

    import wordway_inference.__main__ as cli_main
    from wordway_inference.pipeline import StatelessInferenceWorker, create_internal_worker_server

    assert callable(cli_main.main)
    server = create_internal_worker_server(StatelessInferenceWorker(), host="127.0.0.1", port=0)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        port = server.server_address[1]
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/healthz") as resp:
            assert resp.status == 200
            payload = json.loads(resp.read().decode("utf-8"))
            assert payload["status"] == "ok"
            assert payload["persists_learner_media"] is False
    finally:
        server.shutdown()
        server.server_close()
