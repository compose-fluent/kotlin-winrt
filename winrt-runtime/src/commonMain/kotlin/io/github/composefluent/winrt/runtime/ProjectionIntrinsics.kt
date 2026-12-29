package io.github.composefluent.winrt.runtime

/** The fixed runtime-owned subset of the shared projection call-site contract. */
@InternalWinRTApi
object WinRTProjectionIntrinsic {
    @WinRTProjectionCallSite
    fun getString(reference: ComObjectReference, slot: Int): String = TODO("Lowered while building winrt-runtime")

    @Suppress("NOTHING_TO_INLINE")
    @WinRTProjectionCallSite
    inline fun getBoolean(reference: ComObjectReference, slot: Int): Boolean = TODO("Lowered while building winrt-runtime")

    @WinRTProjectionCallSite(hResult = WinRTCallSiteHResultPolicy.IGNORE)
    fun getNoExceptionBoolean(reference: ComObjectReference, slot: Int): Boolean =
        TODO("Lowered while building winrt-runtime")

    // CsWinRT code_writers.h writes the default-interface call directly from the class member.
    // Inline this fixed scalar contract before Native GC-frame lowering; keep the same ABI call.
    @Suppress("NOTHING_TO_INLINE")
    @WinRTProjectionCallSite
    inline fun getInt32(reference: ComObjectReference, slot: Int): Int = TODO("Lowered while building winrt-runtime")

    @WinRTProjectionCallSite(returnAbiType = "kotlin.UInt")
    fun getUInt32(reference: ComObjectReference, slot: Int): UInt = TODO("Lowered while building winrt-runtime")

    @WinRTProjectionCallSite
    fun getInt64(reference: ComObjectReference, slot: Int): Long = TODO("Lowered while building winrt-runtime")

    @WinRTProjectionCallSite(returnAbiType = "kotlin.ULong")
    fun getUInt64(reference: ComObjectReference, slot: Int): ULong = TODO("Lowered while building winrt-runtime")

    @WinRTProjectionCallSite
    fun getFloat(reference: ComObjectReference, slot: Int): Float = TODO("Lowered while building winrt-runtime")

    @WinRTProjectionCallSite
    fun getDouble(reference: ComObjectReference, slot: Int): Double = TODO("Lowered while building winrt-runtime")

    @WinRTProjectionCallSite
    fun setString(reference: ComObjectReference, slot: Int, value: String): Unit =
        TODO("Lowered while building winrt-runtime")

    @Suppress("NOTHING_TO_INLINE")
    @WinRTProjectionCallSite
    inline fun setInt32(reference: ComObjectReference, slot: Int, value: Int): Unit =
        TODO("Lowered while building winrt-runtime")

    @WinRTProjectionCallSite
    fun setUInt32(
        reference: ComObjectReference,
        slot: Int,
        @WinRTProjectionParameter(abiType = "kotlin.UInt") value: UInt,
    ): Unit =
        TODO("Lowered while building winrt-runtime")

    @WinRTProjectionCallSite
    fun setInt64(reference: ComObjectReference, slot: Int, value: Long): Unit =
        TODO("Lowered while building winrt-runtime")

    @WinRTProjectionCallSite
    fun setUInt64(
        reference: ComObjectReference,
        slot: Int,
        @WinRTProjectionParameter(abiType = "kotlin.ULong") value: ULong,
    ): Unit =
        TODO("Lowered while building winrt-runtime")

    @Suppress("NOTHING_TO_INLINE")
    @WinRTProjectionCallSite
    inline fun invokeVoid(reference: ComObjectReference, slot: Int): Unit =
        TODO("Lowered while building winrt-runtime")

    @Suppress("NOTHING_TO_INLINE")
    @WinRTProjectionCallSite
    inline fun setBoolean(reference: ComObjectReference, slot: Int, value: Boolean): Unit =
        TODO("Lowered while building winrt-runtime")

    @WinRTProjectionCallSite
    fun setFloat(reference: ComObjectReference, slot: Int, value: Float): Unit =
        TODO("Lowered while building winrt-runtime")

    @WinRTProjectionCallSite
    fun setDouble(reference: ComObjectReference, slot: Int, value: Double): Unit =
        TODO("Lowered while building winrt-runtime")
}
