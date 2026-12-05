import { createPrivateKey, createSign, sign, type KeyObject } from "node:crypto";
import http2 from "node:http2";
import type { TargetLanguageCode } from "@wordway/contracts";
import type { PushPlatform } from "./types.js";

export interface PushTarget {
  readonly accountId: string;
  readonly platform: PushPlatform;
  readonly token: string;
}

/**
 * Privacy-safe push notification payload for DirectMoments and home-screen widget refresh (F-74).
 * Deliberately excludes sender account ID, email, date of birth, auth provider subject,
 * session tokens, and learner Mastery/Collection data.
 */
export interface DirectMomentPushPayload {
  readonly momentId: string;
  readonly senderDisplayName: string;
  readonly term: string;
  readonly targetLanguage: TargetLanguageCode;
  readonly widgetRefresh: true;
  readonly createdAtUtc: string;
}

export interface PushDeliveryFailure {
  readonly accountId: string;
  readonly platform: PushPlatform;
  readonly statusCode?: number;
  readonly error: string;
}

export interface PushDispatchResult {
  readonly attempted: number;
  readonly delivered: number;
  readonly failed: number;
  readonly skipped: number;
  readonly failures: readonly PushDeliveryFailure[];
}

export interface PushDispatcher {
  sendDirectMomentPush(
    targets: readonly PushTarget[],
    payload: DirectMomentPushPayload,
  ): Promise<PushDispatchResult>;
}

interface GoogleServiceAccountCredentials {
  readonly project_id?: string;
  readonly client_email: string;
  readonly private_key: string;
  readonly token_uri?: string;
}

export interface FcmPushDispatcherOptions {
  readonly projectId?: string;
  readonly accessToken?: string;
  readonly getAccessToken?: () => Promise<string>;
  readonly serviceAccountJson?: string;
  readonly apiBaseUrl?: string;
  readonly fetchImpl?: typeof fetch;
  readonly clock?: () => Date;
  readonly timeoutMs?: number;
}

export interface ApnsTransportRequest {
  readonly origin: string;
  readonly path: string;
  readonly headers: Readonly<Record<string, string>>;
  readonly body: string;
  readonly timeoutMs: number;
}

export interface ApnsTransportResponse {
  readonly statusCode: number;
  readonly body?: string;
}

export type ApnsHttp2Transport = (
  request: ApnsTransportRequest,
) => Promise<ApnsTransportResponse>;

export interface ApnsPushDispatcherOptions {
  readonly keyId: string;
  readonly teamId: string;
  readonly privateKeyPem: string;
  readonly bundleId: string;
  readonly useSandbox?: boolean;
  readonly apiBaseUrl?: string;
  readonly transport?: ApnsHttp2Transport;
  readonly fetchImpl?: typeof fetch;
  readonly http2ConnectOptions?: http2.SecureClientSessionOptions;
  readonly clock?: () => Date;
  readonly timeoutMs?: number;
}

export interface CompositePushDispatcherOptions {
  readonly fcm?: PushDispatcher;
  readonly apns?: PushDispatcher;
}

export interface NoopPushDispatcherOptions {
  readonly logger?: (message: string) => void;
}

const DEFAULT_FCM_BASE_URL = "https://fcm.googleapis.com/v1";
const DEFAULT_GOOGLE_TOKEN_URI = "https://oauth2.googleapis.com/token";
const FCM_OAUTH_SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
const DEFAULT_APNS_PROD_BASE_URL = "https://api.push.apple.com";
const DEFAULT_APNS_SANDBOX_BASE_URL = "https://api.sandbox.push.apple.com";
const DEFAULT_PUSH_TIMEOUT_MS = 5_000;
const APNS_JWT_CACHE_TTL_MS = 50 * 60 * 1000;

function b64urlJson(value: Record<string, unknown>): string {
  return Buffer.from(JSON.stringify(value), "utf8").toString("base64url");
}

function normalizePem(rawPem: string): string {
  return rawPem.trim().replace(/\\n/g, "\n");
}

