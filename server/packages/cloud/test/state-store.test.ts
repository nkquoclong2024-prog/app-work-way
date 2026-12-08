import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { createStaticStaffBearerVerifier } from "@wordway/server-auth";
import {
  CloudService,
  createCloudHttpServer,
  createHmacAttestationVerifier,
  InMemoryAppAttestKeyStore,
  InMemoryCloudStateStore,
  RedisCloudStateStore,
  signTestAttestationToken,
} from "../src/index.js";
import type {
  AdminRuntimeConfig,
  CloudAskJobResult,
  CloudConfigResponse,
  CloudErrorResponse,
  CloudStateStore,
  RedisCommandClient,
} from "../src/index.js";

const ATTEST_SECRET = "state-store-test-secret";
const ADMIN_TOKEN = "state-store-admin-token";
const DEVICE_A = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const DEVICE_B = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";

const SAMPLE_CONFIG: AdminRuntimeConfig = {
  default_daily_asks: 2,
  first_day_bonus_asks: 1,
  default_daily_pam: 2,
  default_daily_speech: 3,
  min_api_version: "1.0.0",
  min_app_version: "1.0.0",
  max_request_bytes: 5 * 1024 * 1024,
  device_tier_thresholds: {
    android: { tier_a_min_ram_gb: 8, tier_b_min_ram_gb: 6, min_free_storage_mb: 4096 },
    ios: { tier_a_min_ram_gb: 8, tier_b_min_ram_gb: 6, min_free_storage_mb: 4096 },
  },
  model_packs: [],
};

const SAMPLE_ASK_RESULT: CloudAskJobResult = {
  response: {
    response_id: "resp-idem-1",
    ask_id: "ask-idem-1",
    native_language: "vi",
    target_language: "en",
    processing_mode: "CLOUD",
    confidence: 0.95,
    is_low_confidence: false,
    model_version: "gemma4-cloud-1.0.0",
    segments: [{ seq: 0, lang: "en", text: "cup" }],
    follow_up_suggestion: null,
  },
  cardCandidates: [],
  estimatedCostUsd: 0.001,
};

/**
 * Faithful in-memory Redis wire-command emulator driven by an injectable clock.
 * Exercises the exact Redis key schema, TTLs, atomic INCR/DECR, SET NX/EX, and ZSET
 * sliding-window operations of RedisCloudStateStore without requiring a live daemon in CI.
 */
class FakeRedisCommandClient implements RedisCommandClient {
  private readonly strings = new Map<string, { value: string; expiresAtMs: number | null }>();
  private readonly zsets = new Map<string, { entries: Map<string, number>; expiresAtMs: number | null }>();
  private readonly clock: () => Date;
  readonly evalCalls: string[] = [];
  directMutationCalls = 0;

  constructor(clock: () => Date) {
    this.clock = clock;
  }

  private nowMs(): number {
    return this.clock().getTime();
  }

  private pruneKey(key: string): void {
    const now = this.nowMs();
    const str = this.strings.get(key);
    if (str && str.expiresAtMs !== null && now >= str.expiresAtMs) {
      this.strings.delete(key);
    }
    const zset = this.zsets.get(key);
    if (zset && zset.expiresAtMs !== null && now >= zset.expiresAtMs) {
      this.zsets.delete(key);
    }
  }

  async get(key: string): Promise<string | null> {
    this.pruneKey(key);
    return this.strings.get(key)?.value ?? null;
  }

  async set(
    key: string,
    value: string,
    options?: { readonly exSeconds?: number; readonly nx?: boolean },
  ): Promise<"OK" | null> {
    this.pruneKey(key);
    if (options?.nx && this.strings.has(key)) {
      return null;
    }
    const expiresAtMs =
      options?.exSeconds !== undefined ? this.nowMs() + options.exSeconds * 1000 : null;
    this.strings.set(key, { value, expiresAtMs });
    return "OK";
  }

  async del(key: string): Promise<number> {
    this.pruneKey(key);
    const deletedStr = this.strings.delete(key) ? 1 : 0;
    const deletedZset = this.zsets.delete(key) ? 1 : 0;
    return deletedStr + deletedZset;
  }

  async incr(key: string): Promise<number> {
    this.directMutationCalls += 1;
    this.pruneKey(key);
    const existing = this.strings.get(key);
    const next = (existing ? Number.parseInt(existing.value, 10) : 0) + 1;
    this.strings.set(key, {
      value: String(next),
      expiresAtMs: existing?.expiresAtMs ?? null,
    });
    return next;
  }

