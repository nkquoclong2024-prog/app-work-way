from dataclasses import dataclass
from typing import Literal

ComputeRuntime = Literal["cpu-only", "gpu"]


@dataclass(frozen=True)
class WorkerConfig:
    queue_name: str
    require_gpu: bool = False
    persist_learner_media: bool = False
    is_production: bool = False
    backend_kind: str = "fixture"

    def __post_init__(self) -> None:
        if not self.queue_name.strip():
            raise ValueError("queue_name must be a non-empty string")
        if self.persist_learner_media:
            raise ValueError("Wordway inference workers must never persist learner media to disk")
        if self.is_production and self.backend_kind.strip().lower() == "fixture":
            raise ValueError("fixture inference backend is forbidden when production is active")


@dataclass(frozen=True)
class WorkerReadiness:
    ready: bool
    queue_name: str
    compute_runtime: ComputeRuntime
    persists_learner_media: bool


def evaluate_worker_readiness(config: WorkerConfig) -> WorkerReadiness:
    compute_runtime: ComputeRuntime = "gpu" if config.require_gpu else "cpu-only"
    return WorkerReadiness(
        ready=not config.require_gpu,
        queue_name=config.queue_name.strip(),
        compute_runtime=compute_runtime,
        persists_learner_media=config.persist_learner_media,
    )
