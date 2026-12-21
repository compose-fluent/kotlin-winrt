package io.github.composefluent.winrt.metadata

data class WinRTProjectionSurfaceFilter(
    val namespaces: Set<String> = emptySet(),
    val types: Set<String> = emptySet(),
    val excludedNamespaces: Set<String> = emptySet(),
    val excludedTypes: Set<String> = emptySet(),
) {
    /** Dependency/authoring roots enlarge an explicit selection; they must not turn an
     * unfiltered public surface into a selection containing only dependency types. */
    fun withAdditionalTypeRoots(roots: Iterable<String>): WinRTProjectionSurfaceFilter =
        if (namespaces.isEmpty() && types.isEmpty()) this else copy(types = types + roots)

    fun normalized(): WinRTProjectionSurfaceFilter =
        copy(
            namespaces = namespaces.normalizedProjectionFilterSet(),
            types = types.normalizedProjectionFilterSet(),
            excludedNamespaces = excludedNamespaces.normalizedProjectionFilterSet(),
            excludedTypes = excludedTypes.normalizedProjectionFilterSet(),
        )
}

fun WinRTMetadataModel.filterProjectionSurface(
    namespaces: Set<String> = emptySet(),
    types: Set<String> = emptySet(),
    excludedNamespaces: Set<String> = emptySet(),
    excludedTypes: Set<String> = emptySet(),
): WinRTMetadataModel =
    filterProjectionSurface(
        namespaces = namespaces,
        types = types,
        excludedNamespaces = excludedNamespaces,
        excludedTypes = excludedTypes,
        additionalTypeReferences = { emptyList() },
    )

fun WinRTMetadataModel.filterProjectionSurface(
    namespaces: Set<String> = emptySet(),
    types: Set<String> = emptySet(),
    excludedNamespaces: Set<String> = emptySet(),
    excludedTypes: Set<String> = emptySet(),
    additionalTypeReferences: (WinRTTypeRef) -> Iterable<WinRTTypeRef> = { emptyList() },
): WinRTMetadataModel =
    filterProjectionSurface(
        WinRTProjectionSurfaceFilter(
            namespaces = namespaces,
            types = types,
            excludedNamespaces = excludedNamespaces,
            excludedTypes = excludedTypes,
        ),
        additionalTypeReferences = additionalTypeReferences,
    )

fun WinRTMetadataModel.filterProjectionSurface(filter: WinRTProjectionSurfaceFilter): WinRTMetadataModel =
    filterProjectionSurface(
        filter = filter,
        additionalTypeReferences = { emptyList() },
    )

fun WinRTMetadataModel.filterProjectionSurface(
    filter: WinRTProjectionSurfaceFilter,
    additionalTypeReferences: (WinRTTypeRef) -> Iterable<WinRTTypeRef> = { emptyList() },
): WinRTMetadataModel = selectProjectionSurface(filter, additionalTypeReferences, null)

/** The original definitions remain intact. These interfaces are needed only for raw factory calls. */
data class WinRTProjectionClosure(
    val contracts: WinRTMetadataModel,
    val abiOnlyStaticInterfaces: Set<String>,
)

/** Unlike an empty user filter, an empty set of application roots needs no implementation. */
fun WinRTMetadataModel.projectionClosureForUsage(
    roots: Set<String>,
    additionalTypeReferences: (WinRTTypeRef) -> Iterable<WinRTTypeRef> = { emptyList() },
): WinRTProjectionClosure {
    if (roots.isEmpty()) return WinRTProjectionClosure(WinRTMetadataModel(emptyList()), emptySet())
    val uses = StaticFactoryUses()
    val contracts = selectProjectionSurface(WinRTProjectionSurfaceFilter(types = roots), additionalTypeReferences, uses)
    return WinRTProjectionClosure(contracts, uses.abiOnly(contracts, roots))
}

/** Traverse implementation dependencies without constructing a model from pruned members. */
fun WinRTMetadataModel.projectionTypeNamesForUsage(
    roots: Set<String>,
    additionalTypeReferences: (WinRTTypeRef) -> Iterable<WinRTTypeRef> = { emptyList() },
): Set<String> = if (roots.isEmpty()) emptySet() else projectionTypeNames(
    WinRTProjectionSurfaceFilter(types = roots).normalized(), additionalTypeReferences, null,
)

/** Diagnostic counterpart of [projectionTypeNamesForUsage]. The first edge
 * found by the same breadth-first walk gives a shortest path back to a root.
 * Normal builds need neither a second walk nor a parent map. */
fun WinRTMetadataModel.projectionDependencyParents(
    roots: Set<String>,
    additionalTypeReferences: (WinRTTypeRef) -> Iterable<WinRTTypeRef> = { emptyList() },
): Map<String, String> = buildMap {
    if (roots.isNotEmpty()) projectionTypeNames(
        WinRTProjectionSurfaceFilter(types = roots).normalized(), additionalTypeReferences, null,
    ) { child, owner -> put(child, owner) }
}

