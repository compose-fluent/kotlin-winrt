@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_activate_int32

internal actual fun activateInt32(
    active: RawComPtr, low: Long, high: Long, create: Int, base: Int, slot: Int, storage: RawAddress,
): Int = kotlin_winrt_activate_int32(active.value.toULong(), low.toULong(), high.toULong(),
    create, base, slot, storage.value.toULong())
