import { createHash, generateKeyPairSync, sign, verify as verifyCryptoSignature } from "node:crypto";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { createGoogleTokenProvider } from "@wordway/server-auth";
import {
  AppAttestVerifier,
  buildCloudServiceFromEnv,
  CloudService,
  CompositeAttestationVerifier,
  createCloudHttpServer,
  InMemoryAppAttestKeyStore,
  InMemoryCloudStateStore,
  PlayIntegrityAttestationVerifier,
  RedisAppAttestKeyStore,
  signTestAttestationToken,
} from "../src/index.js";
import type {
  AppAttestAssertionDecoder,
  CloudErrorResponse,
  RedisCommandClient,
} from "../src/index.js";

const DEVICE_ANDROID = "11111111-1111-4111-8111-111111111111";
const DEVICE_IOS = "22222222-2222-4222-8222-222222222222";
const DEVICE_OTHER = "33333333-3333-4333-8333-333333333333";
const ANDROID_PACKAGE = "com.wordway.app";
const IOS_TEAM_ID = "AB12CD34EF";
const IOS_BUNDLE_ID = "com.wordway.app";

function buildSignedAppAttestToken(options: {
  readonly keyId: string;
  readonly deviceId: string;
  readonly teamId: string;
  readonly bundleId: string;
  readonly counter: number;
  readonly environment?: "production" | "development";
  readonly privateKey: ReturnType<typeof generateKeyPairSync>["privateKey"];
  readonly publicKeyJwk?: Record<string, unknown>;
  readonly tamperSignature?: boolean;
}): string {
  const rpIdHash = createHash("sha256")
    .update(`${options.teamId}.${options.bundleId}`, "utf8")
    .digest();
  const authData = Buffer.alloc(37);
  rpIdHash.copy(authData, 0);
  authData[32] = 0x01; // UP flag
  authData.writeUInt32BE(options.counter, 33);

  const clientData = JSON.stringify({
    device_id: options.deviceId.toLowerCase(),
    counter: options.counter,
  });
  const clientDataHash = createHash("sha256").update(clientData, "utf8").digest();
  const signedBytes = Buffer.concat([authData, clientDataHash]);
  const sig = sign("sha256", signedBytes, {
    key: options.privateKey,
    dsaEncoding: "ieee-p1363",
  });
  if (options.tamperSignature && sig[0] !== undefined) {
    sig[0] ^= 0xff;
  }

  return Buffer.from(
    JSON.stringify({
      key_id: options.keyId,
      device_id: options.deviceId.toLowerCase(),
      authenticator_data: authData.toString("base64url"),
      client_data: Buffer.from(clientData, "utf8").toString("base64url"),
      signature: sig.toString("base64url"),
      ...(options.publicKeyJwk ? { public_key_jwk: options.publicKeyJwk } : {}),
      environment: options.environment ?? "production",
    }),
    "utf8",
  ).toString("base64url");
}

