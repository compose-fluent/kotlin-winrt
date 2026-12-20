package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.isWinRTObjectTypeName
import io.github.composefluent.winrt.metadata.isWinRTVoidTypeName

/** A factory method has one ABI owner and one user-visible parameter list. */
internal class KotlinProjectionFactoryMethod(
    val owner: WinRTTypeDefinition,
    val method: WinRTMethodDefinition,
    val composable: KotlinProjectionComposableFactoryBinding?,
) {
    val name = method.name.replaceFirstChar(Char::lowercase)
    val bindingName = "${owner.qualifiedName}.${method.name}"
    val slotName = method.abiSlotConstantName(owner.methods)

    // A composable call appends the outer and inner interfaces at the ABI boundary.
    // Keep malformed declarations visible to contract validation.
    val parameters: List<WinRTParameterDefinition>? = when {
        composable == null -> method.parameters
        isWinRTVoidTypeName(method.returnType.typeName) || method.parameters.size < 2 -> null
        method.parameters.takeLast(2).any { !isWinRTObjectTypeName(it.type.typeName) } -> null
        else -> method.parameters.dropLast(2)
    }

    fun bindParameters(types: KotlinProjectionAbiTypes) = checkNotNull(parameters).map { parameter ->
        KotlinProjectionAbiParameterBinding(parameter.name, types.classify(parameter.typeName, owner.namespace))
    }
}

internal fun KotlinTypeProjectionPlan.factoryMethods(
    name: String?,
    composable: KotlinProjectionComposableFactoryBinding? = null,
): List<KotlinProjectionFactoryMethod> {
    val owner = name?.let(typesByQualifiedName::get) ?: return emptyList()
    return owner.methods.mapNotNull { method ->
        if (method.isProjectedCallableMethod() && method.returnType.typeName == type.qualifiedName) {
            KotlinProjectionFactoryMethod(owner, method, composable)
        } else null
    }
}
