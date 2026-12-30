package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private inline fun IWinRTObject.readAsyncAddress(crossinline read: (RawComPtr) -> RawAddress): RawAddress {
    // Select and reserve the receiver once. Keep a single ABI call and a single
    // ownership transfer even when the result is a scalar instead of a pointer.
    val fused = this as? WinRTObjectBase<*>
    val external = if (fused == null || fused.embeddedPointerBits == 0L) nativeObject else null
    val state = if (external != null) external.beginCallWithState() else {
        fused!!.beginFusedEmbeddedCall()
        null
    }
    val result = try {
        read(if (external == null) RawComPtr(fused!!.embeddedPointerBits) else external.pointerForCallState(state))
    } catch (failure: Throwable) {
        failAsyncLease(fused, external, state, failure)
    }
    if (external != null) {
        if (external.embeddedCallPointer.value != 0L && external.tryEndEmbeddedCall()) winRTKeepAlive(external)
        else finishExternalAsyncLease(external, state, result)
    } else {
        if (!fused!!.tryEndFusedEmbeddedCall()) finishNestedInterfaceGetter(fused, result)
        winRTKeepAlive(fused)
    }
    return result
}

@RetainNativeEntry @NoNativeInline
private fun failAsyncLease(
    fused: WinRTObjectBase<*>?, external: ComObjectReference?, state: RawComObjectReferenceSupport?, failure: Throwable,
): Nothing = ComWrappersSupport.rethrowAfterProjectionCleanup(failure) {
    if (external != null) external.endCallWithState(state) else fused!!.endObjectCallWithState(null)
}

@RetainNativeEntry @NoNativeInline
private fun finishExternalAsyncLease(external: ComObjectReference, state: RawComObjectReferenceSupport?, result: RawAddress) {
    try {
        external.endCallWithState(state)
    } catch (failure: Throwable) {
        if (result != RawAddress.Null) ComWrappersSupport.failOwnedProjection(result, failure)
        throw failure
    }
}

private fun readOwnedAsyncResult(receiver: IWinRTObject, slot: Int): RawAddress =
    if (receiver is WinRTObjectBase<*>) winRTReadOwnedInterfaceGetter(receiver, slot)
    else winRTReadOwnedInterfaceGetter(receiver.nativeObject, slot)

/** Only the vtable call borrows the receiver. A successful call transfers its own reference. */
private fun readOwnedAsyncResult(receiver: IWinRTObject, slot: Int, argument: UInt): RawAddress =
    receiver.readAsyncAddress { instance ->
        withVtablePointerResult(instance, slot, argument) { hr, pointer ->
            if (hr < 0) throwOwnedInterfaceResultFailure(hr, pointer, "WinRT call")
            pointer
        }
    }

// Nullable producers optimized through requireNotNull keep their original
// IllegalArgumentException. Direct awaits of required results must instead
// reproduce the ABI guard in the generated method that the lowering bypasses.
private fun checkAsyncPointer(pointer: RawAddress, required: Boolean) {
    if (!PlatformAbi.isNull(pointer)) return
    if (required) error("WINRT_E_NULL_ABI_RETURN")
    throw IllegalArgumentException("Required value was null.")
}

@PublishedApi
internal suspend fun awaitTemporaryAsyncAction(
    receiver: IWinRTObject, slot: Int,
) = awaitDirectAction(receiver, slot, 0u, false, required = false)

@PublishedApi
internal suspend fun awaitTemporaryAsyncAction(
    receiver: IWinRTObject, slot: Int, value: Int,
) = awaitDirectAction(receiver, slot, value.toUInt(), true, required = false)

@PublishedApi
internal suspend fun awaitTemporaryAsyncAction(
    receiver: IWinRTObject, slot: Int, value: UInt,
) = awaitDirectAction(receiver, slot, value, true, required = false)

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryAsyncOperation(
    receiver: IWinRTObject, slot: Int, reader: TemporaryOperationReader<T>,
): T = awaitDirectOperation(receiver, slot, 0u, false, reader, required = false)

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryAsyncOperation(
    receiver: IWinRTObject, slot: Int, value: Int, reader: TemporaryOperationReader<T>,
): T = awaitDirectOperation(receiver, slot, value.toUInt(), true, reader, required = false)

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryAsyncOperation(
    receiver: IWinRTObject, slot: Int, value: UInt, reader: TemporaryOperationReader<T>,
): T = awaitDirectOperation(receiver, slot, value, true, reader, required = false)

