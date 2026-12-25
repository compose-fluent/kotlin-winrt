package io.github.composefluent.winrt.runtime

/** A loop-local proof for the immediately preceding successful result. Never owns that result. */
@PublishedApi
internal class WinRTMapResultWitness @PublishedApi internal constructor() {
    internal var entry: RcwIdentityReference? = null
    internal var inUse: Boolean = false
}

/** The compiler supplies the previous result only while the original caller independently holds it. */
@PublishedApi
@Suppress("UNCHECKED_CAST")
internal fun <K, V> readWinRTMapWithPrevious(
    map: Map<K, V>, key: K, previous: V?, witness: WinRTMapResultWitness,
): V? {
    if (witness.inUse) return map[key]
    val priorEntry = witness.entry
    witness.entry = null
    witness.inUse = true
    try {
        if (key !is String) return map[key]
        val values = when (map) {
            is WinRTDictionaryProjection.FromAbiHelper<*, *> -> map.previousStringMapValues
            is WinRTReadOnlyDictionaryProjection.FromAbiHelper<*, *> -> map.previousStringMapValues
            else -> null
        } ?: return map[key]
        return readProjectedStringMap((map as IWinRTObject).nativeObject.comPtr, key, values) { pointer ->
            values.projectOwnedAbiWithPrevious(pointer, previous, priorEntry, witness)
        } as V?
    } finally {
        witness.inUse = false
    }
}

@PublishedApi
internal expect inline fun <T> readProjectedStringMap(
    owner: ComPtr, key: String, values: WinRTReferenceValueAdapter<*>, project: (RawAddress) -> T,
): T?
