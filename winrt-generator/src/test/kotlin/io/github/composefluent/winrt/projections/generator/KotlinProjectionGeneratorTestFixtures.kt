package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryKind
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryShape
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.runtime.Guid
import org.junit.Assert.assertTrue

internal fun namespaceOf(name: String, vararg types: WinRTTypeDefinition) =
    WinRTNamespace(name, types.toList())

internal fun modelOf(vararg namespaces: WinRTNamespace) = WinRTMetadataModel(namespaces.toList())

internal fun modelIn(namespace: String, vararg types: WinRTTypeDefinition) =
    modelOf(namespaceOf(namespace, *types))

internal fun sampleInterface(name: String, iid: String) =
    WinRTTypeDefinition("Sample.Foundation", name, WinRTTypeKind.Interface, Guid(iid))

internal fun collectionInterface(name: String, iid: String, arity: Int) =
    WinRTTypeDefinition("Windows.Foundation.Collections", name, WinRTTypeKind.Interface, Guid(iid),
        genericParameterCount = arity,
    )

internal fun foundationInterface(name: String, iid: String, arity: Int = 0) =
    WinRTTypeDefinition("Windows.Foundation", name, WinRTTypeKind.Interface, Guid(iid),
        genericParameterCount = arity,
    )

internal fun assertProjectionRejected(model: WinRTMetadataModel, diagnostic: String) {
    val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
    assertTrue("Expected IllegalArgumentException, got $error", error is IllegalArgumentException)
    error?.message.orEmpty().assertContainsAll(diagnostic)
}

internal fun String.assertContainsAll(vararg snippets: String) {
    for (snippet in snippets) {
        if (snippet !in this) throw AssertionError("Missing `$snippet` in\n$this")
    }
}

internal fun String.assertExcludesAll(vararg snippets: String) {
    for (snippet in snippets) {
        if (snippet in this) throw AssertionError("Unexpected `$snippet` in\n$this")
    }
}

internal fun sampleWidgetInterface(iid: String = "11111111-2222-3333-4444-555555555555") = WinRTTypeDefinition(
    namespace = "Sample.Foundation",
    name = "IWidget",
    kind = WinRTTypeKind.Interface,
    iid = Guid(iid),
)

internal fun sampleWidget(
    overridable: Boolean = false,
    activation: WinRTActivationShape = WinRTActivationShape(),
) = WinRTTypeDefinition(
    namespace = "Sample.Foundation",
    name = "Widget",
    kind = WinRTTypeKind.RuntimeClass,
    defaultInterfaceName = "Sample.Foundation.IWidget",
    implementedInterfaces = listOf(
        WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true, isOverridable = overridable),
    ),
    activation = activation,
)

internal fun Map<String, KotlinProjectionFile>.combinedContents(): String =
    values.joinToString("\n", transform = KotlinProjectionFile::contents)

internal fun String.projectionCallSiteCount(): Int =
    Regex("@(?:io\\.github\\.composefluent\\.winrt\\.runtime\\.)?WinRTProjectionCallSite(?!\\(\\s*sourceGenerated\\s*=\\s*true)\\b|\\.abiCall_[0-9a-f]+\\s*\\(")
        .findAll(this)
        .count()

internal fun String.normalizedSource(): String = replace(Regex("\\s+"), " ")

internal fun composableFactory(interfaceName: String, isVisible: Boolean = true): WinRTAttributedFactoryShape =
    WinRTAttributedFactoryShape(
        interfaceName = interfaceName,
        kind = WinRTAttributedFactoryKind.Composable,
        isVisible = isVisible,
    )

internal fun keywordPackagePropertyModel(
    propertyTypeName: String,
    includePackageRuntimeClass: Boolean = false,
): WinRTMetadataModel {
    val property = WinRTPropertyDefinition(
        name = "Package",
        typeName = propertyTypeName,
        getterMethodName = "get_Package",
        getterMethodRowId = 1,
    )
    return WinRTMetadataModel(
        namespaces = listOf(
            WinRTNamespace(
                name = "Windows.ApplicationModel",
                types = buildList {
                    add(
                        WinRTTypeDefinition(
                            namespace = "Windows.ApplicationModel",
                            name = "IAppInfo",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            properties = listOf(property),
                        ),
                    )
                    add(
                        WinRTTypeDefinition(
                            namespace = "Windows.ApplicationModel",
                            name = "AppInfo",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Windows.ApplicationModel.IAppInfo",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.ApplicationModel.IAppInfo", isDefault = true),
                            ),
                            properties = listOf(property.copy(getterMethodRowId = null)),
                        ),
                    )
                    if (includePackageRuntimeClass) {
                        add(
                            WinRTTypeDefinition(
                                namespace = "Windows.ApplicationModel",
                                name = "IPackage",
                                kind = WinRTTypeKind.Interface,
                                iid = Guid("22222222-3333-4444-5555-666666666666"),
                            ),
                        )
                        add(
                            WinRTTypeDefinition(
                                namespace = "Windows.ApplicationModel",
                                name = "Package",
                                kind = WinRTTypeKind.RuntimeClass,
                                defaultInterfaceName = "Windows.ApplicationModel.IPackage",
                                implementedInterfaces = listOf(
                                    WinRTInterfaceImplementationDefinition("Windows.ApplicationModel.IPackage", isDefault = true),
                                ),
                            ),
                        )
                    }
                },
            ),
        ),
    )
}

