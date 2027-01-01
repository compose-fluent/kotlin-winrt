package io.github.composefluent.winrt.metadata

import io.github.composefluent.winrt.runtime.Guid
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
enum class WinRTTypeKind {
    Unknown,
    Interface,
    RuntimeClass,
    Enum,
    Struct,
    Delegate,
}

@Serializable
enum class WinRTIntegralType {
    Int8,
    UInt8,
    Int16,
    UInt16,
    Int32,
    UInt32,
    Int64,
    UInt64,
}

@Serializable
enum class WinRTTypeLayoutKind {
    Auto,
    Sequential,
    Explicit,
}

@Serializable
data class WinRTTypeLayout(
    val kind: WinRTTypeLayoutKind = WinRTTypeLayoutKind.Auto,
    val packingSize: Int? = null,
    val classSize: Int? = null,
) {
    fun normalized(): WinRTTypeLayout =
        copy(
            packingSize = packingSize?.takeIf { it > 0 },
            classSize = classSize?.takeIf { it > 0 },
        )

    internal fun merge(other: WinRTTypeLayout): WinRTTypeLayout {
        val left = normalized()
        val right = other.normalized()
        return WinRTTypeLayout(
            kind = if (left.kind != WinRTTypeLayoutKind.Auto) left.kind else right.kind,
            packingSize = left.packingSize ?: right.packingSize,
            classSize = left.classSize ?: right.classSize,
        )
    }
}

/** Metadata in declaration order, including repeated applications. */
interface WinRTAttributedDefinition {
    val customAttributes: List<WinRTCustomAttributeDefinition>
}

// Both normalization and cross-file merging use the same identity and ordering rules.
// Reduce entries directly, avoiding a list of duplicates for every distinct member.
private fun <T : Any, K> List<T>.mergedBy(
    order: Comparator<T>?,
    key: (T) -> K,
    merge: (T, T) -> T,
): List<T> {
    if (isEmpty()) return emptyList()
    if (size == 1) return this
    val unique = LinkedHashMap<K, T>(size)
    for (item in this) {
        val id = key(item)
        val previous = unique[id]
        unique[id] = if (previous == null) item else merge(previous, item)
    }
    return if (order == null) unique.values.toList() else unique.values.sortedWith(order)
}

@Serializable
data class WinRTEnumMemberDefinition(
    val name: String,
    val valueBits: ULong,
    override val customAttributes: List<WinRTCustomAttributeDefinition> = emptyList(),
) : WinRTAttributedDefinition {
    fun normalized(): WinRTEnumMemberDefinition =
        copy(name = name.trim(), customAttributes = customAttributes.normalizedAttributes())

    internal fun merge(other: WinRTEnumMemberDefinition): WinRTEnumMemberDefinition {
        require(name == other.name) {
            "Can only merge identical enum members: $name vs ${other.name}"
        }
        require(valueBits == other.valueBits) {
            "Can only merge enum members with identical values: $name=$valueBits vs ${other.name}=${other.valueBits}"
        }
        return copy(customAttributes = customAttributes.mergeAttributes(other.customAttributes))
    }
}

@Serializable
data class WinRTFieldDefinition(
    val name: String,
    val typeName: String,
    val flags: Int = 0,
    val rowId: Int? = null,
    val offset: Int? = null,
    val isStatic: Boolean = false,
    val isLiteral: Boolean = false,
    val isInitOnly: Boolean = false,
    val hasConstant: Boolean = false,
    val constantValueBits: ULong? = null,
    val constantElementType: Int? = null,
    val abiSize: Int? = null,
    val abiAlignment: Int? = null,
    val isBlittable: Boolean = false,
    val typeSignature: WinRTTypeRef? = null,
    override val customAttributes: List<WinRTCustomAttributeDefinition> = emptyList(),
    val constantStringValue: String? = null,
) : WinRTAttributedDefinition {
    val type: WinRTTypeRef
        get() = typeSignature ?: WinRTTypeRef.fromDisplayName(typeName)

    fun normalized(): WinRTFieldDefinition {
        val normalizedType = type.normalized()
        return copy(
            customAttributes = customAttributes.normalizedAttributes(),
            name = name.trim(),
            typeName = normalizedType.typeName,
            typeSignature = normalizedType,
            rowId = rowId?.takeIf { it > 0 },
            offset = offset?.takeIf { it >= 0 },
            abiSize = abiSize?.takeIf { it > 0 },
            abiAlignment = abiAlignment?.takeIf { it > 0 },
        )
    }
}

@Serializable
data class WinRTGenericParameterDefinition(
    val name: String,
    val index: Int,
    val flags: Int = 0,
    val constraints: List<String> = emptyList(),
) {
    val constraintTypes: List<WinRTTypeRef>
        get() = constraints.map(WinRTTypeRef::fromDisplayName)

    fun normalized(): WinRTGenericParameterDefinition =
        copy(
            name = name.trim().ifBlank { "T${index.coerceAtLeast(0)}" },
            index = index.coerceAtLeast(0),
            constraints = constraintTypes
                .map(WinRTTypeRef::normalized)
                .map(WinRTTypeRef::typeName)
                .distinct()
                .sorted(),
        )

    internal fun merge(other: WinRTGenericParameterDefinition): WinRTGenericParameterDefinition {
        require(index == other.index) {
            "Can only merge generic parameters with the same index: $index vs ${other.index}"
        }
        val left = normalized()
        val right = other.normalized()
        return WinRTGenericParameterDefinition(
            name = left.name.ifBlank { right.name },
            index = left.index,
            flags = left.flags or right.flags,
            constraints = (left.constraints + right.constraints).distinct().sorted(),
        )
    }
}

