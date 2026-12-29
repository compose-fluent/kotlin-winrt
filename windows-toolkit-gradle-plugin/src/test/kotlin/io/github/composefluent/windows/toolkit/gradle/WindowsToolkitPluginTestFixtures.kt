@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.metadata.WinRTAuthoredRuntimeClassDescriptor
import io.github.composefluent.winrt.metadata.WinRTComInteropAdapters
import io.github.composefluent.winrt.metadata.WinRTPortableExecutableMetadataWriter
import io.github.composefluent.winrt.metadata.WinRTPortableExecutableInterfaceDescriptor
import org.gradle.api.Project
import org.gradle.api.artifacts.Dependency
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.FileCollectionDependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.GradleRunner
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.nio.file.Files
import java.nio.file.Path
import java.nio.ByteBuffer
import java.nio.ByteOrder

// File dependencies do not carry the runtime POM's contracts dependency.
internal fun runtimeContractsJarPath(): String =
    Path.of(io.github.composefluent.winrt.runtime.Guid::class.java.protectionDomain.codeSource.location.toURI())
        .toString().replace("\\", "/")

internal fun runtimeJarPath(): Path {
    val runtimeLibs = Path.of("../winrt-runtime/build/libs").toAbsolutePath().normalize()
    return Files.list(runtimeLibs).use { stream ->
        stream.filter { path ->
            val name = path.fileName.toString()
            name.startsWith("winrt-runtime-jvm-") && name.endsWith(".jar")
        }.findFirst().orElseThrow { NoSuchElementException("Missing winrt-runtime JVM jar under $runtimeLibs") }
    }
}

internal fun authoringJarPath(): Path {
    val authoringLibs = Path.of("../winrt-authoring/build/libs").toAbsolutePath().normalize()
    return Files.list(authoringLibs).use { stream ->
        stream.filter { path ->
            val name = path.fileName.toString()
            name.startsWith("winrt-authoring-jvm-") && name.endsWith(".jar")
        }.findFirst().orElseThrow { NoSuchElementException("Missing winrt-authoring JVM jar under $authoringLibs") }
    }
}

internal fun Project.packageStageTask(
    name: String,
    runtimeAssets: Path,
    configure: StageWinAppPackageTask.() -> Unit,
) = tasks.register(name, StageWinAppPackageTask::class.java) { task ->
    task.runtimeAssetsDirectory.set(runtimeAssets.toFile())
    task.projectPriIndexName.set("Contoso.App")
    task.projectPriFallbackIndexName.set("ContosoFallback")
    task.projectPriDefaultLanguage.set("en-US")
    task.projectPriDefaultQualifiers.set(listOf("scale-100"))
    task.enableDefaultProjectPriResources.set(false)
    task.defaultProjectPriResourceRoot.set(layout.projectDirectory)
    task.windowsSdkVersion.set("")
    task.runtimeIdentifier.set("win-x64")
    configure(task)
}.get()

internal val windowsComInteropSourceAdditionTypeNamesByUac: Map<Int, Set<String>> = run {
    val uac1 = setOf(
        "windows.applicationmodel.datatransfer.DataTransferManagerInterop",
        "windows.applicationmodel.datatransfer.dragdrop.core.DragDropManagerInterop",
        "windows.graphics.printing.PrintManagerInterop",
        "windows.media.SystemMediaTransportControlsInterop",
        "windows.media.playto.PlayToManagerInterop",
        "windows.security.authentication.web.core.WebAuthenticationCoreManagerInterop",
        "windows.security.credentials.ui.UserConsentVerifierInterop",
        "windows.ui.applicationsettings.AccountsSettingsPaneInterop",
        "windows.ui.viewmanagement.InputPaneInterop",
        "windows.ui.viewmanagement.UIViewSettingsInterop",
        "winrt.interop.InitializeWithWindow",
        "winrt.interop.WindowNative",
    )
    val uac2 = uac1 + "windows.ui.input.spatial.SpatialInteractionManagerInterop"
    val uac3 = uac2 + setOf(
        "windows.ui.input.RadialControllerConfigurationInterop",
        "windows.ui.input.RadialControllerInterop",
    )
    val uac4 = uac3 + "windows.ui.input.core.RadialControllerIndependentInputSourceInterop"
    mapOf(
        1 to uac1,
        2 to uac2,
        3 to uac3,
        4 to uac4,
        14 to uac4,
        15 to uac4 + "windows.graphics.display.DisplayInformationInterop",
    )
}

internal data class GradleWindowsSdkFixture(
    val root: Path,
    val version: String,
    val winmd: Path,
)

