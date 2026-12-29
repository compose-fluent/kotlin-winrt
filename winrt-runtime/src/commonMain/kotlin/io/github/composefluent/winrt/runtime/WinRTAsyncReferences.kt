package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.concurrent.Volatile

open class WinRTAsyncReferenceBase internal constructor(
    comPtr: ComPtr,
) : ComObjectReference(comPtr) {
    constructor(
        pointer: RawAddress,
        interfaceId: Guid,
    ) : this(ComPtr.create(pointer.asRawComPtr(), interfaceId))

    // An external IAsyncInfo sibling may have its own COM identity-preserving proxy.
    // A local agile CCW stores both vtable records in the same native allocation.
    @Volatile
    private var asyncInfoComPtr: Lazy<ComPtr>? = null

    private var localAsyncInfo = RawAddress.Null

    internal fun bindLocalAsyncInfo(host: WinRTInspectableComObject) {
        // The factory binds this address before publishing the projected reference.
        localAsyncInfo = host.borrowAgileInterfacePointer(WinRTAsyncInterfaceIds.IAsyncInfo)
    }

    private fun getOrCreateAsyncInfoComPtr(): Lazy<ComPtr> {
        asyncInfoComPtr?.let { return it }
        // Keep the initializer's original direct edge to the primary COM owner.
        val nativeOwner = comPtr
        return AsyncInfoInitialization.lock.withLock {
            asyncInfoComPtr ?: lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
                nativeOwner.queryInterface(WinRTAsyncInterfaceIds.IAsyncInfo).getOrThrow()
            }.also { asyncInfoComPtr = it }
        }
    }

    private inline fun <T> withAsyncInfoPointer(block: (RawComPtr) -> T): T {
        val sibling = localAsyncInfo
        if (!PlatformAbi.isNull(sibling)) {
            return comPtr.withCallPointer { block(sibling.asRawComPtr()) }
        }
        val info = getOrCreateAsyncInfoComPtr().value
        // QueryInterface can reenter close before Lazy publishes the sibling.
        // Pair this post-publication check with the final read after primary disposal.
        if (isDisposed) info.close()
        return info.withCallPointer(block)
    }

    internal fun readAsyncInfoInt32(slot: Int): Int =
        withAsyncInfoPointer { pointer ->
            RawAbiResultSupport.int32Result { out -> ComVtableInvoker.invokeArgs(pointer, slot, out) }
        }

    internal fun callAsyncInfo(slot: Int) {
        withAsyncInfoPointer { pointer -> WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invoke(pointer, slot)) }
    }

    internal fun closeAsyncInfo() {
        // C++/WinRT keeps the IAsyncInfo query only for the duration of Close.
        // Cached siblings and tracked or apartment-bound owners retain their normal call path.
        if (PlatformAbi.isNull(localAsyncInfo) && !hasAsyncInfoReference()) {
            val info = comPtr.tryAcquireScopedQueryInterfaceAbi(WinRTAsyncInterfaceIds.IAsyncInfo)
            if (!PlatformAbi.isNull(info)) {
                try {
                    WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invoke(info.asRawComPtr(), WinRTAsyncInfoVftblSlots.Close))
                } finally {
                    WinRTPlatformApi.releaseRaw(info)
                }
                return
            }
        }
        callAsyncInfo(WinRTAsyncInfoVftblSlots.Close)
    }

    internal fun hasAsyncInfoReference(): Boolean {
        val reference = asyncInfoComPtr ?: return false
        return reference.isInitialized()
    }

    internal fun readAsyncStatus(): WinRTAsyncStatus {
        if (PlatformAbi.isNull(localAsyncInfo) && !hasAsyncInfoReference()) {
            // A terminal external result needs just this one status read. A running
            // operation acquires its cached sibling for future status and cancellation.
            val status = comPtr.readOptionalQueriedInt32(WinRTAsyncInterfaceIds.IAsyncInfo, WinRTAsyncInfoVftblSlots.Status)
                ?.let(WinRTAsyncStatus::fromAbi)
            if (status != null && status != WinRTAsyncStatus.Started) return status
        }
        return WinRTAsyncStatus.fromAbi(readAsyncInfoInt32(WinRTAsyncInfoVftblSlots.Status))
    }

    internal fun releaseAsyncInfoReference() {
        val reference = asyncInfoComPtr ?: return
        if (reference.isInitialized()) {
            reference.value.close()
        }
    }
}

// This gate creates only managed state; COM queries run through the original per-holder lazy lock.
private object AsyncInfoInitialization {
    val lock = PlatformLock()
}

