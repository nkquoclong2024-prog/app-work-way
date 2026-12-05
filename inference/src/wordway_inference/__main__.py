"""CLI entrypoint for the stateless Wordway GPU inference worker (ADR-0001)."""

from __future__ import annotations

import os
import signal
import sys

from .pipeline import StatelessInferenceWorker, create_internal_worker_server
from .worker import WorkerConfig


def main() -> None:
    host = os.environ.get("WORDWAY_INFERENCE_HOST", "0.0.0.0")
    port = int(os.environ.get("WORDWAY_INFERENCE_PORT", "8090"))
    queue_name = os.environ.get("WORDWAY_INFERENCE_QUEUE", "wordway-cloud-infer")
    require_gpu = os.environ.get("WORDWAY_REQUIRE_GPU", "false").lower() == "true"

    worker = StatelessInferenceWorker(
        config=WorkerConfig(queue_name=queue_name, require_gpu=require_gpu),
    )
    server = create_internal_worker_server(worker, host=host, port=port)

    def _shutdown(_signum: int, _frame: object) -> None:
        server.shutdown()

    signal.signal(signal.SIGINT, _shutdown)
    signal.signal(signal.SIGTERM, _shutdown)

    sys.stdout.write(
        f"wordway-inference listening on http://{host}:{port} (queue={queue_name})\n"
    )
    sys.stdout.flush()
    try:
        server.serve_forever()
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
