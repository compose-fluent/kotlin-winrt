package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.MemberName

internal fun KotlinProjectionSupportRenderer.authoringCcwDecodeArgumentCode(
    parameter: KotlinProjectionAbiParameterBinding,
    rawIndex: Int,
): CodeBlock =
    when {
        parameter.typeBinding.kind == KotlinProjectionAbiValueKind.Array ->
            authoringCcwDecodeArrayArgumentCode(parameter, rawIndex)
        parameter.category == WinRTMetadataParameterCategory.Ref -> {
            val binding = parameter.typeBinding
            val address = CodeBlock.of("rawArgs[%L] as %T", rawIndex, RAW_ADDRESS_CLASS_NAME)
            val pointer = CodeBlock.of("%T.readPointer(%L)", PLATFORM_ABI_CLASS_NAME, address)
            val initial = when (binding.kind) {
                KotlinProjectionAbiValueKind.String -> CodeBlock.of("%T.fromAbi(%L)", NATIVE_STRING_MARSHALER_CLASS_NAME, pointer)
                KotlinProjectionAbiValueKind.Object -> CodeBlock.of("%T.fromAbi(%L)", WINRT_OBJECT_MARSHALLER_CLASS_NAME, pointer)
                KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
                KotlinProjectionAbiValueKind.ProjectedInterface -> authoringCcwDecodeProjectedObject(binding, pointer)
                KotlinProjectionAbiValueKind.Reference, KotlinProjectionAbiValueKind.ReferenceArray ->
                    authoringCcwDecodeReferenceArgumentCode(binding, pointer, if (binding.kind == KotlinProjectionAbiValueKind.Reference)
                        WINRT_REFERENCE_PROJECTION_CLASS_NAME else WINRT_REFERENCE_ARRAY_PROJECTION_CLASS_NAME)
                else -> requireNotNull(typeRenderer.nativeValueReadCode(binding, address)) {
                    "Unsupported authored ref storage: ${binding.describeAbiKind()}"
                }
            }
            CodeBlock.of("%T<%T>(%L)", WINRT_REF_CLASS_NAME, typeRenderer.resolveValueTypeName(binding), initial)
        }
        parameter.category == WinRTMetadataParameterCategory.Out ->
            CodeBlock.of(
                "%T<%T>()",
                WINRT_OUT_CLASS_NAME,
                typeRenderer.resolveValueTypeName(parameter.typeBinding),
            )
        else -> authoringCcwDecodeArgumentCode(parameter.typeBinding, rawIndex)
    }