  async decr(key: string): Promise<number> {
    this.directMutationCalls += 1;
    this.pruneKey(key);
    const existing = this.strings.get(key);
    const next = (existing ? Number.parseInt(existing.value, 10) : 0) - 1;
    this.strings.set(key, {
      value: String(next),
      expiresAtMs: existing?.expiresAtMs ?? null,
    });
    return next;
  }

  async expire(key: string, seconds: number): Promise<number> {
    this.pruneKey(key);
    const str = this.strings.get(key);
    if (str) {
      str.expiresAtMs = this.nowMs() + seconds * 1000;
      return 1;
    }
    const zset = this.zsets.get(key);
    if (zset) {
      zset.expiresAtMs = this.nowMs() + seconds * 1000;
      return 1;
    }
    return 0;
  }

  async pexpire(key: string, milliseconds: number): Promise<number> {
    this.pruneKey(key);
    const str = this.strings.get(key);
    if (str) {
      str.expiresAtMs = this.nowMs() + milliseconds;
      return 1;
    }
    const zset = this.zsets.get(key);
    if (zset) {
      zset.expiresAtMs = this.nowMs() + milliseconds;
      return 1;
    }
    return 0;
  }

  async zadd(key: string, score: number, member: string): Promise<number> {
    this.directMutationCalls += 1;
    this.pruneKey(key);
    let zset = this.zsets.get(key);
    if (!zset) {
      zset = { entries: new Map(), expiresAtMs: null };
      this.zsets.set(key, zset);
    }
    const isNew = !zset.entries.has(member);
    zset.entries.set(member, score);
    return isNew ? 1 : 0;
  }

  async zrem(key: string, member: string): Promise<number> {
    this.pruneKey(key);
    const zset = this.zsets.get(key);
    if (!zset) return 0;
    return zset.entries.delete(member) ? 1 : 0;
  }

  async zremrangebyscore(key: string, min: number | "-inf", max: number): Promise<number> {
    this.pruneKey(key);
    const zset = this.zsets.get(key);
    if (!zset) return 0;
    let removed = 0;
    const minVal = min === "-inf" ? Number.NEGATIVE_INFINITY : min;
    for (const [member, score] of zset.entries.entries()) {
      if (score >= minVal && score <= max) {
        zset.entries.delete(member);
        removed += 1;
      }
    }
    return removed;
  }

  async zcard(key: string): Promise<number> {
    this.pruneKey(key);
    return this.zsets.get(key)?.entries.size ?? 0;
  }

  async zrangeWithScores(
    key: string,
    start: number,
    stop: number,
  ): Promise<readonly { readonly member: string; readonly score: number }[]> {
    this.pruneKey(key);
    const zset = this.zsets.get(key);
    if (!zset) return [];
    const sorted = [...zset.entries.entries()]
      .sort((a, b) => (a[1] !== b[1] ? a[1] - b[1] : a[0].localeCompare(b[0])))
      .map(([member, score]) => ({ member, score }));
    const end = stop < 0 ? sorted.length + stop + 1 : stop + 1;
    return sorted.slice(start, end);
  }

