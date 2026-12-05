import type { Server } from "node:http";
import path from "node:path";
import { pathToFileURL } from "node:url";
import {
  createPgSqlExecutor,
  runMomentsMigrations,
  type SqlExecutor,
} from "./migrations.js";
import {
  InMemoryMomentsRepository,
  PostgresMomentsRepository,
  type MomentsRepository,
} from "./repository.js";
import {
  AppleIdTokenVerifier,
  EmailOtpProvider,
  GoogleIdTokenVerifier,
  ProductionProviderTokenVerifier,
  ResendEmailOtpSender,
  SmtpEmailOtpSender,
  createDefaultProviderTokenVerifier,
  createStaticModeratorBearerVerifier,
  isValidEmailAddress,
  type EmailOtpSender,
  type ProviderTokenVerifier,
} from "./security.js";
import { createMomentsHttpServer } from "./server.js";
import { MomentsService } from "./service.js";

export interface MomentsEnvConfig {
  readonly nodeEnv: string;
  readonly port: number;
  readonly host: string;
  readonly moderatorToken: string | undefined;
  readonly moderatorOidcJwksUrl: string | undefined;
  readonly moderatorOidcIssuer: string | undefined;
  readonly moderatorOidcAudience: string | undefined;
  readonly databaseUrl: string | undefined;
  readonly googleClientIds: readonly string[];
  readonly appleBundleId: string | undefined;
  readonly resendApiKey: string | undefined;
  readonly smtpHost: string | undefined;
  readonly smtpPort: number | undefined;
  readonly smtpUser: string | undefined;
  readonly smtpPass: string | undefined;
  readonly emailFrom: string | undefined;
  readonly emailOtpPepper: string | undefined;
  readonly publicBaseUrl: string;
  readonly includeOfficialSeeds: boolean;
}

function isProductionEnv(env: NodeJS.ProcessEnv): boolean {
  return (env["NODE_ENV"] ?? "").trim().toLowerCase() === "production";
}

