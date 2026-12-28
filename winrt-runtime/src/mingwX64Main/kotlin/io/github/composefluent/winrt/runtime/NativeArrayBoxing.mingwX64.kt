@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlin.native.internal.GCUnsafeCall

// The caller owns the array or borrows the current thread's inline buffer.
@GCUnsafeCall("kotlin_winrt_read_i32_at")
private external fun readInt32At(address: Long, index: Int): Int

private val smallArrayInts = Array<Any>(256) { it + Byte.MIN_VALUE }
private class CachedInt32Box(val value: Int, val boxed: Any)
private val lastInt32Box = kotlin.concurrent.atomics.AtomicReference(boxUncachedInt32(0))

@kotlin.native.NoInline
private fun boxUncachedInt32(value: Int): CachedInt32Box = CachedInt32Box(value, value)

internal actual fun readBoxedInt32Array(data: RawAddress, length: Int): Array<Any?> {
    val result = arrayOfNulls<Any?>(length)
    val small = smallArrayInts
    for (index in result.indices) {
        val offset = readInt32At(data.value, index) - Byte.MIN_VALUE
        if (offset !in 0 until 256) return boxLarge(data.value, result, index)
        result[index] = small[offset]
    }
    return result
}

// Take one immutable snapshot only for arrays containing a large integer.
@kotlin.native.NoInline
private fun boxLarge(address: Long, result: Array<Any?>, start: Int): Array<Any?> {
    val small = smallArrayInts
    val saved = lastInt32Box.load()
    var recent = saved
    for (index in start until result.size) {
        val value = readInt32At(address, index)
        val offset = value - Byte.MIN_VALUE
        result[index] = if (offset in small.indices) small[offset] else {
            if (value != recent.value) recent = if (value == saved.value) saved else boxUncachedInt32(value)
            recent.boxed
        }
    }
    if (recent !== saved) lastInt32Box.store(recent)
    return result
}
