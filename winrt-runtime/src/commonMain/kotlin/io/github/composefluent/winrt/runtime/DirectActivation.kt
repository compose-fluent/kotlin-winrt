package io.github.composefluent.winrt.runtime

/** The factory is retained by the generated projection. No wrapper for the new object escapes. */
@PublishedApi
internal fun activateAndReadInt32(
    factory: IUnknownReference, low: Long, high: Long, create: Int, base: Int, slot: Int,
): Int = factory.withLeasedPointer { active ->
    acquireNativeStructScratchFrame(32, 8).use { frame ->
        try {
            val hr = activateInt32(active, low, high, create, base, slot, frame.pointer)
            WinRTPlatformApi.checkSucceededRaw(hr)
        } catch (failure: Throwable) {
            for (i in 3 downTo 1) {
                val pointer = frame.readPointerAt(i * 8L)
                if (pointer.value != 0L) failure.attemptRelease { WinRTPlatformApi.releaseRaw(pointer) }
            }
            throw failure
        }
        frame.readInt32Carrier()
    }
}

internal expect fun activateInt32(
    active: RawComPtr, low: Long, high: Long, create: Int, base: Int, slot: Int, storage: RawAddress,
): Int
