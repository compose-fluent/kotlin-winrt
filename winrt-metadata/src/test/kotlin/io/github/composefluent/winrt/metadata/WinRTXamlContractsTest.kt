package io.github.composefluent.winrt.metadata

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class WinRTXamlContractsTest {
    @Test fun propertySemantics() {
        fun marker(prefix: String, kind: String) =
            WinRTCustomAttributeDefinition("$prefix.UI.Xaml.Media.Animation.${kind}IndependentlyAnimatableAttribute")
        val left = WinRTPropertyDefinition("LeftProperty", "DependencyProperty", true,
            customAttributes = listOf(marker("Windows", "")))
        val base = WinRTTypeDefinition("Demo", "Base", properties = listOf(left),
            methods = listOf(WinRTMethodDefinition("get_XProperty", "DependencyProperty", isStatic = true,
                customAttributes = listOf(marker("Microsoft", "Conditionally")))))
        val child = WinRTTypeDefinition("Demo", "Child", baseTypeName = "Demo.Base",
            customAttributes = listOf(WinRTCustomAttributeDefinition("Windows.Foundation.Metadata.HasVariantAttribute")))
        val model = WinRTMetadataModel(listOf(WinRTNamespace("Demo", listOf(base, child))))
        assertTrue(child.hasVariant)
        assertEquals(WinRTPropertyAnimatability.Independent, model.effectivePropertyAnimatability(child, "Left"))
        assertEquals(WinRTPropertyAnimatability.ConditionallyIndependent, model.effectivePropertyAnimatability(child, "X"))
        assertEquals(WinRTPropertyAnimatability.Dependent, base.effectivePropertyAnimatability("Width"))
        for ((raw, expected) in listOf("winrt::Windows::UI::Colors::Transparent" to "Colors.Transparent",
            "1.5f" to "1.5", "L\"\"" to "\"\"", "false" to "false")) {
            val property = left.copy(customAttributes = listOf(
                WinRTCustomAttributeDefinition("Windows.Foundation.Metadata.VariantAttribute"),
                WinRTCustomAttributeDefinition("Microsoft.UI.Xaml.CustomAttributes.MUXPropertyDefaultValueAttribute",
                    namedArguments = listOf(WinRTCustomAttributeNamedArgument("value",
                        WinRTCustomAttributeValue.StringValue(raw), true)))))
            assertTrue(property.isVariant)
            assertEquals(expected, propertyDefaultValue(property))
        }
    }

    @Test fun inheritedContractsSurviveBothCaches() {
        fun text(value: String) = WinRTCustomAttributeValue.StringValue(value)
        val base = WinRTTypeDefinition("Demo", "Base", customAttributes = listOf(
            WinRTCustomAttributeDefinition("Windows.UI.Xaml.TemplatePartAttribute", namedArguments = listOf(
                WinRTCustomAttributeNamedArgument("Type", WinRTCustomAttributeValue.TypeValue("Demo.View, Demo"), true),
                WinRTCustomAttributeNamedArgument("Name", text("PART_View"), true))),
            WinRTCustomAttributeDefinition("Microsoft.UI.Xaml.TemplateVisualStateAttribute", listOf(text("On"), text("Power"))),
            WinRTCustomAttributeDefinition("Windows.UI.Xaml.StyleTypedPropertyAttribute", listOf(text("ItemStyle"), text("Demo.View"))),
        ))
        val child = WinRTTypeDefinition("Demo", "Child", baseTypeName = "Demo.Base", customAttributes = listOf(
            WinRTCustomAttributeDefinition("Microsoft.UI.Xaml.Markup.MarkupExtensionReturnTypeAttribute",
                listOf(WinRTCustomAttributeValue.TypeValue("Demo.Child")))))
        val model = WinRTMetadataModel(listOf(WinRTNamespace("Demo", listOf(base, child))))
        val path = Files.createTempFile("contracts", ".cache")
        try {
            for (write in listOf(WinRTMetadataModelCodec::writeAtomic, WinRTMetadataModelCodec::writeBinaryAtomic)) {
                write(path, model)
                val result = WinRTMetadataModelCodec.read(path)
                val type = result.typesByQualifiedName.getValue("Demo.Child")
                assertEquals("Demo.Child", type.markupExtensionReturnType)
                assertEquals(listOf(WinRTTemplatePart("PART_View", "Demo.View")), result.effectiveTemplateParts(type))
                assertEquals(listOf(WinRTVisualState("On", "Power")), result.effectiveVisualStates(type))
                assertEquals(listOf(WinRTStyleTypedProperty("ItemStyle", "Demo.View")), result.effectiveStyleTypedProperties(type))
            }
        } finally {
            Files.deleteIfExists(path)
        }
    }

    @Test fun ignoresBrokenCompanionsAndIndexesEnglishOverloads() {
        val folder = Files.createTempDirectory("companions")
        try {
            val paths = listOf(folder.resolve("Demo.winmd"))
            assertSame(WinRTXmlDocumentation.EMPTY, WinRTXmlDocumentation.load(paths))
            Files.writeString(folder.resolve("Demo.xml"), "<doc>")
            Files.writeString(Files.createDirectory(folder.resolve("en-US")).resolve("Demo.xml"), """
                <doc><members>
                <member name="M:Demo.View.Show(System.String)"><summary>A <see cref="T:Demo.View"/>.
                <para>Use <paramref name="s"/>.</para></summary><remarks><c>hello</c></remarks></member>
                <member name="M:Demo.View.Show(System.Int32)"><summary>Number</summary></member>
                </members></doc>
            """.trimIndent())
            val docs = WinRTXmlDocumentation.load(paths)
            assertEquals("Number", docs["M:Demo.View.Show(System.Int32)"]?.summary)
            assertEquals("A `View`.\n\nUse `s`.", docs["M:Demo.View.Show"]?.summary)
            assertEquals("`hello`", docs["M:Demo.View.Show"]?.remarks)
        } finally {
            folder.toFile().deleteRecursively()
        }
    }
}
