package io.github.composefluent.winrt.runtime

/** A loop-local proof for the immediately preceding successful result. Never owns that result. */
@PublishedApi
internal class WinRTMapResultWitness @PublishedApi internal constructor() {
    internal var entry: RcwIdentityReference? = null
    internal var inUse: Boolean = false
}

/** The compiler supplies the previous result only while the original caller independently holds it. */
@PublishedApi
internal expect fun <K, V> readWinRTMapWithPrevious(
    map: Map<K, V>, key: K, previous: V?, witness: WinRTMapResultWitness,
): V?
