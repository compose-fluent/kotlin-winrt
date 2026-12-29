package io.github.composefluent.winrt.runtime

import kotlin.jvm.JvmInline
import kotlin.reflect.KClass

/**
 * Runtime projection surface corresponding to the `IReference<T>`, `IReferenceArray<T>`,
 * and `IPropertyValue` helper layer inside `.cswinrt/src/WinRT.Runtime/Projections/Nullable.cs`.
 *
 * The shared owner keeps the projection-facing API and `RawAddress` ABI surface in common code,
 * while the remaining value-classification and adapter tables stay behind target seams until the
 * broader `ValueBoxing` owner is fully migrated.
 */
@InternalWinRTApi
object WinRTReferenceProjection {
    /** BoxToUnmanaged<T> for a generated closed value (the CsWinRT struct constraint includes primitives). */
    @JvmInline
    value class StructArgument internal constructor(private val token: Long) : AutoCloseable {
        val abi: RawAddress get() = ReferenceArguments.pointer(token)
        override fun close() {
            ReferenceArguments.close(token)
        }
    }

    inline fun <reified T : Any> createStructArgument(value: T?, interfaceId: Guid): StructArgument =
        createKnownStructArgument(value, interfaceId, T::class)

    /** C++/WinRT reference<T> fixes the box shape once for a closed value type. */
    inline fun <reified T : Any> prepareStructArgument(interfaceId: Guid): WinRTReferenceArgumentFactory<T> =
        WinRTReferenceArgumentFactory(interfaceId, T::class)

    @PublishedApi
    internal fun <T : Any> createKnownStructArgument(value: T?, interfaceId: Guid, declaredType: KClass<T>): StructArgument =
        if (value == null) StructArgument(0L) else {
            val box = CompactValueBox.resolve(interfaceId, value, declaredType)
            if (box != null) ReferenceArguments.own(box.create(value))
            else {
                val host = createReferenceMarshalerHost(interfaceId, value, includePropertyValueInterface = true, declaredType = declaredType)
                ReferenceArguments.own(host.initialPrimaryReference(), host)
            }
        }

    /**
     * CsWinRT's UnboxToManaged<T>(value, iid) releases the queried IReference before
     * converting the transferred ABI value. Retain that ownership split while Native
     * batches QI/get_Value/Release; no NativePointerResult or intermediate QI frame.
     */
    internal inline fun <T> tryReadQueriedValue(
        pointer: RawAddress,
        interfaceId: Guid,
        sizeBytes: Long,
        alignmentBytes: Long,
        readValue: (RawAddress) -> T,
        disposeValue: (RawAddress) -> Unit,
    ): T? = acquireNativeStructScratchFrame(sizeBytes, alignmentBytes, clear = false).use { frame ->
        val resultOut = frame.pointer
        val result = readQueriedReferenceValue(pointer, interfaceId, resultOut)
        if (result and QUERIED_REFERENCE_VALUE_PRESENT == 0L) return null
        WinRTPlatformApi.checkSucceededRaw(result.toInt())
        try {
            readValue(resultOut)
        } finally {
            disposeValue(resultOut)
        }
    }

    fun createMarshaler(
        value: Any?,
        interfaceId: Guid,
    ): WinRTProjectionMarshaler? {
        if (value == null) {
            return null
        }
        if (!WinRTValueBoxing.isDirectReferenceValue(value, interfaceId)) {
            val typeHandle = ValueBoxingInterop.referenceTypeHandle(value, interfaceId)
            borrowedProjectionMarshaler(value, typeHandle)?.let { return it }
        }
        CompactValueBox.resolve(interfaceId, value)?.let { box ->
            val argument = ReferenceArguments.own(box.create(value))
            return try {
                WinRTProjectionMarshaler.owned(argument.abi, argument)
            } catch (failure: Throwable) {
                argument.close()
                throw failure
            }
        }
        // BoxToUnmanaged<T> exposes the closed IReference and its IPropertyValue sibling.
        // The input scope owns the host's baseline. A callee AddRef pins the value beyond close.
        val host = createReferenceMarshalerHost(interfaceId, value, includePropertyValueInterface = true)
        return try {
            WinRTProjectionMarshaler.owned(host.initialPrimaryReference(), host)
        } catch (failure: Throwable) {
            host.close()
            throw failure
        }
    }

