import { generateKeyPairSync, sign } from "node:crypto";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import {
  CloudService,
  createCloudHttpServer,
  OidcJwksAdminAuthVerifier,
} from "../src/index.js";

const ISSUER = "https://sso.wordway.app/realms/internal";
const AUDIENCE = "wordway-admin-api";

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
  const signingInput = Buffer.from(`${header}.${body}`, "utf8");
  const sig =
    alg === "ES256"
      ? sign("sha256", signingInput, { key: privateKey, dsaEncoding: "ieee-p1363" })
      : sign("sha256", signingInput, privateKey);
  return `${header}.${body}.${sig.toString("base64url")}`;
}

describe("@wordway/cloud OidcJwksAdminAuthVerifier over HTTP (F-42)", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  async function startServer(service: CloudService): Promise<string> {
    const server = createCloudHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    return `http://127.0.0.1:${addr.port}/api/cloud/v1`;
  }

  it("verifies RS256 and ES256 JWTs against remote JWKS with key rotation, claim checks, and ADMIN vs MODERATOR RBAC", async () => {
    const rsa1 = generateKeyPairSync("rsa", { modulusLength: 2048 });
    const ec1 = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const rsa2 = generateKeyPairSync("rsa", { modulusLength: 2048 });

    const rsa1Jwk = { ...(rsa1.publicKey.export({ format: "jwk" }) as Record<string, unknown>), kid: "rsa-k1", use: "sig", alg: "RS256" };
    const ec1Jwk = { ...(ec1.publicKey.export({ format: "jwk" }) as Record<string, unknown>), kid: "ec-k1", use: "sig", alg: "ES256" };
    const rsa2Jwk = { ...(rsa2.publicKey.export({ format: "jwk" }) as Record<string, unknown>), kid: "rsa-k2", use: "sig", alg: "RS256" };

    let activeKeys: Record<string, unknown>[] = [rsa1Jwk, ec1Jwk];
    let jwksFetchCount = 0;

    const fakeFetch: typeof fetch = async () => {
      jwksFetchCount += 1;
      return new Response(JSON.stringify({ keys: activeKeys }), {
        status: 200,
        headers: { "content-type": "application/json" },
      });
    };

    const now = new Date("2026-12-05T15:00:00Z");
    const nowSec = Math.floor(now.getTime() / 1000);

    const verifier = new OidcJwksAdminAuthVerifier({
      issuer: ISSUER,
      audience: AUDIENCE,
      jwksUri: "https://sso.wordway.app/.well-known/jwks.json",
      fetchImpl: fakeFetch,
      clock: () => now,
    });
    const baseUrl = await startServer(
      new CloudService({ adminAuthVerifier: verifier, clock: () => now }),
    );

    // 1) Valid RS256 ADMIN JWT via role claim -> 200.
    const adminRs256 = signJwt(
      "RS256",
      "rsa-k1",
      {
        iss: ISSUER,
        aud: AUDIENCE,
        sub: "ops-lead@wordway.app",
        role: "ADMIN",
        exp: nowSec + 300,
      },
      rsa1.privateKey,
    );
    const okRsa = await fetch(
      `${baseUrl}/admin/metrics?from_date=2026-12-01&to_date=2026-12-10`,
      { headers: { authorization: `Bearer ${adminRs256}` } },
    );
    expect(okRsa.status).toBe(200);
    expect(jwksFetchCount).toBe(1);

    // 2) Valid ES256 ADMIN JWT via groups claim (reuses cached JWKS without extra fetch) -> 200.
    const adminEs256 = signJwt(
      "ES256",
      "ec-k1",
      {
        iss: ISSUER,
        aud: [AUDIENCE, "other-client"],
        sub: "user-123",
        email: "sre@wordway.app",
        groups: ["staff", "wordway-admin"],
        exp: nowSec + 300,
      },
      ec1.privateKey,
    );
    const okEc = await fetch(
      `${baseUrl}/admin/metrics?from_date=2026-12-01&to_date=2026-12-10`,
      { headers: { authorization: `Bearer ${adminEs256}` } },
    );
    expect(okEc.status).toBe(200);
    expect(jwksFetchCount).toBe(1);

    // 3) Valid ES256 MODERATOR JWT is authenticated cleanly but rejected 403 on ADMIN-only Cloud route.
    const modEs256 = signJwt(
      "ES256",
      "ec-k1",
      {
        iss: ISSUER,
        aud: AUDIENCE,
        sub: "mod@wordway.app",
        groups: ["wordway-moderator"],
        exp: nowSec + 300,
      },
      ec1.privateKey,
    );
    const modForbidden = await fetch(
      `${baseUrl}/admin/metrics?from_date=2026-12-01&to_date=2026-12-10`,
      { headers: { authorization: `Bearer ${modEs256}` } },
    );
    expect(modForbidden.status).toBe(403);

    // 4) Key rotation: new kid rsa-k2 triggers a forced JWKS refresh and succeeds -> 200.
    activeKeys = [rsa1Jwk, ec1Jwk, rsa2Jwk];
    const rotatedJwt = signJwt(
      "RS256",
      "rsa-k2",
      {
        iss: ISSUER,
        aud: AUDIENCE,
        sub: "ops-rotated@wordway.app",
        role: "ADMIN",
        exp: nowSec + 300,
      },
      rsa2.privateKey,
    );
    const okRotated = await fetch(
      `${baseUrl}/admin/metrics?from_date=2026-12-01&to_date=2026-12-10`,
      { headers: { authorization: `Bearer ${rotatedJwt}` } },
    );
    expect(okRotated.status).toBe(200);
    expect(jwksFetchCount).toBe(2);

    // 5) Security rejections -> 401:
    //    expired, wrong iss, wrong aud, alg=none, unprivileged group, dual-role conflict, tampered sig.
    const expiredJwt = signJwt(
      "RS256",
      "rsa-k1",
      { iss: ISSUER, aud: AUDIENCE, sub: "ops@wordway.app", role: "ADMIN", exp: nowSec - 120 },
      rsa1.privateKey,
    );
    const wrongIssJwt = signJwt(
      "RS256",
      "rsa-k1",
      { iss: "https://evil.example.com", aud: AUDIENCE, sub: "ops@wordway.app", role: "ADMIN", exp: nowSec + 300 },
      rsa1.privateKey,
    );
    const wrongAudJwt = signJwt(
      "RS256",
      "rsa-k1",
      { iss: ISSUER, aud: "wrong-audience", sub: "ops@wordway.app", role: "ADMIN", exp: nowSec + 300 },
      rsa1.privateKey,
    );
    const algNoneJwt = `${b64urlJson({ alg: "none", typ: "JWT" })}.${b64urlJson({
      iss: ISSUER,
      aud: AUDIENCE,
      sub: "ops@wordway.app",
      role: "ADMIN",
      exp: nowSec + 300,
    })}.`;
    const noRoleJwt = signJwt(
      "ES256",
      "ec-k1",
      { iss: ISSUER, aud: AUDIENCE, sub: "viewer@wordway.app", groups: ["readonly"], exp: nowSec + 300 },
      ec1.privateKey,
    );
    const dualRoleJwt = signJwt(
      "ES256",
      "ec-k1",
      {
        iss: ISSUER,
        aud: AUDIENCE,
        sub: "conflict@wordway.app",
        groups: ["wordway-admin", "wordway-moderator"],
        exp: nowSec + 300,
      },
      ec1.privateKey,
    );
    const tamperedJwt = `${adminRs256.slice(0, -4)}AAAA`;

    for (const badJwt of [
      expiredJwt,
      wrongIssJwt,
      wrongAudJwt,
      algNoneJwt,
      noRoleJwt,
      dualRoleJwt,
      tamperedJwt,
    ]) {
      const res = await fetch(
        `${baseUrl}/admin/metrics?from_date=2026-12-01&to_date=2026-12-10`,
        { headers: { authorization: `Bearer ${badJwt}` } },
      );
      expect(res.status).toBe(401);
    }
  });
});