internal fun typedAsyncSource(operation: KotlinProjectionAbiTypeBinding): String {
    val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "TypedCalls"))
    val renderer = KotlinProjectionRenderer(modulePlatformAbiCalls = support)
    val reader = checkNotNull(renderer.asyncReferenceExpression(operation, CodeBlock.of("__pointer")))
    val source = reader.toString() + "\n" +
        support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet).joinToString("\n") { it.contents }
    source.assertContainsAll("resultReader = { operation ->", "VftblSlots.GetResults,", "@WinRTProjectionCallSite")
    source.assertExcludesAll("__operationResultOut")
    return source.normalizedSource()
}

internal fun String.memberBody(marker: String): String {
    val start = indexOf(marker)
    require(start >= 0) { "Missing generated member marker: $marker" }
    val nextMember = indexOf("\n  override ", start + marker.length).takeIf { it >= 0 }
        ?: indexOf("\n    public fun ", start + marker.length).takeIf { it >= 0 }
        ?: length
    return substring(start, nextMember)
}

internal fun String.containsIgnoringWhitespace(snippet: String): Boolean =
    normalizedGeneratedWhitespace().contains(snippet.normalizedGeneratedWhitespace())

internal fun String.normalizedGeneratedWhitespace(): String =
    replace(Regex("\\s+"), " ").trim()

internal fun WinRTMetadataModel.filterToWindowsDataJson(): WinRTMetadataModel =
    WinRTMetadataModel(namespaces.filter { it.name == "Windows.Data.Json" }).normalized()

internal fun assertGeneratedProjectionSuppressions(contents: String) {
    contents.assertContainsAll(
        "@file:Suppress(", "\"USELESS_IS_CHECK\"", "\"USELESS_CAST\"", "\"UNCHECKED_CAST\"",
        "\"REDUNDANT_CALL_OF_CONVERSION_METHOD\"", "\"REDUNDANT_NULLABLE\"", "\"DEPRECATION_ERROR\"",
    )
}

internal fun generatedTopLevelFqns(files: List<KotlinProjectionFile>): List<String> =
    files.flatMap { file ->
        val packageName = Regex("""(?m)^package\s+([A-Za-z0-9_.]+)""")
            .find(file.contents)
            ?.groupValues
            ?.get(1)
            .orEmpty()
        Regex("""(?m)^(?:public|internal)?\s*(?:actual\s+|expect\s+)?(?:data\s+)?(?:enum\s+class|class|interface|object|typealias)\s+([A-Za-z_][A-Za-z0-9_]*)""")
            .findAll(file.contents)
            .map { match -> "$packageName.${match.groupValues[1]}" }
            .toList()
    }

internal val WinRTProjectionCallSiteSlotDirection.isProjectedArrayResult: Boolean
    get() = this == WinRTProjectionCallSiteSlotDirection.RECEIVE_ARRAY ||
        this == WinRTProjectionCallSiteSlotDirection.RETURN

internal fun String.assertNoSlowPath() = assertExcludesAll("WinRTProjectionIntrinsic", "ComVtableInvoker")

internal fun eventWithAccessors(
    name: String,
    delegate: String,
    addRow: Int,
    removeRow: Int,
    isStatic: Boolean = false,
) = WinRTEventDefinition(
    name, delegate, isStatic,
    addMethodName = "add_$name",
    removeMethodName = "remove_$name",
    addMethodRowId = addRow,
    removeMethodRowId = removeRow,
)

internal fun foundationEventHandler(iid: String) =
    WinRTTypeDefinition("Windows.Foundation", "EventHandler", WinRTTypeKind.Delegate, Guid(iid),
        genericParameterCount = 1,
        methods = listOf(
            WinRTMethodDefinition("Invoke", "Unit", listOf(
                WinRTParameterDefinition("sender", "System.Object"),
                WinRTParameterDefinition("args", "T0"),
            )),
        ),
    )

internal fun sampleRuntimeClass(name: String): WinRTTypeDefinition {
    val contract = "Sample.Foundation.I$name"
    return WinRTTypeDefinition("Sample.Foundation", name, WinRTTypeKind.RuntimeClass,
        defaultInterfaceName = contract,
        implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition(contract, isDefault = true)),
    )
}

internal fun String.assertCallSiteResult(type: String, qualified: Boolean = false) {
    val prefix = if (qualified) "io.github.composefluent.winrt.runtime." else ""
    val call = prefix + "winRTProjectionCallSiteArguments"
    val result = Regex("""\bval\s+\w+\s*:\s*${Regex.escape(type)}\s*=\s*${Regex.escape(call)}\s*\(""")
    assertTrue("Expected a $type result from $call in\n$this", result.containsMatchIn(normalizedSource()))
}

internal fun widgetWithVectorModel() = modelIn("Sample.Foundation",
    sampleWidgetInterface(),
    WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
        defaultInterfaceName = "Sample.Foundation.IWidget",
        implementedInterfaces = listOf(
            WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
            WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IVector<String>"),
        ),
    ),
)

internal fun widgetWithoutRefreshSlotModel() = modelIn("Sample.Foundation",
    sampleWidgetInterface().copy(
        methods = listOf(WinRTMethodDefinition("Refresh", "Unit")),
    ),
    sampleWidget(),
)
