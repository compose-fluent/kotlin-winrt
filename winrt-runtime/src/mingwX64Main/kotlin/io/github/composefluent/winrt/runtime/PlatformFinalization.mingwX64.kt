@file:OptIn(kotlin.native.runtime.NativeRuntimeApi::class, kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.native.internal.InternalForKotlinNative::class)
@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_release_agile_run
import kotlin.concurrent.atomicGet
import kotlin.concurrent.atomicSet
import kotlin.native.internal.GCUnsafeCall
import kotlin.native.internal.NativePtr
import kotlin.native.runtime.GC

@GCUnsafeCall("Kotlin_Arrays_getLongArrayAddressOfElement")
private external fun LongArray.releaseWordAddress(index: Int): NativePtr

internal actual object PlatformFinalization {
    // Both the Kotlin handoff path and native Release loop observe the same words.
    // The tracking manager and finalizer waiter each update their word under their own lock.
    private val handoff = LongArray(2).toNativePinnable()
    actual var tracking: Boolean
        get() = handoff.atomicGet(0) != 0L
        set(value) = handoff.atomicSet(0, if (value) 1L else 0L)
    actual var waiters: Int
        get() = handoff.atomicGet(1).toInt()
        set(value) = handoff.atomicSet(1, value.toLong())

    actual fun releaseAgilePointerRun(words: LongArray, start: Int, end: Int): Int {
        val storage = words.toNativePinnable()
        val next = kotlin_winrt_release_agile_run(storage.releaseWordAddress(0).toLong().toULong(),
            start, end, handoff.releaseWordAddress(0).toLong().toULong())
        winRTKeepAlive(storage)
        return next
    }

    actual fun collectForReferenceTracking() {
        // Native's collect waits for cleaners too. ReferenceTrackerManager defers their
        // COM releases until ReferenceTrackingCompleted has unlocked the XAML graph.
        GC.collect()
    }

    actual fun drain() {
        // collect() waits for the cleaners, without serving the COM calls of this apartment: the
        // cleaners leave their releases to this thread.
        WaitedFinalizerReleases.runAfter { GC.collect() }
        drainDeferredComReleasesForCurrentContext()
    }
}

internal actual fun staReferencePressure(): StaReferencePressure? = null
