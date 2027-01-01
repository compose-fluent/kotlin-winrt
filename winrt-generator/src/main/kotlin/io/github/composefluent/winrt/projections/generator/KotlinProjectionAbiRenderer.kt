package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTAbiMarshalerPlanDescriptor
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ParameterizedTypeName
import com.squareup.kotlinpoet.TypeName

internal fun KotlinProjectionRenderer.buildAbiCallPlan(
    binding: KotlinProjectionInstanceMemberBinding,
): KotlinProjectionAbiCallPlan? =
    buildAbiCallPlan(
        binding.returnBinding,
        binding.parameterBindings,
        binding.marshalerPlanDescriptor,
        suppressHResultCheck = binding.suppressHResultCheck,
    )

internal fun KotlinProjectionRenderer.buildAbiCallPlan(
    returnBinding: KotlinProjectionAbiTypeBinding,
    parameterBindings: List<KotlinProjectionAbiParameterBinding>,
    marshalerPlanDescriptor: WinRTAbiMarshalerPlanDescriptor? = null,
    suppressHResultCheck: Boolean = marshalerPlanDescriptor?.hasNoExceptionAttribute == true,
): KotlinProjectionAbiCallPlan? {
    if (
        returnBinding.containsOpenGenericShape() ||
        parameterBindings.any { parameter -> parameter.typeBinding.containsOpenGenericShape() }
    ) {
        return null
    }
    val parameterSlots = parameterBindings.map { parameterBinding ->
        val slot = marshalerPlanDescriptor?.marshalers?.firstOrNull { !it.isReturn && it.name == parameterBinding.name }
        val effectiveBinding = parameterBinding.copy(category = slot?.category ?: parameterBinding.category)
        KotlinProjectionAbiSlotPlan(
            binding = effectiveBinding,
            recipePlan = buildCallSiteRecipe(effectiveBinding.typeBinding, effectiveBinding.category),
        )
    }
    val returnRecipePlan = when (returnBinding.kind) {
        KotlinProjectionAbiValueKind.Unit -> null
        else -> buildCallSiteRecipe(returnBinding, category = null)
    }
    return KotlinProjectionAbiCallPlan(
        returnBinding = returnBinding,
        parameterSlots = parameterSlots,
        returnRecipePlan = returnRecipePlan,
        descriptor = marshalerPlanDescriptor,
        suppressHResultCheck = suppressHResultCheck || marshalerPlanDescriptor?.hasNoExceptionAttribute == true,
    )
}

internal fun KotlinProjectionRenderer.requireAbiCallPlan(
    bindingName: String,
    returnBinding: KotlinProjectionAbiTypeBinding,
    parameterBindings: List<KotlinProjectionAbiParameterBinding>,
    marshalerPlanDescriptor: WinRTAbiMarshalerPlanDescriptor? = null,
    suppressHResultCheck: Boolean = marshalerPlanDescriptor?.hasNoExceptionAttribute == true,
): KotlinProjectionAbiCallPlan {
    return requireNotNull(buildAbiCallPlan(returnBinding, parameterBindings, marshalerPlanDescriptor, suppressHResultCheck)) {
        val unsupportedKinds = (parameterBindings.map { it.typeBinding } + returnBinding)
            .filter(KotlinProjectionAbiTypeBinding::containsOpenGenericShape)
            .map(KotlinProjectionAbiTypeBinding::describeAbiKind)
            .distinct()
            .joinToString(", ")
        "Open generic WinMD member $bindingName is API-only and cannot produce an ABI call plan for $unsupportedKinds."
    }
}

internal val KotlinProjectionAbiTypeBinding.isNullableAbiReturn: Boolean
    get() = isNullableAbiTypeName

internal val KotlinProjectionAbiTypeBinding.isNullableAbiTypeName: Boolean
    get() = referenceNullable || typeName.trim().endsWith("?") || resolvedTypeName.trim().endsWith("?")

