@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.compiler.callsites.lowering

import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteHResultPolicy
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.irAs
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irBoolean
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irIfThen
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irLong
import org.jetbrains.kotlin.ir.builders.irNotEquals
import org.jetbrains.kotlin.ir.builders.irNull
import org.jetbrains.kotlin.ir.builders.irSet
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.builders.irTry
import org.jetbrains.kotlin.ir.builders.irUnit
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.declarations.impl.IrVariableImpl
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrCatch
import org.jetbrains.kotlin.ir.expressions.impl.IrCatchImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrThrowImpl
import org.jetbrains.kotlin.ir.symbols.IrConstructorSymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.impl.IrVariableSymbolImpl
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.makeNullable
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

internal fun WinRTCallSiteRecipeLowering.emitOutputStorage(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    clear: Boolean,
    pluginContext: IrPluginContext,
    continuation: (OutputStorage) -> IrExpression?,
): IrExpression? {
    val storageRecipe = recipe.storageRecipe
    return if (storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.STRUCT ||
        storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.GUID
    ) {
        // Preserve value-initialized GUID out storage when a pooled frame is reused.
        emitStructFrame(builder, function, storageRecipe,
            clear || storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.GUID, pluginContext) { frame, pointer ->
            continuation(OutputStorage(listOf(pointer()), emptyList(), frame))
        }
    } else {
        emitScalarOutputFrames(
            builder,
            function,
            count = recipe.abiCarriers.size,
            clear = clear,
            pluginContext = pluginContext,
            frames = emptyList(),
            continuation = continuation,
        )
    }
}

internal fun WinRTCallSiteRecipeLowering.emitScalarOutputFrames(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    count: Int,
    clear: Boolean,
    pluginContext: IrPluginContext,
    frames: List<IrVariable>,
    continuation: (OutputStorage) -> IrExpression?,
): IrExpression? {
    if (frames.size == count) {
        val addresses = frames.map { frame ->
            builder.irCall(scalarScratchFramePointerGetter).apply { arguments[0] = builder.irGet(frame) }
        }
        return continuation(OutputStorage(addresses, frames, null))
    }
    return builder.irBlock(resultType = function.returnType) {
        val frame = irTemporary(
            builder.irCall(acquireScalarScratchFrame).apply { arguments[0] = builder.irBoolean(clear) },
            nameHint = "resultFrame${frames.size}",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        +builder.irTry(
            type = function.returnType,
            tryResult = emitScalarOutputFrames(
                builder,
                function,
                count,
                clear,
                pluginContext,
                frames + frame,
                continuation,
            ) ?: abortCallSiteLowering(),
            catches = emptyList(),
            finallyExpression = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                +builder.irCall(scalarScratchFrameClose).apply { arguments[0] = builder.irGet(frame) }
            },
        )
    }
}

internal fun WinRTCallSiteRecipeLowering.emitStructFrame(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    clear: Boolean,
    pluginContext: IrPluginContext,
    continuation: (IrVariable, () -> IrExpression) -> IrExpression?,
): IrExpression? {
    val acquire = acquireStructScratchFrame ?: return null
    val pointerGetter = structScratchFramePointerGetter ?: return null
    val close = structScratchFrameClose ?: return null
    return builder.irBlock(resultType = function.returnType) {
        val frame = irTemporary(
            builder.irCall(acquire).apply {
                arguments[0] = builder.irLong(recipe.sizeBytes.toLong())
                arguments[1] = builder.irLong(recipe.alignmentBytes.toLong())
                arguments[2] = builder.irBoolean(clear)
            },
            nameHint = "structFrame",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        fun pointer() = builder.irCall(pointerGetter).apply { arguments[0] = builder.irGet(frame) }
        +builder.irTry(
            type = function.returnType,
            tryResult = continuation(frame, ::pointer) ?: abortCallSiteLowering(),
            catches = emptyList(),
            finallyExpression = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                +builder.irCall(close).apply { arguments[0] = builder.irGet(frame) }
            },
        )
    }
}

