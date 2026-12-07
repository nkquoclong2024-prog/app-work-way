import { createServer } from "node:http";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it, vi } from "vitest";
import {
  buildMomentsServiceFromEnv,
  createMomentsHttpServer,
  parseMomentsEnv,
  startMomentsMaintenanceInterval,
  startMomentsServerFromEnv,
} from "../src/index.js";

describe("@wordway/moments M6 env bootstrap & health readiness probes", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    vi.useRealTimers();
    vi.restoreAllMocks();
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

  it("catches purgeInactivePublicMoments and drainMediaHardDeleteQueue errors inside maintenance interval with sanitized logging and zero unhandled rejections", async () => {
    vi.useFakeTimers();
    const unhandled: unknown[] = [];
    const onUnhandled = (reason: unknown): void => {
      unhandled.push(reason);
    };
    const loggedLines: string[] = [];
    vi.spyOn(process.stderr, "write").mockImplementation((chunk: string | Uint8Array): boolean => {
      loggedLines.push(typeof chunk === "string" ? chunk : Buffer.from(chunk).toString("utf8"));
      return true;
    });
    process.on("unhandledRejection", onUnhandled);

    let purgeCalls = 0;
    let drainCalls = 0;
    const timer = startMomentsMaintenanceInterval({
      purgeInactivePublicMoments: async () => {
        purgeCalls += 1;
        throw new Error("PG ECONNRESET postgresql://wordway:super-secret-pg@db.internal:5432/moments");
      },
      drainMediaHardDeleteQueue: async () => {
        drainCalls += 1;
        throw new Error("S3 error with r2-secret-key-leak");
      },
    });

    try {
      await vi.advanceTimersByTimeAsync(15 * 60 * 1000);
      expect(purgeCalls).toBe(1);
      expect(drainCalls).toBe(1);
      expect(unhandled).toEqual([]);
      const combinedLog = loggedLines.join("");
      expect(combinedLog).toContain("purgeInactivePublicMoments");
      expect(combinedLog).toContain("drainMediaHardDeleteQueue");
      expect(combinedLog).not.toContain("super-secret-pg");
      expect(combinedLog).not.toContain("r2-secret-key-leak");
    } finally {
      clearInterval(timer);
      process.off("unhandledRejection", onUnhandled);
    }
  });

  it("startMomentsServerFromEnv awaits listening and rejects immediately on bind failure (EADDRINUSE)", async () => {
    const devEnv: NodeJS.ProcessEnv = {
      NODE_ENV: "development",
      HOST: "127.0.0.1",
      PORT: "0",
      WORDWAY_MODERATOR_SSO_TOKEN: "test-mod-token",
    };

    const started = await startMomentsServerFromEnv(devEnv);
    try {
      expect(started.listening).toBe(true);
      const addr = started.address() as AddressInfo | null;
      expect(addr).not.toBeNull();
      expect(addr?.port).toBeGreaterThan(0);
    } finally {
      await new Promise<void>((resolve, reject) =>
        started.close((err) => (err ? reject(err) : resolve())),
      );
    }

    const blocker = createServer();
    await new Promise<void>((resolve) => blocker.listen(0, "127.0.0.1", resolve));
    const occupiedPort = (blocker.address() as AddressInfo).port;
    try {
      await expect(
        startMomentsServerFromEnv({ ...devEnv, PORT: String(occupiedPort) }),
      ).rejects.toMatchObject({ code: "EADDRINUSE" });
    } finally {
      await new Promise<void>((resolve, reject) =>
        blocker.close((err) => (err ? reject(err) : resolve())),
      );
    }
  });
});
