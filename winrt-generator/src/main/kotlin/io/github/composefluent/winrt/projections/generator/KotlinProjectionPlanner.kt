package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryKind
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTProjectedAttributeDescriptor
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTMappedTypeDescriptor
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.projectedAttributes
import io.github.composefluent.winrt.metadata.semanticHelpers
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.WinRTObjectReferenceMarshalingType

class KotlinProjectionPlanner(
    private val validator: KotlinProjectionContractValidator = KotlinProjectionContractValidator(),
    private val useWinUIXamlTypeRedirects: Boolean = false,
    private val guidSignatureHelpers: WinRTMetadataSemanticHelpers? = null,
) {
    fun plan(
        model: WinRTMetadataModel,
        projectionContext: WinRTMetadataProjectionContext = WinRTMetadataProjectionContext(sources = emptyList()),
    ): List<KotlinTypeProjectionPlan> = declarations(model, projectionContext).types.filterNot { it.omitted }

    internal fun declarations(
        model: WinRTMetadataModel,
        projectionContext: WinRTMetadataProjectionContext = WinRTMetadataProjectionContext(sources = emptyList()),
    ): KotlinProjectionDeclarations =
        validator.validate(model).let { abiModel ->
            val normalized = abiModel.projectedSurface()
            val abiHelpers = abiModel.semanticHelpers()
            val semanticHelpers = if (normalized === abiModel) abiHelpers else normalized.semanticHelpers()
            val typesByQualifiedName = normalized.typesByQualifiedName
            val surface = exclusiveSurface(typesByQualifiedName.values, projectionContext, semanticHelpers)
            val context = surface.context
            val abiSlotBindingCache = mutableMapOf<String, List<KotlinProjectionAbiSlotBinding>>()
            val contexts = mutableMapOf<Boolean, KotlinProjectionAbiTypes>()
            val plans = normalized.namespaces.flatMap { namespace ->
                val redirects = projectionContext.xamlFramework == io.github.composefluent.winrt.runtime.XamlFramework.WinUI &&
                    (useWinUIXamlTypeRedirects || namespace.requiresWinUIXamlTypeRedirects())
                val abiTypes = contexts.getOrPut(redirects) {
                    KotlinProjectionAbiTypes(typesByQualifiedName, redirects, semanticHelpers)
                }
                namespace.types.mapNotNull { type ->
                    planType(
                        type = type,
                        abiTypes = abiTypes,
                        projectionContext = context,
                        surface = surface,
                        semanticHelpers = semanticHelpers,
                        abiSlotBindingCache = abiSlotBindingCache,
                        abiDefinitions = abiModel.typesByQualifiedName,
                        abiHelpers = abiHelpers,
                    )
                }
            }
            KotlinProjectionDeclarations(normalized, plans, semanticHelpers)
        }

    private fun WinRTNamespace.requiresWinUIXamlTypeRedirects(): Boolean =
        name == "Microsoft.UI" || name.startsWith("Microsoft.UI.")

    fun planNamespace(
        namespace: WinRTNamespace,
        interfaceIidsByName: Map<String, Guid?> = emptyMap(),
        typesByQualifiedName: Map<String, WinRTTypeDefinition> = emptyMap(),
        projectionContext: WinRTMetadataProjectionContext = WinRTMetadataProjectionContext(sources = emptyList()),
        semanticHelpers: WinRTMetadataSemanticHelpers? = null,
        abiSlotBindingCache: MutableMap<String, List<KotlinProjectionAbiSlotBinding>> = mutableMapOf(),
        // Kept for source and binary compatibility with callers passing both caches.
        @Suppress("UNUSED_PARAMETER") abiMemberCountCache: MutableMap<String, Int> = mutableMapOf(),
    ): List<KotlinTypeProjectionPlan> =
        namespace.normalized().let { normalizedNamespace ->
            val input = WinRTMetadataModel(listOf(normalizedNamespace))
            val projected = input.projectedSurface()
            val originalHelpers = semanticHelpers ?: input.semanticHelpers()
            val helpers = if (projected === input) originalHelpers else projected.semanticHelpers()
            val definitions = if (projected === input) typesByQualifiedName else
                (typesByQualifiedName - input.typesByQualifiedName.keys) + projected.typesByQualifiedName
            val abiTypes = KotlinProjectionAbiTypes(definitions, useWinUIXamlTypeRedirects, helpers)
            val surface = exclusiveSurface(typesByQualifiedName.values + normalizedNamespace.types, projectionContext, helpers)
            val context = surface.context
            val originals = input.typesByQualifiedName
            projected.namespaces.single().types.mapNotNull { type ->
                if (type.qualifiedName in surface.omitted) return@mapNotNull null
                planType(
                    type,
                    interfaceIidsByName,
                    abiTypes,
                    context,
                    helpers,
                    abiSlotBindingCache,
                    surface = surface,
                    abiDefinitions = originals,
                    abiHelpers = originalHelpers,
                )
            }
        }

    internal fun planSupportType(
        type: WinRTTypeDefinition,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
    ): KotlinTypeProjectionPlan? =
        planType(
            type = type,
            abiTypes = KotlinProjectionAbiTypes(typesByQualifiedName, useWinUIXamlTypeRedirects, semanticHelpers),
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList()),
            semanticHelpers = semanticHelpers,
            abiSlotBindingCache = mutableMapOf(),
            skipMappedProjectionOutput = false,
        )

    private fun planType(
        type: WinRTTypeDefinition,
        interfaceIidsByName: Map<String, Guid?>? = null,
        abiTypes: KotlinProjectionAbiTypes,
        projectionContext: WinRTMetadataProjectionContext,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        abiSlotBindingCache: MutableMap<String, List<KotlinProjectionAbiSlotBinding>>,
        skipMappedProjectionOutput: Boolean = true,
        surface: ExclusiveSurface = ExclusiveSurface(projectionContext),
        abiDefinitions: Map<String, WinRTTypeDefinition> = abiTypes.typesByQualifiedName,
        abiHelpers: WinRTMetadataSemanticHelpers = semanticHelpers,
    ): KotlinTypeProjectionPlan? {
        val typesByQualifiedName = abiTypes.typesByQualifiedName
        val typeDeclarationDescriptor = semanticHelpers.typeDeclarationDescriptor(type)
        if (!typeDeclarationDescriptor.writesProjectedDeclaration) {
            return null
        }
        if (skipMappedProjectionOutput && shouldSkipMappedProjection(type, semanticHelpers)) {
            return null
        }
        // The standalone planNamespace entry point has an explicit (possibly empty) IID table.
        fun interfaceIid(name: String): Guid? =
            if (interfaceIidsByName != null) interfaceIidsByName[name] else typesByQualifiedName[name]?.iid

        fun interfaceIidFor(interfaceName: String): Guid? {
            interfaceIid(interfaceName)?.let { return it }
            val name = interfaceName.substringBefore('<').removeSuffix("?")
            return interfaceIid(name) ?: interfaceIid("${type.namespace}.$name")
        }

        fun interfaceIidFor(typeRef: WinRTTypeRef?): Guid? {
            val normalized = typeRef?.normalized() ?: return null
            if (normalized.typeArguments.isNotEmpty()) {
                val signature = semanticHelpers.parameterizedGuidSignatureFragment(normalized, type.namespace)
                if (signature.isNotBlank()) {
                    return ParameterizedInterfaceId.createFromSignature(signature)
                }
            }
            val interfaceName = normalized.qualifiedName ?: return null
            return interfaceIidFor(interfaceName)
        }

        val declarationKind = when (type.kind) {
            WinRTTypeKind.Interface -> KotlinProjectionDeclarationKind.Interface
            WinRTTypeKind.RuntimeClass -> KotlinProjectionDeclarationKind.Class
            WinRTTypeKind.Enum -> KotlinProjectionDeclarationKind.Enum
            WinRTTypeKind.Struct -> if (type.isApiContract) {
                KotlinProjectionDeclarationKind.Enum
            } else {
                KotlinProjectionDeclarationKind.Struct
            }
            WinRTTypeKind.Delegate -> KotlinProjectionDeclarationKind.Delegate
            WinRTTypeKind.Unknown -> return null
        }
        val packageName = projectionPackageName(type.namespace)
        val relativePath = packageName.replace('.', '/') + "/${type.name}.kt"
        val composableFactoryBindings = semanticHelpers.getAttributedTypes(type)
            .filter { factory -> factory.composable }
            .map { factory ->
                KotlinProjectionComposableFactoryBinding(
                    qualifiedName = factory.interfaceName,
                    iid = interfaceIidFor(factory.interfaceType),
                    isVisible = if (type.activation.factories.isNotEmpty()) factory.visible else true,
                )
            }
        val members = when (type.kind) {
            WinRTTypeKind.Interface, WinRTTypeKind.RuntimeClass ->
                KotlinProjectionMemberPlanner(type, abiTypes, semanticHelpers, abiSlotBindingCache, abiDefinitions, abiHelpers)
            else -> null
        }
        return KotlinTypeProjectionPlan(
            type = type,
            typesByQualifiedName = typesByQualifiedName,
            packageName = packageName,
            relativePath = relativePath,
            declarationKind = declarationKind,
            omittedInterfaces = surface.omitted,
            visibility = if (type.qualifiedName in surface.exposed) KotlinProjectionVisibility.Public
                else planVisibility(type, projectionContext, semanticHelpers),
            modifiers = planModifiers(type),
            specializationKinds = planSpecializations(type),
            interfaceIid = type.iid,
            defaultInterfaceName = type.defaultInterfaceName,
            defaultInterfaceIid = interfaceIidFor(type.defaultInterface),
            // CsWinRT 3 helpers.h:get_marshaling_type_name trusts only Agile (2)
            // and Standard (3); missing, None and Invalid all require a runtime probe.
            activationMarshalingType = when (type.availability.marshalingBehavior) {
                2L -> WinRTObjectReferenceMarshalingType.Agile
                3L -> WinRTObjectReferenceMarshalingType.Standard
                else -> WinRTObjectReferenceMarshalingType.Unknown
            },
            staticInterfaceNames = type.activation.staticInterfaceNames,
            staticInterfaceBindings = type.activation.staticInterfaceNames.map { interfaceName ->
                KotlinProjectionInterfaceBinding(
                    qualifiedName = interfaceName,
                    iid = interfaceIidFor(interfaceName),
                )
            },
            implementedInterfaceBindings = type.implementedInterfaces
                .filterNot { it.isDefault }
                .map { implemented ->
                    KotlinProjectionInterfaceBinding(
                        qualifiedName = implemented.interfaceName,
                        iid = interfaceIidFor(implemented.interfaceName),
                    )
            },
            activatableFactoryInterfaceName = type.activation.activatableFactoryInterfaceName,
            activatableFactoryInterfaceIid = type.activation.activatableFactoryInterfaceName?.let(::interfaceIidFor),
            composableFactoryBindings = composableFactoryBindings,
            abiSlotBindings = members?.abiSlotBindings.orEmpty(),
            instanceMemberBindings = members?.instanceBindings.orEmpty(),
            staticMemberBindings = members?.staticBindings.orEmpty(),
            readOnlyCollectionBindings = members?.readOnlyCollections.orEmpty(),
            mutableCollectionBindings = members?.mutableCollections.orEmpty(),
            delegateInvokeShape =
                if (type.kind == WinRTTypeKind.Delegate) {
                    abiTypes.classify(type.qualifiedName, type.namespace).delegateInvokeShape
                } else {
                    null
                },
            eventInvokeDescriptors = type.events.map { event -> semanticHelpers.eventInvokeDescriptor(type, event) },
            typeDeclarationDescriptor = typeDeclarationDescriptor,
            factorySurfaceDescriptor = if (type.kind == WinRTTypeKind.RuntimeClass) semanticHelpers.factorySurfaceDescriptor(type) else null,
            objectReferenceSurfaceDescriptor = if (type.kind in setOf(WinRTTypeKind.RuntimeClass, WinRTTypeKind.Delegate)) {
                semanticHelpers.objectReferenceSurfaceDescriptor(type)
            } else {
                null
            },
            guidSignatureDescriptor = semanticHelpers.guidSignatureDescriptor(type),
            interfaceMemberSignatureSetDescriptor = if (type.kind == WinRTTypeKind.Interface) {
                semanticHelpers.interfaceMemberSignatureSetDescriptor(type)
            } else {
                null
            },
            customMappedMemberOutputDescriptor = if (type.kind == WinRTTypeKind.Interface) {
                semanticHelpers.customMappedMemberOutputDescriptor(type)
            } else {
                null
            },
            classMemberMergeDescriptor = if (type.kind == WinRTTypeKind.RuntimeClass) {
                semanticHelpers.classMemberMergeDescriptor(type, projectionContext)
            } else {
                null
            },
            requiredInterfaceAugmentationDescriptor = members?.augmentation,
            fastAbiClassDescriptor = when (type.kind) {
                WinRTTypeKind.RuntimeClass -> abiHelpers.getFastAbiClassForClass(type)
                WinRTTypeKind.Interface -> abiHelpers.getFastAbiClassForInterface(type)
                else -> null
            },
            moduleActivationAndAuthoringDescriptor = if (type.kind == WinRTTypeKind.RuntimeClass) {
                semanticHelpers.moduleActivationAndAuthoringDescriptor(type)
            } else {
                null
            },
            projectedAttributes = semanticHelpers.projectedAttributes(type).normalizeApiContractProjectedAttributes(type),
            companionKinds = planCompanions(type),
            useWinUIXamlTypeRedirects = abiTypes.useWinUIXamlTypeRedirects,
        ).also { plan ->
            val original = abiDefinitions[type.qualifiedName]
            if (original == null || (original.methods.size == type.methods.size &&
                    original.properties.size == type.properties.size && original.events.size == type.events.size)) return@also
            if (type.kind == WinRTTypeKind.RuntimeClass && type.activation.staticInterfaceNames.isNotEmpty()) {
                plan.removals = original.removedStatics()
            } else if (type.kind == WinRTTypeKind.Interface) {
                // A CCW must still answer a call through a removed position with the original ABI shape.
                val full = KotlinProjectionMemberPlanner(
                    original, KotlinProjectionAbiTypes(abiDefinitions, abiTypes.useWinUIXamlTypeRedirects, abiHelpers),
                    abiHelpers, mutableMapOf(), abiDefinitions, abiHelpers,
                )
                val retained = plan.abiSlotBindings.mapTo(hashSetOf()) { it.slot }
                plan.removals = KotlinProjectionRemovals(
                    slots = full.instanceBindings.filter { it.slot != null && it.slot !in retained }
                        .associateBy { requireNotNull(it.slot) },
                )
            }
        }
    }

    private fun List<WinRTProjectedAttributeDescriptor>.normalizeApiContractProjectedAttributes(
        type: WinRTTypeDefinition,
    ): List<WinRTProjectedAttributeDescriptor> =
        if (!type.isApiContract) {
            this
        } else {
            map { attribute ->
                if (
                    attribute.projectedTypeName == "Windows.Foundation.Metadata.ContractVersion" &&
                    attribute.arguments.size == 1 &&
                    attribute.arguments.single() is WinRTCustomAttributeValue.IntegralValue
                ) {
                    attribute.copy(
                        arguments = listOf(WinRTCustomAttributeValue.StringValue(type.qualifiedName)) + attribute.arguments,
                    )
                } else {
                    attribute
                }
            }
        }

    private fun shouldSkipMappedProjection(
        type: WinRTTypeDefinition,
        semanticHelpers: WinRTMetadataSemanticHelpers,
    ): Boolean {
        val metadataMappedType = semanticHelpers.getMappedType(type.namespace, type.name)
        val generatorMappedType = mappedTypeByAbiName(type.qualifiedName)
        if (generatorMappedType?.runtimeOwnedPublicDeclaration == true) {
            return true
        }
        if (metadataMappedType == null) {
            return false
        }
        if (metadataMappedType.requiresKotlinMappedSupportDeclaration(type)) {
            return false
        }
        return true
    }

    internal fun abiTypesFor(types: Map<String, WinRTTypeDefinition>) =
        KotlinProjectionAbiTypes(types, useWinUIXamlTypeRedirects, guidSignatureHelpers)

    internal fun classifyAbiTypeBinding(
        typeName: String,
        currentNamespace: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
        includeDelegateInvokeShape: Boolean = true,
    ): KotlinProjectionAbiTypeBinding =
        abiTypesFor(typesByQualifiedName).classify(typeName, currentNamespace, includeDelegateInvokeShape)

    private fun planCompanions(type: WinRTTypeDefinition): List<KotlinProjectionCompanionKind> = buildList {
        if (shouldEmitMetadataCompanion(type)) {
            add(KotlinProjectionCompanionKind.Metadata)
        }
        if (type.kind == WinRTTypeKind.RuntimeClass && type.activation.isActivatable) {
            add(KotlinProjectionCompanionKind.ActivationFactory)
        }
        if (type.kind == WinRTTypeKind.RuntimeClass && type.activation.staticInterfaceNames.isNotEmpty()) {
            add(KotlinProjectionCompanionKind.StaticInterfaces)
        }
        if (
            type.kind == WinRTTypeKind.RuntimeClass &&
            type.activation.factories.any { it.kind == WinRTAttributedFactoryKind.Composable }
        ) {
            add(KotlinProjectionCompanionKind.ComposableFactory)
        }
    }

    private fun shouldEmitMetadataCompanion(type: WinRTTypeDefinition): Boolean = when (type.kind) {
        WinRTTypeKind.Interface -> true
        WinRTTypeKind.RuntimeClass -> (!type.isStaticType && !type.isAttributeType) ||
            (type.isStaticType && type.activation.staticInterfaceNames.isNotEmpty())
        else -> false
    }

    // Keep ABI plans for slots, authoring and event sources. Runtime-class
    // implementations are ABI edges, unlike Kotlin interface inheritance.
    private class ExclusiveSurface(
        val context: WinRTMetadataProjectionContext,
        val omitted: Set<String> = emptySet(),
        val exposed: Set<String> = emptySet(),
    )

    private fun exclusiveSurface(
        types: Collection<WinRTTypeDefinition>,
        context: WinRTMetadataProjectionContext,
        helpers: WinRTMetadataSemanticHelpers,
    ): ExclusiveSurface {
        if (context.publicExclusiveTo || context.idicExclusiveTo) return ExclusiveSurface(context)
        val candidates = types.filter { helpers.isExclusiveTo(it) && !helpers.isCrossModuleOverridableExclusiveInterface(it) }
            .mapTo(mutableSetOf()) { it.qualifiedName }
        if (candidates.isEmpty()) return ExclusiveSurface(context)
        val exposed = mutableSetOf<String>()
        val protectedOwners = mutableSetOf<String>()
        for (type in types) {
            fun retain(ref: WinRTTypeRef) {
                ref.qualifiedName?.let { name ->
                    val qualified = if ('.' in name || type.namespace.isEmpty()) name else "${type.namespace}.$name"
                    if (candidates.remove(qualified)) exposed += qualified
                }
                ref.elementType?.let(::retain)
                ref.typeArguments.forEach(::retain)
            }
            type.methods.forEach { method ->
                retain(method.returnType)
                method.parameters.forEach { retain(it.type) }
            }
            type.properties.forEach { retain(it.type) }
            type.fields.forEach { retain(it.type) }
            type.events.forEach { retain(it.delegateType) }
            type.implementedInterfaces.forEach {
                if (type.kind == WinRTTypeKind.Interface) {
                    retain(it.interfaceType)
                } else if (!type.isSealedType && (it.isProtected || it.isOverridable)) {
                    protectedOwners += it.interfaceName
                }
            }
        }
        candidates.removeAll(protectedOwners)
        return ExclusiveSurface(
            context.copy(inaccessibleDependencyTypes = context.inaccessibleDependencyTypes + candidates),
            candidates, exposed,
        )
    }

    private fun planVisibility(
        type: WinRTTypeDefinition,
        projectionContext: WinRTMetadataProjectionContext,
        semanticHelpers: WinRTMetadataSemanticHelpers,
    ): KotlinProjectionVisibility =
        if (
            type.isProjectionInternal ||
            (
                type.kind == WinRTTypeKind.Interface &&
                    type.isExclusiveTo &&
                    !projectionContext.publicExclusiveTo &&
                    !semanticHelpers.isCrossModuleOverridableExclusiveInterface(type)
                )
        ) {
            KotlinProjectionVisibility.Internal
        } else {
            KotlinProjectionVisibility.Public
        }

    private fun planModifiers(type: WinRTTypeDefinition): List<KotlinProjectionModifier> = buildList {
        if (type.isStaticType) {
            add(KotlinProjectionModifier.Static)
        }
        if (type.isAttributeType || (type.kind == WinRTTypeKind.RuntimeClass && type.isSealedType && !type.isStaticType)) {
            add(KotlinProjectionModifier.Sealed)
        }
    }

    private fun planSpecializations(type: WinRTTypeDefinition): List<KotlinProjectionSpecializationKind> = buildList {
        if (type.isAttributeType) {
            add(KotlinProjectionSpecializationKind.AttributeClass)
        }
        if (type.isApiContract) {
            add(KotlinProjectionSpecializationKind.ApiContract)
        }
        if (type.isExclusiveTo) {
            add(KotlinProjectionSpecializationKind.ExclusiveInterface)
        }
        if (type.isProjectionInternal) {
            add(KotlinProjectionSpecializationKind.ProjectionInternal)
        }
        if (type.isStaticType) {
            add(KotlinProjectionSpecializationKind.StaticClass)
        }
        if (isEmpty()) {
            add(KotlinProjectionSpecializationKind.None)
        }
    }
}

