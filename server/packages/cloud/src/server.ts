import { createServer } from "node:http";
import type { IncomingMessage, Server, ServerResponse } from "node:http";
import { extractClientIp } from "@wordway/server-auth";
import { purgeMediaBuffers } from "./inference.js";
import {
  isValidCloudAsrBackend,
  isValidCloudTtsBackend,
  isValidLanguageCode,
  isValidLevel,
  isValidTargetLanguage,
} from "./service.js";
import type { CloudService, DeviceHeaders } from "./service.js";
import type {
  CloudAskJobResult,
  CloudErrorResponse,
  CloudSpeechSynthesizeJobResult,
  MetricsEndpointName,
} from "./types.js";

const API_PREFIX = "/api/cloud/v1";
const MAX_FEEDBACK_BODY_BYTES = 64 * 1024;
const MAX_ADMIN_CONFIG_BODY_BYTES = 256 * 1024;

export interface CloudHttpServerOptions {
  readonly trustProxy?: boolean;
  readonly trustedProxyHops?: number;
}

class PayloadTooLargeError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "PayloadTooLargeError";
  }
}

function headerValue(req: IncomingMessage, name: string): string | undefined {
  const raw = req.headers[name.toLowerCase()];
  if (Array.isArray(raw)) return raw[0];
  return typeof raw === "string" ? raw : undefined;
}

function extractDeviceHeaders(
  req: IncomingMessage,
  options: CloudHttpServerOptions,
): Partial<DeviceHeaders> {
  const result: {
    deviceId?: string;
    appVersion?: string;
    attestation?: string;
    attestationPlatform?: string;
    idempotencyKey?: string;
    clientIp?: string;
  } = {};
  const deviceId = headerValue(req, "x-device-id");
  const appVersion = headerValue(req, "x-app-version");
  const attestation = headerValue(req, "x-app-attestation");
  const attestationPlatform = headerValue(req, "x-attestation-platform");
  const idempotencyKey = headerValue(req, "idempotency-key");
  const clientIp = extractClientIp(req, options);
  if (deviceId !== undefined) result.deviceId = deviceId;
  if (appVersion !== undefined) result.appVersion = appVersion;
  if (attestation !== undefined) result.attestation = attestation;
  if (attestationPlatform !== undefined) result.attestationPlatform = attestationPlatform;
  if (idempotencyKey !== undefined) result.idempotencyKey = idempotencyKey;
  if (clientIp !== undefined) result.clientIp = clientIp;
  return result;
}

async function readRawBody(
  req: IncomingMessage,
  hardCapBytes: number,
  overflowMessage: string,
): Promise<Buffer> {
  const contentLengthRaw = headerValue(req, "content-length");
  if (contentLengthRaw !== undefined) {
    const declaredBytes = Number.parseInt(contentLengthRaw, 10);
    if (Number.isFinite(declaredBytes) && declaredBytes > hardCapBytes) {
      req.pause();
      throw new PayloadTooLargeError(overflowMessage);
    }
  }

  return new Promise<Buffer>((resolve, reject) => {
    const chunks: Buffer[] = [];
    let total = 0;

    const cleanup = (): void => {
      req.off("data", onData);
      req.off("end", onEnd);
      req.off("error", onError);
      req.off("aborted", onAborted);
    };

    const onData = (chunk: Buffer | Uint8Array | string): void => {
      const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
      total += buf.byteLength;
      if (total > hardCapBytes) {
        cleanup();
        req.pause();
        purgeMediaBuffers(...chunks, buf);
        reject(new PayloadTooLargeError(overflowMessage));
        return;
      }
      chunks.push(buf);
    };

    const onEnd = (): void => {
      cleanup();
      const combined = Buffer.concat(chunks);
      purgeMediaBuffers(...chunks);
      resolve(combined);
    };

    const onError = (err: Error): void => {
      cleanup();
      purgeMediaBuffers(...chunks);
      reject(err);
    };

    const onAborted = (): void => {
      cleanup();
      purgeMediaBuffers(...chunks);
      reject(new Error("Request body stream aborted"));
    };

    req.on("data", onData);
    req.on("end", onEnd);
    req.on("error", onError);
    req.on("aborted", onAborted);
  });
}

