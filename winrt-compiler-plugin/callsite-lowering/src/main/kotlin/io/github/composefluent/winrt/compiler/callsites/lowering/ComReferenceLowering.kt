@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_GUID_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_RAW_COM_PTR_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_RAW_ADDRESS_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_REFERENCE_MARSHALING_TYPE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_INSPECTABLE_REFERENCE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_IUNKNOWN_REFERENCE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.MANAGED_CALL
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_NATIVE_STRUCT_SCRATCH_FRAME_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_NATIVE_SCALAR_SCRATCH_FRAME_FQ_NAME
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
import org.jetbrains.kotlin.ir.builders.irIs
import org.jetbrains.kotlin.ir.builders.irNull
import org.jetbrains.kotlin.ir.builders.irSet
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.builders.irTry
import org.jetbrains.kotlin.ir.builders.irUnit
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.types.makeNullable
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.name.FqName

internal fun WinRTCallSiteRecipeLowering.decodeComReferenceResult(
    builder: DeclarationIrBuilder,
    returnType: IrType,
    recipe: WinRTProjectionCallSiteRecipe,
    storage: OutputStorage,
): IrExpression? {
    val address = scalarRead(builder, recipe, storage) ?: return null
    val interfaceId = recipe.projectedTypeHandleSymbol?.let { typeHandleGetter ->
        knownComReferenceInterfaceId(builder, typeHandleGetter) ?: return null
    }
    return decodeComReferenceAddress(
        builder, returnType, recipe.referenceAccess, address, interfaceId,
        recipe.projectedTypeHandleSymbol?.let { knownComReferenceMarshalingType(builder, it) },
    )
}

internal fun WinRTCallSiteRecipeLowering.knownComReferenceInterfaceId(
    builder: DeclarationIrBuilder,
    typeHandleGetter: IrSimpleFunctionSymbol,
): IrExpression? {
    val owner = typeHandleGetter.owner.parent as? IrClass ?: return null
    val typeHandle = builder.irCall(typeHandleGetter).apply {
        arguments[0] = builder.irGetObject(owner.symbol)
    }
    val interfaceIdGetter = typeHandleGetter.owner.returnType.classOrNull
        ?.propertyGetter("interfaceId") ?: return null
    return resolver.memberCall(builder, interfaceIdGetter, typeHandle, emptyList())
}

internal fun WinRTCallSiteRecipeLowering.marshalingTypeGetter(typeHandleGetter: IrSimpleFunctionSymbol): IrSimpleFunctionSymbol? =
    (typeHandleGetter.owner.parent as? IrClass)?.symbol?.propertyGetter("MARSHALING_TYPE")?.takeIf {
        it.owner.returnType.classFqName == WINRT_REFERENCE_MARSHALING_TYPE_FQ_NAME && !it.owner.returnType.isNullable()
    }

internal fun WinRTCallSiteRecipeLowering.knownComReferenceMarshalingType(
    builder: DeclarationIrBuilder,
    typeHandleGetter: IrSimpleFunctionSymbol,
): IrExpression? {
    val metadata = typeHandleGetter.owner.parent as? IrClass ?: return null
    // Only generated sealed classes with a known WinMD policy expose this.
    // Interface IIDs and unsealed base classes do not establish agility.
    val getter = marshalingTypeGetter(typeHandleGetter) ?: return null
    return resolver.memberCall(builder, getter, builder.irGetObject(metadata.symbol), emptyList())
}

internal fun WinRTCallSiteRecipeLowering.decodeComReferenceAddress(
    builder: DeclarationIrBuilder,
    returnType: IrType,
    referenceAccess: WinRTProjectionCallSiteReferenceAccess?,
    address: IrExpression,
    interfaceId: IrExpression? = null,
    marshalingType: IrExpression? = null,
): IrExpression? {
    if (returnType.classFqName == WINRT_RAW_ADDRESS_FQ_NAME) return address
    return when (referenceAccess) {
        WinRTProjectionCallSiteReferenceAccess.RAW_ADDRESS -> address
        WinRTProjectionCallSiteReferenceAccess.RAW_COM_PTR -> {
            val asComPtr = rawAddressAsComPtr ?: return null
            builder.irCall(asComPtr).apply {
                arguments[0] = address
            }
        }
        WinRTProjectionCallSiteReferenceAccess.UNKNOWN_REFERENCE -> {
            val adopt = winRTAdoptProjectedInterfaceReference
            if (interfaceId != null && adopt != null) {
                resolver.topLevelCall(builder, adopt, listOf(address, interfaceId))
            } else {
                constructOwnedComReference(builder, WINRT_IUNKNOWN_REFERENCE_FQ_NAME, address, interfaceId)
            }
        }
        WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE ->
            constructOwnedComReference(builder, WINRT_INSPECTABLE_REFERENCE_FQ_NAME, address, interfaceId, marshalingType)
        else -> null
    }
}

