@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class)

package io.github.composefluent.winrt.runtime

// Layout inspection can run on any thread. Only allocation and retirement need
// to initialize that thread's cache and its cleanup action.
@kotlin.native.concurrent.ThreadLocal
private val managedComHostMemoryCache = NativeManagedComHostMemoryCache()

internal actual fun allocateManagedComHostMemory(sizeBytes: Long): OwnedNativeAllocation =
    managedComHostMemoryCache.acquire(sizeBytes)

internal fun releaseManagedComHostMemory(allocation: NativeManagedComHostMemory) =
    managedComHostMemoryCache.release(allocation)
