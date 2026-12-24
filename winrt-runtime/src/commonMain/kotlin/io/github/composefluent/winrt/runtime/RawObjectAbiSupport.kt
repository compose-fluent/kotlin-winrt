package io.github.composefluent.winrt.runtime

// Unlike an erased collection element, these signatures transfer an interface.
// Complete HRESULT handling under the receiver lease and project only after it ends.
internal fun ComObjectReference.readOwnedInterfaceResult(slot: Int, argument: RawAddress): RawAddress =
    readOwnedAbiResult { receiver ->
        readOwnedInterfaceOut { out -> ComVtableInvoker.invokeArgs(receiver, slot, argument, out) }
    }

internal fun ComObjectReference.readOwnedInterfaceResult(slot: Int, first: RawAddress, second: RawAddress): RawAddress =
    readOwnedAbiResult { receiver ->
        readOwnedInterfaceOut { out -> ComVtableInvoker.invokeArgs(receiver, slot, first, second, out) }
    }

internal inline fun readOwnedInterfaceOut(
    allowMissing: Boolean = false,
    invoke: (RawAddress) -> Int,
): RawAddress =
    acquireNativeScalarScratchFrame().use { frame ->
        val hr = invoke(frame.pointer)
        val result = frame.readPointer()
        if (hr < 0) {
            if (!allowMissing || hr != KnownHResults.E_BOUNDS.value) {
                throwOwnedInterfaceResultFailure(hr, result, "WinRT call")
            }
            if (!PlatformAbi.isNull(result)) WinRTPlatformApi.releaseRaw(result)
            return RawAddress.Null
        }
        result
    }

internal fun ComObjectReference.readOwnedInterfacePair(slot: Int): Pair<RawAddress, RawAddress> =
    acquireNativeScalarScratchFrame().use { first ->
        acquireNativeScalarScratchFrame().use { second ->
            try {
                comPtr.withCallPointer { receiver ->
                    val hr = ComVtableInvoker.invokeArgs(receiver, slot, first.pointer, second.pointer)
                    WinRTPlatformApi.checkSucceededRaw(hr)
                }
                first.readPointer() to second.readPointer()
            } catch (failure: Throwable) {
                failure.releaseInterfaceResult(second.readPointer())
                failure.releaseInterfaceResult(first.readPointer())
                throw failure
            }
        }
    }

// The factory adopts the transferred reference only when it returns successfully.
internal fun Throwable.releaseInterfaceResult(pointer: RawAddress, owner: ComObjectReference? = null) {
    if (!PlatformAbi.isNull(pointer)) attemptRelease {
        if (owner == null) WinRTPlatformApi.releaseRaw(pointer) else owner.close()
    }
}

internal fun RawAddress.writeReturnedPointer(pointer: RawAddress) = PlatformAbi.writePointer(this, pointer)

internal fun RawAddress.writeBoolean(value: Boolean) = PlatformAbi.writeInt8(this, if (value) 1 else 0)

internal fun RawAddress.writeUInt32(value: UInt) = PlatformAbi.writeInt32(this, value.toInt())

internal object RawObjectAbiSupport {
    inline fun nullableAbiResult(
        invoke: (RawAddress) -> Int,
    ): RawAddress? =
        acquireNativeScalarScratchFrame().use { frame ->
            val hResult = invoke(frame.pointer)
            WinRTPlatformApi.checkSucceededRaw(hResult)
            val pointer = frame.readPointer()
            return if (PlatformAbi.isNull(pointer)) null else pointer
        }

    inline fun lookupAbiResult(
        invoke: (RawAddress) -> Int,
    ): RawAddress? =
        lookupResult(invoke) { pointer ->
            pointer.takeUnless(PlatformAbi::isNull)
        }

    /**
     * Runs an ABI dictionary lookup and invokes [project] only when the key was found.
     *
     * [IMap.Lookup] and [IMapView.Lookup] report a missing key with E_BOUNDS, while a
     * successful lookup is allowed to return a null ABI value. Keeping the success callback
     * separate from the nullable ABI value preserves that distinction without allocating a
     * result wrapper on the hot path.
     */
    internal inline fun <T> lookupResult(
        invoke: (RawAddress) -> Int,
        project: (RawAddress) -> T,
    ): T? =
        acquireNativeScalarScratchFrame(clear = true).use { frame ->
            lookupResult(frame.pointer, invoke, project)
        }

    internal inline fun <T> lookupResult(
        resultOut: RawAddress,
        invoke: (RawAddress) -> Int,
        project: (RawAddress) -> T,
    ): T? {
        val hResult = invoke(resultOut)
        if (hResult == KnownHResults.E_BOUNDS.value) return null
        return lookupResult(hResult, PlatformAbi.readPointer(resultOut), project)
    }

