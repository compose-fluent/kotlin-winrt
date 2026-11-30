package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

// CsWinRT 3 WindowsRuntimeDelegateMarshaller.ConvertToUnmanaged obtains an owned
// reference directly from ComWrappers. Generated Kotlin factories may construct
// that first owner, but every later recipient must still own an independent ref.
@OptIn(ExperimentalAtomicApi::class)
class WinRTDelegateInitialOwnerTest {
    private val descriptor = WinRTDelegateDescriptor(
        Guid("b2602874-f9cb-4074-a3c9-14279f64c780"),
        listOf(WinRTDelegateValueKind.INT32),
    )

    private fun withFactory(body: (WinRTDelegateFactory, AtomicInt) -> Unit) {
        val observed = AtomicInt(0)
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, value, _, _, _, _, _ ->
            observed.store(value.toInt())
            KnownHResults.S_OK.value
        }.use { entry ->
            body(WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer), observed)
        }
    }

    @Test
    fun agile_local_interface_releases_after_the_last_active_call() {
        // C++/WinRT's local interface keeps its implementation alive until the last Release.
        for (agile in listOf(false, true)) {
            val cleaned = AtomicInt(0)
            val primary = descriptor.interfaceId
            val host = WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(primary, emptyList())),
                hiddenInterfaceDefinitions = if (agile) listOf(WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList())) else emptyList(),
                defaultInterfaceId = primary,
                cleanupAction = { cleaned.fetchAndAdd(1) },
                initialNativeReference = true,
            )
            val reference = host.createReferenceFromOwnedPrimary(primary)
            val witness = reference.pointer.asRawAddress()
            WinRTPlatformApi.addRefRaw(witness)
            try {
                assertEquals(agile, reference.comPtr.support.canRegisterPointerCleaner)
                reference.beginCall()
                try {
                    reference.close()
                    assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(witness))
                } finally {
                    reference.endCall()
                }
                assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(witness))
                assertEquals(0, cleaned.load())
            } finally {
                reference.close()
                assertEquals(0u, WinRTPlatformApi.releaseRaw(witness))
            }
            assertEquals(1, cleaned.load())
        }
    }

    @Test
    fun collecting_the_only_typed_reference_runs_its_ccw_cleanup_once() = withFactory { factory, _ ->
        val cleaned = AtomicInt(0)
        val weak = abandonOnlyTypedReference(factory, cleaned)
        for (attempt in 0 until 20) {
            PlatformFinalization.drain()
            if (weak.get() == null && cleaned.load() == 1) break
        }
        assertNull(weak.get())
        assertEquals(1, cleaned.load())
    }

    private fun abandonOnlyTypedReference(
        factory: WinRTDelegateFactory,
        cleaned: AtomicInt,
    ): PlatformManagedWeakReference<WinRTDelegateReference> =
        factory.createNativeOwned(Any()).use { handle ->
            handle.addCleanupAction { cleaned.fetchAndAdd(1) }
            PlatformManagedWeakReference(handle.createReference())
        }

    @Test
    fun native_owner_transfers_once_and_survives_handle_close() = withFactory { factory, observed ->
        val cleaned = AtomicInt(0)
        factory.createNativeOwned(Any()).use { handle ->
            handle.addCleanupAction { cleaned.fetchAndAdd(1) }
            val first = handle.tryAcquireMarshalingReference()
            val second = handle.tryAcquireMarshalingReference()
            assertNotEquals(RawAddress.Null, first)
            assertEquals(first, second)
            WinRTDelegateReference(first, descriptor).use { reference ->
                handle.close()
                handle.releaseManagedReferenceForNativeOwnership()
                WinRTPlatformApi.releaseRaw(second)
                assertEquals(0, cleaned.load())
                reference.invokeAbi(listOf(41)).requireSuccess()
                assertEquals(41, observed.load())
            }
            assertEquals(1, cleaned.load())
        }
    }

    @Test
    fun ordinary_delegate_keeps_its_primary_identity_when_a_host_or_tracker_observes_it() = withFactory { factory, observed ->
        // C++/WinRT implements_delegate keeps its primary ABI address when another interface is queried.
        val target = Any()
        val cleaned = AtomicInt(0)
        factory.create(target).use { handle ->
            assertFailsWith<IllegalStateException> { handle.invokeForTesting(listOf(1)) }
            val first = handle.createReference()
            assertFailsWith<IllegalStateException> { handle.invokeForTesting(listOf(1)) }
            val witness = first.pointer.asRawAddress()
            WinRTPlatformApi.addRefRaw(witness)
            try {
                val binding = checkNotNull(winRTProjectionInboundBinding(witness.value))
                assertSame(target, binding.get())
                assertEquals(1, binding.host.state.addTrackerReference())
                try {
                    handle.addCleanupAction { cleaned.fetchAndAdd(1) }
                    handle.releaseManagedReferenceForNativeOwnership()
                    assertFailsWith<IllegalStateException> { handle.invokeForTesting(listOf(1)) }
                    handle.createReference().use { second ->
                        assertEquals(first.pointer, second.pointer)
                        handle.close()
                        first.close()
                        second.invokeAbi(listOf(-29)).requireSuccess()
                        assertEquals(-29, observed.load())
                    }
                } finally {
                    assertEquals(0, binding.host.state.releaseTrackerReference())
                }
                assertEquals(0, cleaned.load())
            } finally {
                first.close()
                handle.close()
                assertEquals(0u, WinRTPlatformApi.releaseRaw(witness))
            }
            assertEquals(1, cleaned.load())
        }
    }

    @Test
    fun simultaneous_first_delegate_borrows_publish_one_identity_and_balance_each_owner() = withFactory { factory, observed ->
        // implements_delegate owns one identity for every published copy, even
        // when the original handle is retired while callers are taking ownership.
        runBlocking {
            repeat(32) { attempt ->
                val handle = factory.create(Any())
                val start = CompletableDeferred<Unit>()
                val workers = List(6) { index ->
                    async(Dispatchers.Default) {
                        start.await()
                        when {
                            index == 0 && attempt % 2 == 1 -> {
                                handle.close()
                                null
                            }
                            index == 1 -> handle.tryCreateInterfaceReference(IID.IInspectable)?.use { other ->
                                val primary = other.queryInterface(descriptor.interfaceId).getOrThrow()
                                WinRTDelegateReference(primary.comPtr, descriptor)
                            }
                            else -> handle.tryCreateReference()
                        }
                    }
                }
                start.complete(Unit)
                val owners = workers.awaitAll().filterNotNull()
                if (attempt % 2 == 0) assertEquals(workers.size, owners.size)
                handle.close()
                assertNull(handle.tryCreateReference())
                if (owners.isNotEmpty()) {
                    val witness = owners.first().pointer.asRawAddress()
                    WinRTPlatformApi.addRefRaw(witness)
                    try {
                        for (owner in owners) {
                            assertEquals(witness, owner.pointer.asRawAddress())
                            owner.invokeAbi(listOf(attempt)).requireSuccess()
                            assertEquals(attempt, observed.load())
                        }
                    } finally {
                        owners.forEach { it.close() }
                        assertEquals(0u, WinRTPlatformApi.releaseRaw(witness))
                    }
                }
            }
        }
    }

    @Test
    fun ordinary_delegate_first_references_and_host_adoption_can_race_close() = withFactory { factory, _ ->
        runBlocking {
            repeat(24) {
                val handle = factory.create(Any())
                val first = handle.createReference()
                val witness = first.pointer.asRawAddress()
                WinRTPlatformApi.addRefRaw(witness)
                try {
                    val start = CompletableDeferred<Unit>()
                    val workers = List(5) { index ->
                        async(Dispatchers.Default) {
                            start.await()
                            when (index) {
                                0 -> handle.close()
                                1 -> handle.tryCreateInterfaceReference(IID.IInspectable)?.close()
                                else -> handle.tryCreateReference()?.use { assertEquals(first.pointer, it.pointer) }
                            }
                        }
                    }
                    start.complete(Unit)
                    workers.awaitAll()
                } finally {
                    handle.close()
                    first.close()
                    assertEquals(0u, WinRTPlatformApi.releaseRaw(witness))
                }
            }
        }
    }

    @Test
    fun typed_wrappers_independently_own_the_prepared_primary_interface() = withFactory { factory, observed ->
        // C++/WinRT delegate_base takes ownership of its typed pointer directly.
        // With an initial native owner only the first conversion can adopt it.
        for (handle in listOf(factory.createNativeOwned(Any()), factory.create(Any()))) {
            val cleaned = AtomicInt(0)
            handle.use {
                handle.addCleanupAction { cleaned.fetchAndAdd(1) }
                handle.createReference().use { first ->
                    handle.createReference().use { second ->
                        assertSame(descriptor, second.descriptor)
                        assertEquals(descriptor.interfaceId, first.interfaceId)
                        assertEquals(first.pointer, second.pointer)
                        handle.close()
                        first.close()
                        assertEquals(0, cleaned.load())
                        second.invokeAbi(listOf(73)).requireSuccess()
                        assertEquals(73, observed.load())
                    }
                    assertEquals(1, cleaned.load())
                }
            }
        }
    }

    @Test
    fun closing_an_unclaimed_initial_owner_releases_it_once() = withFactory { factory, _ ->
        val cleaned = AtomicInt(0)
        val handle = factory.createNativeOwned(Any())
        handle.addCleanupAction { cleaned.fetchAndAdd(1); handle.close() }
        handle.close()
        handle.close()
        assertEquals(1, cleaned.load())
        assertEquals(RawAddress.Null, handle.tryAcquireMarshalingReference())
        assertNull(handle.tryCreateReference())
    }

    @Test
    fun wrapped_and_inspectable_acquisitions_consume_the_initial_owner() = withFactory { factory, _ ->
        for (wrapped in listOf(false, true)) {
            val cleaned = AtomicInt(0)
            factory.createNativeOwned(Any()).use { handle ->
                handle.addCleanupAction { cleaned.fetchAndAdd(1) }
                val reference = if (wrapped) requireNotNull(handle.tryCreateInterfaceReference(IID.IInspectable)) else {
                    ComObjectReference(handle.tryAcquireInspectableMarshalingReference().asRawComPtr(), IID.IInspectable)
                }
                reference.use {
                    handle.close()
                    assertEquals(0, cleaned.load())
                    it.queryInterface(descriptor.interfaceId).getOrThrow().close()
                }
                assertEquals(1, cleaned.load())
            }
        }
    }

    @Test
    fun unsupported_interface_releases_the_reserved_owner() = withFactory { factory, _ ->
        val cleaned = AtomicInt(0)
        factory.createNativeOwned(Any()).use { handle ->
            handle.addCleanupAction { cleaned.fetchAndAdd(1) }
            assertFailsWith<WinRTUnsupportedOperationException> {
                handle.tryCreateInterfaceReference(Guid("b2602874-f9cb-4074-a3c9-14279f64c781"))
            }
            assertEquals(1, cleaned.load())
        }
    }

    @Test
    fun tracker_ownership_outlives_the_first_native_owner() = withFactory { factory, _ ->
        val target = Any()
        val cleaned = AtomicInt(0)
        factory.createNativeOwned(target).use { handle ->
            handle.addCleanupAction { cleaned.fetchAndAdd(1) }
            val pointer = handle.tryAcquireMarshalingReference()
            val binding = requireNotNull(winRTProjectionInboundBinding(pointer.value))
            assertSame(target, binding.get())
            assertEquals(1, binding.host.state.addTrackerReference())
            WinRTPlatformApi.releaseRaw(pointer)
            assertEquals(0, cleaned.load())
            assertEquals(0, binding.host.state.currentReferenceCount())
            assertEquals(0, binding.host.state.releaseTrackerReference())
            assertEquals(1, cleaned.load())
        }
    }

    @Test
    fun concurrent_first_acquisitions_and_close_release_exactly_the_owned_references() = withFactory { factory, _ ->
        runBlocking {
            repeat(32) {
                val cleaned = AtomicInt(0)
                val handle = factory.createNativeOwned(Any())
                handle.addCleanupAction { cleaned.fetchAndAdd(1) }
                val start = CompletableDeferred<Unit>()
                val workers = List(5) { index ->
                    async(Dispatchers.Default) {
                        start.await()
                        if (index == 0) {
                            handle.close()
                            RawAddress.Null
                        } else handle.tryAcquireMarshalingReference()
                    }
                }
                start.complete(Unit)
                val references = workers.awaitAll().filter { it != RawAddress.Null }
                if (references.isNotEmpty()) assertEquals(0, cleaned.load())
                references.forEach { WinRTPlatformApi.releaseRaw(it) }
                handle.close()
                assertEquals(1, cleaned.load())
            }
        }
    }
}
