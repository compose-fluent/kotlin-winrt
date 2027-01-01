package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.asClassName
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteAbiCodecRole
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteAbiReferenceKind
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteAbiTypeKind
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteHResultPolicy
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteParameterDirection
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteResultKind
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionParameterMetadata
import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.runtime.Guid
import java.security.MessageDigest

private val WINRT_PROJECTION_ABI_TYPE_CLASS_NAME =
    ClassName("io.github.composefluent.winrt.runtime", "WinRTProjectionAbiType")
private val WINRT_PROJECTION_ABI_TYPE_KIND_CLASS_NAME =
    ClassName("io.github.composefluent.winrt.runtime", "WinRTProjectionAbiTypeKind")
private val WINRT_PROJECTION_ABI_CARRIER_CLASS_NAME =
    ClassName("io.github.composefluent.winrt.runtime", "WinRTProjectionAbiCarrier")
private val WINRT_PROJECTION_ABI_VALUE_TRANSFORM_CLASS_NAME =
    ClassName("io.github.composefluent.winrt.runtime", "WinRTProjectionAbiValueTransform")
private val WINRT_PROJECTION_ABI_REFERENCE_KIND_CLASS_NAME =
    ClassName("io.github.composefluent.winrt.runtime", "WinRTProjectionAbiReferenceKind")
private val metadataReferencePattern = Regex("metadata_[0-9a-f]{16}")

