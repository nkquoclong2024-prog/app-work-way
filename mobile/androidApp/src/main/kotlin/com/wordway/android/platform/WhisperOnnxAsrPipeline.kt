package com.wordway.android.platform

import com.wordway.shared.core.LanguageCode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64

internal data class WhisperModelMeta(
    val nTextLayer: Int = DEFAULT_N_TEXT_LAYER,
    val nTextCtx: Int = DEFAULT_N_TEXT_CTX,
    val nTextState: Int = DEFAULT_N_TEXT_STATE,
    val sot: Int = DEFAULT_SOT,
    val eot: Int = DEFAULT_EOT,
    val transcribe: Int = DEFAULT_TRANSCRIBE,
    val noTimestamps: Int = DEFAULT_NO_TIMESTAMPS,
    val langToTokenId: Map<String, Int> = DEFAULT_LANG_TOKENS,
) {
    fun tokenIdFor(language: LanguageCode): Int =
        langToTokenId[language.isoCode]
            ?: DEFAULT_LANG_TOKENS[language.isoCode]
            ?: DEFAULT_LANG_TOKENS.getValue("en")

    companion object {
        const val DEFAULT_N_TEXT_LAYER = 6
        const val DEFAULT_N_TEXT_CTX = 448
        const val DEFAULT_N_TEXT_STATE = 512
        const val DEFAULT_SOT = 50_258
        const val DEFAULT_EOT = 50_257
        const val DEFAULT_TRANSCRIBE = 50_359
        const val DEFAULT_NO_TIMESTAMPS = 50_363

        // Verified OpenAI Whisper multilingual tokenizer language IDs (fallback when ONNX metadata omits them).
        val DEFAULT_LANG_TOKENS: Map<String, Int> =
            mapOf(
                "en" to 50_259,
                "zh" to 50_260,
                "ko" to 50_264,
                "fr" to 50_265,
                "ja" to 50_266,
                "vi" to 50_278,
            )

        fun fromMetadata(meta: Map<String, String>): WhisperModelMeta {
            val langMap = linkedMapOf<String, Int>()
            langMap.putAll(DEFAULT_LANG_TOKENS)
            val codes = meta["all_language_codes"]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
            val tokens = meta["all_language_tokens"]?.split(",")?.mapNotNull { it.trim().toIntOrNull() }
            if (codes != null && tokens != null && codes.size == tokens.size) {
                for (i in codes.indices) {
                    langMap[codes[i]] = tokens[i]
                }
            }
            return WhisperModelMeta(
                nTextLayer = meta["n_text_layer"]?.toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_N_TEXT_LAYER,
                nTextCtx = meta["n_text_ctx"]?.toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_N_TEXT_CTX,
                nTextState = meta["n_text_state"]?.toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_N_TEXT_STATE,
                sot = meta["sot"]?.toIntOrNull() ?: DEFAULT_SOT,
                eot = meta["eot"]?.toIntOrNull() ?: DEFAULT_EOT,
                transcribe = meta["transcribe"]?.toIntOrNull() ?: DEFAULT_TRANSCRIBE,
                noTimestamps = meta["no_timestamps"]?.toIntOrNull() ?: DEFAULT_NO_TIMESTAMPS,
                langToTokenId = langMap,
            )
        }
    }
}

/**
 * Real multi-model offline Whisper ASR pipeline for `sherpa-onnx-whisper-base` (`ADR-0013`),
 * matching `k2-fsa/sherpa-onnx` `offline-whisper-model.cc` and
 * `offline-whisper-greedy-search-decoder.cc`.
 *
 * Executes:
 * 1. 80-mel Whisper Log-Mel spectrogram (`[1, 80, 3000]`).
 * 2. `base-encoder.int8.onnx` -> `n_layer_cross_k`, `n_layer_cross_v`.
 * 3. Autoregressive greedy KV-cache decoding on `base-decoder.int8.onnx` starting with
 *    `[sot, lang_token, transcribe, no_timestamps]`, updating `self_k_cache`, `self_v_cache`,
 *    and `offset`, stopping on `eot` or `MAX_DECODE_TOKENS = 128`.
 * 4. Base64-encoded BPE UTF-8 byte-stream decoding via `base-tokens.txt`.
 */
