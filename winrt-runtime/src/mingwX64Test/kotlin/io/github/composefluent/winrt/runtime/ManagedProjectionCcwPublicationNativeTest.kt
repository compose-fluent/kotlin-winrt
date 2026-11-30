@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
)
@file:Suppress("DEPRECATION")

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicInt
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ManagedProjectionCcwPublicationNativeTest {
    @Test
    fun concurrent_first_publication_keeps_one_identity_and_one_factory_invocation() {
        // Same canonical managed-instance identity as CLR ComWrappers, even
        // when several callers arrive before the compiler-owned cache is warm.
        ComWrappersSupport.clearRegistriesForTests()
        val definitions = AtomicInt(0)
        val interfaceId = Guid("8B08C69D-6FE4-4264-A35E-85ED12613C92")
        ComWrappersSupport.registerCcwFactory(Owner::class) {
            definitions.fetchAndAdd(1)
            WinRTCcwDefinition(
                listOf(WinRTInspectableInterfaceDefinition(interfaceId, emptyList())),
                interfaceId,
            )
        }
        val owner: Any = Owner()
        assertTrue(owner is WinRTManagedProjectionLifetimeOwner)
        val state = State(owner, interfaceId)
        val workers = List(4) { Worker.start() }
        try {
            val jobs = workers.map { worker ->
                worker.execute(TransferMode.SAFE, { state }) { shared ->
                    var first = 0L
                    repeat(256) {
                        ComWrappersSupport.createCCWForObject(shared.owner, shared.interfaceId).use { reference ->
                            val pointer = reference.pointer.asRawAddress().value
                            if (first == 0L) first = pointer else assertEquals(first, pointer)
                        }
                    }
                    first
                }
            }
            val identities = jobs.map { it.result }
            assertTrue(identities.first() != 0L)
            identities.forEach { assertEquals(identities.first(), it) }
            assertEquals(1, definitions.load())
            winRTKeepAlive(owner)
        } finally {
            workers.forEach { it.requestTermination().result }
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    private class State(val owner: Any, val interfaceId: Guid)

    @WinRTProjectedInterface
    private interface Projected

    private class Owner : Projected
}
