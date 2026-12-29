@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package io.github.composefluent.winrt.runtime

import microsoft.ui.xaml.interop.NotifyCollectionChangedEventArgs
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

class WinRTTypeRegistrySynchronizationTest {
    @BeforeTest
    @AfterTest
    fun resetRegistries() {
        ComWrappersSupport.clearRegistriesForTests()
    }

    @Test
    fun alias_registered_while_another_thread_updates_the_type_is_kept() {
        // #33: `update` read the entry, another thread added an alias, then `update` wrote back the stale copy.
        WinRTTypeRegistry.register(WinRTTypeId(UpdatedType::class, "Test.UpdatedType"))
        val transforming = AtomicInt(0)
        val aliasStarted = AtomicInt(0)
        val aliasDone = AtomicInt(0)
        runReferenceContentionWorkers(2) { worker ->
            if (worker == 0) {
                WinRTTypeRegistry.update(UpdatedType::class) { existing ->
                    transforming.store(1)
                    // Hold the read-modify-write open until the alias lands, or briefly if it has to wait for us.
                    awaitFlag(aliasStarted)
                    val started = TimeSource.Monotonic.markNow()
                    while (aliasDone.load() == 0 && started.elapsedNow() < 200.milliseconds) referenceContentionYield()
                    existing!!.copy(aliases = existing.aliases + "Test.UpdatedType.A")
                }
            } else {
                awaitFlag(transforming)
                aliasStarted.store(1)
                WinRTTypeRegistry.registerAlias(UpdatedType::class, "Test.UpdatedType.B")
                aliasDone.store(1)
            }
        }
        assertEquals(UpdatedType::class, WinRTTypeRegistry.findByName("Test.UpdatedType.A")?.kClass)
        assertEquals(UpdatedType::class, WinRTTypeRegistry.findByName("Test.UpdatedType.B")?.kClass)
    }

    @Test
    fun reentrant_reads_and_failed_transforms_preserve_the_registered_indexes() {
        val entry = WinRTTypeId(UpdatedType::class, "Test.Before", helperType = Writer0::class, aliases = setOf("Test.Alias"))
        WinRTTypeRegistry.register(entry)
        val generation = WinRTTypeRegistry.referenceArgumentGeneration
        assertFailsWith<IllegalStateException> {
            WinRTTypeRegistry.update(UpdatedType::class) { previous ->
                assertSame(previous, WinRTTypeRegistry.findByName("Test.Alias"))
                error("abort before publishing")
            }
        }
        assertSame(generation, WinRTTypeRegistry.referenceArgumentGeneration)
        assertSame(entry, WinRTTypeRegistry.findByClass(UpdatedType::class))
        assertSame(entry, WinRTTypeRegistry.findByHelperClass(Writer0::class))
        val replacement = WinRTTypeRegistry.update(UpdatedType::class) { previous ->
            WinRTTypeRegistry.register(WinRTTypeId(Writer1::class, "Test.Alias"))
            checkNotNull(previous).copy(projectedTypeName = "Test.After", helperType = Writer2::class, aliases = emptySet())
        }
        assertNull(WinRTTypeRegistry.findByHelperClass(Writer0::class))
        assertNull(WinRTTypeRegistry.findByName("Test.Before"))
        assertSame(replacement, WinRTTypeRegistry.findByName("Test.After"))
        assertSame(replacement, WinRTTypeRegistry.findByHelperClass(Writer2::class))
        assertEquals(Writer1::class, WinRTTypeRegistry.findByName("Test.Alias")?.kClass)
    }

