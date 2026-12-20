package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

internal data class ManagedComQueryResult<T>(
    val hResult: HResult,
    val target: T?,
)

internal interface ManagedComRootReference {
    fun tryPin(knownManagedValue: Any?): Boolean

    fun unpin()

    fun tryPinTracker(): Boolean = tryPin(null)

    fun unpinTracker() = unpin()

    // A custom root may not distinguish COM pins from tracker pins. In that case
    // a retirement must conservatively allow the collector to decide.
    val trackerPinMayBeSoleRoot: Boolean get() = true
}

private object PermanentlyPinnedManagedComRootReference : ManagedComRootReference {
    override val trackerPinMayBeSoleRoot: Boolean get() = false

    override fun tryPin(knownManagedValue: Any?): Boolean = true

    override fun unpin() = Unit
}

@PublishedApi
internal sealed class ManagedComHostState(
    @PublishedApi internal val borrowReady: Boolean = false,
    referenceCounterStorage: RawAddress = RawAddress.Null,
    referenceCounterStorageView: OwnedNativeAllocation? = null,
    referenceCounterStorageOffsetBytes: Long = 0L,
    initialNativeReference: Boolean = false,
    initialInboundPublication: Boolean = initialNativeReference,
    initializeReferenceCounter: Boolean = true,
) : ManagedComRootReference {
    // A CCW is its own ComInterfaceDispatch binding. Only standalone ABI objects
    // (such as error information) retain a separate cleanup callback and root.
    protected abstract fun disposeClosedHost(wasPublished: Boolean, allowScopedReuse: Boolean)

    // A host constructed with its first native owner can publish its binding
    // before that owner escapes; it needs no concurrent-publication lease yet.
    // A static native capture can defer this until a managed binding is observed.
    private val cleanupPublicationState = atomic(
        if (initialInboundPublication) managedComHostPublishedState else managedComHostOpenState,
    )

    private val baselineReleased = atomic(if (initialNativeReference) 1 else 0)

    // Keep the container private so both targets lower it to an in-object atomic field.
    @PublishedApi
    internal fun isBaselineReleased(): Boolean = baselineReleased.value != 0

    // Only a managed baseline without tracker owners can rely on the projected
    // argument and the caller's endBorrowedCall to handle an escaping reference.
    @PublishedApi
    internal inline val unpinnedBaselineCount: Long
        get() = if (borrowReady) managedComBorrowReadyReferenceFlag or 1L else 1L

    @PublishedApi
    internal var referenceCount = createManagedComReferenceCounterStorage(
        // The internal baseline remains counted after release. Two therefore
        // represents one visible native owner with an already pinned root.
        initialValue = if (initialNativeReference) 2L else unpinnedBaselineCount,
        initialStorage = referenceCounterStorage,
        initialStorageView = referenceCounterStorageView,
        initialStorageOffsetBytes = referenceCounterStorageOffsetBytes,
        initializeStorage = initializeReferenceCounter,
    )
    // COM/tracker counts remain independent, as in CsWinRT's ComWrappers. Every
    // tracker mutation already owns referenceCount's transition state; volatile
    // publication suffices for readers without an extra AtomicInt per CCW.
    @kotlin.concurrent.Volatile
    private var trackerReferenceCount = 0
    @kotlin.concurrent.Volatile
    private var trackerPegged = false

    // Scheduling hint only. A snapshot may outlive its native storage, so this
    // must not read the embedded COM counter or resolve a weak managed target.
    internal fun needsTrackerCollection(): Boolean =
        trackerReferenceCount != 0 && !trackerPegged && trackerPinMayBeSoleRoot

    fun addReference(knownManagedValue: Any? = null): Int =
        tryAddReference(knownManagedValue) ?: 0

    fun tryAddReference(knownManagedValue: Any? = null): Int? {
        // A managed cache lookup does not yet own a COM reference. Hold the
        // existing publication gate while touching the embedded counter/root,
        // so final cleanup cannot recycle that storage between its load and CAS.
        if (!tryBeginInboundCachePublication()) return null
        return try {
            tryAddReferenceWithStorageLease(knownManagedValue, allowTrackerControl = false)
        } finally {
            endInboundCachePublication()
        }
    }

    private fun tryAddReferenceWithStorageLease(knownManagedValue: Any?, allowTrackerControl: Boolean): Int? {
        while (true) {
            val current = referenceCount.load()
            when {
                current == 0L -> return null
                current == managedComRootTransitionCount -> continue
                current.isTrackerControlReferenceCount() && !allowTrackerControl -> return null
                current.isBorrowReadyReferenceCount() -> {
                    val count = current.managedComReferenceCount()
                    check(count in 1 until Int.MAX_VALUE) {
                        "Managed COM borrow-ready reference count is invalid: $count."
                    }
                    if (!referenceCount.compareAndSet(current, managedComRootTransitionCount)) {
                        continue
                    }
                    val pinned = try {
                        tryPin(knownManagedValue)
                    } catch (failure: Throwable) {
                        referenceCount.store(current)
                        throw failure
                    }
                    if (!pinned) {
                        referenceCount.store(current)
                        return null
                    }
                    val updated = count + 1
                    val updatedState = updated.toLong()
                    referenceCount.store(updatedState)
                    return visibleReferenceCount(updatedState)
                }
            }
            val count = current.managedComReferenceCount()
            when (count) {
                1 -> {
                    if (!referenceCount.compareAndSet(current, managedComRootTransitionCount)) {
                        continue
                    }
                    val pinned = try {
                        tryPin(knownManagedValue)
                    } catch (failure: Throwable) {
                        referenceCount.store(current)
                        throw failure
                    }
                    val updatedState = when {
                        pinned -> 2L
                        // IUnknown.AddRef still has to retain the ABI storage.
                        // A control copy never authorizes managed dispatch or reuse.
                        allowTrackerControl && trackerReferenceCount > 0 -> managedComTrackerControlFlag or 2L
                        else -> {
                            referenceCount.store(current)
                            return null
                        }
                    }
                    referenceCount.store(updatedState)
                    return visibleReferenceCount(updatedState)
                }
            }
            check(count in 2 until Int.MAX_VALUE) {
                "Managed COM host reference count is invalid: $count."
            }
            // A cached delegate host can have been retired and reused since the
            // caller read its cache entry. The publication lease excludes reuse
            // here; validate its target before acquiring an owner for that caller.
            if (knownManagedValue != null && !tryPin(knownManagedValue)) return null
            val updatedState = current.withManagedComReferenceCount(count + 1)
            if (referenceCount.compareAndSet(current, updatedState)) {
                return visibleReferenceCount(updatedState)
            }
        }
    }

    // The incoming ABI pointer keeps storage live. A local control QI that
    // failed to pin must never take the unpinned borrowing shortcut on retry.
    internal fun retainTrackerControl(iid: Guid): Boolean =
        iid.isTrackerControl() && tryAddReferenceWithStorageLease(null, allowTrackerControl = true) != null

    fun addBorrowedReference(allowTrackerControl: Boolean = true): Int {
        while (true) {
            val current = referenceCount.load()
            when {
                current == 0L -> return 0
                current == managedComRootTransitionCount -> continue
                current.isBorrowReadyReferenceCount() -> {
                    val count = current.managedComReferenceCount()
                    check(count in 1 until Int.MAX_VALUE) {
                        "Managed COM borrow-ready reference count overflowed."
                    }
                    val updatedState = current.withManagedComReferenceCount(count + 1)
                    if (referenceCount.compareAndSet(current, updatedState)) {
                        return visibleReferenceCount(updatedState)
                    }
                }
                // ABI AddRef already has a valid native owner. Its incoming
                // pointer keeps this storage live without a second managed lease.
                else -> return tryAddReferenceWithStorageLease(null, allowTrackerControl) ?: 0
            }
        }
    }

    // Only the compiler-selected scalar capture uses this exit. Before its first
    // managed observation there is no target to unpin. Count two is the sole
    // caller-owned reference; native retained owners keep the count higher.
    // Managed cache readers must acquire the publication gate below. Once an
    // observer wins, it stays published and this path cannot bypass the normal
    // COM/GC-root transition.
    internal fun tryCloseUnpublishedNativeCapture(): Boolean {
        if (referenceCount.load() != 2L) return false
        if (!cleanupPublicationState.compareAndSet(managedComHostOpenState, managedComHostClosedState)) return false
        referenceCount.store(0L)
        return true
    }

    fun releaseReference(allowScopedReuse: Boolean = false): Int {
        while (true) {
            val current = referenceCount.load()
            when {
                current == managedComRootTransitionCount -> continue
                current.isBorrowReadyReferenceCount() -> {
                    val count = current.managedComReferenceCount()
                    check(count > 1) { "Managed COM release consumed its borrow-ready baseline reference." }
                    val updatedState = current.withManagedComReferenceCount(count - 1)
                    if (referenceCount.compareAndSet(current, updatedState)) {
                        return visibleReferenceCount(updatedState)
                    }
                    continue
                }
                current.managedComReferenceCount() == 2 -> {
                    if (!referenceCount.compareAndSet(current, managedComRootTransitionCount)) {
                        continue
                    }
                    val retired = isBaselineReleased()
                    val pinned = !current.isTrackerControlReferenceCount()
                    if (retired && trackerReferenceCount == 0 && pinned) {
                        // Final destruction can consume the still-pinned target.
                        // No weak storage is needed just to recover it for cleanup.
                        try {
                            finishBaselineRelease(allowScopedReuse)
                        } finally {
                            unpin()
                        }
                        return 0
                    }
                    try {
                        if (pinned) unpin()
                    } finally {
                        if (retired) finishBaselineRelease()
                        else referenceCount.store(if (trackerReferenceCount == 0) unpinnedBaselineCount else 1L)
                    }
                    return if (retired) 0 else 1
                }
                current.managedComReferenceCount() == 1 -> {
                    if (!referenceCount.compareAndSet(current, managedComRootTransitionCount)) {
                        continue
                    }
                    baselineReleased.value = 1
                    finishBaselineRelease()
                    return 0
                }
            }
            val count = current.managedComReferenceCount()
            check(count > 2) { "Managed COM host reference count cannot be released from $count." }
            val updatedState = current.withManagedComReferenceCount(count - 1)
            if (referenceCount.compareAndSet(current, updatedState)) {
                return visibleReferenceCount(updatedState)
            }
        }
    }

    fun tryBeginBorrowedCall(knownManagedValue: Any): Boolean {
        if (!borrowReady) {
            return tryAddReference(knownManagedValue) != null
        }
        while (true) {
            val current = referenceCount.load()
            if (current != managedComRootTransitionCount) return current > 0L
        }
    }

    @PublishedApi
    internal inline fun endBorrowedCall(knownManagedValue: Any?) {
        if (
            borrowReady &&
            referenceCount.load() == unpinnedBaselineCount &&
            !isBaselineReleased()
        ) {
            return
        }
        completeBorrowedCallStateTransition(knownManagedValue)
    }

    @PublishedApi
    internal fun completeBorrowedCallStateTransition(knownManagedValue: Any?) {
        if (!borrowReady) {
            releaseReference()
            return
        }
        while (true) {
            val current = referenceCount.load()
            when {
                current == 0L -> return
                current == managedComRootTransitionCount -> continue
                !current.isBorrowReadyReferenceCount() -> return
                else -> {
                    val count = current.managedComReferenceCount()
                    check(count > 0) { "Managed COM borrow-ready reference count is invalid: $count." }
                    if (count == 1 && !isBaselineReleased()) {
                        return
                    }
                    if (!referenceCount.compareAndSet(current, managedComRootTransitionCount)) {
                        continue
                    }
                    if (count == 1) {
                        finishBaselineRelease()
                        return
                    }
                    val pinned = try {
                        tryPin(knownManagedValue)
                    } catch (failure: Throwable) {
                        referenceCount.store(current)
                        throw failure
                    }
                    if (!pinned) {
                        referenceCount.store(current)
                        error("Managed COM escaped reference could not pin its managed root.")
                    }
                    referenceCount.store(count.toLong())
                    return
                }
            }
        }
    }

    fun releaseBaselineReference(): Int {
        // Publishing the released baseline allows the final native owner to
        // destroy this host. Keep managed access leased until its last count
        // observation, then run any cleanup we own after leaving that lease.
        if (!tryBeginInboundCachePublication()) return 0
        var cleanupRequired = false
        try {
            if (!baselineReleased.compareAndSet(0, 1)) {
                return currentReferenceCountWithStorageLease()
            }
            while (true) {
                val current = referenceCount.load()
                when {
                    current == managedComRootTransitionCount -> continue
                    current == 0L -> return 0
                }
                val count = current.managedComReferenceCount()
                check(count > 0) { "Managed COM baseline reference count is invalid: $count." }
                if (count == 1) {
                    if (!referenceCount.compareAndSet(current, managedComRootTransitionCount)) {
                        continue
                    }
                    cleanupRequired = publishBaselineRelease()
                    return 0
                }
                return visibleReferenceCount(current)
            }
        } finally {
            endInboundCachePublication()
            if (cleanupRequired) cleanupOnce()
        }
    }

    fun addTrackerReference(): Int {
        while (true) {
            val current = referenceCount.load()
            if (current == 0L) return 0
            if (current == managedComRootTransitionCount ||
                !referenceCount.compareAndSet(current, managedComRootTransitionCount)
            ) continue
            var published = current
            try {
                val count = trackerReferenceCount
                if (count == Int.MAX_VALUE) return count
                if (count == 0) {
                    if (!beginTracking(current)) return 0
                    // A tracker may call ABI AddRef or QI without a Kotlin borrow.
                    // Both vtables route ordinary 1 -> 2 and 2 -> 1 through the
                    // root transitions, even after the managed baseline retires.
                    published = current and managedComBorrowReadyReferenceFlag.inv()
                }
                trackerReferenceCount = count + 1
                return count + 1
            } finally {
                referenceCount.store(published)
            }
        }
    }

    // Called under the counter transition. A borrowed AddRef can already be in
    // flight when the first tracker arrives. Give it its own root before making
    // the ordinary count visible, or leave the original borrow intact.
    private fun beginTracking(current: Long): Boolean {
        if (!tryPinTracker()) return false
        var pinned = false
        var registered = false
        try {
            if (current.isBorrowReadyReferenceCount() && current.managedComReferenceCount() > 1) {
                if (!tryPin(null)) return false
                pinned = true
            }
            ReferenceTrackerManager.registerTarget(this)
            registered = true
            return true
        } finally {
            if (!registered) {
                try {
                    if (pinned) unpin()
                } finally {
                    unpinTracker()
                }
            }
        }
    }

    fun releaseTrackerReference(): Int {
        while (true) {
            val current = referenceCount.load()
            if (current == 0L) return 0
            if (current == managedComRootTransitionCount ||
                !referenceCount.compareAndSet(current, managedComRootTransitionCount)
            ) continue
            val next = (trackerReferenceCount - 1).coerceAtLeast(0)
            trackerReferenceCount = next
            if (next == 0) {
                unpinTracker()
                ReferenceTrackerManager.unregisterTarget(this)
                if (current.managedComReferenceCount() == 1) {
                    if (isBaselineReleased()) finishBaselineRelease()
                    else referenceCount.store(unpinnedBaselineCount)
                    return 0
                }
            }
            referenceCount.store(current)
            return next
        }
    }

    // ComWrappers keeps COM and tracker counts separate. A tracker count owns the native
    // wrapper storage, but roots the managed object only while pegged (or globally pegged).
    fun setTrackerPeg(pegged: Boolean) {
        updateTrackerRoot(pegged)
    }

    internal fun updateTrackerRoot(pegged: Boolean? = null) {
        // ReferenceTrackerManager snapshots managed states without owning a
        // native tracker reference; a concurrent final release may retire one.
        if (!tryBeginInboundCachePublication()) return
        try {
            updateTrackerRootWithStorageLease(pegged)
        } finally {
            endInboundCachePublication()
        }
    }

    private fun updateTrackerRootWithStorageLease(pegged: Boolean?) {
        while (true) {
            val current = referenceCount.load()
            if (current == 0L) return
            if (current == managedComRootTransitionCount ||
                !referenceCount.compareAndSet(current, managedComRootTransitionCount)
            ) continue
            var publishedState = current
            try {
                // A native AddRef may escape a borrowed call while a tracker pin still keeps
                // the target alive. Publish its independent COM root before removing that pin.
                if (current.isBorrowReadyReferenceCount() && current.managedComReferenceCount() > 1 &&
                    tryPin(null)
                ) {
                    publishedState = current.managedComReferenceCount().toLong()
                }
                if (pegged != null) trackerPegged = pegged
                if (trackerReferenceCount > 0 &&
                    (trackerPegged || ReferenceTrackerManager.isGlobalPeggingEnabled)
                ) {
                    tryPinTracker()
                } else {
                    unpinTracker()
                }
            } finally {
                referenceCount.store(publishedState)
            }
            return
        }
    }

    /** Called with the normal count in transition and the managed baseline already released. */
    private fun finishBaselineRelease(allowScopedReuse: Boolean = false) {
        if (publishBaselineRelease()) cleanupOnce(allowScopedReuse)
    }

    private fun publishBaselineRelease(): Boolean =
        if (trackerReferenceCount > 0) {
            // The tracker owns the ABI allocation, with no borrowed-call exit.
            referenceCount.store(1L)
            false
        } else {
            referenceCount.store(0L)
            true
        }

    fun <T> queryInterface(
        requestedInterfaceId: Guid,
        resolveTarget: (Guid) -> T?,
    ): ManagedComQueryResult<T> {
        val target = resolveTarget(requestedInterfaceId)
            ?: return ManagedComQueryResult(KnownHResults.E_NOINTERFACE, null)
        if (addBorrowedReference(allowTrackerControl = requestedInterfaceId.isTrackerControl()) == 0) {
            return ManagedComQueryResult(KnownHResults.E_POINTER, null)
        }
        return ManagedComQueryResult(KnownHResults.S_OK, target)
    }

    fun currentReferenceCount(): Int {
        if (!tryBeginInboundCachePublication()) return 0
        return try {
            currentReferenceCountWithStorageLease()
        } finally {
            endInboundCachePublication()
        }
    }

    private fun currentReferenceCountWithStorageLease(): Int {
        while (true) {
            val current = referenceCount.load()
            if (current != managedComRootTransitionCount) {
                return visibleReferenceCount(current)
            }
        }
    }

    internal fun currentTrackerReferenceCount(): Int = trackerReferenceCount

    fun attachReferenceCounter(
        objectMemory: RawAddress,
        objectMemoryView: OwnedNativeAllocation? = null,
        objectMemoryOffsetBytes: Long = 0L,
    ) {
        referenceCount.attach(objectMemory, objectMemoryView, objectMemoryOffsetBytes)
    }

    fun detachReferenceCounter(
        objectMemory: RawAddress,
        objectMemoryView: OwnedNativeAllocation? = null,
        objectMemoryOffsetBytes: Long = 0L,
    ) {
        referenceCount.detach(objectMemory, objectMemoryView, objectMemoryOffsetBytes)
    }

    internal fun tryBeginInboundCachePublication(): Boolean {
        while (true) {
            val state = cleanupPublicationState.value
            if (state == managedComHostClosedState) {
                return false
            }
            check(state in managedComHostOpenState until Int.MAX_VALUE) {
                "Managed COM host publication count is invalid: $state."
            }
            val publishingState = if (state == managedComHostOpenState) {
                managedComHostPublishedState + 1
            } else {
                state + 1
            }
            if (cleanupPublicationState.compareAndSet(state, publishingState)) {
                return true
            }
        }
    }

    internal fun endInboundCachePublication() {
        while (true) {
            val state = cleanupPublicationState.value
            check(state > managedComHostPublishedState) {
                "Managed COM host publication count is invalid: $state."
            }
            if (cleanupPublicationState.compareAndSet(state, state - 1)) {
                return
            }
        }
    }

    private fun cleanupOnce(allowScopedReuse: Boolean = false) {
        if (
            cleanupPublicationState.compareAndSet(
                managedComHostOpenState,
                managedComHostClosedState,
            )
        ) {
            // The host owns the counter's native storage. Detach managed access
            // before destroying that storage or invoking reentrant cleanup hooks,
            // just as CsWinRT's lifecycle gate precedes native resource release.
            disposeClosedHost(wasPublished = false, allowScopedReuse = allowScopedReuse)
            return
        }

        cleanupPublishedOnce(allowScopedReuse)
    }

    private fun cleanupPublishedOnce(allowScopedReuse: Boolean) {
        while (true) {
            val state = cleanupPublicationState.value
            if (state == managedComHostClosedState) {
                return
            }
            if (state != managedComHostPublishedState) {
                continue
            }
            if (
                cleanupPublicationState.compareAndSet(
                    managedComHostPublishedState,
                    managedComHostClosedState,
                )
            ) {
                disposeClosedHost(wasPublished = true, allowScopedReuse = allowScopedReuse)
                return
            }
        }
    }

    // Only a closed, baseline-released delegate with no tracker owners can be
    // recycled. Keep publication closed until its new target and ABI are ready.
    internal fun prepareRecycledNativeReference() {
        referenceCount.store(2L)
        trackerPegged = false
    }

    internal fun publishRecycledNativeReference(publishInboundBinding: Boolean = true) {
        cleanupPublicationState.value = if (publishInboundBinding) managedComHostPublishedState else managedComHostOpenState
    }

    private fun visibleReferenceCount(state: Long): Int =
        (
            state.managedComReferenceCount() -
                baselineReleased.value
        ).coerceAtLeast(0)

    internal class Standalone(
        private val cleanup: () -> Unit,
        private val rootReference: ManagedComRootReference,
        borrowReady: Boolean = false,
        referenceCounterStorage: RawAddress = RawAddress.Null,
        referenceCounterStorageView: OwnedNativeAllocation? = null,
        referenceCounterStorageOffsetBytes: Long = 0L,
        initialNativeReference: Boolean = false,
    ) : ManagedComHostState(
        borrowReady, referenceCounterStorage, referenceCounterStorageView, referenceCounterStorageOffsetBytes,
        initialNativeReference,
    ) {
        constructor(cleanup: () -> Unit) : this(cleanup, PermanentlyPinnedManagedComRootReference)

        private val ownsReferenceCounterStorage = referenceCounterStorage.value == 0L

        override fun disposeClosedHost(wasPublished: Boolean, allowScopedReuse: Boolean) {
            if (wasPublished && rootReference is ManagedComInboundBinding) clearManagedComInboundHotEntry(rootReference)
            try {
                disposeReferenceCounterStorage(ownsReferenceCounterStorage)
            } finally {
                cleanup()
            }
        }

        override fun tryPin(knownManagedValue: Any?): Boolean = rootReference.tryPin(knownManagedValue)
        override fun unpin() = rootReference.unpin()
        override fun tryPinTracker(): Boolean = rootReference.tryPinTracker()
        override fun unpinTracker() = rootReference.unpinTracker()
        override val trackerPinMayBeSoleRoot: Boolean get() = rootReference.trackerPinMayBeSoleRoot
    }
}

private const val managedComHostOpenState = 0
private const val managedComHostPublishedState = 1
private const val managedComHostClosedState = -1

private fun Guid.isTrackerControl(): Boolean = this == IID.IUnknown || this == IID.IReferenceTrackerTarget

private fun Long.isBorrowReadyReferenceCount(): Boolean =
    this and managedComBorrowReadyReferenceFlag != 0L

// As with the borrow flag, exclude the all-ones transition sentinel first.
private fun Long.isTrackerControlReferenceCount(): Boolean =
    this and managedComTrackerControlFlag != 0L

private fun Long.managedComReferenceCount(): Int =
    (this and managedComReferenceCountMask).toInt()

private fun Long.withManagedComReferenceCount(count: Int): Long =
    (this and managedComReferenceCountMask.inv()) or count.toLong()
