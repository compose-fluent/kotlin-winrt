package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTAbiMarshalerPlanDescriptor
import io.github.composefluent.winrt.metadata.WinRTAbiMarshalerSlotDescriptor
import io.github.composefluent.winrt.metadata.WinRTCustomMappedMemberOutputDescriptor
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTEventInvokeDescriptor
import io.github.composefluent.winrt.metadata.WinRTFactorySurfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTGuidSignatureDescriptor
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTInterfaceMemberSignatureSetDescriptor
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionInventory
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionInventoryBuilder
import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.metadata.WinRTModuleActivationAndAuthoringDescriptor
import io.github.composefluent.winrt.metadata.WinRTMethodVtableDescriptor
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTObjectReferenceSurfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTRequiredInterfaceAugmentationDescriptor
import io.github.composefluent.winrt.metadata.WinRTSignatureWriterDescriptor
import io.github.composefluent.winrt.metadata.WinRTTypeDeclarationDescriptor
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTMetadataValidationOptions
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.requireValidForProjection
import io.github.composefluent.winrt.metadata.semanticHelpers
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
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.RawAddress
import io.github.composefluent.winrt.runtime.NativeNestedStructFieldSpec
import io.github.composefluent.winrt.runtime.NativeScalarFieldSpec
import io.github.composefluent.winrt.runtime.NativeStructLayout
import io.github.composefluent.winrt.runtime.NativeStructScalarKind
import io.github.composefluent.winrt.runtime.WinRTBindableIterableProjection
import io.github.composefluent.winrt.runtime.WinRTBindableVectorProjection
import io.github.composefluent.winrt.runtime.WinRTBindableVectorViewProjection
import io.github.composefluent.winrt.runtime.WinRTCollectionInterfaceIds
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
import kotlin.io.path.extension

internal fun KotlinProjectionRenderer.readOnlyCollectionProjectedType(
    binding: KotlinProjectionReadOnlyCollectionBinding,
): TypeName = when (binding.kind) {
    KotlinProjectionReadOnlyCollectionKind.Iterable ->
        Iterable::class.asClassName().parameterizedBy(resolveValueTypeName(requireNotNull(binding.elementBinding)))
    KotlinProjectionReadOnlyCollectionKind.VectorView ->
        List::class.asClassName().parameterizedBy(resolveValueTypeName(requireNotNull(binding.elementBinding)))
    KotlinProjectionReadOnlyCollectionKind.MapView ->
        Map::class.asClassName().parameterizedBy(
            resolveValueTypeName(requireNotNull(binding.keyBinding)),
            resolveValueTypeName(requireNotNull(binding.valueBinding)),
        )
}

internal fun KotlinProjectionRenderer.mutableCollectionProjectedType(
    binding: KotlinProjectionMutableCollectionBinding,
): TypeName = when (binding.kind) {
    KotlinProjectionMutableCollectionKind.Vector ->
        MUTABLE_LIST_CLASS_NAME.parameterizedBy(resolveValueTypeName(requireNotNull(binding.elementBinding)))
    KotlinProjectionMutableCollectionKind.Map ->
        MUTABLE_MAP_CLASS_NAME.parameterizedBy(
            resolveValueTypeName(requireNotNull(binding.keyBinding)),
            resolveValueTypeName(requireNotNull(binding.valueBinding)),
        )
}

internal fun KotlinProjectionRenderer.addMutableCollectionDelegateSupport(
    builder: TypeSpec.Builder,
    binding: KotlinProjectionMutableCollectionBinding,
) {
    builder.addManagedValueCacheProperty(
        name = binding.delegatePropertyName,
        type = mutableCollectionProjectedType(binding),
        createValue = renderMutableCollectionDelegateInitializer(binding),
    )
}

internal fun KotlinProjectionRenderer.renderMutableCollectionDelegateInitializer(
    binding: KotlinProjectionMutableCollectionBinding,
): CodeBlock = collectionDelegateInitializer(
    collectionSlotMapping(binding.slotInterfaceQualifiedName) { it.mutableCollectionKind == binding.kind },
    binding.ownerCachePropertyName,
    if (binding.kind == KotlinProjectionMutableCollectionKind.Map) {
        listOf(requireNotNull(binding.keyBinding), requireNotNull(binding.valueBinding))
    } else listOfNotNull(binding.elementBinding),
)

internal fun KotlinProjectionRenderer.addReadOnlyCollectionDelegateSupport(
    builder: TypeSpec.Builder,
    binding: KotlinProjectionReadOnlyCollectionBinding,
) {
    builder.addManagedValueCacheProperty(
        name = binding.delegatePropertyName,
        type = readOnlyCollectionProjectedType(binding),
        createValue = renderReadOnlyCollectionDelegateInitializer(binding),
    )
}

