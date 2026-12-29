@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)
package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@WinRTProjectionCallSite
private fun readFused(receiver: WinRTObjectBase<*>, slot: Int): Int = TODO("lower default call")

class FusedProjectionTest {
    private val iid = Guid("eb259bb0-953b-45df-bc1b-6cf3e970b23a")
    private val type = WinRTTypeHandle("Test.Fused", iid)

    private class Wrapper(bits: Long, canonical: Boolean, type: WinRTTypeHandle) :
        WinRTObjectBase<IInspectableReference>(null, type, bits, canonical, null), WinRTNativeProjectionInput

    @Test
    fun unpublishedRegistrationTransfersOnlyForLiveEmbeddedPointers() {
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, emptyList()))).use { host ->
            val initial = host.state.currentReferenceCount()
            for (persist in listOf(false, true)) {
                val value = Wrapper(checkNotNull(host.tryCreateDetachedReference(iid)).value, false, type)
                assertTrue(value.isFusedUnpublished)
                assertTrue(value.transferFusedToIdentity())
                assertFalse(value.transferFusedToIdentity())
                assertFalse(value.isFusedUnpublished)
                value.detachFusedFromIdentity(persist)
                assertEquals(!persist, value.isFusedUnpublished)
                if (persist) value.nativeObject.close() else value.closeFusedEmbeddedIfUnpublished()
                assertTrue(value.isObjectDisposed)
                assertFalse(value.isFusedUnpublished)
                assertEquals(initial, host.state.currentReferenceCount())
            }
        }
    }

    @Test
    fun literalWriteKeepsFusedLeaseAcrossReentrantCloseAndFailure() {
        lateinit var receiver: Wrapper
        val calls = mutableListOf<String>()
        val setter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
            calls += PlatformAbi.readHString(it.single() as RawAddress)
            assertFalse(receiver.hasMaterializedNativeObject)
            if (calls.size == 1) KnownHResults.S_OK.value else {
                receiver.nativeObject.close()
                assertFalse(receiver.isLiveFusedOrMaterialized())
                KnownHResults.E_FAIL.value
            }
        }
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(setter))), defaultInterfaceId = iid).use { host ->
            val baseline = host.state.currentReferenceCount()
            receiver = Wrapper(checkNotNull(host.tryCreateDetachedReference(iid)).value, false, type)
            try {
                writeLiteralHString(receiver, 6, "")
                assertFalse(receiver.hasMaterializedNativeObject)
                val failure = assertFailsWith<WinRTRuntimeException> { writeLiteralHString(receiver, 6, "") }
                assertEquals(KnownHResults.E_FAIL, failure.hResult)
                assertEquals(listOf("", ""), calls)
                assertEquals(baseline, host.state.currentReferenceCount())
            } finally {
                receiver.nativeObject.close()
            }
        }
    }

    @Test
    fun callsAndCacheHitsStayFusedUntilInspection() {
        val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
            PlatformAbi.writeInt32(it.single() as RawAddress, 42)
            KnownHResults.S_OK.value
        }
        WinRTInspectableComObject(listOf(
            WinRTInspectableInterfaceDefinition(iid, listOf(getter)),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown),
        ), defaultInterfaceId = iid).use { host ->
            val baseline = host.state.currentReferenceCount()
            fun project(construct: FusedRuntimeClassConstructor) = ComWrappersSupport.wrapOwnedSealedRuntimeClass(
                checkNotNull(host.tryCreateDetachedReference(iid)), type, WinRTObjectReferenceMarshalingType.Agile,
                Wrapper::class, construct,
            ) { error("Unexpected eager owner") }
            lateinit var loser: Wrapper
            val winner = ComWrappersSupport.wrapOwnedFusedRuntimeClass(
                checkNotNull(host.tryCreateDetachedReference(iid)), Wrapper::class, candidateMiss = true,
            ) { bits, canonical ->
                loser = Wrapper(bits, canonical, type)
                project { nested, verified -> Wrapper(nested, verified, type) }
                loser
            }
            assertTrue(loser.isObjectDisposed)
            assertTrue(loser.nativeObject.isDisposed)
            assertEquals(baseline + 1, host.state.currentReferenceCount())
            assertSame(winner, project { _, _ -> error("Cache miss") })
            assertEquals(42, readFused(winner, 6))
            assertSame(winner, WeakReference(winner).tryGetTarget())
            assertFalse(winner.hasMaterializedNativeObject)
            WinRTObjectMarshaller.createInputMarshaler(winner).use { input ->
                assertEquals(winner.embeddedPointerBits, input.abi.value)
                assertFalse(winner.hasMaterializedNativeObject)
                winner.withLeasedObjectPointer { borrowed ->
                    val reference = winner.nativeObject
                    assertSame(reference, winner.nativeObject)
                    assertEquals(borrowed, reference.pointer)
                    reference.queryInterface(iid).getOrThrow().close()
                    assertSame(reference.comPtr, reference.comPtr)
                    reference.close()
                    assertTrue(winner.isObjectDisposed)
                }
                assertEquals(baseline + 1, host.state.currentReferenceCount())
            }
            winner.nativeObject.close()
            assertEquals(baseline, host.state.currentReferenceCount())
        }
    }
}
