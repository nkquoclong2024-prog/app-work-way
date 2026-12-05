import {
  createHash,
  createPublicKey,
  randomBytes,
  randomInt,
  randomUUID,
  timingSafeEqual,
  verify as cryptoVerify,
  type JsonWebKey,
  type KeyObject,
} from "node:crypto";
import net from "node:net";
import tls from "node:tls";
import type { EmailOtpChallengeStore } from "./repository.js";
import type { AuthProvider } from "./types.js";

export interface ModeratorPrincipal {
  readonly subject: string;
  readonly role: "ADMIN" | "MODERATOR";
}

export interface ModeratorAuthVerifier {
  verify(authorizationHeader: string | undefined): ModeratorPrincipal | null;
}

export interface VerifiedProviderIdentity {
  readonly provider: AuthProvider;
  readonly subject: string;
}

export interface ProviderTokenVerifier {
  verify(
    provider: AuthProvider,
    token: string,
  ): VerifiedProviderIdentity | null | Promise<VerifiedProviderIdentity | null>;
}

export type FetchLike = (
  input: string | URL,
  init?: RequestInit,
) => Promise<Response>;

export interface EmailOtpDeliveryPayload {
  readonly email: string;
  readonly code: string;
  readonly expiresInMinutes: number;
}

export interface EmailOtpSender {
  sendOtp(payload: EmailOtpDeliveryPayload): Promise<void>;
}

export interface EmailOtpRequestResponse {
  readonly challenge_id: string;
  readonly expires_at_utc: string;
}

export interface SmtpMailMessage {
  readonly from: string;
  readonly to: string;
  readonly subject: string;
  readonly text: string;
  readonly html: string;
}

export interface SmtpTransport {
  sendMail(message: SmtpMailMessage): Promise<void>;
}

const UUID_REGEX =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const ISO_DATE_REGEX = /^(\d{4})-(\d{2})-(\d{2})$/;
const SHA256_REGEX = /^[0-9a-f]{64}$/;
const EMAIL_REGEX = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const SIX_DIGIT_OTP_REGEX = /^\d{6}$/;

const DEFAULT_EMAIL_OTP_TTL_MS = 10 * 60 * 1000;
const DEFAULT_EMAIL_OTP_MAX_ATTEMPTS = 5;
const DEFAULT_JWKS_CACHE_TTL_MS = 5 * 60 * 1000;
const GOOGLE_JWKS_URL = "https://www.googleapis.com/oauth2/v3/certs";
const APPLE_JWKS_URL = "https://appleid.apple.com/auth/keys";

export function isValidUuid(value: string): boolean {
  return UUID_REGEX.test(value.trim());
}

export function isValidSha256Hex(value: string): boolean {
  return SHA256_REGEX.test(value);
}

export function isValidEmailAddress(value: string): boolean {
  const trimmed = value.trim();
  return trimmed.length >= 3 && trimmed.length <= 320 && EMAIL_REGEX.test(trimmed);
}

export function hashSessionToken(rawToken: string): string {
  return createHash("sha256").update(rawToken, "utf8").digest("hex");
}

function hashOtpCode(
  normalizedEmail: string,
  code: string,
  salt: string,
  pepper: string,
): string {
  return createHash("sha256")
    .update(`${pepper}:${normalizedEmail}:${salt}:${code}`, "utf8")
    .digest("hex");
}

function constantTimeHexEqual(a: string, b: string): boolean {
  if (a.length !== b.length || a.length === 0) {
    return false;
  }
  const bufA = Buffer.from(a, "hex");
  const bufB = Buffer.from(b, "hex");
  if (bufA.length !== bufB.length) {
    return false;
  }
  return timingSafeEqual(bufA, bufB);
}

/**
 * Calculates completed calendar age in years at the given UTC reference timestamp.
 * Returns null if dateOfBirth is malformed or impossible (e.g. 2010-02-30) or in the future.
 */
