package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeRef

internal fun genericArgumentTypeRefs(typeName: String): List<WinRTTypeRef> {
    val trimmed = typeName.trim()
    if ('<' !in trimmed || !trimmed.endsWith('>')) return emptyList()
    return splitGenericArguments(trimmed.substringAfter('<').substringBeforeLast('>'))
        .map(WinRTTypeRef::fromDisplayName)
}

internal fun resolveImplementedInterfaceRawName(
    rawName: String,
    currentNamespace: String,
    typesByQualifiedName: Map<String, WinRTTypeDefinition>,
): String {
    if (rawName in typesByQualifiedName || '.' in rawName) return rawName
    val qualifiedName = "$currentNamespace.$rawName"
    return if (qualifiedName in typesByQualifiedName) qualifiedName else rawName
}

// Close each base at the edge where its own arguments are known. The declaration and
// its implemented interface list remain reusable for other instantiations.
internal fun WinRTInterfaceImplementationDefinition.substitutedName(arguments: List<WinRTTypeRef>): String =
    if (arguments.isEmpty()) interfaceName else interfaceType.substituteTypeParameters(arguments).typeName

// Retain the typed arguments on each edge. Re-parsing a display name loses array,
// reference and modifier details when resolving a closed base of another interface.
internal fun WinRTTypeDefinition.forEachProjectedBase(
    plan: KotlinTypeProjectionPlan,
    arguments: List<WinRTTypeRef>,
    visit: (rawName: String, baseArguments: List<WinRTTypeRef>, implementation: WinRTInterfaceImplementationDefinition) -> Unit,
) {
    for (implementation in implementedInterfaces) {
        val reference = implementation.interfaceType
        val base = if (arguments.isEmpty()) reference else reference.substituteTypeParameters(arguments)
        val name = base.qualifiedName?.removeSuffix("?") ?: base.typeName.substringBefore('<')
        val rawName = resolveImplementedInterfaceRawName(name, namespace, plan.typesByQualifiedName)
        val mapping = mappedTypeByAbiName(rawName) ?: mappedTypeByAbiName(name)
        if (mapping != null && (mapping.isRuntimeOwnedProjection() || mapping.isCollectionOrIterator)) continue
        visit(rawName, base.typeArguments, implementation)
    }
}

internal fun WinRTMethodDefinition.substituteInterfaceArguments(arguments: List<WinRTTypeRef>): WinRTMethodDefinition {
    if (arguments.isEmpty()) return this
    val result = returnType.substituteTypeParameters(arguments).normalized()
    return copy(
        returnTypeName = result.typeName,
        returnTypeSignature = result,
        parameters = parameters.map { parameter ->
            val type = parameter.type.substituteTypeParameters(arguments).normalized()
            parameter.copy(typeName = type.typeName, typeSignature = type, typeIsByRef = type.isByRef)
        },
    )
}

internal fun WinRTPropertyDefinition.substituteInterfaceArguments(arguments: List<WinRTTypeRef>): WinRTPropertyDefinition {
    if (arguments.isEmpty()) return this
    val result = type.substituteTypeParameters(arguments).normalized()
    return copy(typeName = result.typeName, typeSignature = result)
}

internal fun WinRTTypeDefinition.substituteInterfaceMembers(arguments: List<WinRTTypeRef>): WinRTTypeDefinition {
    if (arguments.isEmpty()) return this
    return copy(
        methods = methods.map { it.substituteInterfaceArguments(arguments) },
        properties = properties.map { it.substituteInterfaceArguments(arguments) },
        events = events.map { event ->
            val type = event.delegateType.substituteTypeParameters(arguments).normalized()
            event.copy(delegateTypeName = type.typeName, delegateTypeSignature = type)
        },
    )
}
