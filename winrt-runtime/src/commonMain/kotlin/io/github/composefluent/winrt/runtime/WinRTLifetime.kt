package io.github.composefluent.winrt.runtime

/**
 * Groups releases for one owner on its creating thread. A lifetime is active only inside
 * [capture]. Construction of XAML components and subscriptions through projected XAML
 * event properties participate there. Raw addXxx tokens remain the caller's responsibility.
 *
 * Use [withoutCapture] for independent, shared objects and [own] for explicit transfers.
 * A lifetime never walks the visual tree or closes arbitrary projected objects.
 */
class WinRTLifetime : AutoCloseable {
    private val thread = platformCurrentThreadToken()
    private var resources: MutableList<AutoCloseable>? = null
    private var compactAt = 16
    internal val retainedResourceCount: Int
        get() = resources?.count { it !is Revocable || !it.revoked } ?: 0

    // A foreign thread can revoke an individual ticket, never the owner's stack.
    // Revocation must drop all captured resources before advertising an empty ticket.
    internal interface Revocable : AutoCloseable {
        val revoked: Boolean
    }
    private var sharedHandle: Handle? = null
    var isClosed: Boolean = false
        private set

    // One handle per generation, shared by the connectors of this mount. A delayed
    // listener must not make the enclosing lifetime and all its siblings a GC root.
    internal class Handle(lifetime: WinRTLifetime) {
        private val owner = ManagedWeakTarget.of(lifetime)
        @kotlin.concurrent.Volatile
        var closed = lifetime.isClosed
            internal set

        fun get(): WinRTLifetime? = owner.get()
    }

    internal fun handle(): Handle = sharedHandle ?: Handle(this).also { sharedHandle = it }

    internal fun checkThread() {
        check(thread == platformCurrentThreadToken()) { "WinRT lifetime accessed from a different thread" }
    }

    /** Runs synchronous construction, restoring the enclosing owner even on failure. */
    fun <T> capture(create: WinRTLifetime.() -> T): T {
        checkThread()
        check(!isClosed) { "WinRT lifetime is closed" }
        return withOwner { create() }
    }

    internal inline fun <T> withOwner(block: () -> T): T {
        val previous = currentWinRTLifetime
        if (previous === this) return block()
        currentWinRTLifetime = this
        return try {
            block()
        } finally {
            currentWinRTLifetime = previous
        }
    }

    /** Transfer a single release. A registration completing after close is released immediately. */
    fun <T : AutoCloseable> own(resource: T): T {
        checkThread()
        if (isClosed) {
            withoutCapture { resource.close() }
        } else {
            val pending = resources ?: mutableListOf<AutoCloseable>().also { resources = it }
            if (resource is Revocable && pending.size >= compactAt) {
                // Preserve relative order. Scale the next sweep with the live set,
                // so a long-lived component can add and remove handlers in a loop.
                pending.removeAll { it is Revocable && it.revoked }
                compactAt = maxOf(16, pending.size * 2)
            }
            pending.add(resource)
        }
        return resource
    }

    inline fun onClose(crossinline release: () -> Unit) {
        // Keep one release object per scoped token on both backends.
        own(object : AutoCloseable {
            override fun close() = release()
        })
    }

    /** Seal first, then release in reverse order. Every release is attempted exactly once. */
    override fun close() {
        checkThread()
        if (isClosed) return
        isClosed = true
        // Removers may synchronously invoke a callback from a different resource.
        sharedHandle?.closed = true
        val pending = resources ?: return
        resources = null
        withoutCapture {
            var failure: Throwable? = null
            for (index in pending.lastIndex downTo 0) {
                failure = failure.attemptRelease { pending[index].close() }
            }
            failure?.let { throw it }
        }
    }

    companion object {
        /** The innermost synchronous owner. Dispatched work must opt back in explicitly. */
        val current: WinRTLifetime? get() = currentWinRTLifetime

        fun <T> withoutCapture(block: () -> T): T {
            val previous = currentWinRTLifetime ?: return block()
            currentWinRTLifetime = null
            return try {
                block()
            } finally {
                currentWinRTLifetime = previous
            }
        }
    }
}

internal inline fun Throwable?.attemptRelease(release: () -> Unit): Throwable? {
    try {
        release()
    } catch (error: Throwable) {
        if (this == null) return error
        if (this !== error) addSuppressed(error)
    }
    return this
}
