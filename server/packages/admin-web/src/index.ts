export type AdminRole = "ADMIN" | "MODERATOR";

export interface AdminWebModuleManifest {
  readonly name: "admin-web";
  readonly allowedRoles: readonly AdminRole[];
  readonly requiresInternalAuth: true;
}

const ALLOWED_ROLES: readonly AdminRole[] = ["ADMIN", "MODERATOR"];

export function getAdminWebModuleManifest(): AdminWebModuleManifest {
  return {
    name: "admin-web",
    allowedRoles: ALLOWED_ROLES,
    requiresInternalAuth: true,
  };
}

export function canAccessAdminWeb(role: string): role is AdminRole {
  return role === "ADMIN" || role === "MODERATOR";
}
