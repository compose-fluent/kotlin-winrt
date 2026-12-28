package io.github.composefluent.winrt.runtime

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private val idleWeakTargetAccessSlot = ThreadLocal<WeakTargetAccess?>()
internal actual var idleWeakTargetAccess: WeakTargetAccess?
    get() = idleWeakTargetAccessSlot.get()
    set(value) { idleWeakTargetAccessSlot.set(value) }

internal actual typealias PlatformManagedWeakReference<T> = java.lang.ref.WeakReference<T>

internal actual fun createManagedWeakTarget(target: Any): Any = PlatformManagedWeakReference(target)

internal actual fun readManagedWeakTarget(handle: Any): Any? = (handle as PlatformManagedWeakReference<*>).get()

internal actual class PlatformLock actual constructor() {
    private val lock = ReentrantLock()

    actual fun enter() {
        lock.lock()
    }

    actual fun exit() {
        lock.unlock()
    }
}

// Event locks are private, recursive and always scoped to a block. Keep
// the monitor off the published source and handler objects.
internal actual typealias EventLockStorage = Any
internal actual inline fun <R> withStateLock(
    state: EventSourceState<*>, record: EventSourceState.CacheReference, block: () -> R,
): R = synchronized(record, block)
internal actual fun createEventLock(): EventLockStorage = EventLockStorage()
internal actual inline fun <R> withEventLock(lock: EventLockStorage, block: () -> R): R = synchronized(lock, block)

internal actual class EventFacadeLock : ReentrantLock()
internal actual fun createEventFacadeLock(): EventFacadeLock = EventFacadeLock()

internal actual inline fun <R> EventFacadeLock.withFacadeLock(block: () -> R): R = withLock(block)

internal actual inline fun <R> EventFacadeLock.outsideEventBookkeeping(block: () -> R): R {
    unlock()
    return try {
        block()
    } finally {
        lock()
    }
}

internal actual abstract class EventStateReference actual constructor(state: EventSourceState<*>) :
    java.lang.ref.WeakReference<EventSourceState<*>>(state) {
    actual override fun get(): EventSourceState<*>? = super.get()
}

internal actual inline fun <R> withProjectedLock(event: WinRTEvent.Projected<*>, block: () -> R): R =
    synchronized(event, block)

internal actual fun projectEmbeddedWeakReference(target: WinRTObjectBase<*>): IWinRTObject? {
    val weak = target.withLeasedObjectPointer { readAgileEventWeakReference(it) }
    return ComWrappersSupport.projectOwnedWeakReference(weak, projectedWeakReferenceType)
}
