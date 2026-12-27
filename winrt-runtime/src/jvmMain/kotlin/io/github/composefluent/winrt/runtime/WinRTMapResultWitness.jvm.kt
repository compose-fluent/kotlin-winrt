package io.github.composefluent.winrt.runtime

private val builtInKClassJavaClass: Class<*> = (Any::class as Any).javaClass
internal actual fun isBuiltInKClass(type: kotlin.reflect.KClass<*>) = (type as Any).javaClass === builtInKClassJavaClass

private val witnessSlot = ThreadLocal.withInitial(::WinRTMapResultWitness)
internal actual fun threadMapResultWitness(): WinRTMapResultWitness = witnessSlot.get()
