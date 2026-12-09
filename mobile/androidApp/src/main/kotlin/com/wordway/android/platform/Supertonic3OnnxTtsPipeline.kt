package com.wordway.android.platform

import com.wordway.shared.core.LanguageCode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.text.Normalizer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

data class Supertonic3Config(
    val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    val baseChunkSize: Int = DEFAULT_BASE_CHUNK_SIZE,
    val chunkCompressFactor: Int = DEFAULT_CHUNK_COMPRESS_FACTOR,
    val latentDim: Int = DEFAULT_LATENT_DIM,
) {
    val chunkSize: Int
        get() = baseChunkSize * chunkCompressFactor

    val effectiveLatentDim: Int
        get() = latentDim * chunkCompressFactor

    companion object {
        const val DEFAULT_SAMPLE_RATE = 44_100
        const val DEFAULT_BASE_CHUNK_SIZE = 512
        const val DEFAULT_CHUNK_COMPRESS_FACTOR = 6
        const val DEFAULT_LATENT_DIM = 24

        fun parseJson(raw: String): Supertonic3Config {
            val root = Json.parseToJsonElement(raw).jsonObject
            val ae = root["ae"]?.jsonObject
            val ttl = root["ttl"]?.jsonObject
            return Supertonic3Config(
                sampleRate = ae?.get("sample_rate")?.jsonPrimitive?.int ?: DEFAULT_SAMPLE_RATE,
                baseChunkSize = ae?.get("base_chunk_size")?.jsonPrimitive?.int ?: DEFAULT_BASE_CHUNK_SIZE,
                chunkCompressFactor =
                    ttl?.get("chunk_compress_factor")?.jsonPrimitive?.int
                        ?: DEFAULT_CHUNK_COMPRESS_FACTOR,
                latentDim = ttl?.get("latent_dim")?.jsonPrimitive?.int ?: DEFAULT_LATENT_DIM,
            )
        }
    }
}

data class Supertonic3VoiceStyle(
    val ttl: OnnxFloatTensor,
    val dp: OnnxFloatTensor,
) {
    companion object {
        fun parseJson(raw: String): Supertonic3VoiceStyle {
            val root = Json.parseToJsonElement(raw).jsonObject
            val ttlObj =
                root["style_ttl"]?.jsonObject
                    ?: throw OnnxSpeechFallbackException("Supertonic 3 voice style missing style_ttl")
            val dpObj =
                root["style_dp"]?.jsonObject
                    ?: throw OnnxSpeechFallbackException("Supertonic 3 voice style missing style_dp")
            return Supertonic3VoiceStyle(
                ttl = parseStyleComponent(ttlObj, "style_ttl"),
                dp = parseStyleComponent(dpObj, "style_dp"),
            )
        }

        private fun parseStyleComponent(
            component: JsonObject,
            fieldName: String,
        ): OnnxFloatTensor {
            val dimsElement =
                component["dims"]?.jsonArray
                    ?: throw OnnxSpeechFallbackException("Supertonic 3 $fieldName missing dims")
            val shape = LongArray(dimsElement.size) { idx -> dimsElement[idx].jsonPrimitive.int.toLong() }
            var expectedCount = 1L
            for (d in shape) {
                if (d <= 0L) {
                    throw OnnxSpeechFallbackException("Supertonic 3 $fieldName has invalid dim $d")
                }
                expectedCount *= d
            }
            val dataElement =
                component["data"]
                    ?: throw OnnxSpeechFallbackException("Supertonic 3 $fieldName missing data")
            val flat = ArrayList<Float>(expectedCount.toInt())
            flattenFloatJson(dataElement, flat)
            if (flat.size.toLong() != expectedCount) {
                throw OnnxSpeechFallbackException(
                    "Supertonic 3 $fieldName element count ${flat.size} != expected $expectedCount",
                )
            }
            return OnnxFloatTensor(
                data = FloatArray(flat.size) { flat[it] },
                shape = shape,
            )
        }

        private fun flattenFloatJson(
            element: JsonElement,
            out: MutableList<Float>,
        ) {
            when (element) {
                is JsonArray -> element.forEach { child -> flattenFloatJson(child, out) }
                is JsonPrimitive -> out.add(element.float)
                else -> Unit
            }
        }
    }
}

data class Supertonic3EncodedText(
    val textIds: OnnxInt64Tensor,
    val textMask: OnnxFloatTensor,
    val mappedContentTokens: Int,
)

