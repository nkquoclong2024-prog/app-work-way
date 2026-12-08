"""CLI entrypoint launching the stateless Wordway ASGI inference worker via Uvicorn."""

from __future__ import annotations

import os
import sys

import uvicorn

from wordway_inference.backends import WorkerStartupError
from wordway_inference.pipeline import create_inference_app, create_worker_from_env


def _parse_port(raw_port: str) -> int:
    try:
        port = int(raw_port)
    except ValueError as exc:
        raise WorkerStartupError("WORDWAY_INFERENCE_PORT must be an integer in 1..65535.") from exc
    if not (1 <= port <= 65535):
        raise WorkerStartupError("WORDWAY_INFERENCE_PORT must be in 1..65535.")
    return port


def main() -> None:
    host = os.environ.get("WORDWAY_INFERENCE_HOST", "0.0.0.0")
    raw_port = os.environ.get("WORDWAY_INFERENCE_PORT", "8090").strip()

    try:
        port = _parse_port(raw_port)
        worker = create_worker_from_env(os.environ)
    except (WorkerStartupError, ValueError) as exc:
        sys.stderr.write(f"FATAL wordway-inference startup rejected: {exc}\n")
        sys.stderr.flush()
        raise SystemExit(1) from exc

    app = create_inference_app(worker)
    sys.stdout.write(
        f"wordway-inference ASGI listening on http://{host}:{port} "
        f"(queue={worker.config.queue_name}, backend={worker.backend.backend_kind}, "
        f"model={worker.backend.model_version})\n"
    )
    sys.stdout.flush()

    uvicorn.run(
        app,
        host=host,
        port=port,
        access_log=False,
        server_header=False,
    )


if __name__ == "__main__":
    main()
