package com.autopanel.core.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeedColorHexTest {
    @Test
    fun `RGB codes are opaque and accept an optional hash and surrounding whitespace`() {
        val expected = Color(0xFF3498DB)

        assertEquals(expected, parseSeedColorHex("#3498DB"))
        assertEquals(expected, parseSeedColorHex(" 3498db "))
    }

    @Test
    fun `ARGB codes preserve the alpha channel in storage`() {
        val color = requireNotNull(parseSeedColorHex("#803498DB"))

        assertEquals("#803498DB", colorToHex(color))
    }

    @Test
    fun `malformed input does not turn into a color`() {
        listOf("", "#12345", "#12345Z", "#+12345", "#123456789", "##123456").forEach { invalid ->
            assertNull(invalid, parseSeedColorHex(invalid))
        }
    }
}
