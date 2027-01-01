package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.compiler.NativeProjectionIdentityLayout.Factory
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTEventInvokeDescriptor
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryKind
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.projectedPropertyTypeName
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import io.github.composefluent.winrt.runtime.WinRTObjectReferenceMarshalingType
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.asClassName
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeSpec
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

// Only instance event properties join synchronous XAML construction. Static events and
// the explicit addXxx/removeXxx API always retain caller-owned tokens.
internal val WinRTTypeDefinition.hasXamlEventLifetime: Boolean
    get() = qualifiedName.startsWith("Microsoft.UI.Xaml.") || qualifiedName.startsWith("Windows.UI.Xaml.")

internal fun KotlinProjectionRenderer.renderBoundEventFunctions(
    plan: KotlinTypeProjectionPlan,
    event: WinRTEventDefinition,
    override: Boolean = false,
): List<FunSpec>? {
    val addBinding = plan.instanceMemberBindings.firstOrNull {
        it.bindingName == "${event.name.uppercase()}_ADD_SLOT"
    } ?: return null
    plan.instanceMemberBindings.firstOrNull {
        it.bindingName == "${event.name.uppercase()}_REMOVE_SLOT"
    } ?: return null
    return renderEventSourceBackedFunctions(
        event = event,
        eventInvokeDescriptor = plan.eventInvokeDescriptors.firstOrNull { it.eventName == event.name && !it.isStatic },
        modifiers = if (override) plan.eventModifiers(addBinding.ownerInterfaceQualifiedName, event) else emptyList(),
        slotInterface = addBinding.slotInterfaceQualifiedName,
        xamlLifetime = plan.type.hasXamlEventLifetime,
    )
}

internal fun KotlinProjectionRenderer.renderBoundStaticEventFunctions(
    plan: KotlinTypeProjectionPlan,
    event: WinRTEventDefinition,
): List<FunSpec>? {
    val addBinding = plan.staticMemberBindings.firstOrNull {
        it.bindingName == "STATIC_${event.name.uppercase()}_ADD_SLOT"
    } ?: return null
    val removeBinding = plan.staticMemberBindings.firstOrNull {
        it.bindingName == "STATIC_${event.name.uppercase()}_REMOVE_SLOT"
    } ?: return null
    return buildBoundEventFunctions(
        event = event,
        eventInvokeDescriptor = plan.eventInvokeDescriptors.firstOrNull { it.eventName == event.name && it.isStatic },
        addInvocation = renderBoundStaticInvocation(addBinding),
        removeInvocation = renderBoundStaticInvocation(removeBinding),
        modifiers = emptyList(),
        slotInterface = addBinding.slotInterfaceQualifiedName,
    )
}

internal fun KotlinProjectionRenderer.renderStaticEventSourceFunctions(
    event: WinRTEventDefinition,
    eventInvokeDescriptor: WinRTEventInvokeDescriptor?,
): List<FunSpec> {
    return renderEventSourceBackedFunctions(
        event = event,
        eventInvokeDescriptor = eventInvokeDescriptor,
        modifiers = emptyList(),
    )
}

private fun KotlinProjectionRenderer.renderEventSourceBackedFunctions(
    event: WinRTEventDefinition,
    eventInvokeDescriptor: WinRTEventInvokeDescriptor?,
    modifiers: List<KModifier>,
    slotInterface: String? = null,
    xamlLifetime: Boolean = false,
): List<FunSpec> {
    val typeName = eventType(eventInvokeDescriptor?.delegateTypeName ?: event.delegateTypeName)
    val propertyName = event.name.replaceFirstChar(Char::lowercase)
    return listOf(
        FunSpec.builder("add${event.name}")
            .addKdoc(kdoc(event, slotInterface))
            .addAnnotations(declarationAnnotations(event, slotInterface))
            .addModifiers(modifiers)
            .addParameter("handler", typeName.copy(nullable = true))
            .returns(EVENT_REGISTRATION_TOKEN_CLASS_NAME)
            .addCode("return %L.%L(handler)\n", propertyName, if (xamlLifetime) "addUnscoped" else "add")
            .build(),
        FunSpec.builder("remove${event.name}")
            .addKdoc(kdoc(event, slotInterface))
            .addAnnotations(declarationAnnotations(event, slotInterface))
            .addModifiers(modifiers)
            .addParameter("token", EVENT_REGISTRATION_TOKEN_CLASS_NAME)
            .addCode("%L.remove(token)\n", propertyName)
            .build(),
    )
}

internal fun KotlinProjectionRenderer.buildBoundEventFunctions(
    event: WinRTEventDefinition,
    eventInvokeDescriptor: WinRTEventInvokeDescriptor?,
    addInvocation: CodeBlock,
    removeInvocation: CodeBlock,
    modifiers: List<KModifier>,
    slotInterface: String? = null,
): List<FunSpec> {
    val typeName = eventType(eventInvokeDescriptor?.delegateTypeName ?: event.delegateTypeName)
    return listOf(
        FunSpec.builder("add${event.name}")
            .addKdoc(kdoc(event, slotInterface))
            .addAnnotations(declarationAnnotations(event, slotInterface))
            .addModifiers(modifiers)
            .addParameter("handler", typeName.copy(nullable = true))
            .returns(EVENT_REGISTRATION_TOKEN_CLASS_NAME)
            .addCode("if (handler == null) return %T()\n", EVENT_REGISTRATION_TOKEN_CLASS_NAME)
            .addCode("%L\n", addInvocation)
            .build(),
        FunSpec.builder("remove${event.name}")
            .addKdoc(kdoc(event, slotInterface))
            .addAnnotations(declarationAnnotations(event, slotInterface))
            .addModifiers(modifiers)
            .addParameter("token", EVENT_REGISTRATION_TOKEN_CLASS_NAME)
            .addCode("%L\n", removeInvocation)
            .build(),
    )
}

internal fun KotlinProjectionRenderer.addEventProperty(
    owner: TypeSpec.Builder,
    event: WinRTEventDefinition,
    eventInvokeDescriptor: WinRTEventInvokeDescriptor?,
    abstract: Boolean,
    override: Boolean = false,
    modifiers: List<KModifier> = if (override) listOf(KModifier.OVERRIDE) else emptyList(),
    slotInterface: String? = null,
    eventSourceOwnerTypeName: String? = null,
    eventSourceEventTypeName: String? = null,
    eventSourceObjectReference: CodeBlock? = null,
    eventSourceAddSlot: CodeBlock? = null,
    fallbackToAddRemove: Boolean = true,
    xamlLifetime: Boolean = false,
) {
    val typeName = eventType(eventInvokeDescriptor?.delegateTypeName ?: event.delegateTypeName)
    val eventType = WINRT_EVENT_CLASS_NAME.parameterizedBy(typeName)
    val property = PropertySpec.builder(event.name.replaceFirstChar(Char::lowercase), eventType)
        .addKdoc(kdoc(event, slotInterface))
        .addAnnotations(declarationAnnotations(event, slotInterface))
    if (abstract) {
        owner.addProperty(property.addModifiers(KModifier.ABSTRACT).build())
        return
    }
    val createValue = if (eventSourceOwnerTypeName != null && eventSourceObjectReference != null && eventSourceAddSlot != null) {
        CodeBlock.builder()
            .addStatement(
                "val __eventSource = %T.%L(%L, %L, xamlLifetime = %L) as? %T",
                ClassName(
                    WINRT_EVENT_PROJECTION_HELPERS_CLASS_NAME.packageName,
                    eventSourceOwnerHelperName(
                        ownerType = eventSourceOwnerTypeName,
                        eventType = eventSourceEventTypeName
                            ?: eventInvokeDescriptor?.delegateTypeName
                            ?: event.delegateTypeName,
                        supportOwnerIdentity = supportOwnerIdentity,
                    ),
                ),
                eventSourceCreateFunctionName(
                    eventType = eventSourceEventTypeName ?: eventInvokeDescriptor?.delegateTypeName ?: event.delegateTypeName,
                    ownerType = eventSourceOwnerTypeName,
                ),
                eventSourceObjectReference,
                eventSourceAddSlot,
                xamlLifetime,
                eventType,
            )
            .apply {
                if (fallbackToAddRemove) {
                    addStatement(
                        "__eventSource ?: %T(::add%L, ::remove%L)",
                        WINRT_EVENT_CLASS_NAME,
                        event.name,
                        event.name,
                    )
                } else {
                    addStatement(
                        "__eventSource ?: error(%S)",
                        "Event source ${event.name} is not registered.",
                    )
                }
            }
            .build()
    } else {
        CodeBlock.of("%T(::add%L, ::remove%L)\n", WINRT_EVENT_CLASS_NAME, event.name, event.name)
    }
    owner.addManagedValueCacheProperty(
        name = "__winrtEvent${event.name}",
        type = eventType,
        createValue = createValue,
        property = property.addModifiers(modifiers),
    )
}

