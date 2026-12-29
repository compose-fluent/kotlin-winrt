package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EventPublisherConcurrencyTest {
    @Test
    fun lookup_allows_another_thread_to_retire_the_publisher_during_resolve() =
        retireDuringCall(Call.Lookup)

    @Test
    fun shutdown_allows_another_thread_to_retire_the_publisher_during_resolve() =
        retireDuringCall(Call.Shutdown)

    @Test
    fun last_release_allows_another_thread_to_close_the_same_event_state() =
        retireDuringCall(Call.Release)

    @Test
    fun failing_shutdown_registration_still_closes_the_event_delegate() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            val state = object : EventSourceState.Callback<() -> Unit>(RawAddress.Null, 41) {
                override fun createEventInvoke(): () -> Unit = {}
            }
            val failure = IllegalStateException("unregister")
            val iid = Guid("46480dc6-e218-461a-a1aa-87a17750d12a")
            WinRTDelegateBridge.createUnitDelegate(iid, emptyList()) {}.use { handle ->
                state.eventInvokeHandle = handle
                state.installShutdownRegistration(AutoCloseable { throw failure })
                assertSame(failure, assertFailsWith<IllegalStateException> { state.close() })
                assertFailsWith<IllegalStateException> { handle.invokeForTesting(emptyList()) }
                state.close()
            }
        }
    }

    private enum class Call { Lookup, Shutdown, Release }

    private fun retireDuringCall(call: Call) {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            val entered = CompletableDeferred<Unit>()
            val removed = CompletableDeferred<Unit>()
            var closedDuringCall = false
            fun awaitClose() {
                entered.complete(Unit)
                closedDuringCall = runBlocking { withTimeoutOrNull(2000) { removed.await() } != null }
            }
            var weakReleases = 0
            val weak = WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(
                    interfaceId = IID.IWeakReference,
                    baseKind = WinRTComInterfaceBaseKind.IUnknown,
                    methods = listOf(WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
                        awaitClose()
                        PlatformAbi.writePointer(args[1] as RawAddress, RawAddress.Null)
                        KnownHResults.S_OK.value
                    }),
                )),
                defaultInterfaceId = IID.IWeakReference,
                cleanupAction = {
                    if (call == Call.Release) awaitClose()
                    weakReleases++
                },
            )
            val publisher = WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(
                    interfaceId = IID.IWeakReferenceSource,
                    baseKind = WinRTComInterfaceBaseKind.IUnknown,
                    methods = listOf(WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                        weak.createPrimaryReference().use { reference ->
                            PlatformAbi.writePointer(args[0] as RawAddress, reference.acquireOwnedPointer().asRawAddress())
                        }
                        KnownHResults.S_OK.value
                    }),
                )),
                defaultInterfaceId = IID.IWeakReferenceSource,
            )
            try {
                publisher.createPrimaryReference().use { owner ->
                    val state = object : EventSourceState.Callback<() -> Unit>(owner.pointer.asRawAddress(), 41) {
                        override fun createEventInvoke(): () -> Unit = {}
                    }
                    state.use {
                        val registration = state.getWeakReferenceForCache()
                        EventSourceCache.create(owner, 41, registration)
                        runBlocking {
                            val retire = async(Dispatchers.Default) {
                                entered.await()
                                RuntimeScope.initializeMultithreaded().use {
                                    state.close()
                                    removed.complete(Unit)
                                }
                            }
                            try {
                                if (call == Call.Release) {
                                    // Leave the cache with the only reference. Its final Release
                                    // waits for a concurrent closer that observes CLOSED.
                                    weak.close()
                                    state.close()
                                } else if (call == Call.Shutdown) {
                                    val key = PlatformAbi.pointerKey(owner.pointer)
                                    val target = EventSourceCache.resolveOwnedForShutdown(key, registration, IID.IUnknown) {
                                        error("Expected both callers in the MTA")
                                    }
                                    assertTrue(PlatformAbi.isNull(target))
                                } else {
                                    assertNull(EventSourceCache.getState(owner, 41))
                                }
                            } finally {
                                entered.complete(Unit)
                                retire.await()
                            }
                        }
                    }
                }
            } finally {
                publisher.close()
                weak.close()
            }
            assertEquals(1, weakReleases)
            assertTrue(closedDuringCall, "$call waited for a closer blocked by a runtime lock")
        }
    }
}
