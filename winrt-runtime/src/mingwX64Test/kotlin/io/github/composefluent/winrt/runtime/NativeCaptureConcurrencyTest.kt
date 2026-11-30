@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class, kotlin.native.concurrent.ObsoleteWorkersApi::class, kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class NativeCaptureConcurrencyTest {
    @OptIn(kotlin.native.runtime.NativeRuntimeApi::class)
    @Test
    fun unobserved_retirement_evicts_an_idle_observed_host_and_keeps_reuse_empty() {
        // C++/WinRT final Release consumes only this owner's capture. The Native
        // bounded cache may evict an older bridge, but must not keep its identity.
        NativeCaptureFixture().use { fixture ->
            val observed = fixture.acquire(173L)
            val oldTarget = checkNotNull(observed.get()) as NativeCaptureFixture.Capture
            val unobserved = fixture.acquire(739L)
            assertNotSame(observed, unobserved)
            MarshalDelegate.disposeNativeCaptureCallReference(observed)
            MarshalDelegate.disposeNativeCaptureCallReference(unobserved)
            assertNull(oldTarget.cachedDelegateCcw)
            assertNull(observed.get())
            assertNull(unobserved.get())
            repeat(128) { index ->
                val bits = Long.MIN_VALUE + index
                val reused = fixture.acquire(bits)
                try {
                    assertSame(unobserved, reused)
                    if (index % 16 == 0) GC.collect()
                    assertNull(reused.peek())
                    assertEquals(bits, winRTProjectionInboundNativeCapture(reused.initialPrimaryReference().value))
                } finally {
                    MarshalDelegate.disposeNativeCaptureCallReference(reused)
                }
                assertNull(reused.get())
            }
            assertEquals(1, fixture.materializations.value)
        }
    }

    @Test
    fun stale_identity_readers_cannot_reopen_a_capture_during_scoped_retirement() {
        // C++/WinRT's final owner destroys the capture. Kotlin also has stale
        // managed cache readers; publication must exclude them before reuse.
        NativeCaptureFixture().use { fixture ->
            val oldHost = fixture.acquire(173L)
            val oldTarget = checkNotNull(oldHost.get())
            MarshalDelegate.disposeNativeCaptureCallReference(oldHost)
            val ready = AtomicBoolean(false)
            val stop = AtomicBoolean(false)
            val worker = Worker.start()
            try {
                val reader = worker.execute(TransferMode.SAFE, { (oldHost to oldTarget) to (ready to stop) }) { (retired, signals) ->
                    signals.first.store(true)
                    var attempts = 0
                    while (!signals.second.load()) {
                        assertEquals(RawAddress.Null, retired.first.tryAcquirePrimaryReference(retired.second))
                        attempts++
                    }
                    attempts
                }
                while (!ready.load()) { }
                repeat(2000) { index ->
                    val bits = 739L + index
                    val host = fixture.acquire(bits)
                    try {
                        assertSame(oldHost, host)
                        val pointer = MarshalDelegate.localCallReferenceAbi(host)
                        assertEquals(bits, winRTProjectionInboundNativeCapture(pointer.value))
                        assertNull(host.peek())
                    } finally {
                        MarshalDelegate.disposeNativeCaptureCallReference(host)
                    }
                }
                stop.store(true)
                check(reader.result > 0)
                assertEquals(1, fixture.materializations.value)
                assertNull((oldTarget as NativeCaptureFixture.Capture).cachedDelegateCcw)
            } finally {
                stop.store(true)
                worker.requestTermination().result
            }
        }
    }

    @Test
    fun retained_native_owner_survives_concurrent_call_scope_retirement() {
        NativeCaptureFixture().use { fixture ->
            repeat(32) { index ->
                val bits = -431L - index
                val host = fixture.acquire(bits)
                val pointer = MarshalDelegate.localCallReferenceAbi(host)
                // Take ownership before handing the pointer to another thread.
                WinRTPlatformApi.addRefRaw(pointer)
                val start = AtomicBoolean(false)
                val worker = Worker.start()
                try {
                    val retained = worker.execute(TransferMode.SAFE, { (fixture to pointer) to (start to bits) }) { (capture, signal) ->
                        while (!signal.first.load()) { }
                        try {
                            repeat(64) { assertEquals(signal.second, capture.first.invoke(capture.second)) }
                        } finally {
                            MarshalDelegate.disposeAbi(capture.second, capture.first.descriptor)
                        }
                    }
                    start.store(true)
                    MarshalDelegate.disposeNativeCaptureCallReference(host)
                    retained.result
                    assertNull(host.peek())
                    assertEquals(0, fixture.materializations.value)
                } finally {
                    start.store(true)
                    worker.requestTermination().result
                }
            }
        }
    }

    // C++/WinRT capture identity follows its COM lifetime. A stale managed cache
    // reader must not bind the previous SAM to a recycled native capture.
    @Test
    fun recycled_unmaterialized_capture_rejects_the_previous_managed_identity() {
        NativeCaptureFixture().use { fixture ->
            val oldHost = fixture.acquire(137L)
            val oldTarget = checkNotNull(oldHost.get()) as NativeCaptureFixture.Capture
            MarshalDelegate.disposeNativeCaptureCallReference(oldHost)
            assertNull(oldTarget.cachedDelegateCcw)
            val reused = fixture.acquire(739L)
            try {
                assertSame(oldHost, reused)
                assertNull(reused.peek())
                assertEquals(RawAddress.Null, oldHost.tryAcquirePrimaryReference(oldTarget))
                assertNull(reused.peek())
                assertEquals(1, fixture.materializations.value)
                assertEquals(1, reused.currentReferenceCount())
                assertEquals(739L, fixture.invoke(MarshalDelegate.localCallReferenceAbi(reused)))
                val current = checkNotNull(reused.get()) as NativeCaptureFixture.Capture
                assertNotSame(oldTarget, current)
                assertEquals(RawAddress.Null, oldHost.tryAcquirePrimaryReference(oldTarget))
                val alias = reused.tryAcquirePrimaryReference(current)
                try {
                    assertEquals(MarshalDelegate.localCallReferenceAbi(reused), alias)
                    assertEquals(739L, fixture.invoke(alias))
                } finally {
                    MarshalDelegate.disposeAbi(alias, fixture.descriptor)
                }
            } finally {
                MarshalDelegate.disposeNativeCaptureCallReference(reused)
            }
        }
    }

    @Test
    fun concurrent_managed_observers_share_one_materialized_identity() {
        NativeCaptureFixture().use { fixture ->
            val host = fixture.acquire(-793L)
            val ready = AtomicInt(0)
            val start = AtomicBoolean(false)
            val workers = List(4) { Worker.start() }
            try {
                val futures = workers.map { worker ->
                    worker.execute(TransferMode.SAFE, { Triple(host, ready, start) }) { (owned, readyCount, started) ->
                        readyCount.fetchAndAdd(1)
                        while (!started.load()) { }
                        val first = checkNotNull(owned.get())
                        repeat(1000) { assertSame(first, owned.get()) }
                        first
                    }
                }
                while (ready.load() != workers.size) { }
                start.store(true)
                val targets = futures.map { it.result }
                targets.forEach { assertSame(targets.first(), it) }
                assertEquals(1, fixture.materializations.value)
                assertSame(host, (targets.first() as NativeCaptureFixture.Capture).cachedDelegateCcw)
                MarshalDelegate.disposeNativeCaptureCallReference(host)
                assertNull((targets.first() as NativeCaptureFixture.Capture).cachedDelegateCcw)
            } finally {
                start.store(true)
                workers.forEach { it.requestTermination().result }
            }
        }
    }
}
