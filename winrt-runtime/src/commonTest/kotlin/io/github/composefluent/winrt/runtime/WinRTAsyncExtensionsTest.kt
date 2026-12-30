package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WinRTAsyncExtensionsTest {
    private val int = WinRTTypeSignature.int32()
    private val uint = WinRTTypeSignature.uint32()
    private val writer = WinRTAsyncResultWriter<Int> { value, out -> PlatformAbi.writeInt32(out, value) }

    // Observe the actual delegate CCW's final Release, independently of closing the async object.
    private fun trackRelease(handler: ComObjectReference?): CompletableDeferred<Unit> {
        val released = CompletableDeferred<Unit>()
        assertNotNull(handler).use {
            val binding = assertNotNull(winRTProjectionInboundBinding(it.pointer.asRawAddress().value))
            binding.host.addCleanupAction { released.complete(Unit) }
        }
        assertFalse(released.isCompleted)
        return released
    }

    @Test
    fun action_reports_unsigned_values_and_releases_progress_before_close() = runBlocking {
        val reports = mutableListOf<UInt>()
        AsyncInfo.runActionWithProgress<UInt>(this, uint, WinRTDelegateValueKind.UINT32) { _, reporter ->
            reporter.report(0u)
            reporter.report(UInt.MAX_VALUE)
        }.use { action ->
            val pending = async(start = CoroutineStart.UNDISPATCHED) { action.await { reports += it } }
            val released = trackRelease(action.getProgressHandler())
            pending.await()
            assertEquals(listOf(0u, UInt.MAX_VALUE), reports)
            assertNull(action.getProgressHandler())
            assertTrue(released.isCompleted)
        }
    }

    @Test
    fun action_error_releases_progress_and_preserves_the_failure() = runBlocking {
        supervisorScope {
            val producer = CoroutineScope(coroutineContext + CoroutineExceptionHandler { _, _ -> })
            AsyncInfo.runActionWithProgress<Int>(producer, int, WinRTDelegateValueKind.INT32) { _, reporter ->
                reporter.report(-7)
                throw WinRTIllegalStateException("producer failed", KnownHResults.E_FAIL)
            }.use { action ->
                var observed = 0
                val result = async(start = CoroutineStart.UNDISPATCHED) { action.await { observed = it } }
                val released = trackRelease(action.getProgressHandler())
                assertFailsWith<WinRTRuntimeException> { result.await() }
                assertEquals(-7, observed)
                assertNull(action.getProgressHandler())
                assertTrue(released.isCompleted)
            }
        }
    }

    @Test
    fun action_cancellation_cancels_producer_and_releases_progress() = runBlocking {
        val started = CompletableDeferred<Unit>()
        AsyncInfo.runActionWithProgress<Int>(this, int, WinRTDelegateValueKind.INT32) { _, _ ->
            started.complete(Unit)
            awaitCancellation()
        }.use { action ->
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { action.await {} }
            started.await()
            val released = trackRelease(action.getProgressHandler())
            waiting.cancelAndJoin()
            assertEquals(WinRTAsyncStatus.Canceled, action.status())
            assertNull(action.getProgressHandler())
            assertTrue(released.isCompleted)
        }
    }

    @Test
    fun closing_an_observer_does_not_clear_a_replacement() = runBlocking {
        val reports = mutableListOf<Long>()
        AsyncInfo.runActionWithProgress<Long>(this, WinRTTypeSignature.int64(), WinRTDelegateValueKind.INT64) { _, reporter ->
            reporter.report(Long.MIN_VALUE)
        }.use { action ->
            val first = action.whenProgress { error("replaced") }
            val released = trackRelease(action.getProgressHandler())
            action.whenProgress { reports += it }.use {
                first.close()
                first.close()
                assertTrue(released.isCompleted)
                action.await()
            }
            assertNull(action.getProgressHandler())
            assertEquals(listOf(Long.MIN_VALUE), reports)
        }
    }

    @Test
    fun explicit_descriptor_maps_the_progress_carrier() = runBlocking {
        val reports = mutableListOf<String>()
        val descriptor = WinRTDelegateDescriptor(
            WinRTAsyncActionWithProgressReference.progressHandlerInterfaceId(int),
            listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
        )
        AsyncInfo.runActionWithProgress<Int>(this, int, WinRTDelegateValueKind.INT32) { _, reporter ->
            reporter.report(42)
        }.use { action ->
            action.await(descriptor, { (it as Int) + 1 }) { reports += it.toString() }
            assertEquals(listOf("43"), reports)
            assertNull(action.getProgressHandler())
        }
    }

    private data class Step(val count: Long) {
        companion object : NativeStructAdapter<Step> {
            override val layout = NativeStructLayout.fromMetadata(8, 8)
            override fun read(source: RawAddress) = Step(PlatformAbi.readInt64(source))
            override fun write(value: Step, destination: RawAddress) = PlatformAbi.writeInt64(destination, value.count)
        }
    }

    @Test
    fun registered_struct_progress_uses_its_value_adapter() {
        val signature = WinRTTypeSignature.struct("Tests.Step", WinRTTypeSignature.int64())
        WinRTValueBoxingRegistration.registerStruct(Step::class, "Tests.Step", signature.render(), Step)
        val descriptor = WinRTDelegateDescriptor(
            WinRTAsyncActionWithProgressReference.progressHandlerInterfaceId(signature),
            listOf(WinRTDelegateValueKind.IUNKNOWN, WinRTDelegateValueKind.STRUCT),
            parameterStructAdapters = listOf(null, Step),
        )
        val reports = mutableListOf<Step>()
        AsyncInfo.completedActionWithProgress<Step>(signature, WinRTDelegateValueKind.STRUCT).use { action ->
            action.whenProgress { reports += it }.use {
                val pointer = assertNotNull(action.getProgressHandler()).use { it.acquireOwnedPointer() }
                assertNotNull(WinRTDelegateReference.fromAbi(pointer.asRawAddress(), descriptor)).use { delegate ->
                    delegate.invoke(listOf(action, Step(444)))
                }
            }
            assertEquals(listOf(Step(444)), reports)
            assertNull(action.getProgressHandler())
        }
    }

    private class Report(override val nativeObject: ComObjectReference) : IWinRTObject

    @Test
    fun registered_runtime_class_progress_preserves_com_identity() = runBlocking {
        val iid = Guid("cde62a64-dea0-4cdd-91a7-c29a4b3b9d12")
        val signature = WinRTTypeSignature.runtimeClass("Tests.Report", WinRTTypeSignature.guid(iid))
        WinRTTypeRegistry.register<Report>(
            projectedTypeName = "Tests.Report", iid = iid, signature = signature.render(),
            isWindowsRuntimeType = true, isRuntimeClass = true, runtimeClassName = "Tests.Report",
        )
        ComWrappersSupport.registerTypedRcwFactory(WinRTTypeHandle("Tests.Report", iid), ::Report)
        val definition = WinRTInspectableInterfaceDefinition(iid, emptyList())
        WinRTInspectableComObject(listOf(definition), runtimeClassName = "Tests.Report").use { host ->
            host.createReference(iid).use { original ->
                val initial = host.state.currentReferenceCount()
                var delivered = false
                AsyncInfo.runActionWithProgress<Report>(this, signature, WinRTDelegateValueKind.OBJECT) { _, reporter ->
                    reporter.report(Report(original))
                }.use { action ->
                    action.await { report ->
                        report.nativeObject.use { delivered = it.sameIdentity(original) }
                    }
                }
                assertTrue(delivered)
                assertEquals(initial, host.state.currentReferenceCount())
            }
        }
    }

    @Test
    fun failed_progress_registration_releases_the_delegate() {
        val producer = PendingOperation(rejectProgress = true)
        producer.operation.use { operation ->
            try {
                assertFailsWith<WinRTRuntimeException> { operation.whenProgress {} }
                assertTrue(producer.rejectedDelegateReleased)
                assertNull(operation.getProgressHandler())
            } finally {
                producer.job.cancel()
            }
        }
    }

    @Test
    fun operation_reports_double_and_releases_progress_on_all_exit_paths() = runBlocking {
        for (terminal in listOf(WinRTAsyncStatus.Completed, WinRTAsyncStatus.Error, WinRTAsyncStatus.Canceled)) {
            val producer = PendingOperation()
            producer.operation.use { operation ->
                val reports = mutableListOf<Double>()
                val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { operation.await { reports += it } }
                }
                val released = trackRelease(operation.getProgressHandler())
                producer.progress.report(7.25)
                producer.progress.report(-0.125)
                when (terminal) {
                    WinRTAsyncStatus.Completed -> {
                        producer.job.complete(Unit)
                        assertEquals(42, waiting.await().getOrThrow())
                    }
                    WinRTAsyncStatus.Error -> {
                        producer.job.completeExceptionally(WinRTIllegalStateException("failure", KnownHResults.E_FAIL))
                        assertIs<WinRTRuntimeException>(waiting.await().exceptionOrNull())
                    }
                    WinRTAsyncStatus.Canceled -> {
                        waiting.cancelAndJoin()
                        assertTrue(producer.job.isCancelled)
                    }
                    else -> error("unexpected test status")
                }
                assertEquals(terminal, operation.status())
                assertEquals(listOf(7.25, -0.125), reports)
                assertNull(operation.getProgressHandler())
                assertTrue(released.isCompleted)
            }
        }
    }

    @Test
    fun all_deferred_bridges_finish_synchronously_for_completed_operations() = runBlocking {
        AsyncInfo.completedAction().use { assertTrue(it.asDeferred(this).isCompleted) }
        AsyncInfo.completedActionWithProgress<UInt>(uint, WinRTDelegateValueKind.UINT32).use {
            assertTrue(it.asDeferred(this).isCompleted)
        }
        AsyncInfo.fromResult(17, int, writer).use {
            val result = it.asDeferred(this)
            assertTrue(result.isCompleted)
            assertEquals(17, result.await())
        }
        AsyncInfo.fromResultWithProgress<Int, UInt>(42, int, uint, WinRTDelegateValueKind.UINT32, writer).use {
            val result = it.asDeferred(this)
            assertTrue(result.isCompleted)
            assertEquals(42, result.await())
            assertNull(it.getProgressHandler())
        }
    }

    @Test
    fun pending_operation_deferred_cancels_the_underlying_job() = runBlocking {
        val producer = PendingOperation()
        producer.operation.use { source ->
            val iid = WinRTAsyncOperationReference.interfaceId(int)
            WinRTAsyncProjectionInterop.operation(
                source.queryOwnedInterfaceAbi(iid), int, PlatformAbi::allocateInt32Slot, PlatformAbi::readInt32,
            ).use { plain ->
                val deferred = plain.asDeferred(this)
                assertFalse(deferred.isCompleted)
                deferred.cancelAndJoin()
                assertTrue(producer.job.isCancelled)
                assertEquals(WinRTAsyncStatus.Canceled, plain.status())
            }
        }
    }

    @Test
    fun deferred_and_winrt_cancellation_propagate_in_both_directions() = runBlocking {
        withTimeout(5_000) {
            AsyncInfo.runAction(this) { awaitCancellation() }.use { action ->
                action.asDeferred(this).cancelAndJoin()
                assertEquals(WinRTAsyncStatus.Canceled, action.status())
            }
            AsyncInfo.runActionWithProgress<UInt>(this, uint, WinRTDelegateValueKind.UINT32) { _, _ ->
                awaitCancellation()
            }.use { action ->
                action.asDeferred(this).cancelAndJoin()
                assertEquals(WinRTAsyncStatus.Canceled, action.status())
            }
            PendingOperation().operation.use { operation ->
                operation.asDeferred(this).cancelAndJoin()
                assertEquals(WinRTAsyncStatus.Canceled, operation.status())
            }
            AsyncInfo.canceledOperation(int, writer).use { operation ->
                val canceled = operation.asDeferred(this)
                assertTrue(canceled.isCancelled)
                assertFailsWith<CancellationException> { canceled.await() }
            }
            val producer = PendingOperation()
            producer.operation.use { operation ->
                val result = operation.asDeferred(this)
                producer.job.cancel()
                assertFailsWith<CancellationException> { result.await() }
                assertTrue(result.isCancelled)
            }
        }
    }

    // AsyncInfo only exposes terminal operations with progress. Drive the real adapter
    // through an IAsyncOperationWithProgress<Int, Double> vtable for the pending case.
    private class PendingOperation(rejectProgress: Boolean = false) {
        var rejectedDelegateReleased = false
        val job = CompletableDeferred<Unit>()
        private val adapter = WinRTTaskToAsyncInfoAdapter.started<Unit>()
        val progress = WinRTAsyncProgressReporter<Double>(adapter, WinRTDelegateValueKind.DOUBLE)
        val operation: WinRTAsyncOperationWithProgressReference<Int, Double>

        init {
            val result = WinRTTypeSignature.int32()
            val value = WinRTTypeSignature.float64()
            val iid = WinRTAsyncOperationWithProgressReference.interfaceId(result, value)
            val progressId = WinRTAsyncOperationWithProgressReference.progressHandlerInterfaceId(result, value)
            val completedId = WinRTAsyncOperationWithProgressReference.completedHandlerInterfaceId(result, value)
            val plainCompletedId = WinRTAsyncOperationReference.completedHandlerInterfaceId(result)
            val getResults = pointerMethod { adapter.result(); PlatformAbi.writeInt32(it, 42) }
            val plain = listOf(
                pointerMethod { adapter.setCompletedHandler(it, plainCompletedId) },
                pointerMethod(adapter::getCompletedHandler),
                getResults,
            )
            val methods = listOf(
                pointerMethod { pointer ->
                    if (rejectProgress) {
                        checkNotNull(winRTProjectionInboundBinding(pointer.value)).host.addCleanupAction {
                            rejectedDelegateReleased = true
                        }
                        throw WinRTIllegalStateException("rejected", KnownHResults.E_FAIL)
                    }
                    adapter.setProgressHandler(pointer, progressId)
                },
                pointerMethod(adapter::getProgressHandler),
                pointerMethod { adapter.setCompletedHandler(it, completedId) },
                pointerMethod(adapter::getCompletedHandler),
                getResults,
            )
            val info = listOf(
                pointerMethod { PlatformAbi.writeInt32(it, adapter.id().toInt()) },
                pointerMethod { PlatformAbi.writeInt32(it, adapter.status().abiValue) },
                pointerMethod { PlatformAbi.writeInt32(it, adapter.errorCode().value) },
                WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { _ -> adapter.cancel(); 0 },
                WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { _ -> adapter.close(); 0 },
            )
            val host = WinRTInspectableComObject(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(iid, methods),
                    WinRTInspectableInterfaceDefinition(WinRTAsyncOperationReference.interfaceId(result), plain),
                    WinRTInspectableInterfaceDefinition(WinRTAsyncInterfaceIds.IAsyncInfo, info),
                ),
                managedValue = adapter,
                cleanupAction = WinRTTaskToAsyncInfoAdapter.releaseHandlersOnFinalRelease,
            )
            adapter.attachHost(host)
            adapter.attachJob(job)
            operation = WinRTAsyncProjectionInterop.operationWithProgress(
                host.detachReference(iid), result, value, PlatformAbi::allocateInt32Slot, PlatformAbi::readInt32,
            )
        }

        private fun pointerMethod(block: (RawAddress) -> Unit) =
            WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { arguments ->
                block(arguments.single() as RawAddress)
                KnownHResults.S_OK.value
            }
    }
}
