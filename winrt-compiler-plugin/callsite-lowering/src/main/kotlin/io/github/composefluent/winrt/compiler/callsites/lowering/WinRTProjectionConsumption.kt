@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import io.github.composefluent.winrt.compiler.callsites.OwnedProjectionResult
import io.github.composefluent.winrt.compiler.callsites.OwnedProjectionResult.Use
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isNullable
import org.jetbrains.kotlin.ir.types.isSubtypeOfClass
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

private val contractName = FqName("io.github.composefluent.winrt.runtime.WinRTAbiContract")

internal fun org.jetbrains.kotlin.ir.declarations.IrAnnotationContainer.abiContract(): org.jetbrains.kotlin.ir.expressions.IrConstructorCall? {
    val marker = getAnnotation(contractName) ?: return null
    return marker.takeIf { it.fact("version", 1) == 1 }
}

internal inline fun <reified T> org.jetbrains.kotlin.ir.expressions.IrConstructorCall.fact(name: String, default: T): T {
    val index = symbol.owner.parameters.indexOfFirst { it.name.asString() == name }
    return (arguments.getOrNull(index) as? IrConst)?.value as? T ?: default
}

private val delegateGetter = FqName("io.github.composefluent.winrt.runtime.WinRTDelegateResultGetter")
private val vectorGetter = FqName("io.github.composefluent.winrt.runtime.WinRTMappedVectorResultGetter")
private val actionResultMethod = FqName("io.github.composefluent.winrt.runtime.WinRTAsyncActionResultMethod")
private val asyncResultMethod = FqName("io.github.composefluent.winrt.runtime.WinRTOwnedAsyncResult")
private val delegateType = FqName("io.github.composefluent.winrt.runtime.WinRTDelegateType")
private val readDelegateNull = CallableId(delegateGetter.parent(), Name.identifier("isTemporaryDelegateResultNull"))

/** Only final dispatch with the exact receiver type can bypass the Kotlin body. */
private fun IrCall.finalProjectionReceiver(input: OwnedProjectionResult.Scalar? = null): IrExpression? {
    val method = symbol.owner
    val owner = method.parent as? IrClass ?: return null
    val receiver = arguments.firstOrNull() ?: return null
    val arity = if (input == null) 1 else 2
    if (owner.modality != Modality.FINAL || receiver.type.classOrNull != owner.symbol || superQualifierSymbol != null ||
        method.parameters.size != arity || arguments.size != arity ||
        method.parameters[0].kind != IrParameterKind.DispatchReceiver) return null
    if (input != null) {
        val parameter = method.parameters[1]
        val argument = arguments[1] ?: return null
        if (parameter.kind != IrParameterKind.Regular || parameter.varargElementType != null ||
            parameter.type != argument.type || argument.type.isNullable() ||
            argument.type.classOrNull?.owner?.fqNameWhenAvailable?.asString() != input.kotlinName) return null
    }
    return receiver
}

internal fun IrCall.finalGetterReceiver(): IrExpression? {
    val getter = symbol.owner
    if (getter.correspondingPropertySymbol?.owner?.getter != getter) return null
    return finalProjectionReceiver()
}

internal class ProjectionConsumption(
    val result: OwnedProjectionResult,
    val receiver: IrExpression,
) {
    val slot: Int get() = result.slot
}

/** Cache declaration facts per compilation. Use sites and their IR nodes are never cached. */
internal class ProjectionConsumptionPlanner(private val native: Boolean, private val temporaryResults: Boolean = native) {
    private val producers = mutableMapOf<IrSimpleFunctionSymbol, OwnedProjectionResult?>()

    fun plan(call: IrCall, use: Use): ProjectionConsumption? {
        if (!call.type.isNullable() && use != Use.ReadSize && use != Use.Await) return null
        val symbol = call.symbol
        if (symbol.owner.annotations.isEmpty()) return null
        val result = if (symbol in producers) producers[symbol] else readProducer(symbol).also { producers[symbol] = it }
        if (result == null || !result.supports(use, temporaryResults && (native || use != Use.Discard))) return null
        val receiver = when (result) {
            is OwnedProjectionResult.Async -> call.finalProjectionReceiver(result.input)
            is OwnedProjectionResult.Vector, is OwnedProjectionResult.Delegate -> call.finalGetterReceiver()
        } ?: return null
        if (!native && result is OwnedProjectionResult.Delegate && call.type.classOrNull?.owner?.getAnnotation(delegateType) == null) return null
        return ProjectionConsumption(result, receiver)
    }

