package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

fun interface WinRTAsyncResultWriter<T> {
    fun writeResult(value: T, resultOut: RawAddress)
}

class WinRTAsyncCancellation internal constructor(
    private val adapter: WinRTTaskToAsyncInfoAdapter<*>,
) {
    val isCancellationRequested: Boolean
        get() = adapter.status() == WinRTAsyncStatus.Canceled
}

class WinRTAsyncProgressReporter<T> internal constructor(
    private val adapter: WinRTTaskToAsyncInfoAdapter<*>,
    private val progressValueKind: WinRTDelegateValueKind,
) {
    fun report(value: T) {
        adapter.reportProgress(value, progressValueKind)
    }
}

object AsyncInfo {
    /** CsWinRT TaskToAsyncOperationAdapter's synchronous-result constructor, with
     * the shared IInspectable marshaler owning the returned reference. */
    fun fromInspectableResult(result: Any?): WinRTAsyncOperationReference<Any?> =
        fromResult(result, WinRTTypeSignature.ObjectType) { value, resultOut ->
            PlatformAbi.writePointer(resultOut, WinRTObjectMarshaller.fromManaged(value))
        }

    fun completedAction(): WinRTAsyncActionReference =
        actionReference(WinRTTaskToAsyncInfoAdapter.completed(Unit))

    fun canceledAction(): WinRTAsyncActionReference =
        actionReference(WinRTTaskToAsyncInfoAdapter.canceled())

    fun actionFromException(error: Throwable): WinRTAsyncActionReference =
        actionReference(WinRTTaskToAsyncInfoAdapter.failed(error))

    fun runAction(
        scope: CoroutineScope,
        block: suspend (WinRTAsyncCancellation) -> Unit,
    ): WinRTAsyncActionReference {
        val adapter = WinRTTaskToAsyncInfoAdapter.started<Unit>()
        adapter.attachJob(
            scope.launch {
                block(WinRTAsyncCancellation(adapter))
            },
        )
        return actionReference(adapter)
    }

    fun <TProgress> completedActionWithProgress(
        progressSignature: WinRTTypeSignature,
        progressValueKind: WinRTDelegateValueKind,
    ): WinRTAsyncActionWithProgressReference<TProgress> =
        actionWithProgressReference(
            adapter = WinRTTaskToAsyncInfoAdapter.completed(Unit),
            progressSignature = progressSignature,
        )

    fun <TProgress> canceledActionWithProgress(
        progressSignature: WinRTTypeSignature,
        progressValueKind: WinRTDelegateValueKind,
    ): WinRTAsyncActionWithProgressReference<TProgress> =
        actionWithProgressReference(
            adapter = WinRTTaskToAsyncInfoAdapter.canceled(),
            progressSignature = progressSignature,
        )

    fun <TProgress> actionWithProgressFromException(
        error: Throwable,
        progressSignature: WinRTTypeSignature,
        progressValueKind: WinRTDelegateValueKind,
    ): WinRTAsyncActionWithProgressReference<TProgress> =
        actionWithProgressReference(
            adapter = WinRTTaskToAsyncInfoAdapter.failed(error),
            progressSignature = progressSignature,
        )

    fun <TProgress> runActionWithProgress(
        scope: CoroutineScope,
        progressSignature: WinRTTypeSignature,
        progressValueKind: WinRTDelegateValueKind,
        block: suspend (WinRTAsyncCancellation, WinRTAsyncProgressReporter<TProgress>) -> Unit,
    ): WinRTAsyncActionWithProgressReference<TProgress> {
        val adapter = WinRTTaskToAsyncInfoAdapter.started<Unit>()
        adapter.attachJob(
            scope.launch {
                block(
                    WinRTAsyncCancellation(adapter),
                    WinRTAsyncProgressReporter(adapter, progressValueKind),
                )
            },
        )
        return actionWithProgressReference(adapter, progressSignature)
    }

    fun <T> fromResult(
        result: T,
        resultSignature: WinRTTypeSignature,
        resultWriter: WinRTAsyncResultWriter<T>,
    ): WinRTAsyncOperationReference<T> =
        operationReference(
            adapter = WinRTTaskToAsyncInfoAdapter.completed(result),
            resultSignature = resultSignature,
            resultWriter = resultWriter,
        )

