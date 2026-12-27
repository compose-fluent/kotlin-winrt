package io.github.composefluent.winrt.runtime

private val builtInKClassType = (Any::class)::class
internal actual fun isBuiltInKClass(type: kotlin.reflect.KClass<*>) = type::class == builtInKClassType

@kotlin.native.concurrent.ThreadLocal
private val witnessSlot = WinRTMapResultWitness()
internal actual fun threadMapResultWitness(): WinRTMapResultWitness = witnessSlot
