# Stateless Python ASGI Inference Worker container (ADR-0001, ADR-0006).
# Zero learner media is persisted to disk; all media buffers are zeroed after each request.
FROM python:3.12-slim AS runtime

WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1
ENV PYTHONUNBUFFERED=1

COPY contracts ./contracts
COPY inference/pyproject.toml ./inference/pyproject.toml
COPY inference/src ./inference/src

RUN pip install --no-cache-dir ./inference

ENV WORDWAY_INFERENCE_HOST=0.0.0.0
ENV WORDWAY_INFERENCE_PORT=8090
ENV WORDWAY_MODEL_VERSION=gemma4-cloud-v1

EXPOSE 8090

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8090/healthz')"

CMD ["python", "-m", "wordway_inference"]