open class WinRTAsyncInfoReference internal constructor(
    comPtr: ComPtr,
) : WinRTAsyncReferenceBase(comPtr) {
    constructor(
        pointer: RawAddress,
        interfaceId: Guid = WinRTAsyncInterfaceIds.IAsyncInfo,
    ) : this(ComPtr.create(pointer.asRawComPtr(), interfaceId))

    open fun id(): UInt = readAsyncInfoInt32(WinRTAsyncInfoVftblSlots.Id).toUInt()

    open fun status(): WinRTAsyncStatus = readAsyncStatus()

    open fun errorCode(): HResult = HResult(readAsyncInfoInt32(WinRTAsyncInfoVftblSlots.ErrorCode))

    open fun cancel() = callAsyncInfo(WinRTAsyncInfoVftblSlots.Cancel)

    override fun close() {
        if (isDisposed) {
            return
        }
        try {
            closeAsyncInfo()
        } finally {
            if (hasAsyncInfoReference()) {
                // Preserve sibling-first release for an already published interface.
                try {
                    releaseAsyncInfoReference()
                } finally {
                    super.close()
                }
            } else {
                // Never wait for an in-flight QueryInterface. It may be waiting for Close.
                try {
                    super.close()
                } finally {
                    releaseAsyncInfoReference()
                }
            }
        }
    }
}

@WinRTProjectionInputAdapter(
    abiName = "Windows.Foundation.IAsyncAction",
    owner = "io.github.composefluent.winrt.runtime.WinRTAsyncProjectionInterop",
    function = "toAbi",
)
open class WinRTAsyncActionReference internal constructor(
    comPtr: ComPtr,
) : WinRTAsyncInfoReference(comPtr) {
    constructor(
        pointer: RawAddress,
        interfaceId: Guid = WinRTAsyncInterfaceIds.IAsyncAction,
    ) : this(ComPtr.create(pointer.asRawComPtr(), interfaceId))

    open fun setCompletedHandler(handler: ComObjectReference) {
        comPtr.setAsyncHandler(WinRTAsyncActionVftblSlots.PutCompleted, handler)
    }

    open fun getCompletedHandler(): ComObjectReference? =
        getAsyncHandler(WinRTAsyncActionVftblSlots.GetCompleted, WinRTAsyncInterfaceIds.AsyncActionCompletedHandler)

    open fun getResults() {
        comPtr.getAsyncActionResults(WinRTAsyncActionVftblSlots.GetResults)
    }

    open fun whenCompleted(callback: (WinRTAsyncActionReference, WinRTAsyncStatus) -> Unit): WinRTDelegateHandle {
        val handle = AsyncCompletedHandlers.create(this, AsyncCompletedHandlers.action, callback)
        return handle.registerOrClose(::registerCompletedHandler)
    }

    protected open fun registerCompletedHandler(handle: WinRTDelegateHandle) {
        handle.createReference().use(::setCompletedHandler)
    }
}

@WinRTProjectionInputAdapter(
    abiName = "Windows.Foundation.IAsyncOperation",
    owner = "io.github.composefluent.winrt.runtime.WinRTAsyncProjectionInterop",
    function = "toAbi",
)
open class WinRTAsyncOperationReference<T> internal constructor(
    comPtr: ComPtr,
    private val completedHandlerInterfaceId: Guid,
    private val resultReader: (WinRTAsyncOperationReference<T>) -> T,
) : WinRTAsyncInfoReference(comPtr) {
    constructor(
        pointer: RawAddress,
        interfaceId: Guid,
        completedHandlerInterfaceId: Guid,
        resultReader: (WinRTAsyncOperationReference<T>) -> T,
    ) : this(
        comPtr = ComPtr.create(pointer.asRawComPtr(), interfaceId),
        completedHandlerInterfaceId = completedHandlerInterfaceId,
        resultReader = resultReader,
    )

    open fun setCompletedHandler(handler: ComObjectReference) {
        comPtr.setAsyncHandler(WinRTAsyncOperationVftblSlots.PutCompleted, handler)
    }

    open fun getCompletedHandler(): ComObjectReference? =
        getAsyncHandler(WinRTAsyncOperationVftblSlots.GetCompleted, completedHandlerInterfaceId)

    open fun getResults(): T = resultReader(this)

    open fun whenCompleted(callback: (WinRTAsyncOperationReference<T>, WinRTAsyncStatus) -> Unit): WinRTDelegateHandle {
        val handle = AsyncCompletedHandlers.create(this, AsyncCompletedHandlers.forInterface(completedHandlerInterfaceId), callback)
        return handle.registerOrClose(::registerCompletedHandler)
    }

    protected open fun registerCompletedHandler(handle: WinRTDelegateHandle) {
        handle.createReference().use(::setCompletedHandler)
    }

    companion object {
        fun interfaceId(resultSignature: WinRTTypeSignature): Guid =
            ParameterizedInterfaceId.createFromParameterizedInterface(
                WinRTAsyncInterfaceIds.IAsyncOperationGeneric,
                resultSignature,
            )

        fun completedHandlerInterfaceId(resultSignature: WinRTTypeSignature): Guid =
            ParameterizedInterfaceId.createFromParameterizedInterface(
                WinRTAsyncInterfaceIds.AsyncOperationCompletedHandlerGeneric,
                resultSignature,
            )
    }
}