internal fun KotlinProjectionRenderer.renderEventFunctions(
    event: WinRTEventDefinition,
    abstract: Boolean,
    override: Boolean = false,
    modifiers: List<KModifier> = if (override) listOf(KModifier.OVERRIDE) else emptyList(),
): List<FunSpec> {
    val typeName = eventType(event.delegateTypeName)
    return listOf(
        FunSpec.builder("add${event.name}")
            .addKdoc(kdoc(event))
            .addAnnotations(declarationAnnotations(event))
            .addParameter("handler", typeName.copy(nullable = true))
            .apply {
                if (abstract) {
                    addModifiers(KModifier.ABSTRACT)
                } else {
                    addModifiers(modifiers)
                    addCode("return %L\n", missingAbiBindingError("event ${event.name} add"))
                }
            }
            .returns(EVENT_REGISTRATION_TOKEN_CLASS_NAME)
            .build(),
        FunSpec.builder("remove${event.name}")
            .addKdoc(kdoc(event))
            .addAnnotations(declarationAnnotations(event))
            .addParameter("token", EVENT_REGISTRATION_TOKEN_CLASS_NAME)
            .apply {
                if (abstract) {
                    addModifiers(KModifier.ABSTRACT)
                } else {
                    addModifiers(modifiers)
                    addCode("%L\n", missingAbiBindingError("event ${event.name} remove"))
                }
            }
            .build(),
    )
}

internal fun KotlinProjectionRenderer.buildMetadataCompanionShell(
    plan: KotlinTypeProjectionPlan,
    staticMethods: List<WinRTMethodDefinition>,
    staticProperties: List<WinRTPropertyDefinition>,
    staticEvents: List<WinRTEventDefinition>,
    normalizeSealedWrapperInputs: Boolean = true,
    scopedFastAbi: Boolean = false,
): TypeSpec =
    TypeSpec.companionObjectBuilder("Metadata")
        .apply {
            // Keep the complete plan and ABI slots; only omit unreferenced public static
            // entry points. Metadata/factories and virtual interface obligations are not
            // ordinary call roots (CsWinRT Discover tracks exposed types separately).
            val projectedStaticMethods = mergedStaticMethods(plan, staticMethods)
                .filter { !isActivationFactoryCreateMethod(plan, it) || retainsFactories(plan) }
                .filter { retainsStaticMember(plan, it.projectedMethodName()) || isActivationFactoryCreateMethod(plan, it) }
            val projectedStaticProperties = mergedStaticProperties(plan, staticProperties)
                .filter { retainsStaticMember(plan, it.name.replaceFirstChar(Char::lowercase)) }
            val projectedStaticEvents = mergedStaticEvents(plan, staticEvents)
                .filter { retainsStaticMember(plan, it.name.replaceFirstChar(Char::lowercase), "add${it.name}", "remove${it.name}") }
            appendMetadataCompanionMembers(this, plan, normalizeSealedWrapperInputs)
            appendFactoryMembers(this, plan, scopedFastAbi)
            projectedStaticMethods.forEach { method ->
                val rendered = renderBoundStaticMethod(plan, method) ?: renderStubMethod(plan.type.qualifiedName, method)
                addFunction(rendered)
                // GuidHelper.Equals takes two read-only GUID pointers. Preserve the original
                // Kotlin value overload without allocating two holders for this comparison.
                if (plan.type.qualifiedName == "Windows.Foundation.GuidHelper" && method.name == "Equals" &&
                    rendered.parameters.size == 2 && rendered.parameters.all { it.type == WINRT_REF_CLASS_NAME.parameterizedBy(GUID_CLASS_NAME) }
                ) {
                    addFunction(FunSpec.builder("equals").addAnnotations(rendered.annotations)
                        .addParameter("target", GUID_CLASS_NAME).addParameter("value", GUID_CLASS_NAME)
                        .returns(Boolean::class).addStatement("return target == value").build())
                }
            }
            addTryOrNullFunctions()
            projectedStaticProperties.forEach {
                addProperty(renderBoundStaticProperty(plan, it) ?: renderStubProperty(plan.type.qualifiedName, it, typesByQualifiedName = plan.typesByQualifiedName))
            }
            projectedStaticEvents.forEach { event ->
                val eventInvokeDescriptor = plan.eventInvokeDescriptors.firstOrNull { it.eventName == event.name && it.isStatic }
                val addBinding = plan.staticMemberBindings.firstOrNull {
                    it.bindingName == "STATIC_${event.name.uppercase()}_ADD_SLOT"
                }
                addEventProperty(
                    owner = this,
                    event = event,
                    eventInvokeDescriptor = eventInvokeDescriptor,
                    abstract = false,
                    slotInterface = addBinding?.slotInterfaceQualifiedName,
                    eventSourceOwnerTypeName = addBinding?.ownerInterfaceQualifiedName,
                    eventSourceObjectReference = addBinding?.let { CodeBlock.of("Metadata.%L()", it.ownerAccessorName) },
                    eventSourceAddSlot = addBinding?.slotCodeBlock(),
                    fallbackToAddRemove = addBinding == null,
                )
                (
                    addBinding?.let { renderStaticEventSourceFunctions(event, eventInvokeDescriptor) }
                        ?: renderBoundStaticEventFunctions(plan, event)
                        ?: renderEventFunctions(event, abstract = false)
                    )
                    .forEach(::addFunction)
            }
        }
        .build()

internal fun mergedStaticMethods(
    plan: KotlinTypeProjectionPlan,
    staticMethods: List<WinRTMethodDefinition>,
): List<WinRTMethodDefinition> = buildList {
    val seen = hashSetOf<StaticMethodSignature>()
    plan.removals?.let { seen.addAll(it.methods) }
    fun include(method: WinRTMethodDefinition) {
        if (seen.add(StaticMethodSignature(method))) {
            add(if (method.isStatic) method else method.copy(isStatic = true))
        }
    }
    staticMethods.forEach(::include)
    for (name in plan.staticInterfaceNames) {
        for (method in plan.typesByQualifiedName[name]?.methods.orEmpty()) {
            if (method.isProjectedCallableMethod()) include(method)
        }
    }
}

