@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.declarations.IrDeclaration
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.name.Name

/**
 * JVM MethodHandle.invokeExact needs one typed invocation per physical signature.
 * Marshaling, ownership and projection types stay at the caller.
 */
internal class WinRTAbiCallFunctions {
    private val functions = mutableMapOf<IrFile, IrSimpleFunction>()
    private val accessor = Name.identifier("access\$kotlinWinRTAbiInvoke_")

    fun call(
        builder: DeclarationIrBuilder,
        context: IrPluginContext,
        owner: IrSimpleFunction,
        supportFiles: WinRTAbiSupportFiles,
        signature: String,
        callArguments: List<IrExpression>,
        resultType: IrType,
        emit: (DeclarationIrBuilder, IrSimpleFunction, List<IrExpression>) -> IrExpression,
    ): IrExpression {
        val source = requireNotNull(owner.abiContainingFile())
        // Incremental compilation may replace just one caller's output. Its owner must never
        // overwrite the other linkage kind, even when both use the same physical signature.
        val published = owner.inInlineBody()
        val file = supportFiles.file(source, if (published) signature else "access|$signature")
        val function = functions.getOrPut(file) {
            // Existing inlined consumers link the original owner and mangled method directly.
            // A synthetic accessor needs no second hash since its owner identifies the shape.
            val name = if (published) {
                val identity = signature + "|" + file.packageFqName + "|" +
                    file.fileEntry.name.substringAfterLast('/').substringAfterLast('\\')
                Name.identifier("kotlinWinRTAbiInvoke_" + supportFiles.identity(source, identity))
            } else accessor
            file.declarations.filterIsInstance<IrSimpleFunction>().singleOrNull { it.name == name }
                ?: context.irFactory.buildFun {
                    // Cross-package callers need public JVM access to the private handle.
                    // Make the exact invocation itself the accessor, without a forwarding call.
                    this.name = name
                    if (!published) origin = IrDeclarationOrigin.SYNTHETIC_ACCESSOR
                    visibility = DescriptorVisibilities.PUBLIC
                    returnType = resultType
                }.apply {
                    parent = file
                    callArguments.forEachIndexed { index, argument -> addValueParameter("p$index", argument.type) }
                    val bodyBuilder = DeclarationIrBuilder(context, symbol)
                    body = bodyBuilder.irBlockBody {
                        +irReturn(emit(bodyBuilder, this@apply, parameters.map(bodyBuilder::irGet)))
                    }
                    file.declarations += this
                }
        }
        check(function.returnType == resultType && function.parameters.map { it.type } == callArguments.map { it.type }) {
            "A physical ABI identity must have one canonical Kotlin signature: $signature"
        }
        return builder.irCall(function.symbol).apply {
            callArguments.forEachIndexed { index, argument -> this.arguments[index] = argument }
        }
    }

    private tailrec fun IrDeclaration.inInlineBody(): Boolean {
        if (this is IrSimpleFunction && isInline) return true
        val outer = parent as? IrDeclaration ?: return false
        return outer.inInlineBody()
    }
}
