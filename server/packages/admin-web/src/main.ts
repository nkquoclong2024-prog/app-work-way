import type { Server } from "node:http";
import path from "node:path";
import { pathToFileURL } from "node:url";
import {
  assertProductionCloudEnv,
  buildCloudServiceFromEnv,
  createOidcVerifierFromEnv,
  isPlaceholderEnvValue,
} from "@wordway/cloud";
import {
  buildMomentsServiceFromEnv,
  createPgSqlExecutor,
  MomentsService,
  PostgresMomentsRepository,
  S3CompatibleObjectStorage,
  type MomentsRepository,
  type ObjectStorageAdapter,
  type SqlExecutor,
} from "@wordway/moments";
import { createAdminWebServer, createOidcModeratorBridge } from "./index.js";

export interface AdminWebEnvConfig {
  readonly port: number;
  readonly host: string;
}

/**
 * Fail-fast production boot guard for `@wordway/admin-web`.
 * Enforces all Cloud production invariants (`REDIS_URL`, `WORDWAY_INFERENCE_URL`,
 * Play Integrity / App Attest, OIDC JWKS) and blocks leftover `dev-...` moderator tokens.
 */
export function assertProductionAdminWebEnv(env: NodeJS.ProcessEnv = process.env): void {
  const nodeEnv = (env["NODE_ENV"] ?? "").trim().toLowerCase();
  if (nodeEnv !== "production") {
    return;
  }

  assertProductionCloudEnv(env);

  const leftoverModToken = env["WORDWAY_MODERATOR_SSO_TOKEN"]?.trim();
  if (leftoverModToken && isPlaceholderEnvValue(leftoverModToken)) {
    throw new Error(
      "Production startup guard failed for @wordway/admin-web (NODE_ENV=production): WORDWAY_MODERATOR_SSO_TOKEN contains a dev placeholder; use OIDC/JWKS in production",
    );
  }
}

export function parseAdminWebEnv(env: NodeJS.ProcessEnv = process.env): AdminWebEnvConfig {
  assertProductionAdminWebEnv(env);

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
  const oidcVerifier = createOidcVerifierFromEnv(env);

  let server: Server;
  let momentsSql: SqlExecutor | undefined;
  if (oidcVerifier) {
    const bridge = createOidcModeratorBridge();
    const databaseUrl = env["DATABASE_URL"]?.trim();
    let repository: MomentsRepository | undefined;
    if (databaseUrl) {
      momentsSql = createPgSqlExecutor(databaseUrl);
      repository = new PostgresMomentsRepository(momentsSql);
    }
    const publicBaseUrl = env["WORDWAY_PUBLIC_BASE_URL"]?.trim() || "https://cdn.wordway.app";
    const s3Endpoint = env["WORDWAY_S3_ENDPOINT"]?.trim();
    const s3Bucket = env["WORDWAY_S3_BUCKET"]?.trim();
    const s3AccessKeyId = env["WORDWAY_S3_ACCESS_KEY_ID"]?.trim();
    const s3SecretAccessKey = env["WORDWAY_S3_SECRET_ACCESS_KEY"]?.trim();
    const objectStorage: ObjectStorageAdapter | undefined =
      s3Endpoint && s3Bucket && s3AccessKeyId && s3SecretAccessKey
        ? new S3CompatibleObjectStorage({
            endpoint: s3Endpoint,
            bucket: s3Bucket,
            region: env["WORDWAY_S3_REGION"]?.trim() || "auto",
            accessKeyId: s3AccessKeyId,
            secretAccessKey: s3SecretAccessKey,
            publicBaseUrl,
          })
        : undefined;
    const momentsService = new MomentsService({
      ...(repository ? { repository } : {}),
      ...(objectStorage ? { objectStorage } : {}),
      publicBaseUrl,
      includeOfficialSeeds:
        (env["WORDWAY_INCLUDE_OFFICIAL_SEEDS"] ?? "true").toLowerCase() !== "false",
      moderatorAuthVerifier: bridge.moderatorAuthVerifier,
    });
    server = createAdminWebServer(cloudService, momentsService, {
      moderationAuthVerifier: oidcVerifier,
      resolveMomentsAuthHeader: bridge.resolveMomentsAuthHeader,
    });
  } else {
    const momentsService = buildMomentsServiceFromEnv(env);
    server = createAdminWebServer(cloudService, momentsService);
  }

  server.on("close", () => {
    void cloudService.close();
    if (momentsSql?.close) {
      void momentsSql.close();
    }
  });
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
