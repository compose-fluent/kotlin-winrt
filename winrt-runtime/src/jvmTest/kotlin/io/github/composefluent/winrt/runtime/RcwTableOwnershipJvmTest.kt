@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)
package io.github.composefluent.winrt.runtime

import java.lang.ref.WeakReference
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RcwTableOwnershipJvmTest {
    private val iid = Guid("d7f7f103-0f06-43c5-b1be-9642227472fc")
    private val type = WinRTTypeHandle("test.TableOwned", iid)
    private val invocation = object : WinRTTemporaryDelegateInvocation(type, { owner ->
        object : WinRTGeneratedDelegateReference(owner) {
            override val primaryTypeHandle get() = this@RcwTableOwnershipJvmTest.type
        }
    }) {}

    private fun withHost(block: (ComObjectReference, () -> Int) -> Unit) {
        ComWrappersSupport.clearRegistriesForTests()
        try {
            WinRTInspectableComObject(listOf(
                WinRTInspectableInterfaceDefinition(iid, emptyList()),
                WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
            ), defaultInterfaceId = iid).use { host ->
                host.createPrimaryReference().use { source ->
                    val baseline = host.state.currentReferenceCount()
                    block(source) { host.state.currentReferenceCount() - baseline }
                    assertEquals(baseline, host.state.currentReferenceCount())
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    private fun project(source: ComObjectReference, delegate: Boolean): IWinRTObject {
        val raw = source.acquireOwnedPointer().asRawAddress()
        return if (delegate) checkNotNull(ComWrappersSupport.createRcwForOwnedDelegateResult<WinRTGeneratedDelegateReference>(
            raw, type, invocation.factory,
        )) else checkNotNull(ComWrappersSupport.projectOwnedWeakReference(raw, type))
    }

    @Test
    fun collected_table_and_detached_owners_release_once() = withHost { source, count ->
        fun abandon(delegate: Boolean, clear: Boolean): WeakReference<IWinRTObject> {
            val target = project(source, delegate)
            if (delegate) assertTrue((target as WinRTGeneratedDelegateReference).ownsAgileDelegatePointer(source.pointer.value))
            else assertTrue(target.nativeObject.ownsEmbeddedIdentity(target))
            if (clear) ComWrappersSupport.clearRegistriesForTests()
            assertEquals(1, count())
            return WeakReference(target)
        }
        for (delegate in listOf(false, true)) for (clear in listOf(false, true)) {
            val weak = abandon(delegate, clear)
            awaitRelease(weak, count)
        }
    }

    private fun awaitRelease(weak: WeakReference<IWinRTObject>, count: () -> Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (count() != 0 && System.nanoTime() < deadline) {
            WaitedFinalizerReleases.runAfter { PlatformFinalization.drain() }
            Thread.sleep(10)
        }
        assertTrue(weak.refersTo(null))
        assertEquals(0, count())
    }

    private class Fused(type: WinRTTypeHandle, factory: ActivationFactoryReference) :
        WinRTObjectBase<IInspectableReference>(null, type, 0L, false, factory) {
        init { ComWrappersSupport.registerFusedRuntimeClassWrapper(this) }
    }

    @Test
    fun fusedActivationCollectionAndRacingInspection() = withHost { source, count ->
        withFactory({ source.acquireOwnedPointer().asRawAddress() }) { factory ->
            fun abandon(): WeakReference<IWinRTObject> {
                val target = Fused(type, factory)
                assertFalse(target.hasMaterializedNativeObject)
                return WeakReference(target)
            }
            awaitRelease(abandon(), count)
            repeat(16) {
                val target = Fused(type, factory)
                target.withLeasedObjectPointer { raw ->
                    val barrier = CyclicBarrier(4)
                    val tasks = List(4) { index ->
                        FutureTask {
                            barrier.await(5, TimeUnit.SECONDS)
                            target.nativeObject.also {
                                if (index == 0) it.close() else it.comPtr
                            }
                        }.also { Thread(it).start() }
                    }
                    tasks.forEach { assertSame(target.nativeObject, it.get(5, TimeUnit.SECONDS)) }
                    assertEquals(source.pointer, raw)
                    assertEquals(1, count())
                }
                assertEquals(0, count())
            }
        }
    }

    private class Activated(reference: IInspectableReference) : WinRTObjectBase<IInspectableReference>(reference, null) {
        init {
            ComWrappersSupport.registerRuntimeClassWrapper(this, reference)
        }
    }

    private fun withFactory(instance: () -> RawAddress, block: (ActivationFactoryReference) -> Unit) {
        val activate = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            PlatformAbi.writePointer(args.single() as RawAddress, instance())
            KnownHResults.S_OK.value
        }
        WinRTInspectableComObject(listOf(
            WinRTInspectableInterfaceDefinition(IID.IActivationFactory, listOf(activate)),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
        ), defaultInterfaceId = IID.IActivationFactory).use { host ->
            val raw = checkNotNull(host.tryCreateDetachedReference(IID.IActivationFactory))
            ActivationFactoryReference(raw.asRawComPtr()).use(block)
        }
    }

    @Test
    fun activation_tracker_promotes_before_publication_and_rolls_back_failed_attachment() {
        RuntimeScope.initializeMultithreaded().use {
            ReferenceTrackerInteropTest.FakeReferenceTrackerHost.create().use { host ->
                withFactory({ host.objectPointer }) { factory ->
                    fun activate() = winRTActivateForPublication(factory, IID.IUnknown, WinRTObjectReferenceMarshalingType.Agile)
                    host.failConnect = true
                    val failure = assertFailsWith<Exception> { activate() }
                    assertEquals(KnownHResults.E_FAIL, WinRTExceptionTranslator.hResultFromException(failure))
                    assertEquals(2, host.objectReleaseCalls)
                    host.failConnect = false
                    activate().use {
                        assertFalse(it.isUnpublishedEmbeddedAgile)
                        assertTrue(it.comPtr.hasReferenceTracker)
                    }
                    host.releaseDisconnectedReferenceSources()
                    assertEquals(4, host.objectReleaseCalls)
                    assertEquals(1, host.trackerDisconnectCalls)
                    val tracked = Fused(WinRTTypeHandle("test.FusedTracker", IID.IUnknown), factory)
                    assertTrue(tracked.hasMaterializedNativeObject)
                    assertTrue(tracked.nativeObject.hasReferenceTracker)
                    tracked.nativeObject.close()
                    host.releaseDisconnectedReferenceSources()
                    assertEquals(2, host.trackerDisconnectCalls)
                    assertEquals(host.trackerAddRefFromSourceCalls, host.trackerReleaseFromSourceCalls)
                }
            }
        }
    }

    @Test
    fun activated_wrappers_transfer_only_the_winning_agile_reference() = withHost { source, count ->
        val agile = WinRTObjectReferenceMarshalingType.Agile
        withFactory({ source.acquireOwnedPointer().asRawAddress() }) { factory ->
            fun construct(): Activated {
                val reference = winRTActivateForPublication(factory, iid, agile)
                assertTrue(reference.isUnpublishedEmbeddedAgile)
                return Activated(reference)
            }
            fun adopt() = Activated(winRTAdoptForPublication(source.acquireOwnedPointer().value, 0, iid, agile))

            factory.activateDefaultInstance(iid, agile).use { assertFalse(it.isUnpublishedEmbeddedAgile) }
            winRTActivateForPublication(factory, iid, WinRTObjectReferenceMarshalingType.Standard).use {
                assertFalse(it.isUnpublishedEmbeddedAgile)
            }
            assertFailsWith<WinRTRuntimeException> {
                winRTAdoptForPublication(source.acquireOwnedPointer().value, KnownHResults.E_FAIL.value, iid, agile)
            }
            assertEquals(0, count())
            val winner = construct()
            assertTrue(winner.nativeObject.ownsEmbeddedIdentity(winner))
            val other = adopt()
            assertFalse(other.nativeObject.isUnpublishedEmbeddedAgile)
            assertFalse(other.nativeObject.ownsEmbeddedIdentity(other))
            assertEquals(2, count())
            other.nativeObject.close()
            assertEquals(1, count())
            assertSame(winner.nativeObject.comPtr, winner.nativeObject.comPtr)
            winner.nativeObject.close()
            winner.nativeObject.close()
            assertEquals(0, count())

            // The promoted wrapper can still occupy the weak slot until collection.
            ComWrappersSupport.clearRegistriesForTests()
            fun abandon(clear: Boolean): WeakReference<IWinRTObject> {
                val value = if (clear) adopt() else construct()
                assertTrue(value.nativeObject.ownsEmbeddedIdentity(value))
                if (clear) ComWrappersSupport.clearRegistriesForTests()
                assertEquals(1, count())
                return WeakReference(value)
            }
            awaitRelease(abandon(false), count)
            awaitRelease(abandon(true), count)
        }
    }

    @Test
    fun promotion_and_concurrent_close_preserve_the_last_call() = withHost { source, count ->
        for (delegate in listOf(false, true)) for (promote in listOf(false, true)) {
            val target = project(source, delegate)
            val reference = target.nativeObject
            reference.beginCall()
            try {
                if (promote) assertSame(reference.comPtr, reference.comPtr)
                val gate = CyclicBarrier(3)
                val tasks = List(3) { index ->
                    FutureTask {
                        gate.await(5, TimeUnit.SECONDS)
                        if (index == 0) System.gc() else reference.close()
                    }.also { Thread.ofPlatform().start(it) }
                }
                tasks.forEach { it.get(10, TimeUnit.SECONDS) }
                assertEquals(1, count())
            } finally {
                reference.endCall()
            }
            reference.close()
            assertEquals(0, count())
        }
    }

    @Test
    fun competing_delegate_factories_release_the_loser() = withHost { source, count ->
        val gate = CyclicBarrier(2)
        val jobs = List(2) {
            FutureTask {
                checkNotNull(ComWrappersSupport.createRcwForOwnedDelegateResult<WinRTGeneratedDelegateReference>(
                    source.acquireOwnedPointer().asRawAddress(), type,
                ) { owner ->
                    gate.await(5, TimeUnit.SECONDS)
                    invocation.factory(owner)
                })
            }.also { Thread.ofPlatform().start(it) }
        }
        val winner = jobs.first().get(10, TimeUnit.SECONDS)
        assertSame(winner, jobs.last().get(10, TimeUnit.SECONDS))
        assertEquals(1, count())
        winner.close()
    }

    @Test
    fun scoped_invocation_retires_only_unobserved_results() = withHost { source, count ->
        invocation.consumeAfterLookup(source.acquireOwnedPointer().value, null) { assertEquals(1, count()) }
        assertEquals(0, count())
        val retained = invocation.consumeAfterLookup(source.acquireOwnedPointer().value, null) { candidate ->
            project(source, true).also { assertSame(candidate, it) }
        }
        assertEquals(1, count())
        retained.nativeObject.close()
        invocation.consumeAfterLookup(source.acquireOwnedPointer().value, null) {
            ComWrappersSupport.clearRegistriesForTests()
            assertEquals(1, count())
        }
    }
}
