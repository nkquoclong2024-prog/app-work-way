import { describe, expect, it } from "vitest";
import { getCloudModuleManifest, hasRequiredAttestationHeaders } from "../src/index.js";

describe("@wordway/cloud module boundary", () => {
  it("declares stateless, accountless /api/cloud/v1 boundary per ADR-0003", () => {
    const manifest = getCloudModuleManifest();

    expect(manifest).toEqual({
      name: "cloud",
      apiPrefix: "/api/cloud/v1",
      requiresAccount: false,
      requiresAppAttestation: true,
      persistsLearnerMedia: false,
    });
  });

  it("requires X-Device-Id, X-App-Version, and X-App-Attestation headers", () => {
    expect(
      hasRequiredAttestationHeaders({
        "X-Device-Id": "device-123",
        "X-App-Version": "1.0.0",
        "X-App-Attestation": "attest-token",
      }),
    ).toBe(true);

    expect(
      hasRequiredAttestationHeaders({
        "X-Device-Id": "device-123",
        "X-App-Version": "1.0.0",
      }),
    ).toBe(false);

    expect(
      hasRequiredAttestationHeaders({
        "x-device-id": "device-123",
        "x-app-version": "1.0.0",
        "x-app-attestation": "   ",
      }),
    ).toBe(false);
  });
});
