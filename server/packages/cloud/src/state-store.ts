import { randomUUID } from "node:crypto";
import { Redis } from "ioredis";
import type { PronunciationAssessmentContract } from "@wordway/contracts";
import type {
  AdminRuntimeConfig,
  AdminRuntimeConfigResponse,
  CloudAskJobResult,
  DailyQuotaStatus,
} from "./types.js";

export interface QuotaConsumeResult {
  readonly allowed: boolean;
  readonly status: DailyQuotaStatus;
  readonly retryAfterSeconds: number;
}

export interface RateLimitResult {
  readonly allowed: boolean;
  readonly limit: number;
  readonly remaining: number;
  readonly retryAfterSeconds: number;
}

/**
 * Durable/shared state boundary for @wordway/cloud quotas, sliding-window rate limits,
 * Idempotency-Key caches, and runtime configuration overrides (ADR-0003).
 */
export interface CloudStateStore {
  getDailyQuotaStatus(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
  ): Promise<DailyQuotaStatus>;
  consumeDailyAskQuota(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
  ): Promise<QuotaConsumeResult>;
  refundDailyAskQuota(deviceId: string, now: Date): Promise<void>;
  consumeDailyPamQuota(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
  ): Promise<QuotaConsumeResult>;
  refundDailyPamQuota(deviceId: string, now: Date): Promise<void>;
  checkRateLimit(
    key: string,
    limit: number,
    windowMs: number,
    now: Date,
  ): Promise<RateLimitResult>;
  getIdempotentAsk(key: string, now: Date): Promise<CloudAskJobResult | null>;
  setIdempotentAsk(
    key: string,
    value: CloudAskJobResult,
    ttlSeconds: number,
    now: Date,
  ): Promise<void>;
  getIdempotentPam(key: string, now: Date): Promise<PronunciationAssessmentContract | null>;
  setIdempotentPam(
    key: string,
    value: PronunciationAssessmentContract,
    ttlSeconds: number,
    now: Date,
  ): Promise<void>;
  getRuntimeConfig(): Promise<AdminRuntimeConfigResponse | null>;
  setRuntimeConfig(value: AdminRuntimeConfigResponse): Promise<void>;
  ping(): Promise<boolean>;
  close(): Promise<void>;
}

/**
 * Minimal Redis wire-command interface satisfied by both production ioredis clients
 * and deterministic in-memory Redis test fakes.
 */
export interface RedisCommandClient {
  get(key: string): Promise<string | null>;
  set(
    key: string,
    value: string,
    options?: { readonly exSeconds?: number; readonly nx?: boolean },
  ): Promise<"OK" | null>;
  del(key: string): Promise<number>;
  incr(key: string): Promise<number>;
  decr(key: string): Promise<number>;
  expire(key: string, seconds: number): Promise<number>;
  pexpire(key: string, milliseconds: number): Promise<number>;
  zadd(key: string, score: number, member: string): Promise<number>;
  zrem(key: string, member: string): Promise<number>;
  zremrangebyscore(key: string, min: number | "-inf", max: number): Promise<number>;
  zcard(key: string): Promise<number>;
  zrangeWithScores(
    key: string,
    start: number,
    stop: number,
  ): Promise<readonly { readonly member: string; readonly score: number }[]>;
  eval?(
    script: string,
    keys: readonly string[],
    args: readonly string[],
  ): Promise<unknown>;
  ping(): Promise<string>;
  quit(): Promise<void>;
}

