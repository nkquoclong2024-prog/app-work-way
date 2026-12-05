package com.wordway.shared.core.engine

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.ContractCodec
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.Level
import com.wordway.shared.core.Persona
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.cards.TermNormalizer
import com.wordway.shared.core.scenarios.CuratedScenarioCatalog
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

data class LiteRtParsedAsk(
    val response: ResponseContract,
    val cardCandidates: List<CardCandidateContract>,
    val usedPlainTextFallback: Boolean = false,
)

/**
 * Pure-Kotlin bilingual prompt builder and contract-validated JSON parser shared by both
 * Android (`AndroidLiteRtInferencePort`) and iOS (`IosLiteRtInferencePort`) LiteRT-LM adapters.
 */
object LiteRtBilingualPromptCodec {
    const val DEFAULT_MODEL_VERSION = "gemma-4-e2b-litert-lm"

    private const val MAX_FOLLOW_UP_HISTORY = LocalEngine.DEFAULT_MAX_FOLLOW_UP_TURNS
    private const val DEFAULT_CONFIDENCE = 0.85
    private const val LOW_CONFIDENCE_THRESHOLD = 0.6
    private const val PLAIN_TEXT_FALLBACK_CONFIDENCE = 0.65
    private const val EMPTY_FALLBACK_CONFIDENCE = 0.25
    private const val EMPTY_FALLBACK_MESSAGE_VI =
        "Mình chưa nhận được phản hồi rõ ràng từ mô hình offline. Bạn thử chụp rõ hơn hoặc hỏi lại nhé."