@WinRTProjectionInputAdapter(
    abiName = "Windows.Foundation.IAsyncActionWithProgress",
    owner = "io.github.composefluent.winrt.runtime.WinRTAsyncProjectionInterop",
    function = "toAbi",
)
open class WinRTAsyncActionWithProgressReference<TProgress> internal constructor(
    comPtr: ComPtr,
    private val progressHandlerInterfaceId: Guid,
    private val completedHandlerInterfaceId: Guid,
) : WinRTAsyncInfoReference(comPtr) {
    constructor(
        pointer: RawAddress,
        interfaceId: Guid,
        progressHandlerInterfaceId: Guid,
        completedHandlerInterfaceId: Guid,
    ) : this(
        comPtr = ComPtr.create(pointer.asRawComPtr(), interfaceId),
        progressHandlerInterfaceId = progressHandlerInterfaceId,
        completedHandlerInterfaceId = completedHandlerInterfaceId,
    )

    open fun setProgressHandler(handler: ComObjectReference) {
        comPtr.setAsyncHandler(WinRTAsyncActionWithProgressVftblSlots.PutProgress, handler)
    }

    open fun getProgressHandler(): ComObjectReference? =
        getAsyncHandler(WinRTAsyncActionWithProgressVftblSlots.GetProgress, progressHandlerInterfaceId)

    open fun setCompletedHandler(handler: ComObjectReference) {
        comPtr.setAsyncHandler(WinRTAsyncActionWithProgressVftblSlots.PutCompleted, handler)
    }

    open fun getCompletedHandler(): ComObjectReference? =
        getAsyncHandler(WinRTAsyncActionWithProgressVftblSlots.GetCompleted, completedHandlerInterfaceId)

    open fun getResults() {
        comPtr.getAsyncActionResults(WinRTAsyncActionWithProgressVftblSlots.GetResults)
    }

    open fun whenCompleted(callback: (WinRTAsyncActionWithProgressReference<TProgress>, WinRTAsyncStatus) -> Unit): WinRTDelegateHandle {
        val handle = AsyncCompletedHandlers.create(this, AsyncCompletedHandlers.forInterface(completedHandlerInterfaceId), callback)
        return handle.registerOrClose { registeredHandle ->
            registeredHandle.createReference().use(::setCompletedHandler)
        }
    }

    companion object {
        fun interfaceId(progressSignature: WinRTTypeSignature): Guid =
            ParameterizedInterfaceId.createFromParameterizedInterface(
                WinRTAsyncInterfaceIds.IAsyncActionWithProgressGeneric,
                progressSignature,
            )

        fun progressHandlerInterfaceId(progressSignature: WinRTTypeSignature): Guid =
            ParameterizedInterfaceId.createFromParameterizedInterface(
                WinRTAsyncInterfaceIds.AsyncActionProgressHandlerGeneric,
                progressSignature,
            )

        fun completedHandlerInterfaceId(progressSignature: WinRTTypeSignature): Guid =
            ParameterizedInterfaceId.createFromParameterizedInterface(
                WinRTAsyncInterfaceIds.AsyncActionWithProgressCompletedHandlerGeneric,
                progressSignature,
            )
    }
}

@InternalWinRTApi
object WinRTAsyncProjectionInterop {
    // The generated output codec transfers one ABI reference, including on failure.
    // Like C++/WinRT's take_ownership_from_abi, keep an agile result in its primary owner.
    private inline fun <T> fromOwnedAbi(pointer: RawAddress, interfaceId: Guid, construct: (ComPtr) -> T): T {
        val owner = createProjectedResultOwner(pointer.asRawComPtr(), interfaceId, WinRTObjectReferenceMarshalingType.Unknown)
        return ComWrappersSupport.withProjectionFailureCleanup(owner) { construct(owner) }
    }

    // A callback lends its pointer only until it returns. Resolve the closed shape before
    // retaining it, then let the same owner as an ABI result take care of failure cleanup.
    private inline fun <T> fromBorrowedAbi(pointer: RawAddress, adopt: (RawAddress) -> T): T? =
        if (PlatformAbi.isNull(pointer)) null else adopt(retainBorrowedComPointer(pointer.asRawComPtr()).asRawAddress())

    fun fromBorrowedAction(pointer: RawAddress): WinRTAsyncActionReference? =
        fromBorrowedAbi(pointer, ::fromOwnedAction)

