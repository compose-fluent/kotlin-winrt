package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EventPublisherConcurrencyTest {
    @Test
    fun lookup_allows_another_thread_to_retire_the_publisher_during_resolve() =
        retireDuringResolve(shutdown = false)

    @Test
    fun shutdown_allows_another_thread_to_retire_the_publisher_during_resolve() =
        retireDuringResolve(shutdown = true)

    private fun retireDuringResolve(shutdown: Boolean) {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            val entered = CompletableDeferred<Unit>()
            val removed = CompletableDeferred<Unit>()
            var removedWhileResolving = false
            var weakReleases = 0
            val weak = WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(
                    interfaceId = IID.IWeakReference,
                    baseKind = WinRTComInterfaceBaseKind.IUnknown,
                    methods = listOf(WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
                        entered.complete(Unit)
                        removedWhileResolving = runBlocking { withTimeoutOrNull(2000) { removed.await() } != null }
                        PlatformAbi.writePointer(args[1] as RawAddress, RawAddress.Null)
                        KnownHResults.S_OK.value
                    }),
                )),
                defaultInterfaceId = IID.IWeakReference,
                cleanupAction = { weakReleases++ },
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
                                if (shutdown) {
                                    val key = PlatformAbi.pointerKey(owner.pointer)
                                    assertNull(EventSourceCache.resolveForShutdown(key, registration, IID.IUnknown) {
                                        error("Expected both callers in the MTA")
                                    })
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
            assertTrue(removedWhileResolving, "Resolve waited for a removal blocked by the publisher table lock")
        }
    }
}
