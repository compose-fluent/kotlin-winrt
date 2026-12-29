package io.github.composefluent.winrt.benchmarks

import benchmarkcomponent.ClassWithFastAbi
import benchmarkcomponent.ClassWithFastAbiDerived
import benchmarkcomponent.ClassWithMarshalingRoutines
import benchmarkcomponent.ClassWithMultipleInterfaces
import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTObjectDisposedException
import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class ProjectionConsumptionTest {
    @Test
    fun temporary_commands_size_on_owning_sta_and_remote_caller() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            createNonAgileObjectPerf().use { worker ->
                worker.constructNonAgileObject()
                worker.constructAndQueryNonAgileObject()
            }
        }
    }

    @Test
    fun exact_construction_and_escaping_receivers() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val escaped = ClassWithMultipleInterfaces()
            try {
                assertEquals(escaped.defaultIntProperty, ClassWithMultipleInterfaces().defaultIntProperty)
                assertEquals(escaped.intProperty, ClassWithMultipleInterfaces().intProperty)
                escaped.defaultStringProperty = "Hello"
                assertEquals("Hello", escaped.defaultStringProperty)
                val other = ClassWithMultipleInterfaces()
                try {
                    escaped.defaultObjectProperty = other
                    assertSame(other, escaped.defaultObjectProperty)
                } finally {
                    other.nativeObject.close()
                }
            } finally {
                escaped.nativeObject.close()
            }
            assertFailsWith<WinRTObjectDisposedException> { escaped.defaultIntProperty }
            assertEquals(1, ClassWithFastAbi().defaultIntProperty)
            assertEquals(1, ClassWithFastAbiDerived().defaultIntProperty)
        }
    }

    @Test
    fun system_scalar_and_array_casts_match_escaping_results() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val instance = ClassWithMarshalingRoutines()
            try {
                val scalar = instance.existingTypeErasedNullableObject
                val array = instance.existingTypeErasedArrayObject
                repeat(4) {
                    assertEquals(scalar, instance.existingTypeErasedNullableObject as Int)
                    assertEquals((array as Array<*>).toList(), (instance.existingTypeErasedArrayObject as Array<*>).toList())
                    assertFailsWith<ClassCastException> { instance.existingTypeErasedNullableObject as String }
                }
            } finally {
                instance.nativeObject.close()
            }
        }
    }
}
