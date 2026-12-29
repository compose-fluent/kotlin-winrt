package io.github.composefluent.winrt.projections.generator


import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.TypeVariableName

import io.github.composefluent.winrt.projections.generator.KotlinProjectionRenderer.InterfaceNativeProjectionEventSourceBinding
import io.github.composefluent.winrt.projections.generator.KotlinProjectionRenderer.InterfaceProjectionReferences

internal fun KotlinProjectionRenderer.renderInterfaceNativeProjection(
    plan: KotlinTypeProjectionPlan,
    projectedType: TypeName,
    interfaceInstanceName: String,
    genericArguments: List<WinRTTypeRef>,
    genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
    primaryTypeHandleExpression: CodeBlock?,
): TypeSpec {
    val nativeProjectionTypeHandle = primaryTypeHandleExpression ?: when {
        plan.interfaceIid == null -> CodeBlock.of("null")
        else -> CodeBlock.of("Metadata.TYPE_HANDLE")
    }
    val mutableCollectionBindings = plan.mutableCollectionBindings.map { binding ->
        binding.substituteGenericTypeArguments(genericTypeArguments)
    }
    val readOnlyCollectionBindings = plan.readOnlyCollectionBindings.map { binding ->
        binding.substituteGenericTypeArguments(genericTypeArguments)
    }
    val builder = TypeSpec.classBuilder("NativeProjection")
        .addModifiers(KModifier.PRIVATE)
        .primaryConstructor(
            FunSpec.constructorBuilder()
                .addParameter("nativeObject", IUNKNOWN_REFERENCE_CLASS_NAME)
                .build(),
        )
        .addSuperinterface(projectedType)
        .superclass(WINRT_OBJECT_BASE_CLASS_NAME.parameterizedBy(IUNKNOWN_REFERENCE_CLASS_NAME))
        .addSuperclassConstructorParameter("nativeObject")
        .addSuperclassConstructorParameter(nativeProjectionTypeHandle)
    if (genericTypeArguments.isEmpty()) {
        repeat(plan.type.genericParameterCount) { index ->
            builder.addTypeVariable(TypeVariableName("T$index"))
        }
    }
    val references = InterfaceProjectionReferences(builder, plan)
    for (binding in collectionSlotBindings(mutableCollectionBindings, readOnlyCollectionBindings)) {
        if (binding.requiresInterfaceNativeProjectionCache(plan)) {
            references.cache(binding.slotInterfaceInstanceName, binding.ownerCachePropertyName)
        }
    }
    mutableCollectionBindings.forEach { binding ->
        val nativeBinding = interfaceNativeProjectionCollectionBinding(plan, binding)
        addMutableCollectionDelegateSupport(builder, nativeBinding)
        if (nativeBinding.kind == KotlinProjectionMutableCollectionKind.Map) {
            builder.addSuperinterface(mapIterableType(nativeBinding))
        }
        addMutableCollectionForwardMembers(builder, nativeBinding)
    }
    readOnlyCollectionBindings
        .filterNot { readOnlyBinding ->
            mutableCollectionBindings.any { mutableBinding -> mutableBinding.covers(readOnlyBinding) }
        }
        .forEach { binding ->
            val nativeBinding = interfaceNativeProjectionCollectionBinding(plan, binding)
            addReadOnlyCollectionDelegateSupport(builder, nativeBinding)
            addReadOnlyCollectionForwardMembers(builder, nativeBinding)
        }
    if (plan.usesMappedDisposableAugmentation || plan.hasDirectMappedDisposableSuperinterface) {
        // CsWinRT ABI.System.IDisposable.Dispose takes the IClosable reference
        // (GetObjectReferenceForType) before calling Close: a required interface has its
        // own vtable, so slot 6 of this interface is one of its own members.
        builder.addObjectReferenceCacheProperty(
            name = NATIVE_PROJECTION_CLOSABLE_REFERENCE_NAME,
            type = IUNKNOWN_REFERENCE_CLASS_NAME,
            createReference = CodeBlock.builder()
                .addStatement(
                    // Qualified: inside NativeProjection, the IID property of the
                    // interface's Metadata companion shadows the runtime IID object.
                    "%M(nativeObject, %L.IDisposable)",
                    ACQUIRE_INTERFACE_REFERENCE_FUNCTION_NAME,
                    IID_CLASS_NAME.canonicalName,
                )
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("close")
                .addModifiers(KModifier.OVERRIDE)
                .addCode("%L", renderNativeProjectionCloseInvocation(NATIVE_PROJECTION_CLOSABLE_REFERENCE_NAME))
                .build(),
        )
    }
    collectInterfaceNativeProjectionProxyBindings(
        plan = plan,
        interfaceInstanceName = interfaceInstanceName,
        genericArguments = genericArguments,
        genericTypeArguments = genericTypeArguments,
    ).forEach { proxyBinding ->
        val interfaceType = proxyBinding.interfaceType
        fun invokeTarget() = references.receiver(proxyBinding.interfaceInstanceName)
        interfaceType.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
            .filter { retainsInstanceMember(plan, it.projectedMethodName()) }.forEach { method ->
            val renderedMethod = if (method.genericParameterCount > 0) {
                renderStubMethod(method.substituteInterfaceArguments(proxyBinding.genericArguments), override = true)
            } else {
                renderInterfaceProxyMethod(
                    slotInterfaceType = interfaceType,
                    method = method,
                    typesByQualifiedName = plan.typesByQualifiedName,
                    genericTypeArguments = proxyBinding.genericTypeArguments,
                    invokeTargetExpression = invokeTarget(),
                )
            }
            builder.addFunction(renderedMethod)
        }
        interfaceType.properties.filterNot(WinRTPropertyDefinition::isStatic).filter { it.hasNativeProjectionPropertyAccessor() }
            .filter { retainsInstanceMember(plan, it.name.replaceFirstChar(Char::lowercase)) }.forEach { property ->
            val projectedProperty = renderInterfaceProxyProperty(
                slotInterfaceType = interfaceType,
                property = property,
                typesByQualifiedName = plan.typesByQualifiedName,
                genericTypeArguments = proxyBinding.genericTypeArguments,
                invokeTargetExpression = invokeTarget(),
            )
            if (!property.hasNativeProjectionGetterAccessor() &&
                findNativeProjectionGetterInterface(interfaceType, property, plan.typesByQualifiedName)
                    ?.fromBaseInterface == true
            ) {
                // CsWinRT write_property resolves each accessor's interface. Kotlin needs
                // one overriding var for the inherited getter and this setter, rather than
                // a second declaration alongside the inherited val (or an intermediate var).
                builder.propertySpecs.removeAll {
                    it.name == projectedProperty.name && it.type == projectedProperty.type
                }
            }
            builder.addProperty(projectedProperty)
        }
        interfaceType.events.filterNot(WinRTEventDefinition::isStatic)
            .filter { retainsInstanceMember(plan, it.name.replaceFirstChar(Char::lowercase)) }.forEach { event ->
            val eventSourceBinding = proxyBinding.eventSourceBinding(event)
            val instantiatedEvent = eventSourceBinding.event
            addEventProperty(
                owner = builder,
                event = instantiatedEvent,
                eventInvokeDescriptor = null,
                abstract = false,
                override = true,
                eventSourceOwnerTypeName = eventSourceBinding.ownerTypeName,
                eventSourceEventTypeName = instantiatedEvent.delegateTypeName,
                    eventSourceObjectReference = CodeBlock.of("%L", invokeTarget()),
                eventSourceAddSlot = metadataSlotExpression(interfaceType, "${event.name.uppercase()}_ADD_SLOT"),
                fallbackToAddRemove = false,
                xamlLifetime = interfaceType.hasXamlEventLifetime,
            )
            renderInterfaceProxyEventFunctions(interfaceType, instantiatedEvent).forEach(builder::addFunction)
        }
    }
    return builder.build()
}

