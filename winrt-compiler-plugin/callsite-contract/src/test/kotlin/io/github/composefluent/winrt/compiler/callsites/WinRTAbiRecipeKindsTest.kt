package io.github.composefluent.winrt.compiler.callsites

import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteOwnership.BORROWED
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteOwnership.NONE
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteOwnership.OWNED
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteSlotDirection as Direction
import kotlin.test.Test
import kotlin.test.assertEquals

class WinRTAbiRecipeKindsTest {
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
