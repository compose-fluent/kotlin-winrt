package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ParameterizedTypeName
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.asClassName
import io.github.composefluent.winrt.metadata.WinRTGenericParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.isNullableReferenceProjection
import io.github.composefluent.winrt.metadata.isWinRTGuidTypeName
import io.github.composefluent.winrt.metadata.isWinRTObjectTypeName
import io.github.composefluent.winrt.metadata.isWinRTVoidTypeName
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName

// The model, ABI recipes and closed instantiations always use positional Tn/Mn references.
// Only the Kotlin declaration and its type uses share these lexical names.
private fun projectedVariables(
    parameters: List<WinRTGenericParameterDefinition>,
    count: Int,
    prefix: String,
    owner: String?,
    enclosing: List<TypeVariableName> = emptyList(),
): List<TypeVariableName> {
    if (count == 0) return emptyList()
    val used = enclosing.mapTo(hashSetOf()) { it.name.removeSurrounding("`") }
    owner?.let(used::add)
    return List(count) { index ->
        val raw = parameters.firstOrNull { it.index == index }?.name?.trim().orEmpty()
        // Normalization uses Tn for missing names, including method parameters.
        val base = if (raw.isBlank() || (prefix == "M" && raw == "T$index")) "$prefix$index" else raw
        var name = base
        var suffix = 2
        while (!used.add(name)) name = base + suffix++
        TypeVariableName(name.escapeAsKotlinIdentifierIfNeeded())
    }
}

internal fun WinRTTypeDefinition.projectedTypeVariables() =
    projectedVariables(genericParameters, genericParameterCount, "T", name)

internal fun KotlinProjectionRenderer.methodVariables(method: WinRTMethodDefinition) =
    projectedVariables(method.genericParameters, method.genericParameterCount, "M", projectionOwner?.name, typeVariables)

internal fun KotlinProjectionRenderer.resolveMethodType(method: WinRTMethodDefinition, name: String): TypeName {
    if (method.genericParameterCount == 0) return resolveValueTypeName(name)
    return resolveDeclaration(name, methodVariables(method)).withOuterNullability(resolveValueTypeName(name).isNullable)
}

internal class ResolvedProjectionTypeName(val declaration: TypeName) {
    var value: TypeName? = null
    private var nullable: TypeName? = null

    fun asNullable(): TypeName =
        nullable ?: declaration.withOuterNullability(true).also { nullable = it }
}

private fun KotlinProjectionRenderer.typeNames(typeName: String): ResolvedProjectionTypeName =
    resolvedTypeNames.getOrPut(typeName) { ResolvedProjectionTypeName(resolveDeclaration(typeName)) }

internal fun KotlinProjectionRenderer.resolveTypeName(typeName: String): TypeName = typeNames(typeName).declaration