    fun <T> operationFromException(
        error: Throwable,
        resultSignature: WinRTTypeSignature,
        resultWriter: WinRTAsyncResultWriter<T>,
    ): WinRTAsyncOperationReference<T> =
        operationReference(
            adapter = WinRTTaskToAsyncInfoAdapter.failed(error),
            resultSignature = resultSignature,
            resultWriter = resultWriter,
        )

    fun <T> canceledOperation(
        resultSignature: WinRTTypeSignature,
        resultWriter: WinRTAsyncResultWriter<T>,
    ): WinRTAsyncOperationReference<T> =
        operationReference(
            adapter = WinRTTaskToAsyncInfoAdapter.canceled(),
            resultSignature = resultSignature,
            resultWriter = resultWriter,
        )

    fun <T, TProgress> fromResultWithProgress(
        result: T,
        resultSignature: WinRTTypeSignature,
        progressSignature: WinRTTypeSignature,
        progressValueKind: WinRTDelegateValueKind,
        resultWriter: WinRTAsyncResultWriter<T>,
    ): WinRTAsyncOperationWithProgressReference<T, TProgress> =
        operationWithProgressReference(
            adapter = WinRTTaskToAsyncInfoAdapter.completed(result),
            resultSignature = resultSignature,
            progressSignature = progressSignature,
            resultWriter = resultWriter,
        )

    fun <T, TProgress> operationWithProgressFromException(
        error: Throwable,
        resultSignature: WinRTTypeSignature,
        progressSignature: WinRTTypeSignature,
        progressValueKind: WinRTDelegateValueKind,
        resultWriter: WinRTAsyncResultWriter<T>,
    ): WinRTAsyncOperationWithProgressReference<T, TProgress> =
        operationWithProgressReference(
            adapter = WinRTTaskToAsyncInfoAdapter.failed(error),
            resultSignature = resultSignature,
            progressSignature = progressSignature,
            resultWriter = resultWriter,
        )

    fun <T, TProgress> canceledOperationWithProgress(
        resultSignature: WinRTTypeSignature,
        progressSignature: WinRTTypeSignature,
        progressValueKind: WinRTDelegateValueKind,
        resultWriter: WinRTAsyncResultWriter<T>,
    ): WinRTAsyncOperationWithProgressReference<T, TProgress> =
        operationWithProgressReference(
            adapter = WinRTTaskToAsyncInfoAdapter.canceled(),
            resultSignature = resultSignature,
            progressSignature = progressSignature,
            resultWriter = resultWriter,
        )

    private fun actionReference(
        adapter: WinRTTaskToAsyncInfoAdapter<Unit>,
    ): WinRTAsyncActionReference {
        return createAsyncReference(
            adapter = adapter,
            abi = AsyncCcwDefinitions.action,
        ) { WinRTAsyncActionReference(it) }
    }

    private fun <TProgress> actionWithProgressReference(
        adapter: WinRTTaskToAsyncInfoAdapter<Unit>,
        progressSignature: WinRTTypeSignature,
    ): WinRTAsyncActionWithProgressReference<TProgress> {
        val shape = AsyncCcwDefinitions.actionWithProgress(progressSignature)
        return createAsyncReference(
            adapter = adapter,
            abi = shape.abi,
        ) { owner ->
            WinRTAsyncActionWithProgressReference(
                comPtr = owner,
                progressHandlerInterfaceId = shape.progress,
                completedHandlerInterfaceId = shape.completed,
            )
        }
    }

    private fun <T> operationReference(
        adapter: WinRTTaskToAsyncInfoAdapter<T>,
        resultSignature: WinRTTypeSignature,
        resultWriter: WinRTAsyncResultWriter<T>,
    ): WinRTAsyncOperationReference<T> {
        val shape = AsyncCcwDefinitions.operation(resultSignature)
        adapter.resultWriter = resultWriter
        return createAsyncReference(
            adapter = adapter,
            abi = shape.abi,
        ) { owner ->
            WinRTAsyncOperationReference(
                comPtr = owner,
                completedHandlerInterfaceId = shape.completed,
                resultReader = adapter,
            )
        }
    }

