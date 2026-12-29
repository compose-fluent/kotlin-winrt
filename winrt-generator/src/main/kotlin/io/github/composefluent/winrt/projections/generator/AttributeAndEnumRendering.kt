package io.github.composefluent.winrt.projections.generator


import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.guidSignatureFragment
import io.github.composefluent.winrt.metadata.isWinRTTypeTypeName
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.asClassName

internal fun KotlinProjectionRenderer.buildAttributeClassShell(plan: KotlinTypeProjectionPlan): TypeSpec =
    TypeSpec.annotationBuilder(plan.type.name)
        .apply {
            addModifiers(renderVisibility(plan.visibility))
            addWinRTMetadataIdentity(plan.type)
            val constructorParameters = attributeConstructorParameters(plan)
            if (constructorParameters.isNotEmpty()) {
                primaryConstructor(
                    FunSpec.constructorBuilder()
                        .addParameters(constructorParameters)
                        .build(),
                )
                constructorParameters.forEach { parameter ->
                    addProperty(
                        PropertySpec.builder(parameter.name, parameter.type)
                            .initializer(parameter.name)
                            .build(),
                    )
                }
            }
            addKdoc("attribute WinRT class shell\n")
        }
        .build()

private fun KotlinProjectionRenderer.attributeConstructorParameters(plan: KotlinTypeProjectionPlan): List<ParameterSpec> {
    val primaryCtorParameters = plan.type.methods
        .filter { method -> method.name == ".ctor" && method.isRuntimeSpecialName }
        .maxWithOrNull(compareBy<WinRTMethodDefinition>({ it.parameters.size }, { -(it.methodRowId ?: Int.MAX_VALUE) }))
        ?.parameters
        .orEmpty()
        .mapNotNull { parameter ->
            attributeParameterSpec(parameter.name, parameter.typeName, hasDefault = false)
        }
    val requiredNames = primaryCtorParameters.mapTo(linkedSetOf()) { it.name }
    val optionalFieldParameters = plan.type.fields
        .filterNot { field -> field.isStatic || field.isLiteral || field.name in requiredNames }
        .mapNotNull { field -> attributeParameterSpec(field.name, field.typeName, hasDefault = true) }
    val optionalPropertyParameters = plan.type.properties
        .filterNot { property -> property.isStatic || property.name in requiredNames }
        .mapNotNull { property -> attributeParameterSpec(property.name, property.typeName, hasDefault = true) }
    return primaryCtorParameters + optionalFieldParameters + optionalPropertyParameters
}

private fun KotlinProjectionRenderer.attributeParameterSpec(
    name: String,
    typeName: String,
    hasDefault: Boolean,
): ParameterSpec? {
    val annotationTypeName = attributeParameterTypeName(typeName) ?: return null
    return ParameterSpec.builder(name, annotationTypeName)
        .apply {
            if (hasDefault) {
                defaultValue(attributeParameterDefaultValue(typeName) ?: return null)
            }
        }
        .build()
}

private fun KotlinProjectionRenderer.attributeParameterTypeName(typeName: String): TypeName? {
    val trimmed = typeName.trim()
    if (trimmed.startsWith("Array<") && trimmed.endsWith(">")) {
        val elementType = attributeParameterTypeName(trimmed.substringAfter('<').substringBeforeLast('>')) ?: return null
        return Array::class.asClassName().parameterizedBy(elementType)
    }
    winRTFundamentalTypeForName(trimmed)?.let { fundamentalType ->
        return fundamentalType.toAttributeParameterTypeName()
    }
    return if (isWinRTTypeTypeName(trimmed)) KCLASS_STAR_TYPE_NAME else Long::class.asClassName()
}

private fun KotlinProjectionRenderer.attributeParameterDefaultValue(typeName: String): CodeBlock? {
    val trimmed = typeName.trim()
    if (trimmed.startsWith("Array<") && trimmed.endsWith(">")) {
        return CodeBlock.of("[]")
    }
    winRTFundamentalTypeForName(trimmed)?.let { fundamentalType ->
        return fundamentalType.toAttributeParameterDefaultValue()
    }
    return if (isWinRTTypeTypeName(trimmed)) CodeBlock.of("Any::class") else CodeBlock.of("0L")
}

