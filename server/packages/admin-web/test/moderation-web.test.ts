import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { CloudService, createStaticAdminBearerVerifier } from "@wordway/cloud";
import {
  createStaticModeratorBearerVerifier,
  InMemoryMomentsRepository,
  MomentsService,
  type AuthSessionResponse,
  type MediaUploadResponse,
  type ModerationCaseListResponse,
  type MomentsRepository,
  type MomentSummary,
} from "@wordway/moments";
import { createAdminWebServer } from "../src/index.js";

const ADMIN_TOKEN = "internal-admin-sso-token";
const MODERATOR_TOKEN = "internal-mod-sso-token";

describe("@wordway/admin-web internal Web Moderation console (MODERATOR role, PRD §5.4, F-83)", () => {
  const openServers: Array<{ close: () => Promise<void> }> = [];

  afterEach(async () => {
    while (openServers.length > 0) {
      const s = openServers.pop();
      if (s) await s.close();
    }
  });

  async function startConsole() {
    const cloudService = new CloudService({
      adminAuthVerifier: createStaticAdminBearerVerifier({
        [ADMIN_TOKEN]: { subject: "ops@wordway.app", role: "ADMIN" },
        [MODERATOR_TOKEN]: { subject: "mod@wordway.app", role: "MODERATOR" },
      }),
      clock: () => new Date("2026-12-05T10:00:00Z"),
    });
    const momentsService = new MomentsService({
      moderatorAuthVerifier: createStaticModeratorBearerVerifier({
        [ADMIN_TOKEN]: { subject: "ops@wordway.app", role: "ADMIN" },
        [MODERATOR_TOKEN]: { subject: "mod@wordway.app", role: "MODERATOR" },
      }),
      clock: () => new Date("2026-12-05T10:00:00Z"),
    });

    // Seed two Circle friends + reported DirectMoment
    const sender = momentsService.createAccount({
      auth_provider: "EMAIL_OTP",
      provider_token: "sender-mod-demo",
      display_name: "Nam",
      date_of_birth: "2002-01-10",
      age_attested_16_plus: true,
    }).body as AuthSessionResponse;
    const reporter = momentsService.createAccount({
      auth_provider: "GOOGLE",
      provider_token: "reporter-mod-demo",
      display_name: "Hoa",
      date_of_birth: "2001-05-20",
      age_attested_16_plus: true,
    }).body as AuthSessionResponse;

    const invite = momentsService.createFriendInvite(`Bearer ${sender.access_token}`).body as {
      invite_code: string;
    };
    momentsService.acceptFriendInvite(`Bearer ${reporter.access_token}`, invite.invite_code);
    const media = momentsService.requestMediaUpload(`Bearer ${sender.access_token}`, {
      content_type: "image/webp",
      width_px: 512,
      height_px: 512,
      is_square: true,
      byte_size: 20480,
      sha256: "b".repeat(64),
      exif_stripped: true,
      face_plate_blur_applied: true,
    }).body as MediaUploadResponse;
    const moment = momentsService.createMoment(`Bearer ${sender.access_token}`, {
      visibility: "DIRECT",
      card_origin: "AI",
      is_learner_edited: false,
      term: "boarding pass",
      sense: "thẻ lên máy bay",
      part_of_speech: "noun",
      phonetic: "/ˈbɔːrdɪŋ pæs/",
      topic: "airport",
      difficulty: "A2",
      target_language: "en",
      native_language: "vi",
      media_key: media.media_key,
      recipient_account_ids: [reporter.account.account_id],
    }).body as MomentSummary;

    momentsService.createReport(`Bearer ${reporter.access_token}`, {
      target_type: "MOMENT",
      target_id: moment.moment_id,
      reason_code: "PERSONAL_DATA_EXPOSURE",
      details: "Barcode visible",
    });

    const server = createAdminWebServer(cloudService, momentsService);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });

    return {
      baseUrl: `http://127.0.0.1:${addr.port}`,
      momentsService,
      senderId: sender.account.account_id,
    };
  }

  it("enforces strict ADMIN vs MODERATOR separation, renders HTML queue, resolves case, and suspends/unsuspends with audit trail", async () => {
    const { baseUrl, momentsService, senderId } = await startConsole();

    // Unauthenticated -> 401
    expect((await fetch(`${baseUrl}/moderation`)).status).toBe(401);

    // ADMIN cannot access MODERATOR queue -> 403
    expect(
      (
        await fetch(`${baseUrl}/moderation`, {
          headers: { authorization: `Bearer ${ADMIN_TOKEN}` },
        })
      ).status,
    ).toBe(403);

    // MODERATOR cannot access ADMIN ops console -> 403
    expect(
      (
        await fetch(`${baseUrl}/admin`, {
          headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
        })
      ).status,
    ).toBe(403);

    // MODERATOR loads HTML queue showing reported Moment
    const queueRes = await fetch(`${baseUrl}/moderation`, {
      headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
    });
    expect(queueRes.status).toBe(200);
    expect(queueRes.headers.get("content-type")).toContain("text/html");
    const html = await queueRes.text();
    expect(html).toContain("Wordway Web Moderation Console (F-83)");
    expect(html).toContain("boarding pass");

    const cases = momentsService.listModerationCases(`Bearer ${MODERATOR_TOKEN}`, {
      status: "OPEN",
    }).body as ModerationCaseListResponse;
    const caseId = cases.items[0]?.case_id ?? "";
    expect(caseId).not.toBe("");

    // Submit decision through Web Moderation route
    const decideRes = await fetch(`${baseUrl}/moderation/cases/${caseId}/decision`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${MODERATOR_TOKEN}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        decision: "HIDE_MOMENT",
        public_reason: "Hidden to protect personal boarding details",
        audit_notes: "Barcode exposed personal flight info",
      }),
    });
    expect(decideRes.status).toBe(200);

    // Suspend & unsuspend through Web Moderation route
    const suspendRes = await fetch(`${baseUrl}/moderation/accounts/${senderId}/suspend`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${MODERATOR_TOKEN}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        reason: "Repeated PII exposure",
        audit_notes: "Account suspended pending review",
      }),
    });
    expect(suspendRes.status).toBe(200);

    const unsuspendRes = await fetch(`${baseUrl}/moderation/accounts/${senderId}/suspend`, {
      method: "DELETE",
      headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
    });
    expect(unsuspendRes.status).toBe(200);

    // Resolved queue HTML now includes audit trail entries
    const resolvedHtml = await (
      await fetch(`${baseUrl}/moderation?status=RESOLVED`, {
        headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
      })
    ).text();
    expect(resolvedHtml).toContain("HIDE_MOMENT");
    expect(resolvedHtml).toContain("mod@wordway.app");
    expect(resolvedHtml).toContain("Barcode exposed personal flight info");
  });

  it("hydrates durable PostgreSQL-backed moderation state before listing and flushes every moderation mutation before responding", async () => {
    // Wrap InMemoryMomentsRepository with a distinct durable repository adapter (simulating Postgres across containers)
    const backing = new InMemoryMomentsRepository();
    let writeDelayMs = 15;
    let loadSnapshotCount = 0;

    const delayed = async <T>(op: () => Promise<T>): Promise<T> => {
      await new Promise((resolve) => setTimeout(resolve, writeDelayMs));
      return op();
    };

    const durableRepo: MomentsRepository = {
      loadSnapshot: async () => {
        loadSnapshotCount += 1;
        return backing.loadSnapshot();
      },
      upsertAccount: (a) => delayed(() => backing.upsertAccount(a)),
      findAccountById: (id) => backing.findAccountById(id),
      findActiveAccountByProvider: (p, s) => backing.findActiveAccountByProvider(p, s),
      saveSession: (s) => delayed(() => backing.saveSession(s)),
      findSessionByAccessTokenHash: (h) => backing.findSessionByAccessTokenHash(h),
      revokeSessionsForAccount: (id, ts) => delayed(() => backing.revokeSessionsForAccount(id, ts)),
      saveEmailOtpChallenge: (c) => backing.saveEmailOtpChallenge(c),
      findLatestActiveEmailOtpChallenge: (e) => backing.findLatestActiveEmailOtpChallenge(e),
      incrementEmailOtpAttempts: (id) => backing.incrementEmailOtpAttempts(id),
      consumeEmailOtpChallenge: (id, ts) => backing.consumeEmailOtpChallenge(id, ts),
      saveFriendInvite: (i) => delayed(() => backing.saveFriendInvite(i)),
      markFriendInviteUsed: (c, u, ts) => delayed(() => backing.markFriendInviteUsed(c, u, ts)),
      createFriendship: (f) => delayed(() => backing.createFriendship(f)),
      deleteFriendship: (a, b) => delayed(() => backing.deleteFriendship(a, b)),
      deleteAllFriendshipsForAccount: (id) => delayed(() => backing.deleteAllFriendshipsForAccount(id)),
      listFriendsForAccount: (id) => backing.listFriendsForAccount(id),
      saveBlockAndSeverFriendship: (a, b, ts) =>
        delayed(() => backing.saveBlockAndSeverFriendship(a, b, ts)),
      saveMediaUpload: (u) => delayed(() => backing.saveMediaUpload(u)),
      markMediaScheduledForDeletion: (k) => delayed(() => backing.markMediaScheduledForDeletion(k)),
      saveMoment: (m) => delayed(() => backing.saveMoment(m)),
      updateMoment: (m) => delayed(() => backing.updateMoment(m)),
      saveMomentSave: (m, s, ts, r) => delayed(() => backing.saveMomentSave(m, s, ts, r)),
      upsertPushToken: (a, p, t, ts) => delayed(() => backing.upsertPushToken(a, p, t, ts)),
      deletePushTokensForAccount: (id) => delayed(() => backing.deletePushTokensForAccount(id)),
      upsertModerationCase: (c) => delayed(() => backing.upsertModerationCase(c)),
      appendModerationAudit: (e) => delayed(() => backing.appendModerationAudit(e)),
      enqueueMediaHardDelete: (e) => delayed(() => backing.enqueueMediaHardDelete(e)),
      listDueMediaHardDeletes: (ts, limit) => backing.listDueMediaHardDeletes(ts, limit),
      markMediaHardDeleteCompleted: (id, ts) =>
        delayed(() => backing.markMediaHardDeleteCompleted(id, ts)),
    };

    const now = new Date("2026-12-05T10:00:00Z");
    const modVerifier = createStaticModeratorBearerVerifier({
      [MODERATOR_TOKEN]: { subject: "mod-durable@wordway.app", role: "MODERATOR" },
    });

    // Separate Moments API instance creates a reported Moment and flushes to shared DB
    const momentsApi = new MomentsService({
      repository: durableRepo,
      moderatorAuthVerifier: modVerifier,
      clock: () => now,
    });
    // Admin-Web uses its own MomentsService instance pointing at the same durable DB
    const adminMoments = new MomentsService({
      repository: durableRepo,
      moderatorAuthVerifier: modVerifier,
      clock: () => now,
    });
    const cloudService = new CloudService({ clock: () => now });

    const server = createAdminWebServer(cloudService, adminMoments);
    await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
    const addr = server.address() as AddressInfo;
    openServers.push({
      close: () =>
        new Promise<void>((resolve, reject) => server.close((e) => (e ? reject(e) : resolve()))),
    });
    const baseUrl = `http://127.0.0.1:${addr.port}`;

    // Seed report via momentsApi AFTER admin-web has already booted
    writeDelayMs = 1;
    const sender = momentsApi.createAccount({
      auth_provider: "EMAIL_OTP",
      provider_token: "durable-sender",
      display_name: "Nam",
      date_of_birth: "2000-01-01",
      age_attested_16_plus: true,
    }).body as AuthSessionResponse;
    const reporter = momentsApi.createAccount({
      auth_provider: "GOOGLE",
      provider_token: "durable-reporter",
      display_name: "Hoa",
      date_of_birth: "2000-01-02",
      age_attested_16_plus: true,
    }).body as AuthSessionResponse;
    const invite = momentsApi.createFriendInvite(`Bearer ${sender.access_token}`).body as {
      invite_code: string;
    };
    momentsApi.acceptFriendInvite(`Bearer ${reporter.access_token}`, invite.invite_code);
    const media = momentsApi.requestMediaUpload(`Bearer ${sender.access_token}`, {
      content_type: "image/webp",
      width_px: 512,
      height_px: 512,
      is_square: true,
      byte_size: 20480,
      sha256: "f".repeat(64),
      exif_stripped: true,
      face_plate_blur_applied: true,
    }).body as MediaUploadResponse;
    const moment = momentsApi.createMoment(`Bearer ${sender.access_token}`, {
      visibility: "DIRECT",
      card_origin: "AI",
      is_learner_edited: false,
      term: "durable-word",
      sense: "từ bền vững",
      part_of_speech: "noun",
      phonetic: "/ˈdjʊə.rə.bəl/",
      topic: "tech",
      difficulty: "B1",
      target_language: "en",
      native_language: "vi",
      media_key: media.media_key,
      recipient_account_ids: [reporter.account.account_id],
    }).body as MomentSummary;
    momentsApi.createReport(`Bearer ${reporter.access_token}`, {
      target_type: "MOMENT",
      target_id: moment.moment_id,
      reason_code: "OTHER",
      details: "Check durable hydration",
    });
    await momentsApi.flush();

    // 1. GET /moderation hydrates from durable repo so admin-web sees the case created in momentsApi
    const queueHtml = await (
      await fetch(`${baseUrl}/moderation`, {
        headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
      })
    ).text();
    expect(loadSnapshotCount).toBeGreaterThanOrEqual(1);
    expect(queueHtml).toContain("durable-word");

    const openCases = (await adminMoments.listModerationCasesAsync(`Bearer ${MODERATOR_TOKEN}`, {
      status: "OPEN",
    })).body as ModerationCaseListResponse;
    const caseId = openCases.items[0]?.case_id ?? "";
    expect(caseId).not.toBe("");

    // 2. Increase write delay to prove POST /decision awaits flush() BEFORE returning HTTP 200!
    writeDelayMs = 25;
    const decideRes = await fetch(`${baseUrl}/moderation/cases/${caseId}/decision`, {
      method: "POST",
      headers: {
        authorization: `Bearer ${MODERATOR_TOKEN}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        decision: "HIDE_MOMENT",
        public_reason: "Hidden durably",
        audit_notes: "Persisted before HTTP 200",
      }),
    });
    expect(decideRes.status).toBe(200);
    const snapAfterDecide = await backing.loadSnapshot();
    const persistedCase = snapAfterDecide.moderationCases.find((c) => c.caseId === caseId);
    expect(persistedCase?.status).toBe("RESOLVED");
    expect(persistedCase?.decision).toBe("HIDE_MOMENT");
    expect(
      snapAfterDecide.auditLog.some((e) => e.audit_notes === "Persisted before HTTP 200"),
    ).toBe(true);

    // 3. POST /suspend and DELETE /suspend both flush durably BEFORE returning HTTP 200!
    const suspendRes = await fetch(
      `${baseUrl}/moderation/accounts/${sender.account.account_id}/suspend`,
      {
        method: "POST",
        headers: {
          authorization: `Bearer ${MODERATOR_TOKEN}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({
          reason: "Durable suspend",
          audit_notes: "Suspended durably",
        }),
      },
    );
    expect(suspendRes.status).toBe(200);
    const accSuspended = await backing.findAccountById(sender.account.account_id);
    expect(accSuspended?.status).toBe("SUSPENDED");

    const unsuspendRes = await fetch(
      `${baseUrl}/moderation/accounts/${sender.account.account_id}/suspend`,
      {
        method: "DELETE",
        headers: { authorization: `Bearer ${MODERATOR_TOKEN}` },
      },
    );
    expect(unsuspendRes.status).toBe(200);
    const accActive = await backing.findAccountById(sender.account.account_id);
    expect(accActive?.status).toBe("ACTIVE");
  });
});
