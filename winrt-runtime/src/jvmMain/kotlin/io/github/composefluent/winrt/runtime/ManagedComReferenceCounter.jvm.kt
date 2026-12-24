@file:Suppress("EXTENSION_SHADOWED_BY_MEMBER", "NOTHING_TO_INLINE")

package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout

internal actual val useBulkManagedComInterfaceAttachment: Boolean
    get() = false

internal actual fun initializeManagedComInterfaceRecords(
    storage: OwnedNativeAllocation,
    vtables: RawAddress,
    count: Int,
    bindingPointer: RawAddress,
    counterPointer: RawAddress,
    tablePointer: RawAddress,
) {
    for (index in 0 until count) {
        val offset = index * managedComInterfaceObjectSizeBytes
        storage.writePointer(offset, PlatformAbi.readPointerAt(vtables, index))
        storage.writePointer(offset + managedComInboundBindingSlot * Long.SIZE_BYTES, bindingPointer)
        storage.writePointer(offset + managedComReferenceCounterSlot * Long.SIZE_BYTES, counterPointer)
        storage.writePointer(offset + managedComQueryInterfaceTableSlot * Long.SIZE_BYTES, tablePointer)
    }
}

internal actual typealias ManagedComReferenceCounterStorage = PlatformManagedComReferenceCounter

internal actual inline fun createManagedComReferenceCounterStorage(
    initialValue: Long,
    initialStorage: RawAddress,
    initialStorageView: OwnedNativeAllocation?,
    initialStorageOffsetBytes: Long,
    initializeStorage: Boolean,
): ManagedComReferenceCounterStorage = PlatformManagedComReferenceCounter(
    initialValue, initialStorage, initialStorageView, initialStorageOffsetBytes, initializeStorage,
)

@PublishedApi
internal actual inline fun ManagedComReferenceCounterStorage.load(): Long = load()

@PublishedApi
internal actual inline fun ManagedComReferenceCounterStorage.compareAndSet(
    expectedValue: Long,
    newValue: Long,
): Boolean = compareAndSet(expectedValue, newValue)

@PublishedApi
internal actual inline fun ManagedComReferenceCounterStorage.store(newValue: Long) = store(newValue)

internal actual fun ManagedComReferenceCounterStorage.attach(
    objectMemory: RawAddress,
    objectMemoryView: OwnedNativeAllocation?,
    objectMemoryOffsetBytes: Long,
) = attach(objectMemory, objectMemoryView, objectMemoryOffsetBytes)

internal actual fun ManagedComHostState.disposeReferenceCounterStorage(
    @Suppress("UNUSED_PARAMETER") ownsStorage: Boolean,
) = referenceCount.close()

@PublishedApi
internal class PlatformManagedComReferenceCounter(
    initialValue: Long,
    initialStorage: RawAddress,
    initialStorageView: OwnedNativeAllocation?,
    initialStorageOffsetBytes: Long,
    initializeStorage: Boolean,
) : AutoCloseable {
    private var arena: Arena? = if (initialStorageView == null && PlatformAbi.isNull(initialStorage)) {
        Arena.ofShared()
    } else {
        null
    }
    private var storage: MemorySegment? = (
        initialStorageView?.segment ?: if (PlatformAbi.isNull(initialStorage)) {
            requireNotNull(arena).allocate(ValueLayout.JAVA_LONG)
        } else {
            initialStorage.asMemorySegment().reinterpret(ValueLayout.JAVA_LONG.byteSize())
        }
    ).also { pointer ->
        if (initializeStorage) pointer.set(ValueLayout.JAVA_LONG, initialStorageOffsetBytes, initialValue)
    }
    private val storageOffsetBytes = initialStorageOffsetBytes

    fun load(): Long = storage?.let { pointer ->
        longHandle.getVolatile(pointer, storageOffsetBytes) as Long
    } ?: 0L

    fun compareAndSet(expectedValue: Long, newValue: Long): Boolean =
        storage?.let { pointer ->
            longHandle.compareAndSet(pointer, storageOffsetBytes, expectedValue, newValue)
        } ?: false

    fun store(newValue: Long) {
        storage?.let { pointer ->
            longHandle.setVolatile(pointer, storageOffsetBytes, newValue)
        }
    }

    fun attach(
        objectMemory: RawAddress,
        objectMemoryView: OwnedNativeAllocation?,
        objectMemoryOffsetBytes: Long,
    ) {
        // Publish the very same cell used by load, store and compareAndSet.
        val segment = storage ?: return
        val storagePointer = RawAddress(segment.address() + storageOffsetBytes)
        if (objectMemoryView != null) {
            objectMemoryView.writePointer(
                objectMemoryOffsetBytes + managedComReferenceCounterSlot * Long.SIZE_BYTES.toLong(),
                storagePointer,
            )
        } else {
            PlatformAbi.writePointerAt(
                objectMemory,
                managedComReferenceCounterSlot,
                storagePointer,
            )
        }
    }

    override fun close() {
        val owner = arena
        storage = null
        arena = null
        owner?.close()
    }

    private companion object {
        val longHandle = ValueLayout.JAVA_LONG.varHandle()
    }
}
