package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTAuthoredMetadataTypeMapping
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionInventory
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.semanticHelpers
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.asClassName

internal fun KotlinProjectionSupportRenderer.renderAuthoringMetadataTypeMappingHelper(
    inventory: WinRTMetadataProjectionInventory,
): KotlinProjectionFile {
    val fileSpec = authoringSupportFileSpec("AuthoringMetadataTypeMappingHelper")
        .addImport("io.github.composefluent.winrt.runtime", "ComWrappersSupport")
        .addType(
            TypeSpec.objectBuilder("AuthoringMetadataTypeMappingHelper")
                .addModifiers(KModifier.INTERNAL)
                .addProperty(
                    stringListProperty(
                        "AUTHORING_METADATA_MAPPINGS",
                        inventory.authoredMetadataTypeMappings
                            .map { "${it.projectedTypeName}->${it.metadataTypeName}" },
                    ),
                )
                .addProperty(
                    PropertySpec.builder("AUTHORING_METADATA_MAPPING_TABLE", Map::class.asClassName().parameterizedBy(stringTypeName(), stringTypeName()))
                        .addModifiers(KModifier.PRIVATE)
                        .initializer("AUTHORING_METADATA_MAPPINGS.toArrowMap()")
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("initialize")
                        .addCode(
                            CodeBlock.of(
                                "if (AUTHORING_METADATA_MAPPING_TABLE.isNotEmpty()) {\n⇥ComWrappersSupport.registerAuthoringMetadataTypeMappings(AUTHORING_METADATA_MAPPING_TABLE)\n⇤}\n",
                            ),
                        )
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("getMetadataTypeMapping")
                        .addParameter("projectedTypeName", String::class)
                        .returns(String::class.asClassName().copy(nullable = true))
                        .addStatement("return AUTHORING_METADATA_MAPPING_TABLE[projectedTypeName]")
                        .build(),
                )
                .addFunction(toArrowMapFunction())
                .build(),
        )
        .build()
    return supportFile("AuthoringMetadataTypeMappingHelper.kt", fileSpec)
}