function sendJson(
  res: ServerResponse,
  statusCode: number,
  body: unknown,
  extraHeaders?: Readonly<Record<string, string>>,
): void {
  if (res.headersSent || res.writableEnded) {
    return;
  }
  const payload = JSON.stringify(body);
  const headers: Record<string, string> = {
    "content-type": "application/json; charset=utf-8",
    "cache-control": "no-store",
    ...extraHeaders,
  };
  if (
    statusCode === 429 &&
    typeof body === "object" &&
    body !== null &&
    "retry_after_seconds" in body &&
    typeof (body as { retry_after_seconds?: unknown }).retry_after_seconds === "number" &&
    (body as { retry_after_seconds: number }).retry_after_seconds > 0
  ) {
    headers["retry-after"] = String((body as { retry_after_seconds: number }).retry_after_seconds);
  }
  res.writeHead(statusCode, headers);
  res.end(payload);
}

export function formatAskSseStream(result: CloudAskJobResult): string {
  const lines: string[] = [];
  for (const segment of result.response.segments) {
    lines.push("event: response_segment");
    lines.push(
      `data: ${JSON.stringify({
        ask_id: result.response.ask_id,
        response_id: result.response.response_id,
        seq: segment.seq,
        lang: segment.lang,
        text: segment.text,
      })}`,
    );
    lines.push("");
  }
  lines.push("event: response_complete");
  lines.push(`data: ${JSON.stringify(result.response)}`);
  lines.push("");
  lines.push("event: card_candidates");
  lines.push(
    `data: ${JSON.stringify({
      ask_id: result.response.ask_id,
      response_id: result.response.response_id,
      candidates: result.cardCandidates,
    })}`,
  );
  lines.push("");
  return lines.join("\n");
}

/**
 * Node HTTP server exposing all endpoints of contracts/openapi/cloud-v1.yaml (/api/cloud/v1).
 */
export function createCloudHttpServer(
  service: CloudService,
  options: CloudHttpServerOptions = {},
): Server {
  return createServer((req, res) => {
    void handleRequest(service, req, res, options).catch((err: unknown) => {
      if (err instanceof PayloadTooLargeError) {
        sendJson(
          res,
          413,
          {
            code: "PAYLOAD_TOO_LARGE",
            message: err.message,
          } satisfies CloudErrorResponse,
          { connection: "close" },
        );
        return;
      }
      if (!res.headersSent) {
        const body: CloudErrorResponse = {
          code: "SERVICE_UNAVAILABLE",
          message: "Unexpected internal server error.",
        };
        sendJson(res, 503, body);
      }
    });
  });
}

