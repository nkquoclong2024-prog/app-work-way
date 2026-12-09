import { describe, expect, it } from "vitest";
import { MomentsService } from "../src/index.js";
import type {
  AuthSessionResponse,
  FriendInviteResponse,
  MediaUploadResponse,
  MomentSummary,
  MomentFeedResponse,
} from "../src/index.js";

const NOW = new Date("2026-12-05T09:00:00Z");

async function bearer(service: MomentsService, token: string): Promise<AuthSessionResponse> {
  const res = await service.createAccount({ auth_provider: "EMAIL_OTP", provider_token: token });
  expect(res.statusCode).toBe(201);
  return res.body as AuthSessionResponse;
}

describe("Moments review regressions", () => {
  async function setup() {
    const service = new MomentsService({ clock: () => NOW });
    const lan = await bearer(service, "regression-lan");
    const minh = await bearer(service, "regression-minh");
    const lanAuth = `Bearer ${lan.access_token}`;
    const minhAuth = `Bearer ${minh.access_token}`;
    const invite = (await service.createFriendInvite(lanAuth)).body as FriendInviteResponse;
    expect((await service.acceptFriendInvite(minhAuth, invite.invite_code)).statusCode).toBe(200);
    const upload = (
      await service.requestMediaUpload(lanAuth, {
        content_type: "image/webp",
        width_px: 1080,
        height_px: 1080,
        is_square: true,
        byte_size: 84210,
        sha256: "a".repeat(64),
        exif_stripped: true,
        face_plate_blur_applied: true,
      })
    ).body as MediaUploadResponse;
    const momentBody = (ttl?: unknown) => ({
      visibility: "DIRECT",
      card_origin: "AI",
      is_learner_edited: false,
      term: "matcha latte",
      sense: "trà xanh sữa",
      part_of_speech: "noun",
      phonetic: "/ˈmætʃə ˈlɑːteɪ/",
      topic: "cafe",
      difficulty: "A2",
      target_language: "en",
      native_language: "vi",
      media_key: upload.media_key,
      recipient_account_ids: [minh.account.account_id],
      ...(ttl !== undefined ? { ttl } : {}),
    });
    return { service, lanAuth, minhAuth, momentBody };
  }

  it("rejects inherited Object.prototype keys as DIRECT Moment ttl instead of storing a garbage expiry", async () => {
    const { service, lanAuth, momentBody } = await setup();
    for (const badTtl of ["constructor", "toString", "__proto__", ["constructor"]]) {
      const res = await service.createMoment(lanAuth, momentBody(badTtl));
      expect(res.statusCode).toBe(400);
    }
    const ok = await service.createMoment(lanAuth, momentBody("30d"));
    expect(ok.statusCode).toBe(201);
    const summary = ok.body as MomentSummary;
    expect(summary.expires_at_utc).toBe("2027-01-04T09:00:00.000Z");

    for (const badTtl of ["constructor", "hasOwnProperty", ["toString"]]) {
      const patch = await service.updateMomentTtl(lanAuth, summary.moment_id, { ttl: badTtl });
      expect(patch.statusCode).toBe(400);
    }
    const patched = await service.updateMomentTtl(lanAuth, summary.moment_id, { ttl: "24h" });
    expect(patched.statusCode).toBe(200);
    expect((patched.body as MomentSummary).expires_at_utc).toBe("2026-12-06T09:00:00.000Z");
  });

  it("treats a pagination cursor beyond the safe-integer range as the first page", async () => {
    const { service, minhAuth } = await setup();
    const hugeCursor = Buffer.from("99999999999999999999999", "utf8").toString("base64url");
    const res = await service.listInboxMoments(minhAuth, { cursor: hugeCursor });
    expect(res.statusCode).toBe(200);
    expect((res.body as MomentFeedResponse).has_more).toBe(false);
  });
});
