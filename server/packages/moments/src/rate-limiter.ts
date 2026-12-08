import { randomUUID } from "node:crypto";
import { Redis } from "ioredis";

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

export interface InMemoryRateLimiterOptions {
  readonly maxEntries?: number;
}

const DEFAULT_MAX_ENTRIES = 10_000;

export class InMemoryMomentsRateLimiter implements MomentsRateLimiter {
  private readonly windows = new Map<string, number[]>();
  private readonly maxEntries: number;

  constructor(options: InMemoryRateLimiterOptions = {}) {
    this.maxEntries = Math.max(1, options.maxEntries ?? DEFAULT_MAX_ENTRIES);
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
      this.setBounded(key, existing);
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
    this.setBounded(key, existing);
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

  private setBounded(key: string, timestamps: number[]): void {
    if (this.windows.has(key)) {
      this.windows.delete(key);
    } else if (this.windows.size >= this.maxEntries) {
      const oldestKey = this.windows.keys().next().value;
      if (oldestKey !== undefined) {
        this.windows.delete(oldestKey);
      }
    }
    this.windows.set(key, timestamps);
  }
}

export interface RedisRateLimiterOptions {
  readonly keyPrefix?: string;
}

const REDIS_SLIDING_RATE_LIMIT_LUA = `
local zkey = KEYS[1]
local nowMs = tonumber(ARGV[1])
local windowMs = tonumber(ARGV[2])
local limit = tonumber(ARGV[3])
local member = ARGV[4]
local cutoff = nowMs - windowMs
redis.call('ZREMRANGEBYSCORE', zkey, '-inf', cutoff)
local count = redis.call('ZCARD', zkey)
if count >= limit then
  local oldest = redis.call('ZRANGE', zkey, 0, 0, 'WITHSCORES')
  local oldestScore = nowMs
  if oldest and oldest[2] then
    oldestScore = tonumber(oldest[2]) or nowMs
  end
  redis.call('PEXPIRE', zkey, windowMs)
  return { 0, count, oldestScore }
end
redis.call('ZADD', zkey, nowMs, member)
redis.call('PEXPIRE', zkey, windowMs)
return { 1, count + 1, nowMs }
`;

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
