package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WinRTCollectionReferenceVtableTest {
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
