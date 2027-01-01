package io.github.composefluent.winrt.compiler

import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.IrBuilderWithScope
import org.jetbrains.kotlin.ir.builders.irAs
import org.jetbrains.kotlin.ir.builders.declarations.addConstructor
import org.jetbrains.kotlin.ir.builders.declarations.buildClass
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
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

// A registration literal denotes the class itself. The declaration's
// default type would refer to type parameters outside their owning scope.
internal fun IrPluginContext.projectionClassLiteral(symbol: IrClassSymbol): IrClassReference {
    val classType = symbol.starProjectedType
    return IrClassReferenceImpl(0, 0, irBuiltIns.kClassClass.typeWith(classType), symbol, classType)
}

/**
 * A projected class can expose an internal default interface as a supertype.
 * Only its producer KLIB may materialize that interface's class literal. For
 * legacy entries without a public metadata root, obtain the exact KClass from
 * the owning runtime class and still run the caller's normal identity checks.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private class NativeProjectionClassLiterals(
    private val plugin: IrPluginContext,
    private val file: IrFile,
    entries: List<KotlinWinRTProjectionRegistrarEntry>,
) {
    private val defaults by lazy {
        entries.filter { it.kind == "RuntimeClass" && it.metadataClassName.isNotEmpty() &&
            it.guidSignature.startsWith("rc(${it.projectedTypeName};{") && it.guidSignature.endsWith("})") }
            .groupBy { it.guidSignature.substringAfter(";{").dropLast(2).lowercase() }
    }

    private val projections by lazy {
        requireNotNull(plugin.findClassSymbol(ClassId.topLevel(
            FqName("io.github.composefluent.winrt.runtime.Projections")), file))
    }
    private val lookup by lazy {
        projections.owner.declarations.filterIsInstance<IrSimpleFunction>().single {
            it.name.asString() == "tryGetDefaultInterfaceTypeForRuntimeClassType" && it.parameters.size == 2
        }
    }

    fun literal(
        builder: IrBuilderWithScope,
        entry: KotlinWinRTProjectionRegistrarEntry,
        type: IrClassSymbol,
    ): IrExpression {
        if (entry.kind != "Interface" || entry.interfaceIid.isEmpty() ||
            type.owner.visibility != DescriptorVisibilities.INTERNAL || type.owner.parent is IrFile
        ) return plugin.projectionClassLiteral(type)
        for (owner in defaults[entry.interfaceIid.lowercase()].orEmpty()) {
            val klass = plugin.findClassSymbol(ClassId.topLevel(FqName(owner.kotlinClassName)), file) ?: continue
            if (klass.owner.visibility != DescriptorVisibilities.PUBLIC ||
                klass.owner.superTypes.none { it.classOrNull == type }) continue
            val metadata = klass.owner.declarations.filterIsInstance<IrClass>().singleOrNull {
                it.kind == ClassKind.OBJECT && it.fqNameWhenAvailable?.asString() == owner.metadataClassName
            } ?: continue
            val result = lookup.returnType.makeNotNull()
            return builder.irBlock(resultType = result) {
                +irGetObject(metadata.symbol)
                +irAs(irCall(lookup.symbol).apply {
                    dispatchReceiver = irGetObject(projections)
                    arguments[1] = plugin.projectionClassLiteral(klass)
                }, result)
            }
        }
        return plugin.projectionClassLiteral(type)
    }
}

/** Native counterpart of Runtime2 TypeMapInfo's per-type metadata provider initialization. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun initializeNativeProjectionMetadata(
    module: IrModuleFragment,
    context: IrPluginContext,
    entries: List<KotlinWinRTProjectionRegistrarEntry>,
    split: NativeProjectionIdentities,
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
            val registration = registrations.singleOrNull()
            if (registration in split.descriptorOwners) return
            val identity = registration?.let { split.holders[it] }
            // The typed runtime-class registration already publishes the complete descriptor.
            if (identity != null && registrations.single().kind == "RuntimeClass") return
            (identity ?: declaration).declarations.filterIsInstance<IrConstructor>().forEach { constructor ->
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
 * Each use touches the type's identity or metadata singleton. Runtime-owned/mapped declarations without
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
    uses: ProjectionUseCollector = ProjectionUseCollector(entries),
    typeNameEntries: List<KotlinWinRTProjectionRegistrarEntry>? = null,
    onTypeNameLookup: ((String) -> Unit)? = null,
    identityLayouts: Map<String, NativeProjectionIdentityLayout>? = null,
) {
    if (entries.isEmpty()) return
    val lookupFile = module.files.firstOrNull() ?: return
    val byClass = entries.groupBy { it.kotlinClassName }
    val byMetadata = entries.filter { it.metadataClassName.isNotBlank() }.groupBy { it.metadataClassName }
    val split = splitNativeProjectionIdentities(module, context, byClass, identityLayouts)
    val identities = split.holders
    val byIdentity = identities.entries.associate { (entry, identity) -> identity to entry }
    val resolved = mutableMapOf<KotlinWinRTProjectionRegistrarEntry, Pair<IrClassSymbol, IrClassSymbol?>>()
    val registrationObjects = mutableMapOf<KotlinWinRTProjectionRegistrarEntry, IrClassSymbol>()
    val pending = mutableListOf<() -> Unit>()
    val registrationsByBody = mutableMapOf<IrBody, List<KotlinWinRTProjectionRegistrarEntry>>()
    val privateGetters = mutableMapOf<IrSimpleFunction, IrBody>()
    val callerInitializedGetters = mutableSetOf<IrBody>()
    // Runtime2 ABI.System.Type resolves metadata names through the assembly's type
    // map, including types whose constructors have not run. Native needs the same
    // identity surface for a dynamic TypeName result. Keep it bounded to semantic
    // uses in this compilation, and keep full Metadata/ABI initialization lazy.
    val indexEntries by lazy { typeNameEntries ?: uses.indexEntries(module) }
    var typeNameIndex: IrClassSymbol? = null
    val register = requireNotNull(context.findFunctionSymbols(
        CallableId(FqName("io.github.composefluent.winrt.runtime"), Name.identifier("registerGeneratedProjectionTypeIndex")),
        lookupFile,
    ).singleOrNull { symbol -> symbol.owner.parameters.count { it.kind == IrParameterKind.Regular } == 5 })

    val external = NativeProjectionClassLiterals(context, lookupFile, entries)
    fun IrBuilderWithScope.registerIndex(entry: KotlinWinRTProjectionRegistrarEntry, projectedClass: IrClassSymbol) =
        irCall(register).apply {
            arguments[0] = external.literal(this@registerIndex, entry, projectedClass)
            arguments[1] = irString(entry.projectedTypeName)
            arguments[2] = irString(entry.kind)
            arguments[3] = irString(entry.baseTypeName)
            arguments[4] = irString(entry.interfaceIid)
        }

    fun typeNameIndex(builder: DeclarationIrBuilder): IrExpression {
        val holder = typeNameIndex ?: run {
            val identity = "${module.name}|type-names|" + indexEntries.joinToString { it.projectedTypeName }
            val suffix = identity.projectionSymbolSuffix(16)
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
                indexEntries.forEach { entry ->
                    val projectedClass = requireNotNull(context.findClassSymbol(ClassId.topLevel(FqName(entry.kotlinClassName)), lookupFile))
                    +registerIndex(entry, projectedClass)
                }
            }
            lookupFile.declarations += holder
            holder.symbol.also { typeNameIndex = it }
        }
        return builder.irGetObject(holder)
    }

    fun registration(
        entry: KotlinWinRTProjectionRegistrarEntry,
        builder: DeclarationIrBuilder,
        inlineScope: Boolean = false,
    ): IrExpression {
        // A serialized inline body must reference the same symbol in the reference
        // and implementation KLIBs. Only the implementation may have a split
        // identity. Its public companion already initializes that same singleton.
        if (!inlineScope) identities[entry]?.let { return builder.irGetObject(it.symbol) }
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
            val suffix = identity.projectionSymbolSuffix(16)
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
                +registerIndex(entry, projectedClass)
            }
            lookupFile.declarations += holder
            holder.symbol
        }
        return builder.irGetObject(holder)
    }

    // The same ordered base and interface initializers can occur in every
    // member of a projection. Share code within a file, never readiness state:
    // the original objects still own initialization, failure and reentrancy.
    class RegistrationSequence(file: IrFile, entries: List<KotlinWinRTProjectionRegistrarEntry>, id: Int) {
        var uses = 0
        val function by lazy {
            context.irFactory.buildFun {
                name = Name.identifier("winRTRegisterHierarchy\$${id}")
                returnType = context.irBuiltIns.unitType
                visibility = DescriptorVisibilities.PRIVATE
                modality = Modality.FINAL
            }.apply {
                parent = file
                val builder = DeclarationIrBuilder(context, symbol)
                body = builder.irBlockBody { entries.forEach { +registration(it, builder) } }
                file.declarations += this
            }
        }
    }
    val sequences = mutableMapOf<IrFile, MutableMap<List<KotlinWinRTProjectionRegistrarEntry>, RegistrationSequence>>()

    // A local generated receiver can establish its own interface registrations
    // at construction. Other modules still validate their registrar entries.
    val receiverInterfaces = mutableMapOf<IrClass, Set<KotlinWinRTProjectionRegistrarEntry>>()
    val metadataInterfaces = mutableMapOf<KotlinWinRTProjectionRegistrarEntry, Set<KotlinWinRTProjectionRegistrarEntry>>()
    val initializeReceiverInterfaces = mutableListOf<() -> Unit>()
    val localClasses = module.files.flatMap { it.declarations.filterIsInstance<IrClass>() }.toSet()
    val visited = mutableSetOf<IrClass>()
    fun prepareReceiver(owner: IrClass) {
        if (owner !in localClasses || !visited.add(owner)) return
        val entry = byClass[owner.fqNameWhenAvailable?.asString()]?.singleOrNull() ?: return
        if (entry.kind != "RuntimeClass" || entry.metadataClassName.isEmpty()) return
        val inherited = linkedSetOf<KotlinWinRTProjectionRegistrarEntry>()
        val seen = mutableSetOf<IrClass>()
        fun collect(type: IrClass) {
            if (type !in localClasses || !seen.add(type)) return
            val parent = byClass[type.fqNameWhenAvailable?.asString()]?.singleOrNull()
            if (parent?.kind == "Interface" || parent?.kind == "RuntimeClass") inherited += parent
            type.superTypes.forEach { it.classOrNull?.owner?.let(::collect) }
        }
        owner.superTypes.forEach { it.classOrNull?.owner?.let(::collect) }
        if (inherited.isEmpty()) return
        val metadata = owner.declarations.filterIsInstance<IrClass>().singleOrNull {
            it.kind == ClassKind.OBJECT && it.fqNameWhenAvailable?.asString() == entry.metadataClassName
        } ?: return
        val identity = identities[entry]
        val constructor = (identity ?: metadata).constructors.singleOrNull() ?: return
        val body = constructor.body as? IrBlockBody ?: return
        val delegation = body.statements.firstOrNull() as? IrDelegatingConstructorCall ?: return
        // Extracted identities delegate to compiler-owned storage that only assigns
        // its arguments. An arbitrary superclass could reenter the projection.
        if (identity == null && delegation.symbol.owner.parent != context.irBuiltIns.anyClass.owner) return
        val base = owner.superTypes.mapNotNull { it.classOrNull?.owner }.singleOrNull { it.kind == ClassKind.CLASS }
        if (base != null) prepareReceiver(base)
        if (!constructorsReadMetadata(owner, metadata)) {
            // Derived projections assign primaryTypeHandle in init, too late for a virtual
            // call from super. Root the identity while evaluating the super arguments.
            if (base !in receiverInterfaces || !assignsPrimaryTypeHandle(owner, metadata)) return
            val calls = owner.constructors.toList().mapNotNull { ctor ->
                val call = (ctor.body as? IrBlockBody)?.statements?.firstOrNull() as? IrDelegatingConstructorCall
                    ?: return
                if (call.symbol.owner.parent == owner) return@mapNotNull null
                if (call.symbol.owner.parent != base) return
                val index = call.arguments.indexOfLast { it != null }
                if (index < 0) return
                Triple(ctor, call, index)
            }.toList()
            if (calls.isEmpty()) return
            initializeReceiverInterfaces += {
                for ((ctor, call, index) in calls) {
                    val argument = requireNotNull(call.arguments[index])
                    val builder = DeclarationIrBuilder(context, ctor.symbol)
                    call.arguments[index] = builder.irBlock(resultType = argument.type) {
                        +registration(entry, builder)
                        +argument
                    }
                }
            }
        }
        receiverInterfaces[owner] = inherited
        metadataInterfaces[entry] = inherited
        val roots = inherited - receiverInterfaces[base].orEmpty()
        initializeReceiverInterfaces += {
            val builder = DeclarationIrBuilder(context, constructor.symbol)
            body.statements.addAll(1, roots.map { registration(it, builder) })
        }
    }
    localClasses.forEach(::prepareReceiver)

    module.transformChildrenVoid(object : IrElementTransformerVoidWithContext() {
        override fun visitBody(body: IrBody): IrBody {
            val result = super.visitBody(body)
            val scope = currentScope?.scope?.scopeOwnerSymbol ?: return result
            // The field and its synthetic getter both describe a literal. Registration
            // belongs to actual uses, even if its declaring companion has many bases.
            if ((scope.owner as? IrField)?.correspondingPropertySymbol?.owner?.isConst == true) return result
            val function = scope.owner as? IrSimpleFunction
            val property = function?.correspondingPropertySymbol?.owner
            if (property?.isConst == true && function.origin == IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR) return result
            // A projection's own constructor/metadata must not recursively initialize its
            // Metadata (notably while enum entries are still being constructed). The owning
            // Metadata constructor performs registration; callers root that existing object.
            val enclosingEntries = mutableSetOf<KotlinWinRTProjectionRegistrarEntry>()
            var inlineScope = function?.isInline == true
            // Generated kotlin.run bodies are local functions. They cannot execute
            // until the enclosing instance method has been entered.
            var receiver = function?.takeIf { it.dispatchReceiverParameter != null }?.parent as? IrClass
            var enclosing = (scope.owner as? IrDeclaration)?.parent
            while (enclosing is IrDeclaration) {
                if (enclosing is IrFunction && enclosing.isInline) inlineScope = true
                if (receiver == null && enclosing is IrSimpleFunction && enclosing.dispatchReceiverParameter != null) {
                    receiver = enclosing.parent as? IrClass
                }
                if (enclosing is IrClass) {
                    byIdentity[enclosing]?.let(enclosingEntries::add)
                    val name = enclosing.fqNameWhenAvailable?.asString()
                    byClass[name]?.let(enclosingEntries::addAll)
                    byMetadata[name]?.let(enclosingEntries::addAll)
                }
                enclosing = enclosing.parent
            }
            val bodyUses = uses.registrations(result)
            val dependencies = bodyUses.entries.filterNot { it in enclosingEntries }
            val covered = buildSet<KotlinWinRTProjectionRegistrarEntry> {
                receiverInterfaces[receiver]?.let(::addAll)
                // The constructor prefix precedes initializers and registration callbacks.
                // Cover nested factory bodies as well as the identity constructor itself.
                enclosingEntries.forEach { entry ->
                    val identity = identities[entry]
                    if (identity != null && (receiver == identity || receiver?.fqNameWhenAvailable?.asString() == entry.metadataClassName ||
                            (scope.owner as? IrConstructor)?.parent == identity)
                    ) metadataInterfaces[entry]?.let(::addAll)
                }
                dependencies.forEach { metadataInterfaces[it]?.let(::addAll) }
            }
            val selected = dependencies.filterNot { it in covered }.distinct()
            val initializeTypeNames = bodyUses.needsTypeNameIndex && indexEntries.isNotEmpty()
            if (onTypeNameLookup != null && bodyUses.needsTypeNameIndex) {
                // Never evaluate the lazy declaration scan for a diagnostic alone.
                val file = (enclosing as? IrFile)?.fileEntry?.name?.substringAfterLast('/')?.substringAfterLast('\\')
                val caller = (scope.owner as? IrDeclarationWithName)?.name?.asString()
                val origin = if (typeNameEntries == null) "module" else "semantic"
                for (call in bodyUses.typeNameLookups) {
                    val lookup = call.symbol.owner.fqNameWhenAvailable?.asString()
                    onTypeNameLookup(listOf(file, call.startOffset, caller, lookup, origin, indexEntries.size)
                        .joinToString("\t") { it?.toString()?.replace('\t', ' ')?.replace('\r', ' ')?.replace('\n', ' ') ?: "" })
                }
            }
            registrationsByBody[result] = dependencies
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
            // A closure can escape, but its implementation stays in this file
            // unless an inline ancestor copies it into another module. Keep
            // initializer blocks local so constructor lowering can merge reads.
            val member = scope.owner as? IrFunction
            val file = enclosing as? IrFile
            val sequence = if (selected.size >= 3 && file != null && member?.body === result &&
                !inlineScope && function !in privateGetters
            ) {
                val groups = sequences.getOrPut(file) { mutableMapOf() }
                groups.getOrPut(selected) { RegistrationSequence(file, selected, groups.size) }.also { it.uses++ }
            } else null
            pending += initialize@{
                if (result in callerInitializedGetters) return@initialize
                val calls = buildList {
                    if (initializeTypeNames) add(typeNameIndex(builder))
                    if (sequence == null || sequence.uses < 2) {
                        selected.forEach { entry -> add(registration(entry, builder, inlineScope)) }
                    } else {
                        add(builder.irCall(sequence.function.symbol))
                    }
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
    split.redirectReads(module, context)
    initializeNativeProjectionMetadata(module, context, entries, split)
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun assignsPrimaryTypeHandle(owner: IrClass, metadata: IrClass): Boolean {
    val init = owner.declarations.filterIsInstance<IrAnonymousInitializer>().firstOrNull() ?: return false
    val setter = init.body.statements.firstOrNull() as? IrCall ?: return false
    val property = setter.symbol.owner.correspondingPropertySymbol?.owner ?: return false
    if (property.name.asString() != "primaryTypeHandle" || property.setter?.symbol != setter.symbol) return false
    val getter = setter.arguments.lastOrNull() as? IrCall ?: return false
    return getter.symbol.owner.correspondingPropertySymbol?.owner?.name?.asString() == "TYPE_HANDLE" &&
        (getter.dispatchReceiver as? IrGetObjectValue)?.symbol == metadata.symbol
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