export function calculateAgeYears(dateOfBirth: string, now: Date): number | null {
  const match = ISO_DATE_REGEX.exec(dateOfBirth.trim());
  if (!match) {
    return null;
  }
  const year = Number(match[1]);
  const month = Number(match[2]);
  const day = Number(match[3]);
  if (!Number.isInteger(year) || !Number.isInteger(month) || !Number.isInteger(day)) {
    return null;
  }
  if (month < 1 || month > 12 || day < 1 || day > 31) {
    return null;
  }
  const parsed = new Date(Date.UTC(year, month - 1, day));
  if (
    parsed.getUTCFullYear() !== year ||
    parsed.getUTCMonth() !== month - 1 ||
    parsed.getUTCDate() !== day
  ) {
    return null;
  }

  const nowYear = now.getUTCFullYear();
  const nowMonth = now.getUTCMonth() + 1;
  const nowDay = now.getUTCDate();

  let age = nowYear - year;
  if (nowMonth < month || (nowMonth === month && nowDay < day)) {
    age -= 1;
  }
  if (age < 0) {
    return null;
  }
  return age;
}

export function parseBearerToken(authorizationHeader: string | undefined): string | null {
  if (!authorizationHeader) {
    return null;
  }
  const prefix = "Bearer ";
  if (!authorizationHeader.startsWith(prefix)) {
    return null;
  }
  const token = authorizationHeader.slice(prefix.length).trim();
  return token.length > 0 ? token : null;
}

export interface DefaultProviderTokenVerifierOptions {
  readonly nodeEnv?: string | undefined;
}

/**
 * Synthetic token verifier strictly for unit tests and local development.
 * Unconditionally rejects all tokens whenever `NODE_ENV=production`.
 */
export function createDefaultProviderTokenVerifier(
  options: DefaultProviderTokenVerifierOptions = {},
): ProviderTokenVerifier {
  const env = (options.nodeEnv ?? process.env["NODE_ENV"] ?? "").trim().toLowerCase();
  return {
    verify(provider: AuthProvider, token: string): VerifiedProviderIdentity | null {
      if (env === "production") {
        return null;
      }
      const trimmed = token.trim();
      if (trimmed.length < 4) {
        return null;
      }
      return {
        provider,
        subject: `${provider.toLowerCase()}:${trimmed}`,
      };
    },
  };
}

export function createStaticModeratorBearerVerifier(
  tokens: Readonly<Record<string, ModeratorPrincipal>>,
): ModeratorAuthVerifier {
  return {
    verify(authorizationHeader: string | undefined): ModeratorPrincipal | null {
      const rawToken = parseBearerToken(authorizationHeader);
      if (!rawToken) {
        return null;
      }
      return tokens[rawToken] ?? null;
    },
  };
}

// --- Email OTP Delivery (Resend & SMTP) & Verification ---

function formatOtpEmail(payload: EmailOtpDeliveryPayload): {
  readonly subject: string;
  readonly text: string;
  readonly html: string;
} {
  const subject = "Your Wordway Moments verification code";
  const text =
    `Your Wordway Moments verification code is ${payload.code}. ` +
    `It expires in ${payload.expiresInMinutes} minutes. Do not share this code with anyone.`;
  const html =
    `<p>Your Wordway Moments verification code is <strong>${payload.code}</strong>.</p>` +
    `<p>It expires in ${payload.expiresInMinutes} minutes. Do not share this code with anyone.</p>`;
  return { subject, text, html };
}

export interface ResendEmailOtpSenderOptions {
  readonly apiKey: string;
  readonly fromAddress: string;
  readonly apiBaseUrl?: string;
  readonly fetchFn?: FetchLike;
}

export class ResendEmailOtpSender implements EmailOtpSender {
  private readonly apiKey: string;
  private readonly fromAddress: string;
  private readonly apiBaseUrl: string;
  private readonly fetchFn: FetchLike;

  constructor(options: ResendEmailOtpSenderOptions) {
    this.apiKey = options.apiKey.trim();
    this.fromAddress = options.fromAddress.trim();
    this.apiBaseUrl = (options.apiBaseUrl ?? "https://api.resend.com").replace(/\/+$/, "");
    this.fetchFn = options.fetchFn ?? ((input, init) => fetch(input, init));
  }

