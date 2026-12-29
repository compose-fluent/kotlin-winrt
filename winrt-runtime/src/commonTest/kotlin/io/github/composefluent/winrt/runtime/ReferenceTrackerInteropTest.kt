package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReferenceTrackerInteropTest {
    private object TemplateOwner : WinUIXamlBindingScopeOwner {
        override fun _kotlinXamlUpdateScope(scope: WinUIXamlBindingScope, initial: Boolean) {}
        override fun _kotlinXamlConnectScope(scope: WinUIXamlBindingScope, connectionId: Int, target: Any?) {}
        override fun _kotlinXamlWriteBackScope(scope: WinUIXamlBindingScope, bindingId: Int) {}
        override fun _kotlinXamlCreateScopeConnector(connectionId: Int, target: Any?): Any? = null
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun xaml_constructor_enrolls_only_independent_owned_inputs_and_never_closes_a_returned_wrapper() {
        FakeReferenceTrackerHost.create().use { host ->
            val raw = host.objectPointer.asRawComPtr()
            val owned = IInspectableReference(raw)
            assertSame(owned, trackOwnedXamlReference(owned))
            assertFalse(owned.hasReferenceTracker)
            WinRTLifetime().use { lifetime ->
                lifetime.capture {
                    IInspectableReference(raw, preventReleaseOnDispose = true).use {
                        assertSame(it, trackOwnedXamlReference(it))
                        assertFalse(it.hasReferenceTracker)
                    }
                    IInspectableReference(raw, isAggregated = true).use {
                        assertSame(it, trackOwnedXamlReference(it))
                        assertFalse(it.hasReferenceTracker)
                    }
                    assertEquals(0, host.trackerQueries)
                    assertSame(owned, trackOwnedXamlReference(owned))
                    assertSame(owned, trackOwnedXamlReference(owned))
                    assertTrue(owned.hasReferenceTracker)
                }
            }
            assertFalse(owned.isDisposed)
            acquireInterfaceReference(owned, IID.IInspectable).use { assertTrue(it.hasReferenceTracker) }
            assertEquals(1, host.trackerQueries)
            assertEquals(1, host.trackerConnectCalls)
            owned.close()
            host.releaseDisconnectedReferenceSources()
            assertEquals(1, host.trackerDisconnectCalls)
            assertEquals(3, host.objectReleaseCalls)
            assertEquals(host.trackerAddRefFromSourceCalls, host.trackerReleaseFromSourceCalls)
        }
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun failed_tracker_connection_returns_the_constructor_input_and_allows_same_address_retry() {
        FakeReferenceTrackerHost.create().use { host ->
            val raw = host.objectPointer.asRawComPtr()
            WinRTLifetime().use { lifetime ->
                lifetime.capture {
                    val failed = IInspectableReference(raw)
                    host.failConnect = true
                    val error = assertFailsWith<Exception> { trackOwnedXamlReference(failed) }
                    assertEquals(KnownHResults.E_FAIL, WinRTExceptionTranslator.hResultFromException(error))
                    assertTrue(failed.isDisposed)
                    assertEquals(1, host.objectReleaseCalls)
                    assertEquals(0, host.trackerAddRefFromSourceCalls)
                    ReferenceTrackerManager.collect()
                    assertEquals(0, host.trackerFindTargetsCalls)
                    host.failConnect = false
                    trackOwnedXamlReference(IInspectableReference(raw)).use { assertTrue(it.hasReferenceTracker) }
                    assertEquals(2, host.trackerConnectCalls)
                }
            }
            host.releaseDisconnectedReferenceSources()
            assertEquals(1, host.trackerDisconnectCalls)
            assertEquals(2, host.objectReleaseCalls)
            assertEquals(host.trackerAddRefFromSourceCalls, host.trackerReleaseFromSourceCalls)
        }
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun delayed_connector_enrolls_an_existing_wrapper_but_ignores_an_expired_mount() {
        FakeReferenceTrackerHost.create().use { host ->
            val state = WinUIXamlConnectionState()
            val reference = IInspectableReference(host.objectPointer.asRawComPtr())
            val existing = object : WinRTObjectBase<IInspectableReference>(reference, null) {}
            assertTrue(state.acceptConnection(existing))
            assertFalse(reference.hasReferenceTracker)
            WinRTLifetime().use { lifetime ->
                lifetime.capture { registerWinUIXamlComponent(state, null) }
                assertTrue(state.acceptConnection(existing))
                assertTrue(reference.hasReferenceTracker)
                lifetime.onClose { assertFalse(state.acceptConnection(existing)) }
            }
            assertFalse(state.acceptConnection(existing))
            assertFalse(reference.isDisposed)
            assertEquals(1, host.trackerQueries)
            reference.close()
            host.releaseDisconnectedReferenceSources()
            assertEquals(1, host.objectReleaseCalls)
        }
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun shared_template_root_joins_the_tracker_once_before_secondary_interfaces_are_created() {
        FakeReferenceTrackerHost.create().use { host ->
            val reference = IInspectableReference(host.objectPointer.asRawComPtr())
            val root = object : WinRTObjectBase<IInspectableReference>(reference, null) {}
            val parent = WinUIXamlConnectionState()
            WinUIXamlBindingScope(TemplateOwner, 1).use { scope ->
                assertTrue(scope.attachTemplate(parent, root))
                assertTrue(reference.hasReferenceTracker)
                scope.recycle()
                acquireInterfaceReference(reference, IID.IInspectable).use { child ->
                    assertTrue(child.hasReferenceTracker)
                }
            }
            WinUIXamlBindingScope(TemplateOwner, 2).use { scope ->
                assertTrue(scope.attachTemplate(parent, root))
            }
            assertEquals(1, host.trackerQueries)
            assertEquals(1, host.trackerConnectCalls)
            assertEquals(0, host.trackerDisconnectCalls)
            assertFalse(reference.isDisposed)
            reference.close()
            host.releaseDisconnectedReferenceSources()
            assertEquals(1, host.trackerDisconnectCalls)
            assertEquals(4, host.trackerAddRefFromSourceCalls)
            assertEquals(host.trackerAddRefFromSourceCalls, host.trackerReleaseFromSourceCalls)
            assertEquals(2, host.objectReleaseCalls)
        }
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun template_tracking_respects_borrowing_aggregation_and_missing_tracker_support() {
        FakeReferenceTrackerHost.create().use { host ->
            fun connect(reference: IInspectableReference?) {
                val root = object : WinRTObjectBase<IInspectableReference>(reference, null) {}
                WinUIXamlBindingScope(TemplateOwner, 1).use { scope ->
                    assertTrue(scope.attachTemplate(null, root))
                    assertSame(root, scope.templateRoot)
                }
            }
            connect(null)
            val raw = host.objectPointer.asRawComPtr()
            IInspectableReference(raw, preventReleaseOnDispose = true).use(::connect)
            IInspectableReference(raw, isAggregated = true).use(::connect)
            assertEquals(0, host.trackerQueries)
            host.forcedQueryHResult = KnownHResults.E_NOINTERFACE.value
            val reference = IInspectableReference(raw)
            reference.use {
                connect(it)
                assertFalse(it.hasReferenceTracker)
            }
            host.forcedQueryHResult = null
            connect(reference)
            assertEquals(0, host.trackerQueries)
            assertEquals(0, host.trackerConnectCalls)
            assertEquals(0, host.trackerReleaseFromSourceCalls)
            assertEquals(2, host.objectReleaseCalls)
        }
    }

    @Test
    fun failed_disconnect_after_activation_preserves_the_result_ownership_and_first_error() {
        for (hr in listOf(KnownHResults.S_OK, KnownHResults.E_NOINTERFACE)) {
            checkOwnedResultOnDisconnect(IID.IActivationFactory, { ActivationFactoryReference(it.asRawComPtr()) }, status = hr) {
                it.activateInstance().close()
            }
        }
    }

    @Test
    fun failed_disconnect_after_get_at_releases_the_unpublished_interface() {
        val iid = WinRTCollectionInterfaceIds.vectorView(WinRTTypeSignature.object_())
        checkOwnedResultOnDisconnect(iid, { WinRTVectorViewReference(it, iid) }, ComMethodSignatures.HResult_Int32_Ptr) {
            it.getAt(0u).close()
        }
        checkOwnedResultOnDisconnect(iid, { WinRTVectorViewReference(it, iid) }, ComMethodSignatures.HResult_Int32_Ptr) {
            val element = WinRTReferenceValueAdapters.object_
            WinRTReadOnlyListProjection.FromAbiHelper(it.comPtr, element, element.collections.viewType)[0]
        }
    }

    @Test
    fun failed_disconnect_after_lookup_returns_the_unpublished_interface() {
        val type = WinRTTypeSignature.object_()
        val view = WinRTCollectionInterfaceIds.mapView(type, type)
        checkOwnedResultOnDisconnect(view, { WinRTMapViewReference(it, view) }, ComMethodSignatures.HResult_Ptr_Ptr) {
            it.lookupOrNull(RawAddress.Null)?.close()
        }
    }

    @Test
    fun failed_disconnect_after_projected_lookup_with_a_string_key_releases_the_value() =
        checkProjectedLookupDisconnect(WinRTReferenceValueAdapters.string, "a")

    @Test
    fun failed_disconnect_after_projected_lookup_with_an_object_key_releases_the_value() =
        checkProjectedLookupDisconnect(WinRTReferenceValueAdapters.object_, null)

    @Test
    fun failed_projected_lookup_keeps_the_lookup_error_when_disconnect_also_fails() =
        checkProjectedLookupDisconnect(WinRTReferenceValueAdapters.string, "a", KnownHResults.E_NOINTERFACE)

    private fun <K> checkProjectedLookupDisconnect(
        keys: WinRTReferenceValueAdapter<K>, key: K, status: HResult = KnownHResults.S_OK,
    ) {
        val values = WinRTReferenceValueAdapters.object_
        val size = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { _ -> error("Unexpected Size") }
        val hasKey = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
            PlatformAbi.writeInt8(args.last() as RawAddress, 1)
            KnownHResults.S_OK.value
        }
        val view = keys.mapType(values, mutable = false)
        checkOwnedResultOnDisconnect(
            view.interfaceId, { WinRTMapViewReference(it, view.interfaceId) },
            ComMethodSignatures.HResult_Ptr_Ptr, status = status, extraSlots = listOf(size, hasKey),
            writeOnFailure = true,
        ) {
            WinRTReadOnlyDictionaryProjection.FromAbiHelper(it, keys, values, view)[key]
        }
    }

    @Test
    fun failed_disconnect_after_lookup_with_the_map_as_key_closes_the_unpublished_wrapper() {
        val type = WinRTTypeSignature.object_()
        val map = WinRTCollectionInterfaceIds.map(type, type)
        checkOwnedResultOnDisconnect(map, { WinRTMapReference(it, map) }, ComMethodSignatures.HResult_Ptr_Ptr) {
            it.lookupOrNull(it)?.close()
        }
    }

    @Test
    fun failed_disconnect_after_current_releases_the_unpublished_interface() {
        val iid = WinRTCollectionInterfaceIds.iterator(WinRTTypeSignature.object_())
        checkOwnedResultOnDisconnect(iid, { WinRTIteratorReference(it, iid) }) {
            it.current().close()
        }
    }

    @Test
    fun agile_activation_discovers_the_tracker_once_and_balances_both_activation_references() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            FakeReferenceTrackerHost.create().use { host ->
                val activate = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                    PlatformAbi.writePointer(args.single() as RawAddress, host.objectPointer)
                    KnownHResults.S_OK.value
                }
                WinRTInspectableComObject(
                    interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IActivationFactory, listOf(activate))),
                    defaultInterfaceId = IID.IActivationFactory,
                ).use { factoryHost ->
                    val raw = checkNotNull(factoryHost.tryCreateDetachedReference(IID.IActivationFactory))
                    ActivationFactoryReference(raw.asRawComPtr()).use { factory ->
                        host.failConnect = true
                        val failure = assertFailsWith<Exception> {
                            factory.activateDefaultInstance(IID.IInspectable, WinRTObjectReferenceMarshalingType.Agile)
                        }
                        assertEquals(KnownHResults.E_FAIL, WinRTExceptionTranslator.hResultFromException(failure))
                        assertEquals(1, host.trackerQueries)
                        assertEquals(1, host.trackerConnectCalls)
                        assertEquals(2, host.objectReleaseCalls)
                        assertEquals(0, host.trackerAddRefFromSourceCalls)

                        host.failConnect = false
                        factory.activateDefaultInstance(IID.IInspectable, WinRTObjectReferenceMarshalingType.Agile).use { instance ->
                            assertTrue(instance.comPtr.hasReferenceTracker)
                            assertEquals(2, host.trackerQueries)
                            assertEquals(2, host.trackerConnectCalls)
                            assertEquals(3, host.objectReleaseCalls)
                        }
                        host.releaseDisconnectedReferenceSources()
                        assertEquals(4, host.objectReleaseCalls)
                        assertEquals(1, host.trackerDisconnectCalls)
                        assertEquals(host.trackerAddRefFromSourceCalls, host.trackerReleaseFromSourceCalls)

                        // IInspectable bypasses fused activation. Exercise the tracker lane
                        // with a distinct requested IID and an unpublished agile owner.
                        winRTActivateForPublication(factory, IID.IUnknown, WinRTObjectReferenceMarshalingType.Agile).use {
                            assertTrue(it.comPtr.hasReferenceTracker)
                            assertEquals(3, host.trackerQueries)
                            assertEquals(3, host.trackerConnectCalls)
                        }
                        host.releaseDisconnectedReferenceSources()
                        assertEquals(6, host.objectReleaseCalls)
                        assertEquals(2, host.trackerDisconnectCalls)
                        assertEquals(host.trackerAddRefFromSourceCalls, host.trackerReleaseFromSourceCalls)

                        // A failed QI can leave the activated address in its out slot without an AddRef.
                        host.forcedQueryOutput = host.objectPointer
                        for (hr in listOf(KnownHResults.E_NOINTERFACE, KnownHResults.E_FAIL)) {
                            val before = host.objectReleaseCalls
                            host.forcedQueryHResult = hr.value
                            val failed = assertFailsWith<WinRTRuntimeException> {
                                factory.activateDefaultInstance(IID.IInspectable, WinRTObjectReferenceMarshalingType.Agile)
                            }
                            assertEquals(hr, failed.hResult)
                            assertEquals(before + 1, host.objectReleaseCalls)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun a_returned_delegate_reports_tracker_obligations_after_promotion() {
        RuntimeScope.initializeMultithreaded().use {
            FakeReferenceTrackerHost.create().use { tracker ->
                IInspectableReference(tracker.objectPointer.asRawComPtr(), IID.IInspectable).use { forward ->
                    val type = WinRTTypeHandle("Test.TrackedDelegate", Guid("a5a0e334-e5b1-4874-9f4d-5a7966bcb724"))
                    WinRTInspectableComObject(
                        listOf(WinRTInspectableInterfaceDefinition(type.interfaceId, emptyList())),
                        hiddenInterfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList())),
                        defaultInterfaceId = type.interfaceId,
                    ).use { local ->
                        local.setQueryInterfaceForwardTarget(forward)
                        val raw = checkNotNull(local.tryCreateDetachedReference(type.interfaceId))
                        constructGeneratedDelegate(raw.asRawComPtr(), type.interfaceId) { owner ->
                            object : WinRTGeneratedDelegateReference(owner) { override val primaryTypeHandle get() = type }
                        }.use { reference ->
                            assertTrue(reference.tryInitializeReferenceTracker())
                            assertTrue(reference.hasReferenceTracker)
                            assertFalse(PlatformAbi.isNull(reference.referenceTrackerHandle))
                            assertFalse(reference.canFinalizeOwnedPointer)
                        }
                        tracker.releaseDisconnectedReferenceSources()
                    }
                }
            }
        }
    }

    @Test
    fun a_transferred_agile_interface_keeps_its_call_address_after_attaching_a_tracker() {
        RuntimeScope.initializeMultithreaded().use {
            FakeReferenceTrackerHost.create().use { host ->
                val raw = host.objectPointer.asRawComPtr()
                val owner = createProjectedResultOwner(raw, IID.IInspectable, WinRTObjectReferenceMarshalingType.Agile)
                owner.use {
                    owner.withCallPointer { active ->
                        assertEquals(raw, active)
                        assertTrue(owner.tryInitializeReferenceTracker())
                        assertTrue(owner.hasReferenceTracker)
                        assertFalse(PlatformAbi.isNull(owner.referenceTrackerHandle))
                        assertFalse(owner.preventReleaseOnDispose)
                        assertFalse(owner.isAggregated)
                        assertTrue(owner.isCallableInCurrentContext)
                        assertEquals(raw, owner.resolvePointer())
                        owner.close()
                        assertEquals(raw, owner.pointerForActiveCall())
                        assertEquals(0, host.objectReleaseCalls)
                    }
                }
                host.releaseDisconnectedReferenceSources()
                assertEquals(1, host.objectReleaseCalls)
            }
        }
    }

    @Test
    fun collecting_an_agile_local_interface_releases_its_promoted_tracker() {
        RuntimeScope.initializeMultithreaded().use {
            FakeReferenceTrackerHost.create().use { tracker ->
                IInspectableReference(tracker.objectPointer.asRawComPtr(), IID.IInspectable).use { forward ->
                    val primary = Guid("e993b3c0-d7fa-4647-92d2-98ba54d512f6")
                    val local = WinRTInspectableComObject(
                        listOf(WinRTInspectableInterfaceDefinition(primary, emptyList())),
                        hiddenInterfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList())),
                        defaultInterfaceId = primary,
                        initialNativeReference = true,
                    )
                    local.setQueryInterfaceForwardTarget(forward)
                    val witness = local.acquireReference(primary)
                    try {
                        val owner = abandonTrackedLocalInterface(local, primary)
                        assertEquals(1, tracker.trackerConnectCalls)
                        for (attempt in 0 until 20) {
                            PlatformFinalization.drain()
                            tracker.releaseDisconnectedReferenceSources()
                            if (owner.get() == null && tracker.trackerDisconnectCalls == 1) break
                        }
                        assertNull(owner.get())
                        assertEquals(1, tracker.trackerDisconnectCalls)
                        assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(witness))
                    } finally {
                        assertEquals(0u, WinRTPlatformApi.releaseRaw(witness))
                    }
                }
            }
        }
    }

    private fun abandonTrackedLocalInterface(
        local: WinRTInspectableComObject,
        primary: Guid,
    ): PlatformManagedWeakReference<ComPtr> {
        val owner = local.createReferenceFromOwnedPrimary(primary).comPtr
        assertTrue(owner.support.canRegisterPointerCleaner)
        assertTrue(owner.tryInitializeReferenceTracker())
        assertFalse(owner.support.canRegisterPointerCleaner)
        return PlatformManagedWeakReference(owner)
    }

    @Test
    fun initially_agile_owner_promotes_cleanup_before_tracker_attachment() {
        // C++/WinRT pointer ownership needs more state only after tracking is attached.
        // Native's pointer-only Cleaner must then retain the existing tracker cleanup.
        FakeReferenceTrackerHost.create().use { host ->
            val abandoned = abandonInitiallyAgileTrackerOwner(host)
            repeat(20) {
                PlatformFinalization.drain()
                if (abandoned.get() == null && host.objectReleaseCalls == 1) return@use
            }
            assertNull(abandoned.get())
            assertEquals(1, host.objectReleaseCalls)
        }
    }

    private fun abandonInitiallyAgileTrackerOwner(
        host: FakeReferenceTrackerHost,
    ): PlatformManagedWeakReference<ComPtr> {
        val reference = ComPtr.create(
            host.objectPointer.asRawComPtr(), IID.IInspectable, knownFreeThreaded = true,
        )
        assertTrue(reference.support.canFinalizeOwnedPointer)
        assertTrue(reference.tryInitializeReferenceTracker())
        assertFalse(reference.support.canFinalizeOwnedPointer)
        return PlatformManagedWeakReference(reference)
    }

    @Test
    fun snapshots_follow_membership_across_reentrant_detach_reuse_and_failed_disconnect() {
        val graph = ReferenceTrackerGraph()
        val source = ReferenceTrackerSource()
        val pointer = RawAddress(0x1000L).asRawComPtr() // Only used as the identity key.
        fun registration() = ReferenceTrackerRegistration(pointer, PlatformManagedWeakReference(source), false, false)
        val original = registration()
        val entry = graph.prepareConnect(original)
        assertTrue(graph.connectedSnapshot().isEmpty())
        graph.finishConnect(entry, original, 1L, true)
        val walk = graph.connectedSnapshot()
        assertSame(entry, walk.single())
        val alias = registration()
        entry.add(alias)
        assertNull(graph.detach(original))
        assertSame(walk, graph.connectedSnapshot())
        assertSame(entry, graph.detach(alias))
        val next = registration()
        val replacement = graph.prepareConnect(next)
        graph.finishConnect(replacement, next, 1L, true)
        assertFalse(graph.isConnected(walk.single()))
        assertFalse(graph.claimDisconnect(entry))
        assertSame(replacement, graph.connectedSnapshot().single())
        assertTrue(graph.claimDisconnect(replacement))
        assertTrue(graph.connectedSnapshot().isEmpty())
        graph.disconnectFailed(replacement)
        assertSame(replacement, graph.connectedSnapshot().single())
        graph.detach(next)
        assertTrue(graph.connectedSnapshot().isEmpty())

        val target = ManagedComHostState.Standalone {}
        val other = ManagedComHostState.Standalone {}
        try {
            graph.register(target)
            val before = graph.targetSnapshot()
            assertSame(before, graph.targetSnapshot())
            graph.unregister(target)
            graph.register(other)
            assertSame(target, before.single())
            assertSame(other, graph.targetSnapshot().single())
            graph.unregister(other)
            assertTrue(graph.targetSnapshot().isEmpty())
        } finally {
            target.releaseBaselineReference()
            other.releaseBaselineReference()
            winRTKeepAlive(source)
        }
    }

    @Test
    fun tracker_aliases_can_drop_shared_overflow_without_retaining_an_old_target() {
        val scratch = ReferenceTrackerSource()
        val first = ReferenceTrackerSource()
        val second = ReferenceTrackerSource()
        val target = mutableListOf<Any>() // A collection is itself one managed target.
        val other = Any()
        scratch.add(target)
        scratch.add(target)
        assertNull(scratch.otherTargets)
        scratch.add(other)
        first.adopt(scratch)
        second.adopt(scratch)
        scratch.reset()
        assertSame(first.otherTargets, second.otherTargets)
        first.reset()
        assertSame(target, second.firstTarget)
        assertSame(other, second.otherTargets?.single())

        val spare = second.otherTargets
        second.finishWalk()
        assertNull(second.firstTarget)
        assertTrue(checkNotNull(spare).isEmpty())
        scratch.reset(second)
        assertSame(spare, scratch.otherTargets)
        scratch.add(other)
        second.adopt(scratch)
        assertSame(other, second.firstTarget)
        assertNull(second.otherTargets)
        scratch.reset(second)
        second.adopt(scratch)
        assertNull(second.firstTarget)
        assertNull(second.otherTargets)
    }

    @Test
    fun tracker_aliases_share_edges_only_during_the_walk_and_disconnect_independently() {
        FakeReferenceTrackerHost.create().use { host ->
            val first = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)
            assertTrue(first.tryInitializeReferenceTracker())
            val second = IUnknownReference(first.comPtr.queryInterface(IID.IUnknown).getOrThrow())
            val a = checkNotNull(first.comPtr.getOrCreateTrackerSourceReference().get())
            val b = checkNotNull(second.comPtr.getOrCreateTrackerSourceReference().get())
            assertTrue(a !== b)
            val value = Any()
            try {
                ComWrappersSupport.createCCWForObject(value, IID.IUnknown).use { ccw ->
                    host.foundTarget = ccw.pointer.asRawAddress()
                    val observations = mutableListOf<Pair<Any?, Any?>>()
                    host.onFindTargetsCompleted = { observations += a.firstTarget to b.firstTarget }
                    ReferenceTrackerManager.collect()
                    assertEquals(1, host.trackerFindTargetsCalls)
                    assertSame(value, observations.single().first)
                    assertSame(value, observations.single().second)
                    assertNull(a.firstTarget)
                    assertNull(b.firstTarget)
                    assertNull(a.otherTargets)
                    first.close()
                    assertNull(a.firstTarget)
                    assertEquals(0, host.trackerDisconnectCalls)
                    assertFalse(PlatformAbi.isNull(second.pointer))
                    host.foundTarget = null
                    ReferenceTrackerManager.collect()
                    assertNull(observations.last().second)
                    assertNull(b.firstTarget)
                    host.foundTarget = ccw.pointer.asRawAddress()
                    ReferenceTrackerManager.collect()
                    assertNull(observations.last().first)
                    assertSame(value, observations.last().second)
                    assertNull(b.firstTarget)
                    second.close()
                    assertNull(b.firstTarget)
                    assertEquals(1, host.trackerDisconnectCalls)
                }
            } finally {
                first.close()
                second.close()
                host.releaseDisconnectedReferenceSources()
            }
        }
    }

    @Test
    fun a_tracker_cycle_returns_both_aliased_owners_after_the_last_managed_root_is_lost() {
        RuntimeScope.initializeSingleThreaded().use {
            FakeReferenceTrackerHost.create().use { host ->
                val weak = createRootedTrackerCycle(host)
                try {
                    ReferenceTrackerManager.collect()
                    assertNull(weak.get())
                    assertEquals(1, host.trackerDisconnectCalls)
                    assertEquals(2, host.objectReleaseCalls)
                    assertFalse(host.releasedInsideWalk)
                    assertEquals(host.trackerAddRefFromSourceCalls, host.trackerReleaseFromSourceCalls)
                } finally {
                    val target = checkNotNull(host.foundTarget).asRawComPtr()
                    host.foundTarget = null
                    ComVtableInvoker.invoke(target, ReferenceTrackerTargetVftblSlots.ReleaseFromReferenceTracker)
                    weak.get()?.let { (first, second) -> first.close(); second.close() }
                    PlatformFinalization.drain()
                    host.releaseDisconnectedReferenceSources()
                }
                assertEquals(2, host.objectReleaseCalls)
            }
        }
    }

    private fun createRootedTrackerCycle(
        host: FakeReferenceTrackerHost,
    ): PlatformManagedWeakReference<Pair<IInspectableReference, IUnknownReference>> {
        val first = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)
        assertTrue(first.tryInitializeReferenceTracker())
        val root = first to IUnknownReference(first.comPtr.queryInterface(IID.IUnknown).getOrThrow())
        ComWrappersSupport.createCCWForObject(root, IID.IReferenceTrackerTarget).use { ccw ->
            assertEquals(1, ComVtableInvoker.invoke(ccw.pointer, ReferenceTrackerTargetVftblSlots.AddRefFromReferenceTracker))
            host.foundTarget = ccw.pointer.asRawAddress()
        }
        ReferenceTrackerManager.collect()
        assertEquals(0, host.trackerDisconnectCalls)
        assertEquals(0, host.objectReleaseCalls)
        return PlatformManagedWeakReference(root)
    }

    @Test
    fun retaining_the_tracker_source_does_not_retain_the_owner_or_its_cleaner() {
        // The GC's dependent-handle source can outlive the RCW during tracker walks.
        FakeReferenceTrackerHost.create().use { host ->
            val (owner, source) = abandonOwnerHoldingItsSource(host)
            try {
                repeat(20) {
                    PlatformFinalization.drain()
                    if (owner.get() == null && host.objectReleaseCalls == 1) return@use
                }
                assertNull(owner.get())
                assertEquals(1, host.objectReleaseCalls)
            } finally {
                winRTKeepAlive(source)
            }
        }
    }

    private fun abandonOwnerHoldingItsSource(
        host: FakeReferenceTrackerHost,
    ): Pair<PlatformManagedWeakReference<ComPtr>, ReferenceTrackerSource> {
        val owner = ComPtr.create(host.objectPointer.asRawComPtr(), IID.IInspectable, knownFreeThreaded = true)
        val weakSource = owner.getOrCreateTrackerSourceReference()
        PlatformFinalization.drain()
        val source = checkNotNull(weakSource.get())
        assertTrue(owner.tryInitializeReferenceTracker())
        assertSame(weakSource, owner.getOrCreateTrackerSourceReference())
        return PlatformManagedWeakReference(owner) to source
    }

    @Test
    fun failed_query_never_owns_a_stale_output_even_when_it_aliases_the_receiver() {
        FakeReferenceTrackerHost.create().use { host ->
            // This provider deliberately writes a borrowed address without transferring a reference.
            host.forcedQueryOutput = host.objectPointer
            for (failure in listOf(KnownHResults.E_NOINTERFACE, KnownHResults.E_FAIL)) {
                host.forcedQueryHResult = failure.value
                assertTrue(PlatformAbi.isNull(tryQueryComInterface(host.objectPointer, IID.IInspectable)))
                val error = assertFailsWith<WinRTRuntimeException> {
                    queryOwnedInterface(host.objectPointer, IID.IInspectable)
                }
                assertEquals(failure, error.hResult)
                if (failure == KnownHResults.E_NOINTERFACE) {
                    assertTrue(PlatformAbi.isNull(tryQueryOwnedInterface(host.objectPointer, IID.IInspectable)))
                } else {
                    assertEquals(failure, assertFailsWith<WinRTRuntimeException> {
                        tryQueryOwnedInterface(host.objectPointer, IID.IInspectable)
                    }.hResult)
                }
                assertEquals(0, host.objectReleaseCalls)
            }
        }
    }

    @Test
    fun failed_optional_tracker_query_does_not_attach_or_release_a_tracker() {
        // CsWinRT 3 WindowsRuntimeObjectReference.Initialization treats any failed
        // optional tracker QI as absent, with no tracker-source lifetime to attach.
        FakeReferenceTrackerHost.create().use { host ->
            ComPtr.create(host.objectPointer.asRawComPtr(), IID.IInspectable, trackContext = false).use { reference ->
                for (failure in listOf(KnownHResults.E_NOINTERFACE, KnownHResults.E_FAIL)) {
                    host.forcedQueryHResult = failure.value
                    assertFalse(reference.tryInitializeReferenceTracker())
                    assertFalse(reference.hasReferenceTracker)
                }
                assertEquals(0, host.trackerConnectCalls)
                assertEquals(0, host.trackerAddRefFromSourceCalls)
                assertEquals(0, host.trackerReleaseCalls)
            }
            assertEquals(1, host.objectReleaseCalls)
        }
    }

    @Test
    fun tracking_completion_releases_apartment_bound_borrowed_wrappers_and_native_owners() {
        // CsWinRT ObjectReferenceWithContext releases in its original apartment. Kotlin
        // defers Native cleaners until the XAML tracking graph has been unlocked.
        RuntimeScope.initializeSingleThreaded().use {
            for (failCompletion in listOf(false, true)) {
                FakeReferenceTrackerHost.create().use { host ->
                    IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable).use { reference ->
                        assertTrue(reference.tryInitializeReferenceTracker())
                        var cleanupCalls = 0
                        val lifetime = WinRTNativeObjectLifetime.create(host.objectPointer.asRawComPtr()) {
                            assertEquals(1, host.managerTrackingCompletedCalls)
                            cleanupCalls++
                        }
                        val borrowed = RawComObjectReferenceSupport.create(
                            pointer = host.objectPointer.asRawComPtr(),
                            interfaceIdLowBits = IID.IInspectable.abiLowBits,
                            interfaceIdHighBits = IID.IInspectable.abiHighBits,
                            knownInterfaceId = IID.IInspectable,
                            preventReleaseOnDispose = true,
                            isAggregated = true,
                            nativeObjectLifetime = lifetime,
                        )
                        lifetime.close()
                        host.failFindTrackerTargetsCompleted = failCompletion
                        var queuedReleaseCompleted = false
                        DeferredContextActions.enqueue(PlatformAbi.pointerKey(Context.getContextToken())) {
                            queuedReleaseCompleted = true
                        }
                        host.onReferenceTrackingStarted = {
                            Context.tryCapture { captured, _ -> captured.releaseCapture() }
                            assertFalse(queuedReleaseCompleted)
                            closeComPtrSupportFromFinalizer(borrowed)
                        }
                        try {
                            val result = host.disconnectUnusedReferenceSources()
                            if (failCompletion) assertTrue(result < 0)
                            else assertEquals(KnownHResults.S_OK.value, result)
                            assertEquals(1, host.objectReleaseCalls)
                            assertEquals(1, cleanupCalls)
                            assertTrue(queuedReleaseCompleted)
                        } finally {
                            closeComPtrSupport(borrowed)
                            host.onReferenceTrackingStarted = null
                        }
                    }
                }
            }
        }
    }

    @Test
    fun aggregated_native_owner_balances_borrowed_tracker_and_releases_inner_after_disconnect() {
        // CsWinRT Init immediately releases aggregated tracker QI, while the
        // CLR native wrapper owns one tracker-source reference and the inner.
        FakeReferenceTrackerHost.create().use { host ->
            var cleanupCalls = 0
            val lifetime = WinRTNativeObjectLifetime.create(host.objectPointer.asRawComPtr()) { cleanupCalls++ }
            val borrowed = ComPtr.create(host.objectPointer.asRawComPtr(), IID.IInspectable,
                ownershipMode = ComOwnershipMode.Borrowed, isAggregated = true, trackContext = false,
                nativeObjectLifetime = lifetime)
            assertTrue(lifetime.initializeReferenceTracker(borrowed))
            assertEquals(1, host.trackerAddRefFromSourceCalls)
            assertEquals(1, host.trackerReleaseCalls)
            lifetime.close()
            assertEquals(0, host.objectReleaseCalls)
            borrowed.close()
            assertEquals(1, host.trackerDisconnectCalls)
            assertEquals(0, cleanupCalls)
            host.releaseDisconnectedReferenceSources()
            assertEquals(1, host.trackerReleaseFromSourceCalls)
            assertEquals(1, host.trackerReleaseCalls)
            assertEquals(1, host.objectReleaseCalls)
            assertEquals(1, cleanupCalls)
        }
    }

    // CsWinRT ObjectReference.cs: AsValue(Guid) borrows the parent's tracker registration;
    // ObjectReferenceValue.Dispose balances the temporary source reference before COM Release.
    @Test
    fun scoped_query_balances_tracker_and_com_references_when_callback_throws() {
        FakeReferenceTrackerHost.create().use { host ->
            val reference = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)
            try {
                assertTrue(reference.tryInitializeReferenceTracker())
                assertFailsWith<IllegalStateException> {
                    reference.comPtr.tryWithQueryInterfacePointer(IID.IUnknown) { pointer ->
                        assertEquals(host.objectPointer.asRawComPtr(), pointer)
                        assertEquals(3, host.trackerAddRefFromSourceCalls)
                        assertEquals(1, host.trackerConnectCalls)
                        error("callback failure")
                    }
                }
                assertEquals(1, host.trackerReleaseFromSourceCalls)
                assertEquals(1, host.objectReleaseCalls)
                assertEquals(0, host.trackerDisconnectCalls)
            } finally {
                reference.close()
                host.releaseDisconnectedReferenceSources()
            }
            assertEquals(3, host.trackerReleaseFromSourceCalls)
            assertEquals(2, host.objectReleaseCalls)
            assertEquals(1, host.trackerDisconnectCalls)
        }
    }

    @Test
    fun scoped_query_owns_result_even_when_parent_is_borrowed_and_rejects_disposed_parent() {
        FakeReferenceTrackerHost.create().use { host ->
            val parent = ComPtr.create(
                host.objectPointer.asRawComPtr(), IID.IUnknown,
                ownershipMode = ComOwnershipMode.Borrowed, trackContext = false,
            )
            parent.use {
                assertEquals(42, parent.tryWithQueryInterfacePointer(IID.IUnknown) { 42 })
                assertEquals(1, host.objectReleaseCalls)
                assertNull(parent.tryWithQueryInterfacePointer(IID.IWeakReferenceSource) { error("unsupported") })
                host.forcedQueryHResult = KnownHResults.E_FAIL.value
                assertNull(parent.tryWithQueryInterfacePointer(IID.IUnknown) { error("failed query") })
            }
            assertEquals(1, host.objectReleaseCalls)
            assertFailsWith<WinRTObjectDisposedException> {
                parent.tryWithQueryInterfacePointer(IID.IUnknown) { error("disposed") }
            }
        }
    }

    private fun FakeReferenceTrackerHost.tearOffSource(iid: Guid, fail: () -> Boolean = { false }) =
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList())),
            queryInterfaceFallback = { requested ->
                if (requested != iid) null else {
                    if (fail()) throw WinRTUnsupportedOperationException("target", KnownHResults.E_FAIL)
                    WinRTPlatformApi.addRefRaw(objectPointer)
                    objectPointer
                }
            },
        )

    @Test
    fun aggregated_bindable_cast_keeps_the_tear_off_alive_until_the_result_closes() {
        FakeReferenceTrackerHost.create().use { target ->
            target.tearOffSource(WinRTBindableInterfaceIds.IBindableIterable).use { host ->
                val pointer = host.acquireReference(IID.IInspectable).asRawComPtr()
                val result = IUnknownReference(pointer, IID.IInspectable, isAggregated = true).use {
                    WinRTBindableIterableProjection.fromAbi(it)
                }
                result.use {
                    assertEquals(0, target.objectReleaseCalls)
                    assertEquals(1, target.objectAddRefCalls)
                }
                assertEquals(1, target.objectReleaseCalls)
                assertEquals(1, host.currentReferenceCount())
            }
        }
    }

    @Test
    fun scoped_aggregated_query_keeps_distinct_nested_tear_offs_alive_until_callback_exit() {
        FakeReferenceTrackerHost.create().use { target ->
            val iid = IID.IWeakReferenceSource
            target.tearOffSource(iid).use { host ->
                val pointer = host.acquireReference(IID.IInspectable).asRawComPtr()
                ComPtr.create(pointer, IID.IInspectable, isAggregated = true).use { parent ->
                    parent.tryWithQueryInterfacePointer(iid) { first ->
                        val failure = IllegalStateException("nested")
                        val thrown = assertFailsWith<IllegalStateException> {
                            parent.tryWithQueryInterfacePointer(iid) { nested ->
                                assertEquals(first, nested)
                                assertEquals(0, target.objectReleaseCalls)
                                throw failure
                            }
                        }
                        assertSame(failure, thrown)
                        assertEquals(1, target.objectReleaseCalls)
                    }
                }
                assertEquals(2, target.objectReleaseCalls)
                assertEquals(1, host.currentReferenceCount())
            }
        }
    }

    @Test
    fun scoped_aggregated_query_releases_query_reference_before_callback_only_once() {
        FakeReferenceTrackerHost.create().use { host ->
            ComPtr.create(
                host.objectPointer.asRawComPtr(), IID.IUnknown,
                ownershipMode = ComOwnershipMode.Borrowed, isAggregated = true, trackContext = false,
            ).use { parent ->
                assertEquals(42, parent.tryWithQueryInterfacePointer(IID.IUnknown) {
                    assertEquals(1, host.objectReleaseCalls)
                    42
                })
            }
            assertEquals(1, host.objectReleaseCalls)
        }
    }

    @Test
    fun embedded_query_inherits_a_tracker_attached_by_the_query_callback() {
        FakeReferenceTrackerHost.create().use { host ->
            val parent = IUnknownReference(IID.IUnknown, host.objectPointer.asRawComPtr())
            parent.use {
                host.onInspectableQuery = { assertTrue(parent.tryInitializeReferenceTracker()) }
                val child = acquireInterfaceReference(parent, IID.IInspectable)
                assertTrue(parent.hasReferenceTracker)
                assertTrue(child.hasReferenceTracker)
            }
            host.releaseDisconnectedReferenceSources()
            assertEquals(host.trackerAddRefFromSourceCalls, host.trackerReleaseFromSourceCalls)
            assertEquals(2, host.objectReleaseCalls)
        }
    }

    @Test
    fun com_object_reference_initializes_and_releases_reference_tracker() {
        FakeReferenceTrackerHost.create().use { host ->
            val reference = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)

            assertTrue(reference.tryInitializeReferenceTracker())
            assertTrue(reference.hasReferenceTracker)
            assertEquals(1, host.managerSetHostCalls)
            assertEquals(1, host.trackerConnectCalls)
            assertEquals(2, host.trackerAddRefFromSourceCalls)

            reference.close()

            assertEquals(0, host.objectReleaseCalls)
            host.releaseDisconnectedReferenceSources()
            assertEquals(2, host.trackerReleaseFromSourceCalls)
            assertEquals(1, host.trackerDisconnectCalls)
            assertEquals(1, host.objectReleaseCalls)
            assertEquals(2, host.trackerReleaseCalls)
        }
    }

    @Test
    fun owned_composable_reference_accounts_for_both_instance_and_retained_tracker() {
        FakeReferenceTrackerHost.create().use { host ->
            val reference = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)

            val initialized = ComWrappersSupport.initializeComposableReference(reference)

            assertTrue(initialized.hasReferenceTracker)
            assertSame(initialized, ComWrappersSupport.initializeComposableReference(reference))
            assertEquals(0, host.objectAddRefCalls)

            initialized.close()

            host.releaseDisconnectedReferenceSources()
            assertEquals(2, host.trackerAddRefFromSourceCalls)
            assertEquals(2, host.trackerReleaseFromSourceCalls)
            assertEquals(1, host.objectReleaseCalls)
            assertEquals(2, host.trackerReleaseCalls)
        }
    }

    @Test
    fun composable_factory_result_attaches_instance_and_releases_inner_once() {
        FakeReferenceTrackerHost.create().use { instanceHost ->
            FakeReferenceTrackerHost.create().use { innerHost ->
                val reference = ComWrappersSupport.attachComposableFactoryResult(
                    WinRTComposableFactoryResult(
                        inner = innerHost.objectPointer.asRawComPtr(),
                        instance = instanceHost.objectPointer.asRawComPtr(),
                    ),
                    IID.IInspectable,
                )

                assertTrue(reference.hasReferenceTracker)
                assertEquals(IID.IInspectable, reference.interfaceId)
                assertEquals(0, innerHost.objectAddRefCalls)
                assertEquals(1, innerHost.objectReleaseCalls)
                assertEquals(0, instanceHost.objectAddRefCalls)

                reference.close()
                instanceHost.releaseDisconnectedReferenceSources()
                assertEquals(2, instanceHost.trackerAddRefFromSourceCalls)
                assertEquals(1, instanceHost.objectReleaseCalls)
                assertEquals(2, instanceHost.trackerReleaseFromSourceCalls)
                assertEquals(2, instanceHost.trackerReleaseCalls)
            }
        }
    }

    @Test
    fun borrowed_instance_accounts_only_for_the_separately_retained_tracker() {
        for (requestInstanceCredit in listOf(false, true)) {
            FakeReferenceTrackerHost.create().use { host ->
                val reference = IInspectableReference(
                    host.objectPointer.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true,
                )
                try {
                    assertTrue(reference.tryInitializeReferenceTracker(requestInstanceCredit))
                } finally {
                    reference.close()
                    host.releaseDisconnectedReferenceSources()
                }
                assertEquals(0, host.objectReleaseCalls)
                assertEquals(1, host.trackerAddRefFromSourceCalls)
                assertEquals(1, host.trackerReleaseFromSourceCalls)
                assertEquals(2, host.trackerReleaseCalls)
            }
        }
    }

    @Test
    fun copied_composable_reference_independently_tracks_and_returns_the_acquired_pointer() {
        FakeReferenceTrackerHost.create().use { host ->
            val original = IUnknownReference(host.objectPointer.asRawComPtr(), IID.IUnknown)
            try {
                ComWrappersSupport.initializeComposableReference(original, IID.IInspectable).use {
                    assertTrue(it.hasReferenceTracker)
                }
                host.releaseDisconnectedReferenceSources()
                assertFalse(original.isDisposed)
                assertEquals(1, host.objectAddRefCalls)
                assertEquals(1, host.objectReleaseCalls)
                assertEquals(2, host.trackerAddRefFromSourceCalls)
                assertEquals(2, host.trackerReleaseFromSourceCalls)
            } finally {
                original.close()
            }
        }
    }

    @Test
    fun explicit_dictionary_key_waits_for_the_active_tracking_walk_before_release() {
        RuntimeScope.initializeSingleThreaded().use {
            FakeReferenceTrackerHost.create().use { host ->
                IInspectableReference(host.objectPointer.asRawComPtr()).use { tracked ->
                    assertTrue(tracked.tryInitializeReferenceTracker())
                    val token = Any()
                    val keys = WinRTReferenceValueAdapters.object_
                    val values = WinRTReferenceValueAdapters.string
                    val abi = WinRTReadOnlyDictionaryProjection.fromManaged(mapOf<Any?, String>(token to "value"), keys, values)
                    checkNotNull(WinRTReadOnlyDictionaryProjection.fromAbi(abi, keys, values)).use { view ->
                        fun verify(agile: Boolean) = WinRTInspectableComObject(
                            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList())),
                            hiddenInterfaceDefinitions = if (agile) listOf(
                                WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown),
                            ) else emptyList(),
                            defaultInterfaceId = IID.IInspectable, managedValue = token,
                        ).use { box ->
                            val owned = box.acquireReference(IID.IInspectable)
                            winRTAdoptProjectedInterfaceReference(owned, IID.IInspectable).use { key ->
                                assertEquals(agile, key.canFinalizeOwnedPointer)
                                val before = box.currentReferenceCount()
                                var during = -1
                                host.onReferenceTrackingStarted = {
                                    assertEquals("value", view[key])
                                    during = box.currentReferenceCount()
                                }
                                try {
                                    WaitedFinalizerReleases.runAfter {
                                        ReferenceTrackerManager.collect()
                                        // An explicit copy returns with the walk, even while a GC waiter exists.
                                        assertEquals(before, box.currentReferenceCount())
                                    }
                                } finally {
                                    host.onReferenceTrackingStarted = null
                                }
                                assertEquals(before + 1, during)
                                assertEquals(before, box.currentReferenceCount())
                            }
                        }
                        verify(agile = true)
                        verify(agile = false)
                    }
                }
            }
        }
    }

    @Test
    fun explicit_close_deferred_by_a_call_and_a_walk_still_waits_for_the_host() {
        RuntimeScope.initializeSingleThreaded().use {
            FakeReferenceTrackerHost.create().use { host ->
                val owner = ComPtr.create(host.objectPointer.asRawComPtr(), IID.IInspectable)
                val support = owner.support
                assertTrue(owner.tryInitializeReferenceTracker())
                host.onReferenceTrackingStarted = {
                    support.withCall {
                        owner.close()
                        closeComPtrSupportFromFinalizer(support)
                        assertEquals(0, host.trackerDisconnectCalls)
                    }
                    assertEquals(0, host.objectReleaseCalls)
                }
                try {
                    ReferenceTrackerManager.collect()
                    drainDeferredComReleasesForCurrentContext()
                    assertEquals(1, host.trackerDisconnectCalls)
                    assertEquals(0, host.objectReleaseCalls)
                    assertFalse(host.releasedInsideWalk)
                    host.releaseDisconnectedReferenceSources()
                    host.releaseDisconnectedReferenceSources()
                    assertEquals(1, host.objectReleaseCalls)
                    assertEquals(2, host.trackerReleaseFromSourceCalls)
                } finally {
                    host.onReferenceTrackingStarted = null
                    owner.close()
                }
            }
        }
    }

    @Test
    fun an_apartment_cleaner_keeps_its_origin_when_a_later_close_finishes_the_last_call() {
        RuntimeScope.initializeSingleThreaded().use {
            FakeReferenceTrackerHost.create().use { host ->
                val owner = ComPtr.create(host.objectPointer.asRawComPtr(), IID.IInspectable)
                assertTrue(owner.tryInitializeReferenceTracker())
                owner.support.withCall {
                    closeComPtrSupportFromFinalizer(owner.support)
                    owner.close()
                    assertEquals(0, host.trackerDisconnectCalls)
                    assertEquals(0, host.objectReleaseCalls)
                }
                drainDeferredComReleasesForCurrentContext()
                assertEquals(1, host.trackerDisconnectCalls)
                assertEquals(1, host.objectReleaseCalls)
                host.releaseDisconnectedReferenceSources()
                assertEquals(1, host.objectReleaseCalls)
                assertEquals(2, host.trackerReleaseFromSourceCalls)
            }
        }
    }

    @Test
    fun a_cleaner_completes_only_its_own_disconnected_generation_without_a_host_flush() {
        RuntimeScope.initializeMultithreaded().use {
            FakeReferenceTrackerHost.create().use { host ->
                fun attach(): ComPtr = ComPtr.create(
                    host.objectPointer.asRawComPtr(), IID.IInspectable, knownFreeThreaded = true,
                ).also { assertTrue(it.tryInitializeReferenceTracker()) }

                // A pending explicit close and a later cleaner can use the same tracker address.
                attach().close()
                assertEquals(0, host.objectReleaseCalls)
                val second = attach()
                second.support.withCall {
                    closeComPtrSupportFromFinalizer(second.support)
                    assertEquals(1, host.trackerDisconnectCalls)
                    assertEquals(0, host.objectReleaseCalls)
                }
                drainDeferredComReleasesForCurrentContext()
                assertEquals(2, host.trackerDisconnectCalls)
                assertEquals(1, host.objectReleaseCalls)
                assertEquals(2, host.trackerReleaseFromSourceCalls)
                second.close()
                host.releaseDisconnectedReferenceSources()
                host.releaseDisconnectedReferenceSources()
                assertEquals(2, host.objectReleaseCalls)
                assertEquals(4, host.trackerReleaseFromSourceCalls)
                assertEquals(4, host.trackerReleaseCalls)
            }
        }
    }

    @Test
    fun failed_disconnect_returns_only_the_current_generation_before_reporting_failure() {
        RuntimeScope.initializeSingleThreaded().use {
            FakeReferenceTrackerHost.create().use { host ->
                fun owner() = ComPtr.create(host.objectPointer.asRawComPtr(), IID.IInspectable).also {
                    assertTrue(it.tryInitializeReferenceTracker())
                }
                owner().close()
                val current = owner()
                host.failDisconnect = true
                assertFailsWith<Exception> { current.close() }
                assertEquals(1, host.objectReleaseCalls)
                assertEquals(2, host.trackerReleaseFromSourceCalls)
                current.close()
                host.releaseDisconnectedReferenceSources()
                assertEquals(2, host.objectReleaseCalls)
                host.releaseDisconnectedOnDisconnect = true
                assertFailsWith<Exception> { owner().close() }
                host.releaseDisconnectedReferenceSources()
                assertEquals(3, host.objectReleaseCalls)
                assertEquals(6, host.trackerReleaseFromSourceCalls)
                assertEquals(6, host.trackerReleaseCalls)
            }
        }
    }

    @Test
    fun failed_reconnect_returns_queried_and_fast_abi_aliases_once_even_after_cleaning() {
        RuntimeScope.initializeSingleThreaded().use {
            FakeReferenceTrackerHost.create().use { host ->
                val raw = host.objectPointer.asRawComPtr()
                val parent = ComPtr.create(raw, IID.IInspectable)
                assertTrue(parent.tryInitializeReferenceTracker())
                assertEquals(KnownHResults.S_OK.value, host.notifyEndOfReferenceTrackingOnThread())
                // The source is disconnected, but its last lease can still create an alias.
                host.failConnect = true
                val returned = try {
                    assertFailsWith<Exception> { parent.tryQueryInterface(IID.IInspectable) }
                    assertFailsWith<Exception> { parent.attachKnownPointer(raw, IID.IInspectable) }
                    host.objectReleaseCalls
                } finally {
                    host.failConnect = false
                    PlatformFinalization.drain()
                    drainDeferredComReleasesForCurrentContext()
                    parent.close()
                    host.releaseDisconnectedReferenceSources()
                }
                assertEquals(2, returned)
                assertEquals(3, host.objectReleaseCalls)
                assertEquals(host.trackerAddRefFromSourceCalls, host.trackerReleaseFromSourceCalls)
                assertEquals(2, host.trackerReleaseCalls)
            }
        }
    }

    @Test
    fun host_flush_reentering_cleaner_disconnect_consumes_the_release_once() {
        RuntimeScope.initializeMultithreaded().use {
            FakeReferenceTrackerHost.create().use { host ->
                val owner = ComPtr.create(host.objectPointer.asRawComPtr(), IID.IInspectable)
                assertTrue(owner.tryInitializeReferenceTracker())
                host.releaseDisconnectedOnDisconnect = true
                closeComPtrSupportFromFinalizer(owner.support)
                drainDeferredComReleasesForCurrentContext()
                owner.close()
                host.releaseDisconnectedReferenceSources()
                assertEquals(1, host.trackerDisconnectCalls)
                assertEquals(1, host.objectReleaseCalls)
                assertEquals(2, host.trackerReleaseFromSourceCalls)
                assertEquals(2, host.trackerReleaseCalls)
            }
        }
    }

    @Test
    fun cleaner_requested_inside_tracking_waits_for_completion_even_if_the_walk_fails() {
        RuntimeScope.initializeMultithreaded().use {
            for (failCompletion in listOf(false, true)) {
                FakeReferenceTrackerHost.create().use { host ->
                    val owner = ComPtr.create(host.objectPointer.asRawComPtr(), IID.IInspectable)
                    assertTrue(owner.tryInitializeReferenceTracker())
                    host.failFindTrackerTargetsCompleted = failCompletion
                    host.onReferenceTrackingStarted = {
                        closeComPtrSupportFromFinalizer(owner.support)
                        assertEquals(0, host.objectReleaseCalls)
                        assertEquals(0, host.trackerDisconnectCalls)
                    }
                    val status = host.disconnectUnusedReferenceSources()
                    if (failCompletion) assertTrue(status < 0) else assertEquals(KnownHResults.S_OK.value, status)
                    assertEquals(1, host.managerTrackingCompletedCalls)
                    drainDeferredComReleasesForCurrentContext()
                    assertFalse(host.releasedInsideWalk)
                    assertEquals(1, host.trackerDisconnectCalls)
                    assertEquals(1, host.objectReleaseCalls)
                    owner.close()
                    host.releaseDisconnectedReferenceSources()
                    assertEquals(1, host.objectReleaseCalls)
                }
            }
        }
    }

    @Test
    fun disconnect_queues_release_before_synchronous_host_callback() {
        FakeReferenceTrackerHost.create().use { host ->
            val reference = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)
            assertTrue(reference.tryInitializeReferenceTracker())
            host.releaseDisconnectedOnDisconnect = true

            reference.close()

            assertEquals(1, host.trackerDisconnectCalls)
            assertEquals(1, host.objectReleaseCalls)
            assertEquals(2, host.trackerReleaseFromSourceCalls)
            assertEquals(2, host.trackerReleaseCalls)
        }
    }

    @Test
    fun get_ref_adds_com_reference_without_tracker_source_reference() {
        FakeReferenceTrackerHost.create().use { host ->
            val reference = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)

            assertTrue(reference.tryInitializeReferenceTracker())
            assertEquals(2, host.trackerAddRefFromSourceCalls)

            val pointer = reference.acquireOwnedPointer()

            assertEquals(PlatformAbi.pointerKey(host.objectPointer), PlatformAbi.pointerKey(pointer))
            assertEquals(1, host.objectAddRefCalls)
            assertEquals(2, host.trackerAddRefFromSourceCalls)

            WinRTPlatformApi.releaseRaw(pointer.asRawAddress())
            reference.close()
            host.releaseDisconnectedReferenceSources()
            assertEquals(2, host.objectReleaseCalls)
        }
    }

    @Test
    fun acquired_interface_keeps_tracker_without_copying_com_reference() {
        FakeReferenceTrackerHost.create().use { host ->
            val reference = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)
            assertTrue(reference.tryInitializeReferenceTracker())

            val queried = acquireInterfaceReference(reference, IID.IInspectable)

            assertTrue(queried.hasReferenceTracker)
            assertEquals(0, host.objectAddRefCalls)
            assertEquals(4, host.trackerAddRefFromSourceCalls)
            assertEquals(1, host.trackerConnectCalls)

            queried.close()
            assertEquals(0, host.trackerDisconnectCalls)
            assertEquals(2, host.trackerReleaseFromSourceCalls)
            assertTrue(reference.hasReferenceTracker)

            reference.close()
            assertEquals(1, host.trackerDisconnectCalls)
            host.releaseDisconnectedReferenceSources()
            assertEquals(4, host.trackerReleaseFromSourceCalls)
        }
    }

    @Test
    fun aggregated_fast_abi_alias_borrows_the_inner_until_its_own_close() {
        FakeReferenceTrackerHost.create().use { host ->
            var cleanups = 0
            val lifetime = WinRTNativeObjectLifetime.create(host.objectPointer.asRawComPtr()) { cleanups++ }
            val outer = ComPtr.create(
                host.objectPointer.asRawComPtr(), IID.IInspectable,
                ownershipMode = ComOwnershipMode.Borrowed, isAggregated = true,
                nativeObjectLifetime = lifetime, trackContext = false,
            )
            assertTrue(lifetime.initializeReferenceTracker(outer))
            lifetime.close()
            val secondary = outer.attachKnownPointer(host.objectPointer.asRawComPtr())
            outer.close()
            assertEquals(0, cleanups)
            assertEquals(0, host.objectReleaseCalls)
            secondary.close()
            host.releaseDisconnectedReferenceSources()
            assertEquals(1, cleanups)
            assertEquals(0, host.objectAddRefCalls)
            assertEquals(1, host.objectReleaseCalls)
            assertEquals(1, host.trackerAddRefFromSourceCalls)
            assertEquals(1, host.trackerReleaseFromSourceCalls)
        }
    }

    @Test
    fun aggregated_query_does_not_report_an_already_returned_object_pointer() {
        FakeReferenceTrackerHost.create().use { host ->
            val parent = IInspectableReference(
                host.objectPointer.asRawComPtr(), IID.IInspectable,
                preventReleaseOnDispose = true, isAggregated = true,
            )
            try {
                assertTrue(parent.tryInitializeReferenceTracker())
                acquireInterfaceReference(parent, IID.IInspectable).use { assertTrue(it.hasReferenceTracker) }
            } finally {
                parent.close()
                host.releaseDisconnectedReferenceSources()
            }
            // QI is returned immediately. Only the two retained tracker pointers remain.
            assertEquals(1, host.objectReleaseCalls)
            assertEquals(2, host.trackerAddRefFromSourceCalls)
            assertEquals(2, host.trackerReleaseFromSourceCalls)
        }
    }

    @Test
    fun known_fast_abi_pointer_is_retained_and_inherits_reference_tracker() {
        FakeReferenceTrackerHost.create().use { host ->
            val reference = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)
            assertTrue(reference.tryInitializeReferenceTracker())

            val known = IUnknownReference(
                reference.comPtr.attachKnownPointer(host.objectPointer.asRawComPtr()),
            )

            assertTrue(known.hasReferenceTracker)
            assertEquals(1, host.objectAddRefCalls)
            assertEquals(4, host.trackerAddRefFromSourceCalls)

            known.close()

            assertEquals(1, host.objectReleaseCalls)
            assertEquals(2, host.trackerReleaseFromSourceCalls)

            reference.close()

            host.releaseDisconnectedReferenceSources()
            assertEquals(4, host.trackerReleaseFromSourceCalls)
        }
    }

    @Test
    fun failed_walk_keeps_outstanding_growth_and_retries_without_waiting_for_another_full_budget() {
        val schedule = ReferenceTrackerSchedule()
        val growth = ReferenceTrackerSchedule.GROWTH_BUDGET
        val retry = ReferenceTrackerSchedule.RETRY_BUDGET
        repeat(growth) { schedule.added() }
        val first = checkNotNull(schedule.begin(true, 1, growth))
        schedule.finish(first, completed = false, 1, growth)
        repeat(retry - 1) { schedule.added() }
        assertNull(schedule.begin(true, 1, growth + retry - 1))
        schedule.added()
        val second = checkNotNull(schedule.begin(true, 1, growth + retry))
        schedule.finish(second, completed = true, 1, growth + retry)
        repeat(growth) { schedule.added() }
        assertNull(schedule.begin(true, 1, growth + retry))
        assertNull(schedule.begin(true, 0, 2 * growth))
    }

    @Test
    fun failed_manager_install_can_retry_and_thread_disconnect_skips_an_uncommitted_connection() {
        RuntimeScope.initializeSingleThreaded().use {
            FakeReferenceTrackerHost.create().use { host ->
                IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable).use { ref ->
                    host.failManagerQueryWithPointer = true
                    assertFailsWith<Exception> { ref.tryInitializeReferenceTracker() }
                    assertEquals(1, host.managerReleaseCalls)
                    assertEquals(0, host.managerSetHostCalls)
                    host.failManagerQueryWithPointer = false
                    host.failSetHost = true
                    assertFailsWith<Exception> { ref.tryInitializeReferenceTracker() }
                    assertFalse(ref.hasReferenceTracker)
                    assertEquals(2, host.managerReleaseCalls)
                    assertEquals(0, host.trackerConnectCalls)
                    host.failSetHost = false
                    host.onConnect = { host.notifyEndOfReferenceTrackingOnThread() }
                    assertTrue(ref.tryInitializeReferenceTracker())
                    assertEquals(2, host.managerSetHostCalls)
                    assertEquals(0, host.trackerDisconnectCalls)
                }
                assertEquals(1, host.trackerDisconnectCalls)
                host.releaseDisconnectedReferenceSources()
                assertEquals(1, host.objectReleaseCalls)
            }
        }
    }

    @Test
    fun retirement_continuations_bound_reentrant_releases_and_shutdown_invalidates_stale_dispatch() {
        RuntimeScope.initializeSingleThreaded().use {
            val current = Context.getContextToken()
            val key = PlatformAbi.pointerKey(current)
            val queue = ArrayDeque<() -> Unit>()
            val batch = DeferredContextActions.BATCH_SIZE
            val released = mutableListOf<Int>()
            repeat(batch * 2) { index ->
                DeferredContextActions.enqueue(key) {
                    released.add(index)
                    if (index == 0) {
                        DeferredContextActions.enqueue(key) { released.add(batch * 2) }
                        DeferredContextActions.drainReady(current, reportFailure = false)
                    }
                }
            }
            ReferenceTrackerManager.afterContentRetired { queue.addLast(it); true }
            val firstTurn = released.size
            assertTrue(firstTurn in 1..batch)
            DeferredContextActions.drainReady(current, reportFailure = false)
            assertEquals(firstTurn, released.size)
            queue.removeFirst()()
            assertTrue(released.size - firstTurn in 1..batch)
            val stale = queue.removeFirst()
            drainDeferredComReleasesForCurrentContext()
            assertEquals((0..batch * 2).toList(), released)
            DeferredContextActions.enqueue(key) { released.add(-1) }
            stale()
            assertEquals(batch * 2, released.last())
            drainDeferredComReleasesForCurrentContext()
            assertEquals(-1, released.last())
            assertTrue(queue.isEmpty())
        }
    }

    @Test
    fun retirement_yields_after_a_slow_release_and_flush_still_finishes_the_fifo() {
        RuntimeScope.initializeSingleThreaded().use {
            val key = PlatformAbi.pointerKey(Context.getContextToken())
            val queue = ArrayDeque<() -> Unit>()
            val released = mutableListOf<Int>()
            DeferredContextActions.enqueue(key) {
                released += 1
                val start = kotlin.time.TimeSource.Monotonic.markNow()
                while (start.elapsedNow().inWholeMilliseconds <= DeferredContextActions.TURN_MILLIS) {
                    // Model a slow synchronous COM call on this apartment.
                }
            }
            DeferredContextActions.enqueue(key) { released += 2 }
            DeferredContextActions.enqueue(key) { released += 3 }
            DeferredContextActions.drainCurrentContext { queue.addLast(it); true }
            assertEquals(listOf(1), released)
            val pending = queue.single()
            drainDeferredComReleasesForCurrentContext()
            pending()
            assertEquals(listOf(1, 2, 3), released)
        }
    }

    @Test
    fun a_new_retirement_can_replace_a_dropped_turn_without_releasing_the_same_owner_twice() {
        RuntimeScope.initializeSingleThreaded().use {
            val current = Context.getContextToken()
            val key = PlatformAbi.pointerKey(current)
            val queue = ArrayDeque<() -> Unit>()
            val released = mutableListOf<Int>()
            val count = DeferredContextActions.BATCH_SIZE * 2 + 1
            repeat(count) { i -> DeferredContextActions.enqueue(key) { released += i } }
            DeferredContextActions.drainCurrentContext { queue.addLast(it); true }
            val dropped = queue.removeFirst()
            val first = released.size
            assertTrue(first in 1..DeferredContextActions.BATCH_SIZE)
            kotlinx.coroutines.runBlocking { kotlinx.coroutines.delay(DeferredContextActions.DISPATCH_GRACE_MILLIS + 5) }
            DeferredContextActions.drainReady(current, reportFailure = false)
            assertEquals(first, released.size)
            DeferredContextActions.drainCurrentContext { queue.addLast(it); true }
            val second = released.size
            assertTrue(second - first in 1..DeferredContextActions.BATCH_SIZE)
            assertEquals(1, queue.size)
            dropped()
            assertEquals(second, released.size)
            while (queue.isNotEmpty()) queue.removeFirst()()
            assertEquals((0 until count).toList(), released)
        }
    }

    @Test
    fun rejected_and_inline_continuations_flush_the_remaining_owners_even_on_release_failure() {
        RuntimeScope.initializeSingleThreaded().use {
            val key = PlatformAbi.pointerKey(Context.getContextToken())
            for (synchronous in listOf(false, true)) {
                var released = 0
                val count = DeferredContextActions.BATCH_SIZE * 3
                repeat(count) { index ->
                    DeferredContextActions.enqueue(key) {
                        released++
                        if (index == 0) error("release")
                    }
                }
                var posts = 0
                assertFailsWith<IllegalStateException> {
                    DeferredContextActions.drainCurrentContext { callback ->
                        posts++
                        if (synchronous) callback()
                        synchronous
                    }
                }
                assertEquals(1, posts)
                assertEquals(count, released)
            }
        }
    }

    @Test
    fun a_nested_apartment_flush_cannot_take_work_from_a_replacement_queue_or_another_context() {
        // Synthetic context keys are never dereferenced.
        val current = RawAddress(0x41100L)
        val other = RawAddress(0x41200L)
        val key = PlatformAbi.pointerKey(current)
        val order = mutableListOf<Int>()
        DeferredContextActions.enqueue(key) {
            order += 1
            DeferredContextActions.drainReady(current, reportFailure = true)
            DeferredContextActions.enqueue(key) { order += 4 }
        }
        DeferredContextActions.enqueue(PlatformAbi.pointerKey(other)) { order += 3 }
        DeferredContextActions.enqueue(key) { order += 2 }
        DeferredContextActions.drainReady(current, reportFailure = true)
        assertEquals(listOf(1, 2), order)
        DeferredContextActions.drainReady(other, reportFailure = true)
        DeferredContextActions.drainReady(current, reportFailure = true)
        assertEquals(listOf(1, 2, 3, 4), order)
    }

    @Test
    fun early_host_walk_delays_one_review_without_accumulating_or_rewarding_a_failed_walk() {
        RuntimeScope.initializeSingleThreaded().use {
            FakeReferenceTrackerHost.create().use { host ->
                val ref = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)
                assertTrue(ref.tryInitializeReferenceTracker())
                val capacity = ReferenceTrackerManager.GRAPH_GROWTH_BUDGET
                val targets = List(capacity + capacity / 2) { ManagedComHostState.Standalone {} }
                try {
                    // The host can walk even when there is no pressure. Multiple such
                    // requests must never disable the fallback if the host goes quiet.
                    repeat(2) { ReferenceTrackerManager.collect() }
                    for (i in 0 until targets.lastIndex) targets[i].addTrackerReference()
                    ReferenceTrackerManager.afterContentRetired()
                    assertEquals(2, host.managerTrackingStartedCalls)
                    targets.last().addTrackerReference()
                    ReferenceTrackerManager.afterContentRetired()
                    assertEquals(3, host.managerTrackingCompletedCalls)

                    targets.forEach { it.releaseTrackerReference() }
                    host.failTrackingStarted = true
                    assertFailsWith<Exception> { ReferenceTrackerManager.collect() }
                    host.failTrackingStarted = false
                    for (i in 0 until capacity) targets[i].addTrackerReference()
                    ReferenceTrackerManager.afterContentRetired()
                    assertEquals(5, host.managerTrackingStartedCalls)
                    assertEquals(4, host.managerTrackingCompletedCalls)
                } finally {
                    for (target in targets) {
                        if (target.currentTrackerReferenceCount() != 0) target.releaseTrackerReference()
                        target.releaseBaselineReference()
                    }
                    ref.close()
                    host.releaseDisconnectedReferenceSources()
                }
            }
        }
    }

    @Test
    fun retirement_uses_final_xaml_pegs_but_host_requests_always_run_the_collection_protocol() {
        FakeReferenceTrackerHost.create().use { host ->
            val ref = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)
            assertTrue(ref.tryInitializeReferenceTracker())
            var unpins = 0
            val witness = ManagedComHostState.Standalone({}, object : ManagedComRootReference {
                override val trackerPinMayBeSoleRoot: Boolean get() = false
                override fun tryPin(knownManagedValue: Any?) = true
                override fun unpin() { unpins++ }
            })
            var candidateUnpins = 0
            val candidate = ManagedComHostState.Standalone({}, object : ManagedComRootReference {
                override fun tryPin(knownManagedValue: Any?) = true
                override fun unpin() { candidateUnpins++ }
            })
            val budget = ReferenceTrackerManager.GRAPH_GROWTH_BUDGET
            val pressure = List(budget + budget / 2) { ManagedComHostState.Standalone {} }
            try {
                witness.addTrackerReference()
                candidate.addTrackerReference()
                pressure.forEach { it.addTrackerReference() }
                host.onFindTargetsCompleted = { candidate.setTrackerPeg(true) }
                ReferenceTrackerManager.afterContentRetired()
                assertEquals(1, host.managerTrackingCompletedCalls)
                assertEquals(0, unpins)
                assertEquals(0, candidateUnpins)
                host.onFindTargetsCompleted = null
                ReferenceTrackerManager.collect()
                assertEquals(1, unpins)
                pressure.forEach { it.releaseTrackerReference() }
                ReferenceTrackerManager.collect()
                assertEquals(2, unpins)
                candidate.setTrackerPeg(false)
                pressure.forEach { it.addTrackerReference() }
                ReferenceTrackerManager.afterContentRetired()
                assertEquals(2, unpins)
                assertEquals(1, candidateUnpins)
                assertEquals(4, host.managerTrackingCompletedCalls)
            } finally {
                host.onFindTargetsCompleted = null
                for (item in pressure + witness + candidate) {
                    if (item.currentTrackerReferenceCount() > 0) item.releaseTrackerReference()
                    item.releaseBaselineReference()
                }
                ref.close()
                host.releaseDisconnectedReferenceSources()
            }
        }
    }

    @Test
    fun only_outstanding_graph_growth_after_dispatched_retirement_requests_an_extra_walk() {
        RuntimeScope.initializeSingleThreaded().use {
            FakeReferenceTrackerHost.create().use { host ->
                val ref = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)
                assertTrue(ref.tryInitializeReferenceTracker())
                val queue = mutableListOf<() -> Unit>()
                val content = WinUIXamlContentHost({ null }, { _: Any -> }, { queue += it; true })
                val capacity = ReferenceTrackerManager.GRAPH_GROWTH_BUDGET
                val targets = List(capacity + capacity / 2) { ManagedComHostState.Standalone {} }
                try {
                    content.replace { Any() }
                    for (target in targets) {
                        target.addTrackerReference()
                        target.releaseTrackerReference()
                    }
                    content.replace { Any() }
                    queue.removeAt(0)()
                    assertEquals(0, host.managerTrackingStartedCalls)
                    targets.forEach { it.addTrackerReference() }
                    for (accept in listOf(true, false)) {
                        WinUIXamlContentHost({ null }, { _: Any -> }, { if (accept) it(); accept }).use { immediate ->
                            immediate.replace { Any() }
                            immediate.replace { Any() }
                        }
                    }
                    content.replace { Any() }
                    assertEquals(0, host.managerTrackingStartedCalls)
                    queue.removeAt(0)()
                    assertEquals(1, host.managerTrackingCompletedCalls)
                    content.replace { Any() }
                    queue.removeAt(0)()
                    assertEquals(1, host.managerTrackingStartedCalls)
                    // A real host request does not depend on the opportunistic budget.
                    ReferenceTrackerManager.collect()
                    assertEquals(2, host.managerTrackingCompletedCalls)
                    for (target in targets) target.releaseTrackerReference()
                    ReferenceTrackerManager.collect()
                    for (target in targets) target.addTrackerReference()
                    host.failTrackingStarted = true
                    content.replace { Any() }
                    queue.removeAt(0)()
                    assertEquals(4, host.managerTrackingStartedCalls)
                    assertEquals(3, host.managerTrackingCompletedCalls)
                    assertTrue(ReferenceTrackerManager.isGlobalPeggingEnabled)
                    assertFalse(ReferenceTrackerManager.isCollecting)
                    assertFailsWith<Exception> { ReferenceTrackerManager.collect() }
                    host.failTrackingStarted = false
                    for (target in targets) target.releaseTrackerReference()
                    ReferenceTrackerManager.collect()
                    for (target in targets) target.addTrackerReference()
                    host.failFindTrackerTargetsCompleted = true
                    content.replace { Any() }
                    queue.removeAt(0)()
                    assertEquals(7, host.managerTrackingStartedCalls)
                    assertEquals(5, host.managerTrackingCompletedCalls)
                    assertTrue(ReferenceTrackerManager.isGlobalPeggingEnabled)
                    assertFalse(ReferenceTrackerManager.isCollecting)
                } finally {
                    content.close()
                    for (target in targets) {
                        if (target.currentTrackerReferenceCount() != 0) target.releaseTrackerReference()
                        target.releaseBaselineReference()
                    }
                    ref.close()
                    host.releaseDisconnectedReferenceSources()
                }
            }
        }
    }

    @Test
    fun thread_disconnect_may_close_the_last_owner_reentrantly() {
        RuntimeScope.initializeSingleThreaded().use {
            FakeReferenceTrackerHost.create().use { host ->
                val reference = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)
                assertTrue(reference.tryInitializeReferenceTracker())
                host.onDisconnect = { reference.close() }
                assertEquals(KnownHResults.S_OK.value, host.notifyEndOfReferenceTrackingOnThread())
                assertEquals(1, host.trackerDisconnectCalls)
                assertEquals(0, host.objectReleaseCalls)
                host.releaseDisconnectedReferenceSources()
                assertEquals(1, host.objectReleaseCalls)
                assertEquals(2, host.trackerReleaseFromSourceCalls)
            }
        }
    }

    @Test
    fun manager_host_transfers_an_external_tracker_target_without_an_extra_reference_pair() {
        FakeReferenceTrackerHost.create().use { host ->
            IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable).use { reference ->
                assertTrue(reference.tryInitializeReferenceTracker())
                var fail = false
                host.tearOffSource(IID.IReferenceTrackerTarget) { fail }.use { source ->
                    PlatformAbi.confinedScope().use { scope ->
                        val out = PlatformAbi.allocatePointerSlot(scope)
                        fun resolve() = ComVtableInvoker.invokeArgs(
                            host.referenceTrackerHostPointer.asRawComPtr(),
                            ReferenceTrackerHostVftblSlots.GetTrackerTarget,
                            source.borrowCachedInterfacePointer(IID.IInspectable),
                            out,
                        )
                        val adds = host.objectAddRefCalls
                        val releases = host.objectReleaseCalls
                        assertEquals(KnownHResults.S_OK.value, resolve())
                        assertEquals(host.objectPointer, PlatformAbi.readPointer(out))
                        WinRTPlatformApi.releaseRaw(host.objectPointer)
                        assertEquals(adds + 1, host.objectAddRefCalls)
                        assertEquals(releases + 1, host.objectReleaseCalls)
                        fail = true
                        assertEquals(KnownHResults.E_FAIL.value, resolve())
                        assertEquals(RawAddress.Null, PlatformAbi.readPointer(out))
                        assertEquals(releases + 1, host.objectReleaseCalls)
                    }
                }
            }
        }
    }

    @Test
    fun manager_host_walks_live_tracker_and_maps_managed_ccw_target() {
        FakeReferenceTrackerHost.create().use { host ->
            val reference = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)
            assertTrue(reference.tryInitializeReferenceTracker())

            assertEquals(KnownHResults.S_OK.value, host.disconnectUnusedReferenceSources())
            assertEquals(1, host.managerTrackingStartedCalls)
            assertEquals(1, host.trackerFindTargetsCalls)
            assertEquals(1, host.managerFindTargetsCompletedCalls)
            assertEquals(1, host.managerTrackingCompletedCalls)

            val value = Any()
            ComWrappersSupport.createCCWForObject(value, IID.IUnknown).use { ccw ->
                PlatformAbi.confinedScope().use { scope ->
                    val targetOut = PlatformAbi.allocatePointerSlot(scope)
                    assertEquals(
                        KnownHResults.S_OK.value,
                        ComVtableInvoker.invokeArgs(
                            host.referenceTrackerHostPointer.asRawComPtr(),
                            ReferenceTrackerHostVftblSlots.GetTrackerTarget,
                            ccw.pointer,
                            targetOut,
                        ),
                    )
                    val target = PlatformAbi.readPointer(targetOut)
                    assertNotEquals(PlatformAbi.nullPointer, target)
                    assertTrue(platformTryWinRTProjectionInboundBinding(target.value)?.get() === value)
                    WinRTPlatformApi.releaseRaw(target)
                }
            }

            reference.close()
        }
    }

    @Test
    fun manager_host_completes_tracking_when_target_completion_fails() {
        FakeReferenceTrackerHost.create().use { host ->
            val reference = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)
            assertTrue(reference.tryInitializeReferenceTracker())
            host.failFindTrackerTargetsCompleted = true

            val source = checkNotNull(reference.comPtr.getOrCreateTrackerSourceReference().get())
            val target = Any()
            ComWrappersSupport.createCCWForObject(target, IID.IUnknown).use { ccw ->
                host.foundTarget = ccw.pointer.asRawAddress()
                var published = false
                host.onFindTargetsCompleted = { published = source.firstTarget === target }
                assertTrue(host.disconnectUnusedReferenceSources() < 0)
                assertTrue(published)
                assertNull(source.firstTarget)
                host.foundTarget = null
            }
            assertEquals(1, host.managerFindTargetsCompletedCalls)
            assertEquals(1, host.managerTrackingCompletedCalls)

            reference.close()
        }
    }

    internal class FakeReferenceTrackerHost private constructor(
        private val scope: NativeScope,
        private val callbacks: List<NativeCallbackHandle>,
        val objectPointer: RawAddress,
        private val trackerPointer: RawAddress,
        private val managerPointer: RawAddress,
    ) : AutoCloseable {
        var referenceTrackerHostPointer: RawAddress = PlatformAbi.nullPointer
            private set
        var objectAddRefCalls: Int = 0
            private set
        var objectReleaseCalls: Int = 0
            private set
        var releasedInsideWalk: Boolean = false
            private set
        var trackerReleaseCalls: Int = 0
            private set
        var trackerQueries: Int = 0
            private set
        var trackerAddRefFromSourceCalls: Int = 0
            private set
        var trackerReleaseFromSourceCalls: Int = 0
            private set
        var trackerConnectCalls: Int = 0
            private set
        var trackerDisconnectCalls: Int = 0
            private set
        var trackerFindTargetsCalls: Int = 0
            private set
        var managerSetHostCalls: Int = 0
            private set
        var managerReleaseCalls: Int = 0
            private set
        var managerTrackingStartedCalls: Int = 0
            private set
        var managerFindTargetsCompletedCalls: Int = 0
            private set
        var managerTrackingCompletedCalls: Int = 0
            private set
        var failTrackingStarted: Boolean = false
        var failFindTrackerTargetsCompleted: Boolean = false
        var failConnect: Boolean = false
        var failSetHost: Boolean = false
        var failManagerQueryWithPointer: Boolean = false
        var onInspectableQuery: (() -> Unit)? = null
        var onConnect: (() -> Unit)? = null
        var failDisconnect: Boolean = false
        var foundTarget: RawAddress? = null
        var forcedQueryHResult: Int? = null
        var forcedQueryOutput: RawAddress? = null
        var releaseDisconnectedOnDisconnect: Boolean = false
        var onDisconnect: (() -> Unit)? = null
        var onReferenceTrackingStarted: (() -> Unit)? = null
        var onFindTargetsCompleted: (() -> Unit)? = null

        fun notifyEndOfReferenceTrackingOnThread(): Int = ComVtableInvoker.invoke(
            referenceTrackerHostPointer.asRawComPtr(),
            ReferenceTrackerHostVftblSlots.NotifyEndOfReferenceTrackingOnThread,
        )

        fun disconnectUnusedReferenceSources(): Int = ComVtableInvoker.invokeArgs(
            referenceTrackerHostPointer.asRawComPtr(),
            ReferenceTrackerHostVftblSlots.DisconnectUnusedReferenceSources,
            0,
        )

        fun releaseDisconnectedReferenceSources() {
            assertEquals(
                KnownHResults.S_OK.value,
                ComVtableInvoker.invoke(
                    referenceTrackerHostPointer.asRawComPtr(),
                    ReferenceTrackerHostVftblSlots.ReleaseDisconnectedReferenceSources,
                ),
            )
        }

        override fun close() {
            ReferenceTrackerManager.clearForTests()
            if (!PlatformAbi.isNull(referenceTrackerHostPointer)) {
                WinRTPlatformApi.releaseRaw(referenceTrackerHostPointer)
                referenceTrackerHostPointer = PlatformAbi.nullPointer
            }
            callbacks.asReversed().forEach(NativeCallbackHandle::close)
            scope.close()
        }

        private fun queryInterface(args: List<Any?>): Int {
            forcedQueryHResult?.let { hr ->
                forcedQueryOutput?.let { PlatformAbi.writePointer(args[2] as RawAddress, it) }
                return hr
            }
            val iidPointer = args[1] as RawAddress
            val resultPointer = args[2] as RawAddress
            val iid = PlatformAbi.readGuid(iidPointer)
            val resolved = when (iid) {
                IID.IUnknown -> when {
                    PlatformAbi.samePointer(args[0] as RawAddress, managerPointer) -> managerPointer
                    else -> objectPointer
                }

                IID.IInspectable -> objectPointer.also { onInspectableQuery?.invoke() }

                IID.IReferenceTracker -> trackerPointer.also { trackerQueries++ }
                IID.IReferenceTrackerManager -> managerPointer
                else -> PlatformAbi.nullPointer
            }
            PlatformAbi.writePointer(resultPointer, resolved)
            return if (PlatformAbi.isNull(resolved)) {
                KnownHResults.E_NOINTERFACE.value
            } else {
                KnownHResults.S_OK.value
            }
        }

        private fun addRef(args: List<Any?>): Int {
            val thisPointer = args.single() as RawAddress
            if (PlatformAbi.samePointer(thisPointer, objectPointer)) {
                objectAddRefCalls++
            }
            return 2
        }

        private fun release(args: List<Any?>): Int {
            val thisPointer = args.single() as RawAddress
            if (PlatformAbi.samePointer(thisPointer, objectPointer)) {
                if (ReferenceTrackerManager.isCollecting) releasedInsideWalk = true
                objectReleaseCalls++
            } else if (PlatformAbi.samePointer(thisPointer, trackerPointer)) {
                trackerReleaseCalls++
            } else if (PlatformAbi.samePointer(thisPointer, managerPointer)) {
                managerReleaseCalls++
            }
            return 1
        }

        private fun connectFromTrackerSource(args: List<Any?>): Int {
            args.single()
            trackerConnectCalls++
            onConnect?.invoke()
            if (failConnect) return KnownHResults.E_FAIL.value
            return KnownHResults.S_OK.value
        }

        private fun disconnectFromTrackerSource(args: List<Any?>): Int {
            args.single()
            trackerDisconnectCalls++
            onDisconnect?.invoke()
            if (releaseDisconnectedOnDisconnect) {
                releaseDisconnectedReferenceSources()
            }
            if (failDisconnect) return KnownHResults.E_FAIL.value
            return KnownHResults.S_OK.value
        }

        private fun findTrackerTargets(args: List<Any?>): Int {
            trackerFindTargetsCalls++
            return ComVtableInvoker.invokeArgs(
                (args[1] as RawAddress).asRawComPtr(),
                FindReferenceTargetsCallbackVftblSlots.FoundTrackerTarget,
                foundTarget ?: objectPointer,
            )
        }

        private fun getReferenceTrackerManager(args: List<Any?>): Int {
            PlatformAbi.writePointer(args[1] as RawAddress, managerPointer)
            if (failManagerQueryWithPointer) return KnownHResults.E_FAIL.value
            return KnownHResults.S_OK.value
        }

        private fun addRefFromTrackerSource(args: List<Any?>): Int {
            args.single()
            trackerAddRefFromSourceCalls++
            return 1
        }

        private fun releaseFromTrackerSource(args: List<Any?>): Int {
            args.single()
            trackerReleaseFromSourceCalls++
            return 1
        }

        private fun referenceTrackingStarted(args: List<Any?>): Int {
            args.single()
            managerTrackingStartedCalls++
            onReferenceTrackingStarted?.invoke()
            return if (failTrackingStarted) KnownHResults.E_FAIL.value else KnownHResults.S_OK.value
        }

        private fun findTrackerTargetsCompleted(args: List<Any?>): Int {
            assertEquals(0, args[1] as Int)
            managerFindTargetsCompletedCalls++
            onFindTargetsCompleted?.invoke()
            return if (failFindTrackerTargetsCompleted) KnownHResults.E_FAIL.value else KnownHResults.S_OK.value
        }

        private fun referenceTrackingCompleted(args: List<Any?>): Int {
            args.single()
            managerTrackingCompletedCalls++
            return KnownHResults.S_OK.value
        }

        private fun setReferenceTrackerHost(args: List<Any?>): Int {
            managerSetHostCalls++
            if (failSetHost) return KnownHResults.E_FAIL.value
            referenceTrackerHostPointer = args[1] as RawAddress
            WinRTPlatformApi.addRefRaw(referenceTrackerHostPointer)
            return KnownHResults.S_OK.value
        }

        companion object {
            fun create(): FakeReferenceTrackerHost {
                val scope = PlatformAbi.confinedScope()
                lateinit var host: FakeReferenceTrackerHost
                val queryInterfaceCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                ) { args -> host.queryInterface(args) }
                val addRefCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer),
                ) { args -> host.addRef(args) }
                val releaseCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer),
                ) { args -> host.release(args) }
                val addRefFromTrackerSourceCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer),
                ) { args -> host.addRefFromTrackerSource(args) }
                val releaseFromTrackerSourceCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer),
                ) { args -> host.releaseFromTrackerSource(args) }
                val connectFromTrackerSourceCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer),
                ) { args -> host.connectFromTrackerSource(args) }
                val disconnectFromTrackerSourceCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer),
                ) { args -> host.disconnectFromTrackerSource(args) }
                val findTrackerTargetsCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                ) { args -> host.findTrackerTargets(args) }
                val getReferenceTrackerManagerCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                ) { args -> host.getReferenceTrackerManager(args) }
                val referenceTrackingStartedCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer),
                ) { args -> host.referenceTrackingStarted(args) }
                val findTrackerTargetsCompletedCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Int32),
                ) { args -> host.findTrackerTargetsCompleted(args) }
                val referenceTrackingCompletedCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer),
                ) { args -> host.referenceTrackingCompleted(args) }
                val setReferenceTrackerHostCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                ) { args -> host.setReferenceTrackerHost(args) }

                val objectVtable = PlatformAbi.allocatePointerArray(scope, 3)
                PlatformAbi.writePointerAt(objectVtable, 0, queryInterfaceCallback.pointer)
                PlatformAbi.writePointerAt(objectVtable, 1, addRefCallback.pointer)
                PlatformAbi.writePointerAt(objectVtable, 2, releaseCallback.pointer)
                val objectMemory = PlatformAbi.allocatePointerSlot(scope)
                PlatformAbi.writePointer(objectMemory, objectVtable)

                val trackerVtable = PlatformAbi.allocatePointerArray(scope, 10)
                PlatformAbi.writePointerAt(trackerVtable, 0, queryInterfaceCallback.pointer)
                PlatformAbi.writePointerAt(trackerVtable, 1, addRefCallback.pointer)
                PlatformAbi.writePointerAt(trackerVtable, 2, releaseCallback.pointer)
                PlatformAbi.writePointerAt(trackerVtable, 3, connectFromTrackerSourceCallback.pointer)
                PlatformAbi.writePointerAt(trackerVtable, 4, disconnectFromTrackerSourceCallback.pointer)
                PlatformAbi.writePointerAt(trackerVtable, 5, findTrackerTargetsCallback.pointer)
                PlatformAbi.writePointerAt(trackerVtable, 6, getReferenceTrackerManagerCallback.pointer)
                PlatformAbi.writePointerAt(trackerVtable, 7, addRefFromTrackerSourceCallback.pointer)
                PlatformAbi.writePointerAt(trackerVtable, 8, releaseFromTrackerSourceCallback.pointer)
                val trackerMemory = PlatformAbi.allocatePointerSlot(scope)
                PlatformAbi.writePointer(trackerMemory, trackerVtable)

                val managerVtable = PlatformAbi.allocatePointerArray(scope, 7)
                PlatformAbi.writePointerAt(managerVtable, 0, queryInterfaceCallback.pointer)
                PlatformAbi.writePointerAt(managerVtable, 1, addRefCallback.pointer)
                PlatformAbi.writePointerAt(managerVtable, 2, releaseCallback.pointer)
                PlatformAbi.writePointerAt(managerVtable, 3, referenceTrackingStartedCallback.pointer)
                PlatformAbi.writePointerAt(managerVtable, 4, findTrackerTargetsCompletedCallback.pointer)
                PlatformAbi.writePointerAt(managerVtable, 5, referenceTrackingCompletedCallback.pointer)
                PlatformAbi.writePointerAt(managerVtable, 6, setReferenceTrackerHostCallback.pointer)
                val managerMemory = PlatformAbi.allocatePointerSlot(scope)
                PlatformAbi.writePointer(managerMemory, managerVtable)

                host = FakeReferenceTrackerHost(
                    scope = scope,
                    callbacks = listOf(
                        queryInterfaceCallback,
                        addRefCallback,
                        releaseCallback,
                        addRefFromTrackerSourceCallback,
                        releaseFromTrackerSourceCallback,
                        connectFromTrackerSourceCallback,
                        disconnectFromTrackerSourceCallback,
                        findTrackerTargetsCallback,
                        getReferenceTrackerManagerCallback,
                        referenceTrackingStartedCallback,
                        findTrackerTargetsCompletedCallback,
                        referenceTrackingCompletedCallback,
                        setReferenceTrackerHostCallback,
                    ),
                    objectPointer = objectMemory,
                    trackerPointer = trackerMemory,
                    managerPointer = managerMemory,
                )
                return host
            }
        }
    }
}