private fun KotlinProjectionRenderer.resolveDeclaration(typeName: String, methodVariables: List<TypeVariableName> = emptyList()): TypeName {
    val trimmed = typeName.trim()
    if (trimmed == "Any?") {
        return ANY.copy(nullable = true)
    }
    val nullable = trimmed.endsWith("?")
    val effectiveTypeName = redirectedAbiTypeName(trimmed.removeSuffix("?"))
    val genericStart = effectiveTypeName.indexOf('<')
    if (genericStart >= 0 && effectiveTypeName.endsWith('>')) {
        val rawType = effectiveTypeName.substring(0, genericStart)
        val arguments = splitGenericArguments(effectiveTypeName.substring(genericStart + 1, effectiveTypeName.length - 1))
            .map { argument ->
                val value = resolveValueTypeName(argument)
                if (methodVariables.isEmpty()) value else
                    resolveDeclaration(argument, methodVariables).withOuterNullability(value.isNullable)
            }
        if (rawType == "Array") {
            return Array::class.asClassName().parameterizedBy(arguments).withOuterNullability(nullable)
        }
        mappedTypeByAbiName(rawType)?.let { mappedType ->
            return mappedType.projectedTypeResolver(arguments).withOuterNullability(nullable)
        }
        val rawClassName = if ('.' in rawType) projectionClassName(rawType) else ClassName.bestGuess(rawType)
        return rawClassName.parameterizedBy(arguments).withOuterNullability(nullable)
    }

    mappedTypeByAbiName(effectiveTypeName)?.let { mappedType ->
        return mappedType.projectedTypeResolver(emptyList()).withOuterNullability(nullable)
    }
    if ((effectiveTypeName.startsWith("T") || effectiveTypeName.startsWith("M")) && effectiveTypeName.drop(1).toIntOrNull() != null) {
        val variables = if (effectiveTypeName.startsWith("T")) typeVariables else methodVariables
        return (variables.getOrNull(effectiveTypeName.drop(1).toInt()) ?: TypeVariableName(effectiveTypeName))
            .withOuterNullability(nullable)
    }

    if (isWinRTVoidTypeName(effectiveTypeName)) {
        return UNIT
    }
    if (isWinRTGuidTypeName(effectiveTypeName)) {
        return GUID_CLASS_NAME
    }
    winRTFundamentalTypeForName(effectiveTypeName)?.let { fundamentalType ->
        return fundamentalType.toProjectionTypeName().withOuterNullability(nullable)
    }
    if (isWinRTObjectTypeName(effectiveTypeName)) {
        return ANY.copy(nullable = true)
    }

    return when (effectiveTypeName) {
        RAW_ADDRESS_CLASS_NAME.simpleName,
        "io.github.composefluent.winrt.runtime.RawAddress" -> RAW_ADDRESS_CLASS_NAME
        "RawComPtr",
        "io.github.composefluent.winrt.runtime.RawComPtr" -> RAW_COM_PTR_CLASS_NAME
        IUNKNOWN_REFERENCE_CLASS_NAME.simpleName,
        "io.github.composefluent.winrt.runtime.IUnknownReference" -> IUNKNOWN_REFERENCE_CLASS_NAME
        IINSPECTABLE_REFERENCE_CLASS_NAME.simpleName,
        "io.github.composefluent.winrt.runtime.IInspectableReference" -> IINSPECTABLE_REFERENCE_CLASS_NAME
        IWINRT_OBJECT_CLASS_NAME.simpleName,
        "io.github.composefluent.winrt.runtime.IWinRTObject" -> IWINRT_OBJECT_CLASS_NAME
        else -> if ('.' in effectiveTypeName) projectionClassName(effectiveTypeName) else ClassName.bestGuess(effectiveTypeName)
    }.withOuterNullability(nullable)
}

/** Null COM references are allowed in value positions. Bases and factories use the declaration. */
internal fun KotlinProjectionRenderer.resolveValueTypeName(typeName: String): TypeName {
    val names = typeNames(typeName)
    names.value?.let { return it }
    val nullable = guidSignatureHelpers?.isNullableReferenceProjection(typeName)
        ?: WinRTTypeRef.fromDisplayName(typeName).isNullableReferenceProjection("", projectionTypesByQualifiedName)
    val value = if (nullable) names.asNullable() else names.declaration
    names.value = value
    return value
}

internal fun KotlinProjectionRenderer.resolveValueTypeName(binding: KotlinProjectionAbiTypeBinding): TypeName {
    val type = resolveValueTypeName(binding.typeName)
    // Substitutions belong to the binding. The same source spelling can have different
    // nested nullability, so only reuse a parameterized type when its arguments match.
    if (type is ParameterizedTypeName && binding.typeArguments.size == type.typeArguments.size) {
        var arguments: MutableList<TypeName>? = null
        for (index in binding.typeArguments.indices) {
            val argument = resolveValueTypeName(binding.typeArguments[index])
            if (argument !== type.typeArguments[index]) {
                if (arguments == null) arguments = type.typeArguments.toMutableList()
                arguments[index] = argument
            }
        }
        if (arguments != null) {
            return type.rawType.parameterizedBy(arguments).withOuterNullability(type.isNullable || binding.referenceNullable)
        }
    }
    return if (binding.referenceNullable && !type.isNullable) {
        resolvedTypeNames.getValue(binding.typeName).asNullable()
    } else type
}

internal fun redirectedWinUIXamlAbiTypeName(typeName: String, useWinUIXamlTypeRedirects: Boolean): String {
    if (!useWinUIXamlTypeRedirects) {
        return typeName
    }
    return when {
        typeName == "Windows.UI.Xaml.Data.INotifyPropertyChanged" ->
            "Microsoft.UI.Xaml.Data.INotifyPropertyChanged"
        typeName == "Windows.UI.Xaml.Data.INotifyDataErrorInfo" ->
            "Microsoft.UI.Xaml.Data.INotifyDataErrorInfo"
        typeName == "Windows.UI.Xaml.Input.ICommand" ->
            "Microsoft.UI.Xaml.Input.ICommand"
        typeName == "Windows.UI.Xaml.Interop.ICommand" ->
            "Microsoft.UI.Xaml.Interop.ICommand"
        typeName == "Windows.UI.Xaml.Interop.INotifyCollectionChanged" ->
            "Microsoft.UI.Xaml.Interop.INotifyCollectionChanged"
        typeName == "Windows.UI.Xaml.Interop.NotifyCollectionChangedEventArgs" ->
            "Microsoft.UI.Xaml.Interop.NotifyCollectionChangedEventArgs"
        typeName == "Windows.UI.Xaml.Interop.NotifyCollectionChangedEventHandler" ->
            "Microsoft.UI.Xaml.Interop.NotifyCollectionChangedEventHandler"
        else -> typeName
    }
}

