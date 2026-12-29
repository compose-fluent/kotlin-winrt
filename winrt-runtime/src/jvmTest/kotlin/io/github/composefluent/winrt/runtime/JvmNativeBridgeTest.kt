package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.ref.Reference
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking

class JvmNativeBridgeTest {
    @Test
    fun platform_abi_handles_unaligned_words_and_exact_zero_ranges() {
        PlatformAbi.confinedScope().use { scope ->
            val buffer = PlatformAbi.allocateBytes(scope, 67, 8)
            val start = PlatformAbi.slice(buffer, 1, 65)
            for (size in listOf(0, 1, 7, 8, 15, 63, 64, 65)) {
                copyPackedArrayToAbi(ByteArray(67) { 42 }, buffer)
                PlatformAbi.zeroBytes(start, size.toLong())
                kotlin.test.assertContentEquals(
                    ByteArray(67) { if (it in 1..size) 0 else 42 }, PlatformAbi.readBytes(buffer, 67))
            }
            val values = intArrayOf(Int.MIN_VALUE, 42, 1729, -1)
            copyPackedArrayToAbi(values, start)
            assertEquals(values.toList(), readBoxedInt32Array(start, values.size).toList())
            PlatformAbi.writePointerAt(start, 1, buffer)
            assertEquals(buffer, PlatformAbi.readPointerAt(start, 1))
            PlatformAbi.writeGuid(start, IID.IPropertyValue)
            assertEquals(IID.IPropertyValue, PlatformAbi.readGuid(start))
            assertFailsWith<IndexOutOfBoundsException> { PlatformAbi.readPointerAt(start, -1) }
            assertFailsWith<IndexOutOfBoundsException> { PlatformAbi.writeInt32(start, -1L, 1) }
            assertFailsWith<IndexOutOfBoundsException> { PlatformAbi.readInt32(RawAddress.Null) }
            assertFailsWith<IllegalArgumentException> { PlatformAbi.zeroBytes(start, -1) }
            assertFailsWith<IllegalStateException> { PlatformAbi.readBytes(RawAddress.Null, 1) }
        }
    }

