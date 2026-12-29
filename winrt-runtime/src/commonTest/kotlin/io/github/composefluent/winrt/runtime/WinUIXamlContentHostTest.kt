package io.github.composefluent.winrt.runtime

import kotlin.test.*
import windows.foundation.EventHandler
import windows.foundation.EventRegistrationToken

class WinUIXamlContentHostTest {
    @Test
    fun late_frame_and_dispatch_callbacks_cannot_consume_a_later_generation() {
        val callbacks = mutableListOf<EventHandler<Any?>>()
        val removed = mutableListOf<Long>()
        val rendering = WinRTEvent<EventHandler<Any?>>(
            { callbacks += it; EventRegistrationToken(callbacks.size.toLong()) },
            { removed += it.value },
        )
        val queued = mutableListOf<() -> Unit>()
        val released = mutableListOf<Int>()
        val host = WinUIXamlContentHost<Any>({ null }, {}, { queued += it; true }, rendering) { _, signal ->
            signal()
            AutoCloseable {}
        }
        fun visit(id: Int) = host.replace { onClose { released += id }; Any() }
        visit(1)
        visit(2)
        callbacks.single().invoke(null, null)
        queued.single()()
        visit(3)
        callbacks.first().invoke(null, null)
        assertEquals(listOf(1L), removed)
        assertEquals(1, queued.size)
        callbacks.last().invoke(null, null)
        queued.first()()
        assertEquals(listOf(1), released)
        queued.last()()
        assertEquals(listOf(1, 2), released)
        host.close()
        assertEquals(listOf(1L, 2L), removed)
        assertEquals(listOf(1, 2, 3), released)
    }

    @Test
    fun synchronous_frame_during_subscription_is_unhooked_after_publication() {
        val queue = mutableListOf<() -> Unit>()
        var removals = 0
        var releases = 0
        val rendering = WinRTEvent<EventHandler<Any?>>(
            { it.invoke(null, null); EventRegistrationToken(1L) },
            { removals++ },
        )
        val host = WinUIXamlContentHost<Any>({ null }, {}, { queue += it; true }, rendering) { _, signal ->
            signal()
            AutoCloseable {}
        }
        host.replace { onClose { releases++ }; Any() }
        host.replace { Any() }
        assertEquals(1, removals)
        assertEquals(0, releases)
        queue.single()()
        assertEquals(1, releases)
        host.close()
        assertEquals(1, removals)
    }

    @Test
    fun descendant_unloads_precede_release_and_detaches_after_render_wait_for_the_next_frame() {
        var nextToken = 0L
        val frames = mutableMapOf<Long, EventHandler<Any?>>()
        val rendering = WinRTEvent<EventHandler<Any?>>(
            subscribe = { frames[++nextToken] = it; EventRegistrationToken(nextToken) },
            unsubscribe = { checkNotNull(frames.remove(it.value)) },
        )
        val unloads = mutableMapOf<Any, () -> Unit>()
        val queue = mutableListOf<() -> Unit>()
        val removed = mutableListOf<Int>()
        val host = WinUIXamlContentHost<Any>({ null }, {}, { queue += it; true }, rendering) { root, notify ->
            unloads[root] = notify
            AutoCloseable { unloads.remove(root) }
        }
        fun visit(id: Int) = host.replace { onClose { removed += id }; Any() }
        val first = visit(1)
        val second = visit(2)
        val third = visit(3)
        assertTrue(frames.isEmpty())
        unloads.getValue(first)()
        assertTrue(queue.isEmpty())
        frames.values.single().invoke(null, null)
        assertTrue(frames.isEmpty())
        unloads.getValue(second)()
        queue.removeAt(0)()
        assertEquals(listOf(1), removed)
        visit(4)
        unloads.getValue(third)()
        frames.values.single().invoke(null, null)
        queue.removeAt(0)()
        assertEquals(listOf(1, 2, 3), removed)
        val fourth = host.content
        visit(5)
        unloads.getValue(checkNotNull(fourth))()
        assertEquals(1, frames.size)
        host.close()
        assertTrue(frames.isEmpty())
        assertTrue(unloads.isEmpty())
        assertEquals(listOf(1, 2, 3, 4, 5), removed)
    }

