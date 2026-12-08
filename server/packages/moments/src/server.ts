import { createServer } from "node:http";
import type { IncomingMessage, Server, ServerResponse } from "node:http";
import type { MomentsService } from "./service.js";
import type { ModerationCaseStatus, MomentsErrorResponse, ServiceResult } from "./types.js";

const API_PREFIX = "/api/moments/v1";
const MAX_JSON_BYTES = 128 * 1024;

export interface MomentsHttpServerOptions {
  readonly trustProxy?: boolean;
  readonly trustedProxyHops?: number;
}

function headerValue(req: IncomingMessage, name: string): string | undefined {
  const raw = req.headers[name.toLowerCase()];
  if (Array.isArray(raw)) {
    return raw[0];
  }
  return typeof raw === "string" ? raw : undefined;
}

function extractClientIp(
  req: IncomingMessage,
  options: MomentsHttpServerOptions,
): string | undefined {
  if (options.trustProxy) {
    const forwarded = headerValue(req, "x-forwarded-for");
    if (forwarded) {
      const parts = forwarded
        .split(",")
        .map((part) => part.trim())
        .filter((part) => part.length > 0);
      if (parts.length > 0) {
        const hops =
          options.trustedProxyHops !== undefined &&
          Number.isInteger(options.trustedProxyHops) &&
          options.trustedProxyHops > 0
            ? options.trustedProxyHops
            : 1;
        const idx = Math.max(0, parts.length - hops);
        const selected = parts[idx];
        if (selected) return selected;
      }
    }
  }
  const remote = req.socket.remoteAddress?.trim();
  return remote || undefined;
}

async function readJsonBody(
  req: IncomingMessage,
): Promise<
  | { readonly ok: true; readonly value: unknown }
  | { readonly ok: false; readonly error: MomentsErrorResponse }
> {
  const chunks: Buffer[] = [];
  let total = 0;
  for await (const chunk of req) {
    const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk as Uint8Array);
    total += buf.length;
    if (total > MAX_JSON_BYTES) {
      return {
        ok: false,
        error: { code: "BAD_REQUEST", message: "JSON request body exceeds 128 KiB limit" },
      };
    }
    chunks.push(buf);
  }
  const text = Buffer.concat(chunks).toString("utf8").trim();
  if (text.length === 0) {
    return { ok: true, value: {} };
  }
  try {
    return { ok: true, value: JSON.parse(text) as unknown };
  } catch {
    return {
      ok: false,
      error: { code: "BAD_REQUEST", message: "Malformed JSON request body" },
    };
  }
}

function sendResult<T>(res: ServerResponse, result: ServiceResult<T>): void {
  const headers: Record<string, string> = {
    "cache-control": "no-store",
    ...(result.headers ?? {}),
  };
  if (result.statusCode === 204) {
    res.writeHead(204, headers);
    res.end();
    return;
  }
  res.writeHead(result.statusCode, {
    "content-type": "application/json; charset=utf-8",
    ...headers,
  });
  res.end(JSON.stringify(result.body));
}

function parseOptionalInt(value: string | null): number | undefined {
  if (value === null) {
    return undefined;
  }
  const parsed = Number.parseInt(value, 10);
  return Number.isFinite(parsed) ? parsed : undefined;
}

/**
 * Node HTTP server serving `/api/moments/v1/*` per `contracts/openapi/moments-v1.yaml` (ADR-0004).
 */
