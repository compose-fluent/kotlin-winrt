package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

/**
 * Compiler hook for final generated RCWs whose projected interfaces always use their native
 * identity. Authored and composable objects can select a managed or outer identity at call time.
 */
@InternalWinRTApi
interface WinRTNativeProjectionInput : IWinRTObject

interface IWinRTObject {
    val nativeObject: ComObjectReference

    /**
     * Kotlin-side equivalent of the "typed RCW" fast-path in cswinrt's `SingleInterfaceOptimizedObject`.
     *
     * When a wrapper already represents a specific projected interface type, later runtime projection code
     * must be able to retrieve that object reference directly instead of redundantly issuing `QueryInterface`.
     */
    val primaryTypeHandle: WinRTTypeHandle?
        get() = null

    val hasUnwrappableNativeObject: Boolean
        get() = true

    val queryInterfaceCache: ConcurrentCacheMap<WinRTTypeHandle, ComObjectReference>
        get() = nativeObject.projectedObjectState.queryInterfaceCache

    val additionalTypeData: ConcurrentCacheMap<WinRTTypeHandle, Any>
        get() = nativeObject.projectedObjectState.additionalTypeData

    fun isInterfaceImplemented(
        interfaceType: WinRTTypeHandle,
        throwIfNotImplemented: Boolean = false,
    ): Boolean =
        winRTObjectSupport.isInterfaceImplemented(
            instance = this,
            primaryTypeHandle = nativePrimaryTypeHandle(),
            interfaceType = interfaceType,
            nativeObject = nativeObject,
            throwIfNotImplemented = throwIfNotImplemented,
            tryQueryInterface = nativeObject::tryQueryInterface,
            missingInterfaceError = ::missingInterfaceError,
        )

    fun getObjectReferenceForType(interfaceType: WinRTTypeHandle): ComObjectReference =
        winRTObjectSupport.getObjectReferenceForType(
            instance = this,
            primaryTypeHandle = nativePrimaryTypeHandle(),
            interfaceType = interfaceType,
            nativeObject = nativeObject,
            tryQueryInterface = nativeObject::tryQueryInterface,
            missingInterfaceError = ::missingInterfaceError,
        )

    fun <T : Any> getOrAddAdditionalTypeData(
        type: WinRTTypeHandle,
        factory: () -> T,
    ): T =
        winRTObjectSupport.getOrAddAdditionalTypeData(
            instance = this,
            type = type,
            factory = factory,
        )
}

// CsWinRT MarshalInspectable.CreateMarshaler2 uses objRef.AsValue(iid). A runtime-class
// wrapper can hold IInspectable (for example a XAML connector target), even though
// its projected primary type describes the default interface. Only bypass QI when
// the stored native reference actually has that interface's ABI layout.
private fun IWinRTObject.nativePrimaryTypeHandle(): WinRTTypeHandle? =
    primaryTypeHandle?.takeIf { it.interfaceId == nativeObject.interfaceId }

// Use the platform's lateinit intrinsic, including on Native where the exception is internal.
private object UninitializedProjection {
    lateinit var nativeObject: ComObjectReference
}

