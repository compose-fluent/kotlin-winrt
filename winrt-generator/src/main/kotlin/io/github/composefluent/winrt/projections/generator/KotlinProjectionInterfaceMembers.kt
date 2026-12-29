package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTTypeRef

internal fun genericArgumentTypeRefs(typeName: String): List<WinRTTypeRef> {
    val trimmed = typeName.trim()
    if ('<' !in trimmed || !trimmed.endsWith('>')) return emptyList()
    return splitGenericArguments(trimmed.substringAfter('<').substringBeforeLast('>'))
        .map(WinRTTypeRef::fromDisplayName)
}

internal fun resolveProjectionTypeName(
    rawName: String,
    currentNamespace: String,
    typesByQualifiedName: Map<String, WinRTTypeDefinition>,
): String {
    if ('.' in rawName || rawName.isBlank() || rawName in typesByQualifiedName) return rawName
    val qualifiedName = "$currentNamespace.$rawName"
    return if (qualifiedName in typesByQualifiedName) qualifiedName else rawName
}

// Close each base at the edge where its own arguments are known. The declaration and
// its implemented interface list remain reusable for other instantiations.
internal fun WinRTInterfaceImplementationDefinition.substitutedName(arguments: List<WinRTTypeRef>): String =
    if (arguments.isEmpty()) interfaceName else interfaceType.substituteTypeParameters(arguments).typeName

// Retain the typed arguments on each edge. Re-parsing a display name loses array,
// reference and modifier details when resolving a closed base of another interface.
internal fun WinRTTypeDefinition.forEachInterfaceBase(
    plan: KotlinTypeProjectionPlan,
    arguments: List<WinRTTypeRef>,
    includeMapped: Boolean = false,
    visit: (rawName: String, baseArguments: List<WinRTTypeRef>, implementation: WinRTInterfaceImplementationDefinition) -> Unit,
) {
    for (implementation in implementedInterfaces) {
        val reference = implementation.interfaceType
        val base = if (arguments.isEmpty()) reference else reference.substituteTypeParameters(arguments)
        val name = base.qualifiedName?.removeSuffix("?") ?: base.typeName.substringBefore('<')
        val rawName = resolveProjectionTypeName(name, namespace, plan.typesByQualifiedName)
        if (!includeMapped) {
            val mapping = mappedTypeByAbiName(rawName) ?: mappedTypeByAbiName(name)
            if (mapping != null && (mapping.isRuntimeOwnedProjection() || mapping.isCollectionOrIterator)) continue
        }
        visit(rawName, base.typeArguments, implementation)
    }
}

// Runtime classes need mapped bases for collection and iterator forwarding. Interface
// proxies already delegate those to the runtime. Both select owners in first-use order.
internal fun WinRTTypeDefinition.visitRequiredInterfaces(
    plan: KotlinTypeProjectionPlan,
    arguments: List<WinRTTypeRef>,
    includeMapped: Boolean,
    consume: (name: String, rawName: String, declaration: WinRTTypeDefinition?, arguments: List<WinRTTypeRef>) -> Unit,
) {
    if (implementedInterfaces.isEmpty()) return
    val visited = hashSetOf<String>()
    val path = hashSetOf<String>()
    fun visit(owner: WinRTTypeDefinition, ownerArguments: List<WinRTTypeRef>) {
        path.add(owner.qualifiedName)
        owner.forEachInterfaceBase(plan, ownerArguments, includeMapped) { rawName, baseArguments, _ ->
            if (rawName in path) return@forEachInterfaceBase
            val instance = if (baseArguments.isEmpty()) rawName else {
                baseArguments.joinToString(prefix = "$rawName<", postfix = ">") { it.typeName }
            }
            if (!visited.add(instance)) return@forEachInterfaceBase
            val base = plan.typesByQualifiedName[rawName]
            consume(instance, rawName, base, baseArguments)
            if (base != null && base.implementedInterfaces.isNotEmpty()) visit(base, baseArguments)
        }
        path.remove(owner.qualifiedName)
    }
    visit(this, arguments)
}

internal class RequiredForwardInterfaceType(
    val interfaceName: String,
    val type: WinRTTypeDefinition,
    val genericArguments: List<WinRTTypeRef>,
) {
    fun substitute(method: WinRTMethodDefinition) = method.substituteInterfaceArguments(genericArguments)
    fun substitute(property: WinRTPropertyDefinition) = property.substituteInterfaceArguments(genericArguments)
}

internal fun KotlinTypeProjectionPlan.requiredForwardInterfaces(): List<RequiredForwardInterfaceType> {
    if (type.kind != WinRTTypeKind.RuntimeClass || type.implementedInterfaces.isEmpty()) return emptyList()
    return buildList {
        type.visitRequiredInterfaces(this@requiredForwardInterfaces, emptyList(), includeMapped = true) { instance, _, base, arguments ->
            if (base != null) add(RequiredForwardInterfaceType(instance, base, arguments))
        }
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
