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
    val active: Boolean
    val seen: WinRTAsyncStatus?
    try {
        context = currentCoroutineContext()
        val job = context[Job]
        active = job?.isActive ?: true
        // GetResults can race with cancellation. Reuse the Job, never its earlier state.
        seen = if (active) consumeAgileActionIfCompleted(raw) { job?.ensureActive() } else null
    } catch (failure: Throwable) {
        releaseOwnedActionAfterTracking(pointer)
        throw failure
    }
    if (seen == WinRTAsyncStatus.Completed) {
        // End only this acquisition. IAsyncInfo.Close is a separate public operation.
        releaseOwnedActionAfterTracking(pointer)
        return
    }

    return awaitAdoptedAgileAction(raw, context, active, seen)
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
