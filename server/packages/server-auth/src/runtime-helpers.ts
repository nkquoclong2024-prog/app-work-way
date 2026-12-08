import type { IncomingMessage, Server } from "node:http";

export const DEFAULT_MAX_IN_MEMORY_ENTRIES = 10_000;

export interface ClientIpOptions {
  readonly trustProxy?: boolean;
  readonly trustedProxyHops?: number;
}

const PLACEHOLDER_PATTERNS: readonly RegExp[] = [
  /^dev[-_]/i,
  /^wordway[-_]dev[-_]/i,
  /wordway[-_]local[-_]/i,
  /change[-_]in[-_]prod/i,
  /^(?:admin|mod)-dev-token$/i,
  /^(?:placeholder|replace[-_]me)/i,
  /replace[-_]with[-_]/i,
  /changeme/i,
  /^minioadmin$/i,
];

export function isProductionRuntimeEnv(env: NodeJS.ProcessEnv = process.env): boolean {
  return (
    (env["NODE_ENV"] ?? "").trim().toLowerCase() === "production" ||
    (env["WORDWAY_ENV"] ?? "").trim().toLowerCase() === "production"
  );
}

export function isPlaceholderEnvValue(value: string): boolean {
  const trimmed = value.trim();
  if (!trimmed) {
    return true;
  }
  return PLACEHOLDER_PATTERNS.some((pattern) => pattern.test(trimmed));
}

export function isValidHttpUrl(raw: string): boolean {
  try {
    const parsed = new URL(raw);
    return parsed.protocol === "http:" || parsed.protocol === "https:";
  } catch {
    return false;
  }
}

export function parseCsvList(raw: string | undefined): readonly string[] | undefined {
  if (!raw) {
    return undefined;
  }
  const items = raw
    .split(",")
    .map((item) => item.trim())
    .filter((item) => item.length > 0);
  return items.length > 0 ? items : undefined;
}

function readHeaderValue(req: IncomingMessage, name: string): string | undefined {
  const raw = req.headers[name.toLowerCase()];
  if (Array.isArray(raw)) {
    return raw[0];
  }
  return typeof raw === "string" ? raw : undefined;
}

export function extractClientIp(
  req: IncomingMessage,
  options: ClientIpOptions = {},
): string | undefined {
  if (options.trustProxy) {
    const forwarded = readHeaderValue(req, "x-forwarded-for");
    if (forwarded) {
      const parts = forwarded
        .split(",")
        .map((part) => part.trim())
        .filter((part) => part.length > 0);
      if (parts.length > 0) {
        const hops =
          options.trustedProxyHops !== undefined &&
          Number.isInteger(options.trustedProxyHops) &&
          options.trustedProxyHops > 0
            ? options.trustedProxyHops
            : 1;
        const idx = Math.max(0, parts.length - hops);
        const selected = parts[idx];
        if (selected) {
          return selected;
        }
      }
    }
  }
  const remote = req.socket.remoteAddress?.trim();
  return remote || undefined;
}

export function listenServer(server: Server, port: number, host: string): Promise<void> {
  return new Promise<void>((resolve, reject) => {
    const onError = (err: Error): void => {
      server.off("listening", onListening);
      reject(err);
    };
    const onListening = (): void => {
      server.off("error", onError);
      resolve();
    };
    server.once("error", onError);
    server.once("listening", onListening);
    server.listen(port, host);
  });
}

export function resolveMaxEntries(
  maxEntries: number | undefined,
  defaultMax: number = DEFAULT_MAX_IN_MEMORY_ENTRIES,
): number {
  return maxEntries !== undefined && Number.isInteger(maxEntries) && maxEntries > 0
    ? maxEntries
    : defaultMax;
}

export function setBoundedEntry<K, V>(
  map: Map<K, V>,
  key: K,
  value: V,
  maxEntries: number,
): void {
  if (map.has(key)) {
    map.delete(key);
  } else {
    while (map.size >= maxEntries) {
      const oldestKey = map.keys().next().value;
      if (oldestKey === undefined) {
        break;
      }
      map.delete(oldestKey);
    }
  }
  map.set(key, value);
}

export function pushBoundedEntry<T>(list: T[], value: T, maxEntries: number): void {
  while (list.length >= maxEntries) {
    list.shift();
  }
  list.push(value);
}

export const REDIS_SLIDING_RATE_LIMIT_LUA = `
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
