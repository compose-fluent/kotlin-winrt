package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTDirectInboundShapeDescriptor
import io.github.composefluent.winrt.metadata.WinRTDirectInboundShapeKind
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.semanticHelpers
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.UNIT

internal inline fun KotlinProjectionSupportRenderer.renderCcwFile(file: FileSpec.Builder, renderMembers: () -> Unit): KotlinProjectionFile =
    typeRenderer.withFileIids(file.name) {
        renderMembers()
        typeRenderer.fileIids?.properties?.values?.forEach(file::addProperty)
        supportFile("${file.name}.kt", file.build())
    }

internal fun KotlinProjectionSupportRenderer.projectedInterfaceCcwDefinitionHolder(
    file: FileSpec.Builder,
    plan: KotlinTypeProjectionPlan,
    semanticHelpers: WinRTMetadataSemanticHelpers,
    supportOwnerIdentity: String?,
    split: Boolean,
): TypeSpec {
    val interfaceId = requireNotNull(plan.interfaceIid) {
        "Projected interface ${plan.type.qualifiedName} requires an IID before rendering static CCW support."
    }
    val definition = CodeBlock.builder()
        .add("%T(\n", WINRT_CCW_DEFINITION_CLASS_NAME)
        .indent()
        .add("interfaceDefinitions = listOf(\n")
        .indent()
        .add("%T(\n", WINRT_INSPECTABLE_INTERFACE_DEFINITION_CLASS_NAME)
        .indent()
        .add("interfaceId = %T(%S),\n", GUID_CLASS_NAME, interfaceId.toString())
        .add(
            "methods = %L,\n",
            authoringCcwInterfaceMethodsCode(file, plan, plan, semanticHelpers),
        )
        .unindent()
        .add("),\n")
        .unindent()
        .add("),\n")
        .add("defaultInterfaceId = %T(%S),\n", GUID_CLASS_NAME, interfaceId.toString())
        .add("runtimeClassName = null,\n")
        .unindent()
        .add(")")
        .build()
    val holder = TypeSpec.objectBuilder(projectedInterfaceCcwDefinitionHolderName(plan, supportOwnerIdentity))
        .addModifiers(if (split) KModifier.INTERNAL else KModifier.PRIVATE)
    return holder
        .addProperty(
            PropertySpec.builder("definition", WINRT_CCW_DEFINITION_CLASS_NAME)
                .initializer(definition)
                .build(),
        )
        .build()
}

internal fun KotlinProjectionSupportRenderer.projectedInterfaceCcwRegisterFunction(
    plan: KotlinTypeProjectionPlan,
    supportOwnerIdentity: String?,
): FunSpec {
    val projectedType = projectionClassNameForQualifiedName(plan.type.qualifiedName)
    return FunSpec.builder(projectedInterfaceCcwRegisterFunctionName(plan.type.qualifiedName))
        .addCode(
            "%T.registerStaticCcwDefinition(%T::class, %L.definition)\n",
            COM_WRAPPERS_SUPPORT_CLASS_NAME,
            projectedType,
            projectedInterfaceCcwDefinitionHolderName(plan, supportOwnerIdentity),
        )
        .build()
}

private fun KotlinProjectionSupportRenderer.inboundCallSiteFunctionForBinding(
    runtimeClassPlan: KotlinTypeProjectionPlan,
    interfacePlan: KotlinTypeProjectionPlan,
    binding: KotlinProjectionInstanceMemberBinding,
    semanticHelpers: WinRTMetadataSemanticHelpers,
): FunSpec? {
    val event = authoringCcwEventForBinding(interfacePlan.type, binding)
    if (event != null) return inboundEventCallSiteFunction(runtimeClassPlan, interfacePlan, binding, event)
    val plan = directInboundCallSitePlan(binding, interfacePlan.type.namespace, semanticHelpers) ?: return null
    return inboundCallSiteFunction(runtimeClassPlan, interfacePlan, binding, plan, semanticHelpers)
}

