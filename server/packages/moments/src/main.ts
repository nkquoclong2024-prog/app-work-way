import type { Server } from "node:http";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { createStaticModeratorBearerVerifier } from "./security.js";
import { createMomentsHttpServer } from "./server.js";
import { MomentsService } from "./service.js";

export interface MomentsEnvConfig {
  readonly port: number;
  readonly host: string;
  readonly moderatorToken: string;
  readonly publicBaseUrl: string;
  readonly includeOfficialSeeds: boolean;
}

export function parseMomentsEnv(env: NodeJS.ProcessEnv = process.env): MomentsEnvConfig {
  const port = Number.parseInt(env["PORT"] ?? "8082", 10);
  if (!Number.isInteger(port) || port < 0 || port > 65535) {
    throw new Error(`Invalid Moments PORT: ${env["PORT"] ?? ""}`);
  }
  const moderatorToken = env["WORDWAY_MODERATOR_SSO_TOKEN"]?.trim();
  if (!moderatorToken) {
    throw new Error("WORDWAY_MODERATOR_SSO_TOKEN is required to boot @wordway/moments");
  }
  return {
    port,
    host: env["HOST"]?.trim() || "0.0.0.0",
    moderatorToken,
    publicBaseUrl: env["WORDWAY_PUBLIC_BASE_URL"]?.trim() || "https://cdn.wordway.app",
    includeOfficialSeeds: (env["WORDWAY_INCLUDE_OFFICIAL_SEEDS"] ?? "true").toLowerCase() !== "false",
  };
}

export function buildMomentsServiceFromEnv(env: NodeJS.ProcessEnv = process.env): MomentsService {
  const cfg = parseMomentsEnv(env);
  return new MomentsService({
    publicBaseUrl: cfg.publicBaseUrl,
    includeOfficialSeeds: cfg.includeOfficialSeeds,
    moderatorAuthVerifier: createStaticModeratorBearerVerifier({
      [cfg.moderatorToken]: { subject: "moderator@wordway.app", role: "MODERATOR" },
    }),
  });
}

export function startMomentsServerFromEnv(env: NodeJS.ProcessEnv = process.env): Server {
  const cfg = parseMomentsEnv(env);
  const service = buildMomentsServiceFromEnv(env);
  const server = createMomentsHttpServer(service);
  server.listen(cfg.port, cfg.host);
  return server;
}

const isDirectRun =
  typeof process.argv[1] === "string" &&
  import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;

if (isDirectRun) {
  const cfg = parseMomentsEnv(process.env);
  const server = startMomentsServerFromEnv(process.env);
  const shutdown = (): void => {
    server.close(() => process.exit(0));
  };
  process.on("SIGINT", shutdown);
  process.on("SIGTERM", shutdown);
  process.stdout.write(`wordway-moments listening on http://${cfg.host}:${cfg.port}/api/moments/v1\n`);
}
