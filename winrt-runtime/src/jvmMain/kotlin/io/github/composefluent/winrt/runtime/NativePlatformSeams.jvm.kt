package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.WinRTJvmFfmDowncallHandles.ALL_MEMORY
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.reflect.KClass

@PublishedApi
internal actual inline fun tryConsumeOwnedRuntimeClassRcw(
    pointer: RawAddress,
    expectedType: KClass<*>,
): Any? = ComWrappersSupport.tryConsumeCachedRcwForOwnedRuntimeClass(pointer, expectedType)

@PublishedApi
internal actual inline fun tryFindOwnedRuntimeClassRcwCandidate(pointer: RawAddress): Any? =
    ComWrappersSupport.findRcwCandidateForOwnedRuntimeClass(pointer)

internal actual fun writeOwnedHString(slot: RawAddress, value: String) {
    check(!PlatformAbi.isNull(slot)) { "Cannot write an HSTRING to a null pointer." }
    val handle = createOwnedHString(value)
    try {
        PlatformAbi.writePointer(slot, handle)
    } catch (failure: Throwable) {
        // FFM can reject the store even with a non-null destination (e.g. alignment).
        ComWrappersSupport.rethrowAfterProjectionCleanup(failure) { NativeStringMarshaller.disposeAbi(handle) }
    }
}

internal actual fun createOwnedHString(value: String): RawAddress {
    if (!PlatformRuntime.isWindows) error("HSTRING is only available on Windows.")
    if (value.isEmpty()) return RawAddress.Null
    // WindowsCreateString may allocate. Keep both arguments in native storage
    // across the ordinary (safepoint-capable) downcall.
    acquireNativeHStringReferenceFrame(value).use { return it.createOwned(value.length) }
}

@PublishedApi
internal actual fun consumeOwnedHString(handle: RawAddress): String {
    if (PlatformAbi.isNull(handle)) {
        return ""
    }
    try {
        return PlatformAbi.readHString(handle)
    } finally {
        WinRTPlatformApi.windowsDeleteStringRaw(handle)
    }
}

@PublishedApi
internal actual inline fun winRTConsumeOwnedHStringScalarResult(
    handleBits: Long,
    hResult: Int,
    checkHResult: Boolean,
): String {
    val handle = RawAddress(handleBits)
    if (checkHResult && hResult < 0) {
        try {
            WinRTPlatformApi.checkSucceededRaw(hResult)
        } finally {
            if (handleBits != 0L) WinRTPlatformApi.windowsDeleteStringRaw(handle)
        }
    }
    return consumeOwnedHString(handle)
}

@InternalWinRTApi
actual class NativeScope internal constructor(
    internal val arena: Arena,
    private val onClose: () -> Unit,
) : AutoCloseable {
    actual override fun close() {
        onClose()
    }
}

@InternalWinRTApi
actual class OwnedNativeAllocation internal constructor(
    internal val segment: MemorySegment,
    private val allocationAddress: Long,
) : AutoCloseable {
    actual val pointer: RawAddress get() = segment.asRawAddress()

    internal actual fun writePointer(offsetBytes: Long, value: RawAddress) {
        segment.set(ValueLayout.JAVA_LONG, offsetBytes, value.value)
    }

    internal actual fun writePointer(offsetBytes: Long, value: OwnedNativeAllocation) {
        segment.set(ValueLayout.JAVA_LONG, offsetBytes, value.pointer.value)
    }

    internal actual fun writeInt64(offsetBytes: Long, value: Long) {
        segment.set(ValueLayout.JAVA_LONG, offsetBytes, value)
    }

    actual override fun close() {
        // An over-aligned view can start inside the block returned by HeapAlloc.
        if (pointer.value == allocationAddress) {
            JvmNativeHeap.free(segment)
        } else {
            JvmNativeHeap.free(allocationAddress)
        }
    }
}

@PublishedApi
internal actual class NativeScalarScratchFrame internal constructor(
    @PublishedApi internal val segment: MemorySegment,
    private val owner: NativeScratchFrameStack<NativeScalarScratchFrame>,
) : AutoCloseable {
    actual val pointer: RawAddress = segment.asRawAddress()

    private var active: Boolean = false

    internal fun acquire(clear: Boolean): NativeScalarScratchFrame {
        check(!active) { "Native scalar scratch frame is already active." }
        if (clear) {
            segment.set(ValueLayout.JAVA_LONG, 0, 0L)
        }
        active = true
        return this
    }

    actual fun consumeOwnedHString(): String = consumeOwnedHStringOrNull(PlatformAbi::readHString).orEmpty()

    internal fun consumeOwnedRuntimeClassName(): String? = consumeOwnedHStringOrNull(PlatformAbi::readRuntimeClassName)

    private inline fun consumeOwnedHStringOrNull(decode: (RawAddress) -> String): String? {
        val handle = readPointer()
        if (PlatformAbi.isNull(handle)) return null
        try {
            return decode(handle)
        } finally {
            try {
                WinRTPlatformApi.windowsDeleteStringRaw(handle)
            } finally {
                segment.set(ValueLayout.JAVA_LONG, 0, 0L)
            }
        }
    }

    actual fun readPointer(): RawAddress =
        RawAddress(readInt64())

    actual fun readInt8(): Byte =
        segment.get(ValueLayout.JAVA_BYTE, 0)

    actual fun readInt16(): Short =
        segment.get(ValueLayout.JAVA_SHORT, 0)

    actual fun readInt32(): Int =
        segment.get(ValueLayout.JAVA_INT, 0)

    actual fun readInt64(): Long =
        segment.get(ValueLayout.JAVA_LONG, 0)

    actual fun readFloat(): Float =
        segment.get(ValueLayout.JAVA_FLOAT, 0)

    actual fun readDouble(): Double =
        segment.get(ValueLayout.JAVA_DOUBLE, 0)

    actual override fun close() {
        if (active) {
            owner.release(this)
            active = false
        }
    }
}

