import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import {
  createMomentsHttpServer,
  MomentsService,
  OFFICIAL_DISCOVER_SEEDS,
  OFFICIAL_SEED_SENDER_NAME,
} from "../src/index.js";
import type {
  AuthSessionResponse,
  AutomatedModerator,
  DiscoverBatchResponse,
  MediaUploadResponse,
  MomentSummary,
  SentMomentFeedResponse,
} from "../src/index.js";

const SAMPLE_SHA = "c".repeat(64);

describe("@wordway/moments M5 Discover, Official Seeds & PublicMoments (EPIC-08)", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  async function startServer(
    initialIso = "2026-12-05T09:00:00Z",
    automatedModerator?: AutomatedModerator,
  ) {
    let now = new Date(initialIso);
    const service = new MomentsService({
      clock: () => now,
      ...(automatedModerator ? { automatedModerator } : {}),
    });
    const server = createMomentsHttpServer(service);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    return {
      baseUrl: `http://127.0.0.1:${addr.port}/api/moments/v1`,
      service,
      advanceDays: (days: number) => {
        now = new Date(now.getTime() + days * 24 * 60 * 60 * 1000);
      },
    };
  }

  async function registerAndEnableDiscover(
    baseUrl: string,
    token: string,
    displayName: string,
    enableDiscover = true,
  ): Promise<AuthSessionResponse> {
    const res = await fetch(`${baseUrl}/accounts`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        auth_provider: "EMAIL_OTP",
        provider_token: token,
        display_name: displayName,
        date_of_birth: "2000-04-10",
        age_attested_16_plus: true,
      }),
    });
    expect(res.status).toBe(201);
    const session = (await res.json()) as AuthSessionResponse;
    if (enableDiscover) {
      const optRes = await fetch(`${baseUrl}/settings/discover`, {
        method: "PUT",
        headers: {
          authorization: `Bearer ${session.access_token}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({ discover_enabled: true }),
      });
      expect(optRes.status).toBe(200);
    }
    return session;
  }

  async function uploadSquarePhoto(
    baseUrl: string,
    accessToken: string,
    blurApplied = true,
  ): Promise<MediaUploadResponse> {
    const res = await fetch(`${baseUrl}/media/uploads`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${accessToken}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        content_type: "image/webp",
        width_px: 1080,
        height_px: 1080,
        is_square: true,
        byte_size: 48000,
        sha256: SAMPLE_SHA,
        exif_stripped: true,
        face_plate_blur_applied: blurApplied,
      }),
    });
    expect(res.status).toBe(201);
    return (await res.json()) as MediaUploadResponse;
  }

  it("provides 20 official 'Từ Wordway' seeds per language with strict language isolation and Discover opt-in gate (F-87, EC-41, AC-08.4)", async () => {
    expect(OFFICIAL_DISCOVER_SEEDS).toHaveLength(100);
    const { baseUrl } = await startServer();

    // Default Discover disabled -> 403 DISCOVER_NOT_ENABLED (F-87)
    const optedOut = await registerAndEnableDiscover(baseUrl, "binh-optout", "Binh", false);
    const blockedRes = await fetch(`${baseUrl}/discover?targetLanguage=fr`, {
      headers: { authorization: `Bearer ${optedOut.access_token}` },
    });
    expect(blockedRes.status).toBe(403);
    expect(await blockedRes.json()).toMatchObject({ code: "DISCOVER_NOT_ENABLED" });

    // Opt in and verify all 5 languages each serve 20 official seeds strictly isolated by language
    await fetch(`${baseUrl}/settings/discover`, {
      method: "PUT",
      headers: {
        authorization: `Bearer ${optedOut.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({ discover_enabled: true }),
    });

    for (const lang of ["en", "ja", "ko", "zh", "fr"] as const) {
      const res = await fetch(`${baseUrl}/discover?targetLanguage=${lang}&limit=50`, {
        headers: { authorization: `Bearer ${optedOut.access_token}` },
      });
      expect(res.status).toBe(200);
      const batch = (await res.json()) as DiscoverBatchResponse;
      expect(batch.items).toHaveLength(20);
      expect(batch.items.every((item) => item.target_language === lang)).toBe(true);
      expect(batch.items.every((item) => item.is_official_seed)).toBe(true);
      expect(batch.items.every((item) => item.sender_display_name === OFFICIAL_SEED_SENDER_NAME)).toBe(
        true,
      );
    }
  });

  it("enforces blur + is_learner_edited language filter, prioritizes community Moments over seeds, omits saved_by_friends on PUBLIC, and handles 90-day inactivity purge & MOMENT_GONE (F-79, F-86, F-91, F-92, EC-41, EC-42)", async () => {
    const { baseUrl, service, advanceDays } = await startServer();
    const chi = await registerAndEnableDiscover(baseUrl, "chi-pub", "Chi");
    const binh = await registerAndEnableDiscover(baseUrl, "binh-disc", "Binh");

    // Unblurred photo rejected for PUBLIC Moment (F-91)
    const unblurred = await uploadSquarePhoto(baseUrl, chi.access_token, false);
    const unblurredRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${chi.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "PUBLIC",
        card_origin: "AI",
        is_learner_edited: false,
        term: "boulangerie",
        sense: "tiệm bánh mì",
        part_of_speech: "noun",
        phonetic: "/bu.lɑ̃ʒ.ʁi/",
        topic: "food",
        difficulty: "A1",
        target_language: "fr",
        native_language: "vi",
        media_key: unblurred.media_key,
      }),
    });
    expect(unblurredRes.status).toBe(422);

    const blurredWrongLang = await uploadSquarePhoto(baseUrl, chi.access_token, true);
    const blurred = await uploadSquarePhoto(baseUrl, chi.access_token, true);

    // Learner-edited Japanese PublicMoment with non-Japanese text fails F-91 script verification
    const wrongLangRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${chi.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "PUBLIC",
        card_origin: "AI",
        is_learner_edited: true,
        term: "random english text",
        sense: "không khớp tiếng Nhật",
        part_of_speech: "noun",
        phonetic: "/test/",
        topic: "daily",
        difficulty: "A1",
        target_language: "ja",
        native_language: "vi",
        media_key: blurredWrongLang.media_key,
      }),
    });
    expect(wrongLangRes.status).toBe(201);
    expect(((await wrongLangRes.json()) as MomentSummary).moderation_status).toBe("REJECTED");

    // Valid edited Japanese PublicMoment passes and ranks ahead of official seeds in Discover (EC-41)
    const validJaRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${chi.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "PUBLIC",
        card_origin: "AI",
        is_learner_edited: true,
        term: "たい焼き",
        sense: "bánh cá nướng đậu đỏ",
        part_of_speech: "noun",
        phonetic: "taiyaki",
        topic: "food",
        difficulty: "A2",
        target_language: "ja",
        native_language: "vi",
        media_key: blurred.media_key,
      }),
    });
    expect(validJaRes.status).toBe(201);
    const createdPub = (await validJaRes.json()) as MomentSummary;
    expect(createdPub.moderation_status).toBe("APPROVED");

    const jaDiscover = (await (
      await fetch(`${baseUrl}/discover?targetLanguage=ja&limit=50`, {
        headers: { authorization: `Bearer ${binh.access_token}` },
      })
    ).json()) as DiscoverBatchResponse;
    expect(jaDiscover.items[0]?.moment_id).toBe(createdPub.moment_id);
    expect(jaDiscover.items[0]?.is_official_seed).toBe(false);

    // Binh signs in fresh at day 60 and saves Chi's PublicMoment -> refreshes 90d clock; Chi sees save_count=1 WITHOUT saved_by_friends (F-79)
    advanceDays(60);
    const binhDay60 = (await (
      await fetch(`${baseUrl}/sessions`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ auth_provider: "EMAIL_OTP", provider_token: "binh-disc" }),
      })
    ).json()) as AuthSessionResponse;
    const chiDay60 = (await (
      await fetch(`${baseUrl}/sessions`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ auth_provider: "EMAIL_OTP", provider_token: "chi-pub" }),
      })
    ).json()) as AuthSessionResponse;

    const saveRes = await fetch(`${baseUrl}/moments/${createdPub.moment_id}/saves`, {
      method: "POST",
      headers: { authorization: `Bearer ${binhDay60.access_token}` },
    });
    expect(saveRes.status).toBe(200);

    const chiSent = (await (
      await fetch(`${baseUrl}/moments/sent`, {
        headers: { authorization: `Bearer ${chiDay60.access_token}` },
      })
    ).json()) as SentMomentFeedResponse;
    const sentPub = chiSent.items.find((item) => item.moment.moment_id === createdPub.moment_id);
    expect(sentPub?.save_count).toBe(1);
    expect(sentPub?.saved_by_friends).toBeUndefined();

    // Still active at day 100 (only 40 days since last save), then purged after 90 more inactive days (F-92)
    advanceDays(40);
    expect(await service.purgeInactivePublicMoments()).toBe(0);

    advanceDays(91);
    expect(await service.purgeInactivePublicMoments()).toBe(1);
    expect(
      (await service.getScheduledMediaHardDeletes()).some(
        (entry) => entry.media_key === blurred.media_key && entry.reason === "PUBLIC_INACTIVE_90D",
      ),
    ).toBe(true);

    // Subsequent save attempt with fresh session returns 410 MOMENT_GONE (EC-42)
    const binhDay191 = (await (
      await fetch(`${baseUrl}/sessions`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ auth_provider: "EMAIL_OTP", provider_token: "binh-disc" }),
      })
    ).json()) as AuthSessionResponse;
    const goneSave = await fetch(`${baseUrl}/moments/${createdPub.moment_id}/saves`, {
      method: "POST",
      headers: { authorization: `Bearer ${binhDay191.access_token}` },
    });
    expect(goneSave.status).toBe(410);
    expect(await goneSave.json()).toMatchObject({ code: "MOMENT_GONE" });
  });

  it("AC-08.3 never surfaces PENDING or REJECTED PublicMoments in Discover", async () => {
    const pendingModerator: AutomatedModerator = {
      evaluate() {
        return { approved: false, decision: "PENDING" };
      },
    };
    const { baseUrl } = await startServer("2026-12-05T09:00:00Z", pendingModerator);
    const chi = await registerAndEnableDiscover(baseUrl, "chi-pending", "Chi");
    const binh = await registerAndEnableDiscover(baseUrl, "binh-pending", "Binh");

    const upload = await uploadSquarePhoto(baseUrl, chi.access_token, true);
    const createRes = await fetch(`${baseUrl}/moments`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${chi.access_token}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        visibility: "PUBLIC",
        card_origin: "AI",
        is_learner_edited: false,
        term: "macaron",
        sense: "bánh macaron",
        part_of_speech: "noun",
        phonetic: "/ma.ka.ʁɔ̃/",
        topic: "food",
        difficulty: "A2",
        target_language: "fr",
        native_language: "vi",
        media_key: upload.media_key,
      }),
    });
    expect(createRes.status).toBe(201);
    const pendingMoment = (await createRes.json()) as MomentSummary;
    expect(pendingMoment.moderation_status).toBe("PENDING");

    const frDiscover = (await (
      await fetch(`${baseUrl}/discover?targetLanguage=fr&limit=50`, {
        headers: { authorization: `Bearer ${binh.access_token}` },
      })
    ).json()) as DiscoverBatchResponse;
    expect(frDiscover.items.some((item) => item.moment_id === pendingMoment.moment_id)).toBe(false);
  });
});
