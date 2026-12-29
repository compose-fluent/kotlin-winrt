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
    if (JvmNativeBridge.isAvailable) {
        val word = PlatformAbi.readPointerAt(platformHandle, managedComInboundBindingSlot).value
        if (word < 0) forgetAdoptedCompactOwner(word)
    }
    binding.weakReference?.close()
    primaryBindings.compareAndSet(primaryIndex(platformHandle.value), binding, null)
    managedComInboundBindings.remove(platformHandle.value, binding)
}

internal actual fun platformManagedComBaseTrustEntry(): RawAddress =
    managedEntry(4).pointer

internal actual fun platformManagedComPointerMethodEntry(index: Int, signature: ComMethodSignature): RawAddress = RawAddress.Null

internal actual fun platformIndirectStructDelegateEntry(signature: ComMethodSignature): RawAddress = RawAddress.Null

internal actual fun platformCreateInspectableQueryInterfaceCallback(): NativeCallbackHandle =
    managedEntry(0)

internal fun fallbackQueryInterface(): NativeCallbackHandle =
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
    }

internal actual fun platformCreateInspectableAddRefCallback(): NativeCallbackHandle =
    managedEntry(1)

internal fun fallbackAddRef(): NativeCallbackHandle =
    ComAbiInteropBridge.createRawWordComMethodCallback(IUnknownVftbl.AddRef) { thisWord, _, _, _, _, _, _ ->
        WinRTInspectableComObject.invokeAddRefCallback(RawAddress(thisWord))
    }

internal actual fun platformCreateInspectableReleaseCallback(): NativeCallbackHandle =
    managedEntry(2)

internal fun fallbackRelease(): NativeCallbackHandle =
    ComAbiInteropBridge.createRawWordComMethodCallback(IUnknownVftbl.Release) { thisWord, _, _, _, _, _, _ ->
        WinRTInspectableComObject.invokeReleaseCallback(RawAddress(thisWord))
    }

@PublishedApi
internal actual inline fun platformWinRTProjectionInboundBinding(
    thisWord: Long,
): ManagedComInboundBinding? {
    return platformTryWinRTProjectionInboundBinding(thisWord)
}

internal actual inline fun platformReadRegisteredManagedValue(thisWord: Long, unregistered: () -> Any?): Any? {
    val word = managedBindingWord(thisWord)
    if (word < 0) return compactValue(word)
    if (word == 0L) return unregistered()
    val binding = registeredManagedBinding(word) ?: return unregistered()
    return binding.get()
}

// Only the first word belongs to arbitrary foreign objects. The vtable itself
// (not its shared DLL prefix) must have been registered by this loader.
internal fun managedBindingWord(thisWord: Long): Long {
    if (thisWord == 0L) return 0
    val objectMemory = WinRTJvmFfmDowncallHandles.ALL_MEMORY
    val vtable = objectMemory.get(ValueLayout.JAVA_LONG, thisWord)
    if (managedVtables[vtableBucket(vtable)]?.contains(vtable) != true) return 0
    return objectMemory.get(ValueLayout.JAVA_LONG, thisWord + managedComInboundBindingSlot.toLong() * 8L)
}

@OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
@PublishedApi
internal actual fun platformTryWinRTProjectionInboundBinding(thisWord: Long): ManagedComInboundBinding? {
    if (thisWord == 0L) return null
    val hot = managedComInboundHotEntry.load()
    if (hot != null && hot.containsInterfacePointer(thisWord)) return hot
    val word = managedBindingWord(thisWord)
    if (word < 0) return compactHostOrNull(thisWord, null)
    return if (word == 0L) null else registeredManagedBinding(word)
}

@PublishedApi
internal fun registeredManagedBinding(word: Long): ManagedComInboundBinding? =
    primaryBinding(word) ?: managedComInboundBindings[word]

@PublishedApi
internal val managedComInboundBindings = ConcurrentHashMap<Long, ManagedComInboundBinding>()

@OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
@PublishedApi
internal actual fun platformWinRTProjectionInboundManagedValue(thisWord: Long): Any? {
    val hot = managedComInboundHotEntry.load()
    if (hot != null && hot.containsInterfacePointer(thisWord)) return hot.get()
    val word = managedBindingWord(thisWord)
    if (word < 0) return compactValue(word)
    if (word == 0L) return null
    val binding = registeredManagedBinding(word) ?: return null
    return if (binding.publishHotEntry()) binding.get() else null
}