    @Test
    fun context_token_matches_the_ole32_out_parameter() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            Arena.ofConfined().use { arena ->
                val getToken = Linker.nativeLinker().downcallHandle(
                    SymbolLookup.libraryLookup("ole32", arena).find("CoGetContextToken").orElseThrow(),
                    FunctionDescriptor.of(JAVA_INT, JAVA_LONG),
                )
                val out = arena.allocate(JAVA_LONG)
                val hr = getToken.invokeExact(out.address()) as Int
                val token = out.get(JAVA_LONG, 0)
                assertEquals(0, hr)
                assertTrue(token != 0L)
                assertEquals(NativePointerResult(hr, RawAddress(token)), WinRTPlatformApi.coGetContextTokenRaw())
            }
        }
    }

    @Test
    fun array_pic_preserves_null_empty_and_independent_results() {
        val path = System.getProperty("kotlin.winrt.test.propertyPicFixture") ?: return
        RuntimeScope.initializeMultithreaded().use {
            Arena.ofConfined().use { arena ->
                val make = Linker.nativeLinker().downcallHandle(
                    SymbolLookup.libraryLookup(Path.of(path), arena).find("make_array_fixture").orElseThrow(),
                    FunctionDescriptor.of(JAVA_LONG, JAVA_INT),
                )
                acquireNativeStructScratchFrame(16, 8).use { frame ->
                    for (count in listOf(-1, 0, 1, 4, 64, 65)) {
                        fun box() = RawAddress(make.invokeExact(count) as Long)
                        val raw = box()
                        try {
                            propertyRead(raw, -6, 1028, frame.pointer)
                        } finally {
                            WinRTPlatformApi.releaseRaw(raw)
                        }
                        fun read(): Array<*>? {
                            val value = box()
                            tryConsumeSystemProperty(value) { return it as Array<*>? }
                            WinRTPlatformApi.releaseRaw(value)
                            error("Expected fixture table hit")
                        }
                        if (count < 0) kotlin.test.assertNull(read()) else {
                            val first = checkNotNull(read())
                            if (count > 0) {
                                @Suppress("UNCHECKED_CAST")
                                (first as Array<Any?>)[0] = null
                            }
                            val second = checkNotNull(read())
                            kotlin.test.assertNotSame(first, second)
                            assertEquals(List(count) { it + 1729 }, second.toList())
                        }
                    }
                }
            }
        }
    }

    @Test
    fun bundled_bridge_recognizes_string_box_ownership() {
        if (System.getProperty("kotlin.winrt.jvmBridge") == "off") {
            assertTrue(!PlatformValueBox.available)
        } else if (PlatformRuntime.isWindows) {
            assertEquals(8, JvmNativeBridge.abiVersion)
            assertTrue(JvmNativeBridge.supportsStringBoxes)
        }
    }

    @Test
    fun unretained_native_handler_reports_final_release_without_invocation() = runBlocking {
        if (!JvmNativeBridge.isAvailable) return@runBlocking
        val f = DirectAgileAsyncAwaitTest.Fixture()
        f.run { receiver ->
            f.register = { 0 }
            val failure = assertFailsWith<IllegalStateException> {
                awaitTemporaryAsyncOperation(receiver, 6, f.reader)
            }
            assertEquals("Completed handler was released without invocation", failure.message)
        }
    }

    @WinRTProjectedInterface
    private interface CompactProjection
    private class CompactTarget : CompactProjection

    @Test
    fun primary_reference_in_a_component_image_is_learned_on_first_projection() {
        val path = System.getProperty("kotlin.winrt.test.propertyPicFixture") ?: return
        RuntimeScope.initializeMultithreaded().use {
            Arena.ofConfined().use { arena ->
                val image = SymbolLookup.libraryLookup(Path.of(path), arena)
                val make = Linker.nativeLinker().downcallHandle(
                    image.find("make_int_box").orElseThrow(), FunctionDescriptor.of(JAVA_LONG),
                )
                fun box() = RawAddress(make.invokeExact() as Long)
                val iid = Guid("376ade4d-5ed2-4bb3-87ab-e26471dab22b")
                val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                    PlatformAbi.writePointer(args.single() as RawAddress, box())
                    0
                }
                WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(getter)))).use { host ->
                    host.createReference(iid).use { owner ->
                        assertEquals(789, readOwnedInspectable(owner, 6))
                        acquireNativeStructScratchFrame(16, 8).use { frame ->
                            val raw = box()
                            val hit = propertyRead(raw, -5, 4, frame.pointer)
                            if (hit <= 0) WinRTPlatformApi.releaseRaw(raw)
                            assertEquals(4, hit)
                            assertEquals(789, frame.readInt32Carrier())
                        }
                        assertEquals(789, readOwnedInspectable(owner, 6))
                    }
                }
            }
        }
    }

    @Test
    fun borrowedAgileHandlerRetainsOneReferenceUntilClosed() {
        if (!PlatformRuntime.isWindows) return
        val id = Guid("6ed0cd68-7b54-4934-aba9-0d430140fa60")
        val descriptor = WinRTDelegateDescriptor(id, emptyList())
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ -> 0 }.use { entry ->
            val handle = WinRTDelegateBridge.createDelegateStatic(descriptor, Any(), entry.pointer)
            handle.createReference().use { owner ->
                val pointer = owner.pointer.asRawAddress()
                fun count(): UInt {
                    WinRTPlatformApi.addRefRaw(pointer)
                    return WinRTPlatformApi.releaseRaw(pointer)
                }
                val initial = count()
                val handler = object : WinRTBorrowedDelegateReference(pointer, id) {}
                handler.use {
                    assertTrue(it.hasEmbeddedOwner)
                    assertEquals(initial + 1u, count())
                    assertEquals(pointer, it.pointer.asRawAddress())
                }
                assertEquals(initial, count())
            }
            handle.close()
        }
    }

    @Test
    fun weakObserverSupportsIUnknownAndSurvivesSourceRetirement() {
        if (!PlatformRuntime.isWindows) return
        ComWrappersSupport.clearRegistriesForTests()
        val bridge = JvmNativeBridge.isAvailable
        val before = if (bridge) CompactWeakHandles.live else 0
        val iid = Guid("65d3fe03-4710-41ea-b257-86989474a1d7")
        ComWrappersSupport.registerStaticCcwDefinition(CompactTarget::class, WinRTCcwDefinition(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, emptyList())),
            defaultInterfaceId = iid,
        ))
        fun abandon(): Pair<java.lang.ref.WeakReference<Any>, WeakReferenceReference> {
            val target = CompactTarget()
            val lease = ComWrappersSupport.createCCWForObjectForMarshaling(
                target, iid, declaredReferenceArrayElementType = null, callScoped = true,
            )
            return lease.use {
                val owned = tryQueryComInterface(it.abi, iid)
                IUnknownReference(owned.asRawComPtr(), iid).use { owner ->
                    val first = checkNotNull(owner.tryGetWeakReference()).use { weak ->
                        val ptr = weak.pointer.asRawAddress()
                        for (id in listOf(IID.IUnknown, IID.IWeakReference)) {
                            val queried = tryQueryComInterface(ptr, id)
                            assertEquals(ptr, queried)
                            disposeComAbi(queried)
                        }
                        assertEquals(RawAddress.Null, tryQueryComInterface(ptr, iid))
                        if (bridge) {
                            assertEquals(2u, WinRTPlatformApi.addRefRaw(ptr))
                            assertEquals(1u, WinRTPlatformApi.releaseRaw(ptr))
                        }
                        checkNotNull(weak.resolve(iid)).use { resolved -> assertEquals(owned, resolved.pointer.asRawAddress()) }
                        checkNotNull(owner.tryGetWeakReference()).use { other ->
                            assertTrue(other.pointer != weak.pointer)
                        }
                        ptr
                    }
                    if (bridge) {
                        checkNotNull(owner.tryGetWeakReference()).use { weak ->
                            assertEquals(first, weak.pointer.asRawAddress())
                        }
                        // Keep the first observer busy while another thread calls
                        // the same source. The overlap must not replace its cache.
                        checkNotNull(owner.tryGetWeakReference()).use { active ->
                            val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
                            try {
                                val other = executor.submit<RawAddress> {
                                    acquireNativeScalarScratchFrame().use { frame ->
                                        val hr = JvmNativeBridge.getWeakReference(owned.value, frame.pointer.value)
                                        assertEquals(0, hr)
                                        RawAddress(frame.readInt64())
                                    }
                                }.get(10, TimeUnit.SECONDS)
                                try {
                                    assertTrue(other != RawAddress.Null && other != active.pointer.asRawAddress())
                                } finally {
                                    disposeComAbi(other)
                                }
                            } finally {
                                executor.shutdownNow()
                            }
                        }
                        checkNotNull(compactHostOrNull(owned.value, target))
                    }
                    val retained = checkNotNull(owner.tryGetWeakReference())
                    if (bridge) assertEquals(first, retained.pointer.asRawAddress())
                    java.lang.ref.WeakReference<Any>(target) to retained
                }
            }
        }
        try {
            val (target, observer) = abandon()
            observer.use {
                for (attempt in 1..100) {
                    System.gc()
                    Thread.sleep(20)
                    if (target.refersTo(null)) break
                }
                assertTrue(target.refersTo(null))
                assertEquals(null, it.resolve(iid))
                ComWrappersSupport.clearRegistriesForTests()
                assertEquals(null, it.resolve(iid))
            }
            if (bridge) assertTrue(CompactWeakHandles.live <= before)
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun compactCallsRaceWithNativeCopiesAndAdoption() {
        if (!JvmNativeBridge.isAvailable) return
        ComWrappersSupport.clearRegistriesForTests()
        val iid = Guid("E36BFFB5-B501-46B1-B95C-3486D119D706")
        val target: Any = CompactTarget()
        val initial = liveJvmCompactOwners
        ComWrappersSupport.registerStaticCcwDefinition(CompactTarget::class, WinRTCcwDefinition(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, emptyList())),
            defaultInterfaceId = iid,
        ))
        try {
            val pointer = ComWrappersSupport.createCCWForObjectForMarshaling(
                target, iid, declaredReferenceArrayElementType = null, callScoped = true,
            ).use { it.abi }
            val state = checkNotNull((target as WinRTManagedProjectionStateOwner).winRTManagedProjectionState())
            fun copy() = checkNotNull(state.tryAcquireCallLease(target, iid)).use { lease ->
                assertTrue(lease is CompactCallLease)
                assertEquals(pointer, lease.abi)
                tryQueryComInterface(pointer, iid).also { assertEquals(pointer, it) }
            }
            val counter = PlatformAbi.readPointerAt(pointer, managedComReferenceCounterSlot)
            repeat(32) {
                checkNotNull(state.tryAcquireCallLease(target, iid)).use {
                    assertEquals(1u, WinRTPlatformApi.addRefRaw(it.abi))
                    assertEquals(managedComBorrowReadyBaseline + 1, PlatformAbi.readInt64(counter))
                    assertEquals(0u, WinRTPlatformApi.releaseRaw(it.abi))
                }
                val escaped = copy()
                assertEquals(2L, PlatformAbi.readInt64(counter))
                disposeComAbi(escaped)
                assertEquals(managedComBorrowReadyBaseline, PlatformAbi.readInt64(counter))
            }
            runReferenceContentionWorkers(4) { worker ->
                repeat(200) { iteration ->
                    val owned = copy()
                    try {
                        if (worker == 0 && iteration == 100) checkNotNull(compactHostOrNull(owned.value, target))
                        assertTrue(WinRTInspectableComObject.findManagedValue(owned) === target)
                    } finally {
                        disposeComAbi(owned)
                    }
                }
            }
            val last = copy()
            ComWrappersSupport.clearRegistriesForTests()
            assertEquals(0u, WinRTPlatformApi.releaseRaw(last))
            assertTrue(liveJvmCompactOwners <= initial)
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
            Reference.reachabilityFence(target)
        }
    }

    @Test
    fun configuredMode() {
        val expected = PlatformRuntime.isWindows && System.getProperty("os.arch").lowercase() in setOf("amd64", "x86_64") &&
            System.getProperty("kotlin.winrt.jvmBridge")?.lowercase() !in setOf("off", "false") &&
            System.getProperty("kotlin.winrt.test.bridgeBuilt", "true").toBoolean()
        assertEquals(expected, JvmNativeBridge.isAvailable)
    }

    private inline fun withObjectTable(block: ObjectTable.() -> Unit) = ObjectTable().use { it.block() }

    private class ObjectTable : AutoCloseable {
        val scope = PlatformAbi.confinedScope()
        private val table = PlatformAbi.allocatePointerArray(scope, 20)
        val pointer = PlatformAbi.allocatePointerArray(scope, 1).also { PlatformAbi.writePointer(it, table) }
        val obj = pointer.value
        val out = PlatformAbi.allocatePointerArray(scope, 3)
        val p = ComAbiValueKind.Pointer
        var releases = 0
        private val callbacks = mutableListOf<NativeCallbackHandle>()

        init {
            slot(0, p, p) {
                if (PlatformAbi.readGuid(it[1] as RawAddress) == IID.IUnknown) {
                    PlatformAbi.writePointer(it[2] as RawAddress, pointer)
                    0
                } else KnownHResults.E_NOINTERFACE.value
            }
            slot(2) { ++releases }
        }

        fun slot(index: Int, vararg kinds: ComAbiValueKind, body: (List<Any?>) -> Int) {
            val handle = ComAbiInteropBridge.createRawInt32Callback(listOf(p) + kinds, body)
            callbacks.add(handle)
            PlatformAbi.writePointerAt(table, index, handle.pointer)
        }

        override fun close() {
            callbacks.forEach { it.close() }
            scope.close()
        }
    }

    @Test
    fun getterParityAndReentrantCalls() {
        withObjectTable {
            slot(7, p) { args -> PlatformAbi.writeInt32(args[1] as RawAddress, -42); 0 }
            slot(8, p) { args ->
                val nested = winRTJvmPackedGetter(pointer.asRawComPtr(), 7)
                PlatformAbi.writeInt64(args[1] as RawAddress, nested)
                0
            }
            slot(9, ComAbiValueKind.Int32, p) { args ->
                PlatformAbi.writeInt64(args[2] as RawAddress, (args[1] as Int).toLong() shl 34)
                0
            }
            assertEquals(0xffffffd6L, winRTJvmPackedGetter(pointer.asRawComPtr(), 7))
            assertEquals(0xffffffd6L, readScalarGetterBits(pointer, 8))
            assertEquals(3L shl 34, readIndexedScalarBits(pointer.asRawComPtr(), 9, 3u))
            assertEquals(obj, queryComIdentityKey(pointer))
            assertEquals(1, releases)
        }
    }

    @Test
    fun stringGettersPreserveUtf16AndTransferOverflow() {
        if (!PlatformRuntime.isWindows) return
        withObjectTable {
            val texts = listOf("", "雪\u0000🚀", "a".repeat(256), "雪🚀".repeat(100), "z".repeat(65537))
            var current = ""
            slot(6, p) { writeOwnedHString(it[1] as RawAddress, current); 0 }
            slot(7, ComAbiValueKind.Int32, p) {
                writeOwnedHString(it[2] as RawAddress, texts[it[1] as Int])
                1 // S_FALSE is success too.
            }
            val raw = pointer.asRawComPtr()
            ComObjectReference(null, IID.IUnknown, raw, unpublished = true).use { owner ->
                texts.forEachIndexed { index, text ->
                    current = text
                    assertEquals(text, WinRTProjectionIntrinsic.getString(owner, 6))
                    assertEquals(text, winRTJvmGetIndexedString(raw, 7, index.toUInt()))
                }
            }
            assertEquals(1, releases)
        }
    }

    @Test
    fun failedStringGetterTranslatesRestrictedErrorBeforeDeletingOutput() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            withObjectTable {
                val status = HResult(0x80271202.toInt())
                slot(6, p) {
                    writeOwnedHString(it[1] as RawAddress, "discarded")
                    ExceptionHelpers.setErrorInfo(WinRTRuntimeException(
                        "string getter", status, restrictedErrorInfo = WinRTRestrictedErrorInfo("string getter", null, null, null),
                    ))
                    status.value
                }
                val failure = assertFailsWith<WinRTRuntimeException> { winRTJvmGetString(pointer.asRawComPtr(), 6) }
                assertTrue("string getter" in failure.message.orEmpty(), failure.message)
            }
        }
    }

    @Test
    fun directAndCoalescedCalls() {
        if (!JvmNativeBridge.isAvailable) return
        withObjectTable {
            val b = JvmNativeBridge
            val low = IID.IUnknown.abiLowBits
            val high = IID.IUnknown.abiHighBits
            slot(3) { 17 }
            slot(4, p) { args -> PlatformAbi.writePointer(args[1] as RawAddress, RawAddress.Null); 0 }
            slot(6, p) { args -> PlatformAbi.writePointer(args[1] as RawAddress, pointer); 0 }
            slot(7, p) { args -> PlatformAbi.writeInt32(args[1] as RawAddress, -9); 0 }
            slot(8, p, p) { args ->
                PlatformAbi.writeInt32(args[1] as RawAddress, 2)
                PlatformAbi.writePointer(args[2] as RawAddress, pointer)
                0
            }
            slot(9, ComAbiValueKind.Int32) { args -> args[1] as Int }
            slot(10, ComAbiValueKind.Int64) { args -> ((args[1] as Long) shr 32).toInt() }
            slot(11, p) { args -> if (args[1] == pointer) 23 else -1 }
            assertEquals(17, b.invokeVoid(obj, 3))
            assertEquals(-5, b.invokeI32(obj, 9, -5))
            assertEquals(12, b.invokeI64(obj, 10, 12L shl 32))
            assertEquals(23, b.invokePtr(obj, 11, obj))
            assertEquals(0xfffffff7L, b.tryQiGetPacked32(obj, low, high, 7))
            assertEquals(KnownHResults.E_NOINTERFACE.value, winRTPackedScalarResultHResult(b.tryQiGetPacked32(obj, 0, 0, 7)))
            assertEquals(0, b.tryQiGetWord64(obj, low, high, 6, out.value))
            assertEquals(pointer, PlatformAbi.readPointer(out))
            assertEquals(0, b.getArrayResult(obj, 8, out.value))
            assertEquals(2L, PlatformAbi.readInt64(out))
            assertEquals(pointer, PlatformAbi.readPointerAt(out, 1))
            assertEquals(0, b.tryQiGetArray(obj, low, high, 8, out.value))
            assertEquals(2L, PlatformAbi.readInt64(out))
            assertEquals(0, b.queryIdentityAndClassName(obj, out.value))
            assertEquals(pointer, PlatformAbi.readPointer(out))
            assertEquals(RawAddress.Null, PlatformAbi.readPointerAt(out, 1))
            assertEquals(0, b.activateAndQiDefault(obj, low, high, low, high, 1, out.value))
            assertEquals(pointer, PlatformAbi.readPointer(out))
            assertEquals(pointer, PlatformAbi.readPointerAt(out, 1))
            assertEquals(5, releases)
            PlatformAbi.writePointerAt(out, 2, RawAddress.Null)
            b.releaseBatch(out.value, 3)
            assertEquals(7, releases)
            assertEquals(KnownHResults.E_POINTER.value, b.invokeVoid(0, 3))
        }
    }

    @Test
    fun queuedAgileOwnersReleaseOnceAcrossBatchBoundaries() {
        if (!PlatformRuntime.isWindows) return
        ObjectTable().use { table ->
            val targets = List(130) { Any() }
            val released = CountDownLatch(targets.size)
            val calls = AtomicInteger()
            table.slot(2) {
                calls.incrementAndGet()
                released.countDown()
                1
            }
            val registrations = targets.map { target ->
                val support = RawComObjectReferenceSupport.create(
                    table.pointer.asRawComPtr(), IID.IUnknown.abiLowBits, IID.IUnknown.abiHighBits, IID.IUnknown,
                    marshalingType = WinRTObjectReferenceMarshalingType.Agile,
                )
                assertTrue(support.canFinalizeOwnedPointer)
                createComPtrFinalizationRegistration(target, support) as Reference<*> to support
            }
            try {
                registrations.forEach { (registration, _) -> assertTrue(registration.enqueue()) }
                assertTrue(released.await(10, TimeUnit.SECONDS))
                assertTrue(registrations.all { it.second.isDisposed })
            } finally {
                registrations.forEach { (registration, support) -> closeComPtrFinalizationRegistration(registration, support) }
                Reference.reachabilityFence(targets)
            }
            assertEquals(targets.size, calls.get())
        }
    }

    @Test
    fun utf16InputsAndMissingKey() {
        if (!JvmNativeBridge.isAvailable) return
        withObjectTable {
            var expected = ""
            var lookups = 0
            slot(6, p, p) { args ->
                val key = PlatformAbi.readHString(args[1] as RawAddress)
                PlatformAbi.writeInt8(args[2] as RawAddress, if (key == expected) 1 else 0)
                0
            }
            slot(7, p, p) { args ->
                lookups++
                PlatformAbi.writePointer(args[2] as RawAddress, pointer)
                0
            }
            slot(8, p, p, p) { args ->
                PlatformAbi.writeInt32(args[2] as RawAddress, 33)
                PlatformAbi.writeInt8(args[3] as RawAddress, if (PlatformAbi.readHString(args[1] as RawAddress) == expected) 1 else 0)
                0
            }
            for (value in listOf("", "a\u0000中", "b".repeat(255), "c".repeat(256))) {
                expected = value
                acquireNativeHStringReferenceFrame(value).use { frame ->
                    val chars = frame.utf16Chars.value
                    val b = JvmNativeBridge
                    assertEquals(1, b.mapHasKeyUtf16(obj, 6, chars, value.length))
                    assertEquals(3L shl 32, b.mapTryLookupUtf16(obj, 6, 7, chars, value.length, out.value, MAP_PREFER_HAS_KEY, 0L))
                    assertEquals(pointer, PlatformAbi.readPointer(out))
                    assertEquals(33L, b.vectorIndexOfUtf16(obj, 8, chars, value.length))
                    frame.initializeReference(value.length)
                    val handle = frame.handle.value
                    assertEquals(1, b.mapHasKeyHString(obj, 6, handle))
                    assertEquals(3L shl 32, b.mapTryLookupHString(obj, 6, 7, handle, out.value, MAP_PREFER_HAS_KEY, 0L))
                    assertEquals(pointer, PlatformAbi.readPointer(out))
                    assertEquals(33L, b.vectorIndexOfHString(obj, 8, handle))
                    expected = "absent"
                    assertEquals(0, b.mapHasKeyHString(obj, 6, handle))
                    assertEquals(0L, b.mapTryLookupHString(obj, 6, 7, handle, out.value, MAP_PREFER_HAS_KEY, 0L))
                    assertEquals(1L, b.vectorIndexOfHString(obj, 8, handle) ushr 32)
                    assertEquals(0L, b.mapTryLookupUtf16(obj, 6, 7, chars, value.length, out.value, MAP_PREFER_HAS_KEY, 0L))
                }
            }
            assertEquals(8, lookups)
            val failure = KnownHResults.E_FAIL.value
            slot(6, p, p) { failure }
            slot(8, p, p, p) { failure }
            assertEquals(failure, JvmNativeBridge.mapHasKeyHString(obj, 6, 0L))
            assertEquals(failure.toUInt().toLong(), JvmNativeBridge.mapTryLookupHString(obj, 6, 7, 0L, out.value, MAP_PREFER_HAS_KEY, 0L))
            assertEquals(failure, winRTPackedScalarResultHResult(JvmNativeBridge.vectorIndexOfHString(obj, 8, 0L)))
        }
    }

    @Test
    fun releaseCannotReplaceGetterError() {
        if (!JvmNativeBridge.isAvailable) return
        RuntimeScope.initializeMultithreaded().use {
            withObjectTable {
                val status = HResult(0x80271202.toInt())
                fun report(text: String) = ExceptionHelpers.setErrorInfo(
                    WinRTRuntimeException(text, status, restrictedErrorInfo = WinRTRestrictedErrorInfo(text, null, null, null)),
                )
                slot(7, p) { report("getter"); status.value }
                slot(2) { report("cleanup"); ++releases }
                val packed = JvmNativeBridge.tryQiGetPacked32(obj, IID.IUnknown.abiLowBits, IID.IUnknown.abiHighBits, 7)
                assertEquals(status.value, winRTPackedScalarResultHResult(packed))
                val failure = ExceptionHelpers.exceptionFor(status)
                assertEquals(1, releases)
                assertTrue("getter" in failure.message.orEmpty(), failure.message)
            }
        }
    }

    @Test
    fun weakSourceBalancesQueriesAndPreservesFailure() {
        if (!JvmNativeBridge.isAvailable) return
        RuntimeScope.initializeMultithreaded().use {
            withObjectTable {
                val bridge = JvmNativeBridge
                PlatformAbi.writePointer(out, pointer)
                assertEquals(0, bridge.getWeakReference(obj, out.value))
                assertEquals(RawAddress.Null, PlatformAbi.readPointer(out))
                assertEquals(0, releases)
                slot(0, p, p) {
                    if (PlatformAbi.readGuid(it[1] as RawAddress) != IID.IWeakReferenceSource) KnownHResults.E_NOINTERFACE.value
                    else {
                        PlatformAbi.writePointer(it[2] as RawAddress, pointer)
                        0
                    }
                }
                slot(3, p) { PlatformAbi.writePointer(it[1] as RawAddress, pointer); 0 }
                assertEquals(0, bridge.getWeakReference(obj, out.value))
                assertEquals(pointer, PlatformAbi.readPointer(out))
                assertEquals(1, releases)
                disposeComAbi(PlatformAbi.readPointer(out))
                val status = HResult(0x80271202.toInt())
                fun report(message: String) = ExceptionHelpers.setErrorInfo(
                    WinRTRuntimeException(message, status, restrictedErrorInfo = WinRTRestrictedErrorInfo(message, null, null, null)),
                )
                slot(3, p) { report("weak getter"); status.value }
                slot(2) { report("cleanup"); ++releases }
                assertEquals(status.value, bridge.getWeakReference(obj, out.value))
                assertTrue("weak getter" in ExceptionHelpers.exceptionFor(status).message.orEmpty())
                assertEquals(3, releases)
                assertEquals(RawAddress.Null, PlatformAbi.readPointer(out))
            }
        }
    }

    @Test
    fun sharedDllDispatchesThroughEachReceiversOwnTable() {
        if (!JvmNativeBridge.isAvailable) return
        withObjectTable {
            val bridge = JvmNativeBridge
            val vtable = PlatformAbi.allocatePointerArray(scope, 3)
            for (i in 0..2) PlatformAbi.writePointerAt(vtable, i, bridge.fullEntry(i))
            val tables = PlatformAbi.allocatePointerArray(scope, 1)
            PlatformAbi.writePointer(tables, vtable)
            val entries = PlatformAbi.allocatePointerArray(scope, 3)
            fun fallback(marker: Int): RawAddress {
                val callbacks = PlatformAbi.allocatePointerArray(scope, 4)
                slot(marker) { marker }
                PlatformAbi.writePointerAt(callbacks, 1, PlatformAbi.readPointerAt(PlatformAbi.readPointer(pointer), marker))
                return callbacks
            }
            fun full(callbacks: RawAddress): RawAddress {
                val table = PlatformAbi.allocatePointerArray(scope, managedComQueryInterfaceTableHeaderWordCount)
                val record = PlatformAbi.allocatePointerArray(scope, 4)
                PlatformAbi.writePointerAt(table, 4, callbacks)
                PlatformAbi.writePointer(record, vtable)
                PlatformAbi.writePointerAt(record, 2, RawAddress.Null)
                PlatformAbi.writePointerAt(record, 3, table)
                return record
            }
            fun compact(callbacks: RawAddress) = bridge.compactType(1, tables.value, 1, entries.value, callbacks.value)
            val a = fallback(11)
            val b = fallback(12)
            val first = full(a)
            val left = compact(a)
            val second = full(b)
            val right = compact(b)
            try {
                val counter = PlatformAbi.allocatePointerArray(scope, 1)
                PlatformAbi.writePointerAt(first, 2, counter)
                for (word in listOf(1L, Int.MAX_VALUE.toLong(), 0x80000000L, Long.MIN_VALUE or 5L, -1L)) {
                    PlatformAbi.writeInt64(counter, word)
                    assertEquals(11u, WinRTPlatformApi.addRefRaw(first))
                    assertEquals(word, PlatformAbi.readInt64(counter))
                }
                PlatformAbi.writeInt64(counter, managedComBorrowReadyReferenceFlag or 1L)
                assertEquals(2u, WinRTPlatformApi.addRefRaw(first))
                assertEquals(1u, WinRTPlatformApi.releaseRaw(first))
                assertEquals(managedComBorrowReadyReferenceFlag or 1L, PlatformAbi.readInt64(counter))
                PlatformAbi.writePointerAt(first, 2, RawAddress.Null)
                repeat(32) {
                    assertEquals(11u, WinRTPlatformApi.addRefRaw(first))
                    assertEquals(12u, WinRTPlatformApi.addRefRaw(second))
                    for (type in longArrayOf(left, right)) {
                        val base = bridge.compactAllocate(type, -1L, 1L)
                        try {
                            assertEquals(if (type == left) 11u else 12u, WinRTPlatformApi.addRefRaw(RawAddress(base)))
                        } finally {
                            bridge.compactRecycle(type, base)
                        }
                    }
                }
            } finally {
                bridge.compactDestroy(left)
                bridge.compactDestroy(right)
            }
        }
    }

    @Test
    fun staticDelegateKeepsIdentityAcrossPromotionAndTransfer() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            val descriptor = WinRTDelegateDescriptor(Guid("2540b589-a447-4f23-ad39-aa618304b306"), emptyList())
            val target = AtomicInteger()
            val initial = liveJvmCompactOwners
            ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { self, _, _, _, _, _, _ ->
                (winRTProjectionInboundManagedValue(self) as AtomicInteger).incrementAndGet()
                0
            }.use { entry ->
                WinRTDelegateBridge.createDelegateStatic(descriptor, target, entry.pointer).use { handle ->
                    handle.createReference().use { reference ->
                        val address = reference.pointer.asRawAddress()
                        reference.invokeAbi(emptyList()).requireSuccess()
                        assertTrue(platformReadRegisteredManagedValue(address.value) { null } === target)
                        assertEquals(JvmNativeBridge.isAvailable, managedBindingWord(address.value) < 0)
                        if (JvmNativeBridge.isAvailable) assertTrue(managedComInboundBindings[address.value] == null)
                        WinRTPlatformApi.addRefRaw(address)
                        WinRTPlatformApi.releaseRaw(address)
                        acquireNativeScalarScratchFrame().use { frame ->
                            reference.queryInterface(IID.IInspectable).getOrThrow().use { inspectable ->
                                assertEquals(0, ComVtableInvoker.invokeArgs(inspectable.pointer, 5, frame.pointer))
                                assertEquals(0, PlatformAbi.readInt32(frame.pointer))
                            }
                            reference.queryInterface(descriptor.referenceInterfaceId).getOrThrow().use { box ->
                                assertEquals(0, ComVtableInvoker.invokeArgs(box.pointer, 6, frame.pointer))
                                val owned = PlatformAbi.readPointer(frame.pointer)
                                assertEquals(address, owned)
                                disposeComAbi(owned)
                            }
                        }
                        val host = handle.host
                        assertTrue(platformTryWinRTProjectionInboundBinding(address.value) === host)
                        checkNotNull(reference.tryGetWeakReference()).use { assertTrue(it.isTargetAlive()) }
                        handle.releaseManagedReferenceForNativeOwnership()
                        reference.invokeAbi(emptyList()).requireSuccess()
                    }
                }
                assertEquals(2, target.get())
                if (JvmNativeBridge.isAvailable) {
                    val layout = checkNotNull(preparedCompactDelegateLayout(WinRTDelegateCcwTemplates.static(descriptor, entry.pointer)))
                    // Grow the primitive handle table, exceed the idle bound, then reuse the pool.
                    repeat(2) {
                        val refs = List(96) { layout.createTransferredReference(target, descriptor) }
                        try {
                            refs.forEach { ref ->
                                val address = ref.pointer.asRawAddress()
                                assertEquals(2u, WinRTPlatformApi.addRefRaw(address))
                                assertEquals(1u, WinRTPlatformApi.releaseRaw(address))
                                ref.invokeAbi(emptyList()).requireSuccess()
                            }
                        } finally {
                            refs.forEach { it.close() }
                        }
                    }
                    assertEquals(194, target.get())
                    assertTrue(liveJvmCompactOwners <= initial)
                }
            }
        }
    }

    @Test
    fun jvmRuntimeHasNoExecutablePageAllocator() {
        // Check the complete JVM implementation, including branches not taken in this mode.
        val root = java.io.File("src/jvmMain")
        assertTrue(root.isDirectory)
        for (file in root.walkTopDown().filter { it.extension == "kt" || it.extension == "java" }) {
            val source = file.readText()
            for (name in listOf("VirtualAllocFromApp", "VirtualProtectFromApp", "allocateWin64ExecutableCode")) {
                assertTrue(name !in source, "$file references $name")
            }
        }
    }

    @Test
    fun rawEventCanRemoveItselfAndShutdownRetiresItsReplacement() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            val initial = liveJvmCompactOwners
            val descriptor = WinRTDelegateDescriptor(
                Guid("59a70973-823c-4a37-8396-77d01c5469d1"),
                listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
            )
            var retained = RawAddress.Null
            var removals = 0
            val publisher = WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(
                    interfaceId = Guid("2dcdd36f-8714-4429-b64f-b40cb8e39e0b"),
                    methods = listOf(
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
                            retained = args[0] as RawAddress
                            WinRTPlatformApi.addRefRaw(retained)
                            PlatformAbi.writeInt64(args[1] as RawAddress, 17)
                            0
                        },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int64) {
                            removals++
                            val old = retained
                            retained = RawAddress.Null
                            disposeComAbi(old)
                            0
                        },
                    ),
                )),
                runtimeClassName = "Test.RawPublisher",
            )
            publisher.use {
                publisher.createPrimaryReference().use { owner ->
                    val source = EventHandlerEventSource<Int>(owner, descriptor.interfaceId, WinRTDelegateValueKind.INT32, 6)
                    val event = WinRTEvent.fromEventSource(source)
                    var received = 0
                    lateinit var handler: windows.foundation.EventHandler<Int>
                    handler = windows.foundation.EventHandler { _, value ->
                        received = value
                        event -= handler
                    }
                    event += handler
                    val current = retained
                    assertEquals(JvmNativeBridge.isAvailable, managedBindingWord(current.value) < 0)
                    WinRTPlatformApi.addRefRaw(current)
                    try {
                        assertEquals(0, ComVtableInvoker.invokeGeneric(current.asRawComPtr(), 3,
                            descriptor.functionSignature, longArrayOf(0, 27)))
                    } finally {
                        disposeComAbi(current)
                    }
                    assertEquals(27, received)
                    assertEquals(1, removals)
                    event += handler
                    EventSourceShutdownRegistry.closeAllForTests()
                    assertEquals(2, removals)
                    assertEquals(RawAddress.Null, retained)
                }
            }
            assertTrue(liveJvmCompactOwners <= initial)
        }
    }

    @Test
    fun abandonedDelegateBaselineDoesNotRootItsTarget() {
        if (!JvmNativeBridge.isAvailable) return
        val initial = liveJvmCompactOwners
        val descriptor = WinRTDelegateDescriptor(Guid("39b9ede0-cc16-44b0-ac67-b15120762c40"), emptyList())
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ -> 0 }.use { entry ->
            fun abandon(): java.lang.ref.WeakReference<Any> {
                val target = Any()
                val delegate = WinRTDelegateBridge.createDelegateStatic(descriptor, target, entry.pointer)
                delegate.createReference().use { assertTrue(managedBindingWord(it.pointer.asRawAddress().value) < 0) }
                return java.lang.ref.WeakReference(target)
            }
            val weak = abandon()
            for (attempt in 1..50) {
                System.gc()
                Thread.sleep(20)
                if (weak.refersTo(null) && liveJvmCompactOwners <= initial) return
            }
            assertTrue(weak.refersTo(null))
            assertTrue(liveJvmCompactOwners <= initial)
        }
    }
}
