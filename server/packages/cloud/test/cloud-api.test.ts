import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { createContractValidator } from "@wordway/contracts";
import { createStaticStaffBearerVerifier } from "@wordway/server-auth";
import {
  CloudService,
  createCloudHttpServer,
  createHmacAttestationVerifier,
  signTestAttestationToken,
  type AdminMetricsResponse,
  type AdminRuntimeConfigResponse,
  type CloudConfigResponse,
  type CloudErrorResponse,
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
});
