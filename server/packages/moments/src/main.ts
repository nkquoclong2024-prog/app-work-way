import type { Server } from "node:http";
import path from "node:path";
import { pathToFileURL } from "node:url";
import {
  createStaticStaffBearerVerifier,
  OidcJwksStaffAuthVerifier,
  parseJwksJson,
} from "@wordway/server-auth";
import type { JsonWebKeySet, StaffAuthVerifier } from "@wordway/server-auth";
import { createPgSqlExecutor, runMomentsMigrations } from "./migrations.js";
import type { SqlExecutor } from "./migrations.js";
import {
  ExternalSafetyModerationProvider,
  createDefaultAutomatedModerator,
  createLayeredAutomatedModerator,
} from "./moderation.js";
import type { AutomatedModerator } from "./moderation.js";
import {
  ApnsPushDispatcher,
  CompositePushDispatcher,
  FcmPushDispatcher,
  NoopPushDispatcher,
} from "./push.js";
import type { PushDispatcher } from "./push.js";
import {
  createIoRedisRateLimitClient,
  InMemoryMomentsRateLimiter,
  RedisMomentsRateLimiter,
} from "./rate-limiter.js";
import type { MomentsRateLimiter } from "./rate-limiter.js";
import { InMemoryMomentsRepository, PostgresMomentsRepository } from "./repository.js";
import type { MomentsRepository } from "./repository.js";
import {
  AppleIdTokenVerifier,
  EmailOtpProvider,
  GoogleIdTokenVerifier,
  ProductionProviderTokenVerifier,
  ResendEmailOtpSender,
  SmtpEmailOtpSender,
  createDefaultProviderTokenVerifier,
  isValidEmailAddress,
} from "./security.js";
import type { EmailOtpSender, ProviderTokenVerifier } from "./security.js";
import { createMomentsHttpServer } from "./server.js";
import { MomentsService } from "./service.js";
import { LocalFallbackObjectStorage, S3CompatibleObjectStorage } from "./storage.js";
import type { ObjectStorageAdapter } from "./storage.js";

export interface MomentsEnvConfig {
  readonly nodeEnv: string;
  readonly port: number;
  readonly host: string;
  readonly trustProxy: boolean;
  readonly trustedProxyHops: number;
  readonly moderatorToken: string | undefined;
  readonly moderatorOidcJwksUrl: string | undefined;
  readonly moderatorOidcStaticJwks: JsonWebKeySet | undefined;
  readonly moderatorOidcIssuer: string | undefined;
  readonly moderatorOidcAudience: readonly string[] | undefined;
  readonly moderatorOidcRoleClaim: string | undefined;
  readonly moderatorOidcAdminRoles: readonly string[] | undefined;
  readonly moderatorOidcModeratorRoles: readonly string[] | undefined;
  readonly databaseUrl: string | undefined;
  readonly redisUrl: string | undefined;
  readonly googleClientIds: readonly string[];
  readonly appleBundleId: string | undefined;
  readonly resendApiKey: string | undefined;
  readonly smtpHost: string | undefined;
  readonly smtpPort: number | undefined;
  readonly smtpUser: string | undefined;
  readonly smtpPass: string | undefined;
  readonly emailFrom: string | undefined;
  readonly emailOtpPepper: string | undefined;
  readonly s3Endpoint: string | undefined;
  readonly s3Bucket: string | undefined;
  readonly s3Region: string;
  readonly s3AccessKeyId: string | undefined;
  readonly s3SecretAccessKey: string | undefined;
  readonly moderationApiUrl: string | undefined;
  readonly moderationApiKey: string | undefined;
  readonly moderationModel: string | undefined;
  readonly moderationTimeoutMs: number | undefined;
  readonly fcmProjectId: string | undefined;
  readonly fcmAccessToken: string | undefined;
  readonly fcmServiceAccountJson: string | undefined;
  readonly apnsKeyId: string | undefined;
  readonly apnsTeamId: string | undefined;
  readonly apnsPrivateKeyPem: string | undefined;
  readonly apnsBundleId: string | undefined;
  readonly apnsUseSandbox: boolean;
  readonly publicBaseUrl: string;
  readonly includeOfficialSeeds: boolean;
}

const MIN_PROD_OTP_PEPPER_LEN = 16;

function isProductionEnv(env: NodeJS.ProcessEnv): boolean {
  return (
    (env["NODE_ENV"] ?? "").trim().toLowerCase() === "production" ||
    (env["WORDWAY_ENV"] ?? "").trim().toLowerCase() === "production"
  );
}

