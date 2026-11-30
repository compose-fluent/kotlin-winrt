@file:OptIn(kotlin.native.internal.InternalForKotlinNative::class)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlin.native.internal.GCUnsafeCall

internal actual fun platformNumericReferenceEntry(width: Int): RawAddress =
    RawAddress(numericReferenceEntry(width))

// Reads only a process-lifetime function address. The entry itself runs on the native caller.
@GCUnsafeCall("kotlin_winrt_numeric_reference_entry")
private external fun numericReferenceEntry(width: Int): Long
