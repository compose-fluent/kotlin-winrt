package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WinRTAsyncInteropTest {
    @Test
    fun borrowed_async_inputs_survive_the_callback_and_preserve_null() {
        if (!PlatformRuntime.isWindows) return
        val signature = WinRTTypeSignature.int32()
        fun <T : WinRTAsyncInfoReference> verify(source: T, project: (RawAddress) -> T?, read: (T) -> Unit) {
            assertNull(project(RawAddress.Null))
            val pointer = source.pointer.asRawAddress()
            var releases = 0
            checkNotNull(WinRTInspectableComObject.findRegisteredInboundBinding(pointer)).host.addCleanupAction { releases++ }
            val retained = checkNotNull(project(pointer))
            retained.use {
                assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                source.comPtr.close()
                assertEquals(0, releases)
                read(it)
            }
            assertEquals(1, releases)
        }
        verify(AsyncInfo.completedAction(), WinRTAsyncProjectionInterop::fromBorrowedAction) { it.getResults() }
        val operation = AsyncInfo.fromResult(7, signature) { value, out -> PlatformAbi.writeInt32(out, value) }
        verify(operation, { pointer ->
            WinRTAsyncProjectionInterop.fromBorrowedOperation<Int>(
                pointer,
                WinRTAsyncOperationReference.interfaceId(signature),
                WinRTAsyncOperationReference.completedHandlerInterfaceId(signature),
            ) { result -> result.comPtr.withCallPointer { instance ->
                RawAbiResultSupport.int32Result { out ->
                    ComVtableInvoker.invokeArgs(instance, WinRTAsyncOperationVftblSlots.GetResults, out)
                }
            } }
        }) { assertEquals(7, it.getResults()) }
    }

    // Generated C++/WinRT consume methods adopt the async pointer written by the producer.
    @Test
    fun generated_async_output_factories_consume_one_reference_and_preserve_the_result() {
        if (!PlatformRuntime.isWindows) return
        val signature = WinRTTypeSignature.int32()
        val writer = WinRTAsyncResultWriter<Int> { value, out -> PlatformAbi.writeInt32(out, value) }

        fun readResult(value: WinRTAsyncInfoReference, slot: Int) = value.comPtr.withCallPointer { pointer ->
            RawAbiResultSupport.int32Result { out -> ComVtableInvoker.invokeArgs(pointer, slot, out) }
        }

        fun <T : WinRTAsyncInfoReference> verify(source: T, adopt: (RawAddress) -> T, read: (T) -> Unit) {
            val pointer = source.pointer.asRawAddress()
            WinRTPlatformApi.addRefRaw(pointer)
            try {
                WinRTPlatformApi.addRefRaw(pointer)
                source.comPtr.close()
                adopt(pointer).use { projected ->
                    assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                    assertEquals(WinRTAsyncStatus.Completed, projected.status())
                    read(projected)
                }
            } finally {
                assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
            }
        }

        verify(AsyncInfo.completedAction(), WinRTAsyncProjectionInterop::fromOwnedAction) { it.getResults() }
        verify(AsyncInfo.completedActionWithProgress<Int>(signature, WinRTDelegateValueKind.INT32), { pointer ->
            WinRTAsyncProjectionInterop.fromOwnedActionWithProgress<Int>(
                pointer,
                WinRTAsyncActionWithProgressReference.interfaceId(signature),
                WinRTAsyncActionWithProgressReference.progressHandlerInterfaceId(signature),
                WinRTAsyncActionWithProgressReference.completedHandlerInterfaceId(signature),
            )
        }) { it.getResults() }
        verify(AsyncInfo.fromResult(7, signature, writer), { pointer ->
            WinRTAsyncProjectionInterop.fromOwnedOperation<Int>(
                pointer,
                WinRTAsyncOperationReference.interfaceId(signature),
                WinRTAsyncOperationReference.completedHandlerInterfaceId(signature),
            ) { readResult(it, WinRTAsyncOperationVftblSlots.GetResults) }
        }) { assertEquals(7, it.getResults()) }
        verify(AsyncInfo.fromResultWithProgress<Int, Int>(-3, signature, signature, WinRTDelegateValueKind.INT32, writer), { pointer ->
            WinRTAsyncProjectionInterop.fromOwnedOperationWithProgress<Int, Int>(
                pointer,
                WinRTAsyncOperationWithProgressReference.interfaceId(signature, signature),
                WinRTAsyncOperationWithProgressReference.progressHandlerInterfaceId(signature, signature),
                WinRTAsyncOperationWithProgressReference.completedHandlerInterfaceId(signature, signature),
            ) { readResult(it, WinRTAsyncOperationWithProgressVftblSlots.GetResults) }
        }) { assertEquals(-3, it.getResults()) }
    }

    // IAsyncOperation<T> has one vtable per closed T. ABI output always uses the
    // current adapter's writer, including when a second object reuses the same layout.
    @Test
    fun shared_async_operation_layout_uses_the_writer_of_each_instance() {
        if (!PlatformRuntime.isWindows) return
        val signature = WinRTTypeSignature.int32()
        fun operation(offset: Int) = AsyncInfo.fromResult(17, signature) { value, out ->
            PlatformAbi.writeInt32(out, value + offset)
        }
        operation(3).use { first ->
            operation(8).use { second ->
                PlatformAbi.confinedScope().use { scope ->
                    val out = PlatformAbi.allocateInt32Slot(scope)
                    fun read(value: WinRTAsyncOperationReference<Int>): Int {
                        val hr = value.comPtr.withCallPointer { ComVtableInvoker.invokeArgs(it, WinRTAsyncOperationVftblSlots.GetResults, out) }
                        assertEquals(KnownHResults.S_OK.value, hr)
                        return PlatformAbi.readInt32(out)
                    }
                    assertEquals(20, read(first))
                    assertEquals(25, read(second))
                    assertEquals(17, first.getResults())
                    assertEquals(17, second.getResults())
                    assertEquals(20, read(first))
                }
            }
        }
    }

    @Test
    fun a_failed_primary_projection_releases_only_the_transferred_ccw_reference() {
        if (!PlatformRuntime.isWindows) return
        val iid = WinRTAsyncInterfaceIds.IAsyncAction
        val host = WinRTInspectableComObject(
            listOf(WinRTInspectableInterfaceDefinition(iid, emptyList())),
            defaultInterfaceId = iid,
            managedValue = Any(),
            initialNativeReference = true,
        )
        val witness = host.acquireReference(iid)
        try {
            val failure = IllegalStateException("projection failed")
            val thrown = assertFailsWith<IllegalStateException> {
                host.projectOwnedPrimary<Unit> { owner ->
                    owner.withCallPointer { assertEquals(witness, it.asRawAddress()) }
                    assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(witness))
                    throw failure
                }
            }
            assertTrue(thrown === failure)
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(witness))
        } finally {
            assertEquals(0u, WinRTPlatformApi.releaseRaw(witness))
        }
    }

    @Test
    fun final_async_abi_release_retires_handlers_without_explicit_close() {
        if (!PlatformRuntime.isWindows) return
        val signature = WinRTTypeSignature.int32()
        val action = AsyncInfo.completedActionWithProgress<Int>(signature, WinRTDelegateValueKind.INT32)
        val pointer = action.pointer.asRawAddress()
        val adapter = checkNotNull(WinRTInspectableComObject.findManagedValue(pointer))
        var completedReleased = 0
        var progressReleased = 0
        try {
            action.whenCompleted { _, _ -> }.use { handler ->
                handler.addCleanupAction { completedReleased++ }
            }
            WinRTDelegateBridge.createUnitDelegate(
                iid = WinRTAsyncActionWithProgressReference.progressHandlerInterfaceId(signature),
                parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
            ) {}.use { handler ->
                handler.addCleanupAction { progressReleased++ }
                handler.createReference().use(action::setProgressHandler)
            }
            // The consumer releases its ABI owner without ever calling IAsyncInfo.Close.
            WinRTPlatformApi.addRefRaw(pointer)
            try {
                action.comPtr.close()
                assertEquals(0, completedReleased)
                assertEquals(0, progressReleased)
            } finally {
                assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
            }
            assertEquals(1, completedReleased)
            assertEquals(1, progressReleased)
        } finally {
            action.comPtr.close()
            winRTKeepAlive(adapter)
        }
    }

    // C++/WinRT transfers the completed coroutine's remaining reference to the caller.
    // CsWinRT TaskToAsync adapters likewise keep the pending producer alive through notification.
    @Test
    fun completed_async_factories_transfer_the_only_native_reference() {
        if (!PlatformRuntime.isWindows) return
        val signature = WinRTTypeSignature.int32()
        val writer = WinRTAsyncResultWriter<Int> { value, out -> PlatformAbi.writeInt32(out, value) }
        val operations = listOf(
            AsyncInfo.completedAction(),
            AsyncInfo.completedActionWithProgress<Int>(signature, WinRTDelegateValueKind.INT32),
            AsyncInfo.fromResult(7, signature, writer),
            AsyncInfo.fromResultWithProgress<Int, Int>(7, signature, signature, WinRTDelegateValueKind.INT32, writer),
        )
        for (operation in operations) {
            val pointer = operation.pointer.asRawAddress()
            WinRTPlatformApi.addRefRaw(pointer)
            try {
                // The Win64 AddRef fast path can report the stored count, which
                // includes the host's internal baseline. Probe visible COM owners.
                assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                operation.close()
            } finally {
                assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
            }
        }
    }

    @Test
    fun running_action_keeps_one_producer_reference_until_the_job_completes() {
        if (!PlatformRuntime.isWindows) return
        runBlocking {
            val pointer = kotlinx.coroutines.coroutineScope {
                val action = AsyncInfo.runAction(this) { kotlinx.coroutines.yield() }
                val abi = action.pointer.asRawAddress()
                WinRTPlatformApi.addRefRaw(abi)
                assertEquals(3u, WinRTInspectableComObject.tryProbeReferenceCount(abi))
                // Drop the interface without requesting cancellation or IAsyncInfo.Close.
                action.comPtr.close()
                abi
            }
            assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
        }
    }

    // The native consume<IAsyncInfo>::Close shim releases its queried interface even on error.
    @Test
    fun final_async_close_releases_the_queried_interface_and_preserves_its_hresult() {
        if (!PlatformRuntime.isWindows) return
        val primary = WinRTAsyncInterfaceIds.IAsyncAction
        var closeCalls = 0
        var closeResult = KnownHResults.S_OK
        val read = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            PlatformAbi.writeInt32(args.single() as RawAddress, 13)
            KnownHResults.S_OK.value
        }
        val cancel = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { KnownHResults.S_OK.value }
        val close = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) {
            closeCalls++
            closeResult.value
        }
        val info = WinRTInspectableInterfaceDefinition(WinRTAsyncInterfaceIds.IAsyncInfo, listOf(read, read, read, cancel, close))
        for (cached in listOf(false, true)) {
            for (result in listOf(KnownHResults.S_OK, KnownHResults.E_ACCESSDENIED)) {
                closeResult = result
                val host = WinRTInspectableComObject(
                    listOf(WinRTInspectableInterfaceDefinition(primary, emptyList()), info),
                    defaultInterfaceId = primary,
                    initialNativeReference = true,
                )
                val witness = host.acquireReference(primary)
                val owner = createProjectedResultOwner(witness.asRawComPtr(), primary, WinRTObjectReferenceMarshalingType.Agile)
                val action = WinRTAsyncActionReference(owner)
                try {
                    if (cached) assertEquals(13u, action.id())
                    val before = closeCalls
                    if (result == KnownHResults.S_OK) action.close()
                    else assertEquals(result, assertFailsWith<WinRTRuntimeException> { action.close() }.hResult)
                    assertTrue(action.isDisposed)
                    assertEquals(cached, action.hasAsyncInfoReference())
                    action.close()
                    assertEquals(before + 1, closeCalls)
                } finally {
                    assertEquals(0u, WinRTPlatformApi.releaseRaw(witness))
                }
            }
        }
    }

    @Test
    fun optional_status_query_distinguishes_an_absent_interface_from_a_failed_getter() {
        if (!PlatformRuntime.isWindows) return
        val iid = guidOf("07b605b3-9bb7-405d-94bb-2052b267ae24")
        var hr = KnownHResults.S_OK
        var calls = 0
        val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            calls++
            PlatformAbi.writeInt32(args.single() as RawAddress, -7)
            hr.value
        }
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, listOf(getter))),
        ).use { host ->
            host.createReference(iid).use { reference ->
                WinRTPlatformApi.addRefRaw(reference.pointer.asRawAddress())
                ComPtr.createForOwnedAbi(reference.pointer, iid, WinRTObjectReferenceMarshalingType.Agile).use { owner ->
                    assertTrue(owner.support.canUseScopedQueryInterfaceLease)
                    assertNull(owner.readOptionalQueriedInt32(WinRTAsyncInterfaceIds.IAsyncInfo, 6))
                    assertEquals(-7, owner.readOptionalQueriedInt32(iid, 6))
                    hr = KnownHResults.E_NOINTERFACE
                    val error = assertFailsWith<WinRTRuntimeException> { owner.readOptionalQueriedInt32(iid, 6) }
                    assertEquals(hr, error.hResult)
                    assertEquals(2, calls)
                }
            }
        }
    }

    @Test
    fun async_status_maps_abi_values() {
        assertEquals(WinRTAsyncStatus.Started, WinRTAsyncStatus.fromAbi(0))
        assertEquals(WinRTAsyncStatus.Completed, WinRTAsyncStatus.fromAbi(1))
        assertEquals(WinRTAsyncStatus.Canceled, WinRTAsyncStatus.fromAbi(2))
        assertEquals(WinRTAsyncStatus.Error, WinRTAsyncStatus.fromAbi(3))
    }

    @Test
    fun delegate_bridge_supports_int32_async_status_argument() {
        var capturedStatus: WinRTAsyncStatus? = null
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = WinRTAsyncInterfaceIds.AsyncActionCompletedHandler,
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
        ) { args ->
            capturedStatus = WinRTAsyncStatus.fromAbi(args[1] as Int)
        }

        handle.use {
            it.invokeAbiForTesting(listOf(PlatformAbi.nullPointer, WinRTAsyncStatus.Completed.abiValue))
        }

        assertEquals(WinRTAsyncStatus.Completed, capturedStatus)
    }

    @Test
    fun native_completed_entry_keeps_the_registered_receiver_and_translates_invalid_status() {
        if (!PlatformRuntime.isWindows) return
        PlatformAbi.confinedScope().use { scope ->
            val registered = FakeAsyncActionReference(scope, WinRTAsyncStatus.Started)
            val observed = mutableListOf<WinRTAsyncStatus>()
            registered.whenCompleted { receiver, status ->
                assertTrue(receiver === registered)
                observed.add(status)
            }.use { handle ->
                handle.invokeForTesting(listOf(null, WinRTAsyncStatus.Started.abiValue))
                handle.invokeAbiForTesting(listOf(PlatformAbi.nullPointer, WinRTAsyncStatus.Completed.abiValue))
                AsyncInfo.completedAction().use { differentSender ->
                    handle.createReference().use { reference ->
                        val signature = handle.descriptor.functionSignature
                        fun invoke(status: Int): HResult {
                            val words = ComAbiWord.fromDynamicArgs(
                                signature.explicitParameterKinds, listOf(differentSender.pointer.asRawAddress(), status),
                            )
                            return HResult(reference.comPtr.invokeGeneric(WinRTDelegateVftblSlots.Invoke, signature, words))
                        }
                        assertEquals(KnownHResults.S_OK, invoke(WinRTAsyncStatus.Canceled.abiValue))
                        assertEquals(KnownHResults.S_OK, invoke(WinRTAsyncStatus.Error.abiValue))
                        assertEquals(KnownHResults.E_INVALIDARG, invoke(-1))
                        assertEquals(KnownHResults.E_INVALIDARG, invoke(Int.MAX_VALUE))
                    }
                }
            }
            assertEquals(listOf(WinRTAsyncStatus.Started, WinRTAsyncStatus.Completed, WinRTAsyncStatus.Canceled, WinRTAsyncStatus.Error), observed)
        }
    }

    @Test
    fun async_action_await_completes_immediately_when_already_completed() {
        PlatformAbi.confinedScope().use { scope ->
            val action = FakeAsyncActionReference(scope, WinRTAsyncStatus.Completed)

            runBlocking {
                action.await()
            }

            assertTrue(action.resultsCalled)
        }
    }

    @Test
    fun async_action_await_registers_completed_callback_and_cancels_underlying_info() {
        PlatformAbi.confinedScope().use { scope ->
            val action = FakeAsyncActionReference(scope, WinRTAsyncStatus.Started)

            runBlocking {
                val awaitJob = launch(start = CoroutineStart.UNDISPATCHED) { action.await() }
                assertFalse(awaitJob.isCompleted)

                action.complete(WinRTAsyncStatus.Completed)
                awaitJob.join()
                assertTrue(action.resultsCalled)
                assertTrue(action.completedHandlerClosed())

                val cancelledAction = FakeAsyncActionReference(scope, WinRTAsyncStatus.Started)
                val cancelledJob = launch(start = CoroutineStart.UNDISPATCHED) { cancelledAction.await() }
                cancelledJob.cancel()
                cancelledJob.join()
                assertTrue(cancelledAction.cancelCalled)
                assertTrue(cancelledAction.completedHandlerClosed())
            }
        }
    }

    @Test
    fun a_handler_returned_after_reentrant_completion_or_cancellation_is_closed() {
        // C++/WinRT's await_adapter installs Completed in await_suspend. WinRT
        // can run the callback immediately, while the setter is still on the stack.
        PlatformAbi.confinedScope().use { scope ->
            runBlocking {
                val action = FakeAsyncActionReference(scope, WinRTAsyncStatus.Started)
                action.afterRegistration = { it.complete(WinRTAsyncStatus.Completed) }
                action.await()
                assertTrue(action.resultsCalled)
                assertTrue(action.completedHandlerClosed())

                val parent = Job()
                val cancelled = FakeAsyncActionReference(scope, WinRTAsyncStatus.Started)
                cancelled.afterRegistration = { parent.cancel() }
                val job = launch(parent, start = CoroutineStart.UNDISPATCHED) { cancelled.await() }
                job.join()
                assertTrue(job.isCancelled)
                assertTrue(cancelled.cancelCalled)
                assertTrue(cancelled.completedHandlerClosed())
            }
        }
    }

    // CsWinRT Windows.Foundation.cs AsTask checks Completed before constructing the bridge.
    // Kotlin retains a cancellable continuation so this path must still honor cancellation.
    @Test
    fun completed_await_resolves_the_job_once_and_checks_it_on_both_sides_of_get_results() {
        PlatformAbi.confinedScope().use { scope ->
            val completed = WinRTAsyncStatus.Completed
            fun checkAwait(hasJob: Boolean = true, block: suspend (Job) -> Unit): Result<Unit> {
                val parent = Job()
                var reads = 0
                var checks = 0
                val observed = object : Job by parent {
                    override val isActive: Boolean get() {
                        checks++
                        return parent.isActive
                    }
                }
                val observedContext = object : CoroutineContext by EmptyCoroutineContext {
                    @Suppress("UNCHECKED_CAST")
                    override fun <E : CoroutineContext.Element> get(key: CoroutineContext.Key<E>): E? {
                        if (key != Job) return null
                        reads++
                        return if (hasJob) observed as E else null
                    }
                }
                var outcome: Result<Unit>? = null
                block.startCoroutine(parent, object : Continuation<Unit> {
                    override val context: CoroutineContext = observedContext
                    override fun resumeWith(result: Result<Unit>) { outcome = result }
                })
                parent.cancel()
                assertEquals(1, reads)
                assertEquals(if (hasJob) 2 else 0, checks)
                return checkNotNull(outcome)
            }
            checkAwait { FakeAsyncActionReference(scope, completed).await() }.getOrThrow()
            checkAwait { assertEquals("value", FakeAsyncOperationReference(scope, completed, "value").await()) }.getOrThrow()
            checkAwait { FakeAsyncActionWithProgressReference(scope, completed).await() }.getOrThrow()
            checkAwait {
                assertEquals("progress", FakeAsyncOperationWithProgressReference(scope, completed, "progress").await())
            }.getOrThrow()
            checkAwait(hasJob = false) { FakeAsyncActionReference(scope, completed).await() }.getOrThrow()
            val failure = checkAwait { job ->
                val operation = FakeAsyncOperationReference(scope, completed, "unused",
                    resultsFailure = IllegalStateException("GetResults failed"))
                operation.onResults = { job.cancel() }
                operation.await()
            }
            assertFailsWith<CancellationException> { failure.getOrThrow() }
        }
    }

    @Test
    fun already_completed_await_preserves_cancellation_during_get_results() {
        PlatformAbi.confinedScope().use { scope ->
            runBlocking {
                val parent = Job()
                val action = FakeAsyncActionReference(
                    scope,
                    WinRTAsyncStatus.Completed,
                    onResults = { parent.cancel() },
                )
                var returned = false
                val waiter = launch(parent, start = CoroutineStart.UNDISPATCHED) {
                    action.await()
                    returned = true
                }
                waiter.join()
                assertTrue(action.resultsCalled)
                assertTrue(waiter.isCancelled)
                assertFalse(returned)
            }
        }
    }

    @Test
    fun already_cancelled_await_still_cancels_underlying_action() {
        PlatformAbi.confinedScope().use { scope ->
            runBlocking {
                val parent = Job().apply { cancel() }
                val action = FakeAsyncActionReference(scope, WinRTAsyncStatus.Completed)
                val waiter = launch(parent, start = CoroutineStart.UNDISPATCHED) { action.await() }
                waiter.join()
                assertTrue(waiter.isCancelled)
                assertTrue(action.cancelCalled)
                assertFalse(action.resultsCalled)
            }
        }
    }

    @Test
    fun already_completed_progress_variants_return_results_without_waiting() {
        PlatformAbi.confinedScope().use { scope ->
            val action = FakeAsyncActionWithProgressReference(scope, WinRTAsyncStatus.Completed)
            val operation = FakeAsyncOperationWithProgressReference(scope, WinRTAsyncStatus.Completed, "result")
            runBlocking {
                action.await()
                assertEquals("result", operation.await())
            }
            assertTrue(action.resultsCalled)
            assertTrue(operation.resultsCalled)
        }
    }

    @Test
    fun already_completed_variants_propagate_get_results_failure() {
        PlatformAbi.confinedScope().use { scope ->
            val failure = WinRTIllegalStateException("get results failed", KnownHResults.E_FAIL)
            val action = FakeAsyncActionReference(scope, WinRTAsyncStatus.Completed, resultsFailure = failure)
            val operation = FakeAsyncOperationReference(scope, WinRTAsyncStatus.Completed, "unused", resultsFailure = failure)
            val actionWithProgress = FakeAsyncActionWithProgressReference(scope, WinRTAsyncStatus.Completed, resultsFailure = failure)
            val operationWithProgress = FakeAsyncOperationWithProgressReference(scope, WinRTAsyncStatus.Completed, "unused", resultsFailure = failure)
            runBlocking {
                assertEquals(failure, assertFailsWith<WinRTIllegalStateException> { action.await() })
                assertEquals(failure, assertFailsWith<WinRTIllegalStateException> { operation.await() })
                assertEquals(failure, assertFailsWith<WinRTIllegalStateException> { actionWithProgress.await() })
                assertEquals(failure, assertFailsWith<WinRTIllegalStateException> { operationWithProgress.await() })
            }
        }
    }

    @Test
    fun async_action_when_completed_closes_delegate_when_registration_fails() {
        PlatformAbi.confinedScope().use { scope ->
            val failure = WinRTIllegalStateException(
                "completed handler already assigned",
                KnownHResults.E_ILLEGAL_DELEGATE_ASSIGNMENT,
            )
            val action = FakeAsyncActionReference(
                scope = scope,
                statusState = WinRTAsyncStatus.Started,
                registrationFailure = failure,
            )

            try {
                action.whenCompleted { _, _ -> }
            } catch (error: WinRTIllegalStateException) {
                assertEquals(failure, error)
                assertTrue(action.completedHandlerClosed())
                return
            }

            throw AssertionError("Expected completed-handler registration failure.")
        }
    }

    private fun assertGetResultsFailure(
        failure: WinRTIllegalStateException,
        complete: (WinRTAsyncStatus) -> Unit,
        awaitResult: suspend () -> Unit,
    ) = runBlocking {
        // A cancelled child can still join normally. Observe its actual failure in the parent.
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { awaitResult() }.exceptionOrNull()
        }
        complete(WinRTAsyncStatus.Completed)
        assertEquals(failure, pending.await())
    }

    private fun assertWinRTCancellation(kind: String, awaitResult: suspend () -> Unit) = runBlocking {
        val error = assertFailsWith<CancellationException> { awaitResult() }
        assertEquals("WinRT async $kind was canceled.", error.message)
    }

    @Test
    fun async_action_await_faults_and_closes_completed_handler_when_get_results_fails() {
        PlatformAbi.confinedScope().use { scope ->
            val failure = WinRTIllegalStateException("get results failed", KnownHResults.E_FAIL)
            val action = FakeAsyncActionReference(scope, WinRTAsyncStatus.Started, resultsFailure = failure)

            assertGetResultsFailure(failure, action::complete) { action.await() }
            assertTrue(action.resultsCalled)
            assertTrue(action.completedHandlerClosed())
        }
    }

    @Test
    fun async_action_await_maps_error_cancelled_to_coroutine_cancellation() {
        PlatformAbi.confinedScope().use { scope ->
            val action = FakeAsyncActionReference(
                scope, WinRTAsyncStatus.Error, errorCode = KnownHResults.ERROR_CANCELLED,
            )
            assertWinRTCancellation("action") { action.await() }
        }
    }

    @Test
    fun async_join_uses_common_await_owner() {
        PlatformAbi.confinedScope().use { scope ->
            val action = FakeAsyncActionReference(scope, WinRTAsyncStatus.Completed)
            action.join()
            assertTrue(action.resultsCalled)

            val operation = FakeAsyncOperationReference(
                scope = scope,
                statusState = WinRTAsyncStatus.Completed,
                result = "joined",
            )
            assertEquals("joined", operation.join())
            assertTrue(operation.resultsCalled)
        }
    }

    @Test
    fun async_info_factory_exposes_completed_and_failed_action_as_winrt_async_action() {
        var capturedStatus: WinRTAsyncStatus? = null
        val completedHandler = WinRTDelegateBridge.createUnitDelegate(
            iid = WinRTAsyncInterfaceIds.AsyncActionCompletedHandler,
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
        ) { args ->
            capturedStatus = WinRTAsyncStatus.fromAbi(args[1] as Int)
        }

        completedHandler.use { handle ->
            AsyncInfo.completedAction().use { action ->
                assertEquals(WinRTAsyncStatus.Completed, action.status())
                assertFalse(action.hasAsyncInfoReference())
                val count = WinRTInspectableComObject.tryProbeReferenceCount(action.pointer.asRawAddress())
                val id = action.id()
                assertTrue(id != 0u)
                assertEquals(id, action.id())
                assertFalse(action.hasAsyncInfoReference())
                assertEquals(count, WinRTInspectableComObject.tryProbeReferenceCount(action.pointer.asRawAddress()))
                action.queryInterface(WinRTAsyncInterfaceIds.IAsyncInfo).getOrThrow().use { asyncInfo ->
                    assertEquals(WinRTAsyncInterfaceIds.IAsyncInfo, asyncInfo.interfaceId)
                }
                handle.createReference().use(action::setCompletedHandler)
                action.getResults()

                // An independently adopted ABI result knows only its primary pointer.
                // Its first Id resolves IAsyncInfo and repeated reads share that owner.
                WinRTAsyncActionReference(action.acquireOwnedPointer().asRawAddress()).use { external ->
                    assertFalse(external.hasAsyncInfoReference())
                    assertEquals(id, external.id())
                    assertTrue(external.hasAsyncInfoReference())
                    val afterQuery = WinRTInspectableComObject.tryProbeReferenceCount(action.pointer.asRawAddress())
                    assertEquals(id, external.id())
                    assertEquals(afterQuery, WinRTInspectableComObject.tryProbeReferenceCount(action.pointer.asRawAddress()))
                }
            }
        }
        assertEquals(WinRTAsyncStatus.Completed, capturedStatus)

        AsyncInfo.actionFromException(WinRTAccessDeniedException("denied", KnownHResults.E_ACCESSDENIED)).use { action ->
            assertEquals(WinRTAsyncStatus.Error, action.status())
            assertEquals(KnownHResults.E_ACCESSDENIED, action.errorCode())
        }
    }

    @Test
    fun task_to_async_completed_handler_can_read_terminal_result_when_set_after_completion() {
        val resultSignature = WinRTTypeSignature.int32()
        val operation = AsyncInfo.fromResult(
            result = 42,
            resultSignature = resultSignature,
            resultWriter = WinRTAsyncResultWriter { value, resultOut ->
                PlatformAbi.writeInt32(resultOut, value)
            },
        )
        var capturedStatus: WinRTAsyncStatus? = null
        var capturedResult: Int? = null
        val completedHandler = WinRTDelegateBridge.createUnitDelegate(
            iid = WinRTAsyncOperationReference.completedHandlerInterfaceId(resultSignature),
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
        ) { args ->
            capturedStatus = WinRTAsyncStatus.fromAbi(args[1] as Int)
            capturedResult = operation.getResults()
        }

        operation.use { asyncOperation ->
            completedHandler.use { handle ->
                handle.createReference().use(asyncOperation::setCompletedHandler)
            }
        }

        assertEquals(WinRTAsyncStatus.Completed, capturedStatus)
        assertEquals(42, capturedResult)
    }

    @Test
    fun task_to_async_completed_handler_rejects_second_assignment() {
        val firstHandler = WinRTDelegateBridge.createUnitDelegate(
            iid = WinRTAsyncInterfaceIds.AsyncActionCompletedHandler,
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
        ) { }
        val secondHandler = WinRTDelegateBridge.createUnitDelegate(
            iid = WinRTAsyncInterfaceIds.AsyncActionCompletedHandler,
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
        ) { }

        firstHandler.use { first ->
            secondHandler.use { second ->
                AsyncInfo.completedAction().use { action ->
                    first.createReference().use { reference ->
                        val firstHr = ComVtableInvoker.invokeArgs(
                            action.pointer,
                            WinRTAsyncActionVftblSlots.PutCompleted,
                            reference.pointer,
                        )
                        assertEquals(KnownHResults.S_OK.value, firstHr)
                    }

                    second.createReference().use { reference ->
                        val secondHr = ComVtableInvoker.invokeArgs(
                            action.pointer,
                            WinRTAsyncActionVftblSlots.PutCompleted,
                            reference.pointer,
                        )
                        assertEquals(KnownHResults.E_ILLEGAL_DELEGATE_ASSIGNMENT.value, secondHr)
                    }
                }
            }
        }
    }

    @Test
    fun task_to_async_close_matches_terminal_state_rules() {
        AsyncInfo.runAction(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)) {
            kotlinx.coroutines.awaitCancellation()
        }.use { action ->
            action.queryInterface(WinRTAsyncInterfaceIds.IAsyncInfo).getOrThrow().use { asyncInfo ->
                val startedCloseHr = ComVtableInvoker.invoke(asyncInfo.pointer, WinRTAsyncInfoVftblSlots.Close)
                assertEquals(KnownHResults.E_ILLEGAL_STATE_CHANGE.value, startedCloseHr)

                val statusHr = PlatformAbi.confinedScope().use { scope ->
                    val statusOut = PlatformAbi.allocateInt32Slot(scope)
                    ComVtableInvoker.invokeArgs(asyncInfo.pointer, WinRTAsyncInfoVftblSlots.Status, statusOut)
                }
                assertEquals(KnownHResults.S_OK.value, statusHr)
            }

            action.cancel()
        }

        AsyncInfo.completedAction().use { action ->
            action.queryInterface(WinRTAsyncInterfaceIds.IAsyncInfo).getOrThrow().use { asyncInfo ->
                val closeHr = ComVtableInvoker.invoke(asyncInfo.pointer, WinRTAsyncInfoVftblSlots.Close)
                assertEquals(KnownHResults.S_OK.value, closeHr)

                val statusHr = PlatformAbi.confinedScope().use { scope ->
                    val statusOut = PlatformAbi.allocateInt32Slot(scope)
                    ComVtableInvoker.invokeArgs(asyncInfo.pointer, WinRTAsyncInfoVftblSlots.Status, statusOut)
                }
                assertEquals(KnownHResults.E_ILLEGAL_METHOD_CALL.value, statusHr)

                val idHr = PlatformAbi.confinedScope().use { scope ->
                    val idOut = PlatformAbi.allocateInt32Slot(scope)
                    ComVtableInvoker.invokeArgs(asyncInfo.pointer, WinRTAsyncInfoVftblSlots.Id, idOut)
                }
                assertEquals(KnownHResults.E_ILLEGAL_METHOD_CALL.value, idHr)

                val secondCloseHr = ComVtableInvoker.invoke(asyncInfo.pointer, WinRTAsyncInfoVftblSlots.Close)
                assertEquals(KnownHResults.S_OK.value, secondCloseHr)
            }
        }
    }

    @Test
    fun async_info_factory_exposes_reference_ccw_suffix_interfaces() {
        AsyncInfo.completedAction().use { action ->
            action.assertReferenceCcwInterfaces()
        }
    }

    @Test
    fun async_info_factory_exposes_result_operation_through_abi_get_results() {
        AsyncInfo.fromResult(
            result = 42,
            resultSignature = WinRTTypeSignature.int32(),
            resultWriter = WinRTAsyncResultWriter { value, resultOut ->
                PlatformAbi.writeInt32(resultOut, value)
            },
        ).use { operation ->
            assertEquals(WinRTAsyncStatus.Completed, operation.status())
            PlatformAbi.confinedScope().use { scope ->
                val resultOut = PlatformAbi.allocateInt32Slot(scope)
                val hr = ComVtableInvoker.invokeArgs(
                    instance = operation.pointer,
                    slot = WinRTAsyncOperationVftblSlots.GetResults,
                    arg0 = resultOut,
                )
                assertEquals(KnownHResults.S_OK.value, hr)
                assertEquals(42, PlatformAbi.readInt32(resultOut))
            }
        }
    }

    @Test
    fun async_operation_reference_can_detach_as_winrt_object_return_value() {
        val resultSignature = WinRTTypeSignature.uint32()
        val interfaceId = WinRTAsyncOperationReference.interfaceId(resultSignature)

        AsyncInfo.fromResult(
            result = 4u,
            resultSignature = resultSignature,
            resultWriter = WinRTAsyncResultWriter { value, resultOut ->
                PlatformAbi.writeInt32(resultOut, value.toInt())
            },
        ).use { operation ->
            val detached = ComWrappersSupport.detachCCWForObject(operation, interfaceId)
            WinRTAsyncProjectionInterop.operation(
                pointer = detached,
                resultSignature = resultSignature,
                resultOut = PlatformAbi::allocateInt32Slot,
                resultReader = { resultOut -> PlatformAbi.readInt32(resultOut).toUInt() },
            ).use { projected ->
                projected.queryInterface(IID.IInspectable).getOrThrow().use { inspectable ->
                    assertTrue(inspectable.sameIdentity(projected))
                }
                assertEquals(WinRTAsyncStatus.Completed, projected.status())
                assertEquals(4u, projected.getResults())
            }
        }
    }

    @Test
    fun async_info_run_action_completes_and_cancels_backing_job() {
        runBlocking {
            AsyncInfo.runAction(this) {
                // Completion flows through the TaskToAsync-style adapter rather than through a fake reference.
            }.use { action ->
                action.await()
                assertEquals(WinRTAsyncStatus.Completed, action.status())
            }

            AsyncInfo.runAction(this) {
                kotlinx.coroutines.awaitCancellation()
            }.use { action ->
                action.cancel()
                kotlinx.coroutines.yield()
                assertEquals(WinRTAsyncStatus.Canceled, action.status())
            }
        }
    }

    @Test
    fun task_to_async_cancel_waits_for_terminal_job_completion_before_invoking_completed() {
        runBlocking {
            val enteredJob = CompletableDeferred<Unit>()
            val releaseJob = CompletableDeferred<Unit>()
            var capturedStatus: WinRTAsyncStatus? = null
            val completedHandler = WinRTDelegateBridge.createUnitDelegate(
                iid = WinRTAsyncInterfaceIds.AsyncActionCompletedHandler,
                parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
            ) { args ->
                capturedStatus = WinRTAsyncStatus.fromAbi(args[1] as Int)
            }

            completedHandler.use { handle ->
                AsyncInfo.runAction(this) {
                    enteredJob.complete(Unit)
                    try {
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            releaseJob.await()
                        }
                    }
                }.use { action ->
                    handle.createReference().use(action::setCompletedHandler)
                    enteredJob.await()

                    action.cancel()
                    kotlinx.coroutines.yield()
                    assertEquals(WinRTAsyncStatus.Canceled, action.status())
                    assertEquals(null, capturedStatus)

                    val closeWhileCancellationRequestedHr =
                        action.queryInterface(WinRTAsyncInterfaceIds.IAsyncInfo).getOrThrow().use { asyncInfo ->
                            ComVtableInvoker.invoke(asyncInfo.pointer, WinRTAsyncInfoVftblSlots.Close)
                        }
                    assertEquals(KnownHResults.E_ILLEGAL_STATE_CHANGE.value, closeWhileCancellationRequestedHr)

                    val resultsWhileCancellationRequestedHr =
                        ComVtableInvoker.invoke(action.pointer, WinRTAsyncActionVftblSlots.GetResults)
                    assertEquals(KnownHResults.E_ILLEGAL_METHOD_CALL.value, resultsWhileCancellationRequestedHr)

                    releaseJob.complete(Unit)
                    kotlinx.coroutines.yield()
                    assertEquals(WinRTAsyncStatus.Canceled, action.status())
                    assertEquals(WinRTAsyncStatus.Canceled, capturedStatus)
                }
            }
        }
    }

    @Test
    fun async_info_factory_exposes_progress_action_and_reports_progress() {
        runBlocking {
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            var capturedProgress: UInt? = null
            val expected = 0xf0000007u
            val progressSignature = WinRTTypeSignature.uint32()
            val progressHandler = WinRTDelegateBridge.createUnitDelegate(
                iid = WinRTAsyncActionWithProgressReference.progressHandlerInterfaceId(progressSignature),
                parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.UINT32),
            ) { args ->
                capturedProgress = args[1] as UInt
            }

            progressHandler.use { handler ->
                AsyncInfo.runActionWithProgress<UInt>(
                    scope = this,
                    progressSignature = progressSignature,
                    progressValueKind = WinRTDelegateValueKind.UINT32,
                ) { _, progress ->
                    gate.await()
                    progress.report(expected)
                }.use { action ->
                    action.queryInterface(WinRTAsyncInterfaceIds.IAsyncInfo).getOrThrow().use { asyncInfo ->
                        assertEquals(WinRTAsyncInterfaceIds.IAsyncInfo, asyncInfo.interfaceId)
                    }
                    handler.createReference().use(action::setProgressHandler)
                    gate.complete(Unit)
                    action.await()
                    assertEquals(expected, capturedProgress)
                    assertEquals(WinRTAsyncStatus.Completed, action.status())
                }
            }
        }
    }

    @Test
    fun retiring_progress_handler_can_close_the_action_while_its_replacement_is_installed() {
        if (!PlatformRuntime.isWindows) return
        val signature = WinRTTypeSignature.int32()
        val iid = WinRTAsyncActionWithProgressReference.progressHandlerInterfaceId(signature)
        val kinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32)
        var retired = 0
        var released = 0
        AsyncInfo.completedActionWithProgress<Int>(signature, WinRTDelegateValueKind.INT32).use { action ->
            // Keep the adapter alive even after Close. Collection must not be
            // needed to release the new delegate's only remaining COM owner.
            action.queryInterface(WinRTAsyncInterfaceIds.IAsyncInfo).getOrThrow().use {
                WinRTDelegateBridge.createUnitDelegate(iid = iid, parameterKinds = kinds) {}.use { old ->
                    old.addCleanupAction {
                        retired++
                        action.close()
                    }
                    old.createReference().use(action::setProgressHandler)
                }
                assertEquals(0, retired)
                WinRTDelegateBridge.createUnitDelegate(iid = iid, parameterKinds = kinds) {}.use { next ->
                    next.addCleanupAction { released++ }
                    next.createReference().use(action::setProgressHandler)
                }
                assertEquals(1, retired)
                assertTrue(action.isDisposed)
                assertEquals(1, released)
            }
        }
    }

    @Test
    fun async_info_progress_replaces_the_handler_during_a_callback() = runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val signature = WinRTTypeSignature.int32()
        val iid = WinRTAsyncActionWithProgressReference.progressHandlerInterfaceId(signature)
        val kinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32)
        val reports = mutableListOf<Int>()
        lateinit var current: WinRTAsyncActionWithProgressReference<Int>
        lateinit var reporter: WinRTAsyncProgressReporter<Int>
        WinRTDelegateBridge.createUnitDelegate(iid = iid, parameterKinds = kinds) { args ->
            reports += -(args[1] as Int)
        }.use { second ->
            WinRTDelegateBridge.createUnitDelegate(iid = iid, parameterKinds = kinds) { args ->
                val value = args[1] as Int
                reports += value
                if (value == 2) {
                    second.createReference().use(current::setProgressHandler)
                    reporter.report(3)
                }
            }.use { first ->
                AsyncInfo.runActionWithProgress<Int>(this, signature, WinRTDelegateValueKind.INT32) { _, progress ->
                    reporter = progress
                    gate.await()
                    progress.report(1)
                    progress.report(2)
                    progress.report(4)
                }.use { action ->
                    current = action
                    first.createReference().use(action::setProgressHandler)
                    gate.complete(Unit)
                    action.await()
                    reporter.report(5)
                    assertEquals(listOf(1, 2, -3, -4), reports)
                }
            }
        }
    }

    @Test
    fun progress_argument_projection_can_replace_the_selected_handler() = runBlocking {
        if (!PlatformRuntime.isWindows) return@runBlocking
        val signature = WinRTTypeSignature.ObjectType
        val iid = WinRTAsyncActionWithProgressReference.progressHandlerInterfaceId(signature)
        val kinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.OBJECT)
        val ready = CompletableDeferred<WinRTAsyncProgressReporter<Any?>>()
        val gate = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        AsyncInfo.runActionWithProgress<Any?>(this, signature, WinRTDelegateValueKind.OBJECT) { _, reporter ->
            ready.complete(reporter)
            gate.await()
        }.use { action ->
            try {
                val reporter = ready.await()
                WinRTDelegateBridge.createUnitDelegate(iid = iid, parameterKinds = kinds) {
                    calls += "first"
                }.use { first ->
                    first.addCleanupAction { calls += "retired" }
                    first.createReference().use(action::setProgressHandler)
                }
                WinRTDelegateBridge.createUnitDelegate(iid = iid, parameterKinds = kinds) {
                    calls += "second"
                }.use { second ->
                    val argument = object : IWinRTObject {
                        override val nativeObject: ComObjectReference
                            get() {
                                second.createReference().use(action::setProgressHandler)
                                return action
                            }
                    }
                    reporter.report(argument)
                    assertEquals(listOf("first", "retired"), calls)
                    reporter.report(null)
                    assertEquals(listOf("first", "retired", "second"), calls)
                }
            } finally {
                gate.complete(Unit)
                action.await()
            }
        }
    }

    // CsWinRT TaskToAsyncActionWithProgressAdapter.OnProgress invokes the ordinary typed delegate.
    @Test
    fun async_info_progress_uses_delegate_guid_abi() {
        runBlocking {
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            lateinit var reporter: WinRTAsyncProgressReporter<Guid>
            val captured = mutableListOf<Guid>()
            val expected = Guid("12345678-1234-5678-9abc-123456789abc")
            val nested = Guid("fedcba98-7654-3210-81fe-dcba98765432")
            val progressSignature = WinRTTypeSignature.guidValue()
            val progressHandler = WinRTDelegateBridge.createUnitDelegate(
                iid = WinRTAsyncActionWithProgressReference.progressHandlerInterfaceId(progressSignature),
                parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.GUID),
            ) { args ->
                captured += args[1] as Guid
                if (captured.size == 1) {
                    reporter.report(nested)
                    captured += args[1] as Guid
                }
            }

            progressHandler.use { handler ->
                AsyncInfo.runActionWithProgress<Guid>(
                    scope = this,
                    progressSignature = progressSignature,
                    progressValueKind = WinRTDelegateValueKind.GUID,
                ) { _, progress ->
                    gate.await()
                    reporter = progress
                    progress.report(expected)
                }.use { action ->
                    action.queryInterface(WinRTAsyncInterfaceIds.IAsyncInfo).getOrThrow().use { asyncInfo ->
                        assertEquals(WinRTAsyncInterfaceIds.IAsyncInfo, asyncInfo.interfaceId)
                    }
                    handler.createReference().use(action::setProgressHandler)
                    gate.complete(Unit)
                    action.await()
                    assertEquals(listOf(expected, nested, expected), captured)
                    assertEquals(WinRTAsyncStatus.Completed, action.status())
                }
            }
        }
    }

    @Test
    fun async_info_factory_exposes_operation_with_progress_result_through_abi() {
        val resultSignature = WinRTTypeSignature.int32()
        val progressSignature = WinRTTypeSignature.uint32()
        AsyncInfo.fromResultWithProgress<Int, UInt>(
            result = 42,
            resultSignature = resultSignature,
            progressSignature = progressSignature,
            progressValueKind = WinRTDelegateValueKind.UINT32,
            resultWriter = WinRTAsyncResultWriter { value, resultOut ->
                PlatformAbi.writeInt32(resultOut, value)
            },
        ).use { operation ->
            assertEquals(
                WinRTAsyncOperationWithProgressReference.interfaceId(resultSignature, progressSignature),
                operation.interfaceId,
            )
            PlatformAbi.confinedScope().use { scope ->
                val resultOut = PlatformAbi.allocateInt32Slot(scope)
                val hr = ComVtableInvoker.invokeArgs(
                    instance = operation.pointer,
                    slot = WinRTAsyncOperationWithProgressVftblSlots.GetResults,
                    arg0 = resultOut,
                )
                assertEquals(KnownHResults.S_OK.value, hr)
                assertEquals(42, PlatformAbi.readInt32(resultOut))
            }
        }
    }

    @Test
    fun async_action_with_progress_await_faults_and_closes_completed_handler_when_get_results_fails() {
        PlatformAbi.confinedScope().use { scope ->
            val failure = WinRTIllegalStateException("get results failed", KnownHResults.E_FAIL)
            val action = FakeAsyncActionWithProgressReference(scope, WinRTAsyncStatus.Started, resultsFailure = failure)

            assertGetResultsFailure(failure, action::complete) { action.await() }
            assertTrue(action.resultsCalled)
            assertTrue(action.completedHandlerClosed())
        }
    }

    @Test
    fun async_action_with_progress_await_maps_error_cancelled_to_coroutine_cancellation() {
        PlatformAbi.confinedScope().use { scope ->
            val action = FakeAsyncActionWithProgressReference(
                scope, WinRTAsyncStatus.Error, errorCode = KnownHResults.ERROR_CANCELLED,
            )
            assertWinRTCancellation("action") { action.await() }
        }
    }

    @Test
    fun async_operation_with_progress_await_faults_and_closes_completed_handler_when_get_results_fails() {
        PlatformAbi.confinedScope().use { scope ->
            val failure = WinRTIllegalStateException("get results failed", KnownHResults.E_FAIL)
            val operation = FakeAsyncOperationWithProgressReference(
                scope = scope,
                statusState = WinRTAsyncStatus.Started,
                result = "ignored",
                resultsFailure = failure,
            )

            assertGetResultsFailure(failure, operation::complete) { operation.await() }
            assertTrue(operation.resultsCalled)
            assertTrue(operation.completedHandlerClosed())
        }
    }

    @Test
    fun async_operation_with_progress_await_maps_error_cancelled_to_coroutine_cancellation() {
        PlatformAbi.confinedScope().use { scope ->
            val operation = FakeAsyncOperationWithProgressReference(
                scope, WinRTAsyncStatus.Error, "unused", errorCode = KnownHResults.ERROR_CANCELLED,
            )
            assertWinRTCancellation("operation") { operation.await() }
        }
    }

    @Test
    fun async_operation_await_completes_with_result_and_maps_error_status() {
        PlatformAbi.confinedScope().use { scope ->
            runBlocking {
                val operation = FakeAsyncOperationReference(
                    scope = scope,
                    statusState = WinRTAsyncStatus.Started,
                    result = "done",
                )

                val awaitJob = launch(start = CoroutineStart.UNDISPATCHED) {
                    assertEquals("done", operation.await())
                }
                operation.complete(WinRTAsyncStatus.Completed)
                awaitJob.join()
                assertTrue(operation.resultsCalled)
                assertTrue(operation.completedHandlerClosed())

                val failedOperation = FakeAsyncOperationReference(
                    scope = scope,
                    statusState = WinRTAsyncStatus.Error,
                    result = "ignored",
                    errorCode = KnownHResults.E_ACCESSDENIED,
                )

                try {
                    failedOperation.await()
                } catch (error: WinRTAccessDeniedException) {
                    return@runBlocking
                }

                throw AssertionError("Expected WinRTAccessDeniedException from await().")
            }
        }
    }

    @Test
    fun async_operation_await_maps_error_cancelled_to_coroutine_cancellation() {
        PlatformAbi.confinedScope().use { scope ->
            val operation = FakeAsyncOperationReference(
                scope, WinRTAsyncStatus.Error, "unused", errorCode = KnownHResults.ERROR_CANCELLED,
            )
            assertWinRTCancellation("operation") { operation.await() }
        }
    }

    @Test
    fun async_operation_await_faults_and_closes_completed_handler_when_get_results_fails() {
        PlatformAbi.confinedScope().use { scope ->
            val failure = WinRTIllegalStateException("get results failed", KnownHResults.E_FAIL)
            val operation = FakeAsyncOperationReference(
                scope = scope,
                statusState = WinRTAsyncStatus.Started,
                result = "ignored",
                resultsFailure = failure,
            )

            assertGetResultsFailure(failure, operation::complete) { operation.await() }
            assertTrue(operation.resultsCalled)
            assertTrue(operation.completedHandlerClosed())
        }
    }

    @Test
    fun retained_completed_delegate_releases_the_finished_await() {
        if (!PlatformRuntime.isWindows) return
        for (cancel in listOf(false, true)) {
            val (handler, action, context) = retainedCompletion(cancel)
            handler.use {
                repeat(4) { PlatformFinalization.collectForReferenceTracking() }
                assertNull(action.get())
                assertNull(context.get())
                winRTKeepAlive(it)
            }
        }
    }

    private fun retainedCompletion(cancel: Boolean) = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val context = kotlinx.coroutines.CoroutineName("await")
        AsyncInfo.runAction(this) { gate.await() }.use { action ->
            val waiter = launch(context, start = CoroutineStart.UNDISPATCHED) { action.await() }
            // Model a native client that owns the handler independently of the await registration.
            val handler = checkNotNull(action.getCompletedHandler())
            if (cancel) waiter.cancel() else gate.complete(Unit)
            waiter.join()
            Triple(handler, ManagedWeakTarget.of(action), ManagedWeakTarget.of(context))
        }
    }

    @Test
    fun await_retires_the_handler_after_a_failed_setter_or_status_poll() {
        PlatformAbi.confinedScope().use { scope ->
            val failure = WinRTIllegalStateException("setup failed", KnownHResults.E_FAIL)
            val setter = FakeAsyncActionReference(scope, WinRTAsyncStatus.Started, registrationFailure = failure)
            val poll = FakeAsyncActionReference(scope, WinRTAsyncStatus.Started)
            poll.afterRegistration = { it.onStatus = { throw failure } }
            runBlocking {
                for (action in listOf(setter, poll)) {
                    assertEquals(failure, assertFailsWith<WinRTIllegalStateException> { action.await() })
                    assertTrue(action.completedHandlerClosed())
                    assertFalse(action.resultsCalled)
                    assertFalse(action.cancelCalled)
                }
            }
        }
    }

    @Test
    fun reentrant_completion_wins_over_a_later_registration_poll_failure() {
        PlatformAbi.confinedScope().use { scope ->
            val action = FakeAsyncActionReference(scope, WinRTAsyncStatus.Started)
            action.afterRegistration = { receiver ->
                receiver.onStatus = {
                    receiver.complete(WinRTAsyncStatus.Completed)
                    error("poll failed after completion")
                }
            }
            runBlocking { action.await() }
            assertTrue(action.resultsCalled)
            assertTrue(action.completedHandlerClosed())
        }
    }

    @Test
    fun await_reads_results_once_when_completion_reenters_the_registration_poll() {
        PlatformAbi.confinedScope().use { scope ->
            var reads = 0
            lateinit var action: FakeAsyncActionReference
            action = FakeAsyncActionReference(scope, WinRTAsyncStatus.Started, onResults = {
                // The status is already visible. Deliver the one pending callback
                // while the post-registration poll is inside GetResults.
                if (++reads == 1) action.complete(WinRTAsyncStatus.Completed)
            })
            action.afterRegistration = { it.statusState = WinRTAsyncStatus.Completed }
            runBlocking { action.await() }
            assertEquals(1, reads)
            assertTrue(action.completedHandlerClosed())
        }
    }

    @Test
    fun completion_on_another_thread_cannot_replace_the_first_result_failure() {
        PlatformAbi.confinedScope().use { scope ->
            val operation = FakeAsyncOperationReference(scope, WinRTAsyncStatus.Started, "duplicate")
            operation.afterRegistration = { operation.statusState = WinRTAsyncStatus.Completed }
            var reads = 0
            operation.onResults = {
                if (++reads == 1) {
                    runBlocking(Dispatchers.Default) { operation.complete(WinRTAsyncStatus.Completed) }
                    error("first read failed")
                }
            }
            val failure = assertFailsWith<IllegalStateException> { runBlocking { operation.await() } }
            assertEquals("first read failed", failure.message)
            assertEquals(1, reads)
            assertTrue(operation.completedHandlerClosed())
        }
    }

    @Test
    fun cancellation_during_pending_result_read_still_retires_the_handler() {
        PlatformAbi.confinedScope().use { scope ->
            val parent = Job()
            val action = FakeAsyncActionReference(scope, WinRTAsyncStatus.Started, onResults = { parent.cancel() })
            runBlocking {
                val waiter = launch(parent, start = CoroutineStart.UNDISPATCHED) { action.await() }
                action.complete(WinRTAsyncStatus.Completed)
                waiter.join()
                assertTrue(waiter.isCancelled)
                assertTrue(action.cancelCalled)
                assertTrue(action.completedHandlerClosed())
            }
        }
    }

    private class FakeAsyncActionReference(
        scope: NativeScope,
        var statusState: WinRTAsyncStatus,
        private val errorCode: HResult = KnownHResults.S_OK,
        private val resultsFailure: Throwable? = null,
        private val registrationFailure: Throwable? = null,
        private val onResults: () -> Unit = {},
    ) : WinRTAsyncActionReference(
        borrowedFakeAsyncComPtr(scope, WinRTAsyncInterfaceIds.IAsyncAction),
    ) {
        var resultsCalled = false
        var cancelCalled = false
        var afterRegistration: (FakeAsyncActionReference) -> Unit = {}
        var onStatus: () -> Unit = {}
        private var completedHandle: WinRTDelegateHandle? = null

        override fun status(): WinRTAsyncStatus {
            onStatus()
            return statusState
        }

        override fun errorCode(): HResult = errorCode

        override fun getResults() {
            resultsCalled = true
            onResults()
            resultsFailure?.let { throw it }
        }

        override fun cancel() {
            cancelCalled = true
            statusState = WinRTAsyncStatus.Canceled
        }

        override fun registerCompletedHandler(handle: WinRTDelegateHandle) {
            completedHandle = handle
            registrationFailure?.let { throw it }
            afterRegistration(this)
        }

        fun completedHandlerClosed(): Boolean =
            completedHandle?.let(::isDelegateHandleClosedForTesting) == true

        fun complete(newStatus: WinRTAsyncStatus) {
            statusState = newStatus
            completedHandle?.invokeAbiForTesting(listOf(PlatformAbi.nullPointer, newStatus.abiValue))
        }

        override fun close() = Unit
    }

    private class FakeAsyncOperationReference(
        scope: NativeScope,
        var statusState: WinRTAsyncStatus,
        private val result: String,
        private val errorCode: HResult = KnownHResults.S_OK,
        private val resultsFailure: Throwable? = null,
    ) : WinRTAsyncOperationReference<String>(
        comPtr = borrowedFakeAsyncComPtr(scope, Guid("11111111-2222-3333-4444-555555555555")),
        completedHandlerInterfaceId = Guid("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
        resultReader = { error("Fake override should be used.") },
    ) {
        var resultsCalled = false
        var afterRegistration: () -> Unit = {}
        var onResults: () -> Unit = {}
        private var completedHandle: WinRTDelegateHandle? = null

        override fun status(): WinRTAsyncStatus = statusState

        override fun errorCode(): HResult = errorCode

        override fun getResults(): String {
            resultsCalled = true
            onResults()
            resultsFailure?.let { throw it }
            return result
        }

        override fun registerCompletedHandler(handle: WinRTDelegateHandle) {
            completedHandle = handle
            afterRegistration()
        }

        fun completedHandlerClosed(): Boolean =
            completedHandle?.let(::isDelegateHandleClosedForTesting) == true

        fun complete(newStatus: WinRTAsyncStatus) {
            statusState = newStatus
            completedHandle?.invokeAbiForTesting(listOf(PlatformAbi.nullPointer, newStatus.abiValue))
        }

        override fun close() = Unit
    }

    private class FakeAsyncActionWithProgressReference(
        scope: NativeScope,
        private var statusState: WinRTAsyncStatus,
        private val errorCode: HResult = KnownHResults.S_OK,
        private val resultsFailure: Throwable? = null,
    ) : WinRTAsyncActionWithProgressReference<Int>(
        comPtr = borrowedFakeAsyncComPtr(scope, Guid("22222222-3333-4444-5555-666666666666")),
        progressHandlerInterfaceId = Guid("bbbbbbbb-cccc-dddd-eeee-ffffffffffff"),
        completedHandlerInterfaceId = Guid("cccccccc-dddd-eeee-ffff-aaaaaaaaaaaa"),
    ) {
        var resultsCalled = false
        private var completedHandle: WinRTDelegateHandle? = null

        override fun status(): WinRTAsyncStatus = statusState

        override fun errorCode(): HResult = errorCode

        override fun getResults() {
            resultsCalled = true
            resultsFailure?.let { throw it }
        }

        override fun whenCompleted(
            callback: (WinRTAsyncActionWithProgressReference<Int>, WinRTAsyncStatus) -> Unit,
        ): WinRTDelegateHandle {
            val handle = WinRTDelegateBridge.createUnitDelegate(
                iid = Guid("cccccccc-dddd-eeee-ffff-aaaaaaaaaaaa"),
                parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
            ) { args ->
                callback(this, WinRTAsyncStatus.fromAbi(args[1] as Int))
            }
            completedHandle = handle
            return handle
        }

        fun completedHandlerClosed(): Boolean =
            completedHandle?.let(::isDelegateHandleClosedForTesting) == true

        fun complete(newStatus: WinRTAsyncStatus) {
            statusState = newStatus
            completedHandle?.invokeAbiForTesting(listOf(PlatformAbi.nullPointer, newStatus.abiValue))
        }

        override fun close() = Unit
    }

    private class FakeAsyncOperationWithProgressReference(
        scope: NativeScope,
        private var statusState: WinRTAsyncStatus,
        private val result: String,
        private val errorCode: HResult = KnownHResults.S_OK,
        private val resultsFailure: Throwable? = null,
    ) : WinRTAsyncOperationWithProgressReference<String, Int>(
        comPtr = borrowedFakeAsyncComPtr(scope, Guid("33333333-4444-5555-6666-777777777777")),
        progressHandlerInterfaceId = Guid("dddddddd-eeee-ffff-aaaa-bbbbbbbbbbbb"),
        completedHandlerInterfaceId = Guid("eeeeeeee-ffff-aaaa-bbbb-cccccccccccc"),
        resultReader = { error("Fake override should be used.") },
    ) {
        var resultsCalled = false
        private var completedHandle: WinRTDelegateHandle? = null

        override fun status(): WinRTAsyncStatus = statusState

        override fun errorCode(): HResult = errorCode

        override fun getResults(): String {
            resultsCalled = true
            resultsFailure?.let { throw it }
            return result
        }

        override fun whenCompleted(
            callback: (WinRTAsyncOperationWithProgressReference<String, Int>, WinRTAsyncStatus) -> Unit,
        ): WinRTDelegateHandle {
            val handle = WinRTDelegateBridge.createUnitDelegate(
                iid = Guid("eeeeeeee-ffff-aaaa-bbbb-cccccccccccc"),
                parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
            ) { args ->
                callback(this, WinRTAsyncStatus.fromAbi(args[1] as Int))
            }
            completedHandle = handle
            return handle
        }

        fun completedHandlerClosed(): Boolean =
            completedHandle?.let(::isDelegateHandleClosedForTesting) == true

        fun complete(newStatus: WinRTAsyncStatus) {
            statusState = newStatus
            completedHandle?.invokeAbiForTesting(listOf(PlatformAbi.nullPointer, newStatus.abiValue))
        }

        override fun close() = Unit
    }
}

private fun borrowedFakeAsyncComPtr(
    scope: NativeScope,
    interfaceId: Guid,
): ComPtr =
    ComPtr.create(
        raw = PlatformAbi.allocateBytes(scope, 8).asRawComPtr(),
        interfaceId = interfaceId,
        ownershipMode = ComOwnershipMode.Borrowed,
    )

private fun isDelegateHandleClosedForTesting(handle: WinRTDelegateHandle): Boolean =
    try {
        handle.invokeAbiForTesting(listOf(PlatformAbi.nullPointer, WinRTAsyncStatus.Completed.abiValue))
        false
    } catch (_: IllegalStateException) {
        true
    }
