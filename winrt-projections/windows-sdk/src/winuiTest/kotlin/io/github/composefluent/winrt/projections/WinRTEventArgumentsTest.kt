@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.projections

import io.github.composefluent.winrt.runtime.IWinRTObject
import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTEvent
import io.github.composefluent.winrt.runtime.WinRTProjectedDelegate
import io.github.composefluent.winrt.runtime.asFlow
import io.github.composefluent.winrt.runtime.awaitOnce
import io.github.composefluent.winrt.runtime.subscribe
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import windows.applicationmodel.background.BackgroundTaskCompletedEventArgs
import windows.applicationmodel.background.BackgroundTaskCompletedEventHandler
import windows.applicationmodel.background.asFlow
import windows.applicationmodel.background.awaitOnce
import windows.applicationmodel.background.subscribe
import windows.foundation.EventHandler
import windows.foundation.EventRegistrationToken
import windows.foundation.MemoryBuffer
import windows.foundation.TypedEventHandler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WinRTEventArgumentsTest {
    // Run each callback through its actual COM vtable, including the SAM created
    // inside the flow or wait. A raw, unlowered generic SAM cannot create a handle.
    private class Source<T : WinRTProjectedDelegate>(value: Any?) {
        private var next = 0L
        val removed = mutableListOf<Long>()
        val event = WinRTEvent<T>(
            subscribe = { handler ->
                handler.createWinRTDelegateHandle().use { handle ->
                    handle.createReference().use { it.invoke(listOf(null, value)) }
                }
                EventRegistrationToken(++next)
            },
            unsubscribe = { removed += it.value },
        )
    }

    @Test
    fun eventHandlerUsesClosedAbiForEveryEntryPoint() {
        RuntimeScope.initializeMultithreaded().use {
            runBlocking {
                withTimeout(5000) {
                    val source = Source<EventHandler<Int>>(31)
                    val event = source.event
                    var sum = 0
                    event += { _, args -> sum += args }
                    event.subscribe { _, args -> sum += args }.close()
                    assertEquals(62, sum)
                    val flow: Flow<Int> = event.asFlow()
                    assertEquals(31, flow.first())
                    assertEquals(31, event.awaitOnce())
                    event.remove(EventRegistrationToken(1))
                    assertEquals(listOf(2L, 3L, 4L, 1L), source.removed)
                }
            }
        }
    }

    @Test
    fun typedEventHandlerUsesClosedAbiForEveryEntryPoint() {
        RuntimeScope.initializeMultithreaded().use {
            runBlocking {
                withTimeout(5000) {
                    val source = Source<TypedEventHandler<Any?, Int>>(42)
                    val event = source.event
                    var sum = 0
                    event += { _, args -> sum += args }
                    event.subscribe { _, args -> sum += args }.close()
                    assertEquals(84, sum)
                    val flow: Flow<Int> = event.asFlow()
                    assertEquals(42, flow.first())
                    assertEquals(42, event.awaitOnce())
                    event.remove(EventRegistrationToken(1))
                    assertEquals(listOf(2L, 3L, 4L, 1L), source.removed)
                }
            }
        }
    }

    @Test
    fun realMemoryBufferClosedUsesTheProjectedSenderAndDetaches() {
        RuntimeScope.initializeMultithreaded().use {
            runBlocking {
                withTimeout(30_000) {
                    val buffer = MemoryBuffer(16u)
                    buffer.nativeObject.use {
                        buffer.use {
                            val reference = checkNotNull(buffer.createReference())
                            (reference as IWinRTObject).nativeObject.use {
                                var calls = 0
                                val event = reference.closed
                                event.subscribe { _, _ -> calls++ }.use {
                                    val closed = async(start = CoroutineStart.UNDISPATCHED) { event.awaitOnce() }
                                    reference.close()
                                    assertNull(closed.await())
                                    assertEquals(1, calls)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun concreteSdkDelegatePreservesNullableArgument() {
        RuntimeScope.initializeMultithreaded().use {
            runBlocking {
                withTimeout(5000) {
                    val source = Source<BackgroundTaskCompletedEventHandler>(null)
                    val event = source.event
                    var calls = 0
                    val handler = BackgroundTaskCompletedEventHandler { _, _ -> calls++ }
                    event += handler
                    event -= handler
                    event += { _, _ -> calls++ }
                    event.subscribe { _, _ -> calls++ }.close()
                    assertEquals(3, calls)
                    val flow: Flow<BackgroundTaskCompletedEventArgs?> = event.asFlow()
                    assertNull(flow.first())
                    assertNull(event.awaitOnce())
                    event.remove(EventRegistrationToken(2))
                    assertEquals(listOf(1L, 3L, 4L, 5L, 2L), source.removed)
                }
            }
        }
    }
}
