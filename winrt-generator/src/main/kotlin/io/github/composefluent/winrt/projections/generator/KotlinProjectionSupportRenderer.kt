package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionSupportLayout
import io.github.composefluent.winrt.metadata.winRTEventHandlerKindForTypeName
import io.github.composefluent.winrt.metadata.WinRTEventHandlerKind
import io.github.composefluent.winrt.metadata.xamlComponentResourceDictionaryTypes
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTAbiMarshalerPlanDescriptor
import io.github.composefluent.winrt.metadata.WinRTAbiMarshalerSlotDescriptor
import io.github.composefluent.winrt.metadata.WinRTCustomMappedMemberOutputDescriptor
import io.github.composefluent.winrt.metadata.WinRTDirectInboundShapeDescriptor
import io.github.composefluent.winrt.metadata.WinRTDirectInboundShapeKind
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTEventHelperSubclassDescriptor
import io.github.composefluent.winrt.metadata.WinRTEventInvokeDescriptor
import io.github.composefluent.winrt.metadata.WinRTFactorySurfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTGuidSignatureDescriptor
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTInterfaceMemberSignatureSetDescriptor
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionInventory
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionInventoryBuilder
import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.metadata.WinRTModuleActivationAndAuthoringDescriptor
import io.github.composefluent.winrt.metadata.WinRTMethodVtableDescriptor
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespaceAddition
import io.github.composefluent.winrt.metadata.WinRTObjectReferenceSurfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTRequiredInterfaceAugmentationDescriptor
import io.github.composefluent.winrt.metadata.WinRTSignatureWriterDescriptor
import io.github.composefluent.winrt.metadata.WinRTTypeDeclarationDescriptor
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.WinRTTypeRefKind
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTMetadataValidationOptions
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.isWinRTObjectTypeName
import io.github.composefluent.winrt.metadata.requireValidForProjection
import io.github.composefluent.winrt.metadata.semanticHelpers
import io.github.composefluent.winrt.runtime.ComObjectReference
import io.github.composefluent.winrt.runtime.ComVtableInvoker
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.HResult
import io.github.composefluent.winrt.runtime.HString
import io.github.composefluent.winrt.runtime.IUnknownReference
import io.github.composefluent.winrt.runtime.IWinRTObject
import io.github.composefluent.winrt.runtime.Marshaler
import io.github.composefluent.winrt.runtime.PlatformAbi
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.RawAddress
import io.github.composefluent.winrt.runtime.NativeNestedStructFieldSpec
import io.github.composefluent.winrt.runtime.NativeScalarFieldSpec
import io.github.composefluent.winrt.runtime.NativeStructLayout
import io.github.composefluent.winrt.runtime.NativeStructScalarKind
import io.github.composefluent.winrt.runtime.WinRTBindableIterableProjection
import io.github.composefluent.winrt.runtime.WinRTBindableVectorProjection
import io.github.composefluent.winrt.runtime.WinRTBindableVectorViewProjection
import io.github.composefluent.winrt.runtime.WinRTCollectionInterfaceIds
import io.github.composefluent.winrt.runtime.WinRTDictionaryProjection
import io.github.composefluent.winrt.runtime.WinRTIterableProjection
import io.github.composefluent.winrt.runtime.WinRTListProjection
import io.github.composefluent.winrt.runtime.WinRTAsyncActionReference
import io.github.composefluent.winrt.runtime.WinRTAsyncActionWithProgressReference
import io.github.composefluent.winrt.runtime.WinRTAsyncActionWithProgressVftblSlots
import io.github.composefluent.winrt.runtime.WinRTAsyncOperationReference
import io.github.composefluent.winrt.runtime.WinRTAsyncOperationWithProgressReference
import io.github.composefluent.winrt.runtime.WinRTAsyncOperationWithProgressVftblSlots
import io.github.composefluent.winrt.runtime.WinRTAsyncOperationVftblSlots
import io.github.composefluent.winrt.runtime.WinRTReadOnlyDictionaryProjection
import io.github.composefluent.winrt.runtime.WinRTReadOnlyListProjection
import io.github.composefluent.winrt.runtime.WinRTReferenceArrayProjection
import io.github.composefluent.winrt.runtime.WinRTReferenceProjection
import io.github.composefluent.winrt.runtime.WinRTReferenceValueAdapter
import io.github.composefluent.winrt.runtime.WinRTPlatformApi
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import io.github.composefluent.winrt.runtime.WinRTTypeHandle
import io.github.composefluent.winrt.runtime.WinRTDelegateBridge
import io.github.composefluent.winrt.runtime.WinRTDelegateDescriptor
import io.github.composefluent.winrt.runtime.WinRTDelegateReference
import io.github.composefluent.winrt.runtime.WinRTDelegateValueKind
import io.github.composefluent.winrt.runtime.WinRTEvent
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ANY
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
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.OffsetDateTime
import kotlin.collections.AbstractList
import kotlin.collections.AbstractMap
import kotlin.LazyThreadSafetyMode
import kotlin.io.path.extension

