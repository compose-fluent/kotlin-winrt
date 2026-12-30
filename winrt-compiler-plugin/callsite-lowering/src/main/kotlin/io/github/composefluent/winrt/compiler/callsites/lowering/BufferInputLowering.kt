@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.irAs
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irIfNull
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irLong
import org.jetbrains.kotlin.ir.builders.irNull
import org.jetbrains.kotlin.ir.builders.irSet
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.builders.irTry
import org.jetbrains.kotlin.ir.builders.irUnit
import org.jetbrains.kotlin.ir.builders.irWhile
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.types.makeNullable
import org.jetbrains.kotlin.ir.types.typeOrNull

internal fun WinRTCallSiteRecipeLowering.encodeArrayElement(
    builder: DeclarationIrBuilder,
    recipe: WinRTProjectionCallSiteRecipe,
    value: IrExpression,
    address: IrExpression,
): IrExpression? = when (recipe.kind) {
    WinRTProjectionCallSiteRecipeKind.VALUE -> writeCarrier(
        builder,
        address,
        recipe.valueCarrier ?: return null,
        primitiveSymbols.toAbi(builder, recipe, value) ?: return null,
    )
    WinRTProjectionCallSiteRecipeKind.GUID -> {
        val write = platformAbiWriteGuid ?: return null
        builder.irCall(write).apply {
            arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
            arguments[1] = address
            arguments[2] = value
        }
    }
    WinRTProjectionCallSiteRecipeKind.ENUM -> {
        val callables = recipe.callables ?: return null
        val abi = emitEnumToAbi(builder, value, callables)
            ?: resolver.codecCall(builder, callables.ownerFqName, callables.toAbi, callables.toAbiSymbol, listOf(value))
            ?: return null
        encodeArrayElement(builder, recipe.children.single(), abi, address)
    }
    WinRTProjectionCallSiteRecipeKind.STRUCT -> {
        val callables = recipe.callables ?: return null
        resolver.codecCall(builder, callables.ownerFqName, callables.copyToAbi, callables.copyToAbiSymbol, listOf(value, address))
    }
    WinRTProjectionCallSiteRecipeKind.HSTRING,
    WinRTProjectionCallSiteRecipeKind.COM_REFERENCE,
    WinRTProjectionCallSiteRecipeKind.PROJECTION,
    WinRTProjectionCallSiteRecipeKind.ARRAY -> null
}

internal fun WinRTCallSiteRecipeLowering.decodeArrayElement(
    builder: DeclarationIrBuilder,
    recipe: WinRTProjectionCallSiteRecipe,
    elementType: IrType,
    address: IrExpression,
): IrExpression? = when (recipe.kind) {
    WinRTProjectionCallSiteRecipeKind.VALUE -> primitiveSymbols.fromAbi(
        builder,
        recipe,
        elementType,
        readCarrier(builder, address, recipe.valueCarrier ?: return null) ?: return null,
    )
    WinRTProjectionCallSiteRecipeKind.HSTRING -> objectCall(
        builder,
        nativeStringMarshallerFromAbi,
        listOf(readCarrier(builder, address, WinRTProjectionCallSiteAbiCarrier.ADDRESS) ?: return null),
    )
    WinRTProjectionCallSiteRecipeKind.GUID -> {
        val read = platformAbiReadGuid ?: return null
        builder.irCall(read).apply {
            arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
            arguments[1] = address
        }
    }
    WinRTProjectionCallSiteRecipeKind.ENUM -> {
        val callables = recipe.callables ?: return null
        val fromAbi = (callables.fromAbiSymbol ?: resolver.codecFunction(callables.ownerFqName, callables.fromAbi, returnType = elementType)) ?: return null
        val carrierType = fromAbi.owner.recipeValueParameters().singleOrNull()?.type ?: return null
        val abi = decodeArrayElement(builder, recipe.children.single(), carrierType, address) ?: return null
        emitEnumFromAbi(builder, elementType, abi) ?: resolver.call(builder, fromAbi, listOf(abi))
    }
    WinRTProjectionCallSiteRecipeKind.STRUCT -> {
        val callables = recipe.callables ?: return null
        resolver.codecCall(builder, callables.ownerFqName, callables.fromAbi, callables.fromAbiSymbol, listOf(address))
    }
    WinRTProjectionCallSiteRecipeKind.COM_REFERENCE,
    WinRTProjectionCallSiteRecipeKind.PROJECTION,
    WinRTProjectionCallSiteRecipeKind.ARRAY -> null
}?.let { decoded ->
    if (decoded.type == elementType) decoded else builder.irAs(decoded, elementType)
}

