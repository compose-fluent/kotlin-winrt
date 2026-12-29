package io.github.composefluent.winrt.runtime

/**
 * CsWinRT's IListMethods<T,TAbi>/IDictionaryMethods<K,KAbi,V,VAbi> use the element's
 * actual ABI. Reference elements keep their existing pointer fast path; value elements
 * share the registered value marshaler with IReference<T>, without boxing the element.
 */
internal val WinRTReferenceValueAdapter<*>.elementAbiKind: ComAbiValueKind
    get() = valueAbi?.abiKind ?: ComAbiValueKind.Pointer

internal val WinRTReferenceValueAdapter<*>.elementAbiLayout: NativeAbiLayout
    get() = valueAbi?.abiLayout ?: NativeAbiLayout.ADDRESS

internal fun WinRTReferenceValueAdapter<*>.elementAt(data: RawAddress, index: Int): RawAddress =
    PlatformAbi.slice(data, index.toLong() * elementAbiLayout.byteSize, elementAbiLayout.byteSize)

@Suppress("UNCHECKED_CAST")
internal fun <T> WinRTReferenceValueAdapter<T>.readElement(source: RawAddress): T =
    valueAbi.let { value -> if (value != null) value.readValue(source) as T else projectAbi(PlatformAbi.readPointer(source)) }

internal fun WinRTReferenceValueAdapter<*>.disposeElement(source: RawAddress) {
    val value = valueAbi
    if (value != null) value.disposeValue(source) else disposeAbi(PlatformAbi.readPointer(source))
}

// The scalar writer owns the failing element. Only the completed prefix was published.
internal fun WinRTReferenceValueAdapter<*>.rollbackElements(data: RawAddress, written: Int, failure: Throwable): Nothing {
    repeat(written) { index ->
        failure.attemptRelease {
            val slot = elementAt(data, index)
            val value = valueAbi
            if (value != null) {
                failure.attemptRelease { value.disposeValue(slot) }
                PlatformAbi.zeroBytes(slot, value.abiLayout.byteSize)
            } else {
                val abi = PlatformAbi.readPointer(slot)
                PlatformAbi.writePointer(slot, PlatformAbi.nullPointer)
                disposeAbi(abi)
            }
        }
    }
    throw failure
}

internal fun <T> WinRTReferenceValueAdapter<T>.writeElement(value: T, destination: RawAddress) {
    val nativeValue = valueAbi
    if (nativeValue != null) {
        PlatformAbi.zeroBytes(destination, nativeValue.abiLayout.byteSize)
        try {
            nativeValue.writeValue(requireNotNull(value), destination)
        } catch (error: Throwable) {
            rollbackElements(destination, 1, error)
        }
        return
    }
    val abi = detachOutputAbi(value)
    try {
        PlatformAbi.writePointer(destination, abi)
    } catch (error: Throwable) {
        error.attemptRelease { disposeAbi(abi) }
        throw error
    }
}

internal inline fun <T, R> WinRTReferenceValueAdapter<T>.withElementWord(value: T, crossinline action: (Long) -> R): R {
    val nativeValue = valueAbi ?: return withInputAbi(value) { action(it.value) }
    nativeValue.argumentWordWriter?.let { return action(it.encode(requireNotNull(value))) }
    return PlatformAbi.confinedScope().use { scope ->
        val storage = PlatformAbi.allocateBytes(scope, nativeValue.abiLayout.byteSize,
            maxOf(16L, nativeValue.abiLayout.byteAlignment))
        PlatformAbi.zeroBytes(storage, nativeValue.abiLayout.byteSize)
        try {
            nativeValue.writeValue(requireNotNull(value), storage)
            action(nativeValue.abiKind.readArgumentWord(storage))
        } finally {
            nativeValue.disposeValue(storage)
        }
    }
}

