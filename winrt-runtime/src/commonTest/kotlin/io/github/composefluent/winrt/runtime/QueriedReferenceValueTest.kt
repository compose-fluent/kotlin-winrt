package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class QueriedReferenceValueTest {
    @Test
    fun property_codes_preserve_the_scalar_range_array_range_and_invalid_gaps() {
        for (type in PropertyType.entries) assertEquals(type, PropertyType.fromCode(type.code))
        for (code in listOf(Int.MIN_VALUE, -1, 0x15, 0x400, 0x415, Int.MAX_VALUE)) {
            assertEquals(HResult(TYPE_E_TYPEMISMATCH), assertFailsWith<WinRTInvalidCastException> {
                PropertyType.fromCode(code)
            }.hResult)
        }
    }

    @Test
    fun borrowed_property_reads_preserve_the_declared_carrier_and_reference_count() {
        if (!PlatformRuntime.isWindows) return
        // C++/WinRT IPropertyValue::Type selects the exact getter, including unsigned and floating-point widths.
        for (value in listOf<Any>(255.toUByte(), Short.MIN_VALUE, UShort.MAX_VALUE, Int.MIN_VALUE,
            UInt.MAX_VALUE, Long.MIN_VALUE, ULong.MAX_VALUE, -0.0f, Double.fromBits(0x7ff8000000000042L), 'Ω', true, "a\u0000b")) {
            createPropertyValueHost(value).use { host ->
                host.createReference(IID.IPropertyValue).use { reference ->
                    val pointer = reference.pointer.asRawAddress()
                    val before = WinRTInspectableComObject.tryProbeReferenceCount(pointer)
                    val actual = ValueBoxingInterop.readPropertyValue(pointer)
                    when (value) {
                        is Float -> assertEquals(value.toRawBits(), (actual as Float).toRawBits())
                        is Double -> assertEquals(value.toRawBits(), (actual as Double).toRawBits())
                        else -> assertEquals(value, actual)
                    }
                    assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                }
            }
        }
    }

    @Test
    fun property_read_preserves_type_getter_failures_and_nested_results() {
        if (!PlatformRuntime.isWindows) return
        // C++/WinRT IPropertyValue::Type and GetInt32 both check HRESULT and
        // hold independent out values on the caller's stack, including on reentry.
        var pointer = RawAddress.Null
        var code = PropertyType.Int32.code
        var typeResult = KnownHResults.S_OK
        var getterResult = KnownHResults.S_OK
        var getterCalls = 0
        var nested = false
        fun read() = ValueBoxingInterop.readPropertyValue(pointer)
        val methods = (6..PropertyType.Int32.getterSlot).map { slot ->
            WinRTInspectableMethodDefinition(signature = ComMethodSignature.of(ComAbiValueKind.Pointer)) { args ->
                val output = args[0] as RawAddress
                when (slot) {
                    6 -> {
                        PlatformAbi.writeInt32(output, code)
                        typeResult.value
                    }
                    PropertyType.Int32.getterSlot -> {
                        getterCalls++
                        PlatformAbi.writeInt32(output, if (nested) -7 else 42)
                        if (!nested && getterResult.isSuccess) {
                            nested = true
                            try {
                                assertEquals(-7, read())
                            } finally {
                                nested = false
                            }
                        }
                        getterResult.value
                    }
                    else -> error("Unexpected property getter slot $slot")
                }
            }
        }
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IPropertyValue, methods)),
            defaultInterfaceId = IID.IPropertyValue,
            runtimeClassName = "Tests.ReentrantProperty",
        ).use { host ->
            host.createReference(IID.IPropertyValue).use { reference ->
                pointer = reference.pointer.asRawAddress()
                val before = WinRTInspectableComObject.tryProbeReferenceCount(pointer)
                assertEquals(42, read())
                assertEquals(2, getterCalls)
                typeResult = KnownHResults.E_FAIL
                assertEquals(typeResult, assertFailsWith<WinRTRuntimeException> { read() }.hResult)
                assertEquals(2, getterCalls)
                typeResult = KnownHResults.S_OK
                getterResult = KnownHResults.E_NOINTERFACE
                assertEquals(getterResult, assertFailsWith<WinRTRuntimeException> { read() }.hResult)
                code = PropertyType.Empty.code
                assertNull(read())
                code = 0x400
                assertEquals(HResult(TYPE_E_TYPEMISMATCH), assertFailsWith<WinRTInvalidCastException> { read() }.hResult)
                assertEquals(3, getterCalls)
                assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            }
        }
    }

    // CsWinRT Runtime2 WindowsRuntimeValueTypeMarshaller.UnboxToManaged(value, iid):
    // get_Value transfers the output, and the temporary QI reference is always released.
    @Test
    fun queried_value_distinguishes_missing_interface_from_getter_failure() {
        if (!PlatformRuntime.isWindows) return
        var getterResult = KnownHResults.S_OK.value
        var reads = 0
        var disposals = 0
        intHost { output ->
            if (getterResult >= 0) PlatformAbi.writeInt32(output, 123)
            getterResult
        }.use { host ->
            host.createReference(IID.IInspectable).use { reference ->
                val pointer = reference.pointer.asRawAddress()
                val references = WinRTInspectableComObject.tryProbeReferenceCount(pointer)
                fun read(iid: Guid): Int? = WinRTReferenceProjection.tryReadQueriedValue(
                    pointer, iid, 4L, 4L,
                    readValue = {
                        assertEquals(references, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                        reads++
                        PlatformAbi.readInt32(it)
                    },
                    disposeValue = { disposals++ },
                )
                assertNull(read(IID.NullableString))
                assertEquals(0, reads)
                assertEquals(0, disposals)
                assertEquals(123, read(IID.NullableInt))
                for (failure in listOf(KnownHResults.E_NOINTERFACE, KnownHResults.E_FAIL)) {
                    getterResult = failure.value
                    assertEquals(failure, assertFailsWith<WinRTRuntimeException> { read(IID.NullableInt) }.hResult)
                    assertEquals(references, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                }
                assertEquals(1, reads)
                assertEquals(1, disposals)
            }
        }
    }

    @Test
    fun queried_value_callback_can_reenter_with_independent_abi_storage() {
        if (!PlatformRuntime.isWindows) return
        var pointer = RawAddress.Null
        var depth = 0
        intHost { output ->
            PlatformAbi.writeInt32(output, if (depth == 0) 123 else 42)
            if (depth == 0) {
                depth++
                try {
                    assertEquals(42, readInt(pointer))
                } finally {
                    depth--
                }
            }
            KnownHResults.S_OK.value
        }.use { host ->
            host.createReference(IID.IInspectable).use { reference ->
                pointer = reference.pointer.asRawAddress()
                val references = WinRTInspectableComObject.tryProbeReferenceCount(pointer)
                repeat(3) { assertEquals(123, readInt(pointer)) }
                assertEquals(references, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            }
        }
    }

    @Test
    fun closed_scalar_plan_preserves_optional_query_reentrancy_and_getter_errors() {
        if (!PlatformRuntime.isWindows) return
        val plan = checkNotNull(WinRTValueBoxing.resolveRuntimeClassProjectionPlan(WinRTReferenceTypeNames.boxedReference("Int32")))
        val missing = checkNotNull(WinRTValueBoxing.resolveRuntimeClassProjectionPlan(WinRTReferenceTypeNames.boxedReference("UInt32")))
        var pointer = RawAddress.Null
        var nested = false
        var failure = KnownHResults.S_OK
        intHost { output ->
            PlatformAbi.writeInt32(output, if (nested) 123 else Int.MIN_VALUE)
            if (!nested && failure == KnownHResults.S_OK) {
                nested = true
                try {
                    assertEquals(123, plan.project(pointer))
                } finally {
                    nested = false
                }
            }
            failure.value
        }.use { host ->
            host.createReference(IID.IInspectable).use { reference ->
                pointer = reference.pointer.asRawAddress()
                val references = WinRTInspectableComObject.tryProbeReferenceCount(pointer)
                assertNull(missing.project(pointer))
                assertEquals(Int.MIN_VALUE, plan.project(pointer))
                for (hr in listOf(KnownHResults.E_NOINTERFACE, KnownHResults.E_FAIL)) {
                    failure = hr
                    assertEquals(hr, assertFailsWith<WinRTRuntimeException> { plan.project(pointer) }.hResult)
                }
                assertEquals(references, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            }
        }
    }

    @Test
    fun queried_transferred_value_is_disposed_when_conversion_throws() {
        if (!PlatformRuntime.isWindows) return
        var disposals = 0
        createReferenceMarshalerHost(IID.NullableString, "transferred value").use { host ->
            host.createReference(IID.IInspectable).use { reference ->
                val pointer = reference.pointer.asRawAddress()
                val references = WinRTInspectableComObject.tryProbeReferenceCount(pointer)
                assertFailsWith<IllegalStateException> {
                    WinRTReferenceProjection.tryReadQueriedValue<Nothing>(
                        pointer, IID.NullableString, 8L, 8L,
                        readValue = { error("conversion failure") },
                        disposeValue = {
                            WinRTPlatformApi.windowsDeleteStringRaw(PlatformAbi.readPointer(it))
                            disposals++
                        },
                    )
                }
                assertEquals(1, disposals)
                assertEquals(references, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            }
        }
    }

    @Test
    fun transferring_an_existing_box_keeps_exactly_one_owned_reference_after_source_close() {
        // CsWinRT WindowsRuntimeObjectReferenceValue.GetThisPtr: the recipient owns one AddRef.
        if (!PlatformRuntime.isWindows) return
        createReferenceMarshalerHost(IID.NullableInt, 42).use { box ->
            box.createReference(IID.NullableInt).use { source ->
                val pointer = source.pointer.asRawAddress()
                fun count() = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                val baseline = count()
                val result = WinRTReferenceProjection.fromManaged(source, IID.NullableInt)
                try {
                    assertEquals(pointer, result)
                    assertEquals(baseline + 1u, count())
                    source.close()
                    assertEquals(baseline, count())
                    assertEquals(42, WinRTReferenceProjection.fromScalarAbi(result) { it.toInt() })
                } finally {
                    disposeComAbi(result)
                }
                assertEquals(baseline - 1u, count())
            }
        }
    }

    @Test
    fun setter_borrows_an_existing_reference_across_hresult_and_reentrant_close() {
        // CsWinRT WindowsRuntimeObjectReferenceValue: a synchronous in-argument retains its owner.
        if (!PlatformRuntime.isWindows) return
        createReferenceMarshalerHost(IID.NullableInt, 42).use { box ->
            box.createReference(IID.NullableInt).use { argument ->
                val pointer = argument.pointer.asRawAddress()
                fun count() = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                val baseline = count()
                var reply = KnownHResults.S_OK
                var closeInCall = false
                var during = 0u
                var received = RawAddress.Null
                val iid = Guid("15A01D0D-3AF7-43FB-A097-5BD67FD4D9D9")
                val setter = WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Pointer)) { args ->
                    received = args.single() as RawAddress
                    if (closeInCall) argument.close()
                    during = count()
                    reply.value
                }
                WinRTInspectableComObject(
                    interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, listOf(setter))),
                    defaultInterfaceId = iid, runtimeClassName = "Tests.ReferenceSetter",
                ).use { host ->
                    host.createReference(iid).use { receiver ->
                        fun set() = WinRTReferenceProjectionInterop.setReferenceValue(receiver, 6, argument, IID.NullableInt)
                        set()
                        assertEquals(pointer, received)
                        assertEquals(baseline, count())
                        reply = KnownHResults.E_FAIL
                        assertEquals(reply, assertFailsWith<WinRTRuntimeException> { set() }.hResult)
                        assertEquals(baseline, count())
                        reply = KnownHResults.S_OK
                        closeInCall = true
                        set()
                        assertEquals(baseline, during)
                        assertEquals(baseline - 1u, count())
                    }
                }
            }
        }
    }

    @Test
    fun transferred_array_getters_keep_their_out_values_across_reentry() {
        if (!PlatformRuntime.isWindows) return
        // C++/WinRT IReferenceArray<T>.Value passes an independent count and buffer per invocation.
        val iid = IID.IReferenceArrayOfInt32
        var pointer = RawAddress.Null
        var nested = false
        var fail = false
        val plan = checkNotNull(WinRTValueBoxing.resolveRuntimeClassProjectionPlan("Windows.Foundation.IReferenceArray`1<Int32>"))
        var owned = false
        var length = 3
        fun read(): List<*>? {
            if (!owned) return ValueBoxingInterop.readReferenceArrayValue(iid, pointer)?.toList()
            WinRTPlatformApi.addRefRaw(pointer)
            return (plan.projectOwnedOrReturnOnMiss(pointer) as Array<*>).toList()
        }
        val getter = WinRTInspectableMethodDefinition(
            signature = ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
        ) { args ->
            if (fail) return@WinRTInspectableMethodDefinition KnownHResults.E_FAIL.value
            val count = if (nested) 1 else length
            // A non-null, empty array is a successful projection, unlike a null buffer.
            val data = WinRTPlatformApi.coTaskMemAllocRaw(4L * count.coerceAtLeast(1))
            for (index in 0 until count) PlatformAbi.writeInt32(PlatformAbi.slice(data, index * 4L, 4L), count + index)
            PlatformAbi.writeInt32(args[0] as RawAddress, count)
            PlatformAbi.writePointer(args[1] as RawAddress, data)
            if (!nested) {
                nested = true
                try {
                    assertEquals(listOf(1), read())
                } finally {
                    nested = false
                }
            }
            KnownHResults.S_OK.value
        }
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(interfaceId = iid, methods = listOf(getter))),
            defaultInterfaceId = iid,
            runtimeClassName = "Tests.TransferredArray",
        ).use { host ->
            host.createReference(iid).use { reference ->
                pointer = reference.pointer.asRawAddress()
                assertEquals(listOf(3, 4, 5), read())
                fail = true
                assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { read() }.hResult)
                owned = true
                fail = false
                val base = host.currentReferenceCount()
                for (size in listOf(0, 4, 16, 17, 257)) {
                    length = size
                    assertEquals(List<Any?>(size) { size + it }, read())
                    assertEquals(base, host.currentReferenceCount())
                }
                fail = true
                assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { read() }.hResult)
                assertEquals(base, host.currentReferenceCount())
            }
        }
    }

    @Test
    fun scalar_array_projection_distinguishes_a_missing_interface_from_a_failed_getter() {
        if (!PlatformRuntime.isWindows) return
        // C++/WinRT unbox_value<com_array<T>> queries the closed interface and
        // takes ownership of the array returned by Value().
        val name = "Windows.Foundation.IReferenceArray`1<Int32>"
        val plan = checkNotNull(WinRTValueBoxing.resolveRuntimeClassProjectionPlan(name))
        val iid = IID.IReferenceArrayOfInt32
        var hr = KnownHResults.S_OK
        var returnNullArray = false
        var values = intArrayOf(1729)
        val getter = WinRTInspectableMethodDefinition(
            ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
        ) { args ->
            if (returnNullArray) {
                PlatformAbi.writeInt32(args[0] as RawAddress, 0)
                PlatformAbi.writePointer(args[1] as RawAddress, PlatformAbi.nullPointer)
            } else if (hr == KnownHResults.S_OK) {
                val data = WinRTPlatformApi.coTaskMemAllocRaw(4L * values.size)
                values.forEachIndexed { i, value -> PlatformAbi.writeInt32(PlatformAbi.slice(data, i * 4L, 4L), value) }
                PlatformAbi.writeInt32(args[0] as RawAddress, values.size)
                PlatformAbi.writePointer(args[1] as RawAddress, data)
            }
            hr.value
        }
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(getter)))).use { host ->
            host.createPrimaryReference().use { source ->
                val raw = source.pointer.asRawAddress()
                val count = host.currentReferenceCount()
                assertEquals(listOf(1729), (plan.project(raw) as Array<*>).toList())
                assertEquals(count, host.currentReferenceCount())
                WinRTPlatformApi.addRefRaw(raw)
                assertEquals(listOf(1729), (plan.projectOwnedOrReturnOnMiss(raw) as Array<*>).toList())
                assertEquals(count, host.currentReferenceCount())
                @Suppress("UNCHECKED_CAST")
                fun readOwned(): Array<Any?> {
                    WinRTPlatformApi.addRefRaw(raw)
                    return plan.projectOwnedOrReturnOnMiss(raw) as Array<Any?>
                }
                // Only an immutable integer may be shared. Neither a consumer's
                // mutation nor a later producer write can alter another result.
                val first = readOwned()
                first[0] = null
                for (next in listOf(1729, Int.MIN_VALUE, -129, -128, 0, 127, 128, Int.MAX_VALUE, 1729)) {
                    values[0] = next
                    val previous = readOwned()
                    assertEquals(next, previous.single())
                    assertEquals(next, readOwned().single())
                    assertNull(first.single())
                    assertEquals(count, host.currentReferenceCount())
                }
                // The first zero pair has no predecessor. Preserve both signed lanes on
                // a repeated word, the odd tail and independent ownership of the slots.
                values = intArrayOf(0, 0, Int.MIN_VALUE, Int.MAX_VALUE, Int.MIN_VALUE, Int.MAX_VALUE, -129)
                @Suppress("UNCHECKED_CAST")
                val repeated = plan.project(raw) as Array<Any?>
                assertEquals(values.toList(), repeated.toList())
                repeated[2] = null
                assertEquals(Int.MIN_VALUE, repeated[4])
                assertEquals(values.toList(), readOwned().toList())
                assertEquals(count, host.currentReferenceCount())

                hr = KnownHResults.E_NOINTERFACE
                assertEquals(hr, assertFailsWith<WinRTRuntimeException> { plan.project(raw) }.hResult)
                assertEquals(count, host.currentReferenceCount())
                WinRTPlatformApi.addRefRaw(raw)
                assertEquals(hr, assertFailsWith<WinRTRuntimeException> { plan.projectOwnedOrReturnOnMiss(raw) }.hResult)
                assertEquals(count, host.currentReferenceCount())
                hr = KnownHResults.S_OK
                returnNullArray = true
                assertNull(plan.projectOwnedOrReturnOnMiss(raw))
                assertEquals(count, host.currentReferenceCount())
            }
        }
        intHost { KnownHResults.S_OK.value }.use { host ->
            host.createPrimaryReference().use { source ->
                val count = host.currentReferenceCount()
                assertNull(plan.project(source.pointer.asRawAddress()))
                assertNull(plan.projectOwnedOrReturnOnMiss(source.pointer.asRawAddress()))
                assertEquals(count, host.currentReferenceCount())
            }
        }
    }

    private fun readInt(pointer: RawAddress): Int? = WinRTReferenceProjection.tryReadQueriedValue(
        pointer, IID.NullableInt, 4L, 4L,
        readValue = { PlatformAbi.readInt32(it) },
        disposeValue = {},
    )

    private fun intHost(getter: (RawAddress) -> Int): WinRTInspectableComObject = WinRTInspectableComObject(
        interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(
            interfaceId = IID.NullableInt,
            methods = listOf(WinRTInspectableMethodDefinition(
                signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
            ) { arguments -> getter(arguments.single() as RawAddress) }),
        )),
        defaultInterfaceId = IID.NullableInt,
        runtimeClassName = "Tests.QueriedReferenceValue",
    )
}
