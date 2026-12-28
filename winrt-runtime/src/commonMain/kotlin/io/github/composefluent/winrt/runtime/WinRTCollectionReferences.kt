package io.github.composefluent.winrt.runtime

@PublishedApi
internal object WinRTCollectionSlots {
    const val KeyValuePairKey: Int = 6
    const val KeyValuePairValue: Int = 7
    const val IterableFirst: Int = 6
    const val IteratorCurrent: Int = 6
    const val IteratorHasCurrent: Int = 7
    const val IteratorMoveNext: Int = 8
    const val VectorGetAt: Int = 6
    const val VectorSize: Int = 7
    const val VectorGetView: Int = 8
    internal const val VectorViewIndexOf: Int = 8
    internal const val VectorIndexOf: Int = 9
    const val VectorRemoveAt: Int = 12
    const val VectorAppend: Int = 13
    const val VectorRemoveAtEnd: Int = 14
    const val VectorClear: Int = 15
    // IMap and IMapView share the Lookup and HasKey ABI slots.
    const val MapLookup: Int = 6
    const val MapHasKey: Int = 8
    const val MapViewLookup: Int = MapLookup
    const val MapViewSize: Int = 7
    const val MapViewHasKey: Int = MapHasKey
    const val MapViewSplit: Int = 9
    const val MapSize: Int = 7
    const val MapGetView: Int = 9
    const val MapInsert: Int = 10
    const val MapRemove: Int = 11
    const val MapClear: Int = 12
}

internal inline fun <K, V> projectedMapLookup(
    reference: WinRTCollectionReferenceBase,
    keyAdapter: WinRTReferenceValueAdapter<K>,
    values: WinRTReferenceValueAdapter<V>,
    crossinline valueLookup: (K) -> V?,
): (K) -> V? {
    if (!keyAdapter.usesValueAbi && !values.usesValueAbi) return keyAdapter.mapLookup(reference, values)
    return { key -> valueLookup(key) }
}

internal class ReferenceMapLookup<K, V>(
    reference: WinRTCollectionReferenceBase,
    private val keyAdapter: WinRTReferenceValueAdapter<K>,
    private val valueAdapter: WinRTReferenceValueAdapter<V>,
) : (K) -> V?, RawAddressPairAction<V?> {
    private val owner = reference.comPtr

    override fun invoke(key: K): V? = keyAdapter.withInputAbiAndPointerOutRaw(key, this)
    override fun invoke(first: RawAddress, second: RawAddress): V? =
        owner.tryGetProjectedMapValue(first, second, valueAdapter, null)
}

internal expect fun ComPtr.hasStringMapKey(key: String): Boolean

internal expect fun <V> stringMapLookup(
    reference: WinRTCollectionReferenceBase,
    values: WinRTReferenceValueAdapter<V>,
): (String) -> V?

internal expect fun bumpRcwInvalidationEpoch()

@PublishedApi internal const val MAP_PREFER_HAS_KEY = 1
@PublishedApi internal const val MAP_RELEASE_EXPECTED = 2
@PublishedApi internal const val MAP_CHECK_NON_NULL = 4
@PublishedApi internal const val MAP_FOUND = 1
@PublishedApi internal const val MAP_ATTEMPTED = 2
@PublishedApi internal const val MAP_MATCHED = 4
@PublishedApi internal const val MAP_ADAPT = 8

internal fun <T> ComPtr.tryGetProjectedMapValue(
    key: RawAddress,
    resultOut: RawAddress,
    adapter: WinRTReferenceValueAdapter<out T>,
    absent: T?,
    preflight: Boolean = false,
): T? {
    val found = tryReadMapValue(adapter, { PlatformAbi.readPointer(resultOut) }) { instance ->
        invokeMapTryLookup(instance, WinRTCollectionSlots.MapHasKey, WinRTCollectionSlots.MapLookup, key, resultOut,
            if (preflight || preferHasKey) MAP_PREFER_HAS_KEY else 0, 0L)
    }
    return if (found) adapter.projectOwnedAbi(PlatformAbi.readPointer(resultOut)) else absent
}

// Keep apartment resolution and disconnect cleanup outside the compact map lease.
@PublishedApi
@NoNativeInline
internal fun RawComObjectReferenceSupport.beginMapCall() = beginCall()

@PublishedApi
@NoNativeInline
internal fun RawComObjectReferenceSupport.endMapCall() = endCall()

@PublishedApi
@NoNativeInline
internal fun RawComObjectReferenceSupport.mapCallPointer(): RawComPtr = pointerForCurrentContext()

@PublishedApi
@NoNativeInline
internal fun rejectMapResult(values: WinRTReferenceValueAdapter<*>, pointer: RawAddress, bits: Int, hr: Int) {
    if (bits and MAP_ATTEMPTED != 0) values.rejectLookupValue(pointer, hr)
    else WinRTPlatformApi.checkSucceededRaw(hr)
}

