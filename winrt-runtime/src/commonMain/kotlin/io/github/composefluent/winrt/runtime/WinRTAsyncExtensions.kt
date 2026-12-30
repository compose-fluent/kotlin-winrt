package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlin.reflect.KClass

/** Starts awaiting immediately. Cancelling the child cancels the WinRT action through [await]. */
fun WinRTAsyncActionReference.asDeferred(scope: CoroutineScope): Deferred<Unit> =
    scope.async(start = CoroutineStart.UNDISPATCHED) { await() }

fun <T> WinRTAsyncOperationReference<T>.asDeferred(scope: CoroutineScope): Deferred<T> =
    scope.async(start = CoroutineStart.UNDISPATCHED) { await() }

fun <P> WinRTAsyncActionWithProgressReference<P>.asDeferred(scope: CoroutineScope): Deferred<Unit> =
    scope.async(start = CoroutineStart.UNDISPATCHED) { await() }

fun <T, P> WinRTAsyncOperationWithProgressReference<T, P>.asDeferred(scope: CoroutineScope): Deferred<T> =
    scope.async(start = CoroutineStart.UNDISPATCHED) { await() }

/**
 * Replaces the action's single Progress handler. Close the subscription to detach it.
 * The callback runs on the reporting thread. Serialize changes to the Progress property.
 */
@WinRTProjectionLookup
inline fun <reified P> WinRTAsyncActionWithProgressReference<P>.whenProgress(
    noinline onProgress: (P) -> Unit,
): AutoCloseable = whenProgress(progressDescriptor(null, P::class), null, onProgress)

/** Like the action overload, owns the single Progress slot until the subscription is closed. */
@WinRTProjectionLookup
inline fun <reified T, reified P> WinRTAsyncOperationWithProgressReference<T, P>.whenProgress(
    noinline onProgress: (P) -> Unit,
): AutoCloseable = whenProgress(progressDescriptor(T::class, P::class), null, onProgress)

/** Observes progress for the duration of the existing cancellable [await]. */
@WinRTProjectionLookup
suspend inline fun <reified P> WinRTAsyncActionWithProgressReference<P>.await(
    noinline onProgress: (P) -> Unit,
) = await(progressDescriptor(null, P::class), null, onProgress)

@WinRTProjectionLookup
suspend inline fun <reified T, reified P> WinRTAsyncOperationWithProgressReference<T, P>.await(
    noinline onProgress: (P) -> Unit,
): T = await(progressDescriptor(T::class, P::class), null, onProgress)

/**
 * For erased or custom projections, supply the closed progress delegate descriptor.
 * [readProgress] receives the second argument after ABI decoding, e.g. the bits of an enum.
 */
@InternalWinRTApi
fun <P> WinRTAsyncActionWithProgressReference<P>.whenProgress(
    descriptor: WinRTDelegateDescriptor,
    readProgress: ((Any?) -> P)? = null,
    onProgress: (P) -> Unit,
): AutoCloseable = observeProgress(descriptor, readProgress, onProgress)

@InternalWinRTApi
fun <T, P> WinRTAsyncOperationWithProgressReference<T, P>.whenProgress(
    descriptor: WinRTDelegateDescriptor,
    readProgress: ((Any?) -> P)? = null,
    onProgress: (P) -> Unit,
): AutoCloseable = observeProgress(descriptor, readProgress, onProgress)

@InternalWinRTApi
suspend fun <P> WinRTAsyncActionWithProgressReference<P>.await(
    descriptor: WinRTDelegateDescriptor,
    readProgress: ((Any?) -> P)? = null,
    onProgress: (P) -> Unit,
) {
    whenProgress(descriptor, readProgress, onProgress).use { await() }
}

@InternalWinRTApi
suspend fun <T, P> WinRTAsyncOperationWithProgressReference<T, P>.await(
    descriptor: WinRTDelegateDescriptor,
    readProgress: ((Any?) -> P)? = null,
    onProgress: (P) -> Unit,
): T = whenProgress(descriptor, readProgress, onProgress).use { await() }

