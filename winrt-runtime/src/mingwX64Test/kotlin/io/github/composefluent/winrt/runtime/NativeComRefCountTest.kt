@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.native.runtime.NativeRuntimeApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.*
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NativeComRefCountTest {
    @Test
    fun borrowed_base_survives_reentrant_source_close_and_gc() = memScoped<Unit> {
        // The Fast ABI slot borrows a different interface on the same object.
        // Closing the source in the callback must leave its call lease alive
        // until the returned interface has acquired an independent reference.
        val table = allocArray<COpaquePointerVar>(8)
        table[1] = staticCFunction(::baseAddRef)
        table[2] = staticCFunction(::baseRelease)
        table[6] = staticCFunction(::nullBase)
        table[7] = staticCFunction(::reentrantBase)
        val source = allocArray<COpaquePointerVar>(2)
        val base = allocArray<COpaquePointerVar>(2)
        source[0] = table
        base[0] = table
        val owner = IUnknownReference(
            ComPtr.create(
                RawAddress(source.rawValue.toLong()).asRawComPtr(),
                IID.IUnknown,
                knownFreeThreaded = true,
            ),
        )
        val state = BaseCall(owner, base)
        val root = StableRef.create(state)
        source[1] = root.asCPointer()
        base[1] = root.asCPointer()
        try {
            table[5] = null
            assertFailsWith<IllegalStateException> { owner.getDefaultInterfaceObjectReference(5) }
            assertFailsWith<WinRTUnsupportedOperationException> { owner.getDefaultInterfaceObjectReference(6) }
            owner.getDefaultInterfaceObjectReference(7).use { reference ->
                assertEquals(base.rawValue.toLong(), reference.pointer.asRawAddress().value)
                assertEquals(listOf("enter", "closed", "add source", "release source"), state.events)
                runReferenceContentionWorkers(1) {
                    GC.collect()
                    val retained = reference.comPtr.acquireOwnedPointer().asRawAddress()
                    try {
                        reference.close()
                        assertEquals(base.rawValue.toLong(), retained.value)
                    } finally {
                        WinRTPlatformApi.releaseRaw(retained)
                    }
                }
            }
            assertEquals(listOf("add base", "release base", "release base"), state.events.drop(4))
            assertEquals(0, state.count)
        } finally {
            owner.close()
            root.dispose()
        }
    }

    @Test
    fun ref_count_boundary_preserves_null_shape_errors() = memScoped<Unit> {
        // CsWinRT ObjectReference.Release uses Marshal.Release; Native keeps the
        // existing Kotlin diagnostics at this corresponding platform boundary.
        assertFailsWith<IllegalStateException> { WinRTPlatformApi.releaseRaw(RawAddress.Null) }
        val instance = alloc<COpaquePointerVar>()
        val address = RawAddress(instance.ptr.rawValue.toLong())
        instance.value = null
        assertFailsWith<IllegalStateException> { WinRTPlatformApi.releaseRaw(address) }
        val vtable = allocArray<COpaquePointerVar>(3)
        vtable[1] = null
        vtable[2] = null
        instance.value = vtable
        assertFailsWith<IllegalStateException> { WinRTPlatformApi.addRefRaw(address) }
        assertFailsWith<IllegalStateException> { WinRTPlatformApi.releaseRaw(address) }
    }

    @Test
    fun ref_count_boundary_allows_gc_callbacks_and_full_ulong_results() = memScoped {
        val vtable = allocArray<COpaquePointerVar>(3)
        vtable[1] = staticCFunction(::fullRefCount)
        vtable[2] = staticCFunction(::zeroRefCount)
        val instance = alloc<COpaquePointerVar>()
        instance.value = vtable
        val address = RawAddress(instance.ptr.rawValue.toLong())
        assertEquals(UInt.MAX_VALUE, WinRTPlatformApi.addRefRaw(address))
        assertEquals(0u, WinRTPlatformApi.releaseRaw(address))
    }
}

private fun fullRefCount(instance: COpaquePointer?): UInt {
    check(instance != null)
    GC.collect()
    return UInt.MAX_VALUE
}

private fun zeroRefCount(instance: COpaquePointer?): UInt {
    check(instance != null)
    GC.collect()
    return 0u
}

private class BaseCall(val owner: IUnknownReference, val base: COpaquePointer) {
    val events = mutableListOf<String>()
    var count = 1
}

private fun baseState(self: COpaquePointer?): BaseCall =
    self!!.reinterpret<COpaquePointerVar>()[1]!!.asStableRef<BaseCall>().get()

private fun baseAddRef(self: COpaquePointer?): UInt {
    val s = baseState(self)
    s.events.add(if (self == s.base) "add base" else "add source")
    return (++s.count).toUInt()
}

private fun baseRelease(self: COpaquePointer?): UInt {
    val s = baseState(self)
    s.events.add(if (self == s.base) "release base" else "release source")
    return (--s.count).toUInt()
}

private fun nullBase(@Suppress("UNUSED_PARAMETER") self: COpaquePointer?): COpaquePointer? = null

private fun reentrantBase(self: COpaquePointer?): COpaquePointer {
    val s = baseState(self)
    s.events.add("enter")
    s.owner.close()
    GC.collect()
    s.events.add("closed")
    return s.base
}
