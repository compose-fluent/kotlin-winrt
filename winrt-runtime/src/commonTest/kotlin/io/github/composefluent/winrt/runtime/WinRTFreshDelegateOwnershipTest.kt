package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

class WinRTFreshDelegateOwnershipTest {
    // C++/WinRT implements_delegate: the initial owner can release while a native
    // consumer retains the capture. Kotlin also preserves managed round-trip identity.
    @Test
    fun first_publication_is_visible_before_reentrant_marshaling_and_survives_retention() {
        val target = FreshCapture(37)
        val host = MarshalDelegate.acquireFreshCallReference(target)
        val primary = MarshalDelegate.localCallReferenceAbi(host)
        assertSame(host, target.cachedDelegateCcw)
        val retained = MarshalDelegate.fromProjected(target)
        assertEquals(primary, retained)
        MarshalDelegate.disposeLocalCallReference(host)
        try {
            assertSame(host, target.cachedDelegateCcw)
            MarshalDelegate.fromBorrowedAbi(retained, FreshCapture.descriptor)!!.use { reference ->
                assertEquals(37, reference.invoke(emptyList()))
                target.fail = true
                assertFails { reference.invoke(emptyList()) }
                target.fail = false
                assertEquals(37, reference.invoke(emptyList()))
            }
        } finally {
            MarshalDelegate.disposeAbi(retained, FreshCapture.descriptor)
        }
        assertNull(target.cachedDelegateCcw)
        val next = MarshalDelegate.fromProjected(target)
        try {
            MarshalDelegate.fromBorrowedAbi(next, FreshCapture.descriptor)!!.use {
                assertEquals(37, it.invoke(emptyList()))
            }
        } finally {
            MarshalDelegate.disposeAbi(next, FreshCapture.descriptor)
        }
        assertNull(target.cachedDelegateCcw)
    }

    // C++/WinRT invokes a parameterless scalar delegate with one typed stack out slot.
    @Test
    fun parameterless_scalar_results_preserve_bits_and_parameterized_calls() {
        val cases = listOf(
            WinRTDelegateValueKind.BOOLEAN to true, WinRTDelegateValueKind.INT8 to (-91).toByte(),
            WinRTDelegateValueKind.UINT8 to 253u.toUByte(), WinRTDelegateValueKind.INT16 to (-31001).toShort(),
            WinRTDelegateValueKind.UINT16 to 65534u.toUShort(), WinRTDelegateValueKind.INT32 to Int.MIN_VALUE,
            WinRTDelegateValueKind.UINT32 to 0xfe123456u, WinRTDelegateValueKind.INT64 to Long.MIN_VALUE,
            WinRTDelegateValueKind.UINT64 to 0xfedcba9876543210uL, WinRTDelegateValueKind.CHAR16 to '\uabcd',
            WinRTDelegateValueKind.FLOAT to Float.fromBits(0x7fc12345),
            WinRTDelegateValueKind.DOUBLE to Double.fromBits(0x8000000000000000uL.toLong()),
        )
        for ((kind, value) in cases) {
            for (parameters in listOf(emptyList(), listOf(WinRTDelegateValueKind.INT32))) {
                val id = Guid.fromAbiWords(FreshCapture.descriptor.interfaceId.abiLowBits, (kind.ordinal * 2 + parameters.size).toLong())
                val descriptor = WinRTDelegateDescriptor(id, parameters, kind)
                val input = if (parameters.isEmpty()) emptyList() else listOf(-17)
                WinRTDelegateBridge.createDelegate(descriptor) { arguments ->
                    assertEquals(input, arguments)
                    value
                }.use { handle ->
                    handle.createReference().use { reference ->
                        val result = reference.invoke(input)
                        when (value) {
                            is Float -> assertEquals(value.toRawBits(), (result as Float).toRawBits())
                            is Double -> assertEquals(value.toRawBits(), (result as Double).toRawBits())
                            else -> assertEquals<Any?>(value, result)
                        }
                        assertFails { reference.invoke(listOf(0, 0)) }
                    }
                }
            }
        }
    }

    @Test
    fun rejected_argument_owner_is_released_before_the_registered_prefix() {
        val order = StringBuilder()
        val first = IllegalStateException("first")
        val rejected = IllegalStateException("rejected")
        val arguments = EncodedDelegateArguments(1, scoped = true)
        val failure = assertFailsWith<IndexOutOfBoundsException> {
            arguments.use {
                it += AutoCloseable {
                    order.append('a')
                    throw first
                }
                it += AutoCloseable {
                    order.append('b')
                    throw rejected
                }
            }
        }
        arguments.close()
        assertEquals("ba", order.toString())
        assertEquals(listOf(rejected, first), failure.suppressedExceptions)
    }

