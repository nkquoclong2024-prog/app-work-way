import { createPrivateKey, createSign } from "node:crypto";
import type { FetchLike } from "./index.js";

export interface GoogleServiceAccount {
  readonly project_id?: string;
  readonly client_email: string;
  readonly private_key: string;
  readonly token_uri?: string;
}

export interface GoogleTokenProviderOptions {
  readonly serviceAccountJson: string;
  readonly scope: string;
  readonly tokenUri?: string;
  readonly fetchImpl?: FetchLike;
  readonly clock?: () => Date;
  readonly refreshSkewSeconds?: number;
  readonly timeoutMs?: number;
}

const DEFAULT_GOOGLE_TOKEN_URI = "https://oauth2.googleapis.com/token";
const DEFAULT_GOOGLE_TOKEN_TIMEOUT_MS = 5_000;
const DEFAULT_REFRESH_SKEW_SECONDS = 60;

function normalizePem(rawPem: string): string {
  return rawPem.trim().replace(/\\n/g, "\n");
}

function encodeBase64UrlJson(obj: Record<string, unknown>): string {
  return Buffer.from(JSON.stringify(obj), "utf8").toString("base64url");
}

export function parseGoogleServiceAccount(rawJson: string): GoogleServiceAccount {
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
  const projectId = typeof obj["project_id"] === "string" ? obj["project_id"].trim() : undefined;
  const tokenUri = typeof obj["token_uri"] === "string" ? obj["token_uri"].trim() : undefined;
  if (!clientEmail || !privateKey) {
    throw new Error("Google service account JSON requires client_email and private_key.");
  }
  return {
    client_email: clientEmail,
    private_key: privateKey,
    ...(projectId ? { project_id: projectId } : {}),
    ...(tokenUri ? { token_uri: tokenUri } : {}),
  };
}

/**
 * Exchanges a Google service-account JSON credential for short-lived OAuth2 Bearer access tokens
 * using RS256 signed JWT assertions (`urn:ietf:params:oauth:grant-type:jwt-bearer`), caching the
 * token in memory with refresh skew and enforcing bounded fetch timeouts.
 */
export function createGoogleTokenProvider(
  options: GoogleTokenProviderOptions,
): () => Promise<string> {
  const credentials = parseGoogleServiceAccount(options.serviceAccountJson);
  const privateKeyObj = createPrivateKey(credentials.private_key);
  const scope = options.scope.trim();
  if (!scope) {
    throw new Error("Google OAuth2 token provider requires a non-empty scope.");
  }
  const tokenUri = (
    options.tokenUri ??
    credentials.token_uri ??
    DEFAULT_GOOGLE_TOKEN_URI
  ).trim();
  const fetchImpl: FetchLike = options.fetchImpl ?? ((input, init) => fetch(input, init));
  const clock = options.clock ?? (() => new Date());
  const refreshSkewMs = Math.max(0, options.refreshSkewSeconds ?? DEFAULT_REFRESH_SKEW_SECONDS) * 1000;
  const timeoutMs =
    options.timeoutMs !== undefined && Number.isFinite(options.timeoutMs) && options.timeoutMs > 0
      ? options.timeoutMs
      : DEFAULT_GOOGLE_TOKEN_TIMEOUT_MS;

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
      signal: AbortSignal.timeout(timeoutMs),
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
