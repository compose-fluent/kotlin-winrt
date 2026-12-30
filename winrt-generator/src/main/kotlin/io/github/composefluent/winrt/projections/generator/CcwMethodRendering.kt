package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.semanticHelpers
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.asClassName

internal fun KotlinProjectionSupportRenderer.authoringCcwMethodSignatureCode(binding: KotlinProjectionInstanceMemberBinding): CodeBlock {
    val explicitKinds = binding.parameterBindings.flatMap(::authoringCcwParameterAbiValueKindCodes) +
        authoringCcwReturnAbiValueKindCodes(binding.returnBinding)
    return if (explicitKinds.isEmpty()) {
        CodeBlock.of("%T()", COM_METHOD_SIGNATURE_CLASS_NAME)
    } else {
        CodeBlock.builder()
            .add("%T.of(", COM_METHOD_SIGNATURE_CLASS_NAME)
            .apply {
                explicitKinds.forEachIndexed { index, kind ->
                    if (index > 0) {
                        add(", ")
                    }
                    add("%L", kind)
                }
            }
            .add(")")
            .build()
    }
}

private fun KotlinProjectionSupportRenderer.authoringCcwParameterAbiValueKindCodes(parameter: KotlinProjectionAbiParameterBinding): List<CodeBlock> =
    if (parameter.typeBinding.kind == KotlinProjectionAbiValueKind.Array) {
        when (parameter.category) {
            WinRTMetadataParameterCategory.PassArray,
            WinRTMetadataParameterCategory.FillArray -> listOf(
                CodeBlock.of("%T.Int32", COM_ABI_VALUE_KIND_CLASS_NAME),
                CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME),
            )
            WinRTMetadataParameterCategory.ReceiveArray -> listOf(
                CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME),
                CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME),
            )
            else -> listOf(CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME))
        }
    } else if (parameter.category == WinRTMetadataParameterCategory.Out ||
        parameter.category == WinRTMetadataParameterCategory.Ref
    ) {
        listOf(CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME))
    } else {
        listOf(authoringCcwAbiValueKindCode(parameter.typeBinding))
    }

private fun KotlinProjectionSupportRenderer.authoringCcwReturnAbiValueKindCodes(binding: KotlinProjectionAbiTypeBinding): List<CodeBlock> =
    when (binding.kind) {
        KotlinProjectionAbiValueKind.Unit -> emptyList()
        KotlinProjectionAbiValueKind.Array -> listOf(
            CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME),
            CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME),
        )
        else -> listOf(CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME))
    }

private fun KotlinProjectionSupportRenderer.authoringCcwAbiValueKindCode(binding: KotlinProjectionAbiTypeBinding): CodeBlock = when (binding.kind) {
    KotlinProjectionAbiValueKind.Boolean,
    KotlinProjectionAbiValueKind.Int8,
    KotlinProjectionAbiValueKind.UInt8 -> CodeBlock.of("%T.Int8", COM_ABI_VALUE_KIND_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int16,
    KotlinProjectionAbiValueKind.UInt16,
    KotlinProjectionAbiValueKind.Char16 -> CodeBlock.of("%T.Int16", COM_ABI_VALUE_KIND_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int32,
    KotlinProjectionAbiValueKind.UInt32 -> CodeBlock.of("%T.Int32", COM_ABI_VALUE_KIND_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int64,
    KotlinProjectionAbiValueKind.UInt64 -> CodeBlock.of("%T.Int64", COM_ABI_VALUE_KIND_CLASS_NAME)
    KotlinProjectionAbiValueKind.Float -> CodeBlock.of("%T.Float", COM_ABI_VALUE_KIND_CLASS_NAME)
    KotlinProjectionAbiValueKind.Double -> CodeBlock.of("%T.Double", COM_ABI_VALUE_KIND_CLASS_NAME)
    KotlinProjectionAbiValueKind.Enum ->
        binding.enumUnderlyingType?.let(::integralComAbiValueKindCode)
            ?: CodeBlock.of("%T.Int32", COM_ABI_VALUE_KIND_CLASS_NAME)
    KotlinProjectionAbiValueKind.Struct ->
        if (binding.resolvedTypeName == "Windows.Foundation.EventRegistrationToken") {
            CodeBlock.of("%T.Int64", COM_ABI_VALUE_KIND_CLASS_NAME)
        } else customStructAbi(binding)
            ?.let(::authoringCcwCustomStructAbiValueKindCode)
            ?: typeRenderer.nativeStructClassName(binding)
                ?.let { structType -> CodeBlock.of("%T.Struct(%T.Metadata.layout.abiLayout)", COM_ABI_VALUE_KIND_CLASS_NAME, structType) }
            ?: CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME)
    else -> CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME)
}

private fun KotlinProjectionSupportRenderer.authoringCcwCustomStructAbiValueKindCode(customAbi: KotlinProjectionCustomStructAbi): CodeBlock =
    customAbi.abiArgumentKind
        ?.let(::authoringCcwComArgumentKindCode)
        ?: customAbi.abiLayoutExpression
            ?.let { layout -> CodeBlock.of("%T.Struct(%L)", COM_ABI_VALUE_KIND_CLASS_NAME, layout) }
        ?: CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME)

