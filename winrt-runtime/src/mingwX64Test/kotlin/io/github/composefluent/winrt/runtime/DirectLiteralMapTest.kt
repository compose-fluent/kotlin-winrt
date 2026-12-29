package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class DirectLiteralMapTest {
    @Test
    fun prepared_reader_preserves_collisions_misses_and_closed_owner() {
        val strings = WinRTReferenceValueAdapters.string
        // "Aa" and "BB" collide even before indexing into the bounded table.
        val source = linkedMapOf("Aa" to "first", "BB" to "second", "" to "empty")
        val pointer = WinRTDictionaryProjection.fromManaged(source, strings, strings)
        val map = checkNotNull(WinRTDictionaryProjection.fromAbi(pointer, strings, strings))
        map.use {
            repeat(2) {
                assertEquals("first", readDirectLiteralWinRTMap(map, "Aa"))
                assertEquals("second", readDirectLiteralWinRTMap(map, "BB"))
                assertEquals("empty", readDirectLiteralWinRTMap(map, ""))
                assertNull(readDirectLiteralWinRTMap(map, "missing"))
            }
        }
        assertFailsWith<WinRTObjectDisposedException> { readDirectLiteralWinRTMap(map, "Aa") }
        assertEquals("first", readDirectLiteralWinRTMap(source, "Aa"))
    }
}
