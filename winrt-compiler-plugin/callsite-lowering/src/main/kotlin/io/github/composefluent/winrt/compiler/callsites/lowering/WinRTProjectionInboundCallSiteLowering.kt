@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.compiler.callsites.lowering

import io.github.composefluent.winrt.compiler.callsites.WINRT_PROJECTION_INBOUND_CALL_SITE_ANNOTATION_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.WINRT_PROJECTION_INBOUND_ENTRY_POINT_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.WINRT_PROJECTION_PARAMETER_ANNOTATION_FQ_NAME
import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.backend.jvm.lower.getFileClassInfo
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.builders.irAnnotation
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irCallWithSubstitutedType
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.builders.irTry
import org.jetbrains.kotlin.ir.builders.irUnit
import org.jetbrains.kotlin.ir.declarations.IrDeclaration
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrDeclarationParent
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.declarations.impl.IrVariableImpl
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrCatch
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrFunctionReference
import org.jetbrains.kotlin.ir.expressions.IrRichFunctionReference
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrFunctionExpression
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrExpressionBody
import org.jetbrains.kotlin.ir.expressions.IrFunctionAccessExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.impl.IrCatchImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionReferenceImpl
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.impl.IrVariableSymbolImpl
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.constructors
import org.jetbrains.kotlin.ir.util.substitute
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.transformChildrenVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import java.security.MessageDigest
import java.util.Collections
import java.util.WeakHashMap

internal fun lowerWinRTProjectionInboundCallSites(
    moduleFragment: IrModuleFragment,
    pluginContext: org.jetbrains.kotlin.backend.common.extensions.IrPluginContext,
    context: WinRTCallSiteLoweringContext,
    nativeCaptureFunctions: Set<IrSimpleFunction> = emptySet(),
) {
    val semanticFunctions = mutableListOf<IrSimpleFunction>()
    val markers = mutableListOf<IrCall>()
    moduleFragment.acceptChildrenVoid(
        object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                element.acceptChildrenVoid(this)
            }

            override fun visitCall(expression: IrCall) {
                if (expression.symbol.owner.fqNameWhenAvailable?.asString() == WINRT_PROJECTION_INBOUND_ENTRY_POINT_FQ_NAME) {
                    markers += expression
                }
                super.visitCall(expression)
            }

            override fun visitSimpleFunction(declaration: IrSimpleFunction) {
                if (declaration.annotations.any(::isInboundCallSiteAnnotation)) {
                    semanticFunctions += declaration
                }
                super.visitSimpleFunction(declaration)
            }
        },
    )
    if (semanticFunctions.isEmpty()) {
        if (markers.isNotEmpty()) pluginContext.reportInboundMarkerError(
            "requires a reference to a local @WinRTProjectionInboundCallSite function",
        )
        return
    }

    val planner = runCatching { context.planner }.getOrElse { failure ->
        pluginContext.reportInboundError(semanticFunctions.first(), "has invalid ABI metadata: ${failure.message}")
        return
    }
    val recipeLowering = context.recipeResolution.getOrElse { failure ->
        semanticFunctions.forEach { function ->
            pluginContext.reportInboundError(
                function,
                "cannot resolve typed inbound recipe symbols: ${failure.message}",
            )
        }
        return
    } ?: run {
        semanticFunctions.forEach { function ->
            pluginContext.reportInboundError(function, "cannot resolve typed inbound recipe symbols")
        }
        return
    }
    val symbols = InboundRuntimeSymbols.create(pluginContext, semanticFunctions.first().containingFile())
    if (symbols == null) {
        semanticFunctions.forEach { function ->
            pluginContext.reportInboundError(function, "cannot resolve inbound runtime symbols")
        }
        return
    }

    val entries = mutableMapOf<IrSimpleFunctionSymbol, IrSimpleFunction>()
    val requestedEntries = markers.mapNotNull {
        it.arguments.firstOrNull()?.unboundInboundTarget()
    }.toSet()
    semanticFunctions.forEach { function ->
        if (function in loweredInboundSemanticFunctions) return@forEach
        (if (function in nativeCaptureFunctions) null else validateDirectInboundCallSite(function, context.projectedTypes))?.let { detail ->
            pluginContext.reportInboundError(function, detail)
            return@forEach
        }
        val plan = runCatching { planDirectInboundCallSite(function, planner) }.getOrElse { failure ->
            pluginContext.reportInboundError(function, "has invalid inbound ABI metadata: ${failure.message}")
            return@forEach
        }
        if (plan == null) {
            pluginContext.reportInboundError(function, "does not have a directly composable single-carrier ABI shape")
            return@forEach
        }
        if (function !in nativeCaptureFunctions) lowerSemanticTodoToUnit(function, pluginContext)
        loweredInboundSemanticFunctions += function
        if (function.symbol !in requestedEntries) return@forEach
        val entry = synthesizeDirectInboundEntry(
            semantic = function,
            nativeCapture = function in nativeCaptureFunctions,
            plan = plan,
            symbols = symbols,
            recipeLowering = recipeLowering,
            pluginContext = pluginContext,
        )
        entries[function.symbol] = entry
    }

    val consumedAliases = mutableSetOf<IrVariable>()
    moduleFragment.transformChildrenVoid(
        object : IrElementTransformerVoidWithContext() {
            override fun visitCall(expression: IrCall): IrExpression {
                val transformed = super.visitCall(expression) as IrCall
                if (transformed.symbol.owner.fqNameWhenAvailable?.asString() != WINRT_PROJECTION_INBOUND_ENTRY_POINT_FQ_NAME) {
                    return transformed
                }
                val aliases = mutableSetOf<IrValueSymbol>()
                val entry = transformed.arguments.firstOrNull()?.unboundInboundTarget(aliases)?.let(entries::get)
                if (entry == null) {
                    pluginContext.reportInboundMarkerError(
                        "requires an unbound reference to a local @WinRTProjectionInboundCallSite function; " +
                            "only direct references and immutable local aliases are supported",
                    )
                    return transformed
                }
                consumedAliases += aliases.mapNotNull { it.owner as? IrVariable }
                return symbols.entryPointExpression(
                    builder = DeclarationIrBuilder(
                        pluginContext,
                        entry.symbol,
                        transformed.startOffset,
                        transformed.endOffset,
                    ),
                    entry = entry,
                    pluginContext = pluginContext,
                ) ?: run {
                    pluginContext.reportInboundMarkerError("cannot generate the ABI entry point for ${entry.name}")
                    transformed
                }
            }
        },
    )
    removeUnusedInboundAliases(moduleFragment, consumedAliases)
}