private const val maxCachedClassNameLength = 256

// One bounded UTF-16 buffer per thread that reads class names. Never retain an ABI handle or plan.
private class JvmRuntimeClassName {
    private val chars = CharArray(maxCachedClassNameLength)
    private val buffer = MemorySegment.ofArray(chars)
    private var text: String? = null

    fun decode(pointer: RawAddress, length: Int): String {
        // The HSTRING stays alive through decode. Avoid two segment wrappers per cache hit.
        val source = WinRTJvmFfmDowncallHandles.ALL_MEMORY
        val start = pointer.value
        val bytes = length.toLong() * Char.SIZE_BYTES
        val previous = text
        if (previous != null && previous.length == length &&
            MemorySegment.mismatch(source, start, start + bytes, buffer, 0, bytes) == -1L
        ) return previous
        text = null
        MemorySegment.copy(source, start, buffer, 0, bytes)
        return String(chars, 0, length).also { text = it }
    }
}

private class JvmNativeScalarScratchFramePool : NativeScratchFrameStack<NativeScalarScratchFrame>("scalar scratch") {
    var runtimeClassName: JvmRuntimeClassName? = null

    fun acquire(clear: Boolean): NativeScalarScratchFrame = acquireFrame { it.acquire(clear) }

    override fun createFrame(): NativeScalarScratchFrame =
        NativeScalarScratchFrame(segment = Arena.ofAuto().allocate(ValueLayout.JAVA_LONG), owner = this)
}

private val nativeScalarScratchFrames = ThreadLocal.withInitial(::JvmNativeScalarScratchFramePool)

@PublishedApi
internal actual fun acquireNativeScalarScratchFrame(clear: Boolean): NativeScalarScratchFrame =
    nativeScalarScratchFrames.get().acquire(clear)

@PublishedApi
internal actual class NativeStructScratchFrame internal constructor(
    private val owner: NativeScratchFrameStack<NativeStructScratchFrame>,
) : AutoCloseable {
    private var arena: Arena = Arena.ofAuto()

    @PublishedApi
    internal var segment: MemorySegment = MemorySegment.NULL
        private set

    private var capacityBytes: Long = 0L
    private var alignmentBytes: Long = 0L
    private var active: Boolean = false

    actual val pointer: RawAddress
        get() = segment.asRawAddress()

    internal fun acquire(
        sizeBytes: Long,
        alignmentBytes: Long,
        clear: Boolean,
    ): NativeStructScratchFrame {
        check(!active) { "Native struct scratch frame is already active." }
        require(sizeBytes > 0L) { "Native struct scratch size must be positive." }
        require(alignmentBytes > 0L) { "Native struct scratch alignment must be positive." }
        if (capacityBytes < sizeBytes || this.alignmentBytes < alignmentBytes) {
            arena = Arena.ofAuto()
            segment = arena.allocate(sizeBytes, alignmentBytes)
            capacityBytes = sizeBytes
            this.alignmentBytes = alignmentBytes
        } else if (clear) {
            PlatformAbi.zeroBytes(segment.asRawAddress(), sizeBytes)
        }
        active = true
        return this
    }

    actual fun readInt8Carrier(): Byte = segment.get(ValueLayout.JAVA_BYTE, 0)

    actual fun writeGuid(value: Guid) {
        segment.set(ValueLayout.JAVA_LONG, 0L, value.abiLowBits)
        segment.set(ValueLayout.JAVA_LONG, Long.SIZE_BYTES.toLong(), value.abiHighBits)
    }

    actual fun readPointerAt(offsetBytes: Long): RawAddress =
        RawAddress(segment.get(ValueLayout.JAVA_LONG, offsetBytes))

    actual fun writePointerAt(offsetBytes: Long, value: RawAddress) {
        segment.set(ValueLayout.JAVA_LONG, offsetBytes, value.value)
    }

    actual fun readInt16Carrier(): Short = segment.get(ValueLayout.JAVA_SHORT, 0)

    actual fun readInt32Carrier(): Int = segment.get(ValueLayout.JAVA_INT, 0)

    actual fun readInt64Carrier(): Long = segment.get(ValueLayout.JAVA_LONG, 0)

    actual override fun close() {
        if (active) {
            owner.release(this)
            active = false
        }
    }
}

