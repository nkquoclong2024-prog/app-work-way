import type { Server } from "node:http";
import path from "node:path";
import { pathToFileURL } from "node:url";
import {
  assertProductionCloudEnv,
  buildCloudServiceFromEnv,
  isPlaceholderEnvValue,
  isProductionRuntimeEnv,
} from "@wordway/cloud";
import { initializeMomentsServiceFromEnv } from "@wordway/moments";
import { createOidcStaffAuthVerifierFromEnv } from "@wordway/server-auth";
import { createAdminWebServer } from "./index.js";

export interface AdminWebEnvConfig {
  readonly port: number;
  readonly host: string;
}

function isValidHttpUrl(raw: string): boolean {
  try {
    const parsed = new URL(raw);
    return parsed.protocol === "http:" || parsed.protocol === "https:";
  } catch {
    return false;
  }
}

function isPlaceholderStorageOrDbValue(raw: string): boolean {
  const lower = raw.trim().toLowerCase();
  if (!lower) return true;
  return isPlaceholderEnvValue(raw) || lower === "minioadmin" || lower.includes("changeme");
}

function validateProductionDatabaseUrl(raw: string | undefined): string | null {
  const trimmed = raw?.trim() ?? "";
  if (!trimmed) {
    return "DATABASE_URL is required";
  }
  if (!/^postgres(?:ql)?:\/\//i.test(trimmed)) {
    return "DATABASE_URL must be a valid postgres:// or postgresql:// connection string";
  }
  if (isPlaceholderStorageOrDbValue(trimmed)) {
    return "DATABASE_URL must not use dev placeholders";
  }
  try {
    const parsed = new URL(trimmed);
    if (
      (parsed.username && isPlaceholderStorageOrDbValue(parsed.username)) ||
      (parsed.password && isPlaceholderStorageOrDbValue(parsed.password))
    ) {
      return "DATABASE_URL credentials must not use dev placeholders";
    }
  } catch {
    return "DATABASE_URL is not a valid PostgreSQL URL";
  }
  return null;
}

/**
 * Fail-fast production boot guard for `@wordway/admin-web`.
 * Enforces all Cloud production invariants (`REDIS_URL`, `WORDWAY_INFERENCE_URL`,
 * Play Integrity / App Attest, OIDC JWKS), Moments Postgres + S3/R2 persistence config
 * (`DATABASE_URL`, `WORDWAY_S3_*`, `WORDWAY_PUBLIC_BASE_URL`), and blocks leftover
 * `dev-...` / `minioadmin` placeholder values.
 */
export function assertProductionAdminWebEnv(env: NodeJS.ProcessEnv = process.env): void {
  if (!isProductionRuntimeEnv(env)) {
    return;
  }

  assertProductionCloudEnv(env);

  const errors: string[] = [];

  const dbErr = validateProductionDatabaseUrl(env["DATABASE_URL"]);
  if (dbErr) {
    errors.push(dbErr);
  }

  const s3Endpoint = env["WORDWAY_S3_ENDPOINT"]?.trim() ?? "";
  if (!s3Endpoint || isPlaceholderStorageOrDbValue(s3Endpoint) || !isValidHttpUrl(s3Endpoint)) {
    errors.push("WORDWAY_S3_ENDPOINT must be a valid non-dev http(s):// S3/R2 endpoint URL");
  }

  const s3Bucket = env["WORDWAY_S3_BUCKET"]?.trim() ?? "";
  if (!s3Bucket || isPlaceholderStorageOrDbValue(s3Bucket)) {
    errors.push("WORDWAY_S3_BUCKET is required and cannot be a dev placeholder");
  }

  const s3AccessKeyId = env["WORDWAY_S3_ACCESS_KEY_ID"]?.trim() ?? "";
  if (!s3AccessKeyId || isPlaceholderStorageOrDbValue(s3AccessKeyId)) {
    errors.push("WORDWAY_S3_ACCESS_KEY_ID is required and cannot be a dev or minioadmin placeholder");
  }

  const s3SecretAccessKey = env["WORDWAY_S3_SECRET_ACCESS_KEY"]?.trim() ?? "";
  if (!s3SecretAccessKey || isPlaceholderStorageOrDbValue(s3SecretAccessKey)) {
    errors.push(
      "WORDWAY_S3_SECRET_ACCESS_KEY is required and cannot be a dev or minioadmin placeholder",
    );
  }

  const publicBaseUrl = env["WORDWAY_PUBLIC_BASE_URL"]?.trim() ?? "";
  if (!publicBaseUrl || isPlaceholderStorageOrDbValue(publicBaseUrl) || !isValidHttpUrl(publicBaseUrl)) {
    errors.push("WORDWAY_PUBLIC_BASE_URL must be a valid non-dev http(s):// CDN URL");
  }

  const leftoverModToken = env["WORDWAY_MODERATOR_SSO_TOKEN"]?.trim();
  if (leftoverModToken && isPlaceholderEnvValue(leftoverModToken)) {
    errors.push(
      "WORDWAY_MODERATOR_SSO_TOKEN contains a dev placeholder; use OIDC/JWKS in production",
    );
  }

  if (errors.length > 0) {
    throw new Error(
      `Production startup guard failed for @wordway/admin-web (NODE_ENV=production or WORDWAY_ENV=production): ${errors.join("; ")}`,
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

function listenServer(server: Server, port: number, host: string): Promise<void> {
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

export async function startAdminWebServerFromEnv(
  env: NodeJS.ProcessEnv = process.env,
): Promise<Server> {
  const cfg = parseAdminWebEnv(env);
  const sharedOidcVerifier = createOidcStaffAuthVerifierFromEnv(env);
  const cloudService = buildCloudServiceFromEnv(env, {
    ...(sharedOidcVerifier ? { adminAuthVerifier: sharedOidcVerifier } : {}),
  });
  const momentsRuntime = await initializeMomentsServiceFromEnv(env, {
    skipLearnerAuthCheck: true,
    ...(sharedOidcVerifier ? { moderatorAuthVerifier: sharedOidcVerifier } : {}),
  });

  const server = createAdminWebServer(cloudService, momentsRuntime.service);

  server.on("close", () => {
    void cloudService.close();
    void momentsRuntime.close();
  });
  try {
    await listenServer(server, cfg.port, cfg.host);
  } catch (err: unknown) {
    await Promise.allSettled([cloudService.close(), momentsRuntime.close()]);
    throw err;
  }
  return server;
}

const isDirectRun =
  typeof process.argv[1] === "string" &&
  import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;

if (isDirectRun) {
  void (async () => {
    const cfg = parseAdminWebEnv(process.env);
    const server = await startAdminWebServerFromEnv(process.env);
    const shutdown = (): void => {
      server.close(() => process.exit(0));
    };
    process.on("SIGINT", shutdown);
    process.on("SIGTERM", shutdown);
    process.stdout.write(`wordway-admin-web listening on http://${cfg.host}:${cfg.port}\n`);
  })().catch((err: unknown) => {
    process.stderr.write(`${err instanceof Error ? err.message : String(err)}\n`);
    process.exit(1);
  });
}
