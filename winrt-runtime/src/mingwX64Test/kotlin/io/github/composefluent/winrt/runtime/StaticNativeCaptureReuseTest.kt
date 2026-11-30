@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class, kotlin.native.concurrent.ObsoleteWorkersApi::class, kotlin.native.runtime.NativeRuntimeApi::class, kotlin.native.internal.InternalForKotlinNative::class, kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE", "DEPRECATION")

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.concurrent.waitWorkerTermination
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.test.*

// C++/WinRT implements_delegate binds the concrete capture type once. Only a
// compiler-proven static materializer may survive on our bounded idle bridge.
class StaticNativeCaptureReuseTest {
    @Test
    fun closed_static_binding_cannot_materialize_and_matching_reuse_stays_empty() {
        val host = Fixture.acquire(173L)
        MarshalDelegate.disposeNativeCaptureCallReference(host)
        assertTrue(host.hasPendingNativeCapture)
        repeat(64) { index ->
            assertNull(host.get())
            assertEquals(0, host.currentReferenceCount())
            val bits = Long.MIN_VALUE + index
            val reused = Fixture.acquire(bits)
            try {
                assertSame(host, reused)
                assertNull(reused.peek())
                assertEquals(bits, winRTProjectionInboundNativeCapture(reused.initialPrimaryReference().value))
            } finally {
                MarshalDelegate.disposeNativeCaptureCallReference(reused)
            }
        }
    }

    @Test
    fun materialized_identity_is_retired_before_static_capture_reuse() {
        val host = Fixture.acquire(371L)
        val target = checkNotNull(host.get()) as Fixture.Capture
        assertFalse(host.hasPendingNativeCapture)
        MarshalDelegate.disposeNativeCaptureCallReference(host)
        assertNull(target.cachedDelegateCcw)
        val reused = Fixture.acquire(739L)
        try {
            assertSame(host, reused)
            assertNull(reused.peek())
            assertEquals(RawAddress.Null, reused.tryAcquirePrimaryReference(target))
            val replacement = checkNotNull(reused.get()) as Fixture.Capture
            assertNotSame(target, replacement)
            assertEquals(739L, replacement.bits)
        } finally {
            MarshalDelegate.disposeNativeCaptureCallReference(reused)
        }
    }

    @Test
    fun stale_observer_cannot_repin_an_idle_or_reused_static_capture() {
        val old = Fixture.acquire(173L)
        val target = checkNotNull(old.get())
        MarshalDelegate.disposeNativeCaptureCallReference(old)
        val started = AtomicBoolean(false)
        val stop = AtomicBoolean(false)
        val worker = Worker.start()
        try {
            val result = worker.execute(TransferMode.SAFE, { (old to target) to (started to stop) }) { (entry, flags) ->
                flags.first.store(true)
                var attempts = 0
                while (!flags.second.load()) {
                    assertEquals(RawAddress.Null, entry.first.tryAcquirePrimaryReference(entry.second))
                    attempts++
                }
                attempts
            }
            while (!started.load()) Unit
            repeat(1024) { index ->
                val host = Fixture.acquire(739L + index)
                try {
                    assertSame(old, host)
                    assertNull(host.peek())
                    assertEquals(739L + index, winRTProjectionInboundNativeCapture(host.initialPrimaryReference().value))
                } finally {
                    MarshalDelegate.disposeNativeCaptureCallReference(host)
                }
            }
            stop.store(true)
            assertTrue(result.result > 0)
        } finally {
            stop.store(true)
            worker.requestTermination().result
            waitWorkerTermination(worker)
        }
    }

    @Test
    fun same_shape_with_a_different_static_materializer_replaces_binding() {
        val host = Fixture.acquire(173L)
        MarshalDelegate.disposeNativeCaptureCallReference(host)
        val replacement = Fixture.acquire(739L, alternate = true)
        try {
            assertSame(host, replacement)
            val target = checkNotNull(replacement.get()) as Fixture.Capture
            assertEquals(739L, target.bits)
            assertTrue(target.alternate)
        } finally {
            MarshalDelegate.disposeNativeCaptureCallReference(replacement)
        }
    }

    @Test
    fun dynamic_materializer_does_not_remain_rooted_by_an_idle_bridge() {
        val worker = Worker.start()
        try {
            val weak = worker.execute(TransferMode.SAFE, { Unit }) {
                val fixture = NativeCaptureFixture()
                val host = fixture.acquire(173L)
                MarshalDelegate.disposeNativeCaptureCallReference(host)
                assertFalse(host.hasPendingNativeCapture)
                fixture.close()
                WeakReference(fixture)
            }.result
            repeat(12) { GC.collect() }
            assertNull(weak.get())
        } finally {
            worker.requestTermination().result
            waitWorkerTermination(worker)
        }
    }

    @Test
    fun thread_teardown_releases_idle_static_bridge() {
        val worker = Worker.start()
        val weak = worker.execute(TransferMode.SAFE, { Unit }) {
            val host = Fixture.acquire(173L)
            MarshalDelegate.disposeNativeCaptureCallReference(host)
            assertTrue(host.hasPendingNativeCapture)
            WeakReference(host)
        }.result
        worker.requestTermination().result
        waitWorkerTermination(worker)
        repeat(16) { GC.collect() }
        assertNull(weak.get())
    }

    private object Fixture {
        val descriptor = WinRTDelegateDescriptor(
            Guid("ba09261e-e750-46f6-95bd-a31e99ed2783"), emptyList(), WinRTDelegateValueKind.INT64,
        )
        private val ordinary = WinRTDelegateFactory(descriptor)
        private val entry = ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) {
            thisWord, outputWord, _, _, _, _, _ ->
            PlatformAbi.writeInt64(RawAddress(outputWord), winRTProjectionInboundNativeCapture(thisWord))
            KnownHResults.S_OK.value
        }
        private val first = WinRTNativeCaptureFactory(descriptor, entry.pointer, staticMaterializer = true) {
            Capture(it, false)
        }
        private val second = WinRTNativeCaptureFactory(descriptor, entry.pointer, staticMaterializer = true) {
            Capture(it, true)
        }
        fun acquire(bits: Long, alternate: Boolean = false): WinRTInspectableComObject =
            MarshalDelegate.acquireNativeCaptureCallReference(if (alternate) second else first, bits)

        class Capture(val bits: Long, val alternate: Boolean) :
            WinRTManagedDelegateStorage(), WinRTProjectedDelegate, (List<Any?>) -> Any? {
            override val delegateCcwFactory get() = ordinary
            override fun createWinRTDelegateHandle() = ordinary.create(this)
            override fun invoke(arguments: List<Any?>): Any? = bits
        }
    }
}
