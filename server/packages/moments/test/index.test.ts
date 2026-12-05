import { describe, expect, it } from "vitest";
import { getMomentsModuleManifest, isEligibleForMomentsAccount } from "../src/index.js";

describe("@wordway/moments module boundary", () => {
  it("declares /api/moments/v1 boundary with Account, 16+ age gate, and symmetric Circle per ADR-0004", () => {
    const manifest = getMomentsModuleManifest();

    expect(manifest).toEqual({
      name: "moments",
      apiPrefix: "/api/moments/v1",
      requiresAccount: true,
      minimumAgeYears: 16,
      symmetricCircle: true,
    });
  });

  it("enforces the 16+ Account age gate with no child accounts", () => {
    expect(isEligibleForMomentsAccount(15)).toBe(false);
    expect(isEligibleForMomentsAccount(0)).toBe(false);
    expect(isEligibleForMomentsAccount(-1)).toBe(false);
    expect(isEligibleForMomentsAccount(Number.NaN)).toBe(false);
    expect(isEligibleForMomentsAccount(16)).toBe(true);
    expect(isEligibleForMomentsAccount(24)).toBe(true);
  });
});
