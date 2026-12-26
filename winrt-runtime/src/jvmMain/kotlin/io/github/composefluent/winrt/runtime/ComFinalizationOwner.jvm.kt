package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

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
    @PublishedApi internal actual val eagerSupport = support
    private val leases = atomic(0)
    protected fun seedLeases(count: Int) { leases.value = count }
    protected fun leaseCount(): Int = leases.value
    protected var published: RawComObjectReferenceSupport? = null
    @PublishedApi internal actual val installedSupport: RawComObjectReferenceSupport?
        get() = eagerSupport ?: if (leases.value == PROMOTED) published else null
    @PublishedApi internal actual val ownerIsDisposed: Boolean
        get() {
            eagerSupport?.let { return it.isDisposed }
            val count = leases.value
            return if (count == PROMOTED) published!!.isDisposed else count < 0
        }
    protected actual fun changeCompactLeases(expected: Int, updated: Int): Boolean =
        leases.compareAndSet(expected, updated)

    protected var registration: Any = if (support == null) {
        registerEmbeddedPointer(this, RawAddress(registration as Long))
    } else createComPtrFinalizationRegistration(this, support)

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
): ComPtr {
    if (PlatformAbi.isNull(raw) || marshalingType == WinRTObjectReferenceMarshalingType.Standard)
        return ComPtr.createForOwnedAbi(raw, interfaceId, marshalingType)
    return ComWrappersSupport.withProjectionFailureCleanup(raw.asRawAddress()) {
        if (marshalingType == WinRTObjectReferenceMarshalingType.Agile || ComThreadingSupport.isFreeThreaded(raw))
            JvmAgileOwner(interfaceId, raw)
        else null
    } ?: ComPtr.createForOwnedAbi(raw, interfaceId, WinRTObjectReferenceMarshalingType.Standard)
}

private class JvmAgileOwner(id: Guid, raw: RawComPtr) : ComPtr.AgilePointerOwner(id, raw, raw.value) {
    fun inheritUnpublishedLeases(count: Int) = seedLeases(count)

    override fun beginPointerCall() =
        beginAgileLease({ leaseCount() }, ::changeCompactLeases, { published!!.beginCall() })

    override fun endPointerCall() =
        endAgileLease({ leaseCount() }, ::changeCompactLeases, { published!!.endCall() }, ::release)

    override fun establishCallSupport(): RawComObjectReferenceSupport {
        installedSupport?.let { return it }
        return synchronized(this) {
            published?.let { return it }
            val closed = leaseCount() < 0
            val state = RawComObjectReferenceSupport.create(
                pointer = ownedPointer, knownInterfaceId = interfaceId,
                interfaceIdLowBits = interfaceId.abiLowBits, interfaceIdHighBits = interfaceId.abiHighBits,
                knownFreeThreaded = true, preventReleaseOnDispose = closed,
            )
            if (closed) {
                state.close()
                return state
            }
            val full = createComPtrFinalizationRegistration(this, state)
            disarmEmbeddedPointer(registration)
            registration = full
            published = state
            while (true) {
                val count = leaseCount()
                state.initializeUnpublishedCallCount(count)
                if (changeCompactLeases(count, PROMOTED)) break
            }
            state
        }
    }

    override fun close() {
        var immediate = false
        var promoted = false
        synchronized(this) {
            closeAgileLease({ leaseCount() }, ::changeCompactLeases, { promoted = true }, { immediate = true })
        }
        if (promoted) closeRegistration(published!!)
        if (immediate) release()
    }

    private fun release() {
        disarmEmbeddedPointer(registration)
        releaseAfterTracking { disposeComAbi(ownedPointer.asRawAddress()) }
    }
}

internal actual fun createEventPublisherOwner(weak: RawComPtr): ComPtr =
    createProjectedResultOwner(weak, IID.IWeakReference, WinRTObjectReferenceMarshalingType.Unknown)

internal actual fun marshalBorrowedProjectionReference(reference: ComObjectReference): WinRTProjectionMarshaler =
    WinRTProjectionMarshaler.borrowed(reference)

@PublishedApi internal actual fun generatedDelegateIsDisposed(reference: ComObjectReference): Boolean =
    (reference as WinRTGeneratedDelegateReference).bindingIsDisposed()

internal actual fun constructGeneratedDelegate(
    pointer: RawComPtr,
    interfaceId: Guid,
    policy: WinRTObjectReferenceMarshalingType,
    factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
): WinRTGeneratedDelegateReference =
    constructDelegateWithOwner(createProjectedResultOwner(pointer, interfaceId, policy), factory)

internal actual fun constructUnpublishedGeneratedDelegate(
    pointer: RawComPtr, interfaceId: Guid,
    invocation: WinRTTemporaryDelegateInvocation?,
    policy: WinRTObjectReferenceMarshalingType,
    factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
): WinRTGeneratedDelegateReference = constructGeneratedDelegate(pointer, interfaceId, policy, factory)

// JVM RCWs already hold a persistent ComPtr backed by the Java Cleaner.
internal actual fun WinRTGeneratedDelegateReference.persistUnpublishedOwnership() = Unit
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

internal actual fun exportEmbeddedPointer(id: Guid, pointer: RawComPtr, registration: Any): ComPtr.AgilePointerOwner =
    JvmAgileOwner(id, pointer).also { disarmEmbeddedPointer(registration) }

internal actual fun seedEmbeddedLeases(owner: ComPtr.AgilePointerOwner, count: Int) =
    (owner as JvmAgileOwner).inheritUnpublishedLeases(count)
