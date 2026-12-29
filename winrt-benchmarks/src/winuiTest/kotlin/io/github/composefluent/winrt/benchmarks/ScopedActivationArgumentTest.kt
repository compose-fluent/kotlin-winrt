package io.github.composefluent.winrt.benchmarks

import benchmarkcomponent.ClassWithMarshalingRoutines
import benchmarkcomponent.ClassWithMultipleInterfaces
import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTObjectDisposedException
import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic
import io.github.composefluent.winrt.runtime.WinRTRuntimeException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import windows.foundation.Uri

class ScopedActivationArgumentTest {
    @Test
    fun retained_value_has_one_canonical_projection() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val target = ClassWithMultipleInterfaces()
            try {
                target.defaultObjectProperty = ClassWithMultipleInterfaces()
                val value = target.defaultObjectProperty as ClassWithMultipleInterfaces
                try {
                    assertSame(value, target.defaultObjectProperty)
                    value.nativeObject
                    assertSame(value, target.defaultObjectProperty)
                } finally {
                    value.nativeObject.close()
                }
            } finally {
                target.nativeObject.close()
            }
        }
    }

    @Test
    fun invalid_factory_input_precedes_receiver_lease() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val target = ClassWithMarshalingRoutines()
            target.nativeObject.close()
            val expected = assertFailsWith<WinRTRuntimeException> { Uri("invalid") }
            val failure = assertFailsWith<WinRTRuntimeException> { target.newUri = Uri("invalid") }
            assertEquals(expected.hResult, failure.hResult)
            assertEquals(expected::class, failure::class)
            assertFailsWith<WinRTObjectDisposedException> { target.newUri = Uri("https://example.org/") }
        }
    }
}
