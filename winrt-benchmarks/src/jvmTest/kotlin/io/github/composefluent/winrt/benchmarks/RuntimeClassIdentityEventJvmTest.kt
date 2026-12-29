@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.benchmarks

import benchmarkcomponent.ClassWithMarshalingRoutines
import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic
import io.github.composefluent.winrt.runtime.WinRTPlatformApi
import io.github.composefluent.winrt.runtime.acquireNativeStructScratchFrame
import io.github.composefluent.winrt.runtime.propertyRead
import io.github.composefluent.winrt.runtime.winRTReadOwnedInterfaceGetter
import kotlin.test.assertEquals
import kotlin.test.Test
import kotlin.test.assertSame
import windows.foundation.EventHandler

class RuntimeClassIdentityEventJvmTest {
    @Test
    fun sealed_calls_borrow_default_slots_and_preserve_identity_before_inspection() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val owner = benchmarkcomponent.ClassWithMultipleInterfaces()
            val argument = benchmarkcomponent.ClassWithMultipleInterfaces()
            val routines = ClassWithMarshalingRoutines()
            val uri = windows.foundation.Uri("https://example.org/")
            try {
                owner.defaultObjectProperty = argument
                assertSame(argument, owner.defaultObjectProperty)
                routines.newUri = uri
                val wrapped = checkNotNull(routines.newWrappedClassObject)
                try {
                    wrapped.defaultIntProperty = 42
                    val observed = wrapped.defaultIntProperty
                    for (value in listOf(owner, argument, routines, uri, wrapped)) {
                        kotlin.test.assertFalse(value.hasMaterializedNativeObject, value.javaClass.name)
                    }
                    // The benchmark component need not store setter inputs. Compare
                    // with the same getter through the explicit reference ABI.
                    assertEquals(io.github.composefluent.winrt.runtime.WinRTProjectionIntrinsic.getInt32(
                        wrapped.nativeObject, 6,
                    ), observed)
                } finally {
                    wrapped.nativeObject.close()
                }
            } finally {
                owner.nativeObject.close()
                argument.nativeObject.close()
                routines.nativeObject.close()
                uri.nativeObject.close()
            }
        }
    }

    @Test
    fun existing_nullable_hits_the_direct_table_after_projection() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val instance = ClassWithMarshalingRoutines()
            instance.nativeObject.use { owner ->
                val expected = instance.existingTypeErasedNullableObject
                acquireNativeStructScratchFrame(16, 8).use { frame ->
                    // IClassWithMarshalingRoutines.get_ExistingTypeErasedNullableObject
                    val raw = winRTReadOwnedInterfaceGetter(owner, 16)
                    val hit = propertyRead(raw, -5, 4, frame.pointer)
                    if (hit <= 0) WinRTPlatformApi.releaseRaw(raw)
                    assertEquals(4, hit)
                    assertEquals(expected, frame.readInt32Carrier())
                }
            }
        }
    }

    @Test
    fun native_event_sender_reuses_the_activated_runtime_class_wrapper() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val instance = ClassWithMarshalingRoutines()
            var sender: Any? = null
            val handler: EventHandler<Int> = { value, _ -> sender = value }

            try {
                instance.intPropertyChanged += handler
                kotlin.test.assertFalse(instance.hasMaterializedNativeObject)
                instance.raiseIntChanged()
                instance.intPropertyChanged -= handler
                assertSame(instance, sender)
                kotlin.test.assertFalse(instance.hasMaterializedNativeObject)
            } finally {
                instance.nativeObject.close()
            }
        }
    }
}
