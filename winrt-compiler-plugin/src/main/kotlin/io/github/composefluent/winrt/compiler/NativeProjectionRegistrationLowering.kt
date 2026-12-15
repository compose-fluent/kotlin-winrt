package io.github.composefluent.winrt.compiler

import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.declarations.addConstructor
import org.jetbrains.kotlin.ir.builders.declarations.buildClass
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irDelegatingConstructorCall
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrInstanceInitializerCallImpl
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.constructors
import org.jetbrains.kotlin.ir.util.createThisReceiverParameter
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.transformChildrenVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import java.security.MessageDigest

// A registration literal denotes the class itself. The declaration's
// default type would refer to type parameters outside their owning scope.
internal fun IrPluginContext.projectionClassLiteral(symbol: IrClassSymbol): IrClassReference {
    val classType = symbol.starProjectedType
    return IrClassReferenceImpl(0, 0, irBuiltIns.kClassClass.typeWith(classType), symbol, classType)
}

/** Native counterpart of Runtime2 TypeMapInfo's per-type metadata provider initialization. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun initializeNativeProjectionMetadata(
    module: IrModuleFragment,
    context: IrPluginContext,
    entries: List<KotlinWinRTProjectionRegistrarEntry>,
) {
    val byMetadata = entries.filter { it.metadataClassName.isNotBlank() }.groupBy { it.metadataClassName }
    if (byMetadata.isEmpty()) return
    val register = requireNotNull(context.findFunctionSymbols(
        CallableId(FqName("io.github.composefluent.winrt.runtime"), Name.identifier("registerGeneratedProjectionTypeIndex")),
        module.files.first(),
    ).singleOrNull { symbol -> symbol.owner.parameters.count { it.kind == IrParameterKind.Regular } == 5 })
    module.acceptChildrenVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
        override fun visitClass(declaration: IrClass) {
            declaration.acceptChildrenVoid(this)
            val registrations = byMetadata[declaration.fqNameWhenAvailable?.asString()] ?: return
            val projectedClass = declaration.parent as IrClass
            declaration.declarations.filterIsInstance<IrConstructor>().forEach { constructor ->
                val body = constructor.body as? IrBlockBody ?: return@forEach
                val builder = DeclarationIrBuilder(context, constructor.symbol)
                val calls = registrations.map { entry ->
                    require(projectedClass.fqNameWhenAvailable?.asString() == entry.kotlinClassName)
                    builder.irCall(register).apply {
                        arguments[0] = context.projectionClassLiteral(projectedClass.symbol)
                        arguments[1] = builder.irString(entry.projectedTypeName)
                        arguments[2] = builder.irString(entry.kind)
                        arguments[3] = builder.irString(entry.baseTypeName)
                        arguments[4] = builder.irString(entry.interfaceIid)
                    }
                }
                val returnIndex = body.statements.indexOfFirst { it is IrReturn && it.returnTargetSymbol == constructor.symbol }
                body.statements.addAll(if (returnIndex >= 0) returnIndex else body.statements.size, calls)
            }
        }
    })
}

/**
 * CsWinRT 3 keeps SDK types in one implementation assembly (ImplGenerator.EmitTypeForwards),
 * while InteropGenerator tracks concrete type signatures at interop uses. Native has no assembly
 * forwarding or reflection loader: preserve that ownership, but attach registration edges to the
 * using body rather than a module-wide table of every SDK KClass. Unreachable bodies and their
 * registrations can then be eliminated together by the Native linker.
 *
 * Each use touches the type's metadata singleton. Runtime-owned/mapped declarations without
 * Metadata get a generated singleton with a private constructor instead. Its initialization
 * performs registration once; repeating it in a using body would parse IIDs and rebuild the
 * runtime type maps on every call. Like Metadata, the singleton is lazy and only reachable
 * through actual uses, without an exported helper function that becomes a Native DLL root.
 * Internal class visibility also supports cross-file and serialized public inline uses.
 * Collect before editing bodies so the new expressions never become discovery roots.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun lowerNativeProjectionRegistrations(
    module: IrModuleFragment,
    context: IrPluginContext,
    entries: List<KotlinWinRTProjectionRegistrarEntry>,
) {
    if (entries.isEmpty()) return
    val lookupFile = module.files.firstOrNull() ?: return
    val byClass = entries.groupBy { it.kotlinClassName }
    val byMetadata = entries.filter { it.metadataClassName.isNotBlank() }.groupBy { it.metadataClassName }
    val resolved = mutableMapOf<KotlinWinRTProjectionRegistrarEntry, Pair<IrClassSymbol, IrClassSymbol?>>()
    val registrationObjects = mutableMapOf<KotlinWinRTProjectionRegistrarEntry, IrClassSymbol>()
    val pending = mutableListOf<() -> Unit>()
    val registrationsByBody = mutableMapOf<IrBody, List<KotlinWinRTProjectionRegistrarEntry>>()
    val privateGetters = mutableMapOf<IrSimpleFunction, IrBody>()
    val callerInitializedGetters = mutableSetOf<IrBody>()
    val uses = NativeProjectionUseCollector(entries)
    // Runtime2 ABI.System.Type resolves metadata names through the assembly's type
    // map, including types whose constructors have not run. Native needs the same
    // identity surface for a dynamic TypeName result. Keep it bounded to semantic
    // uses in this compilation, and keep full Metadata/ABI initialization lazy.
    val typeNameEntries = uses.collect(module, includeDeclarations = true)
    var typeNameIndex: IrClassSymbol? = null
    val register = requireNotNull(context.findFunctionSymbols(
        CallableId(FqName("io.github.composefluent.winrt.runtime"), Name.identifier("registerGeneratedProjectionTypeIndex")),
        lookupFile,
    ).singleOrNull { symbol -> symbol.owner.parameters.count { it.kind == IrParameterKind.Regular } == 5 })

    fun needsTypeNameIndex(body: IrBody): Boolean {
        var found = false
        body.acceptChildrenVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                if (found) return
                if (element is IrCall && element.type.classOrNull?.owner?.fqNameWhenAvailable?.asString() == "kotlin.reflect.KClass") {
                    val owner = element.symbol.owner.parent as? IrClass
                    found = owner?.fqNameWhenAvailable?.asString() in byClass
                }
                if (!found) element.acceptChildrenVoid(this)
            }
            // A declaration only creates a lookup edge when its own body executes.
            override fun visitFunction(declaration: IrFunction) = Unit
            override fun visitClass(declaration: IrClass) = Unit
        })
        return found
    }

    fun typeNameIndex(builder: DeclarationIrBuilder): IrExpression {
        val holder = typeNameIndex ?: run {
            val identity = "${module.name}|type-names|" + typeNameEntries.joinToString { it.projectedTypeName }
            val suffix = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
                .take(16).joinToString("") { "%02x".format(it) }
            val holder = context.irFactory.buildClass {
                name = Name.identifier("WinRTProjectionTypeNames_$suffix")
                kind = ClassKind.OBJECT
                visibility = DescriptorVisibilities.INTERNAL
                modality = Modality.FINAL
            }.apply {
                parent = lookupFile
                superTypes = listOf(context.irBuiltIns.anyType)
                createThisReceiverParameter()
            }
            val constructor = holder.addConstructor {
                isPrimary = true
                visibility = DescriptorVisibilities.PRIVATE
            }
            constructor.body = DeclarationIrBuilder(context, constructor.symbol).irBlockBody {
                +irDelegatingConstructorCall(context.irBuiltIns.anyClass.owner.constructors.single())
                +IrInstanceInitializerCallImpl(0, 0, holder.symbol, context.irBuiltIns.unitType)
                typeNameEntries.forEach { entry ->
                    val projectedClass = requireNotNull(context.findClassSymbol(ClassId.topLevel(FqName(entry.kotlinClassName)), lookupFile))
                    +irCall(register).apply {
                        arguments[0] = context.projectionClassLiteral(projectedClass)
                        arguments[1] = irString(entry.projectedTypeName)
                        arguments[2] = irString(entry.kind)
                        arguments[3] = irString(entry.baseTypeName)
                        arguments[4] = irString(entry.interfaceIid)
                    }
                }
            }
            lookupFile.declarations += holder
            holder.symbol.also { typeNameIndex = it }
        }
        return builder.irGetObject(holder)
    }

    fun registration(entry: KotlinWinRTProjectionRegistrarEntry, builder: DeclarationIrBuilder): IrExpression {
        val (projectedClass, metadataClass) = resolved.getOrPut(entry) {
            val projectedClass = requireNotNull(context.findClassSymbol(
                ClassId.topLevel(FqName(entry.kotlinClassName)), lookupFile,
            )) { "Cannot resolve Native projection type ${entry.kotlinClassName}" }
            val metadataClass = entry.metadataClassName.takeIf(String::isNotBlank)?.let { name ->
                requireNotNull(projectedClass.owner.declarations.filterIsInstance<IrClass>()
                    .singleOrNull { it.fqNameWhenAvailable?.asString() == name }?.symbol) {
                    "Cannot resolve Native projection metadata $name"
                }
            }
            projectedClass to metadataClass
        }
        if (metadataClass != null) return builder.irGetObject(metadataClass)
        val holder = registrationObjects.getOrPut(entry) {
            // Module identity avoids collisions when separate KLIBs use the same mapped type
            // from the same package. Each module still goes through the runtime's ownership
            // validation on first use, so conflicting projections cannot bypass that check.
            val identity = "${module.name}|${entry.kotlinClassName}|${entry.projectedTypeName}"
            val suffix = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
                .take(16).joinToString("") { "%02x".format(it) }
            val holder = context.irFactory.buildClass {
                name = Name.identifier("WinRTProjectionTypeRegistration_$suffix")
                kind = ClassKind.OBJECT
                visibility = DescriptorVisibilities.INTERNAL
                modality = Modality.FINAL
            }.apply {
                parent = lookupFile
                superTypes = listOf(context.irBuiltIns.anyType)
                createThisReceiverParameter()
            }
            val constructor = holder.addConstructor {
                isPrimary = true
                visibility = DescriptorVisibilities.PRIVATE
            }
            constructor.body = DeclarationIrBuilder(context, constructor.symbol).irBlockBody {
                +irDelegatingConstructorCall(context.irBuiltIns.anyClass.owner.constructors.single())
                +IrInstanceInitializerCallImpl(0, 0, holder.symbol, context.irBuiltIns.unitType)
                +irCall(register).apply {
                    arguments[0] = context.projectionClassLiteral(projectedClass)
                    arguments[1] = irString(entry.projectedTypeName)
                    arguments[2] = irString(entry.kind)
                    arguments[3] = irString(entry.baseTypeName)
                    arguments[4] = irString(entry.interfaceIid)
                }
            }
            lookupFile.declarations += holder
            holder.symbol
        }
        return builder.irGetObject(holder)
    }

    // C++/WinRT's generated shim already knows the interfaces of its receiver.
    // A local Native implementation can publish their identities once when its
    // required Metadata object is initialized. Other modules still validate
    // their own registrar entries, including any incompatible declarations.
    val receiverInterfaces = mutableMapOf<IrClass, Set<KotlinWinRTProjectionRegistrarEntry>>()
    val metadataInterfaces = mutableMapOf<KotlinWinRTProjectionRegistrarEntry, Set<KotlinWinRTProjectionRegistrarEntry>>()
    val initializeReceiverInterfaces = mutableListOf<() -> Unit>()
    for (file in module.files) for (owner in file.declarations.filterIsInstance<IrClass>()) {
        val entry = byClass[owner.fqNameWhenAvailable?.asString()]?.singleOrNull() ?: continue
        if (entry.kind != "RuntimeClass" || entry.metadataClassName.isEmpty()) continue
        val interfaces = owner.superTypes.flatMap { byClass[it.classOrNull?.owner?.fqNameWhenAvailable?.asString()].orEmpty() }
            .filterTo(linkedSetOf()) { it.kind == "Interface" && it.metadataClassName.isEmpty() }
        if (interfaces.isEmpty()) continue
        val metadata = owner.declarations.filterIsInstance<IrClass>().singleOrNull {
            it.kind == ClassKind.OBJECT && it.fqNameWhenAvailable?.asString() == entry.metadataClassName
        } ?: continue
        val constructor = metadata.constructors.singleOrNull() ?: continue
        val body = constructor.body as? IrBlockBody ?: continue
        val delegation = body.statements.firstOrNull() as? IrDelegatingConstructorCall ?: continue
        if (delegation.symbol.owner.parent != context.irBuiltIns.anyClass.owner ||
            !constructorsReadMetadata(owner, metadata)) continue
        receiverInterfaces[owner] = interfaces
        metadataInterfaces[entry] = interfaces
        initializeReceiverInterfaces += {
            val builder = DeclarationIrBuilder(context, constructor.symbol)
            // Before field initializers or authored code can reenter construction.
            body.statements.addAll(1, interfaces.map { registration(it, builder) })
        }
    }

    module.transformChildrenVoid(object : IrElementTransformerVoidWithContext() {
        override fun visitBody(body: IrBody): IrBody {
            val result = super.visitBody(body)
            val scope = currentScope?.scope?.scopeOwnerSymbol ?: return result
            // Const fields remain literals in both header and implementation KLIBs. Their
            // values are observed at actual read/use sites, not registered during declaration.
            if ((scope.owner as? IrField)?.correspondingPropertySymbol?.owner?.isConst == true) return result
            // A projection's own constructor/metadata must not recursively initialize its
            // Metadata (notably while enum entries are still being constructed). The owning
            // Metadata constructor performs registration; callers root that existing object.
            val enclosingEntries = mutableSetOf<KotlinWinRTProjectionRegistrarEntry>()
            var enclosing = (scope.owner as? IrDeclaration)?.parent
            while (enclosing is IrDeclaration) {
                if (enclosing is IrClass) {
                    val name = enclosing.fqNameWhenAvailable?.asString()
                    byClass[name]?.let(enclosingEntries::addAll)
                    byMetadata[name]?.let(enclosingEntries::addAll)
                }
                enclosing = enclosing.parent
            }
            val function = scope.owner as? IrSimpleFunction
            val receiver = function?.takeIf { it.dispatchReceiverParameter != null }?.parent as? IrClass
            val dependencies = uses.collect(result).filterNot { it in enclosingEntries }
            val covered = buildSet<KotlinWinRTProjectionRegistrarEntry> {
                receiverInterfaces[receiver]?.let(::addAll)
                dependencies.forEach { metadataInterfaces[it]?.let(::addAll) }
            }
            val selected = dependencies.filterNot { it in covered }
            val initializeTypeNames = typeNameEntries.isNotEmpty() && needsTypeNameIndex(result)
            registrationsByBody[result] = dependencies
            val property = function?.correspondingPropertySymbol?.owner
            val returned = (result as? IrBlockBody)?.statements?.singleOrNull() as? IrReturn
            val fieldRead = returned?.value as? IrGetField
            if (!initializeTypeNames && selected.isNotEmpty() && function != null &&
                DescriptorVisibilities.isPrivate(function.visibility) &&
                function.origin == IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR &&
                !function.isInline && !function.isSuspend && function.overriddenSymbols.isEmpty() &&
                property?.getter == function && fieldRead != null &&
                fieldRead.symbol == property.backingField?.symbol &&
                (fieldRead.receiver == null || (fieldRead.receiver as? IrGetValue)?.symbol == function.dispatchReceiverParameter?.symbol)
            ) {
                privateGetters[function] = result
            }
            if (selected.isEmpty() && !initializeTypeNames) return result
            val builder = DeclarationIrBuilder(context, scope, result.startOffset, result.endOffset)
            pending += initialize@{
                if (result in callerInitializedGetters) return@initialize
                val calls = buildList {
                    if (initializeTypeNames) add(typeNameIndex(builder))
                    selected.forEach { entry -> add(registration(entry, builder)) }
                }
                when (result) {
                    is IrBlockBody -> {
                        // Kotlin constructors must delegate before executing ordinary statements.
                        val delegation = result.statements.indexOfFirst { it is IrDelegatingConstructorCall }
                        result.statements.addAll(if (delegation >= 0) delegation + 1 else 0, calls)
                    }
                    is IrExpressionBody -> {
                        val original = result.expression
                        result.expression = builder.irBlock(resultType = original.type) {
                            calls.forEach { +it }
                            +original
                        }
                    }
                    else -> Unit
                }
            }
            return result
        }
    })
    // C++/WinRT field reads carry no metadata work. Native default getters should
    // likewise remain plain reads when their direct callers already initialize
    // every dependency. Prove that from the unmodified bodies; no readiness flag
    // can safely summarize arbitrary reentrant singleton construction.
    callerInitializedGetters += callerInitializedPrivateGetters(module, registrationsByBody, privateGetters)
    pending.forEach { it() }
    initializeReceiverInterfaces.forEach { it() }
}

/** Every super-constructor must receive a value read directly from Metadata.
 * Kotlin constructor delegation therefore establishes the registration before
 * even a virtual callback from the base constructor can observe the receiver. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun constructorsReadMetadata(owner: IrClass, metadata: IrClass): Boolean {
    var callsSuper = false
    for (constructor in owner.constructors) {
        val body = constructor.body as? IrBlockBody ?: return false
        val call = body.statements.firstOrNull() as? IrDelegatingConstructorCall ?: return false
        if (call.symbol.owner.parent == owner) continue
        callsSuper = true
        if (call.arguments.none { argument ->
            val getter = argument as? IrCall ?: return@none false
            val property = getter.symbol.owner.correspondingPropertySymbol?.owner ?: return@none false
            !property.isConst && property.getter?.symbol == getter.symbol &&
                (getter.dispatchReceiver as? IrGetObjectValue)?.symbol == metadata.symbol
        }) return false
    }
    return callsSuper
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrElement.referencedDeclaration(): IrDeclaration? = when (this) {
    is IrDeclarationReference -> symbol.owner as? IrDeclaration
    is IrRichCallableReference<*> -> reflectionTargetSymbol?.owner as? IrDeclaration
    else -> null
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun callerInitializedPrivateGetters(
    module: IrModuleFragment,
    registrations: Map<IrBody, List<KotlinWinRTProjectionRegistrarEntry>>,
    getters: Map<IrSimpleFunction, IrBody>,
): Set<IrBody> {
    if (getters.isEmpty()) return emptySet()
    val called = mutableSetOf<IrSimpleFunction>()
    val keep = mutableSetOf<IrSimpleFunction>()
    val getterBodies = getters.values.toSet()
    var caller: IrBody? = null
    module.acceptChildrenVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) {
            element.referencedDeclaration()?.let { declaration ->
                val getter = when (declaration) {
                    is IrSimpleFunction -> declaration
                    is IrProperty -> declaration.getter
                    else -> null
                }
                val getterBody = getters[getter]
                if (getter != null && getterBody != null) {
                    if (element is IrCall && caller !in getterBodies &&
                        registrations[caller]?.containsAll(registrations.getValue(getterBody)) == true
                    ) {
                        called += getter
                    } else {
                        // Callable/property references can execute after escaping their
                        // creating body. Unknown or uncovered callers keep the original edge.
                        keep += getter
                    }
                }
            }
            element.acceptChildrenVoid(this)
        }
        override fun visitBody(body: IrBody) {
            val previous = caller
            caller = body
            body.acceptChildrenVoid(this)
            caller = previous
        }
        override fun visitFunction(declaration: IrFunction) {
            val previous = caller
            caller = null
            declaration.acceptChildrenVoid(this)
            caller = previous
        }
        override fun visitClass(declaration: IrClass) {
            val previous = caller
            caller = null
            declaration.acceptChildrenVoid(this)
            caller = previous
        }
    })
    return (called - keep).mapTo(mutableSetOf()) { getters.getValue(it) }
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class NativeProjectionUseCollector(entries: List<KotlinWinRTProjectionRegistrarEntry>) {
    private companion object {
        val identityLabelConstructors = setOf(
            "io.github.composefluent.winrt.runtime.WinUIXamlTypeDefinition",
            "io.github.composefluent.winrt.runtime.WinUIXamlMemberDefinition",
            "io.github.composefluent.winrt.runtime.WinUIXamlValueTypeDefinition",
            "io.github.composefluent.winrt.runtime.WinRTProjectionInboundCallSite",
            "io.github.composefluent.winrt.runtime.WinRTProjectionParameter",
        )
    }
    private val byClass = entries.groupBy { it.kotlinClassName }
    private val byMetadata = entries.filter { it.metadataClassName.isNotBlank() }.groupBy { it.metadataClassName }
    private val byName = entries.groupBy { it.projectedTypeName }

    /** These runtime definitions carry type identity beside KClass and typed callbacks.
     * Their literal labels do not perform name-based activation/member lookup. CsWinRT
     * discovery follows those typed references too, rather than treating metadata labels
     * as arbitrary reflection. Still visit every callback and keep ordinary user strings. */
    private fun visitMemberDemandChildren(element: IrElement, visitor: IrVisitorVoid) {
        val call = element as? IrFunctionAccessExpression
        val identityLabels = when (call) {
            is IrConstructorCall -> (call.symbol.owner.parent as? IrClass)?.fqNameWhenAvailable?.asString() in
                identityLabelConstructors
            is IrCall -> call.symbol.owner.fqNameWhenAvailable?.asString() ==
                "io.github.composefluent.winrt.runtime.Projections.registerAuthoredRuntimeClassType"
            else -> false
        }
        if (call != null && identityLabels) {
            call.arguments.forEach { argument ->
                if (argument != null && (argument !is IrConst || argument.value !is String))
                    argument.accept(visitor, null)
            }
        } else element.acceptChildrenVoid(visitor)
    }

    /** Discover user name-based uses before call-site lowering adds ABI identity strings.
     * Like CsWinRT Discover's business-assembly scan, bookkeeping introduced by Emit must
     * not widen member demand. Callbacks and nonliteral arguments still have real uses. */
    fun collectNameBasedTypes(element: IrElement): Set<String> = buildSet {
        element.acceptChildrenVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                if (element is IrConst) (element.value as? String)?.let { name ->
                    byName[name]?.forEach { add(it.projectedTypeName) }
                }
                visitMemberDemandChildren(element, this)
            }
        })
    }

    /** CsWinRT discovers executable constructor/factory uses separately from type identity. */
    fun collectConstructionTypes(element: IrElement): Set<String> = buildSet {
        fun factoryOwner(type: IrClass?): IrClass? =
            if (type?.name?.asString() in setOf("ActivationFactory", "ComposableFactory")) type?.parent as? IrClass else null
        fun keep(type: IrClass?) {
            byClass[type?.fqNameWhenAvailable?.asString()]?.forEach { add(it.projectedTypeName) }
        }
        fun factoryType(type: IrType) {
            keep(factoryOwner(type.classOrNull?.owner))
            (type as? IrSimpleType)?.arguments?.forEach { it.typeOrNull?.let(::factoryType) }
        }
        element.acceptChildrenVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                when (element) {
                    is IrExpression -> factoryType(element.type)
                    is IrValueDeclaration -> factoryType(element.type)
                    is IrFunction -> factoryType(element.returnType)
                }
                element.referencedDeclaration()?.let { declaration ->
                    val owner = declaration.parent as? IrClass
                    val constructed = when {
                        declaration is IrConstructor -> owner
                        factoryOwner(declaration as? IrClass) != null -> factoryOwner(declaration as? IrClass)
                        factoryOwner(owner) != null -> factoryOwner(owner)
                        owner?.isCompanion == true && (declaration as? IrDeclarationWithName)?.name?.asString() == "create" -> owner.parent as? IrClass
                        else -> null
                    }
                    keep(constructed)
                }
                element.acceptChildrenVoid(this)
            }
        })
    }

    /** Outbound member edges and inbound/exposed inheritance are different roots, as in
     * CsWinRT InteropTypeDiscovery. A user implementation must keep its complete ABI. */
    fun collectInstanceMembers(element: IrElement,
        nameBasedTypes: Set<String> = collectNameBasedTypes(element),
    ): Pair<Set<String>, Set<String>> {
        val members = nameBasedTypes.mapTo(linkedSetOf()) { "$it\t*" }
        val exposed = linkedSetOf<String>()
        fun reference(declaration: IrDeclaration?, seen: MutableSet<IrDeclaration> = mutableSetOf()) {
            if (declaration == null || !seen.add(declaration)) return
            val member = when (declaration) {
                is IrSimpleFunction -> declaration.correspondingPropertySymbol?.owner ?: declaration
                is IrField -> declaration.correspondingPropertySymbol?.owner ?: declaration
                else -> declaration
            } as? IrDeclarationWithName ?: return
            val owner = member.parent as? IrClass
            if (owner != null && !owner.isCompanion && member !is IrConstructor) {
                byClass[owner.fqNameWhenAvailable?.asString()]?.forEach {
                    members += "${it.projectedTypeName}\t${member.name.asString()}"
                }
            }
            if (declaration is IrSimpleFunction) declaration.overriddenSymbols.forEach { reference(it.owner, seen) }
        }
        fun expose(type: IrClass, seen: MutableSet<IrClass> = mutableSetOf()) {
            if (!seen.add(type)) return
            byClass[type.fqNameWhenAvailable?.asString()]?.forEach { exposed += it.projectedTypeName }
            type.superTypes.forEach { it.classOrNull?.owner?.let { base -> expose(base, seen) } }
        }
        element.acceptChildrenVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                reference(element.referencedDeclaration())
                if (element is IrClass && element.fqNameWhenAvailable?.asString() !in byClass) {
                    element.superTypes.forEach { it.classOrNull?.owner?.let { base -> expose(base) } }
                }
                element.acceptChildrenVoid(this)
            }
        })
        return members to exposed
    }

    /** Member names are semantic Kotlin names, scoped to their canonical projection owner.
     * Accessor pairs and overloads deliberately form one demand unit. */
    fun collectStaticMembers(element: IrElement,
        nameBasedTypes: Set<String> = collectNameBasedTypes(element),
    ): Set<String> = buildSet {
        nameBasedTypes.forEach { add("$it\t*") }
        fun reference(declaration: IrDeclaration?) {
            val member = when (declaration) {
                is IrSimpleFunction -> declaration.correspondingPropertySymbol?.owner ?: declaration
                is IrField -> declaration.correspondingPropertySymbol?.owner ?: declaration
                else -> declaration
            } as? IrDeclarationWithName ?: return
            val companion = member.parent as? IrClass ?: return
            if (!companion.isCompanion) return
            val owner = companion.parent as? IrClass ?: return
            byClass[owner.fqNameWhenAvailable?.asString()]?.forEach {
                add("${it.projectedTypeName}\t${member.name.asString()}")
            }
        }
        element.acceptChildrenVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                reference(element.referencedDeclaration())
                element.acceptChildrenVoid(this)
            }
        })
    }

    fun collect(element: IrElement, includeDeclarations: Boolean = false): List<KotlinWinRTProjectionRegistrarEntry> {
        val selected = linkedSetOf<KotlinWinRTProjectionRegistrarEntry>()
        val seen = mutableSetOf<String>()
        fun type(type: IrType) {
            (type as? IrSimpleType)?.arguments?.forEach { it.typeOrNull?.let(::type) }
            val klass = type.classOrNull?.owner ?: return
            val name = klass.fqNameWhenAvailable?.asString() ?: return
            if (!seen.add(name)) return
            byClass[name]?.let(selected::addAll)
            // Static calls can mention only Companion/Metadata rather than an instance
            // type. Their declaring projection remains an implementation dependency.
            (klass.parent as? IrClass)?.let { type(it.defaultType) }
            byMetadata[name]?.let {
                selected.addAll(it)
                (klass.parent as? IrClass)?.let { owner -> type(owner.defaultType) }
            }
            // Base/interface identity is required even when no member on that base is called.
            klass.superTypes.forEach(::type)
        }
        element.acceptChildrenVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                when (element) {
                    is IrExpression -> type(element.type)
                    is IrValueDeclaration -> type(element.type)
                }
                when (element) {
                    is IrClassReference -> type(element.classType)
                    is IrTypeOperatorCall -> type(element.typeOperand)
                    is IrMemberAccessExpression<*> -> element.typeArguments.forEach { it?.let(::type) }
                    is IrConst -> (element.value as? String)?.let { byName[it]?.let(selected::addAll) }
                }
                if (includeDeclarations) {
                    val owner = when (element) {
                        is IrFunctionAccessExpression -> element.symbol.owner.parent
                        is IrFieldAccessExpression -> element.symbol.owner.parent
                        else -> null
                    }
                    (owner as? IrClass)?.let { type(it.defaultType) }
                }
                element.acceptChildrenVoid(this)
            }
            // Nested declarations own their own registration dependencies.
            override fun visitFunction(declaration: IrFunction) {
                if (includeDeclarations) {
                    type(declaration.returnType)
                    declaration.parameters.forEach { type(it.type) }
                    declaration.acceptChildrenVoid(this)
                }
            }
            override fun visitClass(declaration: IrClass) {
                if (includeDeclarations) {
                    declaration.superTypes.forEach(::type)
                    declaration.acceptChildrenVoid(this)
                }
            }
            override fun visitTypeParameter(declaration: IrTypeParameter) {
                if (includeDeclarations) declaration.superTypes.forEach(::type)
            }
        })
        return selected.sortedBy { it.kotlinClassName }
    }


}
