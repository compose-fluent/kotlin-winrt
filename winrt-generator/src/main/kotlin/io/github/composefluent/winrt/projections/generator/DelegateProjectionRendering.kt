package io.github.composefluent.winrt.projections.generator


import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.INT
import com.squareup.kotlinpoet.LONG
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
import com.squareup.kotlinpoet.asClassName

/** A concrete two-parameter event has its own nominal SAM and closed ABI factory.
 * Keep these overloads separate from the delegate's always-visible metadata. */
internal fun KotlinProjectionRenderer.eventArgumentExtensions(
    plan: KotlinTypeProjectionPlan,
    demand: NativeInstanceMemberDemand?,
): KotlinProjectionFile? {
    val shape = plan.delegateInvokeShape ?: return null
    if (shape.returnBinding.kind != KotlinProjectionAbiValueKind.Unit || shape.parameterBindings.size != 2 ||
        shape.parameterBindings.any { it.category != WinRTMetadataParameterCategory.In } ||
        !supportsProjectedDelegateObjectMarshaller(plan, shape)) return null
    val methods = listOf("subscribe", "asFlow", "awaitOnce").filter { demand?.usesExtension(plan.type.qualifiedName, it) != false }
    if (methods.isEmpty()) return null
    val runtime = "io.github.composefluent.winrt.runtime"
    val delegate = ClassName(plan.packageName, plan.type.name)
    val argument = delegateParameter(requireDelegateInvokeMethod(plan.type), 1)
    val file = FileSpec.builder(plan.packageName, "${plan.type.name}EventExtensions").addGeneratedProjectionSuppressions()
    for (method in methods) {
        file.addImport(runtime, method)
        file.addFunction(FunSpec.builder(method)
            .receiver(ClassName(runtime, "WinRTEvent").parameterizedBy(delegate))
            .apply {
                if (method == "subscribe") {
                    addParameter("handler", delegate)
                    returns(ClassName("kotlin", "AutoCloseable"))
                    addStatement("return subscribe<%T>(handler)", delegate)
                } else {
                    if (method == "awaitOnce") addModifiers(KModifier.SUSPEND).returns(argument)
                    else returns(ClassName("kotlinx.coroutines.flow", "Flow").parameterizedBy(argument))
                    addStatement("return %L·{ emit -> %T·{ _, args -> emit(args) } }", method, delegate)
                }
            }
            .build())
    }
    return file.build().projectionFile(renderContents = true)
}

