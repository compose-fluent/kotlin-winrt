package io.github.composefluent.winrt.runtime

internal fun WinRTCcwDefinition.marshalCollection(value: Any): WinRTProjectionMarshaler =
    WinRTProjectionMarshaler.hosted(createCollectionHost(value, this), defaultInterfaceId)

internal fun WinRTCcwDefinition.detachCollection(value: Any): RawAddress =
    createCollectionHost(value, this).detachReference(defaultInterfaceId)

// An adapter owns the closed layouts. Two adapters for the same IID can have different
// element conversions. Lists and cursors belong only to the host receiving each call.
internal class CollectionHostLayouts<T>(private val element: WinRTReferenceValueAdapter<T>) {
    private val iterable by lazy {
        managedIterableInterfaceDefinition(element) { (it as Iterable<*>).iterator() }
    }
    val iterableType by lazy { iterableTypeHandle(element, iterable.interfaceId) }
    val viewType by lazy { vectorViewTypeHandle(element) }
    val vectorDescriptor by lazy { WinRTListProjection.descriptor(element) }
    val iterableLayout by lazy { WinRTCcwDefinition(listOf(iterable), iterable.interfaceId) }
    val iteratorLayout by lazy {
        iteratorLayout(WinRTCollectionInterfaceIds.iterator(element.typeSignature), element)
    }
    private val slots by lazy { TypedVectorSlots(element) }
    val viewLayout by lazy {
        val view = slots.view(viewType.interfaceId)
        WinRTCcwDefinition(listOf(iterable, view), view.interfaceId)
    }
    val vectorLayout by lazy {
        val vector = slots.vector(vectorDescriptor.interfaceId)
        WinRTCcwDefinition(listOf(iterable, vector), vector.interfaceId)
    }
}

internal class ManagedCollectionIterator<T>(private val iterator: Iterator<T>) {
    var hasCurrent: Boolean = iterator.hasNext()
        private set
    private var currentValue: T? = if (hasCurrent) iterator.next() else null

    fun current(): T {
        check(hasCurrent) { "Iterator current value is not available." }
        @Suppress("UNCHECKED_CAST")
        return currentValue as T
    }

    fun moveNext(): Boolean {
        hasCurrent = iterator.hasNext()
        currentValue = if (hasCurrent) iterator.next() else null
        return hasCurrent
    }

    fun getMany(capacity: Int): List<T> {
        require(capacity >= 0) { "capacity must be non-negative." }
        if (capacity == 0 || !hasCurrent) {
            return emptyList()
        }
        val written = mutableListOf<T>()
        written.add(current())
        while (written.size < capacity && moveNext()) {
            written.add(current())
        }
        if (written.size >= capacity) {
            moveNext()
        }
        return written
    }
}

internal fun iteratorLayout(
    interfaceId: Guid,
    current: ManagedComRawWordCallback,
    getMany: ManagedComRawWordCallback,
): WinRTCcwDefinition {
    val definition = WinRTInspectableInterfaceDefinition(
        interfaceId,
        methods = listOf(
            managedCollectionMethod(ComMethodSignatures.HResult_Ptr, current),
            managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, result, _, _, _, _, _ ->
                RawAddress(result).writeBoolean((target as ManagedCollectionIterator<*>).hasCurrent)
                KnownHResults.S_OK.value
            },
            managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, result, _, _, _, _, _ ->
                RawAddress(result).writeBoolean((target as ManagedCollectionIterator<*>).moveNext())
                KnownHResults.S_OK.value
            },
            managedCollectionMethod(ComMethodSignatures.HResult_Int32_Ptr_Ptr, getMany),
        ),
    )
    return WinRTCcwDefinition(listOf(definition), interfaceId)
}

@Suppress("UNCHECKED_CAST")
internal fun <T> iteratorLayout(interfaceId: Guid, element: WinRTReferenceValueAdapter<T>): WinRTCcwDefinition =
    iteratorLayout(
        interfaceId,
        current = { target, result, _, _, _, _, _ ->
            val state = target as ManagedCollectionIterator<T>
            if (!state.hasCurrent) {
                KnownHResults.E_BOUNDS.value
            } else {
                element.writeElement(state.current(), RawAddress(result))
                KnownHResults.S_OK.value
            }
        },
        getMany = { target, capacity, items, count, _, _, _ ->
            val snapshot = (target as ManagedCollectionIterator<T>).getMany(capacity.toInt())
            RawAddress(items).writeManagedValues(snapshot, element)
            RawAddress(count).writeUInt32(snapshot.size.toUInt())
            KnownHResults.S_OK.value
        },
    )

private val vectorSize = managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, result, _, _, _, _, _ ->
    RawAddress(result).writeUInt32((target as List<*>).size.toUInt())
    KnownHResults.S_OK.value
}
private val removeAt = managedCollectionMethod(ComMethodSignatures.HResult_Int32) { target, index, _, _, _, _, _ ->
    val list = target as MutableList<*>
    val position = index.toInt()
    if (position !in list.indices) return@managedCollectionMethod KnownHResults.E_BOUNDS.value
    list.removeAt(position)
    KnownHResults.S_OK.value
}
private val removeLast = managedCollectionMethod(ComMethodSignatures.HResult) { target, _, _, _, _, _, _ ->
    val list = target as MutableList<*>
    if (list.isEmpty()) return@managedCollectionMethod KnownHResults.E_BOUNDS.value
    list.removeAt(list.lastIndex)
    KnownHResults.S_OK.value
}
private val clearVector = managedCollectionMethod(ComMethodSignatures.HResult) { target, _, _, _, _, _, _ ->
    (target as MutableList<*>).clear()
    KnownHResults.S_OK.value
}

