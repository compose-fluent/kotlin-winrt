package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol

internal typealias WinRTProjectionCallSiteAbiCarrier =
    io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteAbiCarrier
internal typealias WinRTProjectionCallSiteRecipeKind =
    io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteRecipeKind
internal typealias WinRTProjectionCallSiteValueTransform =
    io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteValueTransform
internal typealias WinRTProjectionCallSiteReferenceAccess =
    io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteReferenceAccess
internal typealias WinRTProjectionCallSiteSlotDirection =
    io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteSlotDirection
internal typealias WinRTProjectionCallSiteOwnership =
    io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteOwnership
internal typealias WinRTProjectionCallSiteCallables =
    io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteCallables<IrSimpleFunctionSymbol>
internal typealias WinRTProjectionCallSiteStructField =
    io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteStructField<IrSimpleFunctionSymbol>
internal typealias WinRTProjectionCallSiteRecipe =
    io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteRecipe<IrSimpleFunctionSymbol>
internal typealias WinRTProjectionCallSiteSlot =
    io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteSlot<IrSimpleFunctionSymbol>
internal typealias WinRTProjectionCallSiteDescriptor =
    io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteDescriptor<IrSimpleFunctionSymbol>

/** Codec availability depends on the symbols visible to this compilation. */
internal fun WinRTProjectionCallSiteSlot.requireLowerable(): WinRTProjectionCallSiteSlot {
    recipe.projectedKotlinTypeName
    val storage = recipe.storageRecipe
    when (direction) {
        WinRTProjectionCallSiteSlotDirection.PASS_ARRAY,
        WinRTProjectionCallSiteSlotDirection.FILL_ARRAY -> {
            require(storage.kind == WinRTProjectionCallSiteRecipeKind.ARRAY)
            require(
                recipe.hasExactInputFactory ||
                    direction == WinRTProjectionCallSiteSlotDirection.PASS_ARRAY &&
                    recipe.kind == WinRTProjectionCallSiteRecipeKind.ARRAY &&
                    recipe.callables == null,
            )
            require(
                direction != WinRTProjectionCallSiteSlotDirection.FILL_ARRAY ||
                    recipe.callables?.copyFromAbi?.isNotBlank() == true,
            )
        }
        WinRTProjectionCallSiteSlotDirection.RECEIVE_ARRAY,
        WinRTProjectionCallSiteSlotDirection.OUT -> {
            require(direction == WinRTProjectionCallSiteSlotDirection.OUT || recipe.kind == WinRTProjectionCallSiteRecipeKind.ARRAY) {
                "$direction recipe '${recipe.typeSignature}' must expose array output storage directly."
            }
            require(storage.kind != WinRTProjectionCallSiteRecipeKind.ARRAY || recipe.hasExactOutputCodec || recipe.callables == null) {
                "$direction recipe '${recipe.typeSignature}' has no exact typed output codec."
            }
        }
        else -> require(storage.kind != WinRTProjectionCallSiteRecipeKind.ARRAY) {
            "$direction recipe '${recipe.typeSignature}' uses array storage and requires an array direction."
        }
    }
    require(
        when (direction) {
            WinRTProjectionCallSiteSlotDirection.IN,
            WinRTProjectionCallSiteSlotDirection.REF,
            WinRTProjectionCallSiteSlotDirection.PASS_ARRAY,
            WinRTProjectionCallSiteSlotDirection.FILL_ARRAY -> recipe.isLowerableInput
            else -> recipe.isLowerableOutput
        },
    ) { "$direction recipe '${recipe.typeSignature}' has no exact typed codec." }
    return this
}

/** Raw event/delegate ABI inputs are borrowed bits; the generated semantic decoder owns retention. */
internal val WinRTProjectionCallSiteRecipe.isDirectInboundRawAddress: Boolean
    get() = kind == WinRTProjectionCallSiteRecipeKind.COM_REFERENCE &&
        referenceAccess == WinRTProjectionCallSiteReferenceAccess.RAW_ADDRESS && !nullable

internal val WinRTProjectionCallSiteRecipe.inboundDecodeConsumesOwnedComReference: Boolean
    get() = kind == WinRTProjectionCallSiteRecipeKind.PROJECTION &&
        callables?.fromAbiConsumesOwnedReference == true

