package io.github.composefluent.winrt.runtime

/**
 * CLR ComWrappers associates a CCW's cache root with its managed owner. An
 * injected Kotlin owner can use its own finalization registration instead of
 * a second weak-key identity table. Resources may retain the separate state,
 * but must never retain the owner or its finalization registration.
 */
internal abstract class ManagedProjectionCcwCleanup(target: Any? = null) :
    PlatformProjectionCleanup(target), () -> Unit {
    internal var previous: ManagedProjectionCcwCleanup? = null
    internal var next: ManagedProjectionCcwCleanup? = null
    private val linked = kotlinx.atomicfu.atomic(0)
    internal var registered: Boolean
        get() = linked.value != 0
        set(value) { linked.value = if (value) 1 else 0 }

    // Native runs this resource directly on the standard Cleaner queue. Match the
    // stdlib cleanup action exception boundary without allocating a capturing action.
    final override fun invoke() {
        try {
            finalizeManagedProjectionCcw(this)
        } catch (_: Throwable) {
        }
    }

    internal open val compactLifetime: CompactManagedCcwOwner? get() = null

    internal abstract fun releaseCacheRoots()
}

// This list supports the existing explicit registry reset. It contains only
// cleanup resources, never owners. Native can also retire compact CCWs from
// their existing weak target handle after collection.
internal object ManagedProjectionCcwRegistry {
    internal val lock = PlatformLock()
    internal var head: ManagedProjectionCcwCleanup? = null
        private set

    // Compact resources occupy the prefix of the same intrusive list. A GC
    // notification can stop here even when many ordinary Cleaners are live.
    internal var lastCompact: ManagedProjectionCcwCleanup? = null
        private set

    fun register(resource: ManagedProjectionCcwCleanup, registration: Any? = null) {
        lock.withLock {
            val compact = armCompactCcwCollection(registration)
            val previous = if (compact) null else lastCompact
            val next = if (previous == null) head else previous.next
            resource.previous = previous
            resource.next = next
            next?.previous = resource
            if (previous == null) head = resource else previous.next = resource
            if (compact && lastCompact == null) lastCompact = resource
            resource.registered = true
        }
    }

    fun release(resource: ManagedProjectionCcwCleanup) {
        val removed = lock.withLock {
            if (!resource.registered) return@withLock false
            unlink(resource)
            true
        }
        // Release can enter COM and user code. Never hold the registry lock here.
        if (removed) resource.releaseCacheRoots()
    }

    // The caller owns the registry lock and the resource is still registered.
    internal fun unlink(resource: ManagedProjectionCcwCleanup) {
        val previous = resource.previous
        val next = resource.next
        if (resource === lastCompact) lastCompact = previous
        if (previous == null) head = next else previous.next = next
        next?.previous = previous
        resource.previous = null
        resource.next = null
        resource.registered = false
    }

    fun clear() {
        val detached = lock.withLock {
            val first = head
            head = null
            lastCompact = null
            var current = first
            while (current != null) {
                current.registered = false
                current.previous = null
                current = current.next
            }
            first
        }
        releaseDetached(detached)
    }

    internal fun releaseDetached(first: ManagedProjectionCcwCleanup?) {
        var remaining = first
        var failure: Throwable? = null
        while (remaining != null) {
            val current = remaining
            remaining = current.next
            current.next = null
            try {
                current.releaseCacheRoots()
            } catch (error: Throwable) {
                failure?.addSuppressed(error) ?: run { failure = error }
            }
        }
        failure?.let { throw it }
    }
}

internal fun finalizeManagedProjectionCcw(resource: ManagedProjectionCcwCleanup) {
    if (!WaitedFinalizerReleases.deferForTrackingOrWait { ManagedProjectionCcwRegistry.release(resource) }) {
        ManagedProjectionCcwRegistry.release(resource)
    }
}

internal expect fun createManagedProjectionCcwFinalizationRegistration(
    target: Any,
    resource: ManagedProjectionCcwCleanup,
): Any

// Called with the registry lock, before publishing the first compact lifetime.
internal expect fun armCompactCcwCollection(registration: Any?): Boolean

internal expect abstract class PlatformProjectionCleanup(target: Any?)
