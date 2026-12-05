import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import {
  buildMomentsServiceFromEnv,
  createMomentsHttpServer,
  parseMomentsEnv,
} from "../src/index.js";

describe("@wordway/moments M6 env bootstrap & health readiness probes", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  it("fails fast without WORDWAY_MODERATOR_SSO_TOKEN and serves /healthz + /readyz cleanly", async () => {
    expect(() => parseMomentsEnv({})).toThrow(/WORDWAY_MODERATOR_SSO_TOKEN/);

    const service = buildMomentsServiceFromEnv({
      PORT: "0",
      WORDWAY_MODERATOR_SSO_TOKEN: "m6-mod-sso-token",
      WORDWAY_PUBLIC_BASE_URL: "https://cdn.wordway.app",
    });
    const server = createMomentsHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });

    const baseUrl = `http://127.0.0.1:${addr.port}`;
    const health = await fetch(`${baseUrl}/healthz`);
    expect(health.status).toBe(200);
    expect(await health.json()).toMatchObject({
      status: "ok",
      service: "wordway-moments",
      api_prefix: "/api/moments/v1",
    });

    const ready = await fetch(`${baseUrl}/readyz`);
    expect(ready.status).toBe(200);
    expect(await ready.json()).toMatchObject({ status: "ready", service: "wordway-moments" });
  });
});
