package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

open class ComObjectReference internal constructor(
    @PublishedApi
    internal val directOwner: ComPtr?,
) : AutoCloseable {
    @PublishedApi
    internal val comPtr: ComPtr
        inline get() = directOwner ?: (this as WinRTGeneratedDelegateReference).materializeOwner()

    // An embedded delegate is agile, owns its pointer and has no tracker.
    // Attaching a tracker or exporting ComPtr installs a separate owner first.
    private val ownerForInspection: ComPtr?
        get() = directOwner ?: (this as WinRTGeneratedDelegateReference).existingBindingOwner()

    // An embedded generated delegate owns its incoming ABI reference. Only an
    // explicitly borrowed ComPtr needs an extra AddRef for the duration of a call.
    @PublishedApi
    internal val borrowsNativePointer: Boolean
        inline get() = directOwner != null && directOwner.preventReleaseOnDispose

    // A direct owner uses this slot for children and projection caches. A generated
    // delegate without a direct owner uses it for its binding until a shared reference
    // is requested. Only that materialized reference can own children in this case.
    private val referenceState = atomic<Any?>(null)

    internal var delegateBinding: Any?
        get() = referenceState.value
        set(value) { referenceState.value = value }

    internal fun changeDelegateBinding(expected: Any?, updated: Any): Boolean =
        referenceState.compareAndSet(expected, updated)

    private val interfaceOwner: ComObjectReference
        get() = if (directOwner != null) this else (this as WinRTGeneratedDelegateReference).referenceForInterfaces()

    private class ProjectionState(var children: Any?) : WinRTObjectState<ComObjectReference>()

    // Both accessors run under the owner lock. A published ProjectionState stays in place,
    // including after close, so existing holders keep observing the same caches.
    private var ownedInterfaces: Any?
        get() {
            val state = referenceState.value
            return if (state is ProjectionState) state.children else state
        }
        set(value) {
            val state = referenceState.value
            if (state is ProjectionState) state.children = value else referenceState.value = value
        }

    private object ClosedInterfaces

    @Suppress("UNCHECKED_CAST")
    private fun Any.asOwnedInterfaceList(): ArrayList<ComObjectReference> = this as ArrayList<ComObjectReference>

    internal val projectedObjectState: WinRTObjectState<ComObjectReference>
        get() = interfaceOwner.interfaceState

    private val interfaceState: WinRTObjectState<ComObjectReference>
        get() = referenceState.value as? ProjectionState ?: withObjectReferenceLock(this) {
            val state = referenceState.value
            if (state is ProjectionState) return@withObjectReferenceLock state
            val projected = ProjectionState(state)
            if (state != null || !referenceState.compareAndSet(null, projected)) {
                // Close alone may have replaced an empty slot outside this lock.
                // Preserve its terminal state when publishing the cache.
                projected.children = referenceState.value
                referenceState.value = projected
            }
            projected
        }

    constructor(
        pointer: RawComPtr,
        interfaceId: Guid,
        referenceTrackerPointer: RawComPtr = PlatformAbi.nullComPtr,
        preventReleaseOnDispose: Boolean = false,
        isAggregated: Boolean = false,
    ) : this(
        ComPtr.create(
            raw = pointer,
            interfaceId = interfaceId,
            ownershipMode =
                if (preventReleaseOnDispose) {
                    ComOwnershipMode.Borrowed
                } else {
                    ComOwnershipMode.Owned
                },
            referenceTrackerPointer = referenceTrackerPointer,
            isAggregated = isAggregated,
        ),
    )

    /**
     * Borrows an address in the current COM context without acquiring ownership.
     * Raw ABI callers must keep this reference open until they finish using the address.
     * Generated calls use a call lease so concurrent or reentrant close cannot release it.
     */
    val pointer: RawComPtr
        inline get() = if (directOwner != null) directOwner.resolvePointer() else (this as WinRTGeneratedDelegateReference).borrowPointer()

    // Compiler-generated ABI calls use a managed lease, like CsWinRT 3 AsValue.
    // These hooks do not change the projected type or native interface ABI.
    @PublishedApi
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun beginCall() = beginComCall(this)

    // The choice of eager or compact ownership is immutable. Generated native
    // calls keep it across argument conversion, ABI dispatch and release.
    @PublishedApi
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun beginCallWithState(): RawComObjectReferenceSupport? {
        val owner = directOwner
        if (owner == null) {
            (this as WinRTGeneratedDelegateReference).beginDelegateCall()
            return null
        }
        val state = owner.eagerSupport
        if (state != null) beginComCall(state) else owner.beginCompactCall()
        return state
    }

    @PublishedApi
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun pointerForCallState(state: RawComObjectReferenceSupport?): RawComPtr =
        if (state != null) state.pointerForCurrentContext()
        else if (directOwner != null) (directOwner as ComPtr.AgilePointerOwner).ownedPointer
        else (this as WinRTGeneratedDelegateReference).leasedPointer

    @PublishedApi
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun endCallWithState(state: RawComObjectReferenceSupport?) {
        try {
            if (state != null) state.endCall()
            else if (directOwner != null) directOwner.endCompactCall()
            else (this as WinRTGeneratedDelegateReference).endDelegateCall()
        } finally {
            winRTKeepAlive(this)
        }
    }

    @PublishedApi
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun endCall() = endComCall(this)

    @PublishedApi
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun pointerForActiveCall(): RawComPtr = pointerForActiveComCall(this)

    val interfaceId: Guid
        get() = if (directOwner != null) directOwner.interfaceId else (this as WinRTGeneratedDelegateReference).primaryTypeHandle.interfaceId

    val isDisposed: Boolean
        inline get() = if (directOwner != null) directOwner.ownerIsDisposed else generatedDelegateIsDisposed(this)

    /**
     * Prepares this reference on its owning apartment before publishing it to another one.
     * The receiving apartment still resolves its own proxy on first use. Agile references
     * need no preparation. Repeated preparations share the same marshaling registration.
     */
    fun prepareForCrossApartmentAccess() {
        val state = beginCallWithState()
        try {
            state?.objectContext?.prepareForCrossApartmentAccess()
        } finally {
            endCallWithState(state)
        }
    }

    /**
     * Whether a call through this reference runs on the calling thread instead of entering the
     * apartment that the reference was created in.
     */
    internal val isCallableInCurrentContext: Boolean
        get() {
            val owner = ownerForInspection ?: return true
            return owner.isCallableInCurrentContext
        }

    val hasReferenceTracker: Boolean
        get() {
            val owner = ownerForInspection ?: return false
            return owner.hasReferenceTracker
        }

    internal val isAggregated: Boolean
        get() {
            val owner = ownerForInspection ?: return false
            return owner.isAggregated
        }

    internal val canFinalizeOwnedPointer: Boolean
        get() {
            val owner = ownerForInspection ?: return true
            return owner.canFinalizeOwnedPointer
        }

    internal open val wrapperKind: ComReferenceWrapperKind
        get() = ComReferenceWrapperKind.Unknown

    internal val referenceTrackerHandle: RawComPtr
        get() = ownerForInspection?.referenceTrackerHandle ?: PlatformAbi.nullComPtr

    /**
     * Acquires one COM reference (AddRef) to the current [interfaceId] in the calling apartment.
     * The reference outlives this wrapper. Release it once or transfer it to another owner.
     * For a different IID, use [queryInterface] first. Apartment restrictions still apply.
     */
    fun acquireOwnedPointer(): RawComPtr =
        readOwnedAbiResult { pointer ->
            val abi = pointer.asRawAddress()
            WinRTPlatformApi.addRefRaw(abi)
            abi
        }.asRawComPtr()

    /** Acquires one owned reference, with the same lifetime as [acquireOwnedPointer]. */
    @Deprecated("Use acquireOwnedPointer() to make the AddRef explicit.", ReplaceWith("acquireOwnedPointer()"))
    fun getRefPointer(): RawComPtr = acquireOwnedPointer()

    open fun tryQueryInterface(requestedInterfaceId: Guid): ComObjectReference? =
        comPtr.tryQueryInterface(requestedInterfaceId)?.let(::wrapQueriedReference)

    fun tryInitializeReferenceTracker(addRefFromTrackerSource: Boolean = true): Boolean =
        comPtr.tryInitializeReferenceTracker(addRefFromTrackerSource)

    fun queryInterface(requestedInterfaceId: Guid): Result<ComObjectReference> =
        comPtr.queryInterface(requestedInterfaceId).map(::wrapQueriedReference)

    fun getDefaultInterfaceObjectReference(vtableSlot: Int): IUnknownReference = comPtr.withCallPointer { activePointer ->
        val pointer = borrowedFastAbiBase(activePointer, vtableSlot)
        IUnknownReference(comPtr.attachKnownPointerForActiveCall(pointer.asRawComPtr(), activePointer))
    }

    fun tryAsInspectable(): IInspectableReference? =
        comPtr.tryQueryInterface(IID.IInspectable)?.let(::InspectableReference)

    fun asInspectable(): IInspectableReference =
        tryAsInspectable() ?: throwNoInterface(IID.IInspectable)

    fun sameIdentity(other: ComObjectReference): Boolean =
        withLeasedPointer { left -> other.withLeasedPointer { right -> sameComIdentity(left, right) } }

    private inline fun <T> withLeasedPointer(block: (RawComPtr) -> T): T {
        val state = beginCallWithState()
        try {
            return block(pointerForCallState(state))
        } finally {
            endCallWithState(state)
        }
    }

    override fun close() {
        // C++/WinRT releases its sole interface directly. An empty Kotlin child
        // slot likewise needs only one transition before releasing the ABI owner.
        if (directOwner == null) return (this as WinRTGeneratedDelegateReference).closeBinding()
        if (referenceState.compareAndSet(null, ClosedInterfaces)) directOwner.close() else closeWithInterfaceState()
    }

    private fun closeWithInterfaceState() {
        val children = withObjectReferenceLock(this) {
            val owned = ownedInterfaces
            if (owned === ClosedInterfaces) return
            ownedInterfaces = ClosedInterfaces
            owned
        }
        if (children == null) {
            comPtr.close()
            return
        }
        var failure: Throwable? = null
        fun closeOwned(reference: AutoCloseable) {
            try {
                reference.close()
            } catch (error: Throwable) {
                if (failure == null) failure = error else if (failure !== error) failure!!.addSuppressed(error)
            }
        }
        if (children is ComObjectReference) {
            closeOwned(children)
        } else {
            // Detached under the lock above: reentrant close cannot change this list.
            val references = children.asOwnedInterfaceList()
            for (i in references.indices) closeOwned(references[i])
        }
        closeOwned(comPtr)
        failure?.let { throw it }
    }

    /**
     * CsWinRT keeps lazy QI references in the RCW's managed graph (IInspectable/IWinRTObject).
     * Kotlin additionally exposes deterministic close on its native owner. References used by
     * those lazy interface views must follow that owner on both JVM and Native.
     * Independent queryInterface results keep their existing independent lifetime.
     */
    internal fun <T : ComObjectReference> ownInterfaceReference(reference: T): T =
        interfaceOwner.attachInterfaceReference(reference)

    private fun <T : ComObjectReference> attachInterfaceReference(reference: T): T {
        val accepted = withObjectReferenceLock(this) {
            val state = referenceState.value
            if (state == null) {
                return@withObjectReferenceLock !comPtr.isDisposed && referenceState.compareAndSet(null, reference)
            }
            val owned = if (state is ProjectionState) state.children else state
            if (owned === ClosedInterfaces || comPtr.isDisposed) {
                false
            } else {
                when (owned) {
                    null -> ownedInterfaces = reference
                    is ComObjectReference -> ownedInterfaces = ArrayList<ComObjectReference>().apply {
                        add(owned)
                        add(reference)
                    }
                    else -> owned.asOwnedInterfaceList().add(reference)
                }
                true
            }
        }
        if (!accepted) {
            val failure = WinRTObjectDisposedException("Object reference is disposed.")
            try {
                reference.close()
            } catch (error: Throwable) {
                failure.addSuppressed(error)
            }
            throw failure
        }
        return reference
    }

    protected fun throwIfDisposed() {
        comPtr.throwIfDisposed()
    }

    internal open fun wrapQueriedReference(queriedComPtr: ComPtr): ComObjectReference =
        ComReferenceWrapperSupport.wrap(ComReferenceWrapperSupport.kindForInterfaceId(queriedComPtr.interfaceId), queriedComPtr)

}

