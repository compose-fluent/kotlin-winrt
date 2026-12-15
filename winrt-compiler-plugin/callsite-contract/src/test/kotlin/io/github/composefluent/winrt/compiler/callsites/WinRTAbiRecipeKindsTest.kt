package io.github.composefluent.winrt.compiler.callsites

import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteAbiCarrier.ADDRESS
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteAbiCarrier.INT32
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteOwnership.BORROWED
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteOwnership.NONE
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteOwnership.OWNED
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteRecipeKind as Kind
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteSlotDirection as Direction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WinRTAbiRecipeKindsTest {
    @Test
    fun resource_queries_visit_only_storage_used_by_the_recipe() {
        val unused = { error("accessed unrelated storage") }
        for (kind in listOf(Kind.HSTRING, Kind.COM_REFERENCE, Kind.ARRAY)) {
            assertTrue(kind.requiresNativeOwnership(unused, unused, unused))
        }
        for (kind in listOf(Kind.VALUE, Kind.GUID)) {
            assertFalse(kind.requiresNativeOwnership(unused, unused, unused))
        }
        for (kind in listOf(Kind.ENUM, Kind.PROJECTION)) {
            assertTrue(kind.requiresNativeOwnership({ true }, unused, unused))
            assertFalse(kind.requiresNativeOwnership({ false }, unused, unused))
        }
        assertTrue(Kind.STRUCT.requiresNativeOwnership(unused, { true }, unused))
        assertTrue(Kind.STRUCT.requiresNativeOwnership(unused, { false }, { true }))
        assertFalse(Kind.STRUCT.requiresNativeOwnership(unused, { false }, { false }))
    }

    @Test
    fun multi_carrier_storage_keeps_the_kotlin_shape_independent_from_address_count() {
        val storage = listOf(INT32, ADDRESS)
        val oneAddress = listOf(ADDRESS)
        val twoAddresses = listOf(ADDRESS, ADDRESS)
        val expected = mapOf(
            Direction.IN to Triple(storage, 1, false),
            Direction.REF to Triple(oneAddress, 1, false),
            Direction.OUT to Triple(twoAddresses, 1, false),
            Direction.CALLER_OUT to Triple(oneAddress, 0, false),
            Direction.PASS_ARRAY to Triple(storage, 1, false),
            Direction.FILL_ARRAY to Triple(storage, 1, false),
            Direction.RECEIVE_ARRAY to Triple(twoAddresses, 0, true),
            Direction.RETURN to Triple(twoAddresses, 0, true),
        )
        assertEquals(Direction.entries.toSet(), expected.keys)
        for ((direction, shape) in expected) {
            val (carriers, parameters, result) = shape
            assertEquals(carriers, direction.abiCarriers(storage), direction.name)
            assertEquals(parameters, direction.functionParameterCount, direction.name)
            assertEquals(result, direction.isProjectedResult, direction.name)
        }
    }

    @Test
    fun slot_ownership_by_direction_and_resource_presence() {
        val expected = mapOf(
            Direction.IN to BORROWED,
            Direction.REF to OWNED,
            Direction.OUT to OWNED,
            Direction.CALLER_OUT to OWNED,
            Direction.PASS_ARRAY to BORROWED,
            Direction.FILL_ARRAY to OWNED,
            Direction.RECEIVE_ARRAY to OWNED,
            Direction.RETURN to OWNED,
        )
        assertEquals(Direction.entries.toSet(), expected.keys)
        for ((direction, ownership) in expected) {
            assertEquals(NONE, direction.ownership(false), direction.name)
            assertEquals(ownership, direction.ownership(true), direction.name)
        }
    }
}
