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
}