/** Remove only pure reference aliases consumed exclusively by markers; keep ordinary uses. */
private fun removeUnusedInboundAliases(module: IrModuleFragment, aliases: Set<IrVariable>) {
    if (aliases.isEmpty()) return
    val uses = mutableMapOf<IrVariable, Int>()
    module.acceptChildrenVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
        override fun visitGetValue(expression: IrGetValue) {
            val variable = expression.symbol.owner as? IrVariable ?: return
            if (variable in aliases) uses[variable] = uses.getOrDefault(variable, 0) + 1
        }
    })
    val pending = ArrayDeque(aliases.filter { uses.getOrDefault(it, 0) == 0 })
    val removed = mutableSetOf<IrVariable>()
    while (pending.isNotEmpty()) {
        val variable = pending.removeFirst()
        if (!removed.add(variable)) continue
        variable.initializer?.accept(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
            override fun visitGetValue(expression: IrGetValue) {
                val dependency = expression.symbol.owner as? IrVariable ?: return
                if (dependency !in aliases) return
                val remaining = uses.getValue(dependency) - 1
                uses[dependency] = remaining
                if (remaining == 0) pending.addLast(dependency)
            }
        }, null)
    }
    module.acceptChildrenVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
        override fun visitBlockBody(body: IrBlockBody) {
            body.statements.removeAll { it in removed }
            super.visitBlockBody(body)
        }
        override fun visitContainerExpression(expression: IrContainerExpression) {
            expression.statements.removeAll { it in removed }
            super.visitContainerExpression(expression)
        }
    })
}

