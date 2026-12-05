export interface MomentsModuleManifest {
  readonly name: "moments";
  readonly apiPrefix: "/api/moments/v1";
  readonly requiresAccount: true;
  readonly minimumAgeYears: 16;
  readonly symmetricCircle: true;
}

const MINIMUM_MOMENTS_ACCOUNT_AGE = 16;

export function getMomentsModuleManifest(): MomentsModuleManifest {
  return {
    name: "moments",
    apiPrefix: "/api/moments/v1",
    requiresAccount: true,
    minimumAgeYears: MINIMUM_MOMENTS_ACCOUNT_AGE,
    symmetricCircle: true,
  };
}

export function isEligibleForMomentsAccount(ageYears: number): boolean {
  return Number.isFinite(ageYears) && ageYears >= MINIMUM_MOMENTS_ACCOUNT_AGE;
}
