import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import type {
  AdminMetricsResponse,
  AdminRuntimeConfig,
  AdminRuntimeConfigResponse,
  CloudService,
} from "@wordway/cloud";
import type {
  ModerationAuditEntry,
  ModerationCaseListResponse,
  ModerationCaseStatus,
  MomentsService,
  MomentSummary,
} from "@wordway/moments";

export type AdminRole = "ADMIN" | "MODERATOR";

export interface AdminWebModuleManifest {
  readonly name: "admin-web";
  readonly allowedRoles: readonly AdminRole[];
  readonly requiresInternalAuth: true;
}

const ALLOWED_ROLES: readonly AdminRole[] = ["ADMIN", "MODERATOR"];

export function getAdminWebModuleManifest(): AdminWebModuleManifest {
  return {
    name: "admin-web",
    allowedRoles: ALLOWED_ROLES,
    requiresInternalAuth: true,
  };
}

export function canAccessAdminWeb(role: string): role is AdminRole {
  return role === "ADMIN" || role === "MODERATOR";
}

function escapeHtml(raw: string): string {
  return raw
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
}

/**
 * Minimal internal SSR HTML console for ADMIN Cloud operations (PRD F-42, ADR-0001).
 * Renders dynamic runtime quotas, min app versions, DeviceTier thresholds, model pack manifests,
 * and strictly anonymous latency/error/cost telemetry buckets (zero learner PII or media).
 */
export function renderAdminDashboardHtml(
  runtimeConfig: AdminRuntimeConfigResponse,
  metrics: AdminMetricsResponse,
): string {
  const cfg = runtimeConfig.config;
  const metricRows =
    metrics.buckets.length === 0
      ? `<tr><td colspan="7">No anonymous operational metrics recorded for selected range.</td></tr>`
      : metrics.buckets
          .map(
            (b) =>
              `<tr>` +
              `<td>${escapeHtml(b.date)}</td>` +
              `<td>${escapeHtml(b.endpoint)}</td>` +
              `<td>${escapeHtml(b.model_version)}</td>` +
              `<td>${b.total_requests}</td>` +
              `<td>${(b.error_rate * 100).toFixed(1)}%</td>` +
              `<td>${b.p50_latency_ms} / ${b.p90_latency_ms} ms</td>` +
              `<td>$${b.estimated_cost_per_request_usd.toFixed(4)}</td>` +
              `</tr>`,
          )
          .join("");

  const packRows = cfg.model_packs
    .map(
      (p) =>
        `<li><code>${escapeHtml(p.id)}</code> (${escapeHtml(p.tier)}) — v${escapeHtml(p.version)} — ${Math.round(p.size_bytes / (1024 * 1024))} MB</li>`,
    )
    .join("");

  return `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <title>Wordway Internal Cloud Ops (ADMIN)</title>
</head>
<body>
  <main>
    <h1>Wordway Cloud Operations Console (F-42)</h1>
    <p>Updated UTC: <code>${escapeHtml(runtimeConfig.updated_at_utc)}</code></p>
    <section>
      <h2>Active Runtime Configuration</h2>
      <ul>
        <li>Daily Cloud Asks: <strong>${cfg.default_daily_asks}</strong> (+${cfg.first_day_bonus_asks} first-day bonus)</li>
        <li>Daily Cloud PAM: <strong>${cfg.default_daily_pam}</strong></li>
        <li>Min App Version: <code>${escapeHtml(cfg.min_app_version)}</code> (API: <code>${escapeHtml(cfg.min_api_version)}</code>)</li>
        <li>Max Request Bytes: ${cfg.max_request_bytes}</li>
      </ul>
      <h3>3-Tier Model Pack Manifests</h3>
      <ul>${packRows}</ul>
    </section>
    <section>
      <h2>Anonymous Operational Metrics (Zero Learner Media/Text)</h2>
      <table>
        <thead>
          <tr>
            <th>Date</th><th>Endpoint</th><th>Model</th><th>Requests</th>
            <th>Error Rate</th><th>P50 / P90</th><th>Est. Cost/Req</th>
          </tr>
        </thead>
        <tbody>${metricRows}</tbody>
      </table>
    </section>
  </main>
</body>
</html>`;
}

