package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class DirectAgileAsyncAwaitTest {
    internal class Fixture(private val action: Boolean = false) {
        val reader = TemporaryOperationReaders.int32
        val iid = if (action) WinRTAsyncInterfaceIds.IAsyncAction else WinRTAsyncOperationReference.interfaceId(reader.signature)
        var status = WinRTAsyncStatus.Started
        var reads = 0
        private val resultCount = atomic(0)
        val results get() = resultCount.value
        var failResults = false
        var register: (RawAddress) -> Int = { error("Unexpected registration") }
        val cancels = atomic(0)

        private fun installFailure(): Int {
            val info = WinRTRestrictedErrorInfo("async failure", "async failure", null, null)
            ExceptionHelpers.setErrorInfo(WinRTRuntimeException("async failure", KnownHResults.E_ACCESSDENIED, restrictedErrorInfo = info))
            return KnownHResults.E_ACCESSDENIED.value
        }

        private val unused = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { error("Unused") }
        private val getStatus = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
            reads++
            PlatformAbi.writeInt32(it.single() as RawAddress, status.abiValue)
            0
        }
        private val error = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
            PlatformAbi.writeInt32(it.single() as RawAddress, installFailure())
            0
        }
        private val cancel = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) {
            cancels.incrementAndGet()
            0
        }
        private val put = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
            register(it.single() as RawAddress)
        }
        private val getResults = if (action) WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) {
            resultCount.incrementAndGet()
            if (failResults) installFailure() else 0
        } else WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
            resultCount.incrementAndGet()
            PlatformAbi.writeInt32(it.single() as RawAddress, 42)
            if (failResults) installFailure() else 0
        }
        val host = WinRTInspectableComObject(listOf(
            WinRTInspectableInterfaceDefinition(iid, listOf(put, unused, getResults)),
            WinRTInspectableInterfaceDefinition(WinRTAsyncInterfaceIds.IAsyncInfo, listOf(unused, getStatus, error, cancel)),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown),
        ), defaultInterfaceId = iid)

        fun complete(handler: RawAddress, sender: RawAddress = RawAddress.Null, terminal: WinRTAsyncStatus = WinRTAsyncStatus.Completed) {
            WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(handler.asRawComPtr(), 3,
                sender, terminal.abiValue))
        }

        suspend fun run(block: suspend (IWinRTObject) -> Unit) {
            host.use {
                val call = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
                    PlatformAbi.writePointer(it.single() as RawAddress, checkNotNull(host.tryCreateDetachedReference(iid)))
                    0
                }
                val sourceId = Guid("f304ac3d-75d0-4387-b95e-83d7196d701a")
                WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(sourceId, listOf(call)))).use { source ->
                    source.createReference(sourceId).use { ref ->
                        val base = host.currentReferenceCount()
                        block(object : IWinRTObject { override val nativeObject = ref })
                        assertEquals(base, host.currentReferenceCount())
                        assertEquals(0, AsyncHandlerSlots.live)
                    }
                }
            }
            assertEquals(0, host.currentReferenceCount())
        }
    }

    @Test
    fun completed_sender_reads_once_and_preserves_get_results_failure() = runBlocking {
        val previous = WinRTPlatformApi.borrowRestrictedErrorInfoRaw()
        try {
            for (action in listOf(false, true)) {
                val f = Fixture(action)
                f.run { receiver ->
                    var terminal = WinRTAsyncStatus.Completed
                    f.register = { handler ->
                        val sender = checkNotNull(f.host.tryCreateDetachedReference(f.iid))
                        try {
                            f.complete(handler, sender, terminal)
                        } finally {
                            WinRTPlatformApi.releaseRaw(sender)
                        }
                        0
                    }
                    suspend fun awaitResult() {
                        if (action) awaitTemporaryAsyncAction(receiver, 6)
                        else assertEquals(42, awaitTemporaryAsyncOperation(receiver, 6, f.reader))
                    }
                    awaitResult()
                    assertEquals(1, f.results)
                    f.failResults = true
                    for (status in listOf(WinRTAsyncStatus.Completed, WinRTAsyncStatus.Error)) {
                        terminal = status
                        val failure = assertFailsWith<WinRTRuntimeException> { awaitResult() }
                        assertEquals(KnownHResults.E_ACCESSDENIED, failure.hResult)
                        assertEquals("async failure", failure.restrictedErrorInfo?.description)
                    }
                    terminal = WinRTAsyncStatus.Canceled
                    assertFailsWith<CancellationException> { awaitResult() }
                    assertEquals(2, f.results)
                }
            }
        } finally {
            WinRTPlatformApi.setRestrictedErrorInfoRaw(previous ?: RawAddress.Null)
            if (previous != null) WinRTPlatformApi.releaseRaw(previous)
        }
    }

    @Test
    fun concurrent_completion_drains_fast_slots_and_overflow() = runBlocking {
        withTimeout(60_000) {
            val f = Fixture()
            f.run { receiver ->
                val handlers = mutableListOf<RawAddress>()
                f.register = {
                    WinRTPlatformApi.addRefRaw(it)
                    handlers.add(it)
                    0
                }
                val waiters = List(96) {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        assertEquals(42, awaitTemporaryAsyncOperation(receiver, 6, f.reader))
                    }
                }
                assertEquals(96, AsyncHandlerSlots.live)
                handlers.map { handler ->
                    launch(Dispatchers.Default) {
                        try {
                            f.complete(handler)
                        } finally {
                            WinRTPlatformApi.releaseRaw(handler)
                        }
                    }
                }.forEach { it.join() }
                waiters.forEach { it.join() }
            }
        }
    }

    @Test
    fun synchronous_invoke_and_failed_setters_release_their_references() = runBlocking {
        val f = Fixture()
        f.run { receiver ->
            f.register = { handler ->
                for (iid in listOf(IID.IUnknown, IID.IAgileObject, f.reader.handlerIid)) {
                    withQueryInterfaceResult(handler, iid) { hr, queried ->
                        WinRTPlatformApi.checkSucceededRaw(hr)
                        WinRTPlatformApi.releaseRaw(queried)
                    }
                }
                f.complete(handler)
                f.complete(handler)
                0
            }
            assertEquals(42, awaitTemporaryAsyncOperation(receiver, 6, f.reader))
            assertEquals(1, f.reads)
            assertEquals(1, f.results)
            for (hr in listOf(KnownHResults.E_FAIL, KnownHResults.E_ILLEGAL_METHOD_CALL)) {
                f.register = { hr.value }
                val failure = assertFailsWith<WinRTRuntimeException> { awaitTemporaryAsyncOperation(receiver, 6, f.reader) }
                assertEquals(hr, failure.hResult)
                assertEquals(0, AsyncHandlerSlots.live)
            }
        }
    }

    @Test
    fun preserves_restricted_error_info_before_releasing_results_or_info() = runBlocking {
        val previous = WinRTPlatformApi.borrowRestrictedErrorInfoRaw()
        try {
            val f = Fixture()
            f.run { receiver ->
                f.failResults = true
                for (status in listOf(WinRTAsyncStatus.Completed, WinRTAsyncStatus.Error)) {
                    f.status = status
                    val failure = assertFailsWith<WinRTRuntimeException> { awaitTemporaryAsyncOperation(receiver, 6, f.reader) }
                    assertEquals(KnownHResults.E_ACCESSDENIED, failure.hResult)
                    assertEquals("async failure", failure.restrictedErrorInfo?.description)
                }
            }
        } finally {
            WinRTPlatformApi.setRestrictedErrorInfoRaw(previous ?: RawAddress.Null)
            if (previous != null) WinRTPlatformApi.releaseRaw(previous)
        }
    }

    @Test
    fun background_invoke_races_cancellation_and_late_callbacks_cannot_reuse_slots() = runBlocking {
        withTimeout(60_000) {
            val f = Fixture()
            f.run { receiver ->
                val base = f.host.currentReferenceCount()
                var retained = RawAddress.Null
                f.register = {
                    WinRTPlatformApi.addRefRaw(it)
                    retained = it
                    0
                }
                repeat(1002) { index ->
                    val waiter = launch(start = CoroutineStart.UNDISPATCHED) {
                        assertEquals(42, awaitTemporaryAsyncOperation(receiver, 6, f.reader))
                    }
                    assertFalse(waiter.isCompleted)
                    val handler = retained
                    val gate = CompletableDeferred<Unit>()
                    val callback = launch(Dispatchers.Default) {
                        gate.await()
                        try {
                            f.complete(handler)
                        } finally {
                            assertEquals(0u, WinRTPlatformApi.releaseRaw(handler))
                        }
                    }
                    if (index == 1) waiter.cancel()
                    val cancel = launch(Dispatchers.Default) {
                        gate.await()
                        if (index > 1) waiter.cancel()
                    }
                    gate.complete(Unit)
                    callback.join()
                    cancel.join()
                    waiter.join()
                    if (index == 0) assertFalse(waiter.isCancelled)
                    assertEquals(0, AsyncHandlerSlots.live)
                    assertEquals(base, f.host.currentReferenceCount())
                }
                assertEquals(1002, f.reads)
            }
        }
    }
}
