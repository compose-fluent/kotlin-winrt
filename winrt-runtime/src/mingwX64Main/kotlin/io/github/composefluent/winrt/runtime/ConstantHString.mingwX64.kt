package io.github.composefluent.winrt.runtime

internal actual fun createConstantString(value: String): Pair<Any, RawAddress> {
    val owner = PlatformAbi.allocateBytesOwned(hStringHeaderSizeBytes + (value.length + 1L) * 2, 8)
    try {
        owner.writeTerminatedUtf16(hStringHeaderSizeBytes, value)
        owner.writeInt64(0, (value.length.toLong() shl 32) or hStringReferenceFlag.toLong())
        owner.writePointer(hStringBufferOffsetBytes, RawAddress(owner.pointer.value + hStringHeaderSizeBytes))
        return owner to owner.pointer
    } catch (failure: Throwable) {
        owner.close()
        throw failure
    }
}
