package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource
import windows.foundation.EventRegistrationToken

@OptIn(ExperimentalAtomicApi::class)
class WinRTEventConcurrencyTest {
    @Test
    fun competing_table_adds_keep_the_first_token_paired_with_its_handler() {
        repeat(32) {
            val table = EventRegistrationTokenTable.create<Int>()
            val event = winRTAuthoredTableEvent(table, null)
            val tokens = LongArray(2)
            runReferenceContentionWorkers(2) { index ->
                tokens[index] = event.add(index).value
            }
            assertTrue(event.remove(0))
            assertEquals(1, table.handlerSnapshot?.singleHandler)
            event.remove(EventRegistrationToken(tokens[1]))
            assertEquals(null, table.handlerSnapshot)
            val next = event.add(0)
            event.remove(EventRegistrationToken(tokens[0]))
            assertEquals(0, table.handlerSnapshot?.singleHandler)
            event.remove(next)
            assertEquals(null, table.handlerSnapshot)
        }
    }

    @Test
    fun competing_first_handlers_always_publish_their_own_token() {
        val tokens = longArrayOf(0L, Long.MIN_VALUE, -1L, Long.MAX_VALUE)
        repeat(64) {
            val removed = mutableListOf<Long>()
            val event = WinRTEvent<Int>({ EventRegistrationToken(tokens[it]) }, { removed += it.value })
            runReferenceContentionWorkers(tokens.size) { index ->
                assertEquals(tokens[index], event.add(index).value)
            }
            for (index in tokens.indices) assertTrue(event.remove(index))
            assertEquals(tokens.drop(1), removed)
        }
    }

    @Test
    fun another_thread_can_replace_an_entry_during_index_promotion() = runBlocking {
        val hashing = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val sequence = AtomicInt(0)
        val removed = mutableListOf<Long>()
        val event = WinRTEvent<Any>(
            subscribe = { EventRegistrationToken(sequence.fetchAndAdd(1) + 1L) },
            unsubscribe = { removed += it.value },
        )
        val first = event.add(Any())
        val second = Any()
        event.add(second)
        val third = object {
            override fun hashCode(): Int {
                if (hashing.complete(Unit)) {
                    runBlocking { withTimeout(10_000) { resume.await() } }
                }
                return 13
            }
        }
        val replacement = Any()
        val adding = async(Dispatchers.Default) { event.add(third) }
        try {
            withTimeout(10_000) { hashing.await() }
            event.remove(first)
            event.add(replacement)
        } finally {
            resume.complete(Unit)
        }
        assertEquals(3L, adding.await().value)
        listOf(second, third, replacement).forEach { assertTrue(event.remove(it)) }
        assertEquals(listOf(1L, 2L, 3L, 4L), removed)
    }
    @Test
    fun overlapping_handler_removals_claim_only_one_subscription() = runBlocking {
        val comparing = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        class Handler(private val pause: Boolean) {
            override fun hashCode() = 41

            override fun equals(other: Any?): Boolean {
                if (other !is Handler) return false
                if (pause && this !== other) {
                    comparing.complete(Unit)
                    runBlocking { withTimeout(10_000) { resume.await() } }
                }
                return true
            }
        }
        val publisherRemovals = AtomicInt(0)
        val event = WinRTEvent<Handler>(
            subscribe = { EventRegistrationToken(41) },
            unsubscribe = { publisherRemovals.fetchAndAdd(1) },
        )
        val installed = Handler(false)
        event.add(installed)
        val removal = async(Dispatchers.Default) { event.remove(Handler(true)) }
        val second = try {
            withTimeout(10_000) { comparing.await() }
            event.remove(installed)
        } finally {
            resume.complete(Unit)
        }
        val first = removal.await()
        assertEquals(1, listOf(first, second).count { it }, "Exactly one caller owns the removed entry")
        assertEquals(1, publisherRemovals.load())
    }
    @Test
    fun both_completed_additions_remain_removable_by_handler() = runBlocking {
        val handlers = listOf(Any(), Any())
        val rounds = 1024
        val ready = List(rounds) { AtomicInt(0) }
        val removed = List(rounds) { mutableSetOf<Long>() }
        val events = List(rounds) { round ->
            WinRTEvent<Any>(
                subscribe = { handler ->
                    val token = EventRegistrationToken(if (handler === handlers.first()) 1 else 2)
                    val start = TimeSource.Monotonic.markNow()
                    ready[round].fetchAndAdd(1)
                    while (ready[round].load() < 2) {
                        check(start.elapsedNow().inWholeSeconds < 10) { "Second subscriber did not arrive" }
                    }
                    token
                },
                unsubscribe = { token -> check(removed[round].add(token.value)) },
            )
        }
        handlers.mapIndexed { index, handler ->
            async(Dispatchers.Default) {
                for (event in events) {
                    assertEquals(index + 1L, event.add(handler).value)
                }
            }
        }.awaitAll()
        var missed = 0
        events.forEachIndexed { round, event ->
            handlers.forEachIndexed { index, handler ->
                if (!event.remove(handler)) {
                    missed++
                    event.remove(EventRegistrationToken(index + 1L))
                }
            }
            assertEquals(setOf(1L, 2L), removed[round])
        }
        assertEquals(0, missed, "Each successful subscription must be removable by its handler")
    }

