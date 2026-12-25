package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout

internal actual fun createConstantString(value: String): Pair<Any, RawAddress> {
    val segment = Arena.ofAuto().allocate(hStringHeaderSizeBytes + (value.length + 1L) * 2, 8)
    segment.set(ValueLayout.JAVA_INT, 0L, hStringReferenceFlag)
    segment.set(ValueLayout.JAVA_INT, hStringLengthOffsetBytes, value.length)
    segment.set(ValueLayout.ADDRESS, hStringBufferOffsetBytes, segment.asSlice(hStringHeaderSizeBytes))
    for (i in value.indices) segment.set(ValueLayout.JAVA_CHAR, hStringHeaderSizeBytes + i * 2L, value[i])
    return segment to RawAddress(segment.address())
}