  async eval(
    script: string,
    keys: readonly string[],
    args: readonly string[],
  ): Promise<unknown> {
    this.evalCalls.push(script);

    // Atomic daily quota consume script
    if (script.includes("firstSeen") && script.includes("targetLimit")) {
      const [firstSeenKey = "", asksKey = "", pamKey = "", speechKey = ""] = keys;
      const [
        today = "",
        defaultAsksStr = "0",
        bonusStr = "0",
        defaultPamStr = "0",
        defaultSpeechStr = "60",
        ttlStr = "86400",
        kind = "asks",
      ] = args;
      this.pruneKey(firstSeenKey);
      this.pruneKey(asksKey);
      this.pruneKey(pamKey);
      if (speechKey) this.pruneKey(speechKey);

      let firstSeen = this.strings.get(firstSeenKey)?.value;
      if (!firstSeen) {
        this.strings.set(firstSeenKey, { value: today, expiresAtMs: null });
        firstSeen = today;
      }
      const bonus = firstSeen === today ? Number.parseInt(bonusStr, 10) || 0 : 0;
      const asksLimit = (Number.parseInt(defaultAsksStr, 10) || 0) + bonus;
      const pamLimit = Number.parseInt(defaultPamStr, 10) || 0;
      const speechLimit = Number.parseInt(defaultSpeechStr, 10) || 0;
      const ttl = Number.parseInt(ttlStr, 10) || 86400;
      const targetKey = kind === "pam" ? pamKey : kind === "speech" ? speechKey : asksKey;
      const targetLimit = kind === "pam" ? pamLimit : kind === "speech" ? speechLimit : asksLimit;

      const existing = this.strings.get(targetKey);
      let current = existing ? Number.parseInt(existing.value, 10) || 0 : 0;
      let allowed = 0;
      if (current < targetLimit) {
        current += 1;
        this.strings.set(targetKey, {
          value: String(current),
          expiresAtMs: current === 1 ? this.nowMs() + ttl * 1000 : (existing?.expiresAtMs ?? null),
        });
        allowed = 1;
      }
      const asksUsed = Number.parseInt(this.strings.get(asksKey)?.value ?? "0", 10) || 0;
      const pamUsed = Number.parseInt(this.strings.get(pamKey)?.value ?? "0", 10) || 0;
      const speechUsed = speechKey
        ? Number.parseInt(this.strings.get(speechKey)?.value ?? "0", 10) || 0
        : 0;
      return [allowed, asksUsed, pamUsed, speechUsed, bonus];
    }

    // Atomic daily quota refund script
    if (script.includes("DECR") && keys.length === 1) {
      const targetKey = keys[0] ?? "";
      const ttl = Number.parseInt(args[0] ?? "86400", 10) || 86400;
      this.pruneKey(targetKey);
      const existing = this.strings.get(targetKey);
      const cur = existing ? Number.parseInt(existing.value, 10) || 0 : 0;
      if (cur > 0) {
        const next = Math.max(0, cur - 1);
        this.strings.set(targetKey, {
          value: String(next),
          expiresAtMs: existing?.expiresAtMs ?? this.nowMs() + ttl * 1000,
        });
        return next;
      }
      return 0;
    }

    // Atomic sliding-window rate limit script
    if (script.includes("ZREMRANGEBYSCORE") && script.includes("ZCARD")) {
      const zkey = keys[0] ?? "";
      const nowMs = Number(args[0]);
      const windowMs = Number(args[1]);
      const limit = Number(args[2]);
      const member = args[3] ?? "";
      const cutoff = nowMs - windowMs;
      this.pruneKey(zkey);
      let zset = this.zsets.get(zkey);
      if (zset) {
        for (const [m, score] of zset.entries.entries()) {
          if (score <= cutoff) zset.entries.delete(m);
        }
      }
      const count = zset?.entries.size ?? 0;
      if (count >= limit) {
        const sorted = zset
          ? [...zset.entries.entries()].sort((a, b) => a[1] - b[1])
          : [];
        const oldestScore = sorted[0]?.[1] ?? nowMs;
        if (zset) zset.expiresAtMs = this.nowMs() + windowMs;
        return [0, count, oldestScore];
      }
      if (!zset) {
        zset = { entries: new Map(), expiresAtMs: null };
        this.zsets.set(zkey, zset);
      }
      zset.entries.set(member, nowMs);
      zset.expiresAtMs = this.nowMs() + windowMs;
      return [1, zset.entries.size, nowMs];
    }

    throw new Error(`Unsupported Lua script in FakeRedisCommandClient: ${script.slice(0, 60)}`);
  }

  async ping(): Promise<string> {
    return "PONG";
  }

  async quit(): Promise<void> {
    // No-op for in-memory fake.
  }
}

