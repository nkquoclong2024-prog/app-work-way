import { createPrivateKey, sign } from "node:crypto";
import type { KeyObject } from "node:crypto";
import http2 from "node:http2";
import type { TargetLanguageCode } from "@wordway/contracts";
import { createGoogleTokenProvider, parseGoogleServiceAccount } from "@wordway/server-auth";
import type { FetchLike } from "@wordway/server-auth";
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

export interface FcmPushDispatcherOptions {
  readonly projectId?: string;
  readonly accessToken?: string;
  readonly getAccessToken?: () => Promise<string>;
  readonly serviceAccountJson?: string;
  readonly apiBaseUrl?: string;
  readonly fetchImpl?: FetchLike;
  readonly clock?: () => Date;
  readonly timeoutMs?: number;
  readonly maxConcurrency?: number;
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
  readonly fetchImpl?: FetchLike;
  readonly http2ConnectOptions?: http2.SecureClientSessionOptions;
  readonly clock?: () => Date;
  readonly timeoutMs?: number;
  readonly maxConcurrency?: number;
}

export interface CompositePushDispatcherOptions {
  readonly fcm?: PushDispatcher;
  readonly apns?: PushDispatcher;
}

export interface NoopPushDispatcherOptions {
  readonly logger?: (message: string) => void;
}

const DEFAULT_FCM_BASE_URL = "https://fcm.googleapis.com/v1";
const FCM_OAUTH_SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
const DEFAULT_APNS_PROD_BASE_URL = "https://api.push.apple.com";
const DEFAULT_APNS_SANDBOX_BASE_URL = "https://api.sandbox.push.apple.com";
const DEFAULT_PUSH_TIMEOUT_MS = 5_000;
const DEFAULT_PUSH_MAX_CONCURRENCY = 10;
const APNS_JWT_CACHE_TTL_MS = 50 * 60 * 1000;

function b64urlJson(value: Record<string, unknown>): string {
  return Buffer.from(JSON.stringify(value), "utf8").toString("base64url");
}

function normalizePem(rawPem: string): string {
  return rawPem.trim().replace(/\\n/g, "\n");
}

async function runBoundedBatches<T, R>(
  items: readonly T[],
  maxConcurrency: number,
  worker: (item: T) => Promise<R>,
): Promise<readonly PromiseSettledResult<R>[]> {
  const batchSize = Math.max(1, maxConcurrency);
  const allResults: PromiseSettledResult<R>[] = [];
  for (let i = 0; i < items.length; i += batchSize) {
    const batch = items.slice(i, i + batchSize);
    const settled = await Promise.allSettled(batch.map((item) => worker(item)));
    allResults.push(...settled);
  }
  return allResults;
}

/**
 * Firebase Cloud Messaging (FCM) HTTP v1 push dispatcher for Android DirectMoments & widget refresh.
 * Reuses `@wordway/server-auth` Google OAuth2 service-account token exchange and fans out recipients
 * with bounded concurrency.
 */
export class FcmPushDispatcher implements PushDispatcher {
  private readonly projectId: string;
  private readonly staticAccessToken: string | undefined;
  private readonly getAccessTokenFn: (() => Promise<string>) | undefined;
  private readonly apiBaseUrl: string;
  private readonly fetchImpl: FetchLike;
  private readonly timeoutMs: number;
  private readonly maxConcurrency: number;