internal fun WinRTCallSiteRecipeLowering.emitInvocation(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    descriptor: WinRTProjectionCallSiteDescriptor,
    callerOwnedConstructor: IrConstructorSymbol?,
    parameters: List<IrValueParameter>,
    pluginContext: IrPluginContext,
    state: LoweringState,
): IrExpression? {
    if (canUseSimpleResultInvocation(descriptor, state)) {
        return emitSimpleResultInvocation(
            builder = builder,
            function = function,
            descriptor = descriptor,
            parameters = parameters,
            pluginContext = pluginContext,
            state = state,
        )
    }
    val allocatedOwnedOutputs = state.allocatedOutputs.filter { output ->
        output.slot.ownership == WinRTProjectionCallSiteOwnership.OWNED
    }
    val owners = listOf(builder.irGet(parameters[0])) + state.keepAliveOwners
    if (allocatedOwnedOutputs.isEmpty()) {
        return emitInvocationBody(
            builder = builder,
            function = function,
            descriptor = descriptor,
            callerOwnedConstructor = callerOwnedConstructor,
            parameters = parameters,
            pluginContext = pluginContext,
            state = state,
            owners = owners,
            ownedOutputs = emptyList(),
        )
    }
    return builder.irBlock(resultType = function.returnType) {
        val ownedOutputs = allocatedOwnedOutputs.mapIndexed { index, output ->
            OwnedOutputState(
                output = output,
                claimed = irTemporary(
                    builder.irBoolean(false),
                    nameHint = "outputClaimed$index",
                    isMutable = true,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                ),
            )
        }
        // Every normal exit commits its outputs in assignOutput, decodeResult or
        // assembleCallerOutputs. Only a failure can leave an unclaimed ABI slot.
        +builder.irTry(
            type = function.returnType,
            tryResult = emitInvocationBody(
                builder = builder,
                function = function,
                descriptor = descriptor,
                callerOwnedConstructor = callerOwnedConstructor,
                parameters = parameters,
                pluginContext = pluginContext,
                state = state,
                owners = owners,
                ownedOutputs = ownedOutputs,
            ) ?: return null,
            catches = listOf(
                catchThrowable(builder, function, pluginContext, "callFailure") { error ->
                    builder.irBlock(resultType = function.returnType) {
                        +(emitOwnedOutputCleanup(builder, function, ownedOutputs, error, pluginContext) ?: return null)
                        +IrThrowImpl(
                            builder.startOffset,
                            builder.endOffset,
                            pluginContext.irBuiltIns.nothingType,
                            builder.irGet(error),
                        )
                    }
                }
            ),
            finallyExpression = null,
        )
    }
}

private fun WinRTCallSiteRecipeLowering.emitInvocationBody(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    descriptor: WinRTProjectionCallSiteDescriptor,
    callerOwnedConstructor: IrConstructorSymbol?,
    parameters: List<IrValueParameter>,
    pluginContext: IrPluginContext,
    state: LoweringState,
    owners: List<IrExpression>,
    ownedOutputs: List<OwnedOutputState>,
): IrExpression? = builder.irBlock(resultType = function.returnType) {
    val hResult = irTemporary(
        directCallBackend.emitDirect(
            builder = builder,
            pluginContext = pluginContext,
            ownerFunction = function,
            instance = state.receiverPointer(),
            slot = builder.irGet(parameters[1]),
            inputs = state.directInputs,
        ) ?: return null,
        nameHint = "hr",
        isMutable = false,
        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
    )
    owners.forEach { owner ->
        +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
    }
    if (descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK) {
        +checkCallResult(builder, hResult)
    }
    state.postCalls.forEach { postCall -> +(postCall() ?: return null) }
    state.allocatedOutputs.forEach { output ->
        if (output is PreparedOutput) {
            +(assignOutput(builder, function, output, ownedOutputs, pluginContext) ?: return null)
        }
    }
    val result = state.result
    when {
        descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.RETURN -> +builder.irGet(hResult)
        callerOwnedConstructor != null -> +(
            assembleCallerOutputs(
                builder,
                function,
                callerOwnedConstructor,
                state,
                ownedOutputs,
                pluginContext,
            ) ?: return null
        )
        result != null -> +(
            decodeResult(
                builder,
                function,
                function.returnType,
                result,
                ownedOutputs,
                pluginContext,
            ) ?: return null
        )
        else -> +builder.irUnit()
    }
}