function isDevPlaceholderValue(raw: string): boolean {
  const lower = raw.trim().toLowerCase();
  if (lower.length === 0) {
    return true;
  }
  return (
    lower.startsWith("dev-") ||
    lower.startsWith("dev_") ||
    /^wordway[-_]dev[-_]/.test(lower) ||
    /wordway[-_]local[-_]/.test(lower) ||
    /replace[-_]with[-_]/.test(lower) ||
    /^(?:placeholder|replace[-_]me)/.test(lower) ||
    lower.includes("change-in-prod") ||
    lower.includes("change_in_prod") ||
    lower.includes("changeme") ||
    lower === "minioadmin"
  );
}

function isValidHttpUrl(raw: string): boolean {
  try {
    const parsed = new URL(raw);
    return parsed.protocol === "http:" || parsed.protocol === "https:";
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

function validateProductionDatabaseUrl(databaseUrl: string | undefined): string | null {
  const trimmed = databaseUrl?.trim() ?? "";
  if (trimmed.length === 0) {
    return "DATABASE_URL is required when NODE_ENV=production";
  }
  if (!/^postgres(?:ql)?:\/\//i.test(trimmed)) {
    return "DATABASE_URL must be a valid postgres:// or postgresql:// connection string";
  }
  if (isDevPlaceholderValue(trimmed)) {
    return "DATABASE_URL must not use dev-... placeholder credentials in production";
  }
  try {
    const parsed = new URL(trimmed);
    if (
      (parsed.username && isDevPlaceholderValue(parsed.username)) ||
      (parsed.password && isDevPlaceholderValue(parsed.password))
    ) {
      return "DATABASE_URL credentials must not use dev-... placeholder values in production";
    }
  } catch {
    return "DATABASE_URL is not a valid PostgreSQL URL";
  }
  return null;
}

function validateProductionRedisUrl(redisUrl: string | undefined): string | null {
  const trimmed = redisUrl?.trim() ?? "";
  if (trimmed.length === 0) {
    return "REDIS_URL is required when NODE_ENV=production";
  }
  if (!/^rediss?:\/\//i.test(trimmed)) {
    return "REDIS_URL must be a valid redis:// or rediss:// connection string";
  }
  if (isDevPlaceholderValue(trimmed)) {
    return "REDIS_URL must not use dev-... placeholder values in production";
  }
  try {
    const parsed = new URL(trimmed);
    if (
      (parsed.username && isDevPlaceholderValue(parsed.username)) ||
      (parsed.password && isDevPlaceholderValue(parsed.password)) ||
      isDevPlaceholderValue(parsed.hostname)
    ) {
      return "REDIS_URL credentials and host must not use placeholder values in production";
    }
  } catch {
    return "REDIS_URL is not a valid Redis URL";
  }
  return null;
}

export interface AssertProductionMomentsEnvOptions {
  readonly skipLearnerAuthCheck?: boolean;
}

/**
 * Fail-fast production boot guard for `@wordway/moments`.
 * When `NODE_ENV=production`, refuses startup if `DATABASE_URL`, `REDIS_URL`, Google/Apple/Email OTP
 * config (including strong `WORDWAY_EMAIL_OTP_PEPPER`), S3/R2 storage, or Moderator OIDC/SSO
 * credentials are missing or still use `dev-...` values.
 */
export function assertProductionMomentsEnv(
  env: NodeJS.ProcessEnv = process.env,
  options: AssertProductionMomentsEnvOptions = {},
): void {
  if (!isProductionEnv(env)) {
    return;
  }

  const errors: string[] = [];

  const dbError = validateProductionDatabaseUrl(env["DATABASE_URL"]);
  if (dbError) {
    errors.push(dbError);
  }

  const redisError = validateProductionRedisUrl(env["REDIS_URL"]);
  if (redisError) {
    errors.push(redisError);
  }

  const modToken = env["WORDWAY_MODERATOR_SSO_TOKEN"]?.trim() ?? "";
  const oidcJwksUrl =
    env["WORDWAY_MODERATOR_OIDC_JWKS_URL"]?.trim() || env["WORDWAY_OIDC_JWKS_URL"]?.trim() || "";
  const oidcJwksJsonRaw =
    env["WORDWAY_MODERATOR_OIDC_JWKS_JSON"]?.trim() || env["WORDWAY_OIDC_JWKS_JSON"]?.trim() || "";
  const oidcStaticJwks = parseJwksJson(oidcJwksJsonRaw) ?? undefined;
  const oidcIssuer =
    env["WORDWAY_MODERATOR_OIDC_ISSUER"]?.trim() || env["WORDWAY_OIDC_ISSUER"]?.trim() || "";
  const oidcAudience =
    env["WORDWAY_MODERATOR_OIDC_AUDIENCE"]?.trim() || env["WORDWAY_OIDC_AUDIENCE"]?.trim() || "";

  const hasOidcConfig =
    oidcJwksUrl.length > 0 ||
    oidcJwksJsonRaw.length > 0 ||
    oidcIssuer.length > 0 ||
    oidcAudience.length > 0;
  if (modToken.length > 0) {
    if (isDevPlaceholderValue(modToken) || modToken.length < 16) {
      errors.push(
        "WORDWAY_MODERATOR_SSO_TOKEN must be at least 16 characters and must not use dev-... values in production",
      );
    }
  } else if (hasOidcConfig) {
    const validJwks =
      (oidcJwksUrl.length > 0 &&
        oidcJwksUrl.startsWith("https://") &&
        !isDevPlaceholderValue(oidcJwksUrl)) ||
      oidcStaticJwks !== undefined;
    if (!validJwks || isDevPlaceholderValue(oidcIssuer) || isDevPlaceholderValue(oidcAudience)) {
      errors.push(
        "Moderator OIDC requires valid https:// WORDWAY_MODERATOR_OIDC_JWKS_URL (or JWKS JSON), WORDWAY_MODERATOR_OIDC_ISSUER, and WORDWAY_MODERATOR_OIDC_AUDIENCE",
      );
    }
  } else {
    errors.push(
      "Moderator authentication requires WORDWAY_MODERATOR_SSO_TOKEN or WORDWAY_MODERATOR_OIDC_* in production",
    );
  }

  if (!options.skipLearnerAuthCheck) {
    const googleClientIds = (env["WORDWAY_GOOGLE_CLIENT_IDS"] ?? "")
      .split(",")
      .map((id) => id.trim())
      .filter((id) => id.length > 0);
    if (googleClientIds.length === 0) {
      errors.push("WORDWAY_GOOGLE_CLIENT_IDS is required when NODE_ENV=production");
    } else if (googleClientIds.some((id) => isDevPlaceholderValue(id))) {
      errors.push("WORDWAY_GOOGLE_CLIENT_IDS must not contain dev-... values in production");
    }

    const appleBundleId = env["WORDWAY_APPLE_BUNDLE_ID"]?.trim() ?? "";
    if (appleBundleId.length === 0) {
      errors.push("WORDWAY_APPLE_BUNDLE_ID is required when NODE_ENV=production");
    } else if (isDevPlaceholderValue(appleBundleId)) {
      errors.push("WORDWAY_APPLE_BUNDLE_ID must not use dev-... values in production");
    }

    const emailFrom = env["WORDWAY_EMAIL_FROM"]?.trim() ?? "";
    const resendApiKey = env["WORDWAY_RESEND_API_KEY"]?.trim() ?? "";
    const smtpHost = env["WORDWAY_SMTP_HOST"]?.trim() ?? "";
    const smtpPortRaw = env["WORDWAY_SMTP_PORT"]?.trim() ?? "";
    const smtpUser = env["WORDWAY_SMTP_USER"]?.trim() ?? "";
    const smtpPass = env["WORDWAY_SMTP_PASS"]?.trim() ?? "";

    if (!isValidEmailAddress(emailFrom) || isDevPlaceholderValue(emailFrom)) {
      errors.push(
        "WORDWAY_EMAIL_FROM must be a valid sender email address for Email OTP in production",
      );
    }

    const hasResend = resendApiKey.length > 0;
    const hasAnySmtp =
      smtpHost.length > 0 || smtpPortRaw.length > 0 || smtpUser.length > 0 || smtpPass.length > 0;

    if (hasResend) {
      if (isDevPlaceholderValue(resendApiKey)) {
        errors.push("WORDWAY_RESEND_API_KEY must not use dev-... values in production");
      }
    } else if (hasAnySmtp) {
      const smtpPort = Number.parseInt(smtpPortRaw, 10);
      if (
        isDevPlaceholderValue(smtpHost) ||
        !Number.isInteger(smtpPort) ||
        smtpPort < 1 ||
        smtpPort > 65535 ||
        isDevPlaceholderValue(smtpUser) ||
        isDevPlaceholderValue(smtpPass)
      ) {
        errors.push(
          "Email OTP SMTP requires non-dev WORDWAY_SMTP_HOST, WORDWAY_SMTP_PORT, WORDWAY_SMTP_USER, and WORDWAY_SMTP_PASS in production",
        );
      }
    } else {
      errors.push(
        "Email OTP delivery requires WORDWAY_RESEND_API_KEY or WORDWAY_SMTP_* configuration in production",
      );
    }

    const otpPepper = env["WORDWAY_EMAIL_OTP_PEPPER"]?.trim() ?? "";
    if (otpPepper.length < MIN_PROD_OTP_PEPPER_LEN || isDevPlaceholderValue(otpPepper)) {
      errors.push(
        `WORDWAY_EMAIL_OTP_PEPPER is required (minimum ${MIN_PROD_OTP_PEPPER_LEN} chars, non-placeholder) in production`,
      );
    }
  }

  const s3Endpoint = env["WORDWAY_S3_ENDPOINT"]?.trim() ?? "";
  if (!s3Endpoint || isDevPlaceholderValue(s3Endpoint) || !isValidHttpUrl(s3Endpoint)) {
    errors.push(
      "WORDWAY_S3_ENDPOINT must be a valid non-dev http(s):// S3/R2 endpoint URL in production",
    );
  }
  const s3Bucket = env["WORDWAY_S3_BUCKET"]?.trim() ?? "";
  if (!s3Bucket || isDevPlaceholderValue(s3Bucket)) {
    errors.push("WORDWAY_S3_BUCKET is required and must not use dev-... values in production");
  }
  const s3AccessKeyId = env["WORDWAY_S3_ACCESS_KEY_ID"]?.trim() ?? "";
  if (!s3AccessKeyId || isDevPlaceholderValue(s3AccessKeyId)) {
    errors.push(
      "WORDWAY_S3_ACCESS_KEY_ID is required and must not use dev-... or minioadmin values in production",
    );
  }
  const s3SecretAccessKey = env["WORDWAY_S3_SECRET_ACCESS_KEY"]?.trim() ?? "";
  if (!s3SecretAccessKey || isDevPlaceholderValue(s3SecretAccessKey)) {
    errors.push(
      "WORDWAY_S3_SECRET_ACCESS_KEY is required and must not use dev-... or minioadmin values in production",
    );
  }
  const publicBaseUrl = env["WORDWAY_PUBLIC_BASE_URL"]?.trim() ?? "";
  if (!publicBaseUrl || isDevPlaceholderValue(publicBaseUrl) || !isValidHttpUrl(publicBaseUrl)) {
    errors.push(
      "WORDWAY_PUBLIC_BASE_URL must be a valid non-dev http(s):// CDN URL in production",
    );
  }

  if (errors.length > 0) {
    throw new Error(
      `Refusing to start @wordway/moments with NODE_ENV=production or WORDWAY_ENV=production:\n- ${errors.join("\n- ")}`,
    );
  }
}

export function parseMomentsEnv(
  env: NodeJS.ProcessEnv = process.env,
  options: AssertProductionMomentsEnvOptions = {},
): MomentsEnvConfig {
  assertProductionMomentsEnv(env, options);

  const nodeEnv = isProductionEnv(env) ? "production" : (env["NODE_ENV"] ?? "development").trim();
  const port = Number.parseInt(env["PORT"] ?? "8082", 10);
  if (!Number.isInteger(port) || port < 0 || port > 65535) {
    throw new Error(`Invalid Moments PORT: ${env["PORT"] ?? ""}`);
  }
  const moderatorToken = env["WORDWAY_MODERATOR_SSO_TOKEN"]?.trim() || undefined;
  const moderatorOidcJwksUrl =
    env["WORDWAY_MODERATOR_OIDC_JWKS_URL"]?.trim() ||
    env["WORDWAY_OIDC_JWKS_URL"]?.trim() ||
    undefined;
  const moderatorOidcStaticJwks =
    parseJwksJson(
      env["WORDWAY_MODERATOR_OIDC_JWKS_JSON"]?.trim() || env["WORDWAY_OIDC_JWKS_JSON"]?.trim(),
    ) ?? undefined;
  const moderatorOidcIssuer =
    env["WORDWAY_MODERATOR_OIDC_ISSUER"]?.trim() ||
    env["WORDWAY_OIDC_ISSUER"]?.trim() ||
    undefined;
  const moderatorOidcAudience = parseCsvList(
    env["WORDWAY_MODERATOR_OIDC_AUDIENCE"]?.trim() || env["WORDWAY_OIDC_AUDIENCE"]?.trim(),
  );
  const moderatorOidcRoleClaim = env["WORDWAY_OIDC_ROLE_CLAIM"]?.trim() || undefined;
  const moderatorOidcAdminRoles = parseCsvList(env["WORDWAY_OIDC_ADMIN_ROLES"]);
  const moderatorOidcModeratorRoles = parseCsvList(env["WORDWAY_OIDC_MODERATOR_ROLES"]);

  const hasValidOidc = Boolean(
    (moderatorOidcJwksUrl || moderatorOidcStaticJwks) &&
      moderatorOidcIssuer &&
      moderatorOidcAudience,
  );
  if (!moderatorToken && !hasValidOidc) {
    throw new Error("WORDWAY_MODERATOR_SSO_TOKEN is required to boot @wordway/moments");
  }

  const smtpPortRaw = env["WORDWAY_SMTP_PORT"]?.trim();
  const smtpPort = smtpPortRaw ? Number.parseInt(smtpPortRaw, 10) : undefined;
  const googleClientIds = (env["WORDWAY_GOOGLE_CLIENT_IDS"] ?? "")
    .split(",")
    .map((id) => id.trim())
    .filter((id) => id.length > 0);

  const moderationTimeoutRaw = env["WORDWAY_MODERATION_TIMEOUT_MS"]?.trim();
  const moderationTimeoutParsed = moderationTimeoutRaw
    ? Number.parseInt(moderationTimeoutRaw, 10)
    : undefined;
  const moderationTimeoutMs =
    moderationTimeoutParsed !== undefined &&
    Number.isInteger(moderationTimeoutParsed) &&
    moderationTimeoutParsed > 0
      ? moderationTimeoutParsed
      : undefined;

  const trustProxy = (env["WORDWAY_TRUST_PROXY"] ?? "false").trim().toLowerCase() === "true";
  const trustedProxyHopsParsed = Number.parseInt(env["WORDWAY_TRUSTED_PROXY_HOPS"] ?? "1", 10);
  const trustedProxyHops =
    Number.isInteger(trustedProxyHopsParsed) && trustedProxyHopsParsed > 0
      ? trustedProxyHopsParsed
      : 1;

  return {
    nodeEnv,
    port,
    host: env["HOST"]?.trim() || "0.0.0.0",
    trustProxy,
    trustedProxyHops,
    moderatorToken,
    moderatorOidcJwksUrl,
    moderatorOidcStaticJwks,
    moderatorOidcIssuer,
    moderatorOidcAudience,
    moderatorOidcRoleClaim,
    moderatorOidcAdminRoles,
    moderatorOidcModeratorRoles,
    databaseUrl: env["DATABASE_URL"]?.trim() || undefined,
    redisUrl: env["REDIS_URL"]?.trim() || undefined,
    googleClientIds,
    appleBundleId: env["WORDWAY_APPLE_BUNDLE_ID"]?.trim() || undefined,
    resendApiKey: env["WORDWAY_RESEND_API_KEY"]?.trim() || undefined,
    smtpHost: env["WORDWAY_SMTP_HOST"]?.trim() || undefined,
    smtpPort: smtpPort !== undefined && Number.isInteger(smtpPort) ? smtpPort : undefined,
    smtpUser: env["WORDWAY_SMTP_USER"]?.trim() || undefined,
    smtpPass: env["WORDWAY_SMTP_PASS"]?.trim() || undefined,
    emailFrom: env["WORDWAY_EMAIL_FROM"]?.trim() || undefined,
    emailOtpPepper: env["WORDWAY_EMAIL_OTP_PEPPER"]?.trim() || undefined,
    s3Endpoint: env["WORDWAY_S3_ENDPOINT"]?.trim() || undefined,
    s3Bucket: env["WORDWAY_S3_BUCKET"]?.trim() || undefined,
    s3Region: env["WORDWAY_S3_REGION"]?.trim() || "auto",
    s3AccessKeyId: env["WORDWAY_S3_ACCESS_KEY_ID"]?.trim() || undefined,
    s3SecretAccessKey: env["WORDWAY_S3_SECRET_ACCESS_KEY"]?.trim() || undefined,
    moderationApiUrl: env["WORDWAY_MODERATION_API_URL"]?.trim() || undefined,
    moderationApiKey: env["WORDWAY_MODERATION_API_KEY"]?.trim() || undefined,
    moderationModel: env["WORDWAY_MODERATION_MODEL"]?.trim() || undefined,
    moderationTimeoutMs,
    fcmProjectId: env["WORDWAY_FCM_PROJECT_ID"]?.trim() || undefined,
    fcmAccessToken: env["WORDWAY_FCM_ACCESS_TOKEN"]?.trim() || undefined,
    fcmServiceAccountJson: env["WORDWAY_FCM_SERVICE_ACCOUNT_JSON"]?.trim() || undefined,
    apnsKeyId: env["WORDWAY_APNS_KEY_ID"]?.trim() || undefined,
    apnsTeamId: env["WORDWAY_APNS_TEAM_ID"]?.trim() || undefined,
    apnsPrivateKeyPem: env["WORDWAY_APNS_PRIVATE_KEY_PEM"]?.trim() || undefined,
    apnsBundleId:
      env["WORDWAY_APNS_BUNDLE_ID"]?.trim() || env["WORDWAY_APPLE_BUNDLE_ID"]?.trim() || undefined,
    apnsUseSandbox: (env["WORDWAY_APNS_USE_SANDBOX"] ?? "false").trim().toLowerCase() === "true",
    publicBaseUrl: env["WORDWAY_PUBLIC_BASE_URL"]?.trim() || "https://cdn.wordway.app",
    includeOfficialSeeds: (env["WORDWAY_INCLUDE_OFFICIAL_SEEDS"] ?? "true").toLowerCase() !== "false",
  };
}

function buildEmailOtpSenderFromConfig(cfg: MomentsEnvConfig): EmailOtpSender | undefined {
  if (!cfg.emailFrom) {
    return undefined;
  }
  if (cfg.resendApiKey) {
    return new ResendEmailOtpSender({
      apiKey: cfg.resendApiKey,
      fromAddress: cfg.emailFrom,
    });
  }
  if (cfg.smtpHost && cfg.smtpPort) {
    return new SmtpEmailOtpSender({
      fromAddress: cfg.emailFrom,
      connection: {
        host: cfg.smtpHost,
        port: cfg.smtpPort,
        ...(cfg.smtpUser ? { user: cfg.smtpUser } : {}),
        ...(cfg.smtpPass ? { pass: cfg.smtpPass } : {}),
      },
    });
  }
  return undefined;
}

function buildPushDispatcherFromConfig(cfg: MomentsEnvConfig): PushDispatcher {
  const fcm =
    cfg.fcmServiceAccountJson || (cfg.fcmProjectId && cfg.fcmAccessToken)
      ? new FcmPushDispatcher({
          ...(cfg.fcmProjectId ? { projectId: cfg.fcmProjectId } : {}),
          ...(cfg.fcmAccessToken ? { accessToken: cfg.fcmAccessToken } : {}),
          ...(cfg.fcmServiceAccountJson ? { serviceAccountJson: cfg.fcmServiceAccountJson } : {}),
        })
      : undefined;

  const apns =
    cfg.apnsKeyId && cfg.apnsTeamId && cfg.apnsPrivateKeyPem && cfg.apnsBundleId
      ? new ApnsPushDispatcher({
          keyId: cfg.apnsKeyId,
          teamId: cfg.apnsTeamId,
          privateKeyPem: cfg.apnsPrivateKeyPem,
          bundleId: cfg.apnsBundleId,
          useSandbox: cfg.apnsUseSandbox,
        })
      : undefined;

  if (fcm || apns) {
    return new CompositePushDispatcher({
      ...(fcm ? { fcm } : {}),
      ...(apns ? { apns } : {}),
    });
  }

  return new NoopPushDispatcher();
}

export interface InitializeMomentsServiceOptions extends AssertProductionMomentsEnvOptions {
  readonly moderatorAuthVerifier?: StaffAuthVerifier;
  readonly sqlExecutor?: SqlExecutor;
  readonly rateLimiter?: MomentsRateLimiter;
  readonly clock?: () => Date;
}

function buildMomentsRuntimeFromConfig(
  cfg: MomentsEnvConfig,
  overrides: InitializeMomentsServiceOptions = {},
): {
  readonly service: MomentsService;
  readonly sql: SqlExecutor | undefined;
} {
  let sql: SqlExecutor | undefined;
  let repository: MomentsRepository;
  if (overrides.sqlExecutor) {
    sql = overrides.sqlExecutor;
    repository = new PostgresMomentsRepository(sql);
  } else if (cfg.databaseUrl) {
    sql = createPgSqlExecutor(cfg.databaseUrl);
    repository = new PostgresMomentsRepository(sql);
  } else {
    repository = new InMemoryMomentsRepository();
  }

  const rateLimiter: MomentsRateLimiter =
    overrides.rateLimiter ??
    (cfg.redisUrl
      ? new RedisMomentsRateLimiter(createIoRedisRateLimitClient(cfg.redisUrl))
      : new InMemoryMomentsRateLimiter());

  const emailSender = buildEmailOtpSenderFromConfig(cfg);
  const emailOtpProvider = emailSender
    ? new EmailOtpProvider({
        sender: emailSender,
        store: repository,
        nodeEnv: cfg.nodeEnv,
        ...(cfg.emailOtpPepper ? { pepper: cfg.emailOtpPepper } : {}),
        ...(overrides.clock ? { clock: overrides.clock } : {}),
      })
    : undefined;

  const googleVerifier =
    cfg.googleClientIds.length > 0
      ? new GoogleIdTokenVerifier({
          clientIds: cfg.googleClientIds,
          ...(overrides.clock ? { clock: overrides.clock } : {}),
        })
      : undefined;

  const appleVerifier = cfg.appleBundleId
    ? new AppleIdTokenVerifier({
        bundleId: cfg.appleBundleId,
        ...(overrides.clock ? { clock: overrides.clock } : {}),
      })
    : undefined;

  const useProductionAuth =
    cfg.nodeEnv.toLowerCase() === "production" ||
    Boolean(emailOtpProvider || googleVerifier || appleVerifier);

  const providerTokenVerifier: ProviderTokenVerifier = useProductionAuth
    ? new ProductionProviderTokenVerifier({
        ...(emailOtpProvider ? { emailOtpProvider } : {}),
        ...(googleVerifier ? { googleVerifier } : {}),
        ...(appleVerifier ? { appleVerifier } : {}),
        nodeEnv: cfg.nodeEnv,
      })
    : createDefaultProviderTokenVerifier({ nodeEnv: cfg.nodeEnv });

  let moderatorAuthVerifier: StaffAuthVerifier;
  if (overrides.moderatorAuthVerifier) {
    moderatorAuthVerifier = overrides.moderatorAuthVerifier;
  } else if (
    (cfg.moderatorOidcJwksUrl || cfg.moderatorOidcStaticJwks) &&
    cfg.moderatorOidcIssuer &&
    cfg.moderatorOidcAudience
  ) {
    moderatorAuthVerifier = new OidcJwksStaffAuthVerifier({
      issuer: cfg.moderatorOidcIssuer,
      audience: cfg.moderatorOidcAudience,
      ...(cfg.moderatorOidcJwksUrl ? { jwksUri: cfg.moderatorOidcJwksUrl } : {}),
      ...(cfg.moderatorOidcStaticJwks ? { staticJwks: cfg.moderatorOidcStaticJwks } : {}),
      ...(cfg.moderatorOidcRoleClaim ? { roleClaim: cfg.moderatorOidcRoleClaim } : {}),
      ...(cfg.moderatorOidcAdminRoles ? { adminRoles: cfg.moderatorOidcAdminRoles } : {}),
      ...(cfg.moderatorOidcModeratorRoles
        ? { moderatorRoles: cfg.moderatorOidcModeratorRoles }
        : {}),
      ...(overrides.clock ? { clock: overrides.clock } : {}),
    });
  } else if (cfg.moderatorToken) {
    moderatorAuthVerifier = createStaticStaffBearerVerifier({
      [cfg.moderatorToken]: { subject: "moderator@wordway.app", role: "MODERATOR" },
    });
  } else {
    throw new Error(
      "Moderator auth verifier requires OIDC JWKS configuration or WORDWAY_MODERATOR_SSO_TOKEN",
    );
  }

  const objectStorage: ObjectStorageAdapter =
    cfg.s3Endpoint && cfg.s3Bucket && cfg.s3AccessKeyId && cfg.s3SecretAccessKey
      ? new S3CompatibleObjectStorage({
          endpoint: cfg.s3Endpoint,
          bucket: cfg.s3Bucket,
          region: cfg.s3Region,
          accessKeyId: cfg.s3AccessKeyId,
          secretAccessKey: cfg.s3SecretAccessKey,
          publicBaseUrl: cfg.publicBaseUrl,
          ...(overrides.clock ? { clock: overrides.clock } : {}),
        })
      : new LocalFallbackObjectStorage({
          publicBaseUrl: cfg.publicBaseUrl,
          ...(overrides.clock ? { clock: overrides.clock } : {}),
        });

  const baseModerator = createDefaultAutomatedModerator();
  const automatedModerator: AutomatedModerator = cfg.moderationApiUrl
    ? createLayeredAutomatedModerator(
        baseModerator,
        new ExternalSafetyModerationProvider({
          apiUrl: cfg.moderationApiUrl,
          ...(cfg.moderationApiKey ? { apiKey: cfg.moderationApiKey } : {}),
          ...(cfg.moderationModel ? { model: cfg.moderationModel } : {}),
          ...(cfg.moderationTimeoutMs !== undefined
            ? { timeoutMs: cfg.moderationTimeoutMs }
            : {}),
        }),
      )
    : baseModerator;

  const pushDispatcher = buildPushDispatcherFromConfig(cfg);

  const service = new MomentsService({
    repository,
    objectStorage,
    pushDispatcher,
    automatedModerator,
    rateLimiter,
    ...(emailOtpProvider ? { emailOtpProvider } : {}),
    providerTokenVerifier,
    moderatorAuthVerifier,
    publicBaseUrl: cfg.publicBaseUrl,
    includeOfficialSeeds: cfg.includeOfficialSeeds,
    ...(overrides.clock ? { clock: overrides.clock } : {}),
  });

  return { service, sql };
}

export function buildMomentsServiceFromEnv(
  env: NodeJS.ProcessEnv = process.env,
  options: InitializeMomentsServiceOptions = {},
): MomentsService {
  const cfg = parseMomentsEnv(env, options);
  return buildMomentsRuntimeFromConfig(cfg, options).service;
}

export async function initializeMomentsServiceFromEnv(
  env: NodeJS.ProcessEnv = process.env,
  options: InitializeMomentsServiceOptions = {},
): Promise<{
  readonly config: MomentsEnvConfig;
  readonly service: MomentsService;
  readonly close: () => Promise<void>;
}> {
  const config = parseMomentsEnv(env, options);
  const { service, sql } = buildMomentsRuntimeFromConfig(config, options);
  if (sql) {
    await runMomentsMigrations(sql);
  }
  return {
    config,
    service,
    close: async () => {
      await Promise.allSettled([service.close(), sql?.close ? sql.close() : Promise.resolve()]);
    },
  };
}

export interface MomentsMaintenanceTarget {
  purgeInactivePublicMoments(): Promise<unknown>;
  drainMediaHardDeleteQueue(): Promise<unknown>;
}

const DEFAULT_MAINTENANCE_INTERVAL_MS = 15 * 60 * 1000;

function logSanitizedMaintenanceFailure(
  operation: "purgeInactivePublicMoments" | "drainMediaHardDeleteQueue",
  err: unknown,
): void {
  const errorName = err instanceof Error ? err.name : "UnknownError";
  process.stderr.write(`[wordway-moments] maintenance sweep failed (${operation}): ${errorName}\n`);
}

export function startMomentsMaintenanceInterval(
  service: MomentsMaintenanceTarget,
  intervalMs: number = DEFAULT_MAINTENANCE_INTERVAL_MS,
): NodeJS.Timeout {
  const timer = setInterval(() => {
    void (async () => {
      try {
        await service.purgeInactivePublicMoments();
      } catch (err: unknown) {
        logSanitizedMaintenanceFailure("purgeInactivePublicMoments", err);
      }
      try {
        await service.drainMediaHardDeleteQueue();
      } catch (err: unknown) {
        logSanitizedMaintenanceFailure("drainMediaHardDeleteQueue", err);
      }
    })();
  }, intervalMs);
  timer.unref();
  return timer;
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

const isDirectRun =
  typeof process.argv[1] === "string" &&
  import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;

if (isDirectRun) {
  void (async () => {
    const { config, service, close } = await initializeMomentsServiceFromEnv(process.env);
    const server = createMomentsHttpServer(service, {
      trustProxy: config.trustProxy,
      trustedProxyHops: config.trustedProxyHops,
    });
    try {
      await listenServer(server, config.port, config.host);
    } catch (err: unknown) {
      await close().catch(() => {});
      throw err;
    }

    const maintenanceTimer = startMomentsMaintenanceInterval(service);

    const shutdown = (): void => {
      clearInterval(maintenanceTimer);
      server.close(() => {
        void close().finally(() => process.exit(0));
      });
    };
    process.on("SIGINT", shutdown);
    process.on("SIGTERM", shutdown);
    process.stdout.write(
      `wordway-moments listening on http://${config.host}:${config.port}/api/moments/v1\n`,
    );
  })().catch((err: unknown) => {
    process.stderr.write(`${err instanceof Error ? err.message : String(err)}\n`);
    process.exit(1);
  });
}
