@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.metadata.WinRTMetadataLoader
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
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
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-input"))
        val resource = project.projectDir.toPath().resolve("InputResources/en-US/AppResources.resw")
        val page = project.projectDir.toPath().resolve("InputViews/MainPage.xaml")
        val image = project.projectDir.toPath().resolve("InputAssets/Logo.png")
        val embed = project.projectDir.toPath().resolve("InputEmbed/Payload.bin")
        listOf(resource, page, image, embed).forEach { Files.createDirectories(it.parent) }
        Files.writeString(resource, "resw")
        Files.writeString(page, "<Page />")
        Files.write(image, byteArrayOf(0x50, 0x4e, 0x47))
        Files.write(embed, byteArrayOf(1, 2, 3))
        val makePriLog = project.buildPath("makepri-directory-target-path.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-directory-target-path.cmd"), makePriLog)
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
        assertContainsAll(makePriCalls, "new")
    }

    @Test
    fun application_package_task_rejects_absolute_project_pri_initial_path() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-absolute-pri-initial-path"))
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
        assertContainsAll(failure?.message.orEmpty(),
            "projectPriInitialPath must be a relative path inside the package root: /Appx",
        )
    }

    @Test
    fun application_package_task_rejects_absolute_project_pri_target_path() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-absolute-pri-target-path"))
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
        assertContainsAll(failure?.message.orEmpty(),
            "projectPriTargetPaths must be a relative path inside the package root: /Strings/en-US/Resources.resw",
        )
    }

    @Test
    fun application_package_task_honors_project_pri_excluded_from_build() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-input"))
        val includedResource = project.projectDir.toPath().resolve("Strings/en-US/Included.resw")
        val excludedResource = project.projectDir.toPath().resolve("Strings/en-US/Excluded.resw")
        val excludedPage = project.projectDir.toPath().resolve("Views/ExcludedPage.xaml")
        val excludedImage = project.projectDir.toPath().resolve("Assets/ExcludedLogo.png")
        listOf(includedResource, excludedResource, excludedPage, excludedImage).forEach { Files.createDirectories(it.parent) }
        Files.writeString(includedResource, "included")
        Files.writeString(excludedResource, "excluded")
        Files.writeString(excludedPage, "<Page />")
        Files.write(excludedImage, byteArrayOf(0x50, 0x4e, 0x47))
        val makePriLog = project.buildPath("makepri-excluded-from-build.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-excluded-from-build.cmd"), makePriLog)
        val task = project.tasks.register("stageExcludedFromBuildApplicationPackage", StageWinAppPackageTask::class.java) { registeredTask ->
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
        assertContainsAll(makePriCalls, "new")
    }

    @Test
    fun application_package_task_stages_project_pri_embed_files() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-input"))
        val embed = project.projectDir.toPath().resolve("Generated/EmbeddedPayload.bin")
        val excludedEmbed = project.projectDir.toPath().resolve("Generated/ExcludedPayload.bin")
        Files.createDirectories(embed.parent)
        Files.write(embed, byteArrayOf(1, 2, 3))
        Files.write(excludedEmbed, byteArrayOf(4, 5, 6))
        val makePriLog = project.buildPath("makepri-embed-files.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-embed-files.cmd"), makePriLog)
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
        assertContainsAll(makePriCalls, "new")
    }

    @Test
    fun application_package_task_fails_when_makepri_is_missing_for_project_pri() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-input"))
        val page = project.projectDir.toPath().resolve("Views/MainPage.xaml")
        val image = project.projectDir.toPath().resolve("Assets/Logo.png")
        Files.createDirectories(page.parent)
        Files.createDirectories(image.parent)
        Files.writeString(page, "<Page />")
        Files.write(image, byteArrayOf(0x50, 0x4e, 0x47))
        val manifest = project.writePackageManifest()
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

        assertGradleFailure("makepri.exe was not found") { task.stage() }
        assertFalse(Files.exists(task.outputDirectory.get().asFile.toPath().resolve("resources.pri")))
    }

    @Test
    fun application_package_task_fails_when_makepri_cannot_start_for_project_pri() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-bad-makepri"))
        val page = project.projectDir.toPath().resolve("Views/MainPage.xaml")
        val image = project.projectDir.toPath().resolve("Assets/Logo.png")
        Files.createDirectories(page.parent)
        Files.createDirectories(image.parent)
        Files.writeString(page, "<Page />")
        Files.write(image, byteArrayOf(0x50, 0x4e, 0x47))
        val manifest = project.writePackageManifest()
        val makePri = project.writeBuildFile("fake-bad-makepri.exe", "not an executable")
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

        assertGradleFailure("Failed to generate application PRI") { task.stage() }
        assertFalse(Files.exists(task.outputDirectory.get().asFile.toPath().resolve("resources.pri")))
    }

    @Test
    fun application_package_task_rejects_invalid_appx_manifest() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-invalid-manifest"))
        val manifest = project.projectDir.toPath().resolve("InvalidPackage.appxmanifest")
        Files.writeString(manifest, """
            <Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10">
              <Identity Name="Contoso.App" Version="1.0" />
            </Package>
        """.trimIndent())
        val task = project.packageStageTask("stageInvalidManifestApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-invalid-manifest"))
            generateProjectPri.set(false)
            configureManifest(manifest)
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertContainsAll(message,
            "Invalid AppX manifest", "Identity must declare Publisher",
            "Version must use four numeric components",
            "manifest must contain a Properties element",
            "manifest must contain an Applications element",
        )
    }

    @Test
    fun application_package_task_rejects_incomplete_appx_properties_manifest() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-incomplete-properties-manifest"))
        val manifest = project.projectDir.toPath().resolve("IncompletePropertiesPackage.appxmanifest")
        Files.writeString(manifest, """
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
        """.trimIndent())
        val task = project.packageStageTask("stageIncompletePropertiesManifestPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-incomplete-properties-manifest"))
            generateProjectPri.set(false)
            configureManifest(manifest)
            makePriExecutable.set("")
        }

        assertGradleFailure("Properties must declare PublisherDisplayName", "Properties must declare Logo") { task.stage() }
    }

    @Test
    fun application_package_task_rejects_incomplete_appx_application_manifest() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-incomplete-application-manifest"))
        val manifest = project.projectDir.toPath().resolve("IncompleteApplicationPackage.appxmanifest")
        Files.writeString(manifest, """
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
        """.trimIndent())
        val task = project.packageStageTask("stageIncompleteApplicationManifestPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-incomplete-application-manifest"))
            generateProjectPri.set(false)
            configureManifest(manifest)
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertContainsAll(message,
            "Application[0] must declare Id", "Application[0] must declare Executable",
            "Application[0] must declare EntryPoint",
            "VisualElements must declare Square150x150Logo",
            "VisualElements must declare Square44x44Logo",
        )
    }

    @Test
    fun application_package_task_rejects_application_manifest_without_visual_elements() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-no-visual-elements-manifest"))
        val manifest = project.projectDir.toPath().resolve("NoVisualElementsPackage.appxmanifest")
        Files.writeString(manifest, """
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
        """.trimIndent())
        val task = project.packageStageTask("stageNoVisualElementsApplicationManifestPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-no-visual-elements-manifest"))
            generateProjectPri.set(false)
            configureManifest(manifest)
            makePriExecutable.set("")
        }

        assertGradleFailure("Application[0] must contain a VisualElements element") { task.stage() }
    }

    @Test
    fun application_package_task_stages_explicit_package_payloads() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-payload"))
        writeManifestPayloadReferences(runtimeAssets)
        val manifest = project.writePackageManifest()
        val appJar = project.buildPath("libs/app.jar")
        val nativePayload = project.projectDir.toPath().resolve("native/x64/component.dll")
        Files.createDirectories(appJar.parent)
        Files.createDirectories(nativePayload.parent)
        Files.writeString(appJar, "jar")
        Files.writeString(nativePayload, "dll")
        val task = project.packageStageTask("stageExplicitPayloadApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-explicit-payload"))
            generateProjectPri.set(false)
            configureManifest(manifest)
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
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-pri-overlap"))
        writeManifestPayloadReferences(runtimeAssets)
        val manifest = project.writePackageManifest()
        val packagePayload = project.projectDir.toPath().resolve("package/Assets/Logo.png")
        val priContent = project.projectDir.toPath().resolve("pri/Logo.png")
        Files.createDirectories(packagePayload.parent)
        Files.createDirectories(priContent.parent)
        Files.writeString(packagePayload, "package-content")
        Files.writeString(priContent, "pri-content")
        val makePriLog = project.buildPath("makepri-pri-overlap.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-pri-overlap.cmd"), makePriLog)
        val task = project.packageStageTask("stagePriOverlapApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-pri-overlap"))
            generateProjectPri.set(true)
            configureManifest(manifest)
            packagePayloadFiles.from(packagePayload)
            projectPriContentFiles.from(priContent)
            projectPriTargetPaths.put(packagePayload.toAbsolutePath().normalize().toString(), "Assets/Logo.png")
            projectPriTargetPaths.put(priContent.toAbsolutePath().normalize().toString(), "Assets/Logo.png")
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
        assertContainsAll(reportText, "\"target\":\"Assets/Logo.png\"", "\"origin\":\"project PRI content\"")
        assertContainsNone(reportText, "\"origin\":\"explicit packagePayload\"")
        assertTrue(Files.readString(makePriLog).contains("new"))
    }

    @Test
    fun application_package_task_stages_default_appx_resources_relative_to_appx_resources_root() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-default-appx-resources"))
        val appxResources = project.projectDir.toPath().resolve("appxResources")
        writeManifestPayloadReferences(appxResources)
        Files.writeString(appxResources.resolve("AppxManifest.xml"), appxManifestXml())
        Files.createDirectories(appxResources.resolve("WinUI3Package/themes"))
        Files.writeString(appxResources.resolve("WinUI3Package/themes/Generic.xaml"), "theme")
        val explicitExecutable = project.writeBuildFile("explicit/Contoso.exe", "explicit")

        val task = project.packageStageTask("stageDefaultAppxResourcesApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-default-appx-resources"))
            generateProjectPri.set(false)
            projectPriInitialPath.set("")
            defaultAppxResourceRoots.set(listOf(appxResources.toString()))
            minWindowsVersion.set("10.0.19041.0")
            maxVersionTested.set("10.0.26100.0")
            defaultAppxResourceFiles.from(project.fileTree(appxResources))
            packagePayloadFiles.from(explicitExecutable)
            projectPriTargetPaths.put(explicitExecutable.toAbsolutePath().normalize().toString(), "App/Contoso.exe")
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
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-missing-manifest-payload"))
        val manifest = project.writePackageManifest()
        val task = project.packageStageTask("stageMissingManifestPayloadApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-missing-manifest-payload"))
            generateProjectPri.set(false)
            configureManifest(manifest)
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertContainsAll(message,
            "Invalid AppX manifest payload references",
            "Properties Logo references missing package file: Assets/StoreLogo.png",
            "Executable references missing package file: App/Contoso.exe",
            "VisualElements Square150x150Logo references missing package file: Assets/Square150x150Logo.png",
            "VisualElements Square44x44Logo references missing package file: Assets/Square44x44Logo.png",
        )
    }

    @Test
    fun application_package_task_allows_only_a_declared_deferred_manifest_payload() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-deferred-manifest-payload"))
        writeManifestPayloadReferences(runtimeAssets)
        Files.delete(runtimeAssets.resolve("App/Contoso.exe"))
        val manifest = project.writePackageManifest("DeferredPayloadPackage.appxmanifest")
        val task = project.packageStageTask("stageDeferredManifestPayloadApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-deferred-manifest-payload"))
            generateProjectPri.set(false)
            configureManifest(manifest)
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
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-escaped-manifest-payload"))
        writeManifestPayloadReferences(runtimeAssets)
        val manifest = project.writePackageManifest("EscapedPayloadPackage.appxmanifest", xml = appxManifestXml(executable = "../Contoso.exe"))
        val task = project.packageStageTask("stageEscapedManifestPayloadApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-escaped-manifest-payload"))
            generateProjectPri.set(false)
            configureManifest(manifest)
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertContainsAll(message,
            "Invalid AppX manifest payload references",
            "Application[0] Executable must be a relative path inside the package root",
        )
    }

    @Test
    fun application_package_task_rejects_manifest_payload_absolute_path_with_field_context() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-absolute-manifest-payload"))
        writeManifestPayloadReferences(runtimeAssets)
        val manifest = project.writePackageManifest("AbsolutePayloadPackage.appxmanifest", xml = appxManifestXml(propertiesLogo = "/Assets/StoreLogo.png"))
        val task = project.packageStageTask("stageAbsoluteManifestPayloadApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-absolute-manifest-payload"))
            generateProjectPri.set(false)
            configureManifest(manifest)
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertContainsAll(message,
            "Invalid AppX manifest payload references",
            "Properties Logo must be a relative path inside the package root: /Assets/StoreLogo.png",
        )
    }

    @Test
    fun application_package_task_accepts_qualified_manifest_visual_asset_candidates() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.buildPath("runtime-assets-qualified-visual-assets")
        Files.createDirectories(runtimeAssets.resolve("App"))
        Files.createDirectories(runtimeAssets.resolve("Assets"))
        Files.writeString(runtimeAssets.resolve("App/Contoso.exe"), "exe")
        Files.write(runtimeAssets.resolve("Assets/StoreLogo.png"), byteArrayOf(0x50, 0x4e, 0x47))
        Files.write(runtimeAssets.resolve("Assets/Square150x150Logo.scale-200.png"), byteArrayOf(0x50, 0x4e, 0x47))
        Files.write(runtimeAssets.resolve("Assets/Square44x44Logo.targetsize-256.png"), byteArrayOf(0x50, 0x4e, 0x47))
        val manifest = project.writePackageManifest()
        val task = project.packageStageTask("stageQualifiedVisualAssetsApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-qualified-visual-assets"))
            generateProjectPri.set(false)
            configureManifest(manifest)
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
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-rooted-payload"))
        writeManifestPayloadReferences(runtimeAssets)
        val manifest = project.writePackageManifest()
        val payload = project.projectDir.toPath().resolve("src/package/App/app.jar")
        Files.createDirectories(payload.parent)
        Files.writeString(payload, "jar")
        val rootedTask = project.packageStageTask("stageRootedPayloadApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-rooted-payload"))
            generateProjectPri.set(false)
            configureManifest(manifest)
            packagePayloadFiles.from(payload)
            makePriExecutable.set("")
        }
        val fallbackTask = project.tasks.register("stageFallbackPayloadApplicationPackage", StageWinAppPackageTask::class.java) { registeredTask ->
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
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-missing-payload"))
        val manifest = project.writePackageManifest()
        val missingPayload = project.buildPath("libs/missing-app.jar")
        val task = project.packageStageTask("stageMissingPayloadApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-missing-payload"))
            generateProjectPri.set(false)
            configureManifest(manifest)
            packagePayloadFiles.from(missingPayload)
            projectPriTargetPaths.put(missingPayload.toAbsolutePath().normalize().toString(), "App/missing-app.jar")
            makePriExecutable.set("")
        }

        assertGradleFailure("Declared package payload does not exist") { task.stage() }
    }

    @Test
    fun application_package_task_rejects_invalid_explicit_package_payload_target_path() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-invalid-payload-target"))
        writeManifestPayloadReferences(runtimeAssets)
        val manifest = project.writePackageManifest()
        val payload = project.writeBuildFile("libs/app.jar", "jar")
        val task = project.packageStageTask("stageInvalidPackagePayloadTargetApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-invalid-payload-target"))
            generateProjectPri.set(false)
            configureManifest(manifest)
            packagePayloadFiles.from(payload)
            projectPriTargetPaths.put(payload.toAbsolutePath().normalize().toString(), "../escape.jar")
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertContainsAll(failure?.message.orEmpty(),
            "packagePayload target path must be a relative path inside the package root",
        )
        assertFalse(Files.exists(task.outputDirectory.get().asFile.toPath().resolve("escape.jar")))
    }

    @Test
    fun application_package_task_rejects_absolute_explicit_package_payload_target_path() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-absolute-payload-target"))
        writeManifestPayloadReferences(runtimeAssets)
        val manifest = project.writePackageManifest()
        val payload = project.writeBuildFile("libs/app.jar", "jar")
        val task = project.packageStageTask("stageAbsolutePackagePayloadTargetApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-absolute-payload-target"))
            generateProjectPri.set(false)
            configureManifest(manifest)
            packagePayloadFiles.from(payload)
            projectPriTargetPaths.put(payload.toAbsolutePath().normalize().toString(), "/App/app.jar")
            makePriExecutable.set("")
        }

        val failure = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertContainsAll(failure?.message.orEmpty(),
            "packagePayload target path must be a relative path inside the package root: /App/app.jar",
        )
        assertFalse(Files.exists(task.outputDirectory.get().asFile.toPath().resolve("App/app.jar")))
    }

    @Test
    fun application_package_task_rejects_missing_explicit_project_pri_inputs() {
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-missing-pri-input"))
        val manifest = project.writePackageManifest()
        val missingResource = project.buildPath("missing/Strings/en-US/Resources.resw")
        val task = project.packageStageTask("stageMissingProjectPriInputApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-missing-pri-input"))
            generateProjectPri.set(true)
            configureManifest(manifest)
            projectPriResourceFiles.from(missingResource)
            makePriExecutable.set("")
        }

        assertGradleFailure("Declared project PRI input does not exist") { task.stage() }
    }

    @Test
    fun package_application_task_invokes_winapp_cli_by_default() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.stagedPackage("staged-winapp-package")
        val winAppLog = project.buildPath("winapp-package.log")
        val winApp = writeFakeWinApp(project.buildPath("fake-winapp-package.cmd"), winAppLog)
        val outputFile = project.buildPath("packages/WinApp.msix")
        val task = project.packageTask("packageApplicationWithWinApp", packageRoot, outputFile) {
            generatePackage.set(true)
            makeAppxExecutable.set("")
            winAppCliExecutable.set(winApp.toString())
            offline.set(true)
        }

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
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.stagedPackage("staged-winapp-self-contained")
        val winAppLog = project.buildPath("winapp-self-contained.log")
        val winApp = writeFakeWinApp(project.buildPath("fake-winapp-self-contained.cmd"), winAppLog)
        val outputFile = project.buildPath("packages/WinAppSelfContained.msix")
        val task = project.packageTask("packageApplicationWithWinAppSelfContained", packageRoot, outputFile) {
            generatePackage.set(true)
            selfContained.set(true)
            makeAppxExecutable.set("")
            winAppCliExecutable.set(winApp.toString())
            offline.set(true)
        }

        task.pack()

        assertTrue(Files.isRegularFile(outputFile))
        assertTrue(readFakeToolArguments(winAppLog).contains("--self-contained"))
    }

    @Test
    fun package_application_task_invokes_makeappx_for_staged_package_root() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.stagedPackage("staged-appx")
        Files.writeString(packageRoot.resolve("resources.pri"), "pri")
        val makeAppxLog = project.buildPath("makeappx.log")
        val makeAppx = writeFakeMakeAppx(project.buildPath("fake-makeappx.cmd"), makeAppxLog)
        val outputFile = project.buildPath("packages/Contoso.msix")
        val task = project.packageTask("packageApplication", packageRoot, outputFile) {
            generatePackage.set(true)
            makeAppxExecutable.set(makeAppx.toString())
        }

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
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.stagedPackage("staged-appx-self-output")
        val makeAppxLog = project.buildPath("makeappx-self-output.log")
        val makeAppx = writeFakeMakeAppx(project.buildPath("fake-makeappx-self-output.cmd"), makeAppxLog)
        val outputFile = packageRoot.resolve("Contoso.msix")
        val task = project.packageTask("packageApplicationWithSelfIncludedOutput", packageRoot, outputFile) {
            generatePackage.set(true)
            makeAppxExecutable.set(makeAppx.toString())
        }

        assertGradleFailure("package output is inside the staged package root") { task.pack() }
        assertFalse(Files.exists(outputFile))
        assertFalse(Files.exists(makeAppxLog))
    }

    @Test
    fun package_application_task_rejects_non_appx_msix_output_extension() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.stagedPackage("staged-appx-invalid-output-extension")
        val makeAppxLog = project.buildPath("makeappx-invalid-output-extension.log")
        val makeAppx = writeFakeMakeAppx(project.buildPath("fake-makeappx-invalid-output-extension.cmd"), makeAppxLog)
        val outputFile = project.buildPath("packages/Contoso.zip")
        val task = project.packageTask("packageApplicationWithInvalidOutputExtension", packageRoot, outputFile) {
            generatePackage.set(true)
            makeAppxExecutable.set(makeAppx.toString())
        }

        assertGradleFailure("package file must end with .appx or .msix") { task.pack() }
        assertFalse(Files.exists(outputFile))
        assertFalse(Files.exists(makeAppxLog))
    }

    @Test
    fun package_application_task_does_not_delete_output_when_generation_is_disabled() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageRoot = Files.createDirectories(project.buildPath("staged-appx-generation-disabled"))
        val outputFile = project.writeBuildFile("packages/GenerationDisabled.msix", "existing-msix")
        val task = project.packageTask("packageApplicationWithGenerationDisabled", packageRoot, outputFile) {
            generatePackage.set(false)
            makeAppxExecutable.set(project.projectDir.toPath().resolve("missing-makeappx.exe").toString())
        }

        task.pack()

        assertEquals("existing-msix", Files.readString(outputFile))
    }

    @Test
    fun package_application_task_skips_missing_inputs_when_generation_is_disabled() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.buildPath("staged-appx-generation-disabled-missing")
        val outputFile = project.writeBuildFile("packages/GenerationDisabledMissing.msix", "existing-msix")
        val task = project.packageTask("packageApplicationWithGenerationDisabledMissingInputs", packageRoot, outputFile) {
            generatePackage.set(false)
            makeAppxExecutable.set(project.projectDir.toPath().resolve("missing-makeappx.exe").toString())
        }

        task.pack()

        assertFalse(Files.exists(packageRoot))
        assertEquals("existing-msix", Files.readString(outputFile))
    }

    @Test
    fun package_application_task_fails_when_manifest_is_missing() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageRoot = Files.createDirectories(project.buildPath("staged-appx-no-manifest"))
        val outputFile = project.buildPath("packages/NoManifest.msix")
        val task = project.packageTask("packageApplicationWithoutManifest", packageRoot, outputFile) {
            generatePackage.set(true)
            makeAppxExecutable.set(project.projectDir.toPath().resolve("fake-makeappx.cmd").toString())
        }

        assertGradleFailure("AppxManifest.xml was not staged") { task.pack() }
        assertFalse(Files.exists(outputFile))
    }

    @Test
    fun package_application_task_fails_when_manifest_payload_is_missing() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageRoot = Files.createDirectories(project.buildPath("staged-appx-missing-payload"))
        Files.writeString(packageRoot.resolve("AppxManifest.xml"), appxManifestXml())
        val makeAppxLog = project.buildPath("makeappx-missing-payload.log")
        val makeAppx = writeFakeMakeAppx(project.buildPath("fake-makeappx-missing-payload.cmd"), makeAppxLog)
        val outputFile = project.buildPath("packages/MissingPayload.msix")
        val task = project.packageTask("packageApplicationWithMissingManifestPayload", packageRoot, outputFile) {
            generatePackage.set(true)
            makeAppxExecutable.set(makeAppx.toString())
        }

        val failure = runCatching { task.pack() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertContainsAll(message,
            "AppxManifest.xml is invalid",
            "Properties Logo references missing package file: Assets/StoreLogo.png",
            "Executable references missing package file: App/Contoso.exe",
        )
        assertFalse(Files.exists(outputFile))
        assertFalse(Files.exists(makeAppxLog))
    }

    @Test
    fun package_application_task_fails_when_makeappx_is_missing() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.stagedPackage("staged-appx-missing-makeappx")
        val outputFile = project.buildPath("packages/MissingMakeAppx.msix")
        val task = project.packageTask("packageApplicationWithoutMakeAppx", packageRoot, outputFile) {
            generatePackage.set(true)
            makeAppxExecutable.set(project.projectDir.toPath().resolve("missing-makeappx.exe").toString())
        }

        assertGradleFailure("makeappx.exe was not found") { task.pack() }
        assertFalse(Files.exists(outputFile))
    }

    @Test
    fun package_application_task_fails_when_makeappx_does_not_write_output() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.stagedPackage("staged-appx-empty-makeappx")
        val makeAppx = writeFakeMakeAppxWithoutOutput(project.buildPath("fake-makeappx-no-output.cmd"))
        val outputFile = project.buildPath("packages/NoOutput.msix")
        val task = project.packageTask("packageApplicationWithoutMakeAppxOutput", packageRoot, outputFile) {
            generatePackage.set(true)
            makeAppxExecutable.set(makeAppx.toString())
        }

        assertGradleFailure("did not create appx/msix package") { task.pack() }
        assertFalse(Files.exists(outputFile))
    }

    @Test
    fun package_application_task_fails_when_makeappx_cannot_start() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.stagedPackage("staged-appx-bad-makeappx")
        val makeAppx = project.writeBuildFile("fake-bad-makeappx.exe", "not an executable")
        val outputFile = project.buildPath("packages/BadMakeAppx.msix")
        val task = project.packageTask("packageApplicationWithBadMakeAppx", packageRoot, outputFile) {
            generatePackage.set(true)
            makeAppxExecutable.set(makeAppx.toString())
        }

        assertGradleFailure("Failed to create appx/msix package") { task.pack() }
        assertFalse(Files.exists(outputFile))
    }

    @Test
    fun verify_application_package_task_invokes_winapp_tool_makeappx_by_default() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.writeBuildFile("packages/WinAppVerify.msix", "msix")
        val winAppLog = project.buildPath("winapp-verify.log")
        val winApp = writeFakeWinApp(project.buildPath("fake-winapp-verify.cmd"), winAppLog)
        val markerFile = project.buildPath("packages/WinAppVerify.marker")
        val unpackRoot = project.buildPath("winapp-verify-unpack")
        val task = project.verifyTask("verifyApplicationPackageWithWinApp", packageFile, markerFile, unpackRoot) {
            verifyPackage.set(true)
            makeAppxExecutable.set("")
            winAppCliExecutable.set(winApp.toString())
            offline.set(true)
        }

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
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.writeBuildFile("packages/Contoso.msix", "msix")
        val makeAppxLog = project.buildPath("makeappx-verify.log")
        val makeAppx = writeFakeMakeAppx(project.buildPath("fake-makeappx-verify.cmd"), makeAppxLog)
        val markerFile = project.buildPath("packages/Contoso.verify.marker")
        val unpackRoot = project.buildPath("verify-unpack")
        val task = project.verifyTask("verifyApplicationPackage", packageFile, markerFile, unpackRoot) {
            verifyPackage.set(true)
            makeAppxExecutable.set(makeAppx.toString())
        }

        task.verify()

        assertTrue(Files.isRegularFile(markerFile))
        val marker = Files.readString(markerFile)
        assertContainsAll(marker,
            "verified=true", "packageName=Contoso.msix",
            "packageSha256=a1788eec2ed752ba57ac08832710129e67b47ef2704c83466bb6fa12eb855dbe",
        )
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
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.writeBuildFile("packages/VerifyDisabled.msix", "msix")
        val markerFile = project.buildPath("packages/VerifyDisabled.verify.marker")
        Files.writeString(markerFile, "existing-marker")
        val unpackRoot = project.buildPath("verify-unpack-disabled")
        val task = project.verifyTask("verifyApplicationPackageDisabled", packageFile, markerFile, unpackRoot) {
            verifyPackage.set(false)
            makeAppxExecutable.set(project.projectDir.toPath().resolve("missing-makeappx.exe").toString())
        }

        task.verify()

        assertEquals("existing-marker", Files.readString(markerFile))
        assertFalse(Files.exists(unpackRoot))
    }

    @Test
    fun verify_application_package_task_skips_missing_input_when_verification_is_disabled() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.buildPath("packages/MissingVerifyDisabled.msix")
        val markerFile = project.writeBuildFile("packages/MissingVerifyDisabled.verify.marker", "existing-marker")
        val unpackRoot = project.buildPath("verify-unpack-missing-disabled")
        val task = project.verifyTask("verifyMissingApplicationPackageDisabled", packageFile, markerFile, unpackRoot) {
            verifyPackage.set(false)
            makeAppxExecutable.set(project.projectDir.toPath().resolve("missing-makeappx.exe").toString())
        }

        task.verify()

        assertFalse(Files.exists(packageFile))
        assertEquals("existing-marker", Files.readString(markerFile))
        assertFalse(Files.exists(unpackRoot))
    }

    @Test
    fun verify_application_package_task_rejects_non_appx_msix_input_extension() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.writeBuildFile("packages/Contoso.zip", "not-msix")
        val markerFile = project.buildPath("packages/Contoso.verify.marker")
        val unpackRoot = project.buildPath("verify-unpack-invalid-extension")
        val makeAppxLog = project.buildPath("makeappx-verify-invalid-extension.log")
        val makeAppx = writeFakeMakeAppx(project.buildPath("fake-makeappx-verify-invalid-extension.cmd"), makeAppxLog)
        val task = project.verifyTask("verifyApplicationPackageWithInvalidExtension", packageFile, markerFile, unpackRoot) {
            verifyPackage.set(true)
            makeAppxExecutable.set(makeAppx.toString())
        }

        assertGradleFailure("package file must end with .appx or .msix") { task.verify() }
        assertFalse(Files.exists(markerFile))
        assertFalse(Files.exists(makeAppxLog))
    }

    @Test
    fun verify_application_package_task_fails_when_package_is_missing() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.buildPath("packages/MissingVerify.msix")
        val markerFile = project.buildPath("packages/MissingVerify.verify.marker")
        val unpackRoot = project.buildPath("verify-unpack-missing")
        val makeAppxLog = project.buildPath("makeappx-verify-missing.log")
        val makeAppx = writeFakeMakeAppx(project.buildPath("fake-makeappx-verify-missing.cmd"), makeAppxLog)
        val task = project.verifyTask("verifyMissingApplicationPackage", packageFile, markerFile, unpackRoot) {
            verifyPackage.set(true)
            makeAppxExecutable.set(makeAppx.toString())
        }

        assertGradleFailure("package file does not exist") { task.verify() }
        assertFalse(Files.exists(markerFile))
        assertFalse(Files.exists(unpackRoot))
        assertFalse(Files.exists(makeAppxLog))
    }

    @Test
    fun verify_application_package_task_fails_when_unpacked_manifest_is_missing() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.writeBuildFile("packages/NoManifest.msix", "msix")
        val makeAppx = writeFakeMakeAppxUnpackWithoutManifest(project.buildPath("fake-makeappx-unpack-no-manifest.cmd"))
        val markerFile = project.buildPath("packages/NoManifest.verify.marker")
        val unpackRoot = project.buildPath("verify-unpack-no-manifest")
        val task = project.verifyTask("verifyApplicationPackageWithoutUnpackedManifest", packageFile, markerFile, unpackRoot) {
            verifyPackage.set(true)
            makeAppxExecutable.set(makeAppx.toString())
        }

        assertGradleFailure("did not unpack an AppxManifest.xml") { task.verify() }
        assertFalse(Files.exists(markerFile))
    }

    @Test
    fun verify_application_package_task_fails_when_makeappx_cannot_start() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.writeBuildFile("packages/BadMakeAppxVerify.msix", "msix")
        val makeAppx = project.writeBuildFile("fake-bad-makeappx-verify.exe", "not an executable")
        val markerFile = project.buildPath("packages/BadMakeAppxVerify.verify.marker")
        val unpackRoot = project.buildPath("verify-unpack-bad-makeappx")
        val task = project.verifyTask("verifyApplicationPackageWithBadMakeAppx", packageFile, markerFile, unpackRoot) {
            verifyPackage.set(true)
            makeAppxExecutable.set(makeAppx.toString())
        }

        assertGradleFailure("Failed to verify appx/msix package") { task.verify() }
        assertFalse(Files.exists(markerFile))
    }

    @Test
    fun verify_application_package_task_fails_when_makeappx_unpack_returns_error() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.writeBuildFile("packages/Malformed.msix", "malformed-msix")
        val makeAppx = writeFailingFakeMakeAppx(project.buildPath("fake-failing-makeappx-verify.cmd"))
        val markerFile = project.buildPath("packages/Malformed.verify.marker")
        val unpackRoot = project.buildPath("verify-unpack-malformed")
        val task = project.verifyTask("verifyMalformedApplicationPackage", packageFile, markerFile, unpackRoot) {
            verifyPackage.set(true)
            makeAppxExecutable.set(makeAppx.toString())
        }

        assertGradleFailure("Failed to verify appx/msix package") { task.verify() }
        assertFalse(Files.exists(markerFile))
    }

    @Test
    fun verify_application_package_task_fails_when_unpacked_manifest_payload_is_missing() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.writeBuildFile("packages/MissingPayload.msix", "msix")
        val makeAppx = writeFakeMakeAppxUnpackWithoutPayload(project.buildPath("fake-makeappx-unpack-no-payload.cmd"))
        val markerFile = project.buildPath("packages/MissingPayload.verify.marker")
        val unpackRoot = project.buildPath("verify-unpack-no-payload")
        val task = project.verifyTask("verifyApplicationPackageWithoutUnpackedPayload", packageFile, markerFile, unpackRoot) {
            verifyPackage.set(true)
            makeAppxExecutable.set(makeAppx.toString())
        }

        val failure = runCatching { task.verify() }.exceptionOrNull()

        assertTrue(failure is GradleException)
        val message = failure?.message.orEmpty()
        assertContainsAll(message,
            "contains an invalid AppxManifest.xml",
            "Properties Logo references missing package file: Assets/StoreLogo.png",
            "Executable references missing package file: App/Contoso.exe",
        )
        assertFalse(Files.exists(markerFile))
    }

    @Test
    fun sign_application_package_task_invokes_signtool_for_packaged_msix() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.writeBuildFile("packages/Contoso.msix", "unsigned-msix")
        val signToolLog = project.buildPath("signtool.log")
        val signTool = writeFakeSignTool(project.buildPath("fake-signtool.cmd"), signToolLog)
        val signedPackage = project.buildPath("packages/Contoso-signed.msix")
        val task = project.signTask("signApplicationPackage", inputPackage, signedPackage) {
            signPackage.set(true)
            signToolExecutable.set(signTool.toString())
            signingCertificateThumbprint.set("ABCDEF123456")
            signingTimestampUrl.set("http://timestamp.example.test")
        }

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
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.writeBuildFile("packages/CertificateFile.msix", "unsigned-msix")
        val certificate = project.writeBuildFile("certificates/test-signing.pfx", "pfx")
        val signToolLog = project.buildPath("signtool-certificate-file.log")
        val signTool = writeFakeSignTool(project.buildPath("fake-signtool-certificate-file.cmd"), signToolLog)
        val signedPackage = project.buildPath("packages/CertificateFile-signed.msix")
        val task = project.signTask("signApplicationPackageWithCertificateFile", inputPackage, signedPackage) {
            signPackage.set(true)
            signToolExecutable.set(signTool.toString())
            signingCertificateFile.set(project.layout.file(project.provider { certificate.toFile() }))
            signingCertificateThumbprint.set("ABCDEF123456")
            signingCertificatePassword.set("secret")
        }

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
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.buildPath("packages/UnsignedDisabled.msix")
        val signedPackage = project.buildPath("packages/UnsignedDisabled-signed.msix")
        Files.createDirectories(inputPackage.parent)
        Files.writeString(inputPackage, "unsigned-msix")
        Files.writeString(signedPackage, "existing-signed-msix")
        val task = project.signTask("skipDisabledApplicationPackageSigning", inputPackage, signedPackage) {
            signPackage.set(false)
            signToolExecutable.set(project.projectDir.toPath().resolve("missing-signtool.exe").toString())
            signingCertificateThumbprint.set("")
        }

        task.sign()

        assertEquals("existing-signed-msix", Files.readString(signedPackage))
    }

    @Test
    fun sign_application_package_task_skips_missing_input_when_signing_is_disabled() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.buildPath("packages/MissingUnsignedDisabled.msix")
        val signedPackage = project.writeBuildFile("packages/MissingUnsignedDisabled-signed.msix", "existing-signed-msix")
        val task = project.signTask("skipDisabledMissingInputApplicationPackageSigning", inputPackage, signedPackage) {
            signPackage.set(false)
            signToolExecutable.set(project.projectDir.toPath().resolve("missing-signtool.exe").toString())
            signingCertificateThumbprint.set("")
        }

        task.sign()

        assertFalse(Files.exists(inputPackage))
        assertEquals("existing-signed-msix", Files.readString(signedPackage))
    }

    @Test
    fun sign_application_package_task_rejects_non_appx_msix_package_extension() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.writeBuildFile("packages/Unsigned.zip", "unsigned")
        val signedPackage = project.buildPath("packages/Unsigned-signed.msix")
        val signToolLog = project.buildPath("signtool-invalid-extension.log")
        val signTool = writeFakeSignTool(project.buildPath("fake-signtool-invalid-extension.cmd"), signToolLog)
        val task = project.signTask("signApplicationPackageWithInvalidExtension", inputPackage, signedPackage) {
            signPackage.set(true)
            signToolExecutable.set(signTool.toString())
            signingCertificateThumbprint.set("ABCDEF123456")
        }

        assertGradleFailure("package file must end with .appx or .msix") { task.sign() }
        assertFalse(Files.exists(signedPackage))
        assertFalse(Files.exists(signToolLog))
    }

    @Test
    fun sign_application_package_task_rejects_non_appx_msix_output_extension() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.writeBuildFile("packages/Unsigned.msix", "unsigned-msix")
        val signedPackage = project.buildPath("packages/Unsigned-signed.zip")
        val signToolLog = project.buildPath("signtool-invalid-output-extension.log")
        val signTool = writeFakeSignTool(project.buildPath("fake-signtool-invalid-output-extension.cmd"), signToolLog)
        val task = project.signTask("signApplicationPackageWithInvalidOutputExtension", inputPackage, signedPackage) {
            signPackage.set(true)
            signToolExecutable.set(signTool.toString())
            signingCertificateThumbprint.set("ABCDEF123456")
        }

        assertGradleFailure("package file must end with .appx or .msix") { task.sign() }
        assertFalse(Files.exists(signedPackage))
        assertFalse(Files.exists(signToolLog))
    }

    @Test
    fun sign_application_package_task_rejects_same_input_and_output_package() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.writeBuildFile("packages/SamePackage.msix", "unsigned-msix")
        val signTool = writeFakeSignTool(
            project.buildPath("fake-signtool-same-package.cmd"),
            project.buildPath("signtool-same-package.log"),
        )
        val task = project.signTask("signApplicationPackageSameInputOutput", inputPackage, inputPackage) {
            signPackage.set(true)
            signToolExecutable.set(signTool.toString())
            signingCertificateThumbprint.set("ABCDEF123456")
        }

        assertGradleFailure("signed output file must be different") { task.sign() }
        assertEquals("unsigned-msix", Files.readString(inputPackage))
    }

    @Test
    fun sign_application_package_task_fails_when_signtool_is_missing() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.writeBuildFile("packages/MissingSignTool.msix", "unsigned-msix")
        val signedPackage = project.buildPath("packages/MissingSignTool-signed.msix")
        val task = project.signTask("signApplicationPackageWithoutSignTool", inputPackage, signedPackage) {
            signPackage.set(true)
            signToolExecutable.set(project.projectDir.toPath().resolve("missing-signtool.exe").toString())
            signingCertificateThumbprint.set("ABCDEF123456")
        }

        assertGradleFailure("signtool.exe was not found") { task.sign() }
        assertFalse(Files.exists(signedPackage))
    }

    @Test
    fun sign_application_package_task_fails_when_input_package_is_missing() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.buildPath("packages/MissingInput.msix")
        val signToolLog = project.buildPath("signtool-missing-input.log")
        val signTool = writeFakeSignTool(project.buildPath("fake-signtool-missing-input.cmd"), signToolLog)
        val signedPackage = project.buildPath("packages/MissingInput-signed.msix")
        val task = project.signTask("signMissingApplicationPackage", inputPackage, signedPackage) {
            signPackage.set(true)
            signToolExecutable.set(signTool.toString())
            signingCertificateThumbprint.set("ABCDEF123456")
        }

        assertGradleFailure("package file does not exist") { task.sign() }
        assertFalse(Files.exists(signedPackage))
        assertFalse(Files.exists(signToolLog))
    }

    @Test
    fun sign_application_package_task_fails_when_certificate_file_is_missing() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.writeBuildFile("packages/MissingCertificate.msix", "unsigned-msix")
        val signToolLog = project.buildPath("signtool-missing-certificate.log")
        val signTool = writeFakeSignTool(project.buildPath("fake-signtool-missing-certificate.cmd"), signToolLog)
        val missingCertificate = project.buildPath("certificates/missing.pfx")
        val signedPackage = project.buildPath("packages/MissingCertificate-signed.msix")
        val task = project.signTask("signApplicationPackageWithMissingCertificate", inputPackage, signedPackage) {
            signPackage.set(true)
            signToolExecutable.set(signTool.toString())
            signingCertificateFile.set(project.layout.file(project.provider { missingCertificate.toFile() }))
            signingCertificateThumbprint.set("")
            signingCertificatePassword.set("secret")
        }

        assertGradleFailure("signing certificate file does not exist") { task.sign() }
        assertFalse(Files.exists(signedPackage))
        assertFalse(Files.exists(signToolLog))
    }

    @Test
    fun sign_application_package_task_fails_when_signtool_cannot_start() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.writeBuildFile("packages/BadSignTool.msix", "unsigned-msix")
        val signTool = project.writeBuildFile("fake-bad-signtool.exe", "not an executable")
        val signedPackage = project.buildPath("packages/BadSignTool-signed.msix")
        val task = project.signTask("signApplicationPackageWithBadSignTool", inputPackage, signedPackage) {
            signPackage.set(true)
            signToolExecutable.set(signTool.toString())
            signingCertificateThumbprint.set("ABCDEF123456")
        }

        assertGradleFailure("Failed to sign appx/msix package") { task.sign() }
        assertFalse(Files.exists(signedPackage))
    }

    @Test
    fun sign_application_package_task_fails_when_signtool_returns_error() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val inputPackage = project.writeBuildFile("packages/FailedSign.msix", "unsigned-msix")
        val signTool = writeFailingFakeSignTool(project.buildPath("fake-failing-signtool.cmd"))
        val signedPackage = project.buildPath("packages/FailedSign-signed.msix")
        val task = project.signTask("signApplicationPackageWithFailingSignTool", inputPackage, signedPackage) {
            signPackage.set(true)
            signToolExecutable.set(signTool.toString())
            signingCertificateThumbprint.set("ABCDEF123456")
        }

        assertGradleFailure("Failed to sign appx/msix package") { task.sign() }
        assertFalse(Files.exists(signedPackage))
    }

    @Test
    fun install_application_package_task_invokes_add_appx_package() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.buildPath("packages/Contoso.msix")
        Files.createDirectories(packageFile.parent)
        writeInstallTestPackage(packageFile)
        val powershellLog = project.buildPath("powershell-install.log")
        val powershell = writeFakePowerShell(project.buildPath("fake-powershell.cmd"), powershellLog)
        val task = project.installTask("installApplicationPackage", packageFile) {
            installPackage.set(true)
            powerShellExecutable.set(powershell.toString())
        }

        task.install()

        val powershellArgs = readFakeToolArguments(powershellLog)
        assertTrue(powershellArgs.contains("-NoLogo"))
        assertTrue(powershellArgs.contains("-NoProfile"))
        assertTrue(powershellArgs.contains("-NonInteractive"))
        val command = powershellArgs.getOrNull(powershellArgs.indexOf("-Command") + 1).orEmpty().replace("\\", "/")
        assertContainsAll(command, "Add-AppxPackage", "Contoso.msix", "-ForceApplicationShutdown")
    }

    @Test
    fun install_application_package_task_skips_missing_inputs_when_install_is_disabled() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.buildPath("packages/InstallDisabled.msix")
        val powershellLog = project.buildPath("powershell-install-disabled.log")
        val powershell = writeFakePowerShell(project.buildPath("fake-powershell-install-disabled.cmd"), powershellLog)
        val task = project.installTask("installApplicationPackageDisabled", packageFile) {
            installPackage.set(false)
            powerShellExecutable.set(powershell.toString())
        }

        task.install()

        assertFalse(Files.exists(packageFile))
        assertFalse(Files.exists(powershellLog))
    }

    @Test
    fun install_application_package_task_fails_when_package_is_missing() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.buildPath("packages/MissingInstall.msix")
        val powershellLog = project.buildPath("powershell-missing-install.log")
        val powershell = writeFakePowerShell(project.buildPath("fake-powershell-missing-install.cmd"), powershellLog)
        val task = project.installTask("installMissingApplicationPackage", packageFile) {
            installPackage.set(true)
            powerShellExecutable.set(powershell.toString())
        }

        assertGradleFailure("package file does not exist") { task.install() }
        assertFalse(Files.exists(powershellLog))
    }

    @Test
    fun install_application_package_task_rejects_non_appx_msix_package_extension() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.writeBuildFile("packages/Contoso.zip", "not-msix")
        val powershellLog = project.buildPath("powershell-install-invalid-extension.log")
        val powershell = writeFakePowerShell(project.buildPath("fake-powershell-invalid-extension.cmd"), powershellLog)
        val task = project.installTask("installApplicationPackageWithInvalidExtension", packageFile) {
            installPackage.set(true)
            powerShellExecutable.set(powershell.toString())
        }

        assertGradleFailure("package file must end with .appx or .msix") { task.install() }
        assertFalse(Files.exists(powershellLog))
    }

    @Test
    fun install_application_package_task_fails_when_powershell_cannot_start() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.buildPath("packages/MissingPowerShell.msix")
        Files.createDirectories(packageFile.parent)
        writeInstallTestPackage(packageFile)
        val task = project.installTask("installApplicationPackageWithoutPowerShell", packageFile) {
            installPackage.set(true)
            powerShellExecutable.set(project.projectDir.toPath().resolve("missing-powershell.exe").toString())
        }

        assertGradleFailure("Failed to install appx/msix package") { task.install() }
    }

    @Test
    fun install_application_package_task_fails_when_add_appx_package_fails() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val packageFile = project.buildPath("packages/FailedInstall.msix")
        Files.createDirectories(packageFile.parent)
        writeInstallTestPackage(packageFile)
        val powershell = writeFailingFakePowerShell(project.buildPath("fake-failing-powershell.cmd"))
        val task = project.installTask("installFailingApplicationPackage", packageFile) {
            installPackage.set(true)
            powerShellExecutable.set(powershell.toString())
        }

        assertGradleFailure("Failed to install appx/msix package") { task.install() }
    }

    @Test
    fun application_package_task_writes_project_pri_configuration_input_resfiles() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.buildPath("runtime-assets-input")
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
        val makePriLog = project.buildPath("makepri-config-inputs.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-config-inputs.cmd"), makePriLog)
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
            listOf("Appx/Assets/Logo.png", "Appx/Views/CompiledPage.xaml", "Appx/Views/MainPage.xaml"),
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
        assertContainsAll(priConfig,
            "resources.resfiles", "pri.resfiles", "embed.resfiles", "type=\"RESFILES\"",
            "type=\"RESW\"", "type=\"PRI\"", "type=\"EMBEDFILES\"",
        )
        assertTrue(priConfig.contains("name=\"Language\"") && priConfig.contains("value=\"en-US\""))
        assertTrue(priConfig.contains("name=\"Scale\"") && priConfig.contains("value=\"100\""))
        val makePriCalls = Files.readString(makePriLog)
        assertContainsNone(makePriCalls, "createconfig")
        assertContainsAll(makePriCalls, "new")
    }

    @Test
    fun application_package_task_keeps_appx_resource_resw_out_of_final_payload() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-appx-resw"))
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
        val makePriLog = project.buildPath("makepri-appx-resw.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-appx-resw.cmd"), makePriLog)
        val task = project.tasks.register("stageAppxResourceReswApplicationPackage", StageWinAppPackageTask::class.java) { registeredTask ->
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
        assertTrue(Files.isRegularFile(task.temporaryDir.toPath().resolve("project-pri/Strings/en-US/Resources.resw")))
        val report = project.buildPath("kotlin-winrt/reports/appx-resource-resolution.json")
        assertFalse(Files.readString(report).contains("Resources.resw"))
        assertFalse(Files.readString(report).contains("Control.xaml"))
        assertTrue(Files.readString(makePriLog).contains("new"))
    }

    @Test
    fun project_pri_full_index_config_is_accepted_by_real_makepri() {
        if (!isWindows) return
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
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val image = project.projectDir.toPath().resolve("Assets/Logo.png")
        Files.createDirectories(image.parent)
        Files.write(image, byteArrayOf(0x50, 0x4e, 0x47))
        val makePriLog = project.buildPath("makepri-default-content.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-default-content.cmd"), makePriLog)
        val task = project.runtimeAssetsTask("stageDefaultContentPriAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("pri-default-content-assets"))
            generateProjectPri.set(true)
            projectPriIndexName.set("Contoso.App")
            projectPriInitialPath.set("Appx")
            projectPriDefaultLanguage.set("en-US")
            projectPriDefaultQualifiers.set(listOf("scale-100"))
            enableDefaultProjectPriResources.set(true)
            defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            defaultProjectPriContentFiles.from(
                project.fileTree(project.projectDir) { spec -> spec.include("**/*.png") },
            )
            makePriExecutable.set(makePri.toString())
            windowsSdkVersion.set("")
            dependencyIdentityFiles.from(project.files())
        }

        task.stage()

        assertTrue(Files.isRegularFile(task.temporaryDir.toPath().resolve("project-pri/Appx/Assets/Logo.png")))
        val makePriCalls = Files.readString(makePriLog)
        assertContainsAll(makePriCalls, "new")
    }

    @Test
    fun runtime_assets_task_stages_explicit_project_content_resources_relative_to_project_root() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val image = project.projectDir.toPath().resolve("Assets/Splash.jpg")
        Files.createDirectories(image.parent)
        Files.write(image, byteArrayOf(0x4a, 0x50, 0x47))
        val makePriLog = project.buildPath("makepri-explicit-content.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-explicit-content.cmd"), makePriLog)
        val task = project.runtimeAssetsTask("stageExplicitContentPriAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("pri-explicit-content-assets"))
            generateProjectPri.set(true)
            projectPriIndexName.set("Contoso.App")
            projectPriInitialPath.set("Appx")
            projectPriDefaultLanguage.set("en-US")
            projectPriDefaultQualifiers.set(listOf("scale-100"))
            enableDefaultProjectPriResources.set(false)
            defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            projectPriContentFiles.from(image)
            makePriExecutable.set(makePri.toString())
            windowsSdkVersion.set("")
            dependencyIdentityFiles.from(project.files())
        }

        task.stage()

        assertTrue(Files.isRegularFile(task.temporaryDir.toPath().resolve("project-pri/Appx/Assets/Splash.jpg")))
        val makePriCalls = Files.readString(makePriLog)
        assertContainsAll(makePriCalls, "new")
    }

    @Test
    fun runtime_assets_task_stages_default_project_xaml_layout_resources() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val appXaml = project.projectDir.toPath().resolve("App.xaml")
        val pageXaml = project.projectDir.toPath().resolve("Views/MainPage.xaml")
        Files.createDirectories(pageXaml.parent)
        Files.writeString(appXaml, "<Application />")
        Files.writeString(pageXaml, "<Page />")
        val makePriLog = project.buildPath("makepri-default-xaml.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-default-xaml.cmd"), makePriLog)
        val task = project.runtimeAssetsTask("stageDefaultXamlPriAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("pri-default-xaml-assets"))
            generateProjectPri.set(true)
            projectPriIndexName.set("Contoso.App")
            projectPriInitialPath.set("Appx")
            projectPriDefaultLanguage.set("en-US")
            projectPriDefaultQualifiers.set(listOf("scale-100"))
            enableDefaultProjectPriResources.set(true)
            defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            defaultProjectPriLayoutFiles.from(
                project.fileTree(project.projectDir) { spec -> spec.include("**/*.xaml") },
            )
            makePriExecutable.set(makePri.toString())
            windowsSdkVersion.set("")
            dependencyIdentityFiles.from(project.files())
        }

        task.stage()

        assertTrue(Files.isRegularFile(task.temporaryDir.toPath().resolve("project-pri/Appx/App.xaml")))
        assertTrue(Files.isRegularFile(task.temporaryDir.toPath().resolve("project-pri/Appx/Views/MainPage.xaml")))
        val makePriCalls = Files.readString(makePriLog)
        assertContainsAll(makePriCalls, "new")
    }

    @Test
    fun runtime_assets_task_prefers_xbf_over_matching_xaml_layout_resources() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val pageXaml = project.projectDir.toPath().resolve("Views/CompiledPage.xaml")
        val pageXbf = project.projectDir.toPath().resolve("Views/CompiledPage.xbf")
        Files.createDirectories(pageXaml.parent)
        Files.writeString(pageXaml, "<Page />")
        Files.write(pageXbf, byteArrayOf(0x58, 0x42, 0x46))
        val makePriLog = project.buildPath("makepri-layout-xbf.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-layout-xbf.cmd"), makePriLog)
        val task = project.runtimeAssetsTask("stageXbfPriAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("pri-layout-xbf-assets"))
            generateProjectPri.set(true)
            projectPriIndexName.set("Contoso.App")
            projectPriInitialPath.set("Appx")
            projectPriDefaultLanguage.set("en-US")
            projectPriDefaultQualifiers.set(listOf("scale-100"))
            enableDefaultProjectPriResources.set(true)
            defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            defaultProjectPriLayoutFiles.from(
                project.fileTree(project.projectDir) { spec ->
                    spec.include("**/*.xaml")
                    spec.include("**/*.xbf")
                },
            )
            makePriExecutable.set(makePri.toString())
            windowsSdkVersion.set("")
            dependencyIdentityFiles.from(project.files())
        }

        task.stage()

        assertFalse(Files.exists(task.temporaryDir.toPath().resolve("project-pri/Appx/Views/CompiledPage.xaml")))
        assertTrue(
            Files.isRegularFile(task.temporaryDir.toPath().resolve("project-pri/embed/Appx/Views/CompiledPage.xbf")),
        )
        assertTrue(
            Files.readString(task.temporaryDir.toPath().resolve("project-pri-config/embed/embed.resfiles"))
                .contains("Appx/Views/CompiledPage.xbf"),
        )
        val makePriCalls = Files.readString(makePriLog)
        assertContainsAll(makePriCalls, "new")
    }

    @Test
    fun runtime_assets_task_stages_explicit_project_xaml_layout_resources_relative_to_project_root() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val pageXaml = project.projectDir.toPath().resolve("Views/DetailsPage.xaml")
        Files.createDirectories(pageXaml.parent)
        Files.writeString(pageXaml, "<Page />")
        val makePriLog = project.buildPath("makepri-explicit-xaml.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-explicit-xaml.cmd"), makePriLog)
        val task = project.runtimeAssetsTask("stageExplicitXamlPriAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("pri-explicit-xaml-assets"))
            generateProjectPri.set(true)
            projectPriIndexName.set("Contoso.App")
            projectPriInitialPath.set("Appx")
            projectPriDefaultLanguage.set("en-US")
            projectPriDefaultQualifiers.set(listOf("scale-100"))
            enableDefaultProjectPriResources.set(false)
            defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            projectPriLayoutFiles.from(pageXaml)
            makePriExecutable.set(makePri.toString())
            windowsSdkVersion.set("")
            dependencyIdentityFiles.from(project.files())
        }

        task.stage()

        assertTrue(Files.isRegularFile(task.temporaryDir.toPath().resolve("project-pri/Appx/Views/DetailsPage.xaml")))
        val makePriCalls = Files.readString(makePriLog)
        assertContainsAll(makePriCalls, "new")
    }

    @Test
    fun plugin_generates_sources_into_real_gradle_library_artifact() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-plugin-test-")
        val runtimeJar = runtimeJarPath().toString().replace("\\", "/")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-plugin-test")
        writeJvmToolkitBuild(projectDir, """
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
        """)

        val result = runFixture(projectDir, "jar", "--stacktrace")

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
            assertTrue(jar.getEntry("windows/foundation/FoundationContract.class") != null)
            assertTrue(jar.getEntry("windows-package-runtime-assets/kotlin-winrt-plugin-test.winmd") != null)
            assertTrue(jar.getEntry("windows-package-runtime-assets/kotlin-winrt-plugin-test.host.json") != null)
        }

        val secondResult = runFixture(projectDir, "generateWinRTProjections", "--stacktrace")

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
