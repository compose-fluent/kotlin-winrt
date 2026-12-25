package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals

class OwnedHStringJvmTest {
    @Test
    fun owned_strings_copy_exact_utf16_lengths_before_thread_local_reuse() {
        if (!PlatformRuntime.isWindows) return
        val samples = listOf("", "ASCII", "中文Ωé", "🪐🚀", "a\u0000b\u0000", "界🚀".repeat(1025), "x".repeat(20000))
        repeat(8) {
            for (sample in samples) {
                val handle = createOwnedHString(sample)
                if (sample.isEmpty()) assertEquals(RawAddress.Null, handle)
                assertEquals("next", consumeOwnedHString(createOwnedHString("next")))
                assertEquals(sample, consumeOwnedHString(handle))
            }
        }
    }
}
