package com.wordway.shared.core

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.ResponseSegment

/**
 * Shared cross-platform UI text formatters and deduplicators used identically across Android
 * Compose and iOS SwiftUI (`ADR-0001`).
 */
object WordwayUiTextFormatters {
    private data class TokenSpan(
        val normalized: String,
        val start: Int,
        val end: Int,
    )

    private val EXAMPLE_INTRODUCERS: List<List<String>> =
        listOf(
            listOf("ví", "dụ"),
            listOf("vi", "du"),
            listOf("example"),
        )
    private val EMPTY_WRAPPERS_REGEX = Regex("""\(\s*\)|\[\s*]|"\s*"|“\s*”|'\s*'""")
    private val TRAILING_EXAMPLE_INTRO_REGEX =
        Regex("""(?:^|\s|[—–\-·,;])(?:Ví dụ|Vi du|Example)\s*:?\s*$""", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val SPACE_BEFORE_PUNCT_REGEX = Regex("""\s+([.,;:!?])""")
    private val STRAY_MID_SEP_REGEX = Regex("""([.!?])\s*[:;—–\-·]+\s*""")
    private val TRAILING_SEP_REGEX = Regex("""[\s:;\-–—·,/]+$""")
    private val LEADING_SEP_REGEX = Regex("""^[\s:;\-–—·,/]+""")

    private const val MIN_EXAMPLE_ALNUM_CHARS = 4
    private const val MAX_ECHO_REMAINDER_CHARS = 12
    private const val DEFAULT_VERIFY_STATUS_VI = "Đang xác minh tính toàn vẹn tệp..."

    /**
     * Extracts a single uppercase alphanumeric monogram initial, skipping leading punctuation and
     * whitespace, falling back to `"W"` when no letter or digit is present.
     */
    fun monogramInitialFor(label: String): String {
        val trimmed = label.trim()
        if (trimmed.isEmpty()) return "W"
        val first = trimmed.firstOrNull { it.isLetterOrDigit() } ?: return "W"
        return first.uppercase()
    }

    /**
     * Formats the canonical Vietnamese download telemetry tail for a transferring `ModelPack`.
     * Prefers non-blank [statusDetailVi] (e.g. multi-file staged verification), otherwise formats
     * live speed/ETA or `"Đang kết nối..."`.
     */
    fun formatPackDownloadStatusVi(
        statusDetailVi: String?,
        speedBytesPerSec: Long,
        etaSeconds: Long?,
    ): String {
        val detail = statusDetailVi?.trim()?.takeIf { it.isNotEmpty() }
        if (detail != null) return detail
        val speedLabel = WordwayDisplayLabels.formatTransferSpeedVi(speedBytesPerSec)
        if (speedBytesPerSec <= 0L) return speedLabel
        val etaLabel = WordwayDisplayLabels.formatEtaVi(etaSeconds)
        return if (etaLabel.isNotEmpty()) "$speedLabel · còn $etaLabel" else speedLabel
    }

    /**
     * Formats the canonical Vietnamese verification status line for a `ModelPack`.
     */
    fun formatPackVerifyStatusVi(statusDetailVi: String?): String =
        statusDetailVi?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_VERIFY_STATUS_VI

    /**
     * Deduplicates Ask result explanation notes against the already-rendered [candidate] card:
     * 1. Strips inline example target/native substrings (case- and punctuation-normalized) along
     *    with any preceding `"Ví dụ:"` / `"Ví dụ "` / `"Example:"` introducer.
     * 2. Removes dangling or standalone `"Ví dụ:"` / `"Ví dụ"` introducers.
     * 3. Suppresses pure echoes of `candidate.term` / `candidate.sense` while preserving genuine
     *    explanatory notes.
     */
    fun buildDedupedAskNote(
        segments: List<ResponseSegment>,
        candidate: CardCandidate?,
    ): String? {
        val combined =
            segments
                .map { it.text.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(" ")
                .trim()
        if (combined.isEmpty()) return null

        var cleaned = combined
        if (candidate != null) {
            val exampleSnippets =
                listOf(candidate.example.target.trim(), candidate.example.native.trim())
                    .filter { snippet -> snippet.count { it.isLetterOrDigit() } >= MIN_EXAMPLE_ALNUM_CHARS }
                    .sortedByDescending { it.length }

            for (snippet in exampleSnippets) {
                cleaned = stripNormalizedPhrase(cleaned, snippet, consumePrecedingIntroducer = true)
            }
        }

        cleaned = cleanupDecorators(cleaned)
        if (cleaned.isEmpty()) return null
        if (candidate == null) return cleaned

        if (isPureTermOrSenseEcho(cleaned, candidate)) {
            return null
        }

        return cleaned
    }

    private fun tokenizeWithSpans(text: String): List<TokenSpan> {
        val tokens = mutableListOf<TokenSpan>()
        var i = 0
        val n = text.length
        while (i < n) {
            while (i < n && !text[i].isLetterOrDigit()) i++
            if (i >= n) break
            val start = i
            while (i < n && text[i].isLetterOrDigit()) i++
            tokens.add(
                TokenSpan(
                    normalized = text.substring(start, i).lowercase(),
                    start = start,
                    end = i,
                ),
            )
        }
        return tokens
    }

    private fun stripNormalizedPhrase(
        source: String,
        phrase: String,
        consumePrecedingIntroducer: Boolean,
    ): String {
        val targetTokens = tokenizeWithSpans(phrase).map { it.normalized }
        if (targetTokens.isEmpty()) return source

        val sourceTokens = tokenizeWithSpans(source)
        if (sourceTokens.size < targetTokens.size) return source

        val rangesToRemove = mutableListOf<IntRange>()
        var idx = 0
        val lastStart = sourceTokens.size - targetTokens.size
        while (idx <= lastStart) {
            var matched = true
            for (offset in targetTokens.indices) {
                if (sourceTokens[idx + offset].normalized != targetTokens[offset]) {
                    matched = false
                    break
                }
            }
            if (matched) {
                var spanStartToken = idx
                if (consumePrecedingIntroducer) {
                    val introLength = matchPrecedingIntroducerLength(sourceTokens, spanStartToken)
                    if (introLength > 0) {
                        spanStartToken -= introLength
                    }
                }
                val startChar = sourceTokens[spanStartToken].start
                var endChar = sourceTokens[idx + targetTokens.size - 1].end
                while (endChar < source.length && source[endChar] in ".!?") {
                    endChar++
                }
                rangesToRemove.add(startChar until endChar)
                idx += targetTokens.size
            } else {
                idx++
            }
        }

        if (rangesToRemove.isEmpty()) return source

        val sb = StringBuilder(source.length)
        var cursor = 0
        for (range in rangesToRemove) {
            if (range.first > cursor) {
                sb.append(source, cursor, range.first)
            }
            sb.append(' ')
            cursor = maxOf(cursor, range.last + 1)
        }
        if (cursor < source.length) {
            sb.append(source, cursor, source.length)
        }
        return sb.toString()
    }

    private fun matchPrecedingIntroducerLength(
        tokens: List<TokenSpan>,
        beforeIndex: Int,
    ): Int {
        for (intro in EXAMPLE_INTRODUCERS) {
            val len = intro.size
            if (beforeIndex >= len) {
                var allMatch = true
                for (offset in 0 until len) {
                    if (tokens[beforeIndex - len + offset].normalized != intro[offset]) {
                        allMatch = false
                        break
                    }
                }
                if (allMatch) return len
            }
        }
        return 0
    }

    private fun cleanupDecorators(raw: String): String {
        var cleaned = raw
        var previous: String
        do {
            previous = cleaned
            cleaned = EMPTY_WRAPPERS_REGEX.replace(cleaned, " ")
            cleaned = MULTI_SPACE_REGEX.replace(cleaned, " ").trim()
            cleaned = TRAILING_EXAMPLE_INTRO_REGEX.replace(cleaned, "").trim()
            cleaned = STRAY_MID_SEP_REGEX.replace(cleaned, "$1 ").trim()
            cleaned = TRAILING_SEP_REGEX.replace(cleaned, "").trim()
            cleaned = LEADING_SEP_REGEX.replace(cleaned, "").trim()
        } while (cleaned != previous)

        cleaned = SPACE_BEFORE_PUNCT_REGEX.replace(cleaned, "$1")
        cleaned = MULTI_SPACE_REGEX.replace(cleaned, " ").trim()
        cleaned = LEADING_SEP_REGEX.replace(cleaned, "").trim()
        cleaned = TRAILING_SEP_REGEX.replace(cleaned, "").trim()
        return cleaned
    }

    private fun isPureTermOrSenseEcho(
        cleaned: String,
        candidate: CardCandidate,
    ): Boolean {
        val cleanedTokens = tokenizeWithSpans(cleaned).map { it.normalized }
        if (cleanedTokens.isEmpty()) return true
        val termTokens = tokenizeWithSpans(candidate.term).map { it.normalized }
        val senseTokens = tokenizeWithSpans(candidate.sense).map { it.normalized }
        if (cleanedTokens == termTokens ||
            cleanedTokens == senseTokens ||
            cleanedTokens == termTokens + senseTokens ||
            cleanedTokens == senseTokens + termTokens
        ) {
            return true
        }

        var remainder = cleaned
        val knownSnippets =
            listOf(candidate.term.trim(), candidate.sense.trim())
                .filter { it.isNotEmpty() }
                .sortedByDescending { it.length }
        for (known in knownSnippets) {
            remainder = stripNormalizedPhrase(remainder, known, consumePrecedingIntroducer = false)
        }
        val meaningfulChars = remainder.count { it.isLetterOrDigit() }
        return meaningfulChars <= MAX_ECHO_REMAINDER_CHARS
    }
}
