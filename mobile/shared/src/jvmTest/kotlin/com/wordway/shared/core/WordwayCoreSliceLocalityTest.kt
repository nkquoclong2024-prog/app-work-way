package com.wordway.shared.core

import app.cash.sqldelight.Query
import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.NetworkPolicy
import com.wordway.shared.core.speech.PronunciationCapability
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

private class CountingSqlDriver(
    private val delegate: SqlDriver,
) : SqlDriver {
    var queryCount: Int = 0
        private set
    val executedQueries = mutableListOf<String>()

    fun resetCounts() {
        queryCount = 0
        executedQueries.clear()
    }

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        queryCount += 1
        executedQueries.add(sql.trim())
        return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
    }

    override fun execute(
        identifier: Int?,
        sql: String,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<Long> = delegate.execute(identifier, sql, parameters, binders)

    override fun newTransaction(): QueryResult<Transacter.Transaction> = delegate.newTransaction()

    override fun currentTransaction(): Transacter.Transaction? = delegate.currentTransaction()

    override fun addListener(
        vararg queryKeys: String,
        listener: Query.Listener,
    ) = delegate.addListener(*queryKeys, listener = listener)

    override fun removeListener(
        vararg queryKeys: String,
        listener: Query.Listener,
    ) = delegate.removeListener(*queryKeys, listener = listener)

    override fun notifyListeners(vararg queryKeys: String) = delegate.notifyListeners(*queryKeys)

    override fun close() = delegate.close()
}

@OptIn(ExperimentalCoroutinesApi::class)
class WordwayCoreSliceLocalityTest {
    private fun candidate(index: Int): CardCandidate =
        CardCandidate(
            term = "word-$index",
            canonicalTerm = "word-$index",
            partOfSpeech = PartOfSpeech.NOUN,
            sense = "nghĩa $index",
            phonetic = "/wɜːrd$index/",
            example = CardExample(target = "This is word-$index.", native = "Đây là từ $index."),
            topic = "Daily",
            difficulty = Difficulty.A2,
            targetLanguage = TargetLanguage.EN,
            nativeLanguage = LanguageCode.VI,
            confidence = 0.95,
        )

    @Test
    fun coldStartQueryBudgetIsConstantO1EvenWithTwentyFiveDueCards() {
        val rawDriver = createInMemorySqlDriver()
        val clock = FakeClock(utcMs = 1_765_000_000_000L)

        // Seed a populated database with 25 due cards, consents, and a track
        val seedCore = WordwayCore(driver = rawDriver, clock = clock)
        seedCore.learner.createTrack(targetLanguage = TargetLanguage.EN, level = Level.A2, activate = true)
        seedCore.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
        for (i in 1..25) {
            seedCore.cards.saveCandidate(candidate = candidate(i), photoUri = "file:///tmp/photo-$i.jpg")
        }
        seedCore.close()

        // Measure cold start on the SAME populated database (formerly 25 + 2*25 = 75+ SELECTs!)
        val countingDriver = CountingSqlDriver(rawDriver)
        val coldCore = WordwayCore(driver = countingDriver, clock = clock)

        assertTrue(
            countingDriver.queryCount <= 12,
            "Expected O(1) <= 12 cold-start SELECTs with 25 due cards, got ${countingDriver.queryCount}:\n" +
                countingDriver.executedQueries.joinToString("\n---\n"),
        )
        assertEquals(25, coldCore.cards.state.value.savedCardCount)
        assertEquals(WordwayCore.DEFAULT_DAILY_REVIEW_CAP, coldCore.cards.state.value.dueReviewCount)
        assertTrue(coldCore.learner.state.value.isCloudConsentActive)
        coldCore.close()
    }

