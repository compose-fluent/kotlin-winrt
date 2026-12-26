package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ValueBoxingTest {
    @Test
    fun built_in_boxing_resolves_one_codec_per_descriptor_on_demand() {
        val descriptors = BuiltInValueTypes.descriptors
        val before = descriptors.map { it.builtInAdapter }
        for (type in PropertyType.entries) ValueBoxingInterop.fixedPropertyScalarReader(type)
        for (descriptor in descriptors) {
            assertSame(descriptor, BuiltInValueTypes.byClass[descriptor.projectedClass])
            assertSame(descriptor, BuiltInValueTypes.byNullableIid[requireNotNull(descriptor.nullableInterfaceId)])
            assertSame(descriptor, BuiltInValueTypes.byArrayIid[requireNotNull(descriptor.referenceArrayInterfaceId)])
            descriptor.propertyType?.let { assertSame(descriptor, BuiltInValueTypes.scalarProperty(it)) }
            descriptor.propertyTypeArray?.let { assertSame(descriptor, BuiltInValueTypes.arrayProperty(it)) }
        }
        for ((index, descriptor) in descriptors.withIndex()) {
            assertSame(before[index], descriptor.builtInAdapter)
            val adapter = assertNotNull(ValueBoxingInterop.adapterForReferenceInterface(requireNotNull(descriptor.nullableInterfaceId)))
            assertSame(descriptor, adapter.descriptor)
            assertSame(adapter, descriptor.builtInAdapter)
            assertSame(adapter, ValueBoxingInterop.adapterForReferenceArrayInterface(requireNotNull(descriptor.referenceArrayInterfaceId)))
            descriptor.propertyType?.let {
                assertSame(adapter, ValueBoxingInterop.adapterForPropertyType(it))
                val reader = ValueBoxingInterop.fixedPropertyScalarReader(it)
                assertSame(adapter.queriedScalarReader, reader)
                if (reader != null) assertEquals(descriptor.projectedClass, reader.fromBits(0L)::class)
            }
            descriptor.propertyTypeArray?.let { assertSame(adapter, ValueBoxingInterop.adapterForPropertyTypeArray(it)) }
        }
    }

    @OptIn(ExperimentalUnsignedTypes::class)
    @Test
    fun primitive_property_and_reference_arrays_preserve_their_exact_abi_values() {
        // IReferenceArray<T>.Value and the matching IPropertyValue getter both transfer
        // a contiguous com_array to the caller. Signed Int8 has only the reference getter.
        val cases = listOf(
            IID.IReferenceArrayOfSByte to byteArrayOf(-128, 0, 127),
            IID.IReferenceArrayOfByte to ubyteArrayOf(0u, 128u, 255u),
            IID.IReferenceArrayOfInt16 to shortArrayOf(Short.MIN_VALUE, 0, Short.MAX_VALUE),
            IID.IReferenceArrayOfUInt16 to ushortArrayOf(0u, 32768u, 65535u),
            IID.IReferenceArrayOfInt32 to intArrayOf(Int.MIN_VALUE, 0, Int.MAX_VALUE),
            IID.IReferenceArrayOfUInt32 to uintArrayOf(0u, UInt.MAX_VALUE),
            IID.IReferenceArrayOfInt64 to longArrayOf(Long.MIN_VALUE, 0, Long.MAX_VALUE),
            IID.IReferenceArrayOfUInt64 to ulongArrayOf(0u, ULong.MAX_VALUE),
            IID.IReferenceArrayOfSingle to floatArrayOf(-0.0f, Float.fromBits(0x7fc01234)),
            IID.IReferenceArrayOfDouble to doubleArrayOf(-0.0, Double.fromBits(0x7ff8000000001234L)),
            IID.IReferenceArrayOfChar to charArrayOf('\u0000', '\ud800', '\uffff'),
            IID.IReferenceArrayOfBoolean to booleanArrayOf(true, false, true),
        )
        PlatformAbi.confinedScope().use { scope ->
            val count = PlatformAbi.allocateInt32Slot(scope)
            val slot = PlatformAbi.allocatePointerSlot(scope)
            for ((iid, value) in cases) {
                val expected = checkNotNull(ValueBoxingMetadata.normalizedManagedArrayElements(value))
                val adapter = checkNotNull(ValueBoxingInterop.adapterForReferenceArrayInterface(iid))
                fun checkOutput() {
                    val data = PlatformAbi.readPointer(slot)
                    try {
                        assertEquals(expected.size, PlatformAbi.readInt32(count))
                        val read = checkNotNull(adapter.readOwnedArray(expected.size, data))
                        for (i in expected.indices) {
                            when (val element = expected[i]) {
                                is Float -> assertEquals(element.toRawBits(), (read[i] as Float).toRawBits())
                                is Double -> assertEquals(element.toRawBits(), (read[i] as Double).toRawBits())
                                else -> assertEquals(element, read[i])
                            }
                        }
                    } finally {
                        WinRTPlatformApi.coTaskMemFreeRaw(data)
                    }
                }
                ValueBoxingInterop.writeReferenceArrayValue(iid, value, count, slot)
                checkOutput()
                adapter.propertyTypeArray?.let { type ->
                    ValueBoxingInterop.writePropertyValueArray(type, value, count, slot)
                    checkOutput()
                }
            }
        }
    }

    @Test
    fun a_reference_array_definition_keeps_its_initial_primitive_snapshot() {
        val iid = IID.IReferenceArrayOfInt64
        val input = longArrayOf(Long.MIN_VALUE, 314159L)
        val definition = ValueBoxingInterop.createReferenceArrayInterfaceDefinition(iid, input)
        input[0] = 42L
        WinRTInspectableComObject(listOf(definition), defaultInterfaceId = iid).use { host ->
            host.createReference(iid).use { reference ->
                val first = checkNotNull(ValueBoxingInterop.readReferenceArrayValue(iid, reference.pointer.asRawAddress()))
                assertEquals(Long.MIN_VALUE, first[0])
                first[0] = 7L
                val second = checkNotNull(ValueBoxingInterop.readReferenceArrayValue(iid, reference.pointer.asRawAddress()))
                assertEquals(listOf(Long.MIN_VALUE, 314159L), second.toList())
            }
        }
    }

    @Test
    fun typed_unboxing_probes_preserve_misses_success_and_disposed_reference_errors() {
        // CsWinRT Runtime2 WindowsRuntimeObjectReference.Helpers.cs: TryAs returns
        // false for an absent interface, but does not swallow ObjectDisposedException.
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(ValueBoxingInterop.createReferenceInterfaceDefinition(IID.NullableInt, 99)),
            defaultInterfaceId = IID.NullableInt,
            runtimeClassName = "Tests.BoxedInt",
        )
        try {
            host.createReference(IID.IInspectable).use { reference ->
                val inspectable = reference.asInspectable()
                inspectable.use {
                    assertNull(WinRTValueBoxing.tryProjectInspectableAsType(it, String::class))
                    assertEquals(99, WinRTValueBoxing.tryProjectInspectableAsType(it, Int::class))
                    // The compatibility scan may encounter several absent IReference<T>
                    // interfaces before it finds the supported one.
                    assertEquals(99, WinRTValueBoxing.tryProjectInspectableReference(it))
                }
                assertFailsWith<WinRTObjectDisposedException> {
                    WinRTValueBoxing.tryProjectInspectableAsType(inspectable, Int::class)
                }
            }
        } finally {
            host.close()
        }
    }

    @Test
    fun transferred_boxed_arrays_can_be_released_by_a_foreign_abi_consumer() {
        // CsWinRT Marshalers.DisposeAbiArray releases HSTRING elements and then
        // calls Marshal.FreeCoTaskMem, with no Kotlin allocation registry involved.
        val adapter = checkNotNull(ValueBoxingInterop.adapterForReferenceArrayInterface(IID.IReferenceArrayOfString))
        for (values in listOf(emptyArray<String>(), arrayOf("alpha", "\u6c49\u5b57\u0000tail"))) {
            val data = adapter.createTransferredArray(values)
            try {
                repeat(values.size) { index ->
                    val hstring = PlatformAbi.readPointerAt(data, index)
                    assertEquals(values[index], NativeStringMarshaller.fromAbi(hstring))
                    WinRTPlatformApi.windowsDeleteStringRaw(hstring)
                }
            } finally {
                WinRTPlatformApi.coTaskMemFreeRaw(data)
            }
        }
    }

    @Test
    fun packed_signed_unsigned_and_float_arrays_share_their_word_layout() {
        // C++/WinRT com_array owns contiguous ABI elements. Kotlin exposes an
        // independent boxed array and preserves the original projection of each word.
        val words = intArrayOf(Int.MIN_VALUE, -129, -128, 0, 127, 128, 0x7fc01234, Int.MAX_VALUE)
        PlatformAbi.confinedScope().use { scope ->
            for (stride in listOf(4L, 8L)) {
                val data = PlatformAbi.allocateBytes(scope, words.size * stride)
                for (i in words.indices) PlatformAbi.writeInt32(PlatformAbi.slice(data, i * stride, 4L), words[i])
                val signed = WinRTScalarReaders.int32.readArray(words.size, data, stride)
                val unsigned = WinRTScalarReaders.uint32.readArray(words.size, data, stride)
                val floats = WinRTScalarReaders.float32.readArray(words.size, data, stride)
                PlatformAbi.writeInt32(data, 17)
                for (i in words.indices) {
                    assertEquals(words[i], signed[i])
                    assertEquals(words[i].toUInt(), unsigned[i])
                    assertEquals(words[i], (floats[i] as Float).toRawBits())
                }
                assertEquals(0, WinRTScalarReaders.int32.readArray(0, data, stride).size)
            }
        }
    }

    @Test
    fun unsigned_byte_readers_preserve_all_abi_values_and_return_independent_arrays() {
        if (!PlatformRuntime.isWindows) return
        // Windows.Foundation.IPropertyValue.GetUInt8Array transfers a fresh array.
        // Its elements also use the UInt8 reader for IReference and delegate returns.
        val reader = WinRTScalarReaders.uint8
        PlatformAbi.confinedScope().use { scope ->
            val data = PlatformAbi.allocateBytes(scope, 256L)
            for (i in 0..255) PlatformAbi.writeInt8(PlatformAbi.slice(data, i.toLong(), 1), i.toByte())

            // Check every table entry once. Scalar conversions share the table and have no stride.
            val all = reader.readArray(256, data, 1L)
            assertEquals((0..255).map { it.toUByte() }, all.toList())
            for (i in intArrayOf(0, 127, 128, 255)) {
                assertEquals(i.toUByte(), reader.read(PlatformAbi.slice(data, i.toLong(), 1)))
                assertEquals(i.toUByte(), reader.fromBits(i.toByte().toLong()))
                assertEquals(i.toUByte(), reader.fromArgument(i.toByte()))
            }

            val acrossSignBit = PlatformAbi.slice(data, 126L, 6L)
            for (stride in 1L..2L) {
                val first = reader.readArray(3, acrossSignBit, stride)
                val second = reader.readArray(3, acrossSignBit, stride)
                first.fill(null)
                assertEquals(List(3) { (126 + it * stride).toUByte() }, second.toList())
            }
        }
    }

    @Test
    fun int_array_getters_transfer_independent_buffers_and_preserve_numeric_coercion() {
        if (!PlatformRuntime.isWindows) return
        // C++/WinRT unbox_value<com_array<int32_t>> takes ownership of the getter's output.
        PlatformAbi.confinedScope().use { scope ->
            val count = PlatformAbi.allocateInt32Slot(scope)
            val data = PlatformAbi.allocatePointerSlot(scope)
            fun withOutput(size: Int, write: () -> Unit, read: (RawAddress) -> Unit) {
                write()
                val pointer = PlatformAbi.readPointer(data)
                try {
                    assertEquals(size, PlatformAbi.readInt32(count))
                    assertTrue(!PlatformAbi.isNull(pointer))
                    read(pointer)
                } finally {
                    WinRTPlatformApi.coTaskMemFreeRaw(pointer)
                }
            }
            val values = intArrayOf(Int.MIN_VALUE, -1, 0, Int.MAX_VALUE)
            fun reference() = ValueBoxingInterop.writeReferenceArrayValue(IID.IReferenceArrayOfInt32, values, count, data)
            fun property(source: Any) = ValueBoxingInterop.writePropertyValueArray(PropertyType.Int32Array, source, count, data)
            withOutput(values.size, ::reference) { first ->
                values[0] = 19
                withOutput(values.size, { property(values) }) { second ->
                    assertEquals(Int.MIN_VALUE, PlatformAbi.readInt32(first))
                    for (index in values.indices) {
                        val element = PlatformAbi.slice(second, index * 4L, 4L)
                        assertEquals(values[index], PlatformAbi.readInt32(element))
                    }
                }
            }
            withOutput(0, { property(intArrayOf()) }) {}
            withOutput(1, { property(shortArrayOf(-42)) }) { assertEquals(-42, PlatformAbi.readInt32(it)) }
        }
    }

    @Test
    fun failed_array_coercion_releases_already_transferred_elements() {
        // WindowsRuntimeManagedValueTypeArrayMarshaller.ConvertToUnmanaged unwinds
        // ownership from the earlier elements when a later conversion fails.
        val released = mutableListOf<Int>()
        val adapter = directValueAdapter(
            WinRTValueTypeMetadata(Int::class, null, null, null, null), NativeAbiLayout.INT32,
            exactUnbox = { it as Int },
            propertyValueCoerce = { (it as String).toInt() },
            readOwnedValue = { PlatformAbi.readInt32(it) },
            writeTransferredValue = { value, p -> PlatformAbi.writeInt32(p, value) },
            disposeTransferredValue = { p -> PlatformAbi.readInt32(p).takeIf { it != 0 }?.let(released::add) },
        )
        assertFailsWith<NumberFormatException> { adapter.createCoercedArray(arrayOf("17", null, "bad", "41")) }
        assertEquals(listOf(17), released)
    }

    @Test
    fun property_value_getters_validate_out_parameters_before_writing() {
        if (!PlatformRuntime.isWindows) return
        // IPropertyValueVftbl: IPropertyValue has one scalar out word or two array out words.
        // Both the shared CCW definition and the per-instance definition expose that same ABI.
        fun check(host: WinRTInspectableComObject, expected: Int) = host.use {
            host.createReference(IID.IPropertyValue).use { property ->
                PlatformAbi.confinedScope().use { scope ->
                    val out = PlatformAbi.allocateInt32Slot(scope)
                    val data = PlatformAbi.allocatePointerSlot(scope)
                    val pointer = property.pointer
                    assertEquals(KnownHResults.E_POINTER.value, ComVtableInvoker.invokeArgs(pointer, 6, RawAddress.Null))
                    WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(pointer, 11, out)) // GetInt32
                    assertEquals(expected, PlatformAbi.readInt32(out))
                    PlatformAbi.writeInt32(out, -1)
                    assertEquals(KnownHResults.E_POINTER.value, ComVtableInvoker.invokeArgs(pointer, 29, out, RawAddress.Null))
                    assertEquals(-1, PlatformAbi.readInt32(out))
                    PlatformAbi.writePointer(data, out)
                    assertEquals(KnownHResults.E_POINTER.value, ComVtableInvoker.invokeArgs(pointer, 29, RawAddress.Null, data))
                    assertEquals(out, PlatformAbi.readPointer(data))
                }
            }
        }
        check(createPropertyValueHost(42), 42)
        check(WinRTInspectableComObject(
            interfaceDefinitions = listOf(createPropertyValueInterfaceDefinition(43)),
            defaultInterfaceId = IID.IPropertyValue,
        ), 43)
    }

    @Test
    fun exact_numeric_property_getters_preserve_unsigned_and_float_bits() {
        if (!PlatformRuntime.isWindows) return
        // CsWinRT's exact PropertyValue getter transfers the declared value unchanged.
        PlatformAbi.confinedScope().use { scope ->
            val out = PlatformAbi.allocateBytes(scope, 8, 8)
            fun read(value: Any, slot: Int) = createPropertyValueHost(value).use { host ->
                host.createReference(IID.IPropertyValue).use { property ->
                    WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(property.pointer, slot, out))
                }
            }
            read(ULong.MAX_VALUE, 14) // GetUInt64
            assertEquals(-1L, PlatformAbi.readInt64(out))
            read(Float.fromBits(0x7fc12345), 15) // GetSingle
            assertEquals(0x7fc12345, PlatformAbi.readInt32(out))
            read(-0.0, 16) // GetDouble
            assertEquals(Long.MIN_VALUE, PlatformAbi.readInt64(out))
            read(31415.toShort(), 11) // cross-type GetInt32 still goes through numeric conversion
            assertEquals(31415, PlatformAbi.readInt32(out))
        }
    }

    @Test
    fun reference_and_property_getters_share_only_an_exact_native_word() {
        if (!PlatformRuntime.isWindows) return
        // IReference<Int32> and IPropertyValue.GetInt32 have the same out width.
        // Warming the exact layout must not install its entry on a mismatched instance.
        PlatformAbi.confinedScope().use { scope ->
            val out = PlatformAbi.allocateBytes(scope, 8, 8)
            fun check(value: Any, expected: Int) {
                createReferenceMarshalerHost(IID.NullableInt, value, includePropertyValueInterface = true).use { host ->
                    host.createReference(IID.IPropertyValue).use { property ->
                        PlatformAbi.writeInt64(out, -1L)
                        WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(property.pointer, 11, out))
                        assertEquals(expected, PlatformAbi.readInt32(out))
                        assertEquals(-1, PlatformAbi.readInt32(PlatformAbi.slice(out, 4, 4)))
                        WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(property.pointer, 13, out))
                        assertEquals(expected.toLong(), PlatformAbi.readInt64(out))
                    }
                }
            }
            check(123456, 123456)
            check(654321L, 654321)
            check(-123456, -123456)
        }
    }

    @Test
    fun property_read_holds_one_owner_across_reentrant_close_and_balances_failed_queries() {
        if (!PlatformRuntime.isWindows) return
        // As in the CsWinRT object reference marshaler, an owned QI result lasts until
        // the synchronous ABI read finishes, even when the first getter reenters Dispose.
        var cleanups = 0
        lateinit var owner: IUnknownReference
        val def = createPropertyValueInterfaceDefinition(87654)
        val methods = def.methods.toMutableList()
        methods[0] = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args: List<Any?> ->
            owner.close()
            PlatformAbi.writeInt32(args[0] as RawAddress, PropertyType.Int32.code)
            KnownHResults.S_OK.value
        }
        val host = WinRTInspectableComObject(listOf(def.copy(methods = methods)), defaultInterfaceId = IID.IPropertyValue,
            cleanupAction = { cleanups++ })
        val pointer = try { host.createReference(IID.IPropertyValue).useAndGetRef() } finally { host.close() }
        owner = IUnknownReference(pointer.asRawComPtr(), IID.IPropertyValue)
        owner.use { assertEquals(87654, WinRTPropertyValueProjection.tryFromBorrowedAbi(it.pointer.asRawAddress())) }
        assertEquals(1, cleanups)

        val bad = def.methods.toMutableList()
        bad[PropertyType.Int32.getterSlot - 6] = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { _: List<Any?> -> KnownHResults.E_FAIL.value }
        WinRTInspectableComObject(listOf(def.copy(methods = bad)), defaultInterfaceId = IID.IPropertyValue).use { value ->
            value.createReference(IID.IPropertyValue).use { property ->
                val p = property.pointer.asRawAddress()
                val count = assertNotNull(WinRTInspectableComObject.tryProbeReferenceCount(p))
                kotlin.test.assertFails { WinRTPropertyValueProjection.tryFromBorrowedAbi(p) }
                assertEquals(count, WinRTInspectableComObject.tryProbeReferenceCount(p))
            }
        }
        val privateIid = Guid("742aa3d7-b787-440c-a99f-04d82a514885")
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(privateIid, emptyList())), defaultInterfaceId = privateIid).use { value ->
            value.createReference(privateIid).use { unknown ->
                val p = unknown.pointer.asRawAddress()
                val count = assertNotNull(WinRTInspectableComObject.tryProbeReferenceCount(p))
                assertNull(WinRTPropertyValueProjection.tryFromBorrowedAbi(p))
                assertEquals(count, WinRTInspectableComObject.tryProbeReferenceCount(p))
            }
        }
    }

    @Test
    fun property_value_outputs_transfer_one_owner_and_survive_native_retention() {
        if (!PlatformRuntime.isWindows) return
        // WindowsRuntimeObjectReferenceValue transfers its owned pointer to native callers.
        val raw = WinRTPropertyValueProjection.fromManaged(13579)
        assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(raw))
        try {
            assertEquals(13579, WinRTPropertyValueProjection.tryFromBorrowedAbi(raw))
        } finally {
            assertEquals(0L, WinRTPlatformApi.releaseRaw(raw).toLong())
        }
        val handle = assertNotNull(WinRTPropertyValueProjection.createMarshaler(24680))
        val held = handle.abi
        assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(held))
        // The raw AddRef stub returns the physical count, including the private baseline.
        // The host probe reports the visible native owners on both targets.
        WinRTPlatformApi.addRefRaw(held)
        assertEquals(2u, WinRTInspectableComObject.tryProbeReferenceCount(held))
        handle.close()
        handle.close()
        try {
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(held))
            assertEquals(24680, WinRTPropertyValueProjection.tryFromBorrowedAbi(held))
        } finally {
            assertEquals(0L, WinRTPlatformApi.releaseRaw(held).toLong())
        }
        assertEquals(RawAddress.Null, WinRTPropertyValueProjection.fromManaged(Any()))
        assertNull(WinRTPropertyValueProjection.createMarshaler(null))

        val values = arrayOf<Any?>(1, 2)
        fun checkArray(pointer: RawAddress, type: PropertyType, name: String) {
            assertEquals(type, ValueBoxingInterop.readPropertyType(pointer.asRawComPtr()))
            IInspectableReference(pointer.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true).use {
                assertEquals(WinRTReferenceTypeNames.boxedReferenceArray(name), it.getRuntimeClassName())
            }
        }
        val numbers = WinRTPropertyValueProjection.fromManaged(values)
        assertTrue(!PlatformAbi.isNull(numbers))
        try {
            checkArray(numbers, PropertyType.Int32Array, "Int32")
        } finally {
            assertEquals(0u, WinRTPlatformApi.releaseRaw(numbers))
        }
        values[1] = "two"
        assertNotNull(WinRTPropertyValueProjection.createMarshaler(values)).use {
            checkArray(it.abi, PropertyType.InspectableArray, "Object")
        }
    }

    @Test
    fun property_value_guid_and_time_arrays_use_the_windows_vtable_slots() {
        if (!PlatformRuntime.isWindows) return
        // IPropertyValueVftbl and the SDK IPropertyValueStatics are independent of
        // PropertyType codes. Use Windows' own boxes, so reader and writer cannot
        // accidentally agree on the same misplaced slot.
        val ids = listOf(Guid("01234567-89ab-cdef-8123-456789abcdef"), Guid("76543210-fedc-ba98-3210-fedcba987654"))
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.getActivationFactory("Windows.Foundation.PropertyValue",
                Guid("629bdbc8-d932-4ff4-96b9-8d96c5c1e858")).getOrThrow().use { factory ->
                PlatformAbi.confinedScope().use { scope ->
                    val values = PlatformAbi.allocateBytes(scope, 32, 8)
                    val out = PlatformAbi.allocatePointerSlot(scope)
                    fun readArray(factorySlot: Int): List<*> {
                        PlatformAbi.writePointer(out, RawAddress.Null)
                        WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(factory.pointer, factorySlot, 2u, values, out))
                        val boxed = PlatformAbi.readPointer(out)
                        return try {
                            (WinRTPropertyValueProjection.tryFromBorrowedAbi(boxed) as Array<*>).toList()
                        } finally {
                            WinRTPlatformApi.releaseRaw(boxed)
                        }
                    }
                    PlatformAbi.writeGuid(values, ids[0])
                    PlatformAbi.writeGuid(PlatformAbi.slice(values, 16, 16), ids[1])
                    assertEquals(ids, readArray(39)) // CreateGuidArray
                    PlatformAbi.writeInt64(values, 10_000_000L)
                    PlatformAbi.writeInt64(PlatformAbi.slice(values, 8, 8), -20_000_000L)
                    assertEquals(listOf(1.seconds, (-2).seconds), readArray(41)) // CreateTimeSpanArray

                    createPropertyValueHost(ids[1]).use { host ->
                        host.createReference(IID.IPropertyValue).use { property ->
                            WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(property.pointer, 20, values)) // GetGuid
                            assertEquals(ids[1], PlatformAbi.readGuid(values))
                            assertEquals(ids[1], WinRTPropertyValueProjection.tryFromBorrowedAbi(property.pointer.asRawAddress()))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun foreign_boxed_array_buffers_are_read_and_disposed_with_the_com_allocator() {
        // C++/WinRT com_array keeps the ABI length, including an allocated
        // zero-length buffer. Kotlin projects each signed value into Array<Any?>.
        val adapter = checkNotNull(ValueBoxingInterop.adapterForReferenceArrayInterface(IID.IReferenceArrayOfInt32))
        assertNull(adapter.readOwnedArray(0, RawAddress.Null))
        val data = WinRTPlatformApi.coTaskMemAllocRaw(2L * Int.SIZE_BYTES)
        check(!PlatformAbi.isNull(data))
        PlatformAbi.writeInt32(data, Int.MIN_VALUE)
        PlatformAbi.writeInt32(PlatformAbi.slice(data, 4L, 4L), Int.MAX_VALUE)
        try {
            assertEquals(emptyList<Any?>(), adapter.readOwnedArray(0, data)?.toList())
            assertEquals(listOf(Int.MIN_VALUE, Int.MAX_VALUE), adapter.readOwnedArray(2, data)?.toList())
        } finally {
            adapter.disposeOwnedArray(2, data)
        }
    }

    @Test
    fun invariant_reference_metadata_preserves_scalar_and_array_distinctions() {
        // CsWinRT exact marshalling info is type-scoped. Memoizing Kotlin's
        // primitive-array classification must not give arrays a scalar host shape.
        ComWrappersSupport.clearRegistriesForTests()
        try {
            repeat(2) {
                assertNotNull(ValueBoxingMetadata.invariantReferenceHostMetadata(IID.NullableInt, 42))
                assertNull(ValueBoxingMetadata.invariantReferenceHostMetadata(IID.NullableInt, "value"))
            }
            val arrayValues = listOf(intArrayOf(1, 2), arrayOf("one", "two"))
            val interfaceIds = listOf(
                Guid("28f01428-2ab7-42fa-9441-29f67457af89"),
                Guid("6456e681-1e18-4594-b34c-95ae366b7357"),
            )
            arrayValues.zip(interfaceIds).forEach { (value, iid) ->
                ValueBoxingMetadata.registerDescriptor(
                    WinRTValueTypeMetadata(
                        projectedClass = value::class,
                        nullableInterfaceId = iid,
                        referenceArrayInterfaceId = null,
                        propertyType = null,
                        propertyTypeArray = null,
                    ),
                )
                repeat(2) {
                    assertNull(ValueBoxingMetadata.invariantReferenceHostMetadata(iid, value))
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    private val boxedReferenceGenericInterface = "61C17706-2D65-11E0-9AE8-D48564015472"

    @Test
    fun xaml_value_defaults_use_registered_struct_and_enum_abi_readers() {
        // xProperty.cs declares a typed zero-initialized field. Struct decoding
        // stays with the WinRT value adapter, as in CsWinRT's generated marshalers.
        ComWrappersSupport.clearRegistriesForTests()
        registerProjectedPointBoxing()
        registerEnumDescriptors()
        assertEquals(0u, defaultWinUIXamlValue(UInt::class))
        assertEquals(Guid("00000000-0000-0000-0000-000000000000"), defaultWinUIXamlValue(Guid::class))
        assertEquals(kotlin.time.Duration.ZERO, defaultWinUIXamlValue(kotlin.time.Duration::class))
        assertEquals(ProjectedPoint(0f, 0f), defaultWinUIXamlValue(ProjectedPoint::class))
        assertEquals(TestPriority.entries.first { it.abiValue == 0 }, defaultWinUIXamlValue(TestPriority::class))
    }

    @Test
    fun reference_array_classification_uses_explicit_or_conservative_dynamic_metadata() {
        ComWrappersSupport.clearRegistriesForTests()

        assertEquals(IID.IReferenceArrayOfObject, referenceArrayIid(arrayOf<Any?>(1, 2), Any::class))
        assertEquals(IID.IReferenceArrayOfInt32, referenceArrayIid(arrayOf(1, 2), Int::class))
        assertEquals(IID.IReferenceArrayOfInt32, referenceArrayIid(arrayOf<Any?>(1, 2), null))
        assertEquals(IID.IReferenceArrayOfObject, referenceArrayIid(arrayOf<Any?>(1, null, 2, "text"), null))
        assertEquals(IID.IReferenceArrayOfObject, referenceArrayIid(emptyArray<Any?>(), null))
        assertEquals(IID.IReferenceArrayOfObject, referenceArrayIid(arrayOf<Any?>(null, null), null))
        assertEquals(IID.IReferenceArrayOfObject, referenceArrayIid(arrayOf(UnknownReferenceArrayElement), null))
    }

    @Test
    fun reference_array_ccw_cache_keeps_explicit_and_dynamic_metadata_separate() {
        if (!PlatformRuntime.isWindows) {
            return
        }
        ComWrappersSupport.clearRegistriesForTests()
        val value = arrayOf<Any?>(1, 2)
        val explicitMarshaler = Marshaler.inspectableArray<Any>()
        val dynamicMarshaler = Marshaler.inspectableAny()

        val explicitAbi = explicitMarshaler.fromManaged(value) as RawAddress
        val dynamicAbi = dynamicMarshaler.fromManaged(value) as RawAddress
        try {
            assertReferenceArrayCcwMetadata(
                pointer = explicitAbi,
                expectedInterfaceId = IID.IReferenceArrayOfObject,
                unexpectedInterfaceId = IID.IReferenceArrayOfInt32,
                expectedPropertyType = PropertyType.InspectableArray,
                expectedRuntimeClassName = "Windows.Foundation.IReferenceArray`1<Object>",
            )
            assertReferenceArrayCcwMetadata(
                pointer = dynamicAbi,
                expectedInterfaceId = IID.IReferenceArrayOfInt32,
                unexpectedInterfaceId = IID.IReferenceArrayOfObject,
                expectedPropertyType = PropertyType.Int32Array,
                expectedRuntimeClassName = "Windows.Foundation.IReferenceArray`1<Int32>",
            )
        } finally {
            dynamicMarshaler.disposeAbi(dynamicAbi)
            explicitMarshaler.disposeAbi(explicitAbi)
        }
    }

    @Test
    fun inspectable_marshaler_unboxes_property_values_and_arrays() {
        if (!PlatformRuntime.isWindows) {
            return
        }
        ComWrappersSupport.clearRegistriesForTests()

        val marshaler = Marshaler.inspectableAny()
        val dateTime = Instant.parse("2024-05-06T07:08:09Z")
        registerProjectedPointBoxing()

        roundTripInspectable(marshaler, 42) { expected, actual ->
            assertEquals(expected, actual)
        }
        roundTripInspectable(marshaler, "projection-runtime") { expected, actual ->
            assertEquals(expected, actual)
        }
        roundTripInspectable(marshaler, 5.minutes) { expected, actual ->
            assertEquals(expected, actual)
        }
        roundTripInspectable(marshaler, dateTime) { expected, actual ->
            assertEquals(expected, actual)
        }
        roundTripInspectable(marshaler, ProjectedPoint(1.5f, 2.5f)) { expected, actual ->
            assertEquals(expected, actual)
        }
        roundTripInspectable(marshaler, arrayOf("alpha", "beta")) { expected, actual ->
            assertEquals(expected.toList(), actual.toList())
        }
        roundTripInspectable(marshaler, arrayOf(ProjectedPoint(3f, 4f), ProjectedPoint(5f, 6f))) { expected, actual ->
            assertEquals(expected.toList(), actual.toList())
        }
    }

    @Test
    fun runtime_class_name_projection_uses_closed_metadata_plans() {
        if (!PlatformRuntime.isWindows) {
            return
        }
        ComWrappersSupport.clearRegistriesForTests()
        registerProjectedPointBoxing()
        registerEnumDescriptors()
        ComWrappersSupport.registerProjectionAssembly(TestPriority::class)

        assertEquals(
            42,
            projectBoxedValueByRuntimeClassName(
                value = 42,
                expectedRuntimeClassName = WinRTReferenceTypeNames.boxedReference("Int32"),
            ),
        )
        assertEquals(
            listOf("alpha", "beta"),
            (projectBoxedValueByRuntimeClassName(
                value = arrayOf("alpha", "beta"),
                expectedRuntimeClassName = WinRTReferenceTypeNames.boxedReferenceArray("String"),
            ) as Array<*>).toList(),
        )
        assertEquals(
            ProjectedPoint(1.5f, 2.5f),
            projectBoxedValueByRuntimeClassName(
                value = ProjectedPoint(1.5f, 2.5f),
                expectedRuntimeClassName = WinRTReferenceTypeNames.boxedReference("Windows.Foundation.Point"),
            ),
        )
        assertEquals(
            TestPriority.High,
            projectBoxedValueByRuntimeClassName(
                value = TestPriority.High,
                expectedRuntimeClassName = WinRTReferenceTypeNames.boxedReference("Contoso.Priority"),
            ),
        )
    }

    @Test
    fun runtime_class_name_projection_skips_non_boxed_inspectables_and_retains_unknown_boxed_fallback() {
        if (!PlatformRuntime.isWindows) {
            return
        }
        ComWrappersSupport.clearRegistriesForTests()

        assertNull(projectSyntheticNullableInt("Contoso.NotABoxedValue"))
        assertEquals(
            99,
            projectSyntheticNullableInt(WinRTReferenceTypeNames.boxedReference("Contoso.UnknownValue")),
        )
    }

    @Test
    fun heterogeneous_reference_arrays_use_inspectable_metadata_regardless_of_order() {
        ComWrappersSupport.clearRegistriesForTests()

        listOf(
            arrayOf<Any?>(1, "text"),
            arrayOf<Any?>("text", 1),
        ).forEach { value ->
            assertEquals(PropertyType.InspectableArray, WinRTValueBoxing.propertyTypeOf(value))
            assertEquals(IID.IReferenceArrayOfObject, ValueBoxingMetadata.referenceArrayInterfaceIdForValue(value))
        }
    }

    private fun referenceArrayIid(
        value: Array<*>,
        declaredElementType: KClass<*>?,
    ): Guid? = ValueBoxingMetadata.referenceArrayInterfaceIdForValue(value, declaredElementType)

    private fun assertReferenceArrayCcwMetadata(
        pointer: RawAddress,
        expectedInterfaceId: Guid,
        unexpectedInterfaceId: Guid,
        expectedPropertyType: PropertyType,
        expectedRuntimeClassName: String,
    ) {
        IInspectableReference(pointer.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true).use { inspectable ->
            assertEquals(expectedRuntimeClassName, inspectable.getRuntimeClassName())
            inspectable.queryInterface(expectedInterfaceId).getOrThrow().close()
            assertTrue(inspectable.queryInterface(unexpectedInterfaceId).isFailure)
            inspectable.queryInterface(IID.IPropertyValue).getOrThrow().use { propertyValue ->
                assertEquals(expectedPropertyType, ValueBoxingInterop.readPropertyType(propertyValue.pointer))
            }
        }
    }

    @Test
    fun explicit_object_reference_array_iid_is_authoritative() {
        ComWrappersSupport.clearRegistriesForTests()

        val expected = arrayOf("one", "two")
        val pointer = WinRTReferenceArrayProjection.fromManaged(expected, IID.IReferenceArrayOfObject)
        try {
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            IInspectableReference(pointer.asRawComPtr(), IID.IReferenceArrayOfObject, preventReleaseOnDispose = true).use { inspectable ->
                inspectable.queryInterface(IID.IUnknown).getOrThrow().use { identity ->
                    assertEquals(pointer.asRawComPtr(), identity.pointer)
                }
                assertEquals("Windows.Foundation.IReferenceArray`1<Object>", inspectable.getRuntimeClassName())
                inspectable.queryInterface(IID.IReferenceArrayOfObject).getOrThrow().close()
                assertTrue(inspectable.queryInterface(IID.IReferenceArrayOfString).isFailure)
                inspectable.queryInterface(IID.IPropertyValue).getOrThrow().use { propertyValue ->
                    assertEquals(PropertyType.InspectableArray, ValueBoxingInterop.readPropertyType(propertyValue.pointer))
                    val value = ValueBoxingInterop.readPropertyValue(propertyValue.pointer.asRawAddress())
                    assertEquals(expected.toList(), (value as Array<*>).toList())
                }
            }

            val actual = WinRTReferenceArrayProjection.fromAbi(pointer, IID.IReferenceArrayOfObject)
                ?: error("Projected object array should not be null.")
            assertEquals(expected.toList(), actual.toList())
        } finally {
            assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
        }
    }

    @Test
    fun reference_and_reference_array_projections_round_trip_supported_values() {
        ComWrappersSupport.clearRegistriesForTests()
        registerProjectedPointBoxing()

        assertReferenceRoundTrip(42, IID.NullableInt)
        assertReferenceRoundTrip(12.seconds, IID.NullableTimeSpan)
        assertReferenceRoundTrip(ProjectedPoint(7f, 8f), IID.IReferenceOfPoint)

        val points = arrayOf(ProjectedPoint(1f, 2f), ProjectedPoint(3f, 4f))
        val pointer = WinRTReferenceArrayProjection.fromManaged(points, IID.IReferenceArrayOfPoint)
        try {
            val projectedPoints = WinRTReferenceArrayProjection.fromAbi(pointer, IID.IReferenceArrayOfPoint)
                ?: error("Projected array should not be null.")
            assertEquals(points.toList(), projectedPoints.toList())
        } finally {
            IUnknownReference(pointer.asRawComPtr(), IID.IReferenceArrayOfPoint).close()
        }
    }

    private fun <T> assertReferenceRoundTrip(
        value: T,
        interfaceId: Guid,
    ) {
        val pointer = WinRTReferenceProjection.fromManaged(value, interfaceId)
        try {
            assertEquals(value, WinRTReferenceProjection.fromAbi(pointer, interfaceId))
        } finally {
            IUnknownReference(pointer.asRawComPtr(), interfaceId).close()
        }
    }

    @Test
    fun boxed_ccws_expose_reference_and_property_value_interfaces() {
        ComWrappersSupport.clearRegistriesForTests()

        val scalarPointer = ComWrappersSupport.createCCWForObject(123, IID.IInspectable).useAndGetRef()
        try {
            IInspectableReference(scalarPointer.asRawComPtr(), IID.IInspectable).use { inspectable ->
                inspectable.queryInterface(IID.IPropertyValue).getOrThrow().close()
                inspectable.queryInterface(IID.NullableInt).getOrThrow().close()
            }
        } finally {
            IUnknownReference(scalarPointer.asRawComPtr(), IID.IInspectable).close()
        }

        val arrayPointer = ComWrappersSupport.createCCWForObject(arrayOf("one", "two"), IID.IInspectable).useAndGetRef()
        try {
            IInspectableReference(arrayPointer.asRawComPtr(), IID.IInspectable).use { inspectable ->
                inspectable.queryInterface(IID.IPropertyValue).getOrThrow().close()
                inspectable.queryInterface(IID.IReferenceArrayOfString).getOrThrow().close()
            }
        } finally {
            IUnknownReference(arrayPointer.asRawComPtr(), IID.IInspectable).close()
        }
    }

    @Test
    fun synthetic_boxed_ccw_definitions_are_cached_by_value_free_shape() {
        ComWrappersSupport.clearRegistriesForTests()

        val firstScalar = requireNotNull(createSyntheticValueCcwDefinition(1_000))
        val secondScalar = requireNotNull(createSyntheticValueCcwDefinition(2_000))
        assertSame(firstScalar, secondScalar)
        assertTrue(firstScalar.supportsWeakManagedValue)
        assertSame(augmentCcwDefinition(firstScalar), augmentCcwDefinition(secondScalar))

        val firstArray = requireNotNull(createSyntheticValueCcwDefinition(arrayOf("one")))
        val secondArray = requireNotNull(createSyntheticValueCcwDefinition(arrayOf("two")))
        assertSame(firstArray, secondArray)
        assertTrue(firstArray.supportsWeakManagedValue)
        assertSame(augmentCcwDefinition(firstArray), augmentCcwDefinition(secondArray))
    }

    @Test
    fun prepared_reference_array_host_observes_a_remapped_element_name() {
        // C++/WinRT reference_traits fixes the element name in its closed type. Kotlin
        // also allows the projected name to change independently of the element descriptor.
        ComWrappersSupport.clearRegistriesForTests()
        try {
            registerProjectedPointBoxing()
            val values = arrayOf(ProjectedPoint(1f, 2f))
            fun host() = requireNotNull(createSyntheticValueCcwDefinition(values, ProjectedPoint::class))
            fun property() = ValueBoxingMetadata.arrayHostDefinition(
                ValueBoxingMetadata.classifyReferenceArray(values), propertyOnly = true,
            )
            val first = host()
            val firstProperty = property()
            fun explicit() = ValueBoxingMetadata.explicitArrayHostDefinition(IID.IReferenceArrayOfPoint)
            val firstExplicit = explicit()
            assertEquals(IID.IReferenceArrayOfPoint, firstExplicit.defaultInterfaceId)
            assertEquals(first.runtimeClassName, firstExplicit.runtimeClassName)
            kotlin.test.assertNotSame(first, firstProperty)
            assertEquals(first.runtimeClassName, firstProperty.runtimeClassName)
            assertEquals(listOf(IID.IPropertyValue), firstProperty.interfaceDefinitions.map { it.interfaceId })
            assertEquals(WinRTReferenceTypeNames.boxedReferenceArray("Windows.Foundation.Point"), first.runtimeClassName)
            val previous = requireNotNull(WinRTTypeRegistry.findByClass(ProjectedPoint::class))
            WinRTTypeRegistry.register(previous.copy(projectedTypeName = "Tests.RenamedPoint"))
            val remapped = host()
            assertEquals(WinRTReferenceTypeNames.boxedReferenceArray("Tests.RenamedPoint"), remapped.runtimeClassName)
            assertEquals(first.defaultInterfaceId, remapped.defaultInterfaceId)
            assertSame(remapped, host())
            val renamed = property()
            kotlin.test.assertNotSame(firstProperty, renamed)
            assertEquals(remapped.runtimeClassName, renamed.runtimeClassName)
            assertSame(renamed, property())
            assertEquals(remapped.runtimeClassName, explicit().runtimeClassName)
            assertSame(explicit(), explicit())
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun synthetic_reference_array_shape_tracks_current_elements_and_declared_type() {
        // C++/WinRT reference_traits selects IReferenceArray<T> from T. An erased
        // Kotlin array needs its current contents only when T was not supplied.
        val values = arrayOfNulls<Any>(2)
        fun interfaceIds(type: KClass<*>? = null) =
            requireNotNull(createSyntheticValueCcwDefinition(values, type)).interfaceDefinitions.map { it.interfaceId }

        assertEquals(listOf(IID.IPropertyValue, IID.IReferenceArrayOfObject), interfaceIds())
        assertEquals(listOf(IID.IPropertyValue, IID.IReferenceArrayOfInt32), interfaceIds(Int::class))
        values[0] = "first"
        assertEquals(listOf(IID.IPropertyValue, IID.IReferenceArrayOfString), interfaceIds())
        values[1] = 42
        assertEquals(listOf(IID.IPropertyValue, IID.IReferenceArrayOfObject), interfaceIds())
    }

    @Test
    fun shape_cached_boxed_ccws_read_each_host_managed_value() {
        if (!PlatformRuntime.isWindows) {
            return
        }
        ComWrappersSupport.clearRegistriesForTests()
        val marshaler = Marshaler.inspectableAny()
        val firstScalarAbi = marshaler.fromManaged(1_000) as RawAddress
        val secondScalarAbi = marshaler.fromManaged(2_000) as RawAddress
        val firstArrayAbi = marshaler.fromManaged(arrayOf("one")) as RawAddress
        val secondArrayAbi = marshaler.fromManaged(arrayOf("two")) as RawAddress
        try {
            assertEquals(1_000, marshaler.fromAbi(firstScalarAbi))
            assertEquals(2_000, marshaler.fromAbi(secondScalarAbi))
            assertEquals(listOf("one"), (marshaler.fromAbi(firstArrayAbi) as Array<*>).toList())
            assertEquals(listOf("two"), (marshaler.fromAbi(secondArrayAbi) as Array<*>).toList())
        } finally {
            marshaler.disposeAbi(secondArrayAbi)
            marshaler.disposeAbi(firstArrayAbi)
            marshaler.disposeAbi(secondScalarAbi)
            marshaler.disposeAbi(firstScalarAbi)
        }
    }

    @Test
    fun boxed_ccw_inspectable_get_iids_matches_reference_order() {
        ComWrappersSupport.clearRegistriesForTests()

        val scalarPointer = ComWrappersSupport.createCCWForObject(123, IID.IInspectable).useAndGetRef()
        try {
            // Mirrors .cswinrt/src/WinRT.Runtime/ComWrappersSupport.cs GetInterfaceTableEntries:
            // IPropertyValue, IReference<T>, then the standard CCW suffix.
            assertInspectableGetIids(
                pointer = scalarPointer,
                interfaceId = IID.IInspectable,
                expected = listOf(
                    IID.IPropertyValue,
                    IID.NullableInt,
                    IID.IStringable,
                    IID.ICustomPropertyProvider,
                    IID.IWeakReferenceSource,
                    IID.IMarshal,
                    IID.IAgileObject,
                    IID.IInspectable,
                    IID.IUnknown,
                ),
            )
        } finally {
            IUnknownReference(scalarPointer.asRawComPtr(), IID.IInspectable).close()
        }

        val arrayPointer = ComWrappersSupport.createCCWForObject(arrayOf("one", "two"), IID.IInspectable).useAndGetRef()
        try {
            // Mirrors the same cswinrt array path: IPropertyValue, IReferenceArray<T>, then the suffix.
            assertInspectableGetIids(
                pointer = arrayPointer,
                interfaceId = IID.IInspectable,
                expected = listOf(
                    IID.IPropertyValue,
                    IID.IReferenceArrayOfString,
                    IID.IStringable,
                    IID.ICustomPropertyProvider,
                    IID.IWeakReferenceSource,
                    IID.IMarshal,
                    IID.IAgileObject,
                    IID.IInspectable,
                    IID.IUnknown,
                ),
            )
        } finally {
            IUnknownReference(arrayPointer.asRawComPtr(), IID.IInspectable).close()
        }
    }

    @Test
    fun value_reference_projection_hosts_get_iids_matches_reference_order() {
        ComWrappersSupport.clearRegistriesForTests()

        val referencePointer = WinRTReferenceProjection.fromManaged("projection-runtime", IID.NullableString)
        try {
            assertInspectableGetIids(
                pointer = referencePointer,
                interfaceId = IID.NullableString,
                expected = listOf(
                    IID.IPropertyValue,
                    IID.NullableString,
                    IID.IStringable,
                    IID.ICustomPropertyProvider,
                    IID.IWeakReferenceSource,
                    IID.IMarshal,
                    IID.IAgileObject,
                    IID.IInspectable,
                    IID.IUnknown,
                ),
            )
        } finally {
            IUnknownReference(referencePointer.asRawComPtr(), IID.NullableString).close()
        }

        val arrayPointer = WinRTReferenceArrayProjection.fromManaged(arrayOf("one", "two"), IID.IReferenceArrayOfString)
        try {
            assertInspectableGetIids(
                pointer = arrayPointer,
                interfaceId = IID.IReferenceArrayOfString,
                expected = listOf(
                    IID.IPropertyValue,
                    IID.IReferenceArrayOfString,
                    IID.IStringable,
                    IID.ICustomPropertyProvider,
                    IID.IWeakReferenceSource,
                    IID.IMarshal,
                    IID.IAgileObject,
                    IID.IInspectable,
                    IID.IUnknown,
                ),
            )
        } finally {
            IUnknownReference(arrayPointer.asRawComPtr(), IID.IReferenceArrayOfString).close()
        }
    }

    @Test
    fun incompatible_value_does_not_reuse_a_numeric_reference_entry() {
        if (!PlatformRuntime.isWindows) return
        // A mismatched dynamic IReference must go through get_Value's checked ABI
        // conversion. Its allocation has no native numeric payload, even on a cache hit.
        PlatformAbi.confinedScope().use { scope ->
            val result = PlatformAbi.allocateInt32Slot(scope)
            for (value in listOf<Any>(123, "not an integer", 456)) {
                PlatformAbi.writeInt32(result, -1)
                createReferenceMarshalerHost(IID.NullableInt, value).use { host ->
                    host.createReference(IID.NullableInt).use { reference ->
                        val status = ComVtableInvoker.invokeArgs(reference.pointer, 6, result)
                        if (value is Int) {
                            assertEquals(KnownHResults.S_OK.value, status)
                            assertEquals(value, PlatformAbi.readInt32(result))
                        } else {
                            assertTrue(status < 0)
                            assertEquals(-1, PlatformAbi.readInt32(result))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun closed_numeric_reference_getters_write_exactly_their_abi_width() {
        if (!PlatformRuntime.isWindows) return
        // CsWinRT Runtime2 IReferenceImpl<T>.get_Value writes *one* T to the caller.
        // The full IPropertyValue CCW and the temporary argument have distinct shapes.
        fun check(value: Any, iid: Guid, width: Int, bits: Long) {
            for (fullBox in listOf(false, true)) {
                createReferenceMarshalerHost(iid, value, includePropertyValueInterface = fullBox).use { host ->
                    host.createReference(iid).use { reference ->
                        PlatformAbi.confinedScope().use { scope ->
                            val buffer = PlatformAbi.allocateBytes(scope, 24L, 8L)
                            repeat(24) { PlatformAbi.writeInt8(RawAddress(buffer.value + it), 0x55) }
                            val result = RawAddress(buffer.value + 8)
                            assertEquals(KnownHResults.S_OK.value, ComVtableInvoker.invokeArgs(reference.pointer, 6, result))
                            repeat(24) { index ->
                                val expected = if (index in 8 until 8 + width) {
                                    (bits ushr ((index - 8) * 8)).toByte()
                                } else 0x55.toByte()
                                assertEquals(expected, PlatformAbi.readInt8(RawAddress(buffer.value + index)), "byte $index")
                            }
                        }
                    }
                }
            }
        }
        check(0xfcu.toUByte(), IID.NullableByte, 1, 0xfc)
        check((-19087).toShort(), IID.NullableShort, 2, -19087L)
        check(Int.MIN_VALUE + 7, IID.NullableInt, 4, Int.MIN_VALUE.toLong() + 7)
        check(0xfedcba9876543210uL, IID.NullableULong, 8, 0xfedcba9876543210uL.toLong())
        check(Float.fromBits(0x7fc12345), IID.NullableFloat, 4, 0x7fc12345)
        check(-0.0, IID.NullableDouble, 8, Long.MIN_VALUE)
    }

    @Test
    fun packed_struct_reference_preserves_bits_and_uses_the_current_adapter_for_new_boxes() {
        if (!PlatformRuntime.isWindows) return
        // CsWinRT IReferenceImpl<T>.get_Value writes exactly the closed T. The native
        // reference remains valid after the marshaler closes, including packed Float bits.
        val name = "Windows.Foundation.Point"
        val signature = "struct(Windows.Foundation.Point;f4;f4)"
        val value = ProjectedPoint(-0.0f, Float.fromBits(0x7fc12345))
        fun checkBox(expectedX: Int, expectedY: Int) {
            val host = createReferenceMarshalerHost(IID.IReferenceOfPoint, value)
            val reference = try { host.createReference(IID.IReferenceOfPoint) } finally { host.close() }
            reference.use {
                PlatformAbi.confinedScope().use { scope ->
                    val storage = PlatformAbi.allocateBytes(scope, 16L, 8L)
                    PlatformAbi.writeInt32(storage, 0x12345678)
                    PlatformAbi.writeInt32(RawAddress(storage.value + 12), 0x76543210)
                    val destination = RawAddress(storage.value + 4)
                    assertEquals(KnownHResults.E_POINTER.value, ComVtableInvoker.invokeArgs(it.pointer, 6, RawAddress.Null))
                    assertEquals(KnownHResults.S_OK.value, ComVtableInvoker.invokeArgs(it.pointer, 6, destination))
                    assertEquals(expectedX, PlatformAbi.readInt32(destination))
                    assertEquals(expectedY, PlatformAbi.readInt32(RawAddress(storage.value + 8)))
                    assertEquals(0x12345678, PlatformAbi.readInt32(storage))
                    assertEquals(0x76543210, PlatformAbi.readInt32(RawAddress(storage.value + 12)))
                }
            }
        }
        try {
            WinRTValueBoxingRegistration.registerPackedStruct(ProjectedPoint::class, name, signature,
                ProjectedPoint.Metadata, emptyArray<ProjectedPoint>()::class)
            checkBox(value.x.toRawBits(), value.y.toRawBits())
            val swapped = object : NativeStructAdapter<ProjectedPoint> by ProjectedPoint.Metadata {
                override fun write(value: ProjectedPoint, destination: RawAddress) =
                    ProjectedPoint.Metadata.write(ProjectedPoint(value.y, value.x), destination)
            }
            WinRTValueBoxingRegistration.registerStruct(ProjectedPoint::class, name, signature, swapped)
            checkBox(value.y.toRawBits(), value.x.toRawBits())
        } finally {
            registerProjectedPointBoxing()
        }
    }

    @Test
    fun boxed_value_getters_use_typed_outputs_and_reject_null_destinations() {
        // CsWinRT 3 IReferenceImpl.get_Value validates the typed result pointer.
        // IReferenceArrayVftbl likewise passes count and data as separate ABI outputs.
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        for (value in listOf(42, 77)) {
            createReferenceMarshalerHost(IID.NullableInt, value).use { host ->
                host.createReference(IID.NullableInt).use { reference ->
                    assertEquals(
                        KnownHResults.E_POINTER.value,
                        ComVtableInvoker.invokeArgs(reference.pointer, 6, RawAddress.Null),
                    )
                    PlatformAbi.confinedScope().use { scope ->
                        val result = PlatformAbi.allocateInt32Slot(scope)
                        assertEquals(
                            KnownHResults.S_OK.value,
                            ComVtableInvoker.invokeArgs(reference.pointer, 6, result),
                        )
                        assertEquals(value, PlatformAbi.readInt32(result))
                    }
                }
            }
        }
        requireNotNull(
            WinRTReferenceArrayProjection.createMarshaler(arrayOf("value"), IID.IReferenceArrayOfString),
        ).use { marshaler ->
            PlatformAbi.confinedScope().use { scope ->
                val count = PlatformAbi.allocateInt32Slot(scope)
                val data = PlatformAbi.allocatePointerSlot(scope)
                PlatformAbi.writeInt32(count, -1)
                PlatformAbi.writePointer(data, RawAddress(1234L))
                assertEquals(
                    KnownHResults.E_POINTER.value,
                    ComVtableInvoker.invokeArgs(marshaler.abi.asRawComPtr(), 6, RawAddress.Null, data),
                )
                assertEquals(RawAddress(1234L), PlatformAbi.readPointer(data))
                assertEquals(
                    KnownHResults.E_POINTER.value,
                    ComVtableInvoker.invokeArgs(marshaler.abi.asRawComPtr(), 6, count, RawAddress.Null),
                )
                assertEquals(-1, PlatformAbi.readInt32(count))
                assertEquals(
                    KnownHResults.S_OK.value,
                    ComVtableInvoker.invokeArgs(marshaler.abi.asRawComPtr(), 6, count, data),
                )
                val length = PlatformAbi.readInt32(count)
                val buffer = PlatformAbi.readPointer(data)
                val adapter = checkNotNull(
                    ValueBoxingInterop.adapterForReferenceArrayInterface(IID.IReferenceArrayOfString),
                )
                try {
                    assertEquals(listOf("value"), adapter.readOwnedArray(length, buffer)?.toList())
                } finally {
                    adapter.disposeOwnedArray(length, buffer)
                }
            }
        }
    }

    @Test
    fun temporary_reference_marshaler_reads_value_and_releases_boxed_host() {
        if (!PlatformRuntime.isWindows) {
            return
        }
        ComWrappersSupport.clearRegistriesForTests()

        val pointer = retainTemporaryBox()
        try {
            PlatformFinalization.drain()
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            assertEquals(42, WinRTReferenceProjection.fromAbi(pointer, IID.NullableInt))
        } finally {
            WinRTPlatformApi.releaseRaw(pointer)
        }
        assertNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
    }

    @Test
    fun closed_struct_argument_keeps_a_callee_reference_alive_after_the_input_scope() {
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        registerProjectedPointBoxing()
        val iid = IID.IReferenceOfPoint
        WinRTReferenceProjection.createStructArgument<ProjectedPoint>(null, iid).use {
            assertTrue(PlatformAbi.isNull(it.abi))
        }
        // WindowsRuntimeValueTypeMarshaller.BoxToUnmanaged keeps an external AddRef alive beyond the scope.
        val pointer = retainStructArgument(iid)
        try {
            PlatformFinalization.drain()
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            assertEquals(ProjectedPoint(3f, -7f), WinRTReferenceProjection.fromAbi(pointer, iid))
        } finally {
            WinRTPlatformApi.releaseRaw(pointer)
        }
        assertNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
    }

    @Test
    fun mapped_time_span_argument_preserves_ticks_after_native_retention() {
        if (!PlatformRuntime.isWindows) return
        val iid = IID.NullableTimeSpan
        WinRTReferenceProjection.createStructArgument<kotlin.time.Duration>(null, iid).use {
            assertTrue(PlatformAbi.isNull(it.abi))
        }
        // CsWinRT BoxToUnmanaged<T> supplies the closed T; Windows.Foundation.TimeSpan
        // is a signed count of 100 ns units regardless of the Kotlin Duration representation.
        val pointer = WinRTReferenceProjection.createStructArgument((-2).seconds, iid).use {
            val result = it.abi
            WinRTPlatformApi.addRefRaw(result)
            result
        }
        try {
            PlatformAbi.confinedScope().use { scope ->
                val out = PlatformAbi.allocateBytes(scope, Long.SIZE_BYTES.toLong())
                WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(pointer.asRawComPtr(), 6, out))
                assertEquals(-20_000_000L, PlatformAbi.readInt64(out))
            }
        } finally {
            assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
        }
    }

    @Test
    fun prepared_reference_argument_keeps_native_ownership_after_its_input_scope() {
        // C++/WinRT reference<T> stores the value; a callee AddRef outlives its temporary box.
        if (!PlatformRuntime.isWindows) return
        val factory = WinRTReferenceProjection.prepareStructArgument<Int>(IID.NullableInt)
        repeat(3) { factory.create(it).close() }
        factory.create(null).use { assertTrue(PlatformAbi.isNull(it.abi)) }
        val pointer = factory.create(4321).use { argument ->
            assertEquals(2u, WinRTPlatformApi.addRefRaw(argument.abi))
            argument.abi
        }
        try {
            PlatformFinalization.drain()
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            assertEquals(4321, WinRTReferenceProjection.fromAbi(pointer, IID.NullableInt))
            val property = WinRTPlatformApi.queryInterfaceRaw(pointer, IID.IPropertyValue)
            WinRTPlatformApi.checkSucceededRaw(property.hResultValue)
            assertTrue(!PlatformAbi.isNull(property.pointer))
            WinRTPlatformApi.releaseRaw(property.pointer)
        } finally {
            assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
        }
    }

    @Test
    fun closing_a_copy_of_a_reference_argument_preserves_retained_owners() {
        if (!PlatformRuntime.isWindows) return
        val argument = WinRTReferenceProjection.prepareStructArgument<Int>(IID.NullableInt).create(4321)
        val copy = argument
        val pointer = argument.abi
        // A second native owner keeps the pointer valid even if close consumes one owner twice.
        WinRTPlatformApi.addRefRaw(pointer)
        WinRTPlatformApi.addRefRaw(pointer)
        argument.close()
        copy.close()
        // The ABI count can include the internal baseline until the final release.
        assertTrue(WinRTPlatformApi.releaseRaw(pointer) > 0u)
        try {
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            assertEquals(4321, WinRTReferenceProjection.fromAbi(pointer, IID.NullableInt))
        } finally {
            assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
        }
    }

    @Test
    fun prepared_reference_argument_refreshes_packed_writers_after_registration_and_reset() {
        // Fixed C++/WinRT reference<T> layout, with Kotlin's replaceable metadata contract.
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        val factory = WinRTReferenceProjection.prepareStructArgument<ProjectedPoint>(IID.IReferenceOfPoint)
        fun register(offset: Float) {
            val adapter = object : NativeStructAdapter<ProjectedPoint> by ProjectedPoint.Metadata {
                override fun write(value: ProjectedPoint, destination: RawAddress) =
                    ProjectedPoint.Metadata.write(value.copy(x = value.x + offset), destination)
            }
            WinRTValueBoxingRegistration.registerPackedStruct(
                ProjectedPoint::class, "Windows.Foundation.Point", "struct(Windows.Foundation.Point;f4;f4)",
                adapter, emptyArray<ProjectedPoint>()::class,
            )
        }
        fun verify(expectedX: Float) {
            repeat(3) {
                factory.create(ProjectedPoint(3f, -7f)).use { argument ->
                    assertEquals(ProjectedPoint(expectedX, -7f), WinRTReferenceProjection.fromAbi(argument.abi, IID.IReferenceOfPoint))
                }
            }
        }
        try {
            register(0f)
            verify(3f)
            register(100f)
            verify(103f)
            ComWrappersSupport.clearRegistriesForTests()
            register(-10f)
            verify(-7f)
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun changing_a_struct_iid_retires_the_previous_writer_and_array_and_property_indexes() {
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        val previous = IID.IReferenceOfPoint
        try {
            registerProjectedPointBoxing()
            val pointer = retainStructArgument(previous)
            try {
                PlatformAbi.confinedScope().use { scope ->
                    val out = PlatformAbi.allocateBytes(scope, 8, 4)
                    fun read() = ComVtableInvoker.invokeArgs(pointer.asRawComPtr(), 6, out)
                    assertEquals(KnownHResults.S_OK.value, read())
                    assertEquals(ProjectedPoint(3f, -7f), ProjectedPoint.Metadata.read(out))
                    val current = moveProjectedPoint()
                    assertNull(ValueBoxingInterop.adapterForReferenceInterface(previous))
                    assertNull(ValueBoxingInterop.adapterForReferenceArrayInterface(IID.IReferenceArrayOfPoint))
                    assertNull(ValueBoxingInterop.adapterForPropertyType(PropertyType.Point))
                    assertNull(ValueBoxingInterop.adapterForPropertyTypeArray(PropertyType.PointArray))
                    PlatformAbi.writeInt64(out, 123L)
                    assertEquals(TYPE_E_TYPEMISMATCH, read())
                    assertEquals(123L, PlatformAbi.readInt64(out))
                    val point = ProjectedPoint(17f, 2f)
                    WinRTReferenceProjection.createStructArgument(point, current).use { argument ->
                        assertEquals(point, WinRTReferenceProjection.fromAbi(argument.abi, current))
                    }
                    registerProjectedPointBoxing()
                    assertEquals(KnownHResults.S_OK.value, read())
                    assertEquals(ProjectedPoint(3f, -7f), ProjectedPoint.Metadata.read(out))
                }
            } finally {
                assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun moving_one_struct_keeps_the_newer_alias_of_its_previous_iid() {
        if (!PlatformRuntime.isWindows) return
        data class Alias(val point: ProjectedPoint)
        val adapter = object : NativeStructAdapter<Alias> {
            override val layout = ProjectedPoint.Metadata.layout
            override fun read(source: RawAddress) = Alias(ProjectedPoint.Metadata.read(source))
            override fun write(value: Alias, destination: RawAddress) = ProjectedPoint.Metadata.write(value.point, destination)
        }
        ComWrappersSupport.clearRegistriesForTests()
        try {
            registerProjectedPointBoxing()
            WinRTValueBoxingRegistration.registerStruct(
                Alias::class, "Windows.Foundation.Point", "struct(Windows.Foundation.Point;f4;f4)", adapter,
            )
            val iid = IID.IReferenceOfPoint
            val owner = assertNotNull(ValueBoxingInterop.adapterForReferenceInterface(iid))
            val alias = Alias(ProjectedPoint(4f, -1f))
            WinRTReferenceProjection.createStructArgument(alias, iid).use { argument ->
                moveProjectedPoint()
                assertSame(owner, ValueBoxingInterop.adapterForReferenceInterface(iid))
                assertSame(owner, ValueBoxingInterop.adapterForReferenceArrayInterface(IID.IReferenceArrayOfPoint))
                assertSame(owner, ValueBoxingInterop.adapterForPropertyType(PropertyType.Point))
                assertSame(owner, ValueBoxingInterop.adapterForPropertyTypeArray(PropertyType.PointArray))
                assertEquals(Alias::class, ValueBoxingMetadata.descriptorForProjectedTypeName("Windows.Foundation.Point")?.projectedClass)
                assertEquals(alias, WinRTReferenceProjection.fromAbi(argument.abi, iid))
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    private fun moveProjectedPoint(): Guid {
        WinRTValueBoxingRegistration.registerStruct(
            ProjectedPoint::class, "Test.MovedPoint", "struct(Test.MovedPoint;f4;f4)",
            ProjectedPoint.Metadata, emptyArray<ProjectedPoint>()::class,
        )
        return requireNotNull(ValueBoxingMetadata.descriptorForClass(ProjectedPoint::class)?.nullableInterfaceId)
    }

    @Test
    fun retained_reference_writer_replacement_and_clear_are_visible_on_the_same_box() {
        checkRetainedWriterReplacement { it() }
    }

    @Test
    fun retained_reference_allows_another_thread_to_replace_the_writer_during_a_call() = runBlocking {
        checkRetainedWriterReplacement { replace ->
            // Only registry mutation crosses threads. Keep the ABI pointer and both
            // output buffers on their owning thread. Bound the wait inside the callback
            // so a lock held across user code fails the test and can unwind.
            val registration = async(Dispatchers.Default) { replace() }
            runBlocking { withTimeout(10_000) { registration.await() } }
        }
    }

    private fun checkRetainedWriterReplacement(replaceDuringWrite: (() -> Unit) -> Unit) {
        if (!PlatformRuntime.isWindows) return
        val iid = IID.IReferenceOfPoint
        val calls = mutableListOf<Int>()
        var duringWrite: (() -> Unit)? = null
        fun register(tag: Int) {
            val adapter = object : NativeStructAdapter<ProjectedPoint> by ProjectedPoint.Metadata {
                override fun write(value: ProjectedPoint, destination: RawAddress) {
                    calls += tag
                    val reenter = duringWrite
                    duringWrite = null
                    reenter?.invoke()
                    ProjectedPoint.Metadata.write(value.copy(x = tag.toFloat()), destination)
                }
            }
            WinRTValueBoxingRegistration.registerStruct(
                ProjectedPoint::class, "Windows.Foundation.Point", "struct(Windows.Foundation.Point;f4;f4)",
                adapter, emptyArray<ProjectedPoint>()::class,
            )
        }

        ComWrappersSupport.clearRegistriesForTests()
        try {
            register(1)
            val pointer = retainStructArgument(iid)
            try {
                PlatformAbi.confinedScope().use { scope ->
                    val storage = PlatformAbi.allocateBytes(scope, 24, 8)
                    val outer = RawAddress(storage.value + 4)
                    val inner = RawAddress(storage.value + 12)
                    val end = RawAddress(storage.value + 20)
                    PlatformAbi.writeInt32(storage, 0x12345678)
                    PlatformAbi.writeInt32(end, 0x76543210)
                    fun get(out: RawAddress): Int = ComVtableInvoker.invokeArgs(pointer.asRawComPtr(), 6, out)

                    assertEquals(KnownHResults.E_POINTER.value, get(RawAddress.Null))
                    assertTrue(calls.isEmpty())
                    var nestedHr: Int? = null
                    duringWrite = {
                        replaceDuringWrite { register(2) }
                        nestedHr = get(inner)
                    }
                    assertEquals(KnownHResults.S_OK.value, get(outer))
                    assertEquals(KnownHResults.S_OK.value, nestedHr)
                    assertEquals(ProjectedPoint(1f, -7f), ProjectedPoint.Metadata.read(outer))
                    assertEquals(ProjectedPoint(2f, -7f), ProjectedPoint.Metadata.read(inner))
                    assertEquals(KnownHResults.S_OK.value, get(outer))
                    assertEquals(ProjectedPoint(2f, -7f), ProjectedPoint.Metadata.read(outer))

                    ValueBoxingInterop.clearDynamicAdaptersForTests()
                    assertEquals(KnownHResults.E_POINTER.value, get(RawAddress.Null))
                    assertEquals(TYPE_E_TYPEMISMATCH, get(outer))
                    assertEquals(ProjectedPoint(2f, -7f), ProjectedPoint.Metadata.read(outer))
                    register(3)
                    assertEquals(KnownHResults.S_OK.value, get(outer))
                    assertEquals(ProjectedPoint(3f, -7f), ProjectedPoint.Metadata.read(outer))
                    assertEquals(listOf(1, 2, 2, 3), calls)
                    assertEquals(0x12345678, PlatformAbi.readInt32(storage))
                    assertEquals(0x76543210, PlatformAbi.readInt32(end))
                }
            } finally {
                assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun retained_reference_prefers_builtin_timespan_writer_over_same_iid_registration() {
        if (!PlatformRuntime.isWindows) return
        val iid = IID.NullableTimeSpan
        val value = 2.seconds
        var shadowCalls = 0
        val shadow = directValueAdapter(
            WinRTValueTypeMetadata(kotlin.time.Duration::class, iid, null, null, null), NativeAbiLayout.INT64,
            exactUnbox = { it as kotlin.time.Duration },
            readOwnedValue = { TimeSpanProjection.fromAbi(PlatformAbi.readInt64(it)) },
            writeTransferredValue = { _, out ->
                shadowCalls++
                PlatformAbi.writeInt64(out, -1L)
            },
        )
        ComWrappersSupport.clearRegistriesForTests()
        try {
            ValueBoxingInterop.registerAdapter(shadow)
            WinRTReferenceProjection.createStructArgument(value, iid).use { box ->
                PlatformAbi.confinedScope().use { scope ->
                    val storage = PlatformAbi.allocateBytes(scope, 8, 8)
                    fun checkValue() {
                        PlatformAbi.writeInt64(storage, -1L)
                        assertEquals(KnownHResults.S_OK.value, ComVtableInvoker.invokeArgs(box.abi.asRawComPtr(), 6, storage))
                        assertEquals(20_000_000L, PlatformAbi.readInt64(storage))
                    }
                    checkValue()
                    ValueBoxingInterop.clearDynamicAdaptersForTests()
                    checkValue()
                    ValueBoxingInterop.registerAdapter(shadow)
                    assertEquals(KnownHResults.E_POINTER.value, ComVtableInvoker.invokeArgs(box.abi.asRawComPtr(), 6, RawAddress.Null))
                    checkValue()
                    assertEquals(0, shadowCalls)
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun retained_enum_reference_observes_late_metadata_and_dynamic_writer_changes() {
        if (!PlatformRuntime.isWindows) return
        val iid = priorityNullableIid()
        ComWrappersSupport.clearRegistriesForTests()
        try {
            // Supply the real generic slot even before any projected enum metadata exists.
            val pointer = WinRTInspectableComObject(
                interfaceDefinitions = listOf(ValueBoxingInterop.createHostReferenceInterfaceDefinition(iid)),
                defaultInterfaceId = iid,
                managedValue = TestPriority.High,
            ).detachReference(iid)
            try {
                PlatformAbi.confinedScope().use { scope ->
                    val out = PlatformAbi.allocateInt32Slot(scope)
                    fun get() = ComVtableInvoker.invokeArgs(pointer.asRawComPtr(), 6, out)
                    PlatformAbi.writeInt32(out, -1)
                    assertEquals(TYPE_E_TYPEMISMATCH, get())
                    assertEquals(-1, PlatformAbi.readInt32(out))
                    registerEnumDescriptors()
                    assertEquals(KnownHResults.S_OK.value, get())
                    assertEquals(2, PlatformAbi.readInt32(out))
                    val writer = directValueAdapter(
                        WinRTValueTypeMetadata(TestPriority::class, iid, null, null, null), NativeAbiLayout.INT32,
                        exactUnbox = { it as TestPriority },
                        readOwnedValue = { TestPriority.High },
                        writeTransferredValue = { v, p -> PlatformAbi.writeInt32(p, v.abiValue + 100) },
                    )
                    ValueBoxingInterop.registerAdapter(writer)
                    assertEquals(KnownHResults.S_OK.value, get())
                    assertEquals(102, PlatformAbi.readInt32(out))
                    ValueBoxingInterop.clearDynamicAdaptersForTests()
                    assertEquals(KnownHResults.S_OK.value, get())
                    assertEquals(2, PlatformAbi.readInt32(out))
                }
            } finally {
                assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    private fun retainStructArgument(iid: Guid): RawAddress =
        WinRTReferenceProjection.createStructArgument(ProjectedPoint(3f, -7f), iid).use {
            val pointer = it.abi
            val count = WinRTPlatformApi.addRefRaw(pointer)
            if (count != 2u) WinRTPlatformApi.releaseRaw(pointer)
            assertEquals(2u, count)
            pointer
        }

    // CsWinRT BoxToUnmanaged: leave only the callee's reference across collection.
    private fun retainTemporaryBox(): RawAddress =
        requireNotNull(WinRTReferenceProjection.createMarshaler(42, IID.NullableInt)).use { marshaler ->
            val pointer = marshaler.abi
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            IUnknownReference(pointer.asRawComPtr(), IID.NullableInt, preventReleaseOnDispose = true).use { reference ->
                reference.queryInterface(IID.IPropertyValue).getOrThrow().use { queried ->
                    assertTrue(queried.sameIdentity(reference))
                }
            }
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            assertEquals(42, WinRTReferenceProjection.fromAbi(pointer, IID.NullableInt))
            val count = WinRTPlatformApi.addRefRaw(pointer)
            if (count != 2u) WinRTPlatformApi.releaseRaw(pointer)
            assertEquals(2u, count)
            pointer
        }

    @Test
    fun temporary_reference_array_marshaler_reads_value_and_releases_boxed_host() {
        if (!PlatformRuntime.isWindows) {
            return
        }
        ComWrappersSupport.clearRegistriesForTests()

        val expected = arrayOf("one", "two")
        val marshaler = requireNotNull(
            WinRTReferenceArrayProjection.createMarshaler(expected, IID.IReferenceArrayOfString),
        )
        val pointer = marshaler.abi
        try {
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            IUnknownReference(
                pointer.asRawComPtr(),
                IID.IReferenceArrayOfString,
                preventReleaseOnDispose = true,
            ).use { reference ->
                reference.queryInterface(IID.IPropertyValue).getOrThrow().use { queried ->
                    assertTrue(queried.sameIdentity(reference))
                }
            }
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            WinRTPlatformApi.addRefRaw(pointer)
            WinRTPlatformApi.addRefRaw(pointer)
        } finally {
            marshaler.close()
        }
        // Keep two external owners so a second close can be checked without
        // probing a freed address even if it incorrectly consumes one of them.
        marshaler.close()
        val remaining = WinRTInspectableComObject.tryProbeReferenceCount(pointer)
        try {
            assertEquals(2u, remaining)
            val actual = WinRTReferenceArrayProjection.fromAbi(pointer, IID.IReferenceArrayOfString)
            assertEquals(expected.toList(), actual?.toList())
        } finally {
            if (remaining == 2u) WinRTPlatformApi.releaseRaw(pointer)
            assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
        }
    }

    @Test
    fun reference_projection_hosts_expose_reference_ccw_suffix_interfaces() {
        ComWrappersSupport.clearRegistriesForTests()

        val pointer = WinRTReferenceProjection.fromManaged("projection-runtime", IID.NullableString)
        try {
            IUnknownReference(pointer.asRawComPtr(), IID.NullableString, preventReleaseOnDispose = true).use { reference ->
                listOf(
                    IID.IPropertyValue,
                    IID.IStringable,
                    IID.ICustomPropertyProvider,
                    IID.IWeakReferenceSource,
                    IID.IMarshal,
                    IID.IAgileObject,
                    IID.IInspectable,
                    IID.IReferenceTrackerTarget,
                ).forEach { iid ->
                    reference.queryInterface(iid).getOrThrow().use { queried ->
                        assertTrue(queried.sameIdentity(reference))
                    }
                }
            }
        } finally {
            IUnknownReference(pointer.asRawComPtr(), IID.NullableString).close()
        }
    }

    @Test
    fun property_value_projection_hosts_expose_reference_ccw_suffix_interfaces() {
        ComWrappersSupport.clearRegistriesForTests()

        val pointer = WinRTPropertyValueProjection.fromManaged("projection-runtime")
        try {
            IUnknownReference(pointer.asRawComPtr(), IID.IPropertyValue, preventReleaseOnDispose = true).use { reference ->
                listOf(
                    IID.IStringable,
                    IID.ICustomPropertyProvider,
                    IID.IWeakReferenceSource,
                    IID.IMarshal,
                    IID.IAgileObject,
                    IID.IInspectable,
                    IID.IReferenceTrackerTarget,
                ).forEach { iid ->
                    reference.queryInterface(iid).getOrThrow().use { queried ->
                        assertTrue(queried.sameIdentity(reference))
                    }
                }
            }
        } finally {
            IUnknownReference(pointer.asRawComPtr(), IID.IPropertyValue).close()
        }
    }

    @Test
    fun runtime_hooks_project_iclosable_like_reference_projection() {
        if (!PlatformRuntime.isWindows) {
            return
        }
        ComWrappersSupport.clearRegistriesForTests()

        val closeable = TestCloseable()
        val closeablePointer = ComWrappersSupport.createCCWForObject(closeable, IID.IInspectable).useAndGetRef()
        try {
            IInspectableReference(closeablePointer.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true).use { inspectable ->
                assertEquals("Windows.Foundation.IClosable", inspectable.getRuntimeClassName())
            }
            val projected =
                ComWrappersSupport.createRcwForComObject(
                    closeablePointer,
                    WinRTTypeHandle(TypeNameSupport.getNameForType(AutoCloseable::class), IID.IDisposable),
                ) as AutoCloseable
            projected.close()
            assertTrue(closeable.closed)
        } finally {
            IUnknownReference(closeablePointer.asRawComPtr(), IID.IInspectable).close()
        }
    }

    @Test
    fun bindable_object_marshaler_unboxes_property_value_boxes() {
        ComWrappersSupport.clearRegistriesForTests()

        val pointer = ComWrappersSupport.createCCWForObject(9.seconds, IID.IInspectable).useAndGetRef()
        try {
            assertEquals(9.seconds, WinRTBindableObjectMarshaller.fromBorrowedAbi(pointer))
        } finally {
            IUnknownReference(pointer.asRawComPtr(), IID.IInspectable).close()
        }
    }

    @Test
    fun object_marshaler_unboxes_native_like_property_value_strings() {
        ComWrappersSupport.clearRegistriesForTests()

        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(createPropertyValueInterfaceDefinition("button content")),
            defaultInterfaceId = IID.IPropertyValue,
            runtimeClassName = WinRTValueBoxing.boxedRuntimeClassNameForType(String::class),
        )
        val reference = host.createReference(IID.IInspectable)
        try {
            assertEquals("button content", WinRTObjectMarshaller.fromAbi(reference.pointer.asRawAddress()))
        } finally {
            reference.close()
            host.close()
        }
    }

    @Test
    fun boxed_reference_runtime_names_round_trip_type_exception_and_enum_values() {
        ComWrappersSupport.clearRegistriesForTests()
        registerEnumDescriptors()
        ComWrappersSupport.registerProjectionAssembly(TestPriority::class, TestVisibility::class)

        roundTripInspectable(Marshaler.inspectableAny(), String::class) { expected, actual ->
            assertEquals(expected, actual)
        }

        val exceptionPointer = ComWrappersSupport.createCCWForObject(IllegalStateException("boom"), IID.IInspectable).useAndGetRef()
        try {
            val projected = ComWrappersSupport.createRcwForComObject(exceptionPointer) as Exception
            assertEquals(ExceptionProjection.toAbi(IllegalStateException("boom")), ExceptionProjection.toAbi(projected))
        } finally {
            IUnknownReference(exceptionPointer.asRawComPtr(), IID.IInspectable).close()
        }

        val priorityPointer = ComWrappersSupport.createCCWForObject(TestPriority.High, IID.IInspectable).useAndGetRef()
        try {
            IUnknownReference(priorityPointer.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true).asInspectable().use { inspectable ->
                inspectable.queryInterface(priorityNullableIid()).getOrThrow().close()
                inspectable.queryInterface(IID.IPropertyValue).getOrThrow().use { propertyValue ->
                    assertEquals(2, ValueBoxingInterop.readPropertyValue(propertyValue.pointer.asRawAddress()))
                }
            }
            assertEquals(TestPriority.High, ComWrappersSupport.createRcwForComObject(priorityPointer))
            assertEquals(TestPriority.High, WinRTBindableObjectMarshaller.fromBorrowedAbi(priorityPointer))
        } finally {
            IUnknownReference(priorityPointer.asRawComPtr(), IID.IInspectable).close()
        }

        val visibilityPointer = ComWrappersSupport.createCCWForObject(TestVisibility.Visible, IID.IInspectable).useAndGetRef()
        try {
            IUnknownReference(visibilityPointer.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true).asInspectable().use { inspectable ->
                inspectable.queryInterface(visibilityNullableIid()).getOrThrow().close()
                inspectable.queryInterface(IID.IPropertyValue).getOrThrow().use { propertyValue ->
                    assertEquals(1u, ValueBoxingInterop.readPropertyValue(propertyValue.pointer.asRawAddress()))
                }
            }
            assertEquals(TestVisibility.Visible, ComWrappersSupport.createRcwForComObject(visibilityPointer))
            assertEquals(TestVisibility.Visible, WinRTBindableObjectMarshaller.fromBorrowedAbi(visibilityPointer))
        } finally {
            IUnknownReference(visibilityPointer.asRawComPtr(), IID.IInspectable).close()
        }
    }

    private fun <T : Any> roundTripInspectable(
        marshaler: Marshaler<Any?>,
        value: T,
        assertRoundTrip: (T, T) -> Unit,
    ) {
        val abi = marshaler.fromManaged(value) as RawAddress
        try {
            @Suppress("UNCHECKED_CAST")
            assertRoundTrip(value, marshaler.fromAbi(abi) as T)
        } finally {
            marshaler.disposeAbi(abi)
        }
    }

    @Test
    fun unboxed_delegate_identity_is_not_cached_under_its_outer_reference() {
        // CsWinRT code_writers.h marks boxed delegate marshallers NonWrapping:
        // the returned delegate owns its own COM identity, not the IReference box.
        ComWrappersSupport.clearRegistriesForTests()
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999994"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.INT32,
            runtimeClassName = "Contoso.ChangingProvideInt",
        )
        WinRTValueBoxingRegistration.registerDelegate(TestProvideInt::class, descriptor) { pointer ->
            val reference = WinRTDelegateReference.fromAbi(pointer, descriptor) ?: return@registerDelegate null
            object : TestProvideInt, IWinRTObject {
                override val nativeObject: ComObjectReference get() = reference
                override fun createWinRTDelegateHandle(): WinRTDelegateHandle = error("Native delegate")
                override fun invoke(): Int = reference.invoke(emptyList()) as Int
            }
        }
        val delegates = (1..2).map { value ->
            WinRTDelegateBridge.createDelegate(
                iid = descriptor.interfaceId,
                parameterKinds = descriptor.parameterKinds,
                returnKind = descriptor.returnKind,
            ) { value }
        }
        var current = 0
        var getterResult = KnownHResults.S_OK
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(
                interfaceId = descriptor.referenceInterfaceId,
                methods = listOf(WinRTInspectableMethodDefinition(
                    signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                ) { args ->
                    val result = delegates[current].createReference().use { it.acquireOwnedPointer().asRawAddress() }
                    PlatformAbi.writePointer(args.single() as RawAddress, result)
                    getterResult.value
                }),
            )),
            defaultInterfaceId = descriptor.referenceInterfaceId,
            runtimeClassName = WinRTReferenceTypeNames.boxedReference(requireNotNull(descriptor.runtimeClassName)),
        )
        val projections = mutableListOf<IWinRTObject>()
        try {
            host.createReference(IID.IInspectable).use { outer ->
                val pointer = outer.pointer.asRawAddress()
                val baselineReferences = WinRTInspectableComObject.tryProbeReferenceCount(pointer)
                for (mode in 0..3) {
                    repeat(2) { index ->
                        current = index
                        val value = when (mode) {
                            0 -> ComWrappersSupport.createRcwForComObject(pointer)
                            1 -> WinRTObjectMarshaller.fromAbi(pointer)
                            2 -> ComWrappersSupport.createRcwForOwnedComObject(outer.acquireOwnedPointer().asRawAddress())
                            else -> WinRTObjectMarshaller.fromOwnedAbi(outer.acquireOwnedPointer().asRawAddress())
                        } as TestProvideInt
                        projections += value as IWinRTObject
                        assertEquals(index + 1, value(), "The outer box must be decoded on every read (mode $mode).")
                        assertEquals(baselineReferences, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                    }
                }
                // A failing getter can still write an owned delegate. Translate that
                // HRESULT and release both the output and the transferred outer box.
                delegates[current].createReference().use { witness ->
                    val delegatePointer = witness.pointer.asRawAddress()
                    val before = checkNotNull(WinRTInspectableComObject.tryProbeReferenceCount(delegatePointer))
                    getterResult = KnownHResults.E_NOINTERFACE
                    val failure = assertFailsWith<WinRTRuntimeException> {
                        WinRTObjectMarshaller.fromOwnedAbi(outer.acquireOwnedPointer().asRawAddress())
                    }
                    assertEquals(getterResult, failure.hResult)
                    assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(delegatePointer))
                    assertEquals(baselineReferences, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                }
            }
        } finally {
            projections.forEach { it.nativeObject.close() }
            host.close()
            delegates.forEach { it.close() }
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun generated_delegate_registration_projects_boxed_delegate_reference() {
        ComWrappersSupport.clearRegistriesForTests()
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999995"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.INT32,
            runtimeClassName = "Contoso.ProvideInt",
        )
        WinRTValueBoxingRegistration.registerDelegate(
            type = TestProvideInt::class,
            descriptor = descriptor,
        ) { pointer ->
            val native = WinRTDelegateReference.fromAbi(pointer, descriptor) ?: return@registerDelegate null
            object : TestProvideInt, IWinRTObject {
                override val nativeObject: ComObjectReference
                    get() = native

                override fun createWinRTDelegateHandle(): WinRTDelegateHandle =
                    error("A native delegate projection does not create a managed delegate handle.")

                override fun invoke(): Int = native.invoke(emptyList()) as Int
            }
        }

        val handle = WinRTDelegateBridge.createDelegate(
            iid = descriptor.interfaceId,
            parameterKinds = descriptor.parameterKinds,
            returnKind = descriptor.returnKind,
            runtimeClassName = descriptor.runtimeClassName,
        ) { 37 }
        try {
            handle.createReference().use { delegateReference ->
                delegateReference.asInspectable().use { inspectable ->
                    val projected = WinRTValueBoxing.tryProjectInspectableForRuntimeClassName(
                        inspectable,
                        WinRTReferenceTypeNames.boxedReference(requireNotNull(descriptor.runtimeClassName)),
                    ) as TestProvideInt
                    try {
                        assertEquals(37, projected())
                    } finally {
                        (projected as IWinRTObject).nativeObject.close()
                    }
                }
            }
        } finally {
            handle.close()
        }
    }

    @Test
    fun compact_scalar_exposes_the_complete_inspectable_and_property_surface() {
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        val iid = IID.NullableInt
        val pointer = WinRTReferenceProjection.fromManaged(12345, iid)
        IInspectableReference(pointer.asRawComPtr(), iid).use { reference ->
            if (PlatformValueBox.available && !FeatureSwitches.traceCcw) assertEquals(1u, probeValueBox(pointer))
            else assertNull(probeValueBox(pointer))
            assertEquals(12345, ComWrappersSupport.findObject<Int>(pointer))
            assertEquals(12345, WinRTObjectMarshaller.fromAbi(pointer))
            assertEquals(WinRTValueBoxing.boxedRuntimeClassNameForReferenceInterface(iid), reference.getRuntimeClassName())
            val ids = listOf(IID.IPropertyValue, iid, IID.IStringable, IID.ICustomPropertyProvider,
                IID.IWeakReferenceSource, IID.IMarshal, IID.IAgileObject, IID.IInspectable, IID.IUnknown)
            assertInspectableGetIids(pointer, iid, ids)
            for (id in ids + IID.IReferenceTrackerTarget + IID.IReferenceTrackerExtension) {
                reference.queryInterface(id).getOrThrow().use { assertTrue(it.sameIdentity(reference)) }
            }
            PlatformAbi.confinedScope().use { scope ->
                val out = PlatformAbi.allocateBytes(scope, 16, 8)
                PlatformAbi.writeInt32(out, -1)
                assertEquals(0, ComVtableInvoker.invokeArgs(reference.pointer, 5, out))
                assertEquals(0, PlatformAbi.readInt32(out))
                reference.queryInterface(IID.IStringable).getOrThrow().use {
                    assertEquals(0, ComVtableInvoker.invokeArgs(it.pointer, 6, out))
                    HString.fromHandle(PlatformAbi.readPointer(out), owner = true).use { text ->
                        assertEquals("12345", text.toKString())
                    }
                }
                reference.queryInterface(IID.IPropertyValue).getOrThrow().use {
                    fun get(slot: Int) = ComVtableInvoker.invokeArgs(it.pointer, slot, out)
                    assertEquals(0, get(6))
                    assertEquals(PropertyType.Int32.code, PlatformAbi.readInt32(out))
                    assertEquals(0, get(7))
                    assertEquals(1.toByte(), PlatformAbi.readInt8(out))
                    assertEquals(0, get(11))
                    assertEquals(12345, PlatformAbi.readInt32(out))
                    assertEquals(0, get(13))
                    assertEquals(12345L, PlatformAbi.readInt64(out))
                    assertEquals(TYPE_E_TYPEMISMATCH, get(18))
                    assertEquals(TYPE_E_TYPEMISMATCH, ComVtableInvoker.invokeArgs(it.pointer, 44, out, out))
                    assertEquals(KnownHResults.E_POINTER.value, ComVtableInvoker.invokeArgs(it.pointer, 11, RawAddress.Null))
                    assertEquals(12345, WinRTObjectMarshaller.fromAbi(it.pointer.asRawAddress()))
                }
            }
        }
    }

    @Test
    fun retained_arguments_survive_overlapping_checkouts_and_overflow() {
        if (!PlatformValueBox.available || FeatureSwitches.traceCcw) return
        val factory = WinRTReferenceProjection.prepareStructArgument<Int>(IID.NullableInt)
        val retained = mutableListOf<RawAddress>()
        try {
            repeat(3) { value ->
                factory.create(value).use {
                    WinRTPlatformApi.addRefRaw(it.abi)
                    retained.add(it.abi)
                }
            }
            repeat(8) { factory.create(42).close() }
            retained.forEachIndexed { value, pointer ->
                assertEquals(1u, probeValueBox(pointer))
                assertEquals(value, WinRTReferenceProjection.fromAbi(pointer, IID.NullableInt))
            }
        } finally {
            retained.forEach { WinRTPlatformApi.releaseRaw(it) }
        }
        retained.forEach { assertNull(probeValueBox(it)) }
    }

    @Test
    fun expired_weak_and_copied_argument_cannot_reach_a_reused_box() {
        if (!PlatformValueBox.available || FeatureSwitches.traceCcw) return
        val factory = WinRTReferenceProjection.prepareStructArgument<Int>(IID.NullableInt)
        val first = factory.create(123)
        val stale = first
        val initial = first.abi
        val weak = IUnknownReference(initial.asRawComPtr(), IID.NullableInt, preventReleaseOnDispose = true).use {
            assertNotNull(it.tryGetWeakReference())
        }
        weak.use {
            assertNotNull(it.resolve(IID.NullableInt)).use { resolved ->
                assertEquals(initial, resolved.pointer.asRawAddress())
            }
            first.close()
            repeat(512) { index ->
                factory.create(index).use { next ->
                    assertEquals(initial, next.abi)
                    stale.close()
                    assertNull(it.resolve(IID.NullableInt))
                    assertEquals(index, WinRTReferenceProjection.fromAbi(next.abi, IID.NullableInt))
                }
            }
        }
        val burst = List(32) { factory.create(it) }
        try {
            burst.forEachIndexed { index, box -> assertEquals(index, WinRTObjectMarshaller.fromAbi(box.abi)) }
        } finally {
            burst.forEach { it.close() }
        }
    }

    @Test
    fun retained_box_keeps_its_layout_after_descriptor_eviction() {
        if (!PlatformRuntime.isWindows) return
        val iid = IID.IReferenceOfPoint
        ComWrappersSupport.clearRegistriesForTests()
        try {
            WinRTValueBoxingRegistration.registerPackedStruct(ProjectedPoint::class, "Windows.Foundation.Point",
                "struct(Windows.Foundation.Point;f4;f4)", ProjectedPoint.Metadata, emptyArray<ProjectedPoint>()::class)
            val point = ProjectedPoint(3f, -7f)
            val p = WinRTReferenceProjection.createStructArgument(point, iid).use {
                WinRTPlatformApi.addRefRaw(it.abi)
                it.abi
            }
            try {
                if (PlatformValueBox.available && !FeatureSwitches.traceCcw) {
                    assertEquals(1u, probeValueBox(p))
                    ComWrappersSupport.clearRegistriesForTests()
                    PlatformFinalization.drain()
                    assertEquals(point, WinRTObjectMarshaller.fromAbi(p))
                }
                assertEquals(point, WinRTReferenceProjection.fromAbi(p, 8, 4, ProjectedPoint.Metadata::read))
            } finally {
                assertEquals(0u, WinRTPlatformApi.releaseRaw(p))
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun compact_boxes_preserve_scalar_bits_guids_and_registered_enums() {
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        try {
            registerEnumDescriptors()
            val values = listOf(
                IID.NullableSByte to (-120).toByte(), IID.NullableByte to UByte.MAX_VALUE,
                IID.NullableShort to Short.MIN_VALUE, IID.NullableUShort to UShort.MAX_VALUE,
                IID.NullableUInt to UInt.MAX_VALUE, IID.NullableLong to Long.MIN_VALUE,
                IID.NullableULong to ULong.MAX_VALUE, IID.NullableFloat to -0.0f,
                IID.NullableDouble to Double.fromBits(0x7ff8000000000012L), IID.NullableChar to 'Ω',
                IID.NullableBool to true, IID.NullableGuid to IID.IReferenceOfPoint,
                IID.NullableDateTimeOffset to Instant.fromEpochSeconds(1234567),
                IID.NullableTimeSpan to (-3).seconds, priorityNullableIid() to TestPriority.High,
            )
            for ((iid, value) in values) {
                val pointer = WinRTReferenceProjection.fromManaged(value, iid)
                try {
                    if (PlatformValueBox.available && !FeatureSwitches.traceCcw) assertEquals(1u, probeValueBox(pointer), iid.toString())
                    val result = WinRTObjectMarshaller.fromAbi(pointer)
                    assertEquals(value, result)
                    if (value is Double) assertEquals(value.toRawBits(), (result as Double).toRawBits())
                    if (value !is TestPriority) assertEquals(value, WinRTReferenceProjection.fromAbi(pointer, iid))
                } finally {
                    WinRTPlatformApi.releaseRaw(pointer)
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun concurrent_argument_scopes_keep_their_own_values() = runBlocking {
        if (!PlatformValueBox.available || FeatureSwitches.traceCcw) return@runBlocking
        val factory = WinRTReferenceProjection.prepareStructArgument<Int>(IID.NullableInt)
        val tasks = List(4) { worker ->
            async(Dispatchers.Default) {
                repeat(256) { iteration ->
                    val value = worker * 1000 + iteration
                    val argument = factory.create(value)
                    val p = argument.abi
                    WinRTPlatformApi.addRefRaw(p)
                    argument.close()
                    try {
                        assertEquals(value, WinRTReferenceProjection.fromAbi(p, IID.NullableInt))
                    } finally {
                        assertEquals(0u, WinRTPlatformApi.releaseRaw(p))
                    }
                }
            }
        }
        tasks.forEach { it.await() }
    }

    private data class StringPair(val left: String, val number: Int, val right: String)

    @Test
    fun string_slots_survive_independent_reads_and_pool_reuse() {
        if (!PlatformRuntime.isWindows) return
        val adapter = object : NativeStructAdapter<StringPair> {
            override val layout = NativeStructLayout.sequential(
                NativeScalarFieldSpec("left", NativeStructScalarKind.ADDRESS),
                NativeScalarFieldSpec("number", NativeStructScalarKind.INT32),
                NativeScalarFieldSpec("right", NativeStructScalarKind.ADDRESS),
            )
            override fun read(source: RawAddress) = StringPair(
                NativeStringMarshaller.fromAbi(PlatformAbi.readPointer(source)),
                PlatformAbi.readInt32(PlatformAbi.slice(source, 8, 4)),
                NativeStringMarshaller.fromAbi(PlatformAbi.readPointerAt(source, 2)),
            )
            override fun write(value: StringPair, destination: RawAddress) {
                PlatformAbi.zeroBytes(destination, layout.sizeBytes)
                writeOwnedHString(destination, value.left)
                try {
                    PlatformAbi.writeInt32(PlatformAbi.slice(destination, 8, 4), value.number)
                    writeOwnedHString(PlatformAbi.slice(destination, 16, 8), value.right)
                } catch (failure: Throwable) {
                    disposeAbi(destination)
                    throw failure
                }
            }
            override fun disposeAbi(source: RawAddress) {
                NativeStringMarshaller.disposeAbi(PlatformAbi.readPointer(source))
                NativeStringMarshaller.disposeAbi(PlatformAbi.readPointerAt(source, 2))
            }
        }
        try {
            WinRTValueBoxingRegistration.registerHStringStruct(StringPair::class, "Test.StringPair",
                "struct(Test.StringPair;string;i4;string)", adapter, emptyArray<StringPair>()::class, 5)
            val iid = assertNotNull(ValueBoxingMetadata.referenceInterfaceIdForValue(StringPair("", 0, "")))
            val factory = WinRTReferenceProjection.prepareStructArgument<StringPair>(iid)
            val compact = PlatformValueBox.available && !FeatureSwitches.traceCcw
            var previous: RawAddress? = null
            PlatformAbi.confinedScope().use { scope ->
                val out = PlatformAbi.allocateBytes(scope, 24, 8)
                repeat(80) { i ->
                    val value = StringPair(if (i % 2 == 0) "" else "left$i", i, if (i % 3 == 0) "" else "right$i")
                    val weak = factory.create(value).use { argument ->
                        val p = argument.abi
                        if (compact) {
                            assertEquals(1u, probeValueBox(p))
                            previous?.let { assertEquals(it, p) }
                        } else assertNull(probeValueBox(p))
                        previous = p
                        repeat(2) {
                            assertEquals(0, ComVtableInvoker.invokeArgs(p.asRawComPtr(), 6, out))
                            try {
                                assertEquals(value, adapter.read(out))
                                assertEquals(value.left.isEmpty(), PlatformAbi.readPointer(out) == RawAddress.Null)
                            } finally {
                                adapter.disposeAbi(out)
                            }
                        }
                        assertEquals(value, WinRTReferenceProjection.fromAbi(p, iid))
                        IUnknownReference(p.asRawComPtr(), iid, preventReleaseOnDispose = true).use { ref ->
                            for ((id, slot) in listOf(IID.IStringable to 6, IID.ICustomPropertyProvider to 8)) {
                                ref.queryInterface(id).getOrThrow().use { face ->
                                    assertEquals(0, ComVtableInvoker.invokeArgs(face.pointer, slot, out))
                                    HString.fromHandle(PlatformAbi.readPointer(out), owner = true).use {
                                        assertEquals(value.toString(), it.toKString())
                                    }
                                }
                            }
                            assertNotNull(ref.tryGetWeakReference())
                        }
                    }
                    weak.use { if (compact) assertNull(it.resolve(iid)) }
                    assertNull(probeValueBox(assertNotNull(previous)))
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun checked_out_boxes_keep_the_type_alive_after_descriptor_release() {
        if (!PlatformValueBox.available) return
        PlatformAbi.confinedScope().use { scope ->
            val ids = PlatformAbi.allocateBytes(scope, 12 * 16L, 8)
            val type = PlatformValueBox.prepare(ids.value, 0, 8, 0, -1, 8)
            assertTrue(type != 0L)
            val data = PlatformAbi.allocatePointerSlot(scope)
            val boxes = List(40) { i ->
                writeOwnedHString(data, "value$i")
                RawAddress(PlatformValueBox.bytes(type, data.value)).also { assertTrue(it != RawAddress.Null) }
            }
            PlatformValueBox.release(type)
            for ((i, box) in boxes.withIndex()) {
                try {
                    assertEquals(0, ComVtableInvoker.invokeArgs(box.asRawComPtr(), 6, data))
                    assertEquals("value$i", consumeOwnedHString(PlatformAbi.readPointer(data)))
                } finally {
                    assertEquals(0u, WinRTPlatformApi.releaseRaw(box))
                }
            }
        }
    }

    @Test
    fun compact_box_rejects_masks_extending_past_the_payload() {
        if (!PlatformValueBox.available) return
        PlatformAbi.confinedScope().use { scope ->
            val ids = PlatformAbi.allocateBytes(scope, 12 * 16L, 8)
            for (slot in 0..3) {
                val flags = 8 shl slot
                val size = (slot + 1) * 8
                assertEquals(0L, PlatformValueBox.prepare(ids.value, 0, size - 1, 0, -1, flags))
                val type = PlatformValueBox.prepare(ids.value, 0, size, 0, -1, flags)
                assertTrue(type != 0L)
                try {
                    assertEquals(0L, PlatformValueBox.scalar(type, 0))
                } finally {
                    PlatformValueBox.release(type)
                }
            }
        }
    }

    private data class NonBlittable(val text: String)

    @Test
    fun structs_owning_hstrings_transfer_a_fresh_string_on_each_read() {
        if (!PlatformRuntime.isWindows) return
        val adapter = object : NativeStructAdapter<NonBlittable> {
            override val layout = NativeStructLayout.sequential(NativeScalarFieldSpec("text", NativeStructScalarKind.ADDRESS))
            override fun read(source: RawAddress) = NonBlittable(NativeStringMarshaller.fromAbi(PlatformAbi.readPointer(source)))
            override fun write(value: NonBlittable, destination: RawAddress) =
                PlatformAbi.writePointer(destination, NativeStringMarshaller.toOwnedAbi(value.text))
            override fun disposeAbi(source: RawAddress) = NativeStringMarshaller.disposeAbi(PlatformAbi.readPointer(source))
        }
        try {
            WinRTValueBoxingRegistration.registerStruct(NonBlittable::class, "Test.NonBlittable",
                "struct(Test.NonBlittable;string)", adapter)
            val value = NonBlittable("owned")
            val iid = assertNotNull(ValueBoxingMetadata.referenceInterfaceIdForValue(value))
            WinRTReferenceProjection.prepareStructArgument<NonBlittable>(iid).create(value).use { argument ->
                assertNull(probeValueBox(argument.abi))
                repeat(2) { assertEquals(value, WinRTReferenceProjection.fromAbi(argument.abi, iid)) }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    private fun assertInspectableGetIids(
        pointer: RawAddress,
        interfaceId: Guid,
        expected: List<Guid>,
    ) {
        IInspectableReference(pointer.asRawComPtr(), interfaceId, preventReleaseOnDispose = true).use { inspectable ->
            PlatformAbi.confinedScope().use { scope ->
                val countOut = PlatformAbi.allocateInt32Slot(scope)
                val idsOut = PlatformAbi.allocatePointerSlot(scope)
                val hr = ComVtableInvoker.invokeArgs(
                    instance = inspectable.pointer,
                    slot = IInspectableVftblSlots.GetIids,
                    arg0 = countOut,
                    arg1 = idsOut,
                )
                HResult(hr).requireSuccess()
                val ids = PlatformAbi.readPointer(idsOut)
                try {
                    val count = PlatformAbi.readInt32(countOut)
                    val actual = (0 until count).map { index ->
                        PlatformAbi.readGuid(
                            PlatformAbi.slice(
                                ids,
                                index.toLong() * Guid.BYTE_SIZE,
                                Guid.BYTE_SIZE.toLong(),
                            ),
                        )
                    }
                    assertEquals(expected, actual)
                } finally {
                    WinRTPlatformApi.coTaskMemFreeRaw(ids)
                }
            }
        }
    }

    private fun projectBoxedValueByRuntimeClassName(
        value: Any,
        expectedRuntimeClassName: String,
    ): Any? {
        val pointer = ComWrappersSupport.createCCWForObject(value, IID.IInspectable).useAndGetRef()
        return try {
            IInspectableReference(pointer.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true).use { inspectable ->
                val runtimeClassName = requireNotNull(inspectable.getRuntimeClassName())
                assertEquals(expectedRuntimeClassName, runtimeClassName)
                WinRTValueBoxing.tryProjectInspectableForRuntimeClassName(inspectable, runtimeClassName)
            }
        } finally {
            IUnknownReference(pointer.asRawComPtr(), IID.IInspectable).close()
        }
    }

    private fun projectSyntheticNullableInt(runtimeClassName: String): Any? {
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(ValueBoxingInterop.createReferenceInterfaceDefinition(IID.NullableInt, 99)),
            defaultInterfaceId = IID.NullableInt,
            runtimeClassName = runtimeClassName,
        )
        val reference = host.createReference(IID.IInspectable)
        return try {
            reference.asInspectable().use { inspectable ->
                tryProjectInspectableValue(inspectable, runtimeClassName)
            }
        } finally {
            reference.close()
            host.close()
        }
    }

    private fun registerProjectedPointBoxing() {
        WinRTValueBoxingRegistration.registerStruct(
            type = ProjectedPoint::class,
            projectedTypeName = "Windows.Foundation.Point",
            signature = "struct(Windows.Foundation.Point;f4;f4)",
            adapter = ProjectedPoint.Metadata,
            arrayType = emptyArray<ProjectedPoint>()::class,
        )
    }

    private object UnknownReferenceArrayElement

    private data class ProjectedPoint(
        val x: Float,
        val y: Float,
    ) {
        companion object Metadata : NativeStructAdapter<ProjectedPoint> {
            override val layout: NativeStructLayout =
                NativeStructLayout.sequential(
                    NativeScalarFieldSpec("x", NativeStructScalarKind.FLOAT32),
                    NativeScalarFieldSpec("y", NativeStructScalarKind.FLOAT32),
                )

            override fun read(source: RawAddress): ProjectedPoint =
                ProjectedPoint(
                    x = PlatformAbi.readFloat(layout.slice(source, "x")),
                    y = PlatformAbi.readFloat(layout.slice(source, "y")),
                )

            override fun write(value: ProjectedPoint, destination: RawAddress) {
                PlatformAbi.writeFloat(layout.slice(destination, "x"), value.x)
                PlatformAbi.writeFloat(layout.slice(destination, "y"), value.y)
            }
        }
    }

    private class TestCloseable : AutoCloseable {
        var closed: Boolean = false

        override fun close() {
            closed = true
        }
    }

    private interface TestProvideInt : WinRTProjectedDelegate {
        operator fun invoke(): Int
    }

    private enum class TestPriority(
        val abiValue: Int,
    ) {
        Low(0),
        High(2),
    }

    private enum class TestVisibility(
        val abiValue: UInt,
    ) {
        Hidden(0u),
        Visible(1u),
        Archived(2u),
    }

    private fun registerEnumDescriptors() {
        WinRTTypeRegistry.register<TestPriority>(
            projectedTypeName = "Contoso.Priority",
            signature = "enum(Contoso.Priority;i4)",
            enumAbiValue = { it.abiValue },
            enumEntries = TestPriority.entries.toTypedArray(),
            isWindowsRuntimeType = true,
        )
        WinRTTypeRegistry.register<TestVisibility>(
            projectedTypeName = "Contoso.Visibility",
            signature = "enum(Contoso.Visibility;u4)",
            enumAbiValue = { it.abiValue.toInt() },
            enumEntries = TestVisibility.entries.toTypedArray(),
            isWindowsRuntimeType = true,
        )
    }

    private fun priorityNullableIid(): Guid =
        ParameterizedInterfaceId.createFromSignature(
            "pinterface({${boxedReferenceGenericInterface.lowercase()}};enum(Contoso.Priority;i4))",
        )

    private fun visibilityNullableIid(): Guid =
        ParameterizedInterfaceId.createFromSignature(
            "pinterface({${boxedReferenceGenericInterface.lowercase()}};enum(Contoso.Visibility;u4))",
        )
}