private fun WinRTCallSiteRecipeLowering.cleanupArrayElement(
    builder: DeclarationIrBuilder,
    recipe: WinRTProjectionCallSiteRecipe,
    address: IrExpression,
): IrExpression? = when (recipe.kind) {
    WinRTProjectionCallSiteRecipeKind.VALUE,
    WinRTProjectionCallSiteRecipeKind.GUID -> builder.irUnit()
    WinRTProjectionCallSiteRecipeKind.HSTRING -> objectCall(
        builder,
        nativeStringMarshallerDisposeAbi,
        listOf(readCarrier(builder, address, WinRTProjectionCallSiteAbiCarrier.ADDRESS) ?: return null),
    )
    WinRTProjectionCallSiteRecipeKind.ENUM ->
        cleanupArrayElement(builder, recipe.children.single(), address)
    WinRTProjectionCallSiteRecipeKind.STRUCT -> {
        val callables = recipe.callables ?: return null
        if (callables.disposeAbi.isBlank()) builder.irUnit()
        else resolver.codecCall(builder, callables.ownerFqName, callables.disposeAbi, callables.disposeAbiSymbol, listOf(address))
    }
    WinRTProjectionCallSiteRecipeKind.COM_REFERENCE,
    WinRTProjectionCallSiteRecipeKind.PROJECTION,
    WinRTProjectionCallSiteRecipeKind.ARRAY -> null
}

internal fun WinRTCallSiteRecipeLowering.cleanupArrayElements(
    builder: DeclarationIrBuilder,
    elementRecipe: WinRTProjectionCallSiteRecipe,
    data: IrExpression,
    length: IrExpression,
    elementSize: Int,
    pluginContext: IrPluginContext,
): IrExpression? = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
    val stableData = irTemporary(data, nameHint = "arrayCleanupData", isMutable = false)
    val stableLength = irTemporary(length, nameHint = "arrayCleanupLength", isMutable = false)
    val index = irTemporary(builder.irInt(0), nameHint = "arrayCleanupIndex", isMutable = true)
    val loop = builder.irWhile()
    loop.condition = intLessThan(builder, builder.irGet(index), builder.irGet(stableLength))
    loop.body = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
        val address = arrayElementAddress(
            builder,
            builder.irGet(stableData),
            builder.irGet(index),
            elementSize,
        ) ?: return null
        +(cleanupArrayElement(builder, elementRecipe, address) ?: return null)
        +builder.irSet(index.symbol, intPlus(builder, builder.irGet(index), builder.irInt(1)))
    }
    +loop
    +builder.irUnit()
}

internal fun WinRTCallSiteRecipeLowering.arrayElementAddress(
    builder: DeclarationIrBuilder,
    data: IrExpression,
    index: IrExpression,
    elementSize: Int,
): IrExpression? {
    val slice = platformAbiSlice ?: return null
    val longIndex = builder.irCall(primitiveSymbols.intToLong).apply { arguments[0] = index }
    val offset = builder.irCall(primitiveSymbols.longTimes).apply {
        arguments[0] = longIndex
        arguments[1] = builder.irLong(elementSize.toLong())
    }
    return resolver.memberCall(
        builder,
        slice,
        builder.irGetObject(requireNotNull(platformAbi)),
        listOf(data, offset, builder.irLong(elementSize.toLong())),
    )
}

