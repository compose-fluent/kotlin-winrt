package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.TypeName

internal fun KotlinProjectionRenderer.renderInlineAbiInvocation(
    invokeTargetExpression: String,
    slotExpression: String,
    callPlan: KotlinProjectionAbiCallPlan,
    objectReceiver: Boolean = false,
    resultType: TypeName? = null,
): CodeBlock =
    renderInlineAbiInvocation(invokeTargetExpression, CodeBlock.of("%L", slotExpression), callPlan, objectReceiver, resultType)

internal fun KotlinProjectionRenderer.renderInlineAbiInvocation(
    invokeTargetExpression: String,
    slotExpression: CodeBlock,
    callPlan: KotlinProjectionAbiCallPlan,
    objectReceiver: Boolean = false,
    resultType: TypeName? = null,
): CodeBlock {
    val support = modulePlatformAbiCalls ?: inlineOnlyModulePlatformAbiCallSupport()
    val invocation = composeTypedProjectionCallSite(callPlan, support)
    return support.typedInvocation(
        referenceExpression = if (callPlan.parameterSlots.any { it.binding.name == invokeTargetExpression }) {
            "this.$invokeTargetExpression"
        } else invokeTargetExpression,
        slotExpression = slotExpression,
        invocation = invocation,
        objectReceiver = objectReceiver,
        functionBody = true,
        requireResult = resultType?.isNullable == false && invocation.plan.returnType.isNullable,
    )
}
