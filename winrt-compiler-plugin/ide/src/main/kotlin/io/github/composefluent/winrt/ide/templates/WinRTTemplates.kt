package io.github.composefluent.winrt.ide.templates

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipInputStream

enum class WinRTTemplateKind(
    val title: String,
    val application: Boolean = false,
    val xaml: Boolean = false,
    val uwp: Boolean = false,
    val defaultJvm: Boolean = true,
    val description: String = "",
    val badge: String = "",
    val iconPath: String = "icons/preview/inspector",
) {
    WinUIApplication(
        title = "WinUI XAML Application",
        application = true,
        xaml = true,
        description = "Desktop WinUI 3 app with XAML pages, live preview, and MSIX packaging.",
        badge = "WinUI 3",
        iconPath = "icons/toolWindowWinRT",
    ),
    NativeWinUIApplication(
        title = "Native WinUI Application",
        application = true,
        xaml = true,
        defaultJvm = false,
        description = "Pure Kotlin/Native (mingwX64) WinUI 3 desktop app without JVM runtime.",
        badge = "Native",
        iconPath = "icons/toolWindowWinRT",
    ),
    UWPApplication(
        title = "UWP XAML Application",
        application = true,
        xaml = true,
        uwp = true,
        description = "AppContainer UWP app with Windows.UI.Xaml, WinUI 2, and MSIX packaging.",
        badge = "UWP",
        iconPath = "icons/toolWindowWinRT",
    ),
    ConsoleApplication(
        title = "WinRT Console Application",
        application = true,
        description = "CLI executable calling Windows Runtime APIs on JVM and Native.",
        badge = "Console",
        iconPath = "actions/execute",
    ),
    AuthoredComponent(
        title = "Authored WinRT Component",
        description = "Export Kotlin classes as WinRT runtime classes with generated WinMD.",
        badge = "Authoring",
        iconPath = "nodes/ppLib",
    ),
    WinRTLibrary(
        title = "WinRT Library",
        description = "Reusable multiplatform Kotlin library consuming Windows Runtime APIs.",
        badge = "Library",
        iconPath = "nodes/ppLib",
    ),
    WinUIControlLibrary(
        title = "WinUI Control Library",
        xaml = true,
        description = "Reusable WinUI 3 XAML controls, themes, and custom styles.",
        badge = "XAML Controls",
        iconPath = "icons/preview/toolbox",
    ),
    UWPControlLibrary(
        title = "UWP Control Library",
        xaml = true,
        uwp = true,
        description = "Reusable UWP Windows.UI.Xaml controls, styles, and WinUI 2 components.",
        badge = "UWP Controls",
        iconPath = "icons/preview/toolbox",
    ),
    ResourceLibrary(
        title = "AppX Resource Library",
        description = "Shared localized strings, images, and packaged AppX assets.",
        badge = "Resources",
        iconPath = "nodes/folder",
    ),
    ProjectionLibrary(
        title = "Shared SDK Projection Library",
        description = "Centralized Windows SDK and WinUI projection module for multi-module builds.",
        badge = "Projections",
        iconPath = "icons/preview/inspector",
    ),
}

