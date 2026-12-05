package com.wordway.shared.contracts

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Canonical domain enumerations strictly matching GLOSSARY.md and contracts/schemas.
 */

@Serializable
enum class LanguageCode(
    val isoCode: String,
) {
    @SerialName("vi")
    VI("vi"),

    @SerialName("en")
    EN("en"),

    @SerialName("ja")
    JA("ja"),

    @SerialName("ko")
    KO("ko"),

    @SerialName("zh")
    ZH("zh"),

    @SerialName("fr")
    FR("fr"),
    ;

    companion object {
        fun fromIsoCode(isoCode: String): LanguageCode =
            entries.firstOrNull { it.isoCode == isoCode }
                ?: throw IllegalArgumentException("Unsupported language code: $isoCode")
    }
}

@Serializable
enum class TargetLanguageCode(
    val languageCode: LanguageCode,
) {
    @SerialName("en")
    EN(LanguageCode.EN),

    @SerialName("ja")
    JA(LanguageCode.JA),

    @SerialName("ko")
    KO(LanguageCode.KO),

    @SerialName("zh")
    ZH(LanguageCode.ZH),

    @SerialName("fr")
    FR(LanguageCode.FR),
    ;

    val isoCode: String
        get() = languageCode.isoCode

    companion object {
        fun fromIsoCode(isoCode: String): TargetLanguageCode =
            entries.firstOrNull { it.isoCode == isoCode }
                ?: throw IllegalArgumentException("Unsupported target language: $isoCode")
    }
}

@Serializable
enum class ProcessingMode {
    @SerialName("OFFLINE")
    OFFLINE,

    @SerialName("CLOUD")
    CLOUD,
}

@Serializable
enum class DeviceTier {
    @SerialName("A")
    A,

    @SerialName("B")
    B,

    @SerialName("C")
    C,
}

@Serializable
enum class Level {
    @SerialName("A1")
    A1,

    @SerialName("A2")
    A2,

    @SerialName("B1")
    B1,

    @SerialName("B2")
    B2,

    @SerialName("C1")
    C1,
}

@Serializable
enum class Difficulty {
    @SerialName("A1")
    A1,

    @SerialName("A2")
    A2,

    @SerialName("B1")
    B1,

    @SerialName("B2")
    B2,

    @SerialName("C1")
    C1,

    @SerialName("C2")
    C2,
}

@Serializable
enum class Mastery {
    @SerialName("NEW")
    NEW,

    @SerialName("LEARNING")
    LEARNING,

    @SerialName("MASTERED")
    MASTERED,
}

@Serializable
enum class RecallSource {
    @SerialName("REVIEW")
    REVIEW,

    @SerialName("MINIGAME")
    MINIGAME,

    @SerialName("PRONUNCIATION")
    PRONUNCIATION,
}

@Serializable
enum class Band {
    @SerialName("GOOD")
    GOOD,

    @SerialName("CLOSE")
    CLOSE,

    @SerialName("NEEDS_PRACTICE")
    NEEDS_PRACTICE,
}

@Serializable
enum class PartOfSpeech {
    @SerialName("noun")
    NOUN,

    @SerialName("verb")
    VERB,

    @SerialName("adjective")
    ADJECTIVE,

    @SerialName("adverb")
    ADVERB,

    @SerialName("phrase")
    PHRASE,

    @SerialName("interjection")
    INTERJECTION,

    @SerialName("preposition")
    PREPOSITION,

    @SerialName("conjunction")
    CONJUNCTION,

    @SerialName("pronoun")
    PRONOUN,

    @SerialName("numeral")
    NUMERAL,

    @SerialName("other")
    OTHER,
}

@Serializable
enum class PhonemeErrorType {
    @SerialName("omission")
    OMISSION,

    @SerialName("substitution")
    SUBSTITUTION,

    @SerialName("insertion")
    INSERTION,
}

@Serializable
enum class ModelPackTier {
    @SerialName("CORE_OFFLINE")
    CORE_OFFLINE,

    @SerialName("TARGET_LANGUAGE")
    TARGET_LANGUAGE,

    @SerialName("PRONUNCIATION_PAM")
    PRONUNCIATION_PAM,
}

@Serializable
enum class CardOrigin {
    @SerialName("AI")
    AI,

    @SerialName("MANUAL")
    MANUAL,

    @SerialName("MOMENT")
    MOMENT,
}