export function createIoRedisCommandClient(redisOrUrl: Redis | string): RedisCommandClient {
  const client =
    typeof redisOrUrl === "string"
      ? new Redis(redisOrUrl, { lazyConnect: true, maxRetriesPerRequest: 2 })
      : redisOrUrl;

  return {
    get(key: string): Promise<string | null> {
      return client.get(key);
    },
    async set(
      key: string,
      value: string,
      options?: { readonly exSeconds?: number; readonly nx?: boolean },
    ): Promise<"OK" | null> {
      const ex = options?.exSeconds;
      const nx = options?.nx;
      if (ex !== undefined && nx) {
        return client.set(key, value, "EX", ex, "NX");
      }
      if (ex !== undefined) {
        return client.set(key, value, "EX", ex);
      }
      if (nx) {
        return client.set(key, value, "NX");
      }
      return client.set(key, value);
    },
    del(key: string): Promise<number> {
      return client.del(key);
    },
    incr(key: string): Promise<number> {
      return client.incr(key);
    },
    decr(key: string): Promise<number> {
      return client.decr(key);
    },
    expire(key: string, seconds: number): Promise<number> {
      return client.expire(key, seconds);
    },
    pexpire(key: string, milliseconds: number): Promise<number> {
      return client.pexpire(key, milliseconds);
    },
    zadd(key: string, score: number, member: string): Promise<number> {
      return client.zadd(key, score, member);
    },
    zrem(key: string, member: string): Promise<number> {
      return client.zrem(key, member);
    },
    zremrangebyscore(key: string, min: number | "-inf", max: number): Promise<number> {
      return client.zremrangebyscore(key, min, max);
    },
    zcard(key: string): Promise<number> {
      return client.zcard(key);
    },
    async zrangeWithScores(
      key: string,
      start: number,
      stop: number,
    ): Promise<readonly { readonly member: string; readonly score: number }[]> {
      const raw = await client.zrange(key, start, stop, "WITHSCORES");
      const items: Array<{ readonly member: string; readonly score: number }> = [];
      for (let i = 0; i + 1 < raw.length; i += 2) {
        const member = raw[i];
        const scoreStr = raw[i + 1];
        if (member !== undefined && scoreStr !== undefined) {
          items.push({ member, score: Number(scoreStr) });
        }
      }
      return items;
    },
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

function utcDateKey(now: Date): string {
  return now.toISOString().slice(0, 10);
}

function nextUtcMidnightDate(now: Date): Date {
  return new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), now.getUTCDate() + 1));
}

function nextUtcMidnightIso(now: Date): string {
  return nextUtcMidnightDate(now).toISOString();
}

function secondsUntilNextUtcMidnight(now: Date): number {
  const diffMs = nextUtcMidnightDate(now).getTime() - now.getTime();
  return Math.max(1, Math.ceil(diffMs / 1000));
}

function dailyKeyTtlSeconds(now: Date): number {
  return secondsUntilNextUtcMidnight(now) + 3600;
}

function parseCounter(raw: string | null): number {
  if (!raw) return 0;
  const parsed = Number.parseInt(raw, 10);
  return Number.isFinite(parsed) && parsed > 0 ? parsed : 0;
}

interface DeviceQuotaRecord {
  dayUtc: string;
  readonly firstSeenDayUtc: string;
  asksUsed: number;
  pamUsed: number;
}

interface TimedEntry<T> {
  readonly value: T;
  readonly expiresAtMs: number;
}

/**
 * Fast in-memory CloudStateStore implementation for unit tests and local non-production dev.
 */
export class InMemoryCloudStateStore implements CloudStateStore {
  private readonly deviceUsage = new Map<string, DeviceQuotaRecord>();
  private readonly rateWindows = new Map<string, number[]>();
  private readonly idempotentAsks = new Map<string, TimedEntry<CloudAskJobResult>>();
  private readonly idempotentPams = new Map<string, TimedEntry<PronunciationAssessmentContract>>();
  private runtimeConfig: AdminRuntimeConfigResponse | null = null;

  private getOrInitUsage(deviceId: string, now: Date): DeviceQuotaRecord {
    const normalized = deviceId.trim().toLowerCase();
    const today = utcDateKey(now);
    const existing = this.deviceUsage.get(normalized);
    if (!existing) {
      const created: DeviceQuotaRecord = {
        dayUtc: today,
        firstSeenDayUtc: today,
        asksUsed: 0,
        pamUsed: 0,
      };
      this.deviceUsage.set(normalized, created);
      return created;
    }
    if (existing.dayUtc !== today) {
      existing.dayUtc = today;
      existing.asksUsed = 0;
      existing.pamUsed = 0;
    }
    return existing;
  }

