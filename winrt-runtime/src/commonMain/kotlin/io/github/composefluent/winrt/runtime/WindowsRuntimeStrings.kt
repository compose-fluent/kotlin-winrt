package io.github.composefluent.winrt.runtime

@PublishedApi
internal expect fun consumeOwnedHString(
    handle: RawAddress,
): String

/** Returns an owned HSTRING; the ABI recipient must release it. */
internal expect fun createOwnedHString(value: String): RawAddress

/** Transfers one owned HSTRING into an output slot, retaining none on a failed write. */
internal expect fun writeOwnedHString(slot: RawAddress, value: String)

internal expect fun OwnedNativeAllocation.writeTerminatedUtf16(offset: Long, value: String)

// The table, reference headers and terminated UTF-16 contents share one owner.
// Snapshot first so replacing a caller's array element cannot invalidate the size pass.
@PublishedApi
internal fun createHStringInputArray(values: Array<*>): WinRTAbiArray {
    // Direct PassArray calls use the same null data pointer as allocateInput for zero elements.
    if (values.isEmpty()) return WinRTAbiArray(0, PlatformAbi.nullPointer)
    check(PlatformRuntime.isWindows) { "HSTRING is only available on Windows." }
    val strings = values.copyOf()
    val slotBytes = NativeAbiLayout.ADDRESS.byteSize
    val slotsEnd = strings.size * slotBytes
    var headersEnd = slotsEnd
    var size = slotsEnd
    for (index in strings.indices) {
        val text = strings[index] as String?
        if (text.isNullOrEmpty()) continue
        val added = hStringHeaderSizeBytes + (text.length.toLong() + 1) * Char.SIZE_BYTES
        if (size > Long.MAX_VALUE - added) throw ArithmeticException("HSTRING array size overflow")
        headersEnd += hStringHeaderSizeBytes
        size += added
    }

    // Each slot, header and terminator is written before publishing the table.
    val owner = allocateUninitializedBytesOwned(size, NativeAbiLayout.ADDRESS.byteAlignment)
    return try {
        val base = owner.pointer.value
        var header = slotsEnd
        var chars = headersEnd
        for (index in strings.indices) {
            val text = strings[index] as String?
            if (text.isNullOrEmpty()) {
                owner.writePointer(index * slotBytes, RawAddress.Null)
                continue
            }
            owner.writeTerminatedUtf16(chars, text)
            // Same Win64 fast-pass header as an individual string reference.
            owner.writeInt64(header, (text.length.toLong() shl Int.SIZE_BITS) or hStringReferenceFlag.toLong())
            owner.writeInt64(header + Long.SIZE_BYTES, 0L)
            owner.writePointer(header + hStringBufferOffsetBytes, RawAddress(base + chars))
            owner.writePointer(index * slotBytes, RawAddress(base + header))
            header += hStringHeaderSizeBytes
            chars += (text.length.toLong() + 1) * Char.SIZE_BYTES
        }
        WinRTAbiArray(strings.size, owner.pointer, owner)
    } catch (failure: Throwable) {
        failure.attemptRelease { owner.close() }
        throw failure
    }
}

class HString private constructor(
    val handle: RawAddress,
    private val owner: Boolean,
) : AutoCloseable {
    fun toKString(): String = PlatformAbi.readHString(handle)

    override fun close() {
        if (owner && !PlatformAbi.isNull(handle)) {
            WinRTPlatformApi.windowsDeleteStringRaw(handle)
        }
    }

    companion object {
        fun create(value: String): HString = HString(createOwnedHString(value), owner = true)

        fun createReference(value: String): ReferencedHString {
            val frame = acquireInitializedNativeHStringReferenceFrame(value)
            try {
                return ReferencedHString(
                    handle = frame.handle,
                    lifetime = frame,
                    transientOut = frame.transientOut,
                )
            } catch (error: Throwable) {
                frame.close()
                throw error
            }
        }

        fun fromHandle(handle: RawAddress, owner: Boolean): HString = HString(handle, owner)
    }
}

@PublishedApi
internal fun acquireInitializedNativeHStringReferenceFrame(value: String): NativeHStringReferenceFrame {
    if (!PlatformRuntime.isWindows) {
        error("HSTRING is only available on Windows.")
    }
    val frame = acquireNativeHStringReferenceFrame(value)
    try {
        frame.initializeReference(value.length)
        return frame
    } catch (error: Throwable) {
        frame.close()
        throw error
    }
}

class ReferencedHString internal constructor(
    val handle: RawAddress,
    private val lifetime: AutoCloseable?,
    @PublishedApi internal val transientOut: RawAddress = PlatformAbi.nullPointer,
) : AutoCloseable {
    fun toKString(): String = PlatformAbi.readHString(handle)

    override fun close() {
        lifetime?.close()
    }
}
