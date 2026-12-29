package io.github.composefluent.winrt.runtime

import kotlin.test.*

@OptIn(InternalWinRTApi::class)
class WinUIXamlConnectionStateTest {
    @Test
    fun pending_add_and_completed_null_tokens_are_distinct_on_disconnect() {
        val state = WinUIXamlConnectionState()
        val calls = mutableListOf<String>()
        val remove: (String, Int?) -> Unit = { source, token -> calls += "$source/$token" }
        state.trackEvent(1, "first", null, remove)
        state.subscribeEvent(2, "second", Any(), false, false, remove) { _, _, _ ->
            state.disconnectAll()
            calls += "return"
            null
        }
        state.close()
        assertEquals(listOf("first/null", "return", "second/null"), calls)
    }

    @Test
    fun disconnect_revokes_all_selected_receivers_before_any_remover_even_on_failure() {
        val state = WinUIXamlConnectionState()
        val selected = mutableListOf<WinUIXamlEventTarget>()
        val removed = mutableListOf<Int>()
        val source = Any()
        val receiver = Any()
        lateinit var independent: WinUIXamlEventTarget
        state.subscribeEvent(2, source, receiver, false, false, { _, _: Int -> }) { _, _, target -> independent = target; 0 }
        for (token in 1..2) {
            state.subscribeEvent(1, source, receiver, false, token == 2, { publisher, id: Int ->
                assertSame(source, publisher)
                assertTrue(selected.all { it.detached })
                assertSame(receiver, independent.current())
                removed += id
                if (id == 2) error("failed")
            }) { _, _, target -> selected += target; token }
        }
        assertTrue(selected.all { it.current() === receiver })
        assertEquals("failed", assertFailsWith<IllegalStateException> { state.disconnect(1) }.message)
        assertEquals(listOf(2, 1), removed)
        assertTrue(selected.all { it.current() == null })
        assertFailsWith<IllegalStateException> {
            state.subscribeEvent(1, source, receiver, false, false, { _, _: Int -> }) { _, _, _ -> fail("add after failure") }
        }
        state.close()
        assertTrue(independent.detached)
    }

    @Test
    fun add_may_disconnect_or_close_before_returning_its_token() {
        for (permanent in listOf(false, true)) {
            val state = WinUIXamlConnectionState()
            val source = Any()
            val receiver = Any()
            val removed = mutableListOf<Int>()
            state.subscribeEvent(1, source, receiver, false, false, { _, id: Int -> removed += id }) { sender, page, target ->
                assertSame(source, sender)
                assertSame(receiver, page)
                assertSame(receiver, target.current())
                if (permanent) state.close() else state.disconnect(1)
                assertNull(target.current())
                47
            }
            state.close()
            assertEquals(listOf(47), removed)
        }
    }

    @Test
    fun failing_add_revokes_copied_callback_and_preserves_reentrant_replacement() {
        val state = WinUIXamlConnectionState()
        val receiver = Any()
        lateinit var stale: WinUIXamlEventTarget
        lateinit var live: WinUIXamlEventTarget
        val removed = mutableListOf<Int>()
        val remove = { _: Any, token: Int -> removed.add(token); Unit }
        val cause = IllegalStateException("add")
        assertSame(cause, assertFailsWith<IllegalStateException> {
            state.subscribeEvent(1, Any(), receiver, false, false, remove) { _, _, target ->
                stale = target
                state.subscribeEvent(1, Any(), receiver, false, false, remove) { _, _, next -> live = next; 9 }
                throw cause
            }
        })
        assertNull(stale.current())
        assertSame(receiver, live.current())
        state.disconnectAll()
        assertNull(live.current())
        assertEquals(listOf(9), removed)
    }

    @Test
    fun lifetime_seals_sibling_callbacks_before_releasing_resources_and_templates_match_identity() {
        data class Source(val id: Int)
        val first = Source(1)
        val second = Source(1)
        val state = WinUIXamlConnectionState()
        val lifetime = WinRTLifetime()
        lifetime.capture { registerWinUIXamlComponent(state, null) }
        val targets = mutableListOf<WinUIXamlEventTarget>()
        val removed = mutableListOf<Source>()
        for (publisher in listOf(first, second)) {
            state.subscribeEvent(3, publisher, this, true, false, { source, _: Int -> removed += source }) { _, _, target ->
                targets += target
                1
            }
        }
        state.disconnectTemplate(3, first)
        assertSame(first, removed.single())
        assertNull(targets.first().current())
        assertSame(this, targets.last().current())
        lifetime.onClose { assertNull(targets.last().current()) }
        lifetime.close()
        assertSame(second, removed.last())
        assertTrue(targets.all { it.detached })
    }