internal fun KotlinProjectionSupportRenderer.renderAuthoringWrapperPlan(
    entries: List<Pair<KotlinTypeProjectionPlan, WinRTAuthoredMetadataTypeMapping>>,
): KotlinProjectionFile {
    val entryClass = ClassName(SUPPORT_PACKAGE, "AuthoringWrapperEntry")
    val objectBuilder = TypeSpec.objectBuilder("WinRTAuthoringWrapperPlan")
        .addModifiers(KModifier.INTERNAL)
        .addProperty(
            PropertySpec.builder("WRAPPERS", List::class.asClassName().parameterizedBy(entryClass))
                .addJvmFieldAnnotation()
                .initializer(authoringWrapperEntriesCode(entries, entryClass))
                .build(),
        )
        .addProperty(
            PropertySpec.builder("WRAPPERS_BY_PROJECTED_TYPE", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                .addJvmFieldAnnotation()
                .initializer("WRAPPERS.associateBy({ it.projectedTypeName })")
                .build(),
        )
        .addFunction(
            FunSpec.builder("wrapperForProjectedType")
                .addParameter("projectedTypeName", String::class)
                .returns(entryClass.copy(nullable = true))
                .addStatement("return WRAPPERS_BY_PROJECTED_TYPE[projectedTypeName]")
                .build(),
        )
    val fileSpec = authoringSupportFileSpec("WinRTAuthoringWrapperPlan")
        .addType(
            dataClass(
                className = "AuthoringWrapperEntry",
                fields = listOf(
                    "projectedTypeName" to stringTypeName(),
                    "metadataTypeName" to stringTypeName(),
                    "kind" to stringTypeName(),
                    "defaultInterfaceName" to stringTypeName().copy(nullable = true),
                    "implementedInterfaceNames" to stringListTypeName(),
                    "factoryMemberNames" to stringListTypeName(),
                    "composableBaseTypeName" to stringTypeName().copy(nullable = true),
                ),
            ),
        )
        .addType(objectBuilder.build())
        .build()
    return supportFile("WinRTAuthoringWrapperPlan.kt", fileSpec)
}

internal fun KotlinProjectionSupportRenderer.renderAuthoringAbiClassPlan(
    entries: List<KotlinTypeProjectionPlan>,
    semanticHelpers: WinRTMetadataSemanticHelpers,
): KotlinProjectionFile {
    val entryClass = ClassName(SUPPORT_PACKAGE, "AuthoringAbiClassEntry")
    val fileSpec = authoringSupportFileSpec("WinRTAuthoringAbiClassPlan")
        .addType(
            dataClass(
                className = "AuthoringAbiClassEntry",
                fields = listOf(
                    "projectedTypeName" to stringTypeName(),
                    "abiTypeName" to stringTypeName(),
                    "ccwTypeName" to stringTypeName(),
                    "defaultInterfaceName" to stringTypeName().copy(nullable = true),
                    "defaultInterfaceIsExclusiveTo" to Boolean::class.asClassName(),
                    "marshalerFamily" to stringTypeName(),
                    "operations" to stringListTypeName(),
                ),
            ),
        )
        .addType(
            TypeSpec.objectBuilder("WinRTAuthoringAbiClassPlan")
                .addModifiers(KModifier.INTERNAL)
                .addProperty(
                    PropertySpec.builder("ABI_OPERATIONS", stringListTypeName())
                        .addJvmFieldAnnotation()
                        .initializer(stringListCode(AUTHORING_ABI_OPERATIONS))
                        .build(),
                )
                .addProperty(
                    PropertySpec.builder("CLASSES", List::class.asClassName().parameterizedBy(entryClass))
                        .addJvmFieldAnnotation()
                        .initializer(authoringAbiClassEntriesCode(entries, semanticHelpers, entryClass))
                        .build(),
                )
                .addProperty(
                    PropertySpec.builder("CLASSES_BY_PROJECTED_TYPE", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                        .addJvmFieldAnnotation()
                        .initializer("CLASSES.associateBy({ it.projectedTypeName })")
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("abiClassForProjectedType")
                        .addParameter("projectedTypeName", String::class)
                        .returns(entryClass.copy(nullable = true))
                        .addStatement("return CLASSES_BY_PROJECTED_TYPE[projectedTypeName]")
                        .build(),
                )
                .build(),
        )
        .build()
    return supportFile("WinRTAuthoringAbiClassPlan.kt", fileSpec)
}

internal fun KotlinProjectionSupportRenderer.renderAuthoringWrappers(
    entries: List<KotlinTypeProjectionPlan>,
): KotlinProjectionFile {
    val fileBuilder = authoringSupportFileSpec("WinRTAuthoringWrappers")
    entries.forEach { plan ->
        fileBuilder.addType(authoringWrapperObject(plan))
    }
    fileBuilder.addType(
        TypeSpec.objectBuilder("WinRTAuthoringWrappers")
            .addModifiers(KModifier.INTERNAL)
            .addFunction(authoringWrapperLookupFunction(entries))
            .build(),
    )
    return supportFile("WinRTAuthoringWrappers.kt", fileBuilder.build())
}

internal fun KotlinProjectionSupportRenderer.renderAuthoringAbiClasses(
    entries: List<KotlinTypeProjectionPlan>,
): KotlinProjectionFile {
    val fileBuilder = authoringSupportFileSpec("WinRTAuthoringAbiClasses")
    entries.forEach { plan ->
        fileBuilder.addType(authoringAbiClassObject(plan))
    }
    fileBuilder.addType(
        TypeSpec.objectBuilder("WinRTAuthoringAbiClasses")
            .addModifiers(KModifier.INTERNAL)
            .addFunction(authoringAbiClassFromAbiLookupFunction(entries))
            .build(),
    )
    return supportFile("WinRTAuthoringAbiClasses.kt", fileBuilder.build())
}

internal fun KotlinProjectionSupportRenderer.renderAuthoringCustomQueryInterfacePlan(
    entries: List<KotlinTypeProjectionPlan>,
    semanticHelpers: WinRTMetadataSemanticHelpers,
): KotlinProjectionFile {
    val entryClass = ClassName(SUPPORT_PACKAGE, "AuthoringCustomQueryInterfaceEntry")
    val fileSpec = authoringSupportFileSpec("WinRTAuthoringCustomQueryInterfacePlan")
        .addType(
            dataClass(
                className = "AuthoringCustomQueryInterfaceEntry",
                fields = listOf(
                    "projectedTypeName" to stringTypeName(),
                    "visibility" to stringTypeName(),
                    "overridableModifier" to stringTypeName(),
                    "overridableInterfaceNames" to stringListTypeName(),
                    "delegatesToBase" to Boolean::class.asClassName(),
                    "notHandledInterfaceNames" to stringListTypeName(),
                    "forwardTarget" to stringTypeName(),
                ),
            ),
        )
        .addType(
            TypeSpec.objectBuilder("WinRTAuthoringCustomQueryInterfacePlan")
                .addModifiers(KModifier.INTERNAL)
                .addProperty(
                    PropertySpec.builder("NOT_HANDLED_INTERFACE_NAMES", stringListTypeName())
                        .addJvmFieldAnnotation()
                        .initializer(stringListCode(AUTHORING_CUSTOM_QI_NOT_HANDLED_INTERFACES))
                        .build(),
                )
                .addProperty(
                    PropertySpec.builder("ENTRIES", List::class.asClassName().parameterizedBy(entryClass))
                        .addJvmFieldAnnotation()
                        .initializer(authoringCustomQiEntriesCode(entries, semanticHelpers, entryClass))
                        .build(),
                )
                .addProperty(
                    PropertySpec.builder("ENTRIES_BY_PROJECTED_TYPE", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                        .addJvmFieldAnnotation()
                        .initializer("ENTRIES.associateBy({ it.projectedTypeName })")
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("customQueryInterfaceForProjectedType")
                        .addParameter("projectedTypeName", String::class)
                        .returns(entryClass.copy(nullable = true))
                        .addStatement("return ENTRIES_BY_PROJECTED_TYPE[projectedTypeName]")
                        .build(),
                )
                .build(),
        )
        .build()
    return supportFile("WinRTAuthoringCustomQueryInterfacePlan.kt", fileSpec)
}

internal fun KotlinProjectionSupportRenderer.renderAuthoringActivationFactoryPlan(
    entries: List<KotlinTypeProjectionPlan>,
    semanticHelpers: WinRTMetadataSemanticHelpers,
): KotlinProjectionFile {
    val entryClass = ClassName(SUPPORT_PACKAGE, "AuthoringActivationFactoryEntry")
    val fileSpec = authoringSupportFileSpec("WinRTAuthoringActivationFactoryPlan")
        .addType(
            dataClass(
                className = "AuthoringActivationFactoryEntry",
                fields = listOf(
                    "projectedTypeName" to stringTypeName(),
                    "serverFactoryTypeName" to stringTypeName(),
                    "isActivatable" to Boolean::class.asClassName(),
                    "implementsIActivationFactory" to Boolean::class.asClassName(),
                    "factoryInterfaceNames" to stringListTypeName(),
                    "activatableFactoryInterfaceNames" to stringListTypeName(),
                    "staticFactoryInterfaceNames" to stringListTypeName(),
                    "activatableFactoryMemberNames" to stringListTypeName(),
                    "staticFactoryMemberNames" to stringListTypeName(),
                    "composableFactoryMemberNames" to stringListTypeName(),
                    "makeMethod" to stringTypeName(),
                    "activateInstanceBehavior" to stringTypeName(),
                    "runClassConstructorTypeName" to stringTypeName(),
                ),
            ),
        )
        .addType(
            TypeSpec.objectBuilder("WinRTAuthoringActivationFactoryPlan")
                .addModifiers(KModifier.INTERNAL)
                .addProperty(
                    PropertySpec.builder("FACTORIES", List::class.asClassName().parameterizedBy(entryClass))
                        .addJvmFieldAnnotation()
                        .initializer(authoringActivationFactoryEntriesCode(entries, semanticHelpers, entryClass))
                        .build(),
                )
                .addProperty(
                    PropertySpec.builder("FACTORIES_BY_PROJECTED_TYPE", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                        .addJvmFieldAnnotation()
                        .initializer("FACTORIES.associateBy({ it.projectedTypeName })")
                        .build(),
                )
                .addProperty(
                    PropertySpec.builder("FACTORIES_BY_SERVER_TYPE", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                        .addJvmFieldAnnotation()
                        .initializer("FACTORIES.associateBy({ it.serverFactoryTypeName })")
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("factoryForProjectedType")
                        .addParameter("projectedTypeName", String::class)
                        .returns(entryClass.copy(nullable = true))
                        .addStatement("return FACTORIES_BY_PROJECTED_TYPE[projectedTypeName]")
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("factoryForServerType")
                        .addParameter("serverFactoryTypeName", String::class)
                        .returns(entryClass.copy(nullable = true))
                        .addStatement("return FACTORIES_BY_SERVER_TYPE[serverFactoryTypeName]")
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("installActivationFactories")
                        .addParameter("install", Function1::class.asClassName().parameterizedBy(entryClass, UNIT))
                        .addStatement("FACTORIES.forEach(install)")
                        .build(),
                )
                .build(),
        )
        .build()
    return supportFile("WinRTAuthoringActivationFactoryPlan.kt", fileSpec)
}

private fun KotlinProjectionSupportRenderer.toArrowMapFunction(): FunSpec =
    FunSpec.builder("toArrowMap")
        .addModifiers(KModifier.PRIVATE)
        .receiver(stringListTypeName())
        .returns(Map::class.asClassName().parameterizedBy(stringTypeName(), stringTypeName()))
        .addCode(
            "return mapNotNull { entry ->\n" +
                "    val separator = entry.indexOf(\"->\")\n" +
                "    if (separator < 0) null else entry.substring(0, separator) to entry.substring(separator + 2)\n" +
                "}.toMap()\n",
        )
        .build()

internal fun KotlinProjectionSupportRenderer.namespaceAdditionEntriesCode(
    inventory: WinRTMetadataProjectionInventory,
    entryClass: ClassName,
): CodeBlock {
    val code = CodeBlock.builder()
    code.add("listOf(\n")
    code.indent()
    inventory.namespaceAdditions.forEach { addition ->
        code.add("%T(\n", entryClass)
        code.indent()
        code.add("namespace = %S,\n", addition.namespace)
        code.add("kind = %S,\n", addition.kind.name)
        code.add("sourceFiles = %L,\n", stringListCode(addition.sourceFiles))
        code.add("generatedTypeNames = %L,\n", stringListCode(addition.generatedTypeNames))
        code.unindent()
        code.add("),\n")
    }
    code.unindent()
    code.add(")")
    return code.build()
}

private fun KotlinProjectionSupportRenderer.authoringWrapperEntriesCode(
    entries: List<Pair<KotlinTypeProjectionPlan, WinRTAuthoredMetadataTypeMapping>>,
    entryClass: ClassName,
): CodeBlock {
    val code = CodeBlock.builder()
    code.add("listOf(\n")
    code.indent()
    entries.forEach { (plan, mapping) ->
        code.add("%T(\n", entryClass)
        code.indent()
        code.add("projectedTypeName = %S,\n", mapping.projectedTypeName)
        code.add("metadataTypeName = %S,\n", mapping.metadataTypeName)
        code.add("kind = %S,\n", plan.type.kind.name)
        code.add("defaultInterfaceName = %L,\n", nullableStringCode(plan.type.defaultInterfaceName))
        code.add("implementedInterfaceNames = %L,\n", stringListCode(plan.type.implementedInterfaces.map { it.interfaceName }))
        code.add("factoryMemberNames = %L,\n", stringListCode(plan.moduleActivationAndAuthoringDescriptor?.factoryMemberNames.orEmpty()))
        code.add("composableBaseTypeName = %L,\n", nullableStringCode(plan.type.baseTypeName))
        code.unindent()
        code.add("),\n")
    }
    code.unindent()
    code.add(")")
    return code.build()
}

private fun KotlinProjectionSupportRenderer.authoringAbiClassEntriesCode(
    entries: List<KotlinTypeProjectionPlan>,
    semanticHelpers: WinRTMetadataSemanticHelpers,
    entryClass: ClassName,
): CodeBlock {
    val code = CodeBlock.builder()
    code.add("listOf(\n")
    code.indent()
    entries.forEach { plan ->
        val defaultInterface = plan.type.defaultInterfaceName?.let { semanticHelpers.resolveType(WinRTTypeRef.fromDisplayName(it), plan.type.namespace) }
        val defaultInterfaceIsExclusiveTo = defaultInterface?.isExclusiveTo == true
        code.add("%T(\n", entryClass)
        code.indent()
        code.add("projectedTypeName = %S,\n", plan.type.qualifiedName)
        code.add("abiTypeName = %S,\n", "ABI.${plan.type.qualifiedName}")
        code.add("ccwTypeName = %S,\n", "ABI.${plan.type.qualifiedName}")
        code.add("defaultInterfaceName = %L,\n", nullableStringCode(plan.type.defaultInterfaceName))
        code.add("defaultInterfaceIsExclusiveTo = %L,\n", defaultInterfaceIsExclusiveTo)
        code.add("marshalerFamily = %S,\n", if (defaultInterfaceIsExclusiveTo) "MarshalInspectable" else "MarshalInterface")
        code.add("operations = ABI_OPERATIONS,\n")
        code.unindent()
        code.add("),\n")
    }
    code.unindent()
    code.add(")")
    return code.build()
}

private fun KotlinProjectionSupportRenderer.authoringCustomQiEntriesCode(
    entries: List<KotlinTypeProjectionPlan>,
    semanticHelpers: WinRTMetadataSemanticHelpers,
    entryClass: ClassName,
): CodeBlock {
    val code = CodeBlock.builder()
    code.add("listOf(\n")
    code.indent()
    entries.forEach { plan ->
        val descriptor = semanticHelpers.customQueryInterfaceDescriptor(plan.type)
        code.add("%T(\n", entryClass)
        code.indent()
        code.add("projectedTypeName = %S,\n", descriptor.classTypeName)
        code.add("visibility = %S,\n", descriptor.visibility)
        code.add("overridableModifier = %S,\n", descriptor.overridableModifier)
        code.add("overridableInterfaceNames = %L,\n", stringListCode(descriptor.overridableInterfaceNames))
        code.add("delegatesToBase = %L,\n", descriptor.delegatesToBase)
        code.add("notHandledInterfaceNames = NOT_HANDLED_INTERFACE_NAMES,\n")
        code.add("forwardTarget = %S,\n", "NativeObject.TryAs")
        code.unindent()
        code.add("),\n")
    }
    code.unindent()
    code.add(")")
    return code.build()
}

private fun KotlinProjectionSupportRenderer.authoringActivationFactoryEntriesCode(
    entries: List<KotlinTypeProjectionPlan>,
    semanticHelpers: WinRTMetadataSemanticHelpers,
    entryClass: ClassName,
): CodeBlock {
    val code = CodeBlock.builder()
    code.add("listOf(\n")
    code.indent()
    entries.forEach { plan ->
        val factory = plan.factorySurfaceDescriptor ?: semanticHelpers.factorySurfaceDescriptor(plan.type)
        val isActivatable = authoredRuntimeClassHasDefaultActivation(plan, semanticHelpers)
        val activatableInterfaces = factory.constructorFactories
        val staticInterfaces = factory.staticMemberTargets
        val composableInterfaces = factory.composableFactories
        code.add("%T(\n", entryClass)
        code.indent()
        code.add("projectedTypeName = %S,\n", plan.type.qualifiedName)
        code.add("serverFactoryTypeName = %S,\n", "ABI.${plan.type.qualifiedName}ServerActivationFactory")
        code.add("isActivatable = %L,\n", isActivatable)
        code.add("implementsIActivationFactory = true,\n")
        code.add("factoryInterfaceNames = %L,\n", stringListCode((activatableInterfaces + staticInterfaces + composableInterfaces).distinct()))
        code.add("activatableFactoryInterfaceNames = %L,\n", stringListCode(activatableInterfaces))
        code.add("staticFactoryInterfaceNames = %L,\n", stringListCode(staticInterfaces))
        code.add("activatableFactoryMemberNames = %L,\n", stringListCode(authoringFactoryMemberReferences(plan, activatableInterfaces)))
        code.add("staticFactoryMemberNames = %L,\n", stringListCode(authoringFactoryMemberReferences(plan, staticInterfaces)))
        code.add("composableFactoryMemberNames = %L,\n", stringListCode(authoringFactoryMemberReferences(plan, composableInterfaces)))
        code.add("makeMethod = %S,\n", "MarshalInspectable.CreateMarshaler2(IID.IActivationFactory).Detach")
        code.add("activateInstanceBehavior = %S,\n", if (isActivatable) "newProjectedInstanceToMarshalInspectable" else "notImplemented")
        code.add("runClassConstructorTypeName = %S,\n", plan.type.qualifiedName)
        code.unindent()
        code.add("),\n")
    }
    code.unindent()
    code.add(")")
    return code.build()
}

internal fun KotlinProjectionSupportRenderer.authoredRuntimeClassHasDefaultActivation(
    plan: KotlinTypeProjectionPlan,
    semanticHelpers: WinRTMetadataSemanticHelpers,
): Boolean =
    !semanticHelpers.isStatic(plan.type) &&
        plan.type.activation.isActivatable &&
        plan.type.activation.activatableFactoryInterfaceName == null

private fun KotlinProjectionSupportRenderer.authoringFactoryMemberReferences(
    plan: KotlinTypeProjectionPlan,
    interfaceNames: List<String>,
): List<String> =
    interfaceNames
        .flatMap { interfaceName ->
            val interfaceType = plan.typesByQualifiedName[interfaceName]
                ?: plan.typesByQualifiedName[interfaceName.substringBefore('<').removeSuffix("?")]
                ?: throw IllegalArgumentException(
                    "Support renderer requires authored runtime class ${plan.type.qualifiedName} factory interface $interfaceName to be present before rendering authoring activation factory members.",
                )
            buildList {
                interfaceType.methods.forEach { add("$interfaceName.${it.name}") }
                interfaceType.properties.forEach { add("$interfaceName.${it.name}") }
                interfaceType.events.forEach { add("$interfaceName.${it.name}") }
            }
        }
        .distinct()
        .sorted()

internal fun KotlinProjectionSupportRenderer.authoringModuleActivationFactoryEntriesCode(
    entries: List<KotlinTypeProjectionPlan>,
    entryClass: ClassName,
): CodeBlock {
    val code = CodeBlock.builder()
    code.add("listOf(\n")
    code.indent()
    entries.forEach { plan ->
        code.add("%T(\n", entryClass)
        code.indent()
        code.add("runtimeClassName = %S,\n", plan.type.qualifiedName)
        code.add("serverFactoryTypeName = %S,\n", "ABI.${plan.type.qualifiedName}ServerActivationFactory")
        code.unindent()
        code.add("),\n")
    }
    code.unindent()
    code.add(")")
    return code.build()
}

internal fun KotlinProjectionSupportRenderer.nullableStringCode(value: String?): CodeBlock =
    value?.let { CodeBlock.of("%S", it) } ?: CodeBlock.of("null")
