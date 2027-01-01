package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.WinRTJvmFfmDowncallHandles.ALL_MEMORY
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout

internal actual fun copyBufferBytesToArray(source: RawAddress, destination: ByteArray, offset: Int, count: Int) {
    MemorySegment.copy(ALL_MEMORY, ValueLayout.JAVA_BYTE, source.value, destination, offset, count)
}

internal actual fun copyArrayToBufferBytes(source: ByteArray, offset: Int, destination: RawAddress, count: Int) {
    MemorySegment.copy(source, offset, ALL_MEMORY, ValueLayout.JAVA_BYTE, destination.value, count)
}
