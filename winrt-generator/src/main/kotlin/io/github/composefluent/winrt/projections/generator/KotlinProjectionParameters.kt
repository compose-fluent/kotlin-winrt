package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.TypeName
import io.github.composefluent.winrt.metadata.WinRTFundamentalType
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.isVariant
import io.github.composefluent.winrt.metadata.range
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName

internal fun KotlinProjectionRenderer.methodParameters(method: WinRTMethodDefinition, override: Boolean = false) =
    method.projectedKotlinParameters().map { parameter ->
        parameter.projectedParameter(resolveMethodType(method, parameter.typeName), override).build()
    }

internal fun WinRTParameterDefinition.projectedParameter(type: TypeName, override: Boolean): ParameterSpec.Builder =
    ParameterSpec.builder(name, type).apply {
        if (isVariant) addAnnotation(semanticAnnotation("WinRTVariant").build())
        range?.let { addAnnotation(rangeAnnotation(it)) }
        if (!override && hasDefaultValue) defaultLiteral(type)?.let(::defaultValue)
    }

private fun WinRTParameterDefinition.defaultLiteral(projected: TypeName): CodeBlock? {
    val bits = defaultValueBits ?: return null
    if (defaultValueElementType == 0x12 && bits == 0UL && projected.isNullable) return CodeBlock.of("null")
    val fundamental = winRTFundamentalTypeForName(typeName) ?: return null
    if (fundamental.cliElementType != defaultValueElementType || projected != fundamental.toProjectionTypeName()) return null
    return fundamental.constantLiteral(bits)
}

internal fun WinRTFundamentalType.constantLiteral(bits: ULong): CodeBlock? {
    val signed = bits.toLong()
    val literal = when (this) {
        WinRTFundamentalType.Boolean -> when (bits) {
            0UL -> "false"
            1UL -> "true"
            else -> return null
        }
        WinRTFundamentalType.Char -> if (bits <= 65535UL) "'\\u${bits.toString(16).padStart(4, '0')}'" else return null
        WinRTFundamentalType.Int8 -> signed.takeIf { it in Byte.MIN_VALUE..Byte.MAX_VALUE }?.toString()
        WinRTFundamentalType.Int16 -> signed.takeIf { it in Short.MIN_VALUE..Short.MAX_VALUE }?.toString()
        WinRTFundamentalType.Int32 -> signed.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toString()
        WinRTFundamentalType.Int64 -> if (signed == Long.MIN_VALUE) "kotlin.Long.MIN_VALUE" else "${signed}L"
        WinRTFundamentalType.UInt8 -> if (bits <= UByte.MAX_VALUE) "${bits}u" else null
        WinRTFundamentalType.UInt16 -> if (bits <= UShort.MAX_VALUE) "${bits}u" else null
        WinRTFundamentalType.UInt32 -> if (bits <= UInt.MAX_VALUE) "${bits}u" else null
        WinRTFundamentalType.UInt64 -> "${bits}uL"
        WinRTFundamentalType.Float -> when (val value = Float.fromBits(bits.toInt())) {
            Float.POSITIVE_INFINITY -> "kotlin.Float.POSITIVE_INFINITY"
            Float.NEGATIVE_INFINITY -> "kotlin.Float.NEGATIVE_INFINITY"
            else -> if (value.isNaN()) "kotlin.Float.NaN" else "${value}f"
        }
        WinRTFundamentalType.Double -> when (val value = Double.fromBits(signed)) {
            Double.POSITIVE_INFINITY -> "kotlin.Double.POSITIVE_INFINITY"
            Double.NEGATIVE_INFINITY -> "kotlin.Double.NEGATIVE_INFINITY"
            else -> if (value.isNaN()) "kotlin.Double.NaN" else value.toString()
        }
        WinRTFundamentalType.String -> null
    } ?: return null
    return CodeBlock.of("%L", literal)
}
