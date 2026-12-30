package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteAbiCodecRole
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ParameterizedTypeName
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.TypeName
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.isWinRTValueType
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName

/** The sole recursive recipe builder, called only while [buildAbiCallPlan] is assembled. */
internal fun KotlinProjectionRenderer.buildCallSiteRecipe(
    binding: KotlinProjectionAbiTypeBinding,
    category: WinRTMetadataParameterCategory? = WinRTMetadataParameterCategory.In,
): KotlinProjectionCallSiteRecipePlan {
    // File-local factories capture a per-file IID when there is no shared support
    // module. Only a complete binding in a fixed module context can share a recipe.
    val recipes = callSiteRecipes ?: return createCallSiteRecipe(binding, category)
    return recipes.getOrPut(binding to category) { createCallSiteRecipe(binding, category) }
}

private fun KotlinProjectionRenderer.createCallSiteRecipe(
    binding: KotlinProjectionAbiTypeBinding,
    category: WinRTMetadataParameterCategory?,
): KotlinProjectionCallSiteRecipePlan {
    require(binding.kind != KotlinProjectionAbiValueKind.GenericParameter) {
        "Closed WinMD call-site shape '${binding.typeName}' still contains a generic parameter."
    }
    val recipe = buildStorageRecipe(binding)
    if (category == null || !category.acceptsProjectedInput()) {
        return KotlinProjectionCallSiteRecipePlan(recipe, outputCodecs = projectionOutputCodecs(binding, recipe))
    }
    // Only the input factory owns copy-back for FillArray. Building a second, unused
    // output decoder here would also register GetResults calls for async inputs.
    val inputFactory = buildCallSiteInputFactory(binding, recipe, category)
    return KotlinProjectionCallSiteRecipePlan(
        recipe = recipe,
        inputFactory = inputFactory,
        inputCodec = if (inputFactory == null) buildCallSiteInputCodec(binding, recipe) else null,
        outputCodecs = if (category == WinRTMetadataParameterCategory.Ref)
            projectionOutputCodecs(binding, recipe) else emptyMap(),
    )
}

internal data class KotlinProjectionCallSiteRecipePlan(
    val recipe: WinRTProjectionCallSiteRecipe,
    val inputFactory: KotlinProjectionCallSiteFactory? = null,
    val inputCodec: KotlinProjectionCallSiteInputCodec? = null,
    val outputCodecs: Map<WinRTProjectionCallSiteRecipe, KotlinProjectionCallSiteOutputCodec>,
) {
    init {
        require(inputFactory == null || inputCodec == null) {
            "A closed WinMD recipe cannot use both an input resource factory and a direct input codec."
        }
    }
}

internal data class KotlinProjectionCallSiteOutputCodec(
    val abiTypeName: String,
    val parameterType: TypeName,
    val returnType: TypeName,
    private val renderedBody: Lazy<CodeBlock>,
    /** The codec expects an owned COM value and therefore cannot decode a borrowed inbound argument. */
    val consumesOwnedAbi: Boolean,
    val role: WinRTProjectionCallSiteAbiCodecRole = WinRTProjectionCallSiteAbiCodecRole.FROM_ABI,
    /** Optional ownership-free scalar decode; the Native backend can consume the box in its call. */
    val scalarReferenceBody: CodeBlock? = null,
) {
    // Building a plan also checks discarded members. Only a materialized codec
    // may register its nested GetResults call and metadata with this renderer.
    val body: CodeBlock by renderedBody
}

/** Ordinary inline array elements are fully recoverable from the closed IR element declaration. */
internal fun KotlinProjectionRenderer.isDirectCallSiteArray(
    binding: KotlinProjectionAbiTypeBinding,
    recipe: WinRTProjectionCallSiteRecipe,
): Boolean {
    if (recipe.kind != WinRTProjectionCallSiteRecipeKind.ARRAY) return false
    val elementBinding = binding.typeArguments.singleOrNull() ?: return false
    val elementRecipe = recipe.children.singleOrNull() ?: return false
    return when (elementRecipe.kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE,
        WinRTProjectionCallSiteRecipeKind.HSTRING,
        WinRTProjectionCallSiteRecipeKind.GUID,
        WinRTProjectionCallSiteRecipeKind.ENUM -> true
        WinRTProjectionCallSiteRecipeKind.STRUCT -> customStructAbi(elementBinding) == null
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE,
        WinRTProjectionCallSiteRecipeKind.PROJECTION,
        WinRTProjectionCallSiteRecipeKind.ARRAY -> false
    }
}

