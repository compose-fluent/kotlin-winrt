@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.consumer.identity

import io.github.composefluent.winrt.runtime.*
import windows.foundation.Uri

fun main() {
    RuntimeScope.initializeSingleThreaded().use {
        val uri = Uri("https://example.org/first")
        try {
            repeat(2) { check(uri.absoluteUri == "https://example.org/first") }
        } finally {
            uri.nativeObject.close()
        }
        println("Uri activation and repeated primary getter passed")
    }
}
