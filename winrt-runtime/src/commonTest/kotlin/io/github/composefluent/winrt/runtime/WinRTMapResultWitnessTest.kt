package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

class WinRTMapResultWitnessTest {
    @Test
    fun custom_map_get_remains_observable_on_miss_reentry_and_failure() {
        val witness = WinRTMapResultWitness()
        val first = Any()
        val nested = Any()
        val calls = mutableListOf<String>()
        val map = object : Map<String, Any> by emptyMap() {
            override fun get(key: String): Any? {
                calls += key
                return when (key) {
                    "first" -> first
                    "outer" -> readWinRTMapWithPrevious(this, "nested", first, witness)
                    "nested" -> nested
                    "failure" -> error("lookup failed")
                    else -> null
                }
            }
        }
        assertSame(first, readWinRTMapWithPrevious(map, "first", null, witness))
        assertSame(nested, readWinRTMapWithPrevious(map, "outer", first, witness))
        assertNull(readWinRTMapWithPrevious(map, "absent", nested, witness))
        assertEquals("lookup failed", assertFailsWith<IllegalStateException> {
            readWinRTMapWithPrevious(map, "failure", null, witness)
        }.message)
        assertSame(first, readWinRTMapWithPrevious(map, "first", null, witness))
        assertEquals(listOf("first", "outer", "nested", "absent", "failure", "first"), calls)
    }
}
