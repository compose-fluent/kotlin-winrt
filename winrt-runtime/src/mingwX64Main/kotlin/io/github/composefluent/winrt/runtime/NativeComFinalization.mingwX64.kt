@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlin.native.internal.GCUnsafeCall
import kotlin.native.internal.NativePtr
import kotlin.native.internal.ref.createRetainedExternalRCRef
import kotlin.native.ref.createCleaner

// Keep Kotlin/Native's standard Cleaner type and finalizer queue.
// Ordinary agile COM owners carry native pointer actions without retained roots.
// Complex ownership retains its existing managed state directly as the action,
// avoiding the extra Function0 capture made by the standard library helper.
// This private binding matches Kotlin/Native 2.4 and 2.5 Cleaner.kt/Cleaner.cpp. Verify
// the layout once using a real stdlib instance, without calling a private Kotlin
// constructor (which cannot be referenced across serialized klibs).
internal val comPtrCleanerType = nativeComCleanerType(createCleaner(Unit) {}).also {
    check(it != nativeAddressBits(0L)) { "Unsupported Kotlin/Native Cleaner layout" }
}

@GCUnsafeCall("kotlin_winrt_com_cleaner_type")
private external fun nativeComCleanerType(prototype: Any): NativePtr

// AllocInstance is the managed runtime allocation entry, not a foreign call.
// The native implementation writes the result into the caller's GC return slot
// before initializing its untraced action handle. The action is already retained.
@GCUnsafeCall("kotlin_winrt_create_com_cleaner")
private external fun nativeCreateComCleaner(type: NativePtr, action: NativePtr): Any

// The pinned runtime declares AllocInstance RUNTIME_NOTHROW. Resolve the type
// before retaining the action, then transfer that handle directly to the Cleaner.
internal fun createNativeComCleanupRegistration(action: () -> Unit): Any =
    nativeCreateComCleaner(comPtrCleanerType, createRetainedExternalRCRef(action))

// Each GC notification needs its own Cleaner, but successive notifications can
// retain the same action. Keep the exception boundary used by stdlib createCleaner.
internal abstract class NativePostGcAction : () -> Unit {
    @RetainNativeEntry @NoNativeInline
    fun schedule() {
        createNativeComCleanupRegistration(this)
    }

    final override fun invoke() {
        try {
            afterCollection()
        } catch (_: Throwable) {
            // Exceptions from a Cleaner action must not escape its worker.
        }
    }

    protected abstract fun afterCollection()
}

internal fun createNativeAgilePointerRegistration(pointer: RawAddress): Any =
    newAgilePointerCleaner(comPtrCleanerType, pointer)

internal fun createNativeComPtrCleaner(support: RawComObjectReferenceSupport): Any =
    if (support.canRegisterPointerCleaner) {
        support.createPointerCleaner(comPtrCleanerType, support.pointer.asRawAddress())
    } else {
        createNativeComCleanupRegistration(support)
    }

@RetainNativeEntry @NoNativeInline
internal actual fun marshalBorrowedProjectionReference(reference: ComObjectReference): WinRTProjectionMarshaler {
    if (!reference.comPtr.canFinalizeOwnedPointer) return WinRTProjectionMarshaler.borrowed(reference)

    // C++/WinRT copies an interface owner with AddRef. This parameter can expose
    // only the ABI address and close, so its independent reference needs no RCW.
    val pointer = reference.acquireOwnedPointer().asRawAddress()
    try {
        return AgileParameterMarshaler(pointer, comPtrCleanerType)
    } catch (failure: Throwable) {
        WinRTPlatformApi.releaseRaw(pointer)
        throw failure
    }
}
