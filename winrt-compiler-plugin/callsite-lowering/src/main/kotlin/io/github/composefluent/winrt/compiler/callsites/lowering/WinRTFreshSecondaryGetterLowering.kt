@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irEquals
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irLong
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isSubtypeOfClass
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.ir.visitors.transformChildrenVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

private val secondaryInt32Getter = FqName("io.github.composefluent.winrt.runtime.WinRTSecondaryInt32Getter")
private val readFresh = CallableId(secondaryInt32Getter.parent(), Name.identifier("tryReadFreshSecondaryInt32"))

/** Like C++/WinRT's consume shim, borrow the secondary interface for this full expression. */
internal fun lowerFreshSecondaryGetters(module: IrModuleFragment, plugin: IrPluginContext) {
    val toInt = plugin.irBuiltIns.longClass.owner.functions.single { it.name.asString() == "toInt" }.symbol
    module.transformChildrenVoid(object : IrElementTransformerVoidWithContext() {
        override fun visitCall(expression: IrCall): IrExpression {
            val call = super.visitCall(expression) as IrCall
            val target = call.symbol.owner
            val fresh = call.arguments.singleOrNull() as? IrConstructorCall ?: return call
            val owner = target.parent as? IrClass ?: return call
            if (owner.modality != Modality.FINAL || fresh.type.classOrNull != owner.symbol ||
                call.superQualifierSymbol != null || target.parameters.singleOrNull()?.kind != IrParameterKind.DispatchReceiver ||
                target.correspondingPropertySymbol?.owner?.getter != target || call.type != plugin.irBuiltIns.intType) return call
            val annotation = target.getAnnotation(secondaryInt32Getter) ?: return call
            val iid = (annotation.arguments[0] as? IrConst)?.value as? String ?: return call
            val slot = (annotation.arguments[1] as? IrConst)?.value as? Int ?: return call
            if (slot < 6) return call
            val (low, high) = runCatching { guidAbiWords(iid) }.getOrNull() ?: return call
            val helper = plugin.finderForSource(currentFile).findFunctions(readFresh).singleOrNull() ?: return call
            val receiverType = helper.owner.parameters.first().type.classOrNull ?: return call
            if (!fresh.type.isSubtypeOfClass(receiverType)) return call
            val scope = currentScope?.scope?.scopeOwnerSymbol ?: return call
            val builder = DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset)
            return builder.irBlock(resultType = call.type) {
                val receiver = irTemporary(fresh, "receiver")
                val result = irTemporary(irCall(helper).apply {
                    arguments[0] = irGet(receiver)
                    arguments[1] = irLong(low)
                    arguments[2] = irLong(high)
                    arguments[3] = irInt(slot)
                }, "scopedResult")
                +irIfThenElse(call.type, irEquals(irGet(result), irLong(Long.MIN_VALUE)),
                    call.apply { arguments[0] = irGet(receiver) },
                    irCall(toInt).apply { arguments[0] = irGet(result) })
            }
        }
    })
}