// C++/WinRT produce<T>::add_Event/remove_Event use their known pointer/token ABI directly.
// Keep delegate decoding in the existing generator helper; the compiler owns the one HRESULT
// boundary and result initialization. No rawArgs list or full managed callback host is needed.
private fun KotlinProjectionSupportRenderer.inboundEventCallSiteFunction(
    runtimeClassPlan: KotlinTypeProjectionPlan,
    interfacePlan: KotlinTypeProjectionPlan,
    binding: KotlinProjectionInstanceMemberBinding,
    event: WinRTEventDefinition,
): FunSpec {
    val parameter = requireNotNull(binding.parameterBindings.singleOrNull()) {
        "Event accessor " + interfacePlan.type.qualifiedName + "." + binding.bindingName + " requires one parameter."
    }
    require(parameter.category == WinRTMetadataParameterCategory.In)
    val add = binding.bindingName.endsWith("_ADD_SLOT")
    val function = FunSpec.builder(inboundCallSiteFunctionName(runtimeClassPlan, interfacePlan, binding))
        .addModifiers(KModifier.PRIVATE)
        .addAnnotation(AnnotationSpec.builder(WINRT_PROJECTION_INBOUND_CALL_SITE_CLASS_NAME)
            .addMember("returnAbiType = %S", if (add) "kotlin.Long" else "kotlin.Unit")
            .build())
        .addParameter("value", projectionClassNameForQualifiedName(runtimeClassPlan.type.qualifiedName))
    if (add) {
        require(parameter.typeBinding.kind == KotlinProjectionAbiValueKind.Delegate)
        function.addParameter(ParameterSpec.builder("handlerPointer", RAW_ADDRESS_CLASS_NAME)
            .addAnnotation(AnnotationSpec.builder(WINRT_PROJECTION_PARAMETER_CLASS_NAME)
                .addMember("abiType = %S", RAW_ADDRESS_CLASS_NAME.canonicalName).build())
            .build())
            .returns(Long::class)
            .addCode("val handler = %L\n", authoringCcwDecodeDelegateArgumentCode(
                parameter.typeBinding, CodeBlock.of("handlerPointer")))
            .addCode("return value.add%L(handler).value.also { TODO(%S) }\n", event.name,
                "Lowered while compiling the generated WinRT inbound CallSite")
    } else {
        function.addParameter(ParameterSpec.builder("token", Long::class)
            .addAnnotation(AnnotationSpec.builder(WINRT_PROJECTION_PARAMETER_CLASS_NAME)
                .addMember("abiType = %S", "kotlin.Long").build())
            .build())
            .addCode("value.remove%L(%T(token))\n", event.name, EVENT_REGISTRATION_TOKEN_CLASS_NAME)
            .addCode("TODO(%S)\n", "Lowered while compiling the generated WinRT inbound CallSite")
    }
    return function.build()
}

