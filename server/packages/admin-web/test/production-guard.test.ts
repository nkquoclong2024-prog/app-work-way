import { generateKeyPairSync } from "node:crypto";
import { createServer } from "node:http";
import type { AddressInfo } from "node:net";
import { describe, expect, it } from "vitest";
import {
  assertProductionAdminWebEnv,
  parseAdminWebEnv,
  startAdminWebServerFromEnv,
} from "../src/main.js";

function makeValidProdAdminEnv(): NodeJS.ProcessEnv {
  const { publicKey } = generateKeyPairSync("ec", { namedCurve: "P-256" });
  const jwksJson = JSON.stringify({
    keys: [
      {
        ...(publicKey.export({ format: "jwk" }) as Record<string, unknown>),
        kid: "admin-web-prod-1",
        use: "sig",
        alg: "ES256",
      },
    ],
  });
  return {
    NODE_ENV: "production",
    PORT: "8083",
    REDIS_URL: "redis://redis.internal:6379/0",
    DATABASE_URL: "postgresql://wordway_app:s3cur3P@ss@db.wordway.internal:5432/wordway_moments",
    WORDWAY_INFERENCE_URL: "http://inference-worker.internal:8090",
    WORDWAY_PLAY_INTEGRITY_PACKAGE_NAME: "com.wordway.android",
    WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN: "ya29.prod-google-integrity-token",
    WORDWAY_APP_ATTEST_TEAM_ID: "AB12CD34EF",
    WORDWAY_APP_ATTEST_BUNDLE_ID: "com.wordway.app",
    WORDWAY_OIDC_ISSUER: "https://sso.wordway.app/realms/internal",
    WORDWAY_OIDC_AUDIENCE: "wordway-admin-web",
    WORDWAY_OIDC_JWKS_JSON: jwksJson,
    WORDWAY_S3_ENDPOINT: "https://acct123.r2.cloudflarestorage.com",
    WORDWAY_S3_BUCKET: "wordway-moments-prod",
    WORDWAY_S3_ACCESS_KEY_ID: "r2_live_access_key_123456",
    WORDWAY_S3_SECRET_ACCESS_KEY: "r2_live_secret_key_abcdef0123456789",
    WORDWAY_PUBLIC_BASE_URL: "https://cdn.wordway.app",
  };
}

