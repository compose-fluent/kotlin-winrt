package io.github.composefluent.winrt.runtime

@InternalWinRTApi
enum class WinRTDelegateValueKind(
    internal val scalarReader: WinRTScalarValueReader<*>? = null,
    internal val mayOwnArgument: Boolean = false,
) {
    UNIT,
    BOOLEAN(WinRTScalarReaders.boolean),
    OBJECT(mayOwnArgument = true),
    INT8(WinRTScalarReaders.int8),
    UINT8(WinRTScalarReaders.uint8),
    INT16(WinRTScalarReaders.int16),
    UINT16(WinRTScalarReaders.uint16),
    INT32(WinRTScalarReaders.int32),
    UINT32(WinRTScalarReaders.uint32),
    INT64(WinRTScalarReaders.int64),
    UINT64(WinRTScalarReaders.uint64),
    FLOAT(WinRTScalarReaders.float32),
    DOUBLE(WinRTScalarReaders.float64),
    CHAR16(WinRTScalarReaders.char16),
    GUID(mayOwnArgument = true),
    STRUCT(mayOwnArgument = true),
    HSTRING(mayOwnArgument = true),
    IUNKNOWN,
    IINSPECTABLE,
    UINT8_ARRAY(mayOwnArgument = true),
}
