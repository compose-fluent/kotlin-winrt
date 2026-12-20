package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.runtime.WinRTCollectionInterfaceIds
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.asClassName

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
        val codec = collectionReferenceAdapterCode(element, hoistMetadata) ?: return null
        if (hoistMetadata) modulePlatformAbiCalls?.retainMetadataReference(codec)
        call.add(", %L", codec)
    }
    if (operation == adapter.fromAbiFunctionName && count == 2) {
        val generic = if (mapping.mutableCollectionKind != null) WinRTCollectionInterfaceIds.iMap
            else WinRTCollectionInterfaceIds.iMapView
        closedMapInterfaceId(generic, arguments[0], arguments[1])?.let { call.add(", %L", it) }
    }
    return call.add(")").build()
}