async function handleRequest(
  service: CloudService,
  req: IncomingMessage,
  res: ServerResponse,
  options: CloudHttpServerOptions,
): Promise<void> {
  const method = (req.method ?? "GET").toUpperCase();
  const url = new URL(req.url ?? "/", "http://localhost");
  const pathname = url.pathname;

  if (method === "GET" && pathname === "/healthz") {
    sendJson(res, 200, {
      status: "ok",
      service: "wordway-cloud",
      stateless: true,
      api_prefix: API_PREFIX,
    });
    return;
  }

  if (method === "GET" && pathname === "/readyz") {
    const ready = await service.pingStateStore();
    sendJson(res, ready ? 200 : 503, {
      status: ready ? "ready" : "not_ready",
      service: "wordway-cloud",
      stateless: true,
      api_prefix: API_PREFIX,
    });
    return;
  }

  if (method === "GET" && pathname === `${API_PREFIX}/config`) {
    const result = await service.getCloudConfig(extractDeviceHeaders(req, options));
    sendJson(res, result.statusCode, result.body);
    return;
  }

  if (method === "POST" && pathname === `${API_PREFIX}/asks`) {
    const headers = extractDeviceHeaders(req, options);
    const authErr = await service.authorizeDeviceRequest(headers, true, "/asks");
    if (authErr) {
      req.pause();
      sendJson(res, authErr.statusCode, authErr.body, { connection: "close" });
      return;
    }

    const maxBytes = (await service.loadRuntimeConfig()).config.max_request_bytes;
    const contentType = headerValue(req, "content-type") ?? "";
    const disconnectController = new AbortController();
    const onClose = (): void => {
      if (!res.writableEnded) {
        disconnectController.abort();
      }
    };
    res.once("close", onClose);

    let rawBuffer: Buffer | undefined;
    let parsed: Awaited<ReturnType<typeof parseAskPayload>> = null;
    try {
      rawBuffer = await readRawBody(req, maxBytes, "Upload exceeded max_request_bytes.");
      parsed = await parseAskPayload(contentType, rawBuffer);
      if (!parsed) {
        sendJson(res, 400, {
          code: "BAD_REQUEST",
          message: "Invalid ask request fields (ask_id, native_language, target_language, level).",
        } satisfies CloudErrorResponse);
        return;
      }

      const result = await service.handleAsk(headers, parsed, rawBuffer.byteLength, {
        signal: disconnectController.signal,
        preAuthorized: true,
      });
      if (disconnectController.signal.aborted || res.destroyed || res.writableEnded) {
        return;
      }
      if (result.statusCode !== 200) {
        sendJson(res, result.statusCode, result.body);
        return;
      }

      const ssePayload = formatAskSseStream(result.body as CloudAskJobResult);
      res.writeHead(200, {
        "content-type": "text/event-stream; charset=utf-8",
        "cache-control": "no-store",
      });
      res.end(ssePayload);
      return;
    } finally {
      res.off("close", onClose);
      purgeMediaBuffers(rawBuffer, parsed?.photoBuffer, parsed?.audioBuffer);
    }
  }

  if (method === "DELETE" && pathname.startsWith(`${API_PREFIX}/asks/`)) {
    let askId: string;
    try {
      askId = decodeURIComponent(pathname.slice(`${API_PREFIX}/asks/`.length));
    } catch {
      sendJson(res, 400, {
        code: "BAD_REQUEST",
        message: "Malformed URL encoding in askId path parameter.",
      } satisfies CloudErrorResponse);
      return;
    }
    const result = await service.cancelAsk(extractDeviceHeaders(req, options), askId);
    sendJson(res, result.statusCode, result.body);
    return;
  }

  if (method === "POST" && pathname === `${API_PREFIX}/pronunciation-assessments`) {
    const headers = extractDeviceHeaders(req, options);
    const authErr = await service.authorizeDeviceRequest(
      headers,
      true,
      "/pronunciation-assessments",
    );
    if (authErr) {
      req.pause();
      sendJson(res, authErr.statusCode, authErr.body, { connection: "close" });
      return;
    }

    const maxBytes = (await service.loadRuntimeConfig()).config.max_request_bytes;
    const contentType = headerValue(req, "content-type") ?? "";
    const disconnectController = new AbortController();
    const onClose = (): void => {
      if (!res.writableEnded) {
        disconnectController.abort();
      }
    };
    res.once("close", onClose);

    let rawBuffer: Buffer | undefined;
    let parsed: Awaited<ReturnType<typeof parsePamPayload>> = null;
    try {
      rawBuffer = await readRawBody(req, maxBytes, "Audio payload exceeded max_request_bytes.");
      parsed = await parsePamPayload(contentType, rawBuffer);
      if (!parsed) {
        sendJson(res, 400, {
          code: "BAD_REQUEST",
          message: "Invalid pronunciation-assessments payload (audio, reference_term, target_language).",
        } satisfies CloudErrorResponse);
        return;
      }

      const result = await service.handlePronunciationAssessment(headers, parsed, {
        signal: disconnectController.signal,
        preAuthorized: true,
      });
      if (disconnectController.signal.aborted || res.destroyed || res.writableEnded) {
        return;
      }
      sendJson(res, result.statusCode, result.body);
      return;
    } finally {
      res.off("close", onClose);
      purgeMediaBuffers(rawBuffer, parsed?.audioBuffer);
    }
  }

  if (method === "POST" && pathname === `${API_PREFIX}/speech/transcribe`) {
    const headers = extractDeviceHeaders(req, options);
    const authErr = await service.authorizeDeviceRequest(headers, true, "/speech/transcribe");
    if (authErr) {
      req.pause();
      sendJson(res, authErr.statusCode, authErr.body, { connection: "close" });
      return;
    }

    const maxBytes = (await service.loadRuntimeConfig()).config.max_request_bytes;
    const contentType = headerValue(req, "content-type") ?? "";
    const disconnectController = new AbortController();
    const onClose = (): void => {
      if (!res.writableEnded) {
        disconnectController.abort();
      }
    };
    res.once("close", onClose);

    let rawBuffer: Buffer | undefined;
    let parsed: Awaited<ReturnType<typeof parseSpeechTranscribePayload>> = null;
    try {
      rawBuffer = await readRawBody(req, maxBytes, "Audio payload exceeded max_request_bytes.");
      parsed = await parseSpeechTranscribePayload(contentType, rawBuffer);
      if (!parsed) {
        sendJson(res, 400, {
          code: "BAD_REQUEST",
          message: "Invalid speech transcribe payload (audio/audio_b64, language, asr_backend).",
        } satisfies CloudErrorResponse);
        return;
      }

      const result = await service.handleSpeechTranscribe(headers, parsed, rawBuffer.byteLength, {
        signal: disconnectController.signal,
        preAuthorized: true,
      });
      if (disconnectController.signal.aborted || res.destroyed || res.writableEnded) {
        return;
      }
      sendJson(res, result.statusCode, result.body);
      return;
    } finally {
      res.off("close", onClose);
      purgeMediaBuffers(rawBuffer, parsed?.audioBuffer);
    }
  }

  if (method === "POST" && pathname === `${API_PREFIX}/speech/synthesize`) {
    const headers = extractDeviceHeaders(req, options);
    const authErr = await service.authorizeDeviceRequest(headers, true, "/speech/synthesize");
    if (authErr) {
      req.pause();
      sendJson(res, authErr.statusCode, authErr.body, { connection: "close" });
      return;
    }

    const maxBytes = (await service.loadRuntimeConfig()).config.max_request_bytes;
    const disconnectController = new AbortController();
    const onClose = (): void => {
      if (!res.writableEnded) {
        disconnectController.abort();
      }
    };
    res.once("close", onClose);

    let rawBuffer: Buffer | undefined;
    let synthAudioBuffer: Buffer | undefined;
    let responseBufferPurged = false;
    let responseBufferHandedOff = false;
    const purgeResponseOnce = (): void => {
      if (!responseBufferPurged) {
        responseBufferPurged = true;
        purgeMediaBuffers(synthAudioBuffer);
      }
    };
    try {
      rawBuffer = await readRawBody(req, maxBytes, "Synthesize payload exceeded max_request_bytes.");
      const parsed = parseSpeechSynthesizePayload(rawBuffer);
      if (!parsed) {
        sendJson(res, 400, {
          code: "BAD_REQUEST",
          message:
            "Invalid speech synthesize payload (text, language, speech_rate, voice_id, tts_backend).",
        } satisfies CloudErrorResponse);
        return;
      }

      const result = await service.handleSpeechSynthesize(headers, parsed, rawBuffer.byteLength, {
        signal: disconnectController.signal,
        preAuthorized: true,
      });
      if (disconnectController.signal.aborted || res.destroyed || res.writableEnded) {
        if (result.statusCode === 200) {
          synthAudioBuffer = (result.body as CloudSpeechSynthesizeJobResult).audioBuffer;
        }
        return;
      }
      if (result.statusCode !== 200) {
        sendJson(res, result.statusCode, result.body);
        return;
      }

      const synthResult = result.body as CloudSpeechSynthesizeJobResult;
      synthAudioBuffer = synthResult.audioBuffer;
      res.writeHead(200, {
        "content-type": synthResult.contentType,
        "cache-control": "no-store",
        "content-length": String(synthResult.audioBuffer.byteLength),
        "x-wordway-speech-backend": synthResult.backendKind,
        "x-wordway-speech-model": synthResult.modelVersion,
      });
      res.once("close", purgeResponseOnce);
      res.end(synthAudioBuffer, purgeResponseOnce);
      responseBufferHandedOff = true;
      return;
    } finally {
      res.off("close", onClose);
      purgeMediaBuffers(rawBuffer);
      if (!responseBufferHandedOff) {
        purgeResponseOnce();
      }
    }
  }

  if (method === "POST" && pathname === `${API_PREFIX}/feedback`) {
    const buffer = await readRawBody(
      req,
      MAX_FEEDBACK_BODY_BYTES,
      "Feedback payload exceeded 64 KiB limit.",
    );
    let body: unknown;
    try {
      body = JSON.parse(buffer.toString("utf8")) as unknown;
    } catch {
      sendJson(res, 400, { code: "BAD_REQUEST", message: "Invalid JSON body." } satisfies CloudErrorResponse);
      return;
    }
    const result = await service.submitFeedback(extractDeviceHeaders(req, options), body);
    sendJson(res, result.statusCode, result.body);
    return;
  }

  if (method === "PUT" && pathname === `${API_PREFIX}/admin/config`) {
    const buffer = await readRawBody(
      req,
      MAX_ADMIN_CONFIG_BODY_BYTES,
      "Admin config payload exceeded 256 KiB limit.",
    );
    let body: unknown;
    try {
      body = JSON.parse(buffer.toString("utf8")) as unknown;
    } catch {
      sendJson(res, 400, { code: "BAD_REQUEST", message: "Invalid JSON body." } satisfies CloudErrorResponse);
      return;
    }
    const result = await service.updateAdminRuntimeConfig(
      headerValue(req, "authorization"),
      headerValue(req, "idempotency-key"),
      body,
    );
    sendJson(res, result.statusCode, result.body);
    return;
  }

  if (method === "GET" && pathname === `${API_PREFIX}/admin/metrics`) {
    const fromDate = url.searchParams.get("from_date") ?? "";
    const toDate = url.searchParams.get("to_date") ?? "";
    const appVersion = url.searchParams.get("app_version") ?? undefined;
    const modelVersion = url.searchParams.get("model_version") ?? undefined;
    const endpointRaw = url.searchParams.get("endpoint") ?? undefined;
    const endpoint = endpointRaw as MetricsEndpointName | undefined;

    const query: {
      fromDate: string;
      toDate: string;
      appVersion?: string;
      modelVersion?: string;
      endpoint?: MetricsEndpointName;
    } = { fromDate, toDate };
    if (appVersion !== undefined) query.appVersion = appVersion;
    if (modelVersion !== undefined) query.modelVersion = modelVersion;
    if (endpoint !== undefined) query.endpoint = endpoint;

    const result = await service.getAdminMetrics(headerValue(req, "authorization"), query);
    sendJson(res, result.statusCode, result.body);
    return;
  }

  sendJson(res, 404, {
    code: "BAD_REQUEST",
    message: `Route ${method} ${pathname} not found.`,
  } satisfies CloudErrorResponse);
}

