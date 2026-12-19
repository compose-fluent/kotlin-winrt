package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.AnnotationSpec
import io.github.composefluent.winrt.compiler.callsites.OwnedProjectionResult
import io.github.composefluent.winrt.runtime.WinRTAsyncActionResultMethod
import io.github.composefluent.winrt.runtime.WinRTDelegateResultGetter
import io.github.composefluent.winrt.runtime.WinRTMappedVectorResultGetter

/** Preserve the three published binary markers while sharing dispatch and ownership checks. */
internal fun KotlinProjectionRenderer.ownedResultMarker(
    plan: KotlinTypeProjectionPlan,
    binding: KotlinProjectionInstanceMemberBinding,
    result: KotlinProjectionAbiTypeBinding,
    getter: Boolean,
    primaryReceiver: Boolean,
    parameterless: Boolean,
    checked: Boolean,
): AnnotationSpec? {
    if (!primaryReceiver || !parameterless || !checked || !plan.type.isSealedType ||
        plan.composableFactoryBindings.isNotEmpty() || binding.ownerInterfaceQualifiedName != binding.slotInterfaceQualifiedName
    ) return null
    val slot = OwnedProjectionResult.checkedSlot(binding.slot) ?: return null
    val shape = when {
        !getter && result.kind == KotlinProjectionAbiValueKind.MappedAsyncAction -> OwnedProjectionResult.Action(slot)
        !getter -> return null
        result.kind == KotlinProjectionAbiValueKind.Delegate -> OwnedProjectionResult.Delegate(slot)
        else -> OwnedProjectionResult.Vector(slot, result.kind == KotlinProjectionAbiValueKind.MappedVectorView,
            vectorSizeReaderProvider(result) ?: return null)
    }
    return when (shape) {
        is OwnedProjectionResult.Action -> AnnotationSpec.builder(WinRTAsyncActionResultMethod::class)
            .addMember("slot = %L", shape.slot)
        is OwnedProjectionResult.Delegate -> AnnotationSpec.builder(WinRTDelegateResultGetter::class)
            .addMember("slot = %L", shape.slot)
        is OwnedProjectionResult.Vector -> AnnotationSpec.builder(WinRTMappedVectorResultGetter::class)
            .addMember("slot = %L, view = %L, readerProvider = %S", shape.slot, shape.view, shape.readerProvider)
    }.build()
}