    fun fromManaged(
        value: Any?,
        interfaceId: Guid,
    ): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else if (WinRTValueBoxing.isDirectReferenceValue(value, interfaceId)) {
            CompactValueBox.resolve(interfaceId, value)?.create(value) ?: createReferenceHost(interfaceId, value).detachReference(interfaceId)
        } else {
            acquireProjectedAbiOr(value, interfaceId, { ValueBoxingInterop.referenceTypeHandle(value, interfaceId) }) {
                CompactValueBox.resolve(interfaceId, value)?.create(value) ?: createReferenceHost(interfaceId, value).detachReference(interfaceId)
            }
        }

    /**
     * Reads an IReference<T> using its statically known ABI layout and value codec.
     * The caller retains ownership of [pointer]; [disposeValue] releases only the
     * ABI value returned by get_Value, including when [readValue] throws.
     *
     * Mirrors CsWinRT 3 WindowsRuntimeValueTypeMarshaller.UnboxToManaged<T>:
     * generated calls do not need the dynamic IID-to-value-adapter lookup.
     */
    inline fun <T> fromAbi(
        pointer: RawAddress,
        sizeBytes: Long,
        alignmentBytes: Long,
        readValue: (RawAddress) -> T,
        disposeValue: (RawAddress) -> Unit = {},
    ): T? {
        if (PlatformAbi.isNull(pointer)) return null
        return WinRTReferenceProjection.readValue(pointer, sizeBytes, alignmentBytes, readValue, disposeValue)
    }

    /**
     * Borrows an IReference whose value uses a primitive ABI carrier (1, 2, 4 or 8 bytes).
     * Generated metadata selects this shape; larger structs and outputs with ABI ownership
     * use [fromAbi]. The low bits contain the scalar's little-endian representation.
     */
    inline fun <T> fromScalarAbi(pointer: RawAddress, decode: (Long) -> T): T? =
        if (PlatformAbi.isNull(pointer)) null else decode(readReferenceScalarBits(pointer))

    /** Consumes one transferred box before decoding its ownership-free scalar value. */
    inline fun <T> fromOwnedScalarAbi(pointer: RawAddress, decode: (Long) -> T): T? =
        if (PlatformAbi.isNull(pointer)) null else decode(consumeReferenceScalarBits(pointer))

    @PublishedApi
    internal inline fun <T> readValue(
        pointer: RawAddress,
        sizeBytes: Long,
        alignmentBytes: Long,
        readValue: (RawAddress) -> T,
        disposeValue: (RawAddress) -> Unit,
    ): T =
        acquireNativeStructScratchFrame(
            sizeBytes = sizeBytes,
            alignmentBytes = alignmentBytes,
            // A successful get_Value initializes the entire value. Failed calls
            // do not transfer an output value to the caller.
            clear = false,
        ).use { frame ->
            val resultOut = frame.pointer
            val hr = ComVtableInvoker.invokeArgs(pointer.asRawComPtr(), 6, resultOut)
            WinRTPlatformApi.checkSucceededRaw(hr)
            try {
                readValue(resultOut)
            } finally {
                disposeValue(resultOut)
            }
        }

    fun fromAbi(
        pointer: RawAddress,
        interfaceId: Guid,
    ): Any? =
        if (PlatformAbi.isNull(pointer)) {
            null
        } else {
            ValueBoxingInterop.readReferenceValue(interfaceId, pointer)
        }
}

@InternalWinRTApi
object WinRTReferenceProjectionInterop {
    @Suppress("UNCHECKED_CAST")
    fun <T> getReferenceValue(
        reference: ComObjectReference,
        slot: Int,
        interfaceId: Guid,
    ): T {
        val owned = winRTReadOwnedInterfaceGetter(reference, slot)
        if (PlatformAbi.isNull(owned)) return null as T
        val result = ComWrappersSupport.withProjectionFailureCleanup(owned) {
            WinRTReferenceProjection.fromAbi(owned, interfaceId)
        }
        WinRTPlatformApi.releaseRaw(owned)
        return result as T
    }

