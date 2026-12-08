import { createHash, createHmac } from "node:crypto";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import {
  LocalFallbackObjectStorage,
  MomentsService,
  PostgresMomentsRepository,
  S3CompatibleObjectStorage,
  assertProductionMomentsEnv,
  buildMomentsServiceFromEnv,
  createMomentsHttpServer,
  parseMomentsEnv,
  runMomentsMigrations,
} from "../src/index.js";
import type { AuthSessionResponse, MediaUploadResponse, MomentSummary } from "../src/index.js";
import { createInMemoryPostgresExecutor } from "./helpers/in-memory-postgres-executor.js";

function sha256Hex(value: string): string {
  return createHash("sha256").update(value, "utf8").digest("hex");
}

function hmacSha256(key: string | Buffer, data: string): Buffer {
  return createHmac("sha256", key).update(data, "utf8").digest();
}

function deriveAwsSigningKey(
  secretAccessKey: string,
  dateStamp: string,
  region: string,
  service = "s3",
): Buffer {
  const kDate = hmacSha256(`AWS4${secretAccessKey}`, dateStamp);
  const kRegion = hmacSha256(kDate, region);
  const kService = hmacSha256(kRegion, service);
  return hmacSha256(kService, "aws4_request");
}

function encodeAwsUriComponent(value: string): string {
  return encodeURIComponent(value).replace(
    /[!'()*]/g,
    (ch) => `%${ch.charCodeAt(0).toString(16).toUpperCase()}`,
  );
}

describe("Slice 1: S3 / Cloudflare R2 ObjectStorageAdapter (SigV4 presign + DELETE)", () => {
  it("generates an independently verifiable AWS SigV4 presigned PUT URL bound to bucket, key, content-type, and 15-min TTL for Cloudflare R2 and builds CDN public URLs", () => {
    const fixedNow = new Date("2026-12-05T12:00:00.000Z");
    const secret = "r2-secret-key-0123456789abcdef";
    const storage = new S3CompatibleObjectStorage({
      endpoint: "https://acct123.r2.cloudflarestorage.com",
      bucket: "wordway-moments",
      region: "auto",
      accessKeyId: "AKIAWORDWAYR2KEY",
      secretAccessKey: secret,
      publicBaseUrl: "https://cdn.wordway.app/",
      clock: () => fixedNow,
    });

    const objectKey = "moments/acc-123/photo-1.webp";
    const signed = storage.createPresignedUploadUrl({
      objectKey,
      contentType: "image/webp",
      expiresInSeconds: 900,
    });

    expect(signed.expiresAtUtc).toBe("2026-12-05T12:15:00.000Z");
    expect(storage.buildPublicUrl(objectKey)).toBe(
      "https://cdn.wordway.app/moments/acc-123/photo-1.webp",
    );

    const parsed = new URL(signed.uploadUrl);
    expect(parsed.origin).toBe("https://acct123.r2.cloudflarestorage.com");
    expect(parsed.pathname).toBe("/wordway-moments/moments/acc-123/photo-1.webp");
    expect(parsed.searchParams.get("X-Amz-Algorithm")).toBe("AWS4-HMAC-SHA256");
    expect(parsed.searchParams.get("X-Amz-Credential")).toBe(
      "AKIAWORDWAYR2KEY/20261205/auto/s3/aws4_request",
    );
    expect(parsed.searchParams.get("X-Amz-Date")).toBe("20261205T120000Z");
    expect(parsed.searchParams.get("X-Amz-Expires")).toBe("900");
    expect(parsed.searchParams.get("X-Amz-SignedHeaders")).toBe("content-type;host");

    const actualSig = parsed.searchParams.get("X-Amz-Signature");
    expect(actualSig).toMatch(/^[0-9a-f]{64}$/);

    // Independent SigV4 recomputation from the spec (no shared helper code with implementation)
    const canonicalQueryPairs: Array<[string, string]> = [];
    for (const [k, v] of parsed.searchParams.entries()) {
      if (k !== "X-Amz-Signature") {
        canonicalQueryPairs.push([encodeAwsUriComponent(k), encodeAwsUriComponent(v)]);
      }
    }
    canonicalQueryPairs.sort(([ka, va], [kb, vb]) =>
      ka === kb ? va.localeCompare(vb) : ka.localeCompare(kb),
    );
    const canonicalQuery = canonicalQueryPairs.map(([k, v]) => `${k}=${v}`).join("&");
    const canonicalRequest = [
      "PUT",
      "/wordway-moments/moments/acc-123/photo-1.webp",
      canonicalQuery,
      "content-type:image/webp\nhost:acct123.r2.cloudflarestorage.com\n",
      "content-type;host",
      "UNSIGNED-PAYLOAD",
    ].join("\n");
    const stringToSign = [
      "AWS4-HMAC-SHA256",
      "20261205T120000Z",
      "20261205/auto/s3/aws4_request",
      sha256Hex(canonicalRequest),
    ].join("\n");
    const expectedSig = hmacSha256(
      deriveAwsSigningKey(secret, "20261205", "auto"),
      stringToSign,
    ).toString("hex");

    expect(actualSig).toBe(expectedSig);

    // When contentLength and sha256 are supplied, SigV4 binds exact content-length and x-amz-content-sha256
    const digest = "f".repeat(64);
    const strictSigned = storage.createPresignedUploadUrl({
      objectKey,
      contentType: "image/webp",
      contentLength: 42100,
      sha256: digest,
      expiresInSeconds: 900,
    });
    const strictParsed = new URL(strictSigned.uploadUrl);
    expect(strictParsed.searchParams.get("X-Amz-SignedHeaders")).toBe(
      "content-length;content-type;host;x-amz-content-sha256",
    );
    const strictQueryPairs: Array<[string, string]> = [];
    for (const [k, v] of strictParsed.searchParams.entries()) {
      if (k !== "X-Amz-Signature") {
        strictQueryPairs.push([encodeAwsUriComponent(k), encodeAwsUriComponent(v)]);
      }
    }
    strictQueryPairs.sort(([ka, va], [kb, vb]) =>
      ka === kb ? va.localeCompare(vb) : ka.localeCompare(kb),
    );
    const strictCanonicalRequest = [
      "PUT",
      "/wordway-moments/moments/acc-123/photo-1.webp",
      strictQueryPairs.map(([k, v]) => `${k}=${v}`).join("&"),
      `content-length:42100\ncontent-type:image/webp\nhost:acct123.r2.cloudflarestorage.com\nx-amz-content-sha256:${digest}\n`,
      "content-length;content-type;host;x-amz-content-sha256",
      digest,
    ].join("\n");
    const strictStringToSign = [
      "AWS4-HMAC-SHA256",
      "20261205T120000Z",
      "20261205/auto/s3/aws4_request",
      sha256Hex(strictCanonicalRequest),
    ].join("\n");
    const strictExpectedSig = hmacSha256(
      deriveAwsSigningKey(secret, "20261205", "auto"),
      strictStringToSign,
    ).toString("hex");
    expect(strictParsed.searchParams.get("X-Amz-Signature")).toBe(strictExpectedSig);
  });

  it("signs MinIO HTTP DELETE requests with AWS SigV4 Authorization header, succeeds on 204/404, and throws on 500", async () => {
    const fixedNow = new Date("2026-12-06T12:00:00.000Z");
    const secret = "minio-secret-key-987654321";
    const captured: Array<{ url: string; method: string; headers: Record<string, string> }> = [];
    let nextStatus = 204;

    const storage = new S3CompatibleObjectStorage({
      endpoint: "http://minio:9000",
      bucket: "wordway-moments",
      region: "us-east-1",
      accessKeyId: "wordwayminio",
      secretAccessKey: secret,
      publicBaseUrl: "http://127.0.0.1:9000/wordway-moments",
      clock: () => fixedNow,
      fetchImpl: async (input, init) => {
        const headers: Record<string, string> = {};
        if (init?.headers) {
          const h = new Headers(init.headers);
          h.forEach((value, key) => {
            headers[key.toLowerCase()] = value;
          });
        }
        captured.push({
          url: String(input),
          method: init?.method ?? "GET",
          headers,
        });
        return new Response(null, { status: nextStatus });
      },
    });

    await storage.deleteObject("moments/acc-9/img-1.jpg");
    expect(captured).toHaveLength(1);
    const req = captured[0];
    expect(req?.method).toBe("DELETE");
    expect(req?.url).toBe("http://minio:9000/wordway-moments/moments/acc-9/img-1.jpg");
    expect(req?.headers["x-amz-date"]).toBe("20261206T120000Z");
    expect(req?.headers["x-amz-content-sha256"]).toBe(sha256Hex(""));

    const emptyHash = sha256Hex("");
    const canonicalRequest = [
      "DELETE",
      "/wordway-moments/moments/acc-9/img-1.jpg",
      "",
      `host:minio:9000\nx-amz-content-sha256:${emptyHash}\nx-amz-date:20261206T120000Z\n`,
      "host;x-amz-content-sha256;x-amz-date",
      emptyHash,
    ].join("\n");
    const stringToSign = [
      "AWS4-HMAC-SHA256",
      "20261206T120000Z",
      "20261206/us-east-1/s3/aws4_request",
      sha256Hex(canonicalRequest),
    ].join("\n");
    const expectedSig = hmacSha256(
      deriveAwsSigningKey(secret, "20261206", "us-east-1"),
      stringToSign,
    ).toString("hex");
    expect(req?.headers["authorization"]).toBe(
      `AWS4-HMAC-SHA256 Credential=wordwayminio/20261206/us-east-1/s3/aws4_request, SignedHeaders=host;x-amz-content-sha256;x-amz-date, Signature=${expectedSig}`,
    );

    // 404 is treated as idempotent delete success
    nextStatus = 404;
    await expect(storage.deleteObject("moments/acc-9/already-gone.jpg")).resolves.toBeUndefined();

    // 500 throws so caller retains entry in hard-delete queue for retry
    nextStatus = 500;
    await expect(storage.deleteObject("moments/acc-9/retry-me.jpg")).rejects.toThrow(/500/);
  });

  it("LocalFallbackObjectStorage builds deterministic URLs and records deleted keys for local dev/tests", async () => {
    const fixedNow = new Date("2026-12-05T10:00:00.000Z");
    const local = new LocalFallbackObjectStorage({
      publicBaseUrl: "https://cdn.wordway.app/",
      clock: () => fixedNow,
    });

    const upload = local.createPresignedUploadUrl({
      objectKey: "moments/acc-1/pic.webp",
      contentType: "image/webp",
      expiresInSeconds: 900,
    });
    expect(upload.expiresAtUtc).toBe("2026-12-05T10:15:00.000Z");
    expect(upload.uploadUrl).toContain("https://cdn.wordway.app/upload/moments/acc-1/pic.webp");
    expect(local.buildPublicUrl("moments/acc-1/pic.webp")).toBe(
      "https://cdn.wordway.app/moments/acc-1/pic.webp",
    );

    await local.deleteObject("moments/acc-1/pic.webp");
    expect(local.getDeletedKeys()).toEqual(["moments/acc-1/pic.webp"]);

    // Bounded deletedKeys eviction prevents unbounded memory growth
    const bounded = new LocalFallbackObjectStorage({ maxDeletedKeys: 2 });
    await bounded.deleteObject("moments/acc-1/a.webp");
    await bounded.deleteObject("moments/acc-1/b.webp");
    await bounded.deleteObject("moments/acc-1/c.webp");
    expect(bounded.getDeletedKeys()).toEqual(["moments/acc-1/b.webp", "moments/acc-1/c.webp"]);
  });
});

describe("Slice 2: HTTP S3/R2 presigned uploads, 24h hard-delete draining, 90d cleanup & production env guard", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];
  const SAMPLE_SHA = "b".repeat(64);

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  async function mountServer(service: MomentsService): Promise<string> {
    const server = createMomentsHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    return `http://127.0.0.1:${addr.port}/api/moments/v1`;
  }

  it("issues SigV4 upload URLs over HTTP, drains 24h hard-delete queue with retry on S3 failure, and retires 90d inactive PublicMoments", async () => {
    const now = new Date("2026-12-05T12:00:00.000Z");
    const harness = createInMemoryPostgresExecutor();
    await runMomentsMigrations(harness.sql);
    const repo = new PostgresMomentsRepository(harness.sql);

    const deletedUrls: string[] = [];
    const failOnceKeys = new Set<string>();

    const storage = new S3CompatibleObjectStorage({
      endpoint: "https://acct999.r2.cloudflarestorage.com",
      bucket: "wordway-moments-prod",
      region: "auto",
      accessKeyId: "AKIAWORDWAYPROD",
      secretAccessKey: "prod-r2-secret-key-999999",
      publicBaseUrl: "https://media.wordway.app",
      clock: () => now,
      fetchImpl: async (input, init) => {
        const url = String(input);
        expect(init?.method).toBe("DELETE");
        const keyPart = url.split("/wordway-moments-prod/")[1] ?? "";
        if (failOnceKeys.has(keyPart)) {
          failOnceKeys.delete(keyPart);
          return new Response("upstream failure", { status: 500 });
        }
        deletedUrls.push(url);
        return new Response(null, { status: 204 });
      },
    });

    const service = new MomentsService({
      repository: repo,
      objectStorage: storage,
      clock: () => now,
    });
    const baseUrl = await mountServer(service);

    // Register Lan & Minh and connect them
    const lan = (await (
      await fetch(`${baseUrl}/accounts`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          auth_provider: "EMAIL_OTP",
          provider_token: "lan-s3-test",
          display_name: "Lan",
          date_of_birth: "2000-01-01",
          age_attested_16_plus: true,
        }),
      })
    ).json()) as AuthSessionResponse;

    // Upload two square photos -> both return real SigV4 URLs with 15-min TTL
    const uploadPhoto = async (): Promise<MediaUploadResponse> => {
      const res = await fetch(`${baseUrl}/media/uploads`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${lan.access_token}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({
          content_type: "image/webp",
          width_px: 1080,
          height_px: 1080,
          is_square: true,
          byte_size: 40000,
          sha256: SAMPLE_SHA,
          exif_stripped: true,
          face_plate_blur_applied: true,
        }),
      });
      expect(res.status).toBe(201);
      return (await res.json()) as MediaUploadResponse;
    };

    const upload1 = await uploadPhoto();
    const upload2 = await uploadPhoto();
    const upload3 = await uploadPhoto();

    const parsedUpload1 = new URL(upload1.upload_url);
    expect(parsedUpload1.origin).toBe("https://acct999.r2.cloudflarestorage.com");
    expect(parsedUpload1.pathname).toBe(`/wordway-moments-prod/${upload1.media_key}`);
    expect(parsedUpload1.searchParams.get("X-Amz-Algorithm")).toBe("AWS4-HMAC-SHA256");
    expect(parsedUpload1.searchParams.get("X-Amz-Expires")).toBe("900");
    expect(parsedUpload1.searchParams.get("X-Amz-SignedHeaders")).toBe(
      "content-length;content-type;host;x-amz-content-sha256",
    );
    expect(upload1.expires_at_utc).toBe("2026-12-05T12:15:00.000Z");

    // Publish 3 PublicMoments -> photo_url uses WORDWAY_PUBLIC_BASE_URL
    const createPub = async (term: string, mediaKey: string): Promise<MomentSummary> => {
      const res = await fetch(`${baseUrl}/moments`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${lan.access_token}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({
          visibility: "PUBLIC",
          card_origin: "AI",
          is_learner_edited: false,
          term,
          sense: "cà phê sữa",
          part_of_speech: "noun",
          phonetic: "/ˈkɒfi/",
          topic: "cafe",
          difficulty: "A1",
          target_language: "en",
          native_language: "vi",
          media_key: mediaKey,
        }),
      });
      expect(res.status).toBe(201);
      return (await res.json()) as MomentSummary;
    };

    const m1 = await createPub("latte", upload1.media_key);
    const m2 = await createPub("mocha", upload2.media_key);
    const m3 = await createPub("espresso", upload3.media_key);
    expect(m1.photo_url).toBe(`https://media.wordway.app/${upload1.media_key}`);

    // Withdraw m1 & m2 -> both queued for 24h hard deletion
    expect(
      (
        await fetch(`${baseUrl}/moments/${m1.moment_id}`, {
          method: "DELETE",
          headers: { authorization: `Bearer ${lan.access_token}` },
        })
      ).status,
    ).toBe(204);
    expect(
      (
        await fetch(`${baseUrl}/moments/${m2.moment_id}`, {
          method: "DELETE",
          headers: { authorization: `Bearer ${lan.access_token}` },
        })
      ).status,
    ).toBe(204);

    // At T0 + 12h, neither entry is due yet
    const earlyDrain = await service.drainMediaHardDeleteQueue(
      now.getTime() + 12 * 60 * 60 * 1000,
    );
    expect(earlyDrain).toMatchObject({ checked: 0, deleted: 0, failed: 0 });
    expect(deletedUrls).toHaveLength(0);

    // Simulate transient S3 500 for upload1 on first drain at T0 + 24h
    failOnceKeys.add(upload1.media_key);
    const dueMs = now.getTime() + 24 * 60 * 60 * 1000;
    const firstDrain = await service.drainMediaHardDeleteQueue(dueMs);
    expect(firstDrain.checked).toBe(2);
    expect(firstDrain.deleted).toBe(1);
    expect(firstDrain.failed).toBe(1);
    expect(firstDrain.deleted_keys).toEqual([upload2.media_key]);
    expect(firstDrain.failures[0]?.media_key).toBe(upload1.media_key);

    // Retry drain -> failed upload1 succeeds now, queue becomes empty in repository & memory
    const retryDrain = await service.drainMediaHardDeleteQueue(dueMs + 60_000);
    expect(retryDrain).toMatchObject({
      checked: 1,
      deleted: 1,
      failed: 0,
      deleted_keys: [upload1.media_key],
    });
    expect(await service.getScheduledMediaHardDeletes()).toHaveLength(0);
    expect(await repo.listDueMediaHardDeletes(dueMs + 60_000)).toHaveLength(0);

    // 90-day inactivity purge for m3 using explicit nowMs argument
    const day90Ms = now.getTime() + 90 * 24 * 60 * 60 * 1000;
    expect(await service.purgeInactivePublicMoments(day90Ms)).toBe(1);
    expect(
      (await service.getScheduledMediaHardDeletes()).some(
        (e) => e.media_key === upload3.media_key && e.reason === "PUBLIC_INACTIVE_90D",
      ),
    ).toBe(true);

    // Drain 24h after 90d retirement -> deletes m3 media from S3/R2
    const post90Drain = await service.drainMediaHardDeleteQueue(day90Ms + 24 * 60 * 60 * 1000);
    expect(post90Drain).toMatchObject({
      checked: 1,
      deleted: 1,
      failed: 0,
      deleted_keys: [upload3.media_key],
    });
    expect(deletedUrls).toContain(`https://acct999.r2.cloudflarestorage.com/wordway-moments-prod/${upload3.media_key}`);
    expect(m3.moment_id).toBeTruthy();
  });

  it("assertProductionMomentsEnv fails fast when NODE_ENV=production lacks S3/R2 config or uses dev/minioadmin placeholders, and buildMomentsServiceFromEnv wires S3 storage", async () => {
    const validProdEnv: NodeJS.ProcessEnv = {
      NODE_ENV: "production",
      PORT: "8082",
      DATABASE_URL: "postgresql://wordway_app:s3cur3P@ss@db.wordway.internal:5432/wordway_moments",
      REDIS_URL: "redis://:r3disS3cur3@redis.wordway.internal:6379",
      WORDWAY_MODERATOR_SSO_TOKEN: "prod-mod-sso-token-9f8e7d6c5b4a3210",
      WORDWAY_GOOGLE_CLIENT_IDS: "123456-android.apps.googleusercontent.com",
      WORDWAY_APPLE_BUNDLE_ID: "com.wordway.app",
      WORDWAY_RESEND_API_KEY: "re_live_production_key_987654321",
      WORDWAY_EMAIL_FROM: "no-reply@wordway.app",
      WORDWAY_EMAIL_OTP_PEPPER: "prod-otp-pepper-9f8e7d6c5b4a3210",
      WORDWAY_S3_ENDPOINT: "https://acct123.r2.cloudflarestorage.com",
      WORDWAY_S3_BUCKET: "wordway-moments-prod",
      WORDWAY_S3_REGION: "auto",
      WORDWAY_S3_ACCESS_KEY_ID: "r2_live_access_key_123456",
      WORDWAY_S3_SECRET_ACCESS_KEY: "r2_live_secret_key_abcdef0123456789",
      WORDWAY_PUBLIC_BASE_URL: "https://cdn.wordway.app",
    };

    expect(() => assertProductionMomentsEnv(validProdEnv)).not.toThrow();
    const cfg = parseMomentsEnv(validProdEnv);
    expect(cfg.s3Endpoint).toBe("https://acct123.r2.cloudflarestorage.com");
    expect(cfg.s3Bucket).toBe("wordway-moments-prod");
    expect(cfg.s3Region).toBe("auto");

    for (const key of [
      "WORDWAY_S3_ENDPOINT",
      "WORDWAY_S3_BUCKET",
      "WORDWAY_S3_ACCESS_KEY_ID",
      "WORDWAY_S3_SECRET_ACCESS_KEY",
      "WORDWAY_PUBLIC_BASE_URL",
    ] as const) {
      expect(() => assertProductionMomentsEnv({ ...validProdEnv, [key]: "" })).toThrow(
        new RegExp(key),
      );
      expect(() =>
        assertProductionMomentsEnv({ ...validProdEnv, [key]: "dev-placeholder-change-in-prod" }),
      ).toThrow(new RegExp(key));
    }

    // Default MinIO dev credentials must be rejected in production
    expect(() =>
      assertProductionMomentsEnv({ ...validProdEnv, WORDWAY_S3_ACCESS_KEY_ID: "minioadmin" }),
    ).toThrow(/WORDWAY_S3_ACCESS_KEY_ID/);
    expect(() =>
      assertProductionMomentsEnv({ ...validProdEnv, WORDWAY_S3_SECRET_ACCESS_KEY: "minioadmin" }),
    ).toThrow(/WORDWAY_S3_SECRET_ACCESS_KEY/);

    // In local dev with MinIO env vars, buildMomentsServiceFromEnv wires S3CompatibleObjectStorage
    const devMinioService = buildMomentsServiceFromEnv({
      NODE_ENV: "development",
      WORDWAY_MODERATOR_SSO_TOKEN: "dev-mod-sso-token-local",
      WORDWAY_S3_ENDPOINT: "http://minio:9000",
      WORDWAY_S3_BUCKET: "wordway-moments",
      WORDWAY_S3_ACCESS_KEY_ID: "minioadmin",
      WORDWAY_S3_SECRET_ACCESS_KEY: "minioadmin",
      WORDWAY_PUBLIC_BASE_URL: "http://localhost:9000/wordway-moments",
    });
    const session = (
      await devMinioService.createAccount({
        auth_provider: "EMAIL_OTP",
        provider_token: "dev-minio-learner",
        display_name: "Minh",
        date_of_birth: "2000-01-01",
        age_attested_16_plus: true,
      })
    ).body as AuthSessionResponse;
    const upload = (
      await devMinioService.requestMediaUpload(`Bearer ${session.access_token}`, {
        content_type: "image/jpeg",
        width_px: 512,
        height_px: 512,
        is_square: true,
        byte_size: 20480,
        sha256: SAMPLE_SHA,
        exif_stripped: true,
        face_plate_blur_applied: true,
      })
    ).body as MediaUploadResponse;
    expect(upload.upload_url).toContain("http://minio:9000/wordway-moments/");
    expect(upload.upload_url).toContain("X-Amz-Algorithm=AWS4-HMAC-SHA256");
    expect(upload.upload_url).toContain(
      "X-Amz-SignedHeaders=content-length%3Bcontent-type%3Bhost%3Bx-amz-content-sha256",
    );
  });
});