internal fun KotlinProjectionRenderer.collectionSlotBindings(
    mutableCollectionBindings: List<KotlinProjectionMutableCollectionBinding>,
    readOnlyCollectionBindings: List<KotlinProjectionReadOnlyCollectionBinding>,
): List<KotlinProjectionCollectionSlotBinding> =
    mutableCollectionBindings.map(::KotlinProjectionCollectionSlotBinding) +
        readOnlyCollectionBindings
            .filterNot { readOnlyBinding ->
                mutableCollectionBindings.any { mutableBinding -> mutableBinding.covers(readOnlyBinding) }
            }
            .map(::KotlinProjectionCollectionSlotBinding)

internal fun KotlinProjectionRenderer.interfaceNativeProjectionCollectionBinding(
    plan: KotlinTypeProjectionPlan,
    binding: KotlinProjectionMutableCollectionBinding,
): KotlinProjectionMutableCollectionBinding =
    if (KotlinProjectionCollectionSlotBinding(binding).requiresInterfaceNativeProjectionCache(plan)) {
        binding
    } else {
        binding.copy(ownerCachePropertyName = "nativeObject")
    }

internal fun KotlinProjectionRenderer.interfaceNativeProjectionCollectionBinding(
    plan: KotlinTypeProjectionPlan,
    binding: KotlinProjectionReadOnlyCollectionBinding,
): KotlinProjectionReadOnlyCollectionBinding =
    if (KotlinProjectionCollectionSlotBinding(binding).requiresInterfaceNativeProjectionCache(plan)) {
        binding
    } else {
        binding.copy(ownerCachePropertyName = "nativeObject")
    }