internal fun KotlinProjectionRenderer.buildDelegate(plan: KotlinTypeProjectionPlan): TypeSpec {
    val invokeMethod = requireDelegateInvokeMethod(plan.type)
    val builder = TypeSpec.funInterfaceBuilder(plan.type.name)
    applyCommonTypeShape(builder, plan)
    val invokeShape = plan.delegateInvokeShape
    if (invokeShape != null && supportsProjectedDelegateObjectMarshaller(plan, invokeShape)) {
        builder.addSuperinterface(WINRT_PROJECTED_DELEGATE_CLASS_NAME)
        val useStaticInbound = supportsProjectedDelegateStaticInbound(plan, invokeShape)
        if (useStaticInbound) {
            builder.addAnnotation(
                AnnotationSpec.builder(ClassName("io.github.composefluent.winrt.runtime", "WinRTDelegateType"))
                    .addMember("adapterFunction = %S", "${plan.packageName}.${delegateSamAdapterFunctionName(plan)}")
                    .addMember("inlineAdapterFunction = %S", "${plan.packageName}.${delegateInlineSamAdapterFunctionName(plan)}")
                    .addMember("descriptorProperty = %S", "DESCRIPTOR")
                    .addMember("handleFactoryProperty = %S", "CCW_FACTORY")
                    .build(),
            )
        }
        builder.addFunction(
            FunSpec.builder("createWinRTDelegateHandle")
                .addModifiers(KModifier.OVERRIDE)
                .returns(ClassName("io.github.composefluent.winrt.runtime", "WinRTDelegateHandle"))
                .addCode(
                    if (useStaticInbound) {
                        CodeBlock.of(
                            """
                                return Metadata.CCW_FACTORY.create(this)
                                """.trimIndent() + "\n",
                        )
                    } else {
                        CodeBlock.of(
                            """
                                return %T.createDelegate(
                                    descriptor = Metadata.DESCRIPTOR,
                                ) { __args ->
                                    %L
                                }
                                """.trimIndent() + "\n",
                            WINRT_DELEGATE_BRIDGE_CLASS_NAME,
                            delegateCallbackInvocationCode(invokeShape),
                        )
                    },
                )
                .build(),
        )
    }
    builder.addFunction(
        FunSpec.builder("invoke")
            .addModifiers(KModifier.ABSTRACT, KModifier.OPERATOR)
            .addKdoc(kdoc(invokeMethod))
            .addAnnotations(declarationAnnotations(invokeMethod))
            .addParameters(
                invokeMethod.parameters.mapIndexed { index, parameter ->
                    parameter.projectedParameter(delegateParameter(invokeMethod, index), override = true).build()
                },
            )
            .returns(resolveValueTypeName(invokeMethod.returnTypeName))
            .build(),
    )
    if (invokeShape != null && invokeShape.isSupportedProjectedDelegateShape()) {
        val projectedType = plan.projectedSelfTypeName()
        val directInvoke = directDelegateInvokeBodyCode(invokeShape, "this.nativeObject")
        builder.addType(
            TypeSpec.companionObjectBuilder("Metadata")
                .addProperty(
                    PropertySpec.builder("TYPE_NAME", String::class)
                        .addModifiers(KModifier.CONST)
                        .initializer("%S", plan.type.qualifiedName)
                        .build(),
                )
                .addProperty(
                    PropertySpec.builder("DESCRIPTOR", WINRT_DELEGATE_DESCRIPTOR_CLASS_NAME)
                        .addAnnotation(PublishedApi::class)
                        .addModifiers(KModifier.INTERNAL)
                        .initializer("%L", delegateDescriptorCode(invokeShape, plan.type.qualifiedName))
                        .build(),
                )
                .apply {
                    if (supportsProjectedDelegateObjectMarshaller(plan, invokeShape) &&
                        supportsProjectedDelegateStaticInbound(plan, invokeShape)
                    ) {
                        addProperty(
                            PropertySpec.builder("CCW_FACTORY", ClassName("io.github.composefluent.winrt.runtime", "WinRTDelegateFactory"))
                                .addAnnotation(PublishedApi::class)
                                .addModifiers(KModifier.INTERNAL)
                                .initializer(
                                    "%T.prepareDelegateStatic(DESCRIPTOR, %M(::%L))",
                                    WINRT_DELEGATE_BRIDGE_CLASS_NAME,
                                    WINRT_PROJECTION_INBOUND_ENTRY_POINT_FUNCTION_NAME,
                                    delegateInboundCallSiteFunctionName(plan),
                                )
                                .build(),
                        )
                    }
                    if (plan.type.genericParameterCount == 0) {
                        addProperty(
                            PropertySpec.builder("TYPE_HANDLE", WINRT_TYPE_HANDLE_CLASS_NAME)
                                .addModifiers(KModifier.INTERNAL)
                                .initializer("%T(TYPE_NAME, DESCRIPTOR.interfaceId)", WINRT_TYPE_HANDLE_CLASS_NAME)
                                .build(),
                        )
                        addInitializerBlock(
                            CodeBlock.of(
                                "%T.registerDelegate(%T::class, DESCRIPTOR) { fromAbi(it) }\n",
                                WINRT_VALUE_BOXING_REGISTRATION_CLASS_NAME,
                                projectedType,
                            ),
                        )
                    }
                }
                .apply {
                    if (directInvoke != null && plan.type.genericParameterCount == 0 && invokeShape.hasTemporaryScalarResult()) {
                        addTemporaryDelegateInvocation(projectedType, resolveValueTypeName(invokeMethod.returnTypeName), invokeShape.returnBinding.kind)
                    }
                }
                .addProperty(renderDelegateRcwFactoryProperty(plan, projectedType, directInvoke != null, directInvoke != null && invokeShape.hasTemporaryScalarResult()))
                .addFunction(renderDelegateFromOwnedAbi(plan, projectedType, directInvoke != null))
                .apply {
                    if (directInvoke != null && plan.type.genericParameterCount == 0 && invokeShape.hasTemporaryScalarResult()) {
                        addType(renderScalarDelegateReference(projectedType, invokeMethod, directInvoke))
                    } else addFunction(renderDelegateRcwFactory(plan, projectedType, invokeMethod, invokeShape, directInvoke))
                }
                .build(),
        )
    }
    return builder.build()
}