/**
 * Verbatim Kotlin port of `supertone-inc/supertonic/main/py/helper.py` text preprocessing,
 * language tag wrapping (`vi`, `en`, `ja`, `ko`, `fr`; rejecting unsupported `zh` cleanly so
 * Chinese routes to OS TTS), chunking, and `unicode_indexer.json` token encoding.
 */
object Supertonic3TextProcessor {
    val AVAILABLE_LANGS: Set<String> =
        setOf(
            "en",
            "ko",
            "ja",
            "ar",
            "bg",
            "cs",
            "da",
            "de",
            "el",
            "es",
            "et",
            "fi",
            "fr",
            "hi",
            "hr",
            "hu",
            "id",
            "it",
            "lt",
            "lv",
            "nl",
            "pl",
            "pt",
            "ro",
            "ru",
            "sk",
            "sl",
            "sv",
            "tr",
            "uk",
            "vi",
        )

    private val SYMBOL_REPLACEMENTS: List<Pair<String, String>> =
        listOf(
            "\u2013" to "-",
            "\u2011" to "-",
            "\u2014" to "-",
            "_" to " ",
            "\u201c" to "\"",
            "\u201d" to "\"",
            "\u2018" to "'",
            "\u2019" to "'",
            "\u00b4" to "'",
            "`" to "'",
            "[" to " ",
            "]" to " ",
            "|" to " ",
            "/" to " ",
            "#" to " ",
            "\u2192" to " ",
            "\u2190" to " ",
        )

    private val SPECIAL_SYMBOLS_REGEX = Regex("[♥☆♡©\\\\]")

    private val EXPR_REPLACEMENTS: List<Pair<String, String>> =
        listOf(
            "@" to " at ",
            "e.g.," to "for example, ",
            "i.e.," to "that is, ",
        )

    private val PUNCT_SPACING_REPLACEMENTS: List<Pair<String, String>> =
        listOf(
            " ," to ",",
            " ." to ".",
            " !" to "!",
            " ?" to "?",
            " ;" to ";",
            " :" to ":",
            " '" to "'",
        )

    private val TERMINAL_PUNCT_REGEX =
        Regex("[.!?;:,'\"\u201C\u201D\u2018\u2019)\\]}…。」』】〉》›»]$")

    private val PARAGRAPH_SPLIT_REGEX = Regex("\\n\\s*\\n+")

    private val SENTENCE_SPLIT_REGEX =
        Regex(
            "(?<!Mr\\.)(?<!Mrs\\.)(?<!Ms\\.)(?<!Dr\\.)(?<!Prof\\.)(?<!Sr\\.)(?<!Jr\\.)" +
                "(?<!Ph\\.D\\.)(?<!etc\\.)(?<!e\\.g\\.)(?<!i\\.e\\.)(?<!vs\\.)(?<!Inc\\.)" +
                "(?<!Ltd\\.)(?<!Co\\.)(?<!Corp\\.)(?<!St\\.)(?<!Ave\\.)(?<!Blvd\\.)" +
                "(?<!\\b[A-Z]\\.)(?:(?<=[.!?])\\s+|(?<=[。！？])\\s*)",
        )

    private val CLAUSE_SPLIT_REGEX = Regex("(?<=[,、，])\\s*")

    private val MULTI_WHITESPACE_REGEX = Regex("\\s+")

    fun mapLanguageTag(language: LanguageCode): String =
        when (language) {
            LanguageCode.VI -> "vi"
            LanguageCode.EN -> "en"
            LanguageCode.JA -> "ja"
            LanguageCode.KO -> "ko"
            LanguageCode.FR -> "fr"
            LanguageCode.ZH ->
                throw OnnxSpeechFallbackException(
                    "Supertonic 3 chưa hỗ trợ tiếng Trung (zh) — chuyển sang giọng hệ thống.",
                )
        }

    fun parseUnicodeIndexer(rawJson: String): IntArray {
        val arr = Json.parseToJsonElement(rawJson).jsonArray
        return IntArray(arr.size) { idx -> arr[idx].jsonPrimitive.int }
    }