    @Test
    fun exact_name_wins_and_folded_matches_follow_the_iid_and_active_spelling_order() {
        fun lookup(name: String, iid: Guid = IID.IUnknown) =
            WinRTTypeRegistry.findByTypeHandle(WinRTTypeHandle(name, iid))
        val first = WinRTTypeId(Writer0::class, "Test.Widget", iid = IID.IUnknown, aliases = setOf("Test.First"))
        val second = WinRTTypeId(Writer1::class, "TEST.WIDGET", iid = IID.IUnknown)
        val distinct = WinRTTypeId(Writer2::class, "test.WIDGET", iid = IID.IInspectable)
        for (entry in listOf(first, second, distinct)) WinRTTypeRegistry.register(entry)
        assertSame(first, lookup("Test.Widget", IID.IInspectable))
        assertSame(first, lookup("test.widget"))
        assertSame(distinct, lookup("test.widget", IID.IInspectable))
        assertNull(lookup("test.widget", IID.IActivationFactory))
        assertSame(first, lookup("test.first"))
        val generation = WinRTTypeRegistry.referenceArgumentGeneration
        val changed = first.copy(iid = IID.IActivationFactory, aliases = setOf("Test.Second"))
        WinRTTypeRegistry.register(changed)
        assertNotSame(generation, WinRTTypeRegistry.referenceArgumentGeneration)
        assertSame(second, lookup("test.widget"))
        assertSame(changed, lookup("test.widget", IID.IActivationFactory))
        assertNull(lookup("test.first"))
        assertSame(changed, lookup("test.second", IID.IActivationFactory))
        // Another class takes over an exact spelling. Removing its former owner cannot erase it.
        val replacement = distinct.copy(aliases = setOf("Test.Second"))
        WinRTTypeRegistry.register(replacement)
        WinRTTypeRegistry.register(first.copy(projectedTypeName = "Test.Moved"))
        assertSame(replacement, lookup("test.second", IID.IInspectable))
        assertNull(lookup("test.second", IID.IActivationFactory))
        assertSame(second, lookup("test.widget"))
        WinRTTypeRegistry.register(second.copy(iid = null))
        assertNull(lookup("test.widget"))
        assertSame(replacement, lookup("test.widget", IID.IInspectable))
    }

    @Test
    fun repeated_registration_and_renames_keep_only_current_nonblank_spellings() {
        val initial = WinRTTypeId(
            Writer0::class, "Test.Name", iid = IID.IUnknown,
            runtimeClassName = "Test.Name", boxedName = "Test.Box",
            aliases = setOf("Test.Name", "Test.Box", "Test.Keep", " "),
        )
        repeat(2) { WinRTTypeRegistry.register(initial) }
        assertSame(initial, WinRTTypeRegistry.findByName("Test.Name"))
        assertSame(initial, WinRTTypeRegistry.findByName("Test.Box"))
        assertNull(WinRTTypeRegistry.findByName(" "))
        val renamed = initial.copy(
            projectedTypeName = "Test.Keep", runtimeClassName = "Test.New", boxedName = "Test.New", aliases = emptySet(),
        )
        WinRTTypeRegistry.register(renamed)
        for (name in listOf("Test.Name", "Test.Box", "Test.Keep", "Test.New")) {
            val expected = renamed.takeIf { name == "Test.Keep" || name == "Test.New" }
            assertSame(expected, WinRTTypeRegistry.findByName(name))
            assertSame(expected, WinRTTypeRegistry.findByTypeHandle(WinRTTypeHandle(name.lowercase(), IID.IUnknown)))
        }
    }

    @Test
    fun handle_lookup_matches_kotlin_case_rules_including_non_ascii_aliases() {
        val names = setOf("Sample.Σ", "Sample.İ", "Sample.K", "Sample.𐐀")
        val id = WinRTTypeId(Writer0::class, "Test.Handle", iid = IID.IInspectable, aliases = names)
        WinRTTypeRegistry.register(id)
        for (name in listOf("sample.ς", "sample.i", "sample.k", "sample.𐐨", "sample.notpresent")) {
            val expected = id.takeIf { names.any { it.equals(name, ignoreCase = true) } }
            assertSame(expected, WinRTTypeRegistry.findByTypeHandle(WinRTTypeHandle(name, IID.IInspectable)), name)
        }
    }