internal fun mergedStaticProperties(
    plan: KotlinTypeProjectionPlan,
    staticProperties: List<WinRTPropertyDefinition>,
): List<WinRTPropertyDefinition> {
    val merged = linkedMapOf<Pair<String, String>, WinRTPropertyDefinition>()
    fun add(property: WinRTPropertyDefinition) {
        if (property.name in plan.removals?.properties.orEmpty()) return
        val staticProperty = property.copy(isStatic = true)
        val key = property.name to property.typeName
        merged[key] = merged[key]?.mergeStaticAccessor(staticProperty) ?: staticProperty
    }
    staticProperties.forEach(::add)
    plan.staticInterfaceNames
        .mapNotNull(plan.typesByQualifiedName::get)
        .flatMap(WinRTTypeDefinition::properties)
        .forEach(::add)
    return merged.values.toList()
}

internal fun mergedStaticEvents(
    plan: KotlinTypeProjectionPlan,
    staticEvents: List<WinRTEventDefinition>,
): List<WinRTEventDefinition> {
    val merged = linkedMapOf<String, WinRTEventDefinition>()
    staticEvents.forEach { event ->
        merged.putIfAbsent("${event.name}|${event.delegateTypeName}", event.copy(isStatic = true))
    }
    plan.staticInterfaceNames
        .mapNotNull(plan.typesByQualifiedName::get)
        .flatMap(WinRTTypeDefinition::events)
        .forEach { event ->
            if (event.name in plan.removals?.events.orEmpty()) return@forEach
            merged.putIfAbsent("${event.name}|${event.delegateTypeName}", event.copy(isStatic = true))
        }
    return merged.values.toList()
}

private fun WinRTPropertyDefinition.mergeStaticAccessor(other: WinRTPropertyDefinition): WinRTPropertyDefinition {
    require(name == other.name && typeName == other.typeName) {
        "Can only merge identical static properties: $name:$typeName vs ${other.name}:${other.typeName}"
    }
    return copy(
        isStatic = true,
        getterMethodName = getterMethodName ?: other.getterMethodName,
        setterMethodName = setterMethodName ?: other.setterMethodName,
        getterMethodRowId = listOfNotNull(getterMethodRowId, other.getterMethodRowId).minOrNull(),
        setterMethodRowId = listOfNotNull(setterMethodRowId, other.setterMethodRowId).minOrNull(),
        hasValidAccessors = hasValidAccessors && other.hasValidAccessors,
    )
}

internal fun KotlinProjectionRenderer.renderBoundStaticMethod(
    plan: KotlinTypeProjectionPlan,
    method: WinRTMethodDefinition,
): FunSpec? {
    if (isActivationFactoryCreateMethod(plan, method)) {
        return FunSpec.builder(method.projectedMethodName())
            .addKdoc(kdoc(method))
            .addAnnotations(declarationAnnotations(method))
            .returns(resolveValueTypeName(method.returnTypeName))
            .addCode("return Metadata.wrap(Metadata.__winrtActivate())\n")
            .build()
    }
    val binding = plan.staticMethodBinding(method) ?: return null
    val result = methodResult(plan.type.qualifiedName, method)
    val invocation = renderBoundStaticInvocation(binding, result)
    return FunSpec.builder(method.projectedMethodName())
        .addKdoc(kdoc(method, binding.slotInterfaceQualifiedName))
        .addAnnotations(declarationAnnotations(method, binding.slotInterfaceQualifiedName))
        .addTypeVariables(methodVariables(method))
        .returns(result)
        .addParameters(methodParameters(method))
        .addCode("%L\n", invocation)
        .build()
}

internal fun staticMethodBindingName(
    plan: KotlinTypeProjectionPlan,
    method: WinRTMethodDefinition,
): String = plan.staticMethodBinding(method)?.bindingName ?: "STATIC_${method.abiSlotConstantName(plan.type.methods)}"

internal fun isActivationFactoryCreateMethod(
    plan: KotlinTypeProjectionPlan,
    method: WinRTMethodDefinition,
): Boolean =
    method.name == "create" &&
        method.parameters.isEmpty() &&
        KotlinProjectionCompanionKind.ActivationFactory in plan.companionKinds &&
        method.returnTypeName.let { it == plan.type.qualifiedName || it == plan.type.name }

internal fun KotlinProjectionRenderer.renderBoundStaticProperty(
    plan: KotlinTypeProjectionPlan,
    property: WinRTPropertyDefinition,
): PropertySpec? {
    val getterBinding = plan.staticMemberBindings.firstOrNull {
        it.bindingName == "STATIC_${property.name.uppercase()}_GETTER_SLOT"
    } ?: return null
    val propertyTypeName = property.projectedPropertyTypeName(getterBinding.ownerInterfaceQualifiedName, plan.typesByQualifiedName)
    val propertyType = resolvePropertyType(plan.type.qualifiedName, property, propertyTypeName)
    val builder = PropertySpec.builder(
        property.name.replaceFirstChar(Char::lowercase),
        propertyType,
    ).mutable(!property.isReadOnly)
    val getterInvocation = renderBoundStaticInvocation(getterBinding, resultType = propertyType)
    builder.addKdoc(kdoc(property, getterBinding.slotInterfaceQualifiedName))
    builder.addAnnotations(declarationAnnotations(property, getterBinding.slotInterfaceQualifiedName))
    builder.getter(
        FunSpec.getterBuilder()
            .addCode("%L\n", getterInvocation)
            .build(),
    )
    if (!property.isReadOnly) {
        val setterBinding = plan.staticMemberBindings.firstOrNull {
            it.bindingName == "STATIC_${property.name.uppercase()}_SETTER_SLOT"
        }
        builder.setter(
            FunSpec.setterBuilder()
                .addParameter("value", resolveValueTypeName(propertyTypeName))
                .addCode(
                    "%L\n",
                    setterBinding?.let(::renderBoundStaticInvocation)
                        ?: missingAbiBindingError("static property ${property.name} setter"),
                )
                .build(),
        )
    }
    return builder.build()
}

private fun TypeSpec.Builder.addFactoryInterfaceCache(name: String, iid: String) {
    addObjectReferenceCacheProperty(
        name, IUNKNOWN_REFERENCE_CLASS_NAME,
        CodeBlock.of("%T.get(TYPE_NAME, %T(%S))\n", ACTIVATION_FACTORY_CLASS_NAME, GUID_CLASS_NAME, iid),
    )
}

