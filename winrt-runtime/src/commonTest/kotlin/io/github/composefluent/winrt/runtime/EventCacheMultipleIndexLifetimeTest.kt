package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame

class EventCacheMultipleIndexLifetimeTest {
    @Test
    fun resizing_and_removing_publishers_preserves_each_live_subscription() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            val owners = mutableListOf<ComObjectReference>()
            val states = mutableListOf<State>()
            try {
                repeat(64) {
                    val owner = WinRTRuntime.activateInstance("Windows.Data.Json.JsonObject").getOrThrow()
                    owners += owner
                    val state = State(owner.pointer.asRawAddress(), 41)
                    states += state
                    EventSourceCache.create(owner, 41, state.getWeakReferenceForCache())
                }
                for (i in owners.indices step 2) states[i].close()
                owners.forEachIndexed { i, owner ->
                    val expected = if (i % 2 == 0) null else states[i].getWeakReferenceForCache()
                    assertSame(expected, EventSourceCache.getState(owner, 41))
                }
                EventSourceCache.clearForTests()
                owners.forEach { assertNull(EventSourceCache.getState(it, 41)) }
            } finally {
                states.forEach { it.close() }
                owners.forEach { it.close() }
            }
        }
    }

    @Test
    fun late_admission_with_a_known_publisher_preserves_the_replacement() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.activateInstance("Windows.Data.Json.JsonObject").getOrThrow().use { owner ->
                val pointer = owner.pointer.asRawAddress()
                State(pointer, 41).use { anchor ->
                    State(pointer, 42).use { old ->
                        State(pointer, 42).use { replacement ->
                            EventSourceCache.create(owner, 41, anchor.getWeakReferenceForCache())
                            lateinit var publisher: EventSourceCache.CacheEntry
                            assertNull(EventSourceCache.getState(owner, 42) { publisher = it })
                            old.close()
                            kotlin.test.assertTrue(old.getWeakReferenceForCache().disposed)
                            val current = replacement.getWeakReferenceForCache()
                            EventSourceCache.create(owner, 42, current, publisher)
                            EventSourceCache.create(owner, 42, old.getWeakReferenceForCache(), publisher)
                            assertSame(current, EventSourceCache.getState(owner, 42))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun replacing_and_removing_one_event_preserves_other_published_indices() {
        // C++/WinRT's weak event owner does not require an eager dictionary.
        // Compact Kotlin storage must still preserve independent event tokens
        // and reject stale state cleanup after another wrapper replaces it.
        if (!PlatformRuntime.isWindows) return
        EventSourceCache.clearForTests()
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.activateInstance("Windows.Data.Json.JsonObject").getOrThrow().use { owner ->
                val first = State(owner.pointer.asRawAddress(), 41)
                val oldSecond = State(owner.pointer.asRawAddress(), 42)
                val second = State(owner.pointer.asRawAddress(), 42)
                val third = State(owner.pointer.asRawAddress(), 43)
                val replacementFirst = State(owner.pointer.asRawAddress(), 41)
                val later = State(owner.pointer.asRawAddress(), 44)
                val states = listOf(first, oldSecond, second, third, replacementFirst, later)
                fun publish(index: Int, state: State) =
                    EventSourceCache.create(owner, index, state.getWeakReferenceForCache())
                fun expect(index: Int, state: State) =
                    assertSame(state.getWeakReferenceForCache(), EventSourceCache.getState(owner, index))
                try {
                    publish(41, first)
                    publish(42, oldSecond)
                    expect(41, first)
                    expect(42, oldSecond)
                    publish(42, second)
                    oldSecond.close()
                    expect(42, second)
                    first.close()
                    assertNull(EventSourceCache.getState(owner, 41))
                    expect(42, second)
                    publish(43, third)
                    publish(41, replacementFirst)
                    expect(41, replacementFirst)
                    expect(43, third)
                    second.close()
                    assertNull(EventSourceCache.getState(owner, 42))
                    expect(41, replacementFirst)
                    expect(43, third)
                    replacementFirst.close()
                    expect(43, third)
                    third.close()
                    assertNull(EventSourceCache.getState(owner, 41))
                    assertNull(EventSourceCache.getState(owner, 43))
                    publish(44, later)
                    expect(44, later)
                    later.close()
                    assertNull(EventSourceCache.getState(owner, 44))
                } finally {
                    states.forEach(State::close)
                    EventSourceCache.clearForTests()
                }
            }
        }
    }

    @Test
    fun retiring_an_old_delegate_with_another_target_preserves_the_new_subscription() {
        // CsWinRT removes the exact weak registration. An old delegate may receive
        // a projected target that is distinct from the state which installed it.
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.activateInstance("Windows.Data.Json.JsonObject").getOrThrow().use { owner ->
                val pointer = owner.pointer.asRawAddress()
                State(pointer, 51).use { original ->
                    State(pointer, 51).use { current ->
                        val old = original.getWeakReferenceForCache()
                        val replacement = current.getWeakReferenceForCache()
                        EventSourceCache.create(owner, 51, old)
                        EventSourceCache.create(owner, 51, replacement)
                        old(current)
                        assertSame(replacement, EventSourceCache.getState(owner, 51))
                        assertSame(current, replacement.get())
                        replacement(current)
                        assertNull(EventSourceCache.getState(owner, 51))
                    }
                }
            }
        }
    }

    @Test
    fun removing_the_last_event_invalidates_a_publisher_seen_before_native_add() {
        // A native add can reenter and remove the earlier token before it returns.
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.activateInstance("Windows.Data.Json.JsonObject").getOrThrow().use { owner ->
                val pointer = owner.pointer.asRawAddress()
                State(pointer, 61).use { first ->
                    State(pointer, 62).use { next ->
                        State(pointer, 63).use { other ->
                            val old = first.getWeakReferenceForCache()
                            val second = next.getWeakReferenceForCache()
                            val third = other.getWeakReferenceForCache()
                            EventSourceCache.create(owner, 61, old)
                            lateinit var previous: EventSourceCache.CacheEntry
                            assertNull(EventSourceCache.getState(owner, 62) { previous = it })
                            first.close()
                            EventSourceCache.create(owner, 63, third)
                            EventSourceCache.create(owner, 62, second, previous)
                            old(null)
                            assertSame(second, EventSourceCache.getState(owner, 62))
                            assertSame(third, EventSourceCache.getState(owner, 63))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun explicitly_published_key_survives_promotion_and_cleanup_of_another_index() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.activateInstance("Windows.Data.Json.JsonObject").getOrThrow().use { owner ->
                val pointer = owner.pointer.asRawAddress()
                State(pointer, 81).use { first ->
                    State(pointer, 82).use { second ->
                        State(pointer, 83).use { replacement ->
                            val firstRef = first.getWeakReferenceForCache()
                            val secondRef = second.getWeakReferenceForCache()
                            val replacementRef = replacement.getWeakReferenceForCache()
                            EventSourceCache.create(owner, 81, firstRef)
                            EventSourceCache.create(owner, 82, secondRef)
                            EventSourceCache.create(owner, 82, replacementRef)
                            EventSourceCache.remove(PlatformAbi.pointerKey(pointer), 82, secondRef)
                            assertSame(replacementRef, EventSourceCache.getState(owner, 82))
                            assertNull(EventSourceCache.getState(owner, 83))
                            EventSourceCache.create(owner, 82, secondRef)
                            assertSame(secondRef, EventSourceCache.getState(owner, 82))
                            // A custom state factory can supply a cleanup index different from its event.
                            EventSourceCache.create(owner, 83, secondRef)
                            assertSame(firstRef, EventSourceCache.getState(owner, 81))
                            assertSame(secondRef, EventSourceCache.getState(owner, 82))
                            assertSame(secondRef, EventSourceCache.getState(owner, 83))
                            EventSourceCache.create(owner, 83, replacementRef)
                            second.close()
                            assertNull(EventSourceCache.getState(owner, 82))
                            assertSame(replacementRef, EventSourceCache.getState(owner, 83))
                            EventSourceCache.remove(PlatformAbi.pointerKey(pointer), 83, secondRef)
                            assertSame(replacementRef, EventSourceCache.getState(owner, 83))
                        }
                    }
                }
            }
        }
    }

    private class State(pointer: RawAddress, index: Int) : EventSourceState<() -> Unit>(pointer, index) {
        override fun createEventInvoke(): () -> Unit = {}
    }
}
