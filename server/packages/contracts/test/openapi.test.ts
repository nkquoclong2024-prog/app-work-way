import { describe, expect, it } from "vitest";
import { createContractValidator } from "../src/index.js";

function asRecord(value: unknown): Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    throw new Error("Expected object record in OpenAPI document");
  }
  return value as Record<string, unknown>;
}

describe("Seam 2: Canonical OpenAPI 3.1 Specifications (TypeScript)", () => {
  it("validates cloud-v1.yaml against OpenAPI 3.1 with zero errors and required Cloud/Admin contract surface", async () => {
    const validator = createContractValidator();
    const result = await validator.validateOpenApiSpec("cloud-v1");

    expect(result.valid, result.errors.join("\n")).toBe(true);
    expect(result.errors).toEqual([]);
    expect(result.version).toBe("3.1.0");
    expect(result.document).toBeDefined();

    const doc = asRecord(result.document);
    const servers = doc["servers"] as Array<Record<string, unknown>>;
    expect(servers[0]?.["url"]).toBe("/api/cloud/v1");

    const paths = asRecord(doc["paths"]);
    const expectedPaths = [
      "/config",
      "/asks",
      "/asks/{askId}",
      "/pronunciation-assessments",
      "/speech/transcribe",
      "/speech/synthesize",
      "/feedback",
      "/admin/config",
      "/admin/metrics",
    ];
    expect(Object.keys(paths)).toHaveLength(9);
    for (const p of expectedPaths) {
      expect(paths[p], `Missing required Cloud path ${p}`).toBeDefined();
    }

    const components = asRecord(doc["components"]);
    const parameters = asRecord(components["parameters"]);
    const headerNames = Object.values(parameters)
      .map((param) => asRecord(param))
      .filter((param) => param["in"] === "header")
      .map((param) => param["name"]);
    expect(headerNames).toEqual(
      expect.arrayContaining([
        "X-Device-Id",
        "X-App-Version",
        "X-App-Attestation",
        "Idempotency-Key",
      ]),
    );

    const asksPost = asRecord(asRecord(paths["/asks"])["post"]);
    expect(String(asksPost["description"])).not.toContain("language pair");
    expect(String(asksPost["description"])).toContain("Track languages");
    const asksResponses = asRecord(asksPost["responses"]);
    const asks200Content = asRecord(asRecord(asksResponses["200"])["content"]);
    expect(asks200Content["text/event-stream"]).toBeDefined();

    // ADR-0005: ModelPackTier & ModelPackManifest align cleanly with KMP ModelPacks.sq / DomainModels.kt
    const cloudSchemas = asRecord(components["schemas"]);
    const modelPackTier = asRecord(cloudSchemas["ModelPackTier"]);
    expect(modelPackTier["enum"]).toEqual(["CORE_OFFLINE", "TARGET_LANGUAGE", "PRONUNCIATION_PAM"]);

    const modelPackManifest = asRecord(cloudSchemas["ModelPackManifest"]);
    const manifestProps = asRecord(modelPackManifest["properties"]);
    expect(manifestProps["id"]).toBeDefined();
    expect(manifestProps["tier"]).toBeDefined();
    expect(manifestProps["checksum_sha256"]).toBeDefined();
    expect(manifestProps["pack_id"]).toBeUndefined();
    expect(manifestProps["layer"]).toBeUndefined();
    expect(manifestProps["sha256"]).toBeUndefined();

    // Spec B (#110): Cloud Speech ASR/TTS endpoints, daily speech quota, and metrics endpoints
    const transcribePost = asRecord(asRecord(paths["/speech/transcribe"])["post"]);
    expect(transcribePost["operationId"]).toBe("transcribeCloudSpeech");
    const transcribeBodyContent = asRecord(asRecord(transcribePost["requestBody"])["content"]);
    expect(transcribeBodyContent["multipart/form-data"]).toBeDefined();
    expect(transcribeBodyContent["application/json"]).toBeDefined();
    const transcribeResponses = asRecord(transcribePost["responses"]);
    for (const code of ["200", "400", "401", "403", "413", "422", "426", "429", "503"]) {
      expect(transcribeResponses[code], `/speech/transcribe missing ${code}`).toBeDefined();
    }

    const synthesizePost = asRecord(asRecord(paths["/speech/synthesize"])["post"]);
    expect(synthesizePost["operationId"]).toBe("synthesizeCloudSpeech");
    const synthesizeResponses = asRecord(synthesizePost["responses"]);
    for (const code of ["200", "400", "401", "403", "413", "422", "426", "429", "503"]) {
      expect(synthesizeResponses[code], `/speech/synthesize missing ${code}`).toBeDefined();
    }
    const synthesize200 = asRecord(synthesizeResponses["200"]);
    expect(asRecord(synthesize200["content"])["audio/wav"]).toBeDefined();
    const synthesizeHeaders = asRecord(synthesize200["headers"]);
    expect(synthesizeHeaders["X-Wordway-Speech-Backend"]).toBeDefined();
    expect(synthesizeHeaders["X-Wordway-Speech-Model"]).toBeDefined();

    const transcribeResponseSchema = asRecord(cloudSchemas["SpeechTranscribeResponse"]);
    expect(transcribeResponseSchema["additionalProperties"]).toBe(false);
    expect(transcribeResponseSchema["required"]).toEqual(
      expect.arrayContaining(["text", "language", "backend_kind", "model_version", "duration_ms"]),
    );

    const synthesizeRequestSchema = asRecord(cloudSchemas["SpeechSynthesizeRequest"]);
    expect(synthesizeRequestSchema["additionalProperties"]).toBe(false);
    expect(synthesizeRequestSchema["required"]).toEqual(expect.arrayContaining(["text", "language"]));
    expect(asRecord(asRecord(synthesizeRequestSchema["properties"])["text"])["maxLength"]).toBe(600);

    const dailyQuotaSchema = asRecord(cloudSchemas["DailyQuotaStatus"]);
    expect(dailyQuotaSchema["required"]).toEqual(
      expect.arrayContaining(["speech_limit", "speech_remaining"]),
    );
    const adminConfigProps = asRecord(
      asRecord(cloudSchemas["AdminRuntimeConfigUpdateRequest"])["properties"],
    );
    expect(asRecord(adminConfigProps["default_daily_speech"])["default"]).toBe(60);

    const metricsGet = asRecord(asRecord(paths["/admin/metrics"])["get"]);
    const metricsEndpointParam = (metricsGet["parameters"] as Array<Record<string, unknown>>).find(
      (param) => param["name"] === "endpoint",
    );
    expect(asRecord(metricsEndpointParam?.["schema"])["enum"]).toEqual(
      expect.arrayContaining(["/speech/transcribe", "/speech/synthesize"]),
    );
  });

  it("validates moments-v1.yaml against OpenAPI 3.1 with zero errors and required Moments/Discover/Moderator contract surface", async () => {
    const validator = createContractValidator();
    const result = await validator.validateOpenApiSpec("moments-v1");

    expect(result.valid, result.errors.join("\n")).toBe(true);
    expect(result.errors).toEqual([]);
    expect(result.version).toBe("3.1.0");
    expect(result.document).toBeDefined();

    const doc = asRecord(result.document);
    const servers = doc["servers"] as Array<Record<string, unknown>>;
    expect(servers[0]?.["url"]).toBe("/api/moments/v1");

    const paths = asRecord(doc["paths"]);
    const expectedPaths = [
      "/auth/email-otp",
      "/accounts",
      "/sessions",
      "/sessions/refresh",
      "/sessions/me",
      "/accounts/me",
      "/friends",
      "/friends/invites",
      "/friends/invites/{code}/accept",
      "/friends/{accountId}",
      "/media/uploads",
      "/moments",
      "/moments/{momentId}",
      "/moments/inbox",
      "/moments/sent",
      "/moments/{momentId}/saves",
      "/settings/discover",
      "/discover",
      "/reports",
      "/blocks",
      "/push-tokens",
      "/admin/moderation-cases",
      "/admin/moderation-cases/{caseId}/decision",
      "/admin/accounts/{accountId}/suspend",
    ];
    for (const p of expectedPaths) {
      expect(paths[p], `Missing required Moments path ${p}`).toBeDefined();
    }

    // ADR-0004: Discover query parameters must strictly stay privacy-preserving (no Collection/Topics/Level)
    const discoverGet = asRecord(asRecord(paths["/discover"])["get"]);
    const discoverParams = (discoverGet["parameters"] as Array<Record<string, unknown>>).map(
      (param) => param["name"],
    );
    expect(discoverParams).toEqual(["targetLanguage", "cursor", "limit"]);

    const limitParam = (discoverGet["parameters"] as Array<Record<string, unknown>>).find(
      (param) => param["name"] === "limit",
    );
    const limitSchema = asRecord(limitParam?.["schema"]);
    expect(limitSchema["maximum"]).toBe(50);

    // PRD 8.3: Square-photo-only uploads (never audio)
    const components = asRecord(doc["components"]);
    const schemas = asRecord(components["schemas"]);
    const authProviderSchema = asRecord(schemas["AuthProvider"]);
    expect(authProviderSchema["enum"]).toEqual(["EMAIL_OTP", "GOOGLE", "APPLE"]);

    const mediaUploadSchema = asRecord(schemas["MediaUploadRequest"]);
    const mediaUploadProps = asRecord(mediaUploadSchema["properties"]);
    const contentTypeSchema = asRecord(mediaUploadProps["content_type"]);
    expect(contentTypeSchema["enum"]).toEqual(["image/webp", "image/jpeg"]);

    // GLOSSARY.md & ADR-0005 alignment: AccountSummary, CardOrigin, is_learner_edited
    expect(schemas["AccountSummary"]).toBeDefined();
    expect(schemas["AccountProfile"]).toBeUndefined();

    const cardOriginSchema = asRecord(schemas["CardOrigin"]);
    expect(cardOriginSchema["enum"]).toEqual(["AI", "MANUAL", "MOMENT"]);

    const createMomentSchema = asRecord(schemas["CreateMomentRequest"]);
    const createMomentProps = asRecord(createMomentSchema["properties"]);
    expect(createMomentProps["is_learner_edited"]).toBeDefined();
    expect(createMomentProps["is_user_edited"]).toBeUndefined();
    expect(asRecord(createMomentProps["term"])["maxLength"]).toBe(120);
    expect(asRecord(createMomentProps["sense"])["maxLength"]).toBe(300);
    expect(asRecord(createMomentProps["phonetic"])["maxLength"]).toBe(120);
    expect(asRecord(createMomentProps["topic"])["maxLength"]).toBe(120);

    const friendsGet = asRecord(asRecord(paths["/friends"])["get"]);
    expect(friendsGet["operationId"]).toBe("listFriends");
    expect(schemas["FriendListItem"]).toBeDefined();
    expect(schemas["FriendListResponse"]).toBeDefined();

    // Spec #92 / ADR-0009 & Spec #113 / ADR-0012: Unified auth (no 16+ gate), atomic find-or-create sessions, rotating sessions, single-session logout, provider_nonce & opaque bearer format
    const securitySchemes = asRecord(components["securitySchemes"]);
    const accountSessionAuth = asRecord(securitySchemes["AccountSessionAuth"]);
    expect(accountSessionAuth["bearerFormat"]).toBe("opaque");
    expect(String(accountSessionAuth["description"])).toContain("ww_acc_");

    const createAccountSchema = asRecord(schemas["CreateAccountRequest"]);
    expect(createAccountSchema["required"]).toEqual(["auth_provider", "provider_token"]);
    const createAccountProps = asRecord(createAccountSchema["properties"]);
    expect(createAccountProps["provider_nonce"]).toBeDefined();
    expect(createAccountProps["display_name"]).toBeDefined();
    expect(createAccountProps["date_of_birth"]).toBeUndefined();
    expect(createAccountProps["age_attested_16_plus"]).toBeUndefined();
    expect(String(asRecord(createAccountProps["provider_token"])["description"])).toContain(
      "challenge_id",
    );

    const createSessionSchema = asRecord(schemas["CreateSessionRequest"]);
    expect(createSessionSchema["required"]).toEqual(["auth_provider", "provider_token"]);
    const createSessionProps = asRecord(createSessionSchema["properties"]);
    expect(createSessionProps["provider_nonce"]).toBeDefined();
    expect(createSessionProps["display_name"]).toBeDefined();
    expect(asRecord(createSessionProps["display_name"])["minLength"]).toBe(1);
    expect(asRecord(createSessionProps["display_name"])["maxLength"]).toBe(50);

    expect(schemas["RefreshSessionRequest"]).toBeDefined();
    expect(schemas["SignOutSessionResponse"]).toBeDefined();

    const refreshPost = asRecord(asRecord(paths["/sessions/refresh"])["post"]);
    expect(refreshPost["operationId"]).toBe("refreshMomentsSession");
    const refreshResponses = asRecord(refreshPost["responses"]);
    expect(refreshResponses["200"]).toBeDefined();
    expect(refreshResponses["400"]).toBeDefined();
    expect(refreshResponses["401"]).toBeDefined();
    expect(refreshResponses["403"]).toBeDefined();
    expect(refreshResponses["429"]).toBeDefined();

    const signOutDelete = asRecord(asRecord(paths["/sessions/me"])["delete"]);
    expect(signOutDelete["operationId"]).toBe("signOutMomentsSession");
    const signOutResponses = asRecord(signOutDelete["responses"]);
    expect(signOutResponses["200"]).toBeDefined();
    expect(signOutResponses["401"]).toBeDefined();
    expect(signOutResponses["403"]).toBeDefined();

    const sessionsPost = asRecord(asRecord(paths["/sessions"])["post"]);
    expect(String(sessionsPost["description"])).toMatch(/find-or-create/i);
    const sessionsPostResponses = asRecord(sessionsPost["responses"]);
    expect(sessionsPostResponses["200"]).toBeDefined();
    expect(sessionsPostResponses["400"]).toBeDefined();
    expect(sessionsPostResponses["401"]).toBeDefined();
    expect(sessionsPostResponses["403"]).toBeDefined();
    expect(sessionsPostResponses["404"]).toBeUndefined();
    expect(sessionsPostResponses["429"]).toBeDefined();

    const accountsPostResponses = asRecord(asRecord(asRecord(paths["/accounts"])["post"])["responses"]);
    expect(accountsPostResponses["201"]).toBeDefined();
    expect(accountsPostResponses["401"]).toBeDefined();
    expect(accountsPostResponses["403"]).toBeUndefined();
    expect(accountsPostResponses["409"]).toBeDefined();
    expect(accountsPostResponses["429"]).toBeDefined();

    const emailOtpPostResponses = asRecord(
      asRecord(asRecord(paths["/auth/email-otp"])["post"])["responses"],
    );
    expect(emailOtpPostResponses["429"]).toBeDefined();

    const errorCodeSchema = asRecord(asRecord(asRecord(schemas["MomentsErrorResponse"])["properties"])["code"]);
    expect(errorCodeSchema["enum"]).toEqual(
      expect.arrayContaining([
        "ACCOUNT_ALREADY_EXISTS",
        "ACCOUNT_SUSPENDED",
        "RATE_LIMITED",
        "INTERNAL_ERROR",
      ]),
    );
    expect(errorCodeSchema["enum"]).not.toContain("AGE_GATE_UNDER_16");
  });
});
