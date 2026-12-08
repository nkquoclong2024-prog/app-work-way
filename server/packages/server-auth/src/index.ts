import {
  createHash,
  createPublicKey,
  timingSafeEqual,
  verify as verifyCryptoProof,
} from "node:crypto";
import type { JsonWebKey } from "node:crypto";

export {
  createGoogleTokenProvider,
  parseGoogleServiceAccount,
} from "./google-oauth.js";
export type {
  GoogleServiceAccount,
  GoogleTokenProviderOptions,
} from "./google-oauth.js";
export {
  DEFAULT_MAX_IN_MEMORY_ENTRIES,
  extractClientIp,
  isPlaceholderEnvValue,
  isProductionRuntimeEnv,
  isValidHttpUrl,
  listenServer,
  parseCsvList,
  pushBoundedEntry,
  REDIS_SLIDING_RATE_LIMIT_LUA,
  resolveMaxEntries,
  setBoundedEntry,
} from "./runtime-helpers.js";
export type { ClientIpOptions } from "./runtime-helpers.js";
import { parseCsvList } from "./runtime-helpers.js";

export type StaffRole = "ADMIN" | "MODERATOR";

export interface StaffPrincipal {
  readonly subject: string;
  readonly role: StaffRole;
}

export interface StaffAuthVerifier {
  verify(
    authorizationHeader: string | undefined,
  ): Promise<StaffPrincipal | null> | StaffPrincipal | null;
}

export type FetchLike = (input: string | URL, init?: RequestInit) => Promise<Response>;

export interface JsonWebKeySet {
  readonly keys: readonly Record<string, unknown>[];
}

export interface OidcJwksStaffAuthOptions {
  readonly issuer: string;
  readonly audience: string | readonly string[];
  readonly jwksUri?: string;
  readonly staticJwks?: JsonWebKeySet;
  readonly roleClaim?: string;
  readonly adminRoles?: readonly string[];
  readonly moderatorRoles?: readonly string[];
  readonly clockSkewSeconds?: number;
  readonly jwksCacheTtlMs?: number;
  readonly jwksFetchTimeoutMs?: number;
  readonly jwksRefreshCooldownMs?: number;
  readonly fetch?: FetchLike;
  readonly clock?: () => Date;
}

export interface OidcStaffAuthEnvOptions {
  readonly envPrefixes?: readonly string[];
  readonly fetch?: FetchLike;
  readonly clock?: () => Date;
}

const UUID_REGEX = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const DEFAULT_ADMIN_ROLES: readonly string[] = ["admin", "wordway-admin"];
const DEFAULT_MODERATOR_ROLES: readonly string[] = ["moderator", "wordway-moderator"];
const DEFAULT_CLOCK_SKEW_SECONDS = 30;
const DEFAULT_JWKS_CACHE_TTL_MS = 5 * 60 * 1000;
const DEFAULT_JWKS_FETCH_TIMEOUT_MS = 5_000;
const DEFAULT_JWKS_COOLDOWN_MS = 30_000;

export function isValidUuid(value: string): boolean {
  return UUID_REGEX.test(value.trim());
}

