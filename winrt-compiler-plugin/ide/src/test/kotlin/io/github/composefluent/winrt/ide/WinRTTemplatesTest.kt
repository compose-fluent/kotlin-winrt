package io.github.composefluent.winrt.ide

import io.github.composefluent.winrt.ide.templates.WinRTTemplateKind
import io.github.composefluent.winrt.ide.templates.WinRTTemplateOptions
import io.github.composefluent.winrt.ide.templates.WinRTTemplates
import org.junit.Assert.*
import io.github.composefluent.winrt.ide.templates.WinRTBundledToolchain
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory

class WinRTTemplatesTest {
    @Test fun componentAndKarUseThePublishedDsl() {
        val files = WinRTTemplates.module(WinRTTemplateOptions("component", "sample.component",
            WinRTTemplateKind.AuthoredComponent, kar = true))
        val script = files.getValue("build.gradle.kts").decodeToString()
        assertTrue(script.contains("publicationFormat = KotlinPublicationFormat.KOTLIN_ARCHIVE"))
        assertTrue(script.contains("maven-publish"))
        assertTrue(script.contains("sharedLib()"))
        assertTrue(script.contains("Windows.Foundation.IStringable"))
        assertFalse(script.contains(".set("))
        assertTrue(files.getValue("src/winuiMain/kotlin/sample/component/Greeter.kt").decodeToString()
            .contains("@WinRTAuthoredRuntimeClass"))
    }

    @Test fun experimentalToolchainProjectUsesTheVerifiedStarter() {
        val files = WinRTTemplates.toolchainProject()
        assertTrue(files.getValue("project.yaml").decodeToString().contains("  - ./winrt"))
        assertTrue(files.getValue("shared/module.yaml").decodeToString().contains("platforms: [jvm, mingwX64]"))
        assertTrue(files.getValue("kotlin.bat").decodeToString().contains("0.15.0"))
        assertTrue(files.containsKey("winrt/src/Projection.kt"))
        assertFalse(files.containsKey("build.gradle.kts"))
    }

    @Test fun dependencyPropertyTemplates() {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(
            javaClass.getResourceAsStream("/liveTemplates/KotlinWinRT.xml"))
        val entries = document.getElementsByTagName("template")
        assertEquals(2, entries.length)
        listOf("winrtdp", "winrtap").forEachIndexed { index, name ->
            val entry = entries.item(index) as org.w3c.dom.Element
            assertEquals(name, entry.getAttribute("name"))
            assertTrue(entry.getAttribute("value").contains("DependencyProperty.register"))
            assertTrue(entry.getElementsByTagName("option").item(0).attributes.getNamedItem("name").nodeValue.startsWith("KOTLIN"))
        }
    }

    @Test fun normalProjectUsesMavenCentralAndOnlyBundlesTheWrapper() {
        val files = WinRTTemplates.project(WinRTTemplateOptions("hello", "sample.hello", WinRTTemplateKind.WinUIApplication))
        val settings = files.getValue("settings.gradle.kts").toString(Charsets.UTF_8)
        listOf("jvm", "multiplatform").forEach { plugin ->
            assertTrue(settings.contains("kotlin(\"$plugin\") version \"${WinRTBundledToolchain.KOTLIN_VERSION}\""))
        }
        assertFalse(settings.contains("includeBuild"))
        assertFalse(settings.contains("google {"))
        val repositories = files.getValue("build.gradle.kts").toString(Charsets.UTF_8)
        assertFalse(repositories.contains("exclusiveContent"))
        assertTrue("gradlePluginPortal()" in settings)
        for (script in listOf(settings, repositories)) {
            assertTrue("mavenCentral()" in script)
            assertFalse("mavenLocal()" in script)
            assertFalse(".kotlin-winrt" in script)
        }
        assertFalse(repositories.contains("google {"))
        assertFalse(repositories.contains("androidx.collection"))
        assertFalse(repositories.contains("androidx.annotation"))
        assertTrue(settings.contains("id(\"io.github.compose-fluent.windows-toolkit\") version \"${WinRTBundledToolchain.VERSION}\""))
        assertEquals(setOf("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar",
            "gradle/wrapper/gradle-wrapper.properties"), WinRTBundledToolchain.files().keys)
        assertFalse(files.keys.any { ".kotlin-winrt/toolchain" in it })
        assertTrue(files.keys.none { it.endsWith(".java") })
        assertTrue(files.keys.none { "/winrt-projections-" in it })
    }

