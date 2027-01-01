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
    implementationOnly = true,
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
        implementationOnly = true,
    ) { child, owner -> put(child, owner) }
}

/** Visit every retained edge, including links between roots. The returned first
 * parents still describe a shortest path. Only diagnostics need the edge labels. */
fun WinRTMetadataModel.traceProjectionDependencies(
    roots: Set<String>,
    additionalTypeReferences: (WinRTTypeRef) -> Iterable<WinRTTypeRef> = { emptyList() },
    visit: (owner: String, dependency: String, role: String, member: String) -> Unit,
): Map<String, String> = buildMap {
    if (roots.isNotEmpty()) projectionTypeNames(
        WinRTProjectionSurfaceFilter(types = roots).normalized(), additionalTypeReferences, null,
        ProjectionTrace(typesByQualifiedName, visit), implementationOnly = true,
    ) { child, owner -> put(child, owner) }
}

private class ProjectionTrace(
    private val types: Map<String, WinRTTypeDefinition>,
    private val visit: (String, String, String, String) -> Unit,
) {
    val references = linkedSetOf<String>()

    // Drain after each declaration so repeated references to the same type from
    // distinct members stay visible. Preserve the traversal's encounter order.
    fun emit(destination: MutableSet<String>, owner: String, role: String, member: String = "") {
        for (child in references) {
            destination.add(child)
            if (child in types) visit(owner, child, role, member)
        }
        references.clear()
    }
}

