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
      "/feedback",
      "/admin/config",
      "/admin/metrics",
    ];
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
      "/accounts",
      "/sessions",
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
    const errorCodeSchema = asRecord(asRecord(asRecord(schemas["MomentsErrorResponse"])["properties"])["code"]);
    expect(errorCodeSchema["enum"]).toEqual(
      expect.arrayContaining(["RATE_LIMITED", "INTERNAL_ERROR"]),
    );
  });
});
