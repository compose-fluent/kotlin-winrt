package io.github.composefluent.winrt.runtime

import kotlin.test.*

class WinUIXamlConnectionStateTest {
    @OptIn(InternalWinRTApi::class)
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
