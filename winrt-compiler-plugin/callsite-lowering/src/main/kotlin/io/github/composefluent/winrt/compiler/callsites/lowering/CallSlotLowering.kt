@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_OUT_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_RAW_ADDRESS_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_PLATFORM_ABI_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteHResultPolicy
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.irAs
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irIfNull
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.builders.irTry
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.typeOrNull
import org.jetbrains.kotlin.ir.util.isNullable

import io.github.composefluent.winrt.compiler.callsites.lowering.WinRTCallSiteRecipeLowering.NativeHStringInput

internal fun WinRTCallSiteRecipeLowering.emitSlot(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    descriptor: WinRTProjectionCallSiteDescriptor,
    folded: FoldedSlot,
    parameters: List<IrValueParameter>,
    pluginContext: IrPluginContext,
    state: LoweringState,
    continuation: (LoweringState) -> IrExpression?,
): IrExpression? {
    val slot = folded.slot
    val value = folded.functionParameterIndex?.let { builder.irGet(parameters[it]) }
    // Result and caller-owned slots have no Kotlin parameter. OUT has an explicit holder.
    if (value == null || slot.direction == WinRTProjectionCallSiteSlotDirection.OUT) {
        val projectedType = if (value == null) null else {
            val holderType = value.type as? IrSimpleType ?: return null
            if (holderType.classFqName != WINRT_OUT_FQ_NAME) return null
            holderType.arguments.singleOrNull()?.typeOrNull ?: return null
        }
        return emitOutputStorage(
            builder = builder,
            function = function,
            recipe = slot.recipe,
            clear = slot.ownership == WinRTProjectionCallSiteOwnership.OWNED ||
                (value == null && descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.IGNORE),
            pluginContext = pluginContext,
        ) { storage ->
            val inputs = standardDirectInputs(slot.abiCarriers, storage.addresses) ?: return@emitOutputStorage null
            val output = if (value == null) PreparedStorage(slot, storage)
                else PreparedOutput(slot, value, requireNotNull(projectedType), storage)
            continuation(
                state.copy(
                    directInputs = state.directInputs + inputs,
                    allocatedOutputs = state.allocatedOutputs + output,
                ),
            )
        }
    }
    if (slot.direction == WinRTProjectionCallSiteSlotDirection.REF) {
        return emitReferenceStorage(
            builder = builder,
            function = function,
            recipe = slot.recipe,
            value = value,
            pluginContext = pluginContext,
        ) { address, postCall, keepAliveOwners ->
            val inputs = standardDirectInputs(slot.abiCarriers, listOf(address)) ?: return@emitReferenceStorage null
            continuation(
                state.copy(
                    directInputs = state.directInputs + inputs,
                    postCalls = state.postCalls + listOfNotNull(postCall),
                    keepAliveOwners = state.keepAliveOwners + keepAliveOwners,
                ),
            )
        }
    }

    return emitInputRecipe(
        builder = builder,
        function = function,
        recipe = slot.recipe,
        value = value,
        pluginContext = pluginContext,
        nativeHStringInput = when {
            !directCallBackend.canInvokeNativeWords(descriptor.slots.sumOf { candidate ->
                if (candidate.direction == WinRTProjectionCallSiteSlotDirection.IN &&
                    candidate.recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.HSTRING
                ) 2 else candidate.abiCarriers.size
            }) -> NativeHStringInput.ReferenceFrame
            descriptor.slots.size == 1 && slot.recipe.kind == WinRTProjectionCallSiteRecipeKind.HSTRING -> NativeHStringInput.SingleSpan
            else -> NativeHStringInput.Recipe
        },
    ) { prepared ->
        val inputs = prepared.directInputsFor(slot) ?: return@emitInputRecipe null
        continuation(
            state.copy(
                directInputs = state.directInputs + inputs,
                postCalls = state.postCalls + listOfNotNull(prepared.postCall),
                keepAliveOwners = state.keepAliveOwners + prepared.keepAliveOwners,
            ),
        )
    }
}

