package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ManagedComQueryInterfaceTableTest {
    @Test
    fun matching_slots_share_code_and_dispatch_through_the_receivers_interface() {
        // C++/WinRT dispatches a produce method through its ABI receiver. Each Kotlin
        // tear-off retains its own definition even when its vtable matches another IID.
        fun method(value: Int) = WinRTInspectableMethodDefinition(ComMethodSignature.of()) { _: List<Any?> -> value }
        val first = WinRTInspectableInterfaceDefinition(Guid("01D00C88-5BD5-4EA7-B4CE-6E8352837895"), listOf(method(11)))
        val second = WinRTInspectableInterfaceDefinition(Guid("46C13877-15FD-4021-B422-1158EF5EF37A"), listOf(method(22)))
        val longer = WinRTInspectableInterfaceDefinition(Guid("8C8DD861-00A8-4864-A7D9-8BD0521A2CF0"), listOf(method(33), method(44)))
        WinRTInspectableComObject(listOf(first, second, longer), defaultInterfaceId = first.interfaceId).use { host ->
            val a = host.borrowCachedInterfacePointer(first.interfaceId)
            val b = host.borrowCachedInterfacePointer(second.interfaceId)
            val c = host.borrowCachedInterfacePointer(longer.interfaceId)
            val slot = IInspectableVftblSlots.FirstCustom
            val table = PlatformAbi.readPointer(a)
            val longerTable = PlatformAbi.readPointer(c)
            val cell = RawAddress(host.interfaceObjectBaseWord + host.interfaceObjectSizeBytes)
            val queryTable = PlatformAbi.readPointerAt(a, managedComQueryInterfaceTableSlot)
            assertNotEquals(RawAddress.Null, queryTable)
            for (record in listOf(a, b, c)) {
                assertEquals(host.platformHandle, PlatformAbi.readPointerAt(record, managedComInboundBindingSlot))
                assertEquals(cell, PlatformAbi.readPointerAt(record, managedComReferenceCounterSlot))
                assertEquals(queryTable, PlatformAbi.readPointerAt(record, managedComQueryInterfaceTableSlot))
            }
            assertNotEquals(a, b)
            assertEquals(table, PlatformAbi.readPointer(b))
            assertNotEquals(table, longerTable)
            assertEquals(PlatformAbi.readPointerAt(table, slot), PlatformAbi.readPointerAt(longerTable, slot))
            assertEquals(11, ComVtableInvoker.invoke(a.asRawComPtr(), slot))
            assertEquals(22, ComVtableInvoker.invoke(b.asRawComPtr(), slot))
            assertEquals(33, ComVtableInvoker.invoke(c.asRawComPtr(), slot))
            assertEquals(44, ComVtableInvoker.invoke(c.asRawComPtr(), slot + 1))
        }
    }

    @Test
    fun base_interfaces_reuse_compatible_records_and_keep_the_declared_iids() {
        // C++/WinRT implements_delegate_base::query_interface and root_implements::find_inspectable.
        val custom = Guid("01D00C88-5BD5-4EA7-B4CE-6E8352837895")
        val secondary = Guid("46C13877-15FD-4021-B422-1158EF5EF37A")
        val unknown = WinRTComInterfaceBaseKind.IUnknown
        val primary = WinRTInspectableInterfaceDefinition(custom, emptyList(), unknown)
        val agile = WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), unknown)
        val inspectable = WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList())
        val unknownMarker = WinRTInspectableInterfaceDefinition(IID.IUnknown, emptyList(), unknown)
        val other = WinRTInspectableInterfaceDefinition(secondary, emptyList())

        fun index(shape: WinRTInspectableComObject.ManagedCcwShape, iid: Guid): Int =
            shape.interfaceIndexByAbiWords(iid.abiLowBits, iid.abiHighBits).also {
                assertEquals(shape.interfaceIndex(iid), it)
            }

        val visible = listOf(primary, other, inspectable, unknownMarker)
        val shape = WinRTInspectableComObject.ManagedCcwShape.create(visible, listOf(agile), custom)
        assertEquals(2, shape.interfaceCount)
        assertEquals(visible.map { it.interfaceId }, shape.visibleInterfaceIds)
        assertEquals(index(shape, custom), index(shape, IID.IUnknown))
        assertEquals(index(shape, custom), index(shape, IID.IAgileObject))
        assertEquals(index(shape, secondary), index(shape, IID.IInspectable))
        assertNotEquals(index(shape, custom), index(shape, secondary))

        val onlyUnknown = WinRTInspectableComObject.ManagedCcwShape.create(listOf(primary), emptyList())
        assertEquals(-1, index(onlyUnknown, IID.IInspectable))
        assertEquals(-1, index(onlyUnknown, IID.IAgileObject))
        val withInspectable = WinRTInspectableComObject.ManagedCcwShape.create(listOf(primary), listOf(inspectable))
        assertEquals(2, withInspectable.interfaceCount)
        assertNotEquals(index(withInspectable, custom), index(withInspectable, IID.IInspectable))
    }

    @Test
    fun shared_type_vtables_initialize_only_the_owned_interface_records() {
        // CsWinRT ComputeVtables caches immutable IID/vtable data per type.
        // Instance initialization must leave that data and adjacent host fields intact.
        val iid = Guid("8C8DD861-00A8-4864-A7D9-8BD0521A2CF0")
        for (count in intArrayOf(0, 1, 3, 9)) {
            val vtables = LongArray(count) { 0x123456789000L + it * 0x100L }
            val shape = ManagedComQueryInterfaceTableShape(
                longArrayOf(iid.abiLowBits), longArrayOf(iid.abiHighBits), longArrayOf(0L), vtables,
            )
            assertEquals(RawAddress.Null, shape.sharedInterfaceVtablesPointer)
            shape.shareNativeEntries()
            val sharedVtables = shape.sharedInterfaceVtablesPointer
            shape.shareNativeEntries()
            assertEquals(sharedVtables, shape.sharedInterfaceVtablesPointer)
            val recordsSize = count * managedComInterfaceObjectSizeBytes
            allocateUninitializedBytesOwned(recordsSize + Long.SIZE_BYTES, Long.SIZE_BYTES.toLong()).use { storage ->
                var offset = 0L
                while (offset <= recordsSize) {
                    storage.writeInt64(offset, -1L)
                    offset += Long.SIZE_BYTES
                }
                val binding = RawAddress(0x23456789a000L)
                val counter = RawAddress(0x3456789ab000L)
                val table = RawAddress(0x456789abc000L)
                initializeManagedComInterfaceRecords(storage, sharedVtables, count, binding, counter, table)
                for (index in vtables.indices) {
                    val record = RawAddress(storage.pointer.value + index * managedComInterfaceObjectSizeBytes)
                    assertEquals(RawAddress(vtables[index]), PlatformAbi.readPointerAt(record, 0))
                    assertEquals(binding, PlatformAbi.readPointerAt(record, managedComInboundBindingSlot))
                    assertEquals(counter, PlatformAbi.readPointerAt(record, managedComReferenceCounterSlot))
                    assertEquals(table, PlatformAbi.readPointerAt(record, managedComQueryInterfaceTableSlot))
                    assertEquals(RawAddress(vtables[index]), PlatformAbi.readPointerAt(sharedVtables, index))
                }
                assertEquals(-1L, PlatformAbi.readInt64(RawAddress(storage.pointer.value + recordsSize)))
                assertEquals(iid.abiLowBits, PlatformAbi.readInt64(shape.sharedEntriesPointer))
            }
        }
    }

    @Test
    fun instance_table_initialization_overwrites_poisoned_storage() {
        // CsWinRT ComputeVtables shares type entries; the instance header must
        // initialize even absent forwarding, independently of allocator contents.
        val iid = Guid("8C8DD861-00A8-4864-A7D9-8BD0521A2CF1")
        val shape = ManagedComQueryInterfaceTableShape(
            longArrayOf(iid.abiLowBits), longArrayOf(iid.abiHighBits), longArrayOf(0L),
        )
        repeat(2) { shared ->
            if (shared == 1) shape.shareNativeEntries()
            val tableOffset = 4L * Long.SIZE_BYTES
            val size = tableOffset + shape.instanceStorageSizeBytes
            allocateUninitializedBytesOwned(size, 8L).use { allocation ->
                var offset = 0L
                while (offset < size) {
                    allocation.writeInt64(offset, -1L)
                    offset += Long.SIZE_BYTES
                }
                val table = writeManagedComQueryInterfaceTable(
                    allocation, tableOffset, shape, allocation.pointer, RawAddress.Null,
                )
                assertEquals(RawAddress(allocation.pointer.value + tableOffset), table)
                // The writer must not publish the table until all record fields are ready.
                assertEquals(-1L, PlatformAbi.readPointerAt(allocation.pointer, managedComQueryInterfaceTableSlot).value)
                assertEquals(1L, PlatformAbi.readInt64(table))
                assertEquals(RawAddress.Null, PlatformAbi.readPointerAt(table, managedComQueryInterfaceTableForwardTargetWord))
                assertEquals(allocation.pointer, PlatformAbi.readPointerAt(table, managedComQueryInterfaceTableObjectBaseWord))
                val entries = PlatformAbi.readPointerAt(table, managedComQueryInterfaceTableEntriesWord)
                assertEquals(iid, PlatformAbi.readGuid(entries))
                assertEquals(0L, PlatformAbi.readInt64(RawAddress(entries.value + 2L * Long.SIZE_BYTES)))
            }
        }
        winRTKeepAlive(shape)
    }

    @Test
    fun shared_type_entries_resolve_each_instance_and_survive_another_instances_release() {
        // CsWinRT 3 ComputeVtables shares ComInterfaceEntry metadata, while ComWrappers
        // resolves each instance's identity. Exercise the actual native QI stub on both targets.
        val firstId = Guid("8C8DD861-00A8-4864-A7D9-8BD0521A2CF1")
        val secondId = Guid("8C8DD861-00A8-4864-A7D9-8BD0521A2CF2")
        val definition = WinRTCcwDefinition(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(firstId, emptyList()),
                WinRTInspectableInterfaceDefinition(secondId, emptyList()),
            ),
            defaultInterfaceId = firstId,
        )
        fun host() = WinRTInspectableComObject(
            interfaceDefinitions = definition.interfaceDefinitions,
            defaultInterfaceId = firstId,
            shapeCacheKey = definition,
        )
        // A definition's first use keeps entries inline; subsequent uses share type storage.
        host().use { initial ->
            initial.createReference(firstId).use { reference ->
                val table = PlatformAbi.readPointerAt(reference.pointer.asRawAddress(), managedComQueryInterfaceTableSlot)
                assertEquals(
                    RawAddress(table.value + managedComQueryInterfaceTableHeaderWordCount * Long.SIZE_BYTES),
                    PlatformAbi.readPointerAt(table, managedComQueryInterfaceTableEntriesWord),
                )
            }
        }
        val first = host()
        val second = host()
        try {
            first.createReference(firstId).use { firstReference ->
                second.createReference(firstId).use { secondReference ->
                    fun table(reference: ComObjectReference): RawAddress = PlatformAbi.readPointerAt(
                        reference.pointer.asRawAddress(), managedComQueryInterfaceTableSlot,
                    )
                    val firstTable = table(firstReference)
                    val secondTable = table(secondReference)
                    assertNotEquals(firstTable, secondTable)
                    assertEquals(
                        PlatformAbi.readPointerAt(firstTable, managedComQueryInterfaceTableEntriesWord),
                        PlatformAbi.readPointerAt(secondTable, managedComQueryInterfaceTableEntriesWord),
                    )
                    for ((reference, owner) in listOf(firstReference to first, secondReference to second)) {
                        reference.queryInterface(secondId).getOrThrow().use { queried ->
                            assertEquals(owner.borrowCachedInterfacePointer(secondId), queried.pointer.asRawAddress())
                            queried.queryInterface(IID.IUnknown).getOrThrow().use { identity ->
                                assertEquals(reference.pointer, identity.pointer)
                            }
                        }
                        assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(reference.pointer.asRawAddress()))
                    }
                }
            }
            first.close()
            PlatformFinalization.drain()
            second.createReference(firstId).use { reference ->
                reference.queryInterface(secondId).getOrThrow().use { queried ->
                    assertEquals(second.borrowCachedInterfacePointer(secondId), queried.pointer.asRawAddress())
                }
                assertTrue(reference.queryInterface(Guid("8C8DD861-00A8-4864-A7D9-8BD0521A2CFF")).isFailure)
            }
        } finally {
            first.close()
            second.close()
        }
    }
}