    private fun readProducer(symbol: IrSimpleFunctionSymbol): OwnedProjectionResult? {
        val body = symbol.owner
        if (body.isSuspend || body.typeParameters.isNotEmpty()) return null
        body.abiContract()?.let { marker ->
            val slot = OwnedProjectionResult.checkedSlot(marker.fact("slot", -1)) ?: return null
            when (val kind = marker.fact("kind", "")) {
                "delegate" -> return OwnedProjectionResult.Delegate(slot)
                "vector", "view" -> {
                    val provider = marker.fact("readerProvider", "")
                    if ('.' !in provider) return null
                    return OwnedProjectionResult.Vector(slot, kind == "view", provider)
                }
                "async", "progress" -> return OwnedProjectionResult.async(slot, marker.fact("input", ""), marker.fact("output", ""))
            }
        }
        val delegate = body.getAnnotation(delegateGetter)
        val vector = body.getAnnotation(vectorGetter)
        val action = body.getAnnotation(actionResultMethod)
        val async = body.getAnnotation(asyncResultMethod)
        if (async != null) {
            if (delegate != null || vector != null || action != null || async.arguments.size != 3) return null
            return OwnedProjectionResult.async(
                (async.arguments[0] as? IrConst)?.value as? Int,
                (async.arguments[1] as? IrConst)?.value as? String ?: return null,
                (async.arguments[2] as? IrConst)?.value as? String ?: return null,
            )
        }
        if (delegate != null) {
            if (vector != null || action != null) return null
            val slot = (delegate.arguments.singleOrNull() as? IrConst)?.value as? Int
            return OwnedProjectionResult.Delegate(OwnedProjectionResult.checkedSlot(slot) ?: return null)
        }
        if (vector != null) {
            if (action != null || vector.arguments.size != 3) return null
            val slot = (vector.arguments[0] as? IrConst)?.value as? Int
            val view = (vector.arguments[1] as? IrConst)?.value as? Boolean ?: return null
            val provider = (vector.arguments[2] as? IrConst)?.value as? String ?: return null
            if ('.' !in provider) return null
            return OwnedProjectionResult.Vector(OwnedProjectionResult.checkedSlot(slot) ?: return null, view, provider)
        }
        val slot = (action?.arguments?.singleOrNull() as? IrConst)?.value as? Int
        return OwnedProjectionResult.async(slot, "", "")
    }
}

/** Match only Kotlin's built-in equality and identity comparisons with a literal null. */
internal fun IrCall.operandComparedToNull(plugin: IrPluginContext): IrExpression? {
    if (symbol != plugin.irBuiltIns.eqeqSymbol && symbol != plugin.irBuiltIns.eqeqeqSymbol) return null
    val left = arguments[0]
    val right = arguments[1]
    return when {
        left is IrConst && left.value == null -> right
        right is IrConst && right.value == null -> left
        else -> null
    }
}

/** The backend supplies a helper that consumes the getter's one owned result, including on failure. */
internal fun IrCall.lowerDelegateNullTest(
    planner: ProjectionConsumptionPlanner,
    use: Use,
    plugin: IrPluginContext,
    file: IrFile,
    scope: IrSymbol?,
): IrExpression? {
    // A non-null getter can throw for S_OK and a null pointer. Keep that check observable.
    if (scope == null) return null
    val plan = planner.plan(this, use) ?: return null
    val receiver = plan.receiver
    val helper = plugin.finderForSource(file).findFunctions(readDelegateNull).singleOrNull() ?: return null
    val parameters = helper.owner.parameters
    if (parameters.size != 2 || parameters.any { it.kind != IrParameterKind.Regular } ||
        parameters[1].type != plugin.irBuiltIns.intType || helper.owner.returnType != plugin.irBuiltIns.booleanType ||
        helper.owner.typeParameters.isNotEmpty() || helper.owner.isSuspend) return null
    val receiverClass = parameters[0].type.classOrNull ?: return null
    if (!receiver.type.isSubtypeOfClass(receiverClass)) return null
    val builder = DeclarationIrBuilder(plugin, scope, startOffset, endOffset)
    return builder.irCall(helper).apply {
        arguments[0] = receiver
        arguments[1] = builder.irInt(plan.slot)
    }
}