data class WinRTTemplateOptions(
    val name: String,
    val packageName: String,
    val kind: WinRTTemplateKind,
    val sdkVersion: String = "10.0.26100.0",
    val appSdkVersion: String = "2.5.1",
    val packaged: Boolean = true,
    val dependencies: List<String> = emptyList(),
    val displayName: String = name,
    val projectionModule: String = ":winrt-projections",
    val includeWinUI: Boolean = kind.xaml && !kind.uwp,
    val jvm: Boolean = kind.defaultJvm,
    val mingwX64: Boolean = true,
    val kar: Boolean = false,
    val includeUwp: Boolean = kind.uwp,
) {
    // Preserve the original JVM constructor used by installed wizard integrations.
    constructor(name: String, packageName: String, kind: WinRTTemplateKind, sdkVersion: String,
        appSdkVersion: String, packaged: Boolean, dependencies: List<String>, displayName: String,
        projectionModule: String, includeWinUI: Boolean, jvm: Boolean, mingwX64: Boolean) :
        this(name, packageName, kind, sdkVersion, appSdkVersion, packaged, dependencies, displayName,
            projectionModule, includeWinUI, jvm, mingwX64, kar = false, includeUwp = kind.uwp)

    val mainSourceSet: String get() = if (mingwX64) "winuiMain" else "main"

    fun validate() {
        require(!kar || (mingwX64 && !kind.application)) { "KAR requires a multiplatform library." }
        require(jvm || mingwX64) { "Select at least one target: JVM or mingwX64." }
        require(name.matches(Regex("[A-Za-z](?:[A-Za-z0-9_.-]*[A-Za-z0-9_-])?")) && name.substringBefore('.').uppercase() !in reservedNames) {
            "Use a project/module name starting with a letter and containing letters, digits, dots, hyphens or underscores."
        }
        require(packageName.matches(Regex("[A-Za-z_][A-Za-z_0-9]*(\\.[A-Za-z_][A-Za-z_0-9]*)+")) &&
            packageName.split('.').none { it in kotlinKeywords }) { "Enter a qualified Kotlin package name without keywords." }
        require(sdkVersion.matches(Regex("\\d+\\.\\d+\\.\\d+\\.\\d+"))) { "Enter a four-part Windows SDK version." }
        require(appSdkVersion.matches(Regex("[0-9]+(?:\\.[0-9A-Za-z-]+)+"))) { "Enter a Windows App SDK package version." }
        require(dependencies.all { it.matches(Regex(":[A-Za-z][A-Za-z0-9_.-]*(?::[A-Za-z][A-Za-z0-9_.-]*)*")) }) {
            "Module dependencies must be Gradle project paths such as :controls."
        }
        require(projectionModule.isEmpty() || projectionModule.matches(Regex(":[A-Za-z][A-Za-z0-9_.-]*(?::[A-Za-z][A-Za-z0-9_.-]*)*"))) {
            "Select the Gradle module that owns SDK projections."
        }
        require(!kind.xaml || projectionModule.isNotEmpty()) { "WinUI templates require a shared SDK projection module." }
    }

    companion object {
        private val reservedNames = setOf("CON", "PRN", "AUX", "NUL") + (1..9).flatMap { listOf("COM$it", "LPT$it") }
        private val kotlinKeywords = setOf("as", "break", "class", "continue", "do", "else", "false", "for", "fun",
            "if", "in", "interface", "is", "null", "object", "package", "return", "super", "this", "throw", "true",
            "try", "typealias", "typeof", "val", "var", "when", "while")
    }
}

/** Templates consume the Gradle/runtime/compiler owners; no generated projection is maintained here. */
object WinRTTemplates {
    fun toolchainProject(): Map<String, ByteArray> = listOf(
        "project.yaml", "kotlin.bat", "jvm-app/module.yaml", "jvm-app/src/main.kt",
        "windows-app/module.yaml", "windows-app/src/main.kt", "shared/module.yaml",
        "shared/src/WindowsSmoke.kt", "shared/test/WindowsSmokeTest.kt", "winrt/module.yaml",
        "winrt/plugin.yaml", "winrt/src/Projection.kt",
    ).associateWith { file ->
        requireNotNull(javaClass.getResourceAsStream("/templates/toolchain/$file")) { "Missing starter file $file" }
            .use { it.readBytes() }
    } + ("README.md" to """
        # Experimental Kotlin Toolchain 0.15.0 (Kotlin 2.5.0)
        Use JDK 25 and the local 0.1.0-b16 KAR publications from the Kotlin WinRT checkout.
        Follow docs/KOTLIN_TOOLCHAIN.md to publish and set maven.repo.local, then copy the
        10.0.26100.0 union Windows.winmd to .kotlin/sdk/Windows.winmd in this directory.
        Run .\kotlin.bat build -m jvm-app -p jvm or .\kotlin.bat build -m windows-app -p mingwX64.
    """.trimIndent().toByteArray())