/**
 * Emits the semantic half of a static delegate entry. The inbound compiler lowering replaces
 * the TODO body with a typed ABI thunk, so the generated delegate never needs a generic
 * List<Any?> compatibility callback for this narrow scalar shape.
 */
internal fun KotlinProjectionRenderer.renderDelegateInboundCallSite(
    plan: KotlinTypeProjectionPlan,
    invokeMethod: WinRTMethodDefinition,
    invokeShape: KotlinProjectionDelegateInvokeShape,
): FunSpec {
    val projectedType = plan.projectedSelfTypeName()
    val annotation = AnnotationSpec.builder(WINRT_PROJECTION_INBOUND_CALL_SITE_CLASS_NAME)
        .addMember(
            "returnAbiType = %S",
            resolveValueTypeName(invokeShape.returnBinding).toString(),
        )
        .build()
    val invocation = CodeBlock.builder()
        .add("target(")
        .apply {
            invokeMethod.parameters.forEachIndexed { index, parameter ->
                if (index > 0) add(", ")
                add("%N", parameter.name)
            }
        }
        .add(")")
        .build()
    return FunSpec.builder(delegateInboundCallSiteFunctionName(plan))
        .addModifiers(KModifier.PRIVATE)
        .addAnnotation(annotation)
        .addParameter("target", projectedType)
        .apply {
            invokeMethod.parameters.forEachIndexed { index, parameter ->
                val binding = invokeShape.parameterBindings[index]
                addParameter(
                    parameter.projectedParameter(delegateParameter(invokeMethod, index), override = true)
                        .addAnnotation(
                            AnnotationSpec.builder(WINRT_PROJECTION_PARAMETER_CLASS_NAME)
                                .addMember(
                                    "abiType = %S",
                                    resolveValueTypeName(binding.typeBinding).toString(),
                                )
                                .build(),
                        )
                        .build(),
                )
            }
        }
        .returns(resolveValueTypeName(invokeMethod.returnTypeName))
        .addCode(
            "return %L.also { TODO(%S) }\n",
            invocation,
            "Lowered while compiling the generated WinRT delegate CallSite",
        )
        .build()
}

