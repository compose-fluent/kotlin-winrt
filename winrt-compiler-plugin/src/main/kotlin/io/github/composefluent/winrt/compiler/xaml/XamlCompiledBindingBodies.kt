package io.github.composefluent.winrt.compiler.xaml

import io.github.composefluent.winrt.metadata.*
import io.github.composefluent.winrt.runtime.XamlFramework
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.types.isNullable
import org.jetbrains.kotlin.ir.types.isSubtypeOfClass
import org.jetbrains.kotlin.ir.expressions.impl.IrConstImpl
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.*

/** Typed binding calls live in the owning page so private Kotlin members remain private. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class XamlCompiledBindingBodies(
    private val pluginContext: IrPluginContext,
    private val classes: Map<String?, IrClass>,
    private val pages: Map<String, WinUIXamlPageDeclaration> = emptyMap(),
    private val framework: XamlFramework = XamlFramework.WinUI,
) {
    private fun projection(name: String): IrClass = if (name == "System.Object") pluginContext.irBuiltIns.anyClass.owner
        else classes[name] ?: requireNotNull(pluginContext.referenceClass(
        winRTFundamentalTypeForName(name)?.toKotlinProjectionTypeName()?.let { ClassId.topLevel(FqName("kotlin.$it")) }
            ?: xamlProjectionClassId(name))) {
        "Compiled XAML binding requires projection $name"
    }.owner
    private fun runtime(name: String) = pluginContext.referenceFunctions(
        CallableId(FqName("io.github.composefluent.winrt.runtime"), Name.identifier(name))).single()
    private fun method(klass: IrClass, name: Name) = klass.functions.single { it.name == name }
    private fun property(klass: IrClass, name: String): IrProperty? = xamlIrProperty(klass, name)
    private fun functions(klass: IrClass, name: String): List<IrSimpleFunction> = xamlIrFunctions(klass, name)
    private fun staticOwner(klass: IrClass): IrClass =
        if (klass.kind == ClassKind.OBJECT) klass else requireNotNull(klass.companionObject())

    private fun targetAccessor(binding: WinUIXamlBindingDeclaration, write: Boolean): IrSimpleFunction {
        val owner = projection(binding.declaringTypeName)
        return if (binding.isAttachable) {
            functions(staticOwner(owner), "${if (write) "Set" else "Get"}${binding.name}").single()
        } else requireNotNull(property(owner, binding.name)?.let { if (write) it.setter else it.getter }) {
            "No ${if (write) "setter" else "getter"} for ${binding.declaringTypeName}.${binding.name}"
        }
    }

    private fun targetAssignment(builder: IrBuilderWithScope, binding: WinUIXamlBindingDeclaration,
        setter: IrSimpleFunction, target: IrExpression, value: IrExpression): IrExpression = with(builder) {
        irCall(setter.symbol).apply {
            if (binding.isAttachable) {
                dispatchReceiver = irGetObject(requireNotNull(setter.parentClassOrNull).symbol)
                arguments[1] = target; arguments[2] = value
            } else { dispatchReceiver = target; arguments[1] = value }
        }
    }

    private fun targetValue(builder: IrBuilderWithScope, binding: WinUIXamlBindingDeclaration,
        target: IrExpression): IrExpression = with(builder) {
        val getter = targetAccessor(binding, false)
        irCall(getter.symbol).apply {
            if (binding.isAttachable) {
                dispatchReceiver = irGetObject(requireNotNull(getter.parentClassOrNull).symbol)
                val parameter = getter.parameters.single { it.kind == IrParameterKind.Regular }
                arguments[1] = convert(target, parameter.type, this@with, binding.name)
            } else dispatchReceiver = convert(target, projection(binding.declaringTypeName).defaultType, this@with, binding.name)
        }
    }

    /** CSharpPagePass2.DisconnectUnloadedObject preserves the current typed target values.
     * In particular, OneTime values must survive unload/reload without reevaluating the source.
     */
    private fun preserveDeferredBindings(builder: IrStatementsBuilder<*>, connection: WinUIXamlConnectionDeclaration,
        state: () -> IrExpression, current: () -> IrExpression,
        target: (IrBuilderWithScope) -> IrExpression) = with(builder) {
        val bindings = connection.bindings.filterNot { it.isLoad || it.isEvent }
        if (bindings.isEmpty()) return@with
        +irBlock {
            val element = irTemporary(current())
            +irIfThen(pluginContext.irBuiltIns.unitType, irNotEquals(irGet(element), irNull(element.type)), irBlock {
                for (binding in bindings) {
                    val setter = targetAccessor(binding, true)
                    val value = irTemporary(targetValue(this, binding, irGet(element)))
                    +irCall(requireNotNull(pluginContext.referenceClass(xamlBindingStateId)).owner.functions.single {
                        it.name.asString() == "defer"
                    }).apply {
                        dispatchReceiver = state(); arguments[1] = irInt(connection.id); arguments[2] = irString(binding.name)
                        arguments[3] = lambda(this@irBlock, emptyList()) { nested, _ ->
                            targetAssignment(nested, binding, setter, target(nested), nested.irGet(value))
                        }
                    }
                }
            })
        }
    }

    private fun emitBinding(builder: IrStatementsBuilder<*>, klass: IrClass, page: WinUIXamlPageDeclaration,
        connection: WinUIXamlConnectionDeclaration, binding: WinUIXamlBindingDeclaration,
        root: () -> IrExpression, converterRoot: () -> IrExpression, target: () -> IrExpression,
        state: () -> IrExpression, observerClass: IrClass, observer: () -> IrExpression,
        changed: IrSimpleFunction, initial: IrExpression, back: IrSimpleFunction? = null,
        namedTargets: ((String, IrBuilderWithScope) -> IrExpression?)? = null,
        backDelegate: ((IrBuilderWithScope, IrType) -> IrExpression)? = null,
        targetPresent: ((IrBuilderWithScope) -> IrExpression)? = null,
        loadAssignment: ((IrBuilderWithScope, IrExpression) -> IrExpression)? = null,
    ) = with(builder) {
        val location = "${page.resourcePath}:${binding.location.line}:${binding.location.column}"
        val owner = projection(binding.declaringTypeName)
        val setter = if (binding.isLoad) null else targetAccessor(binding, true)
        val targetType = if (binding.isLoad) pluginContext.irBuiltIns.booleanType else requireNotNull(setter).parameters.last { it.kind == IrParameterKind.Regular }.type
        val body = irBlock {
            val stateClass = requireNotNull(pluginContext.referenceClass(xamlBindingStateId)).owner
            +irCall(stateClass.functions.single { it.name.asString() == "trackPhase" }).apply {
                dispatchReceiver = state(); arguments[1] = irInt(binding.phase)
            }
            // CSharpPagePass2.UpdateFallback handles absent parents separately from
            // XamlBindingSetters' TargetNullValue, which applies after conversion.
            val pathAvailable = irTemporary(irBoolean(true), "pathAvailable", isMutable = true)
            val source = irTemporary(evaluate(binding.expression, this, klass, root, targetType, namedTargets, pathAvailable))
            fun IrBuilderWithScope.assignment(value: IrValueDeclaration): IrExpression {
                fun IrBuilderWithScope.setValue(): IrExpression {
                    val assignment = if (binding.isLoad) requireNotNull(loadAssignment)(this, irGet(value))
                        else targetAssignment(this, binding, requireNotNull(setter), target(), convert(irGet(value), targetType, this, location))
                    // A Page/UserControl file root is also the business owner.
                    // Keep its generated assignment and mirror SDK properties to
                    // the loose design root using the same typed setter.
                    if (binding.isLoad || !connection.isScopeRoot || connection.isTemplateChild || binding.declaringTypeName in classes) return assignment
                    return irBlock {
                        +assignment
                        +irIfThen(pluginContext.irBuiltIns.unitType, xamlDevelopmentBuild(pluginContext), irBlock {
                            val copy = irTemporary(irCall(stateClass.functions.single { it.name.asString() == "designTarget" }).apply {
                                dispatchReceiver = state(); arguments[1] = irInt(connection.id)
                            })
                            +irIfThen(pluginContext.irBuiltIns.unitType, irNotEquals(irGet(copy), irNull(copy.type)),
                                targetAssignment(this, binding, requireNotNull(setter),
                                    convert(irImplicitCast(irGet(copy), pluginContext.irBuiltIns.anyType), owner.defaultType, this, location),
                                    convert(irGet(value), targetType, this, location)))
                        })
                    }
                }
                return if (targetPresent == null || binding.isLoad) setValue() else irIfThenElse(
                    pluginContext.irBuiltIns.unitType, targetPresent(this), setValue(),
                    irCall(stateClass.functions.single { it.name.asString() == "defer" }).apply {
                        dispatchReceiver = state(); arguments[1] = irInt(connection.id); arguments[2] = irString(binding.name)
                        arguments[3] = lambda(this@irBlock, emptyList()) { nested, _ -> nested.setValue() }
                    })
            }
            val resolved = irBlock {
                val converted = irTemporary(if (binding.converter == null) irGet(source) else
                    converter(this, klass, converterRoot(), binding, irGet(source), targetType))
                val alternate = binding.targetNullValue
                val value = if (alternate != null && converted.type.isNullable()) irIfThenElse(targetType,
                    irEquals(irGet(converted), irNull(converted.type)),
                    bindingValue(alternativeValue(alternate, targetType, this, location), targetType, this, location),
                    bindingValue(irGet(converted), targetType, this, location)) else
                    bindingValue(irGet(converted), targetType, this, location)
                val skipNull = converted.type.isNullable() && !targetType.isNullable() && !targetType.isString() &&
                    alternate == null && binding.converter == null
                val assignedValue = irTemporary(if (skipNull) irGet(converted) else value)
                if (skipNull) +irIfThen(pluginContext.irBuiltIns.unitType,
                    irNotEquals(irGet(converted), irNull(converted.type)), assignment(assignedValue))
                else +assignment(assignedValue)
                +irUnit()
            }
            val fallback = binding.fallbackValue?.let { alternate -> irBlock {
                val assignedValue = irTemporary(bindingValue(
                    alternativeValue(alternate, targetType, this, location), targetType, this, location))
                +assignment(assignedValue)
                +irUnit()
            } }
            if (fallback == null) +irIfThen(pluginContext.irBuiltIns.unitType, irGet(pathAvailable), resolved)
            else +irIfThenElse(pluginContext.irBuiltIns.unitType, irGet(pathAvailable), resolved, fallback)
            if (binding.mode != "OneTime") {
                for (expression in trackedPaths(binding.expression).distinct()) {
                    val watched = evaluate(requireNotNull(expression.receiver), this, klass, root, namedTargets = namedTargets)
                    val sourceClass = watched.type.classOrNull?.owner ?: continue
                    val sourceObject = irTemporary(watched)
                    val dp = when (expression.kind) {
                        "member" -> dependencyProperty(sourceClass, requireNotNull(expression.name))
                        "attached" -> dependencyProperty(projection(requireNotNull(expression.typeName)), requireNotNull(expression.name))
                        else -> null
                    }
                    val notifier = projection(framework.xamlTypeName("Data.INotifyPropertyChanged"))
                    val changedEvent = pages[sourceClass.fqNameWhenAvailable?.asString()]?.properties
                        ?.singleOrNull { it.name == expression.name }?.changedHandler
                    val subscribe = irBlock {
                        if (dp != null) +subscribeProperty(this, observerClass, observer(), state(), irGet(sourceObject), dp, changed)
                        else if (changedEvent != null) +subscribeEvent(this, observerClass, observer(), state(),
                            irGet(sourceObject), sourceClass, changedEvent, changed)
                        else if (sourceClass.defaultType.isSubtypeOfClass(notifier.symbol)) +subscribeEvent(this, observerClass,
                            observer(), state(), irGet(sourceObject), notifier, "PropertyChanged", changed)
                        // CSharpPagePass2.UpdateChildListeners also tracks collection
                        // steps, preferring observable vectors/maps over mapped INCC.
                        val vector = pluginContext.referenceClass(xamlProjectionClassId("Windows.Foundation.Collections.IObservableVector"))?.owner
                        val map = pluginContext.referenceClass(xamlProjectionClassId("Windows.Foundation.Collections.IObservableMap"))?.owner
                        val collection = projection(framework.xamlTypeName("Interop.INotifyCollectionChanged"))
                        val event = when {
                            vector != null && watched.type.isSubtypeOfClass(vector.symbol) -> vector to "VectorChanged"
                            map != null && watched.type.isSubtypeOfClass(map.symbol) -> map to "MapChanged"
                            watched.type.isSubtypeOfClass(collection.symbol) -> collection to "CollectionChanged"
                            else -> null
                        }
                        event?.let { (owner, name) -> +subscribeEvent(this, observerClass,
                            observer(), state(), irGet(sourceObject), owner, name, changed) }
                        +irUnit()
                    }
                    if (sourceObject.type.isNullable()) +irIfThen(pluginContext.irBuiltIns.unitType,
                        irNotEquals(irGet(sourceObject), irNull(sourceObject.type)), subscribe)
                    else +subscribe
                }
                if (binding.mode == "TwoWay") +irBlock {
                    val targetObject = irTemporary(target())
                    val dp = dependencyProperty(owner, binding.name)
                    if (binding.updateSourceTrigger == "LostFocus") +subscribeEvent(this, observerClass, observer(),
                        state(), irGet(targetObject), projection(framework.xamlTypeName("UIElement")), "LostFocus", back ?: changed, backDelegate)
                    else {
                        requireNotNull(dp) { "$location: TwoWay target ${binding.name} requires a dependency property or LostFocus trigger" }
                        +subscribeProperty(this, observerClass, observer(), state(), irGet(targetObject), dp, back ?: changed, backDelegate)
                    }
                }.let { subscriptions -> if (targetPresent == null) subscriptions else
                    irIfThen(pluginContext.irBuiltIns.unitType, targetPresent(this), subscriptions) }
            }
            +irUnit()
        }
        val enabled = irCall(requireNotNull(pluginContext.referenceClass(xamlBindingStateId)).owner.functions.single {
            it.name.asString() == "isDesignBindingEnabled"
        }).apply { dispatchReceiver = state(); arguments[1] = irInt(connection.id); arguments[2] = irString(binding.name) }
        val shouldAssign = irIfThenElse(pluginContext.irBuiltIns.booleanType, xamlDevelopmentBuild(pluginContext),
            enabled, irBoolean(true))
        +irIfThen(pluginContext.irBuiltIns.unitType, shouldAssign,
            if (binding.mode == "OneTime") irIfThen(pluginContext.irBuiltIns.unitType, initial, body) else body)
    }

    private fun generateTemplateScopes(klass: IrClass, page: WinUIXamlPageDeclaration) {
        val scopeClass = requireNotNull(pluginContext.referenceClass(xamlBindingScopeId)).owner
        val scopeId = requireNotNull(property(scopeClass, "scopeId")?.getter)
        val dataRoot = requireNotNull(property(scopeClass, "dataRoot")?.getter)
        val bindingState = requireNotNull(property(scopeClass, "state")?.getter)
        val changed = scopeClass.functions.single { it.name.asString() == "changed" }
        val getTarget = scopeClass.functions.single { it.name.asString() == "target" }
        val getOptionalTarget = scopeClass.functions.single { it.name.asString() == "targetOrNull" }
        val isPhaseActive = scopeClass.functions.single { it.name.asString() == "isPhaseActive" }
        val registerPhase = scopeClass.functions.single { it.name.asString() == "registerPhase" }
        val groups = page.connections.filter { it.isTemplateChild }.groupBy { it.scopeId }
            .filterValues { it.any { connection -> connection.isScopeRoot } }
        val writeBackIds = groups.values.flatten().flatMap { connection ->
            connection.bindings.filter { it.mode == "TwoWay" && !it.isEvent }.map { connection to it }
        }.sortedWith(compareBy({ it.first.id }, { it.second.name })).withIndex()
            .associate { (index, pair) -> (pair.first.id to pair.second.name) to index + 1 }

        fun IrBuilderWithScope.source(scope: IrValueParameter, connections: List<WinUIXamlConnectionDeclaration>): IrExpression {
            val typeName = connections.first { it.isScopeRoot }.dataTypeName ?: "System.Object"
            val value = irCall(dataRoot.symbol).apply { dispatchReceiver = irGet(scope) }
            return convert(value, projection(typeName).defaultType, this, page.resourcePath)
        }
        fun IrBuilderWithScope.target(scope: IrValueParameter, connection: WinUIXamlConnectionDeclaration): IrExpression =
            convert(irCall(getTarget.symbol).apply {
                dispatchReceiver = irGet(scope); arguments[1] = irInt(connection.id)
            }, projection(connection.typeName).defaultType, this, page.resourcePath)

        val update = method(klass, xamlScopeUpdateName)
        update.body = DeclarationIrBuilder(pluginContext, update.symbol).irBlockBody {
            val scope = update.parameters.first { it.kind == IrParameterKind.Regular }
            val initial = update.parameters.last { it.kind == IrParameterKind.Regular }
            +irWhen(pluginContext.irBuiltIns.unitType, mutableListOf()).apply {
                for ((id, connections) in groups) branches += irBranch(irEquals(irCall(scopeId.symbol).apply {
                    dispatchReceiver = irGet(scope)
                }, irInt(id)), irBlock {
                    val scopeRoot = connections.first { it.isScopeRoot }
                    // ControlTemplate's scope connection receives its templated
                    // parent. Its realized visual root owns the template namescope,
                    // just as a DataTemplate's root does in CSharpPagePass2.
                    val nameScopeRoot = if (scopeRoot.isControlTemplateScope() && connections.any { it.bindings.any { binding -> binding.isLoad } })
                        connections.first { it.id in scopeRoot.children }
                    else scopeRoot
                    val named: (String, IrBuilderWithScope) -> IrExpression? = { name, builder ->
                        connections.firstOrNull { it.elementName == name || it.fieldName == name }?.let { connection ->
                            convert(builder.irCall(getOptionalTarget.symbol).apply {
                                dispatchReceiver = builder.irGet(scope); arguments[1] = builder.irInt(connection.id)
                            }, projection(connection.typeName).defaultType.makeNullable(), builder, page.resourcePath)
                        }
                    }
                    for (connection in connections) for (binding in connection.bindings.filterNot { it.isEvent }.sortedByDescending { it.isLoad }) {
                        +irIfThen(pluginContext.irBuiltIns.unitType, irCall(isPhaseActive.symbol).apply {
                            dispatchReceiver = irGet(scope); arguments[1] = irInt(binding.phase)
                        }, irBlock { emitBinding(this, klass, page, connection, binding,
                            { source(scope, connections) }, { irGet(requireNotNull(update.dispatchReceiverParameter)) },
                            { target(scope, connection) },
                            { irCall(bindingState.symbol).apply { dispatchReceiver = irGet(scope) } },
                            scopeClass, { irGet(scope) }, changed, irGet(initial), namedTargets = named,
                            backDelegate = if (binding.mode != "TwoWay") null else { builder, delegateType -> with(builder) {
                                irSamConversion(irCall(runtime("weakXamlBindingScopeWriteBack")).apply {
                                    arguments[0] = irGet(scope)
                                    arguments[1] = irInt(writeBackIds.getValue(connection.id to binding.name))
                                }, delegateType)
                            } },
                            targetPresent = if (!connection.canBeInstantiatedLater) null else { nested -> with(nested) {
                                irNotEquals(irCall(getOptionalTarget.symbol).apply { dispatchReceiver = irGet(scope); arguments[1] = irInt(connection.id) }, irNull())
                            } },
                            loadAssignment = { nested, value -> loadElement(nested, connection, value,
                                { nested.target(scope, nameScopeRoot) },
                                { nested.irCall(getOptionalTarget.symbol).apply { dispatchReceiver = nested.irGet(scope); arguments[1] = nested.irInt(connection.id) } }) { cleanup ->
                                for (element in connections.filter { it.id == connection.id || it.id in connection.children }) with(cleanup) {
                                    preserveDeferredBindings(this, element,
                                        { irCall(bindingState.symbol).apply { dispatchReceiver = irGet(scope) } },
                                        { irCall(getOptionalTarget.symbol).apply { dispatchReceiver = irGet(scope); arguments[1] = irInt(element.id) } },
                                        { nested -> nested.target(scope, element) })
                                    +irCall(scopeClass.functions.single { it.name.asString() == "disconnect" }).apply {
                                        dispatchReceiver = irGet(scope); arguments[1] = irInt(element.id)
                                    }
                                }
                            } })
                            +irUnit()
                        })
                    }
                    +irUnit()
                })
                branches += irElseBranch(irUnit())
            }
        }
        val writeBack = method(klass, xamlScopeWriteBackName)
        writeBack.body = DeclarationIrBuilder(pluginContext, writeBack.symbol).irBlockBody {
            val parameters = writeBack.parameters.filter { it.kind == IrParameterKind.Regular }
            val scope = parameters[0]
            +irWhen(pluginContext.irBuiltIns.unitType, mutableListOf()).apply {
                for ((_, connections) in groups) for (connection in connections)
                    for (binding in connection.bindings.filter { it.mode == "TwoWay" && !it.isEvent }) {
                        branches += irBranch(irEquals(irGet(parameters[1]), irInt(writeBackIds.getValue(connection.id to binding.name))), irBlock {
                            val value = targetValue(this, binding, target(scope, connection))
                            +writeBack(binding, value, this, klass, { source(scope, connections) },
                                converterRoot = { irGet(requireNotNull(writeBack.dispatchReceiverParameter)) },
                                namedTargets = { name, builder -> connections.firstOrNull { it.elementName == name }?.let { builder.target(scope, it) } })
                            +irUnit()
                        })
                    }
                branches += irElseBranch(irUnit())
            }
        }
        val connect = method(klass, xamlScopeConnectName)
        connect.body = DeclarationIrBuilder(pluginContext, connect.symbol).irBlockBody {
            val parameters = connect.parameters.filter { it.kind == IrParameterKind.Regular }
            for ((id, connections) in groups) +irIfThen(pluginContext.irBuiltIns.unitType,
                irEquals(irGet(parameters[1]), irInt(id)), irBlock {
                    for (connection in connections.filter { it.phase != 0 }) +irCall(registerPhase.symbol).apply {
                        dispatchReceiver = irGet(parameters[0]); arguments[1] = irInt(connection.id); arguments[2] = irInt(connection.phase)
                    }
                    +irUnit()
                })
            +irWhen(pluginContext.irBuiltIns.unitType, mutableListOf()).apply {
                for (connections in groups.values) for (connection in connections.filter { it.bindings.any { it.isEvent } }) {
                    branches += irBranch(irEquals(irGet(parameters[1]), irInt(connection.id)), irBlock {
                        for (binding in connection.bindings.filter { it.isEvent }) {
                            +eventSubscription(this, klass, binding, irGet(requireNotNull(connect.dispatchReceiverParameter)),
                                target(parameters[0], connection), irGet(parameters[0]),
                                projection(connections.first { it.isScopeRoot }.dataTypeName ?: "System.Object").defaultType,
                                connectionId = connection.id,
                                bindingState = irCall(bindingState.symbol).apply { dispatchReceiver = irGet(parameters[0]) })
                        }
                        +irUnit()
                    })
                }
                branches += irElseBranch(irUnit())
            }
        }
        val create = method(klass, xamlScopeCreateName)
        create.body = DeclarationIrBuilder(pluginContext, create.symbol).irBlockBody {
            val parameters = create.parameters.filter { it.kind == IrParameterKind.Regular }
            +irReturn(irCall(method(klass, xamlBindingName).symbol).apply {
                dispatchReceiver = irGet(requireNotNull(create.dispatchReceiverParameter))
                arguments[1] = irGet(parameters[0]); arguments[2] = irGet(parameters[1])
            })
        }
    }

    fun generate(klass: IrClass, page: WinUIXamlPageDeclaration, properties: Map<String, IrProperty>) {
        val bindings = page.connections.filter { !it.isTemplateChild && it.bindings.isNotEmpty() }
        val state = requireNotNull(properties.getValue(xamlBindingStateName.asString()).backingField)
        val stateClass = requireNotNull(pluginContext.referenceClass(xamlBindingStateId)).owner
        val update = method(klass, xamlUpdateBindingsName)
        update.body = DeclarationIrBuilder(pluginContext, update.symbol).irBlockBody {
            val receiver = requireNotNull(update.dispatchReceiverParameter)
            val initial = update.parameters.single { it.kind == IrParameterKind.Regular }
            for (connection in bindings) for (binding in connection.bindings.filterNot { it.isEvent }.sortedByDescending { it.isLoad }) {
                emitBinding(this, klass, page, connection, binding,
                    { irGet(receiver) }, { irGet(receiver) },
                    { irCall(requireNotNull(properties.getValue(requireNotNull(connection.storageName())).getter).symbol).apply { dispatchReceiver = irGet(receiver) } },
                    { irGetField(irGet(receiver), state) }, klass, { irGet(receiver) }, method(klass, xamlBindingsChangedName),
                    irGet(initial),
                    if (binding.mode == "TwoWay") method(klass, binding.bindBackName(connection)) else null,
                    targetPresent = if (!connection.canBeInstantiatedLater) null else { nested -> with(nested) {
                        val field = requireNotNull(properties.getValue(requireNotNull(connection.storageName())).backingField)
                        irNotEquals(irGetField(irGet(receiver), field), irNull(field.type))
                    } },
                    loadAssignment = { nested, value -> loadElement(nested, connection, value,
                        { nested.irGet(receiver) },
                        { nested.irGetField(nested.irGet(receiver), requireNotNull(properties.getValue(requireNotNull(connection.storageName())).backingField)) }) { cleanup ->
                        for (element in page.connections.filter { it.id == connection.id || it.id in connection.children }) {
                            with(cleanup) {
                                val ordinary = requireNotNull(properties.getValue(xamlConnectionStateName.asString()).backingField)
                                +irCall(requireNotNull(pluginContext.referenceClass(xamlConnectionStateId)).owner.functions.single {
                                    it.name.asString() == "disconnect"
                                }).apply {
                                    dispatchReceiver = irGetField(irGet(receiver), ordinary)
                                    arguments[1] = irInt(element.id)
                                }
                                +disconnectEventBindings(this, irGetField(irGet(receiver), state), element.id)
                            }
                            element.storageName()?.let { name -> with(cleanup) {
                                val field = requireNotNull(properties.getValue(name).backingField)
                                preserveDeferredBindings(this, element, { irGetField(irGet(receiver), state) },
                                    { irGetField(irGet(receiver), field) }, { nested ->
                                        nested.irCall(requireNotNull(properties.getValue(name).getter).symbol).apply {
                                            dispatchReceiver = nested.irGet(receiver)
                                        }
                                    })
                                +irSetField(irGet(receiver), field, irNull(field.type))
                            } }
                        }
                    } })
            }
        }

        fun lifecycle(name: Name, stateMethod: String) {
            val function = method(klass, name)
            function.body = DeclarationIrBuilder(pluginContext, function.symbol).irBlockBody {
                if (name == xamlStopDesignBindingsName) +skipXamlDesignInProduction(pluginContext)
                +irCall(stateClass.functions.single { it.name.asString() == stateMethod }).apply {
                    val receiver = requireNotNull(function.dispatchReceiverParameter)
                    dispatchReceiver = irGetField(irGet(receiver), state)
                    if (stateMethod !in setOf("stopTracking", "stopDesignBindings")) arguments[1] = xamlFunctionReference(pluginContext, update, irGet(receiver))
                }
            }
        }
        lifecycle(xamlBindingsLoadingName, "initialize")
        lifecycle(xamlBindingsChangedName, "update")
        lifecycle(xamlBindingsUnloadedName, "stopTracking")
        lifecycle(xamlRefreshBindingsName, "updateAll")
        lifecycle(xamlStopDesignBindingsName, "stopDesignBindings")
        val design = method(klass, xamlDesignBindingsName)
        design.body = DeclarationIrBuilder(pluginContext, design.symbol).irBlockBody {
            +skipXamlDesignInProduction(pluginContext)
            val receiver = requireNotNull(design.dispatchReceiverParameter)
            +irCall(stateClass.functions.single { it.name.asString() == "configureDesignBindings" }).apply {
                dispatchReceiver = irGetField(irGet(receiver), state)
                arguments[1] = irGet(design.parameters.single { it.kind == IrParameterKind.Regular })
            }
            +irCall(method(klass, xamlRefreshBindingsName).symbol).apply { dispatchReceiver = irGet(receiver) }
        }
        for (connection in bindings) for (binding in connection.bindings.filter { it.mode == "TwoWay" }) {
            val callback = method(klass, binding.bindBackName(connection))
            callback.body = DeclarationIrBuilder(pluginContext, callback.symbol).irBlockBody {
                val receiver = requireNotNull(callback.dispatchReceiverParameter)
                val target = properties.getValue(requireNotNull(connection.storageName()))
                val value = targetValue(this, binding, irCall(requireNotNull(target.getter).symbol).apply { dispatchReceiver = irGet(receiver) })
                val change = lambda(this, emptyList()) { builder, _ ->
                    writeBack(binding, value, builder, klass, { builder.irGet(receiver) })
                }
                +irCall(stateClass.functions.single { it.name.asString() == "changeTarget" }).apply {
                    dispatchReceiver = irGetField(irGet(receiver), state)
                    arguments[1] = change; arguments[2] = xamlFunctionReference(pluginContext, update, irGet(receiver))
                }
            }
        }
        if (page.hasTemplateScopes()) generateTemplateScopes(klass, page)
    }

    private fun loadElement(builder: IrBuilderWithScope, connection: WinUIXamlConnectionDeclaration,
        value: IrExpression, root: () -> IrExpression, current: () -> IrExpression,
        disconnect: (IrStatementsBuilder<*>) -> Unit): IrExpression = with(builder) {
        val frameworkElement = projection(framework.xamlTypeName("FrameworkElement"))
        val helper = requireNotNull(projection(framework.xamlTypeName("Markup.XamlMarkupHelper")).companionObject())
        val dependencyObject = projection(framework.xamlTypeName("DependencyObject"))
        irIfThenElse(pluginContext.irBuiltIns.unitType, value,
            irBlock {
                +irCall(frameworkElement.functions.single { it.name.asString() == "findName" }).apply {
                    dispatchReceiver = root(); arguments[1] = irString(requireNotNull(connection.elementName))
                }
                +irUnit()
            }, irBlock {
                val element = irTemporary(current())
                disconnect(this)
                +irIfThen(pluginContext.irBuiltIns.unitType, irNotEquals(irGet(element), irNull(element.type)),
                    irCall(helper.functions.single { it.name.asString() == "unloadObject" }).apply {
                        dispatchReceiver = irGetObject(helper.symbol)
                        arguments[1] = convert(irGet(element), dependencyObject.defaultType, this@irBlock, "x:Load")
                    })
                +irUnit()
            })
    }

    fun lifecycleSubscription(builder: IrBuilderWithScope, klass: IrClass, page: WinUIXamlPageDeclaration,
        callback: IrSimpleFunction, receiver: IrExpression, loading: Boolean): IrExpression = with(builder) {
        val window = klass.defaultType.isSubtypeOfClass(projection(framework.xamlTypeName("Window")).symbol)
        if (!window && !klass.defaultType.isSubtypeOfClass(projection(framework.xamlTypeName("FrameworkElement")).symbol)) {
            // CSharpPagePass2 attaches Loading to binding file roots only.
            // Dictionary templates use IDataTemplateComponent on their own
            // realized FrameworkElement; the dictionary has no UI lifecycle.
            require(page.connections.none { !it.isTemplateChild && it.bindings.isNotEmpty() }) {
                "${page.resourcePath}: compiled bindings on a non-UI file root require an explicit lifecycle"
            }
            return@with irUnit()
        }
        val owner = projection(if (window) framework.xamlTypeName("Window") else framework.xamlTypeName("FrameworkElement"))
        val event = if (window) { if (loading) "Activated" else "Closed" } else { if (loading) "Loading" else "Unloaded" }
        val add = owner.functions.single { it.name.asString() == "add$event" }
        val remove = owner.functions.single { it.name.asString() == "remove$event" }
        irBlock {
            val source = irTemporary(receiver)
            val delegate = irTemporary(weakCallback(this, klass, callback, irGet(source),
                add.parameters.single { it.kind == IrParameterKind.Regular }.type))
            val addCall = irCall(add.symbol).apply { dispatchReceiver = irGet(source); arguments[1] = irGet(delegate) }
            val registrationType = remove.parameters.single { it.kind == IrParameterKind.Regular }.type
            val registration = irTemporary(xamlEventRegistration(this, addCall, irGet(delegate), registrationType))
            +irCall(runtime("trackWinUIXamlLifecycleEvent")).apply {
                typeArguments[0] = requireNotNull(remove.dispatchReceiverParameter).type
                typeArguments[1] = registrationType
                arguments[0] = irGet(source)
                arguments[1] = irGet(registration)
                arguments[2] = xamlFunctionReference(pluginContext, remove)
            }
        }
    }

    // Loading/Unloaded span multiple activations. Property and change listeners belong
    // to one activation, including callbacks already copied by a native publisher.
    private fun weakCallback(builder: IrBuilderWithScope, klass: IrClass, callback: IrSimpleFunction,
        receiver: IrExpression, delegateType: IrType, activation: IrExpression? = null): IrExpression = with(builder) {
        val helper = if (activation == null) "weakXamlBindingCallback" else "weakTrackedXamlBindingCallback"
        irSamConversion(irCall(runtime(helper)).apply {
            typeArguments[0] = klass.defaultType
            typeArguments[1] = pluginContext.irBuiltIns.anyNType
            typeArguments[2] = pluginContext.irBuiltIns.anyNType
            type = pluginContext.irBuiltIns.functionN(2).symbol.typeWith(pluginContext.irBuiltIns.anyNType, pluginContext.irBuiltIns.anyNType, pluginContext.irBuiltIns.unitType)
            val offset = if (activation == null) 0 else 1
            if (activation != null) arguments[0] = activation
            arguments[offset] = receiver
            arguments[offset + 1] = xamlFunctionReference(pluginContext, callback)
        }, delegateType)
    }

    private fun dependencyProperty(klass: IrClass, name: String, visited: MutableSet<IrClass> = mutableSetOf()): IrSimpleFunction? {
        if (!visited.add(klass)) return null
        (if (klass.kind == ClassKind.OBJECT) klass else klass.companionObject())?.let { companion ->
            (property(companion, "${name}Property") ?: property(companion, "${name.replaceFirstChar(Char::lowercase)}Property"))?.getter?.let { return it }
        }
        return klass.superTypes.mapNotNull { it.classOrNull?.owner }.firstNotNullOfOrNull { dependencyProperty(it, name, visited) }
    }

    private fun subscribeProperty(builder: IrBuilderWithScope, klass: IrClass, page: IrExpression,
        state: IrExpression, source: IrExpression, property: IrSimpleFunction,
        changed: IrSimpleFunction = method(klass, xamlBindingsChangedName),
        callback: ((IrBuilderWithScope, IrType) -> IrExpression)? = null): IrExpression = with(builder) {
        val dependencyObject = projection(framework.xamlTypeName("DependencyObject"))
        val dependencyProperty = projection(framework.xamlTypeName("DependencyProperty"))
        val register = dependencyObject.functions.single { it.name.asString() == "registerPropertyChangedCallback" }
        val unregister = dependencyObject.functions.single { it.name.asString() == "unregisterPropertyChangedCallback" }
        val stateClass = requireNotNull(pluginContext.referenceClass(xamlBindingStateId)).owner
        irBlock {
            val dp = irTemporary(irCall(property.symbol).apply { dispatchReceiver = irGetObject(requireNotNull(property.parentClassOrNull).symbol) })
            val delegateType = register.parameters.filter { it.kind == IrParameterKind.Regular }[1].type
            val activation = irTemporary(state)
            val handler = callback?.invoke(this, delegateType)
                ?: weakCallback(this, klass, changed, page, delegateType, irGet(activation))
            val token = irTemporary(irCall(register.symbol).apply {
                dispatchReceiver = irImplicitCast(source, dependencyObject.defaultType)
                arguments[1] = irGet(dp); arguments[2] = handler
            })
            +irCall(stateClass.functions.single { it.name.asString() == "trackProperty" }).apply {
                dispatchReceiver = irGet(activation)
                typeArguments[0] = dependencyObject.defaultType; typeArguments[1] = dependencyProperty.defaultType
                arguments[1] = irImplicitCast(source, dependencyObject.defaultType)
                arguments[2] = irGet(dp); arguments[3] = irGet(token)
                arguments[4] = xamlFunctionReference(pluginContext, unregister)
            }
        }
    }

    private fun subscribeEvent(builder: IrBuilderWithScope, klass: IrClass, page: IrExpression,
        state: IrExpression, source: IrExpression, owner: IrClass, event: String,
        changed: IrSimpleFunction, callback: ((IrBuilderWithScope, IrType) -> IrExpression)? = null): IrExpression = with(builder) {
        val add = owner.functions.single { it.name.asString() == "add$event" }
        val remove = owner.functions.single { it.name.asString() == "remove$event" }
        val ownerType = xamlIrMemberType(source.type, owner, owner.defaultType).makeNotNull()
        val delegateType = xamlIrMemberType(source.type, owner, add.parameters.single { it.kind == IrParameterKind.Regular }.type)
        val removeType = xamlIrMemberType(source.type, owner, remove.parameters.single { it.kind == IrParameterKind.Regular }.type)
        val addType = xamlIrMemberType(source.type, owner, add.returnType)
        irBlock {
            val eventSource = irTemporary(irImplicitCast(source, ownerType))
            val activation = irTemporary(state)
            val handler = irTemporary(callback?.invoke(this, delegateType)
                ?: weakCallback(this, klass, changed, page, delegateType, irGet(activation)))
            val addCall = irCall(add.symbol).apply { type = addType; dispatchReceiver = irGet(eventSource); arguments[1] = irGet(handler) }
            val registration = irGet(irTemporary(xamlEventRegistration(this, addCall, irGet(handler), removeType)))
            +irCall(requireNotNull(pluginContext.referenceClass(xamlBindingStateId)).owner.functions.single {
                it.name.asString() == "trackEvent" }).apply {
                dispatchReceiver = irGet(activation)
                typeArguments[0] = ownerType; typeArguments[1] = removeType
                arguments[1] = irGet(eventSource); arguments[2] = registration
                arguments[3] = lambda(this@irBlock, listOf(ownerType, removeType)) { nested, parameters ->
                    nested.irCall(remove.symbol).apply {
                        dispatchReceiver = nested.irGet(parameters[0]); arguments[1] = nested.irGet(parameters[1])
                    }
                }
            }
        }
    }

    private fun lambda(builder: IrBuilderWithScope, parameterTypes: List<IrType>,
        body: (IrBuilderWithScope, List<IrValueParameter>) -> IrExpression): IrExpression {
        val function = pluginContext.irFactory.buildFun {
            name = SpecialNames.ANONYMOUS
            visibility = DescriptorVisibilities.LOCAL
            returnType = pluginContext.irBuiltIns.unitType
            origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
        }.apply { parent = builder.scope.scopeOwnerSymbol.owner as IrDeclarationParent }
        val parameters = parameterTypes.mapIndexed { index, type -> function.addValueParameter("p$index", type) }
        function.body = DeclarationIrBuilder(pluginContext, function.symbol).irBlockBody {
            +body(this, parameters)
        }
        return IrFunctionExpressionImpl(builder.startOffset, builder.endOffset,
            pluginContext.irBuiltIns.functionN(parameterTypes.size).symbol.typeWith(parameterTypes + pluginContext.irBuiltIns.unitType),
            function, IrStatementOrigin.LAMBDA)
    }

    fun eventSubscription(builder: IrBuilderWithScope, klass: IrClass, binding: WinUIXamlBindingDeclaration,
        receiver: IrExpression, target: IrExpression, scope: IrExpression? = null,
        dataType: IrType? = null, connectionId: Int, bindingState: IrExpression): IrExpression = with(builder) {
        val add = projection(binding.declaringTypeName).functions.single { it.name.asString() == "add${binding.name}" }
        val remove = projection(binding.declaringTypeName).functions.single { it.name.asString() == "remove${binding.name}" }
        val delegateType = add.parameters.single { it.kind == IrParameterKind.Regular }.type
        val delegateClass = requireNotNull(delegateType.classOrNull).owner
        val invoke = delegateClass.functions.single { it.name.asString() == "invoke" }
        val types = invoke.parameters.filter { it.kind == IrParameterKind.Regular }.map { parameter ->
            xamlIrMemberType(delegateType, delegateClass, parameter.type)
        }
        require(types.size == 2) { "Compiled event binding ${binding.name} requires a two-parameter WinRT delegate" }
        val callbackClass = if (scope == null) klass else requireNotNull(pluginContext.referenceClass(xamlBindingScopeId)).owner
        val dispatch = lambda(builder, listOf(callbackClass.defaultType) + types) { body, parameters ->
            val path = binding.expression
            require(path.kind == "member") { "Compiled event ${binding.name} requires a method path" }
            val source = evaluate(requireNotNull(path.receiver), body, klass, {
                if (scope == null) body.irGet(parameters[0]) else convert(body.irCall(requireNotNull(property(callbackClass, "dataRoot")?.getter).symbol).apply {
                    dispatchReceiver = body.irGet(parameters[0])
                }, requireNotNull(dataType).makeNullable(), body, binding.name)
            })
            val functions = functions(requireNotNull(source.type.classOrNull).owner, requireNotNull(path.name))
            val handler = functions.singleOrNull { it.parameters.count { p -> p.kind == IrParameterKind.Regular } == types.size }
                ?: functions.singleOrNull { it.parameters.none { p -> p.kind == IrParameterKind.Regular } }
                ?: error("Compiled event ${binding.name}: missing or ambiguous method ${path.name}")
            nullableCall(source, pluginContext.irBuiltIns.unitType, body) { objectValue -> body.irCall(handler.symbol).apply {
                dispatchReceiver = objectValue
                handler.parameters.filter { it.kind == IrParameterKind.Regular }.forEachIndexed { index, parameter ->
                    arguments[index + 1] = convert(body.irGet(parameters[index + 1]), parameter.type, body, binding.name)
                }
            } }
        }
        val handler = irSamConversion(irCall(runtime("weakXamlBindingCallback")).apply {
            typeArguments[0] = callbackClass.defaultType; typeArguments[1] = types[0]; typeArguments[2] = types[1]
            type = pluginContext.irBuiltIns.functionN(2).symbol.typeWith(types + pluginContext.irBuiltIns.unitType)
            arguments[0] = scope ?: receiver; arguments[1] = dispatch
        }, delegateType)
        irBlock {
            val eventSource = irTemporary(target)
            val callback = irTemporary(handler)
            val registrationType = remove.parameters.single { it.kind == IrParameterKind.Regular }.type
            val addCall = irCall(add.symbol).apply { dispatchReceiver = irGet(eventSource); arguments[1] = irGet(callback) }
            val registration = irTemporary(xamlEventRegistration(this, addCall, irGet(callback), registrationType))
            +irCall(requireNotNull(pluginContext.referenceClass(xamlConnectionStateId)).owner.functions.single {
                it.name.asString() == "trackEvent"
            }).apply {
                dispatchReceiver = eventConnections(this@irBlock, bindingState)
                typeArguments[0] = requireNotNull(remove.dispatchReceiverParameter).type
                typeArguments[1] = registrationType
                arguments[1] = irInt(connectionId)
                arguments[2] = irGet(eventSource)
                arguments[3] = irGet(registration)
                arguments[4] = xamlFunctionReference(pluginContext, remove)
            }
        }
    }

    private fun eventConnections(builder: IrBuilderWithScope, bindingState: IrExpression): IrExpression = with(builder) {
        irCall(requireNotNull(property(requireNotNull(pluginContext.referenceClass(xamlBindingStateId)).owner,
            "eventConnections")?.getter).symbol).apply { dispatchReceiver = bindingState }
    }

    fun disconnectEventBindings(builder: IrBuilderWithScope, bindingState: IrExpression, connectionId: Int): IrExpression = with(builder) {
        irCall(requireNotNull(pluginContext.referenceClass(xamlConnectionStateId)).owner.functions.single {
            it.name.asString() == "disconnect"
        }).apply {
            dispatchReceiver = eventConnections(builder, bindingState)
            arguments[1] = irInt(connectionId)
        }
    }

    private fun converter(builder: IrBuilderWithScope, klass: IrClass, receiver: IrExpression,
        binding: WinUIXamlBindingDeclaration, value: IrExpression, targetType: IrType,
        back: Boolean = false): IrExpression = with(builder) {
        val dictionary = projection(framework.xamlTypeName("ResourceDictionary"))
        val applicationType = projection(framework.xamlTypeName("Application"))
        // CSharpPagePass2.SetConverterLookupRoot takes a ResourceDictionary
        // directly for dictionary files; UI/application roots expose Resources.
        // Use the actual root's accessor so a dictionary template never calls
        // FrameworkElement.get_Resources on a ResourceDictionary instance.
        val resources = if (receiver.type.isSubtypeOfClass(dictionary.symbol)) receiver else {
            val owner = if (receiver.type.isSubtypeOfClass(applicationType.symbol)) applicationType
                else projection(framework.xamlTypeName("FrameworkElement"))
            require(receiver.type.isSubtypeOfClass(owner.symbol)) {
                "${binding.location.line}:${binding.location.column}: compiled XAML converter lookup requires a ResourceDictionary or a root with Resources"
            }
            val getter = requireNotNull(property(owner, "Resources")?.getter)
            irCall(getter.symbol).apply { dispatchReceiver = receiver }
        }
        // ResourceDictionary is projected as MutableMap, as in CsWinRT's
        // IDictionary mapping. Its Kotlin surface uses get/containsKey.
        val lookup = dictionary.functions.single { it.name.asString() == "get" }
        val hasKey = dictionary.functions.single { it.name.asString() == "containsKey" }
        val converters = projection(framework.xamlTypeName("Data.IValueConverter"))
        val call = converters.functions.single { it.name.asString() == if (back) "convertBack" else "convert" }
        irBlock(resultType = call.returnType) {
            val local = irTemporary(resources)
            val application = requireNotNull(applicationType.companionObject())
            val current = requireNotNull(property(application, "Current")?.getter)
            val appResources = requireNotNull(property(applicationType, "Resources")?.getter)
            val found = irTemporary(irIfThenElse(pluginContext.irBuiltIns.anyNType,
                irCall(hasKey.symbol).apply { dispatchReceiver = irGet(local); arguments[1] = irString(requireNotNull(binding.converter)) },
                irCall(lookup.symbol).apply { dispatchReceiver = irGet(local); arguments[1] = irString(requireNotNull(binding.converter)) },
                irCall(lookup.symbol).apply {
                    dispatchReceiver = irCall(appResources.symbol).apply {
                        dispatchReceiver = irCall(current.symbol).apply { dispatchReceiver = irGetObject(application.symbol) }
                    }
                    arguments[1] = irString(requireNotNull(binding.converter))
                }))
            +irCall(call.symbol).apply {
                dispatchReceiver = convert(irGet(found), converters.defaultType, this@with, binding.name)
                arguments[1] = value
                arguments[2] = IrClassReferenceImpl(startOffset, endOffset,
                    pluginContext.irBuiltIns.kClassClass.starProjectedType, requireNotNull(targetType.classOrNull), targetType.makeNotNull())
                arguments[3] = binding.converterParameter?.let(::irString) ?: irNull(pluginContext.irBuiltIns.anyNType)
                arguments[4] = irString(binding.converterLanguage.orEmpty())
            }
        }
    }

    private fun writeBack(binding: WinUIXamlBindingDeclaration, target: IrExpression, builder: IrBuilderWithScope,
        klass: IrClass, root: () -> IrExpression, converterRoot: () -> IrExpression = root,
        namedTargets: ((String, IrBuilderWithScope) -> IrExpression?)? = null): IrExpression = with(builder) {
        val path = binding.bindBack ?: binding.expression
        val expression = requireNotNull(path.receiver) { "TwoWay ${binding.name} requires a writable path" }
        val receiver = evaluate(expression, builder, klass, root, namedTargets = namedTargets)
        val owner = requireNotNull(receiver.type.classOrNull).owner
        val attached = binding.bindBack == null && path.kind == "attached"
        val setter = when {
            binding.bindBack != null -> functions(owner, requireNotNull(path.name)).single {
                it.parameters.count { p -> p.kind == IrParameterKind.Regular } == 1
            }
            path.kind == "index" -> functions(owner, "set").ifEmpty { functions(owner, "put") }.single {
                it.parameters.count { p -> p.kind == IrParameterKind.Regular } == path.arguments.size + 1
            }
            attached -> functions(staticOwner(projection(requireNotNull(path.typeName))), "Set${path.name}").single()
            else -> requireNotNull(property(owner, requireNotNull(path.name))?.setter) { "TwoWay ${binding.name}: ${path.name} is read-only" }
        }
        val valueType = setter.parameters.last { it.kind == IrParameterKind.Regular }.type
        val expected = if (attached) valueType else
            xamlIrMemberType(receiver.type, requireNotNull(setter.parentClassOrNull), valueType)
        val value = if (binding.converter == null) target else converter(builder, klass, converterRoot(), binding, target, expected, back = true)
        nullableCall(receiver, pluginContext.irBuiltIns.unitType, builder) { objectValue -> irBlock {
            +irCall(setter.symbol).apply {
                dispatchReceiver = if (attached) irGetObject(requireNotNull(setter.parentClassOrNull).symbol) else objectValue
                val parameters = setter.parameters.filter { it.kind == IrParameterKind.Regular }
                if (attached) arguments[1] = convert(objectValue, parameters.first().type, this@irBlock, binding.name)
                (if (path.kind == "index" && binding.bindBack == null) path.arguments else emptyList()).forEachIndexed { index, argument ->
                    val parameter = xamlIrMemberType(receiver.type, requireNotNull(setter.parentClassOrNull), parameters[index].type)
                    arguments[index + 1] = convert(evaluate(argument, this@irBlock, klass, root, parameter, namedTargets),
                        parameter, this@irBlock, binding.name)
                }
                arguments[parameters.size] = convert(value, expected, this@irBlock, binding.name)
            }
            +irUnit()
        } }
    }

    private fun trackedPaths(expression: WinUIXamlBindingExpression): List<WinUIXamlBindingExpression> =
        (if (expression.kind in setOf("member", "index", "attached")) listOf(expression) else emptyList()) +
            expression.receiver?.let(::trackedPaths).orEmpty() + expression.arguments.flatMap(::trackedPaths)

    private fun evaluate(expression: WinUIXamlBindingExpression, builder: IrBuilderWithScope, klass: IrClass,
        root: () -> IrExpression, expected: IrType? = null,
        namedTargets: ((String, IrBuilderWithScope) -> IrExpression?)? = null,
        pathAvailable: IrVariable? = null): IrExpression = with(builder) {
        when (expression.kind) {
            "root" -> root()
            "static" -> {
                val owner = projection(requireNotNull(expression.typeName))
                irGetObject(staticOwner(owner).symbol)
            }
            "member" -> {
                val receiver = evaluate(requireNotNull(expression.receiver), builder, klass, root, namedTargets = namedTargets, pathAvailable = pathAvailable)
                val sourceProperty = receiver.type.classOrNull?.owner?.let { property(it, requireNotNull(expression.name)) }
                val getter = sourceProperty?.getter
                val named = if (getter == null && expression.receiver?.kind == "root") namedTargets?.invoke(requireNotNull(expression.name), builder) else null
                if (named != null) named
                else if (getter == null && expression.name == "Value" && receiver.type.isNullable()) receiver
                else {
                    requireNotNull(getter) { "No compiled XAML property ${receiver.type.classFqName}.${expression.name}" }
                    // RootNamedElementStep propagates null after UnloadObject. User
                    // reads retain the generated getter's initialization guard.
                    val field = sourceProperty.takeIf {
                        (it?.origin as? IrDeclarationOrigin.GeneratedByPlugin)?.pluginKey == XamlDeclarationKey
                    }?.backingField?.takeIf { it.type.isNullable() }
                    if (field != null) nullableCall(receiver, field.type, builder, pathAvailable) { target -> irGetField(target, field) }
                    else {
                        val valueType = xamlIrMemberType(receiver.type, requireNotNull(getter.parentClassOrNull), getter.returnType)
                        nullableCall(receiver, valueType, builder, pathAvailable) { target -> irCall(getter.symbol).apply { type = valueType; dispatchReceiver = target } }
                    }
                }
            }
            "call", "index" -> {
                val receiver = evaluate(requireNotNull(expression.receiver), builder, klass, root, namedTargets = namedTargets, pathAvailable = pathAvailable)
                val name = if (expression.kind == "index") "get" else requireNotNull(expression.name)
                val candidates = functions(requireNotNull(receiver.type.classOrNull).owner, name).filter {
                        it.parameters.count { p -> p.kind == IrParameterKind.Regular } == expression.arguments.size
                }
                // Native scalar classes also expose typed equals overloads. Resolve
                // the exact argument signature before reporting ambiguity, rather
                // than assuming JVM's smaller built-in method set on both targets.
                val function = candidates.singleOrNull() ?: run {
                    val argumentTypes = expression.arguments.map {
                        evaluate(it, builder, klass, root, namedTargets = namedTargets).type.makeNotNull()
                    }
                    candidates.singleOrNull { candidate ->
                        candidate.parameters.filter { it.kind == IrParameterKind.Regular }
                            .map { xamlIrMemberType(receiver.type, requireNotNull(candidate.parentClassOrNull), it.type).makeNotNull() } == argumentTypes
                    }
                } ?: error("Missing or ambiguous compiled XAML method ${receiver.type.classFqName}.$name")
                val owner = requireNotNull(function.parentClassOrNull)
                val parameters = function.parameters.filter { it.kind == IrParameterKind.Regular }.map {
                    xamlIrMemberType(receiver.type, owner, it.type)
                }
                val returnType = xamlIrMemberType(receiver.type, owner, function.returnType)
                nullableCall(receiver, if (pathAvailable == null) returnType else returnType.makeNullable(), builder, pathAvailable) { target ->
                    irBlock(resultType = if (pathAvailable == null) returnType else returnType.makeNullable()) {
                        val targetObject = irTemporary(target)
                        val argumentValues = expression.arguments.mapIndexed { index, argument -> irTemporary(
                            evaluate(argument, this, klass, root, parameters[index], namedTargets, pathAvailable)) }
                        val call = irCall(function.symbol).apply {
                            type = returnType
                            dispatchReceiver = irGet(targetObject)
                            argumentValues.forEachIndexed { index, value -> this.arguments[index + 1] =
                                convert(irGet(value), parameters[index], this@irBlock, name) }
                        }
                        +if (pathAvailable == null) call else irIfThenElse(returnType.makeNullable(), irGet(pathAvailable),
                            irImplicitCast(call, returnType.makeNullable()), irNull(returnType.makeNullable()))
                    }
                }
            }
            "cast" -> {
                val target = projection(requireNotNull(expression.typeName)).defaultType
                val value = evaluate(requireNotNull(expression.receiver), builder, klass, root, namedTargets = namedTargets, pathAvailable = pathAvailable)
                // CSharpPagePass2 propagates nullable path steps before updating
                // their children. A cast must preserve an absent selection too.
                nullableCall(value, target, builder) { present ->
                    if (winRTFundamentalTypeForName(requireNotNull(expression.typeName)) != null || expression.typeName in classes)
                        convert(present, target, builder, expression.typeName.orEmpty())
                    else irCall(runtime("asWinRT")).apply { type = target; typeArguments[0] = target; arguments[0] = present }
                }
            }
            "attached" -> {
                val declaringType = projection(requireNotNull(expression.typeName))
                val owner = staticOwner(declaringType)
                val getter = functions(owner, "Get${expression.name}").single()
                val receiver = evaluate(requireNotNull(expression.receiver), builder, klass, root, namedTargets = namedTargets, pathAvailable = pathAvailable)
                nullableCall(receiver, getter.returnType, builder, pathAvailable) { target -> irCall(getter.symbol).apply {
                    dispatchReceiver = irGetObject(owner.symbol); arguments[1] = target
                } }
            }
            "literal" -> when {
                expression.typeName == "null" -> irNull(expected?.makeNullable() ?: pluginContext.irBuiltIns.anyNType)
                expression.typeName == "System.Boolean" || expected?.isBoolean() == true -> irBoolean(expression.value == "true")
                expression.typeName == "System.String" || expected?.isString() == true -> irString(expression.value.orEmpty())
                else -> numericLiteral(requireNotNull(expression.value), expected, builder)
            }
            else -> error("Compiled XAML expression ${expression.kind} needs its capability slice")
        }
    }

    internal fun numericLiteral(value: String, expected: IrType?, builder: IrBuilderWithScope): IrConst = with(builder) {
        // FunctionNumberParam validates the original text against the parameter type.
        // This is the final IR adaptation of the shared metadata classification.
        // FIR uses signed constant carriers with unsigned IR types too; never round
        // their bits through Double or parse a constant again during binding updates.
        val scalar = expected?.classFqName?.asString()?.removePrefix("kotlin.")?.let(::winRTFundamentalTypeForName)
        val type = expected?.makeNotNull() ?: pluginContext.irBuiltIns.doubleType
        when (scalar) {
            WinRTFundamentalType.Int8 -> IrConstImpl.byte(startOffset, endOffset, type, value.toByte())
            WinRTFundamentalType.UInt8 -> IrConstImpl.byte(startOffset, endOffset, type, value.toUByte().toByte())
            WinRTFundamentalType.Int16 -> IrConstImpl.short(startOffset, endOffset, type, value.toShort())
            WinRTFundamentalType.UInt16 -> IrConstImpl.short(startOffset, endOffset, type, value.toUShort().toShort())
            WinRTFundamentalType.Int32 -> IrConstImpl.int(startOffset, endOffset, type, value.toInt())
            WinRTFundamentalType.UInt32 -> IrConstImpl.int(startOffset, endOffset, type, value.toUInt().toInt())
            WinRTFundamentalType.Int64 -> IrConstImpl.long(startOffset, endOffset, type, value.toLong())
            WinRTFundamentalType.UInt64 -> IrConstImpl.long(startOffset, endOffset, type, value.toULong().toLong())
            WinRTFundamentalType.Float -> IrConstImpl.float(startOffset, endOffset, type, value.toFloat())
            WinRTFundamentalType.Double -> IrConstImpl.double(startOffset, endOffset, type, value.toDouble())
            else -> IrConstImpl.double(startOffset, endOffset, pluginContext.irBuiltIns.doubleType, value.toDouble())
        }
    }

    private fun nullableCall(receiver: IrExpression, resultType: IrType, builder: IrBuilderWithScope,
        pathAvailable: IrVariable? = null,
        call: (IrExpression) -> IrExpression): IrExpression = with(builder) {
        if (!receiver.type.isNullable()) call(receiver) else irBlock(resultType = resultType.makeNullable()) {
            val source = irTemporary(receiver)
            +irIfThenElse(resultType.makeNullable(), irNotEquals(irGet(source), irNull(source.type)),
                irImplicitCast(call(irImplicitCast(irGet(source), source.type.makeNotNull())), resultType.makeNullable()),
                irBlock(resultType = resultType.makeNullable()) {
                    pathAvailable?.let { +irSet(it, irBoolean(false)) }
                    +irNull(resultType.makeNullable())
                })
        }
    }

    private fun alternativeValue(expression: WinUIXamlBindingExpression, expected: IrType,
        builder: IrBuilderWithScope, location: String): IrExpression = with(builder) {
        require(expression.kind == "literal") { "$location: compiled binding alternatives require a XAML literal" }
        if (expression.typeName == "null") return@with irNull(expected.makeNullable())
        // BindAssignment.FallbackValueExpression and CSharpPagePass2's setters
        // convert option text to the target member type. Reuse the same literal
        // bridge as x:Property defaults; function arguments stay in evaluate().
        val convert = pluginContext.referenceFunctions(CallableId(FqName("io.github.composefluent.winrt.generated.xaml"),
            Name.identifier("kotlinWinUIXamlMemberValue"))).single()
        irCall(convert).apply {
            type = expected; typeArguments[0] = expected
            arguments[0] = irString(requireNotNull(expression.value) { "$location: missing binding alternative literal" })
        }
    }

    private fun bindingValue(value: IrExpression, expected: IrType, builder: IrBuilderWithScope, location: String): IrExpression = with(builder) {
        // CSharp XamlBindingSetters can pass null strings to the SDK. CsWinRT
        // MarshalString maps those to the empty HSTRING; Kotlin SDK strings are
        // non-null, so perform that adaptation before calling their setters.
        if (expected.isString() && !expected.isNullable() && value.type.isNullable()) return irBlock(resultType = expected) {
            val present = irTemporary(value)
            +irIfThenElse(expected, irEquals(irGet(present), irNull(present.type)), irString(""),
                convert(irImplicitCast(irGet(present), present.type.makeNotNull()), expected, this, location))
        }
        convert(value, expected, builder, location)
    }

    private fun convert(value: IrExpression, expected: IrType, builder: IrBuilderWithScope, location: String): IrExpression = with(builder) {
        if (value.type.classOrNull == expected.classOrNull || expected.isAny() || expected.isNullableAny()) return irImplicitCast(value, expected)
        val sourceType = value.type.classOrNull?.owner
        val conversionName = if (expected.isString()) "toString" else "to${expected.classOrNull?.owner?.name?.asString()}"
        val conversion = sourceType?.functions?.firstOrNull { it.name.asString() == conversionName &&
            it.parameters.none { parameter -> parameter.kind == IrParameterKind.Regular } && it.returnType.classOrNull == expected.classOrNull }
        if (conversion != null) return irCall(conversion.symbol).apply { dispatchReceiver = irImplicitCast(value, value.type.makeNotNull()) }
        if (value.type.isAny() || value.type.isNullableAny()) {
            if (expected.classOrNull?.owner?.kind == ClassKind.INTERFACE) return irCall(runtime("asWinRT")).apply {
                type = expected; typeArguments[0] = expected.makeNotNull(); arguments[0] = value
            }
            return irAs(value, expected)
        }
        if (expected.classOrNull?.let { value.type.isSubtypeOfClass(it) } == true) return irImplicitCast(value, expected)
        val helper = requireNotNull(projection(framework.xamlTypeName("Markup.XamlBindingHelper")).companionObject())
        val convertValue = helper.functions.single { it.name.asString() == "convertValue" }
        irAs(irCall(convertValue.symbol).apply {
            dispatchReceiver = irGetObject(helper.symbol)
            arguments[1] = IrClassReferenceImpl(startOffset, endOffset,
                pluginContext.irBuiltIns.kClassClass.starProjectedType, requireNotNull(expected.classOrNull), expected.makeNotNull())
            arguments[2] = value
        }, expected)
    }
}