async function parseAskPayload(contentType: string, raw: Buffer) {
  if (contentType.includes("multipart/form-data")) {
    const bodyBytes = new Uint8Array(raw);
    let form: FormData;
    try {
      const webReq = new Request("http://localhost/asks", {
        method: "POST",
        headers: { "content-type": contentType },
        body: bodyBytes,
      });
      form = await webReq.formData();
    } catch {
      return null;
    } finally {
      bodyBytes.fill(0);
    }
    const askId = String(form.get("ask_id") ?? "").trim();
    const nativeLanguage = String(form.get("native_language") ?? "").trim();
    const targetLanguage = String(form.get("target_language") ?? "").trim();
    const level = String(form.get("level") ?? "").trim();
    if (
      !askId ||
      !isValidLanguageCode(nativeLanguage) ||
      !isValidTargetLanguage(targetLanguage) ||
      !isValidLevel(level)
    ) {
      return null;
    }
    const questionText = form.get("question_text");
    const scenarioId = form.get("scenario_id");
    const sessionContext = form.get("session_context");
    const batterySaver = String(form.get("battery_saver") ?? "false") === "true";
    const photoPart = form.get("photo");
    const audioPart = form.get("audio");

    const photoBuffer =
      photoPart instanceof Blob ? Buffer.from(await photoPart.arrayBuffer()) : undefined;
    const audioBuffer =
      audioPart instanceof Blob ? Buffer.from(await audioPart.arrayBuffer()) : undefined;

    const result: {
      askId: string;
      nativeLanguage: typeof nativeLanguage;
      targetLanguage: typeof targetLanguage;
      level: typeof level;
      batterySaver: boolean;
      questionText?: string;
      scenarioId?: string;
      sessionContext?: string;
      photoBuffer?: Buffer;
      audioBuffer?: Buffer;
    } = {
      askId,
      nativeLanguage,
      targetLanguage,
      level,
      batterySaver,
    };
    if (typeof questionText === "string" && questionText.trim()) result.questionText = questionText;
    if (typeof scenarioId === "string" && scenarioId.trim()) result.scenarioId = scenarioId;
    if (typeof sessionContext === "string" && sessionContext.trim()) {
      result.sessionContext = sessionContext;
    }
    if (photoBuffer) result.photoBuffer = photoBuffer;
    if (audioBuffer) result.audioBuffer = audioBuffer;
    return result;
  }

  try {
    const obj = JSON.parse(raw.toString("utf8")) as Record<string, unknown>;
    const askId = String(obj["ask_id"] ?? "").trim();
    const nativeLanguage = String(obj["native_language"] ?? "").trim();
    const targetLanguage = String(obj["target_language"] ?? "").trim();
    const level = String(obj["level"] ?? "").trim();
    if (
      !askId ||
      !isValidLanguageCode(nativeLanguage) ||
      !isValidTargetLanguage(targetLanguage) ||
      !isValidLevel(level)
    ) {
      return null;
    }
    const result: {
      askId: string;
      nativeLanguage: typeof nativeLanguage;
      targetLanguage: typeof targetLanguage;
      level: typeof level;
      batterySaver: boolean;
      questionText?: string;
      scenarioId?: string;
      sessionContext?: string;
      photoBuffer?: Buffer;
      audioBuffer?: Buffer;
    } = {
      askId,
      nativeLanguage,
      targetLanguage,
      level,
      batterySaver: Boolean(obj["battery_saver"]),
    };
    if (typeof obj["question_text"] === "string") result.questionText = obj["question_text"];
    if (typeof obj["scenario_id"] === "string") result.scenarioId = obj["scenario_id"];
    if (typeof obj["session_context"] === "string") result.sessionContext = obj["session_context"];
    if (typeof obj["photo_b64"] === "string") {
      result.photoBuffer = Buffer.from(obj["photo_b64"], "base64");
    }
    if (typeof obj["audio_b64"] === "string") {
      result.audioBuffer = Buffer.from(obj["audio_b64"], "base64");
    }
    return result;
  } catch {
    return null;
  }
}

