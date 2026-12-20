package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.asClassName
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.runtime.IUnknownReference
import io.github.composefluent.winrt.runtime.WinRTReferenceValueAdapter
import io.github.composefluent.winrt.runtime.WinRTTypeHandle
import java.security.MessageDigest

private const val CLOSED_GENERIC_SUPPORT_PACKAGE = "io.github.composefluent.winrt.projections.support"

private fun KotlinProjectionAbiTypeBinding.requiresClosedGenericHelper(): Boolean =
    (kind == KotlinProjectionAbiValueKind.ProjectedInterface || kind == KotlinProjectionAbiValueKind.MappedKeyValuePair) &&
        typeArguments.isNotEmpty() && !containsOpenGenericShape()

internal fun KotlinProjectionAbiTypeBinding.closedGenericProjectionHelperClassName(
    supportOwnerIdentity: String?,
): ClassName? {
    if (!requiresClosedGenericHelper()) return null
    val rawName = resolvedTypeName
        .removeSuffix("?")
        .substringBefore('<')
        .substringAfterLast('.')
    val hash = MessageDigest.getInstance("SHA-256")
        .digest(closedGenericProjectionIdentity().toByteArray(Charsets.UTF_8))
        .take(8)
        .joinToString("") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0') }
    val ownerSuffix = winRTSupportOwnerIdentifierSuffix(supportOwnerIdentity)
        ?.let { suffix -> "_$suffix" }
        .orEmpty()
    return ClassName(
        CLOSED_GENERIC_SUPPORT_PACKAGE,
        "WinRTClosedProjection_${generatedLocalIdentifier("", rawName)}_${hash}$ownerSuffix",
    )
}

internal fun KotlinProjectionAbiTypeBinding.containsOpenGenericShape(): Boolean =
    kind == KotlinProjectionAbiValueKind.GenericParameter ||
        typeArguments.any(KotlinProjectionAbiTypeBinding::containsOpenGenericShape) ||
        structFieldBindings.any(KotlinProjectionAbiTypeBinding::containsOpenGenericShape) ||
        delegateInvokeShape?.let { shape ->
            shape.returnBinding.containsOpenGenericShape() ||
                shape.parameterBindings.any { parameter -> parameter.typeBinding.containsOpenGenericShape() }
        } == true

private fun KotlinProjectionAbiTypeBinding.closedGenericProjectionIdentity(): String =
    buildString {
        append(kind.name)
        append(':')
        append(resolvedTypeName.removeSuffix("?").substringBefore('<'))
        if (typeArguments.isNotEmpty()) {
            typeArguments.joinTo(this, prefix = "<", postfix = ">") { argument ->
                argument.closedGenericProjectionIdentity()
            }
        }
    }

internal fun KotlinProjectionAbiTypeBinding.hasClosedGenericProjectionHelper(
    plansByType: Map<String, KotlinTypeProjectionPlan>,
): Boolean {
    if (!requiresClosedGenericHelper()) return false
    val rawName = resolvedTypeName.removeSuffix("?").substringBefore('<')
    val plan = plansByType[rawName] ?: return false
    return plan.type.kind == WinRTTypeKind.Interface && plan.type.genericParameterCount == typeArguments.size
}

