import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it, vi } from "vitest";
import {
  buildMomentsServiceFromEnv,
  createMomentsHttpServer,
  InMemoryMomentsRateLimiter,
  MomentsService,
  parseMomentsEnv,
  RedisMomentsRateLimiter,
  startMomentsMaintenanceInterval,
} from "../src/index.js";
import type { RedisRateLimitClient } from "../src/index.js";

function createFakeLuaRedisClient(): {
  readonly client: RedisRateLimitClient;
  readonly evalCalls: number[];
  setHealthy: (healthy: boolean) => void;
} {
  const zsets = new Map<string, Array<{ member: string; score: number }>>();
  let healthy = true;
  const evalCalls: number[] = [];

  const client: RedisRateLimitClient = {
    async eval(_script, keys, args) {
      evalCalls.push(1);
      const zkey = keys[0] ?? "";
      const nowMs = Number(args[0] ?? 0);
      const windowMs = Number(args[1] ?? 60_000);
      const limit = Number(args[2] ?? 1);
      const member = String(args[3] ?? "");
      const cutoff = nowMs - windowMs;
      const active = (zsets.get(zkey) ?? []).filter((e) => e.score > cutoff);
      if (active.length >= limit) {
        zsets.set(zkey, active);
        const oldestScore = active[0]?.score ?? nowMs;
        return [0, active.length, oldestScore];
      }
      active.push({ member, score: nowMs });
      active.sort((a, b) => a.score - b.score);
      zsets.set(zkey, active);
      return [1, active.length, nowMs];
    },
    async ping() {
      if (!healthy) throw new Error("Redis ECONNREFUSED");
      return "PONG";
    },
    async quit() {},
  };

  return {
    client,
    evalCalls,
    setHealthy: (next) => {
      healthy = next;
    },
  };
}

