package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AsyncInfoPublicationTest {
    @Test
    fun completed_registration_on_either_side_of_job_publication_sees_one_complete_result() {
        val iid = WinRTAsyncInterfaceIds.AsyncActionCompletedHandler
        val failure = WinRTIllegalStateException("producer failed", KnownHResults.E_FAIL)
        for (expected in listOf(WinRTAsyncStatus.Completed, WinRTAsyncStatus.Error, WinRTAsyncStatus.Canceled)) {
            for (registerFirst in listOf(true, false)) {
                val producer = Job()
                val adapter = WinRTTaskToAsyncInfoAdapter.started<Unit>()
                val calls = mutableListOf<WinRTAsyncStatus>()
                var observed: Result<Unit>? = null
                var observedCode: HResult? = null
                val handle = WinRTDelegateBridge.createUnitDelegate(
                    iid = iid,
                    parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
                ) { args ->
                    calls += WinRTAsyncStatus.fromAbi(args[1] as Int)
                    observed = runCatching { adapter.result() }
                    observedCode = adapter.errorCode()
                }
                handle.use {
                    handle.createReference().use { reference ->
                        // Install from a Job completion callback on each side of the adapter's
                        // own callback. Both arrival orders run on this thread without sleeps.
                        val register: (Throwable?) -> Unit = {
                            adapter.setCompletedHandler(reference.pointer.asRawAddress(), iid)
                        }
                        if (registerFirst) producer.invokeOnCompletion(register)
                        adapter.attachJob(producer)
                        if (!registerFirst) producer.invokeOnCompletion(register)
                        try {
                            when (expected) {
                                WinRTAsyncStatus.Completed -> producer.complete()
                                WinRTAsyncStatus.Error -> producer.completeExceptionally(failure)
                                WinRTAsyncStatus.Canceled -> adapter.cancel()
                                WinRTAsyncStatus.Started -> error("Expected a terminal state")
                            }
                            assertEquals(listOf(expected), calls)
                            assertEquals(expected, adapter.status())
                            val result = checkNotNull(observed)
                            when (expected) {
                                WinRTAsyncStatus.Completed -> assertTrue(result.isSuccess)
                                WinRTAsyncStatus.Error -> assertEquals(failure, result.exceptionOrNull())
                                WinRTAsyncStatus.Canceled -> assertTrue(result.exceptionOrNull() is CancellationException)
                                WinRTAsyncStatus.Started -> error("Expected a terminal state")
                            }
                            assertEquals(if (expected == WinRTAsyncStatus.Error) KnownHResults.E_FAIL else KnownHResults.S_OK, observedCode)
                            assertFalse(producer.isActive)
                        } finally {
                            adapter.close()
                        }
                    }
                }
            }
        }
    }
}
