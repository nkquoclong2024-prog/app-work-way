import { request as httpRequest } from "node:http";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { createContractValidator } from "@wordway/contracts";
import { createStaticStaffBearerVerifier } from "@wordway/server-auth";
import {
  CloudInferenceError,
  CloudService,
  createCloudHttpServer,
  createDeterministicBackend,
  createHmacAttestationVerifier,
  createHttpWorkerBackend,
  formatNativeLevel,
  parseCloudEnv,
  signTestAttestationToken,
} from "../src/index.js";
import type {
  AdminMetricsResponse,
  AdminRuntimeConfigResponse,
  CloudConfigResponse,
  CloudErrorResponse,
  CloudInferenceBackend,
} from "../src/index.js";

const ATTEST_SECRET = "unit-test-attest-secret";
const DEVICE_A = "11111111-1111-4111-8111-111111111111";
const DEVICE_B = "22222222-2222-4222-8222-222222222222";
const ADMIN_TOKEN = "sso-admin-secret";
const MOD_TOKEN = "sso-mod-secret";

function deviceHeaders(
  deviceId = DEVICE_A,
  appVersion = "1.0.0",
  idempotencyKey?: string,
): Record<string, string> {
  const headers: Record<string, string> = {
    "x-device-id": deviceId,
    "x-app-version": appVersion,
    "x-app-attestation": signTestAttestationToken(deviceId, ATTEST_SECRET),
  };
  if (idempotencyKey) {
    headers["idempotency-key"] = idempotencyKey;
  }
  return headers;
}