    private val lenientJson =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    private val FENCE_REGEX =
        Regex("```(?:json)?\\s*([\\s\\S]*?)\\s*```", setOf(RegexOption.IGNORE_CASE))
    private val TRAILING_COMMA_REGEX = Regex(",\\s*([}\\]])")
    private val MISSING_TEXT_KEY_REGEX = Regex(""""lang"\s*:\s*"([^"]+)"\s*:\s*"""")

    fun buildAskPrompt(input: OnDeviceInferenceInput): String {
        val req = input.request
        val nativeIso = req.nativeLanguage.isoCode
        val targetIso = req.targetLanguage.isoCode
        val nativeName = languageDisplayName(req.nativeLanguage)
        val targetName = targetLanguageDisplayName(req.targetLanguage)
        val phoneticGuide = phoneticHintFor(req.targetLanguage)
        val brevityLine =
            if (req.batterySaver) {
                "BatterySaver is active: keep explanations concise (1-2 short sentences, max 1-2 card_candidates)."
            } else {
                "Keep explanations clear, natural, and learner-friendly for CEFR Level ${req.level.name}."
            }

        val lines = mutableListOf<String>()
        lines.add(
            "You are Wordway, an offline contextual bilingual language tutor for a $nativeName ($nativeIso) learner studying $targetName ($targetIso) at CEFR Level ${req.level.name}.",
        )
        lines.add(personaInstruction(req.persona))
        lines.add(brevityLine)
        lines.add(
            "Return ONLY a single valid JSON object with NO markdown fences and NO extra commentary.",
        )
        lines.add(
            """JSON schema: {"segments":[{"seq":0,"lang":"$nativeIso","text":"..."},{"seq":1,"lang":"$targetIso","text":"..."}],"follow_up_suggestion":"...","is_low_confidence":false,"confidence":0.9,"card_candidates":[{"term":"...","canonical_term":"...","part_of_speech":"noun|verb|adjective|adverb|phrase|interjection|preposition|conjunction|pronoun|numeral|other","sense":"...","phonetic":"$phoneticGuide","example":{"target":"...","native":"..."},"topic":"...","difficulty":"A1|A2|B1|B2|C1|C2","confidence":0.9}]}""",
        )
        lines.add(
            """Example output: {"segments":[{"seq":0,"lang":"$nativeIso","text":"Trong tiếng Anh, cốc sứ có quai gọi là 'mug' (còn 'cup' là cốc nói chung)."},{"seq":1,"lang":"$targetIso","text":"coffee mug — I drink hot tea from a ceramic mug every morning."}],"follow_up_suggestion":"Bạn có muốn học thêm từ về đồ uống không?","is_low_confidence":false,"confidence":0.92,"card_candidates":[{"term":"mug","canonical_term":"mug","part_of_speech":"noun","sense":"cốc sứ có quai","phonetic":"/mʌɡ/","example":{"target":"I drink coffee from a ceramic mug.","native":"Tôi uống cà phê bằng cốc sứ có quai."},"topic":"Đồ dùng","difficulty":"A1","confidence":0.92}]}""",
        )
        lines.add(
            "Rules: ANSWER the learner's question directly with real vocabulary right away (NEVER repeat the question or ask the user to confirm what they meant); put the $nativeName explanation in seq=0 and the key $targetName phrase + short example in seq=1; ALWAYS extract 1-3 card_candidates when the topic or object is identifiable (only set card_candidates=[] and is_low_confidence=true if the photo is completely unreadable); write sense and example.native in $nativeName; write term and example.target in $targetName; set canonical_term trimmed lowercase.",
        )

        val scenarioId = req.scenarioId?.trim()?.takeIf { it.isNotEmpty() }
        if (scenarioId != null) {
            val matchedScenario = findMatchingScenario(scenarioId)
            if (matchedScenario != null) {
                lines.add("Scenario ($scenarioId): ${matchedScenario.titleVi} — ${matchedScenario.objectiveVi}")
            } else {
                lines.add("Scenario: $scenarioId")
            }
        }

        val effectivePhotoUri = input.effectivePhotoUri?.trim()
        if (!effectivePhotoUri.isNullOrEmpty() &&
            !effectivePhotoUri.startsWith("demo://", ignoreCase = true) &&
            scenarioId == null
        ) {
            lines.add("Visual input: photo attached. Identify the primary object or text shown in the photo.")
        }

        val boundedHistory = input.followUpHistory.takeLast(MAX_FOLLOW_UP_HISTORY)
        if (boundedHistory.isNotEmpty()) {
            lines.add("Follow-up history (recent ${boundedHistory.size} turns):")
            boundedHistory.forEachIndexed { idx, turn ->
                val q = turn.questionText.trim().ifEmpty { "(audio)" }
                val a = turn.responseSummary.trim().take(200)
                lines.add("Turn ${idx + 1}: Q: $q | A: $a")
            }
        }

        val question =
            req.questionText?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (!req.audioUri.isNullOrBlank()) {
                    "(listen to the attached learner spoken audio question and answer it directly)"
                } else {
                    "(spoken audio question)"
                }
        lines.add("Learner question: $question")
        return lines.joinToString("\n")
    }

    private fun personaInstruction(persona: Persona): String =
        when (persona) {
            Persona.BUDDY ->
                "Persona (Buddy): speak warmly, encouragingly, and conversationally like a supportive bilingual friend."
            Persona.COACH ->
                "Persona (Coach): teach clearly and structurally, highlighting nuance, natural usage, and pronunciation tips."
            Persona.TRAVELER ->
                "Persona (Traveler): stay brief, practical, and action-oriented with phrases ready to use immediately in real life."
        }

    fun parseAskOutput(
        rawText: String,
        request: EngineAskRequest,
        modelVersion: String = DEFAULT_MODEL_VERSION,
    ): LiteRtParsedAsk {
        val normalizedModelVersion = modelVersion.trim().ifEmpty { DEFAULT_MODEL_VERSION }
        val rootObject =
            extractJsonObject(rawText)
                ?: return buildPlainTextFallback(rawText, request, normalizedModelVersion)

        val responseObj = (rootObject["response"] as? JsonObject) ?: rootObject
        val segments = parseSegments(responseObj, request)
        if (segments.isEmpty()) {
            return buildPlainTextFallback(rawText, request, normalizedModelVersion)
        }

        val explicitLowConf = responseObj["is_low_confidence"]?.asBooleanOrNull()
        val parsedConfidence = responseObj["confidence"]?.asDoubleOrNull()
        val confidence =
            (parsedConfidence ?: if (explicitLowConf == true) 0.35 else DEFAULT_CONFIDENCE)
                .coerceIn(0.0, 1.0)
        val isLowConfidence = explicitLowConf ?: (confidence < LOW_CONFIDENCE_THRESHOLD)
        val responseId =
            responseObj["response_id"]?.asNonBlankStringOrNull()
                ?: "litert-resp-${request.askId}"
        val followUpSuggestion = responseObj["follow_up_suggestion"]?.asNonBlankStringOrNull()

        val rawResponse =
            Response(
                responseId = responseId,
                askId = request.askId,
                nativeLanguage = request.nativeLanguage,
                targetLanguage = request.targetLanguage,
                processingMode = ProcessingMode.OFFLINE,
                confidence = confidence,
                isLowConfidence = isLowConfidence,
                modelVersion = normalizedModelVersion,
                segments = segments,
                followUpSuggestion = followUpSuggestion,
            )

        val validatedResponse =
            validateResponseThroughContract(rawResponse)
                ?: return buildPlainTextFallback(rawText, request, normalizedModelVersion)

        val candidates =
            if (validatedResponse.isLowConfidence) {
                emptyList()
            } else {
                val rawCandidates =
                    (rootObject["card_candidates"] as? JsonArray)
                        ?: (responseObj["card_candidates"] as? JsonArray)
                        ?: (rootObject["candidates"] as? JsonArray)
                parseCandidates(rawCandidates, request)
            }

        return LiteRtParsedAsk(
            response = validatedResponse,
            cardCandidates = candidates,
            usedPlainTextFallback = false,
        )
    }

    private fun extractJsonObject(rawText: String): JsonObject? {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return null

        val candidates = linkedSetOf<String>()
        FENCE_REGEX.findAll(trimmed).forEach { match ->
            val inner = match.groupValues[1].trim()
            if (inner.isNotEmpty()) {
                candidates.add(inner)
                extractBalancedObjects(inner).forEach { candidates.add(it) }
            }
        }
        if (trimmed.startsWith("{")) {
            candidates.add(trimmed)
        }
        extractBalancedObjects(trimmed).forEach { candidates.add(it) }

        var secondaryParsed: JsonObject? = null
        var fallbackParsed: JsonObject? = null
        for (candidate in candidates) {
            val repaired = repairSmallVlmJsonQuirks(candidate)
            val parsed =
                tryParseJsonObject(candidate)
                    ?: repaired
                        .takeIf { it != candidate }
                        ?.let(::tryParseJsonObject)
            if (parsed != null) {
                if (looksLikePrimaryAskEnvelope(parsed)) {
                    return parsed
                }
                if (secondaryParsed == null && looksLikeSecondaryAskObject(parsed)) {
                    secondaryParsed = parsed
                }
                if (fallbackParsed == null) {
                    fallbackParsed = parsed
                }
            }
        }
        return secondaryParsed ?: fallbackParsed
    }

    private fun repairSmallVlmJsonQuirks(candidate: String): String {
        val withTextKey = MISSING_TEXT_KEY_REGEX.replace(candidate, """"lang":"$1","text":"""")
        return TRAILING_COMMA_REGEX.replace(withTextKey, "$1")
    }

    private fun looksLikePrimaryAskEnvelope(obj: JsonObject): Boolean =
        "segments" in obj ||
            "response" in obj ||
            "card_candidates" in obj ||
            "candidates" in obj

    private fun looksLikeSecondaryAskObject(obj: JsonObject): Boolean =
        ("answer" in obj || "message" in obj) ||
            ("text" in obj && "seq" !in obj)

    private fun extractBalancedObjects(text: String): List<String> {
        val results = mutableListOf<String>()
        var searchIndex = 0
        while (searchIndex < text.length) {
            val start = text.indexOf('{', startIndex = searchIndex)
            if (start < 0) break
            var depth = 0
            var inString = false
            var escaped = false
            var endIndex = -1
            for (i in start until text.length) {
                val ch = text[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == '"') {
                        inString = false
                    }
                    continue
                }
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth += 1
                    '}' -> {
                        depth -= 1
                        if (depth == 0) {
                            endIndex = i
                            break
                        }
                    }
                }
            }
            if (endIndex > start) {
                results.add(text.substring(start, endIndex + 1))
                searchIndex = endIndex + 1
            } else {
                searchIndex = start + 1
            }
        }
        return results
    }

