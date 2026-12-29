package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

@InternalWinRTApi
data class WinRTDelegateDescriptor(
    val interfaceId: Guid,
    val parameterKinds: List<WinRTDelegateValueKind>,
    val returnKind: WinRTDelegateValueKind = WinRTDelegateValueKind.UNIT,
    val parameterStructAdapters: List<NativeStructAdapter<*>?> = emptyList(),
    val returnStructAdapter: NativeStructAdapter<*>? = null,
    val runtimeClassName: String? = null,
    val parameterTypeHandles: List<WinRTTypeHandle?> = emptyList(),
) {
    // Like CsWinRT's closed EventHandlerInterfaceEntries, reuse the type-level table
    // without building a structural cache key on every managed delegate instance.
    @kotlin.concurrent.Volatile
    internal var cachedCcwDefinition: WinRTDelegateCcwTemplates.CachedDefinition? = null

    @kotlin.concurrent.Volatile
    private var compatibilityFactory: WinRTDelegateFactory? = null

    // The compiler hoists a closed generic descriptor once per ABI shape.
    // Factory races are harmless: definitions and vtables use the shared template cache.
    internal fun compatibilityCcwFactory(): WinRTDelegateFactory =
        compatibilityFactory ?: WinRTDelegateFactory(this).also { compatibilityFactory = it }

    internal val mayOwnArguments = parameterKinds.any { it.mayOwnArgument }
    internal val parameterlessScalarResult = if (parameterKinds.isEmpty()) returnKind.scalarReader else null

    /** Closed ABI signature reused by the delegate vtable and every invocation of this type. */
    val functionSignature: ComMethodSignature =
        WinRTDelegateAbiMarshaller.functionSignature(this)

    internal val preparedCall = prepareComMethodCall(functionSignature)

    private val referenceId = atomic<Guid?>(null)

    /** The closed `IReference<TDelegate>` IID is only needed when boxing or building a new CCW template. */
    val referenceInterfaceId: Guid
        get() = referenceId.value ?: publishReferenceId()

    private fun publishReferenceId(): Guid {
        val id = ParameterizedInterfaceId.createFromParameterizedInterface(
            IID.IReference,
            WinRTTypeSignature.delegate(interfaceId),
        )
        // Concurrent callers of either getter must observe the same Guid instance.
        return if (referenceId.compareAndSet(null, id)) id else checkNotNull(referenceId.value)
    }

    init {
        require(parameterTypeHandles.isEmpty() || parameterTypeHandles.size == parameterKinds.size) {
            "Delegate projected type count must match parameter kind count."
        }
        require(returnKind.isSupportedDelegateReturnKind()) {
            "Unsupported delegate return kind: $returnKind."
        }
        require(parameterStructAdapters.isEmpty() || parameterStructAdapters.size == parameterKinds.size) {
            "Delegate struct adapter count ${parameterStructAdapters.size} must match parameter kind count ${parameterKinds.size}."
        }
        parameterKinds.forEachIndexed { index, kind ->
            if (kind == WinRTDelegateValueKind.STRUCT) {
                require(parameterStructAdapter(index) != null) {
                    "Delegate STRUCT parameter at index $index requires a NativeStructAdapter."
                }
            }
        }
        if (returnKind == WinRTDelegateValueKind.STRUCT) {
            require(returnStructAdapter != null) {
                "Delegate STRUCT return requires a NativeStructAdapter."
            }
        }
    }

    fun parameterStructAdapter(index: Int): NativeStructAdapter<*>? =
        parameterStructAdapters.getOrNull(index)

    fun typedEventHandlerSignature(
        genericDelegateIid: Guid,
        vararg argumentSignatures: WinRTTypeSignature,
    ): WinRTTypeSignature {
        require(argumentSignatures.size == parameterKinds.size) {
            "Signature count ${argumentSignatures.size} must match parameter kind count ${parameterKinds.size}."
        }
        return WinRTTypeSignature.parameterizedInterface(genericDelegateIid, *argumentSignatures)
    }

    fun referenceInterfaceId(): Guid = referenceInterfaceId
}