internal fun KotlinProjectionRenderer.renderReadOnlyCollectionDelegateInitializer(
    binding: KotlinProjectionReadOnlyCollectionBinding,
): CodeBlock = collectionDelegateInitializer(
    collectionSlotMapping(binding.slotInterfaceQualifiedName) { it.readOnlyCollectionKind == binding.kind },
    binding.ownerCachePropertyName,
    if (binding.kind == KotlinProjectionReadOnlyCollectionKind.MapView) {
        listOf(requireNotNull(binding.keyBinding), requireNotNull(binding.valueBinding))
    } else listOfNotNull(binding.elementBinding),
)

// A custom slot owner can implement the planned collection shape under its own name.
private inline fun collectionSlotMapping(
    name: String,
    matches: (KotlinProjectionMappedType) -> Boolean,
): KotlinProjectionMappedType =
    mappedTypeByAbiName(name.substringBefore('<').removeSuffix("?"))?.takeIf(matches)
        ?: MAPPED_TYPES.single { matches(it) && !it.isBindableCollectionMapping() }

private fun KotlinProjectionRenderer.collectionDelegateInitializer(
    mapping: KotlinProjectionMappedType,
    owner: String,
    arguments: List<KotlinProjectionAbiTypeBinding>,
): CodeBlock {
    val bindable = mapping.isBindableCollectionMapping()
    // Bindable projections query the borrowed reference. Typed projections consume an owned pointer.
    val input = if (bindable) CodeBlock.of("%L", owner) else CodeBlock.of("%L.acquireOwnedPointer().asRawAddress()", owner)
    val projection = collectionProjectionCall(mapping, arguments, "fromAbi", input, hoistMetadata = true)
        ?: error("Missing runtime collection element ABI for ${mapping.abiQualifiedName}")
    return if (bindable) CodeBlock.of("%L\n", projection)
    else CodeBlock.of("%L ?: error(%S)\n", projection, "WINRT_E_NULL_ABI_RETURN")
}

internal fun KotlinProjectionRenderer.renderCollectionInvocation(
    invokeTargetExpression: String,
    slotInterfaceQualifiedName: String,
    slotConstantName: String,
    returnBinding: KotlinProjectionAbiTypeBinding,
    parameterBindings: List<KotlinProjectionAbiParameterBinding> = emptyList(),
): CodeBlock {
    val slotExpression = CodeBlock.of("%T.Metadata.%L", projectionClassName(slotInterfaceQualifiedName), slotConstantName)
    val callPlan = requireAbiCallPlan(
        bindingName = "${slotInterfaceQualifiedName.substringAfterLast('.')}_$slotConstantName",
        returnBinding = returnBinding,
        parameterBindings = parameterBindings,
    )
    return renderInlineAbiInvocation(
        invokeTargetExpression = invokeTargetExpression,
        slotExpression = slotExpression,
        callPlan = callPlan,
    )
}

// Element adapters and interface ownership do not depend on the generated caller.
internal fun KotlinProjectionRenderer.collectionProjectionCall(
    binding: KotlinProjectionAbiTypeBinding,
    operation: String,
    value: CodeBlock,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    val mapping = mappedTypeByAbiKind(binding.kind)
        ?: mappedTypeByAbiName(binding.resolvedTypeName.removeSuffix("?"))?.takeIf { it.abiValueKind == binding.kind }
        ?: return null
    return collectionProjectionCall(mapping, binding.typeArguments, operation, value, hoistMetadata)
}

private fun KotlinProjectionRenderer.collectionProjectionCall(
    mapping: KotlinProjectionMappedType,
    arguments: List<KotlinProjectionAbiTypeBinding>,
    operation: String,
    value: CodeBlock,
    hoistMetadata: Boolean,
): CodeBlock? {
    if (mapping.readOnlyCollectionKind == null && mapping.mutableCollectionKind == null) return null
    val adapter = mapping.callSiteAdapter ?: return null
    val owner = adapter.runtimeProjectionClassName ?: return null
    val count = adapter.inputTypeArgumentAdapterCount
    if (count == 0) return CodeBlock.of("%T.%L(%L)", owner, operation, value)
    if (arguments.size != count) return null
    val call = CodeBlock.builder().add("%T.%L(%L", owner, operation, value)
    for (element in arguments) {
        call.add(", %L", collectionReferenceAdapterCode(element, hoistMetadata) ?: return null)
    }
    if (operation == adapter.fromAbiFunctionName && count == 2) {
        val generic = if (mapping.mutableCollectionKind != null) WinRTCollectionInterfaceIds.iMap
            else WinRTCollectionInterfaceIds.iMapView
        closedMapInterfaceId(generic, arguments[0], arguments[1])?.let { call.add(", %L", it) }
    }
    return call.add(")").build()
}
