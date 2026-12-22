package io.github.composefluent.winrt.runtime

/** Target-specific storage for an owned pointer's finalization, separate from call leases. */
@PublishedApi
internal expect abstract class ComFinalizationOwner() {
    internal fun retainFinalizerStateIfRequired(state: RawComObjectReferenceSupport)

    internal fun releaseFinalizerOwnedPointer(pointer: RawAddress)
    internal fun releaseFinalizerOwnedLocalPointer(pointer: RawAddress, identity: RawAddress)
}

/** Each platform owns the registration that keeps a ComPtr cleanable. */
@PublishedApi
internal expect abstract class ComPtrRegistrationOwner(support: RawComObjectReferenceSupport?, registration: Any?) {
    @PublishedApi internal val eagerSupport: RawComObjectReferenceSupport?
    @PublishedApi internal val installedSupport: RawComObjectReferenceSupport?
    @PublishedApi internal val ownerIsDisposed: Boolean
    protected fun changeCompactLeases(expected: Int, updated: Int): Boolean
    internal fun getOrCreateTrackerSourceReference(): PlatformManagedWeakReference<ReferenceTrackerSource>
    protected fun closeRegistration(support: RawComObjectReferenceSupport)
}

/** Consumes one reference, including construction failure, in the receiving apartment. */
@PublishedApi
internal expect fun createProjectedResultOwner(
    raw: RawComPtr,
    interfaceId: Guid,
    marshalingType: WinRTObjectReferenceMarshalingType,
): ComPtr

/**
 * Consumes the IWeakReference result. Only the publisher cache may own it.
 * Close on failed admission, replacement, last removal and drain.
 */
internal expect fun createEventPublisherOwner(weak: RawComPtr): ComPtr

/** Called under the graph lock. Transfer only confirmed finalizers, without running any COM work. */
internal expect fun enqueueCollectedTrackerOwners(
    entry: ReferenceTrackerGraph.Entry,
    releases: FinalizerReleaseBatch,
)
