import { describe, expect, it } from "vitest";
import { canAccessAdminWeb, getAdminWebModuleManifest } from "../src/index.js";

describe("@wordway/admin-web module boundary", () => {
  it("declares internal admin/moderation web shell per ADR-0001", () => {
    const manifest = getAdminWebModuleManifest();

    expect(manifest).toEqual({
      name: "admin-web",
      allowedRoles: ["ADMIN", "MODERATOR"],
      requiresInternalAuth: true,
    });
  });

  it("permits only ADMIN and MODERATOR roles", () => {
    expect(canAccessAdminWeb("ADMIN")).toBe(true);
    expect(canAccessAdminWeb("MODERATOR")).toBe(true);
    expect(canAccessAdminWeb("LEARNER")).toBe(false);
    expect(canAccessAdminWeb("")).toBe(false);
  });
});