private inline fun <T> WinRTReferenceValueAdapter<T>.readStoredElementResult(invoke: (RawAddress) -> Int): T =
    PlatformAbi.confinedScope().use { scope ->
        val layout = elementAbiLayout
        val result = PlatformAbi.allocateBytes(scope, layout.byteSize, layout.byteAlignment)
        PlatformAbi.zeroBytes(result, layout.byteSize)
        try {
            WinRTPlatformApi.checkSucceededRaw(invoke(result))
            readElement(result)
        } finally {
            disposeElement(result)
        }
    }

@Suppress("UNCHECKED_CAST")
private inline fun <T> WinRTReferenceValueAdapter<T>.readValueResult(
    readBits: () -> Long,
    writeTo: (RawAddress) -> Int,
): T {
    val reader = valueAbi?.queriedScalarReader ?: return readStoredElementResult(writeTo)
    return reader.fromBits(readBits()) as T
}

private inline fun <T> WinRTReferenceValueAdapter<T>.readElementResult(invoke: (RawAddress) -> Int): T =
    readValueResult({
        acquireNativeScalarScratchFrame().use { frame ->
            WinRTPlatformApi.checkSucceededRaw(invoke(frame.pointer))
            frame.readInt64()
        }
    }, invoke)

@Suppress("UNCHECKED_CAST")
internal fun <T> WinRTReferenceValueAdapter<T>.readElementArgument(argument: Any?): T {
    val value = valueAbi ?: return projectAbi(argument as RawAddress)
    value.queriedScalarReader?.let { return it.fromArgument(argument) as T }
    if (value.abiKind is ComAbiValueKind.Struct) return value.readValue(argument as RawAddress) as T
    return PlatformAbi.confinedScope().use { scope ->
        val storage = PlatformAbi.allocateBytes(scope, value.abiLayout.byteSize, value.abiLayout.byteAlignment)
        value.abiKind.writeArgument(argument, storage)
        value.readValue(storage) as T
    }
}

@Suppress("UNCHECKED_CAST")
internal fun <T> WinRTReferenceValueAdapter<T>.readElementWord(word: Long): T {
    val value = valueAbi ?: return projectAbi(RawAddress(word))
    value.queriedScalarReader?.let { return it.fromBits(word) as T }
    if (value.abiKind is ComAbiValueKind.Struct) return value.readValue(RawAddress(word)) as T
    // A non-struct ABI carrier occupies at most one word, including a borrowed HSTRING.
    return acquireNativeScalarScratchFrame(clear = false).use { frame ->
        PlatformAbi.writeInt64(frame.pointer, word)
        value.readValue(frame.pointer) as T
    }
}

// These conversions concern ABI carriers only; semantic type classification remains in
// the shared value adapters. Struct words carry the address of their by-value storage.
private fun ComAbiValueKind.readArgumentWord(source: RawAddress): Long = when (this) {
    ComAbiValueKind.Pointer -> PlatformAbi.readPointer(source).value
    ComAbiValueKind.Int8 -> PlatformAbi.readInt8(source).toLong()
    ComAbiValueKind.Int16 -> PlatformAbi.readInt16(source).toLong()
    ComAbiValueKind.Int32, ComAbiValueKind.Float -> PlatformAbi.readInt32(source).toLong()
    ComAbiValueKind.Int64, ComAbiValueKind.Double -> PlatformAbi.readInt64(source)
    is ComAbiValueKind.Struct -> source.value
}

private fun ComAbiValueKind.writeArgument(value: Any?, destination: RawAddress) = when (this) {
    ComAbiValueKind.Pointer -> PlatformAbi.writePointer(destination, value as RawAddress)
    ComAbiValueKind.Int8 -> PlatformAbi.writeInt8(destination, value as Byte)
    ComAbiValueKind.Int16 -> PlatformAbi.writeInt16(destination, value as Short)
    ComAbiValueKind.Int32 -> PlatformAbi.writeInt32(destination, value as Int)
    ComAbiValueKind.Int64 -> PlatformAbi.writeInt64(destination, value as Long)
    ComAbiValueKind.Float -> PlatformAbi.writeFloat(destination, value as Float)
    ComAbiValueKind.Double -> PlatformAbi.writeDouble(destination, value as Double)
    is ComAbiValueKind.Struct -> error("Struct arguments already carry their ABI storage")
}