internal fun KotlinProjectionRenderer.buildStaticClassShell(plan: KotlinTypeProjectionPlan): TypeSpec =
    TypeSpec.classBuilder(plan.type.name)
        .apply {
            applyCommonTypeShape(this, plan)
            addAnnotation(
                AnnotationSpec.builder(Suppress::class)
                    .addMember("%S", "ClassName")
                    .build(),
            )
            addKdoc("static WinRT class shell\n")
            val staticMethods = plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedStaticMethod)
            val staticProperties = plan.type.properties.filter { it.isStatic }
            val staticEvents = plan.type.events.filter { it.isStatic }
            if (staticMethods.isNotEmpty() || staticProperties.isNotEmpty() || staticEvents.isNotEmpty() ||
                KotlinProjectionCompanionKind.Metadata in plan.companionKinds) {
                addType(buildMetadataCompanionShell(plan, staticMethods, staticProperties, staticEvents))
            }
            appendCompanionShells(this, plan, excludeKinds = setOf(KotlinProjectionCompanionKind.Metadata))
        }
        .build()

internal fun KotlinProjectionRenderer.buildEnumShell(plan: KotlinTypeProjectionPlan): TypeSpec =
    if (plan.type.customAttributes.any { it.typeName == "System.FlagsAttribute" }) {
        renderFlagsEnumShell(plan)
    } else {
        renderOpenEnumShell(plan)
    }

private fun KotlinProjectionRenderer.renderOpenEnumShell(plan: KotlinTypeProjectionPlan): TypeSpec {
    val underlyingType = plan.type.enumUnderlyingType
    if (plan.type.kind != WinRTTypeKind.Enum || underlyingType == null) {
        return TypeSpec.classBuilder(plan.type.name)
            .apply {
                applyCommonTypeShape(this, plan)
                if (KotlinProjectionSpecializationKind.ApiContract in plan.specializationKinds) {
                    addKdoc("api contract WinRT declaration shell\n")
                }
            }
            .build()
    }
    val enumTypeName = resolveTypeName(plan.type.qualifiedName)
    val abiTypeName = resolveIntegralTypeName(underlyingType)
    return TypeSpec.classBuilder(plan.type.name)
        .addAnnotation(JVM_INLINE_CLASS_NAME)
        .addModifiers(KModifier.VALUE)
        .apply {
            enumAbiValueInterface(underlyingType)?.let { addSuperinterface(it) }
        }
        .primaryConstructor(
            FunSpec.constructorBuilder()
                .addParameter("abiValue", abiTypeName)
                .build(),
        )
        .addProperty(
            PropertySpec.builder("abiValue", abiTypeName)
                .apply {
                    if (enumAbiValueInterface(underlyingType) != null) {
                        addModifiers(KModifier.OVERRIDE)
                    }
                }
                .initializer("abiValue")
                .build(),
        )
        .apply {
            applyCommonTypeShape(this, plan)
            if (KotlinProjectionSpecializationKind.ApiContract in plan.specializationKinds) {
                addKdoc("api contract WinRT declaration shell\n")
            }
            addFunction(renderEnumToString(plan, underlyingType, flags = false))
            addType(
                TypeSpec.companionObjectBuilder("Metadata")
                    .apply {
                        addProperty(
                            PropertySpec.builder("TYPE_NAME", String::class)
                                .addModifiers(KModifier.CONST)
                                .initializer("%S", plan.type.qualifiedName)
                                .build(),
                        )
                        plan.type.enumMembers.forEach { member ->
                            addProperty(
                                PropertySpec.builder(enumConstantName(member.name), enumTypeName)
                                    .addAnnotation(
                                        AnnotationSpec.builder(WINRT_ENUM_CONSTANT_CLASS_NAME)
                                            .useSiteTarget(AnnotationSpec.UseSiteTarget.GET)
                                            .addMember("valueBits = %LL", member.valueBits.toLong())
                                            .build(),
                                    )
                                    .initializer("%T(%L)", enumTypeName, integralLiteral(member.valueBits, underlyingType))
                                    .build(),
                            )
                        }
                    }
                    .addInitializerBlock(renderEnumRegistration(plan, underlyingType))
                    .addFunction(
                        FunSpec.builder("fromAbi")
                            .addParameter("abiValue", abiTypeName)
                            .returns(enumTypeName)
                            .addCode("return %T(abiValue)\n", enumTypeName)
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("toAbi")
                            .addParameter("value", enumTypeName)
                            .returns(abiTypeName)
                            .addCode("return value.abiValue\n")
                            .build(),
                    )
                    .build(),
            )
        }
        .build()
}

