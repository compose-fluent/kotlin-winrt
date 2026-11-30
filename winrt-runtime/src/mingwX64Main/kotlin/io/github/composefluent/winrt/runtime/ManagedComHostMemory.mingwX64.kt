@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.StableRef
import kotlin.native.internal.NativePtr
import kotlin.native.ref.createCleaner

internal actual fun tryReuseManagedComHostLayout(
    storage: OwnedNativeAllocation,
    shape: ManagedComQueryInterfaceTableShape,
    tableOffsetBytes: Long,
    rejectUnlistedIids: Boolean,
): Boolean {
    val allocation = storage as NativeManagedComHostMemory
    val matches = allocation.layoutShape === shape &&
        allocation.layoutTableOffsetBytes.toLong() == tableOffsetBytes &&
        allocation.layoutRejectUnlistedIids == rejectUnlistedIids
    if (!matches) allocation.layoutShape = null
    return matches
}

internal actual fun rememberManagedComHostLayout(
    storage: OwnedNativeAllocation,
    shape: ManagedComQueryInterfaceTableShape,
    tableOffsetBytes: Long,
    rejectUnlistedIids: Boolean,
) {
    val allocation = storage as NativeManagedComHostMemory
    // Promotion from inline to shared entries changes the table pointer. Only
    // stamp the final shared layout, which cannot change while this shape lives.
    if (allocation.cacheCapacityBytes == 0L || shape.sharedEntriesPointer.value == 0L) return
    allocation.layoutTableOffsetBytes = tableOffsetBytes.toShort()
    allocation.layoutRejectUnlistedIids = rejectUnlistedIids
    allocation.layoutShape = shape
}

internal actual fun invalidateManagedComHostLayout(storage: OwnedNativeAllocation) {
    (storage as NativeManagedComHostMemory).layoutShape = null
}

// ComInterfaceDispatch.GetInstance needs one stable handle while the CCW is live.
// Keep that handle on the allocation that owns its ABI records; an idle block
// retains neither its old target nor its originating thread's cache.
@PublishedApi
internal open class NativeManagedComHostMemory(
    allocationPointer: COpaquePointer,
    basePointer: NativePtr,
    cachedCapacityBytes: Long,
) : OwnedNativeAllocation(allocationPointer, basePointer) {
    @PublishedApi internal var binding: ManagedComInboundBinding? = null
    internal val reference = StableRef.create(this)
    // This shape contains ABI data only, never an old host, target or callback.
    internal var layoutShape: ManagedComQueryInterfaceTableShape? = null
    // Only blocks up to 4096 bytes are cached, so both geometry fields fit in Short.
    // Declare them together after references to avoid padding every retained CCW.
    private val cachedCapacityBytes = cachedCapacityBytes.toShort()
    internal val cacheCapacityBytes: Long get() = cachedCapacityBytes.toLong()
    internal var layoutTableOffsetBytes: Short = 0
    internal var layoutRejectUnlistedIids: Boolean = false

    override fun close() = releaseManagedComHostMemory(this)

    internal fun freeUncached() {
        layoutShape = null
        reference.dispose()
        super.close()
    }
}

// CsWinRT's ComWrappers and DispatcherQueueProxyHandler own native ABI storage
// until final release. Native additionally needs a managed allocation descriptor.
// Reuse one immutable descriptor and its bytes only after that host has closed
// its counter/binding. A cached stable handle points only to its empty storage object.
// A new host initializes its counter/binding and either verifies an unchanged
// immutable ABI layout or overwrites it before publishing any interface pointer.
internal class NativeManagedComHostMemoryCache {
    private val state = State()

    @Suppress("unused")
    private val cleanup = createCleaner(state) { it.close() }

    fun acquire(sizeBytes: Long): NativeManagedComHostMemory {
        val cached = state.cached
        // A host establishes every visible ABI word before publication; its layout depends
        // on the requested shape, not on unused bytes after that layout.
        if (cached != null && sizeBytes > 0L && sizeBytes <= cached.cacheCapacityBytes) {
            state.cached = null
            return cached
        }
        return allocateUninitializedBytesOwned(
            sizeBytes = sizeBytes,
            alignmentBytes = NativeAbiLayout.ADDRESS.byteAlignment,
        ) { pointer, base ->
            NativeManagedComHostMemory(pointer, base, if (sizeBytes in 1L..maximumCachedBytes) sizeBytes else 0L)
        }
    }

    fun release(allocation: NativeManagedComHostMemory) {
        if (allocation.cacheCapacityBytes == 0L) {
            allocation.freeUncached()
        } else {
            // Follow the most recently released shape. Keeping the first idle
            // allocation forever lets startup-only types monopolize this slot.
            val previous = state.cached
            state.cached = allocation
            previous?.freeUncached()
        }
    }

    private class State {
        var cached: NativeManagedComHostMemory? = null

        fun close() {
            val allocation = cached
            cached = null
            allocation?.freeUncached()
        }
    }

    private companion object {
        const val maximumCachedBytes = 4096L
    }
}
