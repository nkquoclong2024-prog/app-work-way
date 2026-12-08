import { createHash, createHmac } from "node:crypto";

export interface PresignedUploadInput {
  readonly objectKey: string;
  readonly contentType: "image/webp" | "image/jpeg";
  readonly contentLength?: number;
  readonly expiresInSeconds?: number;
  readonly sha256?: string;
}

export interface PresignedUploadUrlResult {
  readonly uploadUrl: string;
  readonly expiresAtUtc: string;
}

/**
 * S3-compatible object storage port for square Moment photos (Cloudflare R2, AWS S3, local MinIO).
 * Enforces ADR-0006 persistence boundaries and PRD 8.3 24-hour media hard-deletion.
 */
export interface ObjectStorageAdapter {
  createPresignedUploadUrl(input: PresignedUploadInput): PresignedUploadUrlResult;
  buildPublicUrl(objectKey: string): string;
  deleteObject(objectKey: string): Promise<void>;
}

export interface S3CompatibleObjectStorageOptions {
  readonly endpoint: string;
  readonly bucket: string;
  readonly region?: string;
  readonly accessKeyId: string;
  readonly secretAccessKey: string;
  readonly publicBaseUrl: string;
  readonly fetchImpl?: typeof fetch;
  readonly clock?: () => Date;
  readonly timeoutMs?: number;
}

export interface LocalFallbackObjectStorageOptions {
  readonly publicBaseUrl?: string;
  readonly clock?: () => Date;
  readonly maxDeletedKeys?: number;
}

const DEFAULT_UPLOAD_EXPIRES_SECONDS = 15 * 60;
const MAX_SIGV4_EXPIRES_SECONDS = 7 * 24 * 60 * 60;
const DEFAULT_DELETE_TIMEOUT_MS = 10_000;
const DEFAULT_MAX_DELETED_KEYS = 10_000;
const EMPTY_PAYLOAD_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

function sha256Hex(value: string): string {
  return createHash("sha256").update(value, "utf8").digest("hex");
}

function hmacSha256(key: string | Buffer, data: string): Buffer {
  return createHmac("sha256", key).update(data, "utf8").digest();
}