internal fun writeGradleWindowsSdkFixture(uac: Int): GradleWindowsSdkFixture {
    val root = Files.createTempDirectory("kotlin-winrt-gradle-windows-sdk-uac-$uac-")
    val version = "10.0.20000.$uac"
    val contractName = "Windows.Foundation.UniversalApiContract"
    val contractVersion = "$uac.0.0.0"
    val platformXml = root.resolve("Platforms/UAP/$version/Platform.xml")
    Files.createDirectories(platformXml.parent)
    Files.writeString(
        platformXml,
        """
        <ApplicationPlatform xmlns="urn:schemas-microsoft-com:platform">
          <ContainedApiContracts>
            <ApiContract name="$contractName" version="$contractVersion" />
          </ContainedApiContracts>
        </ApplicationPlatform>
        """.trimIndent(),
    )

    val winmd = root.resolve("References/$version/$contractName/$contractVersion/$contractName.winmd")
    val intrinsicInterfaceNames = setOf(
        "Windows.Foundation.IAsyncAction",
        "Windows.Foundation.IAsyncOperation`1",
    )
    val runtimeClassNames = WinRTComInteropAdapters.all
        .flatMap { adapter -> adapter.requiredTypeNames }
        .filterNot(intrinsicInterfaceNames::contains)
        .distinct()
        .sorted()
    val defaultInterfaceNames = runtimeClassNames.associateWith { runtimeClassName ->
        val namespace = runtimeClassName.substringBeforeLast('.')
        val name = runtimeClassName.substringAfterLast('.')
        "$namespace.I$name"
    }
    val interfaceNames = (intrinsicInterfaceNames + defaultInterfaceNames.values).sorted()
    WinRTPortableExecutableMetadataWriter.writeProjectionFixtureWinmd(
        assemblyName = contractName,
        interfaces = interfaceNames.mapIndexed { index, interfaceName ->
            WinRTPortableExecutableInterfaceDescriptor(
                interfaceName = interfaceName,
                iid = "00000000-0000-0000-0000-${(index + 1).toString().padStart(12, '0')}",
            )
        },
        runtimeClasses = runtimeClassNames.map { runtimeClassName ->
            WinRTAuthoredRuntimeClassDescriptor(
                runtimeClassName = runtimeClassName,
                interfaceNames = listOf(defaultInterfaceNames.getValue(runtimeClassName)),
            )
        },
        outputFile = winmd,
    )
    return GradleWindowsSdkFixture(root, version, winmd)
}

internal fun writeIdentityFromSourceAdditionManifest(manifest: Path?): java.io.File {
    val projectDir = Files.createTempDirectory("kotlin-winrt-source-addition-identity-")
    val project = ProjectBuilder.builder().withProjectDir(projectDir.toFile()).build()
    project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
    val task = project.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()
    task.sourceAdditionManifestFiles.setFrom(manifest?.toFile()?.let(::listOf).orEmpty())
    task.generate()
    return task.outputFile.get().asFile
}

internal fun writeMinimalGradleFixture(projectDir: Path, projectName: String) {
    writeFixtureSettings(projectDir, projectName)
    writeFixtureProperties(projectDir)
}

internal fun writeFixtureSettings(projectDir: Path, projectName: String, vararg modules: String) {
    writeGradleFile(
        projectDir.resolve("settings.gradle.kts"),
        """
        pluginManagement {
            repositories {
                gradlePluginPortal()
                mavenCentral()
            }
        }
        dependencyResolutionManagement {
            repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
            repositories {
                mavenCentral()
            }
        }
        rootProject.name = "$projectName"
        """.trimIndent() + modules.joinToString("") { "\ninclude(\"$it\")" },
    )
}

internal fun writeFixtureProperties(projectDir: Path, heapMb: Int = 384, inProcess: Boolean = true, native: Boolean = false) {
    writeGradleFile(
        projectDir.resolve("gradle.properties"),
        """
        org.gradle.jvmargs=-Xmx${heapMb}m -XX:CICompilerCount=1 -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8
        org.gradle.daemon=false
        org.gradle.workers.max=1
        """.trimIndent() + buildString {
            if (inProcess) append("\nkotlin.compiler.execution.strategy=in-process")
            if (native) append("\nkotlin.native.disableCompilerDaemon=true\nkotlin.native.jvmArgs=-Xmx3g")
        },
    )
}

internal fun windowsSdkFixtureEnvironment(root: Path): Map<String, String> =
    System.getenv().toMutableMap().apply {
        put("KOTLIN_WINRT_WINDOWS_SDK_ROOT", root.toString())
    }

internal fun writeGradleFile(path: Path, content: String) {
    Files.createDirectories(path.parent)
    Files.writeString(path, content)
}

internal fun repositoryRoot(): Path =
    generateSequence(Path.of("").toAbsolutePath().normalize()) { path -> path.parent }
        .firstOrNull { path ->
            Files.isRegularFile(path.resolve("settings.gradle.kts")) &&
                Files.isDirectory(path.resolve("winrt-projections"))
        }
        ?: error("Unable to locate kotlin-winrt repository root from ${Path.of("").toAbsolutePath().normalize()}.")

internal fun taskDependencyNames(task: org.gradle.api.Task): Set<String> =
    task.taskDependencies.getDependencies(task).map { it.name }.toSet()

internal fun declaredTaskDependencyNames(task: org.gradle.api.Task): Set<String> =
    task.dependsOn.mapNotNull { dependency ->
        when (dependency) {
            is String -> dependency
            is org.gradle.api.Task -> dependency.name
            is org.gradle.api.tasks.TaskProvider<*> -> dependency.name
            else -> null
        }
    }.toSet()

