package io.github.composefluent.winrt.compiler

import io.github.composefluent.winrt.compiler.xaml.writeXamlProguardRules
import io.github.composefluent.winrt.metadata.WinUIXamlNamespaces
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class XamlProguardRulesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun markup_keeps_attached_owners_controls_and_authored_types_in_stable_order() {
        val root = temporary.newFolder()
        val xml = root.resolve("Page.xaml")
        xml.writeText("""<Page xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"
            xmlns:local="using:App.UI"><Button Grid.Row="1"/><Style TargetType="TextBox"/>
            <Setter Property="Canvas.Left" Value="2"/>
            <x:Property xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml" Name="Header" Type="TextBlock"/>
            <local:Converter/></Page>""")
        val names = WinUIXamlNamespaces.typeReferences(xml.toPath()).flatten()
        val controls = names.filter { it.startsWith("Microsoft.UI.Xaml.Controls.") && it.count { ch -> ch == '.' } == 4 }
        val authored = names.filter { it.startsWith("App.UI.") } + "App.UI.Page"
        val file = root.resolve("winrt-xaml-keep.pro")
        writeXamlProguardRules(root.toPath(), controls, authored)
        val lines = file.readLines()
        writeXamlProguardRules(root.toPath(), controls.reversed(), authored.reversed())
        assertEquals(lines, file.readLines())
        assertEquals(lines.distinct(), lines)
        assertTrue(lines.all { it.matches(Regex("""-keep class [\w.$]+\*? \{ \*; }""")) })
        for (name in listOf("Grid", "Button", "TextBox", "Canvas", "TextBlock").map { "microsoft.ui.xaml.controls.$it" } +
            listOf("App.UI.Page", "App.UI.Converter")) {
            assertTrue(name, "-keep class $name { *; }" in lines)
            assertTrue(name, "-keep class $name\$Metadata { *; }" in lines)
        }
        assertTrue(lines.any { "KotlinXamlApplicationDefinitions*" in it })
    }
}
