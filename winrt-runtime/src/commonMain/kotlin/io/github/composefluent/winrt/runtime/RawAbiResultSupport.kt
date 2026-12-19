package io.github.composefluent.winrt.runtime

internal object RawAbiResultSupport {
    inline fun int32Result(
        invoke: (RawAddress) -> Int,
    ): Int =
        acquireNativeScalarScratchFrame().use { frame ->
            val hResult = invoke(frame.pointer)
            WinRTPlatformApi.checkSucceededRaw(hResult)
            return frame.readInt32()
        }

    inline fun uint32Result(
        invoke: (RawAddress) -> Int,
    ): UInt = int32Result(invoke).toUInt()

    inline fun booleanResult(
        invoke: (RawAddress) -> Int,
    ): Boolean =
        acquireNativeScalarScratchFrame().use { frame ->
            val hResult = invoke(frame.pointer)
            WinRTPlatformApi.checkSucceededRaw(hResult)
            return frame.readInt8().toInt() != 0
        }

    inline fun doubleResult(
        invoke: (RawAddress) -> Int,
    ): Double =
        acquireNativeScalarScratchFrame().use { frame ->
            val hResult = invoke(frame.pointer)
            WinRTPlatformApi.checkSucceededRaw(hResult)
            return frame.readDouble()
        }
}