internal fun commandExists(name: String): Boolean =
    runCatching {
        ProcessBuilder("cmd.exe", "/c", "where", name)
            .redirectErrorStream(true)
            .start()
            .waitFor() == 0
    }.getOrDefault(false)

internal fun readPeSubsystem(executable: Path): Int {
    val bytes = Files.readAllBytes(executable)
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val peHeaderOffset = buffer.getInt(0x3c)
    val optionalHeaderOffset = peHeaderOffset + 24
    return buffer.getShort(optionalHeaderOffset + 0x44).toInt() and 0xffff
}

internal inline fun <T> withSystemProperty(name: String, value: String, block: () -> T): T {
    val previous = System.getProperty(name)
    System.setProperty(name, value)
    return try {
        block()
    } finally {
        if (previous == null) {
            System.clearProperty(name)
        } else {
            System.setProperty(name, previous)
        }
    }
}

internal fun writeFakeMakePri(path: Path, log: Path, languagePri: String = ""): Path {
    Files.createDirectories(path.parent)
    Files.writeString(
        path,
        """
        @echo off
        set output=
        set operation=
        :next
        if "%~1"=="" goto done
        >>"${log.toString()}" echo(%~1
        if /I "%~1"=="dump" set operation=dump
        if /I "%~1"=="/of" (
          set output=%~2
        )
        shift
        goto next
        :done
        if /I "%operation%"=="dump" (
          >"%output%" echo ^<?xml version="1.0" encoding="UTF-8"?^>
          >>"%output%" echo ^<PriInfo^>^</PriInfo^>
          exit /b 0
        )
        if not "%output%"=="" (
          echo fake-pri>"%output%"
          if not "${languagePri}"=="" (
            for %%I in ("%output%") do echo fake-language-pri>"%%~dpIresources.language-${languagePri}.pri"
          )
        )
        exit /b 0
        """.trimIndent(),
    )
    return path
}

internal fun writeFakeWinApp(path: Path, log: Path): Path {
    Files.createDirectories(path.parent)
    Files.writeString(
        path,
        """
        @echo off
        if /I "%~1"=="--version" (
          echo ${WinAppCliDefaults.VERSION}
          exit /b 0
        )
        set operation=
        set output=
        set directory=
        :next
        if "%~1"=="" goto done
        >>"${log.toString()}" echo(%~1
        if /I "%~1"=="package" set operation=package
        if /I "%~1"=="unpack" set operation=unpack
        if /I "%~1"=="--output" set output=%~2
        if /I "%~1"=="/d" set directory=%~2
        shift
        goto next
        :done
        if /I "%operation%"=="package" if not "%output%"=="" (
          echo fake-msix>"%output%"
        )
        if /I "%operation%"=="unpack" if not "%directory%"=="" (
          mkdir "%directory%" 2>nul
          mkdir "%directory%\App" 2>nul
          mkdir "%directory%\Assets" 2>nul
          echo fake-exe>"%directory%\App\Contoso.exe"
          echo fake-logo>"%directory%\Assets\StoreLogo.png"
          echo fake-logo>"%directory%\Assets\Square150x150Logo.png"
          echo fake-logo>"%directory%\Assets\Square44x44Logo.png"
          (
            echo ^<Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10" xmlns:uap="http://schemas.microsoft.com/appx/manifest/uap/windows10"^>
            echo   ^<Identity Name="Contoso.App" Publisher="CN=Contoso" Version="1.0.0.0" /^>
            echo   ^<Properties^>
            echo     ^<DisplayName^>Contoso^</DisplayName^>
            echo     ^<PublisherDisplayName^>Contoso^</PublisherDisplayName^>
            echo     ^<Logo^>Assets/StoreLogo.png^</Logo^>
            echo   ^</Properties^>
            echo   ^<Applications^>
            echo     ^<Application Id="App" Executable="App/Contoso.exe" EntryPoint="Contoso.App"^>
            echo       ^<uap:VisualElements DisplayName="Contoso" Description="Contoso app" BackgroundColor="transparent" Square150x150Logo="Assets/Square150x150Logo.png" Square44x44Logo="Assets/Square44x44Logo.png" /^>
            echo     ^</Application^>
            echo   ^</Applications^>
            echo ^</Package^>
          )>"%directory%\AppxManifest.xml"
        )
        exit /b 0
        """.trimIndent(),
    )
    return path
}