// CsWinRT's CLR delegate owns its ComWrappers identity. Supply equivalent
// object storage in generated Kotlin SAM adapters; hand-written implementations
// retain the runtime's weak-key fallback. The nominal callback needs no type probe.
internal fun KotlinProjectionRenderer.renderDelegateSamAdapter(plan: KotlinTypeProjectionPlan): FunSpec {
    val invoke = requireDelegateInvokeMethod(plan.type)
    val delegateType = plan.projectedSelfTypeName()
    val implementation = TypeSpec.anonymousClassBuilder()
        .superclass(ClassName("io.github.composefluent.winrt.runtime", "WinRTManagedDelegate").parameterizedBy(delegateType))
        .addSuperclassConstructorParameter("__callback")
        .addSuperinterface(delegateType)
        .addProperty(delegateCcwFactoryProperty(delegateType))
        .addFunction(
            FunSpec.builder("equals")
                .addModifiers(KModifier.OVERRIDE)
                .addParameter("other", ANY.copy(nullable = true))
                .returns(Boolean::class)
                .addStatement("return hasSameDelegateCallback(other)")
                .build(),
        )
        .addFunction(
            FunSpec.builder("hashCode")
                .addModifiers(KModifier.OVERRIDE)
                .returns(Int::class)
                .addStatement("return managedDelegate.hashCode()")
                .build(),
        )
        .addFunction(
            FunSpec.builder("invoke")
                .addModifiers(KModifier.OVERRIDE)
                .addParameters(invoke.parameters.mapIndexed { i, p -> ParameterSpec.builder(p.name, delegateParameter(invoke, i)).build() })
                .returns(resolveValueTypeName(invoke.returnTypeName))
                .addCode("return managedDelegate(%L)\n", CodeBlock.builder().apply {
                    invoke.parameters.forEachIndexed { index, parameter ->
                        if (index > 0) add(", ")
                        add("%N", parameter.name)
                    }
                }.build())
                .build(),
        )
        .build()
    return FunSpec.builder(delegateSamAdapterFunctionName(plan))
        .addAnnotation(PublishedApi::class)
        .addModifiers(KModifier.INTERNAL)
        .addParameter("__callback", delegateType)
        .returns(delegateType)
        .addCode("return %L\n", implementation)
        .build()
}

private fun KotlinProjectionRenderer.delegateSamAdapterFunctionName(plan: KotlinTypeProjectionPlan): String =
    "adapt" + delegateInboundCallSiteFunctionName(plan).removePrefix("invoke")

// A lambda's captures and ComWrappers identity belong to the same managed
// object. Crossinline lets both Kotlin backends place captures in this class
// instead of constructing a SAM object and then a second identity adapter.
// Callable references keep the nominal adapter above for backend equality.
internal fun KotlinProjectionRenderer.renderDelegateInlineSamAdapter(plan: KotlinTypeProjectionPlan): FunSpec {
    val invoke = requireDelegateInvokeMethod(plan.type)
    val delegateType = plan.projectedSelfTypeName()
    val parameters = invoke.parameters.mapIndexed { i, p ->
        ParameterSpec.builder(p.name, delegateParameter(invoke, i)).build()
    }
    val resultType = resolveValueTypeName(invoke.returnTypeName)
    val implementation = TypeSpec.anonymousClassBuilder()
        .superclass(ClassName("io.github.composefluent.winrt.runtime", "WinRTManagedDelegateStorage"))
        .addSuperinterface(delegateType)
        .addProperty(delegateCcwFactoryProperty(delegateType))
        .addFunction(
            FunSpec.builder("invoke")
                .addModifiers(KModifier.OVERRIDE)
                .addParameters(parameters)
                .returns(resultType)
                .addCode("return __callback(%L)\n", CodeBlock.builder().apply {
                    parameters.forEachIndexed { index, parameter ->
                        if (index > 0) add(", ")
                        add("%N", parameter.name)
                    }
                }.build())
                .build(),
        )
        .build()
    return FunSpec.builder(delegateInlineSamAdapterFunctionName(plan))
        .addAnnotation(PublishedApi::class)
        .addModifiers(KModifier.INTERNAL, KModifier.INLINE)
        .addParameter(
            ParameterSpec.builder(
                "__callback",
                com.squareup.kotlinpoet.LambdaTypeName.get(parameters = parameters, returnType = resultType),
            ).addModifiers(KModifier.CROSSINLINE).build(),
        )
        .returns(delegateType)
        .addCode("return %L\n", implementation)
        .build()
}

private fun KotlinProjectionRenderer.delegateCcwFactoryProperty(delegateType: TypeName): PropertySpec =
    PropertySpec.builder("delegateCcwFactory", ClassName("io.github.composefluent.winrt.runtime", "WinRTDelegateFactory"))
        .addModifiers(KModifier.PROTECTED, KModifier.OVERRIDE)
        .getter(FunSpec.getterBuilder().addStatement("return %T.Metadata.CCW_FACTORY", delegateType).build())
        .build()

