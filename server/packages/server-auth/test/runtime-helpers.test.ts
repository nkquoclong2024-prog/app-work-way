import { createServer } from "node:http";
import type { IncomingMessage } from "node:http";
import { describe, expect, it } from "vitest";
import {
  extractClientIp,
  isPlaceholderEnvValue,
  isProductionRuntimeEnv,
  isValidHttpUrl,
  listenServer,
  parseCsvList,
  pushBoundedEntry,
  resolveMaxEntries,
  setBoundedEntry,
} from "../src/index.js";

function fakeRequest(
  headers: Record<string, string | string[] | undefined>,
  remoteAddress?: string,
): IncomingMessage {
  return {
    headers,
    socket: { remoteAddress },
  } as IncomingMessage;
}

describe("@wordway/server-auth shared runtime helpers", () => {
  it("extracts client IP safely with and without trusted proxy hops", () => {
    const req = fakeRequest(
      { "x-forwarded-for": "203.0.113.9, 198.51.100.2, 10.0.0.1" },
      "127.0.0.1",
    );
    expect(extractClientIp(req, { trustProxy: false })).toBe("127.0.0.1");
    expect(extractClientIp(req, { trustProxy: true, trustedProxyHops: 1 })).toBe("10.0.0.1");
    expect(extractClientIp(req, { trustProxy: true, trustedProxyHops: 2 })).toBe("198.51.100.2");
  });

  it("evicts oldest map and list entries when bounded capacity is reached", () => {
    expect(resolveMaxEntries(undefined)).toBe(10_000);
    expect(resolveMaxEntries(0)).toBe(10_000);
    expect(resolveMaxEntries(2)).toBe(2);

    const map = new Map<string, number>();
    setBoundedEntry(map, "a", 1, 2);
    setBoundedEntry(map, "b", 2, 2);
    setBoundedEntry(map, "a", 10, 2);
    setBoundedEntry(map, "c", 3, 2);
    expect([...map.entries()]).toEqual([
      ["a", 10],
      ["c", 3],
    ]);

    const list: string[] = [];
    pushBoundedEntry(list, "first", 2);
    pushBoundedEntry(list, "second", 2);
    pushBoundedEntry(list, "third", 2);
    expect(list).toEqual(["second", "third"]);
  });

  it("detects production runtime env, placeholders, HTTP URLs, and CSV lists", () => {
    expect(isProductionRuntimeEnv({ NODE_ENV: "production" })).toBe(true);
    expect(isProductionRuntimeEnv({ WORDWAY_ENV: "production" })).toBe(true);
    expect(isProductionRuntimeEnv({ NODE_ENV: "development" })).toBe(false);

    expect(isPlaceholderEnvValue("dev-secret")).toBe(true);
    expect(isPlaceholderEnvValue("wordway-local-pg-pass")).toBe(true);
    expect(isPlaceholderEnvValue("replace-with-token")).toBe(true);
    expect(isPlaceholderEnvValue("minioadmin")).toBe(true);
    expect(isPlaceholderEnvValue("prod_9f8e7d6c5b4a3210")).toBe(false);

    expect(isValidHttpUrl("https://api.wordway.app")).toBe(true);
    expect(isValidHttpUrl("ftp://api.wordway.app")).toBe(false);
    expect(parseCsvList(" admin , moderator , ")).toEqual(["admin", "moderator"]);
    expect(parseCsvList("   ")).toBeUndefined();
  });

  it("awaits server listening and rejects bind errors cleanly", async () => {
    const first = createServer((_req, res) => res.end("ok"));
    await listenServer(first, 0, "127.0.0.1");
    const addr = first.address();
    expect(addr && typeof addr === "object").toBe(true);
    const port = typeof addr === "object" && addr ? addr.port : 0;

    const second = createServer((_req, res) => res.end("dup"));
    await expect(listenServer(second, port, "127.0.0.1")).rejects.toThrow();

    await new Promise<void>((resolve) => first.close(() => resolve()));
  });
});
