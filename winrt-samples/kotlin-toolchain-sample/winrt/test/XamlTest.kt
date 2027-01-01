package io.github.composefluent.winrt.toolchain

import java.nio.file.Files
import kotlin.io.path.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class XamlTest {
    @Test
    fun selectsCompilerHost() {
        assertEquals("win-arm64", resolveHost("auto", "aarch64"))
        assertEquals("win-arm64", resolveHost("auto", "ARM64"))
        assertEquals("win-x64", resolveHost("auto", "amd64"))
        assertEquals("win-x64", resolveHost("win-x64", "arm64"))
        assertFailsWith<IllegalStateException> { resolveHost("win-x86") }
    }

    @Test
    @OptIn(ExperimentalPathApi::class)
    fun removingMarkupClearsGeneratedOutputsWithoutResolvingTools() {
        val work = Files.createTempDirectory("xaml-empty-")
        try {
            val plans = work.resolve("plans").createDirectories()
            val resources = work.resolve("resources").createDirectories()
            val index = plans.resolve("declarations.json").createFile()
            val xbf = resources.resolve("Palette.xbf").createFile()
            compileXaml(work.resolve("Windows.winmd"), work.resolve("src").createDirectories(),
                null, null, "auto", null, null, null, resources, plans)
            assertFalse(index.exists())
            assertFalse(xbf.exists())
        } finally {
            work.deleteRecursively()
        }
    }
}
