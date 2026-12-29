package io.github.composefluent.winrt.runtime

@InternalWinRTApi
sealed class ComAbiValueKind {
    data object Pointer : ComAbiValueKind()
    data object Int8 : ComAbiValueKind()
    data object Int16 : ComAbiValueKind()
    data object Int32 : ComAbiValueKind()
    data object Int64 : ComAbiValueKind()
    data object Float : ComAbiValueKind()
    data object Double : ComAbiValueKind()
    data class Struct(val layout: NativeAbiLayout) : ComAbiValueKind()
}
@InternalWinRTApi
data class ComMethodSignature(
    val explicitParameterKinds: List<ComAbiValueKind> = emptyList(),
    val resultKind: ComAbiValueKind = ComAbiValueKind.Int32,
) {
    companion object {
        fun of(
            vararg explicitParameterKinds: ComAbiValueKind,
        ): ComMethodSignature = ComMethodSignature(explicitParameterKinds.toList())
    }
}

@Suppress("NOTHING_TO_INLINE")
internal inline fun ComMethodSignature.callbackParameterKinds(): List<ComAbiValueKind> {
    val kinds = ArrayList<ComAbiValueKind>(1 + explicitParameterKinds.size)
    kinds.add(ComAbiValueKind.Pointer)
    kinds.addAll(explicitParameterKinds)
    return kinds
}

internal fun ComMethodSignature.supportsRawWordCallback(): Boolean =
    explicitParameterKinds.size <= 6 && explicitParameterKinds.none { it is ComAbiValueKind.Struct }

/** A closed HRESULT call. The caller supplies fresh writable ABI words matching the prepared signature. */
internal fun interface PreparedComMethodCall {
    fun invoke(instance: RawComPtr, slot: Int, words: LongArray): Int
}

internal expect fun prepareComMethodCall(signature: ComMethodSignature): PreparedComMethodCall