// Keep the packed Native result and the out-parameter path under the same ownership rule.
// Only Lookup writes a value. HasKey can leave a boolean in the out slot on the JVM.
@PublishedApi
internal inline fun ComPtr.tryReadMapValue(
    values: WinRTReferenceValueAdapter<*>,
    crossinline pointer: () -> RawAddress,
    crossinline read: (RawComPtr) -> Long,
): Boolean {
    val state = eagerSupport
    try {
        if (state != null) state.beginMapCall() else beginCompactCall()
        val found: Boolean
        try {
            val status = read(state?.mapCallPointer() ?: (this as ComPtr.AgilePointerOwner).ownedPointer)
            val hr = status.toInt()
            val bits = (status ushr 32).toInt()
            if (bits and MAP_ADAPT != 0) preferHasKey = true
            if (hr < 0) {
                // Capture the ABI error before the receiver's final Release.
                rejectMapResult(values, if (bits and MAP_ATTEMPTED != 0) pointer() else RawAddress.Null, bits, hr)
            }
            found = bits and MAP_FOUND != 0 && hr >= 0
        } catch (failure: Throwable) {
            ComWrappersSupport.rethrowAfterProjectionCleanup(failure) {
                if (state != null) state.endMapCall() else endCompactCall()
            }
        }
        try {
            if (state != null) state.endMapCall() else endCompactCall()
        } catch (failure: Throwable) {
            if (found && !PlatformAbi.isNull(pointer())) values.failElementRead(pointer(), failure)
            throw failure
        }
        return found
    } finally {
        winRTKeepAlive(this)
    }
}

// Older inline projections pass the two status words separately.
@PublishedApi
internal inline fun <T> projectMapLookupResult(status: Long, readResult: () -> RawAddress, project: (RawAddress) -> T): T? =
    projectMapLookupResult(status, readResult, null, project)

@PublishedApi
internal inline fun <T> projectMapLookupResult(
    status: Long,
    readResult: () -> RawAddress,
    absent: T?,
    project: (RawAddress) -> T,
): T? {
    val hr = status.toInt()
    if (status ushr 32 == 0L) {
        WinRTPlatformApi.checkSucceededRaw(hr)
        return absent
    }
    return projectWinRTLookupResult(hr, readResult(), project, absent)
}

/** Low word: HRESULT of the last call. High word: lookup status bits. */
internal expect fun invokeMapTryLookup(
    instance: RawComPtr, hasKeySlot: Int, lookupSlot: Int, key: RawAddress, resultOut: RawAddress,
    flags: Int, expected: Long,
): Long

open class WinRTCollectionReferenceBase : IUnknownReference {
    internal constructor(target: FusedClosedCollectionOwner, shape: ClosedProjectionShape, registration: Any) :
        super(target, shape, registration) {
        closedIdentityShape = shape
        registrationTarget = target
    }

    // A persisted cleaner observes the original helper even after promotion.
    private var registrationTarget: FusedClosedCollectionOwner? = null

    internal var closedIdentityShape: ClosedProjectionShape? = null
        private set
    internal constructor(pointer: RawComPtr, shape: ClosedProjectionShape) : super(pointer, shape) {
        closedIdentityShape = shape
    }
    internal constructor(owner: ComPtr) : super(owner)

    constructor(
        pointer: RawAddress,
        interfaceId: Guid,
        preventReleaseOnDispose: Boolean = false,
    ) : super(pointer.asRawComPtr(), interfaceId, preventReleaseOnDispose = preventReleaseOnDispose)

    protected fun invokeNullableAbiMethod(slot: Int): RawAddress? =
        RawObjectAbiSupport.nullableAbiResult { resultOut ->
            invokeSlot(slot, resultOut)
        }

    // Only for an indexed getter known to return a COM interface, never an HSTRING or a raw value.
    internal fun readOwnedInterfaceAt(slot: Int, index: UInt): RawAddress =
        readOwnedAbiResult { instance ->
            withVtablePointerResult(instance, slot, index) { hr, pointer ->
                if (hr < 0) throwOwnedInterfaceResultFailure(hr, pointer, "WinRT call")
                pointer
            }
        }

    protected fun invokeNullableAbiMethodWithUInt32Arg(slot: Int, value: UInt): RawAddress? =
        comPtr.withCallPointer { active ->
            withVtablePointerResult(active, slot, value) { hr, pointer ->
                WinRTPlatformApi.checkSucceededRaw(hr)
                if (PlatformAbi.isNull(pointer)) null else pointer
            }
        }

    protected fun invokeNullableAbiMethodWithObjectArg(slot: Int, value: RawAddress): RawAddress? =
        RawObjectAbiSupport.nullableAbiResult { resultOut ->
            invokeSlot(slot, value, resultOut)
        }

    protected fun invokeLookupAbiMethodWithObjectArg(slot: Int, value: RawAddress): RawAddress? =
        RawObjectAbiSupport.lookupAbiResult { resultOut ->
            invokeSlot(slot, value, resultOut)
        }

    internal open fun <T> lookupProjectedOrNull(
        key: RawAddress, adapter: WinRTReferenceValueAdapter<out T>, absent: T? = null,
    ): T? = acquireNativeScalarScratchFrame(clear = true).use { frame ->
        throwIfDisposed()
        comPtr.tryGetProjectedMapValue(key, frame.pointer, adapter, absent)
    }

