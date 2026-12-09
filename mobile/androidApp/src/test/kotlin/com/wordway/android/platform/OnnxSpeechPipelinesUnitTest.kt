package com.wordway.android.platform

import com.wordway.shared.core.LanguageCode
import java.util.Base64
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OnnxSpeechPipelinesUnitTest {
    @Test
    fun `Supertonic 3 text processor normalizes NFKD, strips emojis, maps zh to na, chunks, and filters -1 tokens`() {
        assertEquals("vi", Supertonic3TextProcessor.mapLanguageTag(LanguageCode.VI))
        assertEquals("en", Supertonic3TextProcessor.mapLanguageTag(LanguageCode.EN))
        assertEquals("ja", Supertonic3TextProcessor.mapLanguageTag(LanguageCode.JA))
        assertEquals("ko", Supertonic3TextProcessor.mapLanguageTag(LanguageCode.KO))
        assertEquals("fr", Supertonic3TextProcessor.mapLanguageTag(LanguageCode.FR))
        assertEquals("na", Supertonic3TextProcessor.mapLanguageTag(LanguageCode.ZH))

        val processedEn =
            Supertonic3TextProcessor.preprocessText(
                rawText = "Hello 😀 — check e.g., test@wordway.app !",
                langTag = "en",
            )
        assertTrue(processedEn.startsWith("<en>") && processedEn.endsWith("</en>"))
        assertFalse(processedEn.contains("😀"))
        assertTrue(processedEn.contains("for example,"))
        assertTrue(processedEn.contains(" at "))
        assertFalse(processedEn.contains(" !"))
        assertTrue(processedEn.endsWith("!</en>"))

        // Auto-appends terminal period when punctuation is missing & wraps zh in <na>...</na>
        val processedZh = Supertonic3TextProcessor.preprocessText("Ni hao", langTag = "na")
        assertEquals("<na>Ni hao.</na>", processedZh)

        // Chunking splits long text gracefully below 300 chars for en/vi and 120 chars for ko/ja
        val longSentence = List(35) { "Wordway offline practice." }.joinToString(" ")
        val enChunks = Supertonic3TextProcessor.chunkText(longSentence, langTag = "en")
        assertTrue(enChunks.size >= 3)
        enChunks.forEach { chunk -> assertTrue(chunk.length <= 300) }

        val jaChunks = Supertonic3TextProcessor.chunkText(longSentence, langTag = "ja")
        assertTrue(jaChunks.size > enChunks.size)
        jaChunks.forEach { chunk -> assertTrue(chunk.length <= 120) }

        // Unicode indexer skips -1 entries and counts mappedContentTokens
        val indexer = IntArray(256) { cp -> if (cp in 32..126 && cp != 'z'.code) cp else -1 }
        val encoded = Supertonic3TextProcessor.encodeText("abz!", LanguageCode.EN, indexer)
        assertEquals(2, encoded.textIds.shape.size)
        assertEquals(1L, encoded.textIds.shape[0])
        val idData = encoded.textIds.data
        val tokenLen = idData.size.toLong()
        assertEquals(tokenLen, encoded.textIds.shape[1])
        assertEquals(
            listOf(1L, 1L, tokenLen),
            encoded.textMask.shape.toList(),
        )
        assertTrue(encoded.textMask.data.all { it == 1f })
        assertFalse(idData.contains(-1L))
        assertTrue(encoded.mappedContentTokens >= 3, "Mapped content tokens should count a, b, !")
    }

    @Test
    fun `Supertonic 3 config, voice style parser, and latent sampler enforce exact flow-matching tensor geometry`() {
        val config =
            Supertonic3Config.parseJson(
                """
                {
                  "ae": { "sample_rate": 44100, "base_chunk_size": 512 },
                  "ttl": { "chunk_compress_factor": 6, "latent_dim": 24 }
                }
                """.trimIndent(),
            )
        assertEquals(44_100, config.sampleRate)
        assertEquals(3_072, config.chunkSize)
        assertEquals(144, config.effectiveLatentDim)

        // Build full [1, 50, 256] style_ttl & [1, 8, 16] style_dp JSON matching voice_styles/F1.json
        val ttlRow = FloatArray(256) { 0.01f }.joinToString(prefix = "[", postfix = "]")
        val ttlMatrix = List(50) { ttlRow }.joinToString(prefix = "[", postfix = "]")
        val dpRow = FloatArray(16) { 0.02f }.joinToString(prefix = "[", postfix = "]")
        val dpMatrix = List(8) { dpRow }.joinToString(prefix = "[", postfix = "]")
        val styleJson =
            """
            {
              "style_ttl": { "dims": [1, 50, 256], "data": [$ttlMatrix] },
              "style_dp": { "dims": [1, 8, 16], "data": [$dpMatrix] }
            }
            """.trimIndent()
        val style = Supertonic3VoiceStyle.parseJson(styleJson)
        assertContentEquals(longArrayOf(1L, 50L, 256L), style.ttl.shape)
        assertEquals(50 * 256, style.ttl.data.size)
        assertContentEquals(longArrayOf(1L, 8L, 16L), style.dp.shape)
        assertEquals(8 * 16, style.dp.data.size)

        val sampled =
            Supertonic3OnnxTtsPipeline.sampleNoisyLatent(
                durationSec = 0.5f,
                config = config,
                random = Random(42),
            )
        assertEquals(22_050, sampled.wavSampleCount)
        // ceil(22050 / 3072) = 8 latent frames
        assertContentEquals(longArrayOf(1L, 144L, 8L), sampled.noisyLatent.shape)
        assertContentEquals(longArrayOf(1L, 1L, 8L), sampled.latentMask.shape)
        assertTrue(sampled.noisyLatent.data.all { it.isFinite() })
        assertTrue(sampled.latentMask.data.all { it == 1f })
    }

    @Test
    fun `OnnxAudioFeatureExtractor radix2 FFT, Kaldi 80-mel Fbank, and Whisper 80-mel Log-Mel match exact shapes`() {
        // 1. Radix-2 FFT peak bin on pure 1 kHz sine at 16 kHz (bin k = 32 for N = 512) + inverse roundtrip
        val n = 512
        val original = FloatArray(n) { i -> sin(2.0 * PI * 32.0 * i.toDouble() / n.toDouble()).toFloat() }
        val re = original.copyOf()
        val im = FloatArray(n)
        OnnxAudioFeatureExtractor.radix2Fft(re, im, inverse = false)

        var peakBin = 0
        var peakMag = -1f
        for (k in 0 until n / 2) {
            val mag = re[k] * re[k] + im[k] * im[k]
            if (mag > peakMag) {
                peakMag = mag
                peakBin = k
            }
        }
        assertEquals(32, peakBin, "Pure bin-32 sine wave must peak at FFT bin 32")

        OnnxAudioFeatureExtractor.radix2Fft(re, im, inverse = true)
        for (i in 0 until n) {
            assertTrue(abs(re[i] - original[i]) < 1e-4f, "IFFT roundtrip mismatch at $i")
            assertTrue(abs(im[i]) < 1e-4f, "IFFT imaginary residual at $i")
        }

        // 2. Kaldi 80-mel Fbank shape [1, T, 80]
        val pcm1Sec = FloatArray(16_000) { i -> (0.3 * sin(2.0 * PI * 440.0 * i / 16_000.0)).toFloat() }
        val kaldi = OnnxAudioFeatureExtractor.extractKaldiFbank(pcm1Sec)
        assertEquals(3, kaldi.shape.size)
        assertEquals(1L, kaldi.shape[0])
        // (16000 - 400) / 160 + 1 = 98 frames
        assertEquals(98L, kaldi.shape[1])
        assertEquals(80L, kaldi.shape[2])
        assertEquals(98 * 80, kaldi.data.size)
        assertTrue(kaldi.data.all { it.isFinite() })

        // 3. Whisper 80-mel Log-Mel exact shape [1, 80, 3000] with normalized OpenAI range
        val whisperMel = OnnxAudioFeatureExtractor.extractWhisperLogMel(pcm1Sec)
        assertContentEquals(longArrayOf(1L, 80L, 3_000L), whisperMel.shape)
        assertEquals(80 * 3_000, whisperMel.data.size)
        assertTrue(whisperMel.data.all { it.isFinite() })
        val maxVal = whisperMel.data.max()
        val minVal = whisperMel.data.min()
        // OpenAI clamping ensures max - min <= 8.0 / 4.0 = 2.0
        assertTrue(
            maxVal - minVal <= 2.001f,
            "Whisper log-mel dynamic range must clamp to <= 2.0 (got ${maxVal - minVal})",
        )
    }

    @Test
    fun `RmsVadEndpointDetector triggers after 400ms speech followed by 1100ms silence without false positives`() {
        val vad = RmsVadEndpointDetector()

        // Leading ambient noise (< 0.015f) never starts speech or triggers endpoint
        repeat(20) {
            assertFalse(vad.onFrame(rawRms = 0.005f, frameDurationMs = 100L))
        }
        assertFalse(vad.hasDetectedSpeech)
        assertFalse(vad.isEndpointTriggered)

        // Short transient click (200ms < 400ms min speech) + 1500ms silence must NOT endpoint yet
        assertFalse(vad.onFrame(rawRms = 0.03f, frameDurationMs = 200L))
        assertTrue(vad.hasDetectedSpeech)
        repeat(15) {
            assertFalse(vad.onFrame(rawRms = 0.003f, frameDurationMs = 100L))
        }
        assertFalse(vad.isEndpointTriggered)

        // Continued real speech (300ms -> total 500ms >= 400ms), then brief pause (500ms) + more speech resets silence
        assertFalse(vad.onFrame(rawRms = 0.04f, frameDurationMs = 300L))
        repeat(5) {
            assertFalse(vad.onFrame(rawRms = 0.002f, frameDurationMs = 100L))
        }
        assertFalse(vad.onFrame(rawRms = 0.025f, frameDurationMs = 100L))

        // Trailing silence reaches 1,000ms (still false) and triggers endpoint cleanly at 1,100ms
        repeat(10) {
            assertFalse(vad.onFrame(rawRms = 0.004f, frameDurationMs = 100L))
        }
        assertTrue(vad.onFrame(rawRms = 0.004f, frameDurationMs = 100L))
        assertTrue(vad.isEndpointTriggered)
    }

    @Test
    fun `Zipformer SentencePiece and Whisper Base64 UTF-8 BPE token decoders handle Vietnamese diacritics cleanly`() {
        // 1. Zipformer SentencePiece decoding
        val zipTokens =
            ZipformerOnnxAsrPipeline.parseSentencePieceTokens(
                """
                <blk> 0
                <unk> 1
                ▁cà 2
                ▁phê 3
                ▁sữa 4
                ▁đá 5
                """.trimIndent(),
            )
        assertEquals(
            "cà phê sữa đá",
            ZipformerOnnxAsrPipeline.decodeSentencePieceTokens(listOf(0, 2, 1, 3, 4, 5), zipTokens),
        )

        // 2. Whisper Base64 BPE decoding across multi-byte UTF-8 Vietnamese sequences split across consecutive tokens
        val encoder = Base64.getEncoder()
        val utf8Bytes = "Cà phê sữa".toByteArray(Charsets.UTF_8)
        // Deliberately split the multi-byte UTF-8 sequence into 2-byte chunks to prove raw byte reassembly!
        val lines = StringBuilder()
        val ids = mutableListOf<Int>()
        var tokenId = 10
        var idx = 0
        while (idx < utf8Bytes.size) {
            val end = (idx + 2).coerceAtMost(utf8Bytes.size)
            val b64 = encoder.encodeToString(utf8Bytes.copyOfRange(idx, end))
            lines.append("$b64 $tokenId\n")
            ids.add(tokenId)
            tokenId += 1
            idx = end
        }
        // Append special eot token (>= 50257) that must be ignored during decode
        ids.add(WhisperModelMeta.DEFAULT_EOT)

        val parsedBytes = WhisperOnnxAsrPipeline.parseBase64TokensFile(lines.toString())
        assertEquals(
            "Cà phê sữa",
            WhisperOnnxAsrPipeline.decodeBase64BpeTokens(ids, parsedBytes),
        )

        // 3. Whisper metadata language ID defaults & custom override parsing
        val defaultMeta = WhisperModelMeta.fromMetadata(emptyMap())
        assertEquals(50_278, defaultMeta.tokenIdFor(LanguageCode.VI))
        assertEquals(50_259, defaultMeta.tokenIdFor(LanguageCode.EN))
        assertEquals(50_260, defaultMeta.tokenIdFor(LanguageCode.ZH))
        assertEquals(50_264, defaultMeta.tokenIdFor(LanguageCode.KO))
        assertEquals(50_265, defaultMeta.tokenIdFor(LanguageCode.FR))
        assertEquals(50_266, defaultMeta.tokenIdFor(LanguageCode.JA))

        val customMeta =
            WhisperModelMeta.fromMetadata(
                mapOf(
                    "n_text_layer" to "4",
                    "n_text_state" to "384",
                    "all_language_codes" to "en,vi",
                    "all_language_tokens" to "50259,50278",
                ),
            )
        assertEquals(4, customMeta.nTextLayer)
        assertEquals(384, customMeta.nTextState)
        assertEquals(50_278, customMeta.tokenIdFor(LanguageCode.VI))
    }
}