/**
 * Minimal internal SSR HTML console for MODERATOR Moments safety review (PRD §5.4, F-83, EC-38).
 * Strictly separated from ADMIN Cloud Operations; displays reported Moments queue & audit trail.
 */
export function renderModerationDashboardHtml(
  cases: ModerationCaseListResponse,
  auditEntries: readonly ModerationAuditEntry[],
  momentSnapshots: ReadonlyMap<string, MomentSummary>,
  statusFilter: ModerationCaseStatus = "OPEN",
): string {
  const caseRows =
    cases.items.length === 0
      ? `<tr><td colspan="7">No ${escapeHtml(statusFilter)} moderation cases in queue.</td></tr>`
      : cases.items
          .map((item) => {
            const snapshot = momentSnapshots.get(item.moment_id);
            const contentSummary = snapshot
              ? `${escapeHtml(snapshot.term)} — ${escapeHtml(snapshot.sense)} (${escapeHtml(snapshot.visibility)})`
              : "(account-level case)";
            return (
              `<tr>` +
              `<td><code>${escapeHtml(item.case_id)}</code></td>` +
              `<td><code>${escapeHtml(item.moment_id)}</code></td>` +
              `<td>${contentSummary}</td>` +
              `<td><code>${escapeHtml(item.sender_account_id)}</code></td>` +
              `<td>${item.report_count}</td>` +
              `<td>${escapeHtml(item.status)}</td>` +
              `<td>${escapeHtml(item.decision ?? "-")}</td>` +
              `</tr>`
            );
          })
          .join("");

  const auditRows =
    auditEntries.length === 0
      ? `<tr><td colspan="5">No moderator audit actions recorded yet.</td></tr>`
      : auditEntries
          .map(
            (entry) =>
              `<tr>` +
              `<td>${escapeHtml(entry.recorded_at_utc)}</td>` +
              `<td>${escapeHtml(entry.moderator_subject)}</td>` +
              `<td>${escapeHtml(entry.action)}</td>` +
              `<td>${escapeHtml(entry.detail)}</td>` +
              `<td>${escapeHtml(entry.audit_notes)}</td>` +
              `</tr>`,
          )
          .join("");

  return `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <title>Wordway Internal Web Moderation (MODERATOR)</title>
</head>
<body>
  <main>
    <h1>Wordway Web Moderation Console (F-83)</h1>
    <p>Queue Filter: <strong>${escapeHtml(statusFilter)}</strong> (${cases.items.length} cases)</p>
    <section>
      <h2>Moderation Cases</h2>
      <table>
        <thead>
          <tr>
            <th>Case ID</th><th>Moment ID</th><th>Snapshot</th><th>Sender Account</th>
            <th>Reports</th><th>Status</th><th>Decision</th>
          </tr>
        </thead>
        <tbody>${caseRows}</tbody>
      </table>
    </section>
    <section>
      <h2>Moderator Audit Log</h2>
      <table>
        <thead>
          <tr>
            <th>UTC</th><th>Moderator</th><th>Action</th><th>Detail</th><th>Audit Notes</th>
          </tr>
        </thead>
        <tbody>${auditRows}</tbody>
      </table>
    </section>
  </main>
</body>
</html>`;
}

const MAX_ADMIN_BODY_BYTES = 256 * 1024;

class PayloadTooLargeError extends Error {
  constructor() {
    super("Request body exceeds 256 KiB limit");
    this.name = "PayloadTooLargeError";
  }
}

function headerValue(req: IncomingMessage, name: string): string | undefined {
  const raw = req.headers[name.toLowerCase()];
  if (Array.isArray(raw)) return raw[0];
  return typeof raw === "string" ? raw : undefined;
}