private fun KotlinProjectionSupportRenderer.inboundCallSiteFunction(
    runtimeClassPlan: KotlinTypeProjectionPlan,
    interfacePlan: KotlinTypeProjectionPlan,
    binding: KotlinProjectionInstanceMemberBinding,
    callSitePlan: DirectInboundCallSitePlan,
    semanticHelpers: WinRTMetadataSemanticHelpers,
): FunSpec {
    val callPlan = callSitePlan.abiCallPlan
    val projectedType = projectionClassNameForQualifiedName(runtimeClassPlan.type.qualifiedName)
    val returnsUnit = callSitePlan.returnShape.kind == WinRTDirectInboundShapeKind.Unit
    val inboundAnnotation = AnnotationSpec.builder(WINRT_PROJECTION_INBOUND_CALL_SITE_CLASS_NAME)
        .addMember(
            "returnAbiType = %S",
            directInboundCallSiteAbiType(callSitePlan.returnShape, callPlan.returnBinding),
        )
        .build()
    return FunSpec.builder(inboundCallSiteFunctionName(runtimeClassPlan, interfacePlan, binding))
        .addModifiers(KModifier.PRIVATE)
        .addAnnotation(inboundAnnotation)
        .addParameter("value", projectedType)
        .apply {
            callPlan.parameterSlots.zip(callSitePlan.parameterShapes).forEachIndexed { index, (slot, shape) ->
                val parameter = slot.binding
                addParameter(
                    ParameterSpec.builder(
                        authoringCcwLocalParameterName(index),
                        directInboundCallSiteProjectedType(shape, parameter.typeBinding),
                    )
                        .addAnnotation(
                            AnnotationSpec.builder(WINRT_PROJECTION_PARAMETER_CLASS_NAME)
                                .addMember(
                                    "abiType = %S",
                                    directInboundCallSiteAbiType(shape, parameter.typeBinding),
                                )
                                .build(),
                        )
                        .build(),
                )
            }
        }
        .returns(
            if (returnsUnit) UNIT else directInboundCallSiteProjectedType(
                callSitePlan.returnShape,
                callPlan.returnBinding,
            ),
        )
        .addCode(
            CodeBlock.builder()
                .apply {
                    val invocation = authoringCcwInvocationCode(
                        runtimeClassPlan,
                        interfacePlan.type,
                        binding,
                        semanticHelpers,
                    )
                    if (returnsUnit) {
                        add("%L\n", invocation)
                        add("TODO(%S)\n", "Lowered while compiling the generated WinRT inbound CallSite")
                    } else {
                        add(
                            "return (%L).also { TODO(%S) }\n",
                            invocation,
                            "Lowered while compiling the generated WinRT inbound CallSite",
                        )
                    }
                }
                .build(),
        )
        .build()
}

private fun KotlinProjectionSupportRenderer.projectedInterfaceCcwDefinitionHolderName(
    plan: KotlinTypeProjectionPlan,
    supportOwnerIdentity: String?,
): String = buildString {
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(plan.type.qualifiedName.encodeToByteArray())
    append("CcwHolder_")
    append(java.util.HexFormat.of().formatHex(digest, 0, 8))
    winRTSupportOwnerIdentifierSuffix(supportOwnerIdentity)?.let { ownerSuffix ->
        append('_')
        append(ownerSuffix)
    }
}

private fun KotlinProjectionSupportRenderer.inboundCallSiteFunctionName(
    runtimeClassPlan: KotlinTypeProjectionPlan,
    interfacePlan: KotlinTypeProjectionPlan,
    binding: KotlinProjectionInstanceMemberBinding,
): String = "invokeWinRTInbound_" + listOfNotNull(
    runtimeClassPlan.type.qualifiedName,
    interfacePlan.type.qualifiedName.takeUnless { runtimeClassPlan === interfacePlan },
    binding.bindingName,
).joinToString("_") { identity ->
    identity.replace('.', '_').replace('`', '_').lowercase()
}

internal fun KotlinProjectionSupportRenderer.renderAuthoringCcwFactories(
    entries: List<KotlinTypeProjectionPlan>,
    plansByQualifiedName: Map<String, KotlinTypeProjectionPlan>,
    semanticHelpers: WinRTMetadataSemanticHelpers,
    supportOwnerIdentity: String?,
): KotlinProjectionFile {
    val fileBuilder = authoringSupportFileSpec("WinRTAuthoringCcwFactories")
        .addImport("io.github.composefluent.winrt.runtime", "abiLayout")
        .addImport("io.github.composefluent.winrt.runtime", "RawAddress")
    return renderCcwFile(fileBuilder) {
        entries.forEach { plan ->
            val holder = authoringCcwDefinitionHolder(fileBuilder, plan, plansByQualifiedName, semanticHelpers, supportOwnerIdentity)
            fileBuilder.addFunction(authoringCcwQueryInterfaceFunction(plan))
            fileBuilder.addType(holder)
        }
        fileBuilder.addType(
            TypeSpec.objectBuilder("WinRTAuthoringCcwFactories")
                .addModifiers(KModifier.INTERNAL)
                .addFunction(authoringCcwFactoryRegisterFunction(entries, supportOwnerIdentity))
                .build(),
        )
    }
}

