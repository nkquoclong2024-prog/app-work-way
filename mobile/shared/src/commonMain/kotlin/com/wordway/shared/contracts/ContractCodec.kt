package com.wordway.shared.contracts

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Strict codec façade for canonical cross-stack Wordway contracts (ADR-0005).
 * Rejects unknown fields, missing required fields, non-object JSON, and invalid domain invariants.
 */
object ContractCodec {
    private val json =
        Json {
            ignoreUnknownKeys = false
            isLenient = false
            coerceInputValues = false
            encodeDefaults = false
            explicitNulls = true
        }

    fun decodeResponse(rawJson: String): Response {
        val obj = parseRootObject(rawJson, "Response")
        return json.decodeFromJsonElement(obj)
    }

    fun encodeResponse(response: Response): String = json.encodeToString(response)

    fun decodeCardCandidate(rawJson: String): CardCandidate {
        val obj = parseRootObject(rawJson, "CardCandidate")
        return json.decodeFromJsonElement(obj)
    }

    fun encodeCardCandidate(candidate: CardCandidate): String = json.encodeToString(candidate)

    fun decodePronunciationAssessment(rawJson: String): PronunciationAssessment {
        val obj = parseRootObject(rawJson, "PronunciationAssessment")
        val wordsElement = obj["words"]
        if (wordsElement is JsonArray) {
            for (wordEl in wordsElement) {
                val phonemesEl = (wordEl as? JsonObject)?.get("phonemes")
                if (phonemesEl is JsonArray) {
                    for (phonemeEl in phonemesEl) {
                        val phonemeObj = phonemeEl as? JsonObject
                        if (phonemeObj != null && phonemeObj["error"] is JsonNull) {
                            throw IllegalArgumentException(
                                "PhonemeAssessment.error must be omitted when absent, never null",
                            )
                        }
                    }
                }
            }
        }
        return json.decodeFromJsonElement(obj)
    }

    fun encodePronunciationAssessment(assessment: PronunciationAssessment): String = json.encodeToString(assessment)

    private fun parseRootObject(
        rawJson: String,
        contractName: String,
    ): JsonObject {
        val element = json.parseToJsonElement(rawJson)
        if (element !is JsonObject) {
            throw IllegalArgumentException("$contractName JSON root must be an object")
        }
        return element
    }
}
