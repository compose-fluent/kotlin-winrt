@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.pin
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.toCPointer
import kotlin.native.internal.GCUnsafeCall
import platform.windows.AcquireSRWLockExclusive
import platform.windows.SRWLOCK

internal actual class EventRegistrationLock actual constructor() {
    // C++/WinRT slim_mutex contains one zero-initialized, pointer-sized SRWLOCK.
    // Kotlin 2.4.0 Pinned owns an ordinary managed reference (unpin only clears
    // it); keeping this private handle for the lock's life requires no Cleaner.
    // The array is never accessed from Kotlin after native locking begins.
    private val storage = LongArray(1).pin()
    private val address = storage.addressOf(0).rawValue.toLong()

    actual fun enter() {
        if (!tryEnter()) {
            // A waiting thread must leave runnable state so GC can finish.
            AcquireSRWLockExclusive(address.toCPointer<SRWLOCK>())
            winRTKeepAlive(storage)
        }
    }

    internal fun tryEnter(): Boolean {
        val acquired = tryAcquireEventLock(address) != 0.toByte()
        winRTKeepAlive(storage)
        return acquired
    }

    actual fun exit() {
        releaseEventLock(address)
        winRTKeepAlive(storage)
    }
}

// Try-acquire and release cannot wait for lock ownership or call managed code.
@GCUnsafeCall("TryAcquireSRWLockExclusive")
private external fun tryAcquireEventLock(address: Long): Byte

@GCUnsafeCall("ReleaseSRWLockExclusive")
private external fun releaseEventLock(address: Long)

internal actual inline fun <R> withEventRegistrationLock(
    table: EventRegistrationTokenTable<*>,
    action: () -> R,
): R {
    val lock = table.lockForMutation()
    lock.enter()
    try {
        return action()
    } finally {
        lock.exit()
    }
}
