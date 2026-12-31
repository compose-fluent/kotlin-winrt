package io.github.composefluent.winrt.compiler.xaml

import io.github.composefluent.winrt.compiler.callsites.lowering.projectionFunctionReference
import io.github.composefluent.winrt.metadata.WinUIXamlApiInformation
import io.github.composefluent.winrt.metadata.WinUIXamlDeclarationIndex
import io.github.composefluent.winrt.metadata.xamlTypeName
import io.github.composefluent.winrt.runtime.XamlFramework
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetField
import org.jetbrains.kotlin.ir.expressions.IrSetField
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.types.isNullable
import org.jetbrains.kotlin.ir.types.isSubtypeOfClass
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.*

/** Bodies execute on the original page; no generated superclass or second COM identity. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class XamlPageBodies(private val index: WinUIXamlDeclarationIndex, private val semanticOnly: Boolean,
    private val dependencyRegistrars: List<String> = emptyList(),
    private val incremental: Boolean = false) : IrGenerationExtension {
    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        val classes = moduleFragment.files.flatMap { it.declarations }.filterIsInstance<IrClass>()
            .associateBy { it.fqNameWhenAvailable?.asString() }
        val pages = index.pages.associateBy { it.className }
        for (page in index.pages) {
            // The exporter validates the complete page inventory. Only current source classes
            // have mutable IR; untouched executable bodies already belong to the previous round.
            if (incremental && page.className !in classes) continue
            val klass = requireNotNull(classes[page.className]) { "Missing Kotlin XAML class ${page.className}" }
            fun function(name: Name) = klass.declarations.filterIsInstance<IrSimpleFunction>().single { it.name == name }.also {
                check((it.origin as? IrDeclarationOrigin.GeneratedByPlugin)?.pluginKey == XamlDeclarationKey)
            }
            val properties = klass.declarations.filterIsInstance<IrProperty>().filter {
                (it.origin as? IrDeclarationOrigin.GeneratedByPlugin)?.pluginKey == XamlDeclarationKey
            }.associateBy { it.name.asString() }
            val userDeclarations = klass.declarations.filterNot {
                (it.origin as? IrDeclarationOrigin.GeneratedByPlugin)?.pluginKey == XamlDeclarationKey
            }.toList()
            // FIR appends generated declarations. Keep instance state ahead of user initializers;
            // loading itself occurs only at the completed construction call boundary.
            klass.declarations.removeAll(properties.values.toSet())
            klass.declarations.addAll(0, properties.values)
            // C#/C++ generate fields for x:Name. Kotlin exposes typed properties,
            // whose default JVM getters would collide for firstName/FirstName or
            // with inherited SDK getters. Keep their source names and give only
            // these compiler-owned accessors a distinct platform method name.
            pluginContext.referenceClass(ClassId.topLevel(FqName("kotlin.jvm.JvmName")))?.owner?.let { annotation ->
                val constructor = annotation.constructors.single().symbol
                properties.values.mapNotNull { it.getter }.forEach { getter ->
                    val builder = DeclarationIrBuilder(pluginContext, getter.symbol)
                    getter.annotations += builder.irAnnotation(constructor, emptyList()).apply {
                        arguments[0] = builder.irString("getKotlinWinUIXaml_" + getter.correspondingPropertySymbol!!.owner.name.asString())
                    }
                }
            }
            val functions = (listOf(xamlInitializeName, xamlConstructionName, xamlLoadName, xamlDesignConnectionsName, xamlDesignConnectName, xamlConnectName, xamlBindingName) +
                page.properties.flatMap { it.eventFunctions() } +
                if (page.hasCompiledBindings()) listOf(xamlUpdateBindingsName, xamlBindingsChangedName, xamlBindingsLoadingName,
                    xamlBindingsUnloadedName, xamlRefreshBindingsName, xamlDesignBindingsName, xamlStopDesignBindingsName, xamlPageBindingConnectName) + page.bindBackNames() +
                    (if (page.hasTemplateScopes()) xamlScopeNames else emptySet()) else emptyList()).map(::function)
            if (semanticOnly) {
                val error = pluginContext.referenceFunctions(CallableId(FqName("kotlin"), Name.identifier("error"))).single()
                for (method in functions + properties.values.flatMap { listOfNotNull(it.getter, it.setter) }) {
                    method.body = DeclarationIrBuilder(pluginContext, method.symbol).irBlockBody {
                        +irCall(error).apply { arguments[0] = irString("XAML semantic-only artifact must not be executed") }
                    }
                }
                if (page.hasCompiledBindings()) XamlCompiledBindingBodies(pluginContext, classes, pages, index.framework).generate(klass, page, properties)
                continue
            }
            fun runtime(name: String) = pluginContext.referenceFunctions(
                CallableId(FqName("io.github.composefluent.winrt.runtime"), Name.identifier(name))).single()
            fun projection(name: String) = requireNotNull(
                pluginContext.referenceClass(xamlProjectionClassId(name))
                    ?: if (incremental) pluginContext.referenceClass(ClassId.topLevel(FqName(name))) else null
            ) {
                "XAML requires generated projection $name"
            }.owner
            val requireElement = runtime("requireXamlNamedElement")
            val designConnections = function(xamlDesignConnectionsName)
            designConnections.body = DeclarationIrBuilder(pluginContext, designConnections.symbol).irBlockBody {
                val contract = io.github.composefluent.winrt.metadata.WinUIXamlDesignConnections.connections(page).joinToString("\n") { item ->
                    listOf(item.id, io.github.composefluent.winrt.metadata.WinUIXamlDeclarations.designConnectionSignature(item), item.scopeId,
                        if (item.isTemplateChild) 1 else 0, if (item.isScopeRoot) 1 else 0, if (item.isControlTemplateScope()) 1 else 0).joinToString("|")
                }
                +irReturn(irString(contract))
            }
            val designConnect = function(xamlDesignConnectName)
            designConnect.body = DeclarationIrBuilder(pluginContext, designConnect.symbol).irBlockBody {
                val arguments = designConnect.parameters.filter { it.kind == IrParameterKind.Regular }
                if (page.hasCompiledBindings()) {
                    val stateGetter = requireNotNull(properties.getValue(xamlBindingStateName.asString()).getter)
                    val stateClass = requireNotNull(pluginContext.referenceClass(xamlBindingStateId)).owner
                    +irCall(stateClass.functions.single { it.name.asString() == "registerDesignTarget" }).apply {
                        dispatchReceiver = irCall(stateGetter.symbol).apply { dispatchReceiver = irGet(requireNotNull(designConnect.dispatchReceiverParameter)) }
                        this.arguments[1] = irGet(arguments[0]); this.arguments[2] = irGet(arguments[1])
                    }
                }
                for (name in listOf(xamlConnectName) + if (page.hasCompiledBindings()) listOf(xamlPageBindingConnectName) else emptyList()) {
                    +irCall(function(name).symbol).apply {
                        dispatchReceiver = irGet(requireNotNull(designConnect.dispatchReceiverParameter))
                        this.arguments[1] = irGet(arguments[0]); this.arguments[2] = irGet(arguments[1])
                    }
                }
            }
            val connectionState = requireNotNull(properties.getValue(xamlConnectionStateName.asString()).backingField)
            val connectionStateClass = requireNotNull(pluginContext.referenceClass(xamlConnectionStateId)).owner
            connectionState.initializer = DeclarationIrBuilder(pluginContext, connectionState.symbol).run {
                irExprBody(irCallConstructor(connectionStateClass.constructors.single().symbol, emptyList()))
            }
            val connectionStateGetter = requireNotNull(properties.getValue(xamlConnectionStateName.asString()).getter)
            connectionStateGetter.body = DeclarationIrBuilder(pluginContext, connectionStateGetter.symbol).irBlockBody {
                +irReturn(irGetField(irGet(requireNotNull(connectionStateGetter.dispatchReceiverParameter)), connectionState))
            }
            val propertyBodies = XamlPropertyBodies(pluginContext, classes, index.framework)
            propertyBodies.generate(klass, page, properties)
            for (connection in page.connections.filter { it.storageName() != null }) {
                val property = properties.getValue(connection.storageName()!!)
                val field = requireNotNull(property.backingField)
                val getter = requireNotNull(property.getter)
                field.type = getter.returnType.makeNullable()
                field.isFinal = false
                field.initializer = DeclarationIrBuilder(pluginContext, field.symbol).run { irExprBody(irNull(field.type)) }
                getter.body = DeclarationIrBuilder(pluginContext, getter.symbol).irBlockBody {
                    +irReturn(irCall(requireElement).apply {
                        type = getter.returnType
                        typeArguments[0] = getter.returnType
                        arguments[0] = irGetField(irGet(requireNotNull(getter.dispatchReceiverParameter)), field)
                        arguments[1] = irString(page.className); arguments[2] = irString(connection.elementName ?: connection.storageName()!!)
                    })
                }
            }
            if (page.hasCompiledBindings()) {
                properties[xamlHandleName.asString()]?.getter?.takeIf {
                    it.returnType.classOrNull == pluginContext.referenceClass(xamlHandleId)
                }?.let { handle ->
                    handle.body = DeclarationIrBuilder(pluginContext, handle.symbol).irBlockBody {
                        val receiver = requireNotNull(handle.dispatchReceiverParameter)
                        +irReturn(irCall(runtime("winUIXamlPageBindings")).apply {
                            arguments[0] = irCall(requireNotNull(properties.getValue(xamlBindingStateName.asString()).getter).symbol)
                                .apply { dispatchReceiver = irGet(receiver) }
                            arguments[1] = xamlFunctionReference(pluginContext, function(xamlUpdateBindingsName), irGet(receiver))
                        })
                    }
                }
                val bindingProperty = properties.getValue(xamlBindingStateName.asString())
                val bindingField = requireNotNull(bindingProperty.backingField)
                val bindingClass = requireNotNull(pluginContext.referenceClass(xamlBindingStateId)).owner
                bindingField.initializer = DeclarationIrBuilder(pluginContext, bindingField.symbol).run {
                    irExprBody(irCallConstructor(bindingClass.constructors.single().symbol, emptyList()))
                }
                val getter = requireNotNull(bindingProperty.getter)
                getter.body = DeclarationIrBuilder(pluginContext, getter.symbol).irBlockBody {
                    +irReturn(irGetField(irGet(requireNotNull(getter.dispatchReceiverParameter)), bindingField))
                }
                XamlCompiledBindingBodies(pluginContext, classes, pages, index.framework).generate(klass, page, properties)
            }
            val state = requireNotNull(properties.getValue(xamlStateName.asString()).backingField)
            val stateClass = requireNotNull(pluginContext.referenceClass(xamlStateId)).owner
            state.initializer = DeclarationIrBuilder(pluginContext, state.symbol).run {
                irExprBody(irCallConstructor(stateClass.constructors.single().symbol, emptyList()))
            }
            val stateGetter = requireNotNull(properties.getValue(xamlStateName.asString()).getter)
            stateGetter.body = DeclarationIrBuilder(pluginContext, stateGetter.symbol).irBlockBody {
                +irReturn(irGetField(irGet(requireNotNull(stateGetter.dispatchReceiverParameter)), state))
            }
            val load = function(xamlLoadName)
            val localRegistrars = classes.values.filter { it.fqNameWhenAvailable?.parent()?.asString() ==
                "io.github.composefluent.winrt.generated.xaml" && it.name.asString().startsWith("KotlinXamlApplicationDefinitions") }
            val applicationDefinitions = (localRegistrars + dependencyRegistrars.mapNotNull {
                pluginContext.referenceClass(ClassId.topLevel(FqName(it)))?.owner
            }).distinctBy { it.fqNameWhenAvailable }.sortedBy { it.fqNameWhenAvailable?.asString() }
            check(applicationDefinitions.isNotEmpty()) { "XAML application definitions were not generated before Kotlin compilation" }
            val applicationMetadata = requireNotNull(projection(index.framework.xamlTypeName("Application")).companionObject())
            val loadComponent = applicationMetadata.functions.single { it.name.asString() == "loadComponent" &&
                it.parameters.count { p -> p.kind == IrParameterKind.Regular } == 2 }
            val uri = projection("Windows.Foundation.Uri").constructors.single {
                it.parameters.filter { p -> p.kind == IrParameterKind.Regular }.let { p ->
                    p.size == 1 && p[0].type.classFqName?.asString() == "kotlin.String"
                }
            }
            load.body = DeclarationIrBuilder(pluginContext, load.symbol).irBlockBody {
                // Enrol before defaults and LoadComponent, which can connect and then fail.
                +irCall(runtime("registerWinUIXamlComponent")).apply {
                    arguments[0] = irGetField(irGet(requireNotNull(load.dispatchReceiverParameter)), connectionState)
                    arguments[1] = if (page.hasCompiledBindings()) {
                        irGetField(irGet(requireNotNull(load.dispatchReceiverParameter)),
                            requireNotNull(properties.getValue(xamlBindingStateName.asString()).backingField))
                    } else irNull()
                }
                applicationDefinitions.forEach { registrar ->
                    +irCall(registrar.functions.single { it.name.asString() == "registerAll" }.symbol).apply {
                        dispatchReceiver = irGetObject(registrar.symbol)
                    }
                }
                propertyBodies.defaults(this, page, properties) {
                    irGet(requireNotNull(load.dispatchReceiverParameter))
                }.forEach { +it }
                // SDK CppWinRT_AppPass1 emits an empty InitializeComponent for UWP:
                // the system loads App.xaml after the Application callback returns.
                // WinUI 3 and ordinary UWP pages explicitly call LoadComponent.
                if (!(index.framework == XamlFramework.UWP && page.isApplication)) +irCall(loadComponent.symbol).apply {
                    dispatchReceiver = irGetObject(applicationMetadata.symbol)
                    arguments[1] = irGet(requireNotNull(load.dispatchReceiverParameter))
                    arguments[2] = irCallConstructor(uri.symbol, emptyList()).apply {
                        arguments[0] = irString("ms-appx:///" + page.resourcePath)
                    }
                }
                if (page.hasCompiledBindings()) {
                    val bindings = XamlCompiledBindingBodies(pluginContext, classes, pages, index.framework)
                    +bindings.lifecycleSubscription(this, klass, page, function(xamlBindingsLoadingName), irGet(requireNotNull(load.dispatchReceiverParameter)), true)
                    +bindings.lifecycleSubscription(this, klass, page, function(xamlBindingsUnloadedName), irGet(requireNotNull(load.dispatchReceiverParameter)), false)
                }
                +irCall(runtime("completeWinUIXamlHotReloadComponent")).apply {
                    arguments[0] = irGet(requireNotNull(load.dispatchReceiverParameter))
                    arguments[1] = irString(page.className)
                    arguments[2] = irString(page.resourcePath)
                    arguments[3] = irString(page.sourceHash)
                    arguments[4] = irGetField(irGet(requireNotNull(load.dispatchReceiverParameter)), connectionState)
                }
            }
            val initialize = function(xamlInitializeName)
            val stateLoad = stateClass.functions.single { it.name.asString() == "loadMarkup" }
            initialize.body = DeclarationIrBuilder(pluginContext, initialize.symbol).irBlockBody {
                +irCall(stateLoad.symbol).apply {
                    dispatchReceiver = irGetField(irGet(requireNotNull(initialize.dispatchReceiverParameter)), state)
                    arguments[1] = xamlFunctionReference(pluginContext, load, irGet(requireNotNull(initialize.dispatchReceiverParameter)))
                }
            }
            val complete = function(xamlConstructionName)
            val dispatch = stateClass.functions.single { it.name.asString() == "completeConstruction" }
            complete.body = DeclarationIrBuilder(pluginContext, complete.symbol).irBlockBody {
                val receiver = requireNotNull(complete.dispatchReceiverParameter)
                +irCall(dispatch.symbol).apply {
                    dispatchReceiver = irGetField(irGet(receiver), state)
                    arguments[1] = irGet(receiver)
                }
            }
            val binding = function(xamlBindingName)
            check(binding.returnType.isNullable()) { "IComponentConnector projection must have nullable GetBindingConnector" }
            binding.body = DeclarationIrBuilder(pluginContext, binding.symbol).irBlockBody {
                +irReturn(irWhen(binding.returnType, mutableListOf()).apply {
                    val connectionId = binding.parameters.first { it.kind == IrParameterKind.Regular }
                    page.connections.filter { root -> root.isScopeRoot && !root.isTemplateChild &&
                        page.connections.any { it.scopeId == root.scopeId && !it.isTemplateChild && it.bindings.isNotEmpty() }
                    }.forEach { root ->
                        val connector = classes.values.single { it.fqNameWhenAvailable?.parent()?.asString() ==
                            "io.github.composefluent.winrt.generated.xaml" && it.name.asString().startsWith("KotlinXamlPageBindingConnector") }
                        branches += irBranch(xamlCondition(pluginContext, irEquals(irGet(connectionId), irInt(root.id)), root.apiInformation),
                            irCallConstructor(connector.constructors.single().symbol, emptyList()).apply {
                                arguments[0] = irGet(requireNotNull(binding.dispatchReceiverParameter))
                            })
                    }
                    if (page.hasTemplateScopes()) {
                        val connector = classes.values.single { it.fqNameWhenAvailable?.parent()?.asString() ==
                            "io.github.composefluent.winrt.generated.xaml" && it.name.asString().startsWith("KotlinXamlBindingScopeConnector") }
                        val target = binding.parameters.last { it.kind == IrParameterKind.Regular }
                        page.connections.filter { it.isScopeRoot && it.isTemplateChild }.forEach { root ->
                            branches += irBranch(xamlCondition(pluginContext, irEquals(irGet(connectionId), irInt(root.id)), root.apiInformation),
                                irCallConstructor(connector.constructors.single().symbol, emptyList()).apply {
                                    arguments[0] = irGet(requireNotNull(binding.dispatchReceiverParameter))
                                    arguments[1] = irInt(root.scopeId); arguments[2] = irGet(target)
                                    arguments[3] = irBoolean(root.isControlTemplateScope())
                                    arguments[4] = irGetField(irGet(requireNotNull(binding.dispatchReceiverParameter)), connectionState)
                                })
                        }
                    }
                    branches += irElseBranch(irNull(binding.returnType))
                })
            }

            // CSharpPagePass2 emits separate Connect bodies on the page and its
            // binding object; ordinary handlers must never run on both paths.
            for ((connect, bindingOnly) in listOf(function(xamlConnectName) to false) +
                if (page.hasCompiledBindings()) listOf(function(xamlPageBindingConnectName) to true) else emptyList()) {
                val parameters = connect.parameters.filter { it.kind == IrParameterKind.Regular }
                val cast = runtime("asWinRT")
                connect.body = DeclarationIrBuilder(pluginContext, connect.symbol).irBlockBody {
                    +irWhen(pluginContext.irBuiltIns.unitType, mutableListOf()).apply {
                        for (connection in page.connections.filter {
                            if (bindingOnly) !it.isTemplateChild && it.bindings.isNotEmpty()
                            else it.storageName() != null || it.events.isNotEmpty()
                        }) {
                            branches += irBranch(xamlCondition(pluginContext, irEquals(irGet(parameters[0]), irInt(connection.id)), connection.apiInformation), irBlock {
                                val targetType = classes[connection.typeName]?.defaultType
                                    ?: projection(connection.typeName).defaultType
                                val target = irTemporary(irCall(cast).apply {
                                    type = targetType; typeArguments[0] = targetType; arguments[0] = irGet(parameters[1])
                                })
                                if (!bindingOnly && connection.events.isNotEmpty()) {
                                    val disconnect = if (connection.isTemplateChild) "disconnectTemplate" else "disconnect"
                                    +irCall(connectionStateClass.functions.single { it.name.asString() == disconnect }).apply {
                                        dispatchReceiver = irGetField(irGet(requireNotNull(connect.dispatchReceiverParameter)), connectionState)
                                        arguments[1] = irInt(connection.id)
                                        if (connection.isTemplateChild) arguments[2] = irGet(target)
                                    }
                                }
                                // A typed disconnect may have synchronously retired the owner.
                                // Admit the publisher before publishing fields or adding callbacks.
                                val accepted = irCall(connectionStateClass.functions.single {
                                    it.name.asString() == "acceptConnection"
                                }).apply {
                                    dispatchReceiver = irGetField(irGet(requireNotNull(connect.dispatchReceiverParameter)), connectionState)
                                    arguments[1] = irGet(target)
                                }
                                +irIfThen(pluginContext.irBuiltIns.unitType,
                                    irEquals(accepted, irBoolean(false)), irReturn(irUnit()))
                                connection.storageName()?.let { fieldName ->
                                    +irSetField(irGet(requireNotNull(connect.dispatchReceiverParameter)),
                                        requireNotNull(properties.getValue(fieldName).backingField), irGet(target))
                                }
                                if (!bindingOnly && !connection.isTemplateChild) {
                                    (connection.elementName ?: connection.fieldName)?.let { name ->
                                        +irCall(runtime("registerWinUIXamlHotReloadElement")).apply {
                                            arguments[0] = irGet(requireNotNull(connect.dispatchReceiverParameter))
                                            arguments[1] = irString(page.className)
                                            arguments[2] = irString(page.resourcePath)
                                            arguments[3] = irString(page.sourceHash)
                                            arguments[4] = irString(name)
                                            arguments[5] = irGet(target)
                                            arguments[6] = irString(connection.bindings.map { it.name }.distinct().joinToString("\n"))
                                        }
                                    }
                                }
                                for (event in if (bindingOnly) emptyList() else connection.events) {
                                    val add = (classes[event.declaringTypeName] ?: projection(event.declaringTypeName)).functions.single {
                                        it.name.asString() == "add${event.name}" && it.parameters.count { p -> p.kind == IrParameterKind.Regular } == 1
                                    }
                                    val delegateType = add.parameters.single { it.kind == IrParameterKind.Regular }.type
                                    val handler = requireNotNull(xamlIrFunctions(klass, event.handlerName).singleOrNull {
                                        xamlEventHandlerMatches(it, delegateType)
                                    }) {
                                        "${page.resourcePath}:${event.location.line}:${event.location.column}: " +
                                            "handler ${event.handlerName} no longer matches a unique overload for ${event.delegateTypeName}; rebuild XAML semantic symbols"
                                    }
                                    val remove = (classes[event.declaringTypeName] ?: projection(event.declaringTypeName)).functions.single {
                                        it.name.asString() == "remove${event.name}" && it.parameters.count { p -> p.kind == IrParameterKind.Regular } == 1
                                    }
                                    val receiver = requireNotNull(connect.dispatchReceiverParameter)
                                    +guardXaml(pluginContext, event.apiInformation, xamlEventSubscription(pluginContext, irGetField(irGet(receiver), connectionState),
                                        connection.id, target, irGet(receiver), connection.isTemplateChild, false, add, remove
                                    ) { body, publisher, component, edge ->
                                        xamlReloadableEvent(pluginContext, body, klass, component, publisher, delegateType,
                                            handler, page.className, page.resourcePath, page.sourceHash,
                                            connection.elementName.takeUnless { connection.isTemplateChild }, event.name, edge)
                                    })
                                }
                                if (bindingOnly && connection.bindings.any { it.isEvent }) {
                                    +XamlCompiledBindingBodies(pluginContext, classes, pages, index.framework).disconnectEventBindings(this,
                                        irGetField(irGet(requireNotNull(connect.dispatchReceiverParameter)),
                                            requireNotNull(properties.getValue(xamlBindingStateName.asString()).backingField)), connection.id)
                                }
                                for (event in connection.bindings.filter { bindingOnly && it.isEvent }) {
                                    +XamlCompiledBindingBodies(pluginContext, classes, pages, index.framework).eventSubscription(this, klass, event,
                                        irGet(requireNotNull(connect.dispatchReceiverParameter)), irGet(target), connectionId = connection.id,
                                        bindingState = irGetField(irGet(requireNotNull(connect.dispatchReceiverParameter)),
                                            requireNotNull(properties.getValue(xamlBindingStateName.asString()).backingField)))
                                }
                                if (bindingOnly && connection.canBeInstantiatedLater) {
                                    val receiver = requireNotNull(connect.dispatchReceiverParameter)
                                    val bindingState = requireNotNull(properties.getValue(xamlBindingStateName.asString()).backingField)
                                    val stateType = requireNotNull(pluginContext.referenceClass(xamlBindingStateId)).owner
                                    +irIfThen(pluginContext.irBuiltIns.unitType,
                                        irCall(stateType.functions.single { it.name.asString() == "connected" }).apply {
                                            dispatchReceiver = irGetField(irGet(receiver), bindingState)
                                            arguments[1] = irInt(connection.id)
                                        }, irCall(function(xamlBindingsChangedName).symbol).apply {
                                            dispatchReceiver = irGet(receiver); arguments[1] = irNull(); arguments[2] = irNull()
                                        })
                                }
                                +irUnit()
                            })
                        }
                        // Connect ignores unknown IDs, including pages without any
                        // generated fields or events. Native requires a nonempty when.
                        branches += irBranch(irTrue(), irUnit())
                    }
                }
            }
            // FIR2IR can optimize same-class default-property reads to IrGetField
            // before this extension replaces the getter. Preserve the named-element
            // load guard for user bodies, without changing generated nullable scope
            // probes used by deferred bindings.
            val guardedFields = page.connections.mapNotNull { connection ->
                connection.storageName()?.let(properties::get)?.let { property ->
                    requireNotNull(property.backingField).symbol to requireNotNull(property.getter)
                }
            }.toMap()
            val propertySetters = page.properties.mapNotNull { declaration ->
                properties.getValue(declaration.name).let { property ->
                    property.setter?.let { requireNotNull(property.backingField).symbol to it }
                }
            }.toMap()
            val guardReads = object : IrElementTransformerVoidWithContext() {
                override fun visitGetField(expression: IrGetField): IrExpression {
                    val value = super.visitGetField(expression) as IrGetField
                    val getter = guardedFields[value.symbol] ?: return value
                    val scope = currentScope?.scope?.scopeOwnerSymbol ?: return value
                    return DeclarationIrBuilder(pluginContext, scope, value.startOffset, value.endOffset).irCall(getter.symbol).apply {
                        dispatchReceiver = value.receiver
                    }
                }
                override fun visitSetField(expression: IrSetField): IrExpression {
                    val value = super.visitSetField(expression) as IrSetField
                    val setter = propertySetters[value.symbol] ?: return value
                    val scope = currentScope?.scope?.scopeOwnerSymbol ?: return value
                    return DeclarationIrBuilder(pluginContext, scope, value.startOffset, value.endOffset).irCall(setter.symbol).apply {
                        dispatchReceiver = value.receiver; arguments[1] = value.value
                    }
                }
            }
            userDeclarations.forEach { it.transform(guardReads, null) }
        }
    }

}

/** Native links the same page KLIB into production and development binaries. */
internal fun IrBuilderWithScope.xamlDevelopmentBuild(context: IrPluginContext): IrExpression =
    irCall(context.referenceFunctions(CallableId(FqName("io.github.composefluent.winrt.runtime"),
        Name.identifier("isWinUIXamlDevelopmentBuild"))).single())

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun IrBuilderWithScope.xamlFunctionReference(
    context: IrPluginContext, function: IrSimpleFunction, receiver: IrExpression? = null,
): IrExpression {
    val signature = (if (receiver == null) listOfNotNull(function.dispatchReceiverParameter?.type) else emptyList()) +
        function.parameters.filter { it.kind == IrParameterKind.Regular }.map { it.type } + function.returnType
    val type = context.irBuiltIns.functionN(signature.size - 1).symbol.typeWith(signature)
    return projectionFunctionReference(context, scope.getLocalDeclarationParent(), function, type, receiver)
}

