package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals

class NativeCaptureReturnCompilerTest {
    // C++/WinRT's concrete delegate copies the declared scalar through its ABI
    // result. Compile actual SAM calls for all four widths and bit conversions.
    @Test
    fun compiled_byte_return_uses_the_proven_native_entry() {
        val captured: Byte = (-127).toByte()
        verifyReturn(1, 0x81L) { consumer ->
            consumer.consumeByte(NativeReturnByte { captured })
        }
    }

    @Test
    fun compiled_char_return_uses_the_proven_native_entry() {
        val captured: Char = '\ud83d'
        verifyReturn(2, 0xd83dL) { consumer ->
            consumer.consumeChar(NativeReturnChar { captured })
        }
    }

    @Test
    fun compiled_float_return_uses_the_proven_native_entry() {
        val captured: Float = Float.fromBits(0xffc12345u.toInt())
        verifyReturn(4, 0xffc12345L) { consumer ->
            consumer.consumeFloat(NativeReturnFloat { captured })
        }
    }

    @Test
    fun compiled_double_return_uses_the_proven_native_entry() {
        val captured: Double = Double.fromBits(0xfff8000012345678uL.toLong())
        verifyReturn(8, 0xfff8000012345678uL.toLong()) { consumer ->
            consumer.consumeDouble(NativeReturnDouble { captured })
        }
    }

    @Test
    fun compiled_uint_return_uses_the_proven_native_entry() {
        val captured: UInt = 0xfedcba98u
        verifyReturn(4, 0xfedcba98L) { consumer ->
            consumer.consumeUInt(NativeReturnUInt { captured })
        }
    }

    private fun verifyReturn(width: Int, bits: Long, invoke: (NativeReturnConsumer) -> Unit) {
        val iid = Guid("ac32fc45-ce0e-431c-966d-936b56d1ca65")
        var calls = 0
        val method = WinRTInspectableMethodDefinition(
            ComMethodSignatures.HResult_Ptr,
            rawWordHandler = ComRawWordCallback { word, _, _, _, _, _, _ ->
                val vtable = PlatformAbi.readPointer(RawAddress(word))
                assertEquals(platformNativeCaptureReturnEntry(RawAddress.Null, width),
                    PlatformAbi.readPointerAt(vtable, 3))
                PlatformAbi.allocateBytesOwned(24, 8).use { output ->
                    repeat(24) { PlatformAbi.writeInt8(RawAddress(output.pointer.value + it), 0x5a) }
                    assertEquals(KnownHResults.S_OK.value,
                        ComVtableInvoker.invokeArgs(RawAddress(word).asRawComPtr(), 3, RawAddress(output.pointer.value + 8)))
                    repeat(24) { index ->
                        val expected = if (index in 8 until 8 + width)
                            (bits ushr (8 * (index - 8))).toByte() else 0x5a.toByte()
                        assertEquals(expected, PlatformAbi.readInt8(RawAddress(output.pointer.value + index)))
                    }
                }
                calls++
                KnownHResults.S_OK.value
            },
        )
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method))),
            defaultInterfaceId = iid,
        ).use { receiver ->
            receiver.createReference(iid).use { reference -> invoke(NativeReturnConsumer(reference)) }
        }
        assertEquals(1, calls)
    }
}

private class NativeReturnConsumer(override val nativeObject: ComObjectReference) : IWinRTObject {
    @WinRTProjectionCallSite(sourceGenerated = true, directReceiverSlot = 6)
    fun consumeByte(callback: NativeReturnByte) {
        val pointer = MarshalDelegate.fromProjected(callback)
        try {
            HResult(ComVtableInvoker.invokeArgs(nativeObject.pointer, 6, pointer)).requireSuccess()
        } finally {
            MarshalDelegate.disposeAbi(pointer, NativeReturnByte.DESCRIPTOR)
        }
    }

    @WinRTProjectionCallSite(sourceGenerated = true, directReceiverSlot = 6)
    fun consumeChar(callback: NativeReturnChar) {
        val pointer = MarshalDelegate.fromProjected(callback)
        try {
            HResult(ComVtableInvoker.invokeArgs(nativeObject.pointer, 6, pointer)).requireSuccess()
        } finally {
            MarshalDelegate.disposeAbi(pointer, NativeReturnChar.DESCRIPTOR)
        }
    }

