@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class, kotlin.native.runtime.NativeRuntimeApi::class)

package io.github.composefluent.winrt.runtime

import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WeakValueCacheReclamationNativeTest {
    @Test
    fun delayed_sweep_preserves_replacements_after_removal_and_reinsertion() {
        val cache = WeakValueCache<Int, Any>().also { it.enableGcReclamation() }
        val survivor = Any()
        fun replace(): WeakReference<Any> {
            val old = Any()
            cache[1] = old
            cache[1] = survivor
            cache[2] = old
            assertSame(old, cache.remove(2))
            cache[2] = survivor
            cache[3] = old
            assertTrue(cache.removeIfSame(3, old))
            cache[3] = survivor
            return WeakReference(old)
        }
        val old = replace()
        repeat(4) { GC.collect() }
        assertNull(old.get())
        assertEquals(3, cache.size)
        for (key in 1..3) assertSame(survivor, cache[key])
        winRTKeepAlive(survivor)
    }

    @Test
    fun active_gc_notifications_allow_their_caches_to_be_collected() {
        // CLR owns the weak identity tables in WindowsRuntimeComWrappers. Native
        // must not keep a discarded table alive through its rearmed GC callback.
        fun abandonCaches(): Pair<WeakReference<*>, WeakReference<*>> {
            val values = WeakValueCache<Int, Any>().also { it.enableGcReclamation() }
            val keys = WeakKeyStateMap<Any, Int> {}.also { it.enableGcReclamation() }
            values[1] = Unit
            keys.getOrPut(Unit) { 1 }
            GC.collect()
            return WeakReference(values) to WeakReference(keys)
        }

        val (values, keys) = abandonCaches()
        repeat(3) { GC.collect() }
        assertNull(values.get(), "Weak-value cache retained by its notification")
        assertNull(keys.get(), "Weak-key cache retained by its notification")
    }

    // CsWinRT 3 GetOrCreateObjectForComInstance delegates weak RCW identity to CLR
    // ComWrappers. Dead keys must be released without a cache lookup/size sweep,
    // while an independently live wrapper keeps its identity.
    @Test
    fun clearing_an_independent_weak_handle_preserves_permanent_cached_values() {
        val cache = WeakValueCache<Int, Any>().also { it.enableGcReclamation() }
        val otherHandle = WeakReference(Unit)
        cache[1] = Unit
        otherHandle.clear()
        repeat(3) { GC.collect() }
        assertNull(otherHandle.get())
        assertSame(Unit, cache[1])
        assertSame(Unit, cache.remove(1))
        assertNull(cache[1])
        winRTKeepAlive(cache)
    }

    @Test
    fun collection_releases_dead_identity_keys_without_cache_traffic() {
        val cache = WeakValueCache<Key, Any>().also { it.enableGcReclamation() }
        val liveKey = Key()
        val liveValue = Any()
        cache[liveKey] = liveValue
        val deadKey = abandonEntry(cache)

        repeat(6) { GC.collect() }

        assertNull(deadKey.get())
        assertSame(liveValue, cache[liveKey])
        winRTKeepAlive(cache)
    }

    @Test
    fun collection_reclaims_multiple_batches_and_preserves_replaced_entries() {
        val cache = WeakValueCache<Key, Any>().also { it.enableGcReclamation() }
        val deadKeys = List(513) { abandonEntry(cache) }
        val liveKey = Key()
        val liveValue = Any()
        repeat(260) { cache[liveKey] = Any() }
        cache[liveKey] = liveValue

        repeat(8) { GC.collect() }

        deadKeys.forEach { assertNull(it.get()) }
        assertSame(liveValue, cache[liveKey])
        cache.clear()
        cache[liveKey] = liveValue
        repeat(3) { GC.collect() }
        assertSame(liveValue, cache[liveKey])
        winRTKeepAlive(cache)
    }

    @Test
    fun collection_notification_does_not_root_the_cache_itself() {
        val cache = abandonCache()
        repeat(6) { GC.collect() }
        assertNull(cache.get())
    }

    @Test
    fun collection_inside_key_hash_does_not_wait_for_the_cache_lock() {
        val cache = WeakValueCache<Key, Any>().also { it.enableGcReclamation() }
        val key = Key()
        val value = Any()
        cache[key] = value
        // The armed cleaner must return without blocking on the mutator's lock.
        // Keep the sole value alive so background removal never hashes this key.
        key.collectOnHash = true
        cache[key] = value
        repeat(3) { GC.collect() }
        assertSame(value, cache[key])
        winRTKeepAlive(cache)
    }

    private fun abandonEntry(cache: WeakValueCache<Key, Any>): WeakReference<Key> {
        val key = Key()
        cache[key] = Any()
        return WeakReference(key)
    }

    private fun abandonCache(): WeakReference<WeakValueCache<Key, Any>> {
        val cache = WeakValueCache<Key, Any>().also { it.enableGcReclamation() }
        cache[Key()] = Any()
        return WeakReference(cache)
    }

    private class Key {
        var collectOnHash = false

        override fun hashCode(): Int {
            if (collectOnHash) {
                collectOnHash = false
                GC.collect()
            }
            return 7
        }
    }
}
