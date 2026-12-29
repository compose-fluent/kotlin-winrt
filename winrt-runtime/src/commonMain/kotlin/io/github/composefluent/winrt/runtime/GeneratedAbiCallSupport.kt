package io.github.composefluent.winrt.runtime

/** The generated equivalent of cswinrt's GC.KeepAlive on the receiver after the ABI call. */
@InternalWinRTApi
inline fun <T> withWinRTAbiReference(reference: ComObjectReference, block: (RawComPtr) -> T): T =
    try {
        block(reference.pointer)
    } finally {
        winRTKeepAlive(reference)
    }

/** Pooled, cleared storage for one scalar out value; conversion remains in generated source. */
@InternalWinRTApi
inline fun <T> withWinRTScalarResult(block: (RawAddress) -> T): T {
    val frame = acquireNativeScalarScratchFrame()
    return try {
        block(frame.pointer)
    } finally {
        frame.close()
    }
}

/** Storage/lifetime only; generated abi_marshaler code owns the layout and conversion. */
@InternalWinRTApi
inline fun <T> withWinRTStructStorage(sizeBytes: Long, alignmentBytes: Long, block: (RawAddress) -> T): T {
    val frame = acquireNativeStructScratchFrame(sizeBytes, alignmentBytes, clear = true)
    return try {
        block(frame.pointer)
    } finally {
        frame.close()
    }
}

/** Borrowed HSTRING reference, matching cswinrt MarshalString.CreateMarshaler/DisposeMarshaler. */
@InternalWinRTApi
inline fun <T> withWinRTHStringReference(value: String?, block: (RawAddress) -> T): T {
    if (value.isNullOrEmpty()) return block(PlatformAbi.nullPointer)
    val frame = acquireInitializedNativeHStringReferenceFrame(value)
    return try {
        block(frame.handle)
    } finally {
        frame.close()
    }
}

/** Owned HSTRING output lifetime; generated code performs HRESULT checking and conversion. */
@InternalWinRTApi
inline fun <T> withWinRTOwnedHStringResult(block: (RawAddress) -> T): T {
    val frame = acquireNativeScalarScratchFrame()
    return try {
        block(frame.pointer)
    } finally {
        try {
            val handle = frame.readPointer()
            PlatformAbi.writePointer(frame.pointer, PlatformAbi.nullPointer)
            NativeStringMarshaller.disposeAbi(handle)
        } finally {
            frame.close()
        }
    }
}
