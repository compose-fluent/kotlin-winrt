package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.KModifier
import io.github.composefluent.winrt.compiler.ProjectionMemberId as Member
import io.github.composefluent.winrt.metadata.*

/** Local implementation slicing, never a published contract transformation.
 * CsWinRT code_writers.h separates projected member forwarding from vtable/CCW
 * emission; InteropTypeDiscovery separately roots exposed interface hierarchies.
 * Kotlin/Native's DLL roots require dropping unused forwarding declarations before
 * compilation. Keep ABI plans intact and use one decision for interfaces and overrides.
 */
class NativeInstanceMemberDemand private constructor(
    val omittedMembers: Map<String, Set<String>>,
    private val omittedSurfaces: Set<String>,
    internal val ccwInputTypes: Set<String>,
    private val constructionTypes: Set<String>?,
    private val extensions: Set<Member>,
    private val structMembers: Set<Member>,
    internal val identityOnly: Boolean,
) {
    internal fun retainsFactories(owner: String): Boolean = constructionTypes?.contains(owner) != false
    internal fun retain(owner: String, name: String): Boolean = name !in omittedMembers[owner].orEmpty()
    // Calling an ABI method directly must not also root an optional Kotlin extension.
    internal fun usesExtension(owner: String, name: String): Boolean = Member(owner, "extension:$name") in extensions
    // Struct operators have no MethodDef. Only complete business manifests can omit them.
    internal fun usesStructMember(owner: String, name: String): Boolean =
        constructionTypes == null || Member(owner, "*") in structMembers || Member(owner, name) in structMembers

    internal fun dependencies(model: WinRTMetadataModel, abiOnlyInterfaces: Set<String>): WinRTMetadataModel =
        model.copy(namespaces = model.namespaces.map { namespace ->
            namespace.copy(types = namespace.types.map { type ->
                if (type.qualifiedName in abiOnlyInterfaces) type else dependencyShape(type)
            })
        })

    private fun dependencyShape(type: WinRTTypeDefinition): WinRTTypeDefinition {
        val owner = type.qualifiedName
        if (constructionTypes == null || omittedMembers[owner].isNullOrEmpty() || owner in ccwInputTypes) return type
        // Keep unknown special methods, constructors, factories and static surfaces. Accessors
        // also occur as MethodDefs, so discarding only a PropertyDef would keep the same edge.
        val omittedAccessors = mutableSetOf<String>()
        val properties = type.properties.filter { property ->
            val keep = property.isStatic || retain(owner, property.name.replaceFirstChar(Char::lowercase))
            if (!keep) {
                property.getterMethodName?.let(omittedAccessors::add)
                property.setterMethodName?.let(omittedAccessors::add)
            }
            keep
        }
        val events = type.events.filter { event ->
            val keep = event.isStatic || retain(owner, event.name.replaceFirstChar(Char::lowercase))
            if (!keep) {
                event.addMethodName?.let(omittedAccessors::add)
                event.removeMethodName?.let(omittedAccessors::add)
            }
            keep
        }
        val methods = type.methods.filter { method ->
            when {
                method.isOrdinaryProjectedMethod() -> retain(owner, method.projectedMethodName())
                method.isSpecialName && !method.isStatic -> method.name !in omittedAccessors
                else -> true
            }
        }
        return type.copy(methods = methods, properties = properties, events = events)
    }

    // Forwarding proxy caches only: fast-ABI object-reference caches may be shared
    // with other retained interfaces and must not be removed by this predicate.
    internal fun requiresInstanceSurface(owner: String): Boolean = owner !in omittedSurfaces

    companion object {
        fun create(model: WinRTMetadataModel, members: Set<String>, exposedTypes: Set<String>,
            constructionTypes: Set<String>? = null, staticMembers: Set<String>? = null,
            abiOnlyInterfaces: Set<String> = emptySet()): NativeInstanceMemberDemand =
            create(
                KotlinProjectionPlanner().declarations(model).types.associateBy { it.type.qualifiedName },
                members, exposedTypes, constructionTypes, staticMembers, abiOnlyInterfaces,
            )

        internal fun create(
            byName: Map<String, KotlinTypeProjectionPlan>,
            members: Set<String>,
            exposedTypes: Set<String>,
            constructionTypes: Set<String>?,
            staticMembers: Set<String>?,
            abiOnlyInterfaces: Set<String>,
            identityOnly: Boolean = false,
            producerForType: ProjectionProducerLookup? = null,
        ): NativeInstanceMemberDemand {
            val memberIds = members.map(Member::decode)
            val plans = byName.values
            // Null is the complete-contract/legacy caller mode. Only a complete v4
            // business manifest authorizes removing unreferenced construction bodies.
            val factoryTypes = constructionTypes?.let { roots ->
                val result = mutableSetOf<String>()
                fun keep(name: String) {
                    val canonical = name.substringBefore('<').removeSuffix("?")
                    if (!result.add(canonical)) return
                    byName[canonical]?.type?.baseTypeName?.let(::keep)
                }
                (roots + exposedTypes + memberIds.filter { it.name == "*" }.map { it.owner }).forEach(::keep)
                result
            }
            val families = MemberFamilies()
            val namesByType = mutableMapOf<String, Set<String>>()
            val staticInputs = mutableSetOf<String>()
            val pending = mutableListOf<CcwInputSlot>()
            plans.forEach { plan ->
                val owner = plan.type.qualifiedName
                plan.collectStaticCcwInputs(staticMembers, staticInputs)
                val inputs = if (owner in abiOnlyInterfaces) emptyMap() else plan.instanceCcwInputs()
                if (inputs.isNotEmpty()) pending.addAll(inputs.values)

                val names = linkedSetOf<String>()
                fun alias(primary: String, secondary: String) {
                    names += secondary
                    if (secondary != primary) families.connect(Member(owner, secondary), Member(owner, primary))
                }
                for (method in plan.type.methods) {
                    if (!method.isOrdinaryProjectedMethod()) continue
                    val name = method.projectedMethodName()
                    names += name
                    alias(name, authoringInvokeBridgeName(method))
                    if (inputs.isEmpty() && plan.type.kind != WinRTTypeKind.RuntimeClass) continue
                    val slot = method.abiSlotConstantName(plan.type.methods)
                    inputs[slot]?.member = Member(owner, name)
                    if (plan.type.kind == WinRTTypeKind.RuntimeClass) {
                        val binding = plan.instanceMemberBindings.firstOrNull { it.bindingName == slot } ?: continue
                        val modifiers = plan.methodModifiers(binding.ownerInterfaceQualifiedName, method)
                        alias(name, method.projectedRuntimeClassMethodName(plan, modifiers, producerForType))
                        // Legacy manifests cannot distinguish protected callbacks from an exposed hierarchy.
                        if (constructionTypes == null && KModifier.PROTECTED in modifiers) families.keep(Member(owner, name))
                    }
                }
                for (property in plan.type.properties) {
                    if (property.isStatic) continue
                    val name = property.name.replaceFirstChar(Char::lowercase)
                    if (inputs.isNotEmpty()) {
                        val slot = property.name.uppercase()
                        inputs["${slot}_GETTER_SLOT"]?.member = Member(owner, name)
                        inputs["${slot}_SETTER_SLOT"]?.member = Member(owner, name)
                    }
                    names += name
                }
                for (event in plan.type.events) {
                    if (event.isStatic) continue
                    val name = event.name.replaceFirstChar(Char::lowercase)
                    if (inputs.isNotEmpty()) {
                        val slot = event.name.uppercase()
                        inputs["${slot}_ADD_SLOT"]?.member = Member(owner, name)
                        inputs["${slot}_REMOVE_SLOT"]?.member = Member(owner, name)
                    }
                    names += name
                    alias(name, "add${event.name}")
                    alias(name, "remove${event.name}")
                }
                namesByType[owner] = names
            }
            fun parents(owner: String): List<String> = byName[owner]?.type?.let { type ->
                (listOfNotNull(type.baseTypeName, type.defaultInterfaceName) +
                    type.implementedInterfaces.map { it.interfaceName })
                    .map { it.substringBefore('<').removeSuffix("?") }.distinct()
            }.orEmpty()
            // CsWinRT write_class_members forwards members of each implemented interface.
            // Include inherited surfaces even when metadata does not repeat declarations.
            val surfaces = mutableMapOf<String, Set<String>>()
            fun surface(owner: String, visiting: Set<String> = emptySet()): Set<String> {
                surfaces[owner]?.let { return it }
                check(owner !in visiting) { "Cyclic projection inheritance: $owner" }
                return (namesByType[owner].orEmpty() + parents(owner).flatMap {
                    surface(it, visiting + owner)
                }).also { surfaces[owner] = it }
            }
            val objectMethods = listOf("equals", "hashCode", "toString")
            plans.forEach { plan ->
                val owner = plan.type.qualifiedName
                val members = surface(owner)
                parents(owner).forEach { parent ->
                    surface(parent).forEach { name -> families.connect(Member(owner, name), Member(parent, name)) }
                }
                for (name in objectMethods) {
                    if (name in members) families.keep(Member(owner, name))
                }
            }
            val fullTypes = exposedTypes.toMutableSet()
            memberIds.forEach { edge ->
                if (edge.name == "*") fullTypes += edge.owner else families.keep(edge)
            }
            // The existing generator owns callback and mapped/generic obligations.
            // Preserve their complete member sets rather than duplicating ABI categories.
            plans.forEach { plan ->
                val type = plan.type
                if (type.genericParameterCount != 0 || type.kind !in setOf(WinRTTypeKind.Interface, WinRTTypeKind.RuntimeClass) ||
                    KotlinProjectionSpecializationKind.AttributeClass in plan.specializationKinds ||
                    isRuntimeOwnedMappedTypeName(type.qualifiedName) || plan.readOnlyCollectionBindings.isNotEmpty() ||
                    plan.mutableCollectionBindings.isNotEmpty() ||
                    plan.requiredInterfaceAugmentationDescriptor?.mappedAugmentationMembers.orEmpty().isNotEmpty())
                    fullTypes += type.qualifiedName
                if (constructionTypes == null)
                    fullTypes += type.implementedInterfaces.filter { it.isOverridable || it.isProtected }.map { it.interfaceName }
                // Raw factory calls use the original ABI plan, not a projected static
                // interface. Only an ordinary interface use requires its full surface.
                fullTypes += type.activation.staticInterfaceNames.filterNot(abiOnlyInterfaces::contains)
                fullTypes += type.activation.factories.filter { it.kind == WinRTAttributedFactoryKind.Static }
                    .map { it.interfaceName }.filterNot(abiOnlyInterfaces::contains)
                if (factoryTypes == null || type.qualifiedName in factoryTypes) {
                    fullTypes += type.activation.factories.map { it.interfaceName }.filterNot(abiOnlyInterfaces::contains)
                    type.activation.activatableFactoryInterfaceName?.let(fullTypes::add)
                }
            }
            val seen = mutableSetOf<String>()
            fun keepHierarchy(name: String) {
                val canonical = name.substringBefore('<').removeSuffix("?")
                if (!seen.add(canonical)) return
                surface(canonical).forEach { families.keep(Member(canonical, it)) }
                val type = byName[canonical]?.type ?: return
                type.baseTypeName?.let(::keepHierarchy)
                type.defaultInterfaceName?.let(::keepHierarchy)
                type.implementedInterfaces.forEach { keepHierarchy(it.interfaceName) }
            }
            fullTypes.forEach(::keepHierarchy)
            val ccwInputTypes = mutableSetOf<String>()
            fun requireInput(name: String) {
                if (byName[name]?.type?.kind == WinRTTypeKind.Interface && ccwInputTypes.add(name)) {
                    keepHierarchy(name)
                }
            }

            // A kept CCW can make further input slots reachable. Revisit only
            // those slots. An unrecognized binding must remain conservative.
            staticInputs.forEach(::requireInput)
            do {
                val previous = ccwInputTypes.size
                pending.removeAll { input ->
                    val member = input.member
                    if (member != null && member !in families) return@removeAll false
                    input.types.forEach(::requireInput)
                    true
                }
            } while (ccwInputTypes.size != previous)
            val omitted = surfaces.mapValues { (owner, names) ->
                names.filterTo(sortedSetOf()) { Member(owner, it) !in families }
            }.toSortedMap()
            return NativeInstanceMemberDemand(omitted, surfaces.filter { (owner, names) ->
                names.isNotEmpty() && omitted.getValue(owner).containsAll(names)
            }.keys, ccwInputTypes, factoryTypes, memberIds.filterTo(hashSetOf()) { it.name.startsWith("extension:") },
                memberIds.filterTo(hashSetOf()) { byName[it.owner]?.type?.kind == WinRTTypeKind.Struct }, identityOnly)
        }
    }
}

