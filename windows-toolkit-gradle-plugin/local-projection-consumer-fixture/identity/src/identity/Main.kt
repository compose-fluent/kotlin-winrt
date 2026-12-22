package io.github.composefluent.winrt.consumer.identity

import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTTypeRegistry
import windows.foundation.Uri

fun main() {
    RuntimeScope.initializeSingleThreaded().use {
        // Read the name from the registry. A full WinMD string literal is
        // deliberately treated as dynamic member demand by the compiler.
        val type = checkNotNull(WinRTTypeRegistry.findByClass(Uri::class))
        check(type.projectedTypeName.endsWith(".Uri"))
        val default = checkNotNull(type.defaultInterface)
        repeat(2) {
            check(WinRTTypeRegistry.findByName(type.projectedTypeName)?.kClass == Uri::class)
            val contract = checkNotNull(WinRTTypeRegistry.findByClass(default))
            check(contract.iid != null)
            check(WinRTTypeRegistry.findByName(contract.projectedTypeName)?.kClass == default)
        }
        println("Uri and its default interface survived identity-only linking")
    }
}
