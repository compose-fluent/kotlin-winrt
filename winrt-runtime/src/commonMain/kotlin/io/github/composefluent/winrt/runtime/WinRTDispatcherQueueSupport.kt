package io.github.composefluent.winrt.runtime

/**
 * FIFO shared by the Windows and Microsoft DispatcherQueue projections. A single
 * reusable handler calls [drain]. No platform call or user action runs under the lock.
 */
@InternalWinRTApi
class WinRTDispatcherQueueSupport {
    private enum class State { Idle, Scheduled, Draining }

    private val lock = PlatformLock()
    private val pending = ArrayDeque<(() -> Unit)?>()
    private var state = State.Idle
    private var head = 0L

    /** A post may share an accepted enqueue, never one that is still waiting for its result. */
    fun post(action: () -> Unit, tryEnqueue: () -> Boolean): Boolean {
        val position = lock.withLock {
            pending.addLast(action)
            if (state != State.Idle) return true
            head + pending.lastIndex
        }

        var accepted = false
        try {
            accepted = tryEnqueue()
        } finally {
            lock.withLock<Unit> {
                val index = position - head
                when {
                    // A synchronous or racing handler may already have consumed this action.
                    index < 0 -> accepted = true
                    accepted && state == State.Idle -> state = State.Scheduled
                    !accepted -> {
                        // Do not shift another pending post's position or compare user lambdas.
                        pending[index.toInt()] = null
                        while (pending.isNotEmpty() && pending.last() == null) pending.removeLast()
                        while (pending.isNotEmpty() && pending.first() == null) removeFirst()
                    }
                }
            }
        }
        return accepted
    }

    fun drain() {
        var action = lock.withLock {
            if (state == State.Draining) return
            state = State.Draining
            nextAction()
        }
        while (action != null) {
            try {
                action()
            } catch (error: Throwable) {
                ExceptionHelpers.reportUnhandledError(error)
            }
            action = lock.withLock { nextAction() }
        }
    }

    private fun nextAction(): (() -> Unit)? {
        while (pending.isNotEmpty()) removeFirst()?.let { return it }
        state = State.Idle
        return null
    }

    private fun removeFirst(): (() -> Unit)? {
        head++
        return pending.removeFirst()
    }
}
