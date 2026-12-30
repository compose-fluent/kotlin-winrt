@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.projections

import io.github.composefluent.winrt.runtime.ComWrappersSupport
import io.github.composefluent.winrt.runtime.IWinRTObject
import io.github.composefluent.winrt.runtime.WinRTCcwDefinition
import io.github.composefluent.winrt.runtime.WinRTInspectableInterfaceDefinition
import io.github.composefluent.winrt.runtime.WinRTRuntimeException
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
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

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

    private class CompletedArgs

    @Test
    fun concreteSdkDelegatePreservesNullableSenderAndRequiresArgs() {
        RuntimeScope.initializeMultithreaded().use {
            val iid = BackgroundTaskCompletedEventArgs.DEFAULT_INTERFACE_IID
            ComWrappersSupport.registerStaticCcwDefinition(CompletedArgs::class, WinRTCcwDefinition(
                listOf(WinRTInspectableInterfaceDefinition(iid, emptyList())), iid,
            ))
            ComWrappersSupport.createCCWForObject(CompletedArgs(), iid).use { reference ->
                runBlocking {
                    val source = Source<BackgroundTaskCompletedEventHandler>(reference)
                    val event = source.event
                    var calls = 0
                    val handler = BackgroundTaskCompletedEventHandler { sender, args ->
                        assertNull(sender)
                        assertEquals(reference.pointer, args.nativeObject.pointer)
                        calls++
                    }
                    event += handler
                    event -= handler
                    event += { _, _ -> calls++ }
                    event.subscribe { _, _ -> calls++ }.close()
                    assertEquals(3, calls)
                    val flow: Flow<BackgroundTaskCompletedEventArgs> = event.asFlow()
                    val first: BackgroundTaskCompletedEventArgs = withTimeout(5000) { flow.first() }
                    val next: BackgroundTaskCompletedEventArgs = withTimeout(5000) { event.awaitOnce() }
                    assertEquals(first, next)
                    assertEquals(reference.pointer, next.nativeObject.pointer)
                    event.remove(EventRegistrationToken(2))
                    assertEquals(listOf(1L, 3L, 4L, 5L, 2L), source.removed)
                }
            }
        }
    }

    @Test
    fun invalidAbiNullNeverReachesAConcreteOrClosedHandler() {
        RuntimeScope.initializeMultithreaded().use {
            var entered = false
            val named = BackgroundTaskCompletedEventHandler { _, _ -> entered = true }
            val typed = TypedEventHandler<Any?, BackgroundTaskCompletedEventArgs> { _, _ -> entered = true }
            val closed = EventHandler<BackgroundTaskCompletedEventArgs> { _, _ -> entered = true }
            for (handler in listOf<WinRTProjectedDelegate>(named, typed, closed)) {
                handler.createWinRTDelegateHandle().use { handle ->
                    handle.createReference().use { reference ->
                        assertFailsWith<WinRTRuntimeException> { reference.invoke(listOf(null, null)) }
                    }
                }
            }
            assertTrue(!entered)
            val optional = TypedEventHandler<Any?, BackgroundTaskCompletedEventArgs?> { _, args ->
                assertNull(args)
                entered = true
            }
            optional.createWinRTDelegateHandle().use { handle ->
                handle.createReference().use { it.invoke(listOf(null, null)) }
            }
            assertTrue(entered)
        }
    }
}