    fun setReferenceValue(
        reference: ComObjectReference,
        slot: Int,
        value: Any?,
        interfaceId: Guid,
    ) {
        if (value == null) {
            val hr = reference.comPtr.withCallPointer { leasedPointer -> ComVtableInvoker.invokeArgs(
                instance = leasedPointer,
                slot = slot,
                arg0 = PlatformAbi.nullPointer,
            ) }
            HResult(hr).requireSuccess()
            return
        }

        // A property setter consumes this ABI pointer synchronously.  Keep the temporary CCW
        // alive for the call, but do not manufacture an owned ComObjectReference only to pass
        // the pointer across the same stack frame.  If the callee retains the argument it must
        // AddRef it, which keeps the host alive after the temporary baseline is released here.
        if (!WinRTValueBoxing.isDirectReferenceValue(value, interfaceId)) {
            WinRTBorrowedReferenceSupport.tryGetReference(value, interfaceId) {
                ValueBoxingInterop.referenceTypeHandle(value, interfaceId)
            }?.let { argument ->
                // CsWinRT WindowsRuntimeObjectReferenceValue borrows for a synchronous call.
                // Keep both leases until the HRESULT is consumed; the callee AddRefs if it retains the value.
                argument.comPtr.withCallPointer { input ->
                    reference.comPtr.withCallPointer { receiver ->
                        HResult(ComVtableInvoker.invokeArgs(receiver, slot, input)).requireSuccess()
                    }
                }
                return
            }
        }

        // WinUI dependency-property setters validate boxed values through
        // IPropertyValue, so use the full CsWinRT-compatible host shape here.
        val host = createReferenceMarshalerHost(
            interfaceId = interfaceId,
            value = value,
            includePropertyValueInterface = true,
        )
        try {
            val hr = reference.comPtr.withCallPointer { leasedPointer -> ComVtableInvoker.invokeArgs(
                instance = leasedPointer,
                slot = slot,
                arg0 = host.borrowCachedInterfacePointer(interfaceId),
            ) }
            HResult(hr).requireSuccess()
        } finally {
            host.close()
        }
    }
}

@InternalWinRTApi
object WinRTReferenceArrayProjection {
    fun createMarshaler(
        value: Any?,
        interfaceId: Guid,
    ): WinRTProjectionMarshaler? {
        if (value == null) {
            return null
        }
        return WinRTProjectionMarshaler.hosted(
            host = createReferenceArrayHost(interfaceId, value),
            interfaceId = interfaceId,
        )
    }

    fun fromManaged(
        value: Any?,
        interfaceId: Guid,
    ): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            createReferenceArrayHost(interfaceId, value).detachInitialReference(interfaceId)
        }

    fun fromAbi(
        pointer: RawAddress,
        interfaceId: Guid,
    ): Array<Any?>? =
        if (PlatformAbi.isNull(pointer)) {
            null
        } else {
            ValueBoxingInterop.readReferenceArrayValue(interfaceId, pointer)
    }
}


@InternalWinRTApi
object WinRTPropertyValueProjection {
    fun createMarshaler(value: Any?): WinRTProjectionMarshaler? =
        createOwnedPropertyValueHost(value)?.let { host ->
            // The value host's primary slot is IPropertyValue. Keep the ComPtr
            // and its cleanup registration without a second reference wrapper.
            host.projectOwnedPrimary { owner ->
                WinRTProjectionMarshaler.owned(host.initialPrimaryReference(), owner)
            }
        }

    // The ABI caller owns the initial reference. No Kotlin owner or additional AddRef escapes.
    fun fromManaged(value: Any?): RawAddress =
        createOwnedPropertyValueHost(value)?.initialPrimaryReference() ?: RawAddress.Null

    fun fromOwnedAbi(pointer: RawAddress): Any? =
        if (PlatformAbi.isNull(pointer)) {
            null
        } else {
            ValueBoxingInterop.readOwnedPropertyValue(pointer)
        }

    fun tryFromBorrowedAbi(pointer: RawAddress): Any? =
        if (PlatformAbi.isNull(pointer)) {
            null
        } else {
            ValueBoxingInterop.tryProjectBorrowedPropertyValue(pointer)
        }
}
