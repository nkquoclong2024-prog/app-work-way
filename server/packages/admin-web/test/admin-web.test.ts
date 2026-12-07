import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { createStaticStaffBearerVerifier } from "@wordway/server-auth";
import { CloudService } from "@wordway/cloud";
import { createAdminWebServer } from "../src/index.js";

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

  async function startAdminServer(): Promise<{ baseUrl: string; cloudService: CloudService }> {
    const cloudService = new CloudService({
      adminAuthVerifier: createStaticStaffBearerVerifier({
        [ADMIN_TOKEN]: { subject: "ops@wordway.app", role: "ADMIN" },
        [MODERATOR_TOKEN]: { subject: "mod@wordway.app", role: "MODERATOR" },
      }),
      clock: () => new Date("2026-12-05T09:00:00Z"),
    });
    const server = createAdminWebServer(cloudService);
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
});
