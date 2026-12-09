package com.wordway.android.ui

import kotlin.test.Test
import kotlin.test.assertEquals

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
}
