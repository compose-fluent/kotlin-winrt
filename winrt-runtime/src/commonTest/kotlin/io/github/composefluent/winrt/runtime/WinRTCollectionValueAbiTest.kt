package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Independent ABI fixtures for CsWinRT IListMethods<T,TAbi> and IDictionaryMethods<K,KAbi,V,VAbi>. */
class WinRTCollectionValueAbiTest {
    private data class TextRecord(val text: String)
    private data class RangeRecord(val start: Int, val length: Int)
    private data class PackedColor(val rgba: Int)

    @Test
    fun packed_struct_vector_and_map_arguments_pass_packed_register_words() {
        val name = "Test.CollectionRange"
        val signature = WinRTTypeSignature.struct(name, WinRTTypeSignature.int32(), WinRTTypeSignature.int32())
        val struct = object : NativeStructAdapter<RangeRecord> {
            override val layout = NativeStructLayout.sequential(
                NativeScalarFieldSpec("Start", NativeStructScalarKind.INT32),
                NativeScalarFieldSpec("Length", NativeStructScalarKind.INT32),
            )
            override fun read(source: RawAddress) =
                RangeRecord(PlatformAbi.readInt32(source), PlatformAbi.readInt32(RawAddress(source.value + 4)))
            override fun write(value: RangeRecord, destination: RawAddress) {
                PlatformAbi.writeInt32(destination, value.start)
                PlatformAbi.writeInt32(RawAddress(destination.value + 4), value.length)
            }
        }
        WinRTValueBoxingRegistration.registerPackedStruct(
            RangeRecord::class, name, signature.render(), struct, emptyArray<RangeRecord>()::class,
        ) { (start, length) -> (length.toLong() shl 32) or start.toUInt().toLong() }
        val adapter = WinRTReferenceValueAdapters.valueType(RangeRecord::class, name, signature)
        val range = RangeRecord(28, 11)
        assertEquals(ComAbiValueKind.Int64, adapter.valueAbi?.collectionArgumentKind)
        assertEquals(ComAbiValueKind.Struct(struct.layout.abiLayout), adapter.elementAbiKind)
        adapter.withElementWord(range) { word ->
            assertEquals(0x0000000b0000001cL, word)
        }
        assertNativeVector(adapter, RangeRecord(0, 1), range, ComAbiValueKind.Struct(struct.layout.abiLayout),
            { address, value -> struct.write(value, address) }, { struct.read(it as RawAddress) })

        val colorName = "Test.CollectionPackedColor"
        val colorSignature = WinRTTypeSignature.struct(colorName, WinRTTypeSignature.int32())
        val colorStruct = object : NativeStructAdapter<PackedColor> {
            override val layout = NativeStructLayout.sequential(
                NativeScalarFieldSpec("Rgba", NativeStructScalarKind.INT32),
            )
            override fun read(source: RawAddress) = PackedColor(PlatformAbi.readInt32(source))
            override fun write(value: PackedColor, destination: RawAddress) {
                PlatformAbi.writeInt32(destination, value.rgba)
            }
        }
        WinRTValueBoxingRegistration.registerPackedStruct(
            PackedColor::class, colorName, colorSignature.render(), colorStruct, emptyArray<PackedColor>()::class,
        ) { it.rgba.toUInt().toLong() }
        val colorAdapter = WinRTReferenceValueAdapters.valueType(PackedColor::class, colorName, colorSignature)
        assertEquals(ComAbiValueKind.Int32, colorAdapter.valueAbi?.collectionArgumentKind)
        assertNativeVector(colorAdapter, PackedColor(0x11223344), PackedColor(0x7f665544),
            ComAbiValueKind.Struct(colorStruct.layout.abiLayout),
            { address, value -> colorStruct.write(value, address) }, { colorStruct.read(it as RawAddress) })

        // Verify outgoing packed-struct key+value calls against a managed COM IMap host
        // whose inbound vtable expects by-value Struct carriers.
        val mapId = WinRTCollectionInterfaceIds.map(signature, colorSignature)
        val backing = mutableMapOf(RangeRecord(0, 1) to PackedColor(0x01020304))
        WinRTMapReference(WinRTDictionaryProjection.fromManaged(backing, adapter, colorAdapter), mapId).use { map ->
            assertTrue(map.hasElementKey(RangeRecord(0, 1), adapter))
            assertEquals(PackedColor(0x01020304), map.lookupElement(RangeRecord(0, 1), adapter, colorAdapter))
            map.insertElement(range, PackedColor(0x7f665544), adapter, colorAdapter)
            assertEquals(PackedColor(0x7f665544), backing[range])
            assertEquals(PackedColor(0x7f665544), map.lookupElement(range, adapter, colorAdapter))
        }
    }

