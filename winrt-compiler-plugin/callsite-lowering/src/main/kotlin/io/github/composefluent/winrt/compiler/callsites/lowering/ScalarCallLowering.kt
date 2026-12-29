@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.compiler.callsites.lowering

import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_RAW_COM_PTR_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_INSPECTABLE_REFERENCE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_COM_OBJECT_REFERENCE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_RUNTIME_PACKAGE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteHResultPolicy
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irBoolean
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irIfThen
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irImplicitCast
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irNotEquals
import org.jetbrains.kotlin.ir.builders.irNull
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrExpressionBody
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.isNullable

import io.github.composefluent.winrt.compiler.callsites.lowering.WinRTCallSiteRecipeLowering.NativeHStringInput

// Custom codecs and opaque dependency bodies must keep their own factory.
private fun WinRTProjectionCallSiteRecipe.isStandardInspectableInput(): Boolean {
    val codec = callables ?: return false
    if (!nullable || !codec.scopedNativeInspectable || codec.copyFromAbi.isNotEmpty() ||
        codec.carrierProperty != "abi" || codec.closeMarshaler != "close" ||
        children.singleOrNull()?.referenceAccess != WinRTProjectionCallSiteReferenceAccess.MANAGED_INSPECTABLE
    ) return false
    val factory = codec.createMarshalerSymbol?.owner ?: return false
    val expression = when (val body = factory.body) {
        is IrExpressionBody -> body.expression
        is IrBlockBody -> (body.statements.singleOrNull() as? IrReturn)?.value
        else -> null
    }
    val call = expression as? IrCall ?: return false
    return call.symbol.owner.fqNameWhenAvailable?.asString() == "$WINRT_RUNTIME_PACKAGE_FQ_NAME.WinRTObjectMarshaller.createInputMarshaler" &&
        (call.arguments.lastOrNull() as? IrGetValue)?.symbol == factory.recipeValueParameters().singleOrNull()?.symbol
}

