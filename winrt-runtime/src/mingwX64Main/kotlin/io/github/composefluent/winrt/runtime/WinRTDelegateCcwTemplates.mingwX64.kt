@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_full_ccw_delegate_value_entry
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.staticCFunction

internal actual fun platformCreateDelegateReferenceValueCallback(): NativeCallbackHandle =
    NativeCallbackHandle(
        pointer = RawAddress(
            kotlin_winrt_full_ccw_delegate_value_entry(staticCFunction(::nativeDelegateReferenceValue).rawValue.toLong()),
        ),
        onClose = {},
    )

private fun nativeDelegateReferenceValue(thisPointer: COpaquePointer?, resultPointer: COpaquePointer?): Int =
    invokeDelegateReferenceValueCallback(thisPointer.asRawAddress(), resultPointer.asRawAddress())
