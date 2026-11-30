package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WinRTProjectedObjectReferenceTest {
    // CsWinRT WindowsRuntimeDelegateMarshaller.ConvertToManaged/ConvertToUnmanaged:
    // a native delegate keeps its typed object reference and unwraps that same COM identity.
    private class Projection(owner: WinRTObjectReferenceOwner, type: WinRTTypeHandle) :
        WinRTProjectedObjectReference(owner, type), WinRTProjectedDelegate {
        override fun createWinRTDelegateHandle(): WinRTDelegateHandle =
            error("A projected native delegate must unwrap its existing reference.")
    }

    @Test
    fun generated_delegate_registration_survives_first_call_and_close_in_either_order() {
        // C++/WinRT take_ownership_from_abi keeps the returned delegate's original pointer.
        val iid = Guid("dbe43059-7dab-4673-879b-8ad71db5e918")
        val type = WinRTTypeHandle("test.GeneratedDelegate", iid)
        val factory = { owner: WinRTObjectReferenceOwner? ->
            object : WinRTGeneratedDelegateReference(owner) {
                override val primaryTypeHandle get() = type
            }
        }
        ComWrappersSupport.clearRegistriesForTests()
        try {
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, emptyList())), defaultInterfaceId = iid).use { host ->
                host.createPrimaryReference().use { source ->
                    fun project(factoryBlock: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference = factory): WinRTGeneratedDelegateReference =
                        checkNotNull(ComWrappersSupport.createRcwForOwnedGeneratedDelegate(source.acquireOwnedPointer().asRawAddress(), type, factoryBlock))
                    val count = host.state.currentReferenceCount()
                    assertFailsWith<IllegalStateException> { project { error("construction failed") } }
                    assertEquals(count, host.state.currentReferenceCount())
                    repeat(2) { firstCall ->
                        val delegate = project()
                        assertSame(delegate, delegate.nativeObject)
                        assertSame(delegate, project())
                        assertEquals(source.pointer, delegate.pointer)
                        assertEquals(iid, delegate.interfaceId)
                        if (firstCall == 1) delegate.beginCall()
                        delegate.close()
                        assertTrue(delegate.isDisposed)
                        assertEquals(iid, delegate.comPtr.interfaceId)
                        if (firstCall == 1) {
                            assertEquals(count + 1, host.state.currentReferenceCount())
                            delegate.endCall()
                        }
                        assertEquals(count, host.state.currentReferenceCount())
                        assertFailsWith<WinRTObjectDisposedException> { delegate.pointer }
                        delegate.close()
                    }
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun standard_delegate_fallback_probes_once_and_releases_a_failed_owner() {
        if (!PlatformRuntime.isWindows) return
        // C++/WinRT adopts the incoming interface directly. A non-agile managed
        // projection additionally owns its apartment context until construction or rollback.
        val iid = Guid("5ab41507-df41-4bae-8161-d8044f35dd90")
        val type = WinRTTypeHandle("Test.StandardDelegate", iid)
        assertNull(ComWrappersSupport.createRcwForOwnedGeneratedDelegate<WinRTGeneratedDelegateReference>(
            RawAddress.Null, type,
        ) { error("ABI null must bypass construction") })
        var probes = 0
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, emptyList())),
            defaultInterfaceId = iid,
            queryInterfaceFallback = { id ->
                if (id == IID.IAgileObject || id == IID.IMarshal) probes++
                null
            },
        ).use { host ->
            host.createPrimaryReference().use { source ->
                val baseline = host.state.currentReferenceCount()
                val expected = IllegalStateException("failed inside delegate factory")
                var supplied: ComPtr? = null
                probes = 0
                val failure = assertFailsWith<IllegalStateException> {
                    ComWrappersSupport.createRcwForOwnedGeneratedDelegate<WinRTGeneratedDelegateReference>(
                        source.acquireOwnedPointer().asRawAddress(), type,
                    ) { owner ->
                        supplied = owner as ComPtr
                        throw expected
                    }
                }
                assertSame(expected, failure)
                assertTrue(checkNotNull(supplied).isDisposed)
                assertEquals(2, probes)
                assertEquals(baseline, host.state.currentReferenceCount())
            }
        }
    }

    @Test
    fun delegate_input_keeps_the_pointer_live_through_close_and_detaches_an_independent_owner() {
        // C++/WinRT passes get_abi(delegate) for the duration of an input call.
        // A borrowed Kotlin reference needs its own AddRef during that same interval.
        val iid = Guid("b30b03db-582e-47a1-98c5-b145584dc3b8")
        val type = WinRTTypeHandle("test.HeldInput", iid)
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(iid, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
        )
        ComWrappersSupport.clearRegistriesForTests()
        try {
            WinRTInspectableComObject(interfaces, defaultInterfaceId = iid).use { host ->
                host.createPrimaryReference().use { source ->
                    val initial = host.state.currentReferenceCount()
                    val value = checkNotNull(
                        ComWrappersSupport.createRcwForOwnedGeneratedDelegate<WinRTGeneratedDelegateReference>(
                            source.acquireOwnedPointer().asRawAddress(), type,
                        ) { owner ->
                            object : WinRTGeneratedDelegateReference(owner) {
                                override val primaryTypeHandle get() = type
                            }
                        },
                    )
                    val owned = value.acquireOwnedPointer().asRawAddress()
                    try {
                        val input = MarshalDelegate.acquireFallbackCallAbi(null, value)
                        try {
                            assertEquals(owned, input)
                            assertEquals(initial + 2, host.state.currentReferenceCount())
                            value.close()
                            assertEquals(initial + 2, host.state.currentReferenceCount())
                        } finally {
                            MarshalDelegate.releaseFallbackCallAbi(value, input)
                        }
                        assertEquals(initial + 1, host.state.currentReferenceCount())
                    } finally {
                        WinRTPlatformApi.releaseRaw(owned)
                        value.close()
                    }
                    val borrowed = ComObjectReference(source.pointer, iid, preventReleaseOnDispose = true)
                    val input = MarshalDelegate.acquireFallbackCallAbi(null, borrowed)
                    try {
                        borrowed.close()
                        assertEquals(source.pointer.asRawAddress(), input)
                        assertEquals(initial + 1, host.state.currentReferenceCount())
                    } finally {
                        MarshalDelegate.releaseFallbackCallAbi(borrowed, input)
                    }
                    assertEquals(initial, host.state.currentReferenceCount())
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun cached_direct_reference_preserves_type_fallback_and_owned_miss() {
        // C++/WinRT's typed wrapper owns its pointer; Kotlin additionally preserves
        // ComWrappers identity and IWinRTObject's alternate-interface contract.
        ComWrappersSupport.clearRegistriesForTests()
        val iid = Guid("a31aef38-d1ac-4de7-a9c6-479e46b16636")
        val primary = WinRTTypeHandle("test.DirectCache", iid)
        val alias = WinRTTypeHandle("test.DirectAlias", IID.IUnknown)
        val unsupported = WinRTTypeHandle("test.Unsupported", IID.IActivationFactory)
        val host = WinRTInspectableComObject(
            listOf(WinRTInspectableInterfaceDefinition(iid, emptyList())),
            defaultInterfaceId = iid,
        )
        var probes = 0
        try {
            host.createPrimaryReference().use { source ->
                val projected = requireNotNull(ComWrappersSupport.createRcwForOwnedObjectReference(
                    source.acquireOwnedPointer().asRawAddress(), primary,
                ) { owner, type ->
                    object : WinRTProjectedObjectReference(owner, type) {
                        override fun isInterfaceImplemented(
                            interfaceType: WinRTTypeHandle,
                            throwIfNotImplemented: Boolean,
                        ): Boolean {
                            probes++
                            return interfaceType == alias
                        }
                    }
                })
                projected.use {
                    val pointer = source.pointer.asRawAddress()
                    val retained = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                    fun probe(type: WinRTTypeHandle): WinRTProjectedObjectReference? {
                        val owned = source.acquireOwnedPointer().asRawAddress()
                        val result = ComWrappersSupport.tryConsumeCachedRcwForOwnedComObject<WinRTProjectedObjectReference>(owned, type)
                        if (result == null) {
                            assertEquals(retained + 1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                            WinRTPlatformApi.releaseRaw(owned)
                        }
                        assertEquals(retained, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                        return result
                    }
                    assertSame(projected, probe(WinRTTypeHandle(primary.projectedTypeName, iid)))
                    assertEquals(0, probes)
                    assertSame(projected, probe(alias))
                    assertEquals(1, probes)
                    assertNull(probe(unsupported))
                    assertEquals(2, probes)
                }
            }
        } finally {
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun owned_null_does_not_construct_a_projection() {
        val result = ComWrappersSupport.createRcwForOwnedObjectReference<Projection>(
            RawAddress.Null, WinRTTypeHandle("test.NullDelegate", IID.IUnknown),
        ) { _, _ -> error("No owner exists for a null ABI result.") }
        assertNull(result)
    }

    @Test
    fun delegate_is_its_reference_and_keeps_identity_until_closed() {
        ComWrappersSupport.clearRegistriesForTests()
        val iid = Guid("a82ac317-623a-48b4-90d0-06fb731d181a")
        val type = WinRTTypeHandle("test.FusedDelegate", iid)
        var invoked = 0
        val handle = WinRTDelegateBridge.createUnitDelegate(iid, emptyList()) { invoked++ }
        var projected: Projection? = null
        var created = 0
        val factory: (WinRTObjectReferenceOwner, WinRTTypeHandle) -> Projection = { owner, handleType ->
            created++
            Projection(owner, handleType)
        }
        try {
            handle.createReference().use { source ->
                val pointer = source.pointer.asRawAddress()
                val retained = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                fun project(): Projection = requireNotNull(
                    ComWrappersSupport.createRcwForOwnedObjectReference(
                        source.acquireOwnedPointer().asRawAddress(), type, factory,
                    ),
                )
                val first = project()
                projected = first
                assertSame(first, first.nativeObject)
                assertSame(type, first.primaryTypeHandle)
                assertSame(first, first.getObjectReferenceForType(type))
                assertEquals(retained + 1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                assertEquals(
                    KnownHResults.S_OK.value,
                    ComVtableInvoker.invokeGeneric(
                        instance = first.pointer,
                        slot = WinRTDelegateVftblSlots.Invoke,
                        signature = WinRTDelegateAbiMarshaller.functionSignature(handle.descriptor),
                        args = LongArray(0),
                    ),
                )
                assertEquals(1, invoked)
                val marshaled = MarshalDelegate.fromProjected(first)
                try {
                    assertEquals(pointer, marshaled)
                } finally {
                    WinRTPlatformApi.releaseRaw(marshaled)
                }
                assertSame(first, project())
                assertEquals(1, created)
                assertEquals(retained + 1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                first.close()
                assertEquals(retained, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                val replacement = project()
                projected = replacement
                assertNotSame(first, replacement)
                assertEquals(2, created)
                replacement.close()
                assertEquals(retained, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            }
        } finally {
            projected?.close()
            handle.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun factory_failure_before_or_after_projection_construction_releases_once() {
        ComWrappersSupport.clearRegistriesForTests()
        val iid = Guid("fcfd04b5-0e04-4e0b-b086-1746acecd4d6")
        val type = WinRTTypeHandle("test.FusedFactoryFailure", iid)
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, emptyList())),
            defaultInterfaceId = iid,
        )
        try {
            host.createPrimaryReference().use { source ->
                val pointer = source.pointer.asRawAddress()
                val retained = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                for (construct in listOf(false, true)) {
                    var failedProjection: Projection? = null
                    val expected = IllegalStateException("factory failed")
                    val failure = assertFailsWith<IllegalStateException> {
                        ComWrappersSupport.createRcwForOwnedObjectReference<Projection>(
                            source.acquireOwnedPointer().asRawAddress(), type,
                        ) { owner, handleType ->
                            if (construct) failedProjection = Projection(owner, handleType)
                            throw expected
                        }
                    }
                    assertSame(expected, failure)
                    assertEquals(retained, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                    if (construct) assertTrue(requireNotNull(failedProjection).isDisposed)
                    failedProjection?.close()
                    PlatformFinalization.drain()
                    assertEquals(retained, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                }
            }
        } finally {
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun queried_interfaces_and_additional_data_share_the_reference_lifetime() {
        ComWrappersSupport.clearRegistriesForTests()
        val primary = WinRTTypeHandle("test.IFusedPrimary", Guid("ecbf2e52-eb34-45c2-8104-33951a5f30c4"))
        val secondary = WinRTTypeHandle("test.IFusedSecondary", Guid("05347c23-8e0a-4159-b5d2-65b36c148bbc"))
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(primary.interfaceId, emptyList()),
                WinRTInspectableInterfaceDefinition(secondary.interfaceId, emptyList()),
            ),
            defaultInterfaceId = primary.interfaceId,
        )
        try {
            host.createPrimaryReference().use { source ->
                val pointer = source.pointer.asRawAddress()
                val retained = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                requireNotNull(ComWrappersSupport.createRcwForOwnedObjectReference(
                    source.acquireOwnedPointer().asRawAddress(), primary, ::Projection,
                )).use { projected ->
                    val child = projected.getObjectReferenceForType(secondary)
                    assertSame(child, projected.getObjectReferenceForType(secondary))
                    assertSame(child, WinRTBorrowedReferenceSupport.tryGetReference(projected, secondary))
                    requireNotNull(ComWrappersSupport.tryUnwrapObject(projected, secondary)).use { independent ->
                        assertEquals(child.pointer, independent.pointer)
                        assertNotSame(child, independent)
                    }
                    val data = projected.getOrAddAdditionalTypeData(secondary) { Any() }
                    assertSame(data, projected.getOrAddAdditionalTypeData<Any>(secondary) { error("Already cached") })
                    projected.close()
                    assertTrue(child.isDisposed)
                    assertEquals(retained, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                }
            }
        } finally {
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }
}
