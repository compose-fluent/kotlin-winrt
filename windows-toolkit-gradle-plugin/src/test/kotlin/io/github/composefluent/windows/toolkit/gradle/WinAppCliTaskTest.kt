package io.github.composefluent.windows.toolkit.gradle

import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.GradleRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class WinAppCliTaskTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun azure_requires_one_complete_identity() {
        val task = ProjectBuilder.builder().build().tasks.create("sign", SignWinAppPackageTask::class.java)
        fun invalid() = assertThrows(IllegalArgumentException::class.java) { task.azureSigningArguments() }
        assertEquals(null, task.azureSigningArguments())
        task.azureConfigured.set(true)
        invalid()
        task.azureSubscription.set("subscription")
        task.azureResourceGroup.set("group")
        task.azureAccount.set("account")
        invalid()
        task.azureProfile.set(" ")
        invalid()
        task.azureProfile.set("profile")
        assertEquals(listOf("--subscription", "subscription", "--resource-group", "group",
            "--account", "account", "--profile", "profile"), task.azureSigningArguments())
        task.signingCertificatePassword.set("password")
        invalid()
        task.signingCertificatePassword.set("")
        task.signingCertificateThumbprint.set("ABC")
        invalid()
        task.signingCertificateThumbprint.set("")
        task.signingCertificateFile.fileValue(folder.newFile("test.pfx"))
        invalid()
        task.signingCertificateFile.unset()
        task.azureSigningMetadataFile.fileValue(folder.newFile("metadata.json"))
        invalid()
    }

    @Test
    fun named_variant_inherits_azure_metadata_and_rejects_a_local_pfx() {
        val project = ProjectBuilder.builder().build()
        val options = project.objects.newInstance(WinAppConfiguration::class.java, project)
        val variant = options.variants.create("release")
        val task = project.tasks.create("sign", SignWinAppPackageTask::class.java)
        task.configureSigning(variant)
        val file = folder.newFile("signing metadata.json")
        options.azureSigning { it.metadataFile.fileValue(file) }
        assertEquals(listOf("--metadata-file", file.absolutePath), task.azureSigningArguments())
        variant.signingCertificateFile.fileValue(folder.newFile("release.pfx"))
        assertThrows(IllegalArgumentException::class.java) { task.azureSigningArguments() }
    }

    @Test
    fun unregister_uses_configured_manifest_paths_and_legacy_layouts_without_running_producers() {
        assumeTrue(isWindowsHost())
        val root = folder.root.toPath()
        Files.writeString(root.resolve("settings.gradle.kts"), "rootProject.name = \"unregister-fixture\"")
        Files.writeString(root.resolve("gradle.properties"), "org.gradle.jvmargs=-Xmx512m -XX:TieredStopAtLevel=1\norg.gradle.workers.max=1")
        Files.writeString(root.resolve("build.gradle.kts"), """
            import io.github.composefluent.windows.toolkit.gradle.PrepareWinAppDebugIdentityTask
            import io.github.composefluent.windows.toolkit.gradle.RunWinAppPackageTask

            plugins { java; id("io.github.compose-fluent.windows-toolkit") }
            layout.buildDirectory = layout.projectDirectory.dir("custom build")
            windows {
                winAppCliExecutable = file("winapp fixture.cmd").absolutePath
                application {
                    mainClass = "sample.Main"
                    signPackage = true
                }
            }
            tasks.named<RunWinAppPackageTask>("runWinAppPackageJvmMain") {
                deploymentDirectory = layout.buildDirectory.dir("custom appx")
            }
            tasks.named<PrepareWinAppDebugIdentityTask>("prepareWinAppDebugIdentityJvmMain") {
                outputDirectory = layout.buildDirectory.dir("custom debug")
            }
        """.trimIndent())
        Files.writeString(root.resolve("winapp fixture.cmd"), """
            @echo off
            if "%~1"=="--version" (
              echo ${WinAppCliDefaults.VERSION}
              exit /b 0
            )
            if not "%~1"=="unregister" exit /b 25
            >>"%~dp0calls.log" echo %CD%^|%~3
        """.trimIndent())
        fun manifest(relative: String) = root.resolve("custom build/$relative").also {
            Files.createDirectories(it.parent)
            Files.writeString(it, "<Package/>")
        }
        val current = listOf(manifest("custom appx/AppxManifest.xml"), manifest("custom debug/.winapp/debug/appxmanifest.xml"))
        val taskNames = listOf("unregisterWinAppPackageJvmMain", "unregisterWinAppDebugIdentityJvmMain")
        val runner = GradleRunner.create().withProjectDir(folder.root).withPluginClasspath()
            .withArguments(taskNames + listOf("--offline", "--configuration-cache", "--stacktrace"))
        val first = runner.build()
        assertEquals(taskNames.map { ":$it" }.toSet(), first.tasks.map { it.path }.toSet())
        val legacy = listOf(
            manifest("kotlin-winrt/application-run/jvm_main/AppX/AppxManifest.xml"),
            manifest("kotlin-winrt/debug-identity/jvm_main/prepared/.winapp/debug/appxmanifest.xml"),
        )
        val second = runner.build()
        assertTrue(second.output, second.output.contains("Reusing configuration cache"))
        assertEquals(taskNames.map { ":$it" }.toSet(), second.tasks.map { it.path }.toSet())
        assertEquals((current + current + legacy).map { "${it.parent}|$it" }.sorted(),
            Files.readAllLines(root.resolve("calls.log")).map(String::trim).sorted())
    }

    @Test
    fun standalone_commands_bundle_and_azure_signing_use_the_configured_cli_and_preserve_artifacts_on_failure() {
        assumeTrue(isWindowsHost())
        val root = folder.root.toPath()
        Files.writeString(root.resolve("settings.gradle.kts"), "rootProject.name = \"command-fixture\"")
        Files.writeString(root.resolve("gradle.properties"), "org.gradle.jvmargs=-Xmx512m -XX:TieredStopAtLevel=1\norg.gradle.workers.max=1")
        Files.writeString(root.resolve("build.gradle.kts"), """
            import io.github.composefluent.windows.toolkit.gradle.PackageWinAppBundleTask

            plugins { id("io.github.compose-fluent.windows-toolkit") }
            windows.application {
                signPackage = true
                if (providers.gradleProperty("discover").isPresent) {
                    azureSigning {
                        subscription = providers.gradleProperty("discover")
                        resourceGroup = "group"
                        account = "account"
                        profile = "profile"
                    }
                } else {
                    azureSigningMetadataFile = layout.projectDirectory.file("signing metadata.json")
                }
            }
            windows.winAppCliExecutable = file("winapp fixture.cmd").absolutePath
            tasks.named<PackageWinAppBundleTask>("bundleWinAppPackages") {
                layoutDirectories.from("x64 layout", "arm64 layout")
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
              if "%~3"=="--metadata-file" if not exist "%~4" exit /b 24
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

        val discovery = run("signWinAppBundle", "-Pdiscover=sub", "--rerun-tasks")
        discovery.build()
        val reused = discovery.build()
        assertTrue(reused.output, reused.output.contains("Reusing configuration cache"))
        assertEquals(2, Files.readAllLines(root.resolve("calls.log")).count {
            it.startsWith("az-sign ") && it.contains("--subscription sub --resource-group group --account account --profile profile")
        })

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
