import { randomUUID } from "node:crypto";
import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import type {
  AdminAuthVerifier,
  AdminMetricsResponse,
  AdminPrincipal,
  AdminRuntimeConfig,
  AdminRuntimeConfigResponse,
  CloudService,
} from "@wordway/cloud";
import type {
  ModerationAuditEntry,
  ModerationCaseListResponse,
  ModerationCaseStatus,
  ModeratorAuthVerifier,
  MomentsService,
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
  momentsService: MomentsService,
  statusFilter: ModerationCaseStatus = "OPEN",
): string {
  const caseRows =
    cases.items.length === 0
      ? `<tr><td colspan="7">No ${escapeHtml(statusFilter)} moderation cases in queue.</td></tr>`
      : cases.items
          .map((item) => {
            const snapshot = momentsService.getMomentSnapshot(item.moment_id);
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

function writeJson(res: ServerResponse, statusCode: number, body: unknown): void {
  res.writeHead(statusCode, {
    "content-type": "application/json; charset=utf-8",
    "cache-control": "no-store",
  });
  res.end(JSON.stringify(body));
}

export interface AdminWebServerOptions {
  /**
   * Optional async OIDC/JWKS verifier for `/moderation*` routes (enforces MODERATOR role
   * before delegating to MomentsService). For `/admin*` routes, pass the same verifier to
   * `CloudService({ adminAuthVerifier })`.
   */
  readonly moderationAuthVerifier?: AdminAuthVerifier;
  readonly resolveMomentsAuthHeader?: (
    principal: AdminPrincipal,
    rawAuthHeader: string | undefined,
  ) => { readonly header: string | undefined; readonly cleanup?: () => void };
}

export interface OidcModeratorBridge {
  readonly moderatorAuthVerifier: ModeratorAuthVerifier;
  readonly resolveMomentsAuthHeader: (
    principal: AdminPrincipal,
  ) => { readonly header: string; readonly cleanup: () => void };
}

/**
 * Bridges verified async OIDC MODERATOR principals from `@wordway/admin-web` into
 * `@wordway/moments`'s synchronous `ModeratorAuthVerifier` using ephemeral single-request
 * nonce tokens so moderator audit logs preserve the exact OIDC subject/email.
 */
export function createOidcModeratorBridge(): OidcModeratorBridge {
  const activeTokens = new Map<string, AdminPrincipal>();
  return {
    moderatorAuthVerifier: {
      verify(authorizationHeader: string | undefined) {
        if (!authorizationHeader?.startsWith("Bearer ")) {
          return null;
        }
        const token = authorizationHeader.slice("Bearer ".length).trim();
        return activeTokens.get(token) ?? null;
      },
    },
    resolveMomentsAuthHeader(principal: AdminPrincipal) {
      const nonceToken = `oidc-mod-${randomUUID()}`;
      activeTokens.set(nonceToken, principal);
      return {
        header: `Bearer ${nonceToken}`,
        cleanup: () => {
          activeTokens.delete(nonceToken);
        },
      };
    },
  };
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
  options?: AdminWebServerOptions,
): Server {
  return createServer((req: IncomingMessage, res: ServerResponse) => {
    void (async () => {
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
        let delegatedAuth = auth;
        let cleanup: (() => void) | undefined;

        if (options?.moderationAuthVerifier) {
          if (!auth) {
            writeJson(res, 401, {
              code: "UNAUTHORIZED",
              message: "Missing Moderator SSO Bearer token.",
            });
            return;
          }
          const principal = await options.moderationAuthVerifier.verify(auth);
          if (!principal) {
            writeJson(res, 401, {
              code: "UNAUTHORIZED",
              message: "Invalid or expired Moderator SSO Bearer token.",
            });
            return;
          }
          if (principal.role !== "MODERATOR") {
            writeJson(res, 403, {
              code: "FORBIDDEN",
              message: "Moderation console requires MODERATOR role (PRD §5.4).",
            });
            return;
          }
          if (options.resolveMomentsAuthHeader) {
            const resolved = options.resolveMomentsAuthHeader(principal, auth);
            delegatedAuth = resolved.header;
            cleanup = resolved.cleanup;
          }
        }

        try {
          if (method === "GET" && url.pathname === "/moderation") {
            if (momentsService.hasDurableRepository()) {
              await momentsService.hydrateFromRepository();
            }
            const statusParam = (url.searchParams.get("status") ?? "OPEN") as ModerationCaseStatus;
            const casesResult = await momentsService.listModerationCasesAsync(delegatedAuth, {
              status: statusParam,
            });
            if (casesResult.statusCode !== 200) {
              writeJson(res, casesResult.statusCode, casesResult.body);
              return;
            }
            const auditResult = await momentsService.getModerationAuditLogAsync(delegatedAuth);
            const auditEntries =
              auditResult.statusCode === 200
                ? (auditResult.body as { readonly entries: readonly ModerationAuditEntry[] }).entries
                : [];
            const html = renderModerationDashboardHtml(
              casesResult.body as ModerationCaseListResponse,
              auditEntries,
              momentsService,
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
            const raw = await readBodyText(req);
            let payload: unknown;
            try {
              payload = JSON.parse(raw) as unknown;
            } catch {
              writeJson(res, 400, { code: "BAD_REQUEST", message: "Invalid JSON payload" });
              return;
            }
            if (momentsService.hasDurableRepository()) {
              await momentsService.hydrateFromRepository();
            }
            const result = await momentsService.submitModerationDecisionAsync(
              delegatedAuth,
              decodeURIComponent(decisionMatch[1]),
              payload,
            );
            await momentsService.flush();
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
              if (momentsService.hasDurableRepository()) {
                await momentsService.hydrateFromRepository();
              }
              const result = await momentsService.suspendAccountAsync(
                delegatedAuth,
                accountId,
                payload,
              );
              await momentsService.flush();
              writeJson(res, result.statusCode, result.body);
              return;
            }
            if (method === "DELETE") {
              if (momentsService.hasDurableRepository()) {
                await momentsService.hydrateFromRepository();
              }
              const result = await momentsService.unsuspendAccountAsync(delegatedAuth, accountId);
              await momentsService.flush();
              writeJson(res, result.statusCode, result.body);
              return;
            }
          }
        } finally {
          cleanup?.();
        }
      }

      writeJson(res, 404, { code: "BAD_REQUEST", message: "Admin route not found" });
    })();
  });
}

export {
  assertProductionAdminWebEnv,
  parseAdminWebEnv,
  startAdminWebServerFromEnv,
  type AdminWebEnvConfig,
} from "./main.js";
