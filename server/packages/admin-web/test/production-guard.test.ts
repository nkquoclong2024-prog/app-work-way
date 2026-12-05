import { generateKeyPairSync } from "node:crypto";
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
    WORDWAY_INFERENCE_URL: "http://inference-worker.internal:8090",
    WORDWAY_PLAY_INTEGRITY_PACKAGE_NAME: "com.wordway.app",
    WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN: "ya29.prod-google-integrity-token",
    WORDWAY_APP_ATTEST_TEAM_ID: "AB12CD34EF",
    WORDWAY_APP_ATTEST_BUNDLE_ID: "com.wordway.app",
    WORDWAY_OIDC_ISSUER: "https://sso.wordway.app/realms/internal",
    WORDWAY_OIDC_AUDIENCE: "wordway-admin-web",
    WORDWAY_OIDC_JWKS_JSON: jwksJson,
  };
}

describe("@wordway/admin-web fail-fast production startup guard (NODE_ENV=production)", () => {
  it("refuses startup when NODE_ENV=production lacks REDIS_URL, OIDC JWKS, or retains dev-... placeholder tokens", () => {
    const valid = makeValidProdAdminEnv();
    expect(() => assertProductionAdminWebEnv(valid)).not.toThrow();
    expect(() => parseAdminWebEnv(valid)).not.toThrow();

    // Missing REDIS_URL fails fast in both env parser and server bootstrap.
    const noRedis = { ...valid };
    delete noRedis["REDIS_URL"];
    expect(() => parseAdminWebEnv(noRedis)).toThrow(/REDIS_URL/i);
    expect(() => startAdminWebServerFromEnv(noRedis)).toThrow(/REDIS_URL/i);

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
});
