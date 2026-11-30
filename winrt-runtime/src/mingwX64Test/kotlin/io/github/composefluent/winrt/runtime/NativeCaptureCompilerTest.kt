package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class NativeCaptureCompilerTest {
    @Test
    fun compiled_unobserved_capture_is_retired_when_the_receiver_returns_failure() {
        // Like C++/WinRT's local delegate owner, the generated cleanup must run
        // when HRESULT translation throws, without materializing the capture.
        val iid = Guid("3bbf644d-01bd-48de-a333-bf490bf937da")
        val pointers = mutableListOf<Long>()
        val payloads = mutableListOf<Long>()
        val values = mutableListOf<Int>()
        val invokeResults = mutableListOf<Int>()
        val method = WinRTInspectableMethodDefinition(
            ComMethodSignatures.HResult_Ptr,
            rawWordHandler = ComRawWordCallback { delegateWord, _, _, _, _, _, _ ->
                val vtable = PlatformAbi.readPointer(RawAddress(delegateWord))
                assertEquals(platformNativeCaptureReturnEntry(RawAddress.Null, 4), PlatformAbi.readPointerAt(vtable, 3))
                pointers += delegateWord
                payloads += winRTProjectionInboundNativeCapture(delegateWord)
                PlatformAbi.allocateBytesOwned(Int.SIZE_BYTES.toLong(), Int.SIZE_BYTES.toLong()).use { output ->
                    invokeResults += ComVtableInvoker.invokeArgs(RawAddress(delegateWord).asRawComPtr(), 3, output.pointer)
                    values += PlatformAbi.readInt32(output.pointer)
                }
                KnownHResults.E_FAIL.value
            },
        )
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method))),
            defaultInterfaceId = iid,
        ).use { receiver ->
            receiver.createReference(iid).use { reference ->
                val consumer = CaptureCompilerConsumer(reference)
                repeat(32) { index ->
                    val captured = 539 + index
                    kotlin.test.assertFails { consumer.consume(CaptureCompilerDelegate { captured }) }
                }
            }
        }
        assertEquals(32, pointers.size)
        assertEquals(List(32) { 539L + it }, payloads)
        assertEquals(List(32) { 539 + it }, values)
        assertEquals(List(32) { KnownHResults.S_OK.value }, invokeResults)
        // All returns must release their call owner so the same native slot is reusable.
        assertEquals(1, pointers.distinct().size)
    }

    @Test
    fun compiled_nontrivial_capture_bodies_keep_effects_conversions_and_errors() {
        // C++/WinRT invokes the complete callable. Only an exact primitive return
        // may skip the managed boundary, never a body that can execute or throw.
        val iid = Guid("33e09437-c7ed-4ffd-96aa-039ab9349d19")
        val results = mutableListOf<Int>()
        val values = mutableListOf<Int>()
        val leaf = platformNativeCaptureReturnEntry(RawAddress.Null, 4)
        val method = WinRTInspectableMethodDefinition(
            ComMethodSignatures.HResult_Ptr,
            rawWordHandler = ComRawWordCallback { delegateWord, _, _, _, _, _, _ ->
                val vtable = PlatformAbi.readPointer(RawAddress(delegateWord))
                kotlin.test.assertNotEquals(leaf, PlatformAbi.readPointerAt(vtable, 3))
                PlatformAbi.allocateBytesOwned(4, 4).use { output ->
                    PlatformAbi.writeInt32(output.pointer, -1)
                    results += ComVtableInvoker.invokeArgs(RawAddress(delegateWord).asRawComPtr(), 3, output.pointer)
                    values += PlatformAbi.readInt32(output.pointer)
                }
                KnownHResults.S_OK.value
            },
        )
        captureCompilerEffects = 0
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method))),
            defaultInterfaceId = iid,
        ).use { receiver ->
            receiver.createReference(iid).use { reference ->
                val consumer = CaptureCompilerConsumer(reference)
                val captured = 0x12345
                consumer.consume(CaptureCompilerDelegate { captureCompilerEffects++; captured })
                consumer.consume(CaptureCompilerDelegate { captured + 7 })
                consumer.consume(CaptureCompilerDelegate { captured.toShort().toInt() })
                consumer.consume(CaptureCompilerDelegate { check(captured < 0); captured })
                assertEquals(listOf(captured, captured + 7, captured.toShort().toInt(), 0), values)
            }
        }
        assertEquals(1, captureCompilerEffects)
        assertEquals(List(3) { KnownHResults.S_OK.value }, results.take(3))
        kotlin.test.assertTrue(results.last() < 0)
    }

    // C++/WinRT consumes the native delegate owner independently of the call.
    // Kotlin additionally materializes its exact SAM when native code returns it.
    @Test
    fun compiled_cold_materializer_preserves_identity_native_retention_and_remarshaling() {
        val iid = Guid("508b4a7d-f0cb-43d5-a3b1-2962546ca979")
        var observed: CaptureCompilerDelegate? = null
        var retained = RawAddress.Null
        val method = WinRTInspectableMethodDefinition(
            ComMethodSignatures.HResult_Ptr,
            rawWordHandler = ComRawWordCallback { delegateWord, _, _, _, _, _, _ ->
                val binding = checkNotNull(winRTProjectionInboundBinding(delegateWord))
                assertNull(binding.peek(), "A proven fresh primitive capture should not allocate its SAM before observation")
                val target = checkNotNull(binding.get()) as CaptureCompilerDelegate
                assertSame(target, binding.get())
                retained = MarshalDelegate.fromProjected(target)
                assertEquals(delegateWord, retained.value)
                observed = target
                KnownHResults.S_OK.value
            },
        )
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method))),
            defaultInterfaceId = iid,
        ).use { receiver ->
            receiver.createReference(iid).use { reference ->
                val consumer = CaptureCompilerConsumer(reference)
                val first = -539
                val second = 813
                consumer.consume(CaptureCompilerDelegate { first xor second })
                val target = checkNotNull(observed)
                assertEquals(first xor second, target())
                try {
                    MarshalDelegate.fromBorrowedAbi(retained, CaptureCompilerDelegate.DESCRIPTOR)!!.use {
                        assertEquals(first xor second, it.invoke(emptyList()))
                    }
                } finally {
                    MarshalDelegate.disposeAbi(retained, CaptureCompilerDelegate.DESCRIPTOR)
                }
                assertNull((target as WinRTManagedDelegateStorage).cachedDelegateCcw)
                val successor = MarshalDelegate.fromProjected(target)
                try {
                    MarshalDelegate.fromBorrowedAbi(successor, CaptureCompilerDelegate.DESCRIPTOR)!!.use {
                        assertEquals(first xor second, it.invoke(emptyList()))
                    }
                } finally {
                    MarshalDelegate.disposeAbi(successor, CaptureCompilerDelegate.DESCRIPTOR)
                }
                assertNull(target.cachedDelegateCcw)
            }
        }
    }
}