private fun KotlinProjectionRenderer.delegateInlineSamAdapterFunctionName(plan: KotlinTypeProjectionPlan): String =
    "inline" + delegateSamAdapterFunctionName(plan).replaceFirstChar(Char::uppercaseChar)

private fun KotlinProjectionRenderer.delegateInboundCallSiteFunctionName(plan: KotlinTypeProjectionPlan): String =
    "invokeWinRTDelegate_" + plan.type.qualifiedName
        .replace('.', '_')
        .replace('`', '_') + "_" +
        plan.type.qualifiedName.hashCode().toUInt().toString(16)

private fun KotlinProjectionRenderer.renderDelegateFromOwnedAbi(
    plan: KotlinTypeProjectionPlan,
    projectedType: TypeName,
    useObjectReference: Boolean,
): FunSpec =
    FunSpec.builder("fromAbi")
        .addModifiers(KModifier.INTERNAL)
        .apply {
            addTypeVariables(plan.type.projectedTypeVariables())
            addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
            if (plan.type.genericParameterCount > 0) {
                addParameter("interfaceId", GUID_CLASS_NAME)
            }
        }
        .returns(projectedType.copy(nullable = true))
        .addCode(
            CodeBlock.builder()
                .apply {
                    if (plan.type.genericParameterCount > 0) {
                        addStatement("val __typeHandle = %T(TYPE_NAME, interfaceId)", WINRT_TYPE_HANDLE_CLASS_NAME)
                    }
                }
                .add(
                    "return %T.%L(\n" +
                        "·pointer = pointer,\n" +
                        "·staticallyDeterminedType = %L,\n" +
                        "·factory = RCW_FACTORY,\n" +
                        ")",
                    COM_WRAPPERS_SUPPORT_CLASS_NAME,
                    when {
                        useObjectReference && plan.type.genericParameterCount == 0 -> "createRcwForOwnedDelegateResult"
                        useObjectReference -> "createRcwForOwnedObjectReference"
                        else -> "createRcwForOwnedComObject"
                    },
                    if (plan.type.genericParameterCount == 0) CodeBlock.of("TYPE_HANDLE") else CodeBlock.of("__typeHandle"),
                )
                .apply {
                    if (plan.type.genericParameterCount > 0) {
                        add(" as %T\n", projectedType.copy(nullable = true))
                    } else {
                        add("\n")
                    }
                }
                .build(),
        )
        .build()

private fun KotlinProjectionRenderer.renderDelegateRcwFactoryProperty(
    plan: KotlinTypeProjectionPlan,
    projectedType: TypeName,
    useObjectReference: Boolean,
    namedReference: Boolean,
): PropertySpec {
    if (useObjectReference && plan.type.genericParameterCount == 0) {
        val factoryType = Function1::class.asClassName().parameterizedBy(
            WINRT_OBJECT_REFERENCE_OWNER_CLASS_NAME.copy(nullable = true), WINRT_GENERATED_DELEGATE_REFERENCE_CLASS_NAME,
        )
        return PropertySpec.builder("RCW_FACTORY", factoryType)
            .addModifiers(KModifier.PRIVATE)
            .initializer(if (namedReference) "{ NativeReference(it) }" else "{ createRcw(it) }")
            .build()
    }
    val factoryReturnType = if (plan.type.genericParameterCount == 0) {
        projectedType
    } else {
        ClassName(plan.packageName, plan.type.name).parameterizedBy(
            List(plan.type.genericParameterCount) { ANY.copy(nullable = true) },
        )
    }
    val factoryType = Function2::class.asClassName().parameterizedBy(
        if (useObjectReference) WINRT_OBJECT_REFERENCE_OWNER_CLASS_NAME else IUNKNOWN_REFERENCE_CLASS_NAME,
        WINRT_TYPE_HANDLE_CLASS_NAME,
        factoryReturnType,
    )
    val initializer = if (plan.type.genericParameterCount == 0) {
        CodeBlock.of("{ reference, typeHandle -> createRcw(reference, typeHandle) }")
    } else {
        CodeBlock.of(
            "{ reference, typeHandle -> createRcw<%L>(reference, typeHandle) }",
            delegateErasedTypeVariables(plan),
        )
    }
    return PropertySpec.builder("RCW_FACTORY", factoryType)
        .addModifiers(KModifier.PRIVATE)
        .initializer(initializer)
        .build()
}