internal fun WinRTCallSiteRecipeLowering.arrayElementSizeBytes(recipe: WinRTProjectionCallSiteRecipe): Int? = when (recipe.kind) {
    WinRTProjectionCallSiteRecipeKind.VALUE -> recipe.valueCarrier?.storageSizeBytesForArray()
    WinRTProjectionCallSiteRecipeKind.HSTRING,
    WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> Long.SIZE_BYTES
    WinRTProjectionCallSiteRecipeKind.GUID -> 16
    WinRTProjectionCallSiteRecipeKind.ENUM,
    WinRTProjectionCallSiteRecipeKind.PROJECTION -> arrayElementSizeBytes(recipe.children.single())
    WinRTProjectionCallSiteRecipeKind.STRUCT -> recipe.sizeBytes
    WinRTProjectionCallSiteRecipeKind.ARRAY -> null
}

private fun WinRTCallSiteRecipeLowering.arrayElementAlignmentBytes(recipe: WinRTProjectionCallSiteRecipe): Int? = when (recipe.kind) {
    WinRTProjectionCallSiteRecipeKind.VALUE -> recipe.valueCarrier?.storageSizeBytesForArray()
    WinRTProjectionCallSiteRecipeKind.HSTRING,
    WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> Long.SIZE_BYTES
    WinRTProjectionCallSiteRecipeKind.GUID -> Int.SIZE_BYTES
    WinRTProjectionCallSiteRecipeKind.ENUM,
    WinRTProjectionCallSiteRecipeKind.PROJECTION -> arrayElementAlignmentBytes(recipe.children.single())
    WinRTProjectionCallSiteRecipeKind.STRUCT -> recipe.alignmentBytes
    WinRTProjectionCallSiteRecipeKind.ARRAY -> null
}

internal fun WinRTCallSiteRecipeLowering.arrayElementNeedsCleanup(recipe: WinRTProjectionCallSiteRecipe): Boolean = when (recipe.kind) {
    WinRTProjectionCallSiteRecipeKind.HSTRING,
    WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> true
    WinRTProjectionCallSiteRecipeKind.ENUM,
    WinRTProjectionCallSiteRecipeKind.PROJECTION -> arrayElementNeedsCleanup(recipe.children.single())
    WinRTProjectionCallSiteRecipeKind.STRUCT -> recipe.callables?.disposeAbi?.isNotBlank() == true
    WinRTProjectionCallSiteRecipeKind.VALUE,
    WinRTProjectionCallSiteRecipeKind.GUID -> false
    WinRTProjectionCallSiteRecipeKind.ARRAY -> error("WinRT ABI arrays cannot contain nested arrays.")
}

private fun WinRTProjectionCallSiteAbiCarrier.storageSizeBytesForArray(): Int = when (this) {
    WinRTProjectionCallSiteAbiCarrier.INT8 -> Byte.SIZE_BYTES
    WinRTProjectionCallSiteAbiCarrier.INT16 -> Short.SIZE_BYTES
    WinRTProjectionCallSiteAbiCarrier.INT32,
    WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> Int.SIZE_BYTES
    WinRTProjectionCallSiteAbiCarrier.ADDRESS,
    WinRTProjectionCallSiteAbiCarrier.INT64,
    WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> Long.SIZE_BYTES
}

internal fun WinRTCallSiteRecipeLowering.intLessThan(
    builder: DeclarationIrBuilder,
    left: IrExpression,
    right: IrExpression,
): IrExpression = builder.irCall(
    builder.context.irBuiltIns.lessFunByOperandType.getValue(builder.context.irBuiltIns.intClass),
).apply {
    arguments[0] = left
    arguments[1] = right
}

internal fun WinRTCallSiteRecipeLowering.intPlus(
    builder: DeclarationIrBuilder,
    left: IrExpression,
    right: IrExpression,
): IrExpression = builder.irCall(builder.context.irBuiltIns.intPlusSymbol).apply {
    arguments[0] = left
    arguments[1] = right
}

