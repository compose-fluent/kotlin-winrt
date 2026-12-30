package io.github.composefluent.winrt.projections

import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTAsyncActionReference
import io.github.composefluent.winrt.runtime.asFlow
import io.github.composefluent.winrt.runtime.await
import io.github.composefluent.winrt.runtime.awaitOnce
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import windows.system.DispatcherQueueController
import windows.system.DispatcherQueuePriority
import windows.system.DispatcherQueueShutdownStartingEventArgs
import windows.system.enqueueAsync
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DispatcherQueueTest {
    @Test fun dedicatedThreadExecutesAndRejectsWorkAcrossShutdown() {
        RuntimeScope.initializeMultithreaded().use {
            runBlocking {
                withTimeout(30_000) {
                    val controller = checkNotNull(DispatcherQueueController.createOnDedicatedThread())
                    val queue = checkNotNull(controller.dispatcherQueue)
                    controller.nativeObject.use {
                        queue.nativeObject.use {
                            val flow: Flow<DispatcherQueueShutdownStartingEventArgs> = queue.shutdownStarting.asFlow()
                            val first = async(start = CoroutineStart.UNDISPATCHED) { flow.first() }
                            val once = async(start = CoroutineStart.UNDISPATCHED) { queue.shutdownStarting.awaitOnce() }
                            yield()
                            var ran = false
                            try {
                                assertEquals(42, queue.enqueueAsync(DispatcherQueuePriority.High) {
                                    assertTrue(queue.hasThreadAccess)
                                    // Cancel before the queue can dispatch the nested post.
                                    async(start = CoroutineStart.UNDISPATCHED) { queue.enqueueAsync { ran = true } }.cancel()
                                    42
                                })
                                val failure = assertFailsWith<IllegalStateException> {
                                    queue.enqueueAsync { error("on queue") }
                                }
                                assertEquals("on queue", failure.message)
                                assertFalse(ran)
                            } finally {
                                val shutdown: WinRTAsyncActionReference = controller.shutdownQueueAsync()
                                shutdown.use { it.await() }
                            }
                            val args: DispatcherQueueShutdownStartingEventArgs = once.await()
                            assertEquals(args, first.await())
                            val rejected = assertFailsWith<CancellationException> { queue.enqueueAsync { ran = true } }
                            assertEquals("DispatcherQueue rejected enqueued work.", rejected.message)
                            assertFalse(ran)
                        }
                    }
                }
            }
        }
    }
}
