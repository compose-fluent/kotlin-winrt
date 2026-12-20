package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.isWinRTValueType
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.WinRTCollectionInterfaceIds
import io.github.composefluent.winrt.runtime.WinRTAsyncInterfaceIds
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.TypeName

// Incoming COM references are borrowed. Only output codecs receive an owned ABI result.
internal fun KotlinProjectionRenderer.borrowedReferenceExpression(
    binding: KotlinProjectionAbiTypeBinding,
    pointer: CodeBlock,
): CodeBlock? = when (binding.kind) {
    KotlinProjectionAbiValueKind.UnknownReference ->
        CodeBlock.of("%M(%L, %T.IUnknown)", ACQUIRE_BORROWED_INTERFACE_REFERENCE_FUNCTION_NAME, pointer, IID_CLASS_NAME)
    KotlinProjectionAbiValueKind.InspectableReference ->
        CodeBlock.of("%M(%L)", ACQUIRE_BORROWED_INSPECTABLE_REFERENCE_FUNCTION_NAME, pointer)
    else -> asyncReferenceExpression(binding, pointer, ownsAbi = false)
        ?.let(::retainProjectionMetadata)
}

internal fun KotlinProjectionRenderer.borrowedProjectedInterfaceExpression(
    binding: KotlinProjectionAbiTypeBinding,
    pointer: CodeBlock,
    ownerIdentity: String? = supportOwnerIdentity,
): CodeBlock {
    val helper = binding.closedGenericProjectionHelperClassName(ownerIdentity)
    val owner = helper?.let { CodeBlock.of("%T", it) }
        ?: CodeBlock.of("%T.Metadata", resolveTypeName(binding.resolvedTypeName).copy(nullable = false))
    val iid = if (helper != null) CodeBlock.of("%L.TYPE_HANDLE.interfaceId", owner) else CodeBlock.of("%L.IID", owner)
    val reference = CodeBlock.of("%M(%L, %L)", ACQUIRE_BORROWED_INTERFACE_REFERENCE_FUNCTION_NAME, pointer, iid)
    return if (binding.isNullableAbiTypeName) CodeBlock.of("%L?.let { %L.wrap(it) }", reference, owner)
    else CodeBlock.of("%L.wrap(requireNotNull(%L))", owner, reference)
}

internal fun KotlinProjectionRenderer.asyncReferenceExpression(
    returnBinding: KotlinProjectionAbiTypeBinding,
    pointerExpression: CodeBlock,
    ownsAbi: Boolean = true,
): CodeBlock? =
    when (returnBinding.kind) {
        KotlinProjectionAbiValueKind.MappedAsyncAction ->
            if (ownsAbi) CodeBlock.of("%T.fromOwnedAction(%L)", WINRT_ASYNC_PROJECTION_INTEROP_CLASS_NAME, pointerExpression)
            else CodeBlock.of("%T.fromBorrowedAction(%L)", WINRT_ASYNC_PROJECTION_INTEROP_CLASS_NAME, pointerExpression)
        KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress ->
            asyncActionWithProgressExpression(returnBinding, pointerExpression, ownsAbi)
        KotlinProjectionAbiValueKind.MappedAsyncOperation,
        KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress ->
            asyncOperationExpression(returnBinding, pointerExpression, ownsAbi)
        else -> null
    }

private fun KotlinProjectionRenderer.asyncActionWithProgressExpression(
    returnBinding: KotlinProjectionAbiTypeBinding,
    pointerExpression: CodeBlock,
    ownsAbi: Boolean,
): CodeBlock? {
    val progressBinding = returnBinding.typeArguments.singleOrNull() ?: return null
    val factory = if (ownsAbi) "fromOwnedActionWithProgress" else "fromBorrowedActionWithProgress"
    return CodeBlock.builder()
        .add("%T.%L<%T>(\n", WINRT_ASYNC_PROJECTION_INTEROP_CLASS_NAME, factory, resolveValueTypeName(progressBinding))
        .indent()
        .add("pointer = %L,\n", pointerExpression)
        .apply {
            add("interfaceId = %L,\n", asyncInterfaceId(returnBinding) ?: return null)
            add("progressHandlerInterfaceId = %L,\n",
                asyncId(returnBinding, WinRTAsyncInterfaceIds.AsyncActionProgressHandlerGeneric) ?: return null)
            add("completedHandlerInterfaceId = %L,\n",
                asyncId(returnBinding, WinRTAsyncInterfaceIds.AsyncActionWithProgressCompletedHandlerGeneric) ?: return null)
        }
        .unindent()
        .add(")")
        .build()
}