describe("@wordway/cloud stateless /api/cloud/v1 HTTP server", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  async function startTestServer(service: CloudService): Promise<string> {
    const server = createCloudHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () => new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    return `http://127.0.0.1:${addr.port}`;
  }

  function makeService(now = new Date("2026-12-05T08:00:00Z")): CloudService {
    return new CloudService({
      attestationVerifier: createHmacAttestationVerifier(ATTEST_SECRET),
      adminAuthVerifier: createStaticStaffBearerVerifier({
        [ADMIN_TOKEN]: { subject: "admin@wordway.app", role: "ADMIN" },
        [MOD_TOKEN]: { subject: "mod@wordway.app", role: "MODERATOR" },
      }),
      clock: () => now,
    });
  }

  it("rejects missing attestation (401), tampered attestation (403), and outdated app version (426)", async () => {
    const baseUrl = await startTestServer(makeService());

    const noHeaders = await fetch(`${baseUrl}/api/cloud/v1/config`);
    expect(noHeaders.status).toBe(401);

    const badAttest = await fetch(`${baseUrl}/api/cloud/v1/config`, {
      headers: {
        "x-device-id": DEVICE_A,
        "x-app-version": "1.0.0",
        "x-app-attestation": "ww-attest.tampered-invalid-signature",
      },
    });
    expect(badAttest.status).toBe(403);
    const badBody = (await badAttest.json()) as CloudErrorResponse;
    expect(badBody.code).toBe("ATTESTATION_INVALID");

    const oldApp = await fetch(`${baseUrl}/api/cloud/v1/config`, {
      headers: deviceHeaders(DEVICE_A, "0.9.0"),
    });
    expect(oldApp.status).toBe(426);
    const oldBody = (await oldApp.json()) as CloudErrorResponse;
    expect(oldBody.code).toBe("API_VERSION_UNSUPPORTED");
    expect(oldBody.min_supported_app_version).toBe("1.0.0");

    const ok = await fetch(`${baseUrl}/api/cloud/v1/config`, {
      headers: deviceHeaders(DEVICE_A, "1.0.0"),
    });
    expect(ok.status).toBe(200);
    const cfg = (await ok.json()) as CloudConfigResponse;
    expect(cfg.daily_quota.asks_limit).toBe(50);
    expect(cfg.daily_quota.first_day_bonus_asks).toBe(20);
  });

  it("streams contract-valid SSE for multipart Ask across all 5 target languages, deduplicates by Idempotency-Key, and purges media buffers", async () => {
    const validator = createContractValidator();
    const service = makeService();
    const baseUrl = await startTestServer(service);

    // Prove media buffer is zeroed in RAM immediately after service.handleAsk (F-41 / ADR-0003).
    const secretPhoto = Buffer.from("SENSITIVE-LEARNER-JPEG-BYTES-1234567890", "utf8");
    const directRes = await service.handleAsk(
      {
        deviceId: DEVICE_B,
        appVersion: "1.0.0",
        attestation: signTestAttestationToken(DEVICE_B, ATTEST_SECRET),
        idempotencyKey: "idem-zero-retention-001",
      },
      {
        askId: "ask-zero-001",
        nativeLanguage: "vi",
        targetLanguage: "ja",
        level: "A2",
        questionText: "Trà tiếng Nhật là gì?",
        batterySaver: false,
        photoBuffer: secretPhoto,
      },
      secretPhoto.byteLength,
    );
    expect(directRes.statusCode).toBe(200);
    expect(secretPhoto.every((b) => b === 0)).toBe(true);

    // Multipart HTTP SSE test across en/ja/ko/zh/fr.
    for (const lang of ["en", "ja", "ko", "zh", "fr"] as const) {
      const form = new FormData();
      form.append("ask_id", `ask-http-${lang}`);
      form.append("native_language", "vi");
      form.append("target_language", lang);
      form.append("level", "A2");
      form.append("question_text", "Cái này gọi là gì?");
      form.append("photo", new Blob([new Uint8Array([1, 2, 3, 4])], { type: "image/webp" }), "photo.webp");

      const res = await fetch(`${baseUrl}/api/cloud/v1/asks`, {
        method: "POST",
        headers: deviceHeaders(DEVICE_A, "1.0.0", `idem-ask-${lang}-001`),
        body: form,
      });
      expect(res.status).toBe(200);
      expect(res.headers.get("content-type")).toContain("text/event-stream");
      const rawSse = await res.text();
      expect(rawSse).toContain("event: response_segment");
      expect(rawSse).toContain("event: response_complete");
      expect(rawSse).toContain("event: card_candidates");

      const completeLine = rawSse
        .split("\n\n")
        .find((block) => block.startsWith("event: response_complete"));
      expect(completeLine).toBeDefined();
      const jsonStr = completeLine?.split("data: ")[1] ?? "";
      const parsedResponse = validator.parseResponse(JSON.parse(jsonStr));
      expect(parsedResponse.target_language).toBe(lang);
      expect(parsedResponse.processing_mode).toBe("CLOUD");
    }

    // Replaying identical Idempotency-Key does not double-charge quota.
    const cfgBefore = (await (
      await fetch(`${baseUrl}/api/cloud/v1/config`, { headers: deviceHeaders(DEVICE_A) })
    ).json()) as CloudConfigResponse;
    expect(cfgBefore.daily_quota.asks_remaining).toBe(45);

    const replayForm = new FormData();
    replayForm.append("ask_id", "ask-http-en");
    replayForm.append("native_language", "vi");
    replayForm.append("target_language", "en");
    replayForm.append("level", "A2");
    replayForm.append("question_text", "Cái này gọi là gì?");
    const replayRes = await fetch(`${baseUrl}/api/cloud/v1/asks`, {
      method: "POST",
      headers: deviceHeaders(DEVICE_A, "1.0.0", "idem-ask-en-001"),
      body: replayForm,
    });
    expect(replayRes.status).toBe(200);

    const cfgAfter = (await (
      await fetch(`${baseUrl}/api/cloud/v1/config`, { headers: deviceHeaders(DEVICE_A) })
    ).json()) as CloudConfigResponse;
    expect(cfgAfter.daily_quota.asks_remaining).toBe(45);
  });

  it("enforces policy rejection (422), cancel media_purged (EC-27), English-only PAM (F-65), feedback consent (F-15), and Admin ops/metrics (F-42)", async () => {
    const service = makeService();
    const baseUrl = await startTestServer(service);

    // EC-26: Policy violation -> 422.
    const policyRes = await fetch(`${baseUrl}/api/cloud/v1/asks`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-policy-001"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        ask_id: "ask-policy-1",
        native_language: "vi",
        target_language: "en",
        level: "A2",
        question_text: "Show me [policy-violation] content",
      }),
    });
    expect(policyRes.status).toBe(422);
    expect(((await policyRes.json()) as CloudErrorResponse).code).toBe("POLICY_VIOLATION");

    // EC-27: DELETE /asks/{askId} confirms media_purged = true.
    const cancelRes = await fetch(`${baseUrl}/api/cloud/v1/asks/ask-in-flight-99`, {
      method: "DELETE",
      headers: deviceHeaders(DEVICE_A, "1.0.0", "idem-cancel-001"),
    });
    expect(cancelRes.status).toBe(200);
    const cancelJson = (await cancelRes.json()) as { media_purged: boolean; ask_id: string };
    expect(cancelJson.media_purged).toBe(true);
    expect(cancelJson.ask_id).toBe("ask-in-flight-99");

    // F-65 / EC-35: PAM accepts English, rejects Japanese with 422 LANGUAGE_NOT_CALIBRATED.
    const pamEn = await fetch(`${baseUrl}/api/cloud/v1/pronunciation-assessments`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-pam-en-001"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        reference_term: "cup",
        target_language: "en",
        native_language: "vi",
        audio_b64: Buffer.from("0123456789abcdef0123456789abcdef").toString("base64"),
      }),
    });
    expect(pamEn.status).toBe(200);

    const pamJa = await fetch(`${baseUrl}/api/cloud/v1/pronunciation-assessments`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-pam-ja-001"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        reference_term: "お茶",
        target_language: "ja",
        native_language: "vi",
        audio_b64: Buffer.from("0123456789abcdef0123456789abcdef").toString("base64"),
      }),
    });
    expect(pamJa.status).toBe(422);
    expect(((await pamJa.json()) as CloudErrorResponse).code).toBe("LANGUAGE_NOT_CALIBRATED");

    // F-15 / F-41: Feedback strips optional_comment unless include_content_consent is true.
    const fbNoConsent = await fetch(`${baseUrl}/api/cloud/v1/feedback`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-fb-001"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        feedback_type: "RESPONSE_REPORT",
        helpful: false,
        reason_code: "WRONG_SENSE",
        model_version: "gemma4-cloud-1.0.0",
        target_language: "en",
        processing_mode: "CLOUD",
        include_content_consent: false,
        optional_comment: "Private learner text that must NOT be stored without consent",
      }),
    });
    expect(fbNoConsent.status).toBe(202);
    expect(service.getStoredFeedbackSnapshot()[0]?.optionalComment).toBeNull();

    // F-42: Admin config & anonymous metrics enforce ADMIN role (MODERATOR rejected 403).
    const modForbidden = await fetch(`${baseUrl}/api/cloud/v1/admin/metrics?from_date=2026-12-01&to_date=2026-12-10`, {
      headers: { authorization: `Bearer ${MOD_TOKEN}` },
    });
    expect(modForbidden.status).toBe(403);

    const updatedConfigPayload = {
      ...service.getCurrentRuntimeConfig().config,
      default_daily_asks: 1,
      first_day_bonus_asks: 0,
      min_app_version: "1.1.0",
    };
    const adminUpdate = await fetch(`${baseUrl}/api/cloud/v1/admin/config`, {
      method: "PUT",
      headers: {
        authorization: `Bearer ${ADMIN_TOKEN}`,
        "idempotency-key": "idem-admin-cfg-001",
        "content-type": "application/json",
      },
      body: JSON.stringify(updatedConfigPayload),
    });
    expect(adminUpdate.status).toBe(200);
    const updatedResp = (await adminUpdate.json()) as AdminRuntimeConfigResponse;
    expect(updatedResp.config.min_app_version).toBe("1.1.0");

    // Newly raised min_app_version immediately blocks 1.0.0 with 426, while 1.1.0 enforces quota=1 (429 on 2nd).
    const blocked100 = await fetch(`${baseUrl}/api/cloud/v1/config`, {
      headers: deviceHeaders(DEVICE_B, "1.0.0"),
    });
    expect(blocked100.status).toBe(426);

    const ask1 = await fetch(`${baseUrl}/api/cloud/v1/asks`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_B, "1.1.0", "idem-quota-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        ask_id: "ask-q-1",
        native_language: "vi",
        target_language: "en",
        level: "A1",
        question_text: "First ask",
      }),
    });
    expect(ask1.status).toBe(200);

    const ask2 = await fetch(`${baseUrl}/api/cloud/v1/asks`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_B, "1.1.0", "idem-quota-2"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        ask_id: "ask-q-2",
        native_language: "vi",
        target_language: "en",
        level: "A1",
        question_text: "Second ask exceeding quota",
      }),
    });
    expect(ask2.status).toBe(429);

    const metricsRes = await fetch(
      `${baseUrl}/api/cloud/v1/admin/metrics?from_date=2026-12-01&to_date=2026-12-10`,
      { headers: { authorization: `Bearer ${ADMIN_TOKEN}` } },
    );
    expect(metricsRes.status).toBe(200);
    const metrics = (await metricsRes.json()) as AdminMetricsResponse;
    expect(metrics.buckets.length).toBeGreaterThan(0);
    // Verify strictly anonymous buckets contain zero question_text or media fields.
    expect(JSON.stringify(metrics)).not.toContain("First ask");
  });

  it("fails closed when CloudService omits attestationVerifier or adminAuthVerifier (no hardcoded dev secrets)", async () => {
    const baseUrl = await startTestServer(new CloudService());

    const devAttestRes = await fetch(`${baseUrl}/api/cloud/v1/config`, {
      headers: {
        "x-device-id": DEVICE_A,
        "x-app-version": "1.0.0",
        "x-app-attestation": signTestAttestationToken(DEVICE_A, "wordway-dev-attestation-secret"),
      },
    });
    expect(devAttestRes.status).toBe(403);
    expect(((await devAttestRes.json()) as CloudErrorResponse).code).toBe("ATTESTATION_INVALID");

    const devAdminRes = await fetch(
      `${baseUrl}/api/cloud/v1/admin/metrics?from_date=2026-12-01&to_date=2026-12-10`,
      { headers: { authorization: "Bearer admin-dev-token" } },
    );
    expect(devAdminRes.status).toBe(401);
  });

  it("enforces bounded AbortSignal timeout combined with caller signal in createHttpWorkerBackend and purges media buffers", async () => {
    const seenSignals: Array<AbortSignal | null | undefined> = [];
    const hangingFetch: typeof fetch = (_input, init) => {
      seenSignals.push(init?.signal);
      return new Promise((_resolve, reject) => {
        init?.signal?.addEventListener("abort", () => {
          reject(init.signal?.reason ?? new Error("aborted"));
        });
      });
    };

    const backend = createHttpWorkerBackend("http://worker.internal:8090", undefined, {
      timeoutMs: 30,
      fetchImpl: hangingFetch,
    });

    const photo = Buffer.from("SECRET-PHOTO-BYTES");
    await expect(
      backend.runAsk({
        askId: "ask-timeout-1",
        nativeLanguage: "vi",
        targetLanguage: "en",
        level: "A2",
        questionText: "What is this?",
        batterySaver: false,
        photoBuffer: photo,
      }),
    ).rejects.toThrow();
    expect(seenSignals[0]).toBeInstanceOf(AbortSignal);
    expect(photo.every((b) => b === 0)).toBe(true);

    // Caller AbortController aborts immediately even with a long timeoutMs.
    const slowTimeoutBackend = createHttpWorkerBackend("http://worker.internal:8090", undefined, {
      timeoutMs: 10_000,
      fetchImpl: hangingFetch,
    });
    const callerAbort = new AbortController();
    const audio = Buffer.from("SECRET-AUDIO-BYTES-0123456789");
    const pamPromise = slowTimeoutBackend.runPronunciationAssessment({
      referenceTerm: "cup",
      targetLanguage: "en",
      nativeLanguage: "vi",
      audioBuffer: audio,
      signal: callerAbort.signal,
    });
    callerAbort.abort(new Error("client cancelled"));
    await expect(pamPromise).rejects.toThrow();
    expect(seenSignals[1]).toBeInstanceOf(AbortSignal);
    expect(seenSignals[1]?.aborted).toBe(true);
    expect(audio.every((b) => b === 0)).toBe(true);
  });

  it("validates /feedback and /admin/config against canonical contract shapes and persists Idempotency-Key deduplication", async () => {
    let nowMs = Date.parse("2026-12-05T08:00:00Z");
    const service = new CloudService({
      attestationVerifier: createHmacAttestationVerifier(ATTEST_SECRET),
      adminAuthVerifier: createStaticStaffBearerVerifier({
        [ADMIN_TOKEN]: { subject: "admin@wordway.app", role: "ADMIN" },
      }),
      clock: () => new Date(nowMs),
    });
    const baseUrl = await startTestServer(service);

    // Invalid feedback payloads -> 400 BAD_REQUEST.
    const invalidFeedbackPayloads = [
      {
        feedback_type: "UNKNOWN_TYPE",
        model_version: "gemma4-cloud-1.0.0",
        target_language: "en",
        processing_mode: "CLOUD",
        include_content_consent: false,
      },
      {
        feedback_type: "RESPONSE_HELPFUL",
        model_version: "gemma4-cloud-1.0.0",
        target_language: "vi",
        processing_mode: "CLOUD",
        include_content_consent: false,
      },
      {
        feedback_type: "RESPONSE_HELPFUL",
        model_version: "gemma4-cloud-1.0.0",
        target_language: "en",
        processing_mode: "INVALID_MODE",
        include_content_consent: false,
      },
      {
        feedback_type: "RESPONSE_HELPFUL",
        model_version: "gemma4-cloud-1.0.0",
        target_language: "en",
        processing_mode: "CLOUD",
        include_content_consent: true,
        optional_comment: "a".repeat(501),
      },
      {
        feedback_type: "RESPONSE_HELPFUL",
        model_version: "gemma4-cloud-1.0.0",
        target_language: "en",
        processing_mode: "CLOUD",
        include_content_consent: false,
        extra_unexpected_field: "nope",
      },
    ];
    for (let i = 0; i < invalidFeedbackPayloads.length; i += 1) {
      const res = await fetch(`${baseUrl}/api/cloud/v1/feedback`, {
        method: "POST",
        headers: {
          ...deviceHeaders(DEVICE_A, "1.0.0", `idem-bad-fb-${i}`),
          "content-type": "application/json",
        },
        body: JSON.stringify(invalidFeedbackPayloads[i]),
      });
      expect(res.status, `Expected 400 for invalid feedback #${i}`).toBe(400);
    }

    // Valid feedback with Idempotency-Key deduplicates retries without creating duplicate rows.
    const validFeedback = {
      feedback_type: "RESPONSE_HELPFUL",
      helpful: true,
      model_version: "gemma4-cloud-1.0.0",
      target_language: "en",
      processing_mode: "CLOUD",
      include_content_consent: false,
    };
    const fb1 = await fetch(`${baseUrl}/api/cloud/v1/feedback`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-valid-fb-001"),
        "content-type": "application/json",
      },
      body: JSON.stringify(validFeedback),
    });
    expect(fb1.status).toBe(202);
    const fb1Body = (await fb1.json()) as { feedback_id: string; accepted: boolean };

    const fb2 = await fetch(`${baseUrl}/api/cloud/v1/feedback`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-valid-fb-001"),
        "content-type": "application/json",
      },
      body: JSON.stringify(validFeedback),
    });
    expect(fb2.status).toBe(202);
    const fb2Body = (await fb2.json()) as { feedback_id: string; accepted: boolean };
    expect(fb2Body.feedback_id).toBe(fb1Body.feedback_id);
    expect(service.getStoredFeedbackSnapshot()).toHaveLength(1);

    // Invalid /admin/config payloads -> 400 BAD_REQUEST.
    const baseCfg = service.getCurrentRuntimeConfig().config;
    const invalidConfigs = [
      { ...baseCfg, default_daily_asks: 1.5 },
      {
        ...baseCfg,
        device_tier_thresholds: {
          ...baseCfg.device_tier_thresholds,
          android: { tier_a_min_ram_gb: 0, tier_b_min_ram_gb: 6, min_free_storage_mb: 4096 },
        },
      },
      {
        ...baseCfg,
        device_tier_thresholds: {
          ...baseCfg.device_tier_thresholds,
          ios: { tier_a_min_ram_gb: 8, tier_b_min_ram_gb: 6, min_free_storage_mb: 256 },
        },
      },
      {
        ...baseCfg,
        model_packs: [
          {
            id: "bad-pack",
            tier: "UNKNOWN_TIER",
            target_language: null,
            version: "1.0.0",
            size_bytes: 1000,
            checksum_sha256: "a".repeat(64),
            download_url: "https://cdn.wordway.app/pack.litertlm",
          },
        ],
      },
      {
        ...baseCfg,
        model_packs: [
          {
            id: "bad-hash",
            tier: "CORE_OFFLINE",
            target_language: null,
            version: "1.0.0",
            size_bytes: 1000,
            checksum_sha256: "not-a-sha256",
            download_url: "https://cdn.wordway.app/pack.litertlm",
          },
        ],
      },
      {
        ...baseCfg,
        model_packs: [
          {
            id: "bad-url",
            tier: "CORE_OFFLINE",
            target_language: null,
            version: "1.0.0",
            size_bytes: 1000,
            checksum_sha256: "a".repeat(64),
            download_url: "javascript:alert(1)",
          },
        ],
      },
      { ...baseCfg, unexpected_field: true },
    ];
    for (let i = 0; i < invalidConfigs.length; i += 1) {
      const res = await fetch(`${baseUrl}/api/cloud/v1/admin/config`, {
        method: "PUT",
        headers: {
          authorization: `Bearer ${ADMIN_TOKEN}`,
          "idempotency-key": `idem-bad-cfg-${i}`,
          "content-type": "application/json",
        },
        body: JSON.stringify(invalidConfigs[i]),
      });
      expect(res.status, `Expected 400 for invalid config #${i}`).toBe(400);
    }

    // Valid PUT /admin/config deduplicates retries by Idempotency-Key (preserves original updated_at_utc & config).
    const cfg1Res = await fetch(`${baseUrl}/api/cloud/v1/admin/config`, {
      method: "PUT",
      headers: {
        authorization: `Bearer ${ADMIN_TOKEN}`,
        "idempotency-key": "idem-cfg-dedup-001",
        "content-type": "application/json",
      },
      body: JSON.stringify({ ...baseCfg, default_daily_asks: 55 }),
    });
    expect(cfg1Res.status).toBe(200);
    const cfg1 = (await cfg1Res.json()) as AdminRuntimeConfigResponse;

    nowMs += 60_000;
    const cfg2Res = await fetch(`${baseUrl}/api/cloud/v1/admin/config`, {
      method: "PUT",
      headers: {
        authorization: `Bearer ${ADMIN_TOKEN}`,
        "idempotency-key": "idem-cfg-dedup-001",
        "content-type": "application/json",
      },
      body: JSON.stringify({ ...baseCfg, default_daily_asks: 99 }),
    });
    expect(cfg2Res.status).toBe(200);
    const cfg2 = (await cfg2Res.json()) as AdminRuntimeConfigResponse;
    expect(cfg2.updated_at_utc).toBe(cfg1.updated_at_utc);
    expect(cfg2.config.default_daily_asks).toBe(55);
    expect(service.getCurrentRuntimeConfig().config.default_daily_asks).toBe(55);
  });

  it("enforces device ownership on DELETE /asks/{askId}, aborts SSE inference on client disconnect, and validates attestation/rate-limits before reading media bodies", async () => {
    const defaultBackend = createDeterministicBackend();
    let resolveStarted!: () => void;
    let resolveAborted!: () => void;
    let askStartedPromise = new Promise<void>((r) => {
      resolveStarted = r;
    });
    let askAbortedPromise = new Promise<void>((r) => {
      resolveAborted = r;
    });
    let abortedCount = 0;

    const slowBackend: CloudInferenceBackend = {
      runAsk(input) {
        return new Promise((resolve, reject) => {
          resolveStarted();
          const onAbort = (): void => {
            abortedCount += 1;
            resolveAborted();
            reject(new CloudInferenceError(499, "SERVICE_UNAVAILABLE", "Ask cancelled"));
          };
          if (input.signal?.aborted) {
            onAbort();
            return;
          }
          input.signal?.addEventListener("abort", onAbort, { once: true });
          setTimeout(() => {
            input.signal?.removeEventListener("abort", onAbort);
            void defaultBackend.runAsk(input).then(resolve, reject);
          }, 5_000);
        });
      },
      runPronunciationAssessment(input) {
        return defaultBackend.runPronunciationAssessment(input);
      },
      runSpeechTranscribe(input) {
        return defaultBackend.runSpeechTranscribe(input);
      },
      runSpeechSynthesize(input) {
        return defaultBackend.runSpeechSynthesize(input);
      },
    };

    const service = new CloudService({
      attestationVerifier: createHmacAttestationVerifier(ATTEST_SECRET),
      adminAuthVerifier: createStaticStaffBearerVerifier({
        [ADMIN_TOKEN]: { subject: "admin@wordway.app", role: "ADMIN" },
      }),
      backend: slowBackend,
      clock: () => new Date("2026-12-05T08:00:00Z"),
    });
    const baseUrl = await startTestServer(service);
    const port = Number(new URL(baseUrl).port);

    // 1. Cross-device DELETE /asks/{askId} returns 404 and does NOT abort Device A's in-flight Ask.
    const askId = "55555555-5555-4555-8555-555555555555";
    const askReqPromise = fetch(`${baseUrl}/api/cloud/v1/asks`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-cross-cancel-001"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        ask_id: askId,
        native_language: "vi",
        target_language: "en",
        level: "A2",
        question_text: "Cái này là gì?",
      }),
    });
    await askStartedPromise;

    const crossDeviceCancel = await fetch(`${baseUrl}/api/cloud/v1/asks/${askId}`, {
      method: "DELETE",
      headers: deviceHeaders(DEVICE_B, "1.0.0", "idem-cross-cancel-b"),
    });
    expect(crossDeviceCancel.status).toBe(404);
    expect(abortedCount).toBe(0);

    // Owner Device A cancels its own in-flight Ask -> 200 cancelled=true and aborts backend signal.
    const ownerCancel = await fetch(`${baseUrl}/api/cloud/v1/asks/${askId}`, {
      method: "DELETE",
      headers: deviceHeaders(DEVICE_A, "1.0.0", "idem-cross-cancel-a"),
    });
    expect(ownerCancel.status).toBe(200);
    const ownerCancelBody = (await ownerCancel.json()) as {
      cancelled: boolean;
      media_purged: boolean;
    };
    expect(ownerCancelBody.cancelled).toBe(true);
    expect(ownerCancelBody.media_purged).toBe(true);
    await askAbortedPromise;
    expect(abortedCount).toBe(1);
    const cancelledAskResp = await askReqPromise;
    expect(cancelledAskResp.status).toBe(499);

    // 2. Client disconnect during SSE POST /asks aborts backend GPU inference via res.once("close") and refunds quota.
    askStartedPromise = new Promise<void>((r) => {
      resolveStarted = r;
    });
    askAbortedPromise = new Promise<void>((r) => {
      resolveAborted = r;
    });
    const clientAbort = new AbortController();
    const disconnectedFetch = fetch(`${baseUrl}/api/cloud/v1/asks`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-sse-disconnect-001"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        ask_id: "66666666-6666-4666-8666-666666666666",
        native_language: "vi",
        target_language: "en",
        level: "A2",
        question_text: "Disconnect test",
      }),
      signal: clientAbort.signal,
    }).catch(() => null);

    await askStartedPromise;
    clientAbort.abort();
    await askAbortedPromise;
    await disconnectedFetch;
    expect(abortedCount).toBe(2);

    // Quota was refunded on both cancellations (full 50/50 remains).
    const cfgAfterCancels = (await (
      await fetch(`${baseUrl}/api/cloud/v1/config`, { headers: deviceHeaders(DEVICE_A) })
    ).json()) as CloudConfigResponse;
    expect(cfgAfterCancels.daily_quota.asks_remaining).toBe(50);

    // 3. Pre-body attestation check: unattested POST /asks and /pronunciation-assessments reject
    // with 401 IMMEDIATELY before the client finishes sending the multipart body stream.
    for (const route of ["/api/cloud/v1/asks", "/api/cloud/v1/pronunciation-assessments"]) {
      const status = await new Promise<number>((resolve, reject) => {
        const req = httpRequest(
          {
            host: "127.0.0.1",
            port,
            method: "POST",
            path: route,
            headers: {
              "content-type": "multipart/form-data; boundary=---test",
              "transfer-encoding": "chunked",
            },
          },
          (res) => {
            res.resume();
            resolve(res.statusCode ?? 0);
            req.destroy();
          },
        );
        req.on("error", (err) => {
          if ((err as NodeJS.ErrnoException).code !== "ECONNRESET") {
            reject(err);
          }
        });
        req.flushHeaders();
      });
      expect(status, `Expected immediate pre-body 401 on ${route}`).toBe(401);
    }
  });

  it("aborts overflowing body streams with 413 on ALL routes, maps malformed multipart to 400, and gates X-Forwarded-For behind trustProxy", async () => {
    const service = new CloudService({
      attestationVerifier: createHmacAttestationVerifier(ATTEST_SECRET),
      adminAuthVerifier: createStaticStaffBearerVerifier({
        [ADMIN_TOKEN]: { subject: "admin@wordway.app", role: "ADMIN" },
      }),
      initialConfig: {
        ...makeService().getCurrentRuntimeConfig().config,
        max_request_bytes: 2048,
      },
      rateLimits: {
        perIpLimit: 2,
        perDeviceLimit: 10,
        windowMs: 60_000,
      },
      clock: () => new Date("2026-12-05T08:00:00Z"),
    });

    // Default server (trustProxy = false) ignores spoofed X-Forwarded-For headers!
    const untrustedBaseUrl = await startTestServer(service);
    expect(
      (
        await fetch(`${untrustedBaseUrl}/api/cloud/v1/config`, {
          headers: { ...deviceHeaders(DEVICE_A), "x-forwarded-for": "198.51.100.1" },
        })
      ).status,
    ).toBe(200);
    expect(
      (
        await fetch(`${untrustedBaseUrl}/api/cloud/v1/config`, {
          headers: { ...deviceHeaders(DEVICE_A), "x-forwarded-for": "198.51.100.2" },
        })
      ).status,
    ).toBe(200);
    // 3rd request rotates X-Forwarded-For, yet still hits 429 on real 127.0.0.1 socket address!
    const spoofedThird = await fetch(`${untrustedBaseUrl}/api/cloud/v1/config`, {
      headers: { ...deviceHeaders(DEVICE_A), "x-forwarded-for": "198.51.100.3" },
    });
    expect(spoofedThird.status).toBe(429);

    // Trusted proxy server honors rightmost trusted hop and ignores spoofed leftmost entries.
    const trustedService = new CloudService({
      attestationVerifier: createHmacAttestationVerifier(ATTEST_SECRET),
      adminAuthVerifier: createStaticStaffBearerVerifier({
        [ADMIN_TOKEN]: { subject: "admin@wordway.app", role: "ADMIN" },
      }),
      initialConfig: {
        ...makeService().getCurrentRuntimeConfig().config,
        max_request_bytes: 2048,
      },
      rateLimits: {
        perIpLimit: 1,
        perDeviceLimit: 10,
        windowMs: 60_000,
      },
      clock: () => new Date("2026-12-05T08:00:00Z"),
    });
    const trustedServer = createCloudHttpServer(trustedService, { trustProxy: true, trustedProxyHops: 1 });
    await new Promise<void>((resolve) => trustedServer.listen(0, "127.0.0.1", resolve));
    const trustedAddr = trustedServer.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) =>
          trustedServer.close((e) => (e ? reject(e) : resolve())),
        ),
    });
    const trustedBaseUrl = `http://127.0.0.1:${trustedAddr.port}`;

    // Spoofing leftmost IP while proxy appends same real client IP 203.0.113.9 still hits per-IP limit=1!
    expect(
      (
        await fetch(`${trustedBaseUrl}/api/cloud/v1/config`, {
          headers: { ...deviceHeaders(DEVICE_A), "x-forwarded-for": "1.1.1.1, 203.0.113.9" },
        })
      ).status,
    ).toBe(200);
    expect(
      (
        await fetch(`${trustedBaseUrl}/api/cloud/v1/config`, {
          headers: { ...deviceHeaders(DEVICE_A), "x-forwarded-for": "2.2.2.2, 203.0.113.9" },
        })
      ).status,
    ).toBe(429);
    // Different rightmost proxy-appended IP 203.0.113.10 is allowed.
    expect(
      (
        await fetch(`${trustedBaseUrl}/api/cloud/v1/config`, {
          headers: { ...deviceHeaders(DEVICE_A), "x-forwarded-for": "203.0.113.10" },
        })
      ).status,
    ).toBe(200);

    // parseCloudEnv reads WORDWAY_TRUST_PROXY=true.
    expect(
      parseCloudEnv({
        WORDWAY_ATTESTATION_SECRET: ATTEST_SECRET,
        WORDWAY_ADMIN_SSO_TOKEN: ADMIN_TOKEN,
      }).trustProxy,
    ).toBe(false);
    expect(
      parseCloudEnv({
        WORDWAY_ATTESTATION_SECRET: ATTEST_SECRET,
        WORDWAY_ADMIN_SSO_TOKEN: ADMIN_TOKEN,
        WORDWAY_TRUST_PROXY: "true",
      }).trustProxy,
    ).toBe(true);

    // Body size limits (413) on ALL 4 body routes + malformed multipart -> 400.
    const bodyService = new CloudService({
      attestationVerifier: createHmacAttestationVerifier(ATTEST_SECRET),
      adminAuthVerifier: createStaticStaffBearerVerifier({
        [ADMIN_TOKEN]: { subject: "admin@wordway.app", role: "ADMIN" },
      }),
      initialConfig: {
        ...makeService().getCurrentRuntimeConfig().config,
        max_request_bytes: 2048,
      },
      clock: () => new Date("2026-12-05T08:00:00Z"),
    });
    const bodyUrl = await startTestServer(bodyService);

    // Oversized /asks (chunked stream) -> 413 PAYLOAD_TOO_LARGE
    const bigAskStream = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new TextEncoder().encode("x".repeat(4096)));
        controller.close();
      },
    });
    const bigAskRes = await fetch(`${bodyUrl}/api/cloud/v1/asks`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-big-ask-001"),
        "content-type": "application/json",
      },
      body: bigAskStream,
      duplex: "half",
    } as RequestInit);
    expect(bigAskRes.status).toBe(413);
    expect(((await bigAskRes.json()) as CloudErrorResponse).code).toBe("PAYLOAD_TOO_LARGE");

    // Oversized /pronunciation-assessments -> 413 PAYLOAD_TOO_LARGE
    const bigPamRes = await fetch(`${bodyUrl}/api/cloud/v1/pronunciation-assessments`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-big-pam-001"),
        "content-type": "application/json",
      },
      body: JSON.stringify({ pad: "z".repeat(4096) }),
    });
    expect(bigPamRes.status).toBe(413);

    // Oversized /feedback (> 64 KiB) -> 413 PAYLOAD_TOO_LARGE
    const bigFbRes = await fetch(`${bodyUrl}/api/cloud/v1/feedback`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-big-fb-001"),
        "content-type": "application/json",
      },
      body: JSON.stringify({ pad: "f".repeat(70 * 1024) }),
    });
    expect(bigFbRes.status).toBe(413);

    // Oversized /admin/config (> 256 KiB) -> 413 PAYLOAD_TOO_LARGE
    const bigCfgRes = await fetch(`${bodyUrl}/api/cloud/v1/admin/config`, {
      method: "PUT",
      headers: {
        authorization: `Bearer ${ADMIN_TOKEN}`,
        "idempotency-key": "idem-big-cfg-001",
        "content-type": "application/json",
      },
      body: JSON.stringify({ pad: "c".repeat(260 * 1024) }),
    });
    expect(bigCfgRes.status).toBe(413);

    // Malformed multipart/form-data (missing boundary) on /asks and /pronunciation-assessments -> 400 BAD_REQUEST (not 503).
    const malformedAsk = await fetch(`${bodyUrl}/api/cloud/v1/asks`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-malformed-mp-1"),
        "content-type": "multipart/form-data",
      },
      body: "not-a-valid-multipart-payload",
    });
    expect(malformedAsk.status).toBe(400);
    expect(((await malformedAsk.json()) as CloudErrorResponse).code).toBe("BAD_REQUEST");

    const malformedPam = await fetch(`${bodyUrl}/api/cloud/v1/pronunciation-assessments`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-malformed-mp-2"),
        "content-type": "multipart/form-data; boundary=broken",
      },
      body: "--wrong-boundary\r\n",
    });
    expect(malformedPam.status).toBe(400);
    expect(((await malformedPam.json()) as CloudErrorResponse).code).toBe("BAD_REQUEST");
  });

  it("omits removed scenario_id when forwarding asks to the inference worker and returns scenario-free deterministic copy (ADR-0013)", async () => {
    const deterministic = createDeterministicBackend();
    const deterministicOut = await deterministic.runAsk({
      askId: "ask-no-scenario-01",
      nativeLanguage: "vi",
      targetLanguage: "en",
      level: "A2",
      questionText: "Cái này là gì?",
      batterySaver: false,
    });
    const combinedCopy = [
      ...deterministicOut.response.segments.map((segment) => segment.text),
      deterministicOut.response.follow_up_suggestion ?? "",
    ]
      .join(" ")
      .toLowerCase();
    expect(combinedCopy).not.toContain("tình huống");
    expect(combinedCopy).not.toContain("hội thoại");

    const forwardedBodies: Array<Record<string, unknown>> = [];
    const workerBackend = createHttpWorkerBackend("http://worker.internal:8090", undefined, {
      fetchImpl: async (_input, init) => {
        forwardedBodies.push(JSON.parse(String(init?.body ?? "{}")) as Record<string, unknown>);
        return new Response(
          JSON.stringify({
            response: deterministicOut.response,
            card_candidates: deterministicOut.cardCandidates,
            estimated_cost_usd: 0.0018,
          }),
          { status: 200, headers: { "content-type": "application/json" } },
        );
      },
    });
    const service = new CloudService({
      attestationVerifier: createHmacAttestationVerifier(ATTEST_SECRET),
      adminAuthVerifier: createStaticStaffBearerVerifier({
        [ADMIN_TOKEN]: { subject: "admin@wordway.app", role: "ADMIN" },
      }),
      backend: workerBackend,
      clock: () => new Date("2026-12-05T08:00:00Z"),
    });
    const baseUrl = await startTestServer(service);

    const form = new FormData();
    form.append("ask_id", "ask-legacy-mp-01");
    form.append("native_language", "vi");
    form.append("target_language", "en");
    form.append("level", "A2");
    form.append("question_text", "Cái này là gì?");
    form.append("scenario_id", "cafe_order");
    const mpRes = await fetch(`${baseUrl}/api/cloud/v1/asks`, {
      method: "POST",
      headers: deviceHeaders(DEVICE_A, "1.0.0", "idem-no-scenario-mp-01"),
      body: form,
    });
    expect(mpRes.status).toBe(200);

    const jsonRes = await fetch(`${baseUrl}/api/cloud/v1/asks`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-no-scenario-json-01"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        ask_id: "ask-legacy-json-01",
        native_language: "vi",
        target_language: "en",
        level: "A2",
        question_text: "Cái này là gì?",
        scenario_id: "order_restaurant",
      }),
    });
    expect(jsonRes.status).toBe(200);

    expect(forwardedBodies).toHaveLength(2);
    for (const payload of forwardedBodies) {
      expect("scenario_id" in payload).toBe(false);
    }
  });

  it("formats native JLPT, TOPIK, HSK, and CEFR levels in deterministic Ask copy while keeping canonical difficulty (ADR-0014)", async () => {
    const deterministic = createDeterministicBackend();
    const cases = [
      { lang: "ja", level: "A1", expectedLabel: "JLPT N5" },
      { lang: "ja", level: "C1", expectedLabel: "JLPT N1" },
      { lang: "ko", level: "A1", expectedLabel: "TOPIK 1" },
      { lang: "ko", level: "C1", expectedLabel: "TOPIK 5–6" },
      { lang: "en", level: "A1", expectedLabel: "A1" },
      { lang: "fr", level: "B2", expectedLabel: "B2" },
      { lang: "zh", level: "A2", expectedLabel: "HSK 2" },
    ] as const;

    for (const entry of cases) {
      expect(formatNativeLevel(entry.lang, entry.level)).toBe(entry.expectedLabel);
      const out = await deterministic.runAsk({
        askId: `ask-scale-${entry.lang}-${entry.level}`,
        nativeLanguage: "vi",
        targetLanguage: entry.lang,
        level: entry.level,
        questionText: "Cái này là gì?",
        batterySaver: false,
      });
      expect(out.response.segments[0]?.text).toBe(
        `Ở trình độ ${entry.expectedLabel}, từ phù hợp nhất là`,
      );
      expect(out.cardCandidates[0]?.difficulty).toBe(entry.level);
    }
  });
});