    // Full WinUI JVM implementation compilation exceeds a 4 GiB in-process
    // compiler heap. Native-only and smaller WinRT projects retain that budget.
    private fun projectGradleProperties(options: WinRTTemplateOptions) = buildString {
        appendLine("org.gradle.jvmargs=-Xmx${if (options.jvm && options.includeWinUI) 8 else 4}g")
        appendLine("org.gradle.caching=true")
        appendLine("org.gradle.configuration-cache=true")
        if (options.mingwX64) appendLine("kotlin.mpp.applyDefaultHierarchyTemplate=false")
        append("kotlin.compiler.execution.strategy=in-process")
    }

    private fun projectBuildScript(bundledRepository: String? = null) = buildString {
        appendLine("allprojects {")
        appendLine("    repositories {")
        bundledRepository?.let { appendLine(it.prependIndent("        ")) }
        appendLine("        mavenCentral()")
        appendLine("    }")
        appendLine("}")
    }

    /** Normal projects resolve the packaged Maven toolchain without a source checkout. */
    @JvmOverloads
    fun project(options: WinRTTemplateOptions, checkout: Path? = null, winAppExecutable: Path? = null): Map<String, ByteArray> {
        options.validate()
        if (checkout != null) return projectFromCheckout(options, checkout, winAppExecutable)
        val module = primaryModule(options.kind)
        val repository = "${WinRTBundledToolchain.DIRECTORY}/repository"
        val groups = listOf("io.github.compose-fluent", "io.github.compose-fluent.windows-toolkit", "io.github.composefluent.winrt")
            .joinToString("; ") { "includeGroup(${kotlinString(it)})" }
        return buildMap {
            putAll(WinRTBundledToolchain.files())
            text("settings.gradle.kts", """
                pluginManagement {
                    repositories {
                        maven(url = uri("$repository")) { content { $groups } }
                        mavenCentral()
                        gradlePluginPortal()
                    }
                    plugins {
                        kotlin("jvm") version "${WinRTBundledToolchain.KOTLIN_VERSION}"
                        kotlin("multiplatform") version "${WinRTBundledToolchain.KOTLIN_VERSION}"
                        id("io.github.compose-fluent.windows-toolkit") version "${WinRTBundledToolchain.VERSION}"
                    }
                }
                rootProject.name = ${kotlinString(options.name)}
                include(":$module")
                ${if (module != "winrt-projections" && options.kind != WinRTTemplateKind.AuthoredComponent) "include(\":winrt-projections\")" else ""}
            """.trimIndent())
            text("build.gradle.kts", projectBuildScript("""
                exclusiveContent {
                    forRepository { maven(url = rootProject.uri("$repository")) }
                    filter { $groups }
                }
            """.trimIndent()))
            text("gradle.properties", projectGradleProperties(options))
            text(".gitignore", ".gradle/\n.kotlin/\n.idea/\n**/build/\n*.iml")
            module(options.copy(name = module, projectionModule = ":winrt-projections"), winAppExecutable).forEach { (path, bytes) -> put("$module/$path", bytes) }
            if (module != "winrt-projections" && options.kind != WinRTTemplateKind.AuthoredComponent) module(options.copy(name = "winrt-projections", kind = WinRTTemplateKind.ProjectionLibrary,
                dependencies = emptyList(), projectionModule = "", includeWinUI = options.kind.xaml && !options.kind.uwp, includeUwp = options.kind.uwp)).forEach { (path, bytes) -> put("winrt-projections/$path", bytes) }
        }
    }

    fun validateToolchain(checkout: Path) {
        listOf("windows-toolkit-gradle-plugin/settings.gradle.kts", "gradlew.bat", "gradlew",
            "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties").forEach {
            require(Files.isRegularFile(checkout.resolve(it))) { "Select a Kotlin WinRT checkout containing $it." }
        }
    }

