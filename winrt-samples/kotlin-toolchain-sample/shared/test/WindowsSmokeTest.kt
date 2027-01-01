package io.github.composefluent.winrt.samples.toolchain

import kotlin.test.Test
import kotlin.test.assertEquals

class WindowsSmokeTest {
    @Test
    fun roundTrip() {
        assertEquals("example.org WinRT #FF336699 length=5.0 bytes=4", windowsSmoke())
    }
}
