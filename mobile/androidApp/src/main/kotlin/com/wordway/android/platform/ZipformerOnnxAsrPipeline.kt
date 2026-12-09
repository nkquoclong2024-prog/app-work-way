package com.wordway.android.platform

import java.io.File

/**
 * Real multi-model offline RNN-T Transducer ASR pipeline for `sherpa-onnx-zipformer-vi-int8`
 * (`ADR-0013`), matching `k2-fsa/sherpa-onnx` `offline-transducer-model.cc` and
 * `offline-transducer-greedy-search-decoder.cc`.
 *
 * Executes:
 * 1. 80-mel Kaldi Fbank extraction (`[1, T, 80]`).
 * 2. `encoder-epoch-12-avg-8.int8.onnx` -> `[1, T_out, D_enc]`.
 * 3. Stateful greedy RNN-T decoding across `decoder-epoch-12-avg-8.onnx` and
 *    `joiner-epoch-12-avg-8.int8.onnx` (context window `[blank_id, blank_id]`, up to
 *    `MAX_SYM_PER_FRAME = 3` symbols per encoder frame).
 * 4. SentencePiece `tokens.txt` decoding (`▁` -> space).
 */
internal class ZipformerOnnxAsrPipeline(
    private val sessionCache: OnnxSessionCache,
) {
    private val tokenTableLock = Any()
    private val cachedTokenTables = mutableMapOf<String, Map<Int, String>>()

    fun clearCache() {
        synchronized(tokenTableLock) {
            cachedTokenTables.clear()
        }
    }

    fun transcribe(
        packDirectory: File,
        resolvedFiles: ResolvedOnnxModelFiles,
        pcmSamples: FloatArray,
        isCancelled: () -> Boolean = { false },
    ): String {
        val encoderFile =
            findModelFile(packDirectory, resolvedFiles.modelFiles, "encoder-epoch-12-avg-8.int8.onnx", "encoder")
                ?: throw OnnxSpeechFallbackException("Zipformer thiếu tệp encoder ONNX")
        val decoderFile =
            findModelFile(packDirectory, resolvedFiles.modelFiles, "decoder-epoch-12-avg-8.onnx", "decoder")
                ?: throw OnnxSpeechFallbackException("Zipformer thiếu tệp decoder ONNX")
        val joinerFile =
            findModelFile(packDirectory, resolvedFiles.modelFiles, "joiner-epoch-12-avg-8.int8.onnx", "joiner")
                ?: throw OnnxSpeechFallbackException("Zipformer thiếu tệp joiner ONNX")
        val tokensFile =
            resolvedFiles.tokensFile
                ?: File(packDirectory, "tokens.txt").takeIf { it.isFile && it.length() > 0L }
                ?: throw OnnxSpeechFallbackException("Zipformer thiếu tệp tokens.txt")

        val tokenTable = loadOrGetTokenTable(tokensFile)
        if (tokenTable.isEmpty()) {
            throw OnnxSpeechFallbackException("Zipformer tokens.txt rỗng")
        }

        val fbank = OnnxAudioFeatureExtractor.extractKaldiFbank(pcmSamples)
        val numFrames = fbank.shape[1]

        val encoder = sessionCache.getOrLoad(encoderFile)
        val decoder = sessionCache.getOrLoad(decoderFile)
        val joiner = sessionCache.getOrLoad(joinerFile)

        val encInputNames = encoder.inputNames.toList()
        if (encInputNames.isEmpty()) {
            throw OnnxSpeechFallbackException("Zipformer encoder không có tensor đầu vào")
        }
        val featInputName = if ("x" in encInputNames) "x" else encInputNames[0]
        val lensInputName =
            when {
                "x_lens" in encInputNames -> "x_lens"
                encInputNames.size > 1 -> encInputNames[1]
                else -> null
            }

        val encInt64Inputs =
            if (lensInputName != null) {
                mapOf(lensInputName to OnnxInt64Tensor(longArrayOf(numFrames), longArrayOf(1L)))
            } else {
                emptyMap()
            }
        val encResult =
            encoder.runInference(
                floatInputs = mapOf(featInputName to fbank),
                int64Inputs = encInt64Inputs,
            )
        val encoderOut =
            encResult.floatOutputs["encoder_out"]
                ?: encResult.floatOutputs.values.firstOrNull()
                ?: throw OnnxSpeechFallbackException("Zipformer encoder trả về rỗng")

        val totalOutFrames: Int
        val encDim: Int
        when (encoderOut.shape.size) {
            3 -> {
                totalOutFrames = encoderOut.shape[1].toInt().coerceAtLeast(0)
                encDim = encoderOut.shape[2].toInt().coerceAtLeast(0)
            }
            2 -> {
                totalOutFrames = encoderOut.shape[0].toInt().coerceAtLeast(0)
                encDim = encoderOut.shape[1].toInt().coerceAtLeast(0)
            }
            else ->
                throw OnnxSpeechFallbackException(
                    "Zipformer encoder_out shape không hợp lệ: ${encoderOut.shape.contentToString()}",
                )
        }
        if (totalOutFrames <= 0 || encDim <= 0 || encoderOut.data.size < totalOutFrames * encDim) {
            throw OnnxSpeechFallbackException("Zipformer encoder_out không đủ dữ liệu")
        }
        val validOutFrames =
            encResult.int64Outputs.values
                .firstOrNull()
                ?.data
                ?.firstOrNull()
                ?.toInt()
                ?.coerceIn(1, totalOutFrames)
                ?: totalOutFrames

        val decInputName =
            decoder.inputNames.firstOrNull { it == "y" }
                ?: decoder.inputNames.firstOrNull()
                ?: throw OnnxSpeechFallbackException("Zipformer decoder thiếu tensor đầu vào")
        val contextSize =
            decoder.customMetadata["context_size"]?.toIntOrNull()?.takeIf { it > 0 }
                ?: decoder.inputSpecs[decInputName]
                    ?.shape
                    ?.lastOrNull()
                    ?.toInt()
                    ?.takeIf { it > 0 }
                ?: DEFAULT_CONTEXT_SIZE

        val joinerInputs = joiner.inputNames.toList()
        if (joinerInputs.size < 2) {
            throw OnnxSpeechFallbackException("Zipformer joiner cần ít nhất 2 tensor đầu vào")
        }
        val joinerEncName = if ("encoder_out" in joinerInputs) "encoder_out" else joinerInputs[0]
        val joinerDecName = if ("decoder_out" in joinerInputs) "decoder_out" else joinerInputs[1]
        val joinerEncExpects3D = joiner.inputSpecs[joinerEncName]?.shape?.size == 3
        val joinerDecExpects3D = joiner.inputSpecs[joinerDecName]?.shape?.size == 3

        val blankId = resolveSpecialId(tokenTable, "<blk>", DEFAULT_BLANK_ID)
        val unkId = resolveSpecialId(tokenTable, "<unk>", -1)

        val contextWindow = LongArray(contextSize) { blankId.toLong() }
        var decoderOut =
            runDecoderStep(
                decoder = decoder,
                decInputName = decInputName,
                contextWindow = contextWindow,
                expect3D = joinerDecExpects3D,
            )

        val emittedTokens = mutableListOf<Int>()
        val frameSlice = FloatArray(encDim)
        val encFrameShape =
            if (joinerEncExpects3D) {
                longArrayOf(
                    1L,
                    1L,
                    encDim.toLong(),
                )
            } else {
                longArrayOf(1L, encDim.toLong())
            }

        for (t in 0 until validOutFrames) {
            if (isCancelled()) return ""
            encoderOut.data.copyInto(
                destination = frameSlice,
                destinationOffset = 0,
                startIndex = t * encDim,
                endIndex = (t + 1) * encDim,
            )
            val encFrameTensor = OnnxFloatTensor(data = frameSlice, shape = encFrameShape)

            var symCount = 0
            while (symCount < MAX_SYM_PER_FRAME) {
                val joinerResult =
                    joiner.runInference(
                        floatInputs =
                            mapOf(
                                joinerEncName to encFrameTensor,
                                joinerDecName to decoderOut,
                            ),
                    )
                val logits =
                    joinerResult.floatOutputs.values
                        .firstOrNull()
                        ?.data
                        ?: throw OnnxSpeechFallbackException("Zipformer joiner trả về rỗng")
                val bestToken = argmax(logits)
                if (bestToken < 0 || bestToken == blankId || bestToken == unkId) {
                    break
                }
                emittedTokens.add(bestToken)
                for (i in 0 until contextSize - 1) {
                    contextWindow[i] = contextWindow[i + 1]
                }
                contextWindow[contextSize - 1] = bestToken.toLong()
                decoderOut =
                    runDecoderStep(
                        decoder = decoder,
                        decInputName = decInputName,
                        contextWindow = contextWindow,
                        expect3D = joinerDecExpects3D,
                    )
                symCount += 1
            }
        }

        return decodeSentencePieceTokens(emittedTokens, tokenTable)
    }

    private fun runDecoderStep(
        decoder: OnnxSessionHandle,
        decInputName: String,
        contextWindow: LongArray,
        expect3D: Boolean,
    ): OnnxFloatTensor {
        val result =
            decoder.runInference(
                int64Inputs =
                    mapOf(
                        decInputName to
                            OnnxInt64Tensor(
                                data = contextWindow.copyOf(),
                                shape = longArrayOf(1L, contextWindow.size.toLong()),
                            ),
                    ),
            )
        val raw =
            result.floatOutputs.values.firstOrNull()
                ?: throw OnnxSpeechFallbackException("Zipformer decoder trả về rỗng")
        val targetShape =
            if (expect3D) {
                longArrayOf(1L, 1L, raw.data.size.toLong())
            } else {
                longArrayOf(1L, raw.data.size.toLong())
            }
        return OnnxFloatTensor(data = raw.data, shape = targetShape)
    }

    private fun loadOrGetTokenTable(tokensFile: File): Map<Int, String> {
        val key = tokensFile.absolutePath
        synchronized(tokenTableLock) {
            cachedTokenTables[key]?.let { return it }
        }
        val parsed = parseSentencePieceTokens(tokensFile.readText(Charsets.UTF_8))
        synchronized(tokenTableLock) {
            cachedTokenTables[key] = parsed
        }
        return parsed
    }

    companion object {
        const val DEFAULT_CONTEXT_SIZE = 2
        const val DEFAULT_BLANK_ID = 0
        const val MAX_SYM_PER_FRAME = 3

        private val IGNORED_TOKENS = setOf("<blk>", "<sos/eos>", "<unk>", "<eps>", "<pad>", "<s>", "</s>")
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        internal fun hasRequiredModels(
            packDirectory: File,
            resolvedFiles: ResolvedOnnxModelFiles,
        ): Boolean =
            findModelFile(packDirectory, resolvedFiles.modelFiles, "encoder-epoch-12-avg-8.int8.onnx", "encoder") !=
                null &&
                findModelFile(
                    packDirectory,
                    resolvedFiles.modelFiles,
                    "decoder-epoch-12-avg-8.onnx",
                    "decoder",
                ) != null &&
                findModelFile(packDirectory, resolvedFiles.modelFiles, "joiner-epoch-12-avg-8.int8.onnx", "joiner") !=
                null

        internal fun parseSentencePieceTokens(rawText: String): Map<Int, String> {
            val table = linkedMapOf<Int, String>()
            rawText.lineSequence().forEachIndexed { lineIndex, rawLine ->
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) return@forEachIndexed
                val lastSpace = trimmed.lastIndexOf(' ')
                if (lastSpace > 0) {
                    val maybeId = trimmed.substring(lastSpace + 1).toIntOrNull()
                    if (maybeId != null) {
                        table[maybeId] = trimmed.substring(0, lastSpace)
                        return@forEachIndexed
                    }
                }
                table[lineIndex] = trimmed
            }
            return table
        }

        internal fun decodeSentencePieceTokens(
            tokenIds: List<Int>,
            tokenTable: Map<Int, String>,
        ): String {
            if (tokenIds.isEmpty() || tokenTable.isEmpty()) return ""
            val builder = StringBuilder()
            for (tokenId in tokenIds) {
                val piece = tokenTable[tokenId] ?: continue
                if (piece in IGNORED_TOKENS) continue
                builder.append(piece.replace('\u2581', ' '))
            }
            return MULTI_SPACE_REGEX.replace(builder.toString().trim(), " ")
        }

        private fun resolveSpecialId(
            tokenTable: Map<Int, String>,
            symbol: String,
            fallback: Int,
        ): Int = tokenTable.entries.firstOrNull { it.value == symbol }?.key ?: fallback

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

        private fun argmax(values: FloatArray): Int {
            if (values.isEmpty()) return -1
            var bestIdx = 0
            var bestVal = Float.NEGATIVE_INFINITY
            for (i in values.indices) {
                val v = values[i]
                if (v > bestVal) {
                    bestVal = v
                    bestIdx = i
                }
            }
            return bestIdx
        }
    }
}