internal fun WinRTCallSiteRecipeLowering.emitFusedScalarOrVoidCall(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    descriptor: WinRTProjectionCallSiteDescriptor,
    slots: List<FoldedSlot>,
    parameters: List<IrValueParameter>,
    pluginContext: IrPluginContext,
): IrExpression? {
    if (descriptor.hResultPolicy != WinRTProjectionCallSiteHResultPolicy.CHECK) return null
    val prefix = if (directCallBackend.supportsNativeRecipeThunks) "winRTNative" else "winRTJvm"
    val receiver = when (parameters.first().type.classFqName) {
        WINRT_OBJECT_BASE_RECEIVER -> "$WINRT_OBJECT_BASE_RECEIVER<*>"
        WINRT_COM_OBJECT_REFERENCE_FQ_NAME -> WINRT_COM_OBJECT_REFERENCE_FQ_NAME.asString()
        else -> return null
    }
    if (slots.size == 2 && parameters.size == 4 && function.returnType == pluginContext.irBuiltIns.unitType &&
        parameters[0].type.classFqName == WINRT_COM_OBJECT_REFERENCE_FQ_NAME &&
        parameters[2].type == pluginContext.irBuiltIns.anyNType && parameters[3].type == pluginContext.irBuiltIns.intType &&
        slots.all { it.slot.direction == WinRTProjectionCallSiteSlotDirection.IN && it.slot.functionParameterCount == 1 } &&
        slots[1].slot.recipe.kind == WinRTProjectionCallSiteRecipeKind.VALUE &&
        slots[1].slot.recipe.abiCarriers.singleOrNull() == WinRTProjectionCallSiteAbiCarrier.INT32
    ) {
        val invoke = nativeInputHelpers?.invokeInspectableI32 ?: return null
        if (!slots[0].slot.recipe.isStandardInspectableInput()) return null
        return resolver.topLevelCall(builder, invoke, parameters.map { builder.irGet(it) })
    }
    if (slots.isEmpty() && parameters.size == 2 && function.returnType == pluginContext.irBuiltIns.unitType) {
        val invoke = resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, prefix + "InvokeNoArgs", listOf(receiver, "kotlin.Int"), "kotlin.Unit",
        ) ?: return null
        return resolver.topLevelCall(builder, invoke, parameters.map { builder.irGet(it) })
    }
    val slot = slots.singleOrNull()?.slot ?: return null
    if (parameters.size == 3 && function.returnType == pluginContext.irBuiltIns.unitType &&
        parameters[2].type == pluginContext.irBuiltIns.anyNType &&
        slot.direction == WinRTProjectionCallSiteSlotDirection.IN && slot.functionParameterCount == 1 &&
        slot.recipe.isStandardInspectableInput()
    ) {
        val invoke = resolveInvokeInspectable(prefix, receiver) { name, args, result ->
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, name, args, result)
        } ?: return null
        return resolver.topLevelCall(builder, invoke, parameters.map { builder.irGet(it) })
    }
    val carrier = slot.recipe.abiCarriers.singleOrNull() ?: return null
    if (directCallBackend.supportsNativeRecipeThunks && parameters.size == 2 &&
        slot.direction == WinRTProjectionCallSiteSlotDirection.RETURN &&
        slot.ownership == WinRTProjectionCallSiteOwnership.OWNED && carrier == WinRTProjectionCallSiteAbiCarrier.ADDRESS
    ) {
        val result = function.returnType.callSiteTypeName()
        val getter = resolveNativeOwnedGetter(
            slot.recipe.kind, result, slot.recipe.callables?.ownedGetterSymbol?.owner?.ownedGetterAbiType(),
        ) { name ->
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, name, listOf(receiver, "kotlin.Int"), result)
        } ?: return null
        return resolver.topLevelCall(builder, getter, parameters.map { builder.irGet(it) })
    }
    if (!isScalarValueRecipe(slot.recipe) || slot.recipe.kind == WinRTProjectionCallSiteRecipeKind.PROJECTION) return null
    if (slot.direction == WinRTProjectionCallSiteSlotDirection.IN) {
        if (carrier != WinRTProjectionCallSiteAbiCarrier.INT32 || slot.functionParameterCount != 1 ||
            function.returnType != pluginContext.irBuiltIns.unitType || slot.recipe.hasInputPostCall()
        ) return null
        val write = resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, prefix + "WriteI32", listOf(receiver, "kotlin.Int", "kotlin.Int"), "kotlin.Unit",
        ) ?: return null
        return emitScalarInputSlots(builder, function, slots, 0, parameters, pluginContext, emptyList(), emptyList()) { inputs, owners ->
            if (owners.isNotEmpty()) return@emitScalarInputSlots null
            val word = inputs.singleOrNull()?.words?.singleOrNull() ?: return@emitScalarInputSlots null
            val value = primitiveSymbols.normalizeCarrier(builder, carrier, word) ?: return@emitScalarInputSlots null
            builder.irCall(write).apply {
                arguments[0] = builder.irGet(parameters[0])
                arguments[1] = builder.irGet(parameters[1])
                arguments[2] = value
            }
        }
    }
    if (slot.direction != WinRTProjectionCallSiteSlotDirection.RETURN || parameters.size != 2 ||
        slot.ownership != WinRTProjectionCallSiteOwnership.NONE
    ) return null
    val read = resolver.topLevelFunction(
        WINRT_RUNTIME_PACKAGE_FQ_NAME, prefix + "ReadPacked32", listOf(receiver, "kotlin.Int"), "kotlin.Int",
    ) ?: return null
    val raw = builder.irCall(read).apply {
        arguments[0] = builder.irGet(parameters[0])
        arguments[1] = builder.irGet(parameters[1])
    }
    val value = when (carrier) {
        WinRTProjectionCallSiteAbiCarrier.INT8 -> builder.irCall(primitiveSymbols.intToByte).apply { arguments[0] = raw }
        WinRTProjectionCallSiteAbiCarrier.INT16 -> builder.irCall(primitiveSymbols.intToShort).apply { arguments[0] = raw }
        WinRTProjectionCallSiteAbiCarrier.INT32 -> raw
        else -> return null
    }
    val storage = OutputStorage(emptyList(), emptyList(), null, directScalarValue = { value })
    return decodeDirectResult(builder, function.returnType, slot.recipe, storage, slot, pluginContext)
}

