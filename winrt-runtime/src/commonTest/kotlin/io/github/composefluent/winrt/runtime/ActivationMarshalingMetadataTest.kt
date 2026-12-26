package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ActivationMarshalingMetadataTest {
    @Test
    fun fused_probe_preserves_canonical_identity_for_agile_and_standard_tear_offs() {
        val alias = Guid("873a0936-3205-4072-8958-368e6fa4e05e")
        for (agile in listOf(true, false)) {
            val interfaces = buildList {
                add(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()))
                add(WinRTInspectableInterfaceDefinition(alias, emptyList()))
                if (agile) add(WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown))
            }
            WinRTInspectableComObject(interfaces, defaultInterfaceId = IID.IInspectable).use { host ->
                host.createReference(alias).use { source ->
                    val raw = source.pointer.asRawAddress()
                    val count = host.state.currentReferenceCount()
                    val key = probeIdentityAndAgility(raw) {
                        assertEquals(agile, it === WinRTObjectReferenceMarshalingType.Agile)
                    }
                    assertEquals(queryComIdentityKey(raw), key)
                    kotlin.test.assertNotEquals(raw.value, key)
                    assertEquals(count, host.state.currentReferenceCount())
                }
            }
        }
    }

    @Test
    fun unknown_classification_checks_the_entire_in_process_unmarshal_clsid() {
        if (!PlatformRuntime.isWindows) return
        val ftm = guidOf("0000033a-0000-0000-c000-000000000046")
        var classId = ftm
        var calls = 0
        val method = WinRTInspectableMethodDefinition(
            ComMethodSignature.of(
                ComAbiValueKind.Pointer, ComAbiValueKind.Pointer, ComAbiValueKind.Int32,
                ComAbiValueKind.Pointer, ComAbiValueKind.Int32, ComAbiValueKind.Pointer,
            ),
        ) { args ->
            assertEquals(IID.IUnknown, PlatformAbi.readGuid(args[0] as RawAddress))
            assertEquals(PlatformAbi.nullPointer, args[1])
            assertEquals(WinRTMarshalingContext.InProc, args[2])
            assertEquals(PlatformAbi.nullPointer, args[3])
            assertEquals(WinRTMarshalingFlags.Normal, args[4])
            classId.writeTo(args[5] as RawAddress)
            calls++
            if (calls > 6) KnownHResults.E_FAIL.value else KnownHResults.S_OK.value
        }
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()),
                WinRTInspectableInterfaceDefinition(IID.IMarshal, listOf(method), baseKind = WinRTComInterfaceBaseKind.IUnknown),
            ),
        ).use { host ->
            val pointer = checkNotNull(host.tryCreateDetachedReference(IID.IInspectable))
            try {
                for (id in listOf(ftm, guidOf("0000033b-0000-0000-c000-000000000046"), guidOf("0000033a-0000-0000-c000-000000000047"))) {
                    classId = id
                    assertEquals(id == ftm, ComThreadingSupport.isFreeThreaded(pointer.asRawComPtr()))
                    val key = probeIdentityAndAgility(pointer) {
                        assertEquals(id == ftm, it == WinRTObjectReferenceMarshalingType.Agile)
                    }
                    assertEquals(queryComIdentityKey(pointer), key)
                }
                assertEquals(6, calls)
                val failure = assertFailsWith<WinRTRuntimeException> { probeIdentityAndAgility(pointer) {} }
                assertEquals(KnownHResults.E_FAIL, failure.hResult)
                assertEquals(7, calls)
            } finally {
                WinRTPlatformApi.releaseRaw(pointer)
            }
            assertEquals(1, host.state.currentReferenceCount())
        }
    }

    @Test
    fun known_classification_skips_probes_and_unknown_preserves_them() {
        if (!PlatformRuntime.isWindows) return
        // CsWinRT 3 WindowsRuntimeObjectReference.Initialization trusts class metadata
        // for Agile/Standard and probes IAgileObject/IMarshal only for Unknown.
        for (type in WinRTObjectReferenceMarshalingType.entries) {
            var probes = 0
            WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList())),
                queryInterfaceFallback = { iid ->
                    if (iid == IID.IAgileObject || iid == IID.IMarshal) probes++
                    null
                },
            ).use { instanceHost ->
                factoryFor(instanceHost).use { factoryHost ->
                    ActivationFactoryReference(
                        checkNotNull(factoryHost.tryCreateDetachedReference(IID.IActivationFactory)).asRawComPtr(),
                    ).use { factory ->
                        factory.activateDefaultInstance(IID.IInspectable, type).use { instance ->
                            assertEquals(type == WinRTObjectReferenceMarshalingType.Agile, instance.comPtr.support.callsAreFreeThreaded)
                            assertEquals(if (type == WinRTObjectReferenceMarshalingType.Unknown) 2 else 0, probes)
                            assertEquals(2, instanceHost.state.currentReferenceCount())
                        }
                        assertEquals(1, instanceHost.state.currentReferenceCount())
                    }
                }
                // The sealed-class result callback uses the same initialization
                // policy without another activation or runtime agility query.
                probes = 0
                InspectableReference(
                    checkNotNull(instanceHost.tryCreateDetachedReference(IID.IInspectable)).asRawComPtr(),
                    IID.IInspectable,
                    type,
                ).use { reference ->
                    assertEquals(type == WinRTObjectReferenceMarshalingType.Agile, reference.comPtr.support.callsAreFreeThreaded)
                    assertEquals(if (type == WinRTObjectReferenceMarshalingType.Unknown) 2 else 0, probes)
                    assertEquals(2, instanceHost.state.currentReferenceCount())
                }
                assertEquals(1, instanceHost.state.currentReferenceCount())
            }
        }
    }

    @Test
    fun composable_native_instances_use_metadata_and_release_the_inner_result() {
        if (!PlatformRuntime.isWindows) return
        // CsWinRT 3 WindowsRuntimeObject's DerivedComposed activation carries
        // get_marshaling_type_name through the non-aggregated initialization path.
        for (type in WinRTObjectReferenceMarshalingType.entries) {
            var probes = 0
            WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList())),
                queryInterfaceFallback = { iid ->
                    if (iid == IID.IAgileObject || iid == IID.IMarshal) probes++
                    null
                },
            ).use { instanceHost ->
                WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()))).use { innerHost ->
                    val result = WinRTComposableFactoryResult(
                        instance = checkNotNull(instanceHost.tryCreateDetachedReference(IID.IInspectable)).asRawComPtr(),
                        inner = checkNotNull(innerHost.tryCreateDetachedReference(IID.IInspectable)).asRawComPtr(),
                    )
                    ComWrappersSupport.attachComposableFactoryResult(result, IID.IInspectable, type).use { instance ->
                        assertEquals(type == WinRTObjectReferenceMarshalingType.Agile, instance.comPtr.support.callsAreFreeThreaded)
                        assertEquals(if (type == WinRTObjectReferenceMarshalingType.Unknown) 2 else 0, probes)
                        assertEquals(2, instanceHost.state.currentReferenceCount())
                        assertEquals(1, innerHost.state.currentReferenceCount())
                    }
                    assertEquals(1, instanceHost.state.currentReferenceCount())
                }
            }
        }
    }

    @Test
    fun failed_unknown_classification_releases_owned_activation_results() {
        if (!PlatformRuntime.isWindows) return
        // Both activation routes must preserve CsWinRT 3 initialization's ownership
        // when GetUnmarshalClass fails, including directly attached default interfaces.
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()),
                WinRTInspectableInterfaceDefinition(
                    interfaceId = IID.IMarshal,
                    baseKind = WinRTComInterfaceBaseKind.IUnknown,
                    methods = listOf(WinRTInspectableMethodDefinition(
                        signature = ComMethodSignature.of(
                            ComAbiValueKind.Pointer, ComAbiValueKind.Pointer,
                            ComAbiValueKind.Int32, ComAbiValueKind.Pointer,
                            ComAbiValueKind.Int32, ComAbiValueKind.Pointer,
                        ),
                        handler = { _: List<Any?> -> KnownHResults.E_FAIL.value },
                    )),
                ),
            ),
        ).use { instanceHost ->
            factoryFor(instanceHost).use { factoryHost ->
                ActivationFactoryReference(
                    checkNotNull(factoryHost.tryCreateDetachedReference(IID.IActivationFactory)).asRawComPtr(),
                ).use { factory ->
                    for (defaultInterface in listOf(false, true)) {
                        val failure = assertFailsWith<WinRTRuntimeException> {
                            if (defaultInterface) factory.activateDefaultInstance(IID.IInspectable)
                            else factory.activateInstance(IID.IInspectable)
                        }
                        assertEquals(KnownHResults.E_FAIL, failure.hResult)
                        assertEquals(1, instanceHost.state.currentReferenceCount())
                    }
                }
            }
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()))).use { innerHost ->
                val result = WinRTComposableFactoryResult(
                    instance = checkNotNull(instanceHost.tryCreateDetachedReference(IID.IInspectable)).asRawComPtr(),
                    inner = checkNotNull(innerHost.tryCreateDetachedReference(IID.IInspectable)).asRawComPtr(),
                )
                val failure = assertFailsWith<WinRTRuntimeException> {
                    ComWrappersSupport.attachComposableFactoryResult(result, IID.IInspectable)
                }
                assertEquals(KnownHResults.E_FAIL, failure.hResult)
                assertEquals(1, instanceHost.state.currentReferenceCount())
                assertEquals(1, innerHost.state.currentReferenceCount())
            }
            val failure = assertFailsWith<WinRTRuntimeException> {
                InspectableReference(
                    checkNotNull(instanceHost.tryCreateDetachedReference(IID.IInspectable)).asRawComPtr(),
                    IID.IInspectable,
                    WinRTObjectReferenceMarshalingType.Unknown,
                )
            }
            assertEquals(KnownHResults.E_FAIL, failure.hResult)
            assertEquals(1, instanceHost.state.currentReferenceCount())
        }
    }

    private fun factoryFor(instance: WinRTInspectableComObject): WinRTInspectableComObject =
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    IID.IActivationFactory,
                    listOf(WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                        PlatformAbi.writePointer(
                            args.single() as RawAddress,
                            checkNotNull(instance.tryCreateDetachedReference(IID.IInspectable)),
                        )
                        KnownHResults.S_OK.value
                    }),
                ),
                WinRTInspectableInterfaceDefinition(
                    IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown,
                ),
            ),
            defaultInterfaceId = IID.IActivationFactory,
        )
}