  constructor(options: FcmPushDispatcherOptions) {
    const parsedServiceAccount = options.serviceAccountJson
      ? parseGoogleServiceAccount(options.serviceAccountJson)
      : undefined;
    const resolvedProjectId =
      options.projectId?.trim() || parsedServiceAccount?.project_id || "";
    if (!resolvedProjectId) {
      throw new Error("FCM projectId (or serviceAccountJson.project_id) is required");
    }
    this.projectId = resolvedProjectId;
    this.staticAccessToken = options.accessToken?.trim() || undefined;
    this.apiBaseUrl = (options.apiBaseUrl ?? DEFAULT_FCM_BASE_URL).replace(/\/+$/, "");
    this.fetchImpl = options.fetchImpl ?? ((input, init) => fetch(input, init));
    this.timeoutMs = options.timeoutMs ?? DEFAULT_PUSH_TIMEOUT_MS;
    this.maxConcurrency = Math.max(1, options.maxConcurrency ?? DEFAULT_PUSH_MAX_CONCURRENCY);

    if (options.getAccessToken) {
      this.getAccessTokenFn = options.getAccessToken;
    } else if (options.serviceAccountJson) {
      this.getAccessTokenFn = createGoogleTokenProvider({
        serviceAccountJson: options.serviceAccountJson,
        scope: FCM_OAUTH_SCOPE,
        fetchImpl: this.fetchImpl,
        ...(options.clock ? { clock: options.clock } : {}),
        timeoutMs: this.timeoutMs,
      });
    } else {
      this.getAccessTokenFn = undefined;
    }

    if (!this.staticAccessToken && !this.getAccessTokenFn) {
      throw new Error(
        "FcmPushDispatcher requires accessToken, getAccessToken, or serviceAccountJson",
      );
    }
  }

