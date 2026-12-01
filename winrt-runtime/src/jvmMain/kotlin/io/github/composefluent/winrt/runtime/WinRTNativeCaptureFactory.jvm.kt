package io.github.composefluent.winrt.runtime

@PublishedApi
internal actual fun platformReadNativeCapturePayload(thisWord: Long): Long {
    val counter = PlatformAbi.readPointerAt(RawAddress(thisWord), managedComReferenceCounterSlot)
    return PlatformAbi.readInt64(RawAddress(counter.value + Long.SIZE_BYTES))
}

// JVM retains its generated callback; only Native selects a raw scalar ABI leaf.
internal actual fun platformNativeCaptureReturnEntry(fallback: RawAddress, byteWidth: Int): RawAddress = fallback
