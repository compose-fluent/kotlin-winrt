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
        val packageRoot = project.buildPath("nuget/sample.webview/1.0.0")
        Files.createDirectories(packageRoot.resolve("build/native"))
        Files.createDirectories(packageRoot.resolve("runtimes/win-x64/native_uap"))
        writeNuspec(packageRoot, "Sample.WebView")
        Files.writeString(packageRoot.resolve("runtimes/win-x64/native_uap/Sample.WebView.Core.dll"), "webview")
        Files.writeString(packageRoot.resolve("build/native/Sample.WebView.targets"), """
            <Project xmlns="http://schemas.microsoft.com/developer/msbuild/2003">
              <PropertyGroup>
                <EffectivePlatform>$(Platform)</EffectivePlatform>
                <EffectivePlatform Condition="'$(EffectivePlatform)' == 'Win32'">x86</EffectivePlatform>
              </PropertyGroup>
              <ItemGroup>
                <ReferenceCopyLocalPaths Include="$(MSBuildThisFileDirectory)..\..\runtimes\win-$(EffectivePlatform)\native_uap\Sample.WebView.Core.dll" />
              </ItemGroup>
            </Project>
        """.trimIndent())
        val dependencyIdentity = project.dependencyIdentity("sample-webview", """{"nugetPackages":["Sample.WebView@1.0.0"]}""")

        val task = project.runtimeAssetsTask("stageMsBuildReferenceCopyLocalPaths") {
            outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-webview"))
            resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            dependencyIdentityFiles.from(dependencyIdentity)
            generateProjectPri.set(false)
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("Sample.WebView.Core.dll")))
    }

    @Test
    fun runtime_assets_task_expands_msbuild_wildcard_imports() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.buildPath("nuget/sample.wildcard.import/1.0.0")
        Files.createDirectories(packageRoot.resolve("build/native/ImportBefore"))
        Files.createDirectories(packageRoot.resolve("runtimes/win-x64/native_uap"))
        writeNuspec(packageRoot, "Sample.Wildcard.Import")
        Files.writeString(packageRoot.resolve("runtimes/win-x64/native_uap/Sample.Wildcard.Import.dll"), "wildcard")
        Files.writeString(packageRoot.resolve("build/native/ImportBefore/00-platform.props"), """
            <Project xmlns="http://schemas.microsoft.com/developer/msbuild/2003">
              <PropertyGroup>
                <EffectivePlatform>$(Platform)</EffectivePlatform>
              </PropertyGroup>
            </Project>
        """.trimIndent())
        Files.writeString(packageRoot.resolve("build/native/Sample.Wildcard.Import.targets"), """
            <Project xmlns="http://schemas.microsoft.com/developer/msbuild/2003">
              <Import Project="ImportBefore\*" />
              <ItemGroup>
                <ReferenceCopyLocalPaths Include="$(MSBuildThisFileDirectory)..\..\runtimes\win-$(EffectivePlatform)\native_uap\Sample.Wildcard.Import.dll" />
              </ItemGroup>
            </Project>
        """.trimIndent())
        val dependencyIdentity = project.dependencyIdentity("sample-wildcard-import", """{"nugetPackages":["Sample.Wildcard.Import@1.0.0"]}""")

        val task = project.runtimeAssetsTask("stageMsBuildWildcardImport") {
            outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-wildcard-import"))
            resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            dependencyIdentityFiles.from(dependencyIdentity)
            generateProjectPri.set(false)
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("Sample.Wildcard.Import.dll")))
    }

    @Test
    fun runtime_assets_task_ignores_unresolved_msbuild_functions_for_unhandled_items() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.buildPath("nuget/sample.msbuild.function/1.0.0")
        Files.createDirectories(packageRoot.resolve("build/native"))
        Files.createDirectories(packageRoot.resolve("runtimes/win-x64/native_uap"))
        writeNuspec(packageRoot, "Sample.MsBuild.Function")
        Files.writeString(packageRoot.resolve("runtimes/win-x64/native_uap/Sample.MsBuild.Function.dll"), "function")
        Files.writeString(packageRoot.resolve("build/native/Sample.MsBuild.Function.targets"), """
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
        """.trimIndent())
        val dependencyIdentity = project.dependencyIdentity("sample-msbuild-function", """{"nugetPackages":["Sample.MsBuild.Function@1.0.0"]}""")

        val task = project.runtimeAssetsTask("stageMsBuildFunction") {
            outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-msbuild-function"))
            resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            dependencyIdentityFiles.from(dependencyIdentity)
            generateProjectPri.set(false)
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("Sample.MsBuild.Function.dll")))
        assertFalse(Files.exists(outputRoot.resolve("Windows.winmd")))
    }

    @Test
    fun runtime_assets_task_ignores_unresolved_msbuild_function_imports() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.buildPath("nuget/sample.msbuild.import.function/1.0.0")
        Files.createDirectories(packageRoot.resolve("build/native"))
        Files.createDirectories(packageRoot.resolve("runtimes/win-x64/native_uap"))
        writeNuspec(packageRoot, "Sample.MsBuild.Import.Function")
        Files.writeString(
            packageRoot.resolve("runtimes/win-x64/native_uap/Sample.MsBuild.Import.Function.dll"),
            "import-function",
        )
        Files.writeString(packageRoot.resolve("build/native/Sample.MsBuild.Import.Function.targets"), """
            <Project xmlns="http://schemas.microsoft.com/developer/msbuild/2003">
              <Import Project="$([MSBuild]::GetPathOfFileAbove('Directory.Build.targets', '$(MSBuildThisFileDirectory)..\'))" />
              <ItemGroup>
                <ReferenceCopyLocalPaths Include="$(MSBuildThisFileDirectory)..\..\runtimes\win-$(Platform)\native_uap\Sample.MsBuild.Import.Function.dll" />
              </ItemGroup>
            </Project>
        """.trimIndent())
        val dependencyIdentity = project.dependencyIdentity("sample-msbuild-import-function", """{"nugetPackages":["Sample.MsBuild.Import.Function@1.0.0"]}""")

        val task = project.runtimeAssetsTask("stageMsBuildImportFunction") {
            outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-msbuild-import-function"))
            resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            dependencyIdentityFiles.from(dependencyIdentity)
            generateProjectPri.set(false)
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("Sample.MsBuild.Import.Function.dll")))
    }

    @Test
    fun runtime_assets_task_preserves_msbuild_copy_local_resource_target_paths() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.buildPath("nuget/sample.resources/1.0.0")
        Files.createDirectories(packageRoot.resolve("build/native"))
        Files.createDirectories(packageRoot.resolve("runtimes/win-x64/native/Assets/en-US"))
        writeNuspec(packageRoot, "Sample.Resources")
        Files.writeString(packageRoot.resolve("runtimes/win-x64/native/Assets/en-US/icon.png"), "png")
        Files.writeString(packageRoot.resolve("build/native/Sample.Resources.targets"), """
            <Project xmlns="http://schemas.microsoft.com/developer/msbuild/2003">
              <PropertyGroup>
                <_SampleAssetsRoot>$(MSBuildThisFileDirectory)..\..\runtimes\win-$(Platform)\native\Assets\</_SampleAssetsRoot>
              </PropertyGroup>
              <ItemGroup>
                <ReferenceCopyLocalPaths Include="$(_SampleAssetsRoot)**\*.*" DestinationSubDirectory="Microsoft.UI.Xaml\Assets\%(RecursiveDir)" />
              </ItemGroup>
            </Project>
        """.trimIndent())
        val dependencyIdentity = project.dependencyIdentity("sample-resources", """{"nugetPackages":["Sample.Resources@1.0.0"]}""")

        val task = project.runtimeAssetsTask("stageMsBuildResourceCopyLocalPaths") {
            outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-resources"))
            resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            dependencyIdentityFiles.from(dependencyIdentity)
            generateProjectPri.set(false)
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("Microsoft.UI.Xaml/Assets/en-US/icon.png")))
    }

    @Test
    fun runtime_assets_task_stages_msbuild_content_with_target_path() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.buildPath("nuget/sample.content-target-path/1.0.0")
        val buildRoot = packageRoot.resolve("build/native")
        Files.createDirectories(buildRoot.resolve("payload"))
        writeNuspec(packageRoot, "Sample.Content.Target.Path")
        Files.writeString(buildRoot.resolve("payload/Control.xbf"), "xbf")
        Files.writeString(buildRoot.resolve("Sample.Content.Target.Path.targets"), """
            <Project xmlns="http://schemas.microsoft.com/developer/msbuild/2003">
              <ItemGroup>
                <ContentWithTargetPath Include="$(MSBuildThisFileDirectory)payload\\Control.xbf">
                  <TargetPath>WinUI3Package/Controls/Control.xbf</TargetPath>
                </ContentWithTargetPath>
              </ItemGroup>
            </Project>
        """.trimIndent())
        val dependencyIdentity = project.dependencyIdentity("sample-content-target-path", """{"nugetPackages":["Sample.Content.Target.Path@1.0.0"]}""")

        val task = project.runtimeAssetsTask("stageMsBuildContentWithTargetPath") {
            outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-content-target-path"))
            resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            dependencyIdentityFiles.from(dependencyIdentity)
            generateProjectPri.set(false)
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertEquals("xbf", Files.readString(outputRoot.resolve("WinUI3Package/Controls/Control.xbf")))
        assertFalse(Files.exists(outputRoot.resolve("Control.xbf")))
    }

    @Test
    fun runtime_assets_task_writes_concrete_application_manifest_processor_architecture() {
        val project = ProjectBuilder.builder().build()
        val task = project.runtimeAssetsTask("stageArchitectureManifest") {
            outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-architecture"))
            nugetPackageContentFiles.from(project.files())
            resolvedNuGetPackageManifestFiles.from(project.files())
            dependencyIdentityFiles.from(project.files())
            generateProjectPri.set(false)
            executableBaseName.set("sample-app")
        }

        task.stage()

        val manifest = Files.readString(task.outputDirectory.get().asFile.toPath().resolve("sample-app.exe.manifest"))
        assertContainsAll(manifest, "processorArchitecture='amd64'")
        assertContainsNone(manifest, "processorArchitecture='*'")
    }

    @Test
    fun runtime_assets_task_deduplicates_lifted_activatable_classes_in_application_manifest() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.buildPath("nuget/sample.duplicate/1.0.0")
        Files.createDirectories(packageRoot.resolve("build/native/first"))
        Files.createDirectories(packageRoot.resolve("build/native/second"))
        writeNuspec(packageRoot, "Sample.Duplicate")
        Files.writeString(packageRoot.resolve("First.dll"), "first")
        Files.writeString(packageRoot.resolve("Second.dll"), "second")
        Files.writeString(packageRoot.resolve("build/native/first/LiftedWinRTClassRegistrations.xml"), """
            <Registrations xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10">
              <Extension Category="windows.activatableClass.inProcessServer">
                <InProcessServer>
                  <Path>First.dll</Path>
                  <ActivatableClass ActivatableClassId="Sample.Duplicate.Widget" ThreadingModel="both" />
                </InProcessServer>
              </Extension>
            </Registrations>
        """.trimIndent())
        Files.writeString(packageRoot.resolve("build/native/second/LiftedWinRTClassRegistrations.xml"), """
            <Registrations xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10">
              <Extension Category="windows.activatableClass.inProcessServer">
                <InProcessServer>
                  <Path>Second.dll</Path>
                  <ActivatableClass ActivatableClassId="Sample.Duplicate.Widget" ThreadingModel="both" />
                </InProcessServer>
              </Extension>
            </Registrations>
        """.trimIndent())
        val dependencyIdentity = project.dependencyIdentity("sample-duplicate", """{"nugetPackages":["Sample.Duplicate@1.0.0"]}""")

        val task = project.runtimeAssetsTask("stageDuplicateLiftedRegistrations") {
            outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-duplicate"))
            resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            dependencyIdentityFiles.from(dependencyIdentity)
            generateProjectPri.set(false)
            executableBaseName.set("sample-app")
        }

        task.stage()

        val manifest = Files.readString(task.outputDirectory.get().asFile.toPath().resolve("sample-app.exe.manifest"))
        assertEquals(1, Regex("""<winrtv1:activatableClass name='Sample\.Duplicate\.Widget'""").findAll(manifest).count())
    }

    @Test
    fun runtime_assets_task_omits_lifted_registration_for_unstaged_framework_dll() {
        val project = ProjectBuilder.builder().build()
        val packageRoot = project.buildPath("nuget/sample.framework-dependent/1.0.0")
        Files.createDirectories(packageRoot.resolve("build/native"))
        writeNuspec(packageRoot, "Sample.FrameworkDependent")
        Files.writeString(packageRoot.resolve("Present.dll"), "present")
        Files.writeString(packageRoot.resolve("build/native/LiftedWinRTClassRegistrations.xml"), """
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
        """.trimIndent())
        val dependencyIdentity = project.dependencyIdentity("sample-framework-dependent", """{"nugetPackages":["Sample.FrameworkDependent@1.0.0"]}""")

        val task = project.runtimeAssetsTask("stageFrameworkDependentRegistrations") {
            outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets-framework-dependent"))
            resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            dependencyIdentityFiles.from(dependencyIdentity)
            generateProjectPri.set(false)
            executableBaseName.set("sample-app")
            includeFrameworkRuntimeAssets.set(false)
        }

        task.stage()

        val manifest = Files.readString(task.outputDirectory.get().asFile.toPath().resolve("sample-app.exe.manifest"))
        assertContainsAll(manifest,
            "<asmv3:file name='Present.dll'",
            "<winrtv1:activatableClass name='Sample.Present' threadingModel='both'/>",
        )
        assertContainsNone(manifest, "Microsoft.UI.Xaml.dll", "Microsoft.UI.Xaml.Application")
    }

    @Test
    fun runtime_assets_task_stages_lib_native_release_assets_for_cpp_winrt_packages() {
        val project = ProjectBuilder.builder().build()
        val globalPackagesRoot = project.buildPath("nuget")
        val packageRoot = globalPackagesRoot.resolve("sample.cppwinrt").resolve("1.0.0")
        Files.createDirectories(packageRoot)
        writeNuspec(packageRoot, "Sample.CppWinRT")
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

        val task = project.runtimeAssetsTask("stageCppWinRTNativeAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("cppwinrt-assets"))
            nugetPackages.set(listOf("Sample.CppWinRT@1.0.0"))
            resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            generateProjectPri.set(false)
            dependencyIdentityFiles.from(project.files())
        }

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
        val globalPackagesRoot = project.buildPath("winapp-nuget")
        val packageRoot = globalPackagesRoot.resolve("sample.winapp.package/1.0.0")
        Files.createDirectories(packageRoot)
        writeNuspec(packageRoot, "Sample.WinApp.Package")
        val nativeRoot = packageRoot.resolve("lib/native/Release/x64")
        Files.createDirectories(nativeRoot.resolve("Resources"))
        Files.writeString(nativeRoot.resolve("Sample.WinApp.Package.dll"), "dll")
        Files.writeString(nativeRoot.resolve("Sample.WinApp.Package.pri"), "pri")
        Files.writeString(nativeRoot.resolve("Resources/Control.xaml"), "xaml")

        val winAppRoot = project.buildPath("generated-winapp/.winapp")
        val winAppBin = winAppRoot.resolve("bin")
        Files.createDirectories(winAppBin.resolve("x64/plugins"))
        Files.writeString(winAppBin.resolve("x64/plugins/runtime.dat"), "runtime")
        Files.writeString(winAppBin.resolve("x64/plugins/runtime.pdb"), "implicit-symbols")
        val debugSymbols = project.projectDir.toPath().resolve("DeclaredComponent.pdb")
        Files.writeString(debugSymbols, "explicit-symbols")
        val lockfile = winAppRoot.resolve("winmds.lock.json")
        Files.writeString(lockfile, """
            {
              "schema": 3,
              "nuget_cache_dir": "${globalPackagesRoot.toString().replace("\\", "\\\\")}",
              "packages": [
                {"name":"Microsoft.Windows.SDK.BuildTools","version":"10.0.26100.1742","winmds":[]},
                {"name":"Sample.WinApp.Package","version":"1.0.0","winmds":[]}
              ]
            }
        """.trimIndent())

        val task = project.runtimeAssetsTask("stageWinAppResolvedRuntimeAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("winapp-runtime-assets"))
            nugetPackages.set(listOf("Sample.WinApp.Package@1.0.0"))
            nugetPackageContentFiles.from(project.files())
            winAppRuntimeAssetDirectories.from(winAppBin)
            runtimeAssetFiles.from(debugSymbols)
            winAppRestoreLockFiles.from(lockfile)
            generateProjectPri.set(false)
            dependencyIdentityFiles.from(project.files())
        }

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
        val globalPackagesRoot = project.buildPath("nuget")
        val packageRoot = globalPackagesRoot.resolve("sample.cppwinui").resolve("1.0.0")
        Files.createDirectories(packageRoot)
        writeNuspec(packageRoot, "Sample.CppWinUI")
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

        val task = project.runtimeAssetsTask("stageCppWinUINativeAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("cppwinui-assets"))
            nugetPackages.set(listOf("Sample.CppWinUI@1.0.0"))
            resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            generateProjectPri.set(false)
            dependencyIdentityFiles.from(project.files())
        }

        task.stage()

        val providers = Files.readAllLines(
            task.outputDirectory.get().asFile.toPath().resolve(WinUIRuntimeAssetManifests.xamlMetadataProvidersFileName),
        )
        assertEquals(listOf("Microsoft.Custom.Provider", "WinUI3Package.XamlMetaDataProvider", "Windows.Custom.Provider"), providers)
        val registration = Files.readString(
            task.outputDirectory.get().asFile.toPath()
                .resolve("registrations/generated/WinUI3Package/LiftedWinRTClassRegistrations.xml"),
        )
        assertContainsAll(registration,
            "<Path>WinUI3Package.dll</Path>", "Microsoft.Custom.Provider",
            """ActivatableClassId="WinUI3Package.XamlMetaDataProvider"""",
            """ActivatableClassId="WinUI3Package.Shimmer"""",
            """ActivatableClassId="WinUI3Package.Shimmer_Resource"""",
        )
    }

    @Test
    fun runtime_assets_task_stages_windowsappsdk_self_contained_framework_assets() {
        val project = ProjectBuilder.builder().build()
        val globalPackagesRoot = project.buildPath("nuget")
        val packageRoot = globalPackagesRoot.resolve("microsoft.windowsappsdk.winui").resolve("1.8.251105000")
        Files.createDirectories(packageRoot)
        Files.writeString(packageRoot.resolve("Microsoft.WindowsAppSDK.WinUI.nuspec"), """
            <package>
              <metadata>
                <id>Microsoft.WindowsAppSDK.WinUI</id>
                <version>1.8.251105000</version>
              </metadata>
            </package>
        """.trimIndent())
        Files.createDirectories(packageRoot.resolve("runtimes-framework/win-x64/native/Microsoft.UI.Xaml"))
        Files.writeString(packageRoot.resolve("runtimes-framework/win-x64/native/Microsoft.UI.Xaml.Controls.pri"), "pri")
        Files.writeString(packageRoot.resolve("runtimes-framework/win-x64/native/Microsoft.UI.Xaml/Controls.pri"), "nested")
        Files.createDirectories(packageRoot.resolve("build/native"))
        Files.writeString(packageRoot.resolve("build/native/LiftedWinRTClassRegistrations.xml"), "<Registrations />")
        Files.createDirectories(packageRoot.resolve("include"))
        Files.writeString(packageRoot.resolve("include/WindowsAppSDK-VersionInfo.h"), "version")
        val dependencyIdentity = project.dependencyIdentity("kotlin-winrt", """{"nugetPackages":["Microsoft.WindowsAppSDK.WinUI@1.8.251105000"]}""")

        val task = project.runtimeAssetsTask("stageWindowsAppSdkAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("windowsappsdk-assets"))
            resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            dependencyIdentityFiles.from(dependencyIdentity)
        }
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
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val globalPackagesRoot = project.buildPath("nuget")
        val packageRoot = globalPackagesRoot.resolve("sample.resources").resolve("1.0.0")
        Files.createDirectories(packageRoot)
        writeNuspec(packageRoot, "Sample.Resources")
        Files.createDirectories(packageRoot.resolve("runtimes-framework/win-x64/native/Component"))
        Files.writeString(packageRoot.resolve("runtimes-framework/win-x64/native/Component/Controls.pri"), "pri")
        val manifest = project.buildPath("Package.appxmanifest")
        Files.createDirectories(manifest.parent)
        Files.writeString(manifest, """
            <Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10">
              <Resources>
                <Resource Language="fr-FR" />
              </Resources>
            </Package>
        """.trimIndent())
        val makePriLog = project.buildPath("makepri.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri.cmd"), makePriLog, languagePri = "fr-FR")
        val projectResources = project.buildPath("project-resources")
        Files.createDirectories(projectResources.resolve("Strings/en-US"))
        Files.writeString(projectResources.resolve("Strings/en-US/Resources.resw"), "resw")
        val task = project.runtimeAssetsTask("stagePriAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("pri-assets"))
            nugetPackages.set(listOf("Sample.Resources@1.0.0"))
            resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            generateProjectPri.set(true)
            projectPriIndexName.set("Contoso.App")
            projectPriInitialPath.set("Appx")
            projectPriDefaultLanguage.set("")
            projectPriDefaultQualifiers.set(listOf("scale-100"))
            makePriExecutable.set(makePri.toString())
            windowsSdkVersion.set("")
            dependencyIdentityFiles.from(project.files())
            appxManifestFiles.from(manifest)
            projectPriResourceFiles.from(projectResources)
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("Component/Controls.pri")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("resources.pri")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("resources.language-fr-FR.pri")))
        assertTrue(Files.isRegularFile(task.temporaryDir.toPath().resolve("project-pri/Appx/Strings/en-US/Resources.resw")))
        val priConfig = Files.readString(task.temporaryDir.toPath().resolve("project-pri-config/priconfig.xml"))
        assertContainsAll(priConfig, "Language", "fr-FR", "Scale", "100")
        val makePriArgs = readFakeToolArguments(makePriLog)
        assertFalse(makePriArgs.contains("createconfig"))
        assertTrue(makePriArgs.contains("new"))
        assertArgumentPair(makePriArgs, "/in", "Contoso.App")
    }

    @Test
    fun runtime_assets_task_uses_manifest_identity_as_default_project_pri_index_name() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val manifest = project.buildPath("PackageIdentity.appxmanifest")
        Files.createDirectories(manifest.parent)
        Files.writeString(manifest, """
            <Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10">
              <Identity Name="Contoso.ManifestIdentity" Publisher="CN=Contoso" Version="1.0.0.0" />
              <Resources>
                <Resource Language="en-US" />
              </Resources>
            </Package>
        """.trimIndent())
        val resource = project.projectDir.toPath().resolve("Strings/en-US/Resources.resw")
        Files.createDirectories(resource.parent)
        Files.writeString(resource, "resw")
        val makePriLog = project.buildPath("makepri-manifest-index.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-manifest-index.cmd"), makePriLog)
        val task = project.runtimeAssetsTask("stageManifestIndexPriAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("pri-manifest-index-assets"))
            generateProjectPri.set(true)
            projectPriIndexName.set("")
            projectPriFallbackIndexName.set("GradleProjectName")
            projectPriInitialPath.set("Appx")
            projectPriDefaultLanguage.set("")
            projectPriDefaultQualifiers.set(listOf("scale-100"))
            enableDefaultProjectPriResources.set(true)
            defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            defaultProjectPriResourceFiles.from(
                project.fileTree(project.projectDir) { spec -> spec.include("**/*.resw") },
            )
            appxManifestFiles.from(manifest)
            makePriExecutable.set(makePri.toString())
            windowsSdkVersion.set("")
            dependencyIdentityFiles.from(project.files())
        }

        task.stage()

        val makePriArgs = readFakeToolArguments(makePriLog)
        assertArgumentPair(makePriArgs, "/in", "Contoso.ManifestIdentity")
    }

    @Test
    fun runtime_assets_task_deduplicates_application_pri_inputs_by_target_path() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val globalPackagesRoot = project.buildPath("nuget")
        val packageRoot = globalPackagesRoot.resolve("sample.resources").resolve("1.0.0")
        Files.createDirectories(packageRoot)
        writeNuspec(packageRoot, "Sample.Resources")
        Files.createDirectories(packageRoot.resolve("runtimes-framework/win-x64/native/Component"))
        Files.writeString(packageRoot.resolve("runtimes-framework/win-x64/native/Component/Controls.pri"), "component-pri")
        val makePriLog = project.buildPath("makepri-dedupe.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-dedupe.cmd"), makePriLog)
        val projectResources = project.buildPath("project-resources-dedupe")
        Files.createDirectories(projectResources.resolve("Component"))
        Files.writeString(projectResources.resolve("Component/Controls.pri"), "project-pri")
        val task = project.runtimeAssetsTask("stagePriDedupeAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("pri-dedupe-assets"))
            nugetPackages.set(listOf("Sample.Resources@1.0.0"))
            resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            generateProjectPri.set(true)
            projectPriIndexName.set("Contoso.App")
            projectPriInitialPath.set("")
            projectPriDefaultLanguage.set("en-US")
            projectPriDefaultQualifiers.set(listOf("scale-100"))
            makePriExecutable.set(makePri.toString())
            windowsSdkVersion.set("")
            dependencyIdentityFiles.from(project.files())
            projectPriResourceFiles.from(projectResources)
        }

        task.stage()

        val projectPriInput = task.temporaryDir.toPath().resolve("project-pri/Component/Controls.pri")
        assertEquals("component-pri", Files.readString(projectPriInput))
        val makePriCalls = Files.readString(makePriLog)
        assertContainsAll(makePriCalls, "new")
    }

    @Test
    fun runtime_assets_task_stages_default_project_resw_resources() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val resource = project.projectDir.toPath().resolve("Strings/en-US/Resources.resw")
        Files.createDirectories(resource.parent)
        Files.writeString(resource, "resw")
        val makePriLog = project.buildPath("makepri-default-resw.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-default-resw.cmd"), makePriLog)
        val task = project.runtimeAssetsTask("stageDefaultReswPriAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("pri-default-resw-assets"))
            generateProjectPri.set(true)
            configureContosoPri()
            enableDefaultProjectPriResources.set(true)
            defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            defaultProjectPriResourceFiles.from(
                project.fileTree(project.projectDir) { spec -> spec.include("**/*.resw") },
            )
            makePriExecutable.set(makePri.toString())
            windowsSdkVersion.set("")
            dependencyIdentityFiles.from(project.files())
        }

        task.stage()

        assertTrue(
            Files.isRegularFile(task.temporaryDir.toPath().resolve("project-pri/Appx/Strings/en-US/Resources.resw")),
        )
        val makePriCalls = Files.readString(makePriLog)
        assertContainsAll(makePriCalls, "new")
    }

    @Test
    fun runtime_assets_task_stages_explicit_project_pri_resource_relative_to_project_root() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val resource = project.projectDir.toPath().resolve("Strings/en-US/AppResources.resw")
        Files.createDirectories(resource.parent)
        Files.writeString(resource, "resw")
        val makePriLog = project.buildPath("makepri-explicit-resw.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-explicit-resw.cmd"), makePriLog)
        val task = project.runtimeAssetsTask("stageExplicitReswPriAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("pri-explicit-resw-assets"))
            generateProjectPri.set(true)
            configureContosoPri()
            enableDefaultProjectPriResources.set(false)
            defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            projectPriResourceFiles.from(resource)
            makePriExecutable.set(makePri.toString())
            windowsSdkVersion.set("")
            dependencyIdentityFiles.from(project.files())
        }

        task.stage()

        assertTrue(
            Files.isRegularFile(task.temporaryDir.toPath().resolve("project-pri/Appx/Strings/en-US/AppResources.resw")),
        )
        val makePriCalls = Files.readString(makePriLog)
        assertContainsAll(makePriCalls, "new")
    }

    @Test
    fun runtime_assets_task_stages_explicit_project_directories_relative_to_project_root() {
        if (!isWindows) return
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
        val makePriLog = project.buildPath("makepri-explicit-directories.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-explicit-directories.cmd"), makePriLog)
        val task = project.runtimeAssetsTask("stageExplicitDirectoryPriAssets") {
            outputDirectory.set(project.layout.buildDirectory.dir("pri-explicit-directory-assets"))
            generateProjectPri.set(true)
            configureContosoPri()
            enableDefaultProjectPriResources.set(false)
            defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            projectPriResourceFiles.from(strings.parent.parent)
            projectPriLayoutFiles.from(page.parent)
            projectPriContentFiles.from(image.parent)
            makePriExecutable.set(makePri.toString())
            windowsSdkVersion.set("")
            dependencyIdentityFiles.from(project.files())
        }

        task.stage()

        val projectPriRoot = task.temporaryDir.toPath().resolve("project-pri/Appx")
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("Strings/en-US/DirectoryResources.resw")))
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("Views/DirectoryPage.xaml")))
        assertTrue(Files.isRegularFile(projectPriRoot.resolve("Assets/DirectoryLogo.png")))
        val makePriCalls = Files.readString(makePriLog)
        assertContainsAll(makePriCalls, "new")
    }

    @Test
    fun application_package_task_applies_explicit_project_pri_target_paths() {
        if (!isWindows) return
        val project = ProjectBuilder.builder().build()
        val runtimeAssets = Files.createDirectories(project.buildPath("runtime-assets-input"))
        val resource = project.projectDir.toPath().resolve("Resources/AppResources.resw")
        val page = project.projectDir.toPath().resolve("Views/AppPage.xaml")
        val image = project.projectDir.toPath().resolve("Images/AppLogo.png")
        Files.createDirectories(resource.parent)
        Files.createDirectories(page.parent)
        Files.createDirectories(image.parent)
        Files.writeString(resource, "resw")
        Files.writeString(page, "<Page />")
        Files.write(image, byteArrayOf(0x50, 0x4e, 0x47))
        val makePriLog = project.buildPath("makepri-target-path.log")
        val makePri = writeFakeMakePri(project.buildPath("fake-makepri-target-path.cmd"), makePriLog)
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
        assertContainsAll(makePriCalls, "new")
    }
}