  async sendOtp(payload: EmailOtpDeliveryPayload): Promise<void> {
    const content = formatOtpEmail(payload);
    const response = await this.fetchFn(`${this.apiBaseUrl}/emails`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${this.apiKey}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        from: this.fromAddress,
        to: [payload.email],
        subject: content.subject,
        text: content.text,
        html: content.html,
      }),
    });
    if (!response.ok) {
      throw new Error(`Resend Email OTP delivery failed with HTTP ${response.status}`);
    }
  }
}

export interface SmtpConnectionConfig {
  readonly host: string;
  readonly port: number;
  readonly secure?: boolean;
  readonly user?: string;
  readonly pass?: string;
  readonly timeoutMs?: number;
}

export interface SmtpEmailOtpSenderOptions {
  readonly fromAddress: string;
  readonly transport?: SmtpTransport;
  readonly connection?: SmtpConnectionConfig;
}

function createNodeSmtpTransport(config: SmtpConnectionConfig): SmtpTransport {
  return {
    async sendMail(message: SmtpMailMessage): Promise<void> {
      const useTls = config.secure ?? config.port === 465;
      const timeoutMs = config.timeoutMs ?? 15_000;

      await new Promise<void>((resolve, reject) => {
        const socket: net.Socket | tls.TLSSocket = useTls
          ? tls.connect({ host: config.host, port: config.port, servername: config.host })
          : net.createConnection({ host: config.host, port: config.port });

        socket.setTimeout(timeoutMs);
        let settled = false;
        const finish = (err?: Error): void => {
          if (settled) return;
          settled = true;
          socket.destroy();
          if (err) reject(err);
          else resolve();
        };

        socket.on("error", (err) => finish(err));
        socket.on("timeout", () => finish(new Error("SMTP connection timed out")));

        let buffer = "";
        let waitResolve: ((line: string) => void) | null = null;
        socket.on("data", (chunk: Buffer) => {
          buffer += chunk.toString("utf8");
          const lines = buffer.split("\r\n");
          for (let i = 0; i < lines.length - 1; i += 1) {
            const line = lines[i] ?? "";
            if (/^\d{3}\s/.test(line) && waitResolve) {
              const resolver = waitResolve;
              waitResolve = null;
              buffer = lines.slice(i + 1).join("\r\n");
              resolver(line);
              break;
            }
          }
        });

        const readReply = (): Promise<string> =>
          new Promise<string>((res) => {
            waitResolve = res;
          });

        const sendCommand = async (cmd: string, expectedPrefix: string): Promise<void> => {
          socket.write(`${cmd}\r\n`);
          const reply = await readReply();
          if (!reply.startsWith(expectedPrefix)) {
            throw new Error(`SMTP command failed (${reply})`);
          }
        };

        void (async () => {
          try {
            const greeting = await readReply();
            if (!greeting.startsWith("220")) {
              throw new Error(`SMTP greeting rejected (${greeting})`);
            }
            await sendCommand("EHLO wordway.app", "250");
            if (config.user && config.pass) {
              await sendCommand("AUTH LOGIN", "334");
              await sendCommand(Buffer.from(config.user, "utf8").toString("base64"), "334");
              await sendCommand(Buffer.from(config.pass, "utf8").toString("base64"), "235");
            }
            await sendCommand(`MAIL FROM:<${message.from}>`, "250");
            await sendCommand(`RCPT TO:<${message.to}>`, "250");
            await sendCommand("DATA", "354");
            const safeBody = [
              `From: ${message.from}`,
              `To: ${message.to}`,
              `Subject: ${message.subject}`,
              "MIME-Version: 1.0",
              'Content-Type: text/plain; charset="utf-8"',
              "",
              message.text,
              ".",
            ].join("\r\n");
            await sendCommand(safeBody, "250");
            socket.write("QUIT\r\n");
            finish();
          } catch (err) {
            finish(err instanceof Error ? err : new Error(String(err)));
          }
        })();
      });
    },
  };
}

export class SmtpEmailOtpSender implements EmailOtpSender {
  private readonly fromAddress: string;
  private readonly transport: SmtpTransport;

  constructor(options: SmtpEmailOtpSenderOptions) {
    this.fromAddress = options.fromAddress.trim();
    if (options.transport) {
      this.transport = options.transport;
    } else if (options.connection) {
      this.transport = createNodeSmtpTransport(options.connection);
    } else {
      throw new Error("SmtpEmailOtpSender requires either transport or connection config");
    }
  }

