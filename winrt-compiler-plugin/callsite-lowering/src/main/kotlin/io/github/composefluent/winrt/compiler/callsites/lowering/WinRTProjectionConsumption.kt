@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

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
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isNullable
import org.jetbrains.kotlin.ir.types.isSubtypeOfClass
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

private val delegateGetter = FqName("io.github.composefluent.winrt.runtime.WinRTDelegateResultGetter")
private val delegateType = FqName("io.github.composefluent.winrt.runtime.WinRTDelegateType")
private val readDelegateNull = CallableId(delegateGetter.parent(), Name.identifier("isTemporaryDelegateResultNull"))

/** Only final dispatch with the exact receiver type can bypass the Kotlin body. */
internal fun IrCall.finalProjectionReceiver(): IrExpression? {
    val method = symbol.owner
    val owner = method.parent as? IrClass ?: return null
    val receiver = arguments.singleOrNull() ?: return null
    if (owner.modality != Modality.FINAL || receiver.type.classOrNull != owner.symbol || superQualifierSymbol != null ||
        method.parameters.singleOrNull()?.kind != IrParameterKind.DispatchReceiver) return null
    return receiver
}

internal fun IrCall.finalGetterReceiver(): IrExpression? {
    val getter = symbol.owner
    if (getter.correspondingPropertySymbol?.owner?.getter != getter) return null
    return finalProjectionReceiver()
}

internal fun IrCall.temporaryDelegateSlot(): Int? {
    val annotation = symbol.owner.getAnnotation(delegateGetter) ?: return null
    val slot = (annotation.arguments.singleOrNull() as? IrConst)?.value as? Int ?: return null
    return slot.takeIf { it >= 6 }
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

/** JVM only consumes a direct comparison of a declared WinRT delegate. */
internal fun IrCall.directDelegateComparedToNull(plugin: IrPluginContext): IrCall? {
    val getter = operandComparedToNull(plugin) as? IrCall ?: return null
    if (getter.type.classOrNull?.owner?.getAnnotation(delegateType) == null) return null
    return getter
}

/** The backend supplies a helper that consumes the getter's one owned result, including on failure. */
internal fun IrCall.lowerDelegateNullTest(
    plugin: IrPluginContext,
    file: IrFile,
    scope: IrSymbol?,
): IrExpression? {
    // A non-null getter can throw for S_OK and a null pointer. Keep that check observable.
    if (scope == null || !type.isNullable()) return null
    val slot = temporaryDelegateSlot() ?: return null
    val receiver = finalGetterReceiver() ?: return null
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
        arguments[1] = builder.irInt(slot)
    }
}
