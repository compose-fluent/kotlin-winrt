@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.compiler.callsites.lowering

import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_ARRAY_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_RAW_ADDRESS_FQ_NAME
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.irAs
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irBoolean
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irIfNull
import org.jetbrains.kotlin.ir.builders.irIfThen
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irImplicitCast
import org.jetbrains.kotlin.ir.builders.irIs
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irNull
import org.jetbrains.kotlin.ir.builders.irSet
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.builders.irUnit
import org.jetbrains.kotlin.ir.builders.irWhile
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.types.typeOrNull
import org.jetbrains.kotlin.ir.types.starProjectedType
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.name.FqName

internal fun WinRTCallSiteRecipeLowering.decodeResult(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    returnType: IrType,
    result: PreparedStorage,
    ownedOutputs: List<OwnedOutputState>,
    pluginContext: IrPluginContext,
): IrExpression? = builder.irBlock(resultType = returnType) {
    +claimConsumingOutput(builder, result.slot, result.storage, ownedOutputs)
    val value = irTemporary(
        decodeDirectResult(builder, returnType, result.slot.recipe, result.storage, result.slot, pluginContext)
            ?: return null,
        nameHint = "resultValue",
        isMutable = false,
        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
    )
    +(completeOwnedOutput(builder, function, result.slot, result.storage, ownedOutputs, pluginContext) ?: return null)
    +builder.irGet(value)
}

/** Claim before invoking a consuming decoder so the failure path cannot dispose its input twice. */
internal fun WinRTCallSiteRecipeLowering.claimConsumingOutput(
    builder: DeclarationIrBuilder,
    slot: WinRTProjectionCallSiteSlot,
    storage: OutputStorage,
    ownedOutputs: List<OwnedOutputState>,
): IrExpression {
    if (!slot.decoderConsumesOwnedOutput) return builder.irUnit()
    val output = ownedOutputs.singleOrNull { it.output.storage === storage } ?: return builder.irUnit()
    return builder.irSet(output.claimed.symbol, builder.irBoolean(true))
}

internal fun WinRTCallSiteRecipeLowering.completeOwnedOutput(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    slot: WinRTProjectionCallSiteSlot,
    storage: OutputStorage,
    ownedOutputs: List<OwnedOutputState>,
    pluginContext: IrPluginContext,
): IrExpression? {
    if (slot.decoderConsumesOwnedOutput) return builder.irUnit()
    val ownedOutput = ownedOutputs.singleOrNull { output -> output.output.storage === storage }
        ?: return builder.irUnit()
    return builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
        +builder.irSet(ownedOutput.claimed.symbol, builder.irBoolean(true))
        if (slot.recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.ARRAY ||
            slot.recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.STRUCT
        ) {
            +(cleanupOwnedRecipe(builder, function, slot.recipe, storage, pluginContext) ?: return null)
        }
        +builder.irUnit()
    }
}

