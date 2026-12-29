@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_get_weak_reference_cached
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.toCPointer
import kotlin.native.internal.GCUnsafeCall
import kotlin.native.ref.WeakReference as NativeManagedWeakReference
import kotlin.native.ref.WeakReferenceImpl
import kotlin.native.ref.getWeakReferenceImpl
import platform.windows.AcquireSRWLockExclusive
import platform.windows.SRWLOCK

@kotlin.native.concurrent.ThreadLocal
internal actual var idleWeakTargetAccess: WeakTargetAccess? = null

internal actual typealias PlatformManagedWeakReference<T> = NativeManagedWeakReference<T>

internal actual fun createManagedWeakTarget(target: Any): Any = getWeakReferenceImpl(target)

internal actual fun readManagedWeakTarget(handle: Any): Any? = (handle as WeakReferenceImpl).get()

internal actual class PlatformLock actual constructor() {
    // Keep the same pinnable array that Kotlin/Native stores inside Pinned<LongArray>.
    // The lock owns that storage until its last use, including a blocking acquire.
    private val storage = LongArray(2).toNativePinnable()
    private val address = storage.lockAddressOf(0).rawValue.toLong()

    actual fun enter() {
        if (!tryEnter()) {
            enterContended(address)
            winRTKeepAlive(storage)
        }
    }

    internal fun tryEnter(): Boolean {
        val acquired = tryEnterRecursiveLock(address) != 0
        winRTKeepAlive(storage)
        return acquired
    }

    actual fun exit() {
        leaveRecursiveLock(address)
        winRTKeepAlive(storage)
    }
}

internal actual typealias EventLockStorage = LongArray
internal actual fun createEventLock(): EventLockStorage = LongArray(2).toNativePinnable()

internal actual inline fun <R> withEventLock(lock: EventLockStorage, block: () -> R): R {
    val address = lock.lockAddressOf(0).rawValue.toLong()
    if (tryEnterRecursiveLock(address) == 0) enterContended(address)
    return try {
        block()
    } finally {
        leaveRecursiveLock(address)
        winRTKeepAlive(lock)
    }
}

internal actual typealias EventFacadeLock = LongArray
internal actual fun createEventFacadeLock(): EventFacadeLock = createEventLock()

internal actual inline fun <R> EventFacadeLock.withFacadeLock(block: () -> R): R = withEventLock(this, block)

internal actual inline fun <R> EventFacadeLock.outsideEventBookkeeping(block: () -> R): R {
    val address = lockAddressOf(0).rawValue.toLong()
    leaveRecursiveLock(address)
    return try {
        block()
    } finally {
        if (tryEnterRecursiveLock(address) == 0) enterContended(address)
        winRTKeepAlive(this)
    }
}

@RetainNativeEntry @NoNativeInline
private fun enterContended(address: Long) {
    // A waiting mutator must leave runnable state while GC can run.
    AcquireSRWLockExclusive(address.toCPointer<SRWLOCK>())
    markRecursiveLockOwner(address)
}

@GCUnsafeCall("Kotlin_Arrays_getLongArrayAddressOfElement")
private external fun LongArray.lockAddressOf(index: Int): CPointer<LongVar>

@GCUnsafeCall("kotlin_winrt_try_enter_recursive_lock")
private external fun tryEnterRecursiveLock(address: Long): Int

@GCUnsafeCall("kotlin_winrt_mark_recursive_lock_owner")
private external fun markRecursiveLockOwner(address: Long)

@GCUnsafeCall("kotlin_winrt_leave_recursive_lock")
private external fun leaveRecursiveLock(address: Long)

internal actual abstract class EventStateReference actual constructor(state: EventSourceState<*>) {
    private val target = ManagedWeakTarget.of(state)
    actual fun get(): EventSourceState<*>? = target.get()
}

internal actual class EventEntryLifetime actual constructor(address: RawAddress) {
    actual fun checkOpen() = Unit
}

// Uncontended calls borrow one recursive lock per thread. A second caller
// (including reentry) must pin the same lock to the event before it may
// wait. That CAS prevents reuse by an unrelated event with a waiter present.
@kotlin.native.concurrent.ThreadLocal
private var idleSourceLock: EventLockStorage? = null

internal class SharedSourceLock(val storage: EventLockStorage)

internal actual inline fun <R> withProjectedLock(event: WinRTEvent.Projected<*>, block: () -> R): R {
    val candidate = if (event.projectedLock() == null) idleSourceLock ?: createIdleSourceLock() else null
    val borrowed = candidate != null && event.changeProjectedLock(null, candidate)
    val storage = if (borrowed) {
        idleSourceLock = null
        candidate
    } else acquireSharedProjectedLock(event)
    return try {
        withEventLock(storage, block)
    } finally {
        if (borrowed && event.changeProjectedLock(storage, null)) idleSourceLock = storage
    }
}

