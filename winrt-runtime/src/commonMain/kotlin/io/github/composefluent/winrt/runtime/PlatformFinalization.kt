package io.github.composefluent.winrt.runtime

internal expect object PlatformFinalization {
    var tracking: Boolean
    var waiters: Int

    /** Returns the first unconsumed word, including a callback or a release requiring handoff. */
    fun releaseAgilePointerRun(words: LongArray, start: Int, end: Int): Int

    fun drain()

    /** Collect managed objects without draining apartment-bound COM releases. */
    fun collectForReferenceTracking()
}

/**
 * COM releases that finalizers hand to a thread that waits for them.
 *
 * The CLR pumps COM calls while a single-threaded apartment waits in
 * `GC.WaitForPendingFinalizers`, so the finalizer thread of CsWinRT can release an object whose
 * last release calls into that apartment (`ObjectReference.Dispose` just releases). Kotlin/Native
 * has no such wait: `GC.collect()` blocks its caller until the cleaners have run. A cleaner that
 * released such an object would wait for the apartment, and the apartment for the cleaner. The
 * thread that waits takes the releases instead and runs them when the collection has returned,
 * as [ReferenceTrackerManager] does for the collection of a reference tracking pass.
 */
internal object WaitedFinalizerReleases {
    private val lock = PlatformLock()
    private val releases = FinalizerReleaseQueue(lock)

    /** Releases an owned, non-null agile pointer in the first available COM context. */
    fun releaseAgilePointer(pointer: RawAddress) {
        if (ReferenceTrackerManager.deferAgilePointer(pointer)) return
        if (PlatformFinalization.waiters != 0) {
            lock.withLock {
                if (PlatformFinalization.waiters != 0) {
                    releases.batch().add(pointer)
                    return
                }
            }
        }
        WinRTPlatformApi.releaseRaw(pointer)
    }

    /** Transfers a cleaner action to the active tracking walk or waiting apartment. */
    inline fun deferForTrackingOrWait(crossinline release: () -> Unit): Boolean {
        // A release may run as soon as both queues have declined it. Read their flags
        // in the same order as their locked checks, and allocate only for a possible handoff.
        if (!ReferenceTrackerManager.isCollecting && PlatformFinalization.waiters == 0) return false
        val action = FinalizerRelease { release() }
        return ReferenceTrackerManager.deferFinalizerRelease(action) || defer(action)
    }

    /** Queues [release] when a thread waits for the finalizers; `false` when none does. */
    fun defer(release: FinalizerRelease): Boolean {
        if (PlatformFinalization.waiters == 0) return false
        return lock.withLock {
            if (PlatformFinalization.waiters == 0) return@withLock false
            releases.batch().add(release)
            true
        }
    }

    /** Runs [collect], which waits for the finalizers, and then the releases they deferred. */
    fun runAfter(collect: () -> Unit) {
        lock.withLock { PlatformFinalization.waiters++ }
        try {
            collect()
        } finally {
            val deferred = lock.withLock {
                PlatformFinalization.waiters--
                // Another waiting thread may be in an apartment that the releases must not enter
                // from here either; whoever is last runs them.
                if (PlatformFinalization.waiters == 0) releases.detach() else null
            }
            releases.drain(deferred)
        }
    }
}
