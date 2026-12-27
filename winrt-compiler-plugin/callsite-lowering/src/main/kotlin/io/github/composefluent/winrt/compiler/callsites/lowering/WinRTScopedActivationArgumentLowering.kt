@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.util.isSubtypeOfClass
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.ir.visitors.transformChildrenVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

private val runtimePackage = FqName("io.github.composefluent.winrt.runtime")
private val metadataType = FqName("$runtimePackage.WinRTMetadataType")
private val published = FqName("kotlin.PublishedApi")

private fun IrClass.isFinalProjection() =
    kind == ClassKind.CLASS && modality == Modality.FINAL && typeParameters.isEmpty() &&
        (getAnnotation(metadataType)?.arguments?.getOrNull(1) as? IrGetEnumValue)?.symbol?.owner?.name?.asString() == "RuntimeClass"

private tailrec fun IrExpression.freshArgument(): IrConstructorCall? = when {
    this is IrConstructorCall -> this
    this is IrTypeOperatorCall && operator == IrTypeOperator.IMPLICIT_CAST -> argument.freshArgument()
    else -> null
}

/** Only consume the constructor expression itself. A local, even one used just
 * once, may have exposed its wrapper before the call. */
internal fun lowerScopedActivationArguments(module: IrModuleFragment, plugin: IrPluginContext) {
    module.transformChildrenVoid(object : IrElementTransformerVoidWithContext() {
        override fun visitCall(expression: IrCall): IrExpression {
            val call = super.visitCall(expression) as IrCall
            if (call.arguments.size != 2 || call.type != plugin.irBuiltIns.unitType || call.superQualifierSymbol != null) return call
            val fresh = call.arguments[1]?.freshArgument() ?: return call
            val receiver = call.arguments[0] ?: return call
            val method = call.symbol.owner
            val owner = method.parent as? IrClass ?: return call
            if (!owner.isFinalProjection() || receiver.type.classOrNull != owner.symbol ||
                method.isSuspend || method.typeParameters.isNotEmpty() || method.parameters.size != 2 ||
                method.parameters[0].kind != IrParameterKind.DispatchReceiver ||
                method.parameters[1].kind != IrParameterKind.Regular || method.parameters[1].varargElementType != null ||
                method.returnType != plugin.irBuiltIns.unitType || method.origin == IrDeclarationOrigin.FAKE_OVERRIDE ||
                // Kotlin leaves overrides OPEN even on a final owner. Exact final dispatch still applies.
                (method.modality != Modality.FINAL && (method.modality != Modality.OPEN || method.overriddenSymbols.isEmpty()))) return call
            val input = method.abiContract() ?: return call
            val slot = input.fact("slot", -1)
            if (slot < 6 || input.fact("kind", "") != "default") return call
            val ctor = fresh.symbol.owner
            val type = ctor.parent as? IrClass ?: return call
            if (!type.isFinalProjection() || type.symbol != fresh.type.classOrNull || ctor.isPrimary ||
                ctor.parameters.size != fresh.arguments.size || fresh.arguments.any { it == null }) return call
            val activation = type.abiContract() ?: return call
            if (activation.fact("kind", "") != "activation" || activation.fact("factory", "") != "ActivationFactory" ||
                activation.fact("factorySlot", -1) != -1) return call
            val low = activation.fact("iidLow", 0L)
            val high = activation.fact("iidHigh", 0L)
            if (low == 0L && high == 0L) return call
            val parameter = method.parameters[1].type.classOrNull ?: return call
            val typed = when (input.fact("input", "")) {
                "inspectable" -> if (parameter == plugin.irBuiltIns.anyClass) false else return call
                "interface" -> {
                    if (input.fact("iidLow", 0L) != low || input.fact("iidHigh", 0L) != high ||
                        (parameter != type.symbol && (parameter.owner.kind != ClassKind.INTERFACE ||
                            !fresh.type.isSubtypeOfClass(parameter)))) return call
                    true
                }
                else -> return call
            }
            val factory = type.declarations.filterIsInstance<IrClass>().singleOrNull {
                it.kind == ClassKind.OBJECT && it.name.asString() == "ActivationFactory"
            } ?: return call
            val simple = fresh.arguments.isEmpty()
            val contract = ctor.abiContract()
            val entry = if (simple) "__winrtDirectFactory" else {
                if (contract == null || contract.fact("kind", "") != "factoryConstructor" || contract.fact("slot", -1) < 6) return call
                contract.fact("factory", "")
            }
            val access = factory.functions.singleOrNull { fn ->
                fn.name.asString() == entry && !fn.isSuspend && fn.typeParameters.isEmpty() &&
                    fn.getAnnotation(published) != null && fn.parameters.size == ctor.parameters.size + 1 &&
                    fn.parameters.first().kind == IrParameterKind.DispatchReceiver &&
                    ctor.parameters.indices.all { fn.parameters[it + 1].type == ctor.parameters[it].type }
            } ?: return call
            if (!simple) {
                val marker = access.abiContract() ?: return call
                if (marker.fact("kind", "") != "rawFactory" || marker.fact("slot", -1) != contract?.fact("slot", -1)) return call
            }
            val finder = plugin.finderForSource(currentFile)
            fun helper(name: String) = finder.findFunctions(CallableId(runtimePackage, Name.identifier(name))).singleOrNull()
            val invoke = helper("winRTInvokeObjectRawPointerSetter") ?: return call
            val release = helper("winRTReleaseActivation") ?: return call
            if (invoke.owner.parameters.size != 3 || invoke.owner.parameters[1].type != plugin.irBuiltIns.intType ||
                invoke.owner.returnType != call.type || release.owner.returnType != call.type) return call
            val base = invoke.owner.parameters.first().type.classOrNull ?: return call
            if (!receiver.type.isSubtypeOfClass(base) || !fresh.type.isSubtypeOfClass(base)) return call
            val activate = if (!simple) null else helper(
                if (typed) "winRTActivateRawDefaultInterface" else "winRTActivateRawInspectable"
            ) ?: return call
            if (activate != null && (activate.owner.parameters.size != (if (typed) 3 else 1) ||
                access.returnType != activate.owner.parameters.first().type ||
                activate.owner.parameters.drop(1).any { it.type != plugin.irBuiltIns.longType })) return call
            val rawType = activate?.owner?.returnType ?: access.returnType
            if (rawType.classFqName != FqName("$runtimePackage.RawAddress") ||
                release.owner.parameters.singleOrNull()?.type != rawType || invoke.owner.parameters.getOrNull(2)?.type != rawType) return call
            val scope = currentScope?.scope?.scopeOwnerSymbol ?: return call
            return DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset).irBlock(resultType = call.type) {
                val target = irTemporary(receiver, "target")
                val args = fresh.arguments.map { irTemporary(checkNotNull(it), "argument") }
                val factoryCall = irCall(access.symbol).apply {
                    arguments[0] = irGetObject(factory.symbol)
                    args.forEachIndexed { index, arg -> arguments[index + 1] = irGet(arg) }
                }
                val raw = irTemporary(if (activate == null) factoryCall else irCall(activate).apply {
                    arguments[0] = factoryCall
                    if (typed) {
                        arguments[1] = irLong(low)
                        arguments[2] = irLong(high)
                    }
                }, "ownedActivation")
                +irTry(call.type, irCall(invoke).apply {
                    arguments[0] = irGet(target)
                    arguments[1] = irInt(slot)
                    arguments[2] = irGet(raw)
                }, emptyList(), irCall(release).apply { arguments[0] = irGet(raw) })
            }
        }
    })
}