internal fun WinRTCallSiteRecipeLowering.emitOwnedInterfaceGetter(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    descriptor: WinRTProjectionCallSiteDescriptor,
    parameters: List<IrValueParameter>,
    pluginContext: IrPluginContext,
): IrExpression? {
    val objectReceiver = parameters[0].type.classFqName == WINRT_OBJECT_BASE_RECEIVER
    val slot = descriptor.slots.singleOrNull() ?: return null
    if (slot.direction != WinRTProjectionCallSiteSlotDirection.RETURN ||
        !slot.isSingleConsumingOwnedProjection(descriptor) ||
        slot.abiCarriers.singleOrNull() != WinRTProjectionCallSiteAbiCarrier.ADDRESS
    ) return null
    val codec = slot.recipe.callables ?: return null
    if (codec.ownedGetterSymbol != null || codec.fromReferenceValueSymbol != null) return null
    if (function.returnType == pluginContext.irBuiltIns.anyNType &&
        slot.ownership == WinRTProjectionCallSiteOwnership.OWNED &&
        slot.recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.COM_REFERENCE
    ) {
        (if (objectReceiver) objectOwnedInspectable else readOwnedInspectable)?.let { read ->
            return resolver.topLevelCall(builder, read, parameters.map { builder.irGet(it) })
        }
    }
    if (!directCallBackend.supportsNativeRecipeThunks) return null
    val read = (if (objectReceiver) objectOwnedInterfaceGetter else readOwnedInterfaceGetter) ?: return null
    val owned = resolver.topLevelCall(builder, read, parameters.map { builder.irGet(it) })
    return decodeDirectResult(
        builder, function.returnType, slot.recipe,
        OutputStorage(emptyList(), emptyList(), null, directScalarValue = { owned }), slot, pluginContext,
    )
}

// The codec owns the complete ABI call and cleanup on both targets.
// The receiver remains leased by the enclosing try/finally.
internal fun WinRTCallSiteRecipeLowering.emitSingleSlotCodecIfPossible(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    descriptor: WinRTProjectionCallSiteDescriptor,
    parameters: List<IrValueParameter>,
    pluginContext: IrPluginContext,
    receiverPointer: () -> IrExpression,
): IrExpression? {
    if (descriptor.hResultPolicy != WinRTProjectionCallSiteHResultPolicy.CHECK) return null
    val slot = descriptor.slots.singleOrNull() ?: return null
    val callables = slot.recipe.callables ?: return null
    val codec = when (slot.direction) {
        WinRTProjectionCallSiteSlotDirection.RETURN -> callables.ownedGetterSymbol.takeIf {
            slot.ownership == WinRTProjectionCallSiteOwnership.OWNED && slot.abiCarriers.size == 1
        }
        WinRTProjectionCallSiteSlotDirection.IN -> callables.borrowedSetterSymbol.takeIf {
            function.returnType == pluginContext.irBuiltIns.unitType
        }
        else -> null
    } ?: return null
    val instance = receiverPointer()
    return resolver.codecCall(
        builder, callables.ownerFqName, codec.owner.name.asString(), codec,
        listOf(instance) + parameters.drop(1).map { builder.irGet(it) },
    )
}

