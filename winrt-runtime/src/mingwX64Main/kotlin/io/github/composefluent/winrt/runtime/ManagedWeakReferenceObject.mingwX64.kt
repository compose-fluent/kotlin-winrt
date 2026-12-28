@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.native.internal.InternalForKotlinNative::class, kotlin.experimental.ExperimentalNativeApi::class)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_compact_weak_resolve_live
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_managed_owner_is_event
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_release_weak_cache_owner
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.staticCFunction
import kotlin.native.internal.GCUnsafeCall
import kotlin.native.internal.ref.createUnretainedExternalRCRef
import kotlin.native.internal.ref.dereferenceExternalRCRefOrNull
import kotlin.native.internal.ref.disposeExternalRCRef

// IUnknown manipulates the native count. Only IWeakReference::Resolve needs
// to recover a managed target and project its requested interface.
internal object WeakObjectAbi {
    val vtable = initializeWeakType(
        staticCFunction(::weakObjectResolve).rawValue.toLong(),
        IID.IUnknown.abiLowBits, IID.IUnknown.abiHighBits,
        IID.IWeakReference.abiLowBits, IID.IWeakReference.abiHighBits,
    )
}

@GCUnsafeCall("kotlin_winrt_initialize_weak_type")
private external fun initializeWeakType(resolve: Long, unknownLow: Long, unknownHigh: Long, weakLow: Long, weakHigh: Long): Long

@GCUnsafeCall("kotlin_winrt_create_weak_object")
private external fun allocateWeakObject(type: Long, targetHandle: Long, cached: Int): Long

@GCUnsafeCall("kotlin_winrt_try_acquire_idle_weak_object")
private external fun tryAcquireIdleWeakObject(pointer: Long): Int

@GCUnsafeCall("kotlin_winrt_weak_object_target")
internal external fun managedWeakObjectTarget(receiver: Long): Long

// IWeakReferenceSource has a fixed receiver and one out pointer. Its shared
// vtable can call this entry directly without a dynamic callback context.
internal actual val managedWeakReferenceSourceEntryPoint: RawAddress
    get() = RawAddress(staticCFunction(::invokeGetWeakReference).rawValue.toLong())

private fun invokeGetWeakReference(receiver: Long, out: Long): Int = try {
    getManagedWeakReferenceAtAbi(receiver, out)
} catch (error: Throwable) {
    winRTProjectionInboundFailure(error)
}

internal actual fun createManagedWeakReferencePointer(target: Any): RawAddress {
    val reused = ComWrappersSupport.tryAcquireReusableWeakReference(target, ::NativeWeakReferenceSlot)
    return if (reused != RawAddress.Null) reused else newWeakObject(target, cached = false)
}

private class NativeWeakReferenceSlot(target: Any) : ManagedWeakReferenceSlot {
    private val pointer = newWeakObject(target, cached = true)

    override fun tryAcquire(): RawAddress =
        if (tryAcquireIdleWeakObject(pointer.value) != 0) pointer else RawAddress.Null

    override fun close() = kotlin_winrt_release_weak_cache_owner(pointer.value)
}

private fun newWeakObject(target: Any, cached: Boolean): RawAddress {
    val type = WeakObjectAbi.vtable
    val handle = createUnretainedExternalRCRef(target)
    val pointer = allocateWeakObject(type, handle.toLong(), if (cached) 1 else 0)
    if (pointer == 0L) {
        disposeExternalRCRef(handle)
        throw OutOfMemoryError("Cannot allocate a native WinRT weak reference.")
    }
    return RawAddress(pointer)
}

// The compact source vtable checks the output and serves its cached record in
// native code. Overlapping calls and retired sources need an independent weak handle.
internal fun createCompactOwnerWeakReference(receiver: Long, out: Long): Int {
    return try {
        // Weak resolution of a private event must return the registered ABI
        // identity. Adopt this allocation before issuing a weak reference.
        val target = if (kotlin_winrt_managed_owner_is_event(receiver) != 0) {
            compactManagedOwnerInboundBinding(receiver)?.host
        } else compactManagedOwnerTarget(receiver)
        if (target == null) return KnownHResults.E_POINTER.value
        PlatformAbi.writePointer(RawAddress(out), newWeakObject(target, cached = false))
        KnownHResults.S_OK.value
    } catch (error: Throwable) {
        winRTProjectionInboundFailure(error)
    }
}

private fun weakObjectResolve(receiver: Long, iid: Long, output: Long): Int {
    return try {
        if (output == 0L) return KnownHResults.E_POINTER.value
        PlatformAbi.writePointer(RawAddress(output), RawAddress.Null)
        if (iid == 0L || receiver == 0L) return KnownHResults.E_POINTER.value
        val live = dereferenceExternalRCRefOrNull(nativeAddressBits(managedWeakObjectTarget(receiver)))
            ?: return KnownHResults.S_OK.value
        if (kotlin_winrt_compact_weak_resolve_live(receiver, iid, output) != 0) {
            winRTKeepAlive(live)
            return KnownHResults.S_OK.value
        }
        InteropRuntimeHooks.resolveWeakReferenceAtAbi(iid, output) { live }
    } catch (error: Throwable) {
        winRTProjectionInboundFailure(error)
    }
}
