package io.github.composefluent.winrt.runtime

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class ActivationFactoryJvmTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder.builder().assureDeletion().build()

    @Test
    fun jvm_module_path_prefers_runtime_assets_root_property() {
        val root = temporaryFolder.root.toPath()
        val asset = root.resolve("SimpleMathComponent.dll")
        Files.write(asset, byteArrayOf(0))
        withSystemProperty(WinRTRuntimeAssets.runtimeAssetsRootPropertyName, root.toString()) {
            assertEquals(asset.toString(), WinRTPlatformApi.resolveModulePathRaw(asset.fileName.toString()))
        }
    }

    @Test
    fun jvm_module_path_uses_working_directory_runtime_assets() {
        val workingDirectory = temporaryFolder.root.toPath()
        val assetsRoot = workingDirectory.resolve(WinRTRuntimeAssets.runtimeAssetsDirectoryName)
        Files.createDirectories(assetsRoot)
        val asset = assetsRoot.resolve("SimpleMathComponent.dll")
        Files.write(asset, byteArrayOf(0))
        withSystemProperty("user.dir", workingDirectory.toString()) {
            withSystemProperty(WinRTRuntimeAssets.runtimeAssetsRootPropertyName, null) {
                assertEquals(asset.toString(), WinRTPlatformApi.resolveModulePathRaw(asset.fileName.toString()))
            }
        }
    }
}

private fun withSystemProperty(
    name: String,
    value: String?,
    block: () -> Unit,
) {
    val previous = System.getProperty(name)
    try {
        if (value == null) {
            System.clearProperty(name)
        } else {
            System.setProperty(name, value)
        }
        block()
    } finally {
        if (previous == null) {
            System.clearProperty(name)
        } else {
            System.setProperty(name, previous)
        }
    }
}