private fun KotlinProjectionRenderer.buildCallSiteInputFactory(
    binding: KotlinProjectionAbiTypeBinding,
    recipe: WinRTProjectionCallSiteRecipe,
    category: WinRTMetadataParameterCategory,
): KotlinProjectionCallSiteFactory? {
    if (recipe.kind == WinRTProjectionCallSiteRecipeKind.ARRAY) {
        val elementRecipe = recipe.children.singleOrNull()
            ?: error("Closed WinMD array '${binding.typeName}' has no element recipe.")
        val fill = category == WinRTMetadataParameterCategory.FillArray
        if (elementRecipe.kind == WinRTProjectionCallSiteRecipeKind.VALUE &&
            elementRecipe.valueTransform == WinRTProjectionCallSiteValueTransform.UNSIGNED &&
            elementRecipe.valueCarrier == WinRTProjectionCallSiteAbiCarrier.INT8
        ) {
            return KotlinProjectionCallSiteFactory(
                returnType = WINRT_ABI_ARRAY_CLASS_NAME.copy(nullable = !fill),
                body = if (fill) CodeBlock.of("return %T.allocateInput(__length, 1, 1)\n", WINRT_ABI_ARRAY_CLASS_NAME)
                    else CodeBlock.of("return %T.fromUInt8Array(__value)\n", WINRT_ABI_ARRAY_CLASS_NAME),
                carrierProperties = listOf("length", "data"),
                copyFromAbiBody = if (fill) CodeBlock.of("__abi.copyUInt8To(__value)\n") else null,
            )
        }
        val element = requireNotNull(binding.typeArguments.singleOrNull()) {
            "Closed WinMD array '${binding.typeName}' has no element binding."
        }
        val elementMarshaler = arrayElementMarshalerFromRecipe(elementRecipe, element)
        return KotlinProjectionCallSiteFactory(
            returnType = WINRT_ABI_ARRAY_CLASS_NAME.copy(nullable = !fill),
            body = if (fill) CodeBlock.of(
                "@OptIn(%T::class)\nval __array = %L.createFillArray(__length)\nreturn __array\n",
                ClassName(MARSHALER_CLASS_NAME.packageName, "InternalWinRTApi"),
                elementMarshaler,
            ) else CodeBlock.of(
                "val __elementMarshaler = %L\nreturn __elementMarshaler.createMarshalerArray(__value)\n",
                elementMarshaler,
            ),
            carrierProperties = listOf("length", "data"),
            copyFromAbiBody = if (fill) {
                CodeBlock.of(
                    "val __elementMarshaler = %L\n" +
                        "__elementMarshaler.fromAbiArray(__value.size, __abi.data)" +
                        "?.forEachIndexed { __index, __element -> " +
                        "(__value as Array<Any?>)[__index] = __element }\n",
                    elementMarshaler,
                )
            } else {
                null
            },
        )
    }

    customObjectAbi(binding)?.let { customAbi ->
        val nullable = isNullableProjectedType(binding)
        return KotlinProjectionCallSiteFactory(
            returnType = COM_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = nullable),
            body = CodeBlock.of(
                "return %T.%L(__value, %L.interfaceId)\n",
                WINRT_SYSTEM_PROJECTION_MARSHALERS_CLASS_NAME,
                if (nullable) "createObjectReferenceOrNull" else customAbi.createReferenceFunctionName,
                customObjectType(customAbi),
            ),
            carrierProperties = listOf("pointer"),
        )
    }

    if (binding.kind == KotlinProjectionAbiValueKind.Delegate) {
        return KotlinProjectionCallSiteFactory(
            kind = KotlinProjectionCallSiteFactoryKind.PROJECTED_DELEGATE,
            returnType = WINRT_DELEGATE_ARGUMENT_MARSHALER_CLASS_NAME,
            body = CodeBlock.of(
                "return %T.createProjectedDelegateArgument(__value)\n",
                WINRT_DELEGATE_BRIDGE_CLASS_NAME,
            ),
            carrierProperties = listOf("abi"),
        )
    }

    if (binding.kind == KotlinProjectionAbiValueKind.Reference) {
        val element = binding.typeArguments.singleOrNull()
        val knownValue = element?.let {
            if (it.kind == KotlinProjectionAbiValueKind.Struct) {
                // BoxToUnmanaged<T> also knows the closed Kotlin value behind a mapped scalar.
                customStructAbi(it)?.isClosedScalarValue ?: (it.abiSize != null && it.abiAlignment != null)
            } else {
                winRTFundamentalTypeForName(it.typeName)?.isWinRTValueType == true
            }
        }
        if (element != null && knownValue == true) {
            val iid = requireNotNull(referenceInterfaceIdCode(binding, hoistMetadata = true))
            val valueType = resolveValueTypeName(element)
            // C++/WinRT reference<T> binds the closed value shape once. A standalone
            // projection has no metadata owner: keep its existing inline factory.
            val prepared = if (modulePlatformAbiCalls?.sharesTypedInputs == true) {
                hoistModuleMetadata(
                    identity = binding.moduleMetadataIdentity("reference-argument"),
                    type = ClassName("io.github.composefluent.winrt.runtime", "WinRTReferenceArgumentFactory")
                        .parameterizedBy(valueType),
                    initializer = CodeBlock.of(
                        "%T.prepareStructArgument<%T>(%L)", WINRT_REFERENCE_PROJECTION_CLASS_NAME, valueType, iid,
                    ),
                    deferredInitialization = true,
                )
            } else null
            return KotlinProjectionCallSiteFactory(
                returnType = WINRT_REFERENCE_PROJECTION_CLASS_NAME.nestedClass("StructArgument"),
                body = if (prepared != null) CodeBlock.of("return %L.create(__value)\n", prepared) else CodeBlock.of(
                    "return %T.createStructArgument<%T>(__value, %L)\n",
                    WINRT_REFERENCE_PROJECTION_CLASS_NAME, valueType, iid,
                ),
                carrierProperties = listOf("abi"),
            )
        }
    }

    val adapter = mappedCallSiteAdapter(binding) ?: return null
    val returnType = adapter.inputFactoryReturnType ?: return null
    val body = when {
        adapter.inputUsesSelfReferenceAdapter -> {
            val referenceAdapter = collectionReferenceAdapterCode(binding, hoistMetadata = true)
                ?: error("Mapped WinMD input '${binding.typeName}' has no closed self adapter.")
            CodeBlock.of("return %L.createInputMarshaler(__value)\n", referenceAdapter)
        }
        else -> {
            val owner = adapter.runtimeProjectionClassName
                ?: error("Mapped WinMD input '${binding.typeName}' has no static factory owner.")
            val arguments = buildList {
                when {
                    binding.kind == KotlinProjectionAbiValueKind.MappedVector -> {
                        add(mutableListProjectionDescriptorCode(binding, hoistMetadata = true)
                            ?: error("Mapped WinMD input '${binding.typeName}' has no closed vector descriptor."))
                    }

                    adapter.inputUsesParameterizedInterfaceId -> {
                        add(referenceInterfaceIdCode(binding, hoistMetadata = true)
                            ?: error("Mapped WinMD input '${binding.typeName}' has no parameterized IID."))
                    }

                    else -> {
                        require(binding.typeArguments.size == adapter.inputTypeArgumentAdapterCount) {
                            "Mapped WinMD input '${binding.typeName}' expected " +
                                "${adapter.inputTypeArgumentAdapterCount} closed adapter arguments."
                        }
                        binding.typeArguments.forEach { argument ->
                            add(collectionReferenceAdapterCode(argument, hoistMetadata = true)
                                ?: error("Mapped WinMD input '${binding.typeName}' has an unbound argument adapter."))
                        }
                        if (binding.kind == KotlinProjectionAbiValueKind.MappedMapView ||
                            binding.kind == KotlinProjectionAbiValueKind.MappedMap
                        ) {
                            add(collectionInterfaceIdCode(binding, hoistMetadata = true)
                                ?: error("Mapped WinMD input '${binding.typeName}' has no collection IID."))
                        }
                    }
                }
            }
            CodeBlock.builder()
                .add("return %T.%L(__value", owner, adapter.createMarshalerFunctionName)
                .apply { arguments.forEach { argument -> add(", %L", argument) } }
                .add(")")
                .apply {
                    if (adapter.rejectNullInputFactory && !isNullableProjectedType(binding)) {
                        add(" ?: error(%S)", "Unable to marshal closed WinRT input ${binding.closedCallSiteAbiTypeName()}.")
                    }
                }
                .add("\n")
                .build()
        }
    }
    return KotlinProjectionCallSiteFactory(
        returnType = returnType.copy(nullable = adapter.inputFactoryNullable || isNullableProjectedType(binding)),
        body = body,
        carrierProperties = listOf("abi"),
    )
}

private fun KotlinProjectionRenderer.buildCallSiteInputCodec(
    binding: KotlinProjectionAbiTypeBinding,
    recipe: WinRTProjectionCallSiteRecipe,
): KotlinProjectionCallSiteInputCodec? {
    if (isDirectMetadataProjection(binding, recipe)) return null
    if (recipe.kind != WinRTProjectionCallSiteRecipeKind.PROJECTION) return null
    val child = recipe.children.singleOrNull() ?: return null
    val callables = recipe.callables
    callables?.toAbi?.takeIf(String::isNotBlank)?.let { functionName ->
        return KotlinProjectionCallSiteInputCodec(
            returnType = RAW_ADDRESS_CLASS_NAME,
            body = CodeBlock.of(
                "return %T.%L(__value)\n",
                ClassName.bestGuess(callables.ownerFqName),
                functionName,
            ),
        )
    }
    require(callables?.createMarshaler.isNullOrBlank()) {
        "Projected WinMD input '${binding.typeName}' has a marshaler callable but no generated input factory."
    }
    val body = when (child.referenceAccess) {
        WinRTProjectionCallSiteReferenceAccess.PROJECTED_OBJECT -> if (isNullableProjectedType(binding)) {
            CodeBlock.of(
                "return if (__value == null) {\n" +
                    "  %T.nullPointer\n" +
                    "} else {\n" +
                    "  ((__value as %T).nativeObject.pointer).asRawAddress()\n" +
                    "}\n",
                PLATFORM_ABI_CLASS_NAME,
                IWINRT_OBJECT_CLASS_NAME,
            )
        } else CodeBlock.of(
            "return ((__value as %T).nativeObject.pointer).asRawAddress()\n",
            IWINRT_OBJECT_CLASS_NAME,
        )
        else -> null
    } ?: return null
    return KotlinProjectionCallSiteInputCodec(returnType = RAW_ADDRESS_CLASS_NAME, body = body)
}

private fun WinRTMetadataParameterCategory.acceptsProjectedInput(): Boolean =
    this != WinRTMetadataParameterCategory.Out && this != WinRTMetadataParameterCategory.ReceiveArray

private fun KotlinProjectionRenderer.arrayElementMarshalerFromRecipe(
    recipe: WinRTProjectionCallSiteRecipe,
    element: KotlinProjectionAbiTypeBinding,
): CodeBlock = when (recipe.kind) {
    WinRTProjectionCallSiteRecipeKind.VALUE -> {
        val functionName = when (recipe.valueTransform) {
            WinRTProjectionCallSiteValueTransform.BOOLEAN -> "boolean"
            WinRTProjectionCallSiteValueTransform.CHAR16 -> "char16"
            WinRTProjectionCallSiteValueTransform.UNSIGNED -> when (recipe.valueCarrier) {
                WinRTProjectionCallSiteAbiCarrier.INT8 -> "uint8"
                WinRTProjectionCallSiteAbiCarrier.INT16 -> "uint16"
                WinRTProjectionCallSiteAbiCarrier.INT32 -> "uint32"
                WinRTProjectionCallSiteAbiCarrier.INT64 -> "uint64"
                else -> error("Unsigned array recipe '${recipe.typeSignature}' has no integral carrier.")
            }
            WinRTProjectionCallSiteValueTransform.IDENTITY -> when (recipe.valueCarrier) {
                WinRTProjectionCallSiteAbiCarrier.INT8 -> "int8"
                WinRTProjectionCallSiteAbiCarrier.INT16 -> "int16"
                WinRTProjectionCallSiteAbiCarrier.INT32 -> "int32"
                WinRTProjectionCallSiteAbiCarrier.INT64 -> "int64"
                WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> "float32"
                WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> "float64"
                WinRTProjectionCallSiteAbiCarrier.ADDRESS,
                null -> error("Value array recipe '${recipe.typeSignature}' has no scalar carrier.")
            }
        }
        CodeBlock.of("%T.%L()", MARSHALER_CLASS_NAME, functionName)
    }
    WinRTProjectionCallSiteRecipeKind.HSTRING -> CodeBlock.of("%T.string()", MARSHALER_CLASS_NAME)
    WinRTProjectionCallSiteRecipeKind.GUID -> CodeBlock.of("%T.guid()", MARSHALER_CLASS_NAME)
    WinRTProjectionCallSiteRecipeKind.ENUM,
    WinRTProjectionCallSiteRecipeKind.STRUCT,
    WinRTProjectionCallSiteRecipeKind.COM_REFERENCE,
    WinRTProjectionCallSiteRecipeKind.PROJECTION -> {
        val adapter = collectionReferenceAdapterCode(element, hoistMetadata = true)
            ?: error("Closed array element recipe '${recipe.typeSignature}' has no static value adapter.")
        CodeBlock.of("%T.referenceValueAdapter(%L)", MARSHALER_CLASS_NAME, adapter)
    }
    WinRTProjectionCallSiteRecipeKind.ARRAY ->
        error("WinRT ABI arrays cannot contain nested array carriers: '${recipe.typeSignature}'.")
}