function isDevPlaceholderValue(raw: string): boolean {
  const lower = raw.trim().toLowerCase();
  if (lower.length === 0) {
    return true;
  }
  return (
    lower.startsWith("dev-") ||
    lower.startsWith("dev_") ||
    lower.includes("change-in-prod") ||
    lower.includes("changeme") ||
    lower === "placeholder"
  );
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

/**
 * Fail-fast production boot guard for `@wordway/moments`.
 * When `NODE_ENV=production`, refuses startup if `DATABASE_URL`, Google/Apple/Email OTP auth
 * config, or Moderator OIDC/SSO credentials are missing or still use `dev-...` values.
 */
export function assertProductionMomentsEnv(env: NodeJS.ProcessEnv = process.env): void {
  if (!isProductionEnv(env)) {
    return;
  }

  const errors: string[] = [];

  const dbError = validateProductionDatabaseUrl(env["DATABASE_URL"]);
  if (dbError) {
    errors.push(dbError);
  }

  // Moderator OIDC or non-dev SSO token
  const modToken = env["WORDWAY_MODERATOR_SSO_TOKEN"]?.trim() ?? "";
  const oidcJwksUrl = env["WORDWAY_MODERATOR_OIDC_JWKS_URL"]?.trim() ?? "";
  const oidcIssuer = env["WORDWAY_MODERATOR_OIDC_ISSUER"]?.trim() ?? "";
  const oidcAudience = env["WORDWAY_MODERATOR_OIDC_AUDIENCE"]?.trim() ?? "";

  const hasOidcConfig =
    oidcJwksUrl.length > 0 || oidcIssuer.length > 0 || oidcAudience.length > 0;
  if (modToken.length > 0) {
    if (isDevPlaceholderValue(modToken) || modToken.length < 16) {
      errors.push(
        "WORDWAY_MODERATOR_SSO_TOKEN must be at least 16 characters and must not use dev-... values in production",
      );
    }
  } else if (hasOidcConfig) {
    if (
      !oidcJwksUrl.startsWith("https://") ||
      isDevPlaceholderValue(oidcJwksUrl) ||
      isDevPlaceholderValue(oidcIssuer) ||
      isDevPlaceholderValue(oidcAudience)
    ) {
      errors.push(
        "Moderator OIDC requires valid https:// WORDWAY_MODERATOR_OIDC_JWKS_URL, WORDWAY_MODERATOR_OIDC_ISSUER, and WORDWAY_MODERATOR_OIDC_AUDIENCE",
      );
    }
  } else {
    errors.push(
      "Moderator authentication requires WORDWAY_MODERATOR_SSO_TOKEN or WORDWAY_MODERATOR_OIDC_* in production",
    );
  }

  // Google OAuth Client IDs
  const googleClientIds = (env["WORDWAY_GOOGLE_CLIENT_IDS"] ?? "")
    .split(",")
    .map((id) => id.trim())
    .filter((id) => id.length > 0);
  if (googleClientIds.length === 0) {
    errors.push("WORDWAY_GOOGLE_CLIENT_IDS is required when NODE_ENV=production");
  } else if (googleClientIds.some((id) => isDevPlaceholderValue(id))) {
    errors.push("WORDWAY_GOOGLE_CLIENT_IDS must not contain dev-... values in production");
  }

  // Apple Sign-In Bundle ID
  const appleBundleId = env["WORDWAY_APPLE_BUNDLE_ID"]?.trim() ?? "";
  if (appleBundleId.length === 0) {
    errors.push("WORDWAY_APPLE_BUNDLE_ID is required when NODE_ENV=production");
  } else if (isDevPlaceholderValue(appleBundleId)) {
    errors.push("WORDWAY_APPLE_BUNDLE_ID must not use dev-... values in production");
  }

  // Email OTP (Resend OR SMTP) + sender address
  const emailFrom = env["WORDWAY_EMAIL_FROM"]?.trim() ?? "";
  const resendApiKey = env["WORDWAY_RESEND_API_KEY"]?.trim() ?? "";
  const smtpHost = env["WORDWAY_SMTP_HOST"]?.trim() ?? "";
  const smtpPortRaw = env["WORDWAY_SMTP_PORT"]?.trim() ?? "";
  const smtpUser = env["WORDWAY_SMTP_USER"]?.trim() ?? "";
  const smtpPass = env["WORDWAY_SMTP_PASS"]?.trim() ?? "";

  if (!isValidEmailAddress(emailFrom) || isDevPlaceholderValue(emailFrom)) {
    errors.push("WORDWAY_EMAIL_FROM must be a valid sender email address for Email OTP in production");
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

  const otpPepper = env["WORDWAY_EMAIL_OTP_PEPPER"]?.trim();
  if (otpPepper && isDevPlaceholderValue(otpPepper)) {
    errors.push("WORDWAY_EMAIL_OTP_PEPPER must not use dev-... values in production");
  }

  if (errors.length > 0) {
    throw new Error(
      `Refusing to start @wordway/moments with NODE_ENV=production:\n- ${errors.join("\n- ")}`,
    );
  }
}

export function parseMomentsEnv(env: NodeJS.ProcessEnv = process.env): MomentsEnvConfig {
  assertProductionMomentsEnv(env);

  const nodeEnv = (env["NODE_ENV"] ?? "development").trim();
  const port = Number.parseInt(env["PORT"] ?? "8082", 10);
  if (!Number.isInteger(port) || port < 0 || port > 65535) {
    throw new Error(`Invalid Moments PORT: ${env["PORT"] ?? ""}`);
  }
  const moderatorToken = env["WORDWAY_MODERATOR_SSO_TOKEN"]?.trim() || undefined;
  const moderatorOidcJwksUrl = env["WORDWAY_MODERATOR_OIDC_JWKS_URL"]?.trim() || undefined;
  const moderatorOidcIssuer = env["WORDWAY_MODERATOR_OIDC_ISSUER"]?.trim() || undefined;
  const moderatorOidcAudience = env["WORDWAY_MODERATOR_OIDC_AUDIENCE"]?.trim() || undefined;

  if (!moderatorToken && !moderatorOidcJwksUrl) {
    throw new Error("WORDWAY_MODERATOR_SSO_TOKEN is required to boot @wordway/moments");
  }

  const smtpPortRaw = env["WORDWAY_SMTP_PORT"]?.trim();
  const smtpPort = smtpPortRaw ? Number.parseInt(smtpPortRaw, 10) : undefined;
  const googleClientIds = (env["WORDWAY_GOOGLE_CLIENT_IDS"] ?? "")
    .split(",")
    .map((id) => id.trim())
    .filter((id) => id.length > 0);

  return {
    nodeEnv,
    port,
    host: env["HOST"]?.trim() || "0.0.0.0",
    moderatorToken,
    moderatorOidcJwksUrl,
    moderatorOidcIssuer,
    moderatorOidcAudience,
    databaseUrl: env["DATABASE_URL"]?.trim() || undefined,
    googleClientIds,
    appleBundleId: env["WORDWAY_APPLE_BUNDLE_ID"]?.trim() || undefined,
    resendApiKey: env["WORDWAY_RESEND_API_KEY"]?.trim() || undefined,
    smtpHost: env["WORDWAY_SMTP_HOST"]?.trim() || undefined,
    smtpPort: smtpPort !== undefined && Number.isInteger(smtpPort) ? smtpPort : undefined,
    smtpUser: env["WORDWAY_SMTP_USER"]?.trim() || undefined,
    smtpPass: env["WORDWAY_SMTP_PASS"]?.trim() || undefined,
    emailFrom: env["WORDWAY_EMAIL_FROM"]?.trim() || undefined,
    emailOtpPepper: env["WORDWAY_EMAIL_OTP_PEPPER"]?.trim() || undefined,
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

function buildMomentsRuntimeFromConfig(cfg: MomentsEnvConfig): {
  readonly service: MomentsService;
  readonly sql: SqlExecutor | undefined;
} {
  let sql: SqlExecutor | undefined;
  let repository: MomentsRepository;
  if (cfg.databaseUrl) {
    sql = createPgSqlExecutor(cfg.databaseUrl);
    repository = new PostgresMomentsRepository(sql);
  } else {
    repository = new InMemoryMomentsRepository();
  }

  const emailSender = buildEmailOtpSenderFromConfig(cfg);
  const emailOtpProvider = emailSender
    ? new EmailOtpProvider({
        sender: emailSender,
        store: repository,
        ...(cfg.emailOtpPepper ? { pepper: cfg.emailOtpPepper } : {}),
      })
    : undefined;

  const googleVerifier =
    cfg.googleClientIds.length > 0
      ? new GoogleIdTokenVerifier({ clientIds: cfg.googleClientIds })
      : undefined;

  const appleVerifier = cfg.appleBundleId
    ? new AppleIdTokenVerifier({ bundleId: cfg.appleBundleId })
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

  const moderatorAuthVerifier = cfg.moderatorToken
    ? createStaticModeratorBearerVerifier({
        [cfg.moderatorToken]: { subject: "moderator@wordway.app", role: "MODERATOR" },
      })
    : { verify: () => null };

  const service = new MomentsService({
    repository,
    ...(emailOtpProvider ? { emailOtpProvider } : {}),
    providerTokenVerifier,
    moderatorAuthVerifier,
    publicBaseUrl: cfg.publicBaseUrl,
    includeOfficialSeeds: cfg.includeOfficialSeeds,
  });

  return { service, sql };
}

export function buildMomentsServiceFromEnv(env: NodeJS.ProcessEnv = process.env): MomentsService {
  const cfg = parseMomentsEnv(env);
  return buildMomentsRuntimeFromConfig(cfg).service;
}

export async function initializeMomentsServiceFromEnv(
  env: NodeJS.ProcessEnv = process.env,
): Promise<{
  readonly config: MomentsEnvConfig;
  readonly service: MomentsService;
  readonly close: () => Promise<void>;
}> {
  const config = parseMomentsEnv(env);
  const { service, sql } = buildMomentsRuntimeFromConfig(config);
  if (sql) {
    await runMomentsMigrations(sql);
    await service.hydrateFromRepository();
  }
  return {
    config,
    service,
    close: async () => {
      await service.flush();
      if (sql?.close) {
        await sql.close();
      }
    },
  };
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
  void (async () => {
    const { config, service, close } = await initializeMomentsServiceFromEnv(process.env);
    const server = createMomentsHttpServer(service);
    server.listen(config.port, config.host);
    const shutdown = (): void => {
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
