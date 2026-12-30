package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.DOUBLE
import com.squareup.kotlinpoet.FLOAT
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition

private const val NUMERICS = "Windows.Foundation.Numerics."
private const val FOUNDATION = "Windows.Foundation."
private const val GRAPHICS = "Windows.Graphics."

// Generate straight-line component arithmetic. Lists, strings and loops below
// only exist in the generator, never in the projected struct.
internal fun KotlinProjectionRenderer.addStructOperators(
    builder: TypeSpec.Builder,
    plan: KotlinTypeProjectionPlan,
    fields: List<WinRTFieldDefinition>,
) {
    val owner = plan.type.qualifiedName
    val type by lazy(LazyThreadSafetyMode.NONE) { projectionClassNameForQualifiedName(owner) }
    val names by lazy(LazyThreadSafetyMode.NONE) { fields.map { it.name.replaceFirstChar(Char::lowercase) } }
    fun used(name: String) = nativeInstanceMemberDemand?.usesStructMember(owner, name) != false
    fun operator(name: String, argument: TypeName?, values: List<String>) {
        if (!used(name)) return
        builder.addFunction(FunSpec.builder(name).addModifiers(KModifier.OPERATOR).returns(type).apply {
            if (argument != null) addParameter(if (argument == type) "other" else "scalar", argument)
            addStatement("return %T(%L)", type, values.joinToString(", "))
        }.build())
    }
    fun additive() {
        operator("plus", type, names.map { "$it + other.$it" })
        operator("minus", type, names.map { "$it - other.$it" })
    }
    fun scale(scalar: TypeName = FLOAT, divide: Boolean = false) {
        operator("times", scalar, names.map { "$it * scalar" })
        if (divide) operator("div", scalar, names.map { "$it / scalar" })
    }
    fun length() {
        if (used("lengthSquared") || used("length")) {
            builder.addFunction(FunSpec.builder("lengthSquared").returns(FLOAT)
                .addStatement("return %L", names.joinToString(" + ") { "$it * $it" }).build())
        }
        if (used("length")) {
            builder.addFunction(FunSpec.builder("length").returns(FLOAT)
                .addStatement("return kotlin.math.sqrt(lengthSquared())").build())
        }
    }
    fun convert(target: String, cast: String) {
        val name = "to" + target.substringAfterLast('.')
        if (!used(name) || target !in (emittedStructs ?: plan.typesByQualifiedName.keys)) return
        val result = projectionClassNameForQualifiedName(target)
        builder.addFunction(FunSpec.builder(name).returns(result).apply {
            if (cast == "toInt") addKdoc("Converts each component with Float.toInt(), truncating toward zero.\n")
            addStatement("return %T(%L)", result, names.joinToString(", ") { "$it.$cast()" })
        }.build())
    }
    when (owner) {
        "${NUMERICS}Vector2", "${NUMERICS}Vector3", "${NUMERICS}Vector4", "${NUMERICS}Quaternion" -> {
            val quaternion = plan.type.name == "Quaternion"
            if (fields.size != (if (quaternion) 4 else owner.last().digitToInt())) return
            additive()
            operator("unaryMinus", null, names.map { "-$it" })
            scale(divide = !quaternion)
            length()
            if (quaternion) {
                // Hamilton product, with the scalar component last.
                operator("times", type, listOf(
                    "x * other.w + other.x * w + (y * other.z - z * other.y)",
                    "y * other.w + other.y * w + (z * other.x - x * other.z)",
                    "z * other.w + other.z * w + (x * other.y - y * other.x)",
                    "w * other.w - (x * other.x + y * other.y + z * other.z)",
                ))
            } else {
                operator("times", type, names.map { "$it * other.$it" })
                operator("div", type, names.map { "$it / other.$it" })
            }
        }
        "${NUMERICS}Matrix3x2", "${NUMERICS}Matrix4x4" -> {
            val affine = plan.type.name == "Matrix3x2"
            val columns = if (affine) 2 else 4
            if (fields.size != (if (affine) 6 else 16)) return
            additive()
            operator("unaryMinus", null, names.map { "-$it" })
            scale()
            // Row-vector convention. Matrix3x2 has an implicit final column (0, 0, 1).
            operator("times", type, names.indices.map { index ->
                val row = index / columns + 1
                val column = index % columns + 1
                (1..columns).joinToString(" + ") { "m$row$it * other.m$it$column" } +
                    if (affine && row == 3) " + other.m3$column" else ""
            })
        }
        "${FOUNDATION}Point" -> if (fields.size == 2) {
            additive()
            scale(divide = true)
            convert("${GRAPHICS}PointInt32", "toInt")
        }
        "${FOUNDATION}Size" -> if (fields.size == 2) {
            scale(divide = true)
            convert("${GRAPHICS}SizeInt32", "toInt")
        }
        "${FOUNDATION}Rect" -> if (fields.size == 4) {
            if (used("intersectOrNull")) builder.addFunction(rectOperation(type, intersection = true))
            if (used("union")) builder.addFunction(rectOperation(type, intersection = false))
            convert("${GRAPHICS}RectInt32", "toInt")
        }
        "${GRAPHICS}PointInt32", "${GRAPHICS}SizeInt32", "${GRAPHICS}RectInt32" -> {
            if (owner == "${GRAPHICS}PointInt32") additive()
            convert(FOUNDATION + plan.type.name.removeSuffix("Int32"), "toFloat")
        }
        "Microsoft.UI.Xaml.Thickness", "Windows.UI.Xaml.Thickness" -> if (fields.size == 4) {
            additive()
            scale(DOUBLE)
        }
        "Microsoft.UI.Xaml.Duration", "Windows.UI.Xaml.Duration" -> if (fields.size == 2 && retainsFactories(plan)) {
            builder.addFunction(FunSpec.constructorBuilder().addParameter("timeSpan", KOTLIN_DURATION_CLASS_NAME)
                .callThisConstructor("timeSpan", "DurationType.TimeSpan").build())
        }
    }
}

