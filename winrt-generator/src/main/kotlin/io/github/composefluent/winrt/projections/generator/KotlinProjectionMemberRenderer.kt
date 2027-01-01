package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTAbiMarshalerPlanDescriptor
import io.github.composefluent.winrt.metadata.WinRTFundamentalType
import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.isWinRTObjectTypeName
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue
import io.github.composefluent.winrt.metadata.WinRTProjectedAttributeDescriptor
import io.github.composefluent.winrt.metadata.metadataParameterCategoryFor
import io.github.composefluent.winrt.metadata.projectedPropertyTypeName
import io.github.composefluent.winrt.metadata.isWinRTVoidTypeName
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterizedTypeName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.asClassName

private val winRTMetadataType = ClassName("io.github.composefluent.winrt.runtime", "WinRTMetadataType")

internal fun TypeSpec.Builder.addWinRTMetadataIdentity(type: WinRTTypeDefinition) {
    if (type.kind == WinRTTypeKind.Unknown) return
    // WinRTMetadataLoader splits the backtick suffix from the definition name.
    val arity = type.genericParameterCount
    val metadataName = if (arity == 0) type.qualifiedName else "${type.qualifiedName}`$arity"
    addAnnotation(
        AnnotationSpec.builder(winRTMetadataType)
            .tag(OmitFromFacadeSize::class, OmitFromFacadeSize)
            .addMember("name = %S", metadataName)
            .addMember("kind = %T.Kind.%L", winRTMetadataType, type.kind.name)
            .build(),
    )
}

internal fun KotlinProjectionRenderer.applyCommonTypeShape(
    builder: TypeSpec.Builder,
    plan: KotlinTypeProjectionPlan,
    addModifiers: Boolean = true,
    emitKotlinSealed: Boolean = true,
) {
    builder.addModifiers(renderVisibility(plan.visibility))
    builder.addWinRTMetadataIdentity(plan.type)
    // Keep closed WinMD signatures available across separate projection compilations.
    // Generic delegate IID construction needs the signature even for types that do not
    // participate in this module's projection-registration table.
    plan.guidSignatureDescriptor?.signatureFragment?.takeIf(String::isNotBlank)?.let { signature ->
        builder.addAnnotation(
            AnnotationSpec.builder(ClassName("io.github.composefluent.winrt.runtime", "WindowsRuntimeType"))
                .addMember("guidSignature = %S", signature)
                .build(),
        )
    }
    if (plan.declarationKind == KotlinProjectionDeclarationKind.Interface) {
        builder.addAnnotation(WINRT_PROJECTED_INTERFACE_CLASS_NAME)
    }
    builder.addTypeVariables(plan.type.projectedTypeVariables())
    builder.addKdoc(kdoc(plan.type))
    builder.addAnnotations(declarationAnnotations(plan.type, attributes = plan.projectedAttributes))
    if (addModifiers) {
        plan.modifiers.forEach { modifier ->
            when (modifier) {
                KotlinProjectionModifier.Sealed -> if (emitKotlinSealed) builder.addModifiers(KModifier.SEALED)
                KotlinProjectionModifier.Static -> Unit
            }
        }
    }
}

internal fun renderProjectedAttributeAnnotation(
    attribute: WinRTProjectedAttributeDescriptor,
    types: Map<String, WinRTTypeDefinition> = emptyMap(),
): AnnotationSpec? =
    when (attribute.projectedTypeName) {
        "System.Runtime.Versioning.SupportedOSPlatform" -> {
            val platform = attribute.arguments.firstOrNull()?.stringValue ?: return null
            AnnotationSpec.builder(WINRT_SUPPORTED_OS_PLATFORM_CLASS_NAME)
                .addMember("%S", platform)
                .build()
        }
        "Windows.Foundation.Metadata.ContractVersion" -> {
            val contract = attribute.arguments.getOrNull(0)?.contractNameValue() ?: return null
            val version = (attribute.arguments.getOrNull(1) as? WinRTCustomAttributeValue.IntegralValue)?.value ?: return null
            AnnotationSpec.builder(WINRT_CONTRACT_VERSION_CLASS_NAME)
                .addMember("contract = %S", contract)
                .addMember("version = %LL", version)
                .build()
        }
        "Windows.Foundation.Metadata.Experimental" ->
            AnnotationSpec.builder(WINRT_EXPERIMENTAL_CLASS_NAME).build()
        "System.AttributeUsage" -> {
            val targets = when (val value = attribute.arguments.firstOrNull()) {
                is WinRTCustomAttributeValue.EnumValue -> value.value
                is WinRTCustomAttributeValue.IntegralValue -> value.value
                else -> return null
            }
            val allowMultiple = attribute.allowsMultipleApplications()
            AnnotationSpec.builder(WINRT_ATTRIBUTE_USAGE_CLASS_NAME)
                .addMember("targets = %LL", targets)
                .addMember("allowMultiple = %L", allowMultiple)
                .build()
        }
        "Windows.Foundation.Metadata.DefaultOverload" ->
            AnnotationSpec.builder(WINRT_DEFAULT_OVERLOAD_CLASS_NAME).build()
        "Windows.Foundation.Metadata.Overload" -> {
            val name = attribute.arguments.firstOrNull()?.stringValue ?: return null
            AnnotationSpec.builder(WINRT_OVERLOAD_CLASS_NAME)
                .addMember("%S", name)
                .build()
        }
        else -> renderGeneratedWinRTAttributeAnnotation(attribute, types)
    }

private fun renderGeneratedWinRTAttributeAnnotation(
    attribute: WinRTProjectedAttributeDescriptor,
    types: Map<String, WinRTTypeDefinition>,
): AnnotationSpec? {
    val attributeTypeName = attribute.metadataTypeName.takeIf { it.endsWith("Attribute") }
        ?: "${attribute.projectedTypeName}Attribute"
    val definition = types[attributeTypeName]
    val constructor = definition?.attributeConstructor()
    return AnnotationSpec.builder(projectionClassNameForQualifiedName(attributeTypeName))
        .apply {
            attribute.arguments.forEachIndexed { index, value ->
                val expected = constructor?.parameters?.getOrNull(index)?.typeName
                val rendered = renderGeneratedAttributeValue(value, types, expected) ?: return null
                addMember("%L", rendered)
            }
            attribute.namedArguments.forEach { argument ->
                val expected = definition?.fields?.firstOrNull { it.name == argument.name }?.typeName
                    ?: definition?.properties?.firstOrNull { it.name == argument.name }?.typeName
                val rendered = renderGeneratedAttributeValue(argument.value, types, expected) ?: return null
                addMember("%N = %L", argument.name, rendered)
            }
        }
        .build()
}

private fun WinRTCustomAttributeValue.contractNameValue(): String? =
    when (this) {
        is WinRTCustomAttributeValue.StringValue -> value
        is WinRTCustomAttributeValue.TypeValue -> typeName
        else -> null
    }

