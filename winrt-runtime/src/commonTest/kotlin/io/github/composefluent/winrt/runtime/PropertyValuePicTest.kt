package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertSame

private class ErasedPropertySource(override val nativeObject: ComObjectReference) : IWinRTObject {
    @get:WinRTAbiContract("inspectable", 6)
    val result: Any? get() = error("the immediate cast must call the ABI getter exactly once")
}

class PropertyValuePicTest {
    @Test
    fun owned_int32_buffers_preserve_null_empty_pairs_and_odd_tails() {
        if (!PlatformRuntime.isWindows) return
        kotlin.test.assertNull(consumeOwnedInt32Array(RawAddress.Null, 0))
        for (values in listOf(
            emptyList(), listOf(0), (-128..127).toList(), listOf(0, 0, 0, 0, -129),
            listOf(Int.MIN_VALUE, 128, Int.MIN_VALUE, 128, Int.MAX_VALUE, -1, 1729),
        )) {
            val data = WinRTPlatformApi.coTaskMemAllocRaw(4L * values.size.coerceAtLeast(1))
            values.forEachIndexed { i, v -> PlatformAbi.writeInt32(PlatformAbi.slice(data, 4L * i, 4L), v) }
            val result = checkNotNull(consumeOwnedInt32Array(data, values.size))
            assertEquals(values, result.toList())
        }
    }

