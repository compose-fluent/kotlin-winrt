package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

/**
 * Identity storage for generated managed delegate implementations.
 *
 * CsWinRT's delegate marshaller obtains the object's CCW from CLR ComWrappers.
 * Kotlin has no equivalent object-header slot: generated SAM adapters inherit
 * this storage instead of allocating a global weak-key entry. Native ownership
 * still lives in the CCW's inbound binding, independently of this cache.
 */
abstract class WinRTManagedDelegateStorage protected constructor() {
    // Generated static adapters know their CCW definition before marshaling.
    // A getter keeps that type-level metadata out of each adapter's fields.
    protected open val delegateCcwFactory: WinRTDelegateFactory? get() = null

    internal fun preparedCcwFactory(): WinRTDelegateFactory? = delegateCcwFactory

    // Generated static entries cache their CCW host directly; compatibility
    // callbacks cache a handle. The prepared factory fixes that choice per type.
    // Reuse one slot so generated instances carry no extra lifetime wrapper.
    private val ccw = atomic<Any?>(null)

    internal var cachedDelegateCcw: Any?
        get() = ccw.value
        set(value) { ccw.value = value }

    internal fun publishDelegateCcwIfAbsent(host: WinRTInspectableComObject): Boolean =
        ccw.compareAndSet(null, host)

    // A final release may race publication of the successor. Only retire the
    // host that actually reached zero; no lock or weak cache search is needed.
    internal fun clearCachedDelegateCcw(expected: Any) {
        ccw.compareAndSet(expected, null)
    }

    @kotlin.concurrent.Volatile
    internal var delegateCacheGeneration: Any? = null
}

/**
 * Callback-preserving adapter storage. Generated inline lambda implementations
 * inherit [WinRTManagedDelegateStorage] directly and keep their captures in that
 * object; function-reference adapters retain the backend's callback equality.
 */
abstract class WinRTManagedDelegate<T : Any> protected constructor(
    protected val managedDelegate: T,
) : WinRTManagedDelegateStorage() {

    // Preserve the backend's SAM equality (notably bound function references).
    // CCW identity still uses the adapter instance, never value equality.
    protected fun hasSameDelegateCallback(other: Any?): Boolean =
        this === other || other is WinRTManagedDelegate<*> && managedDelegate == other.managedDelegate
}
