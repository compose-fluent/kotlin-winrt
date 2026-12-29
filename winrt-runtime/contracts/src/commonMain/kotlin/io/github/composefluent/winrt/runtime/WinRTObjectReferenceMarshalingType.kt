package io.github.composefluent.winrt.runtime

/**
 * Threading classification of a known runtime class from WinMD MarshalingBehavior.
 * Mirrors CsWinRT 3 CreateObjectReferenceMarshalingType. Use Unknown for arbitrary
 * interface pointers; an interface IID alone does not establish the object's agility.
 * Generated activation and statically typed sealed-class returns supply this hint.
 * Arbitrary interface pointers and unknown runtime classes retain dynamic classification.
 */
@InternalWinRTApi
enum class WinRTObjectReferenceMarshalingType {
    Unknown,
    Agile,
    Standard,
}
