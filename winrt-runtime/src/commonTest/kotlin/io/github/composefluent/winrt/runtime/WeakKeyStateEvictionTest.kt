package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

class WeakKeyStateEvictionTest {
    @Test
    fun clear_detaches_old_entries_before_reentrant_publication() {
        val key = Any()
        val released = mutableListOf<String>()
        lateinit var cache: WeakKeyStateMap<Any, String>
        cache = WeakKeyStateMap { value ->
            released += value
            if (value == "old") assertEquals("new", cache.getOrPut(key) { "new" })
        }
        cache.getOrPut(key) { "old" }
        cache.clear()
        assertEquals("new", cache[key])
        assertEquals("new", cache.remove(key))
        assertNull(cache[key])
        assertEquals(listOf("old", "new"), released)
    }

    @Test
    fun clear_attempts_every_release_and_suppresses_subsequent_failures() {
        val keys = List(4) { Any() }
        val failures = keys.indices.map { IllegalStateException("release $it") }
        val attempted = mutableListOf<Int>()
        val cache = WeakKeyStateMap<Any, Int> {
            attempted += it
            throw failures[it]
        }
        keys.forEachIndexed { index, key -> cache.getOrPut(key) { index } }
        val first = assertFailsWith<IllegalStateException> { cache.clear() }
        assertEquals(keys.indices.toList(), attempted.sorted())
        assertSame(failures[attempted.first()], first)
        assertEquals(attempted.drop(1).map { failures[it] }, first.suppressedExceptions)
        keys.forEach { assertNull(cache[it]) }
        cache.clear()
    }

    @Test
    fun removal_releases_the_lock_before_another_thread_publishes() = runBlocking {
        val key = Any()
        val start = CompletableDeferred<Unit>()
        lateinit var cache: WeakKeyStateMap<Any, String>
        val replacement = async(Dispatchers.Default) {
            start.await()
            cache.getOrPut(key) { "new" }
        }
        cache = WeakKeyStateMap { value ->
            if (value == "old") {
                start.complete(Unit)
                assertEquals("new", runBlocking { withTimeout(5000) { replacement.await() } })
            }
        }
        cache.getOrPut(key) { "old" }
        assertEquals("old", cache.remove(key))
        assertEquals("new", cache.remove(key))
    }

    @Test
    fun a_failing_factory_keeps_its_primary_error_when_nested_eviction_also_fails() {
        val existing = Any()
        val primary = IllegalArgumentException("factory")
        val cleanup = IllegalStateException("release")
        val cache = WeakKeyStateMap<Any, Int> { throw cleanup }
        cache.getOrPut(existing) { 1 }
        val error = assertFailsWith<IllegalArgumentException> {
            cache.getOrPut(Any()) {
                cache.remove(existing)
                throw primary
            }
        }
        assertSame(primary, error)
        assertSame(cleanup, error.suppressedExceptions.single())
        assertNull(cache[existing])
    }
}
