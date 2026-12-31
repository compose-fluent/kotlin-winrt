package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteAbiTypeKind
import com.squareup.kotlinpoet.MemberName

import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTFundamentalType
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.guidSignatureFragment
import io.github.composefluent.winrt.metadata.isWinRTGuidTypeName
import io.github.composefluent.winrt.metadata.isWinRTObjectTypeName
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeSpec

internal fun KotlinProjectionRenderer.buildStruct(plan: KotlinTypeProjectionPlan): TypeSpec {
    val fields = plan.type.fields.filterNot { it.isStatic || it.isLiteral }
    // CsWinRT code_writers.h: write_struct compares fields and XORs their hashes.
    // Keep wrapped operators inside an expression, including KotlinPoet line breaks.
    val equality = CodeBlock.builder().add("return (other is %T", resolveTypeName(plan.type.qualifiedName))
    val hash = CodeBlock.builder().add("return (")
    fields.forEachIndexed { index, field ->
        val name = field.name.replaceFirstChar(Char::lowercase)
        equality.add(" && this.%N == other.%N", name, name)
        if (index > 0) hash.add(" xor ")
        // Kotlin floating hashes distinguish signed zero; primitive == does not.
        val zero = when (winRTFundamentalTypeForName(field.typeName)) {
            WinRTFundamentalType.Float -> "0f"
            WinRTFundamentalType.Double -> "0.0"
            else -> null
        }
        if (zero == null) {
            hash.add("this.%N.hashCode()", name)
        } else {
            hash.add("(if (this.%N == %L) 0 else this.%N.hashCode())", name, zero, name)
        }
    }
    if (fields.isEmpty()) hash.add("0")
    equality.add(")\n")
    hash.add(")\n")
    // Kotlin supplies componentN, copy (including its defaults) and toString in both
    // projections. Explicit equality and hashing keep WinRT signed-zero semantics.
    val types = fields.map { resolveStructFieldTypeName(plan, it.typeName) }
    val defaults = fields.mapIndexed { index, field ->
        val type = types[index]
        when {
            type.isNullable -> CodeBlock.of("null")
            else -> when (val scalar = winRTFundamentalTypeForName(field.typeName)) {
                WinRTFundamentalType.Int8, WinRTFundamentalType.Int16, WinRTFundamentalType.Int32 -> CodeBlock.of("0")
                WinRTFundamentalType.UInt8, WinRTFundamentalType.UInt16, WinRTFundamentalType.UInt32 -> CodeBlock.of("0u")
                WinRTFundamentalType.UInt64 -> CodeBlock.of("0uL")
                null -> plan.typesByQualifiedName[field.typeName]?.enumUnderlyingType?.let {
                    CodeBlock.of("%T.fromAbi(%L)", type, integralLiteral(0UL, it))
                }
                else -> scalar.toAttributeParameterDefaultValue()
            }
        }
    }
    val defaultable = defaults.none { it == null }
    return TypeSpec.classBuilder(plan.type.name)
        .apply { if (fields.isNotEmpty()) addModifiers(KModifier.DATA) }
        .primaryConstructor(
            FunSpec.constructorBuilder()
                .addParameters(fields.mapIndexed { index, field ->
                    ParameterSpec.builder(field.name.replaceFirstChar(Char::lowercase), types[index])
                        .apply { if (defaultable) defaultValue(requireNotNull(defaults[index])) }.build()
                })
                .build(),
        )
        .apply { applyCommonTypeShape(this, plan, addModifiers = false) }
        .apply {
            fields.forEachIndexed { index, field ->
                addProperty(
                    PropertySpec.builder(field.name.replaceFirstChar(Char::lowercase), types[index])
                        .addKdoc(kdoc(field))
                        .addAnnotations(declarationAnnotations(field))
                        .initializer(field.name.replaceFirstChar(Char::lowercase))
                        .build(),
                )
            }
            addFunction(
                FunSpec.builder("equals")
                    .addModifiers(KModifier.OVERRIDE)
                    .addParameter("other", ANY.copy(nullable = true))
                    .returns(Boolean::class)
                    .addCode(equality.build())
                    .build(),
            )
            addFunction(
                FunSpec.builder("hashCode")
                    .addModifiers(KModifier.OVERRIDE)
                    .returns(Int::class)
                    .addCode(hash.build())
                    .build(),
            )
            if (fields.isEmpty()) {
                addFunction(FunSpec.builder("toString").addModifiers(KModifier.OVERRIDE).returns(String::class)
                    .addStatement("return %S", plan.type.name + "()").build())
            } else {
                addStructConveniences(plan, fields)
                addStructOperators(this, plan, fields)
            }
            renderStructMetadataCompanion(plan)?.let { companion ->
                addType(companion)
            }
        }
        .build()
}