internal fun redirectedWinUIXamlAbiTypeExpression(typeName: String, useWinUIXamlTypeRedirects: Boolean): String {
    return redirectedWinUIXamlAbiTypeExpression(typeName, useWinUIXamlTypeRedirects, emptyMap())
}

internal fun redirectedWinUIXamlAbiTypeExpression(
    typeName: String,
    useWinUIXamlTypeRedirects: Boolean,
    typesByQualifiedName: Map<String, WinRTTypeDefinition>,
): String {
    val trimmed = typeName.trim()
    val nullableSuffix = if (trimmed.endsWith("?")) "?" else ""
    val effectiveTypeName = trimmed.removeSuffix("?")
    val genericStart = effectiveTypeName.indexOf('<')
    if (genericStart >= 0 && effectiveTypeName.endsWith('>')) {
        val rawType = redirectedWinUIXamlAbiTypeName(
            effectiveTypeName.substring(0, genericStart),
            useWinUIXamlTypeRedirects,
        )
        val resolvedRawType = if (rawType != effectiveTypeName.substring(0, genericStart) &&
            !typesByQualifiedName.containsKey(rawType)
        ) {
            effectiveTypeName.substring(0, genericStart)
        } else {
            rawType
        }
        val arguments = splitGenericArguments(effectiveTypeName.substring(genericStart + 1, effectiveTypeName.length - 1))
            .joinToString(", ") { argument ->
                redirectedWinUIXamlAbiTypeExpression(argument, useWinUIXamlTypeRedirects, typesByQualifiedName)
            }
        return "$resolvedRawType<$arguments>$nullableSuffix"
    }
    val redirected = redirectedWinUIXamlAbiTypeName(effectiveTypeName, useWinUIXamlTypeRedirects)
    val resolved = if (redirected != effectiveTypeName && !typesByQualifiedName.containsKey(redirected)) {
        effectiveTypeName
    } else {
        redirected
    }
    return resolved + nullableSuffix
}

fun redirectedWinUIXamlProjectionSurfaceTypeReferences(type: WinRTTypeRef): List<WinRTTypeRef> {
    val redirected = redirectedWinUIXamlAbiTypeExpression(type.typeName, useWinUIXamlTypeRedirects = true)
    return if (redirected == type.typeName) {
        emptyList()
    } else {
        listOf(WinRTTypeRef.fromDisplayName(redirected))
    }
}

internal fun KotlinProjectionRenderer.redirectedAbiTypeName(typeName: String): String =
    redirectedWinUIXamlAbiTypeName(typeName, useWinUIXamlTypeRedirects)

internal fun KotlinProjectionRenderer.resolveStructFieldTypeName(
    plan: KotlinTypeProjectionPlan,
    typeName: String,
): TypeName {
    projectionTypesByQualifiedName = plan.typesByQualifiedName
    return resolveValueTypeName(typeName)
}

private fun TypeName.withOuterNullability(nullable: Boolean): TypeName =
    if (nullable && !isNullable) copy(nullable = true) else this

internal fun KotlinProjectionRenderer.resolveIntegralTypeName(type: WinRTIntegralType): TypeName =
    integralAbiDescriptor(type).kotlinTypeName

internal fun KotlinProjectionRenderer.integralLiteral(valueBits: ULong, type: WinRTIntegralType): CodeBlock =
    integralAbiDescriptor(type).literalRenderer(valueBits)

internal fun KotlinProjectionRenderer.projectionClassName(qualifiedName: String?): ClassName =
    projectionClassNameForQualifiedName(qualifiedName)

internal fun projectionPackageName(namespace: String): String =
    namespace.split('.').filter { it.isNotBlank() }.joinToString(".") { it.lowercase() }

internal fun projectionClassNameForQualifiedName(qualifiedName: String?): ClassName {
    require(!qualifiedName.isNullOrBlank()) {
        "Projection class name requires a non-blank qualified name."
    }
    val trimmed = qualifiedName.trim()
    val lastDot = trimmed.lastIndexOf('.')
    if (lastDot < 0) {
        return ClassName("", trimmed)
    }
    val namespace = trimmed.substring(0, lastDot)
    val simpleName = trimmed.substring(lastDot + 1)
    return ClassName(projectionPackageName(namespace), simpleName)
}
