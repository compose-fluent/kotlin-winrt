package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

internal expect fun withDynamicProbe(test: ((Int, Long) -> Long) -> Unit)

class DynamicInspectablePicTest {
    private class Wrapper(override val nativeObject: IInspectableReference) : IWinRTObject

    private fun fixture(test: ((Int, Long) -> Long) -> Unit) {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            withDynamicProbe { probe ->
                ComWrappersSupport.clearRegistriesForTests()
                try {
                    ComWrappersSupport.registerSealedRuntimeClassFactory(
                        WinRTTypeHandle("test.DynamicPic", IID.IInspectable), WinRTObjectReferenceMarshalingType.Agile,
                    ) { reference, _ -> Wrapper(reference) }
                    test(probe)
                    assertEquals(0L, probe(5, 0), "live COM objects")
                } finally {
                    ComWrappersSupport.clearRegistriesForTests()
                }
            }
        }
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun reentrant_fused_factory_keeps_the_first_published_owner_and_releases_the_loser() = fixture { probe ->
        ComWrappersSupport.clearRegistriesForTests()
        val type = WinRTTypeHandle("test.DynamicPic", IID.IInspectable)
        class Fused(bits: Long, canonical: Boolean) :
            WinRTObjectBase<IInspectableReference>(null, type, bits, canonical, null)
        var reenter = true
        lateinit var nested: Fused
        lateinit var loser: Fused
        ComWrappersSupport.registerSealedRuntimeClassFactory(type, WinRTObjectReferenceMarshalingType.Agile,
            { bits, canonical ->
                val candidate = Fused(bits, canonical)
                if (reenter) {
                    reenter = false
                    loser = candidate
                    nested = ComWrappersSupport.createRcwForComObject(RawAddress(bits)) as Fused
                }
                candidate
            },
        ) { _, _ -> error("Unexpected reference factory") }
        fun create() = ComWrappersSupport.createRcwForOwnedComObject(RawAddress(probe(0, 0))) as Fused
        val result = create()
        assertSame(nested, result)
        assertFalse(result.hasMaterializedNativeObject)
        assertTrue(loser.isObjectDisposed)
        assertFalse(loser.hasMaterializedNativeObject)
        result.nativeObject.close()
        assertEquals(0L, probe(5, 0))
        val names = probe(3, 0)
        val hit = create()
        assertFalse(hit.hasMaterializedNativeObject)
        assertEquals(names, probe(3, 0))
        hit.nativeObject.close()
    }

    @Test
    fun fresh_instances_skip_names_but_aliases_follow_their_outer() = fixture { probe ->
        fun fresh() = RawAddress(probe(0, 0))
        fun names() = probe(3, 0)
        fun owned(p: RawAddress) = ComWrappersSupport.createRcwForOwnedComObject(p) as Wrapper
        val first = fresh()
        val table = PlatformAbi.readInt64(first)
        owned(first).nativeObject.close()
        assertTrue(assertNotNull(DynamicInspectablePic.lookup(table)).defaultIsPrimary)
        val before = names()
        val outer = fresh()
        val wrapper = owned(outer)
        wrapper.nativeObject.use {
            assertSame(wrapper, ComWrappersSupport.createRcwForComObject(outer))
            val alias = RawAddress(probe(0, outer.value))
            assertEquals(table, PlatformAbi.readInt64(alias))
            assertSame(wrapper, owned(alias))
            assertEquals(before, names())
        }
        val borrowed = fresh()
        try {
            (ComWrappersSupport.createRcwForComObject(borrowed) as Wrapper).nativeObject.close()
            assertEquals(before, names())
        } finally {
            WinRTPlatformApi.releaseRaw(borrowed)
        }
        val uncached = fresh()
        try {
            val alias = RawAddress(probe(0, uncached.value))
            val result = ComWrappersSupport.createRcwForOwnedComObject(alias, false) as Wrapper
            result.nativeObject.close()
            assertEquals(before + 1, names())
        } finally {
            WinRTPlatformApi.releaseRaw(uncached)
        }
        RcwProjectionFactoryRegistry.invalidateDynamicProjectionPlans()
        assertNull(DynamicInspectablePic.lookup(table))
        owned(fresh()).nativeObject.close()
        assertNotNull(DynamicInspectablePic.lookup(table))
        ComWrappersSupport.clearRegistriesForTests()
        assertNull(DynamicInspectablePic.lookup(table))
    }

