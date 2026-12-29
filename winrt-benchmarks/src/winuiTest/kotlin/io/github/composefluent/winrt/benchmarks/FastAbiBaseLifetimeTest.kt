package io.github.composefluent.winrt.benchmarks

import benchmarkcomponent.ClassWithFastAbi
import benchmarkcomponent.ClassWithFastAbiDerived
import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTObjectDisposedException
import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FastAbiBaseLifetimeTest {
    @Test
    fun default_and_nondefault_slots_share_the_same_lifetime() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val instance = ClassWithFastAbi()
            try {
                assertEquals(1, instance.defaultIntProperty)
                assertEquals(2, instance.nonDefaultIntProperty)
            } finally {
                instance.nativeObject.close()
            }
            assertFailsWith<WinRTObjectDisposedException> { instance.nonDefaultIntProperty }
            assertFailsWith<WinRTObjectDisposedException> { instance.defaultIntProperty }
        }
    }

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
            assertFailsWith<WinRTObjectDisposedException> { warm.derivedNonDefaultIntProperty }
            assertEquals(1, warm.defaultIntProperty)
            assertEquals(2, warm.nonDefaultIntProperty)
        }
    }
}