internal fun WinRTCallSiteRecipeLowering.emitInputRecipe(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    value: IrExpression,
    pluginContext: IrPluginContext,
    nativeHStringInput: NativeHStringInput = NativeHStringInput.ReferenceFrame,
    continuation: (PreparedInput) -> IrExpression?,
): IrExpression? =
    when (recipe.kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE ->
            continuation(PreparedInput(listOf(primitiveSymbols.toAbi(builder, recipe, value) ?: return null)))
        WinRTProjectionCallSiteRecipeKind.HSTRING -> builder.irBlock(resultType = function.returnType) {
            // CsWinRT MarshalString maps null and empty inputs to the empty HSTRING.
            val input = irTemporary(
                if (value.type.isNullable()) builder.irIfNull(
                    type = pluginContext.irBuiltIns.stringType,
                    subject = value,
                    thenPart = builder.irString(""),
                    elsePart = builder.irAs(value, pluginContext.irBuiltIns.stringType),
                ) else value,
                nameHint = "hstringInput",
            )
            +if (nativeHStringInput != NativeHStringInput.ReferenceFrame) {
                val pin = if (nativeHStringInput == NativeHStringInput.SingleSpan) winRTPinStringSpan else winRTPinRecipeString
                emitDirectHStringInput(builder, function, input, pin, continuation)
            } else {
                emitHStringInput(builder, function, recipe, input, pluginContext, continuation)
            }
        }
        WinRTProjectionCallSiteRecipeKind.GUID ->
            emitGuidInput(builder, function, recipe, value, pluginContext, continuation)
        WinRTProjectionCallSiteRecipeKind.ENUM -> {
            val callables = requireNotNull(recipe.callables)
            val abi = emitEnumToAbi(builder, value, callables)
                ?: resolver.codecCall(builder, callables.ownerFqName, callables.toAbi, callables.toAbiSymbol, listOf(value))
                ?: return null
            emitInputRecipe(
                builder,
                function,
                recipe.children.single(),
                abi,
                pluginContext,
                nativeHStringInput,
                continuation,
            )
        }
        WinRTProjectionCallSiteRecipeKind.STRUCT ->
            emitStructInput(builder, function, recipe, value, pluginContext, continuation)
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE ->
            emitComReferenceInput(builder, function, recipe, value, pluginContext, continuation)
        WinRTProjectionCallSiteRecipeKind.ARRAY ->
            emitArrayInput(builder, function, recipe, value, pluginContext, continuation)
        WinRTProjectionCallSiteRecipeKind.PROJECTION ->
            emitProjectionInput(
                builder,
                function,
                recipe,
                value,
                pluginContext,
                nativeHStringInput,
                continuation,
            )
    }

private fun WinRTCallSiteRecipeLowering.emitReferenceStorage(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    value: IrExpression,
    pluginContext: IrPluginContext,
    continuation: (IrExpression, (() -> IrExpression?)?, List<IrExpression>) -> IrExpression?,
): IrExpression? {
    val storageRecipe = recipe.storageRecipe
    if (storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.GUID) {
        return emitStructFrame(builder, function, storageRecipe, clear = false, pluginContext) { _, pointer ->
            val writeGuid = platformAbiWriteGuid ?: return@emitStructFrame null
            builder.irBlock(resultType = function.returnType) {
                +builder.irCall(writeGuid).apply {
                    arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
                    arguments[1] = pointer()
                    arguments[2] = value
                }
                +(continuation(pointer(), null, emptyList()) ?: abortCallSiteLowering())
            }
        }
    }
    if (storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.STRUCT) {
        val callables = storageRecipe.callables ?: return null
        if (callables.copyToAbi.isBlank()) return null
        return emitStructFrame(builder, function, storageRecipe, clear = callables.disposeAbi.isNotBlank(), pluginContext) { _, pointer ->
            val copy = resolver.codecCall(
                builder,
                callables.ownerFqName,
                callables.copyToAbi, callables.copyToAbiSymbol,
                listOf(value, pointer()),
            ) ?: return@emitStructFrame null
            builder.irBlock(resultType = function.returnType) {
                val downstream = continuation(pointer(), null, emptyList()) ?: abortCallSiteLowering()
                if (callables.disposeAbi.isBlank()) {
                    +copy
                    +downstream
                } else {
                    +builder.irTry(
                        type = function.returnType,
                        tryResult = builder.irBlock(resultType = function.returnType) {
                            +copy
                            +downstream
                        },
                        catches = emptyList(),
                        finallyExpression = resolver.codecCall(
                            builder,
                            callables.ownerFqName,
                            callables.disposeAbi, callables.disposeAbiSymbol,
                            listOf(pointer()),
                        ) ?: abortCallSiteLowering(),
                    )
                }
            }
        }
    }
    if (recipe.abiCarriers.size != 1) return null
    return emitScalarOutputFrames(
        builder = builder,
        function = function,
        count = 1,
        clear = false,
        pluginContext = pluginContext,
        frames = emptyList(),
    ) { storage ->
        val address = storage.addresses.single()
        emitInputRecipe(
            builder,
            function,
            recipe,
            value,
            pluginContext,
            nativeHStringInput = NativeHStringInput.ReferenceFrame,
        ) { prepared ->
            val abiValue = prepared.abiValues.singleOrNull() ?: return@emitInputRecipe null
            val write = writeCarrier(builder, address, recipe.abiCarriers.single(), abiValue)
                ?: return@emitInputRecipe null
            builder.irBlock(resultType = function.returnType) {
                +write
                +(continuation(address, prepared.postCall, prepared.keepAliveOwners) ?: abortCallSiteLowering())
            }
        }
    }
}

