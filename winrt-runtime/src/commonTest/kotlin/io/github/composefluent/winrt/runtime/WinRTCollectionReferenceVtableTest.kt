package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WinRTCollectionReferenceVtableTest {
    @Test
    fun get_many_releases_partial_results_and_bounds_the_returned_count() {
        WinRTInspectableComObject.inspectableBox(Any()).use { item ->
            val baseline = item.currentReferenceCount()
            withGetManyView({ start, capacity, items, count ->
                // The server can fail before writing its count or leave holes.
                PlatformAbi.writePointerAt(items, capacity - 1, item.acquireReference(IID.IInspectable))
                when (start) {
                    0 -> return@withGetManyView KnownHResults.E_FAIL.value
                    1 -> PlatformAbi.writeInt32(count, -1)
                    else -> PlatformAbi.writeInt32(count, capacity + 1)
                }
                KnownHResults.S_OK.value
            }) { view ->
                for (capacity in listOf(3, 1024)) {
                    val failure = assertFailsWith<WinRTRuntimeException> { view.getMany(0u, capacity) }
                    assertEquals(KnownHResults.E_FAIL, failure.hResult)
                    assertEquals(baseline, item.currentReferenceCount())
                    for (start in 1u..2u) {
                        assertFailsWith<IllegalStateException> { view.getMany(start, capacity) }
                        assertEquals(baseline, item.currentReferenceCount())
                    }
                }
            }
        }
    }

    @Test
    fun get_many_isolates_nested_calls_and_clears_reused_slots() {
        WinRTInspectableComObject.inspectableBox(Any()).use { item ->
            val baseline = item.currentReferenceCount()
            lateinit var owner: WinRTVectorViewReference
            var calls = 0
            withGetManyView({ start, capacity, items, count ->
                calls++
                if (capacity == 0) assertEquals(-1, start)
                PlatformAbi.writeInt32(count, capacity)
                if (start == 0) {
                    PlatformAbi.writePointerAt(items, 1, item.acquireReference(IID.IInspectable))
                    assertEquals(listOf(null, null), owner.getMany(1u, 2))
                }
                KnownHResults.S_OK.value
            }) { view ->
                owner = view
                val values = view.getMany(0u, 2)
                try {
                    assertEquals(null, values[0])
                    assertEquals(baseline + 1, item.currentReferenceCount())
                    assertEquals(listOf(null, null), view.getMany(1u, 2))
                    assertEquals(emptyList(), view.getMany(UInt.MAX_VALUE, 0))
                    assertEquals(4, calls)
                } finally {
                    values.forEach { it?.close() }
                }
                assertEquals(baseline, item.currentReferenceCount())
            }
        }
    }

    @Test
    fun get_many_preserves_the_call_error_when_the_receiver_closes_reentrantly() {
        val hr = KnownHResults.E_FAIL
        fun install(text: String) {
            val info = WinRTRestrictedErrorInfo(text, text, null, null)
            ExceptionHelpers.setErrorInfo(WinRTRuntimeException(text, hr, restrictedErrorInfo = info))
        }

        val previous = WinRTPlatformApi.borrowRestrictedErrorInfoRaw()
        try {
            lateinit var owner: WinRTVectorViewReference
            var releases = 0
            withGetManyView({ _, _, _, _ ->
                owner.close()
                install("GetMany")
                hr.value
            }, cleanup = {
                releases++
                install("Release")
            }) { view ->
                owner = view
                val failure = assertFailsWith<WinRTRuntimeException> { view.getMany(0u, 1) }
                assertEquals(hr, failure.hResult)
                assertEquals("GetMany", failure.restrictedErrorInfo?.description)
                assertEquals(1, releases)
            }
        } finally {
            WinRTPlatformApi.setRestrictedErrorInfoRaw(previous ?: RawAddress.Null)
            if (previous != null) WinRTPlatformApi.releaseRaw(previous)
        }
    }

    private fun withGetManyView(
        getMany: (Int, Int, RawAddress, RawAddress) -> Int,
        cleanup: ((Any?) -> Unit)? = null,
        block: (WinRTVectorViewReference) -> Unit,
    ) {
        val iid = Guid("65f3b56c-cebc-4f25-8bc2-c7dffcc411ea")
        val methods = List(3) { WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { error("wrong slot") } } +
            WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int32_Int32_Ptr_Ptr) { args ->
                getMany(args[0] as Int, args[1] as Int, args[2] as RawAddress, args[3] as RawAddress)
            }
        WinRTInspectableComObject(
            listOf(WinRTInspectableInterfaceDefinition(iid, methods)), defaultInterfaceId = iid,
            cleanupAction = cleanup,
        ).use { host ->
            WinRTVectorViewReference(host.detachReference(iid), iid).use(block)
        }
    }

    @Test
    fun vector_replace_all_invokes_size_and_items_vtable_shape() {
        ReplaceAllVectorComObject.create().use { host ->
            val first = fakeBorrowedReference(RawComPtr(0x1010))
            val second = fakeBorrowedReference(RawComPtr(0x2020))

            host.reference.replaceAll(listOf(first, second))

            assertEquals(listOf(PlatformAbi.pointerKey(first.pointer), PlatformAbi.pointerKey(second.pointer)), host.capturedItems)
        }
    }

    @Test
    fun replace_all_releases_the_original_items_when_the_callback_clears_the_input() {
        for (status in listOf(KnownHResults.S_OK, KnownHResults.E_FAIL)) {
            ReplaceAllVectorComObject.create().use { host ->
                WinRTInspectableComObject.inspectableBox(Any()).use { item ->
                    val baseline = item.currentReferenceCount()
                    val reference = item.createPrimaryReference()
                    val items = mutableListOf(reference, reference)
                    var during = 0
                    host.onReplace = {
                        items.clear()
                        reference.close()
                        during = item.currentReferenceCount()
                        status.value
                    }
                    if (status.isSuccess) {
                        host.reference.replaceAll(items)
                    } else {
                        val failure = assertFailsWith<WinRTRuntimeException> { host.reference.replaceAll(items) }
                        assertEquals(status, failure.hResult)
                    }
                    assertEquals(baseline + 1, during)
                    assertEquals(baseline, item.currentReferenceCount())
                }
            }
        }
    }

    private class ReplaceAllVectorComObject private constructor(
        private val scope: NativeScope,
        private val callback: NativeCallbackHandle,
        val reference: WinRTVectorReference,
    ) : AutoCloseable {
        var onReplace: (() -> Int)? = null
        var capturedItems: List<Long> = emptyList()
            private set

        override fun close() {
            callback.close()
            scope.close()
        }

        companion object {
            fun create(): ReplaceAllVectorComObject {
                val scope = PlatformAbi.confinedScope()
                lateinit var host: ReplaceAllVectorComObject
                val callback = ComAbiInteropBridge.createRawInt32Callback(
                    listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Int32, ComAbiValueKind.Pointer),
                ) { args ->
                    val size = args[1] as Int
                    val items = args[2] as RawAddress
                    host.capturedItems = List(size) { index ->
                        PlatformAbi.pointerKey(PlatformAbi.readPointerAt(items, index))
                    }
                    host.onReplace?.invoke() ?: KnownHResults.S_OK.value
                }
                val vtable = PlatformAbi.allocatePointerArray(scope, 18)
                PlatformAbi.writePointerAt(vtable, 17, callback.pointer)
                val objectMemory = PlatformAbi.allocatePointerSlot(scope)
                PlatformAbi.writePointer(objectMemory, vtable)
                val reference = WinRTVectorReference(
                    pointer = objectMemory,
                    interfaceId = IID.IUnknown,
                    preventReleaseOnDispose = true,
                )
                host = ReplaceAllVectorComObject(scope, callback, reference)
                return host
            }
        }
    }
}

private fun fakeBorrowedReference(pointer: RawComPtr): ComObjectReference =
    ComObjectReference(
        ComPtr.create(
            raw = pointer,
            interfaceId = IID.IUnknown,
            ownershipMode = ComOwnershipMode.Borrowed,
            trackContext = false,
        ),
    )
