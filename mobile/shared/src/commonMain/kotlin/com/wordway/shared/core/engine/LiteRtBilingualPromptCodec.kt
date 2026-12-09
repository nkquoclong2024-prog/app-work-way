package com.wordway.shared.core.engine

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.Level
import com.wordway.shared.core.Persona
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.ProficiencyScale
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.cards.TermNormalizer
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
 * Pure-Kotlin bilingual prompt builder and contract-validated parser shared identically across
 * Android and iOS via [LiteRtOnDeviceInferencePort].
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

    fun buildStreamingAskPrompt(input: OnDeviceInferenceInput): String {
        val req = input.request
        val nativeIso = req.nativeLanguage.isoCode
        val targetIso = req.targetLanguage.isoCode
        val nativeTag = nativeIso.uppercase()
        val targetTag = targetIso.uppercase()
        val nativeName = languageDisplayName(req.nativeLanguage)
        val targetName = targetLanguageDisplayName(req.targetLanguage)
        val phoneticGuide = phoneticHintFor(req.targetLanguage)
        val levelPhrase = ProficiencyScale.promptLevelPhrase(req.targetLanguage, req.level)
        val brevityLine =
            if (req.batterySaver) {
                "BatterySaver: 1 short sentence per line, max 1 card."
            } else {
                "Be concise and match $levelPhrase."
            }

        val lines = mutableListOf<String>()
        lines.add(
            "You are Wordway, an offline $nativeName ($nativeIso) tutor teaching $targetName ($targetIso) at $levelPhrase.",
        )
        lines.add(personaInstruction(req.persona))
        lines.add(brevityLine)
        lines.add("Reply ONLY with these tagged lines (no markdown, no JSON, no extra lines):")
        lines.add("OBJ: <$targetIso term> | <$nativeIso meaning> | <$phoneticGuide>")
        lines.add("$nativeTag: <1-2 concise $nativeIso sentences>")
        lines.add("$targetTag: <$targetIso phrase — 1 short example>")
        lines.add(
            "CARD: <noun|verb|adjective|adverb|phrase|other> | <$nativeIso topic> | <CEFR A1|A2|B1|B2|C1|C2> | <$targetIso example> | <$nativeIso translation>",
        )
        lines.add("Example:")
        lines.addAll(fewShotExampleLines(req.targetLanguage, nativeTag))
        lines.add(
            "Rules: Identify the main object/text directly. Never repeat the question. Emit CEFR A1..C2 in CARD. If unreadable, output LOW_CONFIDENCE: true and $nativeTag: <short apology> without OBJ/CARD. For multi-item photos, you may add CARD2: <term> | <sense> | <phonetic> | <pos> | <topic> | <CEFR> | <$targetIso example> | <$nativeIso translation>.",
        )

        val effectivePhotoUri = input.effectivePhotoUri?.trim()
        if (!effectivePhotoUri.isNullOrEmpty() &&
            !effectivePhotoUri.startsWith("demo://", ignoreCase = true)
        ) {
            lines.add("Photo attached: identify the main object or text in the photo.")
        }

        val boundedHistory = input.followUpHistory.takeLast(MAX_FOLLOW_UP_HISTORY)
        if (boundedHistory.isNotEmpty()) {
            lines.add("Recent history (${boundedHistory.size} turns):")
            boundedHistory.forEachIndexed { idx, turn ->
                val q = turn.questionText.trim().ifEmpty { "(audio)" }
                val a = turn.responseSummary.trim().take(160)
                lines.add("T${idx + 1}: Q: $q | A: $a")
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

    fun createStreamParser(
        request: EngineAskRequest,
        modelVersion: String = DEFAULT_MODEL_VERSION,
    ): LiteRtIncrementalStreamParser =
        LiteRtIncrementalStreamParser(
            request = request,
            modelVersion = modelVersion.trim().ifEmpty { DEFAULT_MODEL_VERSION },
        )

    private fun fewShotExampleLines(
        targetLanguage: TargetLanguage,
        nativeTag: String,
    ): List<String> =
        when (targetLanguage) {
            TargetLanguage.EN ->
                listOf(
                    "OBJ: mug | cốc sứ có quai | /mʌɡ/",
                    "$nativeTag: Trong tiếng Anh, cốc sứ có quai gọi là 'mug' (còn 'cup' là cốc nói chung).",
                    "EN: coffee mug — I drink hot tea from a ceramic mug every morning.",
                    "CARD: noun | Đồ dùng | A1 | I drink coffee from a ceramic mug. | Tôi uống cà phê bằng cốc sứ có quai.",
                )
            TargetLanguage.JA ->
                listOf(
                    "OBJ: マグカップ | cốc sứ có quai | まぐかっぷ / magukappu",
                    "$nativeTag: Trong tiếng Nhật, cốc sứ có quai gọi là 'マグカップ' (まぐかっぷ / magukappu).",
                    "JA: マグカップ — 毎朝マグカップで温かいお茶を飲みます。",
                    "CARD: noun | Đồ dùng | A1 | 毎朝マグカップで温かいお茶を飲みます。 | Mỗi sáng tôi uống trà nóng bằng cốc sứ có quai.",
                )
            TargetLanguage.KO ->
                listOf(
                    "OBJ: 머그컵 | cốc sứ có quai | meo-geu-keop",
                    "$nativeTag: Trong tiếng Hàn, cốc sứ có quai gọi là '머그컵' (meo-geu-keop).",
                    "KO: 머그컵 — 매일 아침 머그컵에 따뜻한 커피를 마셔요.",
                    "CARD: noun | Đồ dùng | A1 | 매일 아침 머그컵에 따뜻한 커피를 마셔요. | Mỗi sáng tôi uống cà phê ấm bằng cốc sứ có quai.",
                )
            TargetLanguage.FR ->
                listOf(
                    "OBJ: tasse | tách sứ có quai | /tas/",
                    "$nativeTag: Trong tiếng Pháp, tách sứ có quai gọi là 'tasse' (giống cái: une tasse).",
                    "FR: une tasse — Je bois du café chaud dans une tasse chaque matin.",
                    "CARD: noun | Đồ dùng | A1 | Je bois du café chaud dans une tasse chaque matin. | Mỗi sáng tôi uống cà phê nóng bằng tách sứ.",
                )
            TargetLanguage.ZH ->
                listOf(
                    "OBJ: 马克杯 | cốc sứ có quai | mǎkèbēi",
                    "$nativeTag: Trong tiếng Trung, cốc sứ có quai gọi là '马克杯' (mǎkèbēi).",
                    "ZH: 马克杯 — 我每天早上用马克杯喝热茶。",
                    "CARD: noun | Đồ dùng | A1 | 我每天早上用马克杯喝热茶。 | Mỗi sáng tôi uống trà nóng bằng cốc sứ có quai.",
                )
        }

    private fun personaInstruction(persona: Persona): String =
        when (persona) {
            Persona.BUDDY -> "Persona (Buddy): warm, encouraging, conversational."
            Persona.COACH -> "Persona (Coach): clear, structured, highlight nuance and pronunciation."
            Persona.TRAVELER -> "Persona (Traveler): brief, practical, ready-to-use phrases."
        }

    fun parseAskOutput(
        rawText: String,
        request: EngineAskRequest,
        modelVersion: String = DEFAULT_MODEL_VERSION,
    ): LiteRtParsedAsk {
        val normalizedModelVersion = modelVersion.trim().ifEmpty { DEFAULT_MODEL_VERSION }
        val rootObject = extractJsonObject(rawText)
        if (rootObject == null) {
            val taggedParsed = tryParseTaggedStreamingOutput(rawText, request, normalizedModelVersion)
            if (taggedParsed != null) {
                return taggedParsed
            }
            return buildPlainTextFallback(rawText, request, normalizedModelVersion)
        }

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

        val validatedResponse =
            try {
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
            } catch (_: IllegalArgumentException) {
                return buildPlainTextFallback(rawText, request, normalizedModelVersion)
            }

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
        val defaultTopic = "General"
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

            validated.add(candidate)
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
        return LiteRtParsedAsk(
            response = fallbackResponse,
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
    ): LanguageCode =
        when (request.targetLanguage) {
            TargetLanguage.JA ->
                when {
                    containsVietnameseDiacritic(text) -> request.nativeLanguage
                    text.any { ch -> ch in '\u3040'..'\u30FF' || ch in '\u4E00'..'\u9FFF' } -> LanguageCode.JA
                    else -> request.nativeLanguage
                }
            TargetLanguage.KO ->
                when {
                    containsVietnameseDiacritic(text) -> request.nativeLanguage
                    text.any { ch -> ch in '\uAC00'..'\uD7AF' || ch in '\u1100'..'\u11FF' } -> LanguageCode.KO
                    else -> request.nativeLanguage
                }
            TargetLanguage.ZH ->
                when {
                    containsVietnameseDiacritic(text) -> request.nativeLanguage
                    text.any { ch -> ch in '\u4E00'..'\u9FFF' } -> LanguageCode.ZH
                    else -> request.nativeLanguage
                }
            TargetLanguage.EN ->
                when {
                    containsVietnameseDiacritic(text) -> request.nativeLanguage
                    text.any { ch -> ch in 'A'..'Z' || ch in 'a'..'z' } -> LanguageCode.EN
                    else -> request.nativeLanguage
                }
            TargetLanguage.FR -> detectFrenchOrNativeLanguage(text, request.nativeLanguage)
        }

    private fun detectFrenchOrNativeLanguage(
        text: String,
        nativeLanguage: LanguageCode,
    ): LanguageCode {
        if (containsVietnameseExclusiveChar(text)) {
            return nativeLanguage
        }
        if (containsFrenchExclusiveChar(text)) {
            return LanguageCode.FR
        }
        val words = tokenizeLatinWords(text)
        var viHits = 0
        var frHits = 0
        for (word in words) {
            if (word in VIETNAMESE_SHARED_WORDS) {
                viHits += 1
            }
            if (word in FRENCH_MARKER_WORDS ||
                FRENCH_ELISION_PREFIXES.any { prefix -> word.startsWith(prefix) && word.length > prefix.length }
            ) {
                frHits += 1
            }
        }
        return when {
            viHits > frHits -> nativeLanguage
            frHits > 0 || text.any { ch -> ch.isLetter() } -> LanguageCode.FR
            else -> nativeLanguage
        }
    }

    private fun tokenizeLatinWords(text: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        for (ch in text.lowercase()) {
            if (ch.isLetter() || ch == '\'' || ch == '’') {
                current.append(if (ch == '’') '\'' else ch)
            } else if (current.isNotEmpty()) {
                result.add(current.toString().trim('\''))
                current.clear()
            }
        }
        if (current.isNotEmpty()) {
            result.add(current.toString().trim('\''))
        }
        return result.filter { it.isNotEmpty() }
    }

    private fun containsVietnameseDiacritic(text: String): Boolean = text.any { ch -> ch in VIETNAMESE_MARKER_CHARS }

    private fun containsVietnameseExclusiveChar(text: String): Boolean =
        text.any { ch -> ch in VIETNAMESE_EXCLUSIVE_CHARS }

    private fun containsFrenchExclusiveChar(text: String): Boolean = text.any { ch -> ch in FRENCH_EXCLUSIVE_CHARS }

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
        if (!raw.isNullOrBlank()) {
            ProficiencyScale.normalizeDifficultyToken(raw)?.let { return it }
        }
        return when (fallbackLevel) {
            Level.A1 -> Difficulty.A1
            Level.A2 -> Difficulty.A2
            Level.B1 -> Difficulty.B1
            Level.B2 -> Difficulty.B2
            Level.C1 -> Difficulty.C1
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
            TargetLanguage.EN, TargetLanguage.FR -> "/IPA/"
            TargetLanguage.JA -> "hiragana / romaji"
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

    private fun tryParseTaggedStreamingOutput(
        rawText: String,
        request: EngineAskRequest,
        modelVersion: String,
    ): LiteRtParsedAsk? {
        if (!looksLikeTaggedStreamingText(rawText)) return null
        val parser = createStreamParser(request = request, modelVersion = modelVersion)
        val events = mutableListOf<EngineAskEvent>()
        events.addAll(parser.pushChunk(rawText))
        events.addAll(parser.finish())
        val completed = events.filterIsInstance<EngineAskEvent.ResponseCompleted>().lastOrNull() ?: return null
        val candidates =
            events
                .filterIsInstance<EngineAskEvent.CardCandidatesReady>()
                .lastOrNull()
                ?.candidates
                .orEmpty()
        return LiteRtParsedAsk(
            response = completed.response,
            cardCandidates = candidates,
            usedPlainTextFallback = false,
        )
    }

    internal fun looksLikeTaggedStreamingText(rawText: String): Boolean =
        rawText.lineSequence().any { rawLine ->
            val cleaned = stripLeadingLineDecoration(rawLine)
            val colonIdx = cleaned.indexOf(':')
            if (colonIdx !in 1..18) return@any false
            val tag = cleaned.substring(0, colonIdx).trim().uppercase()
            tag in KNOWN_STREAM_TAGS
        }

    internal fun stripLeadingLineDecoration(line: String): String {
        var s = line.trimStart()
        while (s.startsWith("*") || s.startsWith("-") || s.startsWith("•")) {
            s = s.drop(1).trimStart()
        }
        return s
    }

    internal fun buildTaggedCardCandidate(
        term: String,
        sense: String,
        phonetic: String?,
        partOfSpeechRaw: String?,
        topicRaw: String?,
        difficultyRaw: String?,
        exampleTargetRaw: String?,
        exampleNativeRaw: String?,
        request: EngineAskRequest,
        confidence: Double,
    ): CardCandidate? {
        val cleanTerm = term.trim().trim('"', '\'', '*')
        val cleanSense = sense.trim().trim('"', '\'', '*')
        if (cleanTerm.isEmpty() || cleanSense.isEmpty()) return null
        val cleanPhonetic = phonetic?.trim()?.trim('"', '\'', '*')?.takeIf { it.isNotEmpty() } ?: cleanTerm
        val cleanExampleTarget = exampleTargetRaw?.trim()?.takeIf { it.isNotEmpty() } ?: cleanTerm
        val cleanExampleNative = exampleNativeRaw?.trim()?.takeIf { it.isNotEmpty() } ?: cleanSense
        val cleanTopic = topicRaw?.trim()?.takeIf { it.isNotEmpty() } ?: "Đời sống"
        val canonical =
            TermNormalizer
                .normalizeCanonicalTerm(cleanTerm, request.targetLanguage)
                .ifBlank { cleanTerm.lowercase() }
        return try {
            CardCandidate(
                term = cleanTerm,
                canonicalTerm = canonical,
                partOfSpeech = parsePartOfSpeech(partOfSpeechRaw),
                sense = cleanSense,
                phonetic = cleanPhonetic,
                example = CardExample(target = cleanExampleTarget, native = cleanExampleNative),
                topic = cleanTopic,
                difficulty = parseDifficulty(difficultyRaw, request.level),
                targetLanguage = request.targetLanguage,
                nativeLanguage = request.nativeLanguage,
                confidence = confidence.coerceIn(0.0, 1.0),
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    internal fun fallbackPlainAsk(
        rawText: String,
        request: EngineAskRequest,
        modelVersion: String,
    ): LiteRtParsedAsk = buildPlainTextFallback(rawText, request, modelVersion)

    internal fun detectStreamLanguage(
        text: String,
        request: EngineAskRequest,
    ): LanguageCode = detectFallbackLanguage(text, request)

    private val KNOWN_STREAM_TAGS: Set<String> =
        setOf(
            "OBJ",
            "OBJECT",
            "TERM",
            "VI",
            "EN",
            "JA",
            "KO",
            "ZH",
            "FR",
            "NATIVE",
            "TARGET",
            "CARD",
            "CARD1",
            "CARD2",
            "CARD3",
            "NEXT",
            "FOLLOW_UP",
            "FOLLOWUP",
            "LOW_CONFIDENCE",
            "LOWCONFIDENCE",
            "CONFIDENCE",
        )

    private val VIETNAMESE_MARKER_CHARS: Set<Char> =
        "ăĂâÂđĐêÊôÔơƠưƯáàảãạấầẩẫậắằẳẵặéèẻẽẹếềểễệíìỉĩịóòỏõọốồổỗộớờởỡợúùủũụứừửữựýỳỷỹỵ".toSet()

    private val VIETNAMESE_EXCLUSIVE_CHARS: Set<Char> =
        (
            "ăĂđĐơƠưƯáÁíÍóÓúÚýÝìÌòÒỳỲ" +
                "ảẢẻẺỉỈỏỎủỦỷỶãÃẽẼĩĨõÕũŨỹỸạẠẹẸịỊọỌụỤỵỴ" +
                "ấẤầẦẩẨẫẪậẬắẮằẰẳẲẵẴặẶếẾềỀểỂễỄệỆốỐồỒổỔỗỖộỘớỚờỜởỞỡỠợỢứỨừỪửỬữỮựỰ"
        ).toSet()

    private val FRENCH_EXCLUSIVE_CHARS: Set<Char> =
        "çÇœŒæÆëËïÏüÜÿŸîÎûÛ".toSet()

    private val VIETNAMESE_SHARED_WORDS: Set<String> =
        setOf(
            "trà",
            "cà",
            "phê",
            "nhà",
            "và",
            "là",
            "bà",
            "mà",
            "về",
            "cô",
            "tô",
            "dù",
            "gà",
            "chè",
            "hè",
        )

    private val FRENCH_MARKER_WORDS: Set<String> =
        setOf(
            "le",
            "la",
            "les",
            "un",
            "une",
            "des",
            "du",
            "de",
            "je",
            "tu",
            "il",
            "elle",
            "nous",
            "vous",
            "ils",
            "elles",
            "est",
            "sont",
            "dans",
            "avec",
            "pour",
            "sur",
            "c'est",
            "s'il",
            "bonjour",
            "merci",
            "très",
            "voici",
            "voilà",
            "mais",
            "chaque",
            "cette",
            "mon",
            "ma",
            "mes",
            "votre",
            "notre",
        )

    private val FRENCH_ELISION_PREFIXES: List<String> =
        listOf("l'", "d'", "c'", "j'", "n'", "s'", "qu'", "m'", "t'")
}

/**
 * Pure-Kotlin incremental streaming parser shared by Android & iOS LiteRT-LM adapters (ADR-0001).
 *
 * Emits:
 * 1. [EngineAskEvent.ObjectDetected] the moment `OBJ: term | sense | phonetic` completes,
 * 2. Real-time [EngineAskEvent.TextDelta] on every token chunk of explanation lines (`VI:` / `EN:` ...),
 * 3. Finalized [EngineAskEvent.Segment] on each completed explanation line (so TTS starts immediately),
 * 4. Immediate [EngineAskEvent.CardCandidatesReady] as soon as the primary `CARD:` line completes,
 * 5. Contract-validated [EngineAskEvent.ResponseCompleted] (and updated [EngineAskEvent.CardCandidatesReady]
 *    only when candidates changed or were synthesized) on [finish].
 *
 * Automatically falls back to legacy JSON (`{...}`) or plain text if the model ignores line tags.
 */
class LiteRtIncrementalStreamParser internal constructor(
    private val request: EngineAskRequest,
    private val modelVersion: String,
) {
    private enum class StreamFormat {
        UNKNOWN,
        TAGGED,
        JSON,
    }

    private enum class MetaTag {
        OBJ,
        CARD,
        NEXT,
        LOW_CONFIDENCE,
        CONFIDENCE,
    }

    private sealed interface LineState {
        data object Undecided : LineState

        data class StreamingSegment(
            val seq: Int,
            val lang: LanguageCode,
            val content: StringBuilder = StringBuilder(),
            var leadingSpaceTrimmed: Boolean = false,
        ) : LineState

        data class BufferingMeta(
            val tag: MetaTag,
            val content: StringBuilder = StringBuilder(),
        ) : LineState
    }

    private data class DetectedObjectState(
        val term: String,
        val senseVi: String,
        val phonetic: String?,
    )

    private val responseId: String = "litert-resp-${request.askId}"
    private val rawAll = StringBuilder()
    private val pendingLine = StringBuilder()
    private var streamFormat: StreamFormat = StreamFormat.UNKNOWN
    private var lineState: LineState = LineState.Undecided
    private var nextSeq: Int = 0
    private var detectedObject: DetectedObjectState? = null
    private val finalizedSegments = mutableListOf<ResponseSegment>()
    private val parsedCandidates = mutableListOf<CardCandidate>()
    private var lastEmittedCandidates: List<CardCandidate>? = null
    private var followUpSuggestion: String? = null
    private var explicitLowConfidence: Boolean? = null
    private var parsedConfidence: Double? = null
    private var finished: Boolean = false

    fun pushChunk(chunk: String): List<EngineAskEvent> {
        if (finished || chunk.isEmpty()) return emptyList()
        rawAll.append(chunk)

        if (streamFormat == StreamFormat.JSON) {
            return emptyList()
        }

        val events = mutableListOf<EngineAskEvent>()
        var idx = 0
        while (idx < chunk.length) {
            val ch = chunk[idx]
            if (ch == '\r') {
                idx++
                continue
            }

            if (streamFormat == StreamFormat.UNKNOWN) {
                if (ch.isWhitespace()) {
                    idx++
                    continue
                }
                if (ch == '{' || ch == '`') {
                    streamFormat = StreamFormat.JSON
                    return events
                }
                streamFormat = StreamFormat.TAGGED
            }

            if (ch == '\n') {
                finalizeCurrentLine(events, emitCardImmediately = true)
                idx++
                continue
            }

            // Fast-path: when already streaming a segment line, grab the entire contiguous run until newline
            val activeStreaming = lineState as? LineState.StreamingSegment
            if (activeStreaming != null) {
                val nlIdx = chunk.indexOf('\n', startIndex = idx)
                val endIdx = if (nlIdx == -1) chunk.length else nlIdx
                val slice = chunk.substring(idx, endIdx).replace("\r", "")
                emitSegmentSlice(activeStreaming, slice, events)
                idx = endIdx
                continue
            }

            val activeMeta = lineState as? LineState.BufferingMeta
            if (activeMeta != null) {
                val nlIdx = chunk.indexOf('\n', startIndex = idx)
                val endIdx = if (nlIdx == -1) chunk.length else nlIdx
                activeMeta.content.append(chunk.substring(idx, endIdx).replace("\r", ""))
                idx = endIdx
                continue
            }

            // Undecided line prefix: accumulate until ':' or threshold
            pendingLine.append(ch)
            val current = pendingLine.toString()
            val cleaned = LiteRtBilingualPromptCodec.stripLeadingLineDecoration(current)
            val colonIdx = cleaned.indexOf(':')
            if (colonIdx in 1..18) {
                val rawTag =
                    cleaned
                        .substring(0, colonIdx)
                        .trim()
                        .trim('*')
                        .uppercase()
                val afterColon = cleaned.substring(colonIdx + 1)
                val matched = resolveTag(rawTag)
                if (matched != null) {
                    pendingLine.clear()
                    lineState = matched
                    if (matched is LineState.StreamingSegment && afterColon.isNotEmpty()) {
                        emitSegmentSlice(matched, afterColon, events)
                    } else if (matched is LineState.BufferingMeta && afterColon.isNotEmpty()) {
                        matched.content.append(afterColon)
                    }
                } else {
                    // Unrecognized prefix before ':' -> treat line as live plain-text segment
                    promoteUndecidedToPlainText(events)
                }
            } else if (cleaned.length >= 20) {
                promoteUndecidedToPlainText(events)
            }
            idx++
        }
        return events
    }

    fun finish(): List<EngineAskEvent> {
        if (finished) return emptyList()
        finished = true
        val events = mutableListOf<EngineAskEvent>()

        if (streamFormat == StreamFormat.JSON) {
            val parsed =
                LiteRtBilingualPromptCodec.parseAskOutput(
                    rawText = rawAll.toString(),
                    request = request,
                    modelVersion = modelVersion,
                )
            for (seg in parsed.response.segments) {
                events.add(EngineAskEvent.Segment(request.askId, parsed.response.responseId, seg))
            }
            events.add(EngineAskEvent.ResponseCompleted(parsed.response))
            events.add(
                EngineAskEvent.CardCandidatesReady(
                    askId = request.askId,
                    responseId = parsed.response.responseId,
                    candidates = parsed.cardCandidates,
                ),
            )
            return events
        }

        // Flush any remaining partial line at EOF
        if (pendingLine.isNotEmpty() || lineState !is LineState.Undecided) {
            finalizeCurrentLine(events, emitCardImmediately = false)
        }

        if (finalizedSegments.isEmpty()) {
            val fallback =
                LiteRtBilingualPromptCodec.fallbackPlainAsk(
                    rawText = rawAll.toString(),
                    request = request,
                    modelVersion = modelVersion,
                )
            for (seg in fallback.response.segments) {
                events.add(EngineAskEvent.Segment(request.askId, fallback.response.responseId, seg))
            }
            events.add(EngineAskEvent.ResponseCompleted(fallback.response))
            events.add(
                EngineAskEvent.CardCandidatesReady(
                    askId = request.askId,
                    responseId = fallback.response.responseId,
                    candidates = fallback.cardCandidates,
                ),
            )
            return events
        }

        val confidence =
            (parsedConfidence ?: if (explicitLowConfidence == true) 0.35 else 0.88).coerceIn(0.0, 1.0)
        val isLowConfidence = explicitLowConfidence ?: (confidence < 0.6)

        val validatedResponse =
            try {
                Response(
                    responseId = responseId,
                    askId = request.askId,
                    nativeLanguage = request.nativeLanguage,
                    targetLanguage = request.targetLanguage,
                    processingMode = ProcessingMode.OFFLINE,
                    confidence = confidence,
                    isLowConfidence = isLowConfidence,
                    modelVersion = modelVersion,
                    segments = finalizedSegments.toList(),
                    followUpSuggestion = followUpSuggestion,
                )
            } catch (_: IllegalArgumentException) {
                LiteRtBilingualPromptCodec
                    .fallbackPlainAsk(rawAll.toString(), request, modelVersion)
                    .response
            }

        val finalCandidates =
            if (validatedResponse.isLowConfidence) {
                emptyList()
            } else {
                val collected = parsedCandidates.toMutableList()
                if (collected.isEmpty()) {
                    val obj = detectedObject
                    if (obj != null) {
                        val targetSegText =
                            finalizedSegments
                                .firstOrNull { it.lang == request.targetLanguage.languageCode }
                                ?.text
                        val nativeSegText =
                            finalizedSegments
                                .firstOrNull { it.lang == request.nativeLanguage }
                                ?.text
                        LiteRtBilingualPromptCodec
                            .buildTaggedCardCandidate(
                                term = obj.term,
                                sense = obj.senseVi,
                                phonetic = obj.phonetic,
                                partOfSpeechRaw = "noun",
                                topicRaw = "Đời sống",
                                difficultyRaw = null,
                                exampleTargetRaw = targetSegText ?: obj.term,
                                exampleNativeRaw = nativeSegText ?: obj.senseVi,
                                request = request,
                                confidence = confidence,
                            )?.let { collected.add(it) }
                    }
                }
                dedupeCandidates(collected)
            }

        events.add(EngineAskEvent.ResponseCompleted(validatedResponse))
        if (finalCandidates != lastEmittedCandidates) {
            lastEmittedCandidates = finalCandidates
            events.add(
                EngineAskEvent.CardCandidatesReady(
                    askId = request.askId,
                    responseId = validatedResponse.responseId,
                    candidates = finalCandidates,
                ),
            )
        }
        return events
    }

    private fun resolveTag(rawTag: String): LineState? =
        when (rawTag) {
            "OBJ", "OBJECT", "TERM" -> LineState.BufferingMeta(MetaTag.OBJ)
            "CARD", "CARD1", "CARD2", "CARD3" -> LineState.BufferingMeta(MetaTag.CARD)
            "NEXT", "FOLLOW_UP", "FOLLOWUP" -> LineState.BufferingMeta(MetaTag.NEXT)
            "LOW_CONFIDENCE", "LOWCONFIDENCE" -> LineState.BufferingMeta(MetaTag.LOW_CONFIDENCE)
            "CONFIDENCE" -> LineState.BufferingMeta(MetaTag.CONFIDENCE)
            "NATIVE" -> LineState.StreamingSegment(seq = nextSeq, lang = request.nativeLanguage)
            "TARGET" -> LineState.StreamingSegment(seq = nextSeq, lang = request.targetLanguage.languageCode)
            else -> {
                val lang = LanguageCode.entries.firstOrNull { it.isoCode.equals(rawTag, ignoreCase = true) }
                if (lang != null) {
                    LineState.StreamingSegment(seq = nextSeq, lang = lang)
                } else {
                    null
                }
            }
        }

    private fun promoteUndecidedToPlainText(events: MutableList<EngineAskEvent>) {
        val text = pendingLine.toString()
        pendingLine.clear()
        val lang = LiteRtBilingualPromptCodec.detectStreamLanguage(text, request)
        val streaming = LineState.StreamingSegment(seq = nextSeq, lang = lang, leadingSpaceTrimmed = true)
        lineState = streaming
        if (text.isNotEmpty()) {
            streaming.content.append(text)
            events.add(
                EngineAskEvent.TextDelta(
                    askId = request.askId,
                    responseId = responseId,
                    seq = streaming.seq,
                    lang = streaming.lang,
                    delta = text,
                ),
            )
        }
    }

    private fun emitSegmentSlice(
        mode: LineState.StreamingSegment,
        rawSlice: String,
        events: MutableList<EngineAskEvent>,
    ) {
        var slice = rawSlice
        if (!mode.leadingSpaceTrimmed) {
            val trimmedStart = slice.trimStart(' ', '\t', '*')
            if (trimmedStart.isEmpty()) return
            mode.leadingSpaceTrimmed = true
            slice = trimmedStart
        }
        if (slice.isEmpty()) return
        mode.content.append(slice)
        events.add(
            EngineAskEvent.TextDelta(
                askId = request.askId,
                responseId = responseId,
                seq = mode.seq,
                lang = mode.lang,
                delta = slice,
            ),
        )
    }

    private fun finalizeCurrentLine(
        events: MutableList<EngineAskEvent>,
        emitCardImmediately: Boolean,
    ) {
        when (val mode = lineState) {
            is LineState.Undecided -> {
                val leftover = pendingLine.toString().trim()
                pendingLine.clear()
                if (leftover.isNotEmpty()) {
                    val cleaned = LiteRtBilingualPromptCodec.stripLeadingLineDecoration(leftover)
                    val colonIdx = cleaned.indexOf(':')
                    if (colonIdx in 1..18) {
                        val rawTag =
                            cleaned
                                .substring(0, colonIdx)
                                .trim()
                                .trim('*')
                                .uppercase()
                        val value = cleaned.substring(colonIdx + 1).trim()
                        val resolved = resolveTag(rawTag)
                        when (resolved) {
                            is LineState.BufferingMeta ->
                                handleMetaLine(resolved.tag, value, events, emitCardImmediately)
                            is LineState.StreamingSegment -> {
                                if (value.isNotEmpty()) {
                                    events.add(
                                        EngineAskEvent.TextDelta(
                                            askId = request.askId,
                                            responseId = responseId,
                                            seq = resolved.seq,
                                            lang = resolved.lang,
                                            delta = value,
                                        ),
                                    )
                                    val seg = ResponseSegment(seq = resolved.seq, lang = resolved.lang, text = value)
                                    finalizedSegments.add(seg)
                                    events.add(EngineAskEvent.Segment(request.askId, responseId, seg))
                                    nextSeq += 1
                                }
                            }
                            else -> emitPlainTextLine(leftover, events)
                        }
                    } else {
                        emitPlainTextLine(leftover, events)
                    }
                }
            }
            is LineState.StreamingSegment -> {
                val finalText = mode.content.toString().trim()
                if (finalText.isNotEmpty()) {
                    val seg = ResponseSegment(seq = mode.seq, lang = mode.lang, text = finalText)
                    finalizedSegments.add(seg)
                    events.add(EngineAskEvent.Segment(request.askId, responseId, seg))
                    nextSeq += 1
                }
            }
            is LineState.BufferingMeta -> {
                handleMetaLine(mode.tag, mode.content.toString().trim(), events, emitCardImmediately)
            }
        }
        pendingLine.clear()
        lineState = LineState.Undecided
    }

    private fun emitPlainTextLine(
        text: String,
        events: MutableList<EngineAskEvent>,
    ) {
        val lang = LiteRtBilingualPromptCodec.detectStreamLanguage(text, request)
        val seq = nextSeq
        events.add(EngineAskEvent.TextDelta(request.askId, responseId, seq, lang, text))
        val seg = ResponseSegment(seq = seq, lang = lang, text = text)
        finalizedSegments.add(seg)
        events.add(EngineAskEvent.Segment(request.askId, responseId, seg))
        nextSeq += 1
    }

    private fun handleMetaLine(
        tag: MetaTag,
        rawValue: String,
        events: MutableList<EngineAskEvent>,
        emitCardImmediately: Boolean,
    ) {
        val value = rawValue.trim()
        if (value.isEmpty()) return
        when (tag) {
            MetaTag.OBJ -> {
                val parts = value.split('|').map { it.trim().trim('*') }
                val term = parts.getOrNull(0).orEmpty()
                if (term.isEmpty() ||
                    term.equals("none", ignoreCase = true) ||
                    term.equals("unknown", ignoreCase = true) ||
                    term.equals("n/a", ignoreCase = true)
                ) {
                    return
                }
                val sense = parts.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: term
                val phonetic = parts.getOrNull(2)?.takeIf { it.isNotEmpty() }
                detectedObject = DetectedObjectState(term = term, senseVi = sense, phonetic = phonetic)
                events.add(
                    EngineAskEvent.ObjectDetected(
                        askId = request.askId,
                        responseId = responseId,
                        term = term,
                        senseVi = sense,
                        phonetic = phonetic,
                    ),
                )
            }
            MetaTag.CARD -> {
                val parts = value.split('|').map { it.trim().trim('*') }
                val confidence = (parsedConfidence ?: 0.90).coerceIn(0.0, 1.0)
                val obj = detectedObject
                val candidate =
                    if (parts.size >= 8) {
                        // Full 8-field CARD2: term | sense | phonetic | pos | topic | difficulty | exTarget | exNative
                        LiteRtBilingualPromptCodec.buildTaggedCardCandidate(
                            term = parts[0],
                            sense = parts[1],
                            phonetic = parts[2],
                            partOfSpeechRaw = parts[3],
                            topicRaw = parts[4],
                            difficultyRaw = parts[5],
                            exampleTargetRaw = parts[6],
                            exampleNativeRaw = parts[7],
                            request = request,
                            confidence = confidence,
                        )
                    } else if (parts.size >= 3 && obj != null) {
                        // Compact 5-field CARD reusing OBJ: pos | topic | difficulty | exTarget | exNative
                        LiteRtBilingualPromptCodec.buildTaggedCardCandidate(
                            term = obj.term,
                            sense = obj.senseVi,
                            phonetic = obj.phonetic,
                            partOfSpeechRaw = parts.getOrNull(0),
                            topicRaw = parts.getOrNull(1),
                            difficultyRaw = parts.getOrNull(2),
                            exampleTargetRaw = parts.getOrNull(3),
                            exampleNativeRaw = parts.getOrNull(4),
                            request = request,
                            confidence = confidence,
                        )
                    } else if (parts.size >= 2) {
                        LiteRtBilingualPromptCodec.buildTaggedCardCandidate(
                            term = parts[0],
                            sense = parts[1],
                            phonetic = parts.getOrNull(2),
                            partOfSpeechRaw = parts.getOrNull(3),
                            topicRaw = parts.getOrNull(4),
                            difficultyRaw = parts.getOrNull(5),
                            exampleTargetRaw = parts.getOrNull(6),
                            exampleNativeRaw = parts.getOrNull(7),
                            request = request,
                            confidence = confidence,
                        )
                    } else {
                        null
                    }
                if (candidate != null) {
                    parsedCandidates.add(candidate)
                    val isLowConf =
                        explicitLowConfidence ?: ((parsedConfidence ?: 0.88) < 0.6)
                    if (emitCardImmediately && lastEmittedCandidates == null && !isLowConf) {
                        val deduped = dedupeCandidates(parsedCandidates)
                        if (deduped.isNotEmpty()) {
                            lastEmittedCandidates = deduped
                            events.add(
                                EngineAskEvent.CardCandidatesReady(
                                    askId = request.askId,
                                    responseId = responseId,
                                    candidates = deduped,
                                ),
                            )
                        }
                    }
                }
            }
            MetaTag.NEXT -> {
                followUpSuggestion = value.trim('"', '\'')
            }
            MetaTag.LOW_CONFIDENCE -> {
                explicitLowConfidence = value.equals("true", ignoreCase = true) || value.startsWith("yes", true)
            }
            MetaTag.CONFIDENCE -> {
                parsedConfidence = value.toDoubleOrNull()?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
            }
        }
    }

    private fun dedupeCandidates(items: List<CardCandidate>): List<CardCandidate> =
        items.distinctBy { "${it.canonicalTerm}::${it.sense.lowercase()}" }
}
