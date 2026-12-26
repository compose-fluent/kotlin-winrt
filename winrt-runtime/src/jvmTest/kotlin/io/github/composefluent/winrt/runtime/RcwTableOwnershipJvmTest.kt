package io.github.composefluent.winrt.runtime

import java.lang.ref.WeakReference
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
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
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (count() != 0 && System.nanoTime() < deadline) {
                WaitedFinalizerReleases.runAfter { PlatformFinalization.drain() }
                Thread.sleep(10)
            }
            assertTrue(weak.refersTo(null))
            assertEquals(0, count())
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
