@file:OptIn(kotlin.native.concurrent.ObsoleteWorkersApi::class)
@file:Suppress("DEPRECATION")

package io.github.composefluent.winrt.runtime

import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class NativeManagedComHostLayoutTest {
    // CsWinRT ComputeVtables shares immutable type entries. ComWrappers still
    // establishes a fresh identity/target/count for every dispatch instance.
    @Test
    fun reused_prepared_storage_replaces_targets_across_entry_promotion_and_shape_changes() {
        val first = definition("ac8f13fe-ef2a-4658-8c0f-a6aa46b77201")
        val second = definition("ac8f13fe-ef2a-4658-8c0f-a6aa46b77202")
        var previous: WinRTInspectableComObject? = null
        var address = RawAddress.Null
        for (shape in listOf(first, first, first, second, second, first, first)) {
            val target = Any()
            host(shape, target).use { current ->
                val pointer = current.borrowCachedInterfacePointer(shape.defaultInterfaceId)
                if (address != RawAddress.Null) assertEquals(address, pointer)
                address = pointer
                previous?.let {
                    assertEquals(0, it.state.currentReferenceCount())
                    assertEquals(RawAddress.Null, it.tryAcquireReference(it.primaryInterfaceId))
                }
                assertEquals(1, current.state.currentReferenceCount())
                assertSame(target, winRTProjectionInboundManagedValue(pointer.value))
                current.createReference(shape.defaultInterfaceId).use { reference ->
                    reference.queryInterface(shape.defaultInterfaceId).getOrThrow().close()
                    val other = if (shape === first) second else first
                    assertNull(reference.tryQueryInterface(other.defaultInterfaceId))
                }
                previous = current
            }
        }
    }

    @Test
    fun reused_records_follow_numeric_payload_offset_and_authoritative_qi_policy() {
        val definition = definition("ac8f13fe-ef2a-4658-8c0f-a6aa46b77203")
        try {
            var address = RawAddress.Null
            for ((payload, trace) in listOf(true to false, true to false, false to false, false to true, true to true, true to false)) {
                FeatureSwitches.overrideForTests(FeatureSwitches.TraceCcwPropertyName, trace)
                host(definition, Any(), payload).use { current ->
                    val pointer = current.borrowCachedInterfacePointer(definition.defaultInterfaceId)
                    if (address != RawAddress.Null) assertEquals(address, pointer)
                    address = pointer
                    val table = PlatformAbi.readPointerAt(pointer, managedComQueryInterfaceTableSlot)
                    assertEquals(current.numericPayloadAddress().value + if (payload) Long.SIZE_BYTES else 0, table.value)
                    val header = PlatformAbi.readInt64(table)
                    assertEquals(if (trace) 0L else 1L, header ushr Int.SIZE_BITS)
                    if (payload) PlatformAbi.writeInt64(current.numericPayloadAddress(), 0x123456789abcdefL)
                    current.createReference(definition.defaultInterfaceId).use { reference ->
                        reference.queryInterface(definition.defaultInterfaceId).getOrThrow().close()
                    }
                    if (payload) assertEquals(0x123456789abcdefL, PlatformAbi.readInt64(current.numericPayloadAddress()))
                    assertEquals(1, current.state.currentReferenceCount())
                }
            }
        } finally {
            FeatureSwitches.overrideForTests(FeatureSwitches.TraceCcwPropertyName, null)
        }
    }

    @Test
    fun forwarding_and_uncached_shapes_cannot_leave_a_stale_table_in_reused_storage() {
        val outerDefinition = definition("ac8f13fe-ef2a-4658-8c0f-a6aa46b77204")
        val innerDefinition = definition("ac8f13fe-ef2a-4658-8c0f-a6aa46b77205")
        host(innerDefinition, Any()).use { inner ->
            inner.createReference(innerDefinition.defaultInterfaceId).use { innerReference ->
                repeat(2) { host(outerDefinition, Any()).close() }
                val outer = host(outerDefinition, Any())
                val pointer = outer.borrowCachedInterfacePointer(outerDefinition.defaultInterfaceId)
                val fixedTable = PlatformAbi.readPointerAt(pointer, managedComQueryInterfaceTableSlot)
                try {
                    outer.setQueryInterfaceForwardTarget(innerReference)
                    assertNotEquals(fixedTable, PlatformAbi.readPointerAt(pointer, managedComQueryInterfaceTableSlot))
                    outer.createReference(outerDefinition.defaultInterfaceId).use { reference ->
                        reference.queryInterface(innerDefinition.defaultInterfaceId).getOrThrow().close()
                    }
                } finally {
                    outer.close()
                }
                host(outerDefinition, Any()).use { replacement ->
                    assertEquals(pointer, replacement.borrowCachedInterfacePointer(outerDefinition.defaultInterfaceId))
                    assertEquals(fixedTable, PlatformAbi.readPointerAt(pointer, managedComQueryInterfaceTableSlot))
                    replacement.createReference(outerDefinition.defaultInterfaceId).use { reference ->
                        assertNull(reference.tryQueryInterface(innerDefinition.defaultInterfaceId))
                    }
                }
                // An uncached shape may overwrite the same bytes without leaving
                // a reusable shape identity. The subsequent prepared host must reset them.
                WinRTInspectableComObject(
                    interfaceDefinitions = innerDefinition.interfaceDefinitions,
                    defaultInterfaceId = innerDefinition.defaultInterfaceId,
                ).use { temporary ->
                    assertEquals(pointer, temporary.borrowCachedInterfacePointer(innerDefinition.defaultInterfaceId))
                }
                host(outerDefinition, Any()).use { replacement ->
                    assertEquals(pointer, replacement.borrowCachedInterfacePointer(outerDefinition.defaultInterfaceId))
                    replacement.createReference(outerDefinition.defaultInterfaceId).use { reference ->
                        assertNull(reference.tryQueryInterface(innerDefinition.defaultInterfaceId))
                        reference.queryInterface(outerDefinition.defaultInterfaceId).getOrThrow().close()
                    }
                }
            }
        }
    }

    @Test
    fun near_cache_limit_layout_survives_promotion_and_reuse() {
        // 126 records plus the counter and shared header occupy 4072 bytes.
        // The first inline table is too large to cache; only the promoted layout fits.
        val interfaces = List(126) { index ->
            WinRTInspectableInterfaceDefinition(
                Guid("ac8f13fe-ef2a-4658-8c0f-" + index.toString(16).padStart(12, '0')),
                emptyList(),
            )
        }
        val definition = WinRTCcwDefinition(interfaces, interfaces.first().interfaceId)
        host(definition, Any()).close()
        var address = RawAddress.Null
        repeat(3) {
            host(definition, Any()).use { current ->
                val pointer = current.borrowCachedInterfacePointer(definition.defaultInterfaceId)
                if (address != RawAddress.Null) assertEquals(address, pointer)
                address = pointer
                val table = PlatformAbi.readPointerAt(pointer, managedComQueryInterfaceTableSlot)
                assertEquals(4040L, table.value - pointer.value)
                current.createReference(definition.defaultInterfaceId).use { reference ->
                    reference.queryInterface(interfaces.last().interfaceId).getOrThrow().use { last ->
                        assertEquals(4000L, last.pointer.asRawAddress().value - pointer.value)
                    }
                }
            }
        }
    }

    @Test
    fun final_release_on_another_thread_reuses_only_layout_not_its_previous_binding() {
        val definition = definition("ac8f13fe-ef2a-4658-8c0f-a6aa46b77206")
        repeat(2) { host(definition, Any()).close() }
        val previous = host(definition, Any())
        val pointer = previous.borrowCachedInterfacePointer(definition.defaultInterfaceId)
        val worker = Worker.start()
        try {
            worker.execute(TransferMode.SAFE, { Triple(definition, previous, pointer) }) { (shape, old, address) ->
                old.close()
                val target = Any()
                host(shape, target).use { replacement ->
                    assertEquals(address, replacement.borrowCachedInterfacePointer(shape.defaultInterfaceId))
                    assertSame(target, winRTProjectionInboundManagedValue(address.value))
                    assertEquals(0, old.state.currentReferenceCount())
                    assertEquals(1, replacement.state.currentReferenceCount())
                }
            }.result
        } finally {
            worker.requestTermination().result
            previous.close()
        }
    }
}

private fun definition(id: String): WinRTCcwDefinition {
    val interfaceId = Guid(id)
    return WinRTCcwDefinition(
        listOf(WinRTInspectableInterfaceDefinition(interfaceId, emptyList())), interfaceId,
    )
}

private fun host(
    definition: WinRTCcwDefinition,
    target: Any,
    payload: Boolean = false,
): WinRTInspectableComObject = WinRTInspectableComObject(
    interfaceDefinitions = definition.interfaceDefinitions,
    defaultInterfaceId = definition.defaultInterfaceId,
    managedValue = target,
    shapeCacheKey = definition,
    reserveNumericPayload = payload,
)