function encodeAwsUriComponent(value: string): string {
  return encodeURIComponent(value).replace(
    /[!'()*]/g,
    (ch) => `%${ch.charCodeAt(0).toString(16).toUpperCase()}`,
  );
}

function encodeAwsPath(rawPath: string): string {
  return rawPath
    .split("/")
    .filter((segment) => segment.length > 0)
    .map((segment) => encodeAwsUriComponent(segment))
    .join("/");
}

function formatAmzTimestamps(date: Date): { readonly amzDate: string; readonly dateStamp: string } {
  const iso = date.toISOString(); // YYYY-MM-DDTHH:MM:SS.sssZ
  const dateStamp = `${iso.slice(0, 4)}${iso.slice(5, 7)}${iso.slice(8, 10)}`;
  const timeStamp = `${iso.slice(11, 13)}${iso.slice(14, 16)}${iso.slice(17, 19)}`;
  return {
    amzDate: `${dateStamp}T${timeStamp}Z`,
    dateStamp,
  };
}

function normalizeObjectKey(objectKey: string): string {
  const cleaned = objectKey.trim().replace(/^\/+/, "");
  if (cleaned.length === 0) {
    throw new Error("Object storage key must be a non-empty path");
  }
  return cleaned;
}

/**
 * Zero-dependency AWS Signature Version 4 S3-compatible object storage adapter.
 * Supports Cloudflare R2 (`region = "auto"`), local MinIO (`http://minio:9000`), and AWS S3
 * using path-style URLs (`<endpoint>/<bucket>/<key>`).
 */
export class S3CompatibleObjectStorage implements ObjectStorageAdapter {
  private readonly endpointUrl: URL;
  private readonly basePathPrefix: string;
  private readonly bucket: string;
  private readonly region: string;
  private readonly accessKeyId: string;
  private readonly secretAccessKey: string;
  private readonly publicBaseUrl: string;
  private readonly fetchImpl: typeof fetch;
  private readonly clock: () => Date;
  private readonly timeoutMs: number;

  constructor(options: S3CompatibleObjectStorageOptions) {
    const endpoint = options.endpoint.trim();
    const parsedEndpoint = new URL(endpoint);
    if (parsedEndpoint.protocol !== "http:" && parsedEndpoint.protocol !== "https:") {
      throw new Error("S3 endpoint must use http:// or https://");
    }
    const bucket = options.bucket.trim();
    if (bucket.length === 0) {
      throw new Error("S3 bucket name is required");
    }
    const accessKeyId = options.accessKeyId.trim();
    const secretAccessKey = options.secretAccessKey.trim();
    if (accessKeyId.length === 0 || secretAccessKey.length === 0) {
      throw new Error("S3 accessKeyId and secretAccessKey are required");
    }
    const publicBaseUrl = options.publicBaseUrl.trim().replace(/\/+$/, "");
    if (publicBaseUrl.length === 0) {
      throw new Error("publicBaseUrl is required");
    }

    this.endpointUrl = parsedEndpoint;
    this.basePathPrefix = parsedEndpoint.pathname.replace(/^\/+|\/+$/g, "");
    this.bucket = bucket;
    this.region = options.region?.trim() || "auto";
    this.accessKeyId = accessKeyId;
    this.secretAccessKey = secretAccessKey;
    this.publicBaseUrl = publicBaseUrl;
    this.fetchImpl = options.fetchImpl ?? globalThis.fetch;
    this.clock = options.clock ?? (() => new Date());
    this.timeoutMs = options.timeoutMs ?? DEFAULT_DELETE_TIMEOUT_MS;
  }

  private buildCanonicalUri(objectKey: string): string {
    const normalizedKey = normalizeObjectKey(objectKey);
    const segments: string[] = [];
    if (this.basePathPrefix.length > 0) {
      segments.push(encodeAwsPath(this.basePathPrefix));
    }
    segments.push(encodeAwsUriComponent(this.bucket));
    segments.push(encodeAwsPath(normalizedKey));
    return `/${segments.join("/")}`;
  }

  private deriveSigningKey(dateStamp: string): Buffer {
    const kDate = hmacSha256(`AWS4${this.secretAccessKey}`, dateStamp);
    const kRegion = hmacSha256(kDate, this.region);
    const kService = hmacSha256(kRegion, "s3");
    return hmacSha256(kService, "aws4_request");
  }

  createPresignedUploadUrl(input: PresignedUploadInput): PresignedUploadUrlResult {
    const expiresInSeconds = input.expiresInSeconds ?? DEFAULT_UPLOAD_EXPIRES_SECONDS;
    if (
      !Number.isInteger(expiresInSeconds) ||
      expiresInSeconds < 1 ||
      expiresInSeconds > MAX_SIGV4_EXPIRES_SECONDS
    ) {
      throw new Error("Presigned upload TTL must be an integer between 1 and 604800 seconds");
    }

    const now = this.clock();
    const { amzDate, dateStamp } = formatAmzTimestamps(now);
    const credentialScope = `${dateStamp}/${this.region}/s3/aws4_request`;
    const canonicalUri = this.buildCanonicalUri(input.objectKey);
    const host = this.endpointUrl.host;
    const contentType = input.contentType.trim();

    const headerEntries: Array<[string, string]> = [
      ["content-type", contentType],
      ["host", host],
    ];
    if (input.contentLength !== undefined) {
      if (!Number.isInteger(input.contentLength) || input.contentLength < 1) {
        throw new Error("Presigned upload contentLength must be a positive integer");
      }
      headerEntries.push(["content-length", String(input.contentLength)]);
    }
    const normalizedSha256 = input.sha256?.trim().toLowerCase() || undefined;
    if (normalizedSha256 !== undefined) {
      headerEntries.push(["x-amz-content-sha256", normalizedSha256]);
    }
    headerEntries.sort(([a], [b]) => a.localeCompare(b));

    const signedHeaders = headerEntries.map(([name]) => name).join(";");

    const queryPairs: Array<[string, string]> = [
      ["X-Amz-Algorithm", "AWS4-HMAC-SHA256"],
      ["X-Amz-Credential", `${this.accessKeyId}/${credentialScope}`],
      ["X-Amz-Date", amzDate],
      ["X-Amz-Expires", String(expiresInSeconds)],
      ["X-Amz-SignedHeaders", signedHeaders],
    ];

    const canonicalQueryString = queryPairs
      .map<[string, string]>(([k, v]) => [encodeAwsUriComponent(k), encodeAwsUriComponent(v)])
      .sort(([ka, va], [kb, vb]) => (ka === kb ? va.localeCompare(vb) : ka.localeCompare(kb)))
      .map(([k, v]) => `${k}=${v}`)
      .join("&");

    const canonicalHeaders = headerEntries.map(([name, val]) => `${name}:${val}\n`).join("");
    const canonicalRequest = [
      "PUT",
      canonicalUri,
      canonicalQueryString,
      canonicalHeaders,
      signedHeaders,
      normalizedSha256 ?? "UNSIGNED-PAYLOAD",
    ].join("\n");

    const stringToSign = [
      "AWS4-HMAC-SHA256",
      amzDate,
      credentialScope,
      sha256Hex(canonicalRequest),
    ].join("\n");

    const signature = hmacSha256(this.deriveSigningKey(dateStamp), stringToSign).toString("hex");
    const uploadUrl = `${this.endpointUrl.origin}${canonicalUri}?${canonicalQueryString}&X-Amz-Signature=${signature}`;
    const expiresAtUtc = new Date(now.getTime() + expiresInSeconds * 1000).toISOString();

    return { uploadUrl, expiresAtUtc };
  }

  buildPublicUrl(objectKey: string): string {
    const normalizedKey = normalizeObjectKey(objectKey);
    return `${this.publicBaseUrl}/${normalizedKey}`;
  }

  async deleteObject(objectKey: string): Promise<void> {
    const now = this.clock();
    const { amzDate, dateStamp } = formatAmzTimestamps(now);
    const credentialScope = `${dateStamp}/${this.region}/s3/aws4_request`;
    const canonicalUri = this.buildCanonicalUri(objectKey);
    const host = this.endpointUrl.host;
    const signedHeaders = "host;x-amz-content-sha256;x-amz-date";

    const canonicalHeaders =
      `host:${host}\n` +
      `x-amz-content-sha256:${EMPTY_PAYLOAD_SHA256}\n` +
      `x-amz-date:${amzDate}\n`;

    const canonicalRequest = [
      "DELETE",
      canonicalUri,
      "",
      canonicalHeaders,
      signedHeaders,
      EMPTY_PAYLOAD_SHA256,
    ].join("\n");

    const stringToSign = [
      "AWS4-HMAC-SHA256",
      amzDate,
      credentialScope,
      sha256Hex(canonicalRequest),
    ].join("\n");

    const signature = hmacSha256(this.deriveSigningKey(dateStamp), stringToSign).toString("hex");
    const authorization =
      `AWS4-HMAC-SHA256 Credential=${this.accessKeyId}/${credentialScope}, ` +
      `SignedHeaders=${signedHeaders}, Signature=${signature}`;

    const url = `${this.endpointUrl.origin}${canonicalUri}`;
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), this.timeoutMs);
    try {
      const response = await this.fetchImpl(url, {
        method: "DELETE",
        headers: {
          "x-amz-date": amzDate,
          "x-amz-content-sha256": EMPTY_PAYLOAD_SHA256,
          authorization,
        },
        signal: controller.signal,
      });

      // 200, 204, and 404 (already absent) all guarantee the object is gone from storage.
      if (response.status === 200 || response.status === 204 || response.status === 404) {
        return;
      }
      throw new Error(
        `S3 DELETE failed for key '${objectKey}' with HTTP status ${response.status}`,
      );
    } finally {
      clearTimeout(timer);
    }
  }
}

