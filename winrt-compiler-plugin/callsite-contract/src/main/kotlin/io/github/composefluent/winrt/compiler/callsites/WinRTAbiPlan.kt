package io.github.composefluent.winrt.compiler.callsites

/**
 * A closed ABI plan. S binds a generated callable to a backend symbol when one is available.
 * Source generation uses Nothing and depends only on the portable names and layout. No compiler
 * or KotlinPoet objects are required to describe a signature.
 */
enum class WinRTProjectionCallSiteReferenceAccess {
    RAW_ADDRESS,
    RAW_COM_PTR,
    UNKNOWN_REFERENCE,
    INSPECTABLE_REFERENCE,
    MANAGED_INSPECTABLE,
    PROJECTED_INTERFACE,
    PROJECTED_OBJECT,
}

data class WinRTProjectionCallSiteCallables<S>(
    val ownerFqName: String,
    val toAbi: String = "",
    val fromAbi: String = "",
    val copyToAbi: String = "",
    val copyFromAbi: String = "",
    val disposeAbi: String = "",
    val fromAbiCarrier: String = "",
    val createMarshaler: String = "",
    val carrierProperty: String = "",
    val extraCarrierProperties: List<String> = emptyList(),
    val closeMarshaler: String = "close",
    /** The exact fromAbi signature accepts an owning COM-reference wrapper, not a borrowed address. */
    val fromAbiConsumesOwnedReference: Boolean = false,
    /** Exact generated IR entry point when overload resolution cannot be represented by name/arity. */
    val fromAbiSymbol: S? = null,
    /** Explicit closed IReference<T> scalar decoder; no runtime type/category lookup. */
    val fromReferenceValueSymbol: S? = null,
    /** The generated codec invokes the exact ABI getter and owns its entire output. */
    val ownedGetterSymbol: S? = null,
    val borrowedSetterSymbol: S? = null,
    /** Metadata.wrap entry requiring the projected COM identity/lifetime decode path. */
    val projectedWrapSymbol: S? = null,
    val toAbiSymbol: S? = null,
    val copyToAbiSymbol: S? = null,
    val copyFromAbiSymbol: S? = null,
    val disposeAbiSymbol: S? = null,
    val fromAbiCarrierSymbol: S? = null,
    val createMarshalerSymbol: S? = null,
    val scopedNativeInspectable: Boolean = false,
) {
    init {
        require(ownerFqName.isNotBlank()) { "Typed ABI callables require an owner." }
        require(createMarshaler.isEmpty() || carrierProperty.isNotBlank()) {
            "A typed ABI marshaler factory requires its first carrier property."
        }
        require(createMarshaler.isEmpty() || closeMarshaler.isNotBlank()) {
            "A typed ABI marshaler factory requires a cleanup function."
        }
    }
}

data class WinRTProjectionCallSiteStructField<S>(
    val offsetBytes: Int,
    val recipe: WinRTProjectionCallSiteRecipe<S>,
) {
    init {
        require(offsetBytes >= 0) { "A struct field offset cannot be negative." }
    }
}

