package io.github.composefluent.winrt.projections.generator


import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ClassName
import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryKind
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryShape
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.runtime.Guid
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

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
    assertTrue(source, source.contains("resultReader = { operation ->"))
    assertTrue(source, source.contains("VftblSlots.GetResults,"))
    assertTrue(source, source.contains("@WinRTProjectionCallSite"))
    assertFalse(source, source.contains("__operationResultOut"))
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
    assertTrue(contents, contents.contains("@file:Suppress("))
    assertTrue(contents, contents.contains("\"USELESS_IS_CHECK\""))
    assertTrue(contents, contents.contains("\"USELESS_CAST\""))
    assertTrue(contents, contents.contains("\"UNCHECKED_CAST\""))
    assertTrue(contents, contents.contains("\"REDUNDANT_CALL_OF_CONVERSION_METHOD\""))
    assertTrue(contents, contents.contains("\"REDUNDANT_NULLABLE\""))
    assertTrue(contents, contents.contains("\"DEPRECATION_ERROR\""))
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