    fun <T> fromBorrowedOperation(
        pointer: RawAddress,
        interfaceId: Guid,
        completedHandlerInterfaceId: Guid,
        resultReader: (WinRTAsyncOperationReference<T>) -> T,
    ): WinRTAsyncOperationReference<T>? = fromBorrowedAbi(pointer) {
        fromOwnedOperation(it, interfaceId, completedHandlerInterfaceId, resultReader)
    }

    fun <TProgress> fromBorrowedActionWithProgress(
        pointer: RawAddress,
        interfaceId: Guid,
        progressHandlerInterfaceId: Guid,
        completedHandlerInterfaceId: Guid,
    ): WinRTAsyncActionWithProgressReference<TProgress>? = fromBorrowedAbi(pointer) {
        fromOwnedActionWithProgress(it, interfaceId, progressHandlerInterfaceId, completedHandlerInterfaceId)
    }

    fun <T, TProgress> fromBorrowedOperationWithProgress(
        pointer: RawAddress,
        interfaceId: Guid,
        progressHandlerInterfaceId: Guid,
        completedHandlerInterfaceId: Guid,
        resultReader: (WinRTAsyncOperationWithProgressReference<T, TProgress>) -> T,
    ): WinRTAsyncOperationWithProgressReference<T, TProgress>? = fromBorrowedAbi(pointer) {
        fromOwnedOperationWithProgress(it, interfaceId, progressHandlerInterfaceId, completedHandlerInterfaceId, resultReader)
    }

    fun fromOwnedAction(pointer: RawAddress): WinRTAsyncActionReference =
        fromOwnedAbi(pointer, WinRTAsyncInterfaceIds.IAsyncAction, ::WinRTAsyncActionReference)

    fun <T> fromOwnedOperation(
        pointer: RawAddress,
        interfaceId: Guid,
        completedHandlerInterfaceId: Guid,
        resultReader: (WinRTAsyncOperationReference<T>) -> T,
    ): WinRTAsyncOperationReference<T> = fromOwnedAbi(pointer, interfaceId) { owner ->
        WinRTAsyncOperationReference(owner, completedHandlerInterfaceId, resultReader)
    }

    fun <TProgress> fromOwnedActionWithProgress(
        pointer: RawAddress,
        interfaceId: Guid,
        progressHandlerInterfaceId: Guid,
        completedHandlerInterfaceId: Guid,
    ): WinRTAsyncActionWithProgressReference<TProgress> = fromOwnedAbi(pointer, interfaceId) { owner ->
        WinRTAsyncActionWithProgressReference(owner, progressHandlerInterfaceId, completedHandlerInterfaceId)
    }

    fun <T, TProgress> fromOwnedOperationWithProgress(
        pointer: RawAddress,
        interfaceId: Guid,
        progressHandlerInterfaceId: Guid,
        completedHandlerInterfaceId: Guid,
        resultReader: (WinRTAsyncOperationWithProgressReference<T, TProgress>) -> T,
    ): WinRTAsyncOperationWithProgressReference<T, TProgress> = fromOwnedAbi(pointer, interfaceId) { owner ->
        WinRTAsyncOperationWithProgressReference(owner, progressHandlerInterfaceId, completedHandlerInterfaceId, resultReader)
    }

    fun toAbi(value: WinRTAsyncReferenceBase?): RawAddress =
        value?.let { reference -> reference.pointer.asRawAddress() } ?: PlatformAbi.nullPointer

    fun <T> operation(
        pointer: RawAddress,
        resultSignature: WinRTTypeSignature,
        resultOut: (NativeScope) -> RawAddress,
        resultReader: (RawAddress) -> T,
    ): WinRTAsyncOperationReference<T> =
        operation(
            pointer = pointer,
            interfaceId = WinRTAsyncOperationReference.interfaceId(resultSignature),
            completedHandlerInterfaceId = WinRTAsyncOperationReference.completedHandlerInterfaceId(resultSignature),
            resultOut = resultOut,
            resultReader = resultReader,
        )

    fun <T> operation(
        pointer: RawAddress,
        interfaceId: Guid,
        completedHandlerInterfaceId: Guid,
        resultOut: (NativeScope) -> RawAddress,
        resultReader: (RawAddress) -> T,
    ): WinRTAsyncOperationReference<T> =
        WinRTAsyncOperationReference(
            pointer = pointer,
            interfaceId = interfaceId,
            completedHandlerInterfaceId = completedHandlerInterfaceId,
            resultReader = { operation ->
                PlatformAbi.confinedScope().use { scope ->
                    val operationResultOut = resultOut(scope)
                    val operationHr = operation.comPtr.withCallPointer { leasedPointer -> ComVtableInvoker.invokeArgs(
                        leasedPointer,
                        WinRTAsyncOperationVftblSlots.GetResults,
                        operationResultOut,
                    ) }
                    WinRTPlatformApi.checkSucceededRaw(operationHr)
                    resultReader(operationResultOut)
                }
            },
        )

