@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.posix.memcpy

internal actual fun copyBufferBytesToArray(source: RawAddress, destination: ByteArray, offset: Int, count: Int) {
    destination.usePinned { memcpy(it.addressOf(offset), source.asCPointer<ByteVar>(), count.toULong()) }
}

internal actual fun copyArrayToBufferBytes(source: ByteArray, offset: Int, destination: RawAddress, count: Int) {
    source.usePinned { memcpy(destination.asCPointer<ByteVar>(), it.addressOf(offset), count.toULong()) }
}