private fun renderGeneratedAttributeValue(
    value: WinRTCustomAttributeValue,
    types: Map<String, WinRTTypeDefinition>,
    expected: String?,
): CodeBlock? =
    when (value) {
        is WinRTCustomAttributeValue.StringValue -> CodeBlock.of("%S", value.value.orEmpty())
        is WinRTCustomAttributeValue.TypeValue -> value.typeName?.let { name ->
            val type = when {
                isWinRTObjectTypeName(name) -> ANY
                else -> winRTFundamentalTypeForName(name)?.toProjectionTypeName() ?: projectionClassNameForQualifiedName(name)
            }
            CodeBlock.of("%T::class", type)
        }
        is WinRTCustomAttributeValue.BooleanValue -> CodeBlock.of("%L", value.value)
        is WinRTCustomAttributeValue.IntegralValue -> if (expected?.let(::winRTFundamentalTypeForName) == WinRTFundamentalType.Char) {
            CodeBlock.of("'\\u%L'", value.value.toString(16).padStart(4, '0'))
        } else attributeIntegralLiteral(value.value, types[expected]?.enumUnderlyingType)
        is WinRTCustomAttributeValue.FloatingPointValue -> if (expected?.let(::winRTFundamentalTypeForName) == WinRTFundamentalType.Float) {
            CodeBlock.of("%Lf", value.value.toFloat())
        } else CodeBlock.of("%L", value.value)
        is WinRTCustomAttributeValue.EnumValue -> attributeIntegralLiteral(value.value, types[expected ?: value.enumTypeName]?.enumUnderlyingType)
        is WinRTCustomAttributeValue.ArrayValue -> {
            val element = expected?.removePrefix("Array<")?.removeSuffix(">")
            val values = value.values.map { renderGeneratedAttributeValue(it, types, element) ?: return null }
            CodeBlock.builder()
                .add("[")
                .apply {
                    values.forEachIndexed { index, rendered ->
                        if (index > 0) add(", ")
                        add("%L", rendered)
                    }
                }
                .add("]")
                .build()
        }
        WinRTCustomAttributeValue.NullValue -> null
    }

internal fun KotlinProjectionRenderer.renderVisibility(visibility: KotlinProjectionVisibility): KModifier = when (visibility) {
    KotlinProjectionVisibility.Public -> KModifier.PUBLIC
    KotlinProjectionVisibility.Internal -> KModifier.INTERNAL
}

internal fun KotlinProjectionRenderer.renderInterfaceMethod(owner: String, method: WinRTMethodDefinition): FunSpec {
    val objectShape = runtimeObjectMethodShape(method)
    return FunSpec.builder(objectShape?.name ?: method.projectedMethodName())
        .addModifiers(KModifier.ABSTRACT)
        .addKdoc(kdoc(method))
        .addAnnotations(declarationAnnotations(method))
        .addTypeVariables(methodVariables(method))
        .apply {
            if (objectShape != null) {
                addModifiers(KModifier.OVERRIDE)
            }
        }
        .addParameters(objectShape?.parameters ?: methodParameters(method))
        .returns(objectShape?.returnType ?: methodResult(owner, method))
        .build()
}

internal fun KotlinProjectionRenderer.renderStubMethod(owner: String, method: WinRTMethodDefinition, override: Boolean = false): FunSpec {
    val objectShape = runtimeObjectMethodShape(method)
    val builder = FunSpec.builder(objectShape?.name ?: method.projectedMethodName())
        .addKdoc(kdoc(method))
        .addAnnotations(declarationAnnotations(method))
        .addTypeVariables(methodVariables(method))
        .addParameters(objectShape?.parameters ?: methodParameters(method, override))
        .returns(objectShape?.returnType ?: methodResult(owner, method))
        .addCode("return %L\n", missingAbiBindingError("method ${method.name}"))
    if (override || objectShape != null) {
        builder.addModifiers(KModifier.OVERRIDE)
    }
    return builder.build()
}

internal fun KotlinProjectionRenderer.renderRuntimeMethod(
    plan: KotlinTypeProjectionPlan,
    method: WinRTMethodDefinition,
): FunSpec =
    renderBoundMethod(plan, method) ?: renderStubMethod(plan.type.qualifiedName, method)

internal fun KotlinProjectionRenderer.renderInterfaceProperty(
    ownerTypeName: String,
    property: WinRTPropertyDefinition,
    typesByQualifiedName: Map<String, WinRTTypeDefinition> = emptyMap(),
    override: Boolean = false,
): PropertySpec {
    val builder = PropertySpec.builder(
        property.name.replaceFirstChar(Char::lowercase),
        resolvePropertyType(ownerTypeName, property, property.projectedPropertyTypeName(ownerTypeName, typesByQualifiedName)),
    )
        .mutable(!property.isReadOnly)
        .addKdoc(kdoc(property))
        .addAnnotations(declarationAnnotations(property))
        .addModifiers(KModifier.ABSTRACT)
    if (override) {
        builder.addModifiers(KModifier.OVERRIDE)
    }
    return builder.build()
}

internal fun KotlinProjectionRenderer.renderStubProperty(
    ownerTypeName: String,
    property: WinRTPropertyDefinition,
    override: Boolean = false,
    typesByQualifiedName: Map<String, WinRTTypeDefinition> = emptyMap(),
): PropertySpec {
    val propertyTypeName = property.projectedPropertyTypeName(ownerTypeName, typesByQualifiedName)
    val builder = PropertySpec.builder(
        property.name.replaceFirstChar(Char::lowercase),
        resolvePropertyType(ownerTypeName, property, propertyTypeName),
    ).mutable(!property.isReadOnly)
        .addKdoc(kdoc(property))
        .addAnnotations(declarationAnnotations(property))
    if (override) {
        builder.addModifiers(KModifier.OVERRIDE)
    }
    builder.getter(
        FunSpec.getterBuilder()
            .addCode("return %L\n", missingAbiBindingError("property ${property.name} getter"))
            .build(),
    )
    if (!property.isReadOnly) {
        builder.setter(
            FunSpec.setterBuilder()
                .addParameter("value", resolveValueTypeName(propertyTypeName))
                .addCode("%L\n", missingAbiBindingError("property ${property.name} setter"))
                .build(),
        )
    }
    return builder.build()
}

internal fun KotlinProjectionRenderer.renderRuntimeProperty(
    plan: KotlinTypeProjectionPlan,
    property: WinRTPropertyDefinition,
): PropertySpec =
    renderBoundProperty(plan, property) ?: renderStubProperty(plan.type.qualifiedName, property, typesByQualifiedName = plan.typesByQualifiedName)

internal fun KotlinProjectionRenderer.prepareBoundMethodCall(
    plan: KotlinTypeProjectionPlan,
    method: WinRTMethodDefinition,
): Pair<KotlinProjectionInstanceMemberBinding, KotlinProjectionAbiCallPlan>? {
    val binding = matchingMethodBinding(plan, method) ?: return null
    val methodReturnBinding = renderAbiTypeBinding(method.returnTypeName, plan.typesByQualifiedName, plan.type.namespace)
    val methodParameterBindings = method.parameters.map { parameter ->
        KotlinProjectionAbiParameterBinding(
            name = parameter.name,
            typeBinding = renderAbiTypeBinding(parameter.typeName, plan.typesByQualifiedName, plan.type.namespace),
            category = metadataParameterCategoryFor(parameter),
        )
    }
    val effectiveReturnBinding = methodReturnBinding.takeUnless { it.kind == KotlinProjectionAbiValueKind.Unsupported } ?: binding.returnBinding
    val effectiveParameterBindings = methodParameterBindings.mapIndexed { index, parameter ->
        if (parameter.typeBinding.kind == KotlinProjectionAbiValueKind.Unsupported) {
            binding.parameterBindings.getOrNull(index) ?: parameter
        } else {
            parameter
        }
    }
    val effectiveMarshalerPlanDescriptor =
        binding.marshalerPlanDescriptor.takeIf {
            effectiveReturnBinding == binding.returnBinding && effectiveParameterBindings == binding.parameterBindings
        }
    val effectiveBinding = if (method.isObjectEquals) objectEqualsBinding(binding) else binding
    return effectiveBinding to requireAbiCallPlan(
        bindingName = effectiveBinding.bindingName,
        returnBinding = if (method.isObjectEquals) effectiveBinding.returnBinding else effectiveReturnBinding,
        parameterBindings = if (method.isObjectEquals) effectiveBinding.parameterBindings else effectiveParameterBindings,
        marshalerPlanDescriptor = if (method.isObjectEquals) effectiveBinding.marshalerPlanDescriptor else effectiveMarshalerPlanDescriptor,
        suppressHResultCheck = effectiveBinding.suppressHResultCheck,
    )
}

