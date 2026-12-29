package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import windows.foundation.EventRegistrationToken

/** Kotlin token bookkeeping around CsWinRT EventSource's subscribe/unsubscribe contract. */
class WinRTEventTest {
    @Test
    fun table_facade_and_direct_calls_share_lifo_registrations() {
        val table = EventRegistrationTokenTable.create<String>()
        val first = table.addEventHandler("same")
        val event = winRTAuthoredTableEvent(table, this)
        val second = event.add("same")
        event -= "same"
        assertEquals(null, table.removeEventHandler(second))
        assertEquals("same", table.removeEventHandler(first))
        event.remove(table.addEventHandler("direct"))
        assertFalse(event.remove("direct"))
    }

    @Test
    fun table_equality_cannot_claim_a_reentrant_replacement() {
        class Handler(val id: Int, val onCompare: () -> Unit = {}) {
            override fun hashCode() = id
            override fun equals(other: Any?): Boolean {
                onCompare()
                return other is Handler && other.id == id
            }
        }
        for (count in 1..4) {
            val table = EventRegistrationTokenTable.create<Handler>()
            val event = winRTAuthoredTableEvent(table, this)
            val original = Handler(1)
            repeat(count - 1) { event += Handler(1) }
            val token = table.addEventHandler(original)
            var comparisons = 0
            assertFalse(event.remove(Handler(1) {
                comparisons++
                event.remove(token)
                event += original
            }))
            assertEquals(1, comparisons)
            val remaining = mutableListOf<Handler>()
            table.forEachHandler { remaining += it }
            assertEquals(count, remaining.size)
            assertTrue(remaining.last() === original)
            assertTrue(event.remove(Handler(1)))
            table.forEachHandler { assertTrue(it !== original) }
        }
    }

    @Test
    fun table_comparison_can_promote_to_dictionary_without_losing_the_original_match() {
        val table = EventRegistrationTokenTable.create<Any>()
        val event = winRTAuthoredTableEvent(table, this)
        val original = Any()
        val token = event.add(original)
        val probe = object {
            override fun hashCode(): Int = error("No hash lookup needed")
            override fun equals(other: Any?): Boolean {
                event += original
                table.addEventHandler("third")
                return other === original
            }
        }
        assertTrue(event.remove(probe))
        assertEquals(null, table.removeEventHandler(token))
        val remaining = mutableListOf<Any>()
        table.forEachHandler { remaining += it }
        assertEquals(listOf(original, "third"), remaining)
    }

    @Test
    fun removing_by_handler_returns_the_original_custom_token() {
        val issued = EventRegistrationToken(Long.MIN_VALUE)
        val event = WinRTEvent<String>({ issued }, { assertTrue(it === issued) })
        assertTrue(event.add("first") === issued)
        assertTrue(event.remove("first"))
    }

    @Test
    fun first_token_accepts_every_bit_pattern_including_reentrant_reuse() {
        for (bits in listOf(0L, Long.MIN_VALUE, -1L, Long.MAX_VALUE)) {
            val removed = mutableListOf<Long>()
            lateinit var event: WinRTEvent<String>
            event = WinRTEvent({ handler ->
                if (handler == "outer") {
                    event.add("inner")
                    assertTrue(event.remove("inner"))
                }
                EventRegistrationToken(bits)
            }, { removed += it.value })
            assertEquals(bits, event.add("outer").value)
            assertTrue(event.remove("outer"))
            assertFalse(event.remove("inner"))
            assertFalse(event.remove("outer"))
            assertEquals(if (bits == 0L) emptyList() else listOf(bits, bits), removed)
        }
    }

    @Test
    fun identity_handlers_keep_order_across_removal_refill_and_promotion() {
        val descriptor = WinRTDelegateDescriptor(Guid("397dc211-1ac5-4e36-a603-87a4728a017d"), emptyList())
        val first = adaptWinRTEventHandler<Int>({ _: Any?, _: Int -> Unit }, descriptor)
        val second = adaptWinRTTypedEventHandler<String, Int>({ _: String, _: Int -> Unit }, descriptor)
        var next = 0L
        val removed = mutableListOf<Long>()
        val event = WinRTEvent<Any>({ EventRegistrationToken(++next) }, { removed += it.value })
        event.add(first)
        val middle = event.add(second)
        event.add(first)
        event.add(second)
        event.remove(middle)
        assertTrue(event.remove(first))
        event.add(first)
        event.add(second)
        event.add(first)
        repeat(3) { assertTrue(event.remove(first)) }
        assertFalse(event.remove(first))
        repeat(2) { assertTrue(event.remove(second)) }
        assertFalse(event.remove(second))
        assertEquals(listOf(2L, 3L, 7L, 5L, 1L, 6L, 4L), removed)
    }

