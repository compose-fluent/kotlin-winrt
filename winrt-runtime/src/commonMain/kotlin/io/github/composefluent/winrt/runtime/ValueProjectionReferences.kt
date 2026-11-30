package io.github.composefluent.winrt.runtime

internal const val TYPE_E_TYPEMISMATCH: Int = 0x80028CA0.toInt()

// CsWinRT IPropertyValueVftbl: the ABI method order differs from the PropertyType
// codes for GUIDs, dates and geometry. Types without a getter have no ABI slot.
internal enum class PropertyType(val code: Int, val getterSlot: Int = -1) {
    Empty(0x0),
    UInt8(0x1, 8),
    Int16(0x2, 9),
    UInt16(0x3, 10),
    Int32(0x4, 11),
    UInt32(0x5, 12),
    Int64(0x6, 13),
    UInt64(0x7, 14),
    Single(0x8, 15),
    Double(0x9, 16),
    Char16(0xA, 17),
    Boolean(0xB, 18),
    String(0xC, 19),
    Inspectable(0xD),
    DateTime(0xE, 21),
    TimeSpan(0xF, 22),
    Guid(0x10, 20),
    Point(0x11, 23),
    Size(0x12, 24),
    Rect(0x13, 25),
    OtherType(0x14),
    UInt8Array(0x401, 26),
    Int16Array(0x402, 27),
    UInt16Array(0x403, 28),
    Int32Array(0x404, 29),
    UInt32Array(0x405, 30),
    Int64Array(0x406, 31),
    UInt64Array(0x407, 32),
    SingleArray(0x408, 33),
    DoubleArray(0x409, 34),
    Char16Array(0x40A, 35),
    BooleanArray(0x40B, 36),
    StringArray(0x40C, 37),
    InspectableArray(0x40D, 38),
    DateTimeArray(0x40E, 40),
    TimeSpanArray(0x40F, 41),
    GuidArray(0x410, 39),
    PointArray(0x411, 42),
    SizeArray(0x412, 43),
    RectArray(0x413, 44),
    OtherTypeArray(0x414),
    ;

    companion object {
        val scalarGetters = entries.filter { it.getterSlot >= 0 && it.code < UInt8Array.code }.sortedBy(PropertyType::getterSlot)
        val arrayGetters = entries.filter { it.getterSlot >= 0 && it.code >= UInt8Array.code }.sortedBy(PropertyType::getterSlot)

        fun fromCode(code: Int): PropertyType {
            // PropertyType defines two consecutive ranges, with the array codes starting at 0x401.
            val index = if (code >= UInt8Array.code) code - UInt8Array.code + UInt8Array.ordinal else code
            val type = entries.getOrNull(index)
            if (type != null && type.code == code) return type
            throw WinRTInvalidCastException(
                "Unsupported Windows.Foundation.PropertyType value: $code",
                HResult(TYPE_E_TYPEMISMATCH),
            )
        }
    }
}

internal class WinRTReferenceReference(
    pointer: RawAddress,
    interfaceId: Guid,
    preventReleaseOnDispose: Boolean = false,
) : IUnknownReference(pointer.asRawComPtr(), interfaceId, preventReleaseOnDispose = preventReleaseOnDispose) {
    fun <T> readValue(
        sizeBytes: Long,
        alignmentBytes: Long,
        readValue: (RawAddress) -> T,
        disposeValue: (RawAddress) -> Unit = {},
    ): T {
        return comPtr.withCallPointer { activePointer -> WinRTReferenceProjection.readValue(
            pointer = activePointer.asRawAddress(),
            sizeBytes = sizeBytes,
            alignmentBytes = alignmentBytes,
            readValue = readValue,
            disposeValue = disposeValue,
        ) }
    }
}

internal class WinRTReferenceArrayReference(
    pointer: RawAddress,
    interfaceId: Guid,
    preventReleaseOnDispose: Boolean = false,
) : IUnknownReference(pointer.asRawComPtr(), interfaceId, preventReleaseOnDispose = preventReleaseOnDispose) {
    fun readValue(
        readArray: (Int, RawAddress) -> Array<Any?>?,
        disposeArray: (Int, RawAddress) -> Unit,
    ): Array<Any?>? =
        PlatformAbi.confinedScope().use { scope ->
            val countOut = PlatformAbi.allocateInt32Slot(scope)
            val dataOut = PlatformAbi.allocatePointerSlot(scope)
            val hr = comPtr.withCallPointer { activePointer -> ComVtableInvoker.invokeArgs(activePointer, 6, countOut, dataOut) }
            WinRTPlatformApi.checkSucceededRaw(hr)
            val length = PlatformAbi.readInt32(countOut)
            val data = PlatformAbi.readPointer(dataOut)
            try {
                readArray(length, data)
            } finally {
                disposeArray(length, data)
            }
        }
}

internal class WinRTPropertyValueReference(
    pointer: RawAddress,
    preventReleaseOnDispose: Boolean = false,
) : IUnknownReference(pointer.asRawComPtr(), IID.IPropertyValue, preventReleaseOnDispose = preventReleaseOnDispose) {
    fun type(): PropertyType = comPtr.withCallPointer { ValueBoxingInterop.readPropertyType(it) }

    fun isNumericScalar(): Boolean =
        PlatformAbi.confinedScope().use { scope ->
            val resultOut = PlatformAbi.allocateInt8Slot(scope)
            val hr = comPtr.withCallPointer { activePointer -> ComVtableInvoker.invokeArgs(activePointer, 7, resultOut) }
            WinRTPlatformApi.checkSucceededRaw(hr)
            PlatformAbi.readInt8(resultOut).toInt() != 0
        }

    fun getValue(): Any? = comPtr.withCallPointer { ValueBoxingInterop.readPropertyValue(it.asRawAddress()) }
}