  private async resolveBearerToken(): Promise<string> {
    if (this.getAccessTokenFn) {
      return this.getAccessTokenFn();
    }
    if (this.staticAccessToken) {
      return this.staticAccessToken;
    }
    throw new Error("No FCM credential provider configured");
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
    const settled = await runBoundedBatches(targets, this.maxConcurrency, async (target) => {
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
        signal: AbortSignal.timeout(this.timeoutMs),
      });
      return { target, ok: response.ok, status: response.status };
    });

    let delivered = 0;
    const failures: PushDeliveryFailure[] = [];
    for (let i = 0; i < settled.length; i += 1) {
      const outcome = settled[i];
      const target = targets[i];
      if (!outcome || !target) continue;
      if (outcome.status === "fulfilled") {
        if (outcome.value.ok) {
          delivered += 1;
        } else {
          failures.push({
            accountId: target.accountId,
            platform: target.platform,
            statusCode: outcome.value.status,
            error: `FCM returned HTTP ${outcome.value.status}`,
          });
        }
      } else {
        failures.push({
          accountId: target.accountId,
          platform: target.platform,
          error:
            outcome.reason instanceof Error
              ? outcome.reason.message
              : String(outcome.reason),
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

function sendOnHttp2Session(
  session: http2.ClientHttp2Session,
  request: ApnsTransportRequest,
): Promise<ApnsTransportResponse> {
  return new Promise<ApnsTransportResponse>((resolve, reject) => {
    if (session.destroyed || session.closed) {
      reject(new Error("APNs HTTP/2 session is closed"));
      return;
    }

    let settled = false;
    const bodyBuf = Buffer.from(request.body, "utf8");
    const req = session.request({
      ":method": "POST",
      ":path": request.path,
      ...request.headers,
      "content-length": String(bodyBuf.byteLength),
    });

    const cleanup = (): void => {
      clearTimeout(timer);
      session.off("error", onSessionError);
    };

    const finish = (err?: Error, res?: ApnsTransportResponse): void => {
      if (settled) return;
      settled = true;
      cleanup();
      if (err) {
        reject(err);
      } else {
        resolve(res ?? { statusCode: 500 });
      }
    };

    const onSessionError = (err: Error): void => {
      finish(err instanceof Error ? err : new Error(String(err)));
    };

    const timer = setTimeout(() => {
      req.close(http2.constants.NGHTTP2_CANCEL);
      finish(new Error(`APNs HTTP/2 request timed out after ${request.timeoutMs}ms`));
    }, request.timeoutMs);

    session.on("error", onSessionError);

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

function closeHttp2Session(session: http2.ClientHttp2Session): Promise<void> {
  if (session.destroyed || session.closed) {
    return Promise.resolve();
  }
  return new Promise<void>((resolve) => {
    session.close(() => resolve());
  });
}

function createFetchApnsTransport(fetchImpl: FetchLike): ApnsHttp2Transport {
  return async (request: ApnsTransportRequest): Promise<ApnsTransportResponse> => {
    const response = await fetchImpl(`${request.origin}${request.path}`, {
      method: "POST",
      headers: request.headers,
      body: request.body,
      signal: AbortSignal.timeout(request.timeoutMs),
    });
    return { statusCode: response.status };
  };
}

/**
 * Apple Push Notification service (APNs) token-based ES256 JWT push dispatcher
 * for iOS DirectMoments & WidgetKit refresh, reusing a single HTTP/2 client session per batch.
 */
export class ApnsPushDispatcher implements PushDispatcher {
  private readonly keyId: string;
  private readonly teamId: string;
  private readonly privateKey: KeyObject;
  private readonly bundleId: string;
  private readonly apiBaseUrl: string;
  private readonly customTransport: ApnsHttp2Transport | undefined;
  private readonly http2ConnectOptions: http2.SecureClientSessionOptions | undefined;
  private readonly clock: () => Date;
  private readonly timeoutMs: number;
  private readonly maxConcurrency: number;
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
    this.customTransport =
      options.transport ??
      (options.fetchImpl ? createFetchApnsTransport(options.fetchImpl) : undefined);
    this.http2ConnectOptions = options.http2ConnectOptions;
    this.clock = options.clock ?? (() => new Date());
    this.timeoutMs = options.timeoutMs ?? DEFAULT_PUSH_TIMEOUT_MS;
    this.maxConcurrency = Math.max(1, options.maxConcurrency ?? DEFAULT_PUSH_MAX_CONCURRENCY);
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
    const parsedBase = new URL(this.apiBaseUrl);
    const basePath = parsedBase.pathname.replace(/\/+$/, "");
    const serializedBody = JSON.stringify({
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
    });
    const headers: Readonly<Record<string, string>> = {
      "content-type": "application/json",
      authorization: `bearer ${providerJwt}`,
      "apns-topic": this.bundleId,
      "apns-push-type": "alert",
      "apns-priority": "10",
      "apns-collapse-id": "wordway-moments-widget",
    };

    const sharedSession = this.customTransport
      ? undefined
      : http2.connect(parsedBase.origin, this.http2ConnectOptions);
    if (sharedSession) {
      sharedSession.on("error", () => {
        // Handled per in-flight stream inside sendOnHttp2Session
      });
    }

    const dispatchTransport: ApnsHttp2Transport =
      this.customTransport ??
      ((req) => sendOnHttp2Session(sharedSession as http2.ClientHttp2Session, req));

    try {
      const settled = await runBoundedBatches(targets, this.maxConcurrency, (target) =>
        dispatchTransport({
          origin: parsedBase.origin,
          path: `${basePath}/3/device/${encodeURIComponent(target.token)}`,
          headers,
          body: serializedBody,
          timeoutMs: this.timeoutMs,
        }),
      );

      let delivered = 0;
      const failures: PushDeliveryFailure[] = [];
      for (let i = 0; i < settled.length; i += 1) {
        const outcome = settled[i];
        const target = targets[i];
        if (!outcome || !target) continue;
        if (outcome.status === "fulfilled") {
          const statusCode = outcome.value.statusCode;
          if (statusCode >= 200 && statusCode < 300) {
            delivered += 1;
          } else {
            failures.push({
              accountId: target.accountId,
              platform: target.platform,
              statusCode,
              error: `APNs returned HTTP ${statusCode}`,
            });
          }
        } else {
          failures.push({
            accountId: target.accountId,
            platform: target.platform,
            error:
              outcome.reason instanceof Error
                ? outcome.reason.message
                : String(outcome.reason),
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
    } finally {
      if (sharedSession) {
        await closeHttp2Session(sharedSession);
      }
    }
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