    protected fun <T> invokeLookupProjectedMethodWithObjectArg(
        slot: Int,
        value: RawAddress,
        adapter: WinRTReferenceValueAdapter<T>,
    ): T? =
        RawObjectAbiSupport.lookupResult(
            invoke = { resultOut ->
                invokeSlot(slot, value, resultOut)
            },
            project = { result ->
                adapter.projectOwnedAbi(result)
            },
        )

    protected fun <T> invokeLookupProjectedMethodWithObjectArg(
        slot: Int,
        value: RawAddress,
        resultOut: RawAddress,
        adapter: WinRTReferenceValueAdapter<T>,
    ): T? =
        RawObjectAbiSupport.lookupResult(
            resultOut = resultOut,
            invoke = { output ->
                invokeSlot(slot, value, output)
            },
            project = { result ->
                adapter.projectOwnedAbi(result)
            },
        )

    protected fun <T> invokeLookupProjectedMethodWithHStringArg(
        slot: Int,
        value: String,
        adapter: WinRTReferenceValueAdapter<T>,
    ): T? {
        return comPtr.withCallPointer { instance ->
            winRTDirectInvokeHStringPointerResult(instance, slot, value) { hResult, result ->
                RawObjectAbiSupport.lookupResult(hResult, result) { pointer ->
                    adapter.projectOwnedAbi(pointer)
                }
            }
        }
    }

    protected fun invokeIndexOfObjectArg(slot: Int, value: ComObjectReference): Pair<Boolean, UInt> =
        RawObjectAbiSupport.indexOfResult { indexOut, foundOut ->
            value.comPtr.withCallPointer { pointer -> invokeSlot(slot, pointer.asRawAddress(), indexOut, foundOut) }
        }

    protected fun invokeIndexOfAbiArg(slot: Int, value: RawAddress): Pair<Boolean, UInt> =
        RawObjectAbiSupport.indexOfResult { indexOut, foundOut ->
            invokeSlot(slot, value, indexOut, foundOut)
        }

    protected fun invokeObjectGetMany(
        slot: Int,
        startIndex: UInt?,
        capacity: Int,
    ): List<IUnknownReference?> =
        readObjectBatch(slot, startIndex ?: 0u, capacity, indexed = startIndex != null)

    // Vector and view callers have a concrete UInt. Keep the nullable entry
    // above for iterators and existing subclasses, including UInt.MAX_VALUE.
    internal fun readObjectBatch(
        slot: Int,
        startIndex: UInt,
        capacity: Int,
        indexed: Boolean,
    ): List<IUnknownReference?> =
        RawObjectAbiSupport.objectGetManyResult(capacity) { itemsOut, countOut ->
            throwIfDisposed()
            comPtr.withCallPointer { receiver ->
                val hr = if (!indexed) {
                    ComVtableInvoker.invokeArgs(receiver, slot, capacity, itemsOut, countOut)
                } else {
                    ComVtableInvoker.invokeArgs(receiver, slot, startIndex, capacity, itemsOut, countOut)
                }
                // A reentrant close can replace the thread's error info at final Release.
                // Check here so the outer rollback also covers a failing receiver cleanup.
                WinRTPlatformApi.checkSucceededRaw(hr)
            }
        }

    protected fun invokeReplaceAllObjectArray(slot: Int, items: List<ComObjectReference>) {
        // Native code can reenter and mutate the source list. Only this snapshot
        // identifies the exact owners whose leases must unwind in reverse order.
        val owners = items.toTypedArray()
        var acquired = 0
        var failure: Throwable? = null
        try {
            for (owner in owners) {
                owner.beginCall()
                acquired++
            }
            val layout = NativeAbiLayout.ADDRESS
            allocateUninitializedBytesOwned(owners.size * layout.byteSize, layout.byteAlignment).use { buffer ->
                owners.forEachIndexed { index, owner ->
                    buffer.writePointer(index * layout.byteSize, owner.pointerForActiveCall().asRawAddress())
                }
                WinRTPlatformApi.checkSucceededRaw(invokeSlot(slot, owners.size, buffer.pointer))
            }
        } catch (error: Throwable) {
            failure = error
        }
        while (acquired > 0) {
            val owner = owners[--acquired]
            failure = failure.attemptRelease { owner.endCall() }
        }
        if (failure != null) throw failure
    }

    internal fun hasProjectedStringKey(key: String): Boolean = comPtr.hasStringMapKey(key)

    protected fun invokeMapViewSplitPointers(slot: Int): Pair<RawAddress, RawAddress> {
        throwIfDisposed()
        return readOwnedInterfacePair(slot)
    }

    protected fun invokeSlot(slot: Int): Int {
        throwIfDisposed()
        return comPtr.withCallPointer { activePointer -> ComVtableInvoker.invoke(activePointer, slot) }
    }

    protected fun invokeSlot(slot: Int, arg0: RawAddress): Int {
        throwIfDisposed()
        return comPtr.withCallPointer { activePointer -> ComVtableInvoker.invokeArgs(activePointer, slot, arg0) }
    }