  private buildStatus(
    usage: DeviceQuotaRecord,
    config: AdminRuntimeConfig,
    now: Date,
  ): DailyQuotaStatus {
    const isFirstDay = usage.dayUtc === usage.firstSeenDayUtc;
    const bonus = isFirstDay ? config.first_day_bonus_asks : 0;
    const asksLimit = config.default_daily_asks + bonus;
    const pamLimit = config.default_daily_pam;
    return {
      asks_limit: asksLimit,
      asks_remaining: Math.max(0, asksLimit - usage.asksUsed),
      first_day_bonus_asks: bonus,
      pam_limit: pamLimit,
      pam_remaining: Math.max(0, pamLimit - usage.pamUsed),
      resets_at_utc: nextUtcMidnightIso(now),
    };
  }

  async getDailyQuotaStatus(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
  ): Promise<DailyQuotaStatus> {
    const usage = this.getOrInitUsage(deviceId, now);
    return this.buildStatus(usage, config, now);
  }

  async consumeDailyAskQuota(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
  ): Promise<QuotaConsumeResult> {
    const usage = this.getOrInitUsage(deviceId, now);
    const isFirstDay = usage.dayUtc === usage.firstSeenDayUtc;
    const bonus = isFirstDay ? config.first_day_bonus_asks : 0;
    const asksLimit = config.default_daily_asks + bonus;
    if (usage.asksUsed >= asksLimit) {
      return {
        allowed: false,
        status: this.buildStatus(usage, config, now),
        retryAfterSeconds: secondsUntilNextUtcMidnight(now),
      };
    }
    usage.asksUsed += 1;
    return {
      allowed: true,
      status: this.buildStatus(usage, config, now),
      retryAfterSeconds: 0,
    };
  }

  async refundDailyAskQuota(deviceId: string, now: Date): Promise<void> {
    const usage = this.getOrInitUsage(deviceId, now);
    usage.asksUsed = Math.max(0, usage.asksUsed - 1);
  }

  async consumeDailyPamQuota(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
  ): Promise<QuotaConsumeResult> {
    const usage = this.getOrInitUsage(deviceId, now);
    if (usage.pamUsed >= config.default_daily_pam) {
      return {
        allowed: false,
        status: this.buildStatus(usage, config, now),
        retryAfterSeconds: secondsUntilNextUtcMidnight(now),
      };
    }
    usage.pamUsed += 1;
    return {
      allowed: true,
      status: this.buildStatus(usage, config, now),
      retryAfterSeconds: 0,
    };
  }

  async refundDailyPamQuota(deviceId: string, now: Date): Promise<void> {
    const usage = this.getOrInitUsage(deviceId, now);
    usage.pamUsed = Math.max(0, usage.pamUsed - 1);
  }

  async checkRateLimit(
    key: string,
    limit: number,
    windowMs: number,
    now: Date,
  ): Promise<RateLimitResult> {
    const nowMs = now.getTime();
    const cutoff = nowMs - windowMs;
    const existing = this.rateWindows.get(key) ?? [];
    const active = existing.filter((ts) => ts > cutoff);

    if (active.length >= limit) {
      this.rateWindows.set(key, active);
      const oldest = active[0] ?? nowMs;
      const retryAfterSeconds = Math.max(1, Math.ceil((oldest + windowMs - nowMs) / 1000));
      return {
        allowed: false,
        limit,
        remaining: 0,
        retryAfterSeconds,
      };
    }

    active.push(nowMs);
    this.rateWindows.set(key, active);
    return {
      allowed: true,
      limit,
      remaining: Math.max(0, limit - active.length),
      retryAfterSeconds: 0,
    };
  }

  async getIdempotentAsk(key: string, now: Date): Promise<CloudAskJobResult | null> {
    const entry = this.idempotentAsks.get(key);
    if (!entry) return null;
    if (now.getTime() >= entry.expiresAtMs) {
      this.idempotentAsks.delete(key);
      return null;
    }
    return entry.value;
  }

  async setIdempotentAsk(
    key: string,
    value: CloudAskJobResult,
    ttlSeconds: number,
    now: Date,
  ): Promise<void> {
    this.idempotentAsks.set(key, {
      value,
      expiresAtMs: now.getTime() + ttlSeconds * 1000,
    });
  }

  async getIdempotentPam(key: string, now: Date): Promise<PronunciationAssessmentContract | null> {
    const entry = this.idempotentPams.get(key);
    if (!entry) return null;
    if (now.getTime() >= entry.expiresAtMs) {
      this.idempotentPams.delete(key);
      return null;
    }
    return entry.value;
  }