    fun <T, TProgress> operationWithProgress(
        pointer: RawAddress,
        resultSignature: WinRTTypeSignature,
        progressSignature: WinRTTypeSignature,
        resultOut: (NativeScope) -> RawAddress,
        resultReader: (RawAddress) -> T,
    ): WinRTAsyncOperationWithProgressReference<T, TProgress> =
        operationWithProgress(
            pointer = pointer,
            interfaceId = WinRTAsyncOperationWithProgressReference.interfaceId(resultSignature, progressSignature),
            progressHandlerInterfaceId = WinRTAsyncOperationWithProgressReference.progressHandlerInterfaceId(resultSignature, progressSignature),
            completedHandlerInterfaceId = WinRTAsyncOperationWithProgressReference.completedHandlerInterfaceId(resultSignature, progressSignature),
            resultOut = resultOut,
            resultReader = resultReader,
        )

    fun <T, TProgress> operationWithProgress(
        pointer: RawAddress,
        interfaceId: Guid,
        progressHandlerInterfaceId: Guid,
        completedHandlerInterfaceId: Guid,
        resultOut: (NativeScope) -> RawAddress,
        resultReader: (RawAddress) -> T,
    ): WinRTAsyncOperationWithProgressReference<T, TProgress> =
        WinRTAsyncOperationWithProgressReference(
            pointer = pointer,
            interfaceId = interfaceId,
            progressHandlerInterfaceId = progressHandlerInterfaceId,
            completedHandlerInterfaceId = completedHandlerInterfaceId,
            resultReader = { operation ->
                PlatformAbi.confinedScope().use { scope ->
                    val operationResultOut = resultOut(scope)
                    val operationHr = operation.comPtr.withCallPointer { leasedPointer -> ComVtableInvoker.invokeArgs(
                        leasedPointer,
                        WinRTAsyncOperationWithProgressVftblSlots.GetResults,
                        operationResultOut,
                    ) }
                    WinRTPlatformApi.checkSucceededRaw(operationHr)
                    resultReader(operationResultOut)
                }
            },
        )

    fun <TProgress> actionWithProgress(
        pointer: RawAddress,
        progressSignature: WinRTTypeSignature,
    ): WinRTAsyncActionWithProgressReference<TProgress> =
        actionWithProgress(
            pointer = pointer,
            interfaceId = WinRTAsyncActionWithProgressReference.interfaceId(progressSignature),
            progressHandlerInterfaceId = WinRTAsyncActionWithProgressReference.progressHandlerInterfaceId(progressSignature),
            completedHandlerInterfaceId = WinRTAsyncActionWithProgressReference.completedHandlerInterfaceId(progressSignature),
        )

    fun <TProgress> actionWithProgress(
        pointer: RawAddress,
        interfaceId: Guid,
        progressHandlerInterfaceId: Guid,
        completedHandlerInterfaceId: Guid,
    ): WinRTAsyncActionWithProgressReference<TProgress> =
        WinRTAsyncActionWithProgressReference(
            pointer = pointer,
            interfaceId = interfaceId,
            progressHandlerInterfaceId = progressHandlerInterfaceId,
            completedHandlerInterfaceId = completedHandlerInterfaceId,
        )
}

// All four WinRT Completed delegate families take a borrowed sender and an
// Int32 status. The projected callback receives its original operation.
private object AsyncCompletedHandlers {
    private val kinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32)
    val action = descriptor(WinRTAsyncInterfaceIds.AsyncActionCompletedHandler)
    private val closedTypes = ConcurrentCacheMap<Guid, WinRTDelegateDescriptor>()
    private val buildDescriptor = ::descriptor
    private val entryPoint = winRTProjectionInboundEntryPoint(::invokeAsyncCompleted)

    private fun descriptor(iid: Guid) = WinRTDelegateDescriptor(iid, kinds)

    fun direct(iid: Guid, id: Long): WinRTDelegateHandle {
        val target = object : AsyncCompletedCallback() {
            override fun complete(status: WinRTAsyncStatus) = dispatchAsyncHandler(id, status.abiValue)
        }
        val descriptor = forInterface(iid)
        return WinRTDelegateHandle(
            descriptor = descriptor, callback = target, managedTarget = target,
            definitionTemplate = WinRTDelegateCcwTemplates.static(descriptor, entryPoint),
        )
    }

    fun forInterface(iid: Guid): WinRTDelegateDescriptor = closedTypes.computeIfAbsent(iid, buildDescriptor)

    fun <T : WinRTAsyncInfoReference> create(
        operation: T,
        descriptor: WinRTDelegateDescriptor,
        callback: (T, WinRTAsyncStatus) -> Unit,
    ): WinRTDelegateHandle {
        val target = if (callback is WinRTAsyncAwaitState<*, *>) callback.completion else UserCompletion(operation, callback)
        return WinRTDelegateHandle(
            descriptor = descriptor,
            callback = target,
            managedTarget = target,
            definitionTemplate = WinRTDelegateCcwTemplates.static(descriptor, entryPoint),
        )
    }
}