internal fun writeFakeMakeAppx(path: Path, log: Path): Path {
    Files.createDirectories(path.parent)
    Files.writeString(
        path,
        """
        @echo off
        set command=%~1
        set output=
        set directory=
        :next
        if "%~1"=="" goto done
        >>"${log.toString()}" echo(%~1
        if /I "%~1"=="/p" (
          set output=%~2
        )
        if /I "%~1"=="/d" (
          set directory=%~2
        )
        shift
        goto next
        :done
        if /I "%command%"=="pack" if not "%output%"=="" (
          echo fake-msix>"%output%"
        )
        if /I "%command%"=="unpack" if not "%directory%"=="" (
          mkdir "%directory%" 2>nul
          mkdir "%directory%\App" 2>nul
          mkdir "%directory%\Assets" 2>nul
          echo fake-exe>"%directory%\App\Contoso.exe"
          echo fake-logo>"%directory%\Assets\StoreLogo.png"
          echo fake-logo>"%directory%\Assets\Square150x150Logo.png"
          echo fake-logo>"%directory%\Assets\Square44x44Logo.png"
          (
            echo ^<Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10" xmlns:uap="http://schemas.microsoft.com/appx/manifest/uap/windows10"^>
            echo   ^<Identity Name="Contoso.App" Publisher="CN=Contoso" Version="1.0.0.0" /^>
            echo   ^<Properties^>
            echo     ^<DisplayName^>Contoso^</DisplayName^>
            echo     ^<PublisherDisplayName^>Contoso^</PublisherDisplayName^>
            echo     ^<Logo^>Assets/StoreLogo.png^</Logo^>
            echo   ^</Properties^>
            echo   ^<Applications^>
            echo     ^<Application Id="App" Executable="App/Contoso.exe" EntryPoint="Contoso.App"^>
            echo       ^<uap:VisualElements DisplayName="Contoso" Description="Contoso app" BackgroundColor="transparent" Square150x150Logo="Assets/Square150x150Logo.png" Square44x44Logo="Assets/Square44x44Logo.png" /^>
            echo     ^</Application^>
            echo   ^</Applications^>
            echo ^</Package^>
          )>"%directory%\AppxManifest.xml"
        )
        exit /b 0
        """.trimIndent(),
    )
    return path
}

internal fun writeFakeMakeAppxUnpackWithoutManifest(path: Path): Path {
    Files.createDirectories(path.parent)
    Files.writeString(
        path,
        """
        @echo off
        exit /b 0
        """.trimIndent(),
    )
    return path
}

internal fun writeFakeMakeAppxUnpackWithoutPayload(path: Path): Path {
    Files.createDirectories(path.parent)
    Files.writeString(
        path,
        """
        @echo off
        set directory=
        :next
        if "%~1"=="" goto done
        if /I "%~1"=="/d" (
          set directory=%~2
          shift
        )
        shift
        goto next
        :done
        if not "%directory%"=="" (
          mkdir "%directory%" 2>nul
          (
            echo ^<Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10" xmlns:uap="http://schemas.microsoft.com/appx/manifest/uap/windows10"^>
            echo   ^<Identity Name="Contoso.App" Publisher="CN=Contoso" Version="1.0.0.0" /^>
            echo   ^<Properties^>
            echo     ^<DisplayName^>Contoso^</DisplayName^>
            echo     ^<PublisherDisplayName^>Contoso^</PublisherDisplayName^>
            echo     ^<Logo^>Assets/StoreLogo.png^</Logo^>
            echo   ^</Properties^>
            echo   ^<Applications^>
            echo     ^<Application Id="App" Executable="App/Contoso.exe" EntryPoint="Contoso.App"^>
            echo       ^<uap:VisualElements DisplayName="Contoso" Description="Contoso app" BackgroundColor="transparent" Square150x150Logo="Assets/Square150x150Logo.png" Square44x44Logo="Assets/Square44x44Logo.png" /^>
            echo     ^</Application^>
            echo   ^</Applications^>
            echo ^</Package^>
          )>"%directory%\AppxManifest.xml"
        )
        exit /b 0
        """.trimIndent(),
    )
    return path
}

internal fun writeFakeMakeAppxWithoutOutput(path: Path): Path {
    Files.createDirectories(path.parent)
    Files.writeString(
        path,
        """
        @echo off
        exit /b 0
        """.trimIndent(),
    )
    return path
}

internal fun writeFailingFakeMakeAppx(path: Path): Path {
    Files.createDirectories(path.parent)
    Files.writeString(
        path,
        """
        @echo off
        exit /b 1
        """.trimIndent(),
    )
    return path
}

internal fun writeFakeSignTool(path: Path, log: Path): Path {
    Files.createDirectories(path.parent)
    Files.writeString(
        path,
        """
        @echo off
        :writeArgs
        if "%~1"=="" exit /b 0
        >>"${log.toString()}" echo(%~1
        shift
        goto writeArgs
        exit /b 0
        """.trimIndent(),
    )
    return path
}

internal fun readFakeToolArguments(log: Path): List<String> =
    Files.readAllLines(log).let { lines ->
        if (lines.size == 1) {
            splitFakeToolCommandLine(lines.single())
        } else {
            lines
        }
    }
        .map { it.trim().trim('"').replace("\\", "/") }
        .filter { it.isNotBlank() }

internal fun splitFakeToolCommandLine(commandLine: String): List<String> {
    val arguments = mutableListOf<String>()
    val current = StringBuilder()
    var inQuotes = false
    commandLine.forEach { character ->
        when {
            character == '"' -> inQuotes = !inQuotes
            character.isWhitespace() && !inQuotes -> {
                if (current.isNotEmpty()) {
                    arguments += current.toString()
                    current.clear()
                }
            }
            else -> current.append(character)
        }
    }
    if (current.isNotEmpty()) {
        arguments += current.toString()
    }
    return arguments
}

