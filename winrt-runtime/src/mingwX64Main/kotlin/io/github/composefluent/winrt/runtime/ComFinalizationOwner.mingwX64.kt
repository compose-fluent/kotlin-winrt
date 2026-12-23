@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlin.native.internal.GCUnsafeCall
import kotlin.native.internal.NativePtr
import kotlin.native.internal.ref.createRetainedExternalRCRef
import kotlin.native.internal.ref.dereferenceExternalRCRef
import kotlin.native.internal.ref.disposeExternalRCRef
import kotlin.native.internal.ref.releaseExternalRCRef

/**
 * C++/WinRT's ordinary owner contains a native pointer, without a managed GC root.
 * Keep that property for agile, untracked owners; acquire a root only on promotion.
 */
@PublishedApi
internal actual abstract class ComFinalizationOwner actual constructor() {
    @kotlin.concurrent.Volatile
    private var pointerCleaner: Any? = null

    internal fun createPointerCleaner(type: NativePtr, pointer: RawAddress): Any {
        val cleaner = newAgilePointerCleaner(type, pointer)
        pointerCleaner = cleaner
        return cleaner
    }

    internal fun usePointerCleaner(cleaner: Any) {
        pointerCleaner = cleaner
    }

    internal actual fun retainFinalizerStateIfRequired(state: RawComObjectReferenceSupport) {
        // Retaining the Cleaner owns its untraced action record through promotion
        // and concurrent close; the record address need not be duplicated on state.
        val cleaner = pointerCleaner ?: return
        try {
            val record = nativePointerCleanerRecord(cleaner)
            val retained = createRetainedExternalRCRef(state)
            if (!nativePromotePointerCleaner(record, retained)) {
                releaseExternalRCRef(retained)
                disposeExternalRCRef(retained)
            }
            // A promoted action now retains state. Break state -> Cleaner before
            // returning, leaving the ComPtr as the Cleaner owner as on the full path.
            pointerCleaner = null
        } finally {
            winRTKeepAlive(cleaner)
        }
    }

    internal actual fun releaseFinalizerOwnedLocalPointer(pointer: RawAddress, identity: RawAddress) =
        withClaimedRegistration(pointerCleaner) {
            if (!tryReleaseManagedCcwReference(identity)) WinRTPlatformApi.releaseRaw(pointer)
        }

    internal actual fun releaseFinalizerOwnedPointer(pointer: RawAddress) =
        releaseRegisteredPointer(pointerCleaner, pointer)
}

internal fun newAgilePointerCleaner(type: NativePtr, pointer: RawAddress): Any =
    nativeCreatePointerCleaner(type, PointerFinalizerTypes.pointer, nativeAddressBits(pointer.value))

internal fun createCompactDelegateBaselineRegistration(address: Long): Any =
    nativeCreatePointerCleaner(comPtrCleanerType, PointerFinalizerTypes.delegateBaseline, nativeAddressBits(address))

internal fun disarmCompactDelegateBaselineRegistration(cleaner: Any) {
    try {
        check(nativeClaimPointerCleaner(nativePointerCleanerRecord(cleaner)))
    } finally {
        winRTKeepAlive(cleaner)
    }
}

private fun releaseRegisteredPointer(cleaner: Any?, pointer: RawAddress) =
    withClaimedRegistration(cleaner) { WinRTPlatformApi.releaseRaw(pointer) }

internal fun releaseOwnedAsyncAfterTracking(pointer: RawAddress) {
    releaseAfterTracking { WinRTPlatformApi.releaseRaw(pointer) }
}

private inline fun withClaimedRegistration(cleaner: Any?, release: () -> Unit) {
    try {
        if (cleaner == null || nativeClaimPointerCleaner(nativePointerCleanerRecord(cleaner))) {
            release()
        }
    } finally {
        winRTKeepAlive(cleaner)
    }
}

internal class AgileParameterMarshaler(pointer: RawAddress, cleanerType: NativePtr) :
    WinRTProjectionMarshaler.PlatformOwned(pointer) {
    private val cleaner = newAgilePointerCleaner(cleanerType, pointer)

    override fun close() = releaseRegisteredPointer(cleaner, abi)
}