// IBindableVector and IVector<T> have the same first ten methods. The typed ABI
// appends batch operations and chooses the input carriers from the element descriptor.
@Suppress("UNCHECKED_CAST")
internal abstract class CollectionVectorSlots<T>(private val kind: ComAbiValueKind) {
    protected abstract fun read(word: Long): T
    protected abstract fun write(destination: RawAddress, value: T)
    protected abstract fun createView(source: List<T>): RawAddress

    private val getAt = managedCollectionMethod(ComMethodSignatures.HResult_Int32_Ptr) { target, index, result, _, _, _, _ ->
        val list = target as List<T>
        val position = index.toInt()
        if (position !in list.indices) return@managedCollectionMethod KnownHResults.E_BOUNDS.value
        write(RawAddress(result), list[position])
        KnownHResults.S_OK.value
    }
    private val indexOf = managedCollectionMethod(
        ComMethodSignature.of(kind, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
    ) { target, raw, index, found, _, _, _ ->
        val value = read(raw)
        val position = (target as List<*>).indexOf(value)
        RawAddress(found).writeBoolean(position >= 0)
        RawAddress(index).writeUInt32(position.coerceAtLeast(0).toUInt())
        KnownHResults.S_OK.value
    }

    protected open val getMany: WinRTInspectableMethodDefinition? get() = null
    protected open fun replaceAll(): WinRTInspectableMethodDefinition? = null

    fun view(interfaceId: Guid) =
        WinRTInspectableInterfaceDefinition(interfaceId, methods = listOfNotNull(getAt, vectorSize, indexOf, getMany))

    fun vector(interfaceId: Guid): WinRTInspectableInterfaceDefinition {
        val indexedInput = ComMethodSignature.of(ComAbiValueKind.Int32, kind)
        return WinRTInspectableInterfaceDefinition(
            interfaceId,
            methods = listOfNotNull(
                getAt,
                vectorSize,
                managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, result, _, _, _, _, _ ->
                    RawAddress(result).writeReturnedPointer(createView(target as List<T>))
                    KnownHResults.S_OK.value
                },
                indexOf,
                managedCollectionMethod(indexedInput) { target, index, raw, _, _, _, _ ->
                    val list = target as MutableList<T>
                    val position = index.toInt()
                    if (position !in list.indices) return@managedCollectionMethod KnownHResults.E_BOUNDS.value
                    list[position] = read(raw)
                    KnownHResults.S_OK.value
                },
                managedCollectionMethod(indexedInput) { target, index, raw, _, _, _, _ ->
                    val list = target as MutableList<T>
                    val position = index.toInt()
                    if (position !in 0..list.size) return@managedCollectionMethod KnownHResults.E_BOUNDS.value
                    list.add(position, read(raw))
                    KnownHResults.S_OK.value
                },
                removeAt,
                managedCollectionMethod(ComMethodSignature.of(kind)) { target, raw, _, _, _, _, _ ->
                    (target as MutableList<T>).add(read(raw))
                    KnownHResults.S_OK.value
                },
                removeLast,
                clearVector,
                getMany,
                replaceAll(),
            ),
        )
    }
}

@Suppress("UNCHECKED_CAST")
private class TypedVectorSlots<T>(private val adapter: WinRTReferenceValueAdapter<T>) :
    CollectionVectorSlots<T>(adapter.elementAbiKind) {
    override fun read(word: Long): T = adapter.readElementWord(word)
    override fun write(destination: RawAddress, value: T) = adapter.writeElement(value, destination)
    override fun createView(source: List<T>): RawAddress =
        adapter.collectionHosts.viewLayout.detachCollection(source.toList())

    override val getMany = managedCollectionMethod(
        ComMethodSignatures.HResult_Int32_Int32_Ptr_Ptr,
    ) { target, startWord, capacityWord, itemsOut, countOut, _, _ ->
        val values = target as List<T>
        val start = startWord.toInt()
        val capacity = capacityWord.toInt()
        require(start >= 0) { "Requested element count $start is less than zero." }
        require(capacity >= 0) { "Requested element count $capacity is less than zero." }
        val count = minOf(capacity, (values.size - start).coerceAtLeast(0))
        if (count > 0) {
            // A marshaler can reenter the collection. Capture only this batch before writing any element.
            val snapshot = ArrayList<T>(count)
            if (values is RandomAccess) {
                for (index in start until start + count) snapshot.add(values[index])
            } else {
                val cursor = values.listIterator(start)
                while (snapshot.size < count) snapshot.add(cursor.next())
            }
            RawAddress(itemsOut).writeManagedValues(snapshot, adapter)
        }
        RawAddress(countOut).writeUInt32(count.toUInt())
        KnownHResults.S_OK.value
    }

    override fun replaceAll() = managedCollectionMethod(ComMethodSignatures.HResult_Int32_Ptr) { target, size, items, _, _, _, _ ->
        val managed = target as MutableList<T>
        managed.clear()
        repeat(size.toInt()) { index ->
            managed += adapter.readElement(adapter.elementAt(RawAddress(items), index))
        }
        KnownHResults.S_OK.value
    }
}

private fun <T> RawAddress.writeManagedValues(
    values: List<T>,
    adapter: WinRTReferenceValueAdapter<T>,
) {
    var writtenCount = 0
    try {
        while (writtenCount < values.size) {
            adapter.writeElement(values[writtenCount], adapter.elementAt(this, writtenCount))
            writtenCount++
        }
    } catch (error: Throwable) {
        adapter.rollbackElements(this, writtenCount, error)
    }
}