internal fun assertArgumentPair(arguments: List<String>, option: String, value: String) {
    val optionIndex = arguments.indexOf(option)
    assertTrue("Expected fake tool arguments to contain $option in $arguments", optionIndex >= 0)
    assertTrue(
        "Expected $option to be followed by $value in $arguments",
        optionIndex + 1 < arguments.size && arguments[optionIndex + 1] == value,
    )
}

internal fun writeFailingFakeSignTool(path: Path): Path {
    Files.createDirectories(path.parent)
    Files.writeString(
        path,
        """
        @echo off
        exit /b 1
        """.trimIndent(),
    )
    return path
}

internal fun writeFakePowerShell(path: Path, log: Path): Path {
    Files.createDirectories(path.parent)
    Files.writeString(
        path,
        """
        @echo off
        :writeArgs
        if "%~1"=="" exit /b 0
        >>"${log.toString()}" echo(%~1
        shift
        goto writeArgs
        exit /b 0
        """.trimIndent(),
    )
    return path
}

internal fun writeFailingFakePowerShell(path: Path): Path {
    Files.createDirectories(path.parent)
    Files.writeString(
        path,
        """
        @echo off
        exit /b 1
        """.trimIndent(),
    )
    return path
}

internal fun appxManifestXml(
    identityName: String = "Contoso.App",
    executable: String = "App/Contoso.exe",
    entryPoint: String = "Contoso.App",
    propertiesLogo: String = "Assets/StoreLogo.png",
    resources: String = "",
): String =
    """
    <Package
        xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10"
        xmlns:uap="http://schemas.microsoft.com/appx/manifest/uap/windows10">
      <Identity Name="$identityName" Publisher="CN=Contoso" Version="1.0.0.0" />
      <Properties>
        <DisplayName>Contoso</DisplayName>
        <PublisherDisplayName>Contoso</PublisherDisplayName>
        <Logo>$propertiesLogo</Logo>
      </Properties>
      <Applications>
        <Application Id="App" Executable="$executable" EntryPoint="$entryPoint">
          <uap:VisualElements
              DisplayName="Contoso"
              Description="Contoso app"
              BackgroundColor="transparent"
              Square150x150Logo="Assets/Square150x150Logo.png"
              Square44x44Logo="Assets/Square44x44Logo.png" />
        </Application>
      </Applications>
      $resources
    </Package>
    """.trimIndent()

internal fun writeManifestPayloadReferences(root: Path) {
    Files.createDirectories(root.resolve("App"))
    Files.createDirectories(root.resolve("Assets"))
    Files.writeString(root.resolve("App/Contoso.exe"), "exe")
    Files.write(root.resolve("Assets/StoreLogo.png"), byteArrayOf(0x50, 0x4e, 0x47))
    Files.write(root.resolve("Assets/Square150x150Logo.png"), byteArrayOf(0x50, 0x4e, 0x47))
    Files.write(root.resolve("Assets/Square44x44Logo.png"), byteArrayOf(0x50, 0x4e, 0x47))
}

internal fun assertHasKotlinWinRTRuntimeDependency(dependencies: Iterable<Dependency>) {
    assertHasKotlinWinRTClasspathDependency(dependencies, "winrt-runtime")
}

internal fun assertDoesNotHaveKotlinWinRTRuntimeDependency(dependencies: Iterable<Dependency>) {
    assertDoesNotHaveKotlinWinRTClasspathDependency(dependencies, "winrt-runtime")
}

internal fun assertHasKotlinWinRTAuthoringDependency(dependencies: Iterable<Dependency>) {
    assertHasKotlinWinRTClasspathDependency(dependencies, "winrt-authoring")
}

internal fun assertHasKotlinWinRTClasspathDependency(
    dependencies: Iterable<Dependency>,
    moduleName: String,
) {
    assertTrue(
        dependencies.joinToString(separator = "\n") { dependency ->
            val files = (dependency as? FileCollectionDependency)
                ?.files
                ?.files
                ?.joinToString(prefix = "[", postfix = "]") { file -> file.name }
                .orEmpty()
            "${dependency::class.qualifiedName}:${dependency.group}:${dependency.name}:${dependency.version}:$files"
        },
        dependencies.any { dependency ->
            dependency.name == moduleName ||
                dependency is ProjectDependency && dependency.path == ":$moduleName" ||
                dependency is FileCollectionDependency && dependency.files.files.any { file ->
                    file.name.startsWith(moduleName) && file.name.endsWith(".jar")
                }
        },
    )
}

internal fun assertHasExternalDependency(
    dependencies: Iterable<Dependency>,
    group: String,
    name: String,
    version: String,
) {
    assertTrue(
        dependencies.joinToString(separator = "\n") { dependency ->
            "${dependency::class.qualifiedName}:${dependency.group}:${dependency.name}:${dependency.version}"
        },
        dependencies.any { dependency ->
            dependency is ExternalModuleDependency &&
                dependency.group == group &&
                dependency.name == name &&
                dependency.version == version
        },
    )
}