private class JvmNativeStructScratchFramePool : NativeScratchFrameStack<NativeStructScratchFrame>("struct scratch") {
    var lastArrayIntValue = 0
    var lastArrayIntBox: Any? = null

    fun acquire(sizeBytes: Long, alignmentBytes: Long, clear: Boolean): NativeStructScratchFrame =
        acquireFrame { it.acquire(sizeBytes, alignmentBytes, clear) }

    override fun createFrame(): NativeStructScratchFrame = NativeStructScratchFrame(owner = this)
}

private val nativeStructScratchFrames = ThreadLocal.withInitial(::JvmNativeStructScratchFramePool)

@PublishedApi
internal actual fun acquireNativeStructScratchFrame(
    sizeBytes: Long,
    alignmentBytes: Long,
    clear: Boolean,
): NativeStructScratchFrame =
    nativeStructScratchFrames.get().acquire(sizeBytes, alignmentBytes, clear)

@PublishedApi
internal actual class NativeHStringReferenceFrame internal constructor(
    private val owner: JvmNativeHStringReferenceFramePool,
) : AutoCloseable {
    private var arena: Arena? = null
    private var segment: MemorySegment = MemorySegment.NULL
    private var headerSegment: MemorySegment = MemorySegment.NULL
    private var utf16Segment: MemorySegment = MemorySegment.NULL
    private var capacityBytes: Long = 0L
    private var active: Boolean = false

    actual var handle: RawAddress = RawAddress.Null

    actual val utf16Chars: RawAddress
        get() = RawAddress(segment.address() + hStringCharsOffsetBytes)

    actual val header: RawAddress
        get() = RawAddress(segment.address() + hStringHeaderOffsetBytes)

    actual val transientOut: RawAddress
        get() = segment.asRawAddress()

    internal fun acquire(value: String): NativeHStringReferenceFrame {
        check(!active) { "Native HSTRING reference frame is already active." }
        handle = RawAddress.Null
        val charCount = value.length + 1
        ensureCapacity(hStringCharsOffsetBytes + charCount.toLong() * Char.SIZE_BYTES)
        owner.writeTerminated(segment, hStringCharsOffsetBytes, value)
        active = true
        return this
    }

    internal fun createOwned(length: Int): RawAddress {
        WinRTPlatformApi.checkSucceededRaw(WinRTPlatformApi.windowsCreateString(utf16Segment, length, segment))
        return RawAddress(segment.get(ValueLayout.JAVA_LONG, 0))
    }

    actual fun initializeReference(length: Int) {
        check(active) { "Native HSTRING reference frame is not active." }
        require(length >= 0) { "HSTRING length must be non-negative." }
        if (length == 0) {
            handle = RawAddress.Null
        } else {
            // Matches the fast-pass HSTRING header used by Windows SDK C++/WinRT base.h.
            headerSegment.set(ValueLayout.JAVA_INT, hStringFlagsOffsetBytes, hStringReferenceFlag)
            headerSegment.set(ValueLayout.JAVA_INT, hStringLengthOffsetBytes, length)
            headerSegment.set(ValueLayout.ADDRESS, hStringBufferOffsetBytes, utf16Segment)
            handle = headerSegment.asRawAddress()
        }
        segment.set(ValueLayout.ADDRESS, 0, MemorySegment.NULL)
    }

    actual override fun close() {
        if (active) {
            owner.release(this)
            active = false
        }
    }

    private fun ensureCapacity(requiredBytes: Long) {
        if (capacityBytes >= requiredBytes) {
            return
        }
        var newCapacity = maxOf(hStringInitialFrameSizeBytes, capacityBytes)
        while (newCapacity < requiredBytes) {
            newCapacity = Math.multiplyExact(newCapacity, 2L)
        }
        // The pool can become unreachable when its thread exits. A confined arena
        // requires explicit close on that thread and would otherwise leak this buffer.
        // Retain even large buffers while the frame is reusable: discarding them on
        // close turns repeated long-string calls into full-buffer allocations.
        arena = Arena.ofAuto()
        segment = requireNotNull(arena).allocate(newCapacity, ValueLayout.JAVA_LONG.byteAlignment())
        headerSegment = segment.asSlice(hStringHeaderOffsetBytes, hStringHeaderSizeBytes)
        utf16Segment = segment.asSlice(hStringCharsOffsetBytes, newCapacity - hStringCharsOffsetBytes)
        capacityBytes = newCapacity
    }
}

internal class JvmNativeHStringReferenceFramePool : NativeScratchFrameStack<NativeHStringReferenceFrame>("HSTRING reference") {
    // The characters are copied synchronously into their owning frame or array.
    // Nested calls need separate headers but can share the transient chars.
    private var chars = CharArray(0)
    private var source: MemorySegment = MemorySegment.NULL