private fun KotlinProjectionRenderer.projectionOutputCodecs(
    binding: KotlinProjectionAbiTypeBinding,
    recipe: WinRTProjectionCallSiteRecipe,
): Map<WinRTProjectionCallSiteRecipe, KotlinProjectionCallSiteOutputCodec> = when (recipe.kind) {
    WinRTProjectionCallSiteRecipeKind.PROJECTION ->
        if (isDirectMetadataProjection(binding, recipe)) emptyMap()
        else mapOf(recipe to buildProjectionOutputCodec(binding, recipe))
    WinRTProjectionCallSiteRecipeKind.ARRAY ->
        projectionOutputCodecs(binding.typeArguments.single(), recipe.children.single())
    WinRTProjectionCallSiteRecipeKind.STRUCT -> buildMap {
        binding.structFieldBindings.zip(recipe.fields).forEach { (field, plan) ->
            putAll(projectionOutputCodecs(field, plan.recipe))
        }
    }
    WinRTProjectionCallSiteRecipeKind.ENUM,
    WinRTProjectionCallSiteRecipeKind.VALUE,
    WinRTProjectionCallSiteRecipeKind.HSTRING,
    WinRTProjectionCallSiteRecipeKind.GUID,
    WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> emptyMap()
}

/** Plain projections use their own typed Metadata.wrap entry point in the IR plugin. */
internal fun KotlinProjectionRenderer.isDirectMetadataProjection(
    binding: KotlinProjectionAbiTypeBinding,
    recipe: WinRTProjectionCallSiteRecipe,
): Boolean {
    if (binding.kind != KotlinProjectionAbiValueKind.ProjectedInterface &&
        binding.kind != KotlinProjectionAbiValueKind.ProjectedRuntimeClass
    ) {
        return false
    }
    if (binding.typeArguments.isNotEmpty() || recipe.kind != WinRTProjectionCallSiteRecipeKind.PROJECTION) {
        return false
    }
    val metadataOwner = projectedClassName(binding)?.nestedClass("Metadata")?.canonicalName ?: return false
    val callables = recipe.callables ?: return false
    // Expect/actual interface artifacts use a separate *JvmProjection owner and therefore remain
    // specialized. The exact owner comparison keeps that distinction structural, not layout-based.
    return callables.ownerFqName == metadataOwner &&
        callables.fromAbi == "wrap" &&
        callables.toAbi.isBlank() &&
        callables.createMarshaler.isBlank()
}

private fun KotlinProjectionRenderer.buildStorageRecipe(
    binding: KotlinProjectionAbiTypeBinding,
): WinRTProjectionCallSiteRecipe {
    customObjectAbi(binding)?.let { customAbi ->
        val child = comReferenceRecipe(
            binding = binding,
            access = WinRTProjectionCallSiteReferenceAccess.PROJECTED_OBJECT,
        )
        return projectionRecipe(
            binding = binding,
            child = child,
            callables = WinRTProjectionCallSiteCallables(
                ownerFqName = WINRT_SYSTEM_PROJECTION_MARSHALERS_CLASS_NAME.canonicalName,
                fromAbi = customAbi.fromAbiFunctionName,
                createMarshaler = customAbi.createReferenceFunctionName,
                carrierProperty = "pointer",
            ),
        )
    }
    // CsWinRT Type.Pinnable changes the input lifetime, not the struct's physical ABI.
    // Its factory is selected separately by buildCallSiteInputFactory; owned output and
    // array storage still use the struct's copy/decode/dispose codecs.
    if (binding.kind != KotlinProjectionAbiValueKind.Struct) {
        mappedCallSiteAdapter(binding)?.let { adapter ->
            return mappedProjectionRecipe(binding, adapter)
        }
    }
    return when (binding.kind) {
        KotlinProjectionAbiValueKind.Unit -> error("Unit has no ABI marshaler recipe.")
        KotlinProjectionAbiValueKind.Unsupported -> {
            require(binding.resolvedTypeName.isProjectedWinRTInterfaceReferenceName()) {
                "WinMD call-site type '${binding.typeName}' has no ABI recipe."
            }
            projectedTypeRecipe(binding)
        }
        KotlinProjectionAbiValueKind.String -> WinRTProjectionCallSiteRecipe(
            kind = WinRTProjectionCallSiteRecipeKind.HSTRING,
            abiCarriers = listOf(WinRTProjectionCallSiteAbiCarrier.ADDRESS),
            valueCarrier = WinRTProjectionCallSiteAbiCarrier.ADDRESS,
            nullable = isNullableProjectedType(binding),
            typeSignature = callSiteTypeSignature(binding),
        )
        KotlinProjectionAbiValueKind.Boolean -> valueRecipe(
            binding,
            WinRTProjectionCallSiteAbiCarrier.INT8,
            WinRTProjectionCallSiteValueTransform.BOOLEAN,
        )
        KotlinProjectionAbiValueKind.Int8 -> valueRecipe(binding, WinRTProjectionCallSiteAbiCarrier.INT8)
        KotlinProjectionAbiValueKind.UInt8 -> valueRecipe(
            binding,
            WinRTProjectionCallSiteAbiCarrier.INT8,
            WinRTProjectionCallSiteValueTransform.UNSIGNED,
        )
        KotlinProjectionAbiValueKind.Int16 -> valueRecipe(binding, WinRTProjectionCallSiteAbiCarrier.INT16)
        KotlinProjectionAbiValueKind.UInt16 -> valueRecipe(
            binding,
            WinRTProjectionCallSiteAbiCarrier.INT16,
            WinRTProjectionCallSiteValueTransform.UNSIGNED,
        )
        KotlinProjectionAbiValueKind.Int32 -> valueRecipe(binding, WinRTProjectionCallSiteAbiCarrier.INT32)
        KotlinProjectionAbiValueKind.UInt32 -> valueRecipe(
            binding,
            WinRTProjectionCallSiteAbiCarrier.INT32,
            WinRTProjectionCallSiteValueTransform.UNSIGNED,
        )
        KotlinProjectionAbiValueKind.Int64 -> valueRecipe(binding, WinRTProjectionCallSiteAbiCarrier.INT64)
        KotlinProjectionAbiValueKind.UInt64 -> valueRecipe(
            binding,
            WinRTProjectionCallSiteAbiCarrier.INT64,
            WinRTProjectionCallSiteValueTransform.UNSIGNED,
        )
        KotlinProjectionAbiValueKind.Float -> valueRecipe(binding, WinRTProjectionCallSiteAbiCarrier.FLOAT32)
        KotlinProjectionAbiValueKind.Double -> valueRecipe(binding, WinRTProjectionCallSiteAbiCarrier.FLOAT64)
        KotlinProjectionAbiValueKind.Char16 -> valueRecipe(
            binding,
            WinRTProjectionCallSiteAbiCarrier.INT16,
            WinRTProjectionCallSiteValueTransform.CHAR16,
        )
        KotlinProjectionAbiValueKind.RawAddress -> comReferenceRecipe(
            binding,
            WinRTProjectionCallSiteReferenceAccess.RAW_ADDRESS,
        )
        KotlinProjectionAbiValueKind.RawComPtr -> comReferenceRecipe(
            binding,
            WinRTProjectionCallSiteReferenceAccess.RAW_COM_PTR,
        )
        KotlinProjectionAbiValueKind.UnknownReference -> comReferenceRecipe(
            binding,
            WinRTProjectionCallSiteReferenceAccess.UNKNOWN_REFERENCE,
        )
        KotlinProjectionAbiValueKind.InspectableReference -> comReferenceRecipe(
            binding,
            WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE,
        )
        KotlinProjectionAbiValueKind.GuidValue -> WinRTProjectionCallSiteRecipe(
            kind = WinRTProjectionCallSiteRecipeKind.GUID,
            abiCarriers = listOf(WinRTProjectionCallSiteAbiCarrier.ADDRESS),
            valueCarrier = WinRTProjectionCallSiteAbiCarrier.ADDRESS,
            nullable = isNullableProjectedType(binding),
            sizeBytes = 16,
            alignmentBytes = binding.abiAlignment?.takeIf { it > 0 } ?: 4,
            typeSignature = callSiteTypeSignature(binding),
        )
        KotlinProjectionAbiValueKind.Enum -> enumRecipe(binding)
        KotlinProjectionAbiValueKind.Struct -> structRecipe(binding)
        KotlinProjectionAbiValueKind.Array -> arrayRecipe(binding)
        KotlinProjectionAbiValueKind.GenericParameter -> error(
            "Closed WinMD call-site shape '${binding.typeName}' still contains a generic parameter.",
        )
        KotlinProjectionAbiValueKind.ProjectedInterface,
        KotlinProjectionAbiValueKind.ProjectedRuntimeClass -> projectedTypeRecipe(binding)
        KotlinProjectionAbiValueKind.Delegate -> projectedMetadataRecipe(
            binding,
            fromAbi = "fromAbi",
            createMarshaler = "createReference",
        )
        else -> error("Mapped WinMD call-site type '${binding.typeName}' has no central adapter description.")
    }
}

