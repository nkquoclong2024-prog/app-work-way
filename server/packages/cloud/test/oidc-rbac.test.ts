import { generateKeyPairSync, sign } from "node:crypto";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { OidcJwksStaffAuthVerifier } from "@wordway/server-auth";
import { CloudService, createCloudHttpServer } from "../src/index.js";

const ISSUER = "https://sso.wordway.app/realms/internal";
const AUDIENCE = "wordway-admin-api";

function b64urlJson(obj: Record<string, unknown>): string {
  return Buffer.from(JSON.stringify(obj), "utf8").toString("base64url");
}

function signEs256Jwt(
  kid: string,
  payload: Record<string, unknown>,
  privateKey: ReturnType<typeof generateKeyPairSync>["privateKey"],
): string {
  const header = b64urlJson({ alg: "ES256", typ: "JWT", kid });
  const body = b64urlJson(payload);
  const proof = sign("sha256", Buffer.from(`${header}.${body}`, "utf8"), {
    key: privateKey,
    dsaEncoding: "ieee-p1363",
  });
  return `${header}.${body}.${proof.toString("base64url")}`;
}

describe("@wordway/cloud HTTP admin route OIDC/RBAC wiring (F-42)", () => {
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

  it("enforces 401/403/200 on /api/cloud/v1/admin/* using @wordway/server-auth OidcJwksStaffAuthVerifier", async () => {
    const ec = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const jwk = {
      ...(ec.publicKey.export({ format: "jwk" }) as Record<string, unknown>),
      kid: "cloud-ec-1",
      use: "sig",
      alg: "ES256",
    };
    const now = new Date("2026-12-05T15:00:00Z");
    const nowSec = Math.floor(now.getTime() / 1000);

    const verifier = new OidcJwksStaffAuthVerifier({
      issuer: ISSUER,
      audience: AUDIENCE,
      staticJwks: { keys: [jwk] },
      clock: () => now,
    });
    const service = new CloudService({ adminAuthVerifier: verifier, clock: () => now });
    const baseUrl = await startServer(service);

    const adminJwt = signEs256Jwt(
      "cloud-ec-1",
      { iss: ISSUER, aud: AUDIENCE, sub: "ops@wordway.app", roles: ["wordway-admin"], exp: nowSec + 300 },
      ec.privateKey,
    );
    const modJwt = signEs256Jwt(
      "cloud-ec-1",
      { iss: ISSUER, aud: AUDIENCE, sub: "mod@wordway.app", roles: ["wordway-moderator"], exp: nowSec + 300 },
      ec.privateKey,
    );

    // Missing or invalid token -> 401
    expect((await fetch(`${baseUrl}/admin/metrics?from_date=2026-12-01&to_date=2026-12-05`)).status).toBe(401);

    // MODERATOR role -> 403 FORBIDDEN (strict PRD §5.4 separation)
    expect(
      (
        await fetch(`${baseUrl}/admin/metrics?from_date=2026-12-01&to_date=2026-12-05`, {
          headers: { authorization: `Bearer ${modJwt}` },
        })
      ).status,
    ).toBe(403);

    // ADMIN role -> 200 on GET metrics and PUT config
    expect(
      (
        await fetch(`${baseUrl}/admin/metrics?from_date=2026-12-01&to_date=2026-12-05`, {
          headers: { authorization: `Bearer ${adminJwt}` },
        })
      ).status,
    ).toBe(200);

    const putRes = await fetch(`${baseUrl}/admin/config`, {
      method: "PUT",
      headers: {
        authorization: `Bearer ${adminJwt}`,
        "idempotency-key": "cloud-oidc-cfg-1",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        ...service.getCurrentRuntimeConfig().config,
        default_daily_asks: 42,
      }),
    });
    expect(putRes.status).toBe(200);
  });
});