internal fun KotlinProjectionRenderer.renderBoundMethod(
    plan: KotlinTypeProjectionPlan,
    method: WinRTMethodDefinition,
): FunSpec? {
    val (binding, callPlan) = prepareBoundMethodCall(plan, method) ?: return null
    val objectShape = runtimeObjectMethodShape(method)
    val result = objectShape?.returnType ?: methodResult(plan.type.qualifiedName, method)
    val invocation = renderInlineAbiInvocation(
        binding.ownerCachePropertyName, binding.slotExpressionString(), callPlan,
        plan.fusesReceiver(binding.ownerCachePropertyName), result,
    )
    val modifiers = objectShape?.let { listOf(KModifier.OVERRIDE) } ?: plan.methodModifiers(binding.ownerInterfaceQualifiedName, method)
    // Expose WinMD call facts before external Native inline lowering. Fresh SAM
    // analysis belongs to the caller compiler, not to runtime cache inspection.
    val usesPrimaryReceiver = binding.ownerCachePropertyName == "_defaultInterface" &&
        !isRuntimeOwnedMappedTypeName(plan.defaultInterfaceName.orEmpty()) &&
        plan.objectReferenceSurfaceDescriptor?.objectReferencePlans?.lastOrNull {
            it.interfaceName.substringBefore('<') == plan.defaultInterfaceName?.substringBefore('<')
        }?.usesInner == true
    val directDelegateCall = objectShape == null && binding.slot != null &&
        !plan.requiresOpenRuntimeClassShell() && KModifier.OPEN !in modifiers && usesPrimaryReceiver &&
        callPlan.parameterSlots.any {
            it.recipePlan.inputFactory?.kind == KotlinProjectionCallSiteFactoryKind.PROJECTED_DELEGATE
        }
    val directPlan = if (directDelegateCall) {
        composeTypedProjectionCallSite(callPlan, modulePlatformAbiCalls ?: inlineOnlyModulePlatformAbiCallSupport()).plan
    } else null
    val functionName = objectShape?.name ?: method.projectedRuntimeClassMethodName(plan, modifiers, producerForType)
    return FunSpec.builder(functionName)
        .addKdoc(kdoc(method, binding.slotInterfaceQualifiedName))
        .addAnnotations(declarationAnnotations(method, binding.slotInterfaceQualifiedName))
        .addTypeVariables(methodVariables(method))
        .addModifiers(modifiers)
        .apply {
            if (objectShape == null && usesPrimaryReceiver && method.genericParameterCount == 0) {
                pointerInputContract(plan, binding)?.let { addAnnotation(it) }
            }
            ownedResultMarker(plan, binding, callPlan.returnBinding, getter = false,
                primaryReceiver = usesPrimaryReceiver && method.genericParameterCount == 0 && method.genericParameters.isEmpty(),
                parameters = callPlan.parameterSlots,
                checked = !callPlan.suppressHResultCheck,
            )?.forEach { addAnnotation(it) }
            directPlan?.let {
                addAnnotation(it.callSiteAnnotationSpec().toBuilder()
                    .addMember("sourceGenerated = true")
                    .addMember("directReceiverSlot = %L", requireNotNull(binding.slot))
                    .build())
            }
        }
        .returns(result)
        .addParameters(objectShape?.parameters ?: method.projectedKotlinParameters().mapIndexed { index, parameter ->
            parameter.projectedParameter(resolveMethodType(method, parameter.typeName), KModifier.OVERRIDE in modifiers)
                .apply { directPlan?.metadata?.parameters?.get(index)?.annotationSpecOrNull()?.let(::addAnnotation) }
                .build()
        })
        .apply {
            if (objectShape?.kind == RuntimeObjectMethodKind.Equals) {
                addCode("if (other !is %T) return false\n", IWINRT_OBJECT_CLASS_NAME)
            }
            addCode("%L\n", invocation)
        }
        .build()
}

internal fun KotlinProjectionRenderer.matchingMethodBinding(
    plan: KotlinTypeProjectionPlan,
    method: WinRTMethodDefinition,
): KotlinProjectionInstanceMemberBinding? {
    val bindingName = method.abiSlotConstantName(plan.type.methods)
    val candidates = plan.instanceMemberBindings.filter { it.bindingName == bindingName }
    if (candidates.size <= 1) {
        return candidates.firstOrNull()
    }
    val returnBinding = renderAbiTypeBinding(method.returnTypeName, plan.typesByQualifiedName, plan.type.namespace)
    val parameterBindings = method.parameters.map { parameter ->
        KotlinProjectionAbiParameterBinding(
            name = parameter.name,
            typeBinding = renderAbiTypeBinding(parameter.typeName, plan.typesByQualifiedName, plan.type.namespace),
            category = metadataParameterCategoryFor(parameter),
        )
    }
    return candidates.firstOrNull { candidate ->
        candidate.returnBinding == returnBinding && candidate.parameterBindings == parameterBindings
    } ?: candidates.firstOrNull()
}

internal typealias ProjectionProducerLookup = (String) -> WinRTMetadataModel?

internal fun WinRTMethodDefinition.projectedRuntimeClassMethodName(
    plan: KotlinTypeProjectionPlan,
    modifiers: List<KModifier>,
    producerForType: ProjectionProducerLookup? = null,
): String {
    val functionName = projectedMethodName()
    if (KModifier.OVERRIDE in modifiers ||
        KModifier.PROTECTED !in modifiers ||
        !functionName.startsWith("set") ||
        functionName.length <= "set".length ||
        parameters.size != 1 ||
        !isWinRTVoidTypeName(returnTypeName)
    ) {
        return functionName
    }
    // Trimming an unused subclass must not change an already compiled method name.
    val owner = plan.type.qualifiedName
    val types = producerForType?.invoke(owner)?.typesByQualifiedName ?: plan.typesByQualifiedName
    if (!types.hasRuntimeClassPropertySetterJvmSignature(owner, functionName)) {
        return functionName
    }
    return "winrt${functionName.replaceFirstChar(Char::uppercase)}"
}

private fun Map<String, WinRTTypeDefinition>.hasRuntimeClassPropertySetterJvmSignature(
    owner: String,
    setterName: String,
): Boolean {
    val visited = hashSetOf<String>()
    for ((name, candidate) in this) {
        if (candidate.kind != WinRTTypeKind.RuntimeClass || candidate.properties.none { it.setterJvmName() == setterName }) continue
        // Only a class declaring a matching accessor can introduce the collision.
        // Shared base chains and malformed cycles need at most one visit per name.
        var current = name
        while (visited.add(current)) {
            if (current == owner) return true
            val declaration = this[current] ?: break
            val base = declaration.baseTypeName ?: break
            if (isWinRTObjectTypeName(base)) break
            current = resolveProjectionTypeName(base, declaration.namespace, this)
        }
    }
    return false
}

private fun WinRTPropertyDefinition.setterJvmName(): String {
    val projectedName = name.replaceFirstChar(Char::lowercase)
    val setterStem = if (
        projectedName.startsWith("is") &&
        projectedName.length > 2 &&
        projectedName[2].isUpperCase()
    ) {
        projectedName.drop(2)
    } else {
        projectedName.replaceFirstChar(Char::uppercase)
    }
    return "set$setterStem"
}