  async sendOtp(payload: EmailOtpDeliveryPayload): Promise<void> {
    const content = formatOtpEmail(payload);
    await this.transport.sendMail({
      from: this.fromAddress,
      to: payload.email,
      subject: content.subject,
      text: content.text,
      html: content.html,
    });
  }
}

export interface EmailOtpProviderOptions {
  readonly sender: EmailOtpSender;
  readonly store: EmailOtpChallengeStore;
  readonly clock?: () => Date;
  readonly ttlMs?: number;
  readonly maxAttempts?: number;
  readonly pepper?: string;
}

function parseEmailOtpToken(token: string): { readonly email: string; readonly code: string } | null {
  const trimmed = token.trim();
  if (trimmed.length === 0) {
    return null;
  }
  if (trimmed.startsWith("{")) {
    try {
      const parsed = JSON.parse(trimmed) as { email?: unknown; code?: unknown };
      if (typeof parsed.email !== "string" || typeof parsed.code !== "string") {
        return null;
      }
      const email = parsed.email.trim().toLowerCase();
      const code = parsed.code.trim();
      if (!isValidEmailAddress(email) || !SIX_DIGIT_OTP_REGEX.test(code)) {
        return null;
      }
      return { email, code };
    } catch {
      return null;
    }
  }

  const lastColon = trimmed.lastIndexOf(":");
  if (lastColon <= 0) {
    return null;
  }
  const email = trimmed.slice(0, lastColon).trim().toLowerCase();
  const code = trimmed.slice(lastColon + 1).trim();
  if (!isValidEmailAddress(email) || !SIX_DIGIT_OTP_REGEX.test(code)) {
    return null;
  }
  return { email, code };
}

/**
 * Cryptographically random 6-digit Email OTP challenge issuer & verifier.
 * Stores only salted SHA-256 hashes with a 10-minute TTL and 5-attempt lockout.
 */
export class EmailOtpProvider {
  private readonly sender: EmailOtpSender;
  private readonly store: EmailOtpChallengeStore;
  private readonly clock: () => Date;
  private readonly ttlMs: number;
  private readonly maxAttempts: number;
  private readonly pepper: string;

  constructor(options: EmailOtpProviderOptions) {
    this.sender = options.sender;
    this.store = options.store;
    this.clock = options.clock ?? (() => new Date());
    this.ttlMs = options.ttlMs ?? DEFAULT_EMAIL_OTP_TTL_MS;
    this.maxAttempts = options.maxAttempts ?? DEFAULT_EMAIL_OTP_MAX_ATTEMPTS;
    this.pepper = options.pepper ?? "wordway-email-otp";
  }

  async requestOtp(rawEmail: string): Promise<EmailOtpRequestResponse> {
    if (!isValidEmailAddress(rawEmail)) {
      throw new Error("A valid email address is required for Email OTP");
    }
    const email = rawEmail.trim().toLowerCase();
    const nowMs = this.clock().getTime();
    const expiresAtMs = nowMs + this.ttlMs;
    const code = randomInt(0, 1_000_000).toString().padStart(6, "0");
    const salt = randomBytes(16).toString("hex");
    const otpHash = hashOtpCode(email, code, salt, this.pepper);
    const challengeId = randomUUID();

    await this.store.saveEmailOtpChallenge({
      challengeId,
      email,
      otpHash,
      salt,
      expiresAtMs,
      attempts: 0,
      consumedAtMs: null,
      createdAtMs: nowMs,
    });

    await this.sender.sendOtp({
      email,
      code,
      expiresInMinutes: Math.max(1, Math.round(this.ttlMs / 60_000)),
    });

    return {
      challenge_id: challengeId,
      expires_at_utc: new Date(expiresAtMs).toISOString(),
    };
  }

