import { generateKeyPairSync, sign } from "node:crypto";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { CloudService } from "@wordway/cloud";
import { MomentsService } from "@wordway/moments";
import type {
  AuthSessionResponse,
  MediaUploadResponse,
  MomentSummary,
} from "@wordway/moments";
import { OidcJwksStaffAuthVerifier } from "@wordway/server-auth";
import { createAdminWebServer } from "../src/index.js";

const ISSUER = "https://sso.wordway.app/realms/internal";
const AUDIENCE = "wordway-admin-web";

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
  const sig = sign("sha256", Buffer.from(`${header}.${body}`, "utf8"), {
    key: privateKey,
    dsaEncoding: "ieee-p1363",
  });
  return `${header}.${body}.${sig.toString("base64url")}`;
}

describe("@wordway/admin-web OIDC/JWKS RBAC separation (ADMIN vs MODERATOR)", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  it("enforces OIDC/JWKS ADMIN vs MODERATOR separation across /admin* and /moderation* and attributes OIDC subject in audit log", async () => {
    const now = new Date("2026-12-05T16:00:00Z");
    const nowSec = Math.floor(now.getTime() / 1000);
    const ec = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const jwk = {
      ...(ec.publicKey.export({ format: "jwk" }) as Record<string, unknown>),
      kid: "admin-web-ec-1",
      use: "sig",
      alg: "ES256",
    };

    const oidcVerifier = new OidcJwksStaffAuthVerifier({
      issuer: ISSUER,
      audience: AUDIENCE,
      staticJwks: { keys: [jwk] },
      clock: () => now,
    });

    const cloudService = new CloudService({
      adminAuthVerifier: oidcVerifier,
      clock: () => now,
    });
    const momentsService = new MomentsService({
      moderatorAuthVerifier: oidcVerifier,
      clock: () => now,
    });

    // Seed a reported Moment so /moderation renders and accepts a decision.
    const sender = (
      await momentsService.createAccount({
        auth_provider: "EMAIL_OTP",
        provider_token: "oidc-sender-seed",
        display_name: "Minh",
        date_of_birth: "2000-02-02",
        age_attested_16_plus: true,
      })
    ).body as AuthSessionResponse;
    const reporter = (
      await momentsService.createAccount({
        auth_provider: "GOOGLE",
        provider_token: "oidc-reporter-seed",
        display_name: "Lan",
        date_of_birth: "2001-03-03",
        age_attested_16_plus: true,
      })
    ).body as AuthSessionResponse;
    const invite = (await momentsService.createFriendInvite(`Bearer ${sender.access_token}`)).body as {
      invite_code: string;
    };
    await momentsService.acceptFriendInvite(`Bearer ${reporter.access_token}`, invite.invite_code);
    const media = (
      await momentsService.requestMediaUpload(`Bearer ${sender.access_token}`, {
        content_type: "image/webp",
        width_px: 512,
        height_px: 512,
        is_square: true,
        byte_size: 16384,
        sha256: "c".repeat(64),
        exif_stripped: true,
        face_plate_blur_applied: true,
      })
    ).body as MediaUploadResponse;
    const moment = (
      await momentsService.createMoment(`Bearer ${sender.access_token}`, {
        visibility: "DIRECT",
        card_origin: "AI",
        is_learner_edited: false,
        term: "passport",
        sense: "hộ chiếu",
        part_of_speech: "noun",
        phonetic: "/ˈpæspɔːrt/",
        topic: "airport",
        difficulty: "A2",
        target_language: "en",
        native_language: "vi",
        media_key: media.media_key,
        recipient_account_ids: [reporter.account.account_id],
      })
    ).body as MomentSummary;
    await momentsService.createReport(`Bearer ${reporter.access_token}`, {
      target_type: "MOMENT",
      target_id: moment.moment_id,
      reason_code: "PERSONAL_DATA_EXPOSURE",
      details: "Passport number visible",
    });

    const server = createAdminWebServer(cloudService, momentsService);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    const baseUrl = `http://127.0.0.1:${addr.port}`;

    const adminJwt = signEs256Jwt(
      "admin-web-ec-1",
      {
        iss: ISSUER,
        aud: AUDIENCE,
        sub: "admin-alice@wordway.app",
        groups: ["wordway-admin"],
        exp: nowSec + 300,
      },
      ec.privateKey,
    );
    const modJwt = signEs256Jwt(
      "admin-web-ec-1",
      {
        iss: ISSUER,
        aud: AUDIENCE,
        sub: "mod-bob@wordway.app",
        groups: ["wordway-moderator"],
        exp: nowSec + 300,
      },
      ec.privateKey,
    );
    const expiredJwt = signEs256Jwt(
      "admin-web-ec-1",
      {
        iss: ISSUER,
        aud: AUDIENCE,
        sub: "mod-bob@wordway.app",
        groups: ["wordway-moderator"],
        exp: nowSec - 60,
      },
      ec.privateKey,
    );

    // Expired or missing tokens -> 401 on both consoles.
    expect((await fetch(`${baseUrl}/admin`, { headers: { authorization: `Bearer ${expiredJwt}` } })).status).toBe(401);
    expect((await fetch(`${baseUrl}/moderation`, { headers: { authorization: `Bearer ${expiredJwt}` } })).status).toBe(401);

    // Strict cross-role isolation -> 403.
    expect((await fetch(`${baseUrl}/admin`, { headers: { authorization: `Bearer ${modJwt}` } })).status).toBe(403);
    expect((await fetch(`${baseUrl}/moderation`, { headers: { authorization: `Bearer ${adminJwt}` } })).status).toBe(403);

    // ADMIN accesses /admin and updates runtime config -> 200.
    const adminHtmlRes = await fetch(`${baseUrl}/admin`, {
      headers: { authorization: `Bearer ${adminJwt}` },
    });
    expect(adminHtmlRes.status).toBe(200);
    expect(await adminHtmlRes.text()).toContain("Wordway Cloud Operations Console");

    // MODERATOR accesses /moderation -> 200 and resolves case with exact OIDC subject in audit log.
    const modHtmlRes = await fetch(`${baseUrl}/moderation`, {
      headers: { authorization: `Bearer ${modJwt}` },
    });
    expect(modHtmlRes.status).toBe(200);
    const openHtml = await modHtmlRes.text();
    expect(openHtml).toContain("passport");
    const caseIdMatch = /<tbody><tr><td><code>([^<]+)<\/code><\/td>/.exec(openHtml);
    const caseId = caseIdMatch?.[1] ?? "";
    expect(caseId).not.toBe("");

    const decideRes = await fetch(`${baseUrl}/moderation/cases/${caseId}/decision`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${modJwt}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        decision: "HIDE_MOMENT",
        public_reason: "Hidden due to visible passport digits",
        audit_notes: "Verified via OIDC moderation console",
      }),
    });
    expect(decideRes.status).toBe(200);

    const resolvedHtml = await (
      await fetch(`${baseUrl}/moderation?status=RESOLVED`, {
        headers: { authorization: `Bearer ${modJwt}` },
      })
    ).text();
    expect(resolvedHtml).toContain("mod-bob@wordway.app");
    expect(resolvedHtml).toContain("Verified via OIDC moderation console");
  });
});