data class WinRTProjectionCallSiteRecipe<S>(
    val kind: WinRTProjectionCallSiteRecipeKind,
    val abiCarriers: List<WinRTProjectionCallSiteAbiCarrier>,
    val valueCarrier: WinRTProjectionCallSiteAbiCarrier? = null,
    val valueTransform: WinRTProjectionCallSiteValueTransform =
        WinRTProjectionCallSiteValueTransform.IDENTITY,
    val referenceAccess: WinRTProjectionCallSiteReferenceAccess? = null,
    val nullable: Boolean = false,
    val sizeBytes: Int = 0,
    val alignmentBytes: Int = 0,
    /** Exact generated interface handle for input selection or the declared default IID on raw owned output. */
    val projectedTypeHandleSymbol: S? = null,
    val callables: WinRTProjectionCallSiteCallables<S>? = null,
    val children: List<WinRTProjectionCallSiteRecipe<S>> = emptyList(),
    val fields: List<WinRTProjectionCallSiteStructField<S>> = emptyList(),
    val typeSignature: String,
) {
    init {
        require(typeSignature.isNotBlank()) { "A typed ABI recipe requires a closed type signature." }
        require(abiCarriers.isNotEmpty()) { "A typed ABI recipe must contribute at least one carrier." }
        require(sizeBytes >= 0 && alignmentBytes >= 0) { "A typed ABI layout cannot be negative." }
        when (kind) {
            WinRTProjectionCallSiteRecipeKind.VALUE -> {
                require(valueCarrier != null && abiCarriers == listOf(valueCarrier))
                require(valueCarrier != WinRTProjectionCallSiteAbiCarrier.ADDRESS)
                require(children.isEmpty() && fields.isEmpty() && callables == null && referenceAccess == null)
            }
            WinRTProjectionCallSiteRecipeKind.HSTRING ->
                require(valueCarrier == WinRTProjectionCallSiteAbiCarrier.ADDRESS && abiCarriers == listOf(valueCarrier))
            WinRTProjectionCallSiteRecipeKind.GUID -> {
                require(valueCarrier == WinRTProjectionCallSiteAbiCarrier.ADDRESS && abiCarriers == listOf(valueCarrier))
                require(sizeBytes == 16 && alignmentBytes > 0)
            }
            WinRTProjectionCallSiteRecipeKind.ENUM -> {
                require(children.size == 1 && children.single().kind == WinRTProjectionCallSiteRecipeKind.VALUE)
                require(callables?.toAbi?.isNotBlank() == true && callables.fromAbi.isNotBlank())
                require(abiCarriers == children.single().abiCarriers)
            }
            WinRTProjectionCallSiteRecipeKind.STRUCT -> {
                require(sizeBytes > 0 && alignmentBytes > 0)
                require(abiCarriers.size == 1 && valueCarrier == abiCarriers.single())
                require(abiCarriers.single() in STRUCT_CARRIERS)
            }
            WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> {
                require(valueCarrier == WinRTProjectionCallSiteAbiCarrier.ADDRESS && abiCarriers == listOf(valueCarrier))
                require(referenceAccess != null && children.isEmpty())
                require(
                    referenceAccess != WinRTProjectionCallSiteReferenceAccess.PROJECTED_INTERFACE ||
                        projectedTypeHandleSymbol != null,
                ) { "A projected interface input requires its exact generated type handle." }
            }
            WinRTProjectionCallSiteRecipeKind.ARRAY -> {
                require(children.size == 1)
                require(
                    abiCarriers == listOf(
                        WinRTProjectionCallSiteAbiCarrier.INT32,
                        WinRTProjectionCallSiteAbiCarrier.ADDRESS,
                    ),
                )
            }
            WinRTProjectionCallSiteRecipeKind.PROJECTION -> {
                require(children.size == 1 && callables != null) {
                    "Projection recipe '$typeSignature' requires one storage child and typed callables."
                }
                require(abiCarriers == children.single().abiCarriers) {
                    "Projection recipe '$typeSignature' carriers $abiCarriers disagree with storage " +
                        "carriers ${children.single().abiCarriers}."
                }
            }
        }
    }

    val storageRecipe: WinRTProjectionCallSiteRecipe<S>
        get() = if (kind == WinRTProjectionCallSiteRecipeKind.PROJECTION) children.single().storageRecipe else this

    val requiresNativeOwnership: Boolean
        get() = kind.requiresNativeOwnership(
            childOwnsResources = { children.any { it.requiresNativeOwnership } },
            hasDisposer = { callables?.disposeAbi?.isNotEmpty() == true },
            fieldOwnsResources = { fields.any { it.recipe.requiresNativeOwnership } },
        )

    val projectedKotlinTypeName: String
        get() = structuralProjectedKotlinTypeName()

    val storageSizeBytes: Int
        get() = when (kind) {
            WinRTProjectionCallSiteRecipeKind.GUID,
            WinRTProjectionCallSiteRecipeKind.STRUCT -> sizeBytes
            WinRTProjectionCallSiteRecipeKind.PROJECTION -> children.single().storageSizeBytes
            else -> valueCarrier?.storageSizeBytes ?: 0
        }
}

data class WinRTProjectionCallSiteSlot<S>(
    val direction: WinRTProjectionCallSiteSlotDirection,
    val ownership: WinRTProjectionCallSiteOwnership = WinRTProjectionCallSiteOwnership.NONE,
    val recipe: WinRTProjectionCallSiteRecipe<S>,
) {
    init {
        val expectedOwnership = direction.ownership(recipe.requiresNativeOwnership)
        require(ownership == expectedOwnership) {
            "$direction recipe '${recipe.typeSignature}' requires $expectedOwnership ownership, not $ownership."
        }
    }

    val abiCarriers: List<WinRTProjectionCallSiteAbiCarrier>
        get() = direction.abiCarriers(recipe.abiCarriers)

    val functionParameterCount: Int
        get() = direction.functionParameterCount
}

data class WinRTProjectionCallSiteDescriptor<S>(
    val hResultPolicy: WinRTProjectionCallSiteHResultPolicy = WinRTProjectionCallSiteHResultPolicy.CHECK,
    val slots: List<WinRTProjectionCallSiteSlot<S>> = emptyList(),
) {
    init {
        val resultIndexes = slots.indices.filter { index -> slots[index].direction.isProjectedResult }
        require(resultIndexes.size <= 1)
        require(resultIndexes.isEmpty() || resultIndexes.single() == slots.lastIndex)
        require(hResultPolicy != WinRTProjectionCallSiteHResultPolicy.RETURN || resultIndexes.isEmpty())
        require(slots.none { slot -> slot.direction == WinRTProjectionCallSiteSlotDirection.CALLER_OUT } || resultIndexes.isEmpty())
    }

    val functionParameterCount: Int
        get() = slots.sumOf(WinRTProjectionCallSiteSlot<S>::functionParameterCount)

    val projectedResultTypeName: String?
        get() = returnSlot?.recipe?.projectedKotlinTypeName

    val returnSlot: WinRTProjectionCallSiteSlot<S>?
        get() = slots.lastOrNull()?.takeIf { it.direction.isProjectedResult }

    val resultSlot: WinRTProjectionCallSiteSlot<S>? get() = returnSlot
}

