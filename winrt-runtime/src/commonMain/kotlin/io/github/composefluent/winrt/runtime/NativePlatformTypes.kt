package io.github.composefluent.winrt.runtime

import kotlin.jvm.JvmInline

@JvmInline
@InternalWinRTApi
value class RawAddress(
    val value: Long,
) {
    /** Reinterprets this address as a COM interface address; does not acquire a reference. */
    fun asRawComPtr(): RawComPtr = RawComPtr(value)

    companion object {
        // ABI null is a zero bit pattern, like CsWinRT's native pointers. A stored
        // value makes Kotlin/Native guard *every* RawAddress construction with
        // class initialization; a computed constant needs no initialized state.
        val Null: RawAddress get() = RawAddress(0L)
    }
}

@JvmInline
@InternalWinRTApi
value class RawComPtr(
    val value: Long,
) {
    /** Exposes the interface address without changing COM ownership. */
    fun asRawAddress(): RawAddress = RawAddress(value)

    companion object {
        // Keep pointer construction independent of companion initialization.
        val Null: RawComPtr get() = RawComPtr(0L)
    }
}

enum class ApartmentType {
    SingleThreaded,
    MultiThreaded,
}

internal val ApartmentType.coInitializeFlags: Int
    get() = when (this) {
        ApartmentType.SingleThreaded -> 0x2
        ApartmentType.MultiThreaded -> 0x0
    }

internal val ApartmentType.roInitializeType: Int
    get() = when (this) {
        ApartmentType.SingleThreaded -> 0
        ApartmentType.MultiThreaded -> 1
    }

@InternalWinRTApi
data class NativePointerResult(
    val hResultValue: Int,
    val pointer: RawAddress,
) {
    val isSuccess: Boolean
        get() = hResultValue >= 0 && !PlatformAbi.isNull(pointer)
}
