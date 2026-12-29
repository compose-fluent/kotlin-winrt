@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle


import io.github.composefluent.winrt.metadata.WinRTMetadataLoader
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile

class WindowsToolkitPackagingTest {
    @Test
    fun application_package_task_applies_explicit_directory_project_pri_target_paths() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-input").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val resource = project.projectDir.toPath().resolve("InputResources/en-US/AppResources.resw")
        val page = project.projectDir.toPath().resolve("InputViews/MainPage.xaml")
        val image = project.projectDir.toPath().resolve("InputAssets/Logo.png")
        val embed = project.projectDir.toPath().resolve("InputEmbed/Payload.bin")
        listOf(resource, page, image, embed).forEach { Files.createDirectories(it.parent) }
        Files.writeString(resource, "resw")
        Files.writeString(page, "<Page />")
        Files.write(image, byteArrayOf(0x50, 0x4e, 0x47))
        Files.write(embed, byteArrayOf(1, 2, 3))
        val makePriLog = project.layout.buildDirectory.file("makepri-directory-target-path.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(
            project.layout.buildDirectory.file("fake-makepri-directory-target-path.cmd").get().asFile.toPath(),
            makePriLog,
        )
        val task = project.packageStageTask("stageDirectoryTargetPathApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-directory-target-path"))
            generateProjectPri.set(true)
            projectPriInitialPath.set("Appx")
            projectPriResourceFiles.from(resource.parent.parent)
            projectPriLayoutFiles.from(page.parent)
            projectPriContentFiles.from(image.parent)
            projectPriEmbedFiles.from(embed.parent)
            projectPriTargetPaths.put(resource.parent.parent.toAbsolutePath().normalize().toString(), "Strings")
            projectPriTargetPaths.put(page.parent.toAbsolutePath().normalize().toString(), "Xaml")
            projectPriTargetPaths.put(image.parent.toAbsolutePath().normalize().toString(), "Assets")
            projectPriTargetPaths.put(embed.parent.toAbsolutePath().normalize().toString(), "Embedded")
            makePriExecutable.set(makePri.toString())
        }

        task.stage()

        val projectPriRoot = task.temporaryDir.toPath().resolve("project-pri")
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("Appx/Strings/en-US/AppResources.resw")))
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("Appx/Xaml/MainPage.xaml")))
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("Appx/Assets/Logo.png")))
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("embed/Appx/Embedded/Payload.bin")))
        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertFalse(Files.exists(outputRoot.resolve("Appx/Strings/en-US/AppResources.resw")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("Appx/Xaml/MainPage.xaml")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("Appx/Assets/Logo.png")))
        assertFalse(Files.exists(outputRoot.resolve("Appx/Embedded/Payload.bin")))
        val makePriCalls = Files.readString(makePriLog)
        assertTrue(makePriCalls.contains("new"))
    }

    @Test
    fun application_package_task_rejects_absolute_project_pri_initial_path() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-absolute-pri-initial-path").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val resource = project.projectDir.toPath().resolve("Resources/AppResources.resw")
        Files.createDirectories(resource.parent)
        Files.writeString(resource, "resw")
        val task = project.packageStageTask("stageAbsoluteProjectPriInitialPathApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-absolute-pri-initial-path"))
            generateProjectPri.set(true)
            projectPriInitialPath.set("/Appx")
            projectPriResourceFiles.from(resource)
            makePriExecutable.set(project.projectDir.toPath().resolve("fake-makepri.cmd").toString())
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure?.message.orEmpty().contains("projectPriInitialPath must be a relative path inside the package root: /Appx"))
    }

    @Test
    fun application_package_task_rejects_absolute_project_pri_target_path() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-absolute-pri-target-path").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val resource = project.projectDir.toPath().resolve("Resources/AppResources.resw")
        Files.createDirectories(resource.parent)
        Files.writeString(resource, "resw")
        val task = project.packageStageTask("stageAbsoluteProjectPriTargetPathApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-absolute-pri-target-path"))
            generateProjectPri.set(true)
            projectPriInitialPath.set("Appx")
            projectPriResourceFiles.from(resource)
            projectPriTargetPaths.put(resource.toAbsolutePath().normalize().toString(), "/Strings/en-US/Resources.resw")
            makePriExecutable.set(project.projectDir.toPath().resolve("fake-makepri.cmd").toString())
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure?.message.orEmpty().contains("projectPriTargetPaths must be a relative path inside the package root: /Strings/en-US/Resources.resw"))
    }

    @Test
    fun application_package_task_honors_project_pri_excluded_from_build() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-input").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val includedResource = project.projectDir.toPath().resolve("Strings/en-US/Included.resw")
        val excludedResource = project.projectDir.toPath().resolve("Strings/en-US/Excluded.resw")
        val excludedPage = project.projectDir.toPath().resolve("Views/ExcludedPage.xaml")
        val excludedImage = project.projectDir.toPath().resolve("Assets/ExcludedLogo.png")
        listOf(includedResource, excludedResource, excludedPage, excludedImage).forEach { Files.createDirectories(it.parent) }
        Files.writeString(includedResource, "included")
        Files.writeString(excludedResource, "excluded")
        Files.writeString(excludedPage, "<Page />")
        Files.write(excludedImage, byteArrayOf(0x50, 0x4e, 0x47))
        val makePriLog = project.layout.buildDirectory.file("makepri-excluded-from-build.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(
            project.layout.buildDirectory.file("fake-makepri-excluded-from-build.cmd").get().asFile.toPath(),
            makePriLog,
        )
        val task = project.tasks.register(
            "stageExcludedFromBuildApplicationPackage",
            StageWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.runtimeAssetsDirectory.set(project.layout.dir(project.provider { runtimeAssets.toFile() }))
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("application-package-excluded-from-build"))
            registeredTask.generateProjectPri.set(true)
            registeredTask.projectPriIndexName.set("Contoso.App")
            registeredTask.projectPriFallbackIndexName.set("ContosoFallback")
            registeredTask.projectPriInitialPath.set("Appx")
            registeredTask.projectPriDefaultLanguage.set("en-US")
            registeredTask.projectPriDefaultQualifiers.set(listOf("scale-100"))
            registeredTask.enableDefaultProjectPriResources.set(true)
            registeredTask.defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            registeredTask.defaultProjectPriResourceFiles.from(includedResource, excludedResource)
            registeredTask.projectPriLayoutFiles.from(excludedPage)
            registeredTask.projectPriContentFiles.from(excludedImage)
            registeredTask.projectPriExcludedFromBuildPaths.add(excludedResource.toAbsolutePath().normalize().toString())
            registeredTask.projectPriExcludedFromBuildPaths.add(excludedPage.toAbsolutePath().normalize().toString())
            registeredTask.projectPriExcludedFromBuildPaths.add(excludedImage.toAbsolutePath().normalize().toString())
            registeredTask.makePriExecutable.set(makePri.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        task.stage()

        val projectPriRoot = task.temporaryDir.toPath().resolve("project-pri/Appx")
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("Strings/en-US/Included.resw")))
        assertFalse(Files.exists(projectPriRoot.resolve("Strings/en-US/Excluded.resw")))
        assertFalse(Files.exists(projectPriRoot.resolve("Views/ExcludedPage.xaml")))
        assertFalse(Files.exists(projectPriRoot.resolve("Assets/ExcludedLogo.png")))
        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertFalse(Files.exists(outputRoot.resolve("Appx/Views/ExcludedPage.xaml")))
        assertFalse(Files.exists(outputRoot.resolve("Appx/Assets/ExcludedLogo.png")))
        val makePriCalls = Files.readString(makePriLog)
        assertTrue(makePriCalls.contains("new"))
    }

    @Test
    fun application_package_task_stages_project_pri_embed_files() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-input").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val embed = project.projectDir.toPath().resolve("Generated/EmbeddedPayload.bin")
        val excludedEmbed = project.projectDir.toPath().resolve("Generated/ExcludedPayload.bin")
        Files.createDirectories(embed.parent)
        Files.write(embed, byteArrayOf(1, 2, 3))
        Files.write(excludedEmbed, byteArrayOf(4, 5, 6))
        val makePriLog = project.layout.buildDirectory.file("makepri-embed-files.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(
            project.layout.buildDirectory.file("fake-makepri-embed-files.cmd").get().asFile.toPath(),
            makePriLog,
        )
        val task = project.packageStageTask("stageEmbedFileApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-embed-files"))
            generateProjectPri.set(true)
            projectPriInitialPath.set("Appx")
            projectPriEmbedFiles.from(embed, excludedEmbed)
            projectPriTargetPaths.put(embed.toAbsolutePath().normalize().toString(), "Embedded/Payload.bin")
            projectPriExcludedFromBuildPaths.add(excludedEmbed.toAbsolutePath().normalize().toString())
            makePriExecutable.set(makePri.toString())
        }

        task.stage()

        val projectPriRoot = task.temporaryDir.toPath().resolve("project-pri/embed/Appx")
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("Embedded/Payload.bin")))
        assertFalse(Files.exists(projectPriRoot.resolve("Generated/ExcludedPayload.bin")))
        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertFalse(Files.exists(outputRoot.resolve("Appx/Embedded/Payload.bin")))
        assertFalse(Files.exists(outputRoot.resolve("Appx/Generated/ExcludedPayload.bin")))
        val makePriCalls = Files.readString(makePriLog)
        assertTrue(makePriCalls.contains("new"))
    }

    @Test
    fun application_package_task_fails_when_makepri_is_missing_for_project_pri() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-input").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val page = project.projectDir.toPath().resolve("Views/MainPage.xaml")
        val image = project.projectDir.toPath().resolve("Assets/Logo.png")
        Files.createDirectories(page.parent)
        Files.createDirectories(image.parent)
        Files.writeString(page, "<Page />")
        Files.write(image, byteArrayOf(0x50, 0x4e, 0x47))
        val manifest = project.projectDir.toPath().resolve("Package.appxmanifest")
        Files.writeString(
            manifest,
            appxManifestXml(),
        )
        val task = project.packageStageTask("stagePayloadWithoutMakePriApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-missing-makepri"))
            generateProjectPri.set(true)
            projectPriInitialPath.set("Appx")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            projectPriLayoutFiles.from(page)
            projectPriContentFiles.from(image)
            makePriExecutable.set(project.projectDir.toPath().resolve("missing-makepri.exe").toString())
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("makepri.exe was not found"))
        assertFalse(Files.exists(task.outputDirectory.get().asFile.toPath().resolve("resources.pri")))
    }

    @Test
    fun application_package_task_fails_when_makepri_cannot_start_for_project_pri() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-bad-makepri").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val page = project.projectDir.toPath().resolve("Views/MainPage.xaml")
        val image = project.projectDir.toPath().resolve("Assets/Logo.png")
        Files.createDirectories(page.parent)
        Files.createDirectories(image.parent)
        Files.writeString(page, "<Page />")
        Files.write(image, byteArrayOf(0x50, 0x4e, 0x47))
        val manifest = project.projectDir.toPath().resolve("Package.appxmanifest")
        Files.writeString(
            manifest,
            appxManifestXml(),
        )
        val makePri = project.layout.buildDirectory.file("fake-bad-makepri.exe").get().asFile.toPath()
        Files.createDirectories(makePri.parent)
        Files.writeString(makePri, "not an executable")
        val task = project.packageStageTask("stagePayloadWithBadMakePriApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-bad-makepri"))
            generateProjectPri.set(true)
            projectPriInitialPath.set("Appx")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            projectPriLayoutFiles.from(page)
            projectPriContentFiles.from(image)
            makePriExecutable.set(makePri.toString())
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("Failed to generate application PRI"))
        assertFalse(Files.exists(task.outputDirectory.get().asFile.toPath().resolve("resources.pri")))
    }

    @Test
    fun application_package_task_rejects_invalid_appx_manifest() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-invalid-manifest").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val manifest = project.projectDir.toPath().resolve("InvalidPackage.appxmanifest")
        Files.writeString(
            manifest,
            """
            <Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10">
              <Identity Name="Contoso.App" Version="1.0" />
            </Package>
            """.trimIndent(),
        )
        val task = project.packageStageTask("stageInvalidManifestApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-invalid-manifest"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertTrue(message.contains("Invalid AppX manifest"))
        assertTrue(message.contains("Identity must declare Publisher"))
        assertTrue(message.contains("Version must use four numeric components"))
        assertTrue(message.contains("manifest must contain a Properties element"))
        assertTrue(message.contains("manifest must contain an Applications element"))
    }

    @Test
    fun application_package_task_rejects_incomplete_appx_properties_manifest() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-incomplete-properties-manifest").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val manifest = project.projectDir.toPath().resolve("IncompletePropertiesPackage.appxmanifest")
        Files.writeString(
            manifest,
            """
            <Package
                xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10"
                xmlns:uap="http://schemas.microsoft.com/appx/manifest/uap/windows10">
              <Identity Name="Contoso.App" Publisher="CN=Contoso" Version="1.0.0.0" />
              <Properties>
                <DisplayName>Contoso</DisplayName>
              </Properties>
              <Applications>
                <Application Id="App" Executable="App/Contoso.exe" EntryPoint="Contoso.App">
                  <uap:VisualElements
                      DisplayName="Contoso"
                      Description="Contoso app"
                      BackgroundColor="transparent"
                      Square150x150Logo="Assets/Square150x150Logo.png"
                      Square44x44Logo="Assets/Square44x44Logo.png" />
                </Application>
              </Applications>
            </Package>
            """.trimIndent(),
        )
        val task = project.packageStageTask("stageIncompletePropertiesManifestPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-incomplete-properties-manifest"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertTrue(message.contains("Properties must declare PublisherDisplayName"))
        assertTrue(message.contains("Properties must declare Logo"))
    }

    @Test
    fun application_package_task_rejects_incomplete_appx_application_manifest() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-incomplete-application-manifest").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val manifest = project.projectDir.toPath().resolve("IncompleteApplicationPackage.appxmanifest")
        Files.writeString(
            manifest,
            """
            <Package
                xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10"
                xmlns:uap="http://schemas.microsoft.com/appx/manifest/uap/windows10">
              <Identity Name="Contoso.App" Publisher="CN=Contoso" Version="1.0.0.0" />
              <Properties>
                <DisplayName>Contoso</DisplayName>
                <PublisherDisplayName>Contoso</PublisherDisplayName>
                <Logo>Assets/StoreLogo.png</Logo>
              </Properties>
              <Applications>
                <Application>
                  <uap:VisualElements DisplayName="Contoso" Description="Contoso app" BackgroundColor="transparent" />
                </Application>
              </Applications>
            </Package>
            """.trimIndent(),
        )
        val task = project.packageStageTask("stageIncompleteApplicationManifestPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-incomplete-application-manifest"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertTrue(message.contains("Application[0] must declare Id"))
        assertTrue(message.contains("Application[0] must declare Executable"))
        assertTrue(message.contains("Application[0] must declare EntryPoint"))
        assertTrue(message.contains("VisualElements must declare Square150x150Logo"))
        assertTrue(message.contains("VisualElements must declare Square44x44Logo"))
    }

    @Test
    fun application_package_task_rejects_application_manifest_without_visual_elements() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-no-visual-elements-manifest").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val manifest = project.projectDir.toPath().resolve("NoVisualElementsPackage.appxmanifest")
        Files.writeString(
            manifest,
            """
            <Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10">
              <Identity Name="Contoso.App" Publisher="CN=Contoso" Version="1.0.0.0" />
              <Properties>
                <DisplayName>Contoso</DisplayName>
                <PublisherDisplayName>Contoso</PublisherDisplayName>
                <Logo>Assets/StoreLogo.png</Logo>
              </Properties>
              <Applications>
                <Application Id="App" Executable="App/Contoso.exe" EntryPoint="Contoso.App" />
              </Applications>
            </Package>
            """.trimIndent(),
        )
        val task = project.packageStageTask("stageNoVisualElementsApplicationManifestPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-no-visual-elements-manifest"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("Application[0] must contain a VisualElements element"))
    }

    @Test
    fun application_package_task_stages_explicit_package_payloads() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-payload").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        writeManifestPayloadReferences(runtimeAssets)
        val manifest = project.projectDir.toPath().resolve("Package.appxmanifest")
        Files.writeString(
            manifest,
            appxManifestXml(),
        )
        val appJar = project.layout.buildDirectory.file("libs/app.jar").get().asFile.toPath()
        val nativePayload = project.projectDir.toPath().resolve("native/x64/component.dll")
        Files.createDirectories(appJar.parent)
        Files.createDirectories(nativePayload.parent)
        Files.writeString(appJar, "jar")
        Files.writeString(nativePayload, "dll")
        val task = project.packageStageTask("stageExplicitPayloadApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-explicit-payload"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            packagePayloadFiles.from(appJar, nativePayload.parent)
            projectPriTargetPaths.put(appJar.toAbsolutePath().normalize().toString(), "App/app.jar")
            projectPriTargetPaths.put(nativePayload.parent.toAbsolutePath().normalize().toString(), "App/native")
            makePriExecutable.set("")
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("AppxManifest.xml")))
        assertEquals("jar", Files.readString(outputRoot.resolve("App/app.jar")))
        assertEquals("dll", Files.readString(outputRoot.resolve("App/native/component.dll")))
    }

    @Test
    fun application_package_task_rejects_pri_overrides_of_generated_and_selected_payloads() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) return
        listOf("custom.exe", "AppxManifest.xml", "resources.pri", "app.exe.manifest", "runtime/bin/server/jvm.dll", "lib/app.jar").forEach { target ->
            val project = ProjectBuilder.builder().build()
            val runtimeAssets = project.projectDir.toPath().resolve("runtime-assets")
            Files.createDirectories(runtimeAssets)
            val executable = project.projectDir.toPath().resolve("custom.exe")
            val override = project.projectDir.toPath().resolve("override.txt")
            Files.writeString(executable, "selected-executable")
            Files.writeString(override, "override")
            val task = project.tasks.register("stageReservedPayload", StageWinAppPackageTask::class.java) {
                it.runtimeAssetsDirectory.set(runtimeAssets.toFile())
                it.outputDirectory.set(project.layout.buildDirectory.dir("package"))
                it.runtimeIdentifier.set("win-x64")
                it.projectPriIndexName.set("Review.App")
                it.enableDefaultProjectPriResources.set(false)
                it.rootPackagePayloadFiles.from(executable)
                it.projectPriContentFiles.from(override)
                it.projectPriTargetPaths.put(override.toString(), target)
                it.reservedPackageDirectories.set(listOf("runtime", "lib"))
            }.get()

            val error = runCatching { task.stage() }.exceptionOrNull()

            assertTrue("$target: $error", error?.message.orEmpty().contains("reserved"))
            assertEquals("selected-executable", Files.readString(task.outputDirectory.get().asFile.toPath().resolve("custom.exe")))
            assertFalse(Files.exists(task.resourceResolutionReport.get().asFile.toPath()))
        }
    }

    @Test
    fun application_package_task_uses_project_pri_content_for_same_payload_target() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-pri-overlap").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        writeManifestPayloadReferences(runtimeAssets)
        val manifest = project.projectDir.toPath().resolve("Package.appxmanifest")
        Files.writeString(manifest, appxManifestXml())
        val packagePayload = project.projectDir.toPath().resolve("package/Assets/Logo.png")
        val priContent = project.projectDir.toPath().resolve("pri/Logo.png")
        Files.createDirectories(packagePayload.parent)
        Files.createDirectories(priContent.parent)
        Files.writeString(packagePayload, "package-content")
        Files.writeString(priContent, "pri-content")
        val makePriLog = project.layout.buildDirectory.file("makepri-pri-overlap.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(
            project.layout.buildDirectory.file("fake-makepri-pri-overlap.cmd").get().asFile.toPath(),
            makePriLog,
        )
        val task = project.packageStageTask("stagePriOverlapApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-pri-overlap"))
            generateProjectPri.set(true)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            packagePayloadFiles.from(packagePayload)
            projectPriContentFiles.from(priContent)
            projectPriTargetPaths.put(
                packagePayload.toAbsolutePath().normalize().toString(),
                "Assets/Logo.png",
            )
            projectPriTargetPaths.put(
                priContent.toAbsolutePath().normalize().toString(),
                "Assets/Logo.png",
            )
            makePriExecutable.set(makePri.toString())
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertEquals("pri-content", Files.readString(outputRoot.resolve("Assets/Logo.png")))
        val report = project.layout.buildDirectory
            .file("kotlin-winrt/reports/appx-resource-resolution.json")
            .get()
            .asFile
            .toPath()
        val reportText = Files.readString(report)
        assertTrue(reportText.contains("\"target\":\"Assets/Logo.png\""))
        assertTrue(reportText.contains("\"origin\":\"project PRI content\""))
        assertFalse(reportText.contains("\"origin\":\"explicit packagePayload\""))
        assertTrue(Files.readString(makePriLog).contains("new"))
    }

    @Test
    fun application_package_task_stages_default_appx_resources_relative_to_appx_resources_root() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-default-appx-resources").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val appxResources = project.projectDir.toPath().resolve("appxResources")
        writeManifestPayloadReferences(appxResources)
        Files.writeString(appxResources.resolve("AppxManifest.xml"), appxManifestXml())
        Files.createDirectories(appxResources.resolve("WinUI3Package/themes"))
        Files.writeString(appxResources.resolve("WinUI3Package/themes/Generic.xaml"), "theme")
        val explicitExecutable = project.layout.buildDirectory.file("explicit/Contoso.exe").get().asFile.toPath()
        Files.createDirectories(explicitExecutable.parent)
        Files.writeString(explicitExecutable, "explicit")

        val task = project.packageStageTask("stageDefaultAppxResourcesApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-default-appx-resources"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            defaultAppxResourceRoots.set(listOf(appxResources.toString()))
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            defaultAppxResourceFiles.from(project.fileTree(appxResources))
            packagePayloadFiles.from(explicitExecutable)
            projectPriTargetPaths.put(
                explicitExecutable.toAbsolutePath().normalize().toString(),
                "App/Contoso.exe",
            )
            makePriExecutable.set("")
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("AppxManifest.xml")))
        assertEquals("explicit", Files.readString(outputRoot.resolve("App/Contoso.exe")))
        assertEquals("theme", Files.readString(outputRoot.resolve("WinUI3Package/themes/Generic.xaml")))
        assertFalse(Files.exists(outputRoot.resolve("appxResources/AppxManifest.xml")))
        assertFalse(Files.exists(outputRoot.resolve("appxResources/WinUI3Package/themes/Generic.xaml")))
    }

    @Test
    fun application_package_task_rejects_missing_manifest_payload_references() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-missing-manifest-payload").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val manifest = project.projectDir.toPath().resolve("Package.appxmanifest")
        Files.writeString(
            manifest,
            appxManifestXml(),
        )
        val task = project.packageStageTask("stageMissingManifestPayloadApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-missing-manifest-payload"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertTrue(message.contains("Invalid AppX manifest payload references"))
        assertTrue(message.contains("Properties Logo references missing package file: Assets/StoreLogo.png"))
        assertTrue(message.contains("Executable references missing package file: App/Contoso.exe"))
        assertTrue(message.contains("VisualElements Square150x150Logo references missing package file: Assets/Square150x150Logo.png"))
        assertTrue(message.contains("VisualElements Square44x44Logo references missing package file: Assets/Square44x44Logo.png"))
    }

    @Test
    fun application_package_task_allows_only_a_declared_deferred_manifest_payload() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-deferred-manifest-payload").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        writeManifestPayloadReferences(runtimeAssets)
        Files.delete(runtimeAssets.resolve("App/Contoso.exe"))
        val manifest = project.projectDir.toPath().resolve("DeferredPayloadPackage.appxmanifest")
        Files.writeString(manifest, appxManifestXml())
        val task = project.packageStageTask("stageDeferredManifestPayloadApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-deferred-manifest-payload"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            deferredManifestPayloadPaths.set(listOf("App/Contoso.exe"))
            makePriExecutable.set("")
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("AppxManifest.xml")))
        assertFalse(Files.exists(outputRoot.resolve("App/Contoso.exe")))
    }

    @Test
    fun application_package_task_rejects_manifest_payload_path_escape_with_field_context() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-escaped-manifest-payload").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        writeManifestPayloadReferences(runtimeAssets)
        val manifest = project.projectDir.toPath().resolve("EscapedPayloadPackage.appxmanifest")
        Files.writeString(
            manifest,
            appxManifestXml(executable = "../Contoso.exe"),
        )
        val task = project.packageStageTask("stageEscapedManifestPayloadApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-escaped-manifest-payload"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertTrue(message.contains("Invalid AppX manifest payload references"))
        assertTrue(message.contains("Application[0] Executable must be a relative path inside the package root"))
    }

    @Test
    fun application_package_task_rejects_manifest_payload_absolute_path_with_field_context() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-absolute-manifest-payload").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        writeManifestPayloadReferences(runtimeAssets)
        val manifest = project.projectDir.toPath().resolve("AbsolutePayloadPackage.appxmanifest")
        Files.writeString(
            manifest,
            appxManifestXml(propertiesLogo = "/Assets/StoreLogo.png"),
        )
        val task = project.packageStageTask("stageAbsoluteManifestPayloadApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-absolute-manifest-payload"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertTrue(message.contains("Invalid AppX manifest payload references"))
        assertTrue(message.contains("Properties Logo must be a relative path inside the package root: /Assets/StoreLogo.png"))
    }

    @Test
    fun application_package_task_accepts_qualified_manifest_visual_asset_candidates() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-qualified-visual-assets").get().asFile.toPath()
        Files.createDirectories(runtimeAssets.resolve("App"))
        Files.createDirectories(runtimeAssets.resolve("Assets"))
        Files.writeString(runtimeAssets.resolve("App/Contoso.exe"), "exe")
        Files.write(runtimeAssets.resolve("Assets/StoreLogo.png"), byteArrayOf(0x50, 0x4e, 0x47))
        Files.write(runtimeAssets.resolve("Assets/Square150x150Logo.scale-200.png"), byteArrayOf(0x50, 0x4e, 0x47))
        Files.write(runtimeAssets.resolve("Assets/Square44x44Logo.targetsize-256.png"), byteArrayOf(0x50, 0x4e, 0x47))
        val manifest = project.projectDir.toPath().resolve("Package.appxmanifest")
        Files.writeString(
            manifest,
            appxManifestXml(),
        )
        val task = project.packageStageTask("stageQualifiedVisualAssetsApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-qualified-visual-assets"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            makePriExecutable.set("")
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("App/Contoso.exe")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("Assets/Square150x150Logo.scale-200.png")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("Assets/Square44x44Logo.targetsize-256.png")))
    }

    @Test
    fun application_package_task_default_payload_targets_depend_on_project_resource_root() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-rooted-payload").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        writeManifestPayloadReferences(runtimeAssets)
        val manifest = project.projectDir.toPath().resolve("Package.appxmanifest")
        Files.writeString(
            manifest,
            appxManifestXml(),
        )
        val payload = project.projectDir.toPath().resolve("src/package/App/app.jar")
        Files.createDirectories(payload.parent)
        Files.writeString(payload, "jar")
        val rootedTask = project.packageStageTask("stageRootedPayloadApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-rooted-payload"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            packagePayloadFiles.from(payload)
            makePriExecutable.set("")
        }
        val fallbackTask = project.tasks.register(
            "stageFallbackPayloadApplicationPackage",
            StageWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.runtimeAssetsDirectory.set(project.layout.dir(project.provider { runtimeAssets.toFile() }))
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("application-package-fallback-payload"))
            registeredTask.generateProjectPri.set(false)
            registeredTask.projectPriIndexName.set("Contoso.App")
            registeredTask.projectPriFallbackIndexName.set("ContosoFallback")
            registeredTask.projectPriInitialPath.set("")
            registeredTask.projectPriDefaultLanguage.set("en-US")
            registeredTask.projectPriDefaultQualifiers.set(listOf("scale-100"))
            registeredTask.enableDefaultProjectPriResources.set(false)
            registeredTask.defaultProjectPriResourceRoot.set(project.layout.dir(project.provider { project.projectDir.parentFile }))
            registeredTask.minWindowsVersion.set("10.0.19041.0")
            registeredTask.maxVersionTested.set("10.0.26100.0")
            registeredTask.appxManifestFiles.from(manifest)
            registeredTask.packagePayloadFiles.from(payload)
            registeredTask.makePriExecutable.set("")
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        rootedTask.stage()
        fallbackTask.stage()

        assertEquals(
            project.projectDir.toPath().toAbsolutePath().normalize().toString(),
            rootedTask.getDefaultProjectPriResourceRootPath(),
        )
        assertTrue(Files.isRegularFile(rootedTask.outputDirectory.get().asFile.toPath().resolve("src/package/App/app.jar")))
        assertTrue(Files.isRegularFile(fallbackTask.outputDirectory.get().asFile.toPath().resolve("${project.projectDir.name}/src/package/App/app.jar")))
    }

    @Test
    fun application_package_task_rejects_missing_explicit_package_payloads() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-missing-payload").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val manifest = project.projectDir.toPath().resolve("Package.appxmanifest")
        Files.writeString(
            manifest,
            appxManifestXml(),
        )
        val missingPayload = project.layout.buildDirectory.file("libs/missing-app.jar").get().asFile.toPath()
        val task = project.packageStageTask("stageMissingPayloadApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-missing-payload"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            packagePayloadFiles.from(missingPayload)
            projectPriTargetPaths.put(missingPayload.toAbsolutePath().normalize().toString(), "App/missing-app.jar")
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("Declared package payload does not exist"))
    }

    @Test
    fun application_package_task_rejects_invalid_explicit_package_payload_target_path() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-invalid-payload-target").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        writeManifestPayloadReferences(runtimeAssets)
        val manifest = project.projectDir.toPath().resolve("Package.appxmanifest")
        Files.writeString(
            manifest,
            appxManifestXml(),
        )
        val payload = project.layout.buildDirectory.file("libs/app.jar").get().asFile.toPath()
        Files.createDirectories(payload.parent)
        Files.writeString(payload, "jar")
        val task = project.packageStageTask("stageInvalidPackagePayloadTargetApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-invalid-payload-target"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            packagePayloadFiles.from(payload)
            projectPriTargetPaths.put(payload.toAbsolutePath().normalize().toString(), "../escape.jar")
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure?.message.orEmpty().contains("packagePayload target path must be a relative path inside the package root"))
        assertFalse(Files.exists(task.outputDirectory.get().asFile.toPath().resolve("escape.jar")))
    }

    @Test
    fun application_package_task_rejects_absolute_explicit_package_payload_target_path() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-absolute-payload-target").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        writeManifestPayloadReferences(runtimeAssets)
        val manifest = project.projectDir.toPath().resolve("Package.appxmanifest")
        Files.writeString(
            manifest,
            appxManifestXml(),
        )
        val payload = project.layout.buildDirectory.file("libs/app.jar").get().asFile.toPath()
        Files.createDirectories(payload.parent)
        Files.writeString(payload, "jar")
        val task = project.packageStageTask("stageAbsolutePackagePayloadTargetApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-absolute-payload-target"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            packagePayloadFiles.from(payload)
            projectPriTargetPaths.put(payload.toAbsolutePath().normalize().toString(), "/App/app.jar")
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure?.message.orEmpty().contains("packagePayload target path must be a relative path inside the package root: /App/app.jar"))
        assertFalse(Files.exists(task.outputDirectory.get().asFile.toPath().resolve("App/app.jar")))
    }

    @Test
    fun application_package_task_rejects_missing_explicit_project_pri_inputs() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-missing-pri-input").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val manifest = project.projectDir.toPath().resolve("Package.appxmanifest")
        Files.writeString(
            manifest,
            appxManifestXml(),
        )
        val missingResource = project.layout.buildDirectory.file("missing/Strings/en-US/Resources.resw").get().asFile.toPath()
        val task = project.packageStageTask("stageMissingProjectPriInputApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-missing-pri-input"))
            generateProjectPri.set(true)
            projectPriInitialPath.set("")
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            appxManifestFiles.from(manifest)
            projectPriResourceFiles.from(missingResource)
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("Declared project PRI input does not exist"))
    }

    @Test
    fun package_application_task_invokes_winapp_cli_by_default() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("staged-winapp-package").get().asFile.toPath()
        Files.createDirectories(packageRoot)
        writeManifestPayloadReferences(packageRoot)
        Files.writeString(packageRoot.resolve("AppxManifest.xml"), appxManifestXml())
        val winAppLog = project.layout.buildDirectory.file("winapp-package.log").get().asFile.toPath()
        val winApp = writeFakeWinApp(
            project.layout.buildDirectory.file("fake-winapp-package.cmd").get().asFile.toPath(),
            winAppLog,
        )
        val outputFile = project.layout.buildDirectory.file("packages/WinApp.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "packageApplicationWithWinApp",
            PackageWinAppTask::class.java,
        ) { registeredTask ->
            registeredTask.packageDirectory.set(project.layout.dir(project.provider { packageRoot.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { outputFile.toFile() }))
            registeredTask.generatePackage.set(true)
            registeredTask.makeAppxExecutable.set("")
            registeredTask.winAppCliExecutable.set(winApp.toString())
            registeredTask.offline.set(true)
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        task.pack()

        assertTrue(Files.isRegularFile(outputFile))
        val winAppArgs = readFakeToolArguments(winAppLog)
        assertTrue(winAppArgs.contains("package"))
        assertTrue(winAppArgs.any { it.endsWith("staged-winapp-package") })
        assertTrue(winAppArgs.contains("--output"))
        assertTrue(winAppArgs.any { it.endsWith("WinApp.msix") })
        assertTrue(winAppArgs.contains("--manifest"))
        assertTrue(winAppArgs.any { it.endsWith("AppxManifest.xml") })
        assertTrue(winAppArgs.contains("--skip-pri"))
        assertTrue(winAppArgs.contains("--quiet"))
        assertFalse(winAppArgs.contains("--self-contained"))
    }

    @Test
    fun package_application_task_passes_self_contained_to_winapp_cli() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("staged-winapp-self-contained").get().asFile.toPath()
        Files.createDirectories(packageRoot)
        writeManifestPayloadReferences(packageRoot)
        Files.writeString(packageRoot.resolve("AppxManifest.xml"), appxManifestXml())
        val winAppLog = project.layout.buildDirectory.file("winapp-self-contained.log").get().asFile.toPath()
        val winApp = writeFakeWinApp(
            project.layout.buildDirectory.file("fake-winapp-self-contained.cmd").get().asFile.toPath(),
            winAppLog,
        )
        val outputFile = project.layout.buildDirectory.file("packages/WinAppSelfContained.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "packageApplicationWithWinAppSelfContained",
            PackageWinAppTask::class.java,
        ) { registeredTask ->
            registeredTask.packageDirectory.set(project.layout.dir(project.provider { packageRoot.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { outputFile.toFile() }))
            registeredTask.generatePackage.set(true)
            registeredTask.selfContained.set(true)
            registeredTask.makeAppxExecutable.set("")
            registeredTask.winAppCliExecutable.set(winApp.toString())
            registeredTask.offline.set(true)
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        task.pack()

        assertTrue(Files.isRegularFile(outputFile))
        assertTrue(readFakeToolArguments(winAppLog).contains("--self-contained"))
    }

    @Test
    fun package_application_task_invokes_makeappx_for_staged_package_root() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("staged-appx").get().asFile.toPath()
        Files.createDirectories(packageRoot)
        writeManifestPayloadReferences(packageRoot)
        Files.writeString(
            packageRoot.resolve("AppxManifest.xml"),
            appxManifestXml(),
        )
        Files.writeString(packageRoot.resolve("resources.pri"), "pri")
        val makeAppxLog = project.layout.buildDirectory.file("makeappx.log").get().asFile.toPath()
        val makeAppx = writeFakeMakeAppx(
            project.layout.buildDirectory.file("fake-makeappx.cmd").get().asFile.toPath(),
            makeAppxLog,
        )
        val outputFile = project.layout.buildDirectory.file("packages/Contoso.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "packageApplication",
            PackageWinAppTask::class.java,
        ) { registeredTask ->
            registeredTask.packageDirectory.set(project.layout.dir(project.provider { packageRoot.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { outputFile.toFile() }))
            registeredTask.generatePackage.set(true)
            registeredTask.makeAppxExecutable.set(makeAppx.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        task.pack()

        assertTrue(Files.isRegularFile(outputFile))
        val makeAppxArgs = readFakeToolArguments(makeAppxLog)
        assertTrue(makeAppxArgs.contains("pack"))
        assertTrue(makeAppxArgs.contains("/d"))
        assertTrue(makeAppxArgs.any { it.endsWith("staged-appx") })
        assertTrue(makeAppxArgs.contains("/p"))
        assertTrue(makeAppxArgs.any { it.endsWith("Contoso.msix") })
        assertTrue(makeAppxArgs.contains("/o"))
    }

    @Test
    fun package_application_task_rejects_output_inside_staged_package_root() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("staged-appx-self-output").get().asFile.toPath()
        Files.createDirectories(packageRoot)
        writeManifestPayloadReferences(packageRoot)
        Files.writeString(
            packageRoot.resolve("AppxManifest.xml"),
            appxManifestXml(),
        )
        val makeAppxLog = project.layout.buildDirectory.file("makeappx-self-output.log").get().asFile.toPath()
        val makeAppx = writeFakeMakeAppx(
            project.layout.buildDirectory.file("fake-makeappx-self-output.cmd").get().asFile.toPath(),
            makeAppxLog,
        )
        val outputFile = packageRoot.resolve("Contoso.msix")
        val task = project.tasks.register(
            "packageApplicationWithSelfIncludedOutput",
            PackageWinAppTask::class.java,
        ) { registeredTask ->
            registeredTask.packageDirectory.set(project.layout.dir(project.provider { packageRoot.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { outputFile.toFile() }))
            registeredTask.generatePackage.set(true)
            registeredTask.makeAppxExecutable.set(makeAppx.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        val failure = runCatching { task.pack() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("package output is inside the staged package root"))
        assertFalse(Files.exists(outputFile))
        assertFalse(Files.exists(makeAppxLog))
    }

    @Test
    fun package_application_task_rejects_non_appx_msix_output_extension() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("staged-appx-invalid-output-extension").get().asFile.toPath()
        Files.createDirectories(packageRoot)
        writeManifestPayloadReferences(packageRoot)
        Files.writeString(
            packageRoot.resolve("AppxManifest.xml"),
            appxManifestXml(),
        )
        val makeAppxLog = project.layout.buildDirectory.file("makeappx-invalid-output-extension.log").get().asFile.toPath()
        val makeAppx = writeFakeMakeAppx(
            project.layout.buildDirectory.file("fake-makeappx-invalid-output-extension.cmd").get().asFile.toPath(),
            makeAppxLog,
        )
        val outputFile = project.layout.buildDirectory.file("packages/Contoso.zip").get().asFile.toPath()
        val task = project.tasks.register(
            "packageApplicationWithInvalidOutputExtension",
            PackageWinAppTask::class.java,
        ) { registeredTask ->
            registeredTask.packageDirectory.set(project.layout.dir(project.provider { packageRoot.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { outputFile.toFile() }))
            registeredTask.generatePackage.set(true)
            registeredTask.makeAppxExecutable.set(makeAppx.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        val failure = runCatching { task.pack() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("package file must end with .appx or .msix"))
        assertFalse(Files.exists(outputFile))
        assertFalse(Files.exists(makeAppxLog))
    }

    @Test
    fun package_application_task_does_not_delete_output_when_generation_is_disabled() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("staged-appx-generation-disabled").get().asFile.toPath()
        Files.createDirectories(packageRoot)
        val outputFile = project.layout.buildDirectory.file("packages/GenerationDisabled.msix").get().asFile.toPath()
        Files.createDirectories(outputFile.parent)
        Files.writeString(outputFile, "existing-msix")
        val task = project.tasks.register(
            "packageApplicationWithGenerationDisabled",
            PackageWinAppTask::class.java,
        ) { registeredTask ->
            registeredTask.packageDirectory.set(project.layout.dir(project.provider { packageRoot.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { outputFile.toFile() }))
            registeredTask.generatePackage.set(false)
            registeredTask.makeAppxExecutable.set(project.projectDir.toPath().resolve("missing-makeappx.exe").toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        task.pack()

        assertEquals("existing-msix", Files.readString(outputFile))
    }

    @Test
    fun package_application_task_skips_missing_inputs_when_generation_is_disabled() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("staged-appx-generation-disabled-missing").get().asFile.toPath()
        val outputFile = project.layout.buildDirectory.file("packages/GenerationDisabledMissing.msix").get().asFile.toPath()
        Files.createDirectories(outputFile.parent)
        Files.writeString(outputFile, "existing-msix")
        val task = project.tasks.register(
            "packageApplicationWithGenerationDisabledMissingInputs",
            PackageWinAppTask::class.java,
        ) { registeredTask ->
            registeredTask.packageDirectory.set(project.layout.dir(project.provider { packageRoot.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { outputFile.toFile() }))
            registeredTask.generatePackage.set(false)
            registeredTask.makeAppxExecutable.set(project.projectDir.toPath().resolve("missing-makeappx.exe").toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        task.pack()

        assertFalse(Files.exists(packageRoot))
        assertEquals("existing-msix", Files.readString(outputFile))
    }

    @Test
    fun package_application_task_fails_when_manifest_is_missing() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("staged-appx-no-manifest").get().asFile.toPath()
        Files.createDirectories(packageRoot)
        val outputFile = project.layout.buildDirectory.file("packages/NoManifest.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "packageApplicationWithoutManifest",
            PackageWinAppTask::class.java,
        ) { registeredTask ->
            registeredTask.packageDirectory.set(project.layout.dir(project.provider { packageRoot.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { outputFile.toFile() }))
            registeredTask.generatePackage.set(true)
            registeredTask.makeAppxExecutable.set(project.projectDir.toPath().resolve("fake-makeappx.cmd").toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        val failure = runCatching { task.pack() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("AppxManifest.xml was not staged"))
        assertFalse(Files.exists(outputFile))
    }

    @Test
    fun package_application_task_fails_when_manifest_payload_is_missing() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("staged-appx-missing-payload").get().asFile.toPath()
        Files.createDirectories(packageRoot)
        Files.writeString(
            packageRoot.resolve("AppxManifest.xml"),
            appxManifestXml(),
        )
        val makeAppxLog = project.layout.buildDirectory.file("makeappx-missing-payload.log").get().asFile.toPath()
        val makeAppx = writeFakeMakeAppx(
            project.layout.buildDirectory.file("fake-makeappx-missing-payload.cmd").get().asFile.toPath(),
            makeAppxLog,
        )
        val outputFile = project.layout.buildDirectory.file("packages/MissingPayload.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "packageApplicationWithMissingManifestPayload",
            PackageWinAppTask::class.java,
        ) { registeredTask ->
            registeredTask.packageDirectory.set(project.layout.dir(project.provider { packageRoot.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { outputFile.toFile() }))
            registeredTask.generatePackage.set(true)
            registeredTask.makeAppxExecutable.set(makeAppx.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        val failure = runCatching { task.pack() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertTrue(message.contains("AppxManifest.xml is invalid"))
        assertTrue(message.contains("Properties Logo references missing package file: Assets/StoreLogo.png"))
        assertTrue(message.contains("Executable references missing package file: App/Contoso.exe"))
        assertFalse(Files.exists(outputFile))
        assertFalse(Files.exists(makeAppxLog))
    }

    @Test
    fun package_application_task_fails_when_makeappx_is_missing() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("staged-appx-missing-makeappx").get().asFile.toPath()
        Files.createDirectories(packageRoot)
        writeManifestPayloadReferences(packageRoot)
        Files.writeString(
            packageRoot.resolve("AppxManifest.xml"),
            appxManifestXml(),
        )
        val outputFile = project.layout.buildDirectory.file("packages/MissingMakeAppx.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "packageApplicationWithoutMakeAppx",
            PackageWinAppTask::class.java,
        ) { registeredTask ->
            registeredTask.packageDirectory.set(project.layout.dir(project.provider { packageRoot.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { outputFile.toFile() }))
            registeredTask.generatePackage.set(true)
            registeredTask.makeAppxExecutable.set(project.projectDir.toPath().resolve("missing-makeappx.exe").toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        val failure = runCatching { task.pack() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("makeappx.exe was not found"))
        assertFalse(Files.exists(outputFile))
    }

    @Test
    fun package_application_task_fails_when_makeappx_does_not_write_output() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("staged-appx-empty-makeappx").get().asFile.toPath()
        Files.createDirectories(packageRoot)
        writeManifestPayloadReferences(packageRoot)
        Files.writeString(
            packageRoot.resolve("AppxManifest.xml"),
            appxManifestXml(),
        )
        val makeAppx = writeFakeMakeAppxWithoutOutput(
            project.layout.buildDirectory.file("fake-makeappx-no-output.cmd").get().asFile.toPath(),
        )
        val outputFile = project.layout.buildDirectory.file("packages/NoOutput.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "packageApplicationWithoutMakeAppxOutput",
            PackageWinAppTask::class.java,
        ) { registeredTask ->
            registeredTask.packageDirectory.set(project.layout.dir(project.provider { packageRoot.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { outputFile.toFile() }))
            registeredTask.generatePackage.set(true)
            registeredTask.makeAppxExecutable.set(makeAppx.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        val failure = runCatching { task.pack() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("did not create appx/msix package"))
        assertFalse(Files.exists(outputFile))
    }

    @Test
    fun package_application_task_fails_when_makeappx_cannot_start() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("staged-appx-bad-makeappx").get().asFile.toPath()
        Files.createDirectories(packageRoot)
        writeManifestPayloadReferences(packageRoot)
        Files.writeString(
            packageRoot.resolve("AppxManifest.xml"),
            appxManifestXml(),
        )
        val makeAppx = project.layout.buildDirectory.file("fake-bad-makeappx.exe").get().asFile.toPath()
        Files.createDirectories(makeAppx.parent)
        Files.writeString(makeAppx, "not an executable")
        val outputFile = project.layout.buildDirectory.file("packages/BadMakeAppx.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "packageApplicationWithBadMakeAppx",
            PackageWinAppTask::class.java,
        ) { registeredTask ->
            registeredTask.packageDirectory.set(project.layout.dir(project.provider { packageRoot.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { outputFile.toFile() }))
            registeredTask.generatePackage.set(true)
            registeredTask.makeAppxExecutable.set(makeAppx.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        val failure = runCatching { task.pack() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("Failed to create appx/msix package"))
        assertFalse(Files.exists(outputFile))
    }

    @Test
    fun verify_application_package_task_invokes_winapp_tool_makeappx_by_default() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/WinAppVerify.msix").get().asFile.toPath()
        Files.createDirectories(packageFile.parent)
        Files.writeString(packageFile, "msix")
        val winAppLog = project.layout.buildDirectory.file("winapp-verify.log").get().asFile.toPath()
        val winApp = writeFakeWinApp(
            project.layout.buildDirectory.file("fake-winapp-verify.cmd").get().asFile.toPath(),
            winAppLog,
        )
        val markerFile = project.layout.buildDirectory.file("packages/WinAppVerify.marker").get().asFile.toPath()
        val unpackRoot = project.layout.buildDirectory.dir("winapp-verify-unpack").get().asFile.toPath()
        val task = project.tasks.register(
            "verifyApplicationPackageWithWinApp",
            VerifyWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.markerFile.set(project.layout.file(project.provider { markerFile.toFile() }))
            registeredTask.unpackDirectory.set(project.layout.dir(project.provider { unpackRoot.toFile() }))
            registeredTask.verifyPackage.set(true)
            registeredTask.makeAppxExecutable.set("")
            registeredTask.winAppCliExecutable.set(winApp.toString())
            registeredTask.offline.set(true)
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        task.verify()

        assertTrue(Files.isRegularFile(markerFile))
        val winAppArgs = readFakeToolArguments(winAppLog)
        assertTrue(winAppArgs.contains("tool"))
        assertTrue(winAppArgs.contains("makeappx"))
        assertTrue(winAppArgs.contains("unpack"))
        assertTrue(winAppArgs.any { it.endsWith("WinAppVerify.msix") })
        assertTrue(winAppArgs.any { it.endsWith("winapp-verify-unpack") })
    }

    @Test
    fun verify_application_package_task_invokes_makeappx_unpack_for_msix() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/Contoso.msix").get().asFile.toPath()
        Files.createDirectories(packageFile.parent)
        Files.writeString(packageFile, "msix")
        val makeAppxLog = project.layout.buildDirectory.file("makeappx-verify.log").get().asFile.toPath()
        val makeAppx = writeFakeMakeAppx(
            project.layout.buildDirectory.file("fake-makeappx-verify.cmd").get().asFile.toPath(),
            makeAppxLog,
        )
        val markerFile = project.layout.buildDirectory.file("packages/Contoso.verify.marker").get().asFile.toPath()
        val unpackRoot = project.layout.buildDirectory.dir("verify-unpack").get().asFile.toPath()
        val task = project.tasks.register(
            "verifyApplicationPackage",
            VerifyWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.markerFile.set(project.layout.file(project.provider { markerFile.toFile() }))
            registeredTask.unpackDirectory.set(project.layout.dir(project.provider { unpackRoot.toFile() }))
            registeredTask.verifyPackage.set(true)
            registeredTask.makeAppxExecutable.set(makeAppx.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        task.verify()

        assertTrue(Files.isRegularFile(markerFile))
        val marker = Files.readString(markerFile)
        assertTrue(marker.contains("verified=true"))
        assertTrue(marker.contains("packageName=Contoso.msix"))
        assertTrue(marker.contains("packageSha256=a1788eec2ed752ba57ac08832710129e67b47ef2704c83466bb6fa12eb855dbe"))
        assertTrue(Files.isRegularFile(unpackRoot.resolve("AppxManifest.xml")))
        val makeAppxArgs = readFakeToolArguments(makeAppxLog)
        assertTrue(makeAppxArgs.contains("unpack"))
        assertTrue(makeAppxArgs.contains("/p"))
        assertTrue(makeAppxArgs.any { it.endsWith("Contoso.msix") })
        assertTrue(makeAppxArgs.contains("/d"))
        assertTrue(makeAppxArgs.any { it.endsWith("verify-unpack") })
    }

    @Test
    fun verify_application_package_task_does_not_delete_marker_when_verification_is_disabled() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/VerifyDisabled.msix").get().asFile.toPath()
        Files.createDirectories(packageFile.parent)
        Files.writeString(packageFile, "msix")
        val markerFile = project.layout.buildDirectory.file("packages/VerifyDisabled.verify.marker").get().asFile.toPath()
        Files.writeString(markerFile, "existing-marker")
        val unpackRoot = project.layout.buildDirectory.dir("verify-unpack-disabled").get().asFile.toPath()
        val task = project.tasks.register(
            "verifyApplicationPackageDisabled",
            VerifyWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.markerFile.set(project.layout.file(project.provider { markerFile.toFile() }))
            registeredTask.unpackDirectory.set(project.layout.dir(project.provider { unpackRoot.toFile() }))
            registeredTask.verifyPackage.set(false)
            registeredTask.makeAppxExecutable.set(project.projectDir.toPath().resolve("missing-makeappx.exe").toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        task.verify()

        assertEquals("existing-marker", Files.readString(markerFile))
        assertFalse(Files.exists(unpackRoot))
    }

    @Test
    fun verify_application_package_task_skips_missing_input_when_verification_is_disabled() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/MissingVerifyDisabled.msix").get().asFile.toPath()
        val markerFile = project.layout.buildDirectory.file("packages/MissingVerifyDisabled.verify.marker").get().asFile.toPath()
        Files.createDirectories(markerFile.parent)
        Files.writeString(markerFile, "existing-marker")
        val unpackRoot = project.layout.buildDirectory.dir("verify-unpack-missing-disabled").get().asFile.toPath()
        val task = project.tasks.register(
            "verifyMissingApplicationPackageDisabled",
            VerifyWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.markerFile.set(project.layout.file(project.provider { markerFile.toFile() }))
            registeredTask.unpackDirectory.set(project.layout.dir(project.provider { unpackRoot.toFile() }))
            registeredTask.verifyPackage.set(false)
            registeredTask.makeAppxExecutable.set(project.projectDir.toPath().resolve("missing-makeappx.exe").toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        task.verify()

        assertFalse(Files.exists(packageFile))
        assertEquals("existing-marker", Files.readString(markerFile))
        assertFalse(Files.exists(unpackRoot))
    }

    @Test
    fun verify_application_package_task_rejects_non_appx_msix_input_extension() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/Contoso.zip").get().asFile.toPath()
        Files.createDirectories(packageFile.parent)
        Files.writeString(packageFile, "not-msix")
        val markerFile = project.layout.buildDirectory.file("packages/Contoso.verify.marker").get().asFile.toPath()
        val unpackRoot = project.layout.buildDirectory.dir("verify-unpack-invalid-extension").get().asFile.toPath()
        val makeAppxLog = project.layout.buildDirectory.file("makeappx-verify-invalid-extension.log").get().asFile.toPath()
        val makeAppx = writeFakeMakeAppx(
            project.layout.buildDirectory.file("fake-makeappx-verify-invalid-extension.cmd").get().asFile.toPath(),
            makeAppxLog,
        )
        val task = project.tasks.register(
            "verifyApplicationPackageWithInvalidExtension",
            VerifyWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.markerFile.set(project.layout.file(project.provider { markerFile.toFile() }))
            registeredTask.unpackDirectory.set(project.layout.dir(project.provider { unpackRoot.toFile() }))
            registeredTask.verifyPackage.set(true)
            registeredTask.makeAppxExecutable.set(makeAppx.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        val failure = runCatching { task.verify() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("package file must end with .appx or .msix"))
        assertFalse(Files.exists(markerFile))
        assertFalse(Files.exists(makeAppxLog))
    }

    @Test
    fun verify_application_package_task_fails_when_package_is_missing() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/MissingVerify.msix").get().asFile.toPath()
        val markerFile = project.layout.buildDirectory.file("packages/MissingVerify.verify.marker").get().asFile.toPath()
        val unpackRoot = project.layout.buildDirectory.dir("verify-unpack-missing").get().asFile.toPath()
        val makeAppxLog = project.layout.buildDirectory.file("makeappx-verify-missing.log").get().asFile.toPath()
        val makeAppx = writeFakeMakeAppx(
            project.layout.buildDirectory.file("fake-makeappx-verify-missing.cmd").get().asFile.toPath(),
            makeAppxLog,
        )
        val task = project.tasks.register(
            "verifyMissingApplicationPackage",
            VerifyWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.markerFile.set(project.layout.file(project.provider { markerFile.toFile() }))
            registeredTask.unpackDirectory.set(project.layout.dir(project.provider { unpackRoot.toFile() }))
            registeredTask.verifyPackage.set(true)
            registeredTask.makeAppxExecutable.set(makeAppx.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        val failure = runCatching { task.verify() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("package file does not exist"))
        assertFalse(Files.exists(markerFile))
        assertFalse(Files.exists(unpackRoot))
        assertFalse(Files.exists(makeAppxLog))
    }

    @Test
    fun verify_application_package_task_fails_when_unpacked_manifest_is_missing() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/NoManifest.msix").get().asFile.toPath()
        Files.createDirectories(packageFile.parent)
        Files.writeString(packageFile, "msix")
        val makeAppx = writeFakeMakeAppxUnpackWithoutManifest(
            project.layout.buildDirectory.file("fake-makeappx-unpack-no-manifest.cmd").get().asFile.toPath(),
        )
        val markerFile = project.layout.buildDirectory.file("packages/NoManifest.verify.marker").get().asFile.toPath()
        val unpackRoot = project.layout.buildDirectory.dir("verify-unpack-no-manifest").get().asFile.toPath()
        val task = project.tasks.register(
            "verifyApplicationPackageWithoutUnpackedManifest",
            VerifyWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.markerFile.set(project.layout.file(project.provider { markerFile.toFile() }))
            registeredTask.unpackDirectory.set(project.layout.dir(project.provider { unpackRoot.toFile() }))
            registeredTask.verifyPackage.set(true)
            registeredTask.makeAppxExecutable.set(makeAppx.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        val failure = runCatching { task.verify() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("did not unpack an AppxManifest.xml"))
        assertFalse(Files.exists(markerFile))
    }

    @Test
    fun verify_application_package_task_fails_when_makeappx_cannot_start() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/BadMakeAppxVerify.msix").get().asFile.toPath()
        Files.createDirectories(packageFile.parent)
        Files.writeString(packageFile, "msix")
        val makeAppx = project.layout.buildDirectory.file("fake-bad-makeappx-verify.exe").get().asFile.toPath()
        Files.createDirectories(makeAppx.parent)
        Files.writeString(makeAppx, "not an executable")
        val markerFile = project.layout.buildDirectory.file("packages/BadMakeAppxVerify.verify.marker").get().asFile.toPath()
        val unpackRoot = project.layout.buildDirectory.dir("verify-unpack-bad-makeappx").get().asFile.toPath()
        val task = project.tasks.register(
            "verifyApplicationPackageWithBadMakeAppx",
            VerifyWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.markerFile.set(project.layout.file(project.provider { markerFile.toFile() }))
            registeredTask.unpackDirectory.set(project.layout.dir(project.provider { unpackRoot.toFile() }))
            registeredTask.verifyPackage.set(true)
            registeredTask.makeAppxExecutable.set(makeAppx.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        val failure = runCatching { task.verify() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("Failed to verify appx/msix package"))
        assertFalse(Files.exists(markerFile))
    }

    @Test
    fun verify_application_package_task_fails_when_makeappx_unpack_returns_error() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/Malformed.msix").get().asFile.toPath()
        Files.createDirectories(packageFile.parent)
        Files.writeString(packageFile, "malformed-msix")
        val makeAppx = writeFailingFakeMakeAppx(
            project.layout.buildDirectory.file("fake-failing-makeappx-verify.cmd").get().asFile.toPath(),
        )
        val markerFile = project.layout.buildDirectory.file("packages/Malformed.verify.marker").get().asFile.toPath()
        val unpackRoot = project.layout.buildDirectory.dir("verify-unpack-malformed").get().asFile.toPath()
        val task = project.tasks.register(
            "verifyMalformedApplicationPackage",
            VerifyWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.markerFile.set(project.layout.file(project.provider { markerFile.toFile() }))
            registeredTask.unpackDirectory.set(project.layout.dir(project.provider { unpackRoot.toFile() }))
            registeredTask.verifyPackage.set(true)
            registeredTask.makeAppxExecutable.set(makeAppx.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        val failure = runCatching { task.verify() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("Failed to verify appx/msix package"))
        assertFalse(Files.exists(markerFile))
    }

    @Test
    fun verify_application_package_task_fails_when_unpacked_manifest_payload_is_missing() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/MissingPayload.msix").get().asFile.toPath()
        Files.createDirectories(packageFile.parent)
        Files.writeString(packageFile, "msix")
        val makeAppx = writeFakeMakeAppxUnpackWithoutPayload(
            project.layout.buildDirectory.file("fake-makeappx-unpack-no-payload.cmd").get().asFile.toPath(),
        )
        val markerFile = project.layout.buildDirectory.file("packages/MissingPayload.verify.marker").get().asFile.toPath()
        val unpackRoot = project.layout.buildDirectory.dir("verify-unpack-no-payload").get().asFile.toPath()
        val task = project.tasks.register(
            "verifyApplicationPackageWithoutUnpackedPayload",
            VerifyWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.markerFile.set(project.layout.file(project.provider { markerFile.toFile() }))
            registeredTask.unpackDirectory.set(project.layout.dir(project.provider { unpackRoot.toFile() }))
            registeredTask.verifyPackage.set(true)
            registeredTask.makeAppxExecutable.set(makeAppx.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        val failure = runCatching { task.verify() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertTrue(message.contains("contains an invalid AppxManifest.xml"))
        assertTrue(message.contains("Properties Logo references missing package file: Assets/StoreLogo.png"))
        assertTrue(message.contains("Executable references missing package file: App/Contoso.exe"))
        assertFalse(Files.exists(markerFile))
    }

    @Test
    fun sign_application_package_task_invokes_signtool_for_packaged_msix() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.layout.buildDirectory.file("packages/Contoso.msix").get().asFile.toPath()
        Files.createDirectories(inputPackage.parent)
        Files.writeString(inputPackage, "unsigned-msix")
        val signToolLog = project.layout.buildDirectory.file("signtool.log").get().asFile.toPath()
        val signTool = writeFakeSignTool(
            project.layout.buildDirectory.file("fake-signtool.cmd").get().asFile.toPath(),
            signToolLog,
        )
        val signedPackage = project.layout.buildDirectory.file("packages/Contoso-signed.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "signApplicationPackage",
            SignWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.inputPackageFile.set(project.layout.file(project.provider { inputPackage.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { signedPackage.toFile() }))
            registeredTask.signPackage.set(true)
            registeredTask.signToolExecutable.set(signTool.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.signingCertificateThumbprint.set("ABCDEF123456")
            registeredTask.signingCertificatePassword.set("")
            registeredTask.signingTimestampUrl.set("http://timestamp.example.test")
            registeredTask.signingHashAlgorithm.set("SHA256")
        }.get()

        task.sign()

        assertTrue(Files.isRegularFile(signedPackage))
        assertEquals("unsigned-msix", Files.readString(signedPackage))
        val signToolArgs = readFakeToolArguments(signToolLog)
        assertTrue(signToolArgs.contains("sign"))
        assertArgumentPair(signToolArgs, "/fd", "SHA256")
        assertArgumentPair(signToolArgs, "/tr", "http://timestamp.example.test")
        assertArgumentPair(signToolArgs, "/td", "SHA256")
        assertArgumentPair(signToolArgs, "/sha1", "ABCDEF123456")
        assertTrue(signToolArgs.any { it.endsWith("Contoso-signed.msix") })
    }

    @Test
    fun sign_application_package_task_uses_configured_certificate_file() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.layout.buildDirectory.file("packages/CertificateFile.msix").get().asFile.toPath()
        Files.createDirectories(inputPackage.parent)
        Files.writeString(inputPackage, "unsigned-msix")
        val certificate = project.layout.buildDirectory.file("certificates/test-signing.pfx").get().asFile.toPath()
        Files.createDirectories(certificate.parent)
        Files.writeString(certificate, "pfx")
        val signToolLog = project.layout.buildDirectory.file("signtool-certificate-file.log").get().asFile.toPath()
        val signTool = writeFakeSignTool(
            project.layout.buildDirectory.file("fake-signtool-certificate-file.cmd").get().asFile.toPath(),
            signToolLog,
        )
        val signedPackage = project.layout.buildDirectory.file("packages/CertificateFile-signed.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "signApplicationPackageWithCertificateFile",
            SignWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.inputPackageFile.set(project.layout.file(project.provider { inputPackage.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { signedPackage.toFile() }))
            registeredTask.signPackage.set(true)
            registeredTask.signToolExecutable.set(signTool.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.signingCertificateFile.set(project.layout.file(project.provider { certificate.toFile() }))
            registeredTask.signingCertificateThumbprint.set("ABCDEF123456")
            registeredTask.signingCertificatePassword.set("secret")
            registeredTask.signingTimestampUrl.set("")
            registeredTask.signingHashAlgorithm.set("SHA256")
        }.get()

        task.sign()

        assertTrue(Files.isRegularFile(signedPackage))
        assertEquals("unsigned-msix", Files.readString(signedPackage))
        val signToolArgs = readFakeToolArguments(signToolLog)
        assertTrue(signToolArgs.contains("/f"))
        assertTrue(signToolArgs.any { it.endsWith("test-signing.pfx") })
        assertArgumentPair(signToolArgs, "/p", "secret")
        assertFalse(signToolArgs.contains("/sha1"))
        assertFalse(signToolArgs.contains("ABCDEF123456"))
        assertFalse(signToolArgs.contains("/a"))
    }

    @Test
    fun sign_application_package_task_does_not_delete_output_when_signing_is_disabled() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.layout.buildDirectory.file("packages/UnsignedDisabled.msix").get().asFile.toPath()
        val signedPackage = project.layout.buildDirectory.file("packages/UnsignedDisabled-signed.msix").get().asFile.toPath()
        Files.createDirectories(inputPackage.parent)
        Files.writeString(inputPackage, "unsigned-msix")
        Files.writeString(signedPackage, "existing-signed-msix")
        val task = project.tasks.register(
            "skipDisabledApplicationPackageSigning",
            SignWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.inputPackageFile.set(project.layout.file(project.provider { inputPackage.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { signedPackage.toFile() }))
            registeredTask.signPackage.set(false)
            registeredTask.signToolExecutable.set(project.projectDir.toPath().resolve("missing-signtool.exe").toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.signingCertificateThumbprint.set("")
            registeredTask.signingCertificatePassword.set("")
            registeredTask.signingTimestampUrl.set("")
            registeredTask.signingHashAlgorithm.set("SHA256")
        }.get()

        task.sign()

        assertEquals("existing-signed-msix", Files.readString(signedPackage))
    }

    @Test
    fun sign_application_package_task_skips_missing_input_when_signing_is_disabled() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.layout.buildDirectory.file("packages/MissingUnsignedDisabled.msix").get().asFile.toPath()
        val signedPackage = project.layout.buildDirectory.file("packages/MissingUnsignedDisabled-signed.msix").get().asFile.toPath()
        Files.createDirectories(signedPackage.parent)
        Files.writeString(signedPackage, "existing-signed-msix")
        val task = project.tasks.register(
            "skipDisabledMissingInputApplicationPackageSigning",
            SignWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.inputPackageFile.set(project.layout.file(project.provider { inputPackage.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { signedPackage.toFile() }))
            registeredTask.signPackage.set(false)
            registeredTask.signToolExecutable.set(project.projectDir.toPath().resolve("missing-signtool.exe").toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.signingCertificateThumbprint.set("")
            registeredTask.signingCertificatePassword.set("")
            registeredTask.signingTimestampUrl.set("")
            registeredTask.signingHashAlgorithm.set("SHA256")
        }.get()

        task.sign()

        assertFalse(Files.exists(inputPackage))
        assertEquals("existing-signed-msix", Files.readString(signedPackage))
    }

    @Test
    fun sign_application_package_task_rejects_non_appx_msix_package_extension() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.layout.buildDirectory.file("packages/Unsigned.zip").get().asFile.toPath()
        Files.createDirectories(inputPackage.parent)
        Files.writeString(inputPackage, "unsigned")
        val signedPackage = project.layout.buildDirectory.file("packages/Unsigned-signed.msix").get().asFile.toPath()
        val signToolLog = project.layout.buildDirectory.file("signtool-invalid-extension.log").get().asFile.toPath()
        val signTool = writeFakeSignTool(
            project.layout.buildDirectory.file("fake-signtool-invalid-extension.cmd").get().asFile.toPath(),
            signToolLog,
        )
        val task = project.tasks.register(
            "signApplicationPackageWithInvalidExtension",
            SignWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.inputPackageFile.set(project.layout.file(project.provider { inputPackage.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { signedPackage.toFile() }))
            registeredTask.signPackage.set(true)
            registeredTask.signToolExecutable.set(signTool.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.signingCertificateThumbprint.set("ABCDEF123456")
            registeredTask.signingCertificatePassword.set("")
            registeredTask.signingTimestampUrl.set("")
            registeredTask.signingHashAlgorithm.set("SHA256")
        }.get()

        val failure = runCatching { task.sign() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("package file must end with .appx or .msix"))
        assertFalse(Files.exists(signedPackage))
        assertFalse(Files.exists(signToolLog))
    }

    @Test
    fun sign_application_package_task_rejects_non_appx_msix_output_extension() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.layout.buildDirectory.file("packages/Unsigned.msix").get().asFile.toPath()
        Files.createDirectories(inputPackage.parent)
        Files.writeString(inputPackage, "unsigned-msix")
        val signedPackage = project.layout.buildDirectory.file("packages/Unsigned-signed.zip").get().asFile.toPath()
        val signToolLog = project.layout.buildDirectory.file("signtool-invalid-output-extension.log").get().asFile.toPath()
        val signTool = writeFakeSignTool(
            project.layout.buildDirectory.file("fake-signtool-invalid-output-extension.cmd").get().asFile.toPath(),
            signToolLog,
        )
        val task = project.tasks.register(
            "signApplicationPackageWithInvalidOutputExtension",
            SignWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.inputPackageFile.set(project.layout.file(project.provider { inputPackage.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { signedPackage.toFile() }))
            registeredTask.signPackage.set(true)
            registeredTask.signToolExecutable.set(signTool.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.signingCertificateThumbprint.set("ABCDEF123456")
            registeredTask.signingCertificatePassword.set("")
            registeredTask.signingTimestampUrl.set("")
            registeredTask.signingHashAlgorithm.set("SHA256")
        }.get()

        val failure = runCatching { task.sign() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("package file must end with .appx or .msix"))
        assertFalse(Files.exists(signedPackage))
        assertFalse(Files.exists(signToolLog))
    }

    @Test
    fun sign_application_package_task_rejects_same_input_and_output_package() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.layout.buildDirectory.file("packages/SamePackage.msix").get().asFile.toPath()
        Files.createDirectories(inputPackage.parent)
        Files.writeString(inputPackage, "unsigned-msix")
        val signTool = writeFakeSignTool(
            project.layout.buildDirectory.file("fake-signtool-same-package.cmd").get().asFile.toPath(),
            project.layout.buildDirectory.file("signtool-same-package.log").get().asFile.toPath(),
        )
        val task = project.tasks.register(
            "signApplicationPackageSameInputOutput",
            SignWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.inputPackageFile.set(project.layout.file(project.provider { inputPackage.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { inputPackage.toFile() }))
            registeredTask.signPackage.set(true)
            registeredTask.signToolExecutable.set(signTool.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.signingCertificateThumbprint.set("ABCDEF123456")
            registeredTask.signingCertificatePassword.set("")
            registeredTask.signingTimestampUrl.set("")
            registeredTask.signingHashAlgorithm.set("SHA256")
        }.get()

        val failure = runCatching { task.sign() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("signed output file must be different"))
        assertEquals("unsigned-msix", Files.readString(inputPackage))
    }

    @Test
    fun sign_application_package_task_fails_when_signtool_is_missing() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.layout.buildDirectory.file("packages/MissingSignTool.msix").get().asFile.toPath()
        Files.createDirectories(inputPackage.parent)
        Files.writeString(inputPackage, "unsigned-msix")
        val signedPackage = project.layout.buildDirectory.file("packages/MissingSignTool-signed.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "signApplicationPackageWithoutSignTool",
            SignWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.inputPackageFile.set(project.layout.file(project.provider { inputPackage.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { signedPackage.toFile() }))
            registeredTask.signPackage.set(true)
            registeredTask.signToolExecutable.set(project.projectDir.toPath().resolve("missing-signtool.exe").toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.signingCertificateThumbprint.set("ABCDEF123456")
            registeredTask.signingCertificatePassword.set("")
            registeredTask.signingTimestampUrl.set("")
            registeredTask.signingHashAlgorithm.set("SHA256")
        }.get()

        val failure = runCatching { task.sign() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("signtool.exe was not found"))
        assertFalse(Files.exists(signedPackage))
    }

    @Test
    fun sign_application_package_task_fails_when_input_package_is_missing() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.layout.buildDirectory.file("packages/MissingInput.msix").get().asFile.toPath()
        val signToolLog = project.layout.buildDirectory.file("signtool-missing-input.log").get().asFile.toPath()
        val signTool = writeFakeSignTool(
            project.layout.buildDirectory.file("fake-signtool-missing-input.cmd").get().asFile.toPath(),
            signToolLog,
        )
        val signedPackage = project.layout.buildDirectory.file("packages/MissingInput-signed.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "signMissingApplicationPackage",
            SignWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.inputPackageFile.set(project.layout.file(project.provider { inputPackage.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { signedPackage.toFile() }))
            registeredTask.signPackage.set(true)
            registeredTask.signToolExecutable.set(signTool.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.signingCertificateThumbprint.set("ABCDEF123456")
            registeredTask.signingCertificatePassword.set("")
            registeredTask.signingTimestampUrl.set("")
            registeredTask.signingHashAlgorithm.set("SHA256")
        }.get()

        val failure = runCatching { task.sign() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("package file does not exist"))
        assertFalse(Files.exists(signedPackage))
        assertFalse(Files.exists(signToolLog))
    }

    @Test
    fun sign_application_package_task_fails_when_certificate_file_is_missing() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.layout.buildDirectory.file("packages/MissingCertificate.msix").get().asFile.toPath()
        Files.createDirectories(inputPackage.parent)
        Files.writeString(inputPackage, "unsigned-msix")
        val signToolLog = project.layout.buildDirectory.file("signtool-missing-certificate.log").get().asFile.toPath()
        val signTool = writeFakeSignTool(
            project.layout.buildDirectory.file("fake-signtool-missing-certificate.cmd").get().asFile.toPath(),
            signToolLog,
        )
        val missingCertificate = project.layout.buildDirectory.file("certificates/missing.pfx").get().asFile.toPath()
        val signedPackage = project.layout.buildDirectory.file("packages/MissingCertificate-signed.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "signApplicationPackageWithMissingCertificate",
            SignWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.inputPackageFile.set(project.layout.file(project.provider { inputPackage.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { signedPackage.toFile() }))
            registeredTask.signPackage.set(true)
            registeredTask.signToolExecutable.set(signTool.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.signingCertificateFile.set(project.layout.file(project.provider { missingCertificate.toFile() }))
            registeredTask.signingCertificateThumbprint.set("")
            registeredTask.signingCertificatePassword.set("secret")
            registeredTask.signingTimestampUrl.set("")
            registeredTask.signingHashAlgorithm.set("SHA256")
        }.get()

        val failure = runCatching { task.sign() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("signing certificate file does not exist"))
        assertFalse(Files.exists(signedPackage))
        assertFalse(Files.exists(signToolLog))
    }

    @Test
    fun sign_application_package_task_fails_when_signtool_cannot_start() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.layout.buildDirectory.file("packages/BadSignTool.msix").get().asFile.toPath()
        Files.createDirectories(inputPackage.parent)
        Files.writeString(inputPackage, "unsigned-msix")
        val signTool = project.layout.buildDirectory.file("fake-bad-signtool.exe").get().asFile.toPath()
        Files.createDirectories(signTool.parent)
        Files.writeString(signTool, "not an executable")
        val signedPackage = project.layout.buildDirectory.file("packages/BadSignTool-signed.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "signApplicationPackageWithBadSignTool",
            SignWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.inputPackageFile.set(project.layout.file(project.provider { inputPackage.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { signedPackage.toFile() }))
            registeredTask.signPackage.set(true)
            registeredTask.signToolExecutable.set(signTool.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.signingCertificateThumbprint.set("ABCDEF123456")
            registeredTask.signingCertificatePassword.set("")
            registeredTask.signingTimestampUrl.set("")
            registeredTask.signingHashAlgorithm.set("SHA256")
        }.get()

        val failure = runCatching { task.sign() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("Failed to sign appx/msix package"))
        assertFalse(Files.exists(signedPackage))
    }

    @Test
    fun sign_application_package_task_fails_when_signtool_returns_error() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.layout.buildDirectory.file("packages/FailedSign.msix").get().asFile.toPath()
        Files.createDirectories(inputPackage.parent)
        Files.writeString(inputPackage, "unsigned-msix")
        val signTool = writeFailingFakeSignTool(
            project.layout.buildDirectory.file("fake-failing-signtool.cmd").get().asFile.toPath(),
        )
        val signedPackage = project.layout.buildDirectory.file("packages/FailedSign-signed.msix").get().asFile.toPath()
        val task = project.tasks.register(
            "signApplicationPackageWithFailingSignTool",
            SignWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.inputPackageFile.set(project.layout.file(project.provider { inputPackage.toFile() }))
            registeredTask.outputFile.set(project.layout.file(project.provider { signedPackage.toFile() }))
            registeredTask.signPackage.set(true)
            registeredTask.signToolExecutable.set(signTool.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.signingCertificateThumbprint.set("ABCDEF123456")
            registeredTask.signingCertificatePassword.set("")
            registeredTask.signingTimestampUrl.set("")
            registeredTask.signingHashAlgorithm.set("SHA256")
        }.get()

        val failure = runCatching { task.sign() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("Failed to sign appx/msix package"))
        assertFalse(Files.exists(signedPackage))
    }

    @Test
    fun install_application_package_task_invokes_add_appx_package() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/Contoso.msix").get().asFile.toPath()
        Files.createDirectories(packageFile.parent)
        writeInstallTestPackage(packageFile)
        val powershellLog = project.layout.buildDirectory.file("powershell-install.log").get().asFile.toPath()
        val powershell = writeFakePowerShell(
            project.layout.buildDirectory.file("fake-powershell.cmd").get().asFile.toPath(),
            powershellLog,
        )
        val task = project.tasks.register(
            "installApplicationPackage",
            InstallWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.installPackage.set(true)
            registeredTask.powerShellExecutable.set(powershell.toString())
            registeredTask.forceApplicationShutdown.set(true)
        }.get()

        task.install()

        val powershellArgs = readFakeToolArguments(powershellLog)
        assertTrue(powershellArgs.contains("-NoLogo"))
        assertTrue(powershellArgs.contains("-NoProfile"))
        assertTrue(powershellArgs.contains("-NonInteractive"))
        val command = powershellArgs.getOrNull(powershellArgs.indexOf("-Command") + 1).orEmpty().replace("\\", "/")
        assertTrue(command.contains("Add-AppxPackage"))
        assertTrue(command.contains("Contoso.msix"))
        assertTrue(command.contains("-ForceApplicationShutdown"))
    }

    @Test
    fun install_application_package_task_skips_missing_inputs_when_install_is_disabled() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/InstallDisabled.msix").get().asFile.toPath()
        val powershellLog = project.layout.buildDirectory.file("powershell-install-disabled.log").get().asFile.toPath()
        val powershell = writeFakePowerShell(
            project.layout.buildDirectory.file("fake-powershell-install-disabled.cmd").get().asFile.toPath(),
            powershellLog,
        )
        val task = project.tasks.register(
            "installApplicationPackageDisabled",
            InstallWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.installPackage.set(false)
            registeredTask.powerShellExecutable.set(powershell.toString())
            registeredTask.forceApplicationShutdown.set(true)
        }.get()

        task.install()

        assertFalse(Files.exists(packageFile))
        assertFalse(Files.exists(powershellLog))
    }

    @Test
    fun install_application_package_task_fails_when_package_is_missing() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/MissingInstall.msix").get().asFile.toPath()
        val powershellLog = project.layout.buildDirectory.file("powershell-missing-install.log").get().asFile.toPath()
        val powershell = writeFakePowerShell(
            project.layout.buildDirectory.file("fake-powershell-missing-install.cmd").get().asFile.toPath(),
            powershellLog,
        )
        val task = project.tasks.register(
            "installMissingApplicationPackage",
            InstallWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.installPackage.set(true)
            registeredTask.powerShellExecutable.set(powershell.toString())
            registeredTask.forceApplicationShutdown.set(true)
        }.get()

        val failure = runCatching { task.install() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("package file does not exist"))
        assertFalse(Files.exists(powershellLog))
    }

    @Test
    fun install_application_package_task_rejects_non_appx_msix_package_extension() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/Contoso.zip").get().asFile.toPath()
        Files.createDirectories(packageFile.parent)
        Files.writeString(packageFile, "not-msix")
        val powershellLog = project.layout.buildDirectory.file("powershell-install-invalid-extension.log").get().asFile.toPath()
        val powershell = writeFakePowerShell(
            project.layout.buildDirectory.file("fake-powershell-invalid-extension.cmd").get().asFile.toPath(),
            powershellLog,
        )
        val task = project.tasks.register(
            "installApplicationPackageWithInvalidExtension",
            InstallWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.installPackage.set(true)
            registeredTask.powerShellExecutable.set(powershell.toString())
            registeredTask.forceApplicationShutdown.set(true)
        }.get()

        val failure = runCatching { task.install() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("package file must end with .appx or .msix"))
        assertFalse(Files.exists(powershellLog))
    }

    @Test
    fun install_application_package_task_fails_when_powershell_cannot_start() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/MissingPowerShell.msix").get().asFile.toPath()
        Files.createDirectories(packageFile.parent)
        writeInstallTestPackage(packageFile)
        val task = project.tasks.register(
            "installApplicationPackageWithoutPowerShell",
            InstallWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.installPackage.set(true)
            registeredTask.powerShellExecutable.set(project.projectDir.toPath().resolve("missing-powershell.exe").toString())
            registeredTask.forceApplicationShutdown.set(true)
        }.get()

        val failure = runCatching { task.install() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("Failed to install appx/msix package"))
    }

    @Test
    fun install_application_package_task_fails_when_add_appx_package_fails() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val packageFile = project.layout.buildDirectory.file("packages/FailedInstall.msix").get().asFile.toPath()
        Files.createDirectories(packageFile.parent)
        writeInstallTestPackage(packageFile)
        val powershell = writeFailingFakePowerShell(
            project.layout.buildDirectory.file("fake-failing-powershell.cmd").get().asFile.toPath(),
        )
        val task = project.tasks.register(
            "installFailingApplicationPackage",
            InstallWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.packageFile.set(project.layout.file(project.provider { packageFile.toFile() }))
            registeredTask.installPackage.set(true)
            registeredTask.powerShellExecutable.set(powershell.toString())
            registeredTask.forceApplicationShutdown.set(true)
        }.get()

        val failure = runCatching { task.install() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        assertTrue(failure?.message.orEmpty().contains("Failed to install appx/msix package"))
    }

    @Test
    fun application_package_task_writes_project_pri_configuration_input_resfiles() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-input").get().asFile.toPath()
        Files.createDirectories(runtimeAssets.resolve("Component"))
        Files.writeString(runtimeAssets.resolve("Component/Controls.pri"), "component-pri")
        val resource = project.projectDir.toPath().resolve("Strings/en-US/Resources.resw")
        val page = project.projectDir.toPath().resolve("Views/MainPage.xaml")
        val compiledXaml = project.projectDir.toPath().resolve("Views/CompiledPage.xaml")
        val compiledXbf = project.projectDir.toPath().resolve("Views/CompiledPage.xbf")
        val image = project.projectDir.toPath().resolve("Assets/Logo.png")
        val embed = project.projectDir.toPath().resolve("Embedded/Payload.bin")
        listOf(resource, page, compiledXaml, compiledXbf, image, embed).forEach { Files.createDirectories(it.parent) }
        Files.writeString(resource, "resw")
        Files.writeString(page, "<Page />")
        Files.writeString(compiledXaml, "<Page />")
        Files.write(compiledXbf, byteArrayOf(0x58, 0x42, 0x46))
        Files.write(image, byteArrayOf(0x50, 0x4e, 0x47))
        Files.write(embed, byteArrayOf(1, 2, 3))
        val makePriLog = project.layout.buildDirectory.file("makepri-config-inputs.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(
            project.layout.buildDirectory.file("fake-makepri-config-inputs.cmd").get().asFile.toPath(),
            makePriLog,
        )
        val task = project.packageStageTask("stageConfigurationInputApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-config-inputs"))
            generateProjectPri.set(true)
            projectPriInitialPath.set("Appx")
            projectPriResourceFiles.from(resource)
            projectPriLayoutFiles.from(page, compiledXaml, compiledXbf)
            projectPriContentFiles.from(image)
            projectPriEmbedFiles.from(embed)
            makePriExecutable.set(makePri.toString())
        }

        task.stage()

        val configRoot = task.temporaryDir.toPath().resolve("project-pri-config")
        assertEquals(
            listOf(
                "Appx/Assets/Logo.png",
                "Appx/Views/CompiledPage.xaml",
                "Appx/Views/MainPage.xaml",
            ),
            Files.readAllLines(configRoot.resolve("unfiltered.layout.resfiles")),
        )
        assertEquals(
            listOf("Appx/Assets/Logo.png", "Appx/Views/MainPage.xaml"),
            Files.readAllLines(configRoot.resolve("filtered.layout.resfiles")),
        )
        assertEquals(listOf("Appx/Views/CompiledPage.xaml"), Files.readAllLines(configRoot.resolve("excluded.layout.resfiles")))
        assertEquals(listOf("Appx/Strings/en-US/Resources.resw"), Files.readAllLines(configRoot.resolve("resources.resfiles")))
        assertEquals(listOf("Component/Controls.pri"), Files.readAllLines(configRoot.resolve("pri.resfiles")))
        assertEquals(
            listOf("Appx/Embedded/Payload.bin", "Appx/Views/CompiledPage.xbf"),
            Files.readAllLines(configRoot.resolve("embed/embed.resfiles")),
        )
        val priConfig = Files.readString(configRoot.resolve("priconfig.xml"))
        assertTrue(priConfig.contains("startIndexAt=\"") && priConfig.contains("filtered.layout.resfiles"))
        assertTrue(priConfig.contains("resources.resfiles"))
        assertTrue(priConfig.contains("pri.resfiles"))
        assertTrue(priConfig.contains("embed.resfiles"))
        assertTrue(priConfig.contains("type=\"RESFILES\""))
        assertTrue(priConfig.contains("type=\"RESW\""))
        assertTrue(priConfig.contains("type=\"PRI\""))
        assertTrue(priConfig.contains("type=\"EMBEDFILES\""))
        assertTrue(priConfig.contains("name=\"Language\"") && priConfig.contains("value=\"en-US\""))
        assertTrue(priConfig.contains("name=\"Scale\"") && priConfig.contains("value=\"100\""))
        val makePriCalls = Files.readString(makePriLog)
        assertFalse(makePriCalls.contains("createconfig"))
        assertTrue(makePriCalls.contains("new"))
    }

    @Test
    fun application_package_task_keeps_appx_resource_resw_out_of_final_payload() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-appx-resw").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val appxResources = project.projectDir.toPath().resolve("src/winuiMain/appxResources")
        val resource = appxResources.resolve("Strings/en-US/Resources.resw")
        val image = appxResources.resolve("Assets/Logo.png")
        val xaml = appxResources.resolve("Views/Control.xaml")
        val xbf = appxResources.resolve("Views/Control.xbf")
        Files.createDirectories(resource.parent)
        Files.createDirectories(image.parent)
        Files.createDirectories(xaml.parent)
        Files.writeString(resource, "appx-resw")
        Files.write(image, byteArrayOf(0x50, 0x4e, 0x47))
        Files.writeString(xaml, "<Page />")
        Files.write(xbf, byteArrayOf(0x58, 0x42, 0x46))
        val makePriLog = project.layout.buildDirectory.file("makepri-appx-resw.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(
            project.layout.buildDirectory.file("fake-makepri-appx-resw.cmd").get().asFile.toPath(),
            makePriLog,
        )
        val task = project.tasks.register(
            "stageAppxResourceReswApplicationPackage",
            StageWinAppPackageTask::class.java,
        ) { registeredTask ->
            registeredTask.runtimeAssetsDirectory.set(project.layout.dir(project.provider { runtimeAssets.toFile() }))
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("application-package-appx-resw"))
            registeredTask.generateProjectPri.set(true)
            registeredTask.projectPriIndexName.set("Contoso.App")
            registeredTask.projectPriInitialPath.set("Appx")
            registeredTask.projectPriDefaultLanguage.set("en-US")
            registeredTask.projectPriDefaultQualifiers.set(listOf("scale-100"))
            registeredTask.enableDefaultProjectPriResources.set(false)
            registeredTask.defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            registeredTask.defaultAppxResourceRoots.set(listOf(appxResources.toString()))
            registeredTask.defaultAppxResourceFiles.from(resource, image, xaml, xbf)
            registeredTask.makePriExecutable.set(makePri.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertFalse(Files.exists(outputRoot.resolve("Strings/en-US/Resources.resw")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("Assets/Logo.png")))
        assertFalse(Files.exists(outputRoot.resolve("Appx/Assets/Logo.png")))
        assertFalse(Files.exists(outputRoot.resolve("Views/Control.xaml")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("Views/Control.xbf")))
        assertTrue(
            Files.isRegularFile(
                task.temporaryDir.toPath().resolve("project-pri/Strings/en-US/Resources.resw"),
            ),
        )
        val report = project.layout.buildDirectory.file("kotlin-winrt/reports/appx-resource-resolution.json").get().asFile.toPath()
        assertFalse(Files.readString(report).contains("Resources.resw"))
        assertFalse(Files.readString(report).contains("Control.xaml"))
        assertTrue(Files.readString(makePriLog).contains("new"))
    }

    @Test
    fun project_pri_full_index_config_is_accepted_by_real_makepri() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val makePri = findWindowsSdk()?.tool("makepri.exe", "x64") ?: return
        val root = Files.createTempDirectory("kotlin-winrt-full-index-pri-")
        val projectPriRoot = root.resolve("project-pri")
        val configRoot = root.resolve("project-pri-config")
        Files.createDirectories(projectPriRoot.resolve("Appx/Assets"))
        Files.createDirectories(projectPriRoot.resolve("Appx/Strings/en-US"))
        Files.createDirectories(projectPriRoot.resolve("embed/Appx/Views"))
        Files.createDirectories(configRoot.resolve("embed"))
        Files.write(projectPriRoot.resolve("Appx/Assets/Logo.png"), byteArrayOf(0x50, 0x4e, 0x47))
        Files.writeString(
            projectPriRoot.resolve("Appx/Strings/en-US/Resources.resw"),
            """<root><data name="Hello"><value>World</value></data></root>""",
        )
        Files.write(projectPriRoot.resolve("embed/Appx/Views/CompiledPage.xbf"), byteArrayOf(0x58, 0x42, 0x46))
        Files.write(configRoot.resolve("filtered.layout.resfiles"), listOf("Appx/Assets/Logo.png"))
        Files.write(configRoot.resolve("resources.resfiles"), listOf("Appx/Strings/en-US/Resources.resw"))
        Files.write(configRoot.resolve("pri.resfiles"), emptyList<String>())
        Files.write(configRoot.resolve("embed/embed.resfiles"), listOf("Appx/Views/CompiledPage.xbf"))
        val config = configRoot.resolve("priconfig.xml")
        ProjectPriConfigXmlWriter.write(
            config = config,
            configRoot = configRoot,
            projectPriRoot = projectPriRoot,
            defaultQualifiers = ProjectPriManifestSupport.fullIndexDefaultQualifiers("en-US", listOf("scale-100")),
        )

        val process = ProcessBuilder(
            makePri.toString(),
            "new",
            "/pr",
            projectPriRoot.toString(),
            "/cf",
            config.toString(),
            "/of",
            projectPriRoot.resolve("resources.pri").toString(),
            "/in",
            "Contoso.App",
            "/o",
        )
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()

        assertEquals("makepri output:\n$output", 0, exitCode)
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("resources.pri")))
    }

    @Test
    fun runtime_assets_task_stages_default_project_image_content_resources() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val image = project.projectDir.toPath().resolve("Assets/Logo.png")
        Files.createDirectories(image.parent)
        Files.write(image, byteArrayOf(0x50, 0x4e, 0x47))
        val makePriLog = project.layout.buildDirectory.file("makepri-default-content.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(project.layout.buildDirectory.file("fake-makepri-default-content.cmd").get().asFile.toPath(), makePriLog)
        val task = project.tasks.register(
            "stageDefaultContentPriAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("pri-default-content-assets"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.generateProjectPri.set(true)
            registeredTask.projectPriIndexName.set("Contoso.App")
            registeredTask.projectPriInitialPath.set("Appx")
            registeredTask.projectPriDefaultLanguage.set("en-US")
            registeredTask.projectPriDefaultQualifiers.set(listOf("scale-100"))
            registeredTask.enableDefaultProjectPriResources.set(true)
            registeredTask.defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            registeredTask.defaultProjectPriContentFiles.from(
                project.fileTree(project.projectDir) { spec -> spec.include("**/*.png") },
            )
            registeredTask.makePriExecutable.set(makePri.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.dependencyIdentityFiles.from(project.files())
        }.get()

        task.stage()

        assertTrue(
            Files.isRegularFile(
                task.temporaryDir.toPath().resolve("project-pri/Appx/Assets/Logo.png"),
            ),
        )
        val makePriCalls = Files.readString(makePriLog)
        assertTrue(makePriCalls.contains("new"))
    }

    @Test
    fun runtime_assets_task_stages_explicit_project_content_resources_relative_to_project_root() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val image = project.projectDir.toPath().resolve("Assets/Splash.jpg")
        Files.createDirectories(image.parent)
        Files.write(image, byteArrayOf(0x4a, 0x50, 0x47))
        val makePriLog = project.layout.buildDirectory.file("makepri-explicit-content.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(project.layout.buildDirectory.file("fake-makepri-explicit-content.cmd").get().asFile.toPath(), makePriLog)
        val task = project.tasks.register(
            "stageExplicitContentPriAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("pri-explicit-content-assets"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.generateProjectPri.set(true)
            registeredTask.projectPriIndexName.set("Contoso.App")
            registeredTask.projectPriInitialPath.set("Appx")
            registeredTask.projectPriDefaultLanguage.set("en-US")
            registeredTask.projectPriDefaultQualifiers.set(listOf("scale-100"))
            registeredTask.enableDefaultProjectPriResources.set(false)
            registeredTask.defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            registeredTask.projectPriContentFiles.from(image)
            registeredTask.makePriExecutable.set(makePri.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.dependencyIdentityFiles.from(project.files())
        }.get()

        task.stage()

        assertTrue(
            Files.isRegularFile(
                task.temporaryDir.toPath().resolve("project-pri/Appx/Assets/Splash.jpg"),
            ),
        )
        val makePriCalls = Files.readString(makePriLog)
        assertTrue(makePriCalls.contains("new"))
    }

    @Test
    fun runtime_assets_task_stages_default_project_xaml_layout_resources() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val appXaml = project.projectDir.toPath().resolve("App.xaml")
        val pageXaml = project.projectDir.toPath().resolve("Views/MainPage.xaml")
        Files.createDirectories(pageXaml.parent)
        Files.writeString(appXaml, "<Application />")
        Files.writeString(pageXaml, "<Page />")
        val makePriLog = project.layout.buildDirectory.file("makepri-default-xaml.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(project.layout.buildDirectory.file("fake-makepri-default-xaml.cmd").get().asFile.toPath(), makePriLog)
        val task = project.tasks.register(
            "stageDefaultXamlPriAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("pri-default-xaml-assets"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.generateProjectPri.set(true)
            registeredTask.projectPriIndexName.set("Contoso.App")
            registeredTask.projectPriInitialPath.set("Appx")
            registeredTask.projectPriDefaultLanguage.set("en-US")
            registeredTask.projectPriDefaultQualifiers.set(listOf("scale-100"))
            registeredTask.enableDefaultProjectPriResources.set(true)
            registeredTask.defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            registeredTask.defaultProjectPriLayoutFiles.from(
                project.fileTree(project.projectDir) { spec -> spec.include("**/*.xaml") },
            )
            registeredTask.makePriExecutable.set(makePri.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.dependencyIdentityFiles.from(project.files())
        }.get()

        task.stage()

        assertTrue(
            Files.isRegularFile(
                task.temporaryDir.toPath().resolve("project-pri/Appx/App.xaml"),
            ),
        )
        assertTrue(
            Files.isRegularFile(
                task.temporaryDir.toPath().resolve("project-pri/Appx/Views/MainPage.xaml"),
            ),
        )
        val makePriCalls = Files.readString(makePriLog)
        assertTrue(makePriCalls.contains("new"))
    }

    @Test
    fun runtime_assets_task_prefers_xbf_over_matching_xaml_layout_resources() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val pageXaml = project.projectDir.toPath().resolve("Views/CompiledPage.xaml")
        val pageXbf = project.projectDir.toPath().resolve("Views/CompiledPage.xbf")
        Files.createDirectories(pageXaml.parent)
        Files.writeString(pageXaml, "<Page />")
        Files.write(pageXbf, byteArrayOf(0x58, 0x42, 0x46))
        val makePriLog = project.layout.buildDirectory.file("makepri-layout-xbf.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(project.layout.buildDirectory.file("fake-makepri-layout-xbf.cmd").get().asFile.toPath(), makePriLog)
        val task = project.tasks.register(
            "stageXbfPriAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("pri-layout-xbf-assets"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.generateProjectPri.set(true)
            registeredTask.projectPriIndexName.set("Contoso.App")
            registeredTask.projectPriInitialPath.set("Appx")
            registeredTask.projectPriDefaultLanguage.set("en-US")
            registeredTask.projectPriDefaultQualifiers.set(listOf("scale-100"))
            registeredTask.enableDefaultProjectPriResources.set(true)
            registeredTask.defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            registeredTask.defaultProjectPriLayoutFiles.from(
                project.fileTree(project.projectDir) { spec ->
                    spec.include("**/*.xaml")
                    spec.include("**/*.xbf")
                },
            )
            registeredTask.makePriExecutable.set(makePri.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.dependencyIdentityFiles.from(project.files())
        }.get()

        task.stage()

        assertFalse(
            Files.exists(
                task.temporaryDir.toPath().resolve("project-pri/Appx/Views/CompiledPage.xaml"),
            ),
        )
        assertTrue(
            Files.isRegularFile(
                task.temporaryDir.toPath().resolve("project-pri/embed/Appx/Views/CompiledPage.xbf"),
            ),
        )
        assertTrue(
            Files.readString(task.temporaryDir.toPath().resolve("project-pri-config/embed/embed.resfiles"))
                .contains("Appx/Views/CompiledPage.xbf"),
        )
        val makePriCalls = Files.readString(makePriLog)
        assertTrue(makePriCalls.contains("new"))
    }

    @Test
    fun runtime_assets_task_stages_explicit_project_xaml_layout_resources_relative_to_project_root() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val pageXaml = project.projectDir.toPath().resolve("Views/DetailsPage.xaml")
        Files.createDirectories(pageXaml.parent)
        Files.writeString(pageXaml, "<Page />")
        val makePriLog = project.layout.buildDirectory.file("makepri-explicit-xaml.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(project.layout.buildDirectory.file("fake-makepri-explicit-xaml.cmd").get().asFile.toPath(), makePriLog)
        val task = project.tasks.register(
            "stageExplicitXamlPriAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("pri-explicit-xaml-assets"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.generateProjectPri.set(true)
            registeredTask.projectPriIndexName.set("Contoso.App")
            registeredTask.projectPriInitialPath.set("Appx")
            registeredTask.projectPriDefaultLanguage.set("en-US")
            registeredTask.projectPriDefaultQualifiers.set(listOf("scale-100"))
            registeredTask.enableDefaultProjectPriResources.set(false)
            registeredTask.defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            registeredTask.projectPriLayoutFiles.from(pageXaml)
            registeredTask.makePriExecutable.set(makePri.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.dependencyIdentityFiles.from(project.files())
        }.get()

        task.stage()

        assertTrue(
            Files.isRegularFile(
                task.temporaryDir.toPath().resolve("project-pri/Appx/Views/DetailsPage.xaml"),
            ),
        )
        val makePriCalls = Files.readString(makePriLog)
        assertTrue(makePriCalls.contains("new"))
    }

    @Test
    fun plugin_generates_sources_into_real_gradle_library_artifact() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-plugin-test-")
        val runtimeJar = runtimeJarPath().toString().replace("\\", "/")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-plugin-test")
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.jvm" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }

            kotlin {
                jvmToolchain(25)
            }

            dependencies {
                implementation files("$runtimeJar", "${runtimeContractsJarPath()}")
            }

            windows {
                packageReferences {
                    windowsSdk(null, false, true)
                    type "Windows.Foundation.IStringable"
                }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("jar", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileKotlin")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":validateCompileKotlinWinRTAuthoredCandidates")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":jar")?.outcome)
        assertTrue(
            Files.isRegularFile(
                projectDir.resolve(
                    "build/generated/kotlin-winrt/src/jvmMain/kotlin/windows/foundation/windows_foundation.kt",
                ),
            ),
        )
        val winmd = projectDir.resolve(
            "build/generated/kotlin-winrt/src/jvmMain/kotlin/kotlin-winrt-authoring/kotlin-winrt-plugin-test.winmd",
        )
        assertTrue(Files.isRegularFile(winmd))
        assertTrue(WinRTMetadataLoader.load(winmd).namespaces.isEmpty())
        assertTrue(
            Files.isRegularFile(
                projectDir.resolve(
                    "build/generated/kotlin-winrt/src/jvmMain/kotlin/kotlin-winrt-authoring/kotlin-winrt-plugin-test.host.json",
                ),
            ),
        )
        JarFile(projectDir.resolve("build/libs/kotlin-winrt-plugin-test.jar").toFile()).use { jar ->
            assertTrue(
                jar.getEntry(
                    "windows/foundation/FoundationContract.class",
                ) != null,
            )
            assertTrue(
                jar.getEntry(
                    "windows-package-runtime-assets/kotlin-winrt-plugin-test.winmd",
                ) != null,
            )
            assertTrue(
                jar.getEntry(
                    "windows-package-runtime-assets/kotlin-winrt-plugin-test.host.json",
                ) != null,
            )
        }

        val secondResult = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("generateWinRTProjections", "--stacktrace")
            .forwardOutput()
            .build()

        assertTrue(
            secondResult.task(":generateWinRTProjections")?.outcome in
                setOf(TaskOutcome.SUCCESS, TaskOutcome.UP_TO_DATE),
        )
    }

    private fun writeInstallTestPackage(path: Path) {
        java.util.zip.ZipOutputStream(Files.newOutputStream(path)).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("AppxManifest.xml"))
            zip.write("""<Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10"><Identity Name="Contoso.Test" Publisher="CN=Test" Version="1.0.0.0" ProcessorArchitecture="x64"/><Dependencies/></Package>""".toByteArray())
            zip.closeEntry()
        }
    }
}
