export * from "./inference.js";
export * from "./security.js";
export * from "./server.js";
export * from "./service.js";
export * from "./state-store.js";
export {
  assertProductionCloudEnv,
  buildCloudServiceFromEnv,
  createOidcVerifierFromEnv,
  isPlaceholderEnvValue,
  parseCloudEnv,
  startCloudServerFromEnv,
  type AppAttestEnvConfig,
  type CloudEnvConfig,
  type CloudServiceBuildOverrides,
  type OidcEnvConfig,
  type PlayIntegrityEnvConfig,
} from "./main.js";
export type * from "./types.js";

export interface CloudModuleManifest {
  readonly name: "cloud";
  readonly apiPrefix: "/api/cloud/v1";
  readonly requiresAccount: false;
  readonly requiresAppAttestation: true;
  readonly persistsLearnerMedia: false;
}

const REQUIRED_ATTESTATION_HEADERS = [
  "x-device-id",
  "x-app-version",
  "x-app-attestation",
] as const;

export function getCloudModuleManifest(): CloudModuleManifest {
  return {
    name: "cloud",
    apiPrefix: "/api/cloud/v1",
    requiresAccount: false,
    requiresAppAttestation: true,
    persistsLearnerMedia: false,
  };
}

export function hasRequiredAttestationHeaders(
  headers: Readonly<Record<string, string | undefined>>,
): boolean {
  const normalized = new Map<string, string>();
  for (const [key, value] of Object.entries(headers)) {
    if (typeof value === "string") {
      normalized.set(key.toLowerCase(), value.trim());
    }
  }

  return REQUIRED_ATTESTATION_HEADERS.every((header) => {
    const value = normalized.get(header);
    return value !== undefined && value.length > 0;
  });
}
