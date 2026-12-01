package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

private class MetadataMarshaledResult private constructor(
    override val nativeObject: ComObjectReference,
) : IWinRTObject {
    init { ComWrappersSupport.registerRuntimeClassWrapper(this, nativeObject) }

    companion object Metadata {
        val DEFAULT_INTERFACE_IID = Guid("dbe84762-c226-4799-a2bc-2e54dc285671")
        val TYPE_HANDLE = WinRTTypeHandle("test.MetadataMarshaledResult", DEFAULT_INTERFACE_IID)
        val MARSHALING_TYPE = WinRTObjectReferenceMarshalingType.Agile
        var factoryCalls = 0

        fun wrapOwned(pointer: RawAddress): MetadataMarshaledResult {
            factoryCalls++
            return wrap(InspectableReference(pointer.asRawComPtr(), DEFAULT_INTERFACE_IID, MARSHALING_TYPE))
        }

        fun wrap(reference: IInspectableReference): MetadataMarshaledResult =
            ComWrappersSupport.wrapSealedRuntimeClass(reference, MetadataMarshaledResult::class) {
                MetadataMarshaledResult(castOwnedInspectableReference(it, DEFAULT_INTERFACE_IID))
            }
    }
}

private object SealedResultCallSite {
    @WinRTProjectionCallSite(returnAbiType = "io.github.composefluent.winrt.runtime.MetadataMarshaledResult")
    fun factory(reference: ComObjectReference, slot: Int): IInspectableReference = TODO("compiler lowered")

    @WinRTProjectionCallSite
    fun read(reference: ComObjectReference, slot: Int): MetadataMarshaledResult = TODO("compiler lowered")
}

class SealedRuntimeClassReturnNativeTest {
    @Test
    fun sealed_result_uses_metadata_without_probes_and_consumes_owned_references() {
        // CsWinRT code_writers.h's sealed ComWrappers callback forwards both the
        // default IID and get_marshaling_type_name to CreateObjectReferenceUnsafe.
        ComWrappersSupport.clearRegistriesForTests()
        MetadataMarshaledResult.factoryCalls = 0
        var probes = 0
        var fail = false
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(MetadataMarshaledResult.DEFAULT_INTERFACE_IID, emptyList()),
                WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()),
            ),
            defaultInterfaceId = MetadataMarshaledResult.DEFAULT_INTERFACE_IID,
            queryInterfaceFallback = { iid ->
                if (iid == IID.IAgileObject || iid == IID.IMarshal) probes++
                null
            },
        ).use { resultHost ->
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(
                IID.IInspectable,
                listOf(WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                    PlatformAbi.writePointer(args.single() as RawAddress,
                        checkNotNull(resultHost.tryCreateDetachedReference(MetadataMarshaledResult.DEFAULT_INTERFACE_IID)))
                    if (fail) KnownHResults.E_FAIL.value else KnownHResults.S_OK.value
                }),
            ))).use { getterHost ->
                getterHost.createReference(IID.IInspectable).use { receiver ->
                    val first = SealedResultCallSite.read(receiver, 6)
                    try {
                        assertEquals(MetadataMarshaledResult.DEFAULT_INTERFACE_IID, first.nativeObject.interfaceId)
                        assertTrue(first.nativeObject.comPtr.support.callsAreFreeThreaded)
                        assertSame(first, SealedResultCallSite.read(receiver, 6))
                        assertEquals(1, MetadataMarshaledResult.factoryCalls)
                        assertEquals(0, probes)
                        assertEquals(2, resultHost.state.currentReferenceCount())
                    } finally { first.nativeObject.close() }
                    assertEquals(1, resultHost.state.currentReferenceCount())
                    SealedResultCallSite.factory(receiver, 6).use { factoryReference ->
                        assertEquals(MetadataMarshaledResult.DEFAULT_INTERFACE_IID, factoryReference.interfaceId)
                        assertTrue(factoryReference.comPtr.support.callsAreFreeThreaded)
                        assertEquals(0, probes)
                        assertEquals(2, resultHost.state.currentReferenceCount())
                    }
                    assertEquals(1, resultHost.state.currentReferenceCount())
                    fail = true
                    val failure = assertFailsWith<WinRTRuntimeException> { SealedResultCallSite.factory(receiver, 6) }
                    assertEquals(KnownHResults.E_FAIL, failure.hResult)
                    assertEquals(1, resultHost.state.currentReferenceCount())
                    assertFailsWith<WinRTRuntimeException> { SealedResultCallSite.read(receiver, 6) }
                    assertEquals(1, resultHost.state.currentReferenceCount())
                }
            }
        }
        ComWrappersSupport.clearRegistriesForTests()
    }
}
