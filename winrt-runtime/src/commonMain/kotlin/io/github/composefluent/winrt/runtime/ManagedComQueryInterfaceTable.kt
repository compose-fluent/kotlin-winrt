package io.github.composefluent.winrt.runtime

internal class ManagedComQueryInterfaceTableShape(
    internal val interfaceIdLowBits: LongArray,
    internal val interfaceIdHighBits: LongArray,
    internal val targetOffsetsBytes: LongArray,
    private val interfaceVtablePointers: LongArray? = null,
) {
    init {
        require(interfaceIdLowBits.size == interfaceIdHighBits.size)
        require(interfaceIdLowBits.size == targetOffsetsBytes.size)
    }

    val entryCount: Int
        get() = interfaceIdLowBits.size

    // CsWinRT 3 ComputeVtables returns type-level ComInterfaceEntry storage. Keep our
    // IID/relative-offset entries on the cached shape too, never on another instance.
    @kotlin.concurrent.Volatile
    private var sharedEntries: OwnedNativeAllocation? = null
    @Suppress("unused")
    private var cleanup: AutoCloseable? = null

    // Some runtime definitions capture an instance and are never reused. Unlike generated
    // CsWinRT static entries, our native table needs an allocation; defer it until shape reuse
    // is observed. Existing inline tables remain valid when later hosts use shared entries.
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun shareNativeEntries() {
        if (sharedEntries == null) initializeSharedNativeEntries()
    }

    // Reused generated shapes need only the published pointer check above. Keep
    // first-use allocation and its GC roots out of that Native hot path.
    private fun initializeSharedNativeEntries() {
        creationLock.withLock {
            if (sharedEntries != null) return@withLock
            val allocation = PlatformAbi.allocateBytesOwned(
                (entryStorageSizeBytes + (interfaceVtablePointers?.size ?: 0).toLong() * Long.SIZE_BYTES)
                    .coerceAtLeast(1L),
                Long.SIZE_BYTES.toLong(),
            )
            try {
                writeEntryWords(this) { index, value ->
                    allocation.writeInt64(index.toLong() * Long.SIZE_BYTES, value)
                }
                // ComputeVtables fixes both IID entries and vtable addresses per type.
                // Append the Native initialization data to the same owned allocation;
                // neither another allocation nor array pinning is needed per host.
                interfaceVtablePointers?.forEachIndexed { index, value ->
                    allocation.writeInt64(entryStorageSizeBytes + index.toLong() * Long.SIZE_BYTES, value)
                }
                cleanup = finalizationHook.create(allocation::close)
                sharedEntries = allocation
            } catch (error: Throwable) {
                allocation.close()
                throw error
            }
        }
    }

    val sharedEntriesPointer: RawAddress
        get() {
            val entries = sharedEntries ?: return RawAddress.Null
            return entries.pointer
        }

    private val entryStorageSizeBytes: Long
        get() = entryCount.toLong() * managedComQueryInterfaceTableEntryWordCount * Long.SIZE_BYTES

    val sharedInterfaceVtablesPointer: RawAddress
        get() {
            if (interfaceVtablePointers == null) return RawAddress.Null
            val entries = sharedEntries ?: return RawAddress.Null
            return RawAddress(entries.pointer.value + entryStorageSizeBytes)
        }

    val instanceStorageSizeBytes: Long
        get() = (managedComQueryInterfaceTableHeaderWordCount.toLong() +
            if (sharedEntries == null) entryCount.toLong() * managedComQueryInterfaceTableEntryWordCount else 0L) * Long.SIZE_BYTES

    companion object {
        private val finalizationHook = FinalizationHook()
        private val creationLock = PlatformLock()
    }
}

