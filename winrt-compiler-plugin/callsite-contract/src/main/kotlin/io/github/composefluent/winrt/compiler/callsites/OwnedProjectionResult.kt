package io.github.composefluent.winrt.compiler.callsites

/**
 * Portable facts about a single checked, ABI-owned result. The generator proves the receiver
 * and slot from WinMD. The compiler must independently prove the exact dispatch and the use.
 * Neither proof alone authorizes skipping the ordinary projected Kotlin body.
 */
sealed class OwnedProjectionResult(val slot: Int) {
    class Delegate(slot: Int) : OwnedProjectionResult(slot)
    class Vector(slot: Int, val view: Boolean, val readerProvider: String) : OwnedProjectionResult(slot)
    /** Only a checked primary slot with a proven Win64 call shape can be read without a wrapper. */
    open class Async internal constructor(slot: Int, val input: Scalar?, val output: Scalar?) : OwnedProjectionResult(slot)

    /** Keep the original parameterless action constructor available to existing compiler clients. */
    class Action(slot: Int) : Async(slot, null, null)

    enum class Scalar(val signature: String, val kotlinName: String) {
        Boolean("b1", "kotlin.Boolean"), Char16("c2", "kotlin.Char"),
        Int8("i1", "kotlin.Byte"), UInt8("u1", "kotlin.UByte"),
        Int16("i2", "kotlin.Short"), UInt16("u2", "kotlin.UShort"),
        Int32("i4", "kotlin.Int"), UInt32("u4", "kotlin.UInt"),
        Int64("i8", "kotlin.Long"), UInt64("u8", "kotlin.ULong"),
        Float32("f4", "kotlin.Float"), Float64("f8", "kotlin.Double");

        companion object {
            fun fromSignature(signature: String): Scalar? = entries.firstOrNull { it.signature == signature }
        }
    }

    enum class Use { CompareNull, Discard, InvokeDelegate, ReadSize, Await }

    fun supports(use: Use, native: Boolean): Boolean = when (this) {
        is Delegate -> use == Use.CompareNull || native && (use == Use.Discard || use == Use.InvokeDelegate)
        is Vector -> native && use == Use.ReadSize
        is Async -> native && use == Use.Await
    }

    companion object {
        fun async(slot: Int?, input: String, output: String): Async? {
            val checked = checkedSlot(slot) ?: return null
            val argument = if (input.isEmpty()) null else Scalar.fromSignature(input) ?: return null
            val result = if (output.isEmpty()) null else Scalar.fromSignature(output) ?: return null
            if (argument != null && argument != Scalar.Int32 && argument != Scalar.UInt32) return null
            return if (argument == null && result == null) Action(checked) else Async(checked, argument, result)
        }

        // IUnknown and IInspectable occupy the first six slots.
        fun checkedSlot(slot: Int?): Int? = slot?.takeIf { it >= 6 }
    }
}