    fun preprocessText(
        rawText: String,
        langTag: String,
    ): String {
        if (langTag !in AVAILABLE_LANGS) {
            throw OnnxSpeechFallbackException(
                "Supertonic 3 không hỗ trợ mã ngôn ngữ '$langTag' — chuyển sang giọng hệ thống.",
            )
        }
        val normalizedLang = langTag
        var text = Normalizer.normalize(rawText, Normalizer.Form.NFKD)

        // Strip wide Unicode emoji codepoints verbatim per supertone helper.py / Helper.swift
        text = stripEmojis(text)

        for ((old, replacement) in SYMBOL_REPLACEMENTS) {
            text = text.replace(old, replacement)
        }
        text = SPECIAL_SYMBOLS_REGEX.replace(text, "")
        for ((old, replacement) in EXPR_REPLACEMENTS) {
            text = text.replace(old, replacement)
        }
        for ((old, replacement) in PUNCT_SPACING_REPLACEMENTS) {
            text = text.replace(old, replacement)
        }
        while (text.contains("\"\"")) {
            text = text.replace("\"\"", "\"")
        }
        while (text.contains("''")) {
            text = text.replace("''", "'")
        }
        while (text.contains("``")) {
            text = text.replace("``", "`")
        }
        text = MULTI_WHITESPACE_REGEX.replace(text, " ").trim()

        if (text.isNotEmpty() && !TERMINAL_PUNCT_REGEX.containsMatchIn(text)) {
            text += "."
        }
        return "<$normalizedLang>$text</$normalizedLang>"
    }

    fun chunkText(
        rawText: String,
        langTag: String,
    ): List<String> {
        val maxLen = if (langTag == "ko" || langTag == "ja") 120 else 300
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return emptyList()

        val paragraphs = PARAGRAPH_SPLIT_REGEX.split(trimmed).map { it.trim() }.filter { it.isNotEmpty() }
        val chunks = mutableListOf<String>()

        for (paragraph in paragraphs) {
            if (paragraph.length <= maxLen) {
                chunks.add(paragraph)
                continue
            }
            val sentences = SENTENCE_SPLIT_REGEX.split(paragraph).map { it.trim() }.filter { it.isNotEmpty() }
            var current = ""
            for (sentence in sentences) {
                val sep =
                    if (langTag == "ja" && current.lastOrNull() in CJK_JOIN_NO_SPACE_CHARS) {
                        ""
                    } else {
                        " "
                    }
                if (sentence.length > maxLen) {
                    if (current.isNotEmpty()) {
                        chunks.add(current.trim())
                        current = ""
                    }
                    splitOversizedSentence(sentence, maxLen, langTag, chunks)
                } else if (current.isEmpty()) {
                    current = sentence
                } else if (current.length + sep.length + sentence.length <= maxLen) {
                    current = "$current$sep$sentence"
                } else {
                    chunks.add(current.trim())
                    current = sentence
                }
            }
            if (current.isNotEmpty()) {
                chunks.add(current.trim())
            }
        }
        return chunks
    }

    fun encodeText(
        rawChunk: String,
        language: LanguageCode,
        indexer: IntArray,
    ): Supertonic3EncodedText {
        val langTag = mapLanguageTag(language)
        val wrapped = preprocessText(rawChunk, langTag)
        val openTag = "<$langTag>"
        val closeTag = "</$langTag>"
        val innerStart = openTag.length
        val innerEnd = (wrapped.length - closeTag.length).coerceAtLeast(innerStart)

        val tokenIds = ArrayList<Long>(wrapped.length)
        var mappedContentTokens = 0
        var idx = 0
        while (idx < wrapped.length) {
            val codePoint = wrapped.codePointAt(idx)
            val charCount = Character.charCount(codePoint)
            val mapped = if (codePoint in indexer.indices) indexer[codePoint] else -1
            if (mapped >= 0) {
                tokenIds.add(mapped.toLong())
                if (idx in innerStart until innerEnd && !Character.isWhitespace(codePoint) && codePoint != '.'.code) {
                    mappedContentTokens += 1
                }
            }
            idx += charCount
        }

        val length = tokenIds.size
        val idsArray = LongArray(length) { tokenIds[it] }
        val maskArray = FloatArray(length) { 1f }
        return Supertonic3EncodedText(
            textIds = OnnxInt64Tensor(data = idsArray, shape = longArrayOf(1L, length.toLong())),
            textMask = OnnxFloatTensor(data = maskArray, shape = longArrayOf(1L, 1L, length.toLong())),
            mappedContentTokens = mappedContentTokens,
        )
    }

    private val CJK_JOIN_NO_SPACE_CHARS = setOf('。', '！', '？', '、', '，')

