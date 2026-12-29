package io.github.composefluent.winrt.runtime

import kotlin.concurrent.Volatile
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@InternalWinRTApi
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
    @Volatile private var descriptor: WinRTDelegateDescriptor? = null

    fun report(value: T) {
        adapter.reportProgress(value, this)
    }

    internal fun invokeHandler(pointer: RawComPtr, iid: Guid, sender: RawAddress, value: Any?) {
        // Both signed and unsigned progress use the same 32-bit ABI carrier.
        // Other progress values still use their projected delegate signature.
        val word = when {
            progressValueKind == WinRTDelegateValueKind.INT32 && value is Int -> value
            progressValueKind == WinRTDelegateValueKind.UINT32 && value is UInt -> value.toInt()
            else -> return invokeProjectedHandler(pointer, iid, sender, value)
        }
        val hr = ComVtableInvoker.invokeArgs(pointer, WinRTDelegateVftblSlots.Invoke, sender, word)
        WinRTPlatformApi.checkSucceededRaw(hr)
    }

    // Every GUID progress handler has the same ABI, independent of the operation's result type.
    private object GuidProgress {
        val call = prepareComMethodCall(
            ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Struct(NativeAbiLayout.GUID)),
        )
    }

    private fun invokeProjectedHandler(pointer: RawComPtr, iid: Guid, sender: RawAddress, value: Any?) {
        if (progressValueKind == WinRTDelegateValueKind.GUID && value is Guid) {
            // The prepared signature is shared. Each nested Invoke owns its by-value argument.
            acquireNativeStructScratchFrame(Guid.BYTE_SIZE.toLong(), Long.SIZE_BYTES.toLong(), clear = false).use { frame ->
                frame.writeGuid(value)
                val words = longArrayOf(sender.value, frame.pointer.value)
                val hr = GuidProgress.call.invoke(pointer, WinRTDelegateVftblSlots.Invoke, words)
                WinRTPlatformApi.checkSucceededRaw(hr)
            }
            return
        }
        val current = descriptor
        val selected = if (current != null && current.interfaceId == iid) current else
            WinRTDelegateDescriptor(iid, listOf(WinRTDelegateValueKind.OBJECT, progressValueKind)).also { descriptor = it }
        WinRTDelegateAbiMarshaller.withArgumentWords(selected, listOf(sender, value), hasResultSlot = false) { words ->
            val hr = selected.preparedCall.invoke(pointer, WinRTDelegateVftblSlots.Invoke, words)
            WinRTPlatformApi.checkSucceededRaw(hr)
        }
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
            cleanupAction = WinRTTaskToAsyncInfoAdapter.releaseHandlersOnFinalRelease,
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
    // The first arrival publishes either its handler or the fully initialized terminal
    // status. The second owns the one notification. Close retires the slot permanently.
    private val completion = atomic<Any?>(if (initialStatus == WinRTAsyncStatus.Started) null else initialStatus)
    internal lateinit var resultWriter: WinRTAsyncResultWriter<T>
    private var resultValue: T? = initialResult
    private var errorValue: Throwable? = initialError
    private var job: Job? = null
    private val progressHandler = atomic<ComObjectReference?>(null)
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

    // Both notifications share one local +1 for the sender. Capture any failure
    // before ending the handler lease, then release the sender last.
    private inline fun invokeReservedHandler(
        handler: ComObjectReference,
        lease: RawComObjectReferenceSupport?,
        crossinline call: (RawComPtr, RawAddress) -> Unit,
    ) {
        val owner = host
        var sender = RawAddress.Null
        var failure: Throwable? = null
        try {
            if (owner != null) {
                sender = owner.tryAcquirePrimaryReference(this)
                if (PlatformAbi.isNull(sender)) throw WinRTObjectDisposedException("Managed COM host is already closed.")
            }
            call(handler.pointerForCallState(lease), sender)
        } catch (error: Throwable) {
            failure = error
        }
        finishHandlerCall(handler, lease, if (PlatformAbi.isNull(sender)) null else owner, failure)
    }

    private fun finishHandlerCall(
        handler: ComObjectReference,
        lease: RawComObjectReferenceSupport?,
        sender: WinRTInspectableComObject?,
        failure: Throwable?,
    ) {
        failure.attemptRelease { handler.endCallWithState(lease) }
            .attemptRelease {
                // A local sender follows the same walk barrier as an explicit ComPtr close.
                if (sender != null) releaseAfterTracking { sender.releaseKnownLocalReference() }
            }
            ?.let { throw it }
    }

    private val idValue: UInt = nextId()

    fun id(): UInt {
        ensureNotClosed()
        return idValue
    }

    fun status(): WinRTAsyncStatus {
        val current = ensureNotClosed()
        return if (current == CANCEL_REQUESTED) WinRTAsyncStatus.Canceled else WinRTAsyncStatus.entries[current]
    }

    fun errorCode(): HResult {
        if (ensureNotClosed() != WinRTAsyncStatus.Error.ordinal) return KnownHResults.S_OK
        return errorValue?.let(ExceptionHelpers::hResultFromException) ?: KnownHResults.S_OK
    }

    fun cancel() {
        if (state.compareAndSet(WinRTAsyncStatus.Started.ordinal, CANCEL_REQUESTED)) {
            job?.cancel()
        }
    }

    fun close() {
        val current = state.value
        if (current == CLOSED) return
        if (current == WinRTAsyncStatus.Started.ordinal || current == CANCEL_REQUESTED) {
            throw WinRTIllegalStateException(
                "Cannot close a non-terminal WinRT async operation.",
                KnownHResults.E_ILLEGAL_STATE_CHANGE,
            )
        }
        if (!state.compareAndSet(current, CLOSED)) return
        releaseHandlers().attemptRelease { job?.cancel() }?.let { throw it }
    }

    private fun releaseUnclosedHandlers() {
        if (state.value != CLOSED) releaseHandlers()
    }

    private fun releaseHandlers(): Throwable? {
        val completed = completion.getAndSet(HandlerClosed) as? ComObjectReference
        val progress = progressHandler.value?.let { progressHandler.getAndSet(null) }
        return null.attemptRelease { completed?.close() }.attemptRelease { progress?.close() }
    }

    fun setCompletedHandler(handlerPointer: RawAddress, handlerInterfaceId: Guid) {
        ensureNotClosed()
        if (PlatformAbi.isNull(handlerPointer)) {
            if (completion.value is ComObjectReference) alreadyAssigned()
            return
        }

        val newHandler = retainHandler(handlerPointer, handlerInterfaceId)
        if (completion.compareAndSet(null, newHandler)) return
        val ready = completion.value
        if (ready is WinRTAsyncStatus && completion.compareAndSet(ready, newHandler)) {
            invokeCompletedHandler(newHandler, ready)
            return
        }
        newHandler.close()
        ensureNotClosed()
        alreadyAssigned()
    }

    private fun alreadyAssigned(): Nothing = throw WinRTIllegalStateException(
        "Cannot set WinRT async completion handler more than once.",
        KnownHResults.E_ILLEGAL_DELEGATE_ASSIGNMENT,
    )

    private fun retainHandler(pointer: RawAddress, iid: Guid): ComObjectReference =
        createReferenceForOwnedInterfaceResult(
            retainBorrowedComPointer(pointer.asRawComPtr()).asRawAddress(), iid,
            createReference = ::ComObjectReference,
        )

    fun getCompletedHandler(resultOut: RawAddress) = getHandler(resultOut, completed = true)

    fun setProgressHandler(handlerPointer: RawAddress, handlerInterfaceId: Guid) {
        ensureNotClosed()
        // Release can synchronously change Progress or close the adapter.
        val next = if (PlatformAbi.isNull(handlerPointer)) null else retainHandler(handlerPointer, handlerInterfaceId)
        val previous = progressHandler.getAndSet(next)
        // Close may have drained an empty slot while AddRef was in flight.
        val late = next != null && state.value == CLOSED && progressHandler.compareAndSet(next, null)
        null.attemptRelease { previous?.close() }
            .attemptRelease { if (late) next?.close() }
            ?.let { throw it }
    }

    fun getProgressHandler(resultOut: RawAddress) = getHandler(resultOut, completed = false)

    private fun getHandler(resultOut: RawAddress, completed: Boolean) {
        ensureNotClosed()
        reserveHandler({
            if (completed) completion.value as? ComObjectReference else progressHandler.value
        }) { handler, lease ->
            val owned = handler.readReservedOwnedAbiResult(lease) { pointer ->
                pointer.asRawAddress().also { WinRTPlatformApi.addRefRaw(it) }
            }
            ComWrappersSupport.withProjectionFailureCleanup(owned) { PlatformAbi.writePointer(resultOut, owned) }
            return
        }
        PlatformAbi.writePointer(resultOut, RawAddress.Null)
    }

    // Retry only a lost reservation. Both readers take over the lease, including
    // when pointer resolution, argument conversion or a reentrant notification fails.
    private inline fun reserveHandler(
        current: () -> ComObjectReference?,
        consume: (ComObjectReference, RawComObjectReferenceSupport?) -> Unit,
    ) {
        while (true) {
            val handler = current() ?: return
            val lease = try {
                handler.beginCallWithState()
            } catch (failure: WinRTObjectDisposedException) {
                if (handler === current()) throw failure
                continue
            }
            return consume(handler, lease)
        }
    }

    private fun activeProgressHandler(): ComObjectReference? {
        val handler = progressHandler.value ?: return null
        val current = state.value
        return if (current == WinRTAsyncStatus.Started.ordinal || current == CANCEL_REQUESTED) handler else null
    }

    fun reportProgress(value: Any?, reporter: WinRTAsyncProgressReporter<*>) {
        reserveHandler({ activeProgressHandler() }) { handler, lease ->
            // An IWinRTObject argument can replace the selected handler while it is marshaled.
            invokeReservedHandler(handler, lease) { pointer, sender ->
                reporter.invokeHandler(pointer, handler.interfaceId, sender, value)
            }
        }
    }

    override fun invoke(reference: WinRTAsyncInfoReference): T = result()

    fun result(): T {
        return when (ensureNotClosed()) {
            CANCEL_REQUESTED, WinRTAsyncStatus.Started.ordinal ->
                throw WinRTIllegalStateException("Cannot get results from an incomplete async operation.", KnownHResults.E_ILLEGAL_METHOD_CALL)
            WinRTAsyncStatus.Canceled.ordinal -> throw winRTAsyncCancellationException("operation")
            WinRTAsyncStatus.Error.ordinal ->
                throw errorValue ?: winRTAsyncErrorException(errorCode(), "operation")
            WinRTAsyncStatus.Completed.ordinal ->
                @Suppress("UNCHECKED_CAST")
                resultValue as T
            else -> error("Unexpected async state")
        }
    }

    private fun ensureNotClosed(): Int {
        val current = state.value
        if (current == CLOSED) {
            throw WinRTIllegalStateException(
                "WinRT async operation is closed.",
                KnownHResults.E_ILLEGAL_METHOD_CALL,
            )
        }
        return current
    }

    fun attachJob(job: Job) {
        this.job = job
        job.invokeOnCompletion { cause ->
            try {
                complete(cause)
            } finally {
                (producerReference.getAndSet(ProducerFinished) as? WinRTInspectableComObject)?.releaseKnownLocalReference()
            }
        }
    }

    internal fun writeResult(out: RawAddress) = resultWriter.writeResult(result(), out)

    // The Job has one completion callback. Prepare its payload before publishing either
    // the externally visible state or the notification to a racing Completed setter.
    @Suppress("UNCHECKED_CAST")
    private fun complete(cause: Throwable?) {
        val terminal = when (cause) {
            null -> {
                resultValue = Unit as T
                WinRTAsyncStatus.Completed
            }
            is CancellationException -> WinRTAsyncStatus.Canceled
            else -> {
                errorValue = cause
                WinRTAsyncStatus.Error
            }
        }
        state.value = terminal.ordinal
        if (completion.compareAndSet(null, terminal)) return
        val handler = completion.value as? ComObjectReference ?: return
        invokeCompletedHandler(handler, terminal)
    }

    private fun invokeCompletedHandler(handler: ComObjectReference, completedStatus: WinRTAsyncStatus) {
        val lease = try {
            handler.beginCallWithState()
        } catch (failure: WinRTObjectDisposedException) {
            if (state.value == CLOSED) return
            throw failure
        }
        invokeReservedHandler(handler, lease) { pointer, sender ->
            val hr = ComVtableInvoker.invokeArgs(pointer, WinRTDelegateVftblSlots.Invoke, sender, completedStatus.abiValue)
            WinRTPlatformApi.checkSucceededRaw(hr)
        }
    }

    private object ProducerFinished
    private object HandlerClosed

    companion object {
        private const val CANCEL_REQUESTED = -1
        private const val CLOSED = -2
        private val idSource = atomic(1)

        // A client can release its last ABI owner without calling Close.
        // Release has no HRESULT. Attempt both drops without canceling the producer.
        val releaseHandlersOnFinalRelease: (Any?) -> Unit = { target ->
            (target as? WinRTTaskToAsyncInfoAdapter<*>)?.releaseUnclosedHandlers()
        }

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