private fun TypeSpec.Builder.addStructConveniences(plan: KotlinTypeProjectionPlan, fields: List<WinRTFieldDefinition>) {
    fun getter(name: String, type: kotlin.reflect.KClass<*>, expression: String) {
        addProperty(PropertySpec.builder(name, type)
            .getter(FunSpec.getterBuilder().addStatement("return %L", expression).build()).build())
    }
    fun uniform(name: String) {
        addFunction(FunSpec.constructorBuilder().addParameter(name, Double::class)
            .callThisConstructor(name, name, name, name).build())
    }
    when (plan.type.qualifiedName) {
        "Microsoft.UI.Xaml.Thickness", "Windows.UI.Xaml.Thickness" -> {
            if (fields.size != 4) return
            uniform("uniformLength")
            addFunction(FunSpec.constructorBuilder().addParameter("horizontal", Double::class)
                .addParameter("vertical", Double::class)
                .callThisConstructor("horizontal", "vertical", "horizontal", "vertical").build())
        }
        "Microsoft.UI.Xaml.CornerRadius", "Windows.UI.Xaml.CornerRadius" -> if (fields.size == 4) uniform("uniformRadius")
        "Microsoft.UI.Xaml.GridLength", "Windows.UI.Xaml.GridLength" -> {
            if (fields.size != 2) return
            addFunction(FunSpec.constructorBuilder().addParameter("pixels", Double::class)
                .callThisConstructor("pixels", "GridUnitType.Pixel").build())
            getter("isAbsolute", Boolean::class, "gridUnitType == GridUnitType.Pixel")
            getter("isAuto", Boolean::class, "gridUnitType == GridUnitType.Auto")
            getter("isStar", Boolean::class, "gridUnitType == GridUnitType.Star")
        }
        "Windows.UI.Color" -> if (fields.size == 4) addFunction(FunSpec.builder("toString").addModifiers(KModifier.OVERRIDE)
            .returns(String::class)
            .addStatement("val digits = %S", "0123456789ABCDEF")
            .addStatement("val chars = CharArray(9)")
            .addStatement("chars[0] = '#'")
            .apply {
                listOf("a", "r", "g", "b").forEachIndexed { index, channel ->
                    addStatement("chars[%L] = digits[%N.toInt() shr 4]", 2 * index + 1, channel)
                    addStatement("chars[%L] = digits[%N.toInt() and 15]", 2 * index + 2, channel)
                }
            }
            .addStatement("return chars.concatToString()")
            .build())
        "Windows.Foundation.Rect", "Windows.Foundation.Size" -> {
            if (fields.size != (if (plan.type.name == "Rect") 4 else 2)) return
            getter("isEmpty", Boolean::class, "width < 0f || height < 0f")
            if (plan.type.name == "Rect") {
                getter("left", Float::class, "x")
                getter("top", Float::class, "y")
                getter("right", Float::class, "x + width")
                getter("bottom", Float::class, "y + height")
                addFunction(FunSpec.builder("contains").addModifiers(KModifier.OPERATOR)
                    .addParameter("point", projectionClassNameForQualifiedName("Windows.Foundation.Point"))
                    .returns(Boolean::class)
                    .addStatement("return !isEmpty && point.x >= left && point.x <= right && point.y >= top && point.y <= bottom")
                    .build())
            }
        }
    }
}