describe.each<{ readonly label: string; readonly createStore: (clock: () => Date) => CloudStateStore }>([
  {
    label: "InMemoryCloudStateStore",
    createStore: () => new InMemoryCloudStateStore(),
  },
  {
    label: "RedisCloudStateStore",
    createStore: (clock) => new RedisCloudStateStore(new FakeRedisCommandClient(clock)),
  },
])("CloudStateStore contract ($label)", ({ createStore }) => {
  it("enforces atomic daily Ask and PAM quotas with first-day bonus, UTC rollover, concurrency safety, and refunds", async () => {
    let now = new Date("2026-12-05T10:00:00Z");
    const store = createStore(() => now);

    // Day 1: first-day bonus applies -> limit = 2 + 1 = 3 asks, 2 PAM.
    const initial = await store.getDailyQuotaStatus(DEVICE_A, SAMPLE_CONFIG, now);
    expect(initial.asks_limit).toBe(3);
    expect(initial.asks_remaining).toBe(3);
    expect(initial.first_day_bonus_asks).toBe(1);
    expect(initial.pam_limit).toBe(2);
    expect(initial.pam_remaining).toBe(2);
    expect(initial.speech_limit).toBe(3);
    expect(initial.speech_remaining).toBe(3);

    // Concurrent burst of 5 ask attempts against limit of 3 -> exactly 3 allowed, 2 denied.
    const burst = await Promise.all(
      Array.from({ length: 5 }, () => store.consumeDailyAskQuota(DEVICE_A, SAMPLE_CONFIG, now)),
    );
    expect(burst.filter((r) => r.allowed)).toHaveLength(3);
    expect(burst.filter((r) => !r.allowed)).toHaveLength(2);
    expect(burst.find((r) => !r.allowed)?.retryAfterSeconds).toBeGreaterThan(0);

    // Refund restores 1 ask cleanly.
    await store.refundDailyAskQuota(DEVICE_A, now);
    const afterRefund = await store.consumeDailyAskQuota(DEVICE_A, SAMPLE_CONFIG, now);
    expect(afterRefund.allowed).toBe(true);
    expect(afterRefund.status.asks_remaining).toBe(0);

    // PAM quota enforces limit=2 atomically.
    const pam1 = await store.consumeDailyPamQuota(DEVICE_A, SAMPLE_CONFIG, now);
    const pam2 = await store.consumeDailyPamQuota(DEVICE_A, SAMPLE_CONFIG, now);
    const pam3 = await store.consumeDailyPamQuota(DEVICE_A, SAMPLE_CONFIG, now);
    expect(pam1.allowed).toBe(true);
    expect(pam2.allowed).toBe(true);
    expect(pam3.allowed).toBe(false);

    // Speech quota enforces limit=3 atomically and supports refund.
    const speechBurst = await Promise.all(
      Array.from({ length: 4 }, () => store.consumeDailySpeechQuota(DEVICE_A, SAMPLE_CONFIG, now)),
    );
    expect(speechBurst.filter((r) => r.allowed)).toHaveLength(3);
    expect(speechBurst.filter((r) => !r.allowed)).toHaveLength(1);
    await store.refundDailySpeechQuota(DEVICE_A, now);
    const speechAfterRefund = await store.consumeDailySpeechQuota(DEVICE_A, SAMPLE_CONFIG, now);
    expect(speechAfterRefund.allowed).toBe(true);
    expect(speechAfterRefund.status.speech_remaining).toBe(0);

    // Day 2 UTC rollover: counters reset to 0 and first-day bonus no longer applies (limit = 2).
    now = new Date("2026-12-06T00:01:00Z");
    const day2 = await store.getDailyQuotaStatus(DEVICE_A, SAMPLE_CONFIG, now);
    expect(day2.first_day_bonus_asks).toBe(0);
    expect(day2.asks_limit).toBe(2);
    expect(day2.asks_remaining).toBe(2);
    expect(day2.pam_remaining).toBe(2);
    expect(day2.speech_limit).toBe(3);
    expect(day2.speech_remaining).toBe(3);
  });

  it("enforces sliding-window rate limits per key and re-opens as old timestamps age out", async () => {
    let now = new Date("2026-12-05T10:00:00.000Z");
    const store = createStore(() => now);

    const r1 = await store.checkRateLimit("ip:203.0.113.10", 2, 10_000, now);
    expect(r1).toMatchObject({ allowed: true, limit: 2, remaining: 1, retryAfterSeconds: 0 });

    now = new Date("2026-12-05T10:00:04.000Z");
    const r2 = await store.checkRateLimit("ip:203.0.113.10", 2, 10_000, now);
    expect(r2).toMatchObject({ allowed: true, limit: 2, remaining: 0, retryAfterSeconds: 0 });

    now = new Date("2026-12-05T10:00:05.000Z");
    const blocked = await store.checkRateLimit("ip:203.0.113.10", 2, 10_000, now);
    expect(blocked.allowed).toBe(false);
    expect(blocked.remaining).toBe(0);
    expect(blocked.retryAfterSeconds).toBe(5);

    // Distinct key is unaffected.
    const otherIp = await store.checkRateLimit("ip:203.0.113.11", 2, 10_000, now);
    expect(otherIp.allowed).toBe(true);

    // After first timestamp (t=0s) leaves 10s window at t=10.001s, next request succeeds.
    now = new Date("2026-12-05T10:00:10.001Z");
    const reopened = await store.checkRateLimit("ip:203.0.113.10", 2, 10_000, now);
    expect(reopened.allowed).toBe(true);
  });

  it("caches idempotent Ask/PAM responses with TTL and persists runtime configuration overrides", async () => {
    let now = new Date("2026-12-05T10:00:00Z");
    const store = createStore(() => now);

    expect(await store.getIdempotentAsk(`${DEVICE_A}:idem-1`, now)).toBeNull();
    await store.setIdempotentAsk(`${DEVICE_A}:idem-1`, SAMPLE_ASK_RESULT, 60, now);
    expect(await store.getIdempotentAsk(`${DEVICE_A}:idem-1`, now)).toEqual(SAMPLE_ASK_RESULT);

    const samplePam = {
      overall: 88,
      band: "GOOD" as const,
      confidence: 0.93,
      model_version: "pam-en-cloud-1.0.0",
      words: [{ text: "cup", score: 88, phonemes: [] }],
    };
    expect(await store.getIdempotentPam(`${DEVICE_A}:pam-1`, now)).toBeNull();
    await store.setIdempotentPam(`${DEVICE_A}:pam-1`, samplePam, 60, now);
    expect(await store.getIdempotentPam(`${DEVICE_A}:pam-1`, now)).toEqual(samplePam);

    const sampleAsr = {
      text: "Xin chào",
      language: "vi" as const,
      backend_kind: "parakeet_vi" as const,
      model_version: "parakeet-ctc-0.6b-vi-v1",
      duration_ms: 320,
    };
    expect(await store.getIdempotentSpeechTranscribe(`${DEVICE_A}:asr-1`, now)).toBeNull();
    await store.setIdempotentSpeechTranscribe(`${DEVICE_A}:asr-1`, sampleAsr, 60, now);
    expect(await store.getIdempotentSpeechTranscribe(`${DEVICE_A}:asr-1`, now)).toEqual(sampleAsr);

    const sampleTts = {
      statusCode: 200 as const,
      requestHash: "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
      backendKind: "supertonic3" as const,
      modelVersion: "supertonic-3-multilang-v1",
    };
    expect(await store.getIdempotentSpeechSynthesize(`${DEVICE_A}:tts-1`, now)).toBeNull();
    await store.setIdempotentSpeechSynthesize(`${DEVICE_A}:tts-1`, sampleTts, 60, now);
    const storedTts = await store.getIdempotentSpeechSynthesize(`${DEVICE_A}:tts-1`, now);
    expect(storedTts).toEqual(sampleTts);
    expect(storedTts).not.toHaveProperty("audio_b64");

    // After TTL expires, entries are gone.
    now = new Date("2026-12-05T10:01:01Z");
    expect(await store.getIdempotentAsk(`${DEVICE_A}:idem-1`, now)).toBeNull();
    expect(await store.getIdempotentPam(`${DEVICE_A}:pam-1`, now)).toBeNull();
    expect(await store.getIdempotentSpeechTranscribe(`${DEVICE_A}:asr-1`, now)).toBeNull();
    expect(await store.getIdempotentSpeechSynthesize(`${DEVICE_A}:tts-1`, now)).toBeNull();

    // Runtime configuration persists and updates cleanly.
    expect(await store.getRuntimeConfig()).toBeNull();
    const saved = {
      updated_at_utc: "2026-12-05T10:01:01.000Z",
      config: { ...SAMPLE_CONFIG, default_daily_asks: 42 },
    };
    await store.setRuntimeConfig(saved);
    expect(await store.getRuntimeConfig()).toEqual(saved);

    // Persisted feedback and admin-config idempotency caches respect TTL.
    expect(await store.getIdempotentFeedback(`${DEVICE_A}:fb-1`, now)).toBeNull();
    await store.setIdempotentFeedback(
      `${DEVICE_A}:fb-1`,
      { feedback_id: "fb-abc", accepted: true },
      60,
      now,
    );
    expect(await store.getIdempotentFeedback(`${DEVICE_A}:fb-1`, now)).toEqual({
      feedback_id: "fb-abc",
      accepted: true,
    });

    expect(await store.getIdempotentAdminConfig("admin-cfg-1", now)).toBeNull();
    await store.setIdempotentAdminConfig("admin-cfg-1", saved, 60, now);
    expect(await store.getIdempotentAdminConfig("admin-cfg-1", now)).toEqual(saved);

    now = new Date("2026-12-05T10:02:02Z");
    expect(await store.getIdempotentFeedback(`${DEVICE_A}:fb-1`, now)).toBeNull();
    expect(await store.getIdempotentAdminConfig("admin-cfg-1", now)).toBeNull();
  });
});

