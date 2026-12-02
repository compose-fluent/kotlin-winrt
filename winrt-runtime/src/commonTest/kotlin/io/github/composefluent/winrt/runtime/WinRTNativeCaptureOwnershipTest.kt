@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class WinRTNativeCaptureOwnershipTest {
    // C++/WinRT base.h implements_delegate: copied capture storage follows COM
    // ownership. Kotlin's managed identity remains stable if it is requested later.
    @Test
    fun invoke_retention_and_retirement_do_not_materialize_a_managed_capture() {
        NativeCaptureFixture().use { fixture ->
            repeat(4) { index ->
                val bits = Long.MIN_VALUE + 173L + index
                val host = fixture.acquire(bits)
                val pointer = MarshalDelegate.localCallReferenceAbi(host)
                assertNull(host.peek())
                WinRTPlatformApi.addRefRaw(pointer)
                MarshalDelegate.disposeNativeCaptureCallReference(host)
                try {
                    assertEquals(bits, fixture.invoke(pointer))
                    assertNull(host.peek())
                    assertEquals(0, fixture.materializations)
                } finally {
                    MarshalDelegate.disposeAbi(pointer, fixture.descriptor)
                }
                assertNull(host.peek())
                assertNull(host.get())
                assertEquals(0, fixture.materializations)
            }
        }
    }

    @Test
    fun native_payload_publishes_dispatch_cache_only_when_a_managed_observer_needs_it() {
        NativeCaptureFixture().use { fixture ->
            val sentinel = WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList())),
                managedValue = Any(),
                initialNativeReference = true,
            )
            try {
                repeat(4) { index ->
                    check(sentinel.publishHotEntry())
                    val bits = 371L + index
                    val host = fixture.acquire(bits)
                    try {
                        val pointer = MarshalDelegate.localCallReferenceAbi(host)
                        assertSame(sentinel, managedComInboundHotEntry.load())
                        assertEquals(bits, winRTProjectionInboundNativeCapture(pointer.value))
                        assertSame(sentinel, managedComInboundHotEntry.load())
                        if (index % 2 != 0) {
                            assertSame(host, winRTProjectionInboundBinding(pointer.value))
                            assertSame(host, managedComInboundHotEntry.load())
                        }
                        assertEquals(0, fixture.materializations)
                    } finally {
                        MarshalDelegate.disposeNativeCaptureCallReference(host)
                    }
                    if (index % 2 == 0) assertSame(sentinel, managedComInboundHotEntry.load())
                    else assertNull(managedComInboundHotEntry.load())
                }
            } finally {
                sentinel.releaseKnownLocalReference()
            }
        }
    }

    @Test
    fun managed_round_trip_publishes_identity_once_and_can_remarshal_after_final_release() {
        NativeCaptureFixture().use { fixture ->
            val host = fixture.acquire(-579L)
            val pointer = MarshalDelegate.localCallReferenceAbi(host)
            val target = checkNotNull(WinRTInspectableComObject.findManagedValue(pointer)) as NativeCaptureFixture.Capture
            assertSame(target, WinRTInspectableComObject.findManagedValue(pointer))
            assertSame(host, target.cachedDelegateCcw)
            assertEquals(1, fixture.materializations)
            val alias = MarshalDelegate.fromProjected(target)
            assertEquals(pointer, alias)
            MarshalDelegate.disposeNativeCaptureCallReference(host)
            try {
                assertEquals(-579L, fixture.invoke(alias))
                assertSame(target, host.get())
            } finally {
                MarshalDelegate.disposeAbi(alias, fixture.descriptor)
            }
            assertNull(target.cachedDelegateCcw)
            val successor = MarshalDelegate.fromProjected(target)
            try {
                assertEquals(-579L, fixture.invoke(successor))
            } finally {
                MarshalDelegate.disposeAbi(successor, fixture.descriptor)
            }
            assertNull(target.cachedDelegateCcw)
            assertEquals(1, fixture.materializations)
        }
    }

    @Test
    fun tracker_ownership_materializes_and_retains_the_same_identity() {
        NativeCaptureFixture().use { fixture ->
            val host = fixture.acquire(247L)
            assertEquals(1, host.addTrackerReference())
            val target = checkNotNull(host.get()) as NativeCaptureFixture.Capture
            assertEquals(1, fixture.materializations)
            MarshalDelegate.disposeNativeCaptureCallReference(host)
            assertSame(target, host.get())
            val pointer = MarshalDelegate.fromProjected(target)
            try {
                assertEquals(247L, fixture.invoke(pointer))
            } finally {
                MarshalDelegate.disposeAbi(pointer, fixture.descriptor)
            }
            host.releaseTrackerReference()
            assertNull(target.cachedDelegateCcw)
        }
    }

    @Test
    fun abi_weak_reference_materializes_identity_and_resolves_after_original_host_retirement() {
        NativeCaptureFixture().use { fixture ->
            val host = fixture.acquire(337L)
            val pointer = MarshalDelegate.localCallReferenceAbi(host)
            val borrowed = IUnknownReference(
                pointer.asRawComPtr(), fixture.descriptor.interfaceId, preventReleaseOnDispose = true,
            )
            borrowed.use {
                checkNotNull(borrowed.tryGetWeakReference()).use { weak ->
                    val target = checkNotNull(host.peek()) as NativeCaptureFixture.Capture
                    assertEquals(1, fixture.materializations)
                    // This fixture has no generated interface registration. Resolve the
                    // ordinary inspectable weak target, then use its delegate factory.
                    checkNotNull(weak.resolve(IID.IInspectable)).use { resolved ->
                        assertSame(target, WinRTInspectableComObject.findManagedValue(resolved.pointer.asRawAddress()))
                        val delegate = MarshalDelegate.fromProjected(target)
                        try {
                            assertEquals(pointer, delegate)
                            assertEquals(337L, fixture.invoke(delegate))
                        } finally {
                            MarshalDelegate.disposeAbi(delegate, fixture.descriptor)
                        }
                    }
                    MarshalDelegate.disposeNativeCaptureCallReference(host)
                    assertNull(target.cachedDelegateCcw)
                    checkNotNull(weak.resolve(IID.IInspectable)).use { resolved ->
                        assertSame(target, WinRTInspectableComObject.findManagedValue(resolved.pointer.asRawAddress()))
                        val delegate = MarshalDelegate.fromProjected(target)
                        try {
                            assertEquals(337L, fixture.invoke(delegate))
                        } finally {
                            MarshalDelegate.disposeAbi(delegate, fixture.descriptor)
                        }
                    }
                    assertNull(target.cachedDelegateCcw)
                    assertEquals(1, fixture.materializations)
                }
            }
        }
    }

    @Test
    fun cleanup_hook_observes_materialized_target_after_cache_retirement() {
        NativeCaptureFixture().use { fixture ->
            val host = fixture.acquire(13L)
            var observed: Any? = null
            host.addCleanupAction { target ->
                observed = target
                assertNull((target as NativeCaptureFixture.Capture).cachedDelegateCcw)
            }
            assertEquals(1, fixture.materializations)
            val target = host.peek()
            MarshalDelegate.disposeNativeCaptureCallReference(host)
            assertSame(target, observed)
            assertEquals(1, fixture.materializations)
        }
    }
}