internal enum class RuntimeObjectMethodKind {
    ToString,
    Equals,
    HashCode,
    Close,
}

internal data class RuntimeObjectMethodShape(
    val kind: RuntimeObjectMethodKind,
    val name: String,
    val returnType: TypeName,
    val parameters: List<ParameterSpec>,
)

internal fun runtimeObjectMethodShape(method: WinRTMethodDefinition): RuntimeObjectMethodShape? =
    when {
        method.name == "ToString" &&
            method.parameters.isEmpty() &&
            winRTFundamentalTypeForName(method.returnTypeName) == WinRTFundamentalType.String ->
            RuntimeObjectMethodShape(
                kind = RuntimeObjectMethodKind.ToString,
                name = "toString",
                returnType = String::class.asClassName(),
                parameters = emptyList(),
            )
        method.isObjectEquals ->
            RuntimeObjectMethodShape(
                kind = RuntimeObjectMethodKind.Equals,
                name = "equals",
                returnType = Boolean::class.asClassName(),
                parameters = listOf(ParameterSpec.builder("other", ANY.copy(nullable = true)).build()),
            )
        method.isObjectGetHashCode ->
            RuntimeObjectMethodShape(
                kind = RuntimeObjectMethodKind.HashCode,
                name = "hashCode",
                returnType = Int::class.asClassName(),
                parameters = emptyList(),
            )
        else -> null
    }

internal fun closableMethodShape(
    slotInterfaceType: WinRTTypeDefinition,
    method: WinRTMethodDefinition,
): RuntimeObjectMethodShape? =
    if (
        slotInterfaceType.qualifiedName == "Windows.Foundation.IClosable" &&
        method.name == "Close" &&
        method.parameters.isEmpty() &&
        isWinRTVoidTypeName(method.returnTypeName)
    ) {
        RuntimeObjectMethodShape(
            kind = RuntimeObjectMethodKind.Close,
            name = "close",
            returnType = UNIT,
            parameters = emptyList(),
        )
    } else {
        null
    }

private fun objectEqualsBinding(
    binding: KotlinProjectionInstanceMemberBinding,
): KotlinProjectionInstanceMemberBinding =
    binding.copy(
        parameterBindings = listOf(
            KotlinProjectionAbiParameterBinding(
                name = "other",
                typeBinding = KotlinProjectionAbiTypeBinding(
                    kind = KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
                    typeName = "Any?",
                    resolvedTypeName = "System.Object",
                ),
            ),
        ),
    )


internal fun KotlinProjectionRenderer.prepareBoundPropertyCalls(
    plan: KotlinTypeProjectionPlan,
    property: WinRTPropertyDefinition,
): List<Pair<KotlinProjectionInstanceMemberBinding, KotlinProjectionAbiCallPlan>> {
    val getter = plan.instanceMemberBindings.firstOrNull { it.bindingName == "${property.name.uppercase()}_GETTER_SLOT" }
        ?: return emptyList()
    val calls = mutableListOf(getter to prepareBoundInvocation(getter))
    if (!property.isReadOnly) {
        val setter = plan.instanceMemberBindings.firstOrNull { it.bindingName == "${property.name.uppercase()}_SETTER_SLOT" }
        if (setter != null) {
            val parameters = setter.parameterBindings.takeIf { it.size == 1 && it.single().name == "value" }
                ?: listOf(KotlinProjectionAbiParameterBinding(
                    name = "value",
                    typeBinding = renderAbiTypeBinding(
                        property.projectedPropertyTypeName(getter.ownerInterfaceQualifiedName, plan.typesByQualifiedName),
                        plan.typesByQualifiedName,
                        setter.ownerInterfaceQualifiedName.substringBeforeLast('.', ""),
                    ),
                ))
            calls += setter to prepareBoundInvocation(setter, parameterBindings = parameters)
        }
    }
    return calls
}

// The inherited metadata wrapper still normalizes its input and publishes identity.
// Only an agile, sealed activation can supply the typed wrapper before publication.
private fun KotlinTypeProjectionPlan.hasAgileDefaultActivation(): Boolean =
    KotlinProjectionCompanionKind.ActivationFactory in companionKinds && composableFactoryBindings.isEmpty() &&
        activationMarshalingType == io.github.composefluent.winrt.runtime.WinRTObjectReferenceMarshalingType.Agile &&
        usesInnerForDefaultInterface()

internal fun KotlinTypeProjectionPlan.supportsScopedFastAbiActivation(): Boolean =
    fastAbiClassDescriptor != null && type.isSealedType && type.genericParameterCount == 0 &&
        defaultInterfaceIid != null && runtimeClassBaseTypeName?.let(typesByQualifiedName::get)?.isFastAbi == true &&
        KotlinProjectionCompanionKind.ComposableFactory !in companionKinds && hasAgileDefaultActivation()

internal fun KotlinTypeProjectionPlan.supportsScopedActivation(binding: KotlinProjectionInstanceMemberBinding): Boolean =
    binding.bindingName.endsWith("_GETTER_SLOT") && binding.returnBinding.kind == KotlinProjectionAbiValueKind.Int32 &&
        binding.ownerCachePropertyName == "_defaultInterface" && binding.ownerInterfaceQualifiedName == defaultInterfaceName &&
        binding.slotInterfaceQualifiedName == defaultInterfaceName && binding.slot != null && binding.slot >= 6 &&
        binding.parameterBindings.isEmpty() && !binding.suppressHResultCheck &&
        (supportsScopedFastAbiActivation() ||
            (fastAbiClassDescriptor == null && usesUnpublishedSealedRuntimeClassFactory() && hasAgileDefaultActivation()))

private fun pointerInputContract(
    plan: KotlinTypeProjectionPlan,
    binding: KotlinProjectionInstanceMemberBinding,
): AnnotationSpec? {
    val slot = binding.slot ?: return null
    if (slot < 6 || !plan.type.isSealedType || binding.ownerCachePropertyName != "_defaultInterface" ||
        binding.ownerInterfaceQualifiedName != binding.slotInterfaceQualifiedName || binding.suppressHResultCheck ||
        binding.returnBinding.kind != KotlinProjectionAbiValueKind.Unit) return null
    val parameter = binding.parameterBindings.singleOrNull() ?: return null
    if (parameter.category != WinRTMetadataParameterCategory.In) return null
    val input = parameter.typeBinding
    val marker = abiContract("default", slot)
    if (customStructAbi(input)?.borrowedSetterFunctionName == "putBorrowedTypeName") {
        return marker.addMember("input = %S", "typeName").build()
    }
    return when (input.kind) {
        KotlinProjectionAbiValueKind.Object -> marker.addMember("input = %S", "inspectable").build()
        KotlinProjectionAbiValueKind.ProjectedInterface, KotlinProjectionAbiValueKind.ProjectedRuntimeClass -> {
            val iid = input.interfaceId ?: return null
            if (input.typeArguments.isNotEmpty()) return null
            marker.addMember("input = %S, iidLow = %LL, iidHigh = %LL", "interface", iid.abiLowBits, iid.abiHighBits).build()
        }
        else -> null
    }
}