internal fun WinRTCallSiteRecipeLowering.emitScalarResultInvocationIfPossible(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    descriptor: WinRTProjectionCallSiteDescriptor,
    foldedSlots: List<FoldedSlot>,
    parameters: List<IrValueParameter>,
    pluginContext: IrPluginContext,
    receiverPointer: () -> IrExpression,
): IrExpression? {
    val jvmGetter = if (directCallBackend.supportsNativeRecipeThunks) null else jvmPackedGetter ?: return null
    if (descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.RETURN) {
        return null
    }
    val resultSlot = descriptor.slots.singleOrNull { slot ->
        slot.direction == WinRTProjectionCallSiteSlotDirection.RETURN
    } ?: return null
    if (descriptor.slots.lastOrNull() !== resultSlot || resultSlot.abiCarriers.size != 1) {
        return null
    }
    // The wide thunk preserves the complete pointer and HRESULT in separate vector lanes.
    // A generated consuming COM codec already owns every decoding exit, just as on the
    // checked scratch path. Its output needs no pooled frame or ownership transaction.
    // Other native-owned recipes retain the transaction path below.
    val ownedHStringResult =
        resultSlot.ownership == WinRTProjectionCallSiteOwnership.OWNED &&
            resultSlot.recipe.kind == WinRTProjectionCallSiteRecipeKind.HSTRING &&
            resultSlot.recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.HSTRING &&
            resultSlot.recipe.abiCarriers == listOf(WinRTProjectionCallSiteAbiCarrier.ADDRESS)
    // A generated activation factory returns its declared default interface directly.
    // Check for the consuming helper as well so older runtime dependencies keep their recipe.
    val factoryHandle = resultSlot.recipe.projectedTypeHandleSymbol?.takeIf {
        descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK &&
            resultSlot.ownership == WinRTProjectionCallSiteOwnership.OWNED &&
            resultSlot.recipe.kind == WinRTProjectionCallSiteRecipeKind.COM_REFERENCE &&
            resultSlot.recipe.referenceAccess == WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE &&
            !resultSlot.recipe.nullable && !function.returnType.isNullable() &&
            function.returnType.classFqName == WINRT_INSPECTABLE_REFERENCE_FQ_NAME &&
            marshalingTypeGetter(it) != null && winRTAdoptInspectableFactoryResult != null
    }
    val ownedProjectionResult = resultSlot.isSingleConsumingOwnedProjection(descriptor)
    val referenceValueDecoder = if (ownedProjectionResult) resultSlot.recipe.callables?.fromReferenceValueSymbol else null
    val unownedScalarResult =
        resultSlot.ownership == WinRTProjectionCallSiteOwnership.NONE &&
            isScalarValueRecipe(resultSlot.recipe)
    if (!ownedHStringResult && factoryHandle == null && !ownedProjectionResult && !unownedScalarResult) return null
    val inputSlots = foldedSlots.dropLast(1)
    if (jvmGetter != null && ownedHStringResult && inputSlots.isEmpty() &&
        descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK &&
        function.returnType == pluginContext.irBuiltIns.stringType
    ) {
        val getter = resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTJvmGetString",
            listOf(WINRT_RAW_COM_PTR_FQ_NAME.asString(), "kotlin.Int"), "kotlin.String",
        ) ?: return null
        return builder.irCall(getter).apply {
            arguments[0] = receiverPointer()
            arguments[1] = builder.irGet(parameters[1])
        }
    }
    if (jvmGetter != null && (!unownedScalarResult || inputSlots.isNotEmpty())) return null
    if (inputSlots.any { folded ->
            val slot = folded.slot
            slot.direction != WinRTProjectionCallSiteSlotDirection.IN ||
                slot.functionParameterCount != 1 ||
                slot.abiCarriers.size != 1 ||
                slot.recipe.hasInputPostCall() ||
                folded.functionParameterIndex == null
        }) {
        return null
    }
    if (inputSlots.size > MAX_SCALAR_RESULT_ARGUMENT_WORD_COUNT) return null
    val resultCarrier = resultSlot.recipe.abiCarriers.single()
    val recordHResultReader = winRTScalarResultHResult
    val wideFloat64Reader = winRTWideScalarResultFloat64
    val wideScalarResult = ownedHStringResult || factoryHandle != null || ownedProjectionResult ||
        (unownedScalarResult && when (resultCarrier) {
            WinRTProjectionCallSiteAbiCarrier.INT64 -> true
            WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> wideFloat64Reader != null
            else -> false
        })
    val useWideScalarResult =
        wideScalarResult &&
            directCallBackend.supportsNativeRecipeThunks
    val packedHResultReader = winRTPackedScalarResultHResult
    val packedValueReader = if (ownedHStringResult) {
        null
    } else {
        packedScalarResultValueReader(resultCarrier)
    }

    if (jvmGetter != null && packedValueReader == null) return null
    return emitScalarInputSlots(
        builder = builder,
        function = function,
        slots = inputSlots,
        index = 0,
        parameters = parameters,
        pluginContext = pluginContext,
        directInputs = emptyList(),
        keepAliveOwners = emptyList(),
    ) { inputDirectInputs, inputKeepAliveOwners ->
        val instance = receiverPointer()
        val packedCall = if (jvmGetter != null) {
            builder.irCall(jvmGetter).apply {
                arguments[0] = instance
                arguments[1] = builder.irGet(parameters[1])
            }
        } else if (packedValueReader != null) {
            directCallBackend.emitPackedScalarResultDirect(
                builder = builder,
                pluginContext = pluginContext,
                ownerFunction = function,
                instance = instance,
                slot = builder.irGet(parameters[1]),
                inputs = inputDirectInputs,
            )
        } else {
            null
        }
        val recordValueReader = winRTScalarResultValue
        val recordCall = if (
            packedCall == null &&
            !useWideScalarResult &&
            recordHResultReader != null &&
            recordValueReader != null
        ) {
            directCallBackend.emitScalarResultDirect(
                builder = builder,
                pluginContext = pluginContext,
                ownerFunction = function,
                instance = instance,
                slot = builder.irGet(parameters[1]),
                inputs = inputDirectInputs,
            )
        } else {
            null
        }
        if (packedCall == null && recordCall == null && !useWideScalarResult) return@emitScalarInputSlots null
        builder.irBlock(resultType = function.returnType) {
            val owners = listOf(builder.irGet(parameters[0])) + inputKeepAliveOwners
            if (referenceValueDecoder != null) {
                val checked = if (inputDirectInputs.isEmpty()) nativeInputHelpers?.checkedReference else null
                val wideResult = irTemporary(
                    if (checked != null) resolver.topLevelCall(builder, checked, listOf(instance, builder.irGet(parameters[1])))
                    else directCallBackend.emitWideScalarResultDirect(
                        builder, pluginContext, function, instance, builder.irGet(parameters[1]),
                        inputDirectInputs, consumeReference = true,
                    ) ?: abortCallSiteLowering("scalar reference result cannot use the Native direct backend"),
                    nameHint = "referenceScalarResult",
                )
                owners.forEach { owner ->
                    +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
                }
                val bits = irTemporary(
                    directCallBackend.emitWideScalarResultValueBits(builder, builder.irGet(wideResult))
                        ?: abortCallSiteLowering("scalar reference bits are unavailable"),
                    nameHint = "referenceScalarBits",
                )
                if (checked == null) {
                    val hr = irTemporary(
                        directCallBackend.emitWideScalarResultHResult(builder, builder.irGet(wideResult))
                            ?: abortCallSiteLowering("scalar reference HRESULT is unavailable"),
                        nameHint = "referenceScalarHResult",
                    )
                    +builder.irIfThen(
                        pluginContext.irBuiltIns.unitType,
                        resolver.memberCall(builder, hResultIsFailureGetter,
                            builder.irCall(hResultConstructor).apply { arguments[0] = builder.irGet(hr) }, emptyList()),
                        builder.irCall(winRTCheckReferenceScalarResultFailure).apply {
                            arguments[0] = builder.irGet(bits)
                            arguments[1] = builder.irGet(hr)
                        },
                    )
                }
                val present = directCallBackend.emitReferenceScalarResultPresence(builder, builder.irGet(wideResult))
                    ?: abortCallSiteLowering("scalar reference presence is unavailable")
                val decoded = resolver.call(builder, referenceValueDecoder, listOf(builder.irGet(bits)))
                +builder.irIfThenElse(
                    function.returnType, builder.irNotEquals(present, builder.irInt(0)),
                    if (decoded.type == function.returnType) decoded else builder.irImplicitCast(decoded, function.returnType),
                    builder.irNull(function.returnType),
                )
            } else if (ownedHStringResult || factoryHandle != null) {
                // Resolve metadata before the ABI transfers its owned result.
                val iid = factoryHandle?.let {
                    irTemporary(knownComReferenceInterfaceId(builder, it) ?: abortCallSiteLowering(), "factoryResultIid")
                }
                val threading = factoryHandle?.let {
                    irTemporary(knownComReferenceMarshalingType(builder, it) ?: abortCallSiteLowering(), "factoryResultMarshaling")
                }
                val wideResult = irTemporary(
                    directCallBackend.emitWideScalarResultDirect(
                        builder = builder,
                        pluginContext = pluginContext,
                        ownerFunction = function,
                        instance = instance,
                        slot = builder.irGet(parameters[1]),
                        inputs = inputDirectInputs,
                    ) ?: abortCallSiteLowering("owned pointer result cannot use the Native wide backend"),
                    nameHint = "ownedPointerWideResult",
                    isMutable = false,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                )
                owners.forEach { owner ->
                    +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
                }
                val handleBits = directCallBackend.emitWideScalarResultValueBits(
                    builder,
                    builder.irGet(wideResult),
                ) ?: abortCallSiteLowering("owned pointer cannot be read from the Native vector")
                val hResult = directCallBackend.emitWideScalarResultHResult(
                    builder,
                    builder.irGet(wideResult),
                ) ?: abortCallSiteLowering("owned pointer HRESULT cannot be read from the Native vector")
                +if (iid != null && threading != null) builder.irCall(requireNotNull(winRTAdoptInspectableFactoryResult)).apply {
                    arguments[0] = handleBits
                    arguments[1] = hResult
                    arguments[2] = builder.irGet(iid)
                    arguments[3] = builder.irGet(threading)
                } else builder.irCall(winRTConsumeOwnedHStringScalarResult).apply {
                    arguments[0] = handleBits
                    arguments[1] = hResult
                    arguments[2] = builder.irBoolean(
                        descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK,
                    )
                }
            } else {
                val result = if (useWideScalarResult) {
                    val wideResult = irTemporary(
                        directCallBackend.emitWideScalarResultDirect(
                            builder = builder,
                            pluginContext = pluginContext,
                            ownerFunction = function,
                            instance = instance,
                            slot = builder.irGet(parameters[1]),
                            inputs = inputDirectInputs,
                        ) ?: abortCallSiteLowering("wide scalar result cannot use the Native direct backend"),
                        nameHint = "wideScalarResult",
                        isMutable = false,
                        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                    )
                    owners.forEach { owner ->
                        +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
                    }
                    val wideValueBits = directCallBackend.emitWideScalarResultValueBits(
                        builder,
                        builder.irGet(wideResult),
                    ) ?: abortCallSiteLowering("wide scalar result value cannot be read from the Native vector")
                    val directValue = irTemporary(
                        when (resultCarrier) {
                            WinRTProjectionCallSiteAbiCarrier.ADDRESS ->
                                normalizeInboundCarrier(builder, resultCarrier, wideValueBits)
                                    ?: abortCallSiteLowering("owned COM result pointer cannot be decoded")
                            WinRTProjectionCallSiteAbiCarrier.INT64 -> wideValueBits
                            WinRTProjectionCallSiteAbiCarrier.FLOAT64 ->
                                builder.irCall(requireNotNull(wideFloat64Reader)).apply {
                                    arguments[0] = wideValueBits
                                }
                            else -> abortCallSiteLowering("unsupported wide scalar carrier $resultCarrier")
                        },
                        nameHint = "scalarResultValue",
                        isMutable = false,
                        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                    )
                    val preparedResult = PreparedStorage(
                        slot = resultSlot,
                        storage = OutputStorage(
                            addresses = emptyList(),
                            scalarFrames = emptyList(),
                            structFrame = null,
                            directScalarValue = { builder.irGet(directValue) },
                        ),
                    )
                    if (descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK) {
                        val hResult = irTemporary(
                            directCallBackend.emitWideScalarResultHResult(
                                builder,
                                builder.irGet(wideResult),
                            ) ?: abortCallSiteLowering(
                                "wide scalar HRESULT cannot be read from the Native vector",
                            ),
                            nameHint = "hr",
                            isMutable = false,
                            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                        )
                        +(emitResultHResultCheck(
                            builder, function, preparedResult, hResult,
                            ownedProjectionResult, pluginContext,
                        ) ?: abortCallSiteLowering("owned scalar result cannot be cleaned up"))
                    }
                    preparedResult
                } else if (packedCall != null) {
                    val packed = irTemporary(
                        packedCall,
                        nameHint = "packedScalarResult",
                        isMutable = false,
                        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                    )
                    owners.forEach { owner ->
                        +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
                    }
                    val directValue = irTemporary(
                        builder.irCall(requireNotNull(packedValueReader)).apply {
                            arguments[0] = builder.irGet(packed)
                        },
                        nameHint = "scalarResultValue",
                        isMutable = false,
                        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                    )
                    if (descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK) {
                        val hResult = irTemporary(
                            builder.irCall(packedHResultReader).apply {
                                arguments[0] = builder.irGet(packed)
                            },
                            nameHint = "hr",
                            isMutable = false,
                            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                        )
                        +checkCallResult(builder, hResult)
                    }
                    PreparedStorage(
                        slot = resultSlot,
                        storage = OutputStorage(
                            addresses = emptyList(),
                            scalarFrames = emptyList(),
                            structFrame = null,
                            directScalarValue = { builder.irGet(directValue) },
                        ),
                    )
                } else {
                    val record = irTemporary(
                        requireNotNull(recordCall),
                        nameHint = "scalarResultRecord",
                        isMutable = false,
                        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                    )
                    owners.forEach { owner ->
                        +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
                    }
                    val valueAddress = irTemporary(
                        builder.irCall(requireNotNull(recordValueReader)).apply {
                            arguments[0] = builder.irGet(record)
                        },
                        nameHint = "scalarResultValue",
                        isMutable = false,
                        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                    )
                    if (descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK) {
                        val hResult = irTemporary(
                            builder.irCall(requireNotNull(recordHResultReader)).apply {
                                arguments[0] = builder.irGet(record)
                            },
                            nameHint = "hr",
                            isMutable = false,
                            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                        )
                        +checkCallResult(builder, hResult)
                    }
                    PreparedStorage(
                        slot = resultSlot,
                        storage = OutputStorage(
                            addresses = listOf(builder.irGet(valueAddress)),
                            scalarFrames = emptyList(),
                            structFrame = null,
                        ),
                    )
                }
                +(decodeResult(
                    builder = builder,
                    function = function,
                    returnType = function.returnType,
                    result = result,
                    ownedOutputs = emptyList(),
                    pluginContext = pluginContext,
                ) ?: abortCallSiteLowering())
            }
        }
    }
}

