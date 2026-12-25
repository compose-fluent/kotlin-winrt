package io.github.composefluent.winrt.runtime

import java.lang.ref.Cleaner
import java.lang.ref.Reference

// One empty generated host per participating thread. The registry roots the host,
// so thread exit must explicitly unlink it. The action never retains its ThreadLocal key.
private val scopedCleaner = Cleaner.create()
private val scopedCache = ThreadLocal<ScopedCache>()

private class ScopedCache {
    val idle = IdleHost()
    init { scopedCleaner.register(this, idle) }
}

private class IdleHost : Runnable {
    var host: WinRTInspectableComObject? = null
    override fun run() {
        val previous = host ?: return
        host = null
        previous.detachRecycledDelegateHost()
        previous.hostOwnedMemory.close()
    }
}

internal actual fun tryAcquireRecycledScopedDelegateHost(
    definition: WinRTCcwDefinition,
    target: Any?,
    captureFactory: WinRTNativeCaptureFactory?,
    captureBits: Long,
): WinRTInspectableComObject? {
    val cache = scopedCache.get() ?: ScopedCache().also(scopedCache::set)
    val host = cache.idle.host ?: return null
    if (!host.matchesRecycledDelegateShape(definition)) return null
    cache.idle.host = null
    Reference.reachabilityFence(cache)
    try {
        host.reuseScopedDelegateTarget(target, captureFactory, captureBits)
        return host
    } catch (failure: Throwable) {
        host.detachRecycledDelegateHost()
        host.hostOwnedMemory.close()
        throw failure
    }
}

internal actual fun tryRecycleScopedDelegateHost(host: WinRTInspectableComObject): Boolean {
    val cache = scopedCache.get() ?: return false
    if (cache.idle.host != null || !host.retireScopedDelegateTarget()) return false
    cache.idle.host = host
    Reference.reachabilityFence(cache)
    return true
}

internal actual fun tryRecycleUnpublishedNativeCapture(host: WinRTInspectableComObject): Boolean = false
