package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine

internal expect fun putDirectHandler(raw: RawComPtr, iid: Guid, id: Long)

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

private fun RawComPtr.readStatus() = withInfo {
    WinRTAsyncStatus.fromAbi(readScalarGetterBits(it, WinRTAsyncInfoVftblSlots.Status).toInt())
}

private fun RawComPtr.requestCancel() {
    runCatching {
        withInfo { WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invoke(it.asRawComPtr(), WinRTAsyncInfoVftblSlots.Cancel)) }
    }
}

private fun RawComPtr.releaseAsync() = releaseAfterTracking { WinRTPlatformApi.releaseRaw(asRawAddress()) }

@Suppress("UNCHECKED_CAST")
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

// The generation prevents a late Invoke or final Release from consuming a
// replacement waiter. No COM calls or coroutine dispatch under this lock.
internal object AsyncHandlerSlots {
    private class Slot {
        var generation = 0L
        var next = -1
        var target: DirectAgileAsyncAwaitState<*>? = null
    }
    private val lock = PlatformLock()
    private val slots = ArrayList<Slot>()
    private var free = -1
    private var count = 0
    val live get() = lock.withLock { count }

    fun add(target: DirectAgileAsyncAwaitState<*>): Long = lock.withLock {
        val index = if (free < 0) slots.size.also { slots.add(Slot()) } else free.also { free = slots[it].next }
        val slot = slots[index]
        slot.target = target
        slot.generation += 1L shl 32
        count++
        slot.generation or index.toLong()
    }

    fun take(id: Long): DirectAgileAsyncAwaitState<*>? = lock.withLock {
        val index = id.toInt()
        val slot = slots[index]
        if (slot.generation != (id and -0x100000000L)) return@withLock null
        val target = slot.target ?: return@withLock null
        slot.target = null
        slot.next = free
        free = index
        count--
        target
    }
}

internal fun dispatchAsyncHandler(id: Long, status: Int) {
    if (status == 0) return
    try {
        AsyncHandlerSlots.take(id)?.complete(status)
    } catch (failure: Throwable) {
        winRTProjectionInboundFailure(failure)
    }
}

internal class DirectAgileAsyncAwaitState<T : Any>(
    private val raw: RawComPtr,
    private val reader: TemporaryOperationReader<T>?,
    private val continuation: CancellableContinuation<T>,
) : (Throwable?) -> Unit {
    private val rawRefs = atomic(1)
    private var id = 0L

    private fun drop() {
        if (rawRefs.decrementAndGet() == 0) raw.releaseAsync()
    }

    fun start() {
        // Registration can reenter both Invoke and cancellation before returning.
        rawRefs.incrementAndGet()
        try {
            id = AsyncHandlerSlots.add(this)
            continuation.invokeOnCancellation(this)
            if (!continuation.isCancelled) {
                putDirectHandler(raw, reader?.handlerIid ?: WinRTAsyncInterfaceIds.AsyncActionCompletedHandler, id)
            }
        } catch (failure: Throwable) {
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
        } finally {
            drop()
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

    fun complete(status: Int) {
        val result = runCatching {
            check(status != -1) { "Completed handler was released without invocation" }
            raw.terminal(WinRTAsyncStatus.fromAbi(status), reader)
        }
        drop()
        continuation.resumeWith(result)
    }
}