open class IUnknownReference internal constructor(
    comPtr: ComPtr?,
) : ComObjectReference(comPtr) {
    constructor(
        pointer: RawComPtr,
        interfaceId: Guid = IID.IUnknown,
        referenceTrackerPointer: RawComPtr = PlatformAbi.nullComPtr,
        preventReleaseOnDispose: Boolean = false,
        isAggregated: Boolean = false,
    ) : this(
        ComPtr.create(
            raw = pointer,
            interfaceId = interfaceId,
            ownershipMode =
                if (preventReleaseOnDispose) {
                    ComOwnershipMode.Borrowed
                } else {
                    ComOwnershipMode.Owned
                },
            referenceTrackerPointer = referenceTrackerPointer,
            isAggregated = isAggregated,
        ),
    )

}

fun acquireInterfaceReference(instance: ComObjectReference, iid: Guid): IUnknownReference =
    instance.ownInterfaceReference(IUnknownReference(instance.comPtr.queryInterface(iid).getOrThrow()))

/**
 * Transfers a wrapper constructor's owned reference to its declared WinRT interface.
 * CsWinRT code_writers.h write_class uses objRef.As(defaultInterface.IID)
 * before storing _inner; IInspectable identity need not have that interface's vtable.
 */
fun castOwnedInspectableReference(instance: IInspectableReference, iid: Guid): IInspectableReference {
    if (instance.interfaceId == iid) return instance
    return try {
        InspectableReference(instance.comPtr.queryInterface(iid).getOrThrow())
    } finally {
        instance.close()
    }
}