async function readBodyText(
  req: IncomingMessage,
  maxBytes: number = MAX_ADMIN_BODY_BYTES,
): Promise<string> {
  const contentLengthRaw = headerValue(req, "content-length");
  if (contentLengthRaw !== undefined) {
    const declaredBytes = Number.parseInt(contentLengthRaw, 10);
    if (Number.isFinite(declaredBytes) && declaredBytes > maxBytes) {
      req.pause();
      throw new PayloadTooLargeError();
    }
  }

  return new Promise<string>((resolve, reject) => {
    const chunks: Buffer[] = [];
    let totalBytes = 0;

    const cleanup = (): void => {
      req.off("data", onData);
      req.off("end", onEnd);
      req.off("error", onError);
      req.off("aborted", onAborted);
    };

    const onData = (chunk: Buffer | Uint8Array | string): void => {
      const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
      totalBytes += buf.byteLength;
      if (totalBytes > maxBytes) {
        cleanup();
        req.pause();
        reject(new PayloadTooLargeError());
        return;
      }
      chunks.push(buf);
    };

    const onEnd = (): void => {
      cleanup();
      resolve(Buffer.concat(chunks).toString("utf8"));
    };

    const onError = (err: Error): void => {
      cleanup();
      reject(err);
    };

    const onAborted = (): void => {
      cleanup();
      reject(new Error("Request body stream aborted"));
    };

    req.on("data", onData);
    req.on("end", onEnd);
    req.on("error", onError);
    req.on("aborted", onAborted);
  });
}

function writeJson(
  res: ServerResponse,
  statusCode: number,
  body: unknown,
  extraHeaders?: Readonly<Record<string, string>>,
): void {
  res.writeHead(statusCode, {
    "content-type": "application/json; charset=utf-8",
    "cache-control": "no-store",
    ...extraHeaders,
  });
  res.end(JSON.stringify(body));
}

/**
 * Internal Admin & Moderation Web HTTP server (PRD §5.4, F-42, F-83).
 * Enforces strict role separation:
 * - `/admin*` delegates to CloudService (`ADMIN` SSO role ONLY)
 * - `/moderation*` delegates to MomentsService (`MODERATOR` SSO role ONLY)
 */
