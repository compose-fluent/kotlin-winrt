package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryKind
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryShape
import io.github.composefluent.winrt.metadata.WinRTAvailabilityMetadata
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue
import io.github.composefluent.winrt.metadata.WinRTEnumMemberDefinition
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeLayout
import io.github.composefluent.winrt.metadata.WinRTTypeLayoutKind
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import io.github.composefluent.winrt.runtime.WinRTCollectionInterfaceIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinProjectionAsyncTest {
    @Test
    fun generator_uses_runtime_backed_reference_system_mapped_type_names() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                foundationEventHandler("11111111-2222-3333-4444-555555555551"),
                WinRTTypeDefinition("Windows.Foundation", "HResult", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("value", "Int")),
                ),
            ),
            namespaceOf("Sample.UI",
                WinRTTypeDefinition("Sample.UI", "ISystemMappedSurface", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555552"),
                    methods = listOf(
                        WinRTMethodDefinition("lastFailure", "Windows.Foundation.HResult"),
                        WinRTMethodDefinition("command", "Microsoft.UI.Xaml.Input.ICommand"),
                    ),
                    properties = listOf(
                        WinRTPropertyDefinition("PropertyChanged", "Microsoft.UI.Xaml.Data.INotifyPropertyChanged",
                            getterMethodName = "get_PropertyChanged",
                        ),
                        WinRTPropertyDefinition("CollectionChanged", "Windows.UI.Xaml.Interop.INotifyCollectionChanged",
                            getterMethodName = "get_CollectionChanged",
                        ),
                        WinRTPropertyDefinition("CollectionChangedArgs", "Microsoft.UI.Xaml.Interop.NotifyCollectionChangedEventArgs",
                            getterMethodName = "get_CollectionChangedArgs",
                        ),
                    ),
                    events = listOf(eventWithAccessors("Changed", "Windows.Foundation.EventHandler<Int>", 21, 22)),
                ),
            ),
        )

        val file = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("ISystemMappedSurface.kt") }

        file.contents.assertContainsAll(
            "import microsoft.ui.xaml.input.ICommand",
            "import windows.ui.xaml.interop.INotifyCollectionChanged",
            "import microsoft.ui.xaml.interop.NotifyCollectionChangedEventArgs",
            "import microsoft.ui.xaml.`data`.INotifyPropertyChanged",
            "import windows.foundation.EventHandler", "fun lastFailure(): Exception",
            "fun command(): ICommand", "val propertyChanged: INotifyPropertyChanged",
            "val collectionChanged: INotifyCollectionChanged",
            "val collectionChangedArgs: NotifyCollectionChangedEventArgs",
            "fun addChanged(handler: EventHandler<Int>?): EventRegistrationToken",
        )
        file.contents.assertExcludesAll("import java.time")
    }

    @Test
    fun generator_binds_custom_system_struct_abi_through_runtime_marshaler_facade() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IClock", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555553"),
            methods = listOf(
                WinRTMethodDefinition("now", "Windows.Foundation.DateTime", methodRowId = 6),
                WinRTMethodDefinition("setDelay", "Unit",
                    parameters = listOf(WinRTParameterDefinition("delay", "Windows.Foundation.TimeSpan")),
                    methodRowId = 7,
                ),
                WinRTMethodDefinition("setFailure", "Unit",
                    parameters = listOf(WinRTParameterDefinition("error", "Windows.Foundation.HResult")),
                    methodRowId = 8,
                ),
            ),
        )
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "DateTime", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("universalTime", "Long")),
                ),
                WinRTTypeDefinition("Windows.Foundation", "TimeSpan", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("duration", "Long")),
                ),
                WinRTTypeDefinition("Windows.Foundation", "HResult", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("value", "Int")),
                ),
            ),
            namespaceOf("Sample.Foundation",
                contract,
                WinRTTypeDefinition("Sample.Foundation", "Clock", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Foundation.IClock",
                    methods = contract.methods,
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Sample.Foundation.IClock",
                            isDefault = true,
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IClock.kt").contents
        val classContents = filesByName.getValue("Clock.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        interfaceContents.assertContainsAll(
            "import kotlin.time.Duration", "import kotlin.time.Instant", "fun now(): Instant",
            "fun setDelay(delay: Duration)", "fun setFailure(error: Exception)",
        )
        assertEquals(3, interfaceContents.projectionCallSiteCount())
        val normalizedInterface = interfaceContents.normalizedSource()
        listOf(
            "Windows.Foundation.DateTime",
            "Windows.Foundation.TimeSpan",
            "Windows.Foundation.HResult",
        ).forEach { abiType ->
            assertTrue(interfaceContents, normalizedInterface.contains(abiType))
            assertTrue(supportContents, supportContents.contains("name = \"$abiType\""))
        }
        supportContents.assertContainsAll(
            "size = 8", "size = 4",
            "WinRTSystemProjectionMarshalers.dateTimeFromAbi",
            "WinRTSystemProjectionMarshalers.timeSpanToAbi", "WinRTSystemProjectionMarshalers.hResultToAbi",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI", "role = WinRTProjectionAbiCodecRole.TO_ABI",
            "role = WinRTProjectionAbiCodecRole.COPY_TO_ABI",
        )
        supportContents.assertExcludesAll("role = WinRTProjectionAbiCodecRole.DISPOSE_ABI")
        assertFalse(interfaceContents, interfaceContents.contains("Duration.Metadata"))
        classContents.assertExcludesAll(
            ".Metadata.fromAbi(__resultOut)", ".Metadata.copyTo(delay", ".Metadata.copyTo(error",
        )
    }

    @Test
    fun generator_binds_xaml_type_name_to_kclass_through_runtime_marshaler_facade() {
        val contract = WinRTTypeDefinition("Sample.Xaml", "ITypeHost", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555552"),
            methods = listOf(
                WinRTMethodDefinition("currentType", "Windows.UI.Xaml.Interop.TypeName", methodRowId = 6),
                WinRTMethodDefinition("setCurrentType", "Unit",
                    parameters = listOf(WinRTParameterDefinition("type", "Windows.UI.Xaml.Interop.TypeName")),
                    methodRowId = 7,
                ),
            ),
        )
        val model = modelIn("Sample.Xaml",
            contract,
            WinRTTypeDefinition(
                namespace = "Sample.Xaml",
                name = "TypeHost",
                isSealedType = true,
                kind = WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Xaml.ITypeHost",
                methods = contract.methods,
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Xaml.ITypeHost",
                        isDefault = true,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("ITypeHost.kt").contents
        val classContents = filesByName.getValue("TypeHost.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(classContents, classContents.contains("input = \"typeName\""))
        interfaceContents.assertContainsAll(
            "import kotlin.reflect.KClass", "fun currentType(): KClass<*>?",
            "fun setCurrentType(type: KClass<*>?)",
        )
        interfaceContents.assertExcludesAll("input = \"typeName\"")
        assertTrue(classContents, classContents.memberBody("override fun currentType").contains("_defaultInterface"))
        assertTrue(classContents, classContents.memberBody("override fun setCurrentType").contains("_defaultInterface"))
        assertFalse(classContents, classContents.contains("TypeName.Metadata"))
        // CsWinRT Type.Pinnable input is separate from owned Type.CopyManaged / DisposeAbi.
        supportContents.assertContainsAll("kind = WinRTProjectionAbiTypeKind.STRUCT", "size = 16", "alignment = 8")
        supportContents.assertExcludesAll("consumesOwnedAbi = true")
        val typeNameInputCall = "WinRTSystemProjectionMarshalers.createTypeNameInputMarshaler("
        supportContents.assertContainsAll(
            "role = WinRTProjectionAbiCodecRole.INVOKE_OWNED_GETTER",
            "WinRTSystemProjectionMarshalers.getOwnedTypeName(",
            "role = WinRTProjectionAbiCodecRole.INVOKE_BORROWED_SETTER",
            "WinRTSystemProjectionMarshalers.putBorrowedTypeName(",
        )
        assertTrue(supportContents, supportContents.contains(typeNameInputCall))
        val typeNameInputCodec = supportContents.substringBefore(typeNameInputCall)
            .substringAfterLast("@WinRTProjectionAbiCodec(")
        assertTrue(typeNameInputCodec, typeNameInputCodec.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertTrue(typeNameInputCodec, typeNameInputCodec.lowercase().contains("type = \"windows.ui.xaml.interop.typename\""))
        supportContents.assertContainsAll(
            "role = WinRTProjectionAbiCodecRole.FROM_ABI",
            "WinRTSystemProjectionMarshalers.typeNameFromAbi(",
            "role = WinRTProjectionAbiCodecRole.COPY_TO_ABI",
            "WinRTSystemProjectionMarshalers.copyTypeNameTo(",
            "role = WinRTProjectionAbiCodecRole.DISPOSE_ABI",
            "WinRTSystemProjectionMarshalers.disposeTypeNameAbi(",
        )
    }

    @Test
    fun generator_routes_int16_carrier_abi_argument_lists_through_descriptor_marker() {
        val contract = WinRTTypeDefinition("Sample.FastAbi", "IShape", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555551"),
            methods = listOf(
                WinRTMethodDefinition("setEnabled", "Unit",
                    parameters = listOf(WinRTParameterDefinition("enabled", "Boolean")),
                    methodRowId = 6,
                ),
                WinRTMethodDefinition("setOffset", "Unit",
                    parameters = listOf(WinRTParameterDefinition("offset", "Short")),
                    methodRowId = 7,
                ),
                WinRTMethodDefinition("setOpacity", "Unit",
                    parameters = listOf(WinRTParameterDefinition("opacity", "Float")),
                    methodRowId = 8,
                ),
                WinRTMethodDefinition("setMarker", "Unit",
                    parameters = listOf(WinRTParameterDefinition("marker", "Char16")),
                    methodRowId = 9,
                ),
                WinRTMethodDefinition("configure", "Unit",
                    parameters = listOf(
                        WinRTParameterDefinition("enabled", "Boolean"),
                        WinRTParameterDefinition("offset", "Short"),
                        WinRTParameterDefinition("marker", "Char16"),
                        WinRTParameterDefinition("opacity", "Float"),
                    ),
                    methodRowId = 10,
                ),
            ),
        )
        val model = modelIn("Sample.FastAbi",
            contract,
            WinRTTypeDefinition("Sample.FastAbi", "Shape", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.FastAbi.IShape",
                methods = contract.methods,
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.FastAbi.IShape",
                        isDefault = true,
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator().generate(model)
        val shapeContents = generated.single { it.relativePath.endsWith("/Shape.kt") }.contents
        val support = generated.joinToString("\n") { it.contents }

        assertTrue(shapeContents, shapeContents.memberBody("override fun setOffset").contains("_defaultInterface"))
        assertTrue(shapeContents, shapeContents.memberBody("override fun setOpacity").contains("_defaultInterface"))
        assertTrue(shapeContents, shapeContents.memberBody("override fun setMarker").contains("_defaultInterface"))
        assertTrue(shapeContents, shapeContents.memberBody("override fun configure").contains("_defaultInterface"))
        assertEquals(3, shapeContents.projectionCallSiteCount())
        assertTrue(shapeContents, shapeContents.contains("WinRTProjectionIntrinsic.setFloat("))
        support.assertContainsAll(
            "val __winrtCallSiteArgument3: Short = offset", "val __winrtCallSiteArgument4: Char = marker",
            "val __winrtCallSiteArgument5: Float = opacity",
        )
        assertFalse(shapeContents, shapeContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_hands_fast_abi_class_slots_to_metadata_companion() {
        val model = modelIn("Sample.FastAbi",
            WinRTTypeDefinition("Sample.FastAbi", "IWidget", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555561"),
                methods = listOf(
                    WinRTMethodDefinition("get_Name", "String", isSpecialName = true, methodRowId = 6),
                    WinRTMethodDefinition("set_Name", "Unit", parameters = listOf(WinRTParameterDefinition("value", "String")), isSpecialName = true, methodRowId = 7),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Name", "String",
                        getterMethodName = "get_Name",
                        setterMethodName = "set_Name",
                        getterMethodRowId = 6,
                        setterMethodRowId = 7,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.FastAbi", "IWidgetOverrides", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555562"),
                isExclusiveTo = true,
                customAttributes = listOf(
                    io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition(
                        typeName = "Windows.Foundation.Metadata.ExclusiveToAttribute",
                        fixedArguments = listOf(
                            io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue.TypeValue("Sample.FastAbi.Widget"),
                        ),
                    ),
                ),
                methods = listOf(
                    WinRTMethodDefinition("get_Mode", "Int", isSpecialName = true, methodRowId = 8),
                    WinRTMethodDefinition("set_Mode", "Unit", parameters = listOf(WinRTParameterDefinition("value", "Int")), isSpecialName = true, methodRowId = 9),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Mode", "Int",
                        getterMethodName = "get_Mode",
                        setterMethodName = "set_Mode",
                        getterMethodRowId = 8,
                        setterMethodRowId = 9,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.FastAbi", "Widget", WinRTTypeKind.RuntimeClass,
                isFastAbi = true,
                defaultInterfaceName = "Sample.FastAbi.IWidget",
                methods = listOf(
                    WinRTMethodDefinition("get_Mode", "Int", isSpecialName = true, methodRowId = 8),
                    WinRTMethodDefinition("set_Mode", "Unit", parameters = listOf(WinRTParameterDefinition("value", "Int")), isSpecialName = true, methodRowId = 9),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Mode", "Int",
                        getterMethodName = "get_Mode",
                        setterMethodName = "set_Mode",
                        getterMethodRowId = 8,
                        setterMethodRowId = 9,
                    ),
                ),
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.FastAbi.IWidget", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.FastAbi.IWidgetOverrides"),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val normalizedWidgetContents = widgetContents.normalizedSource()
        val defaultInterfaceContents = filesByName.getValue("IWidget.kt").contents
        assertTrue("IWidgetOverrides.kt" !in filesByName)
        val exclusiveInterfaceContents = KotlinProjectionGenerator(
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), publicExclusiveTo = true),
        ).generate(model).single { it.relativePath.endsWith("/IWidgetOverrides.kt") }.contents

        widgetContents.assertContainsAll(
            "val FAST_ABI_INTERFACE_SLOTS: List<String>",
            "Sample.FastAbi.IWidget|default=true|start=6|count=2|hierarchyOffset=0|next=8",
            "Sample.FastAbi.IWidgetOverrides|default=false|start=8|count=2|hierarchyOffset=0|next=10",
            "val FAST_ABI_PROPERTY_SLOTS: List<String>", "Name|start=6|get=6|set=7",
            "Mode|start=8|get=8|set=9",
            "val OBJECT_REFERENCE_NAMES: List<String> = listOf(\"Sample_FastAbi_IWidgetCache\")",
            "Sample.FastAbi.IWidget|cache=Sample_FastAbi_IWidgetCache|default=true|skip=|inner=false|defaultObjRef=false|hierarchy=|defaultObjRefSlot=|generic=false",
            "Sample.FastAbi.IWidgetOverrides|cache=Sample_FastAbi_IWidgetOverridesCache|default=false|skip=fast-abi-non-default-exclusive",
        )
        widgetContents.assertExcludesAll("MODE_GETTER_SLOT_OWNER_CACHE")
        assertTrue(widgetContents, normalizedWidgetContents.contains("_defaultInterface, 8,"))
        assertTrue(widgetContents, normalizedWidgetContents.contains("_defaultInterface, 9,"))
        widgetContents.assertExcludesAll(
            "_iWidgetOverridesProjection",
            "IWidgetOverrides.Metadata.wrap(_defaultInterface)",
            "Metadata.acquireInterface(_inner, IWidgetOverrides.Metadata.IID)",
        )
        defaultInterfaceContents.assertContainsAll(
            "val FAST_ABI_INTERFACE_SLOTS: List<String>",
            "Sample.FastAbi.IWidget|default=true|start=6|count=2|hierarchyOffset=0|next=8",
            "Sample.FastAbi.IWidgetOverrides|default=false|start=8|count=2|hierarchyOffset=0|next=10",
            "const val NAME_GETTER_SLOT: Int = 6", "const val NAME_SETTER_SLOT: Int = 7",
        )
        exclusiveInterfaceContents.assertContainsAll(
            "val FAST_ABI_INTERFACE_SLOTS: List<String>",
            "Sample.FastAbi.IWidget|default=true|start=6|count=2|hierarchyOffset=0|next=8",
            "Sample.FastAbi.IWidgetOverrides|default=false|start=8|count=2|hierarchyOffset=0|next=10",
            "const val MODE_GETTER_SLOT: Int = 8", "const val MODE_SETTER_SLOT: Int = 9",
        )
    }

    @Test
    fun generator_consumes_reference_object_reference_cache_plans() {
        val model = modelIn("Sample.FastAbi",
            WinRTTypeDefinition("Sample.FastAbi", "IDefaultExclusive", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555571"),
                isExclusiveTo = true,
                customAttributes = listOf(
                    io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition(
                        typeName = "Windows.Foundation.Metadata.ExclusiveToAttribute",
                        fixedArguments = listOf(
                            io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue.TypeValue("Sample.FastAbi.FastDefaultExclusiveWidget"),
                        ),
                    ),
                ),
                methods = listOf(
                    WinRTMethodDefinition("Start", "Unit", methodRowId = 10),
                    WinRTMethodDefinition("Stop", "Unit", methodRowId = 11),
                ),
            ),
            WinRTTypeDefinition("Sample.FastAbi", "IGeneric", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555572"),
                genericParameterCount = 1,
            ),
            WinRTTypeDefinition("Sample.FastAbi", "FastDefaultExclusiveWidget", WinRTTypeKind.RuntimeClass,
                isFastAbi = true,
                isSealedType = false,
                defaultInterfaceName = "Sample.FastAbi.IDefaultExclusive",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.FastAbi.IDefaultExclusive", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.FastAbi.IGeneric<String>"),
                ),
            ),
        )

        val widgetContents = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("/FastDefaultExclusiveWidget.kt") }
            .contents

        widgetContents.assertContainsAll(
            "private val _defaultInterface: ComObjectReference",
            "getDefaultInterfaceObjectReference(0)",
            "protected fun getDefaultInterfaceObjectReference(hierarchyIndex: Int): ComObjectReference",
        )
        assertTrue(
            widgetContents,
            widgetContents.normalizedSource().contains(
                "protected fun getDefaultInterfaceObjectReference(hierarchyIndex: Int): ComObjectReference = nativeObject",
            ),
        )
        widgetContents.assertContainsAll(
            "internal var _defaultInterfaceCache: ComObjectReference? = null",
            "internal var _iGenericCache: IUnknownReference? = null",
            "Sample.FastAbi.IDefaultExclusive|cache=Sample_FastAbi_IDefaultExclusiveCache|default=true|skip=|inner=false|defaultObjRef=true|hierarchy=0|defaultObjRefSlot=8|generic=false",
            "Sample.FastAbi.IGeneric<String>|cache=Sample_FastAbi_IGeneric_String_Cache|default=false|skip=|inner=false|defaultObjRef=false|hierarchy=|defaultObjRefSlot=|generic=true",
            "Metadata.acquireInterface(nativeObject,",
        )
        widgetContents.assertExcludesAll(
            "WinRTObjectReferenceCache", "initializeBySourceType(", "initializeDependencies(entry) { }",
        )
        val iid = ParameterizedInterfaceId.createFromSignature(
            WinRTTypeSignature.parameterizedInterface(Guid("11111111-2222-3333-4444-555555555572"), WinRTTypeSignature.string()),
        )
        widgetContents.assertContainsAll("Guid(\"$iid\")")
        widgetContents.assertExcludesAll("Metadata.acquireInterface(nativeObject, IGeneric.Metadata.IID)")
    }

    @Test
    fun generator_dispatches_fast_abi_base_interface_lookup_by_class_hierarchy() {
        fun property(name: String, rowId: Int) = WinRTPropertyDefinition(
            name = name,
            typeName = "Int",
            getterMethodName = "get_$name",
            getterMethodRowId = rowId,
        )

        fun interfaceType(name: String, property: WinRTPropertyDefinition, exclusiveTo: String) =
            WinRTTypeDefinition(
                namespace = "Sample.FastAbi",
                name = name,
                kind = WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-${name.hashCode().toUInt().toString(16).padStart(12, '0').takeLast(12)}"),
                isExclusiveTo = true,
                customAttributes = listOf(
                    WinRTCustomAttributeDefinition(
                        typeName = "Windows.Foundation.Metadata.ExclusiveToAttribute",
                        fixedArguments = listOf(WinRTCustomAttributeValue.TypeValue(exclusiveTo)),
                    ),
                ),
                properties = listOf(property),
            )

        val baseDefaultProperty = property("BaseDefault", 1)
        val baseNonDefaultProperty = property("BaseNonDefault", 2)
        val derivedDefaultProperty = property("DerivedDefault", 3)
        val derivedNonDefaultProperty = property("DerivedNonDefault", 4)
        val baseDefault = interfaceType("IBaseDefault", baseDefaultProperty, "Sample.FastAbi.Base")
        val baseNonDefault = interfaceType("IBaseNonDefault", baseNonDefaultProperty, "Sample.FastAbi.Base")
        val derivedDefault = interfaceType("IDerivedDefault", derivedDefaultProperty, "Sample.FastAbi.Derived")
        val derivedNonDefault = interfaceType("IDerivedNonDefault", derivedNonDefaultProperty, "Sample.FastAbi.Derived")
        val base = WinRTTypeDefinition("Sample.FastAbi", "Base", WinRTTypeKind.RuntimeClass,
            isFastAbi = true,
            defaultInterfaceName = baseDefault.qualifiedName,
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition(baseDefault.qualifiedName, isDefault = true),
                WinRTInterfaceImplementationDefinition(baseNonDefault.qualifiedName),
            ),
            properties = listOf(baseDefaultProperty, baseNonDefaultProperty),
        )
        val derived = WinRTTypeDefinition("Sample.FastAbi", "Derived", WinRTTypeKind.RuntimeClass,
            isFastAbi = true,
            isSealedType = true,
            baseTypeName = base.qualifiedName,
            defaultInterfaceName = derivedDefault.qualifiedName,
            availability = WinRTAvailabilityMetadata(marshalingBehavior = 2L),
            activation = WinRTActivationShape(isActivatable = true),
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition(derivedDefault.qualifiedName, isDefault = true),
                WinRTInterfaceImplementationDefinition(derivedNonDefault.qualifiedName),
            ),
            properties = listOf(derivedDefaultProperty, derivedNonDefaultProperty),
        )
        val files = KotlinProjectionGenerator().generate(
            modelIn("Sample.FastAbi", baseDefault, baseNonDefault, derivedDefault, derivedNonDefault, base, derived),
        ).associateBy { file -> file.relativePath.substringAfterLast('/') }
        val baseContents = files.getValue("Base.kt").contents
        val derivedContents = files.getValue("Derived.kt").contents
        val normalizedBaseContents = baseContents.normalizedSource()
        val normalizedDerivedContents = derivedContents.normalizedSource()

        baseContents.assertContainsAll(
            "protected open fun getDefaultInterfaceObjectReference(hierarchyIndex: Int): ComObjectReference",
            "getDefaultInterfaceObjectReference(0)",
        )
        assertTrue(baseContents, normalizedBaseContents.contains("WinRTFastAbiInt32Getter(hierarchyIndex = 0, slot = 6)"))
        assertTrue(derivedContents, normalizedDerivedContents.contains("WinRTFastAbiBaseSlots(firstSlot = 7, count = 1)"))
        assertTrue(derivedContents, normalizedDerivedContents.contains("return Derived(reference, false)"))
        assertTrue(derivedContents, normalizedDerivedContents.contains("@WinRTActivationInt32Getter"))
        assertFalse(baseContents, baseContents.contains("__winrtActivateUnpublished"))
        assertTrue(baseContents, normalizedBaseContents.contains("_defaultInterface, 7,"))
        assertTrue(
            derivedContents,
            normalizedDerivedContents.contains(
                "protected override fun getDefaultInterfaceObjectReference(hierarchyIndex: Int): ComObjectReference",
            ),
        )
        assertTrue(derivedContents, normalizedDerivedContents.contains("nativeObject.getDefaultInterfaceObjectReference(7 + hierarchyIndex)"))
        assertTrue(derivedContents, normalizedDerivedContents.contains("_defaultInterface, 8,"))
    }

    @Test
    fun generator_rejects_generic_object_reference_cache_without_renderable_signature() {
        val model = modelIn("Sample.FastAbi",
            WinRTTypeDefinition("Sample.FastAbi", "IGeneric", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555572"),
                genericParameterCount = 1,
            ),
            WinRTTypeDefinition("Sample.FastAbi", "FastWidget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.FastAbi.IGeneric<Sample.FastAbi.NativeHandle>",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        "Sample.FastAbi.IGeneric<Sample.FastAbi.NativeHandle>",
                        isDefault = true,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires runtime class object-reference cache for Sample.FastAbi.IGeneric<Sample.FastAbi.NativeHandle> to have a renderable type signature before interface cache rendering.",
        )
    }

    @Test
    fun generator_renders_object_reference_cache_signature_for_iterator_of_key_value_pair() {
        val iteratorInterfaceName =
            "Windows.Foundation.Collections.IIterator<Windows.Foundation.Collections.IKeyValuePair<String, String>>"
        val model = modelOf(
            namespaceOf("Windows.Foundation.Collections",
                collectionInterface("IKeyValuePair", "11111111-2222-3333-4444-555555555583", 2).copy(
                    properties = listOf(
                        WinRTPropertyDefinition("Key", "T0", getterMethodName = "get_Key", getterMethodRowId = 6),
                        WinRTPropertyDefinition("Value", "T1", getterMethodName = "get_Value", getterMethodRowId = 7),
                    ),
                ),
                collectionInterface("IIterator", "11111111-2222-3333-4444-555555555584", 1).copy(
                    methods = listOf(WinRTMethodDefinition("MoveNext", "Boolean", methodRowId = 8)),
                    properties = listOf(
                        WinRTPropertyDefinition("Current", "T0", getterMethodName = "get_Current", getterMethodRowId = 6),
                        WinRTPropertyDefinition("HasCurrent", "Boolean", getterMethodName = "get_HasCurrent", getterMethodRowId = 7),
                    ),
                ),
            ),
            namespaceOf("Sample.FastAbi",
                WinRTTypeDefinition("Sample.FastAbi", "IWidget", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555585"),
                ),
                WinRTTypeDefinition("Sample.FastAbi", "Widget", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.FastAbi.IWidget",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Sample.FastAbi.IWidget", isDefault = true),
                        WinRTInterfaceImplementationDefinition(iteratorInterfaceName),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Widget.kt")
            .contents

        contents.assertContainsAll(
            "WinRTTypeSignature.parameterizedInterface(IIterator.Metadata.IID",
            "WinRTCollectionInterfaceIds.keyValuePairSignature(",
            "WinRTTypeSignature.string()",
        )
    }

    @Test
    fun generator_renders_object_reference_cache_signature_for_async_operation() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                foundationInterface("IAsyncOperation", "11111111-2222-3333-4444-555555555587", 1),
            ),
            namespaceOf("Sample.FastAbi",
                WinRTTypeDefinition("Sample.FastAbi", "IWidget", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555586"),
                ),
                WinRTTypeDefinition("Sample.FastAbi", "Widget", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.FastAbi.IWidget",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Sample.FastAbi.IWidget", isDefault = true),
                        WinRTInterfaceImplementationDefinition("Windows.Foundation.IAsyncOperation<UInt>"),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Widget.kt")
            .contents

        contents.assertContainsAll("WinRTAsyncInterfaceIds.IAsyncOperationGeneric", "WinRTTypeSignature.uint32()")
    }

    @Test
    fun generator_binds_custom_object_mapped_abi_through_runtime_marshaler_facade() {
        val contract = WinRTTypeDefinition("Sample.UI", "IUriCommandHost", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555554"),
            methods = listOf(
                WinRTMethodDefinition("command", "Microsoft.UI.Xaml.Input.ICommand", methodRowId = 8),
                WinRTMethodDefinition("tryCommand", "Microsoft.UI.Xaml.Input.ICommand?", methodRowId = 10),
                WinRTMethodDefinition("setCommand", "Unit",
                    parameters = listOf(WinRTParameterDefinition("command", "Microsoft.UI.Xaml.Input.ICommand")),
                    methodRowId = 9,
                ),
            ),
        )
        val model = modelIn("Sample.UI",
            contract,
            WinRTTypeDefinition("Sample.UI", "UriCommandHost", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.UI.IUriCommandHost",
                methods = contract.methods,
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.UI.IUriCommandHost",
                        isDefault = true,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IUriCommandHost.kt").contents
        val classContents = filesByName.getValue("UriCommandHost.kt").contents

        interfaceContents.assertContainsAll("fun command(): ICommand", "fun tryCommand(): ICommand")
        assertTrue(classContents, classContents.memberBody("override fun tryCommand").contains("_defaultInterface"))
        assertFalse(classContents, classContents.contains("command as IWinRTObject"))
    }

    @Test
    fun generator_emits_runtime_backed_async_abi_returns() {
        val scalar = WinRTMethodDefinition("readAsync", "Windows.Foundation.IAsyncOperation<Int>",
            parameters = listOf(WinRTParameterDefinition("number", "Int")),
            methodRowId = 13,
        )
        val model = modelOf(
            namespaceOf("Microsoft.UI.Xaml.Input",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Input", "ICommand", WinRTTypeKind.Interface,
                    iid = Guid("E5AF3542-CA67-4081-995B-709DD13792DF"),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("IStream", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
                sampleWidgetInterface("12345678-2222-3333-4444-555555555555").copy(
                    methods = listOf(
                        WinRTMethodDefinition(name = "refreshAsync", returnTypeName = "Windows.Foundation.IAsyncAction", methodRowId = 6),
                        WinRTMethodDefinition(name = "fetchAsync", returnTypeName = "Windows.Foundation.IAsyncOperation<String>", methodRowId = 7),
                        WinRTMethodDefinition(name = "fetchStreamAsync", returnTypeName = "Windows.Foundation.IAsyncOperation<Sample.Foundation.IStream>", methodRowId = 8),
                        WinRTMethodDefinition(name = "fetchCommandAsync", returnTypeName = "Windows.Foundation.IAsyncOperation<Microsoft.UI.Xaml.Input.ICommand>", methodRowId = 11),
                        WinRTMethodDefinition(name = "refreshWithProgressAsync", returnTypeName = "Windows.Foundation.IAsyncActionWithProgress<Int>", methodRowId = 9),
                        WinRTMethodDefinition(name = "fetchWithProgressAsync", returnTypeName = "Windows.Foundation.IAsyncOperationWithProgress<String, UInt>", methodRowId = 10),
                        WinRTMethodDefinition("consumeAsync", "Unit",
                            parameters = listOf(WinRTParameterDefinition("value", "Windows.Foundation.IAsyncAction")),
                            methodRowId = 12,
                        ),
                        scalar,
                    ),
                ),
                WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                    isSealedType = true,
                    defaultInterfaceName = "Sample.Foundation.IWidget",
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                    ),
                    methods = listOf(
                        WinRTMethodDefinition(name = "refreshAsync", returnTypeName = "Windows.Foundation.IAsyncAction"),
                        WinRTMethodDefinition(name = "fetchAsync", returnTypeName = "Windows.Foundation.IAsyncOperation<String>"),
                        WinRTMethodDefinition(name = "fetchStreamAsync", returnTypeName = "Windows.Foundation.IAsyncOperation<Sample.Foundation.IStream>"),
                        WinRTMethodDefinition(name = "fetchCommandAsync", returnTypeName = "Windows.Foundation.IAsyncOperation<Microsoft.UI.Xaml.Input.ICommand>"),
                        WinRTMethodDefinition(name = "refreshWithProgressAsync", returnTypeName = "Windows.Foundation.IAsyncActionWithProgress<Int>"),
                        WinRTMethodDefinition(name = "fetchWithProgressAsync", returnTypeName = "Windows.Foundation.IAsyncOperationWithProgress<String, UInt>"),
                        WinRTMethodDefinition("consumeAsync", "Unit",
                            parameters = listOf(WinRTParameterDefinition("value", "Windows.Foundation.IAsyncAction")),
                        ),
                        scalar,
                    ),
                ),
            ),
        )

        val asyncStringBinding = KotlinProjectionPlanner()
            .plan(model)
            .single { plan -> plan.type.name == "IWidget" }
            .instanceMemberBindings
            .map(KotlinProjectionInstanceMemberBinding::returnBinding)
            .single { binding ->
                binding.kind == KotlinProjectionAbiValueKind.MappedAsyncOperation &&
                    binding.typeArguments.singleOrNull()?.kind == KotlinProjectionAbiValueKind.String
            }
        assertEquals("string", asyncStringBinding.typeArguments.single().guidSignature)

        val generated = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
        val filesByPath = generated.associateBy { it.relativePath }
        val interfaceContents = filesByPath
            .getValue("sample/foundation/IWidget.kt")
            .contents
        val supportContents = generated
            .single { file -> file.relativePath.endsWith("/WinRTModulePlatformAbiCall.kt") }
            .contents

        val widgetContents = filesByPath.getValue("sample/foundation/Widget.kt").contents.normalizedSource()
        assertTrue(widgetContents, widgetContents.contains("@WinRTAsyncActionResultMethod(slot = 6) override fun refreshAsync()"))
        assertEquals(1, Regex("@WinRTAsyncActionResultMethod").findAll(widgetContents).count())
        interfaceContents.assertExcludesAll("@WinRTAsyncActionResultMethod", "@WinRTOwnedAsyncResult")
        assertEquals(1, Regex("@WinRTOwnedAsyncResult").findAll(widgetContents).count())
        assertTrue(widgetContents, widgetContents.contains("input = \"i4\", output = \"i4\""))
        interfaceContents.assertContainsAll(
            "fun refreshAsync(): WinRTAsyncActionReference",
            "fun fetchAsync(): WinRTAsyncOperationReference<String>",
            "fun fetchStreamAsync(): WinRTAsyncOperationReference<IStream?>",
            "fun fetchCommandAsync(): WinRTAsyncOperationReference<ICommand?>",
            "fun refreshWithProgressAsync(): WinRTAsyncActionWithProgressReference<Int>",
            "fun fetchWithProgressAsync(): WinRTAsyncOperationWithProgressReference<String, UInt>",
            "fun consumeAsync(",
            "fun readAsync(number: Int): WinRTAsyncOperationReference<Int>",
        )
        interfaceContents.assertExcludesAll("CompletableFuture")
        assertEquals(8, Regex("WinRTModulePlatformAbiCall\\.callSite_").findAll(interfaceContents).count())
        val normalizedInterface = supportContents.normalizedSource()
        listOf(
            "Windows.Foundation.IAsyncAction",
            "Windows.Foundation.IAsyncOperation<String>",
            "Windows.Foundation.IAsyncOperation<Sample.Foundation.IStream>",
            "Windows.Foundation.IAsyncOperation<Microsoft.UI.Xaml.Input.ICommand>",
            "Windows.Foundation.IAsyncActionWithProgress<Int>",
            "Windows.Foundation.IAsyncOperationWithProgress<String,UInt>",
        ).forEach { abiType ->
            assertTrue(interfaceContents, normalizedInterface.contains("returnAbiType = \"$abiType\""))
        }
        assertTrue(supportContents, normalizedInterface.contains("arg0: WinRTAsyncActionReference?"))
        assertTrue(supportContents, normalizedInterface.contains("): WinRTAsyncOperationReference<String>?"))
        supportContents.assertContainsAll(
            "WinRTAsyncProjectionInterop.fromOwnedAction(",
            "WinRTAsyncProjectionInterop.fromOwnedActionWithProgress<Int>(",
            "WinRTAsyncProjectionInterop.fromOwnedOperation<String>(",
            "WinRTProjectionIntrinsic.getString(", "WinRTAsyncOperationVftblSlots.GetResults",
            "WinRTAsyncOperationWithProgressVftblSlots.GetResults",
            "WinRTAsyncProjectionInterop.toAbi", "interfaceId =", "progressHandlerInterfaceId =",
            "completedHandlerInterfaceId =",
        )
        supportContents.assertExcludesAll("resultOut =", "resultSignature =", "progressSignature =")
        assertFalse(
            supportContents,
            Regex("public val metadata_[a-f0-9]+: Guid =\\s*WinRTAsync").containsMatchIn(supportContents),
        )
        assertTrue(
            supportContents,
            Regex("public val metadata_[a-f0-9]+: Guid =\\s*Guid\\(\\\"[A-F0-9-]+\\\"\\)")
                .containsMatchIn(supportContents),
        )
        supportContents.assertContainsAll(
            "role = WinRTProjectionAbiCodecRole.FROM_ABI", "role = WinRTProjectionAbiCodecRole.TO_ABI",
        )
        assertFalse(interfaceContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_renders_generic_async_delegate_return_type_arguments() {
        val model = modelIn("Windows.Foundation",
            WinRTTypeDefinition("Windows.Foundation", "AsyncStatus", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
                enumMembers = listOf(
                    WinRTEnumMemberDefinition("Started", 0u),
                    WinRTEnumMemberDefinition("Completed", 1u),
                ),
            ),
            WinRTTypeDefinition("Windows.Foundation", "AsyncOperationCompletedHandler", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555570"),
                genericParameterCount = 1,
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("asyncInfo", "Windows.Foundation.IAsyncOperation<T0>"),
                            WinRTParameterDefinition("asyncStatus", "Windows.Foundation.AsyncStatus"),
                        ),
                    ),
                ),
            ),
            foundationInterface("IAsyncOperation", "22222222-2222-3333-4444-555555555570", 1).copy(
                properties = listOf(
                    WinRTPropertyDefinition("Completed", "Windows.Foundation.AsyncOperationCompletedHandler<T0>",
                        getterMethodName = "get_Completed",
                        getterMethodRowId = 6,
                        setterMethodName = "put_Completed",
                        setterMethodRowId = 7,
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("IAsyncOperation.kt")
            .contents

        contents.assertContainsAll("public var completed: AsyncOperationCompletedHandler<T0>")
        contents.assertExcludesAll("private class NativeProjection")
        assertEquals(0, contents.projectionCallSiteCount())
    }

    @Test
    fun generator_emits_guid_async_operation_result_readback() {
        val source = asyncResultSource(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.GuidValue, "System.Guid"))
        source.assertContainsAll("WinRTTypeSignature.guidValue()", "slot: Int): Guid =")
    }

    @Test
    fun generator_routes_async_runtime_class_results_through_the_typed_getter() {
        val source = asyncResultSource(KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.ProjectedRuntimeClass, "Sample.Foundation.WidgetResult",
            interfaceId = Guid("33333333-4444-5555-6666-777777777777"),
        ))
        source.assertContainsAll(
            "fromOwnedOperation<sample.foundation.WidgetResult>",
            "slot: Int): WidgetResult =", "WinRTTypeSignature.runtimeClass(",
        )
        source.assertExcludesAll("WidgetResult?", ".asInspectable()")
    }

    @Test
    fun generator_preserves_inspectable_ownership_in_the_async_result_type() {
        val source = asyncResultSource(KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.InspectableReference, "io.github.composefluent.winrt.runtime.IInspectableReference",
        ))
        source.assertContainsAll("slot: Int): IInspectableReference =")
        source.assertExcludesAll("IUnknownReference(")
    }

    @Test
    fun generator_reads_async_runtime_collection_result_through_the_owned_adapter() {
        val source = asyncResultSource(KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.MappedVectorView, "Windows.Foundation.Collections.IVectorView<String>",
            resolvedTypeName = "Windows.Foundation.Collections.IVectorView",
            typeArguments = listOf(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String")),
        ))
        source.assertContainsAll(
            "WinRTReadOnlyListProjection.ownedReader(", "consumesOwnedAbi = true", ".fromAbi(__abi)",
        )
    }

    @Test
    fun generator_reads_async_operation_with_progress_collection_result_through_the_owned_adapter() {
        val source = asyncResultSource(
            KotlinProjectionAbiTypeBinding(
                KotlinProjectionAbiValueKind.MappedMapView, "Windows.Foundation.Collections.IMapView<String, Int>",
                resolvedTypeName = "Windows.Foundation.Collections.IMapView",
                typeArguments = listOf(
                    KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String"),
                    KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int"),
                ),
            ),
            KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.UInt32, "UInt"),
        )
        source.assertContainsAll(
            "fromOwnedOperationWithProgress<",
            "WinRTAsyncOperationWithProgressVftblSlots.GetResults",
            "WinRTCollectionInterfaceIds.mapViewSignature(", "WinRTTypeSignature.uint32()",
            "WinRTReadOnlyDictionaryProjection.ownedReader(",
            "consumesOwnedAbi = true",
        )
    }

    @Test
    fun generator_collection_interface_adapter_preserves_the_interface_signature() {
        // CsWinRT GuidGenerator.GetSignature and IReadOnlyDictionaryMethods use the
        // declared interface GUID, including when nested inside IKeyValuePair.
        val renderer = KotlinProjectionRenderer()
        val binding = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.ProjectedInterface,
            typeName = "Sample.Foundation.IWidget",
            resolvedTypeName = "Sample.Foundation.IWidget",
        )
        val adapter = checkNotNull(renderer.collectionReferenceAdapterCode(binding)).toString()
        assertTrue(adapter, adapter.contains(checkNotNull(renderer.abiTypeSignature(binding)).toString()))
        adapter.assertContainsAll(
            "WinRTReferenceValueAdapters.generatedInterface(",
            "IWidget.Metadata.TYPE_HANDLE", "IWidget.Metadata.wrap(it)",
        )
        adapter.assertExcludesAll("object_()")
    }

    @Test
    fun generator_fails_closed_for_projected_interface_type_signature_with_unrenderable_generic_argument() {
        val renderer = KotlinProjectionRenderer()
        val binding = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.ProjectedInterface,
            typeName = "Sample.Foundation.IBox<Sample.Foundation.NativeHandle>",
            resolvedTypeName = "Sample.Foundation.IBox",
            typeArguments = listOf(
                KotlinProjectionAbiTypeBinding(
                    kind = KotlinProjectionAbiValueKind.Unsupported,
                    typeName = "Sample.Foundation.NativeHandle",
                    resolvedTypeName = "Sample.Foundation.NativeHandle",
                ),
            ),
        )

        val signature = renderer.abiTypeSignature(binding)

        assertEquals(null, signature)
    }

    @Test
    fun generator_reads_async_object_result_through_the_owning_marshaller() {
        val source = asyncResultSource(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Object, "System.Object"))
        source.assertContainsAll(
            "fromOwnedOperation<kotlin.Any?>", "WinRTObjectMarshaller.fromOwnedAbi(__abi)",
            "consumesOwnedAbi = true",
        )
    }

    @Test
    fun generator_preserves_nullable_async_projected_interface_result() {
        val source = asyncResultSource(KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.ProjectedInterface, "Sample.Foundation.IWidget?",
        ))
        source.assertContainsAll("fromOwnedOperation<sample.foundation.IWidget?>", "slot: Int): IWidget? =")
    }

    @Test
    fun planner_preserves_nullable_async_runtime_class_result_for_picker_cancellation() {
        // CsWinRT MarshalInterface<T>.FromAbi returns null for a cancelled picker.
        val resultInterface = WinRTTypeDefinition("Sample.Foundation", "IWidgetResult", WinRTTypeKind.Interface,
            iid = Guid("33333333-4444-5555-6666-777777777777"),
        )
        val result = WinRTTypeDefinition("Sample.Foundation", "WidgetResult", WinRTTypeKind.RuntimeClass,
            defaultInterfaceName = resultInterface.qualifiedName,
        )
        val planner = KotlinProjectionPlanner()
        val types = listOf(result, resultInterface).associateBy(WinRTTypeDefinition::qualifiedName)
        val nullable = planner.classifyAbiTypeBinding(
            "Windows.Foundation.IAsyncOperation<Sample.Foundation.WidgetResult?>", "Sample.Foundation", types,
        )
        val nonnull = planner.classifyAbiTypeBinding(
            "Windows.Foundation.IAsyncOperation<Sample.Foundation.WidgetResult>", "Sample.Foundation", types,
        )
        assertEquals("Sample.Foundation.WidgetResult?", nullable.typeArguments.single().typeName)
        assertEquals(nullable.typeArguments.single().interfaceId, nonnull.typeArguments.single().interfaceId)
        val source = typedAsyncSource(nullable)
        source.assertContainsAll("fromOwnedOperation<sample.foundation.WidgetResult?>", "slot: Int): WidgetResult? =")
        source.assertExcludesAll("WINRT_E_NULL_ABI_RETURN")
    }

    @Test
    fun generator_marks_async_operation_call_at_the_call_point() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "InputStreamOptions", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
            ),
            sampleInterface("IBuffer", "11111111-2222-3333-4444-555555555571"),
            sampleInterface("IInputStream", "11111111-2222-3333-4444-555555555572").copy(
                methods = listOf(
                    WinRTMethodDefinition("ReadAsync", "Windows.Foundation.IAsyncOperationWithProgress<Sample.Foundation.IBuffer, UInt>",
                        parameters = listOf(
                            WinRTParameterDefinition("buffer", "Sample.Foundation.IBuffer"),
                            WinRTParameterDefinition("count", "UInt"),
                            WinRTParameterDefinition("options", "Sample.Foundation.InputStreamOptions"),
                        ),
                        methodRowId = 17,
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
        val filesByName = generated.associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName
            .getValue("IInputStream.kt")
            .contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        contents.assertContainsAll("private class NativeProjection(", "@WinRTProjectionCallSite(")
        assertEquals(1, contents.projectionCallSiteCount())
        val normalizedContents = contents.normalizedSource()
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteArgument2: IBuffer? = buffer"))
        assertTrue(contents, normalizedContents.contains("@WinRTProjectionParameter(abiType = \"kotlin.UInt\") val __winrtCallSiteArgument3: UInt = count"))
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteArgument4: Int = InputStreamOptions.Metadata.toAbi(options)"))
        assertTrue(
            contents,
            normalizedContents.contains(
                "returnAbiType = \"Windows.Foundation.IAsyncOperationWithProgress<Sample.Foundation.IBuffer,UInt>\"",
            ),
        )
        normalizedContents.assertCallSiteResult("WinRTAsyncOperationWithProgressReference<IBuffer?, UInt>?")
        supportContents.assertContainsAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "WinRTAsyncProjectionInterop.fromOwnedOperationWithProgress<IBuffer?, UInt>(",
            "WinRTAsyncOperationWithProgressVftblSlots.GetResults",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI",
        )
        supportContents.assertExcludesAll("kind = WinRTProjectionAbiTypeKind.ENUM")
        contents.assertExcludesAll(
            "WinRTProjectionIntrinsic.callProjectedInterface(",
            "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun generator_marks_raw_abi_unit_call_at_the_call_point() {
        val model = modelIn("Sample.UI",
            WinRTTypeDefinition("Sample.UI", "IRoutedEvent", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555573"),
            ),
            WinRTTypeDefinition("Sample.UI", "RoutedEvent", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.UI.IRoutedEvent",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.UI.IRoutedEvent",
                        isDefault = true,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.UI", "IElement", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555574"),
                methods = listOf(
                    WinRTMethodDefinition("AddHandler", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("routedEvent", "Sample.UI.RoutedEvent"),
                            WinRTParameterDefinition("handler", "System.Object"),
                            WinRTParameterDefinition("handledEventsToo", "Boolean"),
                        ),
                        methodRowId = 19,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("IElement.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents
        val normalizedContents = contents.normalizedSource()

        assertTrue(contents.contains("private class NativeProjection("))
        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteArgument2: RoutedEvent? = routedEvent"))
        assertTrue(contents, normalizedContents.contains("@WinRTProjectionParameter(abiType = \"System.Object\") val __winrtCallSiteArgument3: Any? = handler"))
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteArgument4: Boolean = handledEventsToo"))
        normalizedContents.assertCallSiteResult("Unit")
        supportContents.assertContainsAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER",
        )
        contents.assertExcludesAll(
            "((routedEvent as IWinRTObject).nativeObject.pointer).asRawAddress()",
            "__handlerMarshaler.abi",
            "if (handledEventsToo) 1.toByte() else 0.toByte()",
            "WinRTProjectionIntrinsic.callUnit(", "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun generator_marks_raw_abi_projected_object_return_at_the_call_point() {
        val model = modelIn("Sample.UI",
            WinRTTypeDefinition("Sample.UI", "IWidget", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555577"),
            ),
            WinRTTypeDefinition("Sample.UI", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.UI.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(interfaceName = "Sample.UI.IWidget", isDefault = true),
                ),
            ),
            WinRTTypeDefinition("Sample.UI", "IWidgetFactory", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555578"),
                methods = listOf(
                    WinRTMethodDefinition("CreateWidget", "Sample.UI.Widget",
                        parameters = listOf(
                            WinRTParameterDefinition("input", "System.Object"),
                            WinRTParameterDefinition("count", "UInt"),
                        ),
                        methodRowId = 23,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("IWidgetFactory.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents
        val normalizedContents = contents.normalizedSource()

        assertTrue(contents.contains("private class NativeProjection("))
        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(contents, normalizedContents.contains("@WinRTProjectionParameter(abiType = \"System.Object\") val __winrtCallSiteArgument2: Any? = input"))
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteArgument3: UInt = count"))
        normalizedContents.assertCallSiteResult("Widget?")
        supportContents.assertContainsAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "reference = WinRTProjectionAbiReferenceKind.INSPECTABLE",
            "role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER",
        )
        supportContents.assertExcludesAll("role = WinRTProjectionAbiCodecRole.FROM_ABI")
        contents.assertExcludesAll(
            "WinRTProjectionIntrinsic.callProjectedRuntimeClass(",
            "PlatformAbi.allocatePointerSlot(__scope)", "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun generator_preserves_concrete_by_value_struct_descriptor_for_projected_object_call() {
        val model = modelOf(
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "Point", WinRTTypeKind.Struct,
                    fields = listOf(
                        WinRTFieldDefinition("X", "Float", rowId = 1, offset = 0, abiSize = 4, abiAlignment = 4, isBlittable = true),
                        WinRTFieldDefinition("Y", "Float", rowId = 2, offset = 4, abiSize = 4, abiAlignment = 4, isBlittable = true),
                    ),
                    layout = WinRTTypeLayout(WinRTTypeLayoutKind.Sequential, packingSize = 4, classSize = 8),
                    isBlittable = true,
                    abiSize = 8,
                    abiAlignment = 4,
                ),
            ),
            namespaceOf("Sample.UI",
                WinRTTypeDefinition("Sample.UI", "IPeer", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-55555555557a"),
                    methods = listOf(
                        WinRTMethodDefinition("GetPeerFromPoint", "Sample.UI.Peer",
                            parameters = listOf(WinRTParameterDefinition("point", "Sample.Foundation.Point")),
                            methodRowId = 7,
                        ),
                    ),
                ),
                WinRTTypeDefinition("Sample.UI", "Peer", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.UI.IPeer",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Sample.UI.IPeer", isDefault = true),
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = generated.getValue("IPeer.kt").contents
        val pointContents = generated.getValue("Point.kt").contents
        val supportContents = generated.getValue("WinRTModulePlatformAbiCall.kt").contents
        val normalizedSupportContents = supportContents.normalizedSource()

        assertEquals(0, contents.projectionCallSiteCount())
        assertEquals(1, supportContents.projectionCallSiteCount())
        assertTrue(supportContents, normalizedSupportContents.contains("arg0: Point"))
        assertTrue(supportContents, normalizedSupportContents.contains("): Peer"))
        pointContents.assertContainsAll("kind = WinRTProjectionAbiTypeKind.STRUCT", "size = 8", "alignment = 4")
        supportContents.assertExcludesAll(
            "name = \"sample.foundation.Point\"", "Point.Metadata.copyTo",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI",
        )
        assertFalse(contents.contains("WinRTProjectionIntrinsic.callProjectedRuntimeClass("))
    }

    @Test
    fun generator_routes_raw_abi_object_returns_through_projection_intrinsic() {
        val model = modelIn("Sample.UI",
            WinRTTypeDefinition("Sample.UI", "IValueConverter", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555579"),
                methods = listOf(
                    WinRTMethodDefinition("Convert", "System.Object",
                        parameters = listOf(
                            WinRTParameterDefinition("value", "System.Object"),
                            WinRTParameterDefinition("targetType", "Windows.UI.Xaml.Interop.TypeName"),
                            WinRTParameterDefinition("parameter", "System.Object"),
                            WinRTParameterDefinition("language", "String"),
                        ),
                        methodRowId = 24,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("IValueConverter.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents
        val normalizedContents = contents.normalizedSource()

        assertTrue(contents.contains("private class NativeProjection("))
        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(contents, normalizedContents.contains("@WinRTProjectionCallSite(returnAbiType = \"System.Object\")"))
        assertEquals(2, Regex("@WinRTProjectionParameter\\(abiType = \\\"System\\.Object\\\"\\)").findAll(contents).count())
        normalizedContents.assertCallSiteResult("Any?")
        supportContents.assertContainsAll(
            "kind = WinRTProjectionAbiTypeKind.STRUCT", "size = 16",
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "reference = WinRTProjectionAbiReferenceKind.INSPECTABLE",
            "role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI", "WinRTObjectMarshaller.fromOwnedAbi(__abi)",
            "consumesOwnedAbi = true",
        )
        // The converter's TypeName input owns its input factory, not its output/array ABI policy.
        val typeNameInputCall = "WinRTSystemProjectionMarshalers.createTypeNameInputMarshaler("
        assertTrue(supportContents, supportContents.contains(typeNameInputCall))
        val typeNameInputCodec = supportContents.substringBefore(typeNameInputCall)
            .substringAfterLast("@WinRTProjectionAbiCodec(")
        assertTrue(typeNameInputCodec, typeNameInputCodec.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertTrue(typeNameInputCodec, typeNameInputCodec.lowercase().contains("type = \"windows.ui.xaml.interop.typename\""))
        supportContents.assertContainsAll(
            "role = WinRTProjectionAbiCodecRole.COPY_TO_ABI",
            "WinRTSystemProjectionMarshalers.copyTypeNameTo(",
            "role = WinRTProjectionAbiCodecRole.DISPOSE_ABI",
            "WinRTSystemProjectionMarshalers.disposeTypeNameAbi(",
        )
        contents.assertExcludesAll("PlatformAbi.allocatePointerSlot(__scope)", "ComVtableInvoker.invokeGenericArgs")
    }

    @Test
    fun generator_marks_raw_abi_inspectable_factory_return_at_the_call_point() {
        val model = modelIn("Sample.UI",
            WinRTTypeDefinition("Sample.UI", "IWidget", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555580"),
            ),
            WinRTTypeDefinition("Sample.UI", "Color", WinRTTypeKind.Struct,
                fields = listOf(
                    WinRTFieldDefinition("A", "Byte"),
                    WinRTFieldDefinition("R", "Byte"),
                    WinRTFieldDefinition("G", "Byte"),
                    WinRTFieldDefinition("B", "Byte"),
                ),
            ),
            WinRTTypeDefinition("Sample.UI", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555581"),
                methods = listOf(WinRTMethodDefinition("Invoke", "Unit", parameters = emptyList())),
            ),
            WinRTTypeDefinition("Sample.UI", "IWidgetFactory", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555582"),
                methods = listOf(
                    WinRTMethodDefinition("CreateWithHandler", "Sample.UI.Widget",
                        parameters = listOf(
                            WinRTParameterDefinition("title", "String"),
                            WinRTParameterDefinition("value", "System.Object"),
                            WinRTParameterDefinition("color", "Sample.UI.Color"),
                            WinRTParameterDefinition("handler", "Sample.UI.WidgetHandler"),
                        ),
                        methodRowId = 25,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.UI", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.UI.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.UI.IWidget", isDefault = true),
                ),
                activation = WinRTActivationShape(
                    isActivatable = true,
                    activatableFactoryInterfaceName = "Sample.UI.IWidgetFactory",
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("Widget.kt").contents
        val colorContents = filesByName.getValue("Color.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents
        val normalizedContents = contents.normalizedSource()

        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(contents, normalizedContents.contains("@WinRTProjectionParameter(abiType = \"System.Object\")"))
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteArgument5: WidgetHandler? = handler"))
        normalizedContents.assertCallSiteResult("IInspectableReference")
        assertTrue(colorContents, colorContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        supportContents.assertContainsAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER",
        )
        supportContents.assertExcludesAll(
            "name = \"sample.ui.Color\"", "Color.Metadata.copyTo",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI",
        )
        contents.assertExcludesAll(
            "it.asInspectable()",
            "WinRTProjectionIntrinsic.callProjectedInterface(",
            "ComVtableInvoker.invokeGenericArgs(instance = acquire().pointer",
        )
    }

    @Test
    fun generator_marks_composable_factory_return_at_the_call_point() {
        val model = modelIn("Sample.UI",
            WinRTTypeDefinition("Sample.UI", "IWidget", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555583"),
            ),
            WinRTTypeDefinition("Sample.UI", "IWidgetFactory", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555584"),
                methods = listOf(
                    WinRTMethodDefinition("CreateInstance", "Sample.UI.Widget",
                        parameters = listOf(
                            WinRTParameterDefinition("firstIndex", "Int"),
                            WinRTParameterDefinition("length", "UInt"),
                            WinRTParameterDefinition("baseInterface", "Object"),
                            WinRTParameterDefinition("innerInterface", "Object"),
                        ),
                        methodRowId = 26,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.UI", "Widget", WinRTTypeKind.RuntimeClass,
                isSealedType = true,
                defaultInterfaceName = "Sample.UI.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.UI.IWidget", isDefault = true),
                ),
                activation = WinRTActivationShape(
                    isActivatable = true,
                    factories = listOf(composableFactory("Sample.UI.IWidgetFactory")),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("Widget.kt").contents
        val callSiteSupport = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents
        val createInstance = contents.substringAfter("internal fun __winrtCompose_createInstance").substringBefore("internal fun __winrtCompose_createInstanceForSubclass")

        createInstance.assertContainsAll(
            "@WinRTProjectionCallSite(", "WinRTCallSiteResultKind.CALLER_OWNED",
            "WinRTComposableFactoryResult",
            "ComWrappersSupport.attachComposableFactoryResult(__factoryResult,",
            "DEFAULT_INTERFACE_IID", "PlatformAbi.nullPointer",
        )
        createInstance.assertExcludesAll(
            "CALLER_OUT", "resultFactory", "__resultRef", "__innerOut", "return __result", "__resultOut",
            "WinRTProjectionIntrinsic.callProjectedInterface(",
            "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun generator_ignores_composable_factory_methods_returning_other_runtime_classes() {
        val model = modelIn("Sample.UI",
            WinRTTypeDefinition("Sample.UI", "IWidget", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555593"),
            ),
            WinRTTypeDefinition("Sample.UI", "IOtherWidget", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555594"),
            ),
            WinRTTypeDefinition("Sample.UI", "OtherWidget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.UI.IOtherWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.UI.IOtherWidget", isDefault = true),
                ),
            ),
            WinRTTypeDefinition("Sample.UI", "IWidgetFactory", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555595"),
                methods = listOf(
                    WinRTMethodDefinition("CreateInstance", "Sample.UI.Widget",
                        parameters = listOf(
                            WinRTParameterDefinition("baseInterface", "Object"),
                            WinRTParameterDefinition("innerInterface", "Object"),
                        ),
                        methodRowId = 26,
                    ),
                    WinRTMethodDefinition("CreateOther", "Sample.UI.OtherWidget",
                        parameters = listOf(
                            WinRTParameterDefinition("baseInterface", "Object"),
                            WinRTParameterDefinition("innerInterface", "Object"),
                        ),
                        methodRowId = 27,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.UI", "Widget", WinRTTypeKind.RuntimeClass,
                isSealedType = true,
                defaultInterfaceName = "Sample.UI.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.UI.IWidget", isDefault = true),
                ),
                activation = WinRTActivationShape(
                    isActivatable = true,
                    factories = listOf(composableFactory("Sample.UI.IWidgetFactory")),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Widget.kt")
            .contents

        contents.assertContainsAll(
            "public constructor() : this(Metadata.__winrtCompose_createInstance(), kotlin.Unit)",
            "internal fun __winrtCompose_createInstance()",
        )
        contents.assertExcludesAll("Metadata.__winrtCompose_createOther", "internal fun __winrtCompose_createOther()")
    }

    @Test
    fun generator_emits_composable_constructors_from_all_attributed_factory_interfaces() {
        val model = modelIn("Sample.UI",
            WinRTTypeDefinition("Sample.UI", "IWidget", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555585"),
            ),
            WinRTTypeDefinition("Sample.UI", "IWidgetFactory", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555586"),
                methods = listOf(
                    WinRTMethodDefinition("CreateInstance", "Sample.UI.Widget",
                        parameters = listOf(
                            WinRTParameterDefinition("baseInterface", "System.Object"),
                            WinRTParameterDefinition("innerInterface", "System.Object"),
                        ),
                        methodRowId = 27,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.UI", "IWidgetNamedFactory", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555587"),
                methods = listOf(
                    WinRTMethodDefinition("CreateWithName", "Sample.UI.Widget",
                        parameters = listOf(
                            WinRTParameterDefinition("name", "String"),
                            WinRTParameterDefinition("baseInterface", "System.Object"),
                            WinRTParameterDefinition("innerInterface", "System.Object"),
                        ),
                        methodRowId = 28,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.UI", "Widget", WinRTTypeKind.RuntimeClass,
                isSealedType = true,
                defaultInterfaceName = "Sample.UI.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.UI.IWidget", isDefault = true),
                ),
                activation = WinRTActivationShape(
                    factories = listOf(
                        WinRTAttributedFactoryShape(
                            interfaceName = "Sample.UI.IWidgetFactory",
                            kind = WinRTAttributedFactoryKind.Composable,
                            isVisible = true,
                        ),
                        WinRTAttributedFactoryShape(
                            interfaceName = "Sample.UI.IWidgetNamedFactory",
                            kind = WinRTAttributedFactoryKind.Composable,
                            isVisible = true,
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Widget.kt")
            .contents

        contents.assertContainsAll(
            "public constructor() : this(Metadata.__winrtCompose_createInstance(), kotlin.Unit)",
            "public constructor(name: String) : this(Metadata.__winrtCompose_createWithName(name), kotlin.Unit)",
            "internal fun __winrtCompose_createInstance()", "internal fun __winrtCompose_createWithName(name: String)",
            "IWidgetFactory.Metadata.CREATEINSTANCE_SLOT",
            "IWidgetNamedFactory.Metadata.CREATEWITHNAME_SLOT",
            "_iWidgetFactoryCache ?: _iWidgetFactoryMake()",
            "_iWidgetNamedFactoryCache ?: _iWidgetNamedFactoryMake()",
            "val __factory = _iWidgetFactory", "val __factory = _iWidgetNamedFactory",
        )
        contents.assertExcludesAll("fun acquire(factoryInterfaceIid: Guid)")
    }

    @Test
    fun generator_marks_derived_composable_factory_call_at_the_call_point() {
        val model = modelIn("Sample.UI",
            WinRTTypeDefinition("Sample.UI", "IWidget", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555585"),
            ),
            WinRTTypeDefinition("Sample.UI", "IWidgetFactory", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555586"),
                methods = listOf(
                    WinRTMethodDefinition("CreateInstance", "Sample.UI.Widget",
                        parameters = listOf(
                            WinRTParameterDefinition("baseInterface", "System.Object"),
                            WinRTParameterDefinition("innerInterface", "System.Object"),
                        ),
                        methodRowId = 27,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.UI", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.UI.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.UI.IWidget",
                        isDefault = true,
                        isOverridable = true,
                    ),
                ),
                activation = WinRTActivationShape(
                    isActivatable = true,
                    factories = listOf(composableFactory("Sample.UI.IWidgetFactory")),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("Widget.kt").contents
        val callSiteSupport = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents
        val publicConstructor = contents.substringAfter("public constructor()")
            .substringBefore("override fun equals")
        val createInstanceForSubclass = contents.substringAfter("internal fun __winrtCompose_createInstanceForSubclass")
            .substringBefore("internal fun __winrtCompose_createInstanceForSubclass")

        assertTrue(publicConstructor.contains("WinRTAuthoringSupportIntrinsic.ensureInitialized()"))
        assertTrue(publicConstructor.indexOf("WinRTAuthoringSupportIntrinsic.ensureInitialized()") < publicConstructor.indexOf("Metadata.__winrtCompose_createInstanceForSubclass"))
        publicConstructor.assertContainsAll(
            "Metadata.__winrtCompose_createInstanceForSubclass", "Metadata.DEFAULT_INTERFACE_IID",
        )
        createInstanceForSubclass.assertContainsAll(
            "createComposableCCWForObject", "outerInterfaceId", "DEFAULT_INTERFACE_IID",
        )
        assertEquals(0, createInstanceForSubclass.projectionCallSiteCount())
        assertTrue(createInstanceForSubclass.contains("WinRTModulePlatformAbiCall.callSite_"))
        assertEquals(1, callSiteSupport.projectionCallSiteCount())
        callSiteSupport.assertContainsAll("WinRTCallSiteResultKind.CALLER_OWNED", "WinRTComposableFactoryResult")
        createInstanceForSubclass.assertContainsAll("__baseInterface")
        createInstanceForSubclass.assertExcludesAll(
            "CALLER_OUT", "resultFactory", "__innerOut", "__resultOut", "WinRTProjectionIntrinsic.callUnit(",
            "ComVtableInvoker.invokeArgs", "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun generator_queries_composable_overridable_interfaces_from_non_delegating_inner() {
        val model = modelIn("Sample.UI",
            WinRTTypeDefinition("Sample.UI", "IWidget", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555585"),
            ),
            WinRTTypeDefinition("Sample.UI", "IWidgetOverrides", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555586"),
                methods = listOf(WinRTMethodDefinition(name = "OnPulse", returnTypeName = "Unit", methodRowId = 27)),
            ),
            WinRTTypeDefinition("Sample.UI", "IWidgetFactory", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555587"),
                methods = listOf(
                    WinRTMethodDefinition("CreateInstance", "Sample.UI.Widget",
                        parameters = listOf(
                            WinRTParameterDefinition("baseInterface", "System.Object"),
                            WinRTParameterDefinition("innerInterface", "System.Object"),
                        ),
                        methodRowId = 28,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.UI", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.UI.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.UI.IWidget", isDefault = true),
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.UI.IWidgetOverrides",
                        isOverridable = true,
                    ),
                ),
                methods = listOf(WinRTMethodDefinition(name = "OnPulse", returnTypeName = "Unit", methodRowId = 27)),
                activation = WinRTActivationShape(
                    isActivatable = true,
                    factories = listOf(composableFactory("Sample.UI.IWidgetFactory")),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Widget.kt")
            .contents
        val overrideCache = contents.substringAfter("private val _iWidgetOverrides")
            .substringBefore("protected open fun onPulse")

        assertTrue(
            overrideCache,
            overrideCache.contains("Metadata.acquireInterface(winRTComposableObjectReference?.inner ?: nativeObject"),
        )
        assertFalse(
            overrideCache,
            Regex("""Metadata\.acquireInterface\(nativeObject,\s+IWidgetOverrides\.Metadata\.IID""")
                .containsMatchIn(overrideCache),
        )
        contents.assertContainsAll("protected open fun onPulse()", "__winrtAuthoringInvokeOnPulse")
    }

    @Test
    fun generator_marks_mapped_collection_return_at_the_call_point() {
        val model = modelIn("Sample.UI",
            WinRTTypeDefinition("Sample.UI", "Orientation", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
                enumMembers = listOf(
                    WinRTEnumMemberDefinition("Horizontal", 0u),
                    WinRTEnumMemberDefinition("Vertical", 1u),
                ),
            ),
            WinRTTypeDefinition("Sample.UI", "SnapPointsAlignment", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
                enumMembers = listOf(WinRTEnumMemberDefinition("Near", 0u), WinRTEnumMemberDefinition("Far", 1u)),
            ),
            WinRTTypeDefinition("Sample.UI", "IScrollSnapPointsInfo", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555585"),
                methods = listOf(
                    WinRTMethodDefinition("GetIrregularSnapPoints", "Windows.Foundation.Collections.IVectorView<Float>",
                        parameters = listOf(
                            WinRTParameterDefinition("orientation", "Sample.UI.Orientation"),
                            WinRTParameterDefinition("alignment", "Sample.UI.SnapPointsAlignment"),
                        ),
                        methodRowId = 27,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("IScrollSnapPointsInfo.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents
        val normalizedContents = contents.normalizedSource()

        contents.assertContainsAll("private class NativeProjection(", "@WinRTProjectionCallSite(")
        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(
            contents,
            normalizedContents.contains(
                "@WinRTProjectionCallSite(returnAbiType = \"Windows.Foundation.Collections.IVectorView<Float>\")",
            ),
        )
        normalizedContents.assertCallSiteResult("List<Float>?")
        supportContents.assertContainsAll(
            "name = \"Windows.Foundation.Collections.IVectorView<Float>\"",
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI",
        )
        supportContents.assertExcludesAll("kind = WinRTProjectionAbiTypeKind.ENUM")
        contents.assertExcludesAll(
            "object : AbstractList<Float>(), List<Float>, IWinRTObject",
            "PlatformAbi.allocatePointerSlot(__scope)", "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun generator_marks_struct_and_array_result_abi_calls_at_the_call_points() {
        val contract = WinRTTypeDefinition("Sample.UI", "ICoordinateConverter", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555586"),
            methods = listOf(
                WinRTMethodDefinition("ConvertLocalToScreen", "Sample.Foundation.PointInt32",
                    parameters = listOf(WinRTParameterDefinition("localPoint", "Sample.Foundation.Point")),
                    methodRowId = 30,
                ),
                WinRTMethodDefinition("ConvertLocalToScreen", "Array<Sample.Foundation.PointInt32>",
                    parameters = listOf(WinRTParameterDefinition("localPoints", "Array<Sample.Foundation.Point>")),
                    methodRowId = 31,
                ),
                WinRTMethodDefinition("ConvertLocalToScreen", "Array<Sample.Foundation.PointInt32>",
                    parameters = listOf(
                        WinRTParameterDefinition("localPoints", "Array<Sample.Foundation.Point>"),
                        WinRTParameterDefinition("roundingMode", "Sample.UI.RoundingMode"),
                    ),
                    methodRowId = 32,
                ),
            ),
        )
        val model = modelOf(
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "Point", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("X", "Float"), WinRTFieldDefinition("Y", "Float")),
                ),
                WinRTTypeDefinition("Sample.Foundation", "PointInt32", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("X", "Int32"), WinRTFieldDefinition("Y", "Int32")),
                ),
            ),
            namespaceOf("Sample.UI",
                WinRTTypeDefinition("Sample.UI", "RoundingMode", WinRTTypeKind.Enum,
                    enumUnderlyingType = WinRTIntegralType.Int32,
                    enumMembers = listOf(
                        WinRTEnumMemberDefinition("None", 0u),
                        WinRTEnumMemberDefinition("Nearest", 1u),
                    ),
                ),
                contract,
                WinRTTypeDefinition("Sample.UI", "CoordinateConverter", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.UI.ICoordinateConverter",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Sample.UI.ICoordinateConverter", isDefault = true),
                    ),
                    methods = contract.methods,
                ),
            ),
        )

        val files = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = files.getValue("CoordinateConverter.kt").contents
        val interfaceContents = files.getValue("ICoordinateConverter.kt").contents
        val pointContents = files.getValue("Point.kt").contents
        val pointInt32Contents = files.getValue("PointInt32.kt").contents
        val support = files.getValue("WinRTModulePlatformAbiCall.kt").contents
        val normalizedInterfaceContents = support.normalizedSource()

        assertTrue(contents, contents.memberBody("override fun convertLocalToScreen").contains("_defaultInterface"))
        interfaceContents.assertContainsAll(
            "fun convertLocalToScreen(localPoint: Point): PointInt32",
            "ICoordinateConverter.Metadata.CONVERTLOCALTOSCREEN_30_SLOT",
        )
        assertEquals(3, support.projectionCallSiteCount())
        assertEquals(2, Regex("WinRTCallSiteParameterDirection\\.PASS_ARRAY").findAll(support).count())
        assertTrue(
            interfaceContents,
            normalizedInterfaceContents.contains("): PointInt32"),
        )
        assertEquals(
            2,
            Regex("\\): Array<PointInt32>")
                .findAll(normalizedInterfaceContents)
                .count(),
        )
        assertTrue(pointContents, pointContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertTrue(pointInt32Contents, pointInt32Contents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertTrue(files.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertTrue(interfaceContents.contains("fun convertLocalToScreen(localPoints: Array<Point>): Array<PointInt32>"))
        assertTrue(pointInt32Contents, pointInt32Contents.contains("fun fromAbi("))
        assertFalse(interfaceContents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(contents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_applies_winui_bindable_collection_mappings() {
        val model = modelIn("Sample.UI",
            WinRTTypeDefinition("Sample.UI", "IBindableItemsView", WinRTTypeKind.Interface,
                iid = Guid("87654321-2222-3333-4444-555555555555"),
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Microsoft.UI.Xaml.Interop.IBindableIterable",
                    ),
                ),
                methods = listOf(WinRTMethodDefinition("snapshot", "Microsoft.UI.Xaml.Interop.IBindableVector")),
                properties = listOf(
                    WinRTPropertyDefinition("Items", "Microsoft.UI.Xaml.Interop.IBindableVector",
                        getterMethodName = "get_Items",
                    ),
                ),
            ),
        )

        val file = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("/IBindableItemsView.kt") }

        file.contents.assertContainsAll(
            "public interface IBindableItemsView : Iterable<Any?>",
            "fun snapshot(): MutableList<Any?>", "val items: MutableList<Any?>",
        )
    }

    @Test
    fun generator_projects_read_only_iterable_and_vector_view_runtime_surfaces() {
        val model = modelOf(
            namespaceOf("Windows.Foundation.Collections",
                collectionInterface("IIterable", "22222222-2222-3333-4444-555555555551", 1),
                collectionInterface("IVectorView", "22222222-2222-3333-4444-555555555552", 1),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("INameIterable", "11111111-2222-3333-4444-555555555551").copy(
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IIterable<String>",
                        ),
                    ),
                ),
                sampleInterface("INameList", "11111111-2222-3333-4444-555555555552").copy(
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IVectorView<String>",
                        ),
                    ),
                ),
                WinRTTypeDefinition("Sample.Foundation", "NameIterable", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Foundation.INameIterable",
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Sample.Foundation.INameIterable",
                            isDefault = true,
                        ),
                    ),
                ),
                WinRTTypeDefinition("Sample.Foundation", "NameList", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Foundation.INameList",
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Sample.Foundation.INameList",
                            isDefault = true,
                        ),
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val iterableContents = files.getValue("NameIterable.kt").contents
        val listContents = files.getValue("NameList.kt").contents

        iterableContents.assertContainsAll("Iterable<String> {", "override fun iterator(): Iterator<String>")
        if (iterableContents.contains("_iNameIterableProjection")) {
            assertTrue(iterableContents, iterableContents.contains("_iNameIterableProjection.iterator()"))
        } else {
            assertTrue(
                iterableContents,
                iterableContents.contains("IIterable.Metadata.FIRST_SLOT") ||
                    iterableContents.contains("WinRTIterableProjection.fromAbi"),
            )
            if (!iterableContents.contains("WinRTIterableProjection.fromAbi")) {
                iterableContents.assertContainsAll(
                    "IIterator.Metadata.CURRENT_GETTER_SLOT", "IIterator.Metadata.HASCURRENT_GETTER_SLOT",
                    "IIterator.Metadata.MOVENEXT_SLOT",
                )
            }
        }

        listContents.assertContainsAll(
            "List<String> {", "override val size: Int", "override fun `get`(index: Int): String",
            "private val _iVectorView: IUnknownReference",
            "WinRTReadOnlyListProjection.fromAbi(_iVectorView.acquireOwnedPointer().asRawAddress()",
        )
    }

    @Test
    fun generator_projects_read_only_map_view_runtime_surface() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("INameMap", "11111111-2222-3333-4444-555555555553").copy(
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Windows.Foundation.Collections.IMapView<String, Int>",
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "NameMap", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.INameMap",
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.INameMap",
                        isDefault = true,
                    ),
                ),
            ),
        )

        val mapContents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("NameMap.kt")
            .contents

        mapContents.assertContainsAll(
            "Map<String, Int>", "WinRTReadOnlyDictionaryProjection.fromAbi",
            "WinRTReadOnlyDictionaryProjection.count(",
        )
        val iid = WinRTCollectionInterfaceIds.mapView(WinRTTypeSignature.string(), WinRTTypeSignature.int32())
        assertTrue(mapContents, mapContents.contains("Guid(\"$iid\")"))
        if (!mapContents.contains("WinRTReadOnlyDictionaryProjection.fromAbi")) {
            mapContents.assertContainsAll(
                "IMapView.Metadata.LOOKUP_SLOT", "IMapView.Metadata.HASKEY_SLOT",
                "IIterable.Metadata.FIRST_SLOT", "IIterator.Metadata.CURRENT_GETTER_SLOT",
                "IKeyValuePair.Metadata.KEY_GETTER_SLOT", "IKeyValuePair.Metadata.VALUE_GETTER_SLOT",
            )
        }
    }

    @Test
    fun generator_substitutes_generic_collection_closure_arguments() {
        val model = modelOf(
            namespaceOf("Windows.Foundation.Collections",
                collectionInterface("IKeyValuePair", "11111111-1111-1111-1111-111111111111", 2),
                collectionInterface("IIterable", "22222222-2222-2222-2222-222222222222", 1),
                collectionInterface("IVector", "55555555-5555-5555-5555-555555555555", 1).copy(
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IIterable<T0>",
                        ),
                    ),
                    methods = listOf(
                        WinRTMethodDefinition("GetAt", "T0", parameters = listOf(WinRTParameterDefinition("index", "UInt"))),
                        WinRTMethodDefinition("SetAt", "Unit", parameters = listOf(WinRTParameterDefinition("index", "UInt"), WinRTParameterDefinition("value", "T0"))),
                        WinRTMethodDefinition("InsertAt", "Unit", parameters = listOf(WinRTParameterDefinition("index", "UInt"), WinRTParameterDefinition("value", "T0"))),
                        WinRTMethodDefinition("RemoveAt", "Unit", parameters = listOf(WinRTParameterDefinition("index", "UInt"))),
                        WinRTMethodDefinition("Append", "Unit", parameters = listOf(WinRTParameterDefinition("value", "T0"))),
                        WinRTMethodDefinition("Clear", "Unit"),
                    ),
                    properties = listOf(WinRTPropertyDefinition("Size", "UInt", getterMethodName = "get_Size")),
                ),
                collectionInterface("IMap", "66666666-6666-6666-6666-666666666666", 2).copy(
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IIterable<Windows.Foundation.Collections.IKeyValuePair<T0, T1>>",
                        ),
                    ),
                    methods = listOf(
                        WinRTMethodDefinition("Lookup", "T1", parameters = listOf(WinRTParameterDefinition("key", "T0"))),
                        WinRTMethodDefinition("HasKey", "Boolean", parameters = listOf(WinRTParameterDefinition("key", "T0"))),
                        WinRTMethodDefinition("Insert", "Boolean", parameters = listOf(WinRTParameterDefinition("key", "T0"), WinRTParameterDefinition("value", "T1"))),
                        WinRTMethodDefinition("Remove", "Unit", parameters = listOf(WinRTParameterDefinition("key", "T0"))),
                        WinRTMethodDefinition("Clear", "Unit"),
                    ),
                    properties = listOf(WinRTPropertyDefinition("Size", "UInt", getterMethodName = "get_Size")),
                ),
                collectionInterface("IMapView", "33333333-3333-3333-3333-333333333333", 2).copy(
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IIterable<Windows.Foundation.Collections.IKeyValuePair<T0, T1>>",
                        ),
                    ),
                ),
                collectionInterface("IObservableVector", "77777777-7777-7777-7777-777777777777", 1).copy(
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IVector<T0>",
                        ),
                    ),
                ),
                collectionInterface("IObservableMap", "88888888-8888-8888-8888-888888888888", 2).copy(
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IMap<T0, T1>",
                        ),
                    ),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("IObjectMap", "44444444-4444-4444-4444-444444444444").copy(
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IMapView<String, System.Object>",
                        ),
                    ),
                ),
                WinRTTypeDefinition("Sample.Foundation", "ObjectMap", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Foundation.IObjectMap",
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Sample.Foundation.IObjectMap",
                            isDefault = true,
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }

        val mapViewInterfaceContents = filesByName.getValue("IMapView.kt").contents
        assertTrue(mapViewInterfaceContents, mapViewInterfaceContents.contains("public interface IMapView<T0, T1>"))
        assertTrue(mapViewInterfaceContents, mapViewInterfaceContents.containsIgnoringWhitespace("Iterable<Map.Entry<T0, T1>>"))
        assertFalse(mapViewInterfaceContents, mapViewInterfaceContents.contains("private class NativeProjection"))
        assertEquals(0, mapViewInterfaceContents.projectionCallSiteCount())
        mapViewInterfaceContents.assertExcludesAll("import T0", "import T1")

        val iterableInterfaceContents = filesByName.getValue("IIterable.kt").contents
        iterableInterfaceContents.assertContainsAll("public interface IIterable<T0>")
        iterableInterfaceContents.assertExcludesAll("private class NativeProjection", "import T0")

        val observableVectorContents = filesByName.getValue("IObservableVector.kt").contents
        observableVectorContents.assertContainsAll("MutableList<T0>")
        observableVectorContents.assertExcludesAll("private class NativeProjection")
        assertEquals(0, observableVectorContents.projectionCallSiteCount())

        val observableMapContents = filesByName.getValue("IObservableMap.kt").contents
        observableMapContents.assertContainsAll("MutableMap<T0, T1>")
        observableMapContents.assertExcludesAll("private class NativeProjection")
        assertEquals(0, observableMapContents.projectionCallSiteCount())

        val mapContents = filesByName
            .getValue("ObjectMap.kt")
            .contents

        mapContents.assertContainsAll("Map<String, Any?>,", "Map.Entry<String, Any?>")
        mapContents.assertExcludesAll("T0", "T1", "Unsupported")
        val generatedContents = filesByName.combinedContents()
        assertFalse(
            generatedContents,
            Regex("(?:returnAbiType|abiType|name|type) = \\\"[^\\\"]*\\bT[01]\\b[^\\\"]*\\\"")
                .containsMatchIn(generatedContents),
        )
    }

    @Test
    fun generator_suppresses_redundant_collection_surfaces_for_runtime_class_mappings() {
        val model = modelOf(
            namespaceOf("Windows.Foundation.Collections",
                collectionInterface("IKeyValuePair", "11111111-1111-1111-1111-111111111111", 2).copy(
                    properties = listOf(
                        WinRTPropertyDefinition("Key", "T0", getterMethodName = "get_Key"),
                        WinRTPropertyDefinition("Value", "T1", getterMethodName = "get_Value"),
                    ),
                ),
                collectionInterface("IIterable", "22222222-2222-2222-2222-222222222222", 1).copy(
                    methods = listOf(WinRTMethodDefinition("First", "Windows.Foundation.Collections.IIterator<T0>")),
                ),
                collectionInterface("IIterator", "22222222-2222-2222-2222-222222222223", 1),
                collectionInterface("IVector", "33333333-3333-3333-3333-333333333333", 1).copy(
                    implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IIterable<T0>")),
                    methods = listOf(
                        WinRTMethodDefinition("GetAt", "T0", parameters = listOf(WinRTParameterDefinition("index", "UInt"))),
                        WinRTMethodDefinition("SetAt", "Unit", parameters = listOf(WinRTParameterDefinition("index", "UInt"), WinRTParameterDefinition("value", "T0"))),
                        WinRTMethodDefinition("InsertAt", "Unit", parameters = listOf(WinRTParameterDefinition("index", "UInt"), WinRTParameterDefinition("value", "T0"))),
                        WinRTMethodDefinition("RemoveAt", "Unit", parameters = listOf(WinRTParameterDefinition("index", "UInt"))),
                        WinRTMethodDefinition("Append", "Unit", parameters = listOf(WinRTParameterDefinition("value", "T0"))),
                        WinRTMethodDefinition("Clear", "Unit"),
                    ),
                    properties = listOf(WinRTPropertyDefinition("Size", "UInt", getterMethodName = "get_Size")),
                ),
                collectionInterface("IMap", "44444444-4444-4444-4444-444444444444", 2).copy(
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IIterable<Windows.Foundation.Collections.IKeyValuePair<T0, T1>>"),
                    ),
                    methods = listOf(
                        WinRTMethodDefinition("Lookup", "T1", parameters = listOf(WinRTParameterDefinition("key", "T0"))),
                        WinRTMethodDefinition("HasKey", "Boolean", parameters = listOf(WinRTParameterDefinition("key", "T0"))),
                        WinRTMethodDefinition("Insert", "Boolean", parameters = listOf(WinRTParameterDefinition("key", "T0"), WinRTParameterDefinition("value", "T1"))),
                        WinRTMethodDefinition("Remove", "Unit", parameters = listOf(WinRTParameterDefinition("key", "T0"))),
                        WinRTMethodDefinition("Clear", "Unit"),
                    ),
                    properties = listOf(WinRTPropertyDefinition("Size", "UInt", getterMethodName = "get_Size")),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("IStringVector", "55555555-5555-5555-5555-555555555555").copy(
                    implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IVector<String>")),
                ),
                sampleRuntimeClass("StringVector"),
                sampleInterface("IStringIntMap", "66666666-6666-6666-6666-666666666666").copy(
                    implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IMap<String, Int>")),
                ),
                sampleRuntimeClass("StringIntMap"),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val vectorContents = filesByName.getValue("StringVector.kt").contents
        val mapContents = filesByName.getValue("StringIntMap.kt").contents
        val vectorInterfaceContents = filesByName.getValue("IStringVector.kt").contents
        val mapInterfaceContents = filesByName.getValue("IStringIntMap.kt").contents

        vectorContents.assertContainsAll(
            "MutableList<String> {",
            "internal var __iStringVectorVectorCollectionCache: MutableList<String>? = null",
            "private val __iStringVectorVectorCollection: MutableList<String>",
            "publishGeneratedWinRTValue(",
        )
        vectorContents.assertExcludesAll(
            "__iStringVectorIterableCollection", "Iterable<String>,", "fun first(", "fun getAt(",
            "public fun clear(", "public val size", "by lazy(LazyThreadSafetyMode.PUBLICATION)",
        )
        vectorInterfaceContents.assertContainsAll(
            "private class NativeProjection(",
            "internal var __iStringVectorVectorCollectionCache: MutableList<String>? = null",
            "publishGeneratedWinRTValue(",
        )
        vectorInterfaceContents.assertExcludesAll("by lazy(LazyThreadSafetyMode.PUBLICATION)")

        mapContents.assertContainsAll(
            "MutableMap<String, Int>,", "Iterable<Map.Entry<String, Int>> {",
            "internal var __iStringIntMapMapCollectionCache: MutableMap<String, Int>? = null",
            "private val __iStringIntMapMapCollection: MutableMap<String, Int>",
            "publishGeneratedWinRTValue(",
        )
        mapContents.assertExcludesAll(
            "__iStringIntMapIterableCollection", "fun first(", "fun lookup(", "fun hasKey(",
            "public fun remove(key: String)", "public val size", "by lazy(LazyThreadSafetyMode.PUBLICATION)",
        )
        mapInterfaceContents.assertContainsAll(
            "private class NativeProjection(",
            "internal var __iStringIntMapMapCollectionCache: MutableMap<String, Int>? = null",
            "publishGeneratedWinRTValue(",
        )
        mapInterfaceContents.assertExcludesAll("by lazy(LazyThreadSafetyMode.PUBLICATION)")
    }

    @Test
    fun generator_keeps_custom_members_named_like_collection_abi_members() {
        val model = modelOf(
            namespaceOf("Windows.Foundation.Collections",
                collectionInterface("IIterable", "11111111-2222-3333-4444-555555555601", 1).copy(
                    methods = listOf(WinRTMethodDefinition("First", "Windows.Foundation.Collections.IIterator<T0>")),
                ),
                collectionInterface("IIterator", "11111111-2222-3333-4444-555555555603", 1),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("IRemovableGroup", "11111111-2222-3333-4444-555555555602").copy(
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IIterable<String>"),
                    ),
                    methods = listOf(
                        WinRTMethodDefinition("Remove", "Unit", parameters = listOf(WinRTParameterDefinition("value", "String"))),
                    ),
                ),
                sampleRuntimeClass("RemovableGroup"),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("RemovableGroup.kt")
            .contents

        contents.assertContainsAll("Iterable<String> {", "override fun remove(`value`: String)")
        contents.assertExcludesAll("override fun first(")
    }

    private fun asyncResultSource(
        result: KotlinProjectionAbiTypeBinding,
        progress: KotlinProjectionAbiTypeBinding? = null,
    ): String {
        val arguments = listOfNotNull(result, progress)
        val name = if (progress == null) "IAsyncOperation" else "IAsyncOperationWithProgress"
        return typedAsyncSource(KotlinProjectionAbiTypeBinding(
            kind = if (progress == null) KotlinProjectionAbiValueKind.MappedAsyncOperation
                else KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress,
            typeName = arguments.joinToString(prefix = "Windows.Foundation.$name<", postfix = ">") { it.typeName },
            typeArguments = arguments,
        ))
    }
}
