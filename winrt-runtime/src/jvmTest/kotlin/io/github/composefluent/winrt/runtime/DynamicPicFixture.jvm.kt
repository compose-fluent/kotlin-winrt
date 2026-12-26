package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse

internal actual fun withDynamicProbe(test: ((Int, Long) -> Long) -> Unit) {
    val path = System.getProperty("kotlin.winrt.test.propertyPicFixture") ?: return
    Arena.ofConfined().use { arena ->
        val image = SymbolLookup.libraryLookup(Path.of(path), arena)
        val call = Linker.nativeLinker().downcallHandle(
            image.find("dynamic_probe").orElseThrow(), FunctionDescriptor.of(JAVA_LONG, JAVA_INT, JAVA_LONG),
        )
        test { op, outer -> call.invokeExact(op, outer) as Long }
    }
}

class MainImagePicTest {
    @Test
    fun executable_image_is_excluded() {
        if (!PlatformRuntime.isWindows) return
        Arena.ofConfined().use { arena ->
            val kernel = SymbolLookup.libraryLookup("kernel32", arena)
            val module = Linker.nativeLinker().downcallHandle(
                kernel.find("GetModuleHandleW").orElseThrow(), FunctionDescriptor.of(JAVA_LONG, JAVA_LONG),
            )
            val executable = module.invokeExact(0L) as Long
            check(executable != 0L)
            assertFalse(pinExternalInspectableTable(executable))
        }
    }
}