/** Human-readable WinMD signature shared by dependency and slot diagnostics. */
fun WinRTMethodDefinition.projectionTraceSignature(): String = buildString {
    append(name)
    if (genericParameterCount != 0) append('`').append(genericParameterCount)
    append(parameters.joinToString(",", "(", ")") { parameter ->
        val direction = when (parameter.direction) {
            WinRTParameterDirection.In -> if (parameter.typeIsByRef) "in ref " else ""
            WinRTParameterDirection.Ref -> "ref "
            WinRTParameterDirection.Out -> "out "
        }
        direction + parameter.typeName
    })
    append("->")
    if (returnTypeIsByRef) append("ref ")
    append(returnTypeName)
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
    trace: ProjectionTrace? = null,
    implementationOnly: Boolean = false,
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
        for (referenced in type.referencedProjectionTypeNames(byName, additionalTypeReferences, uses, trace, implementationOnly)) {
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
    trace: ProjectionTrace? = null,
    implementationOnly: Boolean = false,
): Set<String> = buildSet {
    val refs = trace?.references ?: this
    // Keep raw WinMD attributes in the contract. Attributes consumed solely by the
    // metadata reader need no implementation class. Real signature, activation and
    // explicit root edges remain independent of this decision.
    fun MutableSet<String>.addCustomAttributeRefs(attribute: WinRTCustomAttributeDefinition) {
        if (implementationOnly && attribute.typeName.startsWith("Windows.Foundation.Metadata.") &&
            !WinRTMetadataProjectionAttributeResolver.projectsMetadataAttribute(
                attribute.typeName.substringAfterLast('.').removeSuffix("Attribute"),
            )) return
        addTypeRef(WinRTTypeRef.fromDisplayName(attribute.typeName))
        attribute.fixedArguments.forEach(::addCustomAttributeValueRefs)
        attribute.namedArguments.forEach { argument -> addCustomAttributeValueRefs(argument.value) }
    }

    fun MutableSet<String>.addAttributeRefs(definition: WinRTAttributedDefinition) {
        for (attribute in definition.customAttributes) addCustomAttributeRefs(attribute)
    }

    fun addTypeRefWithAdditionalReferences(type: WinRTTypeRef) {
        refs.addTypeRef(type)
        additionalTypeReferences(type).forEach(refs::addTypeRef)
    }

    fun addTypeNameWithAdditionalReferences(typeName: String) {
        addTypeRefWithAdditionalReferences(WinRTTypeRef.fromDisplayName(typeName))
    }

    fun hierarchy(type: WinRTTypeRef, role: String) {
        if (trace == null) return addTypeRefWithAdditionalReferences(type)
        // A collection's element type is required by its default interface, but
        // the element itself is neither an interface nor a base of the owner.
        type.qualifiedName?.let(refs::add)
        trace.emit(this, qualifiedName, role, if (type.typeArguments.isEmpty()) "" else type.typeName)
        type.typeArguments.forEach(refs::addTypeRef)
        type.elementType?.let(refs::addTypeRef)
        trace.emit(this, qualifiedName, "type-argument", "$role:${type.typeName}")
        additionalTypeReferences(type).forEach(refs::addTypeRef)
        trace.emit(this, qualifiedName, "redirect", type.typeName)
    }
    baseType?.let { hierarchy(it, "base") }
    defaultInterface?.let { hierarchy(it, "default-interface") }
    implementedInterfaces.forEach { implementation ->
        hierarchy(implementation.interfaceType, "interface")
        refs.addAttributeRefs(implementation)
        trace?.emit(this, qualifiedName, "interface-attribute", implementation.interfaceName)
    }
    genericParameters.forEach { parameter ->
        parameter.constraintTypes.forEach(::addTypeRefWithAdditionalReferences)
        trace?.emit(this, qualifiedName, "constraint", parameter.name)
    }
    for (attribute in customAttributes) if (attribute.typeName != STATIC_ATTRIBUTE) {
        refs.addCustomAttributeRefs(attribute)
        trace?.emit(this, qualifiedName, "attribute", attribute.typeName)
    }
    enumMembers.forEach { member ->
        refs.addAttributeRefs(member)
        trace?.emit(this, qualifiedName, "enum-member", member.name)
    }
    fields.forEach { field ->
        refs.addAttributeRefs(field)
        addTypeRefWithAdditionalReferences(field.type)
        addTypeNameWithAdditionalReferences(field.typeName)
        trace?.emit(this, qualifiedName, "field", field.name)
    }
    methods.forEach { method ->
        refs.addAttributeRefs(method)
        addTypeRefWithAdditionalReferences(method.returnType)
        addTypeNameWithAdditionalReferences(method.returnTypeName)
        method.parameters.forEach { parameter ->
            refs.addAttributeRefs(parameter)
            addTypeRefWithAdditionalReferences(parameter.type)
            addTypeNameWithAdditionalReferences(parameter.typeName)
        }
        method.returnParameterAttributes.forEach(refs::addCustomAttributeRefs)
        trace?.emit(this, qualifiedName, "method", method.projectionTraceSignature())
    }
    properties.forEach { property ->
        refs.addAttributeRefs(property)
        addTypeRefWithAdditionalReferences(property.type)
        addTypeNameWithAdditionalReferences(property.typeName)
        trace?.emit(this, qualifiedName, "property", property.name)
    }
    events.forEach { event ->
        refs.addAttributeRefs(event)
        addTypeRefWithAdditionalReferences(event.delegateType)
        addTypeNameWithAdditionalReferences(event.delegateTypeName)
        trace?.emit(this, qualifiedName, "event", event.name)
    }
    forwardedProjectionDependencyTypeNames(typesByQualifiedName).forEach(refs::add)
    trace?.emit(this, qualifiedName, "forwarded")
    activation.activatableFactoryInterface?.let(::addTypeRefWithAdditionalReferences)
    trace?.emit(this, qualifiedName, "activation")
    activation.composableFactoryInterface?.let(::addTypeRefWithAdditionalReferences)
    trace?.emit(this, qualifiedName, "composition")
    for (factory in activation.factories) if (factory.kind != WinRTAttributedFactoryKind.Static) {
        addTypeRefWithAdditionalReferences(factory.interfaceType)
        trace?.emit(this, qualifiedName, "factory", factory.kind.name)
    }

    // Take ordinary edges first, including signatures on a factory that return its own interface.
    // Static attributes and activation edges contribute to closure without demanding a wrapper.
    uses?.ordinary?.addAll(this)
    for (attribute in customAttributes) if (attribute.typeName == STATIC_ATTRIBUTE) refs.addCustomAttributeRefs(attribute)
    for (name in activation.staticInterfaceNames) {
        uses?.factories?.add(name)
        addTypeNameWithAdditionalReferences(name)
    }
    for (factory in activation.factories) if (factory.kind == WinRTAttributedFactoryKind.Static) {
        uses?.factories?.add(factory.interfaceName)
        addTypeRefWithAdditionalReferences(factory.interfaceType)
    }
    trace?.emit(this, qualifiedName, "static-factory")
}

private const val STATIC_ATTRIBUTE = "Windows.Foundation.Metadata.StaticAttribute"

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
