package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MarshalersTest {
    @Test
    fun pointer_arrays_keep_the_original_owners_and_clear_failed_replacements() {
        val iid = Guid("a2c38f96-b389-4474-a24b-e70b8776d3b0")
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, emptyList())),
            runtimeClassName = "Test.ArrayItem",
        )
        val failure = IllegalArgumentException("conversion")
        val adapter = WinRTReferenceValueAdapter<Int>("Test.ArrayItem", WinRTTypeSignature.int32(), { error("unused") }) {
            if (it < 0) throw failure
            host.createReference(iid)
        }
        val marshaler = Marshaler.referenceValueAdapter(adapter)
        val pointer = host.borrowCachedInterfacePointer(iid)
        fun count() = assertNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
        try {
            val baseline = count()
            val inspectables = Marshaler.referenceValueAdapter(WinRTReferenceValueAdapters.inspectable)
            val transferred = host.createReference(iid).use { reference ->
                reference.asInspectable().use { source ->
                    assertNotNull(inspectables.fromManagedArray(arrayOf(source, source)))
                }
            }
            transferred.use {
                assertEquals(baseline + 2u, count())
                val first = PlatformAbi.readPointerAt(it.data, 0)
                assertEquals(first, PlatformAbi.readPointerAt(it.data, 1))
                assertEquals(baseline + 2u, WinRTInspectableComObject.tryProbeReferenceCount(first))
            }
            assertEquals(baseline, count())

            val values = arrayOf(1, null, 2)
            assertNotNull(marshaler.fromManagedArray(values)).use { array ->
                assertEquals(baseline + 2u, count())
                PlatformAbi.writePointerAt(array.data, 0, PlatformAbi.nullPointer)
            }
            assertEquals(baseline, count())
            val bad = arrayOf(1, -1)
            assertSame(failure, assertFailsWith<IllegalArgumentException> { marshaler.fromManagedArray(bad) })
            assertEquals(baseline, count())
            PlatformAbi.confinedScope().use { scope ->
                val data = PlatformAbi.allocatePointerArray(scope, 2)
                repeat(2) { PlatformAbi.writePointerAt(data, it, PlatformAbi.nullPointer) }
                marshaler.copyManagedArray(arrayOf(1, 2), data)
                assertEquals(baseline + 2u, count())
                assertSame(failure, assertFailsWith<IllegalArgumentException> { marshaler.copyManagedArray(bad, data) })
                repeat(2) { assertTrue(PlatformAbi.isNull(PlatformAbi.readPointerAt(data, it))) }
                marshaler.disposeAbiArray(2, data)
                assertEquals(baseline, count())
            }
        } finally {
            host.releaseManagedReference()
        }
    }

    @Test
    fun pointer_array_rollback_closes_every_input_and_preserves_the_conversion_error() {
        val closed = mutableListOf<Int>()
        val conversion = IllegalArgumentException("conversion")
        val cleanup = IllegalStateException("cleanup")
        val adapter = object : WinRTReferenceValueAdapter<Int>(
            "Test.Input", WinRTTypeSignature.int32(), { error("unused") }, { error("unused") },
        ) {
            override fun createInputMarshaler(value: Int): WinRTObjectMarshaler {
                if (value < 0) throw conversion
                return WinRTObjectMarshaler(PlatformAbi.nullPointer) {
                    closed += value
                    if (value == 1) throw cleanup
                }
            }
        }
        val marshaler = Marshaler.referenceValueAdapter(adapter)
        val failure = assertFailsWith<IllegalArgumentException> { marshaler.createMarshalerArray(arrayOf(1, null, 2, -1)) }
        assertSame(conversion, failure)
        assertEquals(listOf(cleanup), failure.suppressedExceptions)
        assertEquals(listOf(1, 2), closed)

        val array = assertNotNull(marshaler.createMarshalerArray(arrayOf(1, 3)))
        assertSame(cleanup, assertFailsWith<IllegalStateException> { array.close() })
        array.close()
        assertEquals(listOf(1, 2, 1, 3), closed)
    }

    @Test
    fun fixed_descriptors_reuse_operations_and_keep_array_lifetimes_independent() {
        assertSame(MarshalBlittable.int32(), Marshaler.int32())
        assertSame(MarshalString.marshaler(), Marshaler.string())
        assertSame(MarshalInspectable.any(), Marshaler.inspectableAny())
        assertSame<Marshaler<*>>(Marshaler.genericParameter<String>(), Marshaler.genericParameter<Any?>())

        val ints = Marshaler.int32()
        assertNotNull(ints.createMarshalerArray(arrayOf(7, 11))).use { first ->
            assertEquals(7, ints.getAbi(first.data))
            assertEquals(emptyList(), ints.fromAbiArray(0, first.data))
            assertFailsWith<IllegalArgumentException> { ints.fromAbiArray(-1, first.data) }
            val single = assertNotNull(ints.fromAbiArray(1, first.data))
            assertEquals(listOf(7), single)
            assertFailsWith<IndexOutOfBoundsException> { single[1] }
            assertNotNull(ints.createMarshalerArray(arrayOf(13, null, 17))).use { second ->
                assertEquals(listOf(13, 0, 17), ints.fromAbiArray(second.length, second.data))
                ints.copyAbi(first.data, second.data)
                assertEquals(listOf(7, 0, 17), ints.fromAbiArray(second.length, second.data))
            }
            assertEquals(listOf(7, 11), ints.fromAbiArray(first.length, first.data))
        }
    }

    @Test
    fun scalar_array_creation_and_fill_use_the_same_element_layout() {
        fun <T : Any> roundTrip(marshaler: Marshaler<T>, values: Array<out T?>, zero: T) {
            val expected = listOf(values.first(), zero)
            assertNotNull(marshaler.createMarshalerArray(values)).use { input ->
                assertNotNull(marshaler.fromManagedArray(values)).use { output ->
                    assertEquals(expected, marshaler.fromAbiArray(input.length, input.data))
                    marshaler.copyManagedArray(values.reversedArray(), output.data)
                    assertEquals(expected.reversed(), marshaler.fromAbiArray(output.length, output.data))
                }
                assertEquals(expected, marshaler.fromAbiArray(input.length, input.data))
            }
        }
        roundTrip(Marshaler.int8(), arrayOf(Byte.MIN_VALUE, null), 0)
        roundTrip(Marshaler.uint8(), arrayOf(UByte.MAX_VALUE, null), 0u)
        roundTrip(Marshaler.int16(), arrayOf(Short.MIN_VALUE, null), 0)
        roundTrip(Marshaler.uint16(), arrayOf(UShort.MAX_VALUE, null), 0u)
        roundTrip(Marshaler.int32(), arrayOf(Int.MIN_VALUE, null), 0)
        roundTrip(Marshaler.uint32(), arrayOf(UInt.MAX_VALUE, null), 0u)
        roundTrip(Marshaler.int64(), arrayOf(Long.MIN_VALUE, null), 0L)
        roundTrip(Marshaler.uint64(), arrayOf(ULong.MAX_VALUE, null), 0uL)
        roundTrip(Marshaler.float32(), arrayOf(-1.5f, null), 0f)
        roundTrip(Marshaler.float64(), arrayOf(2.25, null), 0.0)
        roundTrip(Marshaler.boolean(), arrayOf(true, null), false)
        roundTrip(Marshaler.char16(), arrayOf('\uFFFF', null), '\u0000')
        roundTrip(Marshaler.guid(), arrayOf(IID.IUnknown, null), Guid.fromLittleEndianBytes(ByteArray(Guid.BYTE_SIZE)))
        assertNull(Marshaler.int32().createMarshalerArray(null))
        assertNull(Marshaler.int32().fromManagedArray(null))
        assertNotNull(Marshaler.int32().fromManagedArray(emptyArray())).use {
            assertEquals(0, it.length)
            assertTrue(PlatformAbi.isNull(it.data))
        }
    }

    @Test
    fun uint8_arrays_keep_owned_copies_and_fill_the_existing_destination() {
        val source = arrayOf<UByte?>(255u, null, 128u)
        val expected = listOf<UByte>(255u, 0u, 128u)
        val snapshot = assertNotNull(WinRTAbiArray.fromUInt8Array(source)).use { abi ->
            source.fill(1u)
            val copy = WinRTAbiArray.readUInt8Array(abi.length, abi.data)
            val decoded = assertNotNull(Marshaler.uint8().fromAbiArray(abi.length, abi.data))
            assertEquals(listOf(true, false, true), Marshaler.boolean().fromAbiArray(abi.length, abi.data))
            PlatformAbi.writeInt8(abi.data, 12)
            abi.copyUInt8To(source)
            assertEquals(listOf<UByte>(12u, 0u, 128u), source.toList())
            assertEquals(expected, copy.toList())
            decoded
        }
        assertEquals(expected, snapshot)
        assertFailsWith<IndexOutOfBoundsException> { snapshot[snapshot.size] }
        val iterator = snapshot.iterator()
        expected.forEach { assertEquals(it, iterator.next()) }
        assertFailsWith<NoSuchElementException> { iterator.next() }
    }

    @Test
    fun erased_uint8_delegate_inputs_compact_unsigned_elements_and_preserve_byte_bits() {
        val descriptor = WinRTDelegateDescriptor(IID.IUnknown, listOf(WinRTDelegateValueKind.UINT8_ARRAY))
        fun checkInput(input: Any?, expected: List<UByte>) {
            WinRTDelegateAbiMarshaller.encodeArgumentsLease(descriptor, listOf(input)).use { encoded ->
                assertEquals(expected.size, encoded.values[0])
                assertEquals(expected.isEmpty(), PlatformAbi.isNull(encoded.values[1] as RawAddress))
                if (input is ByteArray) input.fill(0)
                val decoded = WinRTDelegateAbiMarshaller.decodeArguments(descriptor, encoded.values).single() as Array<*>
                assertEquals(expected, decoded.toList())
            }
        }
        checkInput(arrayOf<Any?>(0.toUByte(), 9, null, 255.toUByte()), listOf(0u, 255u))
        checkInput(byteArrayOf(-128, -1, 0, 127), listOf(128u, 255u, 0u, 127u))
        checkInput(arrayOf<Any?>(7, null), emptyList())
        checkInput(null, emptyList())
    }

    @Test
    fun blittable_marshaler_round_trips_boolean_and_guid_values() {
        val booleanMarshaler = Marshaler.boolean()
        assertEquals(WinRTAbiCategory.BLITTABLE, booleanMarshaler.abiCategory)
        assertTrue(booleanMarshaler.fromAbi(booleanMarshaler.getAbi(booleanMarshaler.createMarshaler(true))) == true)

        PlatformAbi.confinedScope().use { scope ->
            val guidMemory = PlatformAbi.allocateBytes(scope, Guid.BYTE_SIZE.toLong())
            val guid = Guid("AF86E2E0-B12D-4C6A-9C5A-D7AA65101E90")
            Marshaler.guid().copyManaged(guid, guidMemory)
            assertEquals(guid, Marshaler.guid().fromAbi(guidMemory))
        }
    }

    @Test
    fun string_marshaler_round_trips_owned_hstrings_and_arrays_on_windows() {
        if (!PlatformRuntime.isWindows) {
            return
        }

        val stringMarshaler = Marshaler.string()
        val abi = stringMarshaler.fromManaged("projection-runtime") as RawAddress
        try {
            assertEquals("projection-runtime", stringMarshaler.fromAbi(abi))
        } finally {
            stringMarshaler.disposeAbi(abi)
        }

        // An authored WinRT method transfers the length and the table to the ABI
        // caller, which releases the elements and returns the table to COM.
        val returned = assertNotNull(stringMarshaler.fromManagedArray(arrayOf("one", "two")))
        try {
            assertEquals(listOf("one", "two"), stringMarshaler.fromAbiArray(returned.length, returned.data))
        } finally {
            try {
                stringMarshaler.disposeAbiArray(returned.length, returned.data)
            } finally {
                WinRTPlatformApi.coTaskMemFreeRaw(returned.data)
            }
        }

        // Input arrays can overlap and close in either order. The second array
        // must stay readable even after the first and its storage are gone.
        val adapter = Marshaler.referenceValueAdapter(WinRTReferenceValueAdapters.string)
        for (input in listOf(stringMarshaler, adapter)) {
            val first = assertNotNull(input.createMarshalerArray(arrayOf("one", null, "", "two")))
            first.use {
                assertEquals(listOf("one", "", "", "two"), input.fromAbiArray(it.length, it.data))
                assertNotNull(input.createMarshalerArray(arrayOf("a\u0000b", "😀"))).use { second ->
                    first.close()
                    assertEquals(listOf("a\u0000b", "😀"), input.fromAbiArray(second.length, second.data))
                }
            }
        }
    }

    @Test
    fun generic_parameter_marshaler_round_trips_reference_arrays_on_windows() {
        if (!PlatformRuntime.isWindows) {
            return
        }

        val marshaler = Marshaler.genericParameter<String>()
        marshaler.fromManagedArray(arrayOf("one", "two")).use { abiArray ->
            assertNotNull(abiArray)
            assertEquals(listOf("one", "two"), marshaler.fromAbiArray(abiArray.length, abiArray.data))
        }
    }

    @Test
    fun generic_parameter_marshaler_projects_delegate_objects_with_reference_interface() {
        var callCount = 0
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999996"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = descriptor.interfaceId,
            parameterKinds = emptyList(),
        ) {
            callCount += 1
        }
        val projected = object : WinRTProjectedDelegate {
            override fun createWinRTDelegateHandle(): WinRTDelegateHandle = handle
        }
        val marshaler = Marshaler.genericParameter<Any?>()
        val abi = marshaler.fromManaged(projected) as RawAddress

        try {
            ComObjectReference(abi.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true).use { reference ->
                reference.queryInterface(descriptor.referenceInterfaceId()).getOrThrow().use { delegateReferenceValue ->
                    val returnedDelegatePointer = PlatformAbi.confinedScope().use { scope ->
                        val valueOut = PlatformAbi.allocatePointerSlot(scope)
                        val hr = ComVtableInvoker.invokeArgs(
                            instance = delegateReferenceValue.pointer,
                            slot = IInspectableVftblSlots.FirstCustom,
                            arg0 = valueOut,
                        )
                        HResult(hr).requireSuccess()
                        PlatformAbi.readPointer(valueOut)
                    }
                    repeat(3) {
                        PlatformFinalization.drain()
                        val pressure = List(128) { ByteArray(1024) }
                        assertEquals(128, pressure.size)
                    }
                    WinRTDelegateReference(returnedDelegatePointer, descriptor).use { delegateReference ->
                        delegateReference.invoke(emptyList())
                    }
                }
            }

            assertEquals(1, callCount)
        } finally {
            try {
                marshaler.disposeAbi(abi)
            } finally {
                handle.close()
            }
        }
    }

    @Test
    fun delegate_marshaler_projects_delegate_objects_with_delegate_interface() {
        var callCount = 0
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999995"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = descriptor.interfaceId,
            parameterKinds = emptyList(),
        ) {
            callCount += 1
        }
        val projected = object : WinRTProjectedDelegate {
            override fun createWinRTDelegateHandle(): WinRTDelegateHandle = handle
        }
        val abi = MarshalDelegate.fromProjected(projected)

        WinRTDelegateReference(abi, descriptor).use { delegateReference ->
            try {
                delegateReference.invoke(emptyList())

                assertEquals(1, callCount)
            } finally {
                handle.close()
            }
        }
    }

    @Test
    fun delegate_marshaler_reuses_ccw_for_same_projected_delegate_object() {
        ComWrappersSupport.clearRegistriesForTests()
        var createCount = 0
        var callCount = 0
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999994"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val projected = object : WinRTProjectedDelegate {
            override fun createWinRTDelegateHandle(): WinRTDelegateHandle {
                createCount += 1
                return WinRTDelegateBridge.createUnitDelegate(
                    iid = descriptor.interfaceId,
                    parameterKinds = emptyList(),
                ) {
                    callCount += 1
                }
            }
        }

        val firstAbi = MarshalDelegate.fromProjected(projected)
        val secondAbi = MarshalDelegate.fromProjected(projected)
        try {
            assertEquals(1, createCount)
            assertEquals(PlatformAbi.pointerKey(firstAbi), PlatformAbi.pointerKey(secondAbi))

            requireNotNull(MarshalDelegate.fromAbi(firstAbi, descriptor)).use { delegateReference ->
                delegateReference.invoke(emptyList())
            }
            assertEquals(1, callCount)
        } finally {
            MarshalDelegate.disposeAbi(secondAbi, descriptor)
            MarshalDelegate.disposeAbi(firstAbi, descriptor)
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun delegate_marshaler_releases_cached_ccw_after_native_references_dispose() {
        ComWrappersSupport.clearRegistriesForTests()
        var createCount = 0
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999991"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val createdHandles = mutableListOf<WinRTDelegateHandle>()
        val projected = object : WinRTProjectedDelegate {
            override fun createWinRTDelegateHandle(): WinRTDelegateHandle {
                createCount += 1
                return WinRTDelegateBridge.createUnitDelegate(
                    iid = descriptor.interfaceId,
                    parameterKinds = emptyList(),
                ) {
                }.also(createdHandles::add)
            }
        }

        val firstAbi = MarshalDelegate.fromProjected(projected)
        MarshalDelegate.disposeAbi(firstAbi, descriptor)
        val staleReference = runCatching { createdHandles.single().createReference() }
        staleReference.getOrNull()?.close()
        assertTrue(staleReference.isFailure)

        val secondAbi = MarshalDelegate.fromProjected(projected)
        try {
            assertEquals(2, createCount)
        } finally {
            MarshalDelegate.disposeAbi(secondAbi, descriptor)
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun delegate_argument_marshaler_reuses_projected_delegate_ccw() {
        ComWrappersSupport.clearRegistriesForTests()
        var createCount = 0
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999990"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val projected = object : WinRTProjectedDelegate {
            override fun createWinRTDelegateHandle(): WinRTDelegateHandle {
                createCount += 1
                return WinRTDelegateBridge.createUnitDelegate(
                    iid = descriptor.interfaceId,
                    parameterKinds = emptyList(),
                ) {
                }
            }
        }

        WinRTDelegateBridge.createProjectedDelegateArgument(projected).use { first ->
            WinRTDelegateBridge.createProjectedDelegateArgument(projected).use { second ->
                assertEquals(1, createCount)
                assertEquals(PlatformAbi.pointerKey(first.abi), PlatformAbi.pointerKey(second.abi))
            }
        }
        ComWrappersSupport.clearRegistriesForTests()
    }

    @Test
    fun retiring_a_delegate_handle_leaves_the_new_cache_generation_available() {
        val iid = Guid("99999999-9999-9999-9999-999999999980")
        var creations = 0
        var releases = 0
        val projected = object : WinRTManagedDelegateStorage(), WinRTProjectedDelegate {
            override fun createWinRTDelegateHandle(): WinRTDelegateHandle {
                creations++
                return WinRTDelegateBridge.createUnitDelegate(iid, emptyList()) {}.also {
                    it.addCleanupAction { releases++ }
                }
            }
        }
        fun marshal() = WinRTDelegateBridge.createProjectedDelegateArgument(projected)

        marshal().use { old ->
            ProjectedDelegateCcwCache.clearForTests()
            marshal().use { current ->
                assertTrue(old.abi != current.abi)
                old.close()
                assertEquals(1, releases)
                marshal().use { next -> assertEquals(current.abi, next.abi) }
                assertEquals(2, creations)
            }
        }
        assertEquals(2, releases)
        assertNull(projected.cachedDelegateCcw)
    }

    @Test
    fun delegate_argument_marshaler_releases_unescaped_call_reference() {
        ComWrappersSupport.clearRegistriesForTests()
        var createCount = 0
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999995"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val projected = object : WinRTProjectedDelegate {
            override fun createWinRTDelegateHandle(): WinRTDelegateHandle {
                createCount += 1
                return WinRTDelegateBridge.createUnitDelegate(
                    iid = descriptor.interfaceId,
                    parameterKinds = emptyList(),
                ) {
                }
            }
        }

        WinRTDelegateBridge.createProjectedDelegateArgument(projected).close()
        WinRTDelegateBridge.createProjectedDelegateArgument(projected).close()

        assertEquals(2, createCount)
        ComWrappersSupport.clearRegistriesForTests()
    }

    @Test
    fun delegate_argument_marshaler_preserves_native_escape_after_call() {
        ComWrappersSupport.clearRegistriesForTests()
        var createCount = 0
        var callCount = 0
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999996"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val projected = object : WinRTProjectedDelegate {
            override fun createWinRTDelegateHandle(): WinRTDelegateHandle {
                createCount += 1
                return WinRTDelegateBridge.createUnitDelegate(
                    iid = descriptor.interfaceId,
                    parameterKinds = emptyList(),
                ) {
                    callCount += 1
                }
            }
        }

        val marshaler = WinRTDelegateBridge.createProjectedDelegateArgument(projected)
        WinRTPlatformApi.addRefRaw(marshaler.abi)
        val escaped = WinRTDelegateReference(marshaler.abi, descriptor)
        marshaler.close()
        escaped.use { it.invoke(emptyList()) }

        assertEquals(1, callCount)
        assertEquals(1, createCount)
        WinRTDelegateBridge.createProjectedDelegateArgument(projected).close()
        assertEquals(2, createCount)
        ComWrappersSupport.clearRegistriesForTests()
    }

    @Test
    fun projected_delegate_argument_marshaler_accepts_null() {
        WinRTDelegateBridge.createProjectedDelegateArgument(null).use { marshaler ->
            assertTrue(PlatformAbi.isNull(marshaler.abi))
        }
    }

    @Test
    fun escaped_delegate_is_rooted_by_its_inbound_binding_without_cache_entries() {
        // CsWinRT ComCallableWrapper.AddRef roots the wrapper until the final native Release.
        // Kotlin's platform inbound binding owns that root on both JVM and Native.
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999997"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        var callCount = 0
        fun escapeDelegate(): RawAddress {
            val projected = object : WinRTProjectedDelegate {
                override fun createWinRTDelegateHandle(): WinRTDelegateHandle =
                    WinRTDelegateBridge.createUnitDelegate(descriptor.interfaceId, emptyList()) {
                        callCount += 1
                    }
            }
            return WinRTDelegateBridge.createProjectedDelegateArgument(projected).use { marshaler ->
                WinRTPlatformApi.addRefRaw(marshaler.abi)
                marshaler.abi
            }
        }

        val escaped = WinRTDelegateReference(escapeDelegate(), descriptor)
        try {
            ProjectedDelegateCcwCache.clearForTests()
            repeat(3) { PlatformFinalization.drain() }
            escaped.invoke(emptyList())
            assertEquals(1, callCount)
        } finally {
            escaped.close()
            ProjectedDelegateCcwCache.clearForTests()
        }
    }

    @Test
    fun delegate_marshaler_unwraps_native_backed_projected_delegate() {
        var callCount = 0
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999993"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = descriptor.interfaceId,
            parameterKinds = emptyList(),
        ) {
            callCount += 1
        }
        val nativeReference = handle.createReference()
        val projected = object : WinRTProjectedDelegate, IWinRTObject {
            override val nativeObject: ComObjectReference
                get() = nativeReference

            override fun createWinRTDelegateHandle(): WinRTDelegateHandle =
                error("Native-backed projected delegates must marshal by unwrapping their native object.")
        }

        val abi = MarshalDelegate.fromProjected(projected)
        try {
            assertEquals(PlatformAbi.pointerKey(nativeReference.pointer.asRawAddress()), PlatformAbi.pointerKey(abi))
            WinRTDelegateReference(abi, descriptor).use { delegateReference ->
                delegateReference.invoke(emptyList())
            }
            assertEquals(1, callCount)
        } finally {
            nativeReference.close()
            handle.close()
        }
    }

    @Test
    fun inspectable_marshaler_unwraps_native_backed_projected_delegate() {
        var callCount = 0
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999992"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = descriptor.interfaceId,
            parameterKinds = emptyList(),
        ) {
            callCount += 1
        }
        val nativeReference = handle.createReference()
        val projected = object : WinRTProjectedDelegate, IWinRTObject {
            override val nativeObject: ComObjectReference
                get() = nativeReference

            override fun createWinRTDelegateHandle(): WinRTDelegateHandle =
                error("Native-backed projected delegates must marshal by unwrapping their native object.")
        }
        val marshaler = Marshaler.inspectableAny()
        val value = marshaler.createMarshaler(projected)
        try {
            val abi = marshaler.getAbi(value) as RawAddress
            ComObjectReference(abi.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true).use { reference ->
                reference.queryInterface(descriptor.referenceInterfaceId()).getOrThrow().use { delegateReferenceValue ->
                    PlatformAbi.confinedScope().use { scope ->
                        val valueOut = PlatformAbi.allocatePointerSlot(scope)
                        val hr = ComVtableInvoker.invokeArgs(
                            instance = delegateReferenceValue.pointer,
                            slot = IInspectableVftblSlots.FirstCustom,
                            arg0 = valueOut,
                        )
                        HResult(hr).requireSuccess()
                        WinRTDelegateReference(PlatformAbi.readPointer(valueOut), descriptor).use { delegateReference ->
                            delegateReference.invoke(emptyList())
                        }
                    }
                }
            }
            assertEquals(1, callCount)
        } finally {
            marshaler.disposeMarshaler(value)
            nativeReference.close()
            handle.close()
        }
    }

    @Test
    fun interface_marshaler_reuses_unwrapped_projected_objects() {
        ComWrappersSupport.clearRegistriesForTests()
        val typeHandle = WinRTTypeHandle("test.IFoo", Guid("66666666-6666-6666-6666-666666666666"))
        val marshaler = Marshaler.interfaceType(typeHandle, TestProjectedWrapper::class) { it as TestProjectedWrapper }
        // CsWinRT MarshalInterface unwraps the native identity and queries the requested IID.
        // The native fixture must therefore implement the interface advertised by the wrapper.
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(typeHandle.interfaceId, emptyList())),
            defaultInterfaceId = typeHandle.interfaceId,
            runtimeClassName = "test.RuntimeClass",
            managedValue = "payload",
        )
        val projected = TestProjectedWrapper(
            primaryTypeHandle = typeHandle,
            inspectable = IInspectableReference(host.detachReference(typeHandle.interfaceId).asRawComPtr(), typeHandle.interfaceId),
        )

        val pointer = projected.nativeObject.pointer.asRawAddress()
        val originalReferenceCount = assertNotNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
        try {
            val reference = marshaler.createMarshaler(projected) as ComObjectReference
            try {
                assertEquals(pointer, marshaler.getAbi(reference))
                assertEquals(originalReferenceCount + 1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            } finally {
                marshaler.disposeMarshaler(reference)
            }
            assertEquals(originalReferenceCount, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            assertEquals(pointer, projected.nativeObject.pointer.asRawAddress())
        } finally {
            projected.nativeObject.close()
        }
    }

    @Test
    fun interface_marshaler_from_abi_returns_original_managed_instance_for_ccw() {
        ComWrappersSupport.clearRegistriesForTests()
        val interfaceId = Guid("77777777-7777-7777-7777-777777777777")
        val typeHandle = WinRTTypeHandle("test.IManaged", interfaceId)
        ComWrappersSupport.registerCcwFactory(TestManagedInterfaceImpl::class) {
            WinRTCcwDefinition(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = interfaceId,
                        methods = emptyList(),
                    ),
                ),
                defaultInterfaceId = interfaceId,
                runtimeClassName = "test.ManagedInterfaceImpl",
            )
        }

        val marshaler = Marshaler.interfaceType(typeHandle, TestManagedInterfaceImpl::class)
        val managed = TestManagedInterfaceImpl("payload")
        val abi = marshaler.fromManaged(managed) as RawAddress
        try {
            assertSame(managed, marshaler.fromAbi(abi))
        } finally {
            marshaler.disposeAbi(abi)
        }
    }

    @Test
    fun inspectable_marshaler_round_trips_managed_values_and_external_inspectables() {
        val marshaler = Marshaler.inspectableAny()

        val managedAbi = marshaler.fromManaged(42) as RawAddress
        try {
            assertEquals(42, marshaler.fromAbi(managedAbi))
        } finally {
            marshaler.disposeAbi(managedAbi)
        }

        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = Guid("88888888-8888-8888-8888-888888888888"),
                    methods = emptyList(),
                ),
            ),
            runtimeClassName = "test.RuntimeClass",
        )
        val inspectablePointer = host.createReference(Guid("88888888-8888-8888-8888-888888888888")).use { reference ->
            reference.asInspectable().use { inspectable ->
                inspectable.acquireOwnedPointer()
            }
        }

        try {
            val projected = marshaler.fromAbi(inspectablePointer)
            assertTrue(projected is IWinRTObject)
            val runtimeClassName = projected.nativeObject.asInspectable().use { it.getRuntimeClassName() }
            assertEquals("test.RuntimeClass", runtimeClassName)
            (projected as? AutoCloseable)?.close()
        } finally {
            marshaler.disposeAbi(inspectablePointer)
            host.releaseManagedReference()
        }
    }

    @Test
    fun inspectable_marshaler_projects_delegate_objects_with_reference_interface() {
        var callCount = 0
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999997"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = descriptor.interfaceId,
            parameterKinds = emptyList(),
        ) {
            callCount += 1
        }
        val projected = object : WinRTProjectedDelegate {
            override fun createWinRTDelegateHandle(): WinRTDelegateHandle = handle
        }
        val marshaler = Marshaler.inspectableAny()
        val abi = marshaler.fromManaged(projected) as RawAddress

        try {
            ComObjectReference(abi.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true).use { reference ->
                reference.queryInterface(descriptor.referenceInterfaceId()).getOrThrow().use { delegateReferenceValue ->
                    PlatformAbi.confinedScope().use { scope ->
                        val valueOut = PlatformAbi.allocatePointerSlot(scope)
                        val hr = ComVtableInvoker.invokeArgs(
                            instance = delegateReferenceValue.pointer,
                            slot = IInspectableVftblSlots.FirstCustom,
                            arg0 = valueOut,
                        )
                        HResult(hr).requireSuccess()
                        WinRTDelegateReference(PlatformAbi.readPointer(valueOut), descriptor).use { delegateReference ->
                            delegateReference.invoke(emptyList())
                        }
                    }
                }
            }

            assertEquals(1, callCount)
        } finally {
            try {
                marshaler.disposeAbi(abi)
            } finally {
                handle.close()
            }
        }
    }

    @Test
    fun delegate_marshaler_round_trips_handle_to_reference_and_invokes() {
        var callCount = 0
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999999"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = descriptor.interfaceId,
            parameterKinds = emptyList(),
        ) {
            callCount += 1
        }

        val abi = MarshalDelegate.fromManaged(handle)
        try {
            val projected = MarshalDelegate.fromAbi(abi, descriptor)
                ?: error("Delegate reference should not be null.")
            projected.invoke(emptyList())
            assertEquals(1, callCount)
        } finally {
            try {
                MarshalDelegate.disposeAbi(abi, descriptor)
            } finally {
                handle.close()
            }
        }
    }

    @Test
    fun delegate_abi_reference_outlives_closed_handle_until_dispose_abi() {
        var callCount = 0
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("99999999-9999-9999-9999-999999999998"),
            parameterKinds = emptyList(),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = descriptor.interfaceId,
            parameterKinds = emptyList(),
        ) {
            callCount += 1
        }

        val abi = MarshalDelegate.fromManaged(handle)
        handle.close()

        try {
            val projected = MarshalDelegate.fromAbi(abi, descriptor)
                ?: error("Delegate reference should not be null.")
            projected.invoke(emptyList())
            assertEquals(1, callCount)
        } finally {
            MarshalDelegate.disposeAbi(abi, descriptor)
        }
    }

    private class TestProjectedWrapper(
        override val primaryTypeHandle: WinRTTypeHandle,
        private val inspectable: IInspectableReference,
    ) : IWinRTObject {
        override val nativeObject: ComObjectReference
            get() = inspectable
    }

    private data class TestManagedInterfaceImpl(val value: String)
}
