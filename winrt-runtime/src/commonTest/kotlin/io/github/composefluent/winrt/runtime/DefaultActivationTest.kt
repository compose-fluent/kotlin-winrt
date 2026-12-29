package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DefaultActivationTest {
    @Test
    fun canonical_unpublished_owner_can_close_promote_or_persist_once() {
        WinRTInspectableComObject.inspectableBox("payload", "test.CanonicalActivation").use { host ->
            val before = host.state.currentReferenceCount()
            repeat(3) { action ->
                val owned = checkNotNull(host.tryCreateDetachedReference(IID.IInspectable))
                val ref = InspectableReference(owned.asRawComPtr(), IID.IInspectable,
                    WinRTObjectReferenceMarshalingType.Agile, unpublished = true, canonicalIdentity = true)
                ref.use {
                    assertTrue(ref.isUnpublishedEmbeddedAgile)
                    assertTrue(ref.hasVerifiedCanonicalIdentity)
                    when (action) {
                        0 -> ref.close()
                        1 -> assertSame(ref.comPtr, ref.comPtr)
                        else -> ref.persistUnpublishedEmbeddedRegistration()
                    }
                    assertFalse(ref.hasVerifiedCanonicalIdentity)
                    assertFalse(ref.isUnpublishedEmbeddedAgile)
                }
                assertEquals(before, host.state.currentReferenceCount())
            }
        }
    }

    @Test
    fun typed_activation_queries_the_default_vtable_and_releases_the_untyped_result() {
        if (!PlatformRuntime.isWindows) return
        // CsWinRT code_writers.h casts objRef to the default IID. The Runtime2 fast-attach
        // assumption cannot be used for our ordinary interface slots when WinUI activation
        // returns a different IInspectable vtable (observed with TextBlock).
        val defaultIid = Guid("57f982a7-6d58-4e7b-a379-e7a54caf764e")
        PlatformAbi.confinedScope().use { scope ->
            val pointer = PlatformAbi.allocatePointerSlot(scope)
            val defaultPointer = PlatformAbi.allocatePointerSlot(scope)
            val vtable = PlatformAbi.allocatePointerArray(scope, 7)
            val defaultVtable = PlatformAbi.allocatePointerArray(scope, 7)
            PlatformAbi.writePointer(pointer, vtable)
            PlatformAbi.writePointer(defaultPointer, defaultVtable)
            var references = 1
            var defaultQueries = 0
            var canonical = false
            var identityQueries = 0
            var trackerQueries = 0
            var trackerReceiver = RawAddress.Null
            val releaseOrder = mutableListOf<RawAddress>()
            var activationStatus = KnownHResults.S_OK
            var defaultQueryStatus = KnownHResults.S_OK
            val query = ComAbiInteropBridge.createRawWordComMethodCallback(IUnknownVftbl.QueryInterface) { self, iidWord, outWord, _, _, _, _ ->
                val iid = PlatformAbi.readGuid(RawAddress(iidWord))
                if (iid == defaultIid) defaultQueries++
                if (iid == IID.IUnknown) identityQueries++
                if (iid == IID.IReferenceTracker) {
                    trackerQueries++
                    trackerReceiver = RawAddress(self)
                }
                if (iid == defaultIid || iid == IID.IInspectable || iid == IID.IUnknown || iid == IID.IAgileObject) {
                    references++
                    PlatformAbi.writePointer(RawAddress(outWord), if (iid == defaultIid || canonical && iid == IID.IUnknown) defaultPointer else pointer)
                    if (iid == defaultIid) defaultQueryStatus.value else KnownHResults.S_OK.value
                } else {
                    PlatformAbi.writePointer(RawAddress(outWord), RawAddress.Null)
                    KnownHResults.E_NOINTERFACE.value
                }
            }
            val addRef = ComAbiInteropBridge.createRawWordComMethodCallback(IUnknownVftbl.AddRef) { _, _, _, _, _, _, _ -> ++references }
            val release = ComAbiInteropBridge.createRawWordComMethodCallback(IUnknownVftbl.Release) { self, _, _, _, _, _, _ ->
                releaseOrder.add(RawAddress(self))
                --references
            }
            val getter = ComAbiInteropBridge.createRawWordComMethodCallback(ComMethodSignatures.HResult_Ptr) { _, outWord, _, _, _, _, _ ->
                PlatformAbi.writeInt32(RawAddress(outWord), 42)
                KnownHResults.S_OK.value
            }
            try {
                PlatformAbi.writePointerAt(vtable, 0, query.pointer)
                PlatformAbi.writePointerAt(vtable, 1, addRef.pointer)
                PlatformAbi.writePointerAt(vtable, 2, release.pointer)
                PlatformAbi.writePointerAt(defaultVtable, 0, query.pointer)
                PlatformAbi.writePointerAt(defaultVtable, 1, addRef.pointer)
                PlatformAbi.writePointerAt(defaultVtable, 2, release.pointer)
                PlatformAbi.writePointerAt(defaultVtable, 6, getter.pointer)
                WinRTInspectableComObject(
                    interfaceDefinitions = listOf(
                        WinRTInspectableInterfaceDefinition(
                            IID.IActivationFactory,
                            listOf(WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                                references++
                                PlatformAbi.writePointer(args.single() as RawAddress, pointer)
                                activationStatus.value
                            }),
                        ),
                        WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
                    ),
                    defaultInterfaceId = IID.IActivationFactory,
                ).use { host ->
                    ActivationFactoryReference(checkNotNull(host.tryCreateDetachedReference(IID.IActivationFactory)).asRawComPtr()).use { factory ->
                        for (direct in listOf(true, false)) {
                            releaseOrder.clear()
                            val instance = if (direct) factory.activateDefaultInstance(defaultIid, WinRTObjectReferenceMarshalingType.Agile)
                            else factory.activateInstance(defaultIid, WinRTObjectReferenceMarshalingType.Agile)
                            instance.use {
                                assertEquals(defaultIid, it.interfaceId)
                                assertEquals(if (direct) 1 else 2, defaultQueries)
                                assertEquals(defaultQueries, trackerQueries)
                                assertEquals(defaultPointer, trackerReceiver)
                                assertEquals(listOf(pointer), releaseOrder)
                                assertEquals(defaultPointer.asRawComPtr(), it.pointer)
                                assertEquals(2, references)
                                acquireNativeScalarScratchFrame().use { result ->
                                    assertEquals(KnownHResults.S_OK.value, ComVtableInvoker.invokeArgs(it.pointer, 6, result))
                                    assertEquals(42, result.readInt32())
                                }
                            }
                            assertEquals(1, references)
                            assertEquals(listOf(pointer, defaultPointer), releaseOrder)
                        }
                        // A failing ABI producer may already have transferred an out reference.
                        activationStatus = KnownHResults.E_FAIL
                        val failedActivation = assertFailsWith<WinRTRuntimeException> { factory.activateInstance() }
                        assertEquals(KnownHResults.E_FAIL, failedActivation.hResult)
                        assertEquals(1, references)

                        val agile = WinRTObjectReferenceMarshalingType.Agile
                        val failedTyped = assertFailsWith<WinRTRuntimeException> {
                            winRTActivateForPublication(factory, defaultIid, agile)
                        }
                        assertEquals(KnownHResults.E_FAIL, failedTyped.hResult)
                        assertEquals(1, references)

                        activationStatus = KnownHResults.S_OK
                        defaultQueryStatus = KnownHResults.E_FAIL
                        for (type in listOf(WinRTObjectReferenceMarshalingType.Unknown, WinRTObjectReferenceMarshalingType.Agile)) {
                            releaseOrder.clear()
                            val failedQuery = assertFailsWith<WinRTRuntimeException> { factory.activateDefaultInstance(defaultIid, type) }
                            assertEquals(KnownHResults.E_FAIL, failedQuery.hResult)
                            assertEquals(2, trackerQueries)
                            assertEquals(listOf(defaultPointer, pointer), releaseOrder)
                            assertEquals(1, references)
                        }

                        defaultQueryStatus = KnownHResults.S_OK
                        for (same in listOf(false, true)) {
                            canonical = same
                            identityQueries = 0
                            ActivationFactoryReferenceSupport.activateInstance(factory, defaultIid, agile, unpublished = true).use { ref ->
                                if (!same) assertFalse(ref.hasVerifiedCanonicalIdentity)
                                val wrapper = object : WinRTObjectBase<IInspectableReference>(ref, null) {}
                                ComWrappersSupport.registerRuntimeClassWrapper(wrapper, ref)
                                assertFalse(ref.isUnpublishedEmbeddedAgile)
                                if (same) assertEquals(1, identityQueries)
                                val key = if (same) defaultPointer else pointer
                                repeat(5) {
                                    WinRTPlatformApi.addRefRaw(key)
                                    assertSame(wrapper, ComWrappersSupport.projectOwnedInspectable(key, true, true))
                                    assertEquals(2, references)
                                }
                                assertSame(wrapper, ComWrappersSupport.findHotCachedRcwForComObject(key))
                            }
                            assertEquals(1, references)
                        }
                    }
                }
            } finally {
                WinRTPlatformApi.releaseRaw(pointer)
                listOf(getter, release, addRef, query).forEach { it.close() }
            }
            assertEquals(0, references)
        }
    }
}
