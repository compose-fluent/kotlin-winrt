@file:OptIn(kotlin.native.internal.InternalForKotlinNative::class)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlin.native.internal.GCUnsafeCall

// Like C++/WinRT implements_delegate, the concrete entry already proves where
// its capture lives. These loads touch only immutable, owned native bytes:
// no managed references, callbacks, allocation, blocking, or COM calls.
@PublishedApi
@GCUnsafeCall("kotlin_winrt_read_native_capture_payload")
internal actual external fun platformReadNativeCapturePayload(thisWord: Long): Long

internal actual fun platformNativeCaptureReturnEntry(fallback: RawAddress, byteWidth: Int): RawAddress =
    RawAddress(nativeCaptureReturnEntry(byteWidth))

// Cold lookup of a static native function pointer; no managed state or callbacks.
@GCUnsafeCall("kotlin_winrt_native_capture_return_entry")
private external fun nativeCaptureReturnEntry(byteWidth: Int): Long