private fun KotlinProjectionRenderer.renderScalarDelegateReference(projectedType: TypeName, method: WinRTMethodDefinition, invoke: CodeBlock): TypeSpec =
    TypeSpec.classBuilder("NativeReference")
        .addModifiers(KModifier.PRIVATE)
        .primaryConstructor(FunSpec.constructorBuilder().addParameter("reference", WINRT_OBJECT_REFERENCE_OWNER_CLASS_NAME.copy(nullable = true)).build())
        .superclass(WINRT_GENERATED_DELEGATE_REFERENCE_CLASS_NAME)
        .addSuperclassConstructorParameter("reference")
        .addSuperinterface(projectedType)
        .addProperty(PropertySpec.builder("primaryTypeHandle", WINRT_TYPE_HANDLE_CLASS_NAME, KModifier.OVERRIDE)
            .getter(FunSpec.getterBuilder().addStatement("return TYPE_HANDLE").build()).build())
        .addFunction(FunSpec.builder("invoke").addModifiers(KModifier.OVERRIDE)
            .returns(resolveValueTypeName(method.returnTypeName)).addCode(invoke).build())
        .build()

private fun KotlinProjectionRenderer.renderDelegateRcwFactory(
    plan: KotlinTypeProjectionPlan,
    projectedType: TypeName,
    invokeMethod: WinRTMethodDefinition,
    invokeShape: KotlinProjectionDelegateInvokeShape,
    direct: CodeBlock?,
): FunSpec {
    // Like CsWinRT's delegate CreateObject callback, bind a statically known Invoke
    // directly to the incoming interface reference. Only dynamic Invoke uses a descriptor.
    val staticHandle = direct != null && plan.type.genericParameterCount == 0
    val baseReference = when {
        staticHandle -> CodeBlock.of("%T(reference)", WINRT_GENERATED_DELEGATE_REFERENCE_CLASS_NAME)
        direct != null -> CodeBlock.of("%T(reference, typeHandle)", WINRT_PROJECTED_OBJECT_REFERENCE_CLASS_NAME)
        else -> CodeBlock.of(
            "%T<%T>(%T.fromOwnedReference(reference, DESCRIPTOR), typeHandle)",
            WINRT_OBJECT_BASE_CLASS_NAME,
            WINRT_DELEGATE_REFERENCE_CLASS_NAME,
            WINRT_DELEGATE_REFERENCE_CLASS_NAME,
        )
    }
    return FunSpec.builder("createRcw")
        .addModifiers(KModifier.PRIVATE)
        .apply {
            addTypeVariables(plan.type.projectedTypeVariables())
        }
        .apply {
            if (staticHandle) {
                addParameter("reference", WINRT_OBJECT_REFERENCE_OWNER_CLASS_NAME.copy(nullable = true))
                returns(WINRT_GENERATED_DELEGATE_REFERENCE_CLASS_NAME)
            } else {
                addParameter("reference", if (direct != null) WINRT_OBJECT_REFERENCE_OWNER_CLASS_NAME else IUNKNOWN_REFERENCE_CLASS_NAME)
                addParameter("typeHandle", WINRT_TYPE_HANDLE_CLASS_NAME)
                returns(projectedType)
            }
        }
        .beginControlFlow("return object : %L, %T", baseReference, projectedType)
        .apply {
            if (staticHandle) addStatement("override val primaryTypeHandle: %T get() = TYPE_HANDLE", WINRT_TYPE_HANDLE_CLASS_NAME)
        }
        .beginControlFlow(
            "override fun invoke(%L): %T",
            invokeMethod.parameters.mapIndexed { i, p -> "${p.name}: ${delegateParameter(invokeMethod, i)}" }.joinToString(", "),
            resolveValueTypeName(invokeMethod.returnTypeName),
        )
        .addCode(direct ?: dynamicDelegateInvokeBodyCode(invokeShape))
        .addCode("\n")
        .endControlFlow()
        .endControlFlow()
        .build()
}