    private enum class ChainResult(val abiValue: Int) { Untrusted(1), Expired(3), InvalidName(7) }

    private enum class Flags(override val abiValue: UInt) : WinRTUInt32EnumValue {
        High(0x80000000u), All(UInt.MAX_VALUE),
    }

    @Test
    fun unsigned_enum_vectors_keep_the_high_bit_in_both_directions() {
        val name = "Test.CollectionFlags"
        val signature = WinRTTypeSignature.enum(name, WinRTTypeSignature.uint32())
        Projections.registerUInt32EnumType(Flags::class, name, signature.render(), Flags.entries.toTypedArray())
        assertNativeVector(
            WinRTReferenceValueAdapters.valueType(Flags::class, name, signature),
            Flags.High, Flags.All, ComAbiValueKind.Int32,
            { address, flag -> PlatformAbi.writeInt32(address, flag.abiValue.toInt()) },
            { argument -> Flags.entries.single { it.abiValue == (argument as Int).toUInt() } },
        )
    }

    @Test
    fun nullable_object_vector_transports_a_boxed_integer_and_null_as_pointers() {
        for (element in listOf(42, null)) {
            assertNativeVector(
                WinRTReferenceValueAdapters.object_, null, element, ComAbiValueKind.Pointer,
                { address, _ -> PlatformAbi.writePointer(address, PlatformAbi.nullPointer) },
                { argument -> WinRTObjectMarshaller.fromAbi(argument as RawAddress) },
            )
        }
    }

    @Test
    fun collection_callback_scalar_arguments_preserve_abi_carriers() {
        val single = WinRTReferenceValueAdapters.valueType(Float::class, "Single", WinRTTypeSignature.float32())
        val double = WinRTReferenceValueAdapters.valueType(Double::class, "Double", WinRTTypeSignature.float64())
        val unsigned = WinRTReferenceValueAdapters.valueType(UInt::class, "UInt32", WinRTTypeSignature.uint32())
        val boolean = WinRTReferenceValueAdapters.valueType(Boolean::class, "Boolean", WinRTTypeSignature.boolean())
        val nanBits = 0xffc01234u.toInt()
        assertEquals(nanBits, single.readElementArgument(Float.fromBits(nanBits)).toRawBits())
        assertEquals(Long.MIN_VALUE, double.readElementArgument(-0.0).toRawBits())
        assertEquals(UInt.MAX_VALUE, unsigned.readElementArgument(-1))
        assertTrue(boolean.readElementArgument(0x80.toByte()))
        assertFailsWith<ClassCastException> { double.readElementArgument(1L) }
    }

