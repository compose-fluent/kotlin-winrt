package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import windows.foundation.EventHandler
import windows.foundation.EventRegistrationToken
import windows.foundation.TypedEventHandler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WinRTEventExtensionsTest {
    @Test
    fun operators_and_subscription_preserve_occurrence_identity_and_closed_sams() {
        val handlers = mutableMapOf<EventRegistrationToken, EventHandler<Int>>()
        var next = 0L
        val event = WinRTEvent<EventHandler<Int>>(
            subscribe = { handler -> EventRegistrationToken(++next).also { handlers[it] = handler } },
            unsubscribe = { handlers.remove(it) },
        )
        var sum = 0
        val handler = EventHandler<Int> { _, value -> sum += value }
        event += handler
        event += { _, value -> sum += value }
        event += handler
        event -= handler
        event.subscribe { _, value -> sum += value }.use {
            for (registered in handlers.values) registered.createWinRTDelegateHandle().use { handle ->
                handle.createReference().use { it.invoke(listOf(null, 7)) }
            }
        }
        assertEquals(21, sum)
        assertEquals(listOf(1L, 2L), handlers.keys.map { it.value })
        event -= handler
        event -= handlers.values.single()
        assertTrue(handlers.isEmpty())
    }

    @Test
    fun direct_event_arguments_preserve_nullability_and_close_each_registration() = runBlocking {
        var removed = 0
        val event = WinRTEvent<TypedEventHandler<Any?, Any?>>(
            subscribe = { it(null, null); EventRegistrationToken(1) },
            unsubscribe = { removed++ },
        )
        val flow: Flow<Any?> = event.asFlow()
        assertEquals(null, flow.first())
        assertEquals(null, event.awaitOnce())
        assertEquals(2, removed)
    }

    @Test
    fun subscription_removes_its_own_token_once_even_with_competing_closers() = runBlocking {
        val tokens = mutableListOf<EventRegistrationToken>()
        val removed = mutableListOf<EventRegistrationToken>()
        val event = WinRTEvent<() -> Unit>(
            subscribe = { EventRegistrationToken(tokens.size + 1L).also(tokens::add) },
            unsubscribe = { removed.add(it) },
        )
        val handler = {}
        event.subscribe(handler).use { first ->
            event.subscribe(handler).use { assertTrue(removed.isEmpty()) }
            assertSame(tokens[1], removed.single())
            coroutineScope {
                repeat(8) { launch(Dispatchers.Default) { first.close() } }
            }
            first.close()
        }
        assertEquals(tokens.reversed(), removed)
    }

    @Test
    fun flow_registers_a_concrete_delegate_per_collector_and_unsubscribes_on_cancel() = runBlocking {
        withTimeout(5_000) {
            var removed = 0
            val ready = CompletableDeferred<EventHandler<Int>>()
            val event = WinRTEvent<EventHandler<Int>>(
                subscribe = { ready.complete(it); EventRegistrationToken(1) },
                unsubscribe = { removed++ },
            )
            val flow: Flow<Int> = event.asFlow { emit -> EventHandler<Int> { _, value -> emit(value) } }
            assertFalse(ready.isCompleted)
            val received = CompletableDeferred<List<Int>>()
            val values = mutableListOf<Int>()
            val collector = launch {
                flow.collect {
                    values += it
                    if (values.size == 2) received.complete(values.toList())
                }
            }
            ready.await().createWinRTDelegateHandle().use { handle ->
                handle.createReference().use { delegate ->
                    delegate.invoke(listOf(null, 11))
                    delegate.invoke(listOf(null, 12))
                }
            }
            assertEquals(listOf(11, 12), received.await())
            collector.cancelAndJoin()
            assertEquals(1, removed)
        }
    }

    @Test
    fun typed_delegate_completes_once_before_reentrant_removal() = runBlocking {
        lateinit var handler: TypedEventHandler<Any?, Int>
        var removed = 0
        val event = WinRTEvent<TypedEventHandler<Any?, Int>>(
            subscribe = { handler = it; EventRegistrationToken(9) },
            unsubscribe = { removed++; handler(null, -1) },
        )
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            event.awaitOnce { complete: (Int) -> Unit -> TypedEventHandler<Any?, Int> { _, arg -> complete(arg) } }
        }
        handler.createWinRTDelegateHandle().use { handle ->
            handle.createReference().use { it.invoke(listOf(null, 123)) }
        }
        assertEquals(1, removed)
        handler(null, 456)
        assertEquals(123, result.await())
        assertEquals(1, removed)
    }

    @Test
    fun synchronous_callback_before_token_publication_is_removed() = runBlocking {
        var removed = 0
        val event = WinRTEvent<(String) -> Unit>(
            subscribe = { it("first"); it("second"); EventRegistrationToken(42) },
            unsubscribe = { assertEquals(42L, it.value); removed++ },
        )
        val result: String = event.awaitOnce { it }
        assertEquals("first", result)
        assertEquals(1, removed)
    }

    @Test
    fun cancellation_inside_add_removes_the_token_when_it_arrives() = runBlocking {
        val parent = Job()
        var removed = 0
        val event = WinRTEvent<(Int) -> Unit>(
            subscribe = { parent.cancel(); EventRegistrationToken(3) },
            unsubscribe = { removed++ },
        )
        val waiting = async(parent, start = CoroutineStart.UNDISPATCHED) {
            event.awaitOnce { complete: (Int) -> Unit -> complete }
        }
        waiting.join()
        assertTrue(waiting.isCancelled)
        assertEquals(1, removed)
    }

    @Test
    fun cancellation_detaches_and_ignores_late_callbacks() = runBlocking {
        var removed = 0
        lateinit var callback: (Int) -> Unit
        val event = WinRTEvent<(Int) -> Unit>(
            subscribe = { callback = it; EventRegistrationToken(5) },
            unsubscribe = { removed++ },
        )
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { event.awaitOnce { complete: (Int) -> Unit -> complete } }
        waiting.cancelAndJoin()
        assertEquals(1, removed)
        callback(3)
        assertTrue(waiting.isCancelled)
        assertEquals(1, removed)
    }

    @Test
    fun simultaneous_firing_and_cancellation_claim_one_removal() = runBlocking {
        repeat(10) {
            var removed = 0
            lateinit var fire: (Int) -> Unit
            val event = WinRTEvent<(Int) -> Unit>(
                subscribe = { fire = it; EventRegistrationToken(1) },
                unsubscribe = { removed++ },
            )
            val result = async(start = CoroutineStart.UNDISPATCHED) { event.awaitOnce { complete: (Int) -> Unit -> complete } }
            coroutineScope {
                repeat(4) { value -> launch(Dispatchers.Default) { fire(value) } }
                launch(Dispatchers.Default) { result.cancel() }
            }
            result.join()
            assertEquals(1, removed)
        }
    }
}