function parseServiceAccount(rawJson: string): GoogleServiceAccountCredentials {
  const parsed: unknown = JSON.parse(rawJson);
  if (!parsed || typeof parsed !== "object") {
    throw new Error("WORDWAY_FCM_SERVICE_ACCOUNT_JSON must be a JSON object");
  }
  const obj = parsed as Record<string, unknown>;
  const clientEmail = typeof obj["client_email"] === "string" ? obj["client_email"].trim() : "";
  const privateKey = typeof obj["private_key"] === "string" ? normalizePem(obj["private_key"]) : "";
  if (!clientEmail || !privateKey) {
    throw new Error("FCM service account JSON requires client_email and private_key");
  }
  const projectId = typeof obj["project_id"] === "string" ? obj["project_id"].trim() : undefined;
  const tokenUri = typeof obj["token_uri"] === "string" ? obj["token_uri"].trim() : undefined;
  return {
    client_email: clientEmail,
    private_key: privateKey,
    ...(projectId ? { project_id: projectId } : {}),
    ...(tokenUri ? { token_uri: tokenUri } : {}),
  };
}

/**
 * Firebase Cloud Messaging (FCM) HTTP v1 push dispatcher for Android DirectMoments & widget refresh.
 * Supports direct OAuth bearer tokens, custom token providers, or Google service account JSON
 * (exchanging a locally signed RS256 JWT assertion via OAuth2 without heavy SDK dependencies).
 */
export class FcmPushDispatcher implements PushDispatcher {
  private readonly projectId: string;
  private readonly staticAccessToken: string | undefined;
  private readonly getAccessTokenFn: (() => Promise<string>) | undefined;
  private readonly serviceAccount: GoogleServiceAccountCredentials | undefined;
  private readonly apiBaseUrl: string;
  private readonly fetchImpl: typeof fetch;
  private readonly clock: () => Date;
  private readonly timeoutMs: number;
  private cachedOAuthToken: { readonly token: string; readonly expiresAtMs: number } | null = null;

  constructor(options: FcmPushDispatcherOptions) {
    this.serviceAccount = options.serviceAccountJson
      ? parseServiceAccount(options.serviceAccountJson)
      : undefined;
    const resolvedProjectId = options.projectId?.trim() || this.serviceAccount?.project_id || "";
    if (!resolvedProjectId) {
      throw new Error("FCM projectId (or serviceAccountJson.project_id) is required");
    }
    this.projectId = resolvedProjectId;
    this.staticAccessToken = options.accessToken?.trim() || undefined;
    this.getAccessTokenFn = options.getAccessToken;
    if (!this.staticAccessToken && !this.getAccessTokenFn && !this.serviceAccount) {
      throw new Error("FcmPushDispatcher requires accessToken, getAccessToken, or serviceAccountJson");
    }
    this.apiBaseUrl = (options.apiBaseUrl ?? DEFAULT_FCM_BASE_URL).replace(/\/+$/, "");
    this.fetchImpl = options.fetchImpl ?? globalThis.fetch;
    this.clock = options.clock ?? (() => new Date());
    this.timeoutMs = options.timeoutMs ?? DEFAULT_PUSH_TIMEOUT_MS;
  }

