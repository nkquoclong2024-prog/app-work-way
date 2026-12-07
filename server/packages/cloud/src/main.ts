import type { Server } from "node:http";
import path from "node:path";
import { pathToFileURL } from "node:url";
import {
  createStaticStaffBearerVerifier,
  OidcJwksStaffAuthVerifier,
  parseGoogleServiceAccount,
  parseJwksJson,
} from "@wordway/server-auth";
import type { JsonWebKeySet, StaffAuthVerifier } from "@wordway/server-auth";
import { createHttpWorkerBackend } from "./inference.js";
import {
  AppAttestVerifier,
  CompositeAttestationVerifier,
  createHmacAttestationVerifier,
  PlayIntegrityAttestationVerifier,
} from "./security.js";
import type { AppAttestationVerifier } from "./security.js";
import { createCloudHttpServer } from "./server.js";
import { CloudService } from "./service.js";
import type { CloudRateLimitConfig, CloudServiceOptions } from "./service.js";
import {
  createIoRedisCommandClient,
  InMemoryAppAttestKeyStore,
  InMemoryCloudStateStore,
  RedisAppAttestKeyStore,
  RedisCloudStateStore,
} from "./state-store.js";
import type {
  AppAttestKeyStore,
  CloudStateStore,
  RedisCommandClient,
} from "./state-store.js";

export interface PlayIntegrityEnvConfig {
  readonly packageName: string;
  readonly accessToken?: string;
  readonly serviceAccountJson?: string;
  readonly allowedCertificateSha256Digests?: readonly string[];
}

export interface AppAttestEnvConfig {
  readonly teamId: string;
  readonly bundleId: string;
}

export interface OidcEnvConfig {
  readonly issuer: string;
  readonly audience: readonly string[];
  readonly jwksUri?: string;
  readonly staticJwks?: JsonWebKeySet;
  readonly roleClaim?: string;
  readonly adminRoles?: readonly string[];
  readonly moderatorRoles?: readonly string[];
}

export interface CloudEnvConfig {
  readonly nodeEnv: string;
  readonly port: number;
  readonly host: string;
  readonly trustProxy: boolean;
  readonly trustedProxyHops?: number;
  readonly redisUrl?: string;
  readonly attestationSecret?: string;
  readonly adminToken?: string;
  readonly inferenceWorkerUrl?: string;
  readonly playIntegrity?: PlayIntegrityEnvConfig;
  readonly appAttest?: AppAttestEnvConfig;
  readonly oidc?: OidcEnvConfig;
  readonly rateLimits?: Partial<CloudRateLimitConfig>;
}

const PLACEHOLDER_PATTERNS: readonly RegExp[] = [
  /^dev[-_]/i,
  /^wordway[-_]dev[-_]/i,
  /wordway[-_]local[-_]/i,
  /change[-_]in[-_]prod/i,
  /^(?:admin|mod)-dev-token$/i,
  /^(?:placeholder|replace[-_]me)/i,
  /replace[-_]with[-_]/i,
];

export function isProductionRuntimeEnv(env: NodeJS.ProcessEnv = process.env): boolean {
  return (
    (env["NODE_ENV"] ?? "").trim().toLowerCase() === "production" ||
    (env["WORDWAY_ENV"] ?? "").trim().toLowerCase() === "production"
  );
}

export function isPlaceholderEnvValue(value: string): boolean {
  const trimmed = value.trim();
  if (!trimmed) return true;
  return PLACEHOLDER_PATTERNS.some((pattern) => pattern.test(trimmed));
}

function isValidHttpUrl(raw: string): boolean {
  try {
    const parsed = new URL(raw);
    return parsed.protocol === "http:" || parsed.protocol === "https:";
  } catch {
    return false;
  }
}

function isValidRedisUrl(raw: string): boolean {
  try {
    const parsed = new URL(raw);
    return parsed.protocol === "redis:" || parsed.protocol === "rediss:";
  } catch {
    return false;
  }
}

function parseCsvList(raw: string | undefined): readonly string[] | undefined {
  if (!raw) return undefined;
  const items = raw
    .split(",")
    .map((item) => item.trim())
    .filter((item) => item.length > 0);
  return items.length > 0 ? items : undefined;
}

function parsePositiveInt(raw: string | undefined): number | undefined {
  if (!raw?.trim()) return undefined;
  const parsed = Number.parseInt(raw.trim(), 10);
  return Number.isInteger(parsed) && parsed > 0 ? parsed : undefined;
}