    @Test
    fun primary_constructor_failure_releases_the_transferred_reference_once() = fixture { probe ->
        ComWrappersSupport.clearRegistriesForTests()
        var fail = false
        ComWrappersSupport.registerSealedRuntimeClassFactory(
            WinRTTypeHandle("test.DynamicPic", IID.IInspectable), WinRTObjectReferenceMarshalingType.Agile,
        ) { reference, _ ->
            check(!fail)
            Wrapper(reference)
        }
        fun create() = ComWrappersSupport.createRcwForOwnedComObject(RawAddress(probe(0, 0))) as Wrapper
        create().nativeObject.close()
        val names = probe(3, 0)
        fail = true
        assertFailsWith<IllegalStateException> { create() }
        assertEquals(names, probe(3, 0))
    }

    @Test
    fun closed_struct_skips_name_and_reference_query_and_consumes_each_result() = fixture { probe ->
        WinRTValueBoxingRegistration.registerStruct(
            type = Point::class, projectedTypeName = "Windows.Foundation.Point",
            signature = "struct(Windows.Foundation.Point;f4;f4)", adapter = Point.Metadata,
            arrayType = emptyArray<Point>()::class,
        )
        fun read() {
            val pointer = RawAddress(probe(1, 0))
            val table = PlatformAbi.readInt64(pointer)
            assertEquals(Point(3f, 5f), ComWrappersSupport.createRcwForOwnedComObject(pointer))
            assertNotNull(DynamicInspectablePic.lookup(table))
            assertEquals(0L, probe(5, 0))
        }
        read()
        val names = probe(3, 0)
        val queries = probe(4, 0)
        read()
        assertEquals(names, probe(3, 0))
        assertEquals(queries, probe(4, 0))
    }

    @Test
    fun erased_pair_keeps_the_raw_wrapper_and_identity() = fixture { probe ->
        val before = probe(3, 0)
        repeat(2) {
            val pointer = RawAddress(probe(6, 0))
            val table = PlatformAbi.readInt64(pointer)
            val raw = ComWrappersSupport.createRcwForOwnedComObject(pointer) as IInspectableReference
            raw.use {
                assertSame(raw, ComWrappersSupport.createRcwForComObject(pointer))
                assertTrue(DynamicInspectablePic.lookup(table)?.plan?.factory is ClosedPairFactory)
            }
        }
        assertEquals(before + 1, probe(3, 0))
    }

    @Test
    fun proxy_heap_and_runtime_tables_are_excluded() = fixture { probe ->
        val proxy = RawAddress(probe(2, 0))
        val table = PlatformAbi.readInt64(proxy)
        (ComWrappersSupport.createRcwForOwnedComObject(proxy) as Wrapper).nativeObject.close()
        assertNull(DynamicInspectablePic.lookup(table))
        WinRTInspectableComObject.inspectableBox(null, "test.DynamicPic").use { host ->
            host.createReference(IID.IInspectable).use {
                val heap = PlatformAbi.readInt64(it.pointer.asRawAddress())
                assertFalse(pinExternalInspectableTable(heap))
                val owned = it.acquireOwnedPointer().asRawAddress()
                (ComWrappersSupport.createRcwForOwnedComObject(owned) as Wrapper).nativeObject.close()
                assertNull(DynamicInspectablePic.lookup(heap))
            }
        }
        if (PlatformValueBox.available) {
            assertFalse(pinExternalInspectableTable(PlatformValueBox.table(0)))
            assertNull(DynamicInspectablePic.lookup(PlatformValueBox.table(0)))
        }
    }
}