internal fun putManagedAsyncHandler(raw: RawComPtr, iid: Guid, id: Long) {
    AsyncCompletedHandlers.direct(iid, id).use { handle ->
        val pointer = handle.tryAcquireMarshalingReference()
        check(!PlatformAbi.isNull(pointer))
        try {
            WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(raw, 6, pointer.asRawComPtr()))
        } finally {
            WinRTPlatformApi.releaseRaw(pointer)
        }
    }
}

private abstract class AsyncCompletedCallback : (List<Any?>) -> Unit {
    abstract fun complete(status: WinRTAsyncStatus)
    override fun invoke(arguments: List<Any?>) = complete(WinRTAsyncStatus.fromAbi(arguments[1] as Int))
}

private class UserCompletion<T : WinRTAsyncInfoReference>(
    private val operation: T,
    private val callback: (T, WinRTAsyncStatus) -> Unit,
) : AsyncCompletedCallback() {
    override fun complete(status: WinRTAsyncStatus) = callback(operation, status)
}

private class AwaitCompletion(@Volatile var pending: WinRTAsyncAwaitState<*, *>?) : AsyncCompletedCallback() {
    override fun complete(status: WinRTAsyncStatus) {
        pending?.observe(status)
    }
}

@Suppress("UNUSED_PARAMETER")
@WinRTProjectionInboundCallSite(returnAbiType = "kotlin.Unit")
private fun invokeAsyncCompleted(
    target: AsyncCompletedCallback,
    @WinRTProjectionParameter sender: RawAddress,
    @WinRTProjectionParameter status: Int,
) {
    target.complete(WinRTAsyncStatus.fromAbi(status))
    TODO("Lowered while compiling the WinRT inbound CallSite")
}

private inline fun WinRTDelegateHandle.registerOrClose(
    register: (WinRTDelegateHandle) -> Unit,
): WinRTDelegateHandle =
    try {
        register(this)
        this
    } catch (error: Throwable) {
        close()
        throw error
    }

// Deliberately non-inline. All four families share this single suspension point. The
// adapters are unbound and the state itself is the callback passed to whenCompleted.
private suspend fun <R : WinRTAsyncInfoReference, T> R.awaitPending(
    initialStatus: WinRTAsyncStatus,
    kind: String,
    getResults: (R) -> T,
    register: (R, (R, WinRTAsyncStatus) -> Unit) -> WinRTDelegateHandle,
): T = suspendCancellableCoroutine { continuation ->
    WinRTAsyncAwaitState(continuation, this, kind, getResults).start(initialStatus, register)
}

private class WinRTAsyncAwaitState<R : WinRTAsyncInfoReference, T>(
    private val continuation: CancellableContinuation<T>,
    private val operation: R,
    private val kind: String,
    private val getResults: (R) -> T,
) : (R, WinRTAsyncStatus) -> Unit {
    private object Finished
    private val registration = atomic<Any?>(null)
    // A COM client can keep its own Completed reference after registration closes.
    // Publish the target before registration so cancellation can always detach it.
    val completion = AwaitCompletion(this)

    // The poll and callback may race, even inside GetResults. Cancellation can still
    // cancel the operation and retire the handler while a terminal read is in flight.
    private val readingTerminalStatus = atomic(false)

    private val isTerminal: Boolean
        get() = readingTerminalStatus.value || registration.value === Finished || continuation.isCompleted

    fun start(
        initialStatus: WinRTAsyncStatus,
        register: (R, (R, WinRTAsyncStatus) -> Unit) -> WinRTDelegateHandle,
    ) {
        continuation.invokeOnCancellation {
            complete { runCatching { operation.cancel() } }
        }
        observe(initialStatus)
        if (isTerminal) return

        // A setter can complete or cancel synchronously before returning the handle.
        val handle = try {
            register(operation, this)
        } catch (failure: Throwable) {
            return failSetup(failure)
        }
        if (!registration.compareAndSet(null, handle)) return handle.close()
        if (isTerminal) return
        val latest = try {
            operation.status()
        } catch (failure: Throwable) {
            return failSetup(failure)
        }
        observe(latest)
    }

    override fun invoke(sender: R, status: WinRTAsyncStatus) = observe(status)

    private fun claimTerminalRead(): Boolean =
        readingTerminalStatus.compareAndSet(false, true) && registration.value !== Finished && !continuation.isCompleted

    // A failed poll must retire the published handle. A callback that already claimed
    // the result is responsible for completing the continuation and closing it instead.
    private fun failSetup(failure: Throwable) {
        if (claimTerminalRead()) deliver(Result.failure(failure))
    }

    fun observe(status: WinRTAsyncStatus) {
        if (status == WinRTAsyncStatus.Started || !claimTerminalRead()) return
        val result = runCatching {
            when (status) {
                WinRTAsyncStatus.Completed -> getResults(operation)
                WinRTAsyncStatus.Canceled -> throw winRTAsyncCancellationException(kind)
                WinRTAsyncStatus.Error -> throw winRTAsyncErrorException(operation.errorCode(), kind)
                WinRTAsyncStatus.Started -> error("A started operation has no result")
            }
        }
        deliver(result)
    }

    private fun deliver(result: Result<T>) = complete { continuation.resumeWith(result) }

    private inline fun complete(block: () -> Unit) {
        val previous = registration.getAndSet(Finished)
        if (previous === Finished) return
        completion.pending = null
        try {
            block()
        } finally {
            (previous as WinRTDelegateHandle?)?.close()
        }
    }
}