private fun WinRTCallSiteRecipeLowering.constructOwnedComReference(
    builder: DeclarationIrBuilder,
    classFqName: FqName,
    address: IrExpression,
    interfaceId: IrExpression? = null,
    marshalingType: IrExpression? = null,
): IrExpression? {
    val asComPtr = rawAddressAsComPtr ?: return null
    val rawComPtr = builder.irCall(asComPtr).apply {
        arguments[0] = address
    }
    val referenceClass = resolver.classSymbol(classFqName) ?: return null
    val constructor = if (marshalingType == null) {
        referenceClass.rawComPtrConstructor()
    } else {
        if (interfaceId == null) return null
        referenceClass.owner.declarations.filterIsInstance<IrConstructor>().singleOrNull { candidate ->
            candidate.recipeValueParameters().map { it.type.classFqName } == listOf(
                WINRT_RAW_COM_PTR_FQ_NAME, WINRT_GUID_FQ_NAME, WINRT_REFERENCE_MARSHALING_TYPE_FQ_NAME,
            )
        }?.symbol
    } ?: return null
    return builder.irCall(constructor).apply {
        val pointerIndex = constructor.owner.parameters.indexOfFirst { parameter ->
            parameter.kind == IrParameterKind.Regular && parameter.type.classFqName == WINRT_RAW_COM_PTR_FQ_NAME
        }
        if (pointerIndex < 0) return null
        arguments[pointerIndex] = rawComPtr
        if (interfaceId != null) {
            val interfaceIdIndex = constructor.owner.parameters.indexOfFirst { parameter ->
                parameter.kind == IrParameterKind.Regular && parameter.type.classFqName == WINRT_GUID_FQ_NAME
            }
            if (interfaceIdIndex < 0) return null
            arguments[interfaceIdIndex] = interfaceId
        }
        if (marshalingType != null) {
            val index = constructor.owner.parameters.indexOfFirst {
                it.kind == IrParameterKind.Regular && it.type.classFqName == WINRT_REFERENCE_MARSHALING_TYPE_FQ_NAME
            }
            arguments[index] = marshalingType
        }
    }
}

internal fun WinRTCallSiteRecipeLowering.scalarRead(
    builder: DeclarationIrBuilder,
    recipe: WinRTProjectionCallSiteRecipe,
    storage: OutputStorage,
): IrExpression? {
    storage.directScalarValue?.let { return it() }
    val carrier = recipe.valueCarrier ?: return null
    val frame = storage.scalarFrames.singleOrNull()
    if (frame != null) {
        val symbol = scalarReads.resolve(carrier) { suffix, type ->
            requiredCallSiteSymbol(
                "NativeScalarScratchFrame.read$suffix",
                resolver.function(WINRT_NATIVE_SCALAR_SCRATCH_FRAME_FQ_NAME, "read$suffix", emptyList(), type),
            )
        } ?: abortCallSiteLowering()
        return builder.irCall(symbol).apply { arguments[0] = builder.irGet(frame) }
    }
    return readCarrier(builder, storage.addresses.singleOrNull() ?: return null, carrier)
}

internal fun WinRTCallSiteRecipeLowering.structCarrier(
    builder: DeclarationIrBuilder,
    frame: IrVariable,
    pointer: IrExpression,
    carrier: WinRTProjectionCallSiteAbiCarrier,
): IrExpression? {
    when (carrier) {
        WinRTProjectionCallSiteAbiCarrier.ADDRESS -> return pointer
        WinRTProjectionCallSiteAbiCarrier.FLOAT32, WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> return null
        else -> Unit
    }
    val symbol = structReads.resolve(carrier) { suffix, type ->
        structFrame?.let {
            resolver.function(WINRT_NATIVE_STRUCT_SCRATCH_FRAME_FQ_NAME, "read${suffix}Carrier", emptyList(), type)
        }
    } ?: return null
    return builder.irCall(symbol).apply { arguments[0] = builder.irGet(frame) }
}

