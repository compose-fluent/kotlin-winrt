package io.github.composefluent.winrt.runtime

// JVM preserves the same ownership contract through its existing FFM host.
internal actual fun acquireOwnedNativeCapture(factory: WinRTNativeCaptureFactory, bits: Long): RawAddress =
    ProjectedDelegateCcwCache.acquireNativeCaptureCallReference(factory, bits).initialPrimaryReference()

internal actual fun createOwnedNativeCaptureReference(
    factory: WinRTNativeCaptureFactory, bits: Long,
): WinRTDelegateReference = factory.createHostedReference(bits)

internal actual fun releaseOwnedNativeCapture(pointer: RawAddress) {
    WinRTPlatformApi.releaseRaw(pointer)
}

// JVM does not create native type metadata; the shared cache remains empty.
internal actual class NativeCaptureTemplate