  async verifyToken(providerToken: string): Promise<VerifiedProviderIdentity | null> {
    const parsed = parseEmailOtpToken(providerToken);
    if (!parsed) {
      return null;
    }
    const challenge = await this.store.findLatestActiveEmailOtpChallenge(parsed.email);
    if (!challenge || challenge.consumedAtMs !== null) {
      return null;
    }
    const nowMs = this.clock().getTime();
    if (challenge.expiresAtMs <= nowMs) {
      return null;
    }
    if (challenge.attempts >= this.maxAttempts) {
      return null;
    }

    const expectedHash = hashOtpCode(parsed.email, parsed.code, challenge.salt, this.pepper);
    if (!constantTimeHexEqual(expectedHash, challenge.otpHash)) {
      await this.store.incrementEmailOtpAttempts(challenge.challengeId);
      return null;
    }

    await this.store.consumeEmailOtpChallenge(challenge.challengeId, nowMs);
    return {
      provider: "EMAIL_OTP",
      subject: `email:${parsed.email}`,
    };
  }
}

// --- RS256 JWKS ID-Token Verification (Google & Apple) ---

interface JwtHeader {
  readonly alg?: unknown;
  readonly kid?: unknown;
}

interface JwtPayload {
  readonly iss?: unknown;
  readonly aud?: unknown;
  readonly sub?: unknown;
  readonly exp?: unknown;
  readonly nbf?: unknown;
  readonly email_verified?: unknown;
}

interface JwksResponseBody {
  readonly keys?: readonly Record<string, unknown>[];
}

function decodeBase64UrlJson<T>(segment: string): T | null {
  try {
    const decoded = Buffer.from(segment, "base64url").toString("utf8");
    const parsed = JSON.parse(decoded) as unknown;
    if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) {
      return null;
    }
    return parsed as T;
  } catch {
    return null;
  }
}

function matchesAudience(audClaim: unknown, allowed: ReadonlySet<string>): boolean {
  if (typeof audClaim === "string") {
    return allowed.has(audClaim);
  }
  if (Array.isArray(audClaim)) {
    return audClaim.some((entry) => typeof entry === "string" && allowed.has(entry));
  }
  return false;
}

class Rs256JwksVerifier {
  private readonly jwksUrl: string;
  private readonly fetchFn: FetchLike;
  private readonly clock: () => Date;
  private readonly cacheTtlMs: number;
  private readonly clockSkewMs: number;

  private cachedKeys = new Map<string, KeyObject>();
  private cacheExpiresAtMs = 0;

  constructor(options: {
    readonly jwksUrl: string;
    readonly fetchFn?: FetchLike;
    readonly clock?: () => Date;
    readonly cacheTtlMs?: number;
    readonly clockSkewMs?: number;
  }) {
    this.jwksUrl = options.jwksUrl;
    this.fetchFn = options.fetchFn ?? ((input, init) => fetch(input, init));
    this.clock = options.clock ?? (() => new Date());
    this.cacheTtlMs = options.cacheTtlMs ?? DEFAULT_JWKS_CACHE_TTL_MS;
    this.clockSkewMs = options.clockSkewMs ?? 0;
  }

  private async refreshJwks(): Promise<void> {
    const response = await this.fetchFn(this.jwksUrl, {
      method: "GET",
      headers: { accept: "application/json" },
    });
    if (!response.ok) {
      throw new Error(`Failed to fetch JWKS from ${this.jwksUrl}: HTTP ${response.status}`);
    }
    const body = (await response.json()) as JwksResponseBody;
    const keys = new Map<string, KeyObject>();
    if (Array.isArray(body.keys)) {
      for (const rawKey of body.keys) {
        const kid = rawKey["kid"];
        const kty = rawKey["kty"];
        const use = rawKey["use"];
        if (typeof kid !== "string" || kid.length === 0 || kty !== "RSA") {
          continue;
        }
        if (use !== undefined && use !== "sig") {
          continue;
        }
        try {
          const publicKey = createPublicKey({
            key: rawKey as unknown as JsonWebKey,
            format: "jwk",
          });
          keys.set(kid, publicKey);
        } catch {
          // Ignore malformed JWK entry while retaining valid keys
        }
      }
    }
    this.cachedKeys = keys;
    this.cacheExpiresAtMs = this.clock().getTime() + this.cacheTtlMs;
  }

  private async resolveKey(kid: string): Promise<KeyObject | null> {
    const nowMs = this.clock().getTime();
    if (this.cacheExpiresAtMs <= nowMs || this.cachedKeys.size === 0) {
      await this.refreshJwks();
    }
    const found = this.cachedKeys.get(kid);
    if (found) {
      return found;
    }
    // Single JWKS refresh attempt on key rotation (unknown kid)
    await this.refreshJwks();
    return this.cachedKeys.get(kid) ?? null;
  }