describe("@wordway/cloud Redis Lua atomicity & bounded in-memory eviction", () => {
  it("executes Redis daily quotas, refunds, and sliding-window rate limits atomically via Lua EVAL without non-atomic INCR/DECR/ZADD sequences", async () => {
    const now = new Date("2026-12-05T10:00:00Z");
    const redis = new FakeRedisCommandClient(() => now);
    const store = new RedisCloudStateStore(redis);

    const ask = await store.consumeDailyAskQuota(DEVICE_A, SAMPLE_CONFIG, now);
    expect(ask.allowed).toBe(true);
    await store.refundDailyAskQuota(DEVICE_A, now);
    const pam = await store.consumeDailyPamQuota(DEVICE_A, SAMPLE_CONFIG, now);
    expect(pam.allowed).toBe(true);
    await store.refundDailyPamQuota(DEVICE_A, now);
    const rate = await store.checkRateLimit("ip:198.51.100.1", 5, 60_000, now);
    expect(rate.allowed).toBe(true);

    expect(redis.evalCalls).toHaveLength(5);
    expect(redis.directMutationCalls).toBe(0);
  });

  it("evicts oldest entries in InMemoryCloudStateStore and InMemoryAppAttestKeyStore once maxEntries is reached", async () => {
    const now = new Date("2026-12-05T10:00:00Z");
    const store = new InMemoryCloudStateStore({ maxEntries: 2 });

    await store.setIdempotentAsk("k1", SAMPLE_ASK_RESULT, 3600, now);
    await store.setIdempotentAsk("k2", SAMPLE_ASK_RESULT, 3600, now);
    await store.setIdempotentAsk("k3", SAMPLE_ASK_RESULT, 3600, now);
    expect(await store.getIdempotentAsk("k1", now)).toBeNull();
    expect(await store.getIdempotentAsk("k2", now)).toEqual(SAMPLE_ASK_RESULT);
    expect(await store.getIdempotentAsk("k3", now)).toEqual(SAMPLE_ASK_RESULT);

    await store.setIdempotentFeedback("f1", { feedback_id: "1", accepted: true }, 3600, now);
    await store.setIdempotentFeedback("f2", { feedback_id: "2", accepted: true }, 3600, now);
    await store.setIdempotentFeedback("f3", { feedback_id: "3", accepted: true }, 3600, now);
    expect(await store.getIdempotentFeedback("f1", now)).toBeNull();
    expect(await store.getIdempotentFeedback("f3", now)).toEqual({ feedback_id: "3", accepted: true });

    const keyStore = new InMemoryAppAttestKeyStore({ maxEntries: 2 });
    await keyStore.saveKeyBinding({ keyId: "key-1", deviceId: DEVICE_A, lastCounter: 1 });
    await keyStore.saveKeyBinding({ keyId: "key-2", deviceId: DEVICE_A, lastCounter: 1 });
    await keyStore.saveKeyBinding({ keyId: "key-3", deviceId: DEVICE_B, lastCounter: 1 });
    expect(await keyStore.getKeyBinding("key-1")).toBeNull();
    expect((await keyStore.getKeyBinding("key-2"))?.keyId).toBe("key-2");
    expect((await keyStore.getKeyBinding("key-3"))?.keyId).toBe("key-3");
  });
});