    private fun tryParseJsonObject(raw: String): JsonObject? =
        try {
            lenientJson.parseToJsonElement(raw) as? JsonObject
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun parseSegments(
        responseObj: JsonObject,
        request: EngineAskRequest,
    ): List<ResponseSegment> {
        val rawSegments = responseObj["segments"] as? JsonArray
        val built = mutableListOf<ResponseSegment>()
        if (rawSegments != null) {
            for (el in rawSegments) {
                val obj = el as? JsonObject ?: continue
                val text = obj["text"]?.asNonBlankStringOrNull() ?: continue
                val lang = parseLanguageCode(obj["lang"]?.asNonBlankStringOrNull(), text, request)
                built.add(
                    ResponseSegment(
                        seq = built.size,
                        lang = lang,
                        text = text,
                    ),
                )
            }
        }
        if (built.isNotEmpty()) {
            return built
        }
        val fallbackText =
            (responseObj["text"] ?: responseObj["answer"] ?: responseObj["message"])
                ?.asNonBlankStringOrNull()
        if (fallbackText != null) {
            return listOf(
                ResponseSegment(
                    seq = 0,
                    lang = detectFallbackLanguage(fallbackText, request),
                    text = fallbackText,
                ),
            )
        }
        return emptyList()
    }

    private fun parseCandidates(
        rawCandidates: JsonArray?,
        request: EngineAskRequest,
    ): List<CardCandidate> {
        if (rawCandidates == null || rawCandidates.isEmpty()) return emptyList()
        val defaultTopic = findMatchingScenario(request.scenarioId)?.topic ?: "General"
        val validated = mutableListOf<CardCandidate>()
        val seenKeys = mutableSetOf<String>()

        for (el in rawCandidates) {
            val item = el as? JsonObject ?: continue
            val term = item["term"]?.asNonBlankStringOrNull() ?: continue
            val sense = (item["sense"] ?: item["meaning"])?.asNonBlankStringOrNull() ?: continue

            val rawCanonical = item["canonical_term"]?.asNonBlankStringOrNull() ?: term
            val canonicalTerm =
                TermNormalizer
                    .normalizeCanonicalTerm(rawCanonical, request.targetLanguage)
                    .ifBlank { term.trim().lowercase() }
            val dedupeKey = "$canonicalTerm::${TermNormalizer.normalizeSense(sense)}"
            if (!seenKeys.add(dedupeKey)) continue

            val partOfSpeech = parsePartOfSpeech(item["part_of_speech"]?.asNonBlankStringOrNull())
            val phonetic =
                (item["phonetic"] ?: item["ipa"] ?: item["pronunciation"])
                    ?.asNonBlankStringOrNull()
                    ?: term
            val exampleObj = item["example"] as? JsonObject
            val exampleTarget = exampleObj?.get("target")?.asNonBlankStringOrNull() ?: term
            val exampleNative = exampleObj?.get("native")?.asNonBlankStringOrNull() ?: sense
            val topic = item["topic"]?.asNonBlankStringOrNull() ?: defaultTopic
            val difficulty = parseDifficulty(item["difficulty"]?.asNonBlankStringOrNull(), request.level)
            val confidence = item["confidence"]?.asDoubleOrNull()?.coerceIn(0.0, 1.0)

            val candidate =
                try {
                    CardCandidate(
                        term = term,
                        canonicalTerm = canonicalTerm,
                        partOfSpeech = partOfSpeech,
                        sense = sense,
                        phonetic = phonetic,
                        example = CardExample(target = exampleTarget, native = exampleNative),
                        topic = topic,
                        difficulty = difficulty,
                        targetLanguage = request.targetLanguage,
                        nativeLanguage = request.nativeLanguage,
                        confidence = confidence,
                    )
                } catch (_: IllegalArgumentException) {
                    continue
                }

            val roundTripped = validateCandidateThroughContract(candidate) ?: continue
            validated.add(roundTripped)
        }
        return validated
    }

    private fun buildPlainTextFallback(
        rawText: String,
        request: EngineAskRequest,
        modelVersion: String,
    ): LiteRtParsedAsk {
        val cleaned =
            rawText
                .replace("```json", "", ignoreCase = true)
                .replace("```", "")
                .trim()
        val isEmpty = cleaned.isEmpty()
        val segmentText = if (isEmpty) EMPTY_FALLBACK_MESSAGE_VI else cleaned
        val segmentLang =
            if (isEmpty) {
                request.nativeLanguage
            } else {
                detectFallbackLanguage(segmentText, request)
            }
        val fallbackResponse =
            Response(
                responseId = "litert-resp-${request.askId}",
                askId = request.askId,
                nativeLanguage = request.nativeLanguage,
                targetLanguage = request.targetLanguage,
                processingMode = ProcessingMode.OFFLINE,
                confidence = if (isEmpty) EMPTY_FALLBACK_CONFIDENCE else PLAIN_TEXT_FALLBACK_CONFIDENCE,
                isLowConfidence = isEmpty,
                modelVersion = modelVersion,
                segments = listOf(ResponseSegment(seq = 0, lang = segmentLang, text = segmentText)),
                followUpSuggestion = null,
            )
        val validated =
            requireNotNull(validateResponseThroughContract(fallbackResponse)) {
                "Fallback LiteRT Response failed canonical contract validation"
            }
        return LiteRtParsedAsk(
            response = validated,
            cardCandidates = emptyList(),
            usedPlainTextFallback = true,
        )
    }

    private fun parseLanguageCode(
        raw: String?,
        segmentText: String,
        request: EngineAskRequest,
    ): LanguageCode {
        val cleaned = raw?.trim()?.lowercase()?.replace('_', '-')
        if (!cleaned.isNullOrEmpty()) {
            val primarySubtag = cleaned.substringBefore('-')
            LanguageCode.entries.firstOrNull { it.isoCode == primarySubtag }?.let { return it }
            when (cleaned) {
                "vietnamese", "tiếng việt", "tieng viet" -> return LanguageCode.VI
                "english", "tiếng anh", "tieng anh" -> return LanguageCode.EN
                "japanese", "tiếng nhật", "tieng nhat" -> return LanguageCode.JA
                "korean", "tiếng hàn", "tieng han" -> return LanguageCode.KO
                "chinese", "mandarin", "tiếng trung", "tieng trung" -> return LanguageCode.ZH
                "french", "français", "tiếng pháp", "tieng phap" -> return LanguageCode.FR
            }
        }
        return detectFallbackLanguage(segmentText, request)
    }

    private fun detectFallbackLanguage(
        text: String,
        request: EngineAskRequest,
    ): LanguageCode {
        if (containsVietnameseDiacritic(text)) {
            return request.nativeLanguage
        }
        return when (request.targetLanguage) {
            TargetLanguage.JA ->
                if (text.any { ch -> ch in '\u3040'..'\u30FF' || ch in '\u4E00'..'\u9FFF' }) {
                    LanguageCode.JA
                } else {
                    request.nativeLanguage
                }
            TargetLanguage.KO ->
                if (text.any { ch -> ch in '\uAC00'..'\uD7AF' || ch in '\u1100'..'\u11FF' }) {
                    LanguageCode.KO
                } else {
                    request.nativeLanguage
                }
            TargetLanguage.ZH ->
                if (text.any { ch -> ch in '\u4E00'..'\u9FFF' }) {
                    LanguageCode.ZH
                } else {
                    request.nativeLanguage
                }
            TargetLanguage.EN, TargetLanguage.FR -> request.nativeLanguage
        }
    }

    private fun containsVietnameseDiacritic(text: String): Boolean = text.any { ch -> ch in VIETNAMESE_MARKER_CHARS }

    private fun parsePartOfSpeech(raw: String?): PartOfSpeech {
        val normalized = raw?.trim()?.lowercase()?.trimEnd('.') ?: return PartOfSpeech.OTHER
        return when (normalized) {
            "noun", "n" -> PartOfSpeech.NOUN
            "verb", "v" -> PartOfSpeech.VERB
            "adjective", "adj" -> PartOfSpeech.ADJECTIVE
            "adverb", "adv" -> PartOfSpeech.ADVERB
            "phrase", "idiom", "expression", "collocation", "phrasal verb" -> PartOfSpeech.PHRASE
            "interjection", "interj", "exclamation" -> PartOfSpeech.INTERJECTION
            "preposition", "prep" -> PartOfSpeech.PREPOSITION
            "conjunction", "conj" -> PartOfSpeech.CONJUNCTION
            "pronoun", "pron" -> PartOfSpeech.PRONOUN
            "numeral", "num", "number" -> PartOfSpeech.NUMERAL
            "other" -> PartOfSpeech.OTHER
            else -> PartOfSpeech.OTHER
        }
    }

    private fun parseDifficulty(
        raw: String?,
        fallbackLevel: Level,
    ): Difficulty {
        val normalized = raw?.trim()?.uppercase()
        if (!normalized.isNullOrEmpty()) {
            Difficulty.entries.firstOrNull { it.name == normalized }?.let { return it }
        }
        return when (fallbackLevel) {
            Level.A1 -> Difficulty.A1
            Level.A2 -> Difficulty.A2
            Level.B1 -> Difficulty.B1
            Level.B2 -> Difficulty.B2
            Level.C1 -> Difficulty.C1
        }
    }

    private fun validateResponseThroughContract(response: Response): Response? =
        try {
            val encoded = ContractCodec.encodeResponse(response)
            ContractCodec.decodeResponse(encoded)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SerializationException) {
            null
        }

    private fun validateCandidateThroughContract(candidate: CardCandidate): CardCandidate? =
        try {
            val encoded = ContractCodec.encodeCardCandidate(candidate)
            ContractCodec.decodeCardCandidate(encoded)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SerializationException) {
            null
        }

    private fun findMatchingScenario(scenarioId: String?) =
        scenarioId
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { normalized ->
                CuratedScenarioCatalog.scenarios.firstOrNull { scenario ->
                    scenario.code.equals(normalized, ignoreCase = true) ||
                        normalized.contains(scenario.code, ignoreCase = true)
                }
            }

    private fun languageDisplayName(language: LanguageCode): String =
        when (language) {
            LanguageCode.VI -> "Vietnamese"
            LanguageCode.EN -> "English"
            LanguageCode.JA -> "Japanese"
            LanguageCode.KO -> "Korean"
            LanguageCode.ZH -> "Chinese"
            LanguageCode.FR -> "French"
        }

    private fun targetLanguageDisplayName(language: TargetLanguage): String = languageDisplayName(language.languageCode)

    private fun phoneticHintFor(language: TargetLanguage): String =
        when (language) {
            TargetLanguage.EN, TargetLanguage.FR -> "IPA"
            TargetLanguage.JA -> "romaji or hiragana"
            TargetLanguage.KO -> "romanization"
            TargetLanguage.ZH -> "pinyin"
        }

    private fun JsonElement.asNonBlankStringOrNull(): String? {
        if (this is JsonNull) return null
        val primitive = this as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        val trimmed = primitive.content.trim()
        if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) return null
        return trimmed
    }

    private fun JsonElement.asDoubleOrNull(): Double? {
        if (this is JsonNull) return null
        val primitive = this as? JsonPrimitive ?: return null
        val parsed = primitive.doubleOrNull ?: primitive.content.trim().toDoubleOrNull() ?: return null
        return parsed.takeIf { it.isFinite() }
    }

    private fun JsonElement.asBooleanOrNull(): Boolean? {
        if (this is JsonNull) return null
        val primitive = this as? JsonPrimitive ?: return null
        primitive.booleanOrNull?.let { return it }
        return when (primitive.content.trim().lowercase()) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    private val VIETNAMESE_MARKER_CHARS: Set<Char> =
        "ăĂâÂđĐêÊôÔơƠưƯáàảãạấầẩẫậắằẳẵặéèẻẽẹếềểễệíìỉĩịóòỏõọốồổỗộớờởỡợúùủũụứừửữựýỳỷỹỵ".toSet()
}