@PublishedApi
internal suspend fun awaitTemporaryAsyncRequiredAction(
    receiver: IWinRTObject, slot: Int,
) = awaitDirectAction(receiver, slot, 0u, false, required = true)

@PublishedApi
internal suspend fun awaitTemporaryAsyncRequiredAction(
    receiver: IWinRTObject, slot: Int, value: Int,
) = awaitDirectAction(receiver, slot, value.toUInt(), true, required = true)

@PublishedApi
internal suspend fun awaitTemporaryAsyncRequiredAction(
    receiver: IWinRTObject, slot: Int, value: UInt,
) = awaitDirectAction(receiver, slot, value, true, required = true)

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryAsyncRequiredOperation(
    receiver: IWinRTObject, slot: Int, reader: TemporaryOperationReader<T>,
): T = awaitDirectOperation(receiver, slot, 0u, false, reader, required = true)

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryAsyncRequiredOperation(
    receiver: IWinRTObject, slot: Int, value: Int, reader: TemporaryOperationReader<T>,
): T = awaitDirectOperation(receiver, slot, value.toUInt(), true, reader, required = true)

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryAsyncRequiredOperation(
    receiver: IWinRTObject, slot: Int, value: UInt, reader: TemporaryOperationReader<T>,
): T = awaitDirectOperation(receiver, slot, value, true, reader, required = true)

/**
 * A non-escaping agile result stays on the caller's apartment through both cancellation checks.
 * A pending or apartment-bound result transfers the same acquisition to its normal COM owner.
 * The suspend call is outside the release scope so the fast path needs no continuation state.
 */
private suspend inline fun <T : Any> consumeTemporaryAsync(
    pointer: RawAddress,
    scalar: Boolean,
    resultsSlot: Int,
    required: Boolean,
    decode: (Long) -> T,
    fallback: (RawComPtr) -> T,
    adoptStandard: (RawComPtr) -> T,
    adoptAgile: (RawComPtr, Job?, Boolean, WinRTAsyncStatus?) -> T,
): T {
    checkAsyncPointer(pointer, required)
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
            raw, scalar, resultsSlot, { job?.ensureActive() }, decode, fallback, { seen = it },
        )
    } catch (failure: Throwable) {
        releaseAfterTracking { WinRTPlatformApi.releaseRaw(pointer) }
        throw failure
    }
    if (result != null) {
        releaseAfterTracking { WinRTPlatformApi.releaseRaw(pointer) }
        return result
    }
    return adoptAgile(raw, job, active, seen)
}

internal const val ASYNC_STANDARD = -1
internal const val ASYNC_INACTIVE = -2
internal const val ASYNC_DONE = -3
private const val RESULTS_FAILED = -4
private const val CALL_FAILED = -6

internal expect inline fun callTemporaryAsync(
    receiver: RawComPtr, slot: Int, arg: UInt, hasArg: Boolean, scalar: Boolean, allow: Boolean,
    consume: (Long, Int, Int) -> RawAddress,
): RawAddress

private suspend fun awaitDirectAction(receiver: IWinRTObject, slot: Int, arg: UInt, hasArg: Boolean, required: Boolean) =
    awaitDirectOperation<Unit>(receiver, slot, arg, hasArg, null, required)

// Keep both shapes in a generic tail call. Specializing the suspend body
// for Unit makes the JVM backend spill a continuation across the await.
@Suppress("UNCHECKED_CAST")
private suspend fun <T : Any> awaitDirectOperation(
    receiver: IWinRTObject, slot: Int, arg: UInt, hasArg: Boolean, reader: TemporaryOperationReader<T>?, required: Boolean,
): T {
    val job = currentCoroutineContext()[Job]
    val active = job?.isActive ?: true
    var status = ASYNC_INACTIVE
    var bits = 0L
    // Only owned pointers cross the lease boundary. A receiver finalizer that
    // throws must never attempt to Release the scalar returned by GetResults.
    val pointer = receiver.readAsyncAddress { instance ->
        callTemporaryAsync(instance, slot, arg, hasArg, reader != null,
            active && !ReferenceTrackerManager.isCollecting) { payload, hr, tag ->
            status = tag
            when {
                tag == ASYNC_DONE -> {
                    bits = payload
                    RawAddress.Null
                }
                tag == CALL_FAILED && hr < 0 ->
                    throwOwnedInterfaceResultFailure(hr, RawAddress(payload), "WinRT call")
                hr < 0 -> failAsyncRead(payload, hr, tag, job)
                else -> RawAddress(payload)
            }
        }
    }
    if (status == ASYNC_DONE) {
        job?.ensureActive()
        return reader?.fromBits(bits) ?: (Unit as T)
    }
    checkAsyncPointer(pointer, required)
    val raw = pointer.asRawComPtr()
    if (status == ASYNC_STANDARD) {
        if (reader != null) return awaitStandardOperation(raw, reader)
        return awaitStandardAction<T>(raw)
    }
    return awaitOwnedAgile(raw, reader, job, active, status)
}

