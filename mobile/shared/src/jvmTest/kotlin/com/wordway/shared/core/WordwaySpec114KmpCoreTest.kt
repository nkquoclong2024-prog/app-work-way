package com.wordway.shared.core

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.wordway.shared.contracts.ContractCodec
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.ask.AskDirectSubmissionOutcome
import com.wordway.shared.core.engine.AskSubmissionOutcome
import com.wordway.shared.core.engine.FakeEngine
import com.wordway.shared.core.packs.InMemoryModelPackStoragePort
import com.wordway.shared.core.packs.ModelPackArchiveFormat
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackRemoteFile
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.ModelPackTransferPort
import com.wordway.shared.core.packs.PackDownloadOutcome
import com.wordway.shared.core.packs.PackRemoveOutcome
import com.wordway.shared.core.packs.SingleHopHeaders
import com.wordway.shared.core.packs.SingleHopOutcome
import com.wordway.shared.core.packs.SingleHopRequest
import com.wordway.shared.core.packs.TransferCancellationToken
import com.wordway.shared.core.packs.VERIFIED_ARCHIVE_MARKER_FILE
import com.wordway.shared.core.speech.OnnxSpeechPackManifest
import com.wordway.shared.core.speech.OnnxSpeechPackRouter
import com.wordway.shared.db.WordwayDatabase
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.security.MessageDigest
import java.util.Locale
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WordwaySpec114KmpCoreTest {
    private val baseUtcMs = 1_797_000_000_000L

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { b -> "%02x".format(Locale.US, b) }

    private fun multiFileDescriptor(
        id: String,
        role: ModelPackRole,
        filesByPath: Map<String, ByteArray>,
        supportedLanguages: Set<LanguageCode> = LanguageCode.entries.toSet(),
    ): ModelPackDescriptor {
        val baseUrl = "https://huggingface.co/wordway-test/$id/resolve/main"
        val remoteFiles =
            filesByPath.map { (path, bytes) ->
                ModelPackRemoteFile(
                    relativePath = path,
                    downloadUrl = "$baseUrl/$path",
                    sizeBytes = bytes.size.toLong(),
                    checksumSha256 = sha256Hex(bytes),
                )
            }
        val totalBytes = remoteFiles.sumOf { it.sizeBytes }
        val bundleDigest =
            sha256Hex(
                remoteFiles
                    .sortedBy { it.relativePath }
                    .joinToString("\n") { "${it.relativePath}:${it.checksumSha256}" }
                    .encodeToByteArray(),
            )
        return ModelPackDescriptor(
            id = id,
            tier = ModelPackTier.TARGET_LANGUAGE,
            targetLanguage = null,
            displayName = "Test Speech Pack $id",
            version = "1.0.0",
            sizeBytes = totalBytes,
            checksumSha256 = bundleDigest,
            fileName = id,
            localFileName = id,
            downloadUrl = remoteFiles.first().downloadUrl,
            licenseSpdx = "OpenRAIL-M",
            requiresCustomMirror = false,
            packRole = role,
            archiveFormat = ModelPackArchiveFormat.MULTI_FILE_MANIFEST,
            extractedSizeBytes = totalBytes,
            supportedLanguages = supportedLanguages,
            remoteFiles = remoteFiles,
            speechManifest =
                OnnxSpeechPackManifest(
                    packId = id,
                    onnxFiles = filesByPath.keys.filter { it.endsWith(".onnx") },
                    sampleRateHz = if (role == ModelPackRole.SPEECH_TTS) 44_100 else 16_000,
                    tokensFile = filesByPath.keys.firstOrNull { !it.endsWith(".onnx") },
                    entryModel = filesByPath.keys.firstOrNull { it.endsWith(".onnx") },
                ),
        )
    }

    private fun staticMultiFileTransfer(filesByPath: Map<String, ByteArray>): ModelPackTransferPort =
        object : ModelPackTransferPort {
            override fun isOnWifi(): Boolean = true

            override suspend fun executeSingleHop(
                request: SingleHopRequest,
                cancellation: TransferCancellationToken,
                onHeaders: (SingleHopHeaders) -> Boolean,
                onChunk: (buffer: ByteArray, length: Int) -> Unit,
            ): SingleHopOutcome {
                val payload =
                    filesByPath.entries
                        .firstOrNull { (path, _) -> request.url.endsWith("/$path") }
                        ?.value
                        ?: return SingleHopOutcome.TransportError("Missing fixture for ${request.url}")
                val headers = SingleHopHeaders(statusCode = 200, contentLength = payload.size.toLong())
                if (onHeaders(headers)) {
                    onChunk(payload, payload.size)
                }
                return SingleHopOutcome.Completed(headers = headers, bytesStreamed = payload.size.toLong())
            }
        }

    private fun seedLegacyV6Driver(
        driver: JdbcSqliteDriver,
        sampleResponseJson1: String,
        sampleResponseJson2: String,
    ) {
        WordwayDatabase.Schema.create(driver)

        driver.execute(null, "PRAGMA foreign_keys = OFF;", 0)
        driver.execute(null, "DROP TABLE responses;", 0)
        driver.execute(null, "DROP TABLE asks;", 0)
        driver.execute(
            null,
            """
            CREATE TABLE scenario_sessions (
                id TEXT NOT NULL PRIMARY KEY,
                track_id TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
                scenario_code TEXT NOT NULL CHECK (length(trim(scenario_code)) > 0),
                turn_count INTEGER NOT NULL DEFAULT 0 CHECK (turn_count >= 0),
                status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'COMPLETED', 'ABANDONED')),
                started_at_utc_ms INTEGER NOT NULL,
                updated_at_utc_ms INTEGER NOT NULL
            );
            """.trimIndent(),
            0,
        )
        driver.execute(
            null,
            """
            CREATE TABLE asks (
                seq INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                id TEXT NOT NULL UNIQUE,
                track_id TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
                processing_mode TEXT NOT NULL CHECK (processing_mode IN ('OFFLINE', 'CLOUD')),
                status TEXT NOT NULL CHECK (
                    status IN ('QUEUED', 'IN_FLIGHT', 'COMPLETED', 'FAILED', 'EXPIRED', 'CANCELLED')
                ),
                question_text TEXT,
                audio_uri TEXT,
                photo_uri TEXT,
                scenario_id TEXT REFERENCES scenario_sessions(id) ON DELETE SET NULL,
                idempotency_key TEXT NOT NULL UNIQUE,
                created_at_utc_ms INTEGER NOT NULL,
                expires_at_utc_ms INTEGER,
                updated_at_utc_ms INTEGER NOT NULL
            );
            """.trimIndent(),
            0,
        )
        driver.execute(
            null,
            """
            CREATE TABLE responses (
                id TEXT NOT NULL PRIMARY KEY,
                ask_id TEXT NOT NULL UNIQUE REFERENCES asks(id) ON DELETE CASCADE,
                payload_json TEXT NOT NULL CHECK (length(trim(payload_json)) > 0),
                card_candidates_json TEXT NOT NULL DEFAULT '[]',
                created_at_utc_ms INTEGER NOT NULL
            );
            """.trimIndent(),
            0,
        )
        driver.execute(
            null,
            """
            INSERT INTO learner_profile VALUES (
                'learner-v6','vi',NULL,'OFFLINE','B',1,0,0,0,'BUDDY','core-offline-v1',
                NULL,1000,1000,1,10,1,1,1,1.0,1,'tts-legacy-removed-pack-v1',45
            );
            """.trimIndent(),
            0,
        )
        driver.execute(
            null,
            "INSERT INTO tracks VALUES ('track-v6','learner-v6','vi','en','A2',20,0,1000,1000);",
            0,
        )
        driver.execute(
            null,
            "UPDATE learner_profile SET active_track_id = 'track-v6' WHERE id = 'learner-v6';",
            0,
        )
        driver.execute(
            null,
            "INSERT INTO scenario_sessions VALUES ('legacy-s-1','track-v6','order_coffee',1,'ACTIVE',1000,1000);",
            0,
        )
        driver.execute(
            null,
            "INSERT INTO scenario_sessions VALUES ('legacy-s-2','track-v6','hotel_checkin',0,'COMPLETED',1100,1100);",
            0,
        )
        driver.execute(
            null,
            """
            INSERT INTO asks (
                seq, id, track_id, processing_mode, status, question_text, audio_uri, photo_uri,
                scenario_id, idempotency_key, created_at_utc_ms, expires_at_utc_ms, updated_at_utc_ms
            ) VALUES
                (1, 'ask-v6-1', 'track-v6', 'OFFLINE', 'COMPLETED', 'Câu hỏi 1', NULL, 'file:///p1.jpg', 'legacy-s-1', 'idem-1', 1000, NULL, 1000),
                (5, 'ask-v6-2', 'track-v6', 'OFFLINE', 'COMPLETED', 'Câu hỏi 2', NULL, 'file:///p2.jpg', NULL, 'idem-2', 2000, NULL, 2000),
                (9, 'ask-v6-3', 'track-v6', 'CLOUD', 'QUEUED', 'Câu hỏi chờ', NULL, NULL, 'legacy-s-2', 'idem-3', 3000, ${baseUtcMs + 86_400_000L}, 3000);
            """.trimIndent(),
            0,
        )
        driver.execute(
            null,
            """
            INSERT INTO responses (id, ask_id, payload_json, card_candidates_json, created_at_utc_ms)
            VALUES
                ('resp-v6-1', 'ask-v6-1', '${sampleResponseJson1.replace("'", "''")}', '[]', 1050),
                ('resp-v6-2', 'ask-v6-2', '${sampleResponseJson2.replace("'", "''")}', '[]', 2050);
            """.trimIndent(),
            0,
        )
        driver.execute(
            null,
            """
            INSERT INTO cards VALUES (
                'card-v6-1','track-v6','mug','mug','NOUN','cốc sứ','/mʌɡ/',NULL,NULL,NULL,'A2',
                'COMPLETE','AI',0,NULL,1.0,5.0,0,'2026-12-09',NULL,NULL,0,0,'NEW',1000,1000
            );
            """.trimIndent(),
            0,
        )
        driver.execute(null, "PRAGMA foreign_keys = ON;", 0)
    }

    @Test
    fun `SQLite v6 to v7 migration preserves all asks responses and cards under PRAGMA foreign_keys ON`() =
        runTest {
            assertEquals(8L, WordwayDatabase.Schema.version)

            val response1 =
                Response(
                    responseId = "resp-v6-1",
                    askId = "ask-v6-1",
                    nativeLanguage = LanguageCode.VI,
                    targetLanguage = TargetLanguage.EN,
                    processingMode = ProcessingMode.OFFLINE,
                    confidence = 0.92,
                    isLowConfidence = false,
                    modelVersion = "gemma-4-e2b-litert-lm",
                    segments = listOf(ResponseSegment(0, LanguageCode.VI, "Phản hồi 1")),
                )
            val response2 =
                Response(
                    responseId = "resp-v6-2",
                    askId = "ask-v6-2",
                    nativeLanguage = LanguageCode.VI,
                    targetLanguage = TargetLanguage.EN,
                    processingMode = ProcessingMode.OFFLINE,
                    confidence = 0.94,
                    isLowConfidence = false,
                    modelVersion = "gemma-4-e2b-litert-lm",
                    segments = listOf(ResponseSegment(0, LanguageCode.VI, "Phản hồi 2")),
                )
            val json1 = ContractCodec.encodeResponse(response1)
            val json2 = ContractCodec.encodeResponse(response2)

            // Verify BOTH direct migrate() AND inside an active SQLite transaction (Android/iOS driver behavior!)
            for (wrapInTransaction in listOf(false, true)) {
                val properties = Properties().apply { put("foreign_keys", "true") }
                JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, properties).use { driver ->
                    seedLegacyV6Driver(driver, json1, json2)

                    if (wrapInTransaction) {
                        driver.execute(null, "BEGIN IMMEDIATE;", 0)
                    }
                    WordwayDatabase.Schema.migrate(driver, oldVersion = 6L, newVersion = 7L)
                    if (wrapInTransaction) {
                        driver.execute(null, "COMMIT;", 0)
                    }

                    // 1. PRAGMA foreign_key_check reports zero violations
                    val fkViolations =
                        driver
                            .executeQuery(
                                identifier = null,
                                sql = "PRAGMA foreign_key_check;",
                                mapper = { cursor ->
                                    var count = 0
                                    while (cursor.next().value) count += 1
                                    QueryResult.Value(count)
                                },
                                parameters = 0,
                            ).value
                    assertEquals(0, fkViolations, "wrapInTransaction=$wrapInTransaction")

                    // 2. Legacy table & staging tables are gone
                    val tables =
                        driver
                            .executeQuery(
                                identifier = null,
                                sql = "SELECT name FROM sqlite_master WHERE type = 'table';",
                                mapper = { cursor ->
                                    val names = mutableSetOf<String>()
                                    while (cursor.next().value) {
                                        cursor.getString(0)?.let(names::add)
                                    }
                                    QueryResult.Value(names)
                                },
                                parameters = 0,
                            ).value
                    assertFalse("scenario_sessions" in tables)
                    assertFalse("responses_backup" in tables)
                    assertFalse("asks_new" in tables)
                    assertTrue("asks" in tables)
                    assertTrue("responses" in tables)

                    // 3. asks columns no longer include scenario_id
                    val askColumns =
                        driver
                            .executeQuery(
                                identifier = null,
                                sql = "PRAGMA table_info(asks);",
                                mapper = { cursor ->
                                    val cols = mutableSetOf<String>()
                                    while (cursor.next().value) {
                                        cursor.getString(1)?.let(cols::add)
                                    }
                                    QueryResult.Value(cols)
                                },
                                parameters = 0,
                            ).value
                    assertFalse("scenario_id" in askColumns)

                    // 4. Required indexes recreated on asks and responses
                    val indexes =
                        driver
                            .executeQuery(
                                identifier = null,
                                sql = "SELECT name FROM sqlite_master WHERE type = 'index';",
                                mapper = { cursor ->
                                    val names = mutableSetOf<String>()
                                    while (cursor.next().value) {
                                        cursor.getString(0)?.let(names::add)
                                    }
                                    QueryResult.Value(names)
                                },
                                parameters = 0,
                            ).value
                    assertTrue("idx_asks_track_status" in indexes)
                    assertTrue("idx_asks_status_expires" in indexes)
                    assertTrue("idx_responses_ask_id" in indexes)

                    // 5. All existing asks (preserving seq), responses, and cards survive cleanly
                    val preservedSeqs =
                        driver
                            .executeQuery(
                                identifier = null,
                                sql = "SELECT seq FROM asks ORDER BY seq ASC;",
                                mapper = { cursor ->
                                    val seqs = mutableListOf<Long>()
                                    while (cursor.next().value) {
                                        cursor.getLong(0)?.let(seqs::add)
                                    }
                                    QueryResult.Value(seqs)
                                },
                                parameters = 0,
                            ).value
                    assertEquals(listOf(1L, 5L, 9L), preservedSeqs)

                    WordwayCore(
                        driver = driver,
                        clock = FakeClock(utcMs = baseUtcMs),
                        engine = FakeEngine(),
                    ).use { core ->
                        assertEquals("Câu hỏi 1", core.ask.askById("ask-v6-1")?.questionText)
                        assertEquals("Câu hỏi 2", core.ask.askById("ask-v6-2")?.questionText)
                        assertEquals(listOf("ask-v6-3"), core.ask.queuedAsks().map { it.id })
                        assertEquals(response1, core.ask.responseForAsk("ask-v6-1")?.response)
                        assertEquals(response2, core.ask.responseForAsk("ask-v6-2")?.response)
                        assertEquals(listOf("mug"), core.cards.collection().map { it.term })

                        // 6. New Ask inserts cleanly with seq > 9 and stores a new Response
                        val newAsk =
                            assertIs<AskSubmissionOutcome.Completed>(
                                assertIs<AskDirectSubmissionOutcome.Succeeded>(
                                    core.ask.submitDirectAsk(questionText = "Câu hỏi mới sau nâng cấp"),
                                ).outcome,
                            )
                        assertNotNull(core.ask.responseForAsk(newAsk.ask.id))
                        val maxSeq =
                            driver
                                .executeQuery(
                                    identifier = null,
                                    sql = "SELECT MAX(seq) FROM asks;",
                                    mapper = { cursor ->
                                        assertTrue(cursor.next().value)
                                        QueryResult.Value(cursor.getLong(0) ?: 0L)
                                    },
                                    parameters = 0,
                                ).value
                        assertTrue(maxSeq > 9L)
                    }
                }
            }
        }

    @Test
    fun `downloading Supertonic 3 auto-activates preferredTtsPackId heals stale preference and ignores ASR packs`() =
        runTest(StandardTestDispatcher()) {
            val ttsFiles =
                linkedMapOf(
                    "onnx/text_encoder.onnx" to ByteArray(512) { 1 },
                    "onnx/unicode_indexer.json" to "{}".encodeToByteArray(),
                )
            val asrFiles =
                linkedMapOf(
                    "encoder.onnx" to ByteArray(512) { 2 },
                    "tokens.txt" to "a 1\n".encodeToByteArray(),
                )
            val supertonicDesc =
                multiFileDescriptor(
                    id = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    role = ModelPackRole.SPEECH_TTS,
                    filesByPath = ttsFiles,
                )
            val zipformerDesc =
                multiFileDescriptor(
                    id = ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                    role = ModelPackRole.SPEECH_ASR,
                    filesByPath = asrFiles,
                    supportedLanguages = setOf(LanguageCode.VI),
                )
            val storage = InMemoryModelPackStoragePort()
            val transfer = staticMultiFileTransfer(ttsFiles + asrFiles)

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackCatalogDescriptors = listOf(supertonicDesc, zipformerDesc),
                    sessionScope = this,
                ).use { core ->
                    // 1. Recommended onboarding speech pack IDs exposed consistently (1 TTS + 1 ASR)
                    assertEquals(
                        listOf(
                            ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                            ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                        ),
                        core.modelPacks.onboardingSpeechPackIds(TargetLanguage.EN),
                    )
                    assertEquals(
                        listOf(
                            ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                            ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
                        ),
                        core.modelPacks.onboardingSpeechPackIds(TargetLanguage.JA),
                    )

                    // 2. Downloading an ASR pack does NOT modify preferredTtsPackId
                    assertNull(core.learner.current().preferredTtsPackId)
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(zipformerDesc.id))
                    advanceUntilIdle()
                    assertNull(core.learner.current().preferredTtsPackId)

                    // 3. Downloading Supertonic 3 auto-activates preferredTtsPackId immediately
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(supertonicDesc.id))
                    advanceUntilIdle()
                    assertEquals(
                        ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                        core.learner.current().preferredTtsPackId,
                    )
                    assertEquals(
                        ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                        core.learner.state.value.learner.preferredTtsPackId,
                    )

                    // 4. Removing Supertonic 3 clears preferredTtsPackId back to null
                    assertIs<PackRemoveOutcome.Removed>(core.modelPacks.removePack(supertonicDesc.id))
                    assertNull(core.learner.current().preferredTtsPackId)
                }

                // 5. Simulate legacy stale preferred_tts_pack_id in SQLite + crash-window recovery on startup
                driver.execute(
                    null,
                    "UPDATE learner_profile SET preferred_tts_pack_id = 'tts-legacy-removed-pack-v1';",
                    0,
                )
                storage.installedDirectories[supertonicDesc.localFileName] =
                    mapOf(
                        "onnx/text_encoder.onnx" to ttsFiles.getValue("onnx/text_encoder.onnx"),
                        "onnx/unicode_indexer.json" to ttsFiles.getValue("onnx/unicode_indexer.json"),
                        VERIFIED_ARCHIVE_MARKER_FILE to supertonicDesc.checksumSha256.encodeToByteArray(),
                    )

                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs + 60_000L),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackCatalogDescriptors = listOf(supertonicDesc, zipformerDesc),
                    sessionScope = this,
                ).use { restarted ->
                    // Even before reconcile heals DB preference, router ignores legacy ID cleanly
                    // and routes VI/EN/JA/KO/FR to Supertonic 3 while returning null (OS TTS) for ZH
                    listOf(
                        LanguageCode.VI,
                        LanguageCode.EN,
                        LanguageCode.JA,
                        LanguageCode.KO,
                        LanguageCode.FR,
                    ).forEach { supportedLang ->
                        val resolvedBeforeHeal =
                            OnnxSpeechPackRouter.resolveTtsPack(
                                language = supportedLang,
                                preferredPackId = restarted.learner.current().preferredTtsPackId,
                                directoryLookup = { packId ->
                                    if (packId == supertonicDesc.id) "/packs/$packId" else null
                                },
                            )
                        assertEquals(supertonicDesc.id, resolvedBeforeHeal?.packId)
                    }
                    assertNull(
                        OnnxSpeechPackRouter.resolveTtsPack(
                            language = LanguageCode.ZH,
                            preferredPackId = supertonicDesc.id,
                            directoryLookup = { packId ->
                                if (packId == supertonicDesc.id) "/packs/$packId" else null
                            },
                        ),
                    )

                    // Startup reconcile promotes Supertonic 3 AND heals stale preferredTtsPackId in SQLite!
                    restarted.modelPacks.reconcileOnStartup()
                    assertEquals(
                        ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                        restarted.learner.current().preferredTtsPackId,
                    )
                }
            }
        }
}
