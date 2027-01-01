package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.MemberName

import io.github.composefluent.winrt.metadata.WinRTXmlDocumentation
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.metadataParameterCategoryFor
import io.github.composefluent.winrt.metadata.projectedPropertyTypeName
import io.github.composefluent.winrt.metadata.semanticHelpers
import io.github.composefluent.winrt.metadata.isWinRTGuidTypeName
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName
import com.squareup.kotlinpoet.AnnotationSpec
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
    internal val documentation: WinRTXmlDocumentation = WinRTXmlDocumentation.EMPTY,
) {
    internal fun retainsFactories(plan: KotlinTypeProjectionPlan): Boolean =
        nativeInstanceMemberDemand?.retainsFactories(plan.type.qualifiedName) != false
    internal fun retainsStaticMember(plan: KotlinTypeProjectionPlan, vararg names: String): Boolean =
        retainsNativeStaticMember(nativeStaticMemberDemand, plan.type.qualifiedName, *names)
    internal fun retainsInstanceMember(plan: KotlinTypeProjectionPlan, name: String): Boolean =
        nativeInstanceMemberDemand?.retain(plan.type.qualifiedName, name) != false

    internal var fileIids: KotlinProjectionFileIids? = null
    internal var runtimeClassRegistration: MemberName? = null
    internal var producerForType: ProjectionProducerLookup? = null
    internal var emittedStructs: Set<String>? = null
    // Redirects and mapping options belong to this renderer. Value and generic argument
    // nullability also depend on the current model, including names in declaration positions.
    internal var projectionOwner: WinRTTypeDefinition? = null
        set(value) {
            if (field !== value && (typeVariables.isNotEmpty() || (value?.genericParameterCount ?: 0) > 0)) {
                resolvedTypeNames.clear()
                callSiteRecipes?.clear()
                typeVariables = value?.projectedTypeVariables().orEmpty()
            }
            field = value
        }
    internal var typeVariables: List<TypeVariableName> = emptyList()
        private set
    internal val resolvedTypeNames = HashMap<String, ResolvedProjectionTypeName>()
    internal val callSiteRecipes = if (modulePlatformAbiCalls?.sharesTypedInputs == true) {
        HashMap<Pair<KotlinProjectionAbiTypeBinding, WinRTMetadataParameterCategory?>, KotlinProjectionCallSiteRecipePlan>()
    } else null
    internal var projectionTypesByQualifiedName: Map<String, WinRTTypeDefinition> = emptyMap()
        set(value) {
            if (field !== value) {
                resolvedTypeNames.clear()
                callSiteRecipes?.clear()
                collectionProperties = CollectionPropertyContracts(value)
            }
            field = value
        }
    internal var collectionProperties = CollectionPropertyContracts(emptyMap())
        private set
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
        documentation = documentation,
    ).also { it.producerForType = producerForType }

    /**
     * Walks the declaration shape to prepare typed ABI call sites without creating a generated
     * file or formatting a KotlinPoet FileSpec. The same render helpers are reused so collection
     * and final output cannot drift into separate ABI classification rules.
     */
    internal fun collectCallSites(plan: KotlinTypeProjectionPlan) {
        projectionTypesByQualifiedName = plan.typesByQualifiedName
        projectionOwner = plan.type
        // Inbound delegate declarations contain managed calls and annotations only. They do
        // not register outbound ABI calls; emit them once in the final projection pass.
        collectCallSitePlans(plan)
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

    fun render(plan: KotlinTypeProjectionPlan): KotlinProjectionFile = withFileIids(plan.type.name) { renderInternal(plan, renderContents = true) }

    internal fun renderStructured(plan: KotlinTypeProjectionPlan): KotlinProjectionFile =
        withFileIids(plan.type.name) { renderInternal(plan, renderContents = false) }

    private fun renderInternal(
        plan: KotlinTypeProjectionPlan,
        renderContents: Boolean,
    ): KotlinProjectionFile {
        projectionTypesByQualifiedName = plan.typesByQualifiedName
        projectionOwner = plan.type
        val file = FileSpec.builder(plan.packageName, plan.type.name)
            .addGeneratedProjectionSuppressions(atomic = true)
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
                addType(withFieldConstants(renderType(plan), plan))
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
    }

    internal fun renderInterfaceShell(plan: KotlinTypeProjectionPlan): TypeSpec {
        val builder = TypeSpec.interfaceBuilder(plan.type.name)
        applyCommonTypeShape(builder, plan)
        plan.type.implementedInterfaces.forEach { implemented ->
            builder.addSuperinterface(resolveTypeName(implemented.interfaceName))
        }
        plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedMethod)
            .filter { retainsInstanceMember(plan, it.projectedMethodName()) }.forEach { builder.addFunction(renderInterfaceMethod(plan.type.qualifiedName, it)) }
        builder.addTryOrNullFunctions()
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
        if (KotlinProjectionCompanionKind.Metadata in plan.companionKinds) {
            builder.addType(TypeSpec.companionObjectBuilder("Metadata").apply {
                appendMetadataCompanionMembers(this, plan)
            }.build())
        }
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

    // The proxy owns its primary pointer. Resolve secondary vtables on first
    // emitted use, after member filtering, for both Kotlin projection layouts.
    internal inner class InterfaceProjectionReferences(
        private val builder: TypeSpec.Builder,
        private val plan: KotlinTypeProjectionPlan,
    ) {
        private val emitted = mutableSetOf<String>()

        fun receiver(instance: String): String =
            if (instance.substringBefore('<') == plan.type.qualifiedName) "nativeObject"
            else cache(instance, plan.referenceNames.property(instance))

        fun cache(instance: String, name: String): String {
            if (emitted.add(name)) {
                builder.addObjectReferenceCacheProperty(
                    name = name,
                    type = IUNKNOWN_REFERENCE_CLASS_NAME,
                    createReference = CodeBlock.builder()
                        .addStatement(
                            "%M(nativeObject, %L)",
                            ACQUIRE_INTERFACE_REFERENCE_FUNCTION_NAME,
                            runtimeClassInterfaceIdCode(instance, plan),
                        )
                        .build(),
                )
            }
            return name
        }
    }

    internal fun KotlinTypeProjectionPlan.projectedSelfTypeName(): TypeName {
        val className = ClassName(packageName, type.name)
        return if (type.genericParameterCount == 0) {
            className
        } else {
            className.parameterizedBy(type.projectedTypeVariables())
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
        val result = methodResult(
            slotInterfaceType.qualifiedName, method,
            method.projectedKotlinReturnTypeName().substituteProjectedGenericTypeArguments(genericTypeArguments),
        )
        val invocation = renderInlineAbiInvocation(
            invokeTargetExpression = invokeTargetExpression,
            slotExpression = slotExpression,
            callPlan = callPlan,
            resultType = result,
        ) ?: error("Generator interface proxy parity failed to emit ${method.name}")
        val objectShape = closableMethodShape(slotInterfaceType, method) ?: runtimeObjectMethodShape(method)
        return FunSpec.builder(objectShape?.name ?: method.projectedMethodName())
            .addModifiers(KModifier.OVERRIDE)
            .addTypeVariables(methodVariables(method))
            .addParameters(
                objectShape?.parameters ?: method.projectedKotlinParameters().map { parameter ->
                    ParameterSpec.builder(
                        parameter.name,
                        resolveMethodType(method, parameter.typeName.substituteProjectedGenericTypeArguments(genericTypeArguments)),
                    ).build()
                },
            )
            .returns(objectShape?.returnType ?: result)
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
        val propertyType = resolvePropertyType(slotInterfaceType.qualifiedName, property, propertyTypeName)
        val builder = PropertySpec.builder(
            property.name.replaceFirstChar(Char::lowercase),
            propertyType,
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
                            resultType = propertyType,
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
        val typeName = eventType(event.delegateTypeName)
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

    internal fun collectInterfaceProxyTypes(
        plan: KotlinTypeProjectionPlan,
        genericArguments: List<WinRTTypeRef>,
    ): List<WinRTTypeDefinition> = buildList {
        val visited = hashSetOf<String>()
        fun visit(type: WinRTTypeDefinition, arguments: List<WinRTTypeRef>) {
            if (!visited.add(type.qualifiedName)) return
            type.forEachInterfaceBase(plan, arguments) { rawName, baseArguments, _ ->
                plan.typesByQualifiedName[rawName]?.let { visit(it, baseArguments) }
            }
            add(type.substituteInterfaceMembers(arguments))
        }
        visit(plan.type, genericArguments)
    }

    private var abiTypes: KotlinProjectionAbiTypes? = null

    internal fun abiTypesFor(types: Map<String, WinRTTypeDefinition>): KotlinProjectionAbiTypes =
        abiTypes?.takeIf { it.typesByQualifiedName === types }
            ?: KotlinProjectionAbiTypes(types, useWinUIXamlTypeRedirects, guidSignatureHelpers).also { abiTypes = it }

    internal fun renderAbiTypeBinding(
        typeName: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition> = emptyMap(),
        currentNamespace: String? = null,
    ): KotlinProjectionAbiTypeBinding = abiTypesFor(typesByQualifiedName).classify(typeName, currentNamespace.orEmpty())

    internal fun renderClassShell(plan: KotlinTypeProjectionPlan): TypeSpec = when {
        KotlinProjectionSpecializationKind.AttributeClass in plan.specializationKinds -> renderAttributeClassShell(plan)
        KotlinProjectionSpecializationKind.StaticClass in plan.specializationKinds -> renderStaticClassShell(plan)
        else -> renderRuntimeClassShell(plan)
    }

    internal fun renderRuntimeClassShell(plan: KotlinTypeProjectionPlan): TypeSpec =
        buildRuntimeClassShell(plan)

    internal fun runtimeClassInterfaceProjectionForwardTargets(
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

    internal fun renderAttributeClassShell(plan: KotlinTypeProjectionPlan): TypeSpec =
        buildAttributeClassShell(plan)

    internal fun renderStaticClassShell(plan: KotlinTypeProjectionPlan): TypeSpec =
        buildStaticClassShell(plan)

    internal fun renderEnumShell(plan: KotlinTypeProjectionPlan): TypeSpec =
        buildEnumShell(plan)

    internal fun renderStruct(plan: KotlinTypeProjectionPlan): TypeSpec =
        buildStruct(plan)

    internal fun renderStructMetadataCompanion(plan: KotlinTypeProjectionPlan): TypeSpec? =
        buildStructMetadataCompanion(plan)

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

    internal fun nativeStructScalarKind(typeName: String): String? {
        if (isWinRTGuidTypeName(typeName)) {
            return "GUID"
        }
        return winRTFundamentalTypeForName(typeName)?.toNativeStructScalarKindName()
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

    internal fun renderDelegate(plan: KotlinTypeProjectionPlan): TypeSpec =
        buildDelegate(plan)
}

internal fun KotlinTypeProjectionPlan.usesFusedOwner(): Boolean =
    usesUnpublishedSealedRuntimeClassFactory() &&
        activationMarshalingType == io.github.composefluent.winrt.runtime.WinRTObjectReferenceMarshalingType.Agile

internal fun TypeSpec.Builder.addFusedOwnerArguments() {
    addAnnotation(AnnotationSpec.builder(ClassName("kotlin", "OptIn"))
        .addMember("%T::class", ClassName("io.github.composefluent.winrt.runtime", "InternalWinRTApi")).build())
    addSuperclassConstructorParameter("__winrtBits")
    addSuperclassConstructorParameter("__winrtCanonical")
    addSuperclassConstructorParameter("__winrtActivation")
    addSuperclassConstructorParameter("__winrtRegisterIdentity || __winrtActivation == null")
}

internal fun FunSpec.Builder.addOwnerParameters(plan: KotlinTypeProjectionPlan): FunSpec.Builder = apply {
    val fused = plan.usesFusedOwner()
    addParameter("_inner", IINSPECTABLE_REFERENCE_CLASS_NAME.copy(nullable = fused))
    addParameter("__winrtRegisterIdentity", BOOLEAN)
    if (fused) {
        addParameter(ParameterSpec.builder("__winrtBits", Long::class).defaultValue("0L").build())
        addParameter(ParameterSpec.builder("__winrtCanonical", BOOLEAN).defaultValue("false").build())
        addParameter(ParameterSpec.builder("__winrtActivation", ACTIVATION_FACTORY_REFERENCE_CLASS_NAME.copy(nullable = true))
            .defaultValue("null").build())
    }
}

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