private fun KotlinProjectionRenderer.delegateErasedTypeVariables(plan: KotlinTypeProjectionPlan): CodeBlock =
    CodeBlock.builder()
        .apply {
            repeat(plan.type.genericParameterCount) { index ->
                if (index > 0) add(", ")
                add("%T", ANY.copy(nullable = true))
            }
        }
        .build()


internal fun KotlinProjectionRenderer.supportsProjectedDelegateObjectMarshaller(
    plan: KotlinTypeProjectionPlan,
    invokeShape: KotlinProjectionDelegateInvokeShape,
): Boolean =
    plan.type.genericParameterCount == 0 &&
        invokeShape.isSupportedProjectedDelegateShape() &&
        invokeShape.parameterBindings.all { binding -> supportsProjectedDelegateObjectMarshallerArgument(binding.typeBinding) }

/**
 * CsWinRT write_abi_delegate/write_managed_method_call emits a typed entry from the closed
 * signature. Scalar inputs and scalar/Unit results need no ownership codec: the existing inbound
 * lowering can pass them directly without runtime argument lists, boxing, or shape validation.
 * Resource-bearing and generic shapes retain the compatibility path until their inbound
 * ownership recipes are supported here.
 */
internal fun KotlinProjectionRenderer.supportsProjectedDelegateStaticInbound(
    plan: KotlinTypeProjectionPlan,
    invokeShape: KotlinProjectionDelegateInvokeShape,
): Boolean =
    supportsProjectedDelegateObjectMarshaller(plan, invokeShape) &&
        // Kotlin/Native staticCFunction supports at most 22 ABI parameters, including
        // this and the optional return address. Preserve the generic path above that limit.
        invokeShape.parameterBindings.size +
            (if (invokeShape.returnBinding.kind == KotlinProjectionAbiValueKind.Unit) 1 else 2) <= 22 &&
        invokeShape.parameterBindings.all { parameter ->
            parameter.category == WinRTMetadataParameterCategory.In &&
                parameter.typeBinding.kind in STATIC_INBOUND_SCALAR_KINDS
        } &&
        (invokeShape.returnBinding.kind == KotlinProjectionAbiValueKind.Unit ||
            invokeShape.returnBinding.kind in STATIC_INBOUND_SCALAR_KINDS)

internal val STATIC_INBOUND_SCALAR_KINDS = setOf(
    KotlinProjectionAbiValueKind.Boolean,
    KotlinProjectionAbiValueKind.Int8,
    KotlinProjectionAbiValueKind.UInt8,
    KotlinProjectionAbiValueKind.Int16,
    KotlinProjectionAbiValueKind.UInt16,
    KotlinProjectionAbiValueKind.Char16,
    KotlinProjectionAbiValueKind.Int32,
    KotlinProjectionAbiValueKind.UInt32,
    KotlinProjectionAbiValueKind.Int64,
    KotlinProjectionAbiValueKind.UInt64,
    KotlinProjectionAbiValueKind.Float,
    KotlinProjectionAbiValueKind.Double,
)