internal fun KotlinProjectionRenderer.renderBoundProperty(
    plan: KotlinTypeProjectionPlan,
    property: WinRTPropertyDefinition,
): PropertySpec? {
    val calls = prepareBoundPropertyCalls(plan, property)
    val (getterBinding, getterPlan) = calls.firstOrNull() ?: return null
    val propertyTypeName = property.projectedPropertyTypeName(getterBinding.ownerInterfaceQualifiedName, plan.typesByQualifiedName)
    val getter = FunSpec.getterBuilder()
    if (plan.type.isSealedType && plan.composableFactoryBindings.isEmpty() &&
        plan.usesInnerForDefaultInterface() && getterBinding.ownerCachePropertyName == "_defaultInterface" &&
        getterBinding.returnBinding.kind == KotlinProjectionAbiValueKind.Object &&
        getterBinding.ownerInterfaceQualifiedName == getterBinding.slotInterfaceQualifiedName &&
        getterBinding.parameterBindings.isEmpty() && !getterBinding.suppressHResultCheck &&
        getterBinding.slot != null && getterBinding.slot >= 6) {
        getter.addAnnotation(abiContract("inspectable", getterBinding.slot).build())
    }
    if (plan.fastAbiClassDescriptor != null && getterBinding.ownerCachePropertyName == "_defaultInterface" &&
        getterBinding.returnBinding.kind == KotlinProjectionAbiValueKind.Int32 &&
        getterBinding.parameterBindings.isEmpty() && !getterBinding.suppressHResultCheck &&
        getterBinding.slot != null && getterBinding.slot >= 6) {
        val index = plan.objectReferenceSurfaceDescriptor?.objectReferencePlans?.singleOrNull {
            it.isDefaultInterface && it.usesDefaultInterfaceObjRef && !it.usesInner
        }?.defaultInterfaceHierarchyIndex ?: plan.fastAbiClassDescriptor.interfaceSlots
            .firstOrNull { it.isDefault }?.hierarchyOffsetAfterDefault
        if (index != null) {
            getter.addAnnotation(abiContract("fast", getterBinding.slot).addMember("hierarchyIndex = %L", index).build())
            getter.addAnnotation(AnnotationSpec.builder(WINRT_FAST_ABI_INT32_GETTER_CLASS_NAME)
                .addMember("hierarchyIndex = %L, slot = %L", index, getterBinding.slot).build())
        }
    }
    if (retainsFactories(plan) && plan.supportsScopedActivation(getterBinding)) {
        if (plan.fastAbiClassDescriptor == null) {
            getter.addAnnotation(abiContract("default", checkNotNull(getterBinding.slot)).build())
        }
        getter.addAnnotation(
            AnnotationSpec.builder(WINRT_ACTIVATION_INT32_GETTER_CLASS_NAME)
                .tag(OmitFromFacadeSize::class, OmitFromFacadeSize)
                .build(),
        )
    }
    if (plan.type.isSealedType && plan.composableFactoryBindings.isEmpty() &&
        getterBinding.returnBinding.kind == KotlinProjectionAbiValueKind.Int32 &&
        getterBinding.parameterBindings.isEmpty() && !getterBinding.suppressHResultCheck &&
        getterBinding.ownerCachePropertyName != "_defaultInterface" &&
        getterBinding.ownerInterfaceQualifiedName == getterBinding.slotInterfaceQualifiedName &&
        getterBinding.slot != null && getterBinding.slot >= 6) {
        val iid = plan.implementedInterfaceBindings.singleOrNull {
            it.qualifiedName == getterBinding.ownerInterfaceQualifiedName && '<' !in it.qualifiedName
        }?.iid
        if (iid != null) {
            getter.addAnnotation(abiContract("secondary", getterBinding.slot)
                .addMember("iidLow = %LL, iidHigh = %LL", iid.abiLowBits, iid.abiHighBits).build())
            getter.addAnnotation(AnnotationSpec.builder(WINRT_SECONDARY_INT32_GETTER_CLASS_NAME)
                .addMember("iid = %S, slot = %L", iid.value, getterBinding.slot).build())
        }
    }
    ownedResultMarker(plan, getterBinding, getterBinding.returnBinding, getter = true,
        primaryReceiver = plan.usesInnerForDefaultInterface() && getterBinding.ownerCachePropertyName == "_defaultInterface",
        parameters = emptyList(), checked = !getterBinding.suppressHResultCheck && getterBinding.parameterBindings.isEmpty(),
    )?.forEach { getter.addAnnotation(it) }
    val propertyType = resolvePropertyType(plan.type.qualifiedName, property, propertyTypeName)
    val builder = PropertySpec.builder(property.name.replaceFirstChar(Char::lowercase), propertyType)
        .mutable(!property.isReadOnly)
        .addModifiers(plan.propertyModifiers(getterBinding.ownerInterfaceQualifiedName, property))
        .addKdoc(kdoc(property, getterBinding.slotInterfaceQualifiedName))
        .addAnnotations(declarationAnnotations(property, getterBinding.slotInterfaceQualifiedName))
        .getter(getter.addCode("%L\n", renderInlineAbiInvocation(
            getterBinding.ownerCachePropertyName, getterBinding.slotExpressionString(), getterPlan,
            plan.fusesReceiver(getterBinding.ownerCachePropertyName),
            resultType = propertyType,
        )).build())
    if (!property.isReadOnly) {
        val setterInvocation = calls.getOrNull(1)?.let { (binding, callPlan) ->
            renderInlineAbiInvocation(binding.ownerCachePropertyName, binding.slotExpressionString(), callPlan, plan.fusesReceiver(binding.ownerCachePropertyName))
        } ?: missingAbiBindingError("property ${property.name} setter")
        val setter = FunSpec.setterBuilder().addParameter("value", resolveValueTypeName(propertyTypeName))
        calls.getOrNull(1)?.first?.let { binding ->
            if (plan.usesInnerForDefaultInterface()) pointerInputContract(plan, binding)?.let { setter.addAnnotation(it) }
            if (plan.type.isSealedType && plan.composableFactoryBindings.isEmpty() && plan.usesInnerForDefaultInterface() &&
                binding.ownerCachePropertyName == "_defaultInterface" && !binding.suppressHResultCheck &&
                binding.ownerInterfaceQualifiedName == binding.slotInterfaceQualifiedName &&
                binding.parameterBindings.singleOrNull()?.typeBinding?.kind == KotlinProjectionAbiValueKind.String &&
                binding.slot != null && binding.slot >= 6) {
                setter.addAnnotation(abiContract("stringSetter", binding.slot).build())
            }
        }
        builder.setter(setter.addCode("%L\n", setterInvocation).build())
    }
    return builder.build()
}

/** Only the declaration owner needs a helper. Overrides inherit the interface default. */
internal fun TypeSpec.Builder.addTryOrNullFunctions() {
    val candidates = funSpecs.filter { method ->
        method.name.startsWith("try") && method.name.getOrNull(3)?.isUpperCase() == true &&
            method.returnType == com.squareup.kotlinpoet.BOOLEAN &&
            method.typeVariables.isEmpty() && KModifier.PROTECTED !in method.modifiers &&
            KModifier.PRIVATE !in method.modifiers && KModifier.OVERRIDE !in method.modifiers &&
            (method.parameters.lastOrNull()?.type as? ParameterizedTypeName)?.let {
                it.rawType == WINRT_OUT_CLASS_NAME && (it.typeArguments.single() as? ParameterizedTypeName)?.rawType != com.squareup.kotlinpoet.ARRAY
            } == true && method.parameters.dropLast(1).none {
                (it.type as? ParameterizedTypeName)?.rawType == WINRT_OUT_CLASS_NAME
            }
    }
    if (candidates.isEmpty()) return
    val declaredNames = funSpecs.mapTo(hashSetOf()) { it.name }
    for (method in candidates) {
        val name = method.name + "OrNull"
        val inputs = method.parameters.dropLast(1)
        // Overloads differing only in their output would have identical Kotlin signatures.
        if (name in declaredNames ||
            candidates.any { it !== method && it.name == method.name &&
                it.parameters.size == method.parameters.size &&
                inputs.indices.all { index -> it.parameters[index].type == inputs[index].type } }
        ) continue
        val output = method.parameters.last()
        val result = (output.type as ParameterizedTypeName).typeArguments.single()
        val call = CodeBlock.builder().add("%N(", method.name)
        inputs.forEach { call.add("%N, ", it) }
        call.add("%N)", output)
        val helper = FunSpec.builder(name).addParameters(inputs)
            .addAnnotations(method.annotations.filter { it.typeName.toString() == "kotlin.Deprecated" })
            .returns(result.copy(nullable = true))
            .addStatement("val %N = %T()", output, output.type)
            .addStatement("return·if (%L) %N.value else null", call.build(), output)
            .build()
        addFunction(helper)
    }
}

