package io.github.composefluent.winrt.runtime

/** Positive metadata resolutions belong to a generation retired by later registration. */
internal expect class MetadataResolutionCache<K, V : Any>() {
    internal inline fun getOrResolve(key: K, resolve: () -> V?): V?

    /** A registration change during a required resolution must be visible to its caller. */
    internal inline fun getOrResolveCurrent(key: K, resolve: () -> V): V

    fun invalidate()
}