    private fun <T, TProgress> operationWithProgressReference(
        adapter: WinRTTaskToAsyncInfoAdapter<T>,
        resultSignature: WinRTTypeSignature,
        progressSignature: WinRTTypeSignature,
        resultWriter: WinRTAsyncResultWriter<T>,
    ): WinRTAsyncOperationWithProgressReference<T, TProgress> {
        val shape = AsyncCcwDefinitions.operationWithProgress(resultSignature, progressSignature)
        adapter.resultWriter = resultWriter
        return createAsyncReference(
            adapter = adapter,
            abi = shape.abi,
        ) { owner ->
            WinRTAsyncOperationWithProgressReference(
                comPtr = owner,
                progressHandlerInterfaceId = shape.progress,
                completedHandlerInterfaceId = shape.completed,
                resultReader = adapter,
            )
        }
    }

    private inline fun <R : WinRTAsyncInfoReference> createAsyncReference(
        adapter: WinRTTaskToAsyncInfoAdapter<*>,
        abi: WinRTCcwDefinition,
        project: (ComPtr) -> R,
    ): R {
        val definition = InteropRuntimeHooks.augmentFixedInterfaceDefinition(abi)
        val host = WinRTInspectableComObject(
            interfaceDefinitions = definition.interfaceDefinitions,
            hiddenInterfaceDefinitions = definition.hiddenInterfaceDefinitions,
            defaultInterfaceId = definition.defaultInterfaceId,
            runtimeClassName = definition.runtimeClassName,
            managedValue = adapter,
            shapeCacheKey = definition,
            initialNativeReference = true,
        )
        return host.projectOwnedPrimary { owner ->
            adapter.attachHost(host)
            project(owner).also { it.bindLocalAsyncInfo(host) }
        }
    }
}