internal fun KotlinProjectionAbiTypeBinding.describeAbiKind(): String {
    mappedTypeByAbiKind(kind)?.let { mappedType ->
        return "${mappedType.descriptionName}(${typeArguments.joinToString(",") { it.resolvedTypeName }})"
    }
    return when (kind) {
        KotlinProjectionAbiValueKind.Enum -> "Enum(${resolvedTypeName})"
        KotlinProjectionAbiValueKind.ProjectedInterface -> "Interface(${resolvedTypeName})"
        KotlinProjectionAbiValueKind.ProjectedRuntimeClass -> "RuntimeClass(${resolvedTypeName})"
        KotlinProjectionAbiValueKind.Struct -> "Struct(${resolvedTypeName})"
        KotlinProjectionAbiValueKind.Delegate -> "Delegate(${resolvedTypeName})"
        KotlinProjectionAbiValueKind.Array -> "Array(${typeArguments.joinToString(",") { it.describeAbiKind() }})"
        KotlinProjectionAbiValueKind.Object -> "Object(${resolvedTypeName})"
        KotlinProjectionAbiValueKind.Unsupported -> "Unsupported(${resolvedTypeName})"
        else -> kind.name
    }
}

internal fun KotlinProjectionReadOnlyCollectionBinding.isRedundantReadOnlyCollectionBinding(
    mutableBindings: List<KotlinProjectionMutableCollectionBinding>,
): Boolean = when (kind) {
	    KotlinProjectionReadOnlyCollectionKind.Iterable ->
	        mutableBindings.any { binding ->
	            when (binding.kind) {
	                KotlinProjectionMutableCollectionKind.Vector ->
	                    binding.elementBinding?.resolvedTypeName == elementBinding?.resolvedTypeName
                KotlinProjectionMutableCollectionKind.Map ->
                    elementBinding?.kind == KotlinProjectionAbiValueKind.MappedKeyValuePair &&
                        (
                            elementBinding.typeArguments.firstOrNull()?.resolvedTypeName to
                                elementBinding.typeArguments.getOrNull(1)?.resolvedTypeName
                            ) == (binding.keyBinding?.resolvedTypeName to binding.valueBinding?.resolvedTypeName)
	            }
	        }
	    KotlinProjectionReadOnlyCollectionKind.VectorView ->
	        mutableBindings.any { binding -> binding.kind == KotlinProjectionMutableCollectionKind.Vector }
	    KotlinProjectionReadOnlyCollectionKind.MapView ->
	        mutableBindings.any { binding -> binding.kind == KotlinProjectionMutableCollectionKind.Map }
	}