private fun KotlinProjectionRenderer.renderFlagsEnumShell(plan: KotlinTypeProjectionPlan): TypeSpec =
    TypeSpec.classBuilder(plan.type.name)
        .addAnnotation(JVM_INLINE_CLASS_NAME)
        .addModifiers(KModifier.VALUE)
        .addSuperinterface(WINRT_UINT32_ENUM_VALUE_CLASS_NAME)
        .primaryConstructor(
            FunSpec.constructorBuilder()
                .addParameter("abiValue", KOTLIN_UINT_CLASS_NAME)
                .build(),
        )
        .addProperty(
            PropertySpec.builder("abiValue", KOTLIN_UINT_CLASS_NAME)
                .addModifiers(KModifier.OVERRIDE)
                .initializer("abiValue")
                .build(),
        )
        .apply {
            applyCommonTypeShape(this, plan)
            addFunction(renderEnumToString(plan, WinRTIntegralType.UInt32, flags = true))
            addFunction(
                FunSpec.builder("contains")
                    .addModifiers(KModifier.OPERATOR)
                    .addParameter("flag", resolveTypeName(plan.type.qualifiedName))
                    .returns(Boolean::class)
                    .addStatement("val masked = abiValue and flag.abiValue")
                    .addStatement("return masked == flag.abiValue")
                    .build(),
            )
            addFunction(
                FunSpec.builder("hasFlag")
                    .addParameter("flag", resolveTypeName(plan.type.qualifiedName))
                    .returns(Boolean::class)
                    .addCode("return (flag in this)\n")
                    .build(),
            )
            addFunction(
                FunSpec.builder("or")
                    .addModifiers(KModifier.INFIX)
                    .addParameter("other", resolveTypeName(plan.type.qualifiedName))
                    .returns(resolveTypeName(plan.type.qualifiedName))
                    .addCode("return %T(abiValue or other.abiValue)\n", resolveTypeName(plan.type.qualifiedName))
                    .build(),
            )
            addFunction(
                FunSpec.builder("and")
                    .addModifiers(KModifier.INFIX)
                    .addParameter("other", resolveTypeName(plan.type.qualifiedName))
                    .returns(resolveTypeName(plan.type.qualifiedName))
                    .addCode("return %T(abiValue and other.abiValue)\n", resolveTypeName(plan.type.qualifiedName))
                    .build(),
            )
            addType(
                TypeSpec.companionObjectBuilder("Metadata")
                    .apply {
                        addProperty(
                            PropertySpec.builder("TYPE_NAME", String::class)
                                .addModifiers(KModifier.CONST)
                                .initializer("%S", plan.type.qualifiedName)
                                .build(),
                        )
                        plan.type.enumMembers.forEach { member ->
                            addProperty(
                                PropertySpec.builder(enumConstantName(member.name), resolveTypeName(plan.type.qualifiedName))
                                    .addAnnotation(
                                        AnnotationSpec.builder(WINRT_ENUM_CONSTANT_CLASS_NAME)
                                            .useSiteTarget(AnnotationSpec.UseSiteTarget.GET)
                                            .addMember("valueBits = %LL", member.valueBits.toLong())
                                            .build(),
                                    )
                                    .initializer("%T(%L)", resolveTypeName(plan.type.qualifiedName), integralLiteral(member.valueBits, WinRTIntegralType.UInt32))
                                    .build(),
                            )
                        }
                    }
                    .addInitializerBlock(renderEnumRegistration(plan, WinRTIntegralType.UInt32))
                    .addFunction(
                        FunSpec.builder("fromAbi")
                            .addParameter("abiValue", KOTLIN_UINT_CLASS_NAME)
                            .returns(resolveTypeName(plan.type.qualifiedName))
                            .addCode("return %T(abiValue)\n", resolveTypeName(plan.type.qualifiedName))
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("toAbi")
                            .addParameter("flags", resolveTypeName(plan.type.qualifiedName))
                            .returns(KOTLIN_UINT_CLASS_NAME)
                            .addCode("return flags.abiValue\n")
                            .build(),
                    )
                    .build(),
            )
        }
        .build()

