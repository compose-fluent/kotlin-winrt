@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle


import io.github.composefluent.winrt.metadata.WinRTAuthoredRuntimeClassDescriptor
import io.github.composefluent.winrt.metadata.WinRTPortableExecutableMetadataWriter
import io.github.composefluent.winrt.runtime.WinUIRuntimeAssetManifests
import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class WindowsToolkitRuntimeAssetsTest {
    @Test
    fun runtime_assets_task_stages_msbuild_reference_copy_local_paths() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("nuget/sample.webview/1.0.0").get().asFile.toPath()
        Files.createDirectories(packageRoot.resolve("build/native"))
        Files.createDirectories(packageRoot.resolve("runtimes/win-x64/native_uap"))
        Files.writeString(
            packageRoot.resolve("Sample.WebView.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.WebView</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        Files.writeString(packageRoot.resolve("runtimes/win-x64/native_uap/Sample.WebView.Core.dll"), "webview")
        Files.writeString(
            packageRoot.resolve("build/native/Sample.WebView.targets"),
            """
            <Project xmlns="http://schemas.microsoft.com/developer/msbuild/2003">
              <PropertyGroup>
                <EffectivePlatform>$(Platform)</EffectivePlatform>
                <EffectivePlatform Condition="'$(EffectivePlatform)' == 'Win32'">x86</EffectivePlatform>
              </PropertyGroup>
              <ItemGroup>
                <ReferenceCopyLocalPaths Include="$(MSBuildThisFileDirectory)..\..\runtimes\win-$(EffectivePlatform)\native_uap\Sample.WebView.Core.dll" />
              </ItemGroup>
            </Project>
            """.trimIndent(),
        )
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/sample-webview.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(dependencyIdentity.toPath(), """{"nugetPackages":["Sample.WebView@1.0.0"]}""")

        val task = project.tasks.register(
            "stageMsBuildReferenceCopyLocalPaths",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-webview"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity)
            registeredTask.generateProjectPri.set(false)
        }.get()

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("Sample.WebView.Core.dll")))
    }

    @Test
    fun runtime_assets_task_expands_msbuild_wildcard_imports() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("nuget/sample.wildcard.import/1.0.0").get().asFile.toPath()
        Files.createDirectories(packageRoot.resolve("build/native/ImportBefore"))
        Files.createDirectories(packageRoot.resolve("runtimes/win-x64/native_uap"))
        Files.writeString(
            packageRoot.resolve("Sample.Wildcard.Import.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.Wildcard.Import</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        Files.writeString(packageRoot.resolve("runtimes/win-x64/native_uap/Sample.Wildcard.Import.dll"), "wildcard")
        Files.writeString(
            packageRoot.resolve("build/native/ImportBefore/00-platform.props"),
            """
            <Project xmlns="http://schemas.microsoft.com/developer/msbuild/2003">
              <PropertyGroup>
                <EffectivePlatform>$(Platform)</EffectivePlatform>
              </PropertyGroup>
            </Project>
            """.trimIndent(),
        )
        Files.writeString(
            packageRoot.resolve("build/native/Sample.Wildcard.Import.targets"),
            """
            <Project xmlns="http://schemas.microsoft.com/developer/msbuild/2003">
              <Import Project="ImportBefore\*" />
              <ItemGroup>
                <ReferenceCopyLocalPaths Include="$(MSBuildThisFileDirectory)..\..\runtimes\win-$(EffectivePlatform)\native_uap\Sample.Wildcard.Import.dll" />
              </ItemGroup>
            </Project>
            """.trimIndent(),
        )
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/sample-wildcard-import.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(dependencyIdentity.toPath(), """{"nugetPackages":["Sample.Wildcard.Import@1.0.0"]}""")

        val task = project.tasks.register(
            "stageMsBuildWildcardImport",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-wildcard-import"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity)
            registeredTask.generateProjectPri.set(false)
        }.get()

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("Sample.Wildcard.Import.dll")))
    }

    @Test
    fun runtime_assets_task_ignores_unresolved_msbuild_functions_for_unhandled_items() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("nuget/sample.msbuild.function/1.0.0").get().asFile.toPath()
        Files.createDirectories(packageRoot.resolve("build/native"))
        Files.createDirectories(packageRoot.resolve("runtimes/win-x64/native_uap"))
        Files.writeString(
            packageRoot.resolve("Sample.MsBuild.Function.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.MsBuild.Function</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        Files.writeString(packageRoot.resolve("runtimes/win-x64/native_uap/Sample.MsBuild.Function.dll"), "function")
        Files.writeString(
            packageRoot.resolve("build/native/Sample.MsBuild.Function.targets"),
            """
            <Project xmlns="http://schemas.microsoft.com/developer/msbuild/2003">
              <PropertyGroup>
                <WindowsSdkPath>$([Microsoft.Build.Utilities.ToolLocationHelper]::GetPlatformSdkLocation("Windows", "10.0"))</WindowsSdkPath>
                <FacadeWinmdPath>$(WindowsSdkPath)UnionMetadata\facade\Windows.winmd</FacadeWinmdPath>
              </PropertyGroup>
              <ItemGroup>
                <ReferencePath Include="$(FacadeWinmdPath)" Condition="Exists('$(FacadeWinmdPath)')" />
                <ReferenceCopyLocalPaths Include="$(MSBuildThisFileDirectory)..\..\runtimes\win-$(Platform)\native_uap\Sample.MsBuild.Function.dll" />
                <ReferenceCopyLocalPaths Include="$(FacadeWinmdPath)" />
              </ItemGroup>
            </Project>
            """.trimIndent(),
        )
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/sample-msbuild-function.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(dependencyIdentity.toPath(), """{"nugetPackages":["Sample.MsBuild.Function@1.0.0"]}""")

        val task = project.tasks.register(
            "stageMsBuildFunction",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-msbuild-function"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity)
            registeredTask.generateProjectPri.set(false)
        }.get()

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("Sample.MsBuild.Function.dll")))
        assertFalse(Files.exists(outputRoot.resolve("Windows.winmd")))
    }

    @Test
    fun runtime_assets_task_ignores_unresolved_msbuild_function_imports() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("nuget/sample.msbuild.import.function/1.0.0").get().asFile.toPath()
        Files.createDirectories(packageRoot.resolve("build/native"))
        Files.createDirectories(packageRoot.resolve("runtimes/win-x64/native_uap"))
        Files.writeString(
            packageRoot.resolve("Sample.MsBuild.Import.Function.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.MsBuild.Import.Function</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        Files.writeString(
            packageRoot.resolve("runtimes/win-x64/native_uap/Sample.MsBuild.Import.Function.dll"),
            "import-function",
        )
        Files.writeString(
            packageRoot.resolve("build/native/Sample.MsBuild.Import.Function.targets"),
            """
            <Project xmlns="http://schemas.microsoft.com/developer/msbuild/2003">
              <Import Project="$([MSBuild]::GetPathOfFileAbove('Directory.Build.targets', '$(MSBuildThisFileDirectory)..\'))" />
              <ItemGroup>
                <ReferenceCopyLocalPaths Include="$(MSBuildThisFileDirectory)..\..\runtimes\win-$(Platform)\native_uap\Sample.MsBuild.Import.Function.dll" />
              </ItemGroup>
            </Project>
            """.trimIndent(),
        )
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/sample-msbuild-import-function.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(dependencyIdentity.toPath(), """{"nugetPackages":["Sample.MsBuild.Import.Function@1.0.0"]}""")

        val task = project.tasks.register(
            "stageMsBuildImportFunction",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-msbuild-import-function"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity)
            registeredTask.generateProjectPri.set(false)
        }.get()

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("Sample.MsBuild.Import.Function.dll")))
    }

    @Test
    fun runtime_assets_task_preserves_msbuild_copy_local_resource_target_paths() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("nuget/sample.resources/1.0.0").get().asFile.toPath()
        Files.createDirectories(packageRoot.resolve("build/native"))
        Files.createDirectories(packageRoot.resolve("runtimes/win-x64/native/Assets/en-US"))
        Files.writeString(
            packageRoot.resolve("Sample.Resources.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.Resources</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        Files.writeString(packageRoot.resolve("runtimes/win-x64/native/Assets/en-US/icon.png"), "png")
        Files.writeString(
            packageRoot.resolve("build/native/Sample.Resources.targets"),
            """
            <Project xmlns="http://schemas.microsoft.com/developer/msbuild/2003">
              <PropertyGroup>
                <_SampleAssetsRoot>$(MSBuildThisFileDirectory)..\..\runtimes\win-$(Platform)\native\Assets\</_SampleAssetsRoot>
              </PropertyGroup>
              <ItemGroup>
                <ReferenceCopyLocalPaths Include="$(_SampleAssetsRoot)**\*.*" DestinationSubDirectory="Microsoft.UI.Xaml\Assets\%(RecursiveDir)" />
              </ItemGroup>
            </Project>
            """.trimIndent(),
        )
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/sample-resources.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(dependencyIdentity.toPath(), """{"nugetPackages":["Sample.Resources@1.0.0"]}""")

        val task = project.tasks.register(
            "stageMsBuildResourceCopyLocalPaths",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-resources"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity)
            registeredTask.generateProjectPri.set(false)
        }.get()

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("Microsoft.UI.Xaml/Assets/en-US/icon.png")))
    }

    @Test
    fun runtime_assets_task_stages_msbuild_content_with_target_path() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("nuget/sample.content-target-path/1.0.0").get().asFile.toPath()
        val buildRoot = packageRoot.resolve("build/native")
        Files.createDirectories(buildRoot.resolve("payload"))
        Files.writeString(
            packageRoot.resolve("Sample.Content.Target.Path.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.Content.Target.Path</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        Files.writeString(buildRoot.resolve("payload/Control.xbf"), "xbf")
        Files.writeString(
            buildRoot.resolve("Sample.Content.Target.Path.targets"),
            """
            <Project xmlns="http://schemas.microsoft.com/developer/msbuild/2003">
              <ItemGroup>
                <ContentWithTargetPath Include="$(MSBuildThisFileDirectory)payload\\Control.xbf">
                  <TargetPath>WinUI3Package/Controls/Control.xbf</TargetPath>
                </ContentWithTargetPath>
              </ItemGroup>
            </Project>
            """.trimIndent(),
        )
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/sample-content-target-path.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(dependencyIdentity.toPath(), """{"nugetPackages":["Sample.Content.Target.Path@1.0.0"]}""")

        val task = project.tasks.register(
            "stageMsBuildContentWithTargetPath",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-content-target-path"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity)
            registeredTask.generateProjectPri.set(false)
        }.get()

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertEquals("xbf", Files.readString(outputRoot.resolve("WinUI3Package/Controls/Control.xbf")))
        assertFalse(Files.exists(outputRoot.resolve("Control.xbf")))
    }

    @Test
    fun runtime_assets_task_writes_concrete_application_manifest_processor_architecture() {
        val project = ProjectBuilder.builder().build()
        val task = project.tasks.register(
            "stageArchitectureManifest",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-architecture"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.nugetPackageContentFiles.from(project.files())
            registeredTask.resolvedNuGetPackageManifestFiles.from(project.files())
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.dependencyIdentityFiles.from(project.files())
            registeredTask.generateProjectPri.set(false)
            registeredTask.executableBaseName.set("sample-app")
        }.get()

        task.stage()

        val manifest = Files.readString(task.outputDirectory.get().asFile.toPath().resolve("sample-app.exe.manifest"))
        assertTrue(manifest.contains("processorArchitecture='amd64'"))
        assertFalse(manifest.contains("processorArchitecture='*'"))
    }

    @Test
    fun runtime_assets_task_deduplicates_lifted_activatable_classes_in_application_manifest() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("nuget/sample.duplicate/1.0.0").get().asFile.toPath()
        Files.createDirectories(packageRoot.resolve("build/native/first"))
        Files.createDirectories(packageRoot.resolve("build/native/second"))
        Files.writeString(
            packageRoot.resolve("Sample.Duplicate.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.Duplicate</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        Files.writeString(packageRoot.resolve("First.dll"), "first")
        Files.writeString(packageRoot.resolve("Second.dll"), "second")
        Files.writeString(
            packageRoot.resolve("build/native/first/LiftedWinRTClassRegistrations.xml"),
            """
            <Registrations xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10">
              <Extension Category="windows.activatableClass.inProcessServer">
                <InProcessServer>
                  <Path>First.dll</Path>
                  <ActivatableClass ActivatableClassId="Sample.Duplicate.Widget" ThreadingModel="both" />
                </InProcessServer>
              </Extension>
            </Registrations>
            """.trimIndent(),
        )
        Files.writeString(
            packageRoot.resolve("build/native/second/LiftedWinRTClassRegistrations.xml"),
            """
            <Registrations xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10">
              <Extension Category="windows.activatableClass.inProcessServer">
                <InProcessServer>
                  <Path>Second.dll</Path>
                  <ActivatableClass ActivatableClassId="Sample.Duplicate.Widget" ThreadingModel="both" />
                </InProcessServer>
              </Extension>
            </Registrations>
            """.trimIndent(),
        )
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/sample-duplicate.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(dependencyIdentity.toPath(), """{"nugetPackages":["Sample.Duplicate@1.0.0"]}""")

        val task = project.tasks.register(
            "stageDuplicateLiftedRegistrations",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-duplicate"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity)
            registeredTask.generateProjectPri.set(false)
            registeredTask.executableBaseName.set("sample-app")
        }.get()

        task.stage()

        val manifest = Files.readString(task.outputDirectory.get().asFile.toPath().resolve("sample-app.exe.manifest"))
        assertEquals(1, Regex("""<winrtv1:activatableClass name='Sample\.Duplicate\.Widget'""").findAll(manifest).count())
    }

    @Test
    fun runtime_assets_task_omits_lifted_registration_for_unstaged_framework_dll() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.layout.buildDirectory.dir("nuget/sample.framework-dependent/1.0.0").get().asFile.toPath()
        Files.createDirectories(packageRoot.resolve("build/native"))
        Files.writeString(
            packageRoot.resolve("Sample.FrameworkDependent.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.FrameworkDependent</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        Files.writeString(packageRoot.resolve("Present.dll"), "present")
        Files.writeString(
            packageRoot.resolve("build/native/LiftedWinRTClassRegistrations.xml"),
            """
            <Registrations xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10">
              <Extension Category="windows.activatableClass.inProcessServer">
                <InProcessServer>
                  <Path>Present.dll</Path>
                  <ActivatableClass ActivatableClassId="Sample.Present" ThreadingModel="both" />
                </InProcessServer>
              </Extension>
              <Extension Category="windows.activatableClass.inProcessServer">
                <InProcessServer>
                  <Path>Microsoft.UI.Xaml.dll</Path>
                  <ActivatableClass ActivatableClassId="Microsoft.UI.Xaml.Application" ThreadingModel="both" />
                </InProcessServer>
              </Extension>
            </Registrations>
            """.trimIndent(),
        )
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/sample-framework-dependent.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(dependencyIdentity.toPath(), """{"nugetPackages":["Sample.FrameworkDependent@1.0.0"]}""")

        val task = project.tasks.register(
            "stageFrameworkDependentRegistrations",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-framework-dependent"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity)
            registeredTask.generateProjectPri.set(false)
            registeredTask.executableBaseName.set("sample-app")
            registeredTask.includeFrameworkRuntimeAssets.set(false)
        }.get()

        task.stage()

        val manifest = Files.readString(task.outputDirectory.get().asFile.toPath().resolve("sample-app.exe.manifest"))
        assertTrue(manifest.contains("<asmv3:file name='Present.dll'"))
        assertTrue(manifest.contains("<winrtv1:activatableClass name='Sample.Present' threadingModel='both'/>"))
        assertFalse(manifest.contains("Microsoft.UI.Xaml.dll"))
        assertFalse(manifest.contains("Microsoft.UI.Xaml.Application"))
    }

    @Test
    fun runtime_assets_task_stages_lib_native_release_assets_for_cpp_winrt_packages() {
        val project = ProjectBuilder.builder().build()
        val globalPackagesRoot = project.layout.buildDirectory.dir("nuget").get().asFile.toPath()
        val packageRoot = globalPackagesRoot.resolve("sample.cppwinrt").resolve("1.0.0")
        Files.createDirectories(packageRoot)
        Files.writeString(
            packageRoot.resolve("Sample.CppWinRT.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.CppWinRT</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        val nativeRoot = packageRoot.resolve("lib/native/Release/x64")
        Files.createDirectories(nativeRoot.resolve("WinUI3Package"))
        Files.writeString(nativeRoot.resolve("WinUI3Package.dll"), "dll")
        Files.writeString(nativeRoot.resolve("WinUI3Package.winmd"), "winmd")
        Files.writeString(nativeRoot.resolve("WinUI3Package.pri"), "pri")
        // .cswinrt/nuget/Microsoft.Windows.CsWinRT.targets stages implementations,
        // not the native compiler directory's debug symbols/linker intermediates.
        listOf("pdb", "lib", "exp", "obj").forEach {
            Files.writeString(nativeRoot.resolve("WinUI3Package.$it"), "compiler-only")
        }
        Files.writeString(nativeRoot.resolve("WinUI3Package/SettingsCard_Resource.xaml"), "xaml")
        Files.writeString(nativeRoot.resolve("WinUI3Package/SettingsCard_Resource.xbf"), "xbf")
        Files.writeString(nativeRoot.resolve("WinUI3Package/Shimmer_Resource.xaml"), "xaml")
        Files.writeString(nativeRoot.resolve("WinUI3Package/Shimmer_Resource.xbf"), "xbf")

        val task = project.tasks.register(
            "stageCppWinRTNativeAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("cppwinrt-assets"))
            registeredTask.nugetPackages.set(listOf("Sample.CppWinRT@1.0.0"))
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.generateProjectPri.set(false)
            registeredTask.dependencyIdentityFiles.from(project.files())
        }.get()

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("WinUI3Package.dll")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("WinUI3Package.winmd")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("WinUI3Package.pri")))
        listOf("pdb", "lib", "exp", "obj").forEach {
            assertFalse(Files.exists(outputRoot.resolve("WinUI3Package.$it")))
        }
        assertTrue(Files.isRegularFile(outputRoot.resolve("WinUI3Package/SettingsCard_Resource.xbf")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("WinUI3Package/Shimmer_Resource.xbf")))
        assertFalse(Files.exists(outputRoot.resolve("WinUI3Package/SettingsCard_Resource.xaml")))
        assertFalse(Files.exists(outputRoot.resolve("WinUI3Package/Shimmer_Resource.xaml")))
    }

    @Test
    fun runtime_assets_task_uses_winapp_runtime_output_and_lockfile_package_closure() {
        val project = ProjectBuilder.builder().build()
        val globalPackagesRoot = project.layout.buildDirectory.dir("winapp-nuget").get().asFile.toPath()
        val packageRoot = globalPackagesRoot.resolve("sample.winapp.package/1.0.0")
        Files.createDirectories(packageRoot)
        Files.writeString(
            packageRoot.resolve("Sample.WinApp.Package.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.WinApp.Package</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        val nativeRoot = packageRoot.resolve("lib/native/Release/x64")
        Files.createDirectories(nativeRoot.resolve("Resources"))
        Files.writeString(nativeRoot.resolve("Sample.WinApp.Package.dll"), "dll")
        Files.writeString(nativeRoot.resolve("Sample.WinApp.Package.pri"), "pri")
        Files.writeString(nativeRoot.resolve("Resources/Control.xaml"), "xaml")

        val winAppRoot = project.layout.buildDirectory.dir("generated-winapp/.winapp").get().asFile.toPath()
        val winAppBin = winAppRoot.resolve("bin")
        Files.createDirectories(winAppBin.resolve("x64/plugins"))
        Files.writeString(winAppBin.resolve("x64/plugins/runtime.dat"), "runtime")
        Files.writeString(winAppBin.resolve("x64/plugins/runtime.pdb"), "implicit-symbols")
        val debugSymbols = project.projectDir.toPath().resolve("DeclaredComponent.pdb")
        Files.writeString(debugSymbols, "explicit-symbols")
        val lockfile = winAppRoot.resolve("winmds.lock.json")
        Files.writeString(
            lockfile,
            """
            {
              "schema": 3,
              "nuget_cache_dir": "${globalPackagesRoot.toString().replace("\\", "\\\\")}",
              "packages": [
                {"name":"Microsoft.Windows.SDK.BuildTools","version":"10.0.26100.1742","winmds":[]},
                {"name":"Sample.WinApp.Package","version":"1.0.0","winmds":[]}
              ]
            }
            """.trimIndent(),
        )

        val task = project.tasks.register(
            "stageWinAppResolvedRuntimeAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("winapp-runtime-assets"))
            registeredTask.nugetPackages.set(listOf("Sample.WinApp.Package@1.0.0"))
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.nugetPackageContentFiles.from(project.files())
            registeredTask.winAppRuntimeAssetDirectories.from(winAppBin)
            registeredTask.runtimeAssetFiles.from(debugSymbols)
            registeredTask.winAppRestoreLockFiles.from(lockfile)
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.generateProjectPri.set(false)
            registeredTask.dependencyIdentityFiles.from(project.files())
        }.get()

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertEquals("runtime", Files.readString(outputRoot.resolve("plugins/runtime.dat")))
        assertFalse(Files.exists(outputRoot.resolve("plugins/runtime.pdb")))
        assertEquals("explicit-symbols", Files.readString(outputRoot.resolve("DeclaredComponent.pdb")))
        assertEquals("dll", Files.readString(outputRoot.resolve("Sample.WinApp.Package.dll")))
        assertEquals("pri", Files.readString(outputRoot.resolve("Sample.WinApp.Package.pri")))
        assertFalse(Files.exists(outputRoot.resolve("Resources/Control.xaml")))
    }

    @Test
    fun runtime_assets_task_discovers_xaml_metadata_providers_from_cpp_winui_package_winmd() {
        val project = ProjectBuilder.builder().build()
        val globalPackagesRoot = project.layout.buildDirectory.dir("nuget").get().asFile.toPath()
        val packageRoot = globalPackagesRoot.resolve("sample.cppwinui").resolve("1.0.0")
        Files.createDirectories(packageRoot)
        Files.writeString(
            packageRoot.resolve("Sample.CppWinUI.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.CppWinUI</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        val nativeRoot = packageRoot.resolve("lib/native/Release/x64")
        Files.createDirectories(nativeRoot)
        Files.writeString(nativeRoot.resolve("WinUI3Package.dll"), "dll")
        WinRTPortableExecutableMetadataWriter.writeAuthoredWinmd(
            assemblyName = "WinUI3Package",
            runtimeClasses = listOf(
                WinRTAuthoredRuntimeClassDescriptor(
                    runtimeClassName = "WinUI3Package.XamlMetaDataProvider",
                    interfaceNames = listOf("Microsoft.UI.Xaml.Markup.IXamlMetadataProvider"),
                ),
                WinRTAuthoredRuntimeClassDescriptor(
                    runtimeClassName = "Microsoft.Custom.Provider",
                    baseRuntimeClassName = "WinUI3Package.XamlMetaDataProvider",
                    interfaceNames = listOf("WinUI3Package.IProvider"),
                ),
                WinRTAuthoredRuntimeClassDescriptor(
                    runtimeClassName = "Example.XamlMetadataProvider",
                    interfaceNames = listOf("WinUI3Package.IUnrelated"),
                ),
                WinRTAuthoredRuntimeClassDescriptor(
                    runtimeClassName = "WinUI3Package.Shimmer",
                    interfaceNames = listOf("WinUI3Package.IShimmer"),
                ),
                WinRTAuthoredRuntimeClassDescriptor(
                    runtimeClassName = "WinUI3Package.Shimmer_Resource",
                    baseRuntimeClassName = "Microsoft.UI.Xaml.ResourceDictionary",
                    interfaceNames = listOf("Microsoft.UI.Xaml.IResourceDictionary"),
                ),
            ),
            outputFile = nativeRoot.resolve("WinUI3Package.winmd"),
        )

        WinRTPortableExecutableMetadataWriter.writeAuthoredWinmd(
            assemblyName = "ExternalResources",
            runtimeClasses = listOf(
                WinRTAuthoredRuntimeClassDescriptor(
                    runtimeClassName = "Windows.Custom.Provider",
                    baseRuntimeClassName = "Microsoft.Custom.Provider",
                    interfaceNames = listOf("WinUI3Package.IExternalProvider"),
                ),
            ),
            outputFile = nativeRoot.resolve("ExternalResources.winmd"),
        )

        val task = project.tasks.register(
            "stageCppWinUINativeAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("cppwinui-assets"))
            registeredTask.nugetPackages.set(listOf("Sample.CppWinUI@1.0.0"))
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.generateProjectPri.set(false)
            registeredTask.dependencyIdentityFiles.from(project.files())
        }.get()

        task.stage()

        val providers = Files.readAllLines(
            task.outputDirectory.get().asFile.toPath().resolve(WinUIRuntimeAssetManifests.xamlMetadataProvidersFileName),
        )
        assertEquals(listOf("Microsoft.Custom.Provider", "WinUI3Package.XamlMetaDataProvider", "Windows.Custom.Provider"), providers)
        val registration = Files.readString(
            task.outputDirectory.get().asFile.toPath()
                .resolve("registrations/generated/WinUI3Package/LiftedWinRTClassRegistrations.xml"),
        )
        assertTrue(registration.contains("<Path>WinUI3Package.dll</Path>"))
        assertTrue(registration.contains("Microsoft.Custom.Provider"))
        assertTrue(registration.contains("""ActivatableClassId="WinUI3Package.XamlMetaDataProvider""""))
        assertTrue(registration.contains("""ActivatableClassId="WinUI3Package.Shimmer""""))
        assertTrue(registration.contains("""ActivatableClassId="WinUI3Package.Shimmer_Resource""""))
    }

    @Test
    fun runtime_assets_task_stages_windowsappsdk_self_contained_framework_assets() {
        val project = ProjectBuilder.builder().build()
        val globalPackagesRoot = project.layout.buildDirectory.dir("nuget").get().asFile.toPath()
        val packageRoot = globalPackagesRoot.resolve("microsoft.windowsappsdk.winui").resolve("1.8.251105000")
        Files.createDirectories(packageRoot)
        Files.writeString(
            packageRoot.resolve("Microsoft.WindowsAppSDK.WinUI.nuspec"),
            """
            <package>
              <metadata>
                <id>Microsoft.WindowsAppSDK.WinUI</id>
                <version>1.8.251105000</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        Files.createDirectories(packageRoot.resolve("runtimes-framework/win-x64/native/Microsoft.UI.Xaml"))
        Files.writeString(packageRoot.resolve("runtimes-framework/win-x64/native/Microsoft.UI.Xaml.Controls.pri"), "pri")
        Files.writeString(packageRoot.resolve("runtimes-framework/win-x64/native/Microsoft.UI.Xaml/Controls.pri"), "nested")
        Files.createDirectories(packageRoot.resolve("build/native"))
        Files.writeString(packageRoot.resolve("build/native/LiftedWinRTClassRegistrations.xml"), "<Registrations />")
        Files.createDirectories(packageRoot.resolve("include"))
        Files.writeString(packageRoot.resolve("include/WindowsAppSDK-VersionInfo.h"), "version")
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(dependencyIdentity.toPath(), """{"nugetPackages":["Microsoft.WindowsAppSDK.WinUI@1.8.251105000"]}""")

        val task = project.tasks.register(
            "stageWindowsAppSdkAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("windowsappsdk-assets"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity)
        }.get()
        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("Microsoft.UI.Xaml.Controls.pri")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("Microsoft.UI.Xaml/Controls.pri")))
        assertFalse(Files.exists(outputRoot.resolve("resources.pri")))
        assertTrue(
            Files.isRegularFile(
                outputRoot.resolve(
                    "registrations/Microsoft.WindowsAppSDK.WinUI/build/native/LiftedWinRTClassRegistrations.xml",
                ),
            ),
        )
        assertFalse(Files.exists(outputRoot.resolve("include/WindowsAppSDK-VersionInfo.h")))
    }

    @Test
    fun runtime_assets_task_uses_application_pri_manifest_language_and_index_name() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val globalPackagesRoot = project.layout.buildDirectory.dir("nuget").get().asFile.toPath()
        val packageRoot = globalPackagesRoot.resolve("sample.resources").resolve("1.0.0")
        Files.createDirectories(packageRoot)
        Files.writeString(
            packageRoot.resolve("Sample.Resources.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.Resources</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        Files.createDirectories(packageRoot.resolve("runtimes-framework/win-x64/native/Component"))
        Files.writeString(packageRoot.resolve("runtimes-framework/win-x64/native/Component/Controls.pri"), "pri")
        val manifest = project.layout.buildDirectory.file("Package.appxmanifest").get().asFile.toPath()
        Files.createDirectories(manifest.parent)
        Files.writeString(
            manifest,
            """
            <Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10">
              <Resources>
                <Resource Language="fr-FR" />
              </Resources>
            </Package>
            """.trimIndent(),
        )
        val makePriLog = project.layout.buildDirectory.file("makepri.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(
            project.layout.buildDirectory.file("fake-makepri.cmd").get().asFile.toPath(),
            makePriLog,
            languagePri = "fr-FR",
        )
        val projectResources = project.layout.buildDirectory.dir("project-resources").get().asFile.toPath()
        Files.createDirectories(projectResources.resolve("Strings/en-US"))
        Files.writeString(projectResources.resolve("Strings/en-US/Resources.resw"), "resw")
        val task = project.tasks.register(
            "stagePriAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("pri-assets"))
            registeredTask.nugetPackages.set(listOf("Sample.Resources@1.0.0"))
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.generateProjectPri.set(true)
            registeredTask.projectPriIndexName.set("Contoso.App")
            registeredTask.projectPriInitialPath.set("Appx")
            registeredTask.projectPriDefaultLanguage.set("")
            registeredTask.projectPriDefaultQualifiers.set(listOf("scale-100"))
            registeredTask.makePriExecutable.set(makePri.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.dependencyIdentityFiles.from(project.files())
            registeredTask.appxManifestFiles.from(manifest)
            registeredTask.projectPriResourceFiles.from(projectResources)
        }.get()

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("Component/Controls.pri")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("resources.pri")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("resources.language-fr-FR.pri")))
        assertTrue(Files.isRegularFile(task.temporaryDir.toPath().resolve("project-pri/Appx/Strings/en-US/Resources.resw")))
        val priConfig = Files.readString(task.temporaryDir.toPath().resolve("project-pri-config/priconfig.xml"))
        assertTrue(priConfig.contains("Language"))
        assertTrue(priConfig.contains("fr-FR"))
        assertTrue(priConfig.contains("Scale"))
        assertTrue(priConfig.contains("100"))
        val makePriArgs = readFakeToolArguments(makePriLog)
        assertFalse(makePriArgs.contains("createconfig"))
        assertTrue(makePriArgs.contains("new"))
        assertArgumentPair(makePriArgs, "/in", "Contoso.App")
    }

    @Test
    fun runtime_assets_task_uses_manifest_identity_as_default_project_pri_index_name() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val manifest = project.layout.buildDirectory.file("PackageIdentity.appxmanifest").get().asFile.toPath()
        Files.createDirectories(manifest.parent)
        Files.writeString(
            manifest,
            """
            <Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10">
              <Identity Name="Contoso.ManifestIdentity" Publisher="CN=Contoso" Version="1.0.0.0" />
              <Resources>
                <Resource Language="en-US" />
              </Resources>
            </Package>
            """.trimIndent(),
        )
        val resource = project.projectDir.toPath().resolve("Strings/en-US/Resources.resw")
        Files.createDirectories(resource.parent)
        Files.writeString(resource, "resw")
        val makePriLog = project.layout.buildDirectory.file("makepri-manifest-index.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(project.layout.buildDirectory.file("fake-makepri-manifest-index.cmd").get().asFile.toPath(), makePriLog)
        val task = project.tasks.register(
            "stageManifestIndexPriAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("pri-manifest-index-assets"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.generateProjectPri.set(true)
            registeredTask.projectPriIndexName.set("")
            registeredTask.projectPriFallbackIndexName.set("GradleProjectName")
            registeredTask.projectPriInitialPath.set("Appx")
            registeredTask.projectPriDefaultLanguage.set("")
            registeredTask.projectPriDefaultQualifiers.set(listOf("scale-100"))
            registeredTask.enableDefaultProjectPriResources.set(true)
            registeredTask.defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            registeredTask.defaultProjectPriResourceFiles.from(
                project.fileTree(project.projectDir) { spec -> spec.include("**/*.resw") },
            )
            registeredTask.appxManifestFiles.from(manifest)
            registeredTask.makePriExecutable.set(makePri.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.dependencyIdentityFiles.from(project.files())
        }.get()

        task.stage()

        val makePriArgs = readFakeToolArguments(makePriLog)
        assertArgumentPair(makePriArgs, "/in", "Contoso.ManifestIdentity")
    }

    @Test
    fun runtime_assets_task_deduplicates_application_pri_inputs_by_target_path() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val globalPackagesRoot = project.layout.buildDirectory.dir("nuget").get().asFile.toPath()
        val packageRoot = globalPackagesRoot.resolve("sample.resources").resolve("1.0.0")
        Files.createDirectories(packageRoot)
        Files.writeString(
            packageRoot.resolve("Sample.Resources.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.Resources</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        Files.createDirectories(packageRoot.resolve("runtimes-framework/win-x64/native/Component"))
        Files.writeString(packageRoot.resolve("runtimes-framework/win-x64/native/Component/Controls.pri"), "component-pri")
        val makePriLog = project.layout.buildDirectory.file("makepri-dedupe.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(project.layout.buildDirectory.file("fake-makepri-dedupe.cmd").get().asFile.toPath(), makePriLog)
        val projectResources = project.layout.buildDirectory.dir("project-resources-dedupe").get().asFile.toPath()
        Files.createDirectories(projectResources.resolve("Component"))
        Files.writeString(projectResources.resolve("Component/Controls.pri"), "project-pri")
        val task = project.tasks.register(
            "stagePriDedupeAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("pri-dedupe-assets"))
            registeredTask.nugetPackages.set(listOf("Sample.Resources@1.0.0"))
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.generateProjectPri.set(true)
            registeredTask.projectPriIndexName.set("Contoso.App")
            registeredTask.projectPriInitialPath.set("")
            registeredTask.projectPriDefaultLanguage.set("en-US")
            registeredTask.projectPriDefaultQualifiers.set(listOf("scale-100"))
            registeredTask.makePriExecutable.set(makePri.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.dependencyIdentityFiles.from(project.files())
            registeredTask.projectPriResourceFiles.from(projectResources)
        }.get()

        task.stage()

        val projectPriInput = task.temporaryDir.toPath().resolve("project-pri/Component/Controls.pri")
        assertEquals("component-pri", Files.readString(projectPriInput))
        val makePriCalls = Files.readString(makePriLog)
        assertTrue(makePriCalls.contains("new"))
    }

    @Test
    fun runtime_assets_task_stages_default_project_resw_resources() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val resource = project.projectDir.toPath().resolve("Strings/en-US/Resources.resw")
        Files.createDirectories(resource.parent)
        Files.writeString(resource, "resw")
        val makePriLog = project.layout.buildDirectory.file("makepri-default-resw.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(project.layout.buildDirectory.file("fake-makepri-default-resw.cmd").get().asFile.toPath(), makePriLog)
        val task = project.tasks.register(
            "stageDefaultReswPriAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("pri-default-resw-assets"))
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
            registeredTask.defaultProjectPriResourceFiles.from(
                project.fileTree(project.projectDir) { spec -> spec.include("**/*.resw") },
            )
            registeredTask.makePriExecutable.set(makePri.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.dependencyIdentityFiles.from(project.files())
        }.get()

        task.stage()

        assertTrue(
            Files.isRegularFile(
                task.temporaryDir.toPath().resolve("project-pri/Appx/Strings/en-US/Resources.resw"),
            ),
        )
        val makePriCalls = Files.readString(makePriLog)
        assertTrue(makePriCalls.contains("new"))
    }

    @Test
    fun runtime_assets_task_stages_explicit_project_pri_resource_relative_to_project_root() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val resource = project.projectDir.toPath().resolve("Strings/en-US/AppResources.resw")
        Files.createDirectories(resource.parent)
        Files.writeString(resource, "resw")
        val makePriLog = project.layout.buildDirectory.file("makepri-explicit-resw.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(project.layout.buildDirectory.file("fake-makepri-explicit-resw.cmd").get().asFile.toPath(), makePriLog)
        val task = project.tasks.register(
            "stageExplicitReswPriAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("pri-explicit-resw-assets"))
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
            registeredTask.projectPriResourceFiles.from(resource)
            registeredTask.makePriExecutable.set(makePri.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.dependencyIdentityFiles.from(project.files())
        }.get()

        task.stage()

        assertTrue(
            Files.isRegularFile(
                task.temporaryDir.toPath().resolve("project-pri/Appx/Strings/en-US/AppResources.resw"),
            ),
        )
        val makePriCalls = Files.readString(makePriLog)
        assertTrue(makePriCalls.contains("new"))
    }

    @Test
    fun runtime_assets_task_stages_explicit_project_directories_relative_to_project_root() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val strings = project.projectDir.toPath().resolve("Strings/en-US/DirectoryResources.resw")
        val page = project.projectDir.toPath().resolve("Views/DirectoryPage.xaml")
        val image = project.projectDir.toPath().resolve("Assets/DirectoryLogo.png")
        Files.createDirectories(strings.parent)
        Files.createDirectories(page.parent)
        Files.createDirectories(image.parent)
        Files.writeString(strings, "resw")
        Files.writeString(page, "<Page />")
        Files.write(image, byteArrayOf(0x50, 0x4e, 0x47))
        val makePriLog = project.layout.buildDirectory.file("makepri-explicit-directories.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(project.layout.buildDirectory.file("fake-makepri-explicit-directories.cmd").get().asFile.toPath(), makePriLog)
        val task = project.tasks.register(
            "stageExplicitDirectoryPriAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("pri-explicit-directory-assets"))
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
            registeredTask.projectPriResourceFiles.from(strings.parent.parent)
            registeredTask.projectPriLayoutFiles.from(page.parent)
            registeredTask.projectPriContentFiles.from(image.parent)
            registeredTask.makePriExecutable.set(makePri.toString())
            registeredTask.windowsSdkVersion.set("")
            registeredTask.dependencyIdentityFiles.from(project.files())
        }.get()

        task.stage()

        val projectPriRoot = task.temporaryDir.toPath().resolve("project-pri/Appx")
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("Strings/en-US/DirectoryResources.resw")))
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("Views/DirectoryPage.xaml")))
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("Assets/DirectoryLogo.png")))
        val makePriCalls = Files.readString(makePriLog)
        assertTrue(makePriCalls.contains("new"))
    }

    @Test
    fun application_package_task_applies_explicit_project_pri_target_paths() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            return
        }
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = project.layout.buildDirectory.dir("runtime-assets-input").get().asFile.toPath()
        Files.createDirectories(runtimeAssets)
        val resource = project.projectDir.toPath().resolve("Resources/AppResources.resw")
        val page = project.projectDir.toPath().resolve("Views/AppPage.xaml")
        val image = project.projectDir.toPath().resolve("Images/AppLogo.png")
        Files.createDirectories(resource.parent)
        Files.createDirectories(page.parent)
        Files.createDirectories(image.parent)
        Files.writeString(resource, "resw")
        Files.writeString(page, "<Page />")
        Files.write(image, byteArrayOf(0x50, 0x4e, 0x47))
        val makePriLog = project.layout.buildDirectory.file("makepri-target-path.log").get().asFile.toPath()
        val makePri = writeFakeMakePri(project.layout.buildDirectory.file("fake-makepri-target-path.cmd").get().asFile.toPath(), makePriLog)
        val task = project.packageStageTask("stageTargetPathApplicationPackage", runtimeAssets) {
            outputDirectory.set(project.layout.buildDirectory.dir("application-package-target-path"))
            generateProjectPri.set(true)
            projectPriInitialPath.set("Appx")
            projectPriResourceFiles.from(resource)
            projectPriLayoutFiles.from(page)
            projectPriContentFiles.from(image)
            projectPriTargetPaths.put(resource.toAbsolutePath().normalize().toString(), "Strings/en-US/Resources.resw")
            projectPriTargetPaths.put(page.toAbsolutePath().normalize().toString(), "Xaml/MainPage.xaml")
            projectPriTargetPaths.put(image.toAbsolutePath().normalize().toString(), "Assets/Logo.png")
            makePriExecutable.set(makePri.toString())
        }

        task.stage()

        val projectPriRoot = task.temporaryDir.toPath().resolve("project-pri/Appx")
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("Strings/en-US/Resources.resw")))
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("Xaml/MainPage.xaml")))
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("Assets/Logo.png")))
        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertFalse(Files.exists(outputRoot.resolve("Appx/Strings/en-US/Resources.resw")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("Appx/Xaml/MainPage.xaml")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("Appx/Assets/Logo.png")))
        val makePriCalls = Files.readString(makePriLog)
        assertTrue(makePriCalls.contains("new"))
    }
}
