package io.github.composefluent.winrt.runtime

import java.lang.ref.Reference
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

    protected var registration: Any = if (registration === OwnedByEventCache) OwnedByEventCache else if (support == null) {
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

private class JvmAgileOwner(id: Guid, raw: RawComPtr, registration: Any = raw.value) :
    ComPtr.AgilePointerOwner(id, raw, registration) {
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
            if (registration !== OwnedByEventCache) {
                val full = createComPtrFinalizationRegistration(this, state)
                disarmEmbeddedPointer(registration)
                registration = full
            }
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
        if (promoted) {
            if (registration === OwnedByEventCache) published!!.close() else closeRegistration(published!!)
        }
        if (immediate) release()
    }

    private fun release() {
        if (registration !== OwnedByEventCache) disarmEmbeddedPointer(registration)
        releaseAfterTracking { disposeComAbi(ownedPointer.asRawAddress()) }
    }
}

// The cache closes both rejected candidates and evicted entries. Keep call leases for concurrent Resolve.
private object OwnedByEventCache

internal actual fun createEventPublisherOwner(weak: RawComPtr): ComPtr =
    ComWrappersSupport.withProjectionFailureCleanup(weak.asRawAddress()) {
        if (ComThreadingSupport.isFreeThreaded(weak)) JvmAgileOwner(IID.IWeakReference, weak, OwnedByEventCache)
        else null
    } ?: ComPtr.createForOwnedAbi(weak, IID.IWeakReference, WinRTObjectReferenceMarshalingType.Standard)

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

private val temporaryShells = ThreadLocal.withInitial(::JvmTemporaryDelegateShell)

private class JvmTemporaryDelegateShell {
    private var type: WinRTTemporaryDelegateInvocation? = null
    private var spare: WinRTGeneratedDelegateReference? = null
    private var otherType: WinRTTemporaryDelegateInvocation? = null
    private var otherSpare: WinRTGeneratedDelegateReference? = null

    fun take(invocation: WinRTTemporaryDelegateInvocation): WinRTGeneratedDelegateReference? {
        if (type === invocation) return spare.also { spare = null }
        if (otherType !== invocation) return null
        return otherSpare.also { otherSpare = null }
    }

    fun keep(invocation: WinRTTemporaryDelegateInvocation, value: WinRTGeneratedDelegateReference) {
        if (type !== invocation) {
            if (spare != null) {
                otherType = type
                otherSpare = spare
            }
            type = invocation
        }
        spare = value
    }
}

internal actual fun constructUnpublishedGeneratedDelegate(
    pointer: RawComPtr, interfaceId: Guid,
    invocation: WinRTTemporaryDelegateInvocation?,
    policy: WinRTObjectReferenceMarshalingType,
    factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
): WinRTGeneratedDelegateReference {
    val raw = pointer.asRawAddress()
    val agile = policy == WinRTObjectReferenceMarshalingType.Agile ||
        policy == WinRTObjectReferenceMarshalingType.Unknown &&
        ComWrappersSupport.withProjectionFailureCleanup(raw) { ComThreadingSupport.isFreeThreaded(pointer) }
    if (!agile) return constructGeneratedDelegate(pointer, interfaceId, WinRTObjectReferenceMarshalingType.Standard, factory)
    return ComWrappersSupport.withProjectionFailureCleanup(raw) {
        val previous = if (invocation != null && invocation.reusesUnobservedShells) temporaryShells.get().take(invocation) else null
        if (previous != null) previous.also { it.rebindUnpublishedShell(pointer) }
        else factory(null).also { it.bind(pointer, invocation != null) }
    }
}

private object UnpublishedBinding
private object IdentityBinding
private object ReleasedBinding
private const val UNBOUND = -1
private const val CANCELLED = -2
private const val CLEARED_STANDARD = -3

internal actual fun WinRTGeneratedDelegateReference.persistUnpublishedOwnership() {
    if (delegateBinding === UnpublishedBinding) persistBinding(UnpublishedBinding)
}

internal actual fun WinRTGeneratedDelegateReference.finishScopedOwnership(removed: Boolean, invocation: WinRTTemporaryDelegateInvocation?) {
    val reserved = invocation != null && directOwner == null
    if (removed && reserved && invocation.reusesUnobservedShells && retireForReuse(invocation)) return
    try {
        if (reserved) endDelegateCall()
    } finally {
        if (removed || privateAfterClear()) close()
    }
}

