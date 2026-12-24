@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
)
@file:Suppress("DEPRECATION")

package io.github.composefluent.winrt.runtime

import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import platform.windows.GetTickCount64
import platform.windows.Sleep

class RcwIdentityMapNativeTest {
    private class ClosedValue : IWinRTObject {
        override val nativeObject: ComObjectReference get() = error("Identity lookup must not invoke COM")
    }

    private data class Mapping(val id: Int) {
        override fun hashCode(): Int = 13
    }

    @Test
    fun closed_mappings_with_the_same_hash_and_address_survive_growth_and_replacement() {
        val cache = ClosedInterfaceRcwIdentityCache()
        val shapes = List(2) { ClosedProjectionShape(IID.IUnknown, Mapping(it)) }
        assertEquals(shapes[0].hashCode(), shapes[1].hashCode())
        val owners = List(256) { ClosedValue() }
        owners.forEachIndexed { i, owner ->
            val key = (i / 2 + 1).toLong()
            val shape = shapes[i % 2]
            assertNull(cache.publishIfAbsent(key, shape, owner))
            assertNull(cache.getHot(key, shapes[1 - i % 2]))
            if (i % 3 == 0) cache.promote(key, shape, owner)
        }
        assertEquals(owners.size, cache.size)
        owners.forEachIndexed { i, owner ->
            assertSame(owner, cache[(i / 2 + 1).toLong(), shapes[i % 2].copy()])
        }
        val replacement = ClosedValue()
        assertSame(owners[0], cache.publishIfAbsent(1L, shapes[0], replacement))
        cache.promote(1L, shapes[0].copy(), owners[0])
        assertNull(cache.getHot(1L, shapes[1]))
        cache[1L, shapes[0]] = replacement
        cache.removeIfSame(1L, shapes[0], owners[0])
        cache.promote(1L, shapes[0], replacement)
        cache.removeIfSame(1L, shapes[0], replacement)
        assertNull(cache[1L, shapes[0]])
        assertSame(owners[1], cache[1L, shapes[1]])
        cache.promote(1L, shapes[1], owners[1])
        cache.clear()
        assertNull(cache.getHot(1L, shapes[1]))
        assertEquals(0, cache.size)
        winRTKeepAlive(owners)
    }

    private fun ClosedInterfaceRcwIdentityCache.promote(key: Long, shape: ClosedProjectionShape, expected: IWinRTObject) {
        // The first lookup still uses the table handle. The next installs the weak reader, then reads through it.
        repeat(3) { assertSame(expected, getHot(key, shape)) }
    }

    private fun abandonClosedVector(cache: ClosedInterfaceRcwIdentityCache, shape: ClosedProjectionShape, releases: AtomicInt) {
        val strings = WinRTReferenceValueAdapters.string
        val pointer = WinRTListProjection.fromManaged(mutableListOf("value"), strings)
        checkNotNull(WinRTInspectableComObject.findRegisteredInboundBinding(pointer)).host.addCleanupAction {
            releases.fetchAndAdd(1)
        }
        val vector = checkNotNull(WinRTListProjection.fromAbi(pointer, strings))
        cache[1L, shape] = vector
        cache.promote(1L, shape, vector)
        cache[2L, shape] = vector
        assertEquals("value", vector[0])
    }

    private fun publishClosedBurst(cache: ClosedInterfaceRcwIdentityCache, shape: ClosedProjectionShape) {
        // Keep the whole burst alive through growth, including a promoted reader.
        val values = List(4096) { ClosedValue() }
        for (i in values.indices) {
            assertNull(cache.publishIfAbsent(i.toLong() + 1, shape, values[i]))
            if (i == 0) cache.promote(1L, shape, values[i])
        }
        assertSame(values.first(), cache[1L, shape])
        assertSame(values.last(), cache[values.size.toLong(), shape])
        winRTKeepAlive(values)
    }

    @Test
    fun closed_bursts_release_temporary_identities_with_and_without_a_live_vector() {
        val cache = ClosedInterfaceRcwIdentityCache()
        val shape = ClosedProjectionShape(IID.IUnknown)
        fun checkBurst(survivors: Int) {
            publishClosedBurst(cache, shape)
            val deadline = GetTickCount64() + 5_000uL
            while (cache.size > survivors && GetTickCount64() < deadline) {
                GC.collect()
                Sleep(1u)
            }
            assertEquals(survivors, cache.size)
        }

        val strings = WinRTReferenceValueAdapters.string
        val pointer = WinRTListProjection.fromManaged(mutableListOf("live"), strings)
        checkNotNull(WinRTListProjection.fromAbi(pointer, strings)).use { vector ->
            cache[-1L, shape] = vector
            cache.promote(-1L, shape, vector)
            val bare = ClosedValue()
            cache[-2L, shape] = bare
            checkBurst(2)
            // Both the promoted reader and untouched handle must migrate. No
            // further publication should be needed to retire the large table.
            val deadline = GetTickCount64() + 5_000uL
            while (cache.capacity >= 8192 && GetTickCount64() < deadline) {
                GC.collect()
                Sleep(1u)
            }
            assertTrue(cache.capacity < 8192)
            assertSame(vector, cache[-1L, shape])
            assertSame(bare, cache[-2L, shape])
            assertEquals("live", vector[0])
            cache.removeIfSame(-1L, shape, vector)
            cache.removeIfSame(-2L, shape, bare)
        }
        assertNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
        checkBurst(0)
        assertNull(cache[1L, shape])
        winRTKeepAlive(cache)
    }

    @Test
    fun closed_vector_bare_and_promoted_entries_release_without_cache_traffic_before_address_reuse() {
        val cache = ClosedInterfaceRcwIdentityCache()
        val shape = ClosedProjectionShape(IID.IUnknown)
        val releases = AtomicInt(0)
        abandonClosedVector(cache, shape, releases)
        val deadline = GetTickCount64() + 5_000uL
        while ((releases.load() == 0 || cache.size > 0) && GetTickCount64() < deadline) {
            GC.collect()
            Sleep(1u)
        }
        assertEquals(0, cache.size)
        assertEquals(1, releases.load())
        val replacement = ClosedValue()
        assertNull(cache.publishIfAbsent(1L, shape, replacement))
        assertSame(replacement, cache.getHot(1L, shape))
        cache.clear()
        winRTKeepAlive(cache)
    }