async function parsePamPayload(contentType: string, raw: Buffer) {
  if (contentType.includes("multipart/form-data")) {
    const bodyBytes = new Uint8Array(raw);
    let form: FormData;
    try {
      const webReq = new Request("http://localhost/pronunciation-assessments", {
        method: "POST",
        headers: { "content-type": contentType },
        body: bodyBytes,
      });
      form = await webReq.formData();
    } catch {
      return null;
    } finally {
      bodyBytes.fill(0);
    }
    const referenceTerm = String(form.get("reference_term") ?? "").trim();
    const targetLanguage = String(form.get("target_language") ?? "").trim();
    const nativeLanguageRaw = String(form.get("native_language") ?? "vi").trim();
    const audioPart = form.get("audio");
    if (
      !referenceTerm ||
      !isValidTargetLanguage(targetLanguage) ||
      !isValidLanguageCode(nativeLanguageRaw) ||
      !(audioPart instanceof Blob)
    ) {
      return null;
    }
    return {
      referenceTerm,
      targetLanguage,
      nativeLanguage: nativeLanguageRaw,
      audioBuffer: Buffer.from(await audioPart.arrayBuffer()),
    };
  }

  try {
    const obj = JSON.parse(raw.toString("utf8")) as Record<string, unknown>;
    const referenceTerm = String(obj["reference_term"] ?? "").trim();
    const targetLanguage = String(obj["target_language"] ?? "").trim();
    const nativeLanguageRaw = String(obj["native_language"] ?? "vi").trim();
    const audioB64 = obj["audio_b64"];
    if (
      !referenceTerm ||
      !isValidTargetLanguage(targetLanguage) ||
      !isValidLanguageCode(nativeLanguageRaw) ||
      typeof audioB64 !== "string"
    ) {
      return null;
    }
    return {
      referenceTerm,
      targetLanguage,
      nativeLanguage: nativeLanguageRaw,
      audioBuffer: Buffer.from(audioB64, "base64"),
    };
  } catch {
    return null;
  }
}