internal fun KotlinProjectionMutableCollectionBinding.substituteGenericTypeArguments(
    genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
): KotlinProjectionMutableCollectionBinding =
    copy(
        elementBinding = elementBinding?.substituteGenericTypeArguments(genericTypeArguments),
        keyBinding = keyBinding?.substituteGenericTypeArguments(genericTypeArguments),
        valueBinding = valueBinding?.substituteGenericTypeArguments(genericTypeArguments),
    )

internal fun KotlinProjectionReadOnlyCollectionBinding.substituteGenericTypeArguments(
    genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
): KotlinProjectionReadOnlyCollectionBinding =
    copy(
        elementBinding = elementBinding?.substituteGenericTypeArguments(genericTypeArguments),
        keyBinding = keyBinding?.substituteGenericTypeArguments(genericTypeArguments),
        valueBinding = valueBinding?.substituteGenericTypeArguments(genericTypeArguments),
    )

internal fun WinRTEventDefinition.substituteGenericTypeArguments(
    genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
): WinRTEventDefinition {
    val substitutedTypeName = delegateTypeName.substituteProjectedGenericTypeArguments(genericTypeArguments)
    return copy(
        delegateTypeName = substitutedTypeName,
        delegateTypeSignature = WinRTTypeRef.fromDisplayName(substitutedTypeName).normalized(),
    )
}

internal fun String.substituteProjectedGenericTypeArguments(
    genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
): String {
    if (genericTypeArguments.isEmpty()) return this
    return WinRTTypeRef.fromDisplayName(this)
        .substituteTypeParameters(genericTypeArguments.map { argument -> WinRTTypeRef.fromDisplayName(argument.typeName) })
        .normalized()
        .typeName
}

