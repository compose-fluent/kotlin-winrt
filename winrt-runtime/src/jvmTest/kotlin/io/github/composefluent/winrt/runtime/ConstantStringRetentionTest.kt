package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ConstantStringRetentionTest {
    @Test
    fun duplicate_promotes_fast_pass_input_to_owned_string() {
        val symbols = SymbolLookup.libraryLookup("combase", Arena.global())
        val duplicate = Linker.nativeLinker().downcallHandle(symbols.find("WindowsDuplicateString").orElseThrow(),
            FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG))
        val text = "Retained\u0000input"
        val handle = cachedInputString(text, literal = true)
        assertNotEquals(RawAddress.Null, handle)
        acquireNativeScalarScratchFrame().use { out ->
            WinRTPlatformApi.checkSucceededRaw(duplicate.invokeExact(handle.value, out.pointer.value) as Int)
            val copy = out.readPointer()
            assertNotEquals(handle, copy)
            assertEquals(text, consumeOwnedHString(copy))
        }
        assertEquals(text, NativeStringMarshaller.fromAbi(handle))
    }
}