    fun writeTerminated(segment: MemorySegment, offset: Long, value: String) {
        val count = value.length + 1
        ensureCharCapacity(count)
        value.toCharArray(chars, destinationOffset = 0, startIndex = 0, endIndex = value.length)
        chars[value.length] = '\u0000'
        MemorySegment.copy(source, 0L, segment, offset, count.toLong() * Char.SIZE_BYTES)
    }

    fun decode(pointer: RawAddress, length: Int, layout: ValueLayout.OfChar): String {
        ensureCharCapacity(length)
        MemorySegment.copy(WinRTJvmFfmDowncallHandles.ALL_MEMORY, layout, pointer.value, chars, 0, length)
        return String(chars, 0, length)
    }

    private fun ensureCharCapacity(requiredChars: Int) {
        if (chars.size >= requiredChars) {
            return
        }
        var newCapacity = maxOf(hStringInitialCharCapacity, chars.size)
        while (newCapacity < requiredChars) {
            newCapacity = Math.multiplyExact(newCapacity, 2)
        }
        val buffer = CharArray(newCapacity)
        source = MemorySegment.ofArray(buffer)
        chars = buffer
    }

    fun acquire(value: String): NativeHStringReferenceFrame = acquireFrame { it.acquire(value) }

    fun release(frameAddress: RawAddress) {
        val frame = topFrame()
        check(frame != null && frame.transientOut == frameAddress) {
            "Native HSTRING reference frames must close in reverse acquisition order."
        }
        frame.close()
    }

    override fun createFrame(): NativeHStringReferenceFrame = NativeHStringReferenceFrame(owner = this)
}

private val nativeHStringReferenceFrames = ThreadLocal.withInitial(::JvmNativeHStringReferenceFramePool)

internal actual fun OwnedNativeAllocation.writeTerminatedUtf16(offset: Long, value: String) {
    nativeHStringReferenceFrames.get().writeTerminated(segment, offset, value)
}

internal actual fun acquireNativeHStringReferenceFrame(value: String): NativeHStringReferenceFrame =
    nativeHStringReferenceFrames.get().acquire(value)

internal actual inline fun acquireScopedNativeHStringReferenceFrame(
    value: String,
    length: Int,
    copyToScratch: Boolean,
): RawAddress {
    val frame = acquireNativeHStringReferenceFrame(value)
    try {
        frame.initializeReference(length)
        return frame.transientOut
    } catch (error: Throwable) {
        frame.close()
        throw error
    }
}

internal actual inline fun scopedNativeHStringReferenceHandle(
    frame: RawAddress,
    length: Int,
): RawAddress =
    if (length == 0) RawAddress.Null else RawAddress(frame.value + hStringHeaderOffsetBytes)

internal actual inline fun scopedNativeHStringReferenceOut(frame: RawAddress): RawAddress = frame

internal actual inline fun scopedNativeHStringReferenceScratch(frame: RawAddress): RawAddress =
    RawAddress(frame.value + hStringHeaderOffsetBytes + hStringHeaderSizeBytes)

internal actual inline fun releaseScopedNativeHStringReferenceFrame(frame: RawAddress) {
    releaseJvmScopedNativeHStringReferenceFrame(frame)
}

@PublishedApi
internal fun releaseJvmScopedNativeHStringReferenceFrame(frame: RawAddress) {
    nativeHStringReferenceFrames.get().release(frame)
}

@PublishedApi
internal actual inline fun winRTPinString(value: String, length: Int): String = value

@PublishedApi
internal actual inline fun winRTPinStringSpan(value: String, length: Int): String = value

@PublishedApi
internal actual inline fun winRTPinRecipeString(value: String, length: Int): String = value

@PublishedApi
internal actual inline fun winRTStringAddress(value: String, length: Int): RawAddress = RawAddress.Null

// Reserve the same 16-byte ABI scratch region as Native, after the HSTRING header.
private const val hStringCharsOffsetBytes: Long = hStringHeaderOffsetBytes + hStringHeaderSizeBytes + 16L
private const val hStringFlagsOffsetBytes: Long = 0L
private const val hStringInitialFrameSizeBytes: Long = 64L
private const val hStringInitialCharCapacity: Int = 16
private const val maxScratchReadChars: Int = 256

@OptIn(ExperimentalAtomicApi::class)
@InternalWinRTApi
actual class NativeCallbackHandle internal constructor(
    actual val pointer: RawAddress,
    private val onClose: () -> Unit,
) : AutoCloseable {
    private val closed = AtomicInt(0)

    actual override fun close() {
        if (closed.compareAndSet(0, 1)) {
            onClose()
        }
    }
}

internal actual inline val preferDirectVectorSlots: Boolean get() = true

internal actual fun WinRTListProjection.FromAbiHelper<*>.appendProjectedString(value: String, literal: Boolean) {
    val cached = cachedInputString(value, literal)
    val bits = embeddedPointerBits
    if (bits != 0L && (cached.value != 0L || value.isEmpty())) {
        if (!changeLeases(0, 1)) beginNestedVectorCall()
        try {
            val hr = if (JvmNativeBridge.isAvailable) JvmNativeBridge.invokeI64(bits, WinRTCollectionSlots.VectorAppend, cached.value)
            else ComVtableInvoker.invokeArgs(RawComPtr(bits), WinRTCollectionSlots.VectorAppend, cached)
            WinRTPlatformApi.checkSucceededRaw(hr)
        } finally {
            if (!changeLeases(1, 0)) endNestedVectorCall()
            winRTKeepAlive(this)
        }
        return
    }
    appendProjectedStringSlow(value, cached)
}