private fun KotlinProjectionSupportRenderer.authoringCcwDefinitionHolder(
    file: FileSpec.Builder,
    plan: KotlinTypeProjectionPlan,
    plansByQualifiedName: Map<String, KotlinTypeProjectionPlan>,
    semanticHelpers: WinRTMetadataSemanticHelpers,
    supportOwnerIdentity: String?,
): TypeSpec {
    val defaultInterface = plan.defaultInterfaceName
    return TypeSpec.objectBuilder(authoringCcwDefinitionHolderName(plan, supportOwnerIdentity))
        .addModifiers(KModifier.PRIVATE)
        .addProperty(
            PropertySpec.builder("definition", WINRT_CCW_DEFINITION_CLASS_NAME)
                .initializer(
                    authoringCcwDefinitionCode(
                    file,
                        plan,
                        defaultInterface,
                        plansByQualifiedName,
                        semanticHelpers,
                    ),
                )
                .build(),
        )
        .build()
}

private fun KotlinProjectionSupportRenderer.authoringCcwDefinitionCode(
    file: FileSpec.Builder,
    plan: KotlinTypeProjectionPlan,
    defaultInterface: String?,
    plansByQualifiedName: Map<String, KotlinTypeProjectionPlan>,
    semanticHelpers: WinRTMetadataSemanticHelpers,
): CodeBlock {
    val code = CodeBlock.builder()
    code.add("%T(\n", WINRT_CCW_DEFINITION_CLASS_NAME)
    code.indent()
    code.add("interfaceDefinitions = listOf(\n")
    code.indent()
    // Closed forms share the same raw interface methods. Emit their private callbacks once per class.
    val methods = mutableMapOf<String, CodeBlock>()
    plan.type.implementedInterfaces
        .map { it.interfaceName }
        .distinct()
        .sorted()
        .filterNot(::isRuntimeAppendedAuthoringInterfaceName)
        .forEach { interfaceName ->
            val rawInterfaceName = interfaceName.substringBefore('<')
            val entries = methods.getOrPut(rawInterfaceName) {
                val interfacePlan = plansByQualifiedName[rawInterfaceName]
                    ?: throw IllegalArgumentException(
                        "Support renderer requires authored runtime class ${plan.type.qualifiedName} CCW interface $rawInterfaceName to have a projection plan before rendering inbound CallSites.",
                    )
                authoringCcwInterfaceMethodsCode(file, plan, interfacePlan, semanticHelpers)
            }
            code.add("%T(\n", WINRT_INSPECTABLE_INTERFACE_DEFINITION_CLASS_NAME)
            code.indent()
            code.add("interfaceId = %L,\n", authoringInterfaceIdCode(interfaceName, plan))
            code.add("methods = %L,\n", entries)
            code.unindent()
            code.add("),\n")
        }
    code.unindent()
    code.add("),\n")
    code.add(
        "defaultInterfaceId = %L,\n",
        defaultInterface
            ?.let { authoringInterfaceIdCode(it, plan) }
            ?: CodeBlock.of("%T.IInspectable", IID_CLASS_NAME),
    )
    code.add("runtimeClassName = %S,\n", plan.type.qualifiedName)
    code.add(
        "queryInterfaceFallback = { obj, requestedInterfaceId -> %L(obj, requestedInterfaceId) },\n",
        authoringCcwQueryInterfaceFunctionName(plan),
    )
    code.unindent()
    code.add(")\n")
    return code.build()
}

