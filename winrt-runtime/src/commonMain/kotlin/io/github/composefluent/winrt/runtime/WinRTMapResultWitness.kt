package io.github.composefluent.winrt.runtime

/** A loop-local proof for the immediately preceding successful result. Never owns that result. */
@PublishedApi
internal class WinRTMapResultWitness @PublishedApi internal constructor() {
    internal var entry: RcwIdentityReference? = null
    internal var inUse: Boolean = false
    internal var leased: Boolean = false
}

internal expect fun isBuiltInKClass(type: kotlin.reflect.KClass<*>): Boolean
internal expect fun threadMapResultWitness(): WinRTMapResultWitness

@PublishedApi
internal fun acquireWinRTMapResultWitness(): WinRTMapResultWitness {
    val slot = threadMapResultWitness()
    if (slot.leased) return WinRTMapResultWitness()
    slot.leased = true
    return slot
}

@PublishedApi
internal fun releaseWinRTMapResultWitness(witness: WinRTMapResultWitness) {
    witness.entry = null
    witness.inUse = false
    witness.leased = false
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
internal inline fun <T> readProjectedStringMap(
    owner: ComPtr, key: String, values: WinRTReferenceValueAdapter<*>, project: (RawAddress) -> T,
): T? = readStringMapWithFlags(owner, key, values, 0, 0L) { pointer, _ -> project(pointer) }

@PublishedApi
internal expect inline fun <T> readStringMapWithFlags(
    owner: ComPtr, key: String, values: WinRTReferenceValueAdapter<*>,
    flags: Int, expectedPointer: Long, project: (RawAddress, Boolean) -> T,
): T?

@PublishedApi
internal expect inline fun <T> readStringMapWithHandle(
    owner: ComPtr, key: String, values: WinRTReferenceValueAdapter<*>,
    keyHandle: RawAddress, flags: Int, expectedPointer: Long, project: (RawAddress, Boolean) -> T,
): T?

@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun <K, V> hasNonNullTypedWinRTMapValue(
    map: Map<K, V>, key: K, values: WinRTReferenceValueAdapter<*>?, owner: ComPtr?,
): Boolean = hasLiteralWinRTMapValue(map, key, values, owner, RawAddress.Null)

@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun <K, V> hasLiteralWinRTMapValue(
    map: Map<K, V>, key: K, values: WinRTReferenceValueAdapter<*>?, owner: ComPtr?,
    keyHandle: RawAddress,
): Boolean {
    if (values == null || owner == null || key !is String) return map[key] != null
    return readStringMapWithHandle(owner, key, values, keyHandle, MAP_CHECK_NON_NULL, 0L) { _, _ -> true } == true
}

@PublishedApi
internal fun WinRTMapResultWitness.previousKey(): Long = entry?.key ?: 0L

// Bind only final fields of our own projections. A string reference lookup
// already captures these references at construction. No ABI calls, pointer
// resolution, ownership changes or value projection take place here.
@PublishedApi
internal fun selectWinRTMapValues(map: Any?): WinRTReferenceValueAdapter<*>? = when (map) {
    is WinRTDictionaryProjection.FromAbiHelper<*, *> -> map.previousStringMapValues
    is WinRTReadOnlyDictionaryProjection.FromAbiHelper<*, *> -> map.previousStringMapValues
    else -> null
}

@PublishedApi
internal fun selectWinRTMapOwner(map: Any?, values: WinRTReferenceValueAdapter<*>?): ComPtr? =
    if (values == null) null else (map as IWinRTObject).nativeObject.comPtr

// Select the same generated class as projectOwnedAbi. Never retain a result
// or consume the ABI pointer twice if the primary cache misses.
@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun <K, V> readTypedWinRTMap(
    map: Map<K, V>,
    key: K,
    values: WinRTReferenceValueAdapter<*>?,
    owner: ComPtr?,
    expected: kotlin.reflect.KClass<*>?,
): V? = readLiteralWinRTMap(map, key, values, owner, expected, RawAddress.Null)

@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun <K, V> readLiteralWinRTMap(
    map: Map<K, V>,
    key: K,
    values: WinRTReferenceValueAdapter<*>?,
    owner: ComPtr?,
    expected: kotlin.reflect.KClass<*>?,
    keyHandle: RawAddress,
): V? {
    if (values == null || owner == null || key !is String) return map[key]
    return readStringMapWithHandle(owner, key, values, keyHandle, 0, 0L) { pointer, _ ->
        values.projectStringMapValue<V>(pointer, expected)
    }
}

@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun <V> projectTypedStringMapResult(
    owner: ComPtr,
    key: String,
    values: WinRTReferenceValueAdapter<*>,
    expected: kotlin.reflect.KClass<*>?,
): V? = readProjectedStringMap(owner, key, values) { pointer ->
    values.projectStringMapValue<V>(pointer, expected)
}

@PublishedApi
@Suppress("NOTHING_TO_INLINE", "UNCHECKED_CAST")
internal inline fun <V> WinRTReferenceValueAdapter<*>.projectStringMapValue(
    pointer: RawAddress, expected: kotlin.reflect.KClass<*>?,
): V? =
    if (expected == null) projectOwnedAbi(pointer) as V?
    else (ComWrappersSupport.tryConsumeCachedRcwForOwnedRuntimeClass(pointer, expected)
        ?: projectMapCacheMiss(this, pointer)) as V?

@PublishedApi
@NoNativeInline
internal fun projectMapCacheMiss(values: WinRTReferenceValueAdapter<*>, pointer: RawAddress): Any? =
    values.projectAfterMapCacheMiss(pointer)

// Only a generated adapter with the compiler's own class implementation
// has a side-effect-free type test. A supplied KClass can reenter or throw.
@PublishedApi
internal fun selectPreviousMapType(values: WinRTReferenceValueAdapter<*>?): kotlin.reflect.KClass<*>? {
    val type = values?.let(WinRTReferenceValueAdapters::generatedMapValueType) ?: return null
    return if (isBuiltInKClass(type)) type else null
}

@PublishedApi
internal fun WinRTMapResultWitness.startSelectedRead(): Boolean {
    if (inUse) return false
    inUse = true
    return true
}

@PublishedApi
internal fun WinRTMapResultWitness.finishSelectedRead(projected: Boolean) {
    if (!projected) entry = null
    inUse = false
}

@PublishedApi
internal fun WinRTMapResultWitness.matchesPreviousResult(pointer: RawAddress, previous: WinRTObjectBase<*>): Boolean {
    val prior = entry ?: return false
    return prior.key == PlatformAbi.pointerKey(pointer) && prior.getHotValueWithPrevious(previous) != null &&
        isLiveRuntimeClassRcwCandidate(previous)
}

@PublishedApi
internal fun WinRTMapResultWitness.projectSelectedResult(
    values: WinRTReferenceValueAdapter<*>, pointer: RawAddress, previous: Any?,
): Any? {
    val prior = entry
    entry = null
    return values.projectOwnedAbiWithPrevious(pointer, previous, prior, this)
}

@PublishedApi
@Suppress("NOTHING_TO_INLINE", "UNCHECKED_CAST")
internal inline fun <K, V> readSelectedMapWithPrevious(
    map: Map<K, V>,
    key: K,
    previous: V?,
    witness: WinRTMapResultWitness,
    values: WinRTReferenceValueAdapter<*>?,
    owner: ComPtr?,
    expected: kotlin.reflect.KClass<*>?,
): V? = readLiteralMapWithPrevious(map, key, previous, witness, values, owner, expected, RawAddress.Null)

@PublishedApi
@Suppress("NOTHING_TO_INLINE", "UNCHECKED_CAST")
internal inline fun <K, V> readLiteralMapWithPrevious(
    map: Map<K, V>,
    key: K,
    previous: V?,
    witness: WinRTMapResultWitness,
    values: WinRTReferenceValueAdapter<*>?,
    owner: ComPtr?,
    expected: kotlin.reflect.KClass<*>?,
    keyHandle: RawAddress,
): V? {
    if (values == null || owner == null || expected == null || key !is String || !witness.startSelectedRead()) {
        return readWinRTMapWithPrevious(map, key, previous, witness)
    }
    var projected = false
    try {
        val prior = witness.previousKey()
        val reuse = previous is WinRTObjectBase<*> && prior != 0L &&
            witness.matchesPreviousResult(RawAddress(prior), previous) && expected.isInstance(previous)
        return readStringMapWithHandle(owner, key, values, keyHandle, if (reuse) MAP_RELEASE_EXPECTED else 0, prior) { pointer, matched ->
            if (matched) {
                projected = true
                previous
            } else if (previous is WinRTObjectBase<*> && !PlatformAbi.isNull(pointer) &&
                ComWrappersSupport.withProjectionFailureCleanup(pointer) {
                    witness.matchesPreviousResult(pointer, previous) && expected.isInstance(previous)
                }
            ) {
                WinRTPlatformApi.releaseRaw(pointer)
                projected = true
                previous
            } else {
                witness.projectSelectedResult(values, pointer, previous).also { projected = true }
            }
        } as V?
    } finally {
        witness.finishSelectedRead(projected)
    }
}