    private fun projectFromCheckout(options: WinRTTemplateOptions, checkout: Path, winAppExecutable: Path?): Map<String, ByteArray> {
        validateToolchain(checkout)
        val toolkit = kotlinString(checkout.toAbsolutePath().normalize().resolve("windows-toolkit-gradle-plugin").toString().replace('\\', '/'))
        val module = primaryModule(options.kind)
        return buildMap {
            text("settings.gradle.kts", """
                pluginManagement {
                    includeBuild($toolkit)
                    repositories { mavenCentral(); gradlePluginPortal() }
                    plugins {
                        kotlin("jvm") version "${WinRTBundledToolchain.KOTLIN_VERSION}"
                        kotlin("multiplatform") version "${WinRTBundledToolchain.KOTLIN_VERSION}"
                    }
                }
                rootProject.name = ${kotlinString(options.name)}
                include(":$module")
                ${if (module != "winrt-projections" && options.kind != WinRTTemplateKind.AuthoredComponent) "include(\":winrt-projections\")" else ""}
                includeBuild($toolkit) {
                    name = "winrt-toolchain"
                    dependencySubstitution {
                        substitute(module("io.github.compose-fluent:winrt-runtime")).using(project(":winrt-runtime"))
                        substitute(module("io.github.compose-fluent:winrt-runtime-contracts")).using(project(":winrt-runtime:contracts"))
                        substitute(module("io.github.compose-fluent:winrt-authoring")).using(project(":winrt-authoring"))
                    }
                }
            """.trimIndent())
            text("build.gradle.kts", projectBuildScript())
            text("gradle.properties", projectGradleProperties(options))
            text(".gitignore", ".gradle/\n.kotlin/\n.idea/\n**/build/\n*.iml")
            listOf("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties")
                .forEach { put(it, Files.readAllBytes(checkout.resolve(it))) }
            module(options.copy(name = module, projectionModule = ":winrt-projections"), winAppExecutable).forEach { (path, bytes) -> put("$module/$path", bytes) }
            if (module != "winrt-projections" && options.kind != WinRTTemplateKind.AuthoredComponent) module(options.copy(name = "winrt-projections", kind = WinRTTemplateKind.ProjectionLibrary,
                dependencies = emptyList(), projectionModule = "", includeWinUI = options.kind.xaml && !options.kind.uwp, includeUwp = options.kind.uwp)).forEach { (path, bytes) -> put("winrt-projections/$path", bytes) }
        }
    }

