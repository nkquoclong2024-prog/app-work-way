import { createSign, generateKeyPairSync } from "node:crypto";
import { describe, expect, it } from "vitest";
import {
  AppleIdTokenVerifier,
  EmailOtpProvider,
  GoogleIdTokenVerifier,
  InMemoryMomentsRepository,
  ProductionProviderTokenVerifier,
  ResendEmailOtpSender,
  SmtpEmailOtpSender,
  createDefaultProviderTokenVerifier,
  type SmtpMailMessage,
} from "../src/index.js";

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
});
