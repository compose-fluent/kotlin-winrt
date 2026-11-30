@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
)
@file:Suppress("DEPRECATION")

package io.github.composefluent.winrt.runtime

import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import platform.windows.GetTickCount64
import platform.windows.Sleep

class RcwIdentityMapNativeTest {
    @Test
    fun clearing_the_map_retires_published_readers_from_all_four_shards() {
        val map = RcwIdentityMap()
        val keys = List(4) { index ->
            generateSequence(1L) { it + 1 }.first { rcwStorageIndex(rcwIdentityHash(it)) == index }
        }
        val values = keys.map { Any() }
        val entries = keys.mapIndexed { i, key -> map.put(key, values[i]) }
        try {
            entries.forEachIndexed { i, entry -> assertSame(values[i], entry.getHotValue()) }
            assertEquals(4, map.size)
            map.clear()
            entries.forEach { assertNull(it.getHotValue()) }
            for (key in keys) assertNull(map.reference(key))
            assertEquals(0, map.size)
        } finally {
            map.clear()
            winRTKeepAlive(values)
        }
    }

    @Test
    fun scoped_identity_survives_gc_and_growth_and_promotes_on_a_foreign_reader() {
        val cache = RcwIdentityMap()
        val key = 17L
        val type = WinRTTypeHandle("Test.Scoped", IID.IUnknown)
        val owner = object : WinRTGeneratedDelegateReference(null) {
            override val primaryTypeHandle get() = type
        }
        val collision = generateSequence(key + 1) { it + 1 }.first {
            rcwReaderIndex(rcwIdentityHash(it)) == rcwReaderIndex(rcwIdentityHash(key)) &&
                rcwStorageIndex(rcwIdentityHash(it)) == rcwStorageIndex(rcwIdentityHash(key))
        }
        val others = Array(256) { Any() }
        val worker = Worker.start()
        try {
            assertTrue(cache.tryPublishScoped(key, owner))
            assertTrue(!cache.tryPublishScoped(collision, owner))
            others.forEachIndexed { i, value -> cache.compareAndPublish(1000L + i, null, value, null) }
            repeat(3) { GC.collect() }
            assertTrue(cache.retireUnobserved(key, owner))
            assertNull(cache.reference(key))
            assertTrue(cache.tryPublishScoped(key, owner))
            val leased = worker.execute(TransferMode.SAFE, { cache to key }) { (map, address) ->
                checkNotNull(map.reference(address))
            }.result
            assertSame(owner, leased.get())
            assertTrue(!cache.retireUnobserved(key, owner))
            assertSame(owner, cache.compareAndPublish(key, null, Any(), null))
            assertTrue(cache.removeIfSame(key, owner))
            assertNull(leased.get())
            assertTrue(cache.tryPublishScoped(key, owner))
            cache.clear()
            assertTrue(!cache.retireUnobserved(key, owner))
            assertTrue(cache.tryPublishScoped(collision, owner))
            assertSame(owner, cache.remove(collision))
            assertEquals(0, cache.size)
        } finally {
            worker.requestTermination().result
            cache.clear()
        }
        winRTKeepAlive(others)
    }

    @Test
    fun displaced_identities_with_distinct_tags_survive_wraparound_erasure_and_growth() {
        val map = RcwIdentityMap()
        // All hashes start in the last group of shard zero. Vary the fingerprint
        // independently of the preferred lane so an overflow must match its own bit.
        val keys = LongArray(96) { index ->
            val hash = (-1L shl 48) or ((index.toLong() and 0x7fL) shl 32) or
                ((index.toLong() and 7L) shl 16) or index.toLong()
            val mixed = hash * -1018231460777725123L
            mixed xor (mixed ushr 32)
        }
        val owners = keys.map { Any() }
        val reader = RcwIdentityReaders()
        try {
            keys.forEachIndexed { i, key ->
                assertNull(map.compareAndPublish(key, null, owners[i], null))
                for (j in 0..i) assertSame(owners[j], map.readValue(keys[j], reader))
            }
            for (i in keys.indices step 2) assertSame(owners[i], map.remove(keys[i]))
            keys.forEachIndexed { i, key ->
                if (i % 2 == 0) assertNull(map.readValue(key, reader))
                else assertSame(owners[i], map.readValue(key, reader))
            }
            for (i in keys.indices step 2) assertNull(map.compareAndPublish(keys[i], null, owners[i], null))
            keys.forEachIndexed { i, key -> assertSame(owners[i], map.remove(key)) }
            assertEquals(0, map.size)
        } finally { map.clear() }
        winRTKeepAlive(owners)
    }

