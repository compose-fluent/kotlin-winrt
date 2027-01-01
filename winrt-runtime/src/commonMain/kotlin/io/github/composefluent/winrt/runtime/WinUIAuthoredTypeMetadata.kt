package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

/**
 * Type identity for code-created authored controls. CsWinRT supplies the CCW identity;
 * the Windows XAML compiler normally supplies IXamlType's FullName/UnderlyingType/BaseType.
 * Without that second contract WinUI MetadataAPI::GetClassInfoFromObject_Helper falls
 * back to the internal Control type for derived WinUI controls such as SelectorBarItem.
 * Generated definitions optionally supply activation and custom member accessors.
 * Metadata generation and markup interpretation remain compiler responsibilities.
 */
internal object WinUIAuthoredTypeMetadata {
    // The SDK provider can omit the framework base, leaving only our system stub.
    private fun isMarkupExtensionBase(name: String) =
        name == "Microsoft.UI.Xaml.Markup.MarkupExtension" || name == "Windows.UI.Xaml.Markup.MarkupExtension"

    private data class Type(val type: KClass<*>, val name: String, val baseName: String)
    private val types = ConcurrentCacheMap<String, Type>()
    private val definitions = ConcurrentCacheMap<String, WinUIXamlTypeDefinition>()
    private val definitionsByType = ConcurrentCacheMap<KClass<*>, WinUIXamlTypeDefinition>()
    private val accessorDefinitions = ConcurrentCacheMap<String, WinUIXamlTypeDefinition>()
    private val projectedDefinitions = ConcurrentCacheMap<String, Unit>()
    private val valueTypeDefinitions = ConcurrentCacheMap<String, WinUIXamlValueTypeDefinition>()
    private data class EnumType(val type: KClass<*>, val parse: (String) -> Any)
    private val enumTypes = ConcurrentCacheMap<String, EnumType>()

    fun registerEnum(type: KClass<*>, name: String, parse: (String) -> Any) {
        enumTypes.putIfAbsent(name, EnumType(type, parse))
    }

    /** CSharpPagePass2.GetStringToThing invokes application CreateFromString
     * factories and enum parsers before falling back to the SDK converter. */
    fun literalParser(type: KClass<*>): ((String) -> Any)? =
        definitionsByType[type]?.createFromString ?: enumTypes.values.firstOrNull { it.type == type }?.parse

    internal fun designDefinition(name: String): WinUIXamlTypeDefinition? = definitions[name]

    fun registerDefinition(definition: WinUIXamlTypeDefinition) {
        definitions.putIfAbsent(definition.name, definition)
        definitionsByType.putIfAbsent(definition.type, definition)
        definition.valueTypes.forEach(::registerValueType)
        definition.members.values.forEach { member ->
            member.valueTypes.forEach(::registerValueType)
            member.collection?.let {
                registerValueType(WinUIXamlValueTypeDefinition(member.typeName, it.type,
                    itemTypeName = it.itemTypeName, itemType = it.itemType, addToVector = it.add))
            }
            member.dictionary?.let {
                registerValueType(WinUIXamlValueTypeDefinition(member.typeName, it.type,
                    itemTypeName = it.itemTypeName, itemType = it.itemType,
                    keyTypeName = it.keyTypeName, keyType = it.keyType, addToMap = it.add))
            }
        }
    }

    fun registerProjectedDefinition(definition: WinUIXamlTypeDefinition) {
        projectedDefinitions.putIfAbsent(definition.name, Unit)
        register(definition.type, definition.name, definition.baseName)
        registerDefinition(definition)
    }

    /** Development accessors do not advertise SDK classes as authored XAML types. */
    internal fun registerPropertyAccessors(definition: WinUIXamlTypeDefinition) {
        accessorDefinitions.putIfAbsent(definition.name, definition)
        definitionsByType.putIfAbsent(definition.type, definition)
    }

    fun tryCreateAuthored(name: String, resolveType: (String) -> RawAddress): RawAddress =
        if (projectedDefinitions[name] != null) PlatformAbi.nullPointer else tryCreate(name, resolveType)

    private fun registerValueType(definition: WinUIXamlValueTypeDefinition) {
        valueTypeDefinitions.putIfAbsent(definition.name, definition)
        TypeNameSupport.registerProjectionType(definition.type, definition.name)
    }

    fun register(type: KClass<*>, name: String, baseName: String) {
        require(name != baseName) { "An authored type cannot derive from itself: $name" }
        types.putIfAbsent(name, Type(type, name, baseName))
    }