@RetainNativeEntry @NoNativeInline
private suspend fun <T : Any> awaitStandardOperation(raw: RawComPtr, reader: TemporaryOperationReader<T>): T =
    reader.adopt(raw, WinRTObjectReferenceMarshalingType.Standard).await()

@Suppress("UNCHECKED_CAST")
@RetainNativeEntry @NoNativeInline
private suspend fun <T : Any> awaitStandardAction(raw: RawComPtr): T =
    adoptAction(raw, WinRTObjectReferenceMarshalingType.Standard).await() as T

@RetainNativeEntry @NoNativeInline
private fun failAsyncRead(payload: Long, hr: Int, tag: Int, job: Job?): Nothing {
    try {
        val failure = ExceptionHelpers.exceptionFor(HResult(hr))
        if (tag == RESULTS_FAILED) job?.ensureActive()
        throw failure
    } finally {
        releaseAfterTracking { WinRTPlatformApi.releaseRaw(RawAddress(payload)) }
    }
}

@RetainNativeEntry @NoNativeInline
private fun adoptAction(raw: RawComPtr, marshalingType: WinRTObjectReferenceMarshalingType): WinRTAsyncActionReference {
    val owner = createProjectedResultOwner(raw, WinRTAsyncInterfaceIds.IAsyncAction, marshalingType)
    return ComWrappersSupport.withProjectionFailureCleanup(owner) { WinRTAsyncActionReference(owner) }
}

internal expect inline fun <T : Any> consumeAgileAsyncIfCompleted(
    active: RawComPtr,
    scalar: Boolean,
    resultsSlot: Int,
    checkCancellation: () -> Unit,
    decode: (Long) -> T,
    fallback: (RawComPtr) -> T,
    incomplete: (WinRTAsyncStatus?) -> Unit,
): T?

@PublishedApi
internal suspend fun awaitTemporaryProgressAction(
    receiver: IWinRTObject, slot: Int, progress: TemporaryOperationReader<*>,
) = awaitOwnedProgressAction(readOwnedAsyncResult(receiver, slot), progress.signature, required = false)

@PublishedApi
internal suspend fun awaitTemporaryProgressAction(
    receiver: IWinRTObject, slot: Int, value: Int, progress: TemporaryOperationReader<*>,
) = awaitOwnedProgressAction(readOwnedAsyncResult(receiver, slot, value.toUInt()), progress.signature, required = false)

@PublishedApi
internal suspend fun awaitTemporaryProgressAction(
    receiver: IWinRTObject, slot: Int, value: UInt, progress: TemporaryOperationReader<*>,
) = awaitOwnedProgressAction(readOwnedAsyncResult(receiver, slot, value.toUInt()), progress.signature, required = false)

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryProgressOperation(
    receiver: IWinRTObject, slot: Int, progress: TemporaryOperationReader<*>, reader: TemporaryOperationReader<T>,
) = awaitOwnedProgressOperation(readOwnedAsyncResult(receiver, slot), progress.signature, reader, required = false)

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryProgressOperation(
    receiver: IWinRTObject, slot: Int, value: Int, progress: TemporaryOperationReader<*>, reader: TemporaryOperationReader<T>,
) = awaitOwnedProgressOperation(readOwnedAsyncResult(receiver, slot, value.toUInt()), progress.signature, reader, required = false)

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryProgressOperation(
    receiver: IWinRTObject, slot: Int, value: UInt, progress: TemporaryOperationReader<*>, reader: TemporaryOperationReader<T>,
) = awaitOwnedProgressOperation(readOwnedAsyncResult(receiver, slot, value.toUInt()), progress.signature, reader, required = false)