/**
 * Fail-fast production boot guard for `@wordway/cloud`.
 * When `NODE_ENV=production` or `WORDWAY_ENV=production` (ADR-0006), refuses startup if
 * `REDIS_URL`, `WORDWAY_INFERENCE_URL`, Google Play Integrity, Apple App Attest, or OIDC JWKS
 * configuration is missing, invalid, or still uses placeholder values.
 */
export function assertProductionCloudEnv(env: NodeJS.ProcessEnv = process.env): void {
  if (!isProductionRuntimeEnv(env)) {
    return;
  }

  const errors: string[] = [];

  const redisUrl = env["REDIS_URL"]?.trim() ?? "";
  if (!redisUrl) {
    errors.push("REDIS_URL is required");
  } else if (isPlaceholderEnvValue(redisUrl) || !isValidRedisUrl(redisUrl)) {
    errors.push("REDIS_URL must be a valid redis:// or rediss:// URL (no dev placeholders)");
  } else {
    const parsedRedis = new URL(redisUrl);
    if (
      (parsedRedis.username && isPlaceholderEnvValue(parsedRedis.username)) ||
      (parsedRedis.password && isPlaceholderEnvValue(parsedRedis.password))
    ) {
      errors.push("REDIS_URL credentials must not use dev placeholders");
    }
  }

  const inferenceUrl = env["WORDWAY_INFERENCE_URL"]?.trim() ?? "";
  if (!inferenceUrl) {
    errors.push("WORDWAY_INFERENCE_URL is required");
  } else if (isPlaceholderEnvValue(inferenceUrl) || !isValidHttpUrl(inferenceUrl)) {
    errors.push("WORDWAY_INFERENCE_URL must be a valid http(s):// URL (no dev placeholders)");
  }

  const playPackage = env["WORDWAY_PLAY_INTEGRITY_PACKAGE_NAME"]?.trim() ?? "";
  if (!playPackage || isPlaceholderEnvValue(playPackage)) {
    errors.push("WORDWAY_PLAY_INTEGRITY_PACKAGE_NAME is required and cannot be a dev placeholder");
  }

  const playAccessToken = env["WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN"]?.trim() ?? "";
  const playServiceAccountJson = env["WORDWAY_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON"]?.trim() ?? "";
  if (!playAccessToken && !playServiceAccountJson) {
    errors.push(
      "WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN (or WORDWAY_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON) is required and cannot be a dev placeholder",
    );
  } else {
    if (playAccessToken) {
      if (isPlaceholderEnvValue(playAccessToken)) {
        errors.push("WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN cannot be a dev placeholder");
      } else if (playAccessToken.startsWith("{")) {
        errors.push(
          "WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN must be an OAuth2 access token, not raw service account JSON (use WORDWAY_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON)",
        );
      }
    }
    if (playServiceAccountJson) {
      if (isPlaceholderEnvValue(playServiceAccountJson)) {
        errors.push("WORDWAY_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON cannot be a dev placeholder");
      } else {
        try {
          parseGoogleServiceAccount(playServiceAccountJson);
        } catch {
          errors.push(
            "WORDWAY_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON must be valid JSON containing client_email and private_key",
          );
        }
      }
    }
  }

  const teamId = env["WORDWAY_APP_ATTEST_TEAM_ID"]?.trim() ?? "";
  if (!teamId || isPlaceholderEnvValue(teamId)) {
    errors.push("WORDWAY_APP_ATTEST_TEAM_ID is required and cannot be a dev placeholder");
  }

  const bundleId = env["WORDWAY_APP_ATTEST_BUNDLE_ID"]?.trim() ?? "";
  if (!bundleId || isPlaceholderEnvValue(bundleId)) {
    errors.push("WORDWAY_APP_ATTEST_BUNDLE_ID is required and cannot be a dev placeholder");
  }

  const oidcIssuer = env["WORDWAY_OIDC_ISSUER"]?.trim() ?? "";
  if (!oidcIssuer || isPlaceholderEnvValue(oidcIssuer) || !isValidHttpUrl(oidcIssuer)) {
    errors.push("WORDWAY_OIDC_ISSUER must be a valid http(s):// issuer URL");
  }

  const oidcAudience = env["WORDWAY_OIDC_AUDIENCE"]?.trim() ?? "";
  if (!oidcAudience || isPlaceholderEnvValue(oidcAudience)) {
    errors.push("WORDWAY_OIDC_AUDIENCE is required and cannot be a dev placeholder");
  }

  const jwksUrl = env["WORDWAY_OIDC_JWKS_URL"]?.trim() ?? "";
  const jwksJson = env["WORDWAY_OIDC_JWKS_JSON"]?.trim() ?? "";
  if (!jwksUrl && !jwksJson) {
    errors.push("WORDWAY_OIDC_JWKS_URL (or WORDWAY_OIDC_JWKS_JSON) is required");
  } else {
    if (jwksUrl && (isPlaceholderEnvValue(jwksUrl) || !isValidHttpUrl(jwksUrl))) {
      errors.push("WORDWAY_OIDC_JWKS_URL must be a valid http(s):// URL");
    }
    if (jwksJson && !parseJwksJson(jwksJson)) {
      errors.push("WORDWAY_OIDC_JWKS_JSON must be a valid JWKS JSON object with a non-empty keys array");
    }
  }

  const leftoverAttestSecret = env["WORDWAY_ATTESTATION_SECRET"]?.trim();
  if (leftoverAttestSecret && isPlaceholderEnvValue(leftoverAttestSecret)) {
    errors.push(
      "WORDWAY_ATTESTATION_SECRET contains a dev placeholder; remove dev HMAC secrets in production",
    );
  }

  const leftoverAdminToken = env["WORDWAY_ADMIN_SSO_TOKEN"]?.trim();
  if (leftoverAdminToken && isPlaceholderEnvValue(leftoverAdminToken)) {
    errors.push(
      "WORDWAY_ADMIN_SSO_TOKEN contains a dev placeholder; remove static dev tokens in production",
    );
  }

  if (errors.length > 0) {
    throw new Error(
      `Production startup guard failed for @wordway/cloud (NODE_ENV=production or WORDWAY_ENV=production): ${errors.join("; ")}`,
    );
  }
}

