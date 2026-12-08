from __future__ import annotations

import importlib
import importlib.util
from dataclasses import dataclass
from pathlib import Path
from typing import Literal

ComputeRuntime = Literal["cpu-only", "gpu"]

_REMOTE_ACCELERATED_BACKENDS: frozenset[str] = frozenset({"vllm", "openai_compat", "gemini"})


def _detect_local_gpu_available() -> bool:
    """Detect whether a local CUDA GPU device is present in the container runtime."""
    if Path("/dev/nvidia0").exists() or Path("/dev/nvidiactl").exists():
        return True
    if importlib.util.find_spec("torch") is not None:
        try:
            torch = importlib.import_module("torch")
            return bool(torch.cuda.is_available())
        except (ImportError, OSError, RuntimeError):
            return False
    return False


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


def evaluate_worker_readiness(
    config: WorkerConfig,
    gpu_available: bool | None = None,
) -> WorkerReadiness:
    compute_runtime: ComputeRuntime = "gpu" if config.require_gpu else "cpu-only"
    if not config.require_gpu:
        ready = True
    elif gpu_available is not None:
        ready = bool(gpu_available)
    else:
        remote_ready = config.backend_kind.strip().lower() in _REMOTE_ACCELERATED_BACKENDS
        ready = remote_ready or _detect_local_gpu_available()
    return WorkerReadiness(
        ready=ready,
        queue_name=config.queue_name.strip(),
        compute_runtime=compute_runtime,
        persists_learner_media=config.persist_learner_media,
    )