private fun KotlinProjectionRenderer.appendFactoryMembers(
    builder: TypeSpec.Builder,
    plan: KotlinTypeProjectionPlan,
    scopedFastAbi: Boolean,
) = with(builder) {
    if (KotlinProjectionCompanionKind.StaticInterfaces in plan.companionKinds) {
        val names = InterfaceReferenceNames(plan.staticInterfaceNames, InterfaceReferenceNames.Scope.Static)
        for (binding in plan.staticInterfaceBindings) {
            val iid = binding.iid ?: continue
            val accessor = names.accessor(binding.qualifiedName)
            val cache = names.property(binding.qualifiedName)
            addFactoryInterfaceCache(cache, iid.toString())
            addFunction(
                FunSpec.builder(accessor)
                    .addModifiers(KModifier.INTERNAL)
                    .returns(IUNKNOWN_REFERENCE_CLASS_NAME)
                    .addStatement("return %N", cache)
                    .build(),
            )
        }
    }
    if (!retainsFactories(plan)) return@with
    if (KotlinProjectionCompanionKind.ActivationFactory in plan.companionKinds) {
        addObjectReferenceCacheProperty(
            "_activationFactory", ACTIVATION_FACTORY_REFERENCE_CLASS_NAME,
            CodeBlock.of("%T.get(TYPE_NAME)\n", ACTIVATION_FACTORY_CLASS_NAME),
            PropertySpec.builder("_activationFactory", ACTIVATION_FACTORY_REFERENCE_CLASS_NAME)
                .addModifiers(if (plan.usesFusedOwner()) KModifier.INTERNAL else KModifier.PRIVATE),
        )
        plan.activatableFactoryInterfaceIid?.let { iid ->
            addFactoryInterfaceCache("_factoryInterface", iid.toString())
        }
        if (plan.supportsDirectActivation()) addFunction(directFactory("_activationFactory"))
        renderActivationFactoryCreateFunctions(plan).forEach(::addFunction)
        addFunction(
            FunSpec.builder("__winrtActivate")
                .addModifiers(KModifier.INTERNAL)
                .returns(IINSPECTABLE_REFERENCE_CLASS_NAME)
                .apply {
                    if (plan.activationMarshalingType == WinRTObjectReferenceMarshalingType.Unknown) {
                        addStatement("return _activationFactory.activateDefaultInstance(Metadata.DEFAULT_INTERFACE_IID)")
                    } else {
                        addStatement(
                            "return _activationFactory.activateDefaultInstance(Metadata.DEFAULT_INTERFACE_IID, %T.%L)",
                            WINRT_OBJECT_REFERENCE_MARSHALING_TYPE_CLASS_NAME,
                            plan.activationMarshalingType.name,
                        )
                    }
                }
                .build(),
        )
        if (scopedFastAbi || (plan.fastAbiClassDescriptor == null && plan.instanceMemberBindings.any(plan::supportsScopedActivation))) {
            val type = ClassName(plan.packageName, plan.type.name)
            addFunction(
                FunSpec.builder("__winrtActivateUnpublished")
                    .apply {
                        if (scopedFastAbi || plan.usesFusedOwner()) {
                            tag(RetainReferenceBody::class, RetainReferenceBody)
                        }
                    }
                    .tag(OmitFromFacadeSize::class, OmitFromFacadeSize)
                    .addAnnotation(PublishedApi::class)
                    .addModifiers(KModifier.INTERNAL)
                    .returns(type)
                    .apply {
                        if (plan.usesFusedOwner()) {
                            addStatement("return %T(null, false, 0L, false, _activationFactory)", type)
                        } else {
                            addStatement("val reference = __winrtActivate()")
                            beginControlFlow("try")
                            addStatement("return %T(reference, false)", type)
                            nextControlFlow("catch (failure: Throwable)")
                            beginControlFlow("try")
                            addStatement("reference.close()")
                            nextControlFlow("catch (cleanup: Throwable)")
                            addStatement("failure.addSuppressed(cleanup)")
                            endControlFlow()
                            addStatement("throw failure")
                            endControlFlow()
                        }
                    }
                    .build(),
            )
        }
    }
    if (KotlinProjectionCompanionKind.ComposableFactory in plan.companionKinds) {
        val names = InterfaceReferenceNames(
            plan.composableFactoryBindings.map { it.qualifiedName },
            InterfaceReferenceNames.Scope.Composable,
        )
        plan.composableFactoryBindings.forEach { factory ->
            factory.iid?.let { iid ->
                addFactoryInterfaceCache(names.property(factory.qualifiedName), iid.toString())
            }
        }
        plan.directComposition()?.let { addFunction(directFactory(names.property(it.owner.qualifiedName))) }
        renderComposableFactoryCreateFunctions(plan, names, propertySpecs, derived = false).forEach(::addFunction)
        renderComposableFactoryCreateFunctions(plan, names, propertySpecs, derived = true).forEach(::addFunction)
    }
}

internal fun KotlinProjectionRenderer.renderFactoryConstructors(plan: KotlinTypeProjectionPlan): List<FunSpec> {
    if (!retainsFactories(plan)) return emptyList()
    return plan.activationMethods.map { operation ->
        FunSpec.constructorBuilder()
            .apply {
                if (plan.supportsRawFactory(operation)) {
                    addAnnotation(abiContract("factoryConstructor", metadataSlotExpression(operation.owner, operation.slotName))
                        .addMember("factory = %S", operation.rawEntry).build())
                }
            }
            .addAnnotations(declarationAnnotations(operation.method, operation.owner.qualifiedName, WinRTAttributedFactoryKind.Activatable))
            .addParameters(methodParameters(operation.method))
            .callThisConstructor(
                CodeBlock.of(
                    "%L.%N(%L), kotlin.Unit",
                    operation.constructorReference("Metadata", plan.type.name),
                    operation.factoryEntry,
                    operation.constructorArguments(),
                ),
            )
            .build()
    }
}

private fun KotlinProjectionRenderer.factoryParameters(parameters: List<WinRTParameterDefinition>) =
    parameters.map { it.projectedParameter(resolveValueTypeName(it.typeName), override = true).build() }

internal fun KotlinProjectionRenderer.renderComposableConstructors(plan: KotlinTypeProjectionPlan): List<FunSpec> {
    if (!retainsFactories(plan)) return emptyList()
    return plan.composableMethods.mapNotNull { operation ->
        val userParameters = operation.parameters ?: return@mapNotNull null
        val factory = checkNotNull(operation.composable)
        val factoryName = operation.constructorReference("Metadata", plan.type.name)
        val arguments = operation.constructorArguments()
        val constructor = FunSpec.constructorBuilder()
            .addAnnotations(declarationAnnotations(operation.method, operation.owner.qualifiedName, WinRTAttributedFactoryKind.Composable))
            .addParameters(userParameters.map { it.projectedParameter(resolveValueTypeName(it.typeName), override = false).build() })
        if (!factory.isVisible) constructor.addModifiers(KModifier.PROTECTED)
        if (plan.supportsDerivedComposableConstruction()) {
            val native = operation.constructorReference("nativeObject", "this")
            val composed = operation.constructorReference("_composableReference", "this")
            val metadata = operation.constructorReference("Metadata", plan.type.name)
            constructor.callThisConstructor(CodeBlock.of("%T.Instance", DERIVED_COMPOSED_CLASS_NAME))
            constructor.addCode("if (this::class == %T::class) {\n", ClassName(plan.packageName, plan.type.name))
            constructor.addStatement("    %L = %L.%N(%L)", native, factoryName, operation.factoryEntry, arguments)
            // Exact construction already owns the default interface. Subclasses
            // still resolve their hierarchy slot lazily through the virtual resolver.
            val defaultSlot = plan.fastAbiClassDescriptor?.interfaceSlots?.firstOrNull { it.isDefault }
            if (defaultSlot != null && plan.objectReferenceSurfaceDescriptor?.objectReferencePlans?.any {
                    it.interfaceName == plan.defaultInterfaceName && it.usesDefaultInterfaceObjRef && !it.usesInner &&
                        it.defaultInterfaceHierarchyIndex == defaultSlot.hierarchyOffsetAfterDefault
                } == true && !isRuntimeOwnedMappedTypeName(plan.defaultInterfaceName.orEmpty())
            ) {
                constructor.addStatement("    this._defaultInterfaceCache = %L", native)
            }
            constructor.addStatement("    %T.registerComposableWrapper(this, %L)", COM_WRAPPERS_SUPPORT_CLASS_NAME, native)
            constructor.addCode("} else {\n")
            constructor.addStatement("    %T.ensureInitialized()", WINRT_AUTHORING_SUPPORT_INTRINSIC_CLASS_NAME)
            constructor.addStatement(
                "    %L = %L.%N(this, %L.DEFAULT_INTERFACE_IID%L)",
                composed, factoryName, "${operation.factoryEntry}ForSubclass", metadata,
                if (arguments.isEmpty()) "" else ", $arguments",
            )
            constructor.addStatement("    %L = requireNotNull(%L).instance", native, composed)
            constructor.addCode("}\n")
        } else {
            constructor.callThisConstructor(CodeBlock.of("%L.%N(%L), kotlin.Unit", factoryName, operation.factoryEntry, arguments))
        }
        constructor.build()
    }
}

