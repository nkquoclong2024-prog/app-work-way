import { randomUUID } from "node:crypto";
import { Redis } from "ioredis";
import {
  REDIS_SLIDING_RATE_LIMIT_LUA,
  resolveMaxEntries,
  setBoundedEntry,
} from "@wordway/server-auth";

export interface MomentsRateLimitResult {
  readonly allowed: boolean;
  readonly limit: number;
  readonly remaining: number;
  readonly retryAfterSeconds: number;
}

export interface MomentsRateLimiter {
  check(
    key: string,
    limit: number,
    windowMs: number,
    now: Date,
  ): Promise<MomentsRateLimitResult>;
  ping(): Promise<boolean>;
  close(): Promise<void>;
}

export interface RedisRateLimitClient {
  eval(
    script: string,
    keys: readonly string[],
    args: readonly string[],
  ): Promise<unknown>;
  ping(): Promise<string>;
  quit(): Promise<void>;
}

export interface RedisNonceReplayClient {
  exists(key: string): Promise<boolean>;
  setNxPx(key: string, value: string, ttlMs: number): Promise<boolean>;
  quit(): Promise<void>;
}

export function createIoRedisRateLimitClient(redisOrUrl: Redis | string): RedisRateLimitClient {
  const client =
    typeof redisOrUrl === "string"
      ? new Redis(redisOrUrl, { lazyConnect: true, maxRetriesPerRequest: 2 })
      : redisOrUrl;

  return {
    eval(
      script: string,
      keys: readonly string[],
      args: readonly string[],
    ): Promise<unknown> {
      return client.eval(script, keys.length, ...keys, ...args);
    },
    ping(): Promise<string> {
      return client.ping();
    },
    async quit(): Promise<void> {
      if (client.status !== "end") {
        await client.quit();
      }
    },
  };
}

export function createIoRedisNonceReplayClient(
  redisOrUrl: Redis | string,
): RedisNonceReplayClient {
  const client =
    typeof redisOrUrl === "string"
      ? new Redis(redisOrUrl, { lazyConnect: true, maxRetriesPerRequest: 2 })
      : redisOrUrl;

  return {
    async exists(key: string): Promise<boolean> {
      return (await client.exists(key)) > 0;
    },
    async setNxPx(key: string, value: string, ttlMs: number): Promise<boolean> {
      const result = await client.set(key, value, "PX", Math.max(1, Math.trunc(ttlMs)), "NX");
      return result === "OK";
    },
    async quit(): Promise<void> {
      if (client.status !== "end") {
        await client.quit();
      }
    },
  };
}

export interface InMemoryRateLimiterOptions {
  readonly maxEntries?: number;
}

export class InMemoryMomentsRateLimiter implements MomentsRateLimiter {
  private readonly windows = new Map<string, number[]>();
  private readonly maxEntries: number;

  constructor(options: InMemoryRateLimiterOptions = {}) {
    this.maxEntries = resolveMaxEntries(options.maxEntries);
  }

  async check(
    key: string,
    limit: number,
    windowMs: number,
    now: Date,
  ): Promise<MomentsRateLimitResult> {
    const nowMs = now.getTime();
    const cutoff = nowMs - windowMs;
    const existing = (this.windows.get(key) ?? []).filter((ts) => ts > cutoff);

    if (existing.length >= limit) {
      setBoundedEntry(this.windows, key, existing, this.maxEntries);
      const oldest = existing[0] ?? nowMs;
      const retryAfterSeconds = Math.max(1, Math.ceil((oldest + windowMs - nowMs) / 1000));
      return {
        allowed: false,
        limit,
        remaining: 0,
        retryAfterSeconds,
      };
    }

    existing.push(nowMs);
    setBoundedEntry(this.windows, key, existing, this.maxEntries);
    return {
      allowed: true,
      limit,
      remaining: Math.max(0, limit - existing.length),
      retryAfterSeconds: 0,
    };
  }

  async ping(): Promise<boolean> {
    return true;
  }

  async close(): Promise<void> {
    this.windows.clear();
  }
}

export interface RedisRateLimiterOptions {
  readonly keyPrefix?: string;
}

export class RedisMomentsRateLimiter implements MomentsRateLimiter {
  private readonly client: RedisRateLimitClient;
  private readonly keyPrefix: string;
  private seq = 0;

  constructor(client: RedisRateLimitClient, options: RedisRateLimiterOptions = {}) {
    this.client = client;
    this.keyPrefix = options.keyPrefix ?? "wordway:moments:ratelimit:";
  }

  async check(
    key: string,
    limit: number,
    windowMs: number,
    now: Date,
  ): Promise<MomentsRateLimitResult> {
    const nowMs = now.getTime();
    this.seq += 1;
    const member = `${nowMs}:${this.seq}:${randomUUID()}`;
    const zkey = `${this.keyPrefix}${key}`;
    const raw = (await this.client.eval(
      REDIS_SLIDING_RATE_LIMIT_LUA,
      [zkey],
      [String(nowMs), String(windowMs), String(limit), member],
    )) as readonly (number | string)[];

    const allowed = Number(raw[0] ?? 0) === 1;
    const count = Math.max(0, Number(raw[1] ?? 0));
    const oldestScore = Number(raw[2] ?? nowMs);

    if (!allowed) {
      const retryAfterSeconds = Math.max(1, Math.ceil((oldestScore + windowMs - nowMs) / 1000));
      return {
        allowed: false,
        limit,
        remaining: 0,
        retryAfterSeconds,
      };
    }

    return {
      allowed: true,
      limit,
      remaining: Math.max(0, limit - count),
      retryAfterSeconds: 0,
    };
  }

  async ping(): Promise<boolean> {
    try {
      const pong = await this.client.ping();
      return pong.toUpperCase() === "PONG";
    } catch {
      return false;
    }
  }

  async close(): Promise<void> {
    await this.client.quit();
  }
}