internal fun WinRTCallSiteRecipeLowering.decodeDirectResult(
    builder: DeclarationIrBuilder,
    returnType: IrType,
    recipe: WinRTProjectionCallSiteRecipe,
    storage: OutputStorage,
    slot: WinRTProjectionCallSiteSlot,
    pluginContext: IrPluginContext,
): IrExpression? =
    when (recipe.kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE ->
            primitiveSymbols.fromAbi(builder, recipe, returnType, scalarRead(builder, recipe, storage) ?: return null)
        WinRTProjectionCallSiteRecipeKind.HSTRING -> {
            val frame = storage.scalarFrames.singleOrNull() ?: return null
            builder.irCall(scalarScratchFrameConsumeOwnedHString).apply { arguments[0] = builder.irGet(frame) }
        }
        WinRTProjectionCallSiteRecipeKind.GUID -> {
            val readGuid = platformAbiReadGuid ?: return null
            builder.irCall(readGuid).apply {
                arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
                arguments[1] = storage.addresses.single()
            }
        }
        WinRTProjectionCallSiteRecipeKind.ENUM -> {
            val child = recipe.children.single()
            val callables = recipe.callables ?: return null
            val fromAbi = (callables.fromAbiSymbol ?: resolver.codecFunction(callables.ownerFqName, callables.fromAbi, returnType = returnType)) ?: return null
            val childProjectedType = fromAbi.owner.recipeValueParameters().singleOrNull()?.type ?: return null
            val raw = decodeDirectResult(builder, childProjectedType, child, storage, slot, pluginContext)
                ?: return null
            emitEnumFromAbi(builder, returnType, raw) ?: resolver.call(builder, fromAbi, listOf(raw))
        }
        WinRTProjectionCallSiteRecipeKind.STRUCT -> decodeStructResult(builder, returnType, recipe, storage, slot)
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE ->
            decodeComReferenceResult(builder, returnType, recipe, storage)
        WinRTProjectionCallSiteRecipeKind.ARRAY -> {
            val callables = recipe.callables
            if (callables == null) {
                decodeDirectArrayResult(builder, returnType, recipe, storage, pluginContext)
            } else {
                if (callables.fromAbi.isBlank()) return null
                resolver.codecCall(builder, callables.ownerFqName, callables.fromAbi, callables.fromAbiSymbol, storage.addresses)
            }
        }
        WinRTProjectionCallSiteRecipeKind.PROJECTION -> {
            val callables = recipe.callables ?: return null
            if (callables.fromAbi.isBlank()) return null
            callables.projectedWrapSymbol?.let { fromAbi ->
                return decodeDirectProjectionResult(
                    builder = builder,
                    returnType = returnType,
                    recipe = recipe,
                    storage = storage,
                    slot = slot,
                    pluginContext = pluginContext,
                    fromAbi = fromAbi,
                )
            }
            val rawAddressType = resolver.classSymbol(WINRT_RAW_ADDRESS_FQ_NAME)?.owner?.defaultType ?: return null
            val raw = decodeDirectResult(
                builder,
                rawAddressType,
                recipe.children.single(),
                storage,
                slot,
                pluginContext,
            ) ?: return null
            resolver.codecCall(builder, callables.ownerFqName, callables.fromAbi, callables.fromAbiSymbol, listOf(raw))
                ?.let { expression ->
                    if (expression.type == returnType) expression else builder.irAs(expression, returnType)
                }
        }
    }

private fun WinRTCallSiteRecipeLowering.decodeDirectArrayResult(
    builder: DeclarationIrBuilder,
    returnType: IrType,
    recipe: WinRTProjectionCallSiteRecipe,
    storage: OutputStorage,
    pluginContext: IrPluginContext,
): IrExpression? {
    val addresses = storage.addresses.takeIf { it.size == 2 } ?: return null
    val elementRecipe = recipe.children.singleOrNull() ?: return null
    val arrayType = returnType as? IrSimpleType ?: return null
    if (arrayType.classFqName != KOTLIN_ARRAY_FQ_NAME) return null
    val elementType = arrayType.arguments.singleOrNull()?.typeOrNull ?: return null
    val arrayClass = arrayType.classOrNull ?: return null
    val setElement = arrayClass.functionNamedWithRegularParameterCount("set", 2) ?: return null
    val elementSize = arrayElementSizeBytes(elementRecipe) ?: return null
    val error = resolver.topLevelFunction(FqName("kotlin"), "error", listOf("kotlin.Any"), "kotlin.Nothing") ?: return null
    val isNull = platformAbiIsNullPointer ?: return null

    return builder.irBlock(resultType = returnType) {
        val length = irTemporary(
            readCarrier(builder, addresses[0], WinRTProjectionCallSiteAbiCarrier.INT32) ?: return null,
            nameHint = "resultArrayLength",
            isMutable = false,
        )
        val data = irTemporary(
            readCarrier(builder, addresses[1], WinRTProjectionCallSiteAbiCarrier.ADDRESS) ?: return null,
            nameHint = "resultArrayData",
            isMutable = false,
        )
        +builder.irIfThen(
            type = pluginContext.irBuiltIns.unitType,
            condition = intLessThan(builder, builder.irGet(length), builder.irInt(0)),
            thenPart = resolver.topLevelCall(
                builder,
                error,
                listOf(builder.irString("WinRT returned a negative array length.")),
            ),
        )
        +builder.irIfThen(
            type = pluginContext.irBuiltIns.unitType,
            condition = intLessThan(builder, builder.irInt(0), builder.irGet(length)),
            thenPart = builder.irIfThen(
                type = pluginContext.irBuiltIns.unitType,
                condition = builder.irCall(isNull).apply {
                    arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
                    arguments[1] = builder.irGet(data)
                },
                thenPart = resolver.topLevelCall(
                    builder,
                    error,
                    listOf(builder.irString("WinRT returned a null array buffer with a non-zero length.")),
                ),
            ),
        )
        val result = irTemporary(
            builder.irCall(pluginContext.irBuiltIns.arrayOfNulls, returnType).apply {
                typeArguments[0] = elementType
                arguments[0] = builder.irGet(length)
            },
            nameHint = "resultArray",
            isMutable = false,
        )
        val index = irTemporary(builder.irInt(0), nameHint = "arrayIndex", isMutable = true)
        val loop = builder.irWhile()
        loop.condition = intLessThan(builder, builder.irGet(index), builder.irGet(length))
        loop.body = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
            val address = arrayElementAddress(
                builder,
                builder.irGet(data),
                builder.irGet(index),
                elementSize,
            ) ?: abortCallSiteLowering("cannot address direct output array element")
            val element = decodeArrayElement(builder, elementRecipe, elementType, address)
                ?: abortCallSiteLowering("cannot decode direct array element ${elementRecipe.typeSignature}")
            +resolver.memberCall(
                builder,
                setElement,
                builder.irGet(result),
                listOf(builder.irGet(index), element),
            )
            +builder.irSet(index.symbol, intPlus(builder, builder.irGet(index), builder.irInt(1)))
        }
        +loop
        +builder.irGet(result)
    }
}