    /** Exact generated XAML identity; development accessors alone do not define a type. */
    fun registeredTypeName(source: Any): String? = definitionsByType[source::class]
        ?.takeIf { definitions[it.name]?.type == source::class }?.name

    fun clearForTests() {
        types.clear(); definitions.clear(); definitionsByType.clear(); valueTypeDefinitions.clear(); enumTypes.clear()
        projectedDefinitions.clear(); accessorDefinitions.clear()
    }

    /** Reuses generated accessors for CsWinRT's source-generated ICustomProperty path.
     * No reflection or platform-specific property discovery is required. */
    fun customProperty(source: Any, name: String): microsoft.ui.xaml.data.ICustomProperty? {
        val member = memberDefinition(source, name) ?: return null
        return WinRTBindableCustomProperty(
            canRead = true, canWrite = member.set != null, name = name, type = member.type,
            getValueCallback = { member.get(requireNotNull(it)) },
            setValueCallback = member.set?.let { setter -> { target, value -> setter(requireNotNull(target), value) } },
        )
    }

    internal fun memberDefinition(source: Any, name: String): WinUIXamlMemberDefinition? {
        if ('.' in name) {
            val owner = name.substringBeforeLast('.')
            val members = (accessorDefinitions[owner] ?: definitions[owner])?.members ?: return null
            return (members[name] ?: members[name.substringAfterLast('.')])?.takeIf { it.isAttachable }
        }
        var definition = definitionsByType[source::class]
        val seen = mutableSetOf<String>()
        while (definition != null && seen.add(definition.name)) {
            definition.members[name]?.takeIf { !it.isAttachable }?.let { return it }
            definition = definition.baseType?.let { definitionsByType[it] } ?: definitions[definition.baseName]
        }
        return null
    }

    /** Content traversal follows generated IXamlType metadata, including inherited content. */
    internal fun contentProperty(source: Any): String? {
        var definition = definitionsByType[source::class]
        val seen = mutableSetOf<String>()
        while (definition != null && seen.add(definition.name)) {
            definition.contentProperty?.let { return it }
            definition = definition.baseType?.let { definitionsByType[it] } ?: definitions[definition.baseName]
        }
        return null
    }

    /** Enumerate generated vector accessors, respecting derived member shadowing.
     * Runtime2's generated custom-property provider owns access; collection shape
     * comes from the same metadata closure as projection emission. */
    internal fun collectionProperties(source: Any): List<String> {
        val names = linkedSetOf<String>()
        val collections = mutableListOf<String>()
        var definition = definitionsByType[source::class]
        val seen = mutableSetOf<String>()
        while (definition != null && seen.add(definition.name)) {
            definition.members.values.filterNot { it.isAttachable }.forEach {
                if (names.add(it.name) && it.isCollection) collections += it.name
            }
            definition = definition.baseType?.let { definitionsByType[it] } ?: definitions[definition.baseName]
        }
        return collections
    }

    fun customProperties(source: Any): List<microsoft.ui.xaml.data.ICustomProperty> {
        val names = linkedSetOf<String>()
        var definition = definitionsByType[source::class]
        val seen = mutableSetOf<String>()
        while (definition != null && seen.add(definition.name)) {
            names += definition.members.values.filterNot { it.isAttachable }.map { it.name }
            definition = definition.baseType?.let { definitionsByType[it] } ?: definitions[definition.baseName]
        }
        // Keep the selected control's own properties ahead of inherited UIElement
        // members so bounded inspection still includes Text, Content, etc.
        return names.mapNotNull { customProperty(source, it) }
    }

    /** Returns an owned IXamlType pointer, or null when this is not an authored type. */
    fun tryCreate(name: String, resolveType: (String) -> RawAddress): RawAddress {
        enumTypes[name]?.let { return createSystemType(name, it.type, it.parse) }
        // XBF refers to member types by name before asking IXamlMember.Type.
        // Generated XamlTypeInfo registers closed collection types in the same
        // lookup table as authored classes, preserving their typed Add helper.
        valueTypeDefinitions[name]?.let { return createValueType(it, resolveType) }
        val type = types[name] ?: return PlatformAbi.nullPointer
        val definition = definitions[name]
        val baseName = definition?.baseName ?: type.baseName
        if (FeatureSwitches.traceCcw) {
            println("winrt-xaml-metadata: authored type=$name definition=${definition != null}")
        }
        fun resolveBase(includeSystemStub: Boolean = true): RawAddress {
            val authored = tryCreateAuthored(baseName, resolveType)
            if (!PlatformAbi.isNull(authored)) return authored
            val sdkType = resolveType(baseName)
            if (!PlatformAbi.isNull(sdkType)) return sdkType
            return if (includeSystemStub) {
                definition?.baseType?.let { createSystemType(baseName, it) } ?: PlatformAbi.nullPointer
            } else PlatformAbi.nullPointer
        }
        // Generated XamlTypeInfo includes system-type entries when the SDK provider omits them.
        val base = resolveBase()
        if (PlatformAbi.isNull(base)) return PlatformAbi.nullPointer
        WinRTPlatformApi.releaseRaw(base)

        fun output(write: (RawAddress) -> Unit) =
            WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                write(args[0] as RawAddress)
                KnownHResults.S_OK.value
            }