private class CcwInputSlot {
    val types = mutableListOf<String>()
    var member: Member? = null
}

// Keep only parameter slots which can require a CCW. A binding can take more
// than one projected interface. Resolve its member when visiting declarations.
private fun KotlinTypeProjectionPlan.instanceCcwInputs(): Map<String, CcwInputSlot> {
    if (instanceMemberBindings.isEmpty()) return emptyMap()
    val inputs = mutableMapOf<String, CcwInputSlot>()
    for (binding in instanceMemberBindings) {
        binding.parameterBindings.forEachProjectedInterface { input ->
            inputs.getOrPut(binding.bindingName, ::CcwInputSlot).types += input
        }
    }
    return inputs
}

private fun KotlinTypeProjectionPlan.collectStaticCcwInputs(demand: Set<String>?, inputs: MutableSet<String>) {
    // Avoid merging static declarations for owners without interface parameters.
    var namesBySlot: Map<String, Array<String>>? = null
    for (binding in staticMemberBindings) {
        binding.parameterBindings.forEachProjectedInterface { input ->
            val slots = namesBySlot ?: staticInputMembers(this).also { namesBySlot = it }
            val names = slots[binding.bindingName]
            if (names == null || retainsNativeStaticMember(demand, type.qualifiedName, *names)) inputs += input
        }
    }
}

