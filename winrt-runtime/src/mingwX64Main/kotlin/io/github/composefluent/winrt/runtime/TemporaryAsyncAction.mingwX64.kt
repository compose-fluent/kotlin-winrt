package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext

/** A generated owned result immediately consumed by the library's requireNotNull(...).await(). */
@PublishedApi
internal suspend fun awaitTemporaryAsyncAction(receiver: IWinRTObject, slot: Int) {
    val pointer = winRTReadOwnedInterfaceGetter(receiver.nativeObject, slot)
    require(!PlatformAbi.isNull(pointer)) { "Required value was null." }
    val raw = pointer.asRawComPtr()
    val agile = ComWrappersSupport.withProjectionFailureCleanup(pointer) {
        ComThreadingSupport.isFreeThreaded(raw)
    }
    if (!agile) return adoptAction(raw, WinRTObjectReferenceMarshalingType.Standard).await()

    // An external agile action starts with just the primary interface and
    // no tracker, cached sibling or registered RCW. This result has no alias
    // in Kotlin. Only a synchronous terminal action can stay in this scope.
    val context: CoroutineContext
    val job: Job?
    val active: Boolean
    val seen: WinRTAsyncStatus?
    try {
        context = currentCoroutineContext()
        job = context[Job]
        active = job?.isActive ?: true
        seen = if (active) {
            readAgileOptionalQueriedInt32(raw, WinRTAsyncInterfaceIds.IAsyncInfo, WinRTAsyncInfoVftblSlots.Status)
                ?.let(WinRTAsyncStatus::fromAbi)
        } else null
    } catch (failure: Throwable) {
        releaseOwnedActionAfterTracking(pointer)
        throw failure
    }
    if (seen == WinRTAsyncStatus.Completed) {
        try {
            // GetResults can race with cancellation. Reuse the Job, never its earlier state.
            consumeCompletedAction({ job?.ensureActive() }) {
                WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invoke(raw, WinRTAsyncActionVftblSlots.GetResults))
            }
        } finally {
            // End only this acquisition. IAsyncInfo.Close is a separate public operation.
            releaseOwnedActionAfterTracking(pointer)
        }
        return
    }

    // Adoption consumes the same reference, including on construction failure.
    val action = adoptAction(raw, WinRTObjectReferenceMarshalingType.Agile)
    if (!active) {
        runCatching { action.cancel() }
        context.ensureActive()
        return action.awaitActionStatus(context, action.status())
    }
    val status = if (seen == null || seen == WinRTAsyncStatus.Started) {
        WinRTAsyncStatus.fromAbi(action.readAsyncInfoInt32(WinRTAsyncInfoVftblSlots.Status))
    } else seen
    return action.awaitActionStatus(context, status)
}

private fun adoptAction(raw: RawComPtr, marshalingType: WinRTObjectReferenceMarshalingType): WinRTAsyncActionReference {
    val owner = createProjectedResultOwner(raw, WinRTAsyncInterfaceIds.IAsyncAction, marshalingType)
    return ComWrappersSupport.withProjectionFailureCleanup(owner) { WinRTAsyncActionReference(owner) }
}