@Serializable
sealed interface WinRTCustomAttributeValue {
    @Serializable
    @SerialName("string")
    data class StringValue(val value: String?) : WinRTCustomAttributeValue
    @Serializable
    @SerialName("type")
    data class TypeValue(val typeName: String?) : WinRTCustomAttributeValue
    @Serializable
    @SerialName("boolean")
    data class BooleanValue(val value: Boolean) : WinRTCustomAttributeValue
    @Serializable
    @SerialName("integral")
    data class IntegralValue(val value: Long) : WinRTCustomAttributeValue
    @Serializable
    @SerialName("floatingPoint")
    data class FloatingPointValue(val value: Double) : WinRTCustomAttributeValue
    @Serializable
    @SerialName("enum")
    data class EnumValue(val enumTypeName: String, val value: Long) : WinRTCustomAttributeValue
    @Serializable
    @SerialName("array")
    data class ArrayValue(val values: List<WinRTCustomAttributeValue>) : WinRTCustomAttributeValue
    @Serializable
    @SerialName("null")
    data object NullValue : WinRTCustomAttributeValue

    val stringValue: String?
        get() = when (this) {
            is StringValue -> value
            is TypeValue -> typeName
            else -> null
        }
}

@Serializable
data class WinRTCustomAttributeNamedArgument(
    val name: String,
    val value: WinRTCustomAttributeValue,
    val isField: Boolean = false,
) {
    fun normalized(): WinRTCustomAttributeNamedArgument = copy(name = name.trim())
}

@Serializable
data class WinRTCustomAttributeDefinition(
    val typeName: String,
    val fixedArguments: List<WinRTCustomAttributeValue> = emptyList(),
    val namedArguments: List<WinRTCustomAttributeNamedArgument> = emptyList(),
) {
    val stringArguments: List<String>
        get() = fixedArguments.mapNotNull(WinRTCustomAttributeValue::stringValue)

    fun normalized(): WinRTCustomAttributeDefinition {
        // WinMD names are already qualified. Avoid parsing the same attribute type for every use.
        if (typeName.endsWith("Attribute") && !typeName.first().isWhitespace() && namedArguments.isEmpty()) return this
        return copy(
            typeName = WinRTTypeRef.fromDisplayName(typeName).normalized().typeName,
            namedArguments = namedArguments.map(WinRTCustomAttributeNamedArgument::normalized),
        )
    }
}

private fun List<WinRTCustomAttributeDefinition>.normalizedAttributes(): List<WinRTCustomAttributeDefinition> {
    if (isEmpty()) return emptyList()
    return when (size) {
        1 -> listOf(first().normalized())
        else -> map(WinRTCustomAttributeDefinition::normalized)
    }
}

private fun List<WinRTCustomAttributeDefinition>.mergeAttributes(
    other: List<WinRTCustomAttributeDefinition>,
): List<WinRTCustomAttributeDefinition> = when {
    isEmpty() -> other
    other.isEmpty() -> this
    else -> this + other
}

@Serializable
data class WinRTInterfaceImplementationDefinition(
    val interfaceName: String,
    val isDefault: Boolean = false,
    val isOverridable: Boolean = false,
    val isProtected: Boolean = false,
    override val customAttributes: List<WinRTCustomAttributeDefinition> = emptyList(),
) : WinRTAttributedDefinition {
    val interfaceType: WinRTTypeRef
        get() = WinRTTypeRef.fromDisplayName(interfaceName)

    fun normalized(): WinRTInterfaceImplementationDefinition {
        val normalizedInterfaceType = interfaceType.normalized()
        return copy(
            interfaceName = normalizedInterfaceType.typeName,
            customAttributes = customAttributes.normalizedAttributes(),
        )
    }

    internal fun merge(other: WinRTInterfaceImplementationDefinition): WinRTInterfaceImplementationDefinition {
        require(interfaceName == other.interfaceName) {
            "Can only merge identical interface implementations: $interfaceName vs ${other.interfaceName}"
        }
        return WinRTInterfaceImplementationDefinition(
            interfaceName = interfaceName,
            isDefault = isDefault || other.isDefault,
            isOverridable = isOverridable || other.isOverridable,
            isProtected = isProtected || other.isProtected,
            customAttributes = customAttributes.mergeAttributes(other.customAttributes),
        )
    }
}

@Serializable
enum class WinRTMethodImplementationMemberKind {
    MethodDefinition,
    MemberReference,
    Unknown,
}

@Serializable
data class WinRTMethodImplementationMember(
    val kind: WinRTMethodImplementationMemberKind,
    val rowId: Int,
    val name: String? = null,
    val ownerTypeName: String? = null,
) {
    fun normalized(): WinRTMethodImplementationMember =
        copy(
            name = name?.trim()?.takeIf(String::isNotEmpty),
            ownerTypeName = ownerTypeName?.trim()?.takeIf(String::isNotEmpty),
        )
}