internal fun isMappedCollectionInterfaceName(interfaceName: String): Boolean {
    val rawInterfaceName = interfaceName.substringBefore('<').removeSuffix("?")
    val mappedType = mappedTypeByAbiName(rawInterfaceName) ?: return false
    return mappedType.readOnlyCollectionKind != null || mappedType.mutableCollectionKind != null
}

internal fun isSupportedCollectionReturn(binding: KotlinProjectionAbiTypeBinding): Boolean {
    val mapping = mappedTypeByAbiKind(binding.kind) ?: return false
    if (mapping.readOnlyCollectionKind == null && mapping.mutableCollectionKind == null) return false
    mapping.requireCollectionArguments(binding.typeArguments, binding.typeName, "return")
    return true
}

// Classify the element or key/value pair before building a facade. Results need validation only.
internal fun KotlinProjectionMappedType.requireCollectionArguments(
    arguments: List<KotlinProjectionAbiTypeBinding>,
    context: String,
    location: String,
) {
    // Bindable collections have an implicit Any? element and no ABI adapter parameter.
    val count = if (isBindableCollectionMapping()) 1 else requireNotNull(callSiteAdapter).inputTypeArgumentAdapterCount
    val family = if (mutableCollectionKind == null) "read-only" else "mutable"
    require(arguments.size == count) {
        val arity = if (count == 1) "1 type argument" else "$count type arguments"
        "Generator $family collection parity requires ${abiQualifiedName.substringAfterLast('.')} $location binding on " +
            "$context to carry $arity before projection rendering; found ${arguments.size}."
    }
    for (index in arguments.indices) {
        val argument = arguments[index]
        val key = count == 2 && index == 0
        require(if (key) argument.isSupportedReadOnlyCollectionKeyBinding() else argument.isSupportedReadOnlyCollectionElementBinding()) {
            val role = if (key) "key" else if (count == 1) "element" else "value"
            "Generator $family collection parity does not yet support ${abiQualifiedName.substringAfterLast('.')} " +
                "$location $role ${argument.describeAbiKind()} on $context."
        }
    }
}

