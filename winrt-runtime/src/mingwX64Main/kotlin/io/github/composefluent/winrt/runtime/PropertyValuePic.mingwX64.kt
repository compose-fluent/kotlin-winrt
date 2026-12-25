@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_property_read

internal actual fun propertyRead(receiver: RawAddress, slot: Int, kind: Int, storage: RawAddress): Int =
    kotlin_winrt_property_read(receiver.value.toULong(), slot, kind, storage.value.toULong())