    protected fun invokeSlot(slot: Int, arg0: UInt): Int {
        throwIfDisposed()
        return comPtr.withCallPointer { activePointer -> ComVtableInvoker.invokeArgs(activePointer, slot, arg0) }
    }

    protected fun invokeSlot(slot: Int, arg0: RawAddress, arg1: RawAddress): Int {
        throwIfDisposed()
        return comPtr.withCallPointer { activePointer -> ComVtableInvoker.invokeArgs(activePointer, slot, arg0, arg1) }
    }

    protected fun invokeSlot(slot: Int, arg0: Int, arg1: RawAddress): Int {
        throwIfDisposed()
        return comPtr.withCallPointer { activePointer -> ComVtableInvoker.invokeArgs(activePointer, slot, arg0, arg1) }
    }

    protected fun invokeSlot(slot: Int, arg0: UInt, arg1: RawAddress): Int {
        throwIfDisposed()
        return comPtr.withCallPointer { activePointer -> ComVtableInvoker.invokeArgs(activePointer, slot, arg0, arg1) }
    }

    protected fun invokeSlot(slot: Int, arg0: RawAddress, arg1: RawAddress, arg2: RawAddress): Int {
        throwIfDisposed()
        return comPtr.withCallPointer { activePointer -> ComVtableInvoker.invokeArgs(activePointer, slot, arg0, arg1, arg2) }
    }

    protected fun invokeSlot(slot: Int, arg0: Int, arg1: RawAddress, arg2: RawAddress): Int {
        throwIfDisposed()
        return comPtr.withCallPointer { activePointer -> ComVtableInvoker.invokeArgs(activePointer, slot, arg0, arg1, arg2) }
    }

    protected fun invokeSlot(slot: Int, arg0: UInt, arg1: Int, arg2: RawAddress, arg3: RawAddress): Int {
        throwIfDisposed()
        return comPtr.withCallPointer { activePointer -> ComVtableInvoker.invokeArgs(activePointer, slot, arg0, arg1, arg2, arg3) }
    }
}

private fun WinRTCollectionReferenceBase.readLookupInterface(key: RawAddress): RawAddress =
    readOwnedAbiResult { active ->
        readOwnedInterfaceOut(allowMissing = true) { out ->
            ComVtableInvoker.invokeArgs(active, WinRTCollectionSlots.MapLookup, key, out)
        }
    }

// The key can be the map itself. A final disconnect then occurs after Lookup has
// already returned a wrapper, and only that unpublished wrapper should be closed.
private inline fun ComObjectReference.withLookupKey(
    crossinline lookup: (RawAddress) -> IUnknownReference?,
): IUnknownReference? {
    val state = beginCallWithState()
    val result = ComWrappersSupport.withProjectionFailureCleanup({ endCallWithState(state) }) {
        lookup(pointerForCallState(state).asRawAddress())
    }
    return ComWrappersSupport.withProjectionFailureCleanup({ result?.close() }) {
        endCallWithState(state)
        result
    }
}

// The collection factory adopts the reference only when it returns successfully.
internal inline fun RawAddress.wrapCollectionReference(
    interfaceId: Guid,
    create: (RawAddress, Guid) -> IUnknownReference,
): IUnknownReference? {
    if (PlatformAbi.isNull(this)) return null
    return ComWrappersSupport.withProjectionFailureCleanup(this) { create(this, interfaceId) }
}

open class WinRTKeyValuePairReference(
    pointer: RawAddress,
    interfaceId: Guid,
    preventReleaseOnDispose: Boolean = false,
) : WinRTCollectionReferenceBase(pointer, interfaceId, preventReleaseOnDispose) {
    open fun key(): IUnknownReference? =
        winRTReadOwnedInterfaceGetter(this, WinRTCollectionSlots.KeyValuePairKey)
            .wrapCollectionReference(IID.IUnknown, ::createUnknownReference)

    open fun keyAbiOrNull(): RawAddress? =
        invokeNullableAbiMethod(WinRTCollectionSlots.KeyValuePairKey)

    open fun value(): IUnknownReference? =
        winRTReadOwnedInterfaceGetter(this, WinRTCollectionSlots.KeyValuePairValue)
            .wrapCollectionReference(IID.IUnknown, ::createUnknownReference)

    open fun valueAbiOrNull(): RawAddress? =
        invokeNullableAbiMethod(WinRTCollectionSlots.KeyValuePairValue)

    protected open fun createUnknownReference(
        pointer: RawAddress,
        interfaceId: Guid,
    ): IUnknownReference = IUnknownReference(pointer.asRawComPtr(), interfaceId)
}

open class WinRTIterableReference : WinRTCollectionReferenceBase {
    internal constructor(owner: ComPtr) : super(owner)

    constructor(
        pointer: RawAddress,
        interfaceId: Guid,
        preventReleaseOnDispose: Boolean = false,
    ) : super(pointer, interfaceId, preventReleaseOnDispose)

    open fun first(iteratorInterfaceId: Guid): WinRTIteratorReference =
        createIteratorReference(winRTReadOwnedInterfaceGetter(this, WinRTCollectionSlots.IterableFirst), iteratorInterfaceId)