/**
 * The generated XAML base constructor transfers an owned ABI result here before it
 * publishes its identity or creates secondary interfaces. The mount selects the
 * graph to trace. It never acquires the right to close this wrapper.
 */
@InternalWinRTApi
fun trackOwnedXamlReference(instance: IInspectableReference): IInspectableReference {
    if (currentWinRTLifetime != null) {
        try {
            instance.joinXamlTracker()
        } catch (failure: Throwable) {
            failure.attemptRelease { instance.close() }
            throw failure
        }
    }
    return instance
}

internal fun ComObjectReference.joinXamlTracker() {
    if (!isDisposed && !isAggregated && !comPtr.preventReleaseOnDispose && !hasReferenceTracker) {
        tryInitializeReferenceTracker()
    }
}

class ActivationFactoryReference internal constructor(
    comPtr: ComPtr,
) : IUnknownReference(comPtr) {
    constructor(
        pointer: RawComPtr,
        interfaceId: Guid = IID.IActivationFactory,
    ) : this(ComPtr.create(pointer, interfaceId))

    internal override val wrapperKind: ComReferenceWrapperKind
        get() = ComReferenceWrapperKind.ActivationFactory

    fun activateInstance(): IInspectableReference =
        ActivationFactoryReferenceSupport.activateInstance(this)

    fun activateInstance(interfaceId: Guid): IInspectableReference =
        activateInstance(interfaceId, WinRTObjectReferenceMarshalingType.Unknown)

    fun activateInstance(
        interfaceId: Guid,
        marshalingType: WinRTObjectReferenceMarshalingType,
    ): IInspectableReference =
        ActivationFactoryReferenceSupport.activateInstance(this, interfaceId, marshalingType)

    /**
     * Activates a class whose default interface is known from metadata.
     * Queries the default interface on the returned IInspectable because the
     * two interfaces can have different vtables.
     */
    fun activateDefaultInstance(
        defaultInterfaceId: Guid,
        marshalingType: WinRTObjectReferenceMarshalingType = WinRTObjectReferenceMarshalingType.Unknown,
    ): IInspectableReference =
        activateInstance(defaultInterfaceId, marshalingType)
}

