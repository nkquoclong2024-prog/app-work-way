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
    expect(adminRes.headers.get("content-security-policy")).toBe(
      "default-src 'none'; frame-ancestors 'none'",
    );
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
    expect(modRes.headers.get("content-security-policy")).toBe(
      "default-src 'none'; frame-ancestors 'none'",
    );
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
    }) as MomentsService & { pingRepository?: () => Promise<boolean> };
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
});