    private fun splitOversizedSentence(
        sentence: String,
        maxLen: Int,
        langTag: String,
        out: MutableList<String>,
    ) {
        val clauseParts = CLAUSE_SPLIT_REGEX.split(sentence).map { it.trim() }.filter { it.isNotEmpty() }
        var current = ""
        for (part in clauseParts) {
            val sep =
                if (langTag == "ja" && current.lastOrNull() in CJK_JOIN_NO_SPACE_CHARS) {
                    ""
                } else {
                    " "
                }
            if (part.length > maxLen) {
                if (current.isNotEmpty()) {
                    out.add(current.trim())
                    current = ""
                }
                val words = MULTI_WHITESPACE_REGEX.split(part).filter { it.isNotEmpty() }
                var wordChunk = ""
                for (word in words) {
                    if (word.length > maxLen) {
                        if (wordChunk.isNotEmpty()) {
                            out.add(wordChunk.trim())
                            wordChunk = ""
                        }
                        var cursor = 0
                        while (cursor < word.length) {
                            val end = (cursor + maxLen).coerceAtMost(word.length)
                            out.add(word.substring(cursor, end))
                            cursor = end
                        }
                    } else if (wordChunk.isNotEmpty() && wordChunk.length + 1 + word.length > maxLen) {
                        out.add(wordChunk.trim())
                        wordChunk = word
                    } else {
                        wordChunk = if (wordChunk.isEmpty()) word else "$wordChunk $word"
                    }
                }
                if (wordChunk.isNotEmpty()) {
                    out.add(wordChunk.trim())
                }
            } else if (current.isEmpty()) {
                current = part
            } else if (current.length + sep.length + part.length <= maxLen) {
                current = "$current$sep$part"
            } else {
                out.add(current.trim())
                current = part
            }
        }
        if (current.isNotEmpty()) {
            out.add(current.trim())
        }
    }

    private fun stripEmojis(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val len = Character.charCount(cp)
            if (!isEmojiCodePoint(cp)) {
                out.appendCodePoint(cp)
            }
            i += len
        }
        return out.toString()
    }

    private fun isEmojiCodePoint(cp: Int): Boolean =
        cp in 0x1F600..0x1F64F ||
            cp in 0x1F300..0x1F5FF ||
            cp in 0x1F680..0x1F6FF ||
            cp in 0x1F700..0x1F77F ||
            cp in 0x1F780..0x1F7FF ||
            cp in 0x1F800..0x1F8FF ||
            cp in 0x1F900..0x1F9FF ||
            cp in 0x1FA00..0x1FA6F ||
            cp in 0x1FA70..0x1FAFF ||
            cp in 0x2600..0x26FF ||
            cp in 0x2700..0x27BF ||
            cp in 0x1F1E6..0x1F1FF
}

internal data class Supertonic3NoisyLatent(
    val noisyLatent: OnnxFloatTensor,
    val latentMask: OnnxFloatTensor,
    val wavSampleCount: Int,
)

/**
 * Real 4-model ONNX flow-matching TTS pipeline for `Supertone/supertonic-3` (`ADR-0013`).
 *
 * Executes:
 * 1. `onnx/duration_predictor.onnx` -> predicted duration scaled by `1 / speed`.
 * 2. `onnx/text_encoder.onnx` -> `text_emb`.
 * 3. `totalSteps` (5) denoising iterations on `onnx/vector_estimator.onnx` over Gaussian latent noise.
 * 4. `onnx/vocoder.onnx` -> 44.1 kHz mono float waveform trimmed to `duration * sampleRate`.
 */
