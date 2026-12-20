package io.github.composefluent.winrt.runtime

// An iterable cursor snapshots each entry when it advances. Its key/value CCW can
// outlive both the cursor and the source map.
@Suppress("UNCHECKED_CAST")
internal class MapHostLayouts<K, V>(
    private val keys: WinRTReferenceValueAdapter<K>,
    val values: WinRTReferenceValueAdapter<V>,
) {
    private val iterable = managedIterableInterfaceDefinition(winRTKeyValuePairAdapter(keys, values)) { target ->
        (target as Map<K, V>).entries.asSequence().map { ProjectionEntrySnapshot(it.key, it.value) }.iterator()
    }
    private val keyAndOut = ComMethodSignature.of(keys.elementAbiKind, ComAbiValueKind.Pointer)
    private val lookup = managedCollectionMethod(keyAndOut) { target, keyWord, result, _, _, _, _ ->
        val source = target as Map<K, V>
        val key = keys.readElementWord(keyWord)
        if (!source.containsKey(key)) return@managedCollectionMethod KnownHResults.E_BOUNDS.value
        values.writeElement(source.getValue(key), RawAddress(result))
        KnownHResults.S_OK.value
    }
    private val hasKey = managedCollectionMethod(keyAndOut) { target, keyWord, result, _, _, _, _ ->
        RawAddress(result).writeBoolean((target as Map<K, V>).containsKey(keys.readElementWord(keyWord)))
        KnownHResults.S_OK.value
    }

    private val mapId by lazy { WinRTCollectionInterfaceIds.map(keys.typeSignature, values.typeSignature) }
    private val viewId by lazy { WinRTCollectionInterfaceIds.mapView(keys.typeSignature, values.typeSignature) }

    @kotlin.concurrent.Volatile
    private var cachedMap: WinRTCcwDefinition? = null

    @kotlin.concurrent.Volatile
    private var cachedView: WinRTCcwDefinition? = null

    fun map(id: Guid? = null): WinRTCcwDefinition {
        val iid = id ?: mapId
        cachedMap?.let { if (it.defaultInterfaceId == iid) return it }
        val definition = WinRTInspectableInterfaceDefinition(
            iid,
            methods = listOf(
                lookup,
                mapSize,
                hasKey,
                managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, result, _, _, _, _, _ ->
                    RawAddress(result).writeReturnedPointer(view().detachCollection((target as Map<K, V>).toMap()))
                    KnownHResults.S_OK.value
                },
                managedCollectionMethod(
                    ComMethodSignature.of(keys.elementAbiKind, values.elementAbiKind, ComAbiValueKind.Pointer),
                ) { target, keyWord, valueWord, replaced, _, _, _ ->
                    val source = target as MutableMap<K, V>
                    val key = keys.readElementWord(keyWord)
                    val value = values.readElementWord(valueWord)
                    val present = source.containsKey(key)
                    source[key] = value
                    RawAddress(replaced).writeBoolean(present)
                    KnownHResults.S_OK.value
                },
                managedCollectionMethod(ComMethodSignature.of(keys.elementAbiKind)) { target, keyWord, _, _, _, _, _ ->
                    val source = target as MutableMap<K, V>
                    val key = keys.readElementWord(keyWord)
                    if (!source.containsKey(key)) return@managedCollectionMethod KnownHResults.E_BOUNDS.value
                    source.remove(key)
                    KnownHResults.S_OK.value
                },
                clearMap,
            ),
        )
        return WinRTCcwDefinition(listOf(iterable, definition), iid).also { cachedMap = it }
    }

    fun view(id: Guid? = null): WinRTCcwDefinition {
        val iid = id ?: viewId
        cachedView?.let { if (it.defaultInterfaceId == iid) return it }
        val split = managedCollectionMethod(ComMethodSignatures.HResult_Ptr_Ptr) { target, first, second, _, _, _, _ ->
            split(target as Map<K, V>, RawAddress(first), RawAddress(second))
            KnownHResults.S_OK.value
        }
        val definition = WinRTInspectableInterfaceDefinition(iid, methods = listOf(lookup, mapSize, hasKey, split))
        return WinRTCcwDefinition(listOf(iterable, definition), iid).also { cachedView = it }
    }

    private fun split(source: Map<K, V>, first: RawAddress, second: RawAddress) {
        first.writeReturnedPointer(RawAddress.Null)
        second.writeReturnedPointer(RawAddress.Null)
        val count = source.size
        val midpoint = count / 2
        if (midpoint == 0) return

        val left = LinkedHashMap<K, V>(midpoint)
        val right = LinkedHashMap<K, V>(count - midpoint)
        for ((key, value) in source) {
            if (left.size < midpoint) left[key] = value else right[key] = value
        }
        if (left.isEmpty() || right.isEmpty()) return

        val layout = view()
        val leftPointer = layout.detachCollection(left)
        val rightPointer = ComWrappersSupport.withProjectionFailureCleanup(leftPointer) {
            layout.detachCollection(right)
        }
        first.writeReturnedPointer(leftPointer)
        second.writeReturnedPointer(rightPointer)
    }
}

private val mapSize = managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, result, _, _, _, _, _ ->
    RawAddress(result).writeUInt32((target as Map<*, *>).size.toUInt())
    KnownHResults.S_OK.value
}
private val clearMap = managedCollectionMethod(ComMethodSignatures.HResult) { target, _, _, _, _, _, _ ->
    (target as MutableMap<*, *>).clear()
    KnownHResults.S_OK.value
}
