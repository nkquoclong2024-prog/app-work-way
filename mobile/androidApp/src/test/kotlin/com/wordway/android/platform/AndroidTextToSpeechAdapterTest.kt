package com.wordway.android.platform

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AndroidTextToSpeechAdapterTest {
    @Test
    fun `onStop resumes and removes flushed QUEUE_FLUSH continuation cleanly without hanging`(): Unit =
        runBlocking {
            val registry = TtsUtteranceContinuationRegistry()
            val registered = CountDownLatch(1)

            val firstUtterance =
                async(Dispatchers.Default) {
                    suspendCancellableCoroutine<Unit> { cont ->
                        registry.register("utt-flushed-1", cont)
                        registered.countDown()
                    }
                }

            assertTrue(registered.await(5, TimeUnit.SECONDS))
            assertEquals(1, registry.pendingCount())

            // Android TextToSpeech.QUEUE_FLUSH invokes onStop(utteranceId, interrupted = true) instead of onDone.
            registry.onStop("utt-flushed-1", interrupted = true)

            withTimeout(2_000L) { firstUtterance.await() }
            assertEquals(0, registry.pendingCount())

            // Late duplicate callbacks from OEM TTS engines must be idempotent and never throw AlreadyResumed.
            registry.onDone("utt-flushed-1")
            registry.onError("utt-flushed-1")
            registry.onStop("utt-flushed-1", interrupted = false)
            assertEquals(0, registry.pendingCount())
        }

    @Test
    fun `clearAndCompleteAll releases every pending utterance on explicit stop`(): Unit =
        runBlocking {
            val registry = TtsUtteranceContinuationRegistry()
            val bothRegistered = CountDownLatch(2)

            val jobA =
                async(Dispatchers.Default) {
                    suspendCancellableCoroutine<Unit> { cont ->
                        registry.register("utt-a", cont)
                        bothRegistered.countDown()
                    }
                }
            val jobB =
                async(Dispatchers.Default) {
                    suspendCancellableCoroutine<Unit> { cont ->
                        registry.register("utt-b", cont)
                        bothRegistered.countDown()
                    }
                }

            assertTrue(bothRegistered.await(5, TimeUnit.SECONDS))
            assertEquals(2, registry.pendingCount())

            registry.clearAndCompleteAll()
            withTimeout(2_000L) {
                jobA.await()
                jobB.await()
            }
            assertEquals(0, registry.pendingCount())
        }
}