describe("@wordway/cloud HTTP seam with shared RedisCloudStateStore", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  async function startReplica(
    store: CloudStateStore,
    clock: () => Date,
    rateLimits?: { perIpLimit?: number; perDeviceLimit?: number; windowMs?: number },
  ): Promise<string> {
    const service = new CloudService({
      attestationVerifier: createHmacAttestationVerifier(ATTEST_SECRET),
      adminAuthVerifier: createStaticStaffBearerVerifier({
        [ADMIN_TOKEN]: { subject: "ops@wordway.app", role: "ADMIN" },
      }),
      stateStore: store,
      clock,
      ...(rateLimits ? { rateLimits } : {}),
    });
    const server = createCloudHttpServer(service, { trustProxy: true });
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    return `http://127.0.0.1:${addr.port}/api/cloud/v1`;
  }

  it("shares daily quotas, idempotency cache, and admin config overrides across two Cloud HTTP replicas via Redis", async () => {
    const now = new Date("2026-12-05T12:00:00Z");
    const sharedRedis = new FakeRedisCommandClient(() => now);
    const replica1Url = await startReplica(new RedisCloudStateStore(sharedRedis), () => now);
    const replica2Url = await startReplica(new RedisCloudStateStore(sharedRedis), () => now);

    // Admin updates config on replica 1 -> replica 2 immediately sees the new limit=1, bonus=0!
    const updateRes = await fetch(`${replica1Url}/admin/config`, {
      method: "PUT",
      headers: {
        authorization: `Bearer ${ADMIN_TOKEN}`,
        "idempotency-key": "redis-cfg-update-1",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        ...SAMPLE_CONFIG,
        default_daily_asks: 1,
        first_day_bonus_asks: 0,
      }),
    });
    expect(updateRes.status).toBe(200);

    const cfgOnReplica2 = (await (
      await fetch(`${replica2Url}/config`, {
        headers: {
          "x-device-id": DEVICE_A,
          "x-app-version": "1.0.0",
          "x-app-attestation": signTestAttestationToken(DEVICE_A, ATTEST_SECRET),
        },
      })
    ).json()) as CloudConfigResponse;
    expect(cfgOnReplica2.daily_quota.asks_limit).toBe(1);
    expect(cfgOnReplica2.daily_quota.asks_remaining).toBe(1);

    // Ask 1 hits replica 1 -> 200.
    const ask1 = await fetch(`${replica1Url}/asks`, {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "x-device-id": DEVICE_A,
        "x-app-version": "1.0.0",
        "x-app-attestation": signTestAttestationToken(DEVICE_A, ATTEST_SECRET),
        "idempotency-key": "redis-shared-idem-1",
      },
      body: JSON.stringify({
        ask_id: "ask-redis-1",
        native_language: "vi",
        target_language: "en",
        level: "A2",
        question_text: "Cái cốc là gì?",
      }),
    });
    expect(ask1.status).toBe(200);

    // Same Idempotency-Key replayed against replica 2 -> 200 from shared Redis cache without hitting quota!
    const ask1Replay = await fetch(`${replica2Url}/asks`, {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "x-device-id": DEVICE_A,
        "x-app-version": "1.0.0",
        "x-app-attestation": signTestAttestationToken(DEVICE_A, ATTEST_SECRET),
        "idempotency-key": "redis-shared-idem-1",
      },
      body: JSON.stringify({
        ask_id: "ask-redis-1",
        native_language: "vi",
        target_language: "en",
        level: "A2",
        question_text: "Cái cốc là gì?",
      }),
    });
    expect(ask1Replay.status).toBe(200);

    // New Ask 2 on replica 2 -> 429 QUOTA_EXCEEDED because quota was consumed on replica 1!
    const ask2 = await fetch(`${replica2Url}/asks`, {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "x-device-id": DEVICE_A,
        "x-app-version": "1.0.0",
        "x-app-attestation": signTestAttestationToken(DEVICE_A, ATTEST_SECRET),
        "idempotency-key": "redis-shared-idem-2",
      },
      body: JSON.stringify({
        ask_id: "ask-redis-2",
        native_language: "vi",
        target_language: "en",
        level: "A2",
        question_text: "Cái đĩa là gì?",
      }),
    });
    expect(ask2.status).toBe(429);
    const ask2Err = (await ask2.json()) as CloudErrorResponse;
    expect(ask2Err.code).toBe("QUOTA_EXCEEDED");
    expect(ask2.headers.get("retry-after")).toBeTruthy();
  });

  it("enforces sliding-window per-IP and per-device 429 RATE_LIMITED over HTTP", async () => {
    let now = new Date("2026-12-05T12:00:00.000Z");
    const store = new RedisCloudStateStore(new FakeRedisCommandClient(() => now));
    const baseUrl = await startReplica(store, () => now, {
      perIpLimit: 3,
      perDeviceLimit: 2,
      windowMs: 10_000,
    });

    const headersA = {
      "x-device-id": DEVICE_A,
      "x-app-version": "1.0.0",
      "x-app-attestation": signTestAttestationToken(DEVICE_A, ATTEST_SECRET),
      "x-forwarded-for": "198.51.100.7",
    };
    const headersB = {
      "x-device-id": DEVICE_B,
      "x-app-version": "1.0.0",
      "x-app-attestation": signTestAttestationToken(DEVICE_B, ATTEST_SECRET),
      "x-forwarded-for": "198.51.100.7",
    };

    // Device A makes 2 calls -> allowed (device limit = 2, IP count = 2).
    expect((await fetch(`${baseUrl}/config`, { headers: headersA })).status).toBe(200);
    expect((await fetch(`${baseUrl}/config`, { headers: headersA })).status).toBe(200);

    // 3rd call from Device A hits per-device rate limit -> 429 RATE_LIMITED.
    const devLimited = await fetch(`${baseUrl}/config`, { headers: headersA });
    expect(devLimited.status).toBe(429);
    const devErr = (await devLimited.json()) as CloudErrorResponse;
    expect(devErr.code).toBe("RATE_LIMITED");
    expect(devErr.retry_after_seconds).toBeGreaterThan(0);

    // Device B from same IP is now blocked by per-IP limit (3 IP requests already used).
    const ipLimited = await fetch(`${baseUrl}/config`, { headers: headersB });
    expect(ipLimited.status).toBe(429);
    const ipErr = (await ipLimited.json()) as CloudErrorResponse;
    expect(ipErr.code).toBe("RATE_LIMITED");

    // Advance past 10s sliding window -> allowed again.
    now = new Date("2026-12-05T12:00:11.000Z");
    expect((await fetch(`${baseUrl}/config`, { headers: headersB })).status).toBe(200);
  });

  it("serves /healthz 200 even when Redis is unreachable, while /readyz returns 503 until Redis ping succeeds", async () => {
    let redisHealthy = false;
    const flakyRedis = new FakeRedisCommandClient(() => new Date("2026-12-05T12:00:00Z"));
    const wrappedRedis: RedisCommandClient = {
      ...flakyRedis,
      async get(key) {
        if (!redisHealthy) throw new Error("ECONNREFUSED redis");
        return flakyRedis.get(key);
      },
      async set(key, value, options) {
        if (!redisHealthy) throw new Error("ECONNREFUSED redis");
        return flakyRedis.set(key, value, options);
      },
      async del(key) {
        return flakyRedis.del(key);
      },
      async incr(key) {
        return flakyRedis.incr(key);
      },
      async decr(key) {
        return flakyRedis.decr(key);
      },
      async expire(key, seconds) {
        return flakyRedis.expire(key, seconds);
      },
      async pexpire(key, ms) {
        return flakyRedis.pexpire(key, ms);
      },
      async zadd(key, score, member) {
        return flakyRedis.zadd(key, score, member);
      },
      async zrem(key, member) {
        return flakyRedis.zrem(key, member);
      },
      async zremrangebyscore(key, min, max) {
        return flakyRedis.zremrangebyscore(key, min, max);
      },
      async zcard(key) {
        return flakyRedis.zcard(key);
      },
      async zrangeWithScores(key, start, stop) {
        return flakyRedis.zrangeWithScores(key, start, stop);
      },
      async eval(script, keys, args) {
        if (!redisHealthy) throw new Error("ECONNREFUSED redis");
        return flakyRedis.eval(script, keys, args);
      },
      async ping() {
        if (!redisHealthy) throw new Error("ECONNREFUSED redis");
        return "PONG";
      },
      async quit() {
        return flakyRedis.quit();
      },
    };

    const store = new RedisCloudStateStore(wrappedRedis);
    expect(await store.ping()).toBe(false);
    expect(await new InMemoryCloudStateStore().ping()).toBe(true);

    const apiBase = await startReplica(store, () => new Date("2026-12-05T12:00:00Z"));
    const rootBase = apiBase.replace("/api/cloud/v1", "");

    // /healthz MUST return 200 even when Redis is completely down (never hits getRuntimeConfig())
    const healthDown = await fetch(`${rootBase}/healthz`);
    expect(healthDown.status).toBe(200);
    expect(await healthDown.json()).toMatchObject({ status: "ok", service: "wordway-cloud" });

    // /readyz MUST return 503 when Redis ping fails
    const readyDown = await fetch(`${rootBase}/readyz`);
    expect(readyDown.status).toBe(503);
    expect(await readyDown.json()).toMatchObject({ status: "not_ready", service: "wordway-cloud" });

    // Once Redis recovers, /readyz returns 200
    redisHealthy = true;
    expect(await store.ping()).toBe(true);
    const readyUp = await fetch(`${rootBase}/readyz`);
    expect(readyUp.status).toBe(200);
    expect(await readyUp.json()).toMatchObject({ status: "ready", service: "wordway-cloud" });
  });
});