class InspectableReference internal constructor(
    comPtr: ComPtr,
) : ComObjectReference(comPtr), IWinRTObject {
    /**
     * Attaches an ABI-owned, statically typed pointer with its WinMD marshaling
     * policy, as in CsWinRT CreateObjectReferenceUnsafe. The pointer must already
     * implement [interfaceId]; this consumes its reference even on failure.
     */
    constructor(
        pointer: RawComPtr,
        interfaceId: Guid,
        marshalingType: WinRTObjectReferenceMarshalingType,
    ) : this(createProjectedResultOwner(pointer, interfaceId, marshalingType))

    constructor(
        pointer: RawComPtr,
        interfaceId: Guid = IID.IInspectable,
        preventReleaseOnDispose: Boolean = false,
        isAggregated: Boolean = false,
    ) : this(
        ComPtr.create(
            raw = pointer,
            interfaceId = interfaceId,
            ownershipMode =
                if (preventReleaseOnDispose) {
                    ComOwnershipMode.Borrowed
                } else {
                    ComOwnershipMode.Owned
                },
            isAggregated = isAggregated,
        ),
    )

    internal override val wrapperKind: ComReferenceWrapperKind
        get() = ComReferenceWrapperKind.Inspectable

    override val nativeObject: ComObjectReference
        get() = this

    internal fun asTypedView(): IInspectableView = IInspectableView(comPtr)

    fun tryGetRuntimeClassName(): String? = asTypedView().tryGetRuntimeClassName()

    fun getRuntimeClassName(noThrow: Boolean = false): String? =
        asTypedView().getRuntimeClassName(noThrow)
}