internal fun WinRTMethodDefinition.receiveArrayResultParameter(): WinRTParameterDefinition? {
    return liftedReceiveArrayParameter(parameters, returnTypeName == "Unit") {
        metadataParameterCategoryFor(it) == WinRTMetadataParameterCategory.ReceiveArray
    }
}

// CsWinRT code_writers.h write_projection_parameter_type preserves receive
// arrays as out parameters. Kotlin's existing convenience lifts only a sole,
// trailing receive array on a void method; all other outputs need WinRTOut.
internal fun <T> liftedReceiveArrayParameter(parameters: List<T>, returnsUnit: Boolean, isReceiveArray: (T) -> Boolean): T? =
    if (returnsUnit) parameters.singleOrNull(isReceiveArray)?.takeIf { it == parameters.lastOrNull() } else null

internal fun WinRTMethodDefinition.projectedKotlinParameters(): List<WinRTParameterDefinition> =
    (receiveArrayResultParameter()?.let { receiveArray -> parameters.filterNot { it == receiveArray } } ?: parameters)
        .map { parameter ->
            when (metadataParameterCategoryFor(parameter)) {
                WinRTMetadataParameterCategory.Ref ->
                    parameter.copy(typeName = "$WINRT_REF_CLASS_NAME<${parameter.typeName}>")
                WinRTMetadataParameterCategory.Out, WinRTMetadataParameterCategory.ReceiveArray ->
                    parameter.copy(typeName = "$WINRT_OUT_CLASS_NAME<${parameter.typeName}>")
                else -> parameter
            }
        }

internal fun WinRTMethodDefinition.projectedKotlinReturnTypeName(): String =
    receiveArrayResultParameter()?.typeName ?: returnTypeName

internal fun missingAbiBindingError(memberName: String): CodeBlock =
    CodeBlock.of(
        "error(%S)",
        "WinRT ABI binding is unavailable for $memberName; projection metadata did not provide a matching interface slot.",
    )

internal fun KotlinProjectionInstanceMemberBinding.slotCodeBlock(): CodeBlock =
    slot?.let { CodeBlock.of("%L", it) } ?: CodeBlock.of("Metadata.%L", bindingName)

internal fun KotlinProjectionInstanceMemberBinding.slotExpressionString(): String =
    slot?.toString() ?: "Metadata.$bindingName"

internal fun KotlinTypeProjectionPlan.methodModifiers(owner: String, method: WinRTMethodDefinition) =
    runtimeClassInterfaceMemberModifiers(owner) { candidate ->
        candidate.methods.any { !it.isStatic && it.matchesMethodSignature(method) }
    }

internal fun KotlinTypeProjectionPlan.propertyModifiers(owner: String, property: WinRTPropertyDefinition) =
    runtimeClassInterfaceMemberModifiers(owner) { candidate ->
        candidate.properties.any { !it.isStatic && it.name == property.name }
    }

internal fun KotlinTypeProjectionPlan.eventModifiers(owner: String, event: WinRTEventDefinition) =
    runtimeClassInterfaceMemberModifiers(owner) { candidate ->
        candidate.events.any { !it.isStatic && it.name == event.name }
    }

private fun KotlinTypeProjectionPlan.runtimeClassInterfaceMemberModifiers(
    interfaceName: String,
    declares: (WinRTTypeDefinition) -> Boolean,
): List<KModifier> {
    val ownerInterfaceName = interfaceName.substringBefore('<')
    val descriptor = classMemberMergeDescriptor
        ?.interfaceDescriptors
        ?.firstOrNull { it.interfaceTypeName == ownerInterfaceName }
    return when {
        descriptor?.isOverridableInterface == true && !type.isSealedType ->
            listOf(KModifier.PROTECTED, KModifier.OPEN)
        descriptor?.isOverridableInterface == true || descriptor?.isProtectedInterface == true ->
            listOf(KModifier.PROTECTED)
        ownerInterfaceName in omittedInterfaces -> when {
            inheritsMember(declares) -> listOf(KModifier.OVERRIDE)
            openShell -> listOf(KModifier.PUBLIC, KModifier.OPEN)
            else -> listOf(KModifier.PUBLIC)
        }
        descriptor?.isAccessibleInProjection == false -> listOf(KModifier.PUBLIC)
        else -> listOf(KModifier.OVERRIDE)
    }
}

private fun KotlinTypeProjectionPlan.inheritsMember(declares: (WinRTTypeDefinition) -> Boolean): Boolean {
    val visited = mutableSetOf<String>()
    fun inherited(name: String): Boolean {
        val raw = name.substringBefore('<')
        if (!visited.add(raw)) return false
        val candidate = typesByQualifiedName[raw] ?: return false
        return declares(candidate) || candidate.implementedInterfaces.any { inherited(it.interfaceName) } ||
            candidate.baseTypeName?.let(::inherited) == true
    }
    return runtimeClassBaseTypeName?.let(::inherited) == true ||
        defaultInterfaceName?.let { isPublicRuntimeClassInterface(it) && inherited(it) } == true ||
        type.implementedInterfaces.any { isPublicRuntimeClassInterface(it.interfaceName) && inherited(it.interfaceName) }
}

internal fun authoringInvokeBridgeName(method: WinRTMethodDefinition): String =
    "__winrtAuthoringInvoke${method.name}"

internal fun KotlinProjectionRenderer.prepareBoundInvocation(
    binding: KotlinProjectionInstanceMemberBinding,
    returnBinding: KotlinProjectionAbiTypeBinding = binding.returnBinding,
    parameterBindings: List<KotlinProjectionAbiParameterBinding> = binding.parameterBindings,
    marshalerPlanDescriptor: WinRTAbiMarshalerPlanDescriptor? = binding.marshalerPlanDescriptor,
): KotlinProjectionAbiCallPlan =
    requireAbiCallPlan(
        bindingName = binding.bindingName,
        returnBinding = returnBinding,
        parameterBindings = parameterBindings,
        marshalerPlanDescriptor = marshalerPlanDescriptor,
        suppressHResultCheck = binding.suppressHResultCheck,
    )

internal fun KotlinProjectionRenderer.prepareBoundStaticInvocation(
    binding: KotlinProjectionStaticMemberBinding,
): KotlinProjectionAbiCallPlan =
    requireAbiCallPlan(
        bindingName = binding.bindingName,
        returnBinding = binding.returnBinding,
        parameterBindings = binding.parameterBindings,
        marshalerPlanDescriptor = binding.marshalerPlanDescriptor,
        suppressHResultCheck = binding.suppressHResultCheck,
    )

