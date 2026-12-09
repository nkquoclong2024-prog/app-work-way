import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import {
  CloudService,
  createCloudHttpServer,
  createDeterministicBackend,
  createHmacAttestationVerifier,
  createHttpWorkerBackend,
  signTestAttestationToken,
} from "../src/index.js";
import type { CloudAskJobInput, CloudInferenceBackend } from "../src/index.js";

const SECRET = "review-regression-secret";
const DEVICE = "33333333-3333-4333-8333-333333333333";

describe("Cloud review regressions", () => {
  const servers: Array<() => Promise<void>> = [];

  afterEach(async () => {
    while (servers.length > 0) {
      await servers.pop()?.();
    }
  });

  async function start(backend: CloudInferenceBackend): Promise<string> {
    const service = new CloudService({
      attestationVerifier: createHmacAttestationVerifier(SECRET),
      backend,
      clock: () => new Date("2026-12-05T08:00:00Z"),
    });
    const server = createCloudHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    servers.push(
      () => new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    );
    return `http://127.0.0.1:${(server.address() as AddressInfo).port}/api/cloud/v1`;
  }

  async function postAsk(baseUrl: string, battery: unknown, key: string): Promise<Response> {
    return fetch(`${baseUrl}/asks`, {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "x-device-id": DEVICE,
        "x-app-version": "1.0.0",
        "x-app-attestation": signTestAttestationToken(DEVICE, SECRET),
        "idempotency-key": key,
      },
      body: JSON.stringify({
        ask_id: `ask-${key}`,
        native_language: "vi",
        target_language: "en",
        level: "A2",
        question_text: "Cái này là gì?",
        battery_saver: battery,
      }),
    });
  }

  it("only enables battery_saver for the boolean true in JSON Ask bodies (string \"false\" must not enable it)", async () => {
    const seen: boolean[] = [];
    const inner = createDeterministicBackend();
    const baseUrl = await start({
      ...inner,
      runAsk(input: CloudAskJobInput) {
        seen.push(input.batterySaver);
        return inner.runAsk(input);
      },
    });
    for (const [value, key] of [
      ["false", "idem-key-0001"],
      [0, "idem-key-0002"],
      [true, "idem-key-0003"],
      [false, "idem-key-0004"],
    ] as const) {
      const res = await postAsk(baseUrl, value, key);
      expect(res.status).toBe(200);
      await res.text();
    }
    expect(seen).toEqual([false, false, true, false]);
  });

  it("preserves worker error codes (POLICY_VIOLATION, AUDIO_QUALITY_LOW) from the HTTP inference bridge", async () => {
    const workerResponses = [
      { status: 422, body: { code: "POLICY_VIOLATION", message: "Request rejected by safety filter." } },
      { status: 422, body: { code: "AUDIO_QUALITY_LOW", message: "Audio sample is too short." } },
      { status: 502, body: { code: "INFERENCE_CONTRACT_VIOLATION", message: "bad backend" } },
    ];
    const backend = createHttpWorkerBackend("http://worker.invalid", undefined, {
      fetchImpl: async () => {
        const next = workerResponses.shift();
        return new Response(JSON.stringify(next?.body ?? {}), {
          status: next?.status ?? 500,
          headers: { "content-type": "application/json" },
        });
      },
    });

    await expect(
      backend.runAsk({
        askId: "a1",
        nativeLanguage: "vi",
        targetLanguage: "en",
        level: "A2",
        batterySaver: false,
        questionText: "x",
      }),
    ).rejects.toMatchObject({ statusCode: 422, code: "POLICY_VIOLATION" });

    await expect(
      backend.runPronunciationAssessment({
        referenceTerm: "cup",
        targetLanguage: "en",
        nativeLanguage: "vi",
        audioBuffer: Buffer.alloc(64),
      }),
    ).rejects.toMatchObject({ statusCode: 422, code: "AUDIO_QUALITY_LOW" });

    await expect(
      backend.runAsk({
        askId: "a2",
        nativeLanguage: "vi",
        targetLanguage: "en",
        level: "A2",
        batterySaver: false,
        questionText: "x",
      }),
    ).rejects.toMatchObject({ statusCode: 503, code: "SERVICE_UNAVAILABLE" });
  });
});

describe("compareSemver pre-release precedence", () => {
  it("ranks pre-releases below the matching release (min_app_version gate) and keeps numeric ordering", async () => {
    const { compareSemver } = await import("../src/index.js");
    expect(compareSemver("1.0.0-rc.1", "1.0.0")).toBe(-1);
    expect(compareSemver("1.0.0", "1.0.0-rc.1")).toBe(1);
    expect(compareSemver("1.0.0-alpha", "1.0.0-beta")).toBe(-1);
    expect(compareSemver("1.0.0-rc.2", "1.0.0-rc.10")).toBe(-1);
    expect(compareSemver("1.0.0-rc.1", "1.0.0-rc.1")).toBe(0);
    expect(compareSemver("1.2.0", "1.10.0")).toBe(-1);
    expect(compareSemver("2.0.0-rc.1", "1.9.9")).toBe(1);
  });
});