private fun KotlinProjectionRenderer.valueRecipe(
    binding: KotlinProjectionAbiTypeBinding,
    carrier: WinRTProjectionCallSiteAbiCarrier,
    transform: WinRTProjectionCallSiteValueTransform = WinRTProjectionCallSiteValueTransform.IDENTITY,
): WinRTProjectionCallSiteRecipe =
    WinRTProjectionCallSiteRecipe(
        kind = WinRTProjectionCallSiteRecipeKind.VALUE,
        abiCarriers = listOf(carrier),
        valueCarrier = carrier,
        valueTransform = transform,
        nullable = isNullableProjectedType(binding),
        typeSignature = callSiteTypeSignature(binding),
    )

private fun KotlinProjectionRenderer.comReferenceRecipe(
    binding: KotlinProjectionAbiTypeBinding,
    access: WinRTProjectionCallSiteReferenceAccess,
): WinRTProjectionCallSiteRecipe =
    WinRTProjectionCallSiteRecipe(
        kind = WinRTProjectionCallSiteRecipeKind.COM_REFERENCE,
        abiCarriers = listOf(WinRTProjectionCallSiteAbiCarrier.ADDRESS),
        valueCarrier = WinRTProjectionCallSiteAbiCarrier.ADDRESS,
        referenceAccess = access,
        nullable = isNullableProjectedType(binding),
        typeSignature = callSiteTypeSignature(binding),
    )

private fun KotlinProjectionRenderer.enumRecipe(
    binding: KotlinProjectionAbiTypeBinding,
): WinRTProjectionCallSiteRecipe {
    val carrier = binding.enumUnderlyingType?.callSiteCarrier()
        ?: error("WinMD enum '${binding.typeName}' has no underlying ABI carrier.")
    val owner = projectedClassName(binding)?.nestedClass("Metadata")
        ?: error("WinMD enum '${binding.typeName}' has no projected Metadata owner.")
    return WinRTProjectionCallSiteRecipe(
        kind = WinRTProjectionCallSiteRecipeKind.ENUM,
        abiCarriers = listOf(carrier),
        valueCarrier = carrier,
        nullable = isNullableProjectedType(binding),
        callables = WinRTProjectionCallSiteCallables(
            ownerFqName = owner.canonicalName,
            toAbi = "toAbi",
            fromAbi = "fromAbi",
        ),
        children = listOf(
            valueRecipe(
                binding.copy(kind = binding.enumUnderlyingType.valueKind()),
                carrier,
                binding.enumUnderlyingType.callSiteValueTransform(),
            ),
        ),
        typeSignature = callSiteTypeSignature(binding),
    )
}

private fun KotlinProjectionRenderer.structRecipe(
    binding: KotlinProjectionAbiTypeBinding,
): WinRTProjectionCallSiteRecipe {
    val custom = customStructAbi(binding)
    val size = binding.abiSize?.takeIf { it > 0 }
        ?: custom?.sizeBytes?.toInt()?.takeIf { it > 0 }
        ?: error("WinMD struct '${binding.typeName}' has no resolved ABI size.")
    val alignment = binding.abiAlignment?.takeIf { it > 0 }
        ?: custom?.alignmentBytes?.takeIf { it > 0 }
        ?: custom?.abiArgumentKind?.storageAlignment()
        ?: error("WinMD struct '${binding.typeName}' has no resolved ABI alignment.")
    val fieldRecipes = if (custom == null) binding.structFieldBindings.map(::buildStorageRecipe) else emptyList()
    val offsets = if (custom == null) binding.structFieldOffsets else emptyList()
    if (custom == null) {
        require(fieldRecipes.isNotEmpty()) {
            "WinMD struct '${binding.typeName}' has no recursively resolved fields."
        }
        require(offsets.size == fieldRecipes.size) {
            "WinMD struct '${binding.typeName}' has no complete resolved field-offset graph."
        }
    }
    val owner = custom?.helperTypeName ?: projectedClassName(binding)?.nestedClass("Metadata")
        ?: error("WinMD struct '${binding.typeName}' has no static ABI owner.")
    val carrier = custom?.abiArgumentKind?.callSiteCarrier()
        ?: size.win64StructArgumentCarrier()
    return WinRTProjectionCallSiteRecipe(
        kind = WinRTProjectionCallSiteRecipeKind.STRUCT,
        abiCarriers = listOf(carrier),
        valueCarrier = carrier,
        nullable = isNullableProjectedType(binding),
        sizeBytes = size,
        alignmentBytes = alignment,
        callables = WinRTProjectionCallSiteCallables(
            ownerFqName = owner.canonicalName,
            toAbi = custom?.toAbiFunctionName.orEmpty(),
            fromAbi = custom?.fromAbiFunctionName ?: "fromAbi",
            copyToAbi = custom?.copyToFunctionName ?: "copyTo",
            disposeAbi = if (custom == null) "disposeAbi" else custom.disposeAbiFunctionName.orEmpty(),
            fromAbiCarrier = custom?.fromAbiCarrierFunctionName.orEmpty(),
        ),
        fields = offsets.zip(fieldRecipes) { offset, recipe ->
            WinRTProjectionCallSiteStructField(offset, recipe)
        },
        typeSignature = callSiteTypeSignature(binding),
    )
}

internal fun Int.win64StructArgumentCarrier(): WinRTProjectionCallSiteAbiCarrier = when (this) {
    Byte.SIZE_BYTES -> WinRTProjectionCallSiteAbiCarrier.INT8
    Short.SIZE_BYTES -> WinRTProjectionCallSiteAbiCarrier.INT16
    Int.SIZE_BYTES -> WinRTProjectionCallSiteAbiCarrier.INT32
    Long.SIZE_BYTES -> WinRTProjectionCallSiteAbiCarrier.INT64
    else -> WinRTProjectionCallSiteAbiCarrier.ADDRESS
}

private fun KotlinProjectionRenderer.arrayRecipe(
    binding: KotlinProjectionAbiTypeBinding,
): WinRTProjectionCallSiteRecipe {
    val element = binding.typeArguments.singleOrNull()
        ?: error("WinMD array '${binding.typeName}' has no concrete element binding.")
    require(element.kind != KotlinProjectionAbiValueKind.GenericParameter) {
        "Closed WinMD array '${binding.typeName}' still contains a generic element parameter."
    }
    return WinRTProjectionCallSiteRecipe(
        kind = WinRTProjectionCallSiteRecipeKind.ARRAY,
        abiCarriers = listOf(
            WinRTProjectionCallSiteAbiCarrier.INT32,
            WinRTProjectionCallSiteAbiCarrier.ADDRESS,
        ),
        valueCarrier = WinRTProjectionCallSiteAbiCarrier.ADDRESS,
        nullable = isNullableProjectedType(binding),
        children = listOf(buildStorageRecipe(element)),
        typeSignature = callSiteTypeSignature(binding),
    )
}

