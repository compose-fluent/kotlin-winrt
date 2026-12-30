package io.github.composefluent.winrt.compiler

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.hasAnnotation
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.name.FqName

internal val projectionLookupMarker = FqName("io.github.composefluent.winrt.runtime.WinRTProjectionLookup")

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun IrElement.referencedDeclaration(): IrDeclaration? = when (this) {
    is IrDeclarationReference -> symbol.owner as? IrDeclaration
    is IrRichCallableReference<*> -> reflectionTargetSymbol?.owner as? IrDeclaration
    else -> null
}

/** Shared semantic discovery. The producer contract is independent of JVM or Native linkage. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class ProjectionUseCollector(
    entries: List<KotlinWinRTProjectionRegistrarEntry>,
    private val explicitLookups: Boolean = false,
) {
    private companion object {
        val lookupOwners = setOf("TypeNameSupport", "WinRTTypeRegistry", "Projections", "ComWrappersSupport",
            "WinRTValueBoxing", "GuidGenerator", "TypeExtensions")
        val factoryNames = setOf("ActivationFactory", "ComposableFactory")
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

    fun nativeEvidence(module: IrModuleFragment) = NativeProjectionEvidenceCollector(byClass, module.files)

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
    fun collectNameBasedTypes(
        element: IrElement,
        evidence: NativeProjectionEvidenceCollector? = null,
        includeFile: (IrFile) -> Boolean = { true },
    ): Set<String> = buildSet {
        if (byName.isEmpty()) return@buildSet
        element.acceptChildrenVoid(object : IrVisitorVoid() {
            private var currentEvidence = evidence?.takeIf { element !is IrFile || it.inspects(element) }
            override fun visitFile(declaration: IrFile) {
                if (!includeFile(declaration)) return
                currentEvidence = evidence?.takeIf { it.inspects(declaration) }
                declaration.acceptChildrenVoid(this)
            }
            override fun visitElement(element: IrElement) {
                currentEvidence?.visit(element)
                if (element is IrConst) (element.value as? String)?.let { name ->
                    byName[name]?.forEach { add(it.projectedTypeName) }
                }
                visitMemberDemandChildren(element, this)
            }
        })
    }

    class RegistrationUses(
        val entries: List<KotlinWinRTProjectionRegistrarEntry>,
        val typeNameLookups: List<IrCall>,
    ) {
        val needsTypeNameIndex get() = typeNameLookups.isNotEmpty()
    }

    fun registrations(body: IrBody): RegistrationUses = scan(body, false, null) { true }

    fun indexEntries(module: IrModuleFragment): List<KotlinWinRTProjectionRegistrarEntry> =
        scan(module, true, null) { true }.entries

    class Discovery(
        val entries: List<KotlinWinRTProjectionRegistrarEntry>,
        val usage: ProjectionUsage,
        val lookups: Set<IrExpression>,
    )

    fun discover(
        element: IrElement,
        nameBasedTypes: Set<String>,
        trackLookups: Boolean = false,
        includeFile: (IrFile) -> Boolean = { true },
    ): Discovery {
        val demand = Demand(nameBasedTypes, trackLookups)
        val entries = if (byClass.isEmpty()) emptyList() else scan(element, true, demand, includeFile).entries
        val types = entries.mapTo(linkedSetOf()) { it.projectedTypeName }
        return Discovery(entries, ProjectionUsage(types, demand.statics, demand.instances,
            demand.exposed, demand.constructed), demand.lookups)
    }

    // One pass over executable IR. Following each override chain only once also bounds the
    // common case of thousands of property accesses on the same base class.
    private inner class Demand(nameBased: Set<String>, val trackLookups: Boolean) {
        val statics = nameBased.mapTo(linkedSetOf()) { ProjectionMemberId(it, "*").encode() }
        val instances = LinkedHashSet(statics)
        val exposed = linkedSetOf<String>()
        val constructed = linkedSetOf<String>()
        val lookups = mutableSetOf<IrExpression>()
        private val lookupFunctions = mutableMapOf<IrSimpleFunction, Boolean>()
        private val referenced = mutableSetOf<IrDeclaration>()
        private val inherited = mutableSetOf<IrClass>()

        private fun factoryOwner(type: IrClass?): IrClass? =
            if (type?.name?.asString() in factoryNames) type?.parent as? IrClass else null

        private fun construct(type: IrClass?) {
            if (type != null) byClass[type.fqNameWhenAvailable?.asString()]?.forEach { constructed += it.projectedTypeName }
        }

        private fun factoryType(type: IrType) {
            construct(factoryOwner(type.classOrNull?.owner))
            (type as? IrSimpleType)?.arguments?.forEach { it.typeOrNull?.let(::factoryType) }
        }

        // Projection-owned extensions are compiled separately from their callers.
        // Publish the same v4 member and construction edges as their bodies would,
        // including for callable references, without rooting unused SDK helpers.
        fun dispatcherUse() {
            instances += ProjectionMemberId("Windows.UI.Core.CoreDispatcher", "runAsync").encode()
        }

        private fun IrSimpleFunction.receiver() = parameters.firstOrNull { it.kind == IrParameterKind.ExtensionReceiver }
            ?.type?.classOrNull?.owner?.fqNameWhenAvailable?.asString()

        private fun attachedPropertyUse(property: IrProperty) {
            val spec = XamlAttachedProperty.properties[property.name.asString()] ?: return
            val pkg = property.fqNameWhenAvailable?.parent()?.asString() ?: return
            val ns = XamlAttachedProperty.families.singleOrNull { it.lowercase() + spec.packageSuffix == pkg } ?: return
            val owner = "$ns.${spec.owner}"
            if (owner !in byName || property.getter?.receiver() != "${ns.lowercase()}.${spec.receiver}") return
            // A var (including a KMutableProperty reference) needs both accessors in its implementation.
            instances += ProjectionMemberId(owner, "extension:${spec.name}").encode()
            statics += ProjectionMemberId(owner, spec.getter).encode()
            statics += ProjectionMemberId(owner, spec.setter).encode()
        }

        private fun IrSimpleFunction.extensionUse() {
            val function = this
            when (function.name.asString()) {
                "getValueOrNull", "getValueOrDefault", "getWinRTOrNull",
                "dependencyProperty", "nullableDependencyProperty" -> {
                    val pkg = function.fqNameWhenAvailable?.parent()?.asString() ?: return
                    val ns = XamlAttachedProperty.families.singleOrNull { it.lowercase() == pkg } ?: return
                    val name = function.name.asString()
                    val dictionary = name == "getWinRTOrNull"
                    val delegate = name == "dependencyProperty" || name == "nullableDependencyProperty"
                    val type = if (dictionary) "ResourceDictionary" else "DependencyObject"
                    val owner = "$ns.$type"
                    if (owner !in byName || receiver() != (if (delegate) null else "$pkg.$type")) return
                    instances += ProjectionMemberId(owner, "extension:$name").encode()
                    if (!dictionary) instances += ProjectionMemberId(owner, "extension:getValueOrNull").encode()
                    instances += ProjectionMemberId(owner, if (dictionary) "get" else "getValue").encode()
                    if (delegate) instances += ProjectionMemberId(owner, "setValue").encode()
                }
                "register", "registerAttached" -> {
                    val pkg = function.fqNameWhenAvailable?.parent()?.asString() ?: return
                    val ns = XamlAttachedProperty.families.singleOrNull { it.lowercase() == pkg } ?: return
                    val owner = "$ns.DependencyProperty"
                    if (owner !in byName || receiver() != "$pkg.DependencyProperty.Metadata") return
                    val name = function.name.asString()
                    instances += ProjectionMemberId(owner, "extension:$name").encode()
                    statics += ProjectionMemberId(owner, name).encode()
                    constructed += "$ns.PropertyMetadata"
                }
                "enqueueAsync" -> {
                    val owner = when (receiver()) {
                        "windows.system.DispatcherQueue" -> "Windows.System.DispatcherQueue"
                        "microsoft.ui.dispatching.DispatcherQueue" -> "Microsoft.UI.Dispatching.DispatcherQueue"
                        else -> return
                    }
                    if (function.fqNameWhenAvailable?.parent()?.asString() != owner.substringBeforeLast('.').lowercase()) return
                    instances += ProjectionMemberId(owner, "extension:enqueueAsync").encode()
                    instances += ProjectionMemberId(owner, "tryEnqueue").encode()
                }
                "asCoroutineDispatcher" -> if (receiver() == "windows.ui.core.CoreDispatcher" &&
                    function.fqNameWhenAvailable?.asString() == "windows.ui.core.asCoroutineDispatcher") dispatcherUse()
                "subscribe", "asFlow", "awaitOnce" -> {
                    // Standard generic events are lowered to the runtime factory overload.
                    // Its closed descriptor references the argument metadata directly.
                    // Concrete SDK delegate overloads live with the delegate instead.
                    if (function.parameters.size != (if (function.name.asString() == "subscribe") 2 else 1) ||
                        receiver() != "io.github.composefluent.winrt.runtime.WinRTEvent") return
                    val event = function.parameters.first().type as? IrSimpleType ?: return
                    val delegate = event.arguments.singleOrNull()?.typeOrNull?.classFqName ?: return
                    if (function.fqNameWhenAvailable?.parent() != delegate.parent()) return
                    byClass[delegate.asString()]?.forEach {
                        instances += ProjectionMemberId(it.projectedTypeName, "extension:${function.name}").encode()
                    }
                }
                "copyFrom", "copyTo", "toByteArray", "toWinRTBuffer",
                "readAllBytes", "writeBytes", "toRandomAccessStream" -> {
                    if (function.fqNameWhenAvailable?.parent()?.asString() != "windows.storage.streams") return
                    val name = function.name.asString()
                    val expected = when (name) {
                        "toWinRTBuffer", "toRandomAccessStream" -> "kotlin.ByteArray"
                        "readAllBytes" -> "windows.storage.streams.IInputStream"
                        "writeBytes" -> "windows.storage.streams.IOutputStream"
                        else -> "windows.storage.streams.IBuffer"
                    }
                    if (receiver() != expected || "Windows.Storage.Streams.IBuffer" !in byName) return
                    fun member(type: String, method: String) {
                        instances += ProjectionMemberId("Windows.Storage.Streams.$type", method).encode()
                    }
                    member("IBuffer", "capacity")
                    member("IBuffer", "length")
                    if (expected == "windows.storage.streams.IBuffer") return
                    constructed += "Windows.Storage.Streams.Buffer"
                    when (name) {
                        "readAllBytes" -> {
                            member("IInputStream", "extension:readAllBytes")
                            member("IInputStream", "readAsync")
                        }
                        "writeBytes", "toRandomAccessStream" -> {
                            member("IOutputStream", "extension:writeBytes")
                            member("IOutputStream", "writeAsync")
                            member("IOutputStream", "flushAsync")
                            if (name == "toRandomAccessStream") {
                                constructed += "Windows.Storage.Streams.InMemoryRandomAccessStream"
                                member("InMemoryRandomAccessStream", "extension:toRandomAccessStream")
                                member("IRandomAccessStream", "seek")
                            }
                        }
                    }
                }
            }
        }

        private fun reference(declaration: IrDeclaration) {
            if (!referenced.add(declaration)) return
            val member = when (declaration) {
                is IrSimpleFunction -> declaration.correspondingPropertySymbol?.owner ?: declaration
                is IrField -> declaration.correspondingPropertySymbol?.owner ?: declaration
                else -> declaration
            } as? IrDeclarationWithName ?: return
            val owner = member.parent as? IrClass
            if (owner == null) when (member) {
                is IrSimpleFunction -> member.extensionUse()
                is IrProperty -> attachedPropertyUse(member)
            }
            if (declaration is IrConstructor) {
                construct(owner)
                return
            }
            // Ordinary Metadata lookups and static calls do not require constructors.
            if (owner?.isCompanion == true && owner.name.asString() == "Metadata" && declaration is IrSimpleFunction &&
                declaration.name.asString().let { it.startsWith("__winrtActivate") ||
                    it.startsWith("__winrtFactory_") || it.startsWith("__winrtCompose_") || it == "__winrtDirectFactory" }
            ) construct(owner.parent as? IrClass)
            construct(factoryOwner(declaration as? IrClass) ?: factoryOwner(owner))
            if (owner != null) {
                val type = if (owner.isCompanion) owner.parent as? IrClass else owner
                val target = if (owner.isCompanion) statics else instances
                if (owner.isCompanion && member.name.asString() == "create") construct(type)
                byClass[type?.fqNameWhenAvailable?.asString()]?.forEach {
                    target += ProjectionMemberId(it.projectedTypeName, member.name.asString()).encode()
                }
            }
            if (declaration is IrSimpleFunction) declaration.overriddenSymbols.forEach { reference(it.owner) }
        }

        private fun expose(type: IrClass) {
            if (!inherited.add(type)) return
            byClass[type.fqNameWhenAvailable?.asString()]?.forEach { exposed += it.projectedTypeName }
            type.superTypes.forEach { it.classOrNull?.owner?.let(::expose) }
        }

        fun visit(element: IrElement) {
            when (element) {
                is IrExpression -> factoryType(element.type)
                is IrValueDeclaration -> factoryType(element.type)
                is IrFunction -> factoryType(element.returnType)
                is IrClass -> if (element.fqNameWhenAvailable?.asString() !in byClass) {
                    element.superTypes.forEach { it.classOrNull?.owner?.let(::expose) }
                }
            }
            val declaration = element.referencedDeclaration() ?: return
            reference(declaration)
            if (trackLookups && declaration is IrSimpleFunction && element is IrExpression &&
                (element is IrCall || element is IrFunctionReference || element is IrRichFunctionReference) &&
                lookupFunctions.getOrPut(declaration) { declaration.isProjectionLookup() }
            ) lookups += element
        }
    }

    // A direct lookup in user code may precede any projected constructor or Metadata access.
    // Only these sites need an extra installation edge. Normal ABI calls remain untouched.
    private fun IrSimpleFunction.isProjectionLookup(): Boolean {
        if (explicitLookups) return hasAnnotation(projectionLookupMarker)
        // Older runtime artifacts have no lookup annotations.
        val owner = parent as? IrClass ?: return when (fqNameWhenAvailable?.asString()) {
            "io.github.composefluent.winrt.runtime.asWinRT",
            "io.github.composefluent.winrt.runtime.winRTCast",
            "io.github.composefluent.winrt.runtime.winrtAs",
            "io.github.composefluent.winrt.runtime.requireRegisteredWinRTInterfaceTypeHandle" -> true
            else -> false
        }
        val name = owner.name.asString()
        if (name !in lookupOwners || owner.fqNameWhenAvailable?.asString() != "io.github.composefluent.winrt.runtime.$name") return false
        val method = this.name.asString()
        return when (name) {
            "WinRTTypeRegistry", "Projections", "TypeNameSupport", "TypeExtensions", "GuidGenerator" -> !method.startsWith("register")
            "ComWrappersSupport" -> method.startsWith("createRcw") || method.startsWith("wrapGenerated") || method == "findObject"
            "WinRTValueBoxing" -> !method.startsWith("register")
            else -> false
        }
    }

    fun isProjectionFile(file: IrFile): Boolean = file.declarations.any { declaration ->
        declaration is IrClass && declaration.fqNameWhenAvailable?.asString() in byClass
    }

    private fun scan(
        element: IrElement,
        includeDeclarations: Boolean,
        demand: Demand?,
        includeFile: (IrFile) -> Boolean,
    ): RegistrationUses {
        val selected = linkedSetOf<KotlinWinRTProjectionRegistrarEntry>()
        val seen = mutableSetOf<String>()
        fun type(type: IrType) {
            (type as? IrSimpleType)?.arguments?.forEach { it.typeOrNull?.let(::type) }
            val klass = type.classOrNull?.owner ?: return
            val name = klass.fqNameWhenAvailable?.asString() ?: return
            if (!seen.add(name)) return
            if (name == "windows.ui.core.CoreDispatcherCoroutineDispatcher") demand?.dispatcherUse()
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
        val visitor = object : IrVisitorVoid() {
            var typeNameLookups: MutableList<IrCall>? = null

            override fun visitFile(declaration: IrFile) { if (includeFile(declaration)) declaration.acceptChildrenVoid(this) }
            override fun visitElement(element: IrElement) {
                demand?.visit(element)
                // A projected TypeName result needs the local name directory.
                // Check it on the same walk that owns this body's dependencies.
                if (!includeDeclarations && element is IrCall &&
                    element.type.classOrNull?.owner?.fqNameWhenAvailable?.asString() == "kotlin.reflect.KClass"
                ) {
                    val owner = element.symbol.owner.parent as? IrClass
                    if (owner?.fqNameWhenAvailable?.asString() in byClass) {
                        val calls = typeNameLookups ?: mutableListOf<IrCall>().also { typeNameLookups = it }
                        calls.add(element)
                    }
                }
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
                    demand?.visit(declaration)
                    type(declaration.returnType)
                    declaration.parameters.forEach { type(it.type) }
                    declaration.acceptChildrenVoid(this)
                }
            }
            override fun visitClass(declaration: IrClass) {
                if (includeDeclarations) {
                    demand?.visit(declaration)
                    declaration.superTypes.forEach(::type)
                    declaration.acceptChildrenVoid(this)
                }
            }
            override fun visitTypeParameter(declaration: IrTypeParameter) {
                if (includeDeclarations) declaration.superTypes.forEach(::type)
            }
        }
        element.acceptChildrenVoid(visitor)
        return RegistrationUses(selected.sortedBy { it.kotlinClassName }, visitor.typeNameLookups.orEmpty())
    }
}