internal fun WinRTIntegralType.isSupportedProjectedEnumAbi(): Boolean =
    true

internal fun KotlinProjectionAbiValueKind.isScalarOrString(): Boolean = when (this) {
    KotlinProjectionAbiValueKind.String,
    KotlinProjectionAbiValueKind.Boolean,
    KotlinProjectionAbiValueKind.Int8,
    KotlinProjectionAbiValueKind.UInt8,
    KotlinProjectionAbiValueKind.Int16,
    KotlinProjectionAbiValueKind.UInt16,
    KotlinProjectionAbiValueKind.Int32,
    KotlinProjectionAbiValueKind.UInt32,
    KotlinProjectionAbiValueKind.Int64,
    KotlinProjectionAbiValueKind.UInt64,
    KotlinProjectionAbiValueKind.Float,
    KotlinProjectionAbiValueKind.Double,
    KotlinProjectionAbiValueKind.Char16,
    KotlinProjectionAbiValueKind.GuidValue -> true
    else -> false
}

internal fun KotlinProjectionAbiTypeBinding.isSupportedReadOnlyCollectionElementBinding(): Boolean = when (kind) {
    KotlinProjectionAbiValueKind.ProjectedInterface,
    KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
    KotlinProjectionAbiValueKind.Object,
    KotlinProjectionAbiValueKind.UnknownReference,
    KotlinProjectionAbiValueKind.InspectableReference,
    KotlinProjectionAbiValueKind.Reference,
    KotlinProjectionAbiValueKind.ReferenceArray,
    KotlinProjectionAbiValueKind.Struct,
    KotlinProjectionAbiValueKind.MappedIterable,
    KotlinProjectionAbiValueKind.MappedVector,
    KotlinProjectionAbiValueKind.MappedVectorView,
    KotlinProjectionAbiValueKind.MappedMap,
    KotlinProjectionAbiValueKind.MappedMapView,
    KotlinProjectionAbiValueKind.GenericParameter -> true
    KotlinProjectionAbiValueKind.MappedKeyValuePair -> typeArguments.size == 2
    KotlinProjectionAbiValueKind.Enum -> enumUnderlyingType?.isSupportedProjectedEnumAbi() == true
    else -> kind.isScalarOrString()
}