internal fun KotlinProjectionSupportRenderer.authoringCcwDecodeArgumentCode(
    binding: KotlinProjectionAbiTypeBinding,
    index: Int,
): CodeBlock = when (binding.kind) {
    KotlinProjectionAbiValueKind.String -> CodeBlock.of("%T.fromAbi(rawArgs[%L] as %T)", NATIVE_STRING_MARSHALER_CLASS_NAME, index, RAW_ADDRESS_CLASS_NAME)
    KotlinProjectionAbiValueKind.Boolean -> CodeBlock.of("(rawArgs[%L] as Byte).toInt() != 0", index)
    KotlinProjectionAbiValueKind.Int8 -> CodeBlock.of("rawArgs[%L] as Byte", index)
    KotlinProjectionAbiValueKind.UInt8 -> CodeBlock.of("(rawArgs[%L] as Byte).toUByte()", index)
    KotlinProjectionAbiValueKind.Int16 -> CodeBlock.of("rawArgs[%L] as Short", index)
    KotlinProjectionAbiValueKind.UInt16 -> CodeBlock.of("(rawArgs[%L] as Short).toUShort()", index)
    KotlinProjectionAbiValueKind.Int32 -> CodeBlock.of("rawArgs[%L] as Int", index)
    KotlinProjectionAbiValueKind.UInt32 -> CodeBlock.of("(rawArgs[%L] as Int).toUInt()", index)
    KotlinProjectionAbiValueKind.Int64 -> CodeBlock.of("rawArgs[%L] as Long", index)
    KotlinProjectionAbiValueKind.UInt64 -> CodeBlock.of("(rawArgs[%L] as Long).toULong()", index)
    KotlinProjectionAbiValueKind.Float -> CodeBlock.of("rawArgs[%L] as Float", index)
    KotlinProjectionAbiValueKind.Double -> CodeBlock.of("rawArgs[%L] as Double", index)
    KotlinProjectionAbiValueKind.Char16 -> CodeBlock.of("(rawArgs[%L] as Short).toInt().toChar()", index)
    KotlinProjectionAbiValueKind.GuidValue -> CodeBlock.of("%T.readGuid(rawArgs[%L] as %T)", PLATFORM_ABI_CLASS_NAME, index, RAW_ADDRESS_CLASS_NAME)
    KotlinProjectionAbiValueKind.Enum -> CodeBlock.of(
        "%T.Metadata.fromAbi(%L)",
        typeRenderer.resolveTypeName(binding.resolvedTypeName),
        authoringCcwDecodeEnumRawCode(binding, index),
    )
    KotlinProjectionAbiValueKind.Struct ->
        customStructAbi(binding)?.let { customAbi ->
            authoringCcwDecodeCustomStructArgumentCode(binding, customAbi, index)
        } ?: if (binding.resolvedTypeName == "Windows.Foundation.EventRegistrationToken") {
            CodeBlock.of("%T(rawArgs[%L] as Long)", EVENT_REGISTRATION_TOKEN_CLASS_NAME, index)
        } else {
            val structType = typeRenderer.nativeStructClassName(binding)
            if (structType == null) {
                CodeBlock.of("error(%S)", "Unsupported authored ABI struct argument ${binding.describeAbiKind()}")
            } else {
                CodeBlock.of("%T.Metadata.fromAbi(rawArgs[%L] as %T)", structType, index, RAW_ADDRESS_CLASS_NAME)
            }
        }
    KotlinProjectionAbiValueKind.Object -> CodeBlock.of("%T.fromAbi(rawArgs[%L] as %T)", WINRT_OBJECT_MARSHALLER_CLASS_NAME, index, RAW_ADDRESS_CLASS_NAME)
    KotlinProjectionAbiValueKind.PropertyValue -> CodeBlock.of("%T.tryFromBorrowedAbi(rawArgs[%L] as %T)", WINRT_PROPERTY_VALUE_PROJECTION_CLASS_NAME, index, RAW_ADDRESS_CLASS_NAME)
    KotlinProjectionAbiValueKind.ProjectedInterface, KotlinProjectionAbiValueKind.ProjectedRuntimeClass ->
        authoringCcwDecodeProjectedObject(binding, CodeBlock.of("rawArgs[%L] as %T", index, RAW_ADDRESS_CLASS_NAME))
    KotlinProjectionAbiValueKind.Delegate -> authoringCcwDecodeDelegateArgumentCode(binding, index)
    KotlinProjectionAbiValueKind.GenericParameter -> CodeBlock.of(
        "%T.fromAbi<%T>(rawArgs[%L] as %T)",
        WINRT_GENERIC_PARAMETER_PROJECTION_CLASS_NAME,
        typeRenderer.resolveValueTypeName(binding),
        index,
        RAW_ADDRESS_CLASS_NAME,
    )
    KotlinProjectionAbiValueKind.Reference -> authoringCcwDecodeReferenceArgumentCode(
        binding = binding,
        pointer = CodeBlock.of("rawArgs[%L] as %T", index, RAW_ADDRESS_CLASS_NAME),
        projectionClass = WINRT_REFERENCE_PROJECTION_CLASS_NAME,
    )
    KotlinProjectionAbiValueKind.ReferenceArray -> authoringCcwDecodeReferenceArgumentCode(
        binding = binding,
        pointer = CodeBlock.of("rawArgs[%L] as %T", index, RAW_ADDRESS_CLASS_NAME),
        projectionClass = WINRT_REFERENCE_ARRAY_PROJECTION_CLASS_NAME,
    )
    KotlinProjectionAbiValueKind.MappedIterable,
    KotlinProjectionAbiValueKind.MappedVector,
    KotlinProjectionAbiValueKind.MappedVectorView,
    KotlinProjectionAbiValueKind.MappedMap,
    KotlinProjectionAbiValueKind.MappedMapView,
    KotlinProjectionAbiValueKind.MappedBindableIterable,
    KotlinProjectionAbiValueKind.MappedBindableVector,
    KotlinProjectionAbiValueKind.MappedBindableVectorView -> authoringCcwDecodeMappedCollectionArgumentCode(binding, index)
    KotlinProjectionAbiValueKind.MappedKeyValuePair -> authoringCcwDecodeMappedKeyValuePairArgumentCode(binding, index)
    KotlinProjectionAbiValueKind.MappedAsyncAction,
    KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress,
    KotlinProjectionAbiValueKind.MappedAsyncOperation,
    KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress,
    KotlinProjectionAbiValueKind.UnknownReference,
    KotlinProjectionAbiValueKind.InspectableReference -> {
        val pointer = CodeBlock.of("rawArgs[%L] as %T", index, RAW_ADDRESS_CLASS_NAME)
        val reference = typeRenderer.borrowedReferenceExpression(binding, pointer)
            ?: error("Unsupported authored ABI argument ${binding.describeAbiKind()}")
        if (binding.isNullableAbiTypeName) reference
        else CodeBlock.of("%L ?: error(%S)", reference, "WINRT_E_NULL_AUTHORED_ABI_ARGUMENT")
    }
    else -> CodeBlock.of("error(%S)", "Unsupported authored ABI argument ${binding.describeAbiKind()}")
}

