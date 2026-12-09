import {
  createHash,
  createPublicKey,
  randomBytes,
  randomInt,
  randomUUID,
  verify as cryptoVerify,
} from "node:crypto";
import type { JsonWebKey, KeyObject } from "node:crypto";
import net from "node:net";
import tls from "node:tls";
import {
  constantTimeHexEqual,
  decodeBase64UrlJson,
  isValidUuid,
  parseBearerToken,
  resolveMaxEntries,
  setBoundedEntry,
} from "@wordway/server-auth";
import type { FetchLike, StaffAuthVerifier, StaffPrincipal } from "@wordway/server-auth";
import type { RedisNonceReplayClient } from "./rate-limiter.js";
import type { EmailOtpChallengeStore } from "./repository.js";
import type { AuthProvider } from "./types.js";

export { isValidUuid, parseBearerToken };
export type { FetchLike };
export type ModeratorPrincipal = StaffPrincipal;
export type ModeratorAuthVerifier = StaffAuthVerifier;

export interface VerifiedProviderIdentity {
  readonly provider: AuthProvider;
  readonly subject: string;
  readonly email?: string;
  readonly name?: string;
}

export interface ProviderTokenVerifyOptions {
  readonly providerNonce?: string;
}

export interface PreparedProviderVerification {
  readonly identity: VerifiedProviderIdentity;
  readonly commit: () => Promise<boolean>;
}

export interface ProviderTokenVerifier {
  verify(
    provider: AuthProvider,
    token: string,
    options?: ProviderTokenVerifyOptions,
  ): VerifiedProviderIdentity | null | Promise<VerifiedProviderIdentity | null>;
  prepareVerification?(
    provider: AuthProvider,
    token: string,
    options?: ProviderTokenVerifyOptions,
  ): PreparedProviderVerification | null | Promise<PreparedProviderVerification | null>;
}

export interface VerifiedEmailOtpChallenge {
  readonly identity: VerifiedProviderIdentity;
  readonly challengeId: string;
}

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

const SHA256_REGEX = /^[0-9a-f]{64}$/;
const EMAIL_REGEX = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const SIX_DIGIT_OTP_REGEX = /^\d{6}$/;

const DEFAULT_EMAIL_OTP_TTL_MS = 10 * 60 * 1000;
const DEFAULT_EMAIL_OTP_MAX_ATTEMPTS = 5;
const DEFAULT_RESEND_TIMEOUT_MS = 5_000;
const DEFAULT_JWKS_CACHE_TTL_MS = 5 * 60 * 1000;
const DEFAULT_JWKS_FETCH_TIMEOUT_MS = 5_000;
const DEFAULT_JWKS_REFRESH_COOLDOWN_MS = 30_000;
const MIN_PROD_OTP_PEPPER_LEN = 16;
const MIN_NONCE_REPLAY_TTL_MS = 60_000;
const GOOGLE_JWKS_URL = "https://www.googleapis.com/oauth2/v3/certs";
const APPLE_JWKS_URL = "https://appleid.apple.com/auth/keys";

export interface NonceReplayStore {
  hasNonce(key: string, nowMs: number): Promise<boolean>;
  claimNonce(key: string, ttlMs: number, nowMs: number): Promise<boolean>;
  close?(): Promise<void>;
}

export interface InMemoryNonceReplayStoreOptions {
  readonly maxEntries?: number;
}

/**
 * Bounded in-memory OAuth provider_nonce anti-replay cache for tests and non-Redis development.
 */
export class InMemoryNonceReplayStore implements NonceReplayStore {
  private readonly entries = new Map<string, number>();
  private readonly maxEntries: number;

  constructor(options: InMemoryNonceReplayStoreOptions = {}) {
    this.maxEntries = resolveMaxEntries(options.maxEntries);
  }

  async hasNonce(key: string, nowMs: number): Promise<boolean> {
    const existingExpiry = this.entries.get(key);
    if (existingExpiry === undefined) {
      return false;
    }
    if (existingExpiry <= nowMs) {
      this.entries.delete(key);
      return false;
    }
    return true;
  }

