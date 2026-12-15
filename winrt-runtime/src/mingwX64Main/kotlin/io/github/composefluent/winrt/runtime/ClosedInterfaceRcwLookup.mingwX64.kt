@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class)

package io.github.composefluent.winrt.runtime

// Kotlin/Native initializes top-level thread-local values on entry to this file.
// Only a lookup keyed by both pointer and IID needs this mutable probe.
@kotlin.native.concurrent.ThreadLocal
private val closedInterfaceProbe = ClosedInterfaceRcwIdentityKey.Probe()

internal actual fun closedInterfaceRcwLookupKey(pointerKey: Long, shape: ClosedProjectionShape): ClosedInterfaceRcwIdentityKey =
    closedInterfaceProbe.forLookup(pointerKey, shape)