private fun KotlinProjectionSupportRenderer.authoringCcwComArgumentKindCode(kind: KotlinProjectionComArgumentKind): CodeBlock =
    when (kind) {
        KotlinProjectionComArgumentKind.Pointer -> CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME)
        KotlinProjectionComArgumentKind.Int8 -> CodeBlock.of("%T.Int8", COM_ABI_VALUE_KIND_CLASS_NAME)
        KotlinProjectionComArgumentKind.Int16 -> CodeBlock.of("%T.Int16", COM_ABI_VALUE_KIND_CLASS_NAME)
        KotlinProjectionComArgumentKind.Int32 -> CodeBlock.of("%T.Int32", COM_ABI_VALUE_KIND_CLASS_NAME)
        KotlinProjectionComArgumentKind.Int64 -> CodeBlock.of("%T.Int64", COM_ABI_VALUE_KIND_CLASS_NAME)
        KotlinProjectionComArgumentKind.Float -> CodeBlock.of("%T.Float", COM_ABI_VALUE_KIND_CLASS_NAME)
        KotlinProjectionComArgumentKind.Double -> CodeBlock.of("%T.Double", COM_ABI_VALUE_KIND_CLASS_NAME)
    }

internal fun KotlinProjectionSupportRenderer.authoringCcwMethodHandlerCode(
    runtimeClassPlan: KotlinTypeProjectionPlan,
    interfacePlan: KotlinTypeProjectionPlan,
    binding: KotlinProjectionInstanceMemberBinding,
    semanticHelpers: WinRTMetadataSemanticHelpers,
): CodeBlock {
    val reason = authoredCcwBindingUnsupportedReason(typeRenderer, binding)
    check(reason == null) {
        "Support renderer requires authored CCW binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to be validated before rendering authoring CCW definitions; unsupported $reason."
    }
    return authoringCcwOrdinaryMemberHandlerCode(runtimeClassPlan, interfacePlan, binding, semanticHelpers)
}