const SPEECH_TRANSCRIBE_JSON_KEYS = new Set(["audio_b64", "language", "asr_backend"]);
const SPEECH_SYNTHESIZE_JSON_KEYS = new Set([
  "text",
  "language",
  "speech_rate",
  "voice_id",
  "tts_backend",
]);

async function parseSpeechTranscribePayload(contentType: string, raw: Buffer) {
  if (contentType.includes("multipart/form-data")) {
    const bodyBytes = new Uint8Array(raw);
    let form: FormData;
    try {
      const webReq = new Request("http://localhost/speech/transcribe", {
        method: "POST",
        headers: { "content-type": contentType },
        body: bodyBytes,
      });
      form = await webReq.formData();
    } catch {
      return null;
    } finally {
      bodyBytes.fill(0);
    }
    const language = String(form.get("language") ?? "").trim();
    const audioPart = form.get("audio");
    const asrBackendRaw = form.get("asr_backend");
    if (!isValidLanguageCode(language) || !(audioPart instanceof Blob)) {
      return null;
    }
    const asrBackendStr =
      typeof asrBackendRaw === "string" && asrBackendRaw.trim().length > 0
        ? asrBackendRaw.trim()
        : undefined;
    if (asrBackendStr !== undefined && !isValidCloudAsrBackend(asrBackendStr)) {
      return null;
    }
    return {
      audioBuffer: Buffer.from(await audioPart.arrayBuffer()),
      language,
      ...(asrBackendStr ? { asrBackend: asrBackendStr } : {}),
    };
  }

  try {
    const obj = JSON.parse(raw.toString("utf8")) as unknown;
    if (typeof obj !== "object" || obj === null || Array.isArray(obj)) {
      return null;
    }
    const record = obj as Record<string, unknown>;
    if (!Object.keys(record).every((k) => SPEECH_TRANSCRIBE_JSON_KEYS.has(k))) {
      return null;
    }
    const language = typeof record["language"] === "string" ? record["language"].trim() : "";
    const audioB64 = record["audio_b64"];
    const asrBackendRaw = record["asr_backend"];
    if (
      !isValidLanguageCode(language) ||
      typeof audioB64 !== "string" ||
      audioB64.trim().length === 0
    ) {
      return null;
    }
    if (asrBackendRaw !== undefined) {
      if (typeof asrBackendRaw !== "string") {
        return null;
      }
      const trimmedBackend = asrBackendRaw.trim();
      if (!isValidCloudAsrBackend(trimmedBackend)) {
        return null;
      }
      return {
        audioBuffer: Buffer.from(audioB64, "base64"),
        language,
        asrBackend: trimmedBackend,
      };
    }
    return {
      audioBuffer: Buffer.from(audioB64, "base64"),
      language,
    };
  } catch {
    return null;
  }
}

