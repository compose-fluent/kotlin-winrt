package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private class DirectCallSiteDelegate(val iid: Guid) : WinRTProjectedDelegate {
    var created = 0
    override fun createWinRTDelegateHandle(): WinRTDelegateHandle {
        created++
        return WinRTDelegateBridge.createUnitDelegate(iid, emptyList()) {}
    }
}

@WinRTProjectionCallSite
private fun passDirectDelegate(receiver: ComObjectReference, slot: Int, value: DirectCallSiteDelegate?): Unit =
    TODO("Lowered to an owned ABI delegate local")

private class NativeDirectCallSiteDelegate(override val nativeObject: ComObjectReference) : WinRTProjectedDelegate, IWinRTObject {
    override fun createWinRTDelegateHandle(): WinRTDelegateHandle = error("Native delegates must be unwrapped.")
}

@WinRTProjectionCallSite
private fun passProjectedDelegate(receiver: ComObjectReference, slot: Int, value: WinRTProjectedDelegate?): Unit =
    TODO("Lowered to an owned ABI delegate local")

@WinRTProjectionCallSite
private fun passBoxedDelegate(
    receiver: ComObjectReference,
    slot: Int,
    @WinRTProjectionParameter(abiType = "System.Object") value: Any?,
): Unit =
    TODO("Lowered to a call-scoped IInspectable input")

