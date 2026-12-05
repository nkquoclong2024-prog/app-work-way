import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import type { MomentsService } from "./service.js";
import type { ModerationCaseStatus, MomentsErrorResponse, ServiceResult } from "./types.js";

const API_PREFIX = "/api/moments/v1";
const MAX_JSON_BYTES = 128 * 1024;

function headerValue(req: IncomingMessage, name: string): string | undefined {
  const raw = req.headers[name.toLowerCase()];
  if (Array.isArray(raw)) {
    return raw[0];
  }
  return typeof raw === "string" ? raw : undefined;
}

async function readJsonBody(
  req: IncomingMessage,
): Promise<{ readonly ok: true; readonly value: unknown } | { readonly ok: false; readonly error: MomentsErrorResponse }> {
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
  if (result.statusCode === 204) {
    res.writeHead(204, { "cache-control": "no-store" });
    res.end();
    return;
  }
  res.writeHead(result.statusCode, {
    "content-type": "application/json; charset=utf-8",
    "cache-control": "no-store",
  });
  res.end(JSON.stringify(result.body));
}

async function sendFlushedResult<T>(
  res: ServerResponse,
  service: MomentsService,
  result: ServiceResult<T>,
): Promise<void> {
  await service.flush();
  sendResult(res, result);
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
export function createMomentsHttpServer(service: MomentsService): Server {
  return createServer((req: IncomingMessage, res: ServerResponse) => {
    void (async () => {
      try {
        const rawMethod = (req.method ?? "GET").toUpperCase();
        const methodOverride = headerValue(req, "x-http-method-override")?.trim().toUpperCase();
        const method = rawMethod === "POST" && methodOverride === "PATCH" ? "PATCH" : rawMethod;
        const url = new URL(req.url ?? "/", "http://localhost");
        const auth = headerValue(req, "authorization");

      if (method === "GET" && (url.pathname === "/healthz" || url.pathname === "/readyz")) {
        res.writeHead(200, {
          "content-type": "application/json; charset=utf-8",
          "cache-control": "no-store",
        });
        res.end(
          JSON.stringify({
            status: url.pathname === "/healthz" ? "ok" : "ready",
            service: "wordway-moments",
            api_prefix: API_PREFIX,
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
        const parsed = await readJsonBody(req);
        if (!parsed.ok) {
          sendResult(res, { statusCode: 400, body: parsed.error });
          return;
        }
        sendResult(res, await service.requestEmailOtpAsync(parsed.value));
        return;
      }

      if (method === "POST" && subPath === "/accounts") {
        const parsed = await readJsonBody(req);
        if (!parsed.ok) {
          sendResult(res, { statusCode: 400, body: parsed.error });
          return;
        }
        sendResult(res, await service.createAccountAsync(parsed.value));
        return;
      }

      if (method === "DELETE" && subPath === "/accounts/me") {
        await sendFlushedResult(res, service, service.deleteMyAccount(auth));
        return;
      }

      if (method === "POST" && subPath === "/sessions") {
        const parsed = await readJsonBody(req);
        if (!parsed.ok) {
          sendResult(res, { statusCode: 400, body: parsed.error });
          return;
        }
        sendResult(res, await service.createSessionAsync(parsed.value));
        return;
      }

      if (method === "GET" && subPath === "/friends") {
        sendResult(res, service.listFriends(auth));
        return;
      }

      if (method === "POST" && subPath === "/friends/invites") {
        await sendFlushedResult(res, service, service.createFriendInvite(auth));
        return;
      }

      const acceptInviteMatch = /^\/friends\/invites\/([^/]+)\/accept$/.exec(subPath);
      if (method === "POST" && acceptInviteMatch?.[1]) {
        await sendFlushedResult(
          res,
          service,
          service.acceptFriendInvite(auth, decodeURIComponent(acceptInviteMatch[1])),
        );
        return;
      }

      const removeFriendMatch = /^\/friends\/([^/]+)$/.exec(subPath);
      if (method === "DELETE" && removeFriendMatch?.[1]) {
        await sendFlushedResult(
          res,
          service,
          service.removeFriend(auth, decodeURIComponent(removeFriendMatch[1])),
        );
        return;
      }

      if (method === "POST" && subPath === "/media/uploads") {
        const parsed = await readJsonBody(req);
        if (!parsed.ok) {
          sendResult(res, { statusCode: 400, body: parsed.error });
          return;
        }
        await sendFlushedResult(res, service, service.requestMediaUpload(auth, parsed.value));
        return;
      }

      if (method === "POST" && subPath === "/moments") {
        const parsed = await readJsonBody(req);
        if (!parsed.ok) {
          sendResult(res, { statusCode: 400, body: parsed.error });
          return;
        }
        sendResult(res, await service.createMomentAsync(auth, parsed.value));
        return;
      }

      if (method === "GET" && subPath === "/moments/inbox") {
        const cursor = url.searchParams.get("cursor");
        const limit = parseOptionalInt(url.searchParams.get("limit"));
        sendResult(
          res,
          service.listInboxMoments(auth, {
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
          service.listSentMoments(auth, {
            ...(cursor !== null ? { cursor } : {}),
            ...(limit !== undefined ? { limit } : {}),
          }),
        );
        return;
      }

      const saveMomentMatch = /^\/moments\/([^/]+)\/saves$/.exec(subPath);
      if (method === "POST" && saveMomentMatch?.[1]) {
        await sendFlushedResult(
          res,
          service,
          service.recordMomentSave(auth, decodeURIComponent(saveMomentMatch[1])),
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
          await sendFlushedResult(res, service, service.updateMomentTtl(auth, momentId, parsed.value));
          return;
        }
        if (method === "DELETE") {
          await sendFlushedResult(res, service, service.withdrawMoment(auth, momentId));
          return;
        }
      }

      if (method === "PUT" && subPath === "/settings/discover") {
        const parsed = await readJsonBody(req);
        if (!parsed.ok) {
          sendResult(res, { statusCode: 400, body: parsed.error });
          return;
        }
        await sendFlushedResult(res, service, service.updateDiscoverSetting(auth, parsed.value));
        return;
      }

      if (method === "GET" && subPath === "/discover") {
        const targetLanguage = url.searchParams.get("targetLanguage");
        const cursor = url.searchParams.get("cursor");
        const limit = parseOptionalInt(url.searchParams.get("limit"));
        sendResult(
          res,
          service.fetchDiscoverBatch(auth, {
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
        await sendFlushedResult(res, service, service.createReport(auth, parsed.value));
        return;
      }

      if (method === "POST" && subPath === "/blocks") {
        const parsed = await readJsonBody(req);
        if (!parsed.ok) {
          sendResult(res, { statusCode: 400, body: parsed.error });
          return;
        }
        await sendFlushedResult(res, service, service.blockAccount(auth, parsed.value));
        return;
      }

      if (method === "POST" && subPath === "/push-tokens") {
        const parsed = await readJsonBody(req);
        if (!parsed.ok) {
          sendResult(res, { statusCode: 400, body: parsed.error });
          return;
        }
        await sendFlushedResult(res, service, service.registerPushToken(auth, parsed.value));
        return;
      }

      if (method === "GET" && subPath === "/admin/moderation-cases") {
        const statusParam = url.searchParams.get("status");
        const cursor = url.searchParams.get("cursor");
        const limit = parseOptionalInt(url.searchParams.get("limit"));
        sendResult(
          res,
          await service.listModerationCasesAsync(auth, {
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
        await sendFlushedResult(
          res,
          service,
          await service.submitModerationDecisionAsync(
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
          await sendFlushedResult(
            res,
            service,
            await service.suspendAccountAsync(auth, accountId, parsed.value),
          );
          return;
        }
        if (method === "DELETE") {
          await sendFlushedResult(
            res,
            service,
            await service.unsuspendAccountAsync(auth, accountId),
          );
          return;
        }
      }

        sendResult(res, {
          statusCode: 404,
          body: { code: "NOT_FOUND", message: "Moments API route not found" },
        });
      } catch (err: unknown) {
        if (!res.headersSent) {
          res.writeHead(500, {
            "content-type": "application/json; charset=utf-8",
            "cache-control": "no-store",
          });
          res.end(
            JSON.stringify({
              code: "BAD_REQUEST",
              message: err instanceof Error ? err.message : "Internal Moments server error",
            }),
          );
        }
      }
    })();
  });
}
