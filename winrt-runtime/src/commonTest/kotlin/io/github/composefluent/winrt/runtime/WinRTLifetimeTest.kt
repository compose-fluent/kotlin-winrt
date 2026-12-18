@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.*

class WinRTLifetimeTest {
    @Test
    fun synchronous_capture_is_nested_isolated_and_restored_after_failure() {
        val owner = WinRTLifetime()
        val nested = WinRTLifetime()
        val order = mutableListOf<Int>()
        assertNull(WinRTLifetime.current)
        owner.capture {
            assertSame(owner, WinRTLifetime.current)
            onClose { assertNull(WinRTLifetime.current); order.add(1) }
            own(nested)
            assertFailsWith<IllegalArgumentException> {
                nested.capture {
                    assertSame(nested, WinRTLifetime.current)
                    onClose { order.add(2) }
                    WinRTLifetime.withoutCapture {
                        assertNull(WinRTLifetime.current)
                        throw IllegalArgumentException()
                    }
                }
            }
            assertSame(owner, WinRTLifetime.current)
            onClose { order.add(3); close(); onClose { order.add(4) } }
        }
        assertNull(WinRTLifetime.current)
        owner.close()
        owner.close()
        assertTrue(nested.isClosed)
        assertEquals(listOf(3, 4, 2, 1), order)
        assertFailsWith<IllegalStateException> { owner.capture { fail("unreachable") } }
    }

    @Test
    fun different_thread_neither_inherits_nor_releases_the_owner() {
        val owner = WinRTLifetime()
        owner.capture {
            runBlocking {
                withContext(Dispatchers.Default) {
                    assertNull(WinRTLifetime.current)
                    assertFailsWith<IllegalStateException> { owner.close() }
                    assertFailsWith<IllegalStateException> { owner.onClose {} }
                }
            }
        }
        assertFalse(owner.isClosed)
        owner.close()
    }

    @Test
    fun load_failure_drains_all_nested_components_and_preserves_the_original_exception() {
        val host = WinUIXamlContentHost<Any>({ null }, { error("not mounted") }, { false })
        val original = IllegalArgumentException("load")
        val cleanup1 = IllegalStateException("lifecycle")
        val cleanup2 = IllegalStateException("event")
        val calls = mutableListOf<String>()
        val connections = WinUIXamlConnectionState()
        val state = WinUIXamlBindingState()
        val cause = assertFailsWith<IllegalArgumentException> {
            host.replace {
                val child = WinUIXamlConnectionState()
                registerWinUIXamlComponent(child, null)
                child.trackEvent(1, "child", 1) { source, _ -> calls.add(source) }
                registerWinUIXamlComponent(connections, state)
                connections.trackEvent(1, "event", 2) { source, _ -> calls.add(source); throw cleanup2 }
                state.initialize {
                    state.trackEvent("tracking", 3) { source, _ -> calls.add(source) }
                    state.eventConnections.trackEvent(1, "binding", 4) { source, _ -> calls.add(source) }
                }
                trackWinUIXamlLifecycleEvent("lifecycle", 5) { source, _ -> calls.add(source); throw cleanup1 }
                throw original
            }
        }
        assertSame(original, cause)
        assertSame(cleanup1, cause.suppressedExceptions.single())
        assertSame(cleanup2, cleanup1.suppressedExceptions.single())
        assertEquals(listOf("lifecycle", "tracking", "binding", "event", "child"), calls)
        assertNull(host.content)
        assertNull(WinRTLifetime.current)
        state.initialize { fail() }
        state.updateAll { fail() }
        state.updatePhase(1) { fail() }
        connections.trackEvent(1, "late", 6) { source, _ -> calls.add(source) }
        state.eventConnections.trackEvent(2, "late binding", 7) { source, _ -> calls.add(source) }
        assertEquals(listOf("late", "late binding"), calls.takeLast(2))
        host.close()
    }

    @Test
    fun permanent_exit_and_reconnect_are_distinct_even_during_cleanup() {
        val owner = WinRTLifetime()
        val state = WinUIXamlBindingState()
        val connections = WinUIXamlConnectionState()
        val removed = mutableListOf<Int>()
        owner.capture { registerWinUIXamlComponent(connections, state) }
        state.initialize { state.trackEvent("target", 1) { _, token -> removed += token } }
        state.stopTracking()
        state.initialize { state.trackEvent("target", 2) { _, token -> removed += token } }
        state.defer(1, "a") { owner.close() }
        state.defer(1, "b") { fail("deferred assignment after retirement") }
        connections.trackEvent(1, "first", 3) { _, token ->
            removed += token
            connections.trackEvent(1, "second", 4) { _, late -> removed += late }
        }
        state.connected(1)
        state.close()
        connections.close()
        assertEquals(listOf(1, 2, 3, 4), removed)
    }
}