private fun KotlinProjectionSupportRenderer.authoringCcwOrdinaryMemberHandlerCode(
    runtimeClassPlan: KotlinTypeProjectionPlan,
    interfacePlan: KotlinTypeProjectionPlan,
    binding: KotlinProjectionInstanceMemberBinding,
    semanticHelpers: WinRTMetadataSemanticHelpers,
): CodeBlock {
    val interfaceType = interfacePlan.type
    val receiveArray = binding.authoredReceiveArray()
    val receiveArrayParameterName = receiveArray?.name
    val code = CodeBlock.builder()
    code.add("try {\n")
    code.indent()
    binding.parameterBindings.forEachIndexed { index, parameter ->
        if (parameter.name == receiveArrayParameterName) {
            return@forEachIndexed
        }
        code.add(
            "val %L = %L\n",
            authoringCcwLocalParameterName(index),
            authoringCcwDecodeArgumentCode(parameter, authoringCcwParameterRawIndex(binding.parameterBindings, index)),
        )
    }
    val invocation = authoringCcwInvocationCode(runtimeClassPlan, interfaceType, binding, semanticHelpers)
    val returnBinding = receiveArray?.typeBinding ?: binding.returnBinding
    if (returnBinding.kind == KotlinProjectionAbiValueKind.Unit) {
        code.add("%L\n", invocation)
        binding.parameterBindings.forEachIndexed { index, parameter ->
            authoringCcwPostInvocationParameterCode(
                parameter,
                authoringCcwParameterRawIndex(binding.parameterBindings, index),
                authoringCcwLocalParameterName(index),
            )
                ?.let { postInvocation -> code.add("%L\n", postInvocation) }
        }
        code.add("%T.S_OK.value\n", KNOWN_HRESULTS_CLASS_NAME)
    } else {
        code.add("val __result = %L\n", invocation)
        binding.parameterBindings.forEachIndexed { index, parameter ->
            authoringCcwPostInvocationParameterCode(
                parameter,
                authoringCcwParameterRawIndex(binding.parameterBindings, index),
                authoringCcwLocalParameterName(index),
            )
                ?.let { postInvocation -> code.add("%L\n", postInvocation) }
        }
        if (returnBinding.kind == KotlinProjectionAbiValueKind.Array) {
            val returnRawIndex = receiveArrayParameterName?.let { name ->
                val parameterIndex = binding.parameterBindings.indexOfFirst { parameter -> parameter.name == name }
                if (parameterIndex >= 0) authoringCcwParameterRawIndex(binding.parameterBindings, parameterIndex) else null
            } ?: authoringCcwAbiArgumentCount(binding.parameterBindings)
            code.add(
                "%L\n",
                authoringCcwWriteArrayReturnCode(
                    returnBinding,
                    "rawArgs[$returnRawIndex] as RawAddress",
                    "rawArgs[${returnRawIndex + 1}] as RawAddress",
                    "__result",
                ),
            )
        } else {
            val returnRawIndex = authoringCcwAbiArgumentCount(binding.parameterBindings)
            code.add("%L\n", authoringCcwWriteReturnCode(returnBinding, "rawArgs[$returnRawIndex] as RawAddress", "__result"))
        }
        code.add("%T.S_OK.value\n", KNOWN_HRESULTS_CLASS_NAME)
    }
    code.unindent()
    code.add("} catch (error: %T) {\n", Throwable::class.asClassName())
    code.indent()
    code.add("%T.setErrorInfo(error)\n", EXCEPTION_HELPERS_CLASS_NAME)
    code.add("%T.hResultFromException(error).value\n", EXCEPTION_HELPERS_CLASS_NAME)
    code.unindent()
    code.add("}\n")
    return code.build()
}

internal fun KotlinProjectionSupportRenderer.authoringCcwInvocationCode(
    runtimeClassPlan: KotlinTypeProjectionPlan,
    interfaceType: WinRTTypeDefinition,
    binding: KotlinProjectionInstanceMemberBinding,
    semanticHelpers: WinRTMetadataSemanticHelpers,
): CodeBlock {
    interfaceType.methods
        .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
        .firstOrNull { method -> binding.bindingName == method.abiSlotConstantName(interfaceType.methods) }
        ?.let { method ->
            val receiveArrayParameterName = binding.authoredReceiveArray()?.name
            val requiresAuthoringInvokeBridge =
                runtimeClassPlan.requiresAuthoringInvokeBridge(binding.slotInterfaceQualifiedName)
            val targetMethodName = if (requiresAuthoringInvokeBridge) {
                authoringInvokeBridgeName(method)
            } else {
                method.projectedMethodName()
            }
            val target = authoringCcwInvocationTargetCode(
                runtimeClassPlan = runtimeClassPlan,
                interfaceType = interfaceType,
                requiresAuthoringInvokeBridge = requiresAuthoringInvokeBridge,
                semanticHelpers = semanticHelpers,
            )
            return CodeBlock.builder()
                .add("%L.%L(", target, targetMethodName)
                .apply {
                    binding.parameterBindings
                        .withIndex()
                        .filterNot { (_, parameter) -> parameter.name == receiveArrayParameterName }
                        .forEachIndexed { argumentIndex, (parameterIndex, _) ->
                            if (argumentIndex > 0) {
                                add(", ")
                            }
                            add("%L", authoringCcwLocalParameterName(parameterIndex))
                        }
                }
                .add(")")
                .build()
        }
    interfaceType.properties.firstOrNull { property ->
        binding.bindingName == "${property.name.uppercase()}_GETTER_SLOT" ||
            binding.bindingName == "${property.name.uppercase()}_SETTER_SLOT"
    }?.let { property ->
        val propertyName = property.name.replaceFirstChar(Char::lowercase)
        return if (binding.bindingName.endsWith("_GETTER_SLOT")) {
            CodeBlock.of("value.%L", propertyName)
        } else {
            val parameterIndex = binding.parameterBindings.indexOf(binding.parameterBindings.single())
            CodeBlock.of("value.%L = %L", propertyName, authoringCcwLocalParameterName(parameterIndex))
        }
    }
    return CodeBlock.of("error(%S)", "No authored member body for ${interfaceType.qualifiedName}.${binding.bindingName}")
}

