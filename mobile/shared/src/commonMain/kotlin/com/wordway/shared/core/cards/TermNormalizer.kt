package com.wordway.shared.core.cards

import com.wordway.shared.core.TargetLanguage

internal object TermNormalizer {
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val LEADING_ENGLISH_ARTICLE_REGEX = Regex("""^(?:a|an|the)\s+(.+)$""")
    private val LEADING_FRENCH_ARTICLE_REGEX = Regex("""^(?:(?:le|la|les|un|une|des)\s+|l['’]\s*)(.+)$""")

    /**
     * Normalizes a Term / canonical_term per EC-11:
     * trim, lowercase, collapse internal whitespace, and strip leading articles ONLY for
     * languages with articles (EN: a/an/the; FR: le/la/les/l'/un/une/des) when followed by
     * non-empty content. JA/KO/ZH terms are never article-stripped.
     */
    fun normalizeCanonicalTerm(
        raw: String,
        targetLanguage: TargetLanguage,
    ): String {
        val collapsed = raw.trim().lowercase().replace(WHITESPACE_REGEX, " ")
        if (collapsed.isEmpty()) return ""
        val regex =
            when (targetLanguage) {
                TargetLanguage.EN -> LEADING_ENGLISH_ARTICLE_REGEX
                TargetLanguage.FR -> LEADING_FRENCH_ARTICLE_REGEX
                TargetLanguage.JA, TargetLanguage.KO, TargetLanguage.ZH -> null
            } ?: return collapsed
        val match = regex.matchEntire(collapsed)
        return match
            ?.groupValues
            ?.get(1)
            ?.trim()
            ?.takeIf { it.isNotEmpty() } ?: collapsed
    }

    fun normalizeSense(raw: String): String = raw.trim().lowercase().replace(WHITESPACE_REGEX, " ")
}
