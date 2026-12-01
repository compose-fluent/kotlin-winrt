@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE", "NOTHING_TO_INLINE")

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.LongVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.value
import kotlin.native.internal.GCUnsafeCall
import kotlin.native.internal.NativePtr

internal actual val useBulkManagedComInterfaceAttachment: Boolean
    get() = true

internal actual fun initializeManagedComInterfaceRecords(
    storage: OwnedNativeAllocation,
    vtables: RawAddress,
    count: Int,
    bindingPointer: RawAddress,
    counterPointer: RawAddress,
    tablePointer: RawAddress,
) = initializeInterfaceRecords(
    storage.pointer.value, vtables.value, count,
    bindingPointer.value, counterPointer.value, tablePointer.value,
)

// The shape and allocation establish every bound before publication. This leaf
// touches only owned native memory, with no pinning, allocation or callbacks.
@GCUnsafeCall("kotlin_winrt_initialize_managed_com_interface_records")
private external fun initializeInterfaceRecords(
    storage: Long,
    vtables: Long,
    count: Int,
    bindingPointer: Long,
    counterPointer: Long,
    tablePointer: Long,
)

internal actual typealias ManagedComReferenceCounterStorage = Long

// Inline before Kotlin/Native inserts root frames. LLVM-only inlining retains
// the factory's extra frame even when the caller supplies an embedded cell.
internal actual inline fun createManagedComReferenceCounterStorage(
    initialValue: Long,
    initialStorage: RawAddress,
    @Suppress("UNUSED_PARAMETER") initialStorageView: OwnedNativeAllocation?,
    @Suppress("UNUSED_PARAMETER") initialStorageOffsetBytes: Long,
    initializeStorage: Boolean,
): ManagedComReferenceCounterStorage {
    val address = if (initialStorage.value == 0L) {
        nativeHeap.alloc<LongVar>().ptr.rawValue.toLong()
    } else {
        initialStorage.value
    }
    check(address != 0L)
    if (initializeStorage) RawAddress(address).asNativePointed<LongVar>().value = initialValue
    return address
}

// The succeeding CAS is the synchronization point; an aligned observation
// avoids a second locked RMW on every steady-state AddRef and Release.
@PublishedApi
internal actual inline fun ManagedComReferenceCounterStorage.load(): Long =
    if (this == 0L) 0L else RawAddress(this).asNativePointed<LongVar>().value

@PublishedApi
internal actual inline fun ManagedComReferenceCounterStorage.compareAndSet(
    expectedValue: Long,
    newValue: Long,
): Boolean = this != 0L && compareExchangeManagedComReferenceCount(
    nativeAddressBits(this), expectedValue, newValue,
) == expectedValue

@PublishedApi
internal actual inline fun ManagedComReferenceCounterStorage.store(newValue: Long) {
    if (this != 0L) {
        // The transition owner is the only writer while the sentinel is published.
        // Win64 aligned 64-bit stores are atomic, and x64 store ordering publishes the
        // preceding volatile root update before native fast paths observe this count.
        RawAddress(this).asNativePointed<LongVar>().value = newValue
    }
}

internal actual fun ManagedComReferenceCounterStorage.attach(
    objectMemory: RawAddress,
    objectMemoryView: OwnedNativeAllocation?,
    objectMemoryOffsetBytes: Long,
) {
    if (this == 0L) return
    if (objectMemoryView != null) {
        objectMemoryView.writePointer(
            objectMemoryOffsetBytes + managedComReferenceCounterSlot * Long.SIZE_BYTES.toLong(),
            RawAddress(this),
        )
    } else {
        PlatformAbi.writePointerAt(
            objectMemory,
            managedComReferenceCounterSlot,
            RawAddress(this),
        )
    }
}

internal actual fun ManagedComHostState.disposeReferenceCounterStorage(ownsStorage: Boolean) {
    val address = referenceCount
    if (address == 0L) return
    referenceCount = 0L
    if (ownsStorage) {
        nativeHeap.free(nativeAddressBits(address))
    }
}

// CsWinRT obtains its CCW IUnknown implementation from CLR ComWrappers. This
// platform primitive changes only the existing aligned native count cell;
// ManagedComHostState still owns every COM/GC-root transition and cleanup.
// NativePtr uses the existing Kotlin/Native runtime pointer ABI (like cfree).
// The named C leaf has no allocation, blocking call, COM call, or Kotlin callback.
@GCUnsafeCall("kotlin_winrt_compare_exchange_managed_com_reference_count")
@PublishedApi
internal external fun compareExchangeManagedComReferenceCount(
    address: NativePtr,
    expectedValue: Long,
    newValue: Long,
): Long
