import type { Server } from "node:http";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { buildCloudServiceFromEnv } from "@wordway/cloud";
import { buildMomentsServiceFromEnv } from "@wordway/moments";
import { createAdminWebServer } from "./index.js";

export interface AdminWebEnvConfig {
  readonly port: number;
  readonly host: string;
}

export function parseAdminWebEnv(env: NodeJS.ProcessEnv = process.env): AdminWebEnvConfig {
  const port = Number.parseInt(env["PORT"] ?? "8083", 10);
  if (!Number.isInteger(port) || port < 0 || port > 65535) {
    throw new Error(`Invalid Admin-Web PORT: ${env["PORT"] ?? ""}`);
  }
  return {
    port,
    host: env["HOST"]?.trim() || "127.0.0.1",
  };
}

export function startAdminWebServerFromEnv(env: NodeJS.ProcessEnv = process.env): Server {
  const cfg = parseAdminWebEnv(env);
  const cloudService = buildCloudServiceFromEnv(env);
  const momentsService = buildMomentsServiceFromEnv(env);
  const server = createAdminWebServer(cloudService, momentsService);
  server.listen(cfg.port, cfg.host);
  return server;
}

const isDirectRun =
  typeof process.argv[1] === "string" &&
  import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;

if (isDirectRun) {
  const cfg = parseAdminWebEnv(process.env);
  const server = startAdminWebServerFromEnv(process.env);
  const shutdown = (): void => {
    server.close(() => process.exit(0));
  };
  process.on("SIGINT", shutdown);
  process.on("SIGTERM", shutdown);
  process.stdout.write(`wordway-admin-web listening on http://${cfg.host}:${cfg.port}\n`);
}