    @WindowsRuntimeType("rc(Tests.WeakLoopValue;{AF86E2E0-B12D-4C6A-9C5A-D7AA65101E90})")
    private class WeakLoopValue(reference: IInspectableReference, type: WinRTTypeHandle) :
        WinRTObjectBase<IInspectableReference>(reference, type)

    // Exercise the operator through the public Map type as well as the ABI helpers.
    private fun readPublicSequence(
        source: Map<String, WeakLoopValue?>, key: (Int) -> String,
    ): List<WeakLoopValue?> {
        val map = source
        val results = mutableListOf<WeakLoopValue?>()
        repeat(3) { step -> results.add(map[key(step)]) }
        return results
    }

    @kotlin.native.NoInline
    private fun readAndForget(
        type: WinRTTypeHandle,
        reference: IInspectableReference,
        source: MutableMap<String, WeakLoopValue?>,
        map: Map<String, WeakLoopValue?>,
        selected: WinRTReferenceValueAdapter<*>,
        owner: ComPtr,
    ): WeakReference<WeakLoopValue> {
        val value = WeakLoopValue(reference, type)
        ComWrappersSupport.registerRuntimeClassWrapper(value, reference)
        source["present"] = value
        repeat(8) { assertSame(value, readTypedWinRTMap(map, "present", selected, owner, selectPreviousMapType(selected))) }
        source.clear()
        return WeakReference(value)
    }

