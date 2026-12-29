package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertFailsWith

class StaticRecipeEntryTest {
    @Test
    fun allTransportsResolveDirectlyToStaticEntries() {
        val factories = listOf(
            ::winRTCreateHResultRecipeThunk, ::winRTCreatePackedScalarResultRecipeThunk,
            ::winRTCreateScalarResultRecipeThunk, ::winRTCreateWideScalarResultRecipeThunk,
            ::winRTCreateReferenceScalarResultRecipeThunk,
        )
        factories.forEachIndexed { transport, create ->
            fun verify(n: Int, mask: Int) {
                val expected = RawAddress(recipeEntry(transport, n, mask))
                assertNotEquals(RawAddress.Null, expected)
                for (mix in 0..2) {
                    var kinds = 0L
                    repeat(n) { i ->
                        val kind = if (mask and (1 shl i) != 0) 3 else (i + mix) % 3
                        kinds = kinds or (kind.toLong() shl (i * 2))
                    }
                    assertEquals(expected, create(n, kinds))
                }
            }
            for (n in 0..20) {
                verify(n, 0)
                if (n <= 4) for (mask in 1 until (1 shl n)) verify(n, mask)
                else repeat(n) { verify(n, 1 shl it) }
            }
            assertFailsWith<IllegalArgumentException> { create(21, 0L) }
            assertFailsWith<IllegalArgumentException> { create(1, 4L) }
        }
    }
}
