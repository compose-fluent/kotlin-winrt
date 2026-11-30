package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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
        return getOrCreateAsyncInfoComPtr().value.withCallPointer(block)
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
            try {
                releaseAsyncInfoReference()
            } finally {
                super.close()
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
        comPtr.getAsyncHandler(WinRTAsyncActionVftblSlots.GetCompleted, WinRTAsyncInterfaceIds.AsyncActionCompletedHandler)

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

    internal open fun completeAsyncAction(
        currentStatus: WinRTAsyncStatus,
        onCompleted: () -> Unit,
        onCancelled: () -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        when (currentStatus) {
            WinRTAsyncStatus.Started -> Unit
            WinRTAsyncStatus.Completed -> {
                try {
                    getResults()
                    onCompleted()
                } catch (error: Throwable) {
                    onError(error)
                }
            }
            WinRTAsyncStatus.Canceled ->
                onCancelled()
            WinRTAsyncStatus.Error ->
                onError(winRTAsyncErrorException(errorCode(), "action"))
        }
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
        comPtr.getAsyncHandler(WinRTAsyncOperationVftblSlots.GetCompleted, completedHandlerInterfaceId)

    open fun getResults(): T = resultReader(this)

    open fun whenCompleted(callback: (WinRTAsyncOperationReference<T>, WinRTAsyncStatus) -> Unit): WinRTDelegateHandle {
        val handle = AsyncCompletedHandlers.create(this, AsyncCompletedHandlers.forInterface(completedHandlerInterfaceId), callback)
        return handle.registerOrClose(::registerCompletedHandler)
    }

    protected open fun registerCompletedHandler(handle: WinRTDelegateHandle) {
        handle.createReference().use(::setCompletedHandler)
    }

    internal open fun completeAsyncOperation(
        currentStatus: WinRTAsyncStatus,
        onCompleted: (T) -> Unit,
        onCancelled: () -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        when (currentStatus) {
            WinRTAsyncStatus.Started -> Unit
            WinRTAsyncStatus.Completed ->
                try {
                    onCompleted(getResults())
                } catch (error: Throwable) {
                    onError(error)
                }
            WinRTAsyncStatus.Canceled ->
                onCancelled()
            WinRTAsyncStatus.Error ->
                onError(winRTAsyncErrorException(errorCode(), "operation"))
        }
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
        comPtr.getAsyncHandler(WinRTAsyncActionWithProgressVftblSlots.GetProgress, progressHandlerInterfaceId)

    open fun setCompletedHandler(handler: ComObjectReference) {
        comPtr.setAsyncHandler(WinRTAsyncActionWithProgressVftblSlots.PutCompleted, handler)
    }

    open fun getCompletedHandler(): ComObjectReference? =
        comPtr.getAsyncHandler(WinRTAsyncActionWithProgressVftblSlots.GetCompleted, completedHandlerInterfaceId)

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

object WinRTAsyncProjectionInterop {
    // The generated output codec transfers one ABI reference, including on failure.
    // Like C++/WinRT's take_ownership_from_abi, keep an agile result in its primary owner.
    private inline fun <T> fromOwnedAbi(pointer: RawAddress, interfaceId: Guid, construct: (ComPtr) -> T): T {
        val owner = createProjectedResultOwner(pointer.asRawComPtr(), interfaceId, WinRTObjectReferenceMarshalingType.Unknown)
        return ComWrappersSupport.withProjectionFailureCleanup(owner) { construct(owner) }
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

    fun forInterface(iid: Guid): WinRTDelegateDescriptor = closedTypes.computeIfAbsent(iid, buildDescriptor)

    fun <T : WinRTAsyncInfoReference> create(
        operation: T,
        descriptor: WinRTDelegateDescriptor,
        callback: (T, WinRTAsyncStatus) -> Unit,
    ): WinRTDelegateHandle {
        val target = AsyncCompletedCallback(operation, callback)
        return WinRTDelegateHandle(
            descriptor = descriptor,
            callback = target,
            managedTarget = target,
            definitionTemplate = WinRTDelegateCcwTemplates.static(descriptor, entryPoint),
        )
    }
}

private class AsyncCompletedCallback<T : WinRTAsyncInfoReference>(
    private val operation: T,
    private val callback: (T, WinRTAsyncStatus) -> Unit,
) : (List<Any?>) -> Unit {
    fun complete(status: Int) = callback(operation, WinRTAsyncStatus.fromAbi(status))

    override fun invoke(arguments: List<Any?>) = complete(arguments[1] as Int)
}

@Suppress("UNUSED_PARAMETER")
@WinRTProjectionInboundCallSite(returnAbiType = "kotlin.Unit")
private fun invokeAsyncCompleted(
    target: AsyncCompletedCallback<*>,
    @WinRTProjectionParameter sender: RawAddress,
    @WinRTProjectionParameter status: Int,
) {
    target.complete(status)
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

private class WinRTAsyncAwaitState<T>(
    private val continuation: CancellableContinuation<T>,
    private val operation: WinRTAsyncInfoReference,
) {
    // The native Completed setter may invoke the callback before it returns
    // the handle. Completing either claims that handle or leaves it for
    // attachCompletedHandle to close when registration returns.
    private object Finished
    private val registration = atomic<Any?>(null)

    val isTerminal: Boolean
        get() = registration.value === Finished || continuation.isCompleted

    fun installCancellation() {
        continuation.invokeOnCancellation {
            complete { runCatching { operation.cancel() } }
        }
    }

    fun attachCompletedHandle(handle: WinRTDelegateHandle) {
        if (!registration.compareAndSet(null, handle)) handle.close()
    }

    fun resume(value: T): Boolean =
        complete {
            continuation.resume(value)
        }

    fun resumeWithException(error: Throwable): Boolean =
        complete {
            continuation.resumeWithException(error)
        }

    private inline fun complete(block: () -> Unit): Boolean {
        val previous = registration.getAndSet(Finished)
        if (previous === Finished) return false
        try {
            block()
        } finally {
            (previous as WinRTDelegateHandle?)?.close()
        }
        return true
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
        comPtr.getAsyncHandler(WinRTAsyncOperationWithProgressVftblSlots.GetProgress, progressHandlerInterfaceId)

    open fun setCompletedHandler(handler: ComObjectReference) {
        comPtr.setAsyncHandler(WinRTAsyncOperationWithProgressVftblSlots.PutCompleted, handler)
    }

    open fun getCompletedHandler(): ComObjectReference? =
        comPtr.getAsyncHandler(WinRTAsyncOperationWithProgressVftblSlots.GetCompleted, completedHandlerInterfaceId)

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

suspend fun WinRTAsyncActionReference.await() {
    val awaitContext = currentCoroutineContext()
    if (!awaitContext.isActive) {
        runCatching { cancel() }
        awaitContext.ensureActive()
    }
    val initialStatus = status()
    if (initialStatus == WinRTAsyncStatus.Completed) {
        try {
            getResults()
        } catch (error: Throwable) {
            awaitContext.ensureActive()
            throw error
        }
        awaitContext.ensureActive()
        return
    }
    suspendCancellableCoroutine { continuation ->
        val awaitState = WinRTAsyncAwaitState(continuation, this)
        awaitState.installCancellation()
        fun complete(status: WinRTAsyncStatus) {
            completeAsyncAction(
                currentStatus = status,
                onCompleted = { awaitState.resume(Unit) },
                onCancelled = {
                    awaitState.resumeWithException(
                        winRTAsyncCancellationException("action"),
                    )
                },
                onError = awaitState::resumeWithException,
            )
        }

        complete(initialStatus)
        if (awaitState.isTerminal) {
            return@suspendCancellableCoroutine
        }

        val handle = whenCompleted { _, completedStatus ->
            complete(completedStatus)
        }
        awaitState.attachCompletedHandle(handle)
        if (!awaitState.isTerminal) {
            complete(status())
        }
    }
}

suspend fun <TProgress> WinRTAsyncActionWithProgressReference<TProgress>.await() {
    val awaitContext = currentCoroutineContext()
    if (!awaitContext.isActive) {
        runCatching { cancel() }
        awaitContext.ensureActive()
    }
    val initialStatus = status()
    if (initialStatus == WinRTAsyncStatus.Completed) {
        try {
            getResults()
        } catch (error: Throwable) {
            awaitContext.ensureActive()
            throw error
        }
        awaitContext.ensureActive()
        return
    }
    suspendCancellableCoroutine { continuation ->
        val awaitState = WinRTAsyncAwaitState(continuation, this)
        awaitState.installCancellation()
        fun complete(status: WinRTAsyncStatus) {
            when (status) {
                WinRTAsyncStatus.Started -> Unit
                WinRTAsyncStatus.Completed -> {
                    try {
                        getResults()
                        awaitState.resume(Unit)
                    } catch (error: Throwable) {
                        awaitState.resumeWithException(error)
                    }
                }
                WinRTAsyncStatus.Canceled ->
                    awaitState.resumeWithException(
                        winRTAsyncCancellationException("action"),
                    )
                WinRTAsyncStatus.Error ->
                    awaitState.resumeWithException(winRTAsyncErrorException(errorCode(), "action"))
            }
        }

        complete(initialStatus)
        if (awaitState.isTerminal) {
            return@suspendCancellableCoroutine
        }
        val handle = whenCompleted { _, completedStatus -> complete(completedStatus) }
        awaitState.attachCompletedHandle(handle)
        if (!awaitState.isTerminal) {
            complete(status())
        }
    }
}

suspend fun <T> WinRTAsyncOperationReference<T>.await(): T {
    val awaitContext = currentCoroutineContext()
    if (!awaitContext.isActive) {
        runCatching { cancel() }
        awaitContext.ensureActive()
    }
    val initialStatus = status()
    if (initialStatus == WinRTAsyncStatus.Completed) {
        val result = try {
            getResults()
        } catch (error: Throwable) {
            awaitContext.ensureActive()
            throw error
        }
        awaitContext.ensureActive()
        return result
    }
    return suspendCancellableCoroutine { continuation ->
        val awaitState = WinRTAsyncAwaitState(continuation, this)
        awaitState.installCancellation()
        fun complete(status: WinRTAsyncStatus) {
            completeAsyncOperation(
                currentStatus = status,
                onCompleted = awaitState::resume,
                onCancelled = {
                    awaitState.resumeWithException(
                        winRTAsyncCancellationException("operation"),
                    )
                },
                onError = awaitState::resumeWithException,
            )
        }

        complete(initialStatus)
        if (awaitState.isTerminal) {
            return@suspendCancellableCoroutine
        }

        val handle = whenCompleted { _, completedStatus ->
            complete(completedStatus)
        }
        awaitState.attachCompletedHandle(handle)
        if (!awaitState.isTerminal) {
            complete(status())
        }
    }
}

suspend fun <T, TProgress> WinRTAsyncOperationWithProgressReference<T, TProgress>.await(): T {
    val awaitContext = currentCoroutineContext()
    if (!awaitContext.isActive) {
        runCatching { cancel() }
        awaitContext.ensureActive()
    }
    val initialStatus = status()
    if (initialStatus == WinRTAsyncStatus.Completed) {
        val result = try {
            getResults()
        } catch (error: Throwable) {
            awaitContext.ensureActive()
            throw error
        }
        awaitContext.ensureActive()
        return result
    }
    return suspendCancellableCoroutine { continuation ->
        val awaitState = WinRTAsyncAwaitState(continuation, this)
        awaitState.installCancellation()
        fun complete(status: WinRTAsyncStatus) {
            when (status) {
                WinRTAsyncStatus.Started -> Unit
                WinRTAsyncStatus.Completed ->
                    try {
                        awaitState.resume(getResults())
                    } catch (error: Throwable) {
                        awaitState.resumeWithException(error)
                    }
                WinRTAsyncStatus.Canceled ->
                    awaitState.resumeWithException(
                        winRTAsyncCancellationException("operation"),
                    )
                WinRTAsyncStatus.Error ->
                    awaitState.resumeWithException(winRTAsyncErrorException(errorCode(), "operation"))
            }
        }

        complete(initialStatus)
        if (awaitState.isTerminal) {
            return@suspendCancellableCoroutine
        }
        val handle = whenCompleted { _, completedStatus -> complete(completedStatus) }
        awaitState.attachCompletedHandle(handle)
        if (!awaitState.isTerminal) {
            complete(status())
        }
    }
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
