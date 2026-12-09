import { createServer, request as httpRequest } from "node:http";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { createStaticStaffBearerVerifier } from "@wordway/server-auth";
import {
  CloudInferenceError,
  CloudService,
  createCloudHttpServer,
  createDeterministicBackend,
  createHmacAttestationVerifier,
  createHttpWorkerBackend,
  InMemoryCloudStateStore,
  signTestAttestationToken,
} from "../src/index.js";
import type {
  AdminMetricsResponse,
  CloudConfigResponse,
  CloudErrorResponse,
  CloudInferenceBackend,
  CloudStateStore,
  SpeechTranscribeResponse,
} from "../src/index.js";

const ATTEST_SECRET = "speech-test-attest-secret";
const ADMIN_TOKEN = "speech-test-admin-token";
const DEVICE_A = "11111111-1111-4111-8111-111111111111";
const DEVICE_B = "22222222-2222-4222-8222-222222222222";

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

describe("@wordway/cloud /speech/transcribe & /speech/synthesize endpoints", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const server = openServers.pop();
      if (server) await server.close();
    }
  });

  async function startCloudServer(service: CloudService): Promise<string> {
    const server = createCloudHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((err) => (err ? reject(err) : resolve()))),
    });
    return `http://127.0.0.1:${addr.port}`;
  }

  function makeService(options?: {
    backend?: CloudInferenceBackend;
    stateStore?: CloudStateStore;
    defaultDailySpeech?: number;
    maxRequestBytes?: number;
  }): CloudService {
    const base = new CloudService().getCurrentRuntimeConfig().config;
    return new CloudService({
      attestationVerifier: createHmacAttestationVerifier(ATTEST_SECRET),
      adminAuthVerifier: createStaticStaffBearerVerifier({
        [ADMIN_TOKEN]: { subject: "admin@wordway.app", role: "ADMIN" },
      }),
      ...(options?.backend ? { backend: options.backend } : {}),
      ...(options?.stateStore ? { stateStore: options.stateStore } : {}),
      initialConfig: {
        ...base,
        default_daily_speech: options?.defaultDailySpeech ?? 60,
        max_request_bytes: options?.maxRequestBytes ?? base.max_request_bytes,
      },
      clock: () => new Date("2026-12-05T08:00:00Z"),
    });
  }

  it("rejects unattested /speech/transcribe and /speech/synthesize with 401 before reading body and enforces 413 max_request_bytes", async () => {
    const baseUrl = await startCloudServer(makeService({ maxRequestBytes: 2048 }));
    const port = Number(new URL(baseUrl).port);

    // Pre-body 401 before client finishes streaming request body.
    for (const route of ["/api/cloud/v1/speech/transcribe", "/api/cloud/v1/speech/synthesize"]) {
      const status = await new Promise<number>((resolve, reject) => {
        const req = httpRequest(
          {
            host: "127.0.0.1",
            port,
            method: "POST",
            path: route,
            headers: {
              "content-type": "application/json",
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

    // 413 PAYLOAD_TOO_LARGE on both speech endpoints when exceeding max_request_bytes.
    const bigAsr = await fetch(`${baseUrl}/api/cloud/v1/speech/transcribe`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-speech-big-asr-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        language: "vi",
        audio_b64: Buffer.from("x".repeat(4096)).toString("base64"),
      }),
    });
    expect(bigAsr.status).toBe(413);
    expect(((await bigAsr.json()) as CloudErrorResponse).code).toBe("PAYLOAD_TOO_LARGE");

    const bigTts = await fetch(`${baseUrl}/api/cloud/v1/speech/synthesize`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-speech-big-tts-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({ language: "vi", text: "z".repeat(4096) }),
    });
    expect(bigTts.status).toBe(413);
    expect(((await bigTts.json()) as CloudErrorResponse).code).toBe("PAYLOAD_TOO_LARGE");
  });

  it("handles multipart and JSON /speech/transcribe, binary audio/wav /speech/synthesize, idempotency replay, and RAM buffer zeroing", async () => {
    const service = makeService();
    const baseUrl = await startCloudServer(service);

    // Direct service call proves incoming audioBuffer is zeroed in RAM immediately (ADR-0003).
    const secretVoice = Buffer.from("SENSITIVE-SPOKEN-VIETNAMESE-AUDIO-123456", "utf8");
    const directRes = await service.handleSpeechTranscribe(
      {
        deviceId: DEVICE_B,
        appVersion: "1.0.0",
        attestation: signTestAttestationToken(DEVICE_B, ATTEST_SECRET),
        idempotencyKey: "idem-asr-wipe-001",
      },
      {
        audioBuffer: secretVoice,
        language: "vi",
        asrBackend: "parakeet_vi",
      },
      secretVoice.byteLength,
    );
    expect(directRes.statusCode).toBe(200);
    expect(secretVoice.every((byte) => byte === 0)).toBe(true);

    // Multipart /speech/transcribe
    const form = new FormData();
    form.append("language", "vi");
    form.append("asr_backend", "zipformer_vi");
    form.append(
      "audio",
      new Blob([new Uint8Array(64).fill(7)], { type: "audio/wav" }),
      "ask.wav",
    );
    const asrMpRes = await fetch(`${baseUrl}/api/cloud/v1/speech/transcribe`, {
      method: "POST",
      headers: deviceHeaders(DEVICE_A, "1.0.0", "idem-asr-mp-001"),
      body: form,
    });
    expect(asrMpRes.status).toBe(200);
    const asrMpBody = (await asrMpRes.json()) as SpeechTranscribeResponse;
    expect(asrMpBody.language).toBe("vi");
    expect(asrMpBody.backend_kind).toBe("zipformer_vi");
    expect(asrMpBody.text.length).toBeGreaterThan(0);
    expect(asrMpBody.duration_ms).toBeGreaterThan(0);

    // JSON /speech/transcribe with whisper_base on Japanese
    const asrJsonRes = await fetch(`${baseUrl}/api/cloud/v1/speech/transcribe`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-asr-json-001"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        audio_b64: Buffer.from("0123456789abcdef0123456789abcdef").toString("base64"),
        language: "ja",
        asr_backend: "whisper_base",
      }),
    });
    expect(asrJsonRes.status).toBe(200);
    const asrJsonBody = (await asrJsonRes.json()) as SpeechTranscribeResponse;
    expect(asrJsonBody.language).toBe("ja");
    expect(asrJsonBody.backend_kind).toBe("whisper_base");

    // /speech/synthesize returns valid RIFF/WAVE binary stream with no-store & model headers.
    const ttsRes = await fetch(`${baseUrl}/api/cloud/v1/speech/synthesize`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-tts-001"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        text: "Xin chào Wordway",
        language: "vi",
        speech_rate: 1.0,
        tts_backend: "supertonic3",
      }),
    });
    expect(ttsRes.status).toBe(200);
    expect(ttsRes.headers.get("content-type")).toBe("audio/wav");
    expect(ttsRes.headers.get("cache-control")).toBe("no-store");
    expect(ttsRes.headers.get("x-wordway-speech-backend")).toBe("supertonic3");
    expect(ttsRes.headers.get("x-wordway-speech-model")).toBeTruthy();

    const wavBytes = Buffer.from(await ttsRes.arrayBuffer());
    expect(wavBytes.byteLength).toBeGreaterThan(44);
    expect(wavBytes.subarray(0, 4).toString("ascii")).toBe("RIFF");
    expect(wavBytes.subarray(8, 12).toString("ascii")).toBe("WAVE");

    // Replaying identical Idempotency-Key returns identical WAV without double-charging quota.
    const cfgBeforeReplay = (await (
      await fetch(`${baseUrl}/api/cloud/v1/config`, { headers: deviceHeaders(DEVICE_A) })
    ).json()) as CloudConfigResponse;
    expect(cfgBeforeReplay.daily_quota.speech_limit).toBe(60);
    expect(cfgBeforeReplay.daily_quota.speech_remaining).toBe(57);

    const ttsReplay = await fetch(`${baseUrl}/api/cloud/v1/speech/synthesize`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-tts-001"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        text: "Xin chào Wordway",
        language: "vi",
        speech_rate: 1.0,
        tts_backend: "supertonic3",
      }),
    });
    expect(ttsReplay.status).toBe(200);
    const replayBytes = Buffer.from(await ttsReplay.arrayBuffer());
    expect(replayBytes.equals(wavBytes)).toBe(true);

    const cfgAfterReplay = (await (
      await fetch(`${baseUrl}/api/cloud/v1/config`, { headers: deviceHeaders(DEVICE_A) })
    ).json()) as CloudConfigResponse;
    expect(cfgAfterReplay.daily_quota.speech_remaining).toBe(57);

    // Admin metrics records /speech/transcribe and /speech/synthesize endpoints.
    const asrMetricsRes = await fetch(
      `${baseUrl}/api/cloud/v1/admin/metrics?from_date=2026-12-01&to_date=2026-12-10&endpoint=/speech/transcribe`,
      { headers: { authorization: `Bearer ${ADMIN_TOKEN}` } },
    );
    expect(asrMetricsRes.status).toBe(200);
    const asrMetrics = (await asrMetricsRes.json()) as AdminMetricsResponse;
    expect(asrMetrics.buckets.some((b) => b.endpoint === "/speech/transcribe")).toBe(true);

    const ttsMetricsRes = await fetch(
      `${baseUrl}/api/cloud/v1/admin/metrics?from_date=2026-12-01&to_date=2026-12-10&endpoint=/speech/synthesize`,
      { headers: { authorization: `Bearer ${ADMIN_TOKEN}` } },
    );
    expect(ttsMetricsRes.status).toBe(200);
    const ttsMetrics = (await ttsMetricsRes.json()) as AdminMetricsResponse;
    expect(ttsMetrics.buckets.some((b) => b.endpoint === "/speech/synthesize")).toBe(true);
  });

  it("enforces daily speech quota (429), refunds quota on worker 503 failure, and forwards cleanly over HTTP worker bridge", async () => {
    // 1. Failing worker refunds speech quota so subsequent request succeeds up to limit=1.
    const defaultBackend = createDeterministicBackend();
    let failNextTts = true;
    const flakyBackend: CloudInferenceBackend = {
      runAsk: (input) => defaultBackend.runAsk(input),
      runPronunciationAssessment: (input) => defaultBackend.runPronunciationAssessment(input),
      runSpeechTranscribe: (input) => defaultBackend.runSpeechTranscribe(input),
      async runSpeechSynthesize(input) {
        if (failNextTts) {
          failNextTts = false;
          throw new CloudInferenceError(503, "SERVICE_UNAVAILABLE", "Speech GPU overloaded", 10);
        }
        return defaultBackend.runSpeechSynthesize(input);
      },
    };

    const quotaUrl = await startCloudServer(
      makeService({ backend: flakyBackend, defaultDailySpeech: 1 }),
    );
    const failedTts = await fetch(`${quotaUrl}/api/cloud/v1/speech/synthesize`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-tts-fail-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({ text: "Xin chào", language: "vi" }),
    });
    expect(failedTts.status).toBe(503);

    // Quota was refunded -> next call succeeds (1/1 used).
    const okTts = await fetch(`${quotaUrl}/api/cloud/v1/speech/synthesize`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-tts-ok-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({ text: "Xin chào", language: "vi" }),
    });
    expect(okTts.status).toBe(200);

    // 2nd call hits 429 QUOTA_EXCEEDED with Retry-After header.
    const overQuota = await fetch(`${quotaUrl}/api/cloud/v1/speech/transcribe`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-asr-over-quota-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        audio_b64: Buffer.from("0123456789abcdef").toString("base64"),
        language: "vi",
      }),
    });
    expect(overQuota.status).toBe(429);
    expect(overQuota.headers.get("retry-after")).toBeTruthy();
    expect(((await overQuota.json()) as CloudErrorResponse).code).toBe("QUOTA_EXCEEDED");

    // 2. Live loopback HTTP worker bridge forwarding (200 + 422 JSON error propagation).
    const seenWorkerPaths: string[] = [];
    const wavStub = (
      await defaultBackend.runSpeechSynthesize({
        text: "hello",
        language: "en",
        speechRate: 1.0,
      })
    ).audioBuffer;
    const workerServer = createServer((req, res) => {
      const chunks: Buffer[] = [];
      req.on("data", (c: Buffer) => chunks.push(c));
      req.on("end", () => {
        seenWorkerPaths.push(req.url ?? "");
        const body = JSON.parse(Buffer.concat(chunks).toString("utf8")) as Record<string, unknown>;
        if (req.url === "/internal/v1/speech/transcribe") {
          if (body["asr_backend"] === "parakeet_vi" && body["language"] !== "vi") {
            res.writeHead(422, { "content-type": "application/json" });
            res.end(
              JSON.stringify({
                code: "LANGUAGE_NOT_CALIBRATED",
                message: "parakeet_vi supports Vietnamese only",
              }),
            );
            return;
          }
          res.writeHead(200, { "content-type": "application/json" });
          res.end(
            JSON.stringify({
              text: "Xin chào từ Python worker",
              language: body["language"],
              backend_kind: "parakeet_vi",
              model_version: "parakeet-ctc-0.6b-vi-v1",
              duration_ms: 512,
            }),
          );
          return;
        }
        if (req.url === "/internal/v1/speech/synthesize") {
          res.writeHead(200, { "content-type": "application/json" });
          res.end(
            JSON.stringify({
              audio_b64: wavStub.toString("base64"),
              content_type: "audio/wav",
              sample_rate_hz: 16000,
              backend_kind: "supertonic3",
              model_version: "supertonic-3-multilang-v1",
            }),
          );
          return;
        }
        res.writeHead(404);
        res.end();
      });
    });
    await new Promise<void>((resolve) => workerServer.listen(0, "127.0.0.1", resolve));
    const workerAddr = workerServer.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) =>
          workerServer.close((err) => (err ? reject(err) : resolve())),
        ),
    });

    const httpWorkerBackend = createHttpWorkerBackend(`http://127.0.0.1:${workerAddr.port}`);
    const bridgedUrl = await startCloudServer(makeService({ backend: httpWorkerBackend }));

    const liveAsr = await fetch(`${bridgedUrl}/api/cloud/v1/speech/transcribe`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-live-asr-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        audio_b64: Buffer.from("spoken-vi-bytes-123456").toString("base64"),
        language: "vi",
        asr_backend: "parakeet_vi",
      }),
    });
    expect(liveAsr.status).toBe(200);
    expect(((await liveAsr.json()) as SpeechTranscribeResponse).text).toBe(
      "Xin chào từ Python worker",
    );

    const liveAsr422 = await fetch(`${bridgedUrl}/api/cloud/v1/speech/transcribe`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-live-asr-422"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        audio_b64: Buffer.from("spoken-ja-bytes-123456").toString("base64"),
        language: "ja",
        asr_backend: "parakeet_vi",
      }),
    });
    expect(liveAsr422.status).toBe(422);
    expect(((await liveAsr422.json()) as CloudErrorResponse).code).toBe("LANGUAGE_NOT_CALIBRATED");

    const liveTts = await fetch(`${bridgedUrl}/api/cloud/v1/speech/synthesize`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-live-tts-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        text: "Hello from Python worker",
        language: "en",
        tts_backend: "supertonic3",
      }),
    });
    expect(liveTts.status).toBe(200);
    expect(liveTts.headers.get("x-wordway-speech-backend")).toBe("supertonic3");
    expect(liveTts.headers.get("x-wordway-speech-model")).toBe("supertonic-3-multilang-v1");
    expect(Buffer.from(await liveTts.arrayBuffer()).subarray(0, 4).toString("ascii")).toBe("RIFF");

    expect(seenWorkerPaths).toEqual([
      "/internal/v1/speech/transcribe",
      "/internal/v1/speech/transcribe",
      "/internal/v1/speech/synthesize",
    ]);
  });

  it("validates strict request schemas (400), rejects uncalibrated backend languages (422) with quota refund, and persists default_daily_speech via admin config", async () => {
    const service = makeService({ defaultDailySpeech: 2 });
    const baseUrl = await startCloudServer(service);

    // Extra field rejected with 400 BAD_REQUEST.
    const extraTts = await fetch(`${baseUrl}/api/cloud/v1/speech/synthesize`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-extra-tts-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({ text: "Xin chào", language: "vi", unknown_field: true }),
    });
    expect(extraTts.status).toBe(400);

    // Out-of-range speech_rate rejected with 400 BAD_REQUEST.
    const badRate = await fetch(`${baseUrl}/api/cloud/v1/speech/synthesize`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-bad-rate-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({ text: "Xin chào", language: "vi", speech_rate: 2.0 }),
    });
    expect(badRate.status).toBe(400);

    // vieneu_nano rejects ja with 422 LANGUAGE_NOT_CALIBRATED and refunds speech quota.
    const badLangTts = await fetch(`${baseUrl}/api/cloud/v1/speech/synthesize`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-vieneu-ja-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({ text: "こんにちは", language: "ja", tts_backend: "vieneu_nano" }),
    });
    expect(badLangTts.status).toBe(422);
    expect(((await badLangTts.json()) as CloudErrorResponse).code).toBe("LANGUAGE_NOT_CALIBRATED");

    // supertonic3 rejects zh with 422 LANGUAGE_NOT_CALIBRATED and refunds speech quota (ADR-0014).
    const badSupertonicZh = await fetch(`${baseUrl}/api/cloud/v1/speech/synthesize`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-supertonic-zh-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({ text: "你好", language: "zh", tts_backend: "supertonic3" }),
    });
    expect(badSupertonicZh.status).toBe(422);
    expect(((await badSupertonicZh.json()) as CloudErrorResponse).code).toBe(
      "LANGUAGE_NOT_CALIBRATED",
    );

    const cfgAfter422 = (await (
      await fetch(`${baseUrl}/api/cloud/v1/config`, { headers: deviceHeaders(DEVICE_A) })
    ).json()) as CloudConfigResponse;
    expect(cfgAfter422.daily_quota.speech_remaining).toBe(2);

    // Admin PUT /admin/config updates default_daily_speech cleanly.
    const updatedCfg = {
      ...service.getCurrentRuntimeConfig().config,
      default_daily_speech: 90,
    };
    const putCfg = await fetch(`${baseUrl}/api/cloud/v1/admin/config`, {
      method: "PUT",
      headers: {
        authorization: `Bearer ${ADMIN_TOKEN}`,
        "idempotency-key": "idem-admin-speech-cfg-1",
        "content-type": "application/json",
      },
      body: JSON.stringify(updatedCfg),
    });
    expect(putCfg.status).toBe(200);

    const cfgAfterAdmin = (await (
      await fetch(`${baseUrl}/api/cloud/v1/config`, { headers: deviceHeaders(DEVICE_A) })
    ).json()) as CloudConfigResponse;
    expect(cfgAfterAdmin.daily_quota.speech_limit).toBe(90);
    expect(cfgAfterAdmin.daily_quota.speech_remaining).toBe(90);
  });

  it("enforces ADR-0003 zero-retention TTS idempotency (zero audio in store, 400 on param mismatch) and zeroes response buffer only after socket flush", async () => {
    const fixedNow = new Date("2026-12-05T08:00:00Z");
    const stateStore = new InMemoryCloudStateStore();
    const defaultBackend = createDeterministicBackend();
    const emittedBuffers: Buffer[] = [];
    let synthCalls = 0;

    // Build a large 128 KiB RIFF/WAVE payload with non-zero PCM tail so any synchronous
    // post-res.end zeroing race would corrupt bytes delivered over loopback TCP.
    const buildLargeWav = (): Buffer => {
      const pcmBytes = 128 * 1024;
      const wav = Buffer.alloc(44 + pcmBytes);
      wav.write("RIFF", 0, "ascii");
      wav.writeUInt32LE(36 + pcmBytes, 4);
      wav.write("WAVE", 8, "ascii");
      wav.write("fmt ", 12, "ascii");
      wav.writeUInt32LE(16, 16);
      wav.writeUInt16LE(1, 20);
      wav.writeUInt16LE(1, 22);
      wav.writeUInt32LE(16_000, 24);
      wav.writeUInt32LE(32_000, 28);
      wav.writeUInt16LE(2, 32);
      wav.writeUInt16LE(16, 34);
      wav.write("data", 36, "ascii");
      wav.writeUInt32LE(pcmBytes, 40);
      for (let i = 44; i < wav.byteLength; i += 1) {
        wav[i] = ((i % 251) + 1) & 0xff;
      }
      return wav;
    };
    const expectedWavSnapshot = buildLargeWav();

    const spyBackend: CloudInferenceBackend = {
      runAsk: (input) => defaultBackend.runAsk(input),
      runPronunciationAssessment: (input) => defaultBackend.runPronunciationAssessment(input),
      runSpeechTranscribe: (input) => defaultBackend.runSpeechTranscribe(input),
      async runSpeechSynthesize(input) {
        synthCalls += 1;
        const freshBuf = buildLargeWav();
        emittedBuffers.push(freshBuf);
        return {
          audioBuffer: freshBuf,
          contentType: "audio/wav",
          sampleRateHz: 16_000,
          backendKind: input.ttsBackend ?? "supertonic3",
          modelVersion: "supertonic-3-multilang-v1",
          estimatedCostUsd: 0.0003,
        };
      },
    };

    const service = makeService({
      backend: spyBackend,
      stateStore,
      defaultDailySpeech: 1,
    });
    const baseUrl = await startCloudServer(service);

    // 1. First request consumes daily speech quota (1 -> 0) and streams full non-zero WAV.
    const firstRes = await fetch(`${baseUrl}/api/cloud/v1/speech/synthesize`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-zero-ret-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        text: "Cà phê sữa đá",
        language: "vi",
        speech_rate: 1.0,
        tts_backend: "supertonic3",
      }),
    });
    expect(firstRes.status).toBe(200);
    const firstWav = Buffer.from(await firstRes.arrayBuffer());
    expect(firstWav.byteLength).toBe(expectedWavSnapshot.byteLength);
    expect(firstWav.subarray(0, 4).toString("ascii")).toBe("RIFF");
    expect(firstWav.subarray(8, 12).toString("ascii")).toBe("WAVE");
    expect(firstWav.equals(expectedWavSnapshot)).toBe(true);

    // Wait one event-loop turn for socket flush callback, then assert server buffer was zeroed.
    await new Promise((resolve) => setTimeout(resolve, 15));
    expect(emittedBuffers).toHaveLength(1);
    expect(emittedBuffers[0]?.every((byte) => byte === 0)).toBe(true);

    // 2. Verify stateStore stores ONLY non-media metadata (zero audio_b64 / WAV bytes).
    const storedRecord = await stateStore.getIdempotentSpeechSynthesize(
      `${DEVICE_A}:idem-zero-ret-1`,
      fixedNow,
    );
    expect(storedRecord).not.toBeNull();
    expect(storedRecord).toMatchObject({
      statusCode: 200,
      backendKind: "supertonic3",
      modelVersion: "supertonic-3-multilang-v1",
    });
    expect(storedRecord?.requestHash).toMatch(/^[0-9a-f]{64}$/);
    const serializedRecord = JSON.stringify(storedRecord);
    expect(serializedRecord).not.toContain("audio_b64");
    expect(serializedRecord).not.toContain("RIFF");
    expect(serializedRecord.length).toBeLessThan(256);

    // 3. Matching replay re-synthesizes fresh ephemeral audio without double-charging quota.
    const replayRes = await fetch(`${baseUrl}/api/cloud/v1/speech/synthesize`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-zero-ret-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        text: "Cà phê sữa đá",
        language: "vi",
        speech_rate: 1.0,
        tts_backend: "supertonic3",
      }),
    });
    expect(replayRes.status).toBe(200);
    const replayWav = Buffer.from(await replayRes.arrayBuffer());
    expect(replayWav.equals(expectedWavSnapshot)).toBe(true);
    expect(synthCalls).toBe(2);

    await new Promise((resolve) => setTimeout(resolve, 15));
    expect(emittedBuffers).toHaveLength(2);
    expect(emittedBuffers[1]?.every((byte) => byte === 0)).toBe(true);

    const cfgAfterReplay = (await (
      await fetch(`${baseUrl}/api/cloud/v1/config`, { headers: deviceHeaders(DEVICE_A) })
    ).json()) as CloudConfigResponse;
    expect(cfgAfterReplay.daily_quota.speech_remaining).toBe(0);

    // 4. Reusing same Idempotency-Key with different parameters returns 400 BAD_REQUEST.
    const mismatchRes = await fetch(`${baseUrl}/api/cloud/v1/speech/synthesize`, {
      method: "POST",
      headers: {
        ...deviceHeaders(DEVICE_A, "1.0.0", "idem-zero-ret-1"),
        "content-type": "application/json",
      },
      body: JSON.stringify({
        text: "Trà đào cam sả",
        language: "vi",
        speech_rate: 1.0,
        tts_backend: "supertonic3",
      }),
    });
    expect(mismatchRes.status).toBe(400);
    expect(((await mismatchRes.json()) as CloudErrorResponse).code).toBe("BAD_REQUEST");
  });
});