/** One closed-interface inventory per declaration set. Only the call recorder changes between passes. */
internal class KotlinClosedGenericProjections(
    private val inputs: KotlinProjectionInputs,
    private val plans: List<KotlinTypeProjectionPlan>,
    private val supportOwnerIdentity: String?,
    private val planner: KotlinProjectionPlanner? = null,
) {
    private val types = inputs.model.typesByQualifiedName
    private val slots by lazy(LazyThreadSafetyMode.NONE) { projectedSlotLiteralMap(plans) }
    private val entries by lazy(LazyThreadSafetyMode.NONE) {
        val abiTypes = planner?.abiTypesFor(types) ?: KotlinProjectionAbiTypes(types, false, inputs.helpers)
        val plansByType = plans.associateBy { it.type.qualifiedName }
        inputs.instantiations.asSequence().mapNotNull { instantiation ->
            val definition = instantiation.definitionType?.takeIf { it.kind == WinRTTypeKind.Interface }
                ?: return@mapNotNull null
            val plan = plansByType[definition.qualifiedName] ?: return@mapNotNull null
            val binding = abiTypes.classify(instantiation.type.typeName, definition.namespace)
            val helper = binding.closedGenericProjectionHelperClassName(supportOwnerIdentity) ?: return@mapNotNull null
            ClosedGenericProjection(plan, binding, instantiation.genericArguments, helper)
        }.distinctBy { it.helperClass }.sortedBy { it.helperClass.simpleName }.toList()
    }

    private fun renderer(calls: KotlinModulePlatformAbiCallSupport?) = KotlinProjectionRenderer(
        useInterfaceProjectionArtifacts = true,
        suppressProjectedMemberSlotConstants = true,
        projectedSlotLiterals = slots,
        modulePlatformAbiCalls = calls,
        supportOwnerIdentity = supportOwnerIdentity,
    ).also { it.projectionTypesByQualifiedName = types }

    fun collect(calls: KotlinModulePlatformAbiCallSupport) {
        if (entries.isEmpty()) return
        val renderer = renderer(calls)
        for (entry in entries) {
            if (entry.mappedAdapter != null) continue
            renderer.collectInterfaceNativeProjectionCallSites(
                plan = entry.plan,
                genericArguments = entry.genericArguments,
                genericTypeArguments = entry.binding.typeArguments,
                interfaceInstanceName = entry.binding.typeName.removeSuffix("?"),
            )
        }
    }

    fun render(calls: KotlinModulePlatformAbiCallSupport?): List<KotlinProjectionFile> {
        if (entries.isEmpty()) return emptyList()
        val renderer = renderer(calls)
        val filePrefix = buildString {
            append("WinRTClosedGenericProjectionHelper")
            winRTSupportOwnerIdentifierSuffix(supportOwnerIdentity)?.let { suffix -> append('_').append(suffix) }
        }
        return entries.chunked(96).mapIndexed { index, chunk ->
            val fileName = "${filePrefix}_${index.toString().padStart(3, '0')}"
            FileSpec.builder(CLOSED_GENERIC_SUPPORT_PACKAGE, fileName)
                .addGeneratedProjectionSuppressions()
                .addGeneratedProjectionAtomicOptIn()
                .addFileComment("Metadata-composed closed generic projection helpers.")
                .apply { chunk.forEach { addType(renderer.renderClosedGenericProjectionHelper(it)) } }
                .build()
                .projectionFile()
        }
    }
}

private class ClosedGenericProjection(
    val plan: KotlinTypeProjectionPlan,
    val binding: KotlinProjectionAbiTypeBinding,
    val genericArguments: List<WinRTTypeRef>,
    val helperClass: ClassName,
) {
    val mappedAdapter = listOf(binding.resolvedTypeName, binding.typeName)
        .asSequence()
        .map { typeName -> typeName.removeSuffix("?").substringBefore('<') }
        .mapNotNull(::mappedTypeByAbiName)
        .mapNotNull(KotlinProjectionMappedType::closedGenericAdapter)
        .firstOrNull()
}

