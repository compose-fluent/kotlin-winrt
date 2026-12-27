@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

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

internal actual fun stateEventLock(record: EventSourceState.CacheReference): EventLockStorage = createEventLock()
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

@kotlin.native.NoInline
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
    while (true) {
        when (val current = event.projectedLock()) {
            null -> {
                val storage = idleSourceLock ?: createEventLock()
                if (!event.changeProjectedLock(null, storage)) continue
                idleSourceLock = null
                try {
                    return withEventLock(storage, block)
                } finally {
                    if (event.changeProjectedLock(storage, null)) idleSourceLock = storage
                }
            }
            is SharedSourceLock -> return withEventLock(current.storage, block)
            else -> {
                val shared = SharedSourceLock(current as EventLockStorage)
                if (event.changeProjectedLock(current, shared)) return withEventLock(shared.storage, block)
            }
        }
    }
}