@PublishedApi
internal suspend fun awaitTemporaryProgressRequiredAction(
    receiver: IWinRTObject, slot: Int, progress: TemporaryOperationReader<*>,
) = awaitOwnedProgressAction(readOwnedAsyncResult(receiver, slot), progress.signature, required = true)

@PublishedApi
internal suspend fun awaitTemporaryProgressRequiredAction(
    receiver: IWinRTObject, slot: Int, value: Int, progress: TemporaryOperationReader<*>,
) = awaitOwnedProgressAction(readOwnedAsyncResult(receiver, slot, value.toUInt()), progress.signature, required = true)

@PublishedApi
internal suspend fun awaitTemporaryProgressRequiredAction(
    receiver: IWinRTObject, slot: Int, value: UInt, progress: TemporaryOperationReader<*>,
) = awaitOwnedProgressAction(readOwnedAsyncResult(receiver, slot, value.toUInt()), progress.signature, required = true)

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryProgressRequiredOperation(
    receiver: IWinRTObject, slot: Int, progress: TemporaryOperationReader<*>, reader: TemporaryOperationReader<T>,
) = awaitOwnedProgressOperation(readOwnedAsyncResult(receiver, slot), progress.signature, reader, required = true)

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryProgressRequiredOperation(
    receiver: IWinRTObject, slot: Int, value: Int, progress: TemporaryOperationReader<*>, reader: TemporaryOperationReader<T>,
) = awaitOwnedProgressOperation(readOwnedAsyncResult(receiver, slot, value.toUInt()), progress.signature, reader, required = true)

@PublishedApi
internal suspend fun <T : Any> awaitTemporaryProgressRequiredOperation(
    receiver: IWinRTObject, slot: Int, value: UInt, progress: TemporaryOperationReader<*>, reader: TemporaryOperationReader<T>,
) = awaitOwnedProgressOperation(readOwnedAsyncResult(receiver, slot, value.toUInt()), progress.signature, reader, required = true)

private suspend fun awaitOwnedProgressAction(pointer: RawAddress, progress: WinRTTypeSignature, required: Boolean) {
    suspend fun adopt(raw: RawComPtr) {
        val ids = ComWrappersSupport.withProjectionFailureCleanup(raw.asRawAddress()) {
            val type = WinRTAsyncActionWithProgressReference
            Triple(type.interfaceId(progress), type.progressHandlerInterfaceId(progress), type.completedHandlerInterfaceId(progress))
        }
        WinRTAsyncProjectionInterop.fromOwnedActionWithProgress<Any>(raw.asRawAddress(), ids.first, ids.second, ids.third).await()
    }
    consumeTemporaryAsync(pointer, false, WinRTAsyncActionWithProgressVftblSlots.GetResults, required,
        decode = { Unit },
        fallback = { WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invoke(it, WinRTAsyncActionWithProgressVftblSlots.GetResults)) },
        adoptStandard = { adopt(it) }, adoptAgile = { raw, _, _, _ -> adopt(raw) })
}

private suspend fun <T : Any> awaitOwnedProgressOperation(
    pointer: RawAddress, progress: WinRTTypeSignature, reader: TemporaryOperationReader<T>, required: Boolean,
): T {
    val slot = WinRTAsyncOperationWithProgressVftblSlots.GetResults
    suspend fun adopt(raw: RawComPtr): T {
        val ids = ComWrappersSupport.withProjectionFailureCleanup(raw.asRawAddress()) {
            val type = WinRTAsyncOperationWithProgressReference
            val result = reader.signature
            Triple(type.interfaceId(result, progress), type.progressHandlerInterfaceId(result, progress),
                type.completedHandlerInterfaceId(result, progress))
        }
        return WinRTAsyncProjectionInterop.fromOwnedOperationWithProgress<T, Any>(
            raw.asRawAddress(), ids.first, ids.second, ids.third,
        ) { op -> op.comPtr.withCallPointer { reader.fromBits(readScalarGetterBits(it.asRawAddress(), slot)) } }.await()
    }
    return consumeTemporaryAsync(pointer, true, slot, required, decode = reader::fromBits,
        fallback = { reader.fromBits(readScalarGetterBits(it.asRawAddress(), slot)) },
        adoptStandard = { adopt(it) }, adoptAgile = { raw, _, _, _ -> adopt(raw) })
}
