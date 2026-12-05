package com.wordway.shared.contracts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class ContractCodecTest {
    @Test
    fun roundTripsPrd75PronunciationAssessmentWithOmissionAndSubstitution() {
        val prdPayload =
            """
            {
              "overall": 78,
              "band": "CLOSE",
              "confidence": 0.7,
              "model_version": "pam-0.1",
              "words": [
                {
                  "text": "cup",
                  "score": 82,
                  "phonemes": [
                    { "expected": "k", "heard": "k", "score": 95 },
                    { "expected": "ʌ", "heard": "ɑ", "score": 60, "error": "substitution" },
                    { "expected": "p", "heard": null, "score": 0, "error": "omission" }
                  ]
                }
              ]
            }
            """.trimIndent()

        val assessment = ContractCodec.decodePronunciationAssessment(prdPayload)
        assertEquals(Band.CLOSE, assessment.band)
        assertEquals("pam-0.1", assessment.modelVersion)
        assertEquals(
            PhonemeErrorType.OMISSION,
            assessment.words
                .single()
                .phonemes[2]
                .error,
        )
        assertEquals(
            null,
            assessment.words
                .single()
                .phonemes[2]
                .heard,
        )

        val encoded = ContractCodec.encodePronunciationAssessment(assessment)
        assertEquals(assessment, ContractCodec.decodePronunciationAssessment(encoded))
    }

    @Test
    fun rejectsExplicitNullPhonemeErrorField() {
        val invalidPayload =
            """
            {
              "overall": 90,
              "band": "GOOD",
              "confidence": 0.9,
              "model_version": "pam-0.1",
              "words": [
                {
                  "text": "cup",
                  "score": 90,
                  "phonemes": [
                    { "expected": "k", "heard": "k", "score": 90, "error": null }
                  ]
                }
              ]
            }
            """.trimIndent()

        assertFails {
            ContractCodec.decodePronunciationAssessment(invalidPayload)
        }
    }

    @Test
    fun exposesCanonicalGlossaryEnums() {
        assertEquals(listOf(ProcessingMode.OFFLINE, ProcessingMode.CLOUD), ProcessingMode.entries)
        assertEquals(listOf(DeviceTier.A, DeviceTier.B, DeviceTier.C), DeviceTier.entries)
        assertEquals(listOf(Level.A1, Level.A2, Level.B1, Level.B2, Level.C1), Level.entries)
        assertEquals(
            listOf(Difficulty.A1, Difficulty.A2, Difficulty.B1, Difficulty.B2, Difficulty.C1, Difficulty.C2),
            Difficulty.entries,
        )
        assertEquals(listOf(Mastery.NEW, Mastery.LEARNING, Mastery.MASTERED), Mastery.entries)
        assertEquals(listOf(Band.GOOD, Band.CLOSE, Band.NEEDS_PRACTICE), Band.entries)
        assertEquals(
            listOf(RecallSource.REVIEW, RecallSource.MINIGAME, RecallSource.PRONUNCIATION),
            RecallSource.entries,
        )
    }
}
