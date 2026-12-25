@file:OptIn(
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
    kotlin.experimental.ExperimentalNativeApi::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.COpaque
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.rawValue
import kotlin.native.internal.NativePtr
import kotlin.native.internal.GCUnsafeCall
import kotlin.native.internal.ref.createUnretainedExternalRCRef
import kotlin.native.internal.ref.dereferenceExternalRCRefOrNull
import kotlin.native.internal.ref.disposeExternalRCRef

@PublishedApi
internal actual class PlatformManagedComInboundWeakReference private constructor(
    @PublishedApi internal var reference: NativePtr,
) : AutoCloseable {
    actual constructor(value: Any) : this(createUnretainedExternalRCRef(value))

    internal companion object {
        // The compact allocation keeps the handle live until its ABI storage is retired.
        internal fun borrowCompactTarget(reference: NativePtr): PlatformManagedComInboundWeakReference =
            PlatformManagedComInboundWeakReference(reference)
    }

    @PublishedApi
    internal actual inline fun get(): Any? = dereferenceExternalRCRefOrNull(reference)

    actual override fun close() {
        val current = reference
        reference = NativePtr.NULL
        disposeExternalRCRef(current)
    }
}

// nativeOwnerKind already identifies the producer layout at the ABI boundary.
internal actual fun platformRegisterManagedVtable(pointer: RawAddress) = Unit

internal actual fun platformCreateManagedComInboundBindingHandle(
    binding: ManagedComInboundBinding,
    @Suppress("UNUSED_PARAMETER") canonicalObjectMemory: RawAddress,
): RawAddress {
    val handle = binding.host.hostOwnedMemory as NativeManagedComHostMemory
    handle.binding = binding
    return RawAddress(handle.reference.asCPointer().rawValue.toLong())
}

internal actual fun platformDisposeManagedComInboundBindingHandle(
    binding: ManagedComInboundBinding,
    @Suppress("UNUSED_PARAMETER") platformHandle: RawAddress,
) {
    // The final owner still has the ABI block. Drop its strong target before
    // releasing that block, even when the final release runs on another thread.
    val storage = binding.host.hostOwnedMemory as NativeManagedComHostMemory
    val weak = binding.weakReference
    if (storage is AdoptedCompactManagedOwnerMemory) weak?.reference = NativePtr.NULL
    else weak?.close()
    storage.binding = null
}

internal actual fun platformCreateInspectableQueryInterfaceCallback(): NativeCallbackHandle =
    NativeCallbackHandle(
        pointer = Win64ManagedComIUnknownCallbacks.queryInterface,
        onClose = {},
    )

internal actual fun platformCreateInspectableAddRefCallback(): NativeCallbackHandle =
    NativeCallbackHandle(
        pointer = Win64ManagedComIUnknownCallbacks.addRef,
        onClose = {},
    )

internal actual fun platformCreateInspectableReleaseCallback(): NativeCallbackHandle =
    NativeCallbackHandle(
        pointer = Win64ManagedComIUnknownCallbacks.release,
        onClose = {},
    )

@PublishedApi
internal actual inline fun platformWinRTProjectionInboundBinding(
    thisWord: Long,
): ManagedComInboundBinding? {
    if (thisWord == 0L) return null
    val slot = thisWord + managedComInboundBindingSlot * Long.SIZE_BYTES
    if (slot == 0L) return null
    val bindingReference = readNativeWord(slot)
    return if (bindingReference == 0L) nativeOwnerInboundBinding(thisWord)
    else managedBindingFromHandle(bindingReference)
}

@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun managedBindingFromHandle(reference: Long): ManagedComInboundBinding? =
    reference.toNativeCPointer<COpaque>()?.asStableRef<NativeManagedComHostMemory>()?.get()?.binding

internal actual fun platformTryWinRTProjectionInboundBinding(thisWord: Long): ManagedComInboundBinding? =
    readRegisteredInbound(thisWord, ::compactManagedOwnerInboundBinding) { it }

internal actual inline fun platformReadRegisteredManagedValue(thisWord: Long, unregistered: () -> Any?): Any? =
    readRegisteredInbound(thisWord, ::knownCompactManagedOwnerValue) { binding ->
        if (binding == null) unregistered() else binding.get()
    }

private inline fun <T> readRegisteredInbound(
    thisWord: Long,
    fromCompact: (Long) -> T,
    fromBinding: (ManagedComInboundBinding?) -> T,
): T {
    val kind = nativeOwnerKind(thisWord)
    // Emit the binding read and external alias fallback once. A compact
    // owner's result is final, even if it no longer has a managed value.
    val binding = if (kind == 3) {
        platformWinRTProjectionInboundBinding(thisWord)
    } else {
        readNativeOwner(thisWord, kind, { return fromCompact(it) }) { it }
    }
    return fromBinding(binding)
}

// C++/WinRT get_self uses its statically known producer layout. For an arbitrary
// COM pointer, prove our layout once before touching private words. Keep this
// dispatcher in the stateless binding file: the scalar-capture file owns a TLS
// cache whose initialization must not run when probing ordinary foreign objects.
@PublishedApi
internal inline fun nativeOwnerInboundBinding(address: Long): ManagedComInboundBinding? =
    readNativeOwner(address, nativeOwnerKind(address), ::compactManagedOwnerInboundBinding) { it }

@PublishedApi
internal inline fun <T> readNativeOwner(
    address: Long,
    kind: Int,
    fromCompact: (Long) -> T,
    fromBinding: (ManagedComInboundBinding?) -> T,
): T =
    when (kind) {
        1 -> fromBinding(promoteNativeCapture(address))
        2 -> fromCompact(address)
        else -> fromBinding(null)
    }

// Native storage reads only. Promotion/retain/release keep normal interop:
// those operations can enter Kotlin or participate in GC.
@GCUnsafeCall("kotlin_winrt_native_owner_kind")
@PublishedApi
internal external fun nativeOwnerKind(address: Long): Int

@PublishedApi
internal actual inline fun platformWinRTProjectionInboundManagedValue(thisWord: Long): Any? {
    if (thisWord == 0L) return null
    val hot = managedComInboundHotEntry.load()
    if (hot != null && hot.containsInterfacePointer(thisWord)) return hot.get()

    // Generated methods need the target, not weak/tracker/metadata host state.
    // Full hosts retain the existing published binding and hot-entry behavior.
    val slot = thisWord + managedComInboundBindingSlot * Long.SIZE_BYTES
    if (slot == 0L) throw NullPointerException()
    val bindingReference = readNativeWord(slot)
    val binding = if (bindingReference != 0L) {
        managedBindingFromHandle(bindingReference)
    } else {
        compactManagedOwnerTarget(thisWord)?.let { return it }
        // Promotion may have attached a full host during target resolution.
        platformWinRTProjectionInboundBinding(thisWord)
    } ?: return null
    return if (binding.publishHotEntry()) binding.get() else null
}

internal actual fun ComObjectReference.readWeakReferencePointer(): RawAddress = readWeakReferenceViaQuery()
internal actual const val managedComQueryInterfaceTableHeaderWordCount = 4
internal actual val managedComFallbacks: Long get() = 0L
