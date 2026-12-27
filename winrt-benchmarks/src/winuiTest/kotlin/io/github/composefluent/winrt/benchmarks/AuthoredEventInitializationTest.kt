package io.github.composefluent.winrt.benchmarks

import benchmarkcomponent.EventOperations
import benchmarkcomponent.IEvents
import io.github.composefluent.winrt.runtime.ComWrappersSupport
import io.github.composefluent.winrt.runtime.ComVtableInvoker
import io.github.composefluent.winrt.runtime.PlatformAbi
import io.github.composefluent.winrt.runtime.RawAddress
import io.github.composefluent.winrt.runtime.EventRegistrationTokenTable
import io.github.composefluent.winrt.runtime.IWinRTObject
import io.github.composefluent.winrt.runtime.WinRTEvent
import io.github.composefluent.winrt.runtime.WinRTObjectDisposedException
import io.github.composefluent.winrt.runtime.InternalWinRTApi
import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTManagedProjectionLifetimeOwner
import io.github.composefluent.winrt.runtime.WinRTManagedProjectionStateOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlin.test.assertSame
import windows.foundation.EventHandler
import windows.foundation.EventRegistrationToken

// C++/WinRT event::operator() observes an empty target array without materializing
// storage. Validate the compiler's equivalent path on both actual projection targets.
private class EmptyAuthoredEvents : IEvents {
    private val ints = EventRegistrationTokenTable.create<EventHandler<Int>>()
    private val doubles = EventRegistrationTokenTable.create<EventHandler<Double>>()
    override val intPropertyChanged = WinRTEvent<EventHandler<Int>>(ints::addEventHandler, { ints.removeEventHandler(it) })
    override val doublePropertyChanged = WinRTEvent<EventHandler<Double>>(doubles::addEventHandler, { doubles.removeEventHandler(it) })
    override fun raiseIntChanged() = ints.forEachHandler { it(this, 4) }
    override fun raiseDoubleChanged() = doubles.forEachHandler { it(this, 2.2) }
    override fun addIntPropertyChanged(handler: EventHandler<Int>?): EventRegistrationToken = intPropertyChanged.add(handler)
    override fun removeIntPropertyChanged(token: EventRegistrationToken) = intPropertyChanged.remove(token)
    override fun addDoublePropertyChanged(handler: EventHandler<Double>?): EventRegistrationToken = doublePropertyChanged.add(handler)
    override fun removeDoublePropertyChanged(token: EventRegistrationToken) = doublePropertyChanged.remove(token)
    fun firstIntHandler(): EventHandler<Int>? {
        ints.forEachHandler { return it }
        return null
    }
}

private class FailingAuthoredEvents : IEvents by EmptyAuthoredEvents() {
    override fun addIntPropertyChanged(handler: EventHandler<Int>?): EventRegistrationToken =
        error("Subscription failed")
}

class AuthoredEventInitializationTest {
    @Test
    @OptIn(InternalWinRTApi::class)
    fun concurrent_event_operations_publish_one_managed_binding() = runBlocking {
        val source = EmptyAuthoredEvents()
        val owner = source as WinRTManagedProjectionLifetimeOwner
        assertNull(owner.winRTReadManagedProjectionBinding())
        val start = CompletableDeferred<Unit>()
        val jobs = List(4) {
            async(Dispatchers.Default) {
                start.await()
                RuntimeScope.initializeMultithreaded().use {
                    val operation = EventOperations(source)
                    operation.nativeObject.use {
                        val binding = assertNotNull(owner.winRTReadManagedProjectionBinding())
                        ComWrappersSupport.createCCWForObject(source, IEvents.Metadata.IID).use { reference ->
                            binding to reference.pointer.asRawAddress()
                        }
                    }
                }
            }
        }
        start.complete(Unit)
        val results = jobs.awaitAll()
        results.forEach { (binding, pointer) ->
            assertSame(results.first().first, binding)
            assertEquals(results.first().second, pointer)
            assertNotEquals(RawAddress.Null, pointer)
        }
    }

