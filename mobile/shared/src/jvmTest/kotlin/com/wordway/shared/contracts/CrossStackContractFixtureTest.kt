package com.wordway.shared.contracts

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class CrossStackContractFixtureTest {
    private fun locateContractsRoot(): Path {
        var current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize()
        while (true) {
            val candidate = current.resolve("contracts")
            if (candidate.resolve("schemas").exists() && candidate.resolve("fixtures").exists()) {
                return candidate
            }
            current = current.parent
                ?: error("Could not locate Wordway contracts directory from ${System.getProperty("user.dir")}")
        }
    }

    private fun fixtureFiles(
        contract: String,
        bucket: String,
    ): List<Path> {
        val dir = locateContractsRoot().resolve("fixtures").resolve(contract).resolve(bucket)
        assertTrue(Files.isDirectory(dir), "Expected fixture directory to exist: $dir")
        return Files.list(dir).use { stream ->
            stream
                .filter { it.isRegularFile() && it.name.endsWith(".json") }
                .sorted()
                .toList()
        }
    }

    @Test
    fun acceptsAndRoundTripsAllValidResponseFixtures() {
        val fixtures = fixtureFiles("response", "valid")
        assertTrue(fixtures.isNotEmpty(), "Expected at least one valid Response fixture")

        for (file in fixtures) {
            val rawJson = file.readText()
            val decoded = ContractCodec.decodeResponse(rawJson)
            val reEncoded = ContractCodec.encodeResponse(decoded)
            val roundTripped = ContractCodec.decodeResponse(reEncoded)

            assertEquals(decoded, roundTripped, "Round-trip mismatch for ${file.name}")
        }
    }

    @Test
    fun rejectsAllInvalidResponseFixtures() {
        val fixtures = fixtureFiles("response", "invalid")
        assertTrue(fixtures.isNotEmpty(), "Expected at least one negative Response fixture")

        for (file in fixtures) {
            val rawJson = file.readText()
            assertFails("Expected negative Response fixture ${file.name} to be rejected") {
                ContractCodec.decodeResponse(rawJson)
            }
        }
    }

    @Test
    fun acceptsAndRoundTripsAllValidCardCandidateFixtures() {
        val fixtures = fixtureFiles("card-candidate", "valid")
        assertTrue(fixtures.isNotEmpty(), "Expected at least one valid CardCandidate fixture")

        for (file in fixtures) {
            val rawJson = file.readText()
            val decoded = ContractCodec.decodeCardCandidate(rawJson)
            val reEncoded = ContractCodec.encodeCardCandidate(decoded)
            val roundTripped = ContractCodec.decodeCardCandidate(reEncoded)

            assertEquals(decoded, roundTripped, "Round-trip mismatch for ${file.name}")
        }
    }

    @Test
    fun rejectsAllInvalidCardCandidateFixtures() {
        val fixtures = fixtureFiles("card-candidate", "invalid")
        assertTrue(fixtures.isNotEmpty(), "Expected at least one negative CardCandidate fixture")

        for (file in fixtures) {
            val rawJson = file.readText()
            assertFails("Expected negative CardCandidate fixture ${file.name} to be rejected") {
                ContractCodec.decodeCardCandidate(rawJson)
            }
        }
    }

    @Test
    fun acceptsAndRoundTripsAllValidPronunciationAssessmentFixtures() {
        val fixtures = fixtureFiles("pronunciation-assessment", "valid")
        assertTrue(fixtures.isNotEmpty(), "Expected at least one valid PronunciationAssessment fixture")

        for (file in fixtures) {
            val rawJson = file.readText()
            val decoded = ContractCodec.decodePronunciationAssessment(rawJson)
            val reEncoded = ContractCodec.encodePronunciationAssessment(decoded)
            val roundTripped = ContractCodec.decodePronunciationAssessment(reEncoded)

            assertEquals(decoded, roundTripped, "Round-trip mismatch for ${file.name}")
        }
    }

    @Test
    fun rejectsAllInvalidPronunciationAssessmentFixtures() {
        val fixtures = fixtureFiles("pronunciation-assessment", "invalid")
        assertTrue(fixtures.isNotEmpty(), "Expected at least one negative PronunciationAssessment fixture")

        for (file in fixtures) {
            val rawJson = file.readText()
            assertFails("Expected negative PronunciationAssessment fixture ${file.name} to be rejected") {
                ContractCodec.decodePronunciationAssessment(rawJson)
            }
        }
    }
}