    @Test
    @OptIn(InternalWinRTApi::class)
    fun registered_struct_elements_share_layout_and_owned_field_cleanup_with_arrays() {
        var disposed = 0
        var failDisposal = false
        val struct = object : NativeStructAdapter<TextRecord> {
            override val layout = NativeStructLayout.sequential(NativeScalarFieldSpec("Text", NativeStructScalarKind.ADDRESS))
            override fun read(source: RawAddress) = TextRecord(NativeStringMarshaller.fromAbi(PlatformAbi.readPointer(source)))
            override fun write(value: TextRecord, destination: RawAddress) {
                PlatformAbi.writePointer(destination, NativeStringMarshaller.toOwnedAbi(value.text))
                if (value.text == "partial") error("failed after writing an owned field")
            }
            override fun disposeAbi(source: RawAddress) {
                disposed++
                NativeStringMarshaller.disposeAbi(PlatformAbi.readPointer(source))
                if (failDisposal) error("release $disposed")
            }
        }
        val signature = WinRTTypeSignature.struct("Test.CollectionTextRecord", WinRTTypeSignature.string())
        WinRTValueBoxingRegistration.registerStruct(TextRecord::class, "Test.CollectionTextRecord", signature.render(), struct)
        val adapter = WinRTReferenceValueAdapters.valueType(TextRecord::class, "Test.CollectionTextRecord", signature)
        assertNativeVector(adapter, TextRecord("first"), TextRecord("second"), ComAbiValueKind.Struct(NativeAbiLayout.ADDRESS),
            { address, value -> struct.write(value, address) }, { struct.read(it as RawAddress) })
        assertEquals(2, disposed)
        val marshaler = Marshaler.referenceValueAdapter(adapter)
        val decoded = marshaler.createMarshalerArray(arrayOf(TextRecord("a"), TextRecord("b")))!!.use { array ->
            marshaler.fromAbiArray(array.length, array.data)
        }
        assertEquals(4, disposed)
        assertEquals(listOf(TextRecord("a"), TextRecord("b")), decoded)

        // Both an instance-bound vector view and a host-bound map borrow the struct
        // carrier provided by the upcall. The caller disposes its HSTRING exactly once.
        val item = TextRecord("needle")
        val viewId = WinRTCollectionInterfaceIds.vectorView(signature)
        WinRTVectorViewReference(WinRTReadOnlyListProjection.fromManaged(listOf(item), adapter), viewId).use { view ->
            assertEquals(0, WinRTVectorViewListAdapter(view, adapter).indexOf(item))
        }
        val ints = WinRTReferenceValueAdapters.valueType(Int::class, "Int32", WinRTTypeSignature.int32())
        val mapId = WinRTCollectionInterfaceIds.map(signature, ints.typeSignature)
        WinRTMapReference(WinRTDictionaryProjection.fromManaged(mutableMapOf(item to 1), adapter, ints), mapId).use { map ->
            assertTrue(map.hasElementKey(item, adapter))
        }
        assertEquals(6, disposed)
        PlatformAbi.confinedScope().use { scope ->
            val data = PlatformAbi.allocatePointerArray(scope, 2)
            assertFailsWith<IllegalStateException> {
                marshaler.copyManagedArray(arrayOf(TextRecord("first"), TextRecord("partial")), data)
            }
            assertEquals(8, disposed)
            repeat(2) { assertTrue(PlatformAbi.isNull(PlatformAbi.readPointerAt(data, it))) }
        }
        val owned = marshaler.createMarshalerArray(arrayOf(TextRecord("x"), TextRecord("y")))!!
        failDisposal = true
        val first = assertFailsWith<IllegalStateException> { owned.close() }
        failDisposal = false
        owned.close()
        assertEquals(10, disposed)
        assertEquals("release 9", first.message)
        assertEquals("release 10", first.suppressedExceptions.single().message)
        assertFailsWith<IllegalStateException> {
            marshaler.createFillArray(2).use { array ->
                repeat(2) { assertTrue(PlatformAbi.isNull(PlatformAbi.readPointerAt(array.data, it))) }
                struct.write(TextRecord("partial"), array.data)
            }
        }
        assertEquals(12, disposed)
    }

    @Test
    fun native_vector_values_use_actual_scalar_and_struct_carriers() {
        assertNativeVector(
            WinRTReferenceValueAdapters.valueType(UByte::class, "UInt8", WinRTTypeSignature.uint8()),
            0xfeu.toUByte(), 0x81u.toUByte(), ComAbiValueKind.Int8,
            { address, value -> PlatformAbi.writeInt8(address, value.toByte()) }, { (it as Byte).toUByte() },
        )
        assertNativeVector(
            WinRTReferenceValueAdapters.valueType(Double::class, "Double", WinRTTypeSignature.float64()),
            0.0, 2.5, ComAbiValueKind.Double, PlatformAbi::writeDouble, { it as Double },
        )
        assertNativeVector(
            WinRTReferenceValueAdapters.valueType(Int::class, "Int32", WinRTTypeSignature.int32()),
            -7, 42, ComAbiValueKind.Int32, PlatformAbi::writeInt32, { it as Int },
        )
        val first = Guid("01234567-89AB-CDEF-0123-456789ABCDEF")
        val second = Guid("FEDCBA98-7654-3210-FEDC-BA9876543210")
        assertNativeVector(
            WinRTReferenceValueAdapters.valueType(Guid::class, "Guid", WinRTTypeSignature.guidValue()),
            first, second, ComAbiValueKind.Struct(NativeAbiLayout.GUID),
            { address, value -> PlatformAbi.writeGuid(address, value) }, { PlatformAbi.readGuid(it as RawAddress) },
        )
    }