    protected open fun createIteratorReference(
        pointer: RawAddress,
        interfaceId: Guid,
    ): WinRTIteratorReference = WinRTIteratorReference(pointer, interfaceId)
}

open class WinRTIteratorReference : WinRTCollectionReferenceBase {
    internal constructor(owner: ComPtr) : super(owner)

    constructor(
        pointer: RawAddress,
        interfaceId: Guid,
        preventReleaseOnDispose: Boolean = false,
    ) : super(pointer, interfaceId, preventReleaseOnDispose)

    open fun current(): IUnknownReference =
        currentOrNull() ?: throw WinRTIllegalStateException(
            "IIterator.Current returned a null COM reference.",
            KnownHResults.E_BOUNDS,
        )

    open fun currentOrNull(): IUnknownReference? =
        winRTReadOwnedInterfaceGetter(this, WinRTCollectionSlots.IteratorCurrent)
            .wrapCollectionReference(IID.IUnknown, ::createUnknownReference)

    open fun currentAbiOrNull(): RawAddress? =
        invokeNullableAbiMethod(WinRTCollectionSlots.IteratorCurrent)

    open fun hasCurrent(): Boolean =
        WinRTProjectionIntrinsic.getBoolean(this, WinRTCollectionSlots.IteratorHasCurrent)

    open fun moveNext(): Boolean =
        WinRTProjectionIntrinsic.getBoolean(this, WinRTCollectionSlots.IteratorMoveNext)

    open fun getMany(capacity: Int): List<IUnknownReference?> {
        require(capacity >= 0) { "capacity must be non-negative." }
        return invokeGetMany(slot = 9, startIndex = null, capacity = capacity)
    }

    protected open fun createUnknownReference(
        pointer: RawAddress,
        interfaceId: Guid,
    ): IUnknownReference = IUnknownReference(pointer.asRawComPtr(), interfaceId)

    protected open fun invokeGetMany(
        slot: Int,
        startIndex: UInt?,
        capacity: Int,
    ): List<IUnknownReference?> = invokeObjectGetMany(slot, startIndex, capacity)
}

open class WinRTVectorViewReference : WinRTCollectionReferenceBase {
    internal constructor(target: FusedClosedCollectionOwner, shape: ClosedProjectionShape, registration: Any) :
        super(target, shape, registration)

    internal constructor(pointer: RawComPtr, shape: ClosedProjectionShape) : super(pointer, shape)
    internal constructor(owner: ComPtr) : super(owner)

    constructor(
        pointer: RawAddress,
        interfaceId: Guid,
        preventReleaseOnDispose: Boolean = false,
    ) : super(pointer, interfaceId, preventReleaseOnDispose)

    open fun getAt(index: UInt): IUnknownReference =
        getAtOrNull(index)
            ?: throw WinRTIllegalStateException(
                "IVectorView.GetAt returned a null COM reference.",
                KnownHResults.E_BOUNDS,
            )

    open fun getAtOrNull(index: UInt): IUnknownReference? =
        readOwnedInterfaceAt(WinRTCollectionSlots.VectorGetAt, index)
            .wrapCollectionReference(IID.IUnknown, ::createUnknownReference)

    open fun getAtAbiOrNull(index: UInt): RawAddress? =
        invokeNullableAbiMethodWithUInt32Arg(WinRTCollectionSlots.VectorGetAt, index)

    open fun size(): UInt =
        WinRTProjectionIntrinsic.getUInt32(this, WinRTCollectionSlots.VectorSize)

    internal fun listSize(): Int = size().toIntChecked("IVectorView.Size")

    open fun indexOf(value: ComObjectReference): Pair<Boolean, UInt> =
        invokeIndexOfMethodWithObjectArg(slot = WinRTCollectionSlots.VectorViewIndexOf, value = value)

    open fun indexOf(value: RawAddress): Pair<Boolean, UInt> =
        invokeIndexOfAbiArg(slot = WinRTCollectionSlots.VectorViewIndexOf, value = value)

    open fun getMany(startIndex: UInt, capacity: Int): List<IUnknownReference?> {
        require(capacity >= 0) { "capacity must be non-negative." }
        return invokeGetMany(slot = 9, startIndex = startIndex, capacity = capacity)
    }

    protected open fun createUnknownReference(
        pointer: RawAddress,
        interfaceId: Guid,
    ): IUnknownReference = IUnknownReference(pointer.asRawComPtr(), interfaceId)

    protected open fun invokeIndexOfMethodWithObjectArg(
        slot: Int,
        value: ComObjectReference,
    ): Pair<Boolean, UInt> = invokeIndexOfObjectArg(slot, value)

    protected open fun invokeGetMany(
        slot: Int,
        startIndex: UInt,
        capacity: Int,
    ): List<IUnknownReference?> = readObjectBatch(slot, startIndex, capacity, indexed = true)
}

open class WinRTVectorReference : WinRTCollectionReferenceBase {
    internal constructor(target: FusedClosedCollectionOwner, shape: ClosedProjectionShape, registration: Any) :
        super(target, shape, registration)

