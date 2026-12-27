package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

class WinRTMapResultWitnessTest {
    @Test
    fun builtInClassCheckRejectsDelegatedImplementations() {
        val wrapper = object : kotlin.reflect.KClass<String> by String::class {}
        for (type in listOf(Int::class, String::class, WinRTMapResultWitnessTest::class)) {
            assertEquals(true, isBuiltInKClass(type))
        }
        assertEquals(false, isBuiltInKClass(wrapper))
    }

    @Test
    fun nestedWitnessesAndExceptionalExit() {
        val identities = RcwIdentityMap()
        val proof = identities.put(123L, this)
        val outer = acquireWinRTMapResultWitness()
        assertFailsWith<IllegalStateException> {
            try {
                outer.entry = proof
                outer.inUse = true
                val nested = acquireWinRTMapResultWitness()
                assertEquals(false, nested === outer)
                releaseWinRTMapResultWitness(nested)
                assertSame(proof, outer.entry)
                assertEquals(true, outer.inUse)
                error("stop")
            } finally {
                releaseWinRTMapResultWitness(outer)
            }
        }
        val reused = acquireWinRTMapResultWitness()
        assertSame(outer, reused)
        assertNull(reused.entry)
        assertEquals(false, reused.inUse)
        releaseWinRTMapResultWitness(reused)
        identities.clear()
    }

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