export function createAdminWebServer(
  cloudService: CloudService,
  momentsService?: MomentsService,
): Server {
  return createServer((req: IncomingMessage, res: ServerResponse) => {
    void (async () => {
      try {
        const method = (req.method ?? "GET").toUpperCase();
        const url = new URL(req.url ?? "/", "http://localhost");
        const auth = headerValue(req, "authorization");
        const today = new Date().toISOString().slice(0, 10);

        if (method === "GET" && (url.pathname === "/healthz" || url.pathname === "/readyz")) {
          writeJson(res, 200, {
            status: url.pathname === "/healthz" ? "ok" : "ready",
            service: "wordway-admin-web",
            moderation_enabled: Boolean(momentsService),
          });
          return;
        }

        if (method === "GET" && url.pathname === "/admin") {
          const fromDate = url.searchParams.get("from_date") ?? "2000-01-01";
          const toDate = url.searchParams.get("to_date") ?? today;
          const metricsResult = await cloudService.getAdminMetrics(auth, { fromDate, toDate });
          if (metricsResult.statusCode !== 200) {
            writeJson(res, metricsResult.statusCode, metricsResult.body);
            return;
          }
          const html = renderAdminDashboardHtml(
            await cloudService.loadRuntimeConfig(),
            metricsResult.body as AdminMetricsResponse,
          );
          res.writeHead(200, {
            "content-type": "text/html; charset=utf-8",
            "cache-control": "no-store",
          });
          res.end(html);
          return;
        }

        if (method === "PUT" && url.pathname === "/admin/config") {
          const raw = await readBodyText(req);
          let payload: AdminRuntimeConfig;
          try {
            payload = JSON.parse(raw) as AdminRuntimeConfig;
          } catch {
            writeJson(res, 400, { code: "BAD_REQUEST", message: "Invalid JSON payload" });
            return;
          }
          const result = await cloudService.updateAdminRuntimeConfig(
            auth,
            headerValue(req, "idempotency-key"),
            payload,
          );
          writeJson(res, result.statusCode, result.body);
          return;
        }

        if (momentsService && url.pathname.startsWith("/moderation")) {
          if (method === "GET" && url.pathname === "/moderation") {
            const statusParam = (url.searchParams.get("status") ?? "OPEN") as ModerationCaseStatus;
            const casesResult = await momentsService.listModerationCases(auth, {
              status: statusParam,
            });
            if (casesResult.statusCode !== 200) {
              writeJson(res, casesResult.statusCode, casesResult.body);
              return;
            }
            const casesBody = casesResult.body as ModerationCaseListResponse;
            const [auditResult, momentSnapshots] = await Promise.all([
              momentsService.getModerationAuditLog(auth),
              momentsService.getMomentSnapshots(casesBody.items.map((item) => item.moment_id)),
            ]);
            const auditEntries =
              auditResult.statusCode === 200
                ? (auditResult.body as { readonly entries: readonly ModerationAuditEntry[] }).entries
                : [];
            const html = renderModerationDashboardHtml(
              casesBody,
              auditEntries,
              momentSnapshots,
              statusParam,
            );
            res.writeHead(200, {
              "content-type": "text/html; charset=utf-8",
              "cache-control": "no-store",
            });
            res.end(html);
            return;
          }

          const decisionMatch = /^\/moderation\/cases\/([^/]+)\/decision$/.exec(url.pathname);
          if (method === "POST" && decisionMatch?.[1]) {
            const caseId = decodeURIComponent(decisionMatch[1]);
            const raw = await readBodyText(req);
            let payload: unknown;
            try {
              payload = JSON.parse(raw) as unknown;
            } catch {
              writeJson(res, 400, { code: "BAD_REQUEST", message: "Invalid JSON payload" });
              return;
            }
            const result = await momentsService.submitModerationDecision(auth, caseId, payload);
            writeJson(res, result.statusCode, result.body);
            return;
          }

          const suspendMatch = /^\/moderation\/accounts\/([^/]+)\/suspend$/.exec(url.pathname);
          if (suspendMatch?.[1]) {
            const accountId = decodeURIComponent(suspendMatch[1]);
            if (method === "POST") {
              const raw = await readBodyText(req);
              let payload: unknown;
              try {
                payload = JSON.parse(raw) as unknown;
              } catch {
                writeJson(res, 400, { code: "BAD_REQUEST", message: "Invalid JSON payload" });
                return;
              }
              const result = await momentsService.suspendAccount(auth, accountId, payload);
              writeJson(res, result.statusCode, result.body);
              return;
            }
            if (method === "DELETE") {
              const result = await momentsService.unsuspendAccount(auth, accountId);
              writeJson(res, result.statusCode, result.body);
              return;
            }
          }
        }

        writeJson(res, 404, { code: "BAD_REQUEST", message: "Admin route not found" });
      } catch (err: unknown) {
        if (err instanceof PayloadTooLargeError) {
          if (!res.headersSent) {
            writeJson(
              res,
              413,
              { code: "PAYLOAD_TOO_LARGE", message: err.message },
              { connection: "close" },
            );
          } else if (!res.writableEnded) {
            res.end();
          }
          return;
        }
        if (err instanceof URIError) {
          if (!res.headersSent) {
            writeJson(res, 400, {
              code: "BAD_REQUEST",
              message: "Malformed URL encoding in request path",
            });
          } else if (!res.writableEnded) {
            res.end();
          }
          return;
        }
        const errorName = err instanceof Error ? err.name : "UnknownError";
        process.stderr.write(`[wordway-admin-web] unhandled request error: ${errorName}\n`);
        if (!res.headersSent) {
          writeJson(res, 500, {
            code: "INTERNAL_ERROR",
            message: "Internal admin server error",
          });
        } else if (!res.writableEnded) {
          res.end();
        }
      }
    })();
  });
}

export {
  assertProductionAdminWebEnv,
  parseAdminWebEnv,
  startAdminWebServerFromEnv,
  type AdminWebEnvConfig,
} from "./main.js";