typealias IInspectableReference = InspectableReference

// The caller receives an independent ABI reference, including for an aggregated source.
internal fun ComObjectReference.acquireOwnedInterfaceAbi(iid: Guid): RawAddress =
    if (interfaceId == iid) acquireOwnedPointer().asRawAddress() else queryOwnedInterfaceAbi(iid, "QueryInterface")

// A cast must validate the IID even when the source declares the same interface.
// Transfer QI's own +1 directly. A temporary aggregated view would return it too early.
internal fun ComObjectReference.queryOwnedInterfaceAbi(iid: Guid, operation: String = "WinRT call"): RawAddress =
    readOwnedAbiResult { pointer ->
        val source = pointer.asRawAddress()
        if (!borrowsNativePointer) return@readOwnedAbiResult queryOwnedInterface(source, iid, operation)

        // A lease delays closing our wrapper. A borrowed wrapper needs a native reference
        // as well, since QueryInterface can reenter the owner of the borrowed pointer.
        WinRTPlatformApi.addRefRaw(source)
        val result = ComWrappersSupport.withProjectionFailureCleanup(source) { queryOwnedInterface(source, iid, operation) }
        ComWrappersSupport.withProjectionFailureCleanup(result) { disposeComAbi(source) }
        result
    }

internal fun throwNoInterface(iid: Guid): Nothing =
    throw WinRTUnsupportedOperationException(
        "QueryInterface failed for $iid with ${KnownHResults.E_NOINTERFACE}", KnownHResults.E_NOINTERFACE,
    )

// Only a successful IUnknown::QueryInterface transfers a reference. In particular, do
// not call Release on a failed query's out slot, even if a provider left it nonzero.
internal fun tryQueryOwnedInterface(source: RawAddress, iid: Guid, operation: String = "WinRT call"): RawAddress =
    withQueryInterfaceResult(source, iid) { hr, result ->
        if (hr == KnownHResults.E_NOINTERFACE.value || PlatformAbi.isNull(result)) return RawAddress.Null
        HResult(hr).requireSuccess(operation)
        result
    }

internal fun queryOwnedInterface(source: RawAddress, iid: Guid): RawAddress =
    queryOwnedInterface(source, iid, "QueryInterface")

private fun queryOwnedInterface(source: RawAddress, iid: Guid, operation: String): RawAddress =
    tryQueryOwnedInterface(source, iid, operation).also { if (PlatformAbi.isNull(it)) throwNoInterface(iid) }

// The caller transfers its owned ABI result even if constructing the wrapper fails.
internal inline fun <T : ComObjectReference> createReferenceForOwnedInterfaceResult(
    pointer: RawAddress,
    interfaceId: Guid,
    marshalingType: WinRTObjectReferenceMarshalingType = WinRTObjectReferenceMarshalingType.Unknown,
    createReference: (ComPtr) -> T,
): T {
    val owner = createProjectedResultOwner(pointer.asRawComPtr(), interfaceId, marshalingType)
    return ComWrappersSupport.withProjectionFailureCleanup(owner) { createReference(owner) }
}

// A getter transfers its own reference. Only the vtable call needs the receiver's lease.
@PublishedApi
internal fun winRTReadOwnedInterfaceGetter(reference: ComObjectReference, slot: Int): RawAddress =
    reference.readOwnedAbiResult { instance ->
        withVtablePointerResult(instance, slot) { hr, pointer ->
            if (hr < 0) throwOwnedInterfaceResultFailure(hr, pointer, "WinRT call")
            pointer
        }
    }

