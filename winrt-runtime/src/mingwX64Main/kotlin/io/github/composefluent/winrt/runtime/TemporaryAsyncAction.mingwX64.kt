package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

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
    scalar: Boolean,
    decode: (Long) -> T,
    fallback: (RawComPtr) -> T,
    adoptStandard: (RawComPtr) -> T,
    adoptAgile: (RawComPtr, Job?, Boolean, WinRTAsyncStatus?) -> T,
): T {
    require(!PlatformAbi.isNull(pointer)) { "Required value was null." }
    val raw = pointer.asRawComPtr()
    val agile = ComWrappersSupport.withProjectionFailureCleanup(pointer) { ComThreadingSupport.isFreeThreaded(raw) }
    if (!agile) return adoptStandard(raw)
    val job: Job?
    val active: Boolean
    var seen: WinRTAsyncStatus? = null
    val result: T?
    try {
        job = currentCoroutineContext()[Job]
        active = job?.isActive ?: true
        result = if (!active) null else consumeAgileAsyncIfCompleted(
            raw, scalar, { job?.ensureActive() }, decode, fallback, { seen = it },
        )
    } catch (failure: Throwable) {
        releaseOwnedAsyncAfterTracking(pointer)
        throw failure
    }
    if (result != null) {
        releaseOwnedAsyncAfterTracking(pointer)
        return result
    }
    return adoptAgile(raw, job, active, seen)
}

private suspend fun awaitOwnedAction(pointer: RawAddress) = consumeTemporaryAsync(
    pointer,
    scalar = false,
    decode = { Unit },
    fallback = { raw -> WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invoke(raw, WinRTAsyncActionVftblSlots.GetResults)) },
    adoptStandard = { raw -> adoptAction(raw, WinRTObjectReferenceMarshalingType.Standard).await() },
    adoptAgile = { raw, job, active, seen -> awaitAdoptedAgileAction(raw, job, active, seen) },
)

private suspend fun <T : Any> awaitOwnedOperation(pointer: RawAddress, reader: TemporaryOperationReader<T>): T =
    consumeTemporaryAsync(
        pointer,
        scalar = true,
        decode = reader::fromBits,
        fallback = reader::read,
        adoptStandard = { raw -> reader.adopt(raw, WinRTObjectReferenceMarshalingType.Standard).await() },
        adoptAgile = { raw, job, active, seen -> awaitAdoptedAgileOperation(raw, reader, job, active, seen) },
    )

private suspend fun <T : Any> awaitAdoptedAgileOperation(
    raw: RawComPtr,
    reader: TemporaryOperationReader<T>,
    job: Job?,
    active: Boolean,
    seen: WinRTAsyncStatus?,
): T {
    val operation = reader.adopt(raw, WinRTObjectReferenceMarshalingType.Agile)
    return operation.awaitOperationStatus(job, operation.adoptedStatus(job, active, seen))
}

private fun WinRTAsyncInfoReference.adoptedStatus(
    job: Job?, active: Boolean, seen: WinRTAsyncStatus?,
): WinRTAsyncStatus {
    if (!active) {
        runCatching { cancel() }
        checkNotNull(job).ensureActive()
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
    job: Job?,
    active: Boolean,
    seen: WinRTAsyncStatus?,
) {
    val action = adoptAction(raw, WinRTObjectReferenceMarshalingType.Agile)
    return action.awaitActionStatus(job, action.adoptedStatus(job, active, seen))
}

private fun adoptAction(raw: RawComPtr, marshalingType: WinRTObjectReferenceMarshalingType): WinRTAsyncActionReference {
    val owner = createProjectedResultOwner(raw, WinRTAsyncInterfaceIds.IAsyncAction, marshalingType)
    return ComWrappersSupport.withProjectionFailureCleanup(owner) { WinRTAsyncActionReference(owner) }
}