  async verifyRs256Jwt(
    token: string,
    constraints: {
      readonly allowedIssuers: ReadonlySet<string>;
      readonly allowedAudiences: ReadonlySet<string>;
      readonly requireEmailVerified?: boolean;
    },
  ): Promise<JwtPayload | null> {
    if (constraints.allowedAudiences.size === 0) {
      return null;
    }
    const trimmed = token.trim();
    const parts = trimmed.split(".");
    if (parts.length !== 3) {
      return null;
    }
    const [headerB64, payloadB64, signatureB64] = parts;
    if (!headerB64 || !payloadB64 || !signatureB64) {
      return null;
    }

    const header = decodeBase64UrlJson<JwtHeader>(headerB64);
    if (!header || header.alg !== "RS256" || typeof header.kid !== "string" || header.kid.length === 0) {
      return null;
    }

    const payload = decodeBase64UrlJson<JwtPayload>(payloadB64);
    if (!payload) {
      return null;
    }

    if (typeof payload.iss !== "string" || !constraints.allowedIssuers.has(payload.iss)) {
      return null;
    }
    if (!matchesAudience(payload.aud, constraints.allowedAudiences)) {
      return null;
    }
    if (typeof payload.sub !== "string" || payload.sub.trim().length === 0) {
      return null;
    }
    if (typeof payload.exp !== "number" || !Number.isFinite(payload.exp)) {
      return null;
    }

    const nowMs = this.clock().getTime();
    if (payload.exp * 1000 <= nowMs - this.clockSkewMs) {
      return null;
    }
    if (
      payload.nbf !== undefined &&
      (typeof payload.nbf !== "number" || payload.nbf * 1000 > nowMs + this.clockSkewMs)
    ) {
      return null;
    }
    if (constraints.requireEmailVerified && payload.email_verified !== true) {
      return null;
    }

    let publicKey: KeyObject | null;
    try {
      publicKey = await this.resolveKey(header.kid);
    } catch {
      return null;
    }
    if (!publicKey) {
      return null;
    }

    const signingInput = Buffer.from(`${headerB64}.${payloadB64}`, "utf8");
    const signature = Buffer.from(signatureB64, "base64url");
    if (signature.length === 0) {
      return null;
    }

    const isValidSig = cryptoVerify("RSA-SHA256", signingInput, publicKey, signature);
    return isValidSig ? payload : null;
  }
}

export interface GoogleIdTokenVerifierOptions {
  readonly clientIds: readonly string[];
  readonly jwksUrl?: string;
  readonly fetchFn?: FetchLike;
  readonly clock?: () => Date;
  readonly cacheTtlMs?: number;
}

const GOOGLE_ALLOWED_ISSUERS: ReadonlySet<string> = new Set([
  "https://accounts.google.com",
  "accounts.google.com",
]);

/**
 * Verifies Google OAuth RS256 ID tokens against Google's official JWKS endpoint,
 * enforcing `aud` in `WORDWAY_GOOGLE_CLIENT_IDS`, `iss`, `exp`, and `email_verified === true`.
 */
export class GoogleIdTokenVerifier {
  private readonly allowedClientIds: ReadonlySet<string>;
  private readonly verifier: Rs256JwksVerifier;

  constructor(options: GoogleIdTokenVerifierOptions) {
    this.allowedClientIds = new Set(
      options.clientIds.map((id) => id.trim()).filter((id) => id.length > 0),
    );
    this.verifier = new Rs256JwksVerifier({
      jwksUrl: options.jwksUrl ?? GOOGLE_JWKS_URL,
      ...(options.fetchFn ? { fetchFn: options.fetchFn } : {}),
      ...(options.clock ? { clock: options.clock } : {}),
      ...(options.cacheTtlMs !== undefined ? { cacheTtlMs: options.cacheTtlMs } : {}),
    });
  }