// Reconstruct the closed IID from the same WinRT signatures as the projection. This
// keeps the private IDs and the layout of existing reference classes unchanged.
@PublishedApi
internal fun WinRTAsyncInfoReference.progressDescriptor(result: KClass<*>?, progress: KClass<*>): WinRTDelegateDescriptor {
    val ids = WinRTAsyncInterfaceIds
    val iid = if (result == null) {
        require(interfaceId == GuidGenerator.createIID(ids.IAsyncActionWithProgressGeneric, progress))
        GuidGenerator.createIID(ids.AsyncActionProgressHandlerGeneric, progress)
    } else {
        require(interfaceId == GuidGenerator.createIID(ids.IAsyncOperationWithProgressGeneric, result, progress))
        GuidGenerator.createIID(ids.AsyncOperationProgressHandlerGeneric, result, progress)
    }
    var struct: NativeStructAdapter<*>? = null
    var type: WinRTTypeHandle? = null
    val kind = when (progress) {
        Boolean::class -> WinRTDelegateValueKind.BOOLEAN
        Byte::class -> WinRTDelegateValueKind.INT8
        UByte::class -> WinRTDelegateValueKind.UINT8
        Short::class -> WinRTDelegateValueKind.INT16
        UShort::class -> WinRTDelegateValueKind.UINT16
        Int::class -> WinRTDelegateValueKind.INT32
        UInt::class -> WinRTDelegateValueKind.UINT32
        Long::class -> WinRTDelegateValueKind.INT64
        ULong::class -> WinRTDelegateValueKind.UINT64
        Float::class -> WinRTDelegateValueKind.FLOAT
        Double::class -> WinRTDelegateValueKind.DOUBLE
        Char::class -> WinRTDelegateValueKind.CHAR16
        String::class -> WinRTDelegateValueKind.HSTRING
        Guid::class -> WinRTDelegateValueKind.GUID
        Any::class -> WinRTDelegateValueKind.OBJECT
        else -> if (GuidGenerator.getSignature(progress).startsWith("struct(")) {
            struct = ProgressStructAdapter(ValueBoxingInterop.requireValueAdapter(progress))
            WinRTDelegateValueKind.STRUCT
        } else {
            val id = requireNotNull(WinRTTypeRegistry.findByClass(progress))
            val interfaceId = id.iid ?: id.defaultInterface?.let(GuidGenerator::getIID)
            type = WinRTTypeHandle(id.projectedTypeName, requireNotNull(interfaceId) {
                "Supply a closed progress descriptor and reader for $progress."
            })
            WinRTDelegateValueKind.OBJECT
        }
    }
    return WinRTDelegateDescriptor(
        iid, listOf(WinRTDelegateValueKind.IUNKNOWN, kind),
        parameterStructAdapters = if (struct == null) emptyList() else listOf(null, struct),
        parameterTypeHandles = if (type == null) emptyList() else listOf(null, type),
    )
}

@kotlin.jvm.JvmInline
private value class ProgressStructAdapter(val adapter: WinRTValueAdapter<*>) : NativeStructAdapter<Any> {
    override val layout: NativeStructLayout
        get() = NativeStructLayout.fromMetadata(adapter.abiLayout.byteSize, adapter.abiLayout.byteAlignment)

    override fun read(source: RawAddress): Any = adapter.readValue(source)
    override fun write(value: Any, destination: RawAddress) = adapter.writeValue(value, destination)
    override fun disposeAbi(source: RawAddress) = adapter.disposeValue(source)
}

private class ProgressCallback(callback: (Any?) -> Unit) : (List<Any?>) -> Unit {
    private val listener = atomic<((Any?) -> Unit)?>(callback)

    override fun invoke(arguments: List<Any?>) {
        listener.value?.invoke(arguments[1])
    }

    fun detach(): Boolean = listener.getAndSet(null) != null
}

private fun <P> WinRTAsyncInfoReference.observeProgress(
    descriptor: WinRTDelegateDescriptor,
    readProgress: ((Any?) -> P)?,
    onProgress: (P) -> Unit,
): AutoCloseable {
    require(descriptor.parameterKinds.size == 2 && descriptor.returnKind == WinRTDelegateValueKind.UNIT)
    // Only the progress value escapes. Borrow the sender instead of projecting a second operation.
    val kinds = descriptor.parameterKinds
    require(descriptor.parameterTypeHandles.firstOrNull() == null)
    val borrowed = when (kinds[0]) {
        WinRTDelegateValueKind.IUNKNOWN -> descriptor
        WinRTDelegateValueKind.OBJECT -> descriptor.copy(parameterKinds = listOf(WinRTDelegateValueKind.IUNKNOWN, kinds[1]))
        else -> error("Expected an async sender and progress value.")
    }
    @Suppress("UNCHECKED_CAST")
    val target = if (readProgress == null) ProgressCallback(onProgress as (Any?) -> Unit)
        else ProgressCallback { onProgress(readProgress(it)) }
    val handle = WinRTDelegateBridge.createDelegate(borrowed, target)
    try {
        handle.createReference().use { reference ->
            when (this) {
                is WinRTAsyncActionWithProgressReference<*> -> setProgressHandler(reference)
                is WinRTAsyncOperationWithProgressReference<*, *> -> setProgressHandler(reference)
            }
        }
    } catch (failure: Throwable) {
        target.detach()
        handle.close()
        throw failure
    }
    return AutoCloseable {
        if (target.detach()) handle.use { detachProgress(it) }
    }
}

private fun WinRTAsyncInfoReference.detachProgress(handle: WinRTDelegateHandle) {
    if (isDisposed) return
    // The producer owns an independent COM reference. Clear only our own registration,
    // leaving any subsequent replacement alone, then drop our managed handle as well.
    val current = when (this) {
        is WinRTAsyncActionWithProgressReference<*> -> getProgressHandler()
        is WinRTAsyncOperationWithProgressReference<*, *> -> getProgressHandler()
        else -> return
    } ?: return
    val ours = current.use { handle.createReference().use(current::sameIdentity) }
    if (ours) comPtr.withCallPointer { pointer ->
        // Both WithProgress interfaces put Progress in slot 6 and accept a null delegate.
        val hr = ComVtableInvoker.invokeArgs(pointer, WinRTAsyncActionWithProgressVftblSlots.PutProgress, RawAddress.Null)
        WinRTPlatformApi.checkSucceededRaw(hr)
    }
}
