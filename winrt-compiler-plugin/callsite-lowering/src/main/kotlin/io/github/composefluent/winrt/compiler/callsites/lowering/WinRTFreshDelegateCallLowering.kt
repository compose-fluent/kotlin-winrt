@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import io.github.composefluent.winrt.compiler.callsites.WINRT_PROJECTION_CALL_SITE_ANNOTATION_FQ_NAME
import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.ir.inline
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrDeclaration
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrExpressionBody
import org.jetbrains.kotlin.ir.expressions.IrFunctionExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrRichFunctionReference
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.fileOrNull
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.transformChildrenVoid
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

/**
 * C++/WinRT constructs the concrete capture at the consume call. Keep that
 * first-publication fact through projection boundaries instead of rediscovering
 * it in a runtime cache. All ABI/lifetime emission still uses the shared recipe.
 */
internal fun lowerFreshDelegateProjectionCalls(
    module: IrModuleFragment,
    pluginContext: IrPluginContext,
    context: WinRTCallSiteLoweringContext,
    freshAdapters: Map<IrCall, FreshDelegateAdapter>,
): Set<IrSimpleFunction> {
    if (freshAdapters.isEmpty() || !context.directBackend.supportsNativeRecipeThunks) return emptySet()
    val declarations = mutableMapOf<IrFile, MutableList<IrDeclaration>>()
    val nativeFunctions = mutableSetOf<IrSimpleFunction>()
    module.transformChildrenVoid(object : IrElementTransformerVoidWithContext() {
        // An explicit handle can escape, be exported more than once, or retain a
        // weak COM identity. Elide it only when its sole observable operation is
        // transferring a typed reference, followed immediately by close.
        private val readsByFunction = mutableMapOf<IrFunction, Map<IrValueSymbol, Int>>()

        private fun transfer(handle: IrCall): IrExpression? {
            val create = handle.symbol.owner
            if (create.name.asString() != "createWinRTDelegateHandle" || handle.superQualifierSymbol != null ||
                handle.type.classFqName?.asString() != delegateHandleName) return null
            val sam = handle.arguments.singleOrNull() as? IrCall ?: return null
            val proof = freshAdapters[sam] ?: return null
            val delegate = sam.type.classOrNull?.owner ?: return null
            if (create.parent !== delegate) return null
            val metadata = delegate.getAnnotation(delegateTypeAnnotation) ?: return null
            val index = metadata.symbol.owner.parameters.indexOfFirst { it.name.asString() == "handleFactoryProperty" }
            val name = (metadata.arguments.getOrNull(index) as? IrConst)?.value as? String ?: return null
            val companion = delegate.declarations.filterIsInstance<IrClass>().singleOrNull { it.isCompanion } ?: return null
            val getter = companion.declarations.filterIsInstance<IrProperty>().singleOrNull { it.name.asString() == name }?.getter ?: return null
            val parent = currentScope?.scope?.scopeOwnerSymbol?.owner as? IrFunction ?: return null
            val file = parent.fileOrNull ?: return null
            val pending = declarations.getOrPut(file) { mutableListOf() }
            val packed = NativeDelegateCapturePlan.prepare(proof, pluginContext, context, file, pending.size)
            val factory = packed?.factoryGetter ?: getter.symbol
            val make = factory.owner.returnType.classOrNull?.owner?.functions?.singleOrNull {
                it.name.asString() == "createTransferredReference" && it.parameters.size == 2
            } ?: return null
            if (packed != null) {
                pending += packed.declarations
                nativeFunctions += packed.semantic
            }
            val builder = DeclarationIrBuilder(pluginContext, parent.symbol, handle.startOffset, handle.endOffset)
            return builder.irBlock(resultType = make.returnType) {
                // The original SAM (or its immutable capture) is evaluated first.
                val value = irTemporary(packed?.pack(builder) ?: sam, "delegateCapture")
                val prepared = irCall(factory).apply {
                    if (packed == null) arguments[0] = irGetObject(companion.symbol)
                }
                +irCall(make.symbol).apply {
                    arguments[0] = prepared
                    arguments[1] = irGet(value)
                }
            }
        }

        private fun lowerTransfers(statements: MutableList<IrStatement>) {
            for (index in statements.size - 3 downTo 0) {
                val handle = statements[index] as? IrVariable ?: continue
                val acquire = handle.initializer as? IrCall ?: continue
                if (handle.isVar || handle.type.classFqName?.asString() != delegateHandleName) continue
                val result = statements.getOrNull(index + 1) as? IrVariable ?: continue
                if (!isHandleCall(result.initializer, "createReference", handle.symbol) ||
                    !isHandleCall(statements.getOrNull(index + 2), "close", handle.symbol)) continue
                val parent = currentScope?.scope?.scopeOwnerSymbol?.owner as? IrFunction ?: continue
                if (readsByFunction.getOrPut(parent) { delegateHandleReads(parent) }[handle.symbol] != 2) continue
                val replacement = transfer(acquire) ?: continue
                result.initializer = replacement
                statements.removeAt(index + 2)
                statements.removeAt(index)
            }
        }

        override fun visitBlockBody(body: IrBlockBody): IrBlockBody {
            super.visitBlockBody(body)
            lowerTransfers(body.statements)
            return body
        }

        override fun visitContainerExpression(expression: IrContainerExpression): IrExpression {
            super.visitContainerExpression(expression)
            lowerTransfers(expression.statements)
            return expression
        }

        override fun visitCall(expression: IrCall): IrExpression {
            val call = super.visitCall(expression) as IrCall
            val target = call.symbol.owner
            if (target.name.asString() == "use" && target.isInline &&
                target.fqNameWhenAvailable?.asString() in closeableUseFunctions) {
                val handle = call.arguments.getOrNull(0) as? IrCall
                val lambda = when (val block = call.arguments.getOrNull(1)) {
                    is IrFunctionExpression -> block.function.takeIf { block.origin == IrStatementOrigin.LAMBDA }
                    is IrRichFunctionReference -> block.invokeFunction.takeIf {
                        block.origin == IrStatementOrigin.LAMBDA && block.reflectionTargetSymbol == null && block.boundValues.isEmpty()
                    }
                    else -> null
                }
                if (handle != null && lambda != null) {
                    val parameter = lambda.parameters.singleOrNull()
                    val value = when (val body = lambda.body) {
                        is IrExpressionBody -> body.expression
                        is IrBlockBody -> (body.statements.singleOrNull() as? IrReturn)
                            ?.takeIf { it.returnTargetSymbol == lambda.symbol }?.value
                        else -> null
                    }
                    if (parameter != null && isHandleCall(value, "createReference", parameter.symbol)) {
                        transfer(handle)?.let { return it }
                    }
                }
            }
            val owner = target.parent as? IrClass ?: return call
            if (owner.modality != Modality.FINAL || target.typeParameters.isNotEmpty() ||
                owner.typeParameters.isNotEmpty() || call.superQualifierSymbol != null) return call
            val annotation = target.annotations.singleOrNull {
                it.type.classFqName?.asString() == WINRT_PROJECTION_CALL_SITE_ANNOTATION_FQ_NAME
            } ?: return call
            val slotIndex = annotation.symbol.owner.parameters.indexOfFirst { it.name.asString() == "directReceiverSlot" }
            val slot = (annotation.arguments.getOrNull(slotIndex) as? IrConst)?.value as? Int ?: return call
            if (slot < 3) return call
            val receiverIndex = target.parameters.indexOfFirst { it.kind == IrParameterKind.DispatchReceiver }
            val receiver = call.arguments.getOrNull(receiverIndex) ?: return call
            if (target.parameters.any { it.kind != IrParameterKind.Regular && it.kind != IrParameterKind.DispatchReceiver }) return call
            val parameters = target.parameters.filter { it.kind == IrParameterKind.Regular }
            val arguments = parameters.map { call.arguments[target.parameters.indexOf(it)] ?: return call }
            // A get-value, cast, conditional, callable reference or reused singleton
            // is not the construction expression proven by SAM lowering.
            val fresh = arguments.mapIndexedNotNull { index, argument ->
                (index + 2).takeIf {
                    argument is IrCall && argument in freshAdapters && parameters[index].type.classOrNull == argument.type.classOrNull
                }
            }.toSet()
            if (fresh.isEmpty()) return call
            val parent = currentScope?.scope?.scopeOwnerSymbol?.owner as? IrFunction ?: return call
            fun runtimeClass(name: String) = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.$name")).let { id ->
                parent.fileOrNull?.let { pluginContext.finderForSource(it).findClass(id) }
                    ?: pluginContext.finderForBuiltins().findClass(id)
            }
            val reference = runtimeClass("ComObjectReference") ?: return call
            val winrtObject = runtimeClass("IWinRTObject") ?: return call
            val getter = winrtObject.owner.declarations.filterIsInstance<IrProperty>()
                .singleOrNull { it.name.asString() == "nativeObject" }?.getter ?: return call
            val function = pluginContext.irFactory.buildFun {
                startOffset = call.startOffset
                endOffset = call.endOffset
                name = Name.special("<winrt-fresh-delegate-call>")
                visibility = DescriptorVisibilities.LOCAL
                origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
                returnType = call.type
            }.apply {
                this.parent = parent
                addValueParameter("instance", reference.owner.defaultType)
                addValueParameter("slot", pluginContext.irBuiltIns.intType)
                parameters.forEach { addValueParameter(it.name, it.type) }
            }
            val plan = context.planner.plan(function, annotation.callSiteMetadataForParameters(parameters))
            val recipes = context.recipeResolution.getOrNull() ?: return call
            val file = parent.fileOrNull ?: return call
            val pending = declarations.getOrPut(file) { mutableListOf() }
            val captures = fresh.mapNotNull { index ->
                val proof = freshAdapters[arguments[index - 2] as IrCall] ?: return@mapNotNull null
                NativeDelegateCapturePlan.prepare(proof, pluginContext, context, file, pending.size)?.let { capture ->
                    pending += capture.declarations
                    nativeFunctions += capture.semantic
                    function.parameters[index].type = pluginContext.irBuiltIns.longType
                    index to capture
                }
            }.toMap()
            check(recipes.lowerPlan(function, plan.descriptor, plan.callerOwnedConstructor, pluginContext, fresh,
                captures.mapValues { (_, capture) -> capture.factoryGetter })) {
                "Cannot lower proven fresh delegate call: ${recipes.lastFailureDetail}"
            }
            val builder = DeclarationIrBuilder(pluginContext, parent.symbol, call.startOffset, call.endOffset)
            return builder.irBlock(resultType = call.type) {
                // Preserve Kotlin receiver/argument evaluation. The nativeObject
                // getter belongs to the original method body, after all arguments.
                val receiverLocal = irTemporary(receiver, nameHint = "projectedReceiver", isMutable = false)
                val argumentLocals = arguments.mapIndexed { index, argument ->
                    irTemporary(captures[index + 2]?.pack(builder) ?: argument, nameHint = "projectedArgument$index", isMutable = false)
                }
                val native = irTemporary(builder.irCall(getter.symbol).apply {
                    this.arguments[0] = builder.irGet(receiverLocal)
                }, nameHint = "projectedNativeObject", isMutable = false)
                val slotLocal = irTemporary(builder.irInt(slot), nameHint = "projectedSlot", isMutable = false)
                // The synthesized function has a single consumer, including for a packed capture.
                +function.inline(target = parent, arguments = listOf(native, slotLocal) + argumentLocals, moveBody = true)
            }
        }
    })
    declarations.forEach { (file, additions) -> file.declarations += additions }
    return nativeFunctions
}

private const val delegateHandleName = "io.github.composefluent.winrt.runtime.WinRTDelegateHandle"
private val delegateTypeAnnotation = FqName("io.github.composefluent.winrt.runtime.WinRTDelegateType")
private val closeableUseFunctions = setOf("kotlin.use", "kotlin.io.use", "kotlin.jdk7.use")

private fun isHandleCall(element: IrElement?, name: String, variable: IrValueSymbol): Boolean {
    val call = element as? IrCall ?: return false
    val target = call.symbol.owner
    return target.name.asString() == name && (target.parent as? IrClass)?.fqNameWhenAvailable?.asString() == delegateHandleName &&
        call.superQualifierSymbol == null && (call.arguments.singleOrNull() as? IrGetValue)?.symbol == variable
}

private fun delegateHandleReads(function: IrFunction): Map<IrValueSymbol, Int> {
    val reads = mutableMapOf<IrValueSymbol, Int>()
    function.acceptChildrenVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
        override fun visitGetValue(expression: IrGetValue) {
            if (expression.type.classFqName?.asString() == delegateHandleName) {
                reads[expression.symbol] = (reads[expression.symbol] ?: 0) + 1
            }
        }
    })
    return reads
}