  async claimNonce(key: string, ttlMs: number, nowMs: number): Promise<boolean> {
    const existingExpiry = this.entries.get(key);
    if (existingExpiry !== undefined) {
      if (existingExpiry > nowMs) {
        return false;
      }
      this.entries.delete(key);
    }
    if (this.entries.size >= this.maxEntries) {
      for (const [k, expiresAt] of this.entries.entries()) {
        if (expiresAt <= nowMs) {
          this.entries.delete(k);
        }
      }
    }
    const effectiveTtlMs = Math.max(1, Math.trunc(ttlMs));
    setBoundedEntry(this.entries, key, nowMs + effectiveTtlMs, this.maxEntries);
    return true;
  }

  async close(): Promise<void> {
    this.entries.clear();
  }
}

/**
 * Redis-backed atomic OAuth provider_nonce anti-replay store using `SET key 1 PX ttlMs NX`.
 */
export class RedisNonceReplayStore implements NonceReplayStore {
  constructor(private readonly client: RedisNonceReplayClient) {}

  async hasNonce(key: string, _nowMs: number): Promise<boolean> {
    return this.client.exists(key);
  }

  async claimNonce(key: string, ttlMs: number, _nowMs: number): Promise<boolean> {
    return this.client.setNxPx(key, "1", Math.max(1, Math.trunc(ttlMs)));
  }

  async close(): Promise<void> {
    await this.client.quit();
  }
}

function hashProviderNonce(rawNonce: string): string {
  return createHash("sha256").update(rawNonce, "utf8").digest("hex");
}

function isProductionMode(nodeEnv?: string, wordwayEnv?: string): boolean {
  const resolvedNodeEnv = (nodeEnv ?? process.env["NODE_ENV"] ?? "").trim().toLowerCase();
  const resolvedWordwayEnv = (
    wordwayEnv ??
    (nodeEnv === undefined ? process.env["WORDWAY_ENV"] : undefined) ??
    ""
  )
    .trim()
    .toLowerCase();
  return resolvedNodeEnv === "production" || resolvedWordwayEnv === "production";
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

export interface DefaultTokenVerifierOptions {
  readonly nodeEnv?: string | undefined;
  readonly wordwayEnv?: string | undefined;
}

/**
 * Synthetic token verifier strictly for unit tests and local development.
 * Unconditionally rejects all tokens whenever `NODE_ENV=production` or `WORDWAY_ENV=production`.
 */
export function createDefaultProviderTokenVerifier(
  options: DefaultTokenVerifierOptions = {},
): ProviderTokenVerifier {
  const isProduction = isProductionMode(options.nodeEnv, options.wordwayEnv);
  return {
    verify(provider: AuthProvider, token: string): VerifiedProviderIdentity | null {
      if (isProduction) {
        return null;
      }
      const trimmed = token.trim();
      if (trimmed.length < 4) {
        return null;
      }
      return {
        provider,
        subject: `${provider.toLowerCase()}:${trimmed}`,
        ...(provider === "EMAIL_OTP" && isValidEmailAddress(trimmed)
          ? { email: trimmed.toLowerCase() }
          : {}),
      };
    },
  };
}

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
  readonly timeoutMs?: number;
}

export class ResendEmailOtpSender implements EmailOtpSender {
  private readonly apiKey: string;
  private readonly fromAddress: string;
  private readonly apiBaseUrl: string;
  private readonly fetchFn: FetchLike;
  private readonly timeoutMs: number;

