@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
)
@file:Suppress("DEPRECATION")

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.COpaque
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.value
import platform.windows.MEMORY_BASIC_INFORMATION
import platform.windows.MEM_IMAGE
import platform.windows.VirtualQuery
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NativeManagedComInboundHandleTest {
    @Test
    fun linked_pointer_methods_preserve_the_slot_arguments_and_managed_target() = memScoped {
        // C++/WinRT produce<IPropertyValue> has scalar and array getters with one and two out pointers.
        val one = ComMethodSignature.of(ComAbiValueKind.Pointer)
        val two = ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer)
        val scalar = WinRTInspectableMethodDefinition(one) { args: List<Any?> -> (args.single() as RawAddress).value.toInt() }
        val array = WinRTInspectableMethodDefinition(two, ManagedComRawWordCallback { target, a, b, _, _, _, _ ->
            require(a != 0L)
            (target as Int) + (a - b).toInt()
        })
        val iid = Guid("8401AB77-A94D-41AA-890D-F7B813AD34DE")
        val definition = WinRTInspectableInterfaceDefinition(iid, List(38) { scalar } + array + scalar)
        WinRTInspectableComObject(listOf(definition), defaultInterfaceId = iid, managedValue = 20).use { host ->
            val receiver = host.borrowCachedInterfacePointer(iid)
            val vtable = PlatformAbi.readPointerAt(receiver, 0)
            val start = IInspectableVftblSlots.FirstCustom
            val info = alloc<MEMORY_BASIC_INFORMATION>()
            for (index in listOf(0, 38)) {
                val entry = PlatformAbi.readPointerAt(vtable, start + index)
                assertTrue(VirtualQuery(entry.value.toCPointer<COpaque>(), info.ptr, sizeOf<MEMORY_BASIC_INFORMATION>().toULong()) != 0uL)
                assertEquals(MEM_IMAGE.toUInt(), info.Type)
            }
            val self = receiver.asRawComPtr()
            assertEquals(7, ComVtableInvoker.invokeArgs(self, start, RawAddress(7)))
            assertEquals(23, ComVtableInvoker.invokeArgs(self, start + 38, RawAddress(8), RawAddress(5)))
            assertEquals(platformHResultFromThrowable(IllegalArgumentException()).value,
                ComVtableInvoker.invokeArgs(self, start + 38, RawAddress.Null, RawAddress(5)))
            assertEquals(9, ComVtableInvoker.invokeArgs(self, start + 39, RawAddress(9)))
        }
    }

    @Test
    fun linked_iunknown_entries_identify_only_the_complete_full_host_prefix() = memScoped {
        // C++/WinRT produce_base publishes image-backed IUnknown methods. Only an
        // exact match permits the inbound dispatcher to read Kotlin's private slots.
        val callbacks = Win64ManagedComIUnknownCallbacks
        val entries = listOf(callbacks.queryInterface, callbacks.addRef, callbacks.release)
        val vtable = allocArray<LongVar>(entries.size)
        val record = alloc<LongVar>()
        record.value = vtable.rawValue.toLong()
        val address = record.ptr.rawValue.toLong()
        val info = alloc<MEMORY_BASIC_INFORMATION>()
        for ((slot, entry) in entries.withIndex()) {
            assertTrue(VirtualQuery(entry.value.toCPointer<COpaque>(), info.ptr, sizeOf<MEMORY_BASIC_INFORMATION>().toULong()) != 0uL)
            assertEquals(MEM_IMAGE.toUInt(), info.Type)
            vtable[slot] = entry.value
        }
        assertEquals(3, nativeOwnerKind(address))
        for (slot in entries.indices) {
            vtable[slot] = 0L
            assertEquals(0, nativeOwnerKind(address))
            vtable[slot] = entries[slot].value
        }
    }

    // CsWinRT ComInterfaceDispatch.GetInstance must recover the live target, and
    // the last COM reference must release that target regardless of the thread.
    @Test
    fun idle_handle_does_not_retain_the_released_binding_host_or_target() {
        val abandoned = closeHost()
        repeat(8) { GC.collect() }
        abandoned.forEach { assertNull(it.get()) }
    }

    @Test
    fun thread_exit_disposes_the_actual_thread_local_idle_root() {
        val creator = Worker.start()
        val abandoned = try {
            creator.execute(TransferMode.SAFE, { Unit }) {
                val host = host(Any())
                val handle = binding(host).platformHandle.value.toCPointer<COpaque>()!!
                    .asStableRef<NativeManagedComHostMemory>().get()
                assertSame(host.hostOwnedMemory, handle)
                val abandoned = WeakReference(handle)
                host.close()
                abandoned
            }.result
        } finally {
            creator.requestTermination().result
        }
        repeat(8) { GC.collect() }
        assertNull(abandoned.get())
    }

    @Test
    fun a_failed_cross_apartment_forwarder_leaves_the_dispatch_block_available() {
        // This test's private interface has no registered COM proxy. Its local
        // pointer is valid, but IAgileReference.Resolve cannot marshal it to the STA.
        val privateId = Guid("ecf8c8cc-574d-4e93-941f-d48bf609283a")
        RuntimeScope.initializeMultithreaded().use {
            WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(privateId, emptyList())),
                managedValue = Unit,
            ).use { source ->
                source.createReference(privateId).use { forward ->
                    val worker = Worker.start()
                    try {
                        worker.execute(TransferMode.SAFE, { forward }) { reference ->
                            RuntimeScope.initializeSingleThreaded().use {
                                val expected = assertFailsWith<WinRTRuntimeException> { reference.pointer }
                                val previous = host(Unit).use { it.hostOwnedMemory }
                                val failure = assertFailsWith<WinRTRuntimeException> {
                                    WinRTInspectableComObject(
                                        interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList())),
                                        managedValue = Unit,
                                        initialQueryInterfaceForwardTarget = reference,
                                    ).close()
                                }
                                assertEquals(WinRTExceptionTranslator.hResultFromException(expected), WinRTExceptionTranslator.hResultFromException(failure))
                                host(Unit).use { assertSame(previous, it.hostOwnedMemory) }
                            }
                        }.result
                    } finally {
                        worker.requestTermination().result
                    }
                }
            }
        }
    }

    @Test
    fun live_ccw_outlasts_its_creating_thread_and_can_be_released_elsewhere() {
        val creator = Worker.start()
        val host = try {
            creator.execute(TransferMode.SAFE, { Unit }) { host("surviving target") }.result
        } finally {
            creator.requestTermination().result
        }
        try {
            repeat(3) { GC.collect() }
            val binding = assertNotNull(platformWinRTProjectionInboundBinding(
                host.borrowCachedInterfacePointer(IID.IInspectable).value,
            ))
            kotlin.test.assertEquals("surviving target", binding.get())
        } finally {
            host.close()
        }
    }

    @Test
    fun simultaneous_hosts_dispatch_to_their_own_targets_during_thread_local_reuse() {
        val workers = List(4) { Worker.start() }
        try {
            val jobs = workers.map { worker ->
                worker.execute(TransferMode.SAFE, { Unit }) {
                    repeat(256) { iteration ->
                        val first = Any()
                        val second = Any()
                        host(first).use { firstHost ->
                            host(second).use { secondHost ->
                                assertSame(first, binding(firstHost).get())
                                assertSame(second, binding(secondHost).get())
                                if (iteration % 128 == 0) GC.collect()
                            }
                            assertSame(first, binding(firstHost).get())
                        }
                    }
                }
            }
            jobs.forEach { it.result }
        } finally {
            workers.forEach { it.requestTermination().result }
        }
    }

    private fun closeHost(): List<WeakReference<Any>> {
        val target = Any()
        val host = host(target)
        val binding = binding(host)
        val abandoned = listOf(WeakReference<Any>(target), WeakReference<Any>(host), WeakReference<Any>(binding))
        host.close()
        return abandoned
    }

}

private fun binding(host: WinRTInspectableComObject): ManagedComInboundBinding =
    assertNotNull(platformWinRTProjectionInboundBinding(
        host.borrowCachedInterfacePointer(IID.IInspectable).value,
    ))

private fun host(target: Any): WinRTInspectableComObject = WinRTInspectableComObject(
    interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList())),
    managedValue = target,
)