internal data class KotlinProjectionCollectionSlotBinding(
    val ownerCachePropertyName: String,
    val slotInterfaceQualifiedName: String,
    val slotInterfaceInstanceName: String,
) {
    constructor(binding: KotlinProjectionMutableCollectionBinding) : this(
        ownerCachePropertyName = binding.ownerCachePropertyName,
        slotInterfaceQualifiedName = binding.slotInterfaceQualifiedName,
        slotInterfaceInstanceName = collectionSlotInterfaceInstanceName(
            slotInterfaceQualifiedName = binding.slotInterfaceQualifiedName,
            elementBinding = binding.elementBinding,
            keyBinding = binding.keyBinding,
            valueBinding = binding.valueBinding,
        ),
    )

    constructor(binding: KotlinProjectionReadOnlyCollectionBinding) : this(
        ownerCachePropertyName = binding.ownerCachePropertyName,
        slotInterfaceQualifiedName = binding.slotInterfaceQualifiedName,
        slotInterfaceInstanceName = collectionSlotInterfaceInstanceName(
            slotInterfaceQualifiedName = binding.slotInterfaceQualifiedName,
            elementBinding = binding.elementBinding,
            keyBinding = binding.keyBinding,
            valueBinding = binding.valueBinding,
        ),
    )
}

private fun collectionSlotInterfaceInstanceName(
    slotInterfaceQualifiedName: String,
    elementBinding: KotlinProjectionAbiTypeBinding?,
    keyBinding: KotlinProjectionAbiTypeBinding?,
    valueBinding: KotlinProjectionAbiTypeBinding?,
): String =
    when {
        elementBinding != null -> "$slotInterfaceQualifiedName<${elementBinding.typeName}>"
        keyBinding != null && valueBinding != null ->
            "$slotInterfaceQualifiedName<${keyBinding.typeName}, ${valueBinding.typeName}>"
        else -> slotInterfaceQualifiedName
    }

private fun KotlinProjectionCollectionSlotBinding.requiresInterfaceNativeProjectionCache(
    plan: KotlinTypeProjectionPlan,
): Boolean =
    slotInterfaceQualifiedName.substringBefore('<').removeSuffix("?") !=
        plan.type.qualifiedName.substringBefore('<').removeSuffix("?")

internal data class InterfaceNativeProjectionProxyBinding(
    val interfaceType: WinRTTypeDefinition,
    val genericArguments: List<WinRTTypeRef>,
    val interfaceInstanceName: String,
    val genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
)

internal fun InterfaceNativeProjectionProxyBinding.eventSourceBinding(
    event: WinRTEventDefinition,
): InterfaceNativeProjectionEventSourceBinding =
    InterfaceNativeProjectionEventSourceBinding(
        event = event.substituteGenericTypeArguments(genericTypeArguments),
        ownerTypeName = interfaceInstanceName,
    )

internal fun KotlinProjectionRenderer.collectInterfaceNativeProjectionProxyBindings(
    plan: KotlinTypeProjectionPlan,
    interfaceInstanceName: String,
    genericArguments: List<WinRTTypeRef>,
    genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
): List<InterfaceNativeProjectionProxyBinding> = buildList {
    val visited = hashSetOf<String>()
    val path = hashSetOf<String>()
    fun visit(
        type: WinRTTypeDefinition,
        instance: String,
        arguments: List<WinRTTypeRef>,
        abiArguments: List<KotlinProjectionAbiTypeBinding>,
    ) {
        // A diamond can have distinct closed bases. A cycle can grow its arguments
        // without repeating a closed name, so guard the current path by declaration.
        if (type.qualifiedName in path || !visited.add(instance)) return
        path.add(type.qualifiedName)
        type.forEachInterfaceBase(plan, arguments) { rawName, baseArguments, implemented ->
            val base = plan.typesByQualifiedName[rawName] ?: return@forEachInterfaceBase
            val binding = renderAbiTypeBinding(implemented.interfaceName, plan.typesByQualifiedName, type.namespace)
                .substituteGenericTypeArguments(abiArguments)
            val name = if (binding.typeArguments.isEmpty()) rawName else {
                binding.typeArguments.joinToString(prefix = "$rawName<", postfix = ">") { it.typeName }
            }
            visit(base, name, baseArguments, binding.typeArguments)
        }
        path.remove(type.qualifiedName)
        add(InterfaceNativeProjectionProxyBinding(type, arguments, instance, abiArguments))
    }
    visit(plan.type, interfaceInstanceName, genericArguments, genericTypeArguments)
}