internal class WinRTTaskToAsyncInfoAdapter<T> private constructor(
    initialStatus: WinRTAsyncStatus,
    initialResult: T?,
    initialError: Throwable?,
) : (WinRTAsyncInfoReference) -> T {
    private val state = atomic(initialStatus.ordinal)
    private val terminalReached = atomic(if (initialStatus == WinRTAsyncStatus.Started) 0 else 1)
    private val completedInvoked = atomic(0)
    private val completedHandlerAssigned = atomic(0)
    private val closed = atomic(0)
    internal lateinit var resultWriter: WinRTAsyncResultWriter<T>
    private var resultValue: T? = initialResult
    private var errorValue: Throwable? = initialError
    private var job: Job? = null
    private var completedHandler: ComObjectReference? = null
    private var progressHandler: ComObjectReference? = null
    private var host: WinRTInspectableComObject? = null
    // An executing operation has a producer reference through its completion callback,
    // as in C++/WinRT promise_base::final_suspend. An already terminal operation has
    // just the reference adopted by the caller. Completion can race host publication.
    private val producerReference = atomic<Any?>(if (initialStatus == WinRTAsyncStatus.Started) null else ProducerFinished)

    internal fun attachHost(host: WinRTInspectableComObject) {
        this.host = host
        if (producerReference.value === ProducerFinished) return
        host.retainReferenceForKnownManagedValue(this)
        if (!producerReference.compareAndSet(null, host)) host.releaseKnownLocalReference()
    }

    private fun selfReference(): ComObjectReference? = host?.let { it.createReference(it.primaryInterfaceId) }

    private val idValue: UInt = nextId()

    fun id(): UInt {
        ensureNotClosed()
        return idValue
    }

    fun status(): WinRTAsyncStatus {
        ensureNotClosed()
        return WinRTAsyncStatus.entries[state.value]
    }

    fun errorCode(): HResult {
        ensureNotClosed()
        return errorValue?.let(ExceptionHelpers::hResultFromException) ?: KnownHResults.S_OK
    }

    fun cancel() {
        if (closed.value != 0) {
            return
        }
        if (state.compareAndSet(WinRTAsyncStatus.Started.ordinal, WinRTAsyncStatus.Canceled.ordinal)) {
            job?.cancel()
        }
    }

    fun close() {
        if (closed.value != 0) {
            return
        }
        if (!isTerminalForClose()) {
            throw WinRTIllegalStateException(
                "Cannot close a non-terminal WinRT async operation.",
                KnownHResults.E_ILLEGAL_STATE_CHANGE,
            )
        }
        if (!closed.compareAndSet(0, 1)) {
            return
        }
        completedHandler?.close()
        completedHandler = null
        progressHandler?.close()
        progressHandler = null
        job?.cancel()
    }

    fun setCompletedHandler(handlerPointer: RawAddress, handlerInterfaceId: Guid) {
        ensureNotClosed()
        if (PlatformAbi.isNull(handlerPointer)) {
            if (completedHandlerAssigned.value != 0) {
                throw WinRTIllegalStateException(
                    "Cannot set WinRT async completion handler more than once.",
                    KnownHResults.E_ILLEGAL_DELEGATE_ASSIGNMENT,
                )
            }
            return
        }

        val newHandler = cloneCompletedHandler(handlerPointer, handlerInterfaceId)
        if (!completedHandlerAssigned.compareAndSet(0, 1)) {
            newHandler.close()
            throw WinRTIllegalStateException(
                "Cannot set WinRT async completion handler more than once.",
                KnownHResults.E_ILLEGAL_DELEGATE_ASSIGNMENT,
            )
        }
        completedHandler = newHandler
        if (terminalReached.value != 0) {
            invokeCompletedHandlerOnce(currentStatus())
        }
    }

    private fun cloneCompletedHandler(handlerPointer: RawAddress, handlerInterfaceId: Guid): ComObjectReference =
        ComObjectReference(retainBorrowedComPointer(handlerPointer.asRawComPtr()), handlerInterfaceId)

    fun getCompletedHandler(resultOut: RawAddress) {
        ensureNotClosed()
        PlatformAbi.writePointer(
            resultOut,
            completedHandler?.acquireOwnedPointer()?.asRawAddress() ?: PlatformAbi.nullPointer,
        )
    }

    fun setProgressHandler(handlerPointer: RawAddress, handlerInterfaceId: Guid) {
        ensureNotClosed()
        progressHandler?.close()
        progressHandler = null
        if (!PlatformAbi.isNull(handlerPointer)) {
            progressHandler = cloneCompletedHandler(handlerPointer, handlerInterfaceId)
        }
    }

    fun getProgressHandler(resultOut: RawAddress) {
        ensureNotClosed()
        PlatformAbi.writePointer(
            resultOut,
            progressHandler?.acquireOwnedPointer()?.asRawAddress() ?: PlatformAbi.nullPointer,
        )
    }

    fun reportProgress(value: Any?, progressValueKind: WinRTDelegateValueKind) {
        val handler = progressHandler ?: return
        if (closed.value != 0 || !isRunningForProgress()) {
            return
        }
        val self = selfReference()
        try {
            val descriptor = WinRTDelegateDescriptor(
                interfaceId = handler.interfaceId,
                parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, progressValueKind),
            )
            // Share the handler's owned ComPtr for this call, as for any ordinary delegate invocation.
            WinRTDelegateReference(handler.comPtr, descriptor).invoke(
                listOf(self?.pointer?.asRawAddress() ?: PlatformAbi.nullPointer, value),
            )
        } finally {
            self?.close()
        }
    }

    override fun invoke(reference: WinRTAsyncInfoReference): T = result()

    fun result(): T {
        ensureNotClosed()
        return when (currentStatus()) {
            WinRTAsyncStatus.Started ->
                throw WinRTIllegalStateException("Cannot get results from an incomplete async operation.", KnownHResults.E_ILLEGAL_METHOD_CALL)
            WinRTAsyncStatus.Canceled ->
                if (terminalReached.value == 0) {
                    throw WinRTIllegalStateException(
                        "Cannot get results from an incomplete async operation.",
                        KnownHResults.E_ILLEGAL_METHOD_CALL,
                    )
                } else {
                    throw winRTAsyncCancellationException("operation")
                }
            WinRTAsyncStatus.Error ->
                throw errorValue ?: winRTAsyncErrorException(errorCode(), "operation")
            WinRTAsyncStatus.Completed ->
                @Suppress("UNCHECKED_CAST")
                resultValue as T
        }
    }

    private fun currentStatus(): WinRTAsyncStatus = WinRTAsyncStatus.entries[state.value]

    private fun isTerminalForClose(): Boolean =
        when (currentStatus()) {
            WinRTAsyncStatus.Started -> false
            WinRTAsyncStatus.Canceled -> terminalReached.value != 0
            WinRTAsyncStatus.Completed,
            WinRTAsyncStatus.Error,
            -> true
        }

    private fun isRunningForProgress(): Boolean =
        currentStatus() == WinRTAsyncStatus.Started ||
            (currentStatus() == WinRTAsyncStatus.Canceled && terminalReached.value == 0)

    private fun ensureNotClosed() {
        if (closed.value != 0) {
            throw WinRTIllegalStateException(
                "WinRT async operation is closed.",
                KnownHResults.E_ILLEGAL_METHOD_CALL,
            )
        }
    }

    fun attachJob(job: Job) {
        this.job = job
        job.invokeOnCompletion { cause ->
            try {
                when (cause) {
                    null -> {
                        @Suppress("UNCHECKED_CAST")
                        complete(Unit as T)
                    }
                    is CancellationException -> completeCanceled()
                    else -> completeError(cause)
                }
            } finally {
                (producerReference.getAndSet(ProducerFinished) as? WinRTInspectableComObject)?.releaseKnownLocalReference()
            }
        }
    }

    internal fun writeResult(out: RawAddress) = resultWriter.writeResult(result(), out)

    private fun complete(value: T) {
        if (terminalReached.compareAndSet(0, 1)) {
            resultValue = value
            errorValue = null
            state.value = WinRTAsyncStatus.Completed.ordinal
            invokeCompletedHandlerOnce(WinRTAsyncStatus.Completed)
        }
    }

    private fun completeCanceled() {
        if (terminalReached.compareAndSet(0, 1)) {
            resultValue = null
            errorValue = null
            state.value = WinRTAsyncStatus.Canceled.ordinal
            invokeCompletedHandlerOnce(WinRTAsyncStatus.Canceled)
        }
    }

    private fun completeError(error: Throwable) {
        if (terminalReached.compareAndSet(0, 1)) {
            resultValue = null
            errorValue = error
            state.value = WinRTAsyncStatus.Error.ordinal
            invokeCompletedHandlerOnce(WinRTAsyncStatus.Error)
        }
    }

    private fun invokeCompletedHandlerOnce(completedStatus: WinRTAsyncStatus) {
        val handler = completedHandler ?: return
        if (!completedInvoked.compareAndSet(0, 1)) {
            return
        }
        val self = selfReference()
        try {
            val asyncInfoPointer = self?.pointer?.asRawAddress() ?: PlatformAbi.nullPointer
            val hResult = handler.comPtr.withCallPointer { leasedPointer -> ComVtableInvoker.invokeGeneric(
                instance = leasedPointer,
                slot = WinRTDelegateVftblSlots.Invoke,
                signature = ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Int32),
                args = longArrayOf(asyncInfoPointer.value, completedStatus.abiValue.toLong()),
            ) }
            WinRTPlatformApi.checkSucceededRaw(hResult)
        } finally {
            self?.close()
        }
    }

    private object ProducerFinished

    companion object {
        private val idSource = atomic(1)

        fun <T> started(): WinRTTaskToAsyncInfoAdapter<T> =
            WinRTTaskToAsyncInfoAdapter(WinRTAsyncStatus.Started, null, null)

        fun <T> completed(result: T): WinRTTaskToAsyncInfoAdapter<T> =
            WinRTTaskToAsyncInfoAdapter(WinRTAsyncStatus.Completed, result, null)

        fun <T> canceled(): WinRTTaskToAsyncInfoAdapter<T> =
            WinRTTaskToAsyncInfoAdapter(WinRTAsyncStatus.Canceled, null, null)

        fun <T> failed(error: Throwable): WinRTTaskToAsyncInfoAdapter<T> =
            WinRTTaskToAsyncInfoAdapter(WinRTAsyncStatus.Error, null, error)

        private fun nextId(): UInt {
            while (true) {
                val current = idSource.value
                val next = if (current == Int.MAX_VALUE) 1 else current + 1
                if (idSource.compareAndSet(current, next)) {
                    return current.toUInt()
                }
            }
        }
    }
}

