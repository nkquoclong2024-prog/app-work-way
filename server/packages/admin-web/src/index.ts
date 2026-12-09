import { createHash } from "node:crypto";
import { createServer } from "node:http";
import type { IncomingMessage, Server, ServerResponse } from "node:http";
import { TZDate } from "@date-fns/tz";
import { format } from "date-fns";
import { DEFAULT_DAILY_SPEECH_LIMIT } from "@wordway/cloud";
import type {
  AdminMetricsResponse,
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

const ADMIN_TIME_ZONE = "Asia/Ho_Chi_Minh";
const MAX_ADMIN_BODY_BYTES = 256 * 1024;

// Inline stylesheet allowed by CSP hash only (no 'unsafe-inline'): responsive tables, focus rings, dark mode.
const ADMIN_PAGE_STYLE = `
:root{color-scheme:light dark;--fg:#1b1f24;--bg:#fff;--muted:#57606a;--line:#d0d7de;--accent:#0b57d0}
@media (prefers-color-scheme:dark){:root{--fg:#e6edf3;--bg:#0d1117;--muted:#9da7b3;--line:#30363d;--accent:#79b8ff}}
body{margin:0;font:16px/1.5 system-ui,-apple-system,"Segoe UI",Roboto,"Noto Sans",sans-serif;color:var(--fg);background:var(--bg)}
main{max-width:80rem;margin:0 auto;padding:1rem}
h1{font-size:1.5rem}h2{font-size:1.25rem}
a{color:var(--accent)}
a:focus-visible,.table-wrap:focus-visible{outline:3px solid var(--accent);outline-offset:2px}
.skip{position:absolute;left:-999px}
.skip:focus{left:.5rem;top:.5rem;background:var(--bg);padding:.25rem .5rem}
.table-wrap{overflow-x:auto;border:1px solid var(--line);border-radius:.5rem}
table{border-collapse:collapse;width:100%;min-width:40rem}
caption{text-align:left;padding:.5rem;color:var(--muted)}
th,td{padding:.5rem;border-top:1px solid var(--line);text-align:left;vertical-align:top;overflow-wrap:anywhere}
th{white-space:nowrap}
.num{text-align:right;font-variant-numeric:tabular-nums}
.empty{color:var(--muted);text-align:center}
.notice{border-left:4px solid var(--accent);padding:.25rem 1rem}
`.trim();

const ADMIN_PAGE_STYLE_HASH = createHash("sha256").update(ADMIN_PAGE_STYLE, "utf8").digest("base64");

const HTML_SECURITY_HEADERS = {
  "content-type": "text/html; charset=utf-8",
  "cache-control": "no-store",
  "content-security-policy": `default-src 'none'; style-src 'sha256-${ADMIN_PAGE_STYLE_HASH}'; frame-ancestors 'none'`,
  "x-frame-options": "DENY",
  "x-content-type-options": "nosniff",
} as const;

export interface AdminWebServerOptions {
  readonly clock?: () => Date;
}

export interface ModerationDashboardRenderOptions {
  /** Set when the audit log could not be loaded, so the page never claims the log is empty. */
  readonly auditLogError?: string | null;
}

function escapeHtml(raw: string): string {
  return raw
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");
}

/** Renders a number as escaped text; non-finite values show a dash instead of "NaN". */
function formatNumber(value: number, fractionDigits?: number): string {
  if (typeof value !== "number" || !Number.isFinite(value)) {
    return "-";
  }
  return escapeHtml(fractionDigits === undefined ? String(value) : value.toFixed(fractionDigits));
}

function renderPageShell(title: string, body: string): string {
  return `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <meta name="color-scheme" content="light dark" />
  <title>${escapeHtml(title)}</title>
  <style>${ADMIN_PAGE_STYLE}</style>
</head>
<body>
  <a class="skip" href="#main">Skip to content</a>
  <main id="main">
${body}
  </main>
</body>
</html>`;
}

function renderTableSection(
  headingId: string,
  heading: string,
  caption: string,
  columns: readonly { readonly label: string; readonly numeric?: boolean }[],
  rowsHtml: string,
  emptyMessage: string,
  isEmpty: boolean,
): string {
  const head = columns
    .map((c) => `<th scope="col"${c.numeric ? ' class="num"' : ""}>${escapeHtml(c.label)}</th>`)
    .join("");
  const bodyRows = isEmpty
    ? `<tr><td colspan="${columns.length}" class="empty">${emptyMessage}</td></tr>`
    : rowsHtml;
  return `    <section aria-labelledby="${headingId}">
      <h2 id="${headingId}">${escapeHtml(heading)}</h2>
      <div class="table-wrap" role="region" aria-labelledby="${headingId}" tabindex="0">
        <table>
          <caption>${escapeHtml(caption)}</caption>
          <thead><tr>${head}</tr></thead>
          <tbody>${bodyRows}</tbody>
        </table>
      </div>
    </section>`;
}

function formatIctDate(now: Date): string {
  return format(new TZDate(now, ADMIN_TIME_ZONE), "yyyy-MM-dd");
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
  const metricRows = metrics.buckets
    .map(
      (b) =>
        `<tr>` +
        `<td>${escapeHtml(b.date)}</td>` +
        `<td>${escapeHtml(b.endpoint)}</td>` +
        `<td>${escapeHtml(b.model_version)}</td>` +
        `<td class="num">${formatNumber(b.total_requests)}</td>` +
        `<td class="num">${formatNumber(b.error_rate * 100, 1)}%</td>` +
        `<td class="num">${formatNumber(b.p50_latency_ms)} / ${formatNumber(b.p90_latency_ms)} ms</td>` +
        `<td class="num">$${formatNumber(b.estimated_cost_per_request_usd, 4)}</td>` +
        `</tr>`,
    )
    .join("");

  const packItems = cfg.model_packs
    .map(
      (p) =>
        `<li><code>${escapeHtml(p.id)}</code> (${escapeHtml(p.tier)}) — v${escapeHtml(p.version)} — ${formatNumber(Math.round(p.size_bytes / (1024 * 1024)))} MB</li>`,
    )
    .join("");
  const packList =
    cfg.model_packs.length === 0
      ? `<p class="empty">No model pack manifests configured.</p>`
      : `<ul>${packItems}</ul>`;

  const body = `    <h1>Wordway Cloud Operations Console (F-42)</h1>
    <p>Updated UTC: <code>${escapeHtml(runtimeConfig.updated_at_utc)}</code></p>
    <section aria-labelledby="runtime-config-heading">
      <h2 id="runtime-config-heading">Active Runtime Configuration</h2>
      <ul>
        <li>Daily Cloud Asks: <strong>${formatNumber(cfg.default_daily_asks)}</strong> (+${formatNumber(cfg.first_day_bonus_asks)} first-day bonus)</li>
        <li>Daily Cloud PAM: <strong>${formatNumber(cfg.default_daily_pam)}</strong></li>
        <li>Daily Cloud Speech: <strong>${formatNumber(cfg.default_daily_speech ?? DEFAULT_DAILY_SPEECH_LIMIT)}</strong></li>
        <li>Min App Version: <code>${escapeHtml(cfg.min_app_version)}</code> (API: <code>${escapeHtml(cfg.min_api_version)}</code>)</li>
        <li>Max Request Bytes: ${formatNumber(cfg.max_request_bytes)}</li>
      </ul>
      <h3>3-Tier Model Pack Manifests</h3>
      ${packList}
    </section>
${renderTableSection(
  "metrics-heading",
  "Anonymous Operational Metrics (Zero Learner Media/Text)",
  "Anonymous operational metrics by date (UTC), endpoint, and model",
  [
    { label: "Date" },
    { label: "Endpoint" },
    { label: "Model" },
    { label: "Requests", numeric: true },
    { label: "Error Rate", numeric: true },
    { label: "P50 / P90", numeric: true },
    { label: "Est. Cost/Req", numeric: true },
  ],
  metricRows,
  "No anonymous operational metrics recorded for selected range.",
  metrics.buckets.length === 0,
)}`;
  return renderPageShell("Wordway Internal Cloud Ops (ADMIN)", body);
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
  options: ModerationDashboardRenderOptions = {},
): string {
  const caseRows = cases.items
    .map((item) => {
      const snapshot = momentSnapshots.get(item.moment_id);
      const contentSummary = snapshot
        ? `<span lang="${escapeHtml(snapshot.target_language)}">${escapeHtml(snapshot.term)}</span> — ` +
          `<span lang="${escapeHtml(snapshot.native_language)}">${escapeHtml(snapshot.sense)}</span> ` +
          `(${escapeHtml(snapshot.visibility)})`
        : "(account-level case)";
      return (
        `<tr>` +
        `<td><code>${escapeHtml(item.case_id)}</code></td>` +
        `<td><code>${escapeHtml(item.moment_id)}</code></td>` +
        `<td>${contentSummary}</td>` +
        `<td><code>${escapeHtml(item.sender_account_id)}</code></td>` +
        `<td class="num">${formatNumber(item.report_count)}</td>` +
        `<td>${escapeHtml(item.status)}</td>` +
        `<td>${escapeHtml(item.decision ?? "-")}</td>` +
        `</tr>`
      );
    })
    .join("");

  const auditRows = auditEntries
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

  const filterLinks = (["OPEN", "RESOLVED"] as const)
    .map((status) =>
      status === statusFilter
        ? `<a href="?status=${status}" aria-current="page">${status}</a>`
        : `<a href="?status=${status}">${status}</a>`,
    )
    .join(" | ");
  const nextPageLink =
    cases.has_more && cases.next_cursor
      ? `<p><a href="?status=${escapeHtml(statusFilter)}&amp;cursor=${escapeHtml(encodeURIComponent(cases.next_cursor))}" rel="next">Next page of cases</a></p>`
      : "";
  const auditNotice = options.auditLogError
    ? `    <p class="notice" role="alert">Moderator audit log could not be loaded: ${escapeHtml(options.auditLogError)}</p>\n`
    : "";

  const body = `    <h1>Wordway Web Moderation Console (F-83)</h1>
    <nav aria-label="Moderation queue filter">${filterLinks}</nav>
    <p>Queue Filter: <strong>${escapeHtml(statusFilter)}</strong> (${formatNumber(cases.items.length)} cases${cases.has_more ? " on this page, more available" : ""})</p>
${renderTableSection(
  "cases-heading",
  "Moderation Cases",
  "Reported Moments moderation queue",
  [
    { label: "Case ID" },
    { label: "Moment ID" },
    { label: "Snapshot" },
    { label: "Sender Account" },
    { label: "Reports", numeric: true },
    { label: "Status" },
    { label: "Decision" },
  ],
  caseRows,
  `No ${escapeHtml(statusFilter)} moderation cases in queue.`,
  cases.items.length === 0,
)}
    ${nextPageLink}
${auditNotice}${renderTableSection(
  "audit-heading",
  "Moderator Audit Log",
  "Moderator audit actions log",
  [
    { label: "UTC" },
    { label: "Moderator" },
    { label: "Action" },
    { label: "Detail" },
    { label: "Audit Notes" },
  ],
  auditRows,
  options.auditLogError
    ? "Audit log unavailable."
    : "No moderator audit actions recorded yet.",
  auditEntries.length === 0,
)}`;
  return renderPageShell("Wordway Internal Web Moderation (MODERATOR)", body);
}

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
    "x-content-type-options": "nosniff",
    ...extraHeaders,
  });
  res.end(JSON.stringify(body));
}

