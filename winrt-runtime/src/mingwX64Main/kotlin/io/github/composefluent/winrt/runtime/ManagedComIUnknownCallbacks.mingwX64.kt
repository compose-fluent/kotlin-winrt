@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_full_ccw_iunknown_entries
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_full_ccw_base_trust_entry
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_full_ccw_pointer_entry
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.get
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction

internal actual fun platformManagedComBaseTrustEntry(): RawAddress = RawAddress(kotlin_winrt_full_ccw_base_trust_entry())

internal actual fun platformManagedComPointerMethodEntry(index: Int, signature: ComMethodSignature): RawAddress {
    val parameters = signature.explicitParameterKinds
    if (signature.resultKind != ComAbiValueKind.Int32 || parameters.size !in 1..2 ||
        parameters.any { it != ComAbiValueKind.Pointer }) return RawAddress.Null
    return RawAddress(kotlin_winrt_full_ccw_pointer_entry(index, parameters.size, staticCFunction(::invokePointerMethod).rawValue.toLong()))
}

private fun invokePointerMethod(index: Int, self: COpaquePointer?, first: COpaquePointer?, second: COpaquePointer?): Int =
    try {
        WinRTInspectableComObject.invokeRawMethod(index, self.rawValue.toLong(), first.rawValue.toLong(), second.rawValue.toLong(), 0, 0, 0, 0)
    } catch (error: Throwable) {
        platformSetErrorInfo(error)
        platformHResultFromThrowable(error).value
    }

/**
 * Process-lifetime Windows x64 entry points for the fixed IUnknown prefix.
 * Install the managed transitions before the shared vtable publishes any entry.
 */
internal object Win64ManagedComIUnknownCallbacks {
    private val entries = kotlin_winrt_full_ccw_iunknown_entries(
        staticCFunction(::nativeInspectableQueryInterfaceFallback).rawValue.toLong(),
        staticCFunction(::nativeInspectableAddRefFallback).rawValue.toLong(),
        staticCFunction(::nativeInspectableReleaseFallback).rawValue.toLong(),
    )
    val queryInterface = RawAddress(readNativeWord(entries + IUnknownVftblSlots.QueryInterface * Long.SIZE_BYTES))
    val addRef = RawAddress(readNativeWord(entries + IUnknownVftblSlots.AddRef * Long.SIZE_BYTES))
    val release = RawAddress(readNativeWord(entries + IUnknownVftblSlots.Release * Long.SIZE_BYTES))
}

private fun nativeInspectableQueryInterfaceFallback(
    thisPointer: COpaquePointer?,
    interfaceIdPointer: COpaquePointer?,
    resultPointer: COpaquePointer?,
): Int {
    if (interfaceIdPointer == null) {
        return WinRTInspectableComObject.invokeQueryInterfaceCallback(
            thisPointer = thisPointer.asRawAddress(),
            interfaceIdPointer = RawAddress.Null,
            resultPointer = resultPointer.asRawAddress(),
        )
    }
    val interfaceIdWords = interfaceIdPointer.reinterpret<LongVar>()
    return WinRTInspectableComObject.invokeQueryInterfaceCallbackByAbiWords(
        thisPointer = thisPointer.asRawAddress(),
        interfaceIdLowBits = interfaceIdWords[0],
        interfaceIdHighBits = interfaceIdWords[1],
        resultPointer = resultPointer.asRawAddress(),
    )
}

private fun nativeInspectableAddRefFallback(thisPointer: COpaquePointer?): Int =
    WinRTInspectableComObject.invokeAddRefCallback(thisPointer.asRawAddress())

private fun nativeInspectableReleaseFallback(thisPointer: COpaquePointer?): Int =
    WinRTInspectableComObject.invokeReleaseCallback(thisPointer.asRawAddress())