    @Test
    fun failed_render_subscription_falls_back_to_the_dispatcher_without_losing_the_error() {
        val failure = IllegalStateException("no rendering")
        val rendering = WinRTEvent<EventHandler<Any?>>({ throw failure }, {})
        var release: (() -> Unit)? = null
        lateinit var unload: () -> Unit
        val host = WinUIXamlContentHost<Any>({ null }, {}, { release = it; true }, rendering) { _, signal ->
            unload = signal
            AutoCloseable {}
        }
        var closed = false
        host.replace { onClose { closed = true }; Any() }
        val active = host.replace { Any() }
        assertSame(failure, assertFailsWith<IllegalStateException> { unload() })
        assertFalse(closed)
        checkNotNull(release)()
        assertSame(active, host.content)
        assertTrue(closed)
        host.close()
    }

    @Test
    fun retirements_wait_for_their_own_unload_and_run_after_the_event() {
        val callbacks = mutableMapOf<Any, () -> Unit>()
        val queue = mutableListOf<() -> Unit>()
        val removed = mutableListOf<Int>()
        val host = WinUIXamlContentHost<Any>({ null }, {}, { queue += it; true }) { root, signal ->
            callbacks[root] = signal
            AutoCloseable { assertSame(signal, callbacks.remove(root)) }
        }
        fun visit(id: Int) = host.replace { onClose { removed += id }; Any() }
        val a = visit(1)
        val b = visit(2)
        val c = visit(3)
        assertTrue(queue.isEmpty())
        callbacks.getValue(b)()
        callbacks.getValue(b)()
        assertTrue(removed.isEmpty())
        visit(4)
        queue.removeAt(0)()
        assertEquals(listOf(2), removed)
        callbacks.getValue(a)()
        queue.removeAt(0)()
        assertEquals(listOf(2, 1), removed)
        callbacks.getValue(c)()
        host.close()
        assertTrue(callbacks.isEmpty())
        assertEquals(listOf(2, 1, 3, 4), removed)
        queue.single()()
        assertEquals(4, removed.size)
    }

    @Test
    fun rollback_disarms_the_listener_and_ignores_late_signals_from_the_previous_attempt() {
        val removed = mutableListOf<Int>()
        val signals = mutableListOf<() -> Unit>()
        var detached = 0
        var fail = false
        var current: Any? = null
        val host = WinUIXamlContentHost<Any>({ current }, {
            check(!fail)
            current = it
        }, { false }) { _, signal ->
            signals += signal
            AutoCloseable { detached++ }
        }
        fun visit(id: Int) = host.replace { onClose { removed += id }; Any() }
        val a = visit(1)
        fail = true
        assertFailsWith<IllegalStateException> { visit(2) }
        assertSame(a, host.content)
        assertEquals(1, detached)
        fail = false
        visit(3)
        signals.first()()
        assertEquals(listOf(2), removed)
        signals.last()()
        assertEquals(listOf(2, 1), removed)
        host.close()
        assertEquals(2, detached)
    }

    @Test
    fun never_loaded_roots_and_synchronous_unload_are_released_after_commit_only() {
        var signal: (() -> Unit)? = null
        val removed = mutableListOf<Int>()
        var loaded = false
        var insideInstall = false
        val host = WinUIXamlContentHost<Any>({ null }, {
            insideInstall = true
            signal?.invoke()
            insideInstall = false
        }, { false }) { _, notify ->
            if (!loaded) null else {
                signal = notify
                AutoCloseable { signal = null }
            }
        }
        fun visit(id: Int) = host.replace { onClose { assertFalse(insideInstall); removed += id }; Any() }
        visit(1)
        visit(2)
        assertEquals(listOf(1), removed)
        loaded = true
        visit(3)
        assertNull(signal)
        assertEquals(listOf(1, 2), removed)
        host.close()
    }

