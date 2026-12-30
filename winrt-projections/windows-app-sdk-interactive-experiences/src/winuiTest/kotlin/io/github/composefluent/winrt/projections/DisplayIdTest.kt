package io.github.composefluent.winrt.projections

import io.github.composefluent.winrt.runtime.InternalWinRTApi
import io.github.composefluent.winrt.runtime.PlatformAbi
import kotlin.test.Test
import kotlin.test.assertEquals
import microsoft.ui.DisplayId

class DisplayIdTest {
    @Test
    @OptIn(InternalWinRTApi::class)
    fun copiedDisplayIdPreservesAllBitsAcrossTheAbi() {
        val id = DisplayId().copy(value = 0xFEDC_BA98_7654_3210uL)
        PlatformAbi.confinedScope().use { scope ->
            val address = PlatformAbi.allocateBytes(scope, DisplayId.Metadata.layout.sizeBytes)
            DisplayId.Metadata.copyTo(id, address)
            assertEquals(id, DisplayId.Metadata.fromAbi(address))
        }
    }
}
