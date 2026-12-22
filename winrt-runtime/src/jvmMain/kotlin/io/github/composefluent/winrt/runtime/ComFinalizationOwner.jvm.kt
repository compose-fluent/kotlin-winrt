package io.github.composefluent.winrt.runtime

// JVM's existing Cleaner retains RawComObjectReferenceSupport. No extra instance state.
@PublishedApi
internal actual abstract class ComFinalizationOwner actual constructor() {
    internal actual fun retainFinalizerStateIfRequired(state: RawComObjectReferenceSupport) = Unit

    internal actual fun releaseFinalizerOwnedLocalPointer(pointer: RawAddress, identity: RawAddress) {
        if (!tryReleaseManagedCcwReference(identity)) WinRTPlatformApi.releaseRaw(pointer)
    }

    internal actual fun releaseFinalizerOwnedPointer(pointer: RawAddress) {
        WinRTPlatformApi.releaseRaw(pointer)
    }
}

@PublishedApi
internal actual abstract class ComPtrRegistrationOwner actual constructor(
    support: RawComObjectReferenceSupport?, registration: Any?,
) {
    // Every JVM pointer registration has detached lifecycle state.
    private val state = checkNotNull(support)
    @PublishedApi internal actual val eagerSupport: RawComObjectReferenceSupport? get() = state
    @PublishedApi internal actual val installedSupport: RawComObjectReferenceSupport? get() = state
    @PublishedApi internal actual val ownerIsDisposed: Boolean get() = state.isDisposed
    protected actual fun changeCompactLeases(expected: Int, updated: Int): Boolean = false

    // Explicit close unlinks this exact phantom registration on the JVM.
    private val registration = registration ?: createComPtrFinalizationRegistration(this, state)

    @kotlin.concurrent.Volatile
    private var trackerTargets: JvmTrackerTargets? = null

    internal actual fun getOrCreateTrackerSourceReference(): PlatformManagedWeakReference<ReferenceTrackerSource> {
        trackerTargets?.let { return it.weakTargets }
        return ComPtrTrackerSourceInitialization.lock.withLock {
            (trackerTargets ?: JvmTrackerTargets(registration).also { trackerTargets = it }).weakTargets
        }
    }

    protected actual fun closeRegistration(support: RawComObjectReferenceSupport) {
        closeComPtrFinalizationRegistration(registration, support)
    }
}

@PublishedApi
internal actual fun createProjectedResultOwner(
    raw: RawComPtr,
    interfaceId: Guid,
    marshalingType: WinRTObjectReferenceMarshalingType,
): ComPtr = ComPtr.createForOwnedAbi(raw, interfaceId, marshalingType)

internal actual fun marshalBorrowedProjectionReference(reference: ComObjectReference): WinRTProjectionMarshaler =
    WinRTProjectionMarshaler.borrowed(reference)

@PublishedApi internal actual fun generatedDelegateIsDisposed(reference: ComObjectReference): Boolean =
    (reference as WinRTGeneratedDelegateReference).bindingIsDisposed()

internal actual fun constructGeneratedDelegate(
    pointer: RawComPtr,
    interfaceId: Guid,
    factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
): WinRTGeneratedDelegateReference =
    constructDelegateWithOwner(createProjectedResultOwner(pointer, interfaceId, WinRTObjectReferenceMarshalingType.Unknown), factory)

internal actual fun constructUnpublishedGeneratedDelegate(
    pointer: RawComPtr, interfaceId: Guid,
    invocation: WinRTTemporaryDelegateInvocation?,
    factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
): WinRTGeneratedDelegateReference = constructGeneratedDelegate(pointer, interfaceId, factory)

// JVM RCWs already hold a persistent ComPtr backed by the Java Cleaner.
internal actual fun WinRTGeneratedDelegateReference.persistUnpublishedOwnership() = Unit
internal actual fun WinRTGeneratedDelegateReference.endScopedCall(removed: Boolean, invocation: WinRTTemporaryDelegateInvocation) {
    try {
        endDelegateCall()
    } finally {
        finishScopedOwnership(removed, invocation)
    }
}

internal actual fun WinRTGeneratedDelegateReference.finishScopedOwnership(removed: Boolean, invocation: WinRTTemporaryDelegateInvocation?) {
    if (removed) close()
}

actual abstract class WinRTGeneratedDelegateReference actual constructor(owner: WinRTObjectReferenceOwner?) :
    WinRTProjectedReference(owner as ComPtr?) {
    @PublishedApi internal actual fun materializeOwner(): ComPtr = directOwner ?: throwDisposedObjectReference()
    internal actual fun existingBindingOwner(): ComPtr? = materializeOwner()
    internal actual fun referenceForInterfaces(): ComObjectReference = this
    @PublishedApi internal actual fun borrowPointer(): RawComPtr = materializeOwner().resolvePointer()
    @PublishedApi internal actual val leasedPointer: RawComPtr get() = materializeOwner().pointerForActiveCall()
    @PublishedApi internal actual fun beginDelegateCall() = materializeOwner().support.beginCall()
    @PublishedApi internal actual fun endDelegateCall() = materializeOwner().support.endCall()
    // JVM delegates dispatch through their standard or context-bound ComPtr.
    internal actual fun ownsAgileDelegatePointer(pointer: Long): Boolean = false
    internal actual fun bindingIsDisposed(): Boolean = directOwner?.isDisposed != false
    internal actual fun closeBinding() { directOwner?.close() }
}