    @Test
    fun consecutive_replacements_release_only_retired_generations_at_a_safe_point() {
        val queue = mutableListOf<() -> Unit>()
        val retired = mutableListOf<Int>()
        var mounted: Any? = null
        val host = WinUIXamlContentHost<Any>({ fail("unexpected read") }, { mounted = it }, { queue += it; true })
        fun visit(id: Int) = host.replace { onClose { retired += id }; Any() }
        val first = visit(1)
        mounted = null
        mounted = first
        assertSame(first, host.content)
        visit(2)
        assertFailsWith<IllegalStateException> { host.replace { first } }
        val third = visit(3)
        assertSame(third, mounted)
        assertTrue(retired.isEmpty())
        assertEquals(1, queue.size)
        queue.removeAt(0)()
        assertEquals(listOf(1, 2), retired)
        assertSame(third, host.content)
        visit(4)
        host.close()
        host.close()
        queue.single()()
        assertNull(host.content)
        assertEquals(listOf(1, 2, 3, 4), retired)
        assertFailsWith<IllegalStateException> { visit(5) }
    }

    @Test
    fun failed_install_rolls_back_only_unmounted_content_even_if_dispatch_is_refused() {
        var mounted: Any? = null
        val retired = mutableListOf<Int>()
        val failure = IllegalArgumentException("setter")
        var failBefore = false
        var failAfter = false
        val host = WinUIXamlContentHost<Any>(
            readContent = { mounted },
            install = {
                if (failBefore) throw failure
                mounted = it
                if (failAfter) throw failure
            },
            enqueue = { false },
        )
        fun visit(id: Int) = host.replace { onClose { retired += id }; Any() }
        val original = visit(1)
        failBefore = true
        assertSame(failure, assertFailsWith<IllegalArgumentException> { visit(2) })
        assertSame(original, host.content)
        assertEquals(listOf(2), retired)
        failBefore = false
        failAfter = true
        assertSame(failure, assertFailsWith<IllegalArgumentException> { visit(3) })
        assertNotSame(original, host.content)
        assertSame(mounted, host.content)
        assertEquals(listOf(2, 1), retired)
        host.close()
        assertEquals(listOf(2, 1, 3), retired)
    }

    @Test
    fun throwing_setter_that_cleared_the_slot_releases_both_lifetimes() {
        val removed = mutableListOf<Int>()
        var clear = false
        var mounted: Any? = null
        val host = WinUIXamlContentHost<Any>({ mounted }, {
            mounted = if (clear) null else it
            check(!clear)
        }, { false })
        host.replace { onClose { removed += 1 }; Any() }
        clear = true
        assertFailsWith<IllegalStateException> { host.replace { onClose { removed += 2 }; Any() } }
        assertNull(host.content)
        assertEquals(listOf(2, 1), removed)
        host.close()
    }

    @Test
    fun reentrant_close_during_install_drains_both_owners_and_blocks_nested_replacement() {
        var closeDuringInstall = false
        val retired = mutableListOf<Int>()
        lateinit var host: WinUIXamlContentHost<Any>
        host = WinUIXamlContentHost({ null }, {
            assertFailsWith<IllegalStateException> { host.replace { fail("nested construction") } }
            if (closeDuringInstall) host.close()
        }, { fail("no dispatch on close") })
        host.replace { onClose { retired += 1 }; Any() }
        closeDuringInstall = true
        assertFailsWith<IllegalStateException> { host.replace { onClose { retired += 2 }; Any() } }
        assertEquals(listOf(1, 2), retired)
        assertNull(host.content)
    }

    @Test
    fun failing_dispatch_and_cleanup_do_not_lose_committed_content_or_pending_releases() {
        val dispatch = IllegalArgumentException("queue")
        val cleanup = IllegalStateException("cleanup")
        val host = WinUIXamlContentHost<Any>({ null }, {}, { throw dispatch })
        host.replace { onClose { throw cleanup }; Any() }
        val next = Any()
        assertSame(dispatch, assertFailsWith<IllegalArgumentException> { host.replace { next } })
        assertSame(next, host.content)
        assertSame(cleanup, dispatch.suppressedExceptions.single())
        host.close()
    }
}