internal class CollectionArgumentCalls(private val kind: ComAbiValueKind) {
    val unary = prepareComMethodCall(ComMethodSignature.of(kind))
    val indexed = prepareComMethodCall(ComMethodSignature.of(ComAbiValueKind.Int32, kind))
    val withResult = prepareComMethodCall(ComMethodSignature.of(kind, ComAbiValueKind.Pointer))
    val indexOf = prepareComMethodCall(ComMethodSignature.of(kind, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer))
    private val inserts = MetadataResolutionCache<ComAbiValueKind, PreparedComMethodCall>()

    fun insert(value: ComAbiValueKind): PreparedComMethodCall = inserts.getOrResolveCurrent(value) {
        prepareComMethodCall(ComMethodSignature.of(kind, value, ComAbiValueKind.Pointer))
    }
}

private val pointerArgumentCalls = CollectionArgumentCalls(ComAbiValueKind.Pointer)
private val WinRTReferenceValueAdapter<*>.collectionArgumentKind: ComAbiValueKind
    get() = valueAbi?.collectionArgumentKind ?: ComAbiValueKind.Pointer
private val WinRTReferenceValueAdapter<*>.argumentCalls: CollectionArgumentCalls
    get() = valueAbi?.collectionCalls ?: pointerArgumentCalls

private fun WinRTCollectionReferenceBase.invokeElements(slot: Int, call: PreparedComMethodCall, vararg words: Long): Int =
    comPtr.withCallPointer { pointer -> call.invoke(pointer, slot, words) }

// Only helpers built directly from a COM owner can bypass the overridable
// nullable accessors. Keep the zero address in its raw carrier until projection.
internal fun <T> WinRTCollectionReferenceBase.projectedListGet(index: Int, adapter: WinRTReferenceValueAdapter<T>): T =
    readListElement(index.toListIndex(), adapter) { position ->
        readLeasedAddress(beginCallWithState(), adapter::failElementRead) { active ->
            withVtablePointerResult(active, WinRTCollectionSlots.VectorGetAt, position) { hr, pointer ->
                if (hr < 0) adapter.failElementRead(pointer, hr)
                pointer
            }
        }
    }

private fun WinRTReferenceValueAdapter<*>.failElementRead(pointer: RawAddress, hr: Int): Nothing =
    try {
        throwHResultFailure(HResult(hr), "WinRT call")
    } catch (failure: Throwable) {
        failElementRead(pointer, failure)
    }

@PublishedApi
internal fun WinRTReferenceValueAdapter<*>.rejectLookupValue(pointer: RawAddress, hr: Int) {
    if (hr != KnownHResults.E_BOUNDS.value) failElementRead(pointer, hr)
    if (!PlatformAbi.isNull(pointer)) disposeAbi(pointer)
}

@PublishedApi
internal fun WinRTReferenceValueAdapter<*>.failElementRead(pointer: RawAddress, failure: Throwable): Nothing {
    if (PlatformAbi.isNull(pointer)) throw failure
    ComWrappersSupport.rethrowAfterProjectionCleanup(failure) { disposeAbi(pointer) }
}

internal fun ComObjectReference.projectedStringGet(index: Int): String {
    val position = index.toListIndex()
    return withLeasedPointer { active -> projectedStringGetAt(active, WinRTCollectionSlots.VectorGetAt, position) }
}

internal expect fun projectedStringGetAt(instance: RawComPtr, slot: Int, index: UInt): String

internal expect fun ComPtr.projectedStringIndexOf(value: String, slot: Int, operation: String): Int

internal fun ComObjectReference.projectedVectorSize(): Int =
    withLeasedPointer { readScalarGetterBits(it.asRawAddress(), WinRTCollectionSlots.VectorSize) }
        .toUInt().toIntChecked("IVector.Size")

private fun Int.toListIndex(): UInt {
    require(this >= 0) { "index must be non-negative." }
    return toUInt()
}

internal fun <T> WinRTVectorReference.listGet(index: Int, adapter: WinRTReferenceValueAdapter<T>): T =
    getElement(index.toListIndex(), adapter)