/**
 * Keeps single-scalar results on the small typed-getter route. An owned projection may join
 * only when its exact codec consumes ownership on every exit; all other owned outputs retain
 * the full transaction below.
 */
private fun WinRTCallSiteRecipeLowering.canUseSimpleResultInvocation(
    descriptor: WinRTProjectionCallSiteDescriptor,
    state: LoweringState,
): Boolean {
    val result = state.result ?: return false
    if (state.allocatedOutputs.size != 1 || state.postCalls.isNotEmpty()) return false
    if (result.slot.ownership != WinRTProjectionCallSiteOwnership.NONE &&
        !result.slot.isSingleConsumingOwnedProjection(descriptor)
    ) {
        return false
    }
    val storage = result.storage
    return storage.scalarFrames.size == 1 && storage.structFrame == null && storage.addresses.size == 1
}

private fun WinRTCallSiteRecipeLowering.emitSimpleResultInvocation(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    descriptor: WinRTProjectionCallSiteDescriptor,
    parameters: List<IrValueParameter>,
    pluginContext: IrPluginContext,
    state: LoweringState,
): IrExpression? {
    val result = state.result ?: return null
    val consumingOwnedProjection = result.slot.isSingleConsumingOwnedProjection(descriptor)
    val instance = state.receiverPointer()
    val call = directCallBackend.emitDirect(
        builder = builder,
        pluginContext = pluginContext,
        ownerFunction = function,
        instance = instance,
        slot = builder.irGet(parameters[1]),
        inputs = state.directInputs,
    ) ?: return null
    return builder.irBlock(resultType = function.returnType) {
        val hResult = irTemporary(
            call,
            nameHint = "hr",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        +builder.irCall(winRTKeepAlive).apply {
            arguments[0] = builder.irGet(parameters[0])
        }
        state.keepAliveOwners.forEach { owner ->
            +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
        }
        if (descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK) {
            +(emitResultHResultCheck(
                builder, function, result, hResult, consumingOwnedProjection, pluginContext,
            ) ?: return null)
        }
        +(if (consumingOwnedProjection) {
            decodeDirectResult(
                builder = builder,
                returnType = function.returnType,
                recipe = result.slot.recipe,
                storage = result.storage,
                slot = result.slot,
                pluginContext = pluginContext,
            ) ?: return null
        } else {
            decodeResult(
                builder = builder,
                function = function,
                returnType = function.returnType,
                result = result,
                ownedOutputs = emptyList(),
                pluginContext = pluginContext,
            ) ?: return null
        })
    }
}

internal fun WinRTCallSiteRecipeLowering.emitResultHResultCheck(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    result: PreparedStorage,
    hResult: IrVariable,
    consumingOwnedProjection: Boolean,
    pluginContext: IrPluginContext,
): IrExpression? {
    fun checkedHResult() = builder.irCall(hResultConstructor).apply {
        arguments[0] = builder.irGet(hResult)
    }
    fun requireSuccess() = checkCallResult(builder, hResult)
    if (!consumingOwnedProjection) return requireSuccess()
    return builder.irIfThen(
        type = pluginContext.irBuiltIns.unitType,
        condition = resolver.memberCall(builder, hResultIsFailureGetter, checkedHResult(), emptyList()),
        thenPart = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
            +(cleanupOwnedRecipe(builder, function, result.slot.recipe, result.storage, pluginContext)
                ?: return null)
            +requireSuccess()
            +builder.irUnit()
        },
    )
}