private fun TypeSpec.Builder.addStructFactories(plan: KotlinTypeProjectionPlan, fields: List<WinRTFieldDefinition>) {
    val type = projectionClassNameForQualifiedName(plan.type.qualifiedName)
    when (plan.type.qualifiedName) {
        "Microsoft.UI.Xaml.GridLength", "Windows.UI.Xaml.GridLength" -> {
            if (fields.size != 2) return
            addProperty(PropertySpec.builder("auto", type)
                .getter(FunSpec.getterBuilder().addStatement("return %T(1.0, GridUnitType.Auto)", type).build()).build())
            addFunction(FunSpec.builder("star").returns(type)
                .addParameter(ParameterSpec.builder("value", Double::class).defaultValue("1.0").build())
                .addStatement("return %T(value, GridUnitType.Star)", type).build())
            addFunction(FunSpec.builder("pixel").returns(type).addParameter("value", Double::class)
                .addStatement("return %T(value)", type).build())
        }
        "Windows.UI.Color" -> {
            if (fields.size != 4) return
            val channels = listOf("a", "r", "g", "b").map { ParameterSpec.builder(it, UByte::class).build() }
            addFunction(FunSpec.builder("fromArgb").returns(type).addParameters(channels)
                .addStatement("return %T(a, r, g, b)", type).build())
            addFunction(FunSpec.builder("fromRgb").returns(type).addParameters(channels.drop(1))
                .addStatement("return %T(255u, r, g, b)", type).build())
            addFunction(FunSpec.builder("fromArgb").returns(type).addParameter("argb", UInt::class)
                .addStatement("return %T((argb shr 24).toUByte(), (argb shr 16).toUByte(), (argb shr 8).toUByte(), argb.toUByte())", type)
                .build())
        }
    }
}

