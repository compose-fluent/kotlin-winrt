package io.github.composefluent.winrt.runtime

@WinRTCallerOwnedResult
@InternalWinRTApi
data class WinRTComposableFactoryResult(
    val inner: RawComPtr,
    val instance: RawComPtr,
)