internal fun KotlinProjectionAbiTypeBinding.isSupportedReadOnlyCollectionKeyBinding(): Boolean =
    isSupportedReadOnlyCollectionElementBinding()

internal fun requireDelegateInvokeMethod(type: WinRTTypeDefinition): WinRTMethodDefinition {
    val invokeMethods = type.methods.filter { it.name == "Invoke" }
    require(invokeMethods.size == 1) {
        val methodSummary = type.methods.joinToString(prefix = "[", postfix = "]") { method ->
            buildString {
                append(method.name)
                if (method.isSpecialName) append(":special")
                if (method.isRuntimeSpecialName) append(":runtime-special")
            }
        }
        "Delegate(${type.qualifiedName}) must expose exactly one Invoke method in metadata before projection planning; " +
            "found ${invokeMethods.size} Invoke methods in $methodSummary."
    }
    return invokeMethods.single()
}

internal fun WinRTMethodDefinition.isProjectedCallableMethod(): Boolean =
    !isSpecialName && !isRuntimeSpecialName

internal fun WinRTMethodDefinition.isOrdinaryProjectedMethod(): Boolean =
    !isStatic && !isSpecialName && !isRuntimeSpecialName

internal fun WinRTMethodDefinition.isOrdinaryProjectedStaticMethod(): Boolean =
    isStatic && !isSpecialName && !isRuntimeSpecialName

