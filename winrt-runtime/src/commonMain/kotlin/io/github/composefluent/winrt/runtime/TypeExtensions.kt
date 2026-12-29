package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

/**
 * Shared registry-backed type-descriptor helpers corresponding to `.cswinrt/src/WinRT.Runtime/TypeExtensions.cs`.
 */
object TypeExtensions {
    @WinRTProjectionLookup
    fun findHelperType(
        type: KClass<*>,
        throwIfMissing: Boolean = true,
    ): KClass<*>? {
        val descriptor = type.registeredWinRTType()
        val helper = if (descriptor?.isExceptionType == true) {
            Projections.findCustomHelperTypeMapping(Exception::class)
        } else {
            descriptor?.helperType ?: Projections.findCustomHelperTypeMapping(type)
        }

        if (helper == null && throwIfMissing) {
            throw IllegalStateException("Target type is not a projected type: ${type.typeDisplayName()}.")
        }

        return helper
    }

    @WinRTProjectionLookup
    fun getHelperType(
        type: KClass<*>,
    ): KClass<*> =
        findHelperType(type, throwIfMissing = true)
            ?: error("Unreachable: helper type lookup must either return a type or throw.")

    @WinRTProjectionLookup
    fun getGuidType(
        type: KClass<*>,
    ): KClass<*> = findHelperType(type, throwIfMissing = false) ?: type

    @WinRTProjectionLookup
    fun findVftblType(
        helperType: KClass<*>,
    ): KClass<*>? = helperType.registeredWinRTType()?.vftblType

    @WinRTProjectionLookup
    fun isDelegate(
        type: KClass<*>,
    ): Boolean = type.registeredWinRTType()?.isDelegate == true
}