private fun KotlinProjectionRenderer.prepareFactoryCall(
    plan: KotlinTypeProjectionPlan,
    operation: KotlinProjectionFactoryMethod,
    derived: Boolean = false,
    raw: Boolean = false,
): KotlinProjectionAbiCallPlan {
    val parameters = operation.bindParameters(abiTypesFor(plan.typesByQualifiedName))
    val composable = operation.composable != null
    val result = if (raw) {
        KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.RawAddress, RAW_ADDRESS_CLASS_NAME.canonicalName)
    } else if (composable) {
        KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit")
    } else {
        val reference = KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.InspectableReference, IINSPECTABLE_REFERENCE_CLASS_NAME.canonicalName,
        )
        // Preserve the declared default interface when returning an owning raw reference.
        if (plan.defaultInterfaceIid == null) reference else reference.copy(
            resolvedTypeName = resolveTypeName(plan.type.qualifiedName).toString(),
            sourceTypeKind = plan.type.kind,
            interfaceId = plan.defaultInterfaceIid,
        )
    }
    return requireAbiCallPlan(
        bindingName = operation.bindingName,
        returnBinding = result,
        parameterBindings = if (composable) parameters + composableBaseInterfaceBinding() else parameters,
        suppressHResultCheck = !derived && operation.method.isNoException,
    )
}

internal fun KotlinProjectionRenderer.collectFactoryCallSites(plan: KotlinTypeProjectionPlan) {
    if (!retainsFactories(plan)) return
    for (operation in plan.activationMethods) {
        collectCallSite(prepareFactoryCall(plan, operation))
        if (plan.supportsRawFactory(operation)) collectCallSite(prepareFactoryCall(plan, operation, raw = true))
    }
    for (operation in plan.composableMethods) {
        if (operation.parameters == null) continue
        collectCallSite(prepareFactoryCall(plan, operation), callerOwnedResultType = WINRT_COMPOSABLE_FACTORY_RESULT_CLASS_NAME)
        if (plan.supportsDerivedComposableConstruction()) {
            collectCallSite(prepareFactoryCall(plan, operation, derived = true),
                callerOwnedResultType = WINRT_COMPOSABLE_FACTORY_RESULT_CLASS_NAME)
        }
    }
}

internal fun KotlinProjectionRenderer.renderActivationFactoryCreateFunctions(plan: KotlinTypeProjectionPlan): List<FunSpec> =
    plan.activationMethods.flatMap { operation ->
        val target = if (plan.activatableFactoryInterfaceIid != null) "_factoryInterface" else "_activationFactory"
        val slot = metadataSlotExpression(operation.owner.qualifiedName, operation.slotName)
        val invocation = renderInlineAbiInvocation(
            target, slot, prepareFactoryCall(plan, operation),
        )
        val normal = FunSpec.builder(operation.factoryEntry)
            .addModifiers(KModifier.INTERNAL)
            .addParameters(factoryParameters(operation.method.parameters))
            .returns(IINSPECTABLE_REFERENCE_CLASS_NAME)
            .addCode("%L\n", invocation)
            .build()
        if (!plan.supportsRawFactory(operation)) return@flatMap listOf(normal)
        val raw = FunSpec.builder(operation.rawEntry)
            .tag(OmitFromFacadeSize::class, OmitFromFacadeSize)
            .addModifiers(KModifier.INTERNAL)
            .addAnnotation(PublishedApi::class)
            .addAnnotation(ClassName(RAW_ADDRESS_CLASS_NAME.packageName, "InternalWinRTApi"))
            .addAnnotation(abiContract("rawFactory", slot).build())
            .addParameters(normal.parameters)
            .returns(RAW_ADDRESS_CLASS_NAME)
            .apply {
                val call = prepareFactoryCall(plan, operation, raw = true)
                val parameter = normal.parameters.singleOrNull()
                if (parameter != null && parameter.type == String::class.asClassName() &&
                    call.parameterBindings.single().typeBinding.kind == KotlinProjectionAbiValueKind.String) {
                    addStatement("return %M(this._factoryInterface, %L, %N)",
                        MemberName(RAW_ADDRESS_CLASS_NAME.packageName, "winRTActivateRawString"), slot, parameter)
                } else {
                    // The COM_REFERENCE output recipe rolls back partial results on failure.
                    addCode(renderInlineAbiInvocation(target, slot, call))
                }
            }
            .build()
        listOf(normal, raw)
    }

private val KotlinProjectionFactoryMethod.factoryEntry get() =
    if (composable == null) "__winrtFactory_$name" else "__winrtCompose_$name"

private val KotlinProjectionFactoryMethod.rawEntry get() = "__winrtActivateRaw_$name"

private fun KotlinTypeProjectionPlan.supportsRawFactory(operation: KotlinProjectionFactoryMethod) =
    type.isSealedType && supportsDirectActivation() && activatableFactoryInterfaceIid != null &&
        !operation.method.isNoException && operation.method.parameters.isNotEmpty()

private fun KotlinProjectionRenderer.renderComposableFactoryCreateFunctions(
    plan: KotlinTypeProjectionPlan,
    names: InterfaceReferenceNames,
    properties: List<PropertySpec>,
    derived: Boolean,
): List<FunSpec> {
    if (derived && !plan.supportsDerivedComposableConstruction()) return emptyList()
    return plan.composableMethods.mapNotNull { operation ->
        val parameters = operation.entryParameters ?: return@mapNotNull null
        val slot = metadataSlotExpression(operation.owner, operation.slotName)
        // Kotlin resolves a property or argument before an imported type in an expression.
        val shadowed = properties.any { it.name == operation.owner.name } || parameters.any { it.name == operation.owner.name }
        val reference = if (shadowed) CodeBlock.of("%L", slot.toString()) else slot
        val cache = names.property(operation.owner.qualifiedName)
        FunSpec.builder(if (derived) "${operation.factoryEntry}ForSubclass" else operation.factoryEntry)
            .addModifiers(KModifier.INTERNAL)
            .apply {
                if (derived) {
                    addParameter("value", ANY)
                    addParameter("outerInterfaceId", GUID_CLASS_NAME)
                }
            }
            .addParameters(factoryParameters(parameters))
            .returns(if (derived) WINRT_COMPOSABLE_OBJECT_REFERENCE_CLASS_NAME else IINSPECTABLE_REFERENCE_CLASS_NAME)
            .addCode("%L\n", renderComposableFactoryInvocation(plan, operation, cache, reference, derived))
            .build()
    }
}