    @Test fun explicitVersionAndLocalRepositoryAreOptIn() {
        val options = WinRTTemplateOptions("hello", "sample.hello", WinRTTemplateKind.ConsoleApplication,
            toolkitVersion = "0.3.1-rc.2", useMavenLocal = true)
        val files = WinRTTemplates.project(options)
        for (path in listOf("settings.gradle.kts", "build.gradle.kts")) {
            val script = files.getValue(path).decodeToString()
            assertTrue(script.indexOf("mavenLocal()") in 0 until script.indexOf("mavenCentral()"))
        }
        assertTrue("version \"0.3.1-rc.2\"" in files.getValue("settings.gradle.kts").decodeToString())
        assertThrows(IllegalArgumentException::class.java) { options.copy(toolkitVersion = "1.0.+").validate() }
    }

    @Test fun applicationTemplatesPreserveQualifiedIconsAndManifestReferences() {
        listOf(WinRTTemplateKind.ConsoleApplication, WinRTTemplateKind.WinUIApplication).forEach { kind ->
            val files = WinRTTemplates.module(WinRTTemplateOptions("hello", "sample.hello", kind))
            val assets = files.filterKeys { it.endsWith(".png") }
            assertEquals(122, assets.size)
            assertTrue(assets.keys.none { "__MACOSX" in it })
            val manifest = files.getValue("src/winuiMain/appxResources/AppxManifest.xml").toString(Charsets.UTF_8)
            listOf("StoreLogo", "MedTile", "AppList", "SmallTile", "WideTile", "LargeTile", "SplashScreen").forEach { name ->
                assertTrue(manifest.contains("Assets\\$name.png"))
                assertNotNull(ImageIO.read(ByteArrayInputStream(files.getValue("src/winuiMain/appxResources/Assets/$name.scale-100.png"))))
            }
            val icon = ByteBuffer.wrap(files.getValue("src/winuiMain/appxResources/Assets/Application.ico")).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(0, icon.short.toInt())
            assertEquals(1, icon.short.toInt())
            assertEquals(6, icon.short.toInt())
            repeat(6) { entry ->
                val size = icon.get(6 + entry * 16).toInt().and(255).let { if (it == 0) 256 else it }
                val length = icon.getInt(6 + entry * 16 + 8)
                val offset = icon.getInt(6 + entry * 16 + 12)
                assertArrayEquals(files.getValue("src/winuiMain/appxResources/Assets/AppList.targetsize-$size.png"),
                    icon.array().copyOfRange(offset, offset + length))
            }
        }
        val library = WinRTTemplates.module(WinRTTemplateOptions("controls", "sample.controls", WinRTTemplateKind.WinUIControlLibrary))
        assertFalse(library.keys.any { it.endsWith(".png") || it.endsWith("AppxManifest.xml") })
    }

    @Test fun localWinAppGeneratesTheSelectedKotlinLauncherAndManifest() {
        val executable = System.getenv("WINRT_TEST_WINAPP")
        org.junit.Assume.assumeTrue(!executable.isNullOrBlank())
        val options = WinRTTemplateOptions("hello", "sample.hello", WinRTTemplateKind.WinUIApplication,
            displayName = "Gallery & Tools")
        val files = WinRTTemplates.module(options, java.nio.file.Path.of(executable))
        val manifest = files.getValue("src/winuiMain/appxResources/AppxManifest.xml")
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(manifest.inputStream())
        assertEquals("Gallery & Tools", doc.getElementsByTagNameNS("*", "DisplayName").item(0).textContent)
        assertEquals("hello.exe", (doc.getElementsByTagNameNS("*", "Application").item(0) as org.w3c.dom.Element).getAttribute("Executable"))
    }

    @Test fun invalidNamesAndModulePathsCannotEscapeTheTemplate() {
        listOf("../app", "a/b", "NUL", "hello\"", "hello\n").forEach { name ->
            assertThrows(IllegalArgumentException::class.java) { WinRTTemplates.module(WinRTTemplateOptions(name, "sample.app", WinRTTemplateKind.WinRTLibrary)) }
        }
        assertThrows(IllegalArgumentException::class.java) { WinRTTemplates.module(WinRTTemplateOptions("app", "sample.when", WinRTTemplateKind.WinRTLibrary)) }
        assertThrows(IllegalArgumentException::class.java) {
            WinRTTemplates.module(WinRTTemplateOptions("app", "sample.app", WinRTTemplateKind.WinRTLibrary, dependencies = listOf("../../other")))
        }
    }

