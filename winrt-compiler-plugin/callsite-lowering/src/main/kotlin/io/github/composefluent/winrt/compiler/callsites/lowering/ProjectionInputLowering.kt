@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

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
import org.jetbrains.kotlin.ir.builders.irNull
import org.jetbrains.kotlin.ir.builders.irSet
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.builders.irTry
import org.jetbrains.kotlin.ir.builders.irUnit
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.types.makeNullable
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.isNullable

import io.github.composefluent.winrt.compiler.callsites.lowering.WinRTCallSiteRecipeLowering.NativeHStringInput

internal fun WinRTCallSiteRecipeLowering.emitProjectionInput(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    value: IrExpression,
    pluginContext: IrPluginContext,
    nativeHStringInput: NativeHStringInput,
    continuation: (PreparedInput) -> IrExpression?,
): IrExpression? {
    val callables = recipe.callables ?: return null
    if (callables.createMarshaler.isNotBlank()) {
        if (callables.ownerFqName == "io.github.composefluent.winrt.runtime.WinRTDelegateBridge" &&
            callables.createMarshaler == "createProjectedDelegateArgument"
        ) {
            return emitOwnedDelegateInput(builder, function, recipe, value, continuation)
        }
        if (recipe.children.singleOrNull()?.referenceAccess ==
            WinRTProjectionCallSiteReferenceAccess.MANAGED_INSPECTABLE
        ) {
            return emitManagedInspectableFactoryInput(
                builder = builder,
                function = function,
                recipe = recipe,
                value = value,
                callables = callables,
                pluginContext = pluginContext,
                continuation = continuation,
            )
        }
        return emitFactoryInput(
            builder,
            function,
            recipe,
            value,
            callables,
            pluginContext,
            continuation,
        )
    }
    if (callables.toAbi.isNotBlank()) {
        if (recipe.abiCarriers.size != 1) return null
        return builder.irBlock(resultType = function.returnType) {
            val stableValue = irTemporary(
                value,
                nameHint = "projectedInput",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val abi = irTemporary(
                resolver.codecCall(
                    builder,
                    callables.ownerFqName,
                    callables.toAbi, callables.toAbiSymbol,
                    listOf(builder.irGet(stableValue)),
                ) ?: abortCallSiteLowering(),
                nameHint = "projectedAbi",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val normalized = normalizeCarrier(
                builder,
                recipe.abiCarriers.single(),
                builder.irGet(abi),
            ) ?: abortCallSiteLowering()
            val owners = if (recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.COM_REFERENCE) {
                listOf(builder.irGet(stableValue))
            } else {
                emptyList()
            }
            +(continuation(PreparedInput(listOf(normalized), keepAliveOwners = owners)) ?: abortCallSiteLowering())
        }
    }
    return emitInputRecipe(
        builder,
        function,
        recipe.children.single(),
        value,
        pluginContext,
        nativeHStringInput,
        continuation,
    )
}

/** An existing RCW holds a managed call lease; a freshly marshaled delegate holds a CCW reference. */
private fun WinRTCallSiteRecipeLowering.emitOwnedDelegateInput(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    value: IrExpression,
    continuation: (PreparedInput) -> IrExpression?,
): IrExpression? {
    if (recipe.abiCarriers.size != 1) return null
    fun codec(name: String, vararg args: IrExpression): IrExpression =
        resolver.codecCall(builder, "io.github.composefluent.winrt.runtime.MarshalDelegate", name, null, args.toList())
            ?: abortCallSiteLowering()
    val symbol = (value as? org.jetbrains.kotlin.ir.expressions.IrGetValue)?.symbol
    val captureFactory = nativeCaptureInputs[function]?.get(symbol)
    val fresh = symbol?.let { it in freshDelegateInputs[function].orEmpty() } == true
    if (fresh) return builder.irBlock(resultType = function.returnType) {
        val acquired = if (captureFactory != null) {
            codec("acquireOwnedNativeCaptureCallReference", builder.irCall(captureFactory), value)
        } else codec("acquireFreshCallReference", builder.irAs(value, value.type.makeNotNull()))
        val owner = irTemporary(acquired,
            nameHint = "freshDelegateOwner", isMutable = false)
        val abi = if (captureFactory != null) builder.irGet(owner)
            else codec("localCallReferenceAbi", builder.irGet(owner))
        val carrier = normalizeCarrier(builder, recipe.abiCarriers.single(), abi) ?: abortCallSiteLowering()
        val downstream = continuation(PreparedInput(listOf(carrier))) ?: abortCallSiteLowering()
        +builder.irTry(
            type = function.returnType, tryResult = downstream, catches = emptyList(),
            finallyExpression = codec(
                if (captureFactory != null) "disposeOwnedNativeCaptureCallReference" else "disposeLocalCallReference",
                builder.irGet(owner),
            ),
        )
    }
    return builder.irBlock(resultType = function.returnType) {
        val input = irTemporary(value, nameHint = "delegateInput", isMutable = false)
        val hooks = embeddedDelegateState
        val embedded = hooks?.let {
            irTemporary(resolver.topLevelCall(builder, it.begin, listOf(builder.irGet(input))), "embeddedDelegate")
        }
        val acquireLocal = codec("tryAcquireLocalCallReference", builder.irGet(input))
        val local = irTemporary(if (embedded == null) acquireLocal else builder.irIfNull(
            type = acquireLocal.type, subject = builder.irGet(embedded),
            thenPart = acquireLocal, elsePart = builder.irNull(acquireLocal.type),
        ), nameHint = "localDelegateOwner", isMutable = false)
        fun localOwner() = builder.irAs(builder.irGet(local), local.type.makeNotNull())
        val findNative = codec("nativeCallReference", builder.irGet(input))
        val native = irTemporary(builder.irNull(findNative.type), nameHint = "delegateRcw", isMutable = true)
        val localAbi = codec("localCallReferenceAbi", localOwner())
        val prepared = builder.irIfNull(
            type = localAbi.type,
            subject = builder.irGet(local),
            thenPart = builder.irBlock(resultType = localAbi.type) {
                +builder.irSet(native.symbol, findNative)
                +codec("acquireFallbackCallAbi", builder.irGet(input), builder.irGet(native))
            },
            elsePart = localAbi,
        )
        fun select(symbol: IrSimpleFunctionSymbol?, fallback: IrExpression): IrExpression {
            if (symbol == null || embedded == null) return fallback
            val reference = builder.irAs(builder.irGet(embedded), embedded.type.makeNotNull())
            return builder.irIfNull(
                type = fallback.type,
                subject = builder.irGet(embedded),
                thenPart = fallback,
                elsePart = resolver.topLevelCall(builder, symbol, listOf(reference)),
            )
        }
        val abi = irTemporary(select(hooks?.pointer, prepared), nameHint = "delegateAbi", isMutable = false)
        val carrier = normalizeCarrier(builder, recipe.abiCarriers.single(), builder.irGet(abi))
            ?: abortCallSiteLowering()
        val downstream = continuation(PreparedInput(
            abiValues = listOf(carrier), keepAliveOwners = listOf(builder.irGet(input)),
        )) ?: abortCallSiteLowering()
        val releaseNative = codec("releaseFallbackCallAbi", builder.irGet(native), builder.irGet(abi))
        +builder.irTry(
            type = function.returnType,
            tryResult = downstream,
            catches = emptyList(),
            finallyExpression = select(hooks?.end, builder.irIfNull(
                type = releaseNative.type, subject = builder.irGet(local),
                thenPart = releaseNative, elsePart = codec("disposeLocalCallReference", localOwner()),
            )),
        )
    }
}

/**
 * Lower an inspectable managed-object input as borrow-first/owned-fallback.  The ABI fact is
 * supplied by generated WinMD metadata; the concrete branch and keep-alive are emitted here so
 * runtime-owned and module/intrinsic call sites share exactly the same fast path.
 */
private fun WinRTCallSiteRecipeLowering.emitManagedInspectableFactoryInput(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    value: IrExpression,
    callables: WinRTProjectionCallSiteCallables,
    pluginContext: IrPluginContext,
    continuation: (PreparedInput) -> IrExpression?,
): IrExpression? {
    val platformAbi = platformAbi ?: return null
    val isNullPointer = platformAbiIsNullPointer ?: return null
    val nullPointer = platformAbiStaticProperty(builder, platformAbiNullPointerGetter)
        ?: return null
    return builder.irBlock(resultType = function.returnType) {
        val stableValue = irTemporary(
            value,
            nameHint = "managedInspectableInput",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )

        val factoryCall = resolver.codecCall(
            builder, callables.ownerFqName, callables.createMarshaler,
            callables.createMarshalerSymbol, listOf(builder.irGet(stableValue)),
        ) ?: abortCallSiteLowering()
        val factoryClass = factoryCall.type.classOrNull ?: abortCallSiteLowering()
        require(recipe.abiCarriers.size == 1 && callables.extraCarrierProperties.isEmpty())
        val getter = factoryClass.propertyGetter(callables.carrierProperty) ?: abortCallSiteLowering()
        val owned = irTemporary(builder.irNull(factoryCall.type.makeNullable()),
            nameHint = "ownedInspectableMarshaler", isMutable = true)
        val address = irTemporary(nullPointer, nameHint = "inspectableAddress", isMutable = true)
        val native = if (callables.scopedNativeInspectable && callables.copyFromAbi.isEmpty())
            nativeInspectableInput else null
        val lease = native?.let {
            irTemporary(builder.irNull(it.begin.owner.returnType), nameHint = "inspectableLease", isMutable = true)
        }
        fun isNull(expression: IrExpression) = builder.irCall(isNullPointer).apply {
            arguments[0] = builder.irGetObject(platformAbi)
            arguments[1] = expression
        }
        val factoryUsed = callables.copyFromAbi.takeIf(String::isNotBlank)?.let {
            irTemporary(builder.irBoolean(false), nameHint = "inspectableFactoryUsed", isMutable = true)
        }
        val carrier = resolver.memberCall(builder, getter,
            builder.irAs(builder.irGet(owned), factoryClass.owner.defaultType), emptyList())
        val selected = if (factoryCall.type.isNullable()) builder.irIfNull(
            type = carrier.type, subject = builder.irGet(owned),
            thenPart = zeroValue(builder, carrier.type) ?: abortCallSiteLowering(), elsePart = carrier,
        ) else carrier
        val preparation = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
            val borrow = resolver.topLevelCall(builder, nativeInputHelpers?.borrow ?: tryBorrowWinRTManagedInspectableAbi,
                listOf(builder.irGet(stableValue)))
            if (native != null && lease != null) {
                +builder.irSet(lease.symbol, resolver.topLevelCall(builder, native.begin,
                    listOf(builder.irGet(stableValue))))
                +builder.irSet(address.symbol, builder.irIfNull(address.type, builder.irGet(lease),
                    borrow, resolver.topLevelCall(builder, native.pointer, listOf(builder.irGet(lease)))))
            } else {
                +builder.irSet(address.symbol, borrow)
            }
            +builder.irIfThen(pluginContext.irBuiltIns.unitType,
                isNull(builder.irGet(address)),
                builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                    +builder.irSet(owned.symbol, factoryCall)
                    factoryUsed?.let { +builder.irSet(it.symbol, builder.irBoolean(true)) }
                    +builder.irSet(address.symbol,
                        normalizeCarrier(builder, recipe.abiCarriers.single(), selected) ?: abortCallSiteLowering())
                },
            )
        }
        val postCall = factoryUsed?.let { used ->
            {
                builder.irIfThen(pluginContext.irBuiltIns.unitType, builder.irGet(used),
                    resolver.codecCall(builder, callables.ownerFqName, callables.copyFromAbi,
                        callables.copyFromAbiSymbol,
                        listOf(builder.irAs(builder.irGet(owned), factoryCall.type), builder.irGet(stableValue)),
                    ) ?: abortCallSiteLowering())
            }
        }
        // CsWinRT prepares marshalers, invokes once, then conditionally disposes them.
        // Emit the continuation outside all branches, including for multiple object inputs.
        val downstream = continuation(PreparedInput(
            abiValues = listOf(builder.irGet(address)), postCall = postCall,
            keepAliveOwners = listOf(builder.irGet(stableValue)),
        )) ?: abortCallSiteLowering()
        +builder.irTry(
            type = function.returnType,
            tryResult = builder.irBlock(resultType = function.returnType) {
                +if (recipe.nullable) builder.irIfNull(
                    type = pluginContext.irBuiltIns.unitType, subject = builder.irGet(stableValue),
                    thenPart = builder.irUnit(), elsePart = preparation,
                ) else preparation
                +downstream
            },
            catches = emptyList(),
            finallyExpression = (closeFactoryMarshaler(builder, owned, factoryClass,
                callables.closeMarshaler, pluginContext) ?: abortCallSiteLowering()).let { close ->
                if (native != null && lease != null) builder.irIfNull(
                    pluginContext.irBuiltIns.unitType, builder.irGet(lease), close,
                    resolver.topLevelCall(builder, native.end, listOf(builder.irGet(lease))),
                ) else close
            },
        )
    }
}

