@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_query_iunknown_identity

internal actual fun queryComIdentityKey(pointer: RawAddress): Long {
    val result = kotlin_winrt_query_iunknown_identity(pointer.value.toULong())
    val hResult = result.getIntAt(2)
    val identity = result.getLongAt(0)
    if (hResult == KnownHResults.E_NOINTERFACE.value || identity == 0L) return pointer.value
    HResult(hResult).requireSuccess()
    return identity
}