export function constantTimeHexEqual(aHex: string, bHex: string): boolean {
  const a = Buffer.from(aHex.trim().toLowerCase(), "utf8");
  const b = Buffer.from(bHex.trim().toLowerCase(), "utf8");
  return a.length > 0 && a.length === b.length && timingSafeEqual(a, b);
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

export function decodeBase64UrlJson<T extends object = Record<string, unknown>>(
  segment: string,
): T | null {
  try {
    const raw = Buffer.from(segment, "base64url").toString("utf8");
    const parsed = JSON.parse(raw) as unknown;
    return typeof parsed === "object" && parsed !== null && !Array.isArray(parsed)
      ? (parsed as T)
      : null;
  } catch {
    return null;
  }
}

export function parseJwksJson(raw: string | undefined): JsonWebKeySet | null {
  const trimmed = raw?.trim();
  if (!trimmed) {
    return null;
  }
  try {
    const parsed = JSON.parse(trimmed) as { keys?: unknown };
    if (
      !parsed ||
      typeof parsed !== "object" ||
      !Array.isArray(parsed.keys) ||
      parsed.keys.length === 0
    ) {
      return null;
    }
    const keys = parsed.keys.filter(
      (k): k is Record<string, unknown> =>
        typeof k === "object" && k !== null && !Array.isArray(k),
    );
    return keys.length > 0 ? { keys } : null;
  } catch {
    return null;
  }
}

function sha256Digest(raw: string): Buffer {
  return createHash("sha256").update(raw, "utf8").digest();
}

export function createStaticStaffBearerVerifier(
  tokens: Readonly<Record<string, StaffPrincipal>>,
): StaffAuthVerifier {
  const entries = Object.entries(tokens)
    .filter(([token]) => token.length > 0)
    .map(([token, principal]) => ({
      digest: sha256Digest(token),
      principal,
    }));

  return {
    verify(authorizationHeader: string | undefined): StaffPrincipal | null {
      const candidate = parseBearerToken(authorizationHeader);
      if (!candidate || entries.length === 0) {
        return null;
      }
      const candidateDigest = sha256Digest(candidate);
      let matched: StaffPrincipal | null = null;
      for (const entry of entries) {
        if (timingSafeEqual(candidateDigest, entry.digest)) {
          matched = entry.principal;
        }
      }
      return matched;
    },
  };
}

function extractClaimStrings(raw: unknown): string[] {
  if (typeof raw === "string") {
    const trimmed = raw.trim();
    return trimmed ? [trimmed] : [];
  }
  if (Array.isArray(raw)) {
    const out: string[] = [];
    for (const item of raw) {
      if (typeof item === "string" && item.trim()) {
        out.push(item.trim());
      }
    }
    return out;
  }
  return [];
}

function isJwkCompatible(
  jwk: Record<string, unknown>,
  alg: "RS256" | "ES256",
  kid?: string,
): boolean {
  if (kid !== undefined && jwk["kid"] !== kid) {
    return false;
  }
  if (jwk["use"] !== undefined && jwk["use"] !== "sig") {
    return false;
  }
  if (jwk["alg"] !== undefined && jwk["alg"] !== alg) {
    return false;
  }
  if (alg === "RS256") {
    return jwk["kty"] === "RSA";
  }
  return jwk["kty"] === "EC" && jwk["crv"] === "P-256";
}

/**
 * Verifies OIDC/SSO Bearer JWTs (RS256 / ES256) against a remote JWKS URL or static JWKS
 * via Node `crypto.createPublicKey({ key, format: "jwk" })`, validating `iss`, `aud`, `exp`, `nbf`,
 * and mapping role/groups claims to ADMIN or MODERATOR with strict PRD §5.4 separation of duties.
 */
export class OidcJwksStaffAuthVerifier implements StaffAuthVerifier {
  private readonly issuer: string;
  private readonly audiences: ReadonlySet<string>;
  private readonly jwksUri: string | null;
  private readonly staticJwks: JsonWebKeySet | null;
  private readonly roleClaim: string | null;
  private readonly adminRoles: ReadonlySet<string>;
  private readonly moderatorRoles: ReadonlySet<string>;
  private readonly clockSkewSeconds: number;
  private readonly jwksCacheTtlMs: number;
  private readonly jwksFetchTimeoutMs: number;
  private readonly jwksRefreshCooldownMs: number;
  private readonly fetchImpl: FetchLike;
  private readonly clock: () => Date;

  private cachedKeys: readonly Record<string, unknown>[] | null = null;
  private cacheExpiresAtMs = 0;
  private lastForceRefreshAtMs = Number.NEGATIVE_INFINITY;

  constructor(options: OidcJwksStaffAuthOptions) {
    this.issuer = options.issuer.trim();
    if (!this.issuer) {
      throw new Error("OidcJwksStaffAuthVerifier requires a non-empty issuer.");
    }
    const audList = (Array.isArray(options.audience) ? options.audience : [options.audience])
      .map((a) => a.trim())
      .filter((a) => a.length > 0);
    if (audList.length === 0) {
      throw new Error("OidcJwksStaffAuthVerifier requires at least one audience.");
    }
    this.audiences = new Set(audList);
    this.jwksUri = options.jwksUri?.trim() || null;
    this.staticJwks = options.staticJwks ?? null;
    if (!this.jwksUri && !this.staticJwks) {
      throw new Error("OidcJwksStaffAuthVerifier requires either jwksUri or staticJwks.");
    }
    this.roleClaim = options.roleClaim?.trim() || null;
    this.adminRoles = new Set(
      (options.adminRoles ?? DEFAULT_ADMIN_ROLES)
        .map((r) => r.trim().toLowerCase())
        .filter((r) => r.length > 0),
    );
    this.moderatorRoles = new Set(
      (options.moderatorRoles ?? DEFAULT_MODERATOR_ROLES)
        .map((r) => r.trim().toLowerCase())
        .filter((r) => r.length > 0),
    );
    this.clockSkewSeconds = options.clockSkewSeconds ?? DEFAULT_CLOCK_SKEW_SECONDS;
    this.jwksCacheTtlMs = options.jwksCacheTtlMs ?? DEFAULT_JWKS_CACHE_TTL_MS;
    this.jwksFetchTimeoutMs =
      options.jwksFetchTimeoutMs !== undefined &&
      Number.isFinite(options.jwksFetchTimeoutMs) &&
      options.jwksFetchTimeoutMs > 0
        ? options.jwksFetchTimeoutMs
        : DEFAULT_JWKS_FETCH_TIMEOUT_MS;
    this.jwksRefreshCooldownMs =
      options.jwksRefreshCooldownMs !== undefined &&
      Number.isFinite(options.jwksRefreshCooldownMs) &&
      options.jwksRefreshCooldownMs >= 0
        ? options.jwksRefreshCooldownMs
        : DEFAULT_JWKS_COOLDOWN_MS;
    this.fetchImpl = options.fetch ?? ((input, init) => fetch(input, init));
    this.clock = options.clock ?? (() => new Date());
  }

  private async loadJwks(forceRefresh: boolean): Promise<{
    readonly keys: readonly Record<string, unknown>[];
    readonly fetched: boolean;
  }> {
    if (this.staticJwks) {
      return { keys: this.staticJwks.keys, fetched: false };
    }
    const nowMs = this.clock().getTime();
    if (!forceRefresh && this.cachedKeys && nowMs < this.cacheExpiresAtMs) {
      return { keys: this.cachedKeys, fetched: false };
    }
    if (forceRefresh && nowMs - this.lastForceRefreshAtMs < this.jwksRefreshCooldownMs) {
      return { keys: this.cachedKeys ?? [], fetched: false };
    }
    if (!this.jwksUri) {
      return { keys: [], fetched: false };
    }
    if (forceRefresh) {
      this.lastForceRefreshAtMs = nowMs;
    }
    try {
      const response = await this.fetchImpl(this.jwksUri, {
        method: "GET",
        headers: { accept: "application/json" },
        signal: AbortSignal.timeout(this.jwksFetchTimeoutMs),
      });
      if (!response.ok) {
        return { keys: this.cachedKeys ?? [], fetched: true };
      }
      const parsed = (await response.json()) as { keys?: unknown };
      if (!Array.isArray(parsed.keys)) {
        return { keys: this.cachedKeys ?? [], fetched: true };
      }
      const validKeys = parsed.keys.filter(
        (k): k is Record<string, unknown> =>
          typeof k === "object" && k !== null && !Array.isArray(k),
      );
      this.cachedKeys = validKeys;
      this.cacheExpiresAtMs = nowMs + this.jwksCacheTtlMs;
      return { keys: validKeys, fetched: true };
    } catch {
      return { keys: this.cachedKeys ?? [], fetched: true };
    }
  }

  private verifyWithKeys(
    keys: readonly Record<string, unknown>[],
    alg: "RS256" | "ES256",
    kid: string | undefined,
    signingInput: Buffer,
    proofBuf: Buffer,
  ): boolean {
    if (alg === "ES256" && proofBuf.byteLength !== 64) {
      return false;
    }
    for (const jwk of keys) {
      if (!isJwkCompatible(jwk, alg, kid)) {
        continue;
      }
      try {
        const publicKey = createPublicKey({
          key: jwk as JsonWebKey,
          format: "jwk",
        });
        const ok =
          alg === "ES256"
            ? verifyCryptoProof(
                "sha256",
                signingInput,
                { key: publicKey, dsaEncoding: "ieee-p1363" },
                proofBuf,
              )
            : verifyCryptoProof("sha256", signingInput, publicKey, proofBuf);
        if (ok) {
          return true;
        }
      } catch {
        // Try next candidate JWK.
      }
    }
    return false;
  }

  private resolveRole(payload: Record<string, unknown>): StaffRole | null {
    const rawValues = this.roleClaim
      ? extractClaimStrings(payload[this.roleClaim])
      : [
          ...extractClaimStrings(payload["role"]),
          ...extractClaimStrings(payload["roles"]),
          ...extractClaimStrings(payload["groups"]),
        ];

    const normalized = rawValues.map((v) => v.toLowerCase());
    const hasAdmin = normalized.some((v) => this.adminRoles.has(v));
    const hasModerator = normalized.some((v) => this.moderatorRoles.has(v));
    if (hasAdmin && hasModerator) {
      // Enforce strict separation of duties between ADMIN and MODERATOR (PRD §5.4).
      return null;
    }
    if (hasAdmin) return "ADMIN";
    if (hasModerator) return "MODERATOR";
    return null;
  }

  async verify(authorizationHeader: string | undefined): Promise<StaffPrincipal | null> {
    const jwt = parseBearerToken(authorizationHeader);
    if (!jwt) {
      return null;
    }
    const parts = jwt.split(".");
    if (parts.length !== 3) {
      return null;
    }
    const [headerB64, payloadB64, proofB64] = parts;
    if (!headerB64 || !payloadB64 || !proofB64) {
      return null;
    }

    const header = decodeBase64UrlJson(headerB64);
    const payload = decodeBase64UrlJson(payloadB64);
    if (!header || !payload) {
      return null;
    }

    const alg = header["alg"];
    if (alg !== "RS256" && alg !== "ES256") {
      return null;
    }
    const kid =
      typeof header["kid"] === "string" && header["kid"].trim() ? header["kid"].trim() : undefined;

    if (payload["iss"] !== this.issuer) {
      return null;
    }

    const tokenAudiences = extractClaimStrings(payload["aud"]);
    if (!tokenAudiences.some((aud) => this.audiences.has(aud))) {
      return null;
    }

    const exp = payload["exp"];
    if (typeof exp !== "number" || !Number.isFinite(exp)) {
      return null;
    }
    const nowSec = Math.floor(this.clock().getTime() / 1000);
    if (nowSec > exp + this.clockSkewSeconds) {
      return null;
    }

    const nbf = payload["nbf"];
    if (nbf !== undefined) {
      if (typeof nbf !== "number" || !Number.isFinite(nbf)) {
        return null;
      }
      if (nowSec + this.clockSkewSeconds < nbf) {
        return null;
      }
    }

    const subject =
      typeof payload["email"] === "string" && payload["email"].trim()
        ? payload["email"].trim()
        : typeof payload["sub"] === "string" && payload["sub"].trim()
          ? payload["sub"].trim()
          : "";
    if (!subject) {
      return null;
    }

    const role = this.resolveRole(payload);
    if (!role) {
      return null;
    }

    const signingInput = Buffer.from(`${headerB64}.${payloadB64}`, "utf8");
    const proofBuf = Buffer.from(proofB64, "base64url");

    const initial = await this.loadJwks(false);
    let verified = this.verifyWithKeys(initial.keys, alg, kid, signingInput, proofBuf);
    if (!verified && !initial.fetched && this.jwksUri && !this.staticJwks) {
      const refreshed = await this.loadJwks(true);
      if (refreshed.fetched) {
        verified = this.verifyWithKeys(refreshed.keys, alg, kid, signingInput, proofBuf);
      }
    }

    if (!verified) {
      return null;
    }

    return { subject, role };
  }
}

function readPrefixedEnv(
  env: NodeJS.ProcessEnv,
  prefixes: readonly string[],
  suffix: string,
): string | undefined {
  for (const prefix of prefixes) {
    const value = env[`${prefix}_${suffix}`]?.trim();
    if (value) {
      return value;
    }
  }
  return undefined;
}

export function createOidcStaffAuthVerifierFromEnv(
  env: NodeJS.ProcessEnv = process.env,
  options: OidcStaffAuthEnvOptions = {},
): OidcJwksStaffAuthVerifier | null {
  const prefixes =
    options.envPrefixes && options.envPrefixes.length > 0 ? options.envPrefixes : ["WORDWAY_OIDC"];

  const issuer = readPrefixedEnv(env, prefixes, "ISSUER");
  const audienceList = parseCsvList(readPrefixedEnv(env, prefixes, "AUDIENCE"));
  const jwksUri = readPrefixedEnv(env, prefixes, "JWKS_URL");
  const staticJwks = parseJwksJson(readPrefixedEnv(env, prefixes, "JWKS_JSON"));

  if (!issuer || !audienceList || (!jwksUri && !staticJwks)) {
    return null;
  }

  const roleClaim = readPrefixedEnv(env, prefixes, "ROLE_CLAIM");
  const adminRoles = parseCsvList(readPrefixedEnv(env, prefixes, "ADMIN_ROLES"));
  const moderatorRoles = parseCsvList(readPrefixedEnv(env, prefixes, "MODERATOR_ROLES"));

  return new OidcJwksStaffAuthVerifier({
    issuer,
    audience: audienceList,
    ...(jwksUri ? { jwksUri } : {}),
    ...(staticJwks ? { staticJwks } : {}),
    ...(roleClaim ? { roleClaim } : {}),
    ...(adminRoles ? { adminRoles } : {}),
    ...(moderatorRoles ? { moderatorRoles } : {}),
    ...(options.fetch ? { fetch: options.fetch } : {}),
    ...(options.clock ? { clock: options.clock } : {}),
  });
}