internal class NativeCaptureFixture(returnCaptureByteWidth: Int = 0) : AutoCloseable {
    val descriptor = WinRTDelegateDescriptor(
        Guid("9511fb03-01ea-4aae-8653-6679047863e9"), emptyList(), WinRTDelegateValueKind.INT64,
    )
    private val materializationCount = atomic(0)
    val materializations: Int get() = materializationCount.value
    private val ordinaryFactory = WinRTDelegateFactory(descriptor)
    private val entry = ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) {
        thisWord, outputWord, _, _, _, _, _ ->
        PlatformAbi.writeInt64(RawAddress(outputWord), winRTProjectionInboundNativeCapture(thisWord))
        KnownHResults.S_OK.value
    }
    private val factory = WinRTNativeCaptureFactory(descriptor, entry.pointer, returnCaptureByteWidth = returnCaptureByteWidth) { bits ->
        materializationCount.incrementAndGet()
        Capture(bits, ordinaryFactory)
    }

    fun acquire(bits: Long): WinRTInspectableComObject = MarshalDelegate.acquireNativeCaptureCallReference(factory, bits)
    fun invoke(pointer: RawAddress): Any? = MarshalDelegate.fromBorrowedAbi(pointer, descriptor)!!.use {
        it.invoke(emptyList())
    }
    override fun close() = entry.close()

    class Capture(private val bits: Long, private val factory: WinRTDelegateFactory) :
        WinRTManagedDelegateStorage(), WinRTProjectedDelegate, (List<Any?>) -> Any? {
        override val delegateCcwFactory get() = factory
        override fun createWinRTDelegateHandle() = factory.create(this)
        override fun invoke(arguments: List<Any?>): Any? = bits
    }
}
