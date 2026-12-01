package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalAtomicApi::class)
class ManagedComInboundBindingTest {

    @Test
    fun shared_callbacks_select_the_receivers_interface_even_when_hosts_order_it_differently() {
        if (!PlatformRuntime.isWindows) return
        // CsWinRT ComputeVtables fixes a method entry by interface; GetInstance resolves its own receiver.
        val shared = Guid("b36b1c54-97c2-4bb0-b86b-c8a69c84b1be")
        val other = Guid("2ba4f4ea-3120-4d49-b06b-8ab3d966b292")
        fun definition(iid: Guid, offset: Int) = WinRTInspectableInterfaceDefinition(
            iid,
            listOf(
                WinRTInspectableMethodDefinition(
                    ComMethodSignature.of(ComAbiValueKind.Int32),
                    managedRawWordHandler = ManagedComRawWordCallback { value, n, _, _, _, _, _ ->
                        (value as Int) + offset + n.toInt()
                    },
                ),
                WinRTInspectableMethodDefinition(
                    ComMethodSignature.of(ComAbiValueKind.Double),
                    managedHandler = { value, args -> (value as Int) + offset + (args.single() as Double).toInt() },
                ),
            ),
        )
        val first = listOf(definition(shared, 2), definition(other, 4))
        val second = listOf(definition(other, 8), definition(shared, 16))
        WinRTInspectableComObject(first, defaultInterfaceId = shared, managedValue = 100).use { a ->
            WinRTInspectableComObject(second, defaultInterfaceId = other, managedValue = 200).use { b ->
                val p = a.borrowCachedInterfacePointer(shared)
                val q = b.borrowCachedInterfacePointer(shared)
                assertEquals(PlatformAbi.readPointer(p), PlatformAbi.readPointer(q))
                for ((ptr, value) in listOf(p to 102, q to 216, a.borrowCachedInterfacePointer(other) to 104)) {
                    assertEquals(value + 3, ComVtableInvoker.invokeArgs(ptr.asRawComPtr(), 6, 3))
                    assertEquals(value + 7, ComVtableInvoker.invokeGeneric(
                        ptr.asRawComPtr(), 7, ComMethodSignature.of(ComAbiValueKind.Double), longArrayOf(7.25.toBits()),
                    ))
                }
            }
        }
    }

