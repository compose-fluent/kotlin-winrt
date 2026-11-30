@file:OptIn(kotlin.native.concurrent.ObsoleteWorkersApi::class, kotlin.concurrent.atomics.ExperimentalAtomicApi::class, kotlin.experimental.ExperimentalNativeApi::class, kotlin.native.internal.InternalForKotlinNative::class, kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("DEPRECATION", "INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicInt
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.concurrent.waitWorkerTermination
import kotlin.test.Test
import kotlin.test.assertEquals
import platform.windows.Sleep
import windows.foundation.EventRegistrationToken

class EventShutdownRegistrationNativeTest {
    @Test
    fun concurrent_registration_and_shutdown_claim_every_registration_once() {
        // The intrusive registry keeps the same single-claim lifetime as a
        // C++/WinRT revoker; snapshot detachment must not lose concurrent nodes.
        EventSourceCache.clearForTests()
        EventSourceShutdownRegistry.clearForTests()
        RuntimeScope.initializeMultithreaded().use {
            WinRTInspectableComObject.inspectableBox("owner", "test.ConcurrentEventShutdown").use { host ->
                host.createPrimaryReference().use { owner ->
                    val count = 400
                    val states = List(count) { State(owner.pointer.asRawAddress(), 1000 + it) }
                    val seen = Array(count) { AtomicInt(0) }
                    val ready = AtomicInt(0)
                    val start = AtomicInt(0)
                    val remove: (ComObjectReference, EventRegistrationToken) -> Unit = { _, token ->
                        seen[token.value.toInt()].fetchAndAdd(1)
                    }
                    val workers = List(2) { Worker.start() }
                    try {
                        val futures = workers.mapIndexed { index, worker ->
                            worker.execute(TransferMode.SAFE, { Job(owner, states, remove, ready, start, index) }) { job ->
                                job.ready.fetchAndAdd(1)
                                while (job.start.load() == 0) Sleep(0u)
                                RuntimeScope.initializeMultithreaded().use {
                                    var index = job.firstIndex
                                    while (index < job.states.size) {
                                        EventSourceShutdownRegistry.registerCallback(
                                            job.owner, job.states[index].getWeakReferenceForCache(),
                                            EventRegistrationToken(index.toLong()), job.remove,
                                        )
                                        index += 2
                                    }
                                }
                            }
                        }
                        var waited = 0
                        while (ready.load() != 2) {
                            check(waited++ < 10000) { "Workers did not start" }
                            Sleep(1u)
                        }
                        start.store(1)
                        repeat(200) {
                            EventSourceShutdownRegistry.closeAllForTests()
                            Sleep(0u)
                        }
                        futures.forEach { it.result }
                        EventSourceShutdownRegistry.closeAllForTests()
                        seen.forEachIndexed { index, value -> assertEquals(1, value.load(), "registration $index") }
                    } finally {
                        start.store(1)
                        workers.forEach { it.requestTermination().result; waitWorkerTermination(it) }
                        states.forEach(State::close)
                        EventSourceShutdownRegistry.clearForTests()
                        EventSourceCache.clearForTests()
                        winRTKeepAlive(remove)
                    }
                }
            }
        }
    }

    private class State(pointer: RawAddress, index: Int) : EventSourceState<() -> Unit>(pointer, index) {
        override fun createEventInvoke(): () -> Unit = {}
    }

    private class Job(
        val owner: ComObjectReference,
        val states: List<State>,
        val remove: (ComObjectReference, EventRegistrationToken) -> Unit,
        val ready: AtomicInt,
        val start: AtomicInt,
        val firstIndex: Int,
    )
}