internal fun KotlinProjectionRenderer.buildStructMetadataCompanion(plan: KotlinTypeProjectionPlan): TypeSpec? {
    val fields = plan.type.fields.filterNot { it.isStatic || it.isLiteral }
    val fieldSpecs = fields.map { field ->
        nativeStructFieldSpec(field, plan.type.namespace, plan.typesByQualifiedName) ?: return null
    }
    val structTypeName = resolveTypeName(plan.type.qualifiedName)
    val size = plan.type.abiSize?.takeIf { it > 0 }
    val alignment = plan.type.abiAlignment?.takeIf { it > 0 }
    val fieldLayout = plan.type.structFieldLayout(fields)
    val resolved = fieldLayout != StructFieldLayout.Adapter
    val cleanup = fields.mapIndexedNotNull { index, field ->
        nativeStructFieldDisposeAbiCode(field, nativeStructFieldSlice(index, field, "source", resolved), plan.type.namespace, plan.typesByQualifiedName)
    }
    // Resolved layouts already guarantee non-overlap and bounds. Reject
    // any other ownership (interfaces, custom codecs, nested cleanup).
    val hstringMask = if (resolved && size != null && size <= 32 && cleanup.isNotEmpty()) {
        val strings = fields.filter {
            winRTFundamentalTypeForName(it.typeName) == WinRTFundamentalType.String &&
                it.abiSize == 8 && requireNotNull(it.offset) % 8 == 0
        }
        if (strings.size == cleanup.size) strings.fold(0) { mask, field ->
            mask or (1 shl (requireNotNull(field.offset) / 8))
        } else 0
    } else 0
    // A concrete caller can eliminate the projected value across a fixed, ownership-free codec.
    val codecModifiers = if (resolved && plan.type.isBlittable && cleanup.isEmpty()) listOf(KModifier.INLINE) else emptyList()
    val layout = if (resolved) {
        CodeBlock.builder().add("%T.fromMetadata(%L, %L", NATIVE_STRUCT_LAYOUT_CLASS_NAME, size, alignment)
            .apply {
                fields.forEach { field ->
                    add(", %T(%S, %L, %L)", ClassName(NATIVE_STRUCT_LAYOUT_CLASS_NAME.packageName, "NativeStructField"),
                        field.name.replaceFirstChar(Char::lowercase), field.offset, field.abiSize)
                }
            }
            .add(")").build()
    } else {
        CodeBlock.builder().add("%T.sequential(", NATIVE_STRUCT_LAYOUT_CLASS_NAME).apply {
            fieldSpecs.forEachIndexed { index, spec ->
                if (index > 0) add(", ")
                add("%L", spec)
            }
        }.add(")").build()
    }
    return TypeSpec.companionObjectBuilder("Metadata")
        .apply {
            if (size != null && alignment != null) {
                addAnnotation(
                    KotlinProjectionAbiTypeMetadata(
                        abiTypeName = projectionClassName(plan.type.qualifiedName).canonicalName,
                        kind = WinRTProjectionCallSiteAbiTypeKind.STRUCT,
                        carrier = size.win64StructArgumentCarrier(),
                        size = size,
                        alignment = alignment,
                    ).annotationSpec(),
                )
            }
        }
        .apply { addStructFactories(plan, fields) }
        .apply { addStructPresets(this, plan, fields) }
        .addSuperinterface(NATIVE_STRUCT_ADAPTER_CLASS_NAME.parameterizedBy(structTypeName))
        .addProperty(
            PropertySpec.builder("layout", NATIVE_STRUCT_LAYOUT_CLASS_NAME)
                .addModifiers(KModifier.OVERRIDE)
                .initializer(layout)
                .build(),
        )
        .addInitializerBlock(
            CodeBlock.builder()
                .addStatement(
                    "%T.%L(%T::class, %S, %S, this, emptyArray<%T>()::class%L)%L",
                    WINRT_VALUE_BOXING_REGISTRATION_CLASS_NAME,
                    when {
                        hstringMask != 0 -> "registerHStringStruct"
                        fieldLayout == StructFieldLayout.PackedWord -> "registerPackedStruct"
                        resolved && plan.type.isBlittable && cleanup.isEmpty() && size != null && size <= 32 ->
                            "registerBlittableStruct"
                        else -> "registerStruct"
                    },
                    resolveTypeName(plan.type.qualifiedName),
                    plan.type.qualifiedName,
                    nativeStructGuidSignature(plan) ?: error("Struct ${plan.type.qualifiedName} is missing a WinRT GUID signature."),
                    resolveTypeName(plan.type.qualifiedName),
                    if (hstringMask != 0) ", hstringMask = $hstringMask" else "",
                    if (fieldLayout == StructFieldLayout.PackedWord) packedWriter(fields) else CodeBlock.of(""),
                )
                .build(),
        )
        .addFunction(
            FunSpec.builder("read")
                .addModifiers(KModifier.OVERRIDE)
                .addModifiers(codecModifiers)
                .addParameter("source", RAW_ADDRESS_CLASS_NAME)
                .returns(structTypeName)
                .addCode(nativeStructReadCode(plan, fields, resolved))
                .build(),
        )
        .addFunction(
            FunSpec.builder("write")
                .addModifiers(KModifier.OVERRIDE)
                .addModifiers(codecModifiers)
                .addParameter("value", structTypeName)
                .addParameter("destination", RAW_ADDRESS_CLASS_NAME)
                .addCode(nativeStructWriteCode(plan, fields, resolved, cleanup.isNotEmpty()))
                .build(),
        )
        .addFunction(
            FunSpec.builder("fromAbi")
                .addModifiers(codecModifiers)
                .addParameter("source", RAW_ADDRESS_CLASS_NAME)
                .returns(structTypeName)
                .addCode("return read(source)\n")
                .build(),
        )
        .addFunction(
            FunSpec.builder("copyTo")
                .addModifiers(codecModifiers)
                .addParameter("value", structTypeName)
                .addParameter("destination", RAW_ADDRESS_CLASS_NAME)
                .addCode("write(value, destination)\n")
                .build(),
        )
        .addFunction(
            FunSpec.builder("disposeAbi")
                .addModifiers(KModifier.OVERRIDE)
                .addParameter("source", RAW_ADDRESS_CLASS_NAME)
                .apply { cleanup.forEach { addStatement("%L", it) } }
                .build(),
        )
        .build()
}

