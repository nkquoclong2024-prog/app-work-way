import { generateKeyPairSync, sign, verify as verifyCryptoSignature } from "node:crypto";
import { describe, expect, it } from "vitest";
import {
  constantTimeHexEqual,
  createGoogleTokenProvider,
  createOidcStaffAuthVerifierFromEnv,
  createStaticStaffBearerVerifier,
  decodeBase64UrlJson,
  isValidUuid,
  OidcJwksStaffAuthVerifier,
  parseBearerToken,
  parseGoogleServiceAccount,
  parseJwksJson,
} from "../src/index.js";

const ISSUER = "https://sso.wordway.app/realms/internal";
const AUDIENCE = "wordway-internal";

function b64urlJson(obj: Record<string, unknown>): string {
  return Buffer.from(JSON.stringify(obj), "utf8").toString("base64url");
}

function signJwt(
  alg: "RS256" | "ES256",
  kid: string,
  payload: Record<string, unknown>,
  privateKey: ReturnType<typeof generateKeyPairSync>["privateKey"],
): string {
  const header = b64urlJson({ alg, typ: "JWT", kid });
  const body = b64urlJson(payload);
  const input = Buffer.from(`${header}.${body}`, "utf8");
  const proof =
    alg === "ES256"
      ? sign("sha256", input, { key: privateKey, dsaEncoding: "ieee-p1363" })
      : sign("sha256", input, privateKey);
  return `${header}.${body}.${proof.toString("base64url")}`;
}