internal class Supertonic3OnnxTtsPipeline(
    private val sessionCache: OnnxSessionCache,
    private val totalSteps: Int = DEFAULT_TOTAL_STEPS,
    private val silenceBetweenChunksSec: Float = DEFAULT_CHUNK_SILENCE_SEC,
    private val random: Random = Random.Default,
) {
    private data class CachedAssets(
        val config: Supertonic3Config,
        val indexer: IntArray,
        val defaultStyle: Supertonic3VoiceStyle,
        val stylesByVoiceName: Map<String, Supertonic3VoiceStyle>,
        val durationPredictorFile: File,
        val textEncoderFile: File,
        val vectorEstimatorFile: File,
        val vocoderFile: File,
    )

    private val assetsLock = Any()
    private val assetsByDir = mutableMapOf<String, CachedAssets>()

    fun clearAssetCache() {
        synchronized(assetsLock) {
            assetsByDir.clear()
        }
    }

    fun synthesize(
        packDirectory: File,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
        isCancelled: () -> Boolean = { false },
    ): Pair<FloatArray, Int> {
        val langTag = Supertonic3TextProcessor.mapLanguageTag(language)
        val assets = loadOrGetAssets(packDirectory)
        val chunks = Supertonic3TextProcessor.chunkText(text, langTag)
        if (chunks.isEmpty()) {
            return FloatArray(0) to assets.config.sampleRate
        }
        val style = resolveVoiceStyle(assets, voiceId)
        val safeSpeed = speechRate.coerceIn(0.5f, 2.0f)

        val dpSession = sessionCache.getOrLoad(assets.durationPredictorFile)
        val textEncSession = sessionCache.getOrLoad(assets.textEncoderFile)
        val vectorEstSession = sessionCache.getOrLoad(assets.vectorEstimatorFile)
        val vocoderSession = sessionCache.getOrLoad(assets.vocoderFile)

        val chunkWaveforms = ArrayList<FloatArray>(chunks.size)
        var totalSamples = 0
        val silenceSamples = (silenceBetweenChunksSec * assets.config.sampleRate).toInt().coerceAtLeast(0)

        for ((chunkIndex, chunk) in chunks.withIndex()) {
            if (isCancelled()) {
                return FloatArray(0) to assets.config.sampleRate
            }
            val encoded =
                Supertonic3TextProcessor.encodeText(
                    rawChunk = chunk,
                    language = language,
                    indexer = assets.indexer,
                )
            if (encoded.mappedContentTokens == 0 || encoded.textIds.data.isEmpty()) {
                throw OnnxSpeechFallbackException(
                    "Supertonic 3 không có ký tự hợp lệ cho ngôn ngữ '$langTag' — chuyển sang giọng hệ thống.",
                )
            }

            // 1. Duration predictor
            val dpResult =
                dpSession.runInference(
                    int64Inputs = mapOf("text_ids" to encoded.textIds),
                    floatInputs =
                        mapOf(
                            "style_dp" to style.dp,
                            "text_mask" to encoded.textMask,
                        ),
                )
            val durTensor =
                dpResult.floatOutputs.values.firstOrNull()
                    ?: throw OnnxSpeechFallbackException("Supertonic 3 duration_predictor trả về rỗng")
            val rawDuration = durTensor.data.firstOrNull() ?: 0f
            if (!rawDuration.isFinite() || rawDuration <= 0f) {
                throw OnnxSpeechFallbackException(
                    "Supertonic 3 duration_predictor trả về độ dài không hợp lệ ($rawDuration)",
                )
            }
            val scaledDurationSec = (rawDuration / safeSpeed).coerceIn(0.05f, MAX_CHUNK_DURATION_SEC)

            // 2. Text encoder
            val encResult =
                textEncSession.runInference(
                    int64Inputs = mapOf("text_ids" to encoded.textIds),
                    floatInputs =
                        mapOf(
                            "style_ttl" to style.ttl,
                            "text_mask" to encoded.textMask,
                        ),
                )
            val textEmb =
                encResult.floatOutputs.values.firstOrNull()
                    ?: throw OnnxSpeechFallbackException("Supertonic 3 text_encoder trả về rỗng")

            // 3. Gaussian noisy latent + mask + adaptive flow-matching denoising (3 steps for short terms, 5 for sentences)
            val effectiveSteps = resolveDiffusionSteps(text = text, defaultSteps = totalSteps)
            val sampled =
                sampleNoisyLatent(
                    durationSec = scaledDurationSec,
                    config = assets.config,
                    random = random,
                )
            var xt = sampled.noisyLatent
            val totalStepTensor = OnnxFloatTensor(floatArrayOf(effectiveSteps.toFloat()), longArrayOf(1L))
            for (step in 0 until effectiveSteps) {
                if (isCancelled()) {
                    return FloatArray(0) to assets.config.sampleRate
                }
                val currentStepTensor = OnnxFloatTensor(floatArrayOf(step.toFloat()), longArrayOf(1L))
                val vecResult =
                    vectorEstSession.runInference(
                        floatInputs =
                            mapOf(
                                "noisy_latent" to xt,
                                "text_emb" to textEmb,
                                "style_ttl" to style.ttl,
                                "text_mask" to encoded.textMask,
                                "latent_mask" to sampled.latentMask,
                                "current_step" to currentStepTensor,
                                "total_step" to totalStepTensor,
                            ),
                    )
                xt =
                    vecResult.floatOutputs.values.firstOrNull()
                        ?: throw OnnxSpeechFallbackException(
                            "Supertonic 3 vector_estimator trả về rỗng tại bước $step",
                        )
            }

            // 4. Vocoder -> trim to exact duration * sampleRate & clamp [-1f, 1f]
            val vocResult =
                vocoderSession.runInference(
                    floatInputs = mapOf("latent" to xt),
                )
            val rawWav =
                vocResult.floatOutputs.values
                    .firstOrNull()
                    ?.data
                    ?: throw OnnxSpeechFallbackException("Supertonic 3 vocoder trả về rỗng")
            if (rawWav.isEmpty()) {
                throw OnnxSpeechFallbackException("Supertonic 3 vocoder trả về mảng âm thanh rỗng")
            }

            val trimmedLen = sampled.wavSampleCount.coerceIn(1, rawWav.size)
            val chunkAudio =
                FloatArray(trimmedLen) { idx ->
                    val s = rawWav[idx]
                    if (s.isFinite()) s.coerceIn(-1f, 1f) else 0f
                }
            if (chunkIndex > 0) {
                totalSamples += silenceSamples
            }
            totalSamples += chunkAudio.size
            chunkWaveforms.add(chunkAudio)
        }

        if (chunkWaveforms.size == 1) {
            return chunkWaveforms[0] to assets.config.sampleRate
        }
        val combined = FloatArray(totalSamples)
        var cursor = 0
        chunkWaveforms.forEachIndexed { idx, chunkAudio ->
            if (idx > 0) {
                cursor += silenceSamples
            }
            chunkAudio.copyInto(combined, destinationOffset = cursor)
            cursor += chunkAudio.size
        }
        return combined to assets.config.sampleRate
    }

    private fun resolveVoiceStyle(
        assets: CachedAssets,
        voiceId: String?,
    ): Supertonic3VoiceStyle {
        val key = voiceId?.trim()?.uppercase().orEmpty()
        return assets.stylesByVoiceName[key] ?: assets.defaultStyle
    }

    private fun loadOrGetAssets(packDirectory: File): CachedAssets {
        val key = packDirectory.absolutePath
        synchronized(assetsLock) {
            assetsByDir[key]?.let { return it }
        }

        val configFile = requirePackFile(packDirectory, "onnx/tts.json")
        val indexerFile = requirePackFile(packDirectory, "onnx/unicode_indexer.json")
        val dpFile = requirePackFile(packDirectory, "onnx/duration_predictor.onnx")
        val textEncFile = requirePackFile(packDirectory, "onnx/text_encoder.onnx")
        val vectorEstFile = requirePackFile(packDirectory, "onnx/vector_estimator.onnx")
        val vocoderFile = requirePackFile(packDirectory, "onnx/vocoder.onnx")

        val f1File = File(packDirectory, "voice_styles/F1.json")
        val m1File = File(packDirectory, "voice_styles/M1.json")
        val stylesMap = linkedMapOf<String, Supertonic3VoiceStyle>()
        if (f1File.isFile && f1File.length() > 0L) {
            stylesMap["F1"] = Supertonic3VoiceStyle.parseJson(f1File.readText(Charsets.UTF_8))
        }
        if (m1File.isFile && m1File.length() > 0L) {
            stylesMap["M1"] = Supertonic3VoiceStyle.parseJson(m1File.readText(Charsets.UTF_8))
        }
        val defaultStyle =
            stylesMap["F1"]
                ?: stylesMap["M1"]
                ?: throw OnnxSpeechFallbackException(
                    "Thiếu tệp giọng Supertonic 3 (voice_styles/F1.json hoặc M1.json)",
                )

        val loaded =
            CachedAssets(
                config = Supertonic3Config.parseJson(configFile.readText(Charsets.UTF_8)),
                indexer = Supertonic3TextProcessor.parseUnicodeIndexer(indexerFile.readText(Charsets.UTF_8)),
                defaultStyle = defaultStyle,
                stylesByVoiceName = stylesMap,
                durationPredictorFile = dpFile,
                textEncoderFile = textEncFile,
                vectorEstimatorFile = vectorEstFile,
                vocoderFile = vocoderFile,
            )
        synchronized(assetsLock) {
            if (assetsByDir.isNotEmpty() && key !in assetsByDir) {
                assetsByDir.clear()
            }
            assetsByDir[key] = loaded
        }
        return loaded
    }

    private fun requirePackFile(
        packDir: File,
        relativePath: String,
    ): File {
        val file = File(packDir, relativePath)
        if (!file.isFile || file.length() <= 0L) {
            throw OnnxSpeechFallbackException("Thiếu tệp Supertonic 3 bắt buộc: $relativePath")
        }
        return file
    }

    companion object {
        const val SHORT_TERM_MAX_CHARS = 25
        const val SHORT_TERM_DIFFUSION_STEPS = 3
        const val DEFAULT_TOTAL_STEPS = 5
        const val DEFAULT_CHUNK_SILENCE_SEC = 0.3f
        private const val MAX_CHUNK_DURATION_SEC = 30.0f

        /**
         * Adaptive diffusion step count (`ADR-0014`): uses 3 denoising steps for short single
         * words/phrases (`<= 25` chars) to cut vector_estimator latency ~40%, and 5 steps for
         * longer example sentences.
         */
        fun resolveDiffusionSteps(
            text: String,
            defaultSteps: Int = DEFAULT_TOTAL_STEPS,
        ): Int {
            val safeDefault = defaultSteps.coerceAtLeast(1)
            val trimmed = text.trim()
            return if (trimmed.length <= SHORT_TERM_MAX_CHARS) {
                minOf(SHORT_TERM_DIFFUSION_STEPS, safeDefault)
            } else {
                safeDefault
            }
        }

        internal fun hasRequiredAssets(packDirectory: File): Boolean {
            if (!packDirectory.isDirectory) return false
            val required =
                listOf(
                    "onnx/tts.json",
                    "onnx/unicode_indexer.json",
                    "onnx/duration_predictor.onnx",
                    "onnx/text_encoder.onnx",
                    "onnx/vector_estimator.onnx",
                    "onnx/vocoder.onnx",
                )
            if (!required.all { rel -> File(packDirectory, rel).let { it.isFile && it.length() > 0L } }) {
                return false
            }
            val hasF1 = File(packDirectory, "voice_styles/F1.json").let { it.isFile && it.length() > 0L }
            val hasM1 = File(packDirectory, "voice_styles/M1.json").let { it.isFile && it.length() > 0L }
            return hasF1 || hasM1
        }

        internal fun sampleNoisyLatent(
            durationSec: Float,
            config: Supertonic3Config,
            random: Random = Random.Default,
        ): Supertonic3NoisyLatent {
            val wavSamples = (durationSec * config.sampleRate.toFloat()).toLong().coerceAtLeast(1L)
            val chunkSize = config.chunkSize.toLong().coerceAtLeast(1L)
            val latentLen = ((wavSamples + chunkSize - 1L) / chunkSize).toInt().coerceAtLeast(1)
            val latentDim = config.effectiveLatentDim.coerceAtLeast(1)

            val latentData = FloatArray(latentDim * latentLen)
            val maskData = FloatArray(latentLen) { 1f }

            // Box-Muller Gaussian sampling N(0, 1) masked by latentMask
            var i = 0
            while (i < latentData.size) {
                val u1 = random.nextDouble().coerceAtLeast(1e-7)
                val u2 = random.nextDouble()
                val mag = sqrt(-2.0 * ln(u1))
                val angle = 2.0 * PI * u2
                latentData[i] = (mag * cos(angle)).toFloat()
                if (i + 1 < latentData.size) {
                    latentData[i + 1] = (mag * sin(angle)).toFloat()
                }
                i += 2
            }

            // Apply mask element-wise across [1, latentDim, latentLen]
            for (d in 0 until latentDim) {
                val rowBase = d * latentLen
                for (t in 0 until latentLen) {
                    latentData[rowBase + t] *= maskData[t]
                }
            }

            return Supertonic3NoisyLatent(
                noisyLatent =
                    OnnxFloatTensor(
                        data = latentData,
                        shape = longArrayOf(1L, latentDim.toLong(), latentLen.toLong()),
                    ),
                latentMask =
                    OnnxFloatTensor(
                        data = maskData,
                        shape = longArrayOf(1L, 1L, latentLen.toLong()),
                    ),
                wavSampleCount = wavSamples.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            )
        }
    }
}