    @Test
    fun hotMutationsRefreshOnlyAffectedSlicesWithinStrictQueryBudget() =
        runTest(UnconfinedTestDispatcher()) {
            val countingDriver = CountingSqlDriver(createInMemorySqlDriver())
            val clock = FakeClock(utcMs = 1_765_000_000_000L)
            val core = WordwayCore(driver = countingDriver, clock = clock, sessionScope = backgroundScope)
            core.learner.createTrack(targetLanguage = TargetLanguage.EN, level = Level.A2, activate = true)
            core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
            val saved = assertIs<CardSaveOutcome.Saved>(core.cards.saveCandidate(candidate(1)))
            val cardId =
                when (val inner = saved.outcome) {
                    is com.wordway.shared.core.cards.SaveCardOutcome.Created -> inner.card.id
                    else -> error("Expected Created card")
                }

            var learnerEmissions = 0
            var askEmissions = 0
            var cardsEmissions = 0
            var modelPacksEmissions = 0
            var momentsEmissions = 0

            val jobs =
                listOf(
                    backgroundScope.launch {
                        core.learner.state
                            .drop(1)
                            .collect { learnerEmissions += 1 }
                    },
                    backgroundScope.launch {
                        core.ask.state
                            .drop(1)
                            .collect { askEmissions += 1 }
                    },
                    backgroundScope.launch {
                        core.cards.state
                            .drop(1)
                            .collect { cardsEmissions += 1 }
                    },
                    backgroundScope.launch {
                        core.modelPacks.state
                            .drop(1)
                            .collect { modelPacksEmissions += 1 }
                    },
                    backgroundScope.launch {
                        core.moments.state
                            .drop(1)
                            .collect { momentsEmissions += 1 }
                    },
                )

            fun resetAll() {
                countingDriver.resetCounts()
                learnerEmissions = 0
                askEmissions = 0
                cardsEmissions = 0
                modelPacksEmissions = 0
                momentsEmissions = 0
            }

            // 1. Learner setting mutation: <= 1 SELECT, ONLY Learner emits
            resetAll()
            core.learner.setAutoSave(true)
            assertTrue(countingDriver.queryCount <= 1, "setAutoSave ran ${countingDriver.queryCount} SELECTs")
            assertEquals(1, learnerEmissions)
            assertEquals(0, askEmissions)
            assertEquals(0, cardsEmissions)
            assertEquals(0, modelPacksEmissions)
            assertEquals(0, momentsEmissions)

            // 2. ProcessingMode switch: <= 1 SELECT, Cards updates pronunciationCapability in-memory (0 extra SQL)
            resetAll()
            core.learner.setProcessingMode(ProcessingMode.CLOUD)
            assertTrue(countingDriver.queryCount <= 1, "setProcessingMode ran ${countingDriver.queryCount} SELECTs")
            assertEquals(1, learnerEmissions)
            assertEquals(1, cardsEmissions)
            assertEquals(PronunciationCapability.CALIBRATED_PAM_CLOUD, core.cards.state.value.pronunciationCapability)
            assertEquals(0, askEmissions)
            assertEquals(0, modelPacksEmissions)
            assertEquals(0, momentsEmissions)

            // 3. ModelPack progress tick: ONLY ModelPacks emits (0 emissions on Ask/Cards/Learner/Moments!)
            core.modelPacks.startDownload(
                packId = ModelPackCatalog.CORE_OFFLINE_PACK_ID,
                freeStorageBytes = 8L * 1024L * 1024L * 1024L,
                networkPolicy = NetworkPolicy(isOnWifi = true),
            )
            resetAll()
            core.modelPacks.updateDownloadProgress(
                packId = ModelPackCatalog.CORE_OFFLINE_PACK_ID,
                downloadedBytes = 4L * 1024L * 1024L,
            )
            assertTrue(
                countingDriver.queryCount <= 2,
                "updateDownloadProgress ran ${countingDriver.queryCount} SELECTs",
            )
            assertEquals(1, modelPacksEmissions)
            assertEquals(0, askEmissions)
            assertEquals(0, cardsEmissions)
            assertEquals(0, learnerEmissions)
            assertEquals(0, momentsEmissions)

            // 4. Recall mutation: Cards revision bumps, Ask/ModelPacks/Moments untouched
            val revBefore = core.cards.state.value.revision
            resetAll()
            val recall = core.cards.recordRecall(cardId = cardId, source = RecallSource.REVIEW, passed = true)
            assertIs<RecallMutationOutcome.Recorded>(recall)
            assertTrue(core.cards.state.value.revision > revBefore)
            assertEquals(1, cardsEmissions)
            assertEquals(0, askEmissions)
            assertEquals(0, modelPacksEmissions)
            assertEquals(0, momentsEmissions)

            jobs.forEach { it.cancel() }
            core.close()
        }

    @Test
    fun trackSwitchEmitsInTopologicalLearnerBeforeCardsOrder() =
        runTest(UnconfinedTestDispatcher()) {
            val core = WordwayCore(driver = createInMemorySqlDriver(), sessionScope = backgroundScope)
            core.learner.createTrack(targetLanguage = TargetLanguage.EN, level = Level.A2, activate = true)
            val jaTrack =
                assertIs<TrackMutationOutcome.Succeeded>(
                    core.learner.createTrack(targetLanguage = TargetLanguage.JA, level = Level.A1, activate = false),
                ).track

            val observedOrder = mutableListOf<String>()
            var learnerTrackSeenWhenCardsEmitted: String? = null

            val job1 =
                backgroundScope.launch {
                    core.learner.state.drop(1).collect { slice ->
                        observedOrder.add("learner:${slice.activeTrack?.id}")
                    }
                }
            val job2 =
                backgroundScope.launch {
                    core.cards.state.drop(1).collect { slice ->
                        observedOrder.add("cards:${slice.activeTrackId}")
                        learnerTrackSeenWhenCardsEmitted =
                            core.learner.state.value.activeTrack
                                ?.id
                    }
                }

            val revBefore = core.cards.state.value.revision
            core.learner.switchActiveTrack(jaTrack.id)

            assertEquals(
                listOf("learner:${jaTrack.id}", "cards:${jaTrack.id}"),
                observedOrder,
            )
            assertEquals(jaTrack.id, learnerTrackSeenWhenCardsEmitted)
            assertEquals(revBefore + 1L, core.cards.state.value.revision)

            job1.cancel()
            job2.cancel()
            core.close()
        }
}