private fun WinRTListProjection.FromAbiHelper<*>.appendProjectedStringSlow(value: String, cached: RawAddress) {
    fun append(input: RawAddress) = withVectorPointer { instance ->
        val slot = WinRTCollectionSlots.VectorAppend
        val hr = if (JvmNativeBridge.isAvailable) JvmNativeBridge.invokeI64(instance.value, slot, input.value)
        else ComVtableInvoker.invokeArgs(instance, slot, input)
        WinRTPlatformApi.checkSucceededRaw(hr)
    }
    if (cached.value != 0L || value.isEmpty()) append(cached)
    else withWinRTHStringReference(value) { append(it) }
}

internal actual fun <T> singleValueList(value: T): List<T> = java.util.Collections.singletonList(value)

// Kotlin's general array helpers are expensive to initialize on the first ABI
// read. Keep the snapshot in the original array and copy it in bulk for Java.
internal actual fun decodedValueList(values: Array<Any?>): List<Any?> = DecodedValueList(values)

internal actual inline fun scalarCallbackValues(count: Int, read: (Int) -> Any?): List<Any?> =
    List(count, read)

private class DecodedValueList(private val values: Array<Any?>) : AbstractList<Any?>(), RandomAccess {
    override val size: Int get() = values.size
    override fun iterator(): Iterator<Any?> = values.iterator()

    override fun get(index: Int): Any? {
        if (index !in values.indices) throw IndexOutOfBoundsException(index.toString())
        return values[index]
    }

    override fun toArray(): Array<Any?> = values.copyOf()

    @Suppress("UNCHECKED_CAST")
    override fun <T> toArray(array: Array<T>): Array<T> {
        if (array.size < size) return java.util.Arrays.copyOf(values, size, array.javaClass)
        System.arraycopy(values, 0, array, 0, size)
        if (array.size > size) array[size] = null as T
        return array
    }
}

internal actual fun readBoxedInt32Array(data: RawAddress, length: Int): Array<Any?> {
    val pool = nativeStructScratchFrames.get()
    return readPackedInt32Array(data, length) { value ->
        when {
            value in -128..127 -> Integer.valueOf(value)
            pool.lastArrayIntValue == value -> pool.lastArrayIntBox
            else -> {
                val boxed: Any = value
                pool.lastArrayIntBox = boxed
                pool.lastArrayIntValue = value
                boxed
            }
        }
    }
}

internal actual inline fun readPackedInt32Array(
    data: RawAddress, length: Int, project: (Int) -> Any?,
): Array<Any?> {
    val result = arrayOfNulls<Any?>(length)
    if (length == 0) return result
    val base = data.checkedAddress()
    for (index in result.indices) result[index] = project(ALL_MEMORY.get(ValueLayout.JAVA_INT_UNALIGNED, base + 4L * index))
    return result
}

// RawAddress.Null used to yield a zero-length segment. Check relative
// offsets before adding the base, since ALL_MEMORY cannot enforce them.
private fun RawAddress.checkedAddress(offset: Long = 0L): Long {
    if (value == 0L || offset < 0L) throw IndexOutOfBoundsException()
    return value + offset
}

private fun copyPackedArray(values: Any, count: Int, layout: ValueLayout, destination: RawAddress) {
    if (count != 0) MemorySegment.copy(values, 0, ALL_MEMORY, layout, destination.checkedAddress(), count)
}

internal actual fun copyPackedArrayToAbi(values: ByteArray, destination: RawAddress) =
    copyPackedArray(values, values.size, ValueLayout.JAVA_BYTE, destination)

internal actual fun copyPackedArrayToAbi(values: ShortArray, destination: RawAddress) =
    copyPackedArray(values, values.size, ValueLayout.JAVA_SHORT_UNALIGNED, destination)

internal actual fun copyPackedArrayToAbi(values: IntArray, destination: RawAddress) =
    copyPackedArray(values, values.size, ValueLayout.JAVA_INT_UNALIGNED, destination)

internal actual fun copyPackedArrayToAbi(values: LongArray, destination: RawAddress) =
    copyPackedArray(values, values.size, ValueLayout.JAVA_LONG_UNALIGNED, destination)

internal actual fun copyPackedArrayToAbi(values: FloatArray, destination: RawAddress) =
    copyPackedArray(values, values.size, ValueLayout.JAVA_FLOAT_UNALIGNED, destination)

internal actual fun copyPackedArrayToAbi(values: DoubleArray, destination: RawAddress) =
    copyPackedArray(values, values.size, ValueLayout.JAVA_DOUBLE_UNALIGNED, destination)