describe("@wordway/admin-web fail-fast production startup guard (NODE_ENV=production)", () => {
  it("refuses startup when NODE_ENV=production lacks REDIS_URL, DATABASE_URL, S3/R2, OIDC JWKS, or retains dev-... / minioadmin placeholder tokens", async () => {
    const valid = makeValidProdAdminEnv();
    expect(() => assertProductionAdminWebEnv(valid)).not.toThrow();
    expect(() => parseAdminWebEnv(valid)).not.toThrow();

    // Missing REDIS_URL fails fast in both env parser and server bootstrap.
    const noRedis = { ...valid };
    delete noRedis["REDIS_URL"];
    expect(() => parseAdminWebEnv(noRedis)).toThrow(/REDIS_URL/i);
    await expect(startAdminWebServerFromEnv(noRedis)).rejects.toThrow(/REDIS_URL/i);

    // Missing DATABASE_URL or S3/R2 storage config fails fast.
    for (const requiredKey of [
      "DATABASE_URL",
      "WORDWAY_S3_ENDPOINT",
      "WORDWAY_S3_BUCKET",
      "WORDWAY_S3_ACCESS_KEY_ID",
      "WORDWAY_S3_SECRET_ACCESS_KEY",
      "WORDWAY_PUBLIC_BASE_URL",
    ] as const) {
      const missing: NodeJS.ProcessEnv = Object.fromEntries(
        Object.entries(valid).filter(([k]) => k !== requiredKey),
      );
      expect(() => parseAdminWebEnv(missing), `Expected ${requiredKey} to be required`).toThrow(
        new RegExp(requiredKey, "i"),
      );
    }

    // minioadmin / dev-... placeholders on DATABASE_URL or S3 keys fail fast.
    expect(() =>
      parseAdminWebEnv({ ...valid, WORDWAY_S3_ACCESS_KEY_ID: "minioadmin" }),
    ).toThrow(/WORDWAY_S3_ACCESS_KEY_ID/i);
    expect(() =>
      parseAdminWebEnv({ ...valid, WORDWAY_S3_SECRET_ACCESS_KEY: "minioadmin" }),
    ).toThrow(/WORDWAY_S3_SECRET_ACCESS_KEY/i);
    expect(() =>
      parseAdminWebEnv({
        ...valid,
        DATABASE_URL: "postgresql://dev-user:dev-pass@localhost:5432/moments",
      }),
    ).toThrow(/DATABASE_URL/i);

    // Missing OIDC JWKS fails fast.
    const noJwks = { ...valid };
    delete noJwks["WORDWAY_OIDC_JWKS_JSON"];
    expect(() => parseAdminWebEnv(noJwks)).toThrow(/WORDWAY_OIDC_JWKS/i);

    // Leftover dev-... placeholder moderator token fails fast.
    expect(() =>
      parseAdminWebEnv({
        ...valid,
        WORDWAY_MODERATOR_SSO_TOKEN: "dev-mod-sso-token-change-in-prod",
      }),
    ).toThrow(/WORDWAY_MODERATOR_SSO_TOKEN|placeholder|dev-/i);

    // Non-production dev environment remains allowed cleanly.
    expect(() => parseAdminWebEnv({ NODE_ENV: "development", PORT: "8083" })).not.toThrow();
  });

  it("treats WORDWAY_ENV=production alone as production (ADR-0006) and rejects wordway-local-* and replace-with-* placeholders", async () => {
    const valid = makeValidProdAdminEnv();
    const wordwayEnvOnly: NodeJS.ProcessEnv = {
      ...valid,
      NODE_ENV: "development",
      WORDWAY_ENV: "production",
    };

    expect(() => assertProductionAdminWebEnv(wordwayEnvOnly)).not.toThrow();
    expect(() => parseAdminWebEnv(wordwayEnvOnly)).not.toThrow();

    const missingDb = { ...wordwayEnvOnly };
    delete missingDb["DATABASE_URL"];
    expect(() => assertProductionAdminWebEnv(missingDb)).toThrow(/DATABASE_URL/i);
    await expect(startAdminWebServerFromEnv(missingDb)).rejects.toThrow(/DATABASE_URL/i);

    expect(() =>
      parseAdminWebEnv({
        ...wordwayEnvOnly,
        DATABASE_URL: "postgresql://wordway:wordway-local-pg-pass@postgres:5432/wordway_moments",
      }),
    ).toThrow(/DATABASE_URL/i);

    expect(() =>
      parseAdminWebEnv({
        ...wordwayEnvOnly,
        DATABASE_URL:
          "postgresql://wordway:replace-with-strong-postgres-password@postgres:5432/wordway_moments",
      }),
    ).toThrow(/DATABASE_URL/i);

    expect(() =>
      parseAdminWebEnv({
        ...wordwayEnvOnly,
        WORDWAY_S3_ACCESS_KEY_ID: "replace-with-r2-access-key-id",
      }),
    ).toThrow(/WORDWAY_S3_ACCESS_KEY_ID/i);

    expect(() =>
      parseAdminWebEnv({
        ...wordwayEnvOnly,
        WORDWAY_S3_SECRET_ACCESS_KEY: "wordway-local-secret-key",
      }),
    ).toThrow(/WORDWAY_S3_SECRET_ACCESS_KEY/i);
  });

  it("startAdminWebServerFromEnv awaits listening and rejects immediately on bind failure (EADDRINUSE)", async () => {
    const devEnv: NodeJS.ProcessEnv = {
      NODE_ENV: "development",
      HOST: "127.0.0.1",
      PORT: "0",
      WORDWAY_ATTESTATION_SECRET: "test-attest-secret",
      WORDWAY_ADMIN_SSO_TOKEN: "test-admin-token",
      WORDWAY_MODERATOR_SSO_TOKEN: "test-mod-token",
    };

    const started = await startAdminWebServerFromEnv(devEnv);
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
        startAdminWebServerFromEnv({ ...devEnv, PORT: String(occupiedPort) }),
      ).rejects.toMatchObject({ code: "EADDRINUSE" });
    } finally {
      await new Promise<void>((resolve, reject) =>
        blocker.close((err) => (err ? reject(err) : resolve())),
      );
    }
  });
});