abstract class WinRTObjectBase<T : ComObjectReference>(
    nativeObject: T?,
    primaryTypeHandle: WinRTTypeHandle?,
) : IWinRTObject {
    @kotlin.concurrent.Volatile
    private var objectState: WinRTObjectState<ComObjectReference>? = null

    private fun objectState(): WinRTObjectState<ComObjectReference> =
        objectState ?: withObjectReferenceLock(this) {
            objectState ?: WinRTObjectState<ComObjectReference>().also { objectState = it }
        }

    final override val queryInterfaceCache: ConcurrentCacheMap<WinRTTypeHandle, ComObjectReference>
        get() = objectState().queryInterfaceCache

    final override val additionalTypeData: ConcurrentCacheMap<WinRTTypeHandle, Any>
        get() = objectState().additionalTypeData

    internal fun borrowInterfaceForMarshaling(type: WinRTTypeHandle): ComObjectReference? =
        resolveInterfaceForMarshaling(type)

    protected open fun resolveInterfaceForMarshaling(type: WinRTTypeHandle): ComObjectReference? =
        borrowInterfaceThroughPublicLookup(type)

    // An explicitly cached reference takes precedence. Checking an uninitialized
    // cache must not allocate a map or lock just to pass a typed ABI argument.
    @PublishedApi
    internal fun cachedInterfaceForMarshaling(type: WinRTTypeHandle): ComObjectReference? =
        objectState?.cachedQueryInterface(type)

    @PublishedApi
    @RetainNativeEntry @NoNativeInline
    internal fun tryAcquireInterfaceForMarshaling(iid: Guid): IUnknownReference? =
        nativeObject.querySecondary(iid, required = false)?.let { nativeObject.ownInterfaceReference(it) }

    /** Uses the same secondary-interface field as the generated member accessors. */
    protected inline fun borrowGeneratedInterface(
        type: WinRTTypeHandle,
        crossinline read: () -> IUnknownReference?,
        crossinline publish: (IUnknownReference) -> Unit,
    ): ComObjectReference? {
        if (isObjectDisposed) throwDisposedObjectReference()
        val cached = cachedInterfaceForMarshaling(type) ?: read()
        if (cached != null) {
            if (cached.isDisposed) throwDisposedObjectReference()
            return cached
        }
        val candidate = tryAcquireInterfaceForMarshaling(type.interfaceId) ?: return null
        return publishGeneratedWinRTObjectReference(candidate, read, publish)
    }

    @kotlin.concurrent.Volatile
    private var _nativeObject: T? = null

    init {
        if (nativeObject != null) _nativeObject = nativeObject
    }

    @PublishedApi internal var embeddedPointerBits = 0L
        private set
    private val embeddedLeases = atomic(0)
    private val embeddedRegistration = atomic<Any?>(null)

    @InternalWinRTApi
    protected constructor(
        reference: T?, type: WinRTTypeHandle, bits: Long, canonical: Boolean,
        activation: ActivationFactoryReference?, unpublished: Boolean = true,
    ) : this(reference, type) {
        if (activation != null) {
            val eager = ActivationFactoryReferenceSupport.activateInstance(
                activation, type.interfaceId, WinRTObjectReferenceMarshalingType.Agile, this,
            )
            @Suppress("UNCHECKED_CAST")
            if (eager != null) _nativeObject = eager as T
        } else if (bits != 0L) {
            initializeFusedOwner(bits, canonical)
        }
        if (!unpublished && embeddedPointerBits != 0L) persistFusedForActivation()
    }

    internal fun persistFusedForActivation() {
        try {
            persistFusedIfUnpublished()
        } catch (failure: Throwable) {
            ComWrappersSupport.rethrowAfterProjectionCleanup(failure) { closeFusedEmbeddedIfUnpublished() }
        }
    }

    internal fun initializeFusedOwner(bits: Long, canonical: Boolean) {
        embeddedPointerBits = bits
        if (canonical) embeddedRegistration.value = UnpublishedCanonicalEmbeddedRegistration
    }

    final override var nativeObject: T
        get() = _nativeObject ?: materializeReference()
        protected set(value) { _nativeObject = value }

    @PublishedApi internal val hasInitializedNativeObject: Boolean
        get() = embeddedPointerBits != 0L || _nativeObject != null

    internal val hasMaterializedNativeObject: Boolean get() = _nativeObject != null

    @PublishedApi
    internal fun isLiveFusedOrMaterialized(): Boolean {
        if (embeddedPointerBits != 0L) {
            val count = embeddedLeases.value
            if (count != PROMOTED) return count >= 0
            // Promotion publishes the lease count first. The getter waits for its owner.
            return !isMaterializedObjectDisposed()
        }
        return _nativeObject != null && !isMaterializedObjectDisposed()
    }

    @PublishedApi internal val isObjectDisposed: Boolean
        get() {
            if (embeddedPointerBits != 0L) {
                val count = embeddedLeases.value
                if (count != PROMOTED) return count < 0
            }
            return isMaterializedObjectDisposed()
        }

    @NoNativeInline
    private fun isMaterializedObjectDisposed(): Boolean = nativeObject.isDisposed

    @PublishedApi internal fun tryGetInitializedNativeObject(): T? =
        if (hasInitializedNativeObject) nativeObject else null

    internal val hasVerifiedCanonicalIdentity: Boolean
        get() = embeddedRegistration.value === UnpublishedCanonicalEmbeddedRegistration

    // A null registration belongs to the constructor only for a fused pointer.
    private fun Any?.isUnpublishedFused() =
        embeddedPointerBits != 0L && (this == null || this === UnpublishedCanonicalEmbeddedRegistration)

    internal val isFusedUnpublished: Boolean get() = embeddedRegistration.value.isUnpublishedFused()

    internal fun transferFusedToIdentity(): Boolean {
        val old = embeddedRegistration.value
        return old.isUnpublishedFused() && embeddedRegistration.compareAndSet(old, this)
    }

    // The shard lock can call this while a materializer waits for the shard.
    // Never take the object lock or enter COM here.
    internal fun detachFusedFromIdentity(persist: Boolean) {
        while (true) {
            val current = embeddedRegistration.value
            if (current === this) {
                if (persist) {
                    val cleaner = registerEmbeddedPointer(this, RawAddress(embeddedPointerBits))
                    if (embeddedRegistration.compareAndSet(this, cleaner)) return
                    disarmEmbeddedPointer(cleaner)
                } else if (embeddedRegistration.compareAndSet(this, null)) {
                    return
                }
                continue
            }
            // Materialization already handed table ownership to the InspectableReference.
            (current as ComObjectReference).detachEmbeddedFromIdentity(this, persist)
            return
        }
    }

    internal fun persistFusedIfUnpublished() {
        val old = embeddedRegistration.value
        if (old.isUnpublishedFused()) persistRegistration(old)
    }

    private fun persistRegistration(old: Any?) {
        val cleaner = registerEmbeddedPointer(this, RawAddress(embeddedPointerBits))
        if (!embeddedRegistration.compareAndSet(old, cleaner)) disarmEmbeddedPointer(cleaner)
    }

    @Suppress("UNCHECKED_CAST")
    @RetainNativeEntry @NoNativeInline
    private fun materializeReference(): T {
        if (embeddedPointerBits == 0L) {
            return UninitializedProjection.nativeObject as T
        }
        return withObjectReferenceLock(this) {
            _nativeObject?.let { return it }
            val iid = primaryTypeHandle!!.interfaceId
            lateinit var reference: InspectableReference
            while (true) {
                val current = embeddedRegistration.value
                if (current === this) {
                    // Preserve table ownership without detaching or allocating a cleaner.
                    val candidate = InspectableReference(this, iid, this)
                    if (!embeddedRegistration.compareAndSet(this, candidate)) continue
                    reference = candidate
                    break
                }
                if (current.isUnpublishedFused()) {
                    persistFusedIfUnpublished()
                    continue
                }
                reference = InspectableReference(this, iid, checkNotNull(current))
                embeddedRegistration.value = reference
                break
            }
            // Publish the count before exposing the reference. A call observing
            // PROMOTED in this short interval waits on this same lock in the getter.
            while (true) {
                val count = embeddedLeases.value
                reference.seedEmbeddedCalls(count)
                if (embeddedLeases.compareAndSet(count, PROMOTED)) break
            }
            (reference as T).also { _nativeObject = it }
        }
    }

    internal fun closeFusedEmbeddedIfUnpublished() {
        val release = withObjectReferenceLock(this) {
            if (!isFusedUnpublished || !embeddedLeases.compareAndSet(0, Int.MIN_VALUE)) false
            else {
                embeddedRegistration.value = ReleasedEmbeddedRegistration
                true
            }
        }
        if (release) releaseAfterTracking { disposeComAbi(RawAddress(embeddedPointerBits)) }
        else nativeObject.close()
    }

    @PublishedApi internal fun beginFusedEmbeddedCall() {
        if (!embeddedLeases.compareAndSet(0, 1)) beginNested()
    }

    @RetainNativeEntry @NoNativeInline
    private fun beginNested() {
        beginAgileLease(
            { embeddedLeases.value }, { a, b -> embeddedLeases.compareAndSet(a, b) },
            { nativeObject.beginEmbeddedCall() },
        )
    }

    internal fun tryEndFusedEmbeddedCall(): Boolean = embeddedLeases.compareAndSet(1, 0)

    @PublishedApi internal fun endFusedEmbeddedCall() {
        if (!tryEndFusedEmbeddedCall()) endNested()
    }

    @RetainNativeEntry @NoNativeInline
    private fun endNested() {
        endAgileLease(
            { embeddedLeases.value }, { a, b -> embeddedLeases.compareAndSet(a, b) },
            { nativeObject.endEmbeddedCall() }, { error("Unexpected closed fused lease") },
        )
    }

    // Keep the external-owner fallback out of each generated default member.
    @RetainNativeEntry @NoNativeInline
    @PublishedApi internal fun beginExternalCall() = nativeObject.beginCallWithState()
    @RetainNativeEntry @NoNativeInline
    @PublishedApi internal fun externalPointer(state: RawComObjectReferenceSupport?) = nativeObject.pointerForCallState(state)
    @RetainNativeEntry @NoNativeInline
    @PublishedApi internal fun endExternalCall(state: RawComObjectReferenceSupport?) = nativeObject.endCallWithState(state)

    @PublishedApi @Suppress("NOTHING_TO_INLINE")
    internal inline fun beginObjectCallWithState(): RawComObjectReferenceSupport? {
        if (embeddedPointerBits == 0L) return beginExternalCall()
        beginFusedEmbeddedCall()
        return null
    }

    @PublishedApi @Suppress("NOTHING_TO_INLINE")
    internal inline fun pointerForObjectCallState(state: RawComObjectReferenceSupport?): RawComPtr =
        if (embeddedPointerBits != 0L) RawComPtr(embeddedPointerBits) else externalPointer(state)

    @PublishedApi @Suppress("NOTHING_TO_INLINE")
    internal inline fun endObjectCallWithState(state: RawComObjectReferenceSupport?) {
        if (embeddedPointerBits == 0L) return endExternalCall(state)
        try {
            endFusedEmbeddedCall()
        } finally {
            winRTKeepAlive(this)
        }
    }

    internal inline fun <R> withLeasedObjectPointer(block: (RawComPtr) -> R): R {
        val state = beginObjectCallWithState()
        try {
            return block(pointerForObjectCallState(state))
        } finally {
            endObjectCallWithState(state)
        }
    }

    final override var primaryTypeHandle: WinRTTypeHandle? = primaryTypeHandle
        protected set

}

private val winRTObjectSupport =
    WinRTObjectSupport<IWinRTObject, ComObjectReference>(
        queryInterfaceCacheFor = IWinRTObject::queryInterfaceCache,
        additionalTypeDataFor = IWinRTObject::additionalTypeData,
        closeReference = ComObjectReference::close,
        validateReference = { if (it.isDisposed) throwDisposedObjectReference() },
        ownReference = { owner, reference -> owner.ownInterfaceReference(reference) },
    )

private fun missingInterfaceError(interfaceType: WinRTTypeHandle): Throwable =
    WinRTUnsupportedOperationException(
        "Interface '${interfaceType.projectedTypeName}' is not implemented.",
        KnownHResults.E_NOINTERFACE,
    )
