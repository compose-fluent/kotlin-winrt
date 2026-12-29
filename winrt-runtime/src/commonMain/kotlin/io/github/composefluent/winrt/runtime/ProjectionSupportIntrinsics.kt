package io.github.composefluent.winrt.runtime

@InternalWinRTApi
object WinRTProjectionSupportIntrinsic {
    fun ensureInitialized(): Unit =
        error("WinRTProjectionSupportIntrinsic.ensureInitialized was not lowered by the kotlin-winrt compiler plugin.")
}
