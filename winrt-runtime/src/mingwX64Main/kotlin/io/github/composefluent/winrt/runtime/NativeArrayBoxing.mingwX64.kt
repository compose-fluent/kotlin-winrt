@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlin.native.internal.GCUnsafeCall

// The caller owns the array or borrows the current thread's inline buffer.
@PublishedApi
@GCUnsafeCall("kotlin_winrt_read_i32_at")
internal external fun readInt32At(address: Long, index: Int): Int

@PublishedApi internal val smallArrayInts = Array<Any>(256) { it + Byte.MIN_VALUE }
@PublishedApi internal class CachedInt32Box(val value: Int, val boxed: Any)
@PublishedApi internal val lastInt32Box = kotlin.concurrent.atomics.AtomicReference(boxUncachedInt32(0))

@PublishedApi
@RetainNativeEntry @NoNativeInline
internal fun boxUncachedInt32(value: Int): CachedInt32Box = CachedInt32Box(value, value)

@PublishedApi
@RetainNativeEntry @NoNativeInline
internal fun storeLargeInt32Box(value: Int): Any {
    val box = CachedInt32Box(value, value)
    lastInt32Box.store(box)
    return box.boxed
}

internal actual fun readBoxedInt32Array(data: RawAddress, length: Int): Array<Any?> =
    readBoxedInt32ArrayInline(data, length)

internal inline fun readBoxedInt32ArrayInline(data: RawAddress, length: Int): Array<Any?> {
    val result = arrayOfNulls<Any?>(length)
    val small = smallArrayInts
    for (index in result.indices) {
        val value = readInt32At(data.value, index)
        val offset = value - Byte.MIN_VALUE
        result[index] = if (offset in 0 until 256) {
            small[offset]
        } else {
            val cached = lastInt32Box.load()
            if (value == cached.value) cached.boxed else storeLargeInt32Box(value)
        }
    }
    return result
}
