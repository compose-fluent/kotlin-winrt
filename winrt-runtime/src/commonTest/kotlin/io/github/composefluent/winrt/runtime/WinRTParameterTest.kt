package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WinRTParameterTest {
    @Test
    fun out_preserves_the_difference_between_unset_and_initialized_null() {
        val out = WinRTOut<String?>()
        assertNull(out.getOrNull())
        assertFailsWith<IllegalStateException> { out.value }
        out.value = null
        assertTrue(out.isInitialized)
        assertNull(out.getOrNull())
        out.value = "written"
        assertEquals("written", out.getOrNull())
        out.clear()
        assertFalse(out.isInitialized)
        assertNull(out.getOrNull())
        assertEquals(42, WinRTOut(42).getOrNull())
    }

    @Test
    fun ref_exposes_the_input_and_the_updated_value() {
        val ref = WinRTRef<Int?>(41)
        fun increment(parameter: WinRTRef<Int?>) {
            parameter.value = requireNotNull(parameter.value) + 1
        }
        increment(ref)
        assertEquals(42, ref.value)
        ref.value = null
        assertNull(ref.value)
    }
}