private fun KotlinProjectionRenderer.projectedTypeRecipe(
    binding: KotlinProjectionAbiTypeBinding,
): WinRTProjectionCallSiteRecipe =
    binding.closedGenericProjectionHelperClassName(supportOwnerIdentity)?.let { owner ->
        projectedOwnerRecipe(binding, owner = owner, fromAbi = "wrap")
    } ?: projectedMetadataRecipe(binding, fromAbi = "wrap")

private fun KotlinProjectionRenderer.projectedMetadataRecipe(
    binding: KotlinProjectionAbiTypeBinding,
    fromAbi: String,
    createMarshaler: String = "",
): WinRTProjectionCallSiteRecipe {
    val owner = projectedClassName(binding)?.nestedClass("Metadata")
        ?: error("WinMD projection '${binding.typeName}' has no static Metadata owner.")
    return projectedOwnerRecipe(binding, owner, fromAbi, createMarshaler)
}

private fun KotlinProjectionRenderer.projectedOwnerRecipe(
    binding: KotlinProjectionAbiTypeBinding,
    owner: ClassName,
    fromAbi: String,
    createMarshaler: String = "",
): WinRTProjectionCallSiteRecipe {
    return projectionRecipe(
        binding = binding,
        child = comReferenceRecipe(binding, WinRTProjectionCallSiteReferenceAccess.PROJECTED_OBJECT),
        callables = WinRTProjectionCallSiteCallables(
            ownerFqName = owner.canonicalName,
            fromAbi = fromAbi,
            createMarshaler = createMarshaler,
            carrierProperty = if (createMarshaler.isEmpty()) "" else "abi",
        ),
    )
}

private fun KotlinProjectionRenderer.mappedProjectionRecipe(
    binding: KotlinProjectionAbiTypeBinding,
    adapter: KotlinProjectionMappedCallSiteAdapter,
): WinRTProjectionCallSiteRecipe {
    val owner = if (adapter.usesClosedGenericHelper) {
        binding.closedGenericProjectionHelperClassName(supportOwnerIdentity)
            ?: error("Closed mapped projection '${binding.typeName}' has no metadata-composed helper.")
    } else {
        adapter.runtimeProjectionClassName
            ?: error("Mapped projection '${binding.typeName}' has no static call-site owner.")
    }
    return projectionRecipe(
        binding = binding,
        child = comReferenceRecipe(binding, WinRTProjectionCallSiteReferenceAccess.PROJECTED_OBJECT),
        callables = WinRTProjectionCallSiteCallables(
            ownerFqName = owner.canonicalName,
            fromAbi = adapter.fromAbiFunctionName,
            toAbi = adapter.toAbiFunctionName,
            createMarshaler = adapter.createMarshalerFunctionName.takeIf {
                adapter.inputFactoryReturnType == null
            }.orEmpty(),
            carrierProperty = adapter.createMarshalerFunctionName.takeIf {
                adapter.inputFactoryReturnType == null
            }?.let { "abi" }.orEmpty(),
            disposeAbi = if (adapter.usesClosedGenericHelper) "disposeAbi" else "",
        ),
    )
}

internal fun mappedCallSiteType(
    binding: KotlinProjectionAbiTypeBinding,
): KotlinProjectionMappedType? =
    sequenceOf(binding.resolvedTypeName, binding.typeName)
        .map { typeName -> typeName.substringBefore('<').removeSuffix("?") }
        .distinct()
        .mapNotNull(::mappedTypeByAbiName)
        .firstOrNull { mappedType -> mappedType.abiValueKind == binding.kind }

internal fun KotlinProjectionAbiTypeBinding.explicitCallSiteAbiTypeName(): String =
    closedCallSiteAbiTypeName().takeIf { hasExplicitCallSiteAbiIdentity() }.orEmpty()

internal fun KotlinProjectionAbiTypeBinding.callSiteAbiMetadataName(projectedType: TypeName): String =
    explicitCallSiteAbiTypeName().ifEmpty(projectedType::toString)

internal fun KotlinProjectionAbiTypeBinding.closedCallSiteAbiTypeName(): String {
    val rootName = mappedCallSiteType(this)?.abiQualifiedName
        ?: resolvedTypeName.substringBefore('<').removeSuffix("?")
    if (typeArguments.isEmpty()) return rootName
    return typeArguments.joinToString(separator = ",", prefix = "$rootName<", postfix = ">") { argument ->
        argument.closedCallSiteAbiTypeName()
    }
}

internal fun KotlinProjectionAbiTypeBinding.hasKnownInspectableOutputInterface(): Boolean =
    kind == KotlinProjectionAbiValueKind.InspectableReference &&
        sourceTypeKind == WinRTTypeKind.RuntimeClass && interfaceId != null

private fun KotlinProjectionAbiTypeBinding.hasExplicitCallSiteAbiIdentity(): Boolean =
    hasKnownInspectableOutputInterface() || mappedCallSiteType(this) != null || typeArguments.any { argument ->
        argument.hasExplicitCallSiteAbiIdentity()
    }

private fun mappedCallSiteAdapter(
    binding: KotlinProjectionAbiTypeBinding,
): KotlinProjectionMappedCallSiteAdapter? =
    mappedCallSiteType(binding)?.callSiteAdapter

private fun KotlinProjectionRenderer.projectionRecipe(
    binding: KotlinProjectionAbiTypeBinding,
    child: WinRTProjectionCallSiteRecipe,
    callables: WinRTProjectionCallSiteCallables,
): WinRTProjectionCallSiteRecipe =
    WinRTProjectionCallSiteRecipe(
        kind = WinRTProjectionCallSiteRecipeKind.PROJECTION,
        abiCarriers = child.abiCarriers,
        valueCarrier = child.valueCarrier,
        nullable = isNullableProjectedType(binding),
        callables = callables,
        children = listOf(child),
        typeSignature = callSiteTypeSignature(binding),
    )

internal fun KotlinProjectionRenderer.buildProjectionOutputCodec(
    binding: KotlinProjectionAbiTypeBinding,
    recipe: WinRTProjectionCallSiteRecipe,
): KotlinProjectionCallSiteOutputCodec {
    require(recipe.children.single().kind == WinRTProjectionCallSiteRecipeKind.COM_REFERENCE) {
        "Projection '${recipe.typeSignature}' must compose one COM-reference ABI child."
    }
    val returnType = resolveValueTypeName(binding)
    val consumesOwnedAbi = projectionOutputCodecConsumesOwnedAbi(binding)
    return KotlinProjectionCallSiteOutputCodec(
        abiTypeName = binding.callSiteAbiMetadataName(returnType),
        parameterType = RAW_ADDRESS_CLASS_NAME,
        returnType = returnType,
        renderedBody = lazy(LazyThreadSafetyMode.NONE) {
            renderProjectionOutputCodecBody(binding, recipe, returnType, owned = true)
        },
        consumesOwnedAbi = consumesOwnedAbi,
        scalarReferenceBody = referenceScalarValueReadCode(binding, CodeBlock.of("__bits"))?.let {
            CodeBlock.of("return %L\n", it)
        },
    )
}