private fun KotlinProjectionSupportRenderer.authoringCcwInvocationTargetCode(
    runtimeClassPlan: KotlinTypeProjectionPlan,
    interfaceType: WinRTTypeDefinition,
    requiresAuthoringInvokeBridge: Boolean,
    semanticHelpers: WinRTMetadataSemanticHelpers,
): CodeBlock {
    if (!requiresAuthoringInvokeBridge) {
        return CodeBlock.of("value")
    }
    val bridgeOwner = semanticHelpers.getExclusiveToType(interfaceType)
        ?.takeUnless { owner -> owner.qualifiedName == runtimeClassPlan.type.qualifiedName }
        ?: return CodeBlock.of("value")
    return CodeBlock.of(
        "(value as %T)",
        projectionClassNameForQualifiedName(bridgeOwner.qualifiedName),
    )
}

private fun KotlinTypeProjectionPlan.requiresAuthoringInvokeBridge(interfaceName: String): Boolean {
    val rawName = interfaceName.substringBefore('<').removeSuffix("?")
    val qualifiedName = if ('.' in rawName) rawName else "${type.namespace}.$rawName"
    fun matches(candidate: String): Boolean {
        val candidateRawName = candidate.substringBefore('<').removeSuffix("?")
        return candidateRawName == rawName || candidateRawName == qualifiedName
    }
    return classMemberMergeDescriptor
        ?.interfaceDescriptors
        ?.any { descriptor ->
            matches(descriptor.interfaceTypeName) &&
                (descriptor.isOverridableInterface || descriptor.isProtectedInterface)
        } == true ||
        type.implementedInterfaces.any { implementation ->
            matches(implementation.interfaceName) && implementation.isOverridable
        }
}

internal fun KotlinProjectionSupportRenderer.authoringCcwAbiArgumentCount(parameters: List<KotlinProjectionAbiParameterBinding>): Int =
    parameters.sumOf(::authoringCcwAbiArgumentCount)

internal fun KotlinProjectionSupportRenderer.authoringCcwAbiArgumentCount(parameter: KotlinProjectionAbiParameterBinding): Int =
    if (parameter.typeBinding.kind == KotlinProjectionAbiValueKind.Array) 2 else 1

internal fun KotlinProjectionSupportRenderer.authoringCcwParameterRawIndex(
    parameters: List<KotlinProjectionAbiParameterBinding>,
    parameterIndex: Int,
): Int =
    parameters.take(parameterIndex).sumOf(::authoringCcwAbiArgumentCount)

internal fun KotlinProjectionSupportRenderer.authoringCcwLocalParameterName(parameterIndex: Int): String =
    "__arg$parameterIndex"

/** COM uses the ordinal in this list, including holes at either end of the interface. */
internal fun KotlinProjectionSupportRenderer.forEachCcwMethod(
    plan: KotlinTypeProjectionPlan,
    code: CodeBlock.Builder,
    render: (KotlinProjectionInstanceMemberBinding) -> Unit,
) {
    val methods = (plan.instanceMemberBindings + plan.removedSlots.values).sortedBy { it.slot }
    for (binding in methods) {
        if (plan.removedSlots[binding.slot] === binding) {
            code.add("%T(signature = %L, handler = { %T.E_NOTIMPL.value }),\n",
                WINRT_INSPECTABLE_METHOD_DEFINITION_CLASS_NAME, authoringCcwMethodSignatureCode(binding), KNOWN_HRESULTS_CLASS_NAME)
        } else render(binding)
    }
}