private fun KotlinProjectionRenderer.asyncOperationExpression(
    returnBinding: KotlinProjectionAbiTypeBinding,
    pointerExpression: CodeBlock,
    ownsAbi: Boolean,
): CodeBlock? {
    val withProgress = returnBinding.kind == KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress
    val arguments = returnBinding.typeArguments
    if (arguments.size != (if (withProgress) 2 else 1)) return null
    val result = arguments.first()
    val progress = arguments.getOrNull(1)
    val factory = (if (ownsAbi) "fromOwnedOperation" else "fromBorrowedOperation") +
        if (withProgress) "WithProgress" else ""
    return CodeBlock.builder().apply {
        add("%T.%L<%T", WINRT_ASYNC_PROJECTION_INTEROP_CLASS_NAME, factory, resolveValueTypeName(result))
        if (progress != null) add(", %T", resolveValueTypeName(progress))
        add(">(\n")
        indent()
        add("pointer = %L,\n", pointerExpression)
        val completedId = if (withProgress) WinRTAsyncInterfaceIds.AsyncOperationWithProgressCompletedHandlerGeneric
            else WinRTAsyncInterfaceIds.AsyncOperationCompletedHandlerGeneric
        add("interfaceId = %L,\n", asyncInterfaceId(returnBinding) ?: return null)
        if (withProgress) {
            add("progressHandlerInterfaceId = %L,\n",
                asyncId(returnBinding, WinRTAsyncInterfaceIds.AsyncOperationProgressHandlerGeneric) ?: return null)
        }
        add("completedHandlerInterfaceId = %L,\n", asyncId(returnBinding, completedId) ?: return null)

        // GetResults uses the same typed invocation and ownership rules as a synchronous getter.
        val plan = buildAbiCallPlan(result, emptyList()) ?: return null
        val support = modulePlatformAbiCalls ?: inlineOnlyModulePlatformAbiCallSupport()
        val invocation = composeTypedProjectionCallSite(plan, support)
        val slots = if (withProgress) WINRT_ASYNC_OPERATION_WITH_PROGRESS_VFTBL_SLOTS_CLASS_NAME
            else WINRT_ASYNC_OPERATION_VFTBL_SLOTS_CLASS_NAME
        val read = support.typedInvocation("operation", CodeBlock.of("%T.GetResults", slots), invocation)
        add("resultReader = { operation -> %L },\n", read)
        unindent()
        add(")")
    }.build()
}

internal fun KotlinProjectionRenderer.detachAsyncResult(
    binding: KotlinProjectionAbiTypeBinding,
    value: CodeBlock,
): CodeBlock? {
    val iid = asyncInterfaceId(binding) ?: return null
    return CodeBlock.of(
        "%T.detachCCWForObject(%L, %L)", COM_WRAPPERS_SUPPORT_CLASS_NAME, value, retainProjectionMetadata(iid),
    )
}

internal fun KotlinProjectionRenderer.asyncInterfaceId(binding: KotlinProjectionAbiTypeBinding): CodeBlock? {
    val generic = when (binding.kind) {
        KotlinProjectionAbiValueKind.MappedAsyncAction ->
            return CodeBlock.of("%T.IAsyncAction", WINRT_ASYNC_INTERFACE_IDS_CLASS_NAME)
        KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress -> WinRTAsyncInterfaceIds.IAsyncActionWithProgressGeneric
        KotlinProjectionAbiValueKind.MappedAsyncOperation -> WinRTAsyncInterfaceIds.IAsyncOperationGeneric
        KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress -> WinRTAsyncInterfaceIds.IAsyncOperationWithProgressGeneric
        else -> return null
    }
    val arity = if (binding.kind == KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress) 2 else 1
    if (binding.typeArguments.size != arity) return null
    return asyncId(binding, generic)
}

private fun KotlinProjectionRenderer.asyncId(
    binding: KotlinProjectionAbiTypeBinding,
    genericInterfaceId: Guid,
): CodeBlock? {
    val arguments = binding.typeArguments
    if (arguments.any { it.guidSignature == null }) {
        val id = CodeBlock.builder().add("%T.createFromParameterizedInterface(%T(%S)",
            PARAMETERIZED_INTERFACE_ID_CLASS_NAME, GUID_CLASS_NAME, genericInterfaceId.toString())
        for (argument in arguments) id.add(", %L", asyncOperationResultTypeSignature(argument) ?: return null)
        return id.add(")").build()
    }
    val signature = parameterizedProjectionSignature(genericInterfaceId, *arguments.map { requireNotNull(it.guidSignature) }.toTypedArray())
    return closedProjectionIid(signature)
}

