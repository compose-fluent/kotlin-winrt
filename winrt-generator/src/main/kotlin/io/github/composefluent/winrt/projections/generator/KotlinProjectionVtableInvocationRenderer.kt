package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.UNIT

internal fun KotlinProjectionRenderer.renderInlineAbiInvocation(
    invokeTargetExpression: String,
    slotExpression: String,
    callPlan: KotlinProjectionAbiCallPlan,
    objectReceiver: Boolean = false,
): CodeBlock =
    renderInlineAbiInvocation(invokeTargetExpression, CodeBlock.of("%L", slotExpression), callPlan, objectReceiver)

internal fun KotlinProjectionRenderer.renderInlineAbiInvocation(
    invokeTargetExpression: String,
    slotExpression: CodeBlock,
    callPlan: KotlinProjectionAbiCallPlan,
    objectReceiver: Boolean = false,
): CodeBlock {
    val support = modulePlatformAbiCalls ?: inlineOnlyModulePlatformAbiCallSupport()
    val invocation = composeTypedProjectionCallSite(callPlan, support)
    val expression = support.typedInvocation(
        referenceExpression = if (callPlan.parameterSlots.any { it.binding.name == invokeTargetExpression }) {
            "this.$invokeTargetExpression"
        } else invokeTargetExpression,
        slotExpression = slotExpression,
        invocation = invocation,
        objectReceiver = objectReceiver,
    )
    return CodeBlock.builder()
        .apply {
            if (invocation.plan.returnType == UNIT) {
                add("%L\n", expression)
            } else {
                add("return(%L)\n", expression)
            }
        }
        .build()
}