private fun KotlinProjectionSupportRenderer.authoringCcwDecodeProjectedObject(
    binding: KotlinProjectionAbiTypeBinding,
    pointer: CodeBlock,
): CodeBlock {
    customObjectAbi(binding)?.let { return authoringCcwDecodeCustomObjectArgumentCode(binding, it, pointer) }
    if (binding.kind == KotlinProjectionAbiValueKind.ProjectedInterface) {
        return typeRenderer.borrowedProjectedInterfaceExpression(binding, pointer)
    }
    val projectedType = typeRenderer.resolveTypeName(binding.resolvedTypeName).copy(nullable = false)
    val acquiredReference = CodeBlock.of("%M(%L)", ACQUIRE_BORROWED_INSPECTABLE_REFERENCE_FUNCTION_NAME, pointer)
    return CodeBlock.of(
        "run {\n·val __reference = %L\n·%L\n}",
        acquiredReference,
        if (binding.isNullableAbiTypeName) {
            CodeBlock.of("if (__reference == null) null else %T.Metadata.wrap(__reference)", projectedType)
        } else {
            CodeBlock.of("%T.Metadata.wrap(requireNotNull(__reference))", projectedType)
        },
    )
}

internal fun KotlinProjectionSupportRenderer.authoringCcwDecodeDelegateArgumentCode(
    binding: KotlinProjectionAbiTypeBinding,
    index: Int,
): CodeBlock = authoringCcwDecodeDelegateArgumentCode(
    binding, CodeBlock.of("rawArgs[%L] as %T", index, RAW_ADDRESS_CLASS_NAME),
)

internal fun KotlinProjectionSupportRenderer.authoringCcwDecodeDelegateArgumentCode(
    binding: KotlinProjectionAbiTypeBinding,
    pointerExpression: CodeBlock,
    event: WinRTEventDefinition? = null,
): CodeBlock {
    val handler = event?.let { typeRenderer.eventType(it.delegateTypeName) }
    val decoded = typeRenderer.delegateFromBorrowedAbiCode(binding, pointerExpression, handler)
    return if (binding.isNullableAbiTypeName) {
        decoded
    } else {
        CodeBlock.of("%L ?: error(%S)", decoded, "Authored delegate argument ${binding.resolvedTypeName} was null.")
    }
}

internal fun KotlinProjectionSupportRenderer.authoringCcwEventForBinding(
    interfaceType: WinRTTypeDefinition,
    binding: KotlinProjectionInstanceMemberBinding,
): WinRTEventDefinition? = interfaceType.events.firstOrNull { event ->
    binding.bindingName == "${event.name.uppercase()}_ADD_SLOT" ||
        binding.bindingName == "${event.name.uppercase()}_REMOVE_SLOT"
}

private fun KotlinProjectionSupportRenderer.authoringCcwDecodeReferenceArgumentCode(
    binding: KotlinProjectionAbiTypeBinding,
    pointer: CodeBlock,
    projectionClass: ClassName,
): CodeBlock {
    val interfaceId = typeRenderer.referenceInterfaceIdCode(binding)
        ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI reference argument ${binding.describeAbiKind()}")
    return CodeBlock.of(
        "%T.fromAbi(%L, %L) as %T",
        projectionClass,
        pointer,
        interfaceId,
        typeRenderer.resolveValueTypeName(binding),
    )
}

private fun KotlinProjectionSupportRenderer.authoringCcwDecodeMappedCollectionArgumentCode(
    binding: KotlinProjectionAbiTypeBinding,
    index: Int,
): CodeBlock {
    val pointer = CodeBlock.of("rawArgs[%L] as %T", index, RAW_ADDRESS_CLASS_NAME)
    val projected = typeRenderer.collectionProjectionCall(binding, "fromBorrowedAbi", pointer)
        ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI collection argument ${binding.describeAbiKind()}")
    return CodeBlock.of("%L as %T", projected, typeRenderer.resolveValueTypeName(binding))
}

