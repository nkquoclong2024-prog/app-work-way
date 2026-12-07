import { generateKeyPairSync, sign } from "node:crypto";
import { createServer } from "node:http";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import {
  assertProductionCloudEnv,
  buildCloudServiceFromEnv,
  createCloudHttpServer,
  InMemoryCloudStateStore,
  parseCloudEnv,
  signTestAttestationToken,
  startCloudServerFromEnv,
} from "../src/index.js";
import type { CloudErrorResponse } from "../src/index.js";

const DEVICE_ID = "44444444-4444-4444-8444-444444444444";

function makeValidProdEnv(jwksJson: string): NodeJS.ProcessEnv {
  return {
    NODE_ENV: "production",
    PORT: "0",
    REDIS_URL: "redis://redis.internal:6379/0",
    WORDWAY_INFERENCE_URL: "http://inference-worker.internal:8090",
    WORDWAY_PLAY_INTEGRITY_PACKAGE_NAME: "com.wordway.app",
    WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN: "ya29.prod-google-integrity-token",
    WORDWAY_APP_ATTEST_TEAM_ID: "AB12CD34EF",
    WORDWAY_APP_ATTEST_BUNDLE_ID: "com.wordway.app",
    WORDWAY_OIDC_ISSUER: "https://sso.wordway.app/realms/internal",
    WORDWAY_OIDC_AUDIENCE: "wordway-cloud-admin",
    WORDWAY_OIDC_JWKS_JSON: jwksJson,
  };
}

