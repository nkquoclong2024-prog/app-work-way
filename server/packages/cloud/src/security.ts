import {
  createHash,
  createHmac,
  createPrivateKey,
  createPublicKey,
  createSign,
  timingSafeEqual,
  verify as verifySignature,
  type JsonWebKey,
} from "node:crypto";
import {
  InMemoryAppAttestKeyStore,
  type AppAttestKeyBinding,
  type AppAttestKeyStore,
} from "./state-store.js";

export interface AttestationVerificationResult {
  readonly valid: boolean;
  readonly reason?: string;
}

export interface AttestationVerificationContext {
  readonly platform?: string;
  readonly appVersion?: string;
  readonly clientIp?: string;
}

/**
 * Verifies Android Play Integrity / iOS App Attest tokens bound to X-Device-Id (ADR-0003).
 */
export interface AppAttestationVerifier {
  verify(
    deviceId: string,
    token: string,
    context?: AttestationVerificationContext,
  ): Promise<AttestationVerificationResult> | AttestationVerificationResult;
}

export interface AdminPrincipal {
  readonly subject: string;
  readonly role: "ADMIN" | "MODERATOR";
}

export interface AdminAuthVerifier {
  verify(authorizationHeader: string | undefined): Promise<AdminPrincipal | null> | AdminPrincipal | null;
}

const UUID_REGEX =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const SEMVER_REGEX = /^(\d+)\.(\d+)\.(\d+)(?:-[0-9A-Za-z.-]+)?$/;

export function isValidUuid(value: string): boolean {
  return UUID_REGEX.test(value.trim());
}

export function isValidSemver(value: string): boolean {
  return SEMVER_REGEX.test(value.trim());
}

/**
 * Returns -1 if current < minimum, 0 if equal, 1 if current > minimum.
 */
export function compareSemver(current: string, minimum: string): number {
  const curMatch = SEMVER_REGEX.exec(current.trim());
  const minMatch = SEMVER_REGEX.exec(minimum.trim());
  if (!curMatch || !minMatch) {
    return -1;
  }
  for (let i = 1; i <= 3; i += 1) {
    const a = Number(curMatch[i]);
    const b = Number(minMatch[i]);
    if (a !== b) {
      return a < b ? -1 : 1;
    }
  }
  return 0;
}

export function signTestAttestationToken(deviceId: string, secret: string): string {
  const sig = createHmac("sha256", secret).update(deviceId.trim().toLowerCase()).digest("hex");
  return `ww-attest.${sig}`;
}

export function createHmacAttestationVerifier(secret: string): AppAttestationVerifier {
  return {
    verify(deviceId: string, token: string): AttestationVerificationResult {
      const trimmed = token.trim();
      if (trimmed.length < 16 || !trimmed.startsWith("ww-attest.")) {
        return { valid: false, reason: "Invalid attestation token format" };
      }
      const expected = signTestAttestationToken(deviceId, secret);
      const a = Buffer.from(trimmed, "utf8");
      const b = Buffer.from(expected, "utf8");
      if (a.length !== b.length || !timingSafeEqual(a, b)) {
        return { valid: false, reason: "Attestation signature mismatch" };
      }
      return { valid: true };
    },
  };
}

export function createStaticAdminBearerVerifier(
  tokens: Readonly<Record<string, AdminPrincipal>>,
): AdminAuthVerifier {
  return {
    verify(authorizationHeader: string | undefined): AdminPrincipal | null {
      if (!authorizationHeader) {
        return null;
      }
      const prefix = "Bearer ";
      if (!authorizationHeader.startsWith(prefix)) {
        return null;
      }
      const rawToken = authorizationHeader.slice(prefix.length).trim();
      if (!rawToken) {
        return null;
      }
      return tokens[rawToken] ?? null;
    },
  };
}

function constantTimeHexEqual(aHex: string, bHex: string): boolean {
  const a = Buffer.from(aHex.trim().toLowerCase(), "utf8");
  const b = Buffer.from(bHex.trim().toLowerCase(), "utf8");
  return a.length > 0 && a.length === b.length && timingSafeEqual(a, b);
}

function isPlayIntegrityNonceBoundToDevice(nonce: string, deviceId: string): boolean {
  const trimmed = nonce.trim();
  if (!trimmed) return false;
  const normalizedDeviceId = deviceId.trim().toLowerCase();
  if (trimmed.toLowerCase() === normalizedDeviceId) {
    return true;
  }

  const sha256Hex = createHash("sha256").update(normalizedDeviceId, "utf8").digest("hex");
  const sha256B64Url = createHash("sha256").update(normalizedDeviceId, "utf8").digest("base64url");
  if (trimmed.toLowerCase() === sha256Hex || trimmed === sha256B64Url) {
    return true;
  }

  try {
    const decoded = Buffer.from(trimmed, "base64url").toString("utf8").trim();
    const decodedLower = decoded.toLowerCase();
    if (decodedLower === normalizedDeviceId || decodedLower.startsWith(`${normalizedDeviceId}:`)) {
      return true;
    }
    if (decoded.startsWith("{") && decoded.endsWith("}")) {
      const parsed = JSON.parse(decoded) as Record<string, unknown>;
      const bound = parsed["device_id"] ?? parsed["deviceId"];
      if (typeof bound === "string" && bound.trim().toLowerCase() === normalizedDeviceId) {
        return true;
      }
    }
  } catch {
    // Non-base64url or non-JSON nonce falls through to rejection.
  }

  return false;
}

