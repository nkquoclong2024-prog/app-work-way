import type { Server } from "node:http";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { createHttpWorkerBackend } from "./inference.js";
import { createHmacAttestationVerifier, createStaticAdminBearerVerifier } from "./security.js";
import { createCloudHttpServer } from "./server.js";
import { CloudService } from "./service.js";

export interface CloudEnvConfig {
  readonly port: number;
  readonly host: string;
  readonly attestationSecret: string;
  readonly adminToken: string;
  readonly inferenceWorkerUrl?: string;
}

export function parseCloudEnv(env: NodeJS.ProcessEnv = process.env): CloudEnvConfig {
  const port = Number.parseInt(env["PORT"] ?? "8081", 10);
  if (!Number.isInteger(port) || port < 0 || port > 65535) {
    throw new Error(`Invalid Cloud PORT: ${env["PORT"] ?? ""}`);
  }
  const attestationSecret = env["WORDWAY_ATTESTATION_SECRET"]?.trim();
  if (!attestationSecret) {
    throw new Error("WORDWAY_ATTESTATION_SECRET is required to boot @wordway/cloud");
  }
  const adminToken = env["WORDWAY_ADMIN_SSO_TOKEN"]?.trim();
  if (!adminToken) {
    throw new Error("WORDWAY_ADMIN_SSO_TOKEN is required to boot @wordway/cloud");
  }
  const workerUrl = env["WORDWAY_INFERENCE_URL"]?.trim();
  return {
    port,
    host: env["HOST"]?.trim() || "0.0.0.0",
    attestationSecret,
    adminToken,
    ...(workerUrl ? { inferenceWorkerUrl: workerUrl } : {}),
  };
}

export function buildCloudServiceFromEnv(env: NodeJS.ProcessEnv = process.env): CloudService {
  const cfg = parseCloudEnv(env);
  return new CloudService({
    attestationVerifier: createHmacAttestationVerifier(cfg.attestationSecret),
    adminAuthVerifier: createStaticAdminBearerVerifier({
      [cfg.adminToken]: { subject: "ops@wordway.app", role: "ADMIN" },
    }),
    ...(cfg.inferenceWorkerUrl
      ? { inferenceBackend: createHttpWorkerBackend(cfg.inferenceWorkerUrl) }
      : {}),
  });
}

export function startCloudServerFromEnv(env: NodeJS.ProcessEnv = process.env): Server {
  const cfg = parseCloudEnv(env);
  const service = buildCloudServiceFromEnv(env);
  const server = createCloudHttpServer(service);
  server.listen(cfg.port, cfg.host);
  return server;
}

const isDirectRun =
  typeof process.argv[1] === "string" &&
  import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;

if (isDirectRun) {
  const cfg = parseCloudEnv(process.env);
  const server = startCloudServerFromEnv(process.env);
  const shutdown = (): void => {
    server.close(() => process.exit(0));
  };
  process.on("SIGINT", shutdown);
  process.on("SIGTERM", shutdown);
  process.stdout.write(`wordway-cloud listening on http://${cfg.host}:${cfg.port}/api/cloud/v1\n`);
}