    @Test
    fun a_selected_map_read_does_not_root_the_last_result_or_reuse_it_after_collection() {
        ComWrappersSupport.clearRegistriesForTests()
        val type = WinRTTypeHandle("Tests.WeakLoopValue", IID.IInspectable)
        registerGeneratedProjectionTypeIndex(
            WeakLoopValue::class, type.projectedTypeName, "RuntimeClass", "", IID.IInspectable.toString(),
        )
        try {
            WinRTInspectableComObject.inspectableBox("weak", type.projectedTypeName).use { host ->
                val keys = WinRTReferenceValueAdapters.string
                val values = WinRTReferenceValueAdapters.nullableReference(
                    WinRTReferenceValueAdapters.generatedRuntimeClass(WeakLoopValue::class, type) {
                        it.close()
                        error("Live wrapper was published")
                    },
                )
                val source = mutableMapOf<String, WeakLoopValue?>()
                val pointer = WinRTDictionaryProjection.fromManaged(source, keys, values)
                checkNotNull(WinRTDictionaryProjection.fromAbi(pointer, keys, values)).use { map ->
                    val selected = checkNotNull(selectWinRTMapValues(map))
                    val owner = checkNotNull(selectWinRTMapOwner(map, selected))
                    repeat(2) {
                        val raw = host.createReference(IID.IInspectable).use { it.acquireOwnedPointer() }
                        IInspectableReference(raw, type.interfaceId).use { reference ->
                            val before = host.currentReferenceCount()
                            val forgotten = readAndForget(type, reference, source, map, selected, owner)
                            repeat(3) { GC.collect() }
                            assertNull(forgotten.get())
                            assertEquals(before, host.currentReferenceCount())
                            assertNull(readTypedWinRTMap(map, "present", selected, owner, selectPreviousMapType(selected)))
                        }
                    }
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun selected_map_read_rechecks_the_same_address_after_reentrant_replacement_and_failure() {
        ComWrappersSupport.clearRegistriesForTests()
        val type = WinRTTypeHandle("Tests.WeakLoopValue", IID.IInspectable)
        registerGeneratedProjectionTypeIndex(
            WeakLoopValue::class, type.projectedTypeName, "RuntimeClass", "", IID.IInspectable.toString(),
        )
        val owned = mutableListOf<IInspectableReference>()
        val host = WinRTInspectableComObject.inspectableBox("same", type.projectedTypeName)
        fun publish(): WeakLoopValue {
            val raw = host.createReference(IID.IInspectable).use { it.acquireOwnedPointer() }
            val owner = IInspectableReference(raw, type.interfaceId)
            owned.add(owner)
            return WeakLoopValue(owner, type).also { ComWrappersSupport.registerRuntimeClassWrapper(it, owner) }
        }
        try {
            val original = publish()
            val source = mutableMapOf("key" to original)
            var onLookup: (() -> Unit)? = null
            val backing = object : MutableMap<String, WeakLoopValue> by source {
                override fun get(key: String): WeakLoopValue? {
                    val callback = onLookup
                    onLookup = null
                    callback?.invoke()
                    return source[key]
                }
            }
            val keys = WinRTReferenceValueAdapters.string
            val values = WinRTReferenceValueAdapters.generatedRuntimeClass(WeakLoopValue::class, type) {
                it.close()
                error("Each replacement has already been registered")
            }
            val abi = WinRTDictionaryProjection.fromManaged(backing, keys, values)
            checkNotNull(WinRTDictionaryProjection.fromAbi(abi, keys, values)).use { map ->
                val selected = checkNotNull(selectWinRTMapValues(map))
                val owner = checkNotNull(selectWinRTMapOwner(map, selected))
                fun read() = readTypedWinRTMap(map, "key", selected, owner, selectPreviousMapType(selected))
                repeat(8) { assertSame(original, read()) }
                val before = host.currentReferenceCount()
                onLookup = {
                    assertSame(original, read())
                    original.nativeObject.close()
                    source["key"] = publish()
                }
                var evaluated = 0
                val results = readPublicSequence(map) { step ->
                    assertEquals(evaluated++, step)
                    if (step == 0) "absent" else "key"
                }
                assertEquals(3, evaluated)
                assertNull(results[0])
                val result = checkNotNull(results[1])
                assertSame(result, results[2])
                assertNull(onLookup)
                assertTrue(result !== original)
                assertSame(source["key"], result)
                repeat(8) { assertSame(result, read()) }
                assertEquals(before, host.currentReferenceCount())
                onLookup = { throw WinRTIllegalStateException("Lookup failed", KnownHResults.E_FAIL) }
                val failure = kotlin.test.assertFailsWith<WinRTRuntimeException> { read() }
                assertEquals(KnownHResults.E_FAIL, failure.hResult)
                assertNull(onLookup)
                assertSame(result, read())
                assertEquals(before, host.currentReferenceCount())
            }
        } finally {
            owned.forEach { it.close() }
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun selected_map_preserves_virtual_dispatch_and_checks_disposal_after_key_evaluation() {
        val missing = object : Map<String, String> by emptyMap() {
            var reads = 0
            override fun get(key: String): String {
                reads++
                return key.reversed()
            }
        }
        val absent = selectWinRTMapValues(missing)
        assertNull(absent)
        val fallback = selectWinRTMapOwner(missing, absent)
        assertNull(fallback)
        assertEquals("esrever", readTypedWinRTMap(missing, "reverse", absent, fallback, selectPreviousMapType(absent)))
        assertEquals(1, missing.reads)

        ComWrappersSupport.clearRegistriesForTests()
        val type = WinRTTypeHandle("Tests.WeakLoopValue", IID.IInspectable)
        registerGeneratedProjectionTypeIndex(
            WeakLoopValue::class, type.projectedTypeName, "RuntimeClass", "", IID.IInspectable.toString(),
        )
        try {
            val values = WinRTReferenceValueAdapters.nullableReference(
                WinRTReferenceValueAdapters.generatedRuntimeClass(WeakLoopValue::class, type) {
                    it.close()
                    error("No non-null value")
                },
            )
            val keys = WinRTReferenceValueAdapters.string
            val source = mapOf<String, WeakLoopValue?>("known" to null)
            val pointer = WinRTReadOnlyDictionaryProjection.fromManaged(source, keys, values)
            checkNotNull(WinRTReadOnlyDictionaryProjection.fromAbi(pointer, keys, values)).use { map ->
                val adapter = checkNotNull(selectWinRTMapValues(map))
                val owner = checkNotNull(selectWinRTMapOwner(map, adapter))
                assertTrue(values === adapter)
                assertSame(map.nativeObject.comPtr, owner)
                assertNull(readTypedWinRTMap(map, "known", adapter, owner, selectPreviousMapType(adapter)))
                assertNull(readTypedWinRTMap(map, "absent", adapter, owner, selectPreviousMapType(adapter)))
                var reads = 0
                fun closeAndSelect(): String {
                    reads++
                    map.close()
                    return "known"
                }
                kotlin.test.assertFailsWith<WinRTObjectDisposedException> {
                    readTypedWinRTMap(map, closeAndSelect(), adapter, owner, selectPreviousMapType(adapter))
                }
                assertEquals(1, reads)
                kotlin.test.assertFailsWith<WinRTObjectDisposedException> {
                    readPublicSequence(map) { closeAndSelect() }
                }
                assertEquals(2, reads)
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    private class RetainedLoopValue(reference: IInspectableReference, type: WinRTTypeHandle) :
        WinRTObjectBase<IInspectableReference>(reference, type)

    @kotlin.native.NoInline
    private fun readRetainedAndForget(
        type: WinRTTypeHandle,
        reference: IInspectableReference,
        source: MutableMap<String, RetainedLoopValue?>,
        map: Map<String, RetainedLoopValue?>,
        selected: WinRTReferenceValueAdapter<*>,
        owner: ComPtr,
    ): WeakReference<RetainedLoopValue> {
        val value = RetainedLoopValue(reference, type)
        ComWrappersSupport.registerRuntimeClassWrapper(value, reference)
        source["present"] = value
        val witness = WinRTMapResultWitness()
        val expected = checkNotNull(selectPreviousMapType(selected))
        var prior: RetainedLoopValue? = null
        repeat(8) {
            val result = readSelectedMapWithPrevious(map, "present", prior, witness, selected, owner, expected)
            assertSame(value, result)
            prior = result
        }
        assertTrue(witness.entry != null && !witness.inUse)
        source.clear()
        return WeakReference(value)
    }

    @Test
    fun a_selected_retained_map_read_does_not_root_the_last_result_or_reuse_it_after_collection() {
        ComWrappersSupport.clearRegistriesForTests()
        val type = WinRTTypeHandle("Tests.RetainedLoopValue", IID.IInspectable)
        registerGeneratedProjectionTypeIndex(
            RetainedLoopValue::class, type.projectedTypeName, "RuntimeClass", "", IID.IInspectable.toString(),
        )
        try {
            WinRTInspectableComObject.inspectableBox("weak", type.projectedTypeName).use { host ->
                val keys = WinRTReferenceValueAdapters.string
                val values = WinRTReferenceValueAdapters.nullableReference(
                    WinRTReferenceValueAdapters.generatedRuntimeClass(RetainedLoopValue::class, type) {
                        it.close()
                        error("Live wrapper was published")
                    },
                )
                val source = mutableMapOf<String, RetainedLoopValue?>()
                val pointer = WinRTDictionaryProjection.fromManaged(source, keys, values)
                checkNotNull(WinRTDictionaryProjection.fromAbi(pointer, keys, values)).use { map ->
                    val selected = checkNotNull(selectWinRTMapValues(map))
                    val owner = checkNotNull(selectWinRTMapOwner(map, selected))
                    repeat(2) {
                        val raw = host.createReference(IID.IInspectable).use { it.acquireOwnedPointer() }
                        IInspectableReference(raw, type.interfaceId).use { reference ->
                            val before = host.currentReferenceCount()
                            val forgotten = readRetainedAndForget(type, reference, source, map, selected, owner)
                            repeat(3) { GC.collect() }
                            assertNull(forgotten.get())
                            assertEquals(before, host.currentReferenceCount())
                            assertNull(readSelectedMapWithPrevious(
                                map, "present", null, WinRTMapResultWitness(), selected, owner, selectPreviousMapType(selected),
                            ))
                        }
                    }
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun selected_retained_map_read_rechecks_the_same_address_after_reentrant_replacement_and_failure() {
        ComWrappersSupport.clearRegistriesForTests()
        val type = WinRTTypeHandle("Tests.RetainedLoopValue", IID.IInspectable)
        registerGeneratedProjectionTypeIndex(
            RetainedLoopValue::class, type.projectedTypeName, "RuntimeClass", "", IID.IInspectable.toString(),
        )
        val owned = mutableListOf<IInspectableReference>()
        val host = WinRTInspectableComObject.inspectableBox("same", type.projectedTypeName)
        fun publish(): RetainedLoopValue {
            val raw = host.createReference(IID.IInspectable).use { it.acquireOwnedPointer() }
            val owner = IInspectableReference(raw, type.interfaceId)
            owned.add(owner)
            return RetainedLoopValue(owner, type).also { ComWrappersSupport.registerRuntimeClassWrapper(it, owner) }
        }
        try {
            val original = publish()
            val source = mutableMapOf("key" to original)
            var onLookup: (() -> Unit)? = null
            val backing = object : MutableMap<String, RetainedLoopValue> by source {
                override fun get(key: String): RetainedLoopValue? {
                    val callback = onLookup
                    onLookup = null
                    callback?.invoke()
                    return source[key]
                }
            }
            val keys = WinRTReferenceValueAdapters.string
            val values = WinRTReferenceValueAdapters.generatedRuntimeClass(RetainedLoopValue::class, type) {
                it.close()
                error("Each replacement has already been registered")
            }
            val abi = WinRTDictionaryProjection.fromManaged(backing, keys, values)
            checkNotNull(WinRTDictionaryProjection.fromAbi(abi, keys, values)).use { map ->
                val selected = checkNotNull(selectWinRTMapValues(map))
                val owner = checkNotNull(selectWinRTMapOwner(map, selected))
                val witness = WinRTMapResultWitness()
                val expected = checkNotNull(selectPreviousMapType(selected))
                var previous: RetainedLoopValue? = null
                fun read() = readSelectedMapWithPrevious(map, "key", previous, witness, selected, owner, expected)
                    .also { previous = it }
                repeat(8) { assertSame(original, read()) }
                assertTrue(witness.entry != null && !witness.inUse)
                val first = witness.entry
                val before = host.currentReferenceCount()
                onLookup = {
                    assertTrue(witness.inUse)
                    assertSame(original, read())
                    original.nativeObject.close()
                    source["key"] = publish()
                }
                val result = read()
                assertNull(onLookup)
                assertTrue(result !== original)
                assertTrue(witness.entry !== first && !witness.inUse)
                assertSame(source["key"], result)
                repeat(8) { assertSame(result, read()) }
                assertEquals(before, host.currentReferenceCount())
                onLookup = { throw WinRTIllegalStateException("Lookup failed", KnownHResults.E_FAIL) }
                val failure = kotlin.test.assertFailsWith<WinRTRuntimeException> { read() }
                assertEquals(KnownHResults.E_FAIL, failure.hResult)
                assertTrue(witness.entry == null && !witness.inUse)
                assertNull(onLookup)
                assertSame(result, read())
                assertEquals(before, host.currentReferenceCount())
            }
        } finally {
            owned.forEach { it.close() }
            host.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun selected_retained_map_preserves_virtual_dispatch_and_checks_disposal_after_key_evaluation() {
        val missing = object : Map<String, String> by emptyMap() {
            var reads = 0
            override fun get(key: String): String {
                reads++
                return key.reversed()
            }
        }
        val absent = selectWinRTMapValues(missing)
        assertNull(absent)
        val fallback = selectWinRTMapOwner(missing, absent)
        assertNull(fallback)
        assertEquals("esrever", readSelectedMapWithPrevious(
            missing, "reverse", null, WinRTMapResultWitness(), absent, fallback, selectPreviousMapType(absent),
        ))
        assertEquals(1, missing.reads)

        ComWrappersSupport.clearRegistriesForTests()
        val type = WinRTTypeHandle("Tests.RetainedLoopValue", IID.IInspectable)
        registerGeneratedProjectionTypeIndex(
            RetainedLoopValue::class, type.projectedTypeName, "RuntimeClass", "", IID.IInspectable.toString(),
        )
        try {
            val values = WinRTReferenceValueAdapters.nullableReference(
                WinRTReferenceValueAdapters.generatedRuntimeClass(RetainedLoopValue::class, type) {
                    it.close()
                    error("No non-null value")
                },
            )
            val keys = WinRTReferenceValueAdapters.string
            val source = mapOf<String, RetainedLoopValue?>("known" to null)
            val pointer = WinRTReadOnlyDictionaryProjection.fromManaged(source, keys, values)
            checkNotNull(WinRTReadOnlyDictionaryProjection.fromAbi(pointer, keys, values)).use { map ->
                val adapter = checkNotNull(selectWinRTMapValues(map))
                val owner = checkNotNull(selectWinRTMapOwner(map, adapter))
                assertTrue(values === adapter)
                assertSame(map.nativeObject.comPtr, owner)
                val witness = WinRTMapResultWitness()
                val expected = checkNotNull(selectPreviousMapType(adapter))
                assertNull(readSelectedMapWithPrevious(map, "known", null, witness, adapter, owner, expected))
                assertNull(readSelectedMapWithPrevious(map, "absent", null, witness, adapter, owner, expected))
                var reads = 0
                fun closeAndSelect(): String {
                    reads++
                    map.close()
                    return "known"
                }
                kotlin.test.assertFailsWith<WinRTObjectDisposedException> {
                    readSelectedMapWithPrevious(map, closeAndSelect(), null, witness, adapter, owner, expected)
                }
                assertEquals(1, reads)
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun displaced_reader_survives_a_hint_collision_only_until_its_own_identity_retires() {
        val table = RcwIdentityMap()
        val readers = RcwIdentityReaders()
        val original = Any()
        val neighbor = Any()
        val replacement = Any()
        val key = 51L
        val hash = rcwIdentityHash(key)
        val collision = generateSequence(key + 1) { it + 1 }.first {
            val other = rcwIdentityHash(it)
            rcwStorageIndex(other) == rcwStorageIndex(hash) && rcwReaderIndex(other) == rcwReaderIndex(hash)
        }
        try {
            val entry = table.put(key, original)
            readers.publish(hash, entry)
            readers.publish(rcwIdentityHash(collision), table.put(collision, neighbor))
            assertNull(readers.get(key))
            assertSame(neighbor, readers.get(collision)?.getHotValue())
            assertSame(original, entry.getHotValueWithPrevious(original))
            val next = table.put(key, replacement)
            assertNull(entry.getHotValueWithPrevious(original))
            assertSame(replacement, next.getHotValue())
            table.clear()
            assertNull(next.getHotValueWithPrevious(replacement))
        } finally {
            table.clear()
            winRTKeepAlive(original)
            winRTKeepAlive(neighbor)
            winRTKeepAlive(replacement)
        }
    }

    @Test
    fun retired_reader_rejects_a_still_live_previous_result_at_the_same_address() {
        val cache = RcwIdentityMap()
        val previous = Any()
        val replacement = Any()
        val old = cache.put(51L, previous)
        try {
            assertSame(previous, old.getHotValueWithPrevious(previous))
            assertTrue(cache.removeIfSame(51L, previous))
            val current = cache.put(51L, replacement)
            assertNull(old.getHotValueWithPrevious(previous))
            assertSame(replacement, current.getHotValueWithPrevious(null))
        } finally {
            cache.clear()
            winRTKeepAlive(previous)
            winRTKeepAlive(replacement)
        }
    }

    @Test
    fun growth_and_shrinking_preserve_sparse_readers_and_bare_handles_in_the_same_shard() {
        val map = RcwIdentityMap()
        val keys = generateSequence(1L) { it + 1 }
            .filter { rcwStorageIndex(rcwIdentityHash(it)) == 0 }.take(1024).toList()
        val owners = MutableList(keys.size) { Any() }
        val readers = mutableMapOf<Int, RcwIdentityReference>()
        val publication = RcwIdentityReaders()
        try {
            keys.forEachIndexed { index, key ->
                assertNull(map.compareAndPublish(key, null, owners[index], null))
                if (index % 97 == 0) readers[index] = requireNotNull(map.reference(key))
            }
            GC.collect()
            keys.forEachIndexed { index, key ->
                readers[index]?.let { assertSame(it, map.reference(key)) }
                assertSame(owners[index], map.readValue(key, publication))
            }
            val expanded = map.capacityFor(keys[0])
            val survivors = owners.take(2)
            owners.clear()
            repeat(8) { GC.collect() }
            assertTrue(map.capacityFor(keys[0]) < expanded)
            assertSame(readers[0], map.reference(keys[0]))
            assertSame(survivors[0], readers[0]?.get())
            assertSame(survivors[1], map.readValue(keys[1], publication))
            map.clear()
            readers.values.forEach { assertNull(it.get()) }
        } finally {
            map.clear()
            winRTKeepAlive(owners)
        }
    }

    @Test
    fun clearing_the_map_retires_published_readers_from_all_four_shards() {
        val map = RcwIdentityMap()
        val keys = List(4) { index ->
            generateSequence(1L) { it + 1 }.first { rcwStorageIndex(rcwIdentityHash(it)) == index }
        }
        val values = keys.map { Any() }
        val entries = keys.mapIndexed { i, key -> map.put(key, values[i]) }
        try {
            entries.forEachIndexed { i, entry -> assertSame(values[i], entry.getHotValue()) }
            assertEquals(4, map.size)
            map.clear()
            entries.forEach { assertNull(it.getHotValue()) }
            for (key in keys) assertNull(map.reference(key))
            assertEquals(0, map.size)
        } finally {
            map.clear()
            winRTKeepAlive(values)
        }
    }

    @Test
    fun scoped_identity_survives_gc_and_growth_and_promotes_on_a_foreign_reader() {
        val cache = RcwIdentityMap()
        val key = 17L
        val type = WinRTTypeHandle("Test.Scoped", IID.IUnknown)
        val owner = object : WinRTGeneratedDelegateReference(null) {
            override val primaryTypeHandle get() = type
        }
        val collision = generateSequence(key + 1) { it + 1 }.first {
            rcwReaderIndex(rcwIdentityHash(it)) == rcwReaderIndex(rcwIdentityHash(key)) &&
                rcwStorageIndex(rcwIdentityHash(it)) == rcwStorageIndex(rcwIdentityHash(key))
        }
        val others = Array(256) { Any() }
        val worker = Worker.start()
        try {
            assertTrue(cache.tryPublishScoped(key, owner))
            assertTrue(!cache.tryPublishScoped(collision, owner))
            others.forEachIndexed { i, value -> cache.compareAndPublish(1000L + i, null, value, null) }
            repeat(3) { GC.collect() }
            assertTrue(cache.retireUnobserved(key, owner, activation = false))
            assertNull(cache.reference(key))
            assertTrue(cache.tryPublishScoped(key, owner))
            val leased = worker.execute(TransferMode.SAFE, { cache to key }) { (map, address) ->
                checkNotNull(map.reference(address))
            }.result
            assertSame(owner, leased.get())
            assertTrue(!cache.retireUnobserved(key, owner, activation = false))
            assertSame(owner, cache.compareAndPublish(key, null, Any(), null))
            assertTrue(cache.removeIfSame(key, owner))
            assertNull(leased.get())
            assertTrue(cache.tryPublishScoped(key, owner))
            cache.clear()
            assertTrue(!cache.retireUnobserved(key, owner, activation = false))
            assertTrue(cache.tryPublishScoped(collision, owner))
            assertSame(owner, cache.remove(collision))
            assertEquals(0, cache.size)
        } finally {
            worker.requestTermination().result
            cache.clear()
        }
        winRTKeepAlive(others)
    }

    @Test
    fun displaced_identities_with_distinct_tags_survive_wraparound_erasure_and_growth() {
        val map = RcwIdentityMap()
        // All hashes start in the last group of shard zero. Vary the fingerprint
        // independently of the preferred lane so an overflow must match its own bit.
        val keys = LongArray(96) { index ->
            val hash = (-1L shl 48) or ((index.toLong() and 0x7fL) shl 32) or
                ((index.toLong() and 7L) shl 16) or index.toLong()
            val mixed = hash * -1018231460777725123L
            mixed xor (mixed ushr 32)
        }
        val owners = keys.map { Any() }
        val reader = RcwIdentityReaders()
        try {
            keys.forEachIndexed { i, key ->
                assertNull(map.compareAndPublish(key, null, owners[i], null))
                for (j in 0..i) assertSame(owners[j], map.readValue(keys[j], reader))
            }
            for (i in keys.indices step 2) assertSame(owners[i], map.remove(keys[i]))
            keys.forEachIndexed { i, key ->
                if (i % 2 == 0) assertNull(map.readValue(key, reader))
                else assertSame(owners[i], map.readValue(key, reader))
            }
            for (i in keys.indices step 2) assertNull(map.compareAndPublish(keys[i], null, owners[i], null))
            keys.forEachIndexed { i, key -> assertSame(owners[i], map.remove(key)) }
            assertEquals(0, map.size)
        } finally { map.clear() }
        winRTKeepAlive(owners)
    }

    @Test
    fun erasing_entries_preserves_keys_displaced_from_an_initially_full_group() {
        val map = RcwIdentityMap()
        // Seven lanes per group. These keys share the first group at the initial capacity.
        val keys = generateSequence(0L) { it + 1 }.filter {
            val hash = rcwIdentityHash(it)
            hash >= 0 && rcwStorageIndex(hash) == 0
        }.take(10).toList()
        val values = keys.map { Any() }
        try {
            keys.forEachIndexed { i, key -> map.put(key, values[i]) }
            for (i in 0 until 7) {
                assertSame(values[i], map.remove(keys[i]))
                for (j in i + 1 until keys.size) assertSame(values[j], map.reference(keys[j])?.get())
            }
            for (i in 0 until 7) assertNull(map.compareAndPublish(keys[i], null, values[i], null))
            for (i in keys.indices) assertTrue(map.removeIfSame(keys[i], values[i]))
            assertEquals(0, map.size)
        } finally { map.clear() }
        winRTKeepAlive(values)
    }

    @Test
    fun readers_never_observe_a_missing_identity_during_continuous_replacement() {
        // C++/WinRT keeps an acquired identity valid across replacement. The
        // optimistic Kotlin lookup may linearize at either installed target.
        class Fixture {
            val map = RcwIdentityMap()
            val first = Any()
            val second = Any()
            val ready = AtomicInt(0)
            val go = AtomicInt(0)
        }
        val fixture = Fixture()
        val key = 17L
        fixture.map.put(key, fixture.first)
        val workers = List(2) { Worker.start() }
        try {
            val jobs = workers.mapIndexed { i, worker ->
                worker.execute(TransferMode.SAFE, { fixture to i }) { (f, role) ->
                    val publication = RcwIdentityReaders()
                    f.ready.fetchAndAdd(1)
                    while (f.go.load() == 0) Sleep(0u)
                    repeat(8192) { step ->
                        if (role == 0) {
                            f.map.put(17L, if (step and 1 == 0) f.second else f.first)
                            if (step < 1024) f.map.put(100L + step, f.first)
                        } else {
                            // Alternate full lookups and table reads after a reader miss.
                            val observed = if (step and 1 == 0) f.map.lookupValue(17L, publication)
                            else f.map.readValue(17L, publication)
                            check(observed === f.first || observed === f.second)
                        }
                    }
                }
            }
            val deadline = GetTickCount64() + 10000uL
            while (fixture.ready.load() < 2 && GetTickCount64() < deadline) Sleep(1u)
            assertEquals(2, fixture.ready.load())
            fixture.go.store(1)
            jobs.forEach { it.result }
        } finally {
            fixture.go.store(1)
            workers.forEach { it.requestTermination().result }
            fixture.map.clear()
        }
    }

    @Test
    fun contending_replacements_return_one_winner_and_retire_old_hot_entries() {
        // Like C++/WinRT shared-state CAS, all contenders observe the installed
        // winner; an old reader cannot delete or dereference the retired handle.
        class Attempt(val cache: RcwIdentityMap, val expected: Any, val candidate: Any,
            val start: AtomicInt, val ready: AtomicInt)
        val cache = RcwIdentityMap()
        val original = Any()
        val entry = cache.put(17L, original)
        repeat(3) { assertSame(original, entry.getHotValue()) }
        val start = AtomicInt(0)
        val ready = AtomicInt(0)
        val candidates = List(4) { Any() }
        val workers = List(4) { Worker.start() }
        try {
            val jobs = workers.mapIndexed { index, worker ->
                worker.execute(TransferMode.SAFE, { Attempt(cache, original, candidates[index], start, ready) }) { state ->
                    state.ready.fetchAndAdd(1)
                    while (state.start.load() == 0) Sleep(0u)
                    state.cache.compareAndPublish(17L, state.expected, state.candidate, null) ?: state.candidate
                }
            }
            val deadline = GetTickCount64() + 10000uL
            while (ready.load() < 4 && GetTickCount64() < deadline) Sleep(1u)
            assertEquals(4, ready.load())
            start.store(1)
            val winners = jobs.map { it.result }
            winners.forEach { assertSame(winners.first(), it) }
            assertSame(winners.first(), cache.reference(17L)?.get())
            assertTrue(!cache.removeIfSame(17L, original))
            assertNull(entry.getHotValue())
            assertNull(entry.getHotValueWithPrevious(original))
            repeat(8) { GC.collect() }
            assertSame(winners.first(), cache.reference(17L)?.get())
            winRTKeepAlive(winners)
        } finally {
            start.store(1)
            workers.forEach { it.requestTermination().result }
        }
        winRTKeepAlive(original)
        winRTKeepAlive(candidates)
    }


    @Test
    fun interleaved_weak_readers_retire_with_their_native_identity() {
        // CsWinRT leaves canonical identity to ComWrappers. A leased Native
        // reader must also become empty when its address gets a replacement.
        val map = RcwIdentityMap()
        val a = 16L
        val b = generateSequence(32L) { it + 16 }.first {
            val hash = rcwIdentityHash(it)
            rcwReaderIndex(hash) == rcwReaderIndex(rcwIdentityHash(a)) &&
                rcwStorageIndex(hash) != rcwStorageIndex(rcwIdentityHash(a))
        }
        val first = Any()
        val second = Any()
        val replacement = Any()
        val readers = RcwIdentityReaders()
        try {
            assertNull(map.compareAndPublish(a, null, first, null))
            assertNull(map.compareAndPublish(b, null, second, null))
            repeat(2) {
                assertSame(first, map.readValue(a, readers))
                assertSame(second, map.readValue(b, readers))
                assertNull(readers.get(a))
                assertNull(readers.get(b))
            }
            assertSame(first, map.readValue(a, readers))
            assertSame(second, map.readValue(b, readers))
            val retired = checkNotNull(readers.get(a))
            assertSame(first, retired.get())
            assertSame(second, checkNotNull(readers.get(b)).get())
            map.removeIfSame(a, first)
            assertNull(retired.get())
            assertNull(map.compareAndPublish(a, null, replacement, null))
            assertSame(replacement, map.readValue(a, readers))
            assertSame(second, checkNotNull(readers.get(b)).get())
        } finally {
            map.clear()
            winRTKeepAlive(first)
            winRTKeepAlive(second)
            winRTKeepAlive(replacement)
        }
    }

    @Test
    fun repeated_misses_do_not_hide_published_replaced_or_reset_identities() {
        // C++/WinRT adopts the pointer directly; Kotlin additionally preserves
        // managed identity. Reusing an absent-key result must preserve that contract.
        val cache = RcwIdentityMap()
        val first = Any()
        val second = Any()
        val keys = longArrayOf(0L, 17L, -1L, Long.MIN_VALUE, Long.MAX_VALUE)
        repeat(3) {
            for (key in keys) {
                repeat(16) { assertNull(cache.reference(key)) }
                cache.put(key, first)
                assertSame(first, cache.reference(key)?.get())
                cache.put(key, second)
                assertSame(second, cache.reference(key)?.get())
                assertSame(second, cache.remove(key))
                repeat(16) { assertNull(cache.reference(key)) }
            }
            // Growth/rehash and reset must not revive a stale absence.
            repeat(128) { cache.put(it.toLong(), first) }
            repeat(128) { assertSame(first, cache.reference(it.toLong())?.get()) }
            cache.clear()
        }
        winRTKeepAlive(first)
        winRTKeepAlive(second)
    }

    @Test
    fun repeated_absent_key_reads_allow_gc_reclamation_to_finish() {
        val cache = RcwIdentityMap()
        abandonEntries(cache)
        repeat(8) {
            repeat(1024) { assertNull(cache.reference(Long.MIN_VALUE)) }
            GC.collect()
        }
        assertEquals(0, cache.size)
        val live = Any()
        cache.put(Long.MIN_VALUE, live)
        assertSame(live, cache.reference(Long.MIN_VALUE)?.get())
        winRTKeepAlive(live)
        winRTKeepAlive(cache)
    }

    @Test
    fun gc_reclaims_dead_slots_without_cache_traffic_and_preserves_replacements() {
        // Same weak RCW lifetime as CLR ComWrappers; no lookup is needed to remove
        // abandoned identities, and a user weak handle cannot clear cache storage.
        val cache = RcwIdentityMap()
        val live = Any()
        abandonEntries(cache)
        cache.put(17L, live)
        cache.put(Long.MIN_VALUE, Unit)
        WeakReference(live).clear()
        repeat(8) { GC.collect() }
        assertEquals(2, cache.size)
        assertSame(live, cache.reference(17L)?.get())
        assertSame(Unit, cache.reference(Long.MIN_VALUE)?.get())
        cache.clear()
        abandonEntries(cache)
        repeat(8) { GC.collect() }
        assertEquals(0, cache.size)
        cache.put(19L, live)
        repeat(3) { GC.collect() }
        assertSame(live, cache.reference(19L)?.get())
        winRTKeepAlive(cache)
        winRTKeepAlive(live)
    }

    @Test
    fun collection_notification_does_not_root_the_cache() {
        val abandoned = abandonCache()
        repeat(8) { GC.collect() }
        assertNull(abandoned.get())
    }

    @Test
    fun concurrent_publication_and_gc_preserve_live_identities() {
        val cache = RcwIdentityMap()
        val owners = List(4) { Any() }
        val workers = List(4) { Worker.start() }
        try {
            val jobs = workers.mapIndexed { index, worker ->
                worker.execute(TransferMode.SAFE, { State(cache, owners[index], index) }) { state ->
                    repeat(512) { iteration ->
                        val key = (state.index * 512 + iteration).toLong()
                        repeat(4) { assertNull(state.cache.reference(key)) }
                        assertNull(state.cache.compareAndPublish(key, null, state.owner, null))
                        // ComWrappers keeps live identities while GC reclaims
                        // abandoned ones. Mix both during growth and lock
                        // contention, including mutator-assisted cleanup.
                        state.cache.compareAndPublish(-key - 1L, null, Any(), null)
                        assertSame(state.owner, state.cache.reference(key)?.get())
                        if (iteration % 128 == 0) GC.collect()
                    }
                }
            }
            jobs.forEach { it.result }
        } finally {
            workers.forEach { it.requestTermination().result }
        }
        repeat(8) { GC.collect() }
        assertEquals(2048, cache.size)
        repeat(2048) { assertSame(owners[it / 512], cache.reference(it.toLong())?.get()) }
        winRTKeepAlive(owners)
    }

    @Test
    fun deleting_a_colliding_group_preserves_later_keys_and_leased_readers() {
        val cache = RcwIdentityMap()
        // Produce distinct keys with identical high hash bits and fingerprints.
        // Vary all home choices, including the lane reserved for the control
        // word. The inverse multiplier also makes zero a live identity.
        val keys = LongArray(96) { index ->
            val hash = index.toLong() or ((index % 8).toLong() shl 16)
            val mixed = hash * -1018231460777725123L
            mixed xor (mixed ushr 32)
        }
        val owners = List(keys.size) { Any() }
        val readers = keys.mapIndexed { index, key -> cache.put(key, owners[index]) }
        for (i in 0 until 64 step 2) assertSame(owners[i], cache.remove(keys[i]))
        repeat(3) { GC.collect() }
        for (i in keys.indices) {
            if (i < 64 && i % 2 == 0) {
                assertNull(readers[i].get())
                assertNull(cache.reference(keys[i]))
                assertNull(cache.compareAndPublish(keys[i], null, owners[i], null))
            } else {
                assertSame(owners[i], readers[i].get())
                assertSame(owners[i], cache.compareAndPublish(keys[i], null, Any(), null))
            }
        }
        assertEquals(keys.size, cache.size)
        for (i in keys.indices.reversed()) assertSame(owners[i], cache.remove(keys[i]))
        assertEquals(0, cache.size)
        winRTKeepAlive(owners)
    }


    @Test
    fun retired_hot_entries_cannot_read_reused_external_handles() {
        // ComWrappers cache removal must not let a previously captured hot entry
        // dereference freed handle storage or observe a replacement object's identity.
        val cache = RcwIdentityMap()
        val first = cache.put(1L, Unit)
        repeat(3) { assertSame(Unit, first.getHotValue()) }
        val target = Any()
        val replacement = cache.put(1L, target)
        assertNull(first.getHotValue())
        assertSame(target, replacement.getHotValue())
        assertSame(target, cache.remove(1L))
        assertNull(replacement.get())
        val cleared = cache.put(2L, Unit)
        cache.clear()
        assertNull(cleared.getHotValue())
        cache.clear()
    }

    @Test
    fun collecting_the_map_retires_entries_still_held_by_hot_readers() {
        val (cache, entry) = abandonCacheWithHotEntry()
        repeat(12) { GC.collect() }
        assertNull(cache.get())
        // Unit cannot be collected. A null result verifies storage retirement,
        // rather than merely observing collection of the weak target.
        assertNull(entry.getHotValue())
    }

    @Test
    fun reused_weak_entries_do_not_extend_the_targets_lifetime() {
        val cache = RcwIdentityMap()
        val entry = abandonReusedEntry(cache)
        repeat(12) { GC.collect() }
        assertNull(entry.getHotValue())
        assertEquals(0, cache.size)
        winRTKeepAlive(cache)
    }

    @Test
    fun concurrent_hot_reads_removal_and_collection_do_not_reuse_identities() {
        val cache = RcwIdentityMap()
        val readers = HotReaders()
        val workers = List(2) { Worker.start() }
        val jobs = workers.map { worker ->
            worker.execute(TransferMode.SAFE, { readers }) { shared ->
                shared.ready.fetchAndAdd(1)
                var reads = 0
                while (shared.stop.load() == 0) {
                    val entry = shared.entry.load()
                    val value = entry?.getHotValue() as? IdentityValue
                    if (value != null) assertEquals(entry.key, value.key)
                    reads++
                }
                reads
            }
        }
        try {
            val deadline = GetTickCount64() + 10_000uL
            while (readers.ready.load() != 2 && GetTickCount64() < deadline) Sleep(1u)
            assertEquals(2, readers.ready.load())
            repeat(8192) { index ->
                val key = index.toLong()
                val value = IdentityValue(key)
                val entry = cache.put(key, value)
                // Cover untouched entries, promotion in progress, and already promoted reads.
                val reads = when (index % 3) {
                    0 -> 0
                    1 -> 1
                    else -> 3
                }
                repeat(reads) { assertSame(value, entry.getHotValue()) }
                readers.entry.store(entry)
                if (index % 2 == 0) cache.remove(key) else cache.clear()
                assertNull(entry.getHotValue(), "A retired reader must stay invalid during concurrent promotion")
                if (index % 256 == 0) GC.collect()
                winRTKeepAlive(value)
            }
        } finally {
            readers.stop.store(1)
            workers.forEach { it.requestTermination().result }
            cache.clear()
        }
        jobs.forEach { assertTrue(it.result > 0) }
        assertNull(readers.entry.load()?.getHotValue())
    }

    private fun abandonEntries(cache: RcwIdentityMap) {
        repeat(2048) { cache.put(it.toLong(), Any()) }
    }

    private fun abandonCache(): WeakReference<RcwIdentityMap> {
        val cache = RcwIdentityMap()
        cache.put(1L, Unit)
        return WeakReference(cache)
    }

    private fun abandonCacheWithHotEntry(): Pair<WeakReference<RcwIdentityMap>, RcwIdentityReference> {
        val cache = RcwIdentityMap()
        val entry = cache.put(1L, Unit)
        repeat(3) { assertSame(Unit, entry.getHotValue()) }
        return WeakReference(cache) to entry
    }

    private fun abandonReusedEntry(cache: RcwIdentityMap): RcwIdentityReference {
        val value = Any()
        val entry = cache.put(1L, value)
        repeat(3) { assertSame(value, entry.getHotValue()) }
        return entry
    }

    private class IdentityValue(val key: Long)

    private class HotReaders {
        val ready = AtomicInt(0)
        val stop = AtomicInt(0)
        val entry = AtomicReference<RcwIdentityReference?>(null)
    }

    private class State(val cache: RcwIdentityMap, val owner: Any, val index: Int)
}
