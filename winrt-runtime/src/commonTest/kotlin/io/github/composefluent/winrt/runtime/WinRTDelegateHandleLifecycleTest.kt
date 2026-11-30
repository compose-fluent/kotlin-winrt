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
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@OptIn(ExperimentalAtomicApi::class)
class WinRTDelegateHandleLifecycleTest {
    @Test
    fun closed_scalar_callback_preserves_signed_and_floating_words_and_the_return_slot() {
        // C++/WinRT delegate Invoke receives five inputs followed by a typed out pointer.
        // The public Kotlin bridge gives its callback just the projected inputs.
        val descriptor = WinRTDelegateDescriptor(
            Guid("ba568ed5-ad26-4a7a-9c53-366763e1f67c"),
            listOf(WinRTDelegateValueKind.INT8, WinRTDelegateValueKind.FLOAT, WinRTDelegateValueKind.UINT32,
                WinRTDelegateValueKind.DOUBLE, WinRTDelegateValueKind.INT64),
            WinRTDelegateValueKind.INT32,
        )
        val expected = listOf((-103).toByte(), -4.25f, UInt.MAX_VALUE, -75.125, Long.MIN_VALUE)
        var calls = 0
        WinRTDelegateBridge.createDelegate(descriptor) { args ->
            assertEquals(expected, args)
            ++calls
            -31415
        }.use { handle ->
            handle.createReference().use { reference ->
                handle.releaseManagedReferenceForNativeOwnership()
                assertEquals(-31415, reference.invoke(expected))
                assertEquals(1, calls)
            }
        }
    }

    @Test
    fun shared_raw_delegate_layout_selects_each_exported_callback_and_preserves_boxed_dispatch() {
        // A C++/WinRT delegate has a type-level Invoke entry and per-instance captures.
        // CsWinRT also exposes the closed delegate's IReference interface on the CCW.
        val descriptor = WinRTDelegateDescriptor(
            Guid("c30d5586-0613-42ae-9fcf-09b44c4dd7e1"), listOf(WinRTDelegateValueKind.INT32),
        )
        val deliveries = mutableListOf<Int>()
        fun raw(offset: Int) = WinRTDelegateBridge.createUnitDelegateRaw(
            descriptor, { deliveries += offset - (it.single() as Int) },
            ComRawWordCallback { word, _, _, _, _, _, _ ->
                deliveries += offset + word.toInt()
                KnownHResults.S_OK.value
            },
        )
        raw(10).use { first ->
            val a = first.createReference()
            first.releaseManagedReferenceForNativeOwnership()
            a.use {
                WinRTDelegateBridge.createDelegate(descriptor) { args -> deliveries += (args.single() as Int) * 2 }.use { boxed ->
                    raw(30).use { second ->
                        second.invokeForTesting(listOf(3))
                        second.createReference().use { b ->
                            a.invokeAbi(listOf(-4)).requireSuccess()
                            boxed.createReference().use { it.invokeAbi(listOf(5)).requireSuccess() }
                            b.invokeAbi(listOf(-6)).requireSuccess()
                            a.invokeAbi(listOf(8)).requireSuccess()
                        }
                    }
                }
            }
        }
        assertEquals(listOf(27, 6, 10, 24, 18), deliveries)
    }

    @Test
    fun distinct_compatibility_callback_releases_without_dropping_an_escaped_static_target() {
        // CsWinRT's delegate marshaller independently owns the ABI target. Kotlin's
        // optional testing callback must remain strong only while the handle owns it.
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("b2602874-f9cb-4074-a3c9-14279f64c77b"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ ->
            KnownHResults.S_OK.value
        }.use { entry ->
            val fixture = separateCallbackFixture(descriptor, entry.pointer)
            val handle = fixture.handle
            try {
                repeat(3) { PlatformFinalization.drain() }
                assertCompatibilityCallbackAlive(fixture)
                handle.createReference().use { escaped ->
                    handle.close()
                    repeat(12) { PlatformFinalization.drain() }
                    assertNull(fixture.callback.get())
                    assertEscapedStaticTargetAlive(fixture, escaped)
                }
                repeat(12) { PlatformFinalization.drain() }
                assertNull(fixture.target.get())
            } finally {
                handle.close()
            }
        }
    }

    // Keep observed weak targets out of the collecting caller's Native debug root frame.
    private fun assertCompatibilityCallbackAlive(fixture: SeparateCallbackFixture) {
        assertNotNull(fixture.callback.get())
        assertEquals(Unit, fixture.handle.invokeForTesting(emptyList()))
        assertEquals(1, fixture.calls.load())
    }

    private fun assertEscapedStaticTargetAlive(
        fixture: SeparateCallbackFixture,
        escaped: WinRTDelegateReference,
    ) {
        assertNotNull(fixture.target.get())
        assertEquals(Unit, escaped.invoke(emptyList()))
    }