describe("@wordway/cloud fail-fast production boot guards (NODE_ENV=production)", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  it("refuses startup when NODE_ENV=production is missing REDIS_URL, WORDWAY_INFERENCE_URL, attestation, or OIDC JWKS config", () => {
    const { publicKey } = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const jwksJson = JSON.stringify({
      keys: [
        {
          ...(publicKey.export({ format: "jwk" }) as Record<string, unknown>),
          kid: "prod-k1",
          use: "sig",
          alg: "ES256",
        },
      ],
    });
    const base = makeValidProdEnv(jwksJson);

    // Complete valid production env succeeds without throwing.
    expect(() => assertProductionCloudEnv(base)).not.toThrow();
    expect(() => parseCloudEnv(base)).not.toThrow();

    // Missing each required production variable fails fast with a clear error naming the var.
    const requiredVars = [
      "REDIS_URL",
      "WORDWAY_INFERENCE_URL",
      "WORDWAY_PLAY_INTEGRITY_PACKAGE_NAME",
      "WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN",
      "WORDWAY_APP_ATTEST_TEAM_ID",
      "WORDWAY_APP_ATTEST_BUNDLE_ID",
      "WORDWAY_OIDC_ISSUER",
      "WORDWAY_OIDC_AUDIENCE",
      "WORDWAY_OIDC_JWKS_JSON",
    ] as const;

    for (const key of requiredVars) {
      const envCopy: NodeJS.ProcessEnv = Object.fromEntries(
        Object.entries(base).filter(([k]) => k !== key),
      );
      expect(() => assertProductionCloudEnv(envCopy), `Should reject missing ${key}`).toThrow(
        new RegExp(key.replace("_JSON", ""), "i"),
      );
      expect(() => buildCloudServiceFromEnv(envCopy)).toThrow();
    }
  });

  it("refuses startup when NODE_ENV=production contains dev-... or change-in-prod placeholder secrets", () => {
    const { publicKey } = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const jwksJson = JSON.stringify({
      keys: [
        {
          ...(publicKey.export({ format: "jwk" }) as Record<string, unknown>),
          kid: "prod-k1",
          use: "sig",
          alg: "ES256",
        },
      ],
    });
    const base = makeValidProdEnv(jwksJson);

    expect(() =>
      assertProductionCloudEnv({
        ...base,
        WORDWAY_ATTESTATION_SECRET: "dev-attestation-secret-change-in-prod",
      }),
    ).toThrow(/WORDWAY_ATTESTATION_SECRET|placeholder|dev-/i);

    expect(() =>
      assertProductionCloudEnv({
        ...base,
        WORDWAY_ADMIN_SSO_TOKEN: "dev-admin-sso-token-change-in-prod",
      }),
    ).toThrow(/WORDWAY_ADMIN_SSO_TOKEN|placeholder|dev-/i);

    expect(() =>
      assertProductionCloudEnv({
        ...base,
        WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN: "dev-play-integrity-token",
      }),
    ).toThrow(/WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN|placeholder|dev-/i);

    expect(() =>
      assertProductionCloudEnv({
        ...base,
        REDIS_URL: "http://not-a-redis-url",
      }),
    ).toThrow(/REDIS_URL/i);

    // Rejects raw service-account JSON accidentally placed into WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN
    expect(() =>
      assertProductionCloudEnv({
        ...base,
        WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN: '{"client_email":"sa@proj.iam","private_key":"pem"}',
      }),
    ).toThrow(/WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN|service account/i);

    // Rejects malformed WORDWAY_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON
    const saOnlyBase = { ...base };
    delete saOnlyBase["WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN"];
    expect(() =>
      assertProductionCloudEnv({
        ...saOnlyBase,
        WORDWAY_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON: "not-valid-json",
      }),
    ).toThrow(/WORDWAY_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON/i);
  });

  it("wires production CompositeAttestationVerifier and OidcJwksStaffAuthVerifier from env and rejects ww-attest.* over HTTP", async () => {
    const now = new Date("2026-12-05T17:00:00Z");
    const nowSec = Math.floor(now.getTime() / 1000);
    const ec = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const jwksJson = JSON.stringify({
      keys: [
        {
          ...(ec.publicKey.export({ format: "jwk" }) as Record<string, unknown>),
          kid: "prod-ec-1",
          use: "sig",
          alg: "ES256",
        },
      ],
    });

    const prodEnv = makeValidProdEnv(jwksJson);
    const service = buildCloudServiceFromEnv(prodEnv, {
      stateStore: new InMemoryCloudStateStore(),
      clock: () => now,
    });
    const server = createCloudHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: async () => {
        await service.close();
        await new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve())));
      },
    });
    const baseUrl = `http://127.0.0.1:${addr.port}/api/cloud/v1`;

    // Dev HMAC attestation token must be rejected 403 unconditionally in production.
    const devToken = signTestAttestationToken(DEVICE_ID, "any-secret");
    const res = await fetch(`${baseUrl}/config`, {
      headers: {
        "x-device-id": DEVICE_ID,
        "x-app-version": "1.0.0",
        "x-app-attestation": devToken,
        "x-attestation-platform": "android",
      },
    });
    expect(res.status).toBe(403);
    const body = (await res.json()) as CloudErrorResponse;
    expect(body.code).toBe("ATTESTATION_INVALID");

    // Static admin bearer token is rejected 401; real OIDC ES256 ADMIN JWT succeeds 200.
    const staticAdminRes = await fetch(
      `${baseUrl}/admin/metrics?from_date=2026-12-01&to_date=2026-12-10`,
      { headers: { authorization: "Bearer admin-dev-token" } },
    );
    expect(staticAdminRes.status).toBe(401);

    const header = Buffer.from(JSON.stringify({ alg: "ES256", typ: "JWT", kid: "prod-ec-1" })).toString("base64url");
    const payload = Buffer.from(
      JSON.stringify({
        iss: prodEnv["WORDWAY_OIDC_ISSUER"],
        aud: prodEnv["WORDWAY_OIDC_AUDIENCE"],
        sub: "prod-admin@wordway.app",
        role: "ADMIN",
        exp: nowSec + 300,
      }),
    ).toString("base64url");
    const sig = sign("sha256", Buffer.from(`${header}.${payload}`), {
      key: ec.privateKey,
      dsaEncoding: "ieee-p1363",
    }).toString("base64url");

    const oidcAdminRes = await fetch(
      `${baseUrl}/admin/metrics?from_date=2026-12-01&to_date=2026-12-10`,
      { headers: { authorization: `Bearer ${header}.${payload}.${sig}` } },
    );
    expect(oidcAdminRes.status).toBe(200);
  });

  it("treats WORDWAY_ENV=production alone as production (ADR-0006) and rejects wordway-local-* and replace-with-* placeholders", () => {
    const { publicKey } = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const jwksJson = JSON.stringify({
      keys: [
        {
          ...(publicKey.export({ format: "jwk" }) as Record<string, unknown>),
          kid: "prod-k2",
          use: "sig",
          alg: "ES256",
        },
      ],
    });
    const base = makeValidProdEnv(jwksJson);
    const wordwayEnvOnly: NodeJS.ProcessEnv = {
      ...base,
      NODE_ENV: "development",
      WORDWAY_ENV: "production",
    };

    // Valid env under WORDWAY_ENV=production passes and normalizes cfg.nodeEnv to production.
    expect(() => assertProductionCloudEnv(wordwayEnvOnly)).not.toThrow();
    expect(parseCloudEnv(wordwayEnvOnly).nodeEnv).toBe("production");

    // Missing required production env fails fast when only WORDWAY_ENV=production is set.
    const missingRedis = { ...wordwayEnvOnly };
    delete missingRedis["REDIS_URL"];
    expect(() => assertProductionCloudEnv(missingRedis)).toThrow(/REDIS_URL/i);
    expect(() => parseCloudEnv(missingRedis)).toThrow(/REDIS_URL/i);

    // Rejects wordway-local-* and replace-with-* placeholders across credentials and URLs.
    expect(() =>
      assertProductionCloudEnv({
        ...wordwayEnvOnly,
        WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN: "replace-with-play-integrity-token",
      }),
    ).toThrow(/WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN/i);

    expect(() =>
      assertProductionCloudEnv({
        ...wordwayEnvOnly,
        WORDWAY_ATTESTATION_SECRET: "wordway-local-pg-pass",
      }),
    ).toThrow(/WORDWAY_ATTESTATION_SECRET/i);

    expect(() =>
      assertProductionCloudEnv({
        ...wordwayEnvOnly,
        REDIS_URL: "redis://:wordway-local-redis-pass@redis.internal:6379/0",
      }),
    ).toThrow(/REDIS_URL/i);

    expect(() =>
      assertProductionCloudEnv({
        ...wordwayEnvOnly,
        WORDWAY_ADMIN_SSO_TOKEN: "replace_with_admin_token",
      }),
    ).toThrow(/WORDWAY_ADMIN_SSO_TOKEN/i);
  });

  it("startCloudServerFromEnv awaits listening and rejects immediately on bind failure (EADDRINUSE)", async () => {
    const devEnv: NodeJS.ProcessEnv = {
      NODE_ENV: "development",
      HOST: "127.0.0.1",
      PORT: "0",
      WORDWAY_ATTESTATION_SECRET: "test-attest-secret",
      WORDWAY_ADMIN_SSO_TOKEN: "test-admin-token",
    };

    const started = await startCloudServerFromEnv(devEnv);
    try {
      expect(started.listening).toBe(true);
      const addr = started.address() as AddressInfo | null;
      expect(addr).not.toBeNull();
      expect(addr?.port).toBeGreaterThan(0);
    } finally {
      await new Promise<void>((resolve, reject) =>
        started.close((err) => (err ? reject(err) : resolve())),
      );
    }

    const blocker = createServer();
    await new Promise<void>((resolve) => blocker.listen(0, "127.0.0.1", resolve));
    const occupiedPort = (blocker.address() as AddressInfo).port;
    try {
      await expect(
        startCloudServerFromEnv({ ...devEnv, PORT: String(occupiedPort) }),
      ).rejects.toMatchObject({ code: "EADDRINUSE" });
    } finally {
      await new Promise<void>((resolve, reject) =>
        blocker.close((err) => (err ? reject(err) : resolve())),
      );
    }
  });
});