@Serializable
data class WinRTMethodImplementationDefinition(
    val classTypeName: String,
    val body: WinRTMethodImplementationMember,
    val declaration: WinRTMethodImplementationMember,
) {
    fun normalized(): WinRTMethodImplementationDefinition =
        copy(
            classTypeName = WinRTTypeRef.fromDisplayName(classTypeName).normalized().typeName,
            body = body.normalized(),
            declaration = declaration.normalized(),
        )
}

@Serializable
data class WinRTActivationShape(
    val isActivatable: Boolean = false,
    val activatableFactoryInterfaceName: String? = null,
    val staticInterfaceNames: List<String> = emptyList(),
    val composableFactoryInterfaceName: String? = null,
    val factories: List<WinRTAttributedFactoryShape> = emptyList(),
) {
    val activatableFactoryInterface: WinRTTypeRef?
        get() = activatableFactoryInterfaceName?.let(WinRTTypeRef::fromDisplayName)

    val staticInterfaces: List<WinRTTypeRef>
        get() = staticInterfaceNames.map(WinRTTypeRef::fromDisplayName)

    val composableFactoryInterface: WinRTTypeRef?
        get() = composableFactoryInterfaceName?.let(WinRTTypeRef::fromDisplayName)

    fun normalized(): WinRTActivationShape {
        val normalizedStaticInterfaces = staticInterfaces
            .map(WinRTTypeRef::normalized)
            .distinctBy(WinRTTypeRef::typeName)
            .sortedWith { a, b -> a.typeName.compareTo(b.typeName) }
        return copy(
            activatableFactoryInterfaceName = activatableFactoryInterface?.normalized()?.typeName,
            staticInterfaceNames = normalizedStaticInterfaces.map(WinRTTypeRef::typeName),
            composableFactoryInterfaceName = composableFactoryInterface?.normalized()?.typeName,
            factories = factories.normalizedAttributedFactories(),
        )
    }

    internal fun merge(other: WinRTActivationShape): WinRTActivationShape {
        val left = normalized()
        val right = other.normalized()
        return WinRTActivationShape(
            isActivatable = left.isActivatable || right.isActivatable,
            activatableFactoryInterfaceName = left.activatableFactoryInterfaceName ?: right.activatableFactoryInterfaceName,
            staticInterfaceNames = (left.staticInterfaceNames + right.staticInterfaceNames).distinct().sorted(),
            composableFactoryInterfaceName = left.composableFactoryInterfaceName ?: right.composableFactoryInterfaceName,
            factories = (left.factories + right.factories).normalizedAttributedFactories(),
        )
    }
}

@Serializable
enum class WinRTAttributedFactoryKind {
    Activatable,
    Static,
    Composable,
}

@Serializable
data class WinRTAttributedFactoryShape(
    val interfaceName: String,
    val kind: WinRTAttributedFactoryKind,
    val isVisible: Boolean = false,
    val contractVersion: WinRTContractVersionMetadata? = null,
    val version: Long? = null,
) {
    val interfaceType: WinRTTypeRef
        get() = WinRTTypeRef.fromDisplayName(interfaceName)

    fun normalized(): WinRTAttributedFactoryShape =
        copy(interfaceName = interfaceType.normalized().typeName, contractVersion = contractVersion?.normalized())

    /** The interface owns its attributes, even when declared in a different WinMD. */
    fun interfaceDefinition(model: WinRTMetadataModel): WinRTTypeDefinition? =
        model.typesByQualifiedName[interfaceName]
}

private fun List<WinRTAttributedFactoryShape>.normalizedAttributedFactories(): List<WinRTAttributedFactoryShape> {
    if (isEmpty()) return emptyList()
    // Keep distinct contract/version applications on the same interface.
    val merged = linkedMapOf<WinRTAttributedFactoryShape, WinRTAttributedFactoryShape>()
    for (value in this) {
        val factory = value.normalized()
        val key = if (factory.isVisible) factory.copy(isVisible = false) else factory
        if (factory.isVisible) merged[key] = factory else merged.putIfAbsent(key, factory)
    }
    return merged.values.sortedWith(compareBy({ it.interfaceName }, { it.kind.ordinal }))
}

@Serializable
data class WinRTContractVersionMetadata(
    val contractName: String?,
    val version: Long,
    val majorVersion: Int = (version ushr 16).toInt(),
    val platformVersion: String? = null,
) {
    fun normalized(): WinRTContractVersionMetadata =
        copy(contractName = contractName?.trim()?.takeIf(String::isNotEmpty))
}

@Serializable
data class WinRTDeprecationMetadata(
    val message: String?,
    val kind: Long?,
    val version: Long?,
    val contractName: String?,
) {
    fun normalized(): WinRTDeprecationMetadata =
        copy(
            message = message?.trim(),
            contractName = contractName?.trim()?.takeIf(String::isNotEmpty),
        )
}