function parseSpeechSynthesizePayload(raw: Buffer) {
  try {
    const obj = JSON.parse(raw.toString("utf8")) as unknown;
    if (typeof obj !== "object" || obj === null || Array.isArray(obj)) {
      return null;
    }
    const record = obj as Record<string, unknown>;
    if (!Object.keys(record).every((k) => SPEECH_SYNTHESIZE_JSON_KEYS.has(k))) {
      return null;
    }
    const text = record["text"];
    const language = typeof record["language"] === "string" ? record["language"].trim() : "";
    const speechRateRaw = record["speech_rate"];
    const voiceIdRaw = record["voice_id"];
    const ttsBackendRaw = record["tts_backend"];

    if (
      typeof text !== "string" ||
      text.trim().length === 0 ||
      text.length > 600 ||
      !isValidLanguageCode(language)
    ) {
      return null;
    }
    let speechRate = 1.0;
    if (speechRateRaw !== undefined) {
      if (
        typeof speechRateRaw !== "number" ||
        !Number.isFinite(speechRateRaw) ||
        speechRateRaw < 0.5 ||
        speechRateRaw > 1.5
      ) {
        return null;
      }
      speechRate = speechRateRaw;
    }
    if (
      voiceIdRaw !== undefined &&
      voiceIdRaw !== null &&
      (typeof voiceIdRaw !== "string" || voiceIdRaw.trim().length === 0 || voiceIdRaw.length > 64)
    ) {
      return null;
    }
    let ttsBackend: "supertonic3" | "vieneu_nano" | undefined;
    if (ttsBackendRaw !== undefined) {
      if (typeof ttsBackendRaw !== "string") {
        return null;
      }
      const trimmedBackend = ttsBackendRaw.trim();
      if (!isValidCloudTtsBackend(trimmedBackend)) {
        return null;
      }
      ttsBackend = trimmedBackend;
    }
    return {
      text,
      language,
      speechRate,
      ...(voiceIdRaw !== undefined ? { voiceId: voiceIdRaw } : {}),
      ...(ttsBackend !== undefined ? { ttsBackend } : {}),
    };
  } catch {
    return null;
  }
}