internal fun assertHasKotlinWinRTModuleDependency(
    dependencies: Iterable<Dependency>,
    moduleName: String,
) {
    assertTrue(
        dependencies.joinToString(separator = "\n") { dependency ->
            "${dependency::class.qualifiedName}:${dependency.group}:${dependency.name}:${dependency.version}"
        },
        dependencies.any { dependency ->
            dependency.group == "io.github.compose-fluent" &&
                dependency.name == moduleName &&
                dependency.version == "0.1.0-SNAPSHOT"
        },
    )
}

internal fun assertDoesNotHaveExternalKotlinWinRTModuleDependency(
    dependencies: Iterable<Dependency>,
    moduleName: String,
) {
    assertFalse(
        dependencies.joinToString(separator = "\n") { dependency ->
            "${dependency::class.qualifiedName}:${dependency.group}:${dependency.name}:${dependency.version}"
        },
        dependencies.any { dependency ->
            dependency is ExternalModuleDependency &&
                dependency.group == "io.github.compose-fluent" &&
                dependency.name == moduleName
        },
    )
}

internal fun assertDoesNotHaveKotlinWinRTAuthoringDependency(dependencies: Iterable<Dependency>) {
    assertDoesNotHaveKotlinWinRTClasspathDependency(dependencies, "winrt-authoring")
}

internal fun assertDoesNotHaveKotlinWinRTClasspathDependency(
    dependencies: Iterable<Dependency>,
    moduleName: String,
) {
    assertFalse(
        dependencies.joinToString(separator = "\n") { dependency ->
            "${dependency::class.qualifiedName}:${dependency.group}:${dependency.name}:${dependency.version}"
        },
        dependencies.any { dependency ->
            dependency.name == moduleName ||
                dependency is ProjectDependency && dependency.path == ":$moduleName" ||
                dependency is FileCollectionDependency && dependency.files.files.any { file ->
                    Regex("${Regex.escape(moduleName)}(?:-jvm)?-[0-9].*\\.jar").matches(file.name)
                }
        },
    )
}

internal fun writeWindowsAppSdkPackage(
    nugetRoot: Path,
    packageId: String,
    version: String,
    includeWinUIFrameworkAssets: Boolean = false,
    includeWinUIWinmd: Boolean = false,
    includeLiftedRegistrations: Boolean = false,
    dependencies: List<Pair<String, String>> = emptyList(),
) {
    val packageRoot = nugetRoot.resolve(packageId.lowercase()).resolve(version)
    Files.createDirectories(packageRoot)
    Files.writeString(
        packageRoot.resolve("$packageId.nuspec"),
        """
        <package>
          <metadata>
            <id>$packageId</id>
            <version>$version</version>
            ${dependencies.toNuspecDependencies()}
          </metadata>
        </package>
        """.trimIndent(),
    )
    if (includeWinUIFrameworkAssets) {
        val nativeRoot = packageRoot.resolve("runtimes-framework/win-x64/native")
        Files.createDirectories(nativeRoot.resolve("Microsoft.UI.Xaml"))
        Files.writeString(nativeRoot.resolve("Microsoft.UI.Xaml.Controls.pri"), "pri")
        Files.writeString(nativeRoot.resolve("Microsoft.UI.Xaml/Controls.pri"), "nested")
        Files.createDirectories(packageRoot.resolve("include"))
        Files.writeString(packageRoot.resolve("include/WindowsAppSDK-VersionInfo.h"), "version")
    }
    if (includeWinUIWinmd) {
        val winmdRoot = packageRoot.resolve("lib/net8.0")
        Files.createDirectories(winmdRoot)
        WinRTPortableExecutableMetadataWriter.writeProjectionFixtureWinmd(
            assemblyName = "Microsoft.UI.Xaml",
            interfaces = listOf(
                WinRTPortableExecutableInterfaceDescriptor(
                    interfaceName = "Microsoft.UI.Xaml.IResourceDictionary",
                    iid = "11111111-2222-3333-4444-555555555555",
                ),
            ),
            runtimeClasses = listOf(
                WinRTAuthoredRuntimeClassDescriptor(
                    runtimeClassName = "Microsoft.UI.Xaml.ResourceDictionary",
                    interfaceNames = listOf("Microsoft.UI.Xaml.IResourceDictionary"),
                ),
            ),
            outputFile = winmdRoot.resolve("Microsoft.UI.Xaml.winmd"),
        )
    }
    if (includeLiftedRegistrations) {
        Files.createDirectories(packageRoot.resolve("build/native"))
        Files.writeString(packageRoot.resolve("build/native/LiftedWinRTClassRegistrations.xml"), "<Registrations />")
    }
}

internal fun List<Pair<String, String>>.toNuspecDependencies(): String {
    if (isEmpty()) {
        return ""
    }
    return joinToString(
        separator = System.lineSeparator(),
        prefix = "<dependencies>${System.lineSeparator()}",
        postfix = "${System.lineSeparator()}</dependencies>",
    ) { (id, version) -> """<dependency id="$id" version="$version" />""" }
}