  private async resolveBearerToken(): Promise<string> {
    if (this.getAccessTokenFn) {
      return this.getAccessTokenFn();
    }
    if (this.staticAccessToken) {
      return this.staticAccessToken;
    }
    if (!this.serviceAccount) {
      throw new Error("No FCM credential provider configured");
    }

    const nowMs = this.clock().getTime();
    if (this.cachedOAuthToken && this.cachedOAuthToken.expiresAtMs - 60_000 > nowMs) {
      return this.cachedOAuthToken.token;
    }

    const tokenUri = this.serviceAccount.token_uri || DEFAULT_GOOGLE_TOKEN_URI;
    const nowSec = Math.floor(nowMs / 1000);
    const header = b64urlJson({ alg: "RS256", typ: "JWT" });
    const claims = b64urlJson({
      iss: this.serviceAccount.client_email,
      scope: FCM_OAUTH_SCOPE,
      aud: tokenUri,
      iat: nowSec,
      exp: nowSec + 3600,
    });
    const signingInput = `${header}.${claims}`;
    const signer = createSign("RSA-SHA256");
    signer.update(signingInput);
    signer.end();
    const signature = signer.sign(this.serviceAccount.private_key).toString("base64url");
    const assertion = `${signingInput}.${signature}`;

    const body = new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion,
    }).toString();

    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), this.timeoutMs);
    try {
      const response = await this.fetchImpl(tokenUri, {
        method: "POST",
        headers: { "content-type": "application/x-www-form-urlencoded" },
        body,
        signal: controller.signal,
      });
      if (!response.ok) {
        throw new Error(`FCM OAuth token exchange failed with HTTP ${response.status}`);
      }
      const parsed = (await response.json()) as {
        access_token?: unknown;
        expires_in?: unknown;
      };
      if (typeof parsed.access_token !== "string" || parsed.access_token.trim().length === 0) {
        throw new Error("FCM OAuth response missing access_token");
      }
      const expiresInSec =
        typeof parsed.expires_in === "number" && Number.isFinite(parsed.expires_in)
          ? parsed.expires_in
          : 3600;
      this.cachedOAuthToken = {
        token: parsed.access_token,
        expiresAtMs: nowMs + expiresInSec * 1000,
      };
      return parsed.access_token;
    } finally {
      clearTimeout(timer);
    }
  }

  async sendDirectMomentPush(
    targets: readonly PushTarget[],
    payload: DirectMomentPushPayload,
  ): Promise<PushDispatchResult> {
    if (targets.length === 0) {
      return { attempted: 0, delivered: 0, failed: 0, skipped: 0, failures: [] };
    }

    let bearerToken: string;
    try {
      bearerToken = await this.resolveBearerToken();
    } catch (err: unknown) {
      const message = err instanceof Error ? err.message : String(err);
      return {
        attempted: targets.length,
        delivered: 0,
        failed: targets.length,
        skipped: 0,
        failures: targets.map((target) => ({
          accountId: target.accountId,
          platform: target.platform,
          error: message,
        })),
      };
    }

    const endpoint = `${this.apiBaseUrl}/projects/${encodeURIComponent(this.projectId)}/messages:send`;
    let delivered = 0;
    const failures: PushDeliveryFailure[] = [];

    for (const target of targets) {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), this.timeoutMs);
      try {
        const response = await this.fetchImpl(endpoint, {
          method: "POST",
          headers: {
            "content-type": "application/json",
            authorization: `Bearer ${bearerToken}`,
          },
          body: JSON.stringify({
            message: {
              token: target.token,
              notification: {
                title: "New Wordway Moment",
                body: `${payload.senderDisplayName} shared "${payload.term}"`,
              },
              data: {
                type: "DIRECT_MOMENT",
                moment_id: payload.momentId,
                target_language: payload.targetLanguage,
                widget_refresh: "true",
                created_at_utc: payload.createdAtUtc,
              },
              android: {
                priority: "high",
                collapse_key: "wordway_moments_widget",
              },
            },
          }),
          signal: controller.signal,
        });
        if (response.ok) {
          delivered += 1;
        } else {
          failures.push({
            accountId: target.accountId,
            platform: target.platform,
            statusCode: response.status,
            error: `FCM returned HTTP ${response.status}`,
          });
        }
      } catch (err: unknown) {
        failures.push({
          accountId: target.accountId,
          platform: target.platform,
          error: err instanceof Error ? err.message : String(err),
        });
      } finally {
        clearTimeout(timer);
      }
    }

    return {
      attempted: targets.length,
      delivered,
      failed: failures.length,
      skipped: 0,
      failures,
    };
  }
}

function createNodeHttp2ApnsTransport(
  connectOptions?: http2.SecureClientSessionOptions,
): ApnsHttp2Transport {
  return (request: ApnsTransportRequest): Promise<ApnsTransportResponse> =>
    new Promise<ApnsTransportResponse>((resolve, reject) => {
      const session = http2.connect(request.origin, connectOptions);
      let settled = false;
      const bodyBuf = Buffer.from(request.body, "utf8");

      const finish = (err?: Error, res?: ApnsTransportResponse): void => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        if (err) {
          session.destroy();
          reject(err);
        } else {
          session.close();
          resolve(res ?? { statusCode: 500 });
        }
      };

      const timer = setTimeout(() => {
        finish(new Error(`APNs HTTP/2 request timed out after ${request.timeoutMs}ms`));
      }, request.timeoutMs);

      session.on("error", (err) => {
        finish(err instanceof Error ? err : new Error(String(err)));
      });

      const req = session.request({
        ":method": "POST",
        ":path": request.path,
        ...request.headers,
        "content-length": String(bodyBuf.byteLength),
      });

      let statusCode = 0;
      const chunks: Buffer[] = [];

      req.on("response", (headers) => {
        const rawStatus = headers[":status"];
        statusCode = typeof rawStatus === "number" ? rawStatus : Number(rawStatus ?? 0);
      });
      req.on("data", (chunk: Buffer) => {
        chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk));
      });
      req.on("error", (err) => {
        finish(err instanceof Error ? err : new Error(String(err)));
      });
      req.on("end", () => {
        finish(undefined, {
          statusCode,
          body: Buffer.concat(chunks).toString("utf8"),
        });
      });

      req.end(bodyBuf);
    });
}

