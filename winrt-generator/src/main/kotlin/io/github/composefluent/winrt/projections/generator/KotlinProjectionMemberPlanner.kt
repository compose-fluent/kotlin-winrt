package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTAbiMarshalerPlanDescriptor
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTProjectedAttributeDescriptor
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTSignatureWriterDescriptor
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.WinRTVtableLayout
import io.github.composefluent.winrt.metadata.metadataParameterCategoryFor
import io.github.composefluent.winrt.metadata.projectedAttributes
import io.github.composefluent.winrt.metadata.projectedPropertyTypeName

// Keep the projected name and its source row together for both consumers and CCWs.
internal fun WinRTTypeDefinition.forEachLocalSlot(
    visit: (constant: String, row: Int?, name: String?, method: WinRTMethodDefinition?) -> Unit,
) {
    for (method in methods) {
        if (method.isOrdinaryProjectedMethod()) {
            visit(method.abiSlotConstantName(methods), method.methodRowId, method.name, method)
        }
    }
    for (property in properties) {
        if (property.isStatic) continue
        if (property.hasNativeProjectionGetterAccessor()) {
            visit("${property.name.uppercase()}_GETTER_SLOT", property.getterMethodRowId, property.getterMethodName, null)
        }
        if (property.hasNativeProjectionSetterAccessor()) {
            visit("${property.name.uppercase()}_SETTER_SLOT", property.setterMethodRowId, property.setterMethodName, null)
        }
    }
    for (event in events) {
        if (event.isStatic) continue
        if (event.hasNativeProjectionAddAccessor()) {
            visit("${event.name.uppercase()}_ADD_SLOT", event.addMethodRowId, event.addMethodName, null)
        }
        if (event.hasNativeProjectionRemoveAccessor()) {
            visit("${event.name.uppercase()}_REMOVE_SLOT", event.removeMethodRowId, event.removeMethodName, null)
        }
    }
}

// A synthetic order is useful for consuming an in-memory model, but a published
// COM vtable requires explicit MethodDef rows for every local member.
internal fun KotlinTypeProjectionPlan.authoredSlotOrder(): Map<String, Int?> = buildMap {
    for (binding in abiSlotBindings) put(binding.constantName, binding.slot)
    type.forEachLocalSlot { constant, row, _, _ ->
        if (row == null || constant !in this) put(constant, null)
    }
}

internal class StaticMethodSignature(private val method: WinRTMethodDefinition) {
    override fun hashCode(): Int = 31 * method.name.hashCode() + method.parameters.size

    override fun equals(other: Any?): Boolean =
        other is StaticMethodSignature && method.matchesMethodSignature(other.method)
}

internal fun KotlinTypeProjectionPlan.indexStaticMethods(): Map<StaticMethodSignature, KotlinProjectionStaticMemberBinding> {
    if (staticMemberBindings.isEmpty()) return emptyMap()
    val byOwner = staticMemberBindings.filter { it.signatureDescriptor != null }.groupBy { it.slotInterfaceQualifiedName }
    return buildMap {
        for ((owner, bindings) in byOwner) {
            val methods = typesByQualifiedName[owner]?.methods ?: continue
            val slots = bindings.associateBy { it.slotConstantName }
            for (method in methods) {
                if (!method.isProjectedCallableMethod()) continue
                val binding = slots[method.abiSlotConstantName(methods)] ?: continue
                putIfAbsent(StaticMethodSignature(method), binding)
            }
        }
    }
}

internal fun KotlinTypeProjectionPlan.staticMethodBinding(method: WinRTMethodDefinition): KotlinProjectionStaticMemberBinding? =
    staticMethods[StaticMethodSignature(method)]