/** CsWinRT owns ABI tokens; mapped INPC/INCC events remove the original handler. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun xamlEventRegistration(builder: IrBuilderWithScope, addCall: IrExpression,
    handler: IrExpression, removeType: IrType): IrExpression = with(builder) {
    if (removeType == handler.type) irBlock(resultType = removeType) {
        +addCall
        +handler
    } else {
        require(removeType == addCall.type) { "XAML event has incompatible add/remove signatures" }
        addCall
    }
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun IrBuilderWithScope.xamlCondition(
    context: IrPluginContext, enabled: IrExpression, query: WinUIXamlApiInformation?,
): IrExpression {
    if (query == null) return enabled
    val api = requireNotNull(context.referenceClass(ClassId.topLevel(
        FqName("io.github.composefluent.winrt.runtime.WinUIXamlApiInformation"))))
    val evaluate = api.owner.functions.single { it.name.asString() == "evaluate" }
    val test = irCall(evaluate.symbol).apply {
        dispatchReceiver = irGetObject(api)
        arguments[1] = irString(query.memberName)
        arguments[2] = irString(query.uniqueName)
        arguments[3] = irBoolean(query.inverted)
        arguments[4] = irCall(context.referenceFunctions(CallableId(FqName("kotlin"), Name.identifier("arrayOf"))).single()).apply {
            type = context.irBuiltIns.arrayClass.typeWith(context.irBuiltIns.stringType)
            typeArguments[0] = context.irBuiltIns.stringType
            arguments[0] = irVararg(context.irBuiltIns.stringType, query.parameters.map { irString(it) })
        }
    }
    return irIfThenElse(context.irBuiltIns.booleanType, enabled, test, irBoolean(false))
}

internal fun IrBuilderWithScope.guardXaml(
    context: IrPluginContext, query: WinUIXamlApiInformation?, action: IrExpression,
): IrExpression = if (query == null) action else
    irIfThen(context.irBuiltIns.unitType, xamlCondition(context, irBoolean(true), query), action)
