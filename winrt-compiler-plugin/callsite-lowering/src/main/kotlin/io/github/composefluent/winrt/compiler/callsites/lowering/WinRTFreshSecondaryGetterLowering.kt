@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Modality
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
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrVariable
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

private val fastAbiBases = FqName("io.github.composefluent.winrt.runtime.WinRTFastAbiBaseSlots")
private val fastAbiGetter = FqName("io.github.composefluent.winrt.runtime.WinRTFastAbiInt32Getter")
private val readFastAbi = CallableId(fastAbiGetter.parent(), Name.identifier("tryReadFreshFastAbiInt32"))

// Only the final, generated receiver knows the base-returning slots. Follow
// inherited declarations, never a Kotlin override or an explicit super call.
private fun IrCall.fastAbiSlots(fresh: IrConstructorCall): Pair<Int, Int>? {
    val owner = fresh.type.classOrNull?.owner ?: return null
    if (owner.modality != Modality.FINAL || superQualifierSymbol != null) return null
    val bases = owner.getAnnotation(fastAbiBases) ?: return null
    var getter = symbol.owner
    while (getter.origin == IrDeclarationOrigin.FAKE_OVERRIDE) {
        getter = getter.overriddenSymbols.singleOrNull {
            (it.owner.parent as? IrClass)?.kind == ClassKind.CLASS
        }?.owner ?: return null
    }
    val marker = getter.getAnnotation(fastAbiGetter) ?: return null
    val first = (bases.arguments[0] as? IrConst)?.value as? Int ?: return null
    val count = (bases.arguments[1] as? IrConst)?.value as? Int ?: return null
    val index = (marker.arguments[0] as? IrConst)?.value as? Int ?: return null
    val slot = (marker.arguments[1] as? IrConst)?.value as? Int ?: return null
    if (first < 6 || index !in 0 until count || index > Int.MAX_VALUE - first || slot < 6) return null
    return first + index to slot
}

private val publishedApi = FqName("kotlin.PublishedApi")
private val activationGetter = FqName("io.github.composefluent.winrt.runtime.WinRTActivationInt32Getter")
private val beginActivation = CallableId(activationGetter.parent(), Name.identifier("beginTemporaryActivation"))
private val endActivation = CallableId(activationGetter.parent(), Name.identifier("endTemporaryActivation"))
private val beginFastActivation = CallableId(activationGetter.parent(), Name.identifier("beginTemporaryObjectActivation"))
private val endFastActivation = CallableId(activationGetter.parent(), Name.identifier("endTemporaryObjectActivation"))

/** Supply a real owner before the original getter. Only the identity entry may be withdrawn. */
private fun IrCall.lowerActivatedGetter(
    plugin: IrPluginContext,
    file: IrFile,
    scope: IrSymbol?,
    fresh: IrConstructorCall,
    readScoped: ((IrVariable) -> IrExpression)? = null,
): IrExpression? {
    if (scope == null || fresh.symbol.owner.parameters.isNotEmpty() || fresh.arguments.isNotEmpty()) return null
    val owner = fresh.symbol.owner.parent as? IrClass ?: return null
    if (owner.typeParameters.isNotEmpty() || (readScoped == null && symbol.owner.parent != owner)) return null
    val fastAbi = owner.getAnnotation(fastAbiBases) != null
    val factory = owner.declarations.filterIsInstance<IrClass>().singleOrNull {
        it.name.asString() == "ActivationFactory" && it.kind == ClassKind.OBJECT
    } ?: return null
    val activate = factory.functions.singleOrNull {
        it.name.asString() == "__winrtActivateUnpublished" && it.returnType == fresh.type &&
            it.getAnnotation(publishedApi) != null &&
            it.parameters.singleOrNull()?.kind == IrParameterKind.DispatchReceiver &&
            !it.isSuspend && it.typeParameters.isEmpty()
    } ?: return null
    val finder = plugin.finderForSource(file)
    val begin = finder.findFunctions(if (fastAbi) beginFastActivation else beginActivation).singleOrNull() ?: return null
    val end = finder.findFunctions(if (fastAbi) endFastActivation else endActivation).singleOrNull() ?: return null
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
            tryResult = readScoped?.invoke(receiver) ?: getter.apply { arguments[0] = builder.irGet(receiver) },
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
            if (call.type != plugin.irBuiltIns.intType) return call
            val fresh = call.arguments.singleOrNull() as? IrConstructorCall ?: return call
            if (call.superQualifierSymbol != null) return call
            if (fresh.arguments.isEmpty() && fresh.symbol.owner.parameters.isEmpty()) {
                call.directActivation(plugin, currentFile, currentScope?.scope?.scopeOwnerSymbol, fresh)?.let { return it }
            }
            // The legacy scoped read below still constructs the complete receiver with all arguments.
            val base = call.fastAbiSlots(fresh)
            val iidWords: Pair<Long, Long>?
            val slot: Int
            if (base != null) {
                iidWords = null
                slot = base.second
            } else {
                if (call.finalGetterReceiver() !== fresh) return call
                if (target.getAnnotation(activationGetter) != null) {
                    return call.lowerActivatedGetter(plugin, currentFile, currentScope?.scope?.scopeOwnerSymbol, fresh) ?: call
                }
                val annotation = target.getAnnotation(secondaryInt32Getter) ?: return call
                val iid = (annotation.arguments[0] as? IrConst)?.value as? String ?: return call
                slot = (annotation.arguments[1] as? IrConst)?.value as? Int ?: return call
                if (slot < 6) return call
                iidWords = runCatching { guidAbiWords(iid) }.getOrNull() ?: return call
            }
            val entry = if (base == null) readFresh else readFastAbi
            val helper = plugin.finderForSource(currentFile).findFunctions(entry).singleOrNull() ?: return call
            val receiverType = helper.owner.parameters.first().type.classOrNull ?: return call
            if (!fresh.type.isSubtypeOfClass(receiverType)) return call
            val scope = currentScope?.scope?.scopeOwnerSymbol ?: return call
            val builder = DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset)
            fun read(receiver: IrVariable): IrExpression = builder.irBlock(resultType = call.type) {
                val result = irTemporary(irCall(helper).apply {
                    arguments[0] = irGet(receiver)
                    if (iidWords != null) {
                        arguments[1] = irLong(iidWords.first)
                        arguments[2] = irLong(iidWords.second)
                        arguments[3] = irInt(slot)
                    } else {
                        arguments[1] = irInt(checkNotNull(base).first)
                        arguments[2] = irInt(slot)
                    }
                }, "scopedResult")
                +irIfThenElse(call.type, irEquals(irGet(result), irLong(Long.MIN_VALUE)),
                    call.apply { arguments[0] = irGet(receiver) },
                    irCall(toInt).apply { arguments[0] = irGet(result) })
            }
            // Both reads retain their own call lease. Only a generated zero-argument
            // activation can scope the receiver's identity around that read.
            call.lowerActivatedGetter(plugin, currentFile, scope, fresh, ::read)?.let { return it }
            return builder.irBlock(resultType = call.type) {
                +read(irTemporary(fresh, "receiver"))
            }
        }
    })
}

