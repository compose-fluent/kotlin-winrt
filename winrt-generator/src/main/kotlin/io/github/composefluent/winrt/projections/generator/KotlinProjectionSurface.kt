package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryKind
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.isRemoved

// A runtime class can explicitly remove a static member still present on its factory interface.
internal class KotlinProjectionRemovals(
    val slots: Map<Int, KotlinProjectionInstanceMemberBinding> = emptyMap(),
    val methods: Set<StaticMethodSignature> = emptySet(),
    val properties: Set<String> = emptySet(),
    val events: Set<String> = emptySet(),
)

internal fun WinRTTypeDefinition.removedStatics() = KotlinProjectionRemovals(
    methods = methods.filter { it.isStatic && it.isRemoved }.mapTo(hashSetOf(), ::StaticMethodSignature),
    properties = properties.filter { it.isStatic && it.isRemoved }.mapTo(hashSetOf()) { it.name },
    events = events.filter { it.isStatic && it.isRemoved }.mapTo(hashSetOf()) { it.name },
)

/** Filter only the language surface. Slot and Fast ABI planning must still use the input model. */
internal fun WinRTMetadataModel.projectedSurface(): WinRTMetadataModel {
    val definitions = typesByQualifiedName
    val removed = definitions.values.filter { it.isRemoved }.mapTo(hashSetOf()) { it.qualifiedName }
    val changed = mutableMapOf<String, WinRTTypeDefinition>()
    for (type in definitions.values) {
        val activation = type.withoutRemovedFactories(removed)
        val methods = type.methods
        val properties = type.properties
        val events = type.events
        val enums = type.enumMembers
        if (activation === type.activation && methods.none { it.isRemoved } && properties.none { it.isRemoved } &&
            events.none { it.isRemoved } && enums.none { it.isRemoved }) continue
        val accessors = methods.filter { it.isSpecialName && it.isRemoved }.mapTo(hashSetOf()) { it.name }
        changed[type.qualifiedName] = type.copy(
            activation = activation,
            methods = methods.filterNot { it.isRemoved },
            properties = properties.filterNot {
                it.isRemoved || it.getterMethodName in accessors || it.setterMethodName in accessors
            },
            events = events.filterNot {
                it.isRemoved || it.addMethodName in accessors || it.removeMethodName in accessors
            },
            enumMembers = enums.filterNot { it.isRemoved },
        )
    }
    if (removed.isEmpty() && changed.isEmpty()) return this

    // Runtime classes can repeat the same members as their ABI interfaces. A removed slot
    // cannot supply a binding for a surviving duplicate MethodDef on the class.
    for (type in definitions.values) {
        if (type.kind != WinRTTypeKind.RuntimeClass) continue
        val owners = (listOfNotNull(type.defaultInterfaceName) + type.implementedInterfaces.map { it.interfaceName } +
            type.activation.staticInterfaceNames).mapNotNull { definitions[it.substringBefore('<')] }
        if (owners.none { it.qualifiedName in changed || it.isRemoved }) continue
        val current = changed[type.qualifiedName] ?: type
        fun unavailable(static: Boolean, matches: (WinRTTypeDefinition) -> Boolean): Boolean {
            val candidates = owners.filter { (it.qualifiedName in type.activation.staticInterfaceNames) == static }
            return candidates.any(matches) && candidates.none {
                !(static && it.isRemoved) && matches(changed[it.qualifiedName] ?: it)
            }
        }
        changed[type.qualifiedName] = current.copy(
            methods = current.methods.filterNot { method ->
                unavailable(method.isStatic) { it.methods.any(method::matchesMethodSignature) }
            },
            properties = current.properties.filterNot { property ->
                unavailable(property.isStatic) { it.properties.any { p -> p.name == property.name } }
            },
            events = current.events.filterNot { event ->
                unavailable(event.isStatic) { it.events.any { e -> e.name == event.name } }
            },
        )
    }

    // Keep the transitive signature closure, including bases and nested generic arguments.
    // A removed type referenced only by other removed types must not become a root.
    if (removed.isNotEmpty()) {
        val pending = ArrayDeque(definitions.keys.filterNot(removed::contains))
        while (pending.isNotEmpty() && removed.isNotEmpty()) {
            val name = pending.removeFirst()
            val type = changed[name] ?: definitions.getValue(name)
            fun retain(ref: WinRTTypeRef) {
                ref.qualifiedName?.let {
                    val qualified = if ('.' in it || type.namespace.isEmpty()) it else "${type.namespace}.$it"
                    if (removed.remove(qualified)) pending.addLast(qualified)
                }
                ref.elementType?.let(::retain)
                ref.typeArguments.forEach(::retain)
            }
            type.baseType?.let(::retain)
            type.defaultInterface?.let(::retain)
            type.implementedInterfaces.forEach { retain(it.interfaceType) }
            type.fields.forEach { retain(it.type) }
            type.properties.forEach { retain(it.type) }
            type.events.forEach { retain(it.delegateType) }
            type.methods.forEach { method ->
                retain(method.returnType)
                method.parameters.forEach { retain(it.type) }
            }
        }
    }
    return copy(namespaces = namespaces.map { ns ->
        ns.copy(types = ns.types.mapNotNull { type ->
            if (type.qualifiedName in removed) null else changed[type.qualifiedName] ?: type
        })
    }).normalized()
}

private fun WinRTTypeDefinition.withoutRemovedFactories(removed: Set<String>): WinRTActivationShape = with(activation) {
    if (removed.isEmpty() || (activatableFactoryInterfaceName !in removed && composableFactoryInterfaceName !in removed &&
            staticInterfaceNames.none(removed::contains) && factories.none { it.interfaceName in removed })) return@with this
    val kept = factories.filterNot { it.interfaceName in removed }
    fun replacement(name: String?, kind: WinRTAttributedFactoryKind): String? =
        if (name !in removed) name else kept.firstOrNull { it.kind == kind }?.interfaceName
    val factory = replacement(activatableFactoryInterfaceName, WinRTAttributedFactoryKind.Activatable)
    // An independent Activatable(UInt32[, Type]) survives removal of a typed factory.
    val hasDefault = customAttributes.any {
        it.typeName == "Windows.Foundation.Metadata.ActivatableAttribute" &&
            it.fixedArguments.firstOrNull() is WinRTCustomAttributeValue.IntegralValue
    }
    copy(
        isActivatable = isActivatable && (activatableFactoryInterfaceName == null || factory != null || hasDefault),
        activatableFactoryInterfaceName = factory,
        composableFactoryInterfaceName = replacement(composableFactoryInterfaceName, WinRTAttributedFactoryKind.Composable),
        staticInterfaceNames = staticInterfaceNames.filterNot(removed::contains),
        factories = kept,
    )
}