@Serializable
data class WinRTAvailabilityMetadata(
    val contractVersion: WinRTContractVersionMetadata? = null,
    val version: Long? = null,
    val previousContractVersions: List<WinRTContractVersionMetadata> = emptyList(),
    val deprecations: List<WinRTDeprecationMetadata> = emptyList(),
    val threadingModel: Long? = null,
    val marshalingBehavior: Long? = null,
    val isMuse: Boolean = false,
    val isWebHostHidden: Boolean = false,
) {
    fun normalized(): WinRTAvailabilityMetadata =
        copy(
            contractVersion = contractVersion?.normalized(),
            previousContractVersions = previousContractVersions.map(WinRTContractVersionMetadata::normalized),
            deprecations = deprecations.map(WinRTDeprecationMetadata::normalized),
        )

    internal fun merge(other: WinRTAvailabilityMetadata): WinRTAvailabilityMetadata {
        val left = normalized()
        val right = other.normalized()
        return WinRTAvailabilityMetadata(
            contractVersion = left.contractVersion ?: right.contractVersion,
            version = left.version ?: right.version,
            previousContractVersions = left.previousContractVersions + right.previousContractVersions,
            deprecations = left.deprecations + right.deprecations,
            threadingModel = left.threadingModel ?: right.threadingModel,
            marshalingBehavior = left.marshalingBehavior ?: right.marshalingBehavior,
            isMuse = left.isMuse || right.isMuse,
            isWebHostHidden = left.isWebHostHidden || right.isWebHostHidden,
        )
    }
}

@Serializable
enum class WinRTParameterDirection {
    In,
    Ref,
    Out,
}

@Serializable
data class WinRTParameterDefinition(
    val name: String,
    val typeName: String,
    val direction: WinRTParameterDirection = WinRTParameterDirection.In,
    val typeIsByRef: Boolean = false,
    val isInParameter: Boolean = false,
    val isOutParameter: Boolean = false,
    val hasDefaultValue: Boolean = false,
    val defaultValueBits: ULong? = null,
    val defaultValueElementType: Int? = null,
    val typeSignature: WinRTTypeRef? = null,
    override val customAttributes: List<WinRTCustomAttributeDefinition> = emptyList(),
) : WinRTAttributedDefinition {
    val type: WinRTTypeRef
        get() = (typeSignature ?: WinRTTypeRef.fromDisplayName(typeName)).withByRef(typeIsByRef)

    fun normalized(): WinRTParameterDefinition {
        val normalizedType = type.normalized()
        return copy(
            customAttributes = customAttributes.normalizedAttributes(),
            name = name.trim(),
            typeName = normalizedType.typeName,
            typeSignature = normalizedType,
            typeIsByRef = normalizedType.isByRef,
        )
    }

    internal fun signatureKey(): String =
        "$name:${type.renderSignatureKey()}:$direction:$isInParameter:$isOutParameter:$hasDefaultValue:$defaultValueBits:$defaultValueElementType"
}

@Serializable
enum class WinRTMethodVisibility {
    Private,
    FamilyAndAssembly,
    Assembly,
    Family,
    FamilyOrAssembly,
    Public,
    Unknown,
}

@Serializable
data class WinRTMethodDefinition(
    val name: String,
    val returnTypeName: String,
    val parameters: List<WinRTParameterDefinition> = emptyList(),
    val genericParameterCount: Int = 0,
    val genericParameters: List<WinRTGenericParameterDefinition> = emptyList(),
    val isStatic: Boolean = false,
    val visibility: WinRTMethodVisibility = WinRTMethodVisibility.Unknown,
    val isSpecialName: Boolean = false,
    val isRuntimeSpecialName: Boolean = false,
    val overloadName: String? = null,
    val isDefaultOverload: Boolean = false,
    val isNoException: Boolean = false,
    val isRemoveOverload: Boolean = false,
    val isObjectEquals: Boolean = false,
    val isClassEquals: Boolean = false,
    val isObjectGetHashCode: Boolean = false,
    val returnParameterAttributes: List<WinRTCustomAttributeDefinition> = emptyList(),
    val returnTypeIsByRef: Boolean = false,
    val methodRowId: Int? = null,
    val returnTypeSignature: WinRTTypeRef? = null,
    override val customAttributes: List<WinRTCustomAttributeDefinition> = emptyList(),
) : WinRTAttributedDefinition {
    val returnType: WinRTTypeRef
        get() = (returnTypeSignature ?: WinRTTypeRef.fromDisplayName(returnTypeName)).withByRef(returnTypeIsByRef)

    fun normalized(): WinRTMethodDefinition {
        val normalizedReturnType = returnType.normalized()
        return copy(
            customAttributes = customAttributes.normalizedAttributes(),
            name = name.trim(),
            returnTypeName = normalizedReturnType.typeName,
            returnTypeSignature = normalizedReturnType,
            overloadName = overloadName?.trim()?.takeIf(String::isNotEmpty),
            genericParameterCount = maxOf(genericParameterCount, genericParameters.size),
            genericParameters = genericParameters
                .map(WinRTGenericParameterDefinition::normalized).mergedParameters(),
            returnParameterAttributes = returnParameterAttributes.normalizedAttributes(),
            returnTypeIsByRef = normalizedReturnType.isByRef,
            parameters = parameters.map(WinRTParameterDefinition::normalized),
            methodRowId = methodRowId?.takeIf { it > 0 },
        )
    }

    internal fun signatureKey(): String = buildString {
        append(if (isStatic) 'S' else 'I')
        append('|')
        append(name)
        append('|')
        append(returnType.renderSignatureKey())
        append('|')
        append(parameters.joinToString(",") { it.signatureKey() })
    }

    internal fun sortKey(): Pair<Int, String> = (methodRowId ?: Int.MAX_VALUE) to signatureKey()

    internal fun merge(other: WinRTMethodDefinition): WinRTMethodDefinition {
        require(signatureKey() == other.signatureKey()) {
            "Can only merge identical methods: ${signatureKey()} vs ${other.signatureKey()}"
        }
        val left = normalized()
        val right = other.normalized()
        return WinRTMethodDefinition(
            customAttributes = left.customAttributes.mergeAttributes(right.customAttributes),
            name = left.name,
            returnTypeName = left.returnTypeName,
            returnTypeSignature = left.returnTypeSignature,
            parameters = left.parameters.mapIndexed { index, parameter ->
                val attributes = parameter.customAttributes.mergeAttributes(right.parameters[index].customAttributes)
                if (attributes === parameter.customAttributes) parameter else parameter.copy(customAttributes = attributes)
            },
            genericParameterCount = maxOf(left.genericParameterCount, right.genericParameterCount),
            genericParameters = (left.genericParameters + right.genericParameters).mergedParameters(),
            isStatic = left.isStatic,
            visibility = left.visibility,
            isSpecialName = left.isSpecialName || right.isSpecialName,
            isRuntimeSpecialName = left.isRuntimeSpecialName || right.isRuntimeSpecialName,
            overloadName = left.overloadName ?: right.overloadName,
            isDefaultOverload = left.isDefaultOverload || right.isDefaultOverload,
            isNoException = left.isNoException || right.isNoException,
            isRemoveOverload = left.isRemoveOverload || right.isRemoveOverload,
            isObjectEquals = left.isObjectEquals || right.isObjectEquals,
            isClassEquals = left.isClassEquals || right.isClassEquals,
            isObjectGetHashCode = left.isObjectGetHashCode || right.isObjectGetHashCode,
            returnParameterAttributes = left.returnParameterAttributes.mergeAttributes(right.returnParameterAttributes),
            returnTypeIsByRef = left.returnTypeIsByRef || right.returnTypeIsByRef,
            methodRowId = listOfNotNull(left.methodRowId, right.methodRowId).minOrNull(),
        )
    }
}

