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

internal actual fun staReferencePressure(): StaReferencePressure? = JvmStaReferencePressure { System.gc() }

// Native STA resources can grow much faster than the JVM heap. Count outstanding
// captures on the owning thread. Back off when objects stay live and rearm only
// after retirement. Never wait for cleaners or run COM releases from this hook.
internal class JvmStaReferencePressure(private val collect: () -> Unit) : StaReferencePressure {
    private val budget = ReferenceTrackerSchedule.GROWTH_BUDGET
    private var nextCollection = budget

    override fun observe(captures: Int) {
        if (captures >= nextCollection && !ReferenceTrackerManager.isCollecting) {
            nextCollection = captures + maxOf(captures / 2, budget)
            collect()
        } else if (nextCollection > budget && captures < nextCollection / 4) {
            nextCollection = maxOf(budget, captures * 2)
        }
    }
}