/** Event parameters borrow their references. Select only adapters with an explicit borrowed reader. */
internal fun KotlinProjectionRenderer.borrowedParameterRecipe(
    binding: KotlinProjectionAbiTypeBinding,
): KotlinProjectionCallSiteRecipePlan? {
    val recipe = buildStorageRecipe(binding)
    if (recipe.abiCarriers.size != 1) return null
    when (recipe.kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE, WinRTProjectionCallSiteRecipeKind.ENUM ->
            return KotlinProjectionCallSiteRecipePlan(recipe, outputCodecs = emptyMap())
        WinRTProjectionCallSiteRecipeKind.PROJECTION -> if (isDirectMetadataProjection(binding, recipe)) {
            return KotlinProjectionCallSiteRecipePlan(recipe, outputCodecs = emptyMap())
        }
        else -> return null
    }
    val adapter = mappedCallSiteAdapter(binding)
    val type = resolveValueTypeName(binding)
    val body = when {
        customObjectAbi(binding) != null -> renderProjectionOutputCodecBody(binding, recipe, type, owned = false)
        adapter == null -> return null
        isSupportedCollectionReturn(binding) -> {
            val read = collectionProjectionCall(binding, "fromBorrowedAbi", CodeBlock.of("__abi"), hoistMetadata = true)
                ?: return null
            renderProjectionExpressionResult(binding, read)
        }
        adapter.outputUsesAsyncExpression ||
            (!adapter.usesClosedGenericHelper && !adapter.outputConsumesAbi &&
                adapter.outputFromAbiFunctionName != adapter.fromAbiFunctionName) ->
            renderMappedProjectionOutputCodec(binding, recipe, type, adapter, owned = false)
        else -> return null
    }
    val codec = KotlinProjectionCallSiteOutputCodec(
        abiTypeName = binding.callSiteAbiMetadataName(type),
        parameterType = RAW_ADDRESS_CLASS_NAME,
        returnType = type,
        renderedBody = lazyOf(body),
        consumesOwnedAbi = false,
        role = WinRTProjectionCallSiteAbiCodecRole.FROM_BORROWED_ABI,
    )
    return KotlinProjectionCallSiteRecipePlan(recipe, outputCodecs = mapOf(recipe to codec))
}

// An ABI handle identifies a mapped Kotlin object independently of the direction
// of the call. Call-site planning keeps only the metadata that reaches a codec.
internal fun KotlinProjectionRenderer.customObjectType(abi: KotlinProjectionCustomObjectAbi): CodeBlock =
    hoistModuleMetadata(
        "mapped-object|${abi.typeHandleName}|${abi.interfaceId}",
        WINRT_TYPE_HANDLE_CLASS_NAME,
        CodeBlock.of(
            "%T(%S, %T(%S))", WINRT_TYPE_HANDLE_CLASS_NAME, abi.typeHandleName, GUID_CLASS_NAME, abi.interfaceId.toString(),
        ),
    )

internal fun KotlinProjectionRenderer.customObjectRead(
    abi: KotlinProjectionCustomObjectAbi,
    pointer: CodeBlock,
    projectedType: TypeName,
    owned: Boolean,
): CodeBlock = CodeBlock.of(
    "%T.%L(%L, %L, %T::class)",
    WINRT_SYSTEM_PROJECTION_MARSHALERS_CLASS_NAME,
    if (owned) "objectFromOwnedAbi" else abi.fromAbiFunctionName,
    pointer,
    customObjectType(abi),
    projectedType.copy(nullable = false),
)

internal fun KotlinProjectionRenderer.detachCustomObject(abi: KotlinProjectionCustomObjectAbi, value: CodeBlock): CodeBlock =
    CodeBlock.of(
        "%T.detachCCWForObject(%L, %L.interfaceId)",
        COM_WRAPPERS_SUPPORT_CLASS_NAME, value, retainProjectionMetadata(customObjectType(abi)),
    )

private fun KotlinProjectionRenderer.projectionOutputCodecConsumesOwnedAbi(
    binding: KotlinProjectionAbiTypeBinding,
): Boolean {
    val adapter = mappedCallSiteAdapter(binding) ?: return true
    if (adapter.usesClosedGenericHelper ||
        adapter.outputUsesAsyncExpression ||
        adapter.outputConsumesAbi ||
        adapter.outputFromAbiFunctionName != adapter.fromAbiFunctionName
    ) {
        return true
    }
    // Object input/callback decoding remains borrowed, while the output adapter above selects
    // WinRTObjectMarshaller.fromOwnedAbi for ABI-owned System.Object results.
    return binding.kind != KotlinProjectionAbiValueKind.Object
}

private fun KotlinProjectionRenderer.renderProjectionOutputCodecBody(
    binding: KotlinProjectionAbiTypeBinding,
    recipe: WinRTProjectionCallSiteRecipe,
    returnType: TypeName,
    owned: Boolean,
): CodeBlock {
    customObjectAbi(binding)?.let { customAbi ->
        val read = customObjectRead(customAbi, CodeBlock.of("__abi"), returnType, owned)
        return CodeBlock.builder()
            .add("%L", projectionNullGuard(binding))
            .add("return %L ?: error(%S)\n", read, "WINRT_E_NULL_ABI_PROJECTED_RETURN")
            .build()
    }
    mappedCallSiteAdapter(binding)?.let { adapter ->
        return renderMappedProjectionOutputCodec(binding, recipe, returnType, adapter, owned)
    }
    return when (binding.kind) {
        KotlinProjectionAbiValueKind.ProjectedInterface ->
            renderProjectedReferenceOutputCodec(binding, recipe, inspectable = false)
        KotlinProjectionAbiValueKind.ProjectedRuntimeClass ->
            renderProjectedReferenceOutputCodec(binding, recipe, inspectable = true)
        KotlinProjectionAbiValueKind.Delegate -> {
            renderProjectionExpressionResult(
                binding,
                delegateFromOwnedAbiCode(binding, CodeBlock.of("__abi")),
            )
        }
        else -> error("ABI recipe '${recipe.typeSignature}' unexpectedly classified ${binding.kind} as a projection.")
    }
}

private fun KotlinProjectionRenderer.referenceScalarReadCode(
    element: KotlinProjectionAbiTypeBinding,
    bits: CodeBlock,
): CodeBlock? {
    if (element.kind == KotlinProjectionAbiValueKind.Enum) {
        val kind = element.enumUnderlyingType?.valueKind() ?: return null
        val type = resolvedReturnClassName(element) ?: return null
        val value = nativeScalarValueReadCode(kind, bits, fromResultWord = true) ?: return null
        return CodeBlock.of("%T.Metadata.fromAbi(%L)", type, value)
    }
    if (element.kind == KotlinProjectionAbiValueKind.Struct) {
        val abi = customStructAbi(element) ?: return packedStructReferenceReadCode(element, bits)
        val decode = abi.fromAbiCarrierFunctionName ?: return null
        if (abi.disposeAbiFunctionName != null || abi.sizeBytes !in 1L..8L || (abi.alignmentBytes ?: 1) > 8) return null
        val carrier = abi.abiArgumentKind?.scalarWordReadCode(bits) ?: return null
        return CodeBlock.of("%T.%L(%L)", abi.helperTypeName, decode, carrier)
    }
    return nativeScalarValueReadCode(element.kind, bits, fromResultWord = true)
}

private fun KotlinProjectionRenderer.packedStructReferenceReadCode(
    element: KotlinProjectionAbiTypeBinding,
    bits: CodeBlock,
): CodeBlock? {
    if (!element.packedStructWord) return null
    val type = resolvedReturnClassName(element) ?: return null
    // Keep the companion's boxing registration when materializing the value. Constructor
    // arguments follow the metadata declaration order, independently of their ABI offsets.
    val result = CodeBlock.builder().add("%T.Metadata.run { %T(", type, type)
    element.structFieldBindings.forEachIndexed { index, field ->
        val offset = element.structFieldOffsets[index]
        val fieldBits = if (offset == 0) bits else CodeBlock.of("(%L ushr %L)", bits, offset * Byte.SIZE_BITS)
        val value = nativeScalarValueReadCode(field.kind, fieldBits, fromResultWord = true) ?: return null
        if (index > 0) result.add(", ")
        result.add("%L", value)
    }
    return result.add(") }").build()
}

private fun KotlinProjectionRenderer.referenceScalarValueReadCode(
    binding: KotlinProjectionAbiTypeBinding,
    bits: CodeBlock,
): CodeBlock? {
    if (binding.kind != KotlinProjectionAbiValueKind.Reference) return null
    val element = binding.typeArguments.singleOrNull() ?: return null
    return referenceScalarReadCode(element, bits)
}

/** C++/WinRT IReference<T>::Value uses the declared value layout without dynamic type discovery. */
internal fun KotlinProjectionRenderer.typedReferenceReadbackExpression(
    binding: KotlinProjectionAbiTypeBinding,
    pointer: CodeBlock,
): CodeBlock? = scalarReferenceReadbackExpression(binding, pointer, owned = false)
    ?: storedReferenceReadbackExpression(binding, pointer)

private fun KotlinProjectionRenderer.scalarReferenceReadbackExpression(
    binding: KotlinProjectionAbiTypeBinding,
    pointer: CodeBlock,
    owned: Boolean,
): CodeBlock? {
    val scalar = referenceScalarValueReadCode(binding, CodeBlock.of("__bits")) ?: return null
    return CodeBlock.of(
        "%T.%L(%L) { __bits -> %L }", WINRT_REFERENCE_PROJECTION_CLASS_NAME,
        if (owned) "fromOwnedScalarAbi" else "fromScalarAbi", pointer, scalar,
    )
}