internal fun <T> WinRTVectorViewReference.listGet(index: Int, adapter: WinRTReferenceValueAdapter<T>): T =
    getElement(index.toListIndex(), adapter)

internal fun <T> WinRTVectorReference.getElement(index: UInt, adapter: WinRTReferenceValueAdapter<T>): T =
    readListElement(index, adapter) { getAtAbiOrNull(it) ?: RawAddress.Null }

internal fun <T> WinRTVectorViewReference.getElement(index: UInt, adapter: WinRTReferenceValueAdapter<T>): T =
    readListElement(index, adapter) { getAtAbiOrNull(it) ?: RawAddress.Null }

private inline fun <T> WinRTCollectionReferenceBase.readListElement(
    index: UInt, adapter: WinRTReferenceValueAdapter<T>, readPointer: (UInt) -> RawAddress,
): T = if (adapter.valueAbi == null) adapter.projectOwnedAbi(readPointer(index)) else getValueAt(index, adapter)

private fun <T> WinRTCollectionReferenceBase.getValueAt(index: UInt, adapter: WinRTReferenceValueAdapter<T>): T =
    adapter.readValueResult({
        comPtr.withCallPointer { readIndexedScalarBits(it, WinRTCollectionSlots.VectorGetAt, index) }
    }) { result ->
        comPtr.withCallPointer { pointer ->
            winRTDirectInvokeHResultUInt32Address(pointer, WinRTCollectionSlots.VectorGetAt, index, result)
        }
    }

internal fun <T> WinRTIteratorReference.currentElement(adapter: WinRTReferenceValueAdapter<T>): T =
    if (adapter.valueAbi == null) adapter.projectOwnedAbi(currentAbiOrNull() ?: RawAddress.Null)
    else adapter.readValueResult({
        comPtr.withCallPointer { readScalarGetterBits(it.asRawAddress(), WinRTCollectionSlots.IteratorCurrent) }
    }) { result ->
        comPtr.withCallPointer { pointer -> winRTDirectInvokeHResultAddress(pointer, WinRTCollectionSlots.IteratorCurrent, result) }
    }

internal fun <T> readPairElement(
    pair: RawComPtr,
    slot: Int,
    adapter: WinRTReferenceValueAdapter<T>,
): T {
    if (adapter.valueAbi != null) {
        return adapter.readValueResult({ readScalarGetterBits(pair.asRawAddress(), slot) }) { result ->
            winRTDirectInvokeHResultAddress(pair, slot, result)
        }
    }
    return withVtablePointerResult(pair, slot) { hr, result ->
        WinRTPlatformApi.checkSucceededRaw(hr)
        adapter.projectOwnedAbi(result)
    }
}

internal fun <T> WinRTCollectionReferenceBase.indexOfElement(
    slot: Int, value: T, adapter: WinRTReferenceValueAdapter<T>, operation: String,
): Int =
    adapter.withElementWord(value) { word ->
        RawObjectAbiSupport.indexOfResult({ indexOut, foundOut ->
            invokeElements(slot, adapter.argumentCalls.indexOf, word, indexOut.value, foundOut.value)
        }) { found, index -> if (found) index.toIntChecked(operation) else -1 }
    }

internal fun <T> WinRTVectorReference.setElement(index: UInt, value: T, adapter: WinRTReferenceValueAdapter<T>, insert: Boolean = false) {
    if (adapter.valueAbi == null) {
        adapter.withInputAbi(value) { if (insert) insertAt(index, it) else setAt(index, it) }
        return
    }
    adapter.withElementWord(value) { word ->
        WinRTPlatformApi.checkSucceededRaw(invokeElements(if (insert) 11 else 10,
            adapter.argumentCalls.indexed, index.toLong(), word))
    }
}

internal fun <T> WinRTVectorReference.appendElement(value: T, adapter: WinRTReferenceValueAdapter<T>) {
    if (adapter.valueAbi == null) { adapter.withInputAbi(value, ::append); return }
    adapter.withElementWord(value) { word ->
        WinRTPlatformApi.checkSucceededRaw(invokeElements(WinRTCollectionSlots.VectorAppend, adapter.argumentCalls.unary, word))
    }
}

