package io.github.composefluent.winrt.benchmarks

import benchmarkcomponent.ClassWithFastAbiDerived
import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTObjectDisposedException
import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FastAbiBaseLifetimeTest {
    @Test
    fun cached_base_keeps_its_own_reference_after_the_derived_reference_closes() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val cold = ClassWithFastAbiDerived()
            cold.nativeObject.close()
            assertFailsWith<WinRTObjectDisposedException> { cold.defaultIntProperty }

            val warm = ClassWithFastAbiDerived()
            try {
                assertEquals(1, warm.defaultIntProperty)
            } finally {
                warm.nativeObject.close()
            }
            assertFailsWith<WinRTObjectDisposedException> { warm.derivedDefaultIntProperty }
            assertEquals(1, warm.defaultIntProperty)
        }
    }
}
