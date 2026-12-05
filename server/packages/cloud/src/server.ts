import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import {
  isValidLanguageCode,
  isValidLevel,
  isValidTargetLanguage,
  type CloudService,
  type DeviceHeaders,
} from "./service.js";
import type {
  AdminRuntimeConfig,
  CloudAskJobResult,
  CloudErrorResponse,
  FeedbackRequest,
  MetricsEndpointName,
} from "./types.js";

const API_PREFIX = "/api/cloud/v1";

function headerValue(req: IncomingMessage, name: string): string | undefined {
  const raw = req.headers[name.toLowerCase()];
  if (Array.isArray(raw)) return raw[0];
  return typeof raw === "string" ? raw : undefined;
}

function extractClientIp(req: IncomingMessage): string | undefined {
  const forwarded = headerValue(req, "x-forwarded-for");
  if (forwarded) {
    const first = forwarded.split(",")[0]?.trim();
    if (first) return first;
  }
  const remote = req.socket.remoteAddress?.trim();
  return remote || undefined;
}

function extractDeviceHeaders(req: IncomingMessage): Partial<DeviceHeaders> {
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
  const clientIp = extractClientIp(req);
  if (deviceId !== undefined) result.deviceId = deviceId;
  if (appVersion !== undefined) result.appVersion = appVersion;
  if (attestation !== undefined) result.attestation = attestation;
  if (attestationPlatform !== undefined) result.attestationPlatform = attestationPlatform;
  if (idempotencyKey !== undefined) result.idempotencyKey = idempotencyKey;
  if (clientIp !== undefined) result.clientIp = clientIp;
  return result;
}

async function readRawBody(req: IncomingMessage, hardCapBytes: number): Promise<{ buffer: Buffer; overflow: boolean }> {
  const chunks: Buffer[] = [];
  let total = 0;
  let overflow = false;
  for await (const chunk of req) {
    const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk as Uint8Array);
    total += buf.byteLength;
    if (total > hardCapBytes) {
      overflow = true;
      continue;
    }
    chunks.push(buf);
  }
  return { buffer: Buffer.concat(chunks), overflow };
}

function sendJson(res: ServerResponse, statusCode: number, body: unknown): void {
  const payload = JSON.stringify(body);
  const headers: Record<string, string> = {
    "content-type": "application/json; charset=utf-8",
    "cache-control": "no-store",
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
export function createCloudHttpServer(service: CloudService): Server {
  return createServer((req, res) => {
    void handleRequest(service, req, res).catch(() => {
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
    const result = await service.getCloudConfig(extractDeviceHeaders(req));
    sendJson(res, result.statusCode, result.body);
    return;
  }

  if (method === "POST" && pathname === `${API_PREFIX}/asks`) {
    const maxBytes = (await service.loadRuntimeConfig()).config.max_request_bytes;
    const contentType = headerValue(req, "content-type") ?? "";
    const { buffer, overflow } = await readRawBody(req, maxBytes + 1024);
    if (overflow) {
      sendJson(res, 413, {
        code: "PAYLOAD_TOO_LARGE",
        message: "Upload exceeded max_request_bytes.",
      } satisfies CloudErrorResponse);
      return;
    }

    const parsed = await parseAskPayload(contentType, buffer);
    if (!parsed) {
      sendJson(res, 400, {
        code: "BAD_REQUEST",
        message: "Invalid ask request fields (ask_id, native_language, target_language, level).",
      } satisfies CloudErrorResponse);
      return;
    }

    const result = await service.handleAsk(extractDeviceHeaders(req), parsed, buffer.byteLength);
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
  }

  if (method === "DELETE" && pathname.startsWith(`${API_PREFIX}/asks/`)) {
    const askId = decodeURIComponent(pathname.slice(`${API_PREFIX}/asks/`.length));
    const result = await service.cancelAsk(extractDeviceHeaders(req), askId);
    sendJson(res, result.statusCode, result.body);
    return;
  }

  if (method === "POST" && pathname === `${API_PREFIX}/pronunciation-assessments`) {
    const maxBytes = (await service.loadRuntimeConfig()).config.max_request_bytes;
    const contentType = headerValue(req, "content-type") ?? "";
    const { buffer, overflow } = await readRawBody(req, maxBytes + 1024);
    if (overflow) {
      sendJson(res, 413, {
        code: "PAYLOAD_TOO_LARGE",
        message: "Audio payload exceeded max_request_bytes.",
      } satisfies CloudErrorResponse);
      return;
    }

    const parsed = await parsePamPayload(contentType, buffer);
    if (!parsed) {
      sendJson(res, 400, {
        code: "BAD_REQUEST",
        message: "Invalid pronunciation-assessments payload (audio, reference_term, target_language).",
      } satisfies CloudErrorResponse);
      return;
    }

    const result = await service.handlePronunciationAssessment(extractDeviceHeaders(req), parsed);
    sendJson(res, result.statusCode, result.body);
    return;
  }

  if (method === "POST" && pathname === `${API_PREFIX}/feedback`) {
    const { buffer } = await readRawBody(req, 64 * 1024);
    let body: FeedbackRequest;
    try {
      body = JSON.parse(buffer.toString("utf8")) as FeedbackRequest;
    } catch {
      sendJson(res, 400, { code: "BAD_REQUEST", message: "Invalid JSON body." } satisfies CloudErrorResponse);
      return;
    }
    const result = await service.submitFeedback(extractDeviceHeaders(req), body);
    sendJson(res, result.statusCode, result.body);
    return;
  }

  if (method === "PUT" && pathname === `${API_PREFIX}/admin/config`) {
    const { buffer } = await readRawBody(req, 256 * 1024);
    let body: AdminRuntimeConfig;
    try {
      body = JSON.parse(buffer.toString("utf8")) as AdminRuntimeConfig;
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
    const webReq = new Request("http://localhost/asks", {
      method: "POST",
      headers: { "content-type": contentType },
      body: new Uint8Array(raw),
    });
    const form = await webReq.formData();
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
    const webReq = new Request("http://localhost/pronunciation-assessments", {
      method: "POST",
      headers: { "content-type": contentType },
      body: new Uint8Array(raw),
    });
    const form = await webReq.formData();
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
