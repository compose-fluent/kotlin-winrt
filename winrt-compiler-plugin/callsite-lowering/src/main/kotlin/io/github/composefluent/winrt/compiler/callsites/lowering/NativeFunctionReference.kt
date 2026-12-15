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
import org.jetbrains.kotlin.ir.declarations.IrDeclarationParent
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrRichFunctionReference
import org.jetbrains.kotlin.ir.expressions.impl.IrRichFunctionReferenceImpl
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.util.selectSAMOverriddenFunction
import org.jetbrains.kotlin.name.SpecialNames

/** An unbound reference to one of the plugin's monomorphic top-level Native helpers. */
internal fun nativeFunctionReference(
    context: IrPluginContext,
    owner: IrDeclarationParent,
    target: IrSimpleFunction,
    functionType: IrType,
): IrRichFunctionReference {
    val invoke = context.irFactory.buildFun {
        startOffset = target.startOffset
        endOffset = target.endOffset
        name = SpecialNames.ANONYMOUS
        visibility = DescriptorVisibilities.LOCAL
        returnType = target.returnType
    }.apply {
        parent = owner
        target.parameters.forEach { addValueParameter(it.name.asString(), it.type) }
    }
    invoke.body = DeclarationIrBuilder(context, invoke.symbol, target.startOffset, target.endOffset).irBlockBody {
        +irReturn(irCall(target.symbol).apply {
            invoke.parameters.forEachIndexed { index, parameter -> arguments[index] = irGet(parameter) }
        })
    }
    return IrRichFunctionReferenceImpl(
        startOffset = target.startOffset,
        endOffset = target.endOffset,
        type = functionType,
        reflectionTargetSymbol = target.symbol,
        overriddenFunctionSymbol = functionType.classOrNull!!.owner.selectSAMOverriddenFunction().symbol,
        invokeFunction = invoke,
        origin = null,
    )
}
