@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.rawValue

// CsWinRT's ABI marshallers preserve pointer bits directly. Testing the pointer
// before reading rawValue avoids a nullable NativePtr: its safe-call chain boxes
// on Kotlin/Native, allocating even for ordinary non-null pointer loads/results.
@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun COpaquePointer?.asRawAddress(): RawAddress =
    if (this == null) RawAddress(0L) else RawAddress(rawValue.toLong())
