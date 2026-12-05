"""CLI entrypoint launching the stateless Wordway ASGI inference worker via Uvicorn."""

from __future__ import annotations

import os
import sys

import uvicorn

from .backends import WorkerStartupError
from .pipeline import create_inference_app, create_worker_from_env


def main() -> None:
    host = os.environ.get("WORDWAY_INFERENCE_HOST", "0.0.0.0")
    port = int(os.environ.get("WORDWAY_INFERENCE_PORT", "8090"))

    try:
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