private fun KotlinProjectionRenderer.storedReferenceReadbackExpression(
    binding: KotlinProjectionAbiTypeBinding,
    pointer: CodeBlock,
): CodeBlock? {
    if (binding.kind != KotlinProjectionAbiValueKind.Reference) return null
    val element = binding.typeArguments.singleOrNull() ?: return null
    // Nullable projections also accept externally supplied declarations whose ABI
    // layout has not been resolved. Keep their registered adapter path until the
    // metadata pipeline can provide the same layout required by storage recipes.
    if (element.kind == KotlinProjectionAbiValueKind.Struct && customStructAbi(element) == null &&
        (element.abiSize == null || element.abiAlignment == null)
    ) return null
    val resultOut = CodeBlock.of("__valueOut")
    val read = nativeValueReadCode(element, resultOut) ?: return null
    val size = nativeValueSizeExpression(element) ?: return null
    val storage = buildStorageRecipe(element)
    // Primitive ABI values have their natural alignment. Struct and GUID recipes
    // carry their declared alignment, which may differ from the total size.
    val alignment = storage.alignmentBytes.takeIf { it > 0 }?.let { CodeBlock.of("%LL", it) } ?: size
    val callables = storage.callables
    return CodeBlock.builder()
        .add("%T.fromAbi<%T>(\n", WINRT_REFERENCE_PROJECTION_CLASS_NAME, resolveValueTypeName(element))
        .indent()
        .add("pointer = %L,\n", pointer)
        .add("sizeBytes = %L,\n", size)
        .add("alignmentBytes = %L,\n", alignment)
        .add("readValue = { __valueOut -> %L },\n", read)
        .apply {
            callables?.disposeAbi?.takeIf(String::isNotBlank)?.let { dispose ->
                add("disposeValue = { __valueOut -> %T.%L(__valueOut) },\n", ClassName.bestGuess(callables.ownerFqName), dispose)
            }
        }
        .unindent()
        .add(")")
        .build()
}

private fun KotlinProjectionRenderer.renderMappedProjectionOutputCodec(
    binding: KotlinProjectionAbiTypeBinding,
    recipe: WinRTProjectionCallSiteRecipe,
    returnType: TypeName,
    adapter: KotlinProjectionMappedCallSiteAdapter,
    owned: Boolean,
): CodeBlock {
    if (adapter.outputUsesAsyncExpression) {
        val expression = asyncReferenceExpression(binding, CodeBlock.of("__abi"), ownsAbi = owned)
            ?: error("Closed async projection '${binding.typeName}' has no direct ABI expression.")
        return CodeBlock.builder()
            .add("%L", projectionNullGuard(binding))
            .add("return %L\n", expression)
            .build()
    }

    val callables = requireNotNull(recipe.callables)
    val owner = ClassName.bestGuess(callables.ownerFqName)
    if (adapter.usesClosedGenericHelper) {
        require(callables.fromAbi.isNotBlank() && callables.disposeAbi.isNotBlank()) {
            "Closed mapped projection '${binding.typeName}' requires consuming projection callables."
        }
        return CodeBlock.builder()
            .add("%L", projectionNullGuard(binding))
            .add("return try {\n")
            .indent()
            .add("%T.%L(__abi)\n", owner, callables.fromAbi)
            .unindent()
            .add("} finally {\n")
            .indent()
            .add("%T.%L(__abi)\n", owner, callables.disposeAbi)
            .unindent()
            .add("}\n")
            .build()
    }

    if (owned && adapter.outputConsumesAbi) {
        val pointer = CodeBlock.of("__abi")
        scalarReferenceReadbackExpression(binding, pointer, owned = true)?.let {
            return CodeBlock.of("return %L\n", it)
        }
        val expression = storedReferenceReadbackExpression(binding, pointer) ?: run {
            val interfaceId = referenceInterfaceIdCode(binding, hoistMetadata = true)
                ?: error("Closed mapped projection '${binding.typeName}' has no parameterized IID.")
            CodeBlock.of("%T.%L(__abi, %L) as %T", owner, adapter.outputFromAbiFunctionName, interfaceId, returnType)
        }
        return CodeBlock.builder()
            .add("return try {\n")
            .indent()
            .add("%L\n", expression)
            .unindent()
            .add("} finally {\n")
            .indent()
            .add(
                "if (!%T.isNull(__abi)) %T.releaseRaw(__abi)\n",
                PLATFORM_ABI_CLASS_NAME,
                WINRT_PLATFORM_API_CLASS_NAME,
            )
            .unindent()
            .add("}\n")
            .build()
    }

    require(binding.typeArguments.size == adapter.inputTypeArgumentAdapterCount) {
        "Mapped WinMD output '${binding.typeName}' expected ${adapter.inputTypeArgumentAdapterCount} closed adapters."
    }
    if (binding.kind == KotlinProjectionAbiValueKind.MappedVectorView && modulePlatformAbiCalls?.sharesTypedInputs == true) {
        val reader = requireNotNull(hoistedVectorViewReader(binding))
        return renderProjectionExpressionResult(binding, CodeBlock.of("%L.fromAbi(__abi)", reader))
    }
    val arguments = if (binding.kind == KotlinProjectionAbiValueKind.MappedVector) {
        mutableListOf(
            mutableListProjectionDescriptorCode(binding, hoistMetadata = true)
                ?: error("Mapped WinMD output '${binding.typeName}' has no closed vector descriptor."),
        )
    } else {
        binding.typeArguments.map { argument ->
            collectionReferenceAdapterCode(argument, hoistMetadata = true)
                ?: error("Mapped WinMD output '${binding.typeName}' has an unbound argument adapter.")
        }.toMutableList()
    }
    val mapResult = binding.kind == KotlinProjectionAbiValueKind.MappedMapView || binding.kind == KotlinProjectionAbiValueKind.MappedMap
    if (mapResult || binding.kind == KotlinProjectionAbiValueKind.MappedVectorView) {
        val viewId = if (mapResult) null else closedVectorViewInterfaceId(binding.typeArguments.single())
        arguments += viewId ?: collectionInterfaceIdCode(binding, hoistMetadata = true)
            ?: error("Mapped WinMD output '${binding.typeName}' has no collection IID.")
        if (modulePlatformAbiCalls?.sharesTypedInputs == true) {
            val reader = hoistModuleMetadata(
                identity = binding.moduleMetadataIdentity("owned-map-result-reader"),
                type = WINRT_CLOSED_COLLECTION_READER_CLASS_NAME.parameterizedBy(returnType.copy(nullable = false)),
                initializer = CodeBlock.builder().add("%T.ownedReader(", owner).apply {
                    val readerArguments = arguments + closedMapIterationArguments(binding)
                    readerArguments.forEachIndexed { index, argument ->
                        if (index > 0) add(", ")
                        add("%L", argument)
                    }
                }.add(")").build(),
                deferredInitialization = true,
            )
            return renderProjectionExpressionResult(binding, CodeBlock.of("%L.fromAbi(__abi)", reader))
        }
    }
    val expression = CodeBlock.builder()
        .add("%T.%L(__abi", owner, if (owned) adapter.outputFromAbiFunctionName else adapter.fromAbiFunctionName)
        .apply { arguments.forEach { argument -> add(", %L", argument) } }
        .add(")")
        .build()
    return renderProjectionExpressionResult(binding, expression)
}

private fun KotlinProjectionRenderer.renderProjectedReferenceOutputCodec(
    binding: KotlinProjectionAbiTypeBinding,
    recipe: WinRTProjectionCallSiteRecipe,
    inspectable: Boolean,
): CodeBlock {
    val callables = requireNotNull(recipe.callables)
    val owner = ClassName.bestGuess(callables.ownerFqName)
    return CodeBlock.builder()
        .add("%L", projectionNullGuard(binding))
        .add("val __reference = %T(__abi.asRawComPtr())\n", IUNKNOWN_REFERENCE_CLASS_NAME)
        .apply {
            if (inspectable) {
                add("val __inspectable = try {\n")
                indent()
                add("__reference.asInspectable()\n")
                unindent()
                add("} finally {\n")
                indent()
                add("__reference.close()\n")
                unindent()
                add("}\n")
                add("return %T.%L(__inspectable)\n", owner, callables.fromAbi)
            } else {
                add("return %T.%L(__reference)\n", owner, callables.fromAbi)
            }
        }
        .build()
}

