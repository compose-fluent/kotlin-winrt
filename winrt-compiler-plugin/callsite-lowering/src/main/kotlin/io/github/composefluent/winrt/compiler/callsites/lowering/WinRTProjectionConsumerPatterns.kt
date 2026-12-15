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
private val actionAwait = FqName("io.github.composefluent.winrt.runtime.await")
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

/** Reapply the user's check to the nullable size. The helper does not implement !!. */
internal fun IrCall.vectorReceiverCheck(plugin: IrPluginContext): IrCall? {
    val getter = symbol.owner
    val property = getter.correspondingPropertySymbol?.owner ?: return null
    if (property.getter != getter || property.name.asString() != "size" || type != plugin.irBuiltIns.intType ||
        (getter.parent as? IrClass)?.fqNameWhenAvailable?.asString() !in collectionOwners) return null
    return receiverCheck(plugin, allowAssertion = false)
}

/** Only this marked await can take ownership of an action across suspension. */
internal fun IrCall.immediateActionResult(plugin: IrPluginContext): IrCall? {
    val await = symbol.owner
    if (!await.isSuspend || await.fqNameWhenAvailable != actionAwait || await.getAnnotation(actionAwaitMarker) == null ||
        await.typeParameters.isNotEmpty() || type != plugin.irBuiltIns.unitType) return null
    val extension = await.parameters.singleOrNull() ?: return null
    if (extension.kind != IrParameterKind.ExtensionReceiver || extension.type.isNullable()) return null
    val checked = arguments.singleOrNull() as? IrCall ?: return null
    if (checked.symbol.owner.fqNameWhenAvailable?.asString() != "kotlin.requireNotNull") return null
    return checked.arguments.singleOrNull() as? IrCall
}