export interface GoogleServiceAccountCredentials {
  readonly client_email: string;
  readonly private_key: string;
  readonly token_uri?: string;
}

export interface GoogleServiceAccountTokenProviderOptions {
  readonly serviceAccountJson: string;
  readonly scope?: string;
  readonly tokenUri?: string;
  readonly fetchImpl?: typeof fetch;
  readonly clock?: () => Date;
  readonly refreshSkewSeconds?: number;
}

const DEFAULT_GOOGLE_OAUTH_TOKEN_URI = "https://oauth2.googleapis.com/token";
const DEFAULT_PLAY_INTEGRITY_OAUTH_SCOPE = "https://www.googleapis.com/auth/playintegrity";

function normalizePem(rawPem: string): string {
  return rawPem.trim().replace(/\\n/g, "\n");
}

function encodeBase64UrlJson(obj: Record<string, unknown>): string {
  return Buffer.from(JSON.stringify(obj), "utf8").toString("base64url");
}

export function parseGoogleServiceAccountJson(
  rawJson: string,
): GoogleServiceAccountCredentials {
  let parsed: unknown;
  try {
    parsed = JSON.parse(rawJson);
  } catch {
    throw new Error("Google service account JSON is malformed.");
  }
  if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) {
    throw new Error("Google service account JSON must be an object.");
  }
  const obj = parsed as Record<string, unknown>;
  const clientEmail = typeof obj["client_email"] === "string" ? obj["client_email"].trim() : "";
  const privateKey =
    typeof obj["private_key"] === "string" ? normalizePem(obj["private_key"]) : "";
  const tokenUri = typeof obj["token_uri"] === "string" ? obj["token_uri"].trim() : undefined;
  if (!clientEmail || !privateKey) {
    throw new Error("Google service account JSON requires client_email and private_key.");
  }
  return {
    client_email: clientEmail,
    private_key: privateKey,
    ...(tokenUri ? { token_uri: tokenUri } : {}),
  };
}

/**
 * Exchanges a Google Cloud service-account JSON credential for short-lived OAuth2 Bearer access
 * tokens using RS256 signed JWT assertions (`urn:ietf:params:oauth:grant-type:jwt-bearer`),
 * caching the token in memory and refreshing 60s before expiry.
 */
export function createGoogleServiceAccountTokenProvider(
  options: GoogleServiceAccountTokenProviderOptions,
): () => Promise<string> {
  const credentials = parseGoogleServiceAccountJson(options.serviceAccountJson);
  const privateKeyObj = createPrivateKey(credentials.private_key);
  const scope = (options.scope ?? DEFAULT_PLAY_INTEGRITY_OAUTH_SCOPE).trim();
  const tokenUri = (options.tokenUri ?? credentials.token_uri ?? DEFAULT_GOOGLE_OAUTH_TOKEN_URI).trim();
  const fetchImpl = options.fetchImpl ?? fetch;
  const clock = options.clock ?? (() => new Date());
  const refreshSkewMs = Math.max(0, options.refreshSkewSeconds ?? 60) * 1000;

  let cached: { readonly accessToken: string; readonly expiresAtMs: number } | null = null;

  return async (): Promise<string> => {
    const nowMs = clock().getTime();
    if (cached && nowMs < cached.expiresAtMs - refreshSkewMs) {
      return cached.accessToken;
    }

    const nowSec = Math.floor(nowMs / 1000);
    const header = encodeBase64UrlJson({ alg: "RS256", typ: "JWT" });
    const claims = encodeBase64UrlJson({
      iss: credentials.client_email,
      scope,
      aud: tokenUri,
      iat: nowSec,
      exp: nowSec + 3600,
    });
    const signingInput = `${header}.${claims}`;
    const signer = createSign("RSA-SHA256");
    signer.update(signingInput);
    signer.end();
    const signature = signer.sign(privateKeyObj).toString("base64url");
    const assertion = `${signingInput}.${signature}`;

    const body = new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion,
    }).toString();

    const response = await fetchImpl(tokenUri, {
      method: "POST",
      headers: {
        "content-type": "application/x-www-form-urlencoded",
      },
      body,
    });
    if (!response.ok) {
      throw new Error(`Google OAuth2 token exchange failed with HTTP ${response.status}.`);
    }

    const payload = (await response.json()) as {
      readonly access_token?: unknown;
      readonly expires_in?: unknown;
    };
    const accessToken =
      typeof payload.access_token === "string" ? payload.access_token.trim() : "";
    if (!accessToken) {
      throw new Error("Google OAuth2 token response missing access_token.");
    }
    const expiresInSec =
      typeof payload.expires_in === "number" &&
      Number.isFinite(payload.expires_in) &&
      payload.expires_in > 0
        ? payload.expires_in
        : 3600;

    cached = {
      accessToken,
      expiresAtMs: nowMs + expiresInSec * 1000,
    };
    return accessToken;
  };
}

