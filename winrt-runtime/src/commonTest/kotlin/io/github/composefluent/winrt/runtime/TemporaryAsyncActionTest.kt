package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TemporaryAsyncActionTest {
    @OptIn(InternalWinRTApi::class)
    @Test
    fun temporary_operation_preserves_signed_argument_and_consumes_get_results_once() = runBlocking {
        val operationId = WinRTAsyncOperationReference.interfaceId(WinRTTypeSignature.Int32Type)
        val unused = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { error("unexpected slot") }
        val status = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            PlatformAbi.writeInt32(args.single() as RawAddress, WinRTAsyncStatus.Completed.abiValue)
            KnownHResults.S_OK.value
        }
        var input = 0
        var calls = 0
        val results = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            calls++
            PlatformAbi.writeInt32(args.single() as RawAddress, input + 1)
            KnownHResults.S_OK.value
        }
        val operation = WinRTInspectableInterfaceDefinition(operationId, listOf(unused, unused, results))
        val info = WinRTInspectableInterfaceDefinition(WinRTAsyncInterfaceIds.IAsyncInfo, listOf(unused, status))
        val agile = WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown)
        WinRTInspectableComObject(listOf(operation, info, agile), defaultInterfaceId = operationId).use { host ->
            val method = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int32_Ptr) { args ->
                input = args[0] as Int
                PlatformAbi.writePointer(args[1] as RawAddress, checkNotNull(host.tryCreateDetachedReference(operationId)))
                KnownHResults.S_OK.value
            }
            val iid = Guid("57a29051-e725-4713-b8d8-dd6645265155")
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method)))).use { source ->
                source.createReference(iid).use { reference ->
                    val receiver = object : IWinRTObject { override val nativeObject = reference }
                    assertEquals(-6, awaitTemporaryAsyncOperation(receiver, 6, -7, TemporaryOperationReaders.int32))
                    assertEquals(1, calls)
                }
                val bits = checkNotNull(source.tryCreateDetachedReference(iid)).value
                val fused = object : WinRTObjectBase<IInspectableReference>(
                    null, WinRTTypeHandle("Test.AsyncSource", iid), bits, false, null,
                ) {}
                try {
                    assertEquals(42, awaitTemporaryAsyncOperation(fused, 6, 41, TemporaryOperationReaders.int32))
                    assertFalse(fused.hasMaterializedNativeObject)
                    assertEquals(2, calls)
                } finally {
                    fused.closeFusedEmbeddedIfUnpublished()
                }
            }
        }
    }

    @Test
    fun completed_scalar_preserves_all_bits_and_cancellation_precedes_get_results_failure() {
        val iid = WinRTAsyncOperationReference.interfaceId(WinRTTypeSignature.Int64Type)
        val unused = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { error("unexpected slot") }
        val status = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            PlatformAbi.writeInt32(args.single() as RawAddress, WinRTAsyncStatus.Completed.abiValue)
            KnownHResults.S_FALSE.value
        }
        val expected = Long.MIN_VALUE + 0x1234_5678_9abcL
        var calls = 0
        var cancel: Job? = null
        var hr = KnownHResults.S_FALSE
        val results = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            calls++
            PlatformAbi.writeInt64(args.single() as RawAddress, expected)
            cancel?.cancel()
            hr.value
        }
        val operation = WinRTInspectableInterfaceDefinition(iid, listOf(unused, unused, results))
        val info = WinRTInspectableInterfaceDefinition(WinRTAsyncInterfaceIds.IAsyncInfo, listOf(unused, status))
        val agile = WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown)
        WinRTInspectableComObject(listOf(operation, info, agile), defaultInterfaceId = iid).use { host ->
            val method = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                PlatformAbi.writePointer(args.single() as RawAddress, checkNotNull(host.tryCreateDetachedReference(iid)))
                KnownHResults.S_OK.value
            }
            val sourceId = Guid("636769bd-dacf-44f5-808c-b3dff37be5f5")
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(sourceId, listOf(method)))).use { source ->
                source.createReference(sourceId).use { reference ->
                    val receiver = object : IWinRTObject { override val nativeObject = reference }
                    val base = host.currentReferenceCount()
                    fun read() = consumeSynchronous(cancel) {
                        awaitTemporaryAsyncOperation(receiver, 6, TemporaryOperationReaders.int64)
                    }
                    assertEquals(expected, read().getOrThrow())
                    assertEquals(1, calls)
                    assertEquals(base, host.currentReferenceCount())
                    hr = KnownHResults.E_NOINTERFACE
                    assertEquals(hr, assertFailsWith<WinRTInvalidCastException> { read().getOrThrow() }.hResult)
                    assertEquals(2, calls)
                    assertEquals(base, host.currentReferenceCount())
                    cancel = Job()
                    assertFailsWith<CancellationException> { read().getOrThrow() }
                    assertEquals(3, calls)
                    assertEquals(base, host.currentReferenceCount())
                }
            }
        }
    }

    @Test
    fun pending_action_resumes_or_cancels_through_the_installed_native_callback() = runBlocking {
        withTimeout(10_000) {
            for (cancel in listOf(false, true)) {
                val started = CompletableDeferred<Unit>()
                val gate = CompletableDeferred<Unit>()
                val stopped = CompletableDeferred<Unit>()
                AsyncInfo.runAction(this) {
                    started.complete(Unit)
                    try {
                        gate.await()
                    } finally {
                        stopped.complete(Unit)
                    }
                }.use { action ->
                    started.await()
                    val method = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                        PlatformAbi.writePointer(args.single() as RawAddress, action.acquireOwnedPointer().asRawAddress())
                        KnownHResults.S_OK.value
                    }
                    val iid = Guid("e815070d-1b7d-46cc-bf19-a48f589d6bd9")
                    WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method)))).use { source ->
                        source.createReference(iid).use { ref ->
                            val receiver = object : IWinRTObject { override val nativeObject = ref }
                            var returns = 0
                            val waiter = launch(start = CoroutineStart.UNDISPATCHED) {
                                awaitTemporaryAsyncAction(receiver, 6)
                                returns++
                            }
                            try {
                                assertFalse(waiter.isCompleted)
                                assertNotNull(action.getCompletedHandler()).close()
                                if (cancel) waiter.cancelAndJoin() else gate.complete(Unit)
                                stopped.await()
                                waiter.join()
                                assertEquals(cancel, waiter.isCancelled)
                                assertEquals(if (cancel) 0 else 1, returns)
                                assertEquals(if (cancel) WinRTAsyncStatus.Canceled else WinRTAsyncStatus.Completed, action.status())
                            } finally {
                                gate.complete(Unit)
                                waiter.cancelAndJoin()
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun immediate_await_preserves_status_reads_results_and_cancellation_order() = runBlocking {
        checkAwaitSequence(agile = false)
        checkAwaitSequence(agile = true)
    }

    private suspend fun CoroutineScope.checkAwaitSequence(agile: Boolean) {
        val calls = mutableListOf<String>()
        val statuses = ArrayDeque<WinRTAsyncStatus>()
        val status = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            calls += "status"
            PlatformAbi.writeInt32(args.single() as RawAddress, statuses.removeFirst().abiValue)
            KnownHResults.S_OK.value
        }
        val cancel = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) {
            calls += "cancel"
            KnownHResults.S_OK.value
        }
        val close = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) {
            calls += "close"
            KnownHResults.S_OK.value
        }
        var resultsHr = KnownHResults.S_OK
        val results = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) {
            calls += "results"
            resultsHr.value
        }
        val unused = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { error("Unexpected async slot") }
        val primary = WinRTAsyncInterfaceIds.IAsyncAction
        val errorCode = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            calls += "errorCode"
            PlatformAbi.writeInt32(args.single() as RawAddress, KnownHResults.E_ACCESSDENIED.value)
            KnownHResults.S_OK.value
        }
        val info = WinRTInspectableInterfaceDefinition(WinRTAsyncInterfaceIds.IAsyncInfo, listOf(unused, status, errorCode, cancel, close))
        val action = WinRTInspectableInterfaceDefinition(primary, listOf(unused, unused, results))
        val definitions = buildList {
            add(action)
            add(info)
            if (agile) add(WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown))
        }
        WinRTInspectableComObject(definitions, defaultInterfaceId = primary).use { host ->
            var returnNull = false
            var methodHr = KnownHResults.S_OK
            val method = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                calls += "method"
                val result = if (returnNull) RawAddress.Null else checkNotNull(host.tryCreateDetachedReference(primary))
                PlatformAbi.writePointer(args.single() as RawAddress, result)
                methodHr.value
            }
            val interfaceId = Guid("3da9dc2e-1971-4b78-8f56-0b3710062e3e")
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(interfaceId, listOf(method)))).use { source ->
                source.createReference(interfaceId).use { reference ->
                    val receiver = object : IWinRTObject { override val nativeObject = reference }
                    methodHr = KnownHResults.E_ACCESSDENIED
                    val before = host.currentReferenceCount()
                    assertEquals(methodHr, assertFailsWith<WinRTRuntimeException> { awaitTemporaryAsyncAction(receiver, 6) }.hResult)
                    assertEquals(before, host.currentReferenceCount())
                    assertEquals(listOf("method"), calls)
                    calls.clear()
                    methodHr = KnownHResults.S_OK
                    returnNull = true
                    assertEquals("Required value was null.", assertFailsWith<IllegalArgumentException> { awaitTemporaryAsyncAction(receiver, 6) }.message)
                    assertEquals(listOf("method"), calls)
                    calls.clear()
                    assertEquals("WINRT_E_NULL_ABI_RETURN", assertFailsWith<IllegalStateException> {
                        awaitTemporaryAsyncRequiredAction(receiver, 6)
                    }.message)
                    assertEquals(listOf("method"), calls)
                    calls.clear()
                    returnNull = false

                    statuses.add(WinRTAsyncStatus.Completed)
                    awaitTemporaryAsyncAction(receiver, 6)
                    assertEquals(listOf("method", "status", "results"), calls)
                    calls.clear()
                    statuses.addAll(listOf(WinRTAsyncStatus.Started, WinRTAsyncStatus.Completed))
                    awaitTemporaryAsyncAction(receiver, 6)
                    assertEquals(listOf("method", "status", "status", "results"), calls)
                    calls.clear()
                    resultsHr = KnownHResults.E_ACCESSDENIED
                    statuses.add(WinRTAsyncStatus.Completed)
                    assertEquals(resultsHr, assertFailsWith<WinRTRuntimeException> { awaitTemporaryAsyncAction(receiver, 6) }.hResult)
                    assertEquals(listOf("method", "status", "results"), calls)
                    calls.clear()
                    statuses.add(WinRTAsyncStatus.Error)
                    assertEquals(resultsHr, assertFailsWith<WinRTRuntimeException> { awaitTemporaryAsyncAction(receiver, 6) }.hResult)
                    assertEquals(listOf("method", "status", "errorCode"), calls)
                    calls.clear()
                    statuses.add(WinRTAsyncStatus.Canceled)
                    assertFailsWith<CancellationException> { awaitTemporaryAsyncAction(receiver, 6) }
                    assertEquals(listOf("method", "status"), calls)
                    calls.clear()
                    val job = launch(start = CoroutineStart.UNDISPATCHED) {
                        coroutineContext.job.cancel()
                        awaitTemporaryAsyncAction(receiver, 6)
                    }
                    job.join()
                    assertTrue(job.isCancelled)
                    assertEquals(listOf("method", "cancel"), calls)
                }
            }
        }
    }

    @Test
    fun completed_agile_action_owns_one_lexical_reference_and_does_not_call_close() {
        RuntimeScope.initializeSingleThreaded().use {
            val primary = WinRTAsyncInterfaceIds.IAsyncAction
            var results = 0
            var statuses = 0
            var closes = 0
            var resultHr = KnownHResults.S_OK
            var statusHr = KnownHResults.S_OK
            var statusValue = WinRTAsyncStatus.Completed.abiValue
            var afterStatus: (() -> Unit)? = null
            var duringResults: (() -> Unit)? = null
            val status = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                statuses++
                val callback = afterStatus
                afterStatus = null
                callback?.invoke()
                PlatformAbi.writeInt32(args.single() as RawAddress, statusValue)
                statusHr.value
            }
            val resultsMethod = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) {
                results++
                duringResults?.invoke()
                resultHr.value
            }
            val close = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) {
                closes++
                KnownHResults.S_OK.value
            }
            val unused = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { error("Unexpected async slot") }
            val info = WinRTInspectableInterfaceDefinition(WinRTAsyncInterfaceIds.IAsyncInfo, listOf(unused, status, unused, close, close))
            val action = WinRTInspectableInterfaceDefinition(primary, listOf(unused, unused, resultsMethod))
            val agile = WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown)
            WinRTInspectableComObject(listOf(action, info, agile), defaultInterfaceId = primary).use { host ->
                val method = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                    PlatformAbi.writePointer(args.single() as RawAddress, checkNotNull(host.tryCreateDetachedReference(primary)))
                    KnownHResults.S_OK.value
                }
                val iid = Guid("ec0e85a5-e4cb-41e5-863c-cc1307100429")
                WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method)))).use { source ->
                    source.createReference(iid).use { reference ->
                        val receiver = object : IWinRTObject { override val nativeObject = reference }
                        fun invoke() = runBlocking { awaitTemporaryAsyncAction(receiver, 6) }
                        val base = host.currentReferenceCount()
                        afterStatus = { invoke() } // A distinct owned result at exactly the same address.
                        invoke()
                        assertEquals(base, host.currentReferenceCount())
                        assertEquals(2, results)
                        assertEquals(2, statuses)

                        resultHr = KnownHResults.E_ACCESSDENIED
                        assertEquals(resultHr, assertFailsWith<WinRTRuntimeException> { invoke() }.hResult)
                        resultHr = KnownHResults.S_OK
                        assertEquals(base, host.currentReferenceCount())
                        statusHr = KnownHResults.E_FAIL
                        assertEquals(statusHr, assertFailsWith<WinRTRuntimeException> { invoke() }.hResult)
                        assertEquals(base, host.currentReferenceCount())
                        assertEquals(3, results)
                        statusHr = KnownHResults.S_OK
                        statusValue = 99
                        assertFailsWith<WinRTIllegalArgumentException> { invoke() }
                        assertEquals(base, host.currentReferenceCount())
                        assertEquals(3, results)
                        statusValue = WinRTAsyncStatus.Completed.abiValue

                        runBlocking {
                            val waiter = launch(start = CoroutineStart.UNDISPATCHED) {
                                val job = coroutineContext.job
                                afterStatus = { job.cancel() }
                                awaitTemporaryAsyncAction(receiver, 6)
                                error("Cancellation was not rechecked after GetResults")
                            }
                            waiter.join()
                            assertTrue(waiter.isCancelled)
                        }
                        assertEquals(4, results)
                        assertEquals(base, host.currentReferenceCount())

                        ReferenceTrackerInteropTest.FakeReferenceTrackerHost.create().use { tracker ->
                            IInspectableReference(tracker.objectPointer.asRawComPtr(), IID.IInspectable).use { tracked ->
                                assertTrue(tracked.tryInitializeReferenceTracker())
                                tracker.onReferenceTrackingStarted = {
                                    assertTrue(ReferenceTrackerManager.isCollecting)
                                    invoke()
                                    assertEquals(base + 1, host.currentReferenceCount())
                                }
                                try {
                                    val hr = ComVtableInvoker.invokeArgs(
                                        tracker.referenceTrackerHostPointer.asRawComPtr(),
                                        ReferenceTrackerHostVftblSlots.DisconnectUnusedReferenceSources,
                                        0,
                                    )
                                    assertEquals(KnownHResults.S_OK.value, hr)
                                    assertEquals(1, tracker.managerTrackingCompletedCalls)
                                    assertEquals(5, results)
                                    assertEquals(base, host.currentReferenceCount())
                                } finally {
                                    tracker.onReferenceTrackingStarted = null
                                }
                            }
                        }

                        consumeWithJob(receiver, null).getOrThrow()
                        assertEquals(base, host.currentReferenceCount())
                        for (hr in listOf(KnownHResults.S_OK, KnownHResults.E_ACCESSDENIED)) {
                            val job = Job()
                            resultHr = hr
                            duringResults = { job.cancel() }
                            val result = consumeWithJob(receiver, job)
                            assertEquals(base, host.currentReferenceCount())
                            assertFailsWith<CancellationException> { result.getOrThrow() }
                        }
                        assertEquals(8, results)
                        duringResults = null

                        // A successful getter or GetResults need not return S_OK.
                        statusHr = KnownHResults.S_FALSE
                        resultHr = KnownHResults.S_FALSE
                        consumeWithJob(receiver, null).getOrThrow()
                        assertEquals(9, results)
                        assertEquals(base, host.currentReferenceCount())

                        // E_NOINTERFACE here is a getter failure, not a missing IAsyncInfo.
                        // Cancellation takes precedence only after entering GetResults.
                        statusHr = KnownHResults.E_NOINTERFACE
                        val job = Job()
                        afterStatus = { job.cancel() }
                        val failed = consumeWithJob(receiver, job)
                        assertTrue(job.isCancelled)
                        assertEquals(statusHr, assertFailsWith<WinRTInvalidCastException> { failed.getOrThrow() }.hResult)
                        assertEquals(9, results)
                        assertEquals(base, host.currentReferenceCount())
                        assertEquals(0, closes)
                    }
                }
            }
        }
    }

    private fun consumeWithJob(receiver: IWinRTObject, job: Job?) =
        consumeSynchronous(job) { awaitTemporaryAsyncAction(receiver, 6) }

    // Drive the synchronous path without runBlocking installing a Job.
    private fun <T> consumeSynchronous(job: Job?, await: suspend () -> T): Result<T> {
        var lookups = 0
        val observedContext = object : CoroutineContext by EmptyCoroutineContext {
            override fun <E : CoroutineContext.Element> get(key: CoroutineContext.Key<E>): E? {
                if (key == Job) lookups++
                return job?.get(key)
            }
        }
        var outcome: Result<T>? = null
        await.startCoroutine(object : Continuation<T> {
            override val context: CoroutineContext = observedContext
            override fun resumeWith(result: Result<T>) { outcome = result }
        })
        assertEquals(1, lookups)
        return checkNotNull(outcome)
    }
}