// The constructor expression fixes the dynamic class, even for an open composable
// projection. A Kotlin subclass has neither the class contract nor its own factory.
private fun IrCall.directActivation(
    plugin: IrPluginContext, file: IrFile, scope: IrSymbol?, fresh: IrConstructorCall,
): IrExpression? {
    val owner = fresh.symbol.owner.parent as? IrClass ?: return null
    if (scope == null || owner.symbol != fresh.type.classOrNull || owner.typeParameters.isNotEmpty()) return null
    val activation = owner.abiContract() ?: return null
    if (activation.fact("kind", "") != "activation") return null
    var getter = symbol.owner
    while (getter.origin == IrDeclarationOrigin.FAKE_OVERRIDE) {
        getter = getter.overriddenSymbols.singleOrNull {
            (it.owner.parent as? IrClass)?.kind == ClassKind.CLASS
        }?.owner ?: return null
    }
    if (getter.correspondingPropertySymbol?.owner?.getter != getter) return null
    val marker = getter.abiContract() ?: return null
    val slot = marker.fact("slot", -1)
    if (slot < 6) return null
    var base = -1
    var iid = activation
    when (marker.fact("kind", "")) {
        "default" -> if (getter.parent != owner) return null
        "secondary" -> {
            if (getter.parent != owner) return null
            iid = marker
        }
        "fast" -> if (getter.parent != owner) {
            val index = marker.fact("hierarchyIndex", -1)
            val first = activation.fact("slot", -1)
            if (first < 6 || index !in 0 until activation.fact("baseCount", 0) || index > Int.MAX_VALUE - first) return null
            base = first + index
        }
        else -> return null
    }
    val factoryName = activation.fact("factory", "")
    val create = activation.fact("factorySlot", -1)
    if (if (factoryName == "ActivationFactory") create != -1 else factoryName != "ComposableFactory" || create < 6) return null
    val factory = owner.declarations.filterIsInstance<IrClass>().singleOrNull {
        it.kind == ClassKind.OBJECT && it.name.asString() == factoryName
    } ?: return null
    val access = factory.functions.singleOrNull {
        it.name.asString() == "__winrtDirectFactory" && it.getAnnotation(publishedApi) != null &&
            it.parameters.singleOrNull()?.kind == IrParameterKind.DispatchReceiver && !it.isSuspend
    } ?: return null
    val id = CallableId(activationGetter.parent(), Name.identifier("activateAndReadInt32"))
    val helper = plugin.finderForSource(file).findFunctions(id).singleOrNull() ?: return null
    if (helper.owner.parameters.size != 6 || helper.owner.parameters.first().type != access.returnType ||
        helper.owner.returnType != type) return null
    val builder = DeclarationIrBuilder(plugin, scope, startOffset, endOffset)
    return builder.irCall(helper).apply {
        arguments[0] = builder.irCall(access.symbol).apply { arguments[0] = builder.irGetObject(factory.symbol) }
        arguments[1] = builder.irLong(iid.fact("iidLow", 0L))
        arguments[2] = builder.irLong(iid.fact("iidHigh", 0L))
        arguments[3] = builder.irInt(create)
        arguments[4] = builder.irInt(base)
        arguments[5] = builder.irInt(slot)
    }
}