@Serializable
data class WinRTPropertyDefinition(
    val name: String,
    val typeName: String,
    val isStatic: Boolean = false,
    val getterMethodName: String? = null,
    val setterMethodName: String? = null,
    val getterMethodRowId: Int? = null,
    val setterMethodRowId: Int? = null,
    val isNoException: Boolean = false,
    val hasValidAccessors: Boolean = true,
    val typeSignature: WinRTTypeRef? = null,
    override val customAttributes: List<WinRTCustomAttributeDefinition> = emptyList(),
) : WinRTAttributedDefinition {
    val isReadOnly: Boolean
        get() = setterMethodName == null && setterMethodRowId == null

    val type: WinRTTypeRef
        get() = typeSignature ?: WinRTTypeRef.fromDisplayName(typeName)

    fun normalized(): WinRTPropertyDefinition {
        val normalizedType = type.normalized()
        return copy(
            customAttributes = customAttributes.normalizedAttributes(),
            name = name.trim(),
            typeName = normalizedType.typeName,
            typeSignature = normalizedType,
            getterMethodName = getterMethodName?.trim(),
            setterMethodName = setterMethodName?.trim(),
            getterMethodRowId = getterMethodRowId?.takeIf { it > 0 },
            setterMethodRowId = setterMethodRowId?.takeIf { it > 0 },
        )
    }

    internal fun signatureKey(): String = buildString {
        append(if (isStatic) 'S' else 'I')
        append('|')
        append(name)
        append('|')
        append(type.normalized().typeName)
    }

    internal fun sortKey(): Pair<Int, String> =
        (getterMethodRowId ?: setterMethodRowId ?: Int.MAX_VALUE) to signatureKey()

    internal fun merge(other: WinRTPropertyDefinition): WinRTPropertyDefinition {
        require(name == other.name && typeName == other.typeName) {
            "Can only merge identical properties: $name:$typeName vs ${other.name}:${other.typeName}"
        }
        val left = normalized()
        val right = other.normalized()
        return WinRTPropertyDefinition(
            customAttributes = left.customAttributes.mergeAttributes(right.customAttributes),
            name = left.name,
            typeName = left.typeName,
            typeSignature = left.typeSignature,
            isStatic = left.isStatic || right.isStatic,
            getterMethodName = left.getterMethodName ?: right.getterMethodName,
            setterMethodName = left.setterMethodName ?: right.setterMethodName,
            getterMethodRowId = listOfNotNull(left.getterMethodRowId, right.getterMethodRowId).minOrNull(),
            setterMethodRowId = listOfNotNull(left.setterMethodRowId, right.setterMethodRowId).minOrNull(),
            isNoException = left.isNoException || right.isNoException,
            hasValidAccessors = left.hasValidAccessors && right.hasValidAccessors,
        )
    }
}

