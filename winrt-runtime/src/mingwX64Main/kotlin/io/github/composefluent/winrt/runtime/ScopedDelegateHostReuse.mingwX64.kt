@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class)

package io.github.composefluent.winrt.runtime

import kotlin.native.concurrent.ThreadLocal
import kotlin.native.ref.createCleaner

internal actual fun tryAcquireRecycledScopedDelegateHost(
    definition: WinRTCcwDefinition,
    target: Any?,
    captureFactory: WinRTNativeCaptureFactory?,
    captureBits: Long,
): WinRTInspectableComObject? {
    // Initialize ownership/cleanup before creating the first eligible host.
    // Final Release must never allocate a cache or its cleaner.
    val cache = scopedDelegateHostCache ?: NativeScopedDelegateHostCache().also { scopedDelegateHostCache = it }
    return cache.acquire(definition, target, captureFactory, captureBits)
}

internal actual fun tryRecycleScopedDelegateHost(host: WinRTInspectableComObject): Boolean =
    scopedDelegateHostCache?.release(host) ?: false

internal actual fun tryRecycleUnpublishedNativeCapture(host: WinRTInspectableComObject): Boolean =
    scopedDelegateHostCache?.releaseUnpublishedNativeCapture(host) ?: false

@ThreadLocal
private var scopedDelegateHostCache: NativeScopedDelegateHostCache? = null

// One idle allocation per thread, bounded by the same 4096-byte limit as the
// native block allocator. Its stable handle roots the empty host, never a capture.
// The host does not retain this owner, so thread teardown can collect the cleaner.
internal class NativeScopedDelegateHostCache {
    private val state = State()

    @Suppress("unused")
    private val cleanup = createCleaner(state) { it.close() }

    fun acquire(
        definition: WinRTCcwDefinition,
        target: Any?,
        captureFactory: WinRTNativeCaptureFactory? = null,
        captureBits: Long = 0L,
    ): WinRTInspectableComObject? {
        val host = state.cached ?: return null
        if (!host.matchesRecycledDelegateShape(definition)) return null
        state.cached = null
        try {
            host.reuseScopedDelegateTarget(target, captureFactory, captureBits)
            return host
        } catch (failure: Throwable) {
            // Publication is still closed if preparing the ABI layout failed.
            free(host)
            throw failure
        }
    }

    fun release(host: WinRTInspectableComObject): Boolean {
        val allocation = host.hostOwnedMemory as NativeManagedComHostMemory
        if (allocation.cacheCapacityBytes == 0L || !host.retireScopedDelegateTarget()) return false
        cacheRetiredHost(host)
        return true
    }

    fun releaseUnpublishedNativeCapture(host: WinRTInspectableComObject): Boolean {
        val allocation = host.hostOwnedMemory as NativeManagedComHostMemory
        if (allocation.cacheCapacityBytes == 0L) return false
        host.retireUnpublishedNativeCapture()
        cacheRetiredHost(host)
        return true
    }

    private inline fun cacheRetiredHost(host: WinRTInspectableComObject) {
        val previous = state.cached
        state.cached = host
        previous?.let(::free)
    }

    private class State {
        var cached: WinRTInspectableComObject? = null

        fun close() {
            val host = cached
            cached = null
            host?.let(::free)
        }
    }

    private companion object {
        fun free(host: WinRTInspectableComObject) {
            host.detachRecycledDelegateHost()
            // Cleaner callbacks must not initialize another thread-local cache.
            (host.hostOwnedMemory as NativeManagedComHostMemory).freeUncached()
        }
    }
}
