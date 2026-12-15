@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irEquals
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irLong
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.builders.irTry
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.symbols.IrSymbol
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

private val activationGetter = FqName("io.github.composefluent.winrt.runtime.WinRTActivationInt32Getter")
private val beginActivation = CallableId(activationGetter.parent(), Name.identifier("beginTemporaryActivation"))
private val endActivation = CallableId(activationGetter.parent(), Name.identifier("endTemporaryActivation"))

/** Supply a real owner before the original getter. Only the identity entry may be withdrawn. */
private fun IrCall.lowerActivatedGetter(
    plugin: IrPluginContext,
    file: IrFile,
    scope: IrSymbol?,
    fresh: IrConstructorCall,
): IrExpression? {
    if (scope == null || fresh.symbol.owner.parameters.isNotEmpty() || fresh.arguments.isNotEmpty()) return null
    val owner = symbol.owner.parent as? IrClass ?: return null
    if (fresh.symbol.owner.parent != owner || owner.typeParameters.isNotEmpty()) return null
    val factory = owner.declarations.filterIsInstance<IrClass>().singleOrNull {
        it.name.asString() == "ActivationFactory" && it.kind == ClassKind.OBJECT
    } ?: return null
    val activate = factory.functions.singleOrNull {
        it.name.asString() == "__winrtActivateUnpublished" && it.returnType == fresh.type &&
            it.parameters.singleOrNull()?.kind == IrParameterKind.DispatchReceiver &&
            !it.isSuspend && it.typeParameters.isEmpty()
    } ?: return null
    val finder = plugin.finderForSource(file)
    val begin = finder.findFunctions(beginActivation).singleOrNull() ?: return null
    val end = finder.findFunctions(endActivation).singleOrNull() ?: return null
    val input = begin.owner.parameters.singleOrNull() ?: return null
    if (!fresh.type.isSubtypeOfClass(input.type.classOrNull ?: return null) ||
        begin.owner.returnType != plugin.irBuiltIns.longType || end.owner.returnType != plugin.irBuiltIns.unitType ||
        end.owner.parameters.size != 2 || end.owner.parameters[0].type != input.type ||
        end.owner.parameters[1].type != plugin.irBuiltIns.longType ||
        listOf(begin.owner, end.owner).any { f ->
            f.isSuspend || f.typeParameters.isNotEmpty() || f.parameters.any { it.kind != IrParameterKind.Regular }
        }
    ) return null
    val builder = DeclarationIrBuilder(plugin, scope, startOffset, endOffset)
    val getter = this
    return builder.irBlock(resultType = getter.type) {
        val receiver = irTemporary(builder.irCall(activate.symbol).apply {
            arguments[0] = builder.irGetObject(factory.symbol)
        }, "receiver")
        val key = irTemporary(builder.irCall(begin).apply { arguments[0] = builder.irGet(receiver) }, "registration")
        +builder.irTry(
            type = getter.type,
            tryResult = getter.apply { arguments[0] = builder.irGet(receiver) },
            catches = emptyList(),
            finallyExpression = builder.irCall(end).apply {
                arguments[0] = builder.irGet(receiver)
                arguments[1] = builder.irGet(key)
            },
        )
    }
}

/** Like C++/WinRT's consume shim, borrow the secondary interface for this full expression. */
internal fun lowerFreshSecondaryGetters(module: IrModuleFragment, plugin: IrPluginContext) {
    val toInt = plugin.irBuiltIns.longClass.owner.functions.single { it.name.asString() == "toInt" }.symbol
    module.transformChildrenVoid(object : IrElementTransformerVoidWithContext() {
        override fun visitCall(expression: IrCall): IrExpression {
            val call = super.visitCall(expression) as IrCall
            val target = call.symbol.owner
            if (call.type != plugin.irBuiltIns.intType || call.arguments.singleOrNull() !is IrConstructorCall) return call
            val fresh = call.finalGetterReceiver() as? IrConstructorCall ?: return call
            if (target.getAnnotation(activationGetter) != null) {
                return call.lowerActivatedGetter(plugin, currentFile, currentScope?.scope?.scopeOwnerSymbol, fresh) ?: call
            }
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
