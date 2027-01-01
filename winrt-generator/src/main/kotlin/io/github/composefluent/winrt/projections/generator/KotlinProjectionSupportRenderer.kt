package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.winRTEventHandlerKindForTypeName
import io.github.composefluent.winrt.metadata.WinRTEventHandlerKind
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTDirectInboundShapeKind
import io.github.composefluent.winrt.metadata.WinRTEventHelperSubclassDescriptor
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.WinRTTypeRefKind
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.semanticHelpers
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.STAR
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.asClassName
import kotlin.io.path.extension

class KotlinProjectionSupportRenderer private constructor(
    internal val typeRenderer: KotlinProjectionRenderer,
    internal val visibilityOnlyTypeDescriptors: Boolean,
) {
    constructor() : this(visibilityOnlyTypeDescriptors = false)

    constructor(visibilityOnlyTypeDescriptors: Boolean) : this(KotlinProjectionRenderer(), visibilityOnlyTypeDescriptors)

    private val supportTypeRenderer = KotlinProjectionRenderer(
        useInterfaceProjectionArtifacts = true,
    )
    private val planner = KotlinProjectionPlanner()
    private val eventProjectionHelperTypesPerFile: Int = 96

    internal fun withModulePlatformAbiCalls(
        calls: KotlinModulePlatformAbiCallSupport?,
        ownerIdentity: String?,
        helpers: WinRTMetadataSemanticHelpers? = null,
    ): KotlinProjectionSupportRenderer =
        KotlinProjectionSupportRenderer(
            typeRenderer.withModulePlatformAbiCalls(calls, ownerIdentity, guidSignatureHelpers = helpers),
            visibilityOnlyTypeDescriptors,
        )
    internal val AUTHORING_ABI_OPERATIONS = listOf(
        "GetAbi",
        "FromAbi",
        "FromManaged",
        "CreateMarshaler",
        "CreateMarshaler2",
        "CreateMarshalerArray",
        "GetAbiArray",
        "FromAbiArray",
        "CopyAbiArray",
        "FromManagedArray",
        "DisposeMarshaler",
        "DisposeMarshalerArray",
        "DisposeAbi",
        "DisposeAbiArray",
    )
    internal val AUTHORING_CUSTOM_QI_NOT_HANDLED_INTERFACES = listOf(
        "IInspectable",
        "IWeakReferenceSource",
    )
    fun render(
        model: WinRTMetadataModel,
        plans: List<KotlinTypeProjectionPlan>,
        context: WinRTMetadataProjectionContext = WinRTMetadataProjectionContext(sources = emptyList()),
        emitProjectionRegistrar: Boolean = true,
        excludedProjectionTypeNames: Set<String> = emptySet(),
        authoredRuntimeClassNames: Set<String> = emptySet(),
        authoringHostExportsClassName: ClassName = WINRT_AUTHORING_HOST_EXPORTS_CLASS_NAME,
        authoringServerActivationFactoriesClassName: ClassName = WINRT_AUTHORING_SERVER_ACTIVATION_FACTORIES_CLASS_NAME,
        authoringModuleActivationFactoryPlanClassName: ClassName = WINRT_AUTHORING_MODULE_ACTIVATION_FACTORY_PLAN_CLASS_NAME,
        emitJvmAuthoringHostExports: Boolean = true,
        eventProjectionHelperFilePrefix: String = "WinRTEventProjectionHelper",
        namespaceAdditionsClassName: ClassName = WINRT_NAMESPACE_ADDITIONS_CLASS_NAME,
        supportOwnerIdentity: String? = null,
        excludedSourceAdditionTypeNames: Set<String> = emptySet(),
        modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport? = null,
    ): List<KotlinProjectionFile> = renderSupport(
        inputs = KotlinProjectionInputs(model, model.semanticHelpers(), context, excludedSourceAdditionTypeNames),
        plans = plans,
        emitProjectionRegistrar = emitProjectionRegistrar,
        excludedProjectionTypeNames = excludedProjectionTypeNames,
        authoredRuntimeClassNames = authoredRuntimeClassNames,
        authoringHostExportsClassName = authoringHostExportsClassName,
        authoringServerActivationFactoriesClassName = authoringServerActivationFactoriesClassName,
        authoringModuleActivationFactoryPlanClassName = authoringModuleActivationFactoryPlanClassName,
        emitJvmAuthoringHostExports = emitJvmAuthoringHostExports,
        eventProjectionHelperFilePrefix = eventProjectionHelperFilePrefix,
        namespaceAdditionsClassName = namespaceAdditionsClassName,
        supportOwnerIdentity = supportOwnerIdentity,
        modulePlatformAbiCalls = modulePlatformAbiCalls,
    ).map(KotlinProjectionFile::withContents)

    internal fun renderSupport(
        inputs: KotlinProjectionInputs,
        plans: List<KotlinTypeProjectionPlan>,
        emitProjectionRegistrar: Boolean,
        excludedProjectionTypeNames: Set<String>,
        authoredRuntimeClassNames: Set<String>,
        authoringHostExportsClassName: ClassName,
        authoringServerActivationFactoriesClassName: ClassName,
        authoringModuleActivationFactoryPlanClassName: ClassName,
        emitJvmAuthoringHostExports: Boolean,
        eventProjectionHelperFilePrefix: String,
        namespaceAdditionsClassName: ClassName,
        supportOwnerIdentity: String?,
        modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport?,
        output: ProjectionOutput = ProjectionOutput.Sources,
        nativeInstanceMemberDemand: NativeInstanceMemberDemand? = null,
        nativeStaticMemberDemand: Set<String>? = null,
        runtimeClassRegistration: String? = null,
        closedGenerics: KotlinClosedGenericProjections = KotlinClosedGenericProjections(inputs, plans, supportOwnerIdentity),
    ): List<KotlinProjectionFile> {
        val model = inputs.model
        val semanticHelpers = inputs.helpers
        val inventory = inputs.inventory.let { inventory ->
            if (authoredRuntimeClassNames.isEmpty()) inventory else {
                // CsWinRT component authoring owns only the component's authored types.
                // The metadata model also contains referenced SDK runtime classes: they
                // still need their normal registrar and Native construction discovery.
                val authored = inventory.authoredMetadataTypeMappings.filter {
                    it.projectedTypeName in authoredRuntimeClassNames
                }
                inventory.copy(authoredMetadataTypeMappings = authored,
                    helperOutputs = inventory.helperOutputs.copy(
                        authoringMetadataTypeMappingHelperRequired = inputs.context.component && authored.isNotEmpty()))
            }
        }
        val projectionTypes = model.typesByQualifiedName
        typeRenderer.projectionTypesByQualifiedName = projectionTypes
        supportTypeRenderer.projectionTypesByQualifiedName = projectionTypes
        val implementation = output == ProjectionOutput.NativeImplementation
        val authoringFiles = if (!inventory.helperOutputs.authoringMetadataTypeMappingHelperRequired) {
            emptyList()
        } else buildList {
            val plansByName = plans.associateBy { it.type.qualifiedName }
            val mappings = inventory.authoredMetadataTypeMappings.associateBy { it.projectedTypeName }
            for (name in mappings.keys) {
                require(name in plansByName) {
                    "Support renderer requires authored metadata type $name to have a projection plan before rendering authoring support files."
                }
            }
            if (implementation) return@buildList
            add(renderAuthoringMetadataTypeMappingHelper(inventory))
            // Mappings are already scoped to this component. Keep SDK plans available for
            // referenced signatures, but never emit host factories for those dependencies.
            val wrappers = mappings.values.sortedBy { it.projectedTypeName }.map { mapping ->
                plansByName.getValue(mapping.projectedTypeName) to mapping
            }
            if (wrappers.isEmpty()) return@buildList
            add(renderAuthoringWrapperPlan(wrappers))
            val instances = wrappers.mapNotNull { (plan, _) ->
                plan.takeIf { it.type.kind == WinRTTypeKind.RuntimeClass && !semanticHelpers.isStatic(it.type) }
            }
            if (instances.isEmpty()) return@buildList
            add(renderAuthoringAbiClassPlan(instances, semanticHelpers))
            add(renderAuthoringWrappers(instances))
            add(renderAuthoringAbiClasses(instances))
            add(renderAuthoringCustomQueryInterfacePlan(instances, semanticHelpers))
            add(renderAuthoringActivationFactoryPlan(instances, semanticHelpers))
            add(renderAuthoringModuleActivationFactoryPlan(instances, authoringModuleActivationFactoryPlanClassName))
            add(renderAuthoringServerActivationFactories(
                instances, plansByName, semanticHelpers,
                authoringServerActivationFactoriesClassName, authoringModuleActivationFactoryPlanClassName,
            ))
            add(renderAuthoringHostExports(
                authoringHostExportsClassName, authoringServerActivationFactoriesClassName,
                emitJvmAddressWrappers = emitJvmAuthoringHostExports,
            ))
            add(renderAuthoringCcwFactories(instances, plansByName, semanticHelpers, supportOwnerIdentity))
        }
        if (output == ProjectionOutput.Authoring) return authoringFiles
        val registrations = if (emitProjectionRegistrar) {
            ProjectionRegistrationPlan(plans, inventory, excludedProjectionTypeNames, typeRenderer)
        } else null
        return buildList {
            addAll(authoringFiles)
            val projected = plans.filterNot { it.type.qualifiedName in excludedProjectionTypeNames }
            // Only published projections feed type visibility and source additions into identity.
            if (!implementation) renderTypeShapeDescriptorCompilerInput(projected)?.let(::add)
            if (implementation) registrations?.nativeIdentityInput(projected, typeRenderer,
                supportOwnerIdentity.orEmpty(), nativeInstanceMemberDemand, runtimeClassRegistration != null)?.let(::add)
            val resourceNames = winUIXamlComponentResourceDictionaryRuntimeClassNames(model, plans)
            listOfNotNull(
                registrations?.compilerInput(),
                renderCompilerSupportManifest(
                    resourceNames.size,
                    registrations?.size ?: 0,
                    supportOwnerIdentity,
                ),
                renderWinUIXamlComponentResourceInput(resourceNames),
                renderNamespaceAdditions(inventory, namespaceAdditionsClassName),
            ).forEach(::add)
            // These files contain ordinary projection declarations. Compile them with
            // their owners so unused extensions never become business demand roots.
            val names = projected.mapTo(hashSetOf()) { it.type.qualifiedName }
            addAll(renderProjectionExtensions(names, nativeInstanceMemberDemand, projected, nativeStaticMemberDemand))
            projected.mapNotNullTo(this) { typeRenderer.eventArgumentExtensions(it, nativeInstanceMemberDemand) }
            if (!implementation) {
                renderSourceAdditionCompilerInput(inventory)?.let(::add)
                if (output == ProjectionOutput.ReferenceWithRecipe) {
                    // The overlay itself is compiled independently. Its shared typed
                    // entries must still be declared in the module's reference ABI.
                    modulePlatformAbiCalls?.let { collectSourceAdditionCallSites(model, inventory, it) }
                    // Business KLIBs cannot rely on implementation-only module helpers.
                    // Materialize executable overlays once alongside the portable recipe.
                    val root = NativeProjectionRecipe.BUSINESS_OVERLAYS_DIRECTORY
                    withModulePlatformAbiCalls(null, null).businessOverlays(model, inventory, names).forEach {
                        add(it.copy(relativePath = "$root/${it.relativePath}"))
                    }
                    add(KotlinProjectionFile("$root/${NativeProjectionRecipe.BUSINESS_OVERLAYS_MARKER}", "", ""))
                } else {
                    addAll(renderSourceAdditionFiles(model, inventory, modulePlatformAbiCalls ?: inlineOnlyModulePlatformAbiCallSupport()))
                    addAll(renderDispatcherQueueSynchronizationContextAdditions(names))
                }
            }
            if (registrations != null) {
                addAll(renderProjectionSupportAnchors(
                    supportOwnerIdentity, registrations.size, runtimeClassRegistration,
                    emptyReference = output == ProjectionOutput.ReferenceWithRecipe &&
                        registrations.size == 0 && runtimeClassRegistration == null,
                ))
            }
            addAll(closedGenerics.render(modulePlatformAbiCalls))
            addAll(renderEventProjectionHelpers(
                model,
                eventOwnerPlans = projected,
                allPlans = plans,
                instantiations = inputs.instantiations,
                eventProjectionHelperFilePrefix = eventProjectionHelperFilePrefix,
                supportOwnerIdentity = supportOwnerIdentity,
                semanticHelpers = semanticHelpers,
                nativeInstanceMemberDemand = nativeInstanceMemberDemand,
                nativeStaticMemberDemand = nativeStaticMemberDemand,
            ))
        }
    }

    internal fun collectModulePlatformAbiCalls(
        inputs: KotlinProjectionInputs,
        closedGenerics: KotlinClosedGenericProjections,
        modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport,
    ) {
        // Keep published helper selection independent of which compilation owns the overlay.
        collectSourceAdditionCallSites(
            model = inputs.model,
            inventory = inputs.inventory,
            modulePlatformAbiCalls = modulePlatformAbiCalls,
        )
        closedGenerics.collect(modulePlatformAbiCalls)
        // Static CCW holders and inbound functions contain no outbound call-site registration.
        // Their managed handlers and ABI annotations are emitted only in the final pass.
    }

    internal fun runtimeClassRegistration(owner: String?): MemberName {
        val suffix = winRTSupportOwnerIdentifierSuffix(owner)?.let { "_$it" }.orEmpty()
        return MemberName(SUPPORT_PACKAGE, "registerRuntimeClass$suffix")
    }

    internal fun FileSpec.Builder.addRuntimeClassRegistration(name: String) {
        val type = ClassName("kotlin.reflect", "KClass").parameterizedBy(STAR)
        fun signature(functionName: String) = FunSpec.builder(functionName)
            .addParameter("type", type)
            .addParameter("handle", WINRT_TYPE_HANDLE_CLASS_NAME)
            .addParameter("base", String::class)
            .addParameter("defaultInterface", type)
            .addParameter("interfaceName", String::class)
            .addParameter("signature", String::class)

        // Member resolution uses the compile classpath. Binaries built against the new
        // runtime keep that dependency, supplied by the matching toolkit version.
        addFunction(signature(name)
            .addModifiers(KModifier.INTERNAL)
            .addAnnotation(AnnotationSpec.builder(ClassName("kotlin", "OptIn"))
                .addMember("%T::class", ClassName(PROJECTIONS_CLASS_NAME.packageName, "InternalWinRTApi")).build())
            .addStatement("%T.registerGeneratedRuntimeClass(type, handle, base, defaultInterface, interfaceName, signature)", PROJECTIONS_CLASS_NAME)
            .build())
        // Older runtimes resolve the same source to this file-private extension.
        addFunction(signature("registerGeneratedRuntimeClass")
            .addModifiers(KModifier.PRIVATE)
            .receiver(PROJECTIONS_CLASS_NAME)
            .addAnnotation(AnnotationSpec.builder(Suppress::class)
                .addMember("%S, %S", "EXTENSION_SHADOWED_BY_MEMBER", "UNUSED_PARAMETER").build())
            .addStatement("registerCustomAbiTypeMapping(type, type, handle.projectedTypeName, true)")
            .addStatement("registerDefaultInterfaceTypeName(handle.projectedTypeName, interfaceName, signature)")
            .addStatement("registerDefaultInterfaceType(type, defaultInterface, handle.interfaceId)")
            .build())
    }

    private fun renderEventProjectionHelpers(
        model: WinRTMetadataModel,
        eventOwnerPlans: List<KotlinTypeProjectionPlan>,
        allPlans: List<KotlinTypeProjectionPlan>,
        instantiations: List<io.github.composefluent.winrt.metadata.WinRTGenericTypeInstantiationDescriptor>,
        eventProjectionHelperFilePrefix: String,
        supportOwnerIdentity: String?,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        nativeInstanceMemberDemand: NativeInstanceMemberDemand? = null,
        nativeStaticMemberDemand: Set<String>? = null,
    ): List<KotlinProjectionFile> {
        val ownerSuffix = winRTSupportOwnerIdentifierSuffix(supportOwnerIdentity)
        val eventSourceEntries = planner.eventSourceDescriptors(
            model = model,
            helpers = semanticHelpers,
            plans = eventOwnerPlans,
            instantiations = instantiations,
            closedGenericPlans = allPlans,
            nativeInstanceMemberDemand = nativeInstanceMemberDemand,
            nativeStaticMemberDemand = nativeStaticMemberDemand,
        )
            .map { descriptor -> descriptor.withSupportOwnerSuffix(ownerSuffix) }
        if (eventSourceEntries.isEmpty()) {
            return emptyList()
        }
        val plansByType = allPlans.associateBy { plan -> plan.type.qualifiedName }
        val eventTypes = KotlinProjectionAbiTypes(model.typesByQualifiedName, false, semanticHelpers)
        val eventInboundCallSites = eventSourceEntries
            .filter(WinRTEventHelperSubclassDescriptor::usesSharedEventHandlerSource)
            .distinctBy(WinRTEventHelperSubclassDescriptor::eventTypeName)
            .sortedBy(WinRTEventHelperSubclassDescriptor::eventTypeName)
            .mapNotNull { descriptor ->
                val invokeShape = concreteEventInvokeShape(descriptor, eventTypes) ?: return@mapNotNull null
                eventInboundCallSite(
                    descriptor = descriptor,
                    invokeShape = invokeShape,
                    supportOwnerIdentity = supportOwnerIdentity,
                )
            }
            .associateByTo(mutableMapOf(), EventInboundCallSite::eventTypeName)
        val typedBinding = ClassName("io.github.composefluent.winrt.runtime", "WinRTTypedEventHandlerBinding")
        val typedBindings = mutableMapOf<String, CodeBlock>()
        val helperTypes = buildList {
            eventSourceEntries
                .filterNot { it.usesSharedEventHandlerSource }
                .distinctBy(WinRTEventHelperSubclassDescriptor::sourceClassName)
                .forEach { descriptor ->
                    val rawEventType = descriptor.projectedEventTypeName.substringBefore('<')
                    val delegatePlan = plansByType[rawEventType] ?: return@forEach
                    val shape = concreteEventInvokeShape(descriptor, eventTypes) ?: return@forEach
                    if (!shape.isSupportedProjectedDelegateShape() || !shape.supportsEventSourceCallbackWrapping(plansByType)) return@forEach
                    val callSite = eventInboundCallSite(descriptor, shape, supportOwnerIdentity)
                    if (callSite != null) eventInboundCallSites[descriptor.eventTypeName] = callSite
                    val typed = callSite != null &&
                        winRTEventHandlerKindForTypeName(delegatePlan.type.qualifiedName) == WinRTEventHandlerKind.TypedEventHandler
                    if (typed) {
                        val handler = typeRenderer.eventType(descriptor.projectedEventTypeName)
                            as com.squareup.kotlinpoet.ParameterizedTypeName
                        typedBindings[descriptor.sourceClassName] = CodeBlock.of(
                            "%T<%T, %T>(%L, %M(::%L))", typedBinding, handler.typeArguments[0], handler.typeArguments[1],
                            eventDescriptor(descriptor, shape), WINRT_PROJECTION_INBOUND_ENTRY_POINT_FUNCTION_NAME,
                            requireNotNull(callSite).functionName,
                        )
                    } else {
                        add(eventSourceSubclassType(descriptor, delegatePlan, shape, supportOwnerIdentity, callSite))
                    }
                }
            val shards = mutableMapOf<String, TypeSpec.Builder>()
            for (descriptor in eventSourceEntries) {
                val name = eventSourceOwnerHelperName(descriptor.ownerTypeName, descriptor.eventTypeName, supportOwnerIdentity)
                val shard = shards.getOrPut(name) { TypeSpec.objectBuilder(name).addModifiers(KModifier.INTERNAL) }
                shard.addEventFactory(
                    descriptor, eventTypes, plansByType, eventInboundCallSites, typedBindings[descriptor.sourceClassName],
                )
            }
            shards.values.filter { it.funSpecs.isNotEmpty() }.forEach { add(it.build()) }
        }
        val helperTypeChunks = helperTypes.sortedBy { it.name }.chunked(eventProjectionHelperTypesPerFile)
        val inboundCallSiteChunks = eventInboundCallSites.values
            .sortedBy(EventInboundCallSite::functionName)
            .map(EventInboundCallSite::function)
            .chunked(eventProjectionHelperTypesPerFile)
        return (0 until maxOf(helperTypeChunks.size, inboundCallSiteChunks.size))
            .map { index ->
                val fileName = "${eventProjectionHelperFilePrefix}_${index.toString().padStart(3, '0')}"
                val fileSpec = supportFileSpec(fileName)
                    .apply {
                        inboundCallSiteChunks.getOrNull(index).orEmpty().forEach(::addFunction)
                        val types = helperTypeChunks.getOrNull(index).orEmpty()
                        types.forEach(::addType)
                    }
                    .build()
                supportFile("$fileName.kt", fileSpec)
            }
    }

    private fun WinRTEventHelperSubclassDescriptor.withSupportOwnerSuffix(
        ownerSuffix: String?,
    ): WinRTEventHelperSubclassDescriptor =
        if (ownerSuffix == null || usesSharedEventHandlerSource) this else copy(sourceClassName = "${sourceClassName}_$ownerSuffix")

    internal fun renderBusinessOverlayFiles(
        model: WinRTMetadataModel,
        context: WinRTMetadataProjectionContext,
        excludedSourceAdditionTypeNames: Set<String>,
        excludedProjectionTypeNames: Set<String>,
    ): List<KotlinProjectionFile> = businessOverlays(
        model, model.supportInventory(context, excludedSourceAdditionTypeNames),
        model.typesByQualifiedName.keys - excludedProjectionTypeNames,
    )

    internal fun renderProjectedInterfaceCcwFactories(
        entries: List<KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        supportOwnerIdentity: String?,
    ): List<KotlinProjectionFile> {
        if (entries.isEmpty()) return emptyList()
        // Interface CCWs are emitted before the module support files. Use the
        // same type definitions here as for event accessors and handler stubs.
        typeRenderer.projectionTypesByQualifiedName = entries.first().typesByQualifiedName
        val name = winRTProjectedInterfaceCcwFactoriesClassName(supportOwnerIdentity).simpleName
        val ordered = entries.sortedBy { it.type.qualifiedName }
        val split = ordered.size > 16
        fun render(fileName: String, plans: List<KotlinTypeProjectionPlan>, facade: Boolean): KotlinProjectionFile {
            val file = supportFileSpec(fileName)
                .addImport("io.github.composefluent.winrt.runtime", "abiLayout")
                .addImport("io.github.composefluent.winrt.runtime", "RawAddress")
            return renderCcwFile(file) {
                for (plan in plans) {
                    file.addType(projectedInterfaceCcwDefinitionHolder(
                        file, plan, semanticHelpers, supportOwnerIdentity, split,
                    ))
                }
                if (facade) {
                    file.addType(TypeSpec.objectBuilder(name)
                        .addModifiers(KModifier.INTERNAL)
                        .apply {
                            ordered.forEach { addFunction(projectedInterfaceCcwRegisterFunction(it, supportOwnerIdentity)) }
                        }.build())
                }
            }
        }
        if (!split) return listOf(render(name, ordered, facade = true))
        return listOf(render(name, emptyList(), facade = true)) + ordered.chunked(16).mapIndexed { index, chunk ->
            render("${name}_${index.toString().padStart(3, '0')}", chunk, facade = false)
        }
    }

    internal fun KotlinProjectionAbiSlotPlan.supportsDirectInboundArgument(
        shapeKind: WinRTDirectInboundShapeKind,
    ): Boolean = recipePlan.recipe.supportsDirectInboundStorage(shapeKind) &&
        (shapeKind != WinRTDirectInboundShapeKind.Projection ||
            typeRenderer.isDirectMetadataProjection(binding.typeBinding, recipePlan.recipe))

    private fun defaultValueExpression(binding: KotlinProjectionAbiTypeBinding): String =
        when (binding.kind) {
            KotlinProjectionAbiValueKind.Boolean -> "false"
            KotlinProjectionAbiValueKind.Int8 -> "0.toByte()"
            KotlinProjectionAbiValueKind.UInt8 -> "0.toUByte()"
            KotlinProjectionAbiValueKind.Int16 -> "0.toShort()"
            KotlinProjectionAbiValueKind.UInt16 -> "0.toUShort()"
            KotlinProjectionAbiValueKind.Char16 -> "'\\u0000'"
            KotlinProjectionAbiValueKind.Int32,
            KotlinProjectionAbiValueKind.Enum -> "0"
            KotlinProjectionAbiValueKind.UInt32 -> "0.toUInt()"
            KotlinProjectionAbiValueKind.Int64 -> "0L"
            KotlinProjectionAbiValueKind.UInt64 -> "0.toULong()"
            KotlinProjectionAbiValueKind.Float -> "0.0f"
            KotlinProjectionAbiValueKind.Double -> "0.0"
            KotlinProjectionAbiValueKind.String -> "\"\""
            else -> "null"
        }

    internal fun supportFile(fileName: String, contents: String): KotlinProjectionFile =
        KotlinProjectionFile(
            relativePath = "io/github/composefluent/winrt/projections/support/$fileName",
            packageName = SUPPORT_PACKAGE,
            contents = contents,
        )

    internal fun supportFile(fileName: String, fileSpec: FileSpec): KotlinProjectionFile =
        fileSpec.projectionFile("io/github/composefluent/winrt/projections/support/$fileName")

    internal fun authoringSupportFileSpec(fileName: String): FileSpec.Builder =
        supportFileSpec(fileName).addFileComment("KOTLIN_WINRT_BUSINESS_OVERLAY")

    internal fun supportFileSpec(fileName: String): FileSpec.Builder =
        FileSpec.builder(SUPPORT_PACKAGE, fileName)
            .addGeneratedProjectionSuppressions()
            .addFileComment("Deterministic generator handoff for reference %L writer parity.", fileName)

    internal fun dataClass(
        className: String,
        fields: List<Pair<String, TypeName>>,
    ): TypeSpec {
        val constructor = FunSpec.constructorBuilder()
        val type = TypeSpec.classBuilder(className)
            .addModifiers(KModifier.INTERNAL, KModifier.DATA)
        fields.forEach { (name, typeName) ->
            constructor.addParameter(name, typeName)
            type.addProperty(
                PropertySpec.builder(name, typeName)
                    .initializer(name)
                    .build(),
            )
        }
        return type.primaryConstructor(constructor.build()).build()
    }

    internal fun stringListProperty(name: String, values: List<String>): PropertySpec =
        PropertySpec.builder(name, stringListTypeName())
            .initializer(stringListCode(values))
            .build()

    private fun eventDescriptor(
        descriptor: WinRTEventHelperSubclassDescriptor,
        shape: KotlinProjectionDelegateInvokeShape,
    ) = CodeBlock.of(
        "%T(interfaceId = %T(%S), parameterKinds = %L, returnKind = %L)",
        WINRT_DELEGATE_DESCRIPTOR_CLASS_NAME, GUID_CLASS_NAME, (descriptor.interfaceId ?: shape.interfaceId).toString(),
        typeRenderer.delegateInvokeParameterKindsCode(shape.parameterBindings),
        typeRenderer.delegateInvokeReturnKindCode(shape.returnBinding),
    )

    private fun requiredEventArgs(
        descriptor: WinRTEventHelperSubclassDescriptor,
        shape: KotlinProjectionDelegateInvokeShape,
    ): Boolean {
        val name = descriptor.projectedEventTypeName
        return shape.parameterBindings.size == 2 &&
            ('<' !in name || name.isClosedEventHandler()) &&
            typeRenderer.isEventArgs(shape.parameterBindings[1].typeBinding.typeName)
    }

    private fun eventSourceSubclassType(
        descriptor: WinRTEventHelperSubclassDescriptor,
        delegatePlan: KotlinTypeProjectionPlan,
        invokeShape: KotlinProjectionDelegateInvokeShape,
        supportOwnerIdentity: String?,
        inboundCallSite: EventInboundCallSite?,
    ): TypeSpec {
        val delegateType = typeRenderer.eventType(descriptor.projectedEventTypeName)
        val requiredArgs = requiredEventArgs(descriptor, invokeShape)
        // concreteEventInvokeShape excluded open instantiations. Keep the ABI recipe on the
        // generated type so a dormant source does not initialize the descriptor.
        val marshaler = TypeSpec.objectBuilder("Marshaler")
            .addModifiers(KModifier.PRIVATE)
            .addProperty(
                PropertySpec.builder("descriptor", WINRT_DELEGATE_DESCRIPTOR_CLASS_NAME)
                    .initializer(eventDescriptor(descriptor, invokeShape))
                    .build(),
            )
            .build()
        return TypeSpec.classBuilder(descriptor.sourceClassName)
            .addModifiers(KModifier.INTERNAL)
            .addTypeVariables(eventSourceTypeVariables(descriptor))
            .superclass(ClassName("io.github.composefluent.winrt.runtime", "WinRTEventBinding").parameterizedBy(delegateType))
            .apply {
                if (inboundCallSite != null) addSuperclassConstructorParameter(
                    "%M(::%L)", WINRT_PROJECTION_INBOUND_ENTRY_POINT_FUNCTION_NAME, inboundCallSite.functionName,
                )
            }
            .addType(marshaler)
            .addFunction(
                FunSpec.builder("createMarshaler")
                    .addModifiers(KModifier.OVERRIDE)
                    .addParameter("handler", delegateType)
                    .returns(ClassName("io.github.composefluent.winrt.runtime", "WinRTDelegateHandle"))
                    .addCode(
                        if (inboundCallSite == null) eventSourceCreateMarshalerCode(invokeShape, supportOwnerIdentity, requiredArgs)
                        else CodeBlock.of(
                            "return %T.createEventSourceDelegate(Marshaler.descriptor, handler, abiEntryPoint)\n",
                            WINRT_DELEGATE_BRIDGE_CLASS_NAME,
                        ),
                    )
                    .build(),
            )
            .addFunction(
                FunSpec.builder("createEventSourceState")
                    .addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
                    .addParameter("eventIndex", Int::class)
                    .addModifiers(KModifier.OVERRIDE)
                    .returns(ClassName("io.github.composefluent.winrt.runtime", "EventSourceState").parameterizedBy(delegateType))
                    .addCode(eventSourceStateCode(delegatePlan, invokeShape, delegateType, inboundCallSite, requiredArgs))
                    .build(),
            )
            .build()
    }

    private fun eventSourceCreateMarshalerCode(
        invokeShape: KotlinProjectionDelegateInvokeShape,
        supportOwnerIdentity: String?,
        requiredArgs: Boolean,
    ): CodeBlock {
        val callbackArguments = CodeBlock.builder()
        invokeShape.parameterBindings.forEachIndexed { index, binding ->
            if (index > 0) {
                callbackArguments.add(", ")
            }
            val argument = binding.typeBinding
            val mapped = mappedTypeByAbiName(argument.typeName)
            val code = if (mapped != null && mapped.customObjectAbi == null &&
                mapped.callSiteAdapter?.outputUsesAsyncExpression != true &&
                !isSupportedCollectionReturn(argument)
            ) {
                CodeBlock.of("__args[%L] as %T", index, typeRenderer.resolveValueTypeName(argument))
            } else {
                typeRenderer.delegateCallbackArgumentCode(index, argument, supportOwnerIdentity)
            }
            callbackArguments.add(if (index == 1 && requiredArgs) requiredDelegateArgument(code) else code)
        }
        return CodeBlock.builder()
            .add("if (handler is io.github.composefluent.winrt.runtime.WinRTProjectedDelegate) {\n")
            .indent()
            .add("return io.github.composefluent.winrt.runtime.WinRTDelegateBridge.createProjectedDelegateHandle(handler)\n")
            .unindent()
            .add("}\n")
            .add("return io.github.composefluent.winrt.runtime.WinRTDelegateBridge.createDelegate(Marshaler.descriptor) { __args ->\n")
            .indent()
            .add("handler.invoke(%L)\n", callbackArguments.build())
            .unindent()
            .add("}\n")
            .build()
    }

    private fun eventSourceTypeVariables(descriptor: WinRTEventHelperSubclassDescriptor): List<TypeVariableName> =
        descriptor.genericArgumentTypeNames
            .filter { it.isEventSourceGenericTypeParameterName() }
            .distinct()
            .map { name -> TypeVariableName(name) }

    private fun eventSourceStateCode(
        delegatePlan: KotlinTypeProjectionPlan,
        invokeShape: KotlinProjectionDelegateInvokeShape,
        delegateType: TypeName,
        inboundCallSite: EventInboundCallSite?,
        requiredArgs: Boolean,
    ): CodeBlock {
        val lambdaParameterNames = invokeShape.parameterBindings.joinToString(", ") { it.name }
        val invokeArguments = lambdaParameterNames
        val lambdaParameterList = CodeBlock.builder().apply {
            invokeShape.parameterBindings.forEachIndexed { index, binding ->
                if (index > 0) add(", ")
                val type = inboundCallSite?.function?.parameters?.get(index + 1)?.type
                    ?: typeRenderer.resolveValueTypeName(binding.typeBinding)
                add("%N: %T", binding.name, if (index == 1 && requiredArgs) type.copy(nullable = false) else type)
            }
        }.build()
        val lambdaBody = eventSourceStateLambdaBody(invokeShape, invokeArguments)
        // A generated Unit SAM can dispatch directly from the state even when its ABI
        // uses the ordinary delegate marshaler. Only a prepared event host owns cleanup.
        val mapped = mappedTypeByAbiName(delegatePlan.type.qualifiedName) != null
        val useFunction = mapped || delegateType.toString().startsWith("kotlin.Function")
        val stateImplementsDelegate = if (inboundCallSite != null) {
            !mapped || winRTEventHandlerKindForTypeName(delegatePlan.type.qualifiedName) == WinRTEventHandlerKind.TypedEventHandler
        } else {
            !useFunction && invokeShape.returnBinding.kind == KotlinProjectionAbiValueKind.Unit &&
                invokeShape.parameterBindings.all { it.category == WinRTMetadataParameterCategory.In }
        }
        if (stateImplementsDelegate) {
            return CodeBlock.of(
                "return object : %T%L<%T>(%T(pointer.value), eventIndex), %T {\n" +
                    "    override fun createEventInvoke(): %T = this\n" +
                    "    override fun invoke(%L) {\n%L\n    }\n}\n",
                ClassName("io.github.composefluent.winrt.runtime", "EventSourceState"),
                if (inboundCallSite == null) "" else ".Callback",
                delegateType, RAW_ADDRESS_CLASS_NAME, delegateType, delegateType, lambdaParameterList, lambdaBody,
            )
        }
        val lambdaHeader = if (lambdaParameterNames.isBlank()) "" else "$lambdaParameterNames ->\n"
        val typedLambdaHeader = if (lambdaParameterNames.isBlank()) "" else CodeBlock.of("%L ->\n", lambdaParameterList)
        val lambdaCode = if (useFunction) {
            CodeBlock.of("{ %L%L\n}", lambdaHeader, lambdaBody)
        } else {
            CodeBlock.of("%T({ %L%L\n})", delegateType, typedLambdaHeader, lambdaBody)
        }
        return CodeBlock.of(
            "return object : %T<%T>(%T(pointer.value), eventIndex) {\n" +
                "    override fun createEventInvoke(): %T = %L\n" +
                "}\n",
            ClassName("io.github.composefluent.winrt.runtime", "EventSourceState"),
            delegateType,
            ClassName("io.github.composefluent.winrt.runtime", "RawAddress"),
            delegateType,
            lambdaCode,
        )
    }

    private fun eventSourceStateLambdaBody(
        invokeShape: KotlinProjectionDelegateInvokeShape,
        invokeArguments: String,
    ): CodeBlock =
        if (invokeShape.returnBinding.kind == KotlinProjectionAbiValueKind.Unit) {
            CodeBlock.of("forEachHandler { handler -> handler.invoke(%L) }", invokeArguments)
        } else {
            CodeBlock.of(
                "var __result = %L\nforEachHandler { handler -> __result = handler.invoke(%L) }\n__result",
                defaultValueExpression(invokeShape.returnBinding),
                invokeArguments,
            )
        }

    private fun eventInboundCallSite(
        descriptor: WinRTEventHelperSubclassDescriptor,
        invokeShape: KotlinProjectionDelegateInvokeShape,
        supportOwnerIdentity: String?,
    ): EventInboundCallSite? {
        if (invokeShape.returnBinding.kind != KotlinProjectionAbiValueKind.Unit ||
            invokeShape.parameterBindings.size != 2 ||
            invokeShape.parameterBindings.any { it.category != WinRTMetadataParameterCategory.In }
        ) {
            return null
        }
        val inboundParameters = typeRenderer.composeDirectInboundCallSiteParameters(
            invokeShape.parameterBindings.map { it.typeBinding },
        ) ?: return null
        val functionName = sharedEventHandlerInboundCallSiteFunctionName(
            eventType = descriptor.eventTypeName,
            supportOwnerIdentity = supportOwnerIdentity,
        )
        // Decode the borrowed pointer with its original nullable ABI recipe, then
        // reject null before invoking a potentially erased user callback.
        val args = CodeBlock.of("args")
        val argument = if (requiredEventArgs(descriptor, invokeShape)) requiredDelegateArgument(args) else args
        val parameterNames = listOf("sender", "args")
        val function = FunSpec.builder(functionName)
            .addModifiers(KModifier.INTERNAL)
            .addAnnotation(WINRT_PROJECTION_INBOUND_CALL_SITE_CLASS_NAME)
            .addParameter(
                "handler",
                typeRenderer.eventType(descriptor.projectedEventTypeName),
            )
            .apply {
                inboundParameters.zip(parameterNames).forEach { (parameter, name) ->
                    addParameter(
                        ParameterSpec.builder(name, parameter.projectedType)
                            .addAnnotation(
                                AnnotationSpec.builder(WINRT_PROJECTION_PARAMETER_CLASS_NAME)
                                    .addMember("abiType = %S", parameter.abiType)
                                    .build(),
                            )
                            .build(),
                    )
                }
            }
            .returns(UNIT)
            .addCode(
                "handler.invoke(sender, %L)\n" +
                    "TODO(%S)\n",
                argument,
                "Lowered while compiling the generated WinRT event CallSite",
            )
            .build()
        return EventInboundCallSite(
            eventTypeName = descriptor.eventTypeName,
            functionName = functionName,
            function = function,
        )
    }

    private fun TypeSpec.Builder.addEventFactory(
        descriptor: WinRTEventHelperSubclassDescriptor,
        eventTypes: KotlinProjectionAbiTypes,
        plansByType: Map<String, KotlinTypeProjectionPlan>,
        eventInboundCallSites: Map<String, EventInboundCallSite>,
        typedBinding: CodeBlock?,
    ) {
        val factoryName = eventSourceCreateFunctionName(descriptor.eventTypeName, descriptor.ownerTypeName)
        val bindingName = "binding_" + factoryName.removePrefix("createEvent_")
        val binding = if (descriptor.usesSharedEventHandlerSource) {
            sharedEventHandlerSource(descriptor, eventTypes, eventInboundCallSites[descriptor.eventTypeName]) ?: return
        } else {
            if (!canRenderEventSourceHelper(descriptor, eventTypes, plansByType)) return
            typedBinding ?: CodeBlock.of("%L()", eventSourceConstructorCode(descriptor))
        }
        addProperty(
            PropertySpec.builder(bindingName, ClassName("io.github.composefluent.winrt.runtime", "WinRTEventBinding").parameterizedBy(STAR))
                .addModifiers(KModifier.PRIVATE)
                .initializer(binding)
                .build(),
        )
        addFunction(
            FunSpec.builder(factoryName)
                .addParameter("objectReference", Any::class)
                .addParameter("vtableIndexForAddHandler", Int::class)
                .addParameter("xamlLifetime", Boolean::class)
                .returns(ClassName("io.github.composefluent.winrt.runtime", "WinRTEvent").parameterizedBy(STAR))
                .addCode("return %N.createEvent(objectReference, vtableIndexForAddHandler, xamlLifetime)\n", bindingName)
                .build(),
        )
    }

    internal fun canRenderEventSourceHelper(
        descriptor: WinRTEventHelperSubclassDescriptor,
        eventTypes: KotlinProjectionAbiTypes,
        plansByType: Map<String, KotlinTypeProjectionPlan>,
    ): Boolean {
        if (descriptor.usesSharedEventHandlerSource) {
            return eventTypes.sharedHandler(descriptor, descriptor.projectedEventTypeName) != null
        }
        val shape = concreteEventInvokeShape(descriptor, eventTypes) ?: return false
        return shape.isSupportedProjectedDelegateShape() && shape.supportsEventSourceCallbackWrapping(plansByType)
    }

    private fun KotlinProjectionAbiTypes.eventBinding(descriptor: WinRTEventHelperSubclassDescriptor, typeName: String) =
        classify(typeName, descriptor.ownerTypeName.substringBeforeLast('.', ""))

    private class SharedHandler(
        val binding: KotlinProjectionAbiTypeBinding,
        val argument: KotlinProjectionAbiTypeBinding,
        val interfaceId: CodeBlock,
    )

    private fun KotlinProjectionAbiTypes.sharedHandler(
        descriptor: WinRTEventHelperSubclassDescriptor,
        typeName: String,
    ): SharedHandler? {
        val binding = eventBinding(descriptor, typeName)
        val shape = binding.delegateInvokeShape ?: return null
        val argument = binding.typeArguments.singleOrNull() ?: shape.parameterBindings.getOrNull(1)?.typeBinding ?: return null
        val id = binding.verifiedClosedIid()?.literal()
            ?: typeRenderer.delegateIidFromArguments(binding, shape.interfaceId ?: return null)
            ?: return null
        return SharedHandler(binding, argument, id)
    }

    internal fun TypeSpec.Builder.sharedEventHandlerSource(
        descriptor: WinRTEventHelperSubclassDescriptor,
        eventTypes: KotlinProjectionAbiTypes,
        inboundCallSite: EventInboundCallSite?,
    ): CodeBlock? {
        val projected = eventTypes.sharedHandler(descriptor, descriptor.projectedEventTypeName) ?: return null
        // The ABI descriptor belongs to the declaration even when the callback type is redirected.
        val declared = if (descriptor.projectedEventTypeName == descriptor.eventTypeName) {
            projected
        } else {
            eventTypes.sharedHandler(descriptor, descriptor.eventTypeName)
        }
        var interfaceIdExpression = projected.interfaceId
        var delegateDescriptorPropertyName: String? = null
        if (declared != null && !declared.binding.containsOpenGenericShape()) {
            val suffix = eventSourceCreateFunctionName(descriptor.eventTypeName, descriptor.ownerTypeName)
                .removePrefix("createEvent_").uppercase()
            val iidName = "EVENT_HANDLER_IID_$suffix"
            addProperty(
                PropertySpec.builder(iidName, GUID_CLASS_NAME)
                    .addModifiers(KModifier.PRIVATE)
                    .initializer("%L", declared.interfaceId)
                    .build(),
            )
            interfaceIdExpression = CodeBlock.of("%L", iidName)
            delegateDescriptorPropertyName = "EVENT_HANDLER_DESCRIPTOR_$suffix"
            addProperty(
                PropertySpec.builder(delegateDescriptorPropertyName, WINRT_DELEGATE_DESCRIPTOR_CLASS_NAME)
                    .addModifiers(KModifier.PRIVATE)
                    .initializer(
                        "%T(interfaceId = %L, parameterKinds = listOf(%T.OBJECT, %L), returnKind = %T.UNIT)",
                        WINRT_DELEGATE_DESCRIPTOR_CLASS_NAME,
                        iidName,
                        WINRT_DELEGATE_VALUE_KIND_CLASS_NAME,
                        typeRenderer.delegateParameterKindCode(declared.argument),
                        WINRT_DELEGATE_VALUE_KIND_CLASS_NAME,
                    )
                    .build(),
            )
        }
        val argumentKind = typeRenderer.delegateParameterKindCode(projected.argument)
        val argumentType = typeRenderer.resolveValueTypeName(projected.argument).let {
            if (requiredEventArgs(descriptor, requireNotNull(projected.binding.delegateInvokeShape))) it.copy(nullable = false) else it
        }
        val metadata = delegateDescriptorPropertyName?.let { CodeBlock.of("%L", it) } ?: CodeBlock.of(
            "%T(interfaceId = %L, parameterKinds = listOf(%T.OBJECT, %L), returnKind = %T.UNIT)",
            WINRT_DELEGATE_DESCRIPTOR_CLASS_NAME, interfaceIdExpression, WINRT_DELEGATE_VALUE_KIND_CLASS_NAME,
            argumentKind, WINRT_DELEGATE_VALUE_KIND_CLASS_NAME,
        )
        return CodeBlock.builder()
            .add(
                "%T<%T>(argsKind = %L, delegateDescriptor = %L",
                ClassName("io.github.composefluent.winrt.runtime", "WinRTEventHandlerBinding"),
                argumentType, argumentKind, metadata,
            )
            .apply {
                inboundCallSite?.let { callSite ->
                    add(", abiEntryPoint = %M(::%L)", WINRT_PROJECTION_INBOUND_ENTRY_POINT_FUNCTION_NAME, callSite.functionName)
                }
            }
            .add(")")
            .build()
    }

    private fun eventSourceConstructorCode(descriptor: WinRTEventHelperSubclassDescriptor): CodeBlock {
        val genericArguments = eventSourceTypeVariables(descriptor)
        return if (genericArguments.isEmpty()) {
            CodeBlock.of("%L", descriptor.sourceClassName)
        } else {
            CodeBlock.of(
                "%L<%L>",
                descriptor.sourceClassName,
                genericArguments.joinToString(", ") { "Any?" },
            )
        }
    }

    private fun concreteEventInvokeShape(
        descriptor: WinRTEventHelperSubclassDescriptor,
        eventTypes: KotlinProjectionAbiTypes,
    ): KotlinProjectionDelegateInvokeShape? {
        val typeBinding = eventTypes.eventBinding(descriptor, descriptor.eventTypeName)
        if (typeBinding.containsOpenGenericShape()) return null
        return typeRenderer.outboundDelegateInvokeShape(typeBinding)
            ?.substituteDelegateTypeArguments(typeBinding.typeArguments)
    }

    private fun KotlinProjectionDelegateInvokeShape.substituteDelegateTypeArguments(
        typeArguments: List<KotlinProjectionAbiTypeBinding>,
    ): KotlinProjectionDelegateInvokeShape {
        if (typeArguments.isEmpty()) {
            return this
        }
        return copy(
            parameterBindings = parameterBindings.map { parameter ->
                parameter.copy(typeBinding = parameter.typeBinding.substituteGenericTypeArguments(typeArguments))
            },
            returnBinding = returnBinding.substituteGenericTypeArguments(typeArguments),
        )
    }

    private fun String.isEventSourceGenericTypeParameterName(): Boolean =
        WinRTTypeRef.fromDisplayName(this).normalized().kind in setOf(
            WinRTTypeRefKind.GenericTypeParameter,
            WinRTTypeRefKind.MethodTypeParameter,
        )

    private fun KotlinProjectionDelegateInvokeShape.supportsEventSourceCallbackWrapping(
        plansByType: Map<String, KotlinTypeProjectionPlan>,
    ): Boolean =
        parameterBindings.all { it.typeBinding.supportsEventSourceCallbackWrapping(plansByType) }

    private fun KotlinProjectionAbiTypeBinding.supportsEventSourceCallbackWrapping(
        plansByType: Map<String, KotlinTypeProjectionPlan>,
    ): Boolean {
        if (typeArguments.any { !it.supportsEventSourceCallbackWrapping(plansByType) }) {
            return false
        }
        return when {
            typeArguments.isEmpty() -> true
            kind !in setOf(KotlinProjectionAbiValueKind.ProjectedInterface, KotlinProjectionAbiValueKind.ProjectedRuntimeClass) -> true
            else -> hasClosedGenericProjectionHelper(plansByType)
        }
    }

    internal fun stringTypeName(): TypeName = String::class.asClassName()

    internal fun stringListTypeName(): TypeName =
        List::class.asClassName().parameterizedBy(stringTypeName())
}

internal data class EventInboundCallSite(
    val eventTypeName: String,
    val functionName: String,
    val function: FunSpec,
)

internal const val SUPPORT_PACKAGE = "io.github.composefluent.winrt.projections.support"
private const val PROJECTION_REGISTRAR_CHUNK_SIZE = 64
internal const val WINDOWS_FOUNDATION_ISTRINGABLE_TYPE_NAME = "Windows.Foundation.IStringable"