// The receiver closes while its last call still owns a lease. Disconnect runs after
// the ABI method has returned, before the caller can take ownership of the result.
internal fun <T : ComObjectReference> checkOwnedResultOnDisconnect(
    receiverId: Guid,
    wrap: (RawAddress) -> T,
    signature: ComMethodSignature = ComMethodSignatures.HResult_Ptr,
    status: HResult = KnownHResults.S_OK,
    result: WinRTInspectableInterfaceDefinition = WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()),
    extraSlots: List<WinRTInspectableMethodDefinition> = emptyList(),
    writeOnFailure: Boolean = false,
    invoke: (T) -> Unit,
) {
    if (!PlatformRuntime.isWindows) return
    RuntimeScope.initializeMultithreaded().use {
        ReferenceTrackerInteropTest.FakeReferenceTrackerHost.create().use { tracker ->
            tracker.failDisconnect = true
            IInspectableReference(tracker.objectPointer.asRawComPtr(), IID.IInspectable).use { forward ->
                WinRTInspectableComObject(listOf(result)).use { target ->
                    val initial = target.currentReferenceCount()
                    lateinit var receiver: T
                    val method = WinRTInspectableMethodDefinition(signature) { args ->
                        receiver.close()
                        val out = if (status.isSuccess || writeOnFailure) {
                            checkNotNull(target.tryCreateDetachedReference(result.interfaceId))
                        } else RawAddress.Null
                        PlatformAbi.writePointer(args.last() as RawAddress, out)
                        status.value
                    }
                    val definition = WinRTInspectableInterfaceDefinition(receiverId, listOf(method) + extraSlots)
                    WinRTInspectableComObject(listOf(definition)).use { source ->
                        source.setQueryInterfaceForwardTarget(forward)
                        receiver = wrap(checkNotNull(source.tryCreateDetachedReference(receiverId)))
                        receiver.use {
                            assertTrue(it.tryInitializeReferenceTracker())
                            val failure = assertFailsWith<Exception> { invoke(it) }
                            val expected = if (status.isFailure) status else KnownHResults.E_FAIL
                            assertEquals(expected, WinRTExceptionTranslator.hResultFromException(failure))
                            assertEquals(initial, target.currentReferenceCount())
                            assertEquals(1, tracker.trackerDisconnectCalls)
                            if (status.isFailure) {
                                val cleanup = failure.suppressedExceptions.single()
                                assertEquals(KnownHResults.E_FAIL, WinRTExceptionTranslator.hResultFromException(cleanup))
                            }
                        }
                    }
                }
            }
        }
    }
}