    private fun separateCallbackFixture(
        descriptor: WinRTDelegateDescriptor,
        entry: RawAddress,
    ): SeparateCallbackFixture {
        val target = Any()
        val calls = AtomicInt(0)
        val callback: (List<Any?>) -> Unit = { calls.fetchAndAdd(1); Unit }
        val handle = WinRTDelegateBridge.createUnitDelegateStatic(descriptor, target, entry, callback)
        return SeparateCallbackFixture(
            handle, PlatformManagedWeakReference(callback), PlatformManagedWeakReference(target), calls,
        )
    }

    private data class SeparateCallbackFixture(
        val handle: WinRTDelegateHandle,
        val callback: PlatformManagedWeakReference<(List<Any?>) -> Unit>,
        val target: PlatformManagedWeakReference<Any>,
        val calls: AtomicInt,
    )

    @Test
    fun delegate_output_references_keep_independent_ownership_after_handle_close() {
        // CsWinRT 3 ObjectReferenceValue.DetachThisPtrUnsafe transfers one native reference.
        // Each ABI recipient must keep the callback alive independently of the managed handle.
        val cleanupCalls = AtomicInt(0)
        val handle = WinRTDelegateBridge.createDelegate(
            iid = Guid("b2602874-f9cb-4074-a3c9-14279f64c776"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.INT32,
        ) { 37 }.also { it.addCleanupAction { cleanupCalls.fetchAndAdd(1) } }
        val first = requireNotNull(
            WinRTDelegateReference.fromAbi(MarshalDelegate.fromManaged(handle), handle.descriptor),
        )
        try {
            val second = requireNotNull(
                WinRTDelegateReference.fromAbi(MarshalDelegate.fromManaged(handle), handle.descriptor),
            )
            second.use {
                handle.close()
                PlatformFinalization.drain()
                assertEquals(0, cleanupCalls.load())
                assertEquals(37, first.invoke(emptyList()))
                first.close()
                assertEquals(0, cleanupCalls.load())
                assertEquals(37, second.invoke(emptyList()))
            }
            assertEquals(1, cleanupCalls.load())
        } finally {
            first.close()
            handle.close()
        }
        assertEquals(1, cleanupCalls.load())
    }

    @Test
    fun delegate_output_rejects_closed_handles_and_preserves_null() {
        assertEquals(PlatformAbi.nullPointer, MarshalDelegate.fromManaged(null))
        assertEquals(PlatformAbi.nullPointer, MarshalDelegate.fromProjected(null))
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("b2602874-f9cb-4074-a3c9-14279f64c777"),
            parameterKinds = emptyList(),
        ) {}
        handle.close()
        assertFailsWith<WinRTObjectDisposedException> { MarshalDelegate.fromManaged(handle) }
    }

