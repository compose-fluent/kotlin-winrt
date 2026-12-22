package io.github.composefluent.winrt.runtime

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock as withReentrantLock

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

internal actual typealias EventLockStorage = ReentrantLock
internal actual fun createEventLock(): EventLockStorage = ReentrantLock()
internal actual inline fun <R> withEventLock(lock: EventLockStorage, block: () -> R): R = lock.withReentrantLock(block)