async function probeCloudReadiness(cloudService: CloudService): Promise<boolean> {
  try {
    return await cloudService.pingStateStore();
  } catch {
    return false;
  }
}

async function probeMomentsReadiness(momentsService?: MomentsService): Promise<boolean | null> {
  if (!momentsService) {
    return null;
  }
  try {
    return await momentsService.pingRepository();
  } catch {
    return false;
  }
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
  options: AdminWebServerOptions = {},
): Server {
  const clock = options.clock ?? (() => new Date());

  return createServer((req: IncomingMessage, res: ServerResponse) => {
    void (async () => {
      try {
        const method = (req.method ?? "GET").toUpperCase();
        const url = new URL(req.url ?? "/", "http://localhost");
        const auth = headerValue(req, "authorization");
        const today = formatIctDate(clock());

        if (method === "GET" && url.pathname === "/healthz") {
          writeJson(res, 200, {
            status: "ok",
            service: "wordway-admin-web",
            moderation_enabled: Boolean(momentsService),
          });
          return;
        }

        if (method === "GET" && url.pathname === "/readyz") {
          const [cloudRedisReady, momentsDbReady] = await Promise.all([
            probeCloudReadiness(cloudService),
            probeMomentsReadiness(momentsService),
          ]);
          const allReady = cloudRedisReady && (momentsDbReady === null || momentsDbReady);
          writeJson(res, allReady ? 200 : 503, {
            status: allReady ? "ready" : "not_ready",
            service: "wordway-admin-web",
            moderation_enabled: Boolean(momentsService),
            checks: {
              cloud_redis: cloudRedisReady,
              moments_db: momentsDbReady,
            },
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
          res.writeHead(200, HTML_SECURITY_HEADERS);
          res.end(html);
          return;
        }

        if (method === "PUT" && url.pathname === "/admin/config") {
          const raw = await readBodyText(req);
          let payload: unknown;
          try {
            payload = JSON.parse(raw);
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
            const rawStatus = url.searchParams.get("status") ?? "OPEN";
            if (rawStatus !== "OPEN" && rawStatus !== "RESOLVED") {
              writeJson(res, 400, {
                code: "BAD_REQUEST",
                message: "Query parameter status must be OPEN or RESOLVED",
              });
              return;
            }
            const statusParam: ModerationCaseStatus = rawStatus;
            const cursorParam = url.searchParams.get("cursor");
            const casesResult = await momentsService.listModerationCases(auth, {
              status: statusParam,
              ...(cursorParam ? { cursor: cursorParam } : {}),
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
              auditResult.statusCode === 200
                ? {}
                : { auditLogError: `HTTP ${auditResult.statusCode}` },
            );
            res.writeHead(200, HTML_SECURITY_HEADERS);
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
} from "./main.js";
export type { AdminWebEnvConfig } from "./main.js";