/**
 * Local/test object storage adapter used when S3/R2 credentials are omitted outside production.
 */
export class LocalFallbackObjectStorage implements ObjectStorageAdapter {
  private readonly publicBaseUrl: string;
  private readonly clock: () => Date;
  private readonly maxDeletedKeys: number;
  private readonly deletedKeys: string[] = [];

  constructor(options: LocalFallbackObjectStorageOptions = {}) {
    this.publicBaseUrl = (options.publicBaseUrl ?? "https://cdn.wordway.app").replace(/\/+$/, "");
    this.clock = options.clock ?? (() => new Date());
    this.maxDeletedKeys = Math.max(1, options.maxDeletedKeys ?? DEFAULT_MAX_DELETED_KEYS);
  }

  createPresignedUploadUrl(input: PresignedUploadInput): PresignedUploadUrlResult {
    const normalizedKey = normalizeObjectKey(input.objectKey);
    const expiresInSeconds = input.expiresInSeconds ?? DEFAULT_UPLOAD_EXPIRES_SECONDS;
    const now = this.clock();
    const expiresAtUtc = new Date(now.getTime() + expiresInSeconds * 1000).toISOString();
    const sigSuffix = input.sha256 ? input.sha256.slice(0, 16) : sha256Hex(normalizedKey).slice(0, 16);
    const uploadUrl =
      `${this.publicBaseUrl}/upload/${normalizedKey}` +
      `?sig=${sigSuffix}&contentType=${encodeURIComponent(input.contentType)}&expires=${expiresInSeconds}`;
    return { uploadUrl, expiresAtUtc };
  }

  buildPublicUrl(objectKey: string): string {
    const normalizedKey = normalizeObjectKey(objectKey);
    return `${this.publicBaseUrl}/${normalizedKey}`;
  }

  async deleteObject(objectKey: string): Promise<void> {
    this.deletedKeys.push(normalizeObjectKey(objectKey));
    while (this.deletedKeys.length > this.maxDeletedKeys) {
      this.deletedKeys.shift();
    }
  }

  getDeletedKeys(): readonly string[] {
    return [...this.deletedKeys];
  }
}
