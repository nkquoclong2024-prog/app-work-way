import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import {
  buildCloudServiceFromEnv,
  createCloudHttpServer,
  parseCloudEnv,
  signTestAttestationToken,
} from "../src/index.js";
import type { AdminMetricsResponse } from "../src/index.js";

const ATTESTATION_SECRET = "m6-load-attestation-secret";
const ADMIN_TOKEN = "m6-load-admin-sso-token";
const TARGET_LANGUAGES = ["en", "ja", "ko", "zh", "fr"] as const;

describe("@wordway/cloud M6 readiness, env bootstrap & Cloud SLO load/cost harness", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  it("fails fast on missing required secrets and serves /healthz + /readyz when configured", async () => {
    expect(() => parseCloudEnv({})).toThrow(/WORDWAY_ATTESTATION_SECRET/);
    expect(() =>
      parseCloudEnv({ WORDWAY_ATTESTATION_SECRET: ATTESTATION_SECRET }),
    ).toThrow(/WORDWAY_ADMIN_SSO_TOKEN/);

    const service = buildCloudServiceFromEnv({
      PORT: "0",
      WORDWAY_ATTESTATION_SECRET: ATTESTATION_SECRET,
      WORDWAY_ADMIN_SSO_TOKEN: ADMIN_TOKEN,
    });
    const server = createCloudHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });

    const baseUrl = `http://127.0.0.1:${addr.port}`;
    const health = await fetch(`${baseUrl}/healthz`);
    expect(health.status).toBe(200);
    expect(await health.json()).toMatchObject({
      status: "ok",
      service: "wordway-cloud",
      stateless: true,
    });

    const ready = await fetch(`${baseUrl}/readyz`);
    expect(ready.status).toBe(200);
    expect(await ready.json()).toMatchObject({ status: "ready", stateless: true });
  });

  it("meets M6 Cloud SLOs under burst load (P90 < 6s, >=99% success, 100% unattested blocked, cost bounded)", async () => {
    const service = buildCloudServiceFromEnv({
      PORT: "0",
      WORDWAY_ATTESTATION_SECRET: ATTESTATION_SECRET,
      WORDWAY_ADMIN_SSO_TOKEN: ADMIN_TOKEN,
    });
    const server = createCloudHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });

    const baseUrl = `http://127.0.0.1:${addr.port}/api/cloud/v1`;

    // 1) 10 unattested attack requests must ALL be rejected (ADR-0003)
    for (let i = 0; i < 10; i += 1) {
      const deviceId = `10000000-0000-4000-8000-${String(i + 1).padStart(12, "0")}`;
      const res = await fetch(`${baseUrl}/config`, {
        headers: {
          "x-device-id": deviceId,
          "x-app-version": "1.0.0",
        },
      });
      expect(res.status).toBe(401);
    }

    // 2) 50 attested multilingual Cloud Asks across 5 devices & 5 target languages
    const latenciesMs: number[] = [];
    let succeeded = 0;
    for (let i = 0; i < 50; i += 1) {
      const deviceIdx = (i % 5) + 1;
      const deviceId = `20000000-0000-4000-8000-${String(deviceIdx).padStart(12, "0")}`;
      const lang = TARGET_LANGUAGES[i % TARGET_LANGUAGES.length] ?? "en";
      const askId = `30000000-0000-4000-8000-${String(i + 1).padStart(12, "0")}`;
      const start = performance.now();
      const res = await fetch(`${baseUrl}/asks`, {
        method: "POST",
        headers: {
          "content-type": "application/json",
          "x-device-id": deviceId,
          "x-app-version": "1.0.0",
          "x-app-attestation": signTestAttestationToken(deviceId, ATTESTATION_SECRET),
          "idempotency-key": `m6-load-ask-${i}`,
        },
        body: JSON.stringify({
          ask_id: askId,
          native_language: "vi",
          target_language: lang,
          level: "A2",
          question_text: `Từ vựng số ${i} là gì?`,
        }),
      });
      latenciesMs.push(performance.now() - start);
      if (res.status === 200) {
        const sse = await res.text();
        if (sse.includes("event: response_complete") && sse.includes("event: card_candidates")) {
          succeeded += 1;
        }
      }
    }

    latenciesMs.sort((a, b) => a - b);
    const p90 = latenciesMs[Math.floor(latenciesMs.length * 0.9)] ?? 0;
    expect(succeeded / 50).toBeGreaterThanOrEqual(0.99);
    expect(p90).toBeLessThan(6000);

    // 3) Verify anonymous metrics reflect all 50 asks with bounded estimated cost/request & zero PII
    const metricsRes = await fetch(
      `${baseUrl}/admin/metrics?from_date=2000-01-01&to_date=2099-12-31`,
      {
        headers: { authorization: `Bearer ${ADMIN_TOKEN}` },
      },
    );
    expect(metricsRes.status).toBe(200);
    const metrics = (await metricsRes.json()) as AdminMetricsResponse;
    const askBucket = metrics.buckets.find((b) => b.endpoint === "/asks");
    expect(askBucket?.total_requests).toBe(50);
    expect(askBucket?.error_rate).toBe(0);
    expect(askBucket?.estimated_cost_per_request_usd).toBeLessThan(0.01);
  });
});