internal fun KotlinProjectionSupportRenderer.authoringInterfaceIdCode(
    interfaceName: String,
    ownerPlan: KotlinTypeProjectionPlan,
): CodeBlock {
    val rawInterfaceName = interfaceName.substringBefore('<')
    runtimeAppendedAuthoringInterfaceIdCode(rawInterfaceName)?.let { return it }
    if (rawInterfaceName in ownerPlan.omittedInterfaces) {
        val iid = requireNotNull(ownerPlan.typesByQualifiedName[rawInterfaceName]?.iid)
        return CodeBlock.of("%T(%S)", GUID_CLASS_NAME, iid.toString())
    }
    if ('<' !in interfaceName) {
        return CodeBlock.of("%T.Metadata.IID", projectionClassNameForQualifiedName(rawInterfaceName))
    }
    val binding = typeRenderer.renderAbiTypeBinding(
        typeName = interfaceName,
        typesByQualifiedName = ownerPlan.typesByQualifiedName,
        currentNamespace = ownerPlan.type.namespace,
    )
    val signature = typeRenderer.abiTypeSignature(binding)
        ?: throw IllegalArgumentException(
            "Support renderer requires authored interface $interfaceName to have a renderable type signature before rendering authoring support interface IDs.",
        )
    return CodeBlock.of("%T.createFromSignature(%L)", PARAMETERIZED_INTERFACE_ID_CLASS_NAME, signature)
}

private fun KotlinProjectionSupportRenderer.isRuntimeAppendedAuthoringInterfaceName(interfaceName: String): Boolean =
    interfaceName.substringBefore('<') == WINDOWS_FOUNDATION_ISTRINGABLE_TYPE_NAME

private fun KotlinProjectionSupportRenderer.runtimeAppendedAuthoringInterfaceIdCode(rawInterfaceName: String): CodeBlock? =
    when (rawInterfaceName) {
        WINDOWS_FOUNDATION_ISTRINGABLE_TYPE_NAME -> CodeBlock.of("%T.IStringable", IID_CLASS_NAME)
        else -> null
    }

private fun KotlinProjectionSupportRenderer.authoringCcwQueryInterfaceFunction(plan: KotlinTypeProjectionPlan): FunSpec {
    return FunSpec.builder(authoringCcwQueryInterfaceFunctionName(plan))
        .addModifiers(KModifier.PRIVATE)
        .addParameter("value", ANY)
        .addParameter("requestedInterfaceId", GUID_CLASS_NAME)
        .returns(RAW_ADDRESS_CLASS_NAME.copy(nullable = true))
        .addCode(
            CodeBlock.of(
                """
                    if (requestedInterfaceId == %T.IUnknown ||
                        requestedInterfaceId == %T.IInspectable ||
                        requestedInterfaceId == %T.IWeakReferenceSource) {
                        return null
                    }
                    val winRTObject = value as? %T ?: return null
                    return winRTObject.nativeObject
                        .tryQueryInterface(requestedInterfaceId)
                        ?.use { queried -> queried.acquireOwnedPointer().asRawAddress() }
                    """.trimIndent() + "\n",
                IID_CLASS_NAME,
                IID_CLASS_NAME,
                IID_CLASS_NAME,
                IWINRT_OBJECT_CLASS_NAME,
            ),
        )
        .build()
}

