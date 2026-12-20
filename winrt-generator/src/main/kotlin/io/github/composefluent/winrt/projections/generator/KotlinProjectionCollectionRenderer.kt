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
): CodeBlock = when (binding.kind) {
    KotlinProjectionMutableCollectionKind.Vector ->
        bindableCollectionDelegateInitializer(binding.slotInterfaceQualifiedName, binding.ownerCachePropertyName)
            ?: runtimeMutableCollectionDelegateInitializer(binding)
            ?: error("Missing runtime collection element ABI for $binding")
    KotlinProjectionMutableCollectionKind.Map ->
        runtimeMutableCollectionDelegateInitializer(binding)
            ?: error("Missing runtime collection element ABI for $binding")
}

private fun KotlinProjectionRenderer.runtimeMutableCollectionDelegateInitializer(
    binding: KotlinProjectionMutableCollectionBinding,
): CodeBlock? =
    when (binding.kind) {
        KotlinProjectionMutableCollectionKind.Vector -> {
            // CsWinRT's collection facade retains its own object reference. Our fromAbi
            // consumes an owned reference, so never transfer the cache's borrowed pointer.
            val elementAdapter = collectionReferenceAdapterCode(requireNotNull(binding.elementBinding)) ?: return null
            CodeBlock.of(
                "%T.fromAbi(%L.acquireOwnedPointer().asRawAddress(), %L) ?: error(%S)\n",
                WINRT_LIST_PROJECTION_CLASS_NAME,
                binding.ownerCachePropertyName,
                elementAdapter,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
        KotlinProjectionMutableCollectionKind.Map -> {
            val arguments = closedMapProjectionArguments(
                WinRTCollectionInterfaceIds.iMap, requireNotNull(binding.keyBinding), requireNotNull(binding.valueBinding),
            ) ?: return null
            CodeBlock.of(
                "%T.fromAbi(%L.acquireOwnedPointer().asRawAddress(), %L) ?: error(%S)\n",
                WINRT_DICTIONARY_PROJECTION_CLASS_NAME,
                binding.ownerCachePropertyName,
                arguments,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
    }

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
): CodeBlock = when (binding.kind) {
    KotlinProjectionReadOnlyCollectionKind.Iterable ->
        bindableCollectionDelegateInitializer(binding.slotInterfaceQualifiedName, binding.ownerCachePropertyName)
            ?: runtimeReadOnlyCollectionDelegateInitializer(binding)
            ?: error("Missing runtime collection element ABI for $binding")
    KotlinProjectionReadOnlyCollectionKind.VectorView ->
        bindableCollectionDelegateInitializer(binding.slotInterfaceQualifiedName, binding.ownerCachePropertyName)
            ?: runtimeReadOnlyCollectionDelegateInitializer(binding)
            ?: error("Missing runtime collection element ABI for $binding")
    KotlinProjectionReadOnlyCollectionKind.MapView ->
        runtimeReadOnlyCollectionDelegateInitializer(binding)
            ?: error("Missing runtime collection element ABI for $binding")
}

private fun KotlinProjectionRenderer.runtimeReadOnlyCollectionDelegateInitializer(
    binding: KotlinProjectionReadOnlyCollectionBinding,
): CodeBlock? =
    when (binding.kind) {
        KotlinProjectionReadOnlyCollectionKind.Iterable -> {
            val elementAdapter = collectionReferenceAdapterCode(requireNotNull(binding.elementBinding)) ?: return null
            CodeBlock.of(
                "%T.fromAbi(%L.acquireOwnedPointer().asRawAddress(), %L) ?: error(%S)\n",
                WINRT_ITERABLE_PROJECTION_CLASS_NAME,
                binding.ownerCachePropertyName,
                elementAdapter,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
        KotlinProjectionReadOnlyCollectionKind.VectorView -> {
            val elementAdapter = collectionReferenceAdapterCode(requireNotNull(binding.elementBinding)) ?: return null
            CodeBlock.of(
                "%T.fromAbi(%L.acquireOwnedPointer().asRawAddress(), %L) ?: error(%S)\n",
                WINRT_READ_ONLY_LIST_PROJECTION_CLASS_NAME,
                binding.ownerCachePropertyName,
                elementAdapter,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
        KotlinProjectionReadOnlyCollectionKind.MapView -> {
            val arguments = closedMapProjectionArguments(
                WinRTCollectionInterfaceIds.iMapView, requireNotNull(binding.keyBinding), requireNotNull(binding.valueBinding),
            ) ?: return null
            CodeBlock.of(
                "%T.fromAbi(%L.acquireOwnedPointer().asRawAddress(), %L) ?: error(%S)\n",
                WINRT_READ_ONLY_DICTIONARY_PROJECTION_CLASS_NAME,
                binding.ownerCachePropertyName,
                arguments,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
    }

private fun bindableCollectionDelegateInitializer(
    slotInterfaceQualifiedName: String,
    ownerCachePropertyName: String,
): CodeBlock? =
    when (mappedTypeByAbiName(slotInterfaceQualifiedName)?.abiValueKind) {
        KotlinProjectionAbiValueKind.MappedBindableIterable ->
            CodeBlock.of("%T.fromAbi(%L)\n", WINRT_BINDABLE_ITERABLE_PROJECTION_CLASS_NAME, ownerCachePropertyName)
        KotlinProjectionAbiValueKind.MappedBindableVectorView ->
            CodeBlock.of("%T.fromAbi(%L)\n", WINRT_BINDABLE_VECTOR_VIEW_PROJECTION_CLASS_NAME, ownerCachePropertyName)
        KotlinProjectionAbiValueKind.MappedBindableVector ->
            CodeBlock.of("%T.fromAbi(%L)\n", WINRT_BINDABLE_VECTOR_PROJECTION_CLASS_NAME, ownerCachePropertyName)
        else -> null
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
    ) ?: error("Generator read-only collection parity failed to emit $slotInterfaceQualifiedName.$slotConstantName")
}

internal fun KotlinProjectionRenderer.closedMapProjectionArguments(
    genericIid: Guid,
    key: KotlinProjectionAbiTypeBinding,
    value: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    val keyAdapter = collectionReferenceAdapterCode(key, hoistMetadata) ?: return null
    val valueAdapter = collectionReferenceAdapterCode(value, hoistMetadata) ?: return null
    val iid = closedMapInterfaceId(genericIid, key, value) ?: return CodeBlock.of("%L, %L", keyAdapter, valueAdapter)
    return CodeBlock.of("%L, %L, %L", keyAdapter, valueAdapter, iid)
}

// Both directions of the authored ABI use the same collection owner and closed
// element adapters. The caller selects the operation that matches pointer ownership.
internal fun KotlinProjectionRenderer.collectionProjectionCall(
    binding: KotlinProjectionAbiTypeBinding,
    operation: String,
    value: CodeBlock,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    val mapping = mappedTypeByAbiKind(binding.kind)
        ?: mappedTypeByAbiName(binding.resolvedTypeName.removeSuffix("?"))?.takeIf { it.abiValueKind == binding.kind }
        ?: return null
    if (mapping.readOnlyCollectionKind == null && mapping.mutableCollectionKind == null) return null
    val adapter = mapping.callSiteAdapter ?: return null
    val owner = adapter.runtimeProjectionClassName ?: return null
    val count = adapter.inputTypeArgumentAdapterCount
    if (count == 0) return CodeBlock.of("%T.%L(%L)", owner, operation, value)
    if (binding.typeArguments.size != count) return null
    val call = CodeBlock.builder().add("%T.%L(%L", owner, operation, value)
    for (element in binding.typeArguments) {
        call.add(", %L", collectionReferenceAdapterCode(element, hoistMetadata) ?: return null)
    }
    return call.add(")").build()
}