export function parseCloudEnv(env: NodeJS.ProcessEnv = process.env): CloudEnvConfig {
  assertProductionCloudEnv(env);

  const isProd = isProductionRuntimeEnv(env);
  const nodeEnv = isProd ? "production" : (env["NODE_ENV"] ?? "development").trim().toLowerCase();

  const port = Number.parseInt(env["PORT"] ?? "8081", 10);
  if (!Number.isInteger(port) || port < 0 || port > 65535) {
    throw new Error(`Invalid Cloud PORT: ${env["PORT"] ?? ""}`);
  }

  const playPackage = env["WORDWAY_PLAY_INTEGRITY_PACKAGE_NAME"]?.trim();
  const playAccessToken = env["WORDWAY_PLAY_INTEGRITY_ACCESS_TOKEN"]?.trim();
  const playServiceAccountJson = env["WORDWAY_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON"]?.trim();
  const playCertDigests = parseCsvList(env["WORDWAY_PLAY_INTEGRITY_CERT_DIGESTS"]);
  const playIntegrity: PlayIntegrityEnvConfig | undefined =
    playPackage && (playAccessToken || playServiceAccountJson)
      ? {
          packageName: playPackage,
          ...(playAccessToken ? { accessToken: playAccessToken } : {}),
          ...(playServiceAccountJson ? { serviceAccountJson: playServiceAccountJson } : {}),
          ...(playCertDigests ? { allowedCertificateSha256Digests: playCertDigests } : {}),
        }
      : undefined;

  const teamId = env["WORDWAY_APP_ATTEST_TEAM_ID"]?.trim();
  const bundleId = env["WORDWAY_APP_ATTEST_BUNDLE_ID"]?.trim();
  const appAttest: AppAttestEnvConfig | undefined =
    teamId && bundleId ? { teamId, bundleId } : undefined;

  const oidcIssuer = env["WORDWAY_OIDC_ISSUER"]?.trim();
  const oidcAudience = parseCsvList(env["WORDWAY_OIDC_AUDIENCE"]);
  const oidcJwksUrl = env["WORDWAY_OIDC_JWKS_URL"]?.trim();
  const oidcStaticJwks = env["WORDWAY_OIDC_JWKS_JSON"]?.trim()
    ? parseJwksJson(env["WORDWAY_OIDC_JWKS_JSON"]?.trim() ?? "")
    : null;
  const oidcRoleClaim = env["WORDWAY_OIDC_ROLE_CLAIM"]?.trim();
  const oidcAdminRoles = parseCsvList(env["WORDWAY_OIDC_ADMIN_ROLES"]);
  const oidcModeratorRoles = parseCsvList(env["WORDWAY_OIDC_MODERATOR_ROLES"]);

  const oidc: OidcEnvConfig | undefined =
    oidcIssuer && oidcAudience && (oidcJwksUrl || oidcStaticJwks)
      ? {
          issuer: oidcIssuer,
          audience: oidcAudience,
          ...(oidcJwksUrl ? { jwksUri: oidcJwksUrl } : {}),
          ...(oidcStaticJwks ? { staticJwks: oidcStaticJwks } : {}),
          ...(oidcRoleClaim ? { roleClaim: oidcRoleClaim } : {}),
          ...(oidcAdminRoles ? { adminRoles: oidcAdminRoles } : {}),
          ...(oidcModeratorRoles ? { moderatorRoles: oidcModeratorRoles } : {}),
        }
      : undefined;

  const attestationSecret = env["WORDWAY_ATTESTATION_SECRET"]?.trim();
  if (!isProd && (!playIntegrity || !appAttest) && !attestationSecret) {
    throw new Error("WORDWAY_ATTESTATION_SECRET is required to boot @wordway/cloud");
  }

  const adminToken = env["WORDWAY_ADMIN_SSO_TOKEN"]?.trim();
  if (!isProd && !oidc && !adminToken) {
    throw new Error("WORDWAY_ADMIN_SSO_TOKEN is required to boot @wordway/cloud");
  }

  const redisUrl = env["REDIS_URL"]?.trim();
  const workerUrl = env["WORDWAY_INFERENCE_URL"]?.trim();
  const perIpLimit = parsePositiveInt(env["WORDWAY_RATE_LIMIT_PER_IP"]);
  const perDeviceLimit = parsePositiveInt(env["WORDWAY_RATE_LIMIT_PER_DEVICE"]);
  const windowMs = parsePositiveInt(env["WORDWAY_RATE_LIMIT_WINDOW_MS"]);
  const rateLimits: Partial<CloudRateLimitConfig> | undefined =
    perIpLimit !== undefined || perDeviceLimit !== undefined || windowMs !== undefined
      ? {
          ...(perIpLimit !== undefined ? { perIpLimit } : {}),
          ...(perDeviceLimit !== undefined ? { perDeviceLimit } : {}),
          ...(windowMs !== undefined ? { windowMs } : {}),
        }
      : undefined;

  const trustProxy = (env["WORDWAY_TRUST_PROXY"] ?? "").trim().toLowerCase() === "true";
  const trustedProxyHops = parsePositiveInt(env["WORDWAY_TRUSTED_PROXY_HOPS"]);

  return {
    nodeEnv,
    port,
    host: env["HOST"]?.trim() || "0.0.0.0",
    trustProxy,
    ...(trustedProxyHops !== undefined ? { trustedProxyHops } : {}),
    ...(redisUrl ? { redisUrl } : {}),
    ...(attestationSecret ? { attestationSecret } : {}),
    ...(adminToken ? { adminToken } : {}),
    ...(workerUrl ? { inferenceWorkerUrl: workerUrl } : {}),
    ...(playIntegrity ? { playIntegrity } : {}),
    ...(appAttest ? { appAttest } : {}),
    ...(oidc ? { oidc } : {}),
    ...(rateLimits ? { rateLimits } : {}),
  };
}