    @Test
    fun concurrent_first_ccw_and_event_access_share_one_owner() = runBlocking {
        val source = EmptyAuthoredEvents()
        val start = CompletableDeferred<Unit>()
        val ready = List(8) { CompletableDeferred<Unit>() }
        val jobs = ready.mapIndexed { index, signal ->
            async(Dispatchers.Default) {
                signal.complete(Unit)
                start.await()
                val handler: EventHandler<Int> = { _, _ -> }
                if (index % 2 == 0) source.addIntPropertyChanged(handler)
                else source.intPropertyChanged.add(handler)
                ComWrappersSupport.createCCWForObject(source, IEvents.Metadata.IID).use {
                    val owner: Any = source
                    Triple(it.pointer.asRawAddress(),
                        assertNotNull((owner as WinRTManagedProjectionStateOwner).winRTManagedProjectionState()),
                        source.intPropertyChanged)
                }
            }
        }
        ready.awaitAll()
        start.complete(Unit)
        val results = jobs.awaitAll()
        for ((address, state, event) in results) {
            assertNotEquals(RawAddress.Null, address)
            assertEquals(results.first().first, address)
            assertSame(results.first().second, state)
            assertSame(source.intPropertyChanged, event)
            event -= assertNotNull(source.firstIntHandler())
        }
        assertNull(source.firstIntHandler())
    }

    @Test
    fun an_inbound_delegate_owns_its_reference_after_the_caller_and_event_release_it() {
        // C++/WinRT retains a delegate when storing its borrowed ABI argument.
        var received = 0
        val callback: EventHandler<Int> = { _, arg -> received = arg }
        val source = EmptyAuthoredEvents()
        val token = callback.createWinRTDelegateHandle().use { handle ->
            handle.createReference().use { argument ->
                ComWrappersSupport.createCCWForObject(source, IEvents.Metadata.IID).use { target ->
                    PlatformAbi.confinedScope().use { scope ->
                        val result = PlatformAbi.allocateInt64Slot(scope)
                        assertEquals(0, ComVtableInvoker.invokeArgs(target.pointer, 6, argument.pointer.asRawAddress(), result))
                        EventRegistrationToken(PlatformAbi.readInt64(result))
                    }
                }
            }
        }
        val stored = assertNotNull(source.firstIntHandler())
        source.removeIntPropertyChanged(token)
        assertNull(source.firstIntHandler())
        val projected = stored as IWinRTObject
        assertNull(projected.primaryTypeHandle)
        projected.nativeObject.use { stored(null, 19) }
        assertEquals(19, received)
        assertFailsWith<WinRTObjectDisposedException> { stored(null, 20) }
    }

    @Test
    fun native_event_accessors_keep_handlers_until_their_token_is_removed() {
        val source = EmptyAuthoredEvents()
        val operations = EventOperations(source)
        assertNull(source.firstIntHandler())
        operations.addIntEvent()
        assertNotNull(source.firstIntHandler())
        operations.fireIntEvent()
        operations.removeIntEvent()
        assertNull(source.firstIntHandler())
        operations.fireIntEvent()
    }

    @Test
    fun generated_event_add_handles_null_and_initializes_token_before_failure() {
        // C++/WinRT produce<IEvents>::add zeroes the caller's token before decoding/dispatch.
        // The fixture declares IntPropertyChanged.add as its first IInspectable method (slot 6).
        for (source in listOf(EmptyAuthoredEvents(), FailingAuthoredEvents())) {
            ComWrappersSupport.createCCWForObject(source, IEvents.Metadata.IID).use { reference ->
                PlatformAbi.confinedScope().use { scope ->
                    val token = PlatformAbi.allocateInt64Slot(scope)
                    PlatformAbi.writeInt64(token, -1L)
                    val status = ComVtableInvoker.invokeArgs(reference.pointer,
                        6, RawAddress.Null, token)
                    if (source is FailingAuthoredEvents) assertTrue(status < 0) else assertEquals(0, status)
                    assertEquals(0L, PlatformAbi.readInt64(token))
                }
            }
        }
    }

    @Test
    fun empty_raise_and_nonlocal_iteration_preserve_subscription_behavior() {
        val source = EmptyAuthoredEvents()
        source.raiseIntChanged()
        source.raiseDoubleChanged()
        assertNull(source.firstIntHandler())
        val event = source.intPropertyChanged
        assertSame(event, source.intPropertyChanged)
        var calls = 0
        val handler: EventHandler<Int> = { sender, value ->
            assertSame(source, sender)
            assertEquals(4, value)
            calls++
        }
        val first = event.add(handler)
        val second = event.add(handler)
        assertNotEquals(first, second)
        assertSame(handler, source.firstIntHandler())
        source.raiseIntChanged()
        assertEquals(2, calls)
        event.remove(first)
        source.raiseIntChanged()
        assertEquals(3, calls)
        event.remove(second)
        source.raiseIntChanged()
        assertEquals(3, calls)
        assertNull(source.firstIntHandler())
    }
}
