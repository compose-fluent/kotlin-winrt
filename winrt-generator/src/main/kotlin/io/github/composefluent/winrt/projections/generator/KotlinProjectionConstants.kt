package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeSpec
import io.github.composefluent.winrt.metadata.WinRTFundamentalType
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.isRemoved
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName

internal fun KotlinProjectionRenderer.withFieldConstants(type: TypeSpec, plan: KotlinTypeProjectionPlan): TypeSpec {
    if (plan.type.kind == WinRTTypeKind.Enum) return type
    val constants = plan.type.fields.mapNotNull { field ->
        if (!field.isStatic || !field.hasConstant || field.isRemoved) return@mapNotNull null
        val scalar = winRTFundamentalTypeForName(field.typeName) ?: return@mapNotNull null
        if (field.constantElementType != null && field.constantElementType != scalar.cliElementType) return@mapNotNull null
        val initializer = if (scalar == WinRTFundamentalType.String) {
            field.constantStringValue?.let { CodeBlock.of("%S", it) }
        } else field.constantValueBits?.let(scalar::constantLiteral)
        PropertySpec.builder(field.name, scalar.toProjectionTypeName(), KModifier.CONST)
            .addKdoc(kdoc(field))
            .addAnnotations(declarationAnnotations(field))
            .initializer(initializer ?: return@mapNotNull null).build()
    }
    if (constants.isEmpty()) return type
    val metadata = type.typeSpecs.firstOrNull { it.isCompanion }
    val companion = metadata?.toBuilder() ?: TypeSpec.companionObjectBuilder("Metadata")
    return type.toBuilder().apply {
        if (metadata != null) typeSpecs.remove(metadata)
        addType(companion.addProperties(constants).build())
    }.build()
}