    @Test
    fun enum_vector_elements_use_their_int32_abi_value() {
        // #31: an IReference<T> box passed to IVector<ChainValidationResult>.Append failed with E_INVALIDARG.
        val name = "Test.CollectionChainResult"
        Projections.registerEnumType(ChainResult::class, name, "enum($name;i4)", ChainResult::abiValue, ChainResult.entries.toTypedArray())
        val adapter = WinRTReferenceValueAdapters.valueType(ChainResult::class, name, WinRTTypeSignature.enum(name, WinRTTypeSignature.int32()))
        // The vtable fixture stores the raw i4 arguments a native IVector<T> receives.
        val stored = mutableListOf<Int>()
        PlatformAbi.confinedScope().use { scope ->
            ComAbiInteropBridge.createRawInt32Callback(listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Int32, ComAbiValueKind.Pointer)) { args ->
                PlatformAbi.writeInt32(args[2] as RawAddress, stored[args[1] as Int])
                KnownHResults.S_OK.value
            }.use { getAt ->
                ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Int32, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                ) { args ->
                    val index = stored.indexOf(args[1] as Int)
                    PlatformAbi.writeInt32(args[2] as RawAddress, maxOf(index, 0))
                    PlatformAbi.writeInt8(args[3] as RawAddress, if (index >= 0) 1 else 0)
                    KnownHResults.S_OK.value
                }.use { indexOf ->
                    ComAbiInteropBridge.createRawInt32Callback(listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Int32)) { args ->
                        stored += args[1] as Int
                        KnownHResults.S_OK.value
                    }.use { append ->
                        val vtable = PlatformAbi.allocatePointerArray(scope, 14)
                        PlatformAbi.writePointerAt(vtable, WinRTCollectionSlots.VectorGetAt, getAt.pointer)
                        PlatformAbi.writePointerAt(vtable, 9, indexOf.pointer)
                        PlatformAbi.writePointerAt(vtable, WinRTCollectionSlots.VectorAppend, append.pointer)
                        val instance = PlatformAbi.allocatePointerSlot(scope)
                        PlatformAbi.writePointer(instance, vtable)
                        val vector = WinRTVectorReference(instance, WinRTCollectionInterfaceIds.vector(adapter.typeSignature), true)
                        WinRTVectorListAdapter(vector, adapter, adapter::createInputMarshaler).use { list ->
                            list.add(ChainResult.Untrusted)
                            list.add(ChainResult.InvalidName)
                            assertEquals(listOf(1, 7), stored)
                            assertTrue(ChainResult.InvalidName in list)
                            assertFalse(ChainResult.Expired in list)
                            assertEquals(1, list.indexOf(ChainResult.InvalidName))
                            assertEquals(ChainResult.InvalidName, list[1])
                        }
                    }
                }
            }
        }
    }

    private fun <T> assertNativeVector(
        adapter: WinRTReferenceValueAdapter<T>, first: T, second: T, nativeKind: ComAbiValueKind,
        write: (RawAddress, T) -> Unit, readArgument: (Any?) -> T,
    ) {
        // Vtable fixture writes actual native bytes, never invoking the Kotlin CCW marshaler.
        PlatformAbi.confinedScope().use { scope ->
            var appended: T? = null
            var appendCalls = 0
            ComAbiInteropBridge.createRawInt32Callback(listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Int32, ComAbiValueKind.Pointer)) { args ->
                write(args[2] as RawAddress, first)
                KnownHResults.S_OK.value
            }.use { getAt ->
                ComAbiInteropBridge.createRawInt32Callback(listOf(ComAbiValueKind.Pointer, nativeKind)) { args ->
                    appended = readArgument(args[1])
                    appendCalls++
                    KnownHResults.S_OK.value
                }.use { append ->
                    val vtable = PlatformAbi.allocatePointerArray(scope, 14)
                    PlatformAbi.writePointerAt(vtable, 6, getAt.pointer)
                    PlatformAbi.writePointerAt(vtable, 13, append.pointer)
                    val instance = PlatformAbi.allocatePointerSlot(scope)
                    PlatformAbi.writePointer(instance, vtable)
                    val vector = WinRTVectorReference(instance, WinRTCollectionInterfaceIds.vector(adapter.typeSignature), true)
                    WinRTVectorListAdapter(vector, adapter, adapter::createInputMarshaler).use { list ->
                        assertEquals(first, list[0])
                        list.add(second)
                        assertEquals(1, appendCalls)
                        assertEquals(second, appended)
                    }
                }
            }
        }
    }

    @Test
    fun ccw_get_many_and_replace_all_use_int32_array_stride() {
        val adapter = WinRTReferenceValueAdapters.valueType(Int::class, "Int32", WinRTTypeSignature.int32())
        val values = mutableListOf(11, 22, 33)
        val iid = WinRTCollectionInterfaceIds.vector(adapter.typeSignature)
        IUnknownReference(WinRTListProjection.fromManaged(values, adapter).asRawComPtr(), iid).use { reference ->
            PlatformAbi.confinedScope().use { scope ->
                val data = PlatformAbi.allocateBytes(scope, 12, 4)
                val count = PlatformAbi.allocateInt32Slot(scope)
                HResult(ComVtableInvoker.invokeArgs(reference.pointer, 16, 0u, 3, data, count)).requireSuccess()
                assertEquals(3, PlatformAbi.readInt32(count))
                assertEquals(listOf(11, 22, 33), (0..2).map { PlatformAbi.readInt32(PlatformAbi.slice(data, it * 4L, 4)) })
                PlatformAbi.writeInt32(data, 99)
                HResult(ComVtableInvoker.invokeArgs(reference.pointer, 17, 1, data)).requireSuccess()
                assertEquals(listOf(99), values)
            }
        }
    }

    @Test
    fun value_key_and_value_dictionary_calls_use_typed_arguments() {
        val key = WinRTReferenceValueAdapters.valueType(Int::class, "Int32", WinRTTypeSignature.int32())
        val value = WinRTReferenceValueAdapters.valueType(Double::class, "Double", WinRTTypeSignature.float64())
        val managed = linkedMapOf(1 to 1.5)
        val iid = WinRTCollectionInterfaceIds.map(key.typeSignature, value.typeSignature)
        IUnknownReference(WinRTDictionaryProjection.fromManaged(managed, key, value).asRawComPtr(), iid).use { reference ->
            val projected = WinRTDictionaryProjection.fromAbi(reference.acquireOwnedPointer().asRawAddress(), key, value)!!
            (projected as AutoCloseable).use {
                assertEquals(1.5, projected[1])
                projected[2] = 2.5
                assertTrue(projected.containsKey(2))
                assertEquals(2.5, projected.remove(2))
                assertFalse(projected.containsKey(2))
                assertEquals(mapOf(1 to 1.5), managed)
            }
        }
    }

    @Test
    fun dictionary_size_is_constant_and_entry_views_write_through() {
        val adapter = WinRTReferenceValueAdapters.string
        val managed = linkedMapOf("one" to "before", "two" to "second")
        val iid = WinRTCollectionInterfaceIds.map(adapter.typeSignature, adapter.typeSignature)
        IUnknownReference(WinRTDictionaryProjection.fromManaged(managed, adapter, adapter).asRawComPtr(), iid).use { owner ->
            var sizeCalls = 0
            val reference = object : WinRTMapReference(owner.pointer.asRawAddress(), iid, true) {
                override fun size(): UInt { sizeCalls++; return super.size() }
            }
            WinRTDictionaryProjection.FromAbiHelper(reference, adapter, adapter, WinRTTypeHandle("Test.Map", iid)).use { map ->
                val entries = map.entries
                assertEquals(2, map.size)
                assertEquals(1, sizeCalls)
                val iterator = entries.iterator()
                assertEquals("before", iterator.next().setValue("after"))
                assertEquals("after", managed["one"])
                iterator.remove()
                assertFalse(managed.containsKey("one"))
                assertEquals("two", iterator.next().key)
                assertFalse(iterator.hasNext())
                assertEquals(1, entries.size)
                entries.clear()
                assertTrue(managed.isEmpty())
                assertTrue(entries.isEmpty())
            }
        }
    }
}
