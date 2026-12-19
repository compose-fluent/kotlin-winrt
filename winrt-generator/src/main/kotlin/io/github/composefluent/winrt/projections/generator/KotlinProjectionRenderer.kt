package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.MemberName

import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTAbiMarshalerPlanDescriptor
import io.github.composefluent.winrt.metadata.WinRTAbiMarshalerSlotDescriptor
import io.github.composefluent.winrt.metadata.WinRTCustomMappedMemberOutputDescriptor
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTEventInvokeDescriptor
import io.github.composefluent.winrt.metadata.WinRTFactorySurfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTFundamentalType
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
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTObjectReferencePlanDescriptor
import io.github.composefluent.winrt.metadata.WinRTObjectReferenceSurfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTRequiredInterfaceAugmentationDescriptor
import io.github.composefluent.winrt.metadata.WinRTSignatureWriterDescriptor
import io.github.composefluent.winrt.metadata.WinRTTypeDeclarationDescriptor
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTMetadataValidationOptions
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.guidSignatureFragment
import io.github.composefluent.winrt.metadata.metadataParameterCategoryFor
import io.github.composefluent.winrt.metadata.projectedPropertyTypeName
import io.github.composefluent.winrt.metadata.requireValidForProjection
import io.github.composefluent.winrt.metadata.semanticHelpers
import io.github.composefluent.winrt.metadata.isWinRTGuidTypeName
import io.github.composefluent.winrt.metadata.isWinRTObjectTypeName
import io.github.composefluent.winrt.metadata.isWinRTTypeTypeName
import io.github.composefluent.winrt.metadata.isWinRTVoidTypeName
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName
import io.github.composefluent.winrt.runtime.ActivationFactory
import io.github.composefluent.winrt.runtime.ComObjectReference
import io.github.composefluent.winrt.runtime.ComVtableInvoker
import io.github.composefluent.winrt.runtime.HResult
import io.github.composefluent.winrt.runtime.HString
import io.github.composefluent.winrt.runtime.IUnknownReference
import io.github.composefluent.winrt.runtime.IWinRTObject
import io.github.composefluent.winrt.runtime.Marshaler
import io.github.composefluent.winrt.runtime.PlatformAbi
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.RawAddress
import io.github.composefluent.winrt.runtime.NativeNestedStructFieldSpec
import io.github.composefluent.winrt.runtime.WinRTNativeProjectionInput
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
import io.github.composefluent.winrt.runtime.WinRTInt32EnumValue
import io.github.composefluent.winrt.runtime.WinRTUInt32EnumValue
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.INT
import com.squareup.kotlinpoet.LONG
import com.squareup.kotlinpoet.BOOLEAN
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.WildcardTypeName
import com.squareup.kotlinpoet.asClassName
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.OffsetDateTime
import kotlin.collections.AbstractList
import kotlin.collections.AbstractMap
import kotlin.LazyThreadSafetyMode
import kotlin.io.path.extension