    @Test
    fun learned_int32_arrays_are_independent_across_sizes() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.getActivationFactory("Windows.Foundation.PropertyValue",
                Guid("629bdbc8-d932-4ff4-96b9-8d96c5c1e858")).getOrThrow().use { factory ->
                acquireNativeStructScratchFrame(8 + 65 * 4L, 8).use { frame ->
                    val data = PlatformAbi.slice(frame.pointer, 8, 65 * 4L)
                    for (count in listOf(1, 4, 16, 17, 64, 65)) {
                        val values = IntArray(count) { if (it == 2) 1729 else it - 1 }
                        copyPackedArrayToAbi(values, data)
                        WinRTPlatformApi.checkSucceededRaw(
                            ComVtableInvoker.invokeArgs(factory.pointer, 29, count.toUInt(), data, frame.pointer))
                        val box = frame.readPointerAt(0)
                        try {
                            learnPropertyTable(box, queryComIdentityKey(box))
                            fun read(): Array<*> {
                                WinRTPlatformApi.addRefRaw(box)
                                tryConsumeSystemProperty(box) { return it as Array<*> }
                                WinRTPlatformApi.releaseRaw(box)
                                error("Expected a learned Int32Array")
                            }
                            val first = read()
                            assertEquals(values.toList(), first.toList())
                            @Suppress("UNCHECKED_CAST")
                            (first as Array<Any?>)[0] = null
                            val second = read()
                            kotlin.test.assertNotSame(first, second)
                            assertEquals(values.toList(), second.toList())
                        } finally {
                            WinRTPlatformApi.releaseRaw(box)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun typed_getter_preserves_cast_failures_and_custom_reference_ownership() {
        val iid = Guid("376ade4d-5ed2-4bb3-87ab-e26471dab22b")
        val reference = Guid("548cefbd-bc8a-5fa0-8df2-957440fc8bf4")
        var calls = 0
        var reads = 0
        val value = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            reads++
            PlatformAbi.writeInt32(args.single() as RawAddress, 789)
            0
        }
        WinRTInspectableComObject(
            listOf(WinRTInspectableInterfaceDefinition(reference, listOf(value))),
            defaultInterfaceId = reference,
            runtimeClassName = "Windows.Foundation.IReference`1<Int32>",
        ).use { custom ->
            val initial = custom.currentReferenceCount()
            custom.createReference(reference).use { spoof ->
                val pointer = spoof.pointer.asRawAddress()
                acquireNativeStructScratchFrame(16, 8).use { frame ->
                    learnPropertyTable(pointer, queryComIdentityKey(pointer))
                    propertyRead(pointer, -4, 4, frame.pointer)
                    propertyRead(pointer, -6, 4, frame.pointer)
                    assertEquals(0, propertyRead(pointer, -5, 4, frame.pointer))
                }
            }
            val method = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                calls++
                PlatformAbi.writePointer(args.single() as RawAddress,
                    if (calls == 1) RawAddress.Null else custom.acquireReference(reference))
                0
            }
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method)))).use { host ->
                host.createReference(iid).use { owner ->
                    val source = ErasedPropertySource(owner)
                    assertFailsWith<NullPointerException> { source.result as Int }
                    assertEquals(789, source.result as Int)
                    assertFailsWith<ClassCastException> { source.result as String }
                    assertEquals(3, calls)
                    assertEquals(2, reads)
                    assertEquals(initial, custom.currentReferenceCount())
                }
            }
        }
    }

    @Test
    fun fused_getter_preserves_identity_unwraps_managed_values_and_releases_failed_results() {
        val iid = Guid("376ade4d-5ed2-4bb3-87ab-e26471dab22b")
        val definition = WinRTInspectableInterfaceDefinition(iid, emptyList())
        val managed = Any()
        var result: WinRTInspectableComObject? = null
        var status = 0
        val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            PlatformAbi.writePointer(args.single() as RawAddress, result?.acquireReference(iid) ?: RawAddress.Null)
            status
        }
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(getter)))).use { host ->
            host.createReference(iid).use { owner ->
                assertEquals(null, readOwnedInspectable(owner, 6))
                WinRTInspectableComObject(listOf(definition), managedValue = managed).use { value ->
                    val initial = value.currentReferenceCount()
                    result = value
                    assertSame(managed, readOwnedInspectable(owner, 6))
                    assertEquals(initial, value.currentReferenceCount())
                }
                WinRTInspectableComObject(listOf(definition), runtimeClassName = "Tests.Fresh").use { value ->
                    val initial = value.currentReferenceCount()
                    result = value
                    (readOwnedInspectable(owner, 6) as IInspectableReference).use { first ->
                        assertSame(first, readOwnedInspectable(owner, 6))
                    }
                    assertEquals(initial, value.currentReferenceCount())
                    status = KnownHResults.E_FAIL.value
                    assertFailsWith<WinRTRuntimeException> { readOwnedInspectable(owner, 6) }
                    assertEquals(initial, value.currentReferenceCount())
                }
            }
        }
    }

    @Test
    fun shared_compact_box_table_is_not_a_closed_reference() {
        if (!PlatformValueBox.available) return
        val box = checkNotNull(CompactValueBox.resolve(checkNotNull(propertyReferenceIid(4)), 789))
        val raw = box.create(789)
        acquireNativeStructScratchFrame(16, 8).use { frame ->
            learnPropertyTable(raw, queryComIdentityKey(raw), 4)
            val code = propertyRead(raw, -5, 4, frame.pointer)
            if (code <= 0) WinRTPlatformApi.releaseRaw(raw)
            assertEquals(0, code)
        }
    }

    @Test
    fun reference_iids_match_all_standard_property_signatures() {
        val array = Guid("61c17707-2d65-11e0-9ae8-d48564015472")
        listOf(UByte::class, Short::class, UShort::class, Int::class, UInt::class, Long::class,
            ULong::class, Float::class, Double::class, Char::class, Boolean::class, String::class
        ).forEachIndexed { index, type ->
            assertEquals(GuidGenerator.createIID(IID.IReference, type), propertyReferenceIid(index + 1))
            assertEquals(GuidGenerator.createIID(array, type), propertyReferenceIid(index + 1025))
        }
    }

    @Test
    fun secondary_system_references_hit_without_identity_query() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.getActivationFactory("Windows.Foundation.PropertyValue",
                Guid("629bdbc8-d932-4ff4-96b9-8d96c5c1e858")).getOrThrow().use { factory ->
                acquireNativeStructScratchFrame(16, 8).use { frame ->
                    for (code in listOf(4, 1028)) {
                        val data = PlatformAbi.slice(frame.pointer, 8, 8)
                        PlatformAbi.writeInt32(data, 12345)
                        WinRTPlatformApi.checkSucceededRaw(if (code == 4)
                            ComVtableInvoker.invokeArgs(factory.pointer, 10, 12345, frame.pointer)
                        else ComVtableInvoker.invokeArgs(factory.pointer, 29, 1u, data, frame.pointer))
                        val box = frame.readPointerAt(0)
                        try {
                            val identity = queryComIdentityKey(box)
                            learnPropertyTable(RawAddress(identity), identity)
                            checkNotNull(WinRTValueBoxing.withQueriedInterface(box, checkNotNull(propertyReferenceIid(code))) { ref ->
                                assertNotEquals(identity, ref.value)
                                WinRTPlatformApi.addRefRaw(ref)
                                val projected = ComWrappersSupport.projectOwnedInspectable(ref, true, true)
                                if (code == 4) assertEquals(12345, projected)
                                else assertEquals(listOf(12345), (projected as Array<*>).toList())
                                val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                                    WinRTPlatformApi.addRefRaw(ref)
                                    PlatformAbi.writePointer(args.single() as RawAddress, ref)
                                    0
                                }
                                val iid = Guid("376ade4d-5ed2-4bb3-87ab-e26471dab22b")
                                WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(getter)))).use { host ->
                                    host.createReference(iid).use { owner ->
                                        val fused = readOwnedInspectable(owner, 6)
                                        if (code == 4) assertEquals(12345, fused)
                                        else assertEquals(listOf(12345), (fused as Array<*>).toList())
                                    }
                                }
                                // -5 uses the normal direct path but cannot fall back to QI.
                                WinRTPlatformApi.addRefRaw(ref)
                                val hit = propertyRead(ref, -5, code, frame.pointer)
                                if (hit <= 0) WinRTPlatformApi.releaseRaw(ref)
                                assertEquals(code, hit)
                                if (code == 4) assertEquals(12345, frame.readInt32Carrier())
                                else {
                                    val values = frame.readPointerAt(0)
                                    try {
                                        assertEquals(1L, frame.readPointerAt(8).value)
                                        assertEquals(12345, PlatformAbi.readInt32(values))
                                    } finally {
                                        WinRTPlatformApi.coTaskMemFreeRaw(values)
                                    }
                                }
                            })
                        } finally {
                            WinRTPlatformApi.releaseRaw(box)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun learned_string_results_preserve_reentrant_lease_failure() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.getActivationFactory("Windows.Foundation.PropertyValue",
                Guid("629bdbc8-d932-4ff4-96b9-8d96c5c1e858")).getOrThrow().use { factory ->
                acquireNativeStructScratchFrame(16, 8).use { frame ->
                    withWinRTHStringReference("wide result") { text ->
                        val data = PlatformAbi.slice(frame.pointer, 8, 8)
                        PlatformAbi.writePointer(data, text)
                        for (array in listOf(false, true)) {
                            WinRTPlatformApi.checkSucceededRaw(if (array)
                                ComVtableInvoker.invokeArgs(factory.pointer, 37, 1u, data, frame.pointer)
                            else ComVtableInvoker.invokeArgs(factory.pointer, 18, text, frame.pointer))
                            val box = frame.readPointerAt(0)
                            try {
                                checkReentrantStringResult(box, array)
                            } finally {
                                WinRTPlatformApi.releaseRaw(box)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun checkReentrantStringResult(box: RawAddress, array: Boolean) {
        val iid = Guid("376ade4d-5ed2-4bb3-87ab-e26471dab22b")
        learnPropertyTable(box, queryComIdentityKey(box))
        var closeDuringCall = false
        lateinit var source: ComObjectReference
        val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            WinRTPlatformApi.addRefRaw(box)
            PlatformAbi.writePointer(args.single() as RawAddress, box)
            if (closeDuringCall) source.close()
            0
        }
        val definition = WinRTInspectableInterfaceDefinition(iid, listOf(getter))
        WinRTInspectableComObject(listOf(definition), defaultInterfaceId = iid).use { host ->
            val failure = IllegalStateException("inner release")
            val inner = checkNotNull(host.tryCreateDetachedReference(iid)).asRawComPtr()
            source = WinRTNativeObjectLifetime.create(inner) { throw failure }.use { lifetime ->
                ComObjectReference(ComPtr.create(
                    checkNotNull(host.tryCreateDetachedReference(iid)).asRawComPtr(), iid,
                    nativeObjectLifetime = lifetime,
                ))
            }
            source.use {
                val result = readOwnedInspectable(source, 6)
                assertEquals("wide result", if (array) (result as Array<*>).single() else result)
                closeDuringCall = true
                assertSame(failure, assertFailsWith<IllegalStateException> {
                    readOwnedInspectable(source, 6)
                })
            }
        }
    }

    @Test
    fun only_system_tables_are_learned() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.getActivationFactory("Windows.Foundation.PropertyValue",
                Guid("629bdbc8-d932-4ff4-96b9-8d96c5c1e858")).getOrThrow().use { factory ->
                acquireNativeStructScratchFrame(16, 8).use { frame ->
                    fun create(): RawAddress {
                        WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(factory.pointer, 10, 12345, frame.pointer))
                        return frame.readPointerAt(0)
                    }
                    assertEquals(12345, ComWrappersSupport.projectOwnedInspectable(create(), true, true))
                    val raw = create()
                    val code = propertyRead(raw, -1, 4, frame.pointer)
                    if (code == 0) WinRTPlatformApi.releaseRaw(raw)
                    assertEquals(4, code)
                    assertEquals(12345, frame.readInt32Carrier())
                    createPropertyValueHost(12345).use { host ->
                        host.createReference(IID.IPropertyValue).use { custom ->
                            val pointer = custom.pointer.asRawAddress()
                            learnPropertyTable(pointer, queryComIdentityKey(pointer))
                            assertEquals(0, propertyRead(pointer, -1, 4, frame.pointer))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun constant_input_has_stable_terminated_storage() {
        assertEquals(RawAddress.Null, cachedInputString("", true))
        val text = "Hello\u0000世界".repeat(300)
        val handle = cachedInputString(text, true)
        assertNotEquals(RawAddress.Null, handle)
        assertEquals(handle, cachedInputString(text, true))
        assertEquals(text, NativeStringMarshaller.fromAbi(handle))
    }
}