    @Test
    fun erasing_entries_preserves_keys_displaced_from_an_initially_full_group() {
        val map = RcwIdentityMap()
        // Seven lanes per group. These keys share the first group at the initial capacity.
        val keys = generateSequence(0L) { it + 1 }.filter {
            val hash = rcwIdentityHash(it)
            hash >= 0 && rcwStorageIndex(hash) == 0
        }.take(10).toList()
        val values = keys.map { Any() }
        try {
            keys.forEachIndexed { i, key -> map.put(key, values[i]) }
            for (i in 0 until 7) {
                assertSame(values[i], map.remove(keys[i]))
                for (j in i + 1 until keys.size) assertSame(values[j], map.reference(keys[j])?.get())
            }
            for (i in 0 until 7) assertNull(map.compareAndPublish(keys[i], null, values[i], null))
            for (i in keys.indices) assertTrue(map.removeIfSame(keys[i], values[i]))
            assertEquals(0, map.size)
        } finally { map.clear() }
        winRTKeepAlive(values)
    }

    @Test
    fun readers_never_observe_a_missing_identity_during_continuous_replacement() {
        // C++/WinRT keeps an acquired identity valid across replacement. The
        // optimistic Kotlin lookup may linearize at either installed target.
        class Fixture {
            val map = RcwIdentityMap()
            val first = Any()
            val second = Any()
            val ready = AtomicInt(0)
            val go = AtomicInt(0)
        }
        val fixture = Fixture()
        val key = 17L
        fixture.map.put(key, fixture.first)
        val workers = List(2) { Worker.start() }
        try {
            val jobs = workers.mapIndexed { i, worker ->
                worker.execute(TransferMode.SAFE, { fixture to i }) { (f, role) ->
                    val publication = RcwIdentityReaders()
                    f.ready.fetchAndAdd(1)
                    while (f.go.load() == 0) Sleep(0u)
                    repeat(8192) { step ->
                        if (role == 0) {
                            f.map.put(17L, if (step and 1 == 0) f.second else f.first)
                            if (step < 1024) f.map.put(100L + step, f.first)
                        } else {
                            val observed = f.map.readValue(17L, publication)
                            check(observed === f.first || observed === f.second)
                        }
                    }
                }
            }
            val deadline = GetTickCount64() + 10000uL
            while (fixture.ready.load() < 2 && GetTickCount64() < deadline) Sleep(1u)
            assertEquals(2, fixture.ready.load())
            fixture.go.store(1)
            jobs.forEach { it.result }
        } finally {
            fixture.go.store(1)
            workers.forEach { it.requestTermination().result }
            fixture.map.clear()
        }
    }

    @Test
    fun contending_replacements_return_one_winner_and_retire_old_hot_entries() {
        // Like C++/WinRT shared-state CAS, all contenders observe the installed
        // winner; an old reader cannot delete or dereference the retired handle.
        class Attempt(val cache: RcwIdentityMap, val expected: Any, val candidate: Any,
            val start: AtomicInt, val ready: AtomicInt)
        val cache = RcwIdentityMap()
        val original = Any()
        val entry = cache.put(17L, original)
        repeat(3) { assertSame(original, entry.getHotValue()) }
        val start = AtomicInt(0)
        val ready = AtomicInt(0)
        val candidates = List(4) { Any() }
        val workers = List(4) { Worker.start() }
        try {
            val jobs = workers.mapIndexed { index, worker ->
                worker.execute(TransferMode.SAFE, { Attempt(cache, original, candidates[index], start, ready) }) { state ->
                    state.ready.fetchAndAdd(1)
                    while (state.start.load() == 0) Sleep(0u)
                    state.cache.compareAndPublish(17L, state.expected, state.candidate, null) ?: state.candidate
                }
            }
            val deadline = GetTickCount64() + 10000uL
            while (ready.load() < 4 && GetTickCount64() < deadline) Sleep(1u)
            assertEquals(4, ready.load())
            start.store(1)
            val winners = jobs.map { it.result }
            winners.forEach { assertSame(winners.first(), it) }
            assertSame(winners.first(), cache.reference(17L)?.get())
            assertTrue(!cache.removeIfSame(17L, original))
            assertNull(entry.getHotValue())
            repeat(8) { GC.collect() }
            assertSame(winners.first(), cache.reference(17L)?.get())
            winRTKeepAlive(winners)
        } finally {
            start.store(1)
            workers.forEach { it.requestTermination().result }
        }
        winRTKeepAlive(original)
        winRTKeepAlive(candidates)
    }


