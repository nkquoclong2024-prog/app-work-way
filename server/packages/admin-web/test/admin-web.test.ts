import { createHash } from "node:crypto";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { createStaticStaffBearerVerifier } from "@wordway/server-auth";
import { CloudService } from "@wordway/cloud";
import { MomentsService } from "@wordway/moments";
import {
  createAdminWebServer,
  renderAdminDashboardHtml,
  renderModerationDashboardHtml,
} from "../src/index.js";

const ADMIN_TOKEN = "internal-admin-sso-token";
const MODERATOR_TOKEN = "internal-mod-sso-token";
const CSP_WITH_STYLE_HASH =
  /^default-src 'none'; style-src 'sha256-[A-Za-z0-9+/]+={0,2}'; frame-ancestors 'none'$/;

describe("@wordway/admin-web internal Cloud Ops console (F-42)", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  async function startAdminServer(options?: {
    cloudService?: CloudService;
    momentsService?: MomentsService;
    clock?: () => Date;
  }): Promise<{ baseUrl: string; cloudService: CloudService }> {
    const cloudService =
      options?.cloudService ??
      new CloudService({
        adminAuthVerifier: createStaticStaffBearerVerifier({
          [ADMIN_TOKEN]: { subject: "ops@wordway.app", role: "ADMIN" },
          [MODERATOR_TOKEN]: { subject: "mod@wordway.app", role: "MODERATOR" },
        }),
        clock: () => new Date("2026-12-05T09:00:00Z"),
      });
    const server = createAdminWebServer(
      cloudService,
      options?.momentsService,
      options?.clock ? { clock: options.clock } : undefined,
    );
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () => new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    return { baseUrl: `http://127.0.0.1:${addr.port}`, cloudService };
  }

  it("blocks unauthenticated (401) and MODERATOR (403) requests, renders HTML ops dashboard and updates config for ADMIN", async () => {
    const { baseUrl, cloudService } = await startAdminServer();

    const unauth = await fetch(`${baseUrl}/admin`);
    expect(unauth.status).toBe(401);

    const modBlocked = await fetch(`${baseUrl}/admin`, {
      headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
    });
    expect(modBlocked.status).toBe(403);

    const okHtmlRes = await fetch(`${baseUrl}/admin`, {
      headers: { authorization: `Bearer ${ADMIN_TOKEN}` },
    });
    expect(okHtmlRes.status).toBe(200);
    expect(okHtmlRes.headers.get("content-type")).toContain("text/html");
    const html = await okHtmlRes.text();
    expect(html).toContain("Wordway Cloud Operations Console (F-42)");
    expect(html).toContain("Daily Cloud Asks: <strong>30</strong>");

    const updatedPayload = {
      ...cloudService.getCurrentRuntimeConfig().config,
      default_daily_asks: 45,
      min_app_version: "1.2.0",
    };
    const putRes = await fetch(`${baseUrl}/admin/config`, {
      method: "PUT",
      headers: {
        authorization: `Bearer ${ADMIN_TOKEN}`,
        "idempotency-key": "admin-web-update-001",
        "content-type": "application/json",
      },
      body: JSON.stringify(updatedPayload),
    });
    expect(putRes.status).toBe(200);
    expect(cloudService.getCurrentRuntimeConfig().config.default_daily_asks).toBe(45);
    expect(cloudService.getCurrentRuntimeConfig().config.min_app_version).toBe("1.2.0");
  });

  it("maps malformed URL encoding (URIError) to HTTP 400 and unexpected async errors to sanitized HTTP 500 JSON without unhandled rejections", async () => {
    const unhandled: unknown[] = [];
    const onUnhandled = (reason: unknown): void => {
      unhandled.push(reason);
    };
    process.on("unhandledRejection", onUnhandled);
    try {
      const failingCloud = new CloudService({
        adminAuthVerifier: createStaticStaffBearerVerifier({
          [ADMIN_TOKEN]: { subject: "ops@wordway.app", role: "ADMIN" },
        }),
      });
      failingCloud.getAdminMetrics = async () => {
        throw new Error("Redis ECONNRESET redis://:super-secret-password@redis.internal:6379");
      };

      const momentsService = new MomentsService({
        moderatorAuthVerifier: createStaticStaffBearerVerifier({
          [MODERATOR_TOKEN]: { subject: "mod@wordway.app", role: "MODERATOR" },
        }),
      });
      momentsService.listModerationCases = async () => {
        throw new Error("PostgreSQL failure on relation moderation_cases_secret");
      };

      const { baseUrl } = await startAdminServer({
        cloudService: failingCloud,
        momentsService,
      });

      const malformedDecisionRes = await fetch(`${baseUrl}/moderation/cases/%E0%A4%A/decision`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${MODERATOR_TOKEN}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({ decision: "DISMISS", audit_notes: "check" }),
      });
      expect(malformedDecisionRes.status).toBe(400);
      const malformedDecisionBody = (await malformedDecisionRes.json()) as {
        code: string;
        message: string;
      };
      expect(malformedDecisionBody.code).toBe("BAD_REQUEST");

      const malformedSuspendRes = await fetch(`${baseUrl}/moderation/accounts/%ZZ/suspend`, {
        method: "DELETE",
        headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
      });
      expect(malformedSuspendRes.status).toBe(400);
      const malformedSuspendBody = (await malformedSuspendRes.json()) as {
        code: string;
        message: string;
      };
      expect(malformedSuspendBody.code).toBe("BAD_REQUEST");

      const cloudErrRes = await fetch(`${baseUrl}/admin`, {
        headers: { authorization: `Bearer ${ADMIN_TOKEN}` },
      });
      expect(cloudErrRes.status).toBe(500);
      const cloudErrBody = (await cloudErrRes.json()) as { code: string; message: string };
      expect(cloudErrBody.code).toBe("INTERNAL_ERROR");
      expect(JSON.stringify(cloudErrBody)).not.toContain("super-secret-password");
      expect(JSON.stringify(cloudErrBody)).not.toContain("ECONNRESET");

      const modErrRes = await fetch(`${baseUrl}/moderation`, {
        headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
      });
      expect(modErrRes.status).toBe(500);
      const modErrBody = (await modErrRes.json()) as { code: string; message: string };
      expect(modErrBody.code).toBe("INTERNAL_ERROR");
      expect(JSON.stringify(modErrBody)).not.toContain("moderation_cases_secret");

      expect(unhandled).toEqual([]);
    } finally {
      process.off("unhandledRejection", onUnhandled);
    }
  });

  it("enforces a 256 KiB request body cap and returns 413 PAYLOAD_TOO_LARGE on oversized bodies", async () => {
    const momentsService = new MomentsService({
      moderatorAuthVerifier: createStaticStaffBearerVerifier({
        [MODERATOR_TOKEN]: { subject: "mod@wordway.app", role: "MODERATOR" },
      }),
    });
    const { baseUrl } = await startAdminServer({ momentsService });

    const oversizedJson = JSON.stringify({ pad: "x".repeat(260 * 1024) });
    expect(Buffer.byteLength(oversizedJson, "utf8")).toBeGreaterThan(256 * 1024);

    const configRes = await fetch(`${baseUrl}/admin/config`, {
      method: "PUT",
      headers: {
        authorization: `Bearer ${ADMIN_TOKEN}`,
        "content-type": "application/json",
      },
      body: oversizedJson,
    });
    expect(configRes.status).toBe(413);
    const configBody = (await configRes.json()) as { code: string; message: string };
    expect(configBody.code).toBe("PAYLOAD_TOO_LARGE");

    const decisionRes = await fetch(`${baseUrl}/moderation/cases/case-1/decision`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${MODERATOR_TOKEN}`,
        "content-type": "application/json",
      },
      body: oversizedJson,
    });
    expect(decisionRes.status).toBe(413);
    const decisionBody = (await decisionRes.json()) as { code: string; message: string };
    expect(decisionBody.code).toBe("PAYLOAD_TOO_LARGE");

    const suspendStream = new ReadableStream<Uint8Array>({
      start(controller) {
        const chunk = new TextEncoder().encode("y".repeat(64 * 1024));
        for (let i = 0; i < 6; i += 1) {
          controller.enqueue(chunk);
        }
        controller.close();
      },
    });
    const suspendRes = await fetch(`${baseUrl}/moderation/accounts/acc-1/suspend`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${MODERATOR_TOKEN}`,
        "content-type": "application/json",
      },
      body: suspendStream,
      duplex: "half",
    } as RequestInit);
    expect(suspendRes.status).toBe(413);
    const suspendBody = (await suspendRes.json()) as { code: string; message: string };
    expect(suspendBody.code).toBe("PAYLOAD_TOO_LARGE");
  });

  it("sets strict HTML security headers, escapes single quotes, adds responsive viewport and accessible table markup, and computes ICT default date windows", async () => {
    const seenRanges: Array<{ fromDate: string; toDate: string }> = [];
    const cloudService = new CloudService({
      adminAuthVerifier: createStaticStaffBearerVerifier({
        [ADMIN_TOKEN]: { subject: "ops@wordway.app", role: "ADMIN" },
      }),
      clock: () => new Date("2026-12-05T18:30:00Z"),
    });
    const origGetMetrics = cloudService.getAdminMetrics.bind(cloudService);
    cloudService.getAdminMetrics = async (auth, query) => {
      seenRanges.push({ fromDate: query.fromDate, toDate: query.toDate });
      return origGetMetrics(auth, query);
    };

    const momentsService = new MomentsService({
      moderatorAuthVerifier: createStaticStaffBearerVerifier({
        [MODERATOR_TOKEN]: { subject: "mod@wordway.app", role: "MODERATOR" },
      }),
      clock: () => new Date("2026-12-05T18:30:00Z"),
    });

    // 2026-12-05T18:30:00Z is 2026-12-06 01:30 in Asia/Ho_Chi_Minh (UTC+7)!
    const { baseUrl } = await startAdminServer({
      cloudService,
      momentsService,
      clock: () => new Date("2026-12-05T18:30:00Z"),
    });

    const adminRes = await fetch(`${baseUrl}/admin`, {
      headers: { authorization: `Bearer ${ADMIN_TOKEN}` },
    });
    expect(adminRes.status).toBe(200);
    expect(adminRes.headers.get("content-security-policy")).toMatch(CSP_WITH_STYLE_HASH);
    expect(adminRes.headers.get("x-frame-options")).toBe("DENY");
    expect(adminRes.headers.get("x-content-type-options")).toBe("nosniff");
    expect(seenRanges[0]?.toDate).toBe("2026-12-06");

    const adminHtml = await adminRes.text();
    expect(adminHtml).toContain('<meta name="viewport" content="width=device-width, initial-scale=1" />');
    expect(adminHtml).toContain("<caption>");
    expect(adminHtml).toContain('<th scope="col">Date</th>');
    expect(adminHtml).not.toMatch(/<th>/);

    const modRes = await fetch(`${baseUrl}/moderation`, {
      headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
    });
    expect(modRes.status).toBe(200);
    expect(modRes.headers.get("content-security-policy")).toMatch(CSP_WITH_STYLE_HASH);
    expect(modRes.headers.get("x-frame-options")).toBe("DENY");
    expect(modRes.headers.get("x-content-type-options")).toBe("nosniff");

    const modHtml = await modRes.text();
    expect(modHtml).toContain('<meta name="viewport" content="width=device-width, initial-scale=1" />');
    expect(modHtml).toContain("<caption>");
    expect(modHtml).toContain('<th scope="col">Case ID</th>');
    expect(modHtml).not.toMatch(/<th>/);

    // Verify single quotes are escaped as &#39; in both HTML renderers.
    const xssAdminHtml = renderAdminDashboardHtml(
      {
        ...cloudService.getCurrentRuntimeConfig(),
        config: {
          ...cloudService.getCurrentRuntimeConfig().config,
          min_app_version: "1.0.0' onclick='alert(1)",
        },
      },
      { buckets: [] },
    );
    expect(xssAdminHtml).toContain("1.0.0&#39; onclick=&#39;alert(1)");
    expect(xssAdminHtml).not.toContain("'alert(1)");

    const xssModHtml = renderModerationDashboardHtml(
      { items: [], has_more: false },
      [
        {
          audit_id: "a1",
          recorded_at_utc: "2026-12-05T18:30:00Z",
          moderator_subject: "mod's@wordway.app",
          action: "MODERATION_DECISION",
          target_id: "t1",
          detail: "l'eau",
          audit_notes: "check 'quoted' note",
        },
      ],
      new Map(),
    );
    expect(xssModHtml).toContain("mod&#39;s@wordway.app");
    expect(xssModHtml).toContain("l&#39;eau");
    expect(xssModHtml).toContain("check &#39;quoted&#39; note");
  });

  it("probes Cloud Redis and Moments DB readiness on GET /readyz (503 when either dependency is unhealthy, /healthz stays 200)", async () => {
    let cloudHealthy = true;
    let momentsHealthy = true;

    const cloudService = new CloudService({
      adminAuthVerifier: createStaticStaffBearerVerifier({
        [ADMIN_TOKEN]: { subject: "ops@wordway.app", role: "ADMIN" },
      }),
    });
    cloudService.pingStateStore = async () => cloudHealthy;

    const momentsService = new MomentsService({
      moderatorAuthVerifier: createStaticStaffBearerVerifier({
        [MODERATOR_TOKEN]: { subject: "mod@wordway.app", role: "MODERATOR" },
      }),
    });
    momentsService.pingRepository = async () => momentsHealthy;

    const { baseUrl } = await startAdminServer({ cloudService, momentsService });

    // Both healthy -> 200 ready
    const readyOk = await fetch(`${baseUrl}/readyz`);
    expect(readyOk.status).toBe(200);
    expect(await readyOk.json()).toMatchObject({
      status: "ready",
      service: "wordway-admin-web",
      checks: { cloud_redis: true, moments_db: true },
    });

    // Cloud Redis down -> /readyz 503, /healthz still 200
    cloudHealthy = false;
    const cloudDown = await fetch(`${baseUrl}/readyz`);
    expect(cloudDown.status).toBe(503);
    expect(await cloudDown.json()).toMatchObject({
      status: "not_ready",
      checks: { cloud_redis: false, moments_db: true },
    });
    expect((await fetch(`${baseUrl}/healthz`)).status).toBe(200);

    // Moments DB down -> /readyz 503
    cloudHealthy = true;
    momentsHealthy = false;
    const momentsDown = await fetch(`${baseUrl}/readyz`);
    expect(momentsDown.status).toBe(503);
    expect(await momentsDown.json()).toMatchObject({
      status: "not_ready",
      checks: { cloud_redis: true, moments_db: false },
    });

    // Moments DB throws -> /readyz 503 (never 500)
    momentsService.pingRepository = async () => {
      throw new Error("PG connection lost");
    };
    const momentsThrow = await fetch(`${baseUrl}/readyz`);
    expect(momentsThrow.status).toBe(503);
    expect(await momentsThrow.json()).toMatchObject({
      status: "not_ready",
      checks: { cloud_redis: true, moments_db: false },
    });
  });

  it("pins the inline stylesheet to its CSP sha256 hash and keeps a skip link, labelled scroll regions, and no inline event handlers", async () => {
    const { baseUrl } = await startAdminServer();
    const res = await fetch(`${baseUrl}/admin`, {
      headers: { authorization: `Bearer ${ADMIN_TOKEN}` },
    });
    const csp = res.headers.get("content-security-policy") ?? "";
    const html = await res.text();
    const styleMatch = /<style>([\s\S]*?)<\/style>/.exec(html);
    expect(styleMatch?.[1]).toBeTruthy();
    const hash = createHash("sha256")
      .update(styleMatch?.[1] ?? "", "utf8")
      .digest("base64");
    expect(csp).toContain(`style-src 'sha256-${hash}'`);
    expect(html).toContain('<a class="skip" href="#main">');
    expect(html).toContain('<main id="main">');
    expect(html).toContain('role="region" aria-labelledby="metrics-heading" tabindex="0"');
    expect(html).not.toMatch(/\son[a-z]+=/i);
    expect(html).not.toContain("style=");
  });

  it("shows empty states for no model packs / metrics and never prints NaN for non-finite numbers", () => {
    const cloudService = new CloudService();
    const base = cloudService.getCurrentRuntimeConfig();
    const html = renderAdminDashboardHtml(
      { ...base, config: { ...base.config, model_packs: [] } },
      {
        buckets: [
          {
            date: "2026-12-05",
            endpoint: "/asks",
            model_version: "m",
            app_version: null,
            total_requests: Number.NaN,
            error_rate: Number.NaN,
            p50_latency_ms: 1,
            p90_latency_ms: 2,
            estimated_cost_per_request_usd: Number.POSITIVE_INFINITY,
          },
        ],
      },
    );
    expect(html).toContain("No model pack manifests configured.");
    expect(html).not.toContain("NaN");
    expect(html).not.toContain("Infinity");
    const empty = renderAdminDashboardHtml(
      { ...base, config: { ...base.config, model_packs: [] } },
      { buckets: [] },
    );
    expect(empty).toContain("No anonymous operational metrics recorded for selected range.");
  });

  it("does not claim the moderator audit log is empty when it failed to load, and marks snapshot languages and queue paging", () => {
    const html = renderModerationDashboardHtml(
      {
        items: [
          {
            case_id: "c<1>",
            moment_id: "m1",
            sender_account_id: "s1",
            status: "OPEN",
            report_count: 2,
            decision: null,
            public_reason: null,
            created_at_utc: "2026-12-05T00:00:00Z",
            resolved_at_utc: null,
          },
        ],
        has_more: true,
        next_cursor: "MjU",
      },
      [],
      new Map([
        [
          "m1",
          {
            moment_id: "m1",
            sender_account_id: "s1",
            sender_display_name: "Người học",
            visibility: "PUBLIC",
            term: "cup",
            sense: "cái cốc <b>",
            part_of_speech: "noun",
            phonetic: "/kʌp/",
            topic: "Dining",
            difficulty: "A1",
            target_language: "en",
            native_language: "vi",
            photo_url: "https://cdn.example/x.webp",
            moderation_status: "PENDING",
            rejection_reason: null,
            is_official_seed: false,
            created_at_utc: "2026-12-05T00:00:00Z",
            expires_at_utc: null,
          },
        ],
      ]),
      "OPEN",
      { auditLogError: "HTTP 503" },
    );
    expect(html).toContain("Moderator audit log could not be loaded: HTTP 503");
    expect(html).toContain("Audit log unavailable.");
    expect(html).not.toContain("No moderator audit actions recorded yet.");
    expect(html).toContain('<span lang="en">cup</span>');
    expect(html).toContain('<span lang="vi">cái cốc &lt;b&gt;</span>');
    expect(html).toContain("c&lt;1&gt;");
    expect(html).toContain('href="?status=OPEN&amp;cursor=MjU"');
    expect(html).toContain('aria-current="page">OPEN</a>');
  });

  it("forwards the moderation queue cursor so queues longer than one page stay reachable", async () => {
    const momentsService = new MomentsService({
      moderatorAuthVerifier: createStaticStaffBearerVerifier({
        [MODERATOR_TOKEN]: { subject: "mod@wordway.app", role: "MODERATOR" },
      }),
    });
    const seenCursors: Array<string | null | undefined> = [];
    const origList = momentsService.listModerationCases.bind(momentsService);
    momentsService.listModerationCases = async (auth, params) => {
      seenCursors.push(params?.cursor);
      return origList(auth, params);
    };
    const { baseUrl } = await startAdminServer({ momentsService });
    const res = await fetch(`${baseUrl}/moderation?status=OPEN&cursor=MjU`, {
      headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
    });
    expect(res.status).toBe(200);
    expect(seenCursors).toEqual(["MjU"]);
  });
});
