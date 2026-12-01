@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionReferenceImpl
import org.jetbrains.kotlin.ir.symbols.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.visitors.*
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

internal data class FreshDelegateAdapter(
    val call: IrCall,
    val lambda: IrSimpleFunction,
    val capturedValues: List<IrValueSymbol>,
    val hasOpenTypes: Boolean,
)

private data class NativeCaptureValue(
    val symbol: IrValueSymbol,
    val recipe: WinRTProjectionCallSiteRecipe,
    val offset: Int,
    val width: Int,
)

/** Only SAM and call-site lowering can establish this proof; no runtime shape guessing. */
internal class NativeDelegateCapturePlan private constructor(
    private val values: List<NativeCaptureValue>,
    private val pluginContext: IrPluginContext,
    private val recipes: WinRTCallSiteRecipeLowering,
    private val sourceFile: IrFile,
) {
    lateinit var factoryGetter: IrSimpleFunctionSymbol
        private set
    lateinit var semantic: IrSimpleFunction
        private set
    val declarations = mutableListOf<IrDeclaration>()

    private fun member(builder: DeclarationIrBuilder, receiver: IrExpression, name: String, vararg args: IrExpression): IrExpression {
        val method = receiver.type.classOrNull!!.owner.functions.single {
            it.name.asString() == name && it.parameters.count { p -> p.kind == IrParameterKind.Regular } == args.size &&
                it.parameters.filter { p -> p.kind == IrParameterKind.Regular }.zip(args).all { (p, arg) -> p.type == arg.type }
        }
        return builder.irCall(method.symbol).apply {
            arguments[0] = receiver
            args.forEachIndexed { index, arg -> arguments[index + 1] = arg }
        }
    }

    private fun helper(builder: DeclarationIrBuilder, name: String, value: IrExpression): IrExpression =
        builder.irCall(requireNotNull(runtimeFunction(name))).apply { arguments[0] = value }

    private fun runtimeFunction(name: String): IrSimpleFunctionSymbol? {
        val id = CallableId(FqName("io.github.composefluent.winrt.runtime"), Name.identifier(name))
        return pluginContext.finderForSource(sourceFile).findFunctions(id).ifEmpty {
            pluginContext.finderForBuiltins().findFunctions(id)
        }.singleOrNull()
    }

    private fun annotation(builder: DeclarationIrBuilder, name: String): IrAnnotation {
        val id = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.$name"))
        val type = pluginContext.finderForSource(sourceFile).findClass(id) ?: pluginContext.finderForBuiltins().findClass(id)
        return builder.irAnnotation(requireNotNull(type).owner.constructors.single().symbol)
    }

    fun pack(builder: DeclarationIrBuilder): IrExpression {
        var result: IrExpression? = null
        values.forEach { capture ->
            val abi = requireNotNull(recipes.encodeNativeCaptureValue(builder, capture.recipe, builder.irGet(capture.symbol.owner)))
            var bits = when (capture.recipe.valueCarrier!!) {
                WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> helper(builder, "winRTNativeCaptureFloatBits", abi)
                WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> helper(builder, "winRTNativeCaptureDoubleBits", abi)
                WinRTProjectionCallSiteAbiCarrier.INT64 -> abi
                else -> member(builder, abi, "toLong")
            }
            if (capture.width < 64) bits = member(builder, bits, "and", builder.irLong((1L shl capture.width) - 1L))
            if (capture.offset != 0) bits = member(builder, bits, "shl", builder.irInt(capture.offset))
            result = result?.let { member(builder, it, "or", bits) } ?: bits
        }
        return requireNotNull(result)
    }

    private fun unpack(builder: DeclarationIrBuilder, capture: NativeCaptureValue, payload: IrValueParameter): IrExpression {
        val bits = if (capture.offset == 0) builder.irGet(payload) else
            member(builder, builder.irGet(payload), "ushr", builder.irInt(capture.offset))
        val abi = when (capture.recipe.valueCarrier!!) {
            WinRTProjectionCallSiteAbiCarrier.INT8 -> member(builder, bits, "toByte")
            WinRTProjectionCallSiteAbiCarrier.INT16 -> member(builder, bits, "toShort")
            WinRTProjectionCallSiteAbiCarrier.INT32 -> member(builder, bits, "toInt")
            WinRTProjectionCallSiteAbiCarrier.INT64 -> bits
            WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> helper(builder, "winRTNativeCaptureBitsFloat", bits)
            WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> helper(builder, "winRTNativeCaptureBitsDouble", bits)
            WinRTProjectionCallSiteAbiCarrier.ADDRESS -> error("A native capture cannot own an address")
        }
        return requireNotNull(recipes.decodeNativeCaptureValue(builder, capture.recipe, capture.symbol.owner.type, abi))
    }

    private fun IrElement.replaceCaptures(builder: DeclarationIrBuilder, locals: Map<IrValueSymbol, IrVariable>) {
        transformChildrenVoid(object : IrElementTransformerVoid() {
            override fun visitGetValue(expression: IrGetValue): IrExpression =
                locals[expression.symbol]?.let { builder.irGet(it) } ?: expression
        })
    }

    private fun functionReference(function: IrSimpleFunction, type: IrType): IrFunctionReference = IrFunctionReferenceImpl(
        constructorIndicator = null, startOffset = function.startOffset, endOffset = function.endOffset,
        type = type, origin = null, symbol = function.symbol, reflectionTarget = function.symbol,
    ).apply { initializeTargetShapeFromSymbol() }

    private fun captureReturnByteWidth(proof: FreshDelegateAdapter): Int {
        val capture = values.singleOrNull() ?: return 0
        if (proof.lambda.parameters.isNotEmpty() || capture.offset != 0 ||
            capture.symbol.owner.type != proof.lambda.returnType) return 0
        // prepare() already proves a non-null primitive VALUE recipe. Reuse its
        // packing width instead of repeating the planner's type classification.
        // No statements, calls, conversions or control flow may be skipped.
        val expression = when (val body = proof.lambda.body) {
            is IrExpressionBody -> body.expression
            is IrBlockBody -> {
                val result = body.statements.singleOrNull() as? IrReturn ?: return 0
                if (result.returnTargetSymbol != proof.lambda.symbol) return 0
                result.value
            }
            else -> return 0
        }
        return if ((expression as? IrGetValue)?.symbol == capture.symbol) capture.width / 8 else 0
    }

    private fun initialize(proof: FreshDelegateAdapter, descriptor: IrProperty, companion: IrClass, ordinal: Int) {
        val suffix = "${descriptorFieldFileSuffix(sourceFile)}_$ordinal"
        val offset = proof.call.startOffset
        val endOffset = proof.call.endOffset
        semantic = proof.lambda.deepCopyWithSymbols(sourceFile).apply {
            name = Name.identifier("kotlinWinRTCaptureInvoke_$suffix")
            visibility = DescriptorVisibilities.PRIVATE
            origin = IrDeclarationOrigin.DEFINED
            val payload = addValueParameter("captureBits", pluginContext.irBuiltIns.longType)
            parameters = listOf(payload) + parameters.filter { it !== payload }
            val builder = DeclarationIrBuilder(pluginContext, symbol, offset, endOffset)
            annotations = listOf(annotation(builder, "WinRTProjectionInboundCallSite"))
            parameters.drop(1).forEach { it.annotations += annotation(builder, "WinRTProjectionParameter") }
            val original = requireNotNull(body)
            body = builder.irBlockBody {
                val locals = values.associate { capture -> capture.symbol to irTemporary(
                    unpack(builder, capture, payload), nameHint = "capture", isMutable = false,
                ) }
                original.replaceCaptures(builder, locals)
                when (original) {
                    is IrBlockBody -> original.statements.forEach { +it }
                    is IrExpressionBody -> +irReturn(original.expression)
                    else -> error("Unsupported native capture body")
                }
            }
            patchDeclarationParents(sourceFile)
        }
        val factoryId = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.WinRTNativeCaptureFactory"))
        val factory = requireNotNull(pluginContext.finderForSource(sourceFile).findClass(factoryId))
        val constructor = factory.owner.constructors.single()
        val materializerType = constructor.parameters.last().type
        val projectedId = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.WinRTProjectedDelegate"))
        val projected = requireNotNull(pluginContext.finderForSource(sourceFile).findClass(projectedId))
        val materializer = pluginContext.irFactory.buildFun {
            startOffset = offset
            this.endOffset = endOffset
            name = Name.identifier("kotlinWinRTCaptureMaterialize_$suffix")
            visibility = DescriptorVisibilities.PRIVATE
            origin = IrDeclarationOrigin.DEFINED
            returnType = projected.owner.defaultType
        }.apply {
            parent = sourceFile
            val payload = addValueParameter("captureBits", pluginContext.irBuiltIns.longType)
            val builder = DeclarationIrBuilder(pluginContext, symbol, offset, endOffset)
            body = builder.irBlockBody {
                val locals = values.associate { capture -> capture.symbol to irTemporary(
                    unpack(builder, capture, payload), nameHint = "capture", isMutable = false,
                ) }
                val adapter = proof.call.deepCopyWithSymbols(this@apply)
                adapter.replaceCaptures(builder, locals)
                +irReturn(adapter)
            }
            patchDeclarationParents(sourceFile)
        }
        val field = pluginContext.irFactory.buildField {
            startOffset = offset
            this.endOffset = endOffset
            name = Name.identifier("kotlinWinRTCaptureFactory_$suffix")
            visibility = DescriptorVisibilities.PRIVATE
            origin = IrDeclarationOrigin.DEFINED
            type = factory.owner.defaultType
            isFinal = true
            isStatic = true
        }.apply { parent = sourceFile }
        val builder = DeclarationIrBuilder(pluginContext, field.symbol, offset, endOffset)
        val descriptorValue = builder.irCall(requireNotNull(descriptor.getter).symbol).apply {
            arguments[0] = builder.irGetObject(companion.symbol)
        }
        val semanticType = pluginContext.irBuiltIns.functionN(semantic.parameters.size).symbol.typeWith(
            semantic.parameters.map { it.type } + semantic.returnType,
        )
        val entry = builder.irCall(requireNotNull(runtimeFunction("winRTProjectionInboundEntryPoint"))).apply {
            arguments[0] = functionReference(semantic, semanticType)
        }
        field.initializer = pluginContext.irFactory.createExpressionBody(builder.irCall(constructor.symbol).apply {
            arguments[0] = descriptorValue
            arguments[1] = entry
            // This factory and its materializer are static, and capture analysis
            // proved that per-call state is entirely contained in captureBits.
            arguments[2] = builder.irTrue()
            arguments[3] = builder.irInt(captureReturnByteWidth(proof))
            arguments[4] = functionReference(materializer, materializerType)
        })
        val property = staticDelegateProperty(pluginContext, sourceFile, field)
        factoryGetter = requireNotNull(property.getter).symbol
        declarations += listOf(semantic, materializer, property)
    }

    companion object {
        fun prepare(
            proof: FreshDelegateAdapter, pluginContext: IrPluginContext, context: WinRTCallSiteLoweringContext,
            sourceFile: IrFile, ordinal: Int,
        ): NativeDelegateCapturePlan? {
            if (proof.hasOpenTypes || proof.capturedValues.isEmpty() || proof.lambda.isSuspend ||
                proof.lambda.typeParameters.isNotEmpty() || proof.lambda.parameters.any { it.kind != IrParameterKind.Regular }) return null
            // External local functions and classes can capture state implicitly.
            // Cloning only this lambda would lose that environment; retain the normal SAM.
            val localFunctions = mutableSetOf<IrFunctionSymbol>(proof.lambda.symbol)
            proof.lambda.acceptChildrenVoid(object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) { element.acceptChildrenVoid(this) }
                override fun visitFunction(declaration: IrFunction) { localFunctions += declaration.symbol; super.visitFunction(declaration) }
            })
            fun needsExternalLocalEnvironment(function: IrFunction): Boolean {
                var owner = function.parent
                while (owner is IrDeclaration) {
                    if (owner is IrFunction) return owner.symbol !in localFunctions
                    owner = owner.parent
                }
                return false
            }
            var implicitLocalCapture = false
            proof.lambda.acceptChildrenVoid(object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) { element.acceptChildrenVoid(this) }
                override fun visitFunctionAccess(expression: IrFunctionAccessExpression) {
                    if (needsExternalLocalEnvironment(expression.symbol.owner)) implicitLocalCapture = true
                    super.visitFunctionAccess(expression)
                }
                override fun visitFunctionReference(expression: IrFunctionReference) {
                    if (needsExternalLocalEnvironment(expression.symbol.owner)) implicitLocalCapture = true
                    super.visitFunctionReference(expression)
                }
            })
            if (implicitLocalCapture) return null
            fun primitive(type: IrType): WinRTProjectionCallSiteRecipe? = if (type.isNullable()) null else runCatching {
                context.planner.directInboundRecipe(type, "", RecipeUsage.INPUT)
            }.getOrNull()?.takeIf { it.kind == WinRTProjectionCallSiteRecipeKind.VALUE }
            if (proof.lambda.parameters.any { primitive(it.type) == null } ||
                (proof.lambda.returnType != pluginContext.irBuiltIns.unitType && primitive(proof.lambda.returnType) == null)) return null
            var width = 0
            val captures = proof.capturedValues.map { symbol ->
                if ((symbol.owner as? IrVariable)?.isVar == true) return null
                val recipe = primitive(symbol.owner.type) ?: return null
                val bits = when (recipe.valueCarrier) {
                    WinRTProjectionCallSiteAbiCarrier.INT8 -> 8
                    WinRTProjectionCallSiteAbiCarrier.INT16 -> 16
                    WinRTProjectionCallSiteAbiCarrier.INT32, WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> 32
                    WinRTProjectionCallSiteAbiCarrier.INT64, WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> 64
                    else -> return null
                }
                NativeCaptureValue(symbol, recipe, width, bits).also { width += bits }
            }
            if (width > 64) return null
            val delegate = proof.call.type.classOrNull?.owner ?: return null
            val metadata = delegate.annotations.singleOrNull {
                it.type.classFqName?.asString() == "io.github.composefluent.winrt.runtime.WinRTDelegateType"
            } ?: return null
            val index = metadata.symbol.owner.parameters.indexOfFirst { it.name.asString() == "descriptorProperty" }
            val descriptorName = (metadata.arguments.getOrNull(index) as? IrConst)?.value as? String ?: return null
            val companion = delegate.declarations.filterIsInstance<IrClass>().singleOrNull { it.isCompanion } ?: return null
            val descriptor = companion.declarations.filterIsInstance<IrProperty>().singleOrNull {
                it.name.asString() == descriptorName
            } ?: return null
            val recipes = context.recipeResolution.getOrNull() ?: return null
            return NativeDelegateCapturePlan(captures, pluginContext, recipes, sourceFile).apply {
                initialize(proof, descriptor, companion, ordinal)
            }
        }
    }
}