    @Test
    fun token_removal_before_first_handler_lookup_survives_reentrant_hashing() {
        val descriptor = WinRTDelegateDescriptor(Guid("397dc211-1ac5-4e36-a603-87a4728a017d"), emptyList())
        val handler = adaptWinRTEventHandler<Int>({ _: Any?, _: Int -> Unit }, descriptor)
        var next = 0L
        val removed = mutableListOf<Long>()
        val event = WinRTEvent<Any>({ EventRegistrationToken(++next) }, { removed += it.value })
        event.add(handler)
        val middle = event.add(handler)
        event.add(handler)
        event.remove(middle)

        val probe = object {
            override fun hashCode(): Int {
                event.add(handler)
                return 0
            }
        }
        assertFalse(event.remove(probe))
        repeat(3) { assertTrue(event.remove(handler)) }
        assertFalse(event.remove(handler))
        assertEquals(listOf(2L, 4L, 3L, 1L), removed)
    }

    @Test
    fun custom_lookup_can_reenter_after_identity_handler_removal() {
        val descriptor = WinRTDelegateDescriptor(Guid("397dc211-1ac5-4e36-a603-87a4728a017d"), emptyList())
        val handler = adaptWinRTEventHandler<Int>({ _: Any?, _: Int -> Unit }, descriptor)
        var next = 0L
        val removed = mutableListOf<Long>()
        val event = WinRTEvent<Any>({ EventRegistrationToken(++next) }, { removed += it.value })
        repeat(3) { event.add(handler) }
        assertTrue(event.remove(handler))
        val probe = object {
            override fun hashCode(): Int {
                event.remove(EventRegistrationToken(1))
                return 0
            }
        }
        assertFalse(event.remove(probe))
        assertTrue(event.remove(handler))
        assertFalse(event.remove(handler))
        assertEquals(listOf(3L, 1L, 2L), removed)
    }

    @Test
    fun reused_token_keeps_its_last_owner_when_a_later_hash_interrupts_indexing() {
        val tokens = listOf(1L, 2L, 3L, 1L, 4L, 1L).iterator()
        val removed = mutableListOf<Any>()
        val event = WinRTEvent<Any>(
            subscribe = { EventRegistrationToken(tokens.next()) },
            unsubscribe = { removed += it.value },
            unsubscribeHandler = { removed += it },
        )
        val failing = object {
            override fun hashCode(): Int = error("handler hash")
        }
        event.add("first")
        event.add("second")
        event.add("third")
        event.add("replacement")
        kotlin.test.assertFailsWith<IllegalStateException> { event.add(failing) }
        assertTrue(event.remove(failing))
        event.remove(EventRegistrationToken(1))
        assertFalse(event.remove("replacement"))
        checkReusedTokenDuringEquality(event)
        assertTrue(event.remove("second"))
        assertTrue(event.remove("third"))
        assertEquals(listOf<Any>(failing, "replacement", "new", 1L, "second", "third"), removed)
    }

    @Test
    fun removal_hash_can_resubscribe_the_same_handler_without_reviving_the_old_token() {
        var next = 0L
        val removed = mutableListOf<Long>()
        val event = WinRTEvent<Any>(
            subscribe = { EventRegistrationToken(++next) },
            unsubscribe = { removed += it.value },
        )
        val handler = object {
            var armed = false
            override fun hashCode(): Int {
                if (armed) {
                    armed = false
                    event.add(this)
                }
                return 42
            }
        }
        val first = event.add(handler)
        repeat(2) { event.add(Any()) }
        handler.armed = true
        event.remove(first)
        assertTrue(event.remove(handler))
        assertFalse(event.remove(handler))
        assertEquals(listOf(1L, 4L), removed)
    }