internal class WhisperOnnxAsrPipeline(
    private val sessionCache: OnnxSessionCache,
    private val maxDecodeTokens: Int = MAX_DECODE_TOKENS,
) {
    private val tokenBytesLock = Any()
    private val cachedTokenBytes = mutableMapOf<String, Map<Int, ByteArray>>()

    fun clearCache() {
        synchronized(tokenBytesLock) {
            cachedTokenBytes.clear()
        }
    }

    fun transcribe(
        packDirectory: File,
        resolvedFiles: ResolvedOnnxModelFiles,
        pcmSamples: FloatArray,
        language: LanguageCode,
        isCancelled: () -> Boolean = { false },
    ): String {
        val encoderFile =
            findModelFile(packDirectory, resolvedFiles.modelFiles, "base-encoder.int8.onnx", "encoder")
                ?: throw OnnxSpeechFallbackException("Whisper thiếu tệp base-encoder ONNX")
        val decoderFile =
            findModelFile(packDirectory, resolvedFiles.modelFiles, "base-decoder.int8.onnx", "decoder")
                ?: throw OnnxSpeechFallbackException("Whisper thiếu tệp base-decoder ONNX")
        val tokensFile =
            resolvedFiles.tokensFile
                ?: File(packDirectory, "base-tokens.txt").takeIf { it.isFile && it.length() > 0L }
                ?: throw OnnxSpeechFallbackException("Whisper thiếu tệp base-tokens.txt")

        val tokenBytes = loadOrGetTokenBytes(tokensFile)
        if (tokenBytes.isEmpty()) {
            throw OnnxSpeechFallbackException("Whisper base-tokens.txt rỗng")
        }

        val mel = OnnxAudioFeatureExtractor.extractWhisperLogMel(pcmSamples)
        val encoder = sessionCache.getOrLoad(encoderFile)
        val decoder = sessionCache.getOrLoad(decoderFile)
        val meta = WhisperModelMeta.fromMetadata(encoder.customMetadata)

        // 1. Run encoder -> cross_k, cross_v
        val encInputName =
            encoder.inputNames.firstOrNull()
                ?: throw OnnxSpeechFallbackException("Whisper encoder thiếu tensor đầu vào")
        val encOutputNames = encoder.outputNames.toList()
        if (encOutputNames.size < 2) {
            throw OnnxSpeechFallbackException("Whisper encoder cần 2 tensor đầu ra (cross_k, cross_v)")
        }
        val encResult = encoder.runInference(floatInputs = mapOf(encInputName to mel))
        val crossK =
            encResult.floatOutputs[encOutputNames[0]]
                ?: encResult.floatOutputs.values.elementAtOrNull(0)
                ?: throw OnnxSpeechFallbackException("Whisper encoder thiếu n_layer_cross_k")
        val crossV =
            encResult.floatOutputs[encOutputNames[1]]
                ?: encResult.floatOutputs.values.elementAtOrNull(1)
                ?: throw OnnxSpeechFallbackException("Whisper encoder thiếu n_layer_cross_v")

        // 2. Initialize self KV cache [n_text_layer, 1, n_text_ctx, n_text_state]
        val decInputNames = decoder.inputNames.toList()
        val decOutputNames = decoder.outputNames.toList()
        if (decInputNames.size < 6 || decOutputNames.size < 3) {
            throw OnnxSpeechFallbackException(
                "Whisper decoder cần 6 đầu vào và >=3 đầu ra (inputs=${decInputNames.size}, outputs=${decOutputNames.size})",
            )
        }
        val kvShape =
            longArrayOf(
                meta.nTextLayer.toLong(),
                1L,
                meta.nTextCtx.toLong(),
                meta.nTextState.toLong(),
            )
        val kvCount = meta.nTextLayer * meta.nTextCtx * meta.nTextState
        var selfK = OnnxFloatTensor(FloatArray(kvCount), kvShape)
        var selfV = OnnxFloatTensor(FloatArray(kvCount), kvShape)

        val langTokenId = meta.tokenIdFor(language)
        val initialTokens =
            longArrayOf(
                meta.sot.toLong(),
                langTokenId.toLong(),
                meta.transcribe.toLong(),
                meta.noTimestamps.toLong(),
            )

        // 3. First decoder step over [sot, lang, transcribe, no_timestamps] at offset = 0
        val initOut =
            runDecoderStep(
                decoder = decoder,
                decInputNames = decInputNames,
                decOutputNames = decOutputNames,
                tokens = OnnxInt64Tensor(initialTokens, longArrayOf(1L, initialTokens.size.toLong())),
                selfK = selfK,
                selfV = selfV,
                crossK = crossK,
                crossV = crossV,
                offset = 0L,
            )
        selfK = initOut.nextSelfK
        selfV = initOut.nextSelfV

        val initLogits = initOut.logits
        if (initLogits.shape.size < 3) {
            throw OnnxSpeechFallbackException(
                "Whisper logits shape không hợp lệ: ${initLogits.shape.contentToString()}",
            )
        }
        val seqLen = initLogits.shape[1].toInt()
        val vocabSize = initLogits.shape[2].toInt()
        var nextToken = argmaxRange(initLogits.data, (seqLen - 1) * vocabSize, vocabSize)
        var currentOffset = initialTokens.size.toLong()

        // 4. Autoregressive greedy KV-cache loop
        val predictedTokens = ArrayList<Int>(32)
        val maxAllowedSteps = minOf(maxDecodeTokens, (meta.nTextCtx - initialTokens.size - 1).coerceAtLeast(0))

        for (step in 0 until maxAllowedSteps) {
            if (isCancelled() || nextToken < 0 || nextToken == meta.eot) {
                break
            }
            if (nextToken < meta.eot) {
                predictedTokens.add(nextToken)
            }
            if (currentOffset >= meta.nTextCtx - 1) {
                break
            }

            val stepOut =
                runDecoderStep(
                    decoder = decoder,
                    decInputNames = decInputNames,
                    decOutputNames = decOutputNames,
                    tokens = OnnxInt64Tensor(longArrayOf(nextToken.toLong()), longArrayOf(1L, 1L)),
                    selfK = selfK,
                    selfV = selfV,
                    crossK = crossK,
                    crossV = crossV,
                    offset = currentOffset,
                )
            selfK = stepOut.nextSelfK
            selfV = stepOut.nextSelfV
            currentOffset += 1L
            nextToken = argmaxRange(stepOut.logits.data, 0, vocabSize)
        }

        return decodeBase64BpeTokens(predictedTokens, tokenBytes, eotTokenId = meta.eot)
    }

    private data class WhisperStepOutput(
        val logits: OnnxFloatTensor,
        val nextSelfK: OnnxFloatTensor,
        val nextSelfV: OnnxFloatTensor,
    )

    private fun runDecoderStep(
        decoder: OnnxSessionHandle,
        decInputNames: List<String>,
        decOutputNames: List<String>,
        tokens: OnnxInt64Tensor,
        selfK: OnnxFloatTensor,
        selfV: OnnxFloatTensor,
        crossK: OnnxFloatTensor,
        crossV: OnnxFloatTensor,
        offset: Long,
    ): WhisperStepOutput {
        val result =
            decoder.runInference(
                int64Inputs =
                    mapOf(
                        decInputNames[0] to tokens,
                        decInputNames[5] to OnnxInt64Tensor(longArrayOf(offset), longArrayOf(1L)),
                    ),
                floatInputs =
                    mapOf(
                        decInputNames[1] to selfK,
                        decInputNames[2] to selfV,
                        decInputNames[3] to crossK,
                        decInputNames[4] to crossV,
                    ),
            )
        val logits =
            result.floatOutputs[decOutputNames[0]]
                ?: result.floatOutputs.values.elementAtOrNull(0)
                ?: throw OnnxSpeechFallbackException("Whisper decoder thiếu logits")
        val nextK =
            result.floatOutputs[decOutputNames[1]]
                ?: result.floatOutputs.values.elementAtOrNull(1)
                ?: throw OnnxSpeechFallbackException("Whisper decoder thiếu self_k_cache")
        val nextV =
            result.floatOutputs[decOutputNames[2]]
                ?: result.floatOutputs.values.elementAtOrNull(2)
                ?: throw OnnxSpeechFallbackException("Whisper decoder thiếu self_v_cache")
        return WhisperStepOutput(logits = logits, nextSelfK = nextK, nextSelfV = nextV)
    }

    private fun loadOrGetTokenBytes(tokensFile: File): Map<Int, ByteArray> {
        val key = tokensFile.absolutePath
        synchronized(tokenBytesLock) {
            cachedTokenBytes[key]?.let { return it }
        }
        val parsed = parseBase64TokensFile(tokensFile.readText(Charsets.UTF_8))
        synchronized(tokenBytesLock) {
            cachedTokenBytes[key] = parsed
        }
        return parsed
    }

    companion object {
        const val MAX_DECODE_TOKENS = 128
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        internal fun hasRequiredModels(
            packDirectory: File,
            resolvedFiles: ResolvedOnnxModelFiles,
        ): Boolean =
            findModelFile(packDirectory, resolvedFiles.modelFiles, "base-encoder.int8.onnx", "encoder") != null &&
                findModelFile(packDirectory, resolvedFiles.modelFiles, "base-decoder.int8.onnx", "decoder") != null

        internal fun parseBase64TokensFile(rawText: String): Map<Int, ByteArray> {
            val decoder = Base64.getDecoder()
            val table = HashMap<Int, ByteArray>(50_300)
            rawText.lineSequence().forEach { rawLine ->
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) return@forEach
                val lastSpace = trimmed.lastIndexOf(' ')
                if (lastSpace <= 0) return@forEach
                val tokenId = trimmed.substring(lastSpace + 1).toIntOrNull() ?: return@forEach
                val b64 = trimmed.substring(0, lastSpace).trim()
                if (b64.isEmpty() || b64 == "=") return@forEach
                val decoded = runCatching { decoder.decode(b64) }.getOrNull() ?: return@forEach
                table[tokenId] = decoded
            }
            return table
        }

        internal fun decodeBase64BpeTokens(
            tokenIds: List<Int>,
            tokenBytes: Map<Int, ByteArray>,
            eotTokenId: Int = WhisperModelMeta.DEFAULT_EOT,
        ): String {
            if (tokenIds.isEmpty() || tokenBytes.isEmpty()) return ""
            val rawBytes = ByteArrayOutputStream(tokenIds.size * 4)
            for (id in tokenIds) {
                if (id >= eotTokenId) continue
                val bytes = tokenBytes[id] ?: continue
                rawBytes.write(bytes)
            }
            val decoded = rawBytes.toString(Charsets.UTF_8.name()).trim()
            return MULTI_SPACE_REGEX.replace(decoded, " ")
        }

        private fun findModelFile(
            packDirectory: File,
            modelFiles: List<File>,
            exactName: String,
            roleKeyword: String,
        ): File? {
            val exact = File(packDirectory, exactName)
            if (exact.isFile && exact.length() > 0L) return exact
            return modelFiles.firstOrNull { file ->
                file.name.equals(exactName, ignoreCase = true) ||
                    file.name.contains(roleKeyword, ignoreCase = true)
            }
        }

        private fun argmaxRange(
            logits: FloatArray,
            offset: Int,
            length: Int,
        ): Int {
            if (offset < 0 || length <= 0 || offset + length > logits.size) return -1
            var bestIdx = 0
            var bestVal = Float.NEGATIVE_INFINITY
            for (i in 0 until length) {
                val score = logits[offset + i]
                if (score > bestVal) {
                    bestVal = score
                    bestIdx = i
                }
            }
            return bestIdx
        }
    }
}