    @Test
    fun concurrent_registrations_and_lookups_keep_every_entry() {
        // Probabilistic on unsynchronized maps, deterministic once the registry is thread-safe.
        val writers = writerTypes.size
        val ready = AtomicInt(0)
        val progress = AtomicInt(0)
        val finished = AtomicInt(0)
        val failure = AtomicReference<Throwable?>(null)
        // This miss exercises the folded index during writes.
        val unknownHandle = WinRTTypeHandle("test.registryrace.unknown", Guid("8e2c2a7d-0b5b-4b8e-9f6a-3c1d2e4f5a6b"))
        runReferenceContentionWorkers(writers + 1) { worker ->
            ready.fetchAndAdd(1)
            while (ready.load() != writers + 1) referenceContentionYield()
            try {
                if (worker == writers) {
                    // Interleave lookups with the writers without monopolizing a core.
                    var seen = -1
                    while (finished.load() != writers) {
                        val current = progress.load()
                        if (current == seen) {
                            referenceContentionYield()
                        } else {
                            seen = current
                            assertNull(WinRTTypeRegistry.findByTypeHandle(unknownHandle))
                        }
                    }
                } else {
                    repeat(registrationsPerWriter) { i ->
                        // Each rename must replace both exact and folded entries.
                        val name = "Test.RegistryRace.W$worker.N$i"
                        val entry = WinRTTypeId(writerTypes[worker], name, iid = IID.IUnknown)
                        WinRTTypeRegistry.register(entry)
                        assertSame(entry, WinRTTypeRegistry.findByTypeHandle(WinRTTypeHandle(name.lowercase(), IID.IUnknown)))
                        WinRTTypeRegistry.registerRuntimeClassInfo("Test.RegistryRace.W$worker.R$i")
                        progress.fetchAndAdd(1)
                    }
                }
            } catch (error: Throwable) {
                failure.compareAndSet(null, error)
            } finally {
                if (worker != writers) finished.fetchAndAdd(1)
            }
        }
        failure.load()?.let { throw it }
        val last = registrationsPerWriter - 1
        writerTypes.forEachIndexed { worker, type ->
            assertEquals(type, WinRTTypeRegistry.findByName("Test.RegistryRace.W$worker.N$last")?.kClass)
            assertNull(WinRTTypeRegistry.findByName("Test.RegistryRace.W$worker.N${last - 1}"))
            repeat(registrationsPerWriter) { i ->
                assertEquals(
                    "Test.RegistryRace.W$worker.R$i",
                    WinRTTypeRegistry.findRuntimeClassInfo("Test.RegistryRace.W$worker.R$i")?.runtimeClassName,
                )
            }
        }
    }

    @Test
    fun concurrent_bootstrap_returns_only_after_built_in_mappings_are_registered() {
        // Probabilistic on the old flags: a caller that saw another thread mid-registration returned early.
        // The fix can't fail this; the old code can pass it. Each worker enters through a different caller,
        // one of them from inside `ManagedTypeNameCache`'s compute.
        val entryPoints = listOf<() -> Unit>(
            { ensureProjectionMappingsRegistered() },
            { Projections.isTypeWindowsRuntimeType(NotifyCollectionChangedEventArgs::class) },
            { TypeNameSupport.getNameForType(NotifyCollectionChangedEventArgs::class) },
            { TypeProjection.resolveManagedTypeName(NotifyCollectionChangedEventArgs::class) },
        )
        val workers = entryPoints.size
        val missing = AtomicInt(0)
        val failure = AtomicReference<Throwable?>(null)
        repeat(20) {
            WinRTTypeRegistry.clearForTests()
            val ready = AtomicInt(0)
            runReferenceContentionWorkers(workers) { worker ->
                ready.fetchAndAdd(1)
                while (ready.load() != workers) referenceContentionYield()
                try {
                    entryPoints[worker]()
                    // `XamlSystemProjectionMappings` registers these last.
                    val muxType = WinRTTypeRegistry.findByName("Microsoft.UI.Xaml.Interop.NotifyCollectionChangedEventArgs")?.kClass
                    val wuxType = WinRTTypeRegistry.findByName("Windows.UI.Xaml.Interop.NotifyCollectionChangedEventArgs")?.kClass
                    if (muxType != NotifyCollectionChangedEventArgs::class || wuxType != NotifyCollectionChangedEventArgs::class) {
                        missing.fetchAndAdd(1)
                    }
                } catch (error: Throwable) {
                    failure.compareAndSet(null, error)
                }
            }
        }
        failure.load()?.let { throw it }
        assertEquals(0, missing.load(), "callers that returned before the built-in mappings were registered")
    }

    private fun awaitFlag(flag: AtomicInt) {
        while (flag.load() == 0) referenceContentionYield()
    }

    private class UpdatedType
    private class Writer0
    private class Writer1
    private class Writer2
    private class Writer3

    private companion object {
        const val registrationsPerWriter = 1000
        val writerTypes = listOf(Writer0::class, Writer1::class, Writer2::class, Writer3::class)
    }
}