@Serializable
data class WinRTEventDefinition(
    val name: String,
    val delegateTypeName: String,
    val isStatic: Boolean = false,
    val addMethodName: String? = null,
    val removeMethodName: String? = null,
    val addMethodRowId: Int? = null,
    val removeMethodRowId: Int? = null,
    val hasValidAccessors: Boolean = true,
    val delegateTypeSignature: WinRTTypeRef? = null,
    override val customAttributes: List<WinRTCustomAttributeDefinition> = emptyList(),
) : WinRTAttributedDefinition {
    val delegateType: WinRTTypeRef
        get() = delegateTypeSignature ?: WinRTTypeRef.fromDisplayName(delegateTypeName)

    fun normalized(): WinRTEventDefinition {
        val normalizedDelegateType = delegateType.normalized()
        return copy(
            customAttributes = customAttributes.normalizedAttributes(),
            name = name.trim(),
            delegateTypeName = normalizedDelegateType.typeName,
            delegateTypeSignature = normalizedDelegateType,
            addMethodName = addMethodName?.trim(),
            removeMethodName = removeMethodName?.trim(),
            addMethodRowId = addMethodRowId?.takeIf { it > 0 },
            removeMethodRowId = removeMethodRowId?.takeIf { it > 0 },
        )
    }

    internal fun signatureKey(): String = buildString {
        append(if (isStatic) 'S' else 'I')
        append('|')
        append(name)
        append('|')
        append(delegateType.normalized().typeName)
    }

    internal fun sortKey(): Pair<Int, String> =
        (addMethodRowId ?: removeMethodRowId ?: Int.MAX_VALUE) to signatureKey()

    internal fun merge(other: WinRTEventDefinition): WinRTEventDefinition {
        require(name == other.name && delegateTypeName == other.delegateTypeName) {
            "Can only merge identical events: $name:$delegateTypeName vs ${other.name}:${other.delegateTypeName}"
        }
        val left = normalized()
        val right = other.normalized()
        return WinRTEventDefinition(
            customAttributes = left.customAttributes.mergeAttributes(right.customAttributes),
            name = left.name,
            delegateTypeName = left.delegateTypeName,
            delegateTypeSignature = left.delegateTypeSignature,
            isStatic = left.isStatic || right.isStatic,
            addMethodName = left.addMethodName ?: right.addMethodName,
            removeMethodName = left.removeMethodName ?: right.removeMethodName,
            addMethodRowId = listOfNotNull(left.addMethodRowId, right.addMethodRowId).minOrNull(),
            removeMethodRowId = listOfNotNull(left.removeMethodRowId, right.removeMethodRowId).minOrNull(),
            hasValidAccessors = left.hasValidAccessors && right.hasValidAccessors,
        )
    }
}

internal val genericParameterOrder = Comparator<WinRTGenericParameterDefinition> { a, b -> a.index.compareTo(b.index) }
internal val interfaceImplementationOrder = Comparator<WinRTInterfaceImplementationDefinition> { a, b ->
    a.interfaceName.compareTo(b.interfaceName)
}
private val fieldOrder = compareBy<WinRTFieldDefinition>({ it.rowId ?: Int.MAX_VALUE }, { it.name })
private val implementationOrder = compareBy<WinRTMethodImplementationDefinition>(
    { it.declaration.ownerTypeName.orEmpty() }, { it.declaration.name.orEmpty() }, { it.body.name.orEmpty() },
)
private val methodOrder = compareBy<WinRTMethodDefinition>({ it.methodRowId ?: Int.MAX_VALUE }, { it.signatureKey() })
private val propertyOrder = compareBy<WinRTPropertyDefinition>(
    { it.getterMethodRowId ?: it.setterMethodRowId ?: Int.MAX_VALUE }, { it.signatureKey() },
)
private val eventOrder = compareBy<WinRTEventDefinition>(
    { it.addMethodRowId ?: it.removeMethodRowId ?: Int.MAX_VALUE }, { it.signatureKey() },
)

private fun List<WinRTGenericParameterDefinition>.mergedParameters() =
    mergedBy(genericParameterOrder, { it.index }) { a, b -> a.merge(b) }

private fun List<WinRTInterfaceImplementationDefinition>.mergedInterfaces() =
    mergedBy(interfaceImplementationOrder, { it.interfaceName }) { a, b -> a.merge(b) }

private fun List<WinRTEnumMemberDefinition>.mergedEnumMembers() =
    mergedBy(null, { it.name }) { a, b -> a.merge(b) }

private fun List<WinRTMethodDefinition>.mergedMethods() =
    mergedBy(methodOrder, { it.signatureKey() }) { a, b -> a.merge(b) }

private fun List<WinRTPropertyDefinition>.mergedProperties() =
    mergedBy(propertyOrder, { it.signatureKey() }) { a, b -> a.merge(b) }

private fun List<WinRTEventDefinition>.mergedEvents() =
    mergedBy(eventOrder, { it.signatureKey() }) { a, b -> a.merge(b) }