export interface PlayIntegrityVerifierOptions {
  readonly packageName: string;
  readonly accessToken?: string;
  readonly serviceAccountJson?: string;
  readonly getAccessToken?: () => Promise<string> | string;
  readonly allowedDeviceVerdicts?: readonly string[];
  readonly allowedCertificateSha256Digests?: readonly string[];
  readonly maxTokenAgeMs?: number;
  readonly apiBaseUrl?: string;
  readonly fetchImpl?: typeof fetch;
  readonly clock?: () => Date;
  readonly nonceMatcher?: (nonce: string, deviceId: string) => boolean;
}

interface PlayIntegrityDecodeResponse {
  readonly tokenPayloadExternal?: {
    readonly requestDetails?: {
      readonly requestPackageName?: string;
      readonly nonce?: string;
      readonly timestampMillis?: string | number;
    };
    readonly appIntegrity?: {
      readonly appRecognitionVerdict?: string;
      readonly packageName?: string;
      readonly certificateSha256Digest?: readonly string[];
    };
    readonly deviceIntegrity?: {
      readonly deviceRecognitionVerdict?: readonly string[];
    };
  };
}

const DEFAULT_PLAY_DEVICE_VERDICTS: readonly string[] = [
  "MEETS_DEVICE_INTEGRITY",
  "MEETS_STRONG_INTEGRITY",
];

/**
 * Verifies Android Google Play Integrity tokens via Google's decodeIntegrityToken API,
 * validating packageName, PLAY_RECOGNIZED app verdict, device integrity verdict, token freshness,
 * optional signing certificate digests, and nonce binding to X-Device-Id (ADR-0003).
 */
export class PlayIntegrityAttestationVerifier implements AppAttestationVerifier {
  private readonly packageName: string;
  private readonly getAccessToken: () => Promise<string> | string;
  private readonly allowedDeviceVerdicts: ReadonlySet<string>;
  private readonly allowedCertDigests: ReadonlySet<string>;
  private readonly maxTokenAgeMs: number;
  private readonly apiBaseUrl: string;
  private readonly fetchImpl: typeof fetch;
  private readonly clock: () => Date;
  private readonly nonceMatcher: (nonce: string, deviceId: string) => boolean;

  constructor(options: PlayIntegrityVerifierOptions) {
    this.packageName = options.packageName.trim();
    if (!this.packageName) {
      throw new Error("PlayIntegrityAttestationVerifier requires a non-empty packageName.");
    }
    this.fetchImpl = options.fetchImpl ?? fetch;
    this.clock = options.clock ?? (() => new Date());

    const tokenFn =
      options.getAccessToken ??
      (options.serviceAccountJson?.trim()
        ? createGoogleServiceAccountTokenProvider({
            serviceAccountJson: options.serviceAccountJson,
            fetchImpl: this.fetchImpl,
            clock: this.clock,
          })
        : options.accessToken !== undefined
          ? () => options.accessToken ?? ""
          : null);
    if (!tokenFn) {
      throw new Error(
        "PlayIntegrityAttestationVerifier requires serviceAccountJson, getAccessToken, or accessToken.",
      );
    }
    this.getAccessToken = tokenFn;
    this.allowedDeviceVerdicts = new Set(
      options.allowedDeviceVerdicts ?? DEFAULT_PLAY_DEVICE_VERDICTS,
    );
    this.allowedCertDigests = new Set(options.allowedCertificateSha256Digests ?? []);
    this.maxTokenAgeMs = options.maxTokenAgeMs ?? 5 * 60 * 1000;
    this.apiBaseUrl = (options.apiBaseUrl ?? "https://playintegrity.googleapis.com").replace(
      /\/+$/,
      "",
    );
    this.nonceMatcher = options.nonceMatcher ?? isPlayIntegrityNonceBoundToDevice;
  }