function createFetchApnsTransport(fetchImpl: typeof fetch): ApnsHttp2Transport {
  return async (request: ApnsTransportRequest): Promise<ApnsTransportResponse> => {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), request.timeoutMs);
    try {
      const response = await fetchImpl(`${request.origin}${request.path}`, {
        method: "POST",
        headers: request.headers,
        body: request.body,
        signal: controller.signal,
      });
      return { statusCode: response.status };
    } finally {
      clearTimeout(timer);
    }
  };
}

/**
 * Apple Push Notification service (APNs) token-based ES256 JWT push dispatcher
 * for iOS DirectMoments & WidgetKit refresh (using Node `node:http2` HTTP/2 transport
 * and `node:crypto` IEEE P1363 ES256 signing).
 */
export class ApnsPushDispatcher implements PushDispatcher {
  private readonly keyId: string;
  private readonly teamId: string;
  private readonly privateKey: KeyObject;
  private readonly bundleId: string;
  private readonly apiBaseUrl: string;
  private readonly transport: ApnsHttp2Transport;
  private readonly clock: () => Date;
  private readonly timeoutMs: number;
  private cachedJwt: { readonly token: string; readonly issuedAtMs: number } | null = null;

  constructor(options: ApnsPushDispatcherOptions) {
    const keyId = options.keyId.trim();
    const teamId = options.teamId.trim();
    const bundleId = options.bundleId.trim();
    const pem = normalizePem(options.privateKeyPem);
    if (!keyId || !teamId || !bundleId || !pem) {
      throw new Error("ApnsPushDispatcher requires keyId, teamId, bundleId, and privateKeyPem");
    }

    this.keyId = keyId;
    this.teamId = teamId;
    this.bundleId = bundleId;
    this.privateKey = createPrivateKey(pem);
    const defaultHost = options.useSandbox
      ? DEFAULT_APNS_SANDBOX_BASE_URL
      : DEFAULT_APNS_PROD_BASE_URL;
    this.apiBaseUrl = (options.apiBaseUrl ?? defaultHost).replace(/\/+$/, "");
    this.transport =
      options.transport ??
      (options.fetchImpl
        ? createFetchApnsTransport(options.fetchImpl)
        : createNodeHttp2ApnsTransport(options.http2ConnectOptions));
    this.clock = options.clock ?? (() => new Date());
    this.timeoutMs = options.timeoutMs ?? DEFAULT_PUSH_TIMEOUT_MS;
  }

  private getProviderJwt(): string {
    const nowMs = this.clock().getTime();
    if (this.cachedJwt && nowMs - this.cachedJwt.issuedAtMs < APNS_JWT_CACHE_TTL_MS) {
      return this.cachedJwt.token;
    }

    const iat = Math.floor(nowMs / 1000);
    const header = b64urlJson({ alg: "ES256", kid: this.keyId });
    const payload = b64urlJson({ iss: this.teamId, iat });
    const signingInput = `${header}.${payload}`;
    const signature = sign("sha256", Buffer.from(signingInput, "utf8"), {
      key: this.privateKey,
      dsaEncoding: "ieee-p1363",
    }).toString("base64url");
    const jwt = `${signingInput}.${signature}`;
    this.cachedJwt = { token: jwt, issuedAtMs: nowMs };
    return jwt;
  }

