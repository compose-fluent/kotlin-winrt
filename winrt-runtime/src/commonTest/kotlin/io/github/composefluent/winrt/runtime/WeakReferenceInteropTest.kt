package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WeakReferenceInteropTest {

    private fun withPublishedEvent(host: FakeWeakReferenceHost, check: (ComObjectReference) -> Unit) {
        host.createProjectedTarget().nativeObject.use { owner ->
            val state = object : EventSourceState<() -> Unit>(owner.pointer.asRawAddress(), 41) {
                override fun createEventInvoke(): () -> Unit = {}
            }
            state.use {
                EventSourceCache.create(owner, 41, state.getWeakReferenceForCache())
                assertEquals(1, host.weakReferenceOwnedBalance)
                check(owner)
                assertEquals(1, host.targetOwnedBalance)
            }
            assertEquals(0, host.weakReferenceOwnedBalance)
        }
    }

    @Test
    fun second_event_index_discards_expired_publisher_even_with_the_same_owner() {
        FakeWeakReferenceHost.create().use { host ->
            withPublishedEvent(host) { owner ->
                host.targetAlive = false
                assertNull(EventSourceCache.getState(owner, 42) { error("Expired publisher reused") })
                assertEquals(0, host.weakReferenceOwnedBalance)
            }
        }
    }

    @Test
    fun second_event_index_propagates_failed_resolve_and_releases_its_output() {
        FakeWeakReferenceHost.create(resolveResult = KnownHResults.E_FAIL).use { host ->
            withPublishedEvent(host) { owner ->
                val failure = assertFailsWith<WinRTRuntimeException> { EventSourceCache.getState(owner, 42) }
                assertEquals(KnownHResults.E_FAIL, failure.hResult)
                assertEquals(1, host.weakReferenceOwnedBalance)
            }
        }
    }

    @Test
    fun last_event_removed_during_resolve_releases_the_agile_weak_reference_on_return() {
        FakeWeakReferenceHost.create().use { host ->
            host.agileWeakReference = true
            withPublishedEvent(host) { owner ->
                val state = assertNotNull(EventSourceCache.getState(owner, 41)?.get())
                var duringResolve = -1
                host.beforeResolve = {
                    state.close()
                    duringResolve = host.weakReferenceOwnedBalance
                }
                assertNull(EventSourceCache.getState(owner, 42))
                assertEquals(1, duringResolve)
                assertEquals(0, host.weakReferenceOwnedBalance)
            }
        }
    }

    @Test
    fun get_weak_reference_checks_output_and_clears_it_for_a_missing_target() {
        if (!PlatformRuntime.isWindows) return
        val target = ManagedWeakReferenceTarget("weak source ABI")
        ComWrappersSupport.createCCWForObject(target, IID.IWeakReferenceSource).use { source ->
            assertEquals(KnownHResults.E_POINTER.value,
                ComVtableInvoker.invokeArgs(source.pointer, WeakReferenceSourceVftblSlots.GetWeakReference, RawAddress.Null))
            PlatformAbi.confinedScope().use { scope ->
                val out = PlatformAbi.allocatePointerSlot(scope)
                PlatformAbi.writePointer(out, source.pointer.asRawAddress())
                assertEquals(KnownHResults.E_POINTER.value, getManagedWeakReferenceAtAbi(0L, out.value))
                assertEquals(RawAddress.Null, PlatformAbi.readPointer(out))
            }
        }
    }

    @Test
    fun managed_weak_resolve_returns_one_owned_requested_interface_and_clears_misses() {
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        // WinRT.Runtime2/InteropServices/WeakReferences/ManagedWeakReference.cs:
        // Resolve owns its returned requested interface; a failed QI returns no reference.
        val target = ManagedWeakReferenceTarget("resolve requested interface")
        ComWrappersSupport.createCCWForObject(target, IID.IUnknown).use { owner ->
            owner.queryInterface(IID.IWeakReferenceSource).getOrThrow().use { source ->
                assertNotNull(owner.tryGetWeakReference()).use { weak ->
                    fun ownerCount(): UInt {
                        val pointer = owner.pointer.asRawAddress()
                        WinRTPlatformApi.addRefRaw(pointer)
                        return WinRTPlatformApi.releaseRaw(pointer)
                    }
                    val count = ownerCount()
                    assertNotNull(weak.resolve(IID.IWeakReferenceSource)).use { acquired ->
                        assertEquals(source.pointer, acquired.pointer)
                        assertEquals(count + 1u, ownerCount())
                    }
                    assertEquals(count, ownerCount())
                    PlatformAbi.confinedScope().use { scope ->
                        val iid = PlatformAbi.allocateBytes(scope, Guid.BYTE_SIZE.toLong(), 4)
                        PlatformAbi.writeGuid(iid, Guid("8C00EE22-A156-4BB8-A0BE-A0AEF1A30AA7"))
                        val out = PlatformAbi.allocatePointerSlot(scope)
                        PlatformAbi.writePointer(out, owner.pointer.asRawAddress())
                        assertEquals(KnownHResults.E_NOINTERFACE.value,
                            ComVtableInvoker.invokeArgs(weak.pointer, COM_RESOLVE_SLOT, iid, out))
                        assertEquals(RawAddress.Null, PlatformAbi.readPointer(out))
                    }
                    assertEquals(count, ownerCount())
                }
            }
        }
    }

    @Test
    fun resolving_a_weak_native_wrapper_preserves_identity_and_reference_balance() {
        if (!PlatformRuntime.isWindows) return
        // A weak target may itself be a projected wrapper. Use its native identity before
        // considering a managed host, exactly as for an ordinary input marshaler.
        FakeWeakReferenceHost.create().use { host ->
            val target = host.createProjectedTarget()
            try {
                val before = host.targetOwnedBalance
                WeakReferenceReference(createManagedWeakReferencePointer(target)).use { weak ->
                    for (requested in listOf(IID.IInspectable, IID.IUnknown)) {
                        assertNotNull(weak.resolve(requested)).use { owned ->
                            assertEquals(target.nativeObject.pointer, owned.pointer)
                            assertEquals(before + 1, host.targetOwnedBalance)
                        }
                        assertEquals(before, host.targetOwnedBalance)
                    }
                }
            } finally {
                target.nativeObject.close()
            }
        }
    }

    @Test
    fun native_weak_object_owns_its_initial_reference_but_not_the_target() {
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        // IWeakReferenceSourceImpl.GetWeakReference transfers one independently releasable object.
        val weak = weakReferenceAfterTargetScope()
        val pointer = weak.pointer.asRawAddress()
        // Use the public ABI, so this also validates weak objects without a managed host.
        val retained = WinRTPlatformApi.addRefRaw(pointer)
        try {
            assertEquals(2u, retained)
            for (iid in listOf(IID.IUnknown, IID.IWeakReference)) {
                weak.queryInterface(iid).getOrThrow().use { assertTrue(it.sameIdentity(weak)) }
            }
            // A caller can supply a GUID in a packed ABI buffer, even for canonical IUnknown.
            PlatformAbi.confinedScope().use { scope ->
                val bytes = PlatformAbi.allocateBytes(scope, 24, 8)
                val result = PlatformAbi.allocatePointerSlot(scope)
                for (offset in listOf(1L, 4L)) {
                    val iid = PlatformAbi.slice(bytes, offset, Guid.BYTE_SIZE.toLong())
                    PlatformAbi.writeGuid(iid, IID.IUnknown)
                    assertEquals(KnownHResults.S_OK.value, ComVtableInvoker.invokeArgs(weak.pointer, 0, iid, result))
                    val acquired = PlatformAbi.readPointer(result)
                    try {
                        assertEquals(pointer, acquired)
                    } finally {
                        WinRTPlatformApi.releaseRaw(acquired)
                    }
                }
            }
            val unexpected = weak.tryQueryInterface(IID.IInspectable)
            unexpected?.close()
            assertNull(unexpected)
            for (attempt in 1..10) {
                PlatformFinalization.drain()
                val resolved = weak.resolve(IID.IUnknown) ?: break
                resolved.close()
            }
            val unexpectedlyAlive = weak.resolve(IID.IUnknown)
            unexpectedlyAlive?.close()
            assertNull(unexpectedlyAlive)
        } finally {
            weak.close()
            assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
        }
    }

    private fun weakReferenceAfterTargetScope(): WeakReferenceReference {
        val target = ManagedWeakReferenceTarget("weak owner only")
        return ComWrappersSupport.createCCWForObject(target, IID.IInspectable).use { owner ->
            assertNotNull(owner.tryGetWeakReference()).also { weak ->
                assertNotNull(weak.resolve(IID.IUnknown)).use { resolved ->
                    assertTrue(resolved.sameIdentity(owner))
                }
            }
        }
    }

    @Test
    fun event_cache_liveness_probe_releases_owned_output_and_handles_expired_target() {
        // CsWinRT 3 EventSourceCache.GetState/Update resolve and release IUnknown directly.
        FakeWeakReferenceHost.create().use { host ->
            val target = host.createProjectedTarget()
            try {
                assertNotNull(target.nativeObject.tryGetWeakReference()).use { reference ->
                    repeat(3) {
                        assertTrue(reference.isTargetAlive())
                        assertEquals(1, host.targetOwnedBalance)
                    }
                    host.targetAlive = false
                    assertFalse(reference.isTargetAlive())
                    assertEquals(1, host.targetOwnedBalance)
                }
                assertEquals(0, host.weakReferenceOwnedBalance)
            } finally {
                target.nativeObject.close()
            }
            assertEquals(0, host.targetOwnedBalance)
        }
    }

    @Test
    fun identity_comparison_resolves_native_unknown_without_reprojecting_a_wrapper() {
        // CsWinRT EventSourceCache probes the native weak reference directly.
        FakeWeakReferenceHost.create().use { host ->
            val original = host.createProjectedTarget()
            val weak = WeakReference(original)
            original.nativeObject.close()
            val current = host.createProjectedTarget()
            try {
                assertTrue(weak.matchesTarget(current))
                host.targetAlive = false
                assertFalse(weak.matchesTarget(current))
            } finally {
                weak.setTarget(null)
                current.nativeObject.close()
            }
        }
    }

    @Test
    fun embedded_weak_reference_reuse_respects_cache_retirement() {
        FakeWeakReferenceHost.create().use { host ->
            val target = host.createEmbeddedTarget()
            try {
                val first = assertNotNull(WeakReferenceInterop.tryCreateNativeWeakReference(target))
                assertSame(first, WeakReferenceInterop.tryCreateNativeWeakReference(target))
                ComWrappersSupport.clearRuntimeCache()
                val second = assertNotNull(WeakReferenceInterop.tryCreateNativeWeakReference(target))
                assertTrue(first !== second)
                assertSame(second, WeakReferenceInterop.tryCreateNativeWeakReference(target))
                first.nativeObject.close()
                second.nativeObject.close()
            } finally {
                target.closeFusedEmbeddedIfUnpublished()
            }
        }
    }

    @Test
    fun repeated_constructors_share_the_weak_rcw_but_retarget_independently() {
        FakeWeakReferenceHost.create().use { host ->
            val target = host.createProjectedTarget()
            try {
                val first = WeakReference(target)
                val second = WeakReference(target)
                first.setTarget(null)
                assertNull(first.tryGetTarget())
                assertSame(target, second.tryGetTarget())
                assertTrue(second.matchesTarget(target))
                assertEquals(1, host.weakReferenceOwnedBalance)
                assertEquals(1, host.weakReferenceQueryInterfaceCalls)
                second.setTarget(null)
            } finally {
                target.nativeObject.close()
            }
        }
    }

    @Test
    fun set_target_preserves_shared_native_weak_reference_ownership() {
        // CsWinRT WeakReference.SetTarget replaces its shared IWeakReference RCW field.
        // It must not dispose the RCW while another managed owner still holds it.
        FakeWeakReferenceHost.create().use(::retargetWithSharedNativeOwner)
    }

    private fun retargetWithSharedNativeOwner(host: FakeWeakReferenceHost) {
        val target = host.createProjectedTarget()
        var replacement: ProjectedWeakReferenceTarget? = null
        var weakReference: WeakReference<ProjectedWeakReferenceTarget>? = null
        try {
            replacement = host.createProjectedTarget()
            val retained = assertNotNull(WeakReferenceInterop.tryCreateNativeWeakReference(target))
            weakReference = WeakReference(target)
            weakReference.setTarget(replacement)
            weakReference.setTarget(null)

            assertEquals(1, host.weakReferenceOwnedBalance)
            // Only the initial cache miss needs the balanced canonical IUnknown QI.
            assertEquals(1, host.weakReferenceQueryInterfaceCalls)
            ComWrappersSupport.registerRuntimeClassWrapper(target, target.nativeObject)
            assertTrue(WeakReferenceInterop.resolveNativeWeakReference(retained) === target)
        } finally {
            weakReference?.setTarget(null)
            replacement?.nativeObject?.close()
            target.nativeObject.close()
        }
    }

    @Test
    fun expired_managed_only_reference_can_acquire_a_native_fallback_on_retarget() {
        if (!PlatformRuntime.isWindows) return
        // As with CsWinRT WeakReference.SetTarget, the new target supplies its own weak COM source.
        fun newManagedWeak(): Pair<WeakReference<Any>, PlatformManagedWeakReference<Any>> {
            val target = Any()
            return WeakReference(target) to PlatformManagedWeakReference(target)
        }
        fun replaceTarget(weak: WeakReference<Any>, host: FakeWeakReferenceHost): PlatformManagedWeakReference<ProjectedWeakReferenceTarget> {
            val target = host.createProjectedTarget()
            weak.setTarget(target)
            return PlatformManagedWeakReference(target)
        }
        val (weak, first) = newManagedWeak()
        repeat(10) { PlatformFinalization.drain() }
        assertNull(first.get())
        repeat(2) { assertNull(weak.tryGetTarget()) }
        FakeWeakReferenceHost.create().use { host ->
            val second = replaceTarget(weak, host)
            repeat(10) { PlatformFinalization.drain() }
            assertNull(second.get())
            val projection = host.createProjectedTarget()
            try {
                ComWrappersSupport.registerRuntimeClassWrapper(projection, projection.nativeObject)
                assertTrue(weak.tryGetTarget() === projection)
            } finally {
                weak.setTarget(null)
                projection.nativeObject.close()
            }
        }
    }

    @Test
    fun reentrant_native_resolve_keeps_the_replacement_target() {
        if (!PlatformRuntime.isWindows) return
        FakeWeakReferenceHost.create().use { host ->
            val (weak, observed) = weakOwnerWithoutManagedTarget(host)
            repeat(10) { PlatformFinalization.drain() }
            assertNull(observed.get())
            val projection = host.createProjectedTarget()
            try {
                ComWrappersSupport.registerRuntimeClassWrapper(projection, projection.nativeObject)
                val replacement = Any()
                host.beforeResolve = { weak.setTarget(replacement) }
                assertTrue(weak.tryGetTarget() === projection)
                assertTrue(weak.tryGetTarget() === replacement)
            } finally {
                host.beforeResolve = null
                weak.setTarget(null)
                projection.nativeObject.close()
            }
        }
    }

    private fun weakOwnerWithoutManagedTarget(host: FakeWeakReferenceHost):
        Pair<WeakReference<Any>, PlatformManagedWeakReference<ProjectedWeakReferenceTarget>> {
        val target = host.createProjectedTarget()
        return WeakReference<Any>(target) to PlatformManagedWeakReference(target)
    }


    @Test
    fun failed_native_weak_reference_source_releases_written_owned_output() {
        // CsWinRT IWeakReferenceSourceMethods.GetWeakReference finally DisposeAbi
        // covers a non-null ABI out even when the source returns a failed HRESULT.
        FakeWeakReferenceHost.create(getWeakReferenceResult = KnownHResults.E_FAIL).use { host ->
            host.agileTarget = true
            val target = host.createProjectedTarget()
            try {
                assertTrue(target.nativeObject.comPtr.canUseScopedQueryInterfaceLease)
                val original = Any()
                val weak = WeakReference(original)
                val projectedFailure = assertFailsWith<WinRTRuntimeException> { weak.setTarget(target) }
                assertTrue(weak.tryGetTarget() === original)
                assertEquals(KnownHResults.E_FAIL, projectedFailure.hResult)
                assertEquals(0, host.weakReferenceOwnedBalance)
                assertEquals(1, host.weakReferenceReleaseCalls)
                assertEquals(0, host.weakReferenceQueryInterfaceCalls)

                val exclusiveFailure = assertFailsWith<WinRTRuntimeException> {
                    withPublishedEvent(host) { error("A failed getter cannot publish an event") }
                }
                assertEquals(KnownHResults.E_FAIL, exclusiveFailure.hResult)
                assertEquals(0, host.weakReferenceOwnedBalance)
                assertEquals(2, host.weakReferenceReleaseCalls)
            } finally {
                target.nativeObject.close()
            }
            // Host.close verifies both target and weak owners are gone before callbacks free.
        }
    }

    @Test
    fun failed_native_weak_reference_resolve_releases_written_owned_output() {
        // CsWinRT's current Resolve starts its DisposeAbi finally after ThrowForHR. Keep
        // GetWeakReference's cleared owned-output contract when native Resolve writes +1 then fails.
        FakeWeakReferenceHost.create(resolveResult = KnownHResults.E_FAIL).use(::checkFailedWeakResolve)
    }

    private fun checkFailedWeakResolve(host: FakeWeakReferenceHost) {
        val target = host.createProjectedTarget()
        var exclusive: WeakReferenceReference? = null
        try {
            // The fixture baseline and this live projected target each own one reference.
            assertEquals(1, host.targetOwnedBalance)
            val sharedReference = assertNotNull(WeakReferenceInterop.tryCreateNativeWeakReference(target))
            val sharedFailure = assertFailsWith<WinRTRuntimeException> {
                WeakReferenceInterop.resolveNativeWeakReference(sharedReference)
            }
            assertEquals(KnownHResults.E_FAIL, sharedFailure.hResult)
            assertEquals(1, host.targetOwnedBalance)

            val exclusiveReference = assertNotNull(target.nativeObject.tryGetWeakReference())
            exclusive = exclusiveReference
            assertEquals(2, host.weakReferenceOwnedBalance)
            val exclusiveFailure = assertFailsWith<WinRTRuntimeException> {
                exclusiveReference.resolve(IID.IUnknown)
            }
            assertEquals(KnownHResults.E_FAIL, exclusiveFailure.hResult)
            assertEquals(1, host.targetOwnedBalance)
            val probeFailure = assertFailsWith<WinRTRuntimeException> {
                exclusiveReference.isTargetAlive()
            }
            assertEquals(KnownHResults.E_FAIL, probeFailure.hResult)
            assertEquals(1, host.targetOwnedBalance)
        } finally {
            exclusive?.close()
            target.nativeObject.close()
        }
        assertEquals(0, host.targetOwnedBalance)
    }

    @Test
    fun resolved_unknown_without_inspectable_or_cached_projection_releases_its_reference() {
        // IWeakReference.Resolve(IUnknown) guarantees three vtable slots. A cold
        // target can decline IInspectable, even when its weak source is available.
        FakeWeakReferenceHost.create().use { host ->
            host.supportsInspectable = false
            val target = host.createProjectedTarget()
            try {
                val weak = assertNotNull(WeakReferenceInterop.tryCreateNativeWeakReference(target))
                assertNull(WeakReferenceInterop.resolveNativeWeakReference(weak))
                assertEquals(1, host.targetOwnedBalance)
                host.targetAlive = false
                assertNull(WeakReferenceInterop.resolveNativeWeakReference(weak))
                assertEquals(1, host.targetOwnedBalance)
                weak.nativeObject.close()
            } finally {
                target.nativeObject.close()
            }
        }
    }

    @Test
    fun weak_getter_balances_the_output_when_reentrant_receiver_cleanup_throws() {
        if (!PlatformRuntime.isWindows) return
        for (hr in listOf(KnownHResults.S_OK, KnownHResults.E_FAIL)) {
            FakeWeakReferenceHost.create(getWeakReferenceResult = hr).use { host ->
                host.createProjectedTarget().nativeObject.use { target ->
                    val cleanupFailure = IllegalStateException("weak source cleanup")
                    val lifetime = WinRTNativeObjectLifetime.create(target.comPtr.acquireOwnedPointer()) { throw cleanupFailure }
                    val receiver = lifetime.use {
                        IUnknownReference(ComPtr.create(
                            target.comPtr.acquireOwnedPointer(), IID.IUnknown, nativeObjectLifetime = it,
                        ))
                    }
                    host.beforeGetWeakReference = receiver::close
                    if (hr == KnownHResults.S_OK) {
                        assertSame(cleanupFailure, assertFailsWith<IllegalStateException> { receiver.tryGetProjectedWeakReference() })
                    } else {
                        val failure = assertFailsWith<WinRTRuntimeException> { receiver.tryGetProjectedWeakReference() }
                        assertEquals(hr, failure.hResult)
                        assertTrue(cleanupFailure in failure.suppressedExceptions)
                    }
                    assertEquals(0, host.weakReferenceOwnedBalance)
                    assertEquals(0, host.weakReferenceQueryInterfaceCalls)
                }
            }
        }
    }

    @Test
    fun resolve_balances_the_target_when_reentrant_receiver_cleanup_throws() {
        if (!PlatformRuntime.isWindows) return
        for (hr in listOf(KnownHResults.S_OK, KnownHResults.E_FAIL)) {
            FakeWeakReferenceHost.create(resolveResult = hr).use { host ->
                host.createProjectedTarget().nativeObject.use { target ->
                    assertNotNull(target.tryGetWeakReference()).use { weak ->
                        val cleanupFailure = IllegalStateException("weak receiver cleanup")
                        val lifetime = WinRTNativeObjectLifetime.create(weak.comPtr.acquireOwnedPointer()) { throw cleanupFailure }
                        val receiver = lifetime.use {
                            WeakReferenceReference(ComPtr.create(
                                weak.comPtr.acquireOwnedPointer(), IID.IWeakReference, nativeObjectLifetime = it,
                            ))
                        }
                        host.beforeResolve = receiver::close
                        if (hr == KnownHResults.S_OK) {
                            assertSame(cleanupFailure, assertFailsWith<IllegalStateException> { receiver.resolve(IID.IUnknown) })
                        } else {
                            val failure = assertFailsWith<WinRTRuntimeException> { receiver.resolve(IID.IUnknown) }
                            assertEquals(hr, failure.hResult)
                            assertSame(cleanupFailure, failure.suppressedExceptions.single())
                        }
                        assertEquals(1, host.targetOwnedBalance)
                    }
                }
            }
        }
    }

    @Test
    fun abandoned_wrapper_releases_current_native_weak_reference_without_retaining_target() {
        FakeWeakReferenceHost.create().use { host ->
            val abandoned = createAbandonedWeakReference(host)

            repeat(10) {
                PlatformFinalization.drain()
                if (
                    abandoned.wrapper.get() == null &&
                    abandoned.target.get() == null &&
                    host.targetOwnedBalance == 0 &&
                    host.weakReferenceOwnedBalance == 0
                ) {
                    return@use
                }
                val pressure = List(128) { ByteArray(1024) }
                assertEquals(128, pressure.size)
            }

            assertNull(abandoned.wrapper.get())
            assertNull(abandoned.target.get())
            assertEquals(0, host.targetOwnedBalance)
            assertEquals(0, host.weakReferenceOwnedBalance)
            assertEquals(host.weakReferenceQueryInterfaceCalls + 1, host.weakReferenceReleaseCalls)
        }
    }

    @Test
    fun native_weak_reference_resolves_ccw_backed_object_identity() {
        if (!PlatformRuntime.isWindows) {
            return
        }
        ComWrappersSupport.clearRegistriesForTests()

        val managed = ManagedWeakReferenceTarget("weak")
        val ccw = ComWrappersSupport.createCCWForObject(managed, IID.IInspectable)
        val target = ProjectedWeakReferenceTarget(
            pointer = ccw.acquireOwnedPointer().asRawAddress(),
            preventReleaseOnDispose = false,
        )

        try {
            val weakReference = WeakReferenceInterop.tryCreateNativeWeakReference(target)
            assertNotNull(weakReference)

            val resolved = WeakReferenceInterop.resolveNativeWeakReference(weakReference) as? IWinRTObject
            assertNotNull(resolved)
            try {
                assertTrue(resolved.nativeObject.sameIdentity(target.nativeObject))
            } finally {
                if (resolved !== target) {
                    resolved.nativeObject.close()
                }
            }
        } finally {
            target.nativeObject.close()
            ccw.close()
        }
    }

    @Test
    fun resolved_managed_weak_reference_owns_target_after_original_reference_closes() {
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        // CsWinRT 3 ManagedWeakReference.Resolve transfers one owned reference to its caller.
        // In particular, ending a borrowed CCW call lease must not release that target.
        val (target, resolved) = resolveWithoutOriginalOwner()
        resolved.use {
            verifyResolvedTarget(target, it)
        }
        repeat(10) {
            PlatformFinalization.drain()
            if (target.get() == null) return
        }
        assertNull(target.get())
    }

    private fun verifyResolvedTarget(
        target: PlatformManagedWeakReference<ManagedWeakReferenceTarget>,
        resolved: IUnknownReference,
    ) {
        // Keep the strong local in a separate frame so it cannot affect the collection check.
        PlatformFinalization.drain()
        val retained = assertNotNull(target.get())
        assertTrue(ComWrappersSupport.findObject(resolved.pointer.asRawAddress(), ManagedWeakReferenceTarget::class) === retained)
        resolved.queryInterface(IID.IInspectable).getOrThrow().close()
    }

    private fun resolveWithoutOriginalOwner(): Pair<PlatformManagedWeakReference<ManagedWeakReferenceTarget>, IUnknownReference> {
        val target = ManagedWeakReferenceTarget("owned resolve")
        val resolved = ComWrappersSupport.createCCWForObject(target, IID.IInspectable).use { original ->
            assertNotNull(original.tryGetWeakReference()).use { weak ->
                assertNotNull(weak.resolve(IID.IUnknown))
            }
        }
        return PlatformManagedWeakReference(target) to resolved
    }

    private data class ManagedWeakReferenceTarget(
        val name: String,
    )

    private class ProjectedWeakReferenceTarget(
        pointer: RawAddress,
        preventReleaseOnDispose: Boolean,
    ) : IWinRTObject {
        override val nativeObject: ComObjectReference = IInspectableReference(
            pointer.asRawComPtr(),
            IID.IInspectable,
            preventReleaseOnDispose = preventReleaseOnDispose,
        )
    }

    private fun createAbandonedWeakReference(host: FakeWeakReferenceHost): AbandonedWeakReference {
        val target = host.createProjectedTarget()
        val wrapper = WeakReference(target)
        return AbandonedWeakReference(
            wrapper = PlatformManagedWeakReference(wrapper),
            target = PlatformManagedWeakReference(target),
        )
    }

    private data class AbandonedWeakReference(
        val wrapper: PlatformManagedWeakReference<WeakReference<ProjectedWeakReferenceTarget>>,
        val target: PlatformManagedWeakReference<ProjectedWeakReferenceTarget>,
    )

    @OptIn(ExperimentalAtomicApi::class)
    private class FakeWeakReferenceHost private constructor(
        private val scope: NativeScope,
        private val callbacks: List<NativeCallbackHandle>,
        private val targetPointer: RawAddress,
        private val weakReferenceSourcePointer: RawAddress,
        private val weakReferencePointer: RawAddress,
        private val getWeakReferenceResult: HResult,
        private val resolveResult: HResult,
    ) : AutoCloseable {
        // The fixture owns one baseline COM reference until it closes. All external
        // owned references and temporary canonical QI references are balanced separately.
        private val targetReferenceCount = AtomicInt(1)
        private val weakReferenceReferenceCount = AtomicInt(1)
        private val weakReferenceReleases = AtomicInt(0)
        private val weakReferenceQueries = AtomicInt(0)
        var targetAlive = true
        var supportsInspectable = true
        var agileWeakReference = false
        var agileTarget = false
        var beforeResolve: (() -> Unit)? = null
        var beforeGetWeakReference: (() -> Unit)? = null

        val weakReferenceReleaseCalls: Int
            get() = weakReferenceReleases.load()

        val weakReferenceQueryInterfaceCalls: Int
            get() = weakReferenceQueries.load()

        val targetOwnedBalance: Int
            get() = targetReferenceCount.load() - 1

        val weakReferenceOwnedBalance: Int
            get() = weakReferenceReferenceCount.load() - 1

        fun createEmbeddedTarget(): WinRTObjectBase<ComObjectReference> {
            agileTarget = true
            agileWeakReference = true
            addRef(listOf(targetPointer))
            return object : WinRTObjectBase<ComObjectReference>(null, null) {
                init { initializeFusedOwner(targetPointer.value, canonical = true) }
            }
        }

        fun createProjectedTarget(): ProjectedWeakReferenceTarget {
            addRef(listOf(targetPointer))
            return ProjectedWeakReferenceTarget(
                pointer = targetPointer,
                preventReleaseOnDispose = false,
            )
        }

        override fun close() {
            for (attempt in 0 until 10) {
                PlatformFinalization.drain()
                if (targetOwnedBalance == 0 && weakReferenceOwnedBalance == 0) break
                val pressure = List(128) { ByteArray(1024) }
                assertEquals(128, pressure.size)
            }
            // Never free callbacks/vtables while any target or shared weak RCW owns them.
            assertEquals(0, targetOwnedBalance, "Target references must be released before their Fake ABI closes.")
            assertEquals(0, weakReferenceOwnedBalance, "Shared native weak RCW must be released before its Fake ABI closes.")
            release(listOf(targetPointer))
            release(listOf(weakReferencePointer)) // Drop only the two fixture baselines.
            callbacks.asReversed().forEach(NativeCallbackHandle::close)
            scope.close()
        }

        private fun queryInterface(args: List<Any?>): Int {
            val thisPointer = args[0] as RawAddress
            val interfaceId = PlatformAbi.readGuid(args[1] as RawAddress)
            val resultPointer = args[2] as RawAddress
            val resolved =
                when {
                    PlatformAbi.samePointer(thisPointer, targetPointer) &&
                        (interfaceId == IID.IUnknown || supportsInspectable && interfaceId == IID.IInspectable ||
                            agileTarget && interfaceId == IID.IAgileObject) -> targetPointer
                    PlatformAbi.samePointer(thisPointer, targetPointer) && interfaceId == IID.IWeakReferenceSource ->
                        weakReferenceSourcePointer
                    PlatformAbi.samePointer(thisPointer, weakReferenceSourcePointer) &&
                        (interfaceId == IID.IUnknown || interfaceId == IID.IWeakReferenceSource) -> weakReferenceSourcePointer
                    PlatformAbi.samePointer(thisPointer, weakReferencePointer) &&
                        (interfaceId == IID.IUnknown || interfaceId == IID.IWeakReference ||
                            agileWeakReference && interfaceId == IID.IAgileObject) -> weakReferencePointer
                    else -> PlatformAbi.nullPointer
                }
            if (!PlatformAbi.isNull(resolved)) {
                if (PlatformAbi.samePointer(resolved, weakReferencePointer)) {
                    weakReferenceQueries.fetchAndAdd(1)
                }
                addRef(listOf(resolved))
            }
            PlatformAbi.writePointer(resultPointer, resolved)
            return if (PlatformAbi.isNull(resolved)) KnownHResults.E_NOINTERFACE.value else KnownHResults.S_OK.value
        }

        private fun addRef(args: List<Any?>): Int {
            val pointer = args.single() as RawAddress
            return when {
                PlatformAbi.samePointer(pointer, targetPointer) -> targetReferenceCount.fetchAndAdd(1) + 1
                PlatformAbi.samePointer(pointer, weakReferencePointer) -> weakReferenceReferenceCount.fetchAndAdd(1) + 1
                else -> 2
            }
        }

        private fun release(args: List<Any?>): Int {
            val pointer = args.single() as RawAddress
            if (PlatformAbi.samePointer(pointer, targetPointer)) {
                return targetReferenceCount.fetchAndAdd(-1) - 1
            }
            if (PlatformAbi.samePointer(pointer, weakReferencePointer)) {
                weakReferenceReleases.fetchAndAdd(1)
                return weakReferenceReferenceCount.fetchAndAdd(-1) - 1
            }
            return 1
        }

        private fun getWeakReference(args: List<Any?>): Int {
            beforeGetWeakReference?.invoke()
            addRef(listOf(weakReferencePointer)) // GetWeakReference returns an owned out reference.
            PlatformAbi.writePointer(args[1] as RawAddress, weakReferencePointer)
            return getWeakReferenceResult.value
        }

        private fun resolveWeakReference(args: List<Any?>): Int {
            beforeResolve?.invoke()
            val interfaceId = PlatformAbi.readGuid(args[1] as RawAddress)
            val supported = interfaceId == IID.IUnknown || interfaceId == IID.IInspectable
            val resolved = if (supported && targetAlive) targetPointer else PlatformAbi.nullPointer
            if (!PlatformAbi.isNull(resolved)) addRef(listOf(resolved))
            PlatformAbi.writePointer(args[2] as RawAddress, resolved)
            return if (supported) resolveResult.value else KnownHResults.E_NOINTERFACE.value
        }

        companion object {
            fun create(
                getWeakReferenceResult: HResult = KnownHResults.S_OK,
                resolveResult: HResult = KnownHResults.S_OK,
            ): FakeWeakReferenceHost {
                val scope = PlatformAbi.confinedScope()
                lateinit var host: FakeWeakReferenceHost
                val queryInterfaceCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                ) { args -> host.queryInterface(args) }
                val addRefCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer),
                ) { args -> host.addRef(args) }
                val releaseCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer),
                ) { args -> host.release(args) }
                val getWeakReferenceCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                ) { args -> host.getWeakReference(args) }
                val resolveWeakReferenceCallback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                ) { args -> host.resolveWeakReference(args) }

                fun createObject(vtableSize: Int): RawAddress {
                    val vtable = PlatformAbi.allocatePointerArray(scope, vtableSize)
                    PlatformAbi.writePointerAt(vtable, IUnknownVftblSlots.QueryInterface, queryInterfaceCallback.pointer)
                    PlatformAbi.writePointerAt(vtable, IUnknownVftblSlots.AddRef, addRefCallback.pointer)
                    PlatformAbi.writePointerAt(vtable, IUnknownVftblSlots.Release, releaseCallback.pointer)
                    return PlatformAbi.allocatePointerSlot(scope).also { PlatformAbi.writePointer(it, vtable) }
                }

                val targetPointer = createObject(3)
                val weakReferenceSourcePointer = createObject(4)
                val weakReferencePointer = createObject(4)
                val weakReferenceSourceVtable = PlatformAbi.readPointer(weakReferenceSourcePointer)
                PlatformAbi.writePointerAt(
                    weakReferenceSourceVtable,
                    WeakReferenceSourceVftblSlots.GetWeakReference,
                    getWeakReferenceCallback.pointer,
                )
                PlatformAbi.writePointerAt(
                    PlatformAbi.readPointer(weakReferencePointer),
                    COM_RESOLVE_SLOT,
                    resolveWeakReferenceCallback.pointer,
                )

                host = FakeWeakReferenceHost(
                    scope = scope,
                    callbacks = listOf(queryInterfaceCallback, addRefCallback, releaseCallback, getWeakReferenceCallback, resolveWeakReferenceCallback),
                    targetPointer = targetPointer,
                    weakReferenceSourcePointer = weakReferenceSourcePointer,
                    weakReferencePointer = weakReferencePointer,
                    getWeakReferenceResult = getWeakReferenceResult,
                    resolveResult = resolveResult,
                )
                return host
            }
        }
    }
}