internal fun KotlinProjectionDelegateInvokeShape.isSupportedProjectedDelegateShape(): Boolean =
    interfaceId != null &&
        parameterBindings.all { it.typeBinding.isSupportedProjectedDelegateBinding() } &&
        returnBinding.isSupportedProjectedDelegateReturnBinding()

internal fun KotlinProjectionAbiTypeBinding.isSupportedProjectedDelegateBinding(): Boolean = when (kind) {
    KotlinProjectionAbiValueKind.String,
    KotlinProjectionAbiValueKind.Boolean,
    KotlinProjectionAbiValueKind.Int8,
    KotlinProjectionAbiValueKind.UInt8,
    KotlinProjectionAbiValueKind.Int16,
    KotlinProjectionAbiValueKind.UInt16,
    KotlinProjectionAbiValueKind.Int32,
    KotlinProjectionAbiValueKind.UInt32,
    KotlinProjectionAbiValueKind.Int64,
    KotlinProjectionAbiValueKind.UInt64,
    KotlinProjectionAbiValueKind.Float,
    KotlinProjectionAbiValueKind.Double,
    KotlinProjectionAbiValueKind.Char16,
    KotlinProjectionAbiValueKind.GuidValue,
    KotlinProjectionAbiValueKind.Struct,
    KotlinProjectionAbiValueKind.Object,
    KotlinProjectionAbiValueKind.ProjectedInterface,
    KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
    KotlinProjectionAbiValueKind.MappedAsyncAction,
    KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress,
    KotlinProjectionAbiValueKind.MappedAsyncOperation,
    KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress,
    KotlinProjectionAbiValueKind.MappedIterable,
    KotlinProjectionAbiValueKind.MappedVector,
    KotlinProjectionAbiValueKind.MappedMap,
    KotlinProjectionAbiValueKind.MappedVectorView,
    KotlinProjectionAbiValueKind.MappedMapView,
    KotlinProjectionAbiValueKind.Array,
    KotlinProjectionAbiValueKind.GenericParameter,
    KotlinProjectionAbiValueKind.UnknownReference,
    KotlinProjectionAbiValueKind.InspectableReference -> true
    KotlinProjectionAbiValueKind.Enum -> enumUnderlyingType?.isSupportedProjectedEnumAbi() == true
    else -> false
}

