package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import io.github.composefluent.winrt.metadata.isWinRTFundamentalTypeName
import io.github.composefluent.winrt.metadata.guidSignatureFragment
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.WinRTCollectionInterfaceIds
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.WinRTTypeSignature

/**
 * Hoists an immutable expression which was composed from closed WinMD facts into the generated
 * module helper. The module support object owns the cache; CallSite annotations remain semantic
 * metadata only and never carry this expression or its implementation recipe.
 */
internal fun KotlinProjectionRenderer.hoistModuleMetadata(
    identity: String,
    type: TypeName,
    initializer: CodeBlock,
    deferredInitialization: Boolean = false,
): CodeBlock = modulePlatformAbiCalls?.registerMetadataExpression(
    identity = identity,
    type = type,
    initializer = initializer,
    deferredInitialization = deferredInitialization,
) ?: initializer

internal fun KotlinProjectionAbiTypeBinding.moduleMetadataIdentity(prefix: String): String =
    "$prefix|${canonicalCallSiteTypeSignature()}"

/** CsWinRT's closed generic PIID is a metadata constant shared by the ABI owner and its facade. */
internal fun parameterizedProjectionSignature(genericIid: Guid, vararg arguments: String): String =
    buildString {
        append("pinterface(")
        append(WinRTTypeSignature.guid(genericIid).render())
        arguments.forEach { append(';').append(it) }
        append(')')
    }

/** A standalone projection has no module helper. Keep its closed IIDs private to its source file. */
internal class KotlinProjectionFileIids(private val owner: String) {
    val properties = linkedMapOf<Guid, PropertySpec>()

    fun reference(iid: Guid, initializer: CodeBlock): CodeBlock {
        val field = properties.getOrPut(iid) {
            PropertySpec.builder("__${owner}_iid_${iid.value.replace("-", "")}", GUID_CLASS_NAME, KModifier.PRIVATE)
                .initializer(initializer)
                .build()
        }
        return CodeBlock.of("%N", field)
    }
}

internal inline fun <T> KotlinProjectionRenderer.withFileIids(owner: String, render: () -> T): T {
    if (modulePlatformAbiCalls?.sharesTypedInputs == true) return render()
    val previous = fileIids
    fileIids = KotlinProjectionFileIids(owner)
    return try { render() } finally { fileIids = previous }
}

// A mapped argument may have a projection-owned signature different from its WinMD definition
// (such as IKeyValuePair inside IIterator). Leave those arguments to abiTypeSignature.
private fun KotlinProjectionAbiTypeBinding.hasUnmappedIidArgument(): Boolean =
    isWinRTFundamentalTypeName(typeName) || kind == KotlinProjectionAbiValueKind.Object ||
        kind == KotlinProjectionAbiValueKind.GuidValue || hasGeneratedRuntimeClassSignature() ||
        (kind == KotlinProjectionAbiValueKind.ProjectedInterface && customObjectAbi(this) == null &&
            typeArguments.all { it.hasUnmappedIidArgument() })

// A metadata IID is safe to embed only if every argument has the same signature
// in the generated projection, including mapped interfaces and value layouts.
internal fun KotlinProjectionAbiTypeBinding.verifiedClosedIid(): Guid? {
    if (typeArguments.isEmpty()) return null
    return projectedSignature()?.let(ParameterizedInterfaceId::createFromSignature)
}

internal fun KotlinProjectionAbiTypeBinding.runtimeClassSignatureIid(): Guid? = customObjectAbi(this)?.interfaceId ?: interfaceId

private fun KotlinProjectionAbiTypeBinding.projectedSignature(): String? {
    val signature = guidSignature ?: return null
    if (kind == KotlinProjectionAbiValueKind.Enum) {
        val underlying = winRTFundamentalTypeForName(enumUnderlyingType?.name ?: "Int32") ?: return null
        return signature.takeIf { it == "enum($resolvedTypeName;${underlying.guidSignatureFragment()})" }
    }
    if (kind == KotlinProjectionAbiValueKind.Struct) {
        if (structFieldBindings.isEmpty()) return null
        val fields = structFieldBindings.map { it.projectedSignature() ?: return null }
        return signature.takeIf { it == "struct($resolvedTypeName;${fields.joinToString(";")})" }
    }
    if (typeArguments.isEmpty()) {
        val projected = when (kind) {
            KotlinProjectionAbiValueKind.Object -> WinRTTypeSignature.object_().render()
            KotlinProjectionAbiValueKind.GuidValue -> WinRTTypeSignature.guidValue().render()
            KotlinProjectionAbiValueKind.ProjectedInterface ->
                interfaceId?.takeIf { customObjectAbi(this) == null }?.let { WinRTTypeSignature.guid(it).render() }
            KotlinProjectionAbiValueKind.ProjectedRuntimeClass ->
                runtimeClassSignatureIid()?.let { WinRTTypeSignature.runtimeClass(resolvedTypeName, WinRTTypeSignature.guid(it)).render() }
            else -> winRTFundamentalTypeForName(typeName)?.takeIf { it.toProjectionAbiValueKind() == kind }?.guidSignatureFragment()
        }
        return signature.takeIf { it == projected }
    }
    val generic = when (kind) {
        KotlinProjectionAbiValueKind.ProjectedInterface -> interfaceId?.takeIf { customObjectAbi(this) == null }
        KotlinProjectionAbiValueKind.Delegate -> interfaceId?.takeIf { it == delegateInvokeShape?.interfaceId }
        KotlinProjectionAbiValueKind.Reference, KotlinProjectionAbiValueKind.ReferenceArray ->
            interfaceId?.takeIf { typeArguments.size == 1 }
        else -> (mappedSignature as? MappedInterfaceSignature.Collection)?.takeIf { it.roles.size == typeArguments.size }?.iid
    } ?: return null
    val arguments = typeArguments.map { it.projectedSignature() ?: return null }
    return signature.takeIf { it == parameterizedProjectionSignature(generic, *arguments.toTypedArray()) }
}