    @WinRTProjectionCallSite(sourceGenerated = true, directReceiverSlot = 6)
    fun consumeFloat(callback: NativeReturnFloat) {
        val pointer = MarshalDelegate.fromProjected(callback)
        try {
            HResult(ComVtableInvoker.invokeArgs(nativeObject.pointer, 6, pointer)).requireSuccess()
        } finally {
            MarshalDelegate.disposeAbi(pointer, NativeReturnFloat.DESCRIPTOR)
        }
    }

    @WinRTProjectionCallSite(sourceGenerated = true, directReceiverSlot = 6)
    fun consumeDouble(callback: NativeReturnDouble) {
        val pointer = MarshalDelegate.fromProjected(callback)
        try {
            HResult(ComVtableInvoker.invokeArgs(nativeObject.pointer, 6, pointer)).requireSuccess()
        } finally {
            MarshalDelegate.disposeAbi(pointer, NativeReturnDouble.DESCRIPTOR)
        }
    }

    @WinRTProjectionCallSite(sourceGenerated = true, directReceiverSlot = 6)
    fun consumeUInt(callback: NativeReturnUInt) {
        val pointer = MarshalDelegate.fromProjected(callback)
        try {
            HResult(ComVtableInvoker.invokeArgs(nativeObject.pointer, 6, pointer)).requireSuccess()
        } finally {
            MarshalDelegate.disposeAbi(pointer, NativeReturnUInt.DESCRIPTOR)
        }
    }
}

@WinRTDelegateType(
    adapterFunction = "io.github.composefluent.winrt.runtime.adaptNativeReturnByte",
    inlineAdapterFunction = "io.github.composefluent.winrt.runtime.inlineNativeReturnByte",
    descriptorProperty = "DESCRIPTOR",
)
@WindowsRuntimeType(guidSignature = "delegate({31a115d3-20fd-437b-ab47-4db40b2f9f01})")
private fun interface NativeReturnByte : WinRTProjectedDelegate {
    operator fun invoke(): Byte
    override fun createWinRTDelegateHandle(): WinRTDelegateHandle = FACTORY.create(this)
    companion object {
        val DESCRIPTOR = WinRTDelegateDescriptor(Guid("31a115d3-20fd-437b-ab47-4db40b2f9f01"), emptyList(), WinRTDelegateValueKind.INT8)
        val FACTORY = WinRTDelegateFactory(DESCRIPTOR)
    }
}
private fun adaptNativeReturnByte(callback: NativeReturnByte): NativeReturnByte = inlineNativeReturnByte { callback() }
private inline fun inlineNativeReturnByte(crossinline callback: () -> Byte): NativeReturnByte =
    object : WinRTManagedDelegateStorage(), NativeReturnByte, (List<Any?>) -> Any? {
        override val delegateCcwFactory get() = NativeReturnByte.FACTORY
        override fun invoke(): Byte = callback()
        override fun invoke(arguments: List<Any?>): Any? = invoke()
    }

@WinRTDelegateType(
    adapterFunction = "io.github.composefluent.winrt.runtime.adaptNativeReturnChar",
    inlineAdapterFunction = "io.github.composefluent.winrt.runtime.inlineNativeReturnChar",
    descriptorProperty = "DESCRIPTOR",
)
@WindowsRuntimeType(guidSignature = "delegate({31a115d3-20fd-437b-ab47-4db40b2f9f02})")
private fun interface NativeReturnChar : WinRTProjectedDelegate {
    operator fun invoke(): Char
    override fun createWinRTDelegateHandle(): WinRTDelegateHandle = FACTORY.create(this)
    companion object {
        val DESCRIPTOR = WinRTDelegateDescriptor(Guid("31a115d3-20fd-437b-ab47-4db40b2f9f02"), emptyList(), WinRTDelegateValueKind.CHAR16)
        val FACTORY = WinRTDelegateFactory(DESCRIPTOR)
    }
}
private fun adaptNativeReturnChar(callback: NativeReturnChar): NativeReturnChar = inlineNativeReturnChar { callback() }
private inline fun inlineNativeReturnChar(crossinline callback: () -> Char): NativeReturnChar =
    object : WinRTManagedDelegateStorage(), NativeReturnChar, (List<Any?>) -> Any? {
        override val delegateCcwFactory get() = NativeReturnChar.FACTORY
        override fun invoke(): Char = callback()
        override fun invoke(arguments: List<Any?>): Any? = invoke()
    }

