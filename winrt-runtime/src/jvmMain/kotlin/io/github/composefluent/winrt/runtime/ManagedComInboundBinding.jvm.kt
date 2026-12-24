package io.github.composefluent.winrt.runtime

import java.lang.foreign.ValueLayout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReferenceArray

@PublishedApi
internal actual class PlatformManagedComInboundWeakReference actual constructor(value: Any) : AutoCloseable {
    @PublishedApi
    internal val reference = java.lang.ref.WeakReference(value)

    @PublishedApi
    internal actual inline fun get(): Any? = reference.get()

    actual override fun close() = Unit
}

// Vtables are permanent and shared by all hosts of a shape. Publish immutable
// buckets so foreign COM probes take neither a lock nor a boxed address.
private const val vtableBucketBits = 6
private val managedVtables = AtomicReferenceArray<LongArray?>(1 shl vtableBucketBits)

// Only registration can fill a slot. Retire the exact binding before removing
// its registry root, so a concurrent read cannot reinstall an old owner.
private const val primaryBits = 10
private val primaryBindings = AtomicReferenceArray<ManagedComInboundBinding?>(1 shl primaryBits)

private fun primaryIndex(word: Long): Int =
    (rcwIdentityHash(word) ushr (Long.SIZE_BITS - primaryBits)).toInt()

private fun primaryBinding(word: Long): ManagedComInboundBinding? =
    primaryBindings[primaryIndex(word)]?.takeIf { it.platformHandle.value == word }

private fun vtableBucket(word: Long): Int =
    (rcwIdentityHash(word) ushr (Long.SIZE_BITS - vtableBucketBits)).toInt()

internal actual fun platformRegisterManagedVtable(pointer: RawAddress) {
    val index = vtableBucket(pointer.value)
    while (true) {
        val current = managedVtables[index]
        val updated = if (current == null) longArrayOf(pointer.value) else current + pointer.value
        if (managedVtables.compareAndSet(index, current, updated)) return
    }
}

internal actual fun platformCreateManagedComInboundBindingHandle(
    binding: ManagedComInboundBinding,
    canonicalObjectMemory: RawAddress,
): RawAddress = canonicalObjectMemory.also {
    managedComInboundBindings[it.value] = binding
    primaryBindings.set(primaryIndex(it.value), binding)
}

internal actual fun platformDisposeManagedComInboundBindingHandle(
    binding: ManagedComInboundBinding,
    platformHandle: RawAddress,
) {
    binding.weakReference?.close()
    primaryBindings.compareAndSet(primaryIndex(platformHandle.value), binding, null)
    managedComInboundBindings.remove(platformHandle.value, binding)
}

internal actual fun platformManagedComBaseTrustEntry(): RawAddress =
    allocateWin64ExecutableCode(buildManagedComBaseTrustStub(), "the managed COM BaseTrust entry")

internal actual fun platformManagedComPointerMethodEntry(index: Int, signature: ComMethodSignature): RawAddress = RawAddress.Null

internal actual fun platformIndirectStructDelegateEntry(signature: ComMethodSignature): RawAddress = RawAddress.Null

internal actual fun platformCreateInspectableQueryInterfaceCallback(): NativeCallbackHandle =
    ComAbiInteropBridge.createRawWordComMethodCallback(IUnknownVftbl.QueryInterface) {
            thisWord, interfaceIdWord, resultWord, _, _, _, _ ->
        when {
            thisWord == 0L || interfaceIdWord == 0L || resultWord == 0L -> KnownHResults.E_POINTER.value
            FeatureSwitches.traceCcw -> WinRTInspectableComObject.invokeQueryInterfaceCallback(
                thisPointer = RawAddress(thisWord),
                interfaceIdPointer = RawAddress(interfaceIdWord),
                resultPointer = RawAddress(resultWord),
            )
            // A tracker taking its first COM owner needs a root transition even
            // for a local hit. Match the IID without allocating a Guid for it.
            else -> PlatformAbi.readGuidWords(RawAddress(interfaceIdWord)) { low, high ->
                WinRTInspectableComObject.invokeQueryInterfaceCallbackByAbiWords(
                    thisPointer = RawAddress(thisWord),
                    interfaceIdLowBits = low,
                    interfaceIdHighBits = high,
                    resultPointer = RawAddress(resultWord),
                )
            }
        }
    }.withManagedComFastPath(
        description = "the JVM managed COM QueryInterface stub",
        buildCode = ::buildManagedComQueryInterfaceStub,
    )