    @Test
    fun interleaved_weak_readers_retire_with_their_native_identity() {
        // CsWinRT leaves canonical identity to ComWrappers. A leased Native
        // reader must also become empty when its address gets a replacement.
        val map = RcwIdentityMap()
        val a = 16L
        val b = generateSequence(32L) { it + 16 }.first {
            val hash = rcwIdentityHash(it)
            rcwReaderIndex(hash) == rcwReaderIndex(rcwIdentityHash(a)) &&
                rcwStorageIndex(hash) != rcwStorageIndex(rcwIdentityHash(a))
        }
        val first = Any()
        val second = Any()
        val replacement = Any()
        val readers = RcwIdentityReaders()
        try {
            assertNull(map.compareAndPublish(a, null, first, null))
            assertNull(map.compareAndPublish(b, null, second, null))
            repeat(2) {
                assertSame(first, map.readValue(a, readers))
                assertSame(second, map.readValue(b, readers))
            }
            val retired = checkNotNull(readers.get(a))
            assertSame(first, retired.get())
            assertSame(second, checkNotNull(readers.get(b)).get())
            map.removeIfSame(a, first)
            assertNull(retired.get())
            assertNull(map.compareAndPublish(a, null, replacement, null))
            assertSame(replacement, map.readValue(a, readers))
            assertSame(second, checkNotNull(readers.get(b)).get())
        } finally {
            map.clear()
            winRTKeepAlive(first)
            winRTKeepAlive(second)
            winRTKeepAlive(replacement)
        }
    }

    @Test
    fun repeated_misses_do_not_hide_published_replaced_or_reset_identities() {
        // C++/WinRT adopts the pointer directly; Kotlin additionally preserves
        // managed identity. Reusing an absent-key result must preserve that contract.
        val cache = RcwIdentityMap()
        val first = Any()
        val second = Any()
        val keys = longArrayOf(0L, 17L, -1L, Long.MIN_VALUE, Long.MAX_VALUE)
        repeat(3) {
            for (key in keys) {
                repeat(16) { assertNull(cache.reference(key)) }
                cache.put(key, first)
                assertSame(first, cache.reference(key)?.get())
                cache.put(key, second)
                assertSame(second, cache.reference(key)?.get())
                assertSame(second, cache.remove(key))
                repeat(16) { assertNull(cache.reference(key)) }
            }
            // Growth/rehash and reset must not revive a stale absence.
            repeat(128) { cache.put(it.toLong(), first) }
            repeat(128) { assertSame(first, cache.reference(it.toLong())?.get()) }
            cache.clear()
        }
        winRTKeepAlive(first)
        winRTKeepAlive(second)
    }

    @Test
    fun repeated_absent_key_reads_allow_gc_reclamation_to_finish() {
        val cache = RcwIdentityMap()
        abandonEntries(cache)
        repeat(8) {
            repeat(1024) { assertNull(cache.reference(Long.MIN_VALUE)) }
            GC.collect()
        }
        assertEquals(0, cache.size)
        val live = Any()
        cache.put(Long.MIN_VALUE, live)
        assertSame(live, cache.reference(Long.MIN_VALUE)?.get())
        winRTKeepAlive(live)
        winRTKeepAlive(cache)
    }