private fun KotlinProjectionRenderer.renderComposableFactoryInvocation(
    plan: KotlinTypeProjectionPlan,
    operation: KotlinProjectionFactoryMethod,
    cacheProperty: String,
    slot: CodeBlock,
    derived: Boolean,
): CodeBlock {
    val support = modulePlatformAbiCalls ?: inlineOnlyModulePlatformAbiCallSupport()
    val invocation = composeTypedProjectionCallSite(
        callPlan = prepareFactoryCall(plan, operation, derived),
        callSiteSupport = support,
        callerOwnedResultType = WINRT_COMPOSABLE_FACTORY_RESULT_CLASS_NAME,
    )
    val call = support.typedInvocation(
        referenceExpression = "__factory",
        slotExpression = slot,
        invocation = invocation,
    )
    val code = CodeBlock.builder()
        .add("val __factory = %L\n", cacheProperty)
    if (derived) {
        return code
            .add(
                "return %T.createComposableCCWForObject(value, outerInterfaceId, DEFAULT_INTERFACE_IID) { __baseInterface ->\n",
                COM_WRAPPERS_SUPPORT_CLASS_NAME,
            )
            .indent()
            .add("%L\n", call)
            .unindent()
            .add("}\n")
            .build()
    }
    return code
        .add("val __baseInterface = %T.nullPointer\n", PLATFORM_ABI_CLASS_NAME)
        .add("val __factoryResult = %L\n", call)
        .add("return %T.attachComposableFactoryResult(__factoryResult, DEFAULT_INTERFACE_IID", COM_WRAPPERS_SUPPORT_CLASS_NAME)
        .apply {
            if (plan.activationMarshalingType != WinRTObjectReferenceMarshalingType.Unknown) {
                add(
                    ", %T.%L",
                    WINRT_OBJECT_REFERENCE_MARSHALING_TYPE_CLASS_NAME,
                    plan.activationMarshalingType.name,
                )
            }
        }
        .add(")\n")
        .build()
}

private fun KotlinTypeProjectionPlan.hasRuntimeClassMetadata(): Boolean =
    declarationKind == KotlinProjectionDeclarationKind.Class &&
        KotlinProjectionSpecializationKind.StaticClass !in specializationKinds &&
        KotlinProjectionSpecializationKind.AttributeClass !in specializationKinds

internal fun KotlinTypeProjectionPlan.hasDirectRuntimeClassDefault(): Boolean =
    hasRuntimeClassMetadata() && type.kind == WinRTTypeKind.RuntimeClass && type.genericParameterCount == 0 &&
        interfaceIid == null && defaultInterfaceIid != null &&
        defaultInterfaceName?.let { '<' !in it && typesByQualifiedName[it]?.iid == defaultInterfaceIid } == true

internal fun KotlinTypeProjectionPlan.registrationFactory(demand: NativeInstanceMemberDemand?): Factory = when {
    demand?.identityOnly == true -> Factory.None
    declarationKind == KotlinProjectionDeclarationKind.Interface -> Factory.Interface
    usesUnpublishedSealedRuntimeClassFactory() -> Factory.SealedRuntimeClass
    else -> Factory.RuntimeClass
}

internal fun KotlinTypeProjectionPlan.registeredMarshalingType(): WinRTObjectReferenceMarshalingType? =
    activationMarshalingType.takeIf { type.isSealedType && it != WinRTObjectReferenceMarshalingType.Unknown }

