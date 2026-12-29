package io.github.composefluent.winrt.runtime

import kotlin.concurrent.Volatile

/** The scalar GetResults codec is selected statically. Only adoption needs the closed COM IIDs. */
@PublishedApi
internal class TemporaryOperationReader<T : Any>(
    val signature: WinRTTypeSignature,
    private val scalar: WinRTScalarValueReader<T>,
) : (WinRTAsyncOperationReference<T>) -> T {
    // Do not build a Lazy and capturing initializer per scalar on first synchronous use.
    // Concurrent first adoptions can compute the same immutable pair independently.
    @Volatile private var ids: Pair<Guid, Guid>? = null

    private fun computeIds() =
        WinRTAsyncOperationReference.interfaceId(signature) to
            WinRTAsyncOperationReference.completedHandlerInterfaceId(signature)

    val handlerIid: Guid get() = (ids ?: computeIds().also { ids = it }).second

    fun fromBits(bits: Long): T = scalar.fromBits(bits)

    fun read(raw: RawComPtr): T =
        fromBits(readScalarGetterBits(raw.asRawAddress(), WinRTAsyncOperationVftblSlots.GetResults))

    override fun invoke(operation: WinRTAsyncOperationReference<T>): T =
        operation.comPtr.withCallPointer { read(it) }

    fun adopt(raw: RawComPtr, mode: WinRTObjectReferenceMarshalingType): WinRTAsyncOperationReference<T> {
        val (iid, completed) = ComWrappersSupport.withProjectionFailureCleanup(raw.asRawAddress()) {
            ids ?: computeIds().also { ids = it }
        }
        val owner = createProjectedResultOwner(raw, iid, mode)
        return ComWrappersSupport.withProjectionFailureCleanup(owner) {
            WinRTAsyncOperationReference(owner, completed, this)
        }
    }
}

@PublishedApi
internal object TemporaryOperationReaders {
    val boolean = TemporaryOperationReader(WinRTTypeSignature.BooleanType, WinRTScalarReaders.boolean)
    val char16 = TemporaryOperationReader(WinRTTypeSignature.Char16Type, WinRTScalarReaders.char16)
    val int8 = TemporaryOperationReader(WinRTTypeSignature.Int8Type, WinRTScalarReaders.int8)
    val uint8 = TemporaryOperationReader(WinRTTypeSignature.UInt8Type, WinRTScalarReaders.uint8)
    val int16 = TemporaryOperationReader(WinRTTypeSignature.Int16Type, WinRTScalarReaders.int16)
    val uint16 = TemporaryOperationReader(WinRTTypeSignature.UInt16Type, WinRTScalarReaders.uint16)
    val int32 = TemporaryOperationReader(WinRTTypeSignature.Int32Type, WinRTScalarReaders.int32)
    val uint32 = TemporaryOperationReader(WinRTTypeSignature.UInt32Type, WinRTScalarReaders.uint32)
    val int64 = TemporaryOperationReader(WinRTTypeSignature.Int64Type, WinRTScalarReaders.int64)
    val uint64 = TemporaryOperationReader(WinRTTypeSignature.UInt64Type, WinRTScalarReaders.uint64)
    val float32 = TemporaryOperationReader(WinRTTypeSignature.Float32Type, WinRTScalarReaders.float32)
    val float64 = TemporaryOperationReader(WinRTTypeSignature.Float64Type, WinRTScalarReaders.float64)
}