/** Selects ownership and placement for an already-composed typed WinRT call site. */
class KotlinModulePlatformAbiCallSupport internal constructor(
    private val className: ClassName,
    private var enabledCalls: Set<String>? = null,
    private val abiSupportShardCount: Int = 1,
    private val emitSupportFile: Boolean = true,
) {
    internal val sharesTypedInputs: Boolean get() = emitSupportFile

    private class ObservedCall(val plan: KotlinTypedProjectionCallSitePlan) {
        var occurrences = 0
        var emitted = false
    }

    private val observedCalls = linkedMapOf<String, ObservedCall>()
    private val platformShapeDescriptorsByHash = HashMap<String, String>()
    private val preparedCallSitePlans = HashMap<PreparedCallSiteKey, KotlinTypedProjectionCallSitePlan>()
    private val codecs = linkedMapOf<String, KotlinProjectionCallSiteCodec>()
    private val codecsByIdentity = HashMap<KotlinProjectionCallSiteCodecIdentity, KotlinProjectionCallSiteCodec>()
    private val abiTypes = linkedMapOf<String, KotlinProjectionAbiTypeMetadata>()
    private val metadata = linkedMapOf<String, KotlinProjectionModuleMetadata>()
    private val externalMetadataReferences = linkedSetOf<String>()

    /** Generated declarations can consume metadata directly, without a retained codec. */
    internal fun retainMetadataReference(expression: CodeBlock) {
        if (metadata.isEmpty()) return
        for (match in metadataReferencePattern.findAll(expression.toString())) {
            externalMetadataReferences += match.value
        }
    }

    init {
        require(
            abiSupportShardCount > 0 &&
                (abiSupportShardCount and (abiSupportShardCount - 1)) == 0,
        ) {
            "The module ABI support shard count must be a positive power of two."
        }
    }

    internal fun codecOwnerFqName(abiTypeName: String): String =
        abiSupportClassName(abiTypeName).canonicalName

    internal fun callSiteOwnerFqName(plan: KotlinTypedProjectionCallSitePlan): String =
        typedCallSiteSupportClassName(plan).canonicalName

    /** Typed plans and physical shapes are intentionally exposed as separate inventories. */
    internal fun observedTypedCallSitePlans(): Set<KotlinTypedProjectionCallSitePlan> =
        observedCalls.values.mapTo(linkedSetOf()) { it.plan }

    internal fun observedPlatformCallShapes(): Set<KotlinProjectionPlatformCallShape> =
        observedCalls.values.mapTo(linkedSetOf()) { it.plan.platformShape }

    internal fun platformShapeOwnerFqName(shape: KotlinProjectionPlatformCallShape): String =
        callSiteSupportClassName(shape).canonicalName

    internal fun prepareCallSite(
        callPlan: KotlinProjectionAbiCallPlan,
        hResultPolicy: WinRTProjectionCallSiteHResultPolicy?,
        callerOwnedResultType: TypeName?,
        prepare: () -> KotlinTypedProjectionCallSiteInvocation,
    ): KotlinTypedProjectionCallSiteInvocation {
        val key = PreparedCallSiteKey(
            callPlan.returnBinding,
            callPlan.parameterSlots.map { it.binding.typeBinding to it.binding.category },
            callPlan.suppressHResultCheck,
            hResultPolicy,
            callerOwnedResultType,
        )
        preparedCallSitePlans[key]?.let { return it.bindArguments(callPlan) }
        val invocation = prepare()
        val existing = preparedCallSitePlans.putIfAbsent(key, invocation.plan)
        require(existing == null || existing.hasSameRenderedDeclarationAs(invocation.plan)) {
            "Conflicting prepared WinRT CallSite plans for '$key'."
        }
        return invocation
    }

    internal fun registerCodec(
        operation: String,
        role: WinRTProjectionCallSiteAbiCodecRole? = null,
        abiTypeName: String,
        signature: String,
        parameters: List<KotlinProjectionCallSiteCodecParameter>,
        returnType: TypeName,
        body: CodeBlock,
        consumesOwnedAbi: Boolean = false,
        arrayDisposalKey: KotlinProjectionArrayDisposalKey? = null,
    ): String {
        require(!consumesOwnedAbi || role == WinRTProjectionCallSiteAbiCodecRole.FROM_ABI) {
            "Only a generated FROM_ABI codec may consume an owned ABI value."
        }
        val identity = KotlinProjectionCallSiteCodecIdentity(
            role = role,
            abiTypeName = abiTypeName,
            parameterTypes = parameters.map(KotlinProjectionCallSiteCodecParameter::type),
            returnType = returnType,
            privateDiscriminator = if (role == null) "$operation|$signature" else "",
        )
        codecsByIdentity[identity]?.let { existing ->
            require(existing.arrayDisposalKey == arrayDisposalKey &&
                existing.hasSameImplementation(parameters, body, consumesOwnedAbi)) {
                "Conflicting generated ABI codec implementations for ${role ?: operation} '$abiTypeName': " +
                    "'${existing.sourceSignature}' vs '$signature'."
            }
            return existing.name
        }
        val name = "codec_${operation}_${stableCodecHash("codec", identity.stableDescriptor())}"
        val codec = KotlinProjectionCallSiteCodec(
            name = name,
            sourceSignature = signature,
            role = role,
            abiTypeName = abiTypeName,
            parameters = parameters,
            returnType = returnType,
            body = body,
            consumesOwnedAbi = consumesOwnedAbi,
            arrayDisposalKey = arrayDisposalKey,
        )
        require(codecs.putIfAbsent(name, codec) == null) {
            "WinMD call-site codec hash collision for $operation '$signature'."
        }
        codecsByIdentity[identity] = codec
        return name
    }

    internal fun registerAbiType(metadata: KotlinProjectionAbiTypeMetadata) {
        val existing = abiTypes.putIfAbsent(metadata.abiTypeName, metadata)
        require(existing == null || existing == metadata) {
            "Conflicting generated ABI metadata for '${metadata.abiTypeName}'."
        }
    }

    /** Consumer IR names this provider even when the reference and implementation use different shard counts. */
    internal fun registerVectorSizeReaderProvider(identity: String, type: TypeName, initializer: CodeBlock): String {
        val reference = registerMetadataExpression(identity, type, initializer, deferredInitialization = true, owner = className)
        retainMetadataReference(reference)
        return "${className.canonicalName}.${metadataPropertyName(identity)}"
    }

    private fun metadataPropertyName(identity: String): String = "metadata_${stableCodecHash("metadata", identity)}"

    /**
     * Publishes one immutable module-owned value derived from closed WinMD metadata.
     *
     * The expression is deliberately kept as a KotlinPoet initializer rather than serialized
     * CallSite data. Runtime-owned and compiler-expanded paths therefore consume the same
     * generated representation, while inline-only generation falls back to the original
     * expression because no module support file exists in that mode.
     */
    internal fun registerMetadataExpression(
        identity: String,
        type: TypeName,
        initializer: CodeBlock,
        deferredInitialization: Boolean = false,
        owner: ClassName = metadataSupportClassName(identity),
    ): CodeBlock = registerMetadata(
        identity, type, initializer, deferredInitialization, owner,
    )

    // A validated GUID literal cannot depend on a projection or another shard.
    internal fun registerClosedIid(identity: String, iid: Guid): CodeBlock =
        registerMetadata(identity, GUID_CLASS_NAME, iid.literal(), deferredInitialization = false)

    private fun registerMetadata(
        identity: String,
        type: TypeName,
        initializer: CodeBlock,
        deferredInitialization: Boolean,
        owner: ClassName = metadataSupportClassName(identity),
    ): CodeBlock {
        if (!emitSupportFile) return initializer
        val name = metadataPropertyName(identity)
        val value = KotlinProjectionModuleMetadata(
            identity = identity,
            name = name,
            owner = owner,
            type = type,
            initializer = initializer,
            deferredInitialization = deferredInitialization,
        )
        metadata[name]?.let { existing ->
            require(existing.hasSameImplementation(value)) {
                "Conflicting generated module metadata for '$identity'."
            }
        } ?: run {
            metadata[name] = value
        }
        return CodeBlock.of("%T.%L", owner, name)
    }

    internal fun typedInvocation(
        referenceExpression: String,
        slotExpression: CodeBlock,
        invocation: KotlinTypedProjectionCallSiteInvocation,
        objectReceiver: Boolean = false,
        functionBody: Boolean = false,
        requireResult: Boolean = false,
    ): CodeBlock {
        val arguments = listOf(CodeBlock.of("%L", if (objectReceiver) "this" else referenceExpression), slotExpression) +
            invocation.arguments
        val target = if (objectReceiver) null else invocationTarget(invocation.plan)
        if (target == null) record(invocation.plan)
        if (target == null || target.inlineCall != null) {
            return inlineInvocation(target?.inlineCall ?: invocation.plan, arguments, objectReceiver, functionBody, requireResult)
        }
        val expression = renderTargetInvocation(target, arguments)
        if (!functionBody) return expression
        return if (invocation.plan.returnType == Unit::class.asClassName()) CodeBlock.of("%L\n", expression)
            else CodeBlock.of("return(%L)%L\n", expression, resultCheck(requireResult))
    }

    private fun resultCheck(required: Boolean): CodeBlock =
        if (required) CodeBlock.of(" ?: error(%S)", "WINRT_E_NULL_ABI_RETURN") else CodeBlock.of("")

    internal fun observe(invocation: KotlinTypedProjectionCallSiteInvocation) {
        record(invocation.plan)
    }

    // The overlay is emitted in the business compilation. Resolve its module
    // entry exactly as typedInvocation does, without retaining its Kotlin body.
    internal fun registerOverlayCall(invocation: KotlinTypedProjectionCallSiteInvocation) {
        invocationTarget(invocation.plan)
    }

    internal fun renderFiles(
        layout: KotlinProjectionGenerationLayout,
        renderContents: Boolean = true,
    ): List<KotlinProjectionFile> {
        // Typed stubs carry WinMD facts; all platform marshaling is lowered from IR.
        val calls = observedCalls.values.mapNotNull { if (it.emitted) it.plan else null }
        val disposalImplementations = indexDisposalImplementations()
        val renderedMetadata = reachableMetadata()
        if (calls.isEmpty() && codecs.isEmpty() && abiTypes.isEmpty() && renderedMetadata.isEmpty()) return emptyList()
        val sourcePrefix = when (layout) {
            KotlinProjectionGenerationLayout.SingleSourceSet -> ""
            KotlinProjectionGenerationLayout.ExpectActualJvm -> "commonMain/kotlin/"
        }
        val callsByOwner = calls.groupBy(::typedCallSiteSupportClassName)
        val codecsByOwner = codecs.values.groupBy { codec -> abiSupportClassName(codec.abiTypeName) }
        val abiTypesByOwner = abiTypes.values.groupBy { metadata -> abiSupportClassName(metadata.abiTypeName) }
        val metadataByOwner = renderedMetadata.groupBy(KotlinProjectionModuleMetadata::owner)
        val supportOwners = (callsByOwner.keys + codecsByOwner.keys + abiTypesByOwner.keys + metadataByOwner.keys)
            .distinct()
            .sortedBy(ClassName::canonicalName)
        return supportOwners.map { owner ->
            renderFile(
                sourcePrefix = sourcePrefix,
                owner = owner,
                renderedCalls = callsByOwner[owner].orEmpty(),
                disposalImplementations = disposalImplementations,
                renderedCodecs = codecsByOwner[owner].orEmpty(),
                renderedAbiTypes = abiTypesByOwner[owner].orEmpty(),
                renderedMetadata = metadataByOwner[owner].orEmpty(),
                renderContents = renderContents,
            )
        }
    }

    internal fun plannedCallNames(minCallOccurrences: Int = 2): Set<String> =
        observedCalls.mapNotNullTo(HashSet()) { (name, call) ->
            name.takeIf {
                call.occurrences >= minCallOccurrences && KotlinRuntimeOwnedProjectionCallSites.declarationFor(call.plan) == null
            }
        }

    /** Keep the module tables, but count actual uses independently of planning. */
    internal fun beginEmission() {
        enabledCalls = plannedCallNames()
        observedCalls.clear()
    }

    private fun record(plan: KotlinTypedProjectionCallSitePlan): ObservedCall {
        registerPlatformShape(plan.platformShape)
        val call = observedCalls.getOrPut(plan.functionName) { ObservedCall(plan) }
        require(call.plan === plan || call.plan.hasSameRenderedDeclarationAs(plan)) {
            "Generated WinRT CallSite '${plan.functionName}' maps to conflicting emitted declarations."
        }
        call.occurrences++
        return call
    }

    private fun invocationTarget(plan: KotlinTypedProjectionCallSitePlan): ModuleCallTarget {
        val call = record(plan)
        val functionName = plan.functionName
        KotlinRuntimeOwnedProjectionCallSites.declarationFor(plan)?.let { declaration ->
            return ModuleCallTarget(
                className = ClassName.bestGuess(declaration.ownerFqName),
                functionName = declaration.functionName,
            )
        }
        val enabled = enabledCalls
        if (enabled != null && functionName !in enabled) {
            return ModuleCallTarget(
                functionName = "__winrtCallSite_$functionName",
                inlineCall = plan,
            )
        }
        call.emitted = true
        return ModuleCallTarget(
            className = typedCallSiteSupportClassName(plan),
            functionName = functionName,
        )
    }

    private fun registerPlatformShape(shape: KotlinProjectionPlatformCallShape) {
        val existing = platformShapeDescriptorsByHash.putIfAbsent(shape.stableHash, shape.canonicalDescriptor)
        require(existing == null || existing == shape.canonicalDescriptor) {
            "Generated WinRT platform call-shape hash collision '${shape.stableHash}': " +
                "'$existing' vs '${shape.canonicalDescriptor}'."
        }
    }

    private fun renderFile(
        sourcePrefix: String,
        owner: ClassName,
        renderedCalls: Collection<KotlinTypedProjectionCallSitePlan>,
        disposalImplementations: Map<String, KotlinProjectionCallSiteCodec>,
        renderedCodecs: Collection<KotlinProjectionCallSiteCodec>,
        renderedAbiTypes: Collection<KotlinProjectionAbiTypeMetadata>,
        renderedMetadata: Collection<KotlinProjectionModuleMetadata>,
        renderContents: Boolean,
    ): KotlinProjectionFile {
        val fileName = owner.simpleName
        val abiTypesByName = renderedAbiTypes.associateBy(KotlinProjectionAbiTypeMetadata::abiTypeName)
        val abiTypeCodecNames = renderedCodecs
            .asSequence()
            .filter { codec -> codec.role != null && codec.abiTypeName in abiTypesByName }
            .groupBy(KotlinProjectionCallSiteCodec::abiTypeName)
            .mapValues { (_, codecs) -> codecs.minOf(KotlinProjectionCallSiteCodec::name) }
        val type = TypeSpec.objectBuilder(fileName)
            .addAnnotation(KOTLIN_PUBLISHED_API_CLASS_NAME)
            .addModifiers(KModifier.INTERNAL)
            .apply {
                renderedMetadata
                    .forEach { value -> addProperty(renderMetadata(value)) }
                renderedMetadata
                    .filter { it.layer != null }
                    .groupBy { it.layer }
                    .forEach { (layer, values) ->
                        addType(TypeSpec.objectBuilder("MetadataLayer_$layer")
                            .addModifiers(KModifier.PRIVATE)
                            .apply {
                                values.forEach { value ->
                                    addProperty(PropertySpec.builder(value.name, value.type)
                                        .initializer(value.initializer).build())
                                }
                            }.build())
                    }
                renderedAbiTypes
                    .filter { metadata -> metadata.abiTypeName !in abiTypeCodecNames }
                    .sortedBy(KotlinProjectionAbiTypeMetadata::abiTypeName)
                    .forEach { metadata -> addType(renderAbiType(metadata)) }
                renderedCodecs.sortedBy(KotlinProjectionCallSiteCodec::name)
                    .forEach { codec ->
                        val metadata = abiTypesByName[codec.abiTypeName]
                            ?.takeIf { abiTypeCodecNames[codec.abiTypeName] == codec.name }
                        addFunction(renderCodec(codec, metadata, disposalImplementations[codec.name]))
                    }
                renderedCalls.sortedBy(KotlinTypedProjectionCallSitePlan::functionName)
                    .forEach { plan -> addFunction(renderFunction(plan)) }
            }
            .build()
        return FileSpec.builder(owner.packageName, fileName)
            .addGeneratedProjectionSuppressions()
            .addType(type)
            .build()
            .projectionFile("$sourcePrefix${owner.packageName.replace('.', '/')}/$fileName.kt", renderContents)
    }

    private fun abiSupportClassName(abiTypeName: String): ClassName {
        return supportShardClassName("abi-shard", abiTypeName)
    }

    private fun metadataSupportClassName(identity: String): ClassName =
        supportShardClassName("metadata-shard", identity)

    private fun typedCallSiteSupportClassName(plan: KotlinTypedProjectionCallSitePlan): ClassName =
        supportShardClassName("typed-call-shard", plan.functionName)

    private fun callSiteSupportClassName(shape: KotlinProjectionPlatformCallShape): ClassName {
        return supportShardClassName("call-shape-shard", shape.canonicalDescriptor)
    }

    private fun supportShardClassName(kind: String, identity: String): ClassName {
        if (abiSupportShardCount == 1) return className
        val bucket = stableCodecHash(kind, identity)
            .take(2)
            .toInt(16)
            .and(abiSupportShardCount - 1)
            .toString(16)
            .padStart(2, '0')
        return ClassName(className.packageName, "${className.simpleName}_Abi_$bucket")
    }

    private fun renderMetadata(metadata: KotlinProjectionModuleMetadata): PropertySpec {
        // The @PublishedApi internal owner limits visibility. Public members on that owner
        // retain the unmangled getters needed by inline callers without property annotation carriers.
        val property = PropertySpec.builder(metadata.name, metadata.type)
        if (metadata.layer != null) {
            property.getter(
                FunSpec.getterBuilder()
                    .addStatement("return MetadataLayer_%L.%L", metadata.layer, metadata.name)
                    .build(),
            )
        } else {
            property.initializer(metadata.initializer)
        }
        return property.build()
    }

    /**
     * Metadata expressions are composed while a call-site plan is being inspected, before the
     * planner knows whether that call will become a module codec or remain an inline call site.
     * Keep only values reachable from emitted codecs or closed helpers, otherwise a one-off call would create
     * an otherwise empty support file. Dependencies are returned before their users so same-object
     * Kotlin initializers cannot observe an uninitialized later property.
     */
    private fun reachableMetadata(): List<KotlinProjectionModuleMetadata> {
        if (metadata.isEmpty()) return emptyList()
        val values = metadata.values.toList()
        val byName = values.associateBy(KotlinProjectionModuleMetadata::name)
        // Generated names have a fixed-width hash. Scan each expression once instead of
        // formatting and searching it separately for every registered metadata value.
        fun references(text: String): List<KotlinProjectionModuleMetadata> =
            metadataReferencePattern.findAll(text)
                .mapNotNull { byName[it.value] }
                .distinctBy(KotlinProjectionModuleMetadata::name)
                .sortedBy(KotlinProjectionModuleMetadata::name)
                .toList()
        val roots = codecs.values.flatMap { references(it.body.toString()) } +
            externalMetadataReferences.mapNotNull(byName::get)
        if (roots.isEmpty()) return emptyList()

        val reachable = linkedMapOf<String, KotlinProjectionModuleMetadata>()
        val visiting = linkedSetOf<String>()
        fun visit(value: KotlinProjectionModuleMetadata) {
            if (value.name in reachable) return
            check(visiting.add(value.name)) {
                "Cyclic generated module metadata dependency at '${value.name}'."
            }
            val dependencies = references(value.initializer.toString())
            dependencies.forEach(::visit)
            visiting.remove(value.name)
            // Eager fields only read earlier eager fields of this owner. Every other
            // edge between holders strictly decreases the layer, even for A -> B -> A.
            val deepest = dependencies.maxOfOrNull { reachable.getValue(it.name).layer ?: -1 } ?: -1
            val deferred = value.deferredInitialization || deepest >= 0 || dependencies.any { it.owner != value.owner }
            reachable[value.name] = if (deferred) value.copy(layer = deepest + 1) else value
        }
        roots.sortedBy(KotlinProjectionModuleMetadata::name).forEach { root ->
            visit(root)
        }
        return reachable.values.toList()
    }

    private fun renderFunction(plan: KotlinTypedProjectionCallSitePlan): FunSpec =
        FunSpec.builder(plan.functionName)
            .tag(RetainReferenceBody::class, RetainReferenceBody)
            .addAnnotation(KOTLIN_PUBLISHED_API_CLASS_NAME)
            .addModifiers(KModifier.INTERNAL)
            .addParameter("instance", COM_OBJECT_REFERENCE_CLASS_NAME)
            .addParameter("slot", Int::class)
            .apply {
                plan.parameters.forEachIndexed { index, parameter ->
                    addParameter(
                        ParameterSpec.builder("arg$index", parameter.type)
                            .apply {
                                plan.metadata.parameters[index].annotationSpecOrNull()
                                    ?.let(::addAnnotation)
                            }
                            .build(),
                    )
                }
            }
            .returns(plan.returnType)
            .apply {
                addAnnotation(plan.callSiteAnnotationSpec())
                addStatement("return TODO(%S)", MODULE_CALL_SITE_PLACEHOLDER)
            }
            .build()

    private fun renderCodec(
        codec: KotlinProjectionCallSiteCodec,
        abiTypeMetadata: KotlinProjectionAbiTypeMetadata?,
        disposalImplementation: KotlinProjectionCallSiteCodec?,
    ): FunSpec =
        FunSpec.builder(codec.name)
            .addModifiers(KModifier.INTERNAL)
            .apply {
                codec.parameters.forEach { parameter ->
                    addParameter(ParameterSpec.builder(parameter.name, parameter.type).build())
                }
            }
            .returns(codec.returnType)
            .apply {
                abiTypeMetadata?.let { metadata -> addAnnotation(metadata.annotationSpec()) }
                codec.role?.let { role ->
                    addAnnotation(
                        AnnotationSpec.builder(WINRT_PROJECTION_ABI_CODEC_CLASS_NAME)
                            .addMember(
                                "role = %T.%L",
                                WINRT_PROJECTION_ABI_CODEC_ROLE_CLASS_NAME,
                                role.name,
                            )
                            .addMember("type = %S", codec.abiTypeName)
                            .apply {
                                if (codec.consumesOwnedAbi) addMember("consumesOwnedAbi = true")
                                if (role == WinRTProjectionCallSiteAbiCodecRole.CREATE_MARSHALER && codec.abiTypeName == "System.Object") {
                                    addMember("scopedNativeInspectable = true")
                                }
                            }
                            .build(),
                    )
                }
            }
            .addCode(sharedDisposalBody(codec, disposalImplementation))
            .build()

    // Rebuilt for each render after registration: no stale representative when codecs are added.
    private fun indexDisposalImplementations(): Map<String, KotlinProjectionCallSiteCodec> =
        buildMap {
            val groups = codecs.values.asSequence()
                .filter { it.role == WinRTProjectionCallSiteAbiCodecRole.DISPOSE_ABI &&
                    it.arrayDisposalKey != null && it.parameters.size == 2 &&
                    it.parameters.all { parameter -> parameter.type == RAW_ADDRESS_CLASS_NAME } }
                .groupBy { Triple(it.returnType, it.parameters, it.arrayDisposalKey) }
            for (group in groups.values) {
                val implementation = group.minBy(KotlinProjectionCallSiteCodec::name)
                for (codec in group) put(codec.name, implementation)
            }
        }

    private fun sharedDisposalBody(
        codec: KotlinProjectionCallSiteCodec,
        implementation: KotlinProjectionCallSiteCodec?,
    ): CodeBlock {
        // Preserve every ABI type/role binding, but emit an identical raw disposal loop once.
        // The key is composed with the cleanup operation, layout and exact custom function.
        // Text equality is only a consistency assertion, never the selection criterion.
        if (implementation == null) return codec.body
        check(implementation.hasSameImplementation(codec.parameters, codec.body, codec.consumesOwnedAbi)) {
            "Conflicting implementations of array disposal ${codec.arrayDisposalKey}"
        }
        if (implementation.name == codec.name) return codec.body
        return CodeBlock.builder()
            .add("return %T.%L(", abiSupportClassName(implementation.abiTypeName), implementation.name)
            .apply { codec.parameters.forEachIndexed { index, parameter ->
                if (index > 0) add(", ")
                add("%N", parameter.name)
            } }
            .add(")\n")
            .build()
    }

    private fun renderAbiType(metadata: KotlinProjectionAbiTypeMetadata): TypeSpec =
        TypeSpec.objectBuilder("AbiType_${stableCodecHash("type", metadata.abiTypeName)}")
            .addModifiers(KModifier.INTERNAL)
            .addAnnotation(metadata.annotationSpec())
            .build()

    private fun renderTargetInvocation(
        target: ModuleCallTarget,
        arguments: List<CodeBlock>,
    ): CodeBlock {
        return CodeBlock.builder()
            .apply {
                target.className?.let { owner -> add("%T.%L(\n", owner, target.functionName) }
                    ?: add("%L(\n", target.functionName)
            }
            .indent()
            .apply { arguments.forEach { argument -> add("%L,\n", argument) } }
            .unindent()
            .add(")")
            .build()
    }

    internal fun inlineInvocation(
        plan: KotlinTypedProjectionCallSitePlan,
        arguments: List<CodeBlock>,
        objectReceiver: Boolean = false,
        functionBody: Boolean = false,
        requireResult: Boolean = false,
    ): CodeBlock {
        val receiver = if (objectReceiver) WINRT_OBJECT_BASE_CLASS_NAME.parameterizedBy(com.squareup.kotlinpoet.STAR)
            else COM_OBJECT_REFERENCE_CLASS_NAME
        val parameterTypes = listOf(receiver, Int::class.asClassName()) +
            plan.parameters.map(KotlinTypedProjectionCallSiteParameter::type)
        require(arguments.size == parameterTypes.size) {
            "WinMD call-site plan ${plan.functionName} expected ${parameterTypes.size} typed arguments, " +
                "but generation supplied ${arguments.size}."
        }
        return CodeBlock.builder()
            .apply {
                if (!functionBody) add("kotlin.run {\n").indent()
                parameterTypes.zip(arguments).forEachIndexed { index, (type, argument) ->
                    if (index >= 2) {
                        plan.metadata.parameters[index - 2].annotationSpecOrNull()?.let { annotation ->
                            add("%L\n", annotation)
                        }
                    }
                    add("val %L%L: %T = %L\n", INLINE_CALL_SITE_ARGUMENT_PREFIX, index, type, argument)
                }
            }
            .add("%L\n", plan.callSiteAnnotationSpec())
            .add(
                "val %L: %T = %M(",
                INLINE_CALL_SITE_RESULT_NAME,
                plan.returnType,
                MemberName("io.github.composefluent.winrt.runtime", "winRTProjectionCallSiteArguments"),
            )
            .apply {
                arguments.indices.forEach { index ->
                    if (index != 0) add(", ")
                    add("%L%L", INLINE_CALL_SITE_ARGUMENT_PREFIX, index)
                }
            }
            .add(")\n")
            .apply {
                if (plan.returnType != Unit::class.asClassName()) {
                    add(if (functionBody) "return %L%L\n" else "%L%L\n", INLINE_CALL_SITE_RESULT_NAME, resultCheck(requireResult))
                }
                if (!functionBody) unindent().add("}")
            }
            .build()
    }

    private data class ModuleCallTarget(
        val className: ClassName? = null,
        val functionName: String,
        val inlineCall: KotlinTypedProjectionCallSitePlan? = null,
    )

    private companion object {
        const val MODULE_CALL_SITE_PLACEHOLDER = "Lowered while compiling the generated WinRT module"
        const val INLINE_CALL_SITE_ARGUMENT_PREFIX = "__winrtCallSiteArgument"
        const val INLINE_CALL_SITE_RESULT_NAME = "__winrtCallSiteResult"

        val WINRT_PROJECTION_CALL_SITE_CLASS_NAME =
            ClassName("io.github.composefluent.winrt.runtime", "WinRTProjectionCallSite")
        val WINRT_PROJECTION_PARAMETER_CLASS_NAME =
            ClassName("io.github.composefluent.winrt.runtime", "WinRTProjectionParameter")
        val WINRT_CALL_SITE_HRESULT_POLICY_CLASS_NAME =
            ClassName("io.github.composefluent.winrt.runtime", "WinRTCallSiteHResultPolicy")
        val WINRT_CALL_SITE_RESULT_KIND_CLASS_NAME =
            ClassName("io.github.composefluent.winrt.runtime", "WinRTCallSiteResultKind")
        val WINRT_CALL_SITE_PARAMETER_DIRECTION_CLASS_NAME =
            ClassName("io.github.composefluent.winrt.runtime", "WinRTCallSiteParameterDirection")
        val WINRT_PROJECTION_ABI_CODEC_CLASS_NAME =
            ClassName("io.github.composefluent.winrt.runtime", "WinRTProjectionAbiCodec")
        val WINRT_PROJECTION_ABI_CODEC_ROLE_CLASS_NAME =
            ClassName("io.github.composefluent.winrt.runtime", "WinRTProjectionAbiCodecRole")

        fun stableCodecHash(operation: String, signature: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest("$operation|$signature".toByteArray(Charsets.UTF_8))
                .take(8)
                .joinToString("") { byte ->
                    (byte.toInt() and 0xff).toString(16).padStart(2, '0')
                }
    }
}

private fun KotlinTypedProjectionCallSitePlan.hasSameRenderedDeclarationAs(
    other: KotlinTypedProjectionCallSitePlan,
): Boolean =
    metadata == other.metadata &&
        returnType == other.returnType &&
        parameters.map(KotlinTypedProjectionCallSiteParameter::type) ==
        other.parameters.map(KotlinTypedProjectionCallSiteParameter::type)

internal fun KotlinTypedProjectionCallSitePlan.callSiteAnnotationSpec(): AnnotationSpec =
    AnnotationSpec.builder(
        ClassName("io.github.composefluent.winrt.runtime", "WinRTProjectionCallSite"),
    ).apply {
        if (metadata.hResultPolicy != WinRTProjectionCallSiteHResultPolicy.CHECK) {
            addMember(
                "hResult = %T.%L",
                ClassName("io.github.composefluent.winrt.runtime", "WinRTCallSiteHResultPolicy"),
                metadata.hResultPolicy.name,
            )
        }
        if (metadata.resultKind != WinRTProjectionCallSiteResultKind.INFER) {
            addMember(
                "result = %T.%L",
                ClassName("io.github.composefluent.winrt.runtime", "WinRTCallSiteResultKind"),
                metadata.resultKind.name,
            )
        }
        if (metadata.returnAbiType.isNotEmpty()) addMember("returnAbiType = %S", metadata.returnAbiType)
    }.build()

internal fun WinRTProjectionParameterMetadata.annotationSpecOrNull(): AnnotationSpec? {
    if (direction == WinRTProjectionCallSiteParameterDirection.IN && abiType.isEmpty()) return null
    return AnnotationSpec.builder(
        ClassName("io.github.composefluent.winrt.runtime", "WinRTProjectionParameter"),
    ).apply {
        if (direction != WinRTProjectionCallSiteParameterDirection.IN) {
            addMember(
                "direction = %T.%L",
                ClassName("io.github.composefluent.winrt.runtime", "WinRTCallSiteParameterDirection"),
                direction.name,
            )
        }
        if (abiType.isNotEmpty()) addMember("abiType = %S", abiType)
    }.build()
}

internal data class KotlinProjectionCallSiteCodecParameter(
    val name: String,
    val type: TypeName,
)

private data class KotlinProjectionCallSiteCodec(
    val name: String,
    val sourceSignature: String,
    val role: WinRTProjectionCallSiteAbiCodecRole?,
    val abiTypeName: String,
    val parameters: List<KotlinProjectionCallSiteCodecParameter>,
    val returnType: TypeName,
    val body: CodeBlock,
    val consumesOwnedAbi: Boolean,
    val arrayDisposalKey: KotlinProjectionArrayDisposalKey?,
) {
    fun hasSameImplementation(
        otherParameters: List<KotlinProjectionCallSiteCodecParameter>,
        otherBody: CodeBlock,
        otherConsumesOwnedAbi: Boolean,
    ): Boolean =
        parameters == otherParameters &&
            body.toString() == otherBody.toString() &&
            consumesOwnedAbi == otherConsumesOwnedAbi
}

private data class KotlinProjectionModuleMetadata(
    val identity: String,
    val name: String,
    val owner: ClassName,
    val type: TypeName,
    val initializer: CodeBlock,
    val deferredInitialization: Boolean,
    val layer: Int? = null,
) {

    fun hasSameImplementation(other: KotlinProjectionModuleMetadata): Boolean =
        identity == other.identity &&
            owner == other.owner &&
            type == other.type &&
            initializer.toString() == other.initializer.toString() &&
            deferredInitialization == other.deferredInitialization
}

private data class KotlinProjectionCallSiteCodecIdentity(
    val role: WinRTProjectionCallSiteAbiCodecRole?,
    val abiTypeName: String,
    val parameterTypes: List<TypeName>,
    val returnType: TypeName,
    val privateDiscriminator: String,
) {
    fun stableDescriptor(): String = buildString {
        append(role?.name ?: "PRIVATE")
        append('|')
        append(abiTypeName)
        parameterTypes.joinTo(this, prefix = "|(", postfix = ")")
        append("|")
        append(returnType)
        if (privateDiscriminator.isNotEmpty()) {
            append('|')
            append(privateDiscriminator)
        }
    }
}

// Exclude caller expressions and parameter names. Each use binds its own arguments.
private data class PreparedCallSiteKey(
    val result: KotlinProjectionAbiTypeBinding,
    val parameters: List<Pair<KotlinProjectionAbiTypeBinding, WinRTMetadataParameterCategory>>,
    val suppressHResult: Boolean,
    val hResultPolicy: WinRTProjectionCallSiteHResultPolicy?,
    val callerOwnedResultType: TypeName?,
)

internal data class KotlinProjectionAbiTypeMetadata(
    val abiTypeName: String,
    val kind: WinRTProjectionCallSiteAbiTypeKind,
    val carrier: WinRTProjectionCallSiteAbiCarrier = WinRTProjectionCallSiteAbiCarrier.ADDRESS,
    val transform: WinRTProjectionCallSiteValueTransform = WinRTProjectionCallSiteValueTransform.IDENTITY,
    val size: Int = 0,
    val alignment: Int = 0,
    val reference: WinRTProjectionCallSiteAbiReferenceKind = WinRTProjectionCallSiteAbiReferenceKind.NONE,
)

internal fun KotlinProjectionAbiTypeMetadata.annotationSpec(): AnnotationSpec =
    AnnotationSpec.builder(WINRT_PROJECTION_ABI_TYPE_CLASS_NAME)
        .addMember("name = %S", abiTypeName)
        .addMember("kind = %T.%L", WINRT_PROJECTION_ABI_TYPE_KIND_CLASS_NAME, kind.name)
        .addMember("carrier = %T.%L", WINRT_PROJECTION_ABI_CARRIER_CLASS_NAME, carrier.name)
        .apply {
            if (size > 0) addMember("size = %L", size)
            if (alignment > 0) addMember("alignment = %L", alignment)
            if (transform != WinRTProjectionCallSiteValueTransform.IDENTITY) {
                addMember(
                    "transform = %T.%L",
                    WINRT_PROJECTION_ABI_VALUE_TRANSFORM_CLASS_NAME,
                    transform.name,
                )
            }
            if (reference != WinRTProjectionCallSiteAbiReferenceKind.NONE) {
                addMember(
                    "reference = %T.%L",
                    WINRT_PROJECTION_ABI_REFERENCE_KIND_CLASS_NAME,
                    reference.name,
                )
            }
        }
        .build()

internal fun inlineOnlyModulePlatformAbiCallSupport(): KotlinModulePlatformAbiCallSupport =
    KotlinModulePlatformAbiCallSupport(
        className = ClassName(
            "io.github.composefluent.winrt.projections.support",
            "WinRTModulePlatformAbiCall",
        ),
        enabledCalls = emptySet(),
        emitSupportFile = false,
    )