// IWeakReferenceSource.GetWeakReference and IIterable.First transfer an independent
// interface. Finish both source leases before constructing or publishing its wrapper.
internal inline fun ComObjectReference.readQueriedOwnedInterfaceGetter(
    interfaceId: Guid, slot: Int, operation: String, crossinline missing: () -> RawAddress,
): RawAddress {
    val owner = comPtr
    return readOwnedAbiResult { active ->
        var owned = RawAddress.Null
        try {
            val found = owner.tryWithQueryInterfacePointer(active, interfaceId) { queried ->
                withVtablePointerResult(queried, slot) { hr, pointer ->
                    if (hr < 0) throwOwnedInterfaceResultFailure(hr, pointer, operation)
                    owned = pointer
                }
            }
            if (found == null) missing() else owned
        } catch (failure: Throwable) {
            if (owned.value != 0L) ComWrappersSupport.failOwnedProjection(owned, failure)
            throw failure
        }
    }
}

// An ABI error must be captured before a reentrant final Release can replace it.
// On success the caller acquires the out pointer only after the receiver lease ends.
internal inline fun ComObjectReference.readOwnedAbiResult(crossinline read: (RawComPtr) -> RawAddress): RawAddress =
    readReservedOwnedAbiResult(beginCallWithState(), read)

// Takes over the call lease even when pointer resolution or the ABI read fails.
internal inline fun ComObjectReference.readReservedOwnedAbiResult(
    state: RawComObjectReferenceSupport?,
    crossinline read: (RawComPtr) -> RawAddress,
): RawAddress = readLeasedAddress(state, { owned, failure ->
    if (owned.value != 0L) ComWrappersSupport.failOwnedProjection(owned, failure)
    throw failure
}, read)

// Keep RawAddress concrete. Returning a generic result from this try block boxes it on Native.
// A collection reader may own an HSTRING instead of the usual interface reference.
internal inline fun ComObjectReference.readLeasedAddress(
    state: RawComObjectReferenceSupport?,
    discard: (RawAddress, Throwable) -> Nothing,
    crossinline read: (RawComPtr) -> RawAddress,
): RawAddress {
    val result = try {
        read(pointerForCallState(state))
    } catch (failure: Throwable) {
        ComWrappersSupport.rethrowAfterProjectionCleanup(failure) { endCallWithState(state) }
    }
    try {
        endCallWithState(state)
    } catch (failure: Throwable) {
        discard(result, failure)
    }
    return result
}

/** Adopts the reference supplied by a typed ABI slot, including a retained callback argument. */
@PublishedApi
internal fun winRTAdoptProjectedInterfaceReference(pointer: RawAddress, interfaceId: Guid): IUnknownReference =
    createReferenceForOwnedInterfaceResult(pointer, interfaceId, createReference = ::IUnknownReference)

/** Consumes a Win64 factory result with the default IID and threading policy fixed by its metadata. */
@PublishedApi
internal fun winRTAdoptInspectableFactoryResult(
    pointerBits: Long,
    hr: Int,
    interfaceId: Guid,
    marshalingType: WinRTObjectReferenceMarshalingType,
): IInspectableReference {
    val pointer = RawAddress(pointerBits)
    if (hr < 0) throwOwnedInterfaceResultFailure(hr, pointer, "WinRT call")
    return createReferenceForOwnedInterfaceResult(pointer, interfaceId, marshalingType, ::InspectableReference)
}

@PublishedApi
internal fun throwOwnedInterfaceResultFailure(hr: Int, pointer: RawAddress, operation: String): Nothing {
    // Capture thread error information before releasing an out written on failure.
    try {
        throwHResultFailure(HResult(hr), operation)
    } catch (error: Throwable) {
        if (!PlatformAbi.isNull(pointer)) {
            try {
                WinRTPlatformApi.releaseRaw(pointer)
            } catch (cleanupError: Throwable) {
                error.addSuppressed(cleanupError)
            }
        }
        throw error
    }
}

// The base pointer is valid only while the caller holds the derived object lease.
internal fun borrowedFastAbiBase(activePointer: RawComPtr, vtableSlot: Int): RawAddress {
    val pointer = ComVtableInvoker.invokePointer(activePointer, vtableSlot)
    if (PlatformAbi.isNull(pointer)) throwNullFastAbiBase(vtableSlot)
    return pointer
}

internal fun throwNullFastAbiBase(vtableSlot: Int): Nothing =
    throw WinRTUnsupportedOperationException(
        "Fast ABI default-interface object reference returned a null pointer from vtable slot $vtableSlot",
        KnownHResults.E_POINTER,
    )