  async setIdempotentPam(
    key: string,
    value: PronunciationAssessmentContract,
    ttlSeconds: number,
    now: Date,
  ): Promise<void> {
    this.idempotentPams.set(key, {
      value,
      expiresAtMs: now.getTime() + ttlSeconds * 1000,
    });
  }

  async getRuntimeConfig(): Promise<AdminRuntimeConfigResponse | null> {
    return this.runtimeConfig;
  }

  async setRuntimeConfig(value: AdminRuntimeConfigResponse): Promise<void> {
    this.runtimeConfig = value;
  }

  async ping(): Promise<boolean> {
    return true;
  }

  async close(): Promise<void> {
    // Nothing to close for in-memory store.
  }
}

export interface RedisCloudStateStoreOptions {
  readonly keyPrefix?: string;
}

/**
 * Production Redis-backed CloudStateStore using atomic INCR/DECR daily quotas,
 * ZSET sliding-window IP/device rate limiting, TTL-bounded idempotency caches,
 * and durable shared runtime configuration overrides across Cloud replicas.
 */
export class RedisCloudStateStore implements CloudStateStore {
  private readonly client: RedisCommandClient;
  private readonly keyPrefix: string;
  private seq = 0;

  constructor(client: RedisCommandClient, options: RedisCloudStateStoreOptions = {}) {
    this.client = client;
    this.keyPrefix = options.keyPrefix ?? "wordway:cloud:";
  }

  private firstSeenKey(deviceId: string): string {
    return `${this.keyPrefix}quota:first_seen:${deviceId.trim().toLowerCase()}`;
  }

  private asksUsageKey(deviceId: string, dayUtc: string): string {
    return `${this.keyPrefix}quota:asks:${deviceId.trim().toLowerCase()}:${dayUtc}`;
  }

  private pamUsageKey(deviceId: string, dayUtc: string): string {
    return `${this.keyPrefix}quota:pam:${deviceId.trim().toLowerCase()}:${dayUtc}`;
  }

  private rateLimitKey(key: string): string {
    return `${this.keyPrefix}ratelimit:${key}`;
  }

  private idempotentAskKey(key: string): string {
    return `${this.keyPrefix}idem:ask:${key}`;
  }

  private idempotentPamKey(key: string): string {
    return `${this.keyPrefix}idem:pam:${key}`;
  }

  private runtimeConfigKey(): string {
    return `${this.keyPrefix}runtime_config`;
  }

  private async resolveFirstSeenDay(deviceId: string, today: string): Promise<string> {
    const key = this.firstSeenKey(deviceId);
    await this.client.set(key, today, { nx: true });
    return (await this.client.get(key)) ?? today;
  }

  async getDailyQuotaStatus(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
  ): Promise<DailyQuotaStatus> {
    const today = utcDateKey(now);
    const firstSeen = await this.resolveFirstSeenDay(deviceId, today);
    const [asksRaw, pamRaw] = await Promise.all([
      this.client.get(this.asksUsageKey(deviceId, today)),
      this.client.get(this.pamUsageKey(deviceId, today)),
    ]);
    const asksUsed = parseCounter(asksRaw);
    const pamUsed = parseCounter(pamRaw);
    const bonus = firstSeen === today ? config.first_day_bonus_asks : 0;
    const asksLimit = config.default_daily_asks + bonus;
    const pamLimit = config.default_daily_pam;

    return {
      asks_limit: asksLimit,
      asks_remaining: Math.max(0, asksLimit - asksUsed),
      first_day_bonus_asks: bonus,
      pam_limit: pamLimit,
      pam_remaining: Math.max(0, pamLimit - pamUsed),
      resets_at_utc: nextUtcMidnightIso(now),
    };
  }

