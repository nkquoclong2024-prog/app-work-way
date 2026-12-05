"""CLI entrypoint for the stateless Wordway GPU inference worker (ADR-0001)."""

from __future__ import annotations

import os
import signal
import sys

from .pipeline import StatelessInferenceWorker, create_worker_http_server


def main() -> None:
    host = os.environ.get("WORDWAY_INFERENCE_HOST", "0.0.0.0")
    port = int(os.environ.get("WORDWAY_INFERENCE_PORT", "8090"))
    model_version = os.environ.get("WORDWAY_MODEL_VERSION", "gemma4-cloud-v1")

    worker = StatelessInferenceWorker(model_version=model_version)
    server = create_worker_http_server(worker, host=host, port=port)

    def _shutdown(_signum: int, _frame: object) -> None:
        server.shutdown()

    signal.signal(signal.SIGINT, _shutdown)
    signal.signal(signal.SIGTERM, _shutdown)

    sys.stdout.write(
        f"wordway-inference listening on http://{host}:{port} (model={model_version})\n"
    )
    sys.stdout.flush()
    try:
        server.serve_forever()
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