    @Test
    fun shared_cleanup_releases_its_state_even_when_an_earlier_hook_throws() {
        // CsWinRT ComWrappers destruction releases identity bookkeeping with the
        // CCW. A Kotlin cleanup extension must not strand that bookkeeping.
        val target = Any()
        val owner = Any()
        var cleaned = 0
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList())),
            managedValue = target,
            cleanupAction = { error("cleanup extension failed") },
        )
        val binding = assertNotNull(winRTProjectionInboundBinding(host.borrowCachedInterfacePointer(IID.IInspectable).value))
        host.setCleanupState(owner) { state, value ->
            assertSame(owner, state)
            assertSame(target, value)
            assertNull(binding.strongValue)
            assertTrue(managedComInboundHotEntry.load() !== binding)
            cleaned++
        }
        assertFailsWith<IllegalStateException> { host.close() }
        host.close()
        assertEquals(1, cleaned)
    }

    @Test
    fun final_native_release_cleans_a_deferred_target_without_allocating_weak_storage() {
        // CsWinRT ComWrappers holds the target while native references own the CCW.
        // A delegate handle supplies the first target; terminal cleanup needs no weak root.
        val target = Any()
        var cleanupTarget: Any? = null
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList())),
            managedValue = target,
            weakManagedValue = true,
            deferManagedWeakReference = true,
            cleanupAction = { cleanupTarget = it },
        )
        val binding = assertNotNull(winRTProjectionInboundBinding(host.borrowCachedInterfacePointer(IID.IInspectable).value))
        assertNull(binding.weakReference)
        host.createReferenceForKnownManagedValue(IID.IInspectable, target).use {
            host.releaseInitialReference()
            assertSame(target, binding.get())
        }
        assertSame(target, cleanupTarget)
        assertNull(binding.strongValue)
        assertNull(binding.weakReference)
    }

    @Test
    fun tracker_owned_idle_delegate_materializes_a_weak_target_for_later_native_references() {
        // ComWrappers COM and tracker ownership remain independent. An idle tracker
        // must not force a permanent COM root or prevent a later native AddRef.
        val target = Any()
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList())),
            managedValue = target,
            weakManagedValue = true,
            deferManagedWeakReference = true,
        )
        val binding = assertNotNull(winRTProjectionInboundBinding(host.borrowCachedInterfacePointer(IID.IInspectable).value))
        host.createReferenceForKnownManagedValue(IID.IInspectable, target).use {
            host.releaseInitialReference()
            assertEquals(1, host.state.addTrackerReference())
        }
        try {
            assertNull(binding.strongValue)
            assertNotNull(binding.weakReference)
            assertNotNull(host.tryCreateReference(IID.IInspectable)).use {
                assertSame(target, binding.strongValue)
            }
            assertNull(binding.strongValue)
        } finally {
            assertEquals(0, host.state.releaseTrackerReference())
        }
    }

    @Test
    fun hot_binding_recognizes_only_its_interface_records_and_is_cleared_on_close() {
        val primaryInterfaceId = Guid("dbb1bb41-c88c-4011-8ed6-2e90560942c7")
        val secondaryInterfaceId = Guid("465c1f08-b859-4186-8e43-c649318dc742")
        val managedValue = Any()
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(primaryInterfaceId, methods = emptyList()),
                WinRTInspectableInterfaceDefinition(secondaryInterfaceId, methods = emptyList()),
            ),
            defaultInterfaceId = primaryInterfaceId,
            managedValue = managedValue,
        )
        lateinit var binding: ManagedComInboundBinding

        try {
            val primaryPointer = host.borrowCachedInterfacePointer(primaryInterfaceId)
            val secondaryPointer = host.borrowCachedInterfacePointer(secondaryInterfaceId)

            binding = checkNotNull(winRTProjectionInboundBinding(primaryPointer.value))
            assertSame(managedValue, winRTProjectionInboundManagedValue(primaryPointer.value))
            assertSame(binding, managedComInboundHotEntry.load())
            assertTrue(binding.containsInterfacePointer(primaryPointer.value))
            assertTrue(binding.containsInterfacePointer(secondaryPointer.value))
            assertFalse(binding.containsInterfacePointer(primaryPointer.value - managedComInterfaceObjectSizeBytes))
            assertFalse(binding.containsInterfacePointer(secondaryPointer.value + managedComInterfaceObjectSizeBytes))
            assertFalse(binding.containsInterfacePointer(primaryPointer.value + 1L))
            assertFalse(binding.containsInterfacePointer(0L))

            assertSame(binding, winRTProjectionInboundBinding(secondaryPointer.value))
            assertSame(binding, managedComInboundHotEntry.load())
        } finally {
            host.close()
        }

        assertTrue(managedComInboundHotEntry.load() !== binding)
    }

    @Test
    fun closing_an_older_binding_does_not_clear_another_hot_host() {
        val firstHost = WinRTInspectableComObject.inspectableBox("first")
        val secondHost = WinRTInspectableComObject.inspectableBox("second")
        val firstBinding = checkNotNull(
            winRTProjectionInboundBinding(firstHost.borrowCachedInterfacePointer(IID.IInspectable).value),
        )
        val secondBinding = checkNotNull(
            winRTProjectionInboundBinding(secondHost.borrowCachedInterfacePointer(IID.IInspectable).value),
        )

        try {
            assertTrue(firstBinding.publishHotEntry())
            assertTrue(secondBinding.publishHotEntry())
            firstHost.close()

            assertSame(secondBinding, managedComInboundHotEntry.load())
        } finally {
            firstHost.close()
            secondHost.close()
        }

        assertTrue(managedComInboundHotEntry.load() !== secondBinding)
    }

    @Test
    fun hot_binding_does_not_retain_a_weak_managed_value() {
        val fixture = createWeakHotBindingFixture()

        try {
            repeat(10) {
                PlatformFinalization.drain()
                if (fixture.value.get() == null) {
                    return@repeat
                }
                val pressure = List(128) { ByteArray(1024) }
                assertEquals(128, pressure.size)
            }
            assertNull(fixture.value.get())
        } finally {
            fixture.host.close()
        }
    }

    private fun createWeakHotBindingFixture(): WeakHotBindingFixture {
        val managedValue = Any()
        val value = PlatformManagedWeakReference(managedValue)
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(IID.IInspectable, methods = emptyList()),
            ),
            defaultInterfaceId = IID.IInspectable,
            managedValue = managedValue,
            weakManagedValue = true,
        )
        val pointer = host.borrowCachedInterfacePointer(IID.IInspectable)
        assertSame(managedValue, winRTProjectionInboundManagedValue(pointer.value))
        return WeakHotBindingFixture(host, value)
    }

    private data class WeakHotBindingFixture(
        val host: WinRTInspectableComObject,
        val value: PlatformManagedWeakReference<Any>,
    )
}