  constructor(options: ResendEmailOtpSenderOptions) {
    this.apiKey = options.apiKey.trim();
    this.fromAddress = options.fromAddress.trim();
    this.apiBaseUrl = (options.apiBaseUrl ?? "https://api.resend.com").replace(/\/+$/, "");
    this.fetchFn = options.fetchFn ?? ((input, init) => fetch(input, init));
    this.timeoutMs = options.timeoutMs ?? DEFAULT_RESEND_TIMEOUT_MS;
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
      signal: AbortSignal.timeout(this.timeoutMs),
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
  readonly starttls?: boolean;
  readonly allowInsecureCleartext?: boolean;
  readonly tlsOptions?: Omit<tls.ConnectionOptions, "socket" | "host" | "port" | "servername">;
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
      const useImplicitTls = config.secure ?? config.port === 465;
      const shouldStartTls = !useImplicitTls && (config.port === 587 || config.starttls !== false);
      const allowCleartext = config.allowInsecureCleartext === true;
      const timeoutMs = config.timeoutMs ?? 15_000;

      const servernameOption = net.isIP(config.host) === 0 ? { servername: config.host } : {};

      await new Promise<void>((resolve, reject) => {
        let activeSocket: net.Socket | tls.TLSSocket = useImplicitTls
          ? tls.connect({
              ...(config.tlsOptions ?? {}),
              host: config.host,
              port: config.port,
              ...servernameOption,
            })
          : net.createConnection({ host: config.host, port: config.port });

        let isEncrypted = useImplicitTls;
        let settled = false;
        let buffer = "";
        const replyQueue: string[] = [];
        let waitResolve: ((line: string) => void) | null = null;
        let waitReject: ((err: Error) => void) | null = null;

        const finish = (err?: Error): void => {
          if (settled) return;
          settled = true;
          if (err && waitReject) {
            const rej = waitReject;
            waitResolve = null;
            waitReject = null;
            rej(err);
          }
          activeSocket.destroy();
          if (err) reject(err);
          else resolve();
        };

        const onData = (chunk: Buffer): void => {
          buffer += chunk.toString("utf8");
          const lines = buffer.split("\r\n");
          buffer = lines.pop() ?? "";
          for (const line of lines) {
            if (/^\d{3}\s/.test(line)) {
              if (waitResolve) {
                const resolver = waitResolve;
                waitResolve = null;
                waitReject = null;
                resolver(line);
              } else {
                replyQueue.push(line);
              }
            }
          }
        };

        const onError = (err: Error): void => finish(err);
        const onTimeout = (): void => finish(new Error("SMTP connection timed out"));

        const attachListeners = (sock: net.Socket | tls.TLSSocket): void => {
          sock.setTimeout(timeoutMs);
          sock.on("data", onData);
          sock.on("error", onError);
          sock.on("timeout", onTimeout);
        };

        const detachListeners = (sock: net.Socket | tls.TLSSocket): void => {
          sock.off("data", onData);
          sock.off("error", onError);
          sock.off("timeout", onTimeout);
        };

        attachListeners(activeSocket);

        const readReply = (): Promise<string> => {
          const queued = replyQueue.shift();
          if (queued !== undefined) {
            return Promise.resolve(queued);
          }
          return new Promise<string>((res, rej) => {
            waitResolve = res;
            waitReject = rej;
          });
        };

        const sendCommandRaw = async (cmd: string): Promise<string> => {
          activeSocket.write(`${cmd}\r\n`);
          return readReply();
        };

        const sendCommand = async (cmd: string, expectedPrefix: string): Promise<string> => {
          const reply = await sendCommandRaw(cmd);
          if (!reply.startsWith(expectedPrefix)) {
            throw new Error(`SMTP command failed (${reply})`);
          }
          return reply;
        };

        const upgradeToTls = async (): Promise<void> => {
          const plainSocket = activeSocket;
          detachListeners(plainSocket);
          buffer = "";
          replyQueue.length = 0;

          await new Promise<void>((resUpgrade, rejUpgrade) => {
            const tlsSocket = tls.connect({
              ...(config.tlsOptions ?? {}),
              socket: plainSocket,
              ...servernameOption,
            });
            activeSocket = tlsSocket;
            const onUpgradeError = (err: Error): void => {
              tlsSocket.off("secureConnect", onSecureConnect);
              rejUpgrade(err);
            };
            const onSecureConnect = (): void => {
              tlsSocket.off("error", onUpgradeError);
              attachListeners(tlsSocket);
              isEncrypted = true;
              resUpgrade();
            };
            tlsSocket.once("error", onUpgradeError);
            tlsSocket.once("secureConnect", onSecureConnect);
          });
        };

        void (async () => {
          try {
            const greeting = await readReply();
            if (!greeting.startsWith("220")) {
              throw new Error(`SMTP greeting rejected (${greeting})`);
            }
            await sendCommand("EHLO wordway.app", "250");

            if (shouldStartTls) {
              const startTlsReply = await sendCommandRaw("STARTTLS");
              if (startTlsReply.startsWith("220")) {
                await upgradeToTls();
                await sendCommand("EHLO wordway.app", "250");
              } else if (!allowCleartext) {
                throw new Error(
                  `SMTP STARTTLS is required before authentication (server replied: ${startTlsReply})`,
                );
              }
            }

            if (config.user && config.pass) {
              if (!isEncrypted && !allowCleartext) {
                throw new Error(
                  "Refusing SMTP AUTH LOGIN over cleartext connection without TLS/STARTTLS",
                );
              }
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
            activeSocket.write("QUIT\r\n");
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
  readonly nodeEnv?: string | undefined;
  readonly wordwayEnv?: string | undefined;
}

function parseEmailOtpToken(
  token: string,
): { readonly email: string; readonly code: string; readonly challengeId?: string } | null {
  const trimmed = token.trim();
  if (trimmed.length === 0) {
    return null;
  }
  if (trimmed.startsWith("{")) {
    try {
      const parsed = JSON.parse(trimmed) as {
        email?: unknown;
        code?: unknown;
        challenge_id?: unknown;
      };
      if (typeof parsed.email !== "string" || typeof parsed.code !== "string") {
        return null;
      }
      const email = parsed.email.trim().toLowerCase();
      const code = parsed.code.trim();
      if (!isValidEmailAddress(email) || !SIX_DIGIT_OTP_REGEX.test(code)) {
        return null;
      }
      if (parsed.challenge_id !== undefined && parsed.challenge_id !== null) {
        if (typeof parsed.challenge_id !== "string") {
          return null;
        }
        const challengeId = parsed.challenge_id.trim();
        if (!isValidUuid(challengeId)) {
          return null;
        }
        return { email, code, challengeId };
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
    const trimmedPepper = options.pepper?.trim() ?? "";
    if (isProductionMode(options.nodeEnv, options.wordwayEnv)) {
      if (trimmedPepper.length < MIN_PROD_OTP_PEPPER_LEN) {
        throw new Error(
          `WORDWAY_EMAIL_OTP_PEPPER must be at least ${MIN_PROD_OTP_PEPPER_LEN} characters in production`,
        );
      }
      this.pepper = trimmedPepper;
    } else {
      this.pepper = trimmedPepper.length > 0 ? trimmedPepper : "wordway-email-otp";
    }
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

  async peekToken(providerToken: string): Promise<VerifiedEmailOtpChallenge | null> {
    const parsed = parseEmailOtpToken(providerToken);
    if (!parsed) {
      return null;
    }
    const challenge = parsed.challengeId
      ? await this.store.findActiveEmailOtpChallengeById(parsed.challengeId, parsed.email)
      : await this.store.findLatestActiveEmailOtpChallenge(parsed.email);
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
      await this.store.incrementEmailOtpAttempts(challenge.challengeId, nowMs, this.maxAttempts);
      return null;
    }

    return {
      challengeId: challenge.challengeId,
      identity: {
        provider: "EMAIL_OTP",
        subject: `email:${parsed.email}`,
        email: parsed.email,
      },
    };
  }

  async consumeChallenge(challengeId: string): Promise<boolean> {
    const nowMs = this.clock().getTime();
    return this.store.consumeEmailOtpChallenge(challengeId, nowMs, this.maxAttempts);
  }

  async verifyToken(providerToken: string): Promise<VerifiedProviderIdentity | null> {
    const peeked = await this.peekToken(providerToken);
    if (!peeked) {
      return null;
    }
    const consumed = await this.consumeChallenge(peeked.challengeId);
    if (!consumed) {
      return null;
    }
    return peeked.identity;
  }
}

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
  readonly nonce?: unknown;
  readonly email?: unknown;
  readonly email_verified?: unknown;
  readonly name?: unknown;
  readonly given_name?: unknown;
}

interface JwksResponseBody {
  readonly keys?: readonly Record<string, unknown>[];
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
  private readonly fetchTimeoutMs: number;
  private readonly refreshCooldownMs: number;

  private cachedKeys = new Map<string, KeyObject>();
  private cacheExpiresAtMs = 0;
  private lastForceRefreshAtMs = Number.NEGATIVE_INFINITY;

  constructor(options: {
    readonly jwksUrl: string;
    readonly fetchFn?: FetchLike;
    readonly clock?: () => Date;
    readonly cacheTtlMs?: number;
    readonly clockSkewMs?: number;
    readonly fetchTimeoutMs?: number;
    readonly refreshCooldownMs?: number;
  }) {
    this.jwksUrl = options.jwksUrl;
    this.fetchFn = options.fetchFn ?? ((input, init) => fetch(input, init));
    this.clock = options.clock ?? (() => new Date());
    this.cacheTtlMs = options.cacheTtlMs ?? DEFAULT_JWKS_CACHE_TTL_MS;
    this.clockSkewMs = options.clockSkewMs ?? 0;
    this.fetchTimeoutMs = options.fetchTimeoutMs ?? DEFAULT_JWKS_FETCH_TIMEOUT_MS;
    this.refreshCooldownMs = options.refreshCooldownMs ?? DEFAULT_JWKS_REFRESH_COOLDOWN_MS;
  }

  private async refreshJwks(): Promise<void> {
    const response = await this.fetchFn(this.jwksUrl, {
      method: "GET",
      headers: { accept: "application/json" },
      signal: AbortSignal.timeout(this.fetchTimeoutMs),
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
        const n = rawKey["n"];
        const e = rawKey["e"];
        if (
          typeof kid !== "string" ||
          kid.length === 0 ||
          kty !== "RSA" ||
          typeof n !== "string" ||
          n.length === 0 ||
          typeof e !== "string" ||
          e.length === 0
        ) {
          continue;
        }
        if (use !== undefined && use !== "sig") {
          continue;
        }
        try {
          const jwk: JsonWebKey = {
            kty: "RSA",
            n,
            e,
            ...(typeof rawKey["alg"] === "string" ? { alg: rawKey["alg"] } : {}),
          };
          const publicKey = createPublicKey({ key: jwk, format: "jwk" });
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
    let refreshedNow = false;
    if (this.cacheExpiresAtMs <= nowMs || this.cachedKeys.size === 0) {
      await this.refreshJwks();
      refreshedNow = true;
    }
    const found = this.cachedKeys.get(kid);
    if (found) {
      return found;
    }
    if (refreshedNow || nowMs - this.lastForceRefreshAtMs < this.refreshCooldownMs) {
      return null;
    }
    this.lastForceRefreshAtMs = nowMs;
    await this.refreshJwks();
    return this.cachedKeys.get(kid) ?? null;
  }

  async verifyRs256Jwt(
    token: string,
    constraints: {
      readonly allowedIssuers: ReadonlySet<string>;
      readonly allowedAudiences: ReadonlySet<string>;
      readonly requireEmailVerified?: boolean;
      readonly expectedNonceHash?: string;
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
    if (constraints.expectedNonceHash !== undefined) {
      if (
        typeof payload.nonce !== "string" ||
        !constantTimeHexEqual(payload.nonce, constraints.expectedNonceHash)
      ) {
        return null;
      }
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
  readonly fetchTimeoutMs?: number;
  readonly refreshCooldownMs?: number;
  readonly nonceReplayStore?: NonceReplayStore;
}

const GOOGLE_ALLOWED_ISSUERS: ReadonlySet<string> = new Set([
  "https://accounts.google.com",
  "accounts.google.com",
]);

async function prepareOidcVerification(params: {
  readonly verifier: Rs256JwksVerifier;
  readonly idToken: string;
  readonly allowedIssuers: ReadonlySet<string>;
  readonly allowedAudiences: ReadonlySet<string>;
  readonly requireEmailVerified: boolean;
  readonly provider: "GOOGLE" | "APPLE";
  readonly clock: () => Date;
  readonly nonceReplayStore: NonceReplayStore;
  readonly options?: ProviderTokenVerifyOptions | undefined;
}): Promise<PreparedProviderVerification | null> {
  let expectedNonceHash: string | undefined;
  if (params.options?.providerNonce !== undefined) {
    const rawNonce = params.options.providerNonce.trim();
    if (rawNonce.length === 0) {
      return null;
    }
    expectedNonceHash = hashProviderNonce(rawNonce);
  }

  const payload = await params.verifier.verifyRs256Jwt(params.idToken, {
    allowedIssuers: params.allowedIssuers,
    allowedAudiences: params.allowedAudiences,
    requireEmailVerified: params.requireEmailVerified,
    ...(expectedNonceHash !== undefined ? { expectedNonceHash } : {}),
  });
  if (!payload || typeof payload.sub !== "string" || typeof payload.exp !== "number") {
    return null;
  }

  const providerKey = params.provider.toLowerCase();
  const nonceKey =
    expectedNonceHash !== undefined
      ? `wordway:moments:nonce:${providerKey}:${expectedNonceHash}`
      : undefined;
  if (nonceKey !== undefined) {
    const nowMs = params.clock().getTime();
    if (await params.nonceReplayStore.hasNonce(nonceKey, nowMs)) {
      return null;
    }
  }
  const rawEmail = typeof payload.email === "string" ? payload.email.trim().toLowerCase() : "";
  const rawName =
    typeof payload.name === "string" && payload.name.trim().length > 0
      ? payload.name.trim()
      : typeof payload.given_name === "string" && payload.given_name.trim().length > 0
        ? payload.given_name.trim()
        : "";
  const identity: VerifiedProviderIdentity = {
    provider: params.provider,
    subject: `${providerKey}:${payload.sub.trim()}`,
    ...(rawEmail.length > 0 ? { email: rawEmail } : {}),
    ...(rawName.length > 0 ? { name: rawName } : {}),
  };
  const expMs = payload.exp * 1000;

  return {
    identity,
    commit: async () => {
      if (nonceKey === undefined) {
        return true;
      }
      const commitNowMs = params.clock().getTime();
      const ttlMs = Math.max(MIN_NONCE_REPLAY_TTL_MS, Math.ceil(expMs - commitNowMs));
      return params.nonceReplayStore.claimNonce(nonceKey, ttlMs, commitNowMs);
    },
  };
}

/**
 * Verifies Google OAuth RS256 ID tokens against Google's official JWKS endpoint,
 * enforcing `aud` in `WORDWAY_GOOGLE_CLIENT_IDS`, `iss`, `exp`, `email_verified === true`,
 * and optional `SHA-256(provider_nonce)` anti-replay binding.
 */
export class GoogleIdTokenVerifier {
  private readonly allowedClientIds: ReadonlySet<string>;
  private readonly verifier: Rs256JwksVerifier;
  private readonly clock: () => Date;
  private readonly nonceReplayStore: NonceReplayStore;

  constructor(options: GoogleIdTokenVerifierOptions) {
    this.allowedClientIds = new Set(
      options.clientIds.map((id) => id.trim()).filter((id) => id.length > 0),
    );
    this.clock = options.clock ?? (() => new Date());
    this.nonceReplayStore = options.nonceReplayStore ?? new InMemoryNonceReplayStore();
    this.verifier = new Rs256JwksVerifier({
      jwksUrl: options.jwksUrl ?? GOOGLE_JWKS_URL,
      ...(options.fetchFn ? { fetchFn: options.fetchFn } : {}),
      ...(options.clock ? { clock: options.clock } : {}),
      ...(options.cacheTtlMs !== undefined ? { cacheTtlMs: options.cacheTtlMs } : {}),
      ...(options.fetchTimeoutMs !== undefined ? { fetchTimeoutMs: options.fetchTimeoutMs } : {}),
      ...(options.refreshCooldownMs !== undefined
        ? { refreshCooldownMs: options.refreshCooldownMs }
        : {}),
    });
  }

  async prepareIdTokenVerification(
    idToken: string,
    options?: ProviderTokenVerifyOptions,
  ): Promise<PreparedProviderVerification | null> {
    return prepareOidcVerification({
      verifier: this.verifier,
      idToken,
      allowedIssuers: GOOGLE_ALLOWED_ISSUERS,
      allowedAudiences: this.allowedClientIds,
      requireEmailVerified: true,
      provider: "GOOGLE",
      clock: this.clock,
      nonceReplayStore: this.nonceReplayStore,
      options,
    });
  }

  async verifyIdToken(
    idToken: string,
    options?: ProviderTokenVerifyOptions,
  ): Promise<VerifiedProviderIdentity | null> {
    const prepared = await this.prepareIdTokenVerification(idToken, options);
    if (!prepared) {
      return null;
    }
    return (await prepared.commit()) ? prepared.identity : null;
  }
}

export interface AppleIdTokenVerifierOptions {
  readonly bundleId: string;
  readonly jwksUrl?: string;
  readonly fetchFn?: FetchLike;
  readonly clock?: () => Date;
  readonly cacheTtlMs?: number;
  readonly fetchTimeoutMs?: number;
  readonly refreshCooldownMs?: number;
  readonly nonceReplayStore?: NonceReplayStore;
}

const APPLE_ALLOWED_ISSUERS: ReadonlySet<string> = new Set(["https://appleid.apple.com"]);

/**
 * Verifies Sign in with Apple RS256 ID tokens against Apple's official JWKS endpoint,
 * enforcing `aud === WORDWAY_APPLE_BUNDLE_ID`, `iss === https://appleid.apple.com`, `exp`,
 * and optional `SHA-256(provider_nonce)` anti-replay binding.
 */
export class AppleIdTokenVerifier {
  private readonly allowedBundleIds: ReadonlySet<string>;
  private readonly verifier: Rs256JwksVerifier;
  private readonly clock: () => Date;
  private readonly nonceReplayStore: NonceReplayStore;

  constructor(options: AppleIdTokenVerifierOptions) {
    const trimmed = options.bundleId.trim();
    this.allowedBundleIds = trimmed.length > 0 ? new Set([trimmed]) : new Set();
    this.clock = options.clock ?? (() => new Date());
    this.nonceReplayStore = options.nonceReplayStore ?? new InMemoryNonceReplayStore();
    this.verifier = new Rs256JwksVerifier({
      jwksUrl: options.jwksUrl ?? APPLE_JWKS_URL,
      ...(options.fetchFn ? { fetchFn: options.fetchFn } : {}),
      ...(options.clock ? { clock: options.clock } : {}),
      ...(options.cacheTtlMs !== undefined ? { cacheTtlMs: options.cacheTtlMs } : {}),
      ...(options.fetchTimeoutMs !== undefined ? { fetchTimeoutMs: options.fetchTimeoutMs } : {}),
      ...(options.refreshCooldownMs !== undefined
        ? { refreshCooldownMs: options.refreshCooldownMs }
        : {}),
    });
  }

  async prepareIdTokenVerification(
    idToken: string,
    options?: ProviderTokenVerifyOptions,
  ): Promise<PreparedProviderVerification | null> {
    return prepareOidcVerification({
      verifier: this.verifier,
      idToken,
      allowedIssuers: APPLE_ALLOWED_ISSUERS,
      allowedAudiences: this.allowedBundleIds,
      requireEmailVerified: false,
      provider: "APPLE",
      clock: this.clock,
      nonceReplayStore: this.nonceReplayStore,
      options,
    });
  }

  async verifyIdToken(
    idToken: string,
    options?: ProviderTokenVerifyOptions,
  ): Promise<VerifiedProviderIdentity | null> {
    const prepared = await this.prepareIdTokenVerification(idToken, options);
    if (!prepared) {
      return null;
    }
    return (await prepared.commit()) ? prepared.identity : null;
  }
}

export interface ProductionTokenVerifierOptions {
  readonly emailOtpProvider?: EmailOtpProvider;
  readonly googleVerifier?: GoogleIdTokenVerifier;
  readonly appleVerifier?: AppleIdTokenVerifier;
  readonly nodeEnv?: string | undefined;
  readonly wordwayEnv?: string | undefined;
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

  constructor(options: ProductionTokenVerifierOptions) {
    this.emailOtpProvider = options.emailOtpProvider;
    this.googleVerifier = options.googleVerifier;
    this.appleVerifier = options.appleVerifier;
    this.isProduction = isProductionMode(options.nodeEnv, options.wordwayEnv);
  }

  async verify(
    provider: AuthProvider,
    token: string,
    options?: ProviderTokenVerifyOptions,
  ): Promise<VerifiedProviderIdentity | null> {
    const prepared = await this.prepareVerification(provider, token, options);
    if (!prepared) {
      return null;
    }
    return (await prepared.commit()) ? prepared.identity : null;
  }

  async prepareVerification(
    provider: AuthProvider,
    token: string,
    options?: ProviderTokenVerifyOptions,
  ): Promise<PreparedProviderVerification | null> {
    const trimmed = token.trim();
    if (trimmed.length === 0) {
      return null;
    }
    if (this.isProduction && provider !== "EMAIL_OTP" && trimmed.toLowerCase().startsWith("dev-")) {
      return null;
    }

    switch (provider) {
      case "EMAIL_OTP": {
        if (!this.emailOtpProvider) {
          return null;
        }
        const otpProvider = this.emailOtpProvider;
        const peeked = await otpProvider.peekToken(trimmed);
        if (!peeked) {
          return null;
        }
        return {
          identity: peeked.identity,
          commit: () => otpProvider.consumeChallenge(peeked.challengeId),
        };
      }
      case "GOOGLE":
        return this.googleVerifier
          ? this.googleVerifier.prepareIdTokenVerification(trimmed, options)
          : null;
      case "APPLE":
        return this.appleVerifier
          ? this.appleVerifier.prepareIdTokenVerification(trimmed, options)
          : null;
    }
  }
}