private fun KotlinProjectionSupportRenderer.authoringCcwInterfaceMethodsCode(
    file: FileSpec.Builder,
    runtimeClassPlan: KotlinTypeProjectionPlan,
    interfacePlan: KotlinTypeProjectionPlan,
    semanticHelpers: WinRTMetadataSemanticHelpers,
): CodeBlock {
    if (interfacePlan.instanceMemberBindings.isEmpty()) {
        return CodeBlock.of("emptyList()")
    }
    val slotOrder = interfacePlan.authoredSlotOrder()
    interfacePlan.instanceMemberBindings.forEach { binding ->
        require(slotOrder[binding.slotConstantName] != null) {
            "Support renderer requires authored CCW binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to carry ABI slot metadata before rendering authoring CCW definitions."
        }
        require(
            authoredCcwBindingHasMemberBody(interfacePlan.type, binding),
        ) {
            "Support renderer requires authored CCW binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to map to an authored method, property, or event body before rendering authoring CCW definitions."
        }
    }
    val methods = interfacePlan.instanceMemberBindings.sortedWith(
        compareBy<KotlinProjectionInstanceMemberBinding> { slotOrder.getValue(it.slotConstantName) }
            .thenBy { it.bindingName },
    )
    val code = CodeBlock.builder()
    code.add("listOf(\n")
    code.indent()
    methods.forEach { binding ->
        code.add("%T(\n", WINRT_INSPECTABLE_METHOD_DEFINITION_CLASS_NAME)
        code.indent()
        code.add("signature = %L,\n", authoringCcwMethodSignatureCode(binding))
        val inbound = inboundCallSiteFunctionForBinding(runtimeClassPlan, interfacePlan, binding, semanticHelpers)
        if (inbound != null) {
            file.addFunction(inbound)
            code.add(
                "abiEntryPoint = %M(::%L),\n",
                WINRT_PROJECTION_INBOUND_ENTRY_POINT_FUNCTION_NAME,
                inbound.name,
            )
        } else {
            code.add("managedHandler = { managedValue, rawArgs ->\n")
            code.indent()
            code.add(
                "val value = managedValue as %T\n",
                projectionClassNameForQualifiedName(runtimeClassPlan.type.qualifiedName),
            )
            code.add(
                "%L",
                authoringCcwMethodHandlerCode(
                    runtimeClassPlan = runtimeClassPlan,
                    interfacePlan = interfacePlan,
                    binding = binding,
                    semanticHelpers = semanticHelpers,
                ),
            )
            code.unindent()
            code.add("},\n")
        }
        code.unindent()
        code.add("),\n")
    }
    code.unindent()
    code.add(")")
    return code.build()
}

private fun KotlinProjectionSupportRenderer.directInboundCallSitePlan(
    binding: KotlinProjectionInstanceMemberBinding,
    currentNamespace: String,
    semanticHelpers: WinRTMetadataSemanticHelpers,
): DirectInboundCallSitePlan? {
    if (binding.parameterBindings.any { parameter ->
            parameter.category != WinRTMetadataParameterCategory.In
        }
    ) {
        return null
    }
    val returnShape = semanticHelpers.directInboundShapeDescriptor(
        type = WinRTTypeRef.fromDisplayName(binding.returnBinding.resolvedTypeName),
        currentNamespace = currentNamespace,
        allowUnit = true,
    ) ?: return null
    val parameterShapes = binding.parameterBindings.map { parameter ->
        semanticHelpers.directInboundShapeDescriptor(
            type = WinRTTypeRef.fromDisplayName(parameter.typeBinding.resolvedTypeName),
            currentNamespace = currentNamespace,
        ) ?: return null
    }
    val callPlan = typeRenderer.buildAbiCallPlan(binding) ?: return null
    if (callPlan.parameterSlots.size != parameterShapes.size ||
        callPlan.parameterSlots.zip(parameterShapes).any { (slot, shape) ->
            !slot.supportsDirectInboundArgument(shape.kind)
        }
    ) {
        return null
    }
    val returnRecipePlan = callPlan.returnRecipePlan
    if (returnShape.kind == WinRTDirectInboundShapeKind.Unit) {
        if (returnRecipePlan != null) return null
    } else if (returnRecipePlan?.supportsDirectInboundResult(returnShape.kind) != true) {
        return null
    }
    return DirectInboundCallSitePlan(
        abiCallPlan = callPlan,
        returnShape = returnShape,
        parameterShapes = parameterShapes,
    )
}

private data class DirectInboundCallSitePlan(
    val abiCallPlan: KotlinProjectionAbiCallPlan,
    val returnShape: WinRTDirectInboundShapeDescriptor,
    val parameterShapes: List<WinRTDirectInboundShapeDescriptor>,
)

private fun KotlinProjectionCallSiteRecipePlan.supportsDirectInboundResult(
    shapeKind: WinRTDirectInboundShapeKind,
): Boolean = recipe.supportsDirectInboundStorage(shapeKind) &&
        inputFactory == null &&
        inputCodec == null &&
        recipe.callables?.createMarshaler.isNullOrEmpty()