  async consumeDailyAskQuota(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
  ): Promise<QuotaConsumeResult> {
    const today = utcDateKey(now);
    const firstSeen = await this.resolveFirstSeenDay(deviceId, today);
    const bonus = firstSeen === today ? config.first_day_bonus_asks : 0;
    const asksLimit = config.default_daily_asks + bonus;
    const pamLimit = config.default_daily_pam;

    const asksKey = this.asksUsageKey(deviceId, today);
    const usedAfter = await this.client.incr(asksKey);
    if (usedAfter === 1) {
      await this.client.expire(asksKey, dailyKeyTtlSeconds(now));
    }

    if (usedAfter > asksLimit) {
      await this.client.decr(asksKey);
      const pamUsed = parseCounter(await this.client.get(this.pamUsageKey(deviceId, today)));
      return {
        allowed: false,
        status: {
          asks_limit: asksLimit,
          asks_remaining: 0,
          first_day_bonus_asks: bonus,
          pam_limit: pamLimit,
          pam_remaining: Math.max(0, pamLimit - pamUsed),
          resets_at_utc: nextUtcMidnightIso(now),
        },
        retryAfterSeconds: secondsUntilNextUtcMidnight(now),
      };
    }

    const pamUsed = parseCounter(await this.client.get(this.pamUsageKey(deviceId, today)));
    return {
      allowed: true,
      status: {
        asks_limit: asksLimit,
        asks_remaining: Math.max(0, asksLimit - usedAfter),
        first_day_bonus_asks: bonus,
        pam_limit: pamLimit,
        pam_remaining: Math.max(0, pamLimit - pamUsed),
        resets_at_utc: nextUtcMidnightIso(now),
      },
      retryAfterSeconds: 0,
    };
  }

  async refundDailyAskQuota(deviceId: string, now: Date): Promise<void> {
    const today = utcDateKey(now);
    const asksKey = this.asksUsageKey(deviceId, today);
    const next = await this.client.decr(asksKey);
    if (next < 0) {
      await this.client.set(asksKey, "0", { exSeconds: dailyKeyTtlSeconds(now) });
    }
  }

  async consumeDailyPamQuota(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
  ): Promise<QuotaConsumeResult> {
    const today = utcDateKey(now);
    const firstSeen = await this.resolveFirstSeenDay(deviceId, today);
    const bonus = firstSeen === today ? config.first_day_bonus_asks : 0;
    const asksLimit = config.default_daily_asks + bonus;
    const pamLimit = config.default_daily_pam;

    const pamKey = this.pamUsageKey(deviceId, today);
    const usedAfter = await this.client.incr(pamKey);
    if (usedAfter === 1) {
      await this.client.expire(pamKey, dailyKeyTtlSeconds(now));
    }

    if (usedAfter > pamLimit) {
      await this.client.decr(pamKey);
      const asksUsed = parseCounter(await this.client.get(this.asksUsageKey(deviceId, today)));
      return {
        allowed: false,
        status: {
          asks_limit: asksLimit,
          asks_remaining: Math.max(0, asksLimit - asksUsed),
          first_day_bonus_asks: bonus,
          pam_limit: pamLimit,
          pam_remaining: 0,
          resets_at_utc: nextUtcMidnightIso(now),
        },
        retryAfterSeconds: secondsUntilNextUtcMidnight(now),
      };
    }

    const asksUsed = parseCounter(await this.client.get(this.asksUsageKey(deviceId, today)));
    return {
      allowed: true,
      status: {
        asks_limit: asksLimit,
        asks_remaining: Math.max(0, asksLimit - asksUsed),
        first_day_bonus_asks: bonus,
        pam_limit: pamLimit,
        pam_remaining: Math.max(0, pamLimit - usedAfter),
        resets_at_utc: nextUtcMidnightIso(now),
      },
      retryAfterSeconds: 0,
    };
  }

  async refundDailyPamQuota(deviceId: string, now: Date): Promise<void> {
    const today = utcDateKey(now);
    const pamKey = this.pamUsageKey(deviceId, today);
    const next = await this.client.decr(pamKey);
    if (next < 0) {
      await this.client.set(pamKey, "0", { exSeconds: dailyKeyTtlSeconds(now) });
    }
  }

