package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrimitiveMapsTest {
    @Test
    fun edgeKeysAndZeroValuesSurviveGrowthAndClear() {
        val publishers = PrimitiveLongObjectMap<String>(0)
        val indices = PrimitiveIntObjectMap<String>(0)
        val revisions = PrimitiveLongLongMap(0)
        assertEquals(4, publishers.capacity)
        assertEquals(4, indices.capacity)
        assertEquals(4, revisions.capacity)
        val pointers = listOf(0L, Long.MIN_VALUE, Long.MAX_VALUE, -1L) +
            (0..511).map { 0x7fff00000000L + it * 16L }
        val events = listOf(0, Int.MIN_VALUE, Int.MAX_VALUE, -1) + (2080..2120)
        for (key in pointers) {
            assertNull(publishers.put(key, key.toString()))
            revisions[key] = key
        }
        for (key in events) assertNull(indices.put(key, key.toString()))
        assertEquals(1024, publishers.capacity)
        assertEquals(1024, revisions.capacity)
        assertEquals(64, indices.capacity)
        assertEquals(pointers.size, publishers.size)
        assertEquals(pointers.size, revisions.size)
        assertEquals(events.size, indices.size)
        assertFalse(publishers.isEmpty())
        assertFalse(indices.isEmpty())
        assertFalse(revisions.isEmpty())
        for (key in pointers) {
            assertEquals(key.toString(), publishers[key])
            assertEquals(key, revisions.getOrDefault(key, 42L))
        }
        for (key in events) assertEquals(key.toString(), indices[key])
        val values = mutableListOf<String>()
        publishers.forEachValue { values.add(it) }
        assertEquals(pointers.map { it.toString() }.sorted(), values.sorted())
        values.clear()
        indices.forEachValue { values.add(it) }
        assertEquals(events.map { it.toString() }.sorted(), values.sorted())

        revisions.remove(0L)
        revisions.remove(0L)
        assertEquals(42L, revisions.getOrDefault(0L, 42L))
        assertEquals(pointers.size - 1, revisions.size)
        revisions[0L] = 12L
        revisions[0L] = 13L
        revisions[-1L] = 0L
        assertEquals(13L, revisions.getOrDefault(0L, 42L))
        assertEquals(0L, revisions.getOrDefault(-1L, 42L))
        assertEquals(pointers.size, revisions.size)
        revisions.remove(0L)
        assertEquals(0L, revisions.getOrDefault(-1L, 42L))
        revisions[0L] = 99L

        publishers.clear()
        indices.clear()
        revisions.clear()
        assertTrue(publishers.isEmpty())
        assertTrue(indices.isEmpty())
        assertTrue(revisions.isEmpty())
        publishers.forEachValue { error("Retained publisher") }
        indices.forEachValue { error("Retained event") }
        for (key in pointers) {
            assertNull(publishers[key])
            assertEquals(42L, revisions.getOrDefault(key, 42L))
        }
        for (key in events) assertNull(indices[key])
    }

    @Test
    fun wrappedClustersRemainReachableAfterRemoval() {
        // All keys hash to slot 7 except the second in each list, at home in
        // slot 0. Removing the head must skip that entry and move a later one.
        val longs = longArrayOf(5, 6, 16, 21, 32, 37)
        val ints = intArrayOf(15, 5, 16, 32, 33, 49)
        val publishers = PrimitiveLongObjectMap<String>(6)
        val indices = PrimitiveIntObjectMap<String>(6)
        val revisions = PrimitiveLongLongMap(6)
        for (i in longs.indices) {
            publishers[longs[i]] = "old"
            indices[ints[i]] = "old"
            revisions[longs[i]] = -1L
        }
        for (i in longs.indices) {
            assertEquals("old", publishers.put(longs[i], i.toString()))
            assertEquals("old", indices.put(ints[i], i.toString()))
            revisions[longs[i]] = i.toLong()
        }
        assertEquals(8, publishers.capacity)
        assertEquals(8, indices.capacity)
        assertEquals(8, revisions.capacity)
        val live = longs.indices.toMutableSet()
        for (i in listOf(0, 3, 1, 5, 2, 4)) {
            live.remove(i)
            assertEquals(i.toString(), publishers.remove(longs[i]))
            assertEquals(i.toString(), indices.remove(ints[i]))
            revisions.remove(longs[i])
            assertNull(publishers.remove(longs[i]))
            assertNull(indices.remove(ints[i]))
            revisions.remove(longs[i])
            assertEquals(live.size, publishers.size)
            assertEquals(live.size, indices.size)
            assertEquals(live.size, revisions.size)
            for (j in longs.indices) {
                val expected = j.takeIf { it in live }
                assertEquals(expected?.toString(), publishers[longs[j]])
                assertEquals(expected?.toString(), indices[ints[j]])
                assertEquals(expected?.toLong() ?: -1L, revisions.getOrDefault(longs[j], -1L))
            }
        }
    }

    @Test
    fun slidingWindowAtLoadLimitDoesNotGrow() {
        val publishers = PrimitiveLongObjectMap<String>(7)
        val indices = PrimitiveIntObjectMap<String>(7)
        val revisions = PrimitiveLongLongMap(7)
        repeat(10_000) { i ->
            if (i >= 12) {
                val old = i - 12
                assertEquals("live", publishers.remove(old * 16L))
                assertEquals("live", indices.remove(2080 + old))
                assertEquals(old.toLong(), revisions.getOrDefault(old * 16L, -1L))
                revisions.remove(old * 16L)
            }
            publishers[i * 16L] = "live"
            indices[2080 + i] = "live"
            revisions[i * 16L] = i.toLong()
        }
        assertEquals(12, publishers.size)
        assertEquals(12, indices.size)
        assertEquals(12, revisions.size)
        assertEquals(16, publishers.capacity)
        assertEquals(16, indices.capacity)
        assertEquals(16, revisions.capacity)
    }
}