internal fun KotlinProjectionRenderer.renderBoundStaticInvocation(
    binding: KotlinProjectionStaticMemberBinding,
    resultType: TypeName? = null,
): CodeBlock {
    val callPlan = prepareBoundStaticInvocation(binding)
    return renderInlineAbiInvocation(
        invokeTargetExpression = "Metadata.${binding.ownerAccessorName}()",
        slotExpression = writeTimeSlotCodeBlock(binding),
        callPlan = callPlan,
        resultType = resultType,
    ) ?: error("Generator ABI marshaler parity failed to emit ${binding.bindingName}")
}

private fun KotlinProjectionRenderer.writeTimeSlotCodeBlock(
    binding: KotlinProjectionStaticMemberBinding,
): CodeBlock =
    if (suppressProjectedMemberSlotConstants) {
        binding.slotCodeBlock()
    } else {
        CodeBlock.of("%L", binding.bindingName)
    }

internal fun KotlinProjectionRenderer.addRequiredInterfaceForwardMembers(
    builder: TypeSpec.Builder,
    plan: KotlinTypeProjectionPlan,
    interfaces: List<RequiredForwardInterfaceType>,
    suppressedMemberNames: Set<String>,
) {
    visitRequiredInterfaceForwardMembers(plan, interfaces, suppressedMemberNames,
        methodConsumer = { owner, type, method -> renderRequiredForwardMethod(plan, owner, type, method)?.let(builder::addFunction) },
        propertyConsumer = { property -> renderRequiredForwardProperty(plan, property)?.let(builder::addProperty) },
    )
}

internal fun KotlinProjectionRenderer.collectRequiredInterfaceForwardCallSites(
    plan: KotlinTypeProjectionPlan,
    interfaces: List<RequiredForwardInterfaceType>,
    suppressedMemberNames: Set<String>,
) {
    visitRequiredInterfaceForwardMembers(plan, interfaces, suppressedMemberNames,
        methodConsumer = { _, type, method -> prepareRequiredForwardMethodCall(plan, type, method)?.let(::collectCallSite) },
        propertyConsumer = { property ->
            property.getter?.let { prepareRequiredForwardPropertyCall(plan, it, setter = false)?.let(::collectCallSite) }
            property.setter?.let { prepareRequiredForwardPropertyCall(plan, it, setter = true)?.let(::collectCallSite) }
        },
    )
}

private fun KotlinProjectionRenderer.visitRequiredInterfaceForwardMembers(
    plan: KotlinTypeProjectionPlan,
    interfaces: List<RequiredForwardInterfaceType>,
    suppressedMemberNames: Set<String>,
    methodConsumer: (String, WinRTTypeDefinition, WinRTMethodDefinition) -> Unit,
    propertyConsumer: (RequiredForwardProperty) -> Unit,
) {
    if (interfaces.isEmpty()) return
    val existingMethodNames = plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedMethod).mapTo(mutableSetOf(), WinRTMethodDefinition::name)
    val existingPropertyNames = plan.type.properties.filterNot(WinRTPropertyDefinition::isStatic).mapTo(mutableSetOf()) {
        it.name.replaceFirstChar(Char::lowercase)
    }
    val emittedMethods = mutableSetOf<String>()
    val propertyForwards = linkedMapOf<String, RequiredForwardProperty>()
    interfaces.forEach { requiredInterface ->
        if (isRuntimeOwnedMappedTypeName(requiredInterface.interfaceName)) {
            return@forEach
        }
        val interfaceType = requiredInterface.type
        interfaceType.methods
            .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
            .filter { retainsInstanceMember(plan, it.projectedMethodName()) }
            .filterNot {
                requiredInterface.isMappedCollectionOrIteratorInterface && it.name in suppressedMemberNames ||
                    it.name in existingMethodNames
            }
            .forEach { method ->
                val substitutedMethod = requiredInterface.substitute(method)
                val key = "${substitutedMethod.name}:${substitutedMethod.parameters.joinToString(",") { it.typeName }}"
                if (emittedMethods.add(key)) {
                    methodConsumer(requiredInterface.interfaceName, interfaceType, substitutedMethod)
                }
            }
        interfaceType.properties
            .filterNot(WinRTPropertyDefinition::isStatic)
            .filter { retainsInstanceMember(plan, it.name.replaceFirstChar(Char::lowercase)) }
            .filterNot {
                requiredInterface.isMappedCollectionOrIteratorInterface && it.name in suppressedMemberNames ||
                    it.name.replaceFirstChar(Char::lowercase) in existingPropertyNames
            }
            .forEach { property ->
                val substitutedProperty = requiredInterface.substitute(property)
                val propertyName = property.name.replaceFirstChar(Char::lowercase)
                val propertyTypeName = substitutedProperty.projectedPropertyTypeName(requiredInterface.interfaceName, plan.typesByQualifiedName)
                propertyForwards[propertyName] = propertyForwards[propertyName]
                    ?.merge(requiredInterface.interfaceName, interfaceType, substitutedProperty, plan.typesByQualifiedName)
                    ?: RequiredForwardProperty(
                        propertyName = propertyName,
                        propertyTypeName = propertyTypeName,
                        getter = substitutedProperty.takeIf { it.hasNativeProjectionGetterAccessor() }?.let {
                            RequiredForwardPropertyAccessor(requiredInterface.interfaceName, interfaceType, it)
                        },
                        setter = substitutedProperty.takeIf { !it.isReadOnly && it.hasNativeProjectionSetterAccessor() }?.let {
                            RequiredForwardPropertyAccessor(requiredInterface.interfaceName, interfaceType, it)
                        },
                    )
            }
    }
    propertyForwards.values.forEach(propertyConsumer)
}

private val RequiredForwardInterfaceType.isMappedCollectionOrIteratorInterface: Boolean
    get() = mappedTypeByAbiName(interfaceName.substringBefore('<').removeSuffix("?"))?.isCollectionOrIterator == true

private data class RequiredForwardPropertyAccessor(
    val ownerInterfaceName: String,
    val slotInterfaceType: WinRTTypeDefinition,
    val property: WinRTPropertyDefinition,
)

private data class RequiredForwardProperty(
    val propertyName: String,
    val propertyTypeName: String,
    val getter: RequiredForwardPropertyAccessor?,
    val setter: RequiredForwardPropertyAccessor?,
) {
    fun merge(
        ownerInterfaceName: String,
        slotInterfaceType: WinRTTypeDefinition,
        property: WinRTPropertyDefinition,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): RequiredForwardProperty {
        val projectedTypeName = property.projectedPropertyTypeName(ownerInterfaceName, typesByQualifiedName)
        require(projectedTypeName == propertyTypeName) {
            "Cannot merge required interface property '$propertyName' with incompatible types: $propertyTypeName vs $projectedTypeName"
        }
        return copy(
            getter = getter ?: property.takeIf { it.hasNativeProjectionGetterAccessor() }?.let {
                RequiredForwardPropertyAccessor(ownerInterfaceName, slotInterfaceType, it)
            },
            setter = setter ?: property.takeIf { !it.isReadOnly && it.hasNativeProjectionSetterAccessor() }?.let {
                RequiredForwardPropertyAccessor(ownerInterfaceName, slotInterfaceType, it)
            },
        )
    }
}

private fun KotlinProjectionRenderer.prepareRequiredForwardMethodCall(
    plan: KotlinTypeProjectionPlan,
    slotInterfaceType: WinRTTypeDefinition,
    method: WinRTMethodDefinition,
): KotlinProjectionAbiCallPlan? {
    if (method.genericParameterCount > 0) return null
    val returnBinding = renderAbiTypeBinding(method.returnTypeName, plan.typesByQualifiedName, slotInterfaceType.namespace)
    val parameterBindings = method.parameters.map { parameter ->
        KotlinProjectionAbiParameterBinding(
            name = parameter.name,
            typeBinding = renderAbiTypeBinding(parameter.typeName, plan.typesByQualifiedName, slotInterfaceType.namespace),
            category = metadataParameterCategoryFor(parameter),
        )
    }
    return buildAbiCallPlan(returnBinding, parameterBindings, suppressHResultCheck = method.isNoException)
}