describe("@wordway/cloud production App Attestation verifiers over HTTP (ADR-0003)", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  async function startServer(service: CloudService): Promise<string> {
    const server = createCloudHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    return `http://127.0.0.1:${addr.port}/api/cloud/v1`;
  }

  it("verifies Google Play Integrity tokens bound to X-Device-Id and rejects unrecognized, rooted, stale, or mismatched verdicts", async () => {
    const now = new Date("2026-12-05T14:00:00Z");
    const calls: Array<{ url: string; auth: string | null; body: string }> = [];

    const scenarios: Record<string, { status: number; payload: unknown }> = {
      "valid-play-token-123456": {
        status: 200,
        payload: {
          tokenPayloadExternal: {
            requestDetails: {
              requestPackageName: ANDROID_PACKAGE,
              nonce: Buffer.from(`${DEVICE_ANDROID}:challenge-1`, "utf8").toString("base64url"),
              timestampMillis: String(now.getTime() - 10_000),
            },
            appIntegrity: {
              appRecognitionVerdict: "PLAY_RECOGNIZED",
              packageName: ANDROID_PACKAGE,
              certificateSha256Digest: ["cert-digest-release-v1"],
            },
            deviceIntegrity: {
              deviceRecognitionVerdict: ["MEETS_DEVICE_INTEGRITY"],
            },
          },
        },
      },
      "wrong-package-token-1234": {
        status: 200,
        payload: {
          tokenPayloadExternal: {
            requestDetails: {
              requestPackageName: "com.cloned.wordway",
              nonce: DEVICE_ANDROID,
              timestampMillis: String(now.getTime()),
            },
            appIntegrity: {
              appRecognitionVerdict: "PLAY_RECOGNIZED",
              packageName: "com.cloned.wordway",
            },
            deviceIntegrity: {
              deviceRecognitionVerdict: ["MEETS_DEVICE_INTEGRITY"],
            },
          },
        },
      },
      "unrecognized-app-token-1": {
        status: 200,
        payload: {
          tokenPayloadExternal: {
            requestDetails: {
              requestPackageName: ANDROID_PACKAGE,
              nonce: DEVICE_ANDROID,
              timestampMillis: String(now.getTime()),
            },
            appIntegrity: {
              appRecognitionVerdict: "UNRECOGNIZED_VERSION",
              packageName: ANDROID_PACKAGE,
            },
            deviceIntegrity: {
              deviceRecognitionVerdict: ["MEETS_DEVICE_INTEGRITY"],
            },
          },
        },
      },
      "rooted-device-token-1234": {
        status: 200,
        payload: {
          tokenPayloadExternal: {
            requestDetails: {
              requestPackageName: ANDROID_PACKAGE,
              nonce: DEVICE_ANDROID,
              timestampMillis: String(now.getTime()),
            },
            appIntegrity: {
              appRecognitionVerdict: "PLAY_RECOGNIZED",
              packageName: ANDROID_PACKAGE,
            },
            deviceIntegrity: {
              deviceRecognitionVerdict: ["MEETS_BASIC_INTEGRITY"],
            },
          },
        },
      },
      "wrong-nonce-device-12345": {
        status: 200,
        payload: {
          tokenPayloadExternal: {
            requestDetails: {
              requestPackageName: ANDROID_PACKAGE,
              nonce: Buffer.from(DEVICE_OTHER, "utf8").toString("base64url"),
              timestampMillis: String(now.getTime()),
            },
            appIntegrity: {
              appRecognitionVerdict: "PLAY_RECOGNIZED",
              packageName: ANDROID_PACKAGE,
            },
            deviceIntegrity: {
              deviceRecognitionVerdict: ["MEETS_DEVICE_INTEGRITY"],
            },
          },
        },
      },
      "stale-timestamp-token-12": {
        status: 200,
        payload: {
          tokenPayloadExternal: {
            requestDetails: {
              requestPackageName: ANDROID_PACKAGE,
              nonce: DEVICE_ANDROID,
              timestampMillis: String(now.getTime() - 10 * 60 * 1000),
            },
            appIntegrity: {
              appRecognitionVerdict: "PLAY_RECOGNIZED",
              packageName: ANDROID_PACKAGE,
            },
            deviceIntegrity: {
              deviceRecognitionVerdict: ["MEETS_DEVICE_INTEGRITY"],
            },
          },
        },
      },
      "missing-timestamp-token-1": {
        status: 200,
        payload: {
          tokenPayloadExternal: {
            requestDetails: {
              requestPackageName: ANDROID_PACKAGE,
              nonce: DEVICE_ANDROID,
            },
            appIntegrity: {
              appRecognitionVerdict: "PLAY_RECOGNIZED",
              packageName: ANDROID_PACKAGE,
            },
            deviceIntegrity: {
              deviceRecognitionVerdict: ["MEETS_DEVICE_INTEGRITY"],
            },
          },
        },
      },
      "google-upstream-error-12": {
        status: 500,
        payload: { error: { message: "Backend error" } },
      },
    };

    const fakeFetch: typeof fetch = async (input, init) => {
      const url = typeof input === "string" ? input : input.toString();
      const bodyStr = typeof init?.body === "string" ? init.body : "";
      const headers = new Headers(init?.headers);
      calls.push({ url, auth: headers.get("authorization"), body: bodyStr });
      const parsed = JSON.parse(bodyStr) as { integrity_token: string };
      const match = scenarios[parsed.integrity_token] ?? { status: 400, payload: {} };
      return new Response(JSON.stringify(match.payload), {
        status: match.status,
        headers: { "content-type": "application/json" },
      });
    };

    const verifier = new PlayIntegrityAttestationVerifier({
      packageName: ANDROID_PACKAGE,
      accessToken: "ya29.prod-google-token",
      allowedCertificateSha256Digests: ["cert-digest-release-v1"],
      fetchImpl: fakeFetch,
      clock: () => now,
    });
    const baseUrl = await startServer(new CloudService({ attestationVerifier: verifier, clock: () => now }));

    const okRes = await fetch(`${baseUrl}/config`, {
      headers: {
        "x-device-id": DEVICE_ANDROID,
        "x-app-version": "1.0.0",
        "x-app-attestation": "valid-play-token-123456",
        "x-attestation-platform": "android",
      },
    });
    expect(okRes.status).toBe(200);
    expect(calls[0]?.url).toBe(
      `https://playintegrity.googleapis.com/v1/${ANDROID_PACKAGE}:decodeIntegrityToken`,
    );
    expect(calls[0]?.auth).toBe("Bearer ya29.prod-google-token");

    for (const badToken of [
      "wrong-package-token-1234",
      "unrecognized-app-token-1",
      "rooted-device-token-1234",
      "wrong-nonce-device-12345",
      "stale-timestamp-token-12",
      "missing-timestamp-token-1",
      "google-upstream-error-12",
    ]) {
      const res = await fetch(`${baseUrl}/config`, {
        headers: {
          "x-device-id": DEVICE_ANDROID,
          "x-app-version": "1.0.0",
          "x-app-attestation": badToken,
          "x-attestation-platform": "android",
        },
      });
      expect(res.status, `Expected 403 for ${badToken}`).toBe(403);
      const body = (await res.json()) as CloudErrorResponse;
      expect(body.code).toBe("ATTESTATION_INVALID");
    }

    // Play Integrity fetch must enforce bounded AbortSignal timeout and fail closed on hang.
    let seenSignal: AbortSignal | null | undefined;
    const hangingVerifier = new PlayIntegrityAttestationVerifier({
      packageName: ANDROID_PACKAGE,
      accessToken: "ya29.prod-google-token",
      timeoutMs: 30,
      fetchImpl: (_input, init) => {
        seenSignal = init?.signal;
        return new Promise((_resolve, reject) => {
          init?.signal?.addEventListener("abort", () => {
            reject(init.signal?.reason ?? new Error("timeout"));
          });
        });
      },
      clock: () => now,
    });
    const timeoutRes = await hangingVerifier.verify(DEVICE_ANDROID, "hanging-play-token-12345");
    expect(timeoutRes.valid).toBe(false);
    expect(seenSignal).toBeInstanceOf(AbortSignal);
  });

  it("verifies Apple App Attest ES256 assertions & custom CBOR decoder with team/bundle, key binding, and monotonic counter", async () => {
    const { privateKey, publicKey } = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const publicKeyJwk = publicKey.export({ format: "jwk" }) as Record<string, unknown>;

    const verifier = new AppAttestVerifier({
      teamId: IOS_TEAM_ID,
      bundleId: IOS_BUNDLE_ID,
    });
    const baseUrl = await startServer(new CloudService({ attestationVerifier: verifier }));

    // Valid assertion with counter=1 succeeds.
    const token1 = buildSignedAppAttestToken({
      keyId: "ios-key-001",
      deviceId: DEVICE_IOS,
      teamId: IOS_TEAM_ID,
      bundleId: IOS_BUNDLE_ID,
      counter: 1,
      privateKey,
      publicKeyJwk,
    });
    expect(
      (
        await fetch(`${baseUrl}/config`, {
          headers: {
            "x-device-id": DEVICE_IOS,
            "x-app-version": "1.0.0",
            "x-app-attestation": token1,
            "x-attestation-platform": "ios",
          },
        })
      ).status,
    ).toBe(200);

    // Replayed assertion with same counter=1 is rejected (403).
    expect(
      (
        await fetch(`${baseUrl}/config`, {
          headers: {
            "x-device-id": DEVICE_IOS,
            "x-app-version": "1.0.0",
            "x-app-attestation": token1,
            "x-attestation-platform": "ios",
          },
        })
      ).status,
    ).toBe(403);

    // Next assertion with counter=2 succeeds.
    const token2 = buildSignedAppAttestToken({
      keyId: "ios-key-001",
      deviceId: DEVICE_IOS,
      teamId: IOS_TEAM_ID,
      bundleId: IOS_BUNDLE_ID,
      counter: 2,
      privateKey,
      publicKeyJwk,
    });
    expect(
      (
        await fetch(`${baseUrl}/config`, {
          headers: {
            "x-device-id": DEVICE_IOS,
            "x-app-version": "1.0.0",
            "x-app-attestation": token2,
            "x-attestation-platform": "ios",
          },
        })
      ).status,
    ).toBe(200);

    // Reusing ios-key-001 for a DIFFERENT X-Device-Id is rejected (403).
    const crossDeviceToken = buildSignedAppAttestToken({
      keyId: "ios-key-001",
      deviceId: DEVICE_OTHER,
      teamId: IOS_TEAM_ID,
      bundleId: IOS_BUNDLE_ID,
      counter: 3,
      privateKey,
      publicKeyJwk,
    });
    expect(
      (
        await fetch(`${baseUrl}/config`, {
          headers: {
            "x-device-id": DEVICE_OTHER,
            "x-app-version": "1.0.0",
            "x-app-attestation": crossDeviceToken,
            "x-attestation-platform": "ios",
          },
        })
      ).status,
    ).toBe(403);

    // Wrong teamId/bundleId, tampered signature, and development environment are all rejected (403).
    const wrongBundle = buildSignedAppAttestToken({
      keyId: "ios-key-002",
      deviceId: DEVICE_OTHER,
      teamId: IOS_TEAM_ID,
      bundleId: "com.other.app",
      counter: 1,
      privateKey,
      publicKeyJwk,
    });
    const tamperedSig = buildSignedAppAttestToken({
      keyId: "ios-key-003",
      deviceId: DEVICE_OTHER,
      teamId: IOS_TEAM_ID,
      bundleId: IOS_BUNDLE_ID,
      counter: 1,
      privateKey,
      publicKeyJwk,
      tamperSignature: true,
    });
    const devEnvToken = buildSignedAppAttestToken({
      keyId: "ios-key-004",
      deviceId: DEVICE_OTHER,
      teamId: IOS_TEAM_ID,
      bundleId: IOS_BUNDLE_ID,
      counter: 1,
      environment: "development",
      privateKey,
      publicKeyJwk,
    });
    for (const bad of [wrongBundle, tamperedSig, devEnvToken]) {
      expect(
        (
          await fetch(`${baseUrl}/config`, {
            headers: {
              "x-device-id": DEVICE_OTHER,
              "x-app-version": "1.0.0",
              "x-app-attestation": bad,
              "x-attestation-platform": "ios",
            },
          })
        ).status,
      ).toBe(403);
    }

    // Injectable CBOR assertionDecoder port works and enforces team/bundle + device binding.
    const decoder: AppAttestAssertionDecoder = {
      verifyPayload({ token, expectedAppIdHashHex }) {
        if (token === "cbor-valid-ios-token") {
          return {
            valid: true,
            keyId: "cbor-key-1",
            appIdHashHex: expectedAppIdHashHex,
            boundDeviceId: DEVICE_IOS,
            counter: 1,
            environment: "production",
          };
        }
        return {
          valid: true,
          keyId: "cbor-key-bad",
          appIdHashHex: "0".repeat(64),
          boundDeviceId: DEVICE_IOS,
          environment: "production",
        };
      },
    };
    const customUrl = await startServer(
      new CloudService({
        attestationVerifier: new AppAttestVerifier({
          teamId: IOS_TEAM_ID,
          bundleId: IOS_BUNDLE_ID,
          assertionDecoder: decoder,
        }),
      }),
    );

    expect(
      (
        await fetch(`${customUrl}/config`, {
          headers: {
            "x-device-id": DEVICE_IOS,
            "x-app-version": "1.0.0",
            "x-app-attestation": "cbor-valid-ios-token",
            "x-attestation-platform": "ios",
          },
        })
      ).status,
    ).toBe(200);

    expect(
      (
        await fetch(`${customUrl}/config`, {
          headers: {
            "x-device-id": DEVICE_IOS,
            "x-app-version": "1.0.0",
            "x-app-attestation": "cbor-wrong-appid-hash",
            "x-attestation-platform": "ios",
          },
        })
      ).status,
    ).toBe(403);
  });

  it("CompositeAttestationVerifier routes android/ios platforms and unconditionally rejects ww-attest.* dev tokens", async () => {
    let androidCalls = 0;
    let iosCalls = 0;

    const composite = new CompositeAttestationVerifier({
      androidVerifier: {
        verify(_deviceId, token) {
          androidCalls += 1;
          return { valid: token === "android-valid-token-1234" };
        },
      },
      iosVerifier: {
        verify(_deviceId, token) {
          iosCalls += 1;
          return { valid: token === "ios-valid-token-12345678" };
        },
      },
      nodeEnv: "production",
    });

    const baseUrl = await startServer(new CloudService({ attestationVerifier: composite }));

    // Android routes to androidVerifier.
    expect(
      (
        await fetch(`${baseUrl}/config`, {
          headers: {
            "x-device-id": DEVICE_ANDROID,
            "x-app-version": "1.0.0",
            "x-app-attestation": "android-valid-token-1234",
            "x-attestation-platform": "android",
          },
        })
      ).status,
    ).toBe(200);
    expect(androidCalls).toBe(1);
    expect(iosCalls).toBe(0);

    // iOS routes to iosVerifier.
    expect(
      (
        await fetch(`${baseUrl}/config`, {
          headers: {
            "x-device-id": DEVICE_IOS,
            "x-app-version": "1.0.0",
            "x-app-attestation": "ios-valid-token-12345678",
            "x-attestation-platform": "ios",
          },
        })
      ).status,
    ).toBe(200);
    expect(iosCalls).toBe(1);

    // Missing or unsupported X-Attestation-Platform is rejected (403).
    expect(
      (
        await fetch(`${baseUrl}/config`, {
          headers: {
            "x-device-id": DEVICE_ANDROID,
            "x-app-version": "1.0.0",
            "x-app-attestation": "android-valid-token-1234",
          },
        })
      ).status,
    ).toBe(403);

    expect(
      (
        await fetch(`${baseUrl}/config`, {
          headers: {
            "x-device-id": DEVICE_ANDROID,
            "x-app-version": "1.0.0",
            "x-app-attestation": "android-valid-token-1234",
            "x-attestation-platform": "web",
          },
        })
      ).status,
    ).toBe(403);

    // Dev HMAC token (ww-attest.*) is unconditionally rejected WITHOUT reaching platform verifiers.
    const devToken = signTestAttestationToken(DEVICE_ANDROID, "dev-secret");
    const devRes = await fetch(`${baseUrl}/config`, {
      headers: {
        "x-device-id": DEVICE_ANDROID,
        "x-app-version": "1.0.0",
        "x-app-attestation": devToken,
        "x-attestation-platform": "android",
      },
    });
    expect(devRes.status).toBe(403);
    const devBody = (await devRes.json()) as CloudErrorResponse;
    expect(devBody.code).toBe("ATTESTATION_INVALID");
    expect(devBody.message).toMatch(/ww-attest|production/i);
    expect(androidCalls).toBe(1);
    expect(iosCalls).toBe(1);
  });

  it("exchanges Play Integrity service account JSON via signed RS256 OAuth2 JWT with 60s-before-expiry caching and never sends raw JSON in Authorization", async () => {
    let nowMs = Date.parse("2026-12-05T14:00:00Z");
    const rsa = generateKeyPairSync("rsa", { modulusLength: 2048 });
    const privateKeyPem = rsa.privateKey.export({ format: "pem", type: "pkcs8" }).toString();
    const serviceAccountJson = JSON.stringify({
      client_email: "play-integrity@wordway-prod.iam.gserviceaccount.com",
      private_key: privateKeyPem,
      token_uri: "https://oauth2.googleapis.com/token",
    });

    let oauthCalls = 0;
    const playAuthHeaders: string[] = [];

    const fakeFetch: typeof fetch = async (input, init) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url === "https://oauth2.googleapis.com/token") {
        oauthCalls += 1;
        const params = new URLSearchParams(String(init?.body ?? ""));
        expect(params.get("grant_type")).toBe("urn:ietf:params:oauth:grant-type:jwt-bearer");
        const assertion = params.get("assertion") ?? "";
        const parts = assertion.split(".");
        expect(parts).toHaveLength(3);

        const header = JSON.parse(Buffer.from(parts[0] ?? "", "base64url").toString("utf8")) as {
          alg: string;
          typ: string;
        };
        const claims = JSON.parse(Buffer.from(parts[1] ?? "", "base64url").toString("utf8")) as {
          iss: string;
          scope: string;
          aud: string;
          iat: number;
          exp: number;
        };
        expect(header).toEqual({ alg: "RS256", typ: "JWT" });
        expect(claims.iss).toBe("play-integrity@wordway-prod.iam.gserviceaccount.com");
        expect(claims.scope).toBe("https://www.googleapis.com/auth/playintegrity");
        expect(claims.aud).toBe("https://oauth2.googleapis.com/token");
        expect(claims.exp - claims.iat).toBe(3600);

        const sigOk = verifyCryptoSignature(
          "RSA-SHA256",
          Buffer.from(`${parts[0]}.${parts[1]}`, "utf8"),
          rsa.publicKey,
          Buffer.from(parts[2] ?? "", "base64url"),
        );
        expect(sigOk).toBe(true);

        return new Response(
          JSON.stringify({
            access_token: `ya29.play-oauth-token-${oauthCalls}`,
            expires_in: 3600,
          }),
          { status: 200, headers: { "content-type": "application/json" } },
        );
      }

      const headers = new Headers(init?.headers);
      const auth = headers.get("authorization") ?? "";
      playAuthHeaders.push(auth);
      expect(auth).not.toContain("private_key");
      expect(auth).not.toContain("client_email");
      expect(auth).not.toContain("{");

      return new Response(
        JSON.stringify({
          tokenPayloadExternal: {
            requestDetails: {
              requestPackageName: "com.wordway.android",
              nonce: DEVICE_ANDROID,
              timestampMillis: String(nowMs),
            },
            appIntegrity: {
              appRecognitionVerdict: "PLAY_RECOGNIZED",
              packageName: "com.wordway.android",
            },
            deviceIntegrity: {
              deviceRecognitionVerdict: ["MEETS_DEVICE_INTEGRITY"],
            },
          },
        }),
        { status: 200, headers: { "content-type": "application/json" } },
      );
    };

    const tokenProvider = createGoogleTokenProvider({
      serviceAccountJson,
      scope: "https://www.googleapis.com/auth/playintegrity",
      fetchImpl: fakeFetch,
      clock: () => new Date(nowMs),
    });
    expect(await tokenProvider()).toBe("ya29.play-oauth-token-1");
    expect(oauthCalls).toBe(1);

    // Wire end-to-end through buildCloudServiceFromEnv with WORDWAY_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON.
    const ec = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const jwksJson = JSON.stringify({
      keys: [
        {
          ...(ec.publicKey.export({ format: "jwk" }) as Record<string, unknown>),
          kid: "k1",
          use: "sig",
          alg: "ES256",
        },
      ],
    });
    const service = buildCloudServiceFromEnv(
      {
        NODE_ENV: "production",
        REDIS_URL: "redis://redis.internal:6379/0",
        WORDWAY_INFERENCE_URL: "http://inference.internal:8090",
        WORDWAY_PLAY_INTEGRITY_PACKAGE_NAME: "com.wordway.android",
        WORDWAY_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON: serviceAccountJson,
        WORDWAY_APP_ATTEST_TEAM_ID: IOS_TEAM_ID,
        WORDWAY_APP_ATTEST_BUNDLE_ID: IOS_BUNDLE_ID,
        WORDWAY_OIDC_ISSUER: "https://sso.wordway.app",
        WORDWAY_OIDC_AUDIENCE: "wordway-admin",
        WORDWAY_OIDC_JWKS_JSON: jwksJson,
      },
      {
        stateStore: new InMemoryCloudStateStore(),
        clock: () => new Date(nowMs),
        fetchImpl: fakeFetch,
      },
    );
    const baseUrl = await startServer(service);

    // 1st call triggers OAuth exchange for the verifier's own provider -> oauthCalls = 2
    const res1 = await fetch(`${baseUrl}/config`, {
      headers: {
        "x-device-id": DEVICE_ANDROID,
        "x-app-version": "1.0.0",
        "x-app-attestation": "play-integrity-live-token-1",
        "x-attestation-platform": "android",
      },
    });
    expect(res1.status).toBe(200);
    expect(oauthCalls).toBe(2);
    expect(playAuthHeaders[0]).toBe("Bearer ya29.play-oauth-token-2");

    // 2nd call 30 minutes later reuses cached OAuth token (no extra exchange)
    nowMs += 30 * 60 * 1000;
    const res2 = await fetch(`${baseUrl}/config`, {
      headers: {
        "x-device-id": DEVICE_ANDROID,
        "x-app-version": "1.0.0",
        "x-app-attestation": "play-integrity-live-token-2",
        "x-attestation-platform": "android",
      },
    });
    expect(res2.status).toBe(200);
    expect(oauthCalls).toBe(2);
    expect(playAuthHeaders[1]).toBe("Bearer ya29.play-oauth-token-2");

    // 3rd call 59s before expiry refreshes OAuth token automatically
    nowMs += 29 * 60 * 1000 + 2 * 1000;
    const res3 = await fetch(`${baseUrl}/config`, {
      headers: {
        "x-device-id": DEVICE_ANDROID,
        "x-app-version": "1.0.0",
        "x-app-attestation": "play-integrity-live-token-3",
        "x-attestation-platform": "android",
      },
    });
    expect(res3.status).toBe(200);
    expect(oauthCalls).toBe(3);
    expect(playAuthHeaders[2]).toBe("Bearer ya29.play-oauth-token-3");

    // Passing raw service-account JSON into accessToken is refused without sending it
    const misconfigured = new PlayIntegrityAttestationVerifier({
      packageName: "com.wordway.android",
      accessToken: serviceAccountJson,
      fetchImpl: fakeFetch,
      clock: () => new Date(nowMs),
    });
    const badRes = await misconfigured.verify(DEVICE_ANDROID, "play-integrity-live-token-4");
    expect(badRes.valid).toBe(false);
    expect(playAuthHeaders).toHaveLength(3);
  });

  it("AppAttestVerifier rejects forged self-supplied public keys when requirePreRegisteredKey=true and blocks counter replay across replicas sharing RedisAppAttestKeyStore", async () => {
    const kv = new Map<string, string>();
    const sharedRedis: RedisCommandClient = {
      async get(key) {
        return kv.get(key) ?? null;
      },
      async set(key, value, options) {
        if (options?.nx && kv.has(key)) return null;
        kv.set(key, value);
        return "OK";
      },
      async del(key) {
        return kv.delete(key) ? 1 : 0;
      },
      async incr(key) {
        const next = Number.parseInt(kv.get(key) ?? "0", 10) + 1;
        kv.set(key, String(next));
        return next;
      },
      async decr(key) {
        const next = Number.parseInt(kv.get(key) ?? "0", 10) - 1;
        kv.set(key, String(next));
        return next;
      },
      async expire() {
        return 1;
      },
      async pexpire() {
        return 1;
      },
      async zadd() {
        return 1;
      },
      async zrem() {
        return 0;
      },
      async zremrangebyscore() {
        return 0;
      },
      async zcard() {
        return 0;
      },
      async zrangeWithScores() {
        return [];
      },
      async eval(_script, keys, args) {
        const [bKey = "", cKey = ""] = keys;
        if (!kv.has(bKey)) return 0;
        const cur = Number.parseInt(kv.get(cKey) ?? "-1", 10);
        const nxt = Number.parseInt(args[0] ?? "", 10);
        if (!Number.isInteger(cur) || !Number.isInteger(nxt) || nxt <= cur) return 0;
        kv.set(cKey, String(nxt));
        return 1;
      },
      async ping() {
        return "PONG";
      },
      async quit() {},
    };

    const storeReplica1 = new RedisAppAttestKeyStore(sharedRedis);
    const storeReplica2 = new RedisAppAttestKeyStore(sharedRedis);
    const verifierReplica1 = new AppAttestVerifier({
      teamId: IOS_TEAM_ID,
      bundleId: IOS_BUNDLE_ID,
      keyStore: storeReplica1,
      requirePreRegisteredKey: true,
    });
    const verifierReplica2 = new AppAttestVerifier({
      teamId: IOS_TEAM_ID,
      bundleId: IOS_BUNDLE_ID,
      keyStore: storeReplica2,
      requirePreRegisteredKey: true,
    });

    const legitKey = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const legitJwk = legitKey.publicKey.export({ format: "jwk" }) as Record<string, unknown>;
    const attackerKey = generateKeyPairSync("ec", { namedCurve: "P-256" });
    const attackerJwk = attackerKey.publicKey.export({ format: "jwk" }) as Record<string, unknown>;

    // 1. Unregistered key with attacker's self-supplied public_key_jwk MUST be rejected
    const forgedUnregistered = buildSignedAppAttestToken({
      keyId: "attacker-unregistered-key",
      deviceId: DEVICE_IOS,
      teamId: IOS_TEAM_ID,
      bundleId: IOS_BUNDLE_ID,
      counter: 1,
      privateKey: attackerKey.privateKey,
      publicKeyJwk: attackerJwk,
    });
    const resUnreg = await verifierReplica1.verify(DEVICE_IOS, forgedUnregistered);
    expect(resUnreg.valid).toBe(false);

    // 2. Register legitimate key binding (initial counter=0) in Redis key registry
    await storeReplica1.saveKeyBinding({
      keyId: "trusted-ios-key-1",
      deviceId: DEVICE_IOS,
      lastCounter: 0,
      publicKeyJwk: legitJwk,
    });

    // 3. Attacker trying to sign for registered keyId with forged keypair + self-supplied JWK MUST fail
    const forgedSwap = buildSignedAppAttestToken({
      keyId: "trusted-ios-key-1",
      deviceId: DEVICE_IOS,
      teamId: IOS_TEAM_ID,
      bundleId: IOS_BUNDLE_ID,
      counter: 1,
      privateKey: attackerKey.privateKey,
      publicKeyJwk: attackerJwk,
    });
    const resSwap = await verifierReplica1.verify(DEVICE_IOS, forgedSwap);
    expect(resSwap.valid).toBe(false);

    // 4. Legitimate device signs counter=1 WITHOUT sending any public key in token -> succeeds on replica 1
    const legitCounter1 = buildSignedAppAttestToken({
      keyId: "trusted-ios-key-1",
      deviceId: DEVICE_IOS,
      teamId: IOS_TEAM_ID,
      bundleId: IOS_BUNDLE_ID,
      counter: 1,
      privateKey: legitKey.privateKey,
    });
    expect((await verifierReplica1.verify(DEVICE_IOS, legitCounter1)).valid).toBe(true);

    // 5. Replaying counter=1 against SEPARATE replica 2 fails (Redis-backed replay protection)
    const replayOnReplica2 = await verifierReplica2.verify(DEVICE_IOS, legitCounter1);
    expect(replayOnReplica2.valid).toBe(false);
    expect(replayOnReplica2.reason).toMatch(/replay/i);

    // 6. Legitimate device signs counter=2 -> succeeds on replica 2, then replay fails on replica 1
    const legitCounter2 = buildSignedAppAttestToken({
      keyId: "trusted-ios-key-1",
      deviceId: DEVICE_IOS,
      teamId: IOS_TEAM_ID,
      bundleId: IOS_BUNDLE_ID,
      counter: 2,
      privateKey: legitKey.privateKey,
    });
    expect((await verifierReplica2.verify(DEVICE_IOS, legitCounter2)).valid).toBe(true);
    expect((await verifierReplica1.verify(DEVICE_IOS, legitCounter2)).valid).toBe(false);

    // InMemoryAppAttestKeyStore also enforces getKeyBinding / saveKeyBinding / advanceCounter
    const memStore = new InMemoryAppAttestKeyStore();
    expect(await memStore.getKeyBinding("missing")).toBeNull();
    await memStore.saveKeyBinding({
      keyId: "mem-k1",
      deviceId: DEVICE_IOS,
      lastCounter: 0,
      publicKeyJwk: legitJwk,
    });
    expect(await memStore.advanceCounter("mem-k1", 1)).toBe(true);
    expect(await memStore.advanceCounter("mem-k1", 1)).toBe(false);
    expect((await memStore.getKeyBinding("mem-k1"))?.lastCounter).toBe(1);
  });
});