private fun KotlinProjectionRenderer.nativeStructReadCode(plan: KotlinTypeProjectionPlan, fields: List<WinRTFieldDefinition>, resolved: Boolean): CodeBlock =
    CodeBlock.builder()
        .add("return %T(\n", resolveTypeName(plan.type.qualifiedName))
        .indent()
        .apply {
            fields.forEachIndexed { index, field ->
                add("%L = %L,\n", field.name.replaceFirstChar(Char::lowercase), nativeStructFieldReadCode(field, nativeStructFieldSlice(index, field, "source", resolved), plan.type.namespace, plan.typesByQualifiedName))
            }
        }
        .unindent()
        .add(")\n")
        .build()

// PackedWord guarantees contiguous fundamental fields. Narrow each field before
// shifting so a signed low field cannot overwrite its neighbours.
private fun KotlinProjectionRenderer.packedWriter(fields: List<WinRTFieldDefinition>): CodeBlock =
    CodeBlock.builder().add(" { value -> ").apply {
        fields.forEachIndexed { index, field ->
            if (index != 0) add(".or(")
            val value = CodeBlock.of("value.%N", field.name.replaceFirstChar(Char::lowercase))
            val bits = when (winRTFundamentalTypeForName(field.typeName)) {
                WinRTFundamentalType.Float -> CodeBlock.of("%L.toRawBits().toLong()", value)
                WinRTFundamentalType.Double -> CodeBlock.of("%L.toRawBits()", value)
                else -> CodeBlock.of("%L.toLong()", value)
            }
            val width = requireNotNull(field.abiSize) * 8
            val offset = requireNotNull(field.offset) * 8
            if (fields.size == 1) add("%L", bits)
            else add("((%L and %LL) shl %L)", bits, (1L shl width) - 1, offset)
            if (index != 0) add(")")
        }
    }.add(" }").build()

private fun KotlinProjectionRenderer.nativeStructWriteCode(plan: KotlinTypeProjectionPlan, fields: List<WinRTFieldDefinition>, resolved: Boolean, ownsFields: Boolean): CodeBlock =
    CodeBlock.builder()
        .apply {
            // CsWinRT struct CreateMarshaler rolls back fields acquired before a later failure.
            if (ownsFields) {
                addStatement("%T.zeroBytes(destination, layout.sizeBytes)", PLATFORM_ABI_CLASS_NAME)
                beginControlFlow("try")
            }
            fields.forEachIndexed { index, field ->
                add("%L\n", nativeStructFieldWriteCode(field, "value", nativeStructFieldSlice(index, field, "destination", resolved), plan.type.namespace, plan.typesByQualifiedName))
            }
            if (ownsFields) {
                nextControlFlow("catch (failure: Throwable)")
                beginControlFlow("try")
                addStatement("disposeAbi(destination)")
                nextControlFlow("catch (cleanup: Throwable)")
                addStatement("failure.addSuppressed(cleanup)")
                nextControlFlow("finally")
                addStatement("%T.zeroBytes(destination, layout.sizeBytes)", PLATFORM_ABI_CLASS_NAME)
                endControlFlow()
                addStatement("throw failure")
                endControlFlow()
            }
        }
        .build()

private fun KotlinProjectionRenderer.nativeStructFieldSlice(index: Int, field: WinRTFieldDefinition, base: String, resolved: Boolean): CodeBlock =
    if (resolved) {
        CodeBlock.of("%T.slice(%L, %L, %L)", PLATFORM_ABI_CLASS_NAME, base, field.offset, field.abiSize)
    } else {
        CodeBlock.of("layout.slice(%L, %L)", base, index)
    }

internal fun KotlinProjectionRenderer.enumConstantName(name: String): String =
    when (name) {
        "Metadata", "entries", "enumEntries" -> name + "Value"
        else -> name
    }

