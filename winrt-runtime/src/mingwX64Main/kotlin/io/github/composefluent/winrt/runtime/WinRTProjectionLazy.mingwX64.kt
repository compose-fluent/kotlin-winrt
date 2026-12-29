package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

@InternalWinRTApi
actual fun <T> winRTProjectionLazy(initializer: () -> T): Lazy<T> =
    WinRTProjectionPublicationLazy(initializer)

private object UninitializedProjectionValue

/**
 * Keeps the PUBLICATION protocol while letting this module's atomicfu lowering
 * store both references on the lazy object. Native's standard-library implementation
 * allocates a separate AtomicReference wrapper for each of these fields.
 */
private class WinRTProjectionPublicationLazy<T>(initialize: () -> T) : Lazy<T> {
    private val initializer = atomic<(() -> T)?>(initialize)
    private val published = atomic<Any?>(UninitializedProjectionValue)

    @Suppress("UNCHECKED_CAST")
    override val value: T
        get() {
            val current = published.value
            if (current !== UninitializedProjectionValue) return current as T
            val create = initializer.value
            if (create != null) {
                val candidate = create()
                if (published.compareAndSet(UninitializedProjectionValue, candidate)) {
                    initializer.value = null
                    return candidate
                }
            }
            // The initializer is cleared only after publication; a losing publisher
            // also observes the winner here, including during reentrant initialization.
            return published.value as T
        }

    override fun isInitialized(): Boolean = published.value !== UninitializedProjectionValue

    override fun toString(): String =
        if (isInitialized()) value.toString() else "Lazy value not initialized yet."
}