class KotlinProjectionSupportRenderer private constructor(
    private val typeRenderer: KotlinProjectionRenderer,
) {
    constructor() : this(KotlinProjectionRenderer())

    private val supportTypeRenderer = KotlinProjectionRenderer(
        useInterfaceProjectionArtifacts = true,
    )
    private val planner = KotlinProjectionPlanner()
    private val eventProjectionHelperTypesPerFile: Int = 96

    internal fun withModulePlatformAbiCalls(
        calls: KotlinModulePlatformAbiCallSupport?,
        ownerIdentity: String?,
    ): KotlinProjectionSupportRenderer =
        KotlinProjectionSupportRenderer(typeRenderer.withModulePlatformAbiCalls(calls, ownerIdentity))
    private val AUTHORING_ABI_OPERATIONS = listOf(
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
    private val AUTHORING_CUSTOM_QI_NOT_HANDLED_INTERFACES = listOf(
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
    ): List<KotlinProjectionFile> = renderWithSemanticHelpers(
        model = model,
        plans = plans,
        context = context,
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
        excludedSourceAdditionTypeNames = excludedSourceAdditionTypeNames,
        modulePlatformAbiCalls = modulePlatformAbiCalls,
        semanticHelpers = model.semanticHelpers(),
    ).map(KotlinProjectionFile::withContents)

    internal fun renderWithSemanticHelpers(
        model: WinRTMetadataModel,
        plans: List<KotlinTypeProjectionPlan>,
        context: WinRTMetadataProjectionContext,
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
        excludedSourceAdditionTypeNames: Set<String>,
        modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport?,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        output: ProjectionOutput = ProjectionOutput.Sources,
        nativeInstanceMemberDemand: NativeInstanceMemberDemand? = null,
        nativeStaticMemberDemand: Set<String>? = null,
        runtimeClassRegistration: String? = null,
    ): List<KotlinProjectionFile> {
        val inventory = projectionInventory(model, context, excludedSourceAdditionTypeNames).let { inventory ->
            if (authoredRuntimeClassNames.isEmpty()) inventory else {
                // CsWinRT component authoring owns only the component's authored types.
                // The metadata model also contains referenced SDK runtime classes: they
                // still need their normal registrar and Native construction discovery.
                val authored = inventory.authoredMetadataTypeMappings.filter {
                    it.projectedTypeName in authoredRuntimeClassNames
                }
                inventory.copy(authoredMetadataTypeMappings = authored,
                    helperOutputs = inventory.helperOutputs.copy(
                        authoringMetadataTypeMappingHelperRequired = context.component && authored.isNotEmpty()))
            }
        }
        val projectionTypes = model.typesByQualifiedName
        typeRenderer.projectionTypesByQualifiedName = projectionTypes
        supportTypeRenderer.projectionTypesByQualifiedName = projectionTypes
        validateAuthoringMetadataProjectionPlans(inventory, plans)
        val authoringFiles = if (output == ProjectionOutput.NativeImplementation) emptyList() else listOfNotNull(
            renderAuthoringMetadataTypeMappingHelper(inventory, authoredRuntimeClassNames),
            renderAuthoringWrapperPlan(inventory, plans, authoredRuntimeClassNames),
            renderAuthoringAbiClassPlan(inventory, plans, semanticHelpers, authoredRuntimeClassNames),
            renderAuthoringWrappers(inventory, plans, authoredRuntimeClassNames),
            renderAuthoringAbiClasses(inventory, plans, semanticHelpers, authoredRuntimeClassNames),
            renderAuthoringCustomQueryInterfacePlan(inventory, plans, semanticHelpers, authoredRuntimeClassNames),
            renderAuthoringActivationFactoryPlan(inventory, plans, semanticHelpers, authoredRuntimeClassNames),
            renderAuthoringModuleActivationFactoryPlan(inventory, plans, semanticHelpers, authoringModuleActivationFactoryPlanClassName, authoredRuntimeClassNames),
            renderAuthoringServerActivationFactories(
                inventory,
                plans,
                semanticHelpers,
                authoringServerActivationFactoriesClassName,
                authoringModuleActivationFactoryPlanClassName,
                authoredRuntimeClassNames,
            ),
            renderAuthoringHostExports(
                inventory,
                plans,
                semanticHelpers,
                authoringHostExportsClassName,
                authoringServerActivationFactoriesClassName,
                authoredRuntimeClassNames,
                emitJvmAddressWrappers = emitJvmAuthoringHostExports,
            ),
            renderAuthoringCcwFactories(
                inventory,
                plans,
                semanticHelpers,
                authoredRuntimeClassNames,
                supportOwnerIdentity,
            ),
        )
        if (output == ProjectionOutput.Authoring) return authoringFiles
        val genericInstantiationWorklist = semanticHelpers.genericInstantiationWorklist(context)
        val registrations = if (emitProjectionRegistrar) {
            ProjectionRegistrationPlan(plans, inventory, excludedProjectionTypeNames, typeRenderer)
        } else null
        return buildList {
            addAll(authoringFiles)
            listOfNotNull(
                renderTypeShapeDescriptorCompilerInput(
                    plans.filterNot { plan -> plan.type.qualifiedName in excludedProjectionTypeNames },
                ),
                registrations?.compilerInput(),
                renderCompilerSupportManifest(
                    model,
                    plans,
                    registrations?.size ?: 0,
                    supportOwnerIdentity,
                ),
                renderWinUIXamlComponentResourceInput(model, plans),
                renderNamespaceAdditions(inventory, namespaceAdditionsClassName),
                renderSourceAdditionCompilerInput(inventory),
            ).forEach(::add)
            if (output != ProjectionOutput.NativeImplementation) {
                val names = plans.mapTo(hashSetOf()) { it.type.qualifiedName } - excludedProjectionTypeNames
                if (output == ProjectionOutput.ReferenceWithRecipe) {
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
                addAll(renderProjectionSupportAnchors(supportOwnerIdentity, registrations.size, runtimeClassRegistration))
            }
            addAll(
                renderClosedGenericProjectionHelpers(
                    planner = planner,
                    model = model,
                    plans = plans,
                    instantiations = genericInstantiationWorklist.pending,
                    modulePlatformAbiCalls = modulePlatformAbiCalls,
                    supportOwnerIdentity = supportOwnerIdentity,
                ),
            )
            addAll(renderEventProjectionHelpers(
                model,
                eventOwnerPlans = plans.filterNot { plan -> plan.type.qualifiedName in excludedProjectionTypeNames },
                allPlans = plans,
                instantiations = genericInstantiationWorklist.pending,
                eventProjectionHelperFilePrefix = eventProjectionHelperFilePrefix,
                supportOwnerIdentity = supportOwnerIdentity,
                semanticHelpers = semanticHelpers,
                nativeInstanceMemberDemand = nativeInstanceMemberDemand,
                nativeStaticMemberDemand = nativeStaticMemberDemand,
            ))
        }
    }

    internal fun collectModulePlatformAbiCalls(
        model: WinRTMetadataModel,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        plans: List<KotlinTypeProjectionPlan>,
        context: WinRTMetadataProjectionContext,
        excludedSourceAdditionTypeNames: Set<String>,
        modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport,
        supportOwnerIdentity: String?,
    ) {
        // Keep published helper selection independent of which compilation owns the overlay.
        collectSourceAdditionCallSites(
            model = model,
            inventory = projectionInventory(model, context, excludedSourceAdditionTypeNames),
            modulePlatformAbiCalls = modulePlatformAbiCalls,
        )
        collectClosedGenericProjectionHelpers(
            planner = planner,
            model = model,
            plans = plans,
            instantiations = semanticHelpers.genericInstantiationWorklist(context).pending,
            modulePlatformAbiCalls = modulePlatformAbiCalls,
            supportOwnerIdentity = supportOwnerIdentity,
        )
        // Static CCW holders and inbound functions contain no outbound call-site registration.
        // Their managed handlers and ABI annotations are emitted only in the final pass.
    }

    private fun collectSourceAdditionCallSites(
        model: WinRTMetadataModel,
        inventory: WinRTMetadataProjectionInventory,
        modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport,
    ) {
        val comInteropAdaptersByTypeName = inventory.namespaceAdditions
            .flatMap(WinRTNamespaceAddition::comInteropAdapters)
            .associateBy { adapter -> adapter.projectedTypeName }
        inventory.namespaceAdditions
            .flatMap(WinRTNamespaceAddition::generatedTypeNames)
            .distinct()
            .sorted()
            .forEach { typeName ->
                comInteropAdaptersByTypeName[typeName]
                    ?.let { adapter ->
                        KotlinComInteropSourceRenderer(typeRenderer, modulePlatformAbiCalls)
                            .collectCallSites(adapter, model)
                    }
                    ?: when (typeName) {
                        "winrt.interop.WindowNative", "winrt.interop.InitializeWithWindow" -> {
                            modulePlatformAbiCalls.observe(typeRenderer.composeTypedProjectionCallSite(
                                prepareWindowInteropCall(typeName), modulePlatformAbiCalls,
                            ))
                        }
                        else -> Unit
                    }
            }
    }

    private fun projectionInventory(
        model: WinRTMetadataModel,
        context: WinRTMetadataProjectionContext,
        excludedSourceAdditionTypeNames: Set<String>,
    ): WinRTMetadataProjectionInventory =
        WinRTMetadataProjectionInventoryBuilder.create(model, context)
            .build()
            .withoutSourceAdditions(excludedSourceAdditionTypeNames)

    internal fun runtimeClassRegistration(owner: String?): MemberName {
        val suffix = winRTSupportOwnerIdentifierSuffix(owner)?.let { "_$it" }.orEmpty()
        return MemberName(SUPPORT_PACKAGE, "registerRuntimeClass$suffix")
    }

    private fun renderProjectionSupportAnchors(
        supportOwnerIdentity: String?,
        registrationCount: Int,
        runtimeClassRegistration: String?,
    ): List<KotlinProjectionFile> {
        val projectionSupportAnchorShardCount = WinRTProjectionSupportLayout.anchorFileCount(registrationCount) - 1
        val baseFileName = winRTProjectionSupportAnchorFileName(supportOwnerIdentity)
        return (listOf(baseFileName) + (0 until projectionSupportAnchorShardCount).map { index ->
            "${baseFileName}_${index.toString().padStart(3, '0')}"
        }).map { fileName ->
            supportFile(
                "$fileName.kt",
                supportFileSpec(fileName)
                    .addFileComment("Owner-scoped compiler-plugin anchor for generated projection support initializers.")
                    .apply {
                        if (fileName == baseFileName) {
                            if (runtimeClassRegistration != null) addRuntimeClassRegistration(runtimeClassRegistration)
                            // A source declaration gives Native consumers a serialized KLIB symbol.
                            // Its intrinsic is lowered to the owning module's registration pass.
                            addFunction(
                                FunSpec.builder("${baseFileName}Initialize")
                                    .addAnnotation(PublishedApi::class)
                                    .addModifiers(KModifier.INTERNAL)
                                    .addStatement(
                                        "%T.ensureInitialized()",
                                        ClassName("io.github.composefluent.winrt.runtime", "WinRTProjectionSupportIntrinsic"),
                                    )
                                    .build(),
                            )
                        }
                    }
                    .build(),
            )
        }
    }

    private fun FileSpec.Builder.addRuntimeClassRegistration(name: String) {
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

    private fun renderDispatcherQueueSynchronizationContextAdditions(planNames: Set<String>): List<KotlinProjectionFile> =
        listOfNotNull(
            dispatcherQueueSynchronizationContextAddition(
                dispatcherQueueTypeName = "Microsoft.UI.Dispatching.DispatcherQueue",
                dispatcherQueueHandlerTypeName = "Microsoft.UI.Dispatching.DispatcherQueueHandler",
                planNames = planNames,
            ),
            dispatcherQueueSynchronizationContextAddition(
                dispatcherQueueTypeName = "Windows.System.DispatcherQueue",
                dispatcherQueueHandlerTypeName = "Windows.System.DispatcherQueueHandler",
                planNames = planNames,
            ),
        )

    private fun dispatcherQueueSynchronizationContextAddition(
        dispatcherQueueTypeName: String,
        dispatcherQueueHandlerTypeName: String,
        planNames: Set<String>,
    ): KotlinProjectionFile? {
        if (dispatcherQueueTypeName !in planNames || dispatcherQueueHandlerTypeName !in planNames) {
            return null
        }
        val dispatcherQueueType = projectionClassNameForQualifiedName(dispatcherQueueTypeName)
        val dispatcherQueueHandlerType = projectionClassNameForQualifiedName(dispatcherQueueHandlerTypeName)
        val packageName = dispatcherQueueType.packageName
        val contents = """
            package $packageName

            import io.github.composefluent.winrt.runtime.ExceptionHelpers
            import io.github.composefluent.winrt.runtime.WinRTProjectionLock
            import kotlin.coroutines.CoroutineContext
            import kotlinx.coroutines.CoroutineDispatcher
            import kotlinx.coroutines.Runnable

            /**
             * Projection-owned coroutine dispatcher corresponding to CsWinRT's
             * DispatcherQueueSynchronizationContext source addition.
             *
             * Kotlin/JVM uses CoroutineDispatcher instead of System.Threading.SynchronizationContext.
             * The dispatcher owns one WinRT handler delegate and drains posted coroutine blocks
             * through it, so repeated dispatches do not allocate a new WinRT delegate callback.
             */
            public class DispatcherQueueCoroutineDispatcher(
              private val dispatcherQueue: ${dispatcherQueueType.simpleName},
            ) : CoroutineDispatcher() {
              private val lock: WinRTProjectionLock = WinRTProjectionLock()
              private val pendingPosts: MutableList<() -> Unit> = mutableListOf()
              private var drainScheduled: Boolean = false
              private val drainHandler: ${dispatcherQueueHandlerType.simpleName} = ${dispatcherQueueHandlerType.simpleName} {
                drain()
              }

              override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (!post { block.run() }) {
                  ExceptionHelpers.reportUnhandledError(
                    IllegalStateException("DispatcherQueue.TryEnqueue returned false."),
                  )
                }
              }

              public fun post(action: () -> Unit): Boolean {
                val shouldSchedule = lock.withLock {
                  pendingPosts += action
                  if (drainScheduled) {
                    false
                  } else {
                    drainScheduled = true
                    true
                  }
                }
                if (!shouldSchedule) {
                  return true
                }
                if (dispatcherQueue.tryEnqueue(drainHandler)) {
                  return true
                }
                lock.withLock {
                  pendingPosts.remove(action)
                  if (pendingPosts.isEmpty()) {
                    drainScheduled = false
                  }
                }
                return false
              }

              public fun createCopy(): DispatcherQueueCoroutineDispatcher =
                DispatcherQueueCoroutineDispatcher(dispatcherQueue)

              private fun drain() {
                while (true) {
                  val action = lock.withLock {
                    if (pendingPosts.isEmpty()) {
                      drainScheduled = false
                      null
                    } else {
                      pendingPosts.removeAt(0)
                    }
                  } ?: return
                  try {
                    action()
                  } catch (error: Throwable) {
                    ExceptionHelpers.reportUnhandledError(error)
                  }
                }
              }
            }

            public fun ${dispatcherQueueType.simpleName}.asCoroutineDispatcher(): DispatcherQueueCoroutineDispatcher =
              DispatcherQueueCoroutineDispatcher(this)
        """.trimIndent() + "\n"
        return KotlinProjectionFile(
            relativePath = "${packageName.replace('.', '/')}/DispatcherQueueCoroutineDispatcher.kt",
            packageName = packageName,
            contents = contents,
        )
    }

    private fun renderWinUIXamlComponentResourceInput(
        model: WinRTMetadataModel,
        plans: List<KotlinTypeProjectionPlan>,
    ): KotlinProjectionFile? {
        val resourceDictionaryRuntimeClassNames = winUIXamlComponentResourceDictionaryRuntimeClassNames(model, plans)
        if (resourceDictionaryRuntimeClassNames.isEmpty()) {
            return null
        }
        return KotlinProjectionFile(
            relativePath = "kotlin-winrt-support/xaml-component-resources.tsv",
            packageName = "",
            contents = resourceDictionaryRuntimeClassNames.joinToString(
                separator = "\n",
                postfix = "\n",
                prefix = "runtimeClassName\n",
            ),
        )
    }

    private fun winUIXamlComponentResourceDictionaryRuntimeClassNames(
        model: WinRTMetadataModel,
        plans: List<KotlinTypeProjectionPlan>,
    ): List<String> {
        return model.xamlComponentResourceDictionaryTypes(plans.mapTo(mutableSetOf()) { it.type.qualifiedName })
    }

    private fun validateAuthoringMetadataProjectionPlans(
        inventory: WinRTMetadataProjectionInventory,
        plans: List<KotlinTypeProjectionPlan>,
    ) {
        if (!inventory.helperOutputs.authoringMetadataTypeMappingHelperRequired) {
            return
        }
        val plansByType = plans.associateBy { it.type.qualifiedName }
        inventory.authoredMetadataTypeMappings.forEach { mapping ->
            require(mapping.projectedTypeName in plansByType) {
                "Support renderer requires authored metadata type ${mapping.projectedTypeName} to have a projection plan before rendering authoring support files."
            }
        }
    }

    private fun renderTypeShapeDescriptorCompilerInput(plans: List<KotlinTypeProjectionPlan>): KotlinProjectionFile? {
        val rows = buildList {
            add("projectedTypeName\tkey\tvalue")
            plans.sortedBy { it.type.qualifiedName }.forEach { plan ->
                addTypeShapeDescriptorRows(plan)
            }
        }
        if (rows.size == 1) {
            return null
        }
        return KotlinProjectionFile(
            relativePath = "kotlin-winrt-support/type-shape-descriptors.tsv",
            packageName = "",
            contents = rows.joinToString(separator = "\n", postfix = "\n"),
        )
    }

    private fun MutableList<String>.addTypeShapeDescriptorRows(plan: KotlinTypeProjectionPlan) {
        val typeName = plan.type.qualifiedName
        fun row(key: String, value: String) {
            add(listOf(typeName, key, value).joinToString("\t"))
        }
        fun listRow(key: String, values: List<String>) {
            if (values.isNotEmpty()) {
                row(key, values.joinToString(TYPE_SHAPE_DESCRIPTOR_LIST_SEPARATOR))
            }
        }
        fun boolRow(key: String, value: Boolean) {
            row(key, value.toString())
        }
        // Preserve CsWinRT's internal exclusive interfaces without advertising
        // them as Kotlin declarations accessible from another projection module.
        row("PROJECTION_VISIBILITY", plan.visibility.name.lowercase())

        listRow(
            "PROJECTED_ATTRIBUTES",
            plan.projectedAttributes.map { attribute ->
                listOf(
                    attribute.projectedTypeName,
                    attribute.metadataTypeName,
                    "platform=${attribute.isPlatformAttribute}",
                    "args=${attribute.renderedArguments.joinToString(",")}",
                ).joinToString("|")
            },
        )
        val declaration = plan.typeDeclarationDescriptor
        boolRow("WRITES_ABI_DECLARATION", declaration.writesAbiDeclaration)
        boolRow("WRITES_WRAPPER_DECLARATION", declaration.writesWrapperDeclaration)
        boolRow("WRITES_HELPER_CLASS", declaration.writesHelperClass)
        plan.factorySurfaceDescriptor?.let { descriptor ->
            row("FACTORY_CACHE_NAME", descriptor.activationFactoryCacheName)
            listRow("FACTORY_STATIC_TARGETS", descriptor.staticMemberTargets)
            listRow("FACTORY_CONSTRUCTOR_TARGETS", descriptor.constructorFactories)
            listRow("FACTORY_COMPOSABLE_TARGETS", descriptor.composableFactories)
        }
        plan.objectReferenceSurfaceDescriptor?.let { descriptor ->
            listRow("OBJECT_REFERENCE_NAMES", descriptor.objectReferenceNames)
            listRow("OBJECT_REFERENCE_METADATA_NAMES", descriptor.exposedTypeMetadataNames)
            listRow(
                "OBJECT_REFERENCE_PLANS",
                descriptor.objectReferencePlans.map { referencePlan ->
                    listOf(
                        referencePlan.interfaceName,
                        "cache=${referencePlan.cacheName}",
                        "default=${referencePlan.isDefaultInterface}",
                        "skip=${referencePlan.skippedReason.orEmpty()}",
                        "inner=${referencePlan.usesInner}",
                        "defaultObjRef=${referencePlan.usesDefaultInterfaceObjRef}",
                        "hierarchy=${referencePlan.defaultInterfaceHierarchyIndex?.toString().orEmpty()}",
                        "defaultObjRefSlot=${referencePlan.defaultInterfaceObjRefVtableSlot?.toString().orEmpty()}",
                        "generic=${referencePlan.requiresGenericInstantiation}",
                    ).joinToString("|")
                },
            )
        }
        plan.guidSignatureDescriptor?.takeIf { it.guidText != null }?.let { descriptor ->
            row("GUID_SIGNATURE_FRAGMENT", descriptor.signatureFragment)
        }
        plan.interfaceMemberSignatureSetDescriptor?.let { descriptor ->
            listRow(
                "INTERFACE_METHOD_SIGNATURES",
                descriptor.methodSignatures.map { signature ->
                    "${signature.methodName}:${signature.returnTypeName}(${signature.parameterTypeNames.joinToString(",")})"
                },
            )
            listRow("INTERFACE_PROPERTY_NAMES", descriptor.propertyNames)
            listRow("INTERFACE_EVENT_NAMES", descriptor.eventNames)
        }
        plan.customMappedMemberOutputDescriptor?.let { descriptor ->
            listRow("CUSTOM_MAPPED_MEMBER_PLANS", descriptor.memberPlans)
            row("CUSTOM_MAPPED_MEMBER_CALL_MODE", descriptor.callMode)
            boolRow("CUSTOM_MAPPED_MEMBER_EXPLICIT", descriptor.emitsExplicitMembers)
            boolRow("CUSTOM_MAPPED_MEMBER_PRIVATE", descriptor.emitsPrivateMembers)
        }
        plan.requiredInterfaceAugmentationDescriptor?.let { descriptor ->
            listRow("REQUIRED_INTERFACE_NAMES", descriptor.requiredInterfaceNames)
            listRow("REQUIRED_EXPLICIT_FORWARD_MEMBERS", descriptor.explicitForwardMemberNames)
            listRow("REQUIRED_MAPPED_AUGMENTATION_MEMBERS", descriptor.mappedAugmentationMembers)
            listRow(
                "REQUIRED_MAPPED_HELPER_PLANS",
                descriptor.mappedHelperPlans.map { helperPlan -> helperPlan.toSupportPlanString() },
            )
        }
        plan.fastAbiClassDescriptor?.let { descriptor ->
            listRow(
                "FAST_ABI_INTERFACE_SLOTS",
                descriptor.interfaceSlots.map { slot ->
                    listOf(
                        slot.interfaceName,
                        "default=${slot.isDefault}",
                        "start=${slot.vtableStartIndex}",
                        "count=${slot.methodCount}",
                        "hierarchyOffset=${slot.hierarchyOffsetAfterDefault}",
                        "next=${slot.nextVtableStartIndex}",
                    ).joinToString("|")
                },
            )
            listRow(
                "FAST_ABI_PROPERTY_SLOTS",
                descriptor.propertySlots.map { slot ->
                    listOf(
                        slot.propertyName,
                        "start=${slot.vtableStartIndex}",
                        "get=${slot.getterVtableIndex ?: ""}",
                        "set=${slot.setterVtableIndex ?: ""}",
                    ).joinToString("|")
                },
            )
        }
        plan.moduleActivationAndAuthoringDescriptor?.let { module ->
            listRow("DEFERRED_AUTHORING_FACTORY_MEMBERS", module.factoryMemberNames)
            listRow("DEFERRED_MODULE_ACTIVATION_FACTORY_ENTRIES", module.moduleActivationFactoryEntries)
        }
    }

    private fun renderCompilerSupportManifest(
        model: WinRTMetadataModel,
        plans: List<KotlinTypeProjectionPlan>,
        registrarEntries: Int,
        supportOwnerIdentity: String?,
    ): KotlinProjectionFile? {
        val xamlComponentResourceEntries = winUIXamlComponentResourceDictionaryRuntimeClassNames(model, plans).size
        val rows = listOfNotNull(
            compilerSupportManifestRow(
                kind = "projection-registrar",
                className = WINRT_PROJECTION_SUPPORT_INTRINSIC_CLASS_NAME.canonicalName,
                sourceFile = "projection-registrar.tsv",
                entries = registrarEntries,
                owner = supportOwnerIdentity.orEmpty(),
            ),
            compilerSupportManifestRow(
                kind = "xaml-component-resource",
                className = "$SUPPORT_PACKAGE.WinUIXamlComponentResources",
                sourceFile = "xaml-component-resources.tsv",
                entries = xamlComponentResourceEntries,
                owner = supportOwnerIdentity.orEmpty(),
            ),
        )
        if (rows.isEmpty()) {
            return null
        }
        return KotlinProjectionFile(
            relativePath = "kotlin-winrt-support/compiler-support.tsv",
            packageName = "",
            contents = rows.joinToString(
                separator = "\n",
                postfix = "\n",
                prefix = "kind\tclassName\tsourceFile\tentries\towner\n",
            ),
        )
    }

    private fun compilerSupportManifestRow(
        kind: String,
        className: String,
        sourceFile: String,
        entries: Int,
        owner: String,
    ): String? =
        if (entries == 0) {
            null
        } else {
            listOf(kind, className, sourceFile, entries.toString(), owner).joinToString("\t")
        }

    private fun supportEntryClassName(
        baseName: String,
        ownerScopedContainerName: String,
        defaultContainerName: String,
    ): ClassName = ClassName(
        SUPPORT_PACKAGE,
        baseName + ownerScopedContainerName.removePrefix(defaultContainerName),
    )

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
        val typesByQualifiedName = model.typesByQualifiedName
        val eventInboundCallSites = eventSourceEntries
            .filter(WinRTEventHelperSubclassDescriptor::usesSharedEventHandlerSource)
            .distinctBy(WinRTEventHelperSubclassDescriptor::eventTypeName)
            .sortedBy(WinRTEventHelperSubclassDescriptor::eventTypeName)
            .mapNotNull { descriptor ->
                val invokeShape = concreteEventInvokeShape(descriptor, typesByQualifiedName) ?: return@mapNotNull null
                eventInboundCallSite(
                    descriptor = descriptor,
                    invokeShape = invokeShape,
                    supportOwnerIdentity = supportOwnerIdentity,
                )
            }
            .associateByTo(mutableMapOf(), EventInboundCallSite::eventTypeName)
        val helperTypes = buildList {
            eventSourceEntries
            .filterNot { it.usesSharedEventHandlerSource }
            .distinctBy(WinRTEventHelperSubclassDescriptor::sourceClassName)
            .forEach { descriptor ->
                val rawEventType = descriptor.projectedEventTypeName.substringBefore('<')
                val delegatePlan = plansByType[rawEventType] ?: return@forEach
                val invokeShape = concreteEventInvokeShape(descriptor, typesByQualifiedName) ?: return@forEach
                if (invokeShape.isSupportedProjectedDelegateShape() && invokeShape.supportsEventSourceCallbackWrapping(plansByType)) {
                    val callSite = eventInboundCallSite(descriptor, invokeShape, supportOwnerIdentity)
                    if (callSite != null) eventInboundCallSites[descriptor.eventTypeName] = callSite
                    add(eventSourceSubclassType(descriptor, delegatePlan, invokeShape, plansByType, supportOwnerIdentity, callSite))
                }
            }
            eventSourceEntries
            .groupBy { descriptor -> descriptor.ownerTypeName to descriptor.eventTypeName }
            .toSortedMap(compareBy({ it.first }, { it.second }))
            .values
            .forEach { ownerEntries ->
                eventSourceOwnerHelperType(
                    ownerEntries = ownerEntries,
                    typesByQualifiedName = typesByQualifiedName,
                    plansByType = plansByType,
                    supportOwnerIdentity = supportOwnerIdentity,
                    eventInboundCallSites = eventInboundCallSites,
                )?.let(::add)
            }
        }
        val helperTypeChunks = helperTypes
            .sortedBy { type -> type.name }
            .chunked(eventProjectionHelperTypesPerFile)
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
                        helperTypeChunks.getOrNull(index).orEmpty().forEach(::addType)
                    }
                    .build()
                supportFile("$fileName.kt", fileSpec)
            }
    }

    private fun WinRTEventHelperSubclassDescriptor.withSupportOwnerSuffix(
        ownerSuffix: String?,
    ): WinRTEventHelperSubclassDescriptor =
        if (ownerSuffix == null || usesSharedEventHandlerSource) this else copy(sourceClassName = "${sourceClassName}_$ownerSuffix")

    private fun renderAbiImplementationPlan(plans: List<KotlinTypeProjectionPlan>): KotlinProjectionFile? {
        val abiPlans = plans.filter { plan ->
            plan.typeDeclarationDescriptor.writesAbiDeclaration ||
                plan.typeDeclarationDescriptor.writesImplementationClass ||
                plan.requiredInterfaceAugmentationDescriptor != null
        }
        if (abiPlans.isEmpty()) {
            return null
        }
        val entryClass = ClassName(SUPPORT_PACKAGE, "AbiImplementationEntry")
        val sortedAbiPlans = abiPlans.sortedBy { it.type.qualifiedName }
        val chunkedAbiPlans = sortedAbiPlans.chunked(96)
        val objectBuilder = TypeSpec.objectBuilder("WinRTAbiImplementationPlan")
            .addModifiers(KModifier.INTERNAL)
            .addProperty(
                PropertySpec.builder("ENTRIES", List::class.asClassName().parameterizedBy(entryClass))
                    .addJvmFieldAnnotation()
                    .initializer(abiEntriesBuildListCode(chunkedAbiPlans.indices))
                    .build(),
            )
            .addProperty(
                PropertySpec.builder("ENTRIES_BY_TYPE_NAME", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                    .addJvmFieldAnnotation()
                    .initializer("ENTRIES.associateBy({ it.typeName })")
                    .build(),
            )
            .addFunction(
                FunSpec.builder("entryForType")
                    .addParameter("typeName", String::class)
                    .returns(entryClass.copy(nullable = true))
                    .addStatement("return ENTRIES_BY_TYPE_NAME[typeName]")
                    .build(),
            )
            .addFunction(
                FunSpec.builder("requiresAbi")
                    .addParameter("typeName", String::class)
                    .returns(Boolean::class)
                    .addStatement("return entryForType(typeName)?.writesAbi == true")
                    .build(),
            )
            .addFunction(
                FunSpec.builder("installAbiImplementations")
                    .addParameter("install", Function1::class.asClassName().parameterizedBy(entryClass, UNIT))
                    .addStatement("ENTRIES.forEach(install)")
                    .build(),
            )
            .addFunction(
                FunSpec.builder("requiredInterfaceNames")
                    .returns(Set::class.asClassName().parameterizedBy(stringTypeName()))
                    .addStatement("return ENTRIES.flatMap { it.requiredInterfaces }.toSet()")
                    .build(),
            )
        chunkedAbiPlans.forEachIndexed { index, chunk ->
            objectBuilder.addFunction(
                FunSpec.builder("entriesChunk$index")
                    .addModifiers(KModifier.PRIVATE)
                    .returns(List::class.asClassName().parameterizedBy(entryClass))
                    .addStatement("return %L", abiImplementationEntriesCode(chunk, entryClass))
                    .build(),
            )
        }
        val fileSpec = supportFileSpec("WinRTAbiImplementationPlan")
            .addType(
                dataClass(
                    className = "AbiImplementationEntry",
                    fields = listOf(
                        "typeName" to stringTypeName(),
                        "writesAbi" to Boolean::class.asClassName(),
                        "writesImplementationClass" to Boolean::class.asClassName(),
                        "vtableSlots" to stringListTypeName(),
                        "requiredInterfaces" to stringListTypeName(),
                        "explicitForwards" to stringListTypeName(),
                        "requiredMappedHelpers" to stringListTypeName(),
                    ),
                ),
            )
            .addType(objectBuilder.build())
            .build()
        return supportFile("WinRTAbiImplementationPlan.kt", fileSpec)
    }

    private fun renderTypeShapeWriterPlan(
        inventory: WinRTMetadataProjectionInventory,
        plans: List<KotlinTypeProjectionPlan>,
    ): KotlinProjectionFile? {
        if (plans.isEmpty()) {
            return null
        }
        val entryClass = ClassName(SUPPORT_PACKAGE, "TypeShapeEntry")
        val fileSpec = supportFileSpec("WinRTTypeShapeWriterPlan")
            .addType(
                dataClass(
                    className = "TypeShapeEntry",
                    fields = listOf(
                        "typeName" to stringTypeName(),
                        "kind" to stringTypeName(),
                        "mappedMembers" to stringListTypeName(),
                        "mappedCallMode" to stringTypeName(),
                        "mappedExplicit" to Boolean::class.asClassName(),
                        "mappedPrivate" to Boolean::class.asClassName(),
                        "deferredAuthoringFactoryMembers" to stringListTypeName(),
                        "deferredModuleActivationEntries" to stringListTypeName(),
                    ),
                ),
            )
            .addType(
                TypeSpec.objectBuilder("WinRTTypeShapeWriterPlan")
                    .addModifiers(KModifier.INTERNAL)
                    .addProperty(stringListProperty("HELPER_OUTPUTS", inventory.helperOutputs.requiredHelperFileNames))
                    .addProperty(stringListProperty("BASE_TYPE_MAPPINGS", inventory.baseTypeMappings.map { "${it.typeName}->${it.baseTypeName}" }))
                    .addProperty(stringListProperty("AUTHORING_METADATA_MAPPINGS", inventory.authoredMetadataTypeMappings.map { "${it.projectedTypeName}->${it.metadataTypeName}" }))
                    .addProperty(
                        PropertySpec.builder("TYPES", List::class.asClassName().parameterizedBy(entryClass))
                            .addJvmFieldAnnotation()
                            .initializer(typeShapeEntriesCode(plans.sortedBy { it.type.qualifiedName }, entryClass))
                            .build(),
                    )
                    .addProperty(
                        PropertySpec.builder("TYPES_BY_NAME", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                            .addJvmFieldAnnotation()
                            .initializer("TYPES.associateBy({ it.typeName })")
                            .build(),
                    )
                    .addProperty(
                        PropertySpec.builder("BASE_TYPE_MAPPING_TABLE", Map::class.asClassName().parameterizedBy(stringTypeName(), stringTypeName()))
                            .addJvmFieldAnnotation()
                            .initializer("BASE_TYPE_MAPPINGS.toArrowMap()")
                            .build(),
                    )
                    .addProperty(
                        PropertySpec.builder("AUTHORING_METADATA_MAPPING_TABLE", Map::class.asClassName().parameterizedBy(stringTypeName(), stringTypeName()))
                            .addJvmFieldAnnotation()
                            .initializer("AUTHORING_METADATA_MAPPINGS.toArrowMap()")
                            .build(),
                    )
                    .addFunctions(typeShapePlanFunctions(entryClass))
                    .build(),
            )
            .build()
        return supportFile("WinRTTypeShapeWriterPlan.kt", fileSpec)
    }

    private fun renderAuthoringMetadataTypeMappingHelper(
        inventory: WinRTMetadataProjectionInventory,
        authoredRuntimeClassNames: Set<String>,
    ): KotlinProjectionFile? {
        if (!inventory.helperOutputs.authoringMetadataTypeMappingHelperRequired) {
            return null
        }
        val authoredTypeNames = authoringEntryTypeNames(inventory, authoredRuntimeClassNames)
        val fileSpec = authoringSupportFileSpec("AuthoringMetadataTypeMappingHelper")
            .addImport("io.github.composefluent.winrt.runtime", "ComWrappersSupport")
            .addType(
                TypeSpec.objectBuilder("AuthoringMetadataTypeMappingHelper")
                    .addModifiers(KModifier.INTERNAL)
                    .addProperty(
                        stringListProperty(
                            "AUTHORING_METADATA_MAPPINGS",
                            inventory.authoredMetadataTypeMappings
                                .filter { it.projectedTypeName in authoredTypeNames }
                                .map { "${it.projectedTypeName}->${it.metadataTypeName}" },
                        ),
                    )
                    .addProperty(
                        PropertySpec.builder("AUTHORING_METADATA_MAPPING_TABLE", Map::class.asClassName().parameterizedBy(stringTypeName(), stringTypeName()))
                            .addModifiers(KModifier.PRIVATE)
                            .initializer("AUTHORING_METADATA_MAPPINGS.toArrowMap()")
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("initialize")
                            .addCode(
                                CodeBlock.of(
                                    "if (AUTHORING_METADATA_MAPPING_TABLE.isNotEmpty()) {\n⇥ComWrappersSupport.registerAuthoringMetadataTypeMappings(AUTHORING_METADATA_MAPPING_TABLE)\n⇤}\n",
                                ),
                            )
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("getMetadataTypeMapping")
                            .addParameter("projectedTypeName", String::class)
                            .returns(String::class.asClassName().copy(nullable = true))
                            .addStatement("return AUTHORING_METADATA_MAPPING_TABLE[projectedTypeName]")
                            .build(),
                    )
                    .addFunction(toArrowMapFunction())
                    .build(),
            )
            .build()
        return supportFile("AuthoringMetadataTypeMappingHelper.kt", fileSpec)
    }

    private fun renderAuthoringWrapperPlan(
        inventory: WinRTMetadataProjectionInventory,
        plans: List<KotlinTypeProjectionPlan>,
        authoredRuntimeClassNames: Set<String>,
    ): KotlinProjectionFile? {
        if (!inventory.helperOutputs.authoringMetadataTypeMappingHelperRequired) {
            return null
        }
        val authoredTypeNames = authoringEntryTypeNames(inventory, authoredRuntimeClassNames)
        val mappingsByProjectedName = inventory.authoredMetadataTypeMappings
            .filter { it.projectedTypeName in authoredTypeNames }
            .associateBy { it.projectedTypeName }
        val entries = plans.mapNotNull { plan ->
            val mapping = mappingsByProjectedName[plan.type.qualifiedName] ?: return@mapNotNull null
            plan to mapping
        }
        if (entries.isEmpty()) {
            return null
        }
        val entryClass = ClassName(SUPPORT_PACKAGE, "AuthoringWrapperEntry")
        val objectBuilder = TypeSpec.objectBuilder("WinRTAuthoringWrapperPlan")
            .addModifiers(KModifier.INTERNAL)
            .addProperty(
                PropertySpec.builder("WRAPPERS", List::class.asClassName().parameterizedBy(entryClass))
                    .addJvmFieldAnnotation()
                    .initializer(authoringWrapperEntriesCode(entries, entryClass))
                    .build(),
            )
            .addProperty(
                PropertySpec.builder("WRAPPERS_BY_PROJECTED_TYPE", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                    .addJvmFieldAnnotation()
                    .initializer("WRAPPERS.associateBy({ it.projectedTypeName })")
                    .build(),
            )
            .addFunction(
                FunSpec.builder("wrapperForProjectedType")
                    .addParameter("projectedTypeName", String::class)
                    .returns(entryClass.copy(nullable = true))
                    .addStatement("return WRAPPERS_BY_PROJECTED_TYPE[projectedTypeName]")
                    .build(),
            )
        val fileSpec = authoringSupportFileSpec("WinRTAuthoringWrapperPlan")
            .addType(
                dataClass(
                    className = "AuthoringWrapperEntry",
                    fields = listOf(
                        "projectedTypeName" to stringTypeName(),
                        "metadataTypeName" to stringTypeName(),
                        "kind" to stringTypeName(),
                        "defaultInterfaceName" to stringTypeName().copy(nullable = true),
                        "implementedInterfaceNames" to stringListTypeName(),
                        "factoryMemberNames" to stringListTypeName(),
                        "composableBaseTypeName" to stringTypeName().copy(nullable = true),
                    ),
                ),
            )
            .addType(objectBuilder.build())
            .build()
        return supportFile("WinRTAuthoringWrapperPlan.kt", fileSpec)
    }

    private fun authoringEntryTypeNames(
        inventory: WinRTMetadataProjectionInventory,
        authoredRuntimeClassNames: Set<String>,
    ): Set<String> {
        val metadataTypeNames = inventory.authoredMetadataTypeMappings.mapTo(mutableSetOf()) { it.projectedTypeName }
        return authoredRuntimeClassNames
            .takeIf(Set<String>::isNotEmpty)
            ?.intersect(metadataTypeNames)
            ?: metadataTypeNames
    }

    private fun renderAuthoringAbiClassPlan(
        inventory: WinRTMetadataProjectionInventory,
        plans: List<KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        authoredRuntimeClassNames: Set<String>,
    ): KotlinProjectionFile? {
        if (!inventory.helperOutputs.authoringMetadataTypeMappingHelperRequired) {
            return null
        }
        val authoredTypeNames = authoringEntryTypeNames(inventory, authoredRuntimeClassNames)
        val entries = plans
            .filter { it.type.kind == WinRTTypeKind.RuntimeClass && !semanticHelpers.isStatic(it.type) }
            .filter { plan -> plan.type.qualifiedName in authoredTypeNames }
        if (entries.isEmpty()) {
            return null
        }
        val entryClass = ClassName(SUPPORT_PACKAGE, "AuthoringAbiClassEntry")
        val fileSpec = authoringSupportFileSpec("WinRTAuthoringAbiClassPlan")
            .addType(
                dataClass(
                    className = "AuthoringAbiClassEntry",
                    fields = listOf(
                        "projectedTypeName" to stringTypeName(),
                        "abiTypeName" to stringTypeName(),
                        "ccwTypeName" to stringTypeName(),
                        "defaultInterfaceName" to stringTypeName().copy(nullable = true),
                        "defaultInterfaceIsExclusiveTo" to Boolean::class.asClassName(),
                        "marshalerFamily" to stringTypeName(),
                        "operations" to stringListTypeName(),
                    ),
                ),
            )
            .addType(
                TypeSpec.objectBuilder("WinRTAuthoringAbiClassPlan")
                    .addModifiers(KModifier.INTERNAL)
                    .addProperty(
                        PropertySpec.builder("ABI_OPERATIONS", stringListTypeName())
                            .addJvmFieldAnnotation()
                            .initializer(stringListCode(AUTHORING_ABI_OPERATIONS))
                            .build(),
                    )
                    .addProperty(
                        PropertySpec.builder("CLASSES", List::class.asClassName().parameterizedBy(entryClass))
                            .addJvmFieldAnnotation()
                            .initializer(authoringAbiClassEntriesCode(entries, semanticHelpers, entryClass))
                            .build(),
                    )
                    .addProperty(
                        PropertySpec.builder("CLASSES_BY_PROJECTED_TYPE", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                            .addJvmFieldAnnotation()
                            .initializer("CLASSES.associateBy({ it.projectedTypeName })")
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("abiClassForProjectedType")
                            .addParameter("projectedTypeName", String::class)
                            .returns(entryClass.copy(nullable = true))
                            .addStatement("return CLASSES_BY_PROJECTED_TYPE[projectedTypeName]")
                            .build(),
                    )
                    .build(),
            )
            .build()
        return supportFile("WinRTAuthoringAbiClassPlan.kt", fileSpec)
    }

    private fun renderAuthoringWrappers(
        inventory: WinRTMetadataProjectionInventory,
        plans: List<KotlinTypeProjectionPlan>,
        authoredRuntimeClassNames: Set<String>,
    ): KotlinProjectionFile? {
        if (!inventory.helperOutputs.authoringMetadataTypeMappingHelperRequired) {
            return null
        }
        val authoredTypeNames = authoringEntryTypeNames(inventory, authoredRuntimeClassNames)
        val entries = plans
            .filter { it.type.kind == WinRTTypeKind.RuntimeClass && it.type.qualifiedName in authoredTypeNames }
            .filterNot { KotlinProjectionSpecializationKind.StaticClass in it.specializationKinds }
        if (entries.isEmpty()) {
            return null
        }
        val fileBuilder = authoringSupportFileSpec("WinRTAuthoringWrappers")
        entries.sortedBy { it.type.qualifiedName }.forEach { plan ->
            fileBuilder.addType(authoringWrapperObject(plan))
        }
        fileBuilder.addType(
            TypeSpec.objectBuilder("WinRTAuthoringWrappers")
                .addModifiers(KModifier.INTERNAL)
                .addFunction(authoringWrapperLookupFunction(entries))
                .build(),
        )
        return supportFile("WinRTAuthoringWrappers.kt", fileBuilder.build())
    }

    private fun renderAuthoringAbiClasses(
        inventory: WinRTMetadataProjectionInventory,
        plans: List<KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        authoredRuntimeClassNames: Set<String>,
    ): KotlinProjectionFile? {
        if (!inventory.helperOutputs.authoringMetadataTypeMappingHelperRequired) {
            return null
        }
        val authoredTypeNames = authoringEntryTypeNames(inventory, authoredRuntimeClassNames)
        val entries = plans
            .filter { it.type.kind == WinRTTypeKind.RuntimeClass && it.type.qualifiedName in authoredTypeNames }
            .filterNot { semanticHelpers.isStatic(it.type) }
        if (entries.isEmpty()) {
            return null
        }
        val fileBuilder = authoringSupportFileSpec("WinRTAuthoringAbiClasses")
        entries.sortedBy { it.type.qualifiedName }.forEach { plan ->
            fileBuilder.addType(authoringAbiClassObject(plan))
        }
        fileBuilder.addType(
            TypeSpec.objectBuilder("WinRTAuthoringAbiClasses")
                .addModifiers(KModifier.INTERNAL)
                .addFunction(authoringAbiClassFromAbiLookupFunction(entries))
                .build(),
        )
        return supportFile("WinRTAuthoringAbiClasses.kt", fileBuilder.build())
    }

    private fun renderAuthoringCustomQueryInterfacePlan(
        inventory: WinRTMetadataProjectionInventory,
        plans: List<KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        authoredRuntimeClassNames: Set<String>,
    ): KotlinProjectionFile? {
        if (!inventory.helperOutputs.authoringMetadataTypeMappingHelperRequired) {
            return null
        }
        val authoredTypeNames = authoringEntryTypeNames(inventory, authoredRuntimeClassNames)
        val entries = plans
            .filter { it.type.kind == WinRTTypeKind.RuntimeClass && it.type.qualifiedName in authoredTypeNames }
            .filterNot { semanticHelpers.isStatic(it.type) }
        if (entries.isEmpty()) {
            return null
        }
        val entryClass = ClassName(SUPPORT_PACKAGE, "AuthoringCustomQueryInterfaceEntry")
        val fileSpec = authoringSupportFileSpec("WinRTAuthoringCustomQueryInterfacePlan")
            .addType(
                dataClass(
                    className = "AuthoringCustomQueryInterfaceEntry",
                    fields = listOf(
                        "projectedTypeName" to stringTypeName(),
                        "visibility" to stringTypeName(),
                        "overridableModifier" to stringTypeName(),
                        "overridableInterfaceNames" to stringListTypeName(),
                        "delegatesToBase" to Boolean::class.asClassName(),
                        "notHandledInterfaceNames" to stringListTypeName(),
                        "forwardTarget" to stringTypeName(),
                    ),
                ),
            )
            .addType(
                TypeSpec.objectBuilder("WinRTAuthoringCustomQueryInterfacePlan")
                    .addModifiers(KModifier.INTERNAL)
                    .addProperty(
                        PropertySpec.builder("NOT_HANDLED_INTERFACE_NAMES", stringListTypeName())
                            .addJvmFieldAnnotation()
                            .initializer(stringListCode(AUTHORING_CUSTOM_QI_NOT_HANDLED_INTERFACES))
                            .build(),
                    )
                    .addProperty(
                        PropertySpec.builder("ENTRIES", List::class.asClassName().parameterizedBy(entryClass))
                            .addJvmFieldAnnotation()
                            .initializer(authoringCustomQiEntriesCode(entries, semanticHelpers, entryClass))
                            .build(),
                    )
                    .addProperty(
                        PropertySpec.builder("ENTRIES_BY_PROJECTED_TYPE", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                            .addJvmFieldAnnotation()
                            .initializer("ENTRIES.associateBy({ it.projectedTypeName })")
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("customQueryInterfaceForProjectedType")
                            .addParameter("projectedTypeName", String::class)
                            .returns(entryClass.copy(nullable = true))
                            .addStatement("return ENTRIES_BY_PROJECTED_TYPE[projectedTypeName]")
                            .build(),
                    )
                    .build(),
            )
            .build()
        return supportFile("WinRTAuthoringCustomQueryInterfacePlan.kt", fileSpec)
    }

    private fun renderAuthoringActivationFactoryPlan(
        inventory: WinRTMetadataProjectionInventory,
        plans: List<KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        authoredRuntimeClassNames: Set<String>,
    ): KotlinProjectionFile? {
        if (!inventory.helperOutputs.authoringMetadataTypeMappingHelperRequired) {
            return null
        }
        val authoredTypeNames = authoringEntryTypeNames(inventory, authoredRuntimeClassNames)
        val entries = plans
            .filter { it.type.kind == WinRTTypeKind.RuntimeClass && it.type.qualifiedName in authoredTypeNames }
            .filterNot { semanticHelpers.isStatic(it.type) }
        if (entries.isEmpty()) {
            return null
        }
        val entryClass = ClassName(SUPPORT_PACKAGE, "AuthoringActivationFactoryEntry")
        val fileSpec = authoringSupportFileSpec("WinRTAuthoringActivationFactoryPlan")
            .addType(
                dataClass(
                    className = "AuthoringActivationFactoryEntry",
                    fields = listOf(
                        "projectedTypeName" to stringTypeName(),
                        "serverFactoryTypeName" to stringTypeName(),
                        "isActivatable" to Boolean::class.asClassName(),
                        "implementsIActivationFactory" to Boolean::class.asClassName(),
                        "factoryInterfaceNames" to stringListTypeName(),
                        "activatableFactoryInterfaceNames" to stringListTypeName(),
                        "staticFactoryInterfaceNames" to stringListTypeName(),
                        "activatableFactoryMemberNames" to stringListTypeName(),
                        "staticFactoryMemberNames" to stringListTypeName(),
                        "composableFactoryMemberNames" to stringListTypeName(),
                        "makeMethod" to stringTypeName(),
                        "activateInstanceBehavior" to stringTypeName(),
                        "runClassConstructorTypeName" to stringTypeName(),
                    ),
                ),
            )
            .addType(
                TypeSpec.objectBuilder("WinRTAuthoringActivationFactoryPlan")
                    .addModifiers(KModifier.INTERNAL)
                    .addProperty(
                        PropertySpec.builder("FACTORIES", List::class.asClassName().parameterizedBy(entryClass))
                            .addJvmFieldAnnotation()
                            .initializer(authoringActivationFactoryEntriesCode(entries, semanticHelpers, entryClass))
                            .build(),
                    )
                    .addProperty(
                        PropertySpec.builder("FACTORIES_BY_PROJECTED_TYPE", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                            .addJvmFieldAnnotation()
                            .initializer("FACTORIES.associateBy({ it.projectedTypeName })")
                            .build(),
                    )
                    .addProperty(
                        PropertySpec.builder("FACTORIES_BY_SERVER_TYPE", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                            .addJvmFieldAnnotation()
                            .initializer("FACTORIES.associateBy({ it.serverFactoryTypeName })")
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("factoryForProjectedType")
                            .addParameter("projectedTypeName", String::class)
                            .returns(entryClass.copy(nullable = true))
                            .addStatement("return FACTORIES_BY_PROJECTED_TYPE[projectedTypeName]")
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("factoryForServerType")
                            .addParameter("serverFactoryTypeName", String::class)
                            .returns(entryClass.copy(nullable = true))
                            .addStatement("return FACTORIES_BY_SERVER_TYPE[serverFactoryTypeName]")
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("installActivationFactories")
                            .addParameter("install", Function1::class.asClassName().parameterizedBy(entryClass, UNIT))
                            .addStatement("FACTORIES.forEach(install)")
                            .build(),
                    )
                    .build(),
            )
            .build()
        return supportFile("WinRTAuthoringActivationFactoryPlan.kt", fileSpec)
    }

    private fun renderNamespaceAdditions(
        inventory: WinRTMetadataProjectionInventory,
        namespaceAdditionsClassName: ClassName,
    ): KotlinProjectionFile? {
        if (inventory.namespaceAdditions.isEmpty()) {
            return null
        }
        val entryClass = supportEntryClassName(
            baseName = "NamespaceAdditionEntry",
            ownerScopedContainerName = namespaceAdditionsClassName.simpleName,
            defaultContainerName = WINRT_NAMESPACE_ADDITIONS_CLASS_NAME.simpleName,
        )
        val fileSpec = supportFileSpec(namespaceAdditionsClassName.simpleName)
            .addType(
                dataClass(
                    className = entryClass.simpleName,
                    fields = listOf(
                        "namespace" to stringTypeName(),
                        "kind" to stringTypeName(),
                        "sourceFiles" to stringListTypeName(),
                        "generatedTypeNames" to stringListTypeName(),
                    ),
                ),
            )
            .addType(
                TypeSpec.objectBuilder(namespaceAdditionsClassName.simpleName)
                    .addModifiers(KModifier.INTERNAL)
                    .addProperty(
                        PropertySpec.builder("ENTRIES", List::class.asClassName().parameterizedBy(entryClass))
                            .addJvmFieldAnnotation()
                            .initializer(namespaceAdditionEntriesCode(inventory, entryClass))
                            .build(),
                    )
                    .addProperty(
                        PropertySpec.builder("ENTRIES_BY_NAMESPACE", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                            .addJvmFieldAnnotation()
                            .initializer("ENTRIES.associateBy({ it.namespace })")
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("entryForNamespace")
                            .addParameter("namespace", String::class)
                            .returns(entryClass.copy(nullable = true))
                            .addStatement("return ENTRIES_BY_NAMESPACE[namespace]")
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("installNamespaceAdditions")
                            .addParameter("install", Function1::class.asClassName().parameterizedBy(entryClass, UNIT))
                            .addStatement("ENTRIES.forEach(install)")
                            .build(),
                    )
                    .build(),
            )
            .build()
        return supportFile("${namespaceAdditionsClassName.simpleName}.kt", fileSpec)
    }

    internal fun renderBusinessOverlayFiles(
        model: WinRTMetadataModel,
        context: WinRTMetadataProjectionContext,
        excludedSourceAdditionTypeNames: Set<String>,
        excludedProjectionTypeNames: Set<String>,
    ): List<KotlinProjectionFile> = businessOverlays(
        model, projectionInventory(model, context, excludedSourceAdditionTypeNames),
        model.typesByQualifiedName.keys - excludedProjectionTypeNames,
    )

    private fun businessOverlays(
        model: WinRTMetadataModel,
        inventory: WinRTMetadataProjectionInventory,
        names: Set<String>,
    ): List<KotlinProjectionFile> =
        renderSourceAdditionFiles(model, inventory, inlineOnlyModulePlatformAbiCallSupport())
            .filterNot { isProjectionImplementationSourceHeader(it.contents.lineSequence().take(32).toList()) } +
            renderDispatcherQueueSynchronizationContextAdditions(names)

    private fun renderSourceAdditionFiles(
        model: WinRTMetadataModel,
        inventory: WinRTMetadataProjectionInventory,
        modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport,
    ): List<KotlinProjectionFile> {
        val comInteropAdaptersByTypeName = inventory.namespaceAdditions
            .flatMap(WinRTNamespaceAddition::comInteropAdapters)
            .associateBy { adapter -> adapter.projectedTypeName }
        return inventory.namespaceAdditions
            .flatMap(WinRTNamespaceAddition::generatedTypeNames)
            .distinct()
            .sorted()
            .mapNotNull { typeName ->
                comInteropAdaptersByTypeName[typeName]
                    ?.let { adapter ->
                        KotlinComInteropSourceRenderer(typeRenderer, modulePlatformAbiCalls).render(adapter, model)
                    }
                    ?: renderSourceAdditionFile(typeName, modulePlatformAbiCalls)
            }
    }

    private fun renderSourceAdditionCompilerInput(inventory: WinRTMetadataProjectionInventory): KotlinProjectionFile? {
        val generatedTypeNames = inventory.namespaceAdditions
            .flatMap(WinRTNamespaceAddition::generatedTypeNames)
            .distinct()
            .sorted()
        if (generatedTypeNames.isEmpty()) {
            return null
        }
        return KotlinProjectionFile(
            relativePath = "kotlin-winrt-support/source-additions.tsv",
            packageName = "",
            contents = generatedTypeNames.joinToString(
                separator = "\n",
                prefix = "generatedTypeName\n",
                postfix = "\n",
            ),
        )
    }

    private fun renderSourceAdditionFile(
        typeName: String,
        modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport,
    ): KotlinProjectionFile? =
        when (typeName) {
            "winrt.interop.WindowNative" -> KotlinProjectionFile(
                relativePath = "winrt/interop/WindowNative.kt",
                packageName = "winrt.interop",
                contents = winRTInteropWindowNativeSource(modulePlatformAbiCalls),
            )
            "winrt.interop.InitializeWithWindow" -> KotlinProjectionFile(
                relativePath = "winrt/interop/InitializeWithWindow.kt",
                packageName = "winrt.interop",
                contents = winRTInteropInitializeWithWindowSource(modulePlatformAbiCalls),
            )
            "microsoft.ui.Win32Interop" -> KotlinProjectionFile(
                relativePath = "microsoft/ui/Win32Interop.kt",
                packageName = "microsoft.ui",
                contents = microsoftUiWin32InteropSource(),
            )
            else -> null
        }

    private fun renderAuthoringModuleActivationFactoryPlan(
        inventory: WinRTMetadataProjectionInventory,
        plans: List<KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        authoringModuleActivationFactoryPlanClassName: ClassName,
        authoredRuntimeClassNames: Set<String>,
    ): KotlinProjectionFile? {
        if (!inventory.helperOutputs.authoringMetadataTypeMappingHelperRequired) {
            return null
        }
        val authoredTypeNames = authoringEntryTypeNames(inventory, authoredRuntimeClassNames)
        val entries = plans
            .filter { it.type.kind == WinRTTypeKind.RuntimeClass && it.type.qualifiedName in authoredTypeNames }
            .filterNot { semanticHelpers.isStatic(it.type) }
        if (entries.isEmpty()) {
            return null
        }
        val entryClass = ClassName(SUPPORT_PACKAGE, "AuthoringModuleActivationFactoryEntry")
        val fileSpec = authoringSupportFileSpec(authoringModuleActivationFactoryPlanClassName.simpleName)
            .addType(
                dataClass(
                    className = "AuthoringModuleActivationFactoryEntry",
                    fields = listOf(
                        "runtimeClassName" to stringTypeName(),
                        "serverFactoryTypeName" to stringTypeName(),
                    ),
                ),
            )
            .addType(
                TypeSpec.objectBuilder(authoringModuleActivationFactoryPlanClassName.simpleName)
                    .addModifiers(KModifier.INTERNAL)
                    .addProperty(
                        PropertySpec.builder("ENTRIES", List::class.asClassName().parameterizedBy(entryClass))
                            .addJvmFieldAnnotation()
                            .initializer(authoringModuleActivationFactoryEntriesCode(entries, entryClass))
                            .build(),
                    )
                    .addProperty(
                        PropertySpec.builder("ENTRIES_BY_RUNTIME_CLASS_NAME", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                            .addJvmFieldAnnotation()
                            .initializer("ENTRIES.associateBy({ it.runtimeClassName })")
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("entryForRuntimeClassName")
                            .addParameter("runtimeClassName", String::class)
                            .returns(entryClass.copy(nullable = true))
                            .addStatement("return ENTRIES_BY_RUNTIME_CLASS_NAME[runtimeClassName]")
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("getActivationFactory")
                            .addParameter("runtimeClassName", String::class)
                            .addParameter("interfaceId", GUID_CLASS_NAME)
                            .addParameter("factory", Function2::class.asClassName().parameterizedBy(entryClass, GUID_CLASS_NAME, RAW_ADDRESS_CLASS_NAME))
                            .addParameter("fallback", Function2::class.asClassName().parameterizedBy(stringTypeName(), GUID_CLASS_NAME, RAW_ADDRESS_CLASS_NAME))
                            .returns(RAW_ADDRESS_CLASS_NAME)
                            .addCode(
                                "val entry = entryForRuntimeClassName(runtimeClassName)\n" +
                                    "return if (entry != null) {\n" +
                                    "    factory(entry, interfaceId)\n" +
                                    "} else {\n" +
                                    "    fallback(runtimeClassName, interfaceId)\n" +
                                    "}\n",
                            )
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("installModuleActivationFactories")
                            .addParameter("install", Function1::class.asClassName().parameterizedBy(entryClass, UNIT))
                            .addStatement("ENTRIES.forEach(install)")
                            .build(),
                    )
                    .addFunction(
                        FunSpec.builder("registerModuleActivationFactories")
                            .addParameter("createFactory", Function1::class.asClassName().parameterizedBy(entryClass, COM_OBJECT_REFERENCE_CLASS_NAME))
                            .addCode(
                                "ENTRIES.forEach { entry ->\n" +
                                    "    %T.registerAuthoringActivationFactory(entry.runtimeClassName) {\n" +
                                    "        createFactory(entry)\n" +
                                    "    }\n" +
                                    "}\n",
                                COM_WRAPPERS_SUPPORT_CLASS_NAME,
                            )
                            .build(),
                    )
                    .build(),
            )
            .build()
        return supportFile("${authoringModuleActivationFactoryPlanClassName.simpleName}.kt", fileSpec)
    }

    private fun renderAuthoringServerActivationFactories(
        inventory: WinRTMetadataProjectionInventory,
        plans: List<KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        authoringServerActivationFactoriesClassName: ClassName,
        authoringModuleActivationFactoryPlanClassName: ClassName,
        authoredRuntimeClassNames: Set<String>,
    ): KotlinProjectionFile? {
        if (!inventory.helperOutputs.authoringMetadataTypeMappingHelperRequired) {
            return null
        }
        val authoredTypeNames = authoringEntryTypeNames(inventory, authoredRuntimeClassNames)
        val entries = plans
            .filter { it.type.kind == WinRTTypeKind.RuntimeClass && it.type.qualifiedName in authoredTypeNames }
            .filterNot { semanticHelpers.isStatic(it.type) }
        if (entries.isEmpty()) {
            return null
        }
        val fileBuilder = authoringSupportFileSpec(authoringServerActivationFactoriesClassName.simpleName)
        val plansByQualifiedName = plans.associateBy { it.type.qualifiedName }
        entries.sortedBy { it.type.qualifiedName }.forEach { plan ->
            fileBuilder.addType(authoringServerActivationFactoryClass(plan, semanticHelpers, plansByQualifiedName))
        }
        fileBuilder.addType(
            TypeSpec.objectBuilder(authoringServerActivationFactoriesClassName.simpleName)
                .addModifiers(KModifier.INTERNAL)
                .addFunction(authoringServerActivationFactoryRegisterFunction(entries, authoringModuleActivationFactoryPlanClassName))
                .build(),
        )
        return supportFile("${authoringServerActivationFactoriesClassName.simpleName}.kt", fileBuilder.build())
    }

    private fun renderAuthoringHostExports(
        inventory: WinRTMetadataProjectionInventory,
        plans: List<KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        authoringHostExportsClassName: ClassName,
        authoringServerActivationFactoriesClassName: ClassName,
        authoredRuntimeClassNames: Set<String>,
        emitJvmAddressWrappers: Boolean,
    ): KotlinProjectionFile? {
        if (!inventory.helperOutputs.authoringMetadataTypeMappingHelperRequired) {
            return null
        }
        val authoredTypeNames = authoringEntryTypeNames(inventory, authoredRuntimeClassNames)
        val entries = plans
            .filter { it.type.kind == WinRTTypeKind.RuntimeClass && it.type.qualifiedName in authoredTypeNames }
            .filterNot { semanticHelpers.isStatic(it.type) }
        if (entries.isEmpty()) {
            return null
        }
        val hostBridgeClass = ClassName("io.github.composefluent.winrt.authoring", "WinRTAuthoringHostBridge")
        val hostExportsInterface = ClassName("io.github.composefluent.winrt.authoring", "WinRTAuthoringHostExports")
        val hostExportRegistryClass = ClassName("io.github.composefluent.winrt.authoring", "WinRTAuthoringHostExportRegistry")
        val hostExportsBuilder = TypeSpec.objectBuilder(authoringHostExportsClassName.simpleName)
            .addModifiers(KModifier.INTERNAL)
            .addSuperinterface(hostExportsInterface)
            .addInitializerBlock(
                CodeBlock.of(
                    "%T.registerHostExports(%S, this)\n",
                    hostExportRegistryClass,
                    authoringHostExportsClassName.canonicalName,
                ),
            )
            .addFunction(
                FunSpec.builder("registerActivationFactories")
                    .addModifiers(KModifier.OVERRIDE)
                    .addStatement("%T.register()", authoringServerActivationFactoriesClassName)
                    .build(),
            )
            .addFunction(
                FunSpec.builder("dllGetActivationFactory")
                    .addModifiers(KModifier.OVERRIDE)
                    .addParameter("activatableClassId", RAW_ADDRESS_CLASS_NAME)
                    .addParameter("factoryOut", RAW_ADDRESS_CLASS_NAME)
                    .returns(Int::class)
                    .addStatement("registerActivationFactories()")
                    .addStatement("return %T.dllGetActivationFactory(activatableClassId, factoryOut)", hostBridgeClass)
                    .build(),
            )
            .addFunction(
                FunSpec.builder("dllCanUnloadNow")
                    .returns(Int::class)
                    .addStatement("return %T.dllCanUnloadNow()", hostBridgeClass)
                    .build(),
            )
        if (emitJvmAddressWrappers) {
            hostExportsBuilder
                .addFunction(
                    FunSpec.builder("dllGetActivationFactoryAddress")
                        .addAnnotation(ClassName("kotlin.jvm", "JvmStatic"))
                        .addParameter("activatableClassId", Long::class)
                        .addParameter("factoryOut", Long::class)
                        .returns(Int::class)
                        .addStatement("return dllGetActivationFactory(%T(activatableClassId), %T(factoryOut))", RAW_ADDRESS_CLASS_NAME, RAW_ADDRESS_CLASS_NAME)
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("dllCanUnloadNowAddress")
                        .addAnnotation(ClassName("kotlin.jvm", "JvmStatic"))
                        .returns(Int::class)
                        .addStatement("return dllCanUnloadNow()")
                        .build(),
                )
        }
        val fileBuilder = authoringSupportFileSpec(authoringHostExportsClassName.simpleName)
            .addType(
                hostExportsBuilder.build(),
            )
        if (!emitJvmAddressWrappers) {
            fileBuilder
                .addFunction(
                    FunSpec.builder("dllGetActivationFactoryExport")
                        .addAnnotation(
                            AnnotationSpec.builder(ClassName("kotlin", "OptIn"))
                                .addMember("%T::class", ClassName("kotlin.experimental", "ExperimentalNativeApi"))
                                .build(),
                        )
                        .addAnnotation(
                            AnnotationSpec.builder(ClassName("kotlin.native", "CName"))
                                .addMember("%S", "DllGetActivationFactory")
                                .build(),
                        )
                        .addParameter("activatableClassId", RAW_ADDRESS_CLASS_NAME)
                        .addParameter("factoryOut", RAW_ADDRESS_CLASS_NAME)
                        .returns(Int::class)
                        .addStatement("return %T.dllGetActivationFactory(activatableClassId, factoryOut)", authoringHostExportsClassName)
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("dllCanUnloadNowExport")
                        .addAnnotation(
                            AnnotationSpec.builder(ClassName("kotlin", "OptIn"))
                                .addMember("%T::class", ClassName("kotlin.experimental", "ExperimentalNativeApi"))
                                .build(),
                        )
                        .addAnnotation(
                            AnnotationSpec.builder(ClassName("kotlin.native", "CName"))
                                .addMember("%S", "DllCanUnloadNow")
                                .build(),
                        )
                        .returns(Int::class)
                        .addStatement("return %T.dllCanUnloadNow()", authoringHostExportsClassName)
                        .build(),
                )
        }
        return supportFile("${authoringHostExportsClassName.simpleName}.kt", fileBuilder.build())
    }

    private fun authoringServerActivationFactoryClass(
        plan: KotlinTypeProjectionPlan,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        plansByQualifiedName: Map<String, KotlinTypeProjectionPlan>,
    ): TypeSpec {
        val projectedType = ClassName(plan.packageName, plan.type.name)
        val isActivatable = authoredRuntimeClassHasDefaultActivation(plan, semanticHelpers)
        val factory = plan.factorySurfaceDescriptor ?: semanticHelpers.factorySurfaceDescriptor(plan.type)
        val factoryInterfaces = authoringServerFactoryInterfaces(factory)
        return TypeSpec.classBuilder(authoringServerActivationFactoryClassName(plan))
            .addModifiers(KModifier.INTERNAL)
            .addSuperinterface(WINRT_ACTIVATION_FACTORY_CLASS_NAME)
            .addFunction(authoringServerActivationFactoryInterfacesFunction(plan, factoryInterfaces, plansByQualifiedName))
            .addFunction(
                FunSpec.builder("activateInstance")
                    .addModifiers(KModifier.OVERRIDE)
                    .returns(COM_OBJECT_REFERENCE_CLASS_NAME)
                    .apply {
                        if (isActivatable) {
                            addStatement("return %T.createCCWForObject(%T())", COM_WRAPPERS_SUPPORT_CLASS_NAME, projectedType)
                        } else {
                            addStatement(
                                "throw %T(%S)",
                                ClassName("kotlin", "UnsupportedOperationException"),
                                "Runtime class '${plan.type.qualifiedName}' does not expose default activation.",
                            )
                        }
                    }
                    .build(),
            )
            .build()
    }

    private fun authoringServerActivationFactoryInterfacesFunction(
        plan: KotlinTypeProjectionPlan,
        factoryInterfaces: List<AuthoringServerFactoryInterface>,
        plansByQualifiedName: Map<String, KotlinTypeProjectionPlan>,
    ): FunSpec {
        val code = CodeBlock.builder()
        if (factoryInterfaces.isEmpty()) {
            code.add("return emptyList()\n")
        } else {
            code.add("return listOf(\n")
            code.indent()
            factoryInterfaces.forEach { factoryInterface ->
                val interfaceName = factoryInterface.name
                val rawInterfaceName = interfaceName.substringBefore('<')
                val interfacePlan = plansByQualifiedName[rawInterfaceName]
                    ?: throw IllegalArgumentException(
                        "Support renderer requires authored runtime class ${plan.type.qualifiedName} factory interface $rawInterfaceName to have a projection plan before rendering server activation factory definitions.",
                    )
                code.add("%T(\n", WINRT_INSPECTABLE_INTERFACE_DEFINITION_CLASS_NAME)
                code.indent()
                code.add("interfaceId = %L,\n", authoringInterfaceIdCode(interfaceName, plan))
                code.add("methods = %L,\n", authoringServerFactoryInterfaceMethodsCode(plan, interfacePlan, factoryInterface.kinds))
                code.unindent()
                code.add("),\n")
            }
            code.unindent()
            code.add(")\n")
        }
        return FunSpec.builder("factoryInterfaces")
            .returns(List::class.asClassName().parameterizedBy(WINRT_INSPECTABLE_INTERFACE_DEFINITION_CLASS_NAME))
            .addCode(code.build())
            .build()
    }

    private fun authoringServerFactoryInterfaceMethodsCode(
        runtimeClassPlan: KotlinTypeProjectionPlan,
        interfacePlan: KotlinTypeProjectionPlan,
        kinds: Set<AuthoringServerFactoryInterfaceKind>,
    ): CodeBlock {
        if (interfacePlan.instanceMemberBindings.isEmpty()) {
            return CodeBlock.of("emptyList()")
        }
        val slotOrder = interfacePlan.abiSlotBindings.associate { it.constantName to it.slot }
        interfacePlan.instanceMemberBindings.forEach { binding ->
            require(slotOrder.containsKey(binding.slotConstantName)) {
                "Support renderer requires authored factory binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to carry ABI slot metadata before rendering server activation factory definitions."
            }
            require(
                interfacePlan.type.methods
                    .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
                    .any { method -> binding.bindingName == method.abiSlotConstantName(interfacePlan.type.methods) },
            ) {
                "Support renderer requires authored factory binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to map to a factory method body before rendering server activation factory definitions."
            }
            authoredCcwBindingUnsupportedReason(typeRenderer, interfacePlan.type, binding)?.let { reason ->
                throw IllegalArgumentException(
                    "Support renderer requires authored factory binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to use supported authored ABI metadata before rendering server activation factory definitions; unsupported $reason.",
                )
            }
        }
        val methods = interfacePlan.instanceMemberBindings.sortedWith(
            compareBy<KotlinProjectionInstanceMemberBinding> { slotOrder.getValue(it.slotConstantName) }
                .thenBy { it.bindingName },
        )
        val code = CodeBlock.builder()
        code.add("listOf(\n")
        code.indent()
        methods.forEach { binding ->
            code.add("%T(\n", WINRT_INSPECTABLE_METHOD_DEFINITION_CLASS_NAME)
            code.indent()
            code.add("signature = %L,\n", authoringCcwMethodSignatureCode(binding))
            code.add("handler = { rawArgs ->\n")
            code.indent()
            code.add("%L", authoringServerFactoryMethodHandlerCode(runtimeClassPlan, interfacePlan, binding, kinds))
            code.unindent()
            code.add("},\n")
            code.unindent()
            code.add("),\n")
        }
        code.unindent()
        code.add(")")
        return code.build()
    }

    private fun authoringServerFactoryMethodHandlerCode(
        runtimeClassPlan: KotlinTypeProjectionPlan,
        interfacePlan: KotlinTypeProjectionPlan,
        binding: KotlinProjectionInstanceMemberBinding,
        kinds: Set<AuthoringServerFactoryInterfaceKind>,
    ): CodeBlock {
        val method = interfacePlan.type.methods
            .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
            .firstOrNull { method -> binding.bindingName == method.abiSlotConstantName(interfacePlan.type.methods) }
            ?: error(
                "Support renderer requires authored factory binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to map to a factory method body before rendering server activation factory definitions.",
            )
        authoredCcwBindingUnsupportedReason(typeRenderer, interfacePlan.type, binding)?.let { reason ->
            error(
                "Support renderer requires authored factory binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to be validated before rendering server activation factory definitions; unsupported $reason.",
            )
        }
        val isComposableFactoryMethod =
            AuthoringServerFactoryInterfaceKind.Composable in kinds &&
                method.returnType.typeName == runtimeClassPlan.type.qualifiedName &&
                method.parameters.size >= 2 &&
                method.parameters.takeLast(2).all { parameter -> isWinRTObjectTypeName(parameter.type.typeName) }
        val kind = when {
            isComposableFactoryMethod -> AuthoringServerFactoryInterfaceKind.Composable
            AuthoringServerFactoryInterfaceKind.Constructor in kinds -> AuthoringServerFactoryInterfaceKind.Constructor
            AuthoringServerFactoryInterfaceKind.Static in kinds -> AuthoringServerFactoryInterfaceKind.Static
            else -> error(
                "Support renderer requires authored factory binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to map to an activatable, static, or composable factory kind before rendering server activation factory definitions.",
            )
        }
        val projectedType = ClassName(runtimeClassPlan.packageName, runtimeClassPlan.type.name)
        val receiveArrayParameterName = method.receiveArrayResultParameter()?.name
        val code = CodeBlock.builder()
        code.add("try {\n")
        code.indent()
        binding.parameterBindings.forEachIndexed { index, parameter ->
            if (parameter.name == receiveArrayParameterName || (kind == AuthoringServerFactoryInterfaceKind.Composable && index >= binding.parameterBindings.size - 2)) {
                return@forEachIndexed
            }
            code.add(
                "val %L = %L\n",
                authoringCcwLocalParameterName(index),
                authoringCcwDecodeArgumentCode(parameter, authoringCcwParameterRawIndex(binding.parameterBindings, index)),
            )
        }
        val invocation = authoringServerFactoryInvocationCode(projectedType, method, binding, receiveArrayParameterName, kind)
        val returnBinding = authoringCcwProjectedReturnBinding(interfacePlan, binding) ?: binding.returnBinding
        fun addPostInvocationParameterWrites() {
            binding.parameterBindings.forEachIndexed { index, parameter ->
                if (parameter.name == receiveArrayParameterName ||
                    (kind == AuthoringServerFactoryInterfaceKind.Composable && index >= binding.parameterBindings.size - 2)
                ) {
                    return@forEachIndexed
                }
                authoringCcwPostInvocationParameterCode(
                    parameter = parameter,
                    rawIndex = authoringCcwParameterRawIndex(binding.parameterBindings, index),
                    valueExpression = authoringCcwLocalParameterName(index),
                )?.let { postInvocation -> code.add("%L\n", postInvocation) }
            }
        }
        if (kind == AuthoringServerFactoryInterfaceKind.Composable) {
            code.add("val __result = %L\n", invocation)
            addPostInvocationParameterWrites()
            val innerRawIndex = authoringCcwParameterRawIndex(binding.parameterBindings, binding.parameterBindings.lastIndex)
            val instanceRawIndex = authoringCcwAbiArgumentCount(binding.parameterBindings)
            code.add(
                "%T.writePointer(rawArgs[%L] as %T, %T.nullPointer)\n",
                PLATFORM_ABI_CLASS_NAME,
                innerRawIndex,
                RAW_ADDRESS_CLASS_NAME,
                PLATFORM_ABI_CLASS_NAME,
            )
            code.add("%L\n", authoringCcwWriteReturnCode(returnBinding, "rawArgs[$instanceRawIndex] as RawAddress", "__result"))
            code.add("%T.S_OK.value\n", KNOWN_HRESULTS_CLASS_NAME)
        } else if (returnBinding.kind == KotlinProjectionAbiValueKind.Unit) {
            code.add("%L\n", invocation)
            addPostInvocationParameterWrites()
            code.add("%T.S_OK.value\n", KNOWN_HRESULTS_CLASS_NAME)
        } else {
            code.add("val __result = %L\n", invocation)
            addPostInvocationParameterWrites()
            val returnRawIndex = authoringCcwAbiArgumentCount(binding.parameterBindings)
            code.add("%L\n", authoringCcwWriteReturnCode(returnBinding, "rawArgs[$returnRawIndex] as RawAddress", "__result"))
            code.add("%T.S_OK.value\n", KNOWN_HRESULTS_CLASS_NAME)
        }
        code.unindent()
        code.add("} catch (error: %T) {\n", Throwable::class.asClassName())
        code.indent()
        code.add("%T.setErrorInfo(error)\n", EXCEPTION_HELPERS_CLASS_NAME)
        code.add("%T.hResultFromException(error).value\n", EXCEPTION_HELPERS_CLASS_NAME)
        code.unindent()
        code.add("}\n")
        return code.build()
    }

    private fun authoringServerFactoryInvocationCode(
        projectedType: ClassName,
        method: WinRTMethodDefinition,
        binding: KotlinProjectionInstanceMemberBinding,
        receiveArrayParameterName: String?,
        kind: AuthoringServerFactoryInterfaceKind,
    ): CodeBlock {
        val target = when (kind) {
            AuthoringServerFactoryInterfaceKind.Constructor -> CodeBlock.of("%T", projectedType)
            AuthoringServerFactoryInterfaceKind.Static -> CodeBlock.of("%T.%L", projectedType, method.projectedMethodName())
            AuthoringServerFactoryInterfaceKind.Composable -> CodeBlock.of("%T", projectedType)
        }
        val code = CodeBlock.builder()
        code.add("%L(", target)
        binding.parameterBindings
            .withIndex()
            .filterNot { (_, parameter) -> parameter.name == receiveArrayParameterName }
            .let { parameters ->
                if (kind == AuthoringServerFactoryInterfaceKind.Composable) {
                    parameters.dropLast(2)
                } else {
                    parameters
                }
            }
            .forEachIndexed { argumentIndex, (parameterIndex, _) ->
                if (argumentIndex > 0) {
                    code.add(", ")
                }
                code.add("%L", authoringCcwLocalParameterName(parameterIndex))
            }
        code.add(")")
        return code.build()
    }

    private fun authoringServerActivationFactoryRegisterFunction(
        entries: List<KotlinTypeProjectionPlan>,
        authoringModuleActivationFactoryPlanClassName: ClassName,
    ): FunSpec {
        val code = CodeBlock.builder()
        code.add("%T.registerModuleActivationFactories(\n", authoringModuleActivationFactoryPlanClassName)
        code.indent()
        code.add("createFactory = { entry ->\n")
        code.indent()
        code.add("when (entry.runtimeClassName) {\n")
        code.indent()
        entries.sortedBy { it.type.qualifiedName }.forEach { plan ->
            code.add(
                "%S -> run {\n",
                plan.type.qualifiedName,
            )
            code.indent()
            code.add("val __factory = %T()\n", ClassName(SUPPORT_PACKAGE, authoringServerActivationFactoryClassName(plan)))
            code.add(
                "%T.createCCWForActivationFactory(__factory, factoryInterfaces = __factory.factoryInterfaces(), interfaceId = %T.IActivationFactory)\n",
                COM_WRAPPERS_SUPPORT_CLASS_NAME,
                IID_CLASS_NAME,
            )
            code.unindent()
            code.add("}\n")
        }
        code.add("else -> error(%S + entry.runtimeClassName)\n", "No authored activation factory for runtime class: ")
        code.unindent()
        code.add("}\n")
        code.unindent()
        code.add("},\n")
        code.unindent()
        code.add(")\n")
        return FunSpec.builder("register")
            .addCode(code.build())
            .build()
    }

    private fun authoringServerActivationFactoryClassName(plan: KotlinTypeProjectionPlan): String =
        "_ServerActivationFactory_" + plan.type.qualifiedName
            .replace('.', '_')
            .replace('`', '_')

    private fun authoringServerFactoryInterfaces(
        factory: WinRTFactorySurfaceDescriptor,
    ): List<AuthoringServerFactoryInterface> =
        (factory.constructorFactories.map {
            AuthoringServerFactoryInterface(it, setOf(AuthoringServerFactoryInterfaceKind.Constructor))
        } + factory.staticMemberTargets.map {
            AuthoringServerFactoryInterface(it, setOf(AuthoringServerFactoryInterfaceKind.Static))
        } + factory.composableFactories.map {
            AuthoringServerFactoryInterface(it, setOf(AuthoringServerFactoryInterfaceKind.Composable))
        })
            .groupBy(AuthoringServerFactoryInterface::name)
            .map { (name, entries) ->
                AuthoringServerFactoryInterface(
                    name = name,
                    kinds = entries.flatMap { it.kinds }.toSet(),
                )
            }
            .sortedBy { it.name }

    private fun authoringWrapperObject(plan: KotlinTypeProjectionPlan): TypeSpec {
        val projectedType = projectionClassNameForQualifiedName(plan.type.qualifiedName)
        return TypeSpec.objectBuilder(authoringWrapperClassName(plan))
            .addModifiers(KModifier.INTERNAL)
            .addProperty(
                PropertySpec.builder("projectedTypeName", String::class)
                    .initializer("%S", plan.type.qualifiedName)
                    .build(),
            )
            .addProperty(
                PropertySpec.builder("metadataTypeName", String::class)
                    .initializer("%S", "ABI.${plan.type.qualifiedName}")
                    .build(),
            )
            .addProperty(
                PropertySpec.builder("defaultInterfaceName", String::class.asClassName().copy(nullable = true))
                    .initializer("%L", nullableStringCode(plan.defaultInterfaceName))
                    .build(),
            )
            .addFunction(
                FunSpec.builder("wrap")
                    .addParameter("instance", IINSPECTABLE_REFERENCE_CLASS_NAME)
                    .returns(projectedType)
                    .addCode(
                        CodeBlock.of(
                            """
                            return %T.findObject(instance.pointer.asRawAddress(), %T::class)
                                ?: error(%S)
                            """.trimIndent() + "\n",
                            COM_WRAPPERS_SUPPORT_CLASS_NAME,
                            projectedType,
                            "Authored ABI instance for ${plan.type.qualifiedName} is not backed by a registered Kotlin authored object.",
                        ),
                    )
                    .build(),
            )
            .addFunction(
                FunSpec.builder("fromAbi")
                    .addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
                    .returns(projectedType.copy(nullable = true))
                    .addCode(
                        CodeBlock.of(
                            """
                            if (%T.isNull(pointer)) return null
                            return wrap(%T(pointer.asRawComPtr()))
                            """.trimIndent() + "\n",
                            PLATFORM_ABI_CLASS_NAME,
                            IINSPECTABLE_REFERENCE_CLASS_NAME,
                        ),
                    )
                    .build(),
            )
            .build()
    }

    private fun authoringWrapperLookupFunction(entries: List<KotlinTypeProjectionPlan>): FunSpec {
        val code = CodeBlock.builder()
        code.add("return when (runtimeClassName) {\n")
        code.indent()
        entries.sortedBy { it.type.qualifiedName }.forEach { plan ->
            code.add("%S -> %T.fromAbi(pointer)\n", plan.type.qualifiedName, ClassName(SUPPORT_PACKAGE, authoringWrapperClassName(plan)))
        }
        code.add("else -> null\n")
        code.unindent()
        code.add("}\n")
        return FunSpec.builder("fromAbi")
            .addParameter("runtimeClassName", String::class)
            .addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
            .returns(ANY.copy(nullable = true))
            .addCode(code.build())
            .build()
    }

    private fun authoringAbiClassObject(plan: KotlinTypeProjectionPlan): TypeSpec {
        val projectedType = projectionClassNameForQualifiedName(plan.type.qualifiedName)
        val wrapperType = ClassName(SUPPORT_PACKAGE, authoringWrapperClassName(plan))
        val defaultInterfaceCode = plan.defaultInterfaceName
            ?.let { authoringInterfaceIdCode(it, plan) }
            ?: CodeBlock.of("%T.IInspectable", IID_CLASS_NAME)
        return TypeSpec.objectBuilder(authoringAbiClassName(plan))
            .addModifiers(KModifier.INTERNAL)
            .addProperty(
                PropertySpec.builder("projectedTypeName", String::class)
                    .initializer("%S", plan.type.qualifiedName)
                    .build(),
            )
            .addProperty(
                PropertySpec.builder("abiTypeName", String::class)
                    .initializer("%S", "ABI.${plan.type.qualifiedName}")
                    .build(),
            )
            .addProperty(
                PropertySpec.builder("defaultInterfaceId", GUID_CLASS_NAME)
                    .initializer("%L", defaultInterfaceCode)
                    .build(),
            )
            .addFunction(
                FunSpec.builder("CreateMarshaler")
                    .addParameter("value", projectedType.copy(nullable = true))
                    .returns(COM_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
                    .addCode("return CreateMarshaler2(value, defaultInterfaceId)\n")
                    .build(),
            )
            .addFunction(
                FunSpec.builder("CreateMarshaler2")
                    .addParameter("value", projectedType.copy(nullable = true))
                    .addParameter("interfaceId", GUID_CLASS_NAME)
                    .returns(COM_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
                    .addCode("return value?.let { %T.tryUnwrapObject(it) ?: %T.createCCWForObject(it, interfaceId) }\n", COM_WRAPPERS_SUPPORT_CLASS_NAME, COM_WRAPPERS_SUPPORT_CLASS_NAME)
                    .build(),
            )
            .addFunction(
                FunSpec.builder("GetAbi")
                    .addParameter("marshaler", COM_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
                    .returns(RAW_ADDRESS_CLASS_NAME)
                    .addCode("return marshaler?.pointer?.let({ it.asRawAddress() }) ?: %T.nullPointer\n", PLATFORM_ABI_CLASS_NAME)
                    .build(),
            )
            .addFunction(
                FunSpec.builder("FromAbi")
                    .addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
                    .returns(projectedType.copy(nullable = true))
                    .addCode("return %T.fromAbi(pointer)\n", wrapperType)
                    .build(),
            )
            .addFunction(
                FunSpec.builder("FromManaged")
                    .addParameter("value", projectedType.copy(nullable = true))
                    .returns(RAW_ADDRESS_CLASS_NAME)
                    .addCode(
                        CodeBlock.of(
                            """
                            val marshaler = CreateMarshaler(value) ?: return %T.nullPointer
                            return try {
                                marshaler.acquireOwnedPointer().asRawAddress()
                            } finally {
                                marshaler.close()
                            }
                            """.trimIndent() + "\n",
                            PLATFORM_ABI_CLASS_NAME,
                        ),
                    )
                    .build(),
            )
            .addFunction(
                FunSpec.builder("CopyAbi")
                    .addParameter("marshaler", COM_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
                    .addParameter("destination", RAW_ADDRESS_CLASS_NAME)
                    .addCode("%T.writePointer(destination, GetAbi(marshaler))\n", PLATFORM_ABI_CLASS_NAME)
                    .build(),
            )
            .addFunction(
                FunSpec.builder("DisposeMarshaler")
                    .addParameter("marshaler", COM_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
                    .addCode("marshaler?.close()\n")
                    .build(),
            )
            .addFunction(
                FunSpec.builder("DisposeAbi")
                    .addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
                    .addCode(
                        CodeBlock.of(
                            """
                            if (!%T.isNull(pointer)) {
                                %T(pointer.asRawComPtr()).close()
                            }
                            """.trimIndent() + "\n",
                            PLATFORM_ABI_CLASS_NAME,
                            IUNKNOWN_REFERENCE_CLASS_NAME,
                        ),
                    )
                    .build(),
            )
            .addFunction(authoringAbiClassArrayMarshalerFunction(plan, projectedType, wrapperType))
            .addFunction(authoringAbiClassCreateMarshalerArrayFunction(projectedType))
            .addFunction(authoringAbiClassGetAbiArrayFunction())
            .addFunction(authoringAbiClassFromAbiArrayFunction(projectedType))
            .addFunction(authoringAbiClassCopyAbiArrayFunction(projectedType))
            .addFunction(authoringAbiClassFromManagedArrayFunction(projectedType))
            .addFunction(authoringAbiClassDisposeMarshalerArrayFunction())
            .addFunction(authoringAbiClassDisposeAbiArrayFunction())
            .build()
    }

    private fun authoringAbiClassArrayMarshalerFunction(
        plan: KotlinTypeProjectionPlan,
        projectedType: ClassName,
        wrapperType: ClassName,
    ): FunSpec =
        FunSpec.builder("arrayMarshaler")
            .addModifiers(KModifier.PRIVATE)
            .returns(MARSHALER_CLASS_NAME.parameterizedBy(projectedType))
            .addCode(
                CodeBlock.of(
                    """
                    return %T.interfaceType(
                        %T(projectedTypeName, defaultInterfaceId),
                        %T::class,
                    ) { value ->
                        when (value) {
                            is %T -> value
                            is %T -> %T.fromAbi(value.nativeObject.pointer.asRawAddress())
                                ?: error(%S)
                            else -> error(%S)
                        }
                    }
                    """.trimIndent() + "\n",
                    MARSHALER_CLASS_NAME,
                    WINRT_TYPE_HANDLE_CLASS_NAME,
                    projectedType,
                    projectedType,
                    IWINRT_OBJECT_CLASS_NAME,
                    wrapperType,
                    "Could not wrap ABI instance for authored type ${plan.type.qualifiedName}.",
                    "Could not marshal ABI instance for authored type ${plan.type.qualifiedName}.",
                ),
            )
            .build()

    private fun authoringAbiClassCreateMarshalerArrayFunction(projectedType: ClassName): FunSpec =
        FunSpec.builder("CreateMarshalerArray")
            .addParameter("values", Array::class.asClassName().parameterizedBy(projectedType.copy(nullable = true)).copy(nullable = true))
            .returns(WINRT_ABI_ARRAY_CLASS_NAME.copy(nullable = true))
            .addCode("return arrayMarshaler().createMarshalerArray(values)\n")
            .build()

    private fun authoringAbiClassGetAbiArrayFunction(): FunSpec =
        FunSpec.builder("GetAbiArray")
            .addParameter("marshaler", WINRT_ABI_ARRAY_CLASS_NAME.copy(nullable = true))
            .returns(WINRT_ABI_ARRAY_CLASS_NAME.copy(nullable = true))
            .addCode("return marshaler\n")
            .build()

    private fun authoringAbiClassFromAbiArrayFunction(projectedType: ClassName): FunSpec =
        FunSpec.builder("FromAbiArray")
            .addParameter("length", Int::class)
            .addParameter("data", RAW_ADDRESS_CLASS_NAME)
            .returns(List::class.asClassName().parameterizedBy(projectedType.copy(nullable = true)).copy(nullable = true))
            .addCode("return arrayMarshaler().fromAbiArray(length, data)\n")
            .build()

    private fun authoringAbiClassCopyAbiArrayFunction(projectedType: ClassName): FunSpec =
        FunSpec.builder("CopyAbiArray")
            .addParameter("values", Array::class.asClassName().parameterizedBy(projectedType.copy(nullable = true)))
            .addParameter("marshaler", WINRT_ABI_ARRAY_CLASS_NAME.copy(nullable = true))
            .addCode(
                CodeBlock.of(
                    """
                    arrayMarshaler().fromAbiArray(marshaler?.length ?: 0, marshaler?.data ?: %T.nullPointer)
                        ?.forEachIndexed { index, value ->
                            values[index] = value
                        }
                    """.trimIndent() + "\n",
                    PLATFORM_ABI_CLASS_NAME,
                ),
            )
            .build()

    private fun authoringAbiClassFromManagedArrayFunction(projectedType: ClassName): FunSpec =
        FunSpec.builder("FromManagedArray")
            .addParameter("values", Array::class.asClassName().parameterizedBy(projectedType.copy(nullable = true)).copy(nullable = true))
            .returns(WINRT_ABI_ARRAY_CLASS_NAME.copy(nullable = true))
            .addCode("return arrayMarshaler().fromManagedArray(values)\n")
            .build()

    private fun authoringAbiClassDisposeMarshalerArrayFunction(): FunSpec =
        FunSpec.builder("DisposeMarshalerArray")
            .addParameter("marshaler", WINRT_ABI_ARRAY_CLASS_NAME.copy(nullable = true))
            .addCode("arrayMarshaler().disposeMarshalerArray(marshaler)\n")
            .build()

    private fun authoringAbiClassDisposeAbiArrayFunction(): FunSpec =
        FunSpec.builder("DisposeAbiArray")
            .addParameter("length", Int::class)
            .addParameter("data", RAW_ADDRESS_CLASS_NAME)
            .addCode("arrayMarshaler().disposeAbiArray(length, data)\n")
            .build()

    private fun authoringAbiClassFromAbiLookupFunction(entries: List<KotlinTypeProjectionPlan>): FunSpec {
        val code = CodeBlock.builder()
        code.add("return when (runtimeClassName) {\n")
        code.indent()
        entries.sortedBy { it.type.qualifiedName }.forEach { plan ->
            code.add("%S -> %T.FromAbi(pointer)\n", plan.type.qualifiedName, ClassName(SUPPORT_PACKAGE, authoringAbiClassName(plan)))
        }
        code.add("else -> null\n")
        code.unindent()
        code.add("}\n")
        return FunSpec.builder("FromAbi")
            .addParameter("runtimeClassName", String::class)
            .addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
            .returns(ANY.copy(nullable = true))
            .addCode(code.build())
            .build()
    }

    private fun authoringWrapperClassName(plan: KotlinTypeProjectionPlan): String =
        "_AuthoringWrapper_" + plan.type.qualifiedName
            .replace('.', '_')
            .replace('`', '_')

    private fun authoringAbiClassName(plan: KotlinTypeProjectionPlan): String =
        "_AuthoringAbiClass_" + plan.type.qualifiedName
            .replace('.', '_')
            .replace('`', '_')

    private inline fun renderCcwFile(file: FileSpec.Builder, renderMembers: () -> Unit): KotlinProjectionFile =
        typeRenderer.withFileIids(file.name) {
            renderMembers()
            typeRenderer.fileIids?.properties?.values?.forEach(file::addProperty)
            supportFile("${file.name}.kt", file.build())
        }

    internal fun renderProjectedInterfaceCcwFactories(
        entries: List<KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        supportOwnerIdentity: String?,
    ): KotlinProjectionFile? {
        if (entries.isEmpty()) {
            return null
        }
        val className = winRTProjectedInterfaceCcwFactoriesClassName(supportOwnerIdentity)
        val fileBuilder = supportFileSpec(className.simpleName)
            .addImport("io.github.composefluent.winrt.runtime", "abiLayout")
            .addImport("io.github.composefluent.winrt.runtime", "RawAddress")
        return renderCcwFile(fileBuilder) {
            entries.sortedBy { plan -> plan.type.qualifiedName }.forEach { plan ->
                projectedInterfaceInboundCallSiteFunctions(plan, semanticHelpers).forEach(fileBuilder::addFunction)
                fileBuilder.addType(
                    projectedInterfaceCcwDefinitionHolder(plan, semanticHelpers, supportOwnerIdentity),
                )
            }
            fileBuilder.addType(
                TypeSpec.objectBuilder(className.simpleName)
                    .addModifiers(KModifier.INTERNAL)
                    .apply {
                        entries.sortedBy { plan -> plan.type.qualifiedName }.forEach { plan ->
                            addFunction(projectedInterfaceCcwRegisterFunction(plan, supportOwnerIdentity))
                        }
                    }
                    .build(),
            )
        }
    }

    private fun projectedInterfaceCcwDefinitionHolder(
        plan: KotlinTypeProjectionPlan,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        supportOwnerIdentity: String?,
    ): TypeSpec {
        val interfaceId = requireNotNull(plan.interfaceIid) {
            "Projected interface ${plan.type.qualifiedName} requires an IID before rendering static CCW support."
        }
        val definition = CodeBlock.builder()
            .add("%T(\n", WINRT_CCW_DEFINITION_CLASS_NAME)
            .indent()
            .add("interfaceDefinitions = listOf(\n")
            .indent()
            .add("%T(\n", WINRT_INSPECTABLE_INTERFACE_DEFINITION_CLASS_NAME)
            .indent()
            .add("interfaceId = %T(%S),\n", GUID_CLASS_NAME, interfaceId.toString())
            .add(
                "methods = %L,\n",
                authoringCcwInterfaceMethodsCode(
                    plan,
                    plan,
                    semanticHelpers,
                    useInboundCallSites = true,
                ),
            )
            .unindent()
            .add("),\n")
            .unindent()
            .add("),\n")
            .add("defaultInterfaceId = %T(%S),\n", GUID_CLASS_NAME, interfaceId.toString())
            .add("runtimeClassName = null,\n")
            .unindent()
            .add(")")
            .build()
        val holder = TypeSpec.objectBuilder(projectedInterfaceCcwDefinitionHolderName(plan, supportOwnerIdentity))
            .addModifiers(KModifier.PRIVATE)
        return holder
            .addProperty(
                PropertySpec.builder("definition", WINRT_CCW_DEFINITION_CLASS_NAME)
                    .initializer(definition)
                    .build(),
            )
            .build()
    }

    private fun projectedInterfaceCcwRegisterFunction(
        plan: KotlinTypeProjectionPlan,
        supportOwnerIdentity: String?,
    ): FunSpec {
        val projectedType = projectionClassNameForQualifiedName(plan.type.qualifiedName)
        return FunSpec.builder(projectedInterfaceCcwRegisterFunctionName(plan.type.qualifiedName))
            .addCode(
                "%T.registerStaticCcwDefinition(%T::class, %L.definition)\n",
                COM_WRAPPERS_SUPPORT_CLASS_NAME,
                projectedType,
                projectedInterfaceCcwDefinitionHolderName(plan, supportOwnerIdentity),
            )
            .build()
    }

    private fun projectedInterfaceInboundCallSiteFunctions(
        plan: KotlinTypeProjectionPlan,
        semanticHelpers: WinRTMetadataSemanticHelpers,
    ): List<FunSpec> = plan.instanceMemberBindings
        .mapNotNull { binding ->
            inboundCallSiteFunctionForBinding(plan, plan, binding, semanticHelpers)
        }

    private fun inboundCallSiteFunctionForBinding(
        runtimeClassPlan: KotlinTypeProjectionPlan,
        interfacePlan: KotlinTypeProjectionPlan,
        binding: KotlinProjectionInstanceMemberBinding,
        semanticHelpers: WinRTMetadataSemanticHelpers,
    ): FunSpec? {
        val event = authoringCcwEventForBinding(interfacePlan.type, binding)
        if (event != null) return inboundEventCallSiteFunction(runtimeClassPlan, interfacePlan, binding, event)
        val plan = directInboundCallSitePlan(binding, interfacePlan.type.namespace, semanticHelpers) ?: return null
        return inboundCallSiteFunction(runtimeClassPlan, interfacePlan, binding, plan, semanticHelpers)
    }

    // C++/WinRT produce<T>::add_Event/remove_Event use their known pointer/token ABI directly.
    // Keep delegate decoding in the existing generator helper; the compiler owns the one HRESULT
    // boundary and result initialization. No rawArgs list or full managed callback host is needed.
    private fun inboundEventCallSiteFunction(
        runtimeClassPlan: KotlinTypeProjectionPlan,
        interfacePlan: KotlinTypeProjectionPlan,
        binding: KotlinProjectionInstanceMemberBinding,
        event: WinRTEventDefinition,
    ): FunSpec {
        val parameter = requireNotNull(binding.parameterBindings.singleOrNull()) {
            "Event accessor " + interfacePlan.type.qualifiedName + "." + binding.bindingName + " requires one parameter."
        }
        require(parameter.category == WinRTMetadataParameterCategory.In)
        val add = binding.bindingName.endsWith("_ADD_SLOT")
        val function = FunSpec.builder(inboundCallSiteFunctionName(runtimeClassPlan, interfacePlan, binding))
            .addModifiers(KModifier.PRIVATE)
            .addAnnotation(AnnotationSpec.builder(WINRT_PROJECTION_INBOUND_CALL_SITE_CLASS_NAME)
                .addMember("returnAbiType = %S", if (add) "kotlin.Long" else "kotlin.Unit")
                .build())
            .addParameter("value", projectionClassNameForQualifiedName(runtimeClassPlan.type.qualifiedName))
        if (add) {
            require(parameter.typeBinding.kind == KotlinProjectionAbiValueKind.Delegate)
            function.addParameter(ParameterSpec.builder("handlerPointer", RAW_ADDRESS_CLASS_NAME)
                .addAnnotation(AnnotationSpec.builder(WINRT_PROJECTION_PARAMETER_CLASS_NAME)
                    .addMember("abiType = %S", RAW_ADDRESS_CLASS_NAME.canonicalName).build())
                .build())
                .returns(Long::class)
                .addCode("val handler = %L\n", authoringCcwDecodeDelegateArgumentCode(
                    parameter.typeBinding, CodeBlock.of("handlerPointer")))
                .addCode("return value.add%L(handler).value.also { TODO(%S) }\n", event.name,
                    "Lowered while compiling the generated WinRT inbound CallSite")
        } else {
            function.addParameter(ParameterSpec.builder("token", Long::class)
                .addAnnotation(AnnotationSpec.builder(WINRT_PROJECTION_PARAMETER_CLASS_NAME)
                    .addMember("abiType = %S", "kotlin.Long").build())
                .build())
                .addCode("value.remove%L(%T(token))\n", event.name, EVENT_REGISTRATION_TOKEN_CLASS_NAME)
                .addCode("TODO(%S)\n", "Lowered while compiling the generated WinRT inbound CallSite")
        }
        return function.build()
    }

    private fun inboundCallSiteFunction(
        runtimeClassPlan: KotlinTypeProjectionPlan,
        interfacePlan: KotlinTypeProjectionPlan,
        binding: KotlinProjectionInstanceMemberBinding,
        callSitePlan: DirectInboundCallSitePlan,
        semanticHelpers: WinRTMetadataSemanticHelpers,
    ): FunSpec {
        val callPlan = callSitePlan.abiCallPlan
        val projectedType = projectionClassNameForQualifiedName(runtimeClassPlan.type.qualifiedName)
        val returnsUnit = callSitePlan.returnShape.kind == WinRTDirectInboundShapeKind.Unit
        val inboundAnnotation = AnnotationSpec.builder(WINRT_PROJECTION_INBOUND_CALL_SITE_CLASS_NAME)
            .addMember(
                "returnAbiType = %S",
                directInboundCallSiteAbiType(callSitePlan.returnShape, callPlan.returnBinding),
            )
            .build()
        return FunSpec.builder(inboundCallSiteFunctionName(runtimeClassPlan, interfacePlan, binding))
            .addModifiers(KModifier.PRIVATE)
            .addAnnotation(inboundAnnotation)
            .addParameter("value", projectedType)
            .apply {
                callPlan.parameterSlots.zip(callSitePlan.parameterShapes).forEachIndexed { index, (slot, shape) ->
                    val parameter = slot.binding
                    addParameter(
                        ParameterSpec.builder(
                            authoringCcwLocalParameterName(index),
                            directInboundCallSiteProjectedType(shape, parameter.typeBinding),
                        )
                            .addAnnotation(
                                AnnotationSpec.builder(WINRT_PROJECTION_PARAMETER_CLASS_NAME)
                                    .addMember(
                                        "abiType = %S",
                                        directInboundCallSiteAbiType(shape, parameter.typeBinding),
                                    )
                                    .build(),
                            )
                            .build(),
                    )
                }
            }
            .returns(
                if (returnsUnit) UNIT else directInboundCallSiteProjectedType(
                    callSitePlan.returnShape,
                    callPlan.returnBinding,
                ),
            )
            .addCode(
                CodeBlock.builder()
                    .apply {
                        val invocation = authoringCcwInvocationCode(
                            runtimeClassPlan,
                            interfacePlan.type,
                            binding,
                            semanticHelpers,
                        )
                        if (returnsUnit) {
                            add("%L\n", invocation)
                            add("TODO(%S)\n", "Lowered while compiling the generated WinRT inbound CallSite")
                        } else {
                            add(
                                "return (%L).also { TODO(%S) }\n",
                                invocation,
                                "Lowered while compiling the generated WinRT inbound CallSite",
                            )
                        }
                    }
                    .build(),
            )
            .build()
    }

    private fun projectedInterfaceCcwDefinitionHolderName(
        plan: KotlinTypeProjectionPlan,
        supportOwnerIdentity: String?,
    ): String = buildString {
        append("ProjectedInterfaceCcwDefinitionHolder_")
        append(plan.type.qualifiedName.replace('.', '_').replace('`', '_'))
        winRTSupportOwnerIdentifierSuffix(supportOwnerIdentity)?.let { ownerSuffix ->
            append('_')
            append(ownerSuffix)
        }
    }

    private fun inboundCallSiteFunctionName(
        runtimeClassPlan: KotlinTypeProjectionPlan,
        interfacePlan: KotlinTypeProjectionPlan,
        binding: KotlinProjectionInstanceMemberBinding,
    ): String = "invokeWinRTInbound_" + listOf(
        runtimeClassPlan.type.qualifiedName,
        interfacePlan.type.qualifiedName,
        binding.bindingName,
    ).joinToString("_") { identity ->
        identity.replace('.', '_').replace('`', '_').lowercase()
    }

    private fun renderAuthoringCcwFactories(
        inventory: WinRTMetadataProjectionInventory,
        plans: List<KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        authoredRuntimeClassNames: Set<String>,
        supportOwnerIdentity: String?,
    ): KotlinProjectionFile? {
        if (!inventory.helperOutputs.authoringMetadataTypeMappingHelperRequired) {
            return null
        }
        val ccwEntryTypeNames = authoringEntryTypeNames(inventory, authoredRuntimeClassNames)
        val entries = plans
            .filter { it.type.kind == WinRTTypeKind.RuntimeClass && it.type.qualifiedName in ccwEntryTypeNames }
            .filterNot { semanticHelpers.isStatic(it.type) }
        if (entries.isEmpty()) {
            return null
        }
        val fileBuilder = authoringSupportFileSpec("WinRTAuthoringCcwFactories")
            .addImport("io.github.composefluent.winrt.runtime", "abiLayout")
            .addImport("io.github.composefluent.winrt.runtime", "RawAddress")
        return renderCcwFile(fileBuilder) {
            val plansByQualifiedName = plans.associateBy { it.type.qualifiedName }
            entries.sortedBy { it.type.qualifiedName }.forEach { plan ->
                plan.type.implementedInterfaces
                    .map { implementation -> implementation.interfaceName.substringBefore('<') }
                    .distinct()
                    .sorted()
                    .filterNot(::isRuntimeAppendedAuthoringInterfaceName)
                    .map { interfaceName ->
                        plansByQualifiedName[interfaceName]
                            ?: throw IllegalArgumentException(
                                "Support renderer requires authored runtime class ${plan.type.qualifiedName} CCW interface $interfaceName to have a projection plan before rendering inbound CallSites.",
                            )
                    }
                    .forEach { interfacePlan ->
                        interfacePlan.instanceMemberBindings.forEach { binding ->
                            inboundCallSiteFunctionForBinding(plan, interfacePlan, binding, semanticHelpers)
                                ?.let(fileBuilder::addFunction)
                        }
                    }
                fileBuilder.addFunction(authoringCcwQueryInterfaceFunction(plan))
                fileBuilder.addType(
                    authoringCcwDefinitionHolder(
                        plan,
                        plansByQualifiedName,
                        semanticHelpers,
                        supportOwnerIdentity,
                    ),
                )
            }
            fileBuilder.addType(
                TypeSpec.objectBuilder("WinRTAuthoringCcwFactories")
                    .addModifiers(KModifier.INTERNAL)
                    .addFunction(authoringCcwFactoryRegisterFunction(entries, supportOwnerIdentity))
                    .build(),
            )
        }
    }

    private fun authoringCcwDefinitionHolder(
        plan: KotlinTypeProjectionPlan,
        plansByQualifiedName: Map<String, KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        supportOwnerIdentity: String?,
    ): TypeSpec {
        val defaultInterface = plan.defaultInterfaceName
        return TypeSpec.objectBuilder(authoringCcwDefinitionHolderName(plan, supportOwnerIdentity))
            .addModifiers(KModifier.PRIVATE)
            .addProperty(
                PropertySpec.builder("definition", WINRT_CCW_DEFINITION_CLASS_NAME)
                    .initializer(
                        authoringCcwDefinitionCode(
                            plan,
                            defaultInterface,
                            plansByQualifiedName,
                            semanticHelpers,
                        ),
                    )
                    .build(),
            )
            .build()
    }

    private fun authoringCcwDefinitionCode(
        plan: KotlinTypeProjectionPlan,
        defaultInterface: String?,
        plansByQualifiedName: Map<String, KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
    ): CodeBlock {
        val code = CodeBlock.builder()
        code.add("%T(\n", WINRT_CCW_DEFINITION_CLASS_NAME)
        code.indent()
        code.add("interfaceDefinitions = listOf(\n")
        code.indent()
        plan.type.implementedInterfaces
            .map { it.interfaceName }
            .distinct()
            .sorted()
            .filterNot(::isRuntimeAppendedAuthoringInterfaceName)
            .forEach { interfaceName ->
                val rawInterfaceName = interfaceName.substringBefore('<')
                val interfacePlan = plansByQualifiedName[rawInterfaceName]
                    ?: throw IllegalArgumentException(
                        "Support renderer requires authored runtime class ${plan.type.qualifiedName} CCW interface $rawInterfaceName to have a projection plan before rendering authoring CCW definitions.",
                    )
                code.add("%T(\n", WINRT_INSPECTABLE_INTERFACE_DEFINITION_CLASS_NAME)
                code.indent()
                code.add("interfaceId = %L,\n", authoringInterfaceIdCode(interfaceName, plan))
                code.add(
                    "methods = %L,\n",
                    authoringCcwInterfaceMethodsCode(
                        plan,
                        interfacePlan,
                        semanticHelpers,
                        useInboundCallSites = true,
                    ),
                )
                code.unindent()
                code.add("),\n")
            }
        code.unindent()
        code.add("),\n")
        code.add(
            "defaultInterfaceId = %L,\n",
            defaultInterface
                ?.let { authoringInterfaceIdCode(it, plan) }
                ?: CodeBlock.of("%T.IInspectable", IID_CLASS_NAME),
        )
        code.add("runtimeClassName = %S,\n", plan.type.qualifiedName)
        code.add(
            "queryInterfaceFallback = { obj, requestedInterfaceId -> %L(obj, requestedInterfaceId) },\n",
            authoringCcwQueryInterfaceFunctionName(plan),
        )
        code.unindent()
        code.add(")\n")
        return code.build()
    }

    private fun authoringInterfaceIdCode(
        interfaceName: String,
        ownerPlan: KotlinTypeProjectionPlan,
    ): CodeBlock {
        val rawInterfaceName = interfaceName.substringBefore('<')
        runtimeAppendedAuthoringInterfaceIdCode(rawInterfaceName)?.let { return it }
        if ('<' !in interfaceName) {
            return CodeBlock.of("%T.Metadata.IID", projectionClassNameForQualifiedName(rawInterfaceName))
        }
        val binding = typeRenderer.renderAbiTypeBinding(
            typeName = interfaceName,
            typesByQualifiedName = ownerPlan.typesByQualifiedName,
            currentNamespace = ownerPlan.type.namespace,
        )
        val signature = typeRenderer.abiTypeSignature(binding)
            ?: throw IllegalArgumentException(
                "Support renderer requires authored interface $interfaceName to have a renderable type signature before rendering authoring support interface IDs.",
            )
        return CodeBlock.of("%T.createFromSignature(%L)", PARAMETERIZED_INTERFACE_ID_CLASS_NAME, signature)
    }

    private fun isRuntimeAppendedAuthoringInterfaceName(interfaceName: String): Boolean =
        interfaceName.substringBefore('<') == WINDOWS_FOUNDATION_ISTRINGABLE_TYPE_NAME

    private fun runtimeAppendedAuthoringInterfaceIdCode(rawInterfaceName: String): CodeBlock? =
        when (rawInterfaceName) {
            WINDOWS_FOUNDATION_ISTRINGABLE_TYPE_NAME -> CodeBlock.of("%T.IStringable", IID_CLASS_NAME)
            else -> null
        }

    private fun authoringCcwQueryInterfaceFunction(plan: KotlinTypeProjectionPlan): FunSpec {
        return FunSpec.builder(authoringCcwQueryInterfaceFunctionName(plan))
            .addModifiers(KModifier.PRIVATE)
            .addParameter("value", ANY)
            .addParameter("requestedInterfaceId", GUID_CLASS_NAME)
            .returns(RAW_ADDRESS_CLASS_NAME.copy(nullable = true))
            .addCode(
                CodeBlock.of(
                    """
                    if (requestedInterfaceId == %T.IUnknown ||
                        requestedInterfaceId == %T.IInspectable ||
                        requestedInterfaceId == %T.IWeakReferenceSource) {
                        return null
                    }
                    val winRTObject = value as? %T ?: return null
                    return winRTObject.nativeObject
                        .tryQueryInterface(requestedInterfaceId)
                        ?.use { queried -> queried.acquireOwnedPointer().asRawAddress() }
                    """.trimIndent() + "\n",
                    IID_CLASS_NAME,
                    IID_CLASS_NAME,
                    IID_CLASS_NAME,
                    IWINRT_OBJECT_CLASS_NAME,
                ),
            )
            .build()
    }

    private fun authoringCcwInterfaceMethodsCode(
        runtimeClassPlan: KotlinTypeProjectionPlan,
        interfacePlan: KotlinTypeProjectionPlan,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        useInboundCallSites: Boolean = false,
    ): CodeBlock {
        if (interfacePlan.instanceMemberBindings.isEmpty()) {
            return CodeBlock.of("emptyList()")
        }
        val slotOrder = interfacePlan.abiSlotBindings.associate { it.constantName to it.slot }
        interfacePlan.instanceMemberBindings.forEach { binding ->
            require(slotOrder.containsKey(binding.slotConstantName)) {
                "Support renderer requires authored CCW binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to carry ABI slot metadata before rendering authoring CCW definitions."
            }
            require(
                authoredCcwBindingHasMemberBody(interfacePlan.type, binding),
            ) {
                "Support renderer requires authored CCW binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to map to an authored method, property, or event body before rendering authoring CCW definitions."
            }
        }
        val methods = interfacePlan.instanceMemberBindings.sortedWith(
            compareBy<KotlinProjectionInstanceMemberBinding> { slotOrder.getValue(it.slotConstantName) }
                .thenBy { it.bindingName },
        )
        val code = CodeBlock.builder()
        code.add("listOf(\n")
        code.indent()
        methods.forEach { binding ->
            code.add("%T(\n", WINRT_INSPECTABLE_METHOD_DEFINITION_CLASS_NAME)
            code.indent()
            code.add("signature = %L,\n", authoringCcwMethodSignatureCode(binding))
            val event = authoringCcwEventForBinding(interfacePlan.type, binding)
            val inboundCallSitePlan = if (event != null) null else directInboundCallSitePlan(
                binding,
                interfacePlan.type.namespace,
                semanticHelpers,
            )
            if (useInboundCallSites && (event != null || inboundCallSitePlan != null)) {
                code.add(
                    "abiEntryPoint = %M(::%L),\n",
                    WINRT_PROJECTION_INBOUND_ENTRY_POINT_FUNCTION_NAME,
                    inboundCallSiteFunctionName(runtimeClassPlan, interfacePlan, binding),
                )
            } else {
                code.add("managedHandler = { managedValue, rawArgs ->\n")
                code.indent()
                code.add(
                    "val value = managedValue as %T\n",
                    projectionClassNameForQualifiedName(runtimeClassPlan.type.qualifiedName),
                )
                code.add(
                    "%L",
                    authoringCcwMethodHandlerCode(
                        runtimeClassPlan = runtimeClassPlan,
                        interfacePlan = interfacePlan,
                        binding = binding,
                        event = event,
                        semanticHelpers = semanticHelpers,
                    ),
                )
                code.unindent()
                code.add("},\n")
            }
            code.unindent()
            code.add("),\n")
        }
        code.unindent()
        code.add(")")
        return code.build()
    }

    private fun directInboundCallSitePlan(
        binding: KotlinProjectionInstanceMemberBinding,
        currentNamespace: String,
        semanticHelpers: WinRTMetadataSemanticHelpers,
    ): DirectInboundCallSitePlan? {
        if (binding.parameterBindings.any { parameter ->
                parameter.category != WinRTMetadataParameterCategory.In
            }
        ) {
            return null
        }
        val returnShape = semanticHelpers.directInboundShapeDescriptor(
            type = WinRTTypeRef.fromDisplayName(binding.returnBinding.resolvedTypeName),
            currentNamespace = currentNamespace,
            allowUnit = true,
        ) ?: return null
        val parameterShapes = binding.parameterBindings.map { parameter ->
            semanticHelpers.directInboundShapeDescriptor(
                type = WinRTTypeRef.fromDisplayName(parameter.typeBinding.resolvedTypeName),
                currentNamespace = currentNamespace,
            ) ?: return null
        }
        val callPlan = typeRenderer.buildAbiCallPlan(binding) ?: return null
        if (callPlan.parameterSlots.size != parameterShapes.size ||
            callPlan.parameterSlots.zip(parameterShapes).any { (slot, shape) ->
                !slot.recipePlan.supportsDirectInboundArgument(shape.kind)
            }
        ) {
            return null
        }
        val returnRecipePlan = callPlan.returnRecipePlan
        if (returnShape.kind == WinRTDirectInboundShapeKind.Unit) {
            if (returnRecipePlan != null) return null
        } else if (returnRecipePlan?.supportsDirectInboundResult(returnShape.kind) != true) {
            return null
        }
        return DirectInboundCallSitePlan(
            abiCallPlan = callPlan,
            returnShape = returnShape,
            parameterShapes = parameterShapes,
        )
    }

    private data class DirectInboundCallSitePlan(
        val abiCallPlan: KotlinProjectionAbiCallPlan,
        val returnShape: WinRTDirectInboundShapeDescriptor,
        val parameterShapes: List<WinRTDirectInboundShapeDescriptor>,
    )

    private fun KotlinProjectionCallSiteRecipePlan.supportsDirectInboundArgument(
        shapeKind: WinRTDirectInboundShapeKind,
    ): Boolean = recipe.supportsDirectInboundStorage(shapeKind) && outputCodecs.isEmpty()

    private fun KotlinProjectionCallSiteRecipePlan.supportsDirectInboundResult(
        shapeKind: WinRTDirectInboundShapeKind,
    ): Boolean = recipe.supportsDirectInboundStorage(shapeKind) &&
            inputFactory == null &&
            inputCodec == null &&
            recipe.callables?.createMarshaler.isNullOrEmpty()

    private fun WinRTProjectionCallSiteRecipe.supportsDirectInboundStorage(
        shapeKind: WinRTDirectInboundShapeKind,
    ): Boolean {
        if (abiCarriers.size != 1) return false
        return when (shapeKind) {
            WinRTDirectInboundShapeKind.Value -> kind == WinRTProjectionCallSiteRecipeKind.VALUE
            WinRTDirectInboundShapeKind.Enum -> kind == WinRTProjectionCallSiteRecipeKind.ENUM
            WinRTDirectInboundShapeKind.Projection ->
                kind == WinRTProjectionCallSiteRecipeKind.PROJECTION &&
                children.singleOrNull()?.kind == WinRTProjectionCallSiteRecipeKind.COM_REFERENCE
            WinRTDirectInboundShapeKind.Unit -> false
        }
    }

    private fun directInboundCallSiteAbiType(
        shape: WinRTDirectInboundShapeDescriptor,
        binding: KotlinProjectionAbiTypeBinding,
    ): String = when (shape.kind) {
        WinRTDirectInboundShapeKind.Value -> typeRenderer.resolveValueTypeName(binding).toString()
        WinRTDirectInboundShapeKind.Enum,
        WinRTDirectInboundShapeKind.Projection -> shape.abiTypeName
        WinRTDirectInboundShapeKind.Unit -> UNIT.toString()
    }

    private fun directInboundCallSiteProjectedType(
        shape: WinRTDirectInboundShapeDescriptor,
        binding: KotlinProjectionAbiTypeBinding,
    ): TypeName =
        typeRenderer.resolveValueTypeName(shape.projectedType.typeName)
            .copy(nullable = binding.isNullableAbiTypeName)

    private fun authoredCcwBindingHasMemberBody(
        interfaceType: WinRTTypeDefinition,
        binding: KotlinProjectionInstanceMemberBinding,
    ): Boolean =
        interfaceType.events.any { event ->
            binding.bindingName == "${event.name.uppercase()}_ADD_SLOT" ||
                binding.bindingName == "${event.name.uppercase()}_REMOVE_SLOT"
        } ||
            interfaceType.methods
                .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
                .any { method -> binding.bindingName == method.abiSlotConstantName(interfaceType.methods) } ||
            interfaceType.properties.any { property ->
                binding.bindingName == "${property.name.uppercase()}_GETTER_SLOT" ||
                    binding.bindingName == "${property.name.uppercase()}_SETTER_SLOT"
            }

    private fun authoringCcwMethodSignatureCode(binding: KotlinProjectionInstanceMemberBinding): CodeBlock {
        val explicitKinds = binding.parameterBindings.flatMap(::authoringCcwParameterAbiValueKindCodes) +
            authoringCcwReturnAbiValueKindCodes(binding.returnBinding)
        return if (explicitKinds.isEmpty()) {
            CodeBlock.of("%T()", COM_METHOD_SIGNATURE_CLASS_NAME)
        } else {
            CodeBlock.builder()
                .add("%T.of(", COM_METHOD_SIGNATURE_CLASS_NAME)
                .apply {
                    explicitKinds.forEachIndexed { index, kind ->
                        if (index > 0) {
                            add(", ")
                        }
                        add("%L", kind)
                    }
                }
                .add(")")
                .build()
        }
    }

    private fun authoringCcwParameterAbiValueKindCodes(parameter: KotlinProjectionAbiParameterBinding): List<CodeBlock> =
        if (parameter.typeBinding.kind == KotlinProjectionAbiValueKind.Array) {
            when (parameter.category) {
                WinRTMetadataParameterCategory.PassArray,
                WinRTMetadataParameterCategory.FillArray -> listOf(
                    CodeBlock.of("%T.Int32", COM_ABI_VALUE_KIND_CLASS_NAME),
                    CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME),
                )
                WinRTMetadataParameterCategory.ReceiveArray -> listOf(
                    CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME),
                    CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME),
                )
                else -> listOf(CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME))
            }
        } else if (parameter.category == WinRTMetadataParameterCategory.Out ||
            parameter.category == WinRTMetadataParameterCategory.Ref
        ) {
            listOf(CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME))
        } else {
            listOf(authoringCcwAbiValueKindCode(parameter.typeBinding))
        }

    private fun authoringCcwReturnAbiValueKindCodes(binding: KotlinProjectionAbiTypeBinding): List<CodeBlock> =
        when (binding.kind) {
            KotlinProjectionAbiValueKind.Unit -> emptyList()
            KotlinProjectionAbiValueKind.Array -> listOf(
                CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME),
                CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME),
            )
            else -> listOf(CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME))
        }

    private fun authoringCcwAbiValueKindCode(binding: KotlinProjectionAbiTypeBinding): CodeBlock = when (binding.kind) {
        KotlinProjectionAbiValueKind.Boolean,
        KotlinProjectionAbiValueKind.Int8,
        KotlinProjectionAbiValueKind.UInt8 -> CodeBlock.of("%T.Int8", COM_ABI_VALUE_KIND_CLASS_NAME)
        KotlinProjectionAbiValueKind.Int16,
        KotlinProjectionAbiValueKind.UInt16,
        KotlinProjectionAbiValueKind.Char16 -> CodeBlock.of("%T.Int16", COM_ABI_VALUE_KIND_CLASS_NAME)
        KotlinProjectionAbiValueKind.Int32,
        KotlinProjectionAbiValueKind.UInt32 -> CodeBlock.of("%T.Int32", COM_ABI_VALUE_KIND_CLASS_NAME)
        KotlinProjectionAbiValueKind.Int64,
        KotlinProjectionAbiValueKind.UInt64 -> CodeBlock.of("%T.Int64", COM_ABI_VALUE_KIND_CLASS_NAME)
        KotlinProjectionAbiValueKind.Float -> CodeBlock.of("%T.Float", COM_ABI_VALUE_KIND_CLASS_NAME)
        KotlinProjectionAbiValueKind.Double -> CodeBlock.of("%T.Double", COM_ABI_VALUE_KIND_CLASS_NAME)
        KotlinProjectionAbiValueKind.Enum ->
            binding.enumUnderlyingType?.let(::integralComAbiValueKindCode)
                ?: CodeBlock.of("%T.Int32", COM_ABI_VALUE_KIND_CLASS_NAME)
        KotlinProjectionAbiValueKind.Struct ->
            if (binding.resolvedTypeName == "Windows.Foundation.EventRegistrationToken") {
                CodeBlock.of("%T.Int64", COM_ABI_VALUE_KIND_CLASS_NAME)
            } else customStructAbi(binding)
                ?.let(::authoringCcwCustomStructAbiValueKindCode)
                ?: typeRenderer.nativeStructClassName(binding)
                    ?.let { structType -> CodeBlock.of("%T.Struct(%T.Metadata.layout.abiLayout)", COM_ABI_VALUE_KIND_CLASS_NAME, structType) }
                ?: CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME)
        else -> CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME)
    }

    private fun authoringCcwCustomStructAbiValueKindCode(customAbi: KotlinProjectionCustomStructAbi): CodeBlock =
        customAbi.abiArgumentKind
            ?.let(::authoringCcwComArgumentKindCode)
            ?: customAbi.abiLayoutExpression
                ?.let { layout -> CodeBlock.of("%T.Struct(%L)", COM_ABI_VALUE_KIND_CLASS_NAME, layout) }
            ?: CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME)

    private fun authoringCcwComArgumentKindCode(kind: KotlinProjectionComArgumentKind): CodeBlock =
        when (kind) {
            KotlinProjectionComArgumentKind.Pointer -> CodeBlock.of("%T.Pointer", COM_ABI_VALUE_KIND_CLASS_NAME)
            KotlinProjectionComArgumentKind.Int8 -> CodeBlock.of("%T.Int8", COM_ABI_VALUE_KIND_CLASS_NAME)
            KotlinProjectionComArgumentKind.Int16 -> CodeBlock.of("%T.Int16", COM_ABI_VALUE_KIND_CLASS_NAME)
            KotlinProjectionComArgumentKind.Int32 -> CodeBlock.of("%T.Int32", COM_ABI_VALUE_KIND_CLASS_NAME)
            KotlinProjectionComArgumentKind.Int64 -> CodeBlock.of("%T.Int64", COM_ABI_VALUE_KIND_CLASS_NAME)
            KotlinProjectionComArgumentKind.Float -> CodeBlock.of("%T.Float", COM_ABI_VALUE_KIND_CLASS_NAME)
            KotlinProjectionComArgumentKind.Double -> CodeBlock.of("%T.Double", COM_ABI_VALUE_KIND_CLASS_NAME)
        }

    private fun authoringCcwMethodHandlerCode(
        runtimeClassPlan: KotlinTypeProjectionPlan,
        interfacePlan: KotlinTypeProjectionPlan,
        binding: KotlinProjectionInstanceMemberBinding,
        event: WinRTEventDefinition?,
        semanticHelpers: WinRTMetadataSemanticHelpers,
    ): CodeBlock {
        return if (event != null) {
            authoringCcwEventHandlerCode(event, binding)
        } else if (authoredCcwBindingIsSupported(typeRenderer, interfacePlan.type, binding)) {
            authoringCcwOrdinaryMemberHandlerCode(runtimeClassPlan, interfacePlan, binding, semanticHelpers)
        } else {
            val reason = authoredCcwBindingUnsupportedReason(typeRenderer, interfacePlan.type, binding)
                ?: "unsupported authored ABI shape"
            error(
                "Support renderer requires authored CCW binding ${interfacePlan.type.qualifiedName}.${binding.bindingName} to be validated before rendering authoring CCW definitions; unsupported $reason.",
            )
        }
    }
    private fun authoringCcwEventHandlerCode(
        event: WinRTEventDefinition,
        binding: KotlinProjectionInstanceMemberBinding,
    ): CodeBlock {
        val code = CodeBlock.builder()
        code.add("try {\n")
        code.indent()
        if (binding.bindingName.endsWith("_ADD_SLOT")) {
            val handlerParameter = binding.parameterBindings.singleOrNull()
            if (handlerParameter == null) {
                code.add("%T.E_INVALIDARG.value\n", KNOWN_HRESULTS_CLASS_NAME)
            } else {
                code.add(
                    "val handler = %L\n",
                    authoringCcwDecodeDelegateArgumentCode(
                        binding = handlerParameter.typeBinding,
                        index = 0,
                    ),
                )
                code.add("val token = value.add%L(handler)\n", event.name)
                code.add("%T.Metadata.copyTo(token, rawArgs[1] as %T)\n", EVENT_REGISTRATION_TOKEN_CLASS_NAME, RAW_ADDRESS_CLASS_NAME)
                code.add("%T.S_OK.value\n", KNOWN_HRESULTS_CLASS_NAME)
            }
        } else {
            code.add("value.remove%L(%T(rawArgs[0] as Long))\n", event.name, EVENT_REGISTRATION_TOKEN_CLASS_NAME)
            code.add("%T.S_OK.value\n", KNOWN_HRESULTS_CLASS_NAME)
        }
        code.unindent()
        code.add("} catch (error: %T) {\n", Throwable::class.asClassName())
        code.indent()
        code.add("%T.setErrorInfo(error)\n", EXCEPTION_HELPERS_CLASS_NAME)
        code.add("%T.hResultFromException(error).value\n", EXCEPTION_HELPERS_CLASS_NAME)
        code.unindent()
        code.add("}\n")
        return code.build()
    }

    private fun authoringCcwOrdinaryMemberHandlerCode(
        runtimeClassPlan: KotlinTypeProjectionPlan,
        interfacePlan: KotlinTypeProjectionPlan,
        binding: KotlinProjectionInstanceMemberBinding,
        semanticHelpers: WinRTMetadataSemanticHelpers,
    ): CodeBlock {
        val interfaceType = interfacePlan.type
        val receiveArrayParameterName = authoringCcwReceiveArrayReturnParameter(interfaceType, binding)?.name
        val code = CodeBlock.builder()
        code.add("try {\n")
        code.indent()
        binding.parameterBindings.forEachIndexed { index, parameter ->
            if (parameter.name == receiveArrayParameterName) {
                return@forEachIndexed
            }
            code.add(
                "val %L = %L\n",
                authoringCcwLocalParameterName(index),
                authoringCcwDecodeArgumentCode(parameter, authoringCcwParameterRawIndex(binding.parameterBindings, index)),
            )
        }
        val invocation = authoringCcwInvocationCode(runtimeClassPlan, interfaceType, binding, semanticHelpers)
        val returnBinding = authoringCcwProjectedReturnBinding(interfacePlan, binding) ?: binding.returnBinding
        if (returnBinding.kind == KotlinProjectionAbiValueKind.Unit) {
            code.add("%L\n", invocation)
            binding.parameterBindings.forEachIndexed { index, parameter ->
                authoringCcwPostInvocationParameterCode(
                    parameter,
                    authoringCcwParameterRawIndex(binding.parameterBindings, index),
                    authoringCcwLocalParameterName(index),
                )
                    ?.let { postInvocation -> code.add("%L\n", postInvocation) }
            }
            code.add("%T.S_OK.value\n", KNOWN_HRESULTS_CLASS_NAME)
        } else {
            code.add("val __result = %L\n", invocation)
            binding.parameterBindings.forEachIndexed { index, parameter ->
                authoringCcwPostInvocationParameterCode(
                    parameter,
                    authoringCcwParameterRawIndex(binding.parameterBindings, index),
                    authoringCcwLocalParameterName(index),
                )
                    ?.let { postInvocation -> code.add("%L\n", postInvocation) }
            }
            if (returnBinding.kind == KotlinProjectionAbiValueKind.Array) {
                val returnRawIndex = receiveArrayParameterName?.let { name ->
                    val parameterIndex = binding.parameterBindings.indexOfFirst { parameter -> parameter.name == name }
                    if (parameterIndex >= 0) authoringCcwParameterRawIndex(binding.parameterBindings, parameterIndex) else null
                } ?: authoringCcwAbiArgumentCount(binding.parameterBindings)
                code.add(
                    "%L\n",
                    authoringCcwWriteArrayReturnCode(
                        returnBinding,
                        "rawArgs[$returnRawIndex] as RawAddress",
                        "rawArgs[${returnRawIndex + 1}] as RawAddress",
                        "__result",
                    ),
                )
            } else {
                val returnRawIndex = authoringCcwAbiArgumentCount(binding.parameterBindings)
                code.add("%L\n", authoringCcwWriteReturnCode(returnBinding, "rawArgs[$returnRawIndex] as RawAddress", "__result"))
            }
            code.add("%T.S_OK.value\n", KNOWN_HRESULTS_CLASS_NAME)
        }
        code.unindent()
        code.add("} catch (error: %T) {\n", Throwable::class.asClassName())
        code.indent()
        code.add("%T.setErrorInfo(error)\n", EXCEPTION_HELPERS_CLASS_NAME)
        code.add("%T.hResultFromException(error).value\n", EXCEPTION_HELPERS_CLASS_NAME)
        code.unindent()
        code.add("}\n")
        return code.build()
    }

    private fun authoringCcwProjectedReturnBinding(
        interfacePlan: KotlinTypeProjectionPlan,
        binding: KotlinProjectionInstanceMemberBinding,
    ): KotlinProjectionAbiTypeBinding? {
        val interfaceType = interfacePlan.type
        interfaceType.methods
            .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
            .firstOrNull { method -> binding.bindingName == method.abiSlotConstantName(interfaceType.methods) }
            ?.let { method ->
                method.receiveArrayResultParameter()?.let { receiveArrayParameter ->
                    return planner.classifyAbiTypeBinding(receiveArrayParameter.typeName, interfaceType.namespace, interfacePlan.typesByQualifiedName)
                }
                return planner.classifyAbiTypeBinding(method.returnTypeName, interfaceType.namespace, interfacePlan.typesByQualifiedName)
            }
        interfaceType.properties.firstOrNull { property ->
            binding.bindingName == "${property.name.uppercase()}_GETTER_SLOT"
        }?.let { property ->
            return planner.classifyAbiTypeBinding(property.typeName, interfaceType.namespace, interfacePlan.typesByQualifiedName)
        }
        return null
    }

    private fun authoringCcwInvocationCode(
        runtimeClassPlan: KotlinTypeProjectionPlan,
        interfaceType: WinRTTypeDefinition,
        binding: KotlinProjectionInstanceMemberBinding,
        semanticHelpers: WinRTMetadataSemanticHelpers,
    ): CodeBlock {
        interfaceType.methods
            .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
            .firstOrNull { method -> binding.bindingName == method.abiSlotConstantName(interfaceType.methods) }
            ?.let { method ->
                val receiveArrayParameterName = method.receiveArrayResultParameter()?.name
                val requiresAuthoringInvokeBridge =
                    runtimeClassPlan.requiresAuthoringInvokeBridge(binding.slotInterfaceQualifiedName)
                val targetMethodName = if (requiresAuthoringInvokeBridge) {
                    authoringInvokeBridgeName(method)
                } else {
                    method.projectedMethodName()
                }
                val target = authoringCcwInvocationTargetCode(
                    runtimeClassPlan = runtimeClassPlan,
                    interfaceType = interfaceType,
                    requiresAuthoringInvokeBridge = requiresAuthoringInvokeBridge,
                    semanticHelpers = semanticHelpers,
                )
                return CodeBlock.builder()
                    .add("%L.%L(", target, targetMethodName)
                    .apply {
                        binding.parameterBindings
                            .withIndex()
                            .filterNot { (_, parameter) -> parameter.name == receiveArrayParameterName }
                            .forEachIndexed { argumentIndex, (parameterIndex, _) ->
                                if (argumentIndex > 0) {
                                    add(", ")
                                }
                                add("%L", authoringCcwLocalParameterName(parameterIndex))
                            }
                    }
                    .add(")")
                    .build()
            }
        interfaceType.properties.firstOrNull { property ->
            binding.bindingName == "${property.name.uppercase()}_GETTER_SLOT" ||
                binding.bindingName == "${property.name.uppercase()}_SETTER_SLOT"
        }?.let { property ->
            val propertyName = property.name.replaceFirstChar(Char::lowercase)
            return if (binding.bindingName.endsWith("_GETTER_SLOT")) {
                CodeBlock.of("value.%L", propertyName)
            } else {
                val parameterIndex = binding.parameterBindings.indexOf(binding.parameterBindings.single())
                CodeBlock.of("value.%L = %L", propertyName, authoringCcwLocalParameterName(parameterIndex))
            }
        }
        return CodeBlock.of("error(%S)", "No authored member body for ${interfaceType.qualifiedName}.${binding.bindingName}")
    }

    private fun authoringCcwInvocationTargetCode(
        runtimeClassPlan: KotlinTypeProjectionPlan,
        interfaceType: WinRTTypeDefinition,
        requiresAuthoringInvokeBridge: Boolean,
        semanticHelpers: WinRTMetadataSemanticHelpers,
    ): CodeBlock {
        if (!requiresAuthoringInvokeBridge) {
            return CodeBlock.of("value")
        }
        val bridgeOwner = semanticHelpers.getExclusiveToType(interfaceType)
            ?.takeUnless { owner -> owner.qualifiedName == runtimeClassPlan.type.qualifiedName }
            ?: return CodeBlock.of("value")
        return CodeBlock.of(
            "(value as %T)",
            projectionClassNameForQualifiedName(bridgeOwner.qualifiedName),
        )
    }

    private fun KotlinTypeProjectionPlan.requiresAuthoringInvokeBridge(interfaceName: String): Boolean {
        val rawName = interfaceName.substringBefore('<').removeSuffix("?")
        val qualifiedName = if ('.' in rawName) rawName else "${type.namespace}.$rawName"
        fun matches(candidate: String): Boolean {
            val candidateRawName = candidate.substringBefore('<').removeSuffix("?")
            return candidateRawName == rawName || candidateRawName == qualifiedName
        }
        return classMemberMergeDescriptor
            ?.interfaceDescriptors
            ?.any { descriptor ->
                matches(descriptor.interfaceTypeName) &&
                    (descriptor.isOverridableInterface || descriptor.isProtectedInterface)
            } == true ||
            type.implementedInterfaces.any { implementation ->
                matches(implementation.interfaceName) && implementation.isOverridable
            }
    }

    private fun authoringCcwReceiveArrayReturnParameter(
        interfaceType: WinRTTypeDefinition,
        binding: KotlinProjectionInstanceMemberBinding,
    ): io.github.composefluent.winrt.metadata.WinRTParameterDefinition? =
        interfaceType.methods
            .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
            .firstOrNull { method -> binding.bindingName == method.abiSlotConstantName(interfaceType.methods) }
            ?.receiveArrayResultParameter()

    private fun authoringCcwAbiArgumentCount(parameters: List<KotlinProjectionAbiParameterBinding>): Int =
        parameters.sumOf(::authoringCcwAbiArgumentCount)

    private fun authoringCcwAbiArgumentCount(parameter: KotlinProjectionAbiParameterBinding): Int =
        if (parameter.typeBinding.kind == KotlinProjectionAbiValueKind.Array) 2 else 1

    private fun authoringCcwParameterRawIndex(
        parameters: List<KotlinProjectionAbiParameterBinding>,
        parameterIndex: Int,
    ): Int =
        parameters.take(parameterIndex).sumOf(::authoringCcwAbiArgumentCount)

    private fun authoringCcwLocalParameterName(parameterIndex: Int): String =
        "__arg$parameterIndex"

    private fun authoringCcwDecodeArgumentCode(
        parameter: KotlinProjectionAbiParameterBinding,
        rawIndex: Int,
    ): CodeBlock =
        when {
            parameter.typeBinding.kind == KotlinProjectionAbiValueKind.Array ->
                authoringCcwDecodeArrayArgumentCode(parameter, rawIndex)
            parameter.category == WinRTMetadataParameterCategory.Out ->
                CodeBlock.of(
                    "%T<%T>()",
                    WINRT_OUT_CLASS_NAME,
                    typeRenderer.resolveValueTypeName(parameter.typeBinding),
                )
            else -> authoringCcwDecodeArgumentCode(parameter.typeBinding, rawIndex)
        }

    private fun authoringCcwDecodeArgumentCode(
        binding: KotlinProjectionAbiTypeBinding,
        index: Int,
    ): CodeBlock = when (binding.kind) {
        KotlinProjectionAbiValueKind.String -> CodeBlock.of("%T.fromAbi(rawArgs[%L] as %T)", NATIVE_STRING_MARSHALER_CLASS_NAME, index, RAW_ADDRESS_CLASS_NAME)
        KotlinProjectionAbiValueKind.Boolean -> CodeBlock.of("(rawArgs[%L] as Byte).toInt() != 0", index)
        KotlinProjectionAbiValueKind.Int8 -> CodeBlock.of("rawArgs[%L] as Byte", index)
        KotlinProjectionAbiValueKind.UInt8 -> CodeBlock.of("(rawArgs[%L] as Byte).toUByte()", index)
        KotlinProjectionAbiValueKind.Int16 -> CodeBlock.of("rawArgs[%L] as Short", index)
        KotlinProjectionAbiValueKind.UInt16 -> CodeBlock.of("(rawArgs[%L] as Short).toUShort()", index)
        KotlinProjectionAbiValueKind.Int32 -> CodeBlock.of("rawArgs[%L] as Int", index)
        KotlinProjectionAbiValueKind.UInt32 -> CodeBlock.of("(rawArgs[%L] as Int).toUInt()", index)
        KotlinProjectionAbiValueKind.Int64 -> CodeBlock.of("rawArgs[%L] as Long", index)
        KotlinProjectionAbiValueKind.UInt64 -> CodeBlock.of("(rawArgs[%L] as Long).toULong()", index)
        KotlinProjectionAbiValueKind.Float -> CodeBlock.of("rawArgs[%L] as Float", index)
        KotlinProjectionAbiValueKind.Double -> CodeBlock.of("rawArgs[%L] as Double", index)
        KotlinProjectionAbiValueKind.Char16 -> CodeBlock.of("(rawArgs[%L] as Short).toInt().toChar()", index)
        KotlinProjectionAbiValueKind.GuidValue -> CodeBlock.of("%T.readGuid(rawArgs[%L] as %T)", PLATFORM_ABI_CLASS_NAME, index, RAW_ADDRESS_CLASS_NAME)
        KotlinProjectionAbiValueKind.Enum -> CodeBlock.of(
            "%T.Metadata.fromAbi(%L)",
            typeRenderer.resolveTypeName(binding.resolvedTypeName),
            authoringCcwDecodeEnumRawCode(binding, index),
        )
        KotlinProjectionAbiValueKind.Struct ->
            customStructAbi(binding)?.let { customAbi ->
                authoringCcwDecodeCustomStructArgumentCode(binding, customAbi, index)
            } ?: if (binding.resolvedTypeName == "Windows.Foundation.EventRegistrationToken") {
                CodeBlock.of("%T(rawArgs[%L] as Long)", EVENT_REGISTRATION_TOKEN_CLASS_NAME, index)
            } else {
                val structType = typeRenderer.nativeStructClassName(binding)
                if (structType == null) {
                    CodeBlock.of("error(%S)", "Unsupported authored ABI struct argument ${binding.describeAbiKind()}")
                } else {
                    CodeBlock.of("%T.Metadata.fromAbi(rawArgs[%L] as %T)", structType, index, RAW_ADDRESS_CLASS_NAME)
                }
            }
        KotlinProjectionAbiValueKind.Object -> CodeBlock.of("%T.fromAbi(rawArgs[%L] as %T)", WINRT_OBJECT_MARSHALLER_CLASS_NAME, index, RAW_ADDRESS_CLASS_NAME)
        KotlinProjectionAbiValueKind.PropertyValue -> CodeBlock.of("%T.tryFromBorrowedAbi(rawArgs[%L] as %T)", WINRT_PROPERTY_VALUE_PROJECTION_CLASS_NAME, index, RAW_ADDRESS_CLASS_NAME)
        KotlinProjectionAbiValueKind.ProjectedInterface ->
            customObjectAbi(binding)?.let { authoringCcwDecodeCustomObjectArgumentCode(binding, it, index) }
                ?: authoringCcwDecodeProjectedInterfaceArgumentCode(binding, index)
        KotlinProjectionAbiValueKind.ProjectedRuntimeClass ->
            customObjectAbi(binding)?.let { authoringCcwDecodeCustomObjectArgumentCode(binding, it, index) }
                ?: authoringCcwDecodeProjectedRuntimeClassArgumentCode(binding, index)
        KotlinProjectionAbiValueKind.Delegate -> authoringCcwDecodeDelegateArgumentCode(binding, index)
        KotlinProjectionAbiValueKind.GenericParameter -> CodeBlock.of(
            "%T.fromAbi<%T>(rawArgs[%L] as %T)",
            WINRT_GENERIC_PARAMETER_PROJECTION_CLASS_NAME,
            typeRenderer.resolveValueTypeName(binding),
            index,
            RAW_ADDRESS_CLASS_NAME,
        )
        KotlinProjectionAbiValueKind.Reference -> authoringCcwDecodeReferenceArgumentCode(
            binding = binding,
            index = index,
            projectionClass = WINRT_REFERENCE_PROJECTION_CLASS_NAME,
        )
        KotlinProjectionAbiValueKind.ReferenceArray -> authoringCcwDecodeReferenceArgumentCode(
            binding = binding,
            index = index,
            projectionClass = WINRT_REFERENCE_ARRAY_PROJECTION_CLASS_NAME,
        )
        KotlinProjectionAbiValueKind.MappedIterable,
        KotlinProjectionAbiValueKind.MappedVector,
        KotlinProjectionAbiValueKind.MappedVectorView,
        KotlinProjectionAbiValueKind.MappedMap,
        KotlinProjectionAbiValueKind.MappedMapView -> authoringCcwDecodeMappedCollectionArgumentCode(binding, index)
        KotlinProjectionAbiValueKind.MappedKeyValuePair -> authoringCcwDecodeMappedKeyValuePairArgumentCode(binding, index)
        KotlinProjectionAbiValueKind.MappedBindableIterable,
        KotlinProjectionAbiValueKind.MappedBindableVector,
        KotlinProjectionAbiValueKind.MappedBindableVectorView -> authoringCcwDecodeBindableCollectionArgumentCode(binding, index)
        KotlinProjectionAbiValueKind.MappedAsyncAction,
        KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress,
        KotlinProjectionAbiValueKind.MappedAsyncOperation,
        KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress -> authoringCcwDecodeAsyncReferenceArgumentCode(binding, index)
        KotlinProjectionAbiValueKind.UnknownReference -> CodeBlock.of("%T(rawArgs[%L] as %T)", IUNKNOWN_REFERENCE_CLASS_NAME, index, RAW_ADDRESS_CLASS_NAME)
        KotlinProjectionAbiValueKind.InspectableReference -> CodeBlock.of(
            "%T((rawArgs[%L] as %T).asRawComPtr()).asInspectable()",
            IUNKNOWN_REFERENCE_CLASS_NAME,
            index,
            RAW_ADDRESS_CLASS_NAME,
        )
        else -> CodeBlock.of("error(%S)", "Unsupported authored ABI argument ${binding.describeAbiKind()}")
    }

    private fun authoringCcwDecodeProjectedInterfaceArgumentCode(
        binding: KotlinProjectionAbiTypeBinding,
        index: Int,
    ): CodeBlock {
        val helperClass = binding.closedGenericProjectionHelperClassName(typeRenderer.supportOwnerIdentity)
        val projectedType = typeRenderer.resolveTypeName(binding.resolvedTypeName).copy(nullable = false)
        val interfaceId = helperClass?.let { CodeBlock.of("%T.TYPE_HANDLE.interfaceId", it) }
            ?: CodeBlock.of("%T.Metadata.IID", projectedType)
        val acquiredReference = CodeBlock.of(
            "%M(rawArgs[%L] as %T, %L)",
            ACQUIRE_BORROWED_INTERFACE_REFERENCE_FUNCTION_NAME,
            index,
            RAW_ADDRESS_CLASS_NAME,
            interfaceId,
        )
        val wrapped = helperClass?.let { CodeBlock.of("%T.wrap(requireNotNull(__reference))", it) }
            ?: CodeBlock.of("%T.Metadata.wrap(requireNotNull(__reference))", projectedType)
        return CodeBlock.of(
            "run {\n·val __reference = %L\n·%L\n}",
            acquiredReference,
            if (binding.isNullableAbiTypeName) {
                CodeBlock.of("if (__reference == null) null else %L", wrapped)
            } else {
                wrapped
            },
        )
    }

    private fun authoringCcwDecodeProjectedRuntimeClassArgumentCode(
        binding: KotlinProjectionAbiTypeBinding,
        index: Int,
    ): CodeBlock {
        val projectedType = typeRenderer.resolveTypeName(binding.resolvedTypeName).copy(nullable = false)
        val acquiredReference = CodeBlock.of(
            "%M(rawArgs[%L] as %T)",
            ACQUIRE_BORROWED_INSPECTABLE_REFERENCE_FUNCTION_NAME,
            index,
            RAW_ADDRESS_CLASS_NAME,
        )
        return CodeBlock.of(
            "run {\n·val __reference = %L\n·%L\n}",
            acquiredReference,
            if (binding.isNullableAbiTypeName) {
                CodeBlock.of("if (__reference == null) null else %T.Metadata.wrap(__reference)", projectedType)
            } else {
                CodeBlock.of("%T.Metadata.wrap(requireNotNull(__reference))", projectedType)
            },
        )
    }

    private fun authoringCcwDecodeDelegateArgumentCode(
        binding: KotlinProjectionAbiTypeBinding,
        index: Int,
    ): CodeBlock = authoringCcwDecodeDelegateArgumentCode(
        binding, CodeBlock.of("rawArgs[%L] as %T", index, RAW_ADDRESS_CLASS_NAME),
    )

    private fun authoringCcwDecodeDelegateArgumentCode(
        binding: KotlinProjectionAbiTypeBinding,
        pointerExpression: CodeBlock,
    ): CodeBlock {
        val decoded = typeRenderer.delegateFromBorrowedAbiCode(binding, pointerExpression)
        return if (binding.isNullableAbiTypeName) {
            decoded
        } else {
            CodeBlock.of("%L ?: error(%S)", decoded, "Authored delegate argument ${binding.resolvedTypeName} was null.")
        }
    }

    private fun authoringCcwEventForBinding(
        interfaceType: WinRTTypeDefinition,
        binding: KotlinProjectionInstanceMemberBinding,
    ): WinRTEventDefinition? = interfaceType.events.firstOrNull { event ->
        binding.bindingName == "${event.name.uppercase()}_ADD_SLOT" ||
            binding.bindingName == "${event.name.uppercase()}_REMOVE_SLOT"
    }

    private fun authoringCcwDecodeReferenceArgumentCode(
        binding: KotlinProjectionAbiTypeBinding,
        index: Int,
        projectionClass: ClassName,
    ): CodeBlock {
        val interfaceId = typeRenderer.referenceInterfaceIdCode(binding)
            ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI reference argument ${binding.describeAbiKind()}")
        return CodeBlock.of(
            "%T.fromAbi(rawArgs[%L] as %T, %L) as %T",
            projectionClass,
            index,
            RAW_ADDRESS_CLASS_NAME,
            interfaceId,
            typeRenderer.resolveValueTypeName(binding),
        )
    }

    private fun authoringCcwDecodeMappedCollectionArgumentCode(
        binding: KotlinProjectionAbiTypeBinding,
        index: Int,
    ): CodeBlock {
        val projectionClass = when (binding.kind) {
            KotlinProjectionAbiValueKind.MappedIterable -> WINRT_ITERABLE_PROJECTION_CLASS_NAME
            KotlinProjectionAbiValueKind.MappedVector -> WINRT_LIST_PROJECTION_CLASS_NAME
            KotlinProjectionAbiValueKind.MappedVectorView -> WINRT_READ_ONLY_LIST_PROJECTION_CLASS_NAME
            KotlinProjectionAbiValueKind.MappedMap -> WINRT_DICTIONARY_PROJECTION_CLASS_NAME
            KotlinProjectionAbiValueKind.MappedMapView -> WINRT_READ_ONLY_DICTIONARY_PROJECTION_CLASS_NAME
            else -> return CodeBlock.of("error(%S)", "Unsupported authored ABI collection argument ${binding.describeAbiKind()}")
        }
        val adapterArguments = authoringCcwMappedCollectionAdapterArguments(binding)
            ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI collection argument ${binding.describeAbiKind()}")
        return CodeBlock.builder()
            .add("%T.fromAbi(rawArgs[%L] as %T", projectionClass, index, RAW_ADDRESS_CLASS_NAME)
            .apply { adapterArguments.forEach { adapter -> add(", %L", adapter) } }
            .add(") as %T", typeRenderer.resolveValueTypeName(binding))
            .build()
    }

    private fun authoringCcwDecodeMappedKeyValuePairArgumentCode(
        binding: KotlinProjectionAbiTypeBinding,
        index: Int,
    ): CodeBlock {
        val keyAdapter = typeRenderer.collectionReferenceAdapterCode(binding.typeArguments.getOrNull(0) ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair argument ${binding.describeAbiKind()}"))
            ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair argument ${binding.describeAbiKind()}")
        val valueAdapter = typeRenderer.collectionReferenceAdapterCode(binding.typeArguments.getOrNull(1) ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair argument ${binding.describeAbiKind()}"))
            ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair argument ${binding.describeAbiKind()}")
        return CodeBlock.of(
            "%M(%L, %L).projectAbi(rawArgs[%L] as %T) as %T",
            WINRT_KEY_VALUE_PAIR_ADAPTER_FUNCTION_NAME,
            keyAdapter,
            valueAdapter,
            index,
            RAW_ADDRESS_CLASS_NAME,
            typeRenderer.resolveValueTypeName(binding),
        )
    }

    private fun authoringCcwDecodeBindableCollectionArgumentCode(
        binding: KotlinProjectionAbiTypeBinding,
        index: Int,
    ): CodeBlock {
        val projectionClass = when (binding.kind) {
            KotlinProjectionAbiValueKind.MappedBindableIterable -> WINRT_BINDABLE_ITERABLE_PROJECTION_CLASS_NAME
            KotlinProjectionAbiValueKind.MappedBindableVector -> WINRT_BINDABLE_VECTOR_PROJECTION_CLASS_NAME
            KotlinProjectionAbiValueKind.MappedBindableVectorView -> WINRT_BINDABLE_VECTOR_VIEW_PROJECTION_CLASS_NAME
            else -> return CodeBlock.of("error(%S)", "Unsupported authored ABI bindable collection argument ${binding.describeAbiKind()}")
        }
        return CodeBlock.of(
            "%T.fromAbi(rawArgs[%L] as %T) as %T",
            projectionClass,
            index,
            RAW_ADDRESS_CLASS_NAME,
            typeRenderer.resolveValueTypeName(binding),
        )
    }

    private fun authoringCcwDecodeAsyncReferenceArgumentCode(
        binding: KotlinProjectionAbiTypeBinding,
        index: Int,
    ): CodeBlock {
        val expression = typeRenderer.asyncReferenceExpression(
            returnBinding = binding,
            pointerExpression = CodeBlock.of("rawArgs[%L] as %T", index, RAW_ADDRESS_CLASS_NAME),
        ) ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI async argument ${binding.describeAbiKind()}")
        return CodeBlock.of("%L", expression)
    }

    private fun authoringCcwDecodeCustomObjectArgumentCode(
        binding: KotlinProjectionAbiTypeBinding,
        customAbi: KotlinProjectionCustomObjectAbi,
        index: Int,
    ): CodeBlock {
        val pointerExpression = CodeBlock.of("rawArgs[%L] as %T", index, RAW_ADDRESS_CLASS_NAME)
        val projectedType = typeRenderer.resolveTypeName(binding.resolvedTypeName).copy(nullable = false)
        val expression = if (customAbi.fromAbiFunctionName == "objectFromAbi") {
            CodeBlock.of(
                "%T.%L(%L, %T(%S, %T(%S)), %T::class)",
                WINRT_SYSTEM_PROJECTION_MARSHALERS_CLASS_NAME,
                customAbi.fromAbiFunctionName,
                pointerExpression,
                WINRT_TYPE_HANDLE_CLASS_NAME,
                customAbi.typeHandleName,
                GUID_CLASS_NAME,
                customAbi.interfaceId.toString(),
                projectedType,
            )
        } else {
            CodeBlock.of(
                "%T.%L(%L)",
                WINRT_SYSTEM_PROJECTION_MARSHALERS_CLASS_NAME,
                customAbi.fromAbiFunctionName,
                pointerExpression,
            )
        }
        return if (binding.isNullableAbiTypeName) {
            expression
        } else {
            CodeBlock.of("%L ?: error(%S)", expression, "WINRT_E_NULL_AUTHORED_ABI_ARGUMENT")
        }
    }

    private fun authoringCcwDecodeCustomStructArgumentCode(
        binding: KotlinProjectionAbiTypeBinding,
        customAbi: KotlinProjectionCustomStructAbi,
        index: Int,
    ): CodeBlock {
        val carrierFunctionName = customAbi.fromAbiCarrierFunctionName
        val carrierKind = customAbi.abiArgumentKind
        if (carrierFunctionName != null && carrierKind != null) {
            return CodeBlock.of(
                "%T.%L(%L)",
                customAbi.helperTypeName,
                carrierFunctionName,
                authoringCcwDecodeComArgumentCarrierCode(carrierKind, index),
            )
        }
        if (customAbi.abiLayoutExpression != null) {
            return CodeBlock.of(
                "%T.%L(rawArgs[%L] as %T)",
                customAbi.helperTypeName,
                customAbi.fromAbiFunctionName,
                index,
                RAW_ADDRESS_CLASS_NAME,
            )
        }
        return CodeBlock.of("error(%S)", "Unsupported authored ABI custom struct argument ${binding.describeAbiKind()}")
    }

    private fun authoringCcwDecodeComArgumentCarrierCode(
        kind: KotlinProjectionComArgumentKind,
        index: Int,
    ): CodeBlock =
        when (kind) {
            KotlinProjectionComArgumentKind.Pointer -> CodeBlock.of("rawArgs[%L] as %T", index, RAW_ADDRESS_CLASS_NAME)
            KotlinProjectionComArgumentKind.Int8 -> CodeBlock.of("rawArgs[%L] as Byte", index)
            KotlinProjectionComArgumentKind.Int16 -> CodeBlock.of("rawArgs[%L] as Short", index)
            KotlinProjectionComArgumentKind.Int32 -> CodeBlock.of("rawArgs[%L] as Int", index)
            KotlinProjectionComArgumentKind.Int64 -> CodeBlock.of("rawArgs[%L] as Long", index)
            KotlinProjectionComArgumentKind.Float -> CodeBlock.of("rawArgs[%L] as Float", index)
            KotlinProjectionComArgumentKind.Double -> CodeBlock.of("rawArgs[%L] as Double", index)
        }

    private fun authoringCcwDecodeArrayArgumentCode(
        parameter: KotlinProjectionAbiParameterBinding,
        rawIndex: Int,
    ): CodeBlock {
        if (parameter.category == WinRTMetadataParameterCategory.ReceiveArray) {
            return CodeBlock.of("error(%S)", "Authored ReceiveArray parameter ${parameter.name} is not supported yet.")
        }
        val binding = parameter.typeBinding
        val elementBinding = binding.typeArguments.singleOrNull()
            ?: return CodeBlock.of("error(%S)", "Authored array parameter ${parameter.name} is missing an element binding.")
        if (elementBinding.kind == KotlinProjectionAbiValueKind.UInt8) {
            return CodeBlock.of("%T.readUInt8Array(rawArgs[%L] as Int, rawArgs[%L] as %T)",
                WINRT_ABI_ARRAY_CLASS_NAME, rawIndex, rawIndex + 1, RAW_ADDRESS_CLASS_NAME)
        }
        typeRenderer.nonBlittableArrayElementMarshalerExpression(elementBinding)?.let { elementMarshaler ->
            return CodeBlock.of(
                "run {\n·val __arrayLength = rawArgs[%L] as Int\n·val __arrayData = rawArgs[%L] as %T\n·val __arrayMarshaler = %L\n·(__arrayMarshaler.fromAbiArray(__arrayLength, __arrayData)?.toTypedArray() ?: emptyArray()) as %T\n}",
                rawIndex,
                rawIndex + 1,
                RAW_ADDRESS_CLASS_NAME,
                elementMarshaler,
                typeRenderer.resolveValueTypeName(binding),
            )
        }
        val elementRead = typeRenderer.nativeArrayElementReadCode(
            elementBinding = elementBinding,
            dataExpression = CodeBlock.of("__arrayData"),
            indexExpression = CodeBlock.of("__index"),
        ) ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI array argument ${binding.describeAbiKind()}")
        return CodeBlock.of(
            "run {\n·val __arrayLength = rawArgs[%L] as Int\n·val __arrayData = rawArgs[%L] as %T\n·Array(__arrayLength) { __index -> %L } as %T\n}",
            rawIndex,
            rawIndex + 1,
            RAW_ADDRESS_CLASS_NAME,
            elementRead,
            typeRenderer.resolveValueTypeName(binding),
        )
    }

    private fun authoringCcwPostInvocationParameterCode(
        parameter: KotlinProjectionAbiParameterBinding,
        rawIndex: Int,
        valueExpression: String,
    ): CodeBlock? {
        if (parameter.category == WinRTMetadataParameterCategory.Out) {
            return authoringCcwWriteReturnCode(
                parameter.typeBinding,
                "rawArgs[$rawIndex] as RawAddress",
                "$valueExpression.value",
            )
        }
        if (parameter.typeBinding.kind != KotlinProjectionAbiValueKind.Array ||
            parameter.category != WinRTMetadataParameterCategory.FillArray
        ) {
            return null
        }
        val elementBinding = parameter.typeBinding.typeArguments.singleOrNull() ?: return null
        typeRenderer.nonBlittableArrayElementMarshalerExpression(elementBinding)?.let { elementMarshaler ->
            return CodeBlock.of(
                "run {\n·val __arrayMarshaler = %L\n·__arrayMarshaler.copyManagedArray(%L, rawArgs[%L] as %T)\n}",
                elementMarshaler,
                valueExpression,
                rawIndex + 1,
                RAW_ADDRESS_CLASS_NAME,
            )
        }
        val elementWrite = typeRenderer.nativeArrayElementWriteCode(
            elementBinding = elementBinding,
            dataExpression = CodeBlock.of("rawArgs[%L] as %T", rawIndex + 1, RAW_ADDRESS_CLASS_NAME),
            indexExpression = CodeBlock.of("__index"),
            valueExpression = CodeBlock.of("__element"),
        ) ?: return null
        return CodeBlock.of(
            "%L.forEachIndexed { __index, __element -> %L }",
            valueExpression,
            elementWrite,
        )
    }

    private fun authoringCcwDecodeEnumRawCode(
        binding: KotlinProjectionAbiTypeBinding,
        index: Int,
    ): CodeBlock =
        binding.enumUnderlyingType?.let { integralAbiCarrierExpression(it, CodeBlock.of("rawArgs[%L]", index)) }
            ?: CodeBlock.of("rawArgs[%L] as Int", index)

    private fun authoringCcwWriteReturnCode(
        binding: KotlinProjectionAbiTypeBinding,
        outExpression: String,
        valueExpression: String,
    ): CodeBlock = when (binding.kind) {
        KotlinProjectionAbiValueKind.String -> CodeBlock.of("%T.writePointer(%L, %T.create(%L).handle)", PLATFORM_ABI_CLASS_NAME, outExpression, HSTRING_CLASS_NAME, valueExpression)
        KotlinProjectionAbiValueKind.Boolean -> CodeBlock.of("%T.writeInt8(%L, if (%L) 1.toByte() else 0.toByte())", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.Int8 -> CodeBlock.of("%T.writeInt8(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.UInt8 -> CodeBlock.of("%T.writeInt8(%L, %L.toByte())", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.Int16 -> CodeBlock.of("%T.writeInt16(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.UInt16 -> CodeBlock.of("%T.writeInt16(%L, %L.toShort())", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.Int32 -> CodeBlock.of("%T.writeInt32(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.UInt32 -> CodeBlock.of("%T.writeInt32(%L, %L.toInt())", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.Int64 -> CodeBlock.of("%T.writeInt64(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.UInt64 -> CodeBlock.of("%T.writeInt64(%L, %L.toLong())", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.Float -> CodeBlock.of("%T.writeFloat(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.Double -> CodeBlock.of("%T.writeDouble(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.Char16 -> CodeBlock.of("%T.writeInt16(%L, %L.code.toShort())", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.GuidValue -> CodeBlock.of("%T.writeGuid(%L, %L)", PLATFORM_ABI_CLASS_NAME, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.Enum -> CodeBlock.of(
            "%L",
            authoringCcwWriteReturnCode(
                KotlinProjectionAbiTypeBinding(
                    kind = binding.enumUnderlyingType
                        ?.let { integralAbiDescriptor(it).abiValueKind }
                        ?: KotlinProjectionAbiValueKind.Int32,
                    typeName = binding.typeName,
                ),
                outExpression,
                CodeBlock.of("%T.Metadata.toAbi(%L)", typeRenderer.resolveTypeName(binding.resolvedTypeName), valueExpression).toString(),
            ),
        )
        KotlinProjectionAbiValueKind.Struct ->
            customStructAbi(binding)?.let { customAbi ->
                CodeBlock.of("%T.%L(%L, %L)", customAbi.helperTypeName, customAbi.copyToFunctionName, valueExpression, outExpression)
            } ?: if (binding.resolvedTypeName == "Windows.Foundation.EventRegistrationToken") {
                CodeBlock.of("%T.Metadata.copyTo(%L, %L)", EVENT_REGISTRATION_TOKEN_CLASS_NAME, valueExpression, outExpression)
            } else {
                val structType = typeRenderer.nativeStructClassName(binding)
                if (structType == null) {
                    CodeBlock.of("error(%S)", "Unsupported authored ABI struct return ${binding.describeAbiKind()}")
                } else {
                    CodeBlock.of("%T.Metadata.copyTo(%L, %L)", structType, valueExpression, outExpression)
                }
            }
        KotlinProjectionAbiValueKind.Object -> CodeBlock.of(
            "%T.createMarshaler(%L).use { __returnMarshaler -> %T.writePointer(%L, __returnMarshaler.abi) }",
            WINRT_OBJECT_MARSHALLER_CLASS_NAME,
            valueExpression,
            PLATFORM_ABI_CLASS_NAME,
            outExpression,
        )
        KotlinProjectionAbiValueKind.PropertyValue -> CodeBlock.of(
            "%T.writePointer(%L, %T.fromManaged(%L))",
            PLATFORM_ABI_CLASS_NAME,
            outExpression,
            WINRT_PROPERTY_VALUE_PROJECTION_CLASS_NAME,
            valueExpression,
        )
        KotlinProjectionAbiValueKind.MappedIterable,
        KotlinProjectionAbiValueKind.MappedVector,
        KotlinProjectionAbiValueKind.MappedVectorView,
        KotlinProjectionAbiValueKind.MappedMap,
        KotlinProjectionAbiValueKind.MappedMapView -> authoringCcwWriteMappedCollectionReturnCode(binding, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.MappedBindableIterable,
        KotlinProjectionAbiValueKind.MappedBindableVector,
        KotlinProjectionAbiValueKind.MappedBindableVectorView -> authoringCcwWriteBindableCollectionReturnCode(binding, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.MappedKeyValuePair -> authoringCcwWriteMappedKeyValuePairReturnCode(binding, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.MappedAsyncAction,
        KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress,
        KotlinProjectionAbiValueKind.MappedAsyncOperation,
        KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress -> authoringCcwWriteAsyncReferenceReturnCode(binding, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.ProjectedInterface,
        KotlinProjectionAbiValueKind.ProjectedRuntimeClass ->
            customObjectAbi(binding)?.let { authoringCcwWriteCustomObjectReturnCode(binding, it, outExpression, valueExpression) }
                ?: authoringCcwWriteObjectReturnCode(binding, outExpression, valueExpression)
        KotlinProjectionAbiValueKind.Reference -> authoringCcwWriteReferenceReturnCode(
            binding = binding,
            outExpression = outExpression,
            valueExpression = valueExpression,
            projectionClass = WINRT_REFERENCE_PROJECTION_CLASS_NAME,
        )
        KotlinProjectionAbiValueKind.ReferenceArray -> authoringCcwWriteReferenceReturnCode(
            binding = binding,
            outExpression = outExpression,
            valueExpression = valueExpression,
            projectionClass = WINRT_REFERENCE_ARRAY_PROJECTION_CLASS_NAME,
        )
        KotlinProjectionAbiValueKind.Delegate,
        KotlinProjectionAbiValueKind.GenericParameter,
        KotlinProjectionAbiValueKind.UnknownReference,
        KotlinProjectionAbiValueKind.InspectableReference -> authoringCcwWriteObjectReturnCode(binding, outExpression, valueExpression)
        else -> CodeBlock.of("error(%S)", "Unsupported authored ABI return ${binding.describeAbiKind()}")
    }

    private fun authoringCcwWriteMappedCollectionReturnCode(
        binding: KotlinProjectionAbiTypeBinding,
        outExpression: String,
        valueExpression: String,
    ): CodeBlock {
        val projectionClass = when (binding.kind) {
            KotlinProjectionAbiValueKind.MappedIterable -> WINRT_ITERABLE_PROJECTION_CLASS_NAME
            KotlinProjectionAbiValueKind.MappedVector -> WINRT_LIST_PROJECTION_CLASS_NAME
            KotlinProjectionAbiValueKind.MappedVectorView -> WINRT_READ_ONLY_LIST_PROJECTION_CLASS_NAME
            KotlinProjectionAbiValueKind.MappedMap -> WINRT_DICTIONARY_PROJECTION_CLASS_NAME
            KotlinProjectionAbiValueKind.MappedMapView -> WINRT_READ_ONLY_DICTIONARY_PROJECTION_CLASS_NAME
            else -> return CodeBlock.of("error(%S)", "Unsupported authored ABI collection return ${binding.describeAbiKind()}")
        }
        val adapterArguments = authoringCcwMappedCollectionAdapterArguments(binding)
            ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI collection return ${binding.describeAbiKind()}")
        return CodeBlock.builder()
            .add("%T.writePointer(%L, %T.fromManaged(%L", PLATFORM_ABI_CLASS_NAME, outExpression, projectionClass, valueExpression)
            .apply { adapterArguments.forEach { adapter -> add(", %L", adapter) } }
            .add("))")
            .build()
    }

    private fun authoringCcwMappedCollectionAdapterArguments(
        binding: KotlinProjectionAbiTypeBinding,
    ): List<CodeBlock>? =
        when (binding.kind) {
            KotlinProjectionAbiValueKind.MappedIterable,
            KotlinProjectionAbiValueKind.MappedVector,
            KotlinProjectionAbiValueKind.MappedVectorView ->
                listOf(typeRenderer.collectionReferenceAdapterCode(binding.typeArguments.singleOrNull() ?: return null) ?: return null)
            KotlinProjectionAbiValueKind.MappedMap,
            KotlinProjectionAbiValueKind.MappedMapView ->
                listOf(
                    typeRenderer.collectionReferenceAdapterCode(binding.typeArguments.getOrNull(0) ?: return null) ?: return null,
                    typeRenderer.collectionReferenceAdapterCode(binding.typeArguments.getOrNull(1) ?: return null) ?: return null,
                )
            else -> null
        }

    private fun authoringCcwWriteMappedKeyValuePairReturnCode(
        binding: KotlinProjectionAbiTypeBinding,
        outExpression: String,
        valueExpression: String,
    ): CodeBlock {
        val keyAdapter = typeRenderer.collectionReferenceAdapterCode(binding.typeArguments.getOrNull(0) ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair return ${binding.describeAbiKind()}"))
            ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair return ${binding.describeAbiKind()}")
        val valueAdapter = typeRenderer.collectionReferenceAdapterCode(binding.typeArguments.getOrNull(1) ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair return ${binding.describeAbiKind()}"))
            ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI key-value pair return ${binding.describeAbiKind()}")
        return CodeBlock.of(
            "%M(%L, %L).createOutputMarshaler(%L).use { __returnMarshaler -> %T.writePointer(%L, __returnMarshaler.abi) }",
            WINRT_KEY_VALUE_PAIR_ADAPTER_FUNCTION_NAME,
            keyAdapter,
            valueAdapter,
            valueExpression,
            PLATFORM_ABI_CLASS_NAME,
            outExpression,
        )
    }

    private fun authoringCcwWriteReferenceReturnCode(
        binding: KotlinProjectionAbiTypeBinding,
        outExpression: String,
        valueExpression: String,
        projectionClass: ClassName,
    ): CodeBlock {
        val interfaceId = typeRenderer.referenceInterfaceIdCode(binding)
            ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI reference return ${binding.describeAbiKind()}")
        return CodeBlock.of(
            "%T.writePointer(%L, %T.fromManaged(%L, %L))",
            PLATFORM_ABI_CLASS_NAME,
            outExpression,
            projectionClass,
            valueExpression,
            interfaceId,
        )
    }

    private fun authoringCcwWriteAsyncReferenceReturnCode(
        binding: KotlinProjectionAbiTypeBinding,
        outExpression: String,
        valueExpression: String,
    ): CodeBlock {
        val interfaceId = authoringCcwAsyncReferenceInterfaceIdCode(binding)
            ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI async return ${binding.describeAbiKind()}")
        return CodeBlock.of(
            "%T.writePointer(%L, %T.detachCCWForObject(%L, %L))",
            PLATFORM_ABI_CLASS_NAME,
            outExpression,
            COM_WRAPPERS_SUPPORT_CLASS_NAME,
            valueExpression,
            interfaceId,
        )
    }

    private fun authoringCcwAsyncReferenceInterfaceIdCode(
        binding: KotlinProjectionAbiTypeBinding,
    ): CodeBlock? =
        when (binding.kind) {
            KotlinProjectionAbiValueKind.MappedAsyncAction ->
                CodeBlock.of("%T.IAsyncAction", WINRT_ASYNC_INTERFACE_IDS_CLASS_NAME)
            KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress -> {
                val progressBinding = binding.typeArguments.singleOrNull() ?: return null
                val progressSignature = typeRenderer.asyncOperationResultTypeSignature(progressBinding) ?: return null
                CodeBlock.of("%T.interfaceId(%L)", WINRT_ASYNC_ACTION_WITH_PROGRESS_REFERENCE_CLASS_NAME, progressSignature)
            }
            KotlinProjectionAbiValueKind.MappedAsyncOperation -> {
                val resultBinding = binding.typeArguments.singleOrNull() ?: return null
                val resultSignature = typeRenderer.asyncOperationResultTypeSignature(resultBinding) ?: return null
                CodeBlock.of("%T.interfaceId(%L)", WINRT_ASYNC_OPERATION_REFERENCE_CLASS_NAME, resultSignature)
            }
            KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress -> {
                val resultBinding = binding.typeArguments.getOrNull(0) ?: return null
                val progressBinding = binding.typeArguments.getOrNull(1) ?: return null
                val resultSignature = typeRenderer.asyncOperationResultTypeSignature(resultBinding) ?: return null
                val progressSignature = typeRenderer.asyncOperationResultTypeSignature(progressBinding) ?: return null
                CodeBlock.of("%T.interfaceId(%L, %L)", WINRT_ASYNC_OPERATION_WITH_PROGRESS_REFERENCE_CLASS_NAME, resultSignature, progressSignature)
            }
            else -> null
        }

    private fun authoringCcwWriteBindableCollectionReturnCode(
        binding: KotlinProjectionAbiTypeBinding,
        outExpression: String,
        valueExpression: String,
    ): CodeBlock {
        val projectionClass = when (binding.kind) {
            KotlinProjectionAbiValueKind.MappedBindableIterable -> WINRT_BINDABLE_ITERABLE_PROJECTION_CLASS_NAME
            KotlinProjectionAbiValueKind.MappedBindableVector -> WINRT_BINDABLE_VECTOR_PROJECTION_CLASS_NAME
            KotlinProjectionAbiValueKind.MappedBindableVectorView -> WINRT_BINDABLE_VECTOR_VIEW_PROJECTION_CLASS_NAME
            else -> return CodeBlock.of("error(%S)", "Unsupported authored ABI bindable collection return ${binding.describeAbiKind()}")
        }
        return CodeBlock.of(
            "%T.writePointer(%L, %T.fromManaged(%L))",
            PLATFORM_ABI_CLASS_NAME,
            outExpression,
            projectionClass,
            valueExpression,
        )
    }

    private fun authoringCcwWriteCustomObjectReturnCode(
        binding: KotlinProjectionAbiTypeBinding,
        customAbi: KotlinProjectionCustomObjectAbi,
        outExpression: String,
        valueExpression: String,
    ): CodeBlock =
        CodeBlock.of(
            "%T.%L(%L, %T(%S)).use { __returnReference -> %T.writePointer(%L, __returnReference.acquireOwnedPointer().asRawAddress()) }",
            WINRT_SYSTEM_PROJECTION_MARSHALERS_CLASS_NAME,
            if (binding.isNullableAbiReturn) "createObjectReferenceOrNull" else customAbi.createReferenceFunctionName,
            valueExpression,
            GUID_CLASS_NAME,
            customAbi.interfaceId.toString(),
            PLATFORM_ABI_CLASS_NAME,
            outExpression,
        )

    private fun authoringCcwWriteArrayReturnCode(
        binding: KotlinProjectionAbiTypeBinding,
        lengthOutExpression: String,
        dataOutExpression: String,
        valueExpression: String,
    ): CodeBlock {
        val elementBinding = binding.typeArguments.singleOrNull()
            ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI array return ${binding.describeAbiKind()}")
        typeRenderer.nonBlittableArrayElementMarshalerExpression(elementBinding)?.let { elementMarshaler ->
            return CodeBlock.of(
                "run {\n·val __returnArrayMarshaler = %L\n·val __returnArray = __returnArrayMarshaler.fromManagedArray(%L)\n·%T.writeInt32(%L, __returnArray?.length ?: 0)\n·%T.writePointer(%L, __returnArray?.data ?: %T.nullPointer)\n}",
                elementMarshaler,
                valueExpression,
                PLATFORM_ABI_CLASS_NAME,
                lengthOutExpression,
                PLATFORM_ABI_CLASS_NAME,
                dataOutExpression,
                PLATFORM_ABI_CLASS_NAME,
            )
        }
        val elementSize = typeRenderer.nativeValueSizeExpression(elementBinding)
            ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI array return ${binding.describeAbiKind()}")
        val elementWrite = typeRenderer.nativeArrayElementWriteCode(
            elementBinding = elementBinding,
            dataExpression = CodeBlock.of("__returnArrayData"),
            indexExpression = CodeBlock.of("__index"),
            valueExpression = CodeBlock.of("__element"),
        ) ?: return CodeBlock.of("error(%S)", "Unsupported authored ABI array return ${binding.describeAbiKind()}")
        return CodeBlock.of(
            "run {\n·val __returnArrayData = if (%L.isEmpty()) %T.nullPointer else %T.coTaskMemAllocRaw(%L.size.toLong() * %L)\n·if (%L.isNotEmpty()) {\n··check(!%T.isNull(__returnArrayData)) { %S }\n··%L.forEachIndexed { __index, __element -> %L }\n·}\n·%T.writeInt32(%L, %L.size)\n·%T.writePointer(%L, __returnArrayData)\n}",
            valueExpression,
            PLATFORM_ABI_CLASS_NAME,
            WINRT_PLATFORM_API_CLASS_NAME,
            valueExpression,
            elementSize,
            valueExpression,
            PLATFORM_ABI_CLASS_NAME,
            "CoTaskMemAlloc returned null for a non-empty authored array.",
            valueExpression,
            elementWrite,
            PLATFORM_ABI_CLASS_NAME,
            lengthOutExpression,
            valueExpression,
            PLATFORM_ABI_CLASS_NAME,
            dataOutExpression,
        )
    }

    private fun authoringCcwWriteObjectReturnCode(
        binding: KotlinProjectionAbiTypeBinding,
        outExpression: String,
        valueExpression: String,
    ): CodeBlock {
        if (binding.kind == KotlinProjectionAbiValueKind.GenericParameter) {
            return CodeBlock.of(
                "%T.createReference(%L).use { __returnReference -> %T.writePointer(%L, __returnReference?.acquireOwnedPointer()?.let({ it.asRawAddress() }) ?: %T.nullPointer) }",
                WINRT_GENERIC_PARAMETER_PROJECTION_CLASS_NAME,
                valueExpression,
                PLATFORM_ABI_CLASS_NAME,
                outExpression,
                PLATFORM_ABI_CLASS_NAME,
            )
        }
        val interfaceId = binding.interfaceId?.let { CodeBlock.of("%T(%S)", GUID_CLASS_NAME, it.toString()) }
            ?: CodeBlock.of("%T.IInspectable", IID_CLASS_NAME)
        return CodeBlock.of(
            "%T.writePointer(%L, %T.detachCCWForObject(%L, %L))",
            PLATFORM_ABI_CLASS_NAME,
            outExpression,
            COM_WRAPPERS_SUPPORT_CLASS_NAME,
            valueExpression,
            interfaceId,
        )
    }

    private fun authoringCcwFactoryRegisterFunction(
        entries: List<KotlinTypeProjectionPlan>,
        supportOwnerIdentity: String?,
    ): FunSpec {
        val code = CodeBlock.builder()
        entries.sortedBy { it.type.qualifiedName }.forEach { plan ->
            val projectedType = projectionClassNameForQualifiedName(plan.type.qualifiedName)
            code.add(
                "%T.registerStaticCcwDefinition(\n",
                COM_WRAPPERS_SUPPORT_CLASS_NAME,
            )
            code.indent()
            code.add(
                "%T::class,\n%L.definition,\n",
                projectedType,
                authoringCcwDefinitionHolderName(plan, supportOwnerIdentity),
            )
            code.unindent()
            code.add(")\n")
        }
        return FunSpec.builder("register")
            .addCode(code.build())
            .build()
    }

    private fun authoringCcwDefinitionHolderName(
        plan: KotlinTypeProjectionPlan,
        supportOwnerIdentity: String?,
    ): String = buildString {
        append("AuthoredTypeCcwDefinitionHolder_")
        append(plan.type.qualifiedName.replace('.', '_').replace('`', '_'))
        winRTSupportOwnerIdentifierSuffix(supportOwnerIdentity)?.let { ownerSuffix ->
            append('_')
            append(ownerSuffix)
        }
    }

    private fun authoringCcwQueryInterfaceFunctionName(plan: KotlinTypeProjectionPlan): String =
        "queryInterfaceFor" + plan.type.qualifiedName
            .replace(".", "_")
            .replace("`", "_")

    private fun delegateValueKindList(bindings: List<KotlinProjectionAbiTypeBinding>): String =
        bindings.joinToString(prefix = "listOf(", postfix = ")") { delegateValueKindName(it) }

    private fun delegateValueKindName(binding: KotlinProjectionAbiTypeBinding): String =
        typeRenderer.delegateInvokeValueKindCode(binding).toString()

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

    private fun prepareWindowInteropCall(typeName: String): KotlinProjectionAbiCallPlan =
        requireNotNull(typeRenderer.buildAbiCallPlan(
            returnBinding = if (typeName == "winrt.interop.WindowNative") typeRenderer.renderAbiTypeBinding("RawAddress")
                else KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
            parameterBindings = if (typeName == "winrt.interop.WindowNative") emptyList()
                else listOf(KotlinProjectionAbiParameterBinding("hwnd", typeRenderer.renderAbiTypeBinding("RawAddress"))),
        ))

    private fun winRTInteropWindowNativeSource(
        modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport,
    ): String {
        val invocation = modulePlatformAbiCalls.typedInvocation(
            referenceExpression = "reference",
            slotExpression = CodeBlock.of("3"),
            invocation = typeRenderer.composeTypedProjectionCallSite(
                prepareWindowInteropCall("winrt.interop.WindowNative"), modulePlatformAbiCalls,
            ),
        )
        return """
        package winrt.interop

        import io.github.composefluent.winrt.runtime.Guid
        import io.github.composefluent.winrt.runtime.IUnknownReference
        import io.github.composefluent.winrt.runtime.PlatformAbi
        import io.github.composefluent.winrt.runtime.RawAddress
        import io.github.composefluent.winrt.runtime.winRTProjectionMarshaler

        public object WindowNative {
            private val I_WINDOW_NATIVE_IID: Guid = Guid("EECDBF0E-BAE9-4CB6-A68E-9598E1CB57BB")

            public fun getWindowHandle(target: Any): RawAddress =
                winRTProjectionMarshaler(target, "WinRT.Interop.IWindowNative", I_WINDOW_NATIVE_IID).use { marshaler ->
                    IUnknownReference(
                        pointer = marshaler.abi.asRawComPtr(),
                        interfaceId = I_WINDOW_NATIVE_IID,
                        preventReleaseOnDispose = true,
                    ).use { reference ->
${invocation.toString().prependIndent("                        ")}
                    }
                }
        }
        """.trimIndent() + "\n"
    }

    private fun winRTInteropInitializeWithWindowSource(
        modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport,
    ): String {
        val invocation = modulePlatformAbiCalls.typedInvocation(
            referenceExpression = "reference",
            slotExpression = CodeBlock.of("3"),
            invocation = typeRenderer.composeTypedProjectionCallSite(
                prepareWindowInteropCall("winrt.interop.InitializeWithWindow"), modulePlatformAbiCalls,
            ),
        )
        return """
        package winrt.interop

        import io.github.composefluent.winrt.runtime.Guid
        import io.github.composefluent.winrt.runtime.IUnknownReference
        import io.github.composefluent.winrt.runtime.PlatformAbi
        import io.github.composefluent.winrt.runtime.RawAddress
        import io.github.composefluent.winrt.runtime.winRTProjectionMarshaler

        public object InitializeWithWindow {
            private val I_INITIALIZE_WITH_WINDOW_IID: Guid = Guid("3E68D4BD-7135-4D10-8018-9FB6D9F33FA1")

            public fun initialize(target: Any, hwnd: RawAddress) {
                winRTProjectionMarshaler(target, "WinRT.Interop.IInitializeWithWindow", I_INITIALIZE_WITH_WINDOW_IID).use { marshaler ->
                    IUnknownReference(
                        pointer = marshaler.abi.asRawComPtr(),
                        interfaceId = I_INITIALIZE_WITH_WINDOW_IID,
                        preventReleaseOnDispose = true,
                    ).use { reference ->
${invocation.toString().prependIndent("                        ")}
                    }
                }
            }
        }
        """.trimIndent() + "\n"
    }

    private fun microsoftUiWin32InteropSource(): String =
        """
        package microsoft.ui

        import io.github.composefluent.winrt.runtime.PlatformAbi
        import io.github.composefluent.winrt.runtime.RawAddress
        import io.github.composefluent.winrt.runtime.WinRTNativeExportInvoker
        import io.github.composefluent.winrt.runtime.WinRTPlatformApi
        import io.github.composefluent.winrt.runtime.checkSucceededRaw

        public object Win32Interop {
            public fun getWindowIdFromWindow(hwnd: RawAddress): WindowId =
                PlatformAbi.confinedScope().use { scope ->
                    requireStruct8("WindowId", WindowId.Metadata.layout.sizeBytes)
                    val resultOut = PlatformAbi.allocateBytes(scope, WindowId.Metadata.layout.sizeBytes)
                    val hResult = WinRTNativeExportInvoker.invokeHResultAddressAddress(
                        frameworkUdkProcedure("Windowing_GetWindowIdFromWindow"),
                        hwnd,
                        resultOut,
                    )
                    WinRTPlatformApi.checkSucceededRaw(hResult)
                    WindowId.Metadata.fromAbi(resultOut)
                }

            public fun getWindowFromWindowId(windowId: WindowId): RawAddress =
                PlatformAbi.confinedScope().use { scope ->
                    requireStruct8("WindowId", WindowId.Metadata.layout.sizeBytes)
                    val windowIdAbi = PlatformAbi.allocateBytes(scope, WindowId.Metadata.layout.sizeBytes)
                    val resultOut = PlatformAbi.allocatePointerSlot(scope)
                    WindowId.Metadata.copyTo(windowId, windowIdAbi)
                    val hResult = WinRTNativeExportInvoker.invokeHResultStruct8Address(
                        frameworkUdkProcedure("Windowing_GetWindowFromWindowId"),
                        windowIdAbi,
                        resultOut,
                    )
                    WinRTPlatformApi.checkSucceededRaw(hResult)
                    PlatformAbi.readPointer(resultOut)
                }

            public fun getDisplayIdFromMonitor(hmonitor: RawAddress): DisplayId =
                PlatformAbi.confinedScope().use { scope ->
                    requireStruct8("DisplayId", DisplayId.Metadata.layout.sizeBytes)
                    val resultOut = PlatformAbi.allocateBytes(scope, DisplayId.Metadata.layout.sizeBytes)
                    val hResult = WinRTNativeExportInvoker.invokeHResultAddressAddress(
                        frameworkUdkProcedure("Windowing_GetDisplayIdFromMonitor"),
                        hmonitor,
                        resultOut,
                    )
                    WinRTPlatformApi.checkSucceededRaw(hResult)
                    DisplayId.Metadata.fromAbi(resultOut)
                }

            public fun getMonitorFromDisplayId(displayId: DisplayId): RawAddress =
                PlatformAbi.confinedScope().use { scope ->
                    requireStruct8("DisplayId", DisplayId.Metadata.layout.sizeBytes)
                    val displayIdAbi = PlatformAbi.allocateBytes(scope, DisplayId.Metadata.layout.sizeBytes)
                    val resultOut = PlatformAbi.allocatePointerSlot(scope)
                    DisplayId.Metadata.copyTo(displayId, displayIdAbi)
                    val hResult = WinRTNativeExportInvoker.invokeHResultStruct8Address(
                        frameworkUdkProcedure("Windowing_GetMonitorFromDisplayId"),
                        displayIdAbi,
                        resultOut,
                    )
                    WinRTPlatformApi.checkSucceededRaw(hResult)
                    PlatformAbi.readPointer(resultOut)
                }

            public fun getIconIdFromIcon(hicon: RawAddress): IconId =
                PlatformAbi.confinedScope().use { scope ->
                    requireStruct8("IconId", IconId.Metadata.layout.sizeBytes)
                    val resultOut = PlatformAbi.allocateBytes(scope, IconId.Metadata.layout.sizeBytes)
                    val hResult = WinRTNativeExportInvoker.invokeHResultAddressAddress(
                        frameworkUdkProcedure("Windowing_GetIconIdFromIcon"),
                        hicon,
                        resultOut,
                    )
                    WinRTPlatformApi.checkSucceededRaw(hResult)
                    IconId.Metadata.fromAbi(resultOut)
                }

            public fun getIconFromIconId(iconId: IconId): RawAddress =
                PlatformAbi.confinedScope().use { scope ->
                    requireStruct8("IconId", IconId.Metadata.layout.sizeBytes)
                    val iconIdAbi = PlatformAbi.allocateBytes(scope, IconId.Metadata.layout.sizeBytes)
                    val resultOut = PlatformAbi.allocatePointerSlot(scope)
                    IconId.Metadata.copyTo(iconId, iconIdAbi)
                    val hResult = WinRTNativeExportInvoker.invokeHResultStruct8Address(
                        frameworkUdkProcedure("Windowing_GetIconFromIconId"),
                        iconIdAbi,
                        resultOut,
                    )
                    WinRTPlatformApi.checkSucceededRaw(hResult)
                    PlatformAbi.readPointer(resultOut)
                }

            private fun frameworkUdkProcedure(name: String): RawAddress =
                FRAMEWORK_UDK_PROCEDURES.getValue(name)

            private fun requireStruct8(typeName: String, sizeBytes: Long) {
                require(sizeBytes == 8L) {
                    "Microsoft.UI.Win32Interop expected ${'$'}typeName to remain an 8-byte ABI value, got ${'$'}sizeBytes bytes."
                }
            }

            private val FRAMEWORK_UDK_PROCEDURES: Map<String, RawAddress> by lazy {
                val module = loadFrameworkUdk()
                val resolved = FRAMEWORK_UDK_EXPORTS.associateWith { exportName ->
                    WinRTPlatformApi.tryGetProcAddressRaw(module, exportName)
                }
                val missing = resolved.filterValues(PlatformAbi::isNull).keys
                if (missing.isNotEmpty()) {
                    WinRTPlatformApi.checkSucceededRaw(WinRTPlatformApi.lastErrorAsHResultRaw())
                    error("Missing Microsoft.Internal.FrameworkUdk.dll exports: ${'$'}{missing.joinToString()}")
                }
                resolved
            }

            private fun loadFrameworkUdk(): RawAddress {
                val module = WinRTPlatformApi.tryLoadLibraryExWRaw("Microsoft.Internal.FrameworkUdk.dll", 0)
                if (!PlatformAbi.isNull(module)) {
                    return module
                }
                WinRTPlatformApi.checkSucceededRaw(WinRTPlatformApi.lastErrorAsHResultRaw())
                error("Microsoft.Internal.FrameworkUdk.dll could not be loaded.")
            }

            private val FRAMEWORK_UDK_EXPORTS: List<String> = listOf(
                "Windowing_GetWindowIdFromWindow",
                "Windowing_GetWindowFromWindowId",
                "Windowing_GetDisplayIdFromMonitor",
                "Windowing_GetMonitorFromDisplayId",
                "Windowing_GetIconIdFromIcon",
                "Windowing_GetIconFromIconId",
            )
        }
        """.trimIndent() + "\n"

    private fun supportFile(fileName: String, contents: String): KotlinProjectionFile =
        KotlinProjectionFile(
            relativePath = "io/github/composefluent/winrt/projections/support/$fileName",
            packageName = SUPPORT_PACKAGE,
            contents = contents,
        )

    private fun supportFile(fileName: String, fileSpec: FileSpec): KotlinProjectionFile =
        fileSpec.projectionFile("io/github/composefluent/winrt/projections/support/$fileName")

    private fun authoringSupportFileSpec(fileName: String): FileSpec.Builder =
        supportFileSpec(fileName).addFileComment("KOTLIN_WINRT_BUSINESS_OVERLAY")

    private fun supportFileSpec(fileName: String): FileSpec.Builder =
        FileSpec.builder(SUPPORT_PACKAGE, fileName)
            .addGeneratedProjectionSuppressions()
            .addFileComment("Deterministic generator handoff for reference %L writer parity.", fileName)

    private fun dataClass(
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

    private fun stringListProperty(name: String, values: List<String>): PropertySpec =
        PropertySpec.builder(name, stringListTypeName())
            .initializer(stringListCode(values))
            .build()

    private fun eventSourceSubclassType(
        descriptor: WinRTEventHelperSubclassDescriptor,
        delegatePlan: KotlinTypeProjectionPlan,
        invokeShape: KotlinProjectionDelegateInvokeShape,
        plansByType: Map<String, KotlinTypeProjectionPlan>,
        supportOwnerIdentity: String?,
        inboundCallSite: EventInboundCallSite?,
    ): TypeSpec {
        val delegateType = typeRenderer.resolveTypeName(descriptor.projectedEventTypeName)
        // concreteEventInvokeShape excluded open instantiations. Keep the ABI recipe on the
        // generated type so a dormant source does not initialize the descriptor.
        val marshaler = TypeSpec.objectBuilder("Marshaler")
            .addModifiers(KModifier.PRIVATE)
            .addProperty(
                PropertySpec.builder("descriptor", WINRT_DELEGATE_DESCRIPTOR_CLASS_NAME)
                    .initializer(
                        "%T(interfaceId = %T(%S), parameterKinds = %L, returnKind = %L)",
                        WINRT_DELEGATE_DESCRIPTOR_CLASS_NAME,
                        GUID_CLASS_NAME,
                        (descriptor.interfaceId ?: invokeShape.interfaceId).toString(),
                        eventSourceDelegateValueKindList(invokeShape.parameterBindings.map { it.typeBinding }),
                        delegateValueKindName(invokeShape.returnBinding),
                    )
                    .build(),
            )
            .build()
        return TypeSpec.classBuilder(descriptor.sourceClassName)
            .addModifiers(KModifier.INTERNAL)
            .addTypeVariables(eventSourceTypeVariables(descriptor))
            .primaryConstructor(
                FunSpec.constructorBuilder()
                    .addParameter("objectReference", ClassName("io.github.composefluent.winrt.runtime", "ComObjectReference"))
                    .addParameter("vtableIndexForAddHandler", Int::class)
                    .build(),
            )
            .superclass(ClassName("io.github.composefluent.winrt.runtime", "EventSource").parameterizedBy(delegateType))
            .addSuperclassConstructorParameter("objectReference")
            .addSuperclassConstructorParameter("vtableIndexForAddHandler")
            .addType(marshaler)
            .addFunction(
                FunSpec.builder("createMarshaler")
                    .addModifiers(KModifier.OVERRIDE)
                    .addParameter("handler", delegateType)
                    .returns(ClassName("io.github.composefluent.winrt.runtime", "WinRTDelegateHandle"))
                    .addCode(
                        if (inboundCallSite == null) eventSourceCreateMarshalerCode(invokeShape, plansByType, supportOwnerIdentity)
                        else CodeBlock.of(
                            "return %T.createEventSourceDelegate(Marshaler.descriptor, handler, %M(::%L))\n",
                            WINRT_DELEGATE_BRIDGE_CLASS_NAME, WINRT_PROJECTION_INBOUND_ENTRY_POINT_FUNCTION_NAME, inboundCallSite.functionName,
                        ),
                    )
                    .build(),
            )
            .addFunction(
                FunSpec.builder("createEventSourceState")
                    .addModifiers(KModifier.OVERRIDE)
                    .returns(ClassName("io.github.composefluent.winrt.runtime", "EventSourceState").parameterizedBy(delegateType))
                    .addCode(eventSourceStateCode(delegatePlan, invokeShape, delegateType, inboundCallSite))
                    .build(),
            )
            .build()
    }

    private fun eventSourceCreateMarshalerCode(
        invokeShape: KotlinProjectionDelegateInvokeShape,
        plansByType: Map<String, KotlinTypeProjectionPlan>,
        supportOwnerIdentity: String?,
    ): CodeBlock {
        val callbackArguments = CodeBlock.builder()
        invokeShape.parameterBindings.forEachIndexed { index, binding ->
            if (index > 0) {
                callbackArguments.add(", ")
            }
            callbackArguments.add(
                eventSourceCallbackArgumentCode(
                    index,
                    binding.typeBinding,
                    plansByType,
                    supportOwnerIdentity,
                ),
            )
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

    private fun eventSourceCallbackArgumentCode(
        index: Int,
        binding: KotlinProjectionAbiTypeBinding,
        plansByType: Map<String, KotlinTypeProjectionPlan>,
        supportOwnerIdentity: String?,
    ): CodeBlock =
        if (mappedTypeByAbiName(binding.typeName) != null) {
            CodeBlock.of("__args[%L] as %T", index, typeRenderer.resolveValueTypeName(binding))
        } else if (binding.hasClosedGenericProjectionHelper(plansByType)) {
            CodeBlock.of(
                "%T.wrap(__args[%L] as %T)",
                requireNotNull(binding.closedGenericProjectionHelperClassName(supportOwnerIdentity)),
                index,
                IUNKNOWN_REFERENCE_CLASS_NAME,
            )
        } else {
            typeRenderer.delegateCallbackArgumentCode(index, binding)
        }

    private fun eventSourceDelegateValueKindList(bindings: List<KotlinProjectionAbiTypeBinding>): String =
        bindings.joinToString(prefix = "listOf(", postfix = ")") { eventSourceDelegateValueKindName(it) }

    private fun eventSourceDelegateValueKindName(binding: KotlinProjectionAbiTypeBinding): String =
        when (binding.kind) {
            KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
            KotlinProjectionAbiValueKind.InspectableReference,
            -> "io.github.composefluent.winrt.runtime.WinRTDelegateValueKind.IINSPECTABLE"
            else -> delegateValueKindName(binding)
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
    ): CodeBlock {
        val lambdaParameterNames = invokeShape.parameterBindings.joinToString(", ") { it.name }
        val invokeArguments = lambdaParameterNames
        val lambdaParameterList = CodeBlock.builder().apply {
            invokeShape.parameterBindings.forEachIndexed { index, binding ->
                if (index > 0) add(", ")
                val type = inboundCallSite?.function?.parameters?.get(index + 1)?.type
                    ?: typeRenderer.resolveValueTypeName(binding.typeBinding)
                add("%N: %T", binding.name, type)
            }
        }.build()
        val lambdaBody = eventSourceStateLambdaBody(invokeShape, invokeArguments)
        // The generated delegate and the Foundation typed delegate are SAM interfaces.
        // Their prepared host accepts the state itself as its ABI callback target.
        if (inboundCallSite != null && (mappedTypeByAbiName(delegatePlan.type.qualifiedName) == null ||
                winRTEventHandlerKindForTypeName(delegatePlan.type.qualifiedName) == WinRTEventHandlerKind.TypedEventHandler)) {
            return CodeBlock.of(
                "return object : %T.Callback<%T>(%T(nativeObjectReference.pointer.value), eventIndex), %T {\n" +
                    "    override fun createEventInvoke(): %T = this\n" +
                    "    override fun invoke(%L) {\n%L\n    }\n}\n",
                ClassName("io.github.composefluent.winrt.runtime", "EventSourceState"),
                delegateType, RAW_ADDRESS_CLASS_NAME, delegateType, delegateType, lambdaParameterList, lambdaBody,
            )
        }
        val lambdaHeader = if (lambdaParameterNames.isBlank()) "" else "$lambdaParameterNames ->\n"
        val typedLambdaHeader = if (lambdaParameterNames.isBlank()) "" else CodeBlock.of("%L ->\n", lambdaParameterList)
        val lambdaCode = if (delegateType.toString().startsWith("kotlin.Function") || mappedTypeByAbiName(delegatePlan.type.qualifiedName) != null) {
            CodeBlock.of("{ %L%L\n}", lambdaHeader, lambdaBody)
        } else {
            CodeBlock.of("%T({ %L%L\n})", delegateType, typedLambdaHeader, lambdaBody)
        }
        return CodeBlock.of(
            "return object : %T<%T>(%T(nativeObjectReference.pointer.value), eventIndex) {\n" +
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
        val inboundParameters = invokeShape.parameterBindings.map { parameter ->
            typeRenderer.composeDirectInboundCallSiteParameter(parameter.typeBinding) ?: return null
        }
        val functionName = sharedEventHandlerInboundCallSiteFunctionName(
            eventType = descriptor.eventTypeName,
            supportOwnerIdentity = supportOwnerIdentity,
        )
        val parameterNames = listOf("sender", "args")
        val function = FunSpec.builder(functionName)
            .addModifiers(KModifier.INTERNAL)
            .addAnnotation(WINRT_PROJECTION_INBOUND_CALL_SITE_CLASS_NAME)
            .addParameter(
                "handler",
                typeRenderer.resolveTypeName(descriptor.projectedEventTypeName),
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
                "handler.invoke(sender, args)\n" +
                    "TODO(%S)\n",
                "Lowered while compiling the generated WinRT event CallSite",
            )
            .build()
        return EventInboundCallSite(
            eventTypeName = descriptor.eventTypeName,
            functionName = functionName,
            function = function,
        )
    }

    private fun eventSourceOwnerHelperType(
        ownerEntries: List<WinRTEventHelperSubclassDescriptor>,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
        plansByType: Map<String, KotlinTypeProjectionPlan>,
        supportOwnerIdentity: String?,
        eventInboundCallSites: Map<String, EventInboundCallSite>,
    ): TypeSpec? {
        val firstEntry = ownerEntries.first()
        val builder = TypeSpec.objectBuilder(
            eventSourceOwnerHelperName(
                ownerType = firstEntry.ownerTypeName,
                eventType = firstEntry.eventTypeName,
                supportOwnerIdentity = supportOwnerIdentity,
            ),
        )
            .addModifiers(KModifier.INTERNAL)
        var hasFunctions = false
        ownerEntries.sortedBy(WinRTEventHelperSubclassDescriptor::eventTypeName).forEach { descriptor ->
            val sharedInterfaceIdPropertyName =
                if (descriptor.usesSharedEventHandlerSource) {
                    val interfaceId = sharedEventHandlerInterfaceIdCode(
                        descriptor = descriptor,
                        typesByQualifiedName = typesByQualifiedName,
                    )
                    if (interfaceId != null) {
                        eventSourceInterfaceIdPropertyName(descriptor).also { propertyName ->
                            builder.addProperty(
                                PropertySpec.builder(propertyName, GUID_CLASS_NAME)
                                    .addModifiers(KModifier.PRIVATE)
                                    .initializer("%L", interfaceId)
                                    .build(),
                            )
                        }
                    } else {
                        null
                    }
                } else {
                    null
                }
            val sharedDelegateDescriptorPropertyName =
                if (descriptor.usesSharedEventHandlerSource && sharedInterfaceIdPropertyName != null) {
                    val delegateDescriptor = sharedEventHandlerDelegateDescriptorCode(
                        descriptor = descriptor,
                        typesByQualifiedName = typesByQualifiedName,
                        interfaceIdPropertyName = sharedInterfaceIdPropertyName,
                    )
                    if (delegateDescriptor != null) {
                        eventSourceDelegateDescriptorPropertyName(descriptor).also { propertyName ->
                            builder.addProperty(
                                PropertySpec.builder(propertyName, WINRT_DELEGATE_DESCRIPTOR_CLASS_NAME)
                                    .addModifiers(KModifier.PRIVATE)
                                    .initializer("%L", delegateDescriptor)
                                    .build(),
                            )
                        }
                    } else {
                        null
                    }
                } else {
                    null
                }
            val createEventSource = directEventSourceCreateCode(
                descriptor = descriptor,
                typesByQualifiedName = typesByQualifiedName,
                plansByType = plansByType,
                sharedInboundCallSite = eventInboundCallSites[descriptor.eventTypeName],
                sharedInterfaceIdPropertyName = sharedInterfaceIdPropertyName,
                sharedDelegateDescriptorPropertyName = sharedDelegateDescriptorPropertyName,
            ) ?: return@forEach
            hasFunctions = true
            builder.addFunction(
                FunSpec.builder(eventSourceCreateFunctionName(descriptor.eventTypeName, descriptor.ownerTypeName))
                    .addParameter("objectReference", ClassName("io.github.composefluent.winrt.runtime", "ComObjectReference"))
                    .addParameter("vtableIndexForAddHandler", Int::class)
                    .returns(ClassName("io.github.composefluent.winrt.runtime", "EventSource").parameterizedBy(STAR).copy(nullable = true))
                    .addCode("return %L\n", createEventSource)
                    .build(),
            )
        }
        return builder.build().takeIf { hasFunctions }
    }

    private fun directEventSourceCreateCode(
        descriptor: WinRTEventHelperSubclassDescriptor,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
        plansByType: Map<String, KotlinTypeProjectionPlan>,
        sharedInboundCallSite: EventInboundCallSite? = null,
        sharedInterfaceIdPropertyName: String? = null,
        sharedDelegateDescriptorPropertyName: String? = null,
    ): CodeBlock? {
        if (descriptor.usesSharedEventHandlerSource) {
            return directSharedEventHandlerSourceCreateCode(
                descriptor,
                typesByQualifiedName,
                sharedInboundCallSite,
                sharedInterfaceIdPropertyName,
                sharedDelegateDescriptorPropertyName,
            )
        }
        val invokeShape = concreteEventInvokeShape(descriptor, typesByQualifiedName) ?: return null
        if (!invokeShape.isSupportedProjectedDelegateShape() || !invokeShape.supportsEventSourceCallbackWrapping(plansByType)) {
            return null
        }
        return CodeBlock.of("%L(objectReference, vtableIndexForAddHandler)", eventSourceConstructorCode(descriptor))
    }

    private fun directSharedEventHandlerSourceCreateCode(
        descriptor: WinRTEventHelperSubclassDescriptor,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
        inboundCallSite: EventInboundCallSite?,
        interfaceIdPropertyName: String? = null,
        delegateDescriptorPropertyName: String? = null,
    ): CodeBlock? {
        val typeBinding = planner.classifyAbiTypeBinding(
            typeName = descriptor.projectedEventTypeName,
            currentNamespace = descriptor.ownerTypeName.substringBeforeLast('.', missingDelimiterValue = ""),
            typesByQualifiedName = typesByQualifiedName,
        )
        val invokeShape = typeBinding.delegateInvokeShape ?: return null
        val argumentBinding = typeBinding.typeArguments.singleOrNull()
            ?: invokeShape.parameterBindings.getOrNull(1)?.typeBinding
            ?: return null
        val interfaceId = typeRenderer.delegateInterfaceIdCode(typeBinding, invokeShape) ?: return null
        val interfaceIdExpression = interfaceIdPropertyName?.let { CodeBlock.of("%L", it) } ?: interfaceId
        val argumentKind = typeRenderer.delegateInvokeValueKindCode(argumentBinding)
        val argumentType = typeRenderer.resolveValueTypeName(argumentBinding)
        return CodeBlock.builder()
            .add(
                "%T<%T>(objectReference = objectReference",
                ClassName("io.github.composefluent.winrt.runtime", "EventHandlerEventSource"),
                argumentType,
            )
            .apply {
                // A closed descriptor and generated entry point select the non-null
                // constructor. Keep entry resolution at this call: JVM scopes can close.
                if (inboundCallSite == null || delegateDescriptorPropertyName == null) {
                    add(", interfaceId = %L", interfaceIdExpression)
                }
            }
            .add(", argsKind = %L, vtableIndexForAddHandler = vtableIndexForAddHandler", argumentKind)
            .apply {
                delegateDescriptorPropertyName?.let { propertyName ->
                    add(", delegateDescriptor = %L", propertyName)
                }
                inboundCallSite?.let { callSite ->
                    add(
                        ", abiEntryPoint = %M(::%L)",
                        WINRT_PROJECTION_INBOUND_ENTRY_POINT_FUNCTION_NAME,
                        callSite.functionName,
                    )
                }
            }
            .add(")")
            .build()
    }

    private fun sharedEventHandlerInterfaceIdCode(
        descriptor: WinRTEventHelperSubclassDescriptor,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): CodeBlock? {
        val typeBinding = planner.classifyAbiTypeBinding(
            typeName = descriptor.eventTypeName,
            currentNamespace = descriptor.ownerTypeName.substringBeforeLast('.', missingDelimiterValue = ""),
            typesByQualifiedName = typesByQualifiedName,
        )
        if (typeBinding.containsOpenGenericShape()) {
            return null
        }
        val invokeShape = typeBinding.delegateInvokeShape
            ?.substituteDelegateTypeArguments(typeBinding.typeArguments)
            ?: return null
        return typeRenderer.delegateInterfaceIdCode(typeBinding, invokeShape)
    }

    private fun eventSourceInterfaceIdPropertyName(
        descriptor: WinRTEventHelperSubclassDescriptor,
    ): String = "EVENT_HANDLER_IID_${eventSourceCreateFunctionName(descriptor.eventTypeName, descriptor.ownerTypeName).removePrefix("createEventSource_").uppercase()}"

    private fun eventSourceDelegateDescriptorPropertyName(
        descriptor: WinRTEventHelperSubclassDescriptor,
    ): String = "EVENT_HANDLER_DESCRIPTOR_${eventSourceCreateFunctionName(descriptor.eventTypeName, descriptor.ownerTypeName).removePrefix("createEventSource_").uppercase()}"

    private fun sharedEventHandlerDelegateDescriptorCode(
        descriptor: WinRTEventHelperSubclassDescriptor,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
        interfaceIdPropertyName: String,
    ): CodeBlock? {
        val typeBinding = planner.classifyAbiTypeBinding(
            typeName = descriptor.eventTypeName,
            currentNamespace = descriptor.ownerTypeName.substringBeforeLast('.', missingDelimiterValue = ""),
            typesByQualifiedName = typesByQualifiedName,
        )
        val invokeShape = typeBinding.delegateInvokeShape ?: return null
        val argumentBinding = typeBinding.typeArguments.singleOrNull()
            ?: invokeShape.parameterBindings.getOrNull(1)?.typeBinding
            ?: return null
        val argumentKind = typeRenderer.delegateInvokeValueKindCode(argumentBinding)
        return CodeBlock.of(
            "%T(interfaceId = %L, parameterKinds = listOf(%T.OBJECT, %L), returnKind = %T.UNIT)",
            WINRT_DELEGATE_DESCRIPTOR_CLASS_NAME,
            interfaceIdPropertyName,
            WINRT_DELEGATE_VALUE_KIND_CLASS_NAME,
            argumentKind,
            WINRT_DELEGATE_VALUE_KIND_CLASS_NAME,
        )
    }

    internal fun canRenderEventSourceHelper(
        descriptor: WinRTEventHelperSubclassDescriptor,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
        plansByType: Map<String, KotlinTypeProjectionPlan>,
    ): Boolean =
        directEventSourceCreateCode(descriptor, typesByQualifiedName, plansByType) != null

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
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): KotlinProjectionDelegateInvokeShape? {
        val typeBinding = planner.classifyAbiTypeBinding(
            typeName = descriptor.eventTypeName,
            currentNamespace = descriptor.ownerTypeName.substringBeforeLast('.', missingDelimiterValue = ""),
            typesByQualifiedName = typesByQualifiedName,
        )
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

    private fun abiEntriesBuildListCode(indices: IntRange): CodeBlock {
        val code = CodeBlock.builder()
        code.add("buildList {\n")
        code.indent()
        indices.forEach { index -> code.add("addAll(entriesChunk%L())\n", index) }
        code.unindent()
        code.add("}")
        return code.build()
    }

    private fun abiImplementationEntriesCode(
        plans: List<KotlinTypeProjectionPlan>,
        entryClass: ClassName,
    ): CodeBlock {
        val code = CodeBlock.builder()
        code.add("listOf(\n")
        code.indent()
        plans.forEach { plan ->
            code.add("%T(\n", entryClass)
            code.indent()
            code.add("typeName = %S,\n", plan.type.qualifiedName)
            code.add("writesAbi = %L,\n", plan.typeDeclarationDescriptor.writesAbiDeclaration)
            code.add("writesImplementationClass = %L,\n", plan.typeDeclarationDescriptor.writesImplementationClass)
            code.add("vtableSlots = %L,\n", stringListCode(plan.abiSlotBindings.map { it.constantName }))
            code.add("requiredInterfaces = %L,\n", stringListCode(plan.requiredInterfaceAugmentationDescriptor?.requiredInterfaceNames.orEmpty()))
            code.add("explicitForwards = %L,\n", stringListCode(plan.requiredInterfaceAugmentationDescriptor?.explicitForwardMemberNames.orEmpty()))
            code.add("requiredMappedHelpers = %L,\n", stringListCode(plan.requiredInterfaceAugmentationDescriptor?.mappedHelperPlans.orEmpty().map { it.toSupportPlanString() }))
            code.unindent()
            code.add("),\n")
        }
        code.unindent()
        code.add(")")
        return code.build()
    }

    private fun typeShapeEntriesCode(
        plans: List<KotlinTypeProjectionPlan>,
        entryClass: ClassName,
    ): CodeBlock {
        val code = CodeBlock.builder()
        code.add("listOf(\n")
        code.indent()
        plans.forEach { plan ->
            code.add("%T(\n", entryClass)
            code.indent()
            code.add("typeName = %S,\n", plan.type.qualifiedName)
            code.add("kind = %S,\n", plan.type.kind.name)
            code.add("mappedMembers = %L,\n", stringListCode(plan.customMappedMemberOutputDescriptor?.memberPlans.orEmpty()))
            code.add("mappedCallMode = %S,\n", plan.customMappedMemberOutputDescriptor?.callMode ?: "")
            code.add("mappedExplicit = %L,\n", plan.customMappedMemberOutputDescriptor?.emitsExplicitMembers ?: false)
            code.add("mappedPrivate = %L,\n", plan.customMappedMemberOutputDescriptor?.emitsPrivateMembers ?: false)
            code.add("deferredAuthoringFactoryMembers = %L,\n", stringListCode(plan.moduleActivationAndAuthoringDescriptor?.factoryMemberNames.orEmpty()))
            code.add("deferredModuleActivationEntries = %L,\n", stringListCode(plan.moduleActivationAndAuthoringDescriptor?.moduleActivationFactoryEntries.orEmpty()))
            code.unindent()
            code.add("),\n")
        }
        code.unindent()
        code.add(")")
        return code.build()
    }

    private fun typeShapePlanFunctions(entryClass: ClassName): List<FunSpec> =
        listOf(
            FunSpec.builder("typeShape")
                .addParameter("typeName", String::class)
                .returns(entryClass.copy(nullable = true))
                .addStatement("return TYPES_BY_NAME[typeName]")
                .build(),
            FunSpec.builder("registerBaseTypeMappings")
                .addParameter(
                    "register",
                    Function1::class.asClassName().parameterizedBy(Map::class.asClassName().parameterizedBy(stringTypeName(), stringTypeName()), UNIT),
                )
                .addCode("if (BASE_TYPE_MAPPING_TABLE.isNotEmpty()) {\n    register(BASE_TYPE_MAPPING_TABLE)\n}\n")
                .build(),
            FunSpec.builder("registerAuthoringMetadataMappings")
                .addParameter(
                    "register",
                    Function1::class.asClassName().parameterizedBy(Map::class.asClassName().parameterizedBy(stringTypeName(), stringTypeName()), UNIT),
                )
                .addCode("if (AUTHORING_METADATA_MAPPING_TABLE.isNotEmpty()) {\n    register(AUTHORING_METADATA_MAPPING_TABLE)\n}\n")
                .build(),
            FunSpec.builder("deferredAuthoringFactoryEntries")
                .returns(List::class.asClassName().parameterizedBy(Pair::class.asClassName().parameterizedBy(stringTypeName(), stringTypeName())))
                .addCode(
                    "return TYPES.flatMap { type ->\n" +
                        "    type.deferredModuleActivationEntries.map { factoryMember -> type.typeName to factoryMember }\n" +
                        "}\n",
                )
                .build(),
            toArrowMapFunction(),
        )

    private fun toArrowMapFunction(): FunSpec =
        FunSpec.builder("toArrowMap")
            .addModifiers(KModifier.PRIVATE)
            .receiver(stringListTypeName())
            .returns(Map::class.asClassName().parameterizedBy(stringTypeName(), stringTypeName()))
            .addCode(
                "return mapNotNull { entry ->\n" +
                    "    val separator = entry.indexOf(\"->\")\n" +
                    "    if (separator < 0) null else entry.substring(0, separator) to entry.substring(separator + 2)\n" +
                    "}.toMap()\n",
            )
            .build()

    private fun namespaceAdditionEntriesCode(
        inventory: WinRTMetadataProjectionInventory,
        entryClass: ClassName,
    ): CodeBlock {
        val code = CodeBlock.builder()
        code.add("listOf(\n")
        code.indent()
        inventory.namespaceAdditions.forEach { addition ->
            code.add("%T(\n", entryClass)
            code.indent()
            code.add("namespace = %S,\n", addition.namespace)
            code.add("kind = %S,\n", addition.kind.name)
            code.add("sourceFiles = %L,\n", stringListCode(addition.sourceFiles))
            code.add("generatedTypeNames = %L,\n", stringListCode(addition.generatedTypeNames))
            code.unindent()
            code.add("),\n")
        }
        code.unindent()
        code.add(")")
        return code.build()
    }

    private fun WinRTMetadataProjectionInventory.withoutSourceAdditions(
        excludedTypeNames: Set<String>,
    ): WinRTMetadataProjectionInventory {
        if (excludedTypeNames.isEmpty()) {
            return this
        }
        return copy(
            namespaceAdditions = namespaceAdditions.mapNotNull { addition ->
                if (addition.generatedTypeNames.isEmpty()) {
                    addition
                } else {
                    val generatedTypeNames = addition.generatedTypeNames.filterNot(excludedTypeNames::contains)
                    generatedTypeNames.takeIf { it.isNotEmpty() }?.let { addition.copy(generatedTypeNames = it) }
                }
            },
        )
    }

    private fun authoringWrapperEntriesCode(
        entries: List<Pair<KotlinTypeProjectionPlan, io.github.composefluent.winrt.metadata.WinRTAuthoredMetadataTypeMapping>>,
        entryClass: ClassName,
    ): CodeBlock {
        val code = CodeBlock.builder()
        code.add("listOf(\n")
        code.indent()
        entries.sortedBy { it.first.type.qualifiedName }.forEach { (plan, mapping) ->
            code.add("%T(\n", entryClass)
            code.indent()
            code.add("projectedTypeName = %S,\n", mapping.projectedTypeName)
            code.add("metadataTypeName = %S,\n", mapping.metadataTypeName)
            code.add("kind = %S,\n", plan.type.kind.name)
            code.add("defaultInterfaceName = %L,\n", nullableStringCode(plan.type.defaultInterfaceName))
            code.add("implementedInterfaceNames = %L,\n", stringListCode(plan.type.implementedInterfaces.map { it.interfaceName }))
            code.add("factoryMemberNames = %L,\n", stringListCode(plan.moduleActivationAndAuthoringDescriptor?.factoryMemberNames.orEmpty()))
            code.add("composableBaseTypeName = %L,\n", nullableStringCode(plan.type.baseTypeName))
            code.unindent()
            code.add("),\n")
        }
        code.unindent()
        code.add(")")
        return code.build()
    }

    private fun authoringAbiClassEntriesCode(
        entries: List<KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        entryClass: ClassName,
    ): CodeBlock {
        val code = CodeBlock.builder()
        code.add("listOf(\n")
        code.indent()
        entries.sortedBy { it.type.qualifiedName }.forEach { plan ->
            val defaultInterface = plan.type.defaultInterfaceName?.let { semanticHelpers.resolveType(WinRTTypeRef.fromDisplayName(it), plan.type.namespace) }
            val defaultInterfaceIsExclusiveTo = defaultInterface?.isExclusiveTo == true
            code.add("%T(\n", entryClass)
            code.indent()
            code.add("projectedTypeName = %S,\n", plan.type.qualifiedName)
            code.add("abiTypeName = %S,\n", "ABI.${plan.type.qualifiedName}")
            code.add("ccwTypeName = %S,\n", "ABI.${plan.type.qualifiedName}")
            code.add("defaultInterfaceName = %L,\n", nullableStringCode(plan.type.defaultInterfaceName))
            code.add("defaultInterfaceIsExclusiveTo = %L,\n", defaultInterfaceIsExclusiveTo)
            code.add("marshalerFamily = %S,\n", if (defaultInterfaceIsExclusiveTo) "MarshalInspectable" else "MarshalInterface")
            code.add("operations = ABI_OPERATIONS,\n")
            code.unindent()
            code.add("),\n")
        }
        code.unindent()
        code.add(")")
        return code.build()
    }

    private fun authoringCustomQiEntriesCode(
        entries: List<KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        entryClass: ClassName,
    ): CodeBlock {
        val code = CodeBlock.builder()
        code.add("listOf(\n")
        code.indent()
        entries.sortedBy { it.type.qualifiedName }.forEach { plan ->
            val descriptor = semanticHelpers.customQueryInterfaceDescriptor(plan.type)
            code.add("%T(\n", entryClass)
            code.indent()
            code.add("projectedTypeName = %S,\n", descriptor.classTypeName)
            code.add("visibility = %S,\n", descriptor.visibility)
            code.add("overridableModifier = %S,\n", descriptor.overridableModifier)
            code.add("overridableInterfaceNames = %L,\n", stringListCode(descriptor.overridableInterfaceNames))
            code.add("delegatesToBase = %L,\n", descriptor.delegatesToBase)
            code.add("notHandledInterfaceNames = NOT_HANDLED_INTERFACE_NAMES,\n")
            code.add("forwardTarget = %S,\n", "NativeObject.TryAs")
            code.unindent()
            code.add("),\n")
        }
        code.unindent()
        code.add(")")
        return code.build()
    }

    private fun authoringActivationFactoryEntriesCode(
        entries: List<KotlinTypeProjectionPlan>,
        semanticHelpers: WinRTMetadataSemanticHelpers,
        entryClass: ClassName,
    ): CodeBlock {
        val code = CodeBlock.builder()
        code.add("listOf(\n")
        code.indent()
        entries.sortedBy { it.type.qualifiedName }.forEach { plan ->
            val factory = plan.factorySurfaceDescriptor ?: semanticHelpers.factorySurfaceDescriptor(plan.type)
            val isActivatable = authoredRuntimeClassHasDefaultActivation(plan, semanticHelpers)
            val activatableInterfaces = factory.constructorFactories
            val staticInterfaces = factory.staticMemberTargets
            val composableInterfaces = factory.composableFactories
            code.add("%T(\n", entryClass)
            code.indent()
            code.add("projectedTypeName = %S,\n", plan.type.qualifiedName)
            code.add("serverFactoryTypeName = %S,\n", "ABI.${plan.type.qualifiedName}ServerActivationFactory")
            code.add("isActivatable = %L,\n", isActivatable)
            code.add("implementsIActivationFactory = true,\n")
            code.add("factoryInterfaceNames = %L,\n", stringListCode((activatableInterfaces + staticInterfaces + composableInterfaces).distinct()))
            code.add("activatableFactoryInterfaceNames = %L,\n", stringListCode(activatableInterfaces))
            code.add("staticFactoryInterfaceNames = %L,\n", stringListCode(staticInterfaces))
            code.add("activatableFactoryMemberNames = %L,\n", stringListCode(authoringFactoryMemberReferences(plan, activatableInterfaces)))
            code.add("staticFactoryMemberNames = %L,\n", stringListCode(authoringFactoryMemberReferences(plan, staticInterfaces)))
            code.add("composableFactoryMemberNames = %L,\n", stringListCode(authoringFactoryMemberReferences(plan, composableInterfaces)))
            code.add("makeMethod = %S,\n", "MarshalInspectable.CreateMarshaler2(IID.IActivationFactory).Detach")
            code.add("activateInstanceBehavior = %S,\n", if (isActivatable) "newProjectedInstanceToMarshalInspectable" else "notImplemented")
            code.add("runClassConstructorTypeName = %S,\n", plan.type.qualifiedName)
            code.unindent()
            code.add("),\n")
        }
        code.unindent()
        code.add(")")
        return code.build()
    }

    private fun authoredRuntimeClassHasDefaultActivation(
        plan: KotlinTypeProjectionPlan,
        semanticHelpers: WinRTMetadataSemanticHelpers,
    ): Boolean =
        !semanticHelpers.isStatic(plan.type) &&
            plan.type.activation.isActivatable &&
            plan.type.activation.activatableFactoryInterfaceName == null

    private fun authoringFactoryMemberReferences(
        plan: KotlinTypeProjectionPlan,
        interfaceNames: List<String>,
    ): List<String> =
        interfaceNames
            .flatMap { interfaceName ->
                val interfaceType = plan.typesByQualifiedName[interfaceName]
                    ?: plan.typesByQualifiedName[interfaceName.substringBefore('<').removeSuffix("?")]
                    ?: throw IllegalArgumentException(
                        "Support renderer requires authored runtime class ${plan.type.qualifiedName} factory interface $interfaceName to be present before rendering authoring activation factory members.",
                    )
                buildList {
                    interfaceType.methods.forEach { add("$interfaceName.${it.name}") }
                    interfaceType.properties.forEach { add("$interfaceName.${it.name}") }
                    interfaceType.events.forEach { add("$interfaceName.${it.name}") }
                }
            }
            .distinct()
            .sorted()

    private fun authoringModuleActivationFactoryEntriesCode(
        entries: List<KotlinTypeProjectionPlan>,
        entryClass: ClassName,
    ): CodeBlock {
        val code = CodeBlock.builder()
        code.add("listOf(\n")
        code.indent()
        entries.sortedBy { it.type.qualifiedName }.forEach { plan ->
            code.add("%T(\n", entryClass)
            code.indent()
            code.add("runtimeClassName = %S,\n", plan.type.qualifiedName)
            code.add("serverFactoryTypeName = %S,\n", "ABI.${plan.type.qualifiedName}ServerActivationFactory")
            code.unindent()
            code.add("),\n")
        }
        code.unindent()
        code.add(")")
        return code.build()
    }

    private fun nullableStringCode(value: String?): CodeBlock =
        value?.let { CodeBlock.of("%S", it) } ?: CodeBlock.of("null")

    private fun stringListCode(values: List<String>): CodeBlock {
        if (values.isEmpty()) {
            return CodeBlock.of("emptyList()")
        }
        val code = CodeBlock.builder()
        code.add("listOf(")
        values.forEachIndexed { index, value ->
            if (index > 0) code.add(", ")
            code.add("%S", value)
        }
        code.add(")")
        return code.build()
    }

    private fun stringTypeName(): TypeName = String::class.asClassName()

    private fun stringListTypeName(): TypeName =
        List::class.asClassName().parameterizedBy(stringTypeName())

    private fun io.github.composefluent.winrt.metadata.WinRTRequiredMappedHelperPlanDescriptor.toSupportPlanString(): String =
        listOf(
            interfaceName,
            memberFamily,
            callMode,
            "helper=${helperWrapperName.orEmpty()}",
            "adapter=${adapterFieldName.orEmpty()}",
            "private=$emitsPrivateMembers",
            "mappedHelpers=$emitsMappedTypeHelpers",
            "removeEnumerable=$removesNonGenericEnumerable",
            "removeGeneric=${removesGenericEnumerableName.orEmpty()}",
        ).joinToString("|")

    private companion object {
        const val SUPPORT_PACKAGE = "io.github.composefluent.winrt.projections.support"
        const val PROJECTION_REGISTRAR_CHUNK_SIZE = 64
        const val TYPE_SHAPE_DESCRIPTOR_LIST_SEPARATOR = "\u001F"
        const val WINDOWS_FOUNDATION_ISTRINGABLE_TYPE_NAME = "Windows.Foundation.IStringable"
    }
}

private data class EventInboundCallSite(
    val eventTypeName: String,
    val functionName: String,
    val function: FunSpec,
)

internal fun List<KotlinTypeProjectionPlan>.projectedInterfaceCcwInputPlans(
    retainStaticBinding: (KotlinTypeProjectionPlan, KotlinProjectionStaticMemberBinding) -> Boolean = { _, _ -> true },
    retainInstanceBinding: (KotlinTypeProjectionPlan, KotlinProjectionInstanceMemberBinding) -> Boolean = { _, _ -> true },
): List<KotlinTypeProjectionPlan> {
    val plansByQualifiedName = associateBy { plan -> plan.type.qualifiedName }
    val inputTypeNames = asSequence()
        .flatMap { plan ->
            sequenceOf(
                plan.instanceMemberBindings.asSequence().filter { retainInstanceBinding(plan, it) }
                    .flatMap { binding -> binding.parameterBindings.asSequence() },
                plan.staticMemberBindings.asSequence().filter { retainStaticBinding(plan, it) }
                    .flatMap { binding -> binding.parameterBindings.asSequence() },
            ).flatten()
        }
        .map(KotlinProjectionAbiParameterBinding::typeBinding)
        .filter { binding -> binding.kind == KotlinProjectionAbiValueKind.ProjectedInterface }
        .map { binding -> binding.resolvedTypeName.substringBefore('<').removeSuffix("?") }
        .toSet()
    return inputTypeNames
        .mapNotNull(plansByQualifiedName::get)
        .filter { plan -> plan.type.kind == WinRTTypeKind.Interface }
        .sortedBy { plan -> plan.type.qualifiedName }
}

private data class AuthoringServerFactoryInterface(
    val name: String,
    val kinds: Set<AuthoringServerFactoryInterfaceKind>,
)

private enum class AuthoringServerFactoryInterfaceKind {
    Constructor,
    Static,
    Composable,
}
