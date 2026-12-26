@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.visitors.*
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

private const val RUNTIME = "io.github.composefluent.winrt.runtime"

// Specialize only the generated delegating call. ActivationFactory.activate() is
// public and also feeds temporary getters which can skip registration entirely.
internal fun lowerPublishingConstructors(module: IrModuleFragment, plugin: IrPluginContext) {
    for (file in module.files) {
        for (owner in file.declarations.filterIsInstance<IrClass>()) {
            if (owner.modality != Modality.FINAL || owner.getAnnotation(FqName("$RUNTIME.WinRTMetadataType")) == null) continue
            val primary = owner.primaryConstructor ?: continue
            if (primary.parameters.lastOrNull()?.name?.asString() != "__winrtRegisterIdentity") continue
            if (!owner.hasIdentityRegistration()) continue
            val factory = owner.declarations.filterIsInstance<IrClass>().singleOrNull {
                it.kind == ClassKind.OBJECT && it.name.asString() == "ActivationFactory"
            } ?: continue
            for (constructor in owner.constructors) {
                val delegation = constructor.delegation() ?: continue
                val call = delegation.arguments.firstOrNull() as? IrCall ?: continue
                val method = call.symbol.owner
                if (method.parent !== factory || method.body == null || method.typeParameters.isNotEmpty()) continue
                val target = delegation.symbol.owner
                val publication = if (target === primary) delegation else {
                    if (target.parent !== owner || target.parameters.lastOrNull()?.name?.asString() != "__winrtWrapper") continue
                    target.delegation() ?: continue
                }
                if (publication.symbol.owner !== primary || (publication.arguments.lastOrNull() as? IrConst)?.value != true) continue
                val copy = method.deepCopyWithSymbols(factory)
                val builder = DeclarationIrBuilder(plugin, copy.symbol)
                var replacements = 0
                copy.transformChildrenVoid(object : IrElementTransformerVoid() {
                    // The JVM scratch path checks the HRESULT before constructing the
                    // typed reference. Only the owned (RawComPtr, Guid, policy) shape matches.
                    override fun visitConstructorCall(expression: IrConstructorCall): IrExpression {
                        if (expression.symbol.owner.parentAsClass.fqNameWhenAvailable?.asString() ==
                            "$RUNTIME.InspectableReference"
                        ) return replace(expression, "winRTAdoptForPublication")
                        return super.visitConstructorCall(expression)
                    }

                    override fun visitCall(expression: IrCall): IrExpression {
                        val helper = when (expression.symbol.owner.fqNameWhenAvailable?.asString()) {
                            "$RUNTIME.ActivationFactoryReference.activateDefaultInstance" -> "winRTActivateForPublication"
                            "$RUNTIME.winRTAdoptInspectableFactoryResult" -> "winRTAdoptForPublication"
                            else -> return super.visitCall(expression)
                        }
                        return replace(expression, helper)
                    }

                    private fun replace(expression: IrFunctionAccessExpression, helper: String): IrExpression {
                        val id = CallableId(FqName(RUNTIME), Name.identifier(helper))
                        val symbol = plugin.finderForSource(file).findFunctions(id).singleOrNull {
                            it.owner.parameters.size == expression.arguments.size
                        } ?: return expression
                        if (symbol.owner.returnType != expression.type ||
                            symbol.owner.parameters.indices.any { expression.arguments[it]?.type != symbol.owner.parameters[it].type }
                        ) return expression
                        replacements++
                        return builder.irCall(symbol).apply {
                            expression.arguments.forEachIndexed { index, arg -> arguments[index] = arg }
                        }
                    }
                })
                if (replacements != 1) continue
                copy.name = Name.identifier("__winrtPublish_" + method.name.asString())
                copy.visibility = DescriptorVisibilities.PRIVATE
                factory.declarations += copy
                delegation.arguments[0] = DeclarationIrBuilder(plugin, constructor.symbol).irCall(copy.symbol).apply {
                    call.arguments.forEachIndexed { index, arg -> arguments[index] = arg }
                }
            }
        }
    }
}

private fun IrConstructor.delegation(): IrDelegatingConstructorCall? =
    (body as? IrBlockBody)?.statements?.firstOrNull() as? IrDelegatingConstructorCall

private fun IrClass.hasIdentityRegistration(): Boolean {
    val init = declarations.filterIsInstance<IrAnonymousInitializer>().firstOrNull() ?: return false
    var registered = false
    init.body.acceptChildrenVoid(object : IrVisitorVoid() {
        override fun visitElement(element: org.jetbrains.kotlin.ir.IrElement) = element.acceptChildrenVoid(this)
        override fun visitCall(expression: IrCall) {
            if (expression.symbol.owner.fqNameWhenAvailable?.asString() ==
                "$RUNTIME.ComWrappersSupport.registerRuntimeClassWrapper"
            ) registered = true
        }
    })
    return registered
}