    @Test
    fun gc_reclaims_dead_slots_without_cache_traffic_and_preserves_replacements() {
        // Same weak RCW lifetime as CLR ComWrappers; no lookup is needed to remove
        // abandoned identities, and a user weak handle cannot clear cache storage.
        val cache = RcwIdentityMap()
        val live = Any()
        abandonEntries(cache)
        cache.put(17L, live)
        cache.put(Long.MIN_VALUE, Unit)
        WeakReference(live).clear()
        repeat(8) { GC.collect() }
        assertEquals(2, cache.size)
        assertSame(live, cache.reference(17L)?.get())
        assertSame(Unit, cache.reference(Long.MIN_VALUE)?.get())
        cache.clear()
        abandonEntries(cache)
        repeat(8) { GC.collect() }
        assertEquals(0, cache.size)
        cache.put(19L, live)
        repeat(3) { GC.collect() }
        assertSame(live, cache.reference(19L)?.get())
        winRTKeepAlive(cache)
        winRTKeepAlive(live)
    }

    @Test
    fun collection_notification_does_not_root_the_cache() {
        val abandoned = abandonCache()
        repeat(8) { GC.collect() }
        assertNull(abandoned.get())
    }

    @Test
    fun concurrent_publication_and_gc_preserve_live_identities() {
        val cache = RcwIdentityMap()
        val owners = List(4) { Any() }
        val workers = List(4) { Worker.start() }
        try {
            val jobs = workers.mapIndexed { index, worker ->
                worker.execute(TransferMode.SAFE, { State(cache, owners[index], index) }) { state ->
                    repeat(512) { iteration ->
                        val key = (state.index * 512 + iteration).toLong()
                        repeat(4) { assertNull(state.cache.reference(key)) }
                        assertNull(state.cache.compareAndPublish(key, null, state.owner, null))
                        // ComWrappers keeps live identities while GC reclaims
                        // abandoned ones. Mix both during growth and lock
                        // contention, including mutator-assisted cleanup.
                        state.cache.compareAndPublish(-key - 1L, null, Any(), null)
                        assertSame(state.owner, state.cache.reference(key)?.get())
                        if (iteration % 128 == 0) GC.collect()
                    }
                }
            }
            jobs.forEach { it.result }
        } finally {
            workers.forEach { it.requestTermination().result }
        }
        repeat(8) { GC.collect() }
        assertEquals(2048, cache.size)
        repeat(2048) { assertSame(owners[it / 512], cache.reference(it.toLong())?.get()) }
        winRTKeepAlive(owners)
    }

    @Test
    fun deleting_a_colliding_group_preserves_later_keys_and_leased_readers() {
        val cache = RcwIdentityMap()
        // Produce distinct keys with identical high hash bits and fingerprints.
        // Vary all home choices, including the lane reserved for the control
        // word. The inverse multiplier also makes zero a live identity.
        val keys = LongArray(96) { index ->
            val hash = index.toLong() or ((index % 8).toLong() shl 16)
            val mixed = hash * -1018231460777725123L
            mixed xor (mixed ushr 32)
        }
        val owners = List(keys.size) { Any() }
        val readers = keys.mapIndexed { index, key -> cache.put(key, owners[index]) }
        for (i in 0 until 64 step 2) assertSame(owners[i], cache.remove(keys[i]))
        repeat(3) { GC.collect() }
        for (i in keys.indices) {
            if (i < 64 && i % 2 == 0) {
                assertNull(readers[i].get())
                assertNull(cache.reference(keys[i]))
                assertNull(cache.compareAndPublish(keys[i], null, owners[i], null))
            } else {
                assertSame(owners[i], readers[i].get())
                assertSame(owners[i], cache.compareAndPublish(keys[i], null, Any(), null))
            }
        }
        assertEquals(keys.size, cache.size)
        for (i in keys.indices.reversed()) assertSame(owners[i], cache.remove(keys[i]))
        assertEquals(0, cache.size)
        winRTKeepAlive(owners)
    }