/** Test CLI publishes the same authoritative lock contract as WinApp, using fixture packages. */
internal fun writeWinAppRestoreFixture(cacheRoot: Path): Path {
    fun quoted(path: Path) = "\"" + path.toAbsolutePath().toString().replace("\\", "/") + "\""
    val packages = Files.walk(cacheRoot).use { paths ->
        paths.filter { it.toString().endsWith(".nuspec") }.map { nuspec ->
            val root = nuspec.parent
            val name = root.parent.fileName.toString()
            val version = root.fileName.toString()
            val winmds = Files.walk(root).use { files ->
                files.filter { it.toString().endsWith(".winmd") }.map(::quoted).toList()
            }
            """{"name":"$name","version":"$version","winmds":[${winmds.joinToString()}]}"""
        }.toList()
    }
    val lock = cacheRoot.resolve("fixture-lock.json")
    Files.writeString(lock, """{"schema":3,"nuget_cache_dir":${quoted(cacheRoot)},"packages":[${packages.joinToString()}]}""")
    return cacheRoot.resolve("winapp.cmd").also { cli ->
        Files.writeString(cli, """
            @echo off
            if /I "%~1"=="--version" (
              echo ${WinAppCliDefaults.VERSION}
              exit /b 0
            )
            mkdir .winapp\bin 2>nul
            copy /Y "$lock" .winapp\winmds.lock.json >nul
            exit /b %ERRORLEVEL%
        """.trimIndent())
    }
}
internal fun writeRuntimePackageManifest(packageRoot: Path): Path =
    packageRoot.parent.resolve("runtime-packages.json").also {
        writeResolvedRuntimeNuGetPackages(it, listOf(packageRoot))
    }

internal fun assertContainsAll(text: String, vararg fragments: String) {
    for (fragment in fragments) assertTrue("Missing <$fragment> in:\n$text", fragment in text)
}

internal fun assertContainsNone(text: String, vararg fragments: String) {
    for (fragment in fragments) assertFalse("Unexpected <$fragment> in:\n$text", fragment in text)
}

internal val isWindows = System.getProperty("os.name").contains("Windows", ignoreCase = true)

internal fun Project.buildPath(path: String): Path = layout.buildDirectory.get().asFile.toPath().resolve(path)

internal fun Project.dependencyIdentity(name: String, json: String): java.io.File {
    val file = buildPath("dependency/$name.json")
    Files.createDirectories(file.parent)
    return Files.writeString(file, json.trimIndent()).toFile()
}

internal fun fixtureRunner(projectDir: Path): GradleRunner =
    GradleRunner.create().withProjectDir(projectDir.toFile()).withPluginClasspath()

internal fun writeJvmToolkitBuild(projectDir: Path, script: String = "") {
    writeGradleFile(projectDir.resolve("build.gradle"), """
        plugins {
            id "org.jetbrains.kotlin.jvm" version "${KotlinWinRTCompilerVersions.default}"
            id "io.github.compose-fluent.windows-toolkit"
        }
    """.trimIndent() + "\n\n" + script.trimIndent())
}

internal fun writeKmpToolkitBuild(projectDir: Path, script: String = "") {
    writeGradleFile(projectDir.resolve("build.gradle"), """
        plugins {
            id "org.jetbrains.kotlin.multiplatform" version "${KotlinWinRTCompilerVersions.default}"
            id "io.github.compose-fluent.windows-toolkit"
        }
    """.trimIndent() + "\n\n" + script.trimIndent())
}

internal fun writeToolkitBuild(projectDir: Path, script: String = "") {
    writeGradleFile(projectDir.resolve("build.gradle"), """
        plugins {
            id "io.github.compose-fluent.windows-toolkit"
        }
    """.trimIndent() + "\n\n" + script.trimIndent())
}

internal fun runFixture(projectDir: Path, vararg arguments: String) =
    fixtureRunner(projectDir).withArguments(*arguments).forwardOutput().build()

internal fun runFailingFixture(projectDir: Path, vararg arguments: String) =
    fixtureRunner(projectDir).withArguments(*arguments).forwardOutput().buildAndFail()

internal fun Project.packageTask(
    name: String,
    packageRoot: Path,
    outputFile: Path,
    configure: PackageWinAppTask.() -> Unit,
) = tasks.register(name, PackageWinAppTask::class.java) { task ->
    task.packageDirectory.set(layout.dir(provider { packageRoot.toFile() }))
    task.outputFile.set(layout.file(provider { outputFile.toFile() }))
    task.windowsSdkVersion.set("")
    task.runtimeIdentifier.set("win-x64")
    configure(task)
}.get()

internal fun Project.verifyTask(
    name: String,
    packageFile: Path,
    markerFile: Path,
    unpackRoot: Path,
    configure: VerifyWinAppPackageTask.() -> Unit,
) = tasks.register(name, VerifyWinAppPackageTask::class.java) { task ->
    task.packageFile.set(layout.file(provider { packageFile.toFile() }))
    task.markerFile.set(layout.file(provider { markerFile.toFile() }))
    task.unpackDirectory.set(layout.dir(provider { unpackRoot.toFile() }))
    task.windowsSdkVersion.set("")
    task.runtimeIdentifier.set("win-x64")
    configure(task)
}.get()