// Low 32 bits: number of IID entries. The next byte marks a definitive miss in this immutable table.
internal const val managedComQueryInterfaceTableEntryCountWord = 0
internal const val managedComQueryInterfaceTableRejectUnlistedOffset = Int.SIZE_BYTES
internal const val managedComQueryInterfaceTableForwardTargetWord = 1
internal const val managedComQueryInterfaceTableEntriesWord = 2
internal const val managedComQueryInterfaceTableObjectBaseWord = 3
internal expect val managedComQueryInterfaceTableHeaderWordCount: Int
internal expect val managedComFallbacks: Long
internal const val managedComQueryInterfaceTableEntryWordCount = 3

// Complete the table before installing its address in any dispatch record.
// A fresh host embeds the table. A forwarding update owns a separate snapshot.
internal fun writeManagedComQueryInterfaceTable(
    storage: OwnedNativeAllocation,
    storageOffsetBytes: Long,
    shape: ManagedComQueryInterfaceTableShape,
    interfaceObjectMemory: RawAddress,
    forwardTarget: RawAddress,
    rejectUnlistedIids: Boolean = false,
): RawAddress {
    val table = RawAddress(storage.pointer.value + storageOffsetBytes)
    val shared = shape.sharedEntriesPointer
    val entries = if (PlatformAbi.isNull(shared)) {
        RawAddress(table.value + managedComQueryInterfaceTableHeaderWordCount * Long.SIZE_BYTES)
    } else shared
    val count = shape.entryCount.toLong()
    fun writeWord(index: Int, value: Long) {
        storage.writeInt64(storageOffsetBytes + index.toLong() * Long.SIZE_BYTES, value)
    }
    writeWord(managedComQueryInterfaceTableEntryCountWord, if (rejectUnlistedIids) count or (1L shl Int.SIZE_BITS) else count)
    writeWord(managedComQueryInterfaceTableForwardTargetWord, forwardTarget.value)
    writeWord(managedComQueryInterfaceTableEntriesWord, entries.value)
    writeWord(managedComQueryInterfaceTableObjectBaseWord, interfaceObjectMemory.value)
    if (managedComQueryInterfaceTableHeaderWordCount > 4) writeWord(4, managedComFallbacks)
    if (PlatformAbi.isNull(shared)) {
        writeEntryWords(shape) { index, value ->
            writeWord(managedComQueryInterfaceTableHeaderWordCount + index, value)
        }
    }
    return table
}

internal class ManagedComQueryInterfaceTablePublisher(
    private val shape: ManagedComQueryInterfaceTableShape,
    private val interfaceObjectMemory: OwnedNativeAllocation,
    private val interfaceObjectCount: Int,
) : AutoCloseable {
    private val allocations = mutableListOf<OwnedNativeAllocation>()

    fun publish(forwardTarget: RawAddress) {
        val allocation = PlatformAbi.allocateBytesOwned(
            sizeBytes = shape.instanceStorageSizeBytes,
            alignmentBytes = Long.SIZE_BYTES.toLong(),
        )
        val table: RawAddress
        try {
            table = writeManagedComQueryInterfaceTable(
                allocation, 0L, shape, interfaceObjectMemory.pointer, forwardTarget,
            )
            allocations += allocation
        } catch (error: Throwable) {
            allocation.close()
            throw error
        }
        // Keep all earlier snapshots alive until the host is closed.
        for (index in 0 until interfaceObjectCount) {
            interfaceObjectMemory.writePointer(
                index * managedComInterfaceObjectSizeBytes + managedComQueryInterfaceTableSlot * Long.SIZE_BYTES,
                table,
            )
        }
    }

    override fun close() {
        allocations.forEach(OwnedNativeAllocation::close)
        allocations.clear()
    }
}

private inline fun writeEntryWords(shape: ManagedComQueryInterfaceTableShape, writeWord: (Int, Long) -> Unit) {
    var index = 0
    while (index < shape.entryCount) {
        val offset = index * managedComQueryInterfaceTableEntryWordCount
        writeWord(offset, shape.interfaceIdLowBits[index])
        writeWord(offset + 1, shape.interfaceIdHighBits[index])
        writeWord(offset + 2, shape.targetOffsetsBytes[index])
        index += 1
    }
}