@WinRTDelegateType(
    adapterFunction = "io.github.composefluent.winrt.runtime.adaptNativeReturnFloat",
    inlineAdapterFunction = "io.github.composefluent.winrt.runtime.inlineNativeReturnFloat",
    descriptorProperty = "DESCRIPTOR",
)
@WindowsRuntimeType(guidSignature = "delegate({31a115d3-20fd-437b-ab47-4db40b2f9f03})")
private fun interface NativeReturnFloat : WinRTProjectedDelegate {
    operator fun invoke(): Float
    override fun createWinRTDelegateHandle(): WinRTDelegateHandle = FACTORY.create(this)
    companion object {
        val DESCRIPTOR = WinRTDelegateDescriptor(Guid("31a115d3-20fd-437b-ab47-4db40b2f9f03"), emptyList(), WinRTDelegateValueKind.FLOAT)
        val FACTORY = WinRTDelegateFactory(DESCRIPTOR)
    }
}
private fun adaptNativeReturnFloat(callback: NativeReturnFloat): NativeReturnFloat = inlineNativeReturnFloat { callback() }
private inline fun inlineNativeReturnFloat(crossinline callback: () -> Float): NativeReturnFloat =
    object : WinRTManagedDelegateStorage(), NativeReturnFloat, (List<Any?>) -> Any? {
        override val delegateCcwFactory get() = NativeReturnFloat.FACTORY
        override fun invoke(): Float = callback()
        override fun invoke(arguments: List<Any?>): Any? = invoke()
    }

@WinRTDelegateType(
    adapterFunction = "io.github.composefluent.winrt.runtime.adaptNativeReturnDouble",
    inlineAdapterFunction = "io.github.composefluent.winrt.runtime.inlineNativeReturnDouble",
    descriptorProperty = "DESCRIPTOR",
)
@WindowsRuntimeType(guidSignature = "delegate({31a115d3-20fd-437b-ab47-4db40b2f9f04})")
private fun interface NativeReturnDouble : WinRTProjectedDelegate {
    operator fun invoke(): Double
    override fun createWinRTDelegateHandle(): WinRTDelegateHandle = FACTORY.create(this)
    companion object {
        val DESCRIPTOR = WinRTDelegateDescriptor(Guid("31a115d3-20fd-437b-ab47-4db40b2f9f04"), emptyList(), WinRTDelegateValueKind.DOUBLE)
        val FACTORY = WinRTDelegateFactory(DESCRIPTOR)
    }
}
private fun adaptNativeReturnDouble(callback: NativeReturnDouble): NativeReturnDouble = inlineNativeReturnDouble { callback() }
private inline fun inlineNativeReturnDouble(crossinline callback: () -> Double): NativeReturnDouble =
    object : WinRTManagedDelegateStorage(), NativeReturnDouble, (List<Any?>) -> Any? {
        override val delegateCcwFactory get() = NativeReturnDouble.FACTORY
        override fun invoke(): Double = callback()
        override fun invoke(arguments: List<Any?>): Any? = invoke()
    }

@WinRTDelegateType(
    adapterFunction = "io.github.composefluent.winrt.runtime.adaptNativeReturnUInt",
    inlineAdapterFunction = "io.github.composefluent.winrt.runtime.inlineNativeReturnUInt",
    descriptorProperty = "DESCRIPTOR",
)
@WindowsRuntimeType(guidSignature = "delegate({31a115d3-20fd-437b-ab47-4db40b2f9f05})")
private fun interface NativeReturnUInt : WinRTProjectedDelegate {
    operator fun invoke(): UInt
    override fun createWinRTDelegateHandle(): WinRTDelegateHandle = FACTORY.create(this)
    companion object {
        val DESCRIPTOR = WinRTDelegateDescriptor(Guid("31a115d3-20fd-437b-ab47-4db40b2f9f05"), emptyList(), WinRTDelegateValueKind.UINT32)
        val FACTORY = WinRTDelegateFactory(DESCRIPTOR)
    }
}
private fun adaptNativeReturnUInt(callback: NativeReturnUInt): NativeReturnUInt = inlineNativeReturnUInt { callback() }
private inline fun inlineNativeReturnUInt(crossinline callback: () -> UInt): NativeReturnUInt =
    object : WinRTManagedDelegateStorage(), NativeReturnUInt, (List<Any?>) -> Any? {
        override val delegateCcwFactory get() = NativeReturnUInt.FACTORY
        override fun invoke(): UInt = callback()
        override fun invoke(arguments: List<Any?>): Any? = invoke()
    }
