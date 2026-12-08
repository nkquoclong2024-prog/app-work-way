package com.wordway.shared.core

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.moments.DirectMomentTtl
import com.wordway.shared.core.moments.InMemoryDemoMomentsTransport
import com.wordway.shared.core.moments.MediaUploadTicket
import com.wordway.shared.core.moments.MomentAuthProvider
import com.wordway.shared.core.moments.MomentsTransport
import com.wordway.shared.core.moments.MomentsTransportFailure
import com.wordway.shared.core.moments.MomentsTransportResult
import com.wordway.shared.core.moments.SquarePhotoPayload
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackDiskScan
import com.wordway.shared.core.packs.ModelPackStoragePort
import com.wordway.shared.core.packs.ModelPackTransferPort
import com.wordway.shared.core.packs.PackDownloadOutcome
import com.wordway.shared.core.packs.PackRemoveOutcome
import com.wordway.shared.core.packs.PackStage
import com.wordway.shared.core.packs.PartFileWriter
import com.wordway.shared.core.packs.SingleHopHeaders
import com.wordway.shared.core.packs.SingleHopOutcome
import com.wordway.shared.core.packs.SingleHopRequest
import com.wordway.shared.core.packs.TransferCancellationToken
import com.wordway.shared.core.speech.TextToSpeechPort
import com.wordway.shared.core.speech.TtsOrchestrator
import com.wordway.shared.core.speech.WordCheckEvaluator
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CardsPronunciationAndSanitizationHardeningTest {
    private val baseUtcMs = 1_796_500_000_000L

    @Test
    fun evaluateWordCheckPropagatesClockRollbackDetectedInsteadOfSwallowingIt() {
        createInMemorySqlDriver().use { driver ->
            val clock = FakeClock(utcMs = baseUtcMs, tzOffsetMinutes = 420)
            WordwayCore(driver = driver, clock = clock).use { core ->
                assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))
                val saved =
                    assertIs<CardSaveOutcome.Saved>(
                        core.cards.saveCandidate(
                            candidate =
                                CardCandidate(
                                    term = "coffee",
                                    canonicalTerm = "coffee",
                                    partOfSpeech = PartOfSpeech.NOUN,
                                    sense = "cà phê",
                                    phonetic = "/ˈkɒfi/",
                                    example = CardExample(target = "Hot coffee", native = "Cà phê nóng"),
                                    topic = "Food",
                                    difficulty = Difficulty.A1,
                                    targetLanguage = TargetLanguage.EN,
                                    nativeLanguage = LanguageCode.VI,
                                ),
                        ),
                    )
                val cardId = assertIs<SaveCardOutcome.Created>(saved.outcome).card.id

                // Roll device clock backward by 3 days to trigger ClockRollbackDetected on recall.
                clock.advanceHours(-72)
                val outcome = core.cards.evaluateWordCheck(cardId = cardId, spokenTranscript = "coffee")
                val failed = assertIs<WordCheckMutationOutcome.Failed>(outcome)
                assertIs<CoreError.ClockRollbackDetected>(failed.error)
            }
        }
    }

    @Test
    fun cardManagerBatchHydratesCollectionAndDueCardsInConstantQueries() {
        createInMemorySqlDriver().use { rawDriver ->
            val countingDriver = CountingSqlDriver(rawDriver)
            val clock = FakeClock(utcMs = baseUtcMs, tzOffsetMinutes = 420)
            WordwayCore(driver = countingDriver, clock = clock).use { core ->
                assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))
                repeat(25) { idx ->
                    val saved =
                        assertIs<CardSaveOutcome.Saved>(
                            core.cards.saveCandidate(
                                candidate =
                                    CardCandidate(
                                        term = "term-$idx",
                                        canonicalTerm = "term-$idx",
                                        partOfSpeech = PartOfSpeech.NOUN,
                                        sense = "nghĩa $idx",
                                        phonetic = "/tɜːrm/",
                                        example = CardExample(target = "Use term-$idx", native = "Dùng $idx"),
                                        topic = "Topic-${idx % 5}",
                                        difficulty = Difficulty.A2,
                                        targetLanguage = TargetLanguage.EN,
                                        nativeLanguage = LanguageCode.VI,
                                    ),
                                photoUri = "file:///photos/card-$idx.jpg",
                            ),
                        )
                    assertIs<SaveCardOutcome.Created>(saved.outcome)
                }

                countingDriver.resetCounts()
                val collection = core.cards.collection()
                assertEquals(25, collection.size)
                assertTrue(collection.all { it.topic != null && it.photos.size == 1 })
                assertTrue(
                    countingDriver.queryCount <= 5,
                    "Expected batched hydration <= 5 SELECTs for 25 cards, got ${countingDriver.queryCount}",
                )

                countingDriver.resetCounts()
                val due = core.cards.dueReviewCards()
                assertEquals(25, due.size)
                assertTrue(due.all { it.topic != null && it.photos.size == 1 })
                assertTrue(
                    countingDriver.queryCount <= 5,
                    "Expected batched dueReviewCards <= 5 SELECTs for 25 cards, got ${countingDriver.queryCount}",
                )
            }
        }
    }

    @Test
    fun wordCheckHandlesFrenchApostropheArticlesAndNonSpaceDelimitedJapaneseChinese() {
        // French l'eau / l’eau article stripping
        val frDirect = WordCheckEvaluator.evaluate("l'eau", "eau", TargetLanguage.FR)
        assertTrue(frDirect.matched, "French l'eau should match spoken 'eau': $frDirect")
        assertEquals("eau", frDirect.normalizedExpected)

        val frCurly = WordCheckEvaluator.evaluate("l'eau", "L’eau!", TargetLanguage.FR)
        assertTrue(frCurly.matched, "French l'eau should match curly apostrophe 'L’eau!': $frCurly")

        val frSentence = WordCheckEvaluator.evaluate("l'eau", "Je bois de l'eau fraîche.", TargetLanguage.FR)
        assertTrue(frSentence.matched, "French l'eau should match inside sentence: $frSentence")

        // Japanese & Chinese non-space-delimited utterance matching
        val jaMatch = WordCheckEvaluator.evaluate("お茶", "これはお茶です。", TargetLanguage.JA)
        assertTrue(jaMatch.matched, "Japanese お茶 should match inside continuous utterance: $jaMatch")

        val zhMatch = WordCheckEvaluator.evaluate("珍珠奶茶", "我想喝珍珠奶茶！", TargetLanguage.ZH)
        assertTrue(zhMatch.matched, "Chinese 珍珠奶茶 should match inside continuous utterance: $zhMatch")

        val zhMiss = WordCheckEvaluator.evaluate("珍珠奶茶", "我想喝咖啡", TargetLanguage.ZH)
        assertFalse(zhMiss.matched)
    }

    @Test
    fun ttsOrchestratorChunksJaZhAndDefersStreamAndSpeakAsyncUntilCollection() =
        runTest {
            val spoken = mutableListOf<String>()
            var stopCalls = 0
            val port =
                object : TextToSpeechPort {
                    override fun hasVoiceFor(language: LanguageCode): Boolean = true

                    override suspend fun speak(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        spoken.add(text)
                    }

                    override fun stop() {
                        stopCalls += 1
                    }
                }
            val tts = TtsOrchestrator(port = port)

            // Constructing an uncollected streamAndSpeakAsync flow must NOT cancel or touch anything.
            tts.streamAndSpeakAsync(events = emptyFlow(), playbackScope = backgroundScope)
            assertEquals(0, stopCalls)
            assertTrue(spoken.isEmpty())

            // CJK chunking
            tts.speakWordByWord("お茶、です！", LanguageCode.JA)
            assertEquals(listOf("お", "茶", "で", "す"), spoken)

            spoken.clear()
            tts.speakWordByWord("珍珠奶茶", LanguageCode.ZH)
            assertEquals(listOf("珍", "珠", "奶", "茶"), spoken)
        }

    @Test
    fun modelPacksSanitizesErrorsAndValidatesUnknownPackBeforeRemoving() =
        runTest(StandardTestDispatcher()) {
            val descriptor =
                ModelPackDescriptor(
                    id = ModelPackCatalog.CORE_OFFLINE_PACK_ID,
                    tier = ModelPackTier.CORE_OFFLINE,
                    targetLanguage = null,
                    displayName = "Test Core",
                    version = "1.0.0",
                    sizeBytes = 64L,
                    checksumSha256 = "0".repeat(64),
                    fileName = "core.litertlm",
                    localFileName = "core.litertlm",
                    downloadUrl = "https://models.wordway.test/core.litertlm",
                )
            val storage =
                object : ModelPackStoragePort {
                    override fun freeStorageBytes(): Long = 10L * 1024 * 1024 * 1024

                    override fun installedFilePath(descriptor: ModelPackDescriptor): String? = null

                    override fun partFileSize(descriptor: ModelPackDescriptor): Long = 0L

                    override fun scanFiles(descriptors: List<ModelPackDescriptor>): ModelPackDiskScan =
                        ModelPackDiskScan(emptySet(), emptyMap())

                    override fun openPartWriter(
                        descriptor: ModelPackDescriptor,
                        startOffset: Long,
                    ): PartFileWriter =
                        object : PartFileWriter {
                            override fun write(
                                bytes: ByteArray,
                                offset: Int,
                                length: Int,
                            ) = Unit

                            override fun sync() = Unit

                            override fun close() = Unit
                        }

                    override fun computeSha256Hex(
                        descriptor: ModelPackDescriptor,
                        fromPartFile: Boolean,
                        cancellation: TransferCancellationToken,
                    ): String? = null

                    override fun atomicCommitPart(descriptor: ModelPackDescriptor): String = "/tmp/core.litertlm"

                    override fun deletePackFiles(
                        descriptor: ModelPackDescriptor,
                        deleteInstalled: Boolean,
                        deletePart: Boolean,
                    ) = Unit
                }
            val secretUrl = "ftp://internal-host.secret/token=abc123"
            val leakingTransfer =
                object : ModelPackTransferPort {
                    override fun isOnWifi(): Boolean = true

                    override suspend fun executeSingleHop(
                        request: SingleHopRequest,
                        cancellation: TransferCancellationToken,
                        onHeaders: (SingleHopHeaders) -> Boolean,
                        onChunk: (buffer: ByteArray, length: Int) -> Unit,
                    ): SingleHopOutcome =
                        SingleHopOutcome.Completed(
                            SingleHopHeaders(statusCode = 302, location = secretUrl),
                            0L,
                        )
                }

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = leakingTransfer,
                    modelPackStoragePort = storage,
                    modelPackCatalogDescriptors = listOf(descriptor),
                    sessionScope = this,
                ).use { core ->
                    // Unknown pack removal fails cleanly without mutating internal state.
                    val unknownRemove = assertIs<PackRemoveOutcome.Failed>(core.modelPacks.removePack("non-existent"))
                    assertIs<CoreError.ModelPackNotFound>(unknownRemove.error)

                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(descriptor.id))
                    advanceUntilIdle()
                    val failedStage =
                        assertIs<PackStage.Failed>(
                            core.modelPacks.state.value.items
                                .single()
                                .stage,
                        )
                    assertFalse(
                        failedStage.messageVi.contains("secret") || failedStage.messageVi.contains("ftp://"),
                        "Learner-facing error must not leak redirect URL: ${failedStage.messageVi}",
                    )
                }
            }
        }

    @Test
    fun momentsRetryPendingUsesCanonicalVietnameseErrorInsteadOfKotlinToString() =
        runTest {
            val baseTransport = InMemoryDemoMomentsTransport()
            var failUploads = false
            val failingTransport =
                object : MomentsTransport by baseTransport {
                    override suspend fun requestMediaUpload(
                        accessToken: String,
                        photo: SquarePhotoPayload,
                    ): MomentsTransportResult<MediaUploadTicket> =
                        if (failUploads) {
                            MomentsTransportResult.Failure(
                                MomentsTransportFailure.ApiError(502, "INTERNAL_SQL_ERR", "pg stack trace"),
                            )
                        } else {
                            baseTransport.requestMediaUpload(accessToken, photo)
                        }
                }

            createInMemorySqlDriver().use { driver ->
                val clock = FakeClock(utcMs = baseUtcMs, tzOffsetMinutes = 420)
                WordwayCore(driver = driver, clock = clock, momentsTransport = failingTransport).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))
                    assertIs<MomentsAccountOutcome.Connected>(
                        core.moments.createAccount(
                            provider = MomentAuthProvider.APPLE,
                            providerToken = "tok-1",
                            displayName = "An",
                            dateOfBirth = "2000-01-01",
                            ageAttested16Plus = true,
                        ),
                    )
                    val saved =
                        assertIs<CardSaveOutcome.Saved>(
                            core.cards.saveCandidate(
                                candidate =
                                    CardCandidate(
                                        term = "tea",
                                        canonicalTerm = "tea",
                                        partOfSpeech = PartOfSpeech.NOUN,
                                        sense = "trà",
                                        phonetic = "/tiː/",
                                        example = CardExample(target = "Green tea", native = "Trà xanh"),
                                        topic = "Drink",
                                        difficulty = Difficulty.A1,
                                        targetLanguage = TargetLanguage.EN,
                                        nativeLanguage = LanguageCode.VI,
                                    ),
                                photoUri = "file:///tea.jpg",
                            ),
                        )
                    val cardId = assertIs<SaveCardOutcome.Created>(saved.outcome).card.id

                    // Accept demo friend so we have a valid recipient.
                    assertIs<CircleFriendOutcome.Added>(
                        core.moments.acceptFriendInvite(InMemoryDemoMomentsTransport.DEMO_FRIEND_INVITE_CODE),
                    )
                    val friendId =
                        core.moments
                            .circleFriends()
                            .first()
                            .accountId

                    // Enqueue offline, then retry while upload fails with ServerError.
                    val queued =
                        core.moments.sendDirectMoment(
                            cardId = cardId,
                            recipientAccountIds = listOf(friendId),
                            photo =
                                SquarePhotoPayload(
                                    localUri = "file:///tea_sq.jpg",
                                    widthPx = 1080,
                                    heightPx = 1080,
                                    byteSize = 50_000,
                                    sha256 = "a".repeat(64),
                                    exifStripped = true,
                                    facePlateBlurApplied = true,
                                ),
                            ttl = DirectMomentTtl.HOURS_24,
                            isOffline = true,
                        )
                    assertIs<DirectMomentSendOutcome.QueuedOffline>(queued)

                    failUploads = true
                    assertIs<RetryPendingMomentsOutcome.Drained>(core.moments.retryPendingMoments())
                    val pending = core.moments.pendingSends().single()
                    val lastError = assertNotNull(pending.lastError)
                    assertFalse(
                        lastError.contains("ApiError(") || lastError.contains("pg stack trace"),
                        "Pending moment lastError must be canonical Vietnamese, got: $lastError",
                    )
                    assertTrue(lastError.contains("Moments"), "Expected canonical Vietnamese Moments error: $lastError")
                }
            }
        }
}