internal fun winRTAsyncCancellationException(kind: String): CancellationException =
    CancellationException("WinRT async $kind was canceled.")

internal fun winRTAsyncErrorException(
    hResult: HResult,
    kind: String,
): Throwable =
    if (hResult == KnownHResults.ERROR_CANCELLED) {
        winRTAsyncCancellationException(kind)
    } else {
        ExceptionHelpers.exceptionFor(hResult, "WinRT async $kind")
    }

@WinRTProjectionInputAdapter(
    abiName = "Windows.Foundation.IAsyncOperationWithProgress",
    owner = "io.github.composefluent.winrt.runtime.WinRTAsyncProjectionInterop",
    function = "toAbi",
)
open class WinRTAsyncOperationWithProgressReference<T, TProgress> internal constructor(
    comPtr: ComPtr,
    private val progressHandlerInterfaceId: Guid,
    private val completedHandlerInterfaceId: Guid,
    private val resultReader: (WinRTAsyncOperationWithProgressReference<T, TProgress>) -> T,
) : WinRTAsyncInfoReference(comPtr) {
    constructor(
        pointer: RawAddress,
        interfaceId: Guid,
        progressHandlerInterfaceId: Guid,
        completedHandlerInterfaceId: Guid,
        resultReader: (WinRTAsyncOperationWithProgressReference<T, TProgress>) -> T,
    ) : this(
        comPtr = ComPtr.create(pointer.asRawComPtr(), interfaceId),
        progressHandlerInterfaceId = progressHandlerInterfaceId,
        completedHandlerInterfaceId = completedHandlerInterfaceId,
        resultReader = resultReader,
    )

    open fun setProgressHandler(handler: ComObjectReference) {
        comPtr.setAsyncHandler(WinRTAsyncOperationWithProgressVftblSlots.PutProgress, handler)
    }

    open fun getProgressHandler(): ComObjectReference? =
        getAsyncHandler(WinRTAsyncOperationWithProgressVftblSlots.GetProgress, progressHandlerInterfaceId)

    open fun setCompletedHandler(handler: ComObjectReference) {
        comPtr.setAsyncHandler(WinRTAsyncOperationWithProgressVftblSlots.PutCompleted, handler)
    }

    open fun getCompletedHandler(): ComObjectReference? =
        getAsyncHandler(WinRTAsyncOperationWithProgressVftblSlots.GetCompleted, completedHandlerInterfaceId)

    open fun getResults(): T = resultReader(this)

    open fun whenCompleted(callback: (WinRTAsyncOperationWithProgressReference<T, TProgress>, WinRTAsyncStatus) -> Unit): WinRTDelegateHandle {
        val handle = AsyncCompletedHandlers.create(this, AsyncCompletedHandlers.forInterface(completedHandlerInterfaceId), callback)
        return handle.registerOrClose { registeredHandle ->
            registeredHandle.createReference().use(::setCompletedHandler)
        }
    }

    companion object {
        fun interfaceId(
            resultSignature: WinRTTypeSignature,
            progressSignature: WinRTTypeSignature,
        ): Guid =
            ParameterizedInterfaceId.createFromParameterizedInterface(
                WinRTAsyncInterfaceIds.IAsyncOperationWithProgressGeneric,
                resultSignature,
                progressSignature,
            )

        fun progressHandlerInterfaceId(
            resultSignature: WinRTTypeSignature,
            progressSignature: WinRTTypeSignature,
        ): Guid =
            ParameterizedInterfaceId.createFromParameterizedInterface(
                WinRTAsyncInterfaceIds.AsyncOperationProgressHandlerGeneric,
                resultSignature,
                progressSignature,
            )

        fun completedHandlerInterfaceId(
            resultSignature: WinRTTypeSignature,
            progressSignature: WinRTTypeSignature,
        ): Guid =
            ParameterizedInterfaceId.createFromParameterizedInterface(
                WinRTAsyncInterfaceIds.AsyncOperationWithProgressCompletedHandlerGeneric,
                resultSignature,
                progressSignature,
            )
    }
}