  async sendDirectMomentPush(
    targets: readonly PushTarget[],
    payload: DirectMomentPushPayload,
  ): Promise<PushDispatchResult> {
    if (targets.length === 0) {
      return { attempted: 0, delivered: 0, failed: 0, skipped: 0, failures: [] };
    }

    const providerJwt = this.getProviderJwt();
    let delivered = 0;
    const failures: PushDeliveryFailure[] = [];
    const parsedBase = new URL(this.apiBaseUrl);
    const basePath = parsedBase.pathname.replace(/\/+$/, "");

    for (const target of targets) {
      const devicePath = `${basePath}/3/device/${encodeURIComponent(target.token)}`;
      try {
        const response = await this.transport({
          origin: parsedBase.origin,
          path: devicePath,
          headers: {
            "content-type": "application/json",
            authorization: `bearer ${providerJwt}`,
            "apns-topic": this.bundleId,
            "apns-push-type": "alert",
            "apns-priority": "10",
            "apns-collapse-id": "wordway-moments-widget",
          },
          body: JSON.stringify({
            aps: {
              alert: {
                title: "New Wordway Moment",
                body: `${payload.senderDisplayName} shared "${payload.term}"`,
              },
              sound: "default",
              "mutable-content": 1,
              "content-available": 1,
            },
            wordway: {
              type: "DIRECT_MOMENT",
              moment_id: payload.momentId,
              target_language: payload.targetLanguage,
              widget_refresh: true,
              created_at_utc: payload.createdAtUtc,
            },
          }),
          timeoutMs: this.timeoutMs,
        });
        if (response.statusCode >= 200 && response.statusCode < 300) {
          delivered += 1;
        } else {
          failures.push({
            accountId: target.accountId,
            platform: target.platform,
            statusCode: response.statusCode,
            error: `APNs returned HTTP ${response.statusCode}`,
          });
        }
      } catch (err: unknown) {
        failures.push({
          accountId: target.accountId,
          platform: target.platform,
          error: err instanceof Error ? err.message : String(err),
        });
      }
    }

    return {
      attempted: targets.length,
      delivered,
      failed: failures.length,
      skipped: 0,
      failures,
    };
  }
}

/**
 * Routes `ANDROID_FCM` push targets to `FcmPushDispatcher` and `IOS_APNS` targets
 * to `ApnsPushDispatcher`, aggregating delivery metrics cleanly.
 */
export class CompositePushDispatcher implements PushDispatcher {
  private readonly fcm: PushDispatcher | undefined;
  private readonly apns: PushDispatcher | undefined;

  constructor(options: CompositePushDispatcherOptions) {
    this.fcm = options.fcm;
    this.apns = options.apns;
  }

  async sendDirectMomentPush(
    targets: readonly PushTarget[],
    payload: DirectMomentPushPayload,
  ): Promise<PushDispatchResult> {
    const androidTargets = targets.filter((t) => t.platform === "ANDROID_FCM");
    const iosTargets = targets.filter((t) => t.platform === "IOS_APNS");

    let attempted = 0;
    let delivered = 0;
    let failed = 0;
    let skipped = 0;
    const failures: PushDeliveryFailure[] = [];

    if (androidTargets.length > 0) {
      if (this.fcm) {
        const res = await this.fcm.sendDirectMomentPush(androidTargets, payload);
        attempted += res.attempted;
        delivered += res.delivered;
        failed += res.failed;
        skipped += res.skipped;
        failures.push(...res.failures);
      } else {
        skipped += androidTargets.length;
      }
    }

    if (iosTargets.length > 0) {
      if (this.apns) {
        const res = await this.apns.sendDirectMomentPush(iosTargets, payload);
        attempted += res.attempted;
        delivered += res.delivered;
        failed += res.failed;
        skipped += res.skipped;
        failures.push(...res.failures);
      } else {
        skipped += iosTargets.length;
      }
    }

    return { attempted, delivered, failed, skipped, failures };
  }
}

/**
 * Safe local/test push dispatcher that records sanitized logs without exposing device tokens.
 */
export class NoopPushDispatcher implements PushDispatcher {
  private readonly logger: ((message: string) => void) | undefined;

  constructor(options: NoopPushDispatcherOptions = {}) {
    this.logger = options.logger;
  }

  async sendDirectMomentPush(
    targets: readonly PushTarget[],
    payload: DirectMomentPushPayload,
  ): Promise<PushDispatchResult> {
    if (this.logger && targets.length > 0) {
      this.logger(
        `NoopPushDispatcher: skipped ${targets.length} DirectMoment push(es) for moment=${payload.momentId}`,
      );
    }
    return {
      attempted: 0,
      delivered: 0,
      failed: 0,
      skipped: targets.length,
      failures: [],
    };
  }
}
