package io.github.composefluent.windows.toolkit.gradle

import org.gradle.testkit.runner.GradleRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class WinAppCliTaskTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun standalone_commands_bundle_and_azure_signing_use_the_configured_cli_and_preserve_artifacts_on_failure() {
        assumeTrue(isWindowsHost())
        val root = folder.root.toPath()
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = 'command-fixture'")
        Files.writeString(root.resolve("gradle.properties"), "org.gradle.jvmargs=-Xmx384m -XX:TieredStopAtLevel=1\norg.gradle.workers.max=1")
        Files.writeString(root.resolve("build.gradle"), """
            plugins { id 'io.github.compose-fluent.windows-toolkit' }
            windows {
                winAppCliExecutable = file('winapp fixture.cmd').absolutePath
                application {
                    signPackage = true
                    azureSigningMetadataFile = layout.projectDirectory.file('signing metadata.json')
                }
            }
            tasks.named('bundleWinAppPackages') {
                layoutDirectories.from('x64 layout', 'arm64 layout')
            }
        """.trimIndent())
        Files.writeString(root.resolve("winapp fixture.cmd"), """
            @echo off
            if /I "%~1"=="--version" (
              echo ${WinAppCliDefaults.VERSION}
              exit /b 0
            )
            >>"%~dp0calls.log" echo %*
            if /I "%~1"=="ui" echo app=[%~4]
            if /I "%~1"=="pack" >"%~5" echo bundle
            if /I "%~1"=="az-sign" (
              if not exist "%~4" exit /b 24
              >>"%~2" echo signed
            )
            if exist "%~dp0fail-%~1.flag" (
              if /I "%~1"=="pack" >"%~5" echo partial
              if /I "%~1"=="az-sign" >>"%~2" echo partial
              exit /b 23
            )
            exit /b 0
        """.trimIndent())
        val firstLayout = Files.createDirectory(root.resolve("x64 layout"))
        val secondLayout = Files.createDirectory(root.resolve("arm64 layout"))
        Files.writeString(root.resolve("signing metadata.json"), "{}")
        fun run(vararg args: String) = GradleRunner.create().withProjectDir(folder.root).withPluginClasspath()
            .withArguments(args.toList() + listOf("--offline", "--configuration-cache", "--stacktrace"))
        val uiArgs = "--args=ui inspect --app \"My App\" --json"
        val ui = run("winApp", uiArgs).build()
        assertTrue(ui.output, ui.output.contains("app=[My App]"))
        val repeat = run("winApp", uiArgs).build()
        assertTrue(repeat.output, repeat.output.contains("Reusing configuration cache"))
        run("winAppSandbox", "--action=push", "--local=x64 layout", "--guest=test inputs",
            "--expect-sandbox=3d402def-44ed-48cc-8748-af3d885f7169").build()
        run("winAppSandbox", "--action=pull", "--guest=results", "--local=downloaded logs").build()
        run("winAppSandbox", "--action=record", "--local=trace.mp4", "--seconds=2").build()
        val sandbox = Files.readAllLines(root.resolve("calls.log")).filter { it.startsWith("target ") }
        assertTrue(sandbox[0], listOf("push sandbox", firstLayout.toString(), "test inputs", "--expect-sandbox").all(sandbox[0]::contains))
        assertTrue(sandbox[1], sandbox[1].contains("pull sandbox results") && sandbox[1].contains(root.resolve("downloaded logs").toString()))
        assertTrue(sandbox[2], sandbox[2].contains("record sandbox") && sandbox[2].contains("--duration-sec 2"))
        val layouts = "--layouts=\"x64 layout\" \"arm64 layout\""
        run("bundleWinAppPackages", layouts, "--self-contained", "signWinAppBundle").build()
        val bundle = root.resolve("build/kotlin-winrt/packages/command-fixture.msixbundle")
        val signed = root.resolve("build/kotlin-winrt/packages/command-fixture-signed.msixbundle")
        assertEquals("bundle", Files.readString(bundle).trim())
        assertEquals(listOf("bundle", "signed"), Files.readAllLines(signed))
        val calls = Files.readAllLines(root.resolve("calls.log"))
        assertFalse(calls.first().contains("--quiet"))
        val pack = calls.single { it.startsWith("pack ") }
        for (argument in listOf(firstLayout.toString(), secondLayout.toString(), "--skip-pri", "--no-sign", "--self-contained")) {
            assertTrue(pack, pack.contains(argument))
        }
        assertTrue(calls.single { it.startsWith("az-sign ") }.contains("--metadata-file"))

        Files.createFile(root.resolve("fail-az-sign.flag"))
        val signingFailure = run("signWinAppBundle", "--rerun-tasks").buildAndFail()
        assertTrue(signingFailure.output, signingFailure.output.contains("23"))
        Files.createFile(root.resolve("fail-pack.flag"))
        val packagingFailure = run("bundleWinAppPackages", layouts, "--rerun-tasks").buildAndFail()
        assertTrue(packagingFailure.output, packagingFailure.output.contains("23"))
        assertEquals("bundle", Files.readString(bundle).trim())
        assertEquals(listOf("bundle", "signed"), Files.readAllLines(signed))
    }
}