private fun synthesizeDirectInboundEntry(
    semantic: IrSimpleFunction,
    nativeCapture: Boolean,
    plan: DirectInboundCallSitePlan,
    symbols: InboundRuntimeSymbols,
    recipeLowering: WinRTCallSiteRecipeLowering,
    pluginContext: org.jetbrains.kotlin.backend.common.extensions.IrPluginContext,
): IrSimpleFunction {
    val file = semantic.containingFile()
        ?: error("kotlin-winrt cannot locate the inbound CallSite file owner.")
    val entry = pluginContext.irFactory.buildFun {
        startOffset = semantic.startOffset
        endOffset = semantic.endOffset
        origin = IrDeclarationOrigin.DEFINED
        name = Name.identifier("kotlinWinRTInbound_${semantic.name.asString()}_${inboundSignatureId(semantic)}")
        visibility = symbols.entryVisibility
        returnType = pluginContext.irBuiltIns.intType
    }.apply {
        parent = file
        addValueParameter("thisWord", pluginContext.irBuiltIns.longType)
        plan.parameters.forEachIndexed { index, parameter ->
            addValueParameter("arg$index", parameter.recipe.abiCarriers.single().irType(pluginContext))
        }
        if (plan.result != null) {
            addValueParameter("resultAddress", symbols.resultAddressType)
        }
    }
    val builder = DeclarationIrBuilder(pluginContext, entry.symbol, semantic.startOffset, semantic.endOffset)
    val entryParameters = entry.parameters.filter { parameter -> parameter.kind == IrParameterKind.Regular }
    val thisWord = entryParameters.first()
    val semanticParameters = semantic.parameters.filter { parameter -> parameter.kind == IrParameterKind.Regular }
    val semanticTarget = semanticParameters.first()
    entry.body = builder.irBlockBody {
        val success = builder.irBlock(resultType = pluginContext.irBuiltIns.intType) {
            // Match cswinrt write_managed_method_call/write_out_initialize: the caller's
            // return slot must be empty even if target lookup, decoding or invocation fails.
            plan.result?.let { result ->
                val carrier = result.abiCarriers.single()
                +requireNotNull(symbols.writeResult(
                    builder = builder,
                    carrier = carrier,
                    resultAddress = builder.irGet(entryParameters.last()),
                    value = requireNotNull(recipeLowering.zeroValue(builder, symbols.resultValueType(carrier))),
                ))
            }
            val targetReader = if (nativeCapture) requireNotNull(symbols.nativeCaptureValue) else symbols.managedValue
            val managedValue = builder.irCall(targetReader).apply {
                arguments[0] = builder.irGet(thisWord)
                // The CCW was constructed for this projected interface. Preserve that invariant in
                // IR so Native does not check the interface once for a cast and again for dispatch.
                type = semanticTarget.type
            }
            val projectedTarget = irTemporary(
                managedValue,
                nameHint = "projectedTarget",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val projectedArguments = plan.parameters.mapIndexed { index, parameter ->
                irTemporary(
                    recipeLowering.decodeDirectInboundValue(
                        builder = builder,
                        recipe = parameter.recipe,
                        projectedType = parameter.parameter.type,
                        abiValue = builder.irGet(entryParameters[index + 1]),
                        pluginContext = pluginContext,
                    ) ?: error("kotlin-winrt cannot decode typed inbound parameter $index."),
                    nameHint = "projectedArg$index",
                    isMutable = false,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                )
            }
            val invocation = builder.irCall(semantic.symbol).apply {
                arguments[0] = builder.irGet(projectedTarget)
                projectedArguments.forEachIndexed { index, argument ->
                    arguments[index + 1] = builder.irGet(argument)
                }
            }
            if (plan.result == null) {
                +invocation
            } else {
                val result = irTemporary(
                    invocation,
                    nameHint = "projectedResult",
                    isMutable = false,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                )
                val resultAddress = entryParameters.last()
                +(
                    recipeLowering.emitDirectInboundResult(
                        builder = builder,
                        function = entry,
                        recipe = plan.result,
                        projectedValue = builder.irGet(result),
                        pluginContext = pluginContext,
                    ) { abiValue ->
                        symbols.writeResult(
                            builder = builder,
                            carrier = plan.result.abiCarriers.single(),
                            resultAddress = builder.irGet(resultAddress),
                            value = abiValue,
                        )
                    } ?: error("kotlin-winrt cannot encode and publish a typed inbound result.")
                )
            }
            if (plan.result == null) {
                +builder.irInt(0)
            }
        }
        +builder.irReturn(
            builder.irTry(
                type = pluginContext.irBuiltIns.intType,
                tryResult = success,
                catches = listOf(
                    catchThrowable(builder, entry, pluginContext) { failure ->
                        builder.irCall(symbols.failure).apply {
                            arguments[0] = builder.irGet(failure)
                        }
                    },
                ),
                finallyExpression = null,
            ),
        )
    }
    file.declarations += entry
    return entry
}

private data class DirectInboundCallSiteParameter(
    val parameter: IrValueParameter,
    val recipe: WinRTProjectionCallSiteRecipe,
)

private data class DirectInboundCallSitePlan(
    val parameters: List<DirectInboundCallSiteParameter>,
    val result: WinRTProjectionCallSiteRecipe?,
)

private fun planDirectInboundCallSite(
    function: IrSimpleFunction,
    planner: WinRTProjectionCallSitePlanner,
): DirectInboundCallSitePlan? {
    val parameters = function.parameters.filter { parameter -> parameter.kind == IrParameterKind.Regular }
    if (parameters.isEmpty()) return null
    val inboundMetadata = function.annotations.singleOrNull(::isInboundCallSiteAnnotation) ?: return null
    val projectedParameters = parameters.drop(1).map { parameter ->
        val parameterMetadata = parameter.annotations.singleOrNull { annotation ->
            annotation.type.classFqName?.asString() == WINRT_PROJECTION_PARAMETER_ANNOTATION_FQ_NAME
        } ?: return null
        val directionIndex = parameterMetadata.symbol.owner.parameters.indexOfFirst { it.name.asString() == "direction" }
        val directionArgument = parameterMetadata.arguments.getOrNull(directionIndex)
        val direction = (directionArgument as? org.jetbrains.kotlin.ir.expressions.IrGetEnumValue)
            ?.symbol?.owner?.name?.asString() ?: if (directionArgument == null) "IN" else "invalid"
        require(direction == "IN") {
            "parameter ${parameter.name} has unsupported inbound direction $direction; expected IN"
        }
        DirectInboundCallSiteParameter(
            parameter = parameter,
            recipe = planner.directInboundRecipe(
                type = parameter.type,
                abiType = parameterMetadata.stringArgument("abiType"),
                usage = RecipeUsage.BORROWED_OUTPUT,
            ) ?: return null,
        )
    }
    val result = if (function.returnType.classFqName == KOTLIN_UNIT_FQ_NAME) {
        null
    } else {
        planner.directInboundRecipe(
            type = function.returnType,
            abiType = inboundMetadata.stringArgument("returnAbiType"),
            usage = RecipeUsage.INPUT,
        ) ?: return null
    }
    return DirectInboundCallSitePlan(projectedParameters, result)
}

private class InboundRuntimeSymbols private constructor(
    val managedValue: IrSimpleFunctionSymbol,
    val nativeCaptureValue: IrSimpleFunctionSymbol?,
    val failure: IrSimpleFunctionSymbol,
    private val resultWriters: Map<WinRTProjectionCallSiteAbiCarrier, IrSimpleFunctionSymbol>,
    val resultAddressType: IrType,
    private val jvmEntryPoint: IrSimpleFunctionSymbol?,
    private val nativeEntryPoint: IrSimpleFunctionSymbol?,
    private val nativeStaticCFunctionOverloads: Map<Int, IrSimpleFunctionSymbol>,
) {
    // CsWinRT's Do_Abi_Invoke is private in its owning helper. Native staticCFunction
    // bridges can live in another generated file, where a synthesized file-private
    // entry gets a caller-file KLib signature and cannot be linked. Internal visibility
    // gives the bridge a stable module symbol without adding a source-level API.
    val entryVisibility
        get() = if (nativeEntryPoint != null) DescriptorVisibilities.INTERNAL else DescriptorVisibilities.PRIVATE

    fun resultValueType(carrier: WinRTProjectionCallSiteAbiCarrier): IrType =
        resultWriters.getValue(carrier).owner.parameters.last { it.kind == IrParameterKind.Regular }.type

    fun writeResult(
        builder: DeclarationIrBuilder,
        carrier: WinRTProjectionCallSiteAbiCarrier,
        resultAddress: IrExpression,
        value: IrExpression,
    ): IrExpression? = resultWriters[carrier]?.let { writer ->
        builder.irCall(writer).apply {
            arguments[0] = resultAddress
            arguments[1] = value
        }
    }

    fun entryPointExpression(
        builder: DeclarationIrBuilder,
        entry: IrSimpleFunction,
        pluginContext: org.jetbrains.kotlin.backend.common.extensions.IrPluginContext,
    ): IrExpression? {
        jvmEntryPoint?.let { helper ->
            val file = entry.containingFile() ?: return null
            val fileClass = file.getFileClassInfo()
            val ownerClassName = fileClass.fileClassFqName.asString()
            // Private multifile methods otherwise receive a backend-added file suffix.
            // Pin our generated name with the JVM's own annotation contract.
            val jvmName = FqName("kotlin.jvm.JvmName")
            if (fileClass.withJvmMultifileClass && entry.annotations.none { it.type.classFqName == jvmName }) {
                val constructor = pluginContext.finderForBuiltins().findClass(ClassId.topLevel(jvmName))
                    ?.owner?.constructors?.singleOrNull()?.symbol ?: return null
                entry.annotations += builder.irAnnotation(constructor).apply {
                    arguments[0] = builder.irString(entry.name.asString())
                }
            }
            return builder.irCall(helper).apply {
                arguments[0] = builder.irString(ownerClassName)
                arguments[1] = builder.irString(entry.name.asString())
                // lookup() is caller-sensitive: emit it here, never in the runtime helper.
                val handlesId = ClassId.topLevel(FqName("java.lang.invoke.MethodHandles"))
                val handles = pluginContext.finderForSource(file).findClass(handlesId)
                    ?: pluginContext.finderForBuiltins().findClass(handlesId)
                val lookup = handles?.owner?.declarations?.filterIsInstance<IrSimpleFunction>()
                    ?.singleOrNull {
                        it.name.asString() == "lookup" && it.parameters.isEmpty() &&
                            it.returnType.classFqName?.asString() == "java.lang.invoke.MethodHandles.Lookup"
                    } ?: return null
                arguments[2] = builder.irCall(lookup.symbol)
            }
        }
        nativeEntryPoint?.let { helper ->
            val signatureTypes = entry.parameters
                .filter { parameter -> parameter.kind == IrParameterKind.Regular }
                .map { parameter -> parameter.type } + entry.returnType
            val staticCFunction = nativeStaticCFunctionOverloads[signatureTypes.size - 1]
                ?: return null
            val functionType = pluginContext.irBuiltIns
                .functionN(signatureTypes.size - 1)
                .symbol
                .typeWith(signatureTypes)
            val functionReference = IrFunctionReferenceImpl(
                constructorIndicator = null,
                startOffset = entry.startOffset,
                endOffset = entry.endOffset,
                type = functionType,
                origin = null,
                symbol = entry.symbol,
                reflectionTarget = entry.symbol,
            ).apply {
                initializeTargetShapeFromSymbol()
            }
            val staticFunctionPointer = builder.irCallWithSubstitutedType(
                callee = staticCFunction,
                typeArguments = signatureTypes,
            ).apply {
                arguments[0] = functionReference
            }
            return builder.irCall(helper).apply {
                // Keep this intrinsic intact until Native interop lowering. The KLib
                // serializer can represent the callable reference, while the target
                // backend still owns the final C bridge and calling convention.
                arguments[0] = staticFunctionPointer
            }
        }
        return null
    }

    companion object {
        fun create(
            pluginContext: org.jetbrains.kotlin.backend.common.extensions.IrPluginContext,
            fromFile: IrFile?,
        ): InboundRuntimeSymbols? {
            val managedValue = pluginContext.findInboundFunctions(WINRT_MANAGED_VALUE_CALLABLE_ID, fromFile)
                .singleOrNull() ?: return null
            val failure = pluginContext.findInboundFunctions(WINRT_INBOUND_FAILURE_CALLABLE_ID, fromFile)
                .singleOrNull() ?: return null
            val resultWriters = WINRT_INBOUND_RESULT_WRITER_NAMES.mapValues { (_, functionName) ->
                pluginContext.findInboundFunctions(
                    CallableId(WINRT_RUNTIME_PACKAGE_FQ_NAME, Name.identifier(functionName)),
                    fromFile,
                ).singleOrNull() ?: return null
            }
            val resultAddressTypes = resultWriters.values.map { writer ->
                writer.owner.parameters
                    .firstOrNull { parameter -> parameter.kind == IrParameterKind.Regular }
                    ?.type ?: return null
            }
            val resultAddressType = resultAddressTypes.firstOrNull() ?: return null
            if (resultAddressTypes.any { candidate -> candidate != resultAddressType }) return null
            val jvmEntryPoint = pluginContext.findInboundFunctions(WINRT_JVM_ENTRY_POINT_CALLABLE_ID, fromFile)
                .singleOrNull { symbol ->
                    symbol.owner.parameters.count { it.kind == IrParameterKind.Regular } == 3
                }
            val nativeEntryPoint = pluginContext.findInboundFunctions(WINRT_NATIVE_ENTRY_POINT_CALLABLE_ID, fromFile)
                .singleOrNull()
            if (jvmEntryPoint == null && nativeEntryPoint == null) return null
            val nativeStaticCFunctionOverloads = if (nativeEntryPoint == null) {
                emptyMap()
            } else {
                pluginContext.findInboundFunctions(
                    WINRT_NATIVE_STATIC_C_FUNCTION_CALLABLE_ID,
                    fromFile,
                ).asSequence()
                    .filter { function ->
                        function.owner.parameters.count { parameter ->
                            parameter.kind == IrParameterKind.Regular
                        } == 1
                    }
                    .groupBy { function -> function.owner.typeParameters.size - 1 }
                    .mapNotNull { (arity, overloads) ->
                        overloads.singleOrNull()?.let { arity to it }
                    }
                    .toMap()
            }
            return InboundRuntimeSymbols(
                managedValue = managedValue,
                nativeCaptureValue = pluginContext.findInboundFunctions(
                    CallableId(WINRT_RUNTIME_PACKAGE_FQ_NAME, Name.identifier("winRTProjectionInboundNativeCapture")), fromFile,
                ).singleOrNull(),
                failure = failure,
                resultWriters = resultWriters,
                resultAddressType = resultAddressType,
                jvmEntryPoint = jvmEntryPoint,
                nativeEntryPoint = nativeEntryPoint,
                nativeStaticCFunctionOverloads = nativeStaticCFunctionOverloads,
            )
        }
    }
}

private fun lowerSemanticTodoToUnit(
    function: IrSimpleFunction,
    pluginContext: org.jetbrains.kotlin.backend.common.extensions.IrPluginContext,
) {
    val builder = DeclarationIrBuilder(pluginContext, function.symbol)
    val placeholder = requireNotNull(inboundPlaceholder(function))
    function.transformChildrenVoid(
        object : IrElementTransformerVoidWithContext() {
            override fun visitCall(expression: IrCall): IrExpression {
                if (expression === placeholder) {
                    return builder.irUnit()
                }
                return super.visitCall(expression)
            }
        },
    )
}

private fun validateDirectInboundCallSite(function: IrSimpleFunction, projectedTypes: WinRTProjectedTypeCanonicalizer): String? {
    if (function.parent !is IrFile || function.parameters.any { it.kind != IrParameterKind.Regular } || function.isSuspend) {
        return "inbound stub must be a non-suspend top-level function without receivers"
    }
    if (function.typeParameters.isNotEmpty()) return "inbound stub must not declare type parameters"
    val parameters = function.parameters.filter { parameter -> parameter.kind == IrParameterKind.Regular }
    if (parameters.isEmpty()) return "inbound stub must declare a projected target"
    if (parameters.first().type.isNullable()) return "inbound projected target must be non-null"
    val returnAbi = function.annotations.single(::isInboundCallSiteAnnotation).stringArgument("returnAbiType")
    if (function.returnType.classFqName == KOTLIN_UNIT_FQ_NAME && returnAbi.isNotBlank() &&
        projectedTypes.canonicalize(returnAbi) != KOTLIN_UNIT_FQ_NAME.asString()
    ) return "Unit inbound stub must not declare an ABI result $returnAbi"
    if (inboundPlaceholder(function) == null) {
        return "inbound stub must end with a Unit TODO() statement or a value.also { TODO() } placeholder"
    }
    return null
}

// Kotlin-specific source marker contract. CsWinRT emits the semantic invocation directly;
// only the terminal marker generated around that invocation may be removed here.
private fun inboundPlaceholder(function: IrSimpleFunction): IrCall? {
    fun unwrap(expression: IrExpression): IrExpression = when (expression) {
        is IrReturn -> unwrap(expression.value)
        is IrTypeOperatorCall -> unwrap(expression.argument)
        else -> expression
    }
    val terminal = when (val body = function.body) {
        is IrBlockBody -> body.statements.lastOrNull() as? IrExpression
        is IrExpressionBody -> body.expression
        else -> null
    }?.let(::unwrap) as? IrCall ?: return null
    fun IrCall.isTodo() = symbol.owner.fqNameWhenAvailable?.asString() == "kotlin.TODO"
    if (terminal.isTodo()) return terminal.takeIf { function.returnType.classFqName == KOTLIN_UNIT_FQ_NAME }
    if (terminal.symbol.owner.fqNameWhenAvailable?.asString() != "kotlin.also") return null
    val lambda = when (val argument = terminal.arguments.lastOrNull()) {
        is IrFunctionExpression -> argument.function
        is IrRichFunctionReference -> argument.invokeFunction.takeIf { argument.origin == IrStatementOrigin.LAMBDA }
        else -> null
    } ?: return null
    val statement = (lambda.body as? IrBlockBody)?.statements?.singleOrNull() as? IrExpression ?: return null
    return (unwrap(statement) as? IrCall)?.takeIf { it.isTodo() }
}

private fun WinRTProjectionCallSiteAbiCarrier.irType(
    pluginContext: org.jetbrains.kotlin.backend.common.extensions.IrPluginContext,
): IrType = when (this) {
    WinRTProjectionCallSiteAbiCarrier.ADDRESS -> pluginContext.irBuiltIns.longType
    WinRTProjectionCallSiteAbiCarrier.INT8 -> pluginContext.irBuiltIns.byteType
    WinRTProjectionCallSiteAbiCarrier.INT16 -> pluginContext.irBuiltIns.shortType
    WinRTProjectionCallSiteAbiCarrier.INT32 -> pluginContext.irBuiltIns.intType
    WinRTProjectionCallSiteAbiCarrier.INT64 -> pluginContext.irBuiltIns.longType
    WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> pluginContext.irBuiltIns.floatType
    WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> pluginContext.irBuiltIns.doubleType
}

private fun IrExpression.unboundInboundTarget(
    visited: MutableSet<IrValueSymbol> = mutableSetOf(),
): IrSimpleFunctionSymbol? = when (this) {
    is IrFunctionReference -> (symbol as? IrSimpleFunctionSymbol)?.takeIf { arguments.all { it == null } }
    is IrRichFunctionReference -> (reflectionTargetSymbol as? IrSimpleFunctionSymbol)?.takeIf { target ->
        boundValues.isEmpty() && !hasUnitConversion && !hasSuspendConversion && !hasVarargConversion &&
            invokeFunction.parameters.size == target.owner.parameters.size
    }
    is IrTypeOperatorCall -> argument.unboundInboundTarget(visited)
    is IrGetValue -> (symbol.owner as? IrVariable)?.takeIf { !it.isVar && visited.add(symbol) }
        ?.initializer?.unboundInboundTarget(visited)
    else -> null
}

// CsWinRT distinguishes Do_Abi entries by their semantic vtable method. Equal physical
// carriers do not make Int/UInt overloads (or their managed bodies) interchangeable.
private fun inboundSignatureId(function: IrSimpleFunction): String = MessageDigest.getInstance("SHA-256")
    .digest(function.symbol.callSiteSignature().toByteArray(Charsets.UTF_8))
    .take(16)
    .joinToString("") { "%02x".format(it.toInt() and 0xff) }

private fun org.jetbrains.kotlin.backend.common.extensions.IrPluginContext.reportInboundMarkerError(detail: String) {
    reportWinRTError("kotlin-winrt inbound entry point $detail.")
}

private fun isInboundCallSiteAnnotation(annotation: IrFunctionAccessExpression): Boolean =
    annotation.type.classFqName?.asString() == WINRT_PROJECTION_INBOUND_CALL_SITE_ANNOTATION_FQ_NAME

private fun IrFunctionAccessExpression.stringArgument(name: String): String {
    val index = symbol.owner.parameters.indexOfFirst { parameter -> parameter.name.asString() == name }
    require(index >= 0) { "annotation has no '$name' parameter" }
    val argument = arguments.getOrNull(index) ?: return ""
    return (argument as? org.jetbrains.kotlin.ir.expressions.IrConst)?.value as? String
        ?: error("annotation argument '$name' must be a constant string")
}

private fun catchThrowable(
    builder: DeclarationIrBuilder,
    function: IrSimpleFunction,
    pluginContext: org.jetbrains.kotlin.backend.common.extensions.IrPluginContext,
    result: (IrVariable) -> IrExpression,
): IrCatch {
    val parameter = IrVariableImpl(
        null,
        builder.startOffset,
        builder.endOffset,
        IrDeclarationOrigin.CATCH_PARAMETER,
        Name.identifier("failure"),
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

private tailrec fun IrDeclarationParent.containingFile(): IrFile? = when (this) {
    is IrFile -> this
    is IrDeclaration -> parent.containingFile()
    else -> null
}

private fun org.jetbrains.kotlin.backend.common.extensions.IrPluginContext.findInboundFunctions(
    callableId: CallableId,
    fromFile: IrFile?,
): Collection<IrSimpleFunctionSymbol> {
    val source = fromFile?.let { finderForSource(it).findFunctions(callableId) }.orEmpty()
    return source.ifEmpty { finderForBuiltins().findFunctions(callableId) }
}

private fun org.jetbrains.kotlin.backend.common.extensions.IrPluginContext.reportInboundError(
    function: IrSimpleFunction,
    detail: String,
) {
    reportWinRTError(
        "kotlin-winrt inbound call site ${function.fqNameWhenAvailable ?: function.name} $detail.",
    )
}

private val WINRT_RUNTIME_PACKAGE_FQ_NAME = FqName("io.github.composefluent.winrt.runtime")
private val WINRT_MANAGED_VALUE_CALLABLE_ID =
    CallableId(WINRT_RUNTIME_PACKAGE_FQ_NAME, Name.identifier("winRTProjectionInboundManagedValue"))
private val WINRT_INBOUND_FAILURE_CALLABLE_ID =
    CallableId(WINRT_RUNTIME_PACKAGE_FQ_NAME, Name.identifier("winRTProjectionInboundFailure"))
private val WINRT_JVM_ENTRY_POINT_CALLABLE_ID =
    CallableId(WINRT_RUNTIME_PACKAGE_FQ_NAME, Name.identifier("winRTJvmProjectionInboundEntryPoint"))
private val WINRT_NATIVE_ENTRY_POINT_CALLABLE_ID =
    CallableId(WINRT_RUNTIME_PACKAGE_FQ_NAME, Name.identifier("winRTNativeProjectionInboundEntryPoint"))
private val WINRT_NATIVE_STATIC_C_FUNCTION_CALLABLE_ID =
    CallableId(FqName("kotlinx.cinterop"), Name.identifier("staticCFunction"))
private val KOTLIN_UNIT_FQ_NAME = FqName("kotlin.Unit")

private val WINRT_INBOUND_RESULT_WRITER_NAMES = mapOf(
    WinRTProjectionCallSiteAbiCarrier.ADDRESS to "winRTProjectionInboundWriteAddress",
    WinRTProjectionCallSiteAbiCarrier.INT8 to "winRTProjectionInboundWriteInt8",
    WinRTProjectionCallSiteAbiCarrier.INT16 to "winRTProjectionInboundWriteInt16",
    WinRTProjectionCallSiteAbiCarrier.INT32 to "winRTProjectionInboundWriteInt32",
    WinRTProjectionCallSiteAbiCarrier.INT64 to "winRTProjectionInboundWriteInt64",
    WinRTProjectionCallSiteAbiCarrier.FLOAT32 to "winRTProjectionInboundWriteFloat32",
    WinRTProjectionCallSiteAbiCarrier.FLOAT64 to "winRTProjectionInboundWriteFloat64",
)

private val loweredInboundSemanticFunctions = Collections.synchronizedSet(
    Collections.newSetFromMap(WeakHashMap<IrSimpleFunction, Boolean>()),
)