internal fun KotlinProjectionRenderer.resolvedReturnClassName(
    returnBinding: KotlinProjectionAbiTypeBinding,
): ClassName? =
    runCatching { resolveTypeName(returnBinding.typeName.rawProjectionTypeName()) as? ClassName }.getOrNull()
        ?: runCatching { resolveTypeName(returnBinding.resolvedTypeName.rawProjectionTypeName()) as? ClassName }.getOrNull()

private fun String.rawProjectionTypeName(): String =
    trim().removeSuffix("?").substringBefore('<')

internal fun KotlinProjectionRenderer.delegateFromBorrowedAbiCode(
    binding: KotlinProjectionAbiTypeBinding,
    pointerExpression: CodeBlock,
    handler: TypeName? = null,
): CodeBlock {
    staticDelegateFromBorrowedAbiCode(binding, pointerExpression, handler)?.let { return it }
    val delegateType = requireNotNull(projectedClassName(binding)) {
        "Delegate ${binding.describeAbiKind()} has no renderable projected class."
    }
    val invokeShape = requireNotNull(outboundDelegateInvokeShape(binding) ?: binding.delegateInvokeShape) {
        "Delegate ${binding.describeAbiKind()} has no closed invoke shape."
    }
    val interfaceId = requireNotNull(delegateInterfaceIdCode(binding, invokeShape)) {
        "Delegate ${binding.describeAbiKind()} has no renderable closed interface IID."
    }
    val typeArguments = CodeBlock.builder()
    binding.typeArguments.forEachIndexed { index, typeArgument ->
        if (index > 0) {
            typeArguments.add(", ")
        }
        typeArguments.add("%T", (handler as? ParameterizedTypeName)?.typeArguments?.get(index) ?: resolveValueTypeName(typeArgument))
    }
    return CodeBlock.of(
        """
        run {
            val __delegatePointer = %L
            if (%T.isNull(__delegatePointer)) {
                null
            } else {
                val __ownedDelegatePointer = %T(
                    pointer = __delegatePointer.asRawComPtr(),
                    interfaceId = %L,
                    preventReleaseOnDispose = true,
                ).use { __borrowed -> __borrowed.acquireOwnedPointer().asRawAddress() }
                %L
            }
        }
        """.trimIndent(),
        pointerExpression,
        PLATFORM_ABI_CLASS_NAME,
        IUNKNOWN_REFERENCE_CLASS_NAME,
        interfaceId,
        if (binding.typeArguments.isEmpty()) {
            CodeBlock.of("%T.Metadata.fromAbi(__ownedDelegatePointer)", delegateType)
        } else {
            CodeBlock.of(
                "%T.Metadata.fromAbi<%L>(__ownedDelegatePointer, %L)",
                delegateType,
                typeArguments.build(),
                interfaceId,
            )
        },
    )
}

internal fun KotlinProjectionRenderer.delegateFromOwnedAbiCode(
    binding: KotlinProjectionAbiTypeBinding,
    pointerExpression: CodeBlock,
): CodeBlock {
    val delegateType = requireNotNull(projectedClassName(binding)) {
        "Delegate ${binding.describeAbiKind()} has no renderable projected class."
    }
    if (binding.typeArguments.isEmpty()) {
        return CodeBlock.of("%T.Metadata.fromAbi(%L)", delegateType, pointerExpression)
    }
    val invokeShape = requireNotNull(outboundDelegateInvokeShape(binding)) {
        "Delegate ${binding.describeAbiKind()} has no closed invoke shape."
    }
    val interfaceId = requireNotNull(delegateInterfaceIdCode(binding, invokeShape)) {
        "Delegate ${binding.describeAbiKind()} has no renderable closed interface IID."
    }
    val typeArguments = CodeBlock.builder()
    binding.typeArguments.forEachIndexed { index, typeArgument ->
        if (index > 0) {
            typeArguments.add(", ")
        }
        typeArguments.add("%T", resolveValueTypeName(typeArgument))
    }
    return CodeBlock.of(
        "%T.Metadata.fromAbi<%L>(%L, %L)",
        delegateType,
        typeArguments.build(),
        pointerExpression,
        interfaceId,
    )
}