    @Test
    fun argument_failure_releases_earlier_owned_structs_in_reverse_order() {
        val disposed = mutableListOf<Int>()
        val cleanupFailure = IllegalStateException("second argument cleanup")
        val adapter = object : NativeStructAdapter<Int> {
            override val layout = NativeStructLayout.sequential(NativeScalarFieldSpec("value", NativeStructScalarKind.INT32))
            override fun read(source: RawAddress) = PlatformAbi.readInt32(source)
            override fun write(value: Int, destination: RawAddress) = PlatformAbi.writeInt32(destination, value)
            override fun disposeAbi(source: RawAddress) {
                val value = read(source)
                disposed += value
                if (value == 22) throw cleanupFailure
            }
        }
        val descriptor = WinRTDelegateDescriptor(
            Guid("C0CD8C57-40D8-4311-99B5-197AE2B7DB61"),
            listOf(WinRTDelegateValueKind.STRUCT, WinRTDelegateValueKind.STRUCT, WinRTDelegateValueKind.INT32),
            parameterStructAdapters = listOf(adapter, adapter, null),
        )
        var calls = 0
        WinRTDelegateBridge.createDelegate(descriptor) {
            calls++
            throw WinRTAccessDeniedException("denied", KnownHResults.E_ACCESSDENIED)
        }.use { handle ->
            handle.createReference().use { reference ->
                val bad = listOf(11, 22, "invalid Int32")
                for (call in listOf<() -> Unit>(
                    { reference.invoke(bad) },
                    { WinRTDelegateAbiMarshaller.encodeArgumentsLease(descriptor, bad).close() },
                )) {
                    val failure = assertFails { call() }
                    assertEquals(listOf(22, 11), disposed)
                    assertSame(cleanupFailure, failure.suppressedExceptions.single())
                    disposed.clear()
                }
                assertEquals(0, calls)
                assertEquals(KnownHResults.E_ACCESSDENIED, reference.invokeAbi(listOf(11, 23, 7)))
                assertEquals(listOf(23, 11), disposed)
                disposed.clear()
                val denied = assertFailsWith<WinRTAccessDeniedException> { reference.invoke(listOf(11, 22, 7)) }
                assertEquals(listOf(22, 11), disposed)
                assertSame(cleanupFailure, denied.suppressedExceptions.single())
            }
        }
        assertEquals(2, calls)
    }

    @Test
    fun prepared_delegate_call_round_trips_register_structs_and_floating_arguments() {
        // C++/WinRT invokes a typed vtable slot. Win64 places the first small struct in
        // an integer register and these two floating parameters in XMM and stack slots.
        val adapter = object : NativeStructAdapter<Int> {
            override val layout = NativeStructLayout.sequential(NativeScalarFieldSpec("value", NativeStructScalarKind.INT32))
            override fun read(source: RawAddress) = PlatformAbi.readInt32(source)
            override fun write(value: Int, destination: RawAddress) = PlatformAbi.writeInt32(destination, value)
        }
        val descriptor = WinRTDelegateDescriptor(
            Guid("D78B5DBA-9360-4112-A87B-84ED40DD1289"),
            listOf(WinRTDelegateValueKind.STRUCT, WinRTDelegateValueKind.FLOAT, WinRTDelegateValueKind.DOUBLE,
                WinRTDelegateValueKind.INT32, WinRTDelegateValueKind.FLOAT),
            WinRTDelegateValueKind.INT32,
            parameterStructAdapters = listOf(adapter, null, null, null, null),
        )
        val arguments = listOf(0x81234567u.toInt(), Float.fromBits(0x7fc12345), Double.fromBits(Long.MIN_VALUE), -29, 0.125f)
        WinRTDelegateBridge.createDelegate(descriptor) { values ->
            assertEquals(arguments[0], values[0])
            assertEquals(0x7fc12345, (values[1] as Float).toRawBits())
            assertEquals(Long.MIN_VALUE, (values[2] as Double).toRawBits())
            assertEquals(-29, values[3])
            assertEquals(0.125f, values[4])
            197
        }.use { handle ->
            handle.createReference().use { reference ->
                repeat(2) { assertEquals(197, reference.invoke(arguments)) }
            }
        }
    }

    private class FreshCapture(private val value: Int) :
        WinRTManagedDelegateStorage(), WinRTProjectedDelegate, (List<Any?>) -> Any? {
        var fail = false
        override val delegateCcwFactory get() = factory
        override fun createWinRTDelegateHandle() = factory.create(this)
        override fun invoke(arguments: List<Any?>): Any? {
            check(!fail) { "capture failure" }
            return value
        }
        companion object {
            val descriptor = WinRTDelegateDescriptor(
                interfaceId = Guid("72654b29-f7cb-405b-a080-7821e29191e7"),
                parameterKinds = emptyList(), returnKind = WinRTDelegateValueKind.INT32,
            )
            val factory = WinRTDelegateFactory(descriptor)
        }
    }
}
