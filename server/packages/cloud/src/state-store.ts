import { randomUUID } from "node:crypto";
import { Redis } from "ioredis";
import type { PronunciationAssessmentContract } from "@wordway/contracts";
import {
  REDIS_SLIDING_RATE_LIMIT_LUA,
  resolveMaxEntries,
  setBoundedEntry,
} from "@wordway/server-auth";
import type {
  AdminRuntimeConfig,
  AdminRuntimeConfigResponse,
  CloudAskJobResult,
  CloudSpeechSynthesizeIdempotencyRecord,
  DailyQuotaStatus,
  FeedbackAcceptedResponse,
  SpeechTranscribeResponse,
} from "./types.js";

export const DEFAULT_DAILY_SPEECH_LIMIT = 60;

function resolveDailySpeechLimit(config: AdminRuntimeConfig): number {
  return config.default_daily_speech ?? DEFAULT_DAILY_SPEECH_LIMIT;
}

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
  consumeDailySpeechQuota(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
  ): Promise<QuotaConsumeResult>;
  refundDailySpeechQuota(deviceId: string, now: Date): Promise<void>;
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
  getIdempotentSpeechTranscribe(key: string, now: Date): Promise<SpeechTranscribeResponse | null>;
  setIdempotentSpeechTranscribe(
    key: string,
    value: SpeechTranscribeResponse,
    ttlSeconds: number,
    now: Date,
  ): Promise<void>;
  getIdempotentSpeechSynthesize(
    key: string,
    now: Date,
  ): Promise<CloudSpeechSynthesizeIdempotencyRecord | null>;
  setIdempotentSpeechSynthesize(
    key: string,
    value: CloudSpeechSynthesizeIdempotencyRecord,
    ttlSeconds: number,
    now: Date,
  ): Promise<void>;
  getIdempotentFeedback(key: string, now: Date): Promise<FeedbackAcceptedResponse | null>;
  setIdempotentFeedback(
    key: string,
    value: FeedbackAcceptedResponse,
    ttlSeconds: number,
    now: Date,
  ): Promise<void>;
  getIdempotentAdminConfig(key: string, now: Date): Promise<AdminRuntimeConfigResponse | null>;
  setIdempotentAdminConfig(
    key: string,
    value: AdminRuntimeConfigResponse,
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
  eval(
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
  speechUsed: number;
}

interface TimedEntry<T> {
  readonly value: T;
  readonly expiresAtMs: number;
}

export interface InMemoryStoreOptions {
  readonly maxEntries?: number;
}

/**
 * Fast in-memory CloudStateStore implementation for unit tests and local non-production dev.
 */
export class InMemoryCloudStateStore implements CloudStateStore {
  private readonly maxEntries: number;
  private readonly deviceUsage = new Map<string, DeviceQuotaRecord>();
  private readonly rateWindows = new Map<string, number[]>();
  private readonly idempotentAsks = new Map<string, TimedEntry<CloudAskJobResult>>();
  private readonly idempotentPams = new Map<string, TimedEntry<PronunciationAssessmentContract>>();
  private readonly idempotentSpeechTranscribe = new Map<
    string,
    TimedEntry<SpeechTranscribeResponse>
  >();
  private readonly idempotentSpeechSynthesize = new Map<
    string,
    TimedEntry<CloudSpeechSynthesizeIdempotencyRecord>
  >();
  private readonly idempotentFeedback = new Map<string, TimedEntry<FeedbackAcceptedResponse>>();
  private readonly idempotentConfigs = new Map<string, TimedEntry<AdminRuntimeConfigResponse>>();
  private runtimeConfig: AdminRuntimeConfigResponse | null = null;

  constructor(options: InMemoryStoreOptions = {}) {
    this.maxEntries = resolveMaxEntries(options.maxEntries);
  }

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
        speechUsed: 0,
      };
      setBoundedEntry(this.deviceUsage, normalized, created, this.maxEntries);
      return created;
    }
    if (existing.dayUtc !== today) {
      existing.dayUtc = today;
      existing.asksUsed = 0;
      existing.pamUsed = 0;
      existing.speechUsed = 0;
    }
    setBoundedEntry(this.deviceUsage, normalized, existing, this.maxEntries);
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
    const speechLimit = resolveDailySpeechLimit(config);
    return {
      asks_limit: asksLimit,
      asks_remaining: Math.max(0, asksLimit - usage.asksUsed),
      first_day_bonus_asks: bonus,
      pam_limit: pamLimit,
      pam_remaining: Math.max(0, pamLimit - usage.pamUsed),
      speech_limit: speechLimit,
      speech_remaining: Math.max(0, speechLimit - usage.speechUsed),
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

  async consumeDailySpeechQuota(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
  ): Promise<QuotaConsumeResult> {
    const usage = this.getOrInitUsage(deviceId, now);
    const speechLimit = resolveDailySpeechLimit(config);
    if (usage.speechUsed >= speechLimit) {
      return {
        allowed: false,
        status: this.buildStatus(usage, config, now),
        retryAfterSeconds: secondsUntilNextUtcMidnight(now),
      };
    }
    usage.speechUsed += 1;
    return {
      allowed: true,
      status: this.buildStatus(usage, config, now),
      retryAfterSeconds: 0,
    };
  }

  async refundDailySpeechQuota(deviceId: string, now: Date): Promise<void> {
    const usage = this.getOrInitUsage(deviceId, now);
    usage.speechUsed = Math.max(0, usage.speechUsed - 1);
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
      setBoundedEntry(this.rateWindows, key, active, this.maxEntries);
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
    setBoundedEntry(this.rateWindows, key, active, this.maxEntries);
    return {
      allowed: true,
      limit,
      remaining: Math.max(0, limit - active.length),
      retryAfterSeconds: 0,
    };
  }

  private getTimedEntry<T>(map: Map<string, TimedEntry<T>>, key: string, now: Date): T | null {
    const entry = map.get(key);
    if (!entry) return null;
    if (now.getTime() >= entry.expiresAtMs) {
      map.delete(key);
      return null;
    }
    return entry.value;
  }

  private setTimedEntry<T>(
    map: Map<string, TimedEntry<T>>,
    key: string,
    value: T,
    ttlSeconds: number,
    now: Date,
  ): void {
    const nowMs = now.getTime();
    if (map.size >= this.maxEntries) {
      for (const [k, existing] of map.entries()) {
        if (nowMs >= existing.expiresAtMs) {
          map.delete(k);
        }
      }
    }
    setBoundedEntry(map, key, { value, expiresAtMs: nowMs + ttlSeconds * 1000 }, this.maxEntries);
  }

  async getIdempotentAsk(key: string, now: Date): Promise<CloudAskJobResult | null> {
    return this.getTimedEntry(this.idempotentAsks, key, now);
  }

  async setIdempotentAsk(
    key: string,
    value: CloudAskJobResult,
    ttlSeconds: number,
    now: Date,
  ): Promise<void> {
    this.setTimedEntry(this.idempotentAsks, key, value, ttlSeconds, now);
  }

  async getIdempotentPam(key: string, now: Date): Promise<PronunciationAssessmentContract | null> {
    return this.getTimedEntry(this.idempotentPams, key, now);
  }

  async setIdempotentPam(
    key: string,
    value: PronunciationAssessmentContract,
    ttlSeconds: number,
    now: Date,
  ): Promise<void> {
    this.setTimedEntry(this.idempotentPams, key, value, ttlSeconds, now);
  }

  async getIdempotentSpeechTranscribe(
    key: string,
    now: Date,
  ): Promise<SpeechTranscribeResponse | null> {
    return this.getTimedEntry(this.idempotentSpeechTranscribe, key, now);
  }

  async setIdempotentSpeechTranscribe(
    key: string,
    value: SpeechTranscribeResponse,
    ttlSeconds: number,
    now: Date,
  ): Promise<void> {
    this.setTimedEntry(this.idempotentSpeechTranscribe, key, value, ttlSeconds, now);
  }

  async getIdempotentSpeechSynthesize(
    key: string,
    now: Date,
  ): Promise<CloudSpeechSynthesizeIdempotencyRecord | null> {
    return this.getTimedEntry(this.idempotentSpeechSynthesize, key, now);
  }

  async setIdempotentSpeechSynthesize(
    key: string,
    value: CloudSpeechSynthesizeIdempotencyRecord,
    ttlSeconds: number,
    now: Date,
  ): Promise<void> {
    this.setTimedEntry(this.idempotentSpeechSynthesize, key, value, ttlSeconds, now);
  }

  async getIdempotentFeedback(key: string, now: Date): Promise<FeedbackAcceptedResponse | null> {
    return this.getTimedEntry(this.idempotentFeedback, key, now);
  }

  async setIdempotentFeedback(
    key: string,
    value: FeedbackAcceptedResponse,
    ttlSeconds: number,
    now: Date,
  ): Promise<void> {
    this.setTimedEntry(this.idempotentFeedback, key, value, ttlSeconds, now);
  }

  async getIdempotentAdminConfig(
    key: string,
    now: Date,
  ): Promise<AdminRuntimeConfigResponse | null> {
    return this.getTimedEntry(this.idempotentConfigs, key, now);
  }

  async setIdempotentAdminConfig(
    key: string,
    value: AdminRuntimeConfigResponse,
    ttlSeconds: number,
    now: Date,
  ): Promise<void> {
    this.setTimedEntry(this.idempotentConfigs, key, value, ttlSeconds, now);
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

  async close(): Promise<void> {}
}

export interface RedisCloudStateStoreOptions {
  readonly keyPrefix?: string;
}

const REDIS_CONSUME_DAILY_QUOTA_LUA = `
local firstSeen = redis.call('GET', KEYS[1])
if not firstSeen then
  redis.call('SET', KEYS[1], ARGV[1])
  firstSeen = ARGV[1]
end
local bonus = 0
if firstSeen == ARGV[1] then
  bonus = tonumber(ARGV[3]) or 0
end
local asksLimit = (tonumber(ARGV[2]) or 0) + bonus
local pamLimit = tonumber(ARGV[4]) or 0
local speechLimit = tonumber(ARGV[5]) or 60
local ttl = tonumber(ARGV[6]) or 86400
local kind = ARGV[7]
local targetKey = KEYS[2]
local targetLimit = asksLimit
if kind == 'pam' then
  targetKey = KEYS[3]
  targetLimit = pamLimit
elseif kind == 'speech' then
  targetKey = KEYS[4]
  targetLimit = speechLimit
end
local current = tonumber(redis.call('GET', targetKey) or '0') or 0
local allowed = 0
if current < targetLimit then
  current = redis.call('INCR', targetKey)
  if current == 1 then
    redis.call('EXPIRE', targetKey, ttl)
  end
  allowed = 1
end
local asksUsed = tonumber(redis.call('GET', KEYS[2]) or '0') or 0
local pamUsed = tonumber(redis.call('GET', KEYS[3]) or '0') or 0
local speechUsed = tonumber(redis.call('GET', KEYS[4]) or '0') or 0
return { allowed, asksUsed, pamUsed, speechUsed, bonus }
`;

const REDIS_REFUND_DAILY_QUOTA_LUA = `
local cur = tonumber(redis.call('GET', KEYS[1]) or '0') or 0
if cur > 0 then
  local nextVal = redis.call('DECR', KEYS[1])
  if nextVal < 0 then
    redis.call('SET', KEYS[1], '0', 'EX', tonumber(ARGV[1]) or 86400)
    return 0
  end
  return nextVal
end
return 0
`;

/**
 * Production Redis-backed CloudStateStore executing daily quotas, refunds, and sliding-window
 * IP/device rate limits atomically via Lua EVAL scripts (UTC rollover per resets_at_utc).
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

  private speechUsageKey(deviceId: string, dayUtc: string): string {
    return `${this.keyPrefix}quota:speech:${deviceId.trim().toLowerCase()}:${dayUtc}`;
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

  private idempotentSpeechTranscribeKey(key: string): string {
    return `${this.keyPrefix}idem:speech_asr:${key}`;
  }

  private idempotentSpeechSynthesizeKey(key: string): string {
    return `${this.keyPrefix}idem:speech_tts:${key}`;
  }

  private idempotentFeedbackKey(key: string): string {
    return `${this.keyPrefix}idem:feedback:${key}`;
  }

  private idempotentAdminConfigKey(key: string): string {
    return `${this.keyPrefix}idem:admin_config:${key}`;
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
    const [asksRaw, pamRaw, speechRaw] = await Promise.all([
      this.client.get(this.asksUsageKey(deviceId, today)),
      this.client.get(this.pamUsageKey(deviceId, today)),
      this.client.get(this.speechUsageKey(deviceId, today)),
    ]);
    const asksUsed = parseCounter(asksRaw);
    const pamUsed = parseCounter(pamRaw);
    const speechUsed = parseCounter(speechRaw);
    const bonus = firstSeen === today ? config.first_day_bonus_asks : 0;
    const asksLimit = config.default_daily_asks + bonus;
    const pamLimit = config.default_daily_pam;
    const speechLimit = resolveDailySpeechLimit(config);

    return {
      asks_limit: asksLimit,
      asks_remaining: Math.max(0, asksLimit - asksUsed),
      first_day_bonus_asks: bonus,
      pam_limit: pamLimit,
      pam_remaining: Math.max(0, pamLimit - pamUsed),
      speech_limit: speechLimit,
      speech_remaining: Math.max(0, speechLimit - speechUsed),
      resets_at_utc: nextUtcMidnightIso(now),
    };
  }

  private async consumeDailyQuotaAtomic(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
    kind: "asks" | "pam" | "speech",
  ): Promise<QuotaConsumeResult> {
    const today = utcDateKey(now);
    const speechLimit = resolveDailySpeechLimit(config);
    const raw = (await this.client.eval(
      REDIS_CONSUME_DAILY_QUOTA_LUA,
      [
        this.firstSeenKey(deviceId),
        this.asksUsageKey(deviceId, today),
        this.pamUsageKey(deviceId, today),
        this.speechUsageKey(deviceId, today),
      ],
      [
        today,
        String(config.default_daily_asks),
        String(config.first_day_bonus_asks),
        String(config.default_daily_pam),
        String(speechLimit),
        String(dailyKeyTtlSeconds(now)),
        kind,
      ],
    )) as readonly unknown[];

    const allowed = Number(raw[0] ?? 0) === 1;
    const asksUsed = Math.max(0, Number(raw[1] ?? 0));
    const pamUsed = Math.max(0, Number(raw[2] ?? 0));
    const speechUsed = Math.max(0, Number(raw[3] ?? 0));
    const bonus = Math.max(0, Number(raw[4] ?? 0));
    const asksLimit = config.default_daily_asks + bonus;
    const pamLimit = config.default_daily_pam;

    return {
      allowed,
      status: {
        asks_limit: asksLimit,
        asks_remaining: Math.max(0, asksLimit - asksUsed),
        first_day_bonus_asks: bonus,
        pam_limit: pamLimit,
        pam_remaining: Math.max(0, pamLimit - pamUsed),
        speech_limit: speechLimit,
        speech_remaining: Math.max(0, speechLimit - speechUsed),
        resets_at_utc: nextUtcMidnightIso(now),
      },
      retryAfterSeconds: allowed ? 0 : secondsUntilNextUtcMidnight(now),
    };
  }

  async consumeDailyAskQuota(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
  ): Promise<QuotaConsumeResult> {
    return this.consumeDailyQuotaAtomic(deviceId, config, now, "asks");
  }

  async refundDailyAskQuota(deviceId: string, now: Date): Promise<void> {
    const today = utcDateKey(now);
    await this.client.eval(
      REDIS_REFUND_DAILY_QUOTA_LUA,
      [this.asksUsageKey(deviceId, today)],
      [String(dailyKeyTtlSeconds(now))],
    );
  }

  async consumeDailyPamQuota(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
  ): Promise<QuotaConsumeResult> {
    return this.consumeDailyQuotaAtomic(deviceId, config, now, "pam");
  }

  async refundDailyPamQuota(deviceId: string, now: Date): Promise<void> {
    const today = utcDateKey(now);
    await this.client.eval(
      REDIS_REFUND_DAILY_QUOTA_LUA,
      [this.pamUsageKey(deviceId, today)],
      [String(dailyKeyTtlSeconds(now))],
    );
  }

  async consumeDailySpeechQuota(
    deviceId: string,
    config: AdminRuntimeConfig,
    now: Date,
  ): Promise<QuotaConsumeResult> {
    return this.consumeDailyQuotaAtomic(deviceId, config, now, "speech");
  }

  async refundDailySpeechQuota(deviceId: string, now: Date): Promise<void> {
    const today = utcDateKey(now);
    await this.client.eval(
      REDIS_REFUND_DAILY_QUOTA_LUA,
      [this.speechUsageKey(deviceId, today)],
      [String(dailyKeyTtlSeconds(now))],
    );
  }

  async checkRateLimit(
    key: string,
    limit: number,
    windowMs: number,
    now: Date,
  ): Promise<RateLimitResult> {
    const nowMs = now.getTime();
    const zkey = this.rateLimitKey(key);
    this.seq += 1;
    const member = `${nowMs}:${this.seq}:${randomUUID()}`;
    const raw = (await this.client.eval(
      REDIS_SLIDING_RATE_LIMIT_LUA,
      [zkey],
      [String(nowMs), String(windowMs), String(limit), member],
    )) as readonly unknown[];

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

  async getIdempotentSpeechTranscribe(key: string): Promise<SpeechTranscribeResponse | null> {
    const raw = await this.client.get(this.idempotentSpeechTranscribeKey(key));
    if (!raw) return null;
    try {
      return JSON.parse(raw) as SpeechTranscribeResponse;
    } catch {
      return null;
    }
  }

  async setIdempotentSpeechTranscribe(
    key: string,
    value: SpeechTranscribeResponse,
    ttlSeconds: number,
  ): Promise<void> {
    await this.client.set(this.idempotentSpeechTranscribeKey(key), JSON.stringify(value), {
      exSeconds: ttlSeconds,
    });
  }

  async getIdempotentSpeechSynthesize(
    key: string,
  ): Promise<CloudSpeechSynthesizeIdempotencyRecord | null> {
    const raw = await this.client.get(this.idempotentSpeechSynthesizeKey(key));
    if (!raw) return null;
    try {
      return JSON.parse(raw) as CloudSpeechSynthesizeIdempotencyRecord;
    } catch {
      return null;
    }
  }

  async setIdempotentSpeechSynthesize(
    key: string,
    value: CloudSpeechSynthesizeIdempotencyRecord,
    ttlSeconds: number,
  ): Promise<void> {
    await this.client.set(this.idempotentSpeechSynthesizeKey(key), JSON.stringify(value), {
      exSeconds: ttlSeconds,
    });
  }

  async getIdempotentFeedback(key: string): Promise<FeedbackAcceptedResponse | null> {
    const raw = await this.client.get(this.idempotentFeedbackKey(key));
    if (!raw) return null;
    try {
      return JSON.parse(raw) as FeedbackAcceptedResponse;
    } catch {
      return null;
    }
  }

  async setIdempotentFeedback(
    key: string,
    value: FeedbackAcceptedResponse,
    ttlSeconds: number,
  ): Promise<void> {
    await this.client.set(this.idempotentFeedbackKey(key), JSON.stringify(value), {
      exSeconds: ttlSeconds,
    });
  }

  async getIdempotentAdminConfig(key: string): Promise<AdminRuntimeConfigResponse | null> {
    const raw = await this.client.get(this.idempotentAdminConfigKey(key));
    if (!raw) return null;
    try {
      return JSON.parse(raw) as AdminRuntimeConfigResponse;
    } catch {
      return null;
    }
  }

  async setIdempotentAdminConfig(
    key: string,
    value: AdminRuntimeConfigResponse,
    ttlSeconds: number,
  ): Promise<void> {
    await this.client.set(this.idempotentAdminConfigKey(key), JSON.stringify(value), {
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
  private readonly maxEntries: number;
  private readonly bindings = new Map<string, AppAttestKeyBinding>();

  constructor(options: InMemoryStoreOptions = {}) {
    this.maxEntries = resolveMaxEntries(options.maxEntries);
  }

  async getKeyBinding(keyId: string): Promise<AppAttestKeyBinding | null> {
    const existing = this.bindings.get(keyId.trim());
    return existing ? { ...existing } : null;
  }

  async saveKeyBinding(binding: AppAttestKeyBinding): Promise<void> {
    const keyId = binding.keyId.trim();
    const deviceId = binding.deviceId.trim().toLowerCase();
    setBoundedEntry(
      this.bindings,
      keyId,
      {
        keyId,
        deviceId,
        lastCounter: binding.lastCounter,
        ...(binding.publicKeyPem ? { publicKeyPem: binding.publicKeyPem } : {}),
        ...(binding.publicKeyJwk ? { publicKeyJwk: { ...binding.publicKeyJwk } } : {}),
      },
      this.maxEntries,
    );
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
    setBoundedEntry(
      this.bindings,
      normalizedKeyId,
      {
        ...existing,
        lastCounter: nextCounter,
      },
      this.maxEntries,
    );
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
    const result = await this.client.eval(
      REDIS_ADVANCE_COUNTER_LUA,
      [bKey, cKey],
      [String(nextCounter)],
    );
    return Number(result) === 1;
  }
}
