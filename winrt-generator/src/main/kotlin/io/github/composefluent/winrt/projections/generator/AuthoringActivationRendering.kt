package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTFactorySurfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.isWinRTObjectTypeName
import io.github.composefluent.winrt.metadata.semanticHelpers
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.asClassName

internal fun KotlinProjectionSupportRenderer.renderAuthoringModuleActivationFactoryPlan(
    entries: List<KotlinTypeProjectionPlan>,
    authoringModuleActivationFactoryPlanClassName: ClassName,
): KotlinProjectionFile {
    val entryClass = ClassName(SUPPORT_PACKAGE, "AuthoringModuleActivationFactoryEntry")
    val fileSpec = authoringSupportFileSpec(authoringModuleActivationFactoryPlanClassName.simpleName)
        .addType(
            dataClass(
                className = "AuthoringModuleActivationFactoryEntry",
                fields = listOf(
                    "runtimeClassName" to stringTypeName(),
                    "serverFactoryTypeName" to stringTypeName(),
                ),
            ),
        )
        .addType(
            TypeSpec.objectBuilder(authoringModuleActivationFactoryPlanClassName.simpleName)
                .addModifiers(KModifier.INTERNAL)
                .addProperty(
                    PropertySpec.builder("ENTRIES", List::class.asClassName().parameterizedBy(entryClass))
                        .addJvmFieldAnnotation()
                        .initializer(authoringModuleActivationFactoryEntriesCode(entries, entryClass))
                        .build(),
                )
                .addProperty(
                    PropertySpec.builder("ENTRIES_BY_RUNTIME_CLASS_NAME", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                        .addJvmFieldAnnotation()
                        .initializer("ENTRIES.associateBy({ it.runtimeClassName })")
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("entryForRuntimeClassName")
                        .addParameter("runtimeClassName", String::class)
                        .returns(entryClass.copy(nullable = true))
                        .addStatement("return ENTRIES_BY_RUNTIME_CLASS_NAME[runtimeClassName]")
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("getActivationFactory")
                        .addParameter("runtimeClassName", String::class)
                        .addParameter("interfaceId", GUID_CLASS_NAME)
                        .addParameter("factory", Function2::class.asClassName().parameterizedBy(entryClass, GUID_CLASS_NAME, RAW_ADDRESS_CLASS_NAME))
                        .addParameter("fallback", Function2::class.asClassName().parameterizedBy(stringTypeName(), GUID_CLASS_NAME, RAW_ADDRESS_CLASS_NAME))
                        .returns(RAW_ADDRESS_CLASS_NAME)
                        .addCode(
                            "val entry = entryForRuntimeClassName(runtimeClassName)\n" +
                                "return if (entry != null) {\n" +
                                "    factory(entry, interfaceId)\n" +
                                "} else {\n" +
                                "    fallback(runtimeClassName, interfaceId)\n" +
                                "}\n",
                        )
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("installModuleActivationFactories")
                        .addParameter("install", Function1::class.asClassName().parameterizedBy(entryClass, UNIT))
                        .addStatement("ENTRIES.forEach(install)")
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("registerModuleActivationFactories")
                        .addParameter("createFactory", Function1::class.asClassName().parameterizedBy(entryClass, COM_OBJECT_REFERENCE_CLASS_NAME))
                        .addCode(
                            "ENTRIES.forEach { entry ->\n" +
                                "    %T.registerAuthoringActivationFactory(entry.runtimeClassName) {\n" +
                                "        createFactory(entry)\n" +
                                "    }\n" +
                                "}\n",
                            COM_WRAPPERS_SUPPORT_CLASS_NAME,
                        )
                        .build(),
                )
                .build(),
        )
        .build()
    return supportFile("${authoringModuleActivationFactoryPlanClassName.simpleName}.kt", fileSpec)
}

internal fun KotlinProjectionSupportRenderer.renderAuthoringServerActivationFactories(
    entries: List<KotlinTypeProjectionPlan>,
    plansByQualifiedName: Map<String, KotlinTypeProjectionPlan>,
    semanticHelpers: WinRTMetadataSemanticHelpers,
    authoringServerActivationFactoriesClassName: ClassName,
    authoringModuleActivationFactoryPlanClassName: ClassName,
): KotlinProjectionFile {
    val fileBuilder = authoringSupportFileSpec(authoringServerActivationFactoriesClassName.simpleName)
    entries.forEach { plan ->
        fileBuilder.addType(authoringServerActivationFactoryClass(plan, semanticHelpers, plansByQualifiedName))
    }
    fileBuilder.addType(
        TypeSpec.objectBuilder(authoringServerActivationFactoriesClassName.simpleName)
            .addModifiers(KModifier.INTERNAL)
            .addFunction(authoringServerActivationFactoryRegisterFunction(entries, authoringModuleActivationFactoryPlanClassName))
            .build(),
    )
    return supportFile("${authoringServerActivationFactoriesClassName.simpleName}.kt", fileBuilder.build())
}

internal fun KotlinProjectionSupportRenderer.renderAuthoringHostExports(
    authoringHostExportsClassName: ClassName,
    authoringServerActivationFactoriesClassName: ClassName,
    emitJvmAddressWrappers: Boolean,
): KotlinProjectionFile {
    val hostBridgeClass = ClassName("io.github.composefluent.winrt.authoring", "WinRTAuthoringHostBridge")
    val hostExportsInterface = ClassName("io.github.composefluent.winrt.authoring", "WinRTAuthoringHostExports")
    val hostExportRegistryClass = ClassName("io.github.composefluent.winrt.authoring", "WinRTAuthoringHostExportRegistry")
    val hostExportsBuilder = TypeSpec.objectBuilder(authoringHostExportsClassName.simpleName)
        .addModifiers(KModifier.INTERNAL)
        .addSuperinterface(hostExportsInterface)
        .addInitializerBlock(
            CodeBlock.of(
                "%T.registerHostExports(%S, this)\n",
                hostExportRegistryClass,
                authoringHostExportsClassName.canonicalName,
            ),
        )
        .addFunction(
            FunSpec.builder("registerActivationFactories")
                .addModifiers(KModifier.OVERRIDE)
                .addStatement("%T.register()", authoringServerActivationFactoriesClassName)
                .build(),
        )
        .addFunction(
            FunSpec.builder("dllGetActivationFactory")
                .addModifiers(KModifier.OVERRIDE)
                .addParameter("activatableClassId", RAW_ADDRESS_CLASS_NAME)
                .addParameter("factoryOut", RAW_ADDRESS_CLASS_NAME)
                .returns(Int::class)
                .addStatement("registerActivationFactories()")
                .addStatement("return %T.dllGetActivationFactory(activatableClassId, factoryOut)", hostBridgeClass)
                .build(),
        )
        .addFunction(
            FunSpec.builder("dllCanUnloadNow")
                .returns(Int::class)
                .addStatement("return %T.dllCanUnloadNow()", hostBridgeClass)
                .build(),
        )
    if (emitJvmAddressWrappers) {
        hostExportsBuilder
            .addFunction(
                FunSpec.builder("dllGetActivationFactoryAddress")
                    .addAnnotation(ClassName("kotlin.jvm", "JvmStatic"))
                    .addParameter("activatableClassId", Long::class)
                    .addParameter("factoryOut", Long::class)
                    .returns(Int::class)
                    .addStatement("return dllGetActivationFactory(%T(activatableClassId), %T(factoryOut))", RAW_ADDRESS_CLASS_NAME, RAW_ADDRESS_CLASS_NAME)
                    .build(),
            )
            .addFunction(
                FunSpec.builder("dllCanUnloadNowAddress")
                    .addAnnotation(ClassName("kotlin.jvm", "JvmStatic"))
                    .returns(Int::class)
                    .addStatement("return dllCanUnloadNow()")
                    .build(),
            )
    }
    val fileBuilder = authoringSupportFileSpec(authoringHostExportsClassName.simpleName)
        .addType(
            hostExportsBuilder.build(),
        )
    if (!emitJvmAddressWrappers) {
        fileBuilder
            .addFunction(
                FunSpec.builder("dllGetActivationFactoryExport")
                    .addAnnotation(
                        AnnotationSpec.builder(ClassName("kotlin", "OptIn"))
                            .addMember("%T::class", ClassName("kotlin.experimental", "ExperimentalNativeApi"))
                            .build(),
                    )
                    .addAnnotation(
                        AnnotationSpec.builder(ClassName("kotlin.native", "CName"))
                            .addMember("%S", "DllGetActivationFactory")
                            .build(),
                    )
                    .addParameter("activatableClassId", RAW_ADDRESS_CLASS_NAME)
                    .addParameter("factoryOut", RAW_ADDRESS_CLASS_NAME)
                    .returns(Int::class)
                    .addStatement("return %T.dllGetActivationFactory(activatableClassId, factoryOut)", authoringHostExportsClassName)
                    .build(),
            )
            .addFunction(
                FunSpec.builder("dllCanUnloadNowExport")
                    .addAnnotation(
                        AnnotationSpec.builder(ClassName("kotlin", "OptIn"))
                            .addMember("%T::class", ClassName("kotlin.experimental", "ExperimentalNativeApi"))
                            .build(),
                    )
                    .addAnnotation(
                        AnnotationSpec.builder(ClassName("kotlin.native", "CName"))
                            .addMember("%S", "DllCanUnloadNow")
                            .build(),
                    )
                    .returns(Int::class)
                    .addStatement("return %T.dllCanUnloadNow()", authoringHostExportsClassName)
                    .build(),
            )
    }
    return supportFile("${authoringHostExportsClassName.simpleName}.kt", fileBuilder.build())
}

private fun KotlinProjectionSupportRenderer.authoringServerActivationFactoryClass(
    plan: KotlinTypeProjectionPlan,
    semanticHelpers: WinRTMetadataSemanticHelpers,
    plansByQualifiedName: Map<String, KotlinTypeProjectionPlan>,
): TypeSpec {
    val projectedType = ClassName(plan.packageName, plan.type.name)
    val isActivatable = authoredRuntimeClassHasDefaultActivation(plan, semanticHelpers)
    val factory = plan.factorySurfaceDescriptor ?: semanticHelpers.factorySurfaceDescriptor(plan.type)
    val factoryInterfaces = authoringServerFactoryInterfaces(factory)
    return TypeSpec.classBuilder(authoringServerActivationFactoryClassName(plan))
        .addModifiers(KModifier.INTERNAL)
        .addSuperinterface(WINRT_ACTIVATION_FACTORY_CLASS_NAME)
        .addFunction(authoringServerActivationFactoryInterfacesFunction(plan, factoryInterfaces, plansByQualifiedName))
        .addFunction(
            FunSpec.builder("activateInstance")
                .addModifiers(KModifier.OVERRIDE)
                .returns(COM_OBJECT_REFERENCE_CLASS_NAME)
                .apply {
                    if (isActivatable) {
                        addStatement("return %T.createCCWForObject(%T())", COM_WRAPPERS_SUPPORT_CLASS_NAME, projectedType)
                    } else {
                        addStatement(
                            "throw %T(%S)",
                            ClassName("kotlin", "UnsupportedOperationException"),
                            "Runtime class '${plan.type.qualifiedName}' does not expose default activation.",
                        )
                    }
                }
                .build(),
        )
        .build()
}

private fun KotlinProjectionSupportRenderer.authoringServerActivationFactoryInterfacesFunction(
    plan: KotlinTypeProjectionPlan,
    factoryInterfaces: List<AuthoringServerFactoryInterface>,
    plansByQualifiedName: Map<String, KotlinTypeProjectionPlan>,
): FunSpec {
    val code = CodeBlock.builder()
    if (factoryInterfaces.isEmpty()) {
        code.add("return emptyList()\n")
    } else {
        code.add("return listOf(\n")
        code.indent()
        factoryInterfaces.forEach { factoryInterface ->
            val interfaceName = factoryInterface.name
            val rawInterfaceName = interfaceName.substringBefore('<')
            val interfacePlan = plansByQualifiedName[rawInterfaceName]
                ?: throw IllegalArgumentException(
                    "Support renderer requires authored runtime class ${plan.type.qualifiedName} factory interface $rawInterfaceName to have a projection plan before rendering server activation factory definitions.",
                )
            code.add("%T(\n", WINRT_INSPECTABLE_INTERFACE_DEFINITION_CLASS_NAME)
            code.indent()
            code.add("interfaceId = %L,\n", authoringInterfaceIdCode(interfaceName, plan))
            code.add("methods = %L,\n", authoringServerFactoryInterfaceMethodsCode(plan, interfacePlan, factoryInterface.kinds))
            code.unindent()
            code.add("),\n")
        }
        code.unindent()
        code.add(")\n")
    }
    return FunSpec.builder("factoryInterfaces")
        .returns(List::class.asClassName().parameterizedBy(WINRT_INSPECTABLE_INTERFACE_DEFINITION_CLASS_NAME))
        .addCode(code.build())
        .build()
}

private fun KotlinProjectionSupportRenderer.authoringServerFactoryInterfaceMethodsCode(
    runtimeClassPlan: KotlinTypeProjectionPlan,
    interfacePlan: KotlinTypeProjectionPlan,
    kinds: Set<AuthoringServerFactoryInterfaceKind>,
): CodeBlock {
    if (interfacePlan.instanceMemberBindings.isEmpty()) {
        return CodeBlock.of("emptyList()")
    }
    val slotOrder = interfacePlan.authoredSlotOrder()
    interfacePlan.instanceMemberBindings.forEach { binding ->
        require(slotOrder[binding.slotConstantName] != null) {
            "Support renderer requires authored factory binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to carry ABI slot metadata before rendering server activation factory definitions."
        }
        require(
            interfacePlan.type.methods
                .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
                .any { method -> binding.bindingName == method.abiSlotConstantName(interfacePlan.type.methods) },
        ) {
            "Support renderer requires authored factory binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to map to a factory method body before rendering server activation factory definitions."
        }
        authoredCcwBindingUnsupportedReason(typeRenderer, binding)?.let { reason ->
            throw IllegalArgumentException(
                "Support renderer requires authored factory binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to use supported authored ABI metadata before rendering server activation factory definitions; unsupported $reason.",
            )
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
        code.add("handler = { rawArgs ->\n")
        code.indent()
        code.add("%L", authoringServerFactoryMethodHandlerCode(runtimeClassPlan, interfacePlan, binding, kinds))
        code.unindent()
        code.add("},\n")
        code.unindent()
        code.add("),\n")
    }
    code.unindent()
    code.add(")")
    return code.build()
}

private fun KotlinProjectionSupportRenderer.authoringServerFactoryMethodHandlerCode(
    runtimeClassPlan: KotlinTypeProjectionPlan,
    interfacePlan: KotlinTypeProjectionPlan,
    binding: KotlinProjectionInstanceMemberBinding,
    kinds: Set<AuthoringServerFactoryInterfaceKind>,
): CodeBlock {
    val method = interfacePlan.type.methods
        .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
        .firstOrNull { method -> binding.bindingName == method.abiSlotConstantName(interfacePlan.type.methods) }
        ?: error(
            "Support renderer requires authored factory binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to map to a factory method body before rendering server activation factory definitions.",
        )
    authoredCcwBindingUnsupportedReason(typeRenderer, binding)?.let { reason ->
        error(
            "Support renderer requires authored factory binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to be validated before rendering server activation factory definitions; unsupported $reason.",
        )
    }
    val isComposableFactoryMethod =
        AuthoringServerFactoryInterfaceKind.Composable in kinds &&
            method.returnType.typeName == runtimeClassPlan.type.qualifiedName &&
            method.parameters.size >= 2 &&
            method.parameters.takeLast(2).all { parameter -> isWinRTObjectTypeName(parameter.type.typeName) }
    val kind = when {
        isComposableFactoryMethod -> AuthoringServerFactoryInterfaceKind.Composable
        AuthoringServerFactoryInterfaceKind.Constructor in kinds -> AuthoringServerFactoryInterfaceKind.Constructor
        AuthoringServerFactoryInterfaceKind.Static in kinds -> AuthoringServerFactoryInterfaceKind.Static
        else -> error(
            "Support renderer requires authored factory binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to map to an activatable, static, or composable factory kind before rendering server activation factory definitions.",
        )
    }
    val projectedType = ClassName(runtimeClassPlan.packageName, runtimeClassPlan.type.name)
    val receiveArray = binding.authoredReceiveArray()
    val receiveArrayParameterName = receiveArray?.name
    val code = CodeBlock.builder()
    code.add("try {\n")
    code.indent()
    binding.parameterBindings.forEachIndexed { index, parameter ->
        if (parameter.name == receiveArrayParameterName || (kind == AuthoringServerFactoryInterfaceKind.Composable && index >= binding.parameterBindings.size - 2)) {
            return@forEachIndexed
        }
        code.add(
            "val %L = %L\n",
            authoringCcwLocalParameterName(index),
            authoringCcwDecodeArgumentCode(parameter, authoringCcwParameterRawIndex(binding.parameterBindings, index)),
        )
    }
    val invocation = authoringServerFactoryInvocationCode(projectedType, method, binding, receiveArrayParameterName, kind)
    val returnBinding = receiveArray?.typeBinding ?: binding.returnBinding
    fun addPostInvocationParameterWrites() {
        binding.parameterBindings.forEachIndexed { index, parameter ->
            if (parameter.name == receiveArrayParameterName ||
                (kind == AuthoringServerFactoryInterfaceKind.Composable && index >= binding.parameterBindings.size - 2)
            ) {
                return@forEachIndexed
            }
            authoringCcwPostInvocationParameterCode(
                parameter = parameter,
                rawIndex = authoringCcwParameterRawIndex(binding.parameterBindings, index),
                valueExpression = authoringCcwLocalParameterName(index),
            )?.let { postInvocation -> code.add("%L\n", postInvocation) }
        }
    }
    if (kind == AuthoringServerFactoryInterfaceKind.Composable) {
        code.add("val __result = %L\n", invocation)
        addPostInvocationParameterWrites()
        val innerRawIndex = authoringCcwParameterRawIndex(binding.parameterBindings, binding.parameterBindings.lastIndex)
        val instanceRawIndex = authoringCcwAbiArgumentCount(binding.parameterBindings)
        code.add(
            "%T.writePointer(rawArgs[%L] as %T, %T.nullPointer)\n",
            PLATFORM_ABI_CLASS_NAME,
            innerRawIndex,
            RAW_ADDRESS_CLASS_NAME,
            PLATFORM_ABI_CLASS_NAME,
        )
        code.add("%L\n", authoringCcwWriteReturnCode(returnBinding, "rawArgs[$instanceRawIndex] as RawAddress", "__result"))
        code.add("%T.S_OK.value\n", KNOWN_HRESULTS_CLASS_NAME)
    } else if (returnBinding.kind == KotlinProjectionAbiValueKind.Unit) {
        code.add("%L\n", invocation)
        addPostInvocationParameterWrites()
        code.add("%T.S_OK.value\n", KNOWN_HRESULTS_CLASS_NAME)
    } else {
        code.add("val __result = %L\n", invocation)
        addPostInvocationParameterWrites()
        val returnRawIndex = authoringCcwAbiArgumentCount(binding.parameterBindings)
        code.add("%L\n", authoringCcwWriteReturnCode(returnBinding, "rawArgs[$returnRawIndex] as RawAddress", "__result"))
        code.add("%T.S_OK.value\n", KNOWN_HRESULTS_CLASS_NAME)
    }
    code.unindent()
    code.add("} catch (error: %T) {\n", Throwable::class.asClassName())
    code.indent()
    code.add("%T.setErrorInfo(error)\n", EXCEPTION_HELPERS_CLASS_NAME)
    code.add("%T.hResultFromException(error).value\n", EXCEPTION_HELPERS_CLASS_NAME)
    code.unindent()
    code.add("}\n")
    return code.build()
}

private fun KotlinProjectionSupportRenderer.authoringServerFactoryInvocationCode(
    projectedType: ClassName,
    method: WinRTMethodDefinition,
    binding: KotlinProjectionInstanceMemberBinding,
    receiveArrayParameterName: String?,
    kind: AuthoringServerFactoryInterfaceKind,
): CodeBlock {
    val target = when (kind) {
        AuthoringServerFactoryInterfaceKind.Constructor -> CodeBlock.of("%T", projectedType)
        AuthoringServerFactoryInterfaceKind.Static -> CodeBlock.of("%T.%L", projectedType, method.projectedMethodName())
        AuthoringServerFactoryInterfaceKind.Composable -> CodeBlock.of("%T", projectedType)
    }
    val code = CodeBlock.builder()
    code.add("%L(", target)
    binding.parameterBindings
        .withIndex()
        .filterNot { (_, parameter) -> parameter.name == receiveArrayParameterName }
        .let { parameters ->
            if (kind == AuthoringServerFactoryInterfaceKind.Composable) {
                parameters.dropLast(2)
            } else {
                parameters
            }
        }
        .forEachIndexed { argumentIndex, (parameterIndex, _) ->
            if (argumentIndex > 0) {
                code.add(", ")
            }
            code.add("%L", authoringCcwLocalParameterName(parameterIndex))
        }
    code.add(")")
    return code.build()
}

private fun KotlinProjectionSupportRenderer.authoringServerActivationFactoryRegisterFunction(
    entries: List<KotlinTypeProjectionPlan>,
    authoringModuleActivationFactoryPlanClassName: ClassName,
): FunSpec {
    val code = CodeBlock.builder()
    code.add("%T.registerModuleActivationFactories(\n", authoringModuleActivationFactoryPlanClassName)
    code.indent()
    code.add("createFactory = { entry ->\n")
    code.indent()
    code.add("when (entry.runtimeClassName) {\n")
    code.indent()
    entries.forEach { plan ->
        code.add(
            "%S -> run {\n",
            plan.type.qualifiedName,
        )
        code.indent()
        code.add("val __factory = %T()\n", ClassName(SUPPORT_PACKAGE, authoringServerActivationFactoryClassName(plan)))
        code.add(
            "%T.createCCWForActivationFactory(__factory, factoryInterfaces = __factory.factoryInterfaces(), interfaceId = %T.IActivationFactory)\n",
            COM_WRAPPERS_SUPPORT_CLASS_NAME,
            IID_CLASS_NAME,
        )
        code.unindent()
        code.add("}\n")
    }
    code.add("else -> error(%S + entry.runtimeClassName)\n", "No authored activation factory for runtime class: ")
    code.unindent()
    code.add("}\n")
    code.unindent()
    code.add("},\n")
    code.unindent()
    code.add(")\n")
    return FunSpec.builder("register")
        .addCode(code.build())
        .build()
}

private fun KotlinProjectionSupportRenderer.authoringServerActivationFactoryClassName(plan: KotlinTypeProjectionPlan): String =
    "_ServerActivationFactory_" + plan.type.qualifiedName
        .replace('.', '_')
        .replace('`', '_')

private fun KotlinProjectionSupportRenderer.authoringServerFactoryInterfaces(
    factory: WinRTFactorySurfaceDescriptor,
): List<AuthoringServerFactoryInterface> =
    (factory.constructorFactories.map {
        AuthoringServerFactoryInterface(it, setOf(AuthoringServerFactoryInterfaceKind.Constructor))
    } + factory.staticMemberTargets.map {
        AuthoringServerFactoryInterface(it, setOf(AuthoringServerFactoryInterfaceKind.Static))
    } + factory.composableFactories.map {
        AuthoringServerFactoryInterface(it, setOf(AuthoringServerFactoryInterfaceKind.Composable))
    })
        .groupBy(AuthoringServerFactoryInterface::name)
        .map { (name, entries) ->
            AuthoringServerFactoryInterface(
                name = name,
                kinds = entries.flatMap { it.kinds }.toSet(),
            )
        }
        .sortedBy { it.name }


private data class AuthoringServerFactoryInterface(
    val name: String,
    val kinds: Set<AuthoringServerFactoryInterfaceKind>,
)

private enum class AuthoringServerFactoryInterfaceKind {
    Constructor,
    Static,
    Composable,
}