    @Test
    fun adding_to_an_existing_index_survives_removal_of_all_previous_tokens_during_hashing() {
        var next = 0L
        val removed = mutableListOf<Long>()
        val event = WinRTEvent<Any>(
            subscribe = { EventRegistrationToken(++next) },
            unsubscribe = { removed += it.value },
        )
        repeat(3) { event.add(Any()) }
        val fourth = object {
            var entered = false
            override fun hashCode(): Int {
                if (!entered) {
                    entered = true
                    for (token in 1L..3L) event.remove(EventRegistrationToken(token))
                }
                return 42
            }
        }
        event.add(fourth)
        assertTrue(fourth.entered)
        assertTrue(event.remove(fourth))
        assertEquals(listOf(1L, 2L, 3L, 4L), removed)
    }

    @Test
    fun failed_index_build_keeps_successful_subscriptions_removable() {
        var next = 0L
        val removed = mutableListOf<Long>()
        val event = WinRTEvent<Any>(
            subscribe = { EventRegistrationToken(++next) },
            unsubscribe = { removed += it.value },
        )
        val first = object {
            override fun hashCode(): Int = error("handler hash")
        }
        val second = Any()
        val third = Any()
        event.add(first)
        event.add(second)
        kotlin.test.assertFailsWith<IllegalStateException> { event.add(third) }
        assertTrue(event.remove(third))
        assertTrue(event.remove(first))
        assertTrue(event.remove(second))
        assertEquals(listOf(3L, 1L, 2L), removed)
    }

    @Test
    fun reentrant_removal_cannot_take_the_same_handler_registered_again_with_its_original_token() {
        val token = EventRegistrationToken(77)
        val removed = mutableListOf<Long>()
        var next = 0L
        val event = WinRTEvent<Any>(
            subscribe = { if (it is String) EventRegistrationToken(++next) else token },
            unsubscribe = { removed += it.value },
        )
        val handler = object {
            var armed = false
            fun replace() {
                event.remove(token)
                event.add(this)
            }

            override fun hashCode(): Int {
                if (armed) {
                    armed = false
                    replace()
                }
                return 42
            }
        }
        event.add(handler)
        fun probe(onMatch: () -> Unit) = object {
            override fun equals(other: Any?): Boolean {
                if (other !== handler) return false
                onMatch()
                return true
            }
            override fun hashCode() = 42
        }
        assertFalse(event.remove(probe { handler.replace() }))
        event.add("second")

        // Keep one registration alive. Both lookups must see the replacement
        // even after a newer registration has already been added and removed.
        val inner = probe {
            handler.replace()
            event.remove(event.add("temporary"))
        }
        assertFalse(event.remove(probe { assertFalse(event.remove(inner)) }))

        event.add("third")
        handler.armed = true
        assertFalse(event.remove(handler))
        assertTrue(event.remove(handler))
        assertFalse(event.remove(handler))
        assertEquals(listOf(77L, 77L, 2L, 77L, 77L), removed)
    }

    @Test
    fun repeated_handler_growth_preserves_reverse_removal_after_token_removal() {
        var next = 0L
        val removed = mutableListOf<Long>()
        val event = WinRTEvent<Any>(
            subscribe = { EventRegistrationToken(++next) },
            unsubscribe = { removed += it.value },
        )
        val handler = Any()
        repeat(32) { event.add(handler) }
        event.remove(EventRegistrationToken(17))
        repeat(31) { assertTrue(event.remove(handler)) }
        assertFalse(event.remove(handler))
        assertEquals(listOf(17L) + (32L downTo 1L).filter { it != 17L }, removed)
    }


    @Test
    fun promotion_exposes_the_new_token_and_preserves_nested_duplicate_order() {
        var next = 0L
        val removed = mutableListOf<Long>()
        val event = WinRTEvent<Any>(
            subscribe = { EventRegistrationToken(++next) },
            unsubscribe = { removed += it.value },
        )
        val repeated = Any()
        val first = object {
            var entered = false
            override fun hashCode(): Int {
                if (entered) return 42
                entered = true
                event.add(repeated)
                assertTrue(event.remove(repeated))
                assertTrue(event.remove(repeated))
                return 42
            }
        }
        event.add(first)
        event.add(Any())
        event.add(repeated)
        assertEquals(listOf(4L, 3L), removed)
        assertFalse(event.remove(repeated))
        assertTrue(event.remove(first))
    }