    @Test
    fun retired_hot_entries_cannot_read_reused_external_handles() {
        // ComWrappers cache removal must not let a previously captured hot entry
        // dereference freed handle storage or observe a replacement object's identity.
        val cache = RcwIdentityMap()
        val first = cache.put(1L, Unit)
        repeat(3) { assertSame(Unit, first.getHotValue()) }
        val target = Any()
        val replacement = cache.put(1L, target)
        assertNull(first.getHotValue())
        assertSame(target, replacement.getHotValue())
        assertSame(target, cache.remove(1L))
        assertNull(replacement.get())
        val cleared = cache.put(2L, Unit)
        cache.clear()
        assertNull(cleared.getHotValue())
        cache.clear()
    }

    @Test
    fun collecting_the_map_retires_entries_still_held_by_hot_readers() {
        val (cache, entry) = abandonCacheWithHotEntry()
        repeat(12) { GC.collect() }
        assertNull(cache.get())
        // Unit cannot be collected. A null result verifies storage retirement,
        // rather than merely observing collection of the weak target.
        assertNull(entry.getHotValue())
    }

    @Test
    fun reused_weak_entries_do_not_extend_the_targets_lifetime() {
        val cache = RcwIdentityMap()
        val entry = abandonReusedEntry(cache)
        repeat(12) { GC.collect() }
        assertNull(entry.getHotValue())
        assertEquals(0, cache.size)
        winRTKeepAlive(cache)
    }

    @Test
    fun concurrent_hot_reads_removal_and_collection_do_not_reuse_identities() {
        val cache = RcwIdentityMap()
        val readers = HotReaders()
        val workers = List(2) { Worker.start() }
        val jobs = workers.map { worker ->
            worker.execute(TransferMode.SAFE, { readers }) { shared ->
                shared.ready.fetchAndAdd(1)
                var reads = 0
                while (shared.stop.load() == 0) {
                    val entry = shared.entry.load()
                    val value = entry?.getHotValue() as? IdentityValue
                    if (value != null) assertEquals(entry.key, value.key)
                    reads++
                }
                reads
            }
        }
        try {
            val deadline = GetTickCount64() + 10_000uL
            while (readers.ready.load() != 2 && GetTickCount64() < deadline) Sleep(1u)
            assertEquals(2, readers.ready.load())
            repeat(8192) { index ->
                val key = index.toLong()
                val value = IdentityValue(key)
                val entry = cache.put(key, value)
                if (index % 2 != 0) repeat(3) { assertSame(value, entry.getHotValue()) }
                readers.entry.store(entry)
                if (index % 2 == 0) cache.remove(key) else cache.clear()
                if (index % 256 == 0) GC.collect()
                winRTKeepAlive(value)
            }
        } finally {
            readers.stop.store(1)
            workers.forEach { it.requestTermination().result }
            cache.clear()
        }
        jobs.forEach { assertTrue(it.result > 0) }
        assertNull(readers.entry.load()?.getHotValue())
    }

    private fun abandonEntries(cache: RcwIdentityMap) {
        repeat(2048) { cache.put(it.toLong(), Any()) }
    }

    private fun abandonCache(): WeakReference<RcwIdentityMap> {
        val cache = RcwIdentityMap()
        cache.put(1L, Unit)
        return WeakReference(cache)
    }

    private fun abandonCacheWithHotEntry(): Pair<WeakReference<RcwIdentityMap>, RcwIdentityReference> {
        val cache = RcwIdentityMap()
        val entry = cache.put(1L, Unit)
        repeat(3) { assertSame(Unit, entry.getHotValue()) }
        return WeakReference(cache) to entry
    }

    private fun abandonReusedEntry(cache: RcwIdentityMap): RcwIdentityReference {
        val value = Any()
        val entry = cache.put(1L, value)
        repeat(3) { assertSame(value, entry.getHotValue()) }
        return entry
    }

    private class IdentityValue(val key: Long)

    private class HotReaders {
        val ready = AtomicInt(0)
        val stop = AtomicInt(0)
        val entry = AtomicReference<RcwIdentityReference?>(null)
    }

    private class State(val cache: RcwIdentityMap, val owner: Any, val index: Int)
}