    @Test fun targetsDefaultToBothAndAtLeastOneIsRequired() {
        val options = WinRTTemplateOptions("app", "sample.app", WinRTTemplateKind.WinUIApplication)
        assertTrue(options.jvm)
        assertTrue(options.mingwX64)
        assertThrows(IllegalArgumentException::class.java) { options.copy(jvm = false, mingwX64 = false).validate() }
    }

    @Test fun selectedTargetsControlApplicationsLibrariesAndSharedSdkProjects() {
        listOf(true to true, true to false, false to true).forEach { (jvm, mingw) ->
            WinRTTemplateKind.entries.forEach { kind ->
                val options = WinRTTemplateOptions("hello", "sample.hello", kind, dependencies = listOf(":controls"),
                    jvm = jvm, mingwX64 = mingw)
                val files = WinRTTemplates.module(options)
                val script = files.getValue("build.gradle.kts").toString(Charsets.UTF_8)
                assertFalse("Use Kotlin DSL property assignment in the $kind template", script.contains(".set("))
                assertEquals(mingw, script.contains("mingwX64"))
                assertEquals(jvm, script.contains("jvmToolchain"))
                assertEquals(jvm && kind.application, script.contains("runTask(\"runWindows\")"))
                assertEquals(mingw && kind.application, script.contains("entryPoint = \"sample.hello.main\""))
                val sourceSet = if (mingw) "winuiMain" else "main"
                assertTrue(files.keys.filter { it.startsWith("src/") }.all { it.startsWith("src/$sourceSet/") })
                assertTrue(files.keys.none { it.endsWith(".java") })
                if (kind == WinRTTemplateKind.WinUIApplication) {
                    val application = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                        .newDocumentBuilder().parse(ByteArrayInputStream(files.getValue("src/$sourceSet/kotlin/sample/hello/App.xaml")))
                    assertEquals("sample.hello.App", application.documentElement.getAttributeNS("http://schemas.microsoft.com/winfx/2006/xaml", "Class"))
                    val resources = application.getElementsByTagNameNS("using:Microsoft.UI.Xaml.Controls", "XamlControlsResources")
                    assertEquals(1, resources.length)
                    assertEquals("ResourceDictionary.MergedDictionaries", resources.item(0).parentNode.localName)
                    val window = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                        .newDocumentBuilder().parse(ByteArrayInputStream(files.getValue("src/$sourceSet/kotlin/sample/hello/MainWindow.xaml")))
                    assertEquals("hello", window.documentElement.getAttribute("Title"))
                    val backdrop = window.getElementsByTagNameNS("http://schemas.microsoft.com/winfx/2006/xaml/presentation", "MicaBackdrop")
                    assertEquals(1, backdrop.length)
                    assertEquals("Window.SystemBackdrop", backdrop.item(0).parentNode.localName)
                    assertTrue(script.contains("type(\"Microsoft.UI.Xaml.Media.MicaBackdrop\")"))
                }
            }
            val project = WinRTTemplates.project(WinRTTemplateOptions("hello", "sample.hello", WinRTTemplateKind.WinUIApplication,
                jvm = jvm, mingwX64 = mingw))
            listOf("app", "winrt-projections").forEach { module ->
                val script = project.getValue("$module/build.gradle.kts").toString(Charsets.UTF_8)
                assertEquals(mingw, script.contains("mingwX64"))
                assertEquals(jvm, script.contains("jvmToolchain"))
                val ownsSdk = module == "winrt-projections"
                assertTrue(script.contains("generateProjection = $ownsSdk"))
                assertFalse(script.contains("io.github.compose-fluent:winrt-projections-"))
                if (!ownsSdk) assertTrue(script.contains("project(\":winrt-projections\")"))
            }
            assertTrue(project.getValue("settings.gradle.kts").toString(Charsets.UTF_8).contains("kotlin(\"multiplatform\") version"))
            val gradleProperties = project.getValue("gradle.properties").toString(Charsets.UTF_8)
            assertEquals(mingw, gradleProperties.contains("kotlin.mpp.applyDefaultHierarchyTemplate=false"))
            val sourceSet = if (mingw) "winuiMain" else "main"
            assertTrue(project.getValue("app/src/$sourceSet/kotlin/sample/hello/MainWindow.xaml")
                .toString(Charsets.UTF_8).contains("Title=\"hello\""))
        }
    }