internal fun <K> WinRTCollectionReferenceBase.hasElementKey(key: K, adapter: WinRTReferenceValueAdapter<K>): Boolean =
    adapter.withElementWord(key) { word -> hasElementWord(word, adapter.valueAbi?.collectionCalls) }

private fun WinRTCollectionReferenceBase.invokeKeyResult(
    slot: Int, word: Long, result: RawAddress, calls: CollectionArgumentCalls?,
): Int = if (calls == null) {
    comPtr.withCallPointer { pointer -> ComVtableInvoker.invokeArgs(pointer, slot, RawAddress(word), result) }
} else invokeElements(slot, calls.withResult, word, result.value)

private fun WinRTCollectionReferenceBase.hasElementWord(word: Long, calls: CollectionArgumentCalls?): Boolean =
    RawAbiResultSupport.booleanResult { result ->
        invokeKeyResult(WinRTCollectionSlots.MapHasKey, word, result, calls)
    }

internal fun <K, V> WinRTMapReference.insertElement(
    key: K, value: V, keyAdapter: WinRTReferenceValueAdapter<K>, valueAdapter: WinRTReferenceValueAdapter<V>,
) {
    // Keep both inputs alive through Insert, without nesting the key and value
    // encoder bodies for each combination of reference, scalar and struct.
    keyAdapter.withElementWord(key) { keyWord ->
        insertWithKey(keyWord, keyAdapter, value, valueAdapter)
    }
}

private fun <V> WinRTMapReference.insertWithKey(
    keyWord: Long, keyAdapter: WinRTReferenceValueAdapter<*>, value: V, valueAdapter: WinRTReferenceValueAdapter<V>,
) {
    valueAdapter.withElementWord(value) { valueWord ->
        if (keyAdapter.valueAbi == null && valueAdapter.valueAbi == null) insert(RawAddress(keyWord), RawAddress(valueWord))
        else insertWords(keyWord, valueWord, keyAdapter.argumentCalls.insert(valueAdapter.collectionArgumentKind))
    }
}

private fun WinRTMapReference.insertWords(key: Long, value: Long, call: PreparedComMethodCall) {
    RawAbiResultSupport.booleanResult { result ->
        invokeElements(WinRTCollectionSlots.MapInsert, call, key, value, result.value)
    }
}

// A successful Lookup may return null. Keep absence distinct until the operation
// finishes without a result wrapper, a second HasKey, or a second key marshaler.
private object MissingMapEntry

private fun <K, V> WinRTCollectionReferenceBase.findEntry(
    key: K, keys: WinRTReferenceValueAdapter<K>, values: WinRTReferenceValueAdapter<V>,
    keyMarshaller: ((K) -> WinRTObjectMarshaler)?, expected: Map.Entry<K, V>?, remove: Boolean, preflight: Boolean = true,
): Any? {
    if (keyMarshaller != null && keys.valueAbi == null && values.valueAbi == null) {
        return keyMarshaller(key).use { marshaled ->
            val keyAbi = marshaled.abi
            // Caller-supplied references may implement the slots in Kotlin.
            if (preflight) {
                val present = if (this is WinRTMapViewReference) hasKey(keyAbi) else (this as WinRTMapReference).hasKey(keyAbi)
                if (!present) return MissingMapEntry
            }
            val previous = lookupProjectedOrNull(keyAbi, values, MissingMapEntry)
            matchEntryWord(keyAbi.value, null, previous, expected, remove)
        }
    }
    return keys.withElementWord(key) { word ->
        val calls = keys.valueAbi?.collectionCalls
        val previous = lookupEntryWord(word, calls, values, preflight)
        matchEntryWord(word, calls, previous, expected, remove)
    }
}

