package io.github.composefluent.winrt.projections.generator


import io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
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
            addKdoc(kdoc(plan.type))
            addAnnotations(declarationAnnotations(plan.type, attributes = plan.projectedAttributes))
            addAttributeTargets(plan)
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
            if (documentation["T:${plan.type.qualifiedName}"] == null) addKdoc("attribute WinRT class shell\n")
        }
        .build()

internal fun WinRTTypeDefinition.attributeConstructor(): WinRTMethodDefinition? =
    methods.filter { it.name == ".ctor" }
        .maxWithOrNull(compareBy<WinRTMethodDefinition>({ it.parameters.size }, { -(it.methodRowId ?: Int.MAX_VALUE) }))

private fun KotlinProjectionRenderer.attributeConstructorParameters(plan: KotlinTypeProjectionPlan): List<ParameterSpec> {
    val primaryCtorParameters = plan.type.attributeConstructor()?.parameters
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
    return (primaryCtorParameters + optionalFieldParameters + optionalPropertyParameters).distinctBy { it.name }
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
        return if (elementType is ClassName && elementType != String::class.asClassName()) {
            ClassName("kotlin", elementType.simpleName + "Array")
        } else Array::class.asClassName().parameterizedBy(elementType)
    }
    winRTFundamentalTypeForName(trimmed)?.let { fundamentalType ->
        return fundamentalType.toAttributeParameterTypeName()
    }
    if (isWinRTTypeTypeName(trimmed)) return KCLASS_STAR_TYPE_NAME
    return projectionTypesByQualifiedName[trimmed]?.enumUnderlyingType?.let(::resolveIntegralTypeName)
        ?: Long::class.asClassName()
}

private fun KotlinProjectionRenderer.attributeParameterDefaultValue(typeName: String): CodeBlock? {
    val trimmed = typeName.trim()
    if (trimmed.startsWith("Array<") && trimmed.endsWith(">")) {
        return CodeBlock.of("[]")
    }
    winRTFundamentalTypeForName(trimmed)?.let { fundamentalType ->
        return fundamentalType.toAttributeParameterDefaultValue()
    }
    if (isWinRTTypeTypeName(trimmed)) return CodeBlock.of("Any::class")
    return attributeIntegralLiteral(0, projectionTypesByQualifiedName[trimmed]?.enumUnderlyingType)
}

internal fun attributeIntegralLiteral(value: Long, underlying: WinRTIntegralType?): CodeBlock =
    CodeBlock.of("%L", when (underlying) {
        WinRTIntegralType.Int8 -> value.toByte().toString()
        WinRTIntegralType.UInt8 -> value.toUByte().toString() + "u"
        WinRTIntegralType.Int16 -> value.toShort().toString()
        WinRTIntegralType.UInt16 -> value.toUShort().toString() + "u"
        WinRTIntegralType.Int32 -> value.toInt().toString()
        WinRTIntegralType.UInt32 -> value.toUInt().toString() + "u"
        WinRTIntegralType.UInt64 -> value.toULong().toString() + "uL"
        WinRTIntegralType.Int64, null -> if (value == Long.MIN_VALUE) "kotlin.Long.MIN_VALUE" else value.toString() + "L"
    })

private fun TypeSpec.Builder.addAttributeTargets(plan: KotlinTypeProjectionPlan) {
    addAnnotation(AnnotationSpec.builder(ClassName("kotlin.annotation", "Retention"))
        .addMember("%T.BINARY", AnnotationRetention::class).build())
    val usage = plan.projectedAttributes.firstOrNull { it.projectedTypeName == "System.AttributeUsage" } ?: return
    if (usage.allowsMultipleApplications()) {
        addAnnotation(ClassName("kotlin.annotation", "Repeatable"))
    }
    val target = usage.arguments.firstOrNull()
    val mask = when (target) {
        is WinRTCustomAttributeValue.EnumValue -> target.value
        is WinRTCustomAttributeValue.IntegralValue -> target.value
        else -> return
    }
    // WinRT AttributeTargets and CLR AttributeTargets use different bit assignments.
    val clr = (target as? WinRTCustomAttributeValue.EnumValue)?.enumTypeName == "System.AttributeTargets"
    val targets = buildList {
        if (mask and (if (clr) 0x141cL else 0x2613L) != 0L) add("CLASS")
        if (!clr && mask and 0x800L != 0L) add("TYPE")
        if (mask and 0x40L != 0L) add("FUNCTION")
        if (mask and (if (clr) 0x380L else 0x10cL) != 0L) add("PROPERTY")
        if (mask and (if (clr) 0x100L else 0x8L) != 0L) add("FIELD")
        if (mask and (if (clr) 0x800L else 0x80L) != 0L) add("VALUE_PARAMETER")
        if (clr && mask and 0x20L != 0L) add("CONSTRUCTOR")
    }
    if (targets.isNotEmpty()) {
        val annotation = AnnotationSpec.builder(ClassName("kotlin.annotation", "Target"))
        for (name in targets) annotation.addMember("%T.%L", AnnotationTarget::class, name)
        addAnnotation(annotation.build())
    }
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
            if (documentation["T:${plan.type.qualifiedName}"] == null) addKdoc("static WinRT class shell\n")
            val staticMethods = plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedStaticMethod)
            val staticProperties = plan.type.properties.filter { it.isStatic }
            val staticEvents = plan.type.events.filter { it.isStatic }
            if (staticMethods.isNotEmpty() || staticProperties.isNotEmpty() || staticEvents.isNotEmpty() ||
                KotlinProjectionCompanionKind.Metadata in plan.companionKinds) {
                addType(buildMetadataCompanionShell(plan, staticMethods, staticProperties, staticEvents))
            }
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
            addType(enumMetadata(plan, underlyingType, flags = false))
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
                    .addStatement("return hasFlag(flag)")
                    .build(),
            )
            addFunction(
                FunSpec.builder("hasFlag")
                    .addParameter("flag", resolveTypeName(plan.type.qualifiedName))
                    .returns(Boolean::class)
                    .addStatement("val masked = abiValue and flag.abiValue")
                    .addStatement("return masked == flag.abiValue")
                    .build(),
            )
            val type = resolveTypeName(plan.type.qualifiedName)
            fun binary(name: String, operation: String, modifier: KModifier) {
                addFunction(FunSpec.builder(name).addModifiers(modifier)
                    .addParameter("other", type).returns(type)
                    .addStatement("return %T(abiValue %L)", type, operation).build())
            }
            binary("or", "or other.abiValue", KModifier.INFIX)
            binary("and", "and other.abiValue", KModifier.INFIX)
            binary("xor", "xor other.abiValue", KModifier.INFIX)
            binary("plus", "or other.abiValue", KModifier.OPERATOR)
            binary("minus", "and other.abiValue.inv()", KModifier.OPERATOR)
            addFunction(FunSpec.builder("inv").returns(type)
                .addStatement("return %T(abiValue.inv())", type).build())
            addProperty(PropertySpec.builder("isEmpty", Boolean::class)
                .getter(FunSpec.getterBuilder().addStatement("return abiValue == 0u").build()).build())
            addType(enumMetadata(plan, WinRTIntegralType.UInt32, flags = true))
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