private fun WinRTCallSiteRecipeLowering.packedScalarResultValueReader(
    carrier: WinRTProjectionCallSiteAbiCarrier,
): IrSimpleFunctionSymbol? = when (carrier) {
    WinRTProjectionCallSiteAbiCarrier.INT8 -> winRTPackedScalarResultInt8
    WinRTProjectionCallSiteAbiCarrier.INT16 -> winRTPackedScalarResultInt16
    WinRTProjectionCallSiteAbiCarrier.INT32 -> winRTPackedScalarResultInt32
    WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> winRTPackedScalarResultFloat32
    WinRTProjectionCallSiteAbiCarrier.ADDRESS,
    WinRTProjectionCallSiteAbiCarrier.INT64,
    WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> null
}

private fun WinRTCallSiteRecipeLowering.emitScalarInputSlots(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    slots: List<FoldedSlot>,
    index: Int,
    parameters: List<IrValueParameter>,
    pluginContext: IrPluginContext,
    directInputs: List<WinRTDirectCallInput>,
    keepAliveOwners: List<IrExpression>,
    continuation: (List<WinRTDirectCallInput>, List<IrExpression>) -> IrExpression?,
): IrExpression? {
    if (index == slots.size) return continuation(directInputs, keepAliveOwners)
    val folded = slots[index]
    val parameterIndex = folded.functionParameterIndex ?: return null
    val slot = folded.slot
    val value = builder.irGet(parameters[parameterIndex])
    return emitInputRecipe(
        builder = builder,
        function = function,
        recipe = slot.recipe,
        value = value,
        pluginContext = pluginContext,
        nativeHStringInput = if (directCallBackend.supportsNativeRecipeThunks) NativeHStringInput.Recipe else NativeHStringInput.ReferenceFrame,
    ) { prepared ->
        if (prepared.postCall != null) return@emitInputRecipe null
        val inputs = prepared.directInputsFor(slot) ?: return@emitInputRecipe null
        emitScalarInputSlots(
            builder = builder,
            function = function,
            slots = slots,
            index = index + 1,
            parameters = parameters,
            pluginContext = pluginContext,
            directInputs = directInputs + inputs,
            keepAliveOwners = keepAliveOwners + prepared.keepAliveOwners,
            continuation = continuation,
        )
    }
}