    @JvmOverloads
    fun module(options: WinRTTemplateOptions, winAppExecutable: Path? = null): Map<String, ByteArray> {
        options.validate()
        val root = "src/${options.mainSourceSet}/kotlin/${options.packageName.replace('.', '/')}"
        val resources = "src/${options.mainSourceSet}/appxResources"
        return buildMap {
            text("build.gradle.kts", buildScript(options))
            when (options.kind) {
                WinRTTemplateKind.ConsoleApplication -> text("$root/Main.kt", """
                    package ${options.packageName}

                    import io.github.composefluent.winrt.runtime.HString
                    import io.github.composefluent.winrt.runtime.RuntimeScope

                    fun main() {
                        RuntimeScope.initializeSingleThreaded().use {
                            HString.create("Hello from Kotlin WinRT").use { message -> println(message.toKString()) }
                        }
                    }
                """.trimIndent())
                WinRTTemplateKind.WinUIApplication, WinRTTemplateKind.NativeWinUIApplication -> {
                    // .cswinrt/src/Samples/WinUIDesktopSample/App.xaml.cs owns this startup/window shape.
                    text("$root/Main.kt", """
                        package ${options.packageName}

                        import microsoft.ui.xaml.Application

                        private var application: App? = null

                        fun main() {
                            Application.start { application = App() }
                            application = null
                        }
                    """.trimIndent())
                    text("$root/App.kt", """
                        package ${options.packageName}

                        import microsoft.ui.xaml.Application
                        import microsoft.ui.xaml.LaunchActivatedEventArgs

                        class App : Application() {
                            private var window: MainWindow? = null

                            override fun onLaunched(args: LaunchActivatedEventArgs?) {
                                window = MainWindow().also { it.activate() }
                            }
                        }
                    """.trimIndent())
                    // .cswinrt/src/Samples/AuthoringDemo/WinUI3CppApp/App.xaml installs
                    // the framework's default control styles through application resources.
                    text("$root/App.xaml", """
                        <Application x:Class="${options.packageName}.App"
                                     xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"
                                     xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml">
                            <Application.Resources>
                                <ResourceDictionary>
                                    <ResourceDictionary.MergedDictionaries>
                                        <XamlControlsResources xmlns="using:Microsoft.UI.Xaml.Controls" />
                                    </ResourceDictionary.MergedDictionaries>
                                </ResourceDictionary>
                            </Application.Resources>
                        </Application>
                    """.trimIndent())
                    text("$root/MainWindow.kt", """
                        package ${options.packageName}

                        import microsoft.ui.xaml.Window

                        class MainWindow : Window()
                    """.trimIndent())
                    text("$root/MainWindow.xaml", """
                        <Window x:Class="${options.packageName}.MainWindow"
                                xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"
                                xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml"
                                Title="${xml(options.displayName)}">
                            <Window.SystemBackdrop>
                                <MicaBackdrop />
                            </Window.SystemBackdrop>
                            <StackPanel HorizontalAlignment="Center" VerticalAlignment="Center" Spacing="12">
                                <TextBlock x:Name="Greeting" Text="Hello from Kotlin WinRT" FontSize="28" />
                            </StackPanel>
                        </Window>
                    """.trimIndent())
                }
                WinRTTemplateKind.UWPApplication -> {
                    text("$root/Main.kt", """
                        package ${options.packageName}

                        import windows.ui.xaml.Application

                        private var application: UWPApplication? = null

                        fun main() {
                            Application.start { application = UWPApplication() }
                            application = null
                        }
                    """.trimIndent())
                    text("$root/UWPApplication.kt", """
                        package ${options.packageName}

                        import windows.applicationmodel.activation.LaunchActivatedEventArgs
                        import windows.ui.xaml.Application
                        import windows.ui.xaml.Window

                        class UWPApplication : Application() {
                            override fun onLaunched(args: LaunchActivatedEventArgs?) {
                                val window = checkNotNull(Window.current)
                                window.content = MainPage()
                                window.activate()
                            }
                        }
                    """.trimIndent())
                    text("$root/UWPApplication.xaml", """
                        <Application x:Class="${options.packageName}.UWPApplication"
                                     xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"
                                     xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml"
                                     xmlns:muxc="using:Microsoft.UI.Xaml.Controls">
                            <Application.Resources>
                                <ResourceDictionary>
                                    <ResourceDictionary.MergedDictionaries>
                                        <muxc:XamlControlsResources />
                                    </ResourceDictionary.MergedDictionaries>
                                </ResourceDictionary>
                            </Application.Resources>
                        </Application>
                    """.trimIndent())
                    text("$root/MainPage.kt", """
                        package ${options.packageName}

                        import windows.ui.xaml.RoutedEventArgs
                        import windows.ui.xaml.controls.Page

                        class MainPage : Page() {
                            private var clicks = 0

                            private fun onIncrement(sender: Any?, args: RoutedEventArgs) {
                                clicks++
                                statusText.text = "Clicked ${'$'}clicks times"
                            }
                        }
                    """.trimIndent())
                    text("$root/MainPage.xaml", """
                        <Page x:Class="${options.packageName}.MainPage"
                              xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"
                              xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml">
                            <StackPanel HorizontalAlignment="Center" VerticalAlignment="Center" Spacing="12">
                                <TextBlock Text="${xml(options.displayName)}" FontSize="28" />
                                <Button x:Name="incrementButton" Content="Increment" Click="onIncrement" />
                                <TextBlock x:Name="statusText" Text="Ready" />
                            </StackPanel>
                        </Page>
                    """.trimIndent())
                }
                WinRTTemplateKind.AuthoredComponent -> text("$root/Greeter.kt", """
                    package ${options.packageName}

                    import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                    @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                    class Greeter {
                        override fun toString(): String = "Hello from Kotlin WinRT"
                    }
                """.trimIndent())
                WinRTTemplateKind.WinRTLibrary -> text("$root/Library.kt", """
                    package ${options.packageName}

                    object Library {
                        fun greeting(): String = "Hello from Kotlin WinRT"
                    }
                """.trimIndent())
                WinRTTemplateKind.WinUIControlLibrary -> {
                    text("$root/GreetingControl.kt", """
                        package ${options.packageName}

                        import microsoft.ui.xaml.controls.UserControl

                        class GreetingControl : UserControl()
                    """.trimIndent())
                    text("$root/GreetingControl.xaml", """
                        <UserControl x:Class="${options.packageName}.GreetingControl"
                                     xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"
                                     xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml">
                            <TextBlock x:Name="Greeting" Text="Hello from Kotlin WinRT" />
                        </UserControl>
                    """.trimIndent())
                }
                WinRTTemplateKind.UWPControlLibrary -> {
                    text("$root/GreetingControl.kt", """
                        package ${options.packageName}

                        import windows.ui.xaml.controls.UserControl

                        class GreetingControl : UserControl()
                    """.trimIndent())
                    text("$root/GreetingControl.xaml", """
                        <UserControl x:Class="${options.packageName}.GreetingControl"
                                     xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"
                                     xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml">
                            <TextBlock x:Name="Greeting" Text="Hello from Kotlin WinRT UWP" />
                        </UserControl>
                    """.trimIndent())
                }
                WinRTTemplateKind.ResourceLibrary -> text("$resources/Strings/en-US/Resources.resw", """
                    <?xml version="1.0" encoding="utf-8"?>
                    <root>
                        <resheader name="resmimetype"><value>text/microsoft-resx</value></resheader>
                        <resheader name="version"><value>2.0</value></resheader>
                        <resheader name="reader"><value>System.Resources.ResXResourceReader, System.Windows.Forms</value></resheader>
                        <resheader name="writer"><value>System.Resources.ResXResourceWriter, System.Windows.Forms</value></resheader>
                        <data name="Greeting" xml:space="preserve"><value>Hello from Kotlin WinRT</value></data>
                    </root>
                """.trimIndent())
                WinRTTemplateKind.ProjectionLibrary -> Unit
            }
            if (options.kind.application) {
                if (options.kind.uwp) {
                    text("$resources/AppxManifest.xml", uwpManifest(options))
                } else {
                    val generated = WinAppWizardManifest.files(options, winAppExecutable)
                    generated.forEach { (path, bytes) -> put("$resources/$path", bytes) }
                }
                val assets = applicationAssets()
                assets.forEach { (path, bytes) -> put("$resources/$path", bytes) }
                put("$resources/Assets/Application.ico", launcherIcon(assets))
            }
        }
    }