internal fun KotlinProjectionRenderer.nativeStructReferenceFieldKind(
    typeName: String,
    currentNamespace: String,
    typesByQualifiedName: Map<String, WinRTTypeDefinition>,
): NativeStructReferenceFieldKind? {
    val rawTypeName = typeName.substringBefore('<').removeSuffix("?")
    if (isWinRTObjectTypeName(rawTypeName)) {
        return NativeStructReferenceFieldKind.InspectableReference
    }
    if (winRTFundamentalTypeForName(rawTypeName) == WinRTFundamentalType.String) {
        return NativeStructReferenceFieldKind.String
    }
    return when (rawTypeName) {
        IINSPECTABLE_REFERENCE_CLASS_NAME.simpleName,
        "io.github.composefluent.winrt.runtime.IInspectableReference" -> NativeStructReferenceFieldKind.InspectableReference
        IUNKNOWN_REFERENCE_CLASS_NAME.simpleName,
        "io.github.composefluent.winrt.runtime.IUnknownReference" -> NativeStructReferenceFieldKind.UnknownReference
        else -> {
            val qualifiedName = when {
                typesByQualifiedName.containsKey(rawTypeName) -> rawTypeName
                currentNamespace.isNotBlank() && typesByQualifiedName.containsKey("$currentNamespace.$rawTypeName") -> "$currentNamespace.$rawTypeName"
                else -> typesByQualifiedName.keys.firstOrNull { it.endsWith(".$rawTypeName") }
            } ?: return null
            when (typesByQualifiedName[qualifiedName]?.kind) {
                WinRTTypeKind.Interface -> NativeStructReferenceFieldKind.ProjectedInterface
                WinRTTypeKind.RuntimeClass -> NativeStructReferenceFieldKind.ProjectedRuntimeClass
                else -> null
            }
        }
    }
}

internal fun WinRTIntegralType.toNativeStructScalarKindName(): String =
    when (this) {
        WinRTIntegralType.Int8,
        WinRTIntegralType.UInt8 -> "INT8"
        WinRTIntegralType.Int16,
        WinRTIntegralType.UInt16 -> "INT16"
        WinRTIntegralType.Int32,
        WinRTIntegralType.UInt32 -> "INT32"
        WinRTIntegralType.Int64,
        WinRTIntegralType.UInt64 -> "INT64"
    }

internal fun WinRTIntegralType.guidSignatureFragment(): String =
    when (this) {
        WinRTIntegralType.Int8 -> "i1"
        WinRTIntegralType.UInt8 -> "u1"
        WinRTIntegralType.Int16 -> "i2"
        WinRTIntegralType.UInt16 -> "u2"
        WinRTIntegralType.Int32 -> "i4"
        WinRTIntegralType.UInt32 -> "u4"
        WinRTIntegralType.Int64 -> "i8"
        WinRTIntegralType.UInt64 -> "u8"
    }

internal fun KotlinProjectionRenderer.customStructAbiForNativeField(typeName: String): KotlinProjectionCustomStructAbi? =
    mappedTypeByAbiName(typeName.substringBefore('<').removeSuffix("?"))
        ?.customStructAbi

internal fun KotlinProjectionRenderer.nativeStructCustomAbiFieldScalarKind(typeName: String): String? {
    val customAbi = customStructAbiForNativeField(typeName) ?: return null
    return when (customAbi.abiArgumentKind) {
        KotlinProjectionComArgumentKind.Int32 -> "INT32"
        KotlinProjectionComArgumentKind.Int64 -> "INT64"
        else -> when (customAbi.sizeBytes) {
            4L -> "INT32"
            8L -> "INT64"
            else -> null
        }
    }
}

internal fun KotlinProjectionRenderer.nativeStructEnumFieldReadCode(
    field: WinRTFieldDefinition,
    slice: CodeBlock,
    currentNamespace: String,
    typesByQualifiedName: Map<String, WinRTTypeDefinition>,
): CodeBlock? {
    val enumType = nativeStructEnumFieldTypeName(field.typeName, currentNamespace, typesByQualifiedName) ?: return null
    val underlyingType = typesByQualifiedName[enumType]?.enumUnderlyingType ?: return null
    return CodeBlock.of("%T.Metadata.fromAbi(%L)", resolveTypeName(enumType), integralPlatformReadExpression(underlyingType, slice))
}

