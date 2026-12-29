@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class GeneratedProjectionModuleTest {
    private interface First
    private interface Second
    private val iid = Guid("d75ebfaa-fd99-4477-bf8b-e0ed3a19e53e")

    @BeforeTest fun setup() = WinRTTypeRegistry.clearForTests()
    @AfterTest fun cleanup() = WinRTTypeRegistry.clearForTests()

    private fun indexed(vararg records: String, dispatch: (Int) -> GeneratedProjectionBlock): GeneratedProjectionModule {
        val tables = JvmProjectionIndex.encode(records.asList())
        return generatedIndexedProjectionModule(Array(records.size) { records[it] },
            tables.names.segments, tables.classes.segments, tables.interfaces.segments, dispatch)
    }

    private object Tracker { var hits = 0 }
    private interface Live {
        companion object Metadata { init { Tracker.hits++ } }
    }

    @Test fun shrinkable_skips_pruned_rows_and_initializes_only_live_metadata() {
        val records = arrayOf("removed.Type\tPruned.Type\tInterface\t\t$iid\n" +
            "${Live::class.java.name}\tLive.Type\tInterface\t\t$iid")
        val tables = JvmProjectionIndex.encode(records.asList())
        registerGeneratedProjectionTypeIndexModule(generatedShrinkableProjectionModule(records,
            tables.names.segments, tables.classes.segments, tables.interfaces.segments, this::class))
        assertNull(WinRTTypeRegistry.findByName("Pruned.Type"))
        assertEquals(0, Tracker.hits)
        repeat(3) {
            assertEquals(Live::class, WinRTTypeRegistry.findByName("Live.Type")?.kClass)
            assertEquals(iid, requireRegisteredWinRTInterfaceTypeHandle(Live::class).interfaceId)
        }
        assertEquals(1, Tracker.hits)
    }

    @Test fun cold_install_keeps_resolvers_unloaded_and_checks_full_keys_before_dispatch() {
        val loaded = mutableListOf<Int>()
        val initialized = mutableListOf<Int>()
        val module = indexed(
            "${First::class.java.name}\tIndex.Aa\tInterface\t\t$iid",
            "${Second::class.java.name}\tIndex.BB\tInterface\t\t",
        ) { block ->
            loaded.add(block)
            generatedProjectionBlock("") { _, initialize ->
                if (initialize) initialized.add(block)
                if (block == 0) First::class else Second::class
            }
        }
        registerGeneratedProjectionTypeIndexModule(module)
        assertEquals("Index.Aa".hashCode(), "Index.BB".hashCode())
        assertNull(WinRTTypeRegistry.findByName("Index.Missing"))
        assertEquals(emptyList(), loaded)
        assertEquals(Second::class, WinRTTypeRegistry.findByName("Index.BB")?.kClass)
        assertEquals(listOf(1), loaded)
        repeat(3) { assertEquals(iid, requireRegisteredWinRTInterfaceTypeHandle(First::class).interfaceId) }
        assertEquals(listOf(1, 0), initialized)
        WinRTTypeRegistry.clearForTests()
        registerGeneratedProjectionTypeIndexModule(module)
        assertEquals(First::class, WinRTTypeRegistry.findByTypeHandle(WinRTTypeHandle("index.aa", iid))?.kClass)
        assertEquals(listOf(1, 0, 0), initialized)
    }

    @Test fun one_binary_class_keeps_all_aliases_in_producer_order_and_checks_the_full_key() {
        val names = listOf("Alias.Aa", "Alias.BB", "Alias.Third")
        val initialized = mutableListOf<Int>()
        val module = indexed(names.joinToString("\n") { "${First::class.java.name}\t$it\tInterface\t\t$iid" }) {
            generatedProjectionBlock("") { slot, initialize ->
                if (initialize) initialized.add(slot)
                First::class
            }
        }
        registerGeneratedProjectionTypeIndexModule(module)
        assertEquals(First::class, WinRTTypeRegistry.findByClass(First::class)?.kClass)
        assertEquals(listOf(0, 1, 2), initialized)
        names.forEach { assertEquals(First::class, WinRTTypeRegistry.findByName(it)?.kClass) }
        assertEquals(listOf(0, 1, 2), initialized)
    }

    @Test fun failed_or_recursive_initialization_does_not_publish_a_partial_slot() {
        var attempts = 0
        var literals = 0
        val module = indexed("${First::class.java.name}\tRetry.First\tInterface\t\t$iid") {
            generatedProjectionBlock("") { _, initialize ->
                if (initialize) {
                    assertNull(WinRTTypeRegistry.findByName("Retry.First"))
                    if (++attempts == 1) error("retry")
                } else {
                    literals++
                }
                First::class
            }
        }
        registerGeneratedProjectionTypeIndexModule(module)
        assertFailsWith<IllegalStateException> { WinRTTypeRegistry.findByClass(First::class) }
        assertEquals(First::class, WinRTTypeRegistry.findByName("Retry.First")?.kClass)
        assertEquals(2, attempts)
        assertEquals(1, literals)
        WinRTTypeRegistry.clearForTests()
        registerGeneratedProjectionTypeIndexModule(module)
        assertEquals(First::class, WinRTTypeRegistry.findByClass(First::class)?.kClass)
        assertEquals(2, literals)
        assertEquals(3, attempts)
    }

    @Test fun nested_failure_unwinds_both_slots_and_allows_retry_by_name() {
        val attempts = mutableListOf<Int>()
        val module = indexed(
            "${First::class.java.name}\tNested.A\tInterface\t\t$iid",
            "${Second::class.java.name}\tNested.B\tInterface\t\t",
        ) { block ->
            generatedProjectionBlock("") { _, initialize ->
                if (initialize) {
                    attempts.add(block)
                    if (block == 0) {
                        assertEquals(Second::class, WinRTTypeRegistry.findByClass(Second::class)?.kClass)
                    } else {
                        assertNull(WinRTTypeRegistry.findByName("Nested.A"))
                        if (attempts.size == 2) error("retry nested lookup")
                    }
                }
                if (block == 0) First::class else Second::class
            }
        }
        registerGeneratedProjectionTypeIndexModule(module)
        assertFailsWith<IllegalStateException> { WinRTTypeRegistry.findByClass(First::class) }
        assertEquals(First::class, WinRTTypeRegistry.findByName("Nested.A")?.kClass)
        assertEquals(Second::class, WinRTTypeRegistry.findByName("Nested.B")?.kClass)
        assertEquals(listOf(0, 1, 0, 1), attempts)
    }

    @Test fun racing_first_lookups_reuse_the_descriptor_published_by_metadata() {
        val handle = WinRTTypeHandle("Index.Typed", iid)
        val initializing = CountDownLatch(2)
        // Model the JVM's single <clinit> while both threads are in the slot resolver.
        val metadata by lazy {
            Projections.registerGeneratedRuntimeClass(First::class, handle, "", Second::class, "Index.IDefault", "{$iid}")
            checkNotNull(WinRTTypeRegistry.findByClass(First::class))
        }
        val module = indexed("${First::class.java.name}\tIndex.Typed\tRuntimeClass\t\t") {
            generatedProjectionBlock("") { _, initialize ->
                if (initialize) {
                    initializing.countDown()
                    assertTrue(initializing.await(5, TimeUnit.SECONDS))
                    assertEquals(Second::class, metadata.defaultInterface)
                }
                First::class
            }
        }
        registerGeneratedProjectionTypeIndexModule(module)
        val first = CompletableFuture.supplyAsync { WinRTTypeRegistry.findByClass(First::class) }
        val second = WinRTTypeRegistry.findByName("Index.Typed")
        assertSame(metadata, first.get(5, TimeUnit.SECONDS))
        assertSame(metadata, second)
        assertEquals("Index.IDefault", WinRTTypeRegistry.findRuntimeClassInfo("Index.Typed")?.defaultInterfaceName)
    }

    @Test fun conflicting_module_cannot_publish_aliases_or_replace_the_original_owner() {
        val first = indexed("${First::class.java.name}\tAlias.First\tInterface\t\t$iid") {
            generatedProjectionBlock("") { _, _ -> First::class }
        }
        val conflict = indexed(
            "${Second::class.java.name}\tAlias.Other\tInterface\t\t$iid",
            "${Second::class.java.name}\tAlias.First\tInterface\t\t$iid",
        ) { generatedProjectionBlock("") { _, _ -> Second::class } }
        registerGeneratedProjectionTypeIndexModule(first)
        assertFailsWith<IllegalArgumentException> { registerGeneratedProjectionTypeIndexModule(conflict) }
        assertNull(WinRTTypeRegistry.findByName("Alias.Other"))
        assertEquals(First::class, WinRTTypeRegistry.findByName("Alias.First")?.kClass)
    }
}