internal fun KotlinProjectionAbiTypeBinding.isSupportedProjectedDelegateReturnBinding(): Boolean =
    kind == KotlinProjectionAbiValueKind.Unit ||
        (kind != KotlinProjectionAbiValueKind.Array && isSupportedProjectedDelegateBinding())

internal fun KotlinProjectionMappedType.isBindableCollectionMapping(): Boolean =
    abiValueKind == KotlinProjectionAbiValueKind.MappedBindableIterable ||
        abiValueKind == KotlinProjectionAbiValueKind.MappedBindableVector ||
        abiValueKind == KotlinProjectionAbiValueKind.MappedBindableVectorView

// Static interface methods project as class methods. Projection nullability also
// does not participate in the WinMD signature; parameter direction does.
internal fun WinRTMethodDefinition.matchesMethodSignature(other: WinRTMethodDefinition): Boolean {
    if (this === other) return true
    if (name != other.name || parameters.size != other.parameters.size ||
        returnTypeName.removeSuffix("?") != other.returnTypeName.removeSuffix("?")
    ) return false
    return parameters.indices.all { i ->
        val left = parameters[i]
        val right = other.parameters[i]
        left.direction == right.direction && left.typeName.removeSuffix("?") == right.typeName.removeSuffix("?")
    }
}

