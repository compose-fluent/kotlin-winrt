package io.github.composefluent.winrt.runtime

/** One owned ABI reference; only compiler-proven static scalar captures take the native path. */
internal expect fun acquireOwnedNativeCapture(factory: WinRTNativeCaptureFactory, bits: Long): RawAddress

internal expect fun createOwnedNativeCaptureReference(
    factory: WinRTNativeCaptureFactory, bits: Long,
): WinRTDelegateReference

internal expect fun releaseOwnedNativeCapture(pointer: RawAddress)

/** Opaque platform ownership for an immutable native capture type. */
internal expect class NativeCaptureTemplate
