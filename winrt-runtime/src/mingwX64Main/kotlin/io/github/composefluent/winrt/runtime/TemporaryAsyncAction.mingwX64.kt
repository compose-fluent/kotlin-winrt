package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext

/** Only the vtable call borrows the receiver. A successful call transfers its own reference. */
private fun readOwnedAsyncResult(receiver: IWinRTObject, slot: Int, argument: UInt): RawAddress =
    receiver.nativeObject.readOwnedAbiResult { instance ->
        withVtablePointerResult(instance, slot, argument) { hr, pointer ->
            if (hr < 0) throwOwnedInterfaceResultFailure(hr, pointer, "WinRT call")
            pointer
        }
    }

@PublishedApi
internal suspend fun awaitTemporaryAsyncAction(
    receiver: IWinRTObject, slot: Int,
) = awaitOwnedAction(winRTReadOwnedInterfaceGetter(receiver.nativeObject, slot))

@PublishedApi
internal suspend fun awaitTemporaryAsyncAction(
    receiver: IWinRTObject, slot: Int, value: Int,
) = awaitOwnedAction(readOwnedAsyncResult(receiver, slot, value.toUInt()))

@PublishedApi
internal suspend fun awaitTemporaryAsyncAction(
    receiver: IWinRTObject, slot: Int, value: UInt,
) = awaitOwnedAction(readOwnedAsyncResult(receiver, slot, value))

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryAsyncOperation(
    receiver: IWinRTObject, slot: Int, reader: TemporaryOperationReader<T>,
): T = awaitOwnedOperation(winRTReadOwnedInterfaceGetter(receiver.nativeObject, slot), reader)

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryAsyncOperation(
    receiver: IWinRTObject, slot: Int, value: Int, reader: TemporaryOperationReader<T>,
): T = awaitOwnedOperation(readOwnedAsyncResult(receiver, slot, value.toUInt()), reader)

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryAsyncOperation(
    receiver: IWinRTObject, slot: Int, value: UInt, reader: TemporaryOperationReader<T>,
): T = awaitOwnedOperation(readOwnedAsyncResult(receiver, slot, value), reader)

/**
 * A non-escaping agile result stays on the caller's apartment through both cancellation checks.
 * A pending or apartment-bound result transfers the same acquisition to its normal COM owner.
 * The suspend call is outside the release scope so the fast path needs no continuation state.
 */
private suspend inline fun <T : Any> consumeTemporaryAsync(
    pointer: RawAddress,
    status: (RawComPtr, Job?) -> WinRTAsyncStatus?,
    completed: (RawComPtr, Job?) -> T,
    adopt: (RawComPtr, CoroutineContext?, Boolean, WinRTAsyncStatus?) -> T,
): T {
    require(!PlatformAbi.isNull(pointer)) { "Required value was null." }
    val raw = pointer.asRawComPtr()
    val agile = ComWrappersSupport.withProjectionFailureCleanup(pointer) { ComThreadingSupport.isFreeThreaded(raw) }
    if (!agile) return adopt(raw, null, false, null)
    val context: CoroutineContext
    val active: Boolean
    val seen: WinRTAsyncStatus?
    val result: T?
    try {
        context = currentCoroutineContext()
        val job = context[Job]
        active = job?.isActive ?: true
        seen = if (active) status(raw, job) else null
        result = if (seen == WinRTAsyncStatus.Completed) completed(raw, job) else null
    } catch (failure: Throwable) {
        releaseOwnedAsyncAfterTracking(pointer)
        throw failure
    }
    if (result != null) {
        releaseOwnedAsyncAfterTracking(pointer)
        return result
    }
    return adopt(raw, context, active, seen)
}

private suspend fun awaitOwnedAction(pointer: RawAddress) = consumeTemporaryAsync(
    pointer,
    status = { raw, job -> consumeAgileActionIfCompleted(raw) { job?.ensureActive() } },
    completed = { _, _ -> Unit }, // The fused action status call already consumed GetResults.
    adopt = { raw, context, active, seen ->
        if (context == null) adoptAction(raw, WinRTObjectReferenceMarshalingType.Standard).await()
        else awaitAdoptedAgileAction(raw, context, active, seen)
    },
)

private suspend fun <T : Any> awaitOwnedOperation(pointer: RawAddress, reader: TemporaryOperationReader<T>): T =
    consumeTemporaryAsync(
        pointer,
        status = { raw, _ -> readTemporaryOperationStatus(raw) },
        completed = { raw, job -> consumeCompletedAsync({ job?.ensureActive() }) { reader.read(raw) } },
        adopt = { raw, context, active, seen -> awaitAdoptedOperation(raw, reader, context, active, seen) },
    )

private suspend fun <T : Any> awaitAdoptedOperation(
    raw: RawComPtr,
    reader: TemporaryOperationReader<T>,
    context: CoroutineContext?,
    active: Boolean,
    seen: WinRTAsyncStatus?,
): T {
    val mode = if (context == null) WinRTObjectReferenceMarshalingType.Standard else WinRTObjectReferenceMarshalingType.Agile
    val operation = reader.adopt(raw, mode)
    if (context == null) return operation.await()
    return operation.awaitOperationStatus(context, operation.adoptedStatus(context, active, seen))
}

private fun WinRTAsyncInfoReference.adoptedStatus(
    context: CoroutineContext, active: Boolean, seen: WinRTAsyncStatus?,
): WinRTAsyncStatus {
    if (!active) {
        runCatching { cancel() }
        context.ensureActive()
        return status()
    }
    // Mirror readAsyncStatus: acquire the persistent IAsyncInfo only on a miss or Started.
    return if (seen == null || seen == WinRTAsyncStatus.Started) {
        WinRTAsyncStatus.fromAbi(readAsyncInfoInt32(WinRTAsyncInfoVftblSlots.Status))
    } else seen
}

// Keep coroutine state for cancellation and pending operations out of the
// synchronous completion frame. Adoption consumes the original reference.
private suspend fun awaitAdoptedAgileAction(
    raw: RawComPtr,
    context: CoroutineContext,
    active: Boolean,
    seen: WinRTAsyncStatus?,
) {
    val action = adoptAction(raw, WinRTObjectReferenceMarshalingType.Agile)
    return action.awaitActionStatus(context, action.adoptedStatus(context, active, seen))
}

private fun adoptAction(raw: RawComPtr, marshalingType: WinRTObjectReferenceMarshalingType): WinRTAsyncActionReference {
    val owner = createProjectedResultOwner(raw, WinRTAsyncInterfaceIds.IAsyncAction, marshalingType)
    return ComWrappersSupport.withProjectionFailureCleanup(owner) { WinRTAsyncActionReference(owner) }
}