class DirectDelegateCallSiteTest {
    @Test
    fun generated_delegate_shares_one_ccw_across_typed_boxed_and_call_scoped_owners() {
        // CsWinRT WindowsRuntimeDelegateMarshaller.ConvertToUnmanaged/BoxToUnmanaged
        // use the same ComWrappers identity, with one independent owner per result.
        val descriptor = WinRTDelegateDescriptor(Guid("397dc211-1ac5-4e36-a603-87a4728a017d"), emptyList())
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ ->
            KnownHResults.S_OK.value
        }.use { entry ->
            val factory = WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer)
            val delegate = object : WinRTManagedDelegateStorage(), WinRTProjectedDelegate {
                override val delegateCcwFactory: WinRTDelegateFactory get() = factory
                override fun createWinRTDelegateHandle(): WinRTDelegateHandle =
                    error("The prepared static factory owns generated delegate marshaling.")
            }
            var cleaned = 0
            val first = MarshalDelegate.fromProjected(delegate)
            try {
                val local = checkNotNull(MarshalDelegate.tryAcquireLocalCallReference(delegate))
                local.addCleanupAction { cleaned++ }
                try {
                    assertEquals(first, MarshalDelegate.localCallReferenceAbi(local))
                    ProjectedDelegateCcwCache.createReference(delegate).use { typed ->
                        assertEquals(first, typed.pointer.asRawAddress())
                        WinRTObjectMarshaller.createMarshaler(delegate).use { boxed ->
                            assertSame(delegate, winRTProjectionInboundManagedValue(boxed.abi.value))
                            assertSame(delegate, winRTProjectionInboundManagedValue(first.value))
                            assertFailsWith<WinRTUnsupportedOperationException> {
                                ProjectedDelegateCcwCache.createReference(
                                    delegate, Guid("a4e1a098-2e54-491f-a4ec-85c61b136057"),
                                )
                            }
                        }
                    }
                } finally {
                    MarshalDelegate.disposeLocalCallReference(local)
                }
                // The first native owner survives every temporary and failed QI.
                assertEquals(0, cleaned)
                assertSame(delegate, winRTProjectionInboundManagedValue(first.value))
            } finally {
                WinRTPlatformApi.releaseRaw(first)
            }
            assertEquals(1, cleaned)
            assertNull(delegate.cachedDelegateCcw)
        }
    }

    @Test
    fun retiring_an_old_delegate_host_leaves_the_live_successor_published() {
        // CsWinRT's shared ComWrappers identity lasts as long as a native owner.
        val descriptor = WinRTDelegateDescriptor(Guid("cc85129b-86ff-467c-9fb0-a7d17e82d3f4"), emptyList())
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ ->
            KnownHResults.S_OK.value
        }.use { entry ->
            val factory = WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer)
            val delegate = object : WinRTManagedDelegateStorage(), WinRTProjectedDelegate {
                override val delegateCcwFactory: WinRTDelegateFactory get() = factory
                override fun createWinRTDelegateHandle(): WinRTDelegateHandle = factory.create(this)
            }
            val old = MarshalDelegate.fromProjected(delegate)
            val lease = tryBeginInspectableInput(delegate)
            try {
                assertSame(delegate.cachedDelegateCcw, lease)
                ProjectedDelegateCcwCache.clearForTests()
                assertSame(delegate, winRTProjectionInboundManagedValue(inspectableInputPointer(lease).value))
            } finally {
                endInspectableInput(lease)
            }
            val next = try {
                MarshalDelegate.fromProjected(delegate)
            } finally {
                WinRTPlatformApi.releaseRaw(old)
            }
            try {
                val again = MarshalDelegate.fromProjected(delegate)
                try {
                    assertEquals(next, again)
                    assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(next))
                } finally {
                    WinRTPlatformApi.releaseRaw(again)
                }
            } finally {
                WinRTPlatformApi.releaseRaw(next)
            }
            assertNull(delegate.cachedDelegateCcw)
        }
    }

    @Test
    fun delegate_inputs_release_their_original_owner_after_reentrant_cache_replacement() {
        // CsWinRT DelegateMarshaller and ObjectMarshaller use ObjectReferenceValue for the call.
        // Its disposal must keep that owner even when a reentrant marshal replaces the cache.
        val descriptor = WinRTDelegateDescriptor(Guid("01cb9ebd-9fe8-49dd-ae14-836750b7dc5b"), emptyList())
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ ->
            KnownHResults.S_OK.value
        }.use { entry ->
            val factory = WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer)
            for (boxed in listOf(false, true)) {
                for (fail in listOf(false, true)) {
                    var originalCleaned = 0
                    var replacementCleaned = 0
                    val delegate = object : WinRTManagedDelegateStorage(), WinRTProjectedDelegate {
                        override val delegateCcwFactory: WinRTDelegateFactory get() = factory
                        override fun createWinRTDelegateHandle(): WinRTDelegateHandle = factory.create(this)
                    }
                    val method = WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Pointer)) { args ->
                        val originalPointer = args.single() as RawAddress
                        checkNotNull(delegate.cachedDelegateCcw as? WinRTInspectableComObject).addCleanupAction { originalCleaned++ }
                        ProjectedDelegateCcwCache.clearForTests()
                        val replacement = checkNotNull(MarshalDelegate.tryAcquireLocalCallReference(delegate))
                        replacement.addCleanupAction { replacementCleaned++ }
                        try {
                            val replacementPointer = if (boxed) replacement.initialInspectableReference()
                                else MarshalDelegate.localCallReferenceAbi(replacement)
                            assertNotEquals(originalPointer, replacementPointer)
                        } finally {
                            MarshalDelegate.disposeLocalCallReference(replacement)
                        }
                        assertEquals(1, replacementCleaned)
                        assertEquals(0, originalCleaned)
                        IUnknownReference(originalPointer.asRawComPtr(), preventReleaseOnDispose = true).use { original ->
                            original.queryInterface(descriptor.interfaceId).getOrThrow().use { assertTrue(!it.isDisposed) }
                        }
                        if (fail) KnownHResults.E_FAIL.value else KnownHResults.S_OK.value
                    }
                    try {
                        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, listOf(method)))).use { host ->
                            host.createPrimaryReference().use { receiver ->
                                val invoke = {
                                    if (boxed) passBoxedDelegate(receiver, 6, delegate)
                                    else passProjectedDelegate(receiver, 6, delegate)
                                }
                                if (fail) assertFailsWith<WinRTRuntimeException> { invoke() }
                                else invoke()
                            }
                        }
                        assertEquals(1, originalCleaned)
                        assertEquals(1, replacementCleaned)
                    } finally {
                        ProjectedDelegateCcwCache.clearForTests()
                    }
                }
            }
        }
    }

    @Test
    fun native_delegate_argument_survives_original_wrapper_disposal_and_releases_on_failure() {
        // WindowsRuntimeDelegateMarshaller uses the native delegate's exact
        // interface. A scoped ABI owner must outlive explicit RCW disposal.
        val iid = Guid("409e5fc9-c3ef-4e0a-b270-2bde6a96b147")
        for (borrowed in listOf(false, true)) for (fail in listOf(false, true)) {
            var cleaned = 0
            var survived = false
            val handle = WinRTDelegateBridge.createUnitDelegate(iid, emptyList()) {}
            handle.addCleanupAction { cleaned++ }
            val owningReference = handle.createReference()
            val projected = NativeDirectCallSiteDelegate(if (borrowed) {
                IUnknownReference(owningReference.pointer, iid, preventReleaseOnDispose = true)
            } else owningReference)
            assertNull(tryBeginInspectableInput(projected))
            handle.releaseManagedReferenceForNativeOwnership()
            val method = WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Pointer)) { args ->
                val raw = args[0] as RawAddress
                // A borrowed wrapper cannot protect its external owner's COM reference.
                assertEquals(if (borrowed) 2u else 1u, WinRTInspectableComObject.tryProbeReferenceCount(raw))
                projected.nativeObject.close()
                owningReference.close()
                assertEquals(0, cleaned)
                IUnknownReference((args[0] as RawAddress).asRawComPtr(), preventReleaseOnDispose = true).use { input ->
                    input.queryInterface(iid).getOrThrow().use { assertTrue(!it.isDisposed) }
                }
                survived = true
                if (fail) KnownHResults.E_FAIL.value else KnownHResults.S_OK.value
            }
            try {
                WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, listOf(method)))).use { host ->
                    host.createPrimaryReference().use { receiver ->
                        if (fail) assertFailsWith<WinRTRuntimeException> { passProjectedDelegate(receiver, 6, projected) }
                        else passProjectedDelegate(receiver, 6, projected)
                    }
                }
                assertTrue(survived)
                assertEquals(1, cleaned)
            } finally {
                projected.nativeObject.close()
                owningReference.close()
                handle.close()
            }
        }
    }

    @Test
    fun native_retained_delegate_outlives_the_call_scoped_abi_local() {
        // WindowsRuntimeObjectReferenceValue.Dispose releases only the input
        // owner. A callee's independent AddRef can escape the synchronous call.
        for (boxed in listOf(false, true)) {
            val delegate = DirectCallSiteDelegate(Guid("8f89e43d-030b-4639-b185-b1f7a10c8d4f"))
            var escaped = RawAddress.Null
            val method = WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Pointer)) { args ->
                escaped = args[0] as RawAddress
                WinRTPlatformApi.addRefRaw(escaped)
                KnownHResults.S_OK.value
            }
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, listOf(method)))).use { host ->
                host.createPrimaryReference().use { receiver ->
                    if (boxed) passBoxedDelegate(receiver, 6, delegate)
                    else passDirectDelegate(receiver, 6, delegate)
                }
            }
            IUnknownReference(escaped.asRawComPtr()).use { retained ->
                retained.queryInterface(delegate.iid).getOrThrow().use { assertTrue(!it.isDisposed) }
            }
            assertEquals(1, delegate.created)
        }
    }

    @Test
    fun direct_factory_preserves_null_iid_and_failure_cleanup() {
        // CsWinRT MarshalDelegate.CreateMarshaler: exact delegate IID and call-scoped ownership.
        ComWrappersSupport.clearRegistriesForTests()
        val iid = Guid("0c45fd17-71db-4922-9b5d-69af276774ac")
        val delegate = DirectCallSiteDelegate(Guid("0155127c-e287-4c03-b49f-787601d0658b"))
        var receivedNull = false
        var fail = false
        val method = WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Pointer)) { args ->
            val pointer = args[0] as RawAddress
            receivedNull = PlatformAbi.isNull(pointer)
            if (!receivedNull) {
                IUnknownReference(pointer.asRawComPtr(), preventReleaseOnDispose = true).use { reference ->
                    reference.queryInterface(delegate.iid).getOrThrow().use { queried -> assertTrue(!queried.isDisposed) }
                }
            }
            if (fail) KnownHResults.E_FAIL.value else 0
        }
        try {
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method))), defaultInterfaceId = iid).use { host ->
                host.createPrimaryReference().use { receiver ->
                    passDirectDelegate(receiver, 6, null)
                    assertTrue(receivedNull)
                    passDirectDelegate(receiver, 6, delegate)
                    fail = true
                    assertFailsWith<WinRTRuntimeException> { passDirectDelegate(receiver, 6, delegate) }
                    fail = false
                    passDirectDelegate(receiver, 6, delegate)
                    // Each call owns its delegate CCW only for the synchronous ABI call. The
                    // callback releases its queried interface, so the host is retired before
                    // the next marshal; the failing invocation must clean up the same way.
                    assertEquals(3, delegate.created)
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }
}