internal actual fun copyPackedArrayToAbi(values: CharArray, destination: RawAddress) =
    copyPackedArray(values, values.size, ValueLayout.JAVA_CHAR_UNALIGNED, destination)

internal actual fun copyPackedArrayToAbi(values: BooleanArray, destination: RawAddress) {
    if (values.isEmpty()) return
    val base = destination.checkedAddress()
    for (index in values.indices) ALL_MEMORY.set(ValueLayout.JAVA_BYTE, base + index, if (values[index]) 1 else 0)
}

@InternalWinRTApi
actual object PlatformAbi {
    private val char16Layout = ValueLayout.JAVA_CHAR_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN)
    private val guidWordLayout = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN)

    actual val nullPointer: RawAddress
        get() = RawAddress.Null

    actual val nullComPtr: RawComPtr
        get() = RawComPtr.Null

    actual fun confinedScope(): NativeScope =
        Arena.ofConfined().let { arena ->
            NativeScope(arena = arena, onClose = arena::close)
        }

    actual fun sharedScope(): NativeScope = NativeScope(arena = Arena.global(), onClose = {})

    actual fun isNull(pointer: RawAddress): Boolean = pointer.value == 0L

    actual fun isNull(pointer: RawComPtr): Boolean = pointer.value == 0L

    actual fun allocatePointerSlot(scope: NativeScope): RawAddress =
        scope.arena.allocate(ValueLayout.ADDRESS).asRawAddress()

    actual fun allocateInt8Slot(scope: NativeScope): RawAddress =
        scope.arena.allocate(ValueLayout.JAVA_BYTE).asRawAddress()

    actual fun allocateInt32Slot(scope: NativeScope): RawAddress =
        scope.arena.allocate(ValueLayout.JAVA_INT).asRawAddress()

    actual fun allocateInt64Slot(scope: NativeScope): RawAddress =
        scope.arena.allocate(ValueLayout.JAVA_LONG).asRawAddress()

    actual fun allocateDoubleSlot(scope: NativeScope): RawAddress =
        scope.arena.allocate(ValueLayout.JAVA_DOUBLE).asRawAddress()

    actual fun allocateBytes(scope: NativeScope, sizeBytes: Long): RawAddress =
        scope.arena.allocate(sizeBytes).asRawAddress()

    actual fun allocateBytes(scope: NativeScope, sizeBytes: Long, alignmentBytes: Long): RawAddress =
        scope.arena.allocate(sizeBytes, alignmentBytes).asRawAddress()

    actual fun allocatePointerArray(scope: NativeScope, size: Int): RawAddress =
        scope.arena.allocate(ValueLayout.ADDRESS, size.toLong()).asRawAddress()

    actual fun allocateUtf16(scope: NativeScope, value: String, nulTerminated: Boolean): RawAddress =
        if (nulTerminated) {
            scope.arena.allocateFrom("$value\u0000", StandardCharsets.UTF_16LE).asRawAddress()
        } else {
            scope.arena.allocateFrom(ValueLayout.JAVA_CHAR, *value.toCharArray()).asRawAddress()
        }

    actual fun slice(pointer: RawAddress, offsetBytes: Long, sizeBytes: Long): RawAddress {
        // RawAddress carries no segment bounds. Compute a valid subaddress directly
        // and keep FFM's exception behavior for a negative or overflowing range.
        val end = offsetBytes + sizeBytes
        if (offsetBytes >= 0L && sizeBytes >= 0L && end >= 0L) return RawAddress(pointer.value + offsetBytes)
        return pointer.asMemorySegment()
            .reinterpret(end)
            .asSlice(offsetBytes, sizeBytes)
            .asRawAddress()
    }

    // Win64 pointer slots carry raw words, just like OwnedNativeAllocation.
    // Only callers that dereference the result need a segment for the pointee.
    actual fun readPointer(slot: RawAddress): RawAddress = RawAddress(readInt64(slot))

    actual fun readPointerAt(array: RawAddress, index: Int): RawAddress =
        RawAddress(ALL_MEMORY.get(ValueLayout.JAVA_LONG_UNALIGNED, array.checkedAddress(8L * index)))

    actual fun readBytes(address: RawAddress, size: Int): ByteArray {
        require(size >= 0)
        if (size == 0) return byteArrayOf()
        check(!isNull(address)) { "Cannot dereference a null native pointer." }
        return ByteArray(size).also { MemorySegment.copy(ALL_MEMORY, ValueLayout.JAVA_BYTE, address.value, it, 0, size) }
    }

    actual fun readInt8(slot: RawAddress): Byte =
        ALL_MEMORY.get(ValueLayout.JAVA_BYTE, slot.checkedAddress())

    actual fun readInt16(slot: RawAddress): Short =
        ALL_MEMORY.get(ValueLayout.JAVA_SHORT_UNALIGNED, slot.checkedAddress())

    actual fun readInt32(slot: RawAddress): Int =
        ALL_MEMORY.get(ValueLayout.JAVA_INT_UNALIGNED, slot.checkedAddress())

    actual fun readInt64(slot: RawAddress): Long =
        ALL_MEMORY.get(ValueLayout.JAVA_LONG_UNALIGNED, slot.checkedAddress())

    actual fun readDouble(slot: RawAddress): Double =
        ALL_MEMORY.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, slot.checkedAddress())

    actual fun readFloat(slot: RawAddress): Float =
        ALL_MEMORY.get(ValueLayout.JAVA_FLOAT_UNALIGNED, slot.checkedAddress())

    actual fun readChar16(slot: RawAddress): Char =
        ALL_MEMORY.get(char16Layout, slot.checkedAddress())

    actual fun readUtf16(pointer: RawAddress, length: Int): String {
        if (length == 0) {
            return ""
        }
        // String takes a copy. Bound growth on reads so a single large result
        // does not keep its staging buffer on the current thread.
        if (length in 1..maxScratchReadChars) {
            return nativeHStringReferenceFrames.get().decode(pointer, length, char16Layout)
        }
        val chars = CharArray(length)
        MemorySegment.copy(WinRTJvmFfmDowncallHandles.ALL_MEMORY, char16Layout, pointer.value, chars, 0, length)
        return String(chars)
    }

    actual fun readHString(handle: RawAddress): String = readHString(handle, null)

    internal fun readRuntimeClassName(handle: RawAddress): String {
        // A nested COM call may have changed the name. Read the current text only after the call.
        val pool = nativeScalarScratchFrames.get()
        val name = pool.runtimeClassName ?: JvmRuntimeClassName().also { pool.runtimeClassName = it }
        return readHString(handle, name)
    }

    private fun readHString(handle: RawAddress, name: JvmRuntimeClassName?): String {
        if (isNull(handle)) {
            return ""
        }
        val memory = WinRTJvmFfmDowncallHandles.ALL_MEMORY
        val length = memory.get(ValueLayout.JAVA_INT, handle.value + hStringLengthOffsetBytes)
        require(length >= 0) { "HSTRING length exceeds the supported Kotlin String size." }
        if (length == 0) {
            return ""
        }
        val utf16 = RawAddress(memory.get(ValueLayout.JAVA_LONG, handle.value + hStringBufferOffsetBytes))
        return if (name != null && length <= maxCachedClassNameLength) name.decode(utf16, length)
        else readUtf16(utf16, length)
    }

    actual fun readGuid(pointer: RawAddress): Guid =
        readGuidWords(pointer) { low, high -> Guid.fromAbiWords(low, high) }

    internal inline fun <T> readGuidWords(pointer: RawAddress, consume: (Long, Long) -> T): T {
        val base = pointer.checkedAddress()
        return consume(ALL_MEMORY.get(guidWordLayout, base), ALL_MEMORY.get(guidWordLayout, base + Long.SIZE_BYTES))
    }

    actual fun writePointer(slot: RawAddress, value: RawAddress) {
        writeInt64(slot, value.value)
    }

    actual fun writePointer(slot: RawAddress, offsetBytes: Long, value: RawAddress) {
        ALL_MEMORY.set(ValueLayout.JAVA_LONG_UNALIGNED, slot.checkedAddress(offsetBytes), value.value)
    }

    actual fun writeInt8(slot: RawAddress, value: Byte) {
        ALL_MEMORY.set(ValueLayout.JAVA_BYTE, slot.checkedAddress(), value)
    }

    actual fun writeInt16(slot: RawAddress, value: Short) {
        ALL_MEMORY.set(ValueLayout.JAVA_SHORT_UNALIGNED, slot.checkedAddress(), value)
    }

    actual fun writeInt32(slot: RawAddress, value: Int) {
        ALL_MEMORY.set(ValueLayout.JAVA_INT_UNALIGNED, slot.checkedAddress(), value)
    }

    actual fun writeInt32(slot: RawAddress, offsetBytes: Long, value: Int) {
        ALL_MEMORY.set(ValueLayout.JAVA_INT_UNALIGNED, slot.checkedAddress(offsetBytes), value)
    }

    actual fun writeInt64(slot: RawAddress, value: Long) {
        ALL_MEMORY.set(ValueLayout.JAVA_LONG_UNALIGNED, slot.checkedAddress(), value)
    }

    actual fun writeDouble(slot: RawAddress, value: Double) {
        ALL_MEMORY.set(ValueLayout.JAVA_DOUBLE_UNALIGNED, slot.checkedAddress(), value)
    }

    actual fun writeFloat(slot: RawAddress, value: Float) {
        ALL_MEMORY.set(ValueLayout.JAVA_FLOAT_UNALIGNED, slot.checkedAddress(), value)
    }

    actual fun writeChar16(slot: RawAddress, value: Char) {
        ALL_MEMORY.set(char16Layout, slot.checkedAddress(), value)
    }

    actual fun writeGuid(pointer: RawAddress, value: Guid) {
        val base = pointer.checkedAddress()
        ALL_MEMORY.set(guidWordLayout, base, value.abiLowBits)
        ALL_MEMORY.set(guidWordLayout, base + Long.SIZE_BYTES, value.abiHighBits)
    }

    actual fun writeGuid(pointer: RawAddress, offsetBytes: Long, value: Guid) {
        writeGuid(slice(pointer, offsetBytes, Guid.BYTE_SIZE.toLong()), value)
    }

    actual fun writePointerAt(array: RawAddress, index: Int, value: RawAddress) {
        writePointer(array, 8L * index, value)
    }

    actual fun allocateBytesOwned(sizeBytes: Long, alignmentBytes: Long): OwnedNativeAllocation {
        require(sizeBytes >= 0L) { "Owned native allocation size cannot be negative: $sizeBytes." }
        require(alignmentBytes > 0L && alignmentBytes and (alignmentBytes - 1L) == 0L) {
            "Owned native allocation alignment must be a positive power of two: $alignmentBytes."
        }

        val visibleSizeBytes = maxOf(sizeBytes, 1L)
        val allocationSizeBytes = Math.addExact(visibleSizeBytes, alignmentBytes - 1L)
        val allocationAddress = JvmNativeHeap.allocateZeroed(allocationSizeBytes)
        if (allocationAddress == 0L) {
            throw OutOfMemoryError("Unable to allocate $allocationSizeBytes bytes of native memory.")
        }
        val alignedAddress = (allocationAddress + alignmentBytes - 1L) and -alignmentBytes
        val segment = try {
            MemorySegment.ofAddress(alignedAddress).reinterpret(visibleSizeBytes)
        } catch (failure: Throwable) {
            JvmNativeHeap.free(allocationAddress)
            throw failure
        }
        return OwnedNativeAllocation(
            segment = segment,
            allocationAddress = allocationAddress,
        )
    }

    actual fun zeroBytes(pointer: RawAddress, sizeBytes: Long) {
        require(sizeBytes >= 0L)
        if (sizeBytes == 0L) return
        val base = pointer.checkedAddress()
        if (sizeBytes > 64L) {
            ALL_MEMORY.asSlice(base, sizeBytes).fill(0)
            return
        }
        var offset = 0L
        while (offset + Long.SIZE_BYTES <= sizeBytes) {
            ALL_MEMORY.set(ValueLayout.JAVA_LONG_UNALIGNED, base + offset, 0L)
            offset += Long.SIZE_BYTES
        }
        while (offset < sizeBytes) ALL_MEMORY.set(ValueLayout.JAVA_BYTE, base + offset++, 0)
    }
}

