package io.github.composefluent.winrt.projections.generator


import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.WildcardTypeName
import com.squareup.kotlinpoet.asClassName

internal fun KotlinProjectionRenderer.addMutableCollectionForwardMembers(
    builder: TypeSpec.Builder,
    binding: KotlinProjectionMutableCollectionBinding,
) {
    when (binding.kind) {
        KotlinProjectionMutableCollectionKind.Vector -> addMutableListForwardMembers(builder, binding)
        KotlinProjectionMutableCollectionKind.Map -> addMutableMapForwardMembers(builder, binding)
    }
}

internal fun KotlinProjectionMutableCollectionBinding.covers(
    readOnlyBinding: KotlinProjectionReadOnlyCollectionBinding,
): Boolean = when (kind) {
    KotlinProjectionMutableCollectionKind.Vector ->
        readOnlyBinding.kind in setOf(KotlinProjectionReadOnlyCollectionKind.Iterable, KotlinProjectionReadOnlyCollectionKind.VectorView)
    KotlinProjectionMutableCollectionKind.Map ->
        readOnlyBinding.kind == KotlinProjectionReadOnlyCollectionKind.MapView
}

internal fun KotlinProjectionRenderer.addReadOnlyCollectionForwardMembers(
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

private fun KotlinProjectionRenderer.addMutableListForwardMembers(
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

private fun KotlinProjectionRenderer.addMutableMapForwardMembers(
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

internal fun KotlinProjectionRenderer.mapIterableType(binding: KotlinProjectionMutableCollectionBinding): TypeName {
    val keyType = resolveValueTypeName(requireNotNull(binding.keyBinding))
    val valueType = resolveValueTypeName(requireNotNull(binding.valueBinding))
    return Iterable::class.asClassName().parameterizedBy(Map.Entry::class.asClassName().parameterizedBy(keyType, valueType))
}

internal val KotlinTypeProjectionPlan.usesMappedDataErrorInfoAugmentation: Boolean
    get() = requiredInterfaceAugmentationDescriptor?.mappedAugmentationMembers.orEmpty().contains("INotifyDataErrorInfo")

internal val KotlinTypeProjectionPlan.usesMappedPropertyChangedAugmentation: Boolean
    get() = requiredInterfaceAugmentationDescriptor?.mappedAugmentationMembers.orEmpty().contains("INotifyPropertyChanged")

private val KotlinTypeProjectionPlan.usesWindowsUiXamlNamespace: Boolean
    get() = type.qualifiedName.startsWith("Windows.UI.Xaml.")

internal val KotlinTypeProjectionPlan.dataErrorInfoClassName: ClassName
    get() = if (usesWindowsUiXamlNamespace) WUX_DATA_ERROR_INFO_CLASS_NAME else MUX_DATA_ERROR_INFO_CLASS_NAME

private val KotlinTypeProjectionPlan.dataErrorsChangedHandlerClassName: ClassName
    get() = if (usesWindowsUiXamlNamespace) WUX_DATA_ERRORS_CHANGED_HANDLER_CLASS_NAME else MUX_DATA_ERRORS_CHANGED_HANDLER_CLASS_NAME

internal val KotlinTypeProjectionPlan.propertyChangedNotifierClassName: ClassName
    get() = if (usesWindowsUiXamlNamespace) WUX_PROPERTY_CHANGED_NOTIFIER_CLASS_NAME else MUX_PROPERTY_CHANGED_NOTIFIER_CLASS_NAME

private val KotlinTypeProjectionPlan.propertyChangedHandlerClassName: ClassName
    get() = if (usesWindowsUiXamlNamespace) WUX_PROPERTY_CHANGED_HANDLER_CLASS_NAME else MUX_PROPERTY_CHANGED_HANDLER_CLASS_NAME

internal fun KotlinProjectionRenderer.addMappedDataErrorInfoForwardMembers(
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

internal fun KotlinProjectionRenderer.addMappedPropertyChangedForwardMembers(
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

internal data class RequiredIteratorBinding(
    val elementBinding: KotlinProjectionAbiTypeBinding,
    val ownerCachePropertyName: String,
)

private val requiredIteratorMemberNames = setOf("Current", "HasCurrent", "MoveNext")

internal fun Set<String>.suppressIteratorMembers(iterator: RequiredIteratorBinding?): Set<String> =
    if (iterator != null) this + requiredIteratorMemberNames else this

internal fun KotlinProjectionRenderer.requiredIteratorBinding(
    plan: KotlinTypeProjectionPlan,
    interfaces: List<RequiredForwardInterfaceType>,
): RequiredIteratorBinding? =
    interfaces
        .firstOrNull { required ->
            mappedTypeByAbiName(required.interfaceName.substringBefore('<').removeSuffix("?"))?.isIterator == true &&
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
                        ownerCachePropertyName = plan.ownerCachePropertyName(required.interfaceName),
                    )
                }
        }

internal fun KotlinProjectionRenderer.addRequiredIteratorForwardMembers(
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

private fun KotlinProjectionRenderer.requiredInterfaceCacheBindings(
    plan: KotlinTypeProjectionPlan,
    interfaces: List<RequiredForwardInterfaceType>,
): List<KotlinProjectionInterfaceBinding> {
    if (interfaces.isEmpty()) return emptyList()
    val existingCacheNames = buildSet {
        plan.defaultInterfaceName?.let(::add)
        plan.implementedInterfaceBindings.mapTo(this) { it.qualifiedName }
    }
    return interfaces
        .filterNot { required ->
            val mappedType = mappedTypeByAbiName(required.interfaceName.substringBefore('<').removeSuffix("?"))
            mappedType?.descriptionName == "INotifyDataErrorInfo" ||
                mappedType?.descriptionName == "INotifyPropertyChanged" ||
                mappedType?.descriptionName == "IClosable" ||
                mappedType?.isBindableCollectionMapping() == true
        }
        .filterNot { required -> required.interfaceName in existingCacheNames }
        .map { required ->
            KotlinProjectionInterfaceBinding(
                qualifiedName = required.interfaceName,
                iid = required.type.iid,
            )
        }
}

internal fun KotlinProjectionRenderer.addRuntimeClassOwnerCaches(
    builder: TypeSpec.Builder,
    plan: KotlinTypeProjectionPlan,
    interfaces: List<RequiredForwardInterfaceType>,
    hasDefaultReference: Boolean,
    implemented: List<KotlinProjectionInterfaceBinding>,
) {
    val emitted = implemented.mapTo(mutableSetOf()) { plan.referenceNames.property(it.qualifiedName) }
    if (hasDefaultReference) emitted.add("_defaultInterface")

    fun addCache(name: String, owner: String, slot: String? = null) {
        if (!emitted.add(name)) return
        val target = if (slot != null && plan.composableFactoryBindings.isNotEmpty() &&
            plan.isOverridableRuntimeClassInterface(slot)
        ) {
            "winRTComposableObjectReference?.inner ?: nativeObject"
        } else {
            "nativeObject"
        }
        builder.addObjectReferenceCacheProperty(
            name = name,
            type = IUNKNOWN_REFERENCE_CLASS_NAME,
            createReference = CodeBlock.builder()
                .addStatement("Metadata.acquireInterface(%L, %L)", target, runtimeClassInterfaceIdCode(owner, plan))
                .build(),
        )
    }

    // A collection and an ordinary member can refer to the same required interface.
    // Publish each cache once, in the same order as the corresponding declarations.
    for (binding in requiredInterfaceCacheBindings(plan, interfaces)) {
        if (binding.iid != null && !isRuntimeOwnedMappedTypeName(binding.qualifiedName)) {
            addCache(plan.referenceNames.property(binding.qualifiedName), binding.qualifiedName)
        }
    }
    for (binding in collectionSlotBindings(plan.mutableCollectionBindings, plan.readOnlyCollectionBindings)) {
        addCache(binding.ownerCachePropertyName, binding.slotInterfaceInstanceName)
    }
    for (binding in plan.instanceMemberBindings) {
        if (binding.ownerCachePropertyName != "nativeObject") {
            addCache(binding.ownerCachePropertyName, binding.ownerInterfaceQualifiedName, binding.slotInterfaceQualifiedName)
        }
    }
}
