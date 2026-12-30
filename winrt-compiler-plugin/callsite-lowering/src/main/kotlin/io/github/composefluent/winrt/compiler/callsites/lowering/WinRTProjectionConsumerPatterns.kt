@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.types.isNullable
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.name.FqName

private val collectionOwners = setOf(
    "kotlin.collections.Collection", "kotlin.collections.MutableCollection",
    "kotlin.collections.List", "kotlin.collections.MutableList",
)
private val operationAwaitMarker = FqName("io.github.composefluent.winrt.runtime.WinRTImmediateOperationAwait")
private val asyncAwait = FqName("io.github.composefluent.winrt.runtime.await")
private val actionAwaitMarker = FqName("io.github.composefluent.winrt.runtime.WinRTImmediateActionAwait")

/** Only one argument may be evaluated. A custom message or any additional argument stays intact. */
private fun IrCall.receiverCheck(plugin: IrPluginContext, allowAssertion: Boolean): IrCall? {
    val check = arguments.singleOrNull() as? IrCall ?: return null
    if (check.arguments.size != 1) return null
    if (allowAssertion && check.symbol == plugin.irBuiltIns.checkNotNullSymbol &&
        check.origin == IrStatementOrigin.EXCLEXCL) return check
    return when (check.symbol.owner.fqNameWhenAvailable?.asString()) {
        "kotlin.requireNotNull", "kotlin.checkNotNull" -> check
        else -> null
    }
}

/** A temporary delegate is visible through Invoke, but cannot outlive the synchronous call. */
internal fun IrCall.isImmediateDelegateInvocation(): Boolean {
    val target = symbol.owner
    return target.isOperator && target.name.asString() == "invoke" && !target.isSuspend &&
        target.typeParameters.isEmpty() && superQualifierSymbol == null && arguments.size == 1 &&
        target.parameters.singleOrNull()?.kind == IrParameterKind.DispatchReceiver
}

internal fun IrCall.delegateReceiverCheck(plugin: IrPluginContext): IrCall? =
    if (isImmediateDelegateInvocation()) receiverCheck(plugin, allowAssertion = true) else null

/** Match either the legacy checked getter or a direct non-null collection getter. */
internal fun IrCall.vectorSizeReceiver(plugin: IrPluginContext): IrCall? {
    val getter = symbol.owner
    val property = getter.correspondingPropertySymbol?.owner ?: return null
    if (property.getter != getter || property.name.asString() != "size" || type != plugin.irBuiltIns.intType ||
        (getter.parent as? IrClass)?.fqNameWhenAvailable?.asString() !in collectionOwners) return null
    return arguments.singleOrNull() as? IrCall
}

internal fun IrCall.vectorReceiverCheck(plugin: IrPluginContext): IrCall? =
    receiverCheck(plugin, allowAssertion = false)

/** Only the marked library overloads may adopt an owned reference across suspension. */
internal fun IrCall.immediateAsyncResult(plugin: IrPluginContext): IrCall? {
    val await = symbol.owner
    if (!await.isSuspend || await.fqNameWhenAvailable != asyncAwait) return null
    val progress = await.abiContract()?.fact("kind", "")
    if (progress == "awaitProgressAction") {
        if (type != plugin.irBuiltIns.unitType || await.typeParameters.size != 1) return null
    } else if (progress == "awaitProgressOperation") {
        if (await.typeParameters.size != 2 || typeArguments.firstOrNull() != type || type.isNullable()) return null
    } else if (await.typeParameters.isEmpty()) {
        if (type != plugin.irBuiltIns.unitType || await.getAnnotation(actionAwaitMarker) == null) return null
    } else if (await.typeParameters.size != 1 || typeArguments.singleOrNull() != type || type.isNullable() ||
        await.getAnnotation(operationAwaitMarker) == null) return null
    val extension = await.parameters.singleOrNull() ?: return null
    if (extension.kind != IrParameterKind.ExtensionReceiver || extension.type.isNullable()) return null
    val receiver = arguments.singleOrNull() as? IrCall ?: return null
    if (receiver.symbol.owner.fqNameWhenAvailable?.asString() == "kotlin.requireNotNull") {
        return receiver.arguments.singleOrNull() as? IrCall
    }
    // The planner still requires a marked producer and exact final dispatch.
    return receiver.takeUnless { it.type.isNullable() }
}
