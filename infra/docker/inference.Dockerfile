# Stateless Python ASGI Inference Worker container (ADR-0001, ADR-0006).
# Zero learner media is persisted to disk; all media buffers are zeroed after each request.
FROM python:3.15-slim AS builder

WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1
ENV PYTHONUNBUFFERED=1

RUN python -m venv /app/.venv
ENV PATH="/app/.venv/bin:$PATH"

COPY inference/requirements.lock ./inference/requirements.lock
COPY inference/pyproject.toml ./inference/pyproject.toml
COPY inference/src ./inference/src

RUN pip install --no-cache-dir --requirement ./inference/requirements.lock \
  && pip install --no-cache-dir --no-deps ./inference

FROM python:3.15-slim AS runner

WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1
ENV PYTHONUNBUFFERED=1
ENV PATH="/app/.venv/bin:$PATH"

RUN groupadd --system --gid 1001 wordway \
  && useradd --system --uid 1001 --gid wordway --home-dir /home/wordway --create-home wordway

COPY --from=builder --chown=wordway:wordway /app/.venv /app/.venv
COPY --chown=wordway:wordway contracts ./contracts

ENV WORDWAY_INFERENCE_HOST=0.0.0.0
ENV WORDWAY_INFERENCE_PORT=8090
ENV WORDWAY_MODEL_VERSION=gemma4-cloud-v1

USER wordway

EXPOSE 8090

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD ["python", "-c", "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8090/healthz')"]

CMD ["python", "-m", "wordway_inference"]