/** Resolves the instance and static surfaces of one declaration against its WinMD interfaces. */
internal class KotlinProjectionMemberPlanner(
    private val type: WinRTTypeDefinition,
    private val abiTypes: KotlinProjectionAbiTypes,
    private val semanticHelpers: WinRTMetadataSemanticHelpers,
    private val slotCache: MutableMap<String, List<KotlinProjectionAbiSlotBinding>>,
    private val abiDefinitions: Map<String, WinRTTypeDefinition>,
    private val abiHelpers: WinRTMetadataSemanticHelpers,
) {
    private val typesByQualifiedName = abiTypes.typesByQualifiedName
    private val instances = linkedMapOf<String, KotlinProjectionInstanceMemberBinding>()
    private val statics = linkedMapOf<String, KotlinProjectionStaticMemberBinding>()
    val instanceBindings get() = instances.values.toList()
    val staticBindings get() = statics.values.toList()
    val abiSlotBindings = slots(type)
    val augmentation = semanticHelpers.requiredInterfaceAugmentationDescriptor(type)
    private val referenceNames = InterfaceReferenceNames(augmentation.requiredInterfaceNames)
    private val staticNames = type.activation.staticInterfaceNames.takeIf { it.isNotEmpty() }
        ?.let { InterfaceReferenceNames(it, InterfaceReferenceNames.Scope.Static) }
    val readOnlyCollections = mutableListOf<KotlinProjectionReadOnlyCollectionBinding>()
    val mutableCollections = mutableListOf<KotlinProjectionMutableCollectionBinding>()

    private val instanceOwners = buildList {
        if (type.kind == WinRTTypeKind.Interface) add(type.qualifiedName)
        else type.defaultInterfaceName?.let(::add)
        for (implemented in type.implementedInterfaces) if (!implemented.isDefault) add(implemented.interfaceName)
    }

    init {
        if (type.methods.isNotEmpty() || type.properties.isNotEmpty() || type.events.isNotEmpty()) {
            val sites = declaringInterfaces(instanceOwners)
            for (method in type.methods) if (method.isOrdinaryProjectedMethod()) bindMethod(sites, method)
            for (property in type.properties) if (!property.isStatic) bindProperty(sites, property)
            for (event in type.events) if (!event.isStatic) bindEvent(sites, event)
        }
        if (type.kind == WinRTTypeKind.RuntimeClass && type.activation.staticInterfaceNames.isNotEmpty()) {
            bindStaticInterfaces(type.activation.staticInterfaceNames.distinct())
        }
        bindCollections()
    }

    // The primary interface supplies the pointer and wins duplicate collection shapes.
    // Required interfaces also cover contracts supplied by secondary owners or another SDK.
    private fun bindCollections() {
        if (instanceOwners.isEmpty()) return
        val default = type.defaultInterfaceName.takeIf { type.kind == WinRTTypeKind.RuntimeClass }

        val shapes = hashSetOf<Pair<Enum<*>, List<String>>>()
        forEachInterface(instanceOwners, augmentation.requiredInterfaceNames) { owner, name, namespace, raw, definition, _ ->
            val mapping = mappedTypeByAbiName(raw) ?: return@forEachInterface
            val kind = mapping.mutableCollectionKind ?: mapping.readOnlyCollectionKind ?: return@forEachInterface
            val bindable = mapping.isBindableCollectionMapping()
            val arguments = when {
                '<' in name && name.endsWith('>') ->
                    splitGenericArguments(name.substringAfter('<').substringBeforeLast('>')).map {
                        abiTypes.classify(it, namespace)
                    }
                bindable -> listOf(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Object, "Any?", "System.Object"))
                (definition?.genericParameterCount ?: 0) > 0 -> return@forEachInterface
                else -> emptyList()
            }
            if (!shapes.add(kind to arguments.map { it.resolvedTypeName })) return@forEachInterface
            mapping.requireCollectionArguments(arguments, owner, "owner")
            val cache = if (bindable) "_inner" else referenceNames.property(name, default)
            val suffix = owner.substringAfterLast('.').filter(Char::isLetterOrDigit).replaceFirstChar(Char::lowercase)
            val property = "__${suffix}${kind.name}Collection"
            val element = arguments.singleOrNull()
            val key = if (element == null) arguments.first() else null
            val value = arguments.getOrNull(1)
            mapping.mutableCollectionKind?.let {
                mutableCollections += KotlinProjectionMutableCollectionBinding(it, owner, cache, raw, property, element, key, value)
            }
            mapping.readOnlyCollectionKind?.let {
                readOnlyCollections += KotlinProjectionReadOnlyCollectionBinding(it, owner, cache, raw, property, element, key, value)
            }
        }
        val vectors = readOnlyCollections.filter { it.kind == KotlinProjectionReadOnlyCollectionKind.VectorView }
        readOnlyCollections.removeAll { binding ->
            binding.isRedundantReadOnlyCollectionBinding(mutableCollections) ||
                (binding.kind == KotlinProjectionReadOnlyCollectionKind.Iterable &&
                    vectors.any { it.elementBinding?.resolvedTypeName == binding.elementBinding?.resolvedTypeName })
        }
    }

    private fun bindStaticInterfaces(names: List<String>) {
        val declarations = names.mapNotNull(typesByQualifiedName::get)
        val sites = declaringInterfaces(names)
        val counts = mutableMapOf<String, Int>()
        for (owner in declarations) {
            for (method in owner.methods) {
                if (method.isProjectedCallableMethod()) counts[method.name] = (counts[method.name] ?: 0) + 1
            }
        }
        // Row IDs and synthetic ordinals are local to a metadata file or interface.
        // Disambiguate Kotlin constants only. The declaring interface keeps its ABI slot.
        val claimed = hashMapOf<String, WinRTMethodDefinition>()
        for (owner in declarations) {
            for (method in owner.methods) {
                if (!method.isProjectedCallableMethod()) continue
                val base = method.staticBindingSlotConstantName(owner.methods, counts)
                var name = base
                var suffix = 2
                while (true) {
                    val previous = claimed.putIfAbsent(name, method) ?: break
                    if (previous.matchesMethodSignature(method)) break
                    name = "${base.removeSuffix("_SLOT")}_${suffix++}_SLOT"
                }
                bindMethod(sites, method.copy(isStatic = true), owner, name)
            }
        }
        for (owner in declarations) {
            for (property in owner.properties) bindProperty(sites, property.copy(isStatic = true), owner)
        }
        for (owner in declarations) {
            for (event in owner.events) bindEvent(sites, event, owner)
        }
    }

    // The interface that supplies the pointer can differ from the one declaring the slot.
    // Keep the open declaration for the ABI and the closed members for signature matching.
    private class DeclaringInterface(
        val owner: String,
        val slotInterfaceName: String,
        val declaration: WinRTTypeDefinition?,
        val arguments: List<WinRTTypeRef>,
    ) {
        val members = declaration?.substituteInterfaceMembers(arguments)
        val attributes = declaration?.projectedAttributes().orEmpty().filter(WinRTProjectedAttributeDescriptor::isPlatformAttribute)
    }

    // Preserve the first pointer owner. A closed instance can be shared by many paths,
    // while a recursive base may reappear with ever-growing generic arguments.
    private fun forEachInterface(
        owners: List<String>,
        required: List<String> = emptyList(),
        consume: (owner: String, name: String, namespace: String, raw: String,
            definition: WinRTTypeDefinition?, arguments: List<WinRTTypeRef>) -> Unit,
    ) {
        val seen = hashSetOf<String>()
        val path = hashSetOf<String>()
        fun visit(owner: String, name: String, namespace: String) {
            val baseName = name.substringBefore('<').removeSuffix("?")
            val raw = resolveProjectionTypeName(baseName, namespace, typesByQualifiedName)
            val key = if (raw == baseName) name else raw + name.removePrefix(baseName)
            if (raw in path || !seen.add(key)) return
            val definition = typesByQualifiedName[name] ?: typesByQualifiedName[raw]
            val arguments = genericArgumentTypeRefs(name)
            consume(owner, name, namespace, raw, definition, arguments)
            if (definition?.kind != WinRTTypeKind.Interface || definition.implementedInterfaces.isEmpty()) return
            path.add(raw)
            for (base in definition.implementedInterfaces) visit(owner, base.substitutedName(arguments), definition.namespace)
            path.remove(raw)
        }
        for ((index, owner) in owners.withIndex()) {
            visit(owner, owner, owner.substringBefore('<').substringBeforeLast('.', type.namespace))
            if (index == 0) for (name in required) {
                visit(owner, name, name.substringBefore('<').substringBeforeLast('.', type.namespace))
            }
        }
    }

    private fun declaringInterfaces(owners: List<String>): List<DeclaringInterface> = buildList {
        forEachInterface(owners) { owner, _, _, _, definition, arguments ->
            if (definition?.kind == WinRTTypeKind.Interface) {
                add(DeclaringInterface(owner, definition.qualifiedName, definition, arguments))
            }
        }
    }

    private fun bindMethod(
        sites: List<DeclaringInterface>,
        method: WinRTMethodDefinition,
        staticOwner: WinRTTypeDefinition? = null,
        staticSlotName: String? = null,
    ) {
        for (site in sites) {
            val target = site.members ?: continue
            if (staticOwner != null && target.qualifiedName != staticOwner.qualifiedName) continue
            val match = target.methods.firstOrNull {
                (staticOwner != null || it.isStatic == method.isStatic) && it.matchesMethodSignature(method)
            }
            if (staticOwner == null && match == null) continue
            val signature = semanticHelpers.signatureWriterDescriptor(method)
            val name = staticSlotName ?: method.abiSlotConstantName(type.methods)
            val parameters = if (staticOwner == null) method.parameters.map {
                KotlinProjectionAbiParameterBinding(it.name, classify(it.typeName), metadataParameterCategoryFor(it))
            } else signature.parameters.map {
                KotlinProjectionAbiParameterBinding(it.escapedName, classify(it.projectionTypeName), it.category)
            }
            bind(
                site = site,
                static = staticOwner != null,
                slot = match?.abiSlotConstantName(target.methods) ?: method.abiSlotConstantName((staticOwner ?: type).methods),
                result = classify(if (staticOwner == null) method.returnTypeName else signature.projectionReturnTypeName),
                parameters = parameters,
                noException = semanticHelpers.isNoException(match ?: method),
                name = name,
                signature = signature,
                marshaler = semanticHelpers.abiMarshalerPlanDescriptor(method),
            )
            return
        }
    }

    private fun bindProperty(
        sites: List<DeclaringInterface>,
        property: WinRTPropertyDefinition,
        staticOwner: WinRTTypeDefinition? = null,
    ) {
        val propertyType = property.projectedPropertyTypeName((staticOwner ?: type).qualifiedName, typesByQualifiedName)
        fun accessor(getter: Boolean) {
            for (site in sites) {
                val target = site.members ?: continue
                if (staticOwner != null && target.qualifiedName != staticOwner.qualifiedName) continue
                val match = target.properties.firstOrNull {
                    it.isStatic == property.isStatic && it.name == property.name && it.typeName == property.typeName &&
                        (if (getter) it.hasNativeProjectionGetterAccessor() else it.hasNativeProjectionSetterAccessor())
                }
                if (staticOwner == null && match == null) continue
                val value = classify(propertyType)
                bind(
                    site = site,
                    static = staticOwner != null,
                    slot = property.name.uppercase() + if (getter) "_GETTER_SLOT" else "_SETTER_SLOT",
                    result = if (getter) value else unitType(),
                    parameters = if (getter) emptyList() else listOf(KotlinProjectionAbiParameterBinding("value", value)),
                    noException = semanticHelpers.isNoException(match ?: property),
                )
                return
            }
        }
        if (property.hasNativeProjectionGetterAccessor()) accessor(true)
        if (property.hasNativeProjectionSetterAccessor()) accessor(false)
    }

    private fun bindEvent(
        sites: List<DeclaringInterface>,
        event: WinRTEventDefinition,
        staticOwner: WinRTTypeDefinition? = null,
    ) {
        fun accessor(add: Boolean) {
            val declared = sites.firstOrNull { site ->
                (staticOwner == null || site.slotInterfaceName == staticOwner.qualifiedName) &&
                    site.members?.events?.any {
                        it.name == event.name && (staticOwner == null || it.delegateTypeName == event.delegateTypeName) &&
                            (if (add) it.hasNativeProjectionAddAccessor() else it.hasNativeProjectionRemoveAccessor())
                    } == true
            }
            val site = declared ?: (if (staticOwner == null) mappedEvent(event) else null) ?: return
            val token = classify("Windows.Foundation.EventRegistrationToken")
            val parameter = if (add) KotlinProjectionAbiParameterBinding("handler", classify(event.delegateTypeName))
                else KotlinProjectionAbiParameterBinding("token", token)
            bind(
                site = site,
                static = staticOwner != null,
                slot = event.name.uppercase() + if (add) "_ADD_SLOT" else "_REMOVE_SLOT",
                result = if (add) token else unitType(),
                parameters = listOf(parameter),
                noException = !add,
                event = true,
                mapped = declared == null,
            )
        }
        if (event.hasNativeProjectionAddAccessor()) accessor(true)
        if (event.hasNativeProjectionRemoveAccessor()) accessor(false)
    }

    // Mapped observable collections can lack an explicit event declaration in the selected model.
    private fun mappedEvent(event: WinRTEventDefinition): DeclaringInterface? {
        val candidates = when (event.name) {
            "VectorChanged" -> listOf(
                "Windows.Foundation.Collections.IObservableVector",
                "Microsoft.UI.Xaml.Interop.IBindableObservableVector",
                "Windows.UI.Xaml.Interop.IBindableObservableVector",
            )
            "MapChanged" -> listOf("Windows.Foundation.Collections.IObservableMap")
            else -> return null
        }
        for (owner in instanceOwners) {
            val ref = WinRTTypeRef.fromDisplayName(owner).normalized()
            val raw = ref.qualifiedName ?: ref.typeName.substringBefore('<').removeSuffix("?")
            if (raw in candidates) {
                val type = typesByQualifiedName[raw] ?: typesByQualifiedName[owner]
                return DeclaringInterface(owner, raw, type, genericArgumentTypeRefs(owner))
            }
        }
        return null
    }

    private fun bind(
        site: DeclaringInterface,
        static: Boolean,
        slot: String,
        result: KotlinProjectionAbiTypeBinding,
        parameters: List<KotlinProjectionAbiParameterBinding>,
        noException: Boolean,
        name: String = slot,
        signature: WinRTSignatureWriterDescriptor? = null,
        marshaler: WinRTAbiMarshalerPlanDescriptor? = null,
        event: Boolean = false,
        mapped: Boolean = false,
    ) {
        val namespace = site.declaration?.namespace.orEmpty()
        val index = site.declaration?.let { slots(it).firstOrNull { entry -> entry.constantName == slot }?.slot }
        val returnType = instantiateAbiTypeBinding(result, site.arguments, namespace)
        val args = if (site.arguments.isEmpty()) parameters else parameters.map { parameter ->
            val binding = instantiateAbiTypeBinding(parameter.typeBinding, site.arguments, namespace)
            if (binding === parameter.typeBinding) parameter else parameter.copy(typeBinding = binding)
        }
        if (static) {
            val key = "STATIC_$name"
            val accessor = checkNotNull(staticNames).accessor(site.owner)
            statics.putIfAbsent(key, KotlinProjectionStaticMemberBinding(
                bindingName = key,
                ownerInterfaceQualifiedName = site.owner,
                ownerAccessorName = accessor,
                ownerCachePropertyName = "_$accessor",
                slotInterfaceQualifiedName = site.slotInterfaceName,
                slotConstantName = slot,
                slot = index,
                returnBinding = returnType,
                parameterBindings = args,
                signatureDescriptor = signature,
                marshalerPlanDescriptor = marshaler,
                projectedAttributes = site.attributes,
                suppressHResultCheck = noException,
            ))
        } else {
            val defaultInterface = if (event && '<' in site.owner) null else instanceOwners.firstOrNull()
            val cache = if (mapped) referenceNames.property(site.owner, null)
                else fastAbiOwnerCachePropertyName(site.slotInterfaceName, defaultInterface)
            instances.putIfAbsent(name, KotlinProjectionInstanceMemberBinding(
                bindingName = name,
                ownerInterfaceQualifiedName = site.owner,
                ownerCachePropertyName = cache,
                slotInterfaceQualifiedName = site.slotInterfaceName,
                slotConstantName = slot,
                slot = index,
                returnBinding = returnType,
                parameterBindings = args,
                signatureDescriptor = signature,
                marshalerPlanDescriptor = marshaler,
                projectedAttributes = site.attributes,
                suppressHResultCheck = noException,
            ))
        }
    }

    private fun classify(name: String) = abiTypes.classify(name, type.namespace)

    private fun unitType() = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit")

    private fun slots(type: WinRTTypeDefinition): List<KotlinProjectionAbiSlotBinding> {
        if (type.kind != WinRTTypeKind.Interface) return emptyList()
        return slotCache.getOrPut(type.qualifiedName) { planAbiSlotBindings(type) }
    }

    private fun planAbiSlotBindings(type: WinRTTypeDefinition): List<KotlinProjectionAbiSlotBinding> {
        // Removed declarations still occupy their original COM slots (including both accessors).
        val layout = WinRTVtableLayout(abiDefinitions[type.qualifiedName] ?: type)
        val start = abiHelpers.getFastAbiClassForInterface(type)
            ?.interfaceSlots
            ?.firstOrNull { it.interfaceName == type.qualifiedName }
            ?.vtableStartIndex ?: WinRTVtableLayout.FIRST_METHOD_SLOT
        return buildList {
            type.forEachLocalSlot { constant, row, name, method ->
                val descriptor = method?.let(layout::descriptor)
                val index = descriptor?.vmethodIndex ?: layout.accessorIndex(name, row) ?: return@forEachLocalSlot
                add(KotlinProjectionAbiSlotBinding(constant, start + index, descriptor))
            }
            sortBy(KotlinProjectionAbiSlotBinding::slot)
        }
    }

    private fun fastAbiOwnerCachePropertyName(
        slotInterfaceName: String,
        defaultInterfaceName: String?,
    ): String {
        val slotInterface = typesByQualifiedName[slotInterfaceName.substringBefore('<')]
        val fastAbiClass = slotInterface?.let(semanticHelpers::getFastAbiClassForInterface)
        return if (fastAbiClass?.containsOtherInterface(slotInterfaceName.substringBefore('<')) == true && defaultInterfaceName != null) {
            referenceNames.property(defaultInterfaceName, defaultInterfaceName)
        } else {
            referenceNames.property(slotInterfaceName, defaultInterfaceName)
        }
    }

    private fun instantiateAbiTypeBinding(
        binding: KotlinProjectionAbiTypeBinding,
        genericArguments: List<WinRTTypeRef>,
        currentNamespace: String,
    ): KotlinProjectionAbiTypeBinding {
        if (genericArguments.isEmpty() || !binding.containsOpenGenericShape()) {
            return binding
        }
        val substitutedType = WinRTTypeRef.fromDisplayName(binding.typeName)
            .substituteTypeParameters(genericArguments)
            .normalized()
        return abiTypes.classify(substitutedType.typeName, currentNamespace)
    }
}

