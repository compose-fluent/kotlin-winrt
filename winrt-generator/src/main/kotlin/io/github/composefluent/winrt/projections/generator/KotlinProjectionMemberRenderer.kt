package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTAbiMarshalerPlanDescriptor
import io.github.composefluent.winrt.metadata.WinRTAbiMarshalerSlotDescriptor
import io.github.composefluent.winrt.metadata.WinRTCustomMappedMemberOutputDescriptor
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTEventInvokeDescriptor
import io.github.composefluent.winrt.metadata.WinRTFactorySurfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTFundamentalType
import io.github.composefluent.winrt.metadata.WinRTGuidSignatureDescriptor
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTInterfaceMemberSignatureSetDescriptor
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionInventory
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionInventoryBuilder
import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.metadata.WinRTModuleActivationAndAuthoringDescriptor
import io.github.composefluent.winrt.metadata.WinRTMethodVtableDescriptor
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTObjectReferenceSurfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTRequiredInterfaceAugmentationDescriptor
import io.github.composefluent.winrt.metadata.WinRTSignatureWriterDescriptor
import io.github.composefluent.winrt.metadata.WinRTTypeDeclarationDescriptor
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.WinRTTypeRefKind
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.isWinRTObjectTypeName
import io.github.composefluent.winrt.metadata.WinRTMetadataValidationOptions
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue
import io.github.composefluent.winrt.metadata.WinRTProjectedAttributeDescriptor
import io.github.composefluent.winrt.metadata.metadataParameterCategoryFor
import io.github.composefluent.winrt.metadata.projectedAttributes
import io.github.composefluent.winrt.metadata.projectedPropertyTypeName
import io.github.composefluent.winrt.metadata.requireValidForProjection
import io.github.composefluent.winrt.metadata.semanticHelpers
import io.github.composefluent.winrt.metadata.isWinRTVoidTypeName
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName
import io.github.composefluent.winrt.runtime.ActivationFactory
import io.github.composefluent.winrt.runtime.ComObjectReference
import io.github.composefluent.winrt.runtime.ComVtableInvoker
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.HResult
import io.github.composefluent.winrt.runtime.HString
import io.github.composefluent.winrt.runtime.IUnknownReference
import io.github.composefluent.winrt.runtime.IWinRTObject
import io.github.composefluent.winrt.runtime.Marshaler
import io.github.composefluent.winrt.runtime.PlatformAbi
import io.github.composefluent.winrt.runtime.RawAddress
import io.github.composefluent.winrt.runtime.NativeNestedStructFieldSpec
import io.github.composefluent.winrt.runtime.NativeScalarFieldSpec
import io.github.composefluent.winrt.runtime.NativeStructLayout
import io.github.composefluent.winrt.runtime.NativeStructScalarKind
import io.github.composefluent.winrt.runtime.WinRTBindableIterableProjection
import io.github.composefluent.winrt.runtime.WinRTBindableVectorProjection
import io.github.composefluent.winrt.runtime.WinRTBindableVectorViewProjection
import io.github.composefluent.winrt.runtime.WinRTDictionaryProjection
import io.github.composefluent.winrt.runtime.WinRTIterableProjection
import io.github.composefluent.winrt.runtime.WinRTListProjection
import io.github.composefluent.winrt.runtime.WinRTAsyncActionReference
import io.github.composefluent.winrt.runtime.WinRTAsyncActionWithProgressReference
import io.github.composefluent.winrt.runtime.WinRTAsyncActionWithProgressVftblSlots
import io.github.composefluent.winrt.runtime.WinRTAsyncOperationReference
import io.github.composefluent.winrt.runtime.WinRTAsyncOperationWithProgressReference
import io.github.composefluent.winrt.runtime.WinRTAsyncOperationWithProgressVftblSlots
import io.github.composefluent.winrt.runtime.WinRTAsyncOperationVftblSlots
import io.github.composefluent.winrt.runtime.WinRTReadOnlyDictionaryProjection
import io.github.composefluent.winrt.runtime.WinRTReadOnlyListProjection
import io.github.composefluent.winrt.runtime.WinRTReferenceArrayProjection
import io.github.composefluent.winrt.runtime.WinRTReferenceProjection
import io.github.composefluent.winrt.runtime.WinRTReferenceValueAdapter
import io.github.composefluent.winrt.runtime.WinRTPlatformApi
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import io.github.composefluent.winrt.runtime.WinRTTypeHandle
import io.github.composefluent.winrt.runtime.WinRTDelegateBridge
import io.github.composefluent.winrt.runtime.WinRTDelegateDescriptor
import io.github.composefluent.winrt.runtime.WinRTDelegateReference
import io.github.composefluent.winrt.runtime.WinRTDelegateValueKind
import io.github.composefluent.winrt.runtime.WinRTEvent
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.asClassName
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.OffsetDateTime
import kotlin.collections.AbstractList
import kotlin.collections.AbstractMap
import kotlin.LazyThreadSafetyMode
import kotlin.io.path.extension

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
    repeat(plan.type.genericParameterCount) { index ->
        builder.addTypeVariable(TypeVariableName("T$index"))
    }
    plan.projectedAttributes.mapNotNull(::renderProjectedAttributeAnnotation).forEach(builder::addAnnotation)
    if (addModifiers) {
        plan.modifiers.forEach { modifier ->
            when (modifier) {
                KotlinProjectionModifier.Sealed -> if (emitKotlinSealed) builder.addModifiers(KModifier.SEALED)
                KotlinProjectionModifier.Static -> Unit
            }
        }
    }
}