private fun WinRTCollectionReferenceBase.lookupEntryWord(
    word: Long, calls: CollectionArgumentCalls?, values: WinRTReferenceValueAdapter<*>, preflight: Boolean,
): Any? {
    if (calls == null && !values.usesValueAbi) {
        return acquireNativeScalarScratchFrame(clear = true).use { frame ->
            comPtr.tryGetProjectedMapValue(RawAddress(word), frame.pointer, values, MissingMapEntry, preflight)
        }
    }
    val checkFirst = preflight || comPtr.preferHasKey
    if (checkFirst && !hasElementWord(word, calls)) return MissingMapEntry
    return values.readElementResult { result ->
        val hr = invokeKeyResult(WinRTCollectionSlots.MapLookup, word, result, calls)
        if (hr == KnownHResults.E_BOUNDS.value) return MissingMapEntry
        if (!checkFirst && (hr == KnownHResults.E_FAIL.value || hr == 0x80070002.toInt())) {
            val present = try { hasElementWord(word, calls) } catch (_: WinRTRuntimeException) { true }
            if (!present) {
                comPtr.preferHasKey = true
                return MissingMapEntry
            }
        }
        hr
    }
}

private fun WinRTCollectionReferenceBase.matchEntryWord(
    word: Long, calls: CollectionArgumentCalls?, previous: Any?,
    expected: Map.Entry<*, *>?, remove: Boolean,
): Any? {
    if (previous === MissingMapEntry || expected != null && previous != expected.value) return MissingMapEntry
    if (remove) {
        // IMap has no compare-and-remove operation. A concurrent deletion can
        // still win after a successful Lookup. Only Remove's E_BOUNDS is a miss.
        if (calls == null) {
            try {
                (this as WinRTMapReference).remove(RawAddress(word))
            } catch (error: WinRTRuntimeException) {
                if (error.hResult != KnownHResults.E_BOUNDS) throw error
                return MissingMapEntry
            }
        } else {
            val hr = invokeElements(WinRTCollectionSlots.MapRemove, calls.unary, word)
            if (hr == KnownHResults.E_BOUNDS.value) return MissingMapEntry
            WinRTPlatformApi.checkSucceededRaw(hr)
        }
    }
    return previous
}

internal fun <K, V> WinRTCollectionReferenceBase.matchesEntry(
    entry: Map.Entry<K, V>, keys: WinRTReferenceValueAdapter<K>, values: WinRTReferenceValueAdapter<V>,
    remove: Boolean = false, keyMarshaller: ((K) -> WinRTObjectMarshaler)? = null,
): Boolean = findEntry(entry.key, keys, values, keyMarshaller, entry, remove) !== MissingMapEntry

@Suppress("UNCHECKED_CAST")
internal fun <K, V> WinRTCollectionReferenceBase.lookupElement(
    key: K, keys: WinRTReferenceValueAdapter<K>, values: WinRTReferenceValueAdapter<V>,
    keyMarshaller: ((K) -> WinRTObjectMarshaler)? = null, remove: Boolean = false, preflight: Boolean = remove,
): V? {
    val previous = findEntry(key, keys, values, keyMarshaller, expected = null, remove, preflight)
    return if (previous === MissingMapEntry) null else previous as V?
}

