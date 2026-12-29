@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_call_context_callback
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.get
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlin.time.TimeSource

private val apartmentClockOrigin = TimeSource.Monotonic.markNow()

internal actual fun apartmentTimeNanos(): Long = apartmentClockOrigin.elapsedNow().inWholeNanoseconds

internal actual fun dispatchForeignContextCallbackResult(reference: ContextCallbackReference, action: () -> Unit): Int {
    // IContextCallback is synchronous. Only the action crosses the GC boundary;
    // the native call frame and its stable handle remain valid through reentry.
    val pinned = StableRef.create(action)
    return try {
        tryDispatchContextCallback {
            reference.comPtr.withCallPointer { pointer ->
                val iid = IID.ICallbackWithNoReentrancyToApplicationSTA
                kotlin_winrt_call_context_callback(
                    pointer.value.toULong(), nativeVtableEntryWord(pointer, 3).toULong(),
                    staticCFunction(::invokeNativeContextCallback).rawValue.toLong().toULong(),
                    pinned.asCPointer().rawValue.toLong().toULong(), iid.abiLowBits.toULong(), iid.abiHighBits.toULong(),
                )
            }
        }
    } finally {
        pinned.dispose()
    }
}

private fun invokeNativeContextCallback(data: COpaquePointer?): Int {
    val handle = data?.reinterpret<COpaquePointerVar>()?.get(1) ?: return KnownHResults.E_POINTER.value
    return invokeContextCallbackAction(handle.asStableRef<() -> Unit>().get())
}
