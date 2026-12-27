package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.AnnotationSpec
import io.github.composefluent.winrt.compiler.callsites.OwnedProjectionResult
import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.runtime.WinRTAsyncActionResultMethod
import io.github.composefluent.winrt.runtime.WinRTOwnedAsyncResult
import io.github.composefluent.winrt.runtime.WinRTDelegateResultGetter
import io.github.composefluent.winrt.runtime.WinRTMappedVectorResultGetter

/** Preserve published binary markers while sharing dispatch and ownership checks. */
internal fun KotlinProjectionRenderer.ownedResultMarker(
    plan: KotlinTypeProjectionPlan,
    binding: KotlinProjectionInstanceMemberBinding,
    result: KotlinProjectionAbiTypeBinding,
    getter: Boolean,
    primaryReceiver: Boolean,
    parameters: List<KotlinProjectionAbiSlotPlan>,
    checked: Boolean,
): List<AnnotationSpec>? {
    if (!primaryReceiver || !checked || !plan.type.isSealedType ||
        plan.composableFactoryBindings.isNotEmpty() || binding.ownerInterfaceQualifiedName != binding.slotInterfaceQualifiedName
    ) return null
    val slot = OwnedProjectionResult.checkedSlot(binding.slot) ?: return null
    val progress = result.kind == KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress ||
        result.kind == KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress
    val shape = when {
        !getter -> {
            val output = when (result.kind) {
                KotlinProjectionAbiValueKind.MappedAsyncAction, KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress -> ""
                KotlinProjectionAbiValueKind.MappedAsyncOperation, KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress -> {
                    val value = result.typeArguments.firstOrNull() ?: return null
                    val signature = value.guidSignature ?: return null
                    val scalar = OwnedProjectionResult.Scalar.fromSignature(signature) ?: return null
                    if (resolveValueTypeName(value).toString() != scalar.kotlinName) return null
                    signature
                }
                else -> return null
            }
            val input = if (parameters.isEmpty()) "" else {
                val parameter = parameters.singleOrNull() ?: return null
                val recipe = parameter.recipePlan.recipe
                if (parameter.binding.category != WinRTMetadataParameterCategory.In ||
                    recipe.kind != WinRTProjectionCallSiteRecipeKind.VALUE || recipe.nullable ||
                    recipe.valueCarrier != WinRTProjectionCallSiteAbiCarrier.INT32) return null
                parameter.binding.typeBinding.guidSignature ?: return null
            }
            OwnedProjectionResult.async(slot, input, output) ?: return null
        }
        parameters.isNotEmpty() -> return null
        result.kind == KotlinProjectionAbiValueKind.Delegate -> OwnedProjectionResult.Delegate(slot)
        else -> OwnedProjectionResult.Vector(slot, result.kind == KotlinProjectionAbiValueKind.MappedVectorView,
            vectorSizeReaderProvider(result) ?: return null)
    }
    val contract = abiContract(when (shape) {
        is OwnedProjectionResult.Async -> if (progress) "progress" else "async"
        is OwnedProjectionResult.Delegate -> "delegate"
        is OwnedProjectionResult.Vector -> if (shape.view) "view" else "vector"
    }, slot)
    when (shape) {
        is OwnedProjectionResult.Async -> contract.addMember("input = %S, output = %S",
            shape.input?.signature.orEmpty(), shape.output?.signature.orEmpty())
        is OwnedProjectionResult.Vector -> contract.addMember("readerProvider = %S", shape.readerProvider)
        else -> Unit
    }
    if (progress) {
        val signature = result.typeArguments.lastOrNull()?.guidSignature ?: return null
        OwnedProjectionResult.Scalar.fromSignature(signature) ?: return null
        return listOf(contract.addMember("progress = %S", signature).build())
    }
    val legacy = when (shape) {
        is OwnedProjectionResult.Async -> if (shape.input == null && shape.output == null) {
            AnnotationSpec.builder(WinRTAsyncActionResultMethod::class).addMember("slot = %L", shape.slot)
        } else {
            AnnotationSpec.builder(WinRTOwnedAsyncResult::class)
                .addMember("slot = %L, input = %S, output = %S", shape.slot,
                    shape.input?.signature.orEmpty(), shape.output?.signature.orEmpty())
        }
        is OwnedProjectionResult.Delegate -> AnnotationSpec.builder(WinRTDelegateResultGetter::class)
            .addMember("slot = %L", shape.slot)
        is OwnedProjectionResult.Vector -> AnnotationSpec.builder(WinRTMappedVectorResultGetter::class)
            .addMember("slot = %L, view = %L, readerProvider = %S", shape.slot, shape.view, shape.readerProvider)
    }.build()
    return listOf(contract.build(), legacy)
}

internal fun abiContract(kind: String, slot: Int) = abiContract(kind, com.squareup.kotlinpoet.CodeBlock.of("%L", slot))

internal fun abiContract(kind: String, slot: com.squareup.kotlinpoet.CodeBlock) =
    AnnotationSpec.builder(io.github.composefluent.winrt.runtime.WinRTAbiContract::class)
        .tag(OmitFromFacadeSize::class, OmitFromFacadeSize)
        .addMember("kind = %S, slot = %L, version = 1", kind, slot)