    private fun uwpManifest(options: WinRTTemplateOptions): String = """
        <?xml version="1.0" encoding="utf-8"?>
        <Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10"
            xmlns:uap="http://schemas.microsoft.com/appx/manifest/uap/windows10"
            IgnorableNamespaces="uap">
            <Identity Name="${xml(options.packageName)}" Publisher="CN=Developer"
                Version="1.0.0.0" ProcessorArchitecture="x64" />
            <Properties>
                <DisplayName>${xml(options.displayName)}</DisplayName>
                <PublisherDisplayName>Developer</PublisherDisplayName>
                <Logo>Assets\StoreLogo.png</Logo>
            </Properties>
            <Dependencies>
                <TargetDeviceFamily Name="Windows.Universal" MinVersion="10.0.19041.0" MaxVersionTested="${xml(options.sdkVersion)}" />
            </Dependencies>
            <Resources><Resource Language="en-us" /></Resources>
            <Applications>
                <Application Id="App" Executable="${xml(options.name)}.exe"
                    EntryPoint="${xml(options.packageName)}.UWPApplication">
                    <uap:VisualElements DisplayName="${xml(options.displayName)}" Description="${xml(options.displayName)}"
                        BackgroundColor="transparent" Square150x150Logo="Assets\MedTile.png"
                        Square44x44Logo="Assets\AppList.png">
                        <uap:DefaultTile Wide310x150Logo="Assets\WideTile.png" />
                    </uap:VisualElements>
                </Application>
            </Applications>
            <Capabilities><Capability Name="codeGeneration" /></Capabilities>
        </Package>
    """.trimIndent()