internal fun renderProjectedAttributeAnnotation(attribute: WinRTProjectedAttributeDescriptor): AnnotationSpec? =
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
            val targets = (attribute.arguments.firstOrNull() as? WinRTCustomAttributeValue.EnumValue)?.value ?: return null
            val allowMultiple = attribute.namedArguments
                .firstOrNull { it.name == "AllowMultiple" }
                ?.let { it.value as? WinRTCustomAttributeValue.BooleanValue }
                ?.value ?: false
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
        else -> renderGeneratedWinRTAttributeAnnotation(attribute)
    }

private fun renderGeneratedWinRTAttributeAnnotation(attribute: WinRTProjectedAttributeDescriptor): AnnotationSpec? {
    val attributeTypeName = attribute.metadataTypeName.takeIf { it.endsWith("Attribute") }
        ?: "${attribute.projectedTypeName}Attribute"
    return AnnotationSpec.builder(projectionClassNameForQualifiedName(attributeTypeName))
        .apply {
            attribute.arguments.forEach { value ->
                val rendered = renderGeneratedAttributeValue(value) ?: return null
                addMember("%L", rendered)
            }
            attribute.namedArguments.forEach { argument ->
                val rendered = renderGeneratedAttributeValue(argument.value) ?: return null
                addMember("%L = %L", argument.name, rendered)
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

private fun renderGeneratedAttributeValue(value: WinRTCustomAttributeValue): CodeBlock? =
    when (value) {
        is WinRTCustomAttributeValue.StringValue -> CodeBlock.of("%S", value.value.orEmpty())
        is WinRTCustomAttributeValue.TypeValue -> value.typeName?.let { CodeBlock.of("%T::class", projectionClassNameForQualifiedName(it)) }
        is WinRTCustomAttributeValue.BooleanValue -> CodeBlock.of("%L", value.value)
        is WinRTCustomAttributeValue.IntegralValue -> CodeBlock.of("%LL", value.value)
        is WinRTCustomAttributeValue.FloatingPointValue -> CodeBlock.of("%L", value.value)
        is WinRTCustomAttributeValue.EnumValue -> CodeBlock.of("%LL", value.value)
        is WinRTCustomAttributeValue.ArrayValue -> {
            val values = value.values.map { renderGeneratedAttributeValue(it) ?: return null }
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

internal fun FunSpec.Builder.addProjectedAttributeAnnotations(
    attributes: List<WinRTProjectedAttributeDescriptor>,
): FunSpec.Builder = apply {
    attributes.mapNotNull(::renderProjectedAttributeAnnotation).forEach(::addAnnotation)
}

internal fun PropertySpec.Builder.addProjectedAttributeAnnotations(
    attributes: List<WinRTProjectedAttributeDescriptor>,
): PropertySpec.Builder = apply {
    attributes.mapNotNull(::renderProjectedAttributeAnnotation).forEach(::addAnnotation)
}

internal fun KotlinProjectionRenderer.renderVisibility(visibility: KotlinProjectionVisibility): KModifier = when (visibility) {
    KotlinProjectionVisibility.Public -> KModifier.PUBLIC
    KotlinProjectionVisibility.Internal -> KModifier.INTERNAL
}

internal fun KotlinProjectionRenderer.renderInterfaceMethod(method: WinRTMethodDefinition): FunSpec {
    val objectShape = runtimeObjectMethodShape(method)
    return FunSpec.builder(objectShape?.name ?: method.projectedMethodName())
        .addModifiers(KModifier.ABSTRACT)
        .addMethodGenericParameters(method, objectShape)
        .apply {
            if (objectShape != null) {
                addModifiers(KModifier.OVERRIDE)
            }
        }
        .addParameters(objectShape?.parameters ?: method.projectedKotlinParameters().map { ParameterSpec.builder(it.name, resolveValueTypeName(it.typeName)).build() })
        .returns(objectShape?.returnType ?: resolveValueTypeName(method.projectedKotlinReturnTypeName()))
        .build()
}

internal fun KotlinProjectionRenderer.renderStubMethod(method: WinRTMethodDefinition, override: Boolean = false): FunSpec {
    val objectShape = runtimeObjectMethodShape(method)
    val builder = FunSpec.builder(objectShape?.name ?: method.projectedMethodName())
        .addMethodGenericParameters(method, objectShape)
        .addParameters(objectShape?.parameters ?: method.projectedKotlinParameters().map { ParameterSpec.builder(it.name, resolveValueTypeName(it.typeName)).build() })
        .returns(objectShape?.returnType ?: resolveValueTypeName(method.projectedKotlinReturnTypeName()))
        .addCode("return %L\n", missingAbiBindingError("method ${method.name}"))
    if (override || objectShape != null) {
        builder.addModifiers(KModifier.OVERRIDE)
    }
    return builder.build()
}

internal fun FunSpec.Builder.addMethodGenericParameters(
    method: WinRTMethodDefinition,
    objectShape: RuntimeObjectMethodShape? = null,
): FunSpec.Builder = apply {
    if (objectShape != null) {
        return@apply
    }
    val parameters = method.genericParameters.ifEmpty {
        (0 until method.genericParameterCount).map { index ->
            io.github.composefluent.winrt.metadata.WinRTGenericParameterDefinition("M$index", index)
        }
    }
    parameters.forEach { parameter ->
        addTypeVariable(TypeVariableName("M${parameter.index}"))
    }
}

internal fun KotlinProjectionRenderer.renderRuntimeMethod(
    plan: KotlinTypeProjectionPlan,
    method: WinRTMethodDefinition,
): FunSpec =
    renderBoundMethod(plan, method) ?: renderStubMethod(method)

internal fun KotlinProjectionRenderer.renderInterfaceProperty(
    ownerTypeName: String,
    property: WinRTPropertyDefinition,
    typesByQualifiedName: Map<String, WinRTTypeDefinition> = emptyMap(),
    override: Boolean = false,
): PropertySpec {
    val builder = PropertySpec.builder(
        property.name.replaceFirstChar(Char::lowercase),
        resolveValueTypeName(property.projectedPropertyTypeName(ownerTypeName, typesByQualifiedName)),
    )
        .mutable(!property.isReadOnly)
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
        resolveValueTypeName(propertyTypeName),
    ).mutable(!property.isReadOnly)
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
    renderBoundProperty(plan, property) ?: renderStubProperty(plan.type.qualifiedName, property)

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
    val invocation = renderInlineAbiInvocation(binding.ownerCachePropertyName, binding.slotExpressionString(), callPlan)
    val modifiers = objectShape?.let { listOf(KModifier.OVERRIDE) } ?: runtimeClassMemberModifiers(plan, binding)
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
    val functionName = objectShape?.name ?: method.projectedRuntimeClassMethodName(plan, modifiers)
    return FunSpec.builder(functionName)
        .addProjectedAttributeAnnotations(binding.projectedAttributes)
        .addMethodGenericParameters(method, objectShape)
        .addModifiers(modifiers)
        .apply {
            if (callPlan.returnBinding.kind == KotlinProjectionAbiValueKind.MappedAsyncAction &&
                callPlan.parameterSlots.isEmpty() && !callPlan.suppressHResultCheck &&
                method.genericParameterCount == 0 && method.genericParameters.isEmpty() &&
                plan.type.isSealedType && plan.composableFactoryBindings.isEmpty() &&
                usesPrimaryReceiver && binding.ownerInterfaceQualifiedName == binding.slotInterfaceQualifiedName &&
                binding.slot != null && binding.slot >= 6) {
                addAnnotation(AnnotationSpec.builder(io.github.composefluent.winrt.runtime.WinRTAsyncActionResultMethod::class)
                    .addMember("slot = %L", binding.slot).build())
            }
            directPlan?.let {
                addAnnotation(it.callSiteAnnotationSpec().toBuilder()
                    .addMember("sourceGenerated = true")
                    .addMember("directReceiverSlot = %L", requireNotNull(binding.slot))
                    .build())
            }
        }
        .returns(objectShape?.returnType ?: resolveValueTypeName(method.projectedKotlinReturnTypeName()))
        .addParameters(objectShape?.parameters ?: method.projectedKotlinParameters().mapIndexed { index, parameter ->
            ParameterSpec.builder(parameter.name, resolveValueTypeName(parameter.typeName))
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

internal fun WinRTMethodDefinition.projectedRuntimeClassMethodName(
    plan: KotlinTypeProjectionPlan,
    modifiers: List<KModifier>,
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
    if (!plan.hasRuntimeClassPropertySetterJvmSignature(functionName)) {
        return functionName
    }
    return "winrt${functionName.replaceFirstChar(Char::uppercase)}"
}

private fun KotlinTypeProjectionPlan.hasRuntimeClassPropertySetterJvmSignature(setterName: String): Boolean =
    typesByQualifiedName.values
        .filter { candidate ->
            candidate.kind == WinRTTypeKind.RuntimeClass &&
                (candidate.qualifiedName == type.qualifiedName ||
                    candidate.hasRuntimeClassBase(type.qualifiedName, typesByQualifiedName))
        }
        .flatMap { it.properties }
        .any { property -> property.setterJvmName() == setterName }

private fun WinRTTypeDefinition.hasRuntimeClassBase(
    baseQualifiedName: String,
    typesByQualifiedName: Map<String, WinRTTypeDefinition>,
): Boolean {
    var currentBaseName = baseTypeName
    while (currentBaseName != null && !isWinRTObjectTypeName(currentBaseName)) {
        if (currentBaseName == baseQualifiedName) {
            return true
        }
        val currentBase = typesByQualifiedName[currentBaseName]
            ?: typesByQualifiedName.values.firstOrNull { it.name == currentBaseName || it.qualifiedName == currentBaseName }
            ?: return false
        currentBaseName = currentBase.baseTypeName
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

internal fun KotlinTypeProjectionPlan.supportsScopedActivation(binding: KotlinProjectionInstanceMemberBinding): Boolean =
    binding.bindingName.endsWith("_GETTER_SLOT") && binding.returnBinding.kind == KotlinProjectionAbiValueKind.Int32 &&
        binding.ownerCachePropertyName == "_defaultInterface" && binding.ownerInterfaceQualifiedName == defaultInterfaceName &&
        binding.slotInterfaceQualifiedName == defaultInterfaceName && binding.slot != null && binding.slot >= 6 &&
        binding.parameterBindings.isEmpty() && !binding.suppressHResultCheck &&
        KotlinProjectionCompanionKind.ActivationFactory in companionKinds && usesUnpublishedSealedRuntimeClassFactory() &&
        activationMarshalingType == io.github.composefluent.winrt.runtime.WinRTObjectReferenceMarshalingType.Agile &&
        composableFactoryBindings.isEmpty() && fastAbiClassDescriptor == null && usesInnerForDefaultInterface()

internal fun KotlinProjectionRenderer.renderBoundProperty(
    plan: KotlinTypeProjectionPlan,
    property: WinRTPropertyDefinition,
): PropertySpec? {
    val calls = prepareBoundPropertyCalls(plan, property)
    val (getterBinding, getterPlan) = calls.firstOrNull() ?: return null
    val propertyTypeName = property.projectedPropertyTypeName(getterBinding.ownerInterfaceQualifiedName, plan.typesByQualifiedName)
    val getter = FunSpec.getterBuilder()
    if (retainsFactories(plan) && plan.supportsScopedActivation(getterBinding)) {
        getter.addAnnotation(
            AnnotationSpec.builder(io.github.composefluent.winrt.runtime.WinRTActivationInt32Getter::class)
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
            getter.addAnnotation(AnnotationSpec.builder(io.github.composefluent.winrt.runtime.WinRTSecondaryInt32Getter::class)
                .addMember("iid = %S, slot = %L", iid.value, getterBinding.slot).build())
        }
    }
    if (plan.type.isSealedType && plan.composableFactoryBindings.isEmpty() &&
        plan.usesInnerForDefaultInterface() && getterBinding.ownerCachePropertyName == "_defaultInterface" &&
        getterBinding.parameterBindings.isEmpty() &&
        !getterBinding.suppressHResultCheck && getterBinding.ownerInterfaceQualifiedName == getterBinding.slotInterfaceQualifiedName &&
        getterBinding.slot != null && getterBinding.slot >= 6) {
        val binding = getterBinding.returnBinding
        if (binding.kind == KotlinProjectionAbiValueKind.Delegate) {
            getter.addAnnotation(AnnotationSpec.builder(io.github.composefluent.winrt.runtime.WinRTDelegateResultGetter::class)
                .addMember("slot = %L", getterBinding.slot)
                .build())
        }
        vectorSizeReaderProvider(binding)?.let { provider ->
            getter.addAnnotation(AnnotationSpec.builder(io.github.composefluent.winrt.runtime.WinRTMappedVectorResultGetter::class)
                .addMember("slot = %L, view = %L, readerProvider = %S", getterBinding.slot,
                    binding.kind == KotlinProjectionAbiValueKind.MappedVectorView, provider)
                .build())
        }
    }
    val builder = PropertySpec.builder(property.name.replaceFirstChar(Char::lowercase), resolveValueTypeName(propertyTypeName))
        .mutable(!property.isReadOnly)
        .addModifiers(runtimeClassMemberModifiers(plan, getterBinding))
        .addProjectedAttributeAnnotations(getterBinding.projectedAttributes)
        .getter(getter.addCode("%L\n", renderInlineAbiInvocation(
            getterBinding.ownerCachePropertyName, getterBinding.slotExpressionString(), getterPlan,
        )).build())
    if (!property.isReadOnly) {
        val setterInvocation = calls.getOrNull(1)?.let { (binding, callPlan) ->
            renderInlineAbiInvocation(binding.ownerCachePropertyName, binding.slotExpressionString(), callPlan)
        } ?: missingAbiBindingError("property ${property.name} setter")
        builder.setter(FunSpec.setterBuilder().addParameter("value", resolveValueTypeName(propertyTypeName))
            .addCode("%L\n", setterInvocation).build())
    }
    return builder.build()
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
            if (metadataParameterCategoryFor(parameter) in setOf(WinRTMetadataParameterCategory.Out, WinRTMetadataParameterCategory.ReceiveArray)) {
                parameter.copy(typeName = "io.github.composefluent.winrt.runtime.WinRTOut<${parameter.typeName}>")
            } else {
                parameter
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

internal fun runtimeClassMemberModifiers(
    plan: KotlinTypeProjectionPlan,
    binding: KotlinProjectionInstanceMemberBinding,
): List<KModifier> {
    return runtimeClassInterfaceMemberModifiers(plan, binding.ownerInterfaceQualifiedName)
}

internal fun runtimeClassInterfaceMemberModifiers(
    plan: KotlinTypeProjectionPlan,
    interfaceName: String,
): List<KModifier> {
    val ownerInterfaceName = interfaceName.substringBefore('<')
    val descriptor = plan.classMemberMergeDescriptor
        ?.interfaceDescriptors
        ?.firstOrNull { it.interfaceTypeName == ownerInterfaceName }
    return when {
        descriptor?.isOverridableInterface == true && !plan.type.isSealedType ->
            listOf(KModifier.PROTECTED, KModifier.OPEN)
        descriptor?.isOverridableInterface == true || descriptor?.isProtectedInterface == true ->
            listOf(KModifier.PROTECTED)
        descriptor?.isAccessibleInProjection == false -> listOf(KModifier.PUBLIC)
        else -> listOf(KModifier.OVERRIDE)
    }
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

internal fun KotlinProjectionRenderer.renderBoundInvocation(
    binding: KotlinProjectionInstanceMemberBinding,
    returnBinding: KotlinProjectionAbiTypeBinding = binding.returnBinding,
    parameterBindings: List<KotlinProjectionAbiParameterBinding> = binding.parameterBindings,
    marshalerPlanDescriptor: WinRTAbiMarshalerPlanDescriptor? = binding.marshalerPlanDescriptor,
): CodeBlock {
    val callPlan = prepareBoundInvocation(binding, returnBinding, parameterBindings, marshalerPlanDescriptor)
    return renderInlineAbiInvocation(
        invokeTargetExpression = binding.ownerCachePropertyName,
        slotExpression = binding.slotExpressionString(),
        callPlan = callPlan,
    ) ?: error("Generator ABI marshaler parity failed to emit ${binding.bindingName}")
}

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
): CodeBlock {
    val callPlan = prepareBoundStaticInvocation(binding)
    return renderInlineAbiInvocation(
        invokeTargetExpression = "StaticInterfaces.${binding.ownerAccessorName}()",
        slotExpression = writeTimeSlotCodeBlock(binding),
        callPlan = callPlan,
    ) ?: error("Generator ABI marshaler parity failed to emit ${binding.bindingName}")
}

internal fun KotlinProjectionRenderer.renderBoundStaticInvocationOrNull(
    binding: KotlinProjectionStaticMemberBinding,
): CodeBlock? {
    val callPlan = buildAbiCallPlan(
        returnBinding = binding.returnBinding,
        parameterBindings = binding.parameterBindings,
        marshalerPlanDescriptor = binding.marshalerPlanDescriptor,
        suppressHResultCheck = binding.suppressHResultCheck,
    ) ?: return null
    return renderInlineAbiInvocation(
        invokeTargetExpression = "StaticInterfaces.${binding.ownerAccessorName}()",
        slotExpression = writeTimeSlotCodeBlock(binding),
        callPlan = callPlan,
    )
}

private fun KotlinProjectionRenderer.writeTimeSlotCodeBlock(
    binding: KotlinProjectionStaticMemberBinding,
): CodeBlock =
    if (suppressProjectedMemberSlotConstants) {
        binding.slotCodeBlock()
    } else {
        CodeBlock.of("%L", binding.bindingName)
    }

internal fun KotlinProjectionRenderer.renderRequiredInterfaceForwardMembers(
    plan: KotlinTypeProjectionPlan,
    suppressedMemberNames: Set<String>,
): List<Any> = buildList {
    visitRequiredInterfaceForwardMembers(plan, suppressedMemberNames,
        methodConsumer = { owner, type, method -> renderRequiredForwardMethod(plan, owner, type, method)?.let(::add) },
        propertyConsumer = { property -> renderRequiredForwardProperty(plan, property)?.let(::add) },
    )
}

internal fun KotlinProjectionRenderer.collectRequiredInterfaceForwardCallSites(
    plan: KotlinTypeProjectionPlan,
    suppressedMemberNames: Set<String>,
) {
    visitRequiredInterfaceForwardMembers(plan, suppressedMemberNames,
        methodConsumer = { _, type, method -> prepareRequiredForwardMethodCall(plan, type, method)?.let(::collectCallSite) },
        propertyConsumer = { property ->
            property.getter?.let { prepareRequiredForwardPropertyCall(plan, it, setter = false)?.let(::collectCallSite) }
            property.setter?.let { prepareRequiredForwardPropertyCall(plan, it, setter = true)?.let(::collectCallSite) }
        },
    )
}

private fun KotlinProjectionRenderer.visitRequiredInterfaceForwardMembers(
    plan: KotlinTypeProjectionPlan,
    suppressedMemberNames: Set<String>,
    methodConsumer: (String, WinRTTypeDefinition, WinRTMethodDefinition) -> Unit,
    propertyConsumer: (RequiredForwardProperty) -> Unit,
) {
    if (plan.type.kind != WinRTTypeKind.RuntimeClass) {
        return
    }
    val existingMethodNames = plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedMethod).mapTo(mutableSetOf(), WinRTMethodDefinition::name)
    val existingPropertyNames = plan.type.properties.filterNot(WinRTPropertyDefinition::isStatic).mapTo(mutableSetOf()) {
        it.name.replaceFirstChar(Char::lowercase)
    }
    val emittedMethods = mutableSetOf<String>()
    val propertyForwards = linkedMapOf<String, RequiredForwardProperty>()
    plan.type.implementedInterfaces.forEach { implemented ->
        if (isRuntimeClassDelegatedInterface(plan, implemented.interfaceName)) {
            return@forEach
        }
        val ownerInterface = implemented.interfaceName
        collectRequiredForwardInterfaceTypes(ownerInterface, plan, mutableSetOf()).forEach { requiredInterface ->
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
    }
    propertyForwards.values.forEach(propertyConsumer)
}

private val RequiredForwardInterfaceType.isMappedCollectionOrIteratorInterface: Boolean
    get() = mappedTypeByAbiName(interfaceName.substringBefore('<').removeSuffix("?"))?.let { mappedType ->
        mappedType.readOnlyCollectionKind != null ||
            mappedType.mutableCollectionKind != null ||
            mappedType.descriptionName == "Iterator"
    } == true

private data class RequiredForwardPropertyAccessor(
    val ownerInterfaceName: String,
    val slotInterfaceType: WinRTTypeDefinition,
    val property: WinRTPropertyDefinition,
)

internal data class RequiredForwardInterfaceType(
    val interfaceName: String,
    val type: WinRTTypeDefinition,
    val genericArguments: List<WinRTTypeRef>,
) {
    fun substitute(method: WinRTMethodDefinition): WinRTMethodDefinition =
        if (genericArguments.isEmpty()) {
            method
        } else {
            val substitutedReturnType = method.returnType.substituteTypeParameters(genericArguments).normalized()
            method.copy(
                returnTypeName = substitutedReturnType.typeName,
                returnTypeSignature = substitutedReturnType,
                parameters = method.parameters.map { parameter ->
                    val substitutedType = parameter.type.substituteTypeParameters(genericArguments).normalized()
                    parameter.copy(
                        typeName = substitutedType.typeName,
                        typeSignature = substitutedType,
                        typeIsByRef = substitutedType.isByRef,
                    )
                },
            )
        }

    fun substitute(property: WinRTPropertyDefinition): WinRTPropertyDefinition =
        if (genericArguments.isEmpty()) {
            property
        } else {
            val substitutedType = property.type.substituteTypeParameters(genericArguments).normalized()
            property.copy(
                typeName = substitutedType.typeName,
                typeSignature = substitutedType,
            )
        }
}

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

internal fun KotlinProjectionRenderer.collectRequiredForwardInterfaceTypes(
    interfaceName: String,
    plan: KotlinTypeProjectionPlan,
    visiting: MutableSet<String>,
    currentNamespace: String = plan.type.namespace,
): List<RequiredForwardInterfaceType> {
    val rawName = interfaceName.substringBefore('<').removeSuffix("?")
    val resolvedRawName = resolveRequiredForwardInterfaceRawName(rawName, currentNamespace, plan.typesByQualifiedName)
    val resolvedInterfaceName = interfaceName.replacePrefix(rawName, resolvedRawName)
    val interfaceType = plan.typesByQualifiedName[resolvedRawName] ?: return emptyList()
    val genericArguments = genericArgumentTypeRefs(resolvedInterfaceName)
    if (!visiting.add(resolvedInterfaceName)) {
        return emptyList()
    }
    return try {
        buildList {
            add(RequiredForwardInterfaceType(resolvedInterfaceName, interfaceType, genericArguments))
            interfaceType.implementedInterfaces.forEach { implemented ->
                val substitutedInterfaceName = implemented.interfaceType
                    .substituteTypeParameters(genericArguments)
                    .normalized()
                    .typeName
                addAll(collectRequiredForwardInterfaceTypes(substitutedInterfaceName, plan, visiting, interfaceType.namespace))
            }
        }
    } finally {
        visiting.remove(resolvedInterfaceName)
    }
}

private fun String.replacePrefix(oldPrefix: String, newPrefix: String): String =
    if (startsWith(oldPrefix)) newPrefix + removePrefix(oldPrefix) else this

private fun resolveRequiredForwardInterfaceRawName(
    rawName: String,
    currentNamespace: String,
    typesByQualifiedName: Map<String, WinRTTypeDefinition>,
): String {
    if (rawName in typesByQualifiedName || '.' in rawName) {
        return rawName
    }
    val qualifiedName = "$currentNamespace.$rawName"
    return if (qualifiedName in typesByQualifiedName) qualifiedName else rawName
}

private fun genericArgumentTypeRefs(typeName: String): List<WinRTTypeRef> {
    val trimmed = typeName.trim()
    if ('<' !in trimmed || !trimmed.endsWith('>')) {
        return emptyList()
    }
    return splitGenericArguments(trimmed.substringAfter('<').substringBeforeLast('>'))
        .map(WinRTTypeRef::fromDisplayName)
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
    if (method.genericParameterCount > 0) {
        return FunSpec.builder(method.projectedMethodName())
            .addProjectedAttributeAnnotations(
                slotInterfaceType.projectedAttributes()
                    .filter(WinRTProjectedAttributeDescriptor::isPlatformAttribute),
            )
            .addMethodGenericParameters(method)
            .addModifiers(runtimeClassInterfaceMemberModifiers(plan, ownerInterfaceName))
            .returns(resolveValueTypeName(method.projectedKotlinReturnTypeName()))
            .addParameters(
                method.projectedKotlinParameters().map { parameter ->
                    ParameterSpec.builder(parameter.name, resolveValueTypeName(parameter.typeName)).build()
                },
            )
            .addCode("return %L\n", missingAbiBindingError("method ${method.name}"))
            .build()
    }
    val callPlan = prepareRequiredForwardMethodCall(plan, slotInterfaceType, method) ?: return null
    val slotConstantName = method.abiSlotConstantName(slotInterfaceType.methods)
    val referenceExpression = requiredForwardOwnerCache(ownerInterfaceName, plan.defaultInterfaceName)
    val slotExpression = metadataSlotExpression(slotInterfaceType, slotConstantName)
    val invocation = renderInlineAbiInvocation(
        invokeTargetExpression = referenceExpression,
        slotExpression = slotExpression,
        callPlan = callPlan,
    ) ?: return null
    val objectShape = closableMethodShape(slotInterfaceType, method)
    val projectedAttributes = slotInterfaceType.projectedAttributes()
        .filter(WinRTProjectedAttributeDescriptor::isPlatformAttribute)
    return FunSpec.builder(objectShape?.name ?: method.projectedMethodName())
        .addProjectedAttributeAnnotations(projectedAttributes)
        .addMethodGenericParameters(method, objectShape)
        .addModifiers(if (objectShape != null) listOf(KModifier.OVERRIDE) else runtimeClassInterfaceMemberModifiers(plan, ownerInterfaceName))
        .returns(objectShape?.returnType ?: resolveValueTypeName(method.projectedKotlinReturnTypeName()))
        .addParameters(objectShape?.parameters ?: method.projectedKotlinParameters().map { ParameterSpec.builder(it.name, resolveValueTypeName(it.typeName)).build() })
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
    val propertyType = resolveValueTypeName(property.propertyTypeName)
    val accessor = listOfNotNull(property.getter, property.setter).firstOrNull { accessor ->
        plan.classMemberMergeDescriptor?.interfaceDescriptors
            ?.firstOrNull { it.interfaceTypeName == accessor.ownerInterfaceName.substringBefore('<') }
            ?.isAccessibleInProjection != false
    } ?: property.getter ?: requireNotNull(property.setter)
    val builder = PropertySpec.builder(property.propertyName, propertyType)
        .addModifiers(runtimeClassInterfaceMemberModifiers(plan, accessor.ownerInterfaceName))
        .mutable(property.setter != null)
    val projectedAttributes = (property.getter?.slotInterfaceType ?: property.setter?.slotInterfaceType)
        ?.projectedAttributes()
        ?.filter(WinRTProjectedAttributeDescriptor::isPlatformAttribute)
        .orEmpty()
    builder.addProjectedAttributeAnnotations(projectedAttributes)
    property.getter?.let { getter ->
        val callPlan = prepareRequiredForwardPropertyCall(plan, getter, setter = false) ?: return null
        val invocation = renderInlineAbiInvocation(
            invokeTargetExpression = requiredForwardOwnerCache(getter.ownerInterfaceName, plan.defaultInterfaceName),
            slotExpression = metadataSlotExpression(getter.slotInterfaceType.qualifiedName, "${getter.property.name.uppercase()}_GETTER_SLOT"),
            callPlan = callPlan,
        ) ?: return null
        builder.getter(
            FunSpec.getterBuilder()
                .addCode("%L\n", invocation)
                .build(),
        )
    }
    property.setter?.let { setter ->
        val referenceExpression = requiredForwardOwnerCache(setter.ownerInterfaceName, plan.defaultInterfaceName)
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

internal fun requiredForwardOwnerCache(
    ownerInterfaceName: String,
    defaultInterfaceName: String?,
): String =
    if (ownerInterfaceName == defaultInterfaceName) {
        "_defaultInterface"
    } else {
        "_${ownerInterfaceName.substringBefore('<').substringAfterLast('.').replaceFirstChar(Char::lowercase)}"
    }

internal fun WinRTMethodDefinition.projectedMethodName(): String =
    name.replaceFirstChar(Char::lowercase)