private fun WinRTProjectionCallSiteRecipe.hasInputPostCall(): Boolean =
    if (kind != WinRTProjectionCallSiteRecipeKind.PROJECTION) {
        false
    } else {
        val projectionCallables = requireNotNull(callables)
        when {
            projectionCallables.createMarshaler.isNotBlank() ->
                projectionCallables.copyFromAbi.isNotBlank()
            projectionCallables.toAbi.isNotBlank() -> false
            else -> children.single().hasInputPostCall()
        }
    }

private fun WinRTCallSiteRecipeLowering.isScalarValueRecipe(recipe: WinRTProjectionCallSiteRecipe): Boolean = when (recipe.kind) {
    WinRTProjectionCallSiteRecipeKind.VALUE ->
        recipe.abiCarriers.size == 1 && recipe.valueCarrier != null
    WinRTProjectionCallSiteRecipeKind.ENUM,
    WinRTProjectionCallSiteRecipeKind.PROJECTION ->
        recipe.abiCarriers.size == 1 && recipe.children.singleOrNull()?.let(::isScalarValueRecipe) == true
    WinRTProjectionCallSiteRecipeKind.HSTRING,
    WinRTProjectionCallSiteRecipeKind.GUID,
    WinRTProjectionCallSiteRecipeKind.STRUCT,
    WinRTProjectionCallSiteRecipeKind.COM_REFERENCE,
    WinRTProjectionCallSiteRecipeKind.ARRAY -> false
}