    internal constructor(pointer: RawComPtr, shape: ClosedProjectionShape) : super(pointer, shape)
    internal constructor(owner: ComPtr) : super(owner)

    constructor(
        pointer: RawAddress,
        interfaceId: Guid,
        preventReleaseOnDispose: Boolean = false,
    ) : super(pointer, interfaceId, preventReleaseOnDispose)

    open fun getAt(index: UInt): IUnknownReference =
        getAtOrNull(index)
            ?: throw WinRTIllegalStateException(
                "IVector.GetAt returned a null COM reference.",
                KnownHResults.E_BOUNDS,
            )

    open fun getAtOrNull(index: UInt): IUnknownReference? =
        readOwnedInterfaceAt(WinRTCollectionSlots.VectorGetAt, index)
            .wrapCollectionReference(IID.IUnknown, ::createUnknownReference)

    open fun getAtAbiOrNull(index: UInt): RawAddress? =
        invokeNullableAbiMethodWithUInt32Arg(WinRTCollectionSlots.VectorGetAt, index)

    open fun size(): UInt =
        WinRTProjectionIntrinsic.getUInt32(this, WinRTCollectionSlots.VectorSize)

    internal fun listSize(): Int = size().toIntChecked("IVector.Size")

    open fun getView(vectorViewInterfaceId: Guid): WinRTVectorViewReference =
        createVectorViewReference(winRTReadOwnedInterfaceGetter(this, WinRTCollectionSlots.VectorGetView), vectorViewInterfaceId)

    open fun indexOf(value: ComObjectReference): Pair<Boolean, UInt> =
        invokeIndexOfMethodWithObjectArg(slot = WinRTCollectionSlots.VectorIndexOf, value = value)

    open fun indexOf(value: RawAddress): Pair<Boolean, UInt> =
        invokeIndexOfAbiArg(slot = WinRTCollectionSlots.VectorIndexOf, value = value)

    open fun setAt(index: UInt, value: ComObjectReference) {
        value.comPtr.withCallPointer { pointer -> setAt(index, pointer.asRawAddress()) }
    }

    open fun setAt(index: UInt, valuePointer: RawAddress) {
        val hr = invokeSlot(10, index, valuePointer)
        WinRTPlatformApi.checkSucceededRaw(hr)
    }

    open fun insertAt(index: UInt, value: ComObjectReference) {
        value.comPtr.withCallPointer { pointer -> insertAt(index, pointer.asRawAddress()) }
    }

    open fun insertAt(index: UInt, valuePointer: RawAddress) {
        val hr = invokeSlot(11, index, valuePointer)
        WinRTPlatformApi.checkSucceededRaw(hr)
    }

    open fun removeAt(index: UInt) {
        val hr = invokeSlot(WinRTCollectionSlots.VectorRemoveAt, index)
        WinRTPlatformApi.checkSucceededRaw(hr)
    }

    open fun append(value: ComObjectReference) {
        value.comPtr.withCallPointer { pointer -> append(pointer.asRawAddress()) }
    }

    open fun append(valuePointer: RawAddress) {
        val hr = invokeSlot(WinRTCollectionSlots.VectorAppend, valuePointer)
        WinRTPlatformApi.checkSucceededRaw(hr)
    }

    open fun removeAtEnd() {
        val hr = invokeSlot(WinRTCollectionSlots.VectorRemoveAtEnd)
        WinRTPlatformApi.checkSucceededRaw(hr)
    }

    open fun clear() {
        val hr = invokeSlot(WinRTCollectionSlots.VectorClear)
        WinRTPlatformApi.checkSucceededRaw(hr)
    }

    open fun getMany(startIndex: UInt, capacity: Int): List<IUnknownReference?> {
        require(capacity >= 0) { "capacity must be non-negative." }
        return invokeGetMany(slot = 16, startIndex = startIndex, capacity = capacity)
    }

    open fun replaceAll(items: List<ComObjectReference>) {
        invokeReplaceAll(slot = 17, items = items)
    }

    protected open fun createUnknownReference(
        pointer: RawAddress,
        interfaceId: Guid,
    ): IUnknownReference = IUnknownReference(pointer.asRawComPtr(), interfaceId)

    protected open fun createVectorViewReference(
        pointer: RawAddress,
        interfaceId: Guid,
    ): WinRTVectorViewReference = WinRTVectorViewReference(pointer, interfaceId)

    protected open fun invokeIndexOfMethodWithObjectArg(
        slot: Int,
        value: ComObjectReference,
    ): Pair<Boolean, UInt> = invokeIndexOfObjectArg(slot, value)

    protected open fun invokeGetMany(
        slot: Int,
        startIndex: UInt,
        capacity: Int,
    ): List<IUnknownReference?> = readObjectBatch(slot, startIndex, capacity, indexed = true)

    protected open fun invokeReplaceAll(slot: Int, items: List<ComObjectReference>) {
        invokeReplaceAllObjectArray(slot, items)
    }
}

