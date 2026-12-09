package com.wordway.android.ui

import com.wordway.shared.core.ModelPackStatus
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackItemUi
import com.wordway.shared.core.packs.PackStage
import com.wordway.shared.core.packs.downloadPercent
import com.wordway.shared.core.packs.downloadProgressFraction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WordwayUiFormattingTest {
    @Test
    fun `formatSenseAndPhonetic omits trailing separator when phonetic is blank or null`() {
        assertEquals("Cốc cà phê · /kʌp/", formatSenseAndPhonetic("Cốc cà phê", "/kʌp/"))
        assertEquals("Cốc cà phê", formatSenseAndPhonetic("Cốc cà phê", ""))
        assertEquals("Cốc cà phê", formatSenseAndPhonetic("Cốc cà phê", "   "))
        assertEquals("Cốc cà phê", formatSenseAndPhonetic("Cốc cà phê", null))
        assertEquals("/kʌp/", formatSenseAndPhonetic("   ", "/kʌp/"))
        assertEquals("", formatSenseAndPhonetic(" ", ""))
        assertEquals("Cốc cà phê · /kʌp/", formatSenseAndPhonetic("  Cốc cà phê  ", "  /kʌp/  "))
    }

    @Test
    fun `normalizeProgressFill keeps zero and non-positive values truly empty without stub fill`() {
        assertEquals(0f, normalizeProgressFill(0f))
        assertEquals(0f, normalizeProgressFill(-0.25f))
        assertEquals(0f, normalizeProgressFill(Float.NaN))
        assertEquals(0.01f, normalizeProgressFill(0.01f))
        assertEquals(0.5f, normalizeProgressFill(0.5f))
        assertEquals(1f, normalizeProgressFill(1.4f))
    }

    @Test
    fun `monogramInitialFor extracts clean single uppercase initial for ASCII and Vietnamese terms`() {
        assertEquals("C", monogramInitialFor("coffee cup"))
        assertEquals("Ổ", monogramInitialFor("  ổ bánh mì"))
        assertEquals("H", monogramInitialFor("\"hello\""))
        assertEquals("W", monogramInitialFor("   "))
        assertEquals("W", monogramInitialFor(""))
    }

    @Test
    fun `pack download and verify status formatters prefer live statusDetailVi over connecting fallback`() {
        val speechDesc = requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID))
        val total = 380_500_000L
        val partial = 379_600_000L
        val pct = downloadPercent(partial, total)
        assertEquals(99, pct)

        val verifyingResumeItem =
            ModelPackItemUi(
                descriptor = speechDesc,
                stage =
                    PackStage.Downloading(
                        downloadedBytes = partial,
                        totalBytes = total,
                        speedBytesPerSec = 0L,
                        etaSeconds = null,
                        statusDetailVi = "Đang kiểm tra tệp đã tải (4/8)...",
                    ),
                status = ModelPackStatus.DOWNLOADING,
                downloadedBytes = partial,
                totalBytes = total,
                progressFraction = downloadProgressFraction(partial, total),
                percent = pct,
                speedBytesPerSec = 0L,
                etaSeconds = null,
                statusDetailVi = "Đang kiểm tra tệp đã tải (4/8)...",
            )
        val resumeLine = formatPackDownloadStatusVi(verifyingResumeItem)
        assertTrue(resumeLine.startsWith("99% · "), "Expected capped 99% prefix, got: $resumeLine")
        assertTrue(
            resumeLine.contains("Đang kiểm tra tệp đã tải (4/8)..."),
            "Expected statusDetailVi, got: $resumeLine",
        )
        assertFalse(resumeLine.contains("Đang kết nối..."), "Must not show Đang kết nối... during staged verify")

        val activeTransferItem =
            verifyingResumeItem.copy(
                stage =
                    PackStage.Downloading(
                        downloadedBytes = 100_000_000L,
                        totalBytes = total,
                        speedBytesPerSec = 5_242_880L,
                        etaSeconds = 42L,
                        statusDetailVi = null,
                    ),
                downloadedBytes = 100_000_000L,
                percent = downloadPercent(100_000_000L, total),
                speedBytesPerSec = 5_242_880L,
                etaSeconds = 42L,
                statusDetailVi = null,
            )
        val transferLine = formatPackDownloadStatusVi(activeTransferItem)
        assertTrue(transferLine.contains("MB/s"), "Active HTTP transfer should display speed, got: $transferLine")
        assertTrue(transferLine.contains("còn 42s"), "Active HTTP transfer should display ETA, got: $transferLine")

        val verifyingStageItem =
            verifyingResumeItem.copy(
                stage =
                    PackStage.Verifying(
                        totalBytes = total,
                        statusDetailVi = "Đang xác minh tệp (5/8)...",
                    ),
                statusDetailVi = "Đang xác minh tệp (5/8)...",
            )
        assertEquals("Đang xác minh tệp (5/8)...", formatPackVerifyStatusVi(verifyingStageItem))
    }
}
