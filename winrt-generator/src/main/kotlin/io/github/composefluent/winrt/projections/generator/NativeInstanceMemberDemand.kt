package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.TypeSpec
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
) {
    internal fun retainsFactories(owner: String): Boolean = constructionTypes?.contains(owner) != false
    internal fun retain(owner: String, name: String): Boolean = name !in omittedMembers[owner].orEmpty()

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

    internal fun apply(type: TypeSpec, plan: KotlinTypeProjectionPlan): TypeSpec {
        val omitted = omittedMembers[plan.type.qualifiedName].orEmpty()
        fun prune(type: TypeSpec): TypeSpec = type.toBuilder().apply {
            funSpecs.removeAll { !it.isConstructor && it.name in omitted }
            propertySpecs.removeAll { it.name in omitted }
            // Metadata/factory objects contain ABI slots and static entry points, not
            // instance dispatch. Only the RCW nested class shares this member surface.
            typeSpecs.replaceAll { if (it.name == "NativeProjection") prune(it) else it }
        }.build()
        return prune(type)
    }

    companion object {
        fun create(model: WinRTMetadataModel, members: Set<String>, exposedTypes: Set<String>,
            constructionTypes: Set<String>? = null, staticMembers: Set<String>? = null,
            abiOnlyInterfaces: Set<String> = emptySet()): NativeInstanceMemberDemand =
            create(KotlinProjectionPlanner().plan(model), members, exposedTypes, constructionTypes, staticMembers, abiOnlyInterfaces)

        internal fun create(plans: List<KotlinTypeProjectionPlan>, members: Set<String>, exposedTypes: Set<String>,
            constructionTypes: Set<String>?, staticMembers: Set<String>?,
            abiOnlyInterfaces: Set<String>): NativeInstanceMemberDemand {
            val memberIds = members.map(Member::decode)
            val byName = plans.associateBy { it.type.qualifiedName }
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
            val bindingMembers = mutableMapOf<Member, String>()
            val staticBindingMembers = mutableMapOf<Member, Set<String>>()
            plans.forEach { plan ->
                val owner = plan.type.qualifiedName
                mergedStaticMethods(plan, plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedStaticMethod))
                    .forEach { method ->
                        staticBindingMembers[Member(owner, staticMethodBindingName(plan, method))] = setOf(method.projectedMethodName())
                    }
                mergedStaticProperties(plan, plan.type.properties.filter { it.isStatic }).forEach { property ->
                    for (accessor in listOf("GETTER", "SETTER")) {
                        staticBindingMembers[Member(owner, "STATIC_${property.name.uppercase()}_${accessor}_SLOT")] =
                            setOf(property.name.replaceFirstChar(Char::lowercase))
                    }
                }
                (plan.type.events.filter { it.isStatic } + plan.staticInterfaceNames
                    .mapNotNull(plan.typesByQualifiedName::get).flatMap { it.events }).forEach { event ->
                    for (accessor in listOf("ADD", "REMOVE")) {
                        staticBindingMembers[Member(owner, "STATIC_${event.name.uppercase()}_${accessor}_SLOT")] =
                            setOf(event.name.replaceFirstChar(Char::lowercase), "add${event.name}", "remove${event.name}")
                    }
                }
                val names = linkedSetOf<String>()
                fun alias(primary: String, secondary: String) {
                    names += secondary
                    if (secondary != primary) families.connect(Member(owner, secondary), Member(owner, primary))
                }
                for (method in plan.type.methods) {
                    if (!method.isOrdinaryProjectedMethod()) continue
                    val name = method.projectedMethodName()
                    val slot = method.abiSlotConstantName(plan.type.methods)
                    bindingMembers[Member(owner, slot)] = name
                    names += name
                    alias(name, authoringInvokeBridgeName(method))
                    if (plan.type.kind == WinRTTypeKind.RuntimeClass) {
                        val binding = plan.instanceMemberBindings.firstOrNull { it.bindingName == slot } ?: continue
                        val modifiers = runtimeClassMemberModifiers(plan, binding)
                        alias(name, method.projectedRuntimeClassMethodName(plan, modifiers))
                        // Legacy manifests cannot distinguish protected callbacks from an exposed hierarchy.
                        if (constructionTypes == null && KModifier.PROTECTED in modifiers) families.keep(Member(owner, name))
                    }
                }
                for (property in plan.type.properties) {
                    if (property.isStatic) continue
                    val name = property.name.replaceFirstChar(Char::lowercase)
                    val slot = property.name.uppercase()
                    bindingMembers[Member(owner, "${slot}_GETTER_SLOT")] = name
                    bindingMembers[Member(owner, "${slot}_SETTER_SLOT")] = name
                    names += name
                }
                for (event in plan.type.events) {
                    if (event.isStatic) continue
                    val name = event.name.replaceFirstChar(Char::lowercase)
                    val slot = event.name.uppercase()
                    bindingMembers[Member(owner, "${slot}_ADD_SLOT")] = name
                    bindingMembers[Member(owner, "${slot}_REMOVE_SLOT")] = name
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
            // CsWinRT InteropTypeDiscovery recursively discovers dependencies of exposed
            // implementations. A newly required CCW keeps its full ABI surface, whose
            // parameters can require further CCWs; converge before emitting any bodies.
            do {
                val discovered = plans.projectedInterfaceCcwInputPlans(retainStaticBinding = { plan, binding ->
                    val owner = plan.type.qualifiedName
                    val name = staticBindingMembers[Member(owner, binding.bindingName)]
                    // Unknown bindings remain conservative. Known static members use
                    // exactly the same family/wildcard demand as their emitted body.
                    name == null || retainsNativeStaticMember(staticMembers, owner, *name.toTypedArray())
                }) { plan, binding ->
                    val owner = plan.type.qualifiedName
                    val name = bindingMembers[Member(owner, binding.bindingName)]
                    owner !in abiOnlyInterfaces && (name == null || Member(owner, name) in families)
                }.map { it.type.qualifiedName }.filter { it !in ccwInputTypes }
                ccwInputTypes += discovered
                discovered.forEach(::keepHierarchy)
            } while (discovered.isNotEmpty())
            val omitted = surfaces.mapValues { (owner, names) ->
                names.filterTo(sortedSetOf()) { Member(owner, it) !in families }
            }.toSortedMap()
            return NativeInstanceMemberDemand(omitted, surfaces.filter { (owner, names) ->
                names.isNotEmpty() && omitted.getValue(owner).containsAll(names)
            }.keys, ccwInputTypes, factoryTypes)
        }
    }
}

/** Overrides, aliases and accessors form undirected equivalence classes.
 * Linking their representatives propagates demand even when a later CCW adds a root. */
private class MemberFamilies {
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