private fun WinRTCallSiteRecipeLowering.emitFactoryInput(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    value: IrExpression,
    callables: WinRTProjectionCallSiteCallables,
    pluginContext: IrPluginContext,
    continuation: (PreparedInput) -> IrExpression?,
): IrExpression? {
    val argument = if (recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.ARRAY &&
        callables.createMarshalerSymbol?.owner?.recipeValueParameters()?.singleOrNull()?.type == pluginContext.irBuiltIns.intType
    ) {
        val size = value.type.classOrNull?.propertyGetter("size") ?: return null
        resolver.memberCall(builder, size, value, emptyList())
    } else value
    val factoryCall = resolver.codecCall(
        builder,
        callables.ownerFqName,
        callables.createMarshaler, callables.createMarshalerSymbol,
        listOf(argument),
    ) ?: return null
    val factoryClass = factoryCall.type.classOrNull ?: return null
    val propertyNames = listOf(callables.carrierProperty) + callables.extraCarrierProperties
    if (propertyNames.size != recipe.abiCarriers.size) return null
    return builder.irBlock(resultType = function.returnType) {
        val marshaler = irTemporary(
            factoryCall,
            nameHint = "marshaler",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        val carrierValues = propertyNames.mapIndexed { index, propertyName ->
            val getter = factoryClass.propertyGetter(propertyName) ?: abortCallSiteLowering()
            val nonNullReceiver = builder.irAs(builder.irGet(marshaler), factoryClass.owner.defaultType)
            val property = resolver.memberCall(builder, getter, nonNullReceiver, emptyList())
            val selected = if (factoryCall.type.isNullable()) {
                builder.irIfNull(
                    type = property.type,
                    subject = builder.irGet(marshaler),
                    thenPart = zeroValue(builder, property.type) ?: abortCallSiteLowering(),
                    elsePart = property,
                )
            } else {
                property
            }
            normalizeCarrier(builder, recipe.abiCarriers[index], selected) ?: abortCallSiteLowering()
        }
        val postCall = callables.copyFromAbi.takeIf(String::isNotBlank)?.let { copyName ->
            {
                resolver.codecCall(
                    builder,
                    callables.ownerFqName,
                    copyName, callables.copyFromAbiSymbol,
                    listOf(builder.irGet(marshaler), value),
                )
            }
        }
        val downstream = continuation(PreparedInput(abiValues = carrierValues, postCall = postCall)) ?: abortCallSiteLowering()
        +builder.irTry(
            type = function.returnType,
            tryResult = downstream,
            catches = emptyList(),
            finallyExpression = closeFactoryMarshaler(
                builder,
                marshaler,
                factoryClass,
                callables.closeMarshaler,
                pluginContext,
            ) ?: abortCallSiteLowering(),
        )
    }
}

private fun WinRTCallSiteRecipeLowering.closeFactoryMarshaler(
    builder: DeclarationIrBuilder,
    marshaler: IrVariable,
    factoryClass: IrClassSymbol,
    closeName: String,
    pluginContext: IrPluginContext,
): IrExpression? {
    val close = resolver.function(requireNotNull(factoryClass.owner.fqNameWhenAvailable), closeName, emptyList(), "kotlin.Unit") ?: return null
    val receiver = builder.irAs(builder.irGet(marshaler), factoryClass.owner.defaultType)
    val call = resolver.memberCall(builder, close, receiver, emptyList())
    return if (marshaler.type.isNullable()) {
        builder.irIfNull(
            type = pluginContext.irBuiltIns.unitType,
            subject = builder.irGet(marshaler),
            thenPart = builder.irUnit(),
            elsePart = call,
        )
    } else {
        call
    }
}