internal fun KotlinProjectionRenderer.appendMetadataCompanionMembers(
    builder: TypeSpec.Builder,
    plan: KotlinTypeProjectionPlan,
    normalizeSealedWrapperInputs: Boolean = true,
) {
    val projectedClassName = ClassName(plan.packageName, plan.type.name)
    builder.addProperty(
        PropertySpec.builder("TYPE_NAME", String::class)
            .addModifiers(KModifier.CONST)
            .initializer("%S", plan.type.qualifiedName)
            .build(),
    )
    if (!useInterfaceProjectionArtifacts) {
        builder.addTypeShapeProperties(plan)
    }
    plan.interfaceIid?.let { iid ->
        builder.addProperty(
            PropertySpec.builder("IID", GUID_CLASS_NAME)
                .initializer("%T(%S)", GUID_CLASS_NAME, iid.toString())
                .build(),
        )
        if (plan.declarationKind == KotlinProjectionDeclarationKind.Interface && canRenderInterfaceWrapper(plan)) {
            val typeHandleInitializer = if (plan.type.qualifiedName in projectedInterfaceCcwInputTypeNames) {
                CodeBlock.of(
                    "%T(%S, IID).also({ %T.%L() })",
                    WINRT_TYPE_HANDLE_CLASS_NAME,
                    projectedClassName.canonicalName,
                    winRTProjectedInterfaceCcwFactoriesClassName(supportOwnerIdentity),
                    projectedInterfaceCcwRegisterFunctionName(plan.type.qualifiedName),
                )
            } else {
                CodeBlock.of(
                    "%T(%S, IID)",
                    WINRT_TYPE_HANDLE_CLASS_NAME,
                    projectedClassName.canonicalName,
                )
            }
            builder.addProperty(
                PropertySpec.builder("TYPE_HANDLE", WINRT_TYPE_HANDLE_CLASS_NAME)
                    .initializer(typeHandleInitializer)
                    .build(),
            )
        }
    }
    if (plan.declarationKind == KotlinProjectionDeclarationKind.Class &&
        KotlinProjectionSpecializationKind.StaticClass !in plan.specializationKinds &&
        KotlinProjectionSpecializationKind.AttributeClass !in plan.specializationKinds) {
        builder.addFunction(
            FunSpec.builder("acquireInterface")
                .addModifiers(KModifier.INTERNAL)
                .addParameter("instance", IINSPECTABLE_REFERENCE_CLASS_NAME)
                .addParameter("iid", GUID_CLASS_NAME)
                .returns(IUNKNOWN_REFERENCE_CLASS_NAME)
                .addCode(
                    "return %M(instance, iid)\n",
                    ACQUIRE_INTERFACE_REFERENCE_FUNCTION_NAME,
                )
                .build(),
        )
    }
    plan.defaultInterfaceName?.let { interfaceName ->
        builder.addProperty(
            PropertySpec.builder("DEFAULT_INTERFACE", String::class)
                .addModifiers(KModifier.CONST)
                .initializer("%S", interfaceName)
                .build(),
        )
    }
    plan.defaultInterfaceIid?.let { iid ->
        builder.addProperty(
            PropertySpec.builder("DEFAULT_INTERFACE_IID", GUID_CLASS_NAME)
                .initializer("%T(%S)", GUID_CLASS_NAME, iid.toString())
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("acquireDefaultInterface")
                .addParameter("instance", IINSPECTABLE_REFERENCE_CLASS_NAME)
                .returns(IUNKNOWN_REFERENCE_CLASS_NAME)
                .addCode(
                    CodeBlock.of("return acquireInterface(instance, DEFAULT_INTERFACE_IID)\n"),
                )
                .build(),
        )
    }
    // Cache secondary IIDs once, just as the former interface companions did.
    // The Guid lowering replaces each literal constructor with prepared ABI words.
    plan.implementedInterfaceBindings.forEachIndexed { index, binding ->
        if (binding.qualifiedName in plan.omittedInterfaces && binding.iid != null) {
            builder.addProperty(PropertySpec.builder("exclusiveIid$index", GUID_CLASS_NAME)
                .addModifiers(KModifier.PRIVATE)
                .initializer("%T(%S)", GUID_CLASS_NAME, binding.iid.toString())
                .build())
        }
    }
    val sealedFactory = plan.usesUnpublishedSealedRuntimeClassFactory()
    val fusedArgument = if (plan.usesFusedOwner()) {
        CodeBlock.of(", { bits, canonical -> %T(null, false, bits, canonical) }", projectedClassName)
    } else CodeBlock.of("")
    fun wrapperInput(name: String) = if (sealedFactory && normalizeSealedWrapperInputs) plan.wrapperInput(name) else CodeBlock.of("%L", name)
    val knownSealedMarshaling = plan.registeredMarshalingType() != null
    fun sealedPolicy() = if (knownSealedMarshaling) CodeBlock.of("MARSHALING_TYPE")
        else CodeBlock.of("%T.Unknown", WINRT_OBJECT_REFERENCE_MARSHALING_TYPE_CLASS_NAME)
    if (plan.hasRuntimeClassMetadata() && plan.type.genericParameterCount == 0 && plan.defaultInterfaceIid != null) {
        builder.addProperty(
            PropertySpec.builder("TYPE_HANDLE", WINRT_TYPE_HANDLE_CLASS_NAME)
                .initializer("%T(TYPE_NAME, DEFAULT_INTERFACE_IID)", WINRT_TYPE_HANDLE_CLASS_NAME)
                .build(),
        )
        if (knownSealedMarshaling) {
            // CsWinRT's sealed ComWrappers callback carries the class's known
            // IID and marshaling policy into object-reference initialization.
            builder.addProperty(
                PropertySpec.builder("MARSHALING_TYPE", WINRT_OBJECT_REFERENCE_MARSHALING_TYPE_CLASS_NAME)
                    .addAnnotation(PublishedApi::class)
                    .addModifiers(KModifier.INTERNAL)
                    .initializer("%T.%L", WINRT_OBJECT_REFERENCE_MARSHALING_TYPE_CLASS_NAME, plan.activationMarshalingType.name)
                    .build(),
            )
        }
        if (plan.usesFusedOwner()) {
            builder.addFunction(
                FunSpec.builder("wrapOwnedAfterCandidateMiss")
                    .addAnnotation(PublishedApi::class)
                    .addModifiers(KModifier.INTERNAL)
                    .addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
                    .returns(projectedClassName)
                    .tag(RetainReferenceBody::class, RetainReferenceBody)
                    .addStatement(
                        "return %T.wrapOwnedFusedRuntimeClass(pointer, %T::class, true%L)",
                        COM_WRAPPERS_SUPPORT_CLASS_NAME, projectedClassName, fusedArgument,
                    )
                    .build(),
            )
        }
        if (sealedFactory || knownSealedMarshaling) {
            // Keep reference construction on the cache-miss path, as in the
            // CsWinRT sealed CreateObject callback. ABI callers need only the
            // raw pointer; they need not carry factory temporaries in their GC frame.
            builder.addFunction(
                FunSpec.builder("wrapOwned")
                    .addAnnotation(ClassName("io.github.composefluent.winrt.runtime", "InternalWinRTApi"))
                    .addModifiers(KModifier.PUBLIC)
                    .addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
                    .returns(projectedClassName)
                    .apply {
                        if (sealedFactory) {
                            // A call from the companion requests the same private constructor
                            // bridge from the JVM compiler for both projection artifacts.
                            tag(RetainReferenceBody::class, RetainReferenceBody)
                            addStatement(
                                "return %T.wrapOwnedSealedRuntimeClass(pointer, TYPE_HANDLE, %L, %T::class%L) { reference -> %T(reference, false) }",
                                COM_WRAPPERS_SUPPORT_CLASS_NAME, sealedPolicy(), projectedClassName, fusedArgument, projectedClassName,
                            )
                        } else {
                            addStatement("return wrap(%T(pointer.asRawComPtr(), DEFAULT_INTERFACE_IID, MARSHALING_TYPE))", IINSPECTABLE_REFERENCE_CLASS_NAME)
                        }
                    }
                    .build(),
            )
        }
    }
    if (plan.hasRuntimeClassMetadata()) {
        builder.addInitializerBlock(
            CodeBlock.builder()
                .add(
                    "%T.ensureInitialized()\n",
                    WINRT_PROJECTION_SUPPORT_INTRINSIC_CLASS_NAME,
                )
                .apply {
                    // The typed descriptor below publishes the default interface,
                    // base and IID independently of dynamic object construction.
                    val factory = plan.registrationFactory(nativeInstanceMemberDemand)
                    if (factory == Factory.None) return@apply
                    if (factory == Factory.SealedRuntimeClass) {
                        add(
                            "%T.registerSealedRuntimeClassFactory(TYPE_HANDLE, %L%L) { instance, registerIdentity -> %T(%L, registerIdentity) }\n",
                            COM_WRAPPERS_SUPPORT_CLASS_NAME, sealedPolicy(), fusedArgument, projectedClassName, wrapperInput("instance"),
                        )
                    } else {
                        add(
                            "%T.registerRuntimeClassFactory(TYPE_NAME) { instance -> %T(instance, kotlin.Unit) }\n",
                            COM_WRAPPERS_SUPPORT_CLASS_NAME, projectedClassName,
                        )
                    }
                }
                .apply {
                    val name = plan.defaultInterfaceName
                    val signature = name?.let {
                        plan.typesByQualifiedName[it]?.iid
                            ?.let { iid -> CodeBlock.of("%S", WinRTTypeSignature.guid(iid).render()) }
                            ?: abiTypeSignature(renderAbiTypeBinding(it, plan.typesByQualifiedName, plan.type.namespace))
                                ?.let { signature -> CodeBlock.of("%L.render()", signature) }
                    }
                    val register = runtimeClassRegistration
                    if (register != null && plan.hasDirectRuntimeClassDefault()) {
                        add(
                            "%M(%T::class, TYPE_HANDLE, %S, %T::class, DEFAULT_INTERFACE, %L)\n",
                            register, projectedClassName, plan.type.baseTypeName.orEmpty(),
                            resolveTypeName(plan.defaultClassName(requireNotNull(name))), requireNotNull(signature),
                        )
                        return@apply
                    }

                    add(
                        "%T.registerCustomAbiTypeMapping(%T::class, %T::class, TYPE_NAME, isRuntimeClass = true)\n",
                        PROJECTIONS_CLASS_NAME, projectedClassName, projectedClassName,
                    )
                    if (name == null) return@apply
                    if (signature != null) {
                        add("%T.registerDefaultInterfaceTypeName(TYPE_NAME, DEFAULT_INTERFACE, %L)\n", PROJECTIONS_CLASS_NAME, signature)
                    } else {
                        add("%T.registerDefaultInterfaceTypeName(TYPE_NAME, DEFAULT_INTERFACE)\n", PROJECTIONS_CLASS_NAME)
                    }
                    if ('<' !in name && plan.defaultInterfaceIid != null) {
                        add(
                            "%T.registerDefaultInterfaceType(%T::class, %T::class, DEFAULT_INTERFACE_IID)\n",
                            PROJECTIONS_CLASS_NAME, projectedClassName, resolveTypeName(plan.defaultClassName(name)),
                        )
                    }
                }
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("wrap")
                .addParameter("instance", IINSPECTABLE_REFERENCE_CLASS_NAME)
                .returns(projectedClassName)
                .addCode(
                    "return %T.%L(instance, %T::class) { reference -> %T(%L, %L) }\n",
                    COM_WRAPPERS_SUPPORT_CLASS_NAME,
                    when {
                        sealedFactory -> "wrapGeneratedSealedRuntimeClass"
                        plan.type.isSealedType -> "wrapSealedRuntimeClass"
                        else -> "wrapRuntimeClass"
                    },
                    projectedClassName,
                    projectedClassName,
                    wrapperInput("reference"),
                    if (sealedFactory) "false" else "kotlin.Unit",
                )
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("wrap")
                .addParameter("instance", IUNKNOWN_REFERENCE_CLASS_NAME)
                .returns(projectedClassName)
                .addCode("return wrap(instance.asInspectable())\n")
                .build(),
        )
    }
    if (plan.declarationKind == KotlinProjectionDeclarationKind.Interface && canRenderInterfaceWrapper(plan)) {
        // Generic interface projections need their type arguments at the call site, so they
        // cannot be registered as an erased RCW factory. Closed/non-generic interface wrappers
        // can be projected from an untyped object callback through the same factory used by
        // Metadata.wrap(). This keeps CastExtensions.asWinRT aligned with the generated wrapper
        // surface instead of falling back to SingleInterfaceOptimizedObject.
        if (plan.type.genericParameterCount == 0 && plan.registrationFactory(nativeInstanceMemberDemand) == Factory.Interface) {
            builder.addInitializerBlock(
                CodeBlock.of(
                    "%T.registerInterfaceProjectionFactory(TYPE_HANDLE) { instance -> NativeProjection(instance) }\n",
                    COM_WRAPPERS_SUPPORT_CLASS_NAME,
                ),
            )
        }
        builder.addFunction(
            FunSpec.builder("wrap")
                .apply {
                    addTypeVariables(plan.type.projectedTypeVariables())
                }
                .addParameter("instance", IUNKNOWN_REFERENCE_CLASS_NAME)
                .returns(plan.projectedSelfTypeName())
                .apply {
                    addCode(
                        "return NativeProjection%L(instance)\n",
                        if (plan.type.genericParameterCount == 0) {
                            ""
                        } else {
                            plan.type.projectedTypeVariables().joinToString(", ", "<", ">")
                        },
                    )
                }
                .build(),
        )
    }
    plan.abiSlotBindings
        .filterNot { suppressProjectedMemberSlotConstants && mappedTypeByAbiName(plan.type.qualifiedName) == null }
        .forEach { binding ->
        builder.addProperty(
            PropertySpec.builder(binding.constantName, Int::class)
                .addModifiers(KModifier.CONST)
                .initializer("%L", binding.slot)
                .build(),
        )
    }
    val abiSlotBindingNames = plan.abiSlotBindings.mapTo(mutableSetOf()) { it.constantName }
    plan.instanceMemberBindings
        .filterNot { it.bindingName in abiSlotBindingNames }
        .filterNot(KotlinProjectionInstanceMemberBinding::isRuntimeOwnedMappedBinding)
        .filterNot(KotlinProjectionInstanceMemberBinding::isMappedRuntimeHelperBinding)
        .filterNot { suppressProjectedMemberSlotConstants && it.slot != null }
        .filterNot { binding ->
            plan.requiredInterfaceAugmentationDescriptor?.mappedAugmentationMembers.orEmpty().contains("INotifyPropertyChanged") &&
                mappedTypeByAbiName(binding.ownerInterfaceQualifiedName.substringBefore('<').removeSuffix("?"))?.descriptionName == "INotifyPropertyChanged"
        }
        .forEach { binding ->
        builder.addProperty(
            PropertySpec.builder(binding.bindingName, Int::class)
                .apply {
                    if (binding.slot != null) {
                        addModifiers(KModifier.CONST)
                        initializer("%L", binding.slot)
                    } else {
                        initializer("%L", metadataSlotExpression(binding.slotInterfaceQualifiedName, binding.slotConstantName))
                    }
                }
                .build(),
        )
    }
    plan.staticMemberBindings
        .filterNot { suppressProjectedMemberSlotConstants && it.slot != null }
        .forEach { binding ->
        builder.addProperty(
            PropertySpec.builder(binding.bindingName, Int::class)
                .apply {
                    if (binding.slot != null) {
                        addModifiers(KModifier.CONST)
                        initializer("%L", binding.slot)
                    } else {
                        initializer("%L", metadataSlotExpression(binding.slotInterfaceQualifiedName, binding.slotConstantName))
                    }
                }
                .build(),
        )
    }
}