export function createMomentsHttpServer(
  service: MomentsService,
  options: MomentsHttpServerOptions = {},
): Server {
  return createServer((req: IncomingMessage, res: ServerResponse) => {
    void (async () => {
      try {
        const rawMethod = (req.method ?? "GET").toUpperCase();
        const methodOverride = headerValue(req, "x-http-method-override")?.trim().toUpperCase();
        const method = rawMethod === "POST" && methodOverride === "PATCH" ? "PATCH" : rawMethod;
        const url = new URL(req.url ?? "/", "http://localhost");
        const auth = headerValue(req, "authorization");
        const clientIp = extractClientIp(req, options);

        if (method === "GET" && url.pathname === "/healthz") {
          res.writeHead(200, {
            "content-type": "application/json; charset=utf-8",
            "cache-control": "no-store",
          });
          res.end(
            JSON.stringify({
              status: "ok",
              service: "wordway-moments",
              api_prefix: API_PREFIX,
            }),
          );
          return;
        }

        if (method === "GET" && url.pathname === "/readyz") {
          const [postgresOk, redisOk] = await Promise.all([
            service.pingRepository(),
            service.pingRateLimiter(),
          ]);
          const ready = postgresOk && redisOk;
          res.writeHead(ready ? 200 : 503, {
            "content-type": "application/json; charset=utf-8",
            "cache-control": "no-store",
          });
          res.end(
            JSON.stringify({
              status: ready ? "ready" : "not_ready",
              service: "wordway-moments",
              api_prefix: API_PREFIX,
              checks: {
                postgres: postgresOk,
                redis: redisOk,
              },
            }),
          );
          return;
        }

        if (!url.pathname.startsWith(API_PREFIX)) {
          sendResult(res, {
            statusCode: 404,
            body: { code: "NOT_FOUND", message: "Route not found" },
          });
          return;
        }

        const subPath = url.pathname.slice(API_PREFIX.length) || "/";

        if (method === "POST" && subPath === "/auth/email-otp") {
          const limited = await service.checkEndpointRateLimit("email_otp", clientIp);
          if (limited) {
            sendResult(res, limited);
            return;
          }
          const parsed = await readJsonBody(req);
          if (!parsed.ok) {
            sendResult(res, { statusCode: 400, body: parsed.error });
            return;
          }
          sendResult(res, await service.requestEmailOtp(parsed.value));
          return;
        }

        if (method === "POST" && subPath === "/accounts") {
          const limited = await service.checkEndpointRateLimit("accounts", clientIp);
          if (limited) {
            sendResult(res, limited);
            return;
          }
          const parsed = await readJsonBody(req);
          if (!parsed.ok) {
            sendResult(res, { statusCode: 400, body: parsed.error });
            return;
          }
          sendResult(res, await service.createAccount(parsed.value));
          return;
        }

        if (method === "DELETE" && subPath === "/accounts/me") {
          sendResult(res, await service.deleteMyAccount(auth));
          return;
        }

        if (method === "POST" && subPath === "/sessions") {
          const limited = await service.checkEndpointRateLimit("sessions", clientIp);
          if (limited) {
            sendResult(res, limited);
            return;
          }
          const parsed = await readJsonBody(req);
          if (!parsed.ok) {
            sendResult(res, { statusCode: 400, body: parsed.error });
            return;
          }
          sendResult(res, await service.createSession(parsed.value));
          return;
        }

        if (method === "GET" && subPath === "/friends") {
          sendResult(res, await service.listFriends(auth));
          return;
        }

        if (method === "POST" && subPath === "/friends/invites") {
          const limited = await service.checkEndpointRateLimit("invite_create", clientIp);
          if (limited) {
            sendResult(res, limited);
            return;
          }
          sendResult(res, await service.createFriendInvite(auth));
          return;
        }

        const acceptInviteMatch = /^\/friends\/invites\/([^/]+)\/accept$/.exec(subPath);
        if (method === "POST" && acceptInviteMatch?.[1]) {
          const limited = await service.checkEndpointRateLimit("invite_accept", clientIp);
          if (limited) {
            sendResult(res, limited);
            return;
          }
          sendResult(
            res,
            await service.acceptFriendInvite(auth, decodeURIComponent(acceptInviteMatch[1])),
          );
          return;
        }

        const removeFriendMatch = /^\/friends\/([^/]+)$/.exec(subPath);
        if (method === "DELETE" && removeFriendMatch?.[1]) {
          sendResult(
            res,
            await service.removeFriend(auth, decodeURIComponent(removeFriendMatch[1])),
          );
          return;
        }

        if (method === "POST" && subPath === "/media/uploads") {
          const parsed = await readJsonBody(req);
          if (!parsed.ok) {
            sendResult(res, { statusCode: 400, body: parsed.error });
            return;
          }
          sendResult(res, await service.requestMediaUpload(auth, parsed.value));
          return;
        }

        if (method === "POST" && subPath === "/moments") {
          const parsed = await readJsonBody(req);
          if (!parsed.ok) {
            sendResult(res, { statusCode: 400, body: parsed.error });
            return;
          }
          sendResult(res, await service.createMoment(auth, parsed.value));
          return;
        }

        if (method === "GET" && subPath === "/moments/inbox") {
          const cursor = url.searchParams.get("cursor");
          const limit = parseOptionalInt(url.searchParams.get("limit"));
          sendResult(
            res,
            await service.listInboxMoments(auth, {
              ...(cursor !== null ? { cursor } : {}),
              ...(limit !== undefined ? { limit } : {}),
            }),
          );
          return;
        }

        if (method === "GET" && subPath === "/moments/sent") {
          const cursor = url.searchParams.get("cursor");
          const limit = parseOptionalInt(url.searchParams.get("limit"));
          sendResult(
            res,
            await service.listSentMoments(auth, {
              ...(cursor !== null ? { cursor } : {}),
              ...(limit !== undefined ? { limit } : {}),
            }),
          );
          return;
        }

        const saveMomentMatch = /^\/moments\/([^/]+)\/saves$/.exec(subPath);
        if (method === "POST" && saveMomentMatch?.[1]) {
          sendResult(
            res,
            await service.recordMomentSave(auth, decodeURIComponent(saveMomentMatch[1])),
          );
          return;
        }

        const momentByIdMatch = /^\/moments\/([^/]+)$/.exec(subPath);
        if (momentByIdMatch?.[1]) {
          const momentId = decodeURIComponent(momentByIdMatch[1]);
          if (method === "PATCH") {
            const parsed = await readJsonBody(req);
            if (!parsed.ok) {
              sendResult(res, { statusCode: 400, body: parsed.error });
              return;
            }
            sendResult(res, await service.updateMomentTtl(auth, momentId, parsed.value));
            return;
          }
          if (method === "DELETE") {
            sendResult(res, await service.withdrawMoment(auth, momentId));
            return;
          }
        }

        if (method === "PUT" && subPath === "/settings/discover") {
          const parsed = await readJsonBody(req);
          if (!parsed.ok) {
            sendResult(res, { statusCode: 400, body: parsed.error });
            return;
          }
          sendResult(res, await service.updateDiscoverSetting(auth, parsed.value));
          return;
        }

        if (method === "GET" && subPath === "/discover") {
          const targetLanguage = url.searchParams.get("targetLanguage");
          const cursor = url.searchParams.get("cursor");
          const limit = parseOptionalInt(url.searchParams.get("limit"));
          sendResult(
            res,
            await service.fetchDiscoverBatch(auth, {
              targetLanguage,
              ...(cursor !== null ? { cursor } : {}),
              ...(limit !== undefined ? { limit } : {}),
            }),
          );
          return;
        }

        if (method === "POST" && subPath === "/reports") {
          const parsed = await readJsonBody(req);
          if (!parsed.ok) {
            sendResult(res, { statusCode: 400, body: parsed.error });
            return;
          }
          sendResult(res, await service.createReport(auth, parsed.value));
          return;
        }

        if (method === "POST" && subPath === "/blocks") {
          const parsed = await readJsonBody(req);
          if (!parsed.ok) {
            sendResult(res, { statusCode: 400, body: parsed.error });
            return;
          }
          sendResult(res, await service.blockAccount(auth, parsed.value));
          return;
        }

        if (method === "POST" && subPath === "/push-tokens") {
          const parsed = await readJsonBody(req);
          if (!parsed.ok) {
            sendResult(res, { statusCode: 400, body: parsed.error });
            return;
          }
          sendResult(res, await service.registerPushToken(auth, parsed.value));
          return;
        }

        if (method === "GET" && subPath === "/admin/moderation-cases") {
          const statusParam = url.searchParams.get("status");
          const cursor = url.searchParams.get("cursor");
          const limit = parseOptionalInt(url.searchParams.get("limit"));
          sendResult(
            res,
            await service.listModerationCases(auth, {
              ...(statusParam !== null ? { status: statusParam as ModerationCaseStatus } : {}),
              ...(cursor !== null ? { cursor } : {}),
              ...(limit !== undefined ? { limit } : {}),
            }),
          );
          return;
        }

        const modDecisionMatch = /^\/admin\/moderation-cases\/([^/]+)\/decision$/.exec(subPath);
        if (method === "POST" && modDecisionMatch?.[1]) {
          const parsed = await readJsonBody(req);
          if (!parsed.ok) {
            sendResult(res, { statusCode: 400, body: parsed.error });
            return;
          }
          sendResult(
            res,
            await service.submitModerationDecision(
              auth,
              decodeURIComponent(modDecisionMatch[1]),
              parsed.value,
            ),
          );
          return;
        }

        const suspendMatch = /^\/admin\/accounts\/([^/]+)\/suspend$/.exec(subPath);
        if (suspendMatch?.[1]) {
          const accountId = decodeURIComponent(suspendMatch[1]);
          if (method === "POST") {
            const parsed = await readJsonBody(req);
            if (!parsed.ok) {
              sendResult(res, { statusCode: 400, body: parsed.error });
              return;
            }
            sendResult(res, await service.suspendAccount(auth, accountId, parsed.value));
            return;
          }
          if (method === "DELETE") {
            sendResult(res, await service.unsuspendAccount(auth, accountId));
            return;
          }
        }

        sendResult(res, {
          statusCode: 404,
          body: { code: "NOT_FOUND", message: "Moments API route not found" },
        });
      } catch (err: unknown) {
        if (!res.headersSent) {
          if (err instanceof URIError) {
            sendResult(res, {
              statusCode: 400,
              body: { code: "BAD_REQUEST", message: "Malformed URL path encoding" },
            });
            return;
          }
          sendResult(res, {
            statusCode: 500,
            body: { code: "INTERNAL_ERROR", message: "Internal server error" },
          });
        }
      }
    })();
  });
}
