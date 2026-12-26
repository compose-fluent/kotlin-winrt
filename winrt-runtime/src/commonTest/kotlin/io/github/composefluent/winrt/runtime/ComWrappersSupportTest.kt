package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ComWrappersSupportTest {
    @Test
    fun wrapping_an_existing_interface_transfers_one_independent_reference() {
        // C++/WinRT IUnknown's copy constructor and CsWinRT's ConvertToUnmanaged
        // give the caller its own reference to the existing native interface.
        val iid = Guid("bce743f6-10c5-4c1c-a470-af2c4b5b2657")
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, emptyList())),
            defaultInterfaceId = iid,
            runtimeClassName = "Test.OwnedCopy",
            managedValue = Any(),
        ).use { host ->
            val initial = host.state.currentReferenceCount()
            for (requested in listOf(null, iid)) {
                val copy = host.createReference(iid).use { original ->
                    ComWrappersSupport.createCCWForObject(original, requested).also {
                        assertNotSame(original, it)
                        assertEquals(original.pointer, it.pointer)
                    }
                }
                copy.use {
                    assertEquals(initial + 1, host.state.currentReferenceCount())
                    assertEquals(iid, it.interfaceId)
                    assertFalse(it.isDisposed)
                }
                assertEquals(initial, host.state.currentReferenceCount())
            }
        }
    }

    @Test
    fun inspectable_ccws_return_base_trust_without_changing_reference_ownership() {
        // CsWinRT WinRT.Runtime2/InteropServices/ProjectionImpls/IInspectableImpl.cs:
        // GetTrustLevel returns BaseTrust for every IInspectable-derived interface.
        val interfaceId = Guid("bce743f6-10c5-4c1c-a470-af2c4b5b2657")
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(interfaceId, emptyList())),
            defaultInterfaceId = interfaceId,
            runtimeClassName = "Test.BaseTrust",
            managedValue = Any(),
        ).use { host ->
            val initialReferences = host.state.currentReferenceCount()
            for (id in listOf(interfaceId, IID.IInspectable)) {
                host.createReference(id).use { reference ->
                    val ownedReferences = host.state.currentReferenceCount()
                    PlatformAbi.confinedScope().use { scope ->
                        val trustOut = PlatformAbi.allocateInt32Slot(scope)
                        PlatformAbi.writeInt32(trustOut, -1)
                        assertEquals(
                            KnownHResults.S_OK.value,
                            ComVtableInvoker.invokeArgs(reference.pointer, IInspectableVftblSlots.GetTrustLevel, trustOut),
                        )
                        assertEquals(0, PlatformAbi.readInt32(trustOut))
                    }
                    assertEquals(ownedReferences, host.state.currentReferenceCount())
                }
            }
            assertEquals(initialReferences, host.state.currentReferenceCount())
        }
    }

    @Test
    @OptIn(ExperimentalAtomicApi::class)
    fun detaching_a_source_invalidates_inflight_borrows_and_preserves_a_new_generation() {
        val state = WinRTManagedProjectionState()
        val retired = object : WinRTManagedProjectionAbiSource {
            override fun tryBorrowAbi(interfaceId: Guid): RawAddress {
                state.detachBinding(this)
                return RawAddress(8)
            }

            override fun tryAcquireCallLease(knownManagedValue: Any, interfaceId: Guid): WinRTProjectionMarshaler? = null
        }
        state.binding.store(WinRTManagedProjectionStateBinding(0, retired))
        assertEquals(RawAddress(8), state.tryBorrowInspectableAbi())
        assertNull(state.binding.load())
        assertEquals(RawAddress.Null, state.tryBorrowInspectableAbi())

        val current = object : WinRTManagedProjectionAbiSource by retired {}
        val published = WinRTManagedProjectionStateBinding(1, current).withInspectable(RawAddress(16))
        state.binding.store(published)
        state.detachBinding(retired)
        assertSame(published, state.binding.load())
        assertEquals(RawAddress(16), state.tryBorrowInspectableAbi())
    }

    @Test
    @OptIn(ExperimentalAtomicApi::class)
    fun managed_projection_state_binding_reuses_last_abi_and_invalidates_it() {
        val expectedInterfaceId = Guid("11111111-1111-1111-1111-111111111111")
        val otherInterfaceId = Guid("22222222-2222-2222-2222-222222222222")
        val expectedAbi = RawAddress(0x1234L)
        var sourceCalls = 0
        val source = object : WinRTManagedProjectionAbiSource {
            override fun tryBorrowAbi(interfaceId: Guid): RawAddress {
                sourceCalls += 1
                return if (interfaceId == expectedInterfaceId) expectedAbi else RawAddress.Null
            }

            override fun tryAcquireCallLease(
                knownManagedValue: Any,
                interfaceId: Guid,
            ): WinRTProjectionMarshaler? = null
        }
        val state = WinRTManagedProjectionState()
        state.binding.store(WinRTManagedProjectionStateBinding(generation = 0, cache = source))

        assertEquals(expectedAbi, state.tryBorrowAbi(expectedInterfaceId))
        assertEquals(expectedAbi, state.tryBorrowAbi(expectedInterfaceId))
        assertEquals(1, sourceCalls)

        assertEquals(RawAddress.Null, state.tryBorrowAbi(otherInterfaceId))
        assertEquals(2, sourceCalls)
        assertEquals(expectedAbi, state.tryBorrowAbi(expectedInterfaceId))
        assertEquals(2, sourceCalls)

        state.invalidateBorrowedAbi(source)
        assertEquals(expectedAbi, state.tryBorrowAbi(expectedInterfaceId))
        assertEquals(3, sourceCalls)
    }

    @Test
    @OptIn(ExperimentalAtomicApi::class)
    fun inspectable_and_typed_borrows_share_a_generation_without_evicting_each_other() {
        // The generated System.Object marshaler and a typed interface select different
        // ABI records on the same C++/WinRT implementation. Only the source owns them.
        val typed = Guid("63E959F8-CB03-4B6A-9C9F-00E69B064B25")
        val state = WinRTManagedProjectionState()
        var lookups = 0
        var inspectable = RawAddress(8L)
        var retireDuringLookup = true
        val source = object : WinRTManagedProjectionAbiSource {
            override fun tryBorrowAbi(interfaceId: Guid): RawAddress {
                lookups++
                if (interfaceId == typed) return RawAddress(16L)
                assertEquals(IID.IInspectable, interfaceId)
                if (retireDuringLookup) {
                    retireDuringLookup = false
                    state.invalidateBorrowedAbi(this)
                }
                return inspectable
            }

            override fun tryAcquireCallLease(knownManagedValue: Any, interfaceId: Guid): WinRTProjectionMarshaler? = null
        }
        state.binding.store(WinRTManagedProjectionStateBinding(0, source))
        assertEquals(inspectable, state.tryBorrowInspectableAbi())
        inspectable = RawAddress(24L)
        repeat(3) {
            assertEquals(RawAddress(16L), state.tryBorrowAbi(typed))
            assertEquals(inspectable, state.tryBorrowInspectableAbi())
        }
        assertEquals(3, lookups)
        state.invalidateBorrowedAbi(source)
        inspectable = RawAddress.Null
        assertEquals(RawAddress.Null, state.tryBorrowInspectableAbi())
        inspectable = RawAddress(32L)
        assertEquals(inspectable, state.tryBorrowInspectableAbi())
        assertEquals(RawAddress(16L), state.tryBorrowAbi(typed))
        assertEquals(6, lookups)
    }

    @Test
    @OptIn(ExperimentalAtomicApi::class)
    fun managed_projection_state_binding_reuses_call_guard_and_invalidates_it() {
        val interfaceId = Guid("33333333-3333-3333-3333-333333333333")
        val managedValue = Any()
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = interfaceId,
                    methods = emptyList(),
                ),
            ),
            defaultInterfaceId = interfaceId,
            managedValue = managedValue,
            weakManagedValue = true,
        )
        var sourceCalls = 0
        val source = object : WinRTManagedProjectionAbiSource {
            override fun tryBorrowAbi(interfaceId: Guid): RawAddress = RawAddress.Null

            override fun tryAcquireCallLease(
                knownManagedValue: Any,
                interfaceId: Guid,
            ): WinRTProjectionMarshaler? {
                sourceCalls += 1
                return host.tryAcquireStaticCallLease(interfaceId, knownManagedValue)
            }
        }
        val state = WinRTManagedProjectionState()
        state.binding.store(WinRTManagedProjectionStateBinding(generation = 0, cache = source))

        val first = state.tryAcquireCallLease(managedValue, interfaceId)
        assertEquals(1, sourceCalls)
        assertEquals(host.tryBorrowCachedInterfacePointer(interfaceId), first?.abi)
        first?.releaseManagedCall(managedValue)

        val second = state.tryAcquireCallLease(managedValue, interfaceId)
        assertSame(first, second)
        assertEquals(1, sourceCalls)
        WinRTPlatformApi.addRefRaw(second?.abi ?: error("Expected the cached call guard."))
        second?.releaseManagedCall(managedValue)
        assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(second.abi))
        WinRTPlatformApi.releaseRaw(second.abi)
        assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(second.abi))

        state.invalidateBorrowedAbi(source)
        val third = state.tryAcquireCallLease(managedValue, interfaceId)
        assertSame(first, third)
        assertEquals(2, sourceCalls)
        third?.releaseManagedCall(managedValue)
        host.close()
    }

    @Test
    fun authoring_metadata_type_lookup_returns_registered_mapping() {
        ComWrappersSupport.clearRegistriesForTests()
        ComWrappersSupport.registerAuthoringMetadataTypeMappings(
            mapOf("Sample.Foundation.Widget" to "ABI.Sample.Foundation.Widget"),
        )

        assertEquals(
            "ABI.Sample.Foundation.Widget",
            ComWrappersSupport.getAuthoringMetadataTypeName("Sample.Foundation.Widget"),
        )
        assertEquals(null, ComWrappersSupport.getAuthoringMetadataTypeName("Sample.Foundation.Missing"))
    }

    @Test
    fun borrowed_rcw_owns_only_the_queried_interface_and_leaves_the_input_alive() {
        // WindowsRuntimeComWrappers.CreateObject takes its own QI reference for a borrowed pointer.
        val iid = Guid("617cf63a-ece2-48c0-97a6-e02dc039f553")
        val type = WinRTTypeHandle("test.IBorrowed", iid)
        for (base in listOf(WinRTComInterfaceBaseKind.IInspectable, WinRTComInterfaceBaseKind.IUnknown)) {
            ComWrappersSupport.clearRegistriesForTests()
            WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, baseKind = base, methods = emptyList())),
                defaultInterfaceId = iid,
            ).use { host ->
                host.createReference(iid).use { source ->
                    val p = source.pointer.asRawAddress()
                    val count = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(p))
                    val requested = if (base == WinRTComInterfaceBaseKind.IUnknown) type else null
                    if (requested != null) {
                        assertNull(ComWrappersSupport.createRcwForComObject(p))
                        assertNull(ComWrappersSupport.createRcwForComObject(p, WinRTTypeHandle("test.IMissing", IID.IActivationFactory)))
                        assertEquals(count, WinRTInspectableComObject.tryProbeReferenceCount(p))
                    }
                    val projected = ComWrappersSupport.createRcwForComObject(p, requested) as IWinRTObject
                    projected.nativeObject.use {
                        assertEquals(count + 1u, WinRTInspectableComObject.tryProbeReferenceCount(p))
                        assertSame(projected, ComWrappersSupport.createRcwForComObject(p, requested))
                        assertEquals(count + 1u, WinRTInspectableComObject.tryProbeReferenceCount(p))
                    }
                    assertEquals(count, WinRTInspectableComObject.tryProbeReferenceCount(p))
                }
            }
        }
    }

    @Test
    fun borrowed_rcw_releases_its_queried_reference_when_a_projection_factory_throws() {
        ComWrappersSupport.clearRegistriesForTests()
        val type = WinRTTypeHandle("test.IBorrowedFailure", Guid("d8d45091-15a2-46a3-9177-84fad8a5de8a"))
        val name = "test.BorrowedFailure"
        try {
            WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(type.interfaceId, emptyList())),
                defaultInterfaceId = type.interfaceId,
                runtimeClassName = name,
            ).use { host ->
                val pointer = host.borrowCachedInterfacePointer(IID.IInspectable)
                val before = host.currentReferenceCount()
                fun verify(requested: WinRTTypeHandle?, expected: IllegalStateException) {
                    val failure = assertFailsWith<IllegalStateException> {
                        ComWrappersSupport.createRcwForComObject(pointer, requested, tryUseCache = false)
                    }
                    assertSame(expected, failure)
                    assertEquals(before, host.currentReferenceCount())
                }

                val interfaceFailure = IllegalStateException("interface")
                ComWrappersSupport.registerInterfaceProjectionFactory(type) { throw interfaceFailure }
                verify(type, interfaceFailure)
                val typedFailure = IllegalStateException("typed")
                ComWrappersSupport.registerTypedRcwFactory(type) { throw typedFailure }
                verify(type, typedFailure)
                assertSame(typedFailure, assertFailsWith<IllegalStateException> {
                    WinRTSystemProjectionMarshalers.objectFromOwnedAbi(
                        host.acquireReference(type.interfaceId), type, String::class,
                    )
                })
                assertEquals(before, host.currentReferenceCount())
                val classFailure = IllegalStateException("runtime class")
                ComWrappersSupport.registerRuntimeClassFactory(name) { throw classFailure }
                verify(null, classFailure)
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun borrowed_rcw_releases_inspectable_when_value_readback_without_a_class_name_fails() {
        val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { KnownHResults.E_FAIL.value }
        val definition = WinRTInspectableInterfaceDefinition(IID.NullableInt, listOf(getter))
        WinRTInspectableComObject(listOf(definition), defaultInterfaceId = IID.NullableInt).use { host ->
            val pointer = host.borrowCachedInterfacePointer(IID.IInspectable)
            val before = host.currentReferenceCount()
            val failure = assertFailsWith<WinRTRuntimeException> {
                ComWrappersSupport.createRcwForComObject(pointer, tryUseCache = false)
            }
            assertEquals(KnownHResults.E_FAIL, failure.hResult)
            assertEquals(before, host.currentReferenceCount())
        }
    }

    @Test
    fun create_rcw_uses_runtime_class_factory_and_caches_wrapper_identity() {
        ComWrappersSupport.clearRegistriesForTests()
        val created = mutableListOf<TestRuntimeClassWrapper>()
        ComWrappersSupport.registerRuntimeClassFactory("test.RuntimeClass") { inspectable ->
            TestRuntimeClassWrapper(inspectable).also(created::add)
        }

        val host = WinRTInspectableComObject.inspectableBox(
            value = "payload",
            runtimeClassName = "test.RuntimeClass",
        )
        val pointer = host.detachReference(IID.IInspectable)

        val first = ComWrappersSupport.createRcwForComObject(pointer) as TestRuntimeClassWrapper
        val second = ComWrappersSupport.createRcwForComObject(pointer) as TestRuntimeClassWrapper

        assertSame(first, second)
        assertEquals(1, created.size)
        assertEquals("test.RuntimeClass", first.nativeObject.asInspectable().use { it.getRuntimeClassName() })
        first.nativeObject.close()
    }

    @Test
    fun typed_runtime_class_owned_probe_returns_hot_wrapper_and_consumes_one_reference() {
        ComWrappersSupport.clearRegistriesForTests()
        val runtimeClassName = "test.TypedOwnedRuntimeClass"
        ComWrappersSupport.registerRuntimeClassFactory(runtimeClassName) { inspectable ->
            TestRuntimeClassWrapper(inspectable)
        }
        val host = WinRTInspectableComObject.inspectableBox(
            value = "payload",
            runtimeClassName = runtimeClassName,
        )
        val cachedPointer = host.detachReference(IID.IInspectable)
        val cached = ComWrappersSupport.createRcwForComObject(cachedPointer)
            as TestRuntimeClassWrapper

        try {
            val ownedPointer = host.ownedInspectablePointer()
            val before = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(ownedPointer))

            assertSame(
                cached,
                ComWrappersSupport.tryConsumeCachedRcwForOwnedRuntimeClass(
                    pointer = ownedPointer,
                    expectedType = TestRuntimeClassWrapper::class,
                ),
            )
            assertEquals(
                before - 1u,
                WinRTInspectableComObject.tryProbeReferenceCount(ownedPointer),
            )
        } finally {
            cached.nativeObject.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun static_base_rcw_creation_preserves_the_registered_runtime_subclass() {
        // CsWinRT GetRuntimeClassForTypeCreation accepts a composable subclass
        // returned through its statically known parent.
        ComWrappersSupport.clearRegistriesForTests()
        registerRuntimeClassInheritance()
        val staticType = WinRTTypeHandle("test.baseruntimeclass", IID.IInspectable)
        ComWrappersSupport.registerTypedRcwFactory(staticType) { TestBaseRuntimeClassWrapper(it) }
        val host = WinRTInspectableComObject.inspectableBox("payload", "test.DerivedRuntimeClass")
        val pointer = host.ownedInspectablePointer()
        var wrapper: TestBaseRuntimeClassWrapper? = null
        try {
            wrapper = ComWrappersSupport.createRcwForComObject(pointer, staticType) as TestBaseRuntimeClassWrapper
            assertTrue(wrapper is TestDerivedRuntimeClassWrapper)
            assertSame(wrapper, ComWrappersSupport.findObject(pointer, TestBaseRuntimeClassWrapper::class))
        } finally {
            wrapper?.nativeObject?.close()
            WinRTPlatformApi.releaseRaw(pointer)
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun generated_sealed_wrap_publishes_and_upgrades_an_untyped_identity() {
        // WinRT.Runtime2 WindowsRuntimeComWrappers owns identity after its sealed
        // callback creates the wrapper; generated constructors need not register it.
        ComWrappersSupport.clearRegistriesForTests()
        val aliasId = Guid("3864f391-e940-4cb0-bf04-fc54a11ee148")
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()),
                WinRTInspectableInterfaceDefinition(aliasId, emptyList()),
            ),
            runtimeClassName = "test.GeneratedSealed",
        )
        val untyped = IInspectableReference(host.ownedInspectablePointer().asRawComPtr(), IID.IInspectable)
        var wrapper: TestRuntimeClassWrapper? = null
        try {
            ComWrappersSupport.registerRuntimeClassWrapper(untyped, untyped)
            val aliasPointer = host.createReference(aliasId).use { it.acquireOwnedPointer().asRawAddress() }
            assertNotEquals(untyped.pointer.asRawAddress(), aliasPointer)
            val first = ComWrappersSupport.wrapGeneratedSealedRuntimeClass(
                IInspectableReference(aliasPointer.asRawComPtr(), aliasId),
                TestRuntimeClassWrapper::class, ::TestRuntimeClassWrapper,
            )
            wrapper = first
            assertSame(first, ComWrappersSupport.findObject(aliasPointer, TestRuntimeClassWrapper::class))
            assertSame(first, ComWrappersSupport.findObject(untyped.pointer.asRawAddress(), TestRuntimeClassWrapper::class))
            val count = host.state.currentReferenceCount()
            val second = ComWrappersSupport.wrapGeneratedSealedRuntimeClass(
                IInspectableReference(host.ownedInspectablePointer().asRawComPtr(), IID.IInspectable),
                TestRuntimeClassWrapper::class,
            ) { error("A live typed identity must be reused.") }
            assertSame(first, second)
            assertEquals(count, host.state.currentReferenceCount())
            assertFalse(untyped.isDisposed)
        } finally {
            wrapper?.nativeObject?.close()
            untyped.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun canonical_lookup_backfills_the_hot_secondary_pointer_and_rejects_closed_wrappers() {
        val alias = Guid("a94afb42-9871-42f3-b1c5-69c71c0f737c")
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(IID.IInspectable, alias).map { WinRTInspectableInterfaceDefinition(it, emptyList()) },
            runtimeClassName = "test.Alias",
        ).use { host ->
            host.createReference(alias).use { source ->
                val pointer = source.pointer.asRawAddress()
                val wrapper = ComWrappersSupport.wrapOwnedSealedRuntimeClass(
                    host.ownedInspectablePointer(), WinRTTypeHandle("test.Alias", IID.IInspectable),
                    WinRTObjectReferenceMarshalingType.Unknown, TestRuntimeClassWrapper::class,
                ) { TestRuntimeClassWrapper(it) }
                wrapper.nativeObject.use {
                    assertNotEquals(pointer, it.pointer.asRawAddress())
                    assertNull(tryFindOwnedRuntimeClassRcwCandidate(pointer))
                    assertSame(wrapper, ComWrappersSupport.findObject(pointer, TestRuntimeClassWrapper::class))
                    assertSame(wrapper, tryFindOwnedRuntimeClassRcwCandidate(pointer))
                    val count = host.state.currentReferenceCount()
                    assertSame(wrapper, tryConsumeOwnedRuntimeClassRcw(source.acquireOwnedPointer().asRawAddress(), TestRuntimeClassWrapper::class))
                    assertEquals(count, host.state.currentReferenceCount())
                }
                assertNull(tryConsumeOwnedRuntimeClassRcw(pointer, TestRuntimeClassWrapper::class))
            }
        }
    }

    @Test
    fun generated_dynamic_factory_owns_the_default_tear_off_and_publishes_all_input_aliases() {
        // C++/WinRT consumes a typed interface. Runtime2 CreateObject publishes a
        // generated sealed wrapper, while non-cached creation still returns a fresh one.
        val name = "test.DynamicSealed"
        val default = Guid("0232a641-dfef-4883-8556-93d040362d8a")
        val alias = Guid("a94afb42-9871-42f3-b1c5-69c71c0f737c")
        ComWrappersSupport.clearRegistriesForTests()
        try {
            ComWrappersSupport.registerSealedRuntimeClassFactory(
                WinRTTypeHandle(name, default), WinRTObjectReferenceMarshalingType.Unknown,
            ) { reference, registerIdentity ->
                assertFalse(registerIdentity)
                assertEquals(default, reference.interfaceId)
                TestRuntimeClassWrapper(reference)
            }
            WinRTInspectableComObject(
                interfaceDefinitions = listOf(IID.IInspectable, default, alias).map { WinRTInspectableInterfaceDefinition(it, emptyList()) },
                runtimeClassName = name,
            ).use { host ->
                host.createReference(alias).use { source ->
                    val p = source.pointer.asRawAddress()
                    val count = host.state.currentReferenceCount()
                    val first = ComWrappersSupport.createRcwForComObject(p) as TestRuntimeClassWrapper
                    first.nativeObject.use { reference ->
                        assertNotEquals(p, reference.pointer.asRawAddress())
                        assertSame(first, ComWrappersSupport.findObject(reference.pointer.asRawAddress(), TestRuntimeClassWrapper::class))
                        assertSame(first, ComWrappersSupport.findObject(p, TestRuntimeClassWrapper::class))
                        assertSame(first, ComWrappersSupport.createRcwForOwnedComObject(host.ownedInspectablePointer()))
                        val fresh = ComWrappersSupport.createRcwForOwnedComObject(host.ownedInspectablePointer(), false) as TestRuntimeClassWrapper
                        fresh.nativeObject.use {
                            assertTrue(fresh !== first)
                            assertSame(first, ComWrappersSupport.createRcwForComObject(p))
                            assertEquals(count + 2, host.state.currentReferenceCount())
                        }
                    }
                    assertEquals(count, host.state.currentReferenceCount())
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun generated_dynamic_factory_consumes_owned_results_on_query_or_constructor_failure() {
        val iid = Guid("4c3de4e6-ca8c-4734-8047-aa6584bc53a5")
        for (missing in listOf(true, false)) {
            val name = "test.FailedDynamicSealed"
            ComWrappersSupport.clearRegistriesForTests()
            try {
                ComWrappersSupport.registerSealedRuntimeClassFactory(
                    WinRTTypeHandle(name, if (missing) iid else IID.IInspectable), WinRTObjectReferenceMarshalingType.Unknown,
                ) { reference, _ ->
                    acquireInterfaceReference(reference, IID.IUnknown)
                    error("constructor failed")
                }
                WinRTInspectableComObject.inspectableBox(null, name).use { host ->
                    val pointer = host.ownedInspectablePointer()
                    if (missing) assertFailsWith<WinRTUnsupportedOperationException> { ComWrappersSupport.createRcwForOwnedComObject(pointer) }
                    else assertFailsWith<IllegalStateException> { ComWrappersSupport.createRcwForOwnedComObject(pointer) }
                    assertEquals(1, host.state.currentReferenceCount())
                }
            } finally {
                ComWrappersSupport.clearRegistriesForTests()
            }
        }
    }

    @Test
    fun owned_sealed_class_result_preserves_canonical_identity_and_rolls_back_children() {
        // C++/WinRT take_ownership_from_abi receives the declared default interface.
        // CsWinRT's sealed marshaller still gives a compatible existing wrapper precedence.
        val iid = Guid("65920437-43b3-4c17-a4cf-8bc9135f389c")
        val type = WinRTTypeHandle("test.OwnedSealedClass", iid)
        val policy = WinRTObjectReferenceMarshalingType.Agile
        ComWrappersSupport.clearRegistriesForTests()
        try {
            WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()), WinRTInspectableInterfaceDefinition(iid, emptyList())),
                runtimeClassName = type.projectedTypeName,
            ).use { host ->
                fun ownedDefault() = host.createReference(iid).use { it.acquireOwnedPointer().asRawAddress() }
                val pointer = ownedDefault()
                val first = ComWrappersSupport.wrapOwnedSealedRuntimeClass(pointer, type, policy, TestRuntimeClassWrapper::class, ::TestRuntimeClassWrapper)
                first.nativeObject.use { stored ->
                    assertEquals(iid, stored.interfaceId)
                    assertEquals(pointer, stored.pointer.asRawAddress())
                    val count = host.state.currentReferenceCount()
                    val hit = ComWrappersSupport.wrapOwnedSealedRuntimeClass(ownedDefault(), type, policy, TestRuntimeClassWrapper::class) { error("live result") }
                    assertSame(first, hit)
                    assertEquals(count, host.state.currentReferenceCount())
                }
                assertEquals(1, host.state.currentReferenceCount())
                assertFailsWith<IllegalStateException> {
                    ComWrappersSupport.wrapOwnedSealedRuntimeClass(ownedDefault(), type, policy, TestRuntimeClassWrapper::class) { reference ->
                        acquireInterfaceReference(reference, IID.IUnknown)
                        error("constructor failed")
                    }
                }
                assertEquals(1, host.state.currentReferenceCount())
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun generated_sealed_wrap_consumes_a_failed_factory_reference() {
        ComWrappersSupport.clearRegistriesForTests()
        WinRTInspectableComObject.inspectableBox(null, "test.GeneratedSealedFailure").use { host ->
            assertFailsWith<IllegalStateException> {
                ComWrappersSupport.wrapGeneratedSealedRuntimeClass(
                    IInspectableReference(host.ownedInspectablePointer().asRawComPtr(), IID.IInspectable),
                    TestRuntimeClassWrapper::class,
                ) { error("factory failure") }
            }
            assertEquals(1, host.state.currentReferenceCount())
        }
        ComWrappersSupport.clearRegistriesForTests()
    }

    @Test
    fun generated_sealed_wrap_returns_a_reentrant_winner_without_closing_escaped_candidates() {
        // CsWinRT's ComWrappers publication keeps a racing factory's own lifetime
        // intact, even when the cache chooses the wrapper another factory published.
        ComWrappersSupport.clearRegistriesForTests()
        val host = WinRTInspectableComObject.inspectableBox(null, "test.GeneratedSealedReentry")
        var candidate: TestRuntimeClassWrapper? = null
        var winner: TestRuntimeClassWrapper? = null
        try {
            val result = ComWrappersSupport.wrapGeneratedSealedRuntimeClass(
                IInspectableReference(host.ownedInspectablePointer().asRawComPtr(), IID.IInspectable),
                TestRuntimeClassWrapper::class,
            ) { reference ->
                TestRuntimeClassWrapper(reference).also { escaped ->
                    candidate = escaped
                    winner = ComWrappersSupport.wrapGeneratedSealedRuntimeClass(
                        IInspectableReference(host.ownedInspectablePointer().asRawComPtr(), IID.IInspectable),
                        TestRuntimeClassWrapper::class, ::TestRuntimeClassWrapper,
                    )
                }
            }
            assertSame(winner, result)
            assertTrue(candidate !== winner)
            assertFalse(requireNotNull(candidate).nativeObject.isDisposed)
            assertSame(winner, ComWrappersSupport.findObject(result.nativeObject.pointer.asRawAddress(), TestRuntimeClassWrapper::class))
        } finally {
            candidate?.nativeObject?.close()
            winner?.nativeObject?.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun sealed_runtime_class_wrap_uses_static_factory_and_reuses_identity() {
        // WinRT.Runtime2 WindowsRuntimeComWrappers.CreateObject uses the sealed
        // callback before runtime-name discovery; generated constructors publish identity.
        ComWrappersSupport.clearRegistriesForTests()
        registerGeneratedProjectionTypeIndex(TestRuntimeClassWrapper::class, "test.SealedRuntimeClass", "RuntimeClass", "")
        ComWrappersSupport.registerRuntimeClassFactory("test.SealedRuntimeClass") {
            error("Sealed wrapping must not discover a dynamic factory.")
        }
        val host = WinRTInspectableComObject.inspectableBox("payload", "test.SealedRuntimeClass")
        val pointer = host.ownedInspectablePointer()
        var wrapper: TestRuntimeClassWrapper? = null
        try {
            val first = ComWrappersSupport.wrapSealedRuntimeClass(
                IInspectableReference(pointer.asRawComPtr(), IID.IInspectable), TestRuntimeClassWrapper::class,
            ) { reference ->
                TestRuntimeClassWrapper(reference).also { ComWrappersSupport.registerRuntimeClassWrapper(it, reference) }
            }
            wrapper = first
            val retainedCount = host.state.currentReferenceCount()
            val second = ComWrappersSupport.wrapSealedRuntimeClass(
                IInspectableReference(host.ownedInspectablePointer().asRawComPtr(), IID.IInspectable),
                TestRuntimeClassWrapper::class,
            ) { error("The cached wrapper must be reused.") }
            assertSame(first, second)
            assertEquals(retainedCount, host.state.currentReferenceCount())
            first.nativeObject.close()
            assertEquals(1, host.state.currentReferenceCount())
        } finally {
            wrapper?.nativeObject?.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun sealed_runtime_class_wrap_consumes_reference_when_factory_fails() {
        ComWrappersSupport.clearRegistriesForTests()
        WinRTInspectableComObject.inspectableBox("payload", "test.SealedRuntimeClass").use { host ->
            assertFailsWith<IllegalStateException> {
                ComWrappersSupport.wrapSealedRuntimeClass(
                    IInspectableReference(host.ownedInspectablePointer().asRawComPtr(), IID.IInspectable),
                    TestRuntimeClassWrapper::class,
                ) { error("factory failure") }
            }
            assertEquals(1, host.state.currentReferenceCount())
        }
        ComWrappersSupport.clearRegistriesForTests()
    }

    @Test
    fun runtime_class_wrap_preserves_derived_identity_and_consumes_duplicate_owned_references() {
        // CsWinRT's generated class FromAbi delegates to MarshalInspectable<T>;
        // Metadata.wrap must retain the same assignable runtime identity.
        ComWrappersSupport.clearRegistriesForTests()
        registerRuntimeClassInheritance()
        val host = WinRTInspectableComObject.inspectableBox("payload", "test.DerivedRuntimeClass")
        val pointer = host.ownedInspectablePointer()
        var wrapper: TestBaseRuntimeClassWrapper? = null
        try {
            var staticFactoryCalls = 0
            val first = ComWrappersSupport.wrapRuntimeClass(
                IInspectableReference(pointer.asRawComPtr(), IID.IInspectable),
                TestBaseRuntimeClassWrapper::class,
            ) {
                staticFactoryCalls += 1
                TestBaseRuntimeClassWrapper(it)
            }
            wrapper = first
            assertTrue(first is TestDerivedRuntimeClassWrapper)
            assertEquals(0, staticFactoryCalls)
            val retainedCount = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            val second = ComWrappersSupport.wrapRuntimeClass(
                IInspectableReference(host.ownedInspectablePointer().asRawComPtr(), IID.IInspectable),
                TestBaseRuntimeClassWrapper::class,
            ) { error("The existing derived wrapper must be reused.") }
            assertSame(first, second)
            assertEquals(retainedCount, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            first.nativeObject.close()
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
        } finally {
            wrapper?.nativeObject?.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun custom_collection_result_rejects_an_unrelated_cached_wrapper() =
        verifyCustomCollectionTypeCollision(alreadyCached = true)

    @Test
    fun custom_collection_result_rejects_an_unrelated_publication_winner() =
        verifyCustomCollectionTypeCollision(alreadyCached = false)

    private fun verifyCustomCollectionTypeCollision(alreadyCached: Boolean) {
        ComWrappersSupport.clearRegistriesForTests()
        registerRuntimeClassInheritance()
        val host = WinRTInspectableComObject.inspectableBox("payload", "test.BaseRuntimeClass")
        val type = WinRTTypeHandle("test.BaseRuntimeClass", IID.IInspectable)
        val pointer = host.ownedInspectablePointer()
        val reference = IInspectableReference(pointer.asRawComPtr(), IID.IInspectable)
        val unrelated = TestTypedWrapper(type, reference)
        var projected: TestBaseRuntimeClassWrapper? = null
        try {
            if (alreadyCached) ComWrappersSupport.registerRuntimeClassWrapper(unrelated, reference)
            val before = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            var fallbackCalls = 0
            val adapter = WinRTReferenceValueAdapters.runtimeClass(TestBaseRuntimeClassWrapper::class, type) { ref ->
                fallbackCalls++
                if (!alreadyCached) ComWrappersSupport.registerRuntimeClassWrapper(unrelated, reference)
                object : TestBaseRuntimeClassWrapper(ref) {
                    override val primaryTypeHandle = type
                }.also {
                    projected = it
                    assertSame(unrelated, ComWrappersSupport.findObject(pointer, TestTypedWrapper::class))
                }
            }
            val result = adapter.projectOwnedAbi(host.ownedInspectablePointer())
            assertSame(projected, result)
            assertSame(result, adapter.projectOwnedAbi(host.ownedInspectablePointer()))
            assertEquals(1, fallbackCalls)
            assertEquals(before + 1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            result.nativeObject.close()
            assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            assertFalse(unrelated.nativeObject.isDisposed)
        } finally {
            projected?.nativeObject?.close()
            reference.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
        assertNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
    }

    @Test
    fun retained_generated_map_result_revalidates_a_replaced_wrapper_and_forgets_misses() {
        ComWrappersSupport.clearRegistriesForTests()
        val type = WinRTTypeHandle("test.DelayedNativeObject", IID.IInspectable)
        registerGeneratedProjectionTypeIndex(
            DelayedNativeObject::class, type.projectedTypeName, "RuntimeClass", "", IID.IInspectable.toString(),
        )
        val host = WinRTInspectableComObject.inspectableBox("payload", type.projectedTypeName)
        val owned = mutableListOf<IInspectableReference>()
        val adapter = WinRTReferenceValueAdapters.generatedRuntimeClass(DelayedNativeObject::class, type) {
            it.close()
            error("Both live wrappers were registered")
        }
        fun create(): DelayedNativeObject {
            val reference = IInspectableReference(host.ownedInspectablePointer().asRawComPtr(), type.interfaceId)
            owned += reference
            return DelayedNativeObject(type).also {
                it.initialize(reference)
                ComWrappersSupport.registerRuntimeClassWrapper(it, reference)
            }
        }
        val pointer = host.ownedInspectablePointer()
        try {
            val original = create()
            val source = mutableMapOf<String, DelayedNativeObject?>("present" to original)
            var onLookup: (() -> Unit)? = null
            val backing = object : MutableMap<String, DelayedNativeObject?> by source {
                override fun get(key: String): DelayedNativeObject? {
                    val callback = onLookup
                    onLookup = null
                    callback?.invoke()
                    return source[key]
                }
            }
            val keys = WinRTReferenceValueAdapters.string
            val values = WinRTReferenceValueAdapters.nullableReference(adapter)
            val abi = WinRTDictionaryProjection.fromManaged(backing, keys, values)
            checkNotNull(WinRTDictionaryProjection.fromAbi(abi, keys, values)).use { map ->
                val witness = WinRTMapResultWitness()
                var previous: DelayedNativeObject? = null
                fun read(key: String = "present"): DelayedNativeObject? {
                    val before = WinRTInspectableComObject.tryProbeReferenceCount(pointer)
                    previous = readWinRTMapWithPrevious(map, key, previous, witness)
                    assertFalse(witness.inUse)
                    assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                    return previous
                }
                // Native admits a shared reader only after repeated accesses. Read again
                // to seed the local witness before exercising a hit and then replacement.
                repeat(4) { assertSame(original, read()) }
                val admitted = witness.entry
                if (supportsConditionalRcwPublication) assertTrue(admitted != null)
                assertSame(original, read())
                assertSame(admitted, witness.entry)
                var next: DelayedNativeObject? = null
                onLookup = {
                    // Lookup may reenter the caller before it hands over an owned result.
                    if (supportsConditionalRcwPublication) assertTrue(witness.inUse)
                    val suspended = witness.entry
                    assertSame(original, readWinRTMapWithPrevious(map, "present", original, witness))
                    assertSame(suspended, witness.entry)
                    original.nativeObject.close()
                    next = create()
                    source["present"] = next
                }
                val changed = read()
                val replacement = checkNotNull(next)
                assertSame(replacement, changed)
                repeat(3) { assertSame(replacement, read()) }
                val beforeFailure = WinRTInspectableComObject.tryProbeReferenceCount(pointer)
                onLookup = { throw WinRTIllegalStateException("Lookup failed", KnownHResults.E_FAIL) }
                val failure = assertFailsWith<WinRTRuntimeException> {
                    readWinRTMapWithPrevious(map, "present", previous, witness)
                }
                assertEquals(KnownHResults.E_FAIL, failure.hResult)
                assertNull(onLookup)
                assertNull(witness.entry)
                assertFalse(witness.inUse)
                assertEquals(beforeFailure, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                assertSame(replacement, read())
                assertNull(read("absent"))
                assertNull(witness.entry)
                assertSame(replacement, read())
                backing["present"] = null
                assertNull(read())
                assertNull(witness.entry)
            }
        } finally {
            owned.forEach { it.close() }
            WinRTPlatformApi.releaseRaw(pointer)
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
        assertNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
    }

    @Test
    fun dictionary_previous_result_preserves_derived_identity_and_releases_replaced_and_absent_results() {
        ComWrappersSupport.clearRegistriesForTests()
        registerRuntimeClassInheritance()
        val hosts = List(2) { WinRTInspectableComObject.inspectableBox("payload", "test.DerivedRuntimeClass") }
        val wrappers = mutableListOf<TestBaseRuntimeClassWrapper>()
        val adapter = WinRTReferenceValueAdapters.generatedRuntimeClass(
            TestBaseRuntimeClassWrapper::class, WinRTTypeHandle("test.BaseRuntimeClass", IID.IInspectable),
        ) { reference ->
            ComWrappersSupport.wrapRuntimeClass(reference, TestBaseRuntimeClassWrapper::class) {
                error("Expected the registered derived factory")
            }
        }
        val pointers = mutableListOf<RawAddress>()
        try {
            hosts.forEach { host -> wrappers += adapter.projectOwnedAbi(host.ownedInspectablePointer()) }
            pointers += wrappers.map { it.nativeObject.pointer.asRawAddress() }
            val counts = pointers.map { checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(it)) }
            val keys = WinRTReferenceValueAdapters.string
            val values = WinRTReferenceValueAdapters.nullableReference(adapter)
            val backing = mutableMapOf<String, TestBaseRuntimeClassWrapper?>()
            val witness = WinRTMapResultWitness()
            fun checkReads(map: Map<String, TestBaseRuntimeClassWrapper?>) {
                backing["value"] = wrappers[0]
                var previous = readWinRTMapWithPrevious(map, "value", null, witness)
                assertSame(wrappers[0], previous)
                previous = readWinRTMapWithPrevious(map, "value", previous, witness)
                assertSame(wrappers[0], previous)
                backing["value"] = wrappers[1]
                previous = readWinRTMapWithPrevious(map, "value", previous, witness)
                assertSame(wrappers[1], previous)
                backing["value"] = null
                previous = readWinRTMapWithPrevious(map, "value", previous, witness)
                assertNull(previous)
                assertNull(readWinRTMapWithPrevious(map, "missing", previous, witness))
            }
            val mapAbi = WinRTDictionaryProjection.fromManaged(backing, keys, values)
            checkNotNull(WinRTDictionaryProjection.fromAbi(mapAbi, keys, values)).use(::checkReads)
            val viewAbi = WinRTReadOnlyDictionaryProjection.fromManaged(backing, keys, values)
            checkNotNull(WinRTReadOnlyDictionaryProjection.fromAbi(viewAbi, keys, values)).use(::checkReads)
            assertEquals(counts, pointers.map { WinRTInspectableComObject.tryProbeReferenceCount(it) })
        } finally {
            wrappers.forEach { it.nativeObject.close() }
            hosts.forEach { it.close() }
            ComWrappersSupport.clearRegistriesForTests()
        }
        pointers.forEach { assertNull(WinRTInspectableComObject.tryProbeReferenceCount(it)) }
    }

    @Test
    fun a_generated_map_cache_miss_preserves_nullable_layers_class_checks_and_ownership() {
        ComWrappersSupport.clearRegistriesForTests()
        registerRuntimeClassInheritance()
        val host = WinRTInspectableComObject.inspectableBox("payload", "test.BaseRuntimeClass")
        val type = WinRTTypeHandle("test.BaseRuntimeClass", IID.IInspectable)
        val pointer = host.ownedInspectablePointer()
        val reference = IInspectableReference(pointer.asRawComPtr(), type.interfaceId)
        val unrelated = TestTypedWrapper(type, reference)
        var projected: TestBaseRuntimeClassWrapper? = null
        var calls = 0
        val adapter = WinRTReferenceValueAdapters.generatedRuntimeClass(TestBaseRuntimeClassWrapper::class, type) { ref ->
            calls++
            if (calls > 1) {
                ref.close()
                error("rejected owner")
            }
            ComWrappersSupport.wrapRuntimeClass(ref, TestBaseRuntimeClassWrapper::class) {
                TestBaseRuntimeClassWrapper(it)
            }
        }
        val optional = WinRTReferenceValueAdapters.nullableReference(WinRTReferenceValueAdapters.nullableReference(adapter))
        try {
            ComWrappersSupport.registerRuntimeClassWrapper(unrelated, reference)
            val before = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            val expected = checkNotNull(WinRTReferenceValueAdapters.generatedMapValueType(optional))
            assertEquals(TestBaseRuntimeClassWrapper::class, expected)
            assertNull(optional.projectAfterMapCacheMiss(RawAddress.Null))
            assertFailsWith<WinRTInvalidCastException> { adapter.projectAfterMapCacheMiss(RawAddress.Null) }
            val owned = host.ownedInspectablePointer()
            assertNull(ComWrappersSupport.tryConsumeCachedRcwForOwnedRuntimeClass(owned, expected))
            val result = checkNotNull(optional.projectAfterMapCacheMiss(owned))
            projected = result
            assertEquals(1, calls)
            assertEquals(before + 1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            // Registration alone cannot displace the unrelated live identity.
            val probe = host.ownedInspectablePointer()
            val cached = ComWrappersSupport.tryConsumeExistingRcwForOwnedRuntimeClass(probe, TestTypedWrapper::class)
            if (cached == null) WinRTPlatformApi.releaseRaw(probe)
            assertSame(unrelated, cached)
            assertFalse(unrelated.nativeObject.isDisposed)
            reference.close()
            // After it retires, another reader can publish between the two cache probes.
            val late = host.ownedInspectablePointer()
            assertNull(ComWrappersSupport.tryConsumeCachedRcwForOwnedRuntimeClass(late, expected))
            ComWrappersSupport.registerRuntimeClassWrapper(result, result.nativeObject)
            assertSame(result, optional.projectAfterMapCacheMiss(late))
            assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            assertEquals(1, calls)
            result.nativeObject.close()
            assertFailsWith<IllegalStateException> { optional.projectAfterMapCacheMiss(host.ownedInspectablePointer()) }
            assertEquals(2, calls)
            assertEquals(before - 1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
        } finally {
            projected?.nativeObject?.close()
            reference.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
        assertNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
    }

    @Test
    fun generated_collection_result_rejects_an_unrelated_wrapper_with_the_same_type_handle() {
        ComWrappersSupport.clearRegistriesForTests()
        registerRuntimeClassInheritance()
        val host = WinRTInspectableComObject.inspectableBox("payload", "test.BaseRuntimeClass")
        val type = WinRTTypeHandle("test.BaseRuntimeClass", IID.IInspectable)
        val pointer = host.ownedInspectablePointer()
        val reference = IInspectableReference(pointer.asRawComPtr(), IID.IInspectable)
        val unrelated = TestTypedWrapper(type, reference)
        var projected: TestBaseRuntimeClassWrapper? = null
        try {
            ComWrappersSupport.registerRuntimeClassWrapper(unrelated, reference)
            val before = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            val adapter = WinRTReferenceValueAdapters.generatedRuntimeClass(TestBaseRuntimeClassWrapper::class, type) { ref ->
                ComWrappersSupport.wrapRuntimeClass(ref, TestBaseRuntimeClassWrapper::class) {
                    TestBaseRuntimeClassWrapper(it)
                }
            }
            val result = adapter.projectOwnedAbi(host.ownedInspectablePointer())
            projected = result
            assertEquals(before + 1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            result.nativeObject.close()
            assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            assertFalse(unrelated.nativeObject.isDisposed)
        } finally {
            projected?.nativeObject?.close()
            reference.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
        assertNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
    }

    @Test
    fun generated_collection_result_preserves_derived_identity_and_consumes_each_abi_owner() {
        // CsWinRT WindowsRuntimeUnsealedObjectMarshaller.ConvertToManaged supplies the
        // class callback. The callback, not the collection, chooses and publishes a derived RCW.
        ComWrappersSupport.clearRegistriesForTests()
        var failCreation = false
        registerRuntimeClassInheritance { reference ->
            if (failCreation) error("failed creation") else TestDerivedRuntimeClassWrapper(reference)
        }
        val host = WinRTInspectableComObject.inspectableBox("payload", "test.DerivedRuntimeClass")
        val type = WinRTTypeHandle("test.BaseRuntimeClass", IID.IInspectable)
        var calls = 0
        val adapter = WinRTReferenceValueAdapters.generatedRuntimeClass(TestBaseRuntimeClassWrapper::class, type) { ref ->
            calls++
            assertEquals(type.interfaceId, ref.interfaceId)
            ComWrappersSupport.wrapRuntimeClass(ref, TestBaseRuntimeClassWrapper::class) {
                error("The derived factory must be selected.")
            }
        }
        val pointer = host.ownedInspectablePointer()
        var projected: TestBaseRuntimeClassWrapper? = null
        try {
            val first = adapter.projectOwnedAbi(pointer)
            projected = first
            assertTrue(first is TestDerivedRuntimeClassWrapper)
            assertSame(first, adapter.projectOwnedAbi(host.ownedInspectablePointer()))
            assertEquals(1, calls)
            assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            first.nativeObject.close()
            failCreation = true
            assertFailsWith<IllegalStateException> { adapter.projectOwnedAbi(host.ownedInspectablePointer()) }
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
        } finally {
            projected?.nativeObject?.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun generated_collection_results_reuse_live_wrappers_outside_the_hot_cache() {
        // CsWinRT ComWrappers looks up identity before entering the generated factory.
        // Rotating live objects must not reconstruct temporary owners after a hot-cache miss.
        ComWrappersSupport.clearRegistriesForTests()
        registerRuntimeClassInheritance()
        val hosts = List(64) { WinRTInspectableComObject.inspectableBox("payload", "test.DerivedRuntimeClass") }
        val wrappers = mutableListOf<TestBaseRuntimeClassWrapper>()
        var calls = 0
        val adapter = WinRTReferenceValueAdapters.generatedRuntimeClass(
            TestBaseRuntimeClassWrapper::class, WinRTTypeHandle("test.BaseRuntimeClass", IID.IInspectable),
        ) { reference ->
            calls++
            ComWrappersSupport.wrapRuntimeClass(reference, TestBaseRuntimeClassWrapper::class) {
                error("The derived factory must be selected.")
            }
        }
        try {
            hosts.forEach { wrappers += adapter.projectOwnedAbi(it.ownedInspectablePointer()) }
            hosts.forEachIndexed { index, host ->
                assertSame(wrappers[index], adapter.projectOwnedAbi(host.ownedInspectablePointer()))
            }
            assertEquals(hosts.size, calls)
        } finally {
            wrappers.forEach { it.nativeObject.close() }
            hosts.forEach { it.close() }
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun runtime_class_wrap_keeps_the_static_type_for_unknown_or_incompatible_runtime_names() {
        // CsWinRT retains the static class for tear-offs and inaccurate GetRuntimeClassName.
        ComWrappersSupport.clearRegistriesForTests()
        registerRuntimeClassInheritance()
        registerGeneratedProjectionTypeIndex(TestRuntimeClassWrapper::class, "test.Unrelated", "RuntimeClass", "")
        var unrelatedFactoryCalls = 0
        ComWrappersSupport.registerRuntimeClassFactory("test.Unrelated") {
            unrelatedFactoryCalls += 1
            TestRuntimeClassWrapper(it)
        }
        try {
            for (runtimeName in listOf("test.Unrelated", "test.Unknown")) {
                val host = WinRTInspectableComObject.inspectableBox("payload", runtimeName)
                var wrapper: TestBaseRuntimeClassWrapper? = null
                try {
                    wrapper = ComWrappersSupport.wrapRuntimeClass(
                        IInspectableReference(host.ownedInspectablePointer().asRawComPtr(), IID.IInspectable),
                        TestBaseRuntimeClassWrapper::class,
                    ) { TestBaseRuntimeClassWrapper(it) }
                    assertEquals(TestBaseRuntimeClassWrapper::class, wrapper::class)
                } finally {
                    wrapper?.nativeObject?.close()
                    host.close()
                }
                val staticHost = WinRTInspectableComObject.inspectableBox("payload", runtimeName)
                val staticPointer = staticHost.ownedInspectablePointer()
                var staticWrapper: TestBaseRuntimeClassWrapper? = null
                try {
                    staticWrapper = ComWrappersSupport.createRcwForComObject(
                        staticPointer,
                        WinRTTypeHandle("test.BaseRuntimeClass", IID.IInspectable),
                    ) as TestBaseRuntimeClassWrapper
                    assertEquals(TestBaseRuntimeClassWrapper::class, staticWrapper::class)
                } finally {
                    staticWrapper?.nativeObject?.close()
                    WinRTPlatformApi.releaseRaw(staticPointer)
                    staticHost.close()
                }
            }
            assertEquals(0, unrelatedFactoryCalls)
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun runtime_class_wrap_releases_the_owned_reference_when_the_selected_factory_fails() {
        ComWrappersSupport.clearRegistriesForTests()
        registerGeneratedProjectionTypeIndex(
            TestBaseRuntimeClassWrapper::class, "test.BaseRuntimeClass", "RuntimeClass", "",
        )
        registerGeneratedProjectionTypeIndex(
            TestDerivedRuntimeClassWrapper::class, "test.DerivedRuntimeClass", "RuntimeClass", "test.BaseRuntimeClass",
        )
        ComWrappersSupport.registerRuntimeClassFactory("test.DerivedRuntimeClass") { error("factory failure") }
        val host = WinRTInspectableComObject.inspectableBox("payload", "test.DerivedRuntimeClass")
        val pointer = host.ownedInspectablePointer()
        try {
            assertFailsWith<IllegalStateException> {
                ComWrappersSupport.wrapRuntimeClass(
                    IInspectableReference(pointer.asRawComPtr(), IID.IInspectable),
                    TestBaseRuntimeClassWrapper::class,
                ) { error("The derived factory must be selected.") }
            }
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
        } finally {
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    private fun registerRuntimeClassInheritance(
        derivedFactory: (IInspectableReference) -> Any = ::TestDerivedRuntimeClassWrapper,
    ) {
        registerGeneratedProjectionTypeIndex(
            TestBaseRuntimeClassWrapper::class, "test.BaseRuntimeClass", "RuntimeClass", "", IID.IInspectable.toString(),
        )
        // An omitted intermediate projection still contributes its WinMD inheritance.
        registerGeneratedProjectionTypeIndex(
            TestDerivedRuntimeClassWrapper::class, "test.DerivedRuntimeClass", "RuntimeClass", "test.Intermediate",
        )
        TypeNameSupport.registerProjectionTypeBaseTypeMapping(mapOf("test.Intermediate" to "test.BaseRuntimeClass"))
        ComWrappersSupport.registerRuntimeClassFactory("test.BaseRuntimeClass") { TestBaseRuntimeClassWrapper(it) }
        ComWrappersSupport.registerRuntimeClassFactory("test.DerivedRuntimeClass", derivedFactory)
    }

    @Test
    fun typed_runtime_class_owned_probe_keeps_pointer_on_cache_miss() {
        ComWrappersSupport.clearRegistriesForTests()
        val host = WinRTInspectableComObject.inspectableBox(
            value = "payload",
            runtimeClassName = "test.TypedOwnedRuntimeClassMiss",
        )
        val ownedPointer = host.ownedInspectablePointer()
        val before = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(ownedPointer))

        try {
            assertNull(
                ComWrappersSupport.tryConsumeCachedRcwForOwnedRuntimeClass(
                    pointer = ownedPointer,
                    expectedType = TestRuntimeClassWrapper::class,
                ),
            )
            assertEquals(
                before,
                WinRTInspectableComObject.tryProbeReferenceCount(ownedPointer),
            )
        } finally {
            WinRTPlatformApi.releaseRaw(ownedPointer)
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun typed_runtime_class_owned_probe_keeps_pointer_on_static_type_mismatch() {
        ComWrappersSupport.clearRegistriesForTests()
        val runtimeClassName = "test.TypedOwnedRuntimeClassMismatch"
        ComWrappersSupport.registerRuntimeClassFactory(runtimeClassName) { inspectable ->
            TestRuntimeClassWrapper(inspectable)
        }
        val host = WinRTInspectableComObject.inspectableBox(
            value = "payload",
            runtimeClassName = runtimeClassName,
        )
        val cachedPointer = host.detachReference(IID.IInspectable)
        val cached = ComWrappersSupport.createRcwForComObject(cachedPointer)
            as TestRuntimeClassWrapper

        try {
            val ownedPointer = host.ownedInspectablePointer()
            val before = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(ownedPointer))

            assertNull(
                ComWrappersSupport.tryConsumeCachedRcwForOwnedRuntimeClass(
                    pointer = ownedPointer,
                    expectedType = TestDerivedRuntimeClassWrapper::class,
                ),
            )
            val witness = WinRTMapResultWitness()
            assertNull(ComWrappersSupport.tryConsumePreviousRcwForOwnedRuntimeClass(
                ownedPointer, TestDerivedRuntimeClassWrapper::class, null, null, witness,
            ))
            assertNull(witness.entry)
            assertEquals(
                before,
                WinRTInspectableComObject.tryProbeReferenceCount(ownedPointer),
            )
            WinRTPlatformApi.releaseRaw(ownedPointer)
        } finally {
            cached.nativeObject.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun owned_untyped_rcw_transfers_cold_reference_and_consumes_cache_hit() {
        ComWrappersSupport.clearRegistriesForTests()
        val host = WinRTInspectableComObject.inspectableBox(
            value = null,
            runtimeClassName = "test.UnregisteredOwnedObject",
        )
        val firstPointer = host.ownedInspectablePointer()
        val firstReferenceCount = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(firstPointer))
        val first = requireNotNull(ComWrappersSupport.createRcwForOwnedComObject(firstPointer)) as IWinRTObject

        try {
            assertEquals(
                firstReferenceCount,
                WinRTInspectableComObject.tryProbeReferenceCount(first.nativeObject.pointer.asRawAddress()),
            )

            // Exercise promotion and repeated weak hits before verifying final release.
            repeat(8) {
                val duplicatePointer = host.ownedInspectablePointer()
                val beforeCacheHit = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(duplicatePointer))
                val second = ComWrappersSupport.createRcwForOwnedComObject(duplicatePointer)

                assertSame(first, second)
                assertEquals(
                    beforeCacheHit - 1u,
                    WinRTInspectableComObject.tryProbeReferenceCount(first.nativeObject.pointer.asRawAddress()),
                )
            }
        } finally {
            first.nativeObject.close()
            host.close()
            assertNull(WinRTInspectableComObject.tryProbeReferenceCount(firstPointer))
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun owned_object_marshaller_consumes_cached_rcw_reference() {
        ComWrappersSupport.clearRegistriesForTests()
        val host = WinRTInspectableComObject.inspectableBox(
            value = null,
            runtimeClassName = "test.CachedOwnedObject",
        )
        val firstPointer = host.ownedInspectablePointer()
        val first = requireNotNull(
            ComWrappersSupport.createRcwForOwnedComObject(firstPointer),
        ) as IWinRTObject

        try {
            val duplicatePointer = host.ownedInspectablePointer()
            val beforeCacheHit = checkNotNull(
                WinRTInspectableComObject.tryProbeReferenceCount(duplicatePointer),
            )

            assertSame(first, WinRTObjectMarshaller.fromOwnedAbi(duplicatePointer))
            assertEquals(
                beforeCacheHit - 1u,
                WinRTInspectableComObject.tryProbeReferenceCount(first.nativeObject.pointer.asRawAddress()),
            )
        } finally {
            first.nativeObject.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun owned_object_marshaller_reuses_canonical_identity_after_direct_cache_miss() {
        // CsWinRT WindowsRuntimeObjectMarshaller.ConvertToManaged enters
        // ComWrappers once. Skipping a repeated direct probe must still resolve
        // another interface pointer to the same canonical IUnknown identity.
        ComWrappersSupport.clearRegistriesForTests()
        val primaryId = Guid("49494949-4949-4949-4949-494949494951")
        val aliasId = Guid("49494949-4949-4949-4949-494949494952")
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(primaryId, emptyList()),
                WinRTInspectableInterfaceDefinition(aliasId, emptyList()),
            ),
            defaultInterfaceId = primaryId,
            runtimeClassName = "test.OwnedObjectWithInterfaceAlias",
        )
        var wrapper: IWinRTObject? = null
        try {
            val firstPointer = host.ownedInspectablePointer()
            val first = requireNotNull(WinRTObjectMarshaller.fromOwnedAbi(firstPointer)) as IWinRTObject
            wrapper = first
            repeat(2) {
                val aliasPointer = host.createReference(aliasId).use { it.acquireOwnedPointer().asRawAddress() }
                assertNotEquals(firstPointer, aliasPointer)
                val before = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(firstPointer))
                assertSame(first, WinRTObjectMarshaller.fromOwnedAbi(aliasPointer))
                assertEquals(before - 1u, WinRTInspectableComObject.tryProbeReferenceCount(firstPointer))
            }
        } finally {
            wrapper?.nativeObject?.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun owned_object_marshaller_prefers_a_live_direct_rcw_even_for_a_managed_target() {
        ComWrappersSupport.clearRegistriesForTests()
        val managed = Any()
        val host = WinRTInspectableComObject.inspectableBox(
            value = managed,
            runtimeClassName = "test.ManagedOwnedObjectWithRcw",
        )
        var wrapper: IWinRTObject? = null
        try {
            val pointer = host.ownedInspectablePointer()
            val rcw = ComWrappersSupport.createRcwForOwnedComObject(pointer) as IWinRTObject
            wrapper = rcw
            val held = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            assertSame(rcw, WinRTObjectMarshaller.fromOwnedAbi(host.ownedInspectablePointer()))
            assertEquals(held, WinRTInspectableComObject.tryProbeReferenceCount(pointer))

            val uncached = ComWrappersSupport.projectOwnedInspectable(
                host.ownedInspectablePointer(),
                tryUseCache = false,
                unwrapManaged = true,
            )
            assertSame(managed, uncached)
            assertEquals(held, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            assertSame(rcw, WinRTObjectMarshaller.fromOwnedAbi(host.ownedInspectablePointer()))
            assertEquals(held, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
        } finally {
            wrapper?.nativeObject?.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun owned_object_marshaller_returns_managed_ccw_identity_and_consumes_reference() {
        ComWrappersSupport.clearRegistriesForTests()
        val managed = Any()
        val host = WinRTInspectableComObject.inspectableBox(
            value = managed,
            runtimeClassName = "test.ManagedOwnedObject",
        )
        val pointer = host.ownedInspectablePointer()
        val before = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))

        try {
            assertSame(managed, WinRTObjectMarshaller.fromOwnedAbi(pointer))
            assertEquals(
                before - 1u,
                WinRTInspectableComObject.tryProbeReferenceCount(pointer),
            )
        } finally {
            host.close()
            assertNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun owned_untyped_rcw_releases_reference_when_runtime_factory_fails() {
        ComWrappersSupport.clearRegistriesForTests()
        val host = WinRTInspectableComObject.inspectableBox(
            value = null,
            runtimeClassName = "test.ThrowingOwnedObject",
        )
        ComWrappersSupport.registerRuntimeClassFactory("test.ThrowingOwnedObject") {
            error("synthetic owned RCW failure")
        }
        val pointer = host.ownedInspectablePointer()
        val before = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))

        try {
            assertFailsWith<IllegalStateException> {
                ComWrappersSupport.createRcwForOwnedComObject(pointer)
            }
            assertEquals(
                before - 1u,
                WinRTInspectableComObject.tryProbeReferenceCount(pointer),
            )
        } finally {
            host.close()
            assertNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun owned_delegate_rcw_reuses_projection_identity_and_consumes_duplicate_abi_reference() {
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("45454545-4545-4545-4545-454545454545")
        val typeHandle = WinRTTypeHandle("test.TestDelegate", interfaceId)
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = interfaceId,
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val handle = WinRTDelegateBridge.createUnitDelegate(interfaceId, emptyList()) { }
        var wrappersCreated = 0
        val factory: (IUnknownReference, WinRTTypeHandle) -> TestDelegateWrapper = { reference, projectedType ->
            wrappersCreated += 1
            TestDelegateWrapper(
                primaryTypeHandle = projectedType,
                delegateReference = WinRTDelegateReference.fromOwnedReference(reference, descriptor),
            )
        }
        fun detachDelegateReference(): RawAddress =
            handle.createReference().use { reference ->
                reference.acquireOwnedPointer().asRawAddress()
            }

        var projected: TestDelegateWrapper? = null
        try {
            val first = requireNotNull(
                ComWrappersSupport.createRcwForOwnedComObject(
                    pointer = detachDelegateReference(),
                    staticallyDeterminedType = typeHandle,
                    factory = factory,
                ),
            )
            projected = first
            val canonicalPointer = first.nativeObject.pointer.asRawAddress()
            val retainedReferenceCount = requireNotNull(
                WinRTInspectableComObject.tryProbeReferenceCount(canonicalPointer),
            )
            val hotProbePointer = detachDelegateReference()
            assertEquals(
                retainedReferenceCount + 1u,
                WinRTInspectableComObject.tryProbeReferenceCount(hotProbePointer),
            )

            val hotProbe = requireNotNull(
                ComWrappersSupport.tryConsumeCachedRcwForOwnedComObject<TestDelegateWrapper>(
                    pointer = hotProbePointer,
                    staticallyDeterminedType = typeHandle,
                ),
            )

            assertSame(first, hotProbe)
            assertEquals(
                retainedReferenceCount,
                WinRTInspectableComObject.tryProbeReferenceCount(canonicalPointer),
            )

            val duplicatePointer = detachDelegateReference()
            assertEquals(
                retainedReferenceCount + 1u,
                WinRTInspectableComObject.tryProbeReferenceCount(duplicatePointer),
            )

            val second = requireNotNull(
                ComWrappersSupport.createRcwForOwnedComObject(
                    pointer = duplicatePointer,
                    staticallyDeterminedType = typeHandle,
                    factory = factory,
                ),
            )

            assertSame(first, second)
            assertEquals(1, wrappersCreated)
            assertEquals(
                retainedReferenceCount,
                WinRTInspectableComObject.tryProbeReferenceCount(canonicalPointer),
            )

            first.nativeObject.close()
            val replacement = requireNotNull(
                ComWrappersSupport.createRcwForOwnedComObject(
                    pointer = detachDelegateReference(),
                    staticallyDeterminedType = typeHandle,
                    factory = factory,
                ),
            )
            projected = replacement

            assertNotSame(first, replacement)
            assertEquals(2, wrappersCreated)
            assertFalse(replacement.nativeObject.isDisposed)
        } finally {
            projected?.nativeObject?.close()
            handle.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun typed_owned_rcw_does_not_reuse_incompatible_registered_object() {
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("49494949-4949-4949-4949-494949494949")
        val typeHandle = WinRTTypeHandle("test.ITypedOwned", interfaceId)
        val managed = TestManagedType("registered")
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(interfaceId, methods = emptyList()),
            ),
            defaultInterfaceId = interfaceId,
        )
        val pointer = host.detachReference(interfaceId)
        ComWrappersSupport.registerObjectForComInterface(managed, pointer)

        val wrapper = requireNotNull(
            ComWrappersSupport.createRcwForOwnedComObject(
                pointer = pointer,
                staticallyDeterminedType = typeHandle,
                factory = { reference, projectedType ->
                    SingleInterfaceOptimizedObject(projectedType, reference)
                },
            ),
        )

        try {
            assertNotSame(managed as Any, wrapper as Any)
            assertEquals(typeHandle, wrapper.primaryTypeHandle)
            assertFalse(wrapper.nativeObject.isDisposed)
        } finally {
            wrapper.nativeObject.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun owned_rcw_and_cache_probe_release_input_when_cache_validation_throws() {
        // CsWinRT IWeakReferenceSourceMethods.GetWeakReference keeps the out pointer
        // in its finally DisposeAbi even if RCW identity/cache validation throws.
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("49494949-4949-4949-4949-494949494941")
        val aliasInterfaceId = Guid("49494949-4949-4949-4949-494949494943")
        val typeHandle = WinRTTypeHandle("test.ITypedOwnedCacheFailure", interfaceId)
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(interfaceId, emptyList()),
                WinRTInspectableInterfaceDefinition(aliasInterfaceId, emptyList()),
            ),
            defaultInterfaceId = interfaceId,
        )
        var source: ComObjectReference? = null
        try {
            val reference = host.createPrimaryReference()
            source = reference
            val pointer = reference.pointer.asRawAddress()
            val expectedFailure = IllegalStateException("cached native reference unavailable")
            var failValidation = false
            val cached = object : IWinRTObject {
                override val nativeObject: ComObjectReference
                    get() = if (failValidation) throw expectedFailure else reference
                override val primaryTypeHandle: WinRTTypeHandle = typeHandle
            }
            ComWrappersSupport.registerObjectForComInterface(cached, pointer)
            val retainedCount = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            failValidation = true
            val ownedPointer = reference.acquireOwnedPointer().asRawAddress()

            val failure = assertFailsWith<IllegalStateException> {
                ComWrappersSupport.createRcwForOwnedComObject<Any>(ownedPointer, typeHandle) { _, _ ->
                    error("Cached RCW validation must fail before the factory runs.")
                }
            }
            assertSame(expectedFailure, failure)
            assertEquals(retainedCount, WinRTInspectableComObject.tryProbeReferenceCount(pointer))

            // A previously unseen interface pointer reaches the same failing
            // wrapper through canonical IUnknown lookup. Its owned input must
            // still be released exactly once when that validation throws.
            val aliasPointer = host.createReference(aliasInterfaceId).use { alias ->
                alias.acquireOwnedPointer().asRawAddress()
            }
            assertNotEquals(pointer, aliasPointer)
            val aliasFailure = assertFailsWith<IllegalStateException> {
                ComWrappersSupport.createRcwForOwnedComObject<Any>(
                    aliasPointer,
                    WinRTTypeHandle("test.ITypedOwnedCacheFailureAlias", aliasInterfaceId),
                ) { _, _ -> error("Canonical cache validation must fail before construction.") }
            }
            assertSame(expectedFailure, aliasFailure)
            assertEquals(retainedCount, WinRTInspectableComObject.tryProbeReferenceCount(pointer))

            val dynamicDirect = reference.acquireOwnedPointer().asRawAddress()
            assertSame(expectedFailure, assertFailsWith<IllegalStateException> {
                WinRTObjectMarshaller.fromOwnedAbi(dynamicDirect)
            })
            assertEquals(retainedCount, WinRTInspectableComObject.tryProbeReferenceCount(pointer))

            val dynamicAlias = host.createReference(aliasInterfaceId).use { it.acquireOwnedPointer().asRawAddress() }
            assertSame(expectedFailure, assertFailsWith<IllegalStateException> {
                ComWrappersSupport.createRcwForOwnedComObject(dynamicAlias)
            })
            assertEquals(retainedCount, WinRTInspectableComObject.tryProbeReferenceCount(pointer))

            // Collection projection probes the typed hot cache before full creation.
            // A validation exception must consume its owned input at that entry too.
            val probeOwnedPointer = reference.acquireOwnedPointer().asRawAddress()
            val probeFailure = assertFailsWith<IllegalStateException> {
                ComWrappersSupport.tryConsumeCachedRcwForOwnedComObject<Any>(probeOwnedPointer, typeHandle)
            }
            assertSame(expectedFailure, probeFailure)
            assertEquals(retainedCount, WinRTInspectableComObject.tryProbeReferenceCount(pointer))

            // Generated class returns and collection adapters consume their owned input
            // at the same boundary, including failures in a cached custom wrapper.
            for (fullCache in listOf(false, true)) {
                val classOwnedPointer = reference.acquireOwnedPointer().asRawAddress()
                val classFailure = assertFailsWith<IllegalStateException> {
                    if (fullCache) {
                        ComWrappersSupport.tryConsumeExistingRcwForOwnedRuntimeClass(classOwnedPointer, Any::class)
                    } else {
                        ComWrappersSupport.tryConsumeCachedRcwForOwnedRuntimeClass(classOwnedPointer, Any::class)
                    }
                }
                assertSame(expectedFailure, classFailure)
                assertEquals(retainedCount, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            }
        } finally {
            source?.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun typed_owned_rcw_releases_adopted_reference_once_when_factory_throws() {
        // CsWinRT ObjectReference.Attach transfers ownership to a reference owner;
        // cleanup after that transfer uses the owner, not a second raw DisposeAbi.
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("49494949-4949-4949-4949-494949494942")
        val typeHandle = WinRTTypeHandle("test.ITypedOwnedFactoryFailure", interfaceId)
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(interfaceId, emptyList())),
            defaultInterfaceId = interfaceId,
        )
        var source: ComObjectReference? = null
        try {
            val reference = host.createPrimaryReference()
            source = reference
            val pointer = reference.pointer.asRawAddress()
            val retainedCount = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            val ownedPointer = reference.acquireOwnedPointer().asRawAddress()
            val expectedFailure = IllegalStateException("typed RCW factory failed")

            val failure = assertFailsWith<IllegalStateException> {
                ComWrappersSupport.createRcwForOwnedComObject<Any>(ownedPointer, typeHandle) { _, _ ->
                    throw expectedFailure
                }
            }
            assertSame(expectedFailure, failure)
            assertEquals(retainedCount, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            PlatformFinalization.drain()
            assertEquals(retainedCount, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
        } finally {
            source?.close()
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun typed_owned_rcw_consumes_input_on_context_failure_but_ordinary_create_keeps_it() {
        if (!PlatformRuntime.isWindows) return
        // ObjectReference.Attach only clears its ref pointer after construction.
        // Kotlin's opt-in consuming constructor performs that caller rollback;
        // ordinary ComPtr.create preserves the existing caller-owned failure contract.
        ComWrappersSupport.clearRegistriesForTests()
        val typeHandle = WinRTTypeHandle("test.IFailingMarshal", IID.IMarshal)
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = IID.IMarshal,
                    baseKind = WinRTComInterfaceBaseKind.IUnknown,
                    methods = listOf(
                        WinRTInspectableMethodDefinition(
                            signature = ComMethodSignature.of(
                                ComAbiValueKind.Pointer, ComAbiValueKind.Pointer,
                                ComAbiValueKind.Int32, ComAbiValueKind.Pointer,
                                ComAbiValueKind.Int32, ComAbiValueKind.Pointer,
                            ),
                            handler = { _: List<Any?> -> KnownHResults.E_FAIL.value },
                        ),
                    ),
                ),
            ),
            defaultInterfaceId = IID.IMarshal,
        )
        var legacyOwnedPointer = RawAddress.Null
        try {
            // Bypass reference construction so the owned ABI input exists before
            // its non-agile IMarshal.GetUnmarshalClass deliberately fails.
            val ownedPointer = requireNotNull(host.tryCreateDetachedReference(IID.IMarshal))
            val countWithOwnedInput = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(ownedPointer))
            val failure = assertFailsWith<WinRTRuntimeException> {
                ComWrappersSupport.createRcwForOwnedComObject<Any>(ownedPointer, typeHandle) { _, _ ->
                    error("Context acquisition must fail before the factory runs.")
                }
            }
            assertEquals(KnownHResults.E_FAIL, failure.hResult)
            assertEquals(countWithOwnedInput - 1u, WinRTInspectableComObject.tryProbeReferenceCount(ownedPointer))

            legacyOwnedPointer = requireNotNull(host.tryCreateDetachedReference(IID.IMarshal))
            val countWithLegacyInput = requireNotNull(WinRTInspectableComObject.tryProbeReferenceCount(legacyOwnedPointer))
            val legacyFailure = assertFailsWith<WinRTRuntimeException> {
                ComPtr.create(legacyOwnedPointer.asRawComPtr(), IID.IMarshal)
            }
            assertEquals(KnownHResults.E_FAIL, legacyFailure.hResult)
            assertEquals(countWithLegacyInput, WinRTInspectableComObject.tryProbeReferenceCount(legacyOwnedPointer))
        } finally {
            if (!PlatformAbi.isNull(legacyOwnedPointer)) WinRTPlatformApi.releaseRaw(legacyOwnedPointer)
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun registering_uninitialized_winrt_object_does_not_read_lateinit_native_object() {
        ComWrappersSupport.clearRegistriesForTests()
        val typeHandle = WinRTTypeHandle(
            "test.DelayedNativeObject",
            IID.IInspectable,
        )
        val host = WinRTInspectableComObject.inspectableBox("payload")
        val pointer = host.ownedInspectablePointer()
        val delayed = DelayedNativeObject(typeHandle)
        val delayedReference = IInspectableReference(
            host.ownedInspectablePointer().asRawComPtr(),
            IID.IInspectable,
        )

        try {
            // Composable construction can publish the object before its late-init native reference.
            ComWrappersSupport.registerObjectForComInterface(delayed, pointer)
            delayed.initialize(delayedReference)

            assertSame(
                delayed,
                ComWrappersSupport.findObject(pointer, DelayedNativeObject::class),
            )
        } finally {
            delayedReference.close()
            WinRTPlatformApi.releaseRaw(pointer)
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun directly_constructed_runtime_class_wrapper_can_register_its_com_identity() {
        ComWrappersSupport.clearRegistriesForTests()
        val host = WinRTInspectableComObject.inspectableBox(
            value = "payload",
            runtimeClassName = "test.DirectRuntimeClass",
        )
        val wrapper = TestRuntimeClassWrapper(
            IInspectableReference(host.detachReference(IID.IInspectable).asRawComPtr(), IID.IInspectable),
        )

        try {
            ComWrappersSupport.registerRuntimeClassWrapper(wrapper, wrapper.nativeObject)

            assertSame(
                wrapper,
                ComWrappersSupport.createRcwForComObject(
                    wrapper.nativeObject.pointer.asRawAddress(),
                ),
            )
        } finally {
            wrapper.nativeObject.close()
        }
    }

    @Test
    fun generated_wrap_replaces_disposed_cached_runtime_class() {
        ComWrappersSupport.clearRegistriesForTests()
        val runtimeClassName = "test.DisposedCachedRuntimeClass"
        val wrap: (IInspectableReference) -> TestRuntimeClassWrapper = { instance ->
            val cached = ComWrappersSupport.findObject(
                instance.pointer.asRawAddress(),
                TestRuntimeClassWrapper::class,
            )
            if (cached != null) {
                instance.close()
                cached
            } else {
                TestRuntimeClassWrapper(instance)
            }
        }
        ComWrappersSupport.registerRuntimeClassFactory(runtimeClassName, wrap)

        val host = WinRTInspectableComObject.inspectableBox(
            value = "payload",
            runtimeClassName = runtimeClassName,
        )
        val cached = ComWrappersSupport.createRcwForComObject(
            host.detachReference(IID.IInspectable),
        ) as TestRuntimeClassWrapper
        val freshReference = IInspectableReference(cached.nativeObject.acquireOwnedPointer(), IID.IInspectable)
        cached.nativeObject.close()
        var wrappedAgain: TestRuntimeClassWrapper? = null

        try {
            wrappedAgain = wrap(freshReference)

            assertFalse(wrappedAgain === cached)
            assertSame(freshReference, wrappedAgain.nativeObject)
            assertFalse(wrappedAgain.nativeObject.isDisposed)
        } finally {
            wrappedAgain?.nativeObject?.close()
            if (!freshReference.isDisposed) {
                freshReference.close()
            }
            cached.nativeObject.close()
        }
    }

    @Test
    fun create_ccw_reuses_identity_after_all_external_references_are_closed() {
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("43434343-4343-4343-4343-434343434343")
        ComWrappersSupport.registerCcwFactory(TestManagedType::class) {
            WinRTCcwDefinition(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(interfaceId, methods = emptyList()),
                ),
                defaultInterfaceId = interfaceId,
            )
        }
        val value = TestManagedType("cached")

        val firstPointer = ComWrappersSupport.createCCWForObject(value, interfaceId).use { first ->
            PlatformAbi.pointerKey(first.pointer)
        }
        val secondPointer = ComWrappersSupport.createCCWForObject(value, interfaceId).use { second ->
            PlatformAbi.pointerKey(second.pointer)
        }

        assertEquals(firstPointer, secondPointer)
    }

    @Test
    fun detached_ccw_keeps_same_managed_object_identity_cached_until_native_release() {
        ComWrappersSupport.clearRegistriesForTests()
        val value = Any()
        val detached = ComWrappersSupport.detachCCWForObject(value, IID.IInspectable)

        try {
            ComWrappersSupport.createCCWForObject(value, IID.IInspectable).use { reference ->
                assertEquals(
                    PlatformAbi.pointerKey(detached),
                    PlatformAbi.pointerKey(reference.pointer),
                )
            }
        } finally {
            ComObjectReference(detached.asRawComPtr(), IID.IInspectable).close()
        }
    }

    @Test
    fun detached_ccw_pins_managed_value_while_native_reference_exists() {
        ComWrappersSupport.clearRegistriesForTests()
        val retained = createDetachedManagedValue()

        try {
            repeat(3) {
                PlatformFinalization.drain()
                assertTrue(retained.value.get() != null)
            }
        } finally {
            ComObjectReference(retained.pointer.asRawComPtr(), retained.interfaceId).close()
        }
    }

    @Test
    fun cached_ccw_does_not_permanently_retain_managed_value() {
        ComWrappersSupport.clearRegistriesForTests()
        val value = cacheManagedValueWithoutExternalReference()

        drainUntilCleared(value)
    }

    @Test
    fun cached_ccw_releases_native_host_when_managed_owner_dies_without_cache_traffic() {
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("45454545-4545-4545-4545-454545454547")
        registerWeakCachedTestManagedType(interfaceId)
        fun abandonOwner(): RawAddress {
            val value = TestManagedType("idle-cache")
            return ComWrappersSupport.createCCWForObject(value, interfaceId).use {
                it.pointer.asRawAddress()
            }
        }
        val pointer = abandonOwner()
        for (attempt in 0 until 30) {
            PlatformFinalization.drain()
            if (WinRTInspectableComObject.findRegisteredInboundBinding(pointer) == null) break
        }
        assertNull(WinRTInspectableComObject.findRegisteredInboundBinding(pointer))
    }

    @Test
    fun create_rcw_cache_uses_com_identity_across_interface_pointers() {
        ComWrappersSupport.clearRegistriesForTests()
        val defaultInterfaceId = Guid("66666666-6666-6666-6666-666666666666")
        val secondaryInterfaceId = Guid("77777777-7777-7777-7777-777777777777")
        val created = mutableListOf<TestRuntimeClassWrapper>()
        ComWrappersSupport.registerRuntimeClassFactory("test.RuntimeClass") { inspectable ->
            TestRuntimeClassWrapper(inspectable).also(created::add)
        }
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(defaultInterfaceId, methods = emptyList()),
                WinRTInspectableInterfaceDefinition(secondaryInterfaceId, methods = emptyList()),
            ),
            runtimeClassName = "test.RuntimeClass",
        )
        val defaultPointer = host.detachReference(defaultInterfaceId)
        val secondaryPointer = IUnknownReference(defaultPointer.asRawComPtr(), defaultInterfaceId, preventReleaseOnDispose = true)
            .queryInterface(secondaryInterfaceId)
            .getOrThrow()

        val first = ComWrappersSupport.createRcwForComObject(defaultPointer) as TestRuntimeClassWrapper
        val second = ComWrappersSupport.createRcwForComObject(secondaryPointer.pointer.asRawAddress()) as TestRuntimeClassWrapper

        assertSame(first, second)
        assertEquals(1, created.size)
        secondaryPointer.close()
        first.nativeObject.close()
    }

    @Test
    fun registered_com_interface_object_wins_rcw_identity_lookup() {
        ComWrappersSupport.clearRegistriesForTests()
        val defaultInterfaceId = Guid("46464646-4646-4646-4646-464646464646")
        val secondaryInterfaceId = Guid("47474747-4747-4747-4747-474747474747")
        val managed = TestManagedType("registered")
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(defaultInterfaceId, methods = emptyList()),
                WinRTInspectableInterfaceDefinition(secondaryInterfaceId, methods = emptyList()),
            ),
            runtimeClassName = "test.Registered",
        )
        val defaultPointer = host.detachReference(defaultInterfaceId)
        val secondaryPointer = IUnknownReference(defaultPointer.asRawComPtr(), defaultInterfaceId, preventReleaseOnDispose = true)
            .queryInterface(secondaryInterfaceId)
            .getOrThrow()

        ComWrappersSupport.registerObjectForComInterface(managed, defaultPointer)

        assertSame(managed, ComWrappersSupport.createRcwForComObject(defaultPointer))
        assertSame(managed, ComWrappersSupport.createRcwForComObject(secondaryPointer.pointer.asRawAddress()))
        secondaryPointer.close()
        IUnknownReference(defaultPointer.asRawComPtr(), defaultInterfaceId).close()
    }

    // An object that Kotlin composes over a WinRT base class is registered under the pointers of
    // its creation. A member that returns it hands out another interface of the same object, and
    // the generated `wrap` asks findObject with that pointer before it constructs a wrapper.
    @Test
    fun find_object_follows_another_interface_pointer_to_the_registered_identity() {
        ComWrappersSupport.clearRegistriesForTests()
        val defaultInterfaceId = Guid("48484848-4848-4848-4848-484848484848")
        val secondaryInterfaceId = Guid("49494949-4949-4949-4949-494949494949")
        val composed = TestManagedType("composed")
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(defaultInterfaceId, methods = emptyList()),
                WinRTInspectableInterfaceDefinition(secondaryInterfaceId, methods = emptyList()),
            ),
            runtimeClassName = "test.Composed",
        )
        val defaultPointer = host.detachReference(defaultInterfaceId)
        val secondaryPointer = IUnknownReference(defaultPointer.asRawComPtr(), defaultInterfaceId, preventReleaseOnDispose = true)
            .queryInterface(secondaryInterfaceId)
            .getOrThrow()

        try {
            ComWrappersSupport.registerObjectForComInterface(composed, defaultPointer)
            val secondaryAbi = secondaryPointer.pointer.asRawAddress()

            assertNotEquals(defaultPointer, secondaryAbi)
            assertSame(composed, ComWrappersSupport.findObject(secondaryAbi, TestManagedType::class))
            // Another class than the registered object's is still not found.
            assertNull(ComWrappersSupport.findObject(secondaryAbi, DetachedManagedValue::class))
        } finally {
            secondaryPointer.close()
            IUnknownReference(defaultPointer.asRawComPtr(), defaultInterfaceId).close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun detach_ccw_for_object_returns_owned_abi_pointer() {
        val managed = TestManagedType("detached")
        ComWrappersSupport.createCCWForObject(managed, IID.IInspectable).use { anchor ->
            val address = anchor.pointer.asRawAddress()
            val initialCount = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(address))
            val first = ComWrappersSupport.detachCCWForObject(managed, IID.IInspectable)
            try {
                val second = WinRTObjectMarshaller.fromManaged(managed)
                try {
                    assertEquals(address, first)
                    assertEquals(first, second)
                    assertEquals(initialCount + 2u, WinRTInspectableComObject.tryProbeReferenceCount(address))
                    assertFailsWith<WinRTUnsupportedOperationException> {
                        ComWrappersSupport.detachCCWForObject(managed, Guid("C68347B2-D885-48CB-BA7C-60F54EE28EB0"))
                    }
                } finally {
                    disposeComAbi(second)
                }
                assertEquals(initialCount + 1u, WinRTInspectableComObject.tryProbeReferenceCount(address))
            } finally {
                disposeComAbi(first)
            }
            assertEquals(initialCount, WinRTInspectableComObject.tryProbeReferenceCount(address))
        }
    }

    @Test
    fun detach_ccw_for_object_returns_null_pointer_for_null_value() {
        assertTrue(PlatformAbi.isNull(ComWrappersSupport.detachCCWForObject(null, IID.IInspectable)))
    }

    @Test
    fun non_unwrappable_projection_does_not_access_native_identity() {
        // CsWinRT 3 WindowsRuntimeObjectMarshaller tests HasUnwrappableNativeObjectReference
        // before accessing the reference. Authored projections need not have an RCW identity.
        val projected = object : IWinRTObject {
            override val hasUnwrappableNativeObject: Boolean = false
            override val nativeObject: ComObjectReference
                get() = error("An authored projection has no native identity to unwrap.")
        }

        assertNull(ComWrappersSupport.tryUnwrapObject(projected))
        assertNull(ComWrappersSupport.tryUnwrapObject(projected, WinRTTypeHandle("test.IInspectable", IID.IInspectable)))
    }

    @Test
    fun projection_marshaler_creates_ccw_for_non_unwrappable_winrt_object() {
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("48484848-4848-4848-4848-484848484848")
        ComWrappersSupport.registerAuthoringTypeDetailsFactory(NonUnwrappableProjectionWrapper::class) {
            WinRTCcwDefinition(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(interfaceId, methods = emptyList()),
                ),
                defaultInterfaceId = interfaceId,
                runtimeClassName = "test.AuthoredProjectionWrapper",
            )
        }
        val nativeHost = WinRTInspectableComObject.inspectableBox(
            value = "native",
            runtimeClassName = "test.Native",
        )
        val value = NonUnwrappableProjectionWrapper(nativeHost.detachReference(IID.IInspectable))

        val marshaler = winRTManagedProjectionMarshalerOrNull(
            value,
            WinRTTypeHandle("test.AuthoredProjectionWrapper", interfaceId),
        )
        assertTrue(marshaler != null)
        marshaler.use {
            assertFalse(PlatformAbi.isNull(marshaler.abi))
        }
        value.nativeObject.close()
    }

    @Test
    fun projection_marshaler_uses_common_call_lease_for_rooted_cached_ccw() {
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("49494949-4949-4949-4949-494949494949")
        registerWeakCachedTestManagedType(interfaceId)
        val value = TestManagedType("marshaling-owned")
        val first = winRTProjectionMarshaler(
            value,
            WinRTTypeHandle("test.IManagedMarshaling", interfaceId),
        )
        val second = winRTProjectionMarshaler(
            value,
            WinRTTypeHandle("test.IManagedMarshaling", interfaceId),
        )
        val abi = first.abi
        val typeHandle = WinRTTypeHandle("test.IManagedMarshaling", interfaceId)

        assertNotSame(first, second)
        assertEquals(first.abi, second.abi)
        val expectedLeasedCount = 1u
        assertEquals(expectedLeasedCount, WinRTInspectableComObject.tryProbeReferenceCount(abi))
        assertEquals(abi, tryBorrowWinRTManagedProjectionAbi(value, typeHandle))
        assertEquals(expectedLeasedCount, WinRTInspectableComObject.tryProbeReferenceCount(abi))
        WinRTPlatformApi.addRefRaw(abi)
        assertEquals(expectedLeasedCount + 1u, WinRTInspectableComObject.tryProbeReferenceCount(abi))

        first.close()
        second.close()
        try {
            assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(abi))
            assertSame(value, ComWrappersSupport.findObject(abi, TestManagedType::class))
        } finally {
            WinRTPlatformApi.releaseRaw(abi)
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun cached_call_leases_preserve_interface_addresses_and_canonical_aliases() {
        // CsWinRT's ComInterfaceDispatch preserves the selected vtable address;
        // IUnknown and the default IInspectable may alias the primary interface.
        val firstId = Guid("45454545-4545-4545-4545-454545454545")
        val secondId = Guid("46464646-4646-4646-4646-464646464646")
        val value = Any()
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(firstId, emptyList()),
                WinRTInspectableInterfaceDefinition(secondId, emptyList()),
            ),
            defaultInterfaceId = firstId,
            managedValue = value,
            weakManagedValue = true,
        )
        try {
            fun lease(interfaceId: Guid): WinRTProjectionMarshaler {
                val result = host.tryAcquireStaticCallLease(interfaceId, value)
                    ?: error("Expected a local interface lease.")
                host.endStaticCallLease(value)
                return result
            }
            val first = lease(firstId)
            assertSame(first, lease(IID.IUnknown))
            assertSame(first, lease(IID.IInspectable))
            val second = lease(secondId)
            assertNotEquals(first.abi, second.abi)
            assertEquals(host.borrowCachedInterfacePointer(secondId), second.abi)
            assertEquals(first.abi, lease(firstId).abi)
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(first.abi))

            WinRTPlatformApi.addRefRaw(second.abi)
            try {
                host.close()
                assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(second.abi))
                assertSame(value, host.managedValue)
            } finally {
                WinRTPlatformApi.releaseRaw(second.abi)
            }
        } finally {
            host.close()
        }
    }

    @Test
    fun projected_call_lease_reuses_cached_definition_without_a_per_call_facade() {
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("4E4E4E4E-4E4E-4E4E-4E4E-4E4E4E4E4E4E")
        registerWeakCachedTestManagedType(interfaceId)
        val value = TestManagedType("compiler-call-lease")
        val typeHandle = WinRTTypeHandle("test.IManagedCallLease", interfaceId)
        ComWrappersSupport.createCCWForObject(value, interfaceId).close()

        val first = tryAcquireWinRTManagedProjectionCallLease(value, typeHandle)
            ?: error("Expected the warmed managed CCW call lease.")
        val second = tryAcquireWinRTManagedProjectionCallLease(value, typeHandle)
            ?: error("Expected the cached managed CCW call lease.")
        val abi = first.abi

        assertSame(first, second)
        assertEquals(abi, second.abi)
        assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(abi))
        releaseWinRTManagedProjectionCallLease(first, value)
        releaseWinRTManagedProjectionCallLease(second, value)
        assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(abi))
        ComWrappersSupport.clearRegistriesForTests()
    }

    @Test
    @OptIn(ExperimentalAtomicApi::class)
    fun compiler_injected_projection_state_shares_ccw_identity_and_rebinds_after_reset() {
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("4C4C4C4C-4C4C-4C4C-4C4C-4C4C4C4C4C4C")
        var definitionsCreated = 0
        fun registerFactory() {
            ComWrappersSupport.registerCcwFactory(CompilerProjectedManagedType::class) {
                definitionsCreated += 1
                WinRTCcwDefinition(
                    interfaceDefinitions = listOf(
                        WinRTInspectableInterfaceDefinition(interfaceId, methods = emptyList()),
                    ),
                    defaultInterfaceId = interfaceId,
                )
            }
        }
        registerFactory()
        val value: Any = CompilerProjectedManagedType("compiler-owned-state")
        assertTrue(value is WinRTManagedProjectionStateOwner)
        val owner = value as WinRTManagedProjectionStateOwner
        assertSame(owner.winRTManagedProjectionState(), owner.winRTManagedProjectionState())
        assertEquals(CompilerProjectedManagedType::class,
            (value as WinRTManagedProjectionTypeOwner).winRTManagedProjectionImplementationType())
        val typeHandle = WinRTTypeHandle("test.ICompilerProjectedManaged", interfaceId)

        val directAbi = ComWrappersSupport.createCCWForObject(value, interfaceId).use { reference ->
            reference.pointer.asRawAddress()
        }
        val directPointer = PlatformAbi.pointerKey(directAbi)
        val borrowedReferenceCount = WinRTInspectableComObject.tryProbeReferenceCount(directAbi)
        repeat(2) {
            assertEquals(directAbi, tryBorrowWinRTManagedProjectionAbi(value, typeHandle))
            assertEquals(borrowedReferenceCount, WinRTInspectableComObject.tryProbeReferenceCount(directAbi))
        }
        val firstMarshaler = winRTProjectionMarshaler(value, typeHandle)
        val secondMarshaler = winRTProjectionMarshaler(value, typeHandle)
        assertNotSame(firstMarshaler, secondMarshaler)
        assertEquals(directPointer, PlatformAbi.pointerKey(firstMarshaler.abi))
        assertEquals(directPointer, PlatformAbi.pointerKey(secondMarshaler.abi))
        firstMarshaler.close()
        secondMarshaler.close()
        assertEquals(1, definitionsCreated)

        // CsWinRT ComWrapperCache.GetValue must remain authoritative when the optional
        // object-owned binding is absent, including while a competing caller publishes it.
        owner.winRTManagedProjectionState()!!.binding.store(null)
        assertNull(ComWrappersSupport.tryAcquireCachedCCWCallLease(value, interfaceId))
        ComWrappersSupport.createCCWForObjectForMarshaling(value, interfaceId).use { marshaler ->
            assertEquals(directPointer, PlatformAbi.pointerKey(marshaler.abi))
        }
        assertEquals(1, definitionsCreated)
        assertEquals(borrowedReferenceCount, WinRTInspectableComObject.tryProbeReferenceCount(directAbi))

        ComWrappersSupport.clearRegistriesForTests()
        assertTrue(PlatformAbi.isNull(tryBorrowWinRTManagedProjectionAbi(value, typeHandle)))
        registerFactory()
        winRTProjectionMarshaler(value, typeHandle).close()
        assertFalse(PlatformAbi.isNull(tryBorrowWinRTManagedProjectionAbi(value, typeHandle)))
        assertEquals(2, definitionsCreated)
        ComWrappersSupport.clearRegistriesForTests()
    }

    @Test
    fun inherited_projection_state_keeps_exact_derived_registration_lookup() {
        // CsWinRT ComputeVtables uses the actual implementation type. An open
        // base's compiler-owned state cannot claim that its own class is exact.
        ComWrappersSupport.clearRegistriesForTests()
        val baseId = Guid("5f667d40-c165-42c3-8624-4adfa78ab60c")
        val derivedId = Guid("cf653c3a-6394-45c4-b783-654b705cfd98")
        var baseFactories = 0
        var derivedFactories = 0
        try {
            val base: Any = CompilerProjectedOpenType()
            val derived: Any = CompilerProjectedDerivedType()
            assertTrue(base is WinRTManagedProjectionStateOwner)
            assertFalse(base is WinRTManagedProjectionTypeOwner)
            assertEquals(CompilerProjectedDerivedType::class,
                (derived as WinRTManagedProjectionTypeOwner).winRTManagedProjectionImplementationType())
            ComWrappersSupport.registerCcwFactory(CompilerProjectedOpenType::class) {
                baseFactories++
                WinRTCcwDefinition(
                    listOf(WinRTInspectableInterfaceDefinition(baseId, emptyList())),
                    defaultInterfaceId = baseId,
                )
            }
            ComWrappersSupport.createCCWForObject(derived, baseId).close()
            assertEquals(1, baseFactories)
            ComWrappersSupport.registerCcwFactory(CompilerProjectedDerivedType::class) {
                derivedFactories++
                WinRTCcwDefinition(
                    listOf(WinRTInspectableInterfaceDefinition(derivedId, emptyList())),
                    defaultInterfaceId = derivedId,
                )
            }
            ComWrappersSupport.createCCWForObject(CompilerProjectedDerivedType(), derivedId).close()
            assertEquals(1, derivedFactories)
            assertEquals(1, baseFactories)
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun compiler_injected_projection_state_does_not_pin_managed_ccw_target() {
        val value = cacheCompilerProjectedManagedValueWithoutExternalReference()

        drainUntilCleared(value)
    }

    @Test
    fun marshaling_unwraps_projected_native_wrapper_before_creating_ccw() {
        ComWrappersSupport.clearRegistriesForTests()
        val pointer = WinRTInspectableComObject.inspectableBox(
            value = "native-wrapper",
            runtimeClassName = "test.NativeWrapper",
        ).detachReference(IID.IInspectable)
        val projected = ProjectedInspectableObject(pointer)
        try {
            ComWrappersSupport.createCCWForObjectForMarshaling(projected, IID.IInspectable).use { marshaler ->
                assertEquals(
                    PlatformAbi.pointerKey(pointer),
                    PlatformAbi.pointerKey(marshaler.abi),
                )
            }
        } finally {
            projected.nativeObject.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun failed_projection_marshaling_does_not_pin_managed_ccw_target() {
        val value = failProjectionMarshalingWithMissingInterface()

        drainUntilCleared(value)
    }

    @Test
    fun aggregated_reference_query_interface_releases_temporary_qi_reference_and_wraps_borrowed_pointer() {
        val defaultInterfaceId = Guid("26262626-2626-2626-2626-262626262626")
        val secondaryInterfaceId = Guid("27272727-2727-2727-2727-272727272727")
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(defaultInterfaceId, methods = emptyList()),
                WinRTInspectableInterfaceDefinition(secondaryInterfaceId, methods = emptyList()),
            ),
            defaultInterfaceId = defaultInterfaceId,
            runtimeClassName = "test.Aggregated",
        )
        val pointer = host.detachReference(defaultInterfaceId)
        val source = IInspectableReference(
            pointer = pointer.asRawComPtr(),
            interfaceId = defaultInterfaceId,
            preventReleaseOnDispose = true,
            isAggregated = true,
        )

        val secondary = source.queryInterface(secondaryInterfaceId).getOrThrow()

        assertTrue(secondary.isAggregated)
        secondary.close()
        assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
        source.close()
    }

    @Test
    fun marshaling_a_borrowed_aggregate_transfers_its_queried_interface() {
        // C++/WinRT as<T> adopts QI's result. CsWinRT's unmanaged marshaller
        // likewise publishes an owned ABI pointer even when the source is borrowed.
        val first = Guid("26262626-2626-2626-2626-262626262626")
        val second = Guid("27272727-2727-2727-2727-272727272727")
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(first, second).map { WinRTInspectableInterfaceDefinition(it, emptyList()) },
            defaultInterfaceId = first,
            runtimeClassName = "Test.BorrowedInterfaceCopy",
        ).use { host ->
            val initial = host.state.currentReferenceCount()
            val secondPointer = host.createReference(second).use { it.pointer }
            val inspectable = host.createReference(IID.IInspectable).use { it.pointer.asRawAddress() }
            val owned = host.createReference(first).use { original ->
                IInspectableReference(original.pointer, first, preventReleaseOnDispose = true, isAggregated = true).use { borrowed ->
                    val refs = host.state.currentReferenceCount()
                    val missing = Guid("28282828-2828-2828-2828-282828282828")
                    assertFailsWith<WinRTUnsupportedOperationException> {
                        ComWrappersSupport.createCCWForObject(borrowed, missing)
                    }
                    assertEquals(refs, host.state.currentReferenceCount())
                    val abi = WinRTObjectMarshaller.fromManaged(borrowed)
                    try {
                        assertEquals(inspectable, abi)
                        assertEquals(refs + 1, host.state.currentReferenceCount())
                    } finally {
                        disposeComAbi(abi)
                    }
                    ComWrappersSupport.createCCWForObject(borrowed, second)
                }
            }
            owned.use {
                assertEquals(secondPointer, it.pointer)
                assertEquals(second, it.interfaceId)
                assertFalse(it.isAggregated)
                assertEquals(initial + 1, host.state.currentReferenceCount())
            }
            assertEquals(initial, host.state.currentReferenceCount())
        }
    }

    @Test
    fun create_rcw_uses_static_type_and_helper_type_registration() {
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceType = WinRTTypeHandle("test.IFoo", Guid("11111111-1111-1111-1111-111111111111"))
        val helperType = WinRTTypeHandle("test.IFoo.Helper", Guid("22222222-2222-2222-2222-222222222222"))
        ComWrappersSupport.registerHelperType(interfaceType, helperType)
        ComWrappersSupport.registerTypedRcwFactory(helperType) { inspectable ->
            TestTypedWrapper(helperType, inspectable)
        }

        val host = WinRTInspectableComObject.inspectableBox(
            value = "payload",
            runtimeClassName = "test.RuntimeClass",
        )
        val pointer = host.detachReference(IID.IInspectable)
        val wrapper = ComWrappersSupport.createRcwForComObject(pointer, interfaceType) as TestTypedWrapper

        assertEquals(helperType, wrapper.primaryTypeHandle)
        assertEquals("test.RuntimeClass", wrapper.nativeObject.asInspectable().use { it.getRuntimeClassName() })
        wrapper.nativeObject.close()
    }

    @Test
    fun create_rcw_falls_back_to_single_interface_optimized_object_for_inspectable_ptr_without_registered_factory() {
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("34343434-3434-3434-3434-343434343434")
        val typeHandle = WinRTTypeHandle("test.IFallback", interfaceId)
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = interfaceId,
                    methods = emptyList(),
                ),
            ),
            runtimeClassName = "test.Fallback",
        )

        val pointer = host.detachReference(interfaceId)
        val wrapper = ComWrappersSupport.createRcwForComObject(pointer, typeHandle) as SingleInterfaceOptimizedObject

        assertEquals(typeHandle, wrapper.primaryTypeHandle)
        assertEquals(interfaceId, wrapper.nativeObject.interfaceId)
        assertFalse(wrapper.hasUnwrappableNativeObject)
        assertSame(wrapper.nativeObject, wrapper.getObjectReferenceForType(typeHandle))
        wrapper.nativeObject.close()
    }

    @Test
    fun create_ccw_and_find_object_use_registered_factory() {
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("44444444-4444-4444-4444-444444444444")
        ComWrappersSupport.registerCcwFactory(TestManagedType::class) { value ->
            WinRTCcwDefinition(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = interfaceId,
                        methods = emptyList(),
                    ),
                ),
                defaultInterfaceId = interfaceId,
                runtimeClassName = "test.ManagedType",
            )
        }

        val managed = TestManagedType("payload")
        ComWrappersSupport.createCCWForObject(managed, interfaceId).use { ccw ->
            val pointer = ccw.pointer.asRawAddress()
            val found = ComWrappersSupport.findObject(pointer, TestManagedType::class)
            val info = ComWrappersSupport.getInspectableInfo(pointer) ?: error("Expected inspectable info for managed type CCW.")

            assertSame(managed, found)
            assertEquals("test.ManagedType", info.runtimeClassName)
            assertTrue(info.interfaceIds.contains(interfaceId))
        }
    }

    @Test
    fun composable_projection_returns_each_successful_factory_output_on_failure() {
        val iid = Guid("68de97b8-54b5-4d9d-a8a5-1289d59ae2f4")
        val missing = Guid("68de97b8-54b5-4d9d-a8a5-1289d59ae2f5")
        val interfaces = listOf(WinRTInspectableInterfaceDefinition(iid, emptyList()))
        ComWrappersSupport.clearRegistriesForTests()
        try {
            ComWrappersSupport.registerCcwFactory(TestComposableManagedType::class) {
                WinRTCcwDefinition(interfaceDefinitions = interfaces, defaultInterfaceId = iid)
            }
            WinRTInspectableComObject(interfaces, defaultInterfaceId = iid).use { host ->
                val value = TestComposableManagedType("failed")
                val before = host.currentReferenceCount()
                // An aliased pair of outputs still carries two independent references.
                val unsupported = assertFailsWith<WinRTUnsupportedOperationException> {
                    ComWrappersSupport.createComposableCCWForObject(value, null, missing) { _ ->
                        WinRTComposableFactoryResult(
                            host.acquireReference(IID.IInspectable).asRawComPtr(),
                            host.acquireReference(IID.IInspectable).asRawComPtr(),
                        )
                    }
                }
                assertEquals(KnownHResults.E_NOINTERFACE, unsupported.hResult)
                assertEquals(before, host.currentReferenceCount())
                for (outer in listOf(null, iid)) {
                    val invalid = assertFailsWith<WinRTUnsupportedOperationException> {
                        ComWrappersSupport.createComposableCCWForObject(value, outer) { _, inner, instance ->
                            PlatformAbi.writePointer(inner, host.acquireReference(IID.IInspectable))
                            PlatformAbi.writePointer(instance, RawAddress.Null)
                            KnownHResults.S_OK.value
                        }
                    }
                    assertEquals(KnownHResults.E_POINTER, invalid.hResult)
                    assertEquals(before, host.currentReferenceCount())
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun composable_instance_tear_off_is_retired_before_its_last_release() {
        if (!PlatformRuntime.isWindows) return
        val iid = Guid("80891084-5ee1-4c7b-92cf-efa84a20b753")
        val interfaces = listOf(WinRTInspectableInterfaceDefinition(iid, emptyList()))
        val value = TestComposableManagedType("tear-off")
        ComWrappersSupport.clearRegistriesForTests()
        val replacement = Any()
        val nextHost = WinRTInspectableComObject.inspectableBox(replacement)
        try {
            ComWrappersSupport.registerCcwFactory(TestComposableManagedType::class) {
                WinRTCcwDefinition(interfaceDefinitions = interfaces, defaultInterfaceId = iid)
            }
            WinRTInspectableComObject(interfaces, defaultInterfaceId = iid).use { target ->
                PlatformAbi.confinedScope().use { scope ->
                    val source = PlatformAbi.allocatePointerSlot(scope)
                    val table = PlatformAbi.allocatePointerArray(scope, 3)
                    PlatformAbi.writePointer(source, table)
                    val p = ComAbiValueKind.Pointer
                    var references = 1
                    var staleQueries = 0
                    var visibleDuringQuery = false
                    var visibleDuringRelease = false
                    ComAbiInteropBridge.createRawInt32Callback(listOf(p, p, p)) { args ->
                        val id = PlatformAbi.readGuid(args[1] as RawAddress)
                        if (references == 0) staleQueries++
                        if (id == iid) visibleDuringQuery = WinRTInspectableComObject.findManagedValue(source) === value
                        PlatformAbi.writePointer(args[2] as RawAddress, target.acquireReference(id))
                        KnownHResults.S_OK.value
                    }.use { query ->
                        ComAbiInteropBridge.createRawInt32Callback(listOf(p)) { ++references }.use { add ->
                            ComAbiInteropBridge.createRawInt32Callback(listOf(p)) {
                                visibleDuringRelease = WinRTInspectableComObject.findManagedValue(source) != null
                                if (--references == 0) nextHost.registerExternalPointerAlias(source)
                                references
                            }.use { release ->
                                PlatformAbi.writePointerAt(table, 0, query.pointer)
                                PlatformAbi.writePointerAt(table, 1, add.pointer)
                                PlatformAbi.writePointerAt(table, 2, release.pointer)
                                ComWrappersSupport.createComposableCCWForObject(value, null, iid) { _ ->
                                    WinRTComposableFactoryResult(PlatformAbi.nullComPtr, source.asRawComPtr())
                                }.use { composed ->
                                    value.composableReference = composed
                                    assertEquals(0, references)
                                    assertEquals(0, staleQueries)
                                    assertTrue(visibleDuringQuery)
                                    assertFalse(visibleDuringRelease)
                                    val address = composed.instance.pointer.asRawAddress()
                                    assertSame(value, ComWrappersSupport.findObject<TestComposableManagedType>(address))
                                }
                                // Closing the previous host must not erase a reentrant claimant of this address.
                                assertSame(replacement, WinRTInspectableComObject.findManagedValue(source))
                            }
                        }
                    }
                }
                assertEquals(1, target.currentReferenceCount())
            }
        } finally {
            nextHost.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun composable_factory_borrows_a_nonprimary_inspectable_and_balances_delegation() {
        val primary = Guid("454a2694-04fb-41b9-bf2b-561bcbe38731")
        val inspectable = Guid("f237dab9-e0fe-4b89-ac1c-5b40bee30543")
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(primary, emptyList(), WinRTComInterfaceBaseKind.IUnknown),
            WinRTInspectableInterfaceDefinition(inspectable, emptyList()),
        )
        ComWrappersSupport.clearRegistriesForTests()
        try {
            ComWrappersSupport.registerStaticCcwDefinition(TestComposableManagedType::class, WinRTCcwDefinition(interfaces, primary))
            WinRTInspectableComObject(interfaces, defaultInterfaceId = inspectable).use { inner ->
                var borrowed = RawAddress.Null
                val page = TestComposableManagedType("delegating")
                ComWrappersSupport.createComposableCCWForObject(page, primary, inspectable) { base ->
                    borrowed = base
                    assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(base))
                    val owned = inner.acquireReference(IID.IInspectable)
                    WinRTPlatformApi.addRefRaw(base)
                    WinRTComposableFactoryResult(owned.asRawComPtr(), base.asRawComPtr())
                }.use { reference ->
                    assertNotEquals(reference.outer.pointer.asRawAddress(), borrowed)
                    assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(borrowed))
                }
                assertNull(WinRTInspectableComObject.tryProbeReferenceCount(borrowed))
                assertEquals(1, inner.currentReferenceCount())
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun composable_ccw_resolves_requested_base_interface_from_inner_after_factory_returns() {
        ComWrappersSupport.clearRegistriesForTests()
        val overrideInterfaceId = Guid("31313131-3131-3131-3131-313131313131")
        val baseDefaultInterfaceId = Guid("32323232-3232-3232-3232-323232323232")
        ComWrappersSupport.registerCcwFactory(TestComposableManagedType::class) {
            WinRTCcwDefinition(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = overrideInterfaceId,
                        methods = emptyList(),
                    ),
                ),
                defaultInterfaceId = overrideInterfaceId,
                runtimeClassName = "test.ComposableDerived",
            )
        }
        val innerHost = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = baseDefaultInterfaceId,
                    methods = emptyList(),
                ),
            ),
            defaultInterfaceId = baseDefaultInterfaceId,
            runtimeClassName = "test.ComposableBase",
        )
        val managed = TestComposableManagedType("derived")

        ComWrappersSupport.createComposableCCWForObject(
            value = managed,
            outerInterfaceId = baseDefaultInterfaceId,
        ) { baseInterface, innerOut, instanceOut ->
            IInspectableReference(baseInterface.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true).use { base ->
                assertEquals("test.ComposableDerived", base.getRuntimeClassName())
            }
            PlatformAbi.writePointer(innerOut, innerHost.detachReference(IID.IInspectable))
            PlatformAbi.writePointer(instanceOut, innerHost.detachReference(baseDefaultInterfaceId))
            KnownHResults.S_OK.value
        }.use { composed ->
            managed.composableReference = composed
            assertEquals(overrideInterfaceId, composed.outer.interfaceId)
            assertSame(
                managed,
                ComWrappersSupport.findObject(
                    composed.outer.pointer.asRawAddress(),
                    TestComposableManagedType::class,
                ),
            )
            val outerPointer = composed.outer.pointer.asRawAddress()
            val initialOuterCount = WinRTInspectableComObject.tryProbeReferenceCount(outerPointer)
            val firstMarshaler = ComWrappersSupport.createCCWForObjectForMarshaling(
                managed,
                overrideInterfaceId,
            )
            assertEquals(outerPointer, firstMarshaler.abi)
            assertEquals(initialOuterCount?.plus(1u), WinRTInspectableComObject.tryProbeReferenceCount(outerPointer))
            firstMarshaler.close()
            assertEquals(initialOuterCount, WinRTInspectableComObject.tryProbeReferenceCount(outerPointer))

            val borrowedAbi = tryBorrowWinRTManagedProjectionAbi(
                managed,
                WinRTTypeHandle("test.IComposableOverride", overrideInterfaceId),
            )
            assertEquals(outerPointer, borrowedAbi)
            assertEquals(initialOuterCount, WinRTInspectableComObject.tryProbeReferenceCount(outerPointer))

            val secondMarshaler = ComWrappersSupport.createCCWForObjectForMarshaling(
                managed,
                overrideInterfaceId,
            )
            assertNotSame(firstMarshaler, secondMarshaler)
            secondMarshaler.close()
            assertEquals(initialOuterCount, WinRTInspectableComObject.tryProbeReferenceCount(outerPointer))

            ComWrappersSupport.createCCWForObject(managed, baseDefaultInterfaceId).use { marshaled ->
                assertTrue(marshaled.sameIdentity(composed.inner ?: error("Expected aggregated inner reference.")))
            }
        }
    }

    @Test
    fun composable_ccw_initializes_reference_tracker_for_non_aggregated_factory_instance() {
        ComWrappersSupport.clearRegistriesForTests()
        val primaryInspectableId = Guid("33333333-3333-3333-3333-333333333333")
        val defaultInterfaceId = Guid("34343434-3434-3434-3434-343434343434")
        ComWrappersSupport.registerCcwFactory(TestComposableManagedType::class) {
            WinRTCcwDefinition(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = defaultInterfaceId,
                        methods = emptyList(),
                    ),
                ),
                defaultInterfaceId = defaultInterfaceId,
                runtimeClassName = "test.ReferenceTrackedComposable",
            )
        }
        val managed = TestComposableManagedType("tracked")
        var managerHostWasSet = false
        val managerHost = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = IID.IReferenceTrackerManager,
                    baseKind = WinRTComInterfaceBaseKind.IUnknown,
                    methods = listOf(
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { KnownHResults.S_OK.value },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int32) { KnownHResults.S_OK.value },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { KnownHResults.S_OK.value },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
                            managerHostWasSet = true
                            KnownHResults.S_OK.value
                        },
                    ),
                ),
            ),
            defaultInterfaceId = IID.IReferenceTrackerManager,
        )
        val instanceHost = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = primaryInspectableId,
                    methods = emptyList(),
                ),
                WinRTInspectableInterfaceDefinition(
                    interfaceId = defaultInterfaceId,
                    methods = emptyList(),
                ),
            ),
            hiddenInterfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = IID.IReferenceTracker,
                    baseKind = WinRTComInterfaceBaseKind.IUnknown,
                    methods = listOf(
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { KnownHResults.S_OK.value },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { KnownHResults.S_OK.value },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { KnownHResults.S_OK.value },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { arguments ->
                            managerHost.createReference(IID.IReferenceTrackerManager).use { managerReference ->
                                PlatformAbi.writePointer(
                                    arguments.single() as RawAddress,
                                    managerReference.acquireOwnedPointer().asRawAddress(),
                                )
                            }
                            KnownHResults.S_OK.value
                        },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { KnownHResults.S_OK.value },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { KnownHResults.S_OK.value },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { KnownHResults.S_OK.value },
                    ),
                ),
            ),
            defaultInterfaceId = defaultInterfaceId,
            runtimeClassName = "test.ReferenceTrackedInstance",
        )
        var returnedInstancePointerKey: Long? = null

        try {
            ComWrappersSupport.createComposableCCWForObject(
                value = managed,
                outerInterfaceId = null,
                instanceInterfaceId = defaultInterfaceId,
            ) { _, innerOut, instanceOut ->
                PlatformAbi.writePointer(innerOut, PlatformAbi.nullPointer)
                val returnedInstancePointer = instanceHost.detachReference(IID.IInspectable)
                returnedInstancePointerKey = PlatformAbi.pointerKey(returnedInstancePointer)
                PlatformAbi.writePointer(instanceOut, returnedInstancePointer)
                KnownHResults.S_OK.value
            }.use { composed ->
                assertEquals(defaultInterfaceId, composed.instance.interfaceId)
                assertNotEquals(returnedInstancePointerKey, PlatformAbi.pointerKey(composed.instance.pointer.asRawAddress()))
                assertTrue(composed.instance.hasReferenceTracker)
                assertTrue(managerHostWasSet)
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
            instanceHost.close()
            managerHost.close()
        }
    }

    @Test
    fun ccw_augmentation_preserves_existing_hidden_interfaces_and_appends_reference_tracker_interfaces() {
        ComWrappersSupport.clearRegistriesForTests()
        val publicInterfaceId = Guid("67676767-6767-6767-6767-676767676767")
        val hiddenInterfaceId = Guid("68686868-6868-6868-6868-686868686868")
        ComWrappersSupport.registerCcwFactory(TestManagedType::class) {
            WinRTCcwDefinition(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = publicInterfaceId,
                        methods = emptyList(),
                    ),
                ),
                hiddenInterfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = hiddenInterfaceId,
                        methods = emptyList(),
                    ),
                ),
                defaultInterfaceId = publicInterfaceId,
                runtimeClassName = "test.ManagedType",
            )
        }

        ComWrappersSupport.createCCWForObject(TestManagedType("payload"), publicInterfaceId).use { ccw ->
            ccw.queryInterface(hiddenInterfaceId).getOrThrow().use { hidden ->
                assertTrue(hidden.sameIdentity(ccw))
            }
            ccw.queryInterface(IID.IReferenceTrackerTarget).getOrThrow().use { trackerTarget ->
                assertTrue(trackerTarget.sameIdentity(ccw))
            }
            ccw.queryInterface(IID.IReferenceTrackerExtension).getOrThrow().use { trackerExtension ->
                assertTrue(trackerExtension.sameIdentity(ccw))
            }
            val info = ComWrappersSupport.getInspectableInfo(ccw.pointer.asRawAddress())
            assertEquals(
                listOf(
                    publicInterfaceId,
                    IID.IStringable,
                    IID.ICustomPropertyProvider,
                    IID.IWeakReferenceSource,
                    IID.IMarshal,
                    IID.IAgileObject,
                    IID.IInspectable,
                    IID.IUnknown,
                ),
                info?.interfaceIds,
            )
        }
    }

    @Test
    fun ccw_augmentation_reuses_type_level_entries_while_tracker_state_remains_host_scoped() {
        val publicInterfaceId = Guid("68686868-6868-6868-6868-686868686869")
        val definition = WinRTCcwDefinition(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = publicInterfaceId,
                    methods = emptyList(),
                ),
            ),
            defaultInterfaceId = publicInterfaceId,
        )

        // CsWinRT caches PregenerateNativeTypeInformation per managed type; only host state stays per CCW.
        assertSame(definition, XamlSystemProjectionRuntimeHooks.augmentInspectableDefinition(definition))
        val first = InteropRuntimeHooks.augmentInspectableDefinition(definition)
        val second = InteropRuntimeHooks.augmentInspectableDefinition(definition)
        // CsWinRT 3 WindowsRuntimeComWrappers.ComputeVtables reuses each type's vtable,
        // including after a different type has displaced the single-entry hot cache.
        val interleaved = definition.copy(runtimeClassName = "test.Interleaved")
        InteropRuntimeHooks.augmentInspectableDefinition(interleaved)
        assertSame(first, InteropRuntimeHooks.augmentInspectableDefinition(definition))
        InteropRuntimeHooks.clearForTests()
        assertNotSame(first, InteropRuntimeHooks.augmentInspectableDefinition(definition))
        val firstById = (first.interfaceDefinitions + first.hiddenInterfaceDefinitions).associateBy { it.interfaceId }
        val secondById = (second.interfaceDefinitions + second.hiddenInterfaceDefinitions).associateBy { it.interfaceId }

        listOf(
            IID.IStringable,
            IID.IWeakReferenceSource,
            IID.IMarshal,
            IID.IAgileObject,
            IID.IInspectable,
            IID.IUnknown,
            IID.IReferenceTrackerExtension,
        ).forEach { interfaceId ->
            assertSame(firstById.getValue(interfaceId), secondById.getValue(interfaceId))
        }
        assertSame(
            firstById.getValue(IID.IReferenceTrackerTarget),
            secondById.getValue(IID.IReferenceTrackerTarget),
        )
    }

    @Test
    fun ccw_augmentation_does_not_root_an_unused_type_definition() {
        InteropRuntimeHooks.clearForTests()
        try {
            drainUntilCleared(augmentUnrootedTypeDefinition())
        } finally {
            InteropRuntimeHooks.clearForTests()
        }
    }

    private fun augmentUnrootedTypeDefinition(): PlatformManagedWeakReference<WinRTCcwDefinition> {
        // CsWinRT GetVtableInfo stores the result on WindowsRuntimeMarshallingInfo itself.
        // The metadata cache must not independently root its otherwise unused owner.
        val interfaceId = Guid("68686868-6868-6868-6868-686868686872")
        val definition = WinRTCcwDefinition(
            listOf(WinRTInspectableInterfaceDefinition(interfaceId, methods = emptyList())),
            defaultInterfaceId = interfaceId,
        )
        InteropRuntimeHooks.augmentInspectableDefinition(definition)
        return PlatformManagedWeakReference(definition)
    }

    @Test
    fun ccw_augmentation_does_not_retain_instance_query_interface_fallback() {
        InteropRuntimeHooks.clearForTests()
        try {
            drainUntilCleared(augmentInstanceBoundDefinition(useQueryInterfaceFallback = true))
        } finally {
            InteropRuntimeHooks.clearForTests()
        }
    }

    @Test
    fun ccw_augmentation_does_not_retain_instance_method_handler() {
        InteropRuntimeHooks.clearForTests()
        try {
            drainUntilCleared(augmentInstanceBoundDefinition(useQueryInterfaceFallback = false))
        } finally {
            InteropRuntimeHooks.clearForTests()
        }
    }

    private fun augmentInstanceBoundDefinition(
        useQueryInterfaceFallback: Boolean,
    ): PlatformManagedWeakReference<TestManagedType> {
        // CsWinRT 3 WindowsRuntimeComWrappers.ComputeVtables caches type metadata.
        // Neither the weak map nor the last-entry cache may root an instance callback.
        val value = TestManagedType("instance-bound")
        val interfaceId = Guid("68686868-6868-6868-6868-686868686871")
        val method = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { _: List<Any?> ->
            assertEquals("instance-bound", value.name)
            KnownHResults.S_OK.value
        }
        val definition = WinRTCcwDefinition(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId,
                    methods = if (useQueryInterfaceFallback) emptyList() else listOf(method),
                ),
            ),
            defaultInterfaceId = interfaceId,
            queryInterfaceFallback = if (useQueryInterfaceFallback) {
                { _, _ ->
                    assertEquals("instance-bound", value.name)
                    null
                }
            } else {
                null
            },
        )
        InteropRuntimeHooks.augmentInspectableDefinition(definition)
        return PlatformManagedWeakReference(value)
    }

    @Test
    fun ccw_augmentation_hot_cache_rechecks_authored_provider_and_feature_switches() {
        // CsWinRT's PregenerateNativeTypeInformation owns cached interface entries; authored
        // ICustomPropertyProvider and feature-switch selection must still precede a hot-cache hit.
        val publicInterfaceId = Guid("68686868-6868-6868-6868-686868686870")
        val interfaces = mutableListOf(
            WinRTInspectableInterfaceDefinition(publicInterfaceId, methods = emptyList()),
        )
        val definition = WinRTCcwDefinition(interfaces, defaultInterfaceId = publicInterfaceId)
        // Boxed values have a private, fixed interface set; the feature switches remain live.
        val fixed = definition.copy(interfaceDefinitions = interfaces.toList())
        val authoredProvider = WinRTInspectableInterfaceDefinition(
            IID.ICustomPropertyProvider,
            methods = emptyList(),
        )
        val mappingsKey = FeatureSwitches.EnableDefaultCustomTypeMappingsPropertyName
        val providerKey = FeatureSwitches.EnableICustomPropertyProviderSupportPropertyName
        InteropRuntimeHooks.clearForTests()
        FeatureSwitches.overrideForTests(mappingsKey, true)
        FeatureSwitches.overrideForTests(providerKey, true)
        try {
            val initial = InteropRuntimeHooks.augmentInspectableDefinition(definition)
            val defaultProvider = initial.interfaceDefinitions.single { it.interfaceId == IID.ICustomPropertyProvider }
            val fixedInitial = InteropRuntimeHooks.augmentFixedInterfaceDefinition(fixed)
            assertSame(defaultProvider, fixedInitial.interfaceDefinitions.single { it.interfaceId == IID.ICustomPropertyProvider })
            assertSame(fixedInitial, InteropRuntimeHooks.augmentFixedInterfaceDefinition(fixed))
            assertSame(initial, InteropRuntimeHooks.augmentInspectableDefinition(definition))

            interfaces += authoredProvider
            val withAuthoredProvider = InteropRuntimeHooks.augmentInspectableDefinition(definition)
            assertNotSame(initial, withAuthoredProvider)
            assertSame(
                authoredProvider,
                withAuthoredProvider.interfaceDefinitions.single { it.interfaceId == IID.ICustomPropertyProvider },
            )
            assertSame(withAuthoredProvider, InteropRuntimeHooks.augmentInspectableDefinition(definition))

            interfaces.remove(authoredProvider)
            val afterRemoval = InteropRuntimeHooks.augmentInspectableDefinition(definition)
            assertSame(
                defaultProvider,
                afterRemoval.interfaceDefinitions.single { it.interfaceId == IID.ICustomPropertyProvider },
            )
            assertSame(afterRemoval, InteropRuntimeHooks.augmentInspectableDefinition(definition))

            FeatureSwitches.overrideForTests(providerKey, false)
            val providerDisabled = InteropRuntimeHooks.augmentInspectableDefinition(definition)
            assertFalse(InteropRuntimeHooks.augmentFixedInterfaceDefinition(fixed).interfaceDefinitions.any { it.interfaceId == IID.ICustomPropertyProvider })
            assertFalse(providerDisabled.interfaceDefinitions.any { it.interfaceId == IID.ICustomPropertyProvider })
            assertSame(providerDisabled, InteropRuntimeHooks.augmentInspectableDefinition(definition))

            FeatureSwitches.overrideForTests(providerKey, true)
            FeatureSwitches.overrideForTests(mappingsKey, false)
            val mappingsDisabled = InteropRuntimeHooks.augmentInspectableDefinition(definition)
            assertFalse(mappingsDisabled.interfaceDefinitions.any { it.interfaceId == IID.ICustomPropertyProvider })
            assertSame(mappingsDisabled, InteropRuntimeHooks.augmentInspectableDefinition(definition))

            FeatureSwitches.overrideForTests(mappingsKey, true)
            val restored = InteropRuntimeHooks.augmentInspectableDefinition(definition)
            assertSame(defaultProvider, InteropRuntimeHooks.augmentFixedInterfaceDefinition(fixed).interfaceDefinitions.single { it.interfaceId == IID.ICustomPropertyProvider })
            assertSame(
                defaultProvider,
                restored.interfaceDefinitions.single { it.interfaceId == IID.ICustomPropertyProvider },
            )
            assertSame(restored, InteropRuntimeHooks.augmentInspectableDefinition(definition))
        } finally {
            FeatureSwitches.overrideForTests(mappingsKey, null)
            FeatureSwitches.overrideForTests(providerKey, null)
            InteropRuntimeHooks.clearForTests()
        }
    }

    @Test
    fun ccw_augmentation_preserves_authored_marshal_interface_order() {
        ComWrappersSupport.clearRegistriesForTests()
        val publicInterfaceId = Guid("69696969-6969-6969-6969-696969696969")
        ComWrappersSupport.registerCcwFactory(TestManagedType::class) {
            WinRTCcwDefinition(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = publicInterfaceId,
                        methods = emptyList(),
                    ),
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = IID.IMarshal,
                        baseKind = WinRTComInterfaceBaseKind.IUnknown,
                        methods = emptyList(),
                    ),
                ),
                defaultInterfaceId = publicInterfaceId,
                runtimeClassName = "test.ManagedType",
            )
        }

        ComWrappersSupport.createCCWForObject(TestManagedType("payload"), publicInterfaceId).use { ccw ->
            ccw.queryInterface(IID.IMarshal).getOrThrow().use { marshal ->
                assertTrue(marshal.sameIdentity(ccw))
            }
            val info = ComWrappersSupport.getInspectableInfo(ccw.pointer.asRawAddress())
            assertEquals(
                listOf(
                    publicInterfaceId,
                    IID.IMarshal,
                    IID.IStringable,
                    IID.ICustomPropertyProvider,
                    IID.IWeakReferenceSource,
                    IID.IAgileObject,
                    IID.IInspectable,
                    IID.IUnknown,
                ),
                info?.interfaceIds,
            )
        }
    }

    @Test
    fun cast_extension_rehydrates_registered_typed_wrapper() {
        ComWrappersSupport.clearRegistriesForTests()
        val sourceInterfaceType = WinRTTypeHandle("test.ISource", Guid("55555555-5555-5555-5555-555555555551"))
        val targetInterfaceType = WinRTTypeHandle("test.ITarget", Guid("55555555-5555-5555-5555-555555555552"))
        ComWrappersSupport.registerTypedRcwFactory(sourceInterfaceType) { inspectable ->
            TestSourceWrapper(sourceInterfaceType, inspectable)
        }
        ComWrappersSupport.registerTypedRcwFactory(targetInterfaceType) { inspectable ->
            TestTargetWrapper(targetInterfaceType, inspectable)
        }
        WinRTTypeRegistry.register<TestProjectedInterface>(
            projectedTypeName = sourceInterfaceType.projectedTypeName,
            iid = sourceInterfaceType.interfaceId,
            isWindowsRuntimeType = true,
        )
        WinRTTypeRegistry.register<TargetProjectedInterface>(
            projectedTypeName = targetInterfaceType.projectedTypeName,
            iid = targetInterfaceType.interfaceId,
            isWindowsRuntimeType = true,
        )

        val projected = ProjectedInspectableObject(
            pointer = WinRTInspectableComObject(
                interfaceDefinitions = listOf(sourceInterfaceType, targetInterfaceType).map {
                    WinRTInspectableInterfaceDefinition(interfaceId = it.interfaceId, methods = emptyList())
                },
                defaultInterfaceId = sourceInterfaceType.interfaceId,
                runtimeClassName = "test.RuntimeClass",
            )
                .detachReference(IID.IInspectable)
        )

        val source = projected.asWinRT<TestProjectedInterface>() as TestSourceWrapper
        val interfaceTypedSource: TestProjectedInterface = source
        val target = interfaceTypedSource.asWinRT<TargetProjectedInterface>() as TestTargetWrapper
        assertEquals(sourceInterfaceType, source.primaryTypeHandle)
        assertEquals(targetInterfaceType, target.primaryTypeHandle)
        target.nativeObject.close()
        source.nativeObject.close()
        projected.nativeObject.close()
    }

    @Test
    fun cast_extension_rejects_unsupported_iid_before_invoking_a_registered_factory() {
        // Runtime2 WindowsRuntimeObjectReference.As must perform QI even when a
        // runtime-class factory could manufacture a Kotlin wrapper for any pointer.
        ComWrappersSupport.clearRegistriesForTests()
        val type = WinRTTypeHandle("test.ITarget", Guid("55555555-5555-5555-5555-555555555552"))
        WinRTTypeRegistry.register<TargetProjectedInterface>(
            projectedTypeName = type.projectedTypeName, iid = type.interfaceId, isWindowsRuntimeType = true,
        )
        var factories = 0
        ComWrappersSupport.registerTypedRcwFactory(type) { factories++; TestTargetWrapper(type, it) }
        val projected = ProjectedInspectableObject(
            pointer = WinRTInspectableComObject.inspectableBox("payload", "test.RuntimeClass")
                .detachReference(IID.IInspectable),
        )
        try {
            assertTrue(runCatching { projected.asWinRT<TargetProjectedInterface>() }.isFailure)
            assertTrue(runCatching { projected.winrtAs(type) }.isFailure)
            assertEquals(0, factories)
            assertTrue(projected.nativeObject.queryInterface(IID.IInspectable).getOrThrow().use { true })
        } finally { projected.nativeObject.close() }
    }

    @Test
    fun cast_extension_returns_existing_projected_kotlin_subclass() {
        val projected = TestDerivedRuntimeClassWrapper(
            pointer = WinRTInspectableComObject.inspectableBox("payload", "test.DerivedRuntimeClass")
                .detachReference(IID.IInspectable),
        )

        val cast = projected.asWinRT<TestBaseRuntimeClassWrapper>()

        assertSame(projected, cast)
        projected.nativeObject.close()
    }

    @Test
    fun cast_extension_rehydrates_a_cached_iid_compatible_but_kotlin_incompatible_wrapper() {
        // CsWinRT CastExtensions.As<T> -> ObjectReference.AsInterface<T> creates
        // a castable view; native IID compatibility alone cannot implement a Kotlin interface.
        ComWrappersSupport.clearRegistriesForTests()
        val type = WinRTTypeHandle("test.ITarget", IID.IInspectable)
        WinRTTypeRegistry.register<TargetProjectedInterface>(
            projectedTypeName = type.projectedTypeName, iid = type.interfaceId, isWindowsRuntimeType = true,
        )
        ComWrappersSupport.registerRuntimeClassFactory("test.RuntimeClass") { TestTypedWrapper(type, it) }
        ComWrappersSupport.registerTypedRcwFactory(type) { TestTargetWrapper(type, it) }
        val pointer = WinRTInspectableComObject.inspectableBox("payload", "test.RuntimeClass")
            .detachReference(IID.IInspectable)
        val cached = ComWrappersSupport.createRcwForComObject(pointer) as TestTypedWrapper
        try {
            assertTrue(cached.isInterfaceImplemented(type))
            val target = cached.asWinRT<TargetProjectedInterface>() as TestTargetWrapper
            try {
                assertTrue(target.nativeObject.sameIdentity(cached.nativeObject))
                assertSame(cached, ComWrappersSupport.createRcwForComObject(pointer))
                assertSame(target, target.asWinRT<TargetProjectedInterface>())
            } finally {
                target.nativeObject.close()
            }
        } finally {
            cached.nativeObject.close()
            WinRTPlatformApi.releaseRaw(pointer)
        }
    }

    @Test
    fun generic_cast_rejects_targets_without_registered_winrt_interface_iid() {
        ComWrappersSupport.clearRegistriesForTests()
        val projected = ProjectedInspectableObject(
            pointer = WinRTInspectableComObject.inspectableBox("payload", "test.RuntimeClass")
                .detachReference(IID.IInspectable)
        )

        val error = assertFailsWith<IllegalArgumentException> {
            projected.asWinRT<UnregisteredProjectedInterface>()
        }

        assertTrue(error.message.orEmpty().contains("not a registered WinRT interface type"))
        projected.nativeObject.close()
    }

    private data class TestManagedType(val name: String)

    private data class DetachedManagedValue(
        val value: PlatformManagedWeakReference<TestManagedType>,
        val pointer: RawAddress,
        val interfaceId: Guid,
    )

    private fun createDetachedManagedValue(): DetachedManagedValue {
        val interfaceId = Guid("45454545-4545-4545-4545-454545454545")
        registerWeakCachedTestManagedType(interfaceId)
        val value = TestManagedType("native-owned")
        val weakValue = PlatformManagedWeakReference(value)
        return DetachedManagedValue(
            value = weakValue,
            pointer = ComWrappersSupport.detachCCWForObject(value, interfaceId),
            interfaceId = interfaceId,
        )
    }

    private fun cacheManagedValueWithoutExternalReference(): PlatformManagedWeakReference<TestManagedType> {
        val interfaceId = Guid("45454545-4545-4545-4545-454545454546")
        registerWeakCachedTestManagedType(interfaceId)
        val value = TestManagedType("cache-only")
        val weakValue = PlatformManagedWeakReference(value)
        ComWrappersSupport.createCCWForObject(value, interfaceId).close()
        return weakValue
    }

    private fun cacheCompilerProjectedManagedValueWithoutExternalReference():
        PlatformManagedWeakReference<CompilerProjectedManagedType> {
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("4D4D4D4D-4D4D-4D4D-4D4D-4D4D4D4D4D4D")
        ComWrappersSupport.registerCcwFactory(CompilerProjectedManagedType::class) {
            WinRTCcwDefinition(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(interfaceId, methods = emptyList()),
                ),
                defaultInterfaceId = interfaceId,
            )
        }
        val value = CompilerProjectedManagedType("compiler-owned-cache-only")
        val valueAsAny: Any = value
        check(valueAsAny is WinRTManagedProjectionStateOwner)
        val weakValue = PlatformManagedWeakReference(value)
        ComWrappersSupport.createCCWForObject(value, interfaceId).close()
        return weakValue
    }

    private fun failProjectionMarshalingWithMissingInterface(): PlatformManagedWeakReference<TestManagedType> {
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("4A4A4A4A-4A4A-4A4A-4A4A-4A4A4A4A4A4A")
        val missingInterfaceId = Guid("4B4B4B4B-4B4B-4B4B-4B4B-4B4B4B4B4B4B")
        registerWeakCachedTestManagedType(interfaceId)
        val value = TestManagedType("failed-marshaling")
        val weakValue = PlatformManagedWeakReference(value)

        assertFailsWith<WinRTUnsupportedOperationException> {
            winRTProjectionMarshaler(
                value,
                WinRTTypeHandle("test.IMissingManagedMarshaling", missingInterfaceId),
            )
        }
        ComWrappersSupport.clearRegistriesForTests()
        return weakValue
    }

    private fun registerWeakCachedTestManagedType(interfaceId: Guid) {
        ComWrappersSupport.registerCcwFactory(TestManagedType::class) {
            WinRTCcwDefinition(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = interfaceId,
                        methods = listOf(
                            WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { _, _ ->
                                KnownHResults.S_OK.value
                            },
                        ),
                    ),
                ),
                defaultInterfaceId = interfaceId,
            )
        }
    }

    @Test
    fun ccw_resolution_returns_the_new_generation_if_registration_changes_during_a_miss() {
        val cache = MetadataResolutionCache<String, String>()
        var attempts = 0
        val resolved = cache.getOrResolveCurrent("class") {
            assertEquals(1, ++attempts)
            cache.invalidate()
            cache.getOrResolve("class") { "current" }
            "retired"
        }
        assertEquals("current", resolved)
        assertEquals("current", cache.getOrResolve("class") { error("Lost new registration") })
    }

    @Test
    fun ccw_factory_resolution_is_cached_by_concrete_type_and_invalidated_by_late_registration() {
        ComWrappersSupport.clearRegistriesForTests()
        val firstInterfaceId = Guid("46464646-4646-4646-4646-464646464646")
        val secondInterfaceId = Guid("47474747-4747-4747-4747-474747474747")
        val firstFactory: (Any) -> WinRTCcwDefinition = {
            WinRTCcwDefinition(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(firstInterfaceId, methods = emptyList()),
                ),
                defaultInterfaceId = firstInterfaceId,
            )
        }
        val secondFactory: (Any) -> WinRTCcwDefinition = {
            WinRTCcwDefinition(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(secondInterfaceId, methods = emptyList()),
                ),
                defaultInterfaceId = secondInterfaceId,
            )
        }
        val value = MultiInterfaceManagedType()

        try {
            assertTrue(ComWrappersSupport.registerCcwFactory(FirstManagedInterface::class, firstFactory))
            val firstResolution = CcwFactoryRegistry.findFactories(value)
            assertEquals(1, firstResolution.size)
            assertSame(firstFactory, firstResolution.single())
            assertSame(firstResolution, CcwFactoryRegistry.findFactories(value))

            assertTrue(ComWrappersSupport.registerCcwFactory(SecondManagedInterface::class, secondFactory))
            val secondResolution = CcwFactoryRegistry.findFactories(value)
            assertNotSame(firstResolution, secondResolution)
            assertEquals(2, secondResolution.size)
            assertTrue(secondResolution.any { factory -> factory === firstFactory })
            assertTrue(secondResolution.any { factory -> factory === secondFactory })
            assertSame(secondResolution, CcwFactoryRegistry.findFactories(value))
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun synthetic_closable_returns_the_targets_hresult_across_the_abi() {
        if (!PlatformRuntime.isWindows) return
        val source = AutoCloseable { throw WinRTAccessDeniedException("denied", KnownHResults.E_ACCESSDENIED) }
        ComWrappersSupport.createCCWForObject(source, IID.IDisposable).use { reference ->
            val hr = reference.comPtr.withCallPointer { ComVtableInvoker.invoke(it, slot = 6) }
            assertEquals(KnownHResults.E_ACCESSDENIED.value, hr)
        }
    }

    @Test
    fun synthetic_closable_is_rooted_by_an_external_reference_and_released_after_its_last_call() {
        if (!PlatformRuntime.isWindows) return
        class Source : AutoCloseable {
            var closed = false
            override fun close() { closed = true }
        }
        fun expose(): Pair<PlatformManagedWeakReference<Source>, ComObjectReference> {
            val source = Source()
            return PlatformManagedWeakReference(source) to ComWrappersSupport.createCCWForObject(source, IID.IDisposable)
        }
        fun closeThroughAbi(reference: ComObjectReference, target: PlatformManagedWeakReference<Source>) {
            PlatformFinalization.drain()
            val hr = reference.comPtr.withCallPointer { ComVtableInvoker.invoke(it, slot = 6) }
            assertEquals(KnownHResults.S_OK.value, hr)
            assertTrue(requireNotNull(target.get()).closed)
        }
        val (weak, reference) = expose()
        reference.use { closeThroughAbi(it, weak) }
        drainUntilCleared(weak)
    }

    @Test
    fun unregistered_plain_values_share_interface_metadata_and_keep_distinct_com_identities() {
        // C++/WinRT implements shares one interface list per type and one identity per object.
        class Plain
        val first = Plain()
        val second = Plain()
        val resolution = CcwFactoryRegistry.findRegistration(first)
        val layout = resolution.defaultInspectableDefinition(first)
        assertSame(layout, resolution.defaultInspectableDefinition(second))
        assertEquals(IID.IInspectable, layout.defaultInterfaceId)
        ComWrappersSupport.createCCWForObject(first, IID.IInspectable).use { left ->
            ComWrappersSupport.createCCWForObject(second, IID.IInspectable).use { right ->
                assertFalse(left.sameIdentity(right))
                assertSame(first, ComWrappersSupport.findObject(left.pointer.asRawAddress(), Plain::class))
                assertSame(second, ComWrappersSupport.findObject(right.pointer.asRawAddress(), Plain::class))
                left.queryInterface(IID.IStringable).getOrThrow().use { view ->
                    assertTrue(view.sameIdentity(left))
                }
            }
        }
    }

    @Test
    fun unregistered_interface_layout_is_shared_across_values_and_keeps_boxing_value_specific() {
        class Source : Iterable<Int>, AutoCloseable {
            override fun iterator() = emptyList<Int>().iterator()
            override fun close() = Unit
        }
        val source = Source()
        val resolution = CcwFactoryRegistry.findRegistration(source)
        val layout = requireNotNull(createSyntheticInspectableCcwDefinition(source, registration = resolution))
        val other = Source()
        assertSame(resolution, CcwFactoryRegistry.findRegistration(other))
        assertSame(layout, createSyntheticInspectableCcwDefinition(other, registration = resolution))
        assertEquals(listOf(WinRTBindableInterfaceIds.IBindableIterable, IID.IDisposable),
            layout.interfaceDefinitions.map { it.interfaceId })

        val empty = emptyArray<Any?>()
        val arrayResolution = CcwFactoryRegistry.findRegistration(empty)
        val integers = createSyntheticInspectableCcwDefinition(empty, Int::class, arrayResolution)
        val strings = createSyntheticInspectableCcwDefinition(empty, String::class, arrayResolution)
        assertNotEquals(requireNotNull(integers).runtimeClassName, requireNotNull(strings).runtimeClassName)
    }

    @Test
    fun registered_closable_instances_share_the_interface_layout_and_close_their_own_target() {
        if (!PlatformRuntime.isWindows) return
        class Source : Iterable<Int>, AutoCloseable {
            var calls = 0
            override fun iterator(): Iterator<Int> = emptyList<Int>().iterator()
            override fun close() { calls++ }
        }
        val iid = Guid("688CB473-C07A-46A7-B5C7-39C35E600429")
        ComWrappersSupport.clearRegistriesForTests()
        try {
            FeatureSwitches.overrideForTests(FeatureSwitches.EnableDefaultCustomTypeMappingsPropertyName, true)
            FeatureSwitches.overrideForTests(FeatureSwitches.EnableICustomPropertyProviderSupportPropertyName, false)
            val declared = WinRTCcwDefinition(
                listOf(WinRTInspectableInterfaceDefinition(iid, methods = emptyList())), iid, "Test.Source",
            )
            assertTrue(ComWrappersSupport.registerStaticCcwDefinition(Source::class, declared))
            val first = Source()
            val second = Source()
            val layout = requireNotNull(CcwFactoryRegistry.findRegistration(first).augmentedStaticDefinition)
            assertSame(layout, CcwFactoryRegistry.findRegistration(second).augmentedStaticDefinition)
            assertEquals("Test.Source", layout.runtimeClassName)
            assertEquals(iid, layout.defaultInterfaceId)
            assertTrue(layout.interfaceDefinitions.any { it.interfaceId == WinRTBindableInterfaceIds.IBindableIterable })
            assertTrue(layout.interfaceDefinitions.none { it.interfaceId == IID.ICustomPropertyProvider })
            FeatureSwitches.overrideForTests(FeatureSwitches.EnableICustomPropertyProviderSupportPropertyName, true)
            val enabled = requireNotNull(CcwFactoryRegistry.findRegistration(second).augmentedStaticDefinition)
            assertTrue(enabled.interfaceDefinitions.any { it.interfaceId == IID.ICustomPropertyProvider })
            for (source in listOf(second, first, second)) {
                ComWrappersSupport.createCCWForObject(source, IID.IDisposable).use { reference ->
                    val hr = reference.comPtr.withCallPointer { ComVtableInvoker.invoke(it, slot = 6) }
                    assertEquals(KnownHResults.S_OK.value, hr)
                }
            }
            assertEquals(1, first.calls)
            assertEquals(2, second.calls)
        } finally {
            FeatureSwitches.overrideForTests(FeatureSwitches.EnableICustomPropertyProviderSupportPropertyName, null)
            FeatureSwitches.overrideForTests(FeatureSwitches.EnableDefaultCustomTypeMappingsPropertyName, null)
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun static_ccw_definition_resolution_precomputes_augmentation_and_invalidates_late_entries() {
        ComWrappersSupport.clearRegistriesForTests()
        val firstInterfaceId = Guid("48484848-4848-4848-4848-484848484848")
        val secondInterfaceId = Guid("49494949-4949-4949-4949-494949494949")
        val firstDefinition = WinRTCcwDefinition(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(firstInterfaceId, methods = emptyList()),
            ),
            defaultInterfaceId = firstInterfaceId,
        )
        val secondDefinition = WinRTCcwDefinition(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(secondInterfaceId, methods = emptyList()),
            ),
            defaultInterfaceId = secondInterfaceId,
        )
        val value = MultiInterfaceManagedType()

        try {
            assertTrue(
                ComWrappersSupport.registerStaticCcwDefinition(
                    FirstManagedInterface::class,
                    firstDefinition,
                ),
            )
            val firstResolution = CcwFactoryRegistry.findStaticDefinitions(value)
            assertEquals(1, firstResolution.size)
            assertSame(firstDefinition, firstResolution.single())
            assertSame(firstResolution, CcwFactoryRegistry.findStaticDefinitions(value))
            val firstAugmented = requireNotNull(CcwFactoryRegistry.findRegistration(value).augmentedStaticDefinition)
            assertSame(firstAugmented, CcwFactoryRegistry.findRegistration(value).augmentedStaticDefinition)
            assertTrue(firstAugmented.interfaceDefinitions.any { it.interfaceId == firstInterfaceId })
            assertTrue(firstAugmented.interfaceDefinitions.any { it.interfaceId == IID.IStringable })

            assertTrue(
                ComWrappersSupport.registerStaticCcwDefinition(
                    SecondManagedInterface::class,
                    secondDefinition,
                ),
            )
            val secondResolution = CcwFactoryRegistry.findStaticDefinitions(value)
            assertNotSame(firstResolution, secondResolution)
            assertEquals(2, secondResolution.size)
            assertTrue(secondResolution.any { definition -> definition === firstDefinition })
            assertTrue(secondResolution.any { definition -> definition === secondDefinition })
            assertSame(secondResolution, CcwFactoryRegistry.findStaticDefinitions(value))
            val secondAugmented = requireNotNull(CcwFactoryRegistry.findRegistration(value).augmentedStaticDefinition)
            assertNotSame(firstAugmented, secondAugmented)
            assertSame(secondAugmented, CcwFactoryRegistry.findRegistration(value).augmentedStaticDefinition)
            assertTrue(secondAugmented.interfaceDefinitions.any { it.interfaceId == firstInterfaceId })
            assertTrue(secondAugmented.interfaceDefinitions.any { it.interfaceId == secondInterfaceId })

            ComWrappersSupport.createCCWForObject(value, firstInterfaceId).use { first ->
                first.queryInterface(secondInterfaceId).getOrThrow().use { second ->
                    assertTrue(first.sameIdentity(second))
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun custom_query_interface_results_are_not_cached_as_host_owned_entries() {
        val primaryInterfaceId = Guid("35353535-3535-3535-3535-353535353535")
        val fallbackInterfaceId = Guid("36363636-3636-3636-3636-363636363636")
        var fallbackCalls = 0
        lateinit var host: WinRTInspectableComObject
        host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = primaryInterfaceId,
                    methods = emptyList(),
                ),
            ),
            defaultInterfaceId = primaryInterfaceId,
            queryInterfaceFallback = { requestedInterfaceId ->
                if (requestedInterfaceId != fallbackInterfaceId) {
                    null
                } else {
                    fallbackCalls += 1
                    host.acquireReference(primaryInterfaceId)
                }
            },
        )

        try {
            host.createPrimaryReference().use { primary ->
                repeat(2) {
                    primary.queryInterface(fallbackInterfaceId).getOrThrow().use { fallback ->
                        assertTrue(fallback.sameIdentity(primary))
                    }
                }
            }
            assertEquals(2, fallbackCalls)
        } finally {
            host.close()
        }
    }

    @Test
    fun host_created_local_references_share_the_canonical_managed_release_identity() {
        val primaryInterfaceId = Guid("34343434-3434-3434-3434-343434343434")
        val secondaryInterfaceId = Guid("34343434-3434-3434-3434-343434343435")
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(primaryInterfaceId, methods = emptyList()),
                WinRTInspectableInterfaceDefinition(secondaryInterfaceId, methods = emptyList()),
            ),
            defaultInterfaceId = primaryInterfaceId,
        ).use { host ->
            host.createReference(primaryInterfaceId).use { primary ->
                host.createReference(secondaryInterfaceId).use { secondary ->
                    assertFalse(PlatformAbi.isNull(primary.comPtr.support.managedCcwReleaseIdentity))
                    assertEquals(
                        primary.comPtr.support.managedCcwReleaseIdentity,
                        secondary.comPtr.support.managedCcwReleaseIdentity,
                    )
                }
            }
        }
    }

    @Test
    fun query_interface_forwarding_uses_the_forward_target_reference_policy() {
        val outerInterfaceId = Guid("37373737-3737-3737-3737-373737373737")
        val innerInterfaceId = Guid("38383838-3838-3838-3838-383838383838")
        val innerHost = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(innerInterfaceId, methods = emptyList()),
            ),
            defaultInterfaceId = innerInterfaceId,
        )
        val innerReference = innerHost.createPrimaryReference()
        val innerPointer = innerReference.pointer.asRawAddress()
        val outerDefinition = WinRTCcwDefinition(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(outerInterfaceId, methods = emptyList()),
            ),
            defaultInterfaceId = outerInterfaceId,
        )
        // Updating the instance's forwarding target must also work with shared type entries.
        val outerHost = WinRTInspectableComObject(
            interfaceDefinitions = outerDefinition.interfaceDefinitions,
            defaultInterfaceId = outerInterfaceId,
            shapeCacheKey = outerDefinition,
        )
        // Observe reuse after the first host was initialized inline. Publishing a new
        // forwarding target below must safely switch that host to shared entries too.
        WinRTInspectableComObject(
            interfaceDefinitions = outerDefinition.interfaceDefinitions,
            defaultInterfaceId = outerInterfaceId,
            shapeCacheKey = outerDefinition,
        ).close()

        try {
            // On a plain ComputeVtables host a miss must clear even a non-null caller slot.
            // Publishing the composable inner below must then make that same IID succeed.
            outerHost.createPrimaryReference().use { outer ->
                PlatformAbi.confinedScope().use { scope ->
                    val iid = PlatformAbi.allocateBytes(scope, Guid.BYTE_SIZE.toLong(), 8L)
                    PlatformAbi.writeGuid(iid, innerInterfaceId)
                    val out = PlatformAbi.allocatePointerSlot(scope)
                    val ptr = outer.pointer.asRawAddress()
                    PlatformAbi.writePointer(out, ptr)
                    val count = WinRTInspectableComObject.tryProbeReferenceCount(ptr)
                    assertEquals(KnownHResults.E_NOINTERFACE.value, ComVtableInvoker.invokeArgs(outer.pointer, 0, iid, out))
                    assertTrue(PlatformAbi.isNull(PlatformAbi.readPointer(out)))
                    assertEquals(count, WinRTInspectableComObject.tryProbeReferenceCount(ptr))
                }
            }
            outerHost.setQueryInterfaceForwardTarget(innerReference)
            outerHost.createPrimaryReference().use { outerReference ->
                val outerPointer = outerReference.pointer.asRawAddress()
                assertFalse(PlatformAbi.isNull(outerReference.comPtr.support.managedCcwReleaseIdentity))
                assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(outerPointer))
                assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(innerPointer))

                repeat(2) {
                    outerReference.queryInterface(innerInterfaceId).getOrThrow().use { forwarded ->
                        assertEquals(innerPointer, forwarded.pointer.asRawAddress())
                        assertTrue(PlatformAbi.isNull(forwarded.comPtr.support.managedCcwReleaseIdentity))
                    }
                    assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(outerPointer))
                    assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(innerPointer))
                }
            }
            outerHost.createReference(innerInterfaceId).use { forwarded ->
                assertEquals(innerPointer, forwarded.pointer.asRawAddress())
                assertTrue(PlatformAbi.isNull(forwarded.comPtr.support.managedCcwReleaseIdentity))
            }
            // CsWinRT WindowsRuntimeObject's custom QI follows its current inner
            // reference. Optional host storage must preserve replacement and reset.
            outerHost.setQueryInterfaceForwardTarget(null)
            val missing = assertFailsWith<WinRTRuntimeException> {
                outerHost.createReference(innerInterfaceId)
            }
            assertEquals(KnownHResults.E_NOINTERFACE, missing.hResult)
            outerHost.setQueryInterfaceForwardTarget(innerReference, weak = true)
            outerHost.createReference(innerInterfaceId).use { forwarded ->
                assertEquals(innerPointer, forwarded.pointer.asRawAddress())
            }
        } finally {
            outerHost.close()
            innerReference.close()
            innerHost.close()
        }
    }

    @Test
    fun query_interface_forwarding_preserves_non_nointerface_failures() {
        val outerInterfaceId = Guid("39393939-3939-3939-3939-393939393939")
        val innerInterfaceId = Guid("3A3A3A3A-3A3A-3A3A-3A3A-3A3A3A3A3A3A")
        val missingInterfaceId = Guid("3B3B3B3B-3B3B-3B3B-3B3B-3B3B3B3B3B3B")
        val innerHost = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(innerInterfaceId, methods = emptyList()),
            ),
            defaultInterfaceId = innerInterfaceId,
            queryInterfaceFallback = {
                throw WinRTIllegalStateException("Synthetic inner QI failure.", KnownHResults.E_FAIL)
            },
        )
        val innerReference = innerHost.createPrimaryReference()
        val outerHost = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(outerInterfaceId, methods = emptyList()),
            ),
            defaultInterfaceId = outerInterfaceId,
            initialQueryInterfaceForwardTarget = innerReference,
        )

        try {
            val failure = assertFailsWith<WinRTRuntimeException> {
                outerHost.createReference(missingInterfaceId)
            }
            assertEquals(KnownHResults.E_FAIL, failure.hResult)
        } finally {
            outerHost.close()
            innerReference.close()
            innerHost.close()
        }
    }

    private fun <T : Any> drainUntilCleared(reference: PlatformManagedWeakReference<T>) {
        repeat(10) {
            PlatformFinalization.drain()
            if (reference.get() == null) {
                return
            }
            val pressure = List(128) { ByteArray(1024) }
            assertEquals(128, pressure.size)
        }
        assertEquals(null, reference.get())
    }

    private class TestComposableManagedType(val name: String) : WinRTComposableObject {
        var composableReference: WinRTComposableObjectReference? = null

        override val winRTComposableObjectReference: WinRTComposableObjectReference?
            get() = composableReference
    }

    private class DelayedNativeObject(
        primaryTypeHandle: WinRTTypeHandle,
    ) : WinRTObjectBase<IInspectableReference>(null, primaryTypeHandle) {
        fun initialize(reference: IInspectableReference) {
            nativeObject = reference
        }
    }

    private class ProjectedInspectableObject(
        pointer: RawAddress,
    ) : IWinRTObject {
        override val nativeObject: ComObjectReference = IInspectableReference(pointer.asRawComPtr(), IID.IInspectable)
    }

    private class NonUnwrappableProjectionWrapper(
        pointer: RawAddress,
    ) : IWinRTObject {
        override val nativeObject: ComObjectReference = IInspectableReference(pointer.asRawComPtr(), IID.IInspectable)
        override val hasUnwrappableNativeObject: Boolean = false
    }

    private class TestRuntimeClassWrapper(
        private val inspectable: IInspectableReference,
    ) : IWinRTObject {
        override val nativeObject: ComObjectReference
            get() = inspectable
    }

    private class TestDelegateWrapper(
        override val primaryTypeHandle: WinRTTypeHandle,
        private val delegateReference: WinRTDelegateReference,
    ) : IWinRTObject {
        override val nativeObject: ComObjectReference
            get() = delegateReference
    }

    private class TestTypedWrapper(
        override val primaryTypeHandle: WinRTTypeHandle,
        private val inspectable: IInspectableReference,
    ) : IWinRTObject {
        override val nativeObject: ComObjectReference
            get() = inspectable
    }

    private class TestSourceWrapper(
        override val primaryTypeHandle: WinRTTypeHandle,
        private val inspectable: IInspectableReference,
    ) : TestProjectedInterface, IWinRTObject {
        override val nativeObject: ComObjectReference
            get() = inspectable
    }

    private class TestTargetWrapper(
        override val primaryTypeHandle: WinRTTypeHandle,
        private val inspectable: IInspectableReference,
    ) : TargetProjectedInterface, IWinRTObject {
        override val nativeObject: ComObjectReference
            get() = inspectable
    }

    private open class TestBaseRuntimeClassWrapper(
        private val inspectable: IInspectableReference,
    ) : IWinRTObject {
        constructor(pointer: RawAddress) : this(IInspectableReference(pointer.asRawComPtr(), IID.IInspectable))
        override val nativeObject: ComObjectReference get() = inspectable

        init {
            ComWrappersSupport.registerRuntimeClassWrapper(this, inspectable)
        }
    }

    private class TestDerivedRuntimeClassWrapper(
        inspectable: IInspectableReference,
    ) : TestBaseRuntimeClassWrapper(inspectable) {
        constructor(pointer: RawAddress) : this(IInspectableReference(pointer.asRawComPtr(), IID.IInspectable))
    }

    @WinRTProjectedInterface
    private interface CompilerProjectedInterface

    private class CompilerProjectedManagedType(
        val name: String,
    ) : CompilerProjectedInterface

    private open class CompilerProjectedOpenType : CompilerProjectedInterface

    private class CompilerProjectedDerivedType : CompilerProjectedOpenType()

    private interface TestProjectedInterface

    private interface TargetProjectedInterface

    private interface FirstManagedInterface

    private interface SecondManagedInterface

    private class MultiInterfaceManagedType : FirstManagedInterface, SecondManagedInterface

    private interface UnregisteredProjectedInterface
}

private fun WinRTInspectableComObject.ownedInspectablePointer(): RawAddress =
    createReference(IID.IInspectable).use { reference ->
        reference.acquireOwnedPointer().asRawAddress()
    }
