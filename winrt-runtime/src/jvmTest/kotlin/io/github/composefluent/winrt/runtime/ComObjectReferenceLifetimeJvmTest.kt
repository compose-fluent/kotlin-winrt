package io.github.composefluent.winrt.runtime

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ComObjectReferenceLifetimeJvmTest {
    @Test
    fun staPressureBacksOffForLiveOwnersAndRearmsAfterRelease() {
        var collections = 0
        val pressure = JvmStaReferencePressure { collections++ }
        val budget = ReferenceTrackerSchedule.GROWTH_BUDGET
        repeat(budget) { pressure.observe(it) }
        assertEquals(0, collections)
        repeat(10) { pressure.observe(budget) }
        assertEquals(1, collections)
        pressure.observe(budget * 2)
        pressure.observe(budget * 3)
        pressure.observe(budget * 4)
        assertEquals(3, collections)
        pressure.observe(0)
        pressure.observe(budget)
        assertEquals(4, collections)
    }

    @Test
    fun owned_reference_close_is_idempotent_and_releases_managed_host_once() {
        val cleanupCount = AtomicInteger(0)
        val host = inspectableHost(cleanupCount)
        val reference = IInspectableReference(host.detachReference(IID.IInspectable).asRawComPtr())

        reference.close()
        reference.close()

        assertTrue(reference.isDisposed)
        assertEquals(1, cleanupCount.get())
    }

    @Test
    fun concurrent_owned_reference_close_releases_managed_host_once() {
        val cleanupCount = AtomicInteger(0)
        val host = inspectableHost(cleanupCount)
        val reference = IInspectableReference(host.detachReference(IID.IInspectable).asRawComPtr())
        val child = acquireInterfaceReference(reference, IID.IInspectable)
        val threadCount = 8
        val ready = CountDownLatch(threadCount)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threadCount)
        val failures = mutableListOf<Throwable>()

        val threads = List(threadCount) {
            Thread {
                try {
                    ready.countDown()
                    start.await()
                    reference.close()
                } catch (error: Throwable) {
                    synchronized(failures) {
                        failures += error
                    }
                } finally {
                    done.countDown()
                }
            }
        }
        threads.forEach(Thread::start)
        ready.await()
        start.countDown()
        done.await()
        threads.forEach(Thread::join)

        assertEquals(emptyList(), failures)
        assertTrue(reference.isDisposed)
        assertTrue(child.isDisposed)
        assertEquals(1, cleanupCount.get())
    }

    @Test
    fun interface_registration_racing_parent_close_does_not_leak() {
        repeat(32) {
            val cleanupCount = AtomicInteger(0)
            val host = inspectableHost(cleanupCount)
            val parent = IInspectableReference(host.detachReference(IID.IInspectable).asRawComPtr())
            val child = parent.queryInterface(IID.IInspectable).getOrThrow()
            val start = CountDownLatch(1)
            var failure: Throwable? = null
            val registration = Thread {
                start.await()
                try {
                    parent.ownInterfaceReference(child)
                } catch (_: WinRTObjectDisposedException) {
                    // Registration lost the race and must have closed the child.
                } catch (error: Throwable) {
                    failure = error
                }
            }
            registration.start()
            start.countDown()
            parent.close()
            registration.join()

            assertEquals(null, failure)
            assertTrue(child.isDisposed)
            assertEquals(1, cleanupCount.get())
        }
    }

    private fun agileReference(cleanup: AtomicInteger) = IInspectableReference(
        inspectableHost(cleanup).detachReference(IID.IInspectable).asRawComPtr(),
        IID.IInspectable, WinRTObjectReferenceMarshalingType.Agile,
    )

    @Test
    fun agilePromotionTransfersActiveCallsAndDefersConcurrentClose() {
        val cleanup = AtomicInteger()
        val reference = agileReference(cleanup)
        val lease = reference.beginCallWithState()
        try {
            assertTrue(reference.hasEmbeddedOwner)
            val promote = java.util.concurrent.FutureTask { reference.comPtr.support }
            Thread(promote).start()
            val state = promote.get()
            assertTrue(!reference.hasEmbeddedOwner)
            assertEquals(1, state.loadLifetime())
            Thread { reference.close() }.apply { start(); join() }
            assertTrue(reference.isDisposed)
            assertEquals(0, cleanup.get())
            kotlin.test.assertFailsWith<WinRTObjectDisposedException> { reference.beginCall() }
        } finally {
            reference.endCallWithState(lease)
        }
        assertEquals(1, cleanup.get())
    }

    @Test
    fun promotionRacingCloseCannotReleaseAnActiveAgilePointer() {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            repeat(64) {
                val cleanup = AtomicInteger()
                val reference = agileReference(cleanup)
                val state = reference.beginCallWithState()
                try {
                    val pointer = reference.pointerForCallState(state)
                    val start = CountDownLatch(1)
                    val promotion = pool.submit {
                        start.await()
                        reference.comPtr.support
                    }
                    val close = pool.submit {
                        start.await()
                        reference.close()
                    }
                    start.countDown()
                    promotion.get()
                    close.get()
                    assertEquals(pointer, reference.pointerForCallState(state))
                    assertEquals(0, cleanup.get())
                    kotlin.test.assertFailsWith<WinRTObjectDisposedException> { reference.pointer }
                } finally {
                    reference.endCallWithState(state)
                }
                assertEquals(1, cleanup.get())
            }
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun unpromotedAgileRegistrationsReleaseCollectedBatches() {
        val cleanup = AtomicInteger()
        repeat(96) { assertTrue(agileReference(cleanup).hasEmbeddedOwner) }
        val deadline = System.nanoTime() + 10_000_000_000L
        while (cleanup.get() < 96 && System.nanoTime() < deadline) {
            System.gc()
            Thread.sleep(25)
        }
        assertEquals(96, cleanup.get())
    }

    private fun inspectableHost(cleanupCount: AtomicInteger): WinRTInspectableComObject =
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = IID.IInspectable,
                    methods = emptyList(),
                ),
            ),
            defaultInterfaceId = IID.IInspectable,
            runtimeClassName = "test.Lifetime",
            cleanupAction = {
                cleanupCount.incrementAndGet()
            },
        )
}
