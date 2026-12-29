package io.github.composefluent.winrt.projections.generator


import io.github.composefluent.winrt.metadata.WinRTAbiMarshalerPlanDescriptor
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition

internal fun KotlinProjectionRenderer.collectCallSitePlans(plan: KotlinTypeProjectionPlan) {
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

internal fun KotlinProjectionRenderer.collectBindingCallSite(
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

private fun KotlinProjectionRenderer.collectDelegateCallSite(invokeShape: KotlinProjectionDelegateInvokeShape) {
    buildAbiCallPlan(
        returnBinding = invokeShape.returnBinding,
        parameterBindings = invokeShape.parameterBindings,
    )?.let { callPlan -> collectCallSite(callPlan) }
}

private fun KotlinProjectionRenderer.collectInterfaceCallSites(plan: KotlinTypeProjectionPlan) {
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

private fun KotlinProjectionRenderer.collectClassCallSites(plan: KotlinTypeProjectionPlan) {
    val mappedCollectionMemberNames = mappedCollectionMemberNames(plan)
    plan.mutableCollectionBindings.forEach(::renderMutableCollectionDelegateInitializer)
    plan.readOnlyCollectionBindings
        .filterNot { readOnlyBinding ->
            plan.mutableCollectionBindings.any { mutableBinding -> mutableBinding.covers(readOnlyBinding) }
        }
        .forEach(::renderReadOnlyCollectionDelegateInitializer)

    val interfaces = plan.requiredForwardInterfaces()
    val iterator = requiredIteratorBinding(plan, interfaces)
    collectRequiredInterfaceForwardCallSites(plan, interfaces, mappedCollectionMemberNames.suppressIteratorMembers(iterator))

    forEachRuntimeMethod(plan, mappedCollectionMemberNames) { method, binding ->
        if (runtimeClassForwardTarget(plan, binding) == null) {
            prepareBoundMethodCall(plan, method)?.second?.let(::collectCallSite)
        }
    }
    forEachRuntimeProperty(plan, mappedCollectionMemberNames) { property ->
        if (runtimeClassPropertyForwardTarget(plan, property) == null) {
            prepareBoundPropertyCalls(plan, property).forEach { (_, callPlan) -> collectCallSite(callPlan) }
        }
    }

    val staticMethods = plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedStaticMethod)
    val staticProperties = plan.type.properties.filter { it.isStatic }
    mergedStaticMethods(plan, staticMethods).filter { retainsStaticMember(plan, it.projectedMethodName()) }
        .filterNot { isActivationFactoryCreateMethod(plan, it) }.forEach { method ->
        plan.staticMethodBinding(method)?.let { collectCallSite(prepareBoundStaticInvocation(it)) }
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

private fun KotlinProjectionRenderer.collectNativeProjectionCloseCallSite() {
    val callPlan = requireAbiCallPlan(
        bindingName = "Windows.Foundation.IClosable.Close",
        returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
        parameterBindings = emptyList(),
    )
    collectCallSite(callPlan)
}
