package io.github.composefluent.winrt.metadata

data class WinRTTemplatePart(val name: String, val typeName: String)
data class WinRTVisualState(val name: String, val groupName: String)
data class WinRTStyleTypedProperty(val propertyName: String, val styleTargetType: String)

// Both cache formats already store the full custom attribute blobs as decoded arguments.
// Derive these views after normalization/merge so there is only one source of truth.
private fun WinRTTypeDefinition.xamlAttributes(name: String) = customAttributes.asSequence().filter {
    it.typeName == "Microsoft.UI.Xaml.$name" || it.typeName == "Windows.UI.Xaml.$name"
}

private fun WinRTCustomAttributeDefinition.argument(name: String, index: Int): String? =
    (namedArguments.firstOrNull { it.name == name }?.value ?: fixedArguments.getOrNull(index))
        ?.stringValue?.trim()?.takeIf { it.isNotEmpty() }

private fun WinRTCustomAttributeDefinition.typeArgument(name: String, index: Int) =
    argument(name, index)?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() }

val WinRTTypeDefinition.templateParts: List<WinRTTemplatePart>
    get() = xamlAttributes("TemplatePartAttribute").mapNotNull {
        WinRTTemplatePart(it.argument("Name", 0) ?: return@mapNotNull null,
            it.typeArgument("Type", 1) ?: return@mapNotNull null)
    }.toList()

val WinRTTypeDefinition.visualStates: List<WinRTVisualState>
    get() = xamlAttributes("TemplateVisualStateAttribute").mapNotNull {
        WinRTVisualState(it.argument("Name", 0) ?: return@mapNotNull null,
            it.argument("GroupName", 1) ?: return@mapNotNull null)
    }.toList()

val WinRTTypeDefinition.styleTypedProperties: List<WinRTStyleTypedProperty>
    get() = xamlAttributes("StyleTypedPropertyAttribute").mapNotNull {
        WinRTStyleTypedProperty(it.argument("Property", 0) ?: return@mapNotNull null,
            it.typeArgument("StyleTargetType", 1) ?: return@mapNotNull null)
    }.toList()

val WinRTTypeDefinition.markupExtensionReturnType: String?
    get() = xamlAttributes("Markup.MarkupExtensionReturnTypeAttribute")
        .firstNotNullOfOrNull { it.typeArgument("ReturnType", 0) }

private fun WinRTMetadataModel.lineage(type: WinRTTypeDefinition): Sequence<WinRTTypeDefinition> = sequence {
    val index = typesByQualifiedName
    val seen = hashSetOf<String>()
    var current: WinRTTypeDefinition? = type
    while (current != null && seen.add(current.qualifiedName)) {
        yield(current)
        current = index[current.baseTypeName]
    }
}

fun WinRTMetadataModel.effectiveTemplateParts(type: WinRTTypeDefinition) =
    lineage(type).flatMap { it.templateParts }.distinctBy { it.name }.toList()

fun WinRTMetadataModel.effectiveVisualStates(type: WinRTTypeDefinition) =
    lineage(type).flatMap { it.visualStates }.distinct().toList()

fun WinRTMetadataModel.effectiveStyleTypedProperties(type: WinRTTypeDefinition) =
    lineage(type).flatMap { it.styleTypedProperties }.distinctBy { it.propertyName }.toList()

enum class WinRTPropertyAnimatability { Dependent, ConditionallyIndependent, Independent }

private fun WinRTAttributedDefinition.animationMarker(): WinRTPropertyAnimatability? =
    customAttributes.firstNotNullOfOrNull {
        when (it.typeName) {
            "Microsoft.UI.Xaml.Media.Animation.IndependentlyAnimatableAttribute",
            "Windows.UI.Xaml.Media.Animation.IndependentlyAnimatableAttribute" -> WinRTPropertyAnimatability.Independent
            "Microsoft.UI.Xaml.Media.Animation.ConditionallyIndependentlyAnimatableAttribute",
            "Windows.UI.Xaml.Media.Animation.ConditionallyIndependentlyAnimatableAttribute" ->
                WinRTPropertyAnimatability.ConditionallyIndependent
            else -> null
        }
    }

private fun WinRTTypeDefinition.animationMarker(propertyName: String): WinRTPropertyAnimatability? {
    val name = propertyName.removePrefix("get_").removeSuffix("Property")
    return properties.firstNotNullOfOrNull {
        if (it.name == name || it.name == "${name}Property") it.animationMarker() else null
    } ?: methods.firstNotNullOfOrNull {
        if (it.name == "get_${name}Property" || it.name == "get_$name") it.animationMarker() else null
    }
}

fun WinRTTypeDefinition.effectivePropertyAnimatability(propertyName: String) =
    animationMarker(propertyName) ?: WinRTPropertyAnimatability.Dependent

fun WinRTMetadataModel.effectivePropertyAnimatability(type: WinRTTypeDefinition, propertyName: String) =
    lineage(type).firstNotNullOfOrNull { it.animationMarker(propertyName) } ?: WinRTPropertyAnimatability.Dependent

private val enumLiteral = Regex("""winrt::(?:\w+::)+(\w+)""")
private val floatLiteral = Regex("""[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?[fF]""")

fun propertyDefaultValue(property: WinRTPropertyDefinition): String? {
    val attribute = property.customAttributes.firstOrNull {
        it.typeName == "Microsoft.UI.Xaml.CustomAttributes.MUXPropertyDefaultValueAttribute"
    } ?: return null
    val value = (attribute.namedArguments.firstOrNull { it.name == "value" }?.value
        ?: attribute.fixedArguments.firstOrNull())?.stringValue?.trim() ?: return null
    return when {
        value.isEmpty() -> "\"\""
        value.startsWith("L\"") && value.endsWith('"') -> value.drop(1)
        enumLiteral.matches(value) -> value.split("::").takeLast(2).joinToString(".")
        floatLiteral.matches(value) -> value.dropLast(1)
        else -> value
    }
}
