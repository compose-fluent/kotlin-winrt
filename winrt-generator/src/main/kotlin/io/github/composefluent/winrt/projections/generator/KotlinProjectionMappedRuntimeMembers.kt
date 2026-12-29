package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition

// Only a collection actually implemented by this type can supply a Kotlin member.
// The names in mappedAugmentationMembers are metadata projection names, not Kotlin names.
internal fun mappedCollectionMemberNames(plan: KotlinTypeProjectionPlan): Set<String> {
    val collections = plan.readOnlyCollectionBindings.isNotEmpty() || plan.mutableCollectionBindings.isNotEmpty()
    val iterator = plan.requiredInterfaceAugmentationDescriptor?.requiredInterfaceNames.orEmpty().any {
        mappedTypeByAbiName(it.substringBefore('<').removeSuffix("?"))?.isIterator == true
    }
    if (!collections) return if (iterator) iteratorRuntimeMethodNames else emptySet()
    return buildSet {
        add("First")
        for (binding in plan.readOnlyCollectionBindings) addAll(binding.kind.runtimeMethodNames)
        for (binding in plan.mutableCollectionBindings) addAll(binding.kind.runtimeMethodNames)
        if (iterator) addAll(iteratorRuntimeMethodNames)
    }
}

internal fun WinRTMethodDefinition.isMappedCollectionRuntimeMethod(
    plan: KotlinTypeProjectionPlan,
    mappedCollectionMemberNames: Set<String>,
): Boolean {
    if (name !in mappedCollectionMemberNames) return false
    val slot = abiSlotConstantName(plan.type.methods)
    val binding = plan.instanceMemberBindings.firstOrNull { it.bindingName == slot } ?: return true
    if (binding.isMappedCollectionOrIteratorBinding) return true
    // A real MethodDef on a separate WinMD interface still needs a Kotlin override.
    // Only synthetic class members may repeat a required collection declaration.
    if (methodRowId != null) return false
    val owner = binding.ownerInterfaceQualifiedName
    val declaration = plan.typesByQualifiedName[owner.substringBefore('<')] ?: return false
    var matches = false
    declaration.visitRequiredInterfaces(plan, genericArgumentTypeRefs(owner), includeMapped = true) { _, raw, base, args ->
        if (mappedTypeByAbiName(raw)?.isCollectionOrIterator == true &&
            base?.methods?.any { it.name == name && it.substituteInterfaceArguments(args).matchesMethodSignature(this) } == true
        ) matches = true
    }
    return matches
}

internal fun WinRTPropertyDefinition.isMappedCollectionRuntimeProperty(
    plan: KotlinTypeProjectionPlan,
    mappedCollectionMemberNames: Set<String>,
): Boolean {
    if (name !in mappedCollectionMemberNames) return false
    // A Kotlin collection supplies its own Int size even if a WinMD wrapper redeclares Size.
    if (name == "Size") return true
    if (name != "Current" && name != "HasCurrent") return false
    fun isMapped(slot: String) =
        plan.instanceMemberBindings.firstOrNull { it.bindingName == slot }?.isMappedCollectionOrIteratorBinding == true
    return (!hasNativeProjectionGetterAccessor() || isMapped("${name.uppercase()}_GETTER_SLOT")) &&
        (!hasNativeProjectionSetterAccessor() || isMapped("${name.uppercase()}_SETTER_SLOT"))
}

private val KotlinProjectionInstanceMemberBinding.isMappedCollectionOrIteratorBinding: Boolean
    get() = mappedTypeByAbiName(slotInterfaceQualifiedName.substringBefore('<').removeSuffix("?"))?.isCollectionOrIterator == true

internal val KotlinProjectionInstanceMemberBinding.isRuntimeOwnedMappedBinding: Boolean
    get() = isRuntimeOwnedMappedTypeName(ownerInterfaceQualifiedName) ||
        isRuntimeOwnedMappedTypeName(slotInterfaceQualifiedName)

internal val KotlinProjectionInstanceMemberBinding.isMappedRuntimeHelperBinding: Boolean
    get() = slotInterfaceQualifiedName.isMappedRuntimeHelperInterfaceName()

internal fun String.isMappedRuntimeHelperInterfaceName(): Boolean {
    val mappedType = mappedTypeByAbiName(substringBefore('<').removeSuffix("?")) ?: return false
    return mappedType.isCollectionOrIterator ||
        mappedType.abiValueKind == KotlinProjectionAbiValueKind.MappedAsyncAction ||
        mappedType.abiValueKind == KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress ||
        mappedType.abiValueKind == KotlinProjectionAbiValueKind.MappedAsyncOperation ||
        mappedType.abiValueKind == KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress
}

private val KotlinProjectionReadOnlyCollectionKind.runtimeMethodNames: Set<String>
    get() = when (this) {
        KotlinProjectionReadOnlyCollectionKind.Iterable -> setOf("First")
        KotlinProjectionReadOnlyCollectionKind.VectorView -> setOf("GetAt", "Size", "IndexOf", "GetMany")
        KotlinProjectionReadOnlyCollectionKind.MapView -> setOf("Lookup", "Size", "HasKey", "Split")
    }

private val KotlinProjectionMutableCollectionKind.runtimeMethodNames: Set<String>
    get() = when (this) {
        KotlinProjectionMutableCollectionKind.Vector -> setOf(
            "GetAt",
            "Size",
            "GetView",
            "IndexOf",
            "SetAt",
            "InsertAt",
            "RemoveAt",
            "Append",
            "RemoveAtEnd",
            "Clear",
            "GetMany",
            "ReplaceAll",
        )
        KotlinProjectionMutableCollectionKind.Map -> setOf("Lookup", "Size", "HasKey", "GetView", "Insert", "Remove", "Clear")
    }

private val iteratorRuntimeMethodNames = setOf("Current", "HasCurrent", "MoveNext", "GetMany")