private fun KotlinProjectionRenderer.renderClosedGenericProjectionHelper(entry: ClosedGenericProjection): TypeSpec {
    val binding = entry.binding
    val helperClass = entry.helperClass
    val mappedAdapter = entry.mappedAdapter
    val projectedType = resolveValueTypeName(binding).copy(nullable = false)
    val typeSignature = abiTypeSignature(binding)
        ?: error("Closed generic projection '${binding.typeName}' has no parameterized WinRT signature.")
    val interfaceId = binding.closedTypeHandleIid()?.let {
        CodeBlock.of("%T(%S)", GUID_CLASS_NAME, it.toString())
    } ?: CodeBlock.of("%T.createFromSignature(%L)", PARAMETERIZED_INTERFACE_ID_CLASS_NAME, typeSignature)
    val mappedAdapterArguments = mappedAdapter?.let { adapter ->
        require(binding.typeArguments.size == adapter.typeArgumentCount) {
            "Mapped closed generic '${binding.typeName}' requires ${adapter.typeArgumentCount} type arguments."
        }
        binding.typeArguments.map { argument ->
            collectionReferenceAdapterCode(argument, hoistMetadata = true)
                ?: error("Mapped closed generic '${binding.typeName}' has no reference adapter for ${argument.typeName}.")
        }
    }.orEmpty()
    mappedAdapterArguments.forEach { modulePlatformAbiCalls?.retainMetadataReference(it) }
    val mappedAdapterArgumentCode = CodeBlock.builder()
        .apply { mappedAdapterArguments.forEach { argument -> add(", %L", argument) } }
        .build()
    val nativeProjection = if (mappedAdapter == null) {
        renderClosedInterfaceNativeProjection(
            plan = entry.plan,
            projectedType = projectedType,
            interfaceInstanceName = binding.typeName.removeSuffix("?"),
            genericArguments = entry.genericArguments,
            genericTypeArguments = binding.typeArguments,
            primaryTypeHandleExpression = CodeBlock.of("%T.TYPE_HANDLE", helperClass),
        )
    } else {
        null
    }

    val isMappedKeyValuePair = binding.kind == KotlinProjectionAbiValueKind.MappedKeyValuePair
    val entrySnapshot = if (isMappedKeyValuePair) {
        val keyType = resolveValueTypeName(binding.typeArguments[0])
        val valueType = resolveValueTypeName(binding.typeArguments[1])
        TypeSpec.classBuilder("EntrySnapshot")
            .addModifiers(KModifier.PRIVATE, KModifier.DATA)
            .primaryConstructor(
                FunSpec.constructorBuilder()
                    .addParameter("key", keyType)
                    .addParameter("value", valueType)
                    .build(),
            )
            .addSuperinterface(projectedType)
            .addProperty(
                PropertySpec.builder("key", keyType)
                    .addModifiers(KModifier.OVERRIDE)
                    .initializer("key")
                    .build(),
            )
            .addProperty(
                PropertySpec.builder("value", valueType)
                    .addModifiers(KModifier.OVERRIDE)
                    .initializer("value")
                    .build(),
            )
            .build()
    } else {
        null
    }

    return TypeSpec.objectBuilder(helperClass.simpleName)
        .addModifiers(KModifier.INTERNAL)
        .addProperty(
            PropertySpec.builder("TYPE_HANDLE", WinRTTypeHandle::class.asClassName())
                .addModifiers(KModifier.INTERNAL)
                .initializer(
                    "%T(%S, %L)",
                    WinRTTypeHandle::class,
                    binding.typeName.removeSuffix("?"),
                    interfaceId,
                )
                .build(),
        )
        .addFunction(
            FunSpec.builder("wrap")
                .addModifiers(KModifier.INTERNAL)
                .addParameter("instance", IUnknownReference::class)
                .returns(projectedType)
                .addCode(
                    if (mappedAdapter == null) {
                        CodeBlock.of("return NativeProjection(instance)\n")
                    } else {
                        CodeBlock.of(
                            "return %T.%L(instance%L)\n",
                            mappedAdapter.runtimeProjectionClassName,
                            mappedAdapter.fromReferenceFunctionName,
                            mappedAdapterArgumentCode,
                        )
                    },
                )
                .build(),
        )
        .apply {
            if (isMappedKeyValuePair) {
                addFunction(
                    FunSpec.builder("fromAbi")
                        .addModifiers(KModifier.INTERNAL)
                        .addParameter("instance", RAW_ADDRESS_CLASS_NAME)
                        .returns(projectedType)
                        .addCode(
                            "require(!%T.isNull(instance)) { %S }\n" +
                                "return %T(instance.asRawComPtr(), TYPE_HANDLE.interfaceId, preventReleaseOnDispose = true).use { __reference ->\n" +
                                "  val __projection = NativeProjection(__reference)\n" +
                                "  EntrySnapshot(__projection.key, __projection.value)\n" +
                                "}\n",
                            PLATFORM_ABI_CLASS_NAME,
                            "IKeyValuePair ABI reference cannot be null.",
                            IUNKNOWN_REFERENCE_CLASS_NAME,
                        )
                        .build(),
                )
                addFunction(
                    FunSpec.builder("disposeAbi")
                        .addModifiers(KModifier.INTERNAL)
                        .addParameter("instance", RAW_ADDRESS_CLASS_NAME)
                        .addCode(
                            "if (!%T.isNull(instance)) %T(instance.asRawComPtr(), TYPE_HANDLE.interfaceId).close()\n",
                            PLATFORM_ABI_CLASS_NAME,
                            IUNKNOWN_REFERENCE_CLASS_NAME,
                        )
                        .build(),
                )
                addType(requireNotNull(entrySnapshot))
            } else {
                addProperty(
                    PropertySpec.builder(
                        "referenceValueAdapter",
                        WinRTReferenceValueAdapter::class.asClassName().parameterizedBy(projectedType),
                    )
                        .addModifiers(KModifier.INTERNAL)
                        .initializer(
                            if (mappedAdapter == null) {
                                CodeBlock.of(
                                    "%T.generatedInterface(%T::class, %S, %L, TYPE_HANDLE, ::wrap)",
                                    WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME,
                                    resolveTypeName(binding.resolvedTypeName.substringBefore('<')),
                                    binding.typeName.removeSuffix("?"), typeSignature,
                                )
                            } else {
                                CodeBlock.of(
                                    "%T.%L(%S, %L, TYPE_HANDLE.interfaceId%L)",
                                    mappedAdapter.runtimeProjectionClassName,
                                    mappedAdapter.referenceAdapterFunctionName,
                                    binding.typeName.removeSuffix("?"),
                                    typeSignature,
                                    mappedAdapterArgumentCode,
                                )
                            },
                        )
                        .build(),
                )
            }
        }
        .apply { nativeProjection?.let(::addType) }
        .build()
}