internal fun KotlinProjectionRenderer.asyncOperationResultTypeSignature(
    resultBinding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? = abiTypeSignature(resultBinding, hoistMetadata)

internal fun KotlinProjectionRenderer.referenceReadbackExpression(
    typeBinding: KotlinProjectionAbiTypeBinding,
    projectionClass: ClassName,
    resultOutName: String,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    typedReferenceReadbackExpression(
        typeBinding,
        CodeBlock.of("%T.readPointer(%L)", PLATFORM_ABI_CLASS_NAME, resultOutName),
    )?.let { return it }
    val projectedType = resolveValueTypeName(typeBinding)
    val interfaceId = referenceInterfaceIdCode(typeBinding, hoistMetadata) ?: return null
    return CodeBlock.of(
        "%T.fromAbi(%T.readPointer(%L), %L) as %T",
        projectionClass,
        PLATFORM_ABI_CLASS_NAME,
        resultOutName,
        interfaceId,
        projectedType,
    )
}

internal fun KotlinProjectionRenderer.abiTypeSignature(
    binding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    val expression = when (binding.kind) {
    KotlinProjectionAbiValueKind.MappedIterable ->
        binding.typeArguments.singleOrNull()?.let { abiTypeSignature(it) }
            ?.let { CodeBlock.of("%T.iterableSignature(%L)", WINRT_COLLECTION_INTERFACE_IDS_CLASS_NAME, it) }
    KotlinProjectionAbiValueKind.MappedVectorView ->
        binding.typeArguments.singleOrNull()?.let { abiTypeSignature(it) }
            ?.let { CodeBlock.of("%T.vectorViewSignature(%L)", WINRT_COLLECTION_INTERFACE_IDS_CLASS_NAME, it) }
    KotlinProjectionAbiValueKind.MappedVector ->
        binding.typeArguments.singleOrNull()?.let { abiTypeSignature(it) }
            ?.let { CodeBlock.of("%T.vectorSignature(%L)", WINRT_COLLECTION_INTERFACE_IDS_CLASS_NAME, it) }
    KotlinProjectionAbiValueKind.MappedMapView -> {
        val key = binding.typeArguments.getOrNull(0)?.let { abiTypeSignature(it) }
        val value = binding.typeArguments.getOrNull(1)?.let { abiTypeSignature(it) }
        if (key != null && value != null) CodeBlock.of("%T.mapViewSignature(%L, %L)", WINRT_COLLECTION_INTERFACE_IDS_CLASS_NAME, key, value) else null
    }
    KotlinProjectionAbiValueKind.MappedMap -> {
        val key = binding.typeArguments.getOrNull(0)?.let { abiTypeSignature(it) }
        val value = binding.typeArguments.getOrNull(1)?.let { abiTypeSignature(it) }
        if (key != null && value != null) CodeBlock.of("%T.mapSignature(%L, %L)", WINRT_COLLECTION_INTERFACE_IDS_CLASS_NAME, key, value) else null
    }
    KotlinProjectionAbiValueKind.MappedKeyValuePair -> {
        val key = binding.typeArguments.getOrNull(0)?.let { abiTypeSignature(it) }
        val value = binding.typeArguments.getOrNull(1)?.let { abiTypeSignature(it) }
        if (key != null && value != null) CodeBlock.of("%T.keyValuePairSignature(%L, %L)", WINRT_COLLECTION_INTERFACE_IDS_CLASS_NAME, key, value) else null
    }
    KotlinProjectionAbiValueKind.MappedAsyncAction ->
        CodeBlock.of("%T.guid(%T.IAsyncAction)", WINRT_TYPE_SIGNATURE_CLASS_NAME, WINRT_ASYNC_INTERFACE_IDS_CLASS_NAME)
    KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress -> {
        val progress = binding.typeArguments.getOrNull(0)?.let { abiTypeSignature(it) }
        if (progress != null) {
            CodeBlock.of(
                "%T.parameterizedInterface(%T.IAsyncActionWithProgressGeneric, %L)",
                WINRT_TYPE_SIGNATURE_CLASS_NAME,
                WINRT_ASYNC_INTERFACE_IDS_CLASS_NAME,
                progress,
            )
        } else {
            null
        }
    }
    KotlinProjectionAbiValueKind.MappedAsyncOperation -> {
        val result = binding.typeArguments.getOrNull(0)?.let { abiTypeSignature(it) }
        if (result != null) {
            CodeBlock.of(
                "%T.parameterizedInterface(%T.IAsyncOperationGeneric, %L)",
                WINRT_TYPE_SIGNATURE_CLASS_NAME,
                WINRT_ASYNC_INTERFACE_IDS_CLASS_NAME,
                result,
            )
        } else {
            null
        }
    }
    KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress -> {
        val result = binding.typeArguments.getOrNull(0)?.let { abiTypeSignature(it) }
        val progress = binding.typeArguments.getOrNull(1)?.let { abiTypeSignature(it) }
        if (result != null && progress != null) {
            CodeBlock.of(
                "%T.parameterizedInterface(%T.IAsyncOperationWithProgressGeneric, %L, %L)",
                WINRT_TYPE_SIGNATURE_CLASS_NAME,
                WINRT_ASYNC_INTERFACE_IDS_CLASS_NAME,
                result,
                progress,
            )
        } else {
            null
        }
    }
    KotlinProjectionAbiValueKind.GenericParameter -> CodeBlock.of("%T.object_()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Reference,
    KotlinProjectionAbiValueKind.ReferenceArray -> referenceTypeSignatureCode(binding)
    KotlinProjectionAbiValueKind.String -> CodeBlock.of("%T.string()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Boolean -> CodeBlock.of("%T.boolean()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int8 -> CodeBlock.of("%T.int8()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.UInt8 -> CodeBlock.of("%T.uint8()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int16 -> CodeBlock.of("%T.int16()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.UInt16 -> CodeBlock.of("%T.uint16()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int32 -> CodeBlock.of("%T.int32()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.UInt32 -> CodeBlock.of("%T.uint32()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int64 -> CodeBlock.of("%T.int64()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.UInt64 -> CodeBlock.of("%T.uint64()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Float -> CodeBlock.of("%T.float32()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Double -> CodeBlock.of("%T.float64()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Char16 -> CodeBlock.of("%T.char16()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.GuidValue -> CodeBlock.of("%T.guidValue()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Enum ->
        resolvedReturnClassName(binding)?.let {
            CodeBlock.of("%T.enum(%S, %L)", WINRT_TYPE_SIGNATURE_CLASS_NAME, binding.resolvedTypeName, binding.enumUnderlyingType?.let(::integralTypeSignatureCode) ?: CodeBlock.of("%T.int32()", WINRT_TYPE_SIGNATURE_CLASS_NAME))
        }
    KotlinProjectionAbiValueKind.Struct ->
        nativeStructClassName(binding)?.let {
            val fieldSignatures = binding.structFieldBindings.map { fieldBinding ->
                abiTypeSignature(fieldBinding) ?: return null
            }
            CodeBlock.builder()
                .add("%T.struct(%S", WINRT_TYPE_SIGNATURE_CLASS_NAME, binding.resolvedTypeName)
                .apply {
                    fieldSignatures.forEach { fieldSignature ->
                        add(", %L", fieldSignature)
                    }
                }
                .add(")")
                .build()
        }
    KotlinProjectionAbiValueKind.Object,
    KotlinProjectionAbiValueKind.InspectableReference -> CodeBlock.of("%T.object_()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.ProjectedInterface -> {
        val customAbi = customObjectAbi(binding)
        if (customAbi != null) {
            CodeBlock.of("%T.guid(%T(%S))", WINRT_TYPE_SIGNATURE_CLASS_NAME, GUID_CLASS_NAME, customAbi.interfaceId.toString())
        } else if (binding.typeArguments.isNotEmpty()) {
            val resultType = projectionClassName(binding.resolvedTypeName.trim().removeSuffix("?").substringBefore('<'))
            val arguments = binding.typeArguments.map { argument ->
                abiTypeSignature(argument) ?: return null
            }
            CodeBlock.builder()
                .add("%T.parameterizedInterface(%T.Metadata.IID", WINRT_TYPE_SIGNATURE_CLASS_NAME, resultType)
                .apply {
                    arguments.forEach { argument ->
                        add(", %L", argument)
                    }
                }
                .add(")")
                .build()
        } else {
            resolvedReturnClassName(binding)?.let { resultType ->
                CodeBlock.of("%T.guid(%T.Metadata.IID)", WINRT_TYPE_SIGNATURE_CLASS_NAME, resultType)
            }
        }
    }
    KotlinProjectionAbiValueKind.ProjectedRuntimeClass ->
        customObjectAbi(binding)?.let { customAbi ->
            CodeBlock.of(
                "%T.runtimeClass(%S, %T.guid(%T(%S)))",
                WINRT_TYPE_SIGNATURE_CLASS_NAME,
                binding.resolvedTypeName,
                WINRT_TYPE_SIGNATURE_CLASS_NAME,
                GUID_CLASS_NAME,
                customAbi.interfaceId.toString(),
            )
        } ?: binding.interfaceId?.let { defaultInterfaceId ->
            // A WinRT signature is fully determined by metadata. Referencing another
            // projection's Metadata companion here can re-enter that class initializer
            // while the module-wide projection registrar is initializing collection types.
            CodeBlock.of(
                "%T.runtimeClass(%S, %T.guid(%T(%S)))",
                WINRT_TYPE_SIGNATURE_CLASS_NAME,
                binding.resolvedTypeName,
                WINRT_TYPE_SIGNATURE_CLASS_NAME,
                GUID_CLASS_NAME,
                defaultInterfaceId.toString(),
            )
        }
    else -> null
    }
    if (!hoistMetadata || expression == null || binding.kind !in MODULE_COMPOSED_SIGNATURE_KINDS) {
        return expression
    }
    return hoistModuleMetadata(
        identity = binding.moduleMetadataIdentity("type-signature"),
        type = WINRT_TYPE_SIGNATURE_CLASS_NAME,
        initializer = expression,
    )
}

internal fun KotlinProjectionRenderer.collectionInterfaceIdCode(
    binding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    if (binding.kind !in setOf(
            KotlinProjectionAbiValueKind.MappedIterable,
            KotlinProjectionAbiValueKind.MappedVectorView,
            KotlinProjectionAbiValueKind.MappedVector,
            KotlinProjectionAbiValueKind.MappedMapView,
            KotlinProjectionAbiValueKind.MappedMap,
            KotlinProjectionAbiValueKind.MappedKeyValuePair,
        )
    ) {
        return null
    }
    val typeSignature = abiTypeSignature(binding, hoistMetadata) ?: return null
    val expression = CodeBlock.of(
        "%T.createFromSignature(%L)",
        PARAMETERIZED_INTERFACE_ID_CLASS_NAME,
        typeSignature,
    )
    if (!hoistMetadata) return expression
    return hoistModuleMetadata(
        identity = binding.moduleMetadataIdentity("collection-interface-id"),
        type = GUID_CLASS_NAME,
        initializer = expression,
    )
}

private val MODULE_COMPOSED_SIGNATURE_KINDS = setOf(
    KotlinProjectionAbiValueKind.MappedIterable,
    KotlinProjectionAbiValueKind.MappedVectorView,
    KotlinProjectionAbiValueKind.MappedVector,
    KotlinProjectionAbiValueKind.MappedMapView,
    KotlinProjectionAbiValueKind.MappedMap,
    KotlinProjectionAbiValueKind.MappedKeyValuePair,
    KotlinProjectionAbiValueKind.MappedAsyncAction,
    KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress,
    KotlinProjectionAbiValueKind.MappedAsyncOperation,
    KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress,
    KotlinProjectionAbiValueKind.Reference,
    KotlinProjectionAbiValueKind.ReferenceArray,
    KotlinProjectionAbiValueKind.Enum,
    KotlinProjectionAbiValueKind.Struct,
    KotlinProjectionAbiValueKind.ProjectedInterface,
    KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
)

internal fun KotlinProjectionRenderer.referenceTypeSignatureCode(
    binding: KotlinProjectionAbiTypeBinding,
): CodeBlock? {
    val genericInterfaceId = binding.interfaceId ?: return null
    val elementSignature = binding.typeArguments.singleOrNull()?.let { abiTypeSignature(it) } ?: return null
    return CodeBlock.of(
        "%T.parameterizedInterface(%T(%S), %L)",
        WINRT_TYPE_SIGNATURE_CLASS_NAME,
        GUID_CLASS_NAME,
        genericInterfaceId.toString(),
        elementSignature,
    )
}

internal fun KotlinProjectionRenderer.referenceInterfaceIdCode(
    binding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    val genericInterfaceId = binding.interfaceId ?: return null
    val elementSignature = binding.typeArguments.singleOrNull()?.let { abiTypeSignature(it) } ?: return null
    val expression = CodeBlock.of(
        "%T.createFromParameterizedInterface(%T(%S), %L)",
        PARAMETERIZED_INTERFACE_ID_CLASS_NAME,
        GUID_CLASS_NAME,
        genericInterfaceId.toString(),
        elementSignature,
    )
    if (!hoistMetadata) return expression
    return hoistModuleMetadata(
        identity = binding.moduleMetadataIdentity("parameterized-interface-id"),
        type = GUID_CLASS_NAME,
        initializer = expression,
    )
}

internal fun KotlinProjectionRenderer.collectionReferenceAdapterCode(
    typeBinding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    fun hoistAdapter(
        projectedType: TypeName,
        expression: CodeBlock,
    ): CodeBlock {
        val nullable = typeBinding.isNullableAbiTypeName && !projectedType.isNullable
        val adapterExpression = if (nullable) {
            CodeBlock.of("%T.nullableReference(%L)", WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME, expression)
        } else expression
        if (!hoistMetadata) return adapterExpression
        return hoistModuleMetadata(
            identity = typeBinding.moduleMetadataIdentity("reference-adapter"),
            type = WINRT_REFERENCE_VALUE_ADAPTER_CLASS_NAME.parameterizedBy(projectedType.copy(nullable = nullable || projectedType.isNullable)),
            initializer = adapterExpression,
        )
    }

    if (typeBinding.kind == KotlinProjectionAbiValueKind.String) {
        return CodeBlock.of("%T.string", WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME)
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.Object) {
        return CodeBlock.of("%T.object_", WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME)
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.InspectableReference) {
        return CodeBlock.of("%T.inspectable", WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME)
    }
    val mapped = mappedTypeByAbiKind(typeBinding.kind)?.callSiteAdapter
    if (mapped?.collectionReferenceAdapterFunction != null) {
        if (typeBinding.typeArguments.size != mapped.inputTypeArgumentAdapterCount) return null
        val factory = CodeBlock.builder()
            .add("%T.%N(%S", requireNotNull(mapped.runtimeProjectionClassName),
                mapped.collectionReferenceAdapterFunction, typeBinding.typeName.trim().removeSuffix("?"))
        for (argument in typeBinding.typeArguments) {
            factory.add(", %L", collectionReferenceAdapterCode(argument, hoistMetadata) ?: return null)
        }
        return hoistAdapter(mappedCollectionProjectedType(typeBinding), factory.add(")").build())
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.MappedKeyValuePair && typeBinding.typeArguments.size == 2) {
        val keyAdapter = collectionReferenceAdapterCode(typeBinding.typeArguments[0], hoistMetadata = false) ?: return null
        val valueAdapter = collectionReferenceAdapterCode(typeBinding.typeArguments[1], hoistMetadata = false) ?: return null
        val projectedType = mappedCollectionProjectedType(typeBinding)
        return hoistAdapter(
            projectedType,
            CodeBlock.of("%M(%L, %L)", WINRT_KEY_VALUE_PAIR_ADAPTER_FUNCTION_NAME, keyAdapter, valueAdapter),
        )
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.GuidValue ||
        winRTFundamentalTypeForName(typeBinding.typeName)?.isWinRTValueType == true
    ) {
        val projectedType = resolveValueTypeName(typeBinding).copy(nullable = false)
        val typeSignature = abiTypeSignature(typeBinding, hoistMetadata) ?: return null
        return hoistAdapter(projectedType, CodeBlock.of(
            "%T.valueType(%T::class, %S, %L)",
            WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME,
            projectedType,
            typeBinding.typeName.trim().removeSuffix("?"),
            typeSignature,
        ))
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.Enum) {
        val projectedType = resolveValueTypeName(typeBinding).copy(nullable = false)
        val typeSignature = abiTypeSignature(typeBinding, hoistMetadata) ?: return null
        return hoistAdapter(projectedType, CodeBlock.of(
            "%T.valueType(%T::class, %S, %L)",
            WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME,
            projectedType,
            typeBinding.resolvedTypeName,
            typeSignature,
        ))
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.Struct) {
        val projectedType = nativeStructClassName(typeBinding) ?: return null
        val typeSignature = abiTypeSignature(typeBinding, hoistMetadata) ?: return null
        return hoistAdapter(projectedType, CodeBlock.of(
            "%T.valueType(%T::class, %S, %L)",
            WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME,
            projectedType,
            typeBinding.resolvedTypeName,
            typeSignature,
        ))
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.GenericParameter) {
        val projectedType = resolveValueTypeName(typeBinding)
        return CodeBlock.of(
            "%T.genericParameter<%T>(%S)",
            WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME,
            projectedType,
            typeBinding.typeName,
        )
    }
    typeBinding.closedGenericProjectionHelperClassName(supportOwnerIdentity)?.let { helperClass ->
        val adapter = CodeBlock.of("%T.referenceValueAdapter", helperClass)
        return if (typeBinding.isNullableAbiTypeName) {
            CodeBlock.of("%T.nullableReference(%L)", WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME, adapter)
        } else adapter
    }
    when (typeBinding.kind) {
        KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
        KotlinProjectionAbiValueKind.ProjectedInterface,
        KotlinProjectionAbiValueKind.UnknownReference,
        KotlinProjectionAbiValueKind.InspectableReference -> Unit
        else -> return null
    }
    val projectedType = resolveTypeName(typeBinding.resolvedTypeName)
    val projectedClassLiteralType = projectedType.copy(nullable = false)
    val projectedTypeName = typeBinding.resolvedTypeName
    if (typeBinding.kind == KotlinProjectionAbiValueKind.ProjectedRuntimeClass) {
        return hoistAdapter(projectedType, CodeBlock.of(
            "%T.generatedRuntimeClass(%T::class, %T.Metadata.TYPE_HANDLE) { %T.Metadata.wrap(it) }",
            WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME,
            projectedClassLiteralType,
            projectedClassLiteralType,
            projectedType,
        ))
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.ProjectedInterface && typeBinding.typeArguments.isEmpty()) {
        val signature = abiTypeSignature(typeBinding, hoistMetadata) ?: return null
        return hoistAdapter(projectedType, CodeBlock.of(
            "%T.generatedInterface(%T::class, %S, %L, %T.Metadata.TYPE_HANDLE) { %T.Metadata.wrap(it) }",
            WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME, projectedClassLiteralType, projectedTypeName, signature, projectedType, projectedType,
        ))
    }
    val projector = when (typeBinding.kind) {
        KotlinProjectionAbiValueKind.ProjectedInterface ->
            // The adapter lends its input reference only for the projection call.
            // Like CsWinRT MarshalInterface<T>.FromAbi, retain an independent owner
            // before the collection releases its ABI result.
            CodeBlock.of("%T.Metadata.wrap(%T(it!!.acquireOwnedPointer()))", projectedType, IUNKNOWN_REFERENCE_CLASS_NAME)
        KotlinProjectionAbiValueKind.UnknownReference ->
            CodeBlock.of("%T(it!!.acquireOwnedPointer())", IUNKNOWN_REFERENCE_CLASS_NAME)
        KotlinProjectionAbiValueKind.InspectableReference ->
            CodeBlock.of("it!!.asInspectable()")
    }
    val marshaller = when (typeBinding.kind) {
        KotlinProjectionAbiValueKind.ProjectedInterface ->
            CodeBlock.of("%T((it as %T).nativeObject.acquireOwnedPointer())", IUNKNOWN_REFERENCE_CLASS_NAME, IWINRT_OBJECT_CLASS_NAME)
        KotlinProjectionAbiValueKind.UnknownReference,
        KotlinProjectionAbiValueKind.InspectableReference ->
            CodeBlock.of("%T(it.acquireOwnedPointer())", IUNKNOWN_REFERENCE_CLASS_NAME)
    }
    // CsWinRT GuidGenerator.GetSignature preserves interface GUIDs inside nested
    // collection signatures; substituting IInspectable changes their closed IIDs.
    val typeSignature = abiTypeSignature(typeBinding, hoistMetadata) ?: return null
    return hoistAdapter(projectedType, CodeBlock.of(
        "%T<%T>(projectedTypeName = %S, typeSignature = %L, projector = { %L }, marshaller = { %L })",
        WINRT_REFERENCE_VALUE_ADAPTER_CLASS_NAME,
        projectedType,
        projectedTypeName,
        typeSignature,
        projector,
        marshaller,
    ))
}

internal fun KotlinProjectionRenderer.mutableListProjectionDescriptorCode(
    typeBinding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    if (typeBinding.kind != KotlinProjectionAbiValueKind.MappedVector || typeBinding.typeArguments.size != 1) {
        return null
    }
    val elementBinding = typeBinding.typeArguments.single()
    val elementAdapter = collectionReferenceAdapterCode(elementBinding, hoistMetadata) ?: return null
    val expression = CodeBlock.of("%T.descriptor(%L)", WINRT_LIST_PROJECTION_CLASS_NAME, elementAdapter)
    if (!hoistMetadata) return expression
    return hoistModuleMetadata(
        identity = typeBinding.moduleMetadataIdentity("mutable-list-projection-descriptor"),
        type = WINRT_LIST_PROJECTION_DESCRIPTOR_CLASS_NAME.parameterizedBy(
            mappedCollectionArgumentProjectedType(elementBinding),
        ),
        initializer = expression,
        deferredInitialization = true,
    )
}

internal fun KotlinProjectionRenderer.hoistedVectorViewReader(binding: KotlinProjectionAbiTypeBinding): CodeBlock? {
    val element = binding.typeArguments.singleOrNull() ?: return null
    val adapter = collectionReferenceAdapterCode(element, hoistMetadata = true) ?: return null
    val iid = closedVectorViewInterfaceId(element) ?: collectionInterfaceIdCode(binding, hoistMetadata = true) ?: return null
    return hoistModuleMetadata(
        identity = binding.moduleMetadataIdentity("owned-vector-view-result-reader"),
        type = WINRT_CLOSED_COLLECTION_READER_CLASS_NAME.parameterizedBy(mappedCollectionProjectedType(binding)),
        initializer = CodeBlock.of("%T.ownedReader(%L, %L)", WINRT_READ_ONLY_LIST_PROJECTION_CLASS_NAME, adapter, iid),
        deferredInitialization = true,
    )
}

internal fun KotlinProjectionRenderer.vectorSizeReaderProvider(binding: KotlinProjectionAbiTypeBinding): String? {
    val module = modulePlatformAbiCalls?.takeIf { it.sharesTypedInputs } ?: return null
    val genericId = when (binding.kind) {
        KotlinProjectionAbiValueKind.MappedVector -> WinRTCollectionInterfaceIds.iVector
        KotlinProjectionAbiValueKind.MappedVectorView -> WinRTCollectionInterfaceIds.iVectorView
        else -> return null
    }
    val element = binding.typeArguments.singleOrNull() ?: return null
    if (closedVectorSignature(genericId, element) == null) return null
    val (reader, type) = if (binding.kind == KotlinProjectionAbiValueKind.MappedVector) {
        val descriptor = mutableListProjectionDescriptorCode(binding, hoistMetadata = true) ?: return null
        descriptor to WINRT_LIST_PROJECTION_DESCRIPTOR_CLASS_NAME.parameterizedBy(mappedCollectionArgumentProjectedType(element))
    } else {
        val descriptor = hoistedVectorViewReader(binding) ?: return null
        descriptor to WINRT_CLOSED_COLLECTION_READER_CLASS_NAME.parameterizedBy(mappedCollectionProjectedType(binding))
    }
    val identity = binding.moduleMetadataIdentity("temporary-vector-size-reader")
    return module.registerVectorSizeReaderProvider(
        identity = identity,
        type = com.squareup.kotlinpoet.LambdaTypeName.get(returnType = type),
        initializer = CodeBlock.of("{ %L }", reader),
    )
}

private fun KotlinProjectionRenderer.mappedCollectionProjectedType(
    typeBinding: KotlinProjectionAbiTypeBinding,
): TypeName {
    val rawTypeName = typeBinding.resolvedTypeName.substringBefore('<').removeSuffix("?")
    val mappedType = mappedTypeByAbiName(rawTypeName)
        ?: return resolveValueTypeName(typeBinding).copy(nullable = false)
    val arguments = typeBinding.typeArguments.map { argument -> mappedCollectionArgumentProjectedType(argument) }
    return mappedType.projectedTypeResolver(arguments).copy(nullable = false)
}

private fun KotlinProjectionRenderer.mappedCollectionArgumentProjectedType(
    typeBinding: KotlinProjectionAbiTypeBinding,
): TypeName =
    when (typeBinding.kind) {
        KotlinProjectionAbiValueKind.MappedIterable,
        KotlinProjectionAbiValueKind.MappedVector,
        KotlinProjectionAbiValueKind.MappedVectorView,
        KotlinProjectionAbiValueKind.MappedMap,
        KotlinProjectionAbiValueKind.MappedMapView,
        KotlinProjectionAbiValueKind.MappedKeyValuePair -> mappedCollectionProjectedType(typeBinding)
            .copy(nullable = typeBinding.isNullableAbiTypeName)
        else -> resolveValueTypeName(typeBinding)
    }
