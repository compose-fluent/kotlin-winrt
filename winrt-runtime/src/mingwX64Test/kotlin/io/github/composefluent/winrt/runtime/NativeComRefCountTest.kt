@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.native.runtime.NativeRuntimeApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.*
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NativeComRefCountTest {
    @Test
    fun borrowed_base_survives_reentrant_source_close_and_gc() = withBaseCall { state ->
        val owner = state.owner
        val base = state.base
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
    }

    @Test
    fun fresh_base_getter_keeps_the_source_leased_without_retaining_the_base() = withBaseCall { state ->
        val held = FastAbiDerived(state.owner)
        assertEquals(17, held.scalar)
        assertFailsWith<WinRTUnsupportedOperationException> { tryReadFreshFastAbiInt32(held, 6, 8) }
        assertEquals(Int.MIN_VALUE, FastAbiDerived(state.owner).scalar)
        assertEquals(listOf("enter", "closed", "read base", "release source"), state.events)
        assertEquals(0, state.count)
    }

    @Test
    fun fresh_base_activation_retires_identity_even_on_getter_failure() = withBaseCall { state ->
        val pointer = state.owner.pointer.asRawAddress()
        FastAbiDerived.ActivationFactory.source = state.owner
        state.hr = KnownHResults.E_FAIL
        try {
            val failure = assertFailsWith<WinRTRuntimeException> { FastAbiDerived().scalar }
            assertEquals(state.hr, failure.hResult)
            // A full findObject miss would query IUnknown after the source's last Release.
            kotlin.test.assertNull(ComWrappersSupport.pendingTemporaryDelegate(pointer.value))
            assertEquals(listOf("add source", "release source", "enter", "closed", "read base", "release source"), state.events)
            assertEquals(0, state.count)
        } finally {
            FastAbiDerived.ActivationFactory.source = null
        }
    }

    @Test
    fun embedded_base_retains_the_source_across_reentrant_close() = withBaseCall(embedded = true) { state ->
        state.owner.getDefaultInterfaceObjectReference(7).use { base ->
            assertEquals(true, state.owner.hasEmbeddedOwner)
            assertEquals(true, base.hasEmbeddedOwner)
            assertEquals(state.base.rawValue.toLong(), base.pointer.asRawAddress().value)
            assertEquals(listOf("enter", "closed", "add source", "release source"), state.events)
        }
        assertEquals(0, state.count)
    }

    private fun withBaseCall(embedded: Boolean = false, block: (BaseCall) -> Unit) = memScoped<Unit> {
        val table = allocArray<COpaquePointerVar>(9)
        table[0] = staticCFunction(::baseIdentity)
        table[1] = staticCFunction(::baseAddRef)
        table[2] = staticCFunction(::baseRelease)
        table[6] = staticCFunction(::nullBase)
        table[7] = staticCFunction(::reentrantBase)
        table[8] = staticCFunction(::baseScalar)
        val source = allocArray<COpaquePointerVar>(2)
        val base = allocArray<COpaquePointerVar>(2)
        source[0] = table
        base[0] = table
        val owner = if (embedded) IUnknownReference(IID.IUnknown, RawAddress(source.rawValue.toLong()).asRawComPtr())
        else IUnknownReference(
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
            block(state)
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

private abstract class FastAbiBase : IWinRTObject {
    @get:WinRTFastAbiInt32Getter(1, 8)
    open val scalar: Int get() = 17
}

@WinRTFastAbiBaseSlots(6, 2)
private class FastAbiDerived(override val nativeObject: IUnknownReference) : FastAbiBase() {
    constructor() : this(checkNotNull(ActivationFactory.source))

    object ActivationFactory {
        var source: IUnknownReference? = null

        @PublishedApi
        internal fun __winrtActivateUnpublished() = FastAbiDerived(checkNotNull(source))
    }
}

private fun baseIdentity(self: COpaquePointer?, iid: COpaquePointer?, result: CPointer<COpaquePointerVar>?): Int {
    if (result == null) return KnownHResults.E_POINTER.value
    result.pointed.value = null
    if (self == null || iid == null) return KnownHResults.E_POINTER.value
    if (PlatformAbi.readGuid(RawAddress(iid.rawValue.toLong())) != IID.IUnknown) return KnownHResults.E_NOINTERFACE.value
    baseAddRef(self)
    result.pointed.value = self
    return KnownHResults.S_OK.value
}

private fun baseScalar(self: COpaquePointer?, out: CPointer<IntVar>?): Int {
    val state = baseState(self)
    state.events.add(if (self == state.base && state.count == 1) "read base" else "invalid lease")
    out!!.pointed.value = Int.MIN_VALUE
    return state.hr.value
}

private class BaseCall(val owner: IUnknownReference, val base: COpaquePointer) {
    val events = mutableListOf<String>()
    var count = 1
    var hr = KnownHResults.S_OK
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
