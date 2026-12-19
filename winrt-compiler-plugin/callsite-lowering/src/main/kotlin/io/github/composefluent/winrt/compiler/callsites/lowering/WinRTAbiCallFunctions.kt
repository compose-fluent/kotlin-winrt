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
    private val functions = mutableMapOf<Pair<IrFile, String>, IrSimpleFunction>()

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
        val file = supportFiles.file(source, signature)
        val function = functions.getOrPut(file to signature) {
            // The bootstrap and full plugins may both process this module.
            val identity = signature + "|" + file.packageFqName + "|" +
                file.fileEntry.name.substringAfterLast('/').substringAfterLast('\\')
            val name = Name.identifier("kotlinWinRTAbiInvoke_" + supportFiles.identity(source, identity))
            val accessor = Name.identifier("access\$$name")
            file.declarations.filterIsInstance<IrSimpleFunction>().singleOrNull { it.name == accessor || it.name == name }
                ?: context.irFactory.buildFun {
                    // Cross-package callers need public JVM access to the private handle.
                    // Make the exact invocation itself the accessor, without a forwarding call.
                    this.name = accessor
                    origin = IrDeclarationOrigin.SYNTHETIC_ACCESSOR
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
        // Previously inlined consumers link the original value-class-mangled name directly.
        // Promote the shared symbol in place, independent of the order of ordinary and inline callers.
        if (function.origin == IrDeclarationOrigin.SYNTHETIC_ACCESSOR && owner.inInlineBody()) {
            function.name = Name.identifier(function.name.asString().removePrefix("access\$"))
            function.origin = IrDeclarationOrigin.DEFINED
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