actual abstract class WinRTGeneratedDelegateReference actual constructor(owner: WinRTObjectReferenceOwner?) :
    WinRTProjectedReference(owner as ComPtr?) {
    private val leases = atomic(UNBOUND)
    private var raw = PlatformAbi.nullComPtr

    // Retirement under the identity lock proved that nobody observed this
    // wrapper. Keep only its private reservation across calls, never a COM count.
    internal fun retireForReuse(invocation: WinRTTemporaryDelegateInvocation): Boolean {
        if (delegateBinding !== UnpublishedBinding || leases.value != 1) return false
        val previous = raw
        raw = PlatformAbi.nullComPtr
        temporaryShells.get().keep(invocation, this)
        releaseTemporaryDelegatePointer(previous.asRawAddress())
        return true
    }

    internal fun rebindUnpublishedShell(pointer: RawComPtr) {
        raw = pointer
    }

    internal fun bind(pointer: RawComPtr, reserve: Boolean) {
        check(directOwner == null && changeDelegateBinding(null, UnpublishedBinding)) { "Delegate already bound." }
        raw = pointer
        check(leases.compareAndSet(UNBOUND, if (reserve) 1 else 0)) { "Delegate closed during construction." }
    }

    internal fun transferBindingToIdentity() = changeDelegateBinding(UnpublishedBinding, IdentityBinding)

    internal fun detachBindingFromIdentity(persist: Boolean) {
        if (persist) persistBinding(IdentityBinding)
        else check(changeDelegateBinding(IdentityBinding, UnpublishedBinding))
    }

    internal fun persistBinding(expected: Any) {
        val cleaner = registerEmbeddedPointer(this, raw.asRawAddress())
        if (!changeDelegateBinding(expected, cleaner)) disarmEmbeddedPointer(cleaner)
        Reference.reachabilityFence(this)
    }

    internal fun noteClearedInvocation() {
        if (directOwner != null) leases.value = CLEARED_STANDARD
    }

    internal fun privateAfterClear() = leases.value == CLEARED_STANDARD || delegateBinding === UnpublishedBinding

    private fun promotedReference() = delegateBinding as ComObjectReference
    private fun promotedOwner() = promotedReference().comPtr

    @PublishedApi internal actual fun materializeOwner(): ComPtr {
        directOwner?.let { return it }
        if (leases.value == PROMOTED) return promotedOwner()
        return withObjectReferenceLock(this) {
            val count = leases.value
            if (count == PROMOTED) return@withObjectReferenceLock promotedOwner()
            if (count == UNBOUND || count == CANCELLED) throwDisposedObjectReference()
            if (count < 0) {
                return@withObjectReferenceLock ComPtr.create(raw, interfaceId, ComOwnershipMode.Borrowed, knownFreeThreaded = true)
                    .also { it.close() }
            }
            if (delegateBinding === IdentityBinding) ComWrappersSupport.detachIdentityOwnership(raw.value, this, persist = true)
            persistUnpublishedOwnership()
            val owner = exportEmbeddedPointer(interfaceId, raw, checkNotNull(delegateBinding))
            delegateBinding = ComObjectReference(owner)
            // Calls can enter or leave during export. Publish the exact count with the owner.
            while (true) {
                val live = leases.value
                seedEmbeddedLeases(owner, live)
                if (leases.compareAndSet(live, PROMOTED)) break
            }
            owner
        }
    }

    internal actual fun existingBindingOwner(): ComPtr? =
        directOwner ?: if (leases.value == PROMOTED) promotedOwner() else null

    internal actual fun referenceForInterfaces(): ComObjectReference {
        if (directOwner != null) return this
        materializeOwner()
        if (leases.value != PROMOTED) throwDisposedObjectReference()
        return promotedReference()
    }

    @PublishedApi internal actual fun borrowPointer(): RawComPtr {
        directOwner?.let { return it.resolvePointer() }
        if (bindingIsDisposed()) throwDisposedObjectReference()
        return raw
    }

    @PublishedApi internal actual val leasedPointer: RawComPtr
        get() = directOwner?.pointerForActiveCall() ?: raw

    @PublishedApi internal actual fun beginDelegateCall() {
        directOwner?.let { return it.support.beginCall() }
        beginAgileLease({ leases.value }, { old, new -> leases.compareAndSet(old, new) }, { promotedOwner().beginCompactCall() })
    }

    @PublishedApi internal actual fun endDelegateCall() {
        try {
            directOwner?.let { return it.support.endCall() }
            endAgileLease({ leases.value }, { old, new -> leases.compareAndSet(old, new) },
                { promotedOwner().endCompactCall() }, ::releaseBinding)
        } finally {
            Reference.reachabilityFence(this)
        }
    }

    internal actual fun ownsAgileDelegatePointer(pointer: Long): Boolean =
        leases.value in 0 until RawComObjectReferenceSupport.CALL_COUNT_MASK && raw.value == pointer

    internal actual fun bindingIsDisposed(): Boolean {
        directOwner?.let { return it.isDisposed }
        val count = leases.value
        return if (count == PROMOTED) promotedOwner().isDisposed else count < 0
    }

    internal actual fun closeBinding() {
        directOwner?.let { return it.close() }
        if (leases.compareAndSet(UNBOUND, CANCELLED)) return
        var release = false
        var promoted = false
        withObjectReferenceLock(this) {
            closeAgileLease({ leases.value }, { old, new -> leases.compareAndSet(old, new) },
                { promoted = true }, { release = true })
        }
        if (promoted) promotedReference().close()
        if (release) releaseBinding()
    }

    private fun releaseBinding() {
        while (true) {
            val binding = checkNotNull(delegateBinding)
            if (binding === IdentityBinding) {
                ComWrappersSupport.detachIdentityOwnership(raw.value, this, persist = false)
                continue
            }
            if (!changeDelegateBinding(binding, ReleasedBinding)) continue
            if (binding !== UnpublishedBinding) disarmEmbeddedPointer(binding)
            Reference.reachabilityFence(this)
            releaseAfterTracking { disposeComAbi(raw.asRawAddress()) }
            return
        }
    }
}

internal actual fun exportEmbeddedPointer(id: Guid, pointer: RawComPtr, registration: Any): ComPtr.AgilePointerOwner =
    JvmAgileOwner(id, pointer).also { disarmEmbeddedPointer(registration) }

internal actual fun seedEmbeddedLeases(owner: ComPtr.AgilePointerOwner, count: Int) =
    (owner as JvmAgileOwner).inheritUnpublishedLeases(count)