    private fun buildScript(options: WinRTTemplateOptions): String = buildString {
        val dependencies = (options.dependencies + listOfNotNull(options.projectionModule.takeIf {
            it.isNotEmpty() && options.kind != WinRTTemplateKind.ProjectionLibrary && options.kind != WinRTTemplateKind.AuthoredComponent
        })).distinct()
        val isWinUI3App = options.kind == WinRTTemplateKind.WinUIApplication || options.kind == WinRTTemplateKind.NativeWinUIApplication
        if (options.kar) {
            appendLine("import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi")
            appendLine("import org.jetbrains.kotlin.gradle.plugin.KotlinPublicationFormat")
        }
        if (options.kind.application && options.kind.uwp) {
            appendLine("import io.github.composefluent.windows.toolkit.gradle.WindowsApplicationModel")
            appendLine("import io.github.composefluent.windows.toolkit.gradle.WindowsAppSdkDeployment")
        } else if (!options.kind.uwp) {
            appendLine("import io.github.composefluent.windows.toolkit.gradle.WindowsPackageType")
            if (isWinUI3App && !options.packaged) {
                appendLine("import io.github.composefluent.windows.toolkit.gradle.WindowsAppSdkDeployment")
            }
        }
        appendLine()
        appendLine("plugins {")
        appendLine("    kotlin(\"${if (options.mingwX64) "multiplatform" else "jvm"}\")")
        if (options.kar) appendLine("    `maven-publish`")
        appendLine("    id(\"io.github.compose-fluent.windows-toolkit\")")
        appendLine("}")
        appendLine()
        appendLine("kotlin {")
        if (options.kar) {
            appendLine("    @OptIn(ExperimentalKotlinGradlePluginApi::class)")
            appendLine("    publishing { publicationFormat = KotlinPublicationFormat.KOTLIN_ARCHIVE }")
        }
        if (options.jvm) appendLine("    jvmToolchain(25)")
        if (options.mingwX64) {
            if (options.jvm) {
                if (options.kind == WinRTTemplateKind.ProjectionLibrary) {
                    appendLine("    jvm { compilerOptions { freeCompilerArgs.add(\"-Xno-optimize\") } }")
                } else appendLine("    jvm()")
            }
            if (options.kind.application) {
                appendLine("    mingwX64 { binaries { executable { entryPoint = ${kotlinString("${options.packageName}.main")} } } }")
            } else if (options.kind == WinRTTemplateKind.AuthoredComponent) {
                appendLine("    mingwX64 { binaries { sharedLib() } }")
            } else appendLine("    mingwX64()")
            if (dependencies.isNotEmpty()) {
                appendLine("    sourceSets {")
                appendLine("        getByName(\"winuiMain\").dependencies {")
                dependencies.forEach { appendLine("            implementation(project(${kotlinString(it)}))") }
                appendLine("        }")
                appendLine("    }")
            }
        } else if (options.kind == WinRTTemplateKind.ProjectionLibrary) {
            appendLine("    compilerOptions { freeCompilerArgs.add(\"-Xno-optimize\") }")
        }
        appendLine("}")
        if (!options.mingwX64 && dependencies.isNotEmpty()) {
            appendLine("dependencies {")
            dependencies.forEach { appendLine("    implementation(project(${kotlinString(it)}))") }
            appendLine("}")
        }
        appendLine()
        appendLine("windows {")
        if (options.kind.application) {
            appendLine("    application {")
            if (options.kind.uwp) {
                appendLine("        applicationModel = WindowsApplicationModel.UWP")
                appendLine("        windowsAppSdkDeployment = WindowsAppSdkDeployment.None")
            }
            appendLine("        mainClass = ${kotlinString("${options.packageName}.MainKt")}")
            appendLine("        minWindowsVersion = \"10.0.19041.0\"")
            if (!options.kind.uwp) {
                appendLine("        packageType = WindowsPackageType.${if (options.packaged) "Packaged" else "None"}")
                if (isWinUI3App && !options.packaged) {
                    appendLine("        windowsAppSdkDeployment = WindowsAppSdkDeployment.SelfContained")
                }
            }
            appendLine("        launcherIcon = layout.projectDirectory.file(\"src/${options.mainSourceSet}/appxResources/Assets/Application.ico\")")
            if (options.kind == WinRTTemplateKind.ConsoleApplication) appendLine("        console = true")
            if (options.jvm) appendLine("        runTask(\"runWindows\")")
            appendLine("    }")
        }
        if (!options.kind.xaml) appendLine("    xaml { exportLibrarySchema = false }")
        appendLine("    packageReferences {")
        val ownsProjections = options.kind == WinRTTemplateKind.ProjectionLibrary || options.kind == WinRTTemplateKind.AuthoredComponent
        appendLine("        windowsSdk(${kotlinString(options.sdkVersion)}, includeExtensions = false, generateProjection = $ownsProjections)")
        if (!ownsProjections && options.projectionModule.isNotEmpty()) {
            // Like CsWinRT's component -> SDK projection ProjectReferences, consumers
            // own their authored declarations, while SDK additions stay with the SDK owner.
            appendLine("        // SDK declarations and interop additions belong to ${options.projectionModule}.")
            listOf("Windows", "Microsoft", "WinRT").forEach {
                appendLine("        excludeAdditionNamespace(${kotlinString(it)})")
            }
        }
        if (options.kind.uwp || (options.kind == WinRTTemplateKind.ProjectionLibrary && options.includeUwp)) {
            appendLine("        nugetPackage(\"Microsoft.UI.Xaml\", \"2.8.7\") { generateProjection = $ownsProjections }")
            appendLine("        type(\"Microsoft.UI.Xaml.Controls.XamlControlsResources\")")
            appendLine("        namespace(\"Windows.UI.Xaml\")")
            appendLine("        namespace(\"Windows.UI.Xaml.Controls\")")
            appendLine("        type(\"Windows.UI.Xaml.Media.SolidColorBrush\")")
        } else if (options.kind.xaml || (options.kind == WinRTTemplateKind.ProjectionLibrary && options.includeWinUI)) {
            appendLine("        nugetPackage(\"Microsoft.WindowsAppSDK\", ${kotlinString(options.appSdkVersion)}) { generateProjection = $ownsProjections }")
            appendLine("        namespace(\"Microsoft.UI.Xaml\")")
            appendLine("        namespace(\"Microsoft.UI.Xaml.Controls\")")
            appendLine("        type(\"Microsoft.UI.Xaml.Media.MicaBackdrop\")")
        }
        if (options.kind == WinRTTemplateKind.AuthoredComponent)
            appendLine("        type(\"Windows.Foundation.IStringable\")")
        if (options.kind != WinRTTemplateKind.AuthoredComponent && (ownsProjections || options.projectionModule.isEmpty())) appendLine("        type(\"Windows.Foundation.Uri\")")
        appendLine("    }")
        appendLine("}")
    }