private fun WinRTAsyncInfoReference.initialAwaitStatus(job: Job?): WinRTAsyncStatus {
    if (job?.isActive == false) {
        runCatching { cancel() }
        job.ensureActive()
    }
    return status()
}

internal inline fun <T> consumeCompletedAsync(checkCancellation: () -> Unit, getResults: () -> T): T {
    val result = try {
        getResults()
    } catch (error: Throwable) {
        checkCancellation()
        throw error
    }
    checkCancellation()
    return result
}

@WinRTImmediateActionAwait
suspend fun WinRTAsyncActionReference.await() {
    val job = currentCoroutineContext()[Job]
    return awaitActionStatus(job, initialAwaitStatus(job))
}

// Keep only the status branch inline, so synchronous callers never enter a
// suspend tail call. The pending path owns all registration and resumption.
internal suspend inline fun WinRTAsyncActionReference.awaitActionStatus(job: Job?, initialStatus: WinRTAsyncStatus) {
    if (initialStatus == WinRTAsyncStatus.Completed) {
        return consumeCompletedAsync({ job?.ensureActive() }) { getResults() }
    }
    return awaitPending(initialStatus, "action", { it.getResults() }) { action, callback -> action.whenCompleted(callback) }
}

@WinRTAbiContract("awaitProgressAction")
suspend fun <TProgress> WinRTAsyncActionWithProgressReference<TProgress>.await() {
    val job = currentCoroutineContext()[Job]
    val initialStatus = initialAwaitStatus(job)
    if (initialStatus == WinRTAsyncStatus.Completed) {
        return consumeCompletedAsync({ job?.ensureActive() }) { getResults() }
    }
    return awaitPending(initialStatus, "action", { it.getResults() }) { action, callback -> action.whenCompleted(callback) }
}

@WinRTImmediateOperationAwait
suspend fun <T> WinRTAsyncOperationReference<T>.await(): T {
    val job = currentCoroutineContext()[Job]
    return awaitOperationStatus(job, initialAwaitStatus(job))
}

internal suspend inline fun <T> WinRTAsyncOperationReference<T>.awaitOperationStatus(
    job: Job?,
    initialStatus: WinRTAsyncStatus,
): T {
    if (initialStatus == WinRTAsyncStatus.Completed) {
        return consumeCompletedAsync({ job?.ensureActive() }) { getResults() }
    }
    return awaitPending(initialStatus, "operation", { it.getResults() }) { operation, callback -> operation.whenCompleted(callback) }
}

@WinRTAbiContract("awaitProgressOperation")
suspend fun <T, TProgress> WinRTAsyncOperationWithProgressReference<T, TProgress>.await(): T {
    val job = currentCoroutineContext()[Job]
    val initialStatus = initialAwaitStatus(job)
    if (initialStatus == WinRTAsyncStatus.Completed) {
        return consumeCompletedAsync({ job?.ensureActive() }) { getResults() }
    }
    return awaitPending(initialStatus, "operation", { it.getResults() }) { operation, callback -> operation.whenCompleted(callback) }
}

fun WinRTAsyncActionReference.ensureCompleted(status: WinRTAsyncStatus = this.status()) {
    when (status) {
        WinRTAsyncStatus.Started -> throw IllegalStateException("Async action is still running.")
        WinRTAsyncStatus.Completed -> getResults()
        WinRTAsyncStatus.Canceled -> throw winRTAsyncCancellationException("action")
        WinRTAsyncStatus.Error -> throw winRTAsyncErrorException(errorCode(), "action")
    }
}

fun <T> WinRTAsyncOperationReference<T>.completeOperation(status: WinRTAsyncStatus = this.status()): T =
    when (status) {
        WinRTAsyncStatus.Started -> throw IllegalStateException("Async operation is still running.")
        WinRTAsyncStatus.Completed -> getResults()
        WinRTAsyncStatus.Canceled ->
            throw winRTAsyncCancellationException("operation")
        WinRTAsyncStatus.Error -> throw winRTAsyncErrorException(errorCode(), "operation")
    }
