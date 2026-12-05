import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import type {
  AdminMetricsResponse,
  AdminRuntimeConfig,
  AdminRuntimeConfigResponse,
  CloudService,
} from "@wordway/cloud";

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

function headerValue(req: IncomingMessage, name: string): string | undefined {
  const raw = req.headers[name.toLowerCase()];
  if (Array.isArray(raw)) return raw[0];
  return typeof raw === "string" ? raw : undefined;
}

async function readBodyText(req: IncomingMessage): Promise<string> {
  const chunks: Buffer[] = [];
  for await (const chunk of req) {
    chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk as Uint8Array));
  }
  return Buffer.concat(chunks).toString("utf8");
}

/**
 * Internal Admin Web HTTP server delegating config & anonymous telemetry directly to CloudService
 * with strict ADMIN SSO bearer verification (PRD §5.4, F-42).
 */
export function createAdminWebServer(cloudService: CloudService): Server {
  return createServer((req: IncomingMessage, res: ServerResponse) => {
    void (async () => {
      const method = (req.method ?? "GET").toUpperCase();
      const url = new URL(req.url ?? "/", "http://localhost");
      const auth = headerValue(req, "authorization");
      const today = new Date().toISOString().slice(0, 10);

      if (method === "GET" && url.pathname === "/admin") {
        const fromDate = url.searchParams.get("from_date") ?? "2000-01-01";
        const toDate = url.searchParams.get("to_date") ?? today;
        const metricsResult = cloudService.getAdminMetrics(auth, { fromDate, toDate });
        if (metricsResult.statusCode !== 200) {
          res.writeHead(metricsResult.statusCode, { "content-type": "application/json; charset=utf-8" });
          res.end(JSON.stringify(metricsResult.body));
          return;
        }
        const html = renderAdminDashboardHtml(
          cloudService.getCurrentRuntimeConfig(),
          metricsResult.body as AdminMetricsResponse,
        );
        res.writeHead(200, { "content-type": "text/html; charset=utf-8", "cache-control": "no-store" });
        res.end(html);
        return;
      }

      if (method === "PUT" && url.pathname === "/admin/config") {
        const raw = await readBodyText(req);
        let payload: AdminRuntimeConfig;
        try {
          payload = JSON.parse(raw) as AdminRuntimeConfig;
        } catch {
          res.writeHead(400, { "content-type": "application/json; charset=utf-8" });
          res.end(JSON.stringify({ code: "BAD_REQUEST", message: "Invalid JSON payload" }));
          return;
        }
        const result = cloudService.updateAdminRuntimeConfig(
          auth,
          headerValue(req, "idempotency-key"),
          payload,
        );
        res.writeHead(result.statusCode, { "content-type": "application/json; charset=utf-8" });
        res.end(JSON.stringify(result.body));
        return;
      }

      res.writeHead(404, { "content-type": "application/json; charset=utf-8" });
      res.end(JSON.stringify({ code: "BAD_REQUEST", message: "Admin route not found" }));
    })();
  });
}