internal fun WinRTCallSiteRecipeLowering.emitEnumToAbi(
    builder: DeclarationIrBuilder,
    value: IrExpression,
    callables: WinRTProjectionCallSiteCallables,
): IrExpression? {
    val converter = (callables.toAbiSymbol ?: resolver.codecFunction(callables.ownerFqName, callables.toAbi, argumentType = value.type)) ?: return null
    val enumClass = value.type.classOrNull?.owner ?: return null
    if (!enumClass.isValue) return null
    val constructorParameter = enumClass.declarations
        .filterIsInstance<IrConstructor>()
        .mapNotNull { constructor -> constructor.recipeValueParameters().singleOrNull() }
        .singleOrNull { parameter -> parameter.type == converter.owner.returnType }
        ?: return null
    val getter = enumClass.declarations
        .filterIsInstance<IrProperty>()
        .singleOrNull { property ->
            property.name == constructorParameter.name &&
                property.getter?.returnType == converter.owner.returnType
        }
        ?.getter
        ?.symbol
        ?: return null
    return resolver.memberCall(builder, getter, value, emptyList())
}

internal fun WinRTCallSiteRecipeLowering.emitEnumFromAbi(
    builder: DeclarationIrBuilder,
    enumType: IrType,
    abi: IrExpression,
): IrExpression? {
    val enumClass = enumType.classOrNull?.owner ?: return null
    if (!enumClass.isValue) return null
    val constructor = enumClass.declarations
        .filterIsInstance<IrConstructor>()
        .singleOrNull { candidate ->
            candidate.recipeValueParameters().singleOrNull()?.type == abi.type
        }
        ?: return null
    return builder.irCall(constructor.symbol).apply {
        constructor.parameters.forEachIndexed { index, parameter ->
            if (parameter.kind == IrParameterKind.Regular) {
                arguments[index] = abi
            }
        }
    }
}