    internal inline fun <T> lookupResult(
        hResult: Int,
        result: RawAddress,
        project: (RawAddress) -> T,
    ): T? = projectWinRTLookupResult(hResult, result, project)

    inline fun indexOfResult(
        invoke: (indexOut: RawAddress, foundOut: RawAddress) -> Int,
    ): Pair<Boolean, UInt> = indexOfResult(invoke) { found, index -> found to index }

    inline fun <R> indexOfResult(
        invoke: (indexOut: RawAddress, foundOut: RawAddress) -> Int,
        project: (Boolean, UInt) -> R,
    ): R =
        acquireNativeScalarScratchFrame().use { frame ->
            project(invokeIndexOf(frame.pointer, invoke), frame.readInt32().toUInt())
        }

    // A UInt32 index and the Boolean flag fit in a single eight-byte result slot.
    inline fun invokeIndexOf(
        indexOut: RawAddress,
        invoke: (indexOut: RawAddress, foundOut: RawAddress) -> Int,
    ): Boolean {
        val foundOut = PlatformAbi.slice(indexOut, 4, 1)
        WinRTPlatformApi.checkSucceededRaw(invoke(indexOut, foundOut))
        return PlatformAbi.readInt8(foundOut).toInt() != 0
    }

    // The count is a UInt32 next to a cleared span of owned COM pointers. Keep small
    // reads on the reentrant scratch stack without pinning large arrays to the thread.
    private const val MAX_POOLED_ITEMS_BYTES = 1024L

    inline fun objectGetManyResult(
        capacity: Int,
        crossinline invokeChecked: (itemsOut: RawAddress, countOut: RawAddress) -> Unit,
    ): List<IUnknownReference?> {
        require(capacity >= 0) { "capacity must be non-negative." }
        val layout = NativeAbiLayout.ADDRESS
        val bytes = capacity * layout.byteSize
        val size = bytes + Int.SIZE_BYTES
        val items: RawAddress
        val storage: AutoCloseable
        if (bytes <= MAX_POOLED_ITEMS_BYTES) {
            val frame = acquireNativeStructScratchFrame(size, layout.byteAlignment)
            storage = frame
            items = frame.pointer
        } else {
            val allocation = PlatformAbi.allocateBytesOwned(size, layout.byteAlignment)
            storage = allocation
            items = allocation.pointer
        }
        return storage.use {
            val count = PlatformAbi.slice(items, bytes, Int.SIZE_BYTES.toLong())
            var adopted: Array<IUnknownReference?>? = null
            try {
                invokeChecked(items, count)
                val actual = PlatformAbi.readInt32(count)
                check(actual in 0..capacity) { "GetMany returned ${actual.toUInt()} items for capacity $capacity" }
                if (actual == 0) return@use emptyList()
                // Record each adopted owner at its ABI index so a later failure can
                // still distinguish wrapped pointers from untouched output slots.
                val result = arrayOfNulls<IUnknownReference>(actual)
                adopted = result
                repeat(actual) { index ->
                    val pointer = PlatformAbi.readPointerAt(items, index)
                    if (!PlatformAbi.isNull(pointer)) result[index] = IUnknownReference(pointer.asRawComPtr())
                }
                result.asList()
            } catch (failure: Throwable) {
                releaseGetManyResults(failure, items, capacity, adopted)
            }
        }
    }

    private fun releaseGetManyResults(
        failure: Throwable, items: RawAddress, capacity: Int, adopted: Array<IUnknownReference?>?,
    ): Nothing {
        // A failed call may have filled only some slots and left count unset. The
        // wrapper owns each completed entry. Every remaining slot is still raw.
        for (index in capacity - 1 downTo 0) {
            failure.releaseInterfaceResult(PlatformAbi.readPointerAt(items, index), adopted?.getOrNull(index))
        }
        throw failure
    }
}

// Keep the original published signature for projections compiled before the missing-key sentinel.
@PublishedApi
internal inline fun <T> projectWinRTLookupResult(hResult: Int, result: RawAddress, project: (RawAddress) -> T): T? =
    projectWinRTLookupResult(hResult, result, project, null)

// Both packed and out-parameter map lookups distinguish a missing key from a successful null.
@PublishedApi
internal inline fun <T> projectWinRTLookupResult(
    hResult: Int,
    result: RawAddress,
    project: (RawAddress) -> T,
    absent: T?,
): T? =
    if (hResult == KnownHResults.E_BOUNDS.value) {
        absent
    } else {
        WinRTPlatformApi.checkSucceededRaw(hResult)
        project(result)
    }