    @Test
    fun promotion_does_not_restore_a_token_removed_during_equality_comparison() {
        var next = 0L
        val removed = mutableListOf<Long>()
        val event = WinRTEvent<Any>(
            subscribe = { EventRegistrationToken(++next) },
            unsubscribe = { removed += it.value },
        )
        var armed = true
        class Handler {
            override fun hashCode() = 1
            override fun equals(other: Any?): Boolean {
                if (armed && other is Handler && other !== this) {
                    armed = false
                    event.remove(EventRegistrationToken(1))
                }
                return this === other
            }
        }
        val first = Handler()
        val second = Handler()
        val third = Handler()
        event.add(first)
        event.add(second)
        event.add(third)
        assertFalse(armed)
        assertFalse(event.remove(first))
        assertTrue(event.remove(second))
        assertTrue(event.remove(third))
        assertEquals(listOf(1L, 2L, 3L), removed)
    }

    @Test
    fun promotion_preserves_registration_added_by_handler_hash() {
        var next = 0L
        val removed = mutableListOf<Long>()
        val event = WinRTEvent<Any>(
            subscribe = { EventRegistrationToken(++next) },
            unsubscribe = { removed += it.value },
        )
        val nested = Any()
        val first = object {
            var added = false
            override fun hashCode(): Int {
                if (!added) {
                    added = true
                    event.add(nested)
                }
                return 17
            }
        }
        val second = Any()
        val third = Any()
        event.add(first)
        event.add(second)
        event.add(third)
        assertTrue(first.added)
        assertTrue(event.remove(nested))
        assertTrue(event.remove(third))
        assertTrue(event.remove(second))
        assertTrue(event.remove(first))
        assertEquals(listOf(4L, 3L, 2L, 1L), removed)
    }

    @Test
    fun null_handler_returns_zero_without_subscribing_or_allocating_a_token() {
        // CsWinRT EventRegistrationTokenTable<T>.AddEventHandler(null) returns default.
        var subscriptions = 0
        val event = WinRTEvent<String>(
            subscribe = { EventRegistrationToken((++subscriptions).toLong()) },
            unsubscribe = { error("Null registrations must not reach the native event") },
        )
        assertEquals(EventRegistrationToken(), event.add(null))
        event += null
        event -= null
        assertFalse(event.remove(null))
        event.remove(EventRegistrationToken())
        assertEquals(0, subscriptions)
        assertEquals(EventRegistrationToken(1), event.add("handler"))
    }

    @Test
    fun empty_removal_then_duplicate_subscriptions_preserve_token_order() {
        var nextToken = 1L
        val removed = mutableListOf<EventRegistrationToken>()
        val event = WinRTEvent<String>(
            subscribe = { EventRegistrationToken(nextToken++) },
            unsubscribe = removed::add,
        )
        assertFalse(event.remove("handler"))
        val unknown = EventRegistrationToken(99L)
        event.remove(unknown)
        val first = event.add("handler")
        val second = event.add("handler")
        assertTrue(event.remove("handler"))
        event.remove(first)
        assertFalse(event.remove("handler"))
        assertEquals(listOf(unknown, second, first), removed)
    }

    @Test
    fun reentrant_first_subscription_keeps_inner_and_outer_registrations() {
        var nextToken = 1L
        val removed = mutableListOf<EventRegistrationToken>()
        lateinit var event: WinRTEvent<String>
        event = WinRTEvent(
            subscribe = { handler ->
                if (handler == "outer") event.add("inner")
                EventRegistrationToken(nextToken++)
            },
            unsubscribe = removed::add,
        )
        event.add("outer")
        assertTrue(event.remove("inner"))
        assertTrue(event.remove("outer"))
        assertEquals(listOf(EventRegistrationToken(1L), EventRegistrationToken(2L)), removed)
    }

    @Test
    fun multiple_handlers_and_duplicates_preserve_last_registration_removal_after_promotion() {
        var nextToken = 1L
        val removed = mutableListOf<EventRegistrationToken>()
        val event = WinRTEvent<String>(
            subscribe = { EventRegistrationToken(nextToken++) },
            unsubscribe = removed::add,
        )
        val first = event.add("a")
        val second = event.add("b")
        val duplicate = event.add("a")
        assertTrue(event.remove("a"))
        event.remove(second)
        assertTrue(event.remove("a"))
        assertFalse(event.remove("b"))
        val next = event.add("c")
        assertTrue(event.remove("c"))
        assertEquals(listOf(duplicate, second, first, next), removed)
    }

