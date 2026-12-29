package io.github.composefluent.winrt.runtime

/** Work handed off by a cleaner. The caller of a drain observes failures, unlike the GC callback. */
internal fun interface FinalizerRelease {
    fun releaseAfterBarrier()
}

/** The owner appends and detaches under its own lock. Draining may reenter either barrier. */
internal class FinalizerReleaseQueue(private val lock: PlatformLock) {
    private var pending: FinalizerReleaseBatch? = null

    fun batch(): FinalizerReleaseBatch =
        pending ?: FinalizerReleaseBatch().also { pending = it }

    fun detach(): FinalizerReleaseBatch? {
        val batch = pending ?: return null
        if (batch.isEmpty) return null
        pending = null
        return batch
    }

    fun drain(batch: FinalizerReleaseBatch?) {
        if (batch == null) return
        try {
            batch.drain()
        } finally {
            // Retain at most one cleared batch per barrier, bounded by one graph
            // growth interval. Never replace work published by a nested collection.
            if (batch.resetForReuse(ReferenceTrackerSchedule.GROWTH_BUDGET)) {
                lock.withLock { if (pending == null) pending = batch }
            }
        }
    }
}

/** Owns non-null agile pointers and managed actions in their original order. */
internal class FinalizerReleaseBatch {
    private var words = LongArray(16)
    private var size = 0
    private var callbacks: MutableList<FinalizerRelease>? = null
    private var leadingCallbacks = 0

    val isEmpty: Boolean get() = size == 0 && leadingCallbacks == 0

    fun add(pointer: RawAddress) {
        appendWord(pointer.value)
    }

    fun add(release: FinalizerRelease) {
        val actions = callbacks ?: ArrayList<FinalizerRelease>().also { callbacks = it }
        actions.add(release)
        // A managed-only batch needs no parallel stream of zero markers.
        if (size == 0) leadingCallbacks++ else appendWord(0L)
    }

    private fun appendWord(word: Long) {
        if (size == words.size) words = words.copyOf(size * 2)
        words[size++] = word
    }

    fun resetForReuse(maximumCapacity: Int): Boolean {
        if (words.size > maximumCapacity || leadingCallbacks > maximumCapacity - size) return false
        size = 0
        leadingCallbacks = 0
        callbacks?.clear()
        return true
    }

    fun drain() {
        var failure: Throwable? = null
        var nextCallback = 0
        while (nextCallback < leadingCallbacks) {
            failure = failure.attemptRelease { callbacks!![nextCallback++].releaseAfterBarrier() }
        }
        var index = 0
        while (index < size) {
            if (words[index] != 0L && index + 1 < size) {
                index = PlatformFinalization.releaseAgilePointerRun(words, index, size)
                if (index == size) break
            }
            val word = words[index++]
            failure = failure.attemptRelease {
                if (word == 0L) callbacks!![nextCallback++].releaseAfterBarrier()
                else WaitedFinalizerReleases.releaseAgilePointer(RawAddress(word))
            }
        }
        failure?.let { throw it }
    }
}