internal fun KotlinProjectionRenderer.nativeStructEnumFieldWriteCode(
    field: WinRTFieldDefinition,
    value: CodeBlock,
    slice: CodeBlock,
    currentNamespace: String,
    typesByQualifiedName: Map<String, WinRTTypeDefinition>,
): CodeBlock? {
    val enumType = nativeStructEnumFieldTypeName(field.typeName, currentNamespace, typesByQualifiedName) ?: return null
    val underlyingType = typesByQualifiedName[enumType]?.enumUnderlyingType ?: return null
    return integralPlatformWriteCode(
        underlyingType,
        slice,
        CodeBlock.of("%T.Metadata.toAbi(%L)", resolveTypeName(enumType), value),
    )
}

private fun KotlinProjectionRenderer.nativeStructEnumFieldTypeName(
    typeName: String,
    currentNamespace: String,
    typesByQualifiedName: Map<String, WinRTTypeDefinition>,
): String? {
    val rawTypeName = typeName.substringBefore('<').removeSuffix("?")
    return when {
        typesByQualifiedName[rawTypeName]?.kind == WinRTTypeKind.Enum -> rawTypeName
        currentNamespace.isNotBlank() && typesByQualifiedName["$currentNamespace.$rawTypeName"]?.kind == WinRTTypeKind.Enum -> "$currentNamespace.$rawTypeName"
        else -> typesByQualifiedName.keys.firstOrNull { it.endsWith(".$rawTypeName") && typesByQualifiedName[it]?.kind == WinRTTypeKind.Enum }
    }
}

internal fun KotlinProjectionRenderer.nativeStructReferenceFieldReadCode(
    field: WinRTFieldDefinition,
    slice: CodeBlock,
    currentNamespace: String,
    typesByQualifiedName: Map<String, WinRTTypeDefinition>,
): CodeBlock? {
    return when (nativeStructReferenceFieldKind(field.typeName, currentNamespace, typesByQualifiedName) ?: return null) {
        NativeStructReferenceFieldKind.String ->
            CodeBlock.of("%T.fromAbi(%T.readPointer(%L))", NATIVE_STRING_MARSHALER_CLASS_NAME, PLATFORM_ABI_CLASS_NAME, slice)
        NativeStructReferenceFieldKind.UnknownReference ->
            CodeBlock.of("%T((%T.readPointer(%L)).asRawComPtr(), preventReleaseOnDispose = true).use { %T(it.acquireOwnedPointer()) }", IUNKNOWN_REFERENCE_CLASS_NAME, PLATFORM_ABI_CLASS_NAME, slice, IUNKNOWN_REFERENCE_CLASS_NAME)
        NativeStructReferenceFieldKind.InspectableReference ->
            CodeBlock.of("%T((%T.readPointer(%L)).asRawComPtr(), %T.IInspectable, preventReleaseOnDispose = true).use { %T(it.acquireOwnedPointer(), %T.IInspectable) }", IUNKNOWN_REFERENCE_CLASS_NAME, PLATFORM_ABI_CLASS_NAME, slice, IID_CLASS_NAME, IINSPECTABLE_REFERENCE_CLASS_NAME, IID_CLASS_NAME)
        NativeStructReferenceFieldKind.ProjectedInterface,
        NativeStructReferenceFieldKind.ProjectedRuntimeClass -> CodeBlock.of(
            "run {\nval __fieldRef = %T((%T.readPointer(%L)).asRawComPtr(), preventReleaseOnDispose = true)\n%T.Metadata.wrap(%T(__fieldRef.acquireOwnedPointer()))\n}",
            IUNKNOWN_REFERENCE_CLASS_NAME,
            PLATFORM_ABI_CLASS_NAME,
            slice,
            resolveTypeName(field.typeName),
            IUNKNOWN_REFERENCE_CLASS_NAME,
        )
    }
}

