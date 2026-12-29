@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.visitors.*
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

private const val RUNTIME = "io.github.composefluent.winrt.runtime"

// Older projections have both objects. Prefer the dedicated factory in that case.
internal fun IrClass.activationFactoryOwner(): IrClass? {
    val objects = declarations.filterIsInstance<IrClass>().filter { it.kind == ClassKind.OBJECT }
    return objects.singleOrNull { it.name.asString() == "ActivationFactory" }
        ?: objects.singleOrNull { it.isCompanion && it.name.asString() == "Metadata" }
}

// Only the delegating call can assume immediate registration.
internal fun lowerPublishingConstructors(module: IrModuleFragment, plugin: IrPluginContext) {
    for (file in module.files) {
        for (owner in file.declarations.filterIsInstance<IrClass>()) {
            if (owner.modality != Modality.FINAL || owner.getAnnotation(FqName("$RUNTIME.WinRTMetadataType")) == null) continue
            val primary = owner.primaryConstructor ?: continue
            if (primary.parameters.getOrNull(1)?.name?.asString() != "__winrtRegisterIdentity") continue
            val fused = primary.parameters.getOrNull(2)?.name?.asString() == "__winrtBits"
            if (!owner.hasIdentityRegistration()) continue
            val factory = owner.activationFactoryOwner() ?: continue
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
                if (publication.symbol.owner !== primary || (publication.arguments[1] as? IrConst)?.value != true) continue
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
                        val name = if (fused && helper == "winRTAdoptForPublication") "winRTAdoptFusedAgile" else helper
                        val id = CallableId(FqName(RUNTIME), Name.identifier(name))
                        val symbol = plugin.finderForSource(file).findFunctions(id).singleOrNull {
                            it.owner.parameters.size == expression.arguments.size
                        } ?: return expression
                        val expected = if (fused) plugin.irBuiltIns.longType else expression.type
                        if (symbol.owner.returnType != expected ||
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
                val caller = DeclarationIrBuilder(plugin, constructor.symbol)
                val invoke = caller.irCall(copy.symbol).apply {
                    call.arguments.forEachIndexed { index, arg -> arguments[index] = arg }
                }
                if (!fused) {
                    delegation.arguments[0] = invoke
                    continue
                }
                // Retype the generated result temporaries along with their try/finally
                // expressions. The copied factory still owns all argument cleanup.
                val old = copy.returnType
                val bits = plugin.irBuiltIns.longType
                copy.returnType = bits
                invoke.type = bits
                copy.transformChildrenVoid(object : IrElementTransformerVoid() {
                    // Inline markers are wrapped in kotlin.run. Its lambda and type
                    // argument must agree with the new result before backend inlining.
                    override fun visitCall(expression: IrCall): IrExpression {
                        if (expression.type == old && expression.symbol.owner.name.asString() == "run") {
                            val lambda = expression.arguments.singleOrNull() as? IrFunctionExpression
                            if (lambda != null && lambda.function.returnType == old) {
                                expression.typeArguments[0] = bits
                                lambda.function.returnType = bits
                                lambda.type = requireNotNull(lambda.type.classOrNull).typeWith(bits)
                            }
                        }
                        return super.visitCall(expression)
                    }

                    override fun visitVariable(declaration: IrVariable): IrStatement {
                        if (declaration.type == old) declaration.type = bits
                        return super.visitVariable(declaration)
                    }
                    override fun visitExpression(expression: IrExpression): IrExpression {
                        if (expression.type == old) expression.type = bits
                        return super.visitExpression(expression)
                    }
                })
                (constructor.body as IrBlockBody).statements[0] = caller.irDelegatingConstructorCall(primary).apply {
                    arguments[0] = caller.irNull(primary.parameters[0].type)
                    arguments[1] = caller.irBoolean(true)
                    arguments[2] = invoke
                    arguments[3] = caller.irBoolean(false)
                    arguments[4] = caller.irNull(primary.parameters[4].type)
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
            val name = expression.symbol.owner.fqNameWhenAvailable?.asString()
            if (name == "$RUNTIME.ComWrappersSupport.registerRuntimeClassWrapper" ||
                name == "$RUNTIME.ComWrappersSupport.registerFusedRuntimeClassWrapper"
            ) registered = true
        }
    })
    return registered
}