internal fun WinRTCallSiteRecipeLowering.cleanupOwnedDirectArray(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    storage: OutputStorage,
    pluginContext: IrPluginContext,
): IrExpression? {
    val addresses = storage.addresses.takeIf { it.size == 2 } ?: return null
    val elementRecipe = recipe.children.singleOrNull() ?: return null
    val elementSize = arrayElementSizeBytes(elementRecipe) ?: return null
    val isNull = platformAbiIsNullPointer ?: return null
    return builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
        val length = irTemporary(
            readCarrier(builder, addresses[0], WinRTProjectionCallSiteAbiCarrier.INT32) ?: return null,
            nameHint = "ownedArrayLength",
            isMutable = false,
        )
        val data = irTemporary(
            readCarrier(builder, addresses[1], WinRTProjectionCallSiteAbiCarrier.ADDRESS) ?: return null,
            nameHint = "ownedArrayData",
            isMutable = false,
        )
        val cleanupElements = if (arrayElementNeedsCleanup(elementRecipe)) {
            cleanupArrayElements(
                builder = builder,
                elementRecipe = elementRecipe,
                data = builder.irGet(data),
                length = builder.irGet(length),
                elementSize = elementSize,
                pluginContext = pluginContext,
            ) ?: abortCallSiteLowering("cannot clean direct output array elements")
        } else {
            builder.irUnit()
        }
        val free = objectCall(
            builder,
            winRTPlatformApiCoTaskMemFreeRaw,
            listOf(builder.irGet(data)),
        )
        +builder.irIfThenElse(
            type = pluginContext.irBuiltIns.unitType,
            condition = builder.irCall(isNull).apply {
                arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
                arguments[1] = builder.irGet(data)
            },
            thenPart = builder.irUnit(),
            elsePart = emitCleanupSequence(
                builder = builder,
                function = function,
                actions = listOf(cleanupElements, free),
                pluginContext = pluginContext,
                namePrefix = "ownedArrayCleanup",
            ) ?: return null,
        )
    }
}

private fun WinRTCallSiteRecipeLowering.decodeStructResult(
    builder: DeclarationIrBuilder,
    returnType: IrType,
    recipe: WinRTProjectionCallSiteRecipe,
    storage: OutputStorage,
    slot: WinRTProjectionCallSiteSlot,
): IrExpression? {
    val callables = recipe.callables ?: abortCallSiteLowering("struct result has no callable contract")
    val pointer = storage.addresses.singleOrNull()
        ?: abortCallSiteLowering("struct result has ${storage.addresses.size} storage addresses instead of one")
    val decode = if (recipe.abiCarriers.singleOrNull() != WinRTProjectionCallSiteAbiCarrier.ADDRESS &&
        callables.fromAbiCarrier.isNotBlank()
    ) {
        val raw = structCarrier(
            builder,
            storage.structFrame ?: abortCallSiteLowering("struct result has no scratch frame"),
            pointer,
            recipe.abiCarriers.single(),
        ) ?: abortCallSiteLowering("struct result cannot read ${recipe.abiCarriers.single()} carrier")
        resolver.codecCall(builder, callables.ownerFqName, callables.fromAbiCarrier, callables.fromAbiCarrierSymbol, listOf(raw))
    } else {
        resolver.codecCall(builder, callables.ownerFqName, callables.fromAbi, callables.fromAbiSymbol, listOf(pointer))
    } ?: abortCallSiteLowering(
        "struct result cannot call ${callables.ownerFqName}." +
            if (recipe.abiCarriers.singleOrNull() != WinRTProjectionCallSiteAbiCarrier.ADDRESS &&
                callables.fromAbiCarrier.isNotBlank()
            ) {
                callables.fromAbiCarrier
            } else {
                callables.fromAbi
            },
    )
    return if (decode.type == returnType) decode else builder.irAs(decode, returnType)
}

