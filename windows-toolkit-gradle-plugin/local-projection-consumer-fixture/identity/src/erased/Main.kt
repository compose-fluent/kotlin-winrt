@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.consumer.identity

import io.github.composefluent.winrt.runtime.*
import windows.foundation.Uri

fun main() {
    RuntimeScope.initializeSingleThreaded().use {
        // No registry lookup or explicit Metadata initialization before the first result.
        val name = "Windows.Foundation.Uri"
        val result = ComWrappersSupport.createRcwForOwnedComObject(createUri(name))
        check(result is Uri)
        try {
            repeat(2) {
                val owned = result.nativeObject.acquireOwnedPointer().asRawAddress()
                check(ComWrappersSupport.createRcwForOwnedComObject(owned) === result)
                check(WinRTTypeRegistry.findByName(name)?.kClass == result::class)
                check(result.absoluteUri == "https://example.org/first")
            }
        } finally {
            result.nativeObject.close()
        }
        println("Erased Uri return and repeated owned alias passed")
    }
}