// C++/WinRT's promise type and the generated IAsyncInfo vtables share their ABI
// layout across instances. Only the adapter and its result writer are per object.
private object AsyncCcwDefinitions {
    private inline fun method(
        signature: ComMethodSignature,
        crossinline call: (WinRTTaskToAsyncInfoAdapter<*>, RawAddress) -> Unit,
    ) = WinRTInspectableMethodDefinition(
        signature,
        managedRawWordHandler = ManagedComRawWordCallback { target, word, _, _, _, _, _ ->
            call(target as WinRTTaskToAsyncInfoAdapter<*>, RawAddress(word))
            KnownHResults.S_OK.value
        },
    )

    private val info = WinRTInspectableInterfaceDefinition(
        interfaceId = WinRTAsyncInterfaceIds.IAsyncInfo,
        methods = listOf(
            method(ComMethodSignatures.HResult_Ptr) { value, out -> PlatformAbi.writeInt32(out, value.id().toInt()) },
            method(ComMethodSignatures.HResult_Ptr) { value, out -> PlatformAbi.writeInt32(out, value.status().abiValue) },
            method(ComMethodSignatures.HResult_Ptr) { value, out -> PlatformAbi.writeInt32(out, value.errorCode().value) },
            method(ComMethodSignatures.HResult) { value, _ -> value.cancel() },
            method(ComMethodSignatures.HResult) { value, _ -> value.close() },
        ),
    )
    private val getCompleted = method(ComMethodSignatures.HResult_Ptr) { value, out -> value.getCompletedHandler(out) }
    private val getProgress = method(ComMethodSignatures.HResult_Ptr) { value, out -> value.getProgressHandler(out) }
    private val getActionResults = method(ComMethodSignatures.HResult) { value, _ -> value.result() }
    private val getOperationResults = method(ComMethodSignatures.HResult_Ptr) { value, out -> value.writeResult(out) }