internal fun WinRTProjectionCallSiteRecipe.supportsDirectInboundStorage(
    shapeKind: WinRTDirectInboundShapeKind,
): Boolean {
    if (abiCarriers.size != 1) return false
    return when (shapeKind) {
        WinRTDirectInboundShapeKind.Value -> kind == WinRTProjectionCallSiteRecipeKind.VALUE
        WinRTDirectInboundShapeKind.Enum -> kind == WinRTProjectionCallSiteRecipeKind.ENUM
        WinRTDirectInboundShapeKind.Projection ->
            kind == WinRTProjectionCallSiteRecipeKind.PROJECTION &&
            children.singleOrNull()?.kind == WinRTProjectionCallSiteRecipeKind.COM_REFERENCE
        WinRTDirectInboundShapeKind.Unit -> false
    }
}

private fun KotlinProjectionSupportRenderer.directInboundCallSiteAbiType(
    shape: WinRTDirectInboundShapeDescriptor,
    binding: KotlinProjectionAbiTypeBinding,
): String = when (shape.kind) {
    WinRTDirectInboundShapeKind.Value -> typeRenderer.resolveValueTypeName(binding).toString()
    WinRTDirectInboundShapeKind.Enum,
    WinRTDirectInboundShapeKind.Projection -> shape.abiTypeName
    WinRTDirectInboundShapeKind.Unit -> UNIT.toString()
}

private fun KotlinProjectionSupportRenderer.directInboundCallSiteProjectedType(
    shape: WinRTDirectInboundShapeDescriptor,
    binding: KotlinProjectionAbiTypeBinding,
): TypeName =
    typeRenderer.resolveValueTypeName(shape.projectedType.typeName)
        .copy(nullable = binding.isNullableAbiTypeName)

private fun KotlinProjectionSupportRenderer.authoredCcwBindingHasMemberBody(
    interfaceType: WinRTTypeDefinition,
    binding: KotlinProjectionInstanceMemberBinding,
): Boolean =
    interfaceType.events.any { event ->
        binding.bindingName == "${event.name.uppercase()}_ADD_SLOT" ||
            binding.bindingName == "${event.name.uppercase()}_REMOVE_SLOT"
    } ||
        interfaceType.methods
            .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
            .any { method -> binding.bindingName == method.abiSlotConstantName(interfaceType.methods) } ||
        interfaceType.properties.any { property ->
            binding.bindingName == "${property.name.uppercase()}_GETTER_SLOT" ||
                binding.bindingName == "${property.name.uppercase()}_SETTER_SLOT"
        }

private fun KotlinProjectionSupportRenderer.authoringCcwFactoryRegisterFunction(
    entries: List<KotlinTypeProjectionPlan>,
    supportOwnerIdentity: String?,
): FunSpec {
    val code = CodeBlock.builder()
    entries.forEach { plan ->
        val projectedType = projectionClassNameForQualifiedName(plan.type.qualifiedName)
        code.add(
            "%T.registerStaticCcwDefinition(\n",
            COM_WRAPPERS_SUPPORT_CLASS_NAME,
        )
        code.indent()
        code.add(
            "%T::class,\n%L.definition,\n",
            projectedType,
            authoringCcwDefinitionHolderName(plan, supportOwnerIdentity),
        )
        code.unindent()
        code.add(")\n")
    }
    return FunSpec.builder("register")
        .addCode(code.build())
        .build()
}

private fun KotlinProjectionSupportRenderer.authoringCcwDefinitionHolderName(
    plan: KotlinTypeProjectionPlan,
    supportOwnerIdentity: String?,
): String = buildString {
    append("AuthoredTypeCcwDefinitionHolder_")
    append(plan.type.qualifiedName.replace('.', '_').replace('`', '_'))
    winRTSupportOwnerIdentifierSuffix(supportOwnerIdentity)?.let { ownerSuffix ->
        append('_')
        append(ownerSuffix)
    }
}

private fun KotlinProjectionSupportRenderer.authoringCcwQueryInterfaceFunctionName(plan: KotlinTypeProjectionPlan): String =
    "queryInterfaceFor" + plan.type.qualifiedName
        .replace(".", "_")
        .replace("`", "_")