private fun WinRTCallSiteRecipeLowering.decodeDirectProjectionResult(
    builder: DeclarationIrBuilder,
    returnType: IrType,
    recipe: WinRTProjectionCallSiteRecipe,
    storage: OutputStorage,
    slot: WinRTProjectionCallSiteSlot,
    pluginContext: IrPluginContext,
    fromAbi: IrSimpleFunctionSymbol,
): IrExpression? {
    val child = recipe.children.singleOrNull() ?: return null
    val parameterType = fromAbi.owner.recipeValueParameters().singleOrNull()?.type ?: return null
    val interfaceId = child.projectedTypeHandleSymbol?.let { typeHandleGetter ->
        knownComReferenceInterfaceId(builder, typeHandleGetter) ?: return null
    }
    val rawAddressType = resolver.classSymbol(WINRT_RAW_ADDRESS_FQ_NAME)?.owner?.defaultType ?: return null
    val rawAddress = decodeDirectResult(
        builder,
        rawAddressType,
        child,
        storage,
        slot,
        pluginContext,
    ) ?: return null
    val isNull = platformAbiIsNullPointer ?: return null
    val abi = platformAbi ?: return null
    val error = if (recipe.nullable) {
        null
    } else {
        resolver.topLevelFunction(FqName("kotlin"), "error", listOf("kotlin.Any"), "kotlin.Nothing") ?: return null
    }
    val expectedClass = returnType.classOrNull
    // C++/WinRT selects the concrete wrapper at generation time. Keep the
    // legacy validator for handwritten interfaces; the proven base
    // has a final native-reference accessor, including its uninitialized state.
    val generatedLiveness = expectedClass?.owner?.superTypes?.any {
        it.classFqName == FqName("io.github.composefluent.winrt.runtime.WinRTObjectBase")
    } == true
    return builder.irBlock(resultType = returnType) {
        val address = irTemporary(
            rawAddress,
            nameHint = "projectionAbi",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        val nullResult = if (recipe.nullable) {
            builder.irNull(returnType)
        } else {
            resolver.topLevelCall(
                builder,
                requireNotNull(error),
                listOf(builder.irString("WINRT_E_NULL_ABI_RETURN")),
            )
        }
        val nonNullResult = builder.irBlock(resultType = returnType) {
            val fastCached = if (
                child.referenceAccess == WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE &&
                    expectedClass != null
            ) {
                irTemporary(
                    if (generatedLiveness) resolver.topLevelCall(
                        builder, tryFindOwnedRuntimeClassRcwCandidate, listOf(builder.irGet(address)),
                    ) else resolver.topLevelCall(
                        builder,
                        tryConsumeOwnedRuntimeClassRcw,
                        listOf(
                            builder.irGet(address),
                            IrClassReferenceImpl(
                                startOffset = 0,
                                endOffset = 0,
                                type = pluginContext.irBuiltIns.kClassClass.typeWith(expectedClass.starProjectedType),
                                symbol = expectedClass,
                                classType = expectedClass.starProjectedType,
                            ),
                        ),
                    ),
                    nameHint = "cachedRuntimeClass",
                    isMutable = false,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                )
            } else {
                null
            }
            val ownedFactory = if (child.referenceAccess == WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE) {
                // JVM recipes can omit TYPE_HANDLE. The selected wrap method
                // still identifies the projection's Metadata companion.
                fromAbi.owner.parent as? IrClass
            } else null
            fun ownedMethod(name: String) = ownedFactory?.declarations?.filterIsInstance<IrSimpleFunction>()?.singleOrNull {
                it.name.asString() == name &&
                    (it.visibility == DescriptorVisibilities.PUBLIC ||
                        it.visibility == DescriptorVisibilities.INTERNAL &&
                        it.origin != IrDeclarationOrigin.IR_EXTERNAL_DECLARATION_STUB) &&
                    it.recipeValueParameters().singleOrNull()?.type?.classFqName == WINRT_RAW_ADDRESS_FQ_NAME &&
                    it.returnType.classOrNull == returnType.classOrNull
            }
            val wrapOwned = ownedMethod("wrapOwned")
            fun wrapResult(metadata: IrVariable? = null): IrExpression = if (wrapOwned != null) {
                resolver.memberCall(
                    builder, wrapOwned.symbol,
                    metadata?.let { builder.irGet(it) } ?: builder.irGetObject((wrapOwned.parent as IrClass).symbol),
                    listOf(builder.irGet(address)),
                )
            } else {
                val reference = decodeComReferenceAddress(
                    builder = builder,
                    returnType = parameterType,
                    referenceAccess = child.referenceAccess,
                    address = builder.irGet(address),
                    interfaceId = interfaceId,
                    marshalingType = child.projectedTypeHandleSymbol?.let {
                        knownComReferenceMarshalingType(builder, it)
                    },
                ) ?: abortCallSiteLowering("plain projection output cannot construct ${parameterType.classFqName}")
                resolver.call(builder, fromAbi, listOf(reference))
            }.let { expression ->
                if (expression.type == returnType) expression else builder.irAs(expression, returnType)
            }
            if (fastCached == null) {
                +wrapResult()
            } else if (generatedLiveness) {
                val afterMiss = ownedMethod("wrapOwnedAfterCandidateMiss")
                fun miss(): IrExpression {
                    if (afterMiss == null) return wrapResult()
                    return builder.irBlock(resultType = returnType) {
                        // Both miss variants use the same companion. Keep its initialization
                        // below the hit test, even when both factory bodies are inlined.
                        val factory = (afterMiss.parent as IrClass).symbol
                        val metadata = if (directCallBackend.supportsNativeRecipeThunks) {
                            irTemporary(builder.irGetObject(factory), nameHint = "missMetadata")
                        } else null
                        +builder.irIfNull(
                            type = returnType,
                            subject = builder.irGet(fastCached),
                            thenPart = resolver.memberCall(
                                builder, afterMiss.symbol, metadata?.let { builder.irGet(it) } ?: builder.irGetObject(factory),
                                listOf(builder.irGet(address)),
                            ),
                            elsePart = wrapResult(metadata),
                        )
                    }
                }
                val live = builder.irIfThenElse(
                    type = pluginContext.irBuiltIns.booleanType,
                    condition = builder.irIs(builder.irGet(fastCached), returnType.makeNotNull()),
                    thenPart = resolver.topLevelCall(
                        builder, isLiveRuntimeClassRcwCandidate,
                        listOf(builder.irImplicitCast(builder.irGet(fastCached),
                            isLiveRuntimeClassRcwCandidate.owner.recipeValueParameters().single().type)),
                    ),
                    elsePart = builder.irBoolean(false),
                )
                +builder.irIfThenElse(
                    type = returnType, condition = live,
                    thenPart = builder.irBlock(resultType = returnType) {
                        val release = nativeInputHelpers?.release
                        +if (release != null) resolver.topLevelCall(builder, release, listOf(builder.irGet(address)))
                        else resolver.memberCall(builder, winRTPlatformApiReleaseRaw,
                            builder.irGetObject(requireNotNull(winRTPlatformApi)), listOf(builder.irGet(address)))
                        +builder.irImplicitCast(builder.irGet(fastCached), returnType)
                    },
                    elsePart = miss(),
                )
            } else {
                +builder.irIfNull(
                    type = returnType,
                    subject = builder.irGet(fastCached),
                    thenPart = wrapResult(),
                    elsePart = builder.irAs(builder.irGet(fastCached), returnType),
                )
            }
        }
        +builder.irIfThenElse(
            type = returnType,
            condition = builder.irCall(isNull).apply {
                arguments[0] = builder.irGetObject(abi)
                arguments[1] = builder.irGet(address)
            },
            thenPart = nullResult,
            elsePart = nonNullResult,
        )
    }
}
