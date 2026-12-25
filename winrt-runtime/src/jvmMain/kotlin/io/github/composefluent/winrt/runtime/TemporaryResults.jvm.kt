package io.github.composefluent.winrt.runtime

internal actual fun readOwnedVectorSize(pointer: RawAddress): UInt = try {
    readScalarGetterBits(pointer, WinRTCollectionSlots.VectorSize).toUInt()
} finally {
    WinRTPlatformApi.releaseRaw(pointer)
}

internal actual inline fun <T : Any> consumeAgileAsyncIfCompleted(
    active: RawComPtr,
    scalar: Boolean,
    resultsSlot: Int,
    checkCancellation: () -> Unit,
    decode: (Long) -> T,
    fallback: (RawComPtr) -> T,
    incomplete: (WinRTAsyncStatus?) -> Unit,
): T? {
    if (JvmNativeBridge.isAvailable) {
        acquireNativeStructScratchFrame(16, 8).use { frame ->
            val hr = JvmNativeBridge.tryCompleted(active.value, resultsSlot, if (scalar) 1 else 0, frame.pointer.value)
            val status = WinRTAsyncStatus.fromAbi(frame.readPointerAt(8).value.toInt())
            if (status == WinRTAsyncStatus.Completed) return consumeCompletedAsync(checkCancellation) {
                WinRTPlatformApi.checkSucceededRaw(hr)
                decode(frame.readInt64Carrier())
            }
            WinRTPlatformApi.checkSucceededRaw(hr)
            incomplete(status)
            return null
        }
    }
    val status = WinRTValueBoxing.withQueriedInterface(active.asRawAddress(), WinRTAsyncInterfaceIds.IAsyncInfo) {
        WinRTAsyncStatus.fromAbi(readScalarGetterBits(it, WinRTAsyncInfoVftblSlots.Status).toInt())
    }
    if (status == WinRTAsyncStatus.Completed) return consumeCompletedAsync(checkCancellation) { fallback(active) }
    incomplete(status)
    return null
}