  async checkRateLimit(
    key: string,
    limit: number,
    windowMs: number,
    now: Date,
  ): Promise<RateLimitResult> {
    const nowMs = now.getTime();
    const zkey = this.rateLimitKey(key);
    await this.client.zremrangebyscore(zkey, "-inf", nowMs - windowMs);

    this.seq += 1;
    const member = `${nowMs}:${this.seq}:${randomUUID()}`;
    await this.client.zadd(zkey, nowMs, member);
    const count = await this.client.zcard(zkey);
    await this.client.pexpire(zkey, windowMs);

    if (count > limit) {
      await this.client.zrem(zkey, member);
      const oldest = await this.client.zrangeWithScores(zkey, 0, 0);
      const oldestScore = oldest[0]?.score ?? nowMs;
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

  async getIdempotentAsk(key: string): Promise<CloudAskJobResult | null> {
    const raw = await this.client.get(this.idempotentAskKey(key));
    if (!raw) return null;
    try {
      return JSON.parse(raw) as CloudAskJobResult;
    } catch {
      return null;
    }
  }

  async setIdempotentAsk(
    key: string,
    value: CloudAskJobResult,
    ttlSeconds: number,
  ): Promise<void> {
    await this.client.set(this.idempotentAskKey(key), JSON.stringify(value), {
      exSeconds: ttlSeconds,
    });
  }

  async getIdempotentPam(key: string): Promise<PronunciationAssessmentContract | null> {
    const raw = await this.client.get(this.idempotentPamKey(key));
    if (!raw) return null;
    try {
      return JSON.parse(raw) as PronunciationAssessmentContract;
    } catch {
      return null;
    }
  }

  async setIdempotentPam(
    key: string,
    value: PronunciationAssessmentContract,
    ttlSeconds: number,
  ): Promise<void> {
    await this.client.set(this.idempotentPamKey(key), JSON.stringify(value), {
      exSeconds: ttlSeconds,
    });
  }

  async getRuntimeConfig(): Promise<AdminRuntimeConfigResponse | null> {
    const raw = await this.client.get(this.runtimeConfigKey());
    if (!raw) return null;
    try {
      return JSON.parse(raw) as AdminRuntimeConfigResponse;
    } catch {
      return null;
    }
  }

  async setRuntimeConfig(value: AdminRuntimeConfigResponse): Promise<void> {
    await this.client.set(this.runtimeConfigKey(), JSON.stringify(value));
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

export interface AppAttestKeyBinding {
  readonly keyId: string;
  readonly deviceId: string;
  readonly lastCounter: number;
  readonly publicKeyPem?: string;
  readonly publicKeyJwk?: Record<string, unknown>;
}

/**
 * Trusted Apple App Attest key registry and monotonic assertion counter store (ADR-0003).
 * Persists attested keyId -> (deviceId, public key, lastCounter) bindings across restarts and replicas.
 */
export interface AppAttestKeyStore {
  getKeyBinding(keyId: string): Promise<AppAttestKeyBinding | null>;
  saveKeyBinding(binding: AppAttestKeyBinding): Promise<void>;
  advanceCounter(keyId: string, nextCounter: number): Promise<boolean>;
}

export class InMemoryAppAttestKeyStore implements AppAttestKeyStore {
  private readonly bindings = new Map<string, AppAttestKeyBinding>();

  async getKeyBinding(keyId: string): Promise<AppAttestKeyBinding | null> {
    const existing = this.bindings.get(keyId.trim());
    return existing ? { ...existing } : null;
  }

  async saveKeyBinding(binding: AppAttestKeyBinding): Promise<void> {
    const keyId = binding.keyId.trim();
    const deviceId = binding.deviceId.trim().toLowerCase();
    this.bindings.set(keyId, {
      keyId,
      deviceId,
      lastCounter: binding.lastCounter,
      ...(binding.publicKeyPem ? { publicKeyPem: binding.publicKeyPem } : {}),
      ...(binding.publicKeyJwk ? { publicKeyJwk: { ...binding.publicKeyJwk } } : {}),
    });
  }

  async advanceCounter(keyId: string, nextCounter: number): Promise<boolean> {
    if (!Number.isInteger(nextCounter) || nextCounter < 0) {
      return false;
    }
    const normalizedKeyId = keyId.trim();
    const existing = this.bindings.get(normalizedKeyId);
    if (!existing || nextCounter <= existing.lastCounter) {
      return false;
    }
    this.bindings.set(normalizedKeyId, {
      ...existing,
      lastCounter: nextCounter,
    });
    return true;
  }
}

export interface RedisAppAttestKeyStoreOptions {
  readonly keyPrefix?: string;
}

const REDIS_ADVANCE_COUNTER_LUA = `
if redis.call('EXISTS', KEYS[1]) == 0 then
  return 0
end
local cur = tonumber(redis.call('GET', KEYS[2]) or '-1')
local nxt = tonumber(ARGV[1])
if not cur or not nxt or nxt <= cur then
  return 0
end
redis.call('SET', KEYS[2], tostring(nxt))
return 1
`;

interface PersistedAppAttestKeyRecord {
  readonly keyId: string;
  readonly deviceId: string;
  readonly publicKeyPem?: string;
  readonly publicKeyJwk?: Record<string, unknown>;
}

/**
 * Production Redis-backed AppAttestKeyStore providing durable trusted key registration
 * and atomic monotonic counter replay protection across Cloud API replicas.
 */
export class RedisAppAttestKeyStore implements AppAttestKeyStore {
  private readonly client: RedisCommandClient;
  private readonly keyPrefix: string;

  constructor(client: RedisCommandClient, options: RedisAppAttestKeyStoreOptions = {}) {
    this.client = client;
    this.keyPrefix = options.keyPrefix ?? "wordway:cloud:";
  }

  private bindingKey(keyId: string): string {
    return `${this.keyPrefix}app_attest:key:${keyId.trim()}`;
  }

  private counterKey(keyId: string): string {
    return `${this.keyPrefix}app_attest:counter:${keyId.trim()}`;
  }

  async getKeyBinding(keyId: string): Promise<AppAttestKeyBinding | null> {
    const normalizedKeyId = keyId.trim();
    if (!normalizedKeyId) return null;
    const [rawBinding, rawCounter] = await Promise.all([
      this.client.get(this.bindingKey(normalizedKeyId)),
      this.client.get(this.counterKey(normalizedKeyId)),
    ]);
    if (!rawBinding) {
      return null;
    }
    try {
      const parsed = JSON.parse(rawBinding) as Partial<PersistedAppAttestKeyRecord>;
      if (typeof parsed.keyId !== "string" || typeof parsed.deviceId !== "string") {
        return null;
      }
      const parsedCounter = rawCounter !== null ? Number.parseInt(rawCounter, 10) : 0;
      const lastCounter = Number.isInteger(parsedCounter) ? parsedCounter : 0;
      return {
        keyId: parsed.keyId,
        deviceId: parsed.deviceId,
        lastCounter,
        ...(typeof parsed.publicKeyPem === "string" ? { publicKeyPem: parsed.publicKeyPem } : {}),
        ...(typeof parsed.publicKeyJwk === "object" && parsed.publicKeyJwk !== null
          ? { publicKeyJwk: parsed.publicKeyJwk }
          : {}),
      };
    } catch {
      return null;
    }
  }

  async saveKeyBinding(binding: AppAttestKeyBinding): Promise<void> {
    const keyId = binding.keyId.trim();
    const record: PersistedAppAttestKeyRecord = {
      keyId,
      deviceId: binding.deviceId.trim().toLowerCase(),
      ...(binding.publicKeyPem ? { publicKeyPem: binding.publicKeyPem } : {}),
      ...(binding.publicKeyJwk ? { publicKeyJwk: { ...binding.publicKeyJwk } } : {}),
    };
    await Promise.all([
      this.client.set(this.bindingKey(keyId), JSON.stringify(record)),
      this.client.set(this.counterKey(keyId), String(binding.lastCounter)),
    ]);
  }

  async advanceCounter(keyId: string, nextCounter: number): Promise<boolean> {
    if (!Number.isInteger(nextCounter) || nextCounter < 0) {
      return false;
    }
    const normalizedKeyId = keyId.trim();
    if (!normalizedKeyId) {
      return false;
    }
    const bKey = this.bindingKey(normalizedKeyId);
    const cKey = this.counterKey(normalizedKeyId);

    if (typeof this.client.eval === "function") {
      const result = await this.client.eval(
        REDIS_ADVANCE_COUNTER_LUA,
        [bKey, cKey],
        [String(nextCounter)],
      );
      return Number(result) === 1;
    }

    const [rawBinding, rawCounter] = await Promise.all([
      this.client.get(bKey),
      this.client.get(cKey),
    ]);
    if (!rawBinding) {
      return false;
    }
    const cur = rawCounter !== null ? Number.parseInt(rawCounter, 10) : -1;
    if (!Number.isInteger(cur) || nextCounter <= cur) {
      return false;
    }
    await this.client.set(cKey, String(nextCounter));
    return true;
  }
}
