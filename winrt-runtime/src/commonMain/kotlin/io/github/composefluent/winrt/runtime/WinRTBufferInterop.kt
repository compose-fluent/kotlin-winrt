package io.github.composefluent.winrt.runtime

/** The generated IBuffer extensions supply the receiver's Length or Capacity.
 * No borrowed pointer escapes the IBufferByteAccess lease, even for a tear-off. */
private fun transferBufferBytes(
    buffer: Any,
    count: Int,
    array: ByteArray? = null,
    arrayOffset: Int = 0,
    bufferOffset: Int = 0,
    write: Boolean = false,
): ByteArray {
    val owner = WinRTBorrowedReferenceSupport.tryGetReference(buffer, null)
    return owner?.withLeasedPointer { active ->
        // Balances QI in finally, including a failing Buffer call or copy.
        tryWithLeasedQueryInterface(
            active, IID.IBufferByteAccess, { owner.isAggregated }, { owner.referenceTrackerHandle },
        ) { access ->
            // robuffer.h derives from IUnknown. Buffer(byte**) returns borrowed data.
            withVtablePointerResult(access, 3) { hr, bytes ->
                HResult(hr).requireSuccess("IBufferByteAccess.Buffer")
                check(!PlatformAbi.isNull(bytes)) { "IBufferByteAccess.Buffer returned null for a non-empty range." }
                // Keep the lease and its cleanup in one place without allocating a callback.
                if (array == null) return@withVtablePointerResult PlatformAbi.readBytes(bytes, count)
                when {
                    !write -> copyBufferBytesToArray(
                        PlatformAbi.slice(bytes, bufferOffset.toLong(), count.toLong()), array, arrayOffset, count,
                    )
                    count == array.size -> copyPackedArrayToAbi(array, bytes)
                    else -> copyArrayToBufferBytes(array, arrayOffset, bytes, count)
                }
                array
            }
        }
    } ?: throw WinRTUnsupportedOperationException("IBuffer does not support IBufferByteAccess.", KnownHResults.E_NOINTERFACE)
}

private fun checkBufferRange(offset: Int, count: Int, size: UInt, name: String) {
    require(offset >= 0 && count >= 0 && offset.toUInt() <= size && count.toUInt() <= size - offset.toUInt()) {
        "Invalid $name range (offset=$offset, count=$count, size=$size)"
    }
}

@InternalWinRTApi
fun readWinRTBuffer(buffer: Any, length: UInt): ByteArray {
    require(length <= Int.MAX_VALUE.toUInt()) { "IBuffer length $length exceeds the ByteArray size limit." }
    if (length == 0u) return byteArrayOf()
    return transferBufferBytes(buffer, length.toInt())
}

@InternalWinRTApi
fun copyWinRTBufferTo(
    buffer: Any, length: UInt, destination: ByteArray, destinationOffset: Int, sourceOffset: Int, count: Int,
) {
    checkBufferRange(sourceOffset, count, length, "IBuffer")
    checkBufferRange(destinationOffset, count, destination.size.toUInt(), "destination")
    if (count == 0) return
    transferBufferBytes(buffer, count, destination, destinationOffset, sourceOffset)
}

@InternalWinRTApi
fun copyWinRTBufferFrom(buffer: Any, capacity: UInt, source: ByteArray, sourceOffset: Int, count: Int) {
    checkBufferRange(sourceOffset, count, source.size.toUInt(), "source")
    require(count.toUInt() <= capacity) { "Byte count $count exceeds IBuffer capacity $capacity." }
    if (count == 0) return
    transferBufferBytes(buffer, count, source, sourceOffset, write = true)
}

// Only nonempty, validated slices reach these platform bulk copies.
internal expect fun copyBufferBytesToArray(source: RawAddress, destination: ByteArray, offset: Int, count: Int)
internal expect fun copyArrayToBufferBytes(source: ByteArray, offset: Int, destination: RawAddress, count: Int)
