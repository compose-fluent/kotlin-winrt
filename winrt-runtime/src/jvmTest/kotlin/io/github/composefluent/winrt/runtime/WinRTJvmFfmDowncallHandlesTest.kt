package io.github.composefluent.winrt.runtime

import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class WinRTJvmFfmDowncallHandlesTest {
    @Test
    fun isolated_and_legacy_factories_expose_the_same_raw_word_carriers() {
        val expected = MethodType.methodType(
            Int::class.java, MemorySegment::class.java, Long::class.java, Int::class.java, Long::class.java,
        )
        val isolated = WinRTJvmFfmDowncallHandles.Words.createExactHResultWordHandle(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG)
        val legacy = WinRTJvmFfmDowncallHandles.createExactHResultWordHandle(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG)
        assertEquals(expected, isolated.type())
        assertEquals(expected, legacy.type())
    }

    @Test
    fun fixed_hresult_downcall_handles_are_stable_and_shape_specific() {
        val first = WinRTJvmFfmDowncallHandles.hResultInt32Address
        val second = WinRTJvmFfmDowncallHandles.hResultInt32Address
        val different = WinRTJvmFfmDowncallHandles.hResultAddressAddress

        assertSame(first, second)
        assertNotSame(first, different)
    }
}
