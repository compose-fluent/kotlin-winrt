package io.github.composefluent.winrt.benchmarks

import benchmarkcomponent.ClassWithMarshalingRoutines
import benchmarkcomponent.ProvideInt
import io.github.composefluent.winrt.runtime.IWinRTObject
import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTDelegateReference
import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class NativePrimitiveCaptureProjectionTest {
    @Test
    fun transferred_and_observed_handles_keep_their_values_and_independent_ownership() {
        // C++/WinRT delegate copies keep their capture alive after the temporary
        // owner is destroyed. Exercise both generated transfer forms and aliasing.
        fun transfer(seed: Int): WinRTDelegateReference {
            val owner = ProvideInt { seed }.createWinRTDelegateHandle()
            val reference = owner.createReference()
            owner.close()
            return reference
        }
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            for (seed in intArrayOf(Int.MIN_VALUE, -13, 0, Int.MAX_VALUE)) {
                transfer(seed).use { assertEquals(seed, it.invoke(emptyList())) }
                val scoped = ProvideInt { seed }.createWinRTDelegateHandle().use { handle -> handle.createReference() }
                scoped.use { assertEquals(seed, it.invoke(emptyList())) }
                val box = intArrayOf(seed)
                val managed = ProvideInt { box[0] }.createWinRTDelegateHandle().use { handle -> handle.createReference() }
                box[0] = seed.inv()
                managed.use { assertEquals(seed.inv(), it.invoke(emptyList())) }
                val observed = ProvideInt { seed }.createWinRTDelegateHandle()
                val first = observed.createReference()
                val second = observed.createReference()
                observed.close()
                first.use { a -> second.use { b ->
                    assertEquals(a.pointer, b.pointer)
                    a.close()
                    assertEquals(seed, b.invoke(emptyList()))
                } }
            }
        }
    }

    // C++/WinRT's concrete capture copies immutable values exactly. The Kotlin
    // compiler packs only ownership-free ABI values, retaining the generic SAM otherwise.
    @Test
    fun primitive_capture_bits_and_fallbacks_survive_the_real_native_callback() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val component = ClassWithMarshalingRoutines()
            try {
                for (seed in intArrayOf(Int.MIN_VALUE, -157, 0, 41, Int.MAX_VALUE)) {
                    val first = seed
                    val second = seed xor 0x12345678
                    component.callForInt(ProvideInt { first xor second })
                    assertEquals(first xor second, component.intProperty)
                    val small = seed.toByte()
                    val unsigned = seed.toUByte()
                    val short = seed.toShort()
                    val char = (seed and 65535).toChar()
                    component.callForInt(ProvideInt { small.toInt() + unsigned.toInt() + short.toInt() + char.code })
                    assertEquals(small.toInt() + unsigned.toInt() + short.toInt() + char.code, component.intProperty)
                    val flag = seed < 0
                    component.callForInt(ProvideInt { if (flag) first else second }) // 72 bits: normal SAM.
                    assertEquals(if (flag) first else second, component.intProperty)
                    component.callForInt(ProvideInt { if (flag) 17 else 23 })
                    assertEquals(if (flag) 17 else 23, component.intProperty)
                    val wide = Long.MIN_VALUE + seed.toLong()
                    component.callForInt(ProvideInt { wide.toInt() xor (wide ushr 32).toInt() })
                    assertEquals(wide.toInt() xor (wide ushr 32).toInt(), component.intProperty)
                    val unsignedWide = wide.toULong()
                    component.callForInt(ProvideInt { unsignedWide.toInt() xor (unsignedWide shr 32).toInt() })
                    assertEquals(unsignedWide.toInt() xor (unsignedWide shr 32).toInt(), component.intProperty)
                    val float = Float.fromBits(0xffc12345u.toInt())
                    component.callForInt(ProvideInt { float.toRawBits() })
                    assertEquals(float.toRawBits(), component.intProperty)
                    val double = Double.fromBits(Long.MIN_VALUE)
                    component.callForInt(ProvideInt { (double.toRawBits() ushr 32).toInt() })
                    assertEquals(Int.MIN_VALUE, component.intProperty)
                    val localValue = seed
                    fun readLocal() = localValue
                    component.callForInt(ProvideInt { readLocal() })
                    assertEquals(seed, component.intProperty)
                    class LocalCapture { fun read() = localValue }
                    component.callForInt(ProvideInt { LocalCapture().read() })
                    assertEquals(seed, component.intProperty)
                    var mutable = seed
                    component.callForInt(ProvideInt { ++mutable })
                    assertEquals(mutable, component.intProperty)
                    val nullable: Int? = seed
                    component.callForInt(ProvideInt { nullable ?: 0 })
                    assertEquals(seed, component.intProperty)
                }
                val failureCode = 193
                assertFails { component.callForInt(ProvideInt { error(failureCode.toString()) }) }
                val afterFailure = 271
                component.callForInt(ProvideInt { afterFailure })
                assertEquals(afterFailure, component.intProperty)
            } finally {
                (component as IWinRTObject).nativeObject.close()
            }
        }
    }
}
