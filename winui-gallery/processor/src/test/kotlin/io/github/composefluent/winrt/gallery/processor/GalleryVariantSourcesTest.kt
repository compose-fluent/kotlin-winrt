package io.github.composefluent.winrt.gallery.processor

import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class GalleryVariantSourcesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun caseOnlyRenameUpdatesGeneratedKotlinAndMarkupWithoutRewritingUnchangedFiles() {
        val module = temporary.newFolder().toPath()
        val input = Files.createDirectories(module.resolve("src/winuiMain/kotlin"))
        val overlay = Files.createDirectories(module.resolve("src/uwpMain/kotlin"))
        val output = Files.createDirectories(module.resolve("build/generated/gallery-sources"))
        val metadata = Files.createFile(module.resolve("metadata.tsv"))
        val exclusions = Files.createFile(module.resolve("exclusions.tsv"))
        val kotlin = "internal class UWPActivationPage"
        val markup = """<Page xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" />"""
        Files.writeString(overlay.resolve("UWPActivationPage.kt"), kotlin)
        Files.writeString(overlay.resolve("UWPActivationPage.xaml"), markup)
        Files.writeString(output.resolve("UwpActivationPage.kt"), kotlin)
        Files.writeString(output.resolve("UwpActivationPage.xaml"), markup)
        Files.writeString(output.resolve("Removed.kt"), "class Removed")

        val arguments = arrayOf(
            "2", input.toString(), output.toString(), overlay.toString(), metadata.toString(), exclusions.toString(),
        )
        main(arguments)
        // Path equality on Windows would also accept the obsolete spelling.
        val names = Files.list(output).use { files -> files.map { it.fileName.toString() }.sorted().toList() }
        assertEquals(listOf("UWPActivationPage.kt", "UWPActivationPage.xaml"), names)
        assertEquals(kotlin, Files.readString(output.resolve(names.first())))
        val files = names.map(output::resolve)
        files.forEach { Files.setLastModifiedTime(it, FileTime.fromMillis(1_600_000_000_000)) }
        val times = files.map { Files.getLastModifiedTime(it) }
        main(arguments)
        assertEquals(times, files.map { Files.getLastModifiedTime(it) })
    }

    @Test fun selectsNestedBranchesWithoutMovingSourceLines() {
        val source = """
            shared
            // #if WINUI2
            uwp
            // #if WINUI3
            unreachable
            // #else
            extension
            // #endif
            // #else
            desktop
            // #endif
            end
        """.trimIndent()
        val selected = selectGalleryVariant(source, true)
        assertEquals(source.lines().size, selected.lines().size)
        assertEquals(listOf("shared", "uwp", "extension", "end"), selected.lines().filter(String::isNotBlank))
        assertEquals(listOf("shared", "desktop", "end"), selectGalleryVariant(source, false).lines().filter(String::isNotBlank))
        assertFailsWith<IllegalStateException> { selectGalleryVariant("// #else", true) }
        assertFailsWith<IllegalStateException> { selectGalleryVariant("// #if WINUI2", true) }
    }

    @Test fun wildcardImportsIgnoreTypesMentionedOnlyInComments() {
        val source = """
            import microsoft.ui.xaml.controls.*
            /** IElementFactory */
            // AnimatedIcon
            /* nested /* comment */ NavigationView */
            val box = NumberBox()
        """.trimIndent()
        val types = setOf("IElementFactory", "AnimatedIcon", "NavigationView", "NumberBox")
        val names = GalleryUWPTypeNames(types.map { "Microsoft.UI.Xaml.Controls.$it" }.toSet())
        assertEquals(source.replace("controls.*", "controls.NumberBox"), names.kotlin(source))
    }

    private val names = GalleryUWPTypeNames(setOf(
        "Windows.UI.Xaml.Controls.Button", "Windows.UI.Xaml.Controls.NavigationView",
        "Microsoft.UI.Xaml.Controls.NavigationView", "Microsoft.UI.Xaml.Controls.NumberBox",
        "Microsoft.UI.Xaml.Controls.AnimatedIcon", "Windows.UI.Xaml.Data.IValueConverter",
        "Windows.UI.Xaml.FrameworkElement",
    ))

    @Test fun preservesExtensionTypesAndUsesTheUWPBaseType() {
        val selected = names.kotlin("""
            import microsoft.ui.xaml.controls.*
            import microsoft.ui.xaml.FrameworkElement
            import microsoft.ui.xaml.`data`.IValueConverter
            val page: FrameworkElement = NavigationView()
            val button = Button()
            val number = NumberBox()
        """.trimIndent())
        assertContains(selected, "import windows.ui.xaml.controls.*")
        assertContains(selected, "import microsoft.ui.xaml.controls.NavigationView")
        assertContains(selected, "import microsoft.ui.xaml.controls.NumberBox")
        assertContains(selected, "import windows.ui.xaml.FrameworkElement")
        assertContains(selected, "import windows.ui.xaml.`data`.IValueConverter")
        assertEquals("Microsoft.UI.Xaml.Controls.NavigationView", names.runtimeName("Microsoft.UI.Xaml.Controls.NavigationView"))
        assertEquals("Microsoft.UI.Xaml.Controls.Unavailable", names.runtimeName("Microsoft.UI.Xaml.Controls.Unavailable"))
    }

    @Test fun qualifiesXamlExtensionsIncludingPropertyElementsAndStyleTargets() {
        val selected = names.xaml("""
            <Button xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation">
                <NavigationView><NavigationView.Content><NumberBox /></NavigationView.Content></NavigationView>
                <Style TargetType="NavigationView" />
            </Button>
        """.trimIndent())
        assertContains(selected, "using:Microsoft.UI.Xaml.Controls")
        assertContains(selected, "galleryPlatform0:NavigationView.Content")
        assertContains(selected, "TargetType=\"galleryPlatform0:NavigationView\"")
        assertFalse(selected.contains("galleryPlatform0:Button"))
    }

    @Test fun mapsAttachedPropertiesAndTheirStoryboardPaths() {
        val selected = names.xaml("""
            <Button xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" AnimatedIcon.State="Normal">
                <Setter Target="Root.(AnimatedIcon.State)" Value="PointerOver" />
            </Button>
        """.trimIndent())
        assertContains(selected, "galleryPlatform0:AnimatedIcon.State=\"Normal\"")
        assertContains(selected, "Root.(galleryPlatform0:AnimatedIcon.State)")
    }
}