private fun KotlinProjectionRenderer.supportsProjectedDelegateObjectMarshallerArgument(
    typeBinding: KotlinProjectionAbiTypeBinding,
): Boolean =
    when (typeBinding.kind) {
        KotlinProjectionAbiValueKind.String,
        KotlinProjectionAbiValueKind.Boolean,
        KotlinProjectionAbiValueKind.Int8,
        KotlinProjectionAbiValueKind.UInt8,
        KotlinProjectionAbiValueKind.Int16,
        KotlinProjectionAbiValueKind.UInt16,
        KotlinProjectionAbiValueKind.Char16,
        KotlinProjectionAbiValueKind.Int32,
        KotlinProjectionAbiValueKind.UInt32,
        KotlinProjectionAbiValueKind.Int64,
        KotlinProjectionAbiValueKind.UInt64,
        KotlinProjectionAbiValueKind.Float,
        KotlinProjectionAbiValueKind.Double,
        KotlinProjectionAbiValueKind.GuidValue,
        KotlinProjectionAbiValueKind.Struct,
        KotlinProjectionAbiValueKind.Enum,
        KotlinProjectionAbiValueKind.Object,
        KotlinProjectionAbiValueKind.UnknownReference,
        KotlinProjectionAbiValueKind.InspectableReference,
        KotlinProjectionAbiValueKind.MappedAsyncAction,
        KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress,
        KotlinProjectionAbiValueKind.MappedAsyncOperation,
        KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress,
        KotlinProjectionAbiValueKind.MappedIterable,
        KotlinProjectionAbiValueKind.MappedVector,
        KotlinProjectionAbiValueKind.MappedMap,
        KotlinProjectionAbiValueKind.MappedVectorView,
        KotlinProjectionAbiValueKind.MappedMapView -> true
        KotlinProjectionAbiValueKind.GenericParameter -> true
        KotlinProjectionAbiValueKind.Array -> typeBinding.typeArguments.singleOrNull()?.kind == KotlinProjectionAbiValueKind.UInt8
        KotlinProjectionAbiValueKind.ProjectedInterface,
        KotlinProjectionAbiValueKind.ProjectedRuntimeClass -> true
        else -> false
    }

/** The private object is initialized only when a consumer lowers an immediate invocation. */
private fun TypeSpec.Builder.addTemporaryDelegateInvocation(
    projectedType: TypeName,
    returnType: TypeName,
    returnKind: KotlinProjectionAbiValueKind,
) {
    val result = requireNotNull(nativeScalarValueReadCode(returnKind, CodeBlock.of("TemporaryInvoke.invokeOwnedScalar(pointer, cached)"), fromResultWord = true))
    val invocation = ClassName("io.github.composefluent.winrt.runtime", "WinRTTemporaryDelegateInvocation")
    addType(TypeSpec.objectBuilder("TemporaryInvoke")
        .addModifiers(KModifier.PRIVATE)
        .superclass(invocation)
        .addSuperclassConstructorParameter("TYPE_HANDLE")
        .addSuperclassConstructorParameter("RCW_FACTORY")
        .addSuperclassConstructorParameter("reusable = true")
        .build())
    addFunction(FunSpec.builder("__winrtReadTemporaryDelegate")
        .addAnnotation(PublishedApi::class)
        .addModifiers(KModifier.INTERNAL)
        .addParameter("receiver", IWINRT_OBJECT_CLASS_NAME)
        .addParameter("slot", INT)
        .returns(LONG)
        .addStatement("return TemporaryInvoke.readOwnedPointer(receiver, slot)")
        .build())
    addFunction(FunSpec.builder("__winrtInvokeTemporary")
        .addAnnotation(PublishedApi::class)
        .addModifiers(KModifier.INTERNAL)
        .addParameter("pointer", LONG)
        .returns(returnType)
        .addStatement("val cached = TemporaryInvoke.cachedCandidate(pointer)")
        .beginControlFlow("if (cached is NativeReference && TemporaryInvoke.matchesOwnedPointer(pointer, cached))")
        .addStatement("return %L", result)
        .endControlFlow()
        .addStatement("return invokeTemporaryMiss(pointer, cached)")
        .build())
    addFunction(FunSpec.builder("invokeTemporaryMiss")
        .addModifiers(KModifier.PRIVATE)
        .addParameter("pointer", LONG)
        .addParameter("cached", ANY.copy(nullable = true))
        .returns(returnType)
        .addStatement(
            "return TemporaryInvoke.consumeScalarAfterLookup(pointer, cached, { bits -> %L }) { (it as %T)() }",
            requireNotNull(nativeScalarValueReadCode(returnKind, CodeBlock.of("bits"), fromResultWord = true)),
            projectedType,
        )
        .build())
}