private fun WinRTProjectionCallSiteRecipe<*>.structuralProjectedKotlinTypeName(): String {
    val projectedType = when (kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE -> requireNotNull(valueCarrier).projectedValueType(valueTransform)
        WinRTProjectionCallSiteRecipeKind.HSTRING -> "kotlin.String"
        WinRTProjectionCallSiteRecipeKind.GUID -> "io.github.composefluent.winrt.runtime.Guid"
        WinRTProjectionCallSiteRecipeKind.ENUM -> typeSignature.compoundProjectedType("Enum")
        WinRTProjectionCallSiteRecipeKind.STRUCT -> typeSignature.compoundProjectedType("Struct")
        WinRTProjectionCallSiteRecipeKind.ARRAY -> typeSignature.compoundProjectedType("Array")
        WinRTProjectionCallSiteRecipeKind.PROJECTION -> typeSignature.compoundProjectedType()
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> when (referenceAccess) {
            WinRTProjectionCallSiteReferenceAccess.RAW_ADDRESS -> "io.github.composefluent.winrt.runtime.RawAddress"
            WinRTProjectionCallSiteReferenceAccess.RAW_COM_PTR -> "io.github.composefluent.winrt.runtime.RawComPtr"
            WinRTProjectionCallSiteReferenceAccess.UNKNOWN_REFERENCE ->
                "io.github.composefluent.winrt.runtime.IUnknownReference"
            WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE ->
                "io.github.composefluent.winrt.runtime.InspectableReference"
            WinRTProjectionCallSiteReferenceAccess.MANAGED_INSPECTABLE ->
                typeSignature.compoundProjectedType()
            WinRTProjectionCallSiteReferenceAccess.PROJECTED_INTERFACE,
            WinRTProjectionCallSiteReferenceAccess.PROJECTED_OBJECT -> typeSignature.compoundProjectedType()
            null -> error("A COM reference requires a typed access strategy.")
        }
    }.replace(" ", "")
    return when {
        nullable && !projectedType.endsWith('?') -> "$projectedType?"
        !nullable -> projectedType.removeSuffix("?")
        else -> projectedType
    }
}

private fun WinRTProjectionCallSiteAbiCarrier.projectedValueType(
    transform: WinRTProjectionCallSiteValueTransform,
): String = when (transform) {
    WinRTProjectionCallSiteValueTransform.BOOLEAN -> "kotlin.Boolean"
    WinRTProjectionCallSiteValueTransform.CHAR16 -> "kotlin.Char"
    WinRTProjectionCallSiteValueTransform.UNSIGNED -> when (this) {
        WinRTProjectionCallSiteAbiCarrier.INT8 -> "kotlin.UByte"
        WinRTProjectionCallSiteAbiCarrier.INT16 -> "kotlin.UShort"
        WinRTProjectionCallSiteAbiCarrier.INT32 -> "kotlin.UInt"
        WinRTProjectionCallSiteAbiCarrier.INT64 -> "kotlin.ULong"
        else -> error("Unsigned values require an integral carrier.")
    }
    WinRTProjectionCallSiteValueTransform.IDENTITY -> when (this) {
        WinRTProjectionCallSiteAbiCarrier.INT8 -> "kotlin.Byte"
        WinRTProjectionCallSiteAbiCarrier.INT16 -> "kotlin.Short"
        WinRTProjectionCallSiteAbiCarrier.INT32 -> "kotlin.Int"
        WinRTProjectionCallSiteAbiCarrier.INT64 -> "kotlin.Long"
        WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> "kotlin.Float"
        WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> "kotlin.Double"
        WinRTProjectionCallSiteAbiCarrier.ADDRESS -> error("An address requires a non-value recipe.")
    }
}

private fun String.compoundProjectedType(expectedKind: String? = null): String {
    val open = indexOf('(')
    val separator = indexOf('|', open + 1)
    require(open > 0 && separator > open + 1 && endsWith(')')) {
        "Recipe type signature '$this' is not closed."
    }
    require(expectedKind == null || substring(0, open) == expectedKind)
    return substring(open + 1, separator).trim().also { projectedType -> require(projectedType.isNotBlank()) }
}

private val WinRTProjectionCallSiteAbiCarrier.storageSizeBytes: Int
    get() = when (this) {
        WinRTProjectionCallSiteAbiCarrier.INT8 -> 1
        WinRTProjectionCallSiteAbiCarrier.INT16 -> 2
        WinRTProjectionCallSiteAbiCarrier.INT32,
        WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> 4
        WinRTProjectionCallSiteAbiCarrier.ADDRESS,
        WinRTProjectionCallSiteAbiCarrier.INT64,
        WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> 8
    }

private val STRUCT_CARRIERS = setOf(
    WinRTProjectionCallSiteAbiCarrier.ADDRESS,
    WinRTProjectionCallSiteAbiCarrier.INT8,
    WinRTProjectionCallSiteAbiCarrier.INT16,
    WinRTProjectionCallSiteAbiCarrier.INT32,
    WinRTProjectionCallSiteAbiCarrier.INT64,
)
