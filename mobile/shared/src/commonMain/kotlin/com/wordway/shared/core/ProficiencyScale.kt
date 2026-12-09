package com.wordway.shared.core

import com.wordway.shared.contracts.Difficulty

/**
 * Projects canonical cross-stack [Level] (`A1`..`C1`) and [Difficulty] (`A1`..`C2`) onto each
 * target language's native proficiency scale (**CEFR**, **JLPT**, **TOPIK**, **HSK**) while
 * keeping SQLDelight, PostgreSQL, and OpenAPI v1 schemas strictly aligned on the 13 canonical
 * enums (`ADR-0014`).
 */
object ProficiencyScale {
    fun levelScaleName(targetLanguage: TargetLanguage): String =
        when (targetLanguage) {
            TargetLanguage.EN, TargetLanguage.FR -> "CEFR"
            TargetLanguage.JA -> "JLPT"
            TargetLanguage.KO -> "TOPIK"
            TargetLanguage.ZH -> "HSK"
        }

    fun levelCode(
        targetLanguage: TargetLanguage,
        level: Level,
    ): String =
        when (targetLanguage) {
            TargetLanguage.EN, TargetLanguage.FR -> level.name
            TargetLanguage.JA ->
                when (level) {
                    Level.A1 -> "N5"
                    Level.A2 -> "N4"
                    Level.B1 -> "N3"
                    Level.B2 -> "N2"
                    Level.C1 -> "N1"
                }
            TargetLanguage.KO ->
                when (level) {
                    Level.A1 -> "TOPIK 1"
                    Level.A2 -> "TOPIK 2"
                    Level.B1 -> "TOPIK 3"
                    Level.B2 -> "TOPIK 4"
                    Level.C1 -> "TOPIK 5–6"
                }
            TargetLanguage.ZH ->
                when (level) {
                    Level.A1 -> "HSK 1"
                    Level.A2 -> "HSK 2"
                    Level.B1 -> "HSK 3"
                    Level.B2 -> "HSK 4"
                    Level.C1 -> "HSK 5"
                }
        }

    fun difficultyCode(
        targetLanguage: TargetLanguage,
        difficulty: Difficulty,
    ): String =
        when (targetLanguage) {
            TargetLanguage.EN, TargetLanguage.FR -> difficulty.name
            TargetLanguage.JA ->
                when (difficulty) {
                    Difficulty.A1 -> "N5"
                    Difficulty.A2 -> "N4"
                    Difficulty.B1 -> "N3"
                    Difficulty.B2 -> "N2"
                    Difficulty.C1 -> "N1"
                    Difficulty.C2 -> "N1+"
                }
            TargetLanguage.KO ->
                when (difficulty) {
                    Difficulty.A1 -> "TOPIK 1"
                    Difficulty.A2 -> "TOPIK 2"
                    Difficulty.B1 -> "TOPIK 3"
                    Difficulty.B2 -> "TOPIK 4"
                    Difficulty.C1 -> "TOPIK 5"
                    Difficulty.C2 -> "TOPIK 6"
                }
            TargetLanguage.ZH ->
                when (difficulty) {
                    Difficulty.A1 -> "HSK 1"
                    Difficulty.A2 -> "HSK 2"
                    Difficulty.B1 -> "HSK 3"
                    Difficulty.B2 -> "HSK 4"
                    Difficulty.C1 -> "HSK 5"
                    Difficulty.C2 -> "HSK 6"
                }
        }

    fun levelDescriptionVi(
        targetLanguage: TargetLanguage,
        level: Level,
    ): String {
        val tierLabel =
            when (level) {
                Level.A1 -> "Mới bắt đầu"
                Level.A2 -> "Sơ cấp"
                Level.B1 -> "Trung cấp"
                Level.B2 -> "Trung cao cấp"
                Level.C1 -> "Thành thạo"
            }
        return when (targetLanguage) {
            TargetLanguage.EN,
            TargetLanguage.JA,
            TargetLanguage.KO,
            TargetLanguage.FR,
            TargetLanguage.ZH,
            -> tierLabel
        }
    }

    fun trackBadge(
        targetLanguage: TargetLanguage,
        level: Level,
    ): String = "${targetLanguage.name} · ${levelCode(targetLanguage, level)}"

    fun promptLevelPhrase(
        targetLanguage: TargetLanguage,
        level: Level,
    ): String =
        when (targetLanguage) {
            TargetLanguage.EN, TargetLanguage.FR -> "CEFR ${level.name}"
            TargetLanguage.JA -> "JLPT ${levelCode(targetLanguage, level)} (CEFR ${level.name} equivalent)"
            TargetLanguage.KO, TargetLanguage.ZH ->
                "${levelCode(targetLanguage, level)} (CEFR ${level.name} equivalent)"
        }

    /**
     * Parses canonical CEFR (`A1`..`C2`) and native proficiency tokens (`N5`..`N1+`, `JLPT N5`,
     * `TOPIK 1`..`TOPIK 6`, `TOPIK 5-6`, `HSK 1`..`HSK 6`) into canonical [Difficulty].
     */
    fun normalizeDifficultyToken(raw: String): Difficulty? {
        val stripped =
            raw
                .trim()
                .uppercase()
                .replace(TOKEN_SEP_REGEX, "")
        if (stripped.isEmpty()) return null

        return when (stripped) {
            "A1", "CEFRA1", "N5", "JLPTN5", "TOPIK1", "HSK1" -> Difficulty.A1
            "A2", "CEFRA2", "N4", "JLPTN4", "TOPIK2", "HSK2" -> Difficulty.A2
            "B1", "CEFRB1", "N3", "JLPTN3", "TOPIK3", "HSK3" -> Difficulty.B1
            "B2", "CEFRB2", "N2", "JLPTN2", "TOPIK4", "HSK4" -> Difficulty.B2
            "C1", "CEFRC1", "N1", "JLPTN1", "TOPIK5", "TOPIK56", "HSK5" -> Difficulty.C1
            "C2", "CEFRC2", "N1+", "JLPTN1+", "N1PLUS", "JLPTN1PLUS", "TOPIK6", "HSK6" -> Difficulty.C2
            else -> null
        }
    }

    private val TOKEN_SEP_REGEX = Regex("[\\s_\\-–—]+")
}
