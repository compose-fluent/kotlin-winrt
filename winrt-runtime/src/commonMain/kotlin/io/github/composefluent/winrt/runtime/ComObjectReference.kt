package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

internal object UnpublishedEmbeddedRegistration
internal object UnpublishedCanonicalEmbeddedRegistration

internal fun Any?.isUnpublishedRegistration(): Boolean =
    this === UnpublishedEmbeddedRegistration || this === UnpublishedCanonicalEmbeddedRegistration

internal object ReleasedEmbeddedRegistration

open class ComObjectReference internal constructor(
    private val initialOwner: ComPtr?,
    id: Guid?,
    embeddedPointer: RawComPtr,
    consumeOnFailure: Boolean = false,
    unpublished: Boolean = false,
    canonicalIdentity: Boolean = false,
    adoptedRegistration: Any? = null,
) : AutoCloseable {
    internal constructor(directOwner: ComPtr?) : this(directOwner, null, PlatformAbi.nullComPtr)

    private val embeddedPointer: RawComPtr =
        if (initialOwner == null && id != null) embeddedPointer else PlatformAbi.nullComPtr
    private val embeddedId = if (initialOwner == null) id else null
    private val leases = atomic(0)
    private var promoted: ComPtr? = null
    // The table weakly observes the wrapper. Retaining its nativeObject must keep
    // that same wrapper alive until the tracing collector can reclaim both.
    private val registration = atomic<Any?>(adoptedRegistration ?: if (embeddedId == null) null else if (unpublished) {
        if (canonicalIdentity) UnpublishedCanonicalEmbeddedRegistration else UnpublishedEmbeddedRegistration
    } else try {
        registerEmbeddedPointer(this, embeddedPointer.asRawAddress())
    } catch (failure: Throwable) {
        if (consumeOnFailure) ComWrappersSupport.failOwnedProjection(embeddedPointer.asRawAddress(), failure)
        throw failure
    })

    internal fun seedEmbeddedCalls(count: Int) {
        leases.value = count
    }

    internal val isUnpublishedEmbeddedAgile: Boolean
        get() = registration.value.isUnpublishedRegistration()

    internal val hasVerifiedCanonicalIdentity: Boolean
        get() = registration.value === UnpublishedCanonicalEmbeddedRegistration

    internal fun ownsEmbeddedIdentity(target: IWinRTObject): Boolean = registration.value === target

    internal fun transferEmbeddedToIdentity(target: IWinRTObject): Boolean {
        val current = registration.value
        return current.isUnpublishedRegistration() && registration.compareAndSet(current, target)
    }

    internal fun persistUnpublishedEmbeddedRegistration() {
        val current = registration.value ?: return
        if (current.isUnpublishedRegistration()) replaceRegistration(current)
    }

    private fun replaceRegistration(expected: Any) {
        val cleaner = registerEmbeddedPointer(this, embeddedPointer.asRawAddress())
        if (!registration.compareAndSet(expected, cleaner)) disarmEmbeddedPointer(cleaner)
    }

    // Called under the shard lock. Never enter the object lock here.
    internal fun detachEmbeddedFromIdentity(target: IWinRTObject, persist: Boolean) {
        if (persist) replaceRegistration(target)
        else check(registration.compareAndSet(target, UnpublishedEmbeddedRegistration))
    }

    // Older inlined callers interpret a null directOwner as a generated delegate.
    // Exporting a ComPtr therefore promotes an embedded reference exactly once.
    @PublishedApi
    internal val directOwner: ComPtr?
        get() = initialOwner ?: if (embeddedId != null) materializeEmbeddedOwner() else null

    @PublishedApi
    internal val comPtr: ComPtr
        get() = directOwner ?: (this as WinRTGeneratedDelegateReference).materializeOwner()

    internal val hasEmbeddedOwner: Boolean get() = embeddedId != null && leases.value != PROMOTED

    private val ownerForInspection: ComPtr?
        get() = initialOwner ?: if (embeddedId == null) (this as WinRTGeneratedDelegateReference).existingBindingOwner()
            else if (leases.value == PROMOTED) promoted else null

    @PublishedApi
    internal val borrowsNativePointer: Boolean
        get() = initialOwner?.preventReleaseOnDispose == true

    @RetainNativeEntry @NoNativeInline
    private fun materializeEmbeddedOwner(): ComPtr {
        if (leases.value == PROMOTED) return promoted!!
        return withObjectReferenceLock(this) {
            promoted?.let { return it }
            // A late inspection must not resurrect an already released pointer.
            if (leases.value < 0 || registration.value === ReleasedEmbeddedRegistration) {
                return ComPtr.create(embeddedPointer, embeddedId!!, ComOwnershipMode.Borrowed, knownFreeThreaded = true)
                    .also { it.close() }
            }
            var current = registration.value
            while (current is IWinRTObject || current.isUnpublishedRegistration()) {
                if (current is IWinRTObject) {
                    ComWrappersSupport.detachEmbeddedIdentityOwnership(embeddedPointer.value, current, persist = true)
                } else persistUnpublishedEmbeddedRegistration()
                current = registration.value
            }
            val owner = exportEmbeddedPointer(embeddedId!!, embeddedPointer, checkNotNull(current))
            registration.value = null
            promoted = owner
            // Close is excluded by the lock. Calls may enter or leave until this
            // CAS publishes their exact count together with the detached owner.
            while (true) {
                val count = leases.value
                seedEmbeddedLeases(owner, count)
                if (leases.compareAndSet(count, PROMOTED)) break
            }
            owner
        }
    }

    @RetainNativeEntry @NoNativeInline
    private fun beginNested() = beginAgileLease(
        { leases.value }, { old, new -> leases.compareAndSet(old, new) }, { promoted!!.beginCompactCall() },
    )

    @RetainNativeEntry @NoNativeInline
    private fun endNested() = endAgileLease(
        { leases.value }, { old, new -> leases.compareAndSet(old, new) },
        { promoted!!.endCompactCall() }, ::releaseEmbedded,
    )

    @RetainNativeEntry @NoNativeInline
    private fun releaseEmbedded() {
        while (true) {
            val current = registration.value ?: return
            if (current === ReleasedEmbeddedRegistration) return
            if (current is IWinRTObject) {
                ComWrappersSupport.detachEmbeddedIdentityOwnership(embeddedPointer.value, current, persist = false)
                continue
            }
            if (!registration.compareAndSet(current, ReleasedEmbeddedRegistration)) continue
            if (!current.isUnpublishedRegistration()) disarmEmbeddedPointer(current)
            releaseAfterTracking { disposeComAbi(embeddedPointer.asRawAddress()) }
            return
        }
    }

    private fun closeOwner() {
        initialOwner?.let { return it.close() }
        bumpRcwInvalidationEpoch()
        var immediate = false
        var owner: ComPtr? = null
        withObjectReferenceLock(this) {
            closeAgileLease({ leases.value }, { old, new -> leases.compareAndSet(old, new) },
                { owner = promoted }, { immediate = true })
        }
        // Never enter COM under the promotion lock.
        if (immediate) releaseEmbedded() else owner?.close()
    }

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
        get() = if (initialOwner != null || embeddedId != null) this else (this as WinRTGeneratedDelegateReference).referenceForInterfaces()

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
        if (!preventReleaseOnDispose && !isAggregated && PlatformAbi.isNull(referenceTrackerPointer) &&
            !PlatformAbi.isNull(pointer) && ComThreadingSupport.isFreeThreaded(pointer)
        ) null else ComPtr.create(
            raw = pointer, interfaceId = interfaceId,
            ownershipMode = if (preventReleaseOnDispose) ComOwnershipMode.Borrowed else ComOwnershipMode.Owned,
            referenceTrackerPointer = referenceTrackerPointer, isAggregated = isAggregated,
        ),
        interfaceId, pointer,
    )

    /**
     * Borrows an address in the current COM context without acquiring ownership.
     * Raw ABI callers must keep this reference open until they finish using the address.
     * Generated calls use a call lease so concurrent or reentrant close cannot release it.
     */
    val pointer: RawComPtr
        get() {
            initialOwner?.let { return it.resolvePointer() }
            if (embeddedId == null) return (this as WinRTGeneratedDelegateReference).borrowPointer()
            if (isDisposed) throwDisposedObjectReference()
            return embeddedPointer
        }

    // Compiler-generated ABI calls use a managed lease, like CsWinRT 3 AsValue.
    // These hooks do not change the projected type or native interface ABI.
    @PublishedApi
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun beginCall() = beginComCall(this)

    // Only the stable lease operations cross the module boundary. Native can
    // inline the two CAS leaves without embedding the counter layout in callers.
    @PublishedApi internal fun beginEmbeddedCall() {
        if (!leases.compareAndSet(0, 1)) beginNested()
    }

    internal fun tryEndEmbeddedCall(): Boolean = leases.compareAndSet(1, 0)

    @PublishedApi internal fun endEmbeddedCall() {
        if (!tryEndEmbeddedCall()) endNested()
    }

    @PublishedApi internal val callOwner: ComPtr? get() = initialOwner
    @PublishedApi internal val embeddedCallPointer: RawComPtr
        get() = embeddedPointer

    @PublishedApi
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun beginCallWithState(): RawComObjectReferenceSupport? {
        if (embeddedCallPointer.value != 0L) {
            beginEmbeddedCall()
            return null
        }
        return beginExternalReferenceCall()
    }

    @PublishedApi
    @RetainNativeEntry @NoNativeInline
    internal fun beginExternalReferenceCall(): RawComObjectReferenceSupport? {
        val owner = callOwner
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
    internal inline fun pointerForCallState(state: RawComObjectReferenceSupport?): RawComPtr {
        val raw = embeddedCallPointer
        if (state == null && raw.value != 0L) return raw
        return externalCallPointer(state)
    }

    @PublishedApi
    @RetainNativeEntry @NoNativeInline
    internal fun externalCallPointer(state: RawComObjectReferenceSupport?): RawComPtr {
        if (state != null) return state.pointerForCurrentContext()
        val owner = callOwner
        return if (owner != null) (owner as ComPtr.AgilePointerOwner).ownedPointer
        else (this as WinRTGeneratedDelegateReference).leasedPointer
    }

    @PublishedApi
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun endCallWithState(state: RawComObjectReferenceSupport?) {
        try {
            if (state != null) endExternalCallState(state)
            else finishCompactCall()
        } finally {
            winRTKeepAlive(this)
        }
    }

    @PublishedApi
    @RetainNativeEntry @NoNativeInline
    internal fun endExternalCallState(state: RawComObjectReferenceSupport) = state.endCall()

    @PublishedApi
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun endCall() = endComCall(this)

    @PublishedApi
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun pointerForActiveCall(): RawComPtr = pointerForActiveComCall(this)

    internal val eagerCallSupport: RawComObjectReferenceSupport? get() = initialOwner?.eagerSupport

    @PublishedApi
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun finishCompactCall() {
        if (embeddedCallPointer.value != 0L) return endEmbeddedCall()
        return finishExternalReferenceCall()
    }

    @PublishedApi
    @NoNativeInline
    internal fun finishExternalReferenceCall() {
        val owner = callOwner
        if (owner != null) owner.endCompactCall()
        else (this as WinRTGeneratedDelegateReference).endDelegateCall()
    }

    val interfaceId: Guid
        get() = embeddedId ?: initialOwner?.interfaceId ?: (this as WinRTGeneratedDelegateReference).primaryTypeHandle.interfaceId

    val isDisposed: Boolean
        get() {
            initialOwner?.let { return it.ownerIsDisposed }
            if (embeddedId == null) return generatedDelegateIsDisposed(this)
            val count = leases.value
            return if (count == PROMOTED) promoted!!.isDisposed else count < 0
        }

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
    internal val isAgileEventPublisher: Boolean get() = ownerForInspection?.callsAreFreeThreaded ?: true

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
        if (hasEmbeddedOwner) queryEmbedded(requestedInterfaceId, required = false)
        else comPtr.tryQueryInterface(requestedInterfaceId)?.let(::wrapQueriedReference)

    private inline fun readEmbeddedInterface(
        iid: Guid,
        kind: ComReferenceWrapperKind,
        wrap: (RawComPtr) -> ComObjectReference,
        crossinline read: (RawComPtr) -> RawAddress,
    ): ComObjectReference? {
        // Only embedded owners reach this helper. Promotion during the ABI call
        // transfers the lease, so the derived owner must inherit tracker state first.
        beginEmbeddedCall()
        val raw = try {
            read(embeddedCallPointer)
        } catch (failure: Throwable) {
            failEmbeddedInterfaceRead(failure)
        }
        if (!PlatformAbi.isNull(raw) && !hasEmbeddedOwner) {
            return consumePromotedDerivedInterface(promoted!!, raw, iid, kind)
        }
        if (!tryEndEmbeddedCall()) finishEmbeddedInterfaceRead(raw)
        winRTKeepAlive(this)
        if (PlatformAbi.isNull(raw)) return null
        return wrap(raw.asRawComPtr())
    }

    @RetainNativeEntry @NoNativeInline
    private fun failEmbeddedInterfaceRead(failure: Throwable): Nothing =
        ComWrappersSupport.rethrowAfterProjectionCleanup(failure) { endCallWithState(null) }

    @RetainNativeEntry @NoNativeInline
    private fun finishEmbeddedInterfaceRead(raw: RawAddress) {
        try {
            endCallWithState(null)
        } catch (failure: Throwable) {
            if (!PlatformAbi.isNull(raw)) ComWrappersSupport.failOwnedProjection(raw, failure)
            throw failure
        }
    }

    @RetainNativeEntry @NoNativeInline
    private fun consumePromotedDerivedInterface(
        owner: ComPtr, result: RawAddress, iid: Guid, kind: ComReferenceWrapperKind,
    ): ComObjectReference {
        val derived = try {
            owner.consumeDerivedInterface(result.asRawComPtr(), iid, owner.referenceTrackerHandle, false)
        } catch (failure: Throwable) {
            failEmbeddedInterfaceRead(failure)
        }
        ComWrappersSupport.withProjectionFailureCleanup(derived) { endCallWithState(null) }
        return ComReferenceWrapperSupport.wrap(kind, derived)
    }

    internal fun queryEmbedded(
        iid: Guid,
        required: Boolean,
        kind: ComReferenceWrapperKind = ComReferenceWrapperSupport.kindForInterfaceId(iid),
    ): ComObjectReference? = readEmbeddedInterface(iid, kind, { pointer ->
        when (kind) {
            ComReferenceWrapperKind.Unknown -> IUnknownReference(iid, pointer)
            ComReferenceWrapperKind.Inspectable -> InspectableReference(pointer, iid, WinRTObjectReferenceMarshalingType.Agile)
            ComReferenceWrapperKind.ActivationFactory -> ActivationFactoryReference(iid, pointer)
        }
    }) { active ->
        if (required) queryOwnedInterface(active.asRawAddress(), iid)
        else tryQueryOwnedInterface(active.asRawAddress(), iid)
    }

    internal fun querySecondary(iid: Guid, required: Boolean): IUnknownReference? = when {
        hasEmbeddedOwner -> queryEmbedded(iid, required, ComReferenceWrapperKind.Unknown) as IUnknownReference?
        required -> comPtr.queryInterfaceReference(iid)
        else -> comPtr.tryQueryInterface(iid)?.let(::IUnknownReference)
    }

    fun tryInitializeReferenceTracker(addRefFromTrackerSource: Boolean = true): Boolean =
        comPtr.tryInitializeReferenceTracker(addRefFromTrackerSource)

    fun queryInterface(requestedInterfaceId: Guid): Result<ComObjectReference> =
        if (hasEmbeddedOwner) runCatching { checkNotNull(queryEmbedded(requestedInterfaceId, required = true)) }
        else comPtr.queryInterface(requestedInterfaceId).map(::wrapQueriedReference)

    fun getDefaultInterfaceObjectReference(vtableSlot: Int): IUnknownReference {
        if (hasEmbeddedOwner) {
            // The base borrows the derived lifetime. Retain the source before ending
            // its lease, even when the base getter reentrantly closes this reference.
            return readEmbeddedInterface(
                IID.IUnknown, ComReferenceWrapperKind.Unknown, { IUnknownReference(IID.IUnknown, it) },
            ) { active ->
                val pointer = borrowedFastAbiBase(active, vtableSlot)
                WinRTPlatformApi.addRefRaw(active.asRawAddress())
                pointer
            } as IUnknownReference
        }
        return getExternalDefaultInterfaceObjectReference(vtableSlot)
    }

    @RetainNativeEntry @NoNativeInline
    private fun getExternalDefaultInterfaceObjectReference(vtableSlot: Int): IUnknownReference {
        return comPtr.withCallPointer { active ->
            val pointer = borrowedFastAbiBase(active, vtableSlot)
            IUnknownReference(comPtr.attachKnownPointerForActiveCall(pointer.asRawComPtr(), active))
        }
    }

    fun tryAsInspectable(): IInspectableReference? =
        if (hasEmbeddedOwner) queryEmbedded(IID.IInspectable, required = false) as IInspectableReference?
        else comPtr.tryQueryInterface(IID.IInspectable)?.let(::InspectableReference)

    fun asInspectable(): IInspectableReference =
        tryAsInspectable() ?: throwNoInterface(IID.IInspectable)

    fun sameIdentity(other: ComObjectReference): Boolean =
        withLeasedPointer { left -> other.withLeasedPointer { right -> sameComIdentity(left, right) } }

    internal inline fun <T> withLeasedPointer(block: (RawComPtr) -> T): T {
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
        if (initialOwner == null && embeddedId == null) return (this as WinRTGeneratedDelegateReference).closeBinding()
        if (referenceState.compareAndSet(null, ClosedInterfaces)) closeOwner() else closeWithInterfaceState()
    }

    @RetainNativeEntry @NoNativeInline
    private fun closeWithInterfaceState() {
        val children = withObjectReferenceLock(this) {
            val owned = ownedInterfaces
            if (owned === ClosedInterfaces) return
            ownedInterfaces = ClosedInterfaces
            owned
        }
        if (children == null) {
            closeOwner()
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
        try {
            closeOwner()
        } catch (error: Throwable) {
            if (failure == null) failure = error else if (failure !== error) failure!!.addSuppressed(error)
        }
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

    @RetainNativeEntry @NoNativeInline
    private fun <T : ComObjectReference> attachInterfaceReference(reference: T): T {
        val accepted = withObjectReferenceLock(this) {
            val state = referenceState.value
            if (state == null) {
                return@withObjectReferenceLock !isDisposed && referenceState.compareAndSet(null, reference)
            }
            val owned = if (state is ProjectionState) state.children else state
            if (owned === ClosedInterfaces || isDisposed) {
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
        if (isDisposed) throwDisposedObjectReference()
    }

    internal open fun wrapQueriedReference(queriedComPtr: ComPtr): ComObjectReference =
        ComReferenceWrapperSupport.wrap(ComReferenceWrapperSupport.kindForInterfaceId(queriedComPtr.interfaceId), queriedComPtr)

}

open class IUnknownReference : ComObjectReference {
    internal constructor(pointer: RawComPtr, iid: Guid, unpublished: Boolean) :
        this(pointer, iid, WinRTObjectReferenceMarshalingType.Unknown, unpublished)

    internal constructor(
        pointer: RawComPtr, iid: Guid, policy: WinRTObjectReferenceMarshalingType, unpublished: Boolean,
        canonicalIdentity: Boolean = false,
    ) : super(
        classifyProjectedOwner(pointer, iid, policy), iid, pointer,
        consumeOnFailure = true, unpublished = unpublished, canonicalIdentity = canonicalIdentity,
    )
    internal constructor(pointer: RawComPtr, shape: ClosedProjectionShape) :
        super(null, shape.interfaceId, pointer, unpublished = true)

    internal constructor(target: FusedClosedCollectionOwner, shape: ClosedProjectionShape, registration: Any) :
        super(null, shape.interfaceId, RawComPtr(target.pointerBits), adoptedRegistration = registration)

    internal constructor(comPtr: ComPtr?) : super(comPtr)
    // The event cache explicitly closes every candidate, including rejected entries.
    internal constructor(cacheOwnedWeak: RawComPtr, cacheOwned: Boolean) :
        super(null, IID.IWeakReference, cacheOwnedWeak, unpublished = cacheOwned)
    internal constructor(interfaceId: Guid, ownedAgilePointer: RawComPtr) :
        super(null, interfaceId, ownedAgilePointer, consumeOnFailure = true)

    constructor(
        pointer: RawComPtr,
        interfaceId: Guid = IID.IUnknown,
        referenceTrackerPointer: RawComPtr = PlatformAbi.nullComPtr,
        preventReleaseOnDispose: Boolean = false,
        isAggregated: Boolean = false,
    ) : super(pointer, interfaceId, referenceTrackerPointer, preventReleaseOnDispose, isAggregated)

}

@InternalWinRTApi
fun acquireInterfaceReference(instance: ComObjectReference, iid: Guid): IUnknownReference =
    instance.ownInterfaceReference(checkNotNull(instance.querySecondary(iid, required = true)))

/**
 * Transfers a wrapper constructor's owned reference to its declared WinRT interface.
 * CsWinRT code_writers.h write_class uses objRef.As(defaultInterface.IID)
 * before storing _inner; IInspectable identity need not have that interface's vtable.
 */
@InternalWinRTApi
fun castOwnedInspectableReference(instance: IInspectableReference, iid: Guid): IInspectableReference {
    if (instance.interfaceId == iid) return instance
    return try {
        if (instance.hasEmbeddedOwner) {
            checkNotNull(instance.queryEmbedded(iid, required = true, kind = ComReferenceWrapperKind.Inspectable)) as IInspectableReference
        } else {
            InspectableReference(instance.comPtr.queryInterface(iid).getOrThrow())
        }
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

class ActivationFactoryReference : IUnknownReference {
    internal constructor(comPtr: ComPtr) : super(comPtr)
    internal constructor(iid: Guid, ownedAgilePointer: RawComPtr) : super(iid, ownedAgilePointer)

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

private fun classifyProjectedOwner(raw: RawComPtr, id: Guid, type: WinRTObjectReferenceMarshalingType): ComPtr? {
    if (!PlatformAbi.isNull(raw) && (type == WinRTObjectReferenceMarshalingType.Agile ||
            type == WinRTObjectReferenceMarshalingType.Unknown &&
            ComWrappersSupport.withProjectionFailureCleanup(raw.asRawAddress()) { ComThreadingSupport.isFreeThreaded(raw) })
    ) return null
    return ComPtr.createForOwnedAbi(raw, id, WinRTObjectReferenceMarshalingType.Standard)
}

class InspectableReference : ComObjectReference, IWinRTObject {
    // The JVM registration observes the original wrapper. Keep its referent
    // reachable for as long as the exported reference can lend the pointer.
    private var registrationTarget: WinRTObjectBase<*>? = null

    internal constructor(target: WinRTObjectBase<*>, iid: Guid, cleaner: Any) :
        super(null, iid, RawComPtr(target.embeddedPointerBits), adoptedRegistration = cleaner) {
        registrationTarget = target
    }

    internal constructor(
        pointer: RawComPtr, iid: Guid, type: WinRTObjectReferenceMarshalingType, unpublished: Boolean,
        canonicalIdentity: Boolean = false,
    ) : super(
        classifyProjectedOwner(pointer, iid, type), iid, pointer,
        consumeOnFailure = true, unpublished = unpublished, canonicalIdentity = canonicalIdentity,
    )

    internal constructor(comPtr: ComPtr) : super(comPtr)

    /**
     * Attaches an ABI-owned, statically typed pointer with its WinMD marshaling
     * policy, as in CsWinRT CreateObjectReferenceUnsafe. The pointer must already
     * implement [interfaceId]; this consumes its reference even on failure.
     */
    constructor(
        pointer: RawComPtr,
        interfaceId: Guid,
        marshalingType: WinRTObjectReferenceMarshalingType,
    ) : super(
        classifyProjectedOwner(pointer, interfaceId, marshalingType), interfaceId, pointer, consumeOnFailure = true,
    )

    constructor(
        pointer: RawComPtr,
        interfaceId: Guid = IID.IInspectable,
        preventReleaseOnDispose: Boolean = false,
        isAggregated: Boolean = false,
    ) : super(pointer, interfaceId, PlatformAbi.nullComPtr, preventReleaseOnDispose, isAggregated)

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

@RetainNativeEntry @NoNativeInline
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
    return readOwnedAbiResult { active ->
        var owned = RawAddress.Null
        try {
            val found = tryWithLeasedQueryInterface(
                active, interfaceId, { isAggregated }, { referenceTrackerHandle },
            ) { queried ->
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
    return InspectableReference(pointer.asRawComPtr(), interfaceId, marshalingType)
}

@PublishedApi
@RetainNativeEntry @NoNativeInline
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

@RetainNativeEntry @NoNativeInline
internal fun throwNullFastAbiBase(vtableSlot: Int): Nothing =
    throw WinRTUnsupportedOperationException(
        "Fast ABI default-interface object reference returned a null pointer from vtable slot $vtableSlot",
        KnownHResults.E_POINTER,
    )
