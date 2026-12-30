package io.github.composefluent.winrt.projections

import kotlin.test.Test
import kotlin.test.assertEquals
import windows.ui.Color

class ColorTest {
    @Test
    fun formatsEightUppercaseArgbDigits() {
        assertEquals("#00000000", Color.fromArgb(0u).toString())
        assertEquals("#12345678", Color.fromArgb(0x12345678u).toString())
        assertEquals("#FFABCDEF", Color.fromArgb(0xFFABCDEFu).toString())
        assertEquals("#090A80F0", Color.fromArgb(9u, 10u, 128u, 240u).toString())
        assertEquals("#FFFFFFFF", Color.fromRgb(255u, 255u, 255u).toString())
    }
}
