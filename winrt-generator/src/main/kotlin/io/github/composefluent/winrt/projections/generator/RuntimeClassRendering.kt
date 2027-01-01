package io.github.composefluent.winrt.projections.generator


import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryKind
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTObjectReferencePlanDescriptor
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.projectedPropertyTypeName
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.BOOLEAN
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.UNIT

internal fun KotlinProjectionRenderer.buildRuntimeClassShell(plan: KotlinTypeProjectionPlan): TypeSpec {
    val builder = TypeSpec.classBuilder(plan.type.name)
    val hasPrimaryTypeHandle = plan.type.genericParameterCount == 0 && plan.defaultInterfaceIid != null
    val primaryTypeHandleExpression = if (hasPrimaryTypeHandle) {
        CodeBlock.of("Metadata.TYPE_HANDLE")
    } else {
        CodeBlock.of("null")
    }
    val runtimeClassBaseTypeName = plan.runtimeClassBaseTypeName
    val scopedFastAbi = retainsFactories(plan) && plan.supportsScopedFastAbiActivation()
    val usesUnpublishedFactory = plan.usesUnpublishedSealedRuntimeClassFactory() || scopedFastAbi
    val wrapperInner = plan.scopedWrapperInput(
        builder,
        if (usesUnpublishedFactory) CodeBlock.of("_inner") else plan.wrapperInput("_inner"),
    )
    applyCommonTypeShape(builder, plan, emitKotlinSealed = false)
    if (plan.requiresOpenRuntimeClassShell()) {
        builder.addModifiers(KModifier.OPEN)
    }
    if (KotlinProjectionModifier.Sealed in plan.modifiers && documentation["T:${plan.type.qualifiedName}"] == null) {
        builder.addKdoc(
            "WinRT sealed runtime class shell emitted as a regular Kotlin class because Kotlin sealed constructors would block RCW wrapping and activation.\n",
        )
    }
    val constructorBuilder = FunSpec.constructorBuilder()
        .addModifiers(plan.runtimeClassWrapperConstructorVisibility())
        .addParameter("_inner", IINSPECTABLE_REFERENCE_CLASS_NAME)
        .addParameter("__winrtWrapper", UNIT)
    val supportsDerivedComposableConstruction = plan.supportsDerivedComposableConstruction()
    if (supportsDerivedComposableConstruction) {
        builder.addSuperinterface(WINRT_COMPOSABLE_OBJECT_CLASS_NAME)
    }
    if (runtimeClassBaseTypeName != null) {
        builder.superclass(resolveTypeName(runtimeClassBaseTypeName))
        if (!supportsDerivedComposableConstruction) {
            builder.addSuperclassConstructorParameter(wrapperInner)
            builder.addSuperclassConstructorParameter("kotlin.Unit")
        }
        if (hasPrimaryTypeHandle) {
            builder.addInitializerBlock(CodeBlock.of("primaryTypeHandle = Metadata.TYPE_HANDLE\n"))
        }
    } else {
        builder.superclass(WINRT_OBJECT_BASE_CLASS_NAME.parameterizedBy(IINSPECTABLE_REFERENCE_CLASS_NAME))
        if (!supportsDerivedComposableConstruction) {
            builder.addSuperclassConstructorParameter(wrapperInner)
            builder.addSuperclassConstructorParameter(primaryTypeHandleExpression)
            if (plan.usesFusedOwner()) builder.addFusedOwnerArguments()
        }
    }
    if (supportsDerivedComposableConstruction) {
        builder.addProperty(
            PropertySpec.builder("_composableReference", WINRT_COMPOSABLE_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
                .addModifiers(KModifier.PRIVATE)
                .mutable(true)
                .initializer("null")
                .build(),
        )
        builder.addProperty(
            PropertySpec.builder("winRTComposableObjectReference", WINRT_COMPOSABLE_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
                .addModifiers(KModifier.OVERRIDE)
                .getter(
                    FunSpec.getterBuilder()
                        .addStatement("return _composableReference")
                        .build(),
                )
                .build(),
        )
        builder.addFunction(
            constructorBuilder
                .apply {
                    runtimeClassBaseTypeName?.let {
                        callSuperConstructor(wrapperInner, CodeBlock.of("kotlin.Unit"))
                    } ?: callSuperConstructor(wrapperInner, primaryTypeHandleExpression)
                }
                .addCode("if (this::class == %T::class) {\n", projectionClassName(plan.type.qualifiedName))
                .addStatement("    %T.registerRuntimeClassWrapper(this, nativeObject)", COM_WRAPPERS_SUPPORT_CLASS_NAME)
                .addCode("}\n")
                .build(),
        )
        builder.addFunction(
            FunSpec.constructorBuilder()
                .addModifiers(KModifier.PROTECTED)
                .addParameter("__derivedComposed", DERIVED_COMPOSED_CLASS_NAME)
                .apply {
                    runtimeClassBaseTypeName?.let {
                        callSuperConstructor("__derivedComposed")
                    } ?: callSuperConstructor(CodeBlock.of("null"), primaryTypeHandleExpression)
                }
                .build(),
        )
    } else if (usesUnpublishedFactory) {
        builder.primaryConstructor(
            FunSpec.constructorBuilder()
                .addModifiers(KModifier.PRIVATE)
                .addOwnerParameters(plan)
                .build(),
        )
        builder.addFunction(constructorBuilder.callThisConstructor(plan.wrapperInput("_inner"), CodeBlock.of("true")).build())
    } else {
        builder.primaryConstructor(constructorBuilder.build())
    }
    addFastAbiDefaultInterfaceResolver(builder, plan)
    builder.addProperty(
        PropertySpec.builder("hasUnwrappableNativeObject", BOOLEAN)
            .addModifiers(KModifier.OVERRIDE)
            .getter(
                FunSpec.getterBuilder()
                    .apply {
                        if (KotlinProjectionModifier.Sealed in plan.modifiers) {
                            addStatement("return true")
                        } else {
                            addStatement("return this::class == %T::class", resolveTypeName(plan.type.qualifiedName))
                        }
                    }
                    .build(),
            )
            .build(),
    )
    if (KotlinProjectionCompanionKind.ComposableFactory in plan.companionKinds && !supportsDerivedComposableConstruction) {
        builder.addInitializerBlock(
            CodeBlock.of("%T.registerComposableWrapper(this, nativeObject)\n", COM_WRAPPERS_SUPPORT_CLASS_NAME),
        )
    } else if (!supportsDerivedComposableConstruction) {
        builder.addInitializerBlock(
            if (usesUnpublishedFactory) {
                CodeBlock.of(
                    if (plan.usesFusedOwner()) "if (__winrtRegisterIdentity) %T.registerFusedRuntimeClassWrapper(this)\n"
                    else "if (__winrtRegisterIdentity) {\n    %T.registerRuntimeClassWrapper(this, nativeObject)\n}\n",
                    COM_WRAPPERS_SUPPORT_CLASS_NAME,
                )
            } else if (plan.requiresOpenRuntimeClassShell()) {
                CodeBlock.of(
                    "if (this::class == %T::class) {\n    %T.registerRuntimeClassWrapper(this, nativeObject)\n}\n",
                    projectionClassName(plan.type.qualifiedName),
                    COM_WRAPPERS_SUPPORT_CLASS_NAME,
                )
            } else {
                CodeBlock.of("%T.registerRuntimeClassWrapper(this, nativeObject)\n", COM_WRAPPERS_SUPPORT_CLASS_NAME)
            },
        )
    }
    val objectReferencePlansByInterface = plan.objectReferenceSurfaceDescriptor
        ?.objectReferencePlans
        .orEmpty()
        .associateBy { it.interfaceName.substringBefore('<') }
    val defaultObjectReferencePlan = plan.defaultInterfaceName
        ?.substringBefore('<')
        ?.let(objectReferencePlansByInterface::get)
    val defaultInterfaceIsRuntimeOwnedMapped = plan.defaultInterfaceName
        ?.let(::isRuntimeOwnedMappedTypeName) == true
    val hasDefaultInterfaceObjectReference = !defaultInterfaceIsRuntimeOwnedMapped &&
        (plan.defaultInterfaceIid != null ||
            (defaultObjectReferencePlan != null && defaultObjectReferencePlan.skippedReason == null) ||
            isMappedCollectionInterfaceName(plan.defaultInterfaceName.orEmpty()))
    addRuntimeClassIdentityMembers(
        builder, plan,
        if (hasDefaultInterfaceObjectReference) "_defaultInterface" else "nativeObject",
    )
    if (hasDefaultInterfaceObjectReference) {
        if (defaultObjectReferencePlan?.usesInner == true) {
            builder.addProperty(
                PropertySpec.builder("_defaultInterface", COM_OBJECT_REFERENCE_CLASS_NAME)
                    .addModifiers(KModifier.PRIVATE)
                    .getter(
                        FunSpec.getterBuilder()
                            .addCode("return nativeObject\n")
                            .build(),
                    )
                    .build(),
            )
        } else {
            val defaultCacheType = if (
                plan.runtimeClassBaseTypeName != null ||
                plan.requiresOpenRuntimeClassShell() ||
                defaultObjectReferencePlan?.usesDefaultInterfaceObjRef == true
            ) {
                COM_OBJECT_REFERENCE_CLASS_NAME
            } else {
                IUNKNOWN_REFERENCE_CLASS_NAME
            }
            builder.addObjectReferenceCacheProperty(
                name = "_defaultInterface",
                type = defaultCacheType,
                createReference =
                    if (defaultObjectReferencePlan != null) {
                        runtimeClassObjectReferenceCacheInitializer(
                            defaultObjectReferencePlan,
                            plan.typesByQualifiedName,
                        ) {
                            CodeBlock.of("Metadata.acquireInterface(nativeObject, %L)",
                                runtimeClassInterfaceIdCode(defaultObjectReferencePlan.interfaceName, plan))
                        }
                    } else {
                        runtimeClassObjectReferenceCacheInitializer(defaultObjectReferencePlan, plan.typesByQualifiedName) {
                            CodeBlock.of("Metadata.acquireDefaultInterface(nativeObject)")
                        }
                    },
            )
        }
    }
    val cachedImplementedInterfaces = plan.implementedInterfaceBindings
        .filter { it.iid != null }
        .filterNot { isRuntimeOwnedMappedTypeName(it.qualifiedName) }
        .filter { binding ->
            objectReferencePlansByInterface[binding.qualifiedName.substringBefore('<')]?.skippedReason == null
        }
    cachedImplementedInterfaces.forEach { binding ->
        val objectReferencePlan = objectReferencePlansByInterface[binding.qualifiedName.substringBefore('<')]
        val acquireExpression =
            if (plan.composableFactoryBindings.isNotEmpty() && plan.isOverridableRuntimeClassInterface(binding.qualifiedName)) {
                "Metadata.acquireInterface(winRTComposableObjectReference?.inner ?: nativeObject, %L)"
            } else {
                "Metadata.acquireInterface(nativeObject, %L)"
            }
        builder.addObjectReferenceCacheProperty(
            name = plan.referenceNames.property(binding.qualifiedName),
            type = IUNKNOWN_REFERENCE_CLASS_NAME,
            createReference = runtimeClassObjectReferenceCacheInitializer(
                objectReferencePlan,
                plan.typesByQualifiedName,
            ) {
                CodeBlock.of(acquireExpression, runtimeClassInterfaceIdCode(binding.qualifiedName, plan))
            },
        )
    }
    addMarshalingInterfaceResolver(builder, plan, cachedImplementedInterfaces)
    val requiredInterfaces = plan.requiredForwardInterfaces()
    addRuntimeClassOwnerCaches(
        builder, plan, requiredInterfaces, hasDefaultInterfaceObjectReference, cachedImplementedInterfaces,
    )
    plan.defaultInterfaceName
        ?.takeUnless(::isMappedCollectionInterfaceName)
        ?.takeUnless(::isRuntimeOwnedMappedTypeName)
        ?.takeUnless(String::isMappedRuntimeHelperInterfaceName)
        ?.takeIf { interfaceName -> plan.isPublicRuntimeClassInterface(interfaceName) }
        ?.let { builder.addSuperinterface(resolveTypeName(it)) }
    plan.type.implementedInterfaces
        .filterNot { it.isDefault }
        .filter { implemented -> plan.isPublicRuntimeClassInterface(implemented.interfaceName) }
        .filterNot { implemented ->
            isMappedCollectionInterfaceName(implemented.interfaceName)
        }
        .filterNot { implemented ->
            isRuntimeOwnedMappedTypeName(implemented.interfaceName)
        }
        .filterNot { implemented ->
            implemented.interfaceName.isMappedRuntimeHelperInterfaceName()
        }
        .forEach { builder.addSuperinterface(resolveTypeName(it.interfaceName)) }
    plan.mutableCollectionBindings.forEach { binding ->
        addMutableCollectionDelegateSupport(builder, binding)
        builder.addSuperinterface(mutableCollectionProjectedType(binding))
        if (binding.kind == KotlinProjectionMutableCollectionKind.Map) {
            builder.addSuperinterface(mapIterableType(binding))
        }
        addMutableCollectionForwardMembers(builder, binding)
    }
    val readOnlyCollectionBindings = plan.readOnlyCollectionBindings.filterNot { readOnlyBinding ->
        plan.mutableCollectionBindings.any { mutableBinding -> mutableBinding.covers(readOnlyBinding) }
    }
    readOnlyCollectionBindings.forEach { binding ->
        addReadOnlyCollectionDelegateSupport(builder, binding)
        builder.addSuperinterface(readOnlyCollectionProjectedType(binding))
        addReadOnlyCollectionForwardMembers(builder, binding)
    }
    if (plan.usesMappedDataErrorInfoAugmentation) {
        builder.addSuperinterface(plan.dataErrorInfoClassName)
        addMappedDataErrorInfoForwardMembers(builder, plan)
    }
    if (plan.usesMappedPropertyChangedAugmentation) {
        builder.addSuperinterface(plan.propertyChangedNotifierClassName)
        addMappedPropertyChangedForwardMembers(builder, plan)
    }
    if (plan.usesMappedDisposableAugmentation) {
        builder.addSuperinterface(AUTO_CLOSEABLE_CLASS_NAME)
    }
    val mappedCollectionMemberNames = mappedCollectionMemberNames(plan)
    val iterator = requiredIteratorBinding(plan, requiredInterfaces)
    if (iterator != null) addRequiredIteratorForwardMembers(builder, iterator)
    addRuntimeClassInterfaceProjectionCaches(builder, plan)
    addRequiredInterfaceForwardMembers(builder, plan, requiredInterfaces, mappedCollectionMemberNames.suppressIteratorMembers(iterator))
    if (KotlinProjectionCompanionKind.ActivationFactory in plan.companionKinds && retainsFactories(plan)) {
        builder.addFunction(
            FunSpec.constructorBuilder()
                .addAnnotations(declarationAnnotations(WinRTMethodDefinition(".ctor", "Unit"), factory = WinRTAttributedFactoryKind.Activatable))
                .callThisConstructor(
                    if (plan.usesFusedOwner()) CodeBlock.of("null, true, 0L, false, Metadata._activationFactory")
                    else CodeBlock.of("Metadata.__winrtActivate(), %L", if (usesUnpublishedFactory && !scopedFastAbi) "true" else "kotlin.Unit"),
                )
                .build(),
        )
        renderFactoryConstructors(plan).forEach(builder::addFunction)
    }
    renderComposableConstructors(plan).forEach(builder::addFunction)
    val bridges = mutableListOf<FunSpec>()
    forEachRuntimeMethod(plan, mappedCollectionMemberNames) { method, binding ->
        val rendered = binding?.let { renderRuntimeClassInterfaceForwardMethod(plan, method, it) }
            ?: renderRuntimeMethod(plan, method)
        builder.addFunction(rendered)
        if (KModifier.PROTECTED in rendered.modifiers) {
            bridges += renderRuntimeClassAuthoringInvokeBridge(method, rendered)
        }
    }
    builder.addTryOrNullFunctions()
    bridges.forEach(builder::addFunction)
    forEachRuntimeProperty(plan, mappedCollectionMemberNames) { property ->
        builder.addProperty(renderRuntimeClassInterfaceForwardProperty(plan, property) ?: renderRuntimeProperty(plan, property))
    }
    for (event in plan.type.events) {
        if (event.isStatic || !retainsInstanceMember(plan, event.name.replaceFirstChar(Char::lowercase))) continue
        if (plan.usesMappedDataErrorInfoAugmentation && event.name == "ErrorsChanged") continue
        if (plan.usesMappedPropertyChangedAugmentation && event.name == "PropertyChanged") continue
        val addBinding = plan.instanceMemberBindings.firstOrNull { it.bindingName == "${event.name.uppercase()}_ADD_SLOT" }
        if (addBinding.isProvidedByRuntime()) continue
        val forwardEvent = renderRuntimeClassInterfaceForwardEvent(plan, event)
        if (forwardEvent != null) {
            builder.addProperty(forwardEvent.property)
            forwardEvent.functions.forEach(builder::addFunction)
            continue
        }
        val eventSourceBinding = plan.boundInstanceEventSource(event)
        val eventModifiers = addBinding?.let { plan.eventModifiers(it.ownerInterfaceQualifiedName, event) } ?: listOf(KModifier.OVERRIDE)
        addEventProperty(
            owner = builder,
            event = event,
            eventInvokeDescriptor = plan.eventInvokeDescriptors.firstOrNull { it.eventName == event.name && !it.isStatic },
            abstract = false,
            override = true,
            modifiers = eventModifiers,
            slotInterface = addBinding?.slotInterfaceQualifiedName,
            eventSourceOwnerTypeName = eventSourceBinding?.ownerTypeName,
            eventSourceEventTypeName = eventSourceBinding?.eventTypeBinding?.typeName,
            eventSourceObjectReference = eventSourceBinding?.let {
                if (plan.usesFusedOwner() && it.ownerTypeName == plan.defaultInterfaceName) CodeBlock.of("this")
                else CodeBlock.of(it.memberBinding.ownerCachePropertyName)
            },
            eventSourceAddSlot = eventSourceBinding?.memberBinding?.slotCodeBlock(),
            fallbackToAddRemove = addBinding == null,
            xamlLifetime = plan.type.hasXamlEventLifetime,
        )
        (renderBoundEventFunctions(plan, event, override = true) ?: renderEventFunctions(event, abstract = false, override = true))
            .forEach(builder::addFunction)
    }
    if (plan.usesMappedDisposableAugmentation) {
        builder.addFunction(
            FunSpec.builder("close")
                .addModifiers(KModifier.OVERRIDE)
                .addCode("%T(nativeObject).close()\n", WINRT_CLOSABLE_OBJECT_CLASS_NAME)
                .build(),
        )
    }
    val staticMethods = plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedStaticMethod)
    val staticProperties = plan.type.properties.filter { it.isStatic }
    val staticEvents = plan.type.events.filter { it.isStatic }
    if (staticMethods.isNotEmpty() || staticProperties.isNotEmpty() || staticEvents.isNotEmpty() ||
        KotlinProjectionCompanionKind.Metadata in plan.companionKinds) {
        builder.addType(buildMetadataCompanionShell(plan, staticMethods, staticProperties, staticEvents, scopedFastAbi = scopedFastAbi))
    }
    val composition = plan.directComposition()
    if (retainsFactories(plan) && (plan.supportsDirectActivation() || composition != null)) {
        val iid = checkNotNull(plan.defaultInterfaceIid)
        val base = plan.fastAbiClassDescriptor?.interfaceSlots?.firstOrNull { it.isDefault }
        val contract = abiContract("activation", base?.let { it.vtableStartIndex + it.methodCount } ?: -1)
            .addMember("iidLow = %LL, iidHigh = %LL", iid.abiLowBits, iid.abiHighBits)
            .addMember("baseCount = %L", base?.hierarchyOffsetAfterDefault ?: 0)
        if (composition == null) contract.addMember("factory = %S", "Metadata")
        else contract.addMember("factory = %S, factorySlot = %L", "Metadata",
            metadataSlotExpression(composition.owner, composition.slotName))
        builder.addAnnotation(contract.build())
    }
    return builder.build()
}

// Call-site discovery and declaration rendering must agree on the projected surface.
internal fun KotlinProjectionRenderer.forEachRuntimeMethod(
    plan: KotlinTypeProjectionPlan,
    mappedNames: Set<String>,
    emit: (WinRTMethodDefinition, KotlinProjectionInstanceMemberBinding?) -> Unit,
) {
    for (method in plan.type.methods) {
        if (!method.isOrdinaryProjectedMethod() || !retainsInstanceMember(plan, method.projectedMethodName())) continue
        if (method.isMappedCollectionRuntimeMethod(plan, mappedNames)) continue
        if (plan.usesMappedDisposableAugmentation && method.name == "Close" && method.parameters.isEmpty()) continue
        if (plan.usesMappedDataErrorInfoAugmentation && method.name == "GetErrors") continue
        val slot = method.abiSlotConstantName(plan.type.methods)
        val binding = plan.instanceMemberBindings.firstOrNull { it.bindingName == slot }
        if (!binding.isProvidedByRuntime()) emit(method, binding)
    }
}

internal fun KotlinProjectionRenderer.forEachRuntimeProperty(
    plan: KotlinTypeProjectionPlan,
    mappedNames: Set<String>,
    emit: (WinRTPropertyDefinition) -> Unit,
) {
    for (property in plan.type.properties) {
        if (property.isStatic || !retainsInstanceMember(plan, property.name.replaceFirstChar(Char::lowercase))) continue
        if (!property.hasNativeProjectionGetterAccessor() || property.isMappedCollectionRuntimeProperty(plan, mappedNames)) continue
        if (plan.usesMappedDataErrorInfoAugmentation && property.name == "HasErrors") continue
        val getter = "${property.name.uppercase()}_GETTER_SLOT"
        val binding = plan.instanceMemberBindings.firstOrNull { it.bindingName == getter }
        if (!binding.isProvidedByRuntime()) emit(property)
    }
}

private fun KotlinProjectionInstanceMemberBinding?.isProvidedByRuntime(): Boolean =
    this != null && (isRuntimeOwnedMappedBinding || isMappedRuntimeHelperBinding)

private fun KotlinProjectionRenderer.renderRuntimeClassAuthoringInvokeBridge(method: WinRTMethodDefinition, target: FunSpec): FunSpec {
    val arguments = target.parameters.joinToString(", ") { it.name.escapeAsKotlinIdentifierIfNeeded() }
    return FunSpec.builder(authoringInvokeBridgeName(method))
        .addTypeVariables(target.typeVariables)
        // Forward the Kotlin signature without copying ABI annotations onto the bridge.
        .addParameters(target.parameters.map { ParameterSpec.builder(it.name, it.type).build() })
        .returns(target.returnType)
        .addCode(if (target.returnType == UNIT) "%N(%L)\n" else "return %N(%L)\n", target, arguments)
        .build()
}

private fun KotlinProjectionRenderer.addRuntimeClassInterfaceProjectionCaches(
    builder: TypeSpec.Builder,
    plan: KotlinTypeProjectionPlan,
) {
    if (suppressProjectedMemberSlotConstants) {
        return
    }
    runtimeClassInterfaceProjectionForwardTargets(plan).values
        // CsWinRT creates interface caches on demand. An entirely unused forwarding
        // surface needs no lazy initializer that roots its proxy in Native codegen.
        .filter { nativeInstanceMemberDemand?.requiresInstanceSurface(it.rawInterfaceName) != false }
        .distinctBy { it.projectionPropertyName }
        .sortedBy { it.projectionPropertyName }
        .forEach { target ->
            val initializer = if (
                target.ownerCachePropertyName == "_defaultInterface" &&
                !target.usesFastAbiDefaultInterface
            ) {
                val rawInterfaceType = projectionClassName(target.rawInterfaceName)
                CodeBlock.of(
                    "%T.Metadata.wrap(Metadata.acquireInterface(nativeObject, %T.Metadata.IID))\n",
                    rawInterfaceType,
                    rawInterfaceType,
                )
            } else {
                val rawInterfaceType = projectionClassName(target.rawInterfaceName)
                CodeBlock.of(
                    "%T.Metadata.wrap(%L)\n",
                    rawInterfaceType,
                    target.ownerCachePropertyName,
                )
            }
            builder.addManagedValueCacheProperty(
                name = target.projectionPropertyName,
                type = resolveTypeName(target.interfaceName),
                createValue = initializer,
            )
        }
}

internal fun KotlinProjectionRenderer.runtimeClassForwardTarget(
    plan: KotlinTypeProjectionPlan,
    binding: KotlinProjectionInstanceMemberBinding?,
): RuntimeClassInterfaceProjectionForwardTarget? {
    if (suppressProjectedMemberSlotConstants || binding == null || plan.usesDirectFastAbiVtableSlot(binding)) return null
    return runtimeClassInterfaceProjectionForwardTargets(plan)[binding.ownerInterfaceQualifiedName.substringBefore('<')]
}

private fun KotlinProjectionRenderer.renderRuntimeClassInterfaceForwardMethod(
    plan: KotlinTypeProjectionPlan,
    method: WinRTMethodDefinition,
    binding: KotlinProjectionInstanceMemberBinding,
): FunSpec? {
    val target = runtimeClassForwardTarget(plan, binding) ?: return null
    val objectShape = runtimeObjectMethodShape(method)
    val modifiers = objectShape?.let { listOf(KModifier.OVERRIDE) } ?: plan.methodModifiers(binding.ownerInterfaceQualifiedName, method)
    val functionName = objectShape?.name ?: method.projectedRuntimeClassMethodName(plan, modifiers, producerForType)
    val targetFunctionName = objectShape?.name ?: method.projectedMethodName()
    val parameterSpecs = objectShape?.parameters ?: methodParameters(method, KModifier.OVERRIDE in modifiers)
    val arguments = parameterSpecs.joinToString(", ") { parameter -> parameter.name.escapeAsKotlinIdentifierIfNeeded() }
    val returns = objectShape?.returnType ?: methodResult(plan.type.qualifiedName, method)
    return FunSpec.builder(functionName)
        .addKdoc(kdoc(method, binding.slotInterfaceQualifiedName))
        .addAnnotations(declarationAnnotations(method, binding.slotInterfaceQualifiedName))
        .addTypeVariables(methodVariables(method))
        .addModifiers(modifiers)
        .addParameters(parameterSpecs)
        .returns(returns)
        .apply {
            if (objectShape?.kind == RuntimeObjectMethodKind.Equals) {
                addCode("if (other !is %T) return false\n", IWINRT_OBJECT_CLASS_NAME)
            }
            if (returns == UNIT) {
                addCode("%L.%N(%L)\n", target.projectionPropertyName, targetFunctionName, arguments)
            } else {
                addCode("return %L.%N(%L)\n", target.projectionPropertyName, targetFunctionName, arguments)
            }
        }
        .build()
}

internal fun KotlinProjectionRenderer.runtimeClassPropertyForwardTarget(
    plan: KotlinTypeProjectionPlan,
    property: WinRTPropertyDefinition,
): RuntimeClassInterfaceProjectionForwardTarget? {
    val getter = plan.instanceMemberBindings.firstOrNull { it.bindingName == "${property.name.uppercase()}_GETTER_SLOT" }
        ?: return null
    val target = runtimeClassForwardTarget(plan, getter) ?: return null
    if (!property.isReadOnly) {
        val setter = plan.instanceMemberBindings.firstOrNull { it.bindingName == "${property.name.uppercase()}_SETTER_SLOT" }
            ?: return null
        if (setter.ownerInterfaceQualifiedName.substringBefore('<') != getter.ownerInterfaceQualifiedName.substringBefore('<')) return null
    }
    return target
}

private fun KotlinProjectionRenderer.renderRuntimeClassInterfaceForwardProperty(
    plan: KotlinTypeProjectionPlan,
    property: WinRTPropertyDefinition,
): PropertySpec? {
    val target = runtimeClassPropertyForwardTarget(plan, property) ?: return null
    val getterBinding = plan.instanceMemberBindings.first { it.bindingName == "${property.name.uppercase()}_GETTER_SLOT" }
    val propertyName = property.name.replaceFirstChar(Char::lowercase)
    val propertyTypeName = property.projectedPropertyTypeName(getterBinding.ownerInterfaceQualifiedName, plan.typesByQualifiedName)
    val builder = PropertySpec.builder(propertyName, resolvePropertyType(plan.type.qualifiedName, property, propertyTypeName))
        .mutable(!property.isReadOnly)
        .addKdoc(kdoc(property, getterBinding.slotInterfaceQualifiedName))
        .addAnnotations(declarationAnnotations(property, getterBinding.slotInterfaceQualifiedName))
        .addModifiers(plan.propertyModifiers(getterBinding.ownerInterfaceQualifiedName, property))
        .getter(
            FunSpec.getterBuilder()
                .addCode("return %L.%N\n", target.projectionPropertyName, propertyName)
                .build(),
        )
    if (!property.isReadOnly) {
        val setterBinding = plan.instanceMemberBindings.firstOrNull {
            it.bindingName == "${property.name.uppercase()}_SETTER_SLOT"
        } ?: return null
        if (setterBinding.ownerInterfaceQualifiedName.substringBefore('<') != getterBinding.ownerInterfaceQualifiedName.substringBefore('<')) {
            return null
        }
        val setterTarget = runtimeClassInterfaceProjectionForwardTargets(plan)[setterBinding.ownerInterfaceQualifiedName.substringBefore('<')]
            ?: return null
        builder.setter(
            FunSpec.setterBuilder()
                .addParameter("value", resolveValueTypeName(propertyTypeName))
                .addCode("%L.%N=value\n", setterTarget.projectionPropertyName, propertyName)
                .build(),
        )
    }
    return builder.build()
}

private data class RuntimeClassForwardEvent(
    val property: PropertySpec,
    val functions: List<FunSpec>,
)

private fun KotlinProjectionRenderer.renderRuntimeClassInterfaceForwardEvent(
    plan: KotlinTypeProjectionPlan,
    event: WinRTEventDefinition,
): RuntimeClassForwardEvent? {
    if (suppressProjectedMemberSlotConstants) {
        return null
    }
    val addBinding = plan.instanceMemberBindings.firstOrNull {
        it.bindingName == "${event.name.uppercase()}_ADD_SLOT"
    } ?: return null
    if (plan.usesDirectFastAbiVtableSlot(addBinding)) {
        return null
    }
    val target = runtimeClassInterfaceProjectionForwardTargets(plan)[addBinding.ownerInterfaceQualifiedName.substringBefore('<')]
        ?: return null
    val eventName = event.name.replaceFirstChar(Char::lowercase)
    val delegateTypeName = eventType(event.delegateTypeName)
    val property = PropertySpec.builder(eventName, WINRT_EVENT_CLASS_NAME.parameterizedBy(delegateTypeName))
        .addKdoc(kdoc(event, addBinding.slotInterfaceQualifiedName))
        .addAnnotations(declarationAnnotations(event, addBinding.slotInterfaceQualifiedName))
        .addModifiers(plan.eventModifiers(addBinding.ownerInterfaceQualifiedName, event))
        .getter(
            FunSpec.getterBuilder()
                .addCode("return %L.%L\n", target.projectionPropertyName, eventName)
                .build(),
        )
        .build()
    val functions = listOf(
        FunSpec.builder("add${event.name}")
            .addKdoc(kdoc(event, addBinding.slotInterfaceQualifiedName))
            .addAnnotations(declarationAnnotations(event, addBinding.slotInterfaceQualifiedName))
            .addModifiers(plan.eventModifiers(addBinding.ownerInterfaceQualifiedName, event))
            .addParameter("handler", delegateTypeName.copy(nullable = true))
            .returns(EVENT_REGISTRATION_TOKEN_CLASS_NAME)
            .addCode("return %L.add%L(handler)\n", target.projectionPropertyName, event.name)
            .build(),
        FunSpec.builder("remove${event.name}")
            .addKdoc(kdoc(event, addBinding.slotInterfaceQualifiedName))
            .addAnnotations(declarationAnnotations(event, addBinding.slotInterfaceQualifiedName))
            .addModifiers(plan.eventModifiers(addBinding.ownerInterfaceQualifiedName, event))
            .addParameter("token", EVENT_REGISTRATION_TOKEN_CLASS_NAME)
            .addCode("%L.remove%L(token)\n", target.projectionPropertyName, event.name)
            .build(),
    )
    return RuntimeClassForwardEvent(property, functions)
}

internal data class RuntimeClassInterfaceProjectionForwardTarget(
    val rawInterfaceName: String,
    val interfaceName: String,
    val ownerCachePropertyName: String,
    val projectionPropertyName: String,
    val usesFastAbiDefaultInterface: Boolean = false,
)

internal fun KotlinProjectionRenderer.computeRuntimeClassInterfaceProjectionForwardTargets(
    plan: KotlinTypeProjectionPlan,
): Map<String, RuntimeClassInterfaceProjectionForwardTarget> {
    val ownerInterfaceBindings = plan.instanceMemberBindings
        .filterNot { binding -> plan.usesDirectFastAbiVtableSlot(binding) }
        // CsWinRT code_writers.h write_class_method/write_property call ABI helpers with
        // the class's existing object reference. The default-interface reference is
        // already owned by this wrapper; another projection would allocate a lazy,
        // clone the reference and create a second wrapper before its first member call.
        // Keep the planned owner/slot bindings (including inherited members) and let
        // the normal bound-member renderer emit those calls directly.
        .filterNot { binding ->
            binding.ownerInterfaceQualifiedName.substringBefore('<').removeSuffix("?") ==
                plan.defaultInterfaceName?.substringBefore('<')?.removeSuffix("?")
        }
        .filter { binding ->
            plan.classMemberMergeDescriptor?.interfaceDescriptors
                ?.firstOrNull { it.interfaceTypeName == binding.ownerInterfaceQualifiedName.substringBefore('<') }
                ?.isAccessibleInProjection != false
        }
        .groupBy { binding -> binding.ownerInterfaceQualifiedName.substringBefore('<').removeSuffix("?") }
    return ownerInterfaceBindings.mapNotNull { (rawInterfaceName, bindings) ->
        if (isMappedCollectionInterfaceName(rawInterfaceName) || isRuntimeOwnedMappedTypeName(rawInterfaceName)) {
            return@mapNotNull null
        }
        if (rawInterfaceName.isMappedRuntimeHelperInterfaceName()) {
            return@mapNotNull null
        }
        val interfaceType = plan.typesByQualifiedName[rawInterfaceName] ?: return@mapNotNull null
        if (interfaceType.kind != WinRTTypeKind.Interface) {
            return@mapNotNull null
        }
        val interfacePlan = plan.copy(
            type = interfaceType,
            declarationKind = KotlinProjectionDeclarationKind.Interface,
            defaultInterfaceName = null,
            defaultInterfaceIid = null,
            staticInterfaceNames = emptyList(),
            staticInterfaceBindings = emptyList(),
            implementedInterfaceBindings = emptyList(),
            instanceMemberBindings = emptyList(),
            staticMemberBindings = emptyList(),
            classMemberMergeDescriptor = null,
        )
        if (!canRenderInterfaceProxy(interfacePlan)) {
            return@mapNotNull null
        }
        val expectedOwnerCache = plan.ownerCachePropertyName(bindings.first().ownerInterfaceQualifiedName)
        // C++/WinRT consumes a property through the declaring interface's ABI slot.
        // For a property-only interface the class already owns that exact queried
        // reference. The bound-property emitter can use it for both accessors.
        if (expectedOwnerCache != "_defaultInterface" &&
            interfaceType.properties.isNotEmpty() && interfaceType.events.isEmpty() &&
            interfaceType.methods.none(WinRTMethodDefinition::isOrdinaryProjectedMethod) &&
            bindings.all { member ->
                member.slot != null && member.ownerCachePropertyName == expectedOwnerCache &&
                    member.ownerInterfaceQualifiedName == rawInterfaceName && member.slotInterfaceQualifiedName == rawInterfaceName
            }
        ) {
            return@mapNotNull null
        }
        val binding = bindings.firstOrNull { candidate ->
            candidate.ownerCachePropertyName == expectedOwnerCache
        } ?: bindings.firstOrNull { candidate ->
            candidate.slotInterfaceQualifiedName.substringBefore('<').removeSuffix("?") == rawInterfaceName
        }
        val ownerCachePropertyName = binding?.ownerCachePropertyName
            ?: expectedOwnerCache.takeIf {
                rawInterfaceName != plan.defaultInterfaceName?.substringBefore('<')?.removeSuffix("?") &&
                    plan.implementedInterfaceBindings.any { implemented ->
                        implemented.iid != null &&
                            implemented.qualifiedName.substringBefore('<').removeSuffix("?") == rawInterfaceName &&
                            plan.objectReferenceSurfaceDescriptor
                                ?.objectReferencePlans
                                ?.firstOrNull { objectReference ->
                                    objectReference.interfaceName.substringBefore('<').removeSuffix("?") == rawInterfaceName
                                }
                                ?.skippedReason == null
                    }
            }
            ?: return@mapNotNull null
        rawInterfaceName to RuntimeClassInterfaceProjectionForwardTarget(
            rawInterfaceName = rawInterfaceName,
            interfaceName = bindings.first().ownerInterfaceQualifiedName,
            ownerCachePropertyName = ownerCachePropertyName,
            projectionPropertyName = plan.referenceNames.property(rawInterfaceName) + "Projection",
            usesFastAbiDefaultInterface = ownerCachePropertyName == "_defaultInterface" &&
                plan.fastAbiClassDescriptor?.containsOtherInterface(rawInterfaceName) == true,
        )
    }.toMap()
}

private fun KotlinTypeProjectionPlan.usesDirectFastAbiVtableSlot(
    binding: KotlinProjectionInstanceMemberBinding,
): Boolean {
    if (binding.ownerCachePropertyName != "_defaultInterface") {
        return false
    }
    val slot = binding.slot ?: return false
    val slotInterfaceName = binding.slotInterfaceQualifiedName.substringBefore('<').removeSuffix("?")
    val interfaceSlot = fastAbiClassDescriptor
        ?.interfaceSlots
        ?.firstOrNull { candidate -> candidate.interfaceName == slotInterfaceName }
        ?: return false
    return slot >= interfaceSlot.vtableStartIndex &&
        slot < interfaceSlot.vtableStartIndex + interfaceSlot.methodCount
}

internal fun KotlinTypeProjectionPlan.isPublicRuntimeClassInterface(interfaceName: String): Boolean {
    val rawName = interfaceName.substringBefore('<').removeSuffix("?")
    val descriptor = classMemberMergeDescriptor
        ?.interfaceDescriptors
        ?.firstOrNull { it.interfaceTypeName == rawName }
    return rawName !in omittedInterfaces && (descriptor == null ||
        descriptor.isAccessibleInProjection && !descriptor.isOverridableInterface && !descriptor.isProtectedInterface)
}

internal fun KotlinTypeProjectionPlan.isOverridableRuntimeClassInterface(interfaceName: String): Boolean {
    val rawName = interfaceName.substringBefore('<').removeSuffix("?")
    return type.implementedInterfaces.any { implementation ->
        implementation.interfaceName == rawName && implementation.isOverridable
    } ||
        classMemberMergeDescriptor
        ?.interfaceDescriptors
        ?.any { descriptor -> descriptor.interfaceTypeName == rawName && descriptor.isOverridableInterface } == true
}

private fun KotlinProjectionRenderer.addRuntimeClassIdentityMembers(
    builder: TypeSpec.Builder,
    plan: KotlinTypeProjectionPlan,
    identityObjectReference: String,
) {
    // CsWinRT ThisPtr uses _default or _inner.As(default IID), so incoming
    // interface views of the same runtime class compare with one ABI type.
    if (plan.type.methods.none { it.isObjectEquals }) {
        builder.addFunction(
            FunSpec.builder("equals")
                .addModifiers(KModifier.OVERRIDE)
                .addParameter("other", ANY.copy(nullable = true))
                .returns(Boolean::class)
                .addCode(
                    "if (other !is %T) {\nreturn false\n}\nreturn %L.pointer == other.%L.pointer\n",
                    projectionClassName(plan.type.qualifiedName),
                    identityObjectReference,
                    identityObjectReference,
                )
                .build(),
        )
    }
    if (plan.type.methods.none { it.isObjectGetHashCode }) {
        builder.addFunction(
            FunSpec.builder("hashCode")
                .addModifiers(KModifier.OVERRIDE)
                .returns(Int::class)
                .addCode("return %L.pointer.hashCode()\n", identityObjectReference)
                .build(),
        )
    }
}

private fun KotlinProjectionRenderer.runtimeClassObjectReferenceCacheInitializer(
    objectReferencePlan: WinRTObjectReferencePlanDescriptor?,
    typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    acquireExpression: () -> CodeBlock,
): CodeBlock {
    val body = CodeBlock.builder()
    if (objectReferencePlan?.usesDefaultInterfaceObjRef == true && objectReferencePlan.defaultInterfaceHierarchyIndex != null) {
        body.addStatement("getDefaultInterfaceObjectReference(%L)", objectReferencePlan.defaultInterfaceHierarchyIndex)
    } else if (objectReferencePlan?.requiresGenericInstantiation == true) {
        val binding = renderAbiTypeBinding(objectReferencePlan.interfaceName, typesByQualifiedName, objectReferencePlan.interfaceName.substringBeforeLast('.', ""))
        val signature = abiTypeSignature(binding)
            ?: throw IllegalArgumentException(
                "Generator requires runtime class object-reference cache for ${objectReferencePlan.interfaceName} to have a renderable type signature before interface cache rendering.",
            )
        body.addStatement(
            "Metadata.acquireInterface(nativeObject, %L)",
            closedInterfaceIdOrDynamic(binding, signature),
        )
    } else {
        body.add(acquireExpression())
        body.add("\n")
    }
    return body.build()
}

private fun KotlinProjectionRenderer.addMarshalingInterfaceResolver(
    builder: TypeSpec.Builder,
    plan: KotlinTypeProjectionPlan,
    bindings: List<KotlinProjectionInterfaceBinding>,
) {
    if (!plan.type.isSealedType || plan.runtimeClassBaseTypeName != null || plan.composableFactoryBindings.isNotEmpty()) return
    builder.addSuperinterface(WINRT_NATIVE_PROJECTION_INPUT_CLASS_NAME)
    val interfaces = bindings.filter { binding ->
        val type = plan.typesByQualifiedName[binding.qualifiedName]
        type?.kind == WinRTTypeKind.Interface && !type.isExclusiveTo && type.genericParameterCount == 0 &&
            plan.isPublicRuntimeClassInterface(binding.qualifiedName) && binding.qualifiedName !in nativeAbiOnlyInterfaces &&
            mappedTypeByAbiName(binding.qualifiedName) == null &&
            '<' !in binding.qualifiedName
    }
    if (interfaces.isEmpty()) return

    val resolver = FunSpec.builder("resolveInterfaceForMarshaling")
        .addModifiers(KModifier.PROTECTED, KModifier.OVERRIDE)
        .addParameter("type", WINRT_TYPE_HANDLE_CLASS_NAME)
        .returns(COM_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
    // Dispatch on the WinMD GUID's first word before touching a companion.
    // Type handles for unrelated interfaces may register factories on first use.
    resolver.beginControlFlow("when (type.interfaceId.abiLowBits.toInt())")
    for ((word, candidates) in interfaces.groupBy { requireNotNull(it.iid).abiLowBits.toInt() }) {
        resolver.beginControlFlow("%L ->", word)
        for (binding in candidates) {
            val field = plan.referenceNames.property(binding.qualifiedName) + "Cache"
            resolver.beginControlFlow(
                "if (type.projectedTypeName == %S && type.interfaceId == %L)",
                projectionClassName(binding.qualifiedName).canonicalName,
                runtimeClassInterfaceIdCode(binding.qualifiedName, plan),
            )
            resolver.addCode(
                "return borrowGeneratedInterface(\n  type,\n  { %N },\n  { %N·=·it },\n)\n",
                field, field,
            )
            resolver.endControlFlow()
        }
        resolver.endControlFlow()
    }
    resolver.endControlFlow()
    resolver.addStatement("return super.resolveInterfaceForMarshaling(type)")
    builder.addFunction(resolver.build())
}

private fun KotlinProjectionRenderer.addFastAbiDefaultInterfaceResolver(
    builder: TypeSpec.Builder,
    plan: KotlinTypeProjectionPlan,
) {
    val defaultSlot = plan.fastAbiClassDescriptor
        ?.interfaceSlots
        ?.firstOrNull { slot -> slot.isDefault }
        ?: return
    val hierarchyDepth = defaultSlot.hierarchyOffsetAfterDefault
    val firstBaseSlot = defaultSlot.vtableStartIndex + defaultSlot.methodCount
    if (hierarchyDepth > 0 && plan.type.isSealedType && plan.usesInnerForDefaultInterface() &&
        plan.composableFactoryBindings.isEmpty()) {
        builder.addAnnotation(
            AnnotationSpec.builder(WINRT_FAST_ABI_BASE_SLOTS_CLASS_NAME)
                .addMember("firstSlot = %L, count = %L", firstBaseSlot, hierarchyDepth)
                .build(),
        )
    }
    val hasFastAbiBase = plan.runtimeClassBaseTypeName
        ?.let(plan.typesByQualifiedName::get)
        ?.isFastAbi == true

    builder.addFunction(
        FunSpec.builder("getDefaultInterfaceObjectReference")
            .addModifiers(KModifier.PROTECTED)
            .apply {
                when {
                    hasFastAbiBase -> addModifiers(KModifier.OVERRIDE)
                    plan.requiresOpenRuntimeClassShell() -> addModifiers(KModifier.OPEN)
                }
            }
            .addParameter("hierarchyIndex", Int::class)
            .returns(COM_OBJECT_REFERENCE_CLASS_NAME)
            .apply {
                if (hierarchyDepth > 0) {
                    beginControlFlow("if (hierarchyIndex < %L)", hierarchyDepth)
                    addStatement(
                        "return nativeObject.getDefaultInterfaceObjectReference(%L + hierarchyIndex)",
                        firstBaseSlot,
                    )
                    endControlFlow()
                }
                addStatement("return nativeObject")
            }
            .build(),
    )
}

internal fun KotlinProjectionRenderer.runtimeClassInterfaceIdCode(
    interfaceName: String,
    plan: KotlinTypeProjectionPlan,
): CodeBlock {
    val rawInterfaceName = redirectedAbiTypeName(interfaceName.substringBefore('<').removeSuffix("?"))
    if ('<' !in interfaceName) {
        val accessible = plan.classMemberMergeDescriptor?.interfaceDescriptors
            ?.firstOrNull { it.interfaceTypeName == rawInterfaceName }?.isAccessibleInProjection != false
        if (rawInterfaceName in plan.omittedInterfaces) {
            if (rawInterfaceName == plan.defaultInterfaceName) return CodeBlock.of("Metadata.DEFAULT_INTERFACE_IID")
            val index = plan.implementedInterfaceBindings.indexOfFirst { it.qualifiedName == rawInterfaceName && it.iid != null }
            if (index >= 0) return CodeBlock.of("Metadata.exclusiveIid%L", index)
        }
        if (!accessible || rawInterfaceName in plan.omittedInterfaces) {
            // CsWinRT calls exclusive-interface members through their ABI owner.
            // Use the WinMD IID directly when no Kotlin declaration is accessible.
            val iid = plan.typesByQualifiedName[rawInterfaceName]?.iid
                ?: error("Inaccessible interface $rawInterfaceName has no WinMD IID.")
            return CodeBlock.of("%T(%S)", GUID_CLASS_NAME, iid.toString())
        }
        runtimeOwnedPublicInterfaceIdCode(rawInterfaceName)?.let { return it }
        mappedTypeByAbiName(rawInterfaceName)?.customObjectAbi?.let { customObjectAbi ->
            return CodeBlock.of("%T(%S)", GUID_CLASS_NAME, customObjectAbi.interfaceId.toString())
        }
        return CodeBlock.of("%T.Metadata.IID", projectionClassName(rawInterfaceName))
    }
    runtimeClassMappedIteratorInterfaceIdCode(interfaceName, plan)?.let { return it }
    if (mappedTypeByAbiName(rawInterfaceName)?.isBindableCollectionMapping() == true) {
        return CodeBlock.of("%T.Metadata.IID", projectionClassName(rawInterfaceName))
    }
    val binding = renderAbiTypeBinding(interfaceName, plan.typesByQualifiedName, plan.type.namespace)
    val signature = abiTypeSignature(binding) ?: throw IllegalArgumentException(
        "Generator requires runtime class ${plan.type.qualifiedName} interface $interfaceName to have a renderable type signature before interface cache rendering.",
    )
    return closedInterfaceIdOrDynamic(binding, signature)
}

private fun KotlinProjectionRenderer.runtimeOwnedPublicInterfaceIdCode(rawInterfaceName: String): CodeBlock? =
    when (rawInterfaceName) {
        "Windows.Foundation.IStringable" -> CodeBlock.of("%T.IStringable", IID_CLASS_NAME)
        else -> null
    }

private fun KotlinProjectionRenderer.runtimeClassMappedIteratorInterfaceIdCode(
    interfaceName: String,
    plan: KotlinTypeProjectionPlan,
): CodeBlock? {
    val rawInterfaceName = interfaceName.substringBefore('<').removeSuffix("?")
    if (mappedTypeByAbiName(rawInterfaceName)?.isIterator != true) {
        return null
    }
    val elementTypeName = splitGenericArguments(interfaceName.substringAfter('<').substringBeforeLast('>'))
        .singleOrNull()
        ?: throw IllegalArgumentException(
            "Generator requires runtime class ${plan.type.qualifiedName} iterator interface $interfaceName to have exactly one generic argument before interface cache rendering.",
        )
    val elementSignature = abiTypeSignature(
        renderAbiTypeBinding(elementTypeName, plan.typesByQualifiedName, rawInterfaceName.substringBeforeLast('.', "")),
    ) ?: throw IllegalArgumentException(
        "Generator requires runtime class ${plan.type.qualifiedName} iterator interface $interfaceName to have a renderable element type signature before interface cache rendering.",
    )
    return CodeBlock.of(
        "%T.createFromSignature(%T.iteratorSignature(%L))",
        PARAMETERIZED_INTERFACE_ID_CLASS_NAME,
        WINRT_COLLECTION_INTERFACE_IDS_CLASS_NAME,
        elementSignature,
    )
}