    private fun applicationAssets(): Map<String, ByteArray> = buildMap {
        val resource = requireNotNull(WinRTTemplates::class.java.getResourceAsStream("/templates/application-assets.zip")) {
            "The IDE plugin's default application assets are missing. Reinstall the plugin."
        }
        ZipInputStream(resource).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(entry.name.matches(Regex("Assets/[^/]+\\.png"))) { "Invalid template asset: ${entry.name}" }
                put(entry.name, zip.readAllBytes())
            }
        }
    }

    /** Wrap original PNG variants in ICO without resizing/re-encoding user-supplied pixels. */
    private fun launcherIcon(assets: Map<String, ByteArray>): ByteArray {
        val variants = listOf(16, 24, 32, 48, 64, 256).map { size -> size to assets.getValue("Assets/AppList.targetsize-$size.png") }
        val directorySize = 6 + 16 * variants.size
        val buffer = ByteBuffer.allocate(directorySize + variants.sumOf { it.second.size }).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putShort(0).putShort(1).putShort(variants.size.toShort())
        var offset = directorySize
        variants.forEach { (size, png) ->
            buffer.put(if (size == 256) 0 else size.toByte()).put(if (size == 256) 0 else size.toByte())
                .put(0).put(0).putShort(1).putShort(32).putInt(png.size).putInt(offset)
            offset += png.size
        }
        variants.forEach { buffer.put(it.second) }
        return buffer.array()
    }

    private fun MutableMap<String, ByteArray>.text(path: String, value: String) { put(path, "$value\n".toByteArray(Charsets.UTF_8)) }
    fun primaryModule(kind: WinRTTemplateKind) = when {
        kind == WinRTTemplateKind.ProjectionLibrary -> "winrt-projections"
        kind.application -> "app"
        else -> "library"
    }
    private fun xml(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
    internal fun kotlinString(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"")
        .replace("$", "\\$").replace("\r", "\\r").replace("\n", "\\n") + "\""
}