@RetainNativeEntry @NoNativeInline
private fun createIdleSourceLock(): EventLockStorage = createEventLock()

@RetainNativeEntry @NoNativeInline
private fun acquireSharedProjectedLock(event: WinRTEvent.Projected<*>): EventLockStorage {
    while (true) {
        val current = event.projectedLock()
        if (current is SharedSourceLock) return current.storage
        val shared = SharedSourceLock(current as EventLockStorage? ?: createEventLock())
        if (event.changeProjectedLock(current, shared)) return shared.storage
    }
}

// A source lock can already be held while entering the callback state.
@kotlin.native.concurrent.ThreadLocal
private var idleStateLock: EventLockStorage? = null

internal actual inline fun <R> withStateLock(
    state: EventSourceState<*>, record: EventSourceState.CacheReference, block: () -> R,
): R {
    val candidate = if (state.stateLock() == null) idleStateLock ?: createIdleStateLock() else null
    val borrowed = candidate != null && state.changeStateLock(null, candidate)
    val storage = if (borrowed) {
        idleStateLock = null
        candidate
    } else acquireSharedStateLock(state)
    return try {
        withEventLock(storage, block)
    } finally {
        if (borrowed && state.changeStateLock(storage, null)) idleStateLock = storage
    }
}

@RetainNativeEntry @NoNativeInline
private fun createIdleStateLock(): EventLockStorage = createEventLock()

@RetainNativeEntry @NoNativeInline
private fun acquireSharedStateLock(state: EventSourceState<*>): EventLockStorage {
    while (true) {
        val current = state.stateLock()
        if (current is SharedSourceLock) return current.storage
        val shared = SharedSourceLock(current as EventLockStorage? ?: createEventLock())
        if (state.changeStateLock(current, shared)) return shared.storage
    }
}

@kotlin.native.concurrent.ThreadLocal
private object WeakHint {
    var epoch: Any? = null
    var targetBits = 0L
    var weakBits = 0L
    var wrapper: WeakReferenceImpl? = null
}

internal actual fun projectEmbeddedWeakReference(target: WinRTObjectBase<*>): IWinRTObject? {
    val bits = target.embeddedPointerBits
    val epoch = ComWrappersSupport.weakHintEpoch
    val hinted = if (WeakHint.targetBits == bits && WeakHint.epoch === epoch) {
        WeakHint.wrapper?.get() as? SingleInterfaceOptimizedObject
    } else null
    val expected = if (hinted != null && hinted.primaryTypeHandle === projectedWeakReferenceType &&
        !hinted.isObjectDisposed
    ) WeakHint.weakBits else 0L
    val result = target.withLeasedObjectPointer {
        kotlin_winrt_get_weak_reference_cached(it.value.toULong(), expected.toULong())
    }
    winRTKeepAlive(hinted)
    if (result.getIntAt(3) == 1) {
        // QI, GetWeakReference and Release may all reenter and retire the hint.
        if (epoch === ComWrappersSupport.weakHintEpoch && !hinted!!.isObjectDisposed) return hinted
        return projectAfterWeakHintRetirement(target)
    }
    val weak = RawAddress(result.getLongAt(0))
    val hr = result.getIntAt(2)
    if (hr < 0) throwOwnedInterfaceResultFailure(hr, weak, "IWeakReferenceSource.GetWeakReference")
    return rememberWeakProjection(bits, weak, epoch)
}

@NoNativeInline
private fun projectAfterWeakHintRetirement(target: WinRTObjectBase<*>): IWinRTObject? {
    val weak = target.withLeasedObjectPointer { readAgileEventWeakReference(it) }
    return ComWrappersSupport.projectOwnedWeakReference(weak, projectedWeakReferenceType)
}

@NoNativeInline
private fun rememberWeakProjection(bits: Long, weak: RawAddress, epoch: Any): IWinRTObject? {
    val projected = ComWrappersSupport.projectOwnedWeakReference(weak, projectedWeakReferenceType)
    if (projected is SingleInterfaceOptimizedObject && projected.primaryTypeHandle === projectedWeakReferenceType) {
        val wrapper = getWeakReferenceImpl(projected)
        WeakHint.wrapper = wrapper
        WeakHint.weakBits = weak.value
        WeakHint.targetBits = bits
        WeakHint.epoch = epoch
    }
    return projected
}