/** CsWinRT Marshaler<T> uses contiguous TAbi arrays for enums and structs too. */
@Suppress("UNCHECKED_CAST")
internal fun <T> valueElementMarshaler(adapter: WinRTReferenceValueAdapter<T>): Marshaler<T> {
    val abi = requireNotNull(adapter.valueAbi)
    return Marshaler(WinRTAbiCategory.VALUE, object : MarshalerCodec<T>() {
        override fun createInput(value: T?): Any? = createInputArray(arrayOf<Any?>(value) as Array<T?>)
        override fun getAbi(value: Any?): Any? = (value as? WinRTAbiArray)?.data ?: value
        override fun fromAbi(value: Any?): T? = when (value) {
            null -> null
            is RawAddress -> adapter.readElement(value)
            else -> adapter.readElementArgument(value)
        }

        override fun fromManaged(value: T?): Any = abi.createTransferredArray(arrayOf<Any?>(value))
        override fun copyAbi(value: Any?, destination: RawAddress) = copyManaged(fromAbi(value), destination)
        override fun copyManaged(value: T?, destination: RawAddress) {
            if (value == null) PlatformAbi.zeroBytes(destination, abi.abiLayout.byteSize)
            else adapter.writeElement(value, destination)
        }

        override fun disposeInput(value: Any?) {
            (value as? WinRTAbiArray)?.close()
        }

        override fun disposeAbi(value: Any?) {
            if (value is RawAddress) abi.disposeOwnedArray(1, value)
        }

        override fun createInputArray(values: Array<out T?>?): WinRTAbiArray? =
            values?.let { ownedArray(it.size, abi.createTransferredArray(it)) }

        override fun createFillArray(length: Int): WinRTAbiArray =
            ownedArray(length, abi.allocateZeroedArray(length))

        private fun ownedArray(length: Int, data: RawAddress): WinRTAbiArray =
            WinRTAbiArray(length, data, AutoCloseable { abi.disposeOwnedArray(length, data) })

        override fun fromAbiArray(length: Int, data: RawAddress): List<T?>? =
            abi.readOwnedList(length, data) as List<T?>?

        override fun copyManagedArray(values: Array<out T?>?, destination: RawAddress) {
            if (values == null) return
            var written = 0
            try {
                while (written < values.size) {
                    copyManaged(values[written], adapter.elementAt(destination, written))
                    written++
                }
            } catch (error: Throwable) {
                adapter.rollbackElements(destination, written, error)
            }
        }

        override fun disposeAbiArray(length: Int, data: RawAddress) = abi.disposeOwnedArray(length, data)
    })
}

internal fun FusedClosedCollectionOwner.vectorSize(): Int =
    withVectorPointer { readScalarGetterBits(it.asRawAddress(), WinRTCollectionSlots.VectorSize) }
        .toUInt().toIntChecked("IVector.Size")

@Suppress("UNCHECKED_CAST")
internal fun <T> FusedClosedCollectionOwner.vectorGet(index: Int, adapter: WinRTReferenceValueAdapter<T>): T {
    val position = index.toListIndex()
    val slot = WinRTCollectionSlots.VectorGetAt
    if (preferDirectVectorSlots && adapter === WinRTReferenceValueAdapters.string) {
        return withVectorPointer { projectedStringGetAt(it, slot, position) } as T
    }
    if (adapter.valueAbi != null) return adapter.readValueResult({
        withVectorPointer { readIndexedScalarBits(it, slot, position) }
    }) { result ->
        withVectorPointer { winRTDirectInvokeHResultUInt32Address(it, slot, position, result) }
    }
    var result = RawAddress.Null
    try {
        withVectorPointer { active ->
            withVtablePointerResult(active, slot, position) { hr, pointer ->
                result = pointer
                WinRTPlatformApi.checkSucceededRaw(hr)
            }
        }
    } catch (failure: Throwable) {
        adapter.failElementRead(result, failure)
    }
    return adapter.projectOwnedAbi(result)
}

internal fun <T> FusedClosedCollectionOwner.vectorIndexOf(
    value: T, adapter: WinRTReferenceValueAdapter<T>, slot: Int,
): Int = adapter.withElementWord(value) { word ->
    RawObjectAbiSupport.indexOfResult({ indexOut, foundOut ->
        withVectorPointer { active ->
            adapter.argumentCalls.indexOf.invoke(active, slot, longArrayOf(word, indexOut.value, foundOut.value))
        }
    }) { found, index -> if (found) index.toIntChecked("IndexOf") else -1 }
}

internal fun <T> FusedClosedCollectionOwner.vectorWrite(
    slot: Int, value: T, adapter: WinRTReferenceValueAdapter<T>, index: UInt = 0u,
) {
    adapter.withElementWord(value) { word ->
        val hr = withVectorPointer { active ->
            if (slot == WinRTCollectionSlots.VectorAppend) adapter.argumentCalls.unary.invoke(active, slot, longArrayOf(word))
            else adapter.argumentCalls.indexed.invoke(active, slot, longArrayOf(index.toLong(), word))
        }
        WinRTPlatformApi.checkSucceededRaw(hr)
    }
}
