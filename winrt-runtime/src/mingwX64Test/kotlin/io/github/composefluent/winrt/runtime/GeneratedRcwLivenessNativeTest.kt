package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

private class GeneratedStyleResult private constructor(reference: IInspectableReference?) :
    WinRTObjectBase<IInspectableReference>(reference, Metadata.TYPE_HANDLE) {
    companion object Metadata {
        val DEFAULT_INTERFACE_IID = Guid("36152d53-77ac-4fb7-b549-2dd2e53599bf")
        val TYPE_HANDLE = WinRTTypeHandle("test.GeneratedStyleResult", DEFAULT_INTERFACE_IID)
        val MARSHALING_TYPE = WinRTObjectReferenceMarshalingType.Agile
        var factoryCalls = 0
        fun wrapOwned(pointer: RawAddress): GeneratedStyleResult {
            factoryCalls++
            return wrap(InspectableReference(pointer.asRawComPtr(), DEFAULT_INTERFACE_IID, MARSHALING_TYPE))
        }
        fun wrap(reference: IInspectableReference): GeneratedStyleResult =
            ComWrappersSupport.wrapSealedRuntimeClass(reference, GeneratedStyleResult::class) {
                GeneratedStyleResult(castOwnedInspectableReference(it, DEFAULT_INTERFACE_IID)).also { value ->
                    ComWrappersSupport.registerRuntimeClassWrapper(value, value.nativeObject)
                }
            }
        fun publishUninitialized(reference: ComObjectReference): GeneratedStyleResult =
            GeneratedStyleResult(null).also { ComWrappersSupport.registerRuntimeClassWrapper(it, reference) }
    }
}

private object GeneratedLivenessCallSite {
    @WinRTProjectionCallSite
    fun read(reference: ComObjectReference, slot: Int): GeneratedStyleResult? = TODO("compiler lowered")
}

class GeneratedRcwLivenessNativeTest {
    @Test
    fun typed_liveness_path_reuses_live_values_and_preserves_fallback_ownership() {
        // C++/WinRT typed consume adopts the returned reference. Kotlin's generated
        // native path must additionally keep ComWrappers identity and close semantics.
        ComWrappersSupport.clearRegistriesForTests()
        GeneratedStyleResult.factoryCalls = 0
        var fail = false
        var nullResult = false
        WinRTInspectableComObject(listOf(
            WinRTInspectableInterfaceDefinition(GeneratedStyleResult.DEFAULT_INTERFACE_IID, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()),
        ), defaultInterfaceId = GeneratedStyleResult.DEFAULT_INTERFACE_IID).use { resultHost ->
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable,
                listOf(WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                    PlatformAbi.writePointer(args.single() as RawAddress,
                        if (nullResult) RawAddress.Null else checkNotNull(resultHost.tryCreateDetachedReference(GeneratedStyleResult.DEFAULT_INTERFACE_IID)))
                    if (fail) KnownHResults.E_FAIL.value else KnownHResults.S_OK.value
                }),
            ))).use { getterHost ->
                getterHost.createReference(IID.IInspectable).use { receiver ->
                    val first = checkNotNull(GeneratedLivenessCallSite.read(receiver, 6))
                    assertSame(first, GeneratedLivenessCallSite.read(receiver, 6))
                    assertEquals(1, GeneratedStyleResult.factoryCalls)
                    assertEquals(2, resultHost.state.currentReferenceCount())
                    first.nativeObject.close()
                    val replacement = checkNotNull(GeneratedLivenessCallSite.read(receiver, 6))
                    assertNotSame(first, replacement)
                    assertEquals(2, GeneratedStyleResult.factoryCalls)
                    replacement.nativeObject.close()

                    resultHost.createReference(GeneratedStyleResult.DEFAULT_INTERFACE_IID).use { reference ->
                        val partial = GeneratedStyleResult.publishUninitialized(reference)
                        val complete = checkNotNull(GeneratedLivenessCallSite.read(receiver, 6))
                        assertNotSame(partial, complete)
                        complete.nativeObject.close()
                    }
                    assertEquals(1, resultHost.state.currentReferenceCount())
                    fail = true
                    assertFailsWith<WinRTRuntimeException> { GeneratedLivenessCallSite.read(receiver, 6) }
                    assertEquals(1, resultHost.state.currentReferenceCount())
                    fail = false
                    nullResult = true
                    assertNull(GeneratedLivenessCallSite.read(receiver, 6))
                    assertEquals(1, resultHost.state.currentReferenceCount())
                }
            }
        }
        ComWrappersSupport.clearRegistriesForTests()
    }
}