private fun KotlinProjectionRenderer.renderProjectionExpressionResult(
    binding: KotlinProjectionAbiTypeBinding,
    expression: CodeBlock,
): CodeBlock = if (isNullableProjectedType(binding)) {
    CodeBlock.of("return %L\n", expression)
} else {
    CodeBlock.of("return %L ?: error(%S)\n", expression, "WINRT_E_NULL_ABI_RETURN")
}

private fun KotlinProjectionRenderer.projectionNullGuard(binding: KotlinProjectionAbiTypeBinding): CodeBlock =
    if (isNullableProjectedType(binding)) {
        CodeBlock.of("if (%T.isNull(__abi)) return null\n", PLATFORM_ABI_CLASS_NAME)
    } else {
        CodeBlock.of("if (%T.isNull(__abi)) error(%S)\n", PLATFORM_ABI_CLASS_NAME, "WINRT_E_NULL_ABI_RETURN")
    }

internal fun KotlinProjectionRenderer.projectedClassName(binding: KotlinProjectionAbiTypeBinding): ClassName? {
    val resolved = runCatching { resolveTypeName(binding.typeName.substringBefore('?')) }.getOrNull()
        ?: runCatching { resolveTypeName(binding.resolvedTypeName.substringBefore('?')) }.getOrNull()
    return when (resolved) {
        is ClassName -> resolved
        is ParameterizedTypeName -> resolved.rawType
        else -> null
    }
}

private fun KotlinProjectionComArgumentKind.callSiteCarrier(): WinRTProjectionCallSiteAbiCarrier =
    when (this) {
        KotlinProjectionComArgumentKind.Pointer -> WinRTProjectionCallSiteAbiCarrier.ADDRESS
        KotlinProjectionComArgumentKind.Int8 -> WinRTProjectionCallSiteAbiCarrier.INT8
        KotlinProjectionComArgumentKind.Int16 -> WinRTProjectionCallSiteAbiCarrier.INT16
        KotlinProjectionComArgumentKind.Int32 -> WinRTProjectionCallSiteAbiCarrier.INT32
        KotlinProjectionComArgumentKind.Int64 -> WinRTProjectionCallSiteAbiCarrier.INT64
        KotlinProjectionComArgumentKind.Float -> WinRTProjectionCallSiteAbiCarrier.FLOAT32
        KotlinProjectionComArgumentKind.Double -> WinRTProjectionCallSiteAbiCarrier.FLOAT64
    }

private fun KotlinProjectionComArgumentKind.storageAlignment(): Int =
    when (this) {
        KotlinProjectionComArgumentKind.Int8 -> 1
        KotlinProjectionComArgumentKind.Int16 -> 2
        KotlinProjectionComArgumentKind.Int32,
        KotlinProjectionComArgumentKind.Float -> 4
        KotlinProjectionComArgumentKind.Pointer,
        KotlinProjectionComArgumentKind.Int64,
        KotlinProjectionComArgumentKind.Double -> 8
    }

private fun WinRTIntegralType.callSiteCarrier(): WinRTProjectionCallSiteAbiCarrier =
    when (this) {
        WinRTIntegralType.Int8,
        WinRTIntegralType.UInt8 -> WinRTProjectionCallSiteAbiCarrier.INT8
        WinRTIntegralType.Int16,
        WinRTIntegralType.UInt16 -> WinRTProjectionCallSiteAbiCarrier.INT16
        WinRTIntegralType.Int32,
        WinRTIntegralType.UInt32 -> WinRTProjectionCallSiteAbiCarrier.INT32
        WinRTIntegralType.Int64,
        WinRTIntegralType.UInt64 -> WinRTProjectionCallSiteAbiCarrier.INT64
    }

private fun WinRTIntegralType.valueKind(): KotlinProjectionAbiValueKind =
    when (this) {
        WinRTIntegralType.Int8 -> KotlinProjectionAbiValueKind.Int8
        WinRTIntegralType.UInt8 -> KotlinProjectionAbiValueKind.UInt8
        WinRTIntegralType.Int16 -> KotlinProjectionAbiValueKind.Int16
        WinRTIntegralType.UInt16 -> KotlinProjectionAbiValueKind.UInt16
        WinRTIntegralType.Int32 -> KotlinProjectionAbiValueKind.Int32
        WinRTIntegralType.UInt32 -> KotlinProjectionAbiValueKind.UInt32
        WinRTIntegralType.Int64 -> KotlinProjectionAbiValueKind.Int64
        WinRTIntegralType.UInt64 -> KotlinProjectionAbiValueKind.UInt64
    }

private fun WinRTIntegralType.callSiteValueTransform(): WinRTProjectionCallSiteValueTransform =
    when (this) {
        WinRTIntegralType.UInt8,
        WinRTIntegralType.UInt16,
        WinRTIntegralType.UInt32,
        WinRTIntegralType.UInt64 -> WinRTProjectionCallSiteValueTransform.UNSIGNED
        WinRTIntegralType.Int8,
        WinRTIntegralType.Int16,
        WinRTIntegralType.Int32,
        WinRTIntegralType.Int64 -> WinRTProjectionCallSiteValueTransform.IDENTITY
    }

private fun KotlinProjectionRenderer.callSiteTypeSignature(binding: KotlinProjectionAbiTypeBinding): String =
    binding.fixedTypeSignature() ?: binding.detailedTypeSignature(resolveValueTypeName(binding).toString())

private fun KotlinProjectionRenderer.isNullableProjectedType(binding: KotlinProjectionAbiTypeBinding): Boolean =
    resolveValueTypeName(binding).isNullable

internal fun KotlinProjectionAbiTypeBinding.canonicalCallSiteTypeSignature(): String =
    fixedTypeSignature() ?: detailedTypeSignature(typeName.removeSuffix("?") + if (isNullableAbiTypeName) "?" else "")

// Resolve KotlinPoet names only for shapes whose canonical identity actually uses them.
private fun KotlinProjectionAbiTypeBinding.fixedTypeSignature(): String? = when {
    hasKnownInspectableOutputInterface() -> "InspectableReference(${closedCallSiteAbiTypeName()}|default-interface)"
    kind in CANONICAL_RECIPE_SIGNATURE_KINDS -> kind.name
    else -> null
}

private fun KotlinProjectionAbiTypeBinding.detailedTypeSignature(projectedTypeName: String): String {
    return buildString {
        append(kind.name)
        append('(')
        append(projectedTypeName)
        append('|')
        append(resolvedTypeName)
        append('|')
        append(sourceTypeKind?.name ?: "-")
        append('|')
        append(abiSize ?: 0)
        append(':')
        append(abiAlignment ?: 0)
        append('|')
        append(interfaceId?.toString() ?: "-")
        append('|')
        append(enumUnderlyingType?.name ?: "-")
        typeArguments.forEach { argument ->
            append(';')
            append(argument.canonicalCallSiteTypeSignature())
        }
        if (packedStructWord) append(";packed")
        if (structFieldBindings.isNotEmpty()) {
            append(";fields[")
            structFieldBindings.forEachIndexed { index, field ->
                if (index > 0) append(',')
                append(field.canonicalCallSiteTypeSignature())
                structFieldOffsets.getOrNull(index)?.let { offset -> append('@').append(offset) }
            }
            append(']')
        }
        append(')')
    }
}

private val CANONICAL_RECIPE_SIGNATURE_KINDS =
    setOf(
        KotlinProjectionAbiValueKind.String,
        KotlinProjectionAbiValueKind.Boolean,
        KotlinProjectionAbiValueKind.Int8,
        KotlinProjectionAbiValueKind.UInt8,
        KotlinProjectionAbiValueKind.Int16,
        KotlinProjectionAbiValueKind.UInt16,
        KotlinProjectionAbiValueKind.Int32,
        KotlinProjectionAbiValueKind.UInt32,
        KotlinProjectionAbiValueKind.Int64,
        KotlinProjectionAbiValueKind.UInt64,
        KotlinProjectionAbiValueKind.Float,
        KotlinProjectionAbiValueKind.Double,
        KotlinProjectionAbiValueKind.Char16,
        KotlinProjectionAbiValueKind.GuidValue,
        KotlinProjectionAbiValueKind.RawAddress,
        KotlinProjectionAbiValueKind.RawComPtr,
        KotlinProjectionAbiValueKind.UnknownReference,
        KotlinProjectionAbiValueKind.InspectableReference,
    )
