import { createSign, generateKeyPairSync, sign } from "node:crypto";
import net from "node:net";
import tls from "node:tls";
import { describe, expect, it } from "vitest";
import { OidcJwksStaffAuthVerifier } from "@wordway/server-auth";
import {
  AppleIdTokenVerifier,
  buildMomentsServiceFromEnv,
  createMomentsHttpServer,
  EmailOtpProvider,
  GoogleIdTokenVerifier,
  InMemoryMomentsRepository,
  MomentsService,
  ProductionProviderTokenVerifier,
  ResendEmailOtpSender,
  SmtpEmailOtpSender,
  createDefaultProviderTokenVerifier,
} from "../src/index.js";
import type { SmtpMailMessage } from "../src/index.js";
import { generateSelfSignedTestCert } from "./helpers/self-signed-cert.js";

function base64UrlEncode(input: Buffer | string): string {
  return Buffer.from(input).toString("base64url");
}

function createRsaSigner(kid: string) {
  const { privateKey, publicKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
  const jwk = {
    ...(publicKey.export({ format: "jwk" }) as Record<string, unknown>),
    kid,
    use: "sig",
    alg: "RS256",
  };
  const signJwt = (payload: Record<string, unknown>, headerOverrides: Record<string, unknown> = {}) => {
    const header = { alg: "RS256", typ: "JWT", kid, ...headerOverrides };
    const signingInput = `${base64UrlEncode(JSON.stringify(header))}.${base64UrlEncode(JSON.stringify(payload))}`;
    const signer = createSign("RSA-SHA256");
    signer.update(signingInput);
    signer.end();
    const signature = signer.sign(privateKey);
    return `${signingInput}.${base64UrlEncode(signature)}`;
  };
  return { jwk, signJwt };
}

describe("Seam C: Production Auth Providers (Email OTP, Google JWKS, Apple JWKS)", () => {
  it("EmailOtpProvider delivers via ResendEmailOtpSender, hashes OTP at rest, enforces 10-min TTL, 5-attempt lockout, and single-use replay rejection", async () => {
    let nowMs = Date.parse("2026-12-05T10:00:00Z");
    const repo = new InMemoryMomentsRepository();
    const sentRequests: Array<{ url: string; auth: string | null; body: Record<string, unknown> }> =
      [];

    const resendSender = new ResendEmailOtpSender({
      apiKey: "re_live_secret_key_12345",
      fromAddress: "no-reply@wordway.app",
      fetchFn: async (input, init) => {
        const headers = new Headers(init?.headers);
        sentRequests.push({
          url: String(input),
          auth: headers.get("authorization"),
          body: JSON.parse(String(init?.body ?? "{}")) as Record<string, unknown>,
        });
        return new Response(JSON.stringify({ id: "email_123" }), { status: 200 });
      },
    });

    const otpProvider = new EmailOtpProvider({
      sender: resendSender,
      store: repo,
      clock: () => new Date(nowMs),
      pepper: "prod-otp-pepper-xyz",
    });

    // Request OTP
    const challenge = await otpProvider.requestOtp("Lan.Nguyen@Wordway.App");
    expect(challenge.challenge_id).toMatch(/^[0-9a-f-]{36}$/i);
    expect(challenge.expires_at_utc).toBe("2026-12-05T10:10:00.000Z");
    expect(sentRequests).toHaveLength(1);
    expect(sentRequests[0]?.url).toBe("https://api.resend.com/emails");
    expect(sentRequests[0]?.auth).toBe("Bearer re_live_secret_key_12345");
    expect(sentRequests[0]?.body["to"]).toEqual(["lan.nguyen@wordway.app"]);

    const textBody = String(sentRequests[0]?.body["text"] ?? "");
    const codeMatch = /\b(\d{6})\b/.exec(textBody);
    expect(codeMatch?.[1]).toBeDefined();
    const issuedCode = codeMatch?.[1] ?? "";

    // Stored record contains hash, never plaintext code
    const stored = await repo.findLatestActiveEmailOtpChallenge("lan.nguyen@wordway.app");
    expect(stored?.otpHash).toMatch(/^[0-9a-f]{64}$/);
    expect(stored?.otpHash).not.toContain(issuedCode);

    // 4 wrong attempts allowed, 5th wrong attempt locks out even the right code
    const wrongCode = issuedCode === "000000" ? "999999" : "000000";
    for (let i = 0; i < 5; i += 1) {
      expect(await otpProvider.verifyToken(`lan.nguyen@wordway.app:${wrongCode}`)).toBeNull();
    }
    expect(await otpProvider.verifyToken(`lan.nguyen@wordway.app:${issuedCode}`)).toBeNull();

    // New challenge succeeds once and rejects replay
    await otpProvider.requestOtp("lan.nguyen@wordway.app");
    const secondText = String(sentRequests[1]?.body["text"] ?? "");
    const secondCode = /\b(\d{6})\b/.exec(secondText)?.[1] ?? "";
    const verified = await otpProvider.verifyToken(`lan.nguyen@wordway.app:${secondCode}`);
    expect(verified).toEqual({
      provider: "EMAIL_OTP",
      subject: "email:lan.nguyen@wordway.app",
    });
    expect(await otpProvider.verifyToken(`lan.nguyen@wordway.app:${secondCode}`)).toBeNull();

    // Expired challenge (> 10 minutes) is rejected
    await otpProvider.requestOtp("minh@wordway.app");
    const thirdText = String(sentRequests[2]?.body["text"] ?? "");
    const thirdCode = /\b(\d{6})\b/.exec(thirdText)?.[1] ?? "";
    nowMs += 10 * 60 * 1000 + 1;
    expect(await otpProvider.verifyToken(`minh@wordway.app:${thirdCode}`)).toBeNull();
  });

  it("EmailOtpProvider consumes OTP atomically on concurrent replay and rejects missing/weak pepper in production", async () => {
    const nowMs = Date.parse("2026-12-05T10:00:00Z");
    const repo = new InMemoryMomentsRepository();
    const issuedCodes: string[] = [];
    const resendSignals: Array<AbortSignal | null | undefined> = [];

    const resendSender = new ResendEmailOtpSender({
      apiKey: "re_live_secret_key_12345",
      fromAddress: "no-reply@wordway.app",
      fetchFn: async (_input, init) => {
        resendSignals.push(init?.signal);
        const body = JSON.parse(String(init?.body ?? "{}")) as { text?: string };
        const code = /\b(\d{6})\b/.exec(body.text ?? "")?.[1];
        if (code) issuedCodes.push(code);
        return new Response(JSON.stringify({ id: "email_ok" }), { status: 200 });
      },
    });

    // Production EmailOtpProvider fails closed when pepper is omitted or too short
    expect(
      () =>
        new EmailOtpProvider({
          sender: resendSender,
          store: repo,
          nodeEnv: "production",
        }),
    ).toThrow(/WORDWAY_EMAIL_OTP_PEPPER|pepper/i);
    expect(
      () =>
        new EmailOtpProvider({
          sender: resendSender,
          store: repo,
          pepper: "short-pepper",
          wordwayEnv: "production",
        }),
    ).toThrow(/WORDWAY_EMAIL_OTP_PEPPER|pepper/i);

    const otpProvider = new EmailOtpProvider({
      sender: resendSender,
      store: repo,
      clock: () => new Date(nowMs),
      pepper: "prod-strong-otp-pepper-0123456789",
      nodeEnv: "production",
    });

    await otpProvider.requestOtp("race@wordway.app");
    expect(resendSignals[0]).toBeInstanceOf(AbortSignal);
    const code = issuedCodes[0] ?? "";
    expect(code).toHaveLength(6);

    // Concurrent replay: two simultaneous verifyToken calls yield strictly one winner
    const [first, second] = await Promise.all([
      otpProvider.verifyToken(`race@wordway.app:${code}`),
      otpProvider.verifyToken(`race@wordway.app:${code}`),
    ]);
    const winners = [first, second].filter((item) => item !== null);
    expect(winners).toHaveLength(1);
    expect(winners[0]).toEqual({ provider: "EMAIL_OTP", subject: "email:race@wordway.app" });
  });

  it("SmtpEmailOtpSender delivers OTP messages through injectable SMTP transport", async () => {
    const delivered: SmtpMailMessage[] = [];
    const smtpSender = new SmtpEmailOtpSender({
      fromAddress: "auth@wordway.app",
      transport: {
        async sendMail(msg) {
          delivered.push(msg);
        },
      },
    });
    await smtpSender.sendOtp({
      email: "hoa@wordway.app",
      code: "482910",
      expiresInMinutes: 10,
    });
    expect(delivered).toHaveLength(1);
    expect(delivered[0]?.from).toBe("auth@wordway.app");
    expect(delivered[0]?.to).toBe("hoa@wordway.app");
    expect(delivered[0]?.text).toContain("482910");
    expect(delivered[0]?.text).toContain("10");
  });

  it("GoogleIdTokenVerifier verifies RS256 ID tokens against Google JWKS and enforces aud, iss, exp, email_verified, and kid rotation", async () => {
    const nowSec = Math.floor(Date.parse("2026-12-05T10:00:00Z") / 1000);
    const key1 = createRsaSigner("google-kid-1");
    const key2 = createRsaSigner("google-kid-2");
    const attacker = createRsaSigner("google-kid-1");

    let activeJwks = [key1.jwk];
    let fetchCalls = 0;

    const verifier = new GoogleIdTokenVerifier({
      clientIds: ["wordway-android.apps.googleusercontent.com", "wordway-ios.apps.googleusercontent.com"],
      clock: () => new Date(nowSec * 1000),
      fetchFn: async (url) => {
        expect(String(url)).toBe("https://www.googleapis.com/oauth2/v3/certs");
        fetchCalls += 1;
        return new Response(JSON.stringify({ keys: activeJwks }), { status: 200 });
      },
    });

    const validJwt = key1.signJwt({
      iss: "https://accounts.google.com",
      aud: "wordway-android.apps.googleusercontent.com",
      sub: "109876543210",
      email: "lan@gmail.com",
      email_verified: true,
      exp: nowSec + 300,
    });
    expect(await verifier.verifyIdToken(validJwt)).toEqual({
      provider: "GOOGLE",
      subject: "google:109876543210",
    });
    expect(fetchCalls).toBe(1);

    // Cached JWKS reused on subsequent verification
    expect(await verifier.verifyIdToken(validJwt)).not.toBeNull();
    expect(fetchCalls).toBe(1);

    // Wrong aud rejected
    expect(
      await verifier.verifyIdToken(
        key1.signJwt({
          iss: "https://accounts.google.com",
          aud: "other-app.apps.googleusercontent.com",
          sub: "109876543210",
          email_verified: true,
          exp: nowSec + 300,
        }),
      ),
    ).toBeNull();

    // Wrong iss rejected
    expect(
      await verifier.verifyIdToken(
        key1.signJwt({
          iss: "https://evil.example.com",
          aud: "wordway-android.apps.googleusercontent.com",
          sub: "109876543210",
          email_verified: true,
          exp: nowSec + 300,
        }),
      ),
    ).toBeNull();

    // Expired token rejected
    expect(
      await verifier.verifyIdToken(
        key1.signJwt({
          iss: "https://accounts.google.com",
          aud: "wordway-android.apps.googleusercontent.com",
          sub: "109876543210",
          email_verified: true,
          exp: nowSec - 1,
        }),
      ),
    ).toBeNull();

    // Unverified email rejected
    expect(
      await verifier.verifyIdToken(
        key1.signJwt({
          iss: "https://accounts.google.com",
          aud: "wordway-android.apps.googleusercontent.com",
          sub: "109876543210",
          email_verified: false,
          exp: nowSec + 300,
        }),
      ),
    ).toBeNull();

    // Forged signature with different RSA key rejected
    expect(
      await verifier.verifyIdToken(
        attacker.signJwt({
          iss: "https://accounts.google.com",
          aud: "wordway-android.apps.googleusercontent.com",
          sub: "109876543210",
          email_verified: true,
          exp: nowSec + 300,
        }),
      ),
    ).toBeNull();

    // Key rotation: unknown kid triggers JWKS refresh and succeeds
    activeJwks = [key1.jwk, key2.jwk];
    const rotatedJwt = key2.signJwt({
      iss: "accounts.google.com",
      aud: "wordway-ios.apps.googleusercontent.com",
      sub: "200000000001",
      email_verified: true,
      exp: nowSec + 300,
    });
    expect(await verifier.verifyIdToken(rotatedJwt)).toEqual({
      provider: "GOOGLE",
      subject: "google:200000000001",
    });
    expect(fetchCalls).toBe(2);
  });

  it("Rs256JwksVerifier enforces AbortSignal timeout and 30s forced-refresh cooldown on repeated unknown kids", async () => {
    let nowMs = Date.parse("2026-12-05T10:00:00Z");
    const key1 = createRsaSigner("google-cool-1");
    const unknown1 = createRsaSigner("unknown-kid-a");
    const unknown2 = createRsaSigner("unknown-kid-b");
    let fetchCalls = 0;
    const seenSignals: Array<AbortSignal | null | undefined> = [];

    const verifier = new GoogleIdTokenVerifier({
      clientIds: ["wordway-client"],
      clock: () => new Date(nowMs),
      fetchFn: async (_url, init) => {
        fetchCalls += 1;
        seenSignals.push(init?.signal);
        return new Response(JSON.stringify({ keys: [key1.jwk] }), { status: 200 });
      },
    });

    const nowSec = Math.floor(nowMs / 1000);
    const validJwt = key1.signJwt({
      iss: "https://accounts.google.com",
      aud: "wordway-client",
      sub: "user-1",
      email_verified: true,
      exp: nowSec + 600,
    });
    expect(await verifier.verifyIdToken(validJwt)).not.toBeNull();
    expect(fetchCalls).toBe(1);
    expect(seenSignals[0]).toBeInstanceOf(AbortSignal);

    // First unknown kid triggers one forced refresh
    const bad1 = unknown1.signJwt({
      iss: "https://accounts.google.com",
      aud: "wordway-client",
      sub: "user-2",
      email_verified: true,
      exp: nowSec + 600,
    });
    expect(await verifier.verifyIdToken(bad1)).toBeNull();
    expect(fetchCalls).toBe(2);

    // Repeated unknown kids within 30s cooldown MUST NOT hit JWKS again
    nowMs += 10_000;
    const bad2 = unknown2.signJwt({
      iss: "https://accounts.google.com",
      aud: "wordway-client",
      sub: "user-3",
      email_verified: true,
      exp: nowSec + 600,
    });
    expect(await verifier.verifyIdToken(bad2)).toBeNull();
    expect(fetchCalls).toBe(2);

    // After 30s cooldown elapses, a forced refresh is permitted again
    nowMs += 25_000;
    expect(await verifier.verifyIdToken(bad2)).toBeNull();
    expect(fetchCalls).toBe(3);
  });

  it("AppleIdTokenVerifier verifies RS256 ID tokens against Apple JWKS and enforces aud=bundleId, iss=https://appleid.apple.com, and exp", async () => {
    const nowSec = Math.floor(Date.parse("2026-12-05T10:00:00Z") / 1000);
    const appleKey = createRsaSigner("apple-kid-1");

    const verifier = new AppleIdTokenVerifier({
      bundleId: "com.wordway.app",
      clock: () => new Date(nowSec * 1000),
      fetchFn: async (url) => {
        expect(String(url)).toBe("https://appleid.apple.com/auth/keys");
        return new Response(JSON.stringify({ keys: [appleKey.jwk] }), { status: 200 });
      },
    });

    const validJwt = appleKey.signJwt({
      iss: "https://appleid.apple.com",
      aud: "com.wordway.app",
      sub: "001234.abcdef123456.0789",
      exp: nowSec + 600,
    });
    expect(await verifier.verifyIdToken(validJwt)).toEqual({
      provider: "APPLE",
      subject: "apple:001234.abcdef123456.0789",
    });

    // Wrong bundleId aud rejected
    expect(
      await verifier.verifyIdToken(
        appleKey.signJwt({
          iss: "https://appleid.apple.com",
          aud: "com.other.app",
          sub: "001234.abcdef123456.0789",
          exp: nowSec + 600,
        }),
      ),
    ).toBeNull();

    // Wrong issuer rejected
    expect(
      await verifier.verifyIdToken(
        appleKey.signJwt({
          iss: "https://accounts.google.com",
          aud: "com.wordway.app",
          sub: "001234.abcdef123456.0789",
          exp: nowSec + 600,
        }),
      ),
    ).toBeNull();

    // Expired token rejected
    expect(
      await verifier.verifyIdToken(
        appleKey.signJwt({
          iss: "https://appleid.apple.com",
          aud: "com.wordway.app",
          sub: "001234.abcdef123456.0789",
          exp: nowSec - 10,
        }),
      ),
    ).toBeNull();
  });

  it("ProductionProviderTokenVerifier combines all 3 providers and rejects synthetic dev tokens unconditionally when NODE_ENV=production", async () => {
    const nowSec = Math.floor(Date.parse("2026-12-05T10:00:00Z") / 1000);
    const repo = new InMemoryMomentsRepository();
    const googleKey = createRsaSigner("g-prod-1");
    const appleKey = createRsaSigner("a-prod-1");

    const otpCodes: string[] = [];
    const emailOtpProvider = new EmailOtpProvider({
      store: repo,
      clock: () => new Date(nowSec * 1000),
      sender: {
        async sendOtp({ code }) {
          otpCodes.push(code);
        },
      },
    });
    const googleVerifier = new GoogleIdTokenVerifier({
      clientIds: ["wordway-prod-client"],
      clock: () => new Date(nowSec * 1000),
      fetchFn: async () => new Response(JSON.stringify({ keys: [googleKey.jwk] }), { status: 200 }),
    });
    const appleVerifier = new AppleIdTokenVerifier({
      bundleId: "com.wordway.app",
      clock: () => new Date(nowSec * 1000),
      fetchFn: async () => new Response(JSON.stringify({ keys: [appleKey.jwk] }), { status: 200 }),
    });

    const combined = new ProductionProviderTokenVerifier({
      emailOtpProvider,
      googleVerifier,
      appleVerifier,
      nodeEnv: "production",
    });

    // Synthetic dev tokens are unconditionally rejected across all providers
    expect(await combined.verify("EMAIL_OTP", "dev-alice-token")).toBeNull();
    expect(await combined.verify("GOOGLE", "dev-google-token")).toBeNull();
    expect(await combined.verify("APPLE", "dev-apple-token")).toBeNull();

    // Default synthetic verifier also refuses tokens when NODE_ENV=production
    const defaultInProd = createDefaultProviderTokenVerifier({ nodeEnv: "production" });
    expect(defaultInProd.verify("EMAIL_OTP", "dev-alice-token")).toBeNull();
    expect(defaultInProd.verify("GOOGLE", "any-synthetic-token")).toBeNull();

    // WORDWAY_ENV=production alone also refuses synthetic dev tokens unconditionally
    const prevWordwayEnv = process.env["WORDWAY_ENV"];
    process.env["WORDWAY_ENV"] = "production";
    try {
      const defaultUnderWordwayProd = createDefaultProviderTokenVerifier();
      expect(defaultUnderWordwayProd.verify("EMAIL_OTP", "dev-alice-token")).toBeNull();
      expect(defaultUnderWordwayProd.verify("GOOGLE", "any-synthetic-token")).toBeNull();

      const combinedUnderWordwayProd = new ProductionProviderTokenVerifier({
        emailOtpProvider,
        googleVerifier,
        appleVerifier,
      });
      expect(await combinedUnderWordwayProd.verify("EMAIL_OTP", "dev-alice-token")).toBeNull();
    } finally {
      if (prevWordwayEnv === undefined) {
        delete process.env["WORDWAY_ENV"];
      } else {
        process.env["WORDWAY_ENV"] = prevWordwayEnv;
      }
    }

    // Valid tokens work through ProductionProviderTokenVerifier
    await emailOtpProvider.requestOtp("prod@wordway.app");
    expect(await combined.verify("EMAIL_OTP", `prod@wordway.app:${otpCodes[0] ?? ""}`)).toEqual({
      provider: "EMAIL_OTP",
      subject: "email:prod@wordway.app",
    });
    expect(
      await combined.verify(
        "GOOGLE",
        googleKey.signJwt({
          iss: "https://accounts.google.com",
          aud: "wordway-prod-client",
          sub: "g-user-1",
          email_verified: true,
          exp: nowSec + 300,
        }),
      ),
    ).toEqual({
      provider: "GOOGLE",
      subject: "google:g-user-1",
    });
    expect(
      await combined.verify(
        "APPLE",
        appleKey.signJwt({
          iss: "https://appleid.apple.com",
          aud: "com.wordway.app",
          sub: "a-user-1",
          exp: nowSec + 300,
        }),
      ),
    ).toEqual({
      provider: "APPLE",
      subject: "apple:a-user-1",
    });
  });

  it("wires @wordway/server-auth OidcJwksStaffAuthVerifier end-to-end through Moments HTTP server + buildMomentsServiceFromEnv", async () => {
    const now = new Date("2026-12-05T15:00:00Z");
    const nowSec = Math.floor(now.getTime() / 1000);
    const rsa = createRsaSigner("mod-rsa-1");
    const ec = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const ecJwk = {
      ...(ec.publicKey.export({ format: "jwk" }) as Record<string, unknown>),
      kid: "mod-ec-1",
      use: "sig",
      alg: "ES256",
    };

    const signEs256 = (payload: Record<string, unknown>) => {
      const header = base64UrlEncode(JSON.stringify({ alg: "ES256", typ: "JWT", kid: "mod-ec-1" }));
      const body = base64UrlEncode(JSON.stringify(payload));
      const sig = sign("sha256", Buffer.from(`${header}.${body}`, "utf8"), {
        key: ec.privateKey,
        dsaEncoding: "ieee-p1363",
      }).toString("base64url");
      return `${header}.${body}.${sig}`;
    };

    const issuer = "https://sso.wordway.app/realms/internal";
    const audience = "wordway-moderation";
    const verifier = new OidcJwksStaffAuthVerifier({
      issuer,
      audience,
      staticJwks: { keys: [rsa.jwk, ecJwk] },
      moderatorRoles: ["wordway-moderator", "trust-safety"],
      clock: () => now,
    });

    const validEs256Mod = signEs256({
      iss: issuer,
      aud: [audience, "other-aud"],
      email: "mod-es256@wordway.app",
      sub: "sub-2",
      groups: ["trust-safety"],
      exp: nowSec + 300,
    });
    const adminOnlyJwt = signEs256({
      iss: issuer,
      aud: audience,
      sub: "admin@wordway.app",
      groups: ["wordway-admin"],
      exp: nowSec + 300,
    });
    const expiredJwt = signEs256({
      iss: issuer,
      aud: audience,
      sub: "expired@wordway.app",
      groups: ["trust-safety"],
      exp: nowSec - 60,
    });

    const httpService = new MomentsService({
      moderatorAuthVerifier: verifier,
      clock: () => now,
    });
    const server = createMomentsHttpServer(httpService);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as net.AddressInfo;
    try {
      const baseUrl = `http://127.0.0.1:${addr.port}/api/moments/v1`;
      const modRes = await fetch(`${baseUrl}/admin/moderation-cases?status=OPEN`, {
        headers: { authorization: `Bearer ${validEs256Mod}` },
      });
      expect(modRes.status).toBe(200);

      // ADMIN role is authenticated but rejected 403 FORBIDDEN on moderation queue
      const adminRes = await fetch(`${baseUrl}/admin/moderation-cases?status=OPEN`, {
        headers: { authorization: `Bearer ${adminOnlyJwt}` },
      });
      expect(adminRes.status).toBe(403);

      // Expired / invalid token -> 401
      const expiredRes = await fetch(`${baseUrl}/admin/moderation-cases?status=OPEN`, {
        headers: { authorization: `Bearer ${expiredJwt}` },
      });
      expect(expiredRes.status).toBe(401);
    } finally {
      await new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve())));
    }

    // buildMomentsServiceFromEnv wires OidcJwksStaffAuthVerifier cleanly with injected clock
    const envService = buildMomentsServiceFromEnv(
      {
        WORDWAY_OIDC_ISSUER: issuer,
        WORDWAY_OIDC_AUDIENCE: audience,
        WORDWAY_OIDC_JWKS_JSON: JSON.stringify({ keys: [rsa.jwk, ecJwk] }),
        WORDWAY_OIDC_MODERATOR_ROLES: "trust-safety",
      },
      { clock: () => now },
    );
    const envHttp = createMomentsHttpServer(envService);
    await new Promise<void>((resolve) => envHttp.listen(0, "127.0.0.1", resolve));
    const envAddr = envHttp.address() as net.AddressInfo;
    try {
      const freshJwt = rsa.signJwt({
        iss: issuer,
        aud: audience,
        sub: "env-mod@wordway.app",
        groups: ["trust-safety"],
        exp: nowSec + 300,
      });
      const res = await fetch(
        `http://127.0.0.1:${envAddr.port}/api/moments/v1/admin/moderation-cases?status=OPEN`,
        { headers: { authorization: `Bearer ${freshJwt}` } },
      );
      expect(res.status).toBe(200);
    } finally {
      await new Promise<void>((resolve, reject) => envHttp.close((e) => (e ? reject(e) : resolve())));
    }
  });

  it("SmtpEmailOtpSender upgrades TCP via STARTTLS before AUTH LOGIN and refuses cleartext AUTH unless allowInsecureCleartext is set", async () => {
    const { keyPem, certPem } = generateSelfSignedTestCert("127.0.0.1");

    const plainCommands: string[] = [];
    const tlsCommands: string[] = [];

    const startTlsServer = net.createServer((rawSocket) => {
      rawSocket.on("error", () => {});
      rawSocket.write("220 smtp.wordway.test ESMTP\r\n");
      let buf = "";
      let inData = false;
      const attachLineReader = (sock: net.Socket | tls.TLSSocket, isTls: boolean) => {
        sock.on("data", (chunk: Buffer) => {
          buf += chunk.toString("utf8");
          let idx = buf.indexOf("\r\n");
          while (idx >= 0) {
            const line = buf.slice(0, idx);
            buf = buf.slice(idx + 2);
            if (inData) {
              if (line === ".") {
                inData = false;
                sock.write("250 OK queued\r\n");
              }
            } else {
              if (isTls) {
                tlsCommands.push(line);
              } else {
                plainCommands.push(line);
              }
              if (line.startsWith("EHLO")) {
                sock.write(isTls ? "250-smtp.wordway.test\r\n250 AUTH LOGIN\r\n" : "250-smtp.wordway.test\r\n250 STARTTLS\r\n");
              } else if (line === "STARTTLS") {
                sock.removeAllListeners("data");
                buf = "";
                sock.write("220 Ready to start TLS\r\n");
                const tlsSock = new tls.TLSSocket(rawSocket, {
                  isServer: true,
                  key: keyPem,
                  cert: certPem,
                });
                tlsSock.on("error", () => {});
                attachLineReader(tlsSock, true);
                return;
              } else if (line === "AUTH LOGIN") {
                sock.write("334 VXNlcm5hbWU6\r\n");
              } else if (line === Buffer.from("smtp-user").toString("base64")) {
                sock.write("334 UGFzc3dvcmQ6\r\n");
              } else if (line === Buffer.from("smtp-secret-pass").toString("base64")) {
                sock.write("235 Authentication successful\r\n");
              } else if (line.startsWith("MAIL FROM:") || line.startsWith("RCPT TO:")) {
                sock.write("250 OK\r\n");
              } else if (line === "DATA") {
                inData = true;
                sock.write("354 End data with <CR><LF>.<CR><LF>\r\n");
              } else if (line === "QUIT") {
                sock.write("221 Bye\r\n");
                sock.end();
              }
            }
            idx = buf.indexOf("\r\n");
          }
        });
      };
      attachLineReader(rawSocket, false);
    });

    const noStartTlsPlainCommands: string[] = [];
    const noStartTlsServer = net.createServer((sock) => {
      sock.on("error", () => {});
      sock.write("220 plain.wordway.test ESMTP\r\n");
      let buf = "";
      let inData = false;
      sock.on("data", (chunk: Buffer) => {
        buf += chunk.toString("utf8");
        let idx = buf.indexOf("\r\n");
        while (idx >= 0) {
          const line = buf.slice(0, idx);
          buf = buf.slice(idx + 2);
          if (inData) {
            if (line === ".") {
              inData = false;
              sock.write("250 OK\r\n");
            }
          } else {
            noStartTlsPlainCommands.push(line);
            if (line.startsWith("EHLO")) {
              sock.write("250 plain.wordway.test\r\n");
            } else if (line === "STARTTLS") {
              sock.write("502 STARTTLS not implemented\r\n");
            } else if (line === "AUTH LOGIN") {
              sock.write("334 VXNlcm5hbWU6\r\n");
            } else if (line === Buffer.from("smtp-user").toString("base64")) {
              sock.write("334 UGFzc3dvcmQ6\r\n");
            } else if (line === Buffer.from("smtp-secret-pass").toString("base64")) {
              sock.write("235 OK\r\n");
            } else if (line.startsWith("MAIL FROM:") || line.startsWith("RCPT TO:")) {
              sock.write("250 OK\r\n");
            } else if (line === "DATA") {
              inData = true;
              sock.write("354 Go ahead\r\n");
            } else if (line === "QUIT") {
              sock.write("221 Bye\r\n");
              sock.end();
            }
          }
          idx = buf.indexOf("\r\n");
        }
      });
    });

    await new Promise<void>((resolve) => startTlsServer.listen(0, "127.0.0.1", resolve));
    await new Promise<void>((resolve) => noStartTlsServer.listen(0, "127.0.0.1", resolve));
    const startTlsPort = (startTlsServer.address() as net.AddressInfo).port;
    const noStartTlsPort = (noStartTlsServer.address() as net.AddressInfo).port;

    try {
      // 1. STARTTLS upgrade succeeds: EHLO -> STARTTLS -> TLS -> EHLO -> AUTH LOGIN
      const secureSender = new SmtpEmailOtpSender({
        fromAddress: "auth@wordway.app",
        connection: {
          host: "127.0.0.1",
          port: startTlsPort,
          user: "smtp-user",
          pass: "smtp-secret-pass",
          tlsOptions: { rejectUnauthorized: false },
        },
      });
      await secureSender.sendOtp({ email: "lan@wordway.app", code: "123456", expiresInMinutes: 10 });

      expect(plainCommands).toEqual(["EHLO wordway.app", "STARTTLS"]);
      expect(plainCommands.join("\n")).not.toContain("AUTH");
      expect(tlsCommands[0]).toBe("EHLO wordway.app");
      expect(tlsCommands[1]).toBe("AUTH LOGIN");

      // 2. Server rejecting STARTTLS causes rejection BEFORE sending AUTH LOGIN / password
      const strictSender = new SmtpEmailOtpSender({
        fromAddress: "auth@wordway.app",
        connection: {
          host: "127.0.0.1",
          port: noStartTlsPort,
          user: "smtp-user",
          pass: "smtp-secret-pass",
        },
      });
      await expect(
        strictSender.sendOtp({ email: "lan@wordway.app", code: "123456", expiresInMinutes: 10 }),
      ).rejects.toThrow(/STARTTLS/i);
      expect(noStartTlsPlainCommands).not.toContain("AUTH LOGIN");
      expect(noStartTlsPlainCommands.join("\n")).not.toContain(
        Buffer.from("smtp-secret-pass").toString("base64"),
      );

      // 3. Explicit allowInsecureCleartext: true permits local dev cleartext SMTP
      const localDevSender = new SmtpEmailOtpSender({
        fromAddress: "auth@wordway.app",
        connection: {
          host: "127.0.0.1",
          port: noStartTlsPort,
          user: "smtp-user",
          pass: "smtp-secret-pass",
          allowInsecureCleartext: true,
        },
      });
      await expect(
        localDevSender.sendOtp({ email: "lan@wordway.app", code: "654321", expiresInMinutes: 10 }),
      ).resolves.toBeUndefined();
    } finally {
      await new Promise<void>((resolve) => startTlsServer.close(() => resolve()));
      await new Promise<void>((resolve) => noStartTlsServer.close(() => resolve()));
    }
  });
});
