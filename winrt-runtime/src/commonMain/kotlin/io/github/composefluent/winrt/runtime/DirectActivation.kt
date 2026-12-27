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

/** Transfer exactly one reference to the scoped caller. Even a broken factory
 * that fills the out parameter on failure must not leak it. */
private fun checkedActivation(hr: Int, result: RawAddress): RawAddress {
    if (hr < 0) {
        try {
            WinRTPlatformApi.checkSucceededRaw(hr)
        } finally {
            winRTReleaseActivation(result)
        }
    }
    if (result.value == 0L) WinRTPlatformApi.checkSucceededRaw(KnownHResults.E_POINTER.value)
    return result
}

/** Called by generated single-HSTRING factory entries across projection modules. */
@InternalWinRTApi
fun winRTActivateRawString(factory: IUnknownReference, slot: Int, value: String): RawAddress =
    factory.withLeasedPointer { active ->
        winRTDirectInvokeHStringPointerResult(active, slot, value) { hr, result -> checkedActivation(hr, result) }
    }

@PublishedApi
internal fun winRTActivateRawInspectable(factory: IUnknownReference): RawAddress =
    factory.withLeasedPointer { active ->
        withVtablePointerResult(active, 6) { hr, result -> checkedActivation(hr, result) }
    }

@PublishedApi
internal fun winRTActivateRawDefaultInterface(factory: IUnknownReference, low: Long, high: Long): RawAddress {
    val instance = winRTActivateRawInspectable(factory)
    try {
        acquireNativeStructScratchFrame(24, 8).use { frame ->
            PlatformAbi.writeInt64(frame.pointer, low)
            PlatformAbi.writeInt64(PlatformAbi.slice(frame.pointer, 8, 8), high)
            val out = PlatformAbi.slice(frame.pointer, 16, 8)
            val hr = winRTDirectInvokeHResultAddressAddress(instance.asRawComPtr(),
                IUnknownVftblSlots.QueryInterface, frame.pointer, out)
            return checkedActivation(hr, frame.readPointerAt(16))
        }
    } finally {
        winRTReleaseActivation(instance)
    }
}

@PublishedApi
internal fun winRTInvokeObjectRawPointerSetter(receiver: WinRTObjectBase<*>, slot: Int, value: RawAddress) {
    receiver.withLeasedObjectPointer { active ->
        WinRTPlatformApi.checkSucceededRaw(winRTDirectInvokeHResultAddress(active, slot, value))
    }
}

@PublishedApi
internal fun winRTReleaseActivation(value: RawAddress) {
    if (value.value != 0L) WinRTPlatformApi.releaseRaw(value)
}