// An ordinary zero-field Function0 supplies its real TypeInfo. The C payload has
// no managed pointers. It is seen as a non-heap object only on the invoking stack;
// never store it in a managed heap/global/weak slot or capture it in a callback.
private class PointerFinalizerAction : () -> Unit {
    override fun invoke() = runPointerFinalizer(this) {
        val handle = nativeTakePointerFinalizerState(this)
        if (handle.toLong() != 0L) {
            val state = dereferenceExternalRCRef(handle) as RawComObjectReferenceSupport
            releaseExternalRCRef(handle)
            disposeExternalRCRef(handle)
            closeComPtrSupportFromFinalizer(state)
        } else {
            val pointer = RawAddress(nativeTakePointerFinalizerPointer(this).toLong())
            if (!PlatformAbi.isNull(pointer)) WaitedFinalizerReleases.releaseAgilePointer(pointer)
        }
    }
}

// The CCW's managed baseline and an external IUnknown reference have distinct
// release operations. Both can use the same root-free native cleanup storage.
private class DelegateBaselineFinalizerAction : () -> Unit {
    override fun invoke() = runPointerFinalizer(this) {
        val primary = nativeTakePointerFinalizerPointer(this).toLong()
        if (primary != 0L && !WaitedFinalizerReleases.deferForTrackingOrWait { releaseCollectedDelegateBaseline(primary) }) {
            releaseCollectedDelegateBaseline(primary)
        }
    }
}

private inline fun runPointerFinalizer(action: Any, release: () -> Unit) {
    val invocation = nativeBeginPointerFinalizer()
    try {
        release()
    } catch (_: Throwable) {
        // Same exception boundary as the standard Kotlin Cleaner action.
    } finally {
        nativeRetirePointerFinalizer(action, invocation)
    }
}

private object PointerFinalizerTypes {
    val pointer = checkedType(PointerFinalizerAction())
    val delegateBaseline = checkedType(DelegateBaselineFinalizerAction())

    init {
        check(nativeInitializePointerFinalizers()) { "Unable to initialize native pointer finalizers" }
    }

    private fun checkedType(prototype: Any): NativePtr = nativePointerFinalizerType(prototype).also {
        check(it.toLong() != 0L) { "Unsupported Kotlin/Native pointer finalizer layout" }
    }
}

@GCUnsafeCall("kotlin_winrt_pointer_finalizer_type")
private external fun nativePointerFinalizerType(prototype: Any): NativePtr
@GCUnsafeCall("kotlin_winrt_initialize_pointer_finalizers")
private external fun nativeInitializePointerFinalizers(): Boolean
@GCUnsafeCall("kotlin_winrt_create_pointer_cleaner")
private external fun nativeCreatePointerCleaner(cleanerType: NativePtr, actionType: NativePtr, pointer: NativePtr): Any
@GCUnsafeCall("kotlin_winrt_disarm_context_cleaner")
private external fun nativeDisarmContextCleaner(cleaner: Any, type: NativePtr, empty: () -> Unit): NativePtr
@GCUnsafeCall("kotlin_winrt_pointer_cleaner_record")
private external fun nativePointerCleanerRecord(cleaner: Any): NativePtr
@GCUnsafeCall("kotlin_winrt_promote_pointer_cleaner")
private external fun nativePromotePointerCleaner(record: NativePtr, state: NativePtr): Boolean
@GCUnsafeCall("kotlin_winrt_claim_pointer_cleaner")
private external fun nativeClaimPointerCleaner(record: NativePtr): Boolean
@GCUnsafeCall("kotlin_winrt_begin_pointer_finalizer")
private external fun nativeBeginPointerFinalizer(): NativePtr
@GCUnsafeCall("kotlin_winrt_take_pointer_finalizer_state")
private external fun nativeTakePointerFinalizerState(action: Any): NativePtr
@GCUnsafeCall("kotlin_winrt_take_pointer_finalizer_pointer")
private external fun nativeTakePointerFinalizerPointer(action: Any): NativePtr
@GCUnsafeCall("kotlin_winrt_retire_pointer_finalizer")
private external fun nativeRetirePointerFinalizer(action: Any, invocation: NativePtr)