    @Test
    fun removing_a_handler_consumes_a_zero_token_locally_once() {
        val zero = EventRegistrationToken()
        val event = WinRTEvent<String>(
            subscribe = { zero },
            unsubscribe = { error("A zero token cannot unsubscribe from the source.") },
            unsubscribeHandler = { error("A zero token has no native owner.") },
        )
        event.add("only")
        event.remove(zero)
        assertTrue(event.remove("only"))
        assertFalse(event.remove("only"))

        event.add("first")
        event.add("second")
        assertTrue(event.remove("first"))
        assertFalse(event.remove("first"))
        assertTrue(event.remove("second"))
        assertFalse(event.remove("second"))
    }

    @Test
    fun repeated_token_from_a_custom_subscriber_preserves_last_owner() {
        val token = EventRegistrationToken(17)
        val calls = mutableListOf<Any>()
        val event = WinRTEvent<Any>(
            subscribe = { token },
            unsubscribe = { calls += "token" },
            unsubscribeHandler = { calls += it },
        )
        event.add("first")
        event.add("second")
        event.remove(token)
        assertTrue(event.remove("first"))
        assertFalse(event.remove("first"))
        assertFalse(event.remove("second"))

        event.add("first")
        checkReusedTokenDuringEquality(event)
        assertEquals(listOf<Any>("second", "token", "new", "token"), calls)
    }

    private fun checkReusedTokenDuringEquality(event: WinRTEvent<Any>) {
        val probe = object {
            override fun hashCode() = "first".hashCode()
            override fun equals(other: Any?): Boolean {
                if (other != "first") return false
                event.add("new")
                return true
            }
        }
        assertFalse(event.remove(probe))
        assertTrue(event.remove("new"))
        assertTrue(event.remove("first"))
        assertFalse(event.remove("first"))
    }

    @Test
    fun repeated_token_preserves_the_order_of_interleaved_subscriptions() {
        val tokens = listOf(1L, 2L, 1L, 1L).iterator()
        val removed = mutableListOf<String>()
        val event = WinRTEvent<String>(
            subscribe = { EventRegistrationToken(tokens.next()) },
            unsubscribe = { removed += "token" },
            unsubscribeHandler = { removed += it },
        )
        val first = event.add("a")
        event.add("a")
        event.add("a")
        event.remove(first)
        event.add("b")
        assertTrue(event.remove("a"))
        assertEquals(listOf("a", "a"), removed)
        assertTrue(event.remove("b"))
        assertTrue(event.remove("a"))
        assertFalse(event.remove("a"))
        assertEquals(listOf("a", "a", "b", "token"), removed)
    }

    @Test
    fun equality_removing_the_first_registration_cannot_match_its_replacement() {
        var next = 0L
        val removed = mutableListOf<Long>()
        val event = WinRTEvent<Any>({ EventRegistrationToken(++next) }, { removed += it.value })
        val first = event.add(Any())
        val second = Any()
        event.add(second)
        val match = object {
            var compared = false
            override fun hashCode() = 0
            override fun equals(other: Any?): Boolean {
                if (compared) return other === second
                compared = true
                event.remove(first)
                return false
            }
        }
        assertFalse(event.remove(match))
        assertTrue(event.remove(second))
        assertEquals(listOf(1L, 2L), removed)
    }

    @Test
    fun reentrant_removal_preserves_the_new_subscription_for_single_and_multiple_handlers() {
        for (multiple in listOf(false, true)) {
            var nextToken = 1L
            val removed = mutableListOf<EventRegistrationToken>()
            lateinit var event: WinRTEvent<String>
            event = WinRTEvent(
                subscribe = { EventRegistrationToken(nextToken++) },
                unsubscribe = { token ->
                    removed += token
                    if (token.value == 1L) event.add("next")
                },
            )
            val first = event.add("first")
            val other = if (multiple) event.add("other") else null
            event.remove(first)
            assertFalse(event.remove("first"))
            assertTrue(event.remove("next"))
            if (other != null) assertTrue(event.remove("other"))
            assertEquals(if (multiple) listOf(1L, 3L, 2L) else listOf(1L, 2L), removed.map { it.value })
        }
    }
}
