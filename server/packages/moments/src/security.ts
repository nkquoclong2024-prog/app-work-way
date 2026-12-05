import type { AuthProvider } from "./types.js";

export interface ModeratorPrincipal {
  readonly subject: string;
  readonly role: "ADMIN" | "MODERATOR";
}

export interface ModeratorAuthVerifier {
  verify(authorizationHeader: string | undefined): ModeratorPrincipal | null;
}

export interface VerifiedProviderIdentity {
  readonly provider: AuthProvider;
  readonly subject: string;
}

export interface ProviderTokenVerifier {
  verify(provider: AuthProvider, token: string): VerifiedProviderIdentity | null;
}

const UUID_REGEX =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const ISO_DATE_REGEX = /^(\d{4})-(\d{2})-(\d{2})$/;
const SHA256_REGEX = /^[0-9a-f]{64}$/;

export function isValidUuid(value: string): boolean {
  return UUID_REGEX.test(value.trim());
}

export function isValidSha256Hex(value: string): boolean {
  return SHA256_REGEX.test(value);
}

/**
 * Calculates completed calendar age in years at the given UTC reference timestamp.
 * Returns null if dateOfBirth is malformed or impossible (e.g. 2010-02-30) or in the future.
 */
export function calculateAgeYears(dateOfBirth: string, now: Date): number | null {
  const match = ISO_DATE_REGEX.exec(dateOfBirth.trim());
  if (!match) {
    return null;
  }
  const year = Number(match[1]);
  const month = Number(match[2]);
  const day = Number(match[3]);
  if (!Number.isInteger(year) || !Number.isInteger(month) || !Number.isInteger(day)) {
    return null;
  }
  if (month < 1 || month > 12 || day < 1 || day > 31) {
    return null;
  }
  const parsed = new Date(Date.UTC(year, month - 1, day));
  if (
    parsed.getUTCFullYear() !== year ||
    parsed.getUTCMonth() !== month - 1 ||
    parsed.getUTCDate() !== day
  ) {
    return null;
  }

  const nowYear = now.getUTCFullYear();
  const nowMonth = now.getUTCMonth() + 1;
  const nowDay = now.getUTCDate();

  let age = nowYear - year;
  if (nowMonth < month || (nowMonth === month && nowDay < day)) {
    age -= 1;
  }
  if (age < 0) {
    return null;
  }
  return age;
}

export function parseBearerToken(authorizationHeader: string | undefined): string | null {
  if (!authorizationHeader) {
    return null;
  }
  const prefix = "Bearer ";
  if (!authorizationHeader.startsWith(prefix)) {
    return null;
  }
  const token = authorizationHeader.slice(prefix.length).trim();
  return token.length > 0 ? token : null;
}

export function createDefaultProviderTokenVerifier(): ProviderTokenVerifier {
  return {
    verify(provider: AuthProvider, token: string): VerifiedProviderIdentity | null {
      const trimmed = token.trim();
      if (trimmed.length < 4) {
        return null;
      }
      return {
        provider,
        subject: `${provider.toLowerCase()}:${trimmed}`,
      };
    },
  };
}

export function createStaticModeratorBearerVerifier(
  tokens: Readonly<Record<string, ModeratorPrincipal>>,
): ModeratorAuthVerifier {
  return {
    verify(authorizationHeader: string | undefined): ModeratorPrincipal | null {
      const rawToken = parseBearerToken(authorizationHeader);
      if (!rawToken) {
        return null;
      }
      return tokens[rawToken] ?? null;
    },
  };
}