@PublishedApi
internal actual abstract class ComPtrRegistrationOwner actual constructor(
    support: RawComObjectReferenceSupport?, registration: Any?,
) {
    // The generated receiver lease and weak-cache validator both read this
    // immutable field. Only projected agile results use the inline count.
    @PublishedApi internal actual val eagerSupport = support
    private val compactLeases = atomic(0)

    protected fun compactLeaseCount(): Int = compactLeases.value
    protected fun initializeUnpublishedCompactLeases(count: Int) { compactLeases.value = count }
    protected actual fun changeCompactLeases(expected: Int, updated: Int): Boolean =
        compactLeases.compareAndSet(expected, updated)

    @PublishedApi internal actual val installedSupport: RawComObjectReferenceSupport?
        get() = eagerSupport ?: if (compactLeases.value == PROMOTED) promotedCallState() else null

    @PublishedApi internal actual val ownerIsDisposed: Boolean
        get() {
            val state = eagerSupport
            if (state != null) return state.isDisposed
            val count = compactLeases.value
            return if (count == PROMOTED) promotedOwnerIsDisposed() else count < 0
        }

    // A reference-valued slow return gives every cached liveness check a GC return slot.
    // Read promoted state here so the ordinary check only returns a Boolean.
    @kotlin.native.NoInline
    private fun promotedOwnerIsDisposed(): Boolean = promotedCallState().isDisposed

    // Keep promotion checks and exception construction away from ordinary owners.
    @kotlin.native.NoInline
    private fun promotedCallState(): RawComObjectReferenceSupport =
        (this as NativeAgilePointerOwner).promotedSupport()

    // Only a tracked owner needs storage alongside its Cleaner.
    @kotlin.concurrent.Volatile
    private var registrationOrTracker: Any = registration ?: createComPtrFinalizationRegistration(this, checkNotNull(support))

    protected fun pointerRegistration(): Any? {
        val state = registrationOrTracker
        val registration = if (state is TrackedRegistration) state.registration else state
        return registration.takeUnless { it === OwnedByEventCache }
    }

    // The walk can keep a source alive after its owner dies. The registration
    // must remain on the owner side so its Cleaner can still release COM.
    private class TrackedRegistration(val registration: Any) {
        val source = TrackerTargets()
    }

    private class TrackerTargets : ReferenceTrackerSource() {
        val weakTargets = PlatformManagedWeakReference<ReferenceTrackerSource>(this)
    }

    internal actual fun getOrCreateTrackerSourceReference(): PlatformManagedWeakReference<ReferenceTrackerSource> {
        (registrationOrTracker as? TrackedRegistration)?.let { return it.source.weakTargets }
        return ComPtrTrackerSourceInitialization.lock.withLock {
            val state = registrationOrTracker
            val tracked = if (state is TrackedRegistration) state else TrackedRegistration(state).also {
                registrationOrTracker = it
            }
            tracked.source.weakTargets
        }
    }

    protected actual fun closeRegistration(support: RawComObjectReferenceSupport) {
        if (!support.closeAndReportDirectRelease()) return
        if (support.objectContext == null) return
        val cleaner = pointerRegistration() ?: return
        // The stdlib Cleaner must still receive a callable action. A non-capturing
        // function can replace its external root only when permanently allocated.
        val retained = nativeDisarmContextCleaner(cleaner, comPtrCleanerType) {}
        winRTKeepAlive(cleaner)
        if (retained.toLong() != 0L) {
            releaseExternalRCRef(retained)
            disposeExternalRCRef(retained)
        }
    }
}

// GC.collect() already waited for the cleaners to join this walk's release queue.
internal actual fun enqueueCollectedTrackerOwners(
    entry: ReferenceTrackerGraph.Entry,
    releases: FinalizerReleaseBatch,
) = Unit

// A fixed native delegate is the exact no-IID ComObjectReference that
// MarshalDelegate would borrow. Direct owners, managed callbacks and null
// still need the full projected-input path.
@PublishedApi
internal fun tryBeginEmbeddedDelegateCall(value: WinRTProjectedDelegate?): WinRTGeneratedDelegateReference? {
    if (value !is WinRTGeneratedDelegateReference || value.directOwner != null) return null
    value.beginDelegateCall()
    return value
}