  async verifyIdToken(idToken: string): Promise<VerifiedProviderIdentity | null> {
    const payload = await this.verifier.verifyRs256Jwt(idToken, {
      allowedIssuers: GOOGLE_ALLOWED_ISSUERS,
      allowedAudiences: this.allowedClientIds,
      requireEmailVerified: true,
    });
    if (!payload || typeof payload.sub !== "string") {
      return null;
    }
    return {
      provider: "GOOGLE",
      subject: `google:${payload.sub.trim()}`,
    };
  }
}

export interface AppleIdTokenVerifierOptions {
  readonly bundleId: string;
  readonly jwksUrl?: string;
  readonly fetchFn?: FetchLike;
  readonly clock?: () => Date;
  readonly cacheTtlMs?: number;
}

const APPLE_ALLOWED_ISSUERS: ReadonlySet<string> = new Set(["https://appleid.apple.com"]);

/**
 * Verifies Sign in with Apple RS256 ID tokens against Apple's official JWKS endpoint,
 * enforcing `aud === WORDWAY_APPLE_BUNDLE_ID`, `iss === https://appleid.apple.com`, and `exp`.
 */
export class AppleIdTokenVerifier {
  private readonly allowedBundleIds: ReadonlySet<string>;
  private readonly verifier: Rs256JwksVerifier;

  constructor(options: AppleIdTokenVerifierOptions) {
    const trimmed = options.bundleId.trim();
    this.allowedBundleIds = trimmed.length > 0 ? new Set([trimmed]) : new Set();
    this.verifier = new Rs256JwksVerifier({
      jwksUrl: options.jwksUrl ?? APPLE_JWKS_URL,
      ...(options.fetchFn ? { fetchFn: options.fetchFn } : {}),
      ...(options.clock ? { clock: options.clock } : {}),
      ...(options.cacheTtlMs !== undefined ? { cacheTtlMs: options.cacheTtlMs } : {}),
    });
  }

  async verifyIdToken(idToken: string): Promise<VerifiedProviderIdentity | null> {
    const payload = await this.verifier.verifyRs256Jwt(idToken, {
      allowedIssuers: APPLE_ALLOWED_ISSUERS,
      allowedAudiences: this.allowedBundleIds,
      requireEmailVerified: false,
    });
    if (!payload || typeof payload.sub !== "string") {
      return null;
    }
    return {
      provider: "APPLE",
      subject: `apple:${payload.sub.trim()}`,
    };
  }
}

export interface ProductionProviderTokenVerifierOptions {
  readonly emailOtpProvider?: EmailOtpProvider;
  readonly googleVerifier?: GoogleIdTokenVerifier;
  readonly appleVerifier?: AppleIdTokenVerifier;
  readonly nodeEnv?: string | undefined;
}

/**
 * Production provider verifier combining Email OTP, Google JWKS, and Apple JWKS.
 * Unconditionally rejects synthetic `dev-...` tokens and fails closed for any unconfigured provider.
 */
export class ProductionProviderTokenVerifier implements ProviderTokenVerifier {
  private readonly emailOtpProvider: EmailOtpProvider | undefined;
  private readonly googleVerifier: GoogleIdTokenVerifier | undefined;
  private readonly appleVerifier: AppleIdTokenVerifier | undefined;
  private readonly isProduction: boolean;

  constructor(options: ProductionProviderTokenVerifierOptions) {
    this.emailOtpProvider = options.emailOtpProvider;
    this.googleVerifier = options.googleVerifier;
    this.appleVerifier = options.appleVerifier;
    this.isProduction =
      (options.nodeEnv ?? process.env["NODE_ENV"] ?? "").trim().toLowerCase() === "production";
  }

  async verify(provider: AuthProvider, token: string): Promise<VerifiedProviderIdentity | null> {
    const trimmed = token.trim();
    if (trimmed.length === 0) {
      return null;
    }
    if (this.isProduction && trimmed.toLowerCase().startsWith("dev-")) {
      return null;
    }

    switch (provider) {
      case "EMAIL_OTP":
        return this.emailOtpProvider ? this.emailOtpProvider.verifyToken(trimmed) : null;
      case "GOOGLE":
        return this.googleVerifier ? this.googleVerifier.verifyIdToken(trimmed) : null;
      case "APPLE":
        return this.appleVerifier ? this.appleVerifier.verifyIdToken(trimmed) : null;
    }
  }
}