/** CsWinRT write_enum emits CLR enums, whose text is the declared name or numeric value. */
private fun KotlinProjectionRenderer.renderEnumToString(plan: KotlinTypeProjectionPlan, underlying: WinRTIntegralType, flags: Boolean): FunSpec {
    val members = plan.type.enumMembers.distinctBy { it.valueBits }
    val body = CodeBlock.builder().beginControlFlow("when (abiValue)")
    members.forEach { member -> body.addStatement("%L -> return %S", integralLiteral(member.valueBits, underlying), member.name) }
    body.endControlFlow()
    if (flags) {
        body.addStatement("var remaining = abiValue")
        body.addStatement("val names = mutableListOf<String>()")
        members.filter { it.valueBits != 0UL }.sortedByDescending { it.valueBits }.forEach { member ->
            val literal = integralLiteral(member.valueBits, underlying)
            body.beginControlFlow("if ((remaining and %L) == %L)", literal, literal)
                .addStatement("names.add(%S)", member.name)
                .addStatement("remaining = remaining and %L.inv()", literal).endControlFlow()
        }
        body.addStatement("if (remaining == 0u && names.isNotEmpty()) return names.asReversed().joinToString(%S)", ", ")
    }
    body.addStatement("return abiValue.toString()")
    return FunSpec.builder("toString").addModifiers(KModifier.OVERRIDE).returns(String::class).addCode(body.build()).build()
}

private fun KotlinProjectionRenderer.renderEnumRegistration(
    plan: KotlinTypeProjectionPlan,
    underlyingType: WinRTIntegralType,
): CodeBlock {
    val enumType = resolveTypeName(plan.type.qualifiedName)
    val enumEntries = if (plan.type.enumMembers.isEmpty()) {
        CodeBlock.of("emptyArray<%T>()", enumType)
    } else {
        CodeBlock.builder()
            .add("arrayOf(")
            .apply {
                plan.type.enumMembers.forEachIndexed { index, member ->
                    if (index > 0) add(", ")
                    add("%L", enumConstantName(member.name))
                }
            }
            .add(")")
            .build()
    }
    val registrationFunction = when (underlyingType) {
        WinRTIntegralType.Int32 -> "registerInt32EnumType"
        WinRTIntegralType.UInt32 -> "registerUInt32EnumType"
        else -> "registerEnumType"
    }
    return CodeBlock.builder()
        .add("%T.%L(\n", PROJECTIONS_CLASS_NAME, registrationFunction)
        .indent()
        .add("type = %T::class,\n", enumType)
        .add("projectedTypeName = %S,\n", plan.type.qualifiedName)
        .add(
            "signature = %S,\n",
            "enum(${plan.type.qualifiedName};${underlyingType.guidSignatureFragment()})",
        )
        .apply {
            if (enumAbiValueInterface(underlyingType) == null) {
                add("abiValue = { value -> value.abiValue.toInt() },\n")
            }
        }
        .add("enumEntries = %L,\n", enumEntries)
        .unindent()
        .add(")\n")
        .build()
}

private fun KotlinProjectionRenderer.enumAbiValueInterface(underlyingType: WinRTIntegralType): TypeName? =
    when (underlyingType) {
        WinRTIntegralType.Int32 -> WINRT_INT32_ENUM_VALUE_CLASS_NAME
        WinRTIntegralType.UInt32 -> WINRT_UINT32_ENUM_VALUE_CLASS_NAME
        else -> null
    }


private val WINRT_ENUM_CONSTANT_CLASS_NAME =
    ClassName("io.github.composefluent.winrt.runtime", "WinRTEnumConstant")

// CsWinRT 3 sealed callbacks leave identity publication to ComWrappers. Keep
// activation and composable/inherited construction on their existing ownership path.