@PublishedApi
internal inline fun embeddedDelegateCallAbi(reference: WinRTGeneratedDelegateReference): RawAddress =
    reference.leasedPointer.asRawAddress()

@PublishedApi
internal fun endEmbeddedDelegateCall(reference: WinRTGeneratedDelegateReference) {
    try {
        reference.endDelegateCall()
    } finally {
        winRTKeepAlive(reference)
    }
}

@PublishedApi
internal actual fun createProjectedResultOwner(
    raw: RawComPtr,
    interfaceId: Guid,
    marshalingType: WinRTObjectReferenceMarshalingType,
): ComPtr {
    if (PlatformAbi.isNull(raw) || marshalingType === WinRTObjectReferenceMarshalingType.Standard) {
        return ComPtr.createForOwnedAbi(raw, interfaceId, marshalingType)
    }
    return prepareNonNullProjectedResult(raw, marshalingType === WinRTObjectReferenceMarshalingType.Agile, { cleaner ->
        NativeAgilePointerOwner(interfaceId, raw, cleaner)
    }, {
        ComPtr.createForOwnedAbi(raw, interfaceId, WinRTObjectReferenceMarshalingType.Standard)
    })
}

// A cache entry remains strongly reachable until the table retires it. Its
// existing call leases still defer close if Resolve is running or reenters.
private object OwnedByEventCache

internal actual fun createEventPublisherOwner(weak: RawComPtr): ComPtr =
    ComWrappersSupport.withProjectionFailureCleanup(weak.asRawAddress()) {
        if (ComThreadingSupport.isFreeThreaded(weak)) NativeAgilePointerOwner(IID.IWeakReference, weak, OwnedByEventCache)
        else null
    } ?: ComPtr.createForOwnedAbi(weak, IID.IWeakReference, WinRTObjectReferenceMarshalingType.Standard)

private inline fun <T> prepareNonNullProjectedResult(
    raw: RawComPtr,
    knownAgile: Boolean,
    agile: (Any) -> T,
    standard: () -> T,
): T {
    val pointer = raw.asRawAddress()
    val cleaner = ComWrappersSupport.withProjectionFailureCleanup(pointer) {
        if (knownAgile || ComThreadingSupport.isFreeThreaded(raw)) {
            createNativeAgilePointerRegistration(pointer)
        } else null
    } ?: return standard()
    return try {
        agile(cleaner)
    } catch (failure: Throwable) {
        failRegisteredProjection(cleaner, pointer, failure)
    }
}

@kotlin.native.NoInline
@PublishedApi internal actual fun generatedDelegateIsDisposed(reference: ComObjectReference): Boolean =
    (reference as WinRTGeneratedDelegateReference).bindingIsDisposed()

internal actual fun constructGeneratedDelegate(
    pointer: RawComPtr,
    interfaceId: Guid,
    factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
): WinRTGeneratedDelegateReference =
    prepareNonNullProjectedResult(pointer, knownAgile = false, { cleaner ->
        factory(null).also { it.attachRegistration(cleaner, pointer) }
    }, { constructStandardDelegate(pointer, interfaceId, factory) })

// While the public expression is using an unobserved agile delegate, its call scope
// owns the incoming reference directly. The marker cannot reach any native Cleaner API.
// The canonical weak entry owns the raw COM reference until ownership is detached under its lock.
private object IdentityDelegateBinding
private object ReleasedDelegateBinding

private object UnpublishedDelegateBinding {
    // Protects only the allocation of a persistent Cleaner. This lock never enters
    // the RCW cache, calls COM or invokes a generated factory.
    object Promotion {
        val lock = PlatformLock()
    }

    // A late request for the closed ComPtr can share a permanently disarmed registration.
    object ClosedOwner {
        val registration = createNativeAgilePointerRegistration(RawAddress.Null)
    }
}

// Two pointer-free shells per thread cover alternating projections without
// retaining a map of every type. Taking one makes it unavailable to nested calls.
@kotlin.native.concurrent.ThreadLocal
private object TemporaryDelegateShell {
    private var type: WinRTTemporaryDelegateInvocation? = null
    private var spare: WinRTGeneratedDelegateReference? = null
    private var otherType: WinRTTemporaryDelegateInvocation? = null
    private var otherSpare: WinRTGeneratedDelegateReference? = null