// JVM keeps its existing aligned allocation path; uninitialized storage may be zeroed.
internal actual fun allocateUninitializedBytesOwned(sizeBytes: Long, alignmentBytes: Long): OwnedNativeAllocation =
    PlatformAbi.allocateBytesOwned(sizeBytes, alignmentBytes)

internal actual fun allocateManagedComHostMemory(sizeBytes: Long): OwnedNativeAllocation =
    allocateUninitializedBytesOwned(sizeBytes, NativeAbiLayout.ADDRESS.byteAlignment)

internal actual fun tryReuseManagedComHostLayout(
    storage: OwnedNativeAllocation,
    shape: ManagedComQueryInterfaceTableShape,
    tableOffsetBytes: Long,
    rejectUnlistedIids: Boolean,
): Boolean = false

internal actual fun rememberManagedComHostLayout(
    storage: OwnedNativeAllocation,
    shape: ManagedComQueryInterfaceTableShape,
    tableOffsetBytes: Long,
    rejectUnlistedIids: Boolean,
) = Unit

internal actual fun invalidateManagedComHostLayout(storage: OwnedNativeAllocation) = Unit

internal fun RawAddress.asMemorySegment(): MemorySegment =
    if (value == 0L) {
        MemorySegment.NULL
    } else {
        MemorySegment.ofAddress(value).reinterpret(Long.MAX_VALUE)
    }