/**
 * Keeps the Kotlin String as the pin owner and lets the Native recipe thunk build the
 * temporary HSTRING for the call. The one-string HRESULT thunk accepts an unterminated span
 * of any length. Other shapes require a trailing NUL for their long inputs.
 */
internal fun WinRTCallSiteRecipeLowering.emitDirectHStringInput(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    value: IrVariable,
    pin: IrSimpleFunctionSymbol,
    continuation: (PreparedInput) -> IrExpression?,
): IrExpression = builder.irBlock(resultType = function.returnType) {
    val length = irTemporary(
        builder.irCall(winRTStringLength).apply { arguments[0] = builder.irGet(value) },
        nameHint = "hstringLength",
        isMutable = false,
        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
    )
    val pinned = irTemporary(
        builder.irCall(pin).apply {
            arguments[0] = builder.irGet(value)
            arguments[1] = builder.irGet(length)
        },
        nameHint = "pinnedHString",
        isMutable = false,
        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
    )
    val address = builder.irCall(winRTStringAddress).apply {
        arguments[0] = builder.irGet(pinned)
        arguments[1] = builder.irGet(length)
    }
    val downstream = continuation(
        PreparedInput(
            // The target HSTRING value is synthesized by the thunk. Keep an address-shaped
            // placeholder so the ordinary ABI carrier vector remains one value wide.
            abiValues = listOf(address),
            directInputs = listOf(
                WinRTDirectCallInput(
                    carrier = WinRTProjectionCallSiteAbiCarrier.ADDRESS,
                    kind = WinRTDirectCallInputKind.HSTRING,
                    words = listOf(address, builder.irGet(length)),
                ),
            ),
            keepAliveOwners = listOf(builder.irGet(pinned)),
        ),
    ) ?: abortCallSiteLowering()
    +downstream
}

internal fun WinRTCallSiteRecipeLowering.emitHStringInput(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    value: IrVariable,
    pluginContext: IrPluginContext,
    continuation: (PreparedInput) -> IrExpression?,
): IrExpression = builder.irBlock(resultType = function.returnType) {
    // MarshalString.CreateMarshaler: empty strings have no marshaler to acquire/dispose.
    // Branch only around frame acquisition, so the continuation is emitted exactly once.
    val frameType = hStringReferenceFrameHandleGetter.owner.parameters.first().type.makeNullable()
    val frame = irTemporary(
        builder.irIfThenElse(
            type = frameType,
            condition = intLessThan(builder,
                builder.irCall(winRTStringLength).apply { arguments[0] = builder.irGet(value) }, builder.irInt(1)),
            thenPart = builder.irNull(frameType),
            elsePart = builder.irCall(acquireHStringReferenceFrame).apply { arguments[0] = builder.irGet(value) },
        ),
        nameHint = "hstringFrame",
        isMutable = false,
        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
    )
    val handle = builder.irIfNull(
        type = hStringReferenceFrameHandleGetter.owner.returnType,
        subject = builder.irGet(frame),
        thenPart = platformAbiStaticProperty(builder, platformAbiNullPointerGetter)
            ?: abortCallSiteLowering("cannot resolve the empty HSTRING handle"),
        elsePart = builder.irCall(hStringReferenceFrameHandleGetter).apply {
            arguments[0] = builder.irAs(builder.irGet(frame), frameType.makeNotNull())
        },
    )
    +builder.irTry(
        type = function.returnType,
        tryResult = continuation(PreparedInput(listOf(handle))) ?: abortCallSiteLowering(),
        catches = emptyList(),
        finallyExpression = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
            +builder.irIfNull(
                type = pluginContext.irBuiltIns.unitType,
                subject = builder.irGet(frame),
                thenPart = builder.irUnit(),
                elsePart = builder.irCall(hStringReferenceFrameClose).apply {
                    arguments[0] = builder.irAs(builder.irGet(frame), frameType.makeNotNull())
                },
            )
        },
    )
}

