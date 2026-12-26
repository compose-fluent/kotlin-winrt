package io.github.composefluent.winrt.benchmarks

import benchmarkcomponent.ClassWithMarshalingRoutines
import benchmarkcomponent.ProvideInt
import io.github.composefluent.winrt.runtime.IWinRTObject
import io.github.composefluent.winrt.runtime.MarshalDelegate
import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTObjectDisposedException
import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class NativeDelegateProjectionTest {
    @Test
    fun held_delegate_survives_reentry_and_closed_hit_is_replaced() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val component = ClassWithMarshalingRoutines()
            try {
                val held = assertNotNull(component.existingIntDelegate)
                val reference = assertIs<IWinRTObject>(held).nativeObject
                try {
                    component.callForInt(ProvideInt {
                        assertSame(held, component.existingIntDelegate)
                        component.callForInt(held)
                        component.intProperty + 1
                    })
                    assertEquals(5, component.intProperty)
                    assertSame(held, component.existingIntDelegate)
                } finally {
                    reference.close()
                }
                assertFailsWith<WinRTObjectDisposedException> { component.callForInt(held) }
                val replacement = assertNotNull(component.existingIntDelegate)
                try {
                    assertNotSame(held, replacement)
                    assertSame(replacement, component.existingIntDelegate)
                    component.callForInt(replacement)
                    assertEquals(4, component.intProperty)
                } finally {
                    assertIs<IWinRTObject>(replacement).nativeObject.close()
                }
            } finally {
                component.nativeObject.close()
            }
        }
    }

    // CsWinRT 3 write_delegate_comwrappers_callback binds typed invocation to the RCW reference;
    // WindowsRuntimeDelegateMarshaller independently retains that reference when passing it out.
    @Test
    fun native_delegate_preserves_identity_and_independent_abi_ownership() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val component = ClassWithMarshalingRoutines()
            try {
                val projected = assertNotNull(component.existingIntDelegate)
                val reference = assertIs<IWinRTObject>(projected).nativeObject
                try {
                    assertEquals(4, projected())
                    assertSame(projected, component.existingIntDelegate)
                    val ownedPointer = MarshalDelegate.fromProjected(projected)
                    try {
                        assertEquals(reference.pointer.value, ownedPointer.value)
                        reference.close()
                        assertFailsWith<WinRTObjectDisposedException> { projected() }

                        assertNotNull(MarshalDelegate.fromAbi(ownedPointer, ProvideInt.Metadata.DESCRIPTOR)).use {
                            assertEquals(4, it.invoke(emptyList()))
                        }
                    } finally {
                        MarshalDelegate.disposeAbi(ownedPointer, ProvideInt.Metadata.DESCRIPTOR)
                    }
                } finally {
                    reference.close()
                }
            } finally {
                (component as IWinRTObject).nativeObject.close()
            }
        }
    }

    // C++/WinRT consume/implements_delegate: a fresh capture has one initial native owner.
    @Test
    fun fresh_delegate_call_preserves_reentry_failure_and_existing_delegate_ownership() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val component = ClassWithMarshalingRoutines()
            try {
                val throughInterface: benchmarkcomponent.IClassWithMarshalingRoutines = component
                val throughReference = component::callForInt
                var calls = 0
                val callback = ProvideInt { ++calls }
                component.callForInt(callback)
                assertEquals(1, component.intProperty)
                throughInterface.callForInt(callback)
                assertEquals(2, component.intProperty)
                throughReference(callback)
                assertEquals(3, component.intProperty)
                component.callForInt(ProvideInt {
                    throughInterface.callForInt(callback)
                    component.intProperty + 10
                })
                assertEquals(14, component.intProperty)
                val failureMessage = "callback failure"
                kotlin.test.assertFails {
                    component.callForInt(ProvideInt { error(failureMessage) })
                }
                var receiverEvaluations = 0
                fun receiver(): ClassWithMarshalingRoutines {
                    receiverEvaluations++
                    return component
                }
                receiver().callForInt(ProvideInt { 40 + receiverEvaluations })
                assertEquals(1, receiverEvaluations)
                assertEquals(41, component.intProperty)
                component.callForInt(callback)
                assertEquals(5, component.intProperty)
                val native = assertNotNull(component.newIntDelegate)
                try {
                    throughReference(native)
                    assertEquals(native(), component.intProperty)
                } finally {
                    (native as IWinRTObject).nativeObject.close()
                }
            } finally {
                (component as IWinRTObject).nativeObject.close()
            }
        }
    }
}