    @Test fun windowTitlePreservesTheProjectNameAndEscapesXaml() {
        val files = WinRTTemplates.module(WinRTTemplateOptions("app", "sample.app", WinRTTemplateKind.WinUIApplication,
            displayName = "Project & \"Gallery\""))
        val window = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
            .parse(ByteArrayInputStream(files.getValue("src/winuiMain/kotlin/sample/app/MainWindow.xaml")))
        assertEquals("Project & \"Gallery\"", window.documentElement.getAttribute("Title"))
    }

    @Test fun uwpAndNativeTemplatesGenerateExpectedManifestsAndBuildScripts() {
        val uwp = WinRTTemplates.project(WinRTTemplateOptions("uwpDemo", "sample.uwp", WinRTTemplateKind.UWPApplication))
        val uwpScript = uwp.getValue("app/build.gradle.kts").toString(Charsets.UTF_8)
        assertTrue(uwpScript.contains("applicationModel = WindowsApplicationModel.UWP"))
        assertTrue(uwpScript.contains("windowsAppSdkDeployment = WindowsAppSdkDeployment.None"))
        assertTrue(uwpScript.contains("nugetPackage(\"Microsoft.UI.Xaml\", \"2.8.7\")"))
        assertFalse(uwpScript.contains("Microsoft.WindowsAppSDK"))
        val uwpProjections = uwp.getValue("winrt-projections/build.gradle.kts").toString(Charsets.UTF_8)
        assertTrue(uwpProjections.contains("nugetPackage(\"Microsoft.UI.Xaml\", \"2.8.7\") { generateProjection = true }"))
        val uwpManifest = uwp.getValue("app/src/winuiMain/appxResources/AppxManifest.xml").toString(Charsets.UTF_8)
        assertTrue(uwpManifest.contains("Windows.Universal"))
        assertTrue(uwpManifest.contains("EntryPoint=\"sample.uwp.UWPApplication\""))
        assertTrue(uwpManifest.contains("codeGeneration"))
        assertTrue(uwp.containsKey("app/src/winuiMain/kotlin/sample/uwp/UWPApplication.xaml"))
        assertTrue(uwp.containsKey("app/src/winuiMain/kotlin/sample/uwp/MainPage.xaml"))

        val nativeOptions = WinRTTemplateOptions("nativeDemo", "sample.native", WinRTTemplateKind.NativeWinUIApplication)
        assertFalse(nativeOptions.jvm)
        assertTrue(nativeOptions.mingwX64)
        val native = WinRTTemplates.project(nativeOptions)
        val nativeScript = native.getValue("app/build.gradle.kts").toString(Charsets.UTF_8)
        assertTrue(nativeScript.contains("mingwX64"))
        assertFalse(nativeScript.contains("jvmToolchain"))
        assertFalse(nativeScript.contains("runTask(\"runWindows\")"))
        assertTrue(native.getValue("gradle.properties").toString(Charsets.UTF_8).contains("-Xmx4g"))
        assertTrue(native.containsKey("app/src/winuiMain/kotlin/sample/native/MainWindow.xaml"))

        val uwpControls = WinRTTemplates.project(WinRTTemplateOptions("uwpControls", "sample.uwpcontrols", WinRTTemplateKind.UWPControlLibrary, kar = true))
        val uwpControlsScript = uwpControls.getValue("library/build.gradle.kts").toString(Charsets.UTF_8)
        assertTrue(uwpControlsScript.contains("nugetPackage(\"Microsoft.UI.Xaml\", \"2.8.7\")"))
        assertTrue(uwpControlsScript.contains("KotlinPublicationFormat.KOTLIN_ARCHIVE"))
        assertFalse(uwpControlsScript.contains("WindowsApplicationModel.UWP"))
        assertTrue(uwpControls.getValue("library/src/winuiMain/kotlin/sample/uwpcontrols/GreetingControl.kt").toString(Charsets.UTF_8)
            .contains("import windows.ui.xaml.controls.UserControl"))
        assertTrue(uwpControls.containsKey("library/src/winuiMain/kotlin/sample/uwpcontrols/GreetingControl.xaml"))
    }

}
