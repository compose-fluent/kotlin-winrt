package io.github.composefluent.winrt.compiler.callsites

/**
 * Portable facts about a single checked, ABI-owned result. The generator proves the receiver
 * and slot from WinMD. The compiler must independently prove the exact dispatch and the use.
 * Neither proof alone authorizes skipping the ordinary projected Kotlin body.
 */
sealed class OwnedProjectionResult(val slot: Int) {
    class Delegate(slot: Int) : OwnedProjectionResult(slot)
    class Vector(slot: Int, val view: Boolean, val readerProvider: String) : OwnedProjectionResult(slot)
    class Action(slot: Int) : OwnedProjectionResult(slot)

    enum class Use { CompareNull, Discard, InvokeDelegate, ReadSize, Await }

    fun supports(use: Use, native: Boolean): Boolean = when (this) {
        is Delegate -> use == Use.CompareNull || native && (use == Use.Discard || use == Use.InvokeDelegate)
        is Vector -> native && use == Use.ReadSize
        is Action -> native && use == Use.Await
    }

    companion object {
        // IUnknown and IInspectable occupy the first six slots.
        fun checkedSlot(slot: Int?): Int? = slot?.takeIf { it >= 6 }
    }
}
