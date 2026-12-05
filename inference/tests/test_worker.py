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


def test_worker_rejects_persisting_learner_media_per_adr_0001() -> None:
    with pytest.raises(ValueError, match="learner media"):
        WorkerConfig(queue_name="wordway-cloud-asks", persist_learner_media=True)


def test_worker_rejects_blank_queue_name() -> None:
    with pytest.raises(ValueError, match="queue_name"):
        WorkerConfig(queue_name="   ")