@Serializable
data class WinRTTypeDefinition(
    val namespace: String,
    val name: String,
    val kind: WinRTTypeKind = WinRTTypeKind.Unknown,
    @kotlinx.serialization.Serializable(with = WinRTGuidAsStringSerializer::class)
    val iid: Guid? = null,
    val baseTypeName: String? = null,
    val enumUnderlyingType: WinRTIntegralType? = null,
    val enumMembers: List<WinRTEnumMemberDefinition> = emptyList(),
    val fields: List<WinRTFieldDefinition> = emptyList(),
    val layout: WinRTTypeLayout = WinRTTypeLayout(),
    val isBlittable: Boolean = false,
    val abiSize: Int? = null,
    val abiAlignment: Int? = null,
    val isProjectionInternal: Boolean = false,
    val isExclusiveTo: Boolean = false,
    val isApiContract: Boolean = false,
    val isAttributeType: Boolean = false,
    val isStaticType: Boolean = false,
    val isSealedType: Boolean = false,
    val isFastAbi: Boolean = false,
    val gcPressureAmount: Int = 0,
    val defaultInterfaceName: String? = null,
    val implementedInterfaces: List<WinRTInterfaceImplementationDefinition> = emptyList(),
    val methodImplementations: List<WinRTMethodImplementationDefinition> = emptyList(),
    val genericParameterCount: Int = 0,
    val genericParameters: List<WinRTGenericParameterDefinition> = emptyList(),
    override val customAttributes: List<WinRTCustomAttributeDefinition> = emptyList(),
    val activation: WinRTActivationShape = WinRTActivationShape(),
    val availability: WinRTAvailabilityMetadata = WinRTAvailabilityMetadata(),
    val methods: List<WinRTMethodDefinition> = emptyList(),
    val properties: List<WinRTPropertyDefinition> = emptyList(),
    val events: List<WinRTEventDefinition> = emptyList(),
) : WinRTAttributedDefinition {
    val qualifiedName: String
        get() = if (namespace.isBlank()) name else "$namespace.$name"

    val baseType: WinRTTypeRef?
        get() = baseTypeName?.let(WinRTTypeRef::fromDisplayName)

    val defaultInterface: WinRTTypeRef?
        get() = defaultInterfaceName?.let(WinRTTypeRef::fromDisplayName)

    fun normalized(): WinRTTypeDefinition {
        return copy(
            namespace = namespace.trim(),
            name = name.trim(),
            baseTypeName = baseType?.normalized()?.typeName,
            enumUnderlyingType = enumUnderlyingType,
            enumMembers = enumMembers.map(WinRTEnumMemberDefinition::normalized).mergedEnumMembers(),
            fields = fields.map(WinRTFieldDefinition::normalized).sortedWith(fieldOrder),
            layout = layout.normalized(),
            abiSize = abiSize?.takeIf { it > 0 },
            abiAlignment = abiAlignment?.takeIf { it > 0 },
            defaultInterfaceName = defaultInterface?.normalized()?.typeName,
            implementedInterfaces = implementedInterfaces
                .map(WinRTInterfaceImplementationDefinition::normalized).mergedInterfaces(),
            methodImplementations = methodImplementations
                .map(WinRTMethodImplementationDefinition::normalized)
                .sortedWith(implementationOrder),
            genericParameters = genericParameters
                .map(WinRTGenericParameterDefinition::normalized).mergedParameters(),
            genericParameterCount = maxOf(
                genericParameterCount.coerceAtLeast(0),
                genericParameters.maxOfOrNull { it.index + 1 } ?: 0,
            ),
            customAttributes = customAttributes.normalizedAttributes(),
            activation = activation.normalized(),
            availability = availability.normalized(),
            methods = methods.map(WinRTMethodDefinition::normalized).mergedMethods(),
            properties = properties.map(WinRTPropertyDefinition::normalized).mergedProperties(),
            events = events.map(WinRTEventDefinition::normalized).mergedEvents(),
        )
    }

    internal fun merge(other: WinRTTypeDefinition): WinRTTypeDefinition {
        require(namespace == other.namespace && name == other.name) {
            "Can only merge identical qualified type names: $qualifiedName vs ${other.qualifiedName}"
        }

        val left = normalized()
        val right = other.normalized()
        val mergedIid = when {
            left.iid == null -> right.iid
            right.iid == null -> left.iid
            left.iid == right.iid -> left.iid
            else -> error("Conflicting WinRT IIDs for ${left.qualifiedName}: ${left.iid} vs ${right.iid}")
        }
        val mergedEnumUnderlyingType = when {
            left.enumUnderlyingType == null -> right.enumUnderlyingType
            right.enumUnderlyingType == null -> left.enumUnderlyingType
            left.enumUnderlyingType == right.enumUnderlyingType -> left.enumUnderlyingType
            else -> error("Can only merge identical enum underlying types: ${left.enumUnderlyingType} vs ${right.enumUnderlyingType}")
        }
        return WinRTTypeDefinition(
            namespace = left.namespace,
            name = left.name,
            kind = mergeKind(left.kind, right.kind),
            iid = mergedIid,
            baseTypeName = left.baseTypeName ?: right.baseTypeName,
            enumUnderlyingType = mergedEnumUnderlyingType,
            enumMembers = (left.enumMembers + right.enumMembers).mergedEnumMembers(),
            fields = (left.fields + right.fields).mergedBy(fieldOrder, { it.name }) { field, other ->
                field.copy(customAttributes = field.customAttributes.mergeAttributes(other.customAttributes))
            },
            layout = left.layout.merge(right.layout),
            isBlittable = left.isBlittable || right.isBlittable,
            abiSize = left.abiSize ?: right.abiSize,
            abiAlignment = left.abiAlignment ?: right.abiAlignment,
            isProjectionInternal = left.isProjectionInternal || right.isProjectionInternal,
            isExclusiveTo = left.isExclusiveTo || right.isExclusiveTo,
            isApiContract = left.isApiContract || right.isApiContract,
            isAttributeType = left.isAttributeType || right.isAttributeType,
            isStaticType = left.isStaticType || right.isStaticType,
            isSealedType = left.isSealedType || right.isSealedType,
            isFastAbi = left.isFastAbi || right.isFastAbi,
            gcPressureAmount = maxOf(left.gcPressureAmount, right.gcPressureAmount),
            defaultInterfaceName = left.defaultInterfaceName ?: right.defaultInterfaceName,
            implementedInterfaces = (left.implementedInterfaces + right.implementedInterfaces).mergedInterfaces(),
            methodImplementations = (left.methodImplementations + right.methodImplementations)
                .distinct()
                .sortedWith(implementationOrder),
            genericParameterCount = maxOf(left.genericParameterCount, right.genericParameterCount),
            genericParameters = (left.genericParameters + right.genericParameters).mergedParameters(),
            customAttributes = left.customAttributes.mergeAttributes(right.customAttributes),
            activation = left.activation.merge(right.activation),
            availability = left.availability.merge(right.availability),
            methods = (left.methods + right.methods).mergedMethods(),
            properties = (left.properties + right.properties).mergedProperties(),
            events = (left.events + right.events).mergedEvents(),
        )
    }
}

