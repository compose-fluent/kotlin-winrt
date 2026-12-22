@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_cached_runtime_class_name_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_identity_and_cached_class_name
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_class_name_cache_create
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_class_name_cache_clear
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_class_name_cache_destroy
import kotlinx.cinterop.Vector128
import kotlin.native.concurrent.ThreadLocal
import kotlin.native.ref.createCleaner

@ThreadLocal
private var runtimeClassNameCache: NativeRuntimeClassNameCache? = null

// Allocate only on a thread's first dynamic class-name read. The native name
// and decoded text share this owner, including during reentrant callbacks.
@kotlin.native.NoInline
private fun createRuntimeClassNameCache(): NativeRuntimeClassNameCache =
    NativeRuntimeClassNameCache().also { runtimeClassNameCache = it }

internal class NativeRuntimeClassNameCache {
    private val storage = kotlin_winrt_class_name_cache_create()

    @Suppress("unused")
    private val cleanup = try {
        if (storage == 0uL) null else createCleaner(storage) { kotlin_winrt_class_name_cache_destroy(it) }
    } catch (failure: Throwable) {
        kotlin_winrt_class_name_cache_destroy(storage)
        throw failure
    }

    private var text: String? = null

    fun read(pointer: RawAddress): String? =
        decode(kotlin_winrt_cached_runtime_class_name_result(pointer.value.toULong(), storage))

    inline fun readAfterIdentity(pointer: RawAddress, onAlias: (Long) -> Unit): String? {
        val result = kotlin_winrt_identity_and_cached_class_name(pointer.value.toULong(), storage)
        if (result.getIntAt(3) != 4) return decode(result)
        HResult(result.getIntAt(2)).requireSuccess()
        onAlias(result.getLongAt(0))
        return read(pointer)
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun decode(result: Vector128): String? {
        if (result.getIntAt(2) < 0) return null
        // The COM callback may have replaced the cache. The native comparison
        // used the current state after that callback, so use its current text.
        if (result.getIntAt(3) and 1 != 0) return text
        return decodeMiss(result)
    }

    private fun decodeMiss(result: Vector128): String? {
        val handle = result.getLongAt(0)
        if (handle == 0L) return null
        if (result.getIntAt(3) and 2 == 0) return consumeOwnedHString(RawAddress(handle))
        val decoded = try {
            // The bounded native cache has taken the ABI output ownership.
            // Read its text without duplicating or releasing that owner.
            nativeReadHString(RawAddress(handle))
        } catch (failure: Throwable) {
            // A newly owned native name must never match an older decoded
            // text after a failed conversion. Both halves roll back together.
            kotlin_winrt_class_name_cache_clear(storage)
            text = null
            throw failure
        }
        text = decoded
        return decoded
    }
}

internal actual inline fun readInspectableClassNameAfterIdentity(pointer: RawAddress, onAlias: (Long) -> Unit): String? {
    // Preserve lazy thread-local initialization: a cached alias never needs a name.
    val cache = runtimeClassNameCache ?: return readInspectableClassNameWithSeparateIdentity(pointer, onAlias)
    try {
        return cache.readAfterIdentity(pointer, onAlias)
    } finally {
        winRTKeepAlive(cache)
    }
}

internal actual fun tryReadRuntimeClassName(pointer: RawAddress): String? {
    val cache = runtimeClassNameCache ?: createRuntimeClassNameCache()
    return try {
        cache.read(pointer)
    } finally {
        winRTKeepAlive(cache)
    }
}