    @Test
    fun claiming_the_first_token_during_a_second_add_preserves_the_second_handler() = runBlocking {
        val rounds = 1024
        val first = Any()
        val second = Any()
        val ready = List(rounds) { AtomicInt(0) }
        val ownersRemoved = List(rounds) { AtomicInt(0) }

        fun rendezvous(round: Int) {
            val start = TimeSource.Monotonic.markNow()
            ready[round].fetchAndAdd(1)
            while (ready[round].load() < 2) {
                check(start.elapsedNow().inWholeSeconds < 10) { "Second participant did not arrive" }
            }
        }

        val events = List(rounds) { round ->
            WinRTEvent<Any>(
                subscribe = {
                    if (it === second) rendezvous(round)
                    EventRegistrationToken(if (it === first) 1 else 2)
                },
                unsubscribe = { error("Lost owner for registered token $it in round $round") },
                unsubscribeHandler = {
                    ownersRemoved[round].fetchAndAdd(if (it === first) 1 else 2)
                },
            ).also { it.add(first) }
        }

        val adds = async(Dispatchers.Default) {
            events.forEach { assertEquals(2L, it.add(second).value) }
        }
        val removals = async(Dispatchers.Default) {
            events.forEachIndexed { round, event ->
                rendezvous(round)
                event.remove(EventRegistrationToken(1))
            }
        }
        awaitAll(adds, removals)
        events.forEachIndexed { round, event ->
            assertEquals(1, ownersRemoved[round].load())
            assertEquals(false, event.remove(first))
            assertTrue(event.remove(second))
            assertEquals(false, event.remove(second))
            assertEquals(3, ownersRemoved[round].load())
        }
    }

    @Test
    fun token_and_identity_handler_compete_for_one_registration() = runBlocking {
        val rounds = 512
        val descriptor = WinRTDelegateDescriptor(Guid("397dc211-1ac5-4e36-a603-87a4728a017d"), emptyList())
        val callback: (Any?, Int) -> Unit = { _, _ -> }
        val handler = adaptWinRTEventHandler<Int>(callback, descriptor)
        val token = EventRegistrationToken(17L)
        val arrivals = List(rounds) { AtomicInt(0) }
        val claimed = List(rounds) { AtomicInt(0) }
        val missing = List(rounds) { AtomicInt(0) }
        val events = List(rounds) { i ->
            WinRTEvent<Any>(
                subscribe = { token },
                unsubscribe = {
                    assertEquals(token, it)
                    missing[i].fetchAndAdd(1)
                },
                unsubscribeHandler = {
                    assertTrue(it === handler)
                    claimed[i].fetchAndAdd(1)
                },
            ).also { it.add(handler) }
        }
        fun start(i: Int) {
            val started = TimeSource.Monotonic.markNow()
            arrivals[i].fetchAndAdd(1)
            while (arrivals[i].load() < 2) {
                check(started.elapsedNow().inWholeSeconds < 10) { "Missing participant in round $i" }
            }
        }
        val byHandler = async(Dispatchers.Default) {
            events.mapIndexed { i, event ->
                start(i)
                event.remove(handler)
            }
        }
        val byToken = async(Dispatchers.Default) {
            events.forEachIndexed { i, event ->
                start(i)
                event.remove(token)
            }
        }
        byToken.await()
        byHandler.await().forEachIndexed { i, won ->
            assertEquals(1, claimed[i].load())
            assertEquals(if (won) 1 else 0, missing[i].load())
            assertEquals(false, events[i].remove(handler))
        }
    }
}
