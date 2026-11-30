package io.github.composefluent.winrt.runtime

// C++/WinRT implements_delegate owns its capture until the final Release, with
// no separate per-call host/root allocation. Native can reuse that bridge storage
// after an owned synchronous call, provided no COM or tracker owner escaped it.
internal expect fun tryAcquireRecycledScopedDelegateHost(
    definition: WinRTCcwDefinition,
    target: Any?,
    captureFactory: WinRTNativeCaptureFactory? = null,
    captureBits: Long = 0L,
): WinRTInspectableComObject?

internal expect fun tryRecycleScopedDelegateHost(host: WinRTInspectableComObject): Boolean

// The caller has closed the sole, never-observed compiler-generated capture.
internal expect fun tryRecycleUnpublishedNativeCapture(host: WinRTInspectableComObject): Boolean