// Names are local to a projected type. Interfaces in different namespaces and
// distinct closed instances can have the same short name but different vtables.
internal class InterfaceReferenceNames(owners: List<String>, scope: Scope) {
    enum class Scope { Instance, Static, Composable }
    constructor(owners: List<String>) : this(owners, Scope.Instance)

    private val names = if (owners.size < 2 && scope != Scope.Composable) emptyMap() else buildMap {
        val used = hashSetOf<String>()
        if (scope == Scope.Composable) {
            used += "DEFAULT_INTERFACE"
            used += "DEFAULT_INTERFACE_IID"
        }
        fun claim(owner: String, property: String): Boolean {
            val constant = if (scope == Scope.Instance) null else property.removePrefix("_").uppercase()
            val key = if (scope == Scope.Static) checkNotNull(constant) else property
            val field = if (constant == null) property + "Cache" else "${constant}_IID"
            if (key in used || field in used) return false
            used += key
            used += field
            put(owner, property)
            return true
        }
        // Give existing spellings priority over synthesized suffixes (e.g. IOrigin_2).
        for (owner in owners) if (owner !in this) claim(owner, baseName(owner))
        if (size < owners.size) for (owner in owners) {
            if (owner in this) continue
            val base = baseName(owner)
            var suffix = 2
            while (!claim(owner, "${base}_$suffix")) suffix++
        }
    }

    fun accessor(owner: String): String = property(owner).removePrefix("_")

    fun property(owner: String, defaultInterface: String? = null): String =
        if (owner == defaultInterface) "_defaultInterface" else names[owner] ?: baseName(owner)

    private fun baseName(owner: String): String {
        val simple = owner.substringBefore('<').substringAfterLast('.').replaceFirstChar(Char::lowercase)
        return if (simple.isNotEmpty() && simple.all { it.isLetterOrDigit() || it == '_' }) "_$simple"
        else generatedLocalIdentifier(prefix = "_", identifier = simple)
    }
}