    val action = create(
        WinRTAsyncInterfaceIds.IAsyncAction, "Windows.Foundation.IAsyncAction",
        WinRTAsyncInterfaceIds.AsyncActionCompletedHandler, null, getActionResults,
    )
    class Operation(val abi: WinRTCcwDefinition, val completed: Guid)
    class WithProgress(val abi: WinRTCcwDefinition, val completed: Guid, val progress: Guid)

    // WinRT signatures describe the closed ABI independently of the result writer.
    // Keep the rendered key so a caller's mutable struct field list cannot change a cached key.
    private val actionsWithProgress = MetadataResolutionCache<String, WithProgress>()
    private val operations = MetadataResolutionCache<String, Operation>()
    private val operationsWithProgress = MetadataResolutionCache<String, MetadataResolutionCache<String, WithProgress>>()

    fun actionWithProgress(signature: WinRTTypeSignature): WithProgress =
        actionsWithProgress.getOrResolveCurrent(signature.render()) {
            val iid = WinRTAsyncActionWithProgressReference.interfaceId(signature)
            val completed = WinRTAsyncActionWithProgressReference.completedHandlerInterfaceId(signature)
            val progress = WinRTAsyncActionWithProgressReference.progressHandlerInterfaceId(signature)
            val abi = create(iid, "Windows.Foundation.IAsyncActionWithProgress", completed, progress, getActionResults)
            WithProgress(abi, completed, progress)
        }

    fun operation(signature: WinRTTypeSignature): Operation =
        operations.getOrResolveCurrent(signature.render()) {
            val iid = WinRTAsyncOperationReference.interfaceId(signature)
            val completed = WinRTAsyncOperationReference.completedHandlerInterfaceId(signature)
            val abi = create(iid, "Windows.Foundation.IAsyncOperation", completed, null, getOperationResults)
            Operation(abi, completed)
        }

    fun operationWithProgress(result: WinRTTypeSignature, progressType: WinRTTypeSignature): WithProgress {
        val progressTypes = operationsWithProgress.getOrResolveCurrent(result.render()) { MetadataResolutionCache() }
        return progressTypes.getOrResolveCurrent(progressType.render()) {
            val iid = WinRTAsyncOperationWithProgressReference.interfaceId(result, progressType)
            val completed = WinRTAsyncOperationWithProgressReference.completedHandlerInterfaceId(result, progressType)
            val progress = WinRTAsyncOperationWithProgressReference.progressHandlerInterfaceId(result, progressType)
            val abi = create(iid, "Windows.Foundation.IAsyncOperationWithProgress", completed, progress, getOperationResults)
            WithProgress(abi, completed, progress)
        }
    }

    private fun create(
        iid: Guid,
        name: String,
        completed: Guid,
        progress: Guid?,
        getResults: WinRTInspectableMethodDefinition,
    ): WinRTCcwDefinition {
        val slots = buildList {
            if (progress != null) {
                add(method(ComMethodSignatures.HResult_Ptr) { value, abi -> value.setProgressHandler(abi, progress) })
                add(getProgress)
            }
            add(method(ComMethodSignatures.HResult_Ptr) { value, abi -> value.setCompletedHandler(abi, completed) })
            add(getCompleted)
            add(getResults)
        }
        return WinRTCcwDefinition(
            interfaceDefinitions = listOf(info, WinRTInspectableInterfaceDefinition(interfaceId = iid, methods = slots)),
            defaultInterfaceId = iid,
            runtimeClassName = name,
        )
    }
}