    @Test
    fun delegate_array_releases_each_owned_reference_on_close() {
        // CsWinRT 3 WindowsRuntimeUnknownArrayMarshaller.Free releases every element.
        val cleanupCalls = AtomicInt(0)
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("b2602874-f9cb-4074-a3c9-14279f64c778"),
            parameterKinds = emptyList(),
        ) {}.also { it.addCleanupAction { cleanupCalls.fetchAndAdd(1) } }
        try {
            requireNotNull(MarshalDelegate.fromManagedArray(arrayOf(handle, null, handle))).use { array ->
                assertEquals(3, array.length)
                assertEquals(PlatformAbi.nullPointer, PlatformAbi.readPointerAt(array.data, 1))
                handle.close()
                assertEquals(0, cleanupCalls.load())
            }
            assertEquals(1, cleanupCalls.load())
        } finally {
            handle.close()
        }
    }

    @Test
    fun delegate_array_rolls_back_references_when_a_later_element_is_closed() {
        // CsWinRT 3 WindowsRuntimeReferenceTypeArrayMarshaller.ConvertToUnmanaged releases
        // the completed prefix if a later element cannot be marshaled.
        val cleanupCalls = AtomicInt(0)
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("b2602874-f9cb-4074-a3c9-14279f64c779"),
            parameterKinds = emptyList(),
        ) {}.also { it.addCleanupAction { cleanupCalls.fetchAndAdd(1) } }
        val closedHandle = WinRTDelegateBridge.createUnitDelegate(
            iid = Guid("b2602874-f9cb-4074-a3c9-14279f64c77a"),
            parameterKinds = emptyList(),
        ) {}
        closedHandle.close()
        try {
            assertFailsWith<WinRTObjectDisposedException> {
                MarshalDelegate.fromManagedArray(arrayOf(handle, null, handle, closedHandle))?.close()
            }
            assertEquals(0, cleanupCalls.load())
        } finally {
            handle.close()
        }
        assertEquals(1, cleanupCalls.load())
    }

    @Test
    fun object_delegate_marshaler_preserves_escaped_ownership_after_close() {
        // CsWinRT 3 WindowsRuntimeObjectMarshaller requests IInspectable from the managed CCW.
        // Disposing that input owner must leave another interface's native reference callable.
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("b2602874-f9cb-4074-a3c9-14279f64c774"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.INT32,
        )
        val cleanupCalls = AtomicInt(0)
        val marshaler = WinRTObjectMarshaller.createMarshaler(projectedDelegate(descriptor, cleanupCalls))
        try {
            ComObjectReference(marshaler.abi.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true).use { borrowed ->
                borrowed.queryInterface(IID.IInspectable).getOrThrow().use { inspectable ->
                    assertEquals(marshaler.abi, inspectable.pointer.asRawAddress())
                }
                borrowed.queryInterface(descriptor.interfaceId).getOrThrow().use { retained ->
                    marshaler.close()
                    marshaler.close()
                    PlatformFinalization.drain()
                    assertEquals(0, cleanupCalls.load())
                    WinRTDelegateReference(retained.comPtr, descriptor).use { callable ->
                        assertEquals(37, callable.invoke(emptyList()))
                    }
                }
            }
            assertEquals(1, cleanupCalls.load())
        } finally {
            marshaler.close()
        }
        assertEquals(1, cleanupCalls.load())
    }

    @Test
    fun abandoned_object_delegate_marshaler_releases_its_owned_reference() {
        // Kotlin's public AutoCloseable marshaler preserves its existing Cleaner fallback
        // in addition to CsWinRT ObjectReferenceValue's deterministic Dispose contract.
        val cleanupCalls = AtomicInt(0)
        val abandoned = abandonObjectDelegateMarshaler(cleanupCalls)
        for (attempt in 0 until 20) {
            PlatformFinalization.drain()
            if (abandoned.get() == null && cleanupCalls.load() == 1) break
        }
        assertNull(abandoned.get())
        assertEquals(1, cleanupCalls.load())
    }

    private fun abandonObjectDelegateMarshaler(
        cleanupCalls: AtomicInt,
    ): PlatformManagedWeakReference<WinRTObjectMarshaler> {
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("b2602874-f9cb-4074-a3c9-14279f64c775"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.INT32,
        )
        val marshaler = WinRTObjectMarshaller.createMarshaler(projectedDelegate(descriptor, cleanupCalls))
        return PlatformManagedWeakReference(marshaler)
    }

    private fun projectedDelegate(
        descriptor: WinRTDelegateDescriptor,
        cleanupCalls: AtomicInt,
    ): WinRTProjectedDelegate = object : WinRTProjectedDelegate {
        override fun createWinRTDelegateHandle(): WinRTDelegateHandle =
            WinRTDelegateBridge.createDelegate(
                iid = descriptor.interfaceId,
                parameterKinds = descriptor.parameterKinds,
                returnKind = descriptor.returnKind,
            ) { 37 }.also { handle ->
                handle.addCleanupAction { cleanupCalls.fetchAndAdd(1) }
            }
    }

    @Test
    fun concurrent_close_and_native_handoff_release_the_managed_ownership_once() = runBlocking {
        // CsWinRT 3 WindowsRuntimeObjectReference.Lifecycle uses independent bits
        // in one atomic word. Disposal must preserve a native caller's COM owner.
        val cleanupCalls = AtomicInt(0)
        val secondCleanupCalls = AtomicInt(0)
        val handle = WinRTDelegateBridge.createDelegate(
            iid = Guid("b2602874-f9cb-4074-a3c9-14279f64c773"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.INT32,
        ) { 37 }
        handle.addCleanupAction {
            cleanupCalls.fetchAndAdd(1)
            handle.close() // Cleanup may reenter an already claimed disposal.
        }
        handle.addCleanupAction { secondCleanupCalls.fetchAndAdd(1) }
        try {
            handle.createReference().use { reference ->
                val start = CompletableDeferred<Unit>()
                val workers = List(4) { index ->
                    async(Dispatchers.Default) {
                        start.await()
                        repeat(64) {
                            if (index % 2 == 0) handle.close()
                            else handle.releaseManagedReferenceForNativeOwnership()
                        }
                    }
                }
                start.complete(Unit)
                workers.awaitAll()
                assertFailsWith<WinRTObjectDisposedException> { handle.createReference() }
                assertEquals(RawAddress.Null, handle.tryAcquireMarshalingReference())
                assertEquals(37, reference.invoke(emptyList()))
                assertEquals(0, cleanupCalls.load())
                assertEquals(0, secondCleanupCalls.load())
            }
            assertEquals(1, cleanupCalls.load())
            assertEquals(1, secondCleanupCalls.load())
        } finally {
            handle.close()
        }
        assertEquals(1, cleanupCalls.load())
        assertEquals(1, secondCleanupCalls.load())
    }
}