// IIterable is needed only for First. Keep the map's current context and tracker alive
// across QI and First, and transfer only the returned IIterator into an escaping owner.
private fun ComObjectReference.firstMapIterator(iterableId: Guid, iteratorId: Guid): WinRTIteratorReference {
    val pointer = readQueriedOwnedInterfaceGetter(iterableId, WinRTCollectionSlots.IterableFirst, "IIterable.First") {
        throw WinRTUnsupportedOperationException(
            "QueryInterface failed for $iterableId with " + KnownHResults.E_NOINTERFACE,
            KnownHResults.E_NOINTERFACE,
        )
    }
    return createReferenceForOwnedInterfaceResult(pointer, iteratorId, createReference = ::WinRTIteratorReference)
}

open class WinRTMapViewReference : WinRTCollectionReferenceBase {
    internal constructor(pointer: RawComPtr, shape: ClosedProjectionShape) : super(pointer, shape)
    internal constructor(owner: ComPtr) : super(owner)

    internal class Projected : WinRTMapViewReference {
        constructor(owner: ComPtr) : super(owner)
        constructor(pointer: RawComPtr, shape: ClosedProjectionShape) : super(pointer, shape)

        override fun firstIterator(iterableId: Guid, iteratorId: Guid): WinRTIteratorReference =
            firstMapIterator(iterableId, iteratorId)
    }

    internal open fun firstIterator(iterableId: Guid, iteratorId: Guid): WinRTIteratorReference =
        asIterable(iterableId).use { it.first(iteratorId) }

    constructor(
        pointer: RawAddress,
        interfaceId: Guid,
        preventReleaseOnDispose: Boolean = false,
    ) : super(pointer, interfaceId, preventReleaseOnDispose)

    open fun lookup(key: ComObjectReference): IUnknownReference =
        lookupOrNull(key)
            ?: throw WinRTIllegalStateException(
                "IMapView.Lookup returned a null COM reference.",
                KnownHResults.E_BOUNDS,
            )

    open fun lookupOrNull(key: ComObjectReference): IUnknownReference? =
        key.withLookupKey(::lookupOrNull)

    open fun lookupOrNull(key: RawAddress): IUnknownReference? =
        readLookupInterface(key).wrapCollectionReference(IID.IUnknown, ::createUnknownReference)

    open fun lookupAbiOrNull(key: RawAddress): RawAddress? =
        invokeLookupAbiMethodWithObjectArg(WinRTCollectionSlots.MapViewLookup, key)

    internal open fun <T> lookupProjectedOrNull(
        key: String,
        adapter: WinRTReferenceValueAdapter<T>,
    ): T? =
        invokeLookupProjectedMethodWithHStringArg(
            WinRTCollectionSlots.MapViewLookup,
            key,
            adapter,
        )

    internal open fun <T> lookupProjectedOrNull(
        key: RawAddress,
        resultOut: RawAddress,
        adapter: WinRTReferenceValueAdapter<T>,
    ): T? =
        invokeLookupProjectedMethodWithObjectArg(
            WinRTCollectionSlots.MapViewLookup,
            key,
            resultOut,
            adapter,
        )

    open fun size(): UInt =
        WinRTProjectionIntrinsic.getUInt32(this, WinRTCollectionSlots.MapViewSize)

    open fun hasKey(key: ComObjectReference): Boolean =
        key.comPtr.withCallPointer { pointer -> hasKey(pointer.asRawAddress()) }

    open fun hasKey(key: RawAddress): Boolean =
        RawAbiResultSupport.booleanResult { resultOut ->
            invokeSlot(WinRTCollectionSlots.MapViewHasKey, key, resultOut)
        }

    open fun split(mapViewInterfaceId: Guid): Pair<WinRTMapViewReference?, WinRTMapViewReference?> =
        invokeSplit(WinRTCollectionSlots.MapViewSplit, mapViewInterfaceId)

    open fun asIterable(iterableInterfaceId: Guid): WinRTIterableReference =
        createIterableReference(queryOwnedInterfaceAbi(iterableInterfaceId), iterableInterfaceId)

    protected open fun createUnknownReference(
        pointer: RawAddress,
        interfaceId: Guid,
    ): IUnknownReference = IUnknownReference(pointer.asRawComPtr(), interfaceId)

    protected open fun createMapViewReference(
        pointer: RawAddress,
        interfaceId: Guid,
    ): WinRTMapViewReference = WinRTMapViewReference(pointer, interfaceId)

    protected open fun createIterableReference(
        pointer: RawAddress,
        interfaceId: Guid,
    ): WinRTIterableReference =
        WinRTIterableReference(ComPtr.createForOwnedAbi(pointer.asRawComPtr(), interfaceId))

    protected open fun invokeSplit(
        slot: Int,
        mapViewInterfaceId: Guid,
    ): Pair<WinRTMapViewReference?, WinRTMapViewReference?> {
        val (firstPointer, secondPointer) = invokeMapViewSplitPointers(slot)
        var first: WinRTMapViewReference? = null
        var second: WinRTMapViewReference? = null
        try {
            if (!PlatformAbi.isNull(firstPointer)) first = createMapViewReference(firstPointer, mapViewInterfaceId)
            if (!PlatformAbi.isNull(secondPointer)) second = createMapViewReference(secondPointer, mapViewInterfaceId)
            return first to second
        } catch (failure: Throwable) {
            failure.releaseInterfaceResult(secondPointer, second)
            failure.releaseInterfaceResult(firstPointer, first)
            throw failure
        }
    }
}