private fun KotlinProjectionRenderer.enumMetadata(
    plan: KotlinTypeProjectionPlan,
    underlyingType: WinRTIntegralType,
    flags: Boolean,
): TypeSpec {
    val enumType = resolveTypeName(plan.type.qualifiedName)
    val abiType = resolveIntegralTypeName(underlyingType)
    val argument = if (flags) "flags" else "value"
    val metadata = TypeSpec.companionObjectBuilder("Metadata")
        .addProperty(PropertySpec.builder("TYPE_NAME", String::class)
            .addModifiers(KModifier.CONST).initializer("%S", plan.type.qualifiedName).build())
    val values = CodeBlock.builder().add("arrayOf(")
    val lookup = FunSpec.builder("valueOfOrNull").addParameter("name", String::class)
        .returns(enumType.copy(nullable = true))
    val seen = hashSetOf<ULong>()
    plan.type.enumMembers.forEachIndexed { index, member ->
        val name = enumConstantName(member.name)
        metadata.addProperty(PropertySpec.builder(name, enumType)
            .addKdoc(kdoc(member))
            .addAnnotations(declarationAnnotations(member))
            .addAnnotation(AnnotationSpec.builder(WINRT_ENUM_CONSTANT_CLASS_NAME)
                .useSiteTarget(AnnotationSpec.UseSiteTarget.GET)
                .addMember("valueBits = %LL", member.valueBits.toLong()).build())
            .getter(FunSpec.getterBuilder().addStatement("return %T(%L)", enumType,
                integralLiteral(member.valueBits, underlyingType)).build()).build())
        if (index > 0) values.add(", ")
        values.add("%N", name)
        // An alias can have a different name but the same bits as the first constant.
        if (!seen.add(member.valueBits)) lookup.addStatement("if (name == %S) return·%N", member.name, name)
    }
    values.add(")")
    lookup.addStatement("return %T.enumValueOfOrNull(enumEntries, name)", PROJECTIONS_CLASS_NAME)
    // In a closed Native application the registration can own the array directly
    // when neither helper is called. Full projections always publish both helpers.
    val entriesUsed = retainsStaticMember(plan, "entries")
    val lookupUsed = retainsStaticMember(plan, "valueOfOrNull")
    val entries = if (entriesUsed || lookupUsed) {
        metadata.addProperty(PropertySpec.builder("enumEntries", ClassName("kotlin", "Array").parameterizedBy(enumType))
            .addModifiers(KModifier.PRIVATE).initializer(values.build()).build())
        CodeBlock.of("enumEntries")
    } else values.build()
    if (entriesUsed) {
        metadata.addProperty(PropertySpec.builder("entries", ClassName("kotlin.collections", "List").parameterizedBy(enumType))
            .getter(FunSpec.getterBuilder().addStatement("return %T.enumEntries(enumEntries)", PROJECTIONS_CLASS_NAME).build()).build())
    }
    if (lookupUsed) metadata.addFunction(lookup.build())
    return metadata
        .addInitializerBlock(renderEnumRegistration(plan, underlyingType, entries))
        .addFunction(FunSpec.builder("fromAbi").addParameter("abiValue", abiType).returns(enumType)
            .addStatement("return %T(abiValue)", enumType).build())
        .addFunction(FunSpec.builder("toAbi").addParameter(argument, enumType).returns(abiType)
            .addStatement("return %L.abiValue", argument).build())
        .build()
}

private fun KotlinProjectionRenderer.renderEnumRegistration(
    plan: KotlinTypeProjectionPlan,
    underlyingType: WinRTIntegralType,
    entries: CodeBlock,
): CodeBlock {
    val enumType = resolveTypeName(plan.type.qualifiedName)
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
        .add("enumEntries = %L,\n", entries)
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