internal fun WinRTProjectionCallSiteSlot.isSingleConsumingOwnedProjection(
    descriptor: WinRTProjectionCallSiteDescriptor,
): Boolean =
    descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK &&
        recipe.kind == WinRTProjectionCallSiteRecipeKind.PROJECTION && decoderConsumesOwnedOutput

private fun WinRTCallSiteRecipeLowering.assembleCallerOutputs(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    constructor: IrConstructorSymbol,
    state: LoweringState,
    ownedOutputs: List<OwnedOutputState>,
    pluginContext: IrPluginContext,
): IrExpression? {
    return builder.irBlock(resultType = function.returnType) {
        val constructorParameters = constructor.owner.recipeValueParameters()
        val callerOutputs = state.allocatedOutputs.filter { it.slot.direction == WinRTProjectionCallSiteSlotDirection.CALLER_OUT }
        if (callerOutputs.size != constructorParameters.size) return null
        val values = callerOutputs.mapIndexed { index, output ->
            val parameter = constructorParameters[index]
            +claimConsumingOutput(builder, output.slot, output.storage, ownedOutputs)
            irTemporary(
                decodeDirectResult(
                    builder = builder,
                    returnType = parameter.type,
                    recipe = output.slot.recipe,
                    storage = output.storage,
                    slot = output.slot,
                    pluginContext = pluginContext,
                ) ?: return null,
                nameHint = "callerOutput$index",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
        }
        val result = irTemporary(
            builder.irCall(constructor).apply {
                constructor.owner.parameters.forEachIndexed { parameterIndex, parameter ->
                    if (parameter.kind == IrParameterKind.Regular) {
                        val regularIndex = constructor.owner.parameters.take(parameterIndex)
                            .count { candidate -> candidate.kind == IrParameterKind.Regular }
                        arguments[parameterIndex] = builder.irGet(values[regularIndex])
                    }
                }
            },
            nameHint = "callerOutputResult",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        callerOutputs.forEach { output ->
            +(completeOwnedOutput(builder, function, output.slot, output.storage, ownedOutputs, pluginContext) ?: return null)
        }
        +builder.irGet(result)
    }
}

private fun WinRTCallSiteRecipeLowering.emitOwnedOutputCleanup(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    ownedOutputs: List<OwnedOutputState>,
    primaryFailure: IrVariable,
    pluginContext: IrPluginContext,
): IrExpression? {
    val actions = ownedOutputs.asReversed().map { state ->
        val output = state.output
        val cleanup = cleanupOwnedRecipe(builder, function, output.slot.recipe, output.storage, pluginContext)
            ?: return null
        builder.irIfThen(
            pluginContext.irBuiltIns.unitType,
            builder.irNotEquals(builder.irGet(state.claimed), builder.irBoolean(true)),
            cleanup,
        )
    }
    return emitCleanupSequence(builder, function, actions, pluginContext, "ownedOutput", primaryFailure)
}

internal fun WinRTCallSiteRecipeLowering.emitCleanupSequence(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    actions: List<IrExpression>,
    pluginContext: IrPluginContext,
    namePrefix: String,
    primaryFailure: IrVariable? = null,
): IrExpression? = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
    val throwableType = pluginContext.irBuiltIns.throwableType
    val nullableThrowableType = throwableType.makeNullable()
    val addSuppressed = resolver.topLevelFunction(FqName("kotlin"), "addSuppressed", listOf("kotlin.Throwable"), "kotlin.Unit", "kotlin.Throwable")
        ?: resolver.function(FqName("kotlin.Throwable"), "addSuppressed", listOf("kotlin.Throwable"), "kotlin.Unit")
        ?: return null
    fun suppress(primary: IrExpression, secondary: IrExpression) =
        resolver.memberCall(builder, addSuppressed, primary, listOf(secondary))

    // Multiple cleanup failures remain grouped under the first one, even if the call failed.
    val cleanupFailure = if (actions.size == 1 && primaryFailure != null) null else irTemporary(
        builder.irNull(nullableThrowableType),
        nameHint = "${namePrefix}Failure",
        isMutable = true,
        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
    )
    actions.forEachIndexed { index, action ->
        +builder.irTry(
            type = pluginContext.irBuiltIns.unitType,
            tryResult = action,
            catches = listOf(
                catchThrowable(builder, function, pluginContext, "${namePrefix}Error$index") { error ->
                    when {
                        cleanupFailure == null -> suppress(builder.irGet(requireNotNull(primaryFailure)), builder.irGet(error))
                        index == 0 -> builder.irSet(cleanupFailure.symbol, builder.irGet(error))
                        else -> builder.irIfThenElse(
                            type = pluginContext.irBuiltIns.unitType,
                            condition = builder.irNotEquals(builder.irGet(cleanupFailure), builder.irNull(nullableThrowableType)),
                            thenPart = suppress(builder.irAs(builder.irGet(cleanupFailure), throwableType), builder.irGet(error)),
                            elsePart = builder.irSet(cleanupFailure.symbol, builder.irGet(error)),
                        )
                    }
                },
            ),
            finallyExpression = null,
        )
    }
    if (cleanupFailure != null) {
        val failure = builder.irAs(builder.irGet(cleanupFailure), throwableType)
        +builder.irIfThen(
            type = pluginContext.irBuiltIns.unitType,
            condition = builder.irNotEquals(builder.irGet(cleanupFailure), builder.irNull(nullableThrowableType)),
            thenPart = if (primaryFailure != null) {
                suppress(builder.irGet(primaryFailure), failure)
            } else {
                IrThrowImpl(builder.startOffset, builder.endOffset, pluginContext.irBuiltIns.nothingType, failure)
            },
        )
    }
    +builder.irUnit()
}

private inline fun WinRTCallSiteRecipeLowering.catchThrowable(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    pluginContext: IrPluginContext,
    name: String,
    result: (IrVariable) -> IrExpression,
): IrCatch {
    val parameter = IrVariableImpl(
        null,
        builder.startOffset,
        builder.endOffset,
        IrDeclarationOrigin.CATCH_PARAMETER,
        Name.identifier(name),
        pluginContext.irBuiltIns.throwableType,
        IrVariableSymbolImpl(),
        isVar = false,
        isConst = false,
        isLateinit = false,
    ).apply { parent = function }
    return IrCatchImpl(builder.startOffset, builder.endOffset, parameter).apply {
        this.result = result(parameter)
    }
}

private fun WinRTCallSiteRecipeLowering.assignOutput(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    output: PreparedOutput,
    ownedOutputs: List<OwnedOutputState>,
    pluginContext: IrPluginContext,
): IrExpression? {
    val decoded = decodeDirectResult(
        builder = builder,
        returnType = output.projectedType,
        recipe = output.slot.recipe,
        storage = output.storage,
        slot = output.slot,
        pluginContext = pluginContext,
    ) ?: return null
    return builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
        +claimConsumingOutput(builder, output.slot, output.storage, ownedOutputs)
        val value = irTemporary(
            decoded,
            nameHint = "outputValue",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        val valueSetter = output.holder.type.classOrNull?.propertySetter("value")
            ?: return null
        +resolver.memberCall(
            builder = builder,
            function = valueSetter,
            receiver = output.holder,
            arguments = listOf(builder.irGet(value)),
        )
        +(completeOwnedOutput(builder, function, output.slot, output.storage, ownedOutputs, pluginContext) ?: return null)
        +builder.irUnit()
    }
}

internal fun WinRTCallSiteRecipeLowering.cleanupOwnedRecipe(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    storage: OutputStorage,
    pluginContext: IrPluginContext,
): IrExpression? =
    when (recipe.kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE,
        WinRTProjectionCallSiteRecipeKind.GUID,
        WinRTProjectionCallSiteRecipeKind.ENUM -> builder.irUnit()
        WinRTProjectionCallSiteRecipeKind.HSTRING -> {
            val handle = scalarRead(builder, recipe, storage) ?: return null
            objectCall(builder, nativeStringMarshallerDisposeAbi, listOf(handle))
        }
        WinRTProjectionCallSiteRecipeKind.STRUCT -> {
            val callables = recipe.callables ?: return null
            if (callables.disposeAbi.isBlank()) {
                builder.irUnit()
            } else {
                resolver.codecCall(
                    builder,
                    callables.ownerFqName,
                    callables.disposeAbi, callables.disposeAbiSymbol,
                    listOf(storage.addresses.singleOrNull() ?: return null),
                )
            }
        }
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> {
            val read = scalarRead(builder, recipe, storage) ?: return null
            val isNull = platformAbiIsNullPointer ?: return null
            // The null check and Release must observe the same ABI result. Each
            // use gets a distinct IR node, including on the failure cleanup path.
            builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                val pointer = irTemporary(read, nameHint = "ownedResult")
                +builder.irIfThenElse(
                    type = pluginContext.irBuiltIns.unitType,
                    condition = builder.irCall(isNull).apply {
                        arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
                        arguments[1] = builder.irGet(pointer)
                    },
                    thenPart = builder.irUnit(),
                    elsePart = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                        +objectCall(builder, winRTPlatformApiReleaseRaw, listOf(builder.irGet(pointer)))
                        +builder.irUnit()
                    },
                )
            }
        }
        WinRTProjectionCallSiteRecipeKind.PROJECTION -> {
            val callables = recipe.callables ?: return null
            if (callables.disposeAbi.isBlank()) {
                cleanupOwnedRecipe(builder, function, recipe.children.single(), storage, pluginContext)
            } else {
                val abiValue = rawStoredValue(builder, recipe.children.single(), storage) ?: return null
                resolver.codecCall(builder, callables.ownerFqName, callables.disposeAbi, callables.disposeAbiSymbol, listOf(abiValue))
            }
        }
        WinRTProjectionCallSiteRecipeKind.ARRAY -> {
            val callables = recipe.callables
            if (callables == null) {
                cleanupOwnedDirectArray(builder, function, recipe, storage, pluginContext)
            } else {
                if (callables.disposeAbi.isBlank() || storage.addresses.size != recipe.abiCarriers.size) return null
                resolver.codecCall(builder, callables.ownerFqName, callables.disposeAbi, callables.disposeAbiSymbol, storage.addresses)
            }
        }
    }

private fun WinRTCallSiteRecipeLowering.rawStoredValue(
    builder: DeclarationIrBuilder,
    recipe: WinRTProjectionCallSiteRecipe,
    storage: OutputStorage,
): IrExpression? =
    when (recipe.kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE,
        WinRTProjectionCallSiteRecipeKind.HSTRING,
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> scalarRead(builder, recipe, storage)
        WinRTProjectionCallSiteRecipeKind.GUID,
        WinRTProjectionCallSiteRecipeKind.STRUCT -> storage.addresses.singleOrNull()
        WinRTProjectionCallSiteRecipeKind.ENUM,
        WinRTProjectionCallSiteRecipeKind.PROJECTION -> rawStoredValue(
            builder,
            recipe.children.single(),
            storage,
        )
        WinRTProjectionCallSiteRecipeKind.ARRAY -> null
    }

internal fun WinRTCallSiteRecipeLowering.objectCall(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunctionSymbol,
    arguments: List<IrExpression>,
): IrExpression {
    val owner = function.owner.parent as IrClass
    return resolver.memberCall(builder, function, builder.irGetObject(owner.symbol), arguments)
}