internal actual fun platformCreateInspectableAddRefCallback(): NativeCallbackHandle =
    ComAbiInteropBridge.createRawWordComMethodCallback(IUnknownVftbl.AddRef) { thisWord, _, _, _, _, _, _ ->
        WinRTInspectableComObject.invokeAddRefCallback(RawAddress(thisWord))
    }.withManagedComFastPath(
        description = "the JVM managed COM AddRef stub",
        buildCode = { fallbackAddress ->
            buildManagedComReferenceCountStub(
                minimumCurrentCount = managedComAddRefFastPathMinimumCount,
                delta = 1,
                fallbackAddress = fallbackAddress,
            )
        },
    )

internal actual fun platformCreateInspectableReleaseCallback(): NativeCallbackHandle =
    ComAbiInteropBridge.createRawWordComMethodCallback(IUnknownVftbl.Release) { thisWord, _, _, _, _, _, _ ->
        WinRTInspectableComObject.invokeReleaseCallback(RawAddress(thisWord))
    }.withManagedComFastPath(
        description = "the JVM managed COM Release stub",
        buildCode = { fallbackAddress ->
            buildManagedComReferenceCountStub(
                minimumCurrentCount = managedComReleaseFastPathMinimumCount,
                delta = -1,
                fallbackAddress = fallbackAddress,
            )
        },
    )

@PublishedApi
internal actual inline fun platformWinRTProjectionInboundBinding(
    thisWord: Long,
): ManagedComInboundBinding? {
    if (thisWord == 0L) return null
    registeredManagedBinding(thisWord)?.let { return it }
    val canonicalObjectWord = PlatformAbi.readPointerAt(
        RawAddress(thisWord),
        managedComInboundBindingSlot,
    ).value
    return if (canonicalObjectWord == 0L) null else registeredManagedBinding(canonicalObjectWord)
}

internal actual inline fun platformReadRegisteredManagedValue(thisWord: Long, unregistered: () -> Any?): Any? {
    val binding = platformTryWinRTProjectionInboundBinding(thisWord) ?: return unregistered()
    return binding.get()
}

@OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
internal actual fun platformTryWinRTProjectionInboundBinding(thisWord: Long): ManagedComInboundBinding? {
    if (thisWord == 0L) return null
    val hot = managedComInboundHotEntry.load()
    if (hot != null && hot.containsInterfacePointer(thisWord)) return hot
    primaryBinding(thisWord)?.let { return it }
    val objectMemory = RawAddress(thisWord).asMemorySegment()
    val vtable = objectMemory.get(ValueLayout.JAVA_LONG, 0)
    if (managedVtables[vtableBucket(vtable)]?.contains(vtable) != true) return null
    // Primary and secondary records both point to the one registered owner.
    // Only read this private word after proving the object's vtable is ours.
    val canonicalObjectWord = objectMemory.getAtIndex(ValueLayout.JAVA_LONG, managedComInboundBindingSlot.toLong())
    return if (canonicalObjectWord == 0L) null else registeredManagedBinding(canonicalObjectWord)
}

@PublishedApi
internal fun registeredManagedBinding(word: Long): ManagedComInboundBinding? =
    primaryBinding(word) ?: managedComInboundBindings[word]

@PublishedApi
internal val managedComInboundBindings = ConcurrentHashMap<Long, ManagedComInboundBinding>()

private fun NativeCallbackHandle.withManagedComFastPath(
    description: String,
    buildCode: (Long) -> ByteArray,
): NativeCallbackHandle =
    try {
        NativeCallbackHandle(
            pointer = allocateWin64ExecutableCode(
                code = buildCode(pointer.value),
                description = description,
            ),
            onClose = ::close,
        )
    } catch (failure: Throwable) {
        close()
        throw failure
    }

@PublishedApi
internal actual fun platformWinRTProjectionInboundManagedValue(thisWord: Long): Any? =
    winRTProjectionInboundBinding(thisWord)?.get()