        fun inherited(slot: Int, arguments: Int) = WinRTInspectableMethodDefinition(
            ComMethodSignature.of(*Array(arguments) { ComAbiValueKind.Pointer }),
        ) { args ->
            val pointer = resolveBase()
            if (PlatformAbi.isNull(pointer)) {
                KnownHResults.E_NOINTERFACE.value
            } else {
                IUnknownReference(pointer.asRawComPtr(), XamlInterfaceIds.IXamlType).use { reference ->
                    when (arguments) {
                        0 -> reference.comPtr.withCallPointer { leasedPointer -> ComVtableInvoker.invoke(leasedPointer, slot) }
                        1 -> reference.comPtr.withCallPointer { leasedPointer -> ComVtableInvoker.invokeArgs(leasedPointer, slot, args[0] as RawAddress) }
                        2 -> reference.comPtr.withCallPointer { leasedPointer -> ComVtableInvoker.invokeArgs(leasedPointer, slot, args[0] as RawAddress, args[1] as RawAddress) }
                        else -> reference.comPtr.withCallPointer { leasedPointer -> ComVtableInvoker.invokeArgs(leasedPointer, slot, args[0] as RawAddress, args[1] as RawAddress, args[2] as RawAddress) }
                    }
                }
            }
        }

        val host = WinRTInspectableComObject(
            interfaceDefinitions = XamlTypeAbi.interfaces(
                listOf(
                    output { PlatformAbi.writePointer(it, resolveBase()) }, // BaseType
                    definition?.contentProperty?.let { memberName -> output { result ->
                        val member = definition.members[memberName]
                        if (member != null) PlatformAbi.writePointer(result, createMember(definition, member, resolveType))
                        else IUnknownReference(resolveBase().asRawComPtr(), XamlInterfaceIds.IXamlType).use { base ->
                            HString.create(memberName).use { member ->
                                HResult(base.comPtr.withCallPointer { leasedPointer -> ComVtableInvoker.invokeArgs(leasedPointer, XamlTypeAbi.getMember, member.handle, result) }).requireSuccess()
                            }
                        }
                    } } ?: inherited(7, 1), // ContentProperty may be declared on an application base.
                    output { PlatformAbi.writePointer(it, NativeStringMarshaller.toOwnedAbi(type.name)) },
                    definition?.shape?.let { shape -> output { PlatformAbi.writeInt8(it, if (shape.isArray) 1 else 0) } } ?: inherited(9, 1),
                    definition?.shape?.let { shape -> output { PlatformAbi.writeInt8(it, if (shape.addToVector != null) 1 else 0) } } ?: inherited(10, 1),
                    output { PlatformAbi.writeInt8(it, if (definition?.activate != null) 1 else 0) },
                    definition?.shape?.let { shape -> output { PlatformAbi.writeInt8(it, if (shape.addToMap != null) 1 else 0) } } ?: inherited(12, 1),
                    if (isMarkupExtensionBase(baseName) || isMarkupExtensionBase(type.name))
                        output { PlatformAbi.writeInt8(it, 1) } else inherited(13, 1),
                    if (definition?.isBindable == true) output { PlatformAbi.writeInt8(it, 1) } else inherited(14, 1),
                    definition?.shape?.let { shape -> output { PlatformAbi.writePointer(it,
                        shape.itemTypeName?.let { name -> resolve(name, shape.itemType, resolveType) } ?: PlatformAbi.nullPointer) } } ?: inherited(15, 1),
                    definition?.shape?.let { shape -> output { PlatformAbi.writePointer(it,
                        shape.keyTypeName?.let { name -> resolve(name, shape.keyType, resolveType) } ?: PlatformAbi.nullPointer) } } ?: inherited(16, 1),
                    // CSharpTypeInfoPass2 XamlUserType owns its BoxedType. A
                    // normal authored reference type is not a box of its SDK base.
                    output { PlatformAbi.writePointer(it, PlatformAbi.nullPointer) }, // BoxedType
                    output { TypeProjection.copyTo(type.type, it) },
                    WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                        PlatformAbi.writePointer(args[0] as RawAddress, PlatformAbi.nullPointer)
                        val activate = definition?.activate
                        if (activate == null) KnownHResults.E_NOTIMPL.value else {
                            if (FeatureSwitches.traceCcw) println("winrt-xaml-metadata: activate $name")
                            PlatformAbi.writePointer(args[0] as RawAddress, publishInstance(activate()))
                            KnownHResults.S_OK.value
                        }
                    }, // Never substitute native base activation for an authored constructor.
                    WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
                        PlatformAbi.writePointer(args[1] as RawAddress, PlatformAbi.nullPointer)
                        val parser = definition?.createFromString
                        if (parser == null) KnownHResults.E_NOTIMPL.value else {
                            val input = HString.fromHandle(args[0] as RawAddress, owner = false).use { it.toKString() }
                            PlatformAbi.writePointer(args[1] as RawAddress, publishInstance(parser(input)))
                            KnownHResults.S_OK.value
                        }
                    }, // CreateFromString
                    WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
                        PlatformAbi.writePointer(args[1] as RawAddress, PlatformAbi.nullPointer)
                        val memberName = HString.fromHandle(args[0] as RawAddress, owner = false).use { it.toKString() }
                        val member = definition?.members?.get(memberName)
                        if (FeatureSwitches.traceCcw) {
                            println("winrt-xaml-metadata: member $name.$memberName found=${member != null}")
                        }
                        if (definition != null && member != null) {
                            PlatformAbi.writePointer(args[1] as RawAddress, createMember(definition, member, resolveType))
                            KnownHResults.S_OK.value
                        } else {
                            // CSharpTypeInfoPass2's XamlUserType returns null for a
                            // missing member. Its system base describes type identity
                            // only; asking that stub for members would return E_NOTIMPL.
                            val pointer = resolveBase(includeSystemStub = false)
                            if (PlatformAbi.isNull(pointer)) {
                                KnownHResults.S_OK.value
                            } else IUnknownReference(pointer.asRawComPtr(), XamlInterfaceIds.IXamlType).use {
                                it.comPtr.withCallPointer { leasedPointer -> ComVtableInvoker.invokeArgs(leasedPointer, XamlTypeAbi.getMember, args[0] as RawAddress, args[1] as RawAddress) }
                            }
                        }
                    },
                    definition?.shape?.addToVector?.let { add -> WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) {
                        add(requireNotNull(MarshalInspectable.any().fromAbi(it[0])), MarshalInspectable.any().fromAbi(it[1]))
                        KnownHResults.S_OK.value
                    } } ?: inherited(XamlTypeAbi.addToVector, 2),
                    definition?.shape?.addToMap?.let { add -> WinRTInspectableMethodDefinition(ComMethodSignature.of(
                        ComAbiValueKind.Pointer, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer)) {
                        val marshaler = MarshalInspectable.any()
                        add(requireNotNull(marshaler.fromAbi(it[0])), marshaler.fromAbi(it[1]), marshaler.fromAbi(it[2]))
                        KnownHResults.S_OK.value
                    } } ?: inherited(XamlTypeAbi.addToMap, 3),
                    if (definition != null) WinRTInspectableMethodDefinition(ComMethodSignature.of()) {
                        definition.initializer?.invoke(); KnownHResults.S_OK.value
                    } else inherited(XamlTypeAbi.runInitializer, 0), // XamlUserType invokes only its own initializer.
                ),
            ),
            defaultInterfaceId = XamlInterfaceIds.IXamlType,
        )
        return host.detachReference(XamlInterfaceIds.IXamlType)
    }

    private fun publishInstance(instance: Any): RawAddress {
        if (instance is WinUIXamlComponent) initializeWinUIXamlComponent(instance)
        return WinRTObjectMarshaller.fromManaged(instance)
    }

    private fun createMember(owner: WinUIXamlTypeDefinition, member: WinUIXamlMemberDefinition,
        resolveType: (String) -> RawAddress): RawAddress {
        fun output(write: (RawAddress) -> Unit) = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
            write(it[0] as RawAddress); KnownHResults.S_OK.value
        }
        val marshaler = MarshalInspectable.any()
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(
                interfaceId = XamlInterfaceIds.IXamlMember,
                methods = listOf(
                    output { PlatformAbi.writeInt8(it, if (member.isAttachable) 1 else 0) }, // IsAttachable
                    output { PlatformAbi.writeInt8(it, if (member.isDependencyProperty) 1 else 0) },
                    output { PlatformAbi.writeInt8(it, if (member.set == null) 1 else 0) },
                    output { PlatformAbi.writePointer(it, NativeStringMarshaller.toOwnedAbi(member.name)) },
                    output { PlatformAbi.writePointer(it, resolve(member.targetTypeName ?: owner.name,
                        member.targetType ?: owner.type, resolveType)) },
                    output { PlatformAbi.writePointer(it, resolve(member.typeName, member.type, resolveType)) },
                    WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
                        val output = args[1] as RawAddress
                        PlatformAbi.writePointer(output, PlatformAbi.nullPointer)
                        val instance = requireNotNull(marshaler.fromAbi(args[0]))
                        marshaler.copyManaged(member.get(instance), output)
                        KnownHResults.S_OK.value
                    },
                    WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
                        val setter = member.set
                        if (setter == null) KnownHResults.E_NOTIMPL.value else {
                            if (FeatureSwitches.traceCcw) println("winrt-xaml-metadata: set ${owner.name}.${member.name}")
                            setter(requireNotNull(marshaler.fromAbi(args[0])), marshaler.fromAbi(args[1]))
                            KnownHResults.S_OK.value
                        }
                    },
                ),
            )), defaultInterfaceId = XamlInterfaceIds.IXamlMember,
        )
        return host.detachReference(XamlInterfaceIds.IXamlMember)
    }

    private fun resolve(name: String, fallbackType: KClass<*>?, resolveType: (String) -> RawAddress): RawAddress {
        val authored = tryCreate(name, resolveType)
        if (!PlatformAbi.isNull(authored)) return authored
        val sdkType = resolveType(name)
        if (!PlatformAbi.isNull(sdkType)) return sdkType
        return fallbackType?.let { createSystemType(name, it,
            WinRTTypeClassifier.classify(it)?.xamlLiteralParser) } ?: PlatformAbi.nullPointer
    }

    private fun createValueType(value: WinUIXamlValueTypeDefinition,
        resolveType: (String) -> RawAddress): RawAddress {
        val name = value.name
        val addToVector = value.addToVector
        val addToMap = value.addToMap
        fun output(write: (RawAddress) -> Unit) = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
            write(it[0] as RawAddress); KnownHResults.S_OK.value
        }
        fun pointer(value: () -> RawAddress) = output { PlatformAbi.writePointer(it, value()) }
        fun boolean(value: Boolean = false) = output { PlatformAbi.writeInt8(it, if (value) 1 else 0) }
        val marshaler = MarshalInspectable.any()
        val host = WinRTInspectableComObject(interfaceDefinitions = XamlTypeAbi.interfaces(
            listOf(
                pointer { PlatformAbi.nullPointer }, // BaseType
                pointer { PlatformAbi.nullPointer }, // ContentProperty
                pointer { NativeStringMarshaller.toOwnedAbi(name) },
                boolean(value.isArray), boolean(addToVector != null), boolean(), boolean(addToMap != null), boolean(), boolean(),
                pointer { value.itemTypeName?.let { resolve(it, value.itemType, resolveType) } ?: PlatformAbi.nullPointer },
                pointer { value.keyTypeName?.let { resolve(it, value.keyType, resolveType) } ?: PlatformAbi.nullPointer },
                pointer { value.boxedTypeName?.let { resolve(it, value.boxedType, resolveType) } ?: PlatformAbi.nullPointer },
                output { TypeProjection.copyMetadataNameTo(name, it) },
                unavailable(ComMethodSignatures.HResult_Ptr, 0), // ActivateInstance
                value.boxedTypeName?.let { boxedName -> WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
                    // Nullable<T> has the same boxed inspectable as T, as in CsWinRT Marshaler<T?>.
                    PlatformAbi.writePointer(args[1] as RawAddress, PlatformAbi.nullPointer)
                    val boxed = resolve(boxedName, value.boxedType, resolveType)
                    if (PlatformAbi.isNull(boxed)) KnownHResults.E_NOINTERFACE.value else
                        IUnknownReference(boxed.asRawComPtr(), XamlInterfaceIds.IXamlType).use {
                            it.comPtr.withCallPointer { leasedPointer -> ComVtableInvoker.invokeArgs(leasedPointer, XamlTypeAbi.createFromString, args[0] as RawAddress, args[1] as RawAddress) }
                        }
                } } ?: unavailable(ComMethodSignatures.HResult_Ptr_Ptr, 1),
                WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) {
                    PlatformAbi.writePointer(it[1] as RawAddress, PlatformAbi.nullPointer); KnownHResults.S_OK.value
                }, // No members on a closed array, nullable or collection type.
                WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
                    if (addToVector == null) KnownHResults.E_NOTIMPL.value else {
                        addToVector(requireNotNull(marshaler.fromAbi(args[0])), marshaler.fromAbi(args[1]))
                        KnownHResults.S_OK.value
                    }
                },
                WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer)) { args ->
                    if (addToMap == null) KnownHResults.E_NOTIMPL.value else {
                        addToMap(requireNotNull(marshaler.fromAbi(args[0])), marshaler.fromAbi(args[1]), marshaler.fromAbi(args[2]))
                        KnownHResults.S_OK.value
                    }
                },
                WinRTInspectableMethodDefinition(ComMethodSignature.of()) { KnownHResults.S_OK.value },
            ),
        ), defaultInterfaceId = XamlInterfaceIds.IXamlType)
        return host.detachReference(XamlInterfaceIds.IXamlType)
    }

    /** XamlCompiler's XamlSystemBaseType for a projected type absent from SDK metadata providers. */
    private fun createSystemType(name: String, type: KClass<*>, parse: ((String) -> Any)? = null): RawAddress {
        fun pointer(value: () -> RawAddress) = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
            PlatformAbi.writePointer(it[0] as RawAddress, value()); KnownHResults.S_OK.value
        }
        fun boolean(value: Boolean = false) = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
            PlatformAbi.writeInt8(it[0] as RawAddress, if (value) 1 else 0); KnownHResults.S_OK.value
        }
        val host = WinRTInspectableComObject(
            interfaceDefinitions = XamlTypeAbi.interfaces(
                listOf(
                    pointer { PlatformAbi.nullPointer }, // BaseType
                    pointer { PlatformAbi.nullPointer }, // ContentProperty
                    pointer { NativeStringMarshaller.toOwnedAbi(name) }, // FullName
                    boolean(), // IsArray
                    boolean(), // IsCollection
                    boolean(), // IsConstructible
                    boolean(), // IsDictionary
                    boolean(isMarkupExtensionBase(name)), // IsMarkupExtension
                    boolean(), // IsBindable
                    pointer { PlatformAbi.nullPointer }, // ItemType
                    pointer { PlatformAbi.nullPointer }, // KeyType
                    pointer { PlatformAbi.nullPointer }, // BoxedType
                    WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) {
                        TypeProjection.copyTo(type, it[0] as RawAddress); KnownHResults.S_OK.value
                    }, // UnderlyingType
                    unavailable(ComMethodSignatures.HResult_Ptr, 0), // ActivateInstance
                    parse?.let { parser -> WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
                        PlatformAbi.writePointer(args[1] as RawAddress, PlatformAbi.nullPointer)
                        val input = HString.fromHandle(args[0] as RawAddress, owner = false).use { it.toKString() }
                        PlatformAbi.writePointer(args[1] as RawAddress, WinRTObjectMarshaller.fromManaged(parser(input)))
                        KnownHResults.S_OK.value
                    } } ?: unavailable(ComMethodSignatures.HResult_Ptr_Ptr, 1), // CreateFromString
                    unavailable(ComMethodSignatures.HResult_Ptr_Ptr, 1), // GetMember
                    unavailable(ComMethodSignatures.HResult_Ptr_Ptr), // AddToVector
                    unavailable(ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer)), // AddToMap
                    unavailable(ComMethodSignature.of()), // RunInitializer
                ),
            ),
            defaultInterfaceId = XamlInterfaceIds.IXamlType,
        )
        return host.detachReference(XamlInterfaceIds.IXamlType)
    }

    // CsWinRT code_writers.h write_out_initialize clears ABI results before
    // dispatch, including methods which fail or have no managed implementation.
    private fun unavailable(signature: ComMethodSignature, outputIndex: Int? = null) =
        WinRTInspectableMethodDefinition(signature) { args ->
            if (outputIndex != null) PlatformAbi.writePointer(args[outputIndex] as RawAddress, PlatformAbi.nullPointer)
            KnownHResults.E_NOTIMPL.value
        }
}