internal fun WinRTCallSiteRecipeLowering.emitComReferenceInput(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    recipe: WinRTProjectionCallSiteRecipe,
    value: IrExpression,
    pluginContext: IrPluginContext,
    continuation: (PreparedInput) -> IrExpression?,
): IrExpression? = when (recipe.referenceAccess) {
        WinRTProjectionCallSiteReferenceAccess.RAW_ADDRESS ->
            continuation(PreparedInput(listOf(value)))
        WinRTProjectionCallSiteReferenceAccess.RAW_COM_PTR ->
            continuation(PreparedInput(listOf(rawComPtrToAddress(builder, value) ?: return null)))
        WinRTProjectionCallSiteReferenceAccess.UNKNOWN_REFERENCE,
        WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE ->
            emitLeasedReferenceInput(builder, function, value, pluginContext, continuation)
        WinRTProjectionCallSiteReferenceAccess.MANAGED_INSPECTABLE -> null
        WinRTProjectionCallSiteReferenceAccess.PROJECTED_INTERFACE -> builder.irBlock(
            resultType = function.returnType,
        ) {
            val stableValue = irTemporary(
                value,
                nameHint = "projectedInput",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val typeHandleGetter = recipe.projectedTypeHandleSymbol ?: return null
            val typeHandleOwner = typeHandleGetter.owner.parent as? IrClass ?: return null
            val typeHandle = irTemporary(
                builder.irCall(typeHandleGetter).apply {
                    arguments[0] = builder.irGetObject(typeHandleOwner.symbol)
                },
                nameHint = "projectedTypeHandle",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val marshalerClass = winRTProjectionMarshalerAbiGetter.owner.parent as? IrClass
                ?: return null
            val isNullPointer = platformAbiIsNullPointer ?: return null
            val platformAbi = platformAbi ?: return null
            val nullPointer = platformAbiStaticProperty(builder, platformAbiNullPointerGetter)
                ?: return null
            val callClass = resolver.classSymbol(FqName(MANAGED_CALL)) ?: return null
            val callAbi = callClass.propertyGetter("abi") ?: return null
            val callType = callClass.owner.defaultType
            val marshalerType = marshalerClass.defaultType
            val nullableMarshalerType = marshalerType.makeNullable()
            val address = irTemporary(
                nullPointer,
                nameHint = "projectedAbi",
                isMutable = true,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val callLease = irTemporary(
                builder.irNull(callType.makeNullable()),
                nameHint = "managedProjectedCallLease",
                isMutable = true,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val ownedMarshaler = irTemporary(
                builder.irNull(nullableMarshalerType),
                nameHint = "ownedProjectedMarshaler",
                isMutable = true,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )

            val hooks = nativeInputHelpers?.projected
            val leasedReference = irTemporary(
                builder.irNull(if (hooks == null) reference.owner.defaultType.makeNullable() else pluginContext.irBuiltIns.anyNType),
                nameHint = "leasedProjectedReference",
                isMutable = true,
            )

            fun nonNullManagedValue(): IrExpression =
                builder.irAs(builder.irGet(stableValue), stableValue.type.makeNotNull())

            fun nonNullMarshaler(variable: IrVariable): IrExpression =
                builder.irAs(builder.irGet(variable), marshalerType)

            fun prepareNonNullInput(): IrExpression = builder.irBlock(
                resultType = pluginContext.irBuiltIns.unitType,
            ) {
                fun prepareManagedInput(): IrExpression = builder.irBlock(resultType = pluginContext.irBuiltIns.booleanType) {
                    +builder.irSet(callLease.symbol, resolver.topLevelCall(
                        builder, beginManagedProjectionCall, listOf(nonNullManagedValue(), builder.irGet(typeHandle)),
                    ))
                    +builder.irIfNull(
                        type = pluginContext.irBuiltIns.booleanType,
                        subject = builder.irGet(callLease),
                        thenPart = builder.irBlock(resultType = pluginContext.irBuiltIns.booleanType) {
                            +builder.irSet(address.symbol, resolver.topLevelCall(
                                builder, tryBorrowManagedProjectionAbiCold ?: tryBorrowWinRTManagedProjectionAbi,
                                listOf(nonNullManagedValue(), builder.irGet(typeHandle)),
                            ))
                            +builder.irCall(isNullPointer).apply {
                                arguments[0] = builder.irGetObject(platformAbi)
                                arguments[1] = builder.irGet(address)
                            }
                        },
                        elsePart = builder.irBlock(resultType = pluginContext.irBuiltIns.booleanType) {
                            +builder.irSet(address.symbol, resolver.memberCall(
                                builder, callAbi, builder.irAs(builder.irGet(callLease), callType), emptyList(),
                            ))
                            +builder.irBoolean(false)
                        },
                    )
                }

                val native = if (directCallBackend.supportsNativeRecipeThunks) nativeProjectionInput else null
                val needsReference = if (native != null) {
                    builder.irIfThenElse(
                        pluginContext.irBuiltIns.booleanType,
                        builder.irIs(builder.irGet(stableValue), native.owner.defaultType),
                        builder.irBoolean(true),
                        prepareManagedInput(),
                    )
                } else {
                    prepareManagedInput()
                }
                +builder.irIfThen(pluginContext.irBuiltIns.unitType, needsReference, builder.irBlock {
                    if (hooks != null) {
                        +builder.irSet(leasedReference.symbol, resolver.topLevelCall(builder, hooks.begin,
                            listOf(nonNullManagedValue(), builder.irGet(typeHandle))))
                        +builder.irSet(address.symbol, resolver.topLevelCall(builder, hooks.pointer,
                            listOf(builder.irGet(leasedReference))))
                        return@irBlock
                    }
                    val source = irTemporary(
                        resolver.topLevelCall(builder, projectedInterfaceReference,
                            listOf(nonNullManagedValue(), builder.irGet(typeHandle))),
                        nameHint = "projectedSourceReference",
                    )
                    val marshaler = irTemporary(
                        resolver.topLevelCall(builder, prepareProjectedInterfaceCall,
                            listOf(nonNullManagedValue(), builder.irGet(typeHandle), builder.irGet(source))),
                        nameHint = "projectedMarshaler",
                    )
                    +builder.irIfNull(
                        type = pluginContext.irBuiltIns.unitType,
                        subject = builder.irGet(marshaler),
                        thenPart = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                            +builder.irSet(leasedReference.symbol, builder.irGet(source))
                            val pointer = builder.irCall(comReferenceActivePointer).apply {
                                arguments[0] = builder.irAs(builder.irGet(source), reference.owner.defaultType)
                            }
                            +builder.irSet(address.symbol, rawComPtrToAddress(builder, pointer)
                                ?: abortCallSiteLowering())
                        },
                        elsePart = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                            +builder.irSet(ownedMarshaler.symbol, builder.irGet(marshaler))
                            +builder.irSet(address.symbol, resolver.memberCall(builder,
                                winRTProjectionMarshalerAbiGetter, nonNullMarshaler(marshaler), emptyList()))
                        },
                    )
                })
            }

            val fused = borrowDefaultPointer?.takeIf { nativeInspectableInput != null }?.let {
                irTemporary(resolver.topLevelCall(builder, it, listOf(builder.irGet(stableValue), builder.irGet(typeHandle))),
                    nameHint = "defaultLease")
            }
            val preparation = if (recipe.nullable) {
                builder.irIfNull(
                    type = pluginContext.irBuiltIns.unitType,
                    subject = builder.irGet(stableValue),
                    thenPart = builder.irUnit(),
                    elsePart = prepareNonNullInput(),
                )
            } else {
                prepareNonNullInput()
            }
            val downstream = continuation(
                PreparedInput(
                    abiValues = listOf(builder.irGet(address)),
                    keepAliveOwners = listOf(builder.irGet(stableValue)),
                ),
            ) ?: abortCallSiteLowering()
            val cleanup = hooks?.let {
                resolver.topLevelCall(builder, it.end, listOf(
                    builder.irGet(stableValue), builder.irGet(callLease), builder.irGet(leasedReference),
                ))
            } ?: endProjectedInterfaceCallJvm?.let { release ->
                resolver.topLevelCall(
                    builder, release,
                    listOf(builder.irGet(stableValue), builder.irGet(callLease),
                        builder.irGet(ownedMarshaler), builder.irGet(leasedReference)),
                )
            } ?: builder.irIfNull(
                type = pluginContext.irBuiltIns.unitType,
                subject = builder.irGet(callLease),
                thenPart = builder.irIfNull(
                    type = pluginContext.irBuiltIns.unitType,
                    subject = builder.irGet(ownedMarshaler),
                    thenPart = builder.irIfNull(
                        type = pluginContext.irBuiltIns.unitType,
                        subject = builder.irGet(leasedReference),
                        thenPart = builder.irUnit(),
                        elsePart = builder.irCall(comReferenceEndCall).apply {
                            arguments[0] = builder.irAs(builder.irGet(leasedReference), reference.owner.defaultType)
                        },
                    ),
                    elsePart = resolver.topLevelCall(
                        builder,
                        releaseWinRTProjectionCallMarshaler,
                        listOf(nonNullMarshaler(ownedMarshaler), builder.irGet(stableValue)),
                    ),
                ),
                elsePart = resolver.topLevelCall(
                    builder,
                    endManagedProjectionCall,
                    listOf(builder.irAs(builder.irGet(callLease), callType), nonNullManagedValue()),
                ),
            )
            +builder.irTry(
                type = function.returnType,
                tryResult = builder.irBlock(resultType = function.returnType) {
                    +if (fused == null) preparation else builder.irIfNull(
                        pluginContext.irBuiltIns.unitType, builder.irGet(fused), preparation,
                        builder.irSet(address.symbol, resolver.topLevelCall(builder,
                            nativeInspectableInput!!.pointer, listOf(builder.irGet(fused)))),
                    )
                    +downstream
                },
                catches = emptyList(),
                finallyExpression = if (fused == null) cleanup else builder.irIfNull(
                    pluginContext.irBuiltIns.unitType, builder.irGet(fused), cleanup,
                    resolver.topLevelCall(builder, nativeInspectableInput!!.end, listOf(builder.irGet(fused))),
                ),
            )
        }
        WinRTProjectionCallSiteReferenceAccess.PROJECTED_OBJECT -> builder.irBlock(
            resultType = function.returnType,
        ) {
            val hooks = projectedObjectInput ?: return null
            val lease = irTemporary(resolver.topLevelCall(builder, hooks.begin, listOf(value)), nameHint = "objectLease")
            val pointer = resolver.topLevelCall(builder, hooks.pointer, listOf(builder.irGet(lease)))
            +builder.irTry(
                type = function.returnType,
                tryResult = continuation(PreparedInput(listOf(pointer))) ?: abortCallSiteLowering(),
                catches = emptyList(),
                finallyExpression = resolver.topLevelCall(builder, hooks.end, listOf(builder.irGet(lease))),
            )
        }
        else -> null
    }

/** Hold a managed reference lease across the entire continuation, including failure. */
private fun WinRTCallSiteRecipeLowering.emitLeasedReferenceInput(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    value: IrExpression,
    pluginContext: IrPluginContext,
    continuation: (PreparedInput) -> IrExpression?,
): IrExpression = builder.irBlock(resultType = function.returnType) {
    val stable = irTemporary(value, nameHint = "inputReference")
    val acquired = irTemporary(builder.irBoolean(false), nameHint = "referenceLeaseAcquired", isMutable = true)
    val address = irTemporary(
        platformAbiStaticProperty(builder, platformAbiNullPointerGetter) ?: abortCallSiteLowering(),
        nameHint = "referenceAddress", isMutable = true,
    )
    fun owner() = builder.irAs(builder.irGet(stable), value.type.makeNotNull())
    val prepare = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
        +builder.irCall(comReferenceBeginCall).apply { arguments[0] = owner() }
        +builder.irSet(acquired.symbol, builder.irBoolean(true))
        +builder.irSet(address.symbol, rawComPtrToAddress(builder,
            builder.irCall(comReferenceActivePointer).apply { arguments[0] = owner() },
        ) ?: abortCallSiteLowering())
    }
    val downstream = continuation(PreparedInput(listOf(builder.irGet(address)))) ?: abortCallSiteLowering()
    +builder.irTry(
        type = function.returnType,
        tryResult = builder.irBlock(resultType = function.returnType) {
            +if (value.type.isNullable()) builder.irIfNull(
                type = pluginContext.irBuiltIns.unitType,
                subject = builder.irGet(stable), thenPart = builder.irUnit(), elsePart = prepare,
            ) else prepare
            +downstream
        },
        catches = emptyList(),
        finallyExpression = builder.irIfThen(pluginContext.irBuiltIns.unitType, builder.irGet(acquired),
            builder.irCall(comReferenceEndCall).apply { arguments[0] = owner() },
        ),
    )
}
