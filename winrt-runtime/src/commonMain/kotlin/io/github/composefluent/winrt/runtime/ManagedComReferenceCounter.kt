package io.github.composefluent.winrt.runtime

internal const val managedComAddRefFastPathMinimumCount = 2
internal const val managedComReleaseFastPathMinimumCount = 3
internal const val managedComRootTransitionCount = -1L
@PublishedApi
internal const val managedComBorrowReadyReferenceFlag = 1L shl 62
internal const val managedComBorrowReadyBaseline = managedComBorrowReadyReferenceFlag or 1L
// Copies of a tracker control interface can outlive its unpegged target.
// Signed minimum checks in both ABI stubs send every such owner to Kotlin.
internal const val managedComTrackerControlFlag = Long.MIN_VALUE
internal const val managedComReferenceCountMask = Int.MAX_VALUE.toLong()

// Only Native appends a shared vtable array to reuse its bulk initialization leaf.
internal expect val useBulkManagedComInterfaceAttachment: Boolean

/** Initializes unpublished, shape-sized dispatch records from immutable native type data. */
internal expect fun initializeManagedComInterfaceRecords(
    storage: OwnedNativeAllocation,
    vtables: RawAddress,
    count: Int,
    bindingPointer: RawAddress,
    counterPointer: RawAddress,
    tablePointer: RawAddress,
)

// The host is unpublished. Fill all four slots together, with one set of
// binding, counter and query table addresses for the entire allocation.
internal inline fun initializeManagedComInterfaceRecords(
    storage: OwnedNativeAllocation,
    count: Int,
    bindingPointer: RawAddress,
    counterPointer: RawAddress,
    tablePointer: RawAddress,
    vtableAt: (Int) -> RawAddress,
) {
    for (index in 0 until count) {
        val offset = index * managedComInterfaceObjectSizeBytes
        storage.writePointer(offset, vtableAt(index))
        storage.writePointer(offset + managedComInboundBindingSlot * Long.SIZE_BYTES, bindingPointer)
        storage.writePointer(offset + managedComReferenceCounterSlot * Long.SIZE_BYTES, counterPointer)
        storage.writePointer(offset + managedComQueryInterfaceTableSlot * Long.SIZE_BYTES, tablePointer)
    }
}

// ComWrappers keeps the count in its native wrapper. Native can store that
// cell's address directly in ManagedComHostState; JVM needs its FFM owner/view.
// A storage value is borrowed under the host's existing publication gate and
// must not be retained independently of that host.
@PublishedApi
internal expect class ManagedComReferenceCounterStorage

internal expect inline fun createManagedComReferenceCounterStorage(
    initialValue: Long,
    initialStorage: RawAddress = RawAddress.Null,
    initialStorageView: OwnedNativeAllocation? = null,
    initialStorageOffsetBytes: Long = 0L,
    initializeStorage: Boolean = true,
): ManagedComReferenceCounterStorage

@PublishedApi
internal expect inline fun ManagedComReferenceCounterStorage.load(): Long

@PublishedApi
internal expect inline fun ManagedComReferenceCounterStorage.compareAndSet(
    expectedValue: Long,
    newValue: Long,
): Boolean

@PublishedApi
internal expect inline fun ManagedComReferenceCounterStorage.store(newValue: Long)

internal expect fun ManagedComReferenceCounterStorage.attach(
    objectMemory: RawAddress,
    objectMemoryView: OwnedNativeAllocation? = null,
    objectMemoryOffsetBytes: Long = 0L,
)

// Clear the owner's access before freeing standalone storage or calling any
// host cleanup hook. Embedded storage is still released by the host itself.
internal expect fun ManagedComHostState.disposeReferenceCounterStorage(ownsStorage: Boolean)

internal fun ManagedComReferenceCounterStorage.detach(
    objectMemory: RawAddress,
    objectMemoryView: OwnedNativeAllocation? = null,
    objectMemoryOffsetBytes: Long = 0L,
) {
    if (objectMemoryView != null) {
        objectMemoryView.writePointer(
            objectMemoryOffsetBytes + managedComReferenceCounterSlot * Long.SIZE_BYTES.toLong(),
            PlatformAbi.nullPointer,
        )
    } else {
        PlatformAbi.writePointerAt(
            objectMemory,
            managedComReferenceCounterSlot,
            PlatformAbi.nullPointer,
        )
    }
}