private fun WinRTDelegateValueKind.isSupportedDelegateReturnKind(): Boolean =
    when (this) {
        WinRTDelegateValueKind.UNIT,
        WinRTDelegateValueKind.BOOLEAN,
        WinRTDelegateValueKind.INT8,
        WinRTDelegateValueKind.UINT8,
        WinRTDelegateValueKind.INT16,
        WinRTDelegateValueKind.UINT16,
        WinRTDelegateValueKind.INT32,
        WinRTDelegateValueKind.UINT32,
        WinRTDelegateValueKind.INT64,
        WinRTDelegateValueKind.UINT64,
        WinRTDelegateValueKind.FLOAT,
        WinRTDelegateValueKind.DOUBLE,
        WinRTDelegateValueKind.CHAR16,
        WinRTDelegateValueKind.GUID,
        WinRTDelegateValueKind.STRUCT,
        WinRTDelegateValueKind.HSTRING,
        WinRTDelegateValueKind.OBJECT,
        WinRTDelegateValueKind.IUNKNOWN,
        WinRTDelegateValueKind.IINSPECTABLE,
        -> true
        WinRTDelegateValueKind.UINT8_ARRAY -> false
    }

/**
 * Used by generated single-expression consumers. The factory constructs a fresh delegate
 * wrapper and transfers it exclusively to the runtime. A reentrant or concurrent consumer
 * can acquire the same projected object while its Invoke is running. A reusable factory
 * and its generated invoke block must never retain their privately constructed wrapper.
 */
@InternalWinRTApi
abstract class WinRTTemporaryDelegateInvocation protected constructor(
    @PublishedApi internal val type: WinRTTypeHandle,
    internal val factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
    private val reusable: Boolean = false,
) {
    internal val reusesUnobservedShells: Boolean get() = reusable

    /** Returns the ABI-owned getter result. Zero takes the source expression's null branch. */
    @Suppress("NOTHING_TO_INLINE")
    inline fun readOwnedPointer(receiver: IWinRTObject, slot: Int): Long =
        if (receiver is WinRTObjectBase<*>) winRTReadOwnedInterfaceGetter(receiver, slot).value
        else readOwnedReference(receiver.nativeObject, slot)

    @PublishedApi
    internal fun readOwnedReference(reference: ComObjectReference, slot: Int): Long =
        winRTReadOwnedInterfaceGetter(reference, slot).value

    fun cachedCandidate(pointer: Long): Any? =
        ComWrappersSupport.findReusableTemporaryDelegate(pointer)

    fun matchesOwnedPointer(pointer: Long, cached: WinRTGeneratedDelegateReference): Boolean = cached.ownsAgileDelegatePointer(pointer)

    /** The generated caller has matched its final wrapper and the getter's owned agile interface. */
    fun invokeOwnedScalar(pointer: Long, cached: WinRTGeneratedDelegateReference): Long = try {
        consumeOwnedScalarBits(RawAddress(pointer), WinRTDelegateVftblSlots.Invoke)
    } finally {
        winRTKeepAlive(cached)
    }

    fun releaseCached(pointer: Long) = WinRTPlatformApi.releaseRaw(RawAddress(pointer))

    /** The generated caller consumes a non-null result once, with its concrete scalar return type. */
    inline fun <R> consumeAfterLookup(pointer: Long, candidateHint: Any?, invoke: (Any) -> R): R =
        consumeWithScope(pointer, candidateHint, invoke) { key, candidate ->
            try {
                invoke(candidate)
            } finally {
                ComWrappersSupport.finishTemporaryDelegate(key, candidate, this)
            }
        }

    /** Generated zero-argument scalar delegates only. The decoder interprets the ABI result word. */
    inline fun <R> consumeScalarAfterLookup(
        pointer: Long, candidateHint: Any?, decode: (Long) -> R, invoke: (Any) -> R,
    ): R = consumeWithScope(pointer, candidateHint, invoke) { key, candidate ->
        if (candidate.directOwner == null) {
            decode(ComWrappersSupport.invokeTemporaryScalar(key, candidate, this))
        } else {
            try {
                invoke(candidate)
            } finally {
                ComWrappersSupport.finishTemporaryDelegate(key, candidate, this)
            }
        }
    }

    @PublishedApi
    internal inline fun <R> consumeWithScope(
        pointer: Long, candidateHint: Any?, invoke: (Any) -> R,
        scoped: (Long, WinRTGeneratedDelegateReference) -> R,
    ): R {
        val raw = RawAddress(pointer)
        var key = pointer
        var policy = WinRTObjectReferenceMarshalingType.Unknown
        val cached = ComWrappersSupport.lookupTemporaryDelegateAfterHint(raw, type, candidateHint) { identity, marshaling ->
            key = identity
            policy = marshaling
        }
        if (cached != null) return invoke(cached)
        val candidate = ComWrappersSupport.constructTemporaryDelegate(raw, key, policy, this)
        val published = ComWrappersSupport.publishTemporaryDelegate(key, pointer, type, candidate)
        if (published != null) return invoke(published)
        return scoped(key, candidate)
    }
}