// The generated class adapter uses the WinMD class name and its default interface GUID.
// A parameterized default interface or custom projection has a different signature recipe.
private fun KotlinProjectionAbiTypeBinding.hasGeneratedRuntimeClassSignature(): Boolean {
    if (kind != KotlinProjectionAbiValueKind.ProjectedRuntimeClass || customObjectAbi(this) != null || typeArguments.isNotEmpty()) return false
    val iid = interfaceId ?: return false
    val signature = guidSignature ?: return false
    return signature.startsWith("rc(") && signature.substringAfter(';') == WinRTTypeSignature.guid(iid).render() + ")"
}

internal fun closedVectorSignature(genericIid: Guid, element: KotlinProjectionAbiTypeBinding): String? {
    if (!element.hasUnmappedIidArgument()) return null
    // Direct and generic-substituted bindings for the same WinRT primitive share one ABI reader.
    val signature = when (element.kind) {
        KotlinProjectionAbiValueKind.Object -> WinRTTypeSignature.object_().render()
        else -> element.guidSignature ?: winRTFundamentalTypeForName(element.typeName)?.guidSignatureFragment()
    } ?: return null
    return parameterizedProjectionSignature(genericIid, signature)
}

internal fun KotlinProjectionRenderer.closedVectorViewInterfaceId(element: KotlinProjectionAbiTypeBinding): CodeBlock? =
    closedVectorSignature(WinRTCollectionInterfaceIds.iVectorView, element)?.let(::closedProjectionIid)

internal fun KotlinProjectionRenderer.closedMapInterfaceId(
    genericIid: Guid,
    key: KotlinProjectionAbiTypeBinding,
    value: KotlinProjectionAbiTypeBinding,
): CodeBlock? {
    val signature = closedMapSignature(genericIid, key, value) ?: return null
    return hoistClosedProjectionIid(signature)
}

private fun closedMapSignature(genericIid: Guid, key: KotlinProjectionAbiTypeBinding, value: KotlinProjectionAbiTypeBinding): String? {
    if (!key.hasUnmappedIidArgument() || !value.hasUnmappedIidArgument()) return null
    return parameterizedProjectionSignature(genericIid, key.guidSignature ?: return null, value.guidSignature ?: return null)
}

internal fun KotlinProjectionRenderer.closedMapIterationArguments(binding: KotlinProjectionAbiTypeBinding): List<CodeBlock> {
    val entry = closedMapSignature(WinRTCollectionInterfaceIds.iKeyValuePair, binding.typeArguments[0], binding.typeArguments[1])
        ?: return emptyList()
    return listOf(WinRTCollectionInterfaceIds.iIterable, WinRTCollectionInterfaceIds.iIterator).map { iid ->
        closedProjectionIid(parameterizedProjectionSignature(iid, entry))
    }
}

// A codec may be discarded after planning. Only callers emitting a reference outside
// a codec should retain its metadata independently of the codec dependency graph.
internal fun KotlinProjectionRenderer.retainProjectionMetadata(expression: CodeBlock): CodeBlock {
    modulePlatformAbiCalls?.retainMetadataReference(expression)
    return expression
}

internal fun KotlinProjectionRenderer.hoistClosedProjectionIid(signature: String): CodeBlock =
    retainProjectionMetadata(closedProjectionIid(signature))

internal fun KotlinProjectionRenderer.closedProjectionIid(signature: String): CodeBlock =
    projectionIid(ParameterizedInterfaceId.createFromSignature(signature), signature)

internal fun KotlinProjectionRenderer.hoistProjectionIid(iid: Guid): CodeBlock =
    retainProjectionMetadata(projectionIid(iid, iid.toString()))

internal fun Guid.literal(): CodeBlock = CodeBlock.of("%T(%S)", GUID_CLASS_NAME, toString())

private fun KotlinProjectionRenderer.projectionIid(iid: Guid, key: String): CodeBlock {
    val support = modulePlatformAbiCalls
    if (support?.sharesTypedInputs == true) return support.registerClosedIid("closed-interface-id|$key", iid)
    val initializer = iid.literal()
    return fileIids?.reference(iid, initializer) ?: initializer
}

internal fun KotlinProjectionRenderer.closedInterfaceIdOrDynamic(
    binding: KotlinProjectionAbiTypeBinding,
    signature: CodeBlock,
): CodeBlock {
    // A projected interface's ABI IID comes from its own WinMD definition; a mapped
    // interface instead follows its projection contract (for example IMap versus IMapView).
    if (binding.kind == KotlinProjectionAbiValueKind.ProjectedInterface && customObjectAbi(binding) == null &&
        binding.typeArguments.isNotEmpty() && binding.typeArguments.all { it.hasUnmappedIidArgument() }
    ) {
        binding.guidSignature?.takeIf { it.startsWith("pinterface(") }?.let { return hoistClosedProjectionIid(it) }
    }
    val genericIid = when (binding.kind) {
        KotlinProjectionAbiValueKind.MappedMap -> WinRTCollectionInterfaceIds.iMap
        KotlinProjectionAbiValueKind.MappedMapView -> WinRTCollectionInterfaceIds.iMapView
        else -> null
    }
    if (genericIid != null && binding.typeArguments.size == 2) {
        closedMapInterfaceId(genericIid, binding.typeArguments[0], binding.typeArguments[1])?.let { return it }
    }
    return CodeBlock.of("%T.createFromSignature(%L)", PARAMETERIZED_INTERFACE_ID_CLASS_NAME, signature)
}
