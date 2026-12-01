@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class RcwIdentityMapTest {
    @Test
    fun republishing_a_live_identity_reuses_its_reader_and_replacing_it_uses_object_identity() {
        // The getter can republish the same winning wrapper under a tear-off.
        // ComWrappers' registration is keyed by the target's object identity.
        data class Target(val id: Int)
        val cache = RcwIdentityMap()
        val original = Target(1)
        val replacement = Target(1)
        try {
            val reader = cache.put(11L, original)
            assertSame(reader, cache.put(11L, original))
            val replaced = cache.put(11L, replacement)
            assertTrue(reader !== replaced)
            assertSame(replacement, replaced.get())
            assertSame(replaced, cache.reference(11L))
            assertSame(replaced, cache.put(11L, replacement))
        } finally {
            cache.clear()
            winRTKeepAlive(original)
            winRTKeepAlive(replacement)
        }
    }

    @Test
    fun locked_reads_survive_rehash_and_return_the_current_identity() {
        val cache = RcwIdentityMap()
        val hot = RcwIdentityReaders()
        val values = List(4096) { Any() }
        try {
            for ((i, value) in values.withIndex()) assertNull(cache.compareAndPublish(i.toLong(), null, value, null))
            repeat(2) { for (i in values.indices.reversed()) assertSame(values[i], cache.readValue(i.toLong(), hot)) }
            assertSame(values[1], cache.readValue(1L, hot))
            assertSame(values[1], cache.readValue(1L, hot))
            val escaped = requireNotNull(hot.get(1L))
            assertSame(values[1], escaped.get())
            assertTrue(cache.removeIfSame(1L, values[1]))
            assertNull(cache.readValue(1L, hot))
            assertNull(cache.compareAndPublish(1L, null, values[0], null))
            assertSame(values[0], cache.readValue(1L, hot))
        } finally {
            cache.clear()
            winRTKeepAlive(values)
        }
    }

    @Test
    fun unpublished_reader_survives_growth_and_promotes_to_the_same_reference() {
        // CsWinRT ComWrappers.GetOrCreateObjectForComInstanceUnsafe preserves identity
        // when the first reuse follows a table growth or conditional replacement.
        val cache = RcwIdentityMap()
        val hot = RcwIdentityReaders()
        val values = List(128) { Any() }
        try {
            for ((i, value) in values.withIndex()) assertNull(cache.compareAndPublish(i.toLong(), null, value, null))
            for (i in values.indices step 2) {
                val key = i.toLong()
                assertSame(values[i], cache.compareAndPublish(key, null, values[i + 1], hot))
                val first = requireNotNull(hot.get(key))
                assertSame(first, cache.reference(key))
                assertSame(values[i], first.get())
                assertNull(cache.compareAndPublish(key, values[i], values[i + 1], null))
                assertFalse(cache.removeIfSame(key, values[i]))
                assertSame(values[i + 1], cache.remove(key))
            }
            for (i in 1 until values.size step 2) assertTrue(cache.removeIfSame(i.toLong(), values[i]))
        } finally {
            cache.clear()
            winRTKeepAlive(values)
        }
    }

    @Test
    fun conditional_publication_preserves_intervening_winners_and_hot_identity() {
        // C++/WinRT compare-exchange selects one ownership winner; a stale
        // Kotlin cache validator must neither replace nor delete its successor.
        val cache = RcwIdentityMap()
        val hot = RcwIdentityReaders()
        val first = Any()
        val second = Any()
        val third = Any()
        for (key in longArrayOf(0L, -1L, Long.MIN_VALUE, Long.MAX_VALUE)) {
            assertNull(cache.compareAndPublish(key, null, first, hot))
            assertSame(first, hot.get(key)?.getHotValue())
            assertSame(first, cache.compareAndPublish(key, null, second, hot))
            assertNull(cache.compareAndPublish(key, first, second, hot))
            assertSame(second, cache.compareAndPublish(key, first, third, hot))
            assertFalse(cache.removeIfSame(key, first))
            assertSame(second, cache.reference(key)?.get())
            assertTrue(cache.removeIfSame(key, second))
            assertNull(cache.reference(key))
            // A stale expected value may still publish when the slot is absent.
            assertNull(cache.compareAndPublish(key, first, third, hot))
            assertSame(third, hot.get(key)?.getHotValue())
        }
        cache.clear()
        winRTKeepAlive(first)
        winRTKeepAlive(second)
        winRTKeepAlive(third)
    }


    // CsWinRT 3 WindowsRuntimeComWrappers.GetOrCreateObjectForComInstanceUnsafe:
    // storage preserves the weak identity associated with each COM pointer.
    @Test
    fun growth_removal_and_replacement_preserve_pointer_identity() {
        val cache = RcwIdentityMap()
        val values = List(4096) { Any() }
        val replacements = List(values.size) { Any() }
        fun key(index: Int): Long = 0x0000012300000000L + index * 16L
        values.forEachIndexed { index, value -> cache.put(key(index), value) }
        values.forEachIndexed { index, value -> assertSame(value, cache.reference(key(index))?.get()) }
        values.forEachIndexed { index, value ->
            if (index % 3 == 0) assertSame(value, cache.remove(key(index)))
            if (index % 3 == 1) cache.put(key(index), replacements[index])
        }
        values.forEachIndexed { index, value ->
            when (index % 3) {
                0 -> assertNull(cache.reference(key(index)))
                1 -> assertSame(replacements[index], cache.reference(key(index))?.get())
                else -> assertSame(value, cache.reference(key(index))?.get())
            }
        }
        // Reuse deleted slots and force additional growth, retaining all live identities.
        values.forEachIndexed { index, value -> cache.put(-key(index), value) }
        values.forEachIndexed { index, value ->
            assertSame(value, cache.reference(-key(index))?.get())
            if (index % 3 == 1) assertSame(replacements[index], cache.reference(key(index))?.get())
        }
        winRTKeepAlive(values)
        winRTKeepAlive(replacements)
    }

    @Test
    fun all_long_bits_and_clear_are_supported() {
        val cache = RcwIdentityMap()
        val keys = longArrayOf(0L, 1L, -1L, Long.MIN_VALUE, Long.MAX_VALUE, 1L shl 32)
        val values = List(keys.size) { Any() }
        keys.forEachIndexed { index, key ->
            val entry = cache.put(key, values[index])
            assertEquals(key, entry.key)
            assertSame(values[index], entry.getHotValue())
        }
        keys.forEachIndexed { index, key -> assertSame(values[index], cache.reference(key)?.get()) }
        cache.clear()
        keys.forEach { assertNull(cache.reference(it)) }
        keys.forEachIndexed { index, key -> cache.put(key, values[index]) }
        keys.forEachIndexed { index, key -> assertSame(values[index], cache.remove(key)) }
        keys.forEach { assertNull(cache.remove(it)) }
        winRTKeepAlive(values)
    }
}