open class WinRTMapReference : WinRTCollectionReferenceBase {
    internal constructor(pointer: RawComPtr, shape: ClosedProjectionShape) : super(pointer, shape)
    internal constructor(owner: ComPtr) : super(owner)

    internal class Projected : WinRTMapReference {
        constructor(owner: ComPtr) : super(owner)
        constructor(pointer: RawComPtr, shape: ClosedProjectionShape) : super(pointer, shape)

        override fun firstIterator(iterableId: Guid, iteratorId: Guid): WinRTIteratorReference =
            firstMapIterator(iterableId, iteratorId)
    }

    internal open fun firstIterator(iterableId: Guid, iteratorId: Guid): WinRTIteratorReference =
        asIterable(iterableId).use { it.first(iteratorId) }

    constructor(
        pointer: RawAddress,
        interfaceId: Guid,
        preventReleaseOnDispose: Boolean = false,
    ) : super(pointer, interfaceId, preventReleaseOnDispose)

    open fun asIterable(iterableInterfaceId: Guid): WinRTIterableReference {
        val owned = queryOwnedInterfaceAbi(iterableInterfaceId)
        return WinRTIterableReference(ComPtr.createForOwnedAbi(owned.asRawComPtr(), iterableInterfaceId))
    }

    open fun lookup(key: ComObjectReference): IUnknownReference =
        lookupOrNull(key)
            ?: throw WinRTIllegalStateException(
                "IMap.Lookup returned a null COM reference.",
                KnownHResults.E_BOUNDS,
            )

    open fun lookupOrNull(key: ComObjectReference): IUnknownReference? =
        key.withLookupKey(::lookupOrNull)

    open fun lookupOrNull(key: RawAddress): IUnknownReference? =
        readLookupInterface(key).wrapCollectionReference(IID.IUnknown, ::createUnknownReference)

    open fun lookupAbiOrNull(key: RawAddress): RawAddress? =
        invokeLookupAbiMethodWithObjectArg(WinRTCollectionSlots.MapLookup, key)

    internal open fun <T> lookupProjectedOrNull(
        key: String,
        adapter: WinRTReferenceValueAdapter<T>,
    ): T? =
        invokeLookupProjectedMethodWithHStringArg(
            WinRTCollectionSlots.MapLookup,
            key,
            adapter,
        )

    internal open fun <T> lookupProjectedOrNull(
        key: RawAddress,
        resultOut: RawAddress,
        adapter: WinRTReferenceValueAdapter<T>,
    ): T? =
        invokeLookupProjectedMethodWithObjectArg(
            WinRTCollectionSlots.MapLookup,
            key,
            resultOut,
            adapter,
        )

    open fun size(): UInt =
        WinRTProjectionIntrinsic.getUInt32(this, WinRTCollectionSlots.MapSize)

    open fun hasKey(key: ComObjectReference): Boolean =
        key.comPtr.withCallPointer { pointer -> hasKey(pointer.asRawAddress()) }

    open fun hasKey(key: RawAddress): Boolean =
        RawAbiResultSupport.booleanResult { resultOut ->
            invokeSlot(WinRTCollectionSlots.MapHasKey, key, resultOut)
        }

    open fun getView(mapViewInterfaceId: Guid): WinRTMapViewReference =
        createMapViewReference(winRTReadOwnedInterfaceGetter(this, WinRTCollectionSlots.MapGetView), mapViewInterfaceId)

    open fun insert(key: ComObjectReference, value: ComObjectReference): Boolean =
        key.comPtr.withCallPointer { keyPointer ->
            value.comPtr.withCallPointer { valuePointer -> insert(keyPointer.asRawAddress(), valuePointer.asRawAddress()) }
        }

    open fun insert(key: RawAddress, value: RawAddress): Boolean =
        RawAbiResultSupport.booleanResult { resultOut ->
            invokeSlot(WinRTCollectionSlots.MapInsert, key, value, resultOut)
        }

    open fun remove(key: ComObjectReference) {
        key.comPtr.withCallPointer { pointer -> remove(pointer.asRawAddress()) }
    }

    open fun remove(key: RawAddress) {
        val hr = invokeSlot(WinRTCollectionSlots.MapRemove, key)
        WinRTPlatformApi.checkSucceededRaw(hr)
    }

    open fun clear() {
        val hr = invokeSlot(WinRTCollectionSlots.MapClear)
        WinRTPlatformApi.checkSucceededRaw(hr)
    }

    protected open fun createUnknownReference(
        pointer: RawAddress,
        interfaceId: Guid,
    ): IUnknownReference = IUnknownReference(pointer.asRawComPtr(), interfaceId)

    protected open fun createMapViewReference(
        pointer: RawAddress,
        interfaceId: Guid,
    ): WinRTMapViewReference = WinRTMapViewReference(pointer, interfaceId)
}