internal fun KotlinProjectionRenderer.nativeStructReferenceFieldWriteCode(
    field: WinRTFieldDefinition,
    valueName: String,
    slice: CodeBlock,
    currentNamespace: String,
    typesByQualifiedName: Map<String, WinRTTypeDefinition>,
): CodeBlock? {
    val fieldName = field.name.replaceFirstChar(Char::lowercase)
    val value = CodeBlock.of("%L.%L", valueName, fieldName)
    return when (nativeStructReferenceFieldKind(field.typeName, currentNamespace, typesByQualifiedName) ?: return null) {
        NativeStructReferenceFieldKind.String ->
            CodeBlock.of("%T.writePointer(%L, %T.toOwnedAbi(%L))", PLATFORM_ABI_CLASS_NAME, slice, NATIVE_STRING_MARSHALER_CLASS_NAME, value)
        NativeStructReferenceFieldKind.UnknownReference,
        NativeStructReferenceFieldKind.InspectableReference ->
            CodeBlock.of("%T.writePointer(%L, (%L.acquireOwnedPointer()).asRawAddress())", PLATFORM_ABI_CLASS_NAME, slice, value)
        NativeStructReferenceFieldKind.ProjectedInterface,
        NativeStructReferenceFieldKind.ProjectedRuntimeClass ->
            CodeBlock.of(
                "%T.writePointer(%L, ((%L as %T).nativeObject.acquireOwnedPointer()).asRawAddress())",
                PLATFORM_ABI_CLASS_NAME,
                slice,
                value,
                IWINRT_OBJECT_CLASS_NAME,
            )
    }
}

private fun KotlinProjectionRenderer.nativeStructFieldDisposeAbiCode(
    field: WinRTFieldDefinition,
    slice: CodeBlock,
    currentNamespace: String,
    typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    enclosingTypes: Set<String> = emptySet(),
): CodeBlock? {
    val pointer = CodeBlock.of("%T.readPointer(%L)", PLATFORM_ABI_CLASS_NAME, slice)
    customStructAbiForNativeField(field.typeName)?.let { custom ->
        return custom.disposeAbiFunctionName?.let { dispose ->
            CodeBlock.of("%T.%L(%L)", custom.helperTypeName, dispose, slice)
        }
    }
    return when (nativeStructReferenceFieldKind(field.typeName, currentNamespace, typesByQualifiedName)) {
        NativeStructReferenceFieldKind.String ->
            CodeBlock.of("%T.disposeAbi(%L)", NATIVE_STRING_MARSHALER_CLASS_NAME, pointer)
        NativeStructReferenceFieldKind.UnknownReference,
        NativeStructReferenceFieldKind.InspectableReference,
        NativeStructReferenceFieldKind.ProjectedInterface,
        NativeStructReferenceFieldKind.ProjectedRuntimeClass ->
            CodeBlock.of("%M(%L)", MemberName(PLATFORM_ABI_CLASS_NAME.packageName, "disposeComAbi"), pointer)
        null -> {
            if (isWinRTGuidTypeName(field.typeName) || nativeStructScalarKind(field.typeName) != null) return null
            val name = nativeNestedStructFieldTypeName(field.typeName, currentNamespace, typesByQualifiedName) ?: return null
            val nested = typesByQualifiedName[name]
            if (nested != null && name !in enclosingTypes) {
                val path = enclosingTypes + name
                if (nested.fields.none { member ->
                        !member.isStatic && !member.isLiteral &&
                            nativeStructFieldDisposeAbiCode(member, slice, nested.namespace, typesByQualifiedName, path) != null
                    }
                ) return null
            }
            CodeBlock.of("%T.Metadata.disposeAbi(%L)", resolveTypeName(field.typeName), slice)
        }
    }
}

internal enum class NativeStructReferenceFieldKind {
    String,
    UnknownReference,
    InspectableReference,
    ProjectedInterface,
    ProjectedRuntimeClass,
}
