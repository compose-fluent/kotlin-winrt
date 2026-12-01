package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WinRTProjectionLazyCommonTest {
    // CsWinRT code_writers.h: generated event-source getters publish one managed
    // candidate with CompareExchange. These tests cover the shared publication contract.
    @Test
    fun initialization_is_deferred_and_the_winner_is_retained() {
        var calls = 0
        val expected = Any()
        val value = winRTProjectionLazy { calls++; expected }
        assertFalse(value.isInitialized())
        assertEquals("Lazy value not initialized yet.", value.toString())
        assertEquals(0, calls)
        assertSame(expected, value.value)
        assertSame(expected, value.value)
        assertTrue(value.isInitialized())
        assertEquals(1, calls)
    }

    @Test
    fun null_is_a_published_value() {
        var calls = 0
        val value = winRTProjectionLazy<Any?> { calls++; null }
        assertNull(value.value)
        assertNull(value.value)
        assertTrue(value.isInitialized())
        assertEquals("null", value.toString())
        assertEquals(1, calls)
    }

    @Test
    fun failed_initialization_can_be_retried() {
        var attempts = 0
        val value = winRTProjectionLazy {
            if (++attempts == 1) error("retry")
            7
        }
        assertEquals("retry", assertFailsWith<IllegalStateException> { value.value }.message)
        assertFalse(value.isInitialized())
        assertEquals(7, value.value)
        assertEquals(7, value.value)
        assertEquals(2, attempts)
    }

    @Test
    fun reentrant_initialization_returns_the_first_published_candidate() {
        var entries = 0
        val outer = Any()
        val inner = Any()
        lateinit var value: Lazy<Any>
        value = winRTProjectionLazy {
            if (++entries == 1) {
                assertSame(inner, value.value)
                outer
            } else {
                inner
            }
        }
        assertSame(inner, value.value)
        assertSame(inner, value.value)
        assertEquals(2, entries)
    }
}