internal fun KotlinProjectionStaticMemberBinding.slotCodeBlock(): CodeBlock =
    slot?.let { CodeBlock.of("%L", it) } ?: CodeBlock.of("%L", bindingName)

internal fun KotlinProjectionStaticMemberBinding.slotExpressionString(): String =
    slot?.toString() ?: bindingName

internal fun KotlinProjectionRenderer.canRenderInterfaceWrapper(plan: KotlinTypeProjectionPlan): Boolean =
    canRenderInterfaceProxy(plan)

internal fun eventSourceCreateFunctionName(eventType: String, ownerType: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("$eventType\t$ownerType".toByteArray(StandardCharsets.UTF_8))
    return "createEvent_${digest.take(8).joinToString("") { byte -> "%02x".format(byte) }}"
}

internal fun sharedEventHandlerInboundCallSiteFunctionName(
    eventType: String,
    supportOwnerIdentity: String? = null,
): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("${supportOwnerIdentity.orEmpty()}\t$eventType".toByteArray(StandardCharsets.UTF_8))
    return "invokeEvent_${digest.take(8).joinToString("") { byte -> "%02x".format(byte) }}"
}

internal fun eventSourceOwnerHelperName(
    ownerType: String,
    eventType: String,
    supportOwnerIdentity: String? = null,
): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("$ownerType\t$eventType".toByteArray(StandardCharsets.UTF_8))
    val baseName = "WinRTEventProjectionHelper_${(digest[0].toInt() and 15).toString(16).padStart(2, '0')}"
    val suffix = winRTSupportOwnerIdentifierSuffix(supportOwnerIdentity) ?: return baseName
    return "${baseName}_$suffix"
}

private fun composableBaseInterfaceBinding(): KotlinProjectionAbiParameterBinding =
    KotlinProjectionAbiParameterBinding(
        name = "__baseInterface",
        typeBinding = KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.RawAddress,
            RAW_ADDRESS_CLASS_NAME.canonicalName,
        ),
    )

private fun directFactory(property: String) =
    FunSpec.builder("__winrtDirectFactory")
        .tag(OmitFromFacadeSize::class, OmitFromFacadeSize)
        .addAnnotation(PublishedApi::class)
        .addModifiers(KModifier.INTERNAL)
        .returns(IUNKNOWN_REFERENCE_CLASS_NAME)
        .addStatement("return %L", property)
        .build()

internal fun KotlinTypeProjectionPlan.supportsDirectActivation() =
    defaultInterfaceIid != null && type.genericParameterCount == 0 &&
        KotlinProjectionCompanionKind.ActivationFactory in companionKinds &&
        composableFactoryBindings.isEmpty() &&
        (type.isSealedType || supportsScopedFastAbiActivation() || instanceMemberBindings.any(::supportsScopedActivation))

internal fun KotlinTypeProjectionPlan.directComposition() =
    if (fastAbiClassDescriptor == null || defaultInterfaceIid == null || type.genericParameterCount != 0 ||
        KotlinProjectionCompanionKind.ActivationFactory in companionKinds) null
    else composableMethods.singleOrNull { it.parameters?.isEmpty() == true && it.composable?.iid != null }
