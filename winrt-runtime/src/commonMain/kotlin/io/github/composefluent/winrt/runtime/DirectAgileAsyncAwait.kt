package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine

internal expect fun putDirectHandler(raw: RawComPtr, iid: Guid, id: Long, mode: Int)

private inline fun <T> RawComPtr.withInfo(block: (RawAddress) -> T): T =
    withQueryInterfaceResult(asRawAddress(), WinRTAsyncInterfaceIds.IAsyncInfo) { hr, info ->
        if (hr < 0) throwOwnedInterfaceResultFailure(hr, info, "QueryInterface(IAsyncInfo)")
        require(!PlatformAbi.isNull(info))
        try {
            block(info)
        } finally {
            WinRTPlatformApi.releaseRaw(info)
        }
    }

@RetainNativeEntry @NoNativeInline
private fun RawComPtr.readStatus() = withInfo {
    WinRTAsyncStatus.fromAbi(readScalarGetterBits(it, WinRTAsyncInfoVftblSlots.Status).toInt())
}

@RetainNativeEntry @NoNativeInline
private fun RawComPtr.requestCancel() {
    runCatching {
        withInfo { WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invoke(it.asRawComPtr(), WinRTAsyncInfoVftblSlots.Cancel)) }
    }
}

private fun RawComPtr.releaseAsync() = releaseAfterTracking { WinRTPlatformApi.releaseRaw(asRawAddress()) }

@Suppress("UNCHECKED_CAST")
@RetainNativeEntry @NoNativeInline
private fun <T : Any> RawComPtr.terminal(status: WinRTAsyncStatus, reader: TemporaryOperationReader<T>?): T {
    val kind = if (reader == null) "action" else "operation"
    return when (status) {
        WinRTAsyncStatus.Completed -> reader?.read(this) ?: run {
            WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invoke(this, WinRTAsyncActionVftblSlots.GetResults))
            Unit as T
        }
        WinRTAsyncStatus.Canceled -> throw winRTAsyncCancellationException(kind)
        WinRTAsyncStatus.Error -> withInfo {
            val code = HResult(readScalarGetterBits(it, WinRTAsyncInfoVftblSlots.ErrorCode).toInt())
            throw winRTAsyncErrorException(code, kind)
        }
        WinRTAsyncStatus.Started -> error("No terminal result")
    }
}

@RetainNativeEntry @NoNativeInline
internal suspend fun <T : Any> awaitOwnedAgile(
    raw: RawComPtr, reader: TemporaryOperationReader<T>?, job: Job?, active: Boolean, tag: Int,
): T {
    var pending = false
    try {
        if (!active) {
            raw.requestCancel()
            job?.ensureActive()
        }
        val status = if (tag == ASYNC_INACTIVE) raw.readStatus() else WinRTAsyncStatus.fromAbi(tag)
        if (status == WinRTAsyncStatus.Completed)
            return consumeCompletedAsync({ job?.ensureActive() }) { raw.terminal(status, reader) }
        if (status != WinRTAsyncStatus.Started) {
            job?.ensureActive()
            return raw.terminal(status, reader)
        }
        pending = true
    } finally {
        if (!pending) raw.releaseAsync()
    }
    return suspendCancellableCoroutine { continuation ->
        DirectAgileAsyncAwaitState(raw, reader, continuation).start()
    }
}

// Each waiter is published once. Check its ticket and CAS the same instance
// so a stale callback cannot clear a replacement, even across slot reuse.
internal object AsyncHandlerSlots {
    private const val SIZE = 64
    private class Slot { val target = atomic<DirectAgileAsyncAwaitState<*>?>(null) }
    private val slots = Array(SIZE) { Slot() }
    private val sequence = atomic(0L)
    private val lock = PlatformLock()
    private val overflow = mutableMapOf<Long, DirectAgileAsyncAwaitState<*>>()
    val live get() = slots.count { it.target.value != null } + lock.withLock { overflow.size }

    fun add(target: DirectAgileAsyncAwaitState<*>) {
        val ticket = sequence.incrementAndGet()
        repeat(SIZE) { offset ->
            val index = (ticket.toInt() + offset) and (SIZE - 1)
            target.id = (ticket shl 6) or index.toLong()
            if (slots[index].target.compareAndSet(null, target)) return
        }
        lock.withLock {
            target.id = ticket or Long.MIN_VALUE
            overflow[target.id] = target
        }
    }

    fun take(id: Long): DirectAgileAsyncAwaitState<*>? {
        if (id < 0) return lock.withLock { overflow.remove(id) }
        val slot = slots[id.toInt() and (SIZE - 1)]
        val target = slot.target.value ?: return null
        return if (target.id == id && slot.target.compareAndSet(target, null)) target else null
    }
}

internal fun dispatchAsyncHandler(id: Long, status: Int, hr: Int = 0, bits: Long = 0L, resultsRead: Int = 0) {
    if (status == 0) return
    try {
        AsyncHandlerSlots.take(id)?.complete(status, hr, bits, resultsRead)
    } catch (failure: Throwable) {
        winRTProjectionInboundFailure(failure)
    }
}

internal class DirectAgileAsyncAwaitState<T : Any>(
    private val raw: RawComPtr,
    private val reader: TemporaryOperationReader<T>?,
    private val continuation: CancellableContinuation<T>,
) : (Throwable?) -> Unit {
    // One claim for callback/cancellation and one for start, which can be reentered.
    private val rawRefs = atomic(2)
    var id = 0L

    private fun drop() {
        if (rawRefs.decrementAndGet() == 0) raw.releaseAsync()
    }

    fun start() {
        try {
            AsyncHandlerSlots.add(this)
            continuation.invokeOnCancellation(this)
            if (!continuation.isCancelled) {
                val iid = reader?.handlerIid ?: WinRTAsyncInterfaceIds.AsyncActionCompletedHandler
                putDirectHandler(raw, iid, id, if (reader == null) 0 else 1)
            }
        } catch (failure: Throwable) {
            handleStartFailure(failure)
        } finally {
            drop()
        }
    }

    @RetainNativeEntry @NoNativeInline
    private fun handleStartFailure(failure: Throwable) {
        if (id == 0L || AsyncHandlerSlots.take(id) != null) {
            // A producer can reach Completed while refusing registration.
            // Only recover that race on generic failure, never on duplicate assignment.
            if (failure is WinRTRuntimeException && failure.hResult == KnownHResults.E_FAIL &&
                runCatching { raw.readStatus() }.getOrNull() == WinRTAsyncStatus.Completed
            ) complete(WinRTAsyncStatus.Completed.abiValue)
            else {
                drop()
                continuation.resumeWith(Result.failure(failure))
            }
        }
    }

    override fun invoke(cause: Throwable?) {
        while (true) {
            val refs = rawRefs.value
            if (refs == 0) return
            if (rawRefs.compareAndSet(refs, refs + 1)) break
        }
        try {
            if (AsyncHandlerSlots.take(id) != null) drop()
            raw.requestCancel()
        } finally {
            drop()
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun complete(status: Int, hr: Int = 0, bits: Long = 0L, resultsRead: Int = 0) {
        val result = runCatching {
            check(status != -1) { "Completed handler was released without invocation" }
            if (resultsRead != 0) {
                if (hr < 0) throw ExceptionHelpers.exceptionFor(HResult(hr))
                reader?.fromBits(bits) ?: (Unit as T)
            } else raw.terminal(WinRTAsyncStatus.fromAbi(status), reader)
        }
        drop()
        continuation.resumeWith(result)
    }
}
