package io.github.composefluent.winrt.runtime

internal actual fun createManagedProjectionCcwFinalizationRegistration(
    @Suppress("UNUSED_PARAMETER") target: Any,
    resource: ManagedProjectionCcwCleanup,
): Any = if (resource.compactLifetime != null) CompactCcwCollection else createNativeComCleanupRegistration(resource)

internal actual fun armCompactCcwCollection(registration: Any?): Boolean {
    if (registration !== CompactCcwCollection) return false
    CompactCcwCollection.arm()
    return true
}

// Compact CCWs already own a weak target handle. A post-GC callback observes
// that handle while the registry still owns the native baseline. Foreign COM
// references keep the same target alive through the normal AddRef/Release pair.
private object CompactCcwCollection : NativePostGcAction() {
    private var scheduled = false // registry lock

    fun arm() {
        if (!scheduled) {
            schedule()
            scheduled = true
        }
    }

    override fun afterCollection() {
        if (!WaitedFinalizerReleases.deferForTrackingOrWait(::collect)) collect()
    }

    private fun collect() {
        val registry = ManagedProjectionCcwRegistry
        if (!registry.lock.tryEnter()) {
            // A mutator can be waiting for post-GC work. Leave that thread free
            // to return and keep the existing collection chain alive.
            schedule()
            return
        }
        var dead: ManagedProjectionCcwCleanup? = null
        try {
            val last = registry.lastCompact
            var current = if (last == null) null else registry.head
            while (current != null) {
                val next = if (current === last) null else current.next
                if (checkNotNull(current.compactLifetime).targetWasCollected()) {
                    registry.unlink(current)
                    current.next = dead
                    dead = current
                }
                current = next
            }
            scheduled = false
            if (registry.lastCompact != null) arm()
        } finally {
            registry.lock.exit()
            registry.releaseDetached(dead)
        }
    }
}
