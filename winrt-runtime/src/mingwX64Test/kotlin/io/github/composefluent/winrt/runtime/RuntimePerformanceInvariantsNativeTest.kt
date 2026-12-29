package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals

class RuntimePerformanceInvariantsNativeTest {
    @Test
    fun initialOwnersPerShard() {
        assertEquals(512, INITIAL_OWNERS_PER_SHARD)
    }
}
