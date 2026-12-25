package io.github.composefluent.winrt.runtime

/** C++/WinRT Commands().Size() keeps the returned interface in this apartment for one call. */
@PublishedApi
internal fun readTemporaryVectorSize(receiver: IWinRTObject, slot: Int, iidLow: Long, iidHigh: Long, view: Boolean): Int? {
    return readTemporaryVectorSizeWithShape(receiver, slot, view) {
        ClosedProjectionShape(Guid.fromAbiWords(iidLow, iidHigh))
    }
}

@PublishedApi
internal fun readTemporaryMutableVectorSize(
    receiver: IWinRTObject,
    slot: Int,
    descriptor: () -> WinRTListProjection.Descriptor<*>,
): Int? = readTemporaryVectorSizeWithShape(receiver, slot, view = false) { descriptor().cacheShape }

@PublishedApi
internal fun readTemporaryVectorViewSize(
    receiver: IWinRTObject,
    slot: Int,
    reader: () -> WinRTClosedCollectionReader<List<*>>,
): Int? = readTemporaryVectorSizeWithShape(receiver, slot, view = true) {
    (reader() as WinRTReadOnlyListProjection.OwnedReader<*>).shape
}

private inline fun readTemporaryVectorSizeWithShape(
    receiver: IWinRTObject,
    slot: Int,
    view: Boolean,
    shape: () -> ClosedProjectionShape,
): Int? {
    val pointer = winRTReadOwnedInterfaceGetter(receiver.nativeObject, slot)
    if (PlatformAbi.isNull(pointer)) return null
    val cached = ComWrappersSupport.withProjectionFailureCleanup(pointer) {
        ComWrappersSupport.lookupClosedInterfaceRcw(pointer, pointer.value, shape()) {}
    }
    if (cached != null) {
        WinRTPlatformApi.releaseRaw(pointer)
        return (cached as Collection<*>).size
    }
    val result = readOwnedVectorSize(pointer)
    return result.toIntChecked(if (view) "IVectorView.Size" else "IVector.Size")
}

internal expect fun readOwnedVectorSize(pointer: RawAddress): UInt