describe("@wordway/server-auth OidcJwksStaffAuthVerifier & RBAC (PRD §5.4)", () => {
  it("verifies RS256 and ES256 tokens, caches JWKS with TTL, rotates keys once on unknown kid, and falls back to stale cache on HTTP failure", async () => {
    const rsa1 = generateKeyPairSync("rsa", { modulusLength: 2048 });
    const ec1 = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const rsa2 = generateKeyPairSync("rsa", { modulusLength: 2048 });

    const rsa1Jwk = {
      ...(rsa1.publicKey.export({ format: "jwk" }) as Record<string, unknown>),
      kid: "rsa-k1",
      use: "sig",
      alg: "RS256",
    };
    const ec1Jwk = {
      ...(ec1.publicKey.export({ format: "jwk" }) as Record<string, unknown>),
      kid: "ec-k1",
      use: "sig",
      alg: "ES256",
    };
    const rsa2Jwk = {
      ...(rsa2.publicKey.export({ format: "jwk" }) as Record<string, unknown>),
      kid: "rsa-k2",
      use: "sig",
      alg: "RS256",
    };

    let activeKeys: Record<string, unknown>[] = [rsa1Jwk, ec1Jwk];
    let failJwks = false;
    let fetchCount = 0;
    let nowMs = Date.parse("2026-12-07T15:00:00Z");

    const verifier = new OidcJwksStaffAuthVerifier({
      issuer: ISSUER,
      audience: AUDIENCE,
      jwksUri: "https://sso.wordway.app/.well-known/jwks.json",
      jwksCacheTtlMs: 60_000,
      fetch: async () => {
        fetchCount += 1;
        if (failJwks) {
          return new Response("upstream unavailable", { status: 503 });
        }
        return new Response(JSON.stringify({ keys: activeKeys }), {
          status: 200,
          headers: { "content-type": "application/json" },
        });
      },
      clock: () => new Date(nowMs),
    });

    const nowSec = Math.floor(nowMs / 1000);
    const adminRs256 = signJwt(
      "RS256",
      "rsa-k1",
      {
        iss: ISSUER,
        aud: AUDIENCE,
        sub: "sub-admin-1",
        email: "ops@wordway.app",
        roles: ["wordway-admin"],
        exp: nowSec + 300,
      },
      rsa1.privateKey,
    );
    const modEs256 = signJwt(
      "ES256",
      "ec-k1",
      {
        iss: ISSUER,
        aud: [AUDIENCE, "extra-aud"],
        sub: "mod-sub-1",
        groups: ["wordway-moderator"],
        nbf: nowSec - 10,
        exp: nowSec + 300,
      },
      ec1.privateKey,
    );

    expect(await verifier.verify(`Bearer ${adminRs256}`)).toEqual({
      subject: "ops@wordway.app",
      role: "ADMIN",
    });
    expect(await verifier.verify(`Bearer ${modEs256}`)).toEqual({
      subject: "mod-sub-1",
      role: "MODERATOR",
    });
    expect(fetchCount).toBe(1);

    // Rotate signing key to rsa-k2 -> triggers single forced JWKS refresh.
    activeKeys = [rsa2Jwk, ec1Jwk];
    const rotatedRs256 = signJwt(
      "RS256",
      "rsa-k2",
      {
        iss: ISSUER,
        aud: AUDIENCE,
        sub: "ops-rotated@wordway.app",
        role: "admin",
        exp: nowSec + 300,
      },
      rsa2.privateKey,
    );
    expect(await verifier.verify(`Bearer ${rotatedRs256}`)).toEqual({
      subject: "ops-rotated@wordway.app",
      role: "ADMIN",
    });
    expect(fetchCount).toBe(2);

    // Advance past cache TTL and simulate JWKS outage -> stale cache still verifies rotated key.
    nowMs += 120_000;
    failJwks = true;
    expect(await verifier.verify(`Bearer ${rotatedRs256}`)).toEqual({
      subject: "ops-rotated@wordway.app",
      role: "ADMIN",
    });
    expect(fetchCount).toBe(3);
  });

  it("enforces PRD §5.4 strict separation of duties, custom role mappings, claim validation, and rejects alg=none/tampered proofs", async () => {
    const ec = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const jwk = {
      ...(ec.publicKey.export({ format: "jwk" }) as Record<string, unknown>),
      kid: "ec-strict-1",
      use: "sig",
      alg: "ES256",
    };
    const now = new Date("2026-12-07T15:00:00Z");
    const nowSec = Math.floor(now.getTime() / 1000);

    const verifier = new OidcJwksStaffAuthVerifier({
      issuer: ISSUER,
      audience: AUDIENCE,
      staticJwks: { keys: [jwk] },
      roleClaim: "wordway_roles",
      adminRoles: ["platform-admin"],
      moderatorRoles: ["trust-safety"],
      clockSkewSeconds: 30,
      clock: () => now,
    });

    // Strict separation of duties: token carrying BOTH admin and moderator roles MUST be rejected.
    const dualRole = signJwt(
      "ES256",
      "ec-strict-1",
      {
        iss: ISSUER,
        aud: AUDIENCE,
        sub: "dual@wordway.app",
        wordway_roles: ["platform-admin", "trust-safety"],
        exp: nowSec + 300,
      },
      ec.privateKey,
    );
    expect(await verifier.verify(`Bearer ${dualRole}`)).toBeNull();

    // Custom moderatorRoles replaces defaults cleanly (no silent forced "moderator" match).
    const defaultRoleOnly = signJwt(
      "ES256",
      "ec-strict-1",
      {
        iss: ISSUER,
        aud: AUDIENCE,
        sub: "mod@wordway.app",
        wordway_roles: ["moderator"],
        exp: nowSec + 300,
      },
      ec.privateKey,
    );
    expect(await verifier.verify(`Bearer ${defaultRoleOnly}`)).toBeNull();

    const customMod = signJwt(
      "ES256",
      "ec-strict-1",
      {
        iss: ISSUER,
        aud: AUDIENCE,
        sub: "trust@wordway.app",
        wordway_roles: ["trust-safety"],
        exp: nowSec + 300,
      },
      ec.privateKey,
    );
    expect(await verifier.verify(`Bearer ${customMod}`)).toEqual({
      subject: "trust@wordway.app",
      role: "MODERATOR",
    });

    // Wrong issuer, wrong audience, expired beyond skew, future nbf beyond skew, alg=none, tampered proof.
    const wrongIss = signJwt(
      "ES256",
      "ec-strict-1",
      { iss: "https://evil.example", aud: AUDIENCE, sub: "a", wordway_roles: ["platform-admin"], exp: nowSec + 300 },
      ec.privateKey,
    );
    const wrongAud = signJwt(
      "ES256",
      "ec-strict-1",
      { iss: ISSUER, aud: "wrong-aud", sub: "a", wordway_roles: ["platform-admin"], exp: nowSec + 300 },
      ec.privateKey,
    );
    const expired = signJwt(
      "ES256",
      "ec-strict-1",
      { iss: ISSUER, aud: AUDIENCE, sub: "a", wordway_roles: ["platform-admin"], exp: nowSec - 31 },
      ec.privateKey,
    );
    const futureNbf = signJwt(
      "ES256",
      "ec-strict-1",
      { iss: ISSUER, aud: AUDIENCE, sub: "a", wordway_roles: ["platform-admin"], nbf: nowSec + 31, exp: nowSec + 300 },
      ec.privateKey,
    );
    const algNone = `${b64urlJson({ alg: "none", typ: "JWT" })}.${b64urlJson({
      iss: ISSUER,
      aud: AUDIENCE,
      sub: "a",
      wordway_roles: ["platform-admin"],
      exp: nowSec + 300,
    })}.sig`;
    const tampered = `${customMod.slice(0, -4)}AAAA`;

    for (const bad of [wrongIss, wrongAud, expired, futureNbf, algNone, tampered]) {
      expect(await verifier.verify(`Bearer ${bad}`)).toBeNull();
    }
    expect(await verifier.verify(undefined)).toBeNull();
    expect(await verifier.verify(`Basic ${customMod}`)).toBeNull();

    // Constructor invariants.
    expect(() => new OidcJwksStaffAuthVerifier({ issuer: "", audience: AUDIENCE, staticJwks: { keys: [jwk] } })).toThrow();
    expect(() => new OidcJwksStaffAuthVerifier({ issuer: ISSUER, audience: [], staticJwks: { keys: [jwk] } })).toThrow();
    expect(() => new OidcJwksStaffAuthVerifier({ issuer: ISSUER, audience: AUDIENCE })).toThrow();
  });

  it("supports createStaticStaffBearerVerifier, createOidcStaffAuthVerifierFromEnv prefix fallback, and shared helpers", async () => {
    const staticVerifier = createStaticStaffBearerVerifier({
      "secret-admin-tok": { subject: "ops@wordway.app", role: "ADMIN" },
      "secret-mod-tok": { subject: "mod@wordway.app", role: "MODERATOR" },
    });
    expect(staticVerifier.verify("Bearer secret-admin-tok")).toEqual({
      subject: "ops@wordway.app",
      role: "ADMIN",
    });
    expect(staticVerifier.verify("Bearer secret-mod-tok")).toEqual({
      subject: "mod@wordway.app",
      role: "MODERATOR",
    });
    expect(staticVerifier.verify("Bearer wrong-tok")).toBeNull();
    expect(staticVerifier.verify("secret-admin-tok")).toBeNull();

    const rsa = generateKeyPairSync("rsa", { modulusLength: 2048 });
    const jwk = {
      ...(rsa.publicKey.export({ format: "jwk" }) as Record<string, unknown>),
      kid: "env-k1",
      use: "sig",
      alg: "RS256",
    };
    const now = new Date("2026-12-07T15:00:00Z");
    const envVerifier = createOidcStaffAuthVerifierFromEnv(
      {
        WORDWAY_OIDC_ISSUER: ISSUER,
        WORDWAY_OIDC_AUDIENCE: `${AUDIENCE}, secondary`,
        WORDWAY_OIDC_JWKS_JSON: JSON.stringify({ keys: [jwk] }),
        WORDWAY_MODERATOR_OIDC_MODERATOR_ROLES: "safety-team",
      },
      {
        envPrefixes: ["WORDWAY_MODERATOR_OIDC", "WORDWAY_OIDC"],
        clock: () => now,
      },
    );
    expect(envVerifier).not.toBeNull();
    const jwt = signJwt(
      "RS256",
      "env-k1",
      {
        iss: ISSUER,
        aud: "secondary",
        sub: "safety@wordway.app",
        groups: ["safety-team"],
        exp: Math.floor(now.getTime() / 1000) + 120,
      },
      rsa.privateKey,
    );
    expect(await envVerifier?.verify(`Bearer ${jwt}`)).toEqual({
      subject: "safety@wordway.app",
      role: "MODERATOR",
    });
    expect(createOidcStaffAuthVerifierFromEnv({})).toBeNull();

    // Shared helpers
    expect(parseBearerToken("Bearer  abc  ")).toBe("abc");
    expect(parseBearerToken("Bearer   ")).toBeNull();
    expect(parseBearerToken("Basic abc")).toBeNull();
    expect(decodeBase64UrlJson(b64urlJson({ a: 1 }))).toEqual({ a: 1 });
    expect(decodeBase64UrlJson(Buffer.from("[1,2]").toString("base64url"))).toBeNull();
    expect(decodeBase64UrlJson("!!!")).toBeNull();
    expect(constantTimeHexEqual("AbCd", "abcd")).toBe(true);
    expect(constantTimeHexEqual("abcd", "abce")).toBe(false);
    expect(constantTimeHexEqual("", "")).toBe(false);
    expect(isValidUuid("550e8400-e29b-41d4-a716-446655440000")).toBe(true);
    expect(isValidUuid("not-a-uuid")).toBe(false);
    expect(parseJwksJson(JSON.stringify({ keys: [jwk] }))?.keys).toHaveLength(1);
    expect(parseJwksJson(JSON.stringify({ keys: [] }))).toBeNull();
    expect(parseJwksJson("not-json")).toBeNull();
  });

  it("enforces AbortSignal timeout and 30s forced-refresh cooldown on JWKS verification to block outbound DoS", async () => {
    const rsa1 = generateKeyPairSync("rsa", { modulusLength: 2048 });
    const rsa2 = generateKeyPairSync("rsa", { modulusLength: 2048 });
    const attacker = generateKeyPairSync("rsa", { modulusLength: 2048 });

    const rsa1Jwk = {
      ...(rsa1.publicKey.export({ format: "jwk" }) as Record<string, unknown>),
      kid: "k1",
      use: "sig",
      alg: "RS256",
    };
    const rsa2Jwk = {
      ...(rsa2.publicKey.export({ format: "jwk" }) as Record<string, unknown>),
      kid: "k2",
      use: "sig",
      alg: "RS256",
    };

    let activeKeys: Record<string, unknown>[] = [rsa1Jwk];
    let fetchCount = 0;
    const seenSignals: Array<AbortSignal | null | undefined> = [];
    let nowMs = Date.parse("2026-12-07T15:00:00Z");

    const verifier = new OidcJwksStaffAuthVerifier({
      issuer: ISSUER,
      audience: AUDIENCE,
      jwksUri: "https://sso.wordway.app/.well-known/jwks.json",
      jwksCacheTtlMs: 300_000,
      fetch: async (_input, init) => {
        fetchCount += 1;
        seenSignals.push(init?.signal);
        return new Response(JSON.stringify({ keys: activeKeys }), {
          status: 200,
          headers: { "content-type": "application/json" },
        });
      },
      clock: () => new Date(nowMs),
    });

    const nowSec = Math.floor(nowMs / 1000);
    const validToken = signJwt(
      "RS256",
      "k1",
      { iss: ISSUER, aud: AUDIENCE, sub: "ops@wordway.app", role: "admin", exp: nowSec + 600 },
      rsa1.privateKey,
    );
    expect(await verifier.verify(`Bearer ${validToken}`)).toEqual({
      subject: "ops@wordway.app",
      role: "ADMIN",
    });
    expect(fetchCount).toBe(1);
    expect(seenSignals[0]).toBeInstanceOf(AbortSignal);

    // Flood of forged JWTs with unknown kids triggers at most ONE forced refresh within the 30s cooldown.
    for (let i = 0; i < 10; i += 1) {
      const forged = signJwt(
        "RS256",
        `forged-kid-${i}`,
        { iss: ISSUER, aud: AUDIENCE, sub: "attacker@evil.test", role: "admin", exp: nowSec + 600 },
        attacker.privateKey,
      );
      expect(await verifier.verify(`Bearer ${forged}`)).toBeNull();
    }
    expect(fetchCount).toBe(2);

    // Still within 30s cooldown (29s later) -> no outbound fetch even if keys rotated.
    nowMs += 29_000;
    activeKeys = [rsa2Jwk];
    const rotated = signJwt(
      "RS256",
      "k2",
      { iss: ISSUER, aud: AUDIENCE, sub: "ops@wordway.app", role: "admin", exp: nowSec + 600 },
      rsa2.privateKey,
    );
    expect(await verifier.verify(`Bearer ${rotated}`)).toBeNull();
    expect(fetchCount).toBe(2);

    // Once 30s cooldown elapses, forced refresh executes and picks up the rotated key.
    nowMs += 1_000;
    expect(await verifier.verify(`Bearer ${rotated}`)).toEqual({
      subject: "ops@wordway.app",
      role: "ADMIN",
    });
    expect(fetchCount).toBe(3);

    // Hanging JWKS endpoint is aborted via jwksFetchTimeoutMs and fails closed cleanly.
    const hangingVerifier = new OidcJwksStaffAuthVerifier({
      issuer: ISSUER,
      audience: AUDIENCE,
      jwksUri: "https://sso.wordway.app/.well-known/slow-jwks.json",
      jwksFetchTimeoutMs: 30,
      fetch: (_input, init) =>
        new Promise((_resolve, reject) => {
          init?.signal?.addEventListener("abort", () => {
            reject(init.signal?.reason ?? new Error("aborted"));
          });
        }),
      clock: () => new Date(nowMs),
    });
    expect(await hangingVerifier.verify(`Bearer ${validToken}`)).toBeNull();
  });

  it("exports shared parseGoogleServiceAccount and createGoogleTokenProvider with RS256 signing, caching, and fetch timeout", async () => {
    const rsa = generateKeyPairSync("rsa", { modulusLength: 2048 });
    const privateKeyPem = rsa.privateKey.export({ format: "pem", type: "pkcs8" }).toString();
    const rawJson = JSON.stringify({
      project_id: "wordway-prod-01",
      client_email: "svc@wordway-prod-01.iam.gserviceaccount.com",
      private_key: privateKeyPem.replace(/\n/g, "\\n"),
      token_uri: "https://oauth2.googleapis.com/token",
    });

    const parsed = parseGoogleServiceAccount(rawJson);
    expect(parsed.project_id).toBe("wordway-prod-01");
    expect(parsed.client_email).toBe("svc@wordway-prod-01.iam.gserviceaccount.com");
    expect(parsed.private_key).toContain("\n");
    expect(() => parseGoogleServiceAccount("not-json")).toThrow();
    expect(() => parseGoogleServiceAccount(JSON.stringify({ client_email: "only@email" }))).toThrow();

    let nowMs = Date.parse("2026-12-07T15:00:00Z");
    let tokenCalls = 0;
    const signals: Array<AbortSignal | null | undefined> = [];

    const getToken = createGoogleTokenProvider({
      serviceAccountJson: rawJson,
      scope: "https://www.googleapis.com/auth/firebase.messaging",
      clock: () => new Date(nowMs),
      timeoutMs: 2_500,
      fetchImpl: async (input, init) => {
        tokenCalls += 1;
        signals.push(init?.signal);
        expect(String(input)).toBe("https://oauth2.googleapis.com/token");
        const params = new URLSearchParams(String(init?.body ?? ""));
        expect(params.get("grant_type")).toBe("urn:ietf:params:oauth:grant-type:jwt-bearer");
        const assertion = params.get("assertion") ?? "";
        const [hdr, body, sig] = assertion.split(".");
        expect(hdr && body && sig).toBeTruthy();

        const claims = JSON.parse(Buffer.from(body ?? "", "base64url").toString("utf8")) as {
          iss: string;
          scope: string;
          aud: string;
          iat: number;
          exp: number;
        };
        expect(claims.iss).toBe("svc@wordway-prod-01.iam.gserviceaccount.com");
        expect(claims.scope).toBe("https://www.googleapis.com/auth/firebase.messaging");
        expect(claims.aud).toBe("https://oauth2.googleapis.com/token");
        expect(claims.exp - claims.iat).toBe(3600);

        const sigOk = verifyCryptoSignature(
          "RSA-SHA256",
          Buffer.from(`${hdr}.${body}`, "utf8"),
          rsa.publicKey,
          Buffer.from(sig ?? "", "base64url"),
        );
        expect(sigOk).toBe(true);

        return new Response(
          JSON.stringify({ access_token: `ya29.shared-${tokenCalls}`, expires_in: 3600 }),
          { status: 200, headers: { "content-type": "application/json" } },
        );
      },
    });

    expect(await getToken()).toBe("ya29.shared-1");
    expect(signals[0]).toBeInstanceOf(AbortSignal);
    expect(tokenCalls).toBe(1);

    // Cached 30m later.
    nowMs += 30 * 60 * 1000;
    expect(await getToken()).toBe("ya29.shared-1");
    expect(tokenCalls).toBe(1);

    // Refreshed within 60s skew window.
    nowMs += 29 * 60 * 1000 + 2_000;
    expect(await getToken()).toBe("ya29.shared-2");
    expect(tokenCalls).toBe(2);

    // Hanging token endpoint aborts via timeoutMs.
    const hangingProvider = createGoogleTokenProvider({
      serviceAccountJson: rawJson,
      scope: "https://www.googleapis.com/auth/playintegrity",
      timeoutMs: 30,
      fetchImpl: (_input, init) =>
        new Promise((_resolve, reject) => {
          init?.signal?.addEventListener("abort", () => {
            reject(init.signal?.reason ?? new Error("aborted"));
          });
        }),
    });
    await expect(hangingProvider()).rejects.toThrow();
  });
});