private val typeOrder = Comparator<WinRTTypeDefinition> { a, b -> a.name.compareTo(b.name) }

private fun List<WinRTTypeDefinition>.mergedTypes() =
    mergedBy(typeOrder, { it.name }) { a, b -> a.merge(b) }

@Serializable
data class WinRTNamespace(
    val name: String,
    val types: List<WinRTTypeDefinition>,
) {
    fun normalized(): WinRTNamespace =
        copy(
            name = name.trim(),
            types = types.map(WinRTTypeDefinition::normalized).mergedTypes(),
        )
}

@Serializable
data class WinRTMetadataModel(
    val namespaces: List<WinRTNamespace>,
    val windowsSdkSelections: List<WinRTWindowsSdkSelection> = emptyList(),
) {
    val universalApiContractMajorVersion: Int?
        get() = windowsSdkSelections
            .mapNotNull { selection ->
                selection.contractMajorVersion(WINDOWS_FOUNDATION_UNIVERSAL_API_CONTRACT)
            }
            .maxOrNull()

    // Like cswinrt's metadata cache, queries share one normalized input graph.
    // Only the result we own is marked; caller-created models and data-class copies
    // still normalize their inputs. This marker is neither serialized nor copied.
    @kotlinx.serialization.Transient
    private var normalizedSnapshot: Boolean = false

    @kotlinx.serialization.Transient
    private val normalizedTypeIndex = lazy { indexTypes() }

    /**
     * Read-only lookup in namespace and declaration order. The last definition of a qualified
     * name wins. An immutable normalized snapshot shares one index across readers. Raw models
     * and data-class copies reflect the current input lists on every access.
     */
    val typesByQualifiedName: Map<String, WinRTTypeDefinition>
        get() = if (normalizedSnapshot) normalizedTypeIndex.value else indexTypes()

    private fun indexTypes(): Map<String, WinRTTypeDefinition> = buildMap(namespaces.sumOf { it.types.size }) {
        for (namespace in namespaces) for (type in namespace.types) put(type.qualifiedName, type)
    }

    fun normalized(): WinRTMetadataModel =
        if (normalizedSnapshot) this else copy(
            namespaces = namespaces
                .map(WinRTNamespace::normalized)
                .groupBy { it.name }
                .values
                .map { duplicates ->
                    if (duplicates.size == 1) duplicates.first() else WinRTNamespace(
                        name = duplicates.first().name,
                        types = duplicates.flatMap(WinRTNamespace::types).mergedTypes(),
                    )
                }
                .sortedWith { a, b -> a.name.compareTo(b.name) },
            windowsSdkSelections = windowsSdkSelections.normalizedSelections(),
        ).resolveNormalizedLayouts()

    internal fun selectProjectionTypes(includedNames: Set<String>): WinRTMetadataModel {
        val subset = WinRTMetadataModel(namespaces.mapNotNull { namespace ->
            val selected = namespace.types.filter { it.qualifiedName in includedNames }
            if (selected.isEmpty()) null else WinRTNamespace(namespace.name, selected)
        })
        // Removing entire types preserves normalized signatures and order, but may change
        // which definition an unqualified field type resolves to. Recompute ABI layouts.
        return if (normalizedSnapshot) subset.resolveNormalizedLayouts() else subset.normalized()
    }

    private fun resolveNormalizedLayouts(): WinRTMetadataModel =
        withResolvedAbiLayouts().also { it.normalizedSnapshot = true }

    /** SDK contract selection changes projection policy, while layouts depend only on the merged namespaces. */
    fun withWindowsSdkSelections(selections: List<WinRTWindowsSdkSelection>): WinRTMetadataModel {
        if (!normalizedSnapshot) return copy(windowsSdkSelections = selections).normalized()
        if (selections == windowsSdkSelections) return this
        return copy(windowsSdkSelections = selections.normalizedSelections()).also { it.normalizedSnapshot = true }
    }
}

private fun List<WinRTWindowsSdkSelection>.normalizedSelections() =
    map(WinRTWindowsSdkSelection::normalized).distinct()
        .sortedWith { left, right -> compareWindowsSdkVersions(left.version, right.version) }

private const val WINDOWS_FOUNDATION_UNIVERSAL_API_CONTRACT = "Windows.Foundation.UniversalApiContract"

private fun mergeKind(left: WinRTTypeKind, right: WinRTTypeKind): WinRTTypeKind = when {
    left == right -> left
    left == WinRTTypeKind.Unknown -> right
    right == WinRTTypeKind.Unknown -> left
    else -> minOf(left, right)
}

private fun WinRTTypeRef.renderSignatureKey(): String {
    val normalizedType = normalized()
    return if (normalizedType.isByRef) "${normalizedType.typeName}&" else normalizedType.typeName
}
