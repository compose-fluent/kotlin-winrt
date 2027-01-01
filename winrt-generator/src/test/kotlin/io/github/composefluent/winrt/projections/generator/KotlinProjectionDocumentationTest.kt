package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.*
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class KotlinProjectionDocumentationTest {
    @Test fun documentsTypesEnumValuesAndEvents() {
        val folder = Files.createTempDirectory("projection-types")
        try {
            val ns = "Sample.Foundation"
            val handler = WinRTTypeDefinition(ns, "Handler", WinRTTypeKind.Delegate,
                io.github.composefluent.winrt.runtime.Guid("11111111-2222-3333-4444-555555555556"),
                methods = listOf(WinRTMethodDefinition("Invoke", "Unit")))
            val widget = sampleWidgetInterface().copy(events = listOf(eventWithAccessors("Click", "$ns.Handler", 1, 2)))
            val model = modelIn(ns, handler, widget,
                WinRTTypeDefinition(ns, "Record", WinRTTypeKind.Struct, fields = listOf(WinRTFieldDefinition("Id", "Int"))),
                WinRTTypeDefinition(ns, "Choice", WinRTTypeKind.Enum, enumUnderlyingType = WinRTIntegralType.Int32,
                    enumMembers = listOf(WinRTEnumMemberDefinition("No", 0uL))),
                WinRTTypeDefinition(ns, "Limits", WinRTTypeKind.RuntimeClass, isStaticType = true))
            Files.writeString(folder.resolve("Demo.xml"), """
                <doc><members>
                <member name="T:$ns.Handler"><summary>Callback type</summary></member>
                <member name="T:$ns.Record"><summary>Data record</summary></member>
                <member name="T:$ns.Limits"><summary>Static limits</summary></member>
                <member name="T:$ns.Choice"><summary>Possible values</summary></member>
                <member name="F:$ns.Choice.No"><summary>Negative answer</summary></member>
                <member name="E:$ns.IWidget.Click"><summary>Raised on click</summary></member>
                </members></doc>
            """.trimIndent())
            val docs = WinRTXmlDocumentation.load(listOf(folder.resolve("Demo.winmd")))
            val files = KotlinProjectionGenerator(documentation = docs).generate(model)
            files.joinToString { it.contents }.assertContainsAll("Callback type", "Data record", "Static limits",
                "Possible values", "Negative answer", "Raised on click")
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test fun documentationChangesOnlyComments() {
        val folder = Files.createTempDirectory("projection-docs")
        try {
            Files.writeString(folder.resolve("Demo.xml"), """
                <doc><members>
                <member name="T:Sample.Foundation.IWidget"><summary>100% %L /* */ /*/</summary></member>
                <member name="M:Sample.Foundation.IWidget.Count(System.String)"><summary>Wrong overload</summary></member>
                <member name="M:Sample.Foundation.IWidget.Count(System.Int32)"><summary>Count items.</summary>
                <param name="n">Input</param><returns>Total</returns></member>
                <member name="P:Sample.Foundation.IWidget.Level"><summary>Current level</summary></member>
                <member name="F:Sample.Foundation.IWidget.Max"><summary>Maximum</summary></member>
                </members></doc>
            """.trimIndent())
            val docs = WinRTXmlDocumentation.load(listOf(folder.resolve("Demo.winmd")))
            val model = modelIn("Sample.Foundation", sampleWidgetInterface().copy(
                methods = listOf(WinRTMethodDefinition("Count", "Int", listOf(WinRTParameterDefinition("n", "Int")))),
                properties = listOf(WinRTPropertyDefinition("Level", "Int", getterMethodName = "get_Level")),
                fields = listOf(WinRTFieldDefinition("Max", "Int", isStatic = true, hasConstant = true, constantValueBits = 2uL))))
            fun source(xml: WinRTXmlDocumentation) = KotlinProjectionGenerator(documentation = xml).generate(model)
                .single { it.relativePath.endsWith("/IWidget.kt") }.contents
            val actual = source(docs)
            actual.assertContainsAll("100% %L &#47;* *&#47; &#47;*&#47;", "@param n Input", "@return Total", "Current level", "Maximum")
            val comments = Regex("""(?ms)^[ ]*/\*\*.*?\*/\r?\n""")
            assertEquals(source(WinRTXmlDocumentation.EMPTY), actual.replace(comments, ""))
        } finally {
            folder.toFile().deleteRecursively()
        }
    }
}
