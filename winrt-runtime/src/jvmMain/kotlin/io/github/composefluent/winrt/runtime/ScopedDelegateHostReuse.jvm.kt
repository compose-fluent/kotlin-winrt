package io.github.composefluent.winrt.runtime

// JVM's allocator and native callback registry retain their existing lifecycle.
internal actual fun tryAcquireRecycledScopedDelegateHost(
    definition: WinRTCcwDefinition,
    target: Any?,
    captureFactory: WinRTNativeCaptureFactory?,
    captureBits: Long,
): WinRTInspectableComObject? = null

internal actual fun tryRecycleScopedDelegateHost(host: WinRTInspectableComObject): Boolean = false

internal actual fun tryRecycleUnpublishedNativeCapture(host: WinRTInspectableComObject): Boolean = false