internal const val IUNKNOWN_VFTBL_SIZE_BYTES: Long = 24

internal fun vtableEntry(pointer: MemorySegment, slot: Int): MemorySegment {
    val memory = WinRTJvmFfmDowncallHandles.ALL_MEMORY
    val vtable = memory.get(ValueLayout.JAVA_LONG, pointer.address())
    return MemorySegment.ofAddress(memory.get(ValueLayout.JAVA_LONG, vtable + slot.toLong() * 8L))
}

internal fun MemorySegment.asRawAddress(): RawAddress = RawAddress(address())

internal actual fun projectWeakReferenceMiss(pointer: RawAddress, type: WinRTTypeHandle): IWinRTObject? =
    ComWrappersSupport.projectUncachedWeakReference(pointer, type)

@PublishedApi
internal actual fun winRTReleaseRawPointer(pointer: RawAddress) {
    // Same dispatch as inline releaseRaw, without its JVM inline-marker locals.
    WinRTPlatformApi.invokeUnknownRefCountMethod(pointer, IUnknownVftblSlots.Release)
}

@Suppress("NOTHING_TO_INLINE")
internal actual class PendingHotKeyCell actual constructor() {
    @Volatile private var value = 0L
    actual inline fun get(): Long = value
    actual inline fun set(v: Long) { value = v }
}