  async verify(deviceId: string, token: string): Promise<AttestationVerificationResult> {
    const trimmedToken = token.trim();
    if (!trimmedToken || trimmedToken.startsWith("ww-attest.")) {
      return { valid: false, reason: "Invalid Play Integrity token format." };
    }

    let accessToken: string;
    try {
      accessToken = (await this.getAccessToken()).trim();
    } catch {
      return { valid: false, reason: "Play Integrity OAuth2 access token exchange failed." };
    }
    if (!accessToken || accessToken.startsWith("{")) {
      return { valid: false, reason: "Play Integrity verifier missing valid Google API OAuth access token." };
    }

    let response: Response;
    try {
      const endpoint = `${this.apiBaseUrl}/v1/${encodeURIComponent(this.packageName)}:decodeIntegrityToken`;
      response = await this.fetchImpl(endpoint, {
        method: "POST",
        headers: {
          authorization: `Bearer ${accessToken}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({ integrity_token: trimmedToken }),
      });
    } catch {
      return { valid: false, reason: "Play Integrity API request failed." };
    }

    if (!response.ok) {
      return {
        valid: false,
        reason: `Play Integrity API returned HTTP ${response.status}.`,
      };
    }

    let decoded: PlayIntegrityDecodeResponse;
    try {
      decoded = (await response.json()) as PlayIntegrityDecodeResponse;
    } catch {
      return { valid: false, reason: "Play Integrity API returned malformed JSON." };
    }

    const payload = decoded.tokenPayloadExternal;
    const reqDetails = payload?.requestDetails;
    const appIntegrity = payload?.appIntegrity;
    const deviceIntegrity = payload?.deviceIntegrity;
    if (!reqDetails || !appIntegrity || !deviceIntegrity) {
      return { valid: false, reason: "Play Integrity payload missing required integrity blocks." };
    }

    if (
      reqDetails.requestPackageName !== this.packageName ||
      appIntegrity.packageName !== this.packageName
    ) {
      return { valid: false, reason: "Play Integrity packageName mismatch." };
    }

    if (appIntegrity.appRecognitionVerdict !== "PLAY_RECOGNIZED") {
      return {
        valid: false,
        reason: `Play Integrity appRecognitionVerdict rejected (${appIntegrity.appRecognitionVerdict ?? "missing"}).`,
      };
    }

    if (this.allowedCertDigests.size > 0) {
      const certs = appIntegrity.certificateSha256Digest ?? [];
      if (!certs.some((digest) => this.allowedCertDigests.has(digest))) {
        return { valid: false, reason: "Play Integrity signing certificate digest mismatch." };
      }
    }

    const deviceVerdicts = deviceIntegrity.deviceRecognitionVerdict ?? [];
    if (!deviceVerdicts.some((verdict) => this.allowedDeviceVerdicts.has(verdict))) {
      return {
        valid: false,
        reason: "Play Integrity deviceRecognitionVerdict failed integrity policy.",
      };
    }

    if (reqDetails.timestampMillis !== undefined) {
      const issuedMs = Number(reqDetails.timestampMillis);
      const nowMs = this.clock().getTime();
      if (!Number.isFinite(issuedMs) || nowMs - issuedMs > this.maxTokenAgeMs || issuedMs - nowMs > 60_000) {
        return { valid: false, reason: "Play Integrity token timestamp expired or out of bounds." };
      }
    }

    if (!reqDetails.nonce || !this.nonceMatcher(reqDetails.nonce, deviceId)) {
      return { valid: false, reason: "Play Integrity nonce is not bound to X-Device-Id." };
    }

    return { valid: true };
  }
}

export interface AppAttestVerifiedPayload {
  readonly valid: boolean;
  readonly keyId?: string;
  readonly appIdHashHex?: string;
  readonly teamId?: string;
  readonly bundleId?: string;
  readonly boundDeviceId?: string;
  readonly counter?: number;
  readonly environment?: "production" | "development";
  readonly publicKeyPem?: string;
  readonly publicKeyJwk?: Record<string, unknown>;
  readonly reason?: string;
}

export interface AppAttestAssertionDecoder {
  verifyPayload(input: {
    readonly deviceId: string;
    readonly token: string;
    readonly expectedTeamId: string;
    readonly expectedBundleId: string;
    readonly expectedAppIdHashHex: string;
  }): Promise<AppAttestVerifiedPayload> | AppAttestVerifiedPayload;
}

export interface AppAttestVerifierOptions {
  readonly teamId: string;
  readonly bundleId: string;
  readonly requireProductionEnvironment?: boolean;
  readonly requirePreRegisteredKey?: boolean;
  readonly nodeEnv?: string;
  readonly keyStore?: AppAttestKeyStore;
  readonly assertionDecoder?: AppAttestAssertionDecoder;
}

interface BuiltInAppAttestEnvelope {
  readonly key_id?: unknown;
  readonly device_id?: unknown;
  readonly authenticator_data?: unknown;
  readonly client_data?: unknown;
  readonly signature?: unknown;
  readonly public_key_jwk?: unknown;
  readonly public_key_pem?: unknown;
  readonly environment?: unknown;
}

async function verifyBuiltInEs256AppAttestPayload(
  token: string,
  options: {
    readonly requirePreRegisteredKey: boolean;
    readonly keyStore: AppAttestKeyStore;
  },
): Promise<AppAttestVerifiedPayload> {
  let envelope: BuiltInAppAttestEnvelope;
  try {
    const raw = Buffer.from(token, "base64url").toString("utf8");
    const parsed = JSON.parse(raw) as unknown;
    if (typeof parsed !== "object" || parsed === null) {
      return { valid: false, reason: "App Attest envelope is not a JSON object." };
    }
    envelope = parsed as BuiltInAppAttestEnvelope;
  } catch {
    return { valid: false, reason: "Malformed App Attest payload encoding." };
  }

  const keyId = typeof envelope.key_id === "string" ? envelope.key_id.trim() : "";
  const envelopeDeviceId = typeof envelope.device_id === "string" ? envelope.device_id.trim() : "";
  const authDataB64 =
    typeof envelope.authenticator_data === "string" ? envelope.authenticator_data.trim() : "";
  const clientDataB64 =
    typeof envelope.client_data === "string" ? envelope.client_data.trim() : "";
  const signatureB64 = typeof envelope.signature === "string" ? envelope.signature.trim() : "";
  const environment =
    envelope.environment === "development"
      ? "development"
      : envelope.environment === "production" || envelope.environment === undefined
        ? "production"
        : null;

  if (!keyId || !envelopeDeviceId || !authDataB64 || !clientDataB64 || !signatureB64 || !environment) {
    return { valid: false, reason: "App Attest envelope missing required assertion fields." };
  }

  const authData = Buffer.from(authDataB64, "base64url");
  if (authData.byteLength < 37) {
    return { valid: false, reason: "App Attest authenticator_data must be at least 37 bytes." };
  }
  const appIdHashHex = authData.subarray(0, 32).toString("hex");
  const counter = authData.readUInt32BE(33);

  const clientDataBuf = Buffer.from(clientDataB64, "base64url");
  let clientBoundDeviceId = envelopeDeviceId;
  try {
    const clientJson = JSON.parse(clientDataBuf.toString("utf8")) as Record<string, unknown>;
    const clientDev = clientJson["device_id"] ?? clientJson["deviceId"];
    if (typeof clientDev === "string" && clientDev.trim()) {
      if (clientDev.trim().toLowerCase() !== envelopeDeviceId.toLowerCase()) {
        return { valid: false, reason: "App Attest client_data device_id mismatch." };
      }
      clientBoundDeviceId = clientDev.trim();
    }
  } catch {
    // Allow non-JSON opaque client_data only when UTF-8 equals device_id.
    if (clientDataBuf.toString("utf8").trim().toLowerCase() !== envelopeDeviceId.toLowerCase()) {
      return { valid: false, reason: "App Attest client_data is not bound to device_id." };
    }
  }

  const sigBuf = Buffer.from(signatureB64, "base64url");
  const clientDataHash = createHash("sha256").update(clientDataBuf).digest();
  const signedPayload = Buffer.concat([authData, clientDataHash]);

  const registeredBinding = await options.keyStore.getKeyBinding(keyId);
  let resolvedPem: string | undefined;
  let resolvedJwk: Record<string, unknown> | undefined;

  try {
    let publicKey: ReturnType<typeof createPublicKey> | null = null;
    if (registeredBinding?.publicKeyPem) {
      publicKey = createPublicKey(registeredBinding.publicKeyPem);
      resolvedPem = registeredBinding.publicKeyPem;
    } else if (registeredBinding?.publicKeyJwk) {
      publicKey = createPublicKey({
        key: registeredBinding.publicKeyJwk as JsonWebKey,
        format: "jwk",
      });
      resolvedJwk = registeredBinding.publicKeyJwk;
    } else if (options.requirePreRegisteredKey) {
      return {
        valid: false,
        reason: "App Attest keyId is not registered in the trusted key registry.",
      };
    } else if (registeredBinding) {
      return {
        valid: false,
        reason: "Registered App Attest keyId is missing its attested public key.",
      };
    } else if (typeof envelope.public_key_pem === "string" && envelope.public_key_pem.trim()) {
      publicKey = createPublicKey(envelope.public_key_pem);
      resolvedPem = envelope.public_key_pem;
    } else if (typeof envelope.public_key_jwk === "object" && envelope.public_key_jwk !== null) {
      publicKey = createPublicKey({
        key: envelope.public_key_jwk as JsonWebKey,
        format: "jwk",
      });
      resolvedJwk = envelope.public_key_jwk as Record<string, unknown>;
    }

    if (!publicKey) {
      return { valid: false, reason: "App Attest assertion missing verification public key." };
    }
    const ok = verifySignature(
      "sha256",
      signedPayload,
      { key: publicKey, dsaEncoding: "ieee-p1363" },
      sigBuf,
    );
    if (!ok) {
      return { valid: false, reason: "App Attest ES256 assertion signature invalid." };
    }
  } catch {
    return { valid: false, reason: "App Attest public key or signature verification failed." };
  }

  return {
    valid: true,
    keyId,
    appIdHashHex,
    boundDeviceId: clientBoundDeviceId,
    counter,
    environment,
    ...(resolvedPem ? { publicKeyPem: resolvedPem } : {}),
    ...(resolvedJwk ? { publicKeyJwk: resolvedJwk } : {}),
  };
}

/**
 * Verifies Apple App Attest attestation/assertion payloads bound to X-Device-Id,
 * enforcing App ID hash (sha256(teamId.bundleId)), production AAGUID environment,
 * trusted key registry lookup, one-to-one keyId-to-device binding, and strictly increasing
 * assertion counters persisted in AppAttestKeyStore (ADR-0003).
 */
export class AppAttestVerifier implements AppAttestationVerifier {
  private readonly teamId: string;
  private readonly bundleId: string;
  private readonly expectedAppIdHashHex: string;
  private readonly requireProductionEnvironment: boolean;
  private readonly requirePreRegisteredKey: boolean;
  private readonly keyStore: AppAttestKeyStore;
  private readonly assertionDecoder: AppAttestAssertionDecoder | null;

  constructor(options: AppAttestVerifierOptions) {
    this.teamId = options.teamId.trim();
    this.bundleId = options.bundleId.trim();
    if (!this.teamId || !this.bundleId) {
      throw new Error("AppAttestVerifier requires non-empty teamId and bundleId.");
    }
    this.expectedAppIdHashHex = createHash("sha256")
      .update(`${this.teamId}.${this.bundleId}`, "utf8")
      .digest("hex");
    const effectiveNodeEnv = (options.nodeEnv ?? process.env["NODE_ENV"] ?? "").trim().toLowerCase();
    this.requireProductionEnvironment = options.requireProductionEnvironment ?? true;
    this.requirePreRegisteredKey =
      options.requirePreRegisteredKey ?? effectiveNodeEnv === "production";
    this.keyStore = options.keyStore ?? new InMemoryAppAttestKeyStore();
    this.assertionDecoder = options.assertionDecoder ?? null;
  }

  async registerKeyBinding(binding: AppAttestKeyBinding): Promise<void> {
    await this.keyStore.saveKeyBinding(binding);
  }

  async verify(deviceId: string, token: string): Promise<AttestationVerificationResult> {
    const trimmedToken = token.trim();
    if (!trimmedToken || trimmedToken.startsWith("ww-attest.")) {
      return { valid: false, reason: "Invalid Apple App Attest token format." };
    }

    const decoded = this.assertionDecoder
      ? await this.assertionDecoder.verifyPayload({
          deviceId,
          token: trimmedToken,
          expectedTeamId: this.teamId,
          expectedBundleId: this.bundleId,
          expectedAppIdHashHex: this.expectedAppIdHashHex,
        })
      : await verifyBuiltInEs256AppAttestPayload(trimmedToken, {
          requirePreRegisteredKey: this.requirePreRegisteredKey,
          keyStore: this.keyStore,
        });

    if (!decoded.valid) {
      return { valid: false, reason: decoded.reason ?? "App Attest verification failed." };
    }

    if (this.requireProductionEnvironment && decoded.environment === "development") {
      return { valid: false, reason: "Development App Attest environment rejected in production." };
    }

    const hasAppIdHash = typeof decoded.appIdHashHex === "string" && decoded.appIdHashHex.length > 0;
    const hasTeamAndBundle =
      typeof decoded.teamId === "string" &&
      decoded.teamId.length > 0 &&
      typeof decoded.bundleId === "string" &&
      decoded.bundleId.length > 0;

    if (!hasAppIdHash && !hasTeamAndBundle) {
      return { valid: false, reason: "App Attest payload missing App ID / team+bundle binding." };
    }
    if (
      hasAppIdHash &&
      !constantTimeHexEqual(decoded.appIdHashHex ?? "", this.expectedAppIdHashHex)
    ) {
      return { valid: false, reason: "App Attest App ID hash mismatch (teamId.bundleId)." };
    }
    if (decoded.teamId !== undefined && decoded.teamId !== this.teamId) {
      return { valid: false, reason: "App Attest teamId mismatch." };
    }
    if (decoded.bundleId !== undefined && decoded.bundleId !== this.bundleId) {
      return { valid: false, reason: "App Attest bundleId mismatch." };
    }

    const normalizedDeviceId = deviceId.trim().toLowerCase();
    if (!decoded.boundDeviceId || decoded.boundDeviceId.trim().toLowerCase() !== normalizedDeviceId) {
      return { valid: false, reason: "App Attest assertion is not bound to X-Device-Id." };
    }

    const keyId = decoded.keyId?.trim() ?? "";
    if (!keyId) {
      return { valid: false, reason: "App Attest payload missing keyId." };
    }

    const existing = await this.keyStore.getKeyBinding(keyId);
    if (existing && existing.deviceId.trim().toLowerCase() !== normalizedDeviceId) {
      return { valid: false, reason: "App Attest keyId is already bound to a different device." };
    }
    if (decoded.counter !== undefined) {
      if (!Number.isInteger(decoded.counter) || decoded.counter < 0) {
        return { valid: false, reason: "App Attest counter is invalid." };
      }
      if (existing) {
        const advanced = await this.keyStore.advanceCounter(keyId, decoded.counter);
        if (!advanced) {
          return { valid: false, reason: "App Attest assertion counter replay detected." };
        }
      } else {
        await this.keyStore.saveKeyBinding({
          keyId,
          deviceId: normalizedDeviceId,
          lastCounter: decoded.counter,
          ...(decoded.publicKeyPem ? { publicKeyPem: decoded.publicKeyPem } : {}),
          ...(decoded.publicKeyJwk ? { publicKeyJwk: decoded.publicKeyJwk } : {}),
        });
      }
    } else if (!existing) {
      await this.keyStore.saveKeyBinding({
        keyId,
        deviceId: normalizedDeviceId,
        lastCounter: 0,
        ...(decoded.publicKeyPem ? { publicKeyPem: decoded.publicKeyPem } : {}),
        ...(decoded.publicKeyJwk ? { publicKeyJwk: decoded.publicKeyJwk } : {}),
      });
    }

    return { valid: true };
  }
}

export interface CompositeProductionAttestationOptions {
  readonly androidVerifier: AppAttestationVerifier;
  readonly iosVerifier: AppAttestationVerifier;
  readonly nodeEnv?: string;
}

/**
 * Production App Attestation router dispatching X-Attestation-Platform (`android` | `ios`)
 * to Google Play Integrity or Apple App Attest while unconditionally rejecting dev HMAC tokens.
 */
export class CompositeProductionAttestationVerifier implements AppAttestationVerifier {
  private readonly androidVerifier: AppAttestationVerifier;
  private readonly iosVerifier: AppAttestationVerifier;
  private readonly nodeEnv: string;

  constructor(options: CompositeProductionAttestationOptions) {
    this.androidVerifier = options.androidVerifier;
    this.iosVerifier = options.iosVerifier;
    this.nodeEnv = (options.nodeEnv ?? process.env["NODE_ENV"] ?? "production").trim().toLowerCase();
  }

  async verify(
    deviceId: string,
    token: string,
    context?: AttestationVerificationContext,
  ): Promise<AttestationVerificationResult> {
    const trimmed = token.trim();
    if (trimmed.startsWith("ww-attest.")) {
      return {
        valid: false,
        reason:
          this.nodeEnv === "production"
            ? "Dev HMAC ww-attest.* tokens are unconditionally rejected when NODE_ENV=production."
            : "Dev HMAC ww-attest.* tokens are rejected by production attestation verifier.",
      };
    }

    const platform = context?.platform?.trim().toLowerCase();
    if (platform === "android") {
      return this.androidVerifier.verify(deviceId, trimmed, context);
    }
    if (platform === "ios") {
      return this.iosVerifier.verify(deviceId, trimmed, context);
    }
    return {
      valid: false,
      reason: "Missing or unsupported X-Attestation-Platform header (expected 'android' or 'ios').",
    };
  }
}

export interface JsonWebKeySet {
  readonly keys: readonly Record<string, unknown>[];
}

export interface OidcJwksAdminAuthOptions {
  readonly issuer: string;
  readonly audience: string | readonly string[];
  readonly jwksUri?: string;
  readonly staticJwks?: JsonWebKeySet;
  readonly roleClaim?: string;
  readonly adminRoles?: readonly string[];
  readonly moderatorRoles?: readonly string[];
  readonly clockSkewSeconds?: number;
  readonly jwksCacheTtlMs?: number;
  readonly fetchImpl?: typeof fetch;
  readonly clock?: () => Date;
}

const DEFAULT_ADMIN_ROLES: readonly string[] = ["admin", "wordway-admin"];
const DEFAULT_MODERATOR_ROLES: readonly string[] = ["moderator", "wordway-moderator"];

function decodeBase64UrlJson(segment: string): Record<string, unknown> | null {
  try {
    const raw = Buffer.from(segment, "base64url").toString("utf8");
    const parsed = JSON.parse(raw) as unknown;
    return typeof parsed === "object" && parsed !== null && !Array.isArray(parsed)
      ? (parsed as Record<string, unknown>)
      : null;
  } catch {
    return null;
  }
}

function extractStringValues(raw: unknown): string[] {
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

function isJwkCompatible(jwk: Record<string, unknown>, alg: "RS256" | "ES256", kid?: string): boolean {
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
 * Verifies OIDC/SSO Bearer JWTs (RS256 / ES256) against a remote JWKS endpoint or static JWKS,
 * validating iss, aud, exp, nbf, signature via Node crypto.createPublicKey(JWK), and mapping
 * role/roles/groups claims to canonical ADMIN or MODERATOR principals (F-42, PRD §5.4).
 */
export class OidcJwksAdminAuthVerifier implements AdminAuthVerifier {
  private readonly issuer: string;
  private readonly audiences: ReadonlySet<string>;
  private readonly jwksUri: string | null;
  private readonly staticJwks: JsonWebKeySet | null;
  private readonly roleClaim: string | null;
  private readonly adminRoles: ReadonlySet<string>;
  private readonly moderatorRoles: ReadonlySet<string>;
  private readonly clockSkewSeconds: number;
  private readonly jwksCacheTtlMs: number;
  private readonly fetchImpl: typeof fetch;
  private readonly clock: () => Date;

  private cachedKeys: readonly Record<string, unknown>[] | null = null;
  private cacheExpiresAtMs = 0;

  constructor(options: OidcJwksAdminAuthOptions) {
    this.issuer = options.issuer.trim();
    if (!this.issuer) {
      throw new Error("OidcJwksAdminAuthVerifier requires a non-empty issuer.");
    }
    const audList = (
      Array.isArray(options.audience) ? options.audience : [options.audience]
    )
      .map((a) => a.trim())
      .filter((a) => a.length > 0);
    if (audList.length === 0) {
      throw new Error("OidcJwksAdminAuthVerifier requires at least one audience.");
    }
    this.audiences = new Set(audList);
    this.jwksUri = options.jwksUri?.trim() || null;
    this.staticJwks = options.staticJwks ?? null;
    if (!this.jwksUri && !this.staticJwks) {
      throw new Error("OidcJwksAdminAuthVerifier requires either jwksUri or staticJwks.");
    }
    this.roleClaim = options.roleClaim?.trim() || null;
    this.adminRoles = new Set(
      (options.adminRoles ?? DEFAULT_ADMIN_ROLES).map((r) => r.trim().toLowerCase()),
    );
    this.moderatorRoles = new Set(
      (options.moderatorRoles ?? DEFAULT_MODERATOR_ROLES).map((r) => r.trim().toLowerCase()),
    );
    this.clockSkewSeconds = options.clockSkewSeconds ?? 30;
    this.jwksCacheTtlMs = options.jwksCacheTtlMs ?? 5 * 60 * 1000;
    this.fetchImpl = options.fetchImpl ?? fetch;
    this.clock = options.clock ?? (() => new Date());
  }

  private async loadJwks(forceRefresh: boolean): Promise<readonly Record<string, unknown>[]> {
    if (this.staticJwks) {
      return this.staticJwks.keys;
    }
    const nowMs = this.clock().getTime();
    if (!forceRefresh && this.cachedKeys && nowMs < this.cacheExpiresAtMs) {
      return this.cachedKeys;
    }
    if (!this.jwksUri) {
      return [];
    }
    try {
      const res = await this.fetchImpl(this.jwksUri, {
        method: "GET",
        headers: { accept: "application/json" },
      });
      if (!res.ok) {
        return this.cachedKeys ?? [];
      }
      const parsed = (await res.json()) as { keys?: unknown };
      if (!Array.isArray(parsed.keys)) {
        return this.cachedKeys ?? [];
      }
      const validKeys = parsed.keys.filter(
        (k): k is Record<string, unknown> =>
          typeof k === "object" && k !== null && !Array.isArray(k),
      );
      this.cachedKeys = validKeys;
      this.cacheExpiresAtMs = nowMs + this.jwksCacheTtlMs;
      return validKeys;
    } catch {
      return this.cachedKeys ?? [];
    }
  }

  private verifyWithKeys(
    keys: readonly Record<string, unknown>[],
    alg: "RS256" | "ES256",
    kid: string | undefined,
    signingInput: Buffer,
    signatureBuf: Buffer,
  ): boolean {
    if (alg === "ES256" && signatureBuf.byteLength !== 64) {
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
            ? verifySignature(
                "sha256",
                signingInput,
                { key: publicKey, dsaEncoding: "ieee-p1363" },
                signatureBuf,
              )
            : verifySignature("sha256", signingInput, publicKey, signatureBuf);
        if (ok) {
          return true;
        }
      } catch {
        // Try next candidate key.
      }
    }
    return false;
  }

  private resolveRole(payload: Record<string, unknown>): "ADMIN" | "MODERATOR" | null {
    const rawValues = this.roleClaim
      ? extractStringValues(payload[this.roleClaim])
      : [
          ...extractStringValues(payload["role"]),
          ...extractStringValues(payload["roles"]),
          ...extractStringValues(payload["groups"]),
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

  async verify(authorizationHeader: string | undefined): Promise<AdminPrincipal | null> {
    if (!authorizationHeader) {
      return null;
    }
    const prefix = "Bearer ";
    if (!authorizationHeader.startsWith(prefix)) {
      return null;
    }
    const jwt = authorizationHeader.slice(prefix.length).trim();
    const parts = jwt.split(".");
    if (parts.length !== 3) {
      return null;
    }
    const [headerB64, payloadB64, sigB64] = parts;
    if (!headerB64 || !payloadB64 || !sigB64) {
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
    const kid = typeof header["kid"] === "string" && header["kid"].trim() ? header["kid"].trim() : undefined;

    // Validate iss, aud, exp, nbf strictly.
    if (payload["iss"] !== this.issuer) {
      return null;
    }

    const tokenAudiences = extractStringValues(payload["aud"]);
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

    const subjectRaw =
      typeof payload["email"] === "string" && payload["email"].trim()
        ? payload["email"].trim()
        : typeof payload["sub"] === "string" && payload["sub"].trim()
          ? payload["sub"].trim()
          : "";
    if (!subjectRaw) {
      return null;
    }

    const role = this.resolveRole(payload);
    if (!role) {
      return null;
    }

    const signingInput = Buffer.from(`${headerB64}.${payloadB64}`, "utf8");
    const signatureBuf = Buffer.from(sigB64, "base64url");

    let keys = await this.loadJwks(false);
    let verified = this.verifyWithKeys(keys, alg, kid, signingInput, signatureBuf);
    if (!verified && this.jwksUri && !this.staticJwks) {
      // Handle OIDC signing key rotation cleanly with one forced JWKS refresh.
      keys = await this.loadJwks(true);
      verified = this.verifyWithKeys(keys, alg, kid, signingInput, signatureBuf);
    }

    if (!verified) {
      return null;
    }

    return {
      subject: subjectRaw,
      role,
    };
  }
}