private fun KotlinProjectionRenderer.renderRequiredForwardMethod(
    plan: KotlinTypeProjectionPlan,
    ownerInterfaceName: String,
    slotInterfaceType: WinRTTypeDefinition,
    method: WinRTMethodDefinition,
): FunSpec? {
    val modifiers = plan.methodModifiers(ownerInterfaceName, method)
    val result = methodResult(slotInterfaceType.qualifiedName, method)
    if (method.genericParameterCount > 0) {
        return FunSpec.builder(method.projectedMethodName())
            .addKdoc(kdoc(method, slotInterfaceType.qualifiedName))
            .addAnnotations(declarationAnnotations(method, slotInterfaceType.qualifiedName))
            .addTypeVariables(methodVariables(method))
            .addModifiers(modifiers)
            .returns(result)
            .addParameters(methodParameters(method, KModifier.OVERRIDE in modifiers))
            .addCode("return %L\n", missingAbiBindingError("method ${method.name}"))
            .build()
    }
    val callPlan = prepareRequiredForwardMethodCall(plan, slotInterfaceType, method) ?: return null
    val slotConstantName = method.abiSlotConstantName(slotInterfaceType.methods)
    val referenceExpression = plan.ownerCachePropertyName(ownerInterfaceName)
    val slotExpression = metadataSlotExpression(slotInterfaceType, slotConstantName)
    val invocation = renderInlineAbiInvocation(
        invokeTargetExpression = referenceExpression,
        slotExpression = slotExpression,
        callPlan = callPlan,
        resultType = result,
    ) ?: return null
    val objectShape = closableMethodShape(slotInterfaceType, method)
    return FunSpec.builder(objectShape?.name ?: method.projectedMethodName())
        .addKdoc(kdoc(method, slotInterfaceType.qualifiedName))
        .addAnnotations(declarationAnnotations(method, slotInterfaceType.qualifiedName))
        .addTypeVariables(methodVariables(method))
        .addModifiers(if (objectShape != null) listOf(KModifier.OVERRIDE) else modifiers)
        .returns(objectShape?.returnType ?: result)
        .addParameters(objectShape?.parameters ?: methodParameters(method, KModifier.OVERRIDE in modifiers))
        .addCode("%L\n", invocation)
        .build()
}

internal fun KotlinProjectionRenderer.metadataSlotExpression(
    slotInterfaceType: WinRTTypeDefinition,
    slotConstantName: String,
): CodeBlock = metadataSlotExpression(slotInterfaceType.qualifiedName, slotConstantName)

internal fun KotlinProjectionRenderer.metadataSlotExpression(
    slotInterfaceQualifiedName: String,
    slotConstantName: String,
): CodeBlock {
    val rawInterfaceName = slotInterfaceQualifiedName.substringBefore('<').removeSuffix("?")
    projectedSlotLiterals[KotlinProjectionSlotLiteralKey(rawInterfaceName, slotConstantName)]?.let { slot ->
        return CodeBlock.of("%L", slot)
    }
    return if (slotInterfaceQualifiedName == "Windows.Foundation.IClosable" && slotConstantName == "CLOSE_SLOT") {
        CodeBlock.of("6")
    } else if (mappedTypeByAbiName(rawInterfaceName) != null) {
        CodeBlock.of(
            "%T.Metadata.%L",
            projectionClassName(rawInterfaceName),
            slotConstantName,
        )
    } else {
        CodeBlock.of("%T.Metadata.%L", resolveTypeName(slotInterfaceQualifiedName), slotConstantName)
    }
}

private fun KotlinProjectionRenderer.prepareRequiredForwardPropertyCall(
    plan: KotlinTypeProjectionPlan,
    accessor: RequiredForwardPropertyAccessor,
    setter: Boolean,
): KotlinProjectionAbiCallPlan? {
    val typeName = accessor.property.projectedPropertyTypeName(accessor.ownerInterfaceName, plan.typesByQualifiedName)
    val binding = renderAbiTypeBinding(typeName, plan.typesByQualifiedName, accessor.slotInterfaceType.namespace)
    return buildAbiCallPlan(
        returnBinding = if (setter) KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit") else binding,
        parameterBindings = if (setter) listOf(KotlinProjectionAbiParameterBinding("value", binding)) else emptyList(),
        suppressHResultCheck = accessor.property.isNoException,
    )
}

private fun KotlinProjectionRenderer.renderRequiredForwardProperty(
    plan: KotlinTypeProjectionPlan,
    property: RequiredForwardProperty,
): PropertySpec? {
    val propertyType = if (property.setter == null && property.getter != null) {
        resolvePropertyType(plan.type.qualifiedName, property.getter.property, property.propertyTypeName)
    } else resolveValueTypeName(property.propertyTypeName)
    val accessor = listOfNotNull(property.getter, property.setter).firstOrNull { accessor ->
        plan.classMemberMergeDescriptor?.interfaceDescriptors
            ?.firstOrNull { it.interfaceTypeName == accessor.ownerInterfaceName.substringBefore('<') }
            ?.isAccessibleInProjection != false
    } ?: property.getter ?: requireNotNull(property.setter)
    val builder = PropertySpec.builder(property.propertyName, propertyType)
        .addModifiers(plan.propertyModifiers(accessor.ownerInterfaceName, accessor.property))
        .mutable(property.setter != null)
    builder.addKdoc(kdoc(accessor.property, accessor.slotInterfaceType.qualifiedName))
    builder.addAnnotations(declarationAnnotations(accessor.property, accessor.slotInterfaceType.qualifiedName))
    property.getter?.let { getter ->
        val callPlan = prepareRequiredForwardPropertyCall(plan, getter, setter = false) ?: return null
        val invocation = renderInlineAbiInvocation(
            invokeTargetExpression = plan.ownerCachePropertyName(getter.ownerInterfaceName),
            slotExpression = metadataSlotExpression(getter.slotInterfaceType.qualifiedName, "${getter.property.name.uppercase()}_GETTER_SLOT"),
            callPlan = callPlan,
            resultType = propertyType,
        ) ?: return null
        builder.getter(
            FunSpec.getterBuilder()
                .addCode("%L\n", invocation)
                .build(),
        )
    }
    property.setter?.let { setter ->
        val referenceExpression = plan.ownerCachePropertyName(setter.ownerInterfaceName)
        val slotExpression = metadataSlotExpression(setter.slotInterfaceType.qualifiedName, "${setter.property.name.uppercase()}_SETTER_SLOT")
        val invocation = renderInlineAbiInvocation(
            invokeTargetExpression = referenceExpression,
            slotExpression = slotExpression,
            callPlan = prepareRequiredForwardPropertyCall(plan, setter, setter = true) ?: return null,
        ) ?: return null
        builder.setter(
            FunSpec.setterBuilder()
                .addParameter("value", propertyType)
                .addCode("%L\n", invocation)
                .build(),
        )
    }
    return builder.build()
}

internal fun WinRTMethodDefinition.projectedMethodName(): String =
    name.replaceFirstChar(Char::lowercase)


private fun KotlinTypeProjectionPlan.fusesReceiver(property: String): Boolean =
    property == "_defaultInterface" && usesFusedOwner() && usesInnerForDefaultInterface()