private var captureCompilerEffects = 0

private class CaptureCompilerConsumer(override val nativeObject: ComObjectReference) : IWinRTObject {
    @WinRTProjectionCallSite(sourceGenerated = true, directReceiverSlot = 6)
    fun consume(callback: CaptureCompilerDelegate) {
        val pointer = MarshalDelegate.fromProjected(callback)
        try {
            HResult(ComVtableInvoker.invokeArgs(nativeObject.pointer, 6, pointer)).requireSuccess()
        } finally {
            MarshalDelegate.disposeAbi(pointer, CaptureCompilerDelegate.DESCRIPTOR)
        }
    }
}

@WinRTDelegateType(
    adapterFunction = "io.github.composefluent.winrt.runtime.adaptCaptureCompilerDelegate",
    inlineAdapterFunction = "io.github.composefluent.winrt.runtime.inlineCaptureCompilerDelegate",
    descriptorProperty = "DESCRIPTOR",
)
@WindowsRuntimeType(guidSignature = "delegate({cc301595-a11e-43f9-8805-c3e8617ca9ad})")
private fun interface CaptureCompilerDelegate : WinRTProjectedDelegate {
    operator fun invoke(): Int
    override fun createWinRTDelegateHandle(): WinRTDelegateHandle = FACTORY.create(this)
    companion object {
        val DESCRIPTOR = WinRTDelegateDescriptor(
            Guid("cc301595-a11e-43f9-8805-c3e8617ca9ad"), emptyList(), WinRTDelegateValueKind.INT32,
        )
        val FACTORY = WinRTDelegateFactory(DESCRIPTOR)
    }
}

private fun adaptCaptureCompilerDelegate(callback: CaptureCompilerDelegate): CaptureCompilerDelegate =
    inlineCaptureCompilerDelegate { callback() }

private inline fun inlineCaptureCompilerDelegate(crossinline callback: () -> Int): CaptureCompilerDelegate =
    object : WinRTManagedDelegateStorage(), CaptureCompilerDelegate, (List<Any?>) -> Any? {
        override val delegateCcwFactory get() = CaptureCompilerDelegate.FACTORY
        override fun invoke(): Int = callback()
        override fun invoke(arguments: List<Any?>): Any? = invoke()
    }
