package com.wordway.shared.core

import com.wordway.shared.contracts.ModelPackTier
import com.wordway.shared.core.engine.AppAttestationProvider
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.minigame.MinigameKind
import com.wordway.shared.core.moments.HttpMomentsTransport
import com.wordway.shared.core.moments.MediaUploadTicket
import com.wordway.shared.core.moments.MomentsRawHttpClient
import com.wordway.shared.core.moments.MomentsRawHttpRequest
import com.wordway.shared.core.moments.MomentsRawHttpResponse
import com.wordway.shared.core.moments.MomentsTransportFailure
import com.wordway.shared.core.moments.MomentsTransportResult
import com.wordway.shared.core.moments.SquarePhotoPayload
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WordwayM10ProductionHardeningTest {
    @Test
    fun coreErrorFormatterReturnsFriendlyVietnameseForAllCoreErrorsAndEngineFailures() {
        val allEngineFailures =
            listOf(
                EngineFailure.ModelUnavailable("internal-model-err"),
                EngineFailure.NetworkUnavailable("internal-net-err"),
                EngineFailure.Timeout("internal-timeout"),
                EngineFailure.ServerUnavailable("internal-503", httpStatus = 503, retryAfterSeconds = 15),
                EngineFailure.Cancelled("internal-cancel"),
                EngineFailure.PolicyViolation("internal-policy"),
                EngineFailure.QuotaExceeded("internal-quota", retryAfterSeconds = 60),
                EngineFailure.ApiVersionUnsupported("internal-426", minSupportedAppVersion = "1.2.0"),
                EngineFailure.AttestationFailed("internal-attest"),
                EngineFailure.InvalidRequest("internal-invalid", code = "BAD_REQ"),
            )
        val expectedEngineFailureClasses =
            EngineFailure::class.java.declaredClasses
                .filter { EngineFailure::class.java.isAssignableFrom(it) }
                .toSet()
        assertEquals(
            expectedEngineFailureClasses,
            allEngineFailures.map { it::class.java }.toSet(),
            "Every EngineFailure subtype must be covered",
        )

        val allCoreErrors =
            listOf(
                CoreError.CloudConsentRequired,
                CoreError.TrackAlreadyExists(TargetLanguage.EN),
                CoreError.TrackNotFound("track-missing"),
                CoreError.InvalidDailyReviewCap(999),
                CoreError.InvalidDailyGoalMinutes(7),
                CoreError.InvalidModelPack("internal-pack-err"),
                CoreError.ModelPackNotFound("pack-missing"),
                CoreError.WifiRequiredForModelPack("core-offline-v1"),
                CoreError.InsufficientStorageForModelPack("core-offline-v1", 2_500_000_000L, 500_000_000L),
                CoreError.ModelPackChecksumMismatch("core-offline-v1"),
                CoreError.NoActiveTrack,
                CoreError.EngineNotConfigured,
                CoreError.InvalidAsk("internal-ask-err"),
                CoreError.InvalidPronunciationAttempt("internal-pam-err"),
                CoreError.QueuedAskLimitReached(10),
                CoreError.QueuedAskNotFound("queued-missing"),
                CoreError.AskNotFound("ask-missing"),
                CoreError.ScenarioSessionNotFound("session-missing"),
                CoreError.InvalidScenarioSession("internal-scenario-err"),
                CoreError.TrackLanguageMismatch(TargetLanguage.EN, TargetLanguage.JA),
                CoreError.CardNotFound("card-missing"),
                CoreError.PhotoNotFound("card-1", "photo-missing"),
                CoreError.TripNotFound("trip-missing"),
                CoreError.InvalidCardInput("canonical_term must not be blank"),
                CoreError.InvalidTrip("internal-trip-err"),
                CoreError.InvalidTopic("internal-topic-err"),
                CoreError.IncompleteCardNotEligible("card-incomplete"),
                CoreError.InvalidRecall("internal-recall-err"),
                CoreError.ClockRollbackDetected(1000L, 9000L),
                CoreError.MomentsAgeGateLocked,
                CoreError.MomentsAccountRequired,
                CoreError.MomentsSessionExpired,
                CoreError.MomentsAccountNotFound,
                CoreError.MomentsAccountAlreadyExists,
                CoreError.MomentsRateLimited(retryAfterSeconds = 30),
                CoreError.MomentsRateLimited(retryAfterSeconds = null),
                CoreError.MomentsUnauthorized("internal-unauth"),
                CoreError.MomentsTransportNotConfigured,
                CoreError.MomentsAccountSuspended("internal-suspend"),
                CoreError.CircleLimitReached(20),
                CoreError.MomentNotFound("moment-missing"),
                CoreError.InvalidMomentInput("internal-moment-input"),
                CoreError.MomentsRequestFailed("NOT_FOUND", "internal-404"),
                CoreError.MomentsRequestFailed("SERVER_ERROR", "internal-500"),
                CoreError.DiscoverNotEnabled,
                CoreError.ManualCardNotEligibleForDiscover("internal-manual"),
            ) + allEngineFailures.map { CoreError.EngineRequestFailed(it) }

        val expectedCoreErrorClasses =
            CoreError::class.java.declaredClasses
                .filter { CoreError::class.java.isAssignableFrom(it) }
                .toSet()
        assertEquals(
            expectedCoreErrorClasses,
            allCoreErrors.map { it::class.java }.toSet(),
            "Every CoreError subtype must be covered",
        )

        allCoreErrors.forEach { err ->
            val formatted = CoreErrorFormatter.formatVi(err)
            assertTrue(formatted.isNotBlank(), "Formatted message must not be blank for $err")
            assertFalse(formatted.contains("CoreError"), "Must not leak raw Kotlin class name: $formatted")
            assertFalse(formatted.contains("EngineFailure"), "Must not leak raw EngineFailure class name: $formatted")
            assertFalse(formatted.contains("canonical_term"), "Must not leak raw English validation text: $formatted")
            assertFalse(formatted.contains("internal-"), "Must not leak raw internal error reason: $formatted")
            assertFalse(formatted.contains("SHA-256"), "Must not leak SHA-256 jargon: $formatted")
            assertFalse(formatted.contains("Google Play Services"), "Must be platform-neutral: $formatted")
        }
    }

    @Test
    fun weekdayLabelViComputesAccurateVietnameseWeekdayFromIsoDate() {
        assertEquals("CN", WordwayDisplayLabels.weekdayLabelVi("2026-12-06"))
        assertEquals("T7", WordwayDisplayLabels.weekdayLabelVi("2026-12-05"))
        assertEquals("T2", WordwayDisplayLabels.weekdayLabelVi("2026-12-07"))
        assertEquals("T4", WordwayDisplayLabels.weekdayLabelVi("2026-12-09"))
        assertEquals("Tiếng Nhật", WordwayDisplayLabels.targetLanguageNameVi(TargetLanguage.JA))
        assertEquals("danh từ", WordwayDisplayLabels.partOfSpeechVi(com.wordway.shared.contracts.PartOfSpeech.NOUN))
    }

    @Test
    fun backendWiringFailsClosedWithoutDemoMomentsWhenAllowDemoMomentsFallbackIsFalse() {
        val wiring =
            WordwayBackendWiring.build(
                localEngine = LocalEngine.demo(),
                config = WordwayEndpointConfig(),
                cloudTransportFactory = { error("Should not be called without cloudBaseUrl") },
                momentsHttpClientFactory = { error("Should not be called without momentsBaseUrl") },
                deviceIdProvider = { "dev-test" },
                attestationProvider =
                    object : AppAttestationProvider {
                        override suspend fun attestationToken(deviceId: String): String = "ww-attest.deadbeef"
                    },
                allowDemoMomentsFallback = false,
            )
        assertNull(wiring.cloudEngine)
        assertNull(wiring.momentsTransport)
    }

    @Test
    fun httpMomentsTransportFailsClosedWhenPresignedPhotoBytesAreMissing() =
        runTest {
            val dummyClient =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse =
                        MomentsRawHttpResponse.Http(200, "{}")

                    override suspend fun uploadPresignedPhoto(
                        uploadUrl: String,
                        contentType: String,
                        bytes: ByteArray,
                        headers: Map<String, String>,
                    ): MomentsRawHttpResponse = MomentsRawHttpResponse.Http(200, "")
                }
            val transport =
                HttpMomentsTransport(
                    baseUrl = "https://moments.wordway.app",
                    httpClient = dummyClient,
                    localPhotoBytesLoader = { null },
                )
            val result =
                transport.uploadSquarePhoto(
                    ticket =
                        MediaUploadTicket(
                            mediaKey = "moments/test.jpg",
                            uploadUrl = "https://r2.wordway.app/upload/signed?sig=abc",
                            expiresAtUtcMs = 999_999L,
                        ),
                    photo =
                        SquarePhotoPayload(
                            localUri = "demo://moments/missing.webp",
                            contentType = "image/jpeg",
                            widthPx = 1080,
                            heightPx = 1080,
                            byteSize = 0,
                            sha256 = "a".repeat(64),
                            exifStripped = true,
                            facePlateBlurApplied = true,
                            photoBytes = null,
                        ),
                )
            val fail = assertIs<MomentsTransportResult.Failure>(result)
            val invalidMedia = assertIs<MomentsTransportFailure.InvalidMedia>(fail.failure)
            assertEquals("MISSING_PHOTO_BYTES", invalidMedia.code)
        }

    @Test
    fun modelPackCatalogV1ProductionExposesOnlyActiveCoreModels() {
        val visible = ModelPackCatalog.v1ProductionDescriptors()
        assertEquals(2, visible.size)
        assertTrue(visible.all { it.tier == ModelPackTier.CORE_OFFLINE })
        assertEquals(
            setOf(ModelPackCatalog.CORE_OFFLINE_PACK_ID, ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID),
            visible.map { it.id }.toSet(),
        )
        ModelPackCatalog.entries
            .filter { it.tier != ModelPackTier.CORE_OFFLINE }
            .forEach { hidden ->
                assertFalse(ModelPackCatalog.isVisibleInV1Release(hidden))
            }
    }

    @Test
    fun minigameAvailabilityHidesObjectHuntAndAvoidsDemoCopyInStarterMessages() {
        createInMemorySqlDriver().use { driver ->
            WordwayCore(
                driver = driver,
                clock = FakeClock(utcMs = 1_796_600_000_000L, tzOffsetMinutes = 420),
                engine = LocalEngine.demo(),
            ).use { core ->
                assertIs<TrackMutationOutcome.Succeeded>(
                    core.learner.createTrack(targetLanguage = TargetLanguage.EN, level = Level.A2),
                )
                val availability = core.cards.minigameAvailability(includeObjectHunt = false)
                assertTrue(availability.none { it.kind == MinigameKind.OBJECT_HUNT })
                assertEquals(MinigameKind.entries.size - 1, availability.size)
                availability.forEach { entry ->
                    val msg = entry.lockMessageVi.orEmpty()
                    assertFalse(msg.contains("Demo", ignoreCase = true), "Must not contain 'Demo': $msg")
                }
            }
        }
    }
}