private fun WinRTMetadataModel.selectProjectionSurface(
    filter: WinRTProjectionSurfaceFilter,
    additionalTypeReferences: (WinRTTypeRef) -> Iterable<WinRTTypeRef>,
    uses: StaticFactoryUses?,
): WinRTMetadataModel {
    val normalizedFilter = filter.normalized()
    if (uses == null &&
        normalizedFilter.namespaces.isEmpty() &&
        normalizedFilter.types.isEmpty() &&
        normalizedFilter.excludedNamespaces.isEmpty() &&
        normalizedFilter.excludedTypes.isEmpty()
    ) {
        return this
    }

    return selectProjectionTypes(projectionTypeNames(normalizedFilter, additionalTypeReferences, uses))
}

private fun WinRTMetadataModel.projectionTypeNames(
    normalizedFilter: WinRTProjectionSurfaceFilter,
    additionalTypeReferences: (WinRTTypeRef) -> Iterable<WinRTTypeRef>,
    uses: StaticFactoryUses?,
    onDependency: ((child: String, owner: String) -> Unit)? = null,
): Set<String> {
    val byName = typesByQualifiedName
    val includedNames = linkedSetOf<String>()
    namespaces.forEach { namespace ->
        namespace.types.forEach { type ->
            if (type.isProjectionFilterRootIncluded(normalizedFilter)) {
                includedNames += type.qualifiedName
            }
        }
    }

    val pending = ArrayDeque(includedNames)
    while (pending.isNotEmpty()) {
        val type = byName[pending.removeFirst()] ?: continue
        for (referenced in type.referencedProjectionTypeNames(byName, additionalTypeReferences, uses)) {
            if (referenced in byName && !normalizedFilter.isProjectionDependencyExcluded(referenced) &&
                includedNames.add(referenced)) {
                onDependency?.invoke(referenced, type.qualifiedName)
                pending += referenced
            }
        }
    }

    return includedNames
}

/** Static factories are called through raw ABI references, not projected interface objects.
 * Keep the original model for slot planning; this query only identifies exclusive interfaces
 * with no ordinary signature/inheritance/authoring use. CsWinRT code_writers.h separates
 * write_static_members/write_static_objref_definition from projected interface wrappers. */
fun WinRTMetadataModel.staticFactoryInterfacesWithoutProjectedUses(
    projectedRoots: Set<String>,
    additionalTypeReferences: (WinRTTypeRef) -> Iterable<WinRTTypeRef> = { emptyList() },
): Set<String> {
    val types = namespaces.flatMap { it.types }
    if (types.none { type -> type.activation.staticInterfaceNames.isNotEmpty() ||
            type.activation.factories.any { it.kind == WinRTAttributedFactoryKind.Static } }) return emptySet()
    val uses = StaticFactoryUses()
    val byName = typesByQualifiedName
    for (type in types) type.referencedProjectionTypeNames(byName, additionalTypeReferences, uses)
    return uses.abiOnly(this, projectedRoots)
}

private class StaticFactoryUses {
    val ordinary = hashSetOf<String>()
    val factories = hashSetOf<String>()

    fun abiOnly(model: WinRTMetadataModel, roots: Set<String>): Set<String> {
        if (factories.isEmpty()) return emptySet()
        return buildSet {
            for (namespace in model.namespaces) for (type in namespace.types) {
                if (type.kind != WinRTTypeKind.Interface || !type.isExclusiveTo || type.genericParameterCount != 0) continue
                val name = type.qualifiedName
                if (name in factories && name !in roots && name !in ordinary) add(name)
            }
        }
    }
}

private fun WinRTTypeDefinition.isProjectionFilterRootIncluded(filter: WinRTProjectionSurfaceFilter): Boolean {
    val qualifiedName = qualifiedName
    val hasIncludeFilter = filter.namespaces.isNotEmpty() || filter.types.isNotEmpty()
    val included = !hasIncludeFilter || filter.namespaces.matchesProjectionName(qualifiedName) ||
        filter.types.matchesProjectionName(qualifiedName)
    val excluded = filter.excludedTypes.matchesProjectionName(qualifiedName) ||
        filter.excludedNamespaces.matchesProjectionName(qualifiedName)
    return included && !excluded
}

private fun WinRTProjectionSurfaceFilter.isProjectionDependencyExcluded(qualifiedName: String): Boolean =
    // Keep referenced metadata across namespace excludes unless a concrete type is excluded.
    excludedTypes.matchesProjectionName(qualifiedName)

