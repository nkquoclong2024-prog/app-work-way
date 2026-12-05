import { createHash, generateKeyPairSync, sign } from "node:crypto";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import {
  AppAttestVerifier,
  CloudService,
  CompositeProductionAttestationVerifier,
  createCloudHttpServer,
  PlayIntegrityAttestationVerifier,
  signTestAttestationToken,
  type AppAttestAssertionDecoder,
  type CloudErrorResponse,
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
  readonly publicKeyJwk: Record<string, unknown>;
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
      public_key_jwk: options.publicKeyJwk,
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

  it("CompositeProductionAttestationVerifier routes android/ios platforms and unconditionally rejects ww-attest.* dev tokens", async () => {
    let androidCalls = 0;
    let iosCalls = 0;

    const composite = new CompositeProductionAttestationVerifier({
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
});
