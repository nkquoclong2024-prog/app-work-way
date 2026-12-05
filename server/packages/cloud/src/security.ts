import { createHmac, timingSafeEqual } from "node:crypto";

export interface AttestationVerificationResult {
  readonly valid: boolean;
  readonly reason?: string;
}

/**
 * Verifies Android Play Integrity / iOS App Attest tokens bound to X-Device-Id (ADR-0003).
 */
export interface AppAttestationVerifier {
  verify(deviceId: string, token: string): Promise<AttestationVerificationResult> | AttestationVerificationResult;
}

export interface AdminPrincipal {
  readonly subject: string;
  readonly role: "ADMIN" | "MODERATOR";
}

export interface AdminAuthVerifier {
  verify(authorizationHeader: string | undefined): AdminPrincipal | null;
}

const UUID_REGEX =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const SEMVER_REGEX = /^(\d+)\.(\d+)\.(\d+)(?:-[0-9A-Za-z.-]+)?$/;

export function isValidUuid(value: string): boolean {
  return UUID_REGEX.test(value.trim());
}

export function isValidSemver(value: string): boolean {
  return SEMVER_REGEX.test(value.trim());
}

/**
 * Returns -1 if current < minimum, 0 if equal, 1 if current > minimum.
 */
export function compareSemver(current: string, minimum: string): number {
  const curMatch = SEMVER_REGEX.exec(current.trim());
  const minMatch = SEMVER_REGEX.exec(minimum.trim());
  if (!curMatch || !minMatch) {
    return -1;
  }
  for (let i = 1; i <= 3; i += 1) {
    const a = Number(curMatch[i]);
    const b = Number(minMatch[i]);
    if (a !== b) {
      return a < b ? -1 : 1;
    }
  }
  return 0;
}

export function signTestAttestationToken(deviceId: string, secret: string): string {
  const sig = createHmac("sha256", secret).update(deviceId.trim().toLowerCase()).digest("hex");
  return `ww-attest.${sig}`;
}

export function createHmacAttestationVerifier(secret: string): AppAttestationVerifier {
  return {
    verify(deviceId: string, token: string): AttestationVerificationResult {
      const trimmed = token.trim();
      if (trimmed.length < 16 || !trimmed.startsWith("ww-attest.")) {
        return { valid: false, reason: "Invalid attestation token format" };
      }
      const expected = signTestAttestationToken(deviceId, secret);
      const a = Buffer.from(trimmed, "utf8");
      const b = Buffer.from(expected, "utf8");
      if (a.length !== b.length || !timingSafeEqual(a, b)) {
        return { valid: false, reason: "Attestation signature mismatch" };
      }
      return { valid: true };
    },
  };
}

export function createStaticAdminBearerVerifier(
  tokens: Readonly<Record<string, AdminPrincipal>>,
): AdminAuthVerifier {
  return {
    verify(authorizationHeader: string | undefined): AdminPrincipal | null {
      if (!authorizationHeader) {
        return null;
      }
      const prefix = "Bearer ";
      if (!authorizationHeader.startsWith(prefix)) {
        return null;
      }
      const rawToken = authorizationHeader.slice(prefix.length).trim();
      if (!rawToken) {
        return null;
      }
      return tokens[rawToken] ?? null;
    },
  };
}
