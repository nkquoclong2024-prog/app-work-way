export interface MomentsModuleManifest {
  readonly name: "moments";
  readonly apiPrefix: "/api/moments/v1";
  readonly requiresAccount: true;
  readonly minimumAgeYears: 16;
  readonly symmetricCircle: true;
}

export function getMomentsModuleManifest(): MomentsModuleManifest {
  return {
    name: "moments",
    apiPrefix: "/api/moments/v1",
    requiresAccount: true,
    minimumAgeYears: 16,
    symmetricCircle: true,
  };
}

export function isEligibleForMomentsAccount(ageYears: number): boolean {
  return Number.isFinite(ageYears) && ageYears >= 16;
}

export * from "./types.js";
export * from "./migrations.js";
export * from "./repository.js";
export * from "./storage.js";
export * from "./push.js";
export * from "./security.js";
export * from "./moderation.js";
export * from "./seeds.js";
export * from "./service.js";
export * from "./server.js";
export {
  assertProductionMomentsEnv,
  buildMomentsServiceFromEnv,
  initializeMomentsServiceFromEnv,
  parseMomentsEnv,
  startMomentsMaintenanceInterval,
  startMomentsServerFromEnv,
  type AssertProductionMomentsEnvOptions,
  type InitializeMomentsServiceOptions,
  type MomentsEnvConfig,
  type MomentsMaintenanceTarget,
} from "./main.js";