export interface CloudServiceBuildOverrides extends Partial<CloudServiceOptions> {
  readonly appAttestKeyStore?: AppAttestKeyStore;
  readonly fetchImpl?: typeof fetch;
}

export function buildCloudServiceFromEnv(
  env: NodeJS.ProcessEnv = process.env,
  overrides: CloudServiceBuildOverrides = {},
): CloudService {
  const cfg = parseCloudEnv(env);
  const isProd = cfg.nodeEnv === "production";

  let sharedRedisClient: RedisCommandClient | null = null;
  if (!overrides.stateStore && cfg.redisUrl) {
    sharedRedisClient = createIoRedisCommandClient(cfg.redisUrl);
  }

  const stateStore: CloudStateStore =
    overrides.stateStore ??
    (sharedRedisClient ? new RedisCloudStateStore(sharedRedisClient) : new InMemoryCloudStateStore());

  const appAttestKeyStore: AppAttestKeyStore =
    overrides.appAttestKeyStore ??
    (sharedRedisClient
      ? new RedisAppAttestKeyStore(sharedRedisClient)
      : new InMemoryAppAttestKeyStore());

  let attestationVerifier: AppAttestationVerifier;
  if (overrides.attestationVerifier) {
    attestationVerifier = overrides.attestationVerifier;
  } else if (cfg.playIntegrity && cfg.appAttest) {
    attestationVerifier = new CompositeAttestationVerifier({
      androidVerifier: new PlayIntegrityAttestationVerifier({
        packageName: cfg.playIntegrity.packageName,
        ...(cfg.playIntegrity.serviceAccountJson
          ? { serviceAccountJson: cfg.playIntegrity.serviceAccountJson }
          : cfg.playIntegrity.accessToken
            ? { accessToken: cfg.playIntegrity.accessToken }
            : {}),
        ...(cfg.playIntegrity.allowedCertificateSha256Digests
          ? { allowedCertificateSha256Digests: cfg.playIntegrity.allowedCertificateSha256Digests }
          : {}),
        ...(overrides.fetchImpl ? { fetchImpl: overrides.fetchImpl } : {}),
        ...(overrides.clock ? { clock: overrides.clock } : {}),
      }),
      iosVerifier: new AppAttestVerifier({
        teamId: cfg.appAttest.teamId,
        bundleId: cfg.appAttest.bundleId,
        requireProductionEnvironment: isProd,
        requirePreRegisteredKey: isProd,
        keyStore: appAttestKeyStore,
        nodeEnv: cfg.nodeEnv,
      }),
      nodeEnv: cfg.nodeEnv,
    });
  } else {
    attestationVerifier = createHmacAttestationVerifier(cfg.attestationSecret ?? "");
  }

  let adminAuthVerifier: StaffAuthVerifier;
  if (overrides.adminAuthVerifier) {
    adminAuthVerifier = overrides.adminAuthVerifier;
  } else if (cfg.oidc) {
    adminAuthVerifier = new OidcJwksStaffAuthVerifier({
      issuer: cfg.oidc.issuer,
      audience: cfg.oidc.audience,
      ...(cfg.oidc.jwksUri ? { jwksUri: cfg.oidc.jwksUri } : {}),
      ...(cfg.oidc.staticJwks ? { staticJwks: cfg.oidc.staticJwks } : {}),
      ...(cfg.oidc.roleClaim ? { roleClaim: cfg.oidc.roleClaim } : {}),
      ...(cfg.oidc.adminRoles ? { adminRoles: cfg.oidc.adminRoles } : {}),
      ...(cfg.oidc.moderatorRoles ? { moderatorRoles: cfg.oidc.moderatorRoles } : {}),
      ...(overrides.fetchImpl ? { fetch: overrides.fetchImpl } : {}),
      ...(overrides.clock ? { clock: overrides.clock } : {}),
    });
  } else {
    adminAuthVerifier = createStaticStaffBearerVerifier({
      [cfg.adminToken ?? ""]: { subject: "ops@wordway.app", role: "ADMIN" },
    });
  }

  const backend =
    overrides.backend ??
    (cfg.inferenceWorkerUrl ? createHttpWorkerBackend(cfg.inferenceWorkerUrl) : undefined);

  const rateLimits = overrides.rateLimits ?? cfg.rateLimits;

  return new CloudService({
    attestationVerifier,
    adminAuthVerifier,
    stateStore,
    ...(backend ? { backend } : {}),
    ...(rateLimits ? { rateLimits } : {}),
    ...(overrides.initialConfig ? { initialConfig: overrides.initialConfig } : {}),
    ...(overrides.idempotencyTtlSeconds !== undefined
      ? { idempotencyTtlSeconds: overrides.idempotencyTtlSeconds }
      : {}),
    ...(overrides.clock ? { clock: overrides.clock } : {}),
  });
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

export async function startCloudServerFromEnv(
  env: NodeJS.ProcessEnv = process.env,
): Promise<Server> {
  const cfg = parseCloudEnv(env);
  const service = buildCloudServiceFromEnv(env);
  const server = createCloudHttpServer(service, {
    trustProxy: cfg.trustProxy,
    ...(cfg.trustedProxyHops !== undefined ? { trustedProxyHops: cfg.trustedProxyHops } : {}),
  });
  server.on("close", () => {
    void service.close();
  });
  try {
    await listenServer(server, cfg.port, cfg.host);
  } catch (err: unknown) {
    await service.close().catch(() => {});
    throw err;
  }
  return server;
}

const isDirectRun =
  typeof process.argv[1] === "string" &&
  import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;

if (isDirectRun) {
  void (async () => {
    const cfg = parseCloudEnv(process.env);
    const server = await startCloudServerFromEnv(process.env);
    const shutdown = (): void => {
      server.close(() => process.exit(0));
    };
    process.on("SIGINT", shutdown);
    process.on("SIGTERM", shutdown);
    process.stdout.write(`wordway-cloud listening on http://${cfg.host}:${cfg.port}/api/cloud/v1\n`);
  })().catch((err: unknown) => {
    process.stderr.write(`${err instanceof Error ? err.message : String(err)}\n`);
    process.exit(1);
  });
}
