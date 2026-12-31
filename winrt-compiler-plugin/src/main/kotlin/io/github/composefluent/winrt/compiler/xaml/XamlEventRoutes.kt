package io.github.composefluent.winrt.compiler.xaml

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.*

/** The shared add operation receives the publisher and component as arguments.
 * Only a revocable target may escape into the delegate. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun IrBuilderWithScope.xamlEventSubscription(
    context: IrPluginContext, state: IrExpression, connectionId: Int, source: IrVariable,
    receiver: IrExpression, template: Boolean, weak: Boolean, add: IrSimpleFunction, remove: IrSimpleFunction,
    delegate: (IrBuilderWithScope, IrValueParameter, IrValueParameter, IrValueParameter) -> IrExpression,
): IrExpression {
    val subscribe = requireNotNull(context.referenceClass(xamlConnectionStateId)).owner.functions.single {
        it.name.asString() == "subscribeEvent"
    }
    val registrationType = remove.parameters.single { it.kind == IrParameterKind.Regular }.type
    val targetType = requireNotNull(context.referenceClass(ClassId.topLevel(
        FqName("io.github.composefluent.winrt.runtime.WinUIXamlEventTarget")))).defaultType
    val register = context.irFactory.buildFun {
        name = SpecialNames.ANONYMOUS
        visibility = DescriptorVisibilities.LOCAL
        returnType = registrationType
        origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
    }.apply { parent = scope.getLocalDeclarationParent() }
    val sourceType = requireNotNull(remove.dispatchReceiverParameter).type
    val publisher = register.addValueParameter("publisher", sourceType)
    val component = register.addValueParameter("component", context.irBuiltIns.anyType)
    val target = register.addValueParameter("target", targetType)
    register.body = DeclarationIrBuilder(context, register.symbol).irBlockBody {
        val callback = irTemporary(delegate(this, publisher, component, target))
        val call = irCall(add.symbol).apply {
            dispatchReceiver = irGet(publisher)
            arguments[1] = irGet(callback)
        }
        +irReturn(xamlEventRegistration(this, call, irGet(callback), registrationType))
    }
    return irCall(subscribe.symbol).apply {
        dispatchReceiver = state
        typeArguments[0] = sourceType
        typeArguments[1] = registrationType
        arguments[1] = irInt(connectionId)
        arguments[2] = irGet(source)
        arguments[3] = receiver
        arguments[4] = irBoolean(template)
        arguments[5] = irBoolean(weak)
        arguments[6] = xamlFunctionReference(context, remove)
        arguments[7] = IrFunctionExpressionImpl(startOffset, endOffset,
            context.irBuiltIns.functionN(3).symbol.typeWith(sourceType, context.irBuiltIns.anyType, targetType, registrationType),
            register, IrStatementOrigin.LAMBDA)
    }
}

/** Resolve once per invocation. A native copy can still run after token removal. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun IrBuilderWithScope.xamlEventDelegate(
    context: IrPluginContext, target: IrValueParameter, delegateType: IrType, receiverType: IrType,
    dispatch: (IrBuilderWithScope, IrVariable, List<IrValueParameter>) -> IrExpression,
): IrExpression {
    val delegateClass = requireNotNull(delegateType.classOrNull).owner
    val invoke = delegateClass.functions.single { it.name.asString() == "invoke" }
    val parameterTypes = invoke.parameters.filter { it.kind == IrParameterKind.Regular }
        .map { xamlIrMemberType(delegateType, delegateClass, it.type) }
    require(invoke.returnType == context.irBuiltIns.unitType) { "XAML events must return Unit" }
    val forward = context.irFactory.buildFun {
        name = SpecialNames.ANONYMOUS
        visibility = DescriptorVisibilities.LOCAL
        returnType = context.irBuiltIns.unitType
        origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
    }.apply { parent = scope.getLocalDeclarationParent() }
    val parameters = parameterTypes.mapIndexed { index, type -> forward.addValueParameter("p$index", type) }
    val current = requireNotNull(target.type.classOrNull).owner.functions.single { it.name.asString() == "current" }
    forward.body = DeclarationIrBuilder(context, forward.symbol).irBlockBody {
        val active = irTemporary(irCall(current.symbol).apply { dispatchReceiver = irGet(target) })
        +irIfThen(context.irBuiltIns.unitType, irEqualsNull(irGet(active)), irReturn(irUnit()))
        val receiver = irTemporary(irImplicitCast(irGet(active), receiverType))
        +dispatch(this, receiver, parameters)
    }
    return irSamConversion(IrFunctionExpressionImpl(startOffset, endOffset,
        context.irBuiltIns.functionN(parameterTypes.size).symbol.typeWith(parameterTypes + context.irBuiltIns.unitType),
        forward, IrStatementOrigin.LAMBDA), delegateType)
}

/** Development routes can switch compiled handlers without adding a second subscription. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun xamlReloadableEvent(context: IrPluginContext, builder: IrBuilderWithScope,
    klass: IrClass, receiver: IrValueParameter, target: IrValueParameter, delegateType: IrType,
    handler: IrSimpleFunction, className: String, path: String, hash: String, element: String?, event: String,
    edge: IrValueParameter): IrExpression = with(builder) {
    fun runtime(name: String) = context.referenceFunctions(CallableId(FqName("io.github.composefluent.winrt.runtime"), Name.identifier(name))).single()
    fun IrBuilderWithScope.call(candidate: IrSimpleFunction, active: IrVariable, parameters: List<IrValueParameter>) =
        xamlHandlerCall(context, edge, candidate) {
            irCall(candidate.symbol).apply {
                dispatchReceiver = irGet(active)
                candidate.parameters.filter { it.kind == IrParameterKind.Regular }.forEachIndexed { index, parameter ->
                    arguments[parameter.indexInParameters] = irImplicitCast(irGet(parameters[index]), parameter.type)
                }
            }
        }
    val original = xamlEventDelegate(context, edge, delegateType, klass.defaultType) { body, active, parameters ->
        body.call(handler, active, parameters)
    }
    if (element == null) return@with original
    val candidates = klass.functions.filter { !it.name.isSpecial && xamlEventHandlerMatches(it, delegateType) }
        .groupBy { it.name.asString() }.values.mapNotNull { it.singleOrNull() }.toMutableList()
    if (candidates.none { it.symbol == handler.symbol }) candidates += handler
    val routeClass = requireNotNull(context.referenceClass(ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.WinUIXamlEventRoute")))).owner
    val nameGetter = routeClass.properties.single { it.name.asString() == "handlerName" }.getter!!
    irIfThenElse(delegateType, irCall(runtime("isWinUIXamlHotReloadEnabled")), irBlock(resultType = delegateType) {
        val route = irTemporary(irCallConstructor(routeClass.constructors.single().symbol, emptyList()).apply {
            arguments[0] = irString(handler.name.asString())
            arguments[1] = irCall(context.referenceFunctions(CallableId(FqName("kotlin"), Name.identifier("arrayOf"))).single()).apply {
                type = context.irBuiltIns.arrayClass.typeWith(context.irBuiltIns.stringType)
                typeArguments[0] = context.irBuiltIns.stringType
                arguments[0] = irVararg(context.irBuiltIns.stringType, candidates.map { irString(it.name.asString()) })
            }
        })
        +irCall(runtime("registerWinUIXamlHotReloadEvent")).apply {
            arguments[0] = irGet(receiver); arguments[1] = irString(className); arguments[2] = irString(path)
            arguments[3] = irString(hash); arguments[4] = irString(element); arguments[5] = irGet(target)
            arguments[6] = irString(event); arguments[7] = irGet(route)
        }
        +xamlEventDelegate(context, edge, delegateType, klass.defaultType) { body, active, parameters ->
            body.irBlock {
                val current = irTemporary(irCall(nameGetter.symbol).apply { dispatchReceiver = irGet(route) })
                +irWhen(context.irBuiltIns.unitType, mutableListOf()).apply {
                    candidates.forEach { candidate ->
                        branches += irBranch(irEquals(irGet(current), irString(candidate.name.asString())),
                            call(candidate, active, parameters))
                    }
                    branches += irElseBranch(irUnit())
                }
            }
        }
    }, original)
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun IrBuilderWithScope.xamlHandlerCall(
    context: IrPluginContext, edge: IrValueParameter, handler: IrSimpleFunction,
    call: IrBuilderWithScope.() -> IrExpression,
): IrExpression {
    if (!handler.isSuspend) return call()
    val launch = requireNotNull(edge.type.classOrNull).owner.functions.single { it.name.asString() == "launchHandler" }
    val block = context.irFactory.buildFun {
        name = SpecialNames.ANONYMOUS
        visibility = DescriptorVisibilities.LOCAL
        returnType = context.irBuiltIns.unitType
        isSuspend = true
        origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
    }.apply { parent = scope.getLocalDeclarationParent() }
    block.body = DeclarationIrBuilder(context, block.symbol).irBlockBody { +call() }
    return irCall(launch.symbol).apply {
        dispatchReceiver = irGet(edge)
        arguments[1] = IrFunctionExpressionImpl(startOffset, endOffset, launch.parameters.last().type, block, IrStatementOrigin.LAMBDA)
    }
}