private fun staticInputMembers(plan: KotlinTypeProjectionPlan): Map<String, Array<String>> {
    val names = mutableMapOf<String, Array<String>>()
    mergedStaticMethods(plan, plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedStaticMethod))
        .forEach { method ->
            names[staticMethodBindingName(plan, method)] = arrayOf(method.projectedMethodName())
        }
    mergedStaticProperties(plan, plan.type.properties.filter { it.isStatic }).forEach { property ->
        for (accessor in listOf("GETTER", "SETTER")) {
            names["STATIC_${property.name.uppercase()}_${accessor}_SLOT"] =
                arrayOf(property.name.replaceFirstChar(Char::lowercase))
        }
    }
    (plan.type.events.filter { it.isStatic } + plan.staticInterfaceNames
        .mapNotNull(plan.typesByQualifiedName::get).flatMap { it.events }).forEach { event ->
        for (accessor in listOf("ADD", "REMOVE")) {
            names["STATIC_${event.name.uppercase()}_${accessor}_SLOT"] =
                arrayOf(event.name.replaceFirstChar(Char::lowercase), "add${event.name}", "remove${event.name}")
        }
    }
    return names
}

/** Overrides, aliases and accessors form undirected equivalence classes.
 * Linking their representatives propagates demand even when a later CCW adds a root. */
internal class MemberFamilies {
    private val parent = HashMap<Member, Member>()
    private val required = HashSet<Member>()

    private fun root(member: Member): Member {
        var current = member
        while (true) {
            val next = parent[current] ?: return current
            val ancestor = parent[next] ?: return next
            parent[current] = ancestor
            current = ancestor
        }
    }

    fun connect(member: Member, target: Member) {
        if (member == target) return
        val from = root(member)
        val to = root(target)
        if (from == to) return
        parent[from] = to
        if (required.remove(from)) required.add(to)
    }

    fun keep(member: Member) { required.add(root(member)) }
    operator fun contains(member: Member): Boolean = root(member) in required
}

internal fun retainsNativeStaticMember(demand: Set<String>?, owner: String, vararg names: String): Boolean =
    demand == null || "$owner\t*" in demand || names.any { "$owner\t$it" in demand }