internal fun WinRTMethodDefinition.abiSlotConstantName(methods: List<WinRTMethodDefinition>): String {
    val baseName = "${name.uppercase()}_SLOT"
    if (methods.count { it.name == name } == 1) {
        return baseName
    }
    val rowId = methodRowId ?: return "${name.uppercase()}_${overloadOrdinal(methods)}_SLOT"
    return "${name.uppercase()}_${rowId}_SLOT"
}

internal fun WinRTMethodDefinition.staticBindingSlotConstantName(
    staticInterfaceMethods: List<WinRTMethodDefinition>,
    staticMethodNameCounts: Map<String, Int>,
): String {
    if ((staticMethodNameCounts[name] ?: 0) <= 1) {
        return abiSlotConstantName(staticInterfaceMethods)
    }
    val rowId = methodRowId ?: return "${name.uppercase()}_${overloadOrdinal(staticInterfaceMethods)}_SLOT"
    return "${name.uppercase()}_${rowId}_SLOT"
}

private fun WinRTMethodDefinition.overloadOrdinal(methods: List<WinRTMethodDefinition>): Int {
    val sameName = methods.filter { it.name == name }
    val identityIndex = sameName.indexOfFirst { it === this }
    if (identityIndex >= 0) {
        return identityIndex
    }
    val structuralIndex = sameName.indexOf(this)
    if (structuralIndex >= 0) {
        return structuralIndex
    }
    return sameName.indexOfFirst { candidate ->
        candidate.parameters.map { it.type.normalized().typeName } == parameters.map { it.type.normalized().typeName } &&
            candidate.returnType.normalized().typeName == returnType.normalized().typeName
    }.coerceAtLeast(0)
}

private fun WinRTMappedTypeDescriptor.requiresKotlinMappedSupportDeclaration(type: WinRTTypeDefinition): Boolean =
    hasCustomMembersOutput ||
        type.kind == WinRTTypeKind.Delegate ||
        abiQualifiedName == "Windows.Foundation.Collections.IKeyValuePair"

internal fun splitGenericArguments(arguments: String): List<String> {
    if (arguments.isBlank()) {
        return emptyList()
    }
    val result = mutableListOf<String>()
    var depth = 0
    var start = 0
    arguments.forEachIndexed { index, character ->
        when (character) {
            '<' -> depth += 1
            '>' -> depth -= 1
            ',' -> if (depth == 0) {
                result += arguments.substring(start, index).trim()
                start = index + 1
            }
        }
    }
    result += arguments.substring(start).trim()
    return result.filter(String::isNotEmpty)
}