internal fun Project.signTask(
    name: String,
    inputPackage: Path,
    signedPackage: Path,
    configure: SignWinAppPackageTask.() -> Unit,
) = tasks.register(name, SignWinAppPackageTask::class.java) { task ->
    task.inputPackageFile.set(layout.file(provider { inputPackage.toFile() }))
    task.outputFile.set(layout.file(provider { signedPackage.toFile() }))
    task.signingHashAlgorithm.set("SHA256")
    task.signingTimestampUrl.set("")
    task.signingCertificatePassword.set("")
    task.windowsSdkVersion.set("")
    task.runtimeIdentifier.set("win-x64")
    configure(task)
}.get()

internal fun Project.installTask(
    name: String,
    packageFile: Path,
    configure: InstallWinAppPackageTask.() -> Unit,
) = tasks.register(name, InstallWinAppPackageTask::class.java) { task ->
    task.packageFile.set(layout.file(provider { packageFile.toFile() }))
    task.forceApplicationShutdown.set(true)
    configure(task)
}.get()

internal fun Project.runtimeAssetsTask(
    name: String,
    configure: StageWindowsPackageRuntimeAssetsTask.() -> Unit,
) = tasks.register(name, StageWindowsPackageRuntimeAssetsTask::class.java) { task ->
    task.runtimeIdentifier.set("win-x64")
    task.runtimeAssets.set(emptyList())
    task.nugetPackages.set(emptyList())
    configure(task)
}.get()

internal fun Project.applyKmpToolkit() {
    pluginManager.apply("org.jetbrains.kotlin.multiplatform")
    pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
}

internal fun assertGradleFailure(vararg diagnostics: String, action: () -> Unit) {
    val failure = runCatching(action).exceptionOrNull()
    assertTrue("Expected GradleException, got $failure", failure is org.gradle.api.GradleException)
    assertContainsAll(failure!!.message.orEmpty(), *diagnostics)
}

internal fun writeNuspec(root: Path, id: String) {
    Files.writeString(root.resolve("$id.nuspec"), """
        <package>
          <metadata>
            <id>$id</id>
            <version>1.0.0</version>
          </metadata>
        </package>
    """.trimIndent())
}

internal fun StageWinAppPackageTask.configureManifest(manifest: Path) {
    projectPriInitialPath.set("")
    minWindowsVersion.set("10.0.19041.0")
    maxVersionTested.set("10.0.26100.0")
    appxManifestFiles.from(manifest)
}

internal fun Project.writePackageManifest(name: String = "Package.appxmanifest", xml: String = appxManifestXml()): Path =
    Files.writeString(projectDir.toPath().resolve(name), xml)

internal fun jvmHostManifest(assembly: String, className: String = "sample.$assembly"): String =
    """{"assemblyName":"$assembly","hostExportsClass":"io.github.composefluent.winrt.projections.support.WinRTAuthoringHostExports_${assembly}_jar","targetArtifact":"$assembly.jar","activatableClasses":["$className"],"activatableClassTargets":{"$className":"$assembly.jar"}}"""

internal fun Project.writeBuildFile(path: String, text: String): Path {
    val file = buildPath(path)
    Files.createDirectories(file.parent)
    return Files.writeString(file, text)
}

internal fun toolkitProject(vararg pluginIds: String): Project = ProjectBuilder.builder().build().also { project ->
    pluginIds.forEach { project.pluginManager.apply(it) }
    project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
}

internal fun StageWindowsPackageRuntimeAssetsTask.configureContosoPri() {
    projectPriIndexName.set("Contoso.App")
    projectPriInitialPath.set("Appx")
    projectPriDefaultLanguage.set("en-US")
    projectPriDefaultQualifiers.set(listOf("scale-100"))
}

internal fun winuiJvmWithRuntime(runtimeJar: String) = """
    kotlin {
        jvm("winuiJvm")
        sourceSets {
            commonMain {
                dependencies {
                    implementation files("$runtimeJar", "${runtimeContractsJarPath()}")
                }
            }
        }
    }
""".trimIndent().prependIndent("            ").trimStart()

internal fun writeSampleWinmd(path: Path, interfaceName: String) {
    WinRTPortableExecutableMetadataWriter.writeProjectionFixtureWinmd(
        assemblyName = "Sample",
        interfaces = listOf(WinRTPortableExecutableInterfaceDescriptor(
            interfaceName = interfaceName, iid = "00000000-0000-0000-0000-000000000001",
        )),
        runtimeClasses = emptyList(),
        outputFile = path,
    )
}

internal fun Project.stagedPackage(path: String): Path = Files.createDirectories(buildPath(path)).also { root ->
    writeManifestPayloadReferences(root)
    Files.writeString(root.resolve("AppxManifest.xml"), appxManifestXml())
}