private fun KotlinProjectionSupportRenderer.authoringCcwDecodeMappedKeyValuePairArgumentCode(
    binding: KotlinProjectionAbiTypeBinding,
    index: Int,
): CodeBlock {
    val keyAdapter = typeRenderer.collectionReferenceAdapterCode(binding.typeArguments.getOrNull(0) ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair argument ${binding.describeAbiKind()}"))
        ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair argument ${binding.describeAbiKind()}")
    val valueAdapter = typeRenderer.collectionReferenceAdapterCode(binding.typeArguments.getOrNull(1) ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair argument ${binding.describeAbiKind()}"))
        ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair argument ${binding.describeAbiKind()}")
    return CodeBlock.of(
        "%M(%L, %L).projectAbi(rawArgs[%L] as %T) as %T",
        WINRT_KEY_VALUE_PAIR_ADAPTER_FUNCTION_NAME,
        keyAdapter,
        valueAdapter,
        index,
        RAW_ADDRESS_CLASS_NAME,
        typeRenderer.resolveValueTypeName(binding),
    )
}

private fun KotlinProjectionSupportRenderer.authoringCcwDecodeCustomObjectArgumentCode(
    binding: KotlinProjectionAbiTypeBinding,
    customAbi: KotlinProjectionCustomObjectAbi,
    pointerExpression: CodeBlock,
): CodeBlock {
    val type = typeRenderer.resolveTypeName(binding.resolvedTypeName)
    val expression = typeRenderer.retainProjectionMetadata(
        typeRenderer.customObjectRead(customAbi, pointerExpression, type, owned = false),
    )
    return if (binding.isNullableAbiTypeName) {
        expression
    } else {
        CodeBlock.of("%L ?: error(%S)", expression, "WINRT_E_NULL_AUTHORED_ABI_ARGUMENT")
    }
}

private fun KotlinProjectionSupportRenderer.authoringCcwDecodeCustomStructArgumentCode(
    binding: KotlinProjectionAbiTypeBinding,
    customAbi: KotlinProjectionCustomStructAbi,
    index: Int,
): CodeBlock {
    val carrierFunctionName = customAbi.fromAbiCarrierFunctionName
    val carrierKind = customAbi.abiArgumentKind
    if (carrierFunctionName != null && carrierKind != null) {
        return CodeBlock.of(
            "%T.%L(%L)",
            customAbi.helperTypeName,
            carrierFunctionName,
            authoringCcwDecodeComArgumentCarrierCode(carrierKind, index),
        )
    }
    if (customAbi.abiLayoutExpression != null) {
        return CodeBlock.of(
            "%T.%L(rawArgs[%L] as %T)",
            customAbi.helperTypeName,
            customAbi.fromAbiFunctionName,
            index,
            RAW_ADDRESS_CLASS_NAME,
        )
    }
    return CodeBlock.of("error(%S)", "Unsupported authored ABI custom struct argument ${binding.describeAbiKind()}")
}

private fun KotlinProjectionSupportRenderer.authoringCcwDecodeComArgumentCarrierCode(
    kind: KotlinProjectionComArgumentKind,
    index: Int,
): CodeBlock =
    when (kind) {
        KotlinProjectionComArgumentKind.Pointer -> CodeBlock.of("rawArgs[%L] as %T", index, RAW_ADDRESS_CLASS_NAME)
        KotlinProjectionComArgumentKind.Int8 -> CodeBlock.of("rawArgs[%L] as Byte", index)
        KotlinProjectionComArgumentKind.Int16 -> CodeBlock.of("rawArgs[%L] as Short", index)
        KotlinProjectionComArgumentKind.Int32 -> CodeBlock.of("rawArgs[%L] as Int", index)
        KotlinProjectionComArgumentKind.Int64 -> CodeBlock.of("rawArgs[%L] as Long", index)
        KotlinProjectionComArgumentKind.Float -> CodeBlock.of("rawArgs[%L] as Float", index)
        KotlinProjectionComArgumentKind.Double -> CodeBlock.of("rawArgs[%L] as Double", index)
    }

private fun KotlinProjectionSupportRenderer.authoringCcwDecodeArrayArgumentCode(
    parameter: KotlinProjectionAbiParameterBinding,
    rawIndex: Int,
): CodeBlock {
    if (parameter.category == WinRTMetadataParameterCategory.ReceiveArray) {
        return CodeBlock.of("error(%S)", "Authored ReceiveArray parameter ${parameter.name} is not supported yet.")
    }
    val binding = parameter.typeBinding
    val elementBinding = binding.typeArguments.singleOrNull()
        ?: return CodeBlock.of("error(%S)", "Authored array parameter ${parameter.name} is missing an element binding.")
    val fill = parameter.category == WinRTMetadataParameterCategory.FillArray
    val marshaler = typeRenderer.nonBlittableArrayElementMarshalerExpression(elementBinding)
    val arrayType = typeRenderer.resolveValueTypeName(binding)
    val code = CodeBlock.builder().beginControlFlow("run")
        .add("val __arrayLength = rawArgs[%L] as Int\n", rawIndex)
        .add("val __arrayData = rawArgs[%L] as %T\n", rawIndex + 1, RAW_ADDRESS_CLASS_NAME)
    if (fill) {
        // A WinMD FillArray is write-only. Neither decode nor release the caller's old slots.
        val width = if (marshaler != null) CodeBlock.of("%T.ADDRESS.byteSize", NATIVE_ABI_LAYOUT_CLASS_NAME)
            else typeRenderer.nativeValueSizeExpression(elementBinding)
                ?: return CodeBlock.of("error(%S)", "Unsupported authored fill array ${binding.describeAbiKind()}")
        code.add("require(__arrayLength >= 0)\n")
            .beginControlFlow("if (__arrayLength > 0)")
            .add("require(!%T.isNull(__arrayData))\n", PLATFORM_ABI_CLASS_NAME)
            .add("%T.zeroBytes(__arrayData, __arrayLength.toLong() * %L)\n", PLATFORM_ABI_CLASS_NAME, width)
            .endControlFlow()
    }
    when {
        fill && elementBinding.kind == KotlinProjectionAbiValueKind.String ->
            code.add("Array(__arrayLength) { %S }\n", "")
        fill && marshaler != null ->
            code.add("arrayOfNulls<%T>(__arrayLength) as %T\n", typeRenderer.resolveValueTypeName(elementBinding), arrayType)
        elementBinding.kind == KotlinProjectionAbiValueKind.UInt8 ->
            code.add("%T.readUInt8Array(__arrayLength, __arrayData)\n", WINRT_ABI_ARRAY_CLASS_NAME)
        marshaler != null -> code.add("val __arrayMarshaler = %L\n", marshaler)
            .add("(__arrayMarshaler.fromAbiArray(__arrayLength, __arrayData)?.toTypedArray() ?: emptyArray()) as %T\n", arrayType)
        else -> {
            val read = typeRenderer.nativeArrayElementReadCode(
                elementBinding, CodeBlock.of("__arrayData"), CodeBlock.of("__index"),
            ) ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI array argument ${binding.describeAbiKind()}")
            code.add("Array(__arrayLength) { __index -> %L } as %T\n", read, arrayType)
        }
    }
    return code.endControlFlow().build()
}

internal fun KotlinProjectionSupportRenderer.authoringCcwPostInvocationParameterCode(
    parameter: KotlinProjectionAbiParameterBinding,
    rawIndex: Int,
    valueExpression: String,
): CodeBlock? {
    if (parameter.category == WinRTMetadataParameterCategory.Ref) {
        val binding = parameter.typeBinding
        val address = CodeBlock.of("rawArgs[%L] as %T", rawIndex, RAW_ADDRESS_CLASS_NAME)
        val write = if (binding.kind == KotlinProjectionAbiValueKind.Object) {
            CodeBlock.of("%T.writePointer(%L, %T.fromManaged(%L.value))", PLATFORM_ABI_CLASS_NAME, address,
                WINRT_OBJECT_MARSHALLER_CLASS_NAME, valueExpression)
        } else authoringCcwWriteReturnCode(binding, "rawArgs[$rawIndex] as RawAddress", "$valueExpression.value")
        val release = when (binding.kind) {
            KotlinProjectionAbiValueKind.String -> CodeBlock.of("%T.disposeAbi(previous)", NATIVE_STRING_MARSHALER_CLASS_NAME)
            KotlinProjectionAbiValueKind.ProjectedInterface, KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
            KotlinProjectionAbiValueKind.Reference, KotlinProjectionAbiValueKind.ReferenceArray, KotlinProjectionAbiValueKind.Object ->
                CodeBlock.of("%M(previous)", MemberName(PLATFORM_ABI_CLASS_NAME.packageName, "disposeComAbi"))
            else -> null
        }
        if (release != null) {
            return CodeBlock.of("run {\nval previous = %T.readPointer(%L)\n%L\n%L\n}",
                PLATFORM_ABI_CLASS_NAME, address, write, release)
        }
        if (binding.kind == KotlinProjectionAbiValueKind.Struct && customStructAbi(binding) == null) {
            typeRenderer.nativeStructClassName(binding)?.let { type ->
                return CodeBlock.of("%T.Metadata.disposeAbi(%L)\n%L", type, address, write)
            }
        }
        return write
    }
    if (parameter.category == WinRTMetadataParameterCategory.Out) {
        return authoringCcwWriteReturnCode(
            parameter.typeBinding,
            "rawArgs[$rawIndex] as RawAddress",
            "$valueExpression.value",
        )
    }
    if (parameter.typeBinding.kind != KotlinProjectionAbiValueKind.Array ||
        parameter.category != WinRTMetadataParameterCategory.FillArray
    ) {
        return null
    }
    val elementBinding = parameter.typeBinding.typeArguments.singleOrNull() ?: return null
    typeRenderer.nonBlittableArrayElementMarshalerExpression(elementBinding)?.let { elementMarshaler ->
        return CodeBlock.of(
            "run {\n·val __arrayMarshaler = %L\n·__arrayMarshaler.copyManagedArray(%L, rawArgs[%L] as %T)\n}",
            elementMarshaler,
            valueExpression,
            rawIndex + 1,
            RAW_ADDRESS_CLASS_NAME,
        )
    }
    val elementWrite = typeRenderer.nativeArrayElementWriteCode(
        elementBinding = elementBinding,
        dataExpression = CodeBlock.of("rawArgs[%L] as %T", rawIndex + 1, RAW_ADDRESS_CLASS_NAME),
        indexExpression = CodeBlock.of("__index"),
        valueExpression = CodeBlock.of("__element"),
    ) ?: return null
    return CodeBlock.of(
        "%L.forEachIndexed { __index, __element -> %L }",
        valueExpression,
        elementWrite,
    )
}

private fun KotlinProjectionSupportRenderer.authoringCcwDecodeEnumRawCode(
    binding: KotlinProjectionAbiTypeBinding,
    index: Int,
): CodeBlock =
    binding.enumUnderlyingType?.let { integralAbiCarrierExpression(it, CodeBlock.of("rawArgs[%L]", index)) }
        ?: CodeBlock.of("rawArgs[%L] as Int", index)

internal fun KotlinProjectionSupportRenderer.authoringCcwWriteReturnCode(
    binding: KotlinProjectionAbiTypeBinding,
    outExpression: String,
    valueExpression: String,
): CodeBlock = when (binding.kind) {
    KotlinProjectionAbiValueKind.String -> CodeBlock.of(
        "%T.writePointer(%L, %T.toOwnedAbi(%L))", PLATFORM_ABI_CLASS_NAME, outExpression, NATIVE_STRING_MARSHALER_CLASS_NAME, valueExpression,
    )
    KotlinProjectionAbiValueKind.Boolean -> CodeBlock.of("%T.writeInt8(%L, if (%L) 1.toByte() else 0.toByte())", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.Int8 -> CodeBlock.of("%T.writeInt8(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.UInt8 -> CodeBlock.of("%T.writeInt8(%L, %L.toByte())", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.Int16 -> CodeBlock.of("%T.writeInt16(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.UInt16 -> CodeBlock.of("%T.writeInt16(%L, %L.toShort())", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.Int32 -> CodeBlock.of("%T.writeInt32(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.UInt32 -> CodeBlock.of("%T.writeInt32(%L, %L.toInt())", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.Int64 -> CodeBlock.of("%T.writeInt64(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.UInt64 -> CodeBlock.of("%T.writeInt64(%L, %L.toLong())", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.Float -> CodeBlock.of("%T.writeFloat(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.Double -> CodeBlock.of("%T.writeDouble(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.Char16 -> CodeBlock.of("%T.writeInt16(%L, %L.code.toShort())", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.GuidValue -> CodeBlock.of("%T.writeGuid(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.Enum -> CodeBlock.of(
        "%L",
        authoringCcwWriteReturnCode(
            KotlinProjectionAbiTypeBinding(
                kind = binding.enumUnderlyingType
                    ?.let { integralAbiDescriptor(it).abiValueKind }
                    ?: KotlinProjectionAbiValueKind.Int32,
                typeName = binding.typeName,
            ),
            outExpression,
            CodeBlock.of("%T.Metadata.toAbi(%L)", typeRenderer.resolveTypeName(binding.resolvedTypeName), valueExpression).toString(),
        ),
    )
    KotlinProjectionAbiValueKind.Struct ->
        customStructAbi(binding)?.let { customAbi ->
            CodeBlock.of("%T.%L(%L, %L)", customAbi.helperTypeName, customAbi.copyToFunctionName, valueExpression, outExpression)
        } ?: if (binding.resolvedTypeName == "Windows.Foundation.EventRegistrationToken") {
            CodeBlock.of("%T.Metadata.copyTo(%L, %L)", EVENT_REGISTRATION_TOKEN_CLASS_NAME, valueExpression, outExpression)
        } else {
            val structType = typeRenderer.nativeStructClassName(binding)
            if (structType == null) {
                CodeBlock.of("error(%S)", "Unsupported authored ABI struct return ${binding.describeAbiKind()}")
            } else {
                CodeBlock.of("%T.Metadata.copyTo(%L, %L)", structType, valueExpression, outExpression)
            }
        }
    KotlinProjectionAbiValueKind.Object -> CodeBlock.of(
        "%T.createMarshaler(%L).use { __returnMarshaler -> %T.writePointer(%L, __returnMarshaler.abi) }",
        WINRT_OBJECT_MARSHALLER_CLASS_NAME,
        valueExpression,
        PLATFORM_ABI_CLASS_NAME,
        outExpression,
    )
    KotlinProjectionAbiValueKind.PropertyValue -> CodeBlock.of(
        "%T.writePointer(%L, %T.fromManaged(%L))",
        PLATFORM_ABI_CLASS_NAME,
        outExpression,
        WINRT_PROPERTY_VALUE_PROJECTION_CLASS_NAME,
        valueExpression,
    )
    KotlinProjectionAbiValueKind.MappedIterable,
    KotlinProjectionAbiValueKind.MappedVector,
    KotlinProjectionAbiValueKind.MappedVectorView,
    KotlinProjectionAbiValueKind.MappedMap,
    KotlinProjectionAbiValueKind.MappedMapView,
    KotlinProjectionAbiValueKind.MappedBindableIterable,
    KotlinProjectionAbiValueKind.MappedBindableVector,
    KotlinProjectionAbiValueKind.MappedBindableVectorView -> authoringCcwWriteMappedCollectionReturnCode(binding, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.MappedKeyValuePair -> authoringCcwWriteMappedKeyValuePairReturnCode(binding, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.MappedAsyncAction,
    KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress,
    KotlinProjectionAbiValueKind.MappedAsyncOperation,
    KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress -> authoringCcwWriteAsyncReferenceReturnCode(binding, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.ProjectedInterface,
    KotlinProjectionAbiValueKind.ProjectedRuntimeClass ->
        customObjectAbi(binding)?.let { authoringCcwWriteCustomObjectReturnCode(it, outExpression, valueExpression) }
            ?: authoringCcwWriteObjectReturnCode(binding, outExpression, valueExpression)
    KotlinProjectionAbiValueKind.Reference -> authoringCcwWriteReferenceReturnCode(
        binding = binding,
        outExpression = outExpression,
        valueExpression = valueExpression,
        projectionClass = WINRT_REFERENCE_PROJECTION_CLASS_NAME,
    )
    KotlinProjectionAbiValueKind.ReferenceArray -> authoringCcwWriteReferenceReturnCode(
        binding = binding,
        outExpression = outExpression,
        valueExpression = valueExpression,
        projectionClass = WINRT_REFERENCE_ARRAY_PROJECTION_CLASS_NAME,
    )
    KotlinProjectionAbiValueKind.Delegate,
    KotlinProjectionAbiValueKind.GenericParameter,
    KotlinProjectionAbiValueKind.UnknownReference,
    KotlinProjectionAbiValueKind.InspectableReference -> authoringCcwWriteObjectReturnCode(binding, outExpression, valueExpression)
    else -> CodeBlock.of("error(%S)", "Unsupported authored ABI return ${binding.describeAbiKind()}")
}

private fun KotlinProjectionSupportRenderer.authoringCcwWriteMappedCollectionReturnCode(
    binding: KotlinProjectionAbiTypeBinding,
    outExpression: String,
    valueExpression: String,
): CodeBlock {
    val result = typeRenderer.collectionProjectionCall(binding, "fromManaged", CodeBlock.of("%L", valueExpression))
        ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI collection return ${binding.describeAbiKind()}")
    return CodeBlock.of("%T.writePointer(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, result)
}

private fun KotlinProjectionSupportRenderer.authoringCcwWriteMappedKeyValuePairReturnCode(
    binding: KotlinProjectionAbiTypeBinding,
    outExpression: String,
    valueExpression: String,
): CodeBlock {
    val keyAdapter = typeRenderer.collectionReferenceAdapterCode(binding.typeArguments.getOrNull(0) ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair return ${binding.describeAbiKind()}"))
        ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair return ${binding.describeAbiKind()}")
    val valueAdapter = typeRenderer.collectionReferenceAdapterCode(binding.typeArguments.getOrNull(1) ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair return ${binding.describeAbiKind()}"))
        ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair return ${binding.describeAbiKind()}")
    return CodeBlock.of(
        "%M(%L, %L).createOutputMarshaler(%L).use { __returnMarshaler -> %T.writePointer(%L, __returnMarshaler.abi) }",
        WINRT_KEY_VALUE_PAIR_ADAPTER_FUNCTION_NAME,
        keyAdapter,
        valueAdapter,
        valueExpression,
        PLATFORM_ABI_CLASS_NAME,
        outExpression,
    )
}

private fun KotlinProjectionSupportRenderer.authoringCcwWriteReferenceReturnCode(
    binding: KotlinProjectionAbiTypeBinding,
    outExpression: String,
    valueExpression: String,
    projectionClass: ClassName,
): CodeBlock {
    val interfaceId = typeRenderer.referenceInterfaceIdCode(binding)
        ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI reference return ${binding.describeAbiKind()}")
    return CodeBlock.of(
        "%T.writePointer(%L, %T.fromManaged(%L, %L))",
        PLATFORM_ABI_CLASS_NAME,
        outExpression,
        projectionClass,
        valueExpression,
        interfaceId,
    )
}

private fun KotlinProjectionSupportRenderer.authoringCcwWriteAsyncReferenceReturnCode(
    binding: KotlinProjectionAbiTypeBinding,
    outExpression: String,
    valueExpression: String,
): CodeBlock {
    val result = typeRenderer.detachAsyncResult(binding, CodeBlock.of("%L", valueExpression))
        ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI async return ${binding.describeAbiKind()}")
    return CodeBlock.of("%T.writePointer(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, result)
}

private fun KotlinProjectionSupportRenderer.authoringCcwWriteCustomObjectReturnCode(
    customAbi: KotlinProjectionCustomObjectAbi,
    outExpression: String,
    valueExpression: String,
): CodeBlock = CodeBlock.of(
    "%T.writePointer(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression,
    typeRenderer.detachCustomObject(customAbi, CodeBlock.of("%L", valueExpression)),
)

internal fun KotlinProjectionSupportRenderer.authoringCcwWriteArrayReturnCode(
    binding: KotlinProjectionAbiTypeBinding,
    lengthOutExpression: String,
    dataOutExpression: String,
    valueExpression: String,
): CodeBlock {
    val elementBinding = binding.typeArguments.singleOrNull()
        ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI array return ${binding.describeAbiKind()}")
    typeRenderer.nonBlittableArrayElementMarshalerExpression(elementBinding)?.let { elementMarshaler ->
        return CodeBlock.of(
            "run {\n·val __returnArrayMarshaler = %L\n·val __returnArray = __returnArrayMarshaler.fromManagedArray(%L)\n·%T.writeInt32(%L, __returnArray?.length ?: 0)\n·%T.writePointer(%L, __returnArray?.data ?: %T.nullPointer)\n}",
            elementMarshaler,
            valueExpression,
            PLATFORM_ABI_CLASS_NAME,
            lengthOutExpression,
            PLATFORM_ABI_CLASS_NAME,
            dataOutExpression,
            PLATFORM_ABI_CLASS_NAME,
        )
    }
    val elementSize = typeRenderer.nativeValueSizeExpression(elementBinding)
        ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI array return ${binding.describeAbiKind()}")
    val elementWrite = typeRenderer.nativeArrayElementWriteCode(
        elementBinding = elementBinding,
        dataExpression = CodeBlock.of("__returnArrayData"),
        indexExpression = CodeBlock.of("__index"),
        valueExpression = CodeBlock.of("__element"),
    ) ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI array return ${binding.describeAbiKind()}")
    return CodeBlock.of(
        "run {\n·val __returnArrayData = if (%L.isEmpty()) %T.nullPointer else %T.coTaskMemAllocRaw(%L.size.toLong() * %L)\n·if (%L.isNotEmpty()) {\n··check(!%T.isNull(__returnArrayData)) { %S }\n··%L.forEachIndexed { __index, __element -> %L }\n·}\n·%T.writeInt32(%L, %L.size)\n·%T.writePointer(%L, __returnArrayData)\n}",
        valueExpression,
        PLATFORM_ABI_CLASS_NAME,
        WINRT_PLATFORM_API_CLASS_NAME,
        valueExpression,
        elementSize,
        valueExpression,
        PLATFORM_ABI_CLASS_NAME,
        "CoTaskMemAlloc returned null for a non-empty authored array.",
        valueExpression,
        elementWrite,
        PLATFORM_ABI_CLASS_NAME,
        lengthOutExpression,
        valueExpression,
        PLATFORM_ABI_CLASS_NAME,
        dataOutExpression,
    )
}

private fun KotlinProjectionSupportRenderer.authoringCcwWriteObjectReturnCode(
    binding: KotlinProjectionAbiTypeBinding,
    outExpression: String,
    valueExpression: String,
): CodeBlock {
    if (binding.kind == KotlinProjectionAbiValueKind.GenericParameter) {
        return CodeBlock.of(
            "%T.createReference(%L).use { __returnReference -> %T.writePointer(%L, __returnReference?.acquireOwnedPointer()?.let({ it.asRawAddress() }) ?: %T.nullPointer) }",
            WINRT_GENERIC_PARAMETER_PROJECTION_CLASS_NAME,
            valueExpression,
            PLATFORM_ABI_CLASS_NAME,
            outExpression,
            PLATFORM_ABI_CLASS_NAME,
        )
    }
    val interfaceId = binding.interfaceId?.let { CodeBlock.of("%T(%S)", GUID_CLASS_NAME, it.toString()) }
        ?: CodeBlock.of("%T.IInspectable", IID_CLASS_NAME)
    return CodeBlock.of(
        "%T.writePointer(%L, %T.detachCCWForObject(%L, %L))",
        PLATFORM_ABI_CLASS_NAME,
        outExpression,
        COM_WRAPPERS_SUPPORT_CLASS_NAME,
        valueExpression,
        interfaceId,
    )
}