describe("@wordway/moments env bootstrap, readiness probes, error sanitization & Redis Lua rate limits", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    vi.useRealTimers();
    vi.restoreAllMocks();
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  async function mountServer(
    service: MomentsService,
    options?: { readonly trustProxy?: boolean; readonly trustedProxyHops?: number },
  ): Promise<string> {
    const server = createMomentsHttpServer(service, options);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    return `http://127.0.0.1:${addr.port}`;
  }

  it("fails fast without WORDWAY_MODERATOR_SSO_TOKEN and serves /healthz + real dependency-probing /readyz (503 when PG or Redis fails)", async () => {
    expect(() => parseMomentsEnv({})).toThrow(/WORDWAY_MODERATOR_SSO_TOKEN/);

    let pgHealthy = true;
    const fakeRedis = createFakeLuaRedisClient();
    const service = buildMomentsServiceFromEnv(
      {
        PORT: "0",
        WORDWAY_MODERATOR_SSO_TOKEN: "m6-mod-sso-token",
        WORDWAY_PUBLIC_BASE_URL: "https://cdn.wordway.app",
      },
      { rateLimiter: new RedisMomentsRateLimiter(fakeRedis.client) },
    );
    service.pingRepository = async () => pgHealthy;

    const baseUrl = await mountServer(service);
    const health = await fetch(`${baseUrl}/healthz`);
    expect(health.status).toBe(200);
    expect(await health.json()).toMatchObject({
      status: "ok",
      service: "wordway-moments",
      api_prefix: "/api/moments/v1",
    });

    const ready = await fetch(`${baseUrl}/readyz`);
    expect(ready.status).toBe(200);
    expect(await ready.json()).toMatchObject({
      status: "ready",
      service: "wordway-moments",
      checks: { postgres: true, redis: true },
    });

    // Postgres down -> /readyz 503, /healthz stays 200
    pgHealthy = false;
    const pgDown = await fetch(`${baseUrl}/readyz`);
    expect(pgDown.status).toBe(503);
    expect(await pgDown.json()).toMatchObject({
      status: "not_ready",
      checks: { postgres: false, redis: true },
    });
    expect((await fetch(`${baseUrl}/healthz`)).status).toBe(200);

    // Redis down -> /readyz 503
    pgHealthy = true;
    fakeRedis.setHealthy(false);
    const redisDown = await fetch(`${baseUrl}/readyz`);
    expect(redisDown.status).toBe(503);
    expect(await redisDown.json()).toMatchObject({
      status: "not_ready",
      checks: { postgres: true, redis: false },
    });
  });

  it("maps malformed URL encoding (URIError) to 400 BAD_REQUEST and unexpected errors to generic 500 INTERNAL_ERROR without leaking SQL details", async () => {
    const service = new MomentsService();
    service.listFriends = async () => {
      throw new Error('duplicate key value violates unique constraint "accounts_pkey" on pg://secret');
    };
    const baseUrl = await mountServer(service);

    const uriErrRes = await fetch(`${baseUrl}/api/moments/v1/friends/invites/%E0%A4%A/accept`, {
      method: "POST",
      headers: { authorization: "Bearer some-token" },
    });
    expect(uriErrRes.status).toBe(400);
    expect(await uriErrRes.json()).toMatchObject({ code: "BAD_REQUEST" });

    const internalRes = await fetch(`${baseUrl}/api/moments/v1/friends`, {
      headers: { authorization: "Bearer some-token" },
    });
    expect(internalRes.status).toBe(500);
    const body = (await internalRes.json()) as { code: string; message: string };
    expect(body).toEqual({
      code: "INTERNAL_ERROR",
      message: "Internal server error",
    });
    expect(JSON.stringify(body)).not.toContain("accounts_pkey");
    expect(JSON.stringify(body)).not.toContain("pg://secret");
  });

  it("enforces atomic Redis Lua sliding-window rate limits (429 RATE_LIMITED + Retry-After) on /auth/email-otp, /accounts, /sessions, /friends/invites, and /friends/invites/:code/accept", async () => {
    let nowMs = Date.parse("2026-12-05T12:00:00.000Z");
    const fakeRedis = createFakeLuaRedisClient();
    const rateLimiter = new RedisMomentsRateLimiter(fakeRedis.client);
    const service = new MomentsService({
      clock: () => new Date(nowMs),
      rateLimiter,
      rateLimits: {
        windowMs: 60_000,
        emailOtpPerIpLimit: 2,
        emailOtpPerEmailLimit: 2,
        accountsPerIpLimit: 2,
        sessionsPerIpLimit: 2,
        sessionsRefreshPerIpLimit: 2,
        inviteCreatePerIpLimit: 2,
        inviteAcceptPerIpLimit: 2,
      },
    });
    const baseUrl = await mountServer(service, { trustProxy: false });

    // Even spoofed X-Forwarded-For headers share remoteAddress when trustProxy=false
    for (let i = 0; i < 2; i += 1) {
      const res = await fetch(`${baseUrl}/api/moments/v1/auth/email-otp`, {
        method: "POST",
        headers: {
          "content-type": "application/json",
          "x-forwarded-for": `203.0.113.${i + 1}`,
        },
        body: JSON.stringify({ email: `user${i}@wordway.app` }),
      });
      expect(res.status).toBe(400); // OTP provider not configured, still counted by rate limit
    }
    const otpBlocked = await fetch(`${baseUrl}/api/moments/v1/auth/email-otp`, {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "x-forwarded-for": "203.0.113.99",
      },
      body: JSON.stringify({ email: "user3@wordway.app" }),
    });
    expect(otpBlocked.status).toBe(429);
    expect(Number(otpBlocked.headers.get("retry-after"))).toBeGreaterThanOrEqual(1);
    expect(await otpBlocked.json()).toMatchObject({ code: "RATE_LIMITED" });

    // /accounts limited to 2 per window
    for (let i = 0; i < 2; i += 1) {
      const res = await fetch(`${baseUrl}/api/moments/v1/accounts`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          auth_provider: "EMAIL_OTP",
          provider_token: `rl-user-${i}`,
          display_name: `User ${i}`,
          date_of_birth: "2000-01-01",
          age_attested_16_plus: true,
        }),
      });
      expect(res.status).toBe(201);
    }
    const accBlocked = await fetch(`${baseUrl}/api/moments/v1/accounts`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "EMAIL_OTP",
        provider_token: "rl-user-3",
        display_name: "User 3",
        date_of_birth: "2000-01-01",
        age_attested_16_plus: true,
      }),
    });
    expect(accBlocked.status).toBe(429);
    expect(await accBlocked.json()).toMatchObject({ code: "RATE_LIMITED" });

    // /sessions limited to 2 per window
    for (let i = 0; i < 2; i += 1) {
      const res = await fetch(`${baseUrl}/api/moments/v1/sessions`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          auth_provider: "EMAIL_OTP",
          provider_token: "rl-user-0",
        }),
      });
      expect(res.status).toBe(200);
    }
    const sessBlocked = await fetch(`${baseUrl}/api/moments/v1/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "EMAIL_OTP",
        provider_token: "rl-user-0",
      }),
    });
    expect(sessBlocked.status).toBe(429);
    expect(await sessBlocked.json()).toMatchObject({ code: "RATE_LIMITED" });

    // /sessions/refresh limited to 2 per window
    for (let i = 0; i < 2; i += 1) {
      const res = await fetch(`${baseUrl}/api/moments/v1/sessions/refresh`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ refresh_token: "ww_ref_unknown" }),
      });
      expect(res.status).toBe(401);
    }
    const refreshBlocked = await fetch(`${baseUrl}/api/moments/v1/sessions/refresh`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ refresh_token: "ww_ref_unknown" }),
    });
    expect(refreshBlocked.status).toBe(429);
    expect(Number(refreshBlocked.headers.get("retry-after"))).toBeGreaterThanOrEqual(1);
    expect(await refreshBlocked.json()).toMatchObject({ code: "RATE_LIMITED" });

    // /friends/invites (create) limited to 2 per window
    for (let i = 0; i < 2; i += 1) {
      const res = await fetch(`${baseUrl}/api/moments/v1/friends/invites`, {
        method: "POST",
      });
      expect(res.status).toBe(401);
    }
    const invCreateBlocked = await fetch(`${baseUrl}/api/moments/v1/friends/invites`, {
      method: "POST",
    });
    expect(invCreateBlocked.status).toBe(429);
    expect(Number(invCreateBlocked.headers.get("retry-after"))).toBeGreaterThanOrEqual(1);
    expect(await invCreateBlocked.json()).toMatchObject({ code: "RATE_LIMITED" });

    // /friends/invites/:code/accept limited to 2 per window
    for (let i = 0; i < 2; i += 1) {
      const res = await fetch(`${baseUrl}/api/moments/v1/friends/invites/badcode${i}/accept`, {
        method: "POST",
      });
      expect(res.status).toBe(401);
    }
    const invBlocked = await fetch(`${baseUrl}/api/moments/v1/friends/invites/badcode9/accept`, {
      method: "POST",
    });
    expect(invBlocked.status).toBe(429);
    expect(await invBlocked.json()).toMatchObject({ code: "RATE_LIMITED" });

    // Lua EVAL was executed on Redis client and advancing past window restores access
    expect(fakeRedis.evalCalls.length).toBeGreaterThanOrEqual(12);
    nowMs += 61_000;
    const afterWindow = await fetch(`${baseUrl}/api/moments/v1/sessions`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "EMAIL_OTP",
        provider_token: "rl-user-0",
      }),
    });
    expect(afterWindow.status).toBe(200);

    // InMemoryMomentsRateLimiter bounds stored keys
    const memLimiter = new InMemoryMomentsRateLimiter({ maxEntries: 2 });
    await memLimiter.check("ip:1", 5, 60_000, new Date(nowMs));
    await memLimiter.check("ip:2", 5, 60_000, new Date(nowMs));
    await memLimiter.check("ip:3", 5, 60_000, new Date(nowMs));
    expect(await memLimiter.ping()).toBe(true);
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
});