class KotlinProjectionRenderer(
    internal val useInterfaceProjectionArtifacts: Boolean = false,
    internal val suppressProjectedMemberSlotConstants: Boolean = false,
    internal val projectedSlotLiterals: Map<KotlinProjectionSlotLiteralKey, Int> = emptyMap(),
    internal val useWinUIXamlTypeRedirects: Boolean = false,
    internal val useKotlinDurationAlias: Boolean = false,
    internal val modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport? = null,
    internal val supportOwnerIdentity: String? = null,
    internal val projectedInterfaceCcwInputTypeNames: Set<String> = emptySet(),
    internal val guidSignatureHelpers: WinRTMetadataSemanticHelpers? = null,
    internal val nativeStaticMemberDemand: Set<String>? = null,
    internal val nativeAbiOnlyInterfaces: Set<String> = emptySet(),
    internal val nativeInstanceMemberDemand: NativeInstanceMemberDemand? = null,
) {
    internal fun retainsFactories(plan: KotlinTypeProjectionPlan): Boolean =
        nativeInstanceMemberDemand?.retainsFactories(plan.type.qualifiedName) != false
    internal fun retainsStaticMember(plan: KotlinTypeProjectionPlan, vararg names: String): Boolean =
        retainsNativeStaticMember(nativeStaticMemberDemand, plan.type.qualifiedName, *names)
    internal fun retainsInstanceMember(plan: KotlinTypeProjectionPlan, name: String): Boolean =
        nativeInstanceMemberDemand?.retain(plan.type.qualifiedName, name) != false

    internal var fileIids: KotlinProjectionFileIids? = null
    internal var runtimeClassRegistration: MemberName? = null
    // Redirects and mapping options belong to this renderer. Value and generic argument
    // nullability also depend on the current model, including names in declaration positions.
    internal val resolvedTypeNames = HashMap<String, ResolvedProjectionTypeName>()
    internal val callSiteRecipes = if (modulePlatformAbiCalls?.sharesTypedInputs == true) {
        HashMap<Pair<KotlinProjectionAbiTypeBinding, WinRTMetadataParameterCategory?>, KotlinProjectionCallSiteRecipePlan>()
    } else null
    internal var projectionTypesByQualifiedName: Map<String, WinRTTypeDefinition> = emptyMap()
        set(value) {
            if (field !== value) {
                resolvedTypeNames.clear()
                callSiteRecipes?.clear()
            }
            field = value
        }
    private var cachedRuntimeClassForwardTargetsPlan: KotlinTypeProjectionPlan? = null
    private var cachedRuntimeClassForwardTargets: Map<String, RuntimeClassInterfaceProjectionForwardTarget> = emptyMap()
    private var cachedGuidSignatureTypes: Map<String, WinRTTypeDefinition>? = null
    private var cachedGuidSignatureHelpers: WinRTMetadataSemanticHelpers? = null

    internal fun withModulePlatformAbiCalls(
        calls: KotlinModulePlatformAbiCallSupport?,
        ownerIdentity: String? = supportOwnerIdentity,
        useInterfaceProjectionArtifacts: Boolean = this.useInterfaceProjectionArtifacts,
        guidSignatureHelpers: WinRTMetadataSemanticHelpers? = this.guidSignatureHelpers,
    ): KotlinProjectionRenderer = KotlinProjectionRenderer(
        useInterfaceProjectionArtifacts = useInterfaceProjectionArtifacts,
        suppressProjectedMemberSlotConstants = suppressProjectedMemberSlotConstants,
        projectedSlotLiterals = projectedSlotLiterals,
        useWinUIXamlTypeRedirects = useWinUIXamlTypeRedirects,
        useKotlinDurationAlias = useKotlinDurationAlias,
        modulePlatformAbiCalls = calls,
        supportOwnerIdentity = ownerIdentity,
        projectedInterfaceCcwInputTypeNames = projectedInterfaceCcwInputTypeNames,
        guidSignatureHelpers = guidSignatureHelpers,
        nativeStaticMemberDemand = nativeStaticMemberDemand,
        nativeAbiOnlyInterfaces = nativeAbiOnlyInterfaces,
        nativeInstanceMemberDemand = nativeInstanceMemberDemand,
    )

    /**
     * Walks the declaration shape to prepare typed ABI call sites without creating a generated
     * file or formatting a KotlinPoet FileSpec. The same render helpers are reused so collection
     * and final output cannot drift into separate ABI classification rules.
     */
    internal fun collectCallSites(plan: KotlinTypeProjectionPlan) {
        projectionTypesByQualifiedName = plan.typesByQualifiedName
        // Inbound delegate declarations contain managed calls and annotations only. They do
        // not register outbound ABI calls; emit them once in the final projection pass.
        collectCallSitePlans(plan)
    }

    private fun collectCallSitePlans(plan: KotlinTypeProjectionPlan) {
        when (plan.declarationKind) {
            KotlinProjectionDeclarationKind.Interface -> collectInterfaceCallSites(plan)
            KotlinProjectionDeclarationKind.Class -> collectClassCallSites(plan)
            KotlinProjectionDeclarationKind.Delegate -> plan.delegateInvokeShape
                ?.takeIf { shape -> supportsProjectedDelegateObjectMarshaller(plan, shape) }
                ?.let(::collectDelegateCallSite)
            KotlinProjectionDeclarationKind.Enum,
            KotlinProjectionDeclarationKind.Struct,
            -> Unit
        }
    }

    internal fun collectCallSite(
        callPlan: KotlinProjectionAbiCallPlan,
        hResultPolicy: io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteHResultPolicy? = null,
        callerOwnedResultType: TypeName? = null,
    ) {
        val support = modulePlatformAbiCalls ?: return
        val invocation = composeTypedProjectionCallSite(
            callPlan = callPlan,
            callSiteSupport = support,
            hResultPolicy = hResultPolicy,
            callerOwnedResultType = callerOwnedResultType,
        )
        support.observe(invocation)
    }

    private fun collectBindingCallSite(
        bindingName: String,
        returnBinding: KotlinProjectionAbiTypeBinding,
        parameterBindings: List<KotlinProjectionAbiParameterBinding>,
        marshalerPlanDescriptor: WinRTAbiMarshalerPlanDescriptor? = null,
        suppressHResultCheck: Boolean = false,
    ) {
        buildAbiCallPlan(
            returnBinding = returnBinding,
            parameterBindings = parameterBindings,
            marshalerPlanDescriptor = marshalerPlanDescriptor,
            suppressHResultCheck = suppressHResultCheck,
        )?.let { callPlan -> collectCallSite(callPlan) }
    }

    private fun collectDelegateCallSite(invokeShape: KotlinProjectionDelegateInvokeShape) {
        buildAbiCallPlan(
            returnBinding = invokeShape.returnBinding,
            parameterBindings = invokeShape.parameterBindings,
        )?.let { callPlan -> collectCallSite(callPlan) }
    }

    internal fun collectInterfaceNativeProjectionCallSites(
        plan: KotlinTypeProjectionPlan,
        genericArguments: List<WinRTTypeRef> = emptyList(),
        genericTypeArguments: List<KotlinProjectionAbiTypeBinding> = emptyList(),
        interfaceInstanceName: String = plan.type.qualifiedName,
    ) {
        val proxyBindings = collectInterfaceNativeProjectionProxyBindings(
            plan = plan,
            interfaceInstanceName = interfaceInstanceName,
            genericArguments = genericArguments,
            genericTypeArguments = genericTypeArguments,
        )
        proxyBindings.forEach { proxyBinding ->
            val interfaceType = proxyBinding.interfaceType
            interfaceType.methods
                .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
                .filter { retainsInstanceMember(plan, it.projectedMethodName()) }
                .forEach { method ->
                    collectInterfaceProxyMethodCallSite(
                        slotInterfaceType = interfaceType,
                        method = method,
                        typesByQualifiedName = plan.typesByQualifiedName,
                        genericTypeArguments = proxyBinding.genericTypeArguments,
                    )
                }
            interfaceType.properties
                .filterNot(WinRTPropertyDefinition::isStatic)
                .filter { it.hasNativeProjectionPropertyAccessor() }
                .filter { retainsInstanceMember(plan, it.name.replaceFirstChar(Char::lowercase)) }
                .forEach { property ->
                    collectInterfaceProxyPropertyCallSites(
                        slotInterfaceType = interfaceType,
                        property = property,
                        typesByQualifiedName = plan.typesByQualifiedName,
                        genericTypeArguments = proxyBinding.genericTypeArguments,
                    )
                }
        }
    }

    internal fun collectInterfaceProxyMethodCallSite(
        slotInterfaceType: WinRTTypeDefinition,
        method: WinRTMethodDefinition,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
        genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
    ) {
        val returnBinding = renderAbiTypeBinding(
            method.returnTypeName,
            typesByQualifiedName,
            slotInterfaceType.namespace,
        ).substituteGenericTypeArguments(genericTypeArguments)
        val parameterBindings = method.parameters.map { parameter ->
            KotlinProjectionAbiParameterBinding(
                name = parameter.name,
                typeBinding = renderAbiTypeBinding(
                    parameter.typeName,
                    typesByQualifiedName,
                    slotInterfaceType.namespace,
                ).substituteGenericTypeArguments(genericTypeArguments),
                category = metadataParameterCategoryFor(parameter),
            )
        }
        collectBindingCallSite(
            bindingName = "${slotInterfaceType.qualifiedName}.${method.name}",
            returnBinding = returnBinding,
            parameterBindings = parameterBindings,
            suppressHResultCheck = method.isNoException,
        )
    }

    internal fun collectInterfaceProxyPropertyCallSites(
        slotInterfaceType: WinRTTypeDefinition,
        property: WinRTPropertyDefinition,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
        genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
    ) {
        val propertyTypeName = property
            .projectedPropertyTypeName(slotInterfaceType.qualifiedName, typesByQualifiedName)
            .substituteProjectedGenericTypeArguments(genericTypeArguments)
        if (property.hasNativeProjectionGetterAccessor()) {
            collectBindingCallSite(
                bindingName = "${slotInterfaceType.qualifiedName}.${property.name}.get",
                returnBinding = renderAbiTypeBinding(
                    property.projectedPropertyTypeName(slotInterfaceType.qualifiedName, typesByQualifiedName),
                    typesByQualifiedName,
                    slotInterfaceType.namespace,
                ).substituteGenericTypeArguments(genericTypeArguments),
                parameterBindings = emptyList(),
                suppressHResultCheck = property.isNoException,
            )
        }
        if (!property.isReadOnly && property.hasNativeProjectionSetterAccessor()) {
            collectBindingCallSite(
                bindingName = "${slotInterfaceType.qualifiedName}.${property.name}.set",
                returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                parameterBindings = listOf(
                    KotlinProjectionAbiParameterBinding(
                        name = "value",
                        typeBinding = renderAbiTypeBinding(
                            propertyTypeName,
                            typesByQualifiedName,
                            slotInterfaceType.namespace,
                        ),
                    ),
                ),
                suppressHResultCheck = property.isNoException,
            )
        }
    }

    private fun collectInterfaceCallSites(plan: KotlinTypeProjectionPlan) {
        if (canRenderInterfaceProxy(plan)) {
            collectInterfaceNativeProjectionCallSites(plan)
            plan.mutableCollectionBindings.forEach { binding ->
                renderMutableCollectionDelegateInitializer(interfaceNativeProjectionCollectionBinding(plan, binding))
            }
            plan.readOnlyCollectionBindings
                .filterNot { readOnlyBinding ->
                    plan.mutableCollectionBindings.any { mutableBinding -> mutableBinding.covers(readOnlyBinding) }
                }
                .forEach { binding ->
                    renderReadOnlyCollectionDelegateInitializer(interfaceNativeProjectionCollectionBinding(plan, binding))
                }
            if (plan.usesMappedDisposableAugmentation || plan.hasDirectMappedDisposableSuperinterface) {
                collectNativeProjectionCloseCallSite()
            }
        }
    }

    private fun collectClassCallSites(plan: KotlinTypeProjectionPlan) {
        val mappedCollectionMemberNames = mappedCollectionMemberNames(plan)
        plan.mutableCollectionBindings.forEach(::renderMutableCollectionDelegateInitializer)
        plan.readOnlyCollectionBindings
            .filterNot { readOnlyBinding ->
                plan.mutableCollectionBindings.any { mutableBinding -> mutableBinding.covers(readOnlyBinding) }
            }
            .forEach(::renderReadOnlyCollectionDelegateInitializer)

        val requiredIteratorBinding = requiredIteratorBinding(plan)
        val requiredForwardSuppressedMemberNames = if (requiredIteratorBinding != null) {
            mappedCollectionMemberNames + requiredIteratorMemberNames
        } else {
            mappedCollectionMemberNames
        }
        collectRequiredInterfaceForwardCallSites(plan, requiredForwardSuppressedMemberNames)

        plan.type.methods
            .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
            .filter { retainsInstanceMember(plan, it.projectedMethodName()) }
            .filterNot { it.isMappedCollectionRuntimeMethod(plan, mappedCollectionMemberNames) }
            .filterNot { method -> isRuntimeClassDelegatedMember(plan, method.abiSlotConstantName(plan.type.methods)) }
            .filterNot { method ->
                plan.instanceMemberBindings
                    .firstOrNull { it.bindingName == method.abiSlotConstantName(plan.type.methods) }
                    ?.isRuntimeOwnedMappedBinding == true
            }
            .filterNot { method ->
                plan.instanceMemberBindings
                    .firstOrNull { it.bindingName == method.abiSlotConstantName(plan.type.methods) }
                    ?.isMappedRuntimeHelperBinding == true
            }
            .filterNot { plan.usesMappedDisposableAugmentation && it.name == "Close" && it.parameters.isEmpty() }
            .filterNot { plan.usesMappedDataErrorInfoAugmentation && it.name == "GetErrors" }
            .forEach { method ->
                val binding = plan.instanceMemberBindings.firstOrNull { it.bindingName == method.abiSlotConstantName(plan.type.methods) }
                if (runtimeClassForwardTarget(plan, binding) == null) {
                    prepareBoundMethodCall(plan, method)?.second?.let(::collectCallSite)
                }
            }
        plan.type.properties
            .filterNot { it.isStatic }
            .filter { retainsInstanceMember(plan, it.name.replaceFirstChar(Char::lowercase)) }
            .filter { it.hasNativeProjectionGetterAccessor() }
            .filterNot { it.isMappedCollectionRuntimeProperty(plan, mappedCollectionMemberNames) }
            .filterNot { property -> isRuntimeClassDelegatedMember(plan, "${property.name.uppercase()}_GETTER_SLOT") }
            .filterNot { property ->
                plan.instanceMemberBindings
                    .firstOrNull { it.bindingName == "${property.name.uppercase()}_GETTER_SLOT" }
                    ?.isRuntimeOwnedMappedBinding == true
            }
            .filterNot { property ->
                plan.instanceMemberBindings
                    .firstOrNull { it.bindingName == "${property.name.uppercase()}_GETTER_SLOT" }
                    ?.isMappedRuntimeHelperBinding == true
            }
            .filterNot { plan.usesMappedDataErrorInfoAugmentation && it.name == "HasErrors" }
            .forEach { property ->
                if (runtimeClassPropertyForwardTarget(plan, property) == null) {
                    prepareBoundPropertyCalls(plan, property).forEach { (_, callPlan) -> collectCallSite(callPlan) }
                }
            }

        val staticMethods = plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedStaticMethod)
        val staticProperties = plan.type.properties.filter { it.isStatic }
        mergedStaticMethods(plan, staticMethods).filter { retainsStaticMember(plan, it.projectedMethodName()) }
            .filterNot { isActivationFactoryCreateMethod(plan, it) }.forEach { method ->
            plan.staticMemberBindings.firstOrNull { it.bindingName == staticMethodBindingName(plan, method) }
                ?.let { collectCallSite(prepareBoundStaticInvocation(it)) }
        }
        mergedStaticProperties(plan, staticProperties).filter { retainsStaticMember(plan, it.name.replaceFirstChar(Char::lowercase)) }.forEach { property ->
            val getter = plan.staticMemberBindings.firstOrNull { it.bindingName == "STATIC_${property.name.uppercase()}_GETTER_SLOT" }
            if (getter != null) {
                collectCallSite(prepareBoundStaticInvocation(getter))
                if (!property.isReadOnly) plan.staticMemberBindings.firstOrNull { it.bindingName == "STATIC_${property.name.uppercase()}_SETTER_SLOT" }
                    ?.let { collectCallSite(prepareBoundStaticInvocation(it)) }
            }
        }
        // Static events use runtime event sources; without an add binding the
        // fallback is an error stub, so neither path registers an outbound call.
        collectFactoryCallSites(plan)
    }

    private fun collectNativeProjectionCloseCallSite() {
        val callPlan = requireAbiCallPlan(
            bindingName = "Windows.Foundation.IClosable.Close",
            returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
            parameterBindings = emptyList(),
        )
        collectCallSite(callPlan)
    }

    fun render(plan: KotlinTypeProjectionPlan): KotlinProjectionFile = withFileIids(plan.type.name) { renderInternal(plan, renderContents = true) }

    internal fun renderStructured(plan: KotlinTypeProjectionPlan): KotlinProjectionFile =
        withFileIids(plan.type.name) { renderInternal(plan, renderContents = false) }

    private fun renderInternal(
        plan: KotlinTypeProjectionPlan,
        renderContents: Boolean,
    ): KotlinProjectionFile {
        projectionTypesByQualifiedName = plan.typesByQualifiedName
        val file = FileSpec.builder(plan.packageName, plan.type.name)
            .addGeneratedProjectionSuppressions()
            .addGeneratedProjectionAtomicOptIn()
            .apply {
                if (useKotlinDurationAlias) {
                    addAliasedImport(KOTLIN_DURATION_CLASS_NAME, KOTLIN_DURATION_ALIAS_CLASS_NAME.simpleName)
                }
            }
            .apply {
                if (plan.declarationKind == KotlinProjectionDeclarationKind.Delegate) {
                    val invokeShape = plan.delegateInvokeShape
                    if (invokeShape != null && supportsProjectedDelegateStaticInbound(plan, invokeShape)) {
                        addFunction(renderDelegateSamAdapter(plan))
                        addFunction(renderDelegateInlineSamAdapter(plan))
                        addFunction(
                            renderDelegateInboundCallSite(
                                plan = plan,
                                invokeMethod = requireDelegateInvokeMethod(plan.type),
                                invokeShape = invokeShape,
                            ),
                        )
                    }
                }
            }
            .apply {
                addType(renderType(plan))
                fileIids?.properties?.values?.forEach(::addProperty)
            }
            .build()
        return file.projectionFile(plan.relativePath, renderContents)
    }

    internal fun renderType(plan: KotlinTypeProjectionPlan): TypeSpec = when (plan.declarationKind) {
        KotlinProjectionDeclarationKind.Interface -> renderInterfaceShell(plan)
        KotlinProjectionDeclarationKind.Class -> renderClassShell(plan)
        KotlinProjectionDeclarationKind.Enum -> renderEnumShell(plan)
        KotlinProjectionDeclarationKind.Struct -> renderStruct(plan)
        KotlinProjectionDeclarationKind.Delegate -> renderDelegate(plan)
    }.let { type ->
        if (plan.declarationKind in setOf(KotlinProjectionDeclarationKind.Class, KotlinProjectionDeclarationKind.Interface))
            nativeInstanceMemberDemand?.apply(type, plan) ?: type else type
    }


    internal fun renderInterfaceShell(plan: KotlinTypeProjectionPlan): TypeSpec {
        val builder = TypeSpec.interfaceBuilder(plan.type.name)
        applyCommonTypeShape(builder, plan)
        plan.type.implementedInterfaces.forEach { implemented ->
            builder.addSuperinterface(resolveTypeName(implemented.interfaceName))
        }
        plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
            .filter { retainsInstanceMember(plan, it.projectedMethodName()) }.forEach { builder.addFunction(renderInterfaceMethod(it)) }
        plan.type.properties.filterNot { it.isStatic }.filter { it.hasNativeProjectionPropertyAccessor() }
            .filter { retainsInstanceMember(plan, it.name.replaceFirstChar(Char::lowercase)) }.forEach { property ->
            val getterResolution = property
                .takeIf { !it.hasNativeProjectionGetterAccessor() && it.hasNativeProjectionSetterAccessor() }
                ?.let { findNativeProjectionGetterInterface(plan.type, it, plan.typesByQualifiedName) }
            builder.addProperty(
                renderInterfaceProperty(
                    plan.type.qualifiedName,
                    property,
                    plan.typesByQualifiedName,
                    override = getterResolution?.fromBaseInterface == true,
                ),
            )
        }
        plan.type.events.filterNot { it.isStatic }
            .filter { retainsInstanceMember(plan, it.name.replaceFirstChar(Char::lowercase)) }.forEach { event ->
            addEventProperty(builder, event, eventInvokeDescriptor = null, abstract = true)
            renderEventFunctions(event, abstract = true).forEach(builder::addFunction)
        }
        if (canRenderInterfaceProxy(plan)) {
            builder.addType(renderInterfaceNativeProjection(plan))
        }
        appendCompanionShells(builder, plan)
        return builder.build()
    }

    internal fun renderInterfaceNativeProjection(plan: KotlinTypeProjectionPlan): TypeSpec =
        renderInterfaceNativeProjection(
            plan = plan,
            projectedType = plan.projectedSelfTypeName(),
            interfaceInstanceName = plan.type.qualifiedName,
            genericArguments = emptyList(),
            genericTypeArguments = emptyList(),
            primaryTypeHandleExpression = null,
        )

    internal fun renderClosedInterfaceNativeProjection(
        plan: KotlinTypeProjectionPlan,
        projectedType: TypeName,
        interfaceInstanceName: String,
        genericArguments: List<WinRTTypeRef>,
        genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
        primaryTypeHandleExpression: CodeBlock,
    ): TypeSpec =
        renderInterfaceNativeProjection(
            plan = plan,
            projectedType = projectedType,
            interfaceInstanceName = interfaceInstanceName,
            genericArguments = genericArguments,
            genericTypeArguments = genericTypeArguments,
            primaryTypeHandleExpression = primaryTypeHandleExpression,
        )

    private fun renderInterfaceNativeProjection(
        plan: KotlinTypeProjectionPlan,
        projectedType: TypeName,
        interfaceInstanceName: String,
        genericArguments: List<WinRTTypeRef>,
        genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
        primaryTypeHandleExpression: CodeBlock?,
    ): TypeSpec {
        val nativeProjectionTypeHandle = primaryTypeHandleExpression ?: when {
            plan.interfaceIid == null -> CodeBlock.of("null")
            else -> CodeBlock.of("Metadata.TYPE_HANDLE")
        }
        val mutableCollectionBindings = plan.mutableCollectionBindings.map { binding ->
            binding.substituteGenericTypeArguments(genericTypeArguments)
        }
        val readOnlyCollectionBindings = plan.readOnlyCollectionBindings.map { binding ->
            binding.substituteGenericTypeArguments(genericTypeArguments)
        }
        val builder = TypeSpec.classBuilder("NativeProjection")
            .addModifiers(KModifier.PRIVATE)
            .primaryConstructor(
                FunSpec.constructorBuilder()
                    .addParameter("nativeObject", IUNKNOWN_REFERENCE_CLASS_NAME)
                    .build(),
            )
            .addSuperinterface(projectedType)
            .superclass(WINRT_OBJECT_BASE_CLASS_NAME.parameterizedBy(IUNKNOWN_REFERENCE_CLASS_NAME))
            .addSuperclassConstructorParameter("nativeObject")
            .addSuperclassConstructorParameter(nativeProjectionTypeHandle)
        if (genericTypeArguments.isEmpty()) {
            repeat(plan.type.genericParameterCount) { index ->
                builder.addTypeVariable(TypeVariableName("T$index"))
            }
        }
        addInterfaceNativeProjectionCollectionCaches(builder, plan, mutableCollectionBindings, readOnlyCollectionBindings)
        addInterfaceNativeProjectionMemberCaches(
            builder = builder,
            plan = plan,
            genericArguments = genericArguments,
            mutableCollectionBindings = mutableCollectionBindings,
            readOnlyCollectionBindings = readOnlyCollectionBindings,
        )
        mutableCollectionBindings.forEach { binding ->
            val nativeBinding = interfaceNativeProjectionCollectionBinding(plan, binding)
            addMutableCollectionDelegateSupport(builder, nativeBinding)
            if (nativeBinding.kind == KotlinProjectionMutableCollectionKind.Map) {
                builder.addSuperinterface(mapIterableType(nativeBinding))
            }
            addMutableCollectionForwardMembers(builder, nativeBinding)
        }
        readOnlyCollectionBindings
            .filterNot { readOnlyBinding ->
                mutableCollectionBindings.any { mutableBinding -> mutableBinding.covers(readOnlyBinding) }
            }
            .forEach { binding ->
                val nativeBinding = interfaceNativeProjectionCollectionBinding(plan, binding)
                addReadOnlyCollectionDelegateSupport(builder, nativeBinding)
                addReadOnlyCollectionForwardMembers(builder, nativeBinding)
            }
        if (plan.usesMappedDisposableAugmentation || plan.hasDirectMappedDisposableSuperinterface) {
            // CsWinRT ABI.System.IDisposable.Dispose takes the IClosable reference
            // (GetObjectReferenceForType) before calling Close: a required interface has its
            // own vtable, so slot 6 of this interface is one of its own members.
            builder.addObjectReferenceCacheProperty(
                name = NATIVE_PROJECTION_CLOSABLE_REFERENCE_NAME,
                type = IUNKNOWN_REFERENCE_CLASS_NAME,
                createReference = CodeBlock.builder()
                    .addStatement(
                        // Qualified: inside NativeProjection, the IID property of the
                        // interface's Metadata companion shadows the runtime IID object.
                        "%M(nativeObject, %L.IDisposable)",
                        ACQUIRE_INTERFACE_REFERENCE_FUNCTION_NAME,
                        IID_CLASS_NAME.canonicalName,
                    )
                    .build(),
            )
            builder.addFunction(
                FunSpec.builder("close")
                    .addModifiers(KModifier.OVERRIDE)
                    .addCode("%L", renderNativeProjectionCloseInvocation(NATIVE_PROJECTION_CLOSABLE_REFERENCE_NAME))
                    .build(),
            )
        }
        collectInterfaceNativeProjectionProxyBindings(
            plan = plan,
            interfaceInstanceName = interfaceInstanceName,
            genericArguments = genericArguments,
            genericTypeArguments = genericTypeArguments,
        ).forEach { proxyBinding ->
            val interfaceType = proxyBinding.interfaceType
            val invokeTarget = interfaceNativeProjectionObjectReference(
                plan, interfaceType, genericArguments, proxyBinding.interfaceInstanceName,
            ).toString()
            interfaceType.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
                .filter { retainsInstanceMember(plan, it.projectedMethodName()) }.forEach { method ->
                val renderedMethod = if (method.genericParameterCount > 0) {
                    val instantiatedMethod = proxyBinding.instantiatedType.methods.firstOrNull { candidate ->
                        candidate.methodRowId == method.methodRowId && candidate.name == method.name
                    } ?: method
                    renderStubMethod(instantiatedMethod, override = true)
                } else {
                    renderInterfaceProxyMethod(
                        slotInterfaceType = interfaceType,
                        method = method,
                        typesByQualifiedName = plan.typesByQualifiedName,
                        genericTypeArguments = proxyBinding.genericTypeArguments,
                        invokeTargetExpression = invokeTarget,
                    )
                }
                builder.addFunction(renderedMethod)
            }
            interfaceType.properties.filterNot(WinRTPropertyDefinition::isStatic).filter { it.hasNativeProjectionPropertyAccessor() }
                .filter { retainsInstanceMember(plan, it.name.replaceFirstChar(Char::lowercase)) }.forEach { property ->
                val projectedProperty = renderInterfaceProxyProperty(
                    slotInterfaceType = interfaceType,
                    property = property,
                    typesByQualifiedName = plan.typesByQualifiedName,
                    genericTypeArguments = proxyBinding.genericTypeArguments,
                    invokeTargetExpression = invokeTarget,
                )
                if (!property.hasNativeProjectionGetterAccessor() &&
                    findNativeProjectionGetterInterface(interfaceType, property, plan.typesByQualifiedName)
                        ?.fromBaseInterface == true
                ) {
                    // CsWinRT write_property resolves each accessor's interface. Kotlin needs
                    // one overriding var for the inherited getter and this setter, rather than
                    // a second declaration alongside the inherited val (or an intermediate var).
                    builder.propertySpecs.removeAll {
                        it.name == projectedProperty.name && it.type == projectedProperty.type
                    }
                }
                builder.addProperty(projectedProperty)
            }
            interfaceType.events.filterNot(WinRTEventDefinition::isStatic)
                .filter { retainsInstanceMember(plan, it.name.replaceFirstChar(Char::lowercase)) }.forEach { event ->
                val eventSourceBinding = proxyBinding.eventSourceBinding(event)
                val instantiatedEvent = eventSourceBinding.event
                addEventProperty(
                    owner = builder,
                    event = instantiatedEvent,
                    eventInvokeDescriptor = null,
                    abstract = false,
                    override = true,
                    eventSourceOwnerTypeName = eventSourceBinding.ownerTypeName,
                    eventSourceEventTypeName = instantiatedEvent.delegateTypeName,
                    eventSourceObjectReference = interfaceNativeProjectionObjectReference(
                        plan = plan,
                        interfaceType = interfaceType,
                        genericArguments = genericArguments,
                        interfaceInstanceName = proxyBinding.interfaceInstanceName,
                    ),
                    eventSourceAddSlot = metadataSlotExpression(interfaceType, "${event.name.uppercase()}_ADD_SLOT"),
                    fallbackToAddRemove = false,
                    xamlLifetime = interfaceType.hasXamlEventLifetime,
                )
                renderInterfaceProxyEventFunctions(interfaceType, instantiatedEvent).forEach(builder::addFunction)
            }
        }
        return builder.build()
    }

    private fun addInterfaceNativeProjectionCollectionCaches(
        builder: TypeSpec.Builder,
        plan: KotlinTypeProjectionPlan,
        mutableCollectionBindings: List<KotlinProjectionMutableCollectionBinding>,
        readOnlyCollectionBindings: List<KotlinProjectionReadOnlyCollectionBinding>,
    ) {
        interfaceNativeProjectionCollectionCacheBindings(
            plan,
            mutableCollectionBindings,
            readOnlyCollectionBindings,
        ).forEach { binding ->
            builder.addObjectReferenceCacheProperty(
                name = binding.ownerCachePropertyName,
                type = IUNKNOWN_REFERENCE_CLASS_NAME,
                createReference = CodeBlock.builder()
                    .addStatement(
                        "%M(nativeObject, %L)",
                        ACQUIRE_INTERFACE_REFERENCE_FUNCTION_NAME,
                        runtimeClassInterfaceIdCode(binding.slotInterfaceInstanceName, plan),
                    )
                    .build(),
            )
        }
    }

    private fun interfaceNativeProjectionCollectionCacheBindings(
        plan: KotlinTypeProjectionPlan,
        mutableCollectionBindings: List<KotlinProjectionMutableCollectionBinding>,
        readOnlyCollectionBindings: List<KotlinProjectionReadOnlyCollectionBinding>,
    ): List<KotlinProjectionCollectionSlotBinding> =
        interfaceNativeProjectionCollectionSlotBindings(mutableCollectionBindings, readOnlyCollectionBindings)
            .filter { binding -> binding.requiresInterfaceNativeProjectionCache(plan) }
            .distinctBy { binding -> binding.ownerCachePropertyName }

    // CsWinRT write_required_interface_members_for_abi_type selects the declaring interface.
    // Required WinRT interfaces have separate IInspectable vtables, not appended base slots.
    internal fun interfaceNativeProjectionObjectReference(
        plan: KotlinTypeProjectionPlan,
        interfaceType: WinRTTypeDefinition,
        genericArguments: List<WinRTTypeRef> = emptyList(),
        interfaceInstanceName: String = interfaceType.qualifiedName,
    ): CodeBlock =
        interfaceNativeProjectionOwnerBindings(plan, genericArguments)
            .firstOrNull { binding ->
                binding.rawInterfaceQualifiedName == interfaceType.qualifiedName &&
                    binding.ownerInterfaceInstanceName == interfaceInstanceName
            }
            ?.let { binding -> CodeBlock.of("%L", binding.ownerCachePropertyName) }
            ?: CodeBlock.of("nativeObject")

    internal fun addInterfaceNativeProjectionMemberCaches(
        builder: TypeSpec.Builder,
        plan: KotlinTypeProjectionPlan,
        genericArguments: List<WinRTTypeRef>,
        mutableCollectionBindings: List<KotlinProjectionMutableCollectionBinding>,
        readOnlyCollectionBindings: List<KotlinProjectionReadOnlyCollectionBinding>,
    ) {
        val existingCacheNames = interfaceNativeProjectionCollectionCacheBindings(
            plan,
            mutableCollectionBindings,
            readOnlyCollectionBindings,
        )
            .mapTo(mutableSetOf()) { binding -> binding.ownerCachePropertyName }
        (interfaceNativeProjectionOwnerBindings(plan, genericArguments).asSequence() +
            plan.instanceMemberBindings
                .asSequence()
                .filterNot { binding -> binding.ownerCachePropertyName == "nativeObject" }
                .map { binding ->
                    InterfaceNativeProjectionOwnerBinding(
                        ownerCachePropertyName = binding.ownerCachePropertyName,
                        ownerInterfaceInstanceName = binding.ownerInterfaceQualifiedName,
                        rawInterfaceQualifiedName = binding.ownerInterfaceQualifiedName.substringBefore('<').removeSuffix("?"),
                    )
                })
            .asSequence()
            .filterNot { binding -> binding.ownerCachePropertyName in existingCacheNames }
            .distinctBy { binding -> binding.ownerCachePropertyName }
            .forEach { binding ->
                builder.addObjectReferenceCacheProperty(
                    name = binding.ownerCachePropertyName,
                    type = IUNKNOWN_REFERENCE_CLASS_NAME,
                    createReference = CodeBlock.builder()
                        .addStatement(
                            "%M(nativeObject, %L)",
                            ACQUIRE_INTERFACE_REFERENCE_FUNCTION_NAME,
                            runtimeClassInterfaceIdCode(binding.ownerInterfaceInstanceName, plan),
                        )
                        .build(),
                )
            }
    }

    private fun interfaceNativeProjectionOwnerBindings(
        plan: KotlinTypeProjectionPlan,
        genericArguments: List<WinRTTypeRef> = emptyList(),
    ): List<InterfaceNativeProjectionOwnerBinding> =
        interfaceNativeProjectionOwnerBindings(
            interfaceType = plan.type,
            plan = plan,
            genericArguments = genericArguments,
            visited = linkedSetOf(),
        )

    private fun interfaceNativeProjectionOwnerBindings(
        interfaceType: WinRTTypeDefinition,
        plan: KotlinTypeProjectionPlan,
        genericArguments: List<WinRTTypeRef>,
        visited: MutableSet<String>,
    ): List<InterfaceNativeProjectionOwnerBinding> =
        buildList {
            interfaceType.implementedInterfaces.forEach { implemented ->
                val substitutedInterfaceName = implemented.interfaceType
                    .substituteTypeParameters(genericArguments)
                    .normalized()
                    .typeName
                val implementedRawName = substitutedInterfaceName.substringBefore('<').removeSuffix("?")
                val resolvedImplementedRawName = resolveImplementedInterfaceRawName(
                    implementedRawName,
                    interfaceType.namespace,
                    plan.typesByQualifiedName,
                )
                val mappedType = mappedTypeByAbiName(resolvedImplementedRawName) ?: mappedTypeByAbiName(implementedRawName)
                if (
                    isRuntimeOwnedMappedTypeName(resolvedImplementedRawName) ||
                    isMappedCollectionInterfaceName(resolvedImplementedRawName) ||
                    mappedType?.descriptionName == "Iterator"
                ) {
                    return@forEach
                }
                val ownerInterfaceInstanceName = resolvedInterfaceInstanceName(
                    substitutedInterfaceName = substitutedInterfaceName,
                    resolvedRawName = resolvedImplementedRawName,
                )
                if (resolvedImplementedRawName != plan.type.qualifiedName && visited.add(ownerInterfaceInstanceName)) {
                    add(
                        InterfaceNativeProjectionOwnerBinding(
                            ownerCachePropertyName = "_${resolvedImplementedRawName.substringAfterLast('.').replaceFirstChar(Char::lowercase)}",
                            ownerInterfaceInstanceName = ownerInterfaceInstanceName,
                            rawInterfaceQualifiedName = resolvedImplementedRawName,
                        ),
                    )
                }
                plan.typesByQualifiedName[resolvedImplementedRawName]?.let { baseType ->
                    addAll(
                        interfaceNativeProjectionOwnerBindings(
                            interfaceType = baseType,
                            plan = plan,
                            genericArguments = genericArgumentTypeRefs(substitutedInterfaceName),
                            visited = visited,
                        ),
                    )
                }
            }
        }

    private data class InterfaceNativeProjectionOwnerBinding(
        val ownerCachePropertyName: String,
        val ownerInterfaceInstanceName: String,
        val rawInterfaceQualifiedName: String,
    )

    private fun resolvedInterfaceInstanceName(
        substitutedInterfaceName: String,
        resolvedRawName: String,
    ): String =
        if ('<' in substitutedInterfaceName && substitutedInterfaceName.endsWith('>')) {
            "$resolvedRawName<${substitutedInterfaceName.substringAfter('<').substringBeforeLast('>')}>"
        } else {
            resolvedRawName
        }

    private fun interfaceNativeProjectionCollectionSlotBindings(
        mutableCollectionBindings: List<KotlinProjectionMutableCollectionBinding>,
        readOnlyCollectionBindings: List<KotlinProjectionReadOnlyCollectionBinding>,
    ): List<KotlinProjectionCollectionSlotBinding> =
        mutableCollectionBindings.map(::KotlinProjectionCollectionSlotBinding) +
            readOnlyCollectionBindings
                .filterNot { readOnlyBinding ->
                    mutableCollectionBindings.any { mutableBinding -> mutableBinding.covers(readOnlyBinding) }
                }
                .map(::KotlinProjectionCollectionSlotBinding)

    private fun interfaceNativeProjectionCollectionBinding(
        plan: KotlinTypeProjectionPlan,
        binding: KotlinProjectionMutableCollectionBinding,
    ): KotlinProjectionMutableCollectionBinding =
        if (KotlinProjectionCollectionSlotBinding(binding).requiresInterfaceNativeProjectionCache(plan)) {
            binding
        } else {
            binding.copy(ownerCachePropertyName = "nativeObject")
        }

    private fun interfaceNativeProjectionCollectionBinding(
        plan: KotlinTypeProjectionPlan,
        binding: KotlinProjectionReadOnlyCollectionBinding,
    ): KotlinProjectionReadOnlyCollectionBinding =
        if (KotlinProjectionCollectionSlotBinding(binding).requiresInterfaceNativeProjectionCache(plan)) {
            binding
        } else {
            binding.copy(ownerCachePropertyName = "nativeObject")
        }

    private fun KotlinProjectionMutableCollectionBinding.substituteGenericTypeArguments(
        genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
    ): KotlinProjectionMutableCollectionBinding =
        copy(
            elementBinding = elementBinding?.substituteGenericTypeArguments(genericTypeArguments),
            keyBinding = keyBinding?.substituteGenericTypeArguments(genericTypeArguments),
            valueBinding = valueBinding?.substituteGenericTypeArguments(genericTypeArguments),
        )

    private fun KotlinProjectionReadOnlyCollectionBinding.substituteGenericTypeArguments(
        genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
    ): KotlinProjectionReadOnlyCollectionBinding =
        copy(
            elementBinding = elementBinding?.substituteGenericTypeArguments(genericTypeArguments),
            keyBinding = keyBinding?.substituteGenericTypeArguments(genericTypeArguments),
            valueBinding = valueBinding?.substituteGenericTypeArguments(genericTypeArguments),
        )

    private fun WinRTEventDefinition.substituteGenericTypeArguments(
        genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
    ): WinRTEventDefinition {
        val substitutedTypeName = delegateTypeName.substituteProjectedGenericTypeArguments(genericTypeArguments)
        return copy(
            delegateTypeName = substitutedTypeName,
            delegateTypeSignature = WinRTTypeRef.fromDisplayName(substitutedTypeName).normalized(),
        )
    }

    private fun String.substituteProjectedGenericTypeArguments(
        genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
    ): String {
        if (genericTypeArguments.isEmpty()) return this
        return WinRTTypeRef.fromDisplayName(this)
            .substituteTypeParameters(genericTypeArguments.map { argument -> WinRTTypeRef.fromDisplayName(argument.typeName) })
            .normalized()
            .typeName
    }

    private data class KotlinProjectionCollectionSlotBinding(
        val ownerCachePropertyName: String,
        val slotInterfaceQualifiedName: String,
        val slotInterfaceInstanceName: String,
    ) {
        constructor(binding: KotlinProjectionMutableCollectionBinding) : this(
            ownerCachePropertyName = binding.ownerCachePropertyName,
            slotInterfaceQualifiedName = binding.slotInterfaceQualifiedName,
            slotInterfaceInstanceName = collectionSlotInterfaceInstanceName(
                slotInterfaceQualifiedName = binding.slotInterfaceQualifiedName,
                elementBinding = binding.elementBinding,
                keyBinding = binding.keyBinding,
                valueBinding = binding.valueBinding,
            ),
        )

        constructor(binding: KotlinProjectionReadOnlyCollectionBinding) : this(
            ownerCachePropertyName = binding.ownerCachePropertyName,
            slotInterfaceQualifiedName = binding.slotInterfaceQualifiedName,
            slotInterfaceInstanceName = collectionSlotInterfaceInstanceName(
                slotInterfaceQualifiedName = binding.slotInterfaceQualifiedName,
                elementBinding = binding.elementBinding,
                keyBinding = binding.keyBinding,
                valueBinding = binding.valueBinding,
            ),
        )
    }

    private companion object {
        private fun collectionSlotInterfaceInstanceName(
            slotInterfaceQualifiedName: String,
            elementBinding: KotlinProjectionAbiTypeBinding?,
            keyBinding: KotlinProjectionAbiTypeBinding?,
            valueBinding: KotlinProjectionAbiTypeBinding?,
        ): String =
            when {
                elementBinding != null -> "$slotInterfaceQualifiedName<${elementBinding.typeName}>"
                keyBinding != null && valueBinding != null ->
                    "$slotInterfaceQualifiedName<${keyBinding.typeName}, ${valueBinding.typeName}>"
                else -> slotInterfaceQualifiedName
            }
    }

    private fun KotlinProjectionCollectionSlotBinding.requiresInterfaceNativeProjectionCache(
        plan: KotlinTypeProjectionPlan,
    ): Boolean =
        slotInterfaceQualifiedName.substringBefore('<').removeSuffix("?") !=
            plan.type.qualifiedName.substringBefore('<').removeSuffix("?")

    internal fun KotlinTypeProjectionPlan.projectedSelfTypeName(): TypeName {
        val className = ClassName(packageName, type.name)
        return if (type.genericParameterCount == 0) {
            className
        } else {
            className.parameterizedBy((0 until type.genericParameterCount).map { index -> TypeVariableName("T$index") })
        }
    }

    internal fun renderInterfaceProxyMethod(
        slotInterfaceType: WinRTTypeDefinition,
        method: WinRTMethodDefinition,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
        genericTypeArguments: List<KotlinProjectionAbiTypeBinding> = emptyList(),
        invokeTargetExpression: String = "nativeObject",
    ): FunSpec {
        val returnBinding = renderAbiTypeBinding(
            method.returnTypeName,
            typesByQualifiedName,
            slotInterfaceType.namespace,
        ).substituteGenericTypeArguments(genericTypeArguments)
        val parameterBindings = method.parameters.map { parameter ->
            KotlinProjectionAbiParameterBinding(
                name = parameter.name,
                typeBinding = renderAbiTypeBinding(
                    parameter.typeName,
                    typesByQualifiedName,
                    slotInterfaceType.namespace,
                ).substituteGenericTypeArguments(genericTypeArguments),
                category = metadataParameterCategoryFor(parameter),
            )
        }
        val callPlan = requireAbiCallPlan(
            bindingName = "${slotInterfaceType.qualifiedName}.${method.name}",
            returnBinding = returnBinding,
            parameterBindings = parameterBindings,
            suppressHResultCheck = method.isNoException,
        )
        val slotExpression = metadataSlotExpression(slotInterfaceType, method.abiSlotConstantName(slotInterfaceType.methods))
        val invocation = renderInlineAbiInvocation(
            invokeTargetExpression = invokeTargetExpression,
            slotExpression = slotExpression,
            callPlan = callPlan,
        ) ?: error("Generator interface proxy parity failed to emit ${method.name}")
        val objectShape = closableMethodShape(slotInterfaceType, method) ?: runtimeObjectMethodShape(method)
        return FunSpec.builder(objectShape?.name ?: method.projectedMethodName())
            .addModifiers(KModifier.OVERRIDE)
            .addMethodGenericParameters(method, objectShape)
            .addParameters(
                objectShape?.parameters ?: method.projectedKotlinParameters().map { parameter ->
                    ParameterSpec.builder(
                        parameter.name,
                        resolveValueTypeName(parameter.typeName.substituteProjectedGenericTypeArguments(genericTypeArguments)),
                    ).build()
                },
            )
            .returns(
                objectShape?.returnType ?: resolveValueTypeName(
                    method.projectedKotlinReturnTypeName()
                        .substituteProjectedGenericTypeArguments(genericTypeArguments),
                ),
            )
            .addCode("%L\n", invocation)
            .build()
    }

    internal fun renderInterfaceProxyProperty(
        slotInterfaceType: WinRTTypeDefinition,
        property: WinRTPropertyDefinition,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
        genericTypeArguments: List<KotlinProjectionAbiTypeBinding> = emptyList(),
        invokeTargetExpression: String = "nativeObject",
    ): PropertySpec {
        val propertyTypeName = property
            .projectedPropertyTypeName(slotInterfaceType.qualifiedName, typesByQualifiedName)
            .substituteProjectedGenericTypeArguments(genericTypeArguments)
        val builder = PropertySpec.builder(
            property.name.replaceFirstChar(Char::lowercase),
            resolveValueTypeName(propertyTypeName),
        )
            .mutable(!property.isReadOnly)
            .addModifiers(KModifier.OVERRIDE)
        if (property.hasNativeProjectionGetterAccessor()) {
            val getterReturnBinding = renderAbiTypeBinding(
                property.projectedPropertyTypeName(slotInterfaceType.qualifiedName, typesByQualifiedName),
                typesByQualifiedName,
                slotInterfaceType.namespace,
            ).substituteGenericTypeArguments(genericTypeArguments)
            val getterCallPlan = requireAbiCallPlan(
                bindingName = "${slotInterfaceType.qualifiedName}.${property.name}.get",
                returnBinding = getterReturnBinding,
                parameterBindings = emptyList(),
                suppressHResultCheck = property.isNoException,
            )
            val getterSlotExpression = metadataSlotExpression(slotInterfaceType, "${property.name.uppercase()}_GETTER_SLOT")
            builder.getter(
                FunSpec.getterBuilder()
                    .addCode(
                        "%L\n",
                        renderInlineAbiInvocation(
                            invokeTargetExpression = invokeTargetExpression,
                            slotExpression = getterSlotExpression,
                            callPlan = getterCallPlan,
                        ) ?: error("Generator interface proxy parity failed to emit getter ${property.name}"),
                    )
                    .build(),
            )
        } else {
            val getterInterfaceType = findNativeProjectionGetterInterface(slotInterfaceType, property, typesByQualifiedName)?.interfaceType
                ?: error("Could not find property getter interface for ${slotInterfaceType.qualifiedName}.${property.name}")
            val getterInterfaceClassName = resolveTypeName(getterInterfaceType.qualifiedName)
            builder.getter(
                FunSpec.getterBuilder()
                    .addCode(
                        "return this.%M<%T>().%L\n",
                        WINRT_AS_FUNCTION_NAME,
                        getterInterfaceClassName,
                        property.name.replaceFirstChar(Char::lowercase),
                    )
                    .build(),
            )
        }
        if (!property.isReadOnly) {
            val setterCallPlan = requireAbiCallPlan(
                bindingName = "${slotInterfaceType.qualifiedName}.${property.name}.set",
                returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                parameterBindings = listOf(
                    KotlinProjectionAbiParameterBinding(
                        "value",
                        renderAbiTypeBinding(
                            property.projectedPropertyTypeName(slotInterfaceType.qualifiedName, typesByQualifiedName),
                            typesByQualifiedName,
                            slotInterfaceType.namespace,
                        ).substituteGenericTypeArguments(genericTypeArguments),
                    ),
                ),
                suppressHResultCheck = property.isNoException,
            )
            val setterSlotExpression = metadataSlotExpression(slotInterfaceType, "${property.name.uppercase()}_SETTER_SLOT")
            builder.setter(
                FunSpec.setterBuilder()
                    .addParameter("value", resolveValueTypeName(propertyTypeName))
                    .addCode(
                        "%L\n",
                        renderInlineAbiInvocation(
                            invokeTargetExpression = invokeTargetExpression,
                            slotExpression = setterSlotExpression,
                            callPlan = setterCallPlan,
                        ) ?: error("Generator interface proxy parity failed to emit setter ${property.name}"),
                    )
                    .build(),
            )
        }
        return builder.build()
    }

    internal fun renderInterfaceProxyEventFunctions(
        slotInterfaceType: WinRTTypeDefinition,
        event: WinRTEventDefinition,
    ): List<FunSpec> {
        val typeName = resolveTypeName(event.delegateTypeName)
        val propertyName = event.name.replaceFirstChar(Char::lowercase)
        return listOf(
            FunSpec.builder("add${event.name}")
                .addModifiers(KModifier.OVERRIDE)
                .addParameter("handler", typeName.copy(nullable = true))
                .returns(EVENT_REGISTRATION_TOKEN_CLASS_NAME)
                .addCode("return %L.%L(handler)\n", propertyName,
                    if (slotInterfaceType.hasXamlEventLifetime) "addUnscoped" else "add")
                .build(),
            FunSpec.builder("remove${event.name}")
                .addModifiers(KModifier.OVERRIDE)
                .addParameter("token", EVENT_REGISTRATION_TOKEN_CLASS_NAME)
                .addCode("%L.remove(token)\n", propertyName)
                .build(),
        )
    }

    internal fun canRenderInterfaceProxy(plan: KotlinTypeProjectionPlan): Boolean =
        plan.type.qualifiedName !in nativeAbiOnlyInterfaces && plan.type.genericParameterCount == 0 &&
            !isRuntimeOwnedMappedTypeName(plan.type.qualifiedName) &&
            !(suppressProjectedMemberSlotConstants && plan.type.isExclusiveTo) &&
            mappedTypeByAbiName(plan.type.qualifiedName)?.abiValueKind != KotlinProjectionAbiValueKind.MappedKeyValuePair &&
            (!isMappedCollectionInterfaceName(plan.type.qualifiedName) || plan.readOnlyCollectionBindings.isNotEmpty() || plan.mutableCollectionBindings.isNotEmpty()) &&
            collectInterfaceProxyTypes(plan).all { interfaceType ->
            interfaceType.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedMethod).all { method ->
                runCatching {
                    buildAbiCallPlan(
                        returnBinding = renderAbiTypeBinding(method.returnTypeName, plan.typesByQualifiedName, interfaceType.namespace),
                        parameterBindings = method.parameters.map { parameter ->
                            KotlinProjectionAbiParameterBinding(
                                name = parameter.name,
                                typeBinding = renderAbiTypeBinding(parameter.typeName, plan.typesByQualifiedName, interfaceType.namespace),
                                category = metadataParameterCategoryFor(parameter),
                            )
                        },
                    ) != null
                }.getOrDefault(false)
            } &&
                interfaceType.properties.filterNot(WinRTPropertyDefinition::isStatic).all { property ->
                    if (!property.hasNativeProjectionPropertyAccessor()) {
                        return@all false
                    }
                    val propertyTypeName = property.projectedPropertyTypeName(interfaceType.qualifiedName, plan.typesByQualifiedName)
                    val getterAvailable = if (property.hasNativeProjectionGetterAccessor()) {
                        runCatching {
                            buildAbiCallPlan(
                                returnBinding = renderAbiTypeBinding(propertyTypeName, plan.typesByQualifiedName, interfaceType.namespace),
                                parameterBindings = emptyList(),
                            ) != null
                        }.getOrDefault(false)
                    } else {
                        findNativeProjectionGetterInterface(interfaceType, property, plan.typesByQualifiedName) != null
                    }
                    getterAvailable &&
                        (
                            property.isReadOnly ||
                                property.hasNativeProjectionSetterAccessor() &&
                                runCatching {
                                    buildAbiCallPlan(
                                        returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                                        parameterBindings = listOf(KotlinProjectionAbiParameterBinding("value", renderAbiTypeBinding(propertyTypeName, plan.typesByQualifiedName, interfaceType.namespace))),
                                    ) != null
                                }.getOrDefault(false)
                            )
                } &&
                interfaceType.events.filterNot(WinRTEventDefinition::isStatic).all { event ->
                    event.hasNativeProjectionAccessorPair()
                }
        }

    internal fun collectInterfaceProxyTypes(plan: KotlinTypeProjectionPlan): List<WinRTTypeDefinition> =
        collectInterfaceProxyTypes(plan, emptyList())

    private data class InterfaceNativeProjectionProxyBinding(
        val interfaceType: WinRTTypeDefinition,
        val instantiatedType: WinRTTypeDefinition,
        val interfaceInstanceName: String,
        val genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
    )

    internal data class InterfaceNativeProjectionEventSourceBinding(
        val event: WinRTEventDefinition,
        val ownerTypeName: String,
    )

    internal fun interfaceNativeProjectionEventSourceBindings(
        plan: KotlinTypeProjectionPlan,
    ): List<InterfaceNativeProjectionEventSourceBinding> =
        collectInterfaceNativeProjectionProxyBindings(
            plan = plan,
            interfaceInstanceName = plan.type.qualifiedName,
            genericArguments = emptyList(),
            genericTypeArguments = emptyList(),
        ).flatMap { proxyBinding ->
            proxyBinding.interfaceType.events
                .filterNot(WinRTEventDefinition::isStatic)
                .map { event -> proxyBinding.eventSourceBinding(event) }
        }

    private fun InterfaceNativeProjectionProxyBinding.eventSourceBinding(
        event: WinRTEventDefinition,
    ): InterfaceNativeProjectionEventSourceBinding =
        InterfaceNativeProjectionEventSourceBinding(
            event = event.substituteGenericTypeArguments(genericTypeArguments),
            ownerTypeName = interfaceInstanceName,
        )

    private fun collectInterfaceNativeProjectionProxyBindings(
        plan: KotlinTypeProjectionPlan,
        interfaceInstanceName: String,
        genericArguments: List<WinRTTypeRef>,
        genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
    ): List<InterfaceNativeProjectionProxyBinding> =
        collectInterfaceNativeProjectionProxyBindings(
            interfaceType = plan.type,
            interfaceInstanceName = interfaceInstanceName,
            plan = plan,
            visited = linkedSetOf(),
            genericArguments = genericArguments,
            genericTypeArguments = genericTypeArguments,
        )

    private fun collectInterfaceNativeProjectionProxyBindings(
        interfaceType: WinRTTypeDefinition,
        interfaceInstanceName: String,
        plan: KotlinTypeProjectionPlan,
        visited: MutableSet<String>,
        genericArguments: List<WinRTTypeRef>,
        genericTypeArguments: List<KotlinProjectionAbiTypeBinding>,
    ): List<InterfaceNativeProjectionProxyBinding> {
        if (!visited.add(interfaceInstanceName)) return emptyList()
        return buildList {
            interfaceType.implementedInterfaces.forEach { implemented ->
                val substitutedInterfaceName = implemented.interfaceType
                    .substituteTypeParameters(genericArguments)
                    .normalized()
                    .typeName
                val implementedRawName = substitutedInterfaceName.substringBefore('<').removeSuffix("?")
                val resolvedImplementedRawName = resolveImplementedInterfaceRawName(
                    implementedRawName,
                    interfaceType.namespace,
                    plan.typesByQualifiedName,
                )
                val mappedType = mappedTypeByAbiName(resolvedImplementedRawName) ?: mappedTypeByAbiName(implementedRawName)
                if (
                    isRuntimeOwnedMappedTypeName(resolvedImplementedRawName) ||
                    isMappedCollectionInterfaceName(resolvedImplementedRawName) ||
                    mappedType?.closedGenericAdapter != null
                ) {
                    return@forEach
                }
                val implementedBinding = renderAbiTypeBinding(
                    typeName = implemented.interfaceName,
                    typesByQualifiedName = plan.typesByQualifiedName,
                    currentNamespace = interfaceType.namespace,
                ).substituteGenericTypeArguments(genericTypeArguments)
                val implementedInstanceName = if (implementedBinding.typeArguments.isEmpty()) {
                    resolvedImplementedRawName
                } else {
                    implementedBinding.typeArguments.joinToString(
                        prefix = "$resolvedImplementedRawName<",
                        postfix = ">",
                    ) { argument -> argument.typeName }
                }
                plan.typesByQualifiedName[resolvedImplementedRawName]?.let { baseType ->
                    addAll(
                        collectInterfaceNativeProjectionProxyBindings(
                            interfaceType = baseType,
                            interfaceInstanceName = implementedInstanceName,
                            plan = plan,
                            visited = visited,
                            genericArguments = genericArgumentTypeRefs(substitutedInterfaceName),
                            genericTypeArguments = implementedBinding.typeArguments,
                        ),
                    )
                }
            }
            add(
                InterfaceNativeProjectionProxyBinding(
                    interfaceType = interfaceType,
                    instantiatedType = interfaceType.substituteInterfaceProxyMembers(genericArguments),
                    interfaceInstanceName = interfaceInstanceName,
                    genericTypeArguments = genericTypeArguments,
                ),
            )
        }
    }

    internal fun collectInterfaceProxyTypes(
        plan: KotlinTypeProjectionPlan,
        genericArguments: List<WinRTTypeRef>,
    ): List<WinRTTypeDefinition> =
        collectInterfaceProxyTypes(plan.type, plan, linkedSetOf(), genericArguments)

    private fun collectInterfaceProxyTypes(
        interfaceType: WinRTTypeDefinition,
        plan: KotlinTypeProjectionPlan,
        visited: MutableSet<String>,
        genericArguments: List<WinRTTypeRef>,
    ): List<WinRTTypeDefinition> {
        if (!visited.add(interfaceType.qualifiedName)) {
            return emptyList()
        }
        return buildList {
            interfaceType.implementedInterfaces.forEach { implemented ->
                val substitutedInterfaceName = implemented.interfaceType
                    .substituteTypeParameters(genericArguments)
                    .normalized()
                    .typeName
                val implementedRawName = substitutedInterfaceName.substringBefore('<').removeSuffix("?")
                val resolvedImplementedRawName = resolveImplementedInterfaceRawName(
                    implementedRawName,
                    interfaceType.namespace,
                    plan.typesByQualifiedName,
                )
                val mappedType = mappedTypeByAbiName(resolvedImplementedRawName) ?: mappedTypeByAbiName(implementedRawName)
                if (
                    isRuntimeOwnedMappedTypeName(resolvedImplementedRawName) ||
                    isMappedCollectionInterfaceName(resolvedImplementedRawName) ||
                    mappedType?.descriptionName == "Iterator"
                ) {
                    return@forEach
                }
                plan.typesByQualifiedName[resolvedImplementedRawName]?.let { baseType ->
                    addAll(collectInterfaceProxyTypes(baseType, plan, visited, genericArgumentTypeRefs(substitutedInterfaceName)))
                }
            }
            add(interfaceType.substituteInterfaceProxyMembers(genericArguments))
        }
    }

    private fun resolveImplementedInterfaceRawName(
        rawName: String,
        currentNamespace: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): String {
        if (rawName in typesByQualifiedName || '.' in rawName) {
            return rawName
        }
        val qualifiedName = "$currentNamespace.$rawName"
        return if (qualifiedName in typesByQualifiedName) qualifiedName else rawName
    }

    private fun WinRTTypeDefinition.substituteInterfaceProxyMembers(
        genericArguments: List<WinRTTypeRef>,
    ): WinRTTypeDefinition =
        if (genericArguments.isEmpty()) {
            this
        } else {
            copy(
                methods = methods.map { method ->
                    val substitutedReturnType = method.returnType.substituteTypeParameters(genericArguments).normalized()
                    method.copy(
                        returnTypeName = substitutedReturnType.typeName,
                        returnTypeSignature = substitutedReturnType,
                        parameters = method.parameters.map { parameter ->
                            val substitutedType = parameter.type.substituteTypeParameters(genericArguments).normalized()
                            parameter.copy(
                                typeName = substitutedType.typeName,
                                typeSignature = substitutedType,
                                typeIsByRef = substitutedType.isByRef,
                            )
                        },
                    )
                },
                properties = properties.map { property ->
                    val substitutedType = property.type.substituteTypeParameters(genericArguments).normalized()
                    property.copy(typeName = substitutedType.typeName, typeSignature = substitutedType)
                },
                events = events.map { event ->
                    val substitutedType = event.delegateType.substituteTypeParameters(genericArguments).normalized()
                    event.copy(delegateTypeName = substitutedType.typeName, delegateTypeSignature = substitutedType)
                },
            )
        }

    private fun genericArgumentTypeRefs(typeName: String): List<WinRTTypeRef> {
        val trimmed = typeName.trim()
        if ('<' !in trimmed || !trimmed.endsWith('>')) {
            return emptyList()
        }
        return splitGenericArguments(trimmed.substringAfter('<').substringBeforeLast('>'))
            .map(WinRTTypeRef::fromDisplayName)
    }

    internal fun renderAbiTypeBinding(
        typeName: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition> = emptyMap(),
        currentNamespace: String? = null,
    ): KotlinProjectionAbiTypeBinding =
        KotlinProjectionPlanner(
            useWinUIXamlTypeRedirects = useWinUIXamlTypeRedirects,
            guidSignatureHelpers = guidSignatureHelpers,
        ).classifyAbiTypeBinding(
            typeName = redirectedAbiTypeExpression(typeName),
            currentNamespace = currentNamespace.orEmpty(),
            typesByQualifiedName = typesByQualifiedName,
        )

    internal fun renderClassShell(plan: KotlinTypeProjectionPlan): TypeSpec = when {
        KotlinProjectionSpecializationKind.AttributeClass in plan.specializationKinds -> renderAttributeClassShell(plan)
        KotlinProjectionSpecializationKind.StaticClass in plan.specializationKinds -> renderStaticClassShell(plan)
        else -> renderRuntimeClassShell(plan)
    }

    internal fun renderRuntimeClassShell(plan: KotlinTypeProjectionPlan): TypeSpec {
        val builder = TypeSpec.classBuilder(plan.type.name)
        val hasPrimaryTypeHandle = plan.type.genericParameterCount == 0 && plan.defaultInterfaceIid != null
        val primaryTypeHandleExpression = if (hasPrimaryTypeHandle) {
            CodeBlock.of("Metadata.TYPE_HANDLE")
        } else {
            CodeBlock.of("null")
        }
        val runtimeClassBaseTypeName = plan.runtimeClassBaseTypeName
        val usesUnpublishedFactory = plan.usesUnpublishedSealedRuntimeClassFactory()
        val wrapperInner = plan.scopedWrapperInput(
            builder,
            if (usesUnpublishedFactory) CodeBlock.of("_inner") else plan.wrapperInput("_inner"),
        )
        applyCommonTypeShape(builder, plan, emitKotlinSealed = false)
        if (plan.requiresOpenRuntimeClassShell()) {
            builder.addModifiers(KModifier.OPEN)
        }
        if (KotlinProjectionModifier.Sealed in plan.modifiers) {
            builder.addKdoc(
                "WinRT sealed runtime class shell emitted as a regular Kotlin class because Kotlin sealed constructors would block RCW wrapping and activation.\n",
            )
        }
        val constructorBuilder = FunSpec.constructorBuilder()
            .addModifiers(plan.runtimeClassWrapperConstructorVisibility())
            .addParameter("_inner", IINSPECTABLE_REFERENCE_CLASS_NAME)
            .addParameter("__winrtWrapper", UNIT)
        val supportsDerivedComposableConstruction = plan.supportsDerivedComposableConstruction()
        if (supportsDerivedComposableConstruction) {
            builder.addSuperinterface(WINRT_COMPOSABLE_OBJECT_CLASS_NAME)
        }
        if (runtimeClassBaseTypeName != null) {
            builder.superclass(resolveTypeName(runtimeClassBaseTypeName))
            if (!supportsDerivedComposableConstruction) {
                builder.addSuperclassConstructorParameter(wrapperInner)
                builder.addSuperclassConstructorParameter("kotlin.Unit")
            }
            if (hasPrimaryTypeHandle) {
                builder.addInitializerBlock(CodeBlock.of("primaryTypeHandle = Metadata.TYPE_HANDLE\n"))
            }
        } else {
            builder.superclass(WINRT_OBJECT_BASE_CLASS_NAME.parameterizedBy(IINSPECTABLE_REFERENCE_CLASS_NAME))
            if (!supportsDerivedComposableConstruction) {
                builder.addSuperclassConstructorParameter(wrapperInner)
                builder.addSuperclassConstructorParameter(primaryTypeHandleExpression)
            }
        }
        if (supportsDerivedComposableConstruction) {
            builder.addProperty(
                PropertySpec.builder("_composableReference", WINRT_COMPOSABLE_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
                    .addModifiers(KModifier.PRIVATE)
                    .mutable(true)
                    .initializer("null")
                    .build(),
            )
            builder.addProperty(
                PropertySpec.builder("winRTComposableObjectReference", WINRT_COMPOSABLE_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
                    .addModifiers(KModifier.OVERRIDE)
                    .getter(
                        FunSpec.getterBuilder()
                            .addStatement("return _composableReference")
                            .build(),
                    )
                    .build(),
            )
            builder.addFunction(
                constructorBuilder
                    .apply {
                        runtimeClassBaseTypeName?.let {
                            callSuperConstructor(wrapperInner, CodeBlock.of("kotlin.Unit"))
                        } ?: callSuperConstructor(wrapperInner, primaryTypeHandleExpression)
                    }
                    .addCode("if (this::class == %T::class) {\n", projectionClassName(plan.type.qualifiedName))
                    .addStatement("    %T.registerRuntimeClassWrapper(this, nativeObject)", COM_WRAPPERS_SUPPORT_CLASS_NAME)
                    .addCode("}\n")
                    .build(),
            )
            builder.addFunction(
                FunSpec.constructorBuilder()
                    .addModifiers(KModifier.PROTECTED)
                    .addParameter("__derivedComposed", DERIVED_COMPOSED_CLASS_NAME)
                    .apply {
                        runtimeClassBaseTypeName?.let {
                            callSuperConstructor("__derivedComposed")
                        } ?: callSuperConstructor(CodeBlock.of("null"), primaryTypeHandleExpression)
                    }
                    .build(),
            )
        } else if (usesUnpublishedFactory) {
            builder.primaryConstructor(
                FunSpec.constructorBuilder()
                    .addModifiers(KModifier.PRIVATE)
                    .addParameter("_inner", IINSPECTABLE_REFERENCE_CLASS_NAME)
                    .addParameter("__winrtRegisterIdentity", BOOLEAN)
                    .build(),
            )
            builder.addFunction(constructorBuilder.callThisConstructor(plan.wrapperInput("_inner"), CodeBlock.of("true")).build())
        } else {
            builder.primaryConstructor(constructorBuilder.build())
        }
        addFastAbiDefaultInterfaceResolver(builder, plan)
        builder.addProperty(
            PropertySpec.builder("hasUnwrappableNativeObject", BOOLEAN)
                .addModifiers(KModifier.OVERRIDE)
                .getter(
                    FunSpec.getterBuilder()
                        .apply {
                            if (KotlinProjectionModifier.Sealed in plan.modifiers) {
                                addStatement("return true")
                            } else {
                                addStatement("return this::class == %T::class", resolveTypeName(plan.type.qualifiedName))
                            }
                        }
                        .build(),
                )
                .build(),
        )
        if (KotlinProjectionCompanionKind.ComposableFactory in plan.companionKinds && !supportsDerivedComposableConstruction) {
            builder.addInitializerBlock(
                CodeBlock.of("%T.registerComposableWrapper(this, nativeObject)\n", COM_WRAPPERS_SUPPORT_CLASS_NAME),
            )
        } else if (!supportsDerivedComposableConstruction) {
            builder.addInitializerBlock(
                if (usesUnpublishedFactory) {
                    CodeBlock.of(
                        "if (__winrtRegisterIdentity) {\n    %T.registerRuntimeClassWrapper(this, nativeObject)\n}\n",
                        COM_WRAPPERS_SUPPORT_CLASS_NAME,
                    )
                } else if (plan.requiresOpenRuntimeClassShell()) {
                    CodeBlock.of(
                        "if (this::class == %T::class) {\n    %T.registerRuntimeClassWrapper(this, nativeObject)\n}\n",
                        projectionClassName(plan.type.qualifiedName),
                        COM_WRAPPERS_SUPPORT_CLASS_NAME,
                    )
                } else {
                    CodeBlock.of("%T.registerRuntimeClassWrapper(this, nativeObject)\n", COM_WRAPPERS_SUPPORT_CLASS_NAME)
                },
            )
        }
        val objectReferencePlansByInterface = plan.objectReferenceSurfaceDescriptor
            ?.objectReferencePlans
            .orEmpty()
            .associateBy { it.interfaceName.substringBefore('<') }
        val defaultObjectReferencePlan = plan.defaultInterfaceName
            ?.substringBefore('<')
            ?.let(objectReferencePlansByInterface::get)
        val defaultInterfaceIsRuntimeOwnedMapped = plan.defaultInterfaceName
            ?.let(::isRuntimeOwnedMappedTypeName) == true
        val hasDefaultInterfaceObjectReference = !defaultInterfaceIsRuntimeOwnedMapped &&
            (plan.defaultInterfaceIid != null ||
                (defaultObjectReferencePlan != null && defaultObjectReferencePlan.skippedReason == null) ||
                isMappedCollectionInterfaceName(plan.defaultInterfaceName.orEmpty()))
        addRuntimeClassIdentityMembers(
            builder, plan,
            if (hasDefaultInterfaceObjectReference) "_defaultInterface" else "nativeObject",
        )
        if (hasDefaultInterfaceObjectReference) {
            if (defaultObjectReferencePlan?.usesInner == true) {
                builder.addProperty(
                    PropertySpec.builder("_defaultInterface", COM_OBJECT_REFERENCE_CLASS_NAME)
                        .addModifiers(KModifier.PRIVATE)
                        .getter(
                            FunSpec.getterBuilder()
                                .addCode("return nativeObject\n")
                                .build(),
                        )
                        .build(),
                )
            } else {
                val defaultCacheType = if (
                    plan.runtimeClassBaseTypeName != null ||
                    plan.requiresOpenRuntimeClassShell() ||
                    defaultObjectReferencePlan?.usesDefaultInterfaceObjRef == true
                ) {
                    COM_OBJECT_REFERENCE_CLASS_NAME
                } else {
                    IUNKNOWN_REFERENCE_CLASS_NAME
                }
                builder.addObjectReferenceCacheProperty(
                    name = "_defaultInterface",
                    type = defaultCacheType,
                    createReference =
                        if (defaultObjectReferencePlan != null) {
                            runtimeClassObjectReferenceCacheInitializer(
                                defaultObjectReferencePlan,
                                plan.typesByQualifiedName,
                            ) {
                                CodeBlock.of("Metadata.acquireInterface(nativeObject, %L)",
                                    runtimeClassInterfaceIdCode(defaultObjectReferencePlan.interfaceName, plan))
                            }
                        } else {
                            runtimeClassObjectReferenceCacheInitializer(defaultObjectReferencePlan, plan.typesByQualifiedName) {
                                CodeBlock.of("Metadata.acquireDefaultInterface(nativeObject)")
                            }
                        },
                )
            }
        }
        val cachedImplementedInterfaces = plan.implementedInterfaceBindings
            .filter { it.iid != null }
            .filterNot { isRuntimeOwnedMappedTypeName(it.qualifiedName) }
            .filter { binding ->
                objectReferencePlansByInterface[binding.qualifiedName.substringBefore('<')]?.skippedReason == null
            }
        cachedImplementedInterfaces.forEach { binding ->
            val objectReferencePlan = objectReferencePlansByInterface[binding.qualifiedName.substringBefore('<')]
            val acquireExpression =
                if (plan.composableFactoryBindings.isNotEmpty() && plan.isOverridableRuntimeClassInterface(binding.qualifiedName)) {
                    "Metadata.acquireInterface(winRTComposableObjectReference?.inner ?: nativeObject, %L)"
                } else {
                    "Metadata.acquireInterface(nativeObject, %L)"
                }
            builder.addObjectReferenceCacheProperty(
                name = binding.referencePropertyName(),
                type = IUNKNOWN_REFERENCE_CLASS_NAME,
                createReference = runtimeClassObjectReferenceCacheInitializer(
                    objectReferencePlan,
                    plan.typesByQualifiedName,
                ) {
                    CodeBlock.of(acquireExpression, runtimeClassInterfaceIdCode(binding.qualifiedName, plan))
                },
            )
        }
        addMarshalingInterfaceResolver(builder, plan, cachedImplementedInterfaces)
        requiredInterfaceCacheBindings(plan)
            .filter { it.iid != null }
            .filterNot { isRuntimeOwnedMappedTypeName(it.qualifiedName) }
            .forEach { binding ->
                builder.addObjectReferenceCacheProperty(
                    name = binding.referencePropertyName(),
                    type = IUNKNOWN_REFERENCE_CLASS_NAME,
                    createReference = CodeBlock.builder()
                        .addStatement(
                            "Metadata.acquireInterface(nativeObject, %L)",
                            runtimeClassInterfaceIdCode(binding.qualifiedName, plan),
                        )
                        .build(),
                )
            }
        addRuntimeClassCollectionInterfaceCaches(builder, plan)
        val delegatedInterfaceTargets = runtimeClassDelegatedInterfaceTargets(plan)
        plan.defaultInterfaceName
            ?.takeUnless(::isMappedCollectionInterfaceName)
            ?.takeUnless(::isRuntimeOwnedMappedTypeName)
            ?.takeUnless(String::isMappedRuntimeHelperInterfaceName)
            ?.takeIf { interfaceName -> plan.isPublicRuntimeClassInterface(interfaceName) }
            ?.let { defaultInterfaceName ->
            builder.addRuntimeClassSuperinterface(
                defaultInterfaceName,
                delegatedInterfaceTargets[defaultInterfaceName.substringBefore('<').removeSuffix("?")],
            )
        }
        plan.type.implementedInterfaces
            .filterNot { it.isDefault }
            .filter { implemented -> plan.isPublicRuntimeClassInterface(implemented.interfaceName) }
            .filterNot { implemented ->
                isMappedCollectionInterfaceName(implemented.interfaceName)
            }
            .filterNot { implemented ->
                isRuntimeOwnedMappedTypeName(implemented.interfaceName)
            }
            .filterNot { implemented ->
                implemented.interfaceName.isMappedRuntimeHelperInterfaceName()
            }
            .forEach { implemented ->
                builder.addRuntimeClassSuperinterface(
                    implemented.interfaceName,
                    delegatedInterfaceTargets[implemented.interfaceName.substringBefore('<').removeSuffix("?")],
                )
            }
        plan.mutableCollectionBindings.forEach { binding ->
            addMutableCollectionDelegateSupport(builder, binding)
            builder.addSuperinterface(mutableCollectionProjectedType(binding))
            if (binding.kind == KotlinProjectionMutableCollectionKind.Map) {
                builder.addSuperinterface(mapIterableType(binding))
            }
            addMutableCollectionForwardMembers(builder, binding)
        }
        val readOnlyCollectionBindings = plan.readOnlyCollectionBindings.filterNot { readOnlyBinding ->
            plan.mutableCollectionBindings.any { mutableBinding -> mutableBinding.covers(readOnlyBinding) }
        }
        readOnlyCollectionBindings.forEach { binding ->
            addReadOnlyCollectionDelegateSupport(builder, binding)
            builder.addSuperinterface(readOnlyCollectionProjectedType(binding))
            addReadOnlyCollectionForwardMembers(builder, binding)
        }
        if (plan.usesMappedDataErrorInfoAugmentation) {
            builder.addSuperinterface(plan.dataErrorInfoClassName)
        }
        if (plan.usesMappedDataErrorInfoAugmentation) {
            addMappedDataErrorInfoForwardMembers(builder, plan)
        }
        if (plan.usesMappedPropertyChangedAugmentation) {
            builder.addSuperinterface(plan.propertyChangedNotifierClassName)
            addMappedPropertyChangedForwardMembers(builder, plan)
        }
        if (plan.usesMappedDisposableAugmentation) {
            builder.addSuperinterface(AUTO_CLOSEABLE_CLASS_NAME)
        }
        val requiredIteratorBinding = requiredIteratorBinding(plan)
        requiredIteratorBinding?.let { iteratorBinding ->
            addRequiredIteratorForwardMembers(builder, iteratorBinding)
        }
        addRuntimeClassInterfaceProjectionCaches(builder, plan)
        val requiredForwardSuppressedMemberNames = if (requiredIteratorBinding != null) {
            mappedCollectionMemberNames(plan) + requiredIteratorMemberNames
        } else {
            mappedCollectionMemberNames(plan)
        }
        renderRequiredInterfaceForwardMembers(plan, requiredForwardSuppressedMemberNames).forEach { member ->
            when (member) {
                is TypeSpec -> error("Nested required-interface members are not supported.")
                is FunSpec -> builder.addFunction(member)
                is PropertySpec -> builder.addProperty(member)
                else -> Unit
            }
        }
        if (KotlinProjectionCompanionKind.ActivationFactory in plan.companionKinds && retainsFactories(plan)) {
            builder.addFunction(
                FunSpec.constructorBuilder()
                    .callThisConstructor(CodeBlock.of("ActivationFactory.activate(), %L", if (usesUnpublishedFactory) "true" else "kotlin.Unit"))
                    .build(),
            )
            renderFactoryConstructors(plan).forEach(builder::addFunction)
        }
        renderComposableConstructors(plan).forEach(builder::addFunction)
        val mappedCollectionMemberNames = mappedCollectionMemberNames(plan)
        plan.type.methods
            .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
            .filter { retainsInstanceMember(plan, it.projectedMethodName()) }
            .filterNot { it.isMappedCollectionRuntimeMethod(plan, mappedCollectionMemberNames) }
            .filterNot { method -> isRuntimeClassDelegatedMember(plan, method.abiSlotConstantName(plan.type.methods)) }
            .filterNot { method ->
                plan.instanceMemberBindings
                    .firstOrNull { it.bindingName == method.abiSlotConstantName(plan.type.methods) }
                    ?.isRuntimeOwnedMappedBinding == true
            }
            .filterNot { method ->
                plan.instanceMemberBindings
                    .firstOrNull { it.bindingName == method.abiSlotConstantName(plan.type.methods) }
                    ?.isMappedRuntimeHelperBinding == true
            }
            .filterNot { plan.usesMappedDisposableAugmentation && it.name == "Close" && it.parameters.isEmpty() }
            .filterNot { plan.usesMappedDataErrorInfoAugmentation && it.name == "GetErrors" }
            .forEach { method ->
                builder.addFunction(renderRuntimeClassInterfaceForwardMethod(plan, method) ?: renderRuntimeMethod(plan, method))
            }
        addRuntimeClassAuthoringInvokeBridges(builder, plan, mappedCollectionMemberNames)
        plan.type.properties
            .filterNot { it.isStatic }
            .filter { retainsInstanceMember(plan, it.name.replaceFirstChar(Char::lowercase)) }
            .filter { it.hasNativeProjectionGetterAccessor() }
            .filterNot { it.isMappedCollectionRuntimeProperty(plan, mappedCollectionMemberNames) }
            .filterNot { property -> isRuntimeClassDelegatedMember(plan, "${property.name.uppercase()}_GETTER_SLOT") }
            .filterNot { property ->
                plan.instanceMemberBindings
                    .firstOrNull { it.bindingName == "${property.name.uppercase()}_GETTER_SLOT" }
                    ?.isRuntimeOwnedMappedBinding == true
            }
            .filterNot { property ->
                plan.instanceMemberBindings
                    .firstOrNull { it.bindingName == "${property.name.uppercase()}_GETTER_SLOT" }
                    ?.isMappedRuntimeHelperBinding == true
            }
            .filterNot { plan.usesMappedDataErrorInfoAugmentation && it.name == "HasErrors" }
            .forEach { property ->
                builder.addProperty(renderRuntimeClassInterfaceForwardProperty(plan, property) ?: renderRuntimeProperty(plan, property))
            }
        plan.type.events
            .filterNot { it.isStatic }
            .filter { retainsInstanceMember(plan, it.name.replaceFirstChar(Char::lowercase)) }
            .filterNot { plan.usesMappedDataErrorInfoAugmentation && it.name == "ErrorsChanged" }
            .filterNot { plan.usesMappedPropertyChangedAugmentation && it.name == "PropertyChanged" }
            .filterNot { event -> isRuntimeClassDelegatedMember(plan, "${event.name.uppercase()}_ADD_SLOT") }
            .filterNot { event ->
                plan.instanceMemberBindings
                    .firstOrNull { it.bindingName == "${event.name.uppercase()}_ADD_SLOT" }
                    ?.isRuntimeOwnedMappedBinding == true
            }
            .filterNot { event ->
                plan.instanceMemberBindings
                    .firstOrNull { it.bindingName == "${event.name.uppercase()}_ADD_SLOT" }
                    ?.isMappedRuntimeHelperBinding == true
            }
            .forEach { event ->
            val forwardEvent = renderRuntimeClassInterfaceForwardEvent(plan, event)
            if (forwardEvent != null) {
                builder.addProperty(forwardEvent.property)
                forwardEvent.functions.forEach(builder::addFunction)
                return@forEach
            }
            val addBinding = plan.instanceMemberBindings.firstOrNull {
                it.bindingName == "${event.name.uppercase()}_ADD_SLOT"
            }
            val eventSourceBinding = plan.boundInstanceEventSource(event)
            val eventModifiers = addBinding?.let { runtimeClassMemberModifiers(plan, it) } ?: listOf(KModifier.OVERRIDE)
            addEventProperty(
                owner = builder,
                event = event,
                eventInvokeDescriptor = plan.eventInvokeDescriptors.firstOrNull { it.eventName == event.name && !it.isStatic },
                abstract = false,
                override = true,
                modifiers = eventModifiers,
                eventSourceOwnerTypeName = eventSourceBinding?.ownerTypeName,
                eventSourceEventTypeName = eventSourceBinding?.eventTypeBinding?.typeName,
                eventSourceObjectReference = eventSourceBinding?.let { CodeBlock.of(it.memberBinding.ownerCachePropertyName) },
                eventSourceAddSlot = eventSourceBinding?.memberBinding?.slotCodeBlock(),
                fallbackToAddRemove = addBinding == null,
                xamlLifetime = plan.type.hasXamlEventLifetime,
            )
            (renderBoundEventFunctions(plan, event, override = true) ?: renderEventFunctions(event, abstract = false, override = true))
                .forEach(builder::addFunction)
        }
        if (plan.usesMappedDisposableAugmentation) {
            builder.addFunction(
                FunSpec.builder("close")
                    .addModifiers(KModifier.OVERRIDE)
                    .addCode("%T(nativeObject).close()\n", WINRT_CLOSABLE_OBJECT_CLASS_NAME)
                    .build(),
            )
        }
        val staticMethods = plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedStaticMethod)
        val staticProperties = plan.type.properties.filter { it.isStatic }
        val staticEvents = plan.type.events.filter { it.isStatic }
        if (staticMethods.isNotEmpty() || staticProperties.isNotEmpty() || staticEvents.isNotEmpty() ||
            KotlinProjectionCompanionKind.Metadata in plan.companionKinds) {
            builder.addType(buildMetadataCompanionShell(plan, staticMethods, staticProperties, staticEvents))
        }
        appendCompanionShells(builder, plan, excludeKinds = setOf(KotlinProjectionCompanionKind.Metadata))
        return builder.build()
    }

    private fun addRuntimeClassAuthoringInvokeBridges(
        builder: TypeSpec.Builder,
        plan: KotlinTypeProjectionPlan,
        mappedCollectionMemberNames: Set<String>,
    ) {
        plan.type.methods
            .filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
            .filter { retainsInstanceMember(plan, it.projectedMethodName()) }
            .filterNot { it.isMappedCollectionRuntimeMethod(plan, mappedCollectionMemberNames) }
            .filterNot { method -> isRuntimeClassDelegatedMember(plan, method.abiSlotConstantName(plan.type.methods)) }
            .filterNot { method ->
                plan.instanceMemberBindings
                    .firstOrNull { it.bindingName == method.abiSlotConstantName(plan.type.methods) }
                    ?.isRuntimeOwnedMappedBinding == true
            }
            .filterNot { method ->
                plan.instanceMemberBindings
                    .firstOrNull { it.bindingName == method.abiSlotConstantName(plan.type.methods) }
                    ?.isMappedRuntimeHelperBinding == true
            }
            .filterNot { plan.usesMappedDisposableAugmentation && it.name == "Close" && it.parameters.isEmpty() }
            .filterNot { plan.usesMappedDataErrorInfoAugmentation && it.name == "GetErrors" }
            .mapNotNull { method ->
                val binding = plan.instanceMemberBindings.firstOrNull {
                    it.bindingName == method.abiSlotConstantName(plan.type.methods)
                } ?: return@mapNotNull null
                val modifiers = runtimeClassMemberModifiers(plan, binding)
                if (KModifier.PROTECTED !in modifiers) {
                    return@mapNotNull null
                }
                renderRuntimeClassAuthoringInvokeBridge(method, method.projectedRuntimeClassMethodName(plan, modifiers))
            }
            .forEach(builder::addFunction)
    }

    private fun renderRuntimeClassAuthoringInvokeBridge(
        method: WinRTMethodDefinition,
        methodName: String,
    ): FunSpec {
        val parameterSpecs = method.projectedKotlinParameters().map { parameter ->
            ParameterSpec.builder(parameter.name, resolveValueTypeName(parameter.typeName)).build()
        }
        val arguments = parameterSpecs.joinToString(", ") { parameter -> parameter.name.escapeAsKotlinIdentifierIfNeeded() }
        val returns = if (isWinRTVoidTypeName(method.projectedKotlinReturnTypeName())) {
            UNIT
        } else {
            resolveValueTypeName(method.projectedKotlinReturnTypeName())
        }
        return FunSpec.builder(authoringInvokeBridgeName(method))
            .addParameters(parameterSpecs)
            .returns(returns)
            .apply {
                if (returns == UNIT) {
                    addCode("%L(%L)\n", methodName, arguments)
                } else {
                    addCode("return %L(%L)\n", methodName, arguments)
                }
            }
            .build()
    }

    private fun addRuntimeClassInterfaceProjectionCaches(
        builder: TypeSpec.Builder,
        plan: KotlinTypeProjectionPlan,
    ) {
        if (suppressProjectedMemberSlotConstants) {
            return
        }
        val delegatedTargets = runtimeClassDelegatedInterfaceTargets(plan).keys
        runtimeClassInterfaceProjectionForwardTargets(plan).values
            .filterNot { it.interfaceName in delegatedTargets }
            // CsWinRT creates interface caches on demand. An entirely unused forwarding
            // surface needs no lazy initializer that roots its proxy in Native codegen.
            .filter { nativeInstanceMemberDemand?.requiresInstanceSurface(it.rawInterfaceName) != false }
            .distinctBy { it.projectionPropertyName }
            .sortedBy { it.projectionPropertyName }
            .forEach { target ->
                val initializer = if (
                    target.ownerCachePropertyName == "_defaultInterface" &&
                    !target.usesFastAbiDefaultInterface
                ) {
                    val rawInterfaceType = projectionClassName(target.rawInterfaceName)
                    CodeBlock.of(
                        "%T.Metadata.wrap(Metadata.acquireInterface(nativeObject, %T.Metadata.IID))\n",
                        rawInterfaceType,
                        rawInterfaceType,
                    )
                } else {
                    val rawInterfaceType = projectionClassName(target.rawInterfaceName)
                    CodeBlock.of(
                        "%T.Metadata.wrap(%L)\n",
                        rawInterfaceType,
                        target.ownerCachePropertyName,
                    )
                }
                builder.addManagedValueCacheProperty(
                    name = target.projectionPropertyName,
                    type = resolveTypeName(target.interfaceName),
                    createValue = initializer,
                )
            }
    }

    private fun runtimeClassInterfaceProjectionDelegate(
        target: RuntimeClassInterfaceProjectionForwardTarget,
    ): CodeBlock =
        CodeBlock.of(
            "%T.Metadata.wrap(%L)",
            resolveTypeName(target.rawInterfaceName),
            target.ownerCachePropertyName,
        )

    private fun TypeSpec.Builder.addRuntimeClassSuperinterface(
        interfaceName: String,
        target: RuntimeClassInterfaceProjectionForwardTarget?,
    ) {
        val typeName = resolveTypeName(interfaceName)
        if (target == null) {
            addSuperinterface(typeName)
        } else {
            addSuperinterface(typeName, runtimeClassInterfaceProjectionDelegate(target))
        }
    }

    private fun runtimeClassForwardTarget(
        plan: KotlinTypeProjectionPlan,
        binding: KotlinProjectionInstanceMemberBinding?,
    ): RuntimeClassInterfaceProjectionForwardTarget? {
        if (suppressProjectedMemberSlotConstants || binding == null || plan.usesDirectFastAbiVtableSlot(binding)) return null
        return runtimeClassInterfaceProjectionForwardTargets(plan)[binding.ownerInterfaceQualifiedName.substringBefore('<')]
    }

    private fun renderRuntimeClassInterfaceForwardMethod(
        plan: KotlinTypeProjectionPlan,
        method: WinRTMethodDefinition,
    ): FunSpec? {
        val binding = plan.instanceMemberBindings.firstOrNull { it.bindingName == method.abiSlotConstantName(plan.type.methods) }
            ?: return null
        val target = runtimeClassForwardTarget(plan, binding) ?: return null
        val objectShape = runtimeObjectMethodShape(method)
        val modifiers = objectShape?.let { listOf(KModifier.OVERRIDE) } ?: runtimeClassMemberModifiers(plan, binding)
        val functionName = objectShape?.name ?: method.projectedRuntimeClassMethodName(plan, modifiers)
        val targetFunctionName = objectShape?.name ?: method.projectedMethodName()
        val parameterSpecs = objectShape?.parameters ?: method.projectedKotlinParameters().map { parameter ->
            ParameterSpec.builder(parameter.name, resolveValueTypeName(parameter.typeName)).build()
        }
        val arguments = parameterSpecs.joinToString(", ") { parameter -> parameter.name.escapeAsKotlinIdentifierIfNeeded() }
        val returns = objectShape?.returnType ?: resolveValueTypeName(method.projectedKotlinReturnTypeName())
        return FunSpec.builder(functionName)
            .addProjectedAttributeAnnotations(binding.projectedAttributes)
            .addMethodGenericParameters(method, objectShape)
            .addModifiers(modifiers)
            .addParameters(parameterSpecs)
            .returns(returns)
            .apply {
                if (objectShape?.kind == RuntimeObjectMethodKind.Equals) {
                    addCode("if (other !is %T) return false\n", IWINRT_OBJECT_CLASS_NAME)
                }
                if (returns == UNIT) {
                    addCode("%L.%N(%L)\n", target.projectionPropertyName, targetFunctionName, arguments)
                } else {
                    addCode("return %L.%N(%L)\n", target.projectionPropertyName, targetFunctionName, arguments)
                }
            }
            .build()
    }

    private fun runtimeClassPropertyForwardTarget(
        plan: KotlinTypeProjectionPlan,
        property: WinRTPropertyDefinition,
    ): RuntimeClassInterfaceProjectionForwardTarget? {
        val getter = plan.instanceMemberBindings.firstOrNull { it.bindingName == "${property.name.uppercase()}_GETTER_SLOT" }
            ?: return null
        val target = runtimeClassForwardTarget(plan, getter) ?: return null
        if (!property.isReadOnly) {
            val setter = plan.instanceMemberBindings.firstOrNull { it.bindingName == "${property.name.uppercase()}_SETTER_SLOT" }
                ?: return null
            if (setter.ownerInterfaceQualifiedName.substringBefore('<') != getter.ownerInterfaceQualifiedName.substringBefore('<')) return null
        }
        return target
    }

    private fun renderRuntimeClassInterfaceForwardProperty(
        plan: KotlinTypeProjectionPlan,
        property: WinRTPropertyDefinition,
    ): PropertySpec? {
        val target = runtimeClassPropertyForwardTarget(plan, property) ?: return null
        val getterBinding = plan.instanceMemberBindings.first { it.bindingName == "${property.name.uppercase()}_GETTER_SLOT" }
        val propertyName = property.name.replaceFirstChar(Char::lowercase)
        val propertyTypeName = property.projectedPropertyTypeName(getterBinding.ownerInterfaceQualifiedName, plan.typesByQualifiedName)
        val builder = PropertySpec.builder(propertyName, resolveValueTypeName(propertyTypeName))
            .mutable(!property.isReadOnly)
            .addProjectedAttributeAnnotations(getterBinding.projectedAttributes)
            .addModifiers(runtimeClassMemberModifiers(plan, getterBinding))
            .getter(
                FunSpec.getterBuilder()
                    .addCode("return %L.%N\n", target.projectionPropertyName, propertyName)
                    .build(),
            )
        if (!property.isReadOnly) {
            val setterBinding = plan.instanceMemberBindings.firstOrNull {
                it.bindingName == "${property.name.uppercase()}_SETTER_SLOT"
            } ?: return null
            if (setterBinding.ownerInterfaceQualifiedName.substringBefore('<') != getterBinding.ownerInterfaceQualifiedName.substringBefore('<')) {
                return null
            }
            val setterTarget = runtimeClassInterfaceProjectionForwardTargets(plan)[setterBinding.ownerInterfaceQualifiedName.substringBefore('<')]
                ?: return null
            builder.setter(
                FunSpec.setterBuilder()
                    .addParameter("value", resolveValueTypeName(propertyTypeName))
                    .addCode("%L.%N=value\n", setterTarget.projectionPropertyName, propertyName)
                    .build(),
            )
        }
        return builder.build()
    }

    private data class RuntimeClassForwardEvent(
        val property: PropertySpec,
        val functions: List<FunSpec>,
    )

    private fun renderRuntimeClassInterfaceForwardEvent(
        plan: KotlinTypeProjectionPlan,
        event: WinRTEventDefinition,
    ): RuntimeClassForwardEvent? {
        if (suppressProjectedMemberSlotConstants) {
            return null
        }
        val addBinding = plan.instanceMemberBindings.firstOrNull {
            it.bindingName == "${event.name.uppercase()}_ADD_SLOT"
        } ?: return null
        if (plan.usesDirectFastAbiVtableSlot(addBinding)) {
            return null
        }
        val target = runtimeClassInterfaceProjectionForwardTargets(plan)[addBinding.ownerInterfaceQualifiedName.substringBefore('<')]
            ?: return null
        val eventName = event.name.replaceFirstChar(Char::lowercase)
        val delegateTypeName = resolveTypeName(event.delegateTypeName)
        val property = PropertySpec.builder(eventName, WINRT_EVENT_CLASS_NAME.parameterizedBy(delegateTypeName))
            .addModifiers(runtimeClassMemberModifiers(plan, addBinding))
            .getter(
                FunSpec.getterBuilder()
                    .addCode("return %L.%L\n", target.projectionPropertyName, eventName)
                    .build(),
            )
            .build()
        val functions = listOf(
            FunSpec.builder("add${event.name}")
                .addModifiers(runtimeClassMemberModifiers(plan, addBinding))
                .addParameter("handler", delegateTypeName.copy(nullable = true))
                .returns(EVENT_REGISTRATION_TOKEN_CLASS_NAME)
                .addCode("return %L.add%L(handler)\n", target.projectionPropertyName, event.name)
                .build(),
            FunSpec.builder("remove${event.name}")
                .addModifiers(runtimeClassMemberModifiers(plan, addBinding))
                .addParameter("token", EVENT_REGISTRATION_TOKEN_CLASS_NAME)
                .addCode("%L.remove%L(token)\n", target.projectionPropertyName, event.name)
                .build(),
        )
        return RuntimeClassForwardEvent(property, functions)
    }

    private data class RuntimeClassInterfaceProjectionForwardTarget(
        val rawInterfaceName: String,
        val interfaceName: String,
        val ownerCachePropertyName: String,
        val projectionPropertyName: String,
        val usesFastAbiDefaultInterface: Boolean = false,
    )

    private fun runtimeClassDelegatedInterfaceTargets(
        plan: KotlinTypeProjectionPlan,
    ): Map<String, RuntimeClassInterfaceProjectionForwardTarget> =
        if (plan.canUseRuntimeClassInterfaceDelegation()) {
            runtimeClassInterfaceProjectionForwardTargets(plan)
                .filterKeys { interfaceName -> plan.isPublicRuntimeClassInterface(interfaceName) }
        } else {
            emptyMap()
        }

    private fun KotlinTypeProjectionPlan.canUseRuntimeClassInterfaceDelegation(): Boolean = false

    internal fun isRuntimeClassDelegatedInterface(
        plan: KotlinTypeProjectionPlan,
        interfaceName: String,
    ): Boolean =
        interfaceName.substringBefore('<').removeSuffix("?") in runtimeClassDelegatedInterfaceTargets(plan)

    private fun isRuntimeClassDelegatedMember(
        plan: KotlinTypeProjectionPlan,
        bindingName: String,
    ): Boolean {
        val binding = plan.instanceMemberBindings.firstOrNull { it.bindingName == bindingName } ?: return false
        return isRuntimeClassDelegatedInterface(plan, binding.ownerInterfaceQualifiedName)
    }

    private fun runtimeClassInterfaceProjectionForwardTargets(
        plan: KotlinTypeProjectionPlan,
    ): Map<String, RuntimeClassInterfaceProjectionForwardTarget> {
        if (cachedRuntimeClassForwardTargetsPlan === plan) {
            return cachedRuntimeClassForwardTargets
        }
        val targets = computeRuntimeClassInterfaceProjectionForwardTargets(plan)
        cachedRuntimeClassForwardTargetsPlan = plan
        cachedRuntimeClassForwardTargets = targets
        return targets
    }

    private fun computeRuntimeClassInterfaceProjectionForwardTargets(
        plan: KotlinTypeProjectionPlan,
    ): Map<String, RuntimeClassInterfaceProjectionForwardTarget> {
        val ownerInterfaceBindings = plan.instanceMemberBindings
            .filterNot { binding -> plan.usesDirectFastAbiVtableSlot(binding) }
            // CsWinRT code_writers.h write_class_method/write_property call ABI helpers with
            // the class's existing object reference. The default-interface reference is
            // already owned by this wrapper; another projection would allocate a lazy,
            // clone the reference and create a second wrapper before its first member call.
            // Keep the planned owner/slot bindings (including inherited members) and let
            // the normal bound-member renderer emit those calls directly.
            .filterNot { binding ->
                binding.ownerInterfaceQualifiedName.substringBefore('<').removeSuffix("?") ==
                    plan.defaultInterfaceName?.substringBefore('<')?.removeSuffix("?")
            }
            .filter { binding ->
                plan.classMemberMergeDescriptor?.interfaceDescriptors
                    ?.firstOrNull { it.interfaceTypeName == binding.ownerInterfaceQualifiedName.substringBefore('<') }
                    ?.isAccessibleInProjection != false
            }
            .groupBy { binding -> binding.ownerInterfaceQualifiedName.substringBefore('<').removeSuffix("?") }
        return ownerInterfaceBindings.mapNotNull { (rawInterfaceName, bindings) ->
            if (isMappedCollectionInterfaceName(rawInterfaceName) || isRuntimeOwnedMappedTypeName(rawInterfaceName)) {
                return@mapNotNull null
            }
            if (rawInterfaceName.isMappedRuntimeHelperInterfaceName()) {
                return@mapNotNull null
            }
            val interfaceType = plan.typesByQualifiedName[rawInterfaceName] ?: return@mapNotNull null
            if (interfaceType.kind != WinRTTypeKind.Interface) {
                return@mapNotNull null
            }
            val interfacePlan = plan.copy(
                type = interfaceType,
                declarationKind = KotlinProjectionDeclarationKind.Interface,
                defaultInterfaceName = null,
                defaultInterfaceIid = null,
                staticInterfaceNames = emptyList(),
                staticInterfaceBindings = emptyList(),
                implementedInterfaceBindings = emptyList(),
                instanceMemberBindings = emptyList(),
                staticMemberBindings = emptyList(),
                classMemberMergeDescriptor = null,
            )
            if (!canRenderInterfaceProxy(interfacePlan)) {
                return@mapNotNull null
            }
            val expectedOwnerCache = requiredForwardOwnerCache(
                bindings.first().ownerInterfaceQualifiedName,
                plan.defaultInterfaceName,
            )
            // C++/WinRT consumes a property through the declaring interface's ABI slot.
            // For a property-only interface the class already owns that exact queried
            // reference. The bound-property emitter can use it for both accessors.
            if (expectedOwnerCache != "_defaultInterface" &&
                interfaceType.properties.isNotEmpty() && interfaceType.events.isEmpty() &&
                interfaceType.methods.none(WinRTMethodDefinition::isOrdinaryProjectedMethod) &&
                bindings.all { member ->
                    member.slot != null && member.ownerCachePropertyName == expectedOwnerCache &&
                        member.ownerInterfaceQualifiedName == rawInterfaceName && member.slotInterfaceQualifiedName == rawInterfaceName
                }
            ) {
                return@mapNotNull null
            }
            val binding = bindings.firstOrNull { candidate ->
                candidate.ownerCachePropertyName == expectedOwnerCache
            } ?: bindings.firstOrNull { candidate ->
                candidate.slotInterfaceQualifiedName.substringBefore('<').removeSuffix("?") == rawInterfaceName
            }
            val ownerCachePropertyName = binding?.ownerCachePropertyName
                ?: expectedOwnerCache.takeIf {
                    rawInterfaceName != plan.defaultInterfaceName?.substringBefore('<')?.removeSuffix("?") &&
                        plan.implementedInterfaceBindings.any { implemented ->
                            implemented.iid != null &&
                                implemented.qualifiedName.substringBefore('<').removeSuffix("?") == rawInterfaceName &&
                                plan.objectReferenceSurfaceDescriptor
                                    ?.objectReferencePlans
                                    ?.firstOrNull { objectReference ->
                                        objectReference.interfaceName.substringBefore('<').removeSuffix("?") == rawInterfaceName
                                    }
                                    ?.skippedReason == null
                        }
                }
                ?: return@mapNotNull null
            rawInterfaceName to RuntimeClassInterfaceProjectionForwardTarget(
                rawInterfaceName = rawInterfaceName,
                interfaceName = bindings.first().ownerInterfaceQualifiedName,
                ownerCachePropertyName = ownerCachePropertyName,
                projectionPropertyName = "_${interfaceType.name.replaceFirstChar(Char::lowercase)}Projection",
                usesFastAbiDefaultInterface = ownerCachePropertyName == "_defaultInterface" &&
                    plan.fastAbiClassDescriptor?.containsOtherInterface(rawInterfaceName) == true,
            )
        }.toMap()
    }

    private fun KotlinTypeProjectionPlan.usesDirectFastAbiVtableSlot(
        binding: KotlinProjectionInstanceMemberBinding,
    ): Boolean {
        if (binding.ownerCachePropertyName != "_defaultInterface") {
            return false
        }
        val slot = binding.slot ?: return false
        val slotInterfaceName = binding.slotInterfaceQualifiedName.substringBefore('<').removeSuffix("?")
        val interfaceSlot = fastAbiClassDescriptor
            ?.interfaceSlots
            ?.firstOrNull { candidate -> candidate.interfaceName == slotInterfaceName }
            ?: return false
        return slot >= interfaceSlot.vtableStartIndex &&
            slot < interfaceSlot.vtableStartIndex + interfaceSlot.methodCount
    }

    private fun KotlinTypeProjectionPlan.isPublicRuntimeClassInterface(interfaceName: String): Boolean {
        val rawName = interfaceName.substringBefore('<').removeSuffix("?")
        val descriptor = classMemberMergeDescriptor
            ?.interfaceDescriptors
            ?.firstOrNull { it.interfaceTypeName == rawName }
        return descriptor?.let { it.isAccessibleInProjection && !it.isOverridableInterface && !it.isProtectedInterface } ?: true
    }

    private fun KotlinTypeProjectionPlan.isOverridableRuntimeClassInterface(interfaceName: String): Boolean {
        val rawName = interfaceName.substringBefore('<').removeSuffix("?")
        return type.implementedInterfaces.any { implementation ->
            implementation.interfaceName == rawName && implementation.isOverridable
        } ||
            classMemberMergeDescriptor
            ?.interfaceDescriptors
            ?.any { descriptor -> descriptor.interfaceTypeName == rawName && descriptor.isOverridableInterface } == true
    }

    private fun addRuntimeClassIdentityMembers(
        builder: TypeSpec.Builder,
        plan: KotlinTypeProjectionPlan,
        identityObjectReference: String,
    ) {
        // CsWinRT ThisPtr uses _default or _inner.As(default IID), so incoming
        // interface views of the same runtime class compare with one ABI type.
        if (plan.type.methods.none { it.isObjectEquals }) {
            builder.addFunction(
                FunSpec.builder("equals")
                    .addModifiers(KModifier.OVERRIDE)
                    .addParameter("other", ANY.copy(nullable = true))
                    .returns(Boolean::class)
                    .addCode(
                        "if (other !is %T) {\nreturn false\n}\nreturn %L.pointer == other.%L.pointer\n",
                        projectionClassName(plan.type.qualifiedName),
                        identityObjectReference,
                        identityObjectReference,
                    )
                    .build(),
            )
        }
        if (plan.type.methods.none { it.isObjectGetHashCode }) {
            builder.addFunction(
                FunSpec.builder("hashCode")
                    .addModifiers(KModifier.OVERRIDE)
                    .returns(Int::class)
                    .addCode("return %L.pointer.hashCode()\n", identityObjectReference)
                    .build(),
            )
        }
    }

    private fun addMutableCollectionForwardMembers(
        builder: TypeSpec.Builder,
        binding: KotlinProjectionMutableCollectionBinding,
    ) {
        when (binding.kind) {
            KotlinProjectionMutableCollectionKind.Vector -> addMutableListForwardMembers(builder, binding)
            KotlinProjectionMutableCollectionKind.Map -> addMutableMapForwardMembers(builder, binding)
        }
    }

    private fun KotlinProjectionMutableCollectionBinding.covers(
        readOnlyBinding: KotlinProjectionReadOnlyCollectionBinding,
    ): Boolean = when (kind) {
        KotlinProjectionMutableCollectionKind.Vector ->
            readOnlyBinding.kind in setOf(KotlinProjectionReadOnlyCollectionKind.Iterable, KotlinProjectionReadOnlyCollectionKind.VectorView)
        KotlinProjectionMutableCollectionKind.Map ->
            readOnlyBinding.kind == KotlinProjectionReadOnlyCollectionKind.MapView
    }

    private fun addReadOnlyCollectionForwardMembers(
        builder: TypeSpec.Builder,
        binding: KotlinProjectionReadOnlyCollectionBinding,
    ) {
        when (binding.kind) {
            KotlinProjectionReadOnlyCollectionKind.Iterable -> {
                val elementType = resolveValueTypeName(requireNotNull(binding.elementBinding))
                builder.addFunction(
                    FunSpec.builder("iterator")
                        .addModifiers(KModifier.OVERRIDE)
                        .returns(Iterator::class.asClassName().parameterizedBy(elementType))
                        .addCode("return %L.iterator()\n", binding.delegatePropertyName)
                        .build(),
                )
            }
            KotlinProjectionReadOnlyCollectionKind.VectorView -> {
                val elementType = resolveValueTypeName(requireNotNull(binding.elementBinding))
                builder.addProperty(
                    PropertySpec.builder("size", Int::class)
                        .addModifiers(KModifier.OVERRIDE)
                        .getter(FunSpec.getterBuilder().addCode("return %L.size\n", binding.delegatePropertyName).build())
                        .build(),
                )
                builder.addFunction(FunSpec.builder("isEmpty").addModifiers(KModifier.OVERRIDE).returns(Boolean::class).addCode("return %L.isEmpty()\n", binding.delegatePropertyName).build())
                builder.addFunction(FunSpec.builder("contains").addModifiers(KModifier.OVERRIDE).addParameter("element", elementType).returns(Boolean::class).addCode("return %L.contains(element)\n", binding.delegatePropertyName).build())
                builder.addFunction(FunSpec.builder("containsAll").addModifiers(KModifier.OVERRIDE).addParameter("elements", Collection::class.asClassName().parameterizedBy(elementType)).returns(Boolean::class).addCode("return %L.containsAll(elements)\n", binding.delegatePropertyName).build())
                builder.addFunction(FunSpec.builder("iterator").addModifiers(KModifier.OVERRIDE).returns(Iterator::class.asClassName().parameterizedBy(elementType)).addCode("return %L.iterator()\n", binding.delegatePropertyName).build())
                builder.addFunction(FunSpec.builder("listIterator").addModifiers(KModifier.OVERRIDE).returns(ListIterator::class.asClassName().parameterizedBy(elementType)).addCode("return %L.listIterator()\n", binding.delegatePropertyName).build())
                builder.addFunction(FunSpec.builder("listIterator").addModifiers(KModifier.OVERRIDE).addParameter("index", Int::class).returns(ListIterator::class.asClassName().parameterizedBy(elementType)).addCode("return %L.listIterator(index)\n", binding.delegatePropertyName).build())
                builder.addFunction(FunSpec.builder("subList").addModifiers(KModifier.OVERRIDE).addParameter("fromIndex", Int::class).addParameter("toIndex", Int::class).returns(List::class.asClassName().parameterizedBy(elementType)).addCode("return %L.subList(fromIndex, toIndex)\n", binding.delegatePropertyName).build())
                builder.addFunction(FunSpec.builder("get").addModifiers(KModifier.OVERRIDE).addParameter("index", Int::class).returns(elementType).addCode("return %L[index]\n", binding.delegatePropertyName).build())
                builder.addFunction(FunSpec.builder("indexOf").addModifiers(KModifier.OVERRIDE).addParameter("element", elementType).returns(Int::class).addCode("return %L.indexOf(element)\n", binding.delegatePropertyName).build())
                builder.addFunction(FunSpec.builder("lastIndexOf").addModifiers(KModifier.OVERRIDE).addParameter("element", elementType).returns(Int::class).addCode("return %L.lastIndexOf(element)\n", binding.delegatePropertyName).build())
            }
            KotlinProjectionReadOnlyCollectionKind.MapView -> {
                val keyType = resolveValueTypeName(requireNotNull(binding.keyBinding))
                val valueType = resolveValueTypeName(requireNotNull(binding.valueBinding))
                val entryType = Map.Entry::class.asClassName().parameterizedBy(keyType, valueType)
                builder.addProperty(PropertySpec.builder("size", Int::class).addModifiers(KModifier.OVERRIDE).getter(FunSpec.getterBuilder().addCode("return %T.count(%L)\n", WINRT_READ_ONLY_DICTIONARY_PROJECTION_CLASS_NAME, binding.ownerCachePropertyName).build()).build())
                builder.addProperty(PropertySpec.builder("entries", Set::class.asClassName().parameterizedBy(entryType)).addModifiers(KModifier.OVERRIDE).getter(FunSpec.getterBuilder().addCode("return %L.entries\n", binding.delegatePropertyName).build()).build())
                builder.addProperty(PropertySpec.builder("keys", Set::class.asClassName().parameterizedBy(keyType)).addModifiers(KModifier.OVERRIDE).getter(FunSpec.getterBuilder().addCode("return %L.keys\n", binding.delegatePropertyName).build()).build())
                builder.addProperty(PropertySpec.builder("values", Collection::class.asClassName().parameterizedBy(valueType)).addModifiers(KModifier.OVERRIDE).getter(FunSpec.getterBuilder().addCode("return %L.values\n", binding.delegatePropertyName).build()).build())
                builder.addFunction(FunSpec.builder("containsKey").addModifiers(KModifier.OVERRIDE).addParameter("key", keyType).returns(Boolean::class).addCode("return %L.containsKey(key)\n", binding.delegatePropertyName).build())
                builder.addFunction(FunSpec.builder("containsValue").addModifiers(KModifier.OVERRIDE).addParameter("value", valueType).returns(Boolean::class).addCode("return %L.containsValue(value)\n", binding.delegatePropertyName).build())
                builder.addFunction(FunSpec.builder("get").addModifiers(KModifier.OVERRIDE).addParameter("key", keyType).returns(valueType.copy(nullable = true)).addCode("return %L[key]\n", binding.delegatePropertyName).build())
                builder.addFunction(FunSpec.builder("isEmpty").addModifiers(KModifier.OVERRIDE).returns(Boolean::class).addCode("return size == 0\n").build())
            }
        }
    }

    private fun addMutableListForwardMembers(
        builder: TypeSpec.Builder,
        binding: KotlinProjectionMutableCollectionBinding,
    ) {
        val elementType = resolveValueTypeName(requireNotNull(binding.elementBinding))
        val collectionType = Collection::class.asClassName().parameterizedBy(elementType)
        val mutableListType = MUTABLE_LIST_CLASS_NAME.parameterizedBy(elementType)
        builder.addProperty(
            PropertySpec.builder("size", Int::class)
                .addModifiers(KModifier.OVERRIDE)
                .getter(FunSpec.getterBuilder().addCode("return %L.size\n", binding.delegatePropertyName).build())
                .build(),
        )
        fun forwardBoolean(name: String, parameterName: String, parameterType: TypeName) {
            builder.addFunction(
                FunSpec.builder(name)
                    .addModifiers(KModifier.OVERRIDE)
                    .addParameter(parameterName, parameterType)
                    .returns(Boolean::class)
                    .addCode("return %L.%L(%L)\n", binding.delegatePropertyName, name, parameterName)
                    .build(),
            )
        }
        forwardBoolean("contains", "element", elementType)
        forwardBoolean("containsAll", "elements", collectionType)
        forwardBoolean("add", "element", elementType)
        forwardBoolean("addAll", "elements", collectionType)
        builder.addFunction(
            FunSpec.builder("addAll")
                .addModifiers(KModifier.OVERRIDE)
                .addParameter("index", Int::class)
                .addParameter("elements", collectionType)
                .returns(Boolean::class)
                .addCode("return %L.addAll(index, elements)\n", binding.delegatePropertyName)
                .build(),
        )
        forwardBoolean("remove", "element", elementType)
        forwardBoolean("removeAll", "elements", collectionType)
        forwardBoolean("retainAll", "elements", collectionType)
        builder.addFunction(FunSpec.builder("isEmpty").addModifiers(KModifier.OVERRIDE).returns(Boolean::class).addCode("return %L.isEmpty()\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("iterator").addModifiers(KModifier.OVERRIDE).returns(MUTABLE_ITERATOR_CLASS_NAME.parameterizedBy(elementType)).addCode("return %L.iterator()\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("listIterator").addModifiers(KModifier.OVERRIDE).returns(MUTABLE_LIST_ITERATOR_CLASS_NAME.parameterizedBy(elementType)).addCode("return %L.listIterator()\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("listIterator").addModifiers(KModifier.OVERRIDE).addParameter("index", Int::class).returns(MUTABLE_LIST_ITERATOR_CLASS_NAME.parameterizedBy(elementType)).addCode("return %L.listIterator(index)\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("subList").addModifiers(KModifier.OVERRIDE).addParameter("fromIndex", Int::class).addParameter("toIndex", Int::class).returns(mutableListType).addCode("return %L.subList(fromIndex, toIndex)\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("get").addModifiers(KModifier.OVERRIDE).addParameter("index", Int::class).returns(elementType).addCode("return %L[index]\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("indexOf").addModifiers(KModifier.OVERRIDE).addParameter("element", elementType).returns(Int::class).addCode("return %L.indexOf(element)\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("lastIndexOf").addModifiers(KModifier.OVERRIDE).addParameter("element", elementType).returns(Int::class).addCode("return %L.lastIndexOf(element)\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("add").addModifiers(KModifier.OVERRIDE).addParameter("index", Int::class).addParameter("element", elementType).addCode("%L.add(index, element)\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("clear").addModifiers(KModifier.OVERRIDE).addCode("%L.clear()\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("removeAt").addModifiers(KModifier.OVERRIDE).addParameter("index", Int::class).returns(elementType).addCode("return %L.removeAt(index)\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("set").addModifiers(KModifier.OVERRIDE).addParameter("index", Int::class).addParameter("element", elementType).returns(elementType).addCode("return %L.set(index, element)\n", binding.delegatePropertyName).build())
    }

    private fun addMutableMapForwardMembers(
        builder: TypeSpec.Builder,
        binding: KotlinProjectionMutableCollectionBinding,
    ) {
        val keyType = resolveValueTypeName(requireNotNull(binding.keyBinding))
        val valueType = resolveValueTypeName(requireNotNull(binding.valueBinding))
        val entryType = MUTABLE_MAP_CLASS_NAME.nestedClass("MutableEntry").parameterizedBy(keyType, valueType)
        builder.addProperty(PropertySpec.builder("size", Int::class).addModifiers(KModifier.OVERRIDE).getter(FunSpec.getterBuilder().addCode("return %T.count(%L)\n", WINRT_DICTIONARY_PROJECTION_CLASS_NAME, binding.ownerCachePropertyName).build()).build())
        builder.addProperty(PropertySpec.builder("entries", MUTABLE_SET_CLASS_NAME.parameterizedBy(entryType)).addModifiers(KModifier.OVERRIDE).getter(FunSpec.getterBuilder().addCode("return %L.entries\n", binding.delegatePropertyName).build()).build())
        builder.addProperty(PropertySpec.builder("keys", MUTABLE_SET_CLASS_NAME.parameterizedBy(keyType)).addModifiers(KModifier.OVERRIDE).getter(FunSpec.getterBuilder().addCode("return %L.keys\n", binding.delegatePropertyName).build()).build())
        builder.addProperty(PropertySpec.builder("values", MUTABLE_COLLECTION_CLASS_NAME.parameterizedBy(valueType)).addModifiers(KModifier.OVERRIDE).getter(FunSpec.getterBuilder().addCode("return %L.values\n", binding.delegatePropertyName).build()).build())
        builder.addFunction(FunSpec.builder("containsKey").addModifiers(KModifier.OVERRIDE).addParameter("key", keyType).returns(Boolean::class).addCode("return %L.containsKey(key)\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("containsValue").addModifiers(KModifier.OVERRIDE).addParameter("value", valueType).returns(Boolean::class).addCode("return %L.containsValue(value)\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("get").addModifiers(KModifier.OVERRIDE).addParameter("key", keyType).returns(valueType.copy(nullable = true)).addCode("return %L[key]\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("isEmpty").addModifiers(KModifier.OVERRIDE).returns(Boolean::class).addCode("return size == 0\n").build())
        builder.addFunction(FunSpec.builder("clear").addModifiers(KModifier.OVERRIDE).addCode("%L.clear()\n", binding.delegatePropertyName).build())
        builder.addFunction(FunSpec.builder("put").addModifiers(KModifier.OVERRIDE).addParameter("key", keyType).addParameter("value", valueType).returns(valueType.copy(nullable = true)).addCode("return %L.put(key, value)\n", binding.delegatePropertyName).build())
        builder.addFunction(
            FunSpec.builder("putAll")
                .addModifiers(KModifier.OVERRIDE)
                .addParameter("from", Map::class.asClassName().parameterizedBy(WildcardTypeName.producerOf(keyType), valueType))
                .addCode("%L.putAll(from)\n", binding.delegatePropertyName)
                .build(),
        )
        builder.addFunction(FunSpec.builder("remove").addModifiers(KModifier.OVERRIDE).addParameter("key", keyType).returns(valueType.copy(nullable = true)).addCode("return %L.remove(key)\n", binding.delegatePropertyName).build())
        builder.addFunction(
            FunSpec.builder("iterator")
                .addModifiers(KModifier.OVERRIDE)
                .returns(Iterator::class.asClassName().parameterizedBy(Map.Entry::class.asClassName().parameterizedBy(keyType, valueType)))
                .addCode("return %L.entries.iterator()\n", binding.delegatePropertyName)
                .build(),
        )
    }

    private fun mapIterableType(binding: KotlinProjectionMutableCollectionBinding): TypeName {
        val keyType = resolveValueTypeName(requireNotNull(binding.keyBinding))
        val valueType = resolveValueTypeName(requireNotNull(binding.valueBinding))
        return Iterable::class.asClassName().parameterizedBy(Map.Entry::class.asClassName().parameterizedBy(keyType, valueType))
    }

    internal val KotlinTypeProjectionPlan.usesMappedDisposableAugmentation: Boolean
        get() = requiredInterfaceAugmentationDescriptor?.mappedAugmentationMembers.orEmpty().contains("IDisposable")

    internal val KotlinTypeProjectionPlan.hasDirectMappedDisposableSuperinterface: Boolean
        get() = sequenceOf(defaultInterfaceName)
            .plus(type.implementedInterfaces.map { it.interfaceName })
            .filterNotNull()
            .map { it.substringBefore('<').removeSuffix("?") }
            .mapNotNull(::mappedTypeByAbiName)
            .any { it.descriptionName == "IClosable" }

    internal fun renderNativeProjectionCloseInvocation(closableReferenceExpression: String): CodeBlock {
        val callPlan = requireAbiCallPlan(
            bindingName = "Windows.Foundation.IClosable.Close",
            returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
            parameterBindings = emptyList(),
        )
        return requireNotNull(
            renderInlineAbiInvocation(
                invokeTargetExpression = closableReferenceExpression,
                slotExpression = CodeBlock.of("6"),
                callPlan = callPlan,
            ),
        ) { "IClosable.Close must have a complete typed WinRT call-site plan." }
    }

    private val KotlinTypeProjectionPlan.usesMappedDataErrorInfoAugmentation: Boolean
        get() = requiredInterfaceAugmentationDescriptor?.mappedAugmentationMembers.orEmpty().contains("INotifyDataErrorInfo")

    private val KotlinTypeProjectionPlan.usesMappedPropertyChangedAugmentation: Boolean
        get() = requiredInterfaceAugmentationDescriptor?.mappedAugmentationMembers.orEmpty().contains("INotifyPropertyChanged")

    private val KotlinTypeProjectionPlan.usesWindowsUiXamlNamespace: Boolean
        get() = type.qualifiedName.startsWith("Windows.UI.Xaml.")

    private val KotlinTypeProjectionPlan.dataErrorInfoClassName: ClassName
        get() = if (usesWindowsUiXamlNamespace) WUX_DATA_ERROR_INFO_CLASS_NAME else MUX_DATA_ERROR_INFO_CLASS_NAME

    private val KotlinTypeProjectionPlan.dataErrorsChangedHandlerClassName: ClassName
        get() = if (usesWindowsUiXamlNamespace) WUX_DATA_ERRORS_CHANGED_HANDLER_CLASS_NAME else MUX_DATA_ERRORS_CHANGED_HANDLER_CLASS_NAME

    private val KotlinTypeProjectionPlan.propertyChangedNotifierClassName: ClassName
        get() = if (usesWindowsUiXamlNamespace) WUX_PROPERTY_CHANGED_NOTIFIER_CLASS_NAME else MUX_PROPERTY_CHANGED_NOTIFIER_CLASS_NAME

    private val KotlinTypeProjectionPlan.propertyChangedHandlerClassName: ClassName
        get() = if (usesWindowsUiXamlNamespace) WUX_PROPERTY_CHANGED_HANDLER_CLASS_NAME else MUX_PROPERTY_CHANGED_HANDLER_CLASS_NAME

    private fun addMappedDataErrorInfoForwardMembers(
        builder: TypeSpec.Builder,
        plan: KotlinTypeProjectionPlan,
    ) {
        builder.addProperty(
            PropertySpec.builder("__dataErrorInfo", plan.dataErrorInfoClassName)
                .addModifiers(KModifier.PRIVATE)
                .delegate(
                    CodeBlock.of(
                        "lazy(%T.PUBLICATION) { %T.fromAbi(%L) }",
                        LAZY_THREAD_SAFETY_MODE_CLASS_NAME,
                        WINRT_DATA_ERROR_INFO_PROJECTION_CLASS_NAME,
                        "nativeObject",
                    ),
                )
                .build(),
        )
        builder.addProperty(
            PropertySpec.builder("hasErrors", Boolean::class)
                .addModifiers(KModifier.OVERRIDE)
                .getter(FunSpec.getterBuilder().addCode("return __dataErrorInfo.hasErrors\n").build())
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("getErrors")
                .addModifiers(KModifier.OVERRIDE)
                .addParameter("propertyName", String::class.asClassName().copy(nullable = true))
                .returns(Iterable::class.asClassName().parameterizedBy(ANY.copy(nullable = true)).copy(nullable = true))
                .addCode("return __dataErrorInfo.getErrors(propertyName)\n")
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("addErrorsChanged")
                .addModifiers(KModifier.OVERRIDE)
                .addParameter("handler", plan.dataErrorsChangedHandlerClassName)
                .addCode("__dataErrorInfo.addErrorsChanged(handler)\n")
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("removeErrorsChanged")
                .addModifiers(KModifier.OVERRIDE)
                .addParameter("handler", plan.dataErrorsChangedHandlerClassName)
                .addCode("__dataErrorInfo.removeErrorsChanged(handler)\n")
                .build(),
        )
    }

    private fun addMappedPropertyChangedForwardMembers(
        builder: TypeSpec.Builder,
        plan: KotlinTypeProjectionPlan,
    ) {
        builder.addProperty(
            PropertySpec.builder("__propertyChangedNotifier", plan.propertyChangedNotifierClassName)
                .addModifiers(KModifier.PRIVATE)
                .delegate(
                    CodeBlock.of(
                        "lazy(%T.PUBLICATION) { %T.fromAbi(%L) }",
                        LAZY_THREAD_SAFETY_MODE_CLASS_NAME,
                        WINRT_PROPERTY_CHANGED_NOTIFIER_PROJECTION_CLASS_NAME,
                        "nativeObject",
                    ),
                )
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("addPropertyChanged")
                .addModifiers(KModifier.OVERRIDE)
                .addParameter("handler", plan.propertyChangedHandlerClassName)
                .addCode("__propertyChangedNotifier.addPropertyChanged(handler)\n")
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("removePropertyChanged")
                .addModifiers(KModifier.OVERRIDE)
                .addParameter("handler", plan.propertyChangedHandlerClassName)
                .addCode("__propertyChangedNotifier.removePropertyChanged(handler)\n")
                .build(),
        )
    }

    private fun WinRTPropertyDefinition.isMappedCollectionRuntimeProperty(
        plan: KotlinTypeProjectionPlan,
        mappedCollectionMemberNames: Set<String>,
    ): Boolean {
        if (name !in mappedCollectionMemberNames) {
            return false
        }
        val getterIsMapped = !hasNativeProjectionGetterAccessor() ||
            plan.instanceMemberBindings
                .firstOrNull { it.bindingName == "${name.uppercase()}_GETTER_SLOT" }
                ?.isMappedCollectionOrIteratorBinding == true
        val setterIsMapped = !hasNativeProjectionSetterAccessor() ||
            plan.instanceMemberBindings
                .firstOrNull { it.bindingName == "${name.uppercase()}_SETTER_SLOT" }
                ?.isMappedCollectionOrIteratorBinding == true
        if (getterIsMapped && setterIsMapped) {
            return name in mappedCollectionRuntimeMethodNames(plan)
        }
        return name in mappedCollectionRuntimeMethodNames(plan) &&
            (plan.mutableCollectionBindings.isNotEmpty() || plan.readOnlyCollectionBindings.isNotEmpty())
    }

    private data class RequiredIteratorBinding(
        val elementBinding: KotlinProjectionAbiTypeBinding,
        val ownerCachePropertyName: String,
    )

    private val requiredIteratorMemberNames = setOf("Current", "HasCurrent", "MoveNext")

    private fun requiredIteratorBinding(plan: KotlinTypeProjectionPlan): RequiredIteratorBinding? {
        if (plan.type.kind != WinRTTypeKind.RuntimeClass) {
            return null
        }
        return plan.type.implementedInterfaces
            .flatMap { implemented -> collectRequiredForwardInterfaceTypes(implemented.interfaceName, plan, mutableSetOf()) }
            .firstOrNull { required ->
                mappedTypeByAbiName(required.interfaceName.substringBefore('<').removeSuffix("?"))?.descriptionName == "Iterator" &&
                    required.genericArguments.size == 1
            }
            ?.let { required ->
                    required.genericArguments.single()
                    .normalized()
                    .typeName
                    .let { typeName -> renderAbiTypeBinding(typeName, plan.typesByQualifiedName, required.type.namespace) }
                    .takeIf(KotlinProjectionAbiTypeBinding::isSupportedReadOnlyCollectionElementBinding)
                    ?.let { elementBinding ->
                        RequiredIteratorBinding(
                            elementBinding = elementBinding,
                            ownerCachePropertyName = requiredForwardOwnerCache(required.interfaceName, plan.defaultInterfaceName),
                        )
                    }
            }
    }

    private fun addRequiredIteratorForwardMembers(
        builder: TypeSpec.Builder,
        iteratorBinding: RequiredIteratorBinding,
    ) {
        val elementBinding = iteratorBinding.elementBinding
        val elementType = resolveValueTypeName(elementBinding)
        builder.addSuperinterface(Iterator::class.asClassName().parameterizedBy(elementType))
        builder.addProperty(
            PropertySpec.builder("__iteratorInitialized", Boolean::class)
                .addModifiers(KModifier.PRIVATE)
                .mutable(true)
                .initializer("false")
                .build(),
        )
        builder.addProperty(
            PropertySpec.builder("__iteratorHasCurrent", Boolean::class)
                .addModifiers(KModifier.PRIVATE)
                .mutable(true)
                .initializer("false")
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("hasNext")
                .addModifiers(KModifier.OVERRIDE)
                .returns(Boolean::class)
                .addCode("__ensureIteratorInitialized()\nreturn __iteratorHasCurrent\n")
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("next")
                .addModifiers(KModifier.OVERRIDE)
                .returns(elementType)
                .addCode(
                    """
                    __ensureIteratorInitialized()
                    if (!__iteratorHasCurrent) {
                        throw %T()
                    }
                    val __current = __iteratorCurrent()
                    __iteratorHasCurrent = __iteratorMoveNext()
                    return __current
                    """.trimIndent() + "\n",
                    NO_SUCH_ELEMENT_EXCEPTION_CLASS_NAME,
                )
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("__ensureIteratorInitialized")
                .addModifiers(KModifier.PRIVATE)
                .addCode(
                    """
                    if (__iteratorInitialized) {
                        return
                    }
                    __iteratorInitialized = true
                    __iteratorHasCurrent = __readIteratorHasCurrent()
                    """.trimIndent() + "\n",
                )
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("__iteratorCurrent")
                .addModifiers(KModifier.PRIVATE)
                .returns(elementType)
                .addCode(
                    "%L\n",
                    renderCollectionInvocation(
                        invokeTargetExpression = iteratorBinding.ownerCachePropertyName,
                        slotInterfaceQualifiedName = "Windows.Foundation.Collections.IIterator",
                        slotConstantName = "CURRENT_GETTER_SLOT",
                        returnBinding = elementBinding,
                    ),
                )
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("__readIteratorHasCurrent")
                .addModifiers(KModifier.PRIVATE)
                .returns(Boolean::class)
                .addCode(
                    "%L\n",
                    renderCollectionInvocation(
                        invokeTargetExpression = iteratorBinding.ownerCachePropertyName,
                        slotInterfaceQualifiedName = "Windows.Foundation.Collections.IIterator",
                        slotConstantName = "HASCURRENT_GETTER_SLOT",
                        returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Boolean, "Boolean"),
                    ),
                )
                .build(),
        )
        builder.addFunction(
            FunSpec.builder("__iteratorMoveNext")
                .addModifiers(KModifier.PRIVATE)
                .returns(Boolean::class)
                .addCode(
                    "%L\n",
                    renderCollectionInvocation(
                        invokeTargetExpression = iteratorBinding.ownerCachePropertyName,
                        slotInterfaceQualifiedName = "Windows.Foundation.Collections.IIterator",
                        slotConstantName = "MOVENEXT_SLOT",
                        returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Boolean, "Boolean"),
                    ),
                )
                .build(),
        )
    }

    private fun requiredInterfaceCacheBindings(plan: KotlinTypeProjectionPlan): List<KotlinProjectionInterfaceBinding> {
        if (plan.type.kind != WinRTTypeKind.RuntimeClass) {
            return emptyList()
        }
        val existingCacheNames = buildSet {
            plan.defaultInterfaceName?.let(::add)
            plan.implementedInterfaceBindings.mapTo(this) { it.qualifiedName }
        }
        return plan.type.implementedInterfaces
            .flatMap { implemented ->
                collectRequiredForwardInterfaceTypes(implemented.interfaceName, plan, mutableSetOf())
            }
            .filterNot { required ->
                val mappedType = mappedTypeByAbiName(required.interfaceName.substringBefore('<').removeSuffix("?"))
                mappedType?.descriptionName == "INotifyDataErrorInfo" ||
                    mappedType?.descriptionName == "INotifyPropertyChanged" ||
                    mappedType?.descriptionName == "IClosable" ||
                    mappedType?.abiValueKind == KotlinProjectionAbiValueKind.MappedBindableIterable ||
                    mappedType?.abiValueKind == KotlinProjectionAbiValueKind.MappedBindableVectorView ||
                    mappedType?.abiValueKind == KotlinProjectionAbiValueKind.MappedBindableVector
            }
            .filterNot { required -> required.interfaceName in existingCacheNames }
            .distinctBy { required -> required.interfaceName.substringBefore('<') }
            .map { required ->
                KotlinProjectionInterfaceBinding(
                    qualifiedName = required.interfaceName,
                    iid = required.type.iid,
                )
            }
    }

    private fun addRuntimeClassCollectionInterfaceCaches(
        builder: TypeSpec.Builder,
        plan: KotlinTypeProjectionPlan,
    ) {
        val objectReferencePlansByInterface = plan.objectReferenceSurfaceDescriptor
            ?.objectReferencePlans
            .orEmpty()
            .associateBy { it.interfaceName.substringBefore('<') }
        val defaultObjectReferencePlan = plan.defaultInterfaceName
            ?.substringBefore('<')
            ?.let(objectReferencePlansByInterface::get)
        val existingCacheNames = buildSet {
            val defaultInterfaceIsRuntimeOwnedMapped = plan.defaultInterfaceName
                ?.let(::isRuntimeOwnedMappedTypeName) == true
            if (!defaultInterfaceIsRuntimeOwnedMapped &&
                (plan.defaultInterfaceIid != null ||
                    (defaultObjectReferencePlan != null && defaultObjectReferencePlan.skippedReason == null) ||
                    isMappedCollectionInterfaceName(plan.defaultInterfaceName.orEmpty()))
            ) {
                plan.defaultInterfaceName?.let { add(requiredForwardOwnerCache(it, plan.defaultInterfaceName)) }
            }
            plan.implementedInterfaceBindings
                .filter { it.iid != null }
                .filterNot { isRuntimeOwnedMappedTypeName(it.qualifiedName) }
                .filter { binding ->
                    objectReferencePlansByInterface[binding.qualifiedName.substringBefore('<')]?.skippedReason == null
                }
                .mapTo(this) { requiredForwardOwnerCache(it.qualifiedName, plan.defaultInterfaceName) }
            requiredInterfaceCacheBindings(plan)
                .filter { it.iid != null }
                .filterNot { isRuntimeOwnedMappedTypeName(it.qualifiedName) }
                .mapTo(this) { requiredForwardOwnerCache(it.qualifiedName, plan.defaultInterfaceName) }
        }
        val collectionCacheBindings =
            (plan.mutableCollectionBindings.map(::KotlinProjectionCollectionSlotBinding) +
                plan.readOnlyCollectionBindings
                    .filterNot { readOnlyBinding ->
                        plan.mutableCollectionBindings.any { mutableBinding -> mutableBinding.covers(readOnlyBinding) }
                    }
                    .map(::KotlinProjectionCollectionSlotBinding))
                .filterNot { it.ownerCachePropertyName in existingCacheNames }
                .distinctBy { it.ownerCachePropertyName }

        val instanceMemberOwnerCacheBindings = plan.instanceMemberBindings
            .asSequence()
            .map { binding ->
                InstanceMemberOwnerCacheBinding(
                    ownerCachePropertyName = binding.ownerCachePropertyName,
                    ownerInterfaceName = binding.ownerInterfaceQualifiedName,
                    slotInterfaceName = binding.slotInterfaceQualifiedName,
                )
            }
            .filterNot { binding -> binding.ownerCachePropertyName == "nativeObject" }
            .filterNot { binding -> binding.ownerCachePropertyName in existingCacheNames }
            .filterNot { ownerBinding ->
                collectionCacheBindings.any { collectionBinding ->
                    collectionBinding.ownerCachePropertyName == ownerBinding.ownerCachePropertyName
                }
            }
            .distinctBy { binding -> binding.ownerCachePropertyName }
            .toList()

        collectionCacheBindings.forEach { binding ->
            builder.addObjectReferenceCacheProperty(
                name = binding.ownerCachePropertyName,
                type = IUNKNOWN_REFERENCE_CLASS_NAME,
                createReference = CodeBlock.builder()
                    .addStatement(
                        "Metadata.acquireInterface(nativeObject, %L)",
                        runtimeClassInterfaceIdCode(binding.slotInterfaceInstanceName, plan),
                    )
                    .build(),
            )
        }
        instanceMemberOwnerCacheBindings.forEach { binding ->
            val acquisitionTarget =
                if (plan.composableFactoryBindings.isNotEmpty() && plan.isOverridableRuntimeClassInterface(binding.slotInterfaceName)) {
                    CodeBlock.of("winRTComposableObjectReference?.inner ?: nativeObject")
                } else {
                    CodeBlock.of("nativeObject")
                }
            builder.addObjectReferenceCacheProperty(
                name = binding.ownerCachePropertyName,
                type = IUNKNOWN_REFERENCE_CLASS_NAME,
                createReference = CodeBlock.builder()
                    .addStatement(
                        "Metadata.acquireInterface(%L, %L)",
                        acquisitionTarget,
                        runtimeClassInterfaceIdCode(binding.ownerInterfaceName, plan),
                    )
                    .build(),
            )
        }
    }

    private data class InstanceMemberOwnerCacheBinding(
        val ownerCachePropertyName: String,
        val ownerInterfaceName: String,
        val slotInterfaceName: String,
    )

    internal fun renderAttributeClassShell(plan: KotlinTypeProjectionPlan): TypeSpec =
        TypeSpec.annotationBuilder(plan.type.name)
            .apply {
                addModifiers(renderVisibility(plan.visibility))
                addWinRTMetadataIdentity(plan.type)
                val constructorParameters = attributeConstructorParameters(plan)
                if (constructorParameters.isNotEmpty()) {
                    primaryConstructor(
                        FunSpec.constructorBuilder()
                            .addParameters(constructorParameters)
                            .build(),
                    )
                    constructorParameters.forEach { parameter ->
                        addProperty(
                            PropertySpec.builder(parameter.name, parameter.type)
                                .initializer(parameter.name)
                                .build(),
                        )
                    }
                }
                addKdoc("attribute WinRT class shell\n")
            }
            .build()

    private fun attributeConstructorParameters(plan: KotlinTypeProjectionPlan): List<ParameterSpec> {
        val primaryCtorParameters = plan.type.methods
            .filter { method -> method.name == ".ctor" && method.isRuntimeSpecialName }
            .maxWithOrNull(compareBy<WinRTMethodDefinition>({ it.parameters.size }, { -(it.methodRowId ?: Int.MAX_VALUE) }))
            ?.parameters
            .orEmpty()
            .mapNotNull { parameter ->
                attributeParameterSpec(parameter.name, parameter.typeName, hasDefault = false)
            }
        val requiredNames = primaryCtorParameters.mapTo(linkedSetOf()) { it.name }
        val optionalFieldParameters = plan.type.fields
            .filterNot { field -> field.isStatic || field.isLiteral || field.name in requiredNames }
            .mapNotNull { field -> attributeParameterSpec(field.name, field.typeName, hasDefault = true) }
        val optionalPropertyParameters = plan.type.properties
            .filterNot { property -> property.isStatic || property.name in requiredNames }
            .mapNotNull { property -> attributeParameterSpec(property.name, property.typeName, hasDefault = true) }
        return primaryCtorParameters + optionalFieldParameters + optionalPropertyParameters
    }

    private fun attributeParameterSpec(
        name: String,
        typeName: String,
        hasDefault: Boolean,
    ): ParameterSpec? {
        val annotationTypeName = attributeParameterTypeName(typeName) ?: return null
        return ParameterSpec.builder(name, annotationTypeName)
            .apply {
                if (hasDefault) {
                    defaultValue(attributeParameterDefaultValue(typeName) ?: return null)
                }
            }
            .build()
    }

    private fun attributeParameterTypeName(typeName: String): TypeName? {
        val trimmed = typeName.trim()
        if (trimmed.startsWith("Array<") && trimmed.endsWith(">")) {
            val elementType = attributeParameterTypeName(trimmed.substringAfter('<').substringBeforeLast('>')) ?: return null
            return Array::class.asClassName().parameterizedBy(elementType)
        }
        winRTFundamentalTypeForName(trimmed)?.let { fundamentalType ->
            return fundamentalType.toAttributeParameterTypeName()
        }
        return if (isWinRTTypeTypeName(trimmed)) KCLASS_STAR_TYPE_NAME else Long::class.asClassName()
    }

    private fun attributeParameterDefaultValue(typeName: String): CodeBlock? {
        val trimmed = typeName.trim()
        if (trimmed.startsWith("Array<") && trimmed.endsWith(">")) {
            return CodeBlock.of("[]")
        }
        winRTFundamentalTypeForName(trimmed)?.let { fundamentalType ->
            return fundamentalType.toAttributeParameterDefaultValue()
        }
        return if (isWinRTTypeTypeName(trimmed)) CodeBlock.of("Any::class") else CodeBlock.of("0L")
    }

    internal fun renderStaticClassShell(plan: KotlinTypeProjectionPlan): TypeSpec =
        TypeSpec.classBuilder(plan.type.name)
            .apply {
                applyCommonTypeShape(this, plan)
                addAnnotation(
                    AnnotationSpec.builder(Suppress::class)
                        .addMember("%S", "ClassName")
                        .build(),
                )
                addKdoc("static WinRT class shell\n")
                val staticMethods = plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedStaticMethod)
                val staticProperties = plan.type.properties.filter { it.isStatic }
                val staticEvents = plan.type.events.filter { it.isStatic }
                if (staticMethods.isNotEmpty() || staticProperties.isNotEmpty() || staticEvents.isNotEmpty() ||
                    KotlinProjectionCompanionKind.Metadata in plan.companionKinds) {
                    addType(buildMetadataCompanionShell(plan, staticMethods, staticProperties, staticEvents))
                }
                appendCompanionShells(this, plan, excludeKinds = setOf(KotlinProjectionCompanionKind.Metadata))
            }
            .build()

    internal fun renderEnumShell(plan: KotlinTypeProjectionPlan): TypeSpec =
        if (plan.type.customAttributes.any { it.typeName == "System.FlagsAttribute" }) {
            renderFlagsEnumShell(plan)
        } else {
            renderOpenEnumShell(plan)
        }

    private fun renderOpenEnumShell(plan: KotlinTypeProjectionPlan): TypeSpec {
        val underlyingType = plan.type.enumUnderlyingType
        if (plan.type.kind != WinRTTypeKind.Enum || underlyingType == null) {
            return TypeSpec.classBuilder(plan.type.name)
                .apply {
                    applyCommonTypeShape(this, plan)
                    if (KotlinProjectionSpecializationKind.ApiContract in plan.specializationKinds) {
                        addKdoc("api contract WinRT declaration shell\n")
                    }
                }
                .build()
        }
        val enumTypeName = resolveTypeName(plan.type.qualifiedName)
        val abiTypeName = resolveIntegralTypeName(underlyingType)
        return TypeSpec.classBuilder(plan.type.name)
            .addAnnotation(JVM_INLINE_CLASS_NAME)
            .addModifiers(KModifier.VALUE)
            .apply {
                enumAbiValueInterface(underlyingType)?.let { addSuperinterface(it) }
            }
            .primaryConstructor(
                FunSpec.constructorBuilder()
                    .addParameter("abiValue", abiTypeName)
                    .build(),
            )
            .addProperty(
                PropertySpec.builder("abiValue", abiTypeName)
                    .apply {
                        if (enumAbiValueInterface(underlyingType) != null) {
                            addModifiers(KModifier.OVERRIDE)
                        }
                    }
                    .initializer("abiValue")
                    .build(),
            )
            .apply {
                applyCommonTypeShape(this, plan)
                if (KotlinProjectionSpecializationKind.ApiContract in plan.specializationKinds) {
                    addKdoc("api contract WinRT declaration shell\n")
                }
                addFunction(renderEnumToString(plan, underlyingType, flags = false))
                addType(
                    TypeSpec.companionObjectBuilder("Metadata")
                        .apply {
                            addProperty(
                                PropertySpec.builder("TYPE_NAME", String::class)
                                    .addModifiers(KModifier.CONST)
                                    .initializer("%S", plan.type.qualifiedName)
                                    .build(),
                            )
                            plan.type.enumMembers.forEach { member ->
                                addProperty(
                                    PropertySpec.builder(enumConstantName(member.name), enumTypeName)
                                        .addAnnotation(
                                            AnnotationSpec.builder(WINRT_ENUM_CONSTANT_CLASS_NAME)
                                                .useSiteTarget(AnnotationSpec.UseSiteTarget.GET)
                                                .addMember("valueBits = %LL", member.valueBits.toLong())
                                                .build(),
                                        )
                                        .initializer("%T(%L)", enumTypeName, integralLiteral(member.valueBits, underlyingType))
                                        .build(),
                                )
                            }
                        }
                        .addInitializerBlock(renderEnumRegistration(plan, underlyingType))
                        .addFunction(
                            FunSpec.builder("fromAbi")
                                .addParameter("abiValue", abiTypeName)
                                .returns(enumTypeName)
                                .addCode("return %T(abiValue)\n", enumTypeName)
                                .build(),
                        )
                        .addFunction(
                            FunSpec.builder("toAbi")
                                .addParameter("value", enumTypeName)
                                .returns(abiTypeName)
                                .addCode("return value.abiValue\n")
                                .build(),
                        )
                        .build(),
                )
            }
            .build()
    }

    private fun renderFlagsEnumShell(plan: KotlinTypeProjectionPlan): TypeSpec =
        TypeSpec.classBuilder(plan.type.name)
            .addAnnotation(JVM_INLINE_CLASS_NAME)
            .addModifiers(KModifier.VALUE)
            .addSuperinterface(WinRTUInt32EnumValue::class.asClassName())
            .primaryConstructor(
                FunSpec.constructorBuilder()
                    .addParameter("abiValue", KOTLIN_UINT_CLASS_NAME)
                    .build(),
            )
            .addProperty(
                PropertySpec.builder("abiValue", KOTLIN_UINT_CLASS_NAME)
                    .addModifiers(KModifier.OVERRIDE)
                    .initializer("abiValue")
                    .build(),
            )
            .apply {
                applyCommonTypeShape(this, plan)
                addFunction(renderEnumToString(plan, WinRTIntegralType.UInt32, flags = true))
                addFunction(
                    FunSpec.builder("contains")
                        .addModifiers(KModifier.OPERATOR)
                        .addParameter("flag", resolveTypeName(plan.type.qualifiedName))
                        .returns(Boolean::class)
                        .addStatement("val masked = abiValue and flag.abiValue")
                        .addStatement("return masked == flag.abiValue")
                        .build(),
                )
                addFunction(
                    FunSpec.builder("hasFlag")
                        .addParameter("flag", resolveTypeName(plan.type.qualifiedName))
                        .returns(Boolean::class)
                        .addCode("return (flag in this)\n")
                        .build(),
                )
                addFunction(
                    FunSpec.builder("or")
                        .addModifiers(KModifier.INFIX)
                        .addParameter("other", resolveTypeName(plan.type.qualifiedName))
                        .returns(resolveTypeName(plan.type.qualifiedName))
                        .addCode("return %T(abiValue or other.abiValue)\n", resolveTypeName(plan.type.qualifiedName))
                        .build(),
                )
                addFunction(
                    FunSpec.builder("and")
                        .addModifiers(KModifier.INFIX)
                        .addParameter("other", resolveTypeName(plan.type.qualifiedName))
                        .returns(resolveTypeName(plan.type.qualifiedName))
                        .addCode("return %T(abiValue and other.abiValue)\n", resolveTypeName(plan.type.qualifiedName))
                        .build(),
                )
                addType(
                    TypeSpec.companionObjectBuilder("Metadata")
                        .apply {
                            addProperty(
                                PropertySpec.builder("TYPE_NAME", String::class)
                                    .addModifiers(KModifier.CONST)
                                    .initializer("%S", plan.type.qualifiedName)
                                    .build(),
                            )
                            plan.type.enumMembers.forEach { member ->
                                addProperty(
                                    PropertySpec.builder(enumConstantName(member.name), resolveTypeName(plan.type.qualifiedName))
                                        .addAnnotation(
                                            AnnotationSpec.builder(WINRT_ENUM_CONSTANT_CLASS_NAME)
                                                .useSiteTarget(AnnotationSpec.UseSiteTarget.GET)
                                                .addMember("valueBits = %LL", member.valueBits.toLong())
                                                .build(),
                                        )
                                        .initializer("%T(%L)", resolveTypeName(plan.type.qualifiedName), integralLiteral(member.valueBits, WinRTIntegralType.UInt32))
                                        .build(),
                                )
                            }
                        }
                        .addInitializerBlock(renderEnumRegistration(plan, WinRTIntegralType.UInt32))
                        .addFunction(
                            FunSpec.builder("fromAbi")
                                .addParameter("abiValue", KOTLIN_UINT_CLASS_NAME)
                                .returns(resolveTypeName(plan.type.qualifiedName))
                                .addCode("return %T(abiValue)\n", resolveTypeName(plan.type.qualifiedName))
                                .build(),
                        )
                        .addFunction(
                            FunSpec.builder("toAbi")
                                .addParameter("flags", resolveTypeName(plan.type.qualifiedName))
                                .returns(KOTLIN_UINT_CLASS_NAME)
                                .addCode("return flags.abiValue\n")
                                .build(),
                        )
                        .build(),
                )
            }
            .build()

    /** CsWinRT write_enum emits CLR enums, whose text is the declared name or numeric value. */
    private fun renderEnumToString(plan: KotlinTypeProjectionPlan, underlying: WinRTIntegralType, flags: Boolean): FunSpec {
        val members = plan.type.enumMembers.distinctBy { it.valueBits }
        val body = CodeBlock.builder().beginControlFlow("when (abiValue)")
        members.forEach { member -> body.addStatement("%L -> return %S", integralLiteral(member.valueBits, underlying), member.name) }
        body.endControlFlow()
        if (flags) {
            body.addStatement("var remaining = abiValue")
            body.addStatement("val names = mutableListOf<String>()")
            members.filter { it.valueBits != 0UL }.sortedByDescending { it.valueBits }.forEach { member ->
                val literal = integralLiteral(member.valueBits, underlying)
                body.beginControlFlow("if ((remaining and %L) == %L)", literal, literal)
                    .addStatement("names.add(%S)", member.name)
                    .addStatement("remaining = remaining and %L.inv()", literal).endControlFlow()
            }
            body.addStatement("if (remaining == 0u && names.isNotEmpty()) return names.asReversed().joinToString(%S)", ", ")
        }
        body.addStatement("return abiValue.toString()")
        return FunSpec.builder("toString").addModifiers(KModifier.OVERRIDE).returns(String::class).addCode(body.build()).build()
    }

    private fun renderEnumRegistration(
        plan: KotlinTypeProjectionPlan,
        underlyingType: WinRTIntegralType,
    ): CodeBlock {
        val enumType = resolveTypeName(plan.type.qualifiedName)
        val enumEntries = if (plan.type.enumMembers.isEmpty()) {
            CodeBlock.of("emptyArray<%T>()", enumType)
        } else {
            CodeBlock.builder()
                .add("arrayOf(")
                .apply {
                    plan.type.enumMembers.forEachIndexed { index, member ->
                        if (index > 0) add(", ")
                        add("%L", enumConstantName(member.name))
                    }
                }
                .add(")")
                .build()
        }
        val registrationFunction = when (underlyingType) {
            WinRTIntegralType.Int32 -> "registerInt32EnumType"
            WinRTIntegralType.UInt32 -> "registerUInt32EnumType"
            else -> "registerEnumType"
        }
        return CodeBlock.builder()
            .add("%T.%L(\n", PROJECTIONS_CLASS_NAME, registrationFunction)
            .indent()
            .add("type = %T::class,\n", enumType)
            .add("projectedTypeName = %S,\n", plan.type.qualifiedName)
            .add(
                "signature = %S,\n",
                "enum(${plan.type.qualifiedName};${underlyingType.guidSignatureFragment()})",
            )
            .apply {
                if (enumAbiValueInterface(underlyingType) == null) {
                    add("abiValue = { value -> value.abiValue.toInt() },\n")
                }
            }
            .add("enumEntries = %L,\n", enumEntries)
            .unindent()
            .add(")\n")
            .build()
    }

    private fun enumAbiValueInterface(underlyingType: WinRTIntegralType): TypeName? =
        when (underlyingType) {
            WinRTIntegralType.Int32 -> WinRTInt32EnumValue::class.asClassName()
            WinRTIntegralType.UInt32 -> WinRTUInt32EnumValue::class.asClassName()
            else -> null
        }

    internal fun renderStruct(plan: KotlinTypeProjectionPlan): TypeSpec {
        val fields = plan.type.fields.filterNot { it.isStatic || it.isLiteral }
        // CsWinRT code_writers.h: write_struct compares fields and XORs their hashes.
        // Keep wrapped operators inside an expression, including KotlinPoet line breaks.
        val equality = CodeBlock.builder().add("return (other is %T", resolveTypeName(plan.type.qualifiedName))
        val hash = CodeBlock.builder().add("return (")
        fields.forEachIndexed { index, field ->
            val name = field.name.replaceFirstChar(Char::lowercase)
            equality.add(" && this.%N == other.%N", name, name)
            if (index > 0) hash.add(" xor ")
            // Kotlin floating hashes distinguish signed zero; primitive == does not.
            val zero = when (winRTFundamentalTypeForName(field.typeName)) {
                WinRTFundamentalType.Float -> "0f"
                WinRTFundamentalType.Double -> "0.0"
                else -> null
            }
            if (zero == null) {
                hash.add("this.%N.hashCode()", name)
            } else {
                hash.add("(if (this.%N == %L) 0 else this.%N.hashCode())", name, zero, name)
            }
        }
        if (fields.isEmpty()) hash.add("0")
        equality.add(")\n")
        hash.add(")\n")
        return TypeSpec.classBuilder(plan.type.name)
            .primaryConstructor(
                FunSpec.constructorBuilder()
                    .addParameters(
                        fields.map { field ->
                            ParameterSpec.builder(field.name.replaceFirstChar(Char::lowercase), resolveStructFieldTypeName(plan, field.typeName)).build()
                        },
                    )
                    .build(),
            )
            .apply { applyCommonTypeShape(this, plan, addModifiers = false) }
            .apply {
                fields.forEach { field ->
                    addProperty(
                        PropertySpec.builder(field.name.replaceFirstChar(Char::lowercase), resolveStructFieldTypeName(plan, field.typeName))
                            .initializer(field.name.replaceFirstChar(Char::lowercase))
                            .build(),
                    )
                }
                addFunction(
                    FunSpec.builder("equals")
                        .addModifiers(KModifier.OVERRIDE)
                        .addParameter("other", ANY.copy(nullable = true))
                        .returns(Boolean::class)
                        .addCode(equality.build())
                        .build(),
                )
                addFunction(
                    FunSpec.builder("hashCode")
                        .addModifiers(KModifier.OVERRIDE)
                        .returns(Int::class)
                        .addCode(hash.build())
                        .build(),
                )
                renderStructMetadataCompanion(plan)?.let { companion ->
                    addType(companion)
                }
            }
            .build()
    }

    internal fun renderStructMetadataCompanion(plan: KotlinTypeProjectionPlan): TypeSpec? {
        val fields = plan.type.fields.filterNot { it.isStatic || it.isLiteral }
        val fieldSpecs = fields.map { field ->
            nativeStructFieldSpec(field, plan.type.namespace, plan.typesByQualifiedName) ?: return null
        }
        val structTypeName = resolveTypeName(plan.type.qualifiedName)
        val size = plan.type.abiSize?.takeIf { it > 0 }
        val alignment = plan.type.abiAlignment?.takeIf { it > 0 }
        val fieldLayout = plan.type.structFieldLayout(fields)
        val resolved = fieldLayout != StructFieldLayout.Adapter
        val cleanup = fields.mapIndexedNotNull { index, field ->
            nativeStructFieldDisposeAbiCode(field, nativeStructFieldSlice(index, field, "source", resolved), plan.type.namespace, plan.typesByQualifiedName)
        }
        // A concrete caller can eliminate the projected value across a fixed, ownership-free codec.
        val codecModifiers = if (resolved && plan.type.isBlittable && cleanup.isEmpty()) listOf(KModifier.INLINE) else emptyList()
        val layout = if (resolved) {
            CodeBlock.builder().add("%T.fromMetadata(%L, %L", NATIVE_STRUCT_LAYOUT_CLASS_NAME, size, alignment)
                .apply {
                    fields.forEach { field ->
                        add(", %T(%S, %L, %L)", ClassName(NATIVE_STRUCT_LAYOUT_CLASS_NAME.packageName, "NativeStructField"),
                            field.name.replaceFirstChar(Char::lowercase), field.offset, field.abiSize)
                    }
                }
                .add(")").build()
        } else {
            CodeBlock.builder().add("%T.sequential(", NATIVE_STRUCT_LAYOUT_CLASS_NAME).apply {
                fieldSpecs.forEachIndexed { index, spec ->
                    if (index > 0) add(", ")
                    add("%L", spec)
                }
            }.add(")").build()
        }
        return TypeSpec.companionObjectBuilder("Metadata")
            .apply {
                if (size != null && alignment != null) {
                    addAnnotation(
                        KotlinProjectionAbiTypeMetadata(
                            abiTypeName = projectionClassName(plan.type.qualifiedName).canonicalName,
                            kind = KotlinProjectionAbiTypeKind.STRUCT,
                            carrier = size.win64StructArgumentCarrier().generatedCarrier(),
                            size = size,
                            alignment = alignment,
                        ).annotationSpec(),
                    )
                }
            }
            .addSuperinterface(NATIVE_STRUCT_ADAPTER_CLASS_NAME.parameterizedBy(structTypeName))
            .addProperty(
                PropertySpec.builder("layout", NATIVE_STRUCT_LAYOUT_CLASS_NAME)
                    .addModifiers(KModifier.OVERRIDE)
                    .initializer(layout)
                    .build(),
            )
            .addInitializerBlock(
                CodeBlock.builder()
                    .addStatement(
                        "%T.%L(%T::class, %S, %S, this, emptyArray<%T>()::class)",
                        WINRT_VALUE_BOXING_REGISTRATION_CLASS_NAME,
                        if (fieldLayout == StructFieldLayout.PackedWord) "registerPackedStruct" else "registerStruct",
                        resolveTypeName(plan.type.qualifiedName),
                        plan.type.qualifiedName,
                        nativeStructGuidSignature(plan) ?: error("Struct ${plan.type.qualifiedName} is missing a WinRT GUID signature."),
                        resolveTypeName(plan.type.qualifiedName),
                    )
                    .build(),
            )
            .addFunction(
                FunSpec.builder("read")
                    .addModifiers(KModifier.OVERRIDE)
                    .addModifiers(codecModifiers)
                    .addParameter("source", RAW_ADDRESS_CLASS_NAME)
                    .returns(structTypeName)
                    .addCode(nativeStructReadCode(plan, fields, resolved))
                    .build(),
            )
            .addFunction(
                FunSpec.builder("write")
                    .addModifiers(KModifier.OVERRIDE)
                    .addModifiers(codecModifiers)
                    .addParameter("value", structTypeName)
                    .addParameter("destination", RAW_ADDRESS_CLASS_NAME)
                    .addCode(nativeStructWriteCode(plan, fields, resolved, cleanup.isNotEmpty()))
                    .build(),
            )
            .addFunction(
                FunSpec.builder("fromAbi")
                    .addModifiers(codecModifiers)
                    .addParameter("source", RAW_ADDRESS_CLASS_NAME)
                    .returns(structTypeName)
                    .addCode("return read(source)\n")
                    .build(),
            )
            .addFunction(
                FunSpec.builder("copyTo")
                    .addModifiers(codecModifiers)
                    .addParameter("value", structTypeName)
                    .addParameter("destination", RAW_ADDRESS_CLASS_NAME)
                    .addCode("write(value, destination)\n")
                    .build(),
            )
            .addFunction(
                FunSpec.builder("disposeAbi")
                    .addModifiers(KModifier.OVERRIDE)
                    .addParameter("source", RAW_ADDRESS_CLASS_NAME)
                    .apply { cleanup.forEach { addStatement("%L", it) } }
                    .build(),
            )
            .build()
    }

    private fun nativeStructReadCode(plan: KotlinTypeProjectionPlan, fields: List<WinRTFieldDefinition>, resolved: Boolean): CodeBlock =
        CodeBlock.builder()
            .add("return %T(\n", resolveTypeName(plan.type.qualifiedName))
            .indent()
            .apply {
                fields.forEachIndexed { index, field ->
                    add("%L = %L,\n", field.name.replaceFirstChar(Char::lowercase), nativeStructFieldReadCode(field, nativeStructFieldSlice(index, field, "source", resolved), plan.type.namespace, plan.typesByQualifiedName))
                }
            }
            .unindent()
            .add(")\n")
            .build()

    private fun nativeStructWriteCode(plan: KotlinTypeProjectionPlan, fields: List<WinRTFieldDefinition>, resolved: Boolean, ownsFields: Boolean): CodeBlock =
        CodeBlock.builder()
            .apply {
                // CsWinRT struct CreateMarshaler rolls back fields acquired before a later failure.
                if (ownsFields) {
                    addStatement("%T.zeroBytes(destination, layout.sizeBytes)", PLATFORM_ABI_CLASS_NAME)
                    beginControlFlow("try")
                }
                fields.forEachIndexed { index, field ->
                    add("%L\n", nativeStructFieldWriteCode(field, "value", nativeStructFieldSlice(index, field, "destination", resolved), plan.type.namespace, plan.typesByQualifiedName))
                }
                if (ownsFields) {
                    nextControlFlow("catch (failure: Throwable)")
                    beginControlFlow("try")
                    addStatement("disposeAbi(destination)")
                    nextControlFlow("catch (cleanup: Throwable)")
                    addStatement("failure.addSuppressed(cleanup)")
                    nextControlFlow("finally")
                    addStatement("%T.zeroBytes(destination, layout.sizeBytes)", PLATFORM_ABI_CLASS_NAME)
                    endControlFlow()
                    addStatement("throw failure")
                    endControlFlow()
                }
            }
            .build()

    private fun nativeStructFieldSlice(index: Int, field: WinRTFieldDefinition, base: String, resolved: Boolean): CodeBlock =
        if (resolved) {
            CodeBlock.of("%T.slice(%L, %L, %L)", PLATFORM_ABI_CLASS_NAME, base, field.offset, field.abiSize)
        } else {
            CodeBlock.of("layout.slice(%L, %L)", base, index)
        }

    private fun enumConstantName(name: String): String =
        if (name == "Metadata") "MetadataValue" else name

    internal fun nativeStructGuidSignature(plan: KotlinTypeProjectionPlan): String? {
        val helpers = guidSignatureHelpers ?: run {
            if (cachedGuidSignatureTypes !== plan.typesByQualifiedName) {
                cachedGuidSignatureHelpers = WinRTMetadataModel(
                    namespaces = plan.typesByQualifiedName.values
                        .groupBy { it.namespace }
                        .map { (namespace, types) -> WinRTNamespace(namespace, types) },
                ).semanticHelpers()
                cachedGuidSignatureTypes = plan.typesByQualifiedName
            }
            checkNotNull(cachedGuidSignatureHelpers)
        }
        return helpers.guidSignatureDescriptor(plan.type).signatureFragment.takeIf { it.isNotEmpty() }
    }

    internal fun nativeStructFieldSpec(
        field: WinRTFieldDefinition,
        currentNamespace: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): CodeBlock? {
        val scalarKind = nativeStructScalarKind(field.typeName)
        if (scalarKind != null) {
            return CodeBlock.of("%T(%S, %T.%L)", NATIVE_SCALAR_FIELD_SPEC_CLASS_NAME, field.name.replaceFirstChar(Char::lowercase), NATIVE_STRUCT_SCALAR_KIND_CLASS_NAME, scalarKind)
        }
        if (nativeStructReferenceFieldKind(field.typeName, currentNamespace, typesByQualifiedName) != null) {
            return CodeBlock.of("%T(%S, %T.ADDRESS)", NATIVE_SCALAR_FIELD_SPEC_CLASS_NAME, field.name.replaceFirstChar(Char::lowercase), NATIVE_STRUCT_SCALAR_KIND_CLASS_NAME)
        }
        nativeStructCustomAbiFieldScalarKind(field.typeName)?.let { scalarKind ->
            return CodeBlock.of("%T(%S, %T.%L)", NATIVE_SCALAR_FIELD_SPEC_CLASS_NAME, field.name.replaceFirstChar(Char::lowercase), NATIVE_STRUCT_SCALAR_KIND_CLASS_NAME, scalarKind)
        }
        val enumQualifiedName = field.typeName.substringBefore('<').removeSuffix("?").let { rawTypeName ->
            when {
                typesByQualifiedName[rawTypeName]?.kind == WinRTTypeKind.Enum -> rawTypeName
                currentNamespace.isNotBlank() && typesByQualifiedName["$currentNamespace.$rawTypeName"]?.kind == WinRTTypeKind.Enum -> "$currentNamespace.$rawTypeName"
                else -> typesByQualifiedName.keys.firstOrNull { it.endsWith(".$rawTypeName") && typesByQualifiedName[it]?.kind == WinRTTypeKind.Enum }
            }
        }
        if (enumQualifiedName != null) {
            val underlyingType = typesByQualifiedName[enumQualifiedName]?.enumUnderlyingType ?: return null
            return CodeBlock.of(
                "%T(%S, %T.%L)",
                NATIVE_SCALAR_FIELD_SPEC_CLASS_NAME,
                field.name.replaceFirstChar(Char::lowercase),
                NATIVE_STRUCT_SCALAR_KIND_CLASS_NAME,
                underlyingType.toNativeStructScalarKindName(),
            )
        }
        val fieldQualifiedName = nativeNestedStructFieldTypeName(field.typeName, currentNamespace, typesByQualifiedName) ?: return null
        val fieldType = runCatching { resolveTypeName(fieldQualifiedName) as? ClassName }.getOrNull() ?: return null
        return CodeBlock.of("%T(%S, %T.Metadata.layout)", NATIVE_NESTED_STRUCT_FIELD_SPEC_CLASS_NAME, field.name.replaceFirstChar(Char::lowercase), fieldType)
    }

    private fun nativeStructReferenceFieldKind(
        typeName: String,
        currentNamespace: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): NativeStructReferenceFieldKind? {
        val rawTypeName = typeName.substringBefore('<').removeSuffix("?")
        if (isWinRTObjectTypeName(rawTypeName)) {
            return NativeStructReferenceFieldKind.InspectableReference
        }
        if (winRTFundamentalTypeForName(rawTypeName) == WinRTFundamentalType.String) {
            return NativeStructReferenceFieldKind.String
        }
        return when (rawTypeName) {
            IINSPECTABLE_REFERENCE_CLASS_NAME.simpleName,
            "io.github.composefluent.winrt.runtime.IInspectableReference" -> NativeStructReferenceFieldKind.InspectableReference
            IUNKNOWN_REFERENCE_CLASS_NAME.simpleName,
            "io.github.composefluent.winrt.runtime.IUnknownReference" -> NativeStructReferenceFieldKind.UnknownReference
            else -> {
                val qualifiedName = when {
                    typesByQualifiedName.containsKey(rawTypeName) -> rawTypeName
                    currentNamespace.isNotBlank() && typesByQualifiedName.containsKey("$currentNamespace.$rawTypeName") -> "$currentNamespace.$rawTypeName"
                    else -> typesByQualifiedName.keys.firstOrNull { it.endsWith(".$rawTypeName") }
                } ?: return null
                when (typesByQualifiedName[qualifiedName]?.kind) {
                    WinRTTypeKind.Interface -> NativeStructReferenceFieldKind.ProjectedInterface
                    WinRTTypeKind.RuntimeClass -> NativeStructReferenceFieldKind.ProjectedRuntimeClass
                    else -> null
                }
            }
        }
    }

    internal fun nativeStructScalarKind(typeName: String): String? {
        if (isWinRTGuidTypeName(typeName)) {
            return "GUID"
        }
        return winRTFundamentalTypeForName(typeName)?.toNativeStructScalarKindName()
    }

    private fun WinRTIntegralType.toNativeStructScalarKindName(): String =
        when (this) {
            WinRTIntegralType.Int8,
            WinRTIntegralType.UInt8 -> "INT8"
            WinRTIntegralType.Int16,
            WinRTIntegralType.UInt16 -> "INT16"
            WinRTIntegralType.Int32,
            WinRTIntegralType.UInt32 -> "INT32"
            WinRTIntegralType.Int64,
            WinRTIntegralType.UInt64 -> "INT64"
        }

    private fun WinRTIntegralType.guidSignatureFragment(): String =
        when (this) {
            WinRTIntegralType.Int8 -> "i1"
            WinRTIntegralType.UInt8 -> "u1"
            WinRTIntegralType.Int16 -> "i2"
            WinRTIntegralType.UInt16 -> "u2"
            WinRTIntegralType.Int32 -> "i4"
            WinRTIntegralType.UInt32 -> "u4"
            WinRTIntegralType.Int64 -> "i8"
            WinRTIntegralType.UInt64 -> "u8"
        }

    internal fun nativeNestedStructFieldTypeName(
        typeName: String,
        currentNamespace: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): String? {
        val rawTypeName = typeName.substringBefore('<').removeSuffix("?")
        val mappedType = mappedTypeByAbiName(rawTypeName)
        if (mappedType != null && mappedType.abiValueKind != KotlinProjectionAbiValueKind.Struct) {
            return null
        }
        val qualifiedName = when {
            typesByQualifiedName.containsKey(rawTypeName) -> rawTypeName
            currentNamespace.isNotBlank() && typesByQualifiedName.containsKey("$currentNamespace.$rawTypeName") -> "$currentNamespace.$rawTypeName"
            else -> typesByQualifiedName.keys.firstOrNull { it.endsWith(".$rawTypeName") }
        } ?: return mappedType?.abiQualifiedName
        return qualifiedName.takeIf { typesByQualifiedName[it]?.kind == WinRTTypeKind.Struct }
    }

    internal fun nativeStructFieldReadCode(
        field: WinRTFieldDefinition,
        slice: CodeBlock,
        currentNamespace: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): CodeBlock {
        if (isWinRTGuidTypeName(field.typeName)) {
            return CodeBlock.of("%T.readGuid(%L)", PLATFORM_ABI_CLASS_NAME, slice)
        }
        winRTFundamentalTypeForName(field.typeName)?.toNativeStructFieldReadCode(slice)?.let { readCode ->
            return readCode
        }
        customStructAbiForNativeField(field.typeName)?.let { customAbi ->
            return CodeBlock.of("%T.%L(%L)", customAbi.helperTypeName, customAbi.fromAbiFunctionName, slice)
        }
        renderAbiTypeBinding(field.typeName, typesByQualifiedName, currentNamespace)
            .takeIf { it.kind == KotlinProjectionAbiValueKind.Reference }
            ?.let { binding ->
                referenceReadbackExpression(binding, WINRT_REFERENCE_PROJECTION_CLASS_NAME, CodeBlock.of("%L", slice).toString())?.let { return it }
            }
        return nativeStructReferenceFieldReadCode(field, slice, currentNamespace, typesByQualifiedName)
            ?: nativeStructEnumFieldReadCode(field, slice, currentNamespace, typesByQualifiedName)
            ?: CodeBlock.of("%T.Metadata.fromAbi(%L)", resolveTypeName(field.typeName), slice)
    }

    internal fun nativeStructFieldWriteCode(
        field: WinRTFieldDefinition,
        valueName: String,
        slice: CodeBlock,
        currentNamespace: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): CodeBlock {
        val fieldName = field.name.replaceFirstChar(Char::lowercase)
        val value = CodeBlock.of("%L.%L", valueName, fieldName)
        if (isWinRTGuidTypeName(field.typeName)) {
            return CodeBlock.of("%T.writeGuid(%L, %L)", PLATFORM_ABI_CLASS_NAME, slice, value)
        }
        winRTFundamentalTypeForName(field.typeName)?.toNativeStructFieldWriteCode(slice, value)?.let { writeCode ->
            return writeCode
        }
        customStructAbiForNativeField(field.typeName)?.let { customAbi ->
            return CodeBlock.of("%T.%L(%L, %L)", customAbi.helperTypeName, customAbi.copyToFunctionName, value, slice)
        }
        renderAbiTypeBinding(field.typeName, typesByQualifiedName, currentNamespace)
            .takeIf { it.kind == KotlinProjectionAbiValueKind.Reference }
            ?.let { binding ->
                referenceInterfaceIdCode(binding)?.let { interfaceId ->
                    return CodeBlock.of(
                        "%T.writePointer(%L, %T.fromManaged(%L, %L))",
                        PLATFORM_ABI_CLASS_NAME,
                        slice,
                        WINRT_REFERENCE_PROJECTION_CLASS_NAME,
                        value,
                        interfaceId,
                    )
                }
            }
        return nativeStructReferenceFieldWriteCode(field, valueName, slice, currentNamespace, typesByQualifiedName)
            ?: nativeStructEnumFieldWriteCode(field, value, slice, currentNamespace, typesByQualifiedName)
            ?: CodeBlock.of("%T.Metadata.copyTo(%L, %L)", resolveTypeName(field.typeName), value, slice)
    }

    private fun customStructAbiForNativeField(typeName: String): KotlinProjectionCustomStructAbi? =
        mappedTypeByAbiName(typeName.substringBefore('<').removeSuffix("?"))
            ?.customStructAbi

    private fun nativeStructCustomAbiFieldScalarKind(typeName: String): String? {
        val customAbi = customStructAbiForNativeField(typeName) ?: return null
        return when (customAbi.abiArgumentKind) {
            KotlinProjectionComArgumentKind.Int32 -> "INT32"
            KotlinProjectionComArgumentKind.Int64 -> "INT64"
            else -> when (customAbi.sizeBytes) {
                4L -> "INT32"
                8L -> "INT64"
                else -> null
            }
        }
    }

    private fun nativeStructEnumFieldReadCode(
        field: WinRTFieldDefinition,
        slice: CodeBlock,
        currentNamespace: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): CodeBlock? {
        val enumType = nativeStructEnumFieldTypeName(field.typeName, currentNamespace, typesByQualifiedName) ?: return null
        val underlyingType = typesByQualifiedName[enumType]?.enumUnderlyingType ?: return null
        return CodeBlock.of("%T.Metadata.fromAbi(%L)", resolveTypeName(enumType), integralPlatformReadExpression(underlyingType, slice))
    }

    private fun nativeStructEnumFieldWriteCode(
        field: WinRTFieldDefinition,
        value: CodeBlock,
        slice: CodeBlock,
        currentNamespace: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): CodeBlock? {
        val enumType = nativeStructEnumFieldTypeName(field.typeName, currentNamespace, typesByQualifiedName) ?: return null
        val underlyingType = typesByQualifiedName[enumType]?.enumUnderlyingType ?: return null
        return integralPlatformWriteCode(
            underlyingType,
            slice,
            CodeBlock.of("%T.Metadata.toAbi(%L)", resolveTypeName(enumType), value),
        )
    }

    private fun nativeStructEnumFieldTypeName(
        typeName: String,
        currentNamespace: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): String? {
        val rawTypeName = typeName.substringBefore('<').removeSuffix("?")
        return when {
            typesByQualifiedName[rawTypeName]?.kind == WinRTTypeKind.Enum -> rawTypeName
            currentNamespace.isNotBlank() && typesByQualifiedName["$currentNamespace.$rawTypeName"]?.kind == WinRTTypeKind.Enum -> "$currentNamespace.$rawTypeName"
            else -> typesByQualifiedName.keys.firstOrNull { it.endsWith(".$rawTypeName") && typesByQualifiedName[it]?.kind == WinRTTypeKind.Enum }
        }
    }

    private fun nativeStructReferenceFieldReadCode(
        field: WinRTFieldDefinition,
        slice: CodeBlock,
        currentNamespace: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): CodeBlock? {
        return when (nativeStructReferenceFieldKind(field.typeName, currentNamespace, typesByQualifiedName) ?: return null) {
            NativeStructReferenceFieldKind.String ->
                CodeBlock.of("%T.fromAbi(%T.readPointer(%L))", NATIVE_STRING_MARSHALER_CLASS_NAME, PLATFORM_ABI_CLASS_NAME, slice)
            NativeStructReferenceFieldKind.UnknownReference ->
                CodeBlock.of("%T((%T.readPointer(%L)).asRawComPtr(), preventReleaseOnDispose = true).use { %T(it.acquireOwnedPointer()) }", IUNKNOWN_REFERENCE_CLASS_NAME, PLATFORM_ABI_CLASS_NAME, slice, IUNKNOWN_REFERENCE_CLASS_NAME)
            NativeStructReferenceFieldKind.InspectableReference ->
                CodeBlock.of("%T((%T.readPointer(%L)).asRawComPtr(), %T.IInspectable, preventReleaseOnDispose = true).use { %T(it.acquireOwnedPointer(), %T.IInspectable) }", IUNKNOWN_REFERENCE_CLASS_NAME, PLATFORM_ABI_CLASS_NAME, slice, IID_CLASS_NAME, IINSPECTABLE_REFERENCE_CLASS_NAME, IID_CLASS_NAME)
            NativeStructReferenceFieldKind.ProjectedInterface,
            NativeStructReferenceFieldKind.ProjectedRuntimeClass -> CodeBlock.of(
                "run {\nval __fieldRef = %T((%T.readPointer(%L)).asRawComPtr(), preventReleaseOnDispose = true)\n%T.Metadata.wrap(%T(__fieldRef.acquireOwnedPointer()))\n}",
                IUNKNOWN_REFERENCE_CLASS_NAME,
                PLATFORM_ABI_CLASS_NAME,
                slice,
                resolveTypeName(field.typeName),
                IUNKNOWN_REFERENCE_CLASS_NAME,
            )
        }
    }

    private fun nativeStructReferenceFieldWriteCode(
        field: WinRTFieldDefinition,
        valueName: String,
        slice: CodeBlock,
        currentNamespace: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): CodeBlock? {
        val fieldName = field.name.replaceFirstChar(Char::lowercase)
        val value = CodeBlock.of("%L.%L", valueName, fieldName)
        return when (nativeStructReferenceFieldKind(field.typeName, currentNamespace, typesByQualifiedName) ?: return null) {
            NativeStructReferenceFieldKind.String ->
                CodeBlock.of("%T.writePointer(%L, %T.toOwnedAbi(%L))", PLATFORM_ABI_CLASS_NAME, slice, NATIVE_STRING_MARSHALER_CLASS_NAME, value)
            NativeStructReferenceFieldKind.UnknownReference,
            NativeStructReferenceFieldKind.InspectableReference ->
                CodeBlock.of("%T.writePointer(%L, (%L.acquireOwnedPointer()).asRawAddress())", PLATFORM_ABI_CLASS_NAME, slice, value)
            NativeStructReferenceFieldKind.ProjectedInterface,
            NativeStructReferenceFieldKind.ProjectedRuntimeClass ->
                CodeBlock.of(
                    "%T.writePointer(%L, ((%L as %T).nativeObject.acquireOwnedPointer()).asRawAddress())",
                    PLATFORM_ABI_CLASS_NAME,
                    slice,
                    value,
                    IWINRT_OBJECT_CLASS_NAME,
                )
        }
    }

    private fun nativeStructFieldDisposeAbiCode(
        field: WinRTFieldDefinition,
        slice: CodeBlock,
        currentNamespace: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
        enclosingTypes: Set<String> = emptySet(),
    ): CodeBlock? {
        val pointer = CodeBlock.of("%T.readPointer(%L)", PLATFORM_ABI_CLASS_NAME, slice)
        customStructAbiForNativeField(field.typeName)?.let { custom ->
            return custom.disposeAbiFunctionName?.let { dispose ->
                CodeBlock.of("%T.%L(%L)", custom.helperTypeName, dispose, slice)
            }
        }
        return when (nativeStructReferenceFieldKind(field.typeName, currentNamespace, typesByQualifiedName)) {
            NativeStructReferenceFieldKind.String ->
                CodeBlock.of("%T.disposeAbi(%L)", NATIVE_STRING_MARSHALER_CLASS_NAME, pointer)
            NativeStructReferenceFieldKind.UnknownReference,
            NativeStructReferenceFieldKind.InspectableReference,
            NativeStructReferenceFieldKind.ProjectedInterface,
            NativeStructReferenceFieldKind.ProjectedRuntimeClass ->
                CodeBlock.of("%M(%L)", MemberName(PLATFORM_ABI_CLASS_NAME.packageName, "disposeComAbi"), pointer)
            null -> {
                if (isWinRTGuidTypeName(field.typeName) || nativeStructScalarKind(field.typeName) != null) return null
                val name = nativeNestedStructFieldTypeName(field.typeName, currentNamespace, typesByQualifiedName) ?: return null
                val nested = typesByQualifiedName[name]
                if (nested != null && name !in enclosingTypes) {
                    val path = enclosingTypes + name
                    if (nested.fields.none { member ->
                            !member.isStatic && !member.isLiteral &&
                                nativeStructFieldDisposeAbiCode(member, slice, nested.namespace, typesByQualifiedName, path) != null
                        }
                    ) return null
                }
                CodeBlock.of("%T.Metadata.disposeAbi(%L)", resolveTypeName(field.typeName), slice)
            }
        }
    }

    private enum class NativeStructReferenceFieldKind {
        String,
        UnknownReference,
        InspectableReference,
        ProjectedInterface,
        ProjectedRuntimeClass,
    }

    private fun runtimeClassObjectReferenceCacheInitializer(
        objectReferencePlan: WinRTObjectReferencePlanDescriptor?,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
        acquireExpression: () -> CodeBlock,
    ): CodeBlock {
        val body = CodeBlock.builder()
        if (objectReferencePlan?.usesDefaultInterfaceObjRef == true && objectReferencePlan.defaultInterfaceHierarchyIndex != null) {
            body.addStatement("getDefaultInterfaceObjectReference(%L)", objectReferencePlan.defaultInterfaceHierarchyIndex)
        } else if (objectReferencePlan?.requiresGenericInstantiation == true) {
            val binding = renderAbiTypeBinding(objectReferencePlan.interfaceName, typesByQualifiedName, objectReferencePlan.interfaceName.substringBeforeLast('.', ""))
            val signature = abiTypeSignature(binding)
                ?: throw IllegalArgumentException(
                    "Generator requires runtime class object-reference cache for ${objectReferencePlan.interfaceName} to have a renderable type signature before interface cache rendering.",
                )
            body.addStatement(
                "Metadata.acquireInterface(nativeObject, %L)",
                closedInterfaceIdOrDynamic(binding, signature),
            )
        } else {
            body.add(acquireExpression())
            body.add("\n")
        }
        return body.build()
    }

    private fun KotlinProjectionInterfaceBinding.referencePropertyName(): String =
        "_${qualifiedName.substringBefore('<').substringAfterLast('.').replaceFirstChar(Char::lowercase)}"

    private fun addMarshalingInterfaceResolver(
        builder: TypeSpec.Builder,
        plan: KotlinTypeProjectionPlan,
        bindings: List<KotlinProjectionInterfaceBinding>,
    ) {
        if (!plan.type.isSealedType || plan.runtimeClassBaseTypeName != null || plan.composableFactoryBindings.isNotEmpty()) return
        builder.addSuperinterface(WinRTNativeProjectionInput::class.asClassName())
        val interfaces = bindings.filter { binding ->
            val type = plan.typesByQualifiedName[binding.qualifiedName]
            type?.kind == WinRTTypeKind.Interface && !type.isExclusiveTo && type.genericParameterCount == 0 &&
                plan.isPublicRuntimeClassInterface(binding.qualifiedName) && binding.qualifiedName !in nativeAbiOnlyInterfaces &&
                mappedTypeByAbiName(binding.qualifiedName) == null &&
                '<' !in binding.qualifiedName
        }
        if (interfaces.isEmpty()) return

        val resolver = FunSpec.builder("resolveInterfaceForMarshaling")
            .addModifiers(KModifier.PROTECTED, KModifier.OVERRIDE)
            .addParameter("type", WINRT_TYPE_HANDLE_CLASS_NAME)
            .returns(COM_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
        // Dispatch on the WinMD GUID's first word before touching a companion.
        // Type handles for unrelated interfaces may register factories on first use.
        resolver.beginControlFlow("when (type.interfaceId.abiLowBits.toInt())")
        for ((word, candidates) in interfaces.groupBy { requireNotNull(it.iid).abiLowBits.toInt() }) {
            resolver.beginControlFlow("%L ->", word)
            for (binding in candidates) {
                val field = binding.referencePropertyName() + "Cache"
                resolver.beginControlFlow(
                    "if (type.projectedTypeName == %S && type.interfaceId == %L)",
                    projectionClassName(binding.qualifiedName).canonicalName,
                    runtimeClassInterfaceIdCode(binding.qualifiedName, plan),
                )
                resolver.addCode(
                    "return borrowGeneratedInterface(\n  type,\n  { %N },\n  { %N·=·it },\n)\n",
                    field, field,
                )
                resolver.endControlFlow()
            }
            resolver.endControlFlow()
        }
        resolver.endControlFlow()
        resolver.addStatement("return super.resolveInterfaceForMarshaling(type)")
        builder.addFunction(resolver.build())
    }

    private fun addFastAbiDefaultInterfaceResolver(
        builder: TypeSpec.Builder,
        plan: KotlinTypeProjectionPlan,
    ) {
        val defaultSlot = plan.fastAbiClassDescriptor
            ?.interfaceSlots
            ?.firstOrNull { slot -> slot.isDefault }
            ?: return
        val hierarchyDepth = defaultSlot.hierarchyOffsetAfterDefault
        val hasFastAbiBase = plan.runtimeClassBaseTypeName
            ?.let(plan.typesByQualifiedName::get)
            ?.isFastAbi == true

        builder.addFunction(
            FunSpec.builder("getDefaultInterfaceObjectReference")
                .addModifiers(KModifier.PROTECTED)
                .apply {
                    when {
                        hasFastAbiBase -> addModifiers(KModifier.OVERRIDE)
                        plan.requiresOpenRuntimeClassShell() -> addModifiers(KModifier.OPEN)
                    }
                }
                .addParameter("hierarchyIndex", Int::class)
                .returns(COM_OBJECT_REFERENCE_CLASS_NAME)
                .apply {
                    if (hierarchyDepth > 0) {
                        beginControlFlow("if (hierarchyIndex < %L)", hierarchyDepth)
                        addStatement(
                            "return nativeObject.getDefaultInterfaceObjectReference(%L + hierarchyIndex)",
                            defaultSlot.vtableStartIndex + defaultSlot.methodCount,
                        )
                        endControlFlow()
                    }
                    addStatement("return nativeObject")
                }
                .build(),
        )
    }

    private fun TypeSpec.Builder.addObjectReferenceCacheProperty(
        name: String,
        type: TypeName,
        createReference: CodeBlock,
    ) {
        val cacheName = "${name}Cache"
        val makeName = "${name}Make"
        addProperty(
            PropertySpec.builder(cacheName, type.copy(nullable = true))
                .addModifiers(KModifier.PRIVATE)
                .mutable(true)
                .addAnnotation(KOTLIN_VOLATILE_CLASS_NAME)
                .initializer("null")
                .build(),
        )
        addFunction(
            FunSpec.builder(makeName)
                .addModifiers(KModifier.PRIVATE)
                .returns(type)
                .addCode(
                    CodeBlock.builder()
                        .add("val candidate: %T = kotlin.run·{\n", type)
                        .indent()
                        .add(createReference)
                        .unindent()
                        .add("}\n")
                        .add("return %M(\n", PUBLISH_GENERATED_WINRT_OBJECT_REFERENCE_FUNCTION_NAME)
                        .indent()
                        .add("candidate,\n")
                        .add("{ %L },\n", cacheName)
                        .add("{ value ->\n")
                        .indent()
                        .add("%L = value\n", cacheName)
                        .unindent()
                        .add("},\n")
                        .unindent()
                        .add(")\n")
                        .build(),
                )
                .build(),
        )
        addProperty(
            PropertySpec.builder(name, type)
                .addModifiers(KModifier.PRIVATE)
                .getter(
                    FunSpec.getterBuilder()
                        .addCode(
                            CodeBlock.builder()
                                .add(
                                    "return %L ?: %L()\n",
                                    cacheName,
                                    makeName,
                                )
                                .build(),
                        )
                        .build(),
                )
                .build(),
        )
    }

    private fun runtimeClassInterfaceIdCode(
        interfaceName: String,
        plan: KotlinTypeProjectionPlan,
    ): CodeBlock {
        val rawInterfaceName = redirectedAbiTypeName(interfaceName.substringBefore('<').removeSuffix("?"))
        if ('<' !in interfaceName) {
            val accessible = plan.classMemberMergeDescriptor?.interfaceDescriptors
                ?.firstOrNull { it.interfaceTypeName == rawInterfaceName }?.isAccessibleInProjection != false
            if (!accessible) {
                // CsWinRT calls exclusive-interface members through their ABI owner.
                // Use the WinMD IID directly when the dependency's Kotlin interface is internal.
                val iid = plan.typesByQualifiedName[rawInterfaceName]?.iid
                    ?: error("Dependency-owned internal interface $rawInterfaceName has no WinMD IID.")
                return CodeBlock.of("%T(%S)", GUID_CLASS_NAME, iid.toString())
            }
            runtimeOwnedPublicInterfaceIdCode(rawInterfaceName)?.let { return it }
            mappedTypeByAbiName(rawInterfaceName)?.customObjectAbi?.let { customObjectAbi ->
                return CodeBlock.of("%T(%S)", GUID_CLASS_NAME, customObjectAbi.interfaceId.toString())
            }
            return CodeBlock.of("%T.Metadata.IID", projectionClassName(rawInterfaceName))
        }
        runtimeClassMappedIteratorInterfaceIdCode(interfaceName, plan)?.let { return it }
        if (mappedTypeByAbiName(rawInterfaceName)?.isBindableCollectionMapping() == true) {
            return CodeBlock.of("%T.Metadata.IID", projectionClassName(rawInterfaceName))
        }
        val binding = renderAbiTypeBinding(interfaceName, plan.typesByQualifiedName, plan.type.namespace)
        val signature = abiTypeSignature(binding) ?: throw IllegalArgumentException(
            "Generator requires runtime class ${plan.type.qualifiedName} interface $interfaceName to have a renderable type signature before interface cache rendering.",
        )
        return closedInterfaceIdOrDynamic(binding, signature)
    }

    private fun runtimeOwnedPublicInterfaceIdCode(rawInterfaceName: String): CodeBlock? =
        when (rawInterfaceName) {
            "Windows.Foundation.IStringable" -> CodeBlock.of("%T.IStringable", IID_CLASS_NAME)
            else -> null
        }

    private fun runtimeClassMappedIteratorInterfaceIdCode(
        interfaceName: String,
        plan: KotlinTypeProjectionPlan,
    ): CodeBlock? {
        val rawInterfaceName = interfaceName.substringBefore('<').removeSuffix("?")
        if (mappedTypeByAbiName(rawInterfaceName)?.descriptionName != "Iterator") {
            return null
        }
        val elementTypeName = splitGenericArguments(interfaceName.substringAfter('<').substringBeforeLast('>'))
            .singleOrNull()
            ?: throw IllegalArgumentException(
                "Generator requires runtime class ${plan.type.qualifiedName} iterator interface $interfaceName to have exactly one generic argument before interface cache rendering.",
            )
        val elementSignature = abiTypeSignature(
            renderAbiTypeBinding(elementTypeName, plan.typesByQualifiedName, rawInterfaceName.substringBeforeLast('.', "")),
        ) ?: throw IllegalArgumentException(
            "Generator requires runtime class ${plan.type.qualifiedName} iterator interface $interfaceName to have a renderable element type signature before interface cache rendering.",
        )
        return CodeBlock.of(
            "%T.createFromSignature(%T.iteratorSignature(%L))",
            PARAMETERIZED_INTERFACE_ID_CLASS_NAME,
            WINRT_COLLECTION_INTERFACE_IDS_CLASS_NAME,
            elementSignature,
        )
    }

    private fun KotlinProjectionMappedType.isBindableCollectionMapping(): Boolean =
        abiValueKind == KotlinProjectionAbiValueKind.MappedBindableIterable ||
            abiValueKind == KotlinProjectionAbiValueKind.MappedBindableVector ||
            abiValueKind == KotlinProjectionAbiValueKind.MappedBindableVectorView

    internal fun renderDelegate(plan: KotlinTypeProjectionPlan): TypeSpec {
        val invokeMethod = requireDelegateInvokeMethod(plan.type)
        val builder = TypeSpec.funInterfaceBuilder(plan.type.name)
        applyCommonTypeShape(builder, plan)
        val invokeShape = plan.delegateInvokeShape
        if (invokeShape != null && supportsProjectedDelegateObjectMarshaller(plan, invokeShape)) {
            builder.addSuperinterface(WINRT_PROJECTED_DELEGATE_CLASS_NAME)
            val useStaticInbound = supportsProjectedDelegateStaticInbound(plan, invokeShape)
            if (useStaticInbound) {
                builder.addAnnotation(
                    AnnotationSpec.builder(ClassName("io.github.composefluent.winrt.runtime", "WinRTDelegateType"))
                        .addMember("adapterFunction = %S", "${plan.packageName}.${delegateSamAdapterFunctionName(plan)}")
                        .addMember("inlineAdapterFunction = %S", "${plan.packageName}.${delegateInlineSamAdapterFunctionName(plan)}")
                        .addMember("descriptorProperty = %S", "DESCRIPTOR")
                        .addMember("handleFactoryProperty = %S", "CCW_FACTORY")
                        .build(),
                )
            }
            builder.addFunction(
                FunSpec.builder("createWinRTDelegateHandle")
                    .addModifiers(KModifier.OVERRIDE)
                    .returns(ClassName("io.github.composefluent.winrt.runtime", "WinRTDelegateHandle"))
                    .addCode(
                        if (useStaticInbound) {
                            CodeBlock.of(
                                """
                                return Metadata.CCW_FACTORY.create(this)
                                """.trimIndent() + "\n",
                            )
                        } else {
                            CodeBlock.of(
                                """
                                return %T.createDelegate(
                                    descriptor = Metadata.DESCRIPTOR,
                                ) { __args ->
                                    this(%L)
                                }
                                """.trimIndent() + "\n",
                                WINRT_DELEGATE_BRIDGE_CLASS_NAME,
                                delegateCallbackArgumentCodeList(invokeShape.parameterBindings),
                            )
                        },
                    )
                    .build(),
            )
        }
        builder.addFunction(
            FunSpec.builder("invoke")
                .addModifiers(KModifier.ABSTRACT, KModifier.OPERATOR)
                .addParameters(
                    invokeMethod.parameters.map { parameter ->
                        ParameterSpec.builder(parameter.name, resolveValueTypeName(parameter.typeName)).build()
                    },
                )
                .returns(resolveValueTypeName(invokeMethod.returnTypeName))
                .build(),
        )
        if (invokeShape != null && invokeShape.isSupportedProjectedDelegateShape()) {
            val projectedType = plan.projectedSelfTypeName()
            val directInvoke = directDelegateInvokeBodyCode(invokeShape, "this.nativeObject")
            builder.addType(
                TypeSpec.companionObjectBuilder("Metadata")
                    .addProperty(
                        PropertySpec.builder("TYPE_NAME", String::class)
                            .addModifiers(KModifier.CONST)
                            .initializer("%S", plan.type.qualifiedName)
                            .build(),
                    )
                    .addProperty(
                        PropertySpec.builder("DESCRIPTOR", WINRT_DELEGATE_DESCRIPTOR_CLASS_NAME)
                            .addAnnotation(PublishedApi::class)
                            .addModifiers(KModifier.INTERNAL)
                            .initializer("%L", delegateDescriptorCode(invokeShape, plan.type.qualifiedName))
                            .build(),
                    )
                    .apply {
                        if (supportsProjectedDelegateObjectMarshaller(plan, invokeShape) &&
                            supportsProjectedDelegateStaticInbound(plan, invokeShape)
                        ) {
                            addProperty(
                                PropertySpec.builder("CCW_FACTORY", ClassName("io.github.composefluent.winrt.runtime", "WinRTDelegateFactory"))
                                    .addAnnotation(PublishedApi::class)
                                    .addModifiers(KModifier.INTERNAL)
                                    .initializer(
                                        "%T.prepareDelegateStatic(DESCRIPTOR, %M(::%L))",
                                        WINRT_DELEGATE_BRIDGE_CLASS_NAME,
                                        WINRT_PROJECTION_INBOUND_ENTRY_POINT_FUNCTION_NAME,
                                        delegateInboundCallSiteFunctionName(plan),
                                    )
                                    .build(),
                            )
                        }
                        if (plan.type.genericParameterCount == 0) {
                            addProperty(
                                PropertySpec.builder("TYPE_HANDLE", WINRT_TYPE_HANDLE_CLASS_NAME)
                                    .addModifiers(KModifier.INTERNAL)
                                    .initializer("%T(TYPE_NAME, DESCRIPTOR.interfaceId)", WINRT_TYPE_HANDLE_CLASS_NAME)
                                    .build(),
                            )
                            addInitializerBlock(
                                CodeBlock.of(
                                    "%T.registerDelegate(%T::class, DESCRIPTOR, ::fromAbi)\n",
                                    WINRT_VALUE_BOXING_REGISTRATION_CLASS_NAME,
                                    projectedType,
                                ),
                            )
                        }
                    }
                    .apply {
                        if (directInvoke != null && plan.type.genericParameterCount == 0 && invokeShape.hasTemporaryScalarResult()) {
                            addTemporaryDelegateInvocation(projectedType, resolveValueTypeName(invokeMethod.returnTypeName), invokeShape.returnBinding.kind)
                        }
                    }
                    .addProperty(renderDelegateRcwFactoryProperty(plan, projectedType, directInvoke != null, directInvoke != null && invokeShape.hasTemporaryScalarResult()))
                    .addFunction(renderDelegateFromOwnedAbi(plan, projectedType, directInvoke != null))
                    .apply {
                        if (directInvoke != null && plan.type.genericParameterCount == 0 && invokeShape.hasTemporaryScalarResult()) {
                            addType(renderScalarDelegateReference(projectedType, invokeMethod, directInvoke))
                        } else addFunction(renderDelegateRcwFactory(plan, projectedType, invokeMethod, invokeShape, directInvoke))
                    }
                    .build(),
            )
        }
        return builder.build()
    }

    /**
     * Emits the semantic half of a static delegate entry. The inbound compiler lowering replaces
     * the TODO body with a typed ABI thunk, so the generated delegate never needs a generic
     * List<Any?> compatibility callback for this narrow scalar shape.
     */
    private fun renderDelegateInboundCallSite(
        plan: KotlinTypeProjectionPlan,
        invokeMethod: WinRTMethodDefinition,
        invokeShape: KotlinProjectionDelegateInvokeShape,
    ): FunSpec {
        val projectedType = plan.projectedSelfTypeName()
        val annotation = AnnotationSpec.builder(WINRT_PROJECTION_INBOUND_CALL_SITE_CLASS_NAME)
            .addMember(
                "returnAbiType = %S",
                resolveValueTypeName(invokeShape.returnBinding).toString(),
            )
            .build()
        val invocation = CodeBlock.builder()
            .add("target(")
            .apply {
                invokeMethod.parameters.forEachIndexed { index, parameter ->
                    if (index > 0) add(", ")
                    add("%N", parameter.name)
                }
            }
            .add(")")
            .build()
        return FunSpec.builder(delegateInboundCallSiteFunctionName(plan))
            .addModifiers(KModifier.PRIVATE)
            .addAnnotation(annotation)
            .addParameter("target", projectedType)
            .apply {
                invokeMethod.parameters.forEachIndexed { index, parameter ->
                    val binding = invokeShape.parameterBindings[index]
                    addParameter(
                        ParameterSpec.builder(parameter.name, resolveValueTypeName(parameter.typeName))
                            .addAnnotation(
                                AnnotationSpec.builder(WINRT_PROJECTION_PARAMETER_CLASS_NAME)
                                    .addMember(
                                        "abiType = %S",
                                        resolveValueTypeName(binding.typeBinding).toString(),
                                    )
                                    .build(),
                            )
                            .build(),
                    )
                }
            }
            .returns(resolveValueTypeName(invokeMethod.returnTypeName))
            .addCode(
                "return %L.also { TODO(%S) }\n",
                invocation,
                "Lowered while compiling the generated WinRT delegate CallSite",
            )
            .build()
    }

    // CsWinRT's CLR delegate owns its ComWrappers identity. Supply equivalent
    // object storage in generated Kotlin SAM adapters; hand-written implementations
    // retain the runtime's weak-key fallback. The nominal callback needs no type probe.
    private fun renderDelegateSamAdapter(plan: KotlinTypeProjectionPlan): FunSpec {
        val invoke = requireDelegateInvokeMethod(plan.type)
        val delegateType = plan.projectedSelfTypeName()
        val implementation = TypeSpec.anonymousClassBuilder()
            .superclass(ClassName("io.github.composefluent.winrt.runtime", "WinRTManagedDelegate").parameterizedBy(delegateType))
            .addSuperclassConstructorParameter("__callback")
            .addSuperinterface(delegateType)
            .addProperty(delegateCcwFactoryProperty(delegateType))
            .addFunction(
                FunSpec.builder("equals")
                    .addModifiers(KModifier.OVERRIDE)
                    .addParameter("other", ANY.copy(nullable = true))
                    .returns(Boolean::class)
                    .addStatement("return hasSameDelegateCallback(other)")
                    .build(),
            )
            .addFunction(
                FunSpec.builder("hashCode")
                    .addModifiers(KModifier.OVERRIDE)
                    .returns(Int::class)
                    .addStatement("return managedDelegate.hashCode()")
                    .build(),
            )
            .addFunction(
                FunSpec.builder("invoke")
                    .addModifiers(KModifier.OVERRIDE)
                    .addParameters(invoke.parameters.map { ParameterSpec.builder(it.name, resolveValueTypeName(it.typeName)).build() })
                    .returns(resolveValueTypeName(invoke.returnTypeName))
                    .addCode("return managedDelegate(%L)\n", CodeBlock.builder().apply {
                        invoke.parameters.forEachIndexed { index, parameter ->
                            if (index > 0) add(", ")
                            add("%N", parameter.name)
                        }
                    }.build())
                    .build(),
            )
            .build()
        return FunSpec.builder(delegateSamAdapterFunctionName(plan))
            .addAnnotation(PublishedApi::class)
            .addModifiers(KModifier.INTERNAL)
            .addParameter("__callback", delegateType)
            .returns(delegateType)
            .addCode("return %L\n", implementation)
            .build()
    }

    private fun delegateSamAdapterFunctionName(plan: KotlinTypeProjectionPlan): String =
        "adapt" + delegateInboundCallSiteFunctionName(plan).removePrefix("invoke")

    // A lambda's captures and ComWrappers identity belong to the same managed
    // object. Crossinline lets both Kotlin backends place captures in this class
    // instead of constructing a SAM object and then a second identity adapter.
    // Callable references keep the nominal adapter above for backend equality.
    private fun renderDelegateInlineSamAdapter(plan: KotlinTypeProjectionPlan): FunSpec {
        val invoke = requireDelegateInvokeMethod(plan.type)
        val delegateType = plan.projectedSelfTypeName()
        val parameters = invoke.parameters.map {
            ParameterSpec.builder(it.name, resolveValueTypeName(it.typeName)).build()
        }
        val resultType = resolveValueTypeName(invoke.returnTypeName)
        val implementation = TypeSpec.anonymousClassBuilder()
            .superclass(ClassName("io.github.composefluent.winrt.runtime", "WinRTManagedDelegateStorage"))
            .addSuperinterface(delegateType)
            .addProperty(delegateCcwFactoryProperty(delegateType))
            .addFunction(
                FunSpec.builder("invoke")
                    .addModifiers(KModifier.OVERRIDE)
                    .addParameters(parameters)
                    .returns(resultType)
                    .addCode("return __callback(%L)\n", CodeBlock.builder().apply {
                        parameters.forEachIndexed { index, parameter ->
                            if (index > 0) add(", ")
                            add("%N", parameter.name)
                        }
                    }.build())
                    .build(),
            )
            .build()
        return FunSpec.builder(delegateInlineSamAdapterFunctionName(plan))
            .addAnnotation(PublishedApi::class)
            .addModifiers(KModifier.INTERNAL, KModifier.INLINE)
            .addParameter(
                ParameterSpec.builder(
                    "__callback",
                    com.squareup.kotlinpoet.LambdaTypeName.get(parameters = parameters, returnType = resultType),
                ).addModifiers(KModifier.CROSSINLINE).build(),
            )
            .returns(delegateType)
            .addCode("return %L\n", implementation)
            .build()
    }

    private fun delegateCcwFactoryProperty(delegateType: TypeName): PropertySpec =
        PropertySpec.builder("delegateCcwFactory", ClassName("io.github.composefluent.winrt.runtime", "WinRTDelegateFactory"))
            .addModifiers(KModifier.PROTECTED, KModifier.OVERRIDE)
            .getter(FunSpec.getterBuilder().addStatement("return %T.Metadata.CCW_FACTORY", delegateType).build())
            .build()

    private fun delegateInlineSamAdapterFunctionName(plan: KotlinTypeProjectionPlan): String =
        "inline" + delegateSamAdapterFunctionName(plan).replaceFirstChar(Char::uppercaseChar)

    private fun delegateInboundCallSiteFunctionName(plan: KotlinTypeProjectionPlan): String =
        "invokeWinRTDelegate_" + plan.type.qualifiedName
            .replace('.', '_')
            .replace('`', '_') + "_" +
            plan.type.qualifiedName.hashCode().toUInt().toString(16)

    private fun renderDelegateFromOwnedAbi(
        plan: KotlinTypeProjectionPlan,
        projectedType: TypeName,
        useObjectReference: Boolean,
    ): FunSpec =
        FunSpec.builder("fromAbi")
            .addModifiers(KModifier.INTERNAL)
            .apply {
                repeat(plan.type.genericParameterCount) { index ->
                    addTypeVariable(TypeVariableName("T$index"))
                }
                addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
                if (plan.type.genericParameterCount > 0) {
                    addParameter("interfaceId", GUID_CLASS_NAME)
                }
            }
            .returns(projectedType.copy(nullable = true))
            .addCode(
                CodeBlock.builder()
                    .apply {
                        if (plan.type.genericParameterCount > 0) {
                            addStatement("val __typeHandle = %T(TYPE_NAME, interfaceId)", WINRT_TYPE_HANDLE_CLASS_NAME)
                        }
                    }
                    .add(
                        "return %T.%L(\n" +
                            "·pointer = pointer,\n" +
                            "·staticallyDeterminedType = %L,\n" +
                            "·factory = RCW_FACTORY,\n" +
                            ")",
                        COM_WRAPPERS_SUPPORT_CLASS_NAME,
                        when {
                            useObjectReference && plan.type.genericParameterCount == 0 -> "createRcwForOwnedDelegateResult"
                            useObjectReference -> "createRcwForOwnedObjectReference"
                            else -> "createRcwForOwnedComObject"
                        },
                        if (plan.type.genericParameterCount == 0) CodeBlock.of("TYPE_HANDLE") else CodeBlock.of("__typeHandle"),
                    )
                    .apply {
                        if (plan.type.genericParameterCount > 0) {
                            add(" as %T\n", projectedType.copy(nullable = true))
                        } else {
                            add("\n")
                        }
                    }
                    .build(),
            )
            .build()

    private fun renderDelegateRcwFactoryProperty(
        plan: KotlinTypeProjectionPlan,
        projectedType: TypeName,
        useObjectReference: Boolean,
        namedReference: Boolean,
    ): PropertySpec {
        if (useObjectReference && plan.type.genericParameterCount == 0) {
            val factoryType = Function1::class.asClassName().parameterizedBy(
                WINRT_OBJECT_REFERENCE_OWNER_CLASS_NAME.copy(nullable = true), WINRT_GENERATED_DELEGATE_REFERENCE_CLASS_NAME,
            )
            return PropertySpec.builder("RCW_FACTORY", factoryType)
                .addModifiers(KModifier.PRIVATE)
                .initializer(if (namedReference) "::NativeReference" else "::createRcw")
                .build()
        }
        val factoryReturnType = if (plan.type.genericParameterCount == 0) {
            projectedType
        } else {
            ClassName(plan.packageName, plan.type.name).parameterizedBy(
                List(plan.type.genericParameterCount) { ANY.copy(nullable = true) },
            )
        }
        val factoryType = Function2::class.asClassName().parameterizedBy(
            if (useObjectReference) WINRT_OBJECT_REFERENCE_OWNER_CLASS_NAME else IUNKNOWN_REFERENCE_CLASS_NAME,
            WINRT_TYPE_HANDLE_CLASS_NAME,
            factoryReturnType,
        )
        val initializer = if (plan.type.genericParameterCount == 0) {
            CodeBlock.of("::createRcw")
        } else {
            CodeBlock.of(
                "{ reference, typeHandle -> createRcw<%L>(reference, typeHandle) }",
                delegateErasedTypeVariables(plan),
            )
        }
        return PropertySpec.builder("RCW_FACTORY", factoryType)
            .addModifiers(KModifier.PRIVATE)
            .initializer(initializer)
            .build()
    }

    private fun renderScalarDelegateReference(projectedType: TypeName, method: WinRTMethodDefinition, invoke: CodeBlock): TypeSpec =
        TypeSpec.classBuilder("NativeReference")
            .addModifiers(KModifier.PRIVATE)
            .primaryConstructor(FunSpec.constructorBuilder().addParameter("reference", WINRT_OBJECT_REFERENCE_OWNER_CLASS_NAME.copy(nullable = true)).build())
            .superclass(WINRT_GENERATED_DELEGATE_REFERENCE_CLASS_NAME)
            .addSuperclassConstructorParameter("reference")
            .addSuperinterface(projectedType)
            .addProperty(PropertySpec.builder("primaryTypeHandle", WINRT_TYPE_HANDLE_CLASS_NAME, KModifier.OVERRIDE)
                .getter(FunSpec.getterBuilder().addStatement("return TYPE_HANDLE").build()).build())
            .addFunction(FunSpec.builder("invoke").addModifiers(KModifier.OVERRIDE)
                .returns(resolveValueTypeName(method.returnTypeName)).addCode(invoke).build())
            .build()

    private fun renderDelegateRcwFactory(
        plan: KotlinTypeProjectionPlan,
        projectedType: TypeName,
        invokeMethod: WinRTMethodDefinition,
        invokeShape: KotlinProjectionDelegateInvokeShape,
        direct: CodeBlock?,
    ): FunSpec {
        // Like CsWinRT's delegate CreateObject callback, bind a statically known Invoke
        // directly to the incoming interface reference. Only dynamic Invoke uses a descriptor.
        val staticHandle = direct != null && plan.type.genericParameterCount == 0
        val baseReference = when {
            staticHandle -> CodeBlock.of("%T(reference)", WINRT_GENERATED_DELEGATE_REFERENCE_CLASS_NAME)
            direct != null -> CodeBlock.of("%T(reference, typeHandle)", WINRT_PROJECTED_OBJECT_REFERENCE_CLASS_NAME)
            else -> CodeBlock.of(
                "%T<%T>(%T.fromOwnedReference(reference, DESCRIPTOR), typeHandle)",
                WINRT_OBJECT_BASE_CLASS_NAME,
                WINRT_DELEGATE_REFERENCE_CLASS_NAME,
                WINRT_DELEGATE_REFERENCE_CLASS_NAME,
            )
        }
        return FunSpec.builder("createRcw")
            .addModifiers(KModifier.PRIVATE)
            .apply {
                repeat(plan.type.genericParameterCount) { index ->
                    addTypeVariable(TypeVariableName("T$index"))
                }
            }
            .apply {
                if (staticHandle) {
                    addParameter("reference", WINRT_OBJECT_REFERENCE_OWNER_CLASS_NAME.copy(nullable = true))
                    returns(WINRT_GENERATED_DELEGATE_REFERENCE_CLASS_NAME)
                } else {
                    addParameter("reference", if (direct != null) WINRT_OBJECT_REFERENCE_OWNER_CLASS_NAME else IUNKNOWN_REFERENCE_CLASS_NAME)
                    addParameter("typeHandle", WINRT_TYPE_HANDLE_CLASS_NAME)
                    returns(projectedType)
                }
            }
            .beginControlFlow("return object : %L, %T", baseReference, projectedType)
            .apply {
                if (staticHandle) addStatement("override val primaryTypeHandle: %T get() = TYPE_HANDLE", WINRT_TYPE_HANDLE_CLASS_NAME)
            }
            .beginControlFlow(
                "override fun invoke(%L): %T",
                invokeMethod.parameters.joinToString(", ") { "${it.name}: ${resolveValueTypeName(it.typeName)}" },
                resolveValueTypeName(invokeMethod.returnTypeName),
            )
            .addCode(direct ?: dynamicDelegateInvokeBodyCode(invokeShape))
            .addCode("\n")
            .endControlFlow()
            .endControlFlow()
            .build()
    }

    private fun delegateErasedTypeVariables(plan: KotlinTypeProjectionPlan): CodeBlock =
        CodeBlock.builder()
            .apply {
                repeat(plan.type.genericParameterCount) { index ->
                    if (index > 0) add(", ")
                    add("%T", ANY.copy(nullable = true))
                }
            }
            .build()
}

private val WINRT_ENUM_CONSTANT_CLASS_NAME =
    ClassName("io.github.composefluent.winrt.runtime", "WinRTEnumConstant")

// CsWinRT 3 sealed callbacks leave identity publication to ComWrappers. Keep
// activation and composable/inherited construction on their existing ownership path.
internal fun KotlinTypeProjectionPlan.usesUnpublishedSealedRuntimeClassFactory(): Boolean =
    type.kind == WinRTTypeKind.RuntimeClass && type.isSealedType &&
        type.genericParameterCount == 0 && defaultInterfaceIid != null &&
        runtimeClassBaseTypeName == null && KotlinProjectionCompanionKind.ComposableFactory !in companionKinds

internal fun KotlinTypeProjectionPlan.supportsDerivedComposableConstruction(): Boolean =
    type.kind == WinRTTypeKind.RuntimeClass &&
        KotlinProjectionCompanionKind.ComposableFactory in companionKinds &&
        KotlinProjectionModifier.Sealed !in modifiers

internal fun KotlinTypeProjectionPlan.requiresOpenRuntimeClassShell(): Boolean =
    supportsDerivedComposableConstruction() ||
        (
            KotlinProjectionModifier.Sealed !in modifiers &&
                (
                    classMemberMergeDescriptor?.interfaceDescriptors?.any { descriptor ->
                        descriptor.isOverridableInterface
                    } == true ||
                        typesByQualifiedName.values.any { candidate ->
                            candidate.kind == WinRTTypeKind.RuntimeClass &&
                                candidate.baseTypeName?.let { baseName ->
                                    baseName == type.qualifiedName || baseName == type.name
                                } == true
                        }
                    )
            )

internal fun KotlinTypeProjectionPlan.runtimeClassWrapperConstructorVisibility(): KModifier =
    if (type.isSealedType) KModifier.INTERNAL else KModifier.PROTECTED

private fun KotlinProjectionRenderer.supportsProjectedDelegateObjectMarshaller(
    plan: KotlinTypeProjectionPlan,
    invokeShape: KotlinProjectionDelegateInvokeShape,
): Boolean =
    plan.type.genericParameterCount == 0 &&
        invokeShape.isSupportedOutboundDelegateShape() &&
        invokeShape.parameterBindings.all { binding -> supportsProjectedDelegateObjectMarshallerArgument(binding.typeBinding) }

/**
 * CsWinRT write_abi_delegate/write_managed_method_call emits a typed entry from the closed
 * signature. Scalar inputs and scalar/Unit results need no ownership codec: the existing inbound
 * lowering can pass them directly without runtime argument lists, boxing, or shape validation.
 * Resource-bearing and generic shapes retain the compatibility path until their inbound
 * ownership recipes are supported here.
 */
private fun KotlinProjectionRenderer.supportsProjectedDelegateStaticInbound(
    plan: KotlinTypeProjectionPlan,
    invokeShape: KotlinProjectionDelegateInvokeShape,
): Boolean =
    supportsProjectedDelegateObjectMarshaller(plan, invokeShape) &&
        // Kotlin/Native staticCFunction supports at most 22 ABI parameters, including
        // this and the optional return address. Preserve the generic path above that limit.
        invokeShape.parameterBindings.size +
            (if (invokeShape.returnBinding.kind == KotlinProjectionAbiValueKind.Unit) 1 else 2) <= 22 &&
        invokeShape.parameterBindings.all { parameter ->
            parameter.category == WinRTMetadataParameterCategory.In &&
                parameter.typeBinding.kind in STATIC_INBOUND_SCALAR_KINDS
        } &&
        (invokeShape.returnBinding.kind == KotlinProjectionAbiValueKind.Unit ||
            invokeShape.returnBinding.kind in STATIC_INBOUND_SCALAR_KINDS)

private val STATIC_INBOUND_SCALAR_KINDS = setOf(
    KotlinProjectionAbiValueKind.Boolean,
    KotlinProjectionAbiValueKind.Int8,
    KotlinProjectionAbiValueKind.UInt8,
    KotlinProjectionAbiValueKind.Int16,
    KotlinProjectionAbiValueKind.UInt16,
    KotlinProjectionAbiValueKind.Char16,
    KotlinProjectionAbiValueKind.Int32,
    KotlinProjectionAbiValueKind.UInt32,
    KotlinProjectionAbiValueKind.Int64,
    KotlinProjectionAbiValueKind.UInt64,
    KotlinProjectionAbiValueKind.Float,
    KotlinProjectionAbiValueKind.Double,
)

private fun KotlinProjectionRenderer.supportsProjectedDelegateObjectMarshallerArgument(
    typeBinding: KotlinProjectionAbiTypeBinding,
): Boolean =
    when (typeBinding.kind) {
        KotlinProjectionAbiValueKind.String,
        KotlinProjectionAbiValueKind.Boolean,
        KotlinProjectionAbiValueKind.Int8,
        KotlinProjectionAbiValueKind.UInt8,
        KotlinProjectionAbiValueKind.Int16,
        KotlinProjectionAbiValueKind.UInt16,
        KotlinProjectionAbiValueKind.Char16,
        KotlinProjectionAbiValueKind.Int32,
        KotlinProjectionAbiValueKind.UInt32,
        KotlinProjectionAbiValueKind.Int64,
        KotlinProjectionAbiValueKind.UInt64,
        KotlinProjectionAbiValueKind.Float,
        KotlinProjectionAbiValueKind.Double,
        KotlinProjectionAbiValueKind.GuidValue,
        KotlinProjectionAbiValueKind.Struct,
        KotlinProjectionAbiValueKind.Enum,
        KotlinProjectionAbiValueKind.Object,
        KotlinProjectionAbiValueKind.UnknownReference,
        KotlinProjectionAbiValueKind.InspectableReference,
        KotlinProjectionAbiValueKind.MappedAsyncAction,
        KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress,
        KotlinProjectionAbiValueKind.MappedAsyncOperation,
        KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress,
        KotlinProjectionAbiValueKind.MappedIterable,
        KotlinProjectionAbiValueKind.MappedVector,
        KotlinProjectionAbiValueKind.MappedMap,
        KotlinProjectionAbiValueKind.MappedVectorView,
        KotlinProjectionAbiValueKind.MappedMapView -> true
        KotlinProjectionAbiValueKind.GenericParameter -> true
        KotlinProjectionAbiValueKind.Array -> typeBinding.typeArguments.singleOrNull()?.kind == KotlinProjectionAbiValueKind.UInt8
        KotlinProjectionAbiValueKind.ProjectedInterface,
        KotlinProjectionAbiValueKind.ProjectedRuntimeClass -> true
        else -> false
    }

/** The private object is initialized only when a consumer lowers an immediate invocation. */
private fun TypeSpec.Builder.addTemporaryDelegateInvocation(
    projectedType: TypeName,
    returnType: TypeName,
    returnKind: KotlinProjectionAbiValueKind,
) {
    val result = requireNotNull(nativeScalarValueReadCode(returnKind, CodeBlock.of("TemporaryInvoke.invokeOwnedScalar(pointer, cached)"), fromResultWord = true))
    val invocation = ClassName("io.github.composefluent.winrt.runtime", "WinRTTemporaryDelegateInvocation")
    addType(TypeSpec.objectBuilder("TemporaryInvoke")
        .addModifiers(KModifier.PRIVATE)
        .superclass(invocation)
        .addSuperclassConstructorParameter("TYPE_HANDLE")
        .addSuperclassConstructorParameter("RCW_FACTORY")
        .addSuperclassConstructorParameter("reusable = true")
        .build())
    addFunction(FunSpec.builder("__winrtReadTemporaryDelegate")
        .addAnnotation(PublishedApi::class)
        .addModifiers(KModifier.INTERNAL)
        .addParameter("receiver", IWINRT_OBJECT_CLASS_NAME)
        .addParameter("slot", INT)
        .returns(LONG)
        .addStatement("return TemporaryInvoke.readOwnedPointer(receiver, slot)")
        .build())
    addFunction(FunSpec.builder("__winrtInvokeTemporary")
        .addAnnotation(PublishedApi::class)
        .addModifiers(KModifier.INTERNAL)
        .addParameter("pointer", LONG)
        .returns(returnType)
        .addStatement("val cached = TemporaryInvoke.cachedCandidate(pointer)")
        .beginControlFlow("if (cached is NativeReference && TemporaryInvoke.matchesOwnedPointer(pointer, cached))")
        .addStatement("return %L", result)
        .endControlFlow()
        .addStatement("return invokeTemporaryMiss(pointer, cached)")
        .build())
    addFunction(FunSpec.builder("invokeTemporaryMiss")
        .addModifiers(KModifier.PRIVATE)
        .addParameter("pointer", LONG)
        .addParameter("cached", ANY.copy(nullable = true))
        .returns(returnType)
        .addStatement(
            "return TemporaryInvoke.consumeScalarAfterLookup(pointer, cached, { bits -> %L }) { (it as %T)() }",
            requireNotNull(nativeScalarValueReadCode(returnKind, CodeBlock.of("bits"), fromResultWord = true)),
            projectedType,
        )
        .build())
}

internal fun KotlinProjectionDelegateInvokeShape.hasTemporaryScalarResult(): Boolean =
    parameterBindings.isEmpty() && returnBinding.kind in STATIC_INBOUND_SCALAR_KINDS

internal fun KotlinTypeProjectionPlan.usesInnerForDefaultInterface(): Boolean =
    objectReferenceSurfaceDescriptor?.objectReferencePlans?.any {
        it.interfaceName.substringBefore('<') == defaultInterfaceName?.substringBefore('<') && it.usesInner
    } == true

// Dynamic wrapper inputs may be IInspectable tear-offs. The activation and owned
// ABI paths have already acquired the declared default interface.
internal fun KotlinTypeProjectionPlan.wrapperInput(name: String): CodeBlock =
    if (usesInnerForDefaultInterface()) {
        CodeBlock.of("%M(%L, Metadata.DEFAULT_INTERFACE_IID)", MemberName(
            "io.github.composefluent.winrt.runtime", "castOwnedInspectableReference",
        ), name)
    } else CodeBlock.of("%L", name)

// This is the common constructor of every projected XAML dependency object. The
// derived-composition constructor has no owned input and keeps its native lifetime.
internal fun KotlinTypeProjectionPlan.scopedWrapperInput(builder: TypeSpec.Builder, input: CodeBlock): CodeBlock {
    if (type.qualifiedName != "Microsoft.UI.Xaml.DependencyObject" &&
        type.qualifiedName != "Windows.UI.Xaml.DependencyObject"
    ) return input
    val runtime = "io.github.composefluent.winrt.runtime"
    builder.addAnnotation(
        AnnotationSpec.builder(ClassName("kotlin", "OptIn"))
            .addMember("%T::class", ClassName(runtime, "InternalWinRTApi"))
            .build(),
    )
    return CodeBlock.of("%M(%L)", MemberName(runtime, "trackOwnedXamlReference"), input)
}