private fun WinRTTypeDefinition.referencedProjectionTypeNames(
    typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    additionalTypeReferences: (WinRTTypeRef) -> Iterable<WinRTTypeRef>,
    uses: StaticFactoryUses?,
): Set<String> = buildSet {
    fun addTypeRefWithAdditionalReferences(type: WinRTTypeRef) {
        addTypeRef(type)
        additionalTypeReferences(type).forEach(::addTypeRef)
    }

    fun addTypeNameWithAdditionalReferences(typeName: String) {
        addTypeRefWithAdditionalReferences(WinRTTypeRef.fromDisplayName(typeName))
    }

    baseType?.let(::addTypeRefWithAdditionalReferences)
    defaultInterface?.let(::addTypeRefWithAdditionalReferences)
    implementedInterfaces.forEach { addTypeRefWithAdditionalReferences(it.interfaceType) }
    genericParameters.forEach { parameter ->
        parameter.constraintTypes.forEach(::addTypeRefWithAdditionalReferences)
    }
    for (attribute in customAttributes) if (attribute.typeName != STATIC_ATTRIBUTE) addCustomAttributeRefs(attribute)
    fields.forEach { field ->
        addTypeRefWithAdditionalReferences(field.type)
        addTypeNameWithAdditionalReferences(field.typeName)
    }
    methods.forEach { method ->
        addTypeRefWithAdditionalReferences(method.returnType)
        addTypeNameWithAdditionalReferences(method.returnTypeName)
        method.parameters.forEach { parameter ->
            addTypeRefWithAdditionalReferences(parameter.type)
            addTypeNameWithAdditionalReferences(parameter.typeName)
        }
        method.returnParameterAttributes.forEach(::addCustomAttributeRefs)
    }
    properties.forEach { property ->
        addTypeRefWithAdditionalReferences(property.type)
        addTypeNameWithAdditionalReferences(property.typeName)
    }
    events.forEach { event ->
        addTypeRefWithAdditionalReferences(event.delegateType)
        addTypeNameWithAdditionalReferences(event.delegateTypeName)
    }
    forwardedProjectionDependencyTypeNames(typesByQualifiedName).forEach(::add)
    activation.activatableFactoryInterface?.let(::addTypeRefWithAdditionalReferences)
    activation.composableFactoryInterface?.let(::addTypeRefWithAdditionalReferences)
    for (factory in activation.factories) if (factory.kind != WinRTAttributedFactoryKind.Static) {
        addTypeRefWithAdditionalReferences(factory.interfaceType)
    }

    // Take ordinary edges first, including signatures on a factory that return its own interface.
    // Static attributes and activation edges contribute to closure without demanding a wrapper.
    uses?.ordinary?.addAll(this)
    for (attribute in customAttributes) if (attribute.typeName == STATIC_ATTRIBUTE) addCustomAttributeRefs(attribute)
    for (name in activation.staticInterfaceNames) {
        uses?.factories?.add(name)
        addTypeNameWithAdditionalReferences(name)
    }
    for (factory in activation.factories) if (factory.kind == WinRTAttributedFactoryKind.Static) {
        uses?.factories?.add(factory.interfaceName)
        addTypeRefWithAdditionalReferences(factory.interfaceType)
    }
}

private const val STATIC_ATTRIBUTE = "Windows.Foundation.Metadata.StaticAttribute"

private fun MutableSet<String>.addCustomAttributeRefs(attribute: WinRTCustomAttributeDefinition) {
    addTypeRef(WinRTTypeRef.fromDisplayName(attribute.typeName))
    attribute.fixedArguments.forEach(::addCustomAttributeValueRefs)
    attribute.namedArguments.forEach { argument -> addCustomAttributeValueRefs(argument.value) }
}

private fun MutableSet<String>.addCustomAttributeValueRefs(value: WinRTCustomAttributeValue) {
    when (value) {
        is WinRTCustomAttributeValue.TypeValue -> addTypeRef(WinRTTypeRef.fromDisplayName(value.typeName))
        is WinRTCustomAttributeValue.EnumValue -> addTypeRef(WinRTTypeRef.fromDisplayName(value.enumTypeName))
        is WinRTCustomAttributeValue.ArrayValue -> value.values.forEach(::addCustomAttributeValueRefs)
        is WinRTCustomAttributeValue.BooleanValue,
        is WinRTCustomAttributeValue.FloatingPointValue,
        is WinRTCustomAttributeValue.IntegralValue,
        WinRTCustomAttributeValue.NullValue,
        is WinRTCustomAttributeValue.StringValue -> Unit
    }
}

private fun MutableSet<String>.addTypeRef(type: WinRTTypeRef) {
    when (type.kind) {
        WinRTTypeRefKind.Named -> {
            type.qualifiedName?.let(::add)
            type.typeArguments.forEach(::addTypeRef)
        }
        WinRTTypeRefKind.Array -> type.elementType?.let(::addTypeRef)
        WinRTTypeRefKind.GenericTypeParameter,
        WinRTTypeRefKind.MethodTypeParameter,
        WinRTTypeRefKind.Unknown -> Unit
    }
}

/** Match exact names or dotted ancestors without scanning every declared identity. */
private fun Set<String>.matchesProjectionName(qualifiedName: String): Boolean {
    if (isEmpty()) return false
    if (qualifiedName in this) return true
    var boundary = qualifiedName.lastIndexOf('.')
    while (boundary >= 0) {
        if (qualifiedName.substring(0, boundary) in this) return true
        boundary = qualifiedName.lastIndexOf('.', boundary - 1)
    }
    return false
}

private fun Set<String>.normalizedProjectionFilterSet(): Set<String> =
    map(String::trim).filter(String::isNotEmpty).toSortedSet()
