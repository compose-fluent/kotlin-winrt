package io.github.composefluent.windows.toolkit.gradle

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class WinAppSdkToolsTest {
    @Test
    fun makepri_uses_the_restored_workspace_and_nuget_cache() {
        assumeTrue(isWindowsHost())
        val project = ProjectBuilder.builder().build()
        val root = project.projectDir.toPath()
        val tools = project.objects.newInstance(WinAppSdkTools::class.java)
        val log = createCliFixture(root, tools, "makepri")
        val makePri = checkNotNull(MakePriRunner.resolve(tools, "", "", "win-x64", emptyList(), project.logger))

        assertTrue(makePri.run(listOf("new", "/in", "Contoso.App"), root, "generate PRI"))
        assertTrue(makePri.run(listOf("dump", "/dt", "detailed"), root, "dump PRI"))

        assertEquals(
            listOf(
                root.resolve("workspace").toString(),
                root.resolve("nuget packages").toString(),
                "tool makepri new /in Contoso.App --quiet",
                root.resolve("workspace").toString(),
                root.resolve("nuget packages").toString(),
                "tool makepri dump /dt detailed --quiet",
            ),
            Files.readAllLines(log),
        )
    }

    @Test
    fun sign_uses_winapp_for_pfx_and_preserves_signtool_options_for_the_certificate_store() {
        assumeTrue(isWindowsHost())
        val project = ProjectBuilder.builder().build()
        val root = project.projectDir.toPath()
        val source = root.resolve("unsigned.msix")
        ZipOutputStream(Files.newOutputStream(source)).use { zip ->
            zip.putNextEntry(ZipEntry("AppxBlockMap.xml"))
            zip.write("""<BlockMap HashMethod="http://www.w3.org/2001/04/xmlenc#sha256"/>""".toByteArray())
        }
        val target = root.resolve("signed.msix")
        val certificate = root.resolve("dev certificate.pfx")
        Files.writeString(certificate, "test PFX")
        val task = project.tasks.register("signApp", SignWinAppPackageTask::class.java) {
            it.inputPackageFile.set(source.toFile())
            it.outputFile.set(target.toFile())
            it.signPackage.set(true)
            it.runtimeIdentifier.set("win-x64")
            it.signingCertificateFile.set(certificate.toFile())
            it.signingCertificatePassword.set("fixture-password")
            it.signingTimestampUrl.set("https://timestamp.example.test")
        }.get()
        val log = createCliFixture(root, task.winAppSdkTools, "signtool")

        task.sign()
        assertTrue(Files.isRegularFile(target))
        val pfxInvocation = Files.readAllLines(log).last()
        assertTrue(pfxInvocation.startsWith("sign "))
        assertTrue(pfxInvocation.contains("dev certificate.pfx"))
        assertTrue(pfxInvocation.contains("--timestamp https://timestamp.example.test"))

        task.outputFile.set(root.resolve("failed.msix").toFile())
        val failure = assertThrows(GradleException::class.java) { task.sign() }
        assertTrue(failure.message.orEmpty().contains("<redacted>"))
        assertFalse(failure.message.orEmpty().contains("fixture-password"))
        assertFalse(Files.exists(root.resolve("failed.msix")))
        Files.writeString(root.resolve("failed.msix"), "previous signed package")
        assertThrows(GradleException::class.java) { task.sign() }
        assertEquals("previous signed package", Files.readString(root.resolve("failed.msix")))

        task.outputFile.set(target.toFile())
        task.signingCertificateFile.unset()
        task.signingCertificateThumbprint.set("123456")
        task.signingHashAlgorithm.set("SHA512")
        task.sign()
        val storeInvocation = Files.readAllLines(log).last()
        assertTrue(storeInvocation.startsWith("tool signtool sign /fd SHA512 "))
        assertTrue(storeInvocation.contains("/tr https://timestamp.example.test /td SHA512 /sha1 123456"))
        assertTrue(Files.isRegularFile(target))
    }

    private fun createCliFixture(root: Path, tools: WinAppSdkTools, toolName: String): Path {
        val workspace = root.resolve("workspace")
        val lock = workspace.resolve(".winapp/winmds.lock.json")
        val nugetCache = root.resolve("nuget packages")
        val packageName = "Microsoft.Windows.SDK.BuildTools"
        val version = WinAppConfigurationDefaults.WINDOWS_SDK_TOOLS_VERSION
        val architecture = winAppCliHostRuntimeIdentifier().removePrefix("win-")
        val tool = nugetCache.resolve("${packageName.lowercase()}/$version/bin/10.0.26100.0/$architecture/$toolName.exe")
        Files.createDirectories(tool.parent)
        Files.createFile(tool)
        Files.createDirectories(lock.parent)
        Files.writeString(workspace.resolve("winapp.yaml"), renderWinAppConfiguration(listOf(WinAppPackagePin(packageName, version))))
        Files.writeString(lock, buildJsonObject {
            put("schema", WinAppRestoreLockfileReader.SUPPORTED_SCHEMA)
            put("nuget_cache_dir", nugetCache.toString())
            put("packages", buildJsonArray {
                add(buildJsonObject {
                    put("name", packageName)
                    put("version", version)
                    put("winmds", buildJsonArray {})
                })
            })
        }.toString())
        val cli = root.resolve("winapp.cmd")
        val log = root.resolve("winapp.log")
        Files.writeString(cli, """
            @echo off
            if /I "%~1"=="--version" (
              echo ${WinAppCliDefaults.VERSION}
              exit /b 0
            )
            >>"%~dp0winapp.log" echo %CD%
            >>"%~dp0winapp.log" echo %NUGET_PACKAGES%
            >>"%~dp0winapp.log" echo %*
            if /I "%~nx2"=="failed.msix" (
              echo could not sign: %*
              exit /b 1
            )
            exit /b 0
        """.trimIndent())
        tools.executable.set(cli.toString())
        tools.restoreLockFiles.from(lock.toFile())
        tools.cliCacheDirectory.set(root.resolve("cli-cache").toFile())
        tools.offline.set(true)
        return log
    }
}
