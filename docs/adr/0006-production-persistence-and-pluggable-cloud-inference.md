# Production Persistence, Object Storage, and Pluggable Cloud Inference

We back production server state with PostgreSQL (`@wordway/moments`), Redis (`@wordway/cloud` daily quotas, sliding-window rate limits, idempotency, and runtime config), and S3-compatible object storage (Cloudflare R2 in production, MinIO locally) with strict production fail-fast startup guards that restrict in-memory stores to tests. The internal Python worker (`wordway_inference`) runs as a FastAPI/Uvicorn ASGI service behind a pluggable `InferenceBackend` port supporting self-hosted `vllm` (GCP `asia-southeast1` L4 running Gemma 4 per `#5`), managed `openai_compat` and `gemini` multimodal APIs for low-cost Beta, and a test-only `fixture` backend rejected in production.

## Considered Options

- **Keep in-memory maps with optional persistence fallback in production**: Fast for prototyping, but loses Moments Accounts, symmetric Circle friendships, moderation audit trails, and Cloud Mode quota bounds across restarts or multi-instance deploys.
- **Hard-code self-hosted GPU inference (`vllm`) before Beta**: Matches long-term unit economics at 10k MAU (`#5`), but forces ~$225–$650/mo of idle warm-GPU floor during small Closed Beta cohorts when managed multimodal APIs cost pennies per learner.
- **Move VLM/PAM calls directly into TypeScript `@wordway/cloud`**: Avoids a Python hop for managed APIs, but forks the `ADR-0001` worker boundary and forces a rewrite when graduating to self-hosted `vllm` / `PAM` GPU containers.

## Consequences

- `@wordway/moments`, `@wordway/cloud`, and `wordway_inference` refuse to start when `NODE_ENV=production` or `WORDWAY_ENV=production` lacks durable store/storage configuration, real auth/attestation secrets, or a non-fixture inference backend with valid URL/API credentials.
- Switching between `vllm`, `openai_compat`, and `gemini` requires only environment configuration on `wordway_inference`; mobile clients, `@wordway/cloud`, and canonical `contracts/` (`Response`, `CardCandidate`, `PronunciationAssessment`) remain unchanged.
- `wordway_inference` stays on the internal network only (`ADR-0001`), enforces strict contract validation on every backend output, and wipes ephemeral RAM photo/audio buffers on both success and failure (`ADR-0003`).