internal fun WinRTCallSiteRecipeLowering.emitGuidInput(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    value: IrExpression,
    pluginContext: IrPluginContext,
    continuation: (PreparedInput) -> IrExpression?,
): IrExpression? = emitGuidStorage(builder, function, recipe, value, pluginContext) {
    continuation(PreparedInput(listOf(it)))
}

internal fun WinRTCallSiteRecipeLowering.emitGuidStorage(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    value: IrExpression,
    pluginContext: IrPluginContext,
    continuation: (IrExpression) -> IrExpression?,
): IrExpression? = emitStructFrame(builder, function, recipe, clear = false, pluginContext) { _, pointer ->
    val writeGuid = platformAbiWriteGuid ?: return@emitStructFrame null
    builder.irBlock(resultType = function.returnType) {
        +builder.irCall(writeGuid).apply {
            arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
            arguments[1] = pointer()
            arguments[2] = value
        }
        +(continuation(pointer()) ?: abortCallSiteLowering())
    }
}

internal fun WinRTCallSiteRecipeLowering.emitArrayInput(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    value: IrExpression,
    pluginContext: IrPluginContext,
    continuation: (PreparedInput) -> IrExpression?,
): IrExpression? {
    if (recipe.callables != null) return null
    val elementRecipe = recipe.children.singleOrNull() ?: return null
    val arrayType = value.type as? IrSimpleType ?: return null
    val elementType = arrayType.arguments.singleOrNull()?.typeOrNull ?: return null
    val arrayClass = arrayType.classOrNull ?: return null
    val sizeGetter = arrayClass.propertyGetter("size") ?: return null
    val getElement = arrayClass.functionNamedWithRegularParameterCount("get", 1) ?: return null
    val elementSize = arrayElementSizeBytes(elementRecipe) ?: return null
    val elementAlignment = arrayElementAlignmentBytes(elementRecipe) ?: return null
    // The HSTRING table owns all its references. Only inline elements need
    // per-element encoding and cleanup of the initialized prefix here.
    val strings = elementRecipe.kind == WinRTProjectionCallSiteRecipeKind.HSTRING
    val needsCleanup = !strings && arrayElementNeedsCleanup(elementRecipe)

    return builder.irBlock(resultType = function.returnType) {
        val stableArray = irTemporary(
            value,
            nameHint = "inputArray",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        val length = irTemporary(
            resolver.memberCall(builder, sizeGetter, builder.irGet(stableArray), emptyList()),
            nameHint = "inputArrayLength",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        val array = irTemporary(
            if (strings) {
                resolver.topLevelCall(builder, createHStringInputArray, listOf(builder.irGet(stableArray)))
            } else objectCall(
                builder,
                winRTAbiArrayAllocateInput,
                listOf(
                    builder.irGet(length),
                    builder.irInt(elementSize),
                    builder.irInt(elementAlignment),
                ),
            ),
            nameHint = "inputAbiArray",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        val data = irTemporary(
            resolver.memberCall(builder, winRTAbiArrayDataGetter, builder.irGet(array), emptyList()),
            nameHint = "inputArrayData",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        val initialized = if (needsCleanup) {
            irTemporary(
                builder.irInt(0),
                nameHint = "initializedArrayElements",
                isMutable = true,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
        } else {
            null
        }
        val call = continuation(
            PreparedInput(
                abiValues = listOf(builder.irGet(length), builder.irGet(data)),
                keepAliveOwners = listOf(builder.irGet(stableArray)),
            ),
        ) ?: abortCallSiteLowering()
        val encode = if (strings) call else builder.irBlock(resultType = function.returnType) {
            val index = irTemporary(
                builder.irInt(0),
                nameHint = "arrayIndex",
                isMutable = true,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val loop = builder.irWhile()
            loop.condition = intLessThan(builder, builder.irGet(index), builder.irGet(length))
            loop.body = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                val address = arrayElementAddress(
                    builder,
                    builder.irGet(data),
                    builder.irGet(index),
                    elementSize,
                ) ?: abortCallSiteLowering("cannot address direct array element")
                if (initialized != null) {
                    +builder.irSet(
                        initialized.symbol,
                        intPlus(builder, builder.irGet(index), builder.irInt(1)),
                    )
                }
                val element = resolver.memberCall(
                    builder,
                    getElement,
                    builder.irGet(stableArray),
                    listOf(builder.irGet(index)),
                    elementType,
                )
                +(encodeArrayElement(builder, elementRecipe, element, address)
                    ?: abortCallSiteLowering("cannot encode direct array element ${elementRecipe.typeSignature}"))
                +builder.irSet(index.symbol, intPlus(builder, builder.irGet(index), builder.irInt(1)))
            }
            +loop
            +call
        }
        val close = resolver.memberCall(builder, winRTAbiArrayClose, builder.irGet(array), emptyList())
        val cleanup = initialized?.let { count ->
            cleanupArrayElements(
                builder = builder,
                elementRecipe = elementRecipe,
                data = builder.irGet(data),
                length = builder.irGet(count),
                elementSize = elementSize,
                pluginContext = pluginContext,
            ) ?: abortCallSiteLowering("cannot clean direct input array elements")
        }
        val cleanupAndClose = if (cleanup == null) {
            close
        } else {
            emitCleanupSequence(
                builder = builder,
                function = function,
                actions = listOf(cleanup, close),
                pluginContext = pluginContext,
                namePrefix = "inputArrayCleanup",
            ) ?: abortCallSiteLowering("cannot lower direct input array cleanup")
        }
        +builder.irTry(
            type = function.returnType,
            tryResult = encode,
            catches = emptyList(),
            finallyExpression = cleanupAndClose,
        )
    }
}

internal fun WinRTCallSiteRecipeLowering.emitStructInput(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    value: IrExpression,
    pluginContext: IrPluginContext,
    continuation: (PreparedInput) -> IrExpression?,
): IrExpression? {
    val callables = recipe.callables ?: return null
    if (recipe.abiCarriers.size == 1 &&
        recipe.abiCarriers.single() != WinRTProjectionCallSiteAbiCarrier.ADDRESS &&
        callables.toAbi.isNotBlank()
    ) {
        val abi = resolver.codecCall(builder, callables.ownerFqName, callables.toAbi, callables.toAbiSymbol, listOf(value)) ?: return null
        return continuation(
            PreparedInput(listOf(normalizeCarrier(builder, recipe.abiCarriers.single(), abi) ?: return null)),
        )
    }
    return emitCopiedStruct(builder, function, recipe, value, pluginContext, byReference = false) {
        continuation(PreparedInput(listOf(it)))
    }
}

internal fun WinRTCallSiteRecipeLowering.emitCopiedStruct(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    value: IrExpression,
    pluginContext: IrPluginContext,
    byReference: Boolean,
    continuation: (IrExpression) -> IrExpression?,
): IrExpression? {
    val callables = recipe.callables ?: return null
    if (callables.copyToAbi.isBlank()) return null
    return emitStructFrame(builder, function, recipe, clear = callables.disposeAbi.isNotBlank(), pluginContext) { frame, pointer ->
        val copy = resolver.codecCall(
            builder,
            callables.ownerFqName,
            callables.copyToAbi, callables.copyToAbiSymbol,
            listOf(value, pointer()),
        ) ?: return@emitStructFrame null
        val carrier = if (byReference) null else {
            structCarrier(builder, frame, pointer(), recipe.abiCarriers.singleOrNull() ?: return@emitStructFrame null)
                ?: return@emitStructFrame null
        }
        builder.irBlock(resultType = function.returnType) {
            val downstream = continuation(carrier ?: pointer()) ?: abortCallSiteLowering()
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
