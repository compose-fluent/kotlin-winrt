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
    internal fun getOrCreateTrackerSourceReference(): PlatformManagedWeakReference<ReferenceTrackerSource>
    protected fun closeRegistration(support: RawComObjectReferenceSupport)
}

/** Consumes one reference, including construction failure, in the receiving apartment. */
internal expect fun createProjectedResultOwner(
    raw: RawComPtr,
    interfaceId: Guid,
    marshalingType: WinRTObjectReferenceMarshalingType,
): ComPtr

// The weak link can live on its referent. Neither may point back to the owner's cleaner.
internal class ComPtrTrackerTargets : ReferenceTrackerSource() {
    val weakTargets = PlatformManagedWeakReference<ReferenceTrackerSource>(this)
}
