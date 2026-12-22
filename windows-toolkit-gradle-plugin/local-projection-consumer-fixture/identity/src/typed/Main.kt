@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.consumer.identity

import io.github.composefluent.winrt.runtime.*
import windows.foundation.Uri

fun main() {
    RuntimeScope.initializeSingleThreaded().use {
        val type = checkNotNull(WinRTTypeRegistry.findByClass(Uri::class))
        val name = type.projectedTypeName
        val handle = WinRTTypeHandle(name, Guid("9E365E57-48B2-4160-956F-C7385120BBFC"))
        IUnknownReference(createUri(name).asRawComPtr()).use { source ->
            val initial = ComWrappersSupport.createRcwForComObject(source.pointer.asRawAddress(), handle)
            check(initial is Uri)
            try {
                val result = checkNotNull(initial.combineUri("/second"))
                try {
                    repeat(2) {
                        check(result.absoluteUri == "https://example.org/second")
                        val borrowed = result.nativeObject.pointer.asRawAddress()
                        check(ComWrappersSupport.createRcwForComObject(borrowed, handle) === result)
                    }
                } finally {
                    result.nativeObject.close()
                }
            } finally {
                initial.nativeObject.close()
            }
        }
        println("Typed Uri return and repeated borrowed alias passed")
    }
}
