package io.github.composefluent.winrt.runtime

internal actual object PlatformFinalization {
    @Volatile actual var tracking: Boolean = false
    @Volatile actual var waiters: Int = 0

    actual fun releaseAgilePointerRun(words: LongArray, start: Int, end: Int): Int = start

    actual fun collectForReferenceTracking() {
        System.gc()
    }

    actual fun drain() {
        System.gc()
        System.runFinalization()
        // Cleaner releases return non-agile objects to their owning apartment,
        // matching the Native drain and ObjectReferenceWithContext's contract.
        drainDeferredComReleasesForCurrentContext()
        System.gc()
        System.runFinalization()
    }
}