internal fun WinRTCallSiteRecipeLowering.writeCarrier(
    builder: DeclarationIrBuilder,
    address: IrExpression,
    carrier: WinRTProjectionCallSiteAbiCarrier,
    value: IrExpression,
): IrExpression? {
    val abi = platformAbi ?: return null
    val symbol = platformWrites.resolve(carrier) { suffix, type ->
        resolver.function(WINRT_PLATFORM_ABI_FQ_NAME, "write$suffix", listOf(WINRT_RAW_ADDRESS_FQ_NAME.asString(), type), "kotlin.Unit")
    } ?: return null
    return builder.irCall(symbol).apply {
        arguments[0] = builder.irGetObject(abi)
        arguments[1] = address
        arguments[2] = value
    }
}

internal fun WinRTCallSiteRecipeLowering.readCarrier(
    builder: DeclarationIrBuilder,
    address: IrExpression,
    carrier: WinRTProjectionCallSiteAbiCarrier,
): IrExpression? {
    val abi = platformAbi ?: return null
    val symbol = platformReads.resolve(carrier) { suffix, type ->
        resolver.function(WINRT_PLATFORM_ABI_FQ_NAME, "read$suffix", listOf(WINRT_RAW_ADDRESS_FQ_NAME.asString()), type)
    } ?: return null
    return builder.irCall(symbol).apply {
        arguments[0] = builder.irGetObject(abi)
        arguments[1] = address
    }
}


internal fun <T> requiredCallSiteSymbol(name: String, value: T?): T? {
    if (value == null) abortCallSiteLowering("kotlin-winrt missing shared call-site symbol: $name")
    return value
}

internal class CallSiteLoweringAborted(detail: String?) : RuntimeException(detail, null, false, false)

internal fun abortCallSiteLowering(detail: String? = null): Nothing = throw CallSiteLoweringAborted(detail)

internal class FoldedSlot(
    val slot: WinRTProjectionCallSiteSlot,
    val functionParameterIndex: Int?,
)

internal data class LoweringState(
    val receiverPointer: () -> IrExpression,
    val directInputs: List<WinRTDirectCallInput> = emptyList(),
    val postCalls: List<() -> IrExpression?> = emptyList(),
    val keepAliveOwners: List<IrExpression> = emptyList(),
    val allocatedOutputs: List<PreparedStorage> = emptyList(),
) {
    // WinRTProjectionCallSiteDescriptor places the only projected result last.
    val result: PreparedStorage?
        get() = allocatedOutputs.lastOrNull()?.takeIf { it.slot.direction.isProjectedResult }
}

internal open class PreparedStorage(
    val slot: WinRTProjectionCallSiteSlot,
    val storage: OutputStorage,
)

internal class PreparedInput(
    val abiValues: List<IrExpression>,
    val directInputs: List<WinRTDirectCallInput> = emptyList(),
    val postCall: (() -> IrExpression?)? = null,
    val keepAliveOwners: List<IrExpression> = emptyList(),
)

internal class PreparedOutput(
    slot: WinRTProjectionCallSiteSlot,
    val holder: IrExpression,
    val projectedType: IrType,
    storage: OutputStorage,
) : PreparedStorage(slot, storage)

internal class OwnedOutputState(
    val output: PreparedStorage,
    // Set before consuming a reference or disposing aggregate storage, even if that operation throws.
    val claimed: IrVariable,
)

internal class OutputStorage(
    val addresses: List<IrExpression>,
    val scalarFrames: List<IrVariable>,
    val structFrame: IrVariable?,
    val directScalarValue: (() -> IrExpression)? = null,
)

private fun standardDirectInputs(
    carriers: List<WinRTProjectionCallSiteAbiCarrier>,
    values: List<IrExpression>,
): List<WinRTDirectCallInput>? {
    if (carriers.size != values.size) return null
    return carriers.zip(values) { carrier, value ->
        WinRTDirectCallInput(
            carrier = carrier,
            kind = carrier.directInputKindForLowering,
            words = listOf(value),
        )
    }
}

internal fun PreparedInput.directInputsFor(slot: WinRTProjectionCallSiteSlot): List<WinRTDirectCallInput>? {
    val carriers = slot.abiCarriers
    if (directInputs.isEmpty()) return standardDirectInputs(carriers, abiValues)
    // A pinned HSTRING carries two words but still represents one ABI argument.
    return directInputs.takeIf { abiValues.size == carriers.size && it.size == carriers.size }
}

private val WinRTProjectionCallSiteAbiCarrier.directInputKindForLowering: WinRTDirectCallInputKind
    get() = when (this) {
        WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> WinRTDirectCallInputKind.FLOAT32
        WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> WinRTDirectCallInputKind.FLOAT64
        else -> WinRTDirectCallInputKind.INTEGER_OR_ADDRESS
    }

internal const val MAX_SCALAR_RESULT_ARGUMENT_WORD_COUNT = 6