    @Suppress("NOTHING_TO_INLINE")
    inline fun take(invocation: WinRTTemporaryDelegateInvocation): WinRTGeneratedDelegateReference? {
        if (type === invocation) return spare.also { spare = null }
        if (otherType !== invocation) return null
        return otherSpare.also { otherSpare = null }
    }

    @Suppress("NOTHING_TO_INLINE")
    inline fun keep(invocation: WinRTTemporaryDelegateInvocation, value: WinRTGeneratedDelegateReference) {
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
    factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
): WinRTGeneratedDelegateReference {
    val raw = pointer.asRawAddress()
    val agile = ComWrappersSupport.withProjectionFailureCleanup(raw) { ComThreadingSupport.isFreeThreaded(pointer) }
    if (!agile) return constructStandardDelegate(pointer, interfaceId, factory)
    return ComWrappersSupport.withProjectionFailureCleanup(raw) {
        val previous = if (invocation != null && invocation.reusesUnobservedShells) TemporaryDelegateShell.take(invocation) else null
        if (previous != null) {
            previous.rebindUnpublishedShell(pointer)
            previous
        } else factory(null).also { it.attachRegistration(UnpublishedDelegateBinding, pointer, reserveCall = invocation != null) }
    }
}

internal actual fun WinRTGeneratedDelegateReference.persistUnpublishedOwnership() = persistUnpublishedBinding()
internal actual fun WinRTGeneratedDelegateReference.finishScopedOwnership(removed: Boolean, invocation: WinRTTemporaryDelegateInvocation?) {
    val reserved = invocation != null && directOwner == null
    if (removed && reserved && invocation.reusesUnobservedShells && retireForReuse(invocation)) return
    try {
        if (reserved) endDelegateCall()
    } finally {
        if (removed || stillPrivateAfterClear()) close()
    }
}

// Only an apartment-bound delegate needs the full owner and its constructor rollback.
@kotlin.native.NoInline
private fun constructStandardDelegate(
    pointer: RawComPtr,
    interfaceId: Guid,
    factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
): WinRTGeneratedDelegateReference =
    constructDelegateWithOwner(
        ComPtr.createForOwnedAbi(pointer, interfaceId, WinRTObjectReferenceMarshalingType.Standard),
        factory,
    )

// A closed owner has the sign bit set and at most CALL_COUNT_MASK live calls.
// Neither construction state owns the incoming pointer. A close before binding
// leaves it with the factory caller's rollback, even after attachRegistration fails.
private const val UNBOUND_DELEGATE = -1
private const val CANCELLED_DELEGATE = -2
private const val CLEARED_STANDARD_DELEGATE = -3

actual abstract class WinRTGeneratedDelegateReference actual constructor(owner: WinRTObjectReferenceOwner?) :
    WinRTProjectedReference(owner as ComPtr?) {
    private val leases = atomic(UNBOUND_DELEGATE)
    // With no direct owner the inherited slot holds a binding, then the shared
    // reference. The lease word publishes the transfer to concurrent callers.
    private var raw = PlatformAbi.nullComPtr

    internal fun attachRegistration(cleaner: Any, pointer: RawComPtr, reserveCall: Boolean = false) {
        // The callback does not have the address or registration before this point.
        // A failed constructor, a reused object, or close during construction
        // leaves the incoming reference with prepareProjectedResult's rollback.
        check(directOwner == null && changeDelegateBinding(null, cleaner)) { "Delegate already bound." }
        raw = pointer
        check(leases.compareAndSet(UNBOUND_DELEGATE, if (reserveCall) 1 else 0)) { "Delegate closed during construction." }
    }

    internal fun hasIdentityBinding(): Boolean = delegateBinding === IdentityDelegateBinding

    // Both operations belong to the identity table's critical section. The generated
    // factory has handed over its unpublished target before the initial transfer.
    internal fun transferBindingToIdentity() {
        delegateBinding = IdentityDelegateBinding
    }

    internal fun detachBindingFromIdentity(persist: Boolean) {
        if (hasIdentityBinding()) delegateBinding =
            if (persist) createNativeAgilePointerRegistration(raw.asRawAddress()) else UnpublishedDelegateBinding
    }

    // Removal held the identity map lock and established that no observer retained this shell.
    // The shell is private to this thread until the next identity publication.
    internal fun retireForReuse(invocation: WinRTTemporaryDelegateInvocation): Boolean {
        if (!hasUnpublishedBinding() || leases.value != 1) return false
        val previous = raw
        raw = PlatformAbi.nullComPtr
        TemporaryDelegateShell.keep(invocation, this)
        releaseAfterTracking { WinRTPlatformApi.releaseRaw(previous.asRawAddress()) }
        return true
    }

    // The idle thread-local shell carries one private call reservation, never
    // a pointer. Publishing it under the identity lock makes the new address visible.
    internal fun rebindUnpublishedShell(pointer: RawComPtr) {
        raw = pointer
    }

    // A standard delegate uses its ComPtr for all calls, leaving this word unused.
    // Remember a clear under the identity lock. Invoke still owns the reference
    // until it returns, and must run the actual COM cleanup outside that lock.
    internal fun noteClearedInvocation() {
        if (directOwner != null) leases.value = CLEARED_STANDARD_DELEGATE
    }

    internal fun stillPrivateAfterClear(): Boolean =
        if (directOwner == null) hasUnpublishedBinding() else leases.value == CLEARED_STANDARD_DELEGATE

    internal fun hasUnpublishedBinding(): Boolean = delegateBinding === UnpublishedDelegateBinding

    internal fun persistUnpublishedBinding() {
        if (!hasUnpublishedBinding()) return
        UnpublishedDelegateBinding.Promotion.lock.withLock {
            if (hasUnpublishedBinding()) {
                val cleaner = createNativeAgilePointerRegistration(raw.asRawAddress())
                if (!changeDelegateBinding(UnpublishedDelegateBinding, cleaner)) {
                    // An explicit close claimed the incoming reference while the Cleaner was allocated.
                    // Only the successfully published registration may perform the native release.
                    withClaimedRegistration(cleaner) {}
                }
            }
        }
    }

    @PublishedApi
    internal actual val leasedPointer: RawComPtr get() = raw

    @PublishedApi
    internal actual fun borrowPointer(): RawComPtr {
        if (bindingIsDisposed()) throwDisposedDelegate()
        return raw
    }

    // Native otherwise reserves GC roots for the exception on every successful borrow.
    @kotlin.native.NoInline
    private fun throwDisposedDelegate(): Nothing = throwDisposedObjectReference()

    // The getter already owns this exact interface through Invoke. Promoted and
    // apartment-bound owners keep their usual dispatch and lease accounting.
    internal actual fun ownsAgileDelegatePointer(pointer: Long): Boolean =
        leases.value in 0 until RawComObjectReferenceSupport.CALL_COUNT_MASK && raw.value == pointer

    internal actual fun bindingIsDisposed(): Boolean {
        val count = leases.value
        return if (count == PROMOTED) promotedIsDisposed() else count < 0
    }

    @kotlin.native.NoInline
    private fun promotedIsDisposed(): Boolean = promotedOwner().isDisposed

    @kotlin.native.NoInline
    private fun promotedOwner(): NativeAgilePointerOwner =
        (delegateBinding as ComObjectReference).directOwner as NativeAgilePointerOwner

    internal actual fun referenceForInterfaces(): ComObjectReference {
        materializeOwner()
        return delegateBinding as ComObjectReference
    }

    internal actual fun existingBindingOwner(): ComPtr? = when (leases.value) {
        PROMOTED -> promotedOwner()
        UNBOUND_DELEGATE, CANCELLED_DELEGATE -> throwDisposedDelegate()
        else -> null
    }

    @PublishedApi
    internal actual fun beginDelegateCall() {
        val active = leases.value
        if (active in 0 until RawComObjectReferenceSupport.CALL_COUNT_MASK && leases.compareAndSet(active, active + 1)) return
        beginSharedCall()
    }

    @PublishedApi
    internal actual fun endDelegateCall() {
        val active = leases.value
        if (active in 1..RawComObjectReferenceSupport.CALL_COUNT_MASK && leases.compareAndSet(active, active - 1)) return
        endSharedCall()
    }

    // Nested calls can update a live count directly. A concurrent state change,
    // close, overflow or promotion uses the full lease transition.
    @kotlin.native.NoInline
    private fun beginSharedCall() =
        beginAgileLease({ leases.value }, { old, new -> leases.compareAndSet(old, new) }, { promotedOwner().beginCompactCall() })

    @kotlin.native.NoInline
    private fun endSharedCall() =
        endAgileLease({ leases.value }, { old, new -> leases.compareAndSet(old, new) }, { promotedOwner().endCompactCall() }, ::releaseLastLease)

    internal actual fun closeBinding() {
        if (leases.value == UNBOUND_DELEGATE && leases.compareAndSet(UNBOUND_DELEGATE, CANCELLED_DELEGATE)) return
        closeAgileLease({ leases.value }, { old, new -> leases.compareAndSet(old, new) }, { (delegateBinding as ComObjectReference).close() }, ::releaseLastLease)
    }

    // The original delegate stays callable in place. Only an operation which
    // needs a separately shareable ComPtr transfers its registration and the
    // exact count, including leases draining after close.
    @PublishedApi
    internal actual fun materializeOwner(): ComPtr {
        if (leases.value == PROMOTED) return promotedOwner()
        return withObjectReferenceLock(this) {
            val count = leases.value
            if (count == PROMOTED) return@withObjectReferenceLock promotedOwner()
            if (count == UNBOUND_DELEGATE || count == CANCELLED_DELEGATE) throwDisposedDelegate()
            var cleaner = delegateBinding
            if (cleaner === IdentityDelegateBinding) {
                ComWrappersSupport.detachIdentityOwnership(raw.value, this, persist = true)
                cleaner = delegateBinding
            }
            if (cleaner === UnpublishedDelegateBinding) {
                persistUnpublishedBinding()
                cleaner = delegateBinding
            }
            if (cleaner === ReleasedDelegateBinding) cleaner = UnpublishedDelegateBinding.ClosedOwner.registration
            if (cleaner == null) throwDisposedDelegate()
            val owner = NativeAgilePointerOwner(primaryTypeHandle.interfaceId, raw, cleaner)
            delegateBinding = ComObjectReference(owner)
            while (true) {
                val live = leases.value
                owner.inheritUnpublishedLeases(live)
                if (leases.compareAndSet(live, PROMOTED)) break
            }
            owner
        }
    }

    private fun releaseLastLease() = releaseAfterTracking { releaseInitialReference() }

    private fun releaseInitialReference() {
        // Closing the last lease can race promotion or be deferred by a tracker.
        // Both states lead to the same dispose-once registration.
        var binding = checkNotNull(delegateBinding)
        if (binding === IdentityDelegateBinding) {
            ComWrappersSupport.detachIdentityOwnership(raw.value, this, persist = false)
            binding = checkNotNull(delegateBinding)
        }
        if (binding === UnpublishedDelegateBinding) {
            if (changeDelegateBinding(binding, ReleasedDelegateBinding)) {
                // The caller closing the last lease owns this release. A tracker
                // walk was handled by releaseLastLease before detaching the binding.
                WinRTPlatformApi.releaseRaw(raw.asRawAddress())
                return
            }
            binding = checkNotNull(delegateBinding)
        }
        if (binding === ReleasedDelegateBinding) return
        val cleaner = if (binding is ComObjectReference) promotedOwner().delegateRegistration() else binding
        releaseRegisteredPointer(cleaner, raw.asRawAddress())
    }
}

private inline fun beginAgileLease(count: () -> Int, change: (Int, Int) -> Boolean, promoted: () -> Unit) {
    while (true) {
        val live = count()
        if (live == PROMOTED) return promoted()
        if (live < 0) throwDisposedObjectReference()
        if (live >= RawComObjectReferenceSupport.CALL_COUNT_MASK) throwComCallLeaseOverflow()
        if (change(live, live + 1)) return
    }
}

private inline fun endAgileLease(
    count: () -> Int, change: (Int, Int) -> Boolean, promoted: () -> Unit, release: () -> Unit,
) {
    while (true) {
        val live = count()
        if (live == PROMOTED) return promoted()
        if (change(live, live - 1)) {
            if (live == Int.MIN_VALUE + 1) release()
            return
        }
    }
}

private inline fun closeAgileLease(
    count: () -> Int, change: (Int, Int) -> Boolean, promoted: () -> Unit, release: () -> Unit,
) {
    while (true) {
        val live = count()
        if (live == PROMOTED) return promoted()
        if (live < 0) return
        if (change(live, live or Int.MIN_VALUE)) {
            if (live == 0) release()
            return
        }
    }
}

@kotlin.native.NoInline
private fun failRegisteredProjection(cleaner: Any, pointer: RawAddress, failure: Throwable): Nothing =
    ComWrappersSupport.rethrowAfterProjectionCleanup(failure) { releaseRegisteredPointer(cleaner, pointer) }

private class NativeAgilePointerOwner(interfaceId: Guid, pointer: RawComPtr, registration: Any) :
    ComPtr.AgilePointerOwner(interfaceId, pointer, registration) {
    // Written under the promotion lock before its release CAS sets PROMOTED.
    // Readers acquire that word before accessing this detached state.
    private var published: RawComObjectReferenceSupport? = null

    @kotlin.native.NoInline
    fun promotedSupport(): RawComObjectReferenceSupport = checkNotNull(published)

    fun delegateRegistration(): Any? = pointerRegistration()

    fun inheritUnpublishedLeases(count: Int) = initializeUnpublishedCompactLeases(count)

    @kotlin.native.NoInline
    override fun beginPointerCall() =
        beginAgileLease(::compactLeaseCount, ::changeCompactLeases, ::beginPromotedCall)

    @kotlin.native.NoInline
    override fun endPointerCall() =
        endAgileLease(::compactLeaseCount, ::changeCompactLeases, ::endPromotedCall, ::releaseAfterLastCall)

    // A reference-valued return on the promotion branch gives ordinary leases a GC root slot.
    @kotlin.native.NoInline
    private fun beginPromotedCall() = promotedSupport().beginCall()

    @kotlin.native.NoInline
    private fun endPromotedCall() = promotedSupport().endCall()

    override fun establishCallSupport(): RawComObjectReferenceSupport {
        val initial = compactLeaseCount()
        if (initial == PROMOTED) return promotedSupport()
        if (initial < 0) return ClosedAgileOwner.support
        return ComPtrTrackerSourceInitialization.lock.withLock {
            val current = compactLeaseCount()
            if (current == PROMOTED) return@withLock promotedSupport()
            if (current < 0) return@withLock ClosedAgileOwner.support
            // A certified agile pointer needs no COM call or new registration here.
            val candidate = RawComObjectReferenceSupport.create(
                pointer = ownedPointer,
                interfaceIdLowBits = interfaceId.abiLowBits,
                interfaceIdHighBits = interfaceId.abiHighBits,
                knownInterfaceId = interfaceId,
                knownFreeThreaded = true,
            )
            pointerRegistration()?.let(candidate::usePointerCleaner)
            // The lock elects the promoter. Release-publish the initialized state
            // and the exact transferred count together through the successful CAS.
            published = candidate
            while (true) {
                val count = compactLeaseCount()
                if (count < 0) {
                    published = null
                    return@withLock ClosedAgileOwner.support
                }
                candidate.initializeUnpublishedCallCount(count)
                if (changeCompactLeases(count, PROMOTED)) break
            }
            candidate
        }
    }

    override fun close() =
        closeAgileLease(::compactLeaseCount, ::changeCompactLeases, { promotedSupport().close() }, ::releaseAfterLastCall)

    private fun releaseAfterLastCall() = releaseAfterTracking { releaseInitialReference() }

    private fun releaseInitialReference() = releaseRegisteredPointer(pointerRegistration(), ownedPointer.asRawAddress())

}

private const val PROMOTED = Int.MAX_VALUE // outside the live call-count range

// A closed compact owner rejects new operations even if a prior lease is still draining.
private object ClosedAgileOwner {
    val support = RawComObjectReferenceSupport.create(
        pointer = PlatformAbi.nullComPtr,
        interfaceIdLowBits = 0L,
        interfaceIdHighBits = 0L,
        knownInterfaceId = null,
        preventReleaseOnDispose = true,
        knownFreeThreaded = true,
    ).also { it.close() }
}