    @Test
    fun repeated_template_ids_reconnect_by_publisher_identity_and_retire_together() {
        data class Publisher(val id: Int)
        val left = Publisher(1)
        val right = Publisher(1)
        val connections = WinUIXamlConnectionState()
        val owner = WinRTLifetime()
        owner.capture { registerWinUIXamlComponent(connections, null) }
        val removed = mutableListOf<Int>()
        fun add(source: Publisher, token: Int) {
            connections.trackTemplateEvent(3, source, token) { _, stored -> removed += stored }
        }
        add(left, 1)
        add(right, 2)
        add(left, 3)
        connections.disconnectTemplate(3, left)
        assertEquals(listOf(3, 1), removed)
        add(left, 4)
        connections.disconnect(3)
        assertEquals(listOf(3, 1), removed)
        owner.close()
        add(right, 5)
        assertEquals(listOf(3, 1, 4, 2, 5), removed)
        assertNotSame(left, right)
    }

    @Test
    fun closing_during_a_failing_removal_seals_both_pending_and_attached_slots() {
        for (pending in listOf(false, true)) {
            val state = WinUIXamlConnectionState()
            val cause = IllegalStateException("remove")
            val removed = mutableListOf<Int>()
            val remove: (String, Int) -> Unit = { _, token ->
                removed += token
                state.close()
                throw cause
            }
            state.trackEvent(2, "other", 2) { _, token -> removed += token }
            val error = assertFailsWith<IllegalStateException> {
                if (pending) {
                    state.subscribeEvent(1, "first", Any(), false, false, remove) { _, _, _ ->
                        state.disconnect(1)
                        1
                    }
                } else {
                    state.trackEvent(1, "first", 1, remove)
                    state.disconnect(1)
                }
            }
            assertSame(cause, error)
            assertFalse(state.acceptConnection(null))
            state.trackEvent(3, "late", 3) { _, token -> removed += token }
            state.close()
            assertEquals(listOf(1, 2, 3), removed)
        }
    }

    @Test
    fun earlier_disconnect_failure_does_not_strand_other_slots_at_permanent_exit() {
        val state = WinUIXamlConnectionState()
        val removed = mutableListOf<Int>()
        state.trackEvent(1, Any(), 1) { _, _ -> error("removal") }
        state.trackEvent(2, Any(), 2) { _, token -> removed += token }
        assertFailsWith<IllegalStateException> { state.disconnect(1) }
        state.close()
        state.close()
        assertEquals(listOf(2), removed)
    }

    @Test
    fun disconnect_pairs_original_sources_and_tokens_without_affecting_other_slots() {
        // CsWinRT EventSource.Unsubscribe passes the token captured by Subscribe.
        val state = WinUIXamlConnectionState()
        val first = Any()
        val second = Any()
        val removed = mutableListOf<Pair<Any, Long>>()
        state.trackEvent(1, first, 7L) { source, token -> removed += source to token }
        state.trackEvent(2, second, 8L) { source, token -> removed += source to token }
        state.trackEvent(1, first, 9L) { source, token -> removed += source to token }
        state.disconnect(1)
        assertEquals(listOf(first to 9L, first to 7L), removed)
        state.disconnect(1)
        state.disconnectAll()
        assertEquals(listOf(first to 9L, first to 7L, second to 8L), removed)
    }

    @Test
    fun removal_failure_cleans_remaining_subscriptions_and_blocks_reconnection() {
        val state = WinUIXamlConnectionState()
        val cause = IllegalStateException("remove failed")
        var cleaned = 0
        state.trackEvent(1, Any(), 1) { _, _ -> cleaned++ }
        state.trackEvent(1, Any(), 2) { _, _ -> throw cause }
        assertSame(cause, assertFailsWith<IllegalStateException> { state.disconnect(1) })
        assertEquals(1, cleaned)
        assertSame(cause, assertFailsWith<IllegalStateException> { state.disconnect(1) }.cause)
        assertSame(cause, assertFailsWith<IllegalStateException> {
            state.trackEvent(1, Any(), 3) { _, _ -> cleaned++ }
        }.cause)
        assertEquals(2, cleaned)
    }
}