/** A consuming decoder takes over after the ABI call succeeds, including when decoding throws. */
internal val WinRTProjectionCallSiteSlot.decoderConsumesOwnedOutput: Boolean
    get() = ownership == WinRTProjectionCallSiteOwnership.OWNED &&
        recipe.callables?.fromAbiConsumesOwnedReference == true &&
        (recipe.kind == WinRTProjectionCallSiteRecipeKind.ARRAY ||
            recipe.kind == WinRTProjectionCallSiteRecipeKind.PROJECTION &&
            recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.COM_REFERENCE)

private val WinRTProjectionCallSiteRecipe.hasExactInputFactory: Boolean
    get() = kind == WinRTProjectionCallSiteRecipeKind.PROJECTION &&
        callables?.createMarshaler?.isNotBlank() == true &&
        1 + requireNotNull(callables).extraCarrierProperties.size == abiCarriers.size

private val WinRTProjectionCallSiteRecipe.hasExactOutputCodec: Boolean
    get() = callables?.fromAbi?.isNotBlank() == true &&
        (kind != WinRTProjectionCallSiteRecipeKind.ARRAY || requireNotNull(callables).disposeAbi.isNotBlank())

private val WinRTProjectionCallSiteRecipe.isLowerableInput: Boolean
    get() = when (kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE,
        WinRTProjectionCallSiteRecipeKind.HSTRING,
        WinRTProjectionCallSiteRecipeKind.GUID -> true
        WinRTProjectionCallSiteRecipeKind.ENUM -> callables?.toAbi?.isNotBlank() == true
        WinRTProjectionCallSiteRecipeKind.STRUCT -> if (abiCarriers.single() == WinRTProjectionCallSiteAbiCarrier.ADDRESS) {
            callables?.copyToAbi?.isNotBlank() == true
        } else {
            callables?.toAbi?.isNotBlank() == true || callables?.copyToAbi?.isNotBlank() == true
        }
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> referenceAccess in INPUT_REFERENCE_ACCESS
        WinRTProjectionCallSiteRecipeKind.ARRAY ->
            callables == null && children.single().isLowerableInput
        WinRTProjectionCallSiteRecipeKind.PROJECTION -> when {
            hasExactInputFactory -> true
            callables?.toAbi?.isNotBlank() == true -> abiCarriers.size == 1
            else -> children.single().isLowerableInput
        }
    }

private val WinRTProjectionCallSiteRecipe.isLowerableOutput: Boolean
    get() = when (kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE,
        WinRTProjectionCallSiteRecipeKind.HSTRING,
        WinRTProjectionCallSiteRecipeKind.GUID -> true
        WinRTProjectionCallSiteRecipeKind.ENUM -> callables?.fromAbi?.isNotBlank() == true
        WinRTProjectionCallSiteRecipeKind.STRUCT -> if (abiCarriers.single() == WinRTProjectionCallSiteAbiCarrier.ADDRESS) {
            callables?.fromAbi?.isNotBlank() == true
        } else {
            callables?.fromAbiCarrier?.isNotBlank() == true || callables?.fromAbi?.isNotBlank() == true
        }
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> referenceAccess in OUTPUT_REFERENCE_ACCESS
        WinRTProjectionCallSiteRecipeKind.ARRAY ->
            hasExactOutputCodec || callables == null && children.single().isLowerableOutput
        WinRTProjectionCallSiteRecipeKind.PROJECTION ->
            abiCarriers == listOf(WinRTProjectionCallSiteAbiCarrier.ADDRESS) &&
                callables?.fromAbi?.isNotBlank() == true
    }

private val INPUT_REFERENCE_ACCESS = setOf(
    WinRTProjectionCallSiteReferenceAccess.RAW_ADDRESS,
    WinRTProjectionCallSiteReferenceAccess.RAW_COM_PTR,
    WinRTProjectionCallSiteReferenceAccess.UNKNOWN_REFERENCE,
    WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE,
    WinRTProjectionCallSiteReferenceAccess.MANAGED_INSPECTABLE,
    WinRTProjectionCallSiteReferenceAccess.PROJECTED_INTERFACE,
    WinRTProjectionCallSiteReferenceAccess.PROJECTED_OBJECT,
)

private val OUTPUT_REFERENCE_ACCESS = setOf(
    WinRTProjectionCallSiteReferenceAccess.RAW_ADDRESS,
    WinRTProjectionCallSiteReferenceAccess.RAW_COM_PTR,
    WinRTProjectionCallSiteReferenceAccess.UNKNOWN_REFERENCE,
    WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE,
)
