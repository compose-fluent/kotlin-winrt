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
    private var pending: PendingReleases? = null

    // A zero word marks a callback. The pointer-only finalizer supplies a non-null
    // owned pointer. Keep both kinds in FIFO order without capturing each pointer.
    internal class PendingReleases {
        private var words = LongArray(16)
        private var size = 0
        private var callbacks: MutableList<() -> Unit>? = null

        private fun reserveSlot() {
            if (size == words.size) words = words.copyOf(size * 2)
        }

        fun add(pointer: RawAddress) {
            reserveSlot()
            words[size++] = pointer.value
        }

        fun add(release: () -> Unit) {
            reserveSlot()
            val actions = callbacks ?: ArrayList<() -> Unit>().also { callbacks = it }
            actions.add(release)
            words[size++] = 0L
        }

        fun resetForReuse(maximumCapacity: Int): Boolean {
            if (words.size > maximumCapacity) return false
            size = 0
            callbacks?.clear()
            return true
        }

        fun drain() {
            var failure: Throwable? = null
            var nextCallback = 0
            var index = 0
            while (index < size) {
                if (words[index] != 0L && index + 1 < size) {
                    index = PlatformFinalization.releaseAgilePointerRun(words, index, size)
                    if (index == size) break
                }
                val word = words[index++]
                try {
                    if (word == 0L) callbacks!![nextCallback++]()
                    else releaseAgilePointer(RawAddress(word))
                } catch (error: Throwable) {
                    failure?.addSuppressed(error) ?: run { failure = error }
                }
            }
            failure?.let { throw it }
        }
    }

    private fun pendingReleases(): PendingReleases =
        pending ?: PendingReleases().also { pending = it }

    /** Releases an owned, non-null agile pointer in the first available COM context. */
    fun releaseAgilePointer(pointer: RawAddress) {
        if (ReferenceTrackerManager.isCollecting &&
            ReferenceTrackerManager.deferFinalizerRelease { releaseAgilePointer(pointer) }
        ) return
        if (PlatformFinalization.waiters != 0) {
            lock.withLock {
                if (PlatformFinalization.waiters != 0) {
                    pendingReleases().add(pointer)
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
        val action = { release() }
        return ReferenceTrackerManager.deferFinalizerRelease(action) || defer(action)
    }

    /** Queues [release] when a thread waits for the finalizers; `false` when none does. */
    fun defer(release: () -> Unit): Boolean = lock.withLock {
        if (PlatformFinalization.waiters == 0) return@withLock false
        pendingReleases().add(release)
        true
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
                if (PlatformFinalization.waiters == 0) pending.also { pending = null } else null
            }
            deferred?.drain()
        }
    }
}