private fun rectOperation(type: ClassName, intersection: Boolean): FunSpec {
    val start = if (intersection) "maxOf" else "minOf"
    val end = if (intersection) "minOf" else "maxOf"
    return FunSpec.builder(if (intersection) "intersectOrNull" else "union")
        .addParameter("other", type).returns(type.copy(nullable = intersection)).apply {
            if (intersection) {
                addKdoc("Returns null for empty or disjoint rectangles. Touching edges form a zero-sized extent.\n")
                addStatement("if (isEmpty || other.isEmpty) return null")
            } else {
                addStatement("if (isEmpty) return other")
                addStatement("if (other.isEmpty) return this")
            }
            addStatement("val l = $start(left, other.left)")
            addStatement("val t = $start(top, other.top)")
            addStatement("val r = $end(right, other.right)")
            addStatement("val b = $end(bottom, other.bottom)")
            if (intersection) addStatement("if (r < l || b < t) return null")
            addStatement("return %T(l, t, r - l, b - t)", type)
        }.build()
}

internal fun KotlinProjectionRenderer.addStructPresets(
    builder: TypeSpec.Builder,
    plan: KotlinTypeProjectionPlan,
    fields: List<WinRTFieldDefinition>,
) {
    val owner = plan.type.qualifiedName
    fun preset(name: String, arguments: String, vararg args: Any) {
        if (!retainsStaticMember(plan, name)) return
        val type = projectionClassNameForQualifiedName(owner)
        builder.addProperty(PropertySpec.builder(name, type)
            .getter(FunSpec.getterBuilder().addStatement("return %T($arguments)", type, *args).build()).build())
    }
    fun components(name: String, one: (Int) -> Boolean) {
        preset(name, fields.indices.joinToString(", ") { if (one(it)) "1f" else "0f" })
    }
    when (owner) {
        "${NUMERICS}Vector2", "${NUMERICS}Vector3", "${NUMERICS}Vector4" -> {
            components("Zero") { false }
            components("One") { true }
            fields.forEachIndexed { index, field ->
                components("Unit" + field.name.replaceFirstChar(Char::uppercase)) { it == index }
            }
        }
        "${NUMERICS}Quaternion" -> components("Identity") { it == 3 }
        "${NUMERICS}Matrix3x2" -> components("Identity") { it == 0 || it == 3 }
        "${NUMERICS}Matrix4x4" -> components("Identity") { it % 5 == 0 }
        "Microsoft.UI.Xaml.Duration", "Windows.UI.Xaml.Duration" -> if (fields.size == 2) {
            preset("automatic", "%T.ZERO, DurationType.Automatic", KOTLIN_DURATION_CLASS_NAME)
            preset("forever", "%T.ZERO, DurationType.Forever", KOTLIN_DURATION_CLASS_NAME)
        }
        "Windows.UI.Text.FontWeight" -> if (fields.size == 1) {
            preset("thin", "100u")
            preset("extraLight", "200u")
            preset("light", "300u")
            preset("semiLight", "350u")
            preset("normal", "400u")
            preset("medium", "500u")
            preset("semiBold", "600u")
            preset("bold", "700u")
            preset("extraBold", "800u")
            preset("black", "900u")
            preset("extraBlack", "950u")
        }
    }
}
