package io.github.composefluent.winrt.projections.generator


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
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeLayout
import io.github.composefluent.winrt.metadata.WinRTTypeLayoutKind
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import io.github.composefluent.winrt.runtime.WinRTCollectionInterfaceIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinProjectionAsyncTest {
    @Test
    fun generator_uses_runtime_backed_reference_system_mapped_type_names() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "EventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555551"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "System.Object"),
                                        WinRTParameterDefinition("args", "T0"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "HResult",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("value", "Int")),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "ISystemMappedSurface",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555552"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "lastFailure",
                                    returnTypeName = "Windows.Foundation.HResult",
                                ),
                                WinRTMethodDefinition(
                                    name = "command",
                                    returnTypeName = "Microsoft.UI.Xaml.Input.ICommand",
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "PropertyChanged",
                                    typeName = "Microsoft.UI.Xaml.Data.INotifyPropertyChanged",
                                    getterMethodName = "get_PropertyChanged",
                                ),
                                WinRTPropertyDefinition(
                                    name = "CollectionChanged",
                                    typeName = "Windows.UI.Xaml.Interop.INotifyCollectionChanged",
                                    getterMethodName = "get_CollectionChanged",
                                ),
                                WinRTPropertyDefinition(
                                    name = "CollectionChangedArgs",
                                    typeName = "Microsoft.UI.Xaml.Interop.NotifyCollectionChangedEventArgs",
                                    getterMethodName = "get_CollectionChangedArgs",
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Changed",
                                    delegateTypeName = "Windows.Foundation.EventHandler<Int>",
                                    addMethodName = "add_Changed",
                                    removeMethodName = "remove_Changed",
                                    addMethodRowId = 21,
                                    removeMethodRowId = 22,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val file = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("ISystemMappedSurface.kt") }

        assertTrue(file.contents, file.contents.contains("import microsoft.ui.xaml.input.ICommand"))
        assertTrue(file.contents, file.contents.contains("import windows.ui.xaml.interop.INotifyCollectionChanged"))
        assertTrue(file.contents, file.contents.contains("import microsoft.ui.xaml.interop.NotifyCollectionChangedEventArgs"))
        assertTrue(file.contents, file.contents.contains("import microsoft.ui.xaml.`data`.INotifyPropertyChanged"))
        assertTrue(file.contents, file.contents.contains("import windows.foundation.EventHandler"))
        assertFalse(file.contents, file.contents.contains("import java.time"))
        assertTrue(file.contents, file.contents.contains("fun lastFailure(): Exception"))
        assertTrue(file.contents, file.contents.contains("fun command(): ICommand"))
        assertTrue(file.contents, file.contents.contains("val propertyChanged: INotifyPropertyChanged"))
        assertTrue(file.contents, file.contents.contains("val collectionChanged: INotifyCollectionChanged"))
        assertTrue(file.contents, file.contents.contains("val collectionChangedArgs: NotifyCollectionChangedEventArgs"))
        assertTrue(file.contents, file.contents.contains("fun addChanged(handler: EventHandler<Int>?): EventRegistrationToken"))
    }

    @Test
    fun generator_binds_custom_system_struct_abi_through_runtime_marshaler_facade() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IClock",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555553"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "now",
                    returnTypeName = "Windows.Foundation.DateTime",
                    methodRowId = 6,
                ),
                WinRTMethodDefinition(
                    name = "setDelay",
                    returnTypeName = "Unit",
                    parameters = listOf(WinRTParameterDefinition("delay", "Windows.Foundation.TimeSpan")),
                    methodRowId = 7,
                ),
                WinRTMethodDefinition(
                    name = "setFailure",
                    returnTypeName = "Unit",
                    parameters = listOf(WinRTParameterDefinition("error", "Windows.Foundation.HResult")),
                    methodRowId = 8,
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "DateTime",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("universalTime", "Long")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "TimeSpan",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("duration", "Long")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "HResult",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("value", "Int")),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Clock",
                            kind = WinRTTypeKind.RuntimeClass,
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
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IClock.kt").contents
        val classContents = filesByName.getValue("Clock.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(interfaceContents, interfaceContents.contains("import kotlin.time.Duration"))
        assertTrue(interfaceContents, interfaceContents.contains("import kotlin.time.Instant"))
        assertTrue(interfaceContents, interfaceContents.contains("fun now(): Instant"))
        assertTrue(interfaceContents, interfaceContents.contains("fun setDelay(delay: Duration)"))
        assertTrue(interfaceContents, interfaceContents.contains("fun setFailure(error: Exception)"))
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
        assertTrue(supportContents, supportContents.contains("size = 8"))
        assertTrue(supportContents, supportContents.contains("size = 4"))
        assertTrue(supportContents, supportContents.contains("WinRTSystemProjectionMarshalers.dateTimeFromAbi"))
        assertTrue(supportContents, supportContents.contains("WinRTSystemProjectionMarshalers.timeSpanToAbi"))
        assertTrue(supportContents, supportContents.contains("WinRTSystemProjectionMarshalers.hResultToAbi"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.TO_ABI"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.COPY_TO_ABI"))
        assertFalse(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.DISPOSE_ABI"))
        assertFalse(interfaceContents, interfaceContents.contains("Duration.Metadata"))
        assertFalse(classContents, classContents.contains(".Metadata.fromAbi(__resultOut)"))
        assertFalse(classContents, classContents.contains(".Metadata.copyTo(delay"))
        assertFalse(classContents, classContents.contains(".Metadata.copyTo(error"))
    }

    @Test
    fun generator_binds_xaml_type_name_to_kclass_through_runtime_marshaler_facade() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Xaml",
            name = "ITypeHost",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555552"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "currentType",
                    returnTypeName = "Windows.UI.Xaml.Interop.TypeName",
                    methodRowId = 6,
                ),
                WinRTMethodDefinition(
                    name = "setCurrentType",
                    returnTypeName = "Unit",
                    parameters = listOf(WinRTParameterDefinition("type", "Windows.UI.Xaml.Interop.TypeName")),
                    methodRowId = 7,
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Xaml",
                    types = listOf(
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
        assertFalse(interfaceContents, interfaceContents.contains("input = \"typeName\""))
        assertTrue(interfaceContents, interfaceContents.contains("import kotlin.reflect.KClass"))
        assertTrue(interfaceContents, interfaceContents.contains("fun currentType(): KClass<*>?"))
        assertTrue(interfaceContents, interfaceContents.contains("fun setCurrentType(type: KClass<*>?)"))
        assertTrue(classContents, classContents.memberBody("override fun currentType").contains("_defaultInterface"))
        assertTrue(classContents, classContents.memberBody("override fun setCurrentType").contains("_defaultInterface"))
        assertFalse(classContents, classContents.contains("TypeName.Metadata"))
        // CsWinRT Type.Pinnable input is separate from owned Type.CopyManaged / DisposeAbi.
        assertTrue(supportContents, supportContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertTrue(supportContents, supportContents.contains("size = 16"))
        assertTrue(supportContents, supportContents.contains("alignment = 8"))
        assertFalse(supportContents, supportContents.contains("consumesOwnedAbi = true"))
        val typeNameInputCall = "WinRTSystemProjectionMarshalers.createTypeNameInputMarshaler("
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.INVOKE_OWNED_GETTER"))
        assertTrue(supportContents, supportContents.contains("WinRTSystemProjectionMarshalers.getOwnedTypeName("))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.INVOKE_BORROWED_SETTER"))
        assertTrue(supportContents, supportContents.contains("WinRTSystemProjectionMarshalers.putBorrowedTypeName("))
        assertTrue(supportContents, supportContents.contains(typeNameInputCall))
        val typeNameInputCodec = supportContents.substringBefore(typeNameInputCall)
            .substringAfterLast("@WinRTProjectionAbiCodec(")
        assertTrue(typeNameInputCodec, typeNameInputCodec.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertTrue(typeNameInputCodec, typeNameInputCodec.lowercase().contains("type = \"windows.ui.xaml.interop.typename\""))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertTrue(supportContents, supportContents.contains("WinRTSystemProjectionMarshalers.typeNameFromAbi("))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.COPY_TO_ABI"))
        assertTrue(supportContents, supportContents.contains("WinRTSystemProjectionMarshalers.copyTypeNameTo("))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.DISPOSE_ABI"))
        assertTrue(supportContents, supportContents.contains("WinRTSystemProjectionMarshalers.disposeTypeNameAbi("))
    }

    @Test
    fun generator_routes_int16_carrier_abi_argument_lists_through_descriptor_marker() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.FastAbi",
            name = "IShape",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555551"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "setEnabled",
                    returnTypeName = "Unit",
                    parameters = listOf(WinRTParameterDefinition("enabled", "Boolean")),
                    methodRowId = 6,
                ),
                WinRTMethodDefinition(
                    name = "setOffset",
                    returnTypeName = "Unit",
                    parameters = listOf(WinRTParameterDefinition("offset", "Short")),
                    methodRowId = 7,
                ),
                WinRTMethodDefinition(
                    name = "setOpacity",
                    returnTypeName = "Unit",
                    parameters = listOf(WinRTParameterDefinition("opacity", "Float")),
                    methodRowId = 8,
                ),
                WinRTMethodDefinition(
                    name = "setMarker",
                    returnTypeName = "Unit",
                    parameters = listOf(WinRTParameterDefinition("marker", "Char16")),
                    methodRowId = 9,
                ),
                WinRTMethodDefinition(
                    name = "configure",
                    returnTypeName = "Unit",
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.FastAbi",
                    types = listOf(
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.FastAbi",
                            name = "Shape",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.FastAbi.IShape",
                            methods = contract.methods,
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.FastAbi.IShape",
                                    isDefault = true,
                                ),
                            ),
                        ),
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
        assertTrue(support, support.contains("val __winrtCallSiteArgument3: Short = offset"))
        assertTrue(support, support.contains("val __winrtCallSiteArgument4: Char = marker"))
        assertTrue(support, support.contains("val __winrtCallSiteArgument5: Float = opacity"))
        assertFalse(shapeContents, shapeContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_hands_fast_abi_class_slots_to_metadata_companion() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.FastAbi",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.FastAbi",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555561"),
                            methods = listOf(
                                WinRTMethodDefinition("get_Name", "String", isSpecialName = true, methodRowId = 6),
                                WinRTMethodDefinition("set_Name", "Unit", parameters = listOf(WinRTParameterDefinition("value", "String")), isSpecialName = true, methodRowId = 7),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Name",
                                    typeName = "String",
                                    getterMethodName = "get_Name",
                                    setterMethodName = "set_Name",
                                    getterMethodRowId = 6,
                                    setterMethodRowId = 7,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.FastAbi",
                            name = "IWidgetOverrides",
                            kind = WinRTTypeKind.Interface,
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
                                WinRTPropertyDefinition(
                                    name = "Mode",
                                    typeName = "Int",
                                    getterMethodName = "get_Mode",
                                    setterMethodName = "set_Mode",
                                    getterMethodRowId = 8,
                                    setterMethodRowId = 9,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.FastAbi",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            isFastAbi = true,
                            defaultInterfaceName = "Sample.FastAbi.IWidget",
                            methods = listOf(
                                WinRTMethodDefinition("get_Mode", "Int", isSpecialName = true, methodRowId = 8),
                                WinRTMethodDefinition("set_Mode", "Unit", parameters = listOf(WinRTParameterDefinition("value", "Int")), isSpecialName = true, methodRowId = 9),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Mode",
                                    typeName = "Int",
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
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val normalizedWidgetContents = widgetContents.normalizedSource()
        val defaultInterfaceContents = filesByName.getValue("IWidget.kt").contents
        val exclusiveInterfaceContents = filesByName.getValue("IWidgetOverrides.kt").contents

        assertTrue(widgetContents, widgetContents.contains("val FAST_ABI_INTERFACE_SLOTS: List<String>"))
        assertTrue(widgetContents, widgetContents.contains("Sample.FastAbi.IWidget|default=true|start=6|count=2|hierarchyOffset=0|next=8"))
        assertTrue(widgetContents, widgetContents.contains("Sample.FastAbi.IWidgetOverrides|default=false|start=8|count=2|hierarchyOffset=0|next=10"))
        assertTrue(widgetContents, widgetContents.contains("val FAST_ABI_PROPERTY_SLOTS: List<String>"))
        assertTrue(widgetContents, widgetContents.contains("Name|start=6|get=6|set=7"))
        assertTrue(widgetContents, widgetContents.contains("Mode|start=8|get=8|set=9"))
        assertTrue(widgetContents, widgetContents.contains("val OBJECT_REFERENCE_NAMES: List<String> = listOf(\"Sample_FastAbi_IWidgetCache\")"))
        assertTrue(widgetContents, widgetContents.contains("Sample.FastAbi.IWidget|cache=Sample_FastAbi_IWidgetCache|default=true|skip=|inner=false|defaultObjRef=false|hierarchy=|defaultObjRefSlot=|generic=false"))
        assertTrue(widgetContents, widgetContents.contains("Sample.FastAbi.IWidgetOverrides|cache=Sample_FastAbi_IWidgetOverridesCache|default=false|skip=fast-abi-non-default-exclusive"))
        assertFalse(widgetContents, widgetContents.contains("MODE_GETTER_SLOT_OWNER_CACHE"))
        assertTrue(widgetContents, normalizedWidgetContents.contains("_defaultInterface, 8,"))
        assertTrue(widgetContents, normalizedWidgetContents.contains("_defaultInterface, 9,"))
        assertFalse(widgetContents, widgetContents.contains("_iWidgetOverridesProjection"))
        assertFalse(widgetContents, widgetContents.contains("IWidgetOverrides.Metadata.wrap(_defaultInterface)"))
        assertFalse(widgetContents, widgetContents.contains("Metadata.acquireInterface(_inner, IWidgetOverrides.Metadata.IID)"))
        assertTrue(defaultInterfaceContents, defaultInterfaceContents.contains("val FAST_ABI_INTERFACE_SLOTS: List<String>"))
        assertTrue(defaultInterfaceContents, defaultInterfaceContents.contains("Sample.FastAbi.IWidget|default=true|start=6|count=2|hierarchyOffset=0|next=8"))
        assertTrue(defaultInterfaceContents, defaultInterfaceContents.contains("Sample.FastAbi.IWidgetOverrides|default=false|start=8|count=2|hierarchyOffset=0|next=10"))
        assertTrue(defaultInterfaceContents, defaultInterfaceContents.contains("const val NAME_GETTER_SLOT: Int = 6"))
        assertTrue(defaultInterfaceContents, defaultInterfaceContents.contains("const val NAME_SETTER_SLOT: Int = 7"))
        assertTrue(exclusiveInterfaceContents, exclusiveInterfaceContents.contains("val FAST_ABI_INTERFACE_SLOTS: List<String>"))
        assertTrue(exclusiveInterfaceContents, exclusiveInterfaceContents.contains("Sample.FastAbi.IWidget|default=true|start=6|count=2|hierarchyOffset=0|next=8"))
        assertTrue(exclusiveInterfaceContents, exclusiveInterfaceContents.contains("Sample.FastAbi.IWidgetOverrides|default=false|start=8|count=2|hierarchyOffset=0|next=10"))
        assertTrue(exclusiveInterfaceContents, exclusiveInterfaceContents.contains("const val MODE_GETTER_SLOT: Int = 8"))
        assertTrue(exclusiveInterfaceContents, exclusiveInterfaceContents.contains("const val MODE_SETTER_SLOT: Int = 9"))
    }

    @Test
    fun generator_consumes_reference_object_reference_cache_plans() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.FastAbi",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.FastAbi",
                            name = "IDefaultExclusive",
                            kind = WinRTTypeKind.Interface,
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
                        WinRTTypeDefinition(
                            namespace = "Sample.FastAbi",
                            name = "IGeneric",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555572"),
                            genericParameterCount = 1,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.FastAbi",
                            name = "FastDefaultExclusiveWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            isFastAbi = true,
                            isSealedType = false,
                            defaultInterfaceName = "Sample.FastAbi.IDefaultExclusive",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.FastAbi.IDefaultExclusive", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Sample.FastAbi.IGeneric<String>"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val widgetContents = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("/FastDefaultExclusiveWidget.kt") }
            .contents

        assertTrue(widgetContents, widgetContents.contains("private val _defaultInterface: ComObjectReference"))
        assertTrue(widgetContents, widgetContents.contains("getDefaultInterfaceObjectReference(0)"))
        assertTrue(widgetContents, widgetContents.contains("protected fun getDefaultInterfaceObjectReference(hierarchyIndex: Int): ComObjectReference"))
        assertTrue(
            widgetContents,
            widgetContents.normalizedSource().contains(
                "protected fun getDefaultInterfaceObjectReference(hierarchyIndex: Int): ComObjectReference = nativeObject",
            ),
        )
        assertTrue(widgetContents, widgetContents.contains("private var _defaultInterfaceCache: ComObjectReference? = null"))
        assertTrue(widgetContents, widgetContents.contains("private var _iGenericCache: IUnknownReference? = null"))
        assertFalse(widgetContents, widgetContents.contains("WinRTObjectReferenceCache"))
        assertFalse(widgetContents, widgetContents.contains("initializeBySourceType("))
        assertFalse(widgetContents, widgetContents.contains("initializeDependencies(entry) { }"))
        assertTrue(widgetContents, widgetContents.contains("Sample.FastAbi.IDefaultExclusive|cache=Sample_FastAbi_IDefaultExclusiveCache|default=true|skip=|inner=false|defaultObjRef=true|hierarchy=0|defaultObjRefSlot=8|generic=false"))
        assertTrue(widgetContents, widgetContents.contains("Sample.FastAbi.IGeneric<String>|cache=Sample_FastAbi_IGeneric_String_Cache|default=false|skip=|inner=false|defaultObjRef=false|hierarchy=|defaultObjRefSlot=|generic=true"))
        assertTrue(widgetContents, widgetContents.contains("Metadata.acquireInterface(nativeObject,"))
        val iid = ParameterizedInterfaceId.createFromSignature(
            WinRTTypeSignature.parameterizedInterface(Guid("11111111-2222-3333-4444-555555555572"), WinRTTypeSignature.string()),
        )
        assertTrue(widgetContents, widgetContents.contains("Guid(\"$iid\")"))
        assertFalse(widgetContents, widgetContents.contains("Metadata.acquireInterface(nativeObject, IGeneric.Metadata.IID)"))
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
        val base = WinRTTypeDefinition(
            namespace = "Sample.FastAbi",
            name = "Base",
            kind = WinRTTypeKind.RuntimeClass,
            isFastAbi = true,
            defaultInterfaceName = baseDefault.qualifiedName,
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition(baseDefault.qualifiedName, isDefault = true),
                WinRTInterfaceImplementationDefinition(baseNonDefault.qualifiedName),
            ),
            properties = listOf(baseDefaultProperty, baseNonDefaultProperty),
        )
        val derived = WinRTTypeDefinition(
            namespace = "Sample.FastAbi",
            name = "Derived",
            kind = WinRTTypeKind.RuntimeClass,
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
            WinRTMetadataModel(
                listOf(
                    WinRTNamespace(
                        "Sample.FastAbi",
                        listOf(baseDefault, baseNonDefault, derivedDefault, derivedNonDefault, base, derived),
                    ),
                ),
            ),
        ).associateBy { file -> file.relativePath.substringAfterLast('/') }
        val baseContents = files.getValue("Base.kt").contents
        val derivedContents = files.getValue("Derived.kt").contents
        val normalizedBaseContents = baseContents.normalizedSource()
        val normalizedDerivedContents = derivedContents.normalizedSource()

        assertTrue(baseContents, baseContents.contains("protected open fun getDefaultInterfaceObjectReference(hierarchyIndex: Int): ComObjectReference"))
        assertTrue(baseContents, baseContents.contains("getDefaultInterfaceObjectReference(0)"))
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.FastAbi",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.FastAbi",
                            name = "IGeneric",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555572"),
                            genericParameterCount = 1,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.FastAbi",
                            name = "FastWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.FastAbi.IGeneric<Sample.FastAbi.NativeHandle>",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    "Sample.FastAbi.IGeneric<Sample.FastAbi.NativeHandle>",
                                    isDefault = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains("Generator requires runtime class object-reference cache for Sample.FastAbi.IGeneric<Sample.FastAbi.NativeHandle> to have a renderable type signature before interface cache rendering."),
        )
    }

    @Test
    fun generator_renders_object_reference_cache_signature_for_iterator_of_key_value_pair() {
        val iteratorInterfaceName =
            "Windows.Foundation.Collections.IIterator<Windows.Foundation.Collections.IKeyValuePair<String, String>>"
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IKeyValuePair",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555583"),
                            genericParameterCount = 2,
                            properties = listOf(
                                WinRTPropertyDefinition("Key", "T0", getterMethodName = "get_Key", getterMethodRowId = 6),
                                WinRTPropertyDefinition("Value", "T1", getterMethodName = "get_Value", getterMethodRowId = 7),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IIterator",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555584"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition("MoveNext", "Boolean", methodRowId = 8),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition("Current", "T0", getterMethodName = "get_Current", getterMethodRowId = 6),
                                WinRTPropertyDefinition("HasCurrent", "Boolean", getterMethodName = "get_HasCurrent", getterMethodRowId = 7),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.FastAbi",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.FastAbi",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555585"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.FastAbi",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.FastAbi.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.FastAbi.IWidget", isDefault = true),
                                WinRTInterfaceImplementationDefinition(iteratorInterfaceName),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Widget.kt")
            .contents

        assertTrue(contents, contents.contains("WinRTTypeSignature.parameterizedInterface(IIterator.Metadata.IID"))
        assertTrue(contents, contents.contains("WinRTCollectionInterfaceIds.keyValuePairSignature("))
        assertTrue(contents, contents.contains("WinRTTypeSignature.string()"))
    }

    @Test
    fun generator_renders_object_reference_cache_signature_for_async_operation() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "IAsyncOperation",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555587"),
                            genericParameterCount = 1,
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.FastAbi",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.FastAbi",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555586"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.FastAbi",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.FastAbi.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.FastAbi.IWidget", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Windows.Foundation.IAsyncOperation<UInt>"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Widget.kt")
            .contents

        assertTrue(contents, contents.contains("WinRTAsyncInterfaceIds.IAsyncOperationGeneric"))
        assertTrue(contents, contents.contains("WinRTTypeSignature.uint32()"))
    }

    @Test
    fun generator_binds_custom_object_mapped_abi_through_runtime_marshaler_facade() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.UI",
            name = "IUriCommandHost",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555554"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "command",
                    returnTypeName = "Microsoft.UI.Xaml.Input.ICommand",
                    methodRowId = 8,
                ),
                WinRTMethodDefinition(
                    name = "tryCommand",
                    returnTypeName = "Microsoft.UI.Xaml.Input.ICommand?",
                    methodRowId = 10,
                ),
                WinRTMethodDefinition(
                    name = "setCommand",
                    returnTypeName = "Unit",
                    parameters = listOf(WinRTParameterDefinition("command", "Microsoft.UI.Xaml.Input.ICommand")),
                    methodRowId = 9,
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "UriCommandHost",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.UI.IUriCommandHost",
                            methods = contract.methods,
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.UI.IUriCommandHost",
                                    isDefault = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IUriCommandHost.kt").contents
        val classContents = filesByName.getValue("UriCommandHost.kt").contents

        assertTrue(interfaceContents, interfaceContents.contains("fun command(): ICommand"))
        assertTrue(interfaceContents, interfaceContents.contains("fun tryCommand(): ICommand"))
        assertTrue(classContents, classContents.memberBody("override fun tryCommand").contains("_defaultInterface"))
        assertFalse(classContents, classContents.contains("command as IWinRTObject"))
    }

    @Test
    fun generator_emits_runtime_backed_async_abi_returns() {
        val scalar = WinRTMethodDefinition(
            name = "readAsync",
            returnTypeName = "Windows.Foundation.IAsyncOperation<Int>",
            parameters = listOf(WinRTParameterDefinition("number", "Int")),
            methodRowId = 13,
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Input",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Input",
                            name = "ICommand",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("E5AF3542-CA67-4081-995B-709DD13792DF"),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IStream",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("12345678-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "refreshAsync", returnTypeName = "Windows.Foundation.IAsyncAction", methodRowId = 6),
                                WinRTMethodDefinition(name = "fetchAsync", returnTypeName = "Windows.Foundation.IAsyncOperation<String>", methodRowId = 7),
                                WinRTMethodDefinition(name = "fetchStreamAsync", returnTypeName = "Windows.Foundation.IAsyncOperation<Sample.Foundation.IStream>", methodRowId = 8),
                                WinRTMethodDefinition(name = "fetchCommandAsync", returnTypeName = "Windows.Foundation.IAsyncOperation<Microsoft.UI.Xaml.Input.ICommand>", methodRowId = 11),
                                WinRTMethodDefinition(name = "refreshWithProgressAsync", returnTypeName = "Windows.Foundation.IAsyncActionWithProgress<Int>", methodRowId = 9),
                                WinRTMethodDefinition(name = "fetchWithProgressAsync", returnTypeName = "Windows.Foundation.IAsyncOperationWithProgress<String, UInt>", methodRowId = 10),
                                WinRTMethodDefinition(
                                    name = "consumeAsync",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("value", "Windows.Foundation.IAsyncAction"),
                                    ),
                                    methodRowId = 12,
                                ),
                                scalar,
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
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
                                WinRTMethodDefinition(
                                    name = "consumeAsync",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("value", "Windows.Foundation.IAsyncAction"),
                                    ),
                                ),
                                scalar,
                            ),
                        ),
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
        assertFalse(interfaceContents.contains("@WinRTAsyncActionResultMethod"))
        assertFalse(interfaceContents.contains("@WinRTOwnedAsyncResult"))
        assertEquals(1, Regex("@WinRTOwnedAsyncResult").findAll(widgetContents).count())
        assertTrue(widgetContents, widgetContents.contains("input = \"i4\", output = \"i4\""))
        assertFalse(interfaceContents.contains("CompletableFuture"))
        assertTrue(interfaceContents.contains("fun refreshAsync(): WinRTAsyncActionReference"))
        assertTrue(interfaceContents.contains("fun fetchAsync(): WinRTAsyncOperationReference<String>"))
        assertTrue(interfaceContents.contains("fun fetchStreamAsync(): WinRTAsyncOperationReference<IStream?>"))
        assertTrue(interfaceContents.contains("fun fetchCommandAsync(): WinRTAsyncOperationReference<ICommand?>"))
        assertTrue(interfaceContents.contains("fun refreshWithProgressAsync(): WinRTAsyncActionWithProgressReference<Int>"))
        assertTrue(interfaceContents.contains("fun fetchWithProgressAsync(): WinRTAsyncOperationWithProgressReference<String, UInt>"))
        assertTrue(interfaceContents, interfaceContents.contains("fun consumeAsync("))
        assertTrue(interfaceContents, interfaceContents.contains("fun readAsync(number: Int): WinRTAsyncOperationReference<Int>"))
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
        assertTrue(supportContents, supportContents.contains("WinRTAsyncProjectionInterop.fromOwnedAction("))
        assertTrue(supportContents, supportContents.contains("WinRTAsyncProjectionInterop.fromOwnedActionWithProgress<Int>("))
        assertTrue(supportContents, supportContents.contains("WinRTAsyncProjectionInterop.fromOwnedOperation<String>("))
        assertTrue(supportContents, supportContents.contains("WinRTProjectionIntrinsic.getString("))
        assertTrue(supportContents, supportContents.contains("WinRTAsyncOperationVftblSlots.GetResults"))
        assertTrue(supportContents, supportContents.contains("WinRTAsyncOperationWithProgressVftblSlots.GetResults"))
        assertFalse(supportContents, supportContents.contains("resultOut ="))
        assertTrue(supportContents, supportContents.contains("WinRTAsyncProjectionInterop.toAbi"))
        assertTrue(supportContents, supportContents.contains("interfaceId ="))
        assertTrue(supportContents, supportContents.contains("progressHandlerInterfaceId ="))
        assertTrue(supportContents, supportContents.contains("completedHandlerInterfaceId ="))
        assertFalse(supportContents, supportContents.contains("resultSignature ="))
        assertFalse(supportContents, supportContents.contains("progressSignature ="))
        assertFalse(
            supportContents,
            Regex("internal val metadata_[a-f0-9]+: Guid =\\s*WinRTAsync").containsMatchIn(supportContents),
        )
        assertTrue(
            supportContents,
            Regex("internal val metadata_[a-f0-9]+: Guid =\\s*Guid\\(\\\"[A-F0-9-]+\\\"\\)")
                .containsMatchIn(supportContents),
        )
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.TO_ABI"))
        assertFalse(interfaceContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_renders_generic_async_delegate_return_type_arguments() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "AsyncStatus",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("Started", 0u),
                                WinRTEnumMemberDefinition("Completed", 1u),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "AsyncOperationCompletedHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555570"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("asyncInfo", "Windows.Foundation.IAsyncOperation<T0>"),
                                        WinRTParameterDefinition("asyncStatus", "Windows.Foundation.AsyncStatus"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "IAsyncOperation",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555570"),
                            genericParameterCount = 1,
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Completed",
                                    typeName = "Windows.Foundation.AsyncOperationCompletedHandler<T0>",
                                    getterMethodName = "get_Completed",
                                    getterMethodRowId = 6,
                                    setterMethodName = "put_Completed",
                                    setterMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("IAsyncOperation.kt")
            .contents

        assertTrue(contents, contents.contains("public var completed: AsyncOperationCompletedHandler<T0>"))
        assertFalse(contents, contents.contains("private class NativeProjection"))
        assertEquals(0, contents.projectionCallSiteCount())
    }

    @Test
    fun generator_emits_guid_async_operation_result_readback() {
        val source = asyncResultSource(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.GuidValue, "System.Guid"))
        assertTrue(source, source.contains("WinRTTypeSignature.guidValue()"))
        assertTrue(source, source.contains("slot: Int): Guid ="))
    }

    @Test
    fun generator_routes_async_runtime_class_results_through_the_typed_getter() {
        val source = asyncResultSource(KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.ProjectedRuntimeClass, "Sample.Foundation.WidgetResult",
            interfaceId = Guid("33333333-4444-5555-6666-777777777777"),
        ))
        assertTrue(source, source.contains("fromOwnedOperation<sample.foundation.WidgetResult>"))
        assertTrue(source, source.contains("slot: Int): WidgetResult ="))
        assertTrue(source, source.contains("WinRTTypeSignature.runtimeClass("))
        assertFalse(source, source.contains("WidgetResult?"))
        assertFalse(source, source.contains(".asInspectable()"))
    }

    @Test
    fun generator_preserves_inspectable_ownership_in_the_async_result_type() {
        val source = asyncResultSource(KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.InspectableReference, "io.github.composefluent.winrt.runtime.IInspectableReference",
        ))
        assertTrue(source, source.contains("slot: Int): IInspectableReference ="))
        assertFalse(source, source.contains("IUnknownReference("))
    }

    @Test
    fun generator_reads_async_runtime_collection_result_through_the_owned_adapter() {
        val source = asyncResultSource(KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.MappedVectorView, "Windows.Foundation.Collections.IVectorView<String>",
            resolvedTypeName = "Windows.Foundation.Collections.IVectorView",
            typeArguments = listOf(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String")),
        ))
        assertTrue(source, source.contains("WinRTReadOnlyListProjection.ownedReader("))
        assertTrue(source, source.contains("consumesOwnedAbi = true"))
        assertTrue(source, source.contains(".fromAbi(__abi)"))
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
        assertTrue(source, source.contains("fromOwnedOperationWithProgress<"))
        assertTrue(source, source.contains("WinRTAsyncOperationWithProgressVftblSlots.GetResults"))
        assertTrue(source, source.contains("WinRTCollectionInterfaceIds.mapViewSignature("))
        assertTrue(source, source.contains("WinRTTypeSignature.uint32()"))
        assertTrue(source, source.contains("WinRTReadOnlyDictionaryProjection.ownedReader("))
        assertTrue(source, source.contains("consumesOwnedAbi = true"))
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
        assertFalse(adapter.contains("object_()"))
        assertTrue(adapter, adapter.contains("WinRTReferenceValueAdapters.generatedInterface("))
        assertTrue(adapter, adapter.contains("IWidget.Metadata.TYPE_HANDLE"))
        assertTrue(adapter, adapter.contains("IWidget.Metadata.wrap(it)"))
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
        assertTrue(source, source.contains("fromOwnedOperation<kotlin.Any?>"))
        assertTrue(source, source.contains("WinRTObjectMarshaller.fromOwnedAbi(__abi)"))
        assertTrue(source, source.contains("consumesOwnedAbi = true"))
    }

    @Test
    fun generator_preserves_nullable_async_projected_interface_result() {
        val source = asyncResultSource(KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.ProjectedInterface, "Sample.Foundation.IWidget?",
        ))
        assertTrue(source, source.contains("fromOwnedOperation<sample.foundation.IWidget?>"))
        assertTrue(source, source.contains("slot: Int): IWidget? ="))
    }

    @Test
    fun planner_preserves_nullable_async_runtime_class_result_for_picker_cancellation() {
        // CsWinRT MarshalInterface<T>.FromAbi returns null for a cancelled picker.
        val resultInterface = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidgetResult",
            kind = WinRTTypeKind.Interface,
            iid = Guid("33333333-4444-5555-6666-777777777777"),
        )
        val result = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "WidgetResult",
            kind = WinRTTypeKind.RuntimeClass,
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
        assertTrue(source, source.contains("fromOwnedOperation<sample.foundation.WidgetResult?>"))
        assertTrue(source, source.contains("slot: Int): WidgetResult? ="))
        assertFalse(source, source.contains("WINRT_E_NULL_ABI_RETURN"))
    }

    @Test
    fun generator_marks_async_operation_call_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "InputStreamOptions",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IBuffer",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555571"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IInputStream",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555572"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "ReadAsync",
                                    returnTypeName = "Windows.Foundation.IAsyncOperationWithProgress<Sample.Foundation.IBuffer, UInt>",
                                    parameters = listOf(
                                        WinRTParameterDefinition("buffer", "Sample.Foundation.IBuffer"),
                                        WinRTParameterDefinition("count", "UInt"),
                                        WinRTParameterDefinition("options", "Sample.Foundation.InputStreamOptions"),
                                    ),
                                    methodRowId = 17,
                                ),
                            ),
                        ),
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

        assertTrue(contents.contains("private class NativeProjection("))
        assertTrue(contents.contains("@WinRTProjectionCallSite("))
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
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteResult: WinRTAsyncOperationWithProgressReference<IBuffer?, UInt>? = winRTProjectionCallSiteArguments("))
        assertFalse(supportContents, supportContents.contains("kind = WinRTProjectionAbiTypeKind.ENUM"))
        assertTrue(supportContents, supportContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(supportContents, supportContents.contains("WinRTAsyncProjectionInterop.fromOwnedOperationWithProgress<IBuffer?, UInt>("))
        assertTrue(supportContents, supportContents.contains("WinRTAsyncOperationWithProgressVftblSlots.GetResults"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertFalse(contents.contains("WinRTProjectionIntrinsic.callProjectedInterface("))
        assertFalse(contents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_marks_raw_abi_unit_call_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IRoutedEvent",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555573"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "RoutedEvent",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.UI.IRoutedEvent",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.UI.IRoutedEvent",
                                    isDefault = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IElement",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555574"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "AddHandler",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("routedEvent", "Sample.UI.RoutedEvent"),
                                        WinRTParameterDefinition("handler", "System.Object"),
                                        WinRTParameterDefinition("handledEventsToo", "Boolean"),
                                    ),
                                    methodRowId = 19,
                                ),
                            ),
                        ),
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
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteResult: Unit = winRTProjectionCallSiteArguments("))
        assertTrue(supportContents, supportContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertFalse(contents.contains("((routedEvent as IWinRTObject).nativeObject.pointer).asRawAddress()"))
        assertFalse(contents.contains("__handlerMarshaler.abi"))
        assertFalse(contents.contains("if (handledEventsToo) 1.toByte() else 0.toByte()"))
        assertFalse(contents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(contents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_marks_raw_abi_projected_object_return_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555577"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.UI.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.UI.IWidget",
                                    isDefault = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555578"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateWidget",
                                    returnTypeName = "Sample.UI.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("input", "System.Object"),
                                        WinRTParameterDefinition("count", "UInt"),
                                    ),
                                    methodRowId = 23,
                                ),
                            ),
                        ),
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
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteResult: Widget? = winRTProjectionCallSiteArguments("))
        assertTrue(supportContents, supportContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(supportContents, supportContents.contains("reference = WinRTProjectionAbiReferenceKind.INSPECTABLE"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertFalse(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertFalse(contents.contains("WinRTProjectionIntrinsic.callProjectedRuntimeClass("))
        assertFalse(contents.contains("PlatformAbi.allocatePointerSlot(__scope)"))
        assertFalse(contents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_preserves_concrete_by_value_struct_descriptor_for_projected_object_call() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Point",
                            kind = WinRTTypeKind.Struct,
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
                ),
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IPeer",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-55555555557a"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetPeerFromPoint",
                                    returnTypeName = "Sample.UI.Peer",
                                    parameters = listOf(WinRTParameterDefinition("point", "Sample.Foundation.Point")),
                                    methodRowId = 7,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "Peer",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.UI.IPeer",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.UI.IPeer", isDefault = true),
                            ),
                        ),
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
        assertTrue(pointContents, pointContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertTrue(pointContents, pointContents.contains("size = 8"))
        assertTrue(pointContents, pointContents.contains("alignment = 4"))
        assertFalse(supportContents, supportContents.contains("name = \"sample.foundation.Point\""))
        assertFalse(supportContents, supportContents.contains("Point.Metadata.copyTo"))
        assertFalse(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertFalse(contents.contains("WinRTProjectionIntrinsic.callProjectedRuntimeClass("))
    }

    @Test
    fun generator_routes_raw_abi_object_returns_through_projection_intrinsic() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IValueConverter",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555579"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Convert",
                                    returnTypeName = "System.Object",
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
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteResult: Any? = winRTProjectionCallSiteArguments("))
        assertTrue(supportContents, supportContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertTrue(supportContents, supportContents.contains("size = 16"))
        assertTrue(supportContents, supportContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(supportContents, supportContents.contains("reference = WinRTProjectionAbiReferenceKind.INSPECTABLE"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertTrue(supportContents, supportContents.contains("WinRTObjectMarshaller.fromOwnedAbi(__abi)"))
        assertTrue(supportContents, supportContents.contains("consumesOwnedAbi = true"))
        // The converter's TypeName input owns its input factory, not its output/array ABI policy.
        val typeNameInputCall = "WinRTSystemProjectionMarshalers.createTypeNameInputMarshaler("
        assertTrue(supportContents, supportContents.contains(typeNameInputCall))
        val typeNameInputCodec = supportContents.substringBefore(typeNameInputCall)
            .substringAfterLast("@WinRTProjectionAbiCodec(")
        assertTrue(typeNameInputCodec, typeNameInputCodec.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertTrue(typeNameInputCodec, typeNameInputCodec.lowercase().contains("type = \"windows.ui.xaml.interop.typename\""))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.COPY_TO_ABI"))
        assertTrue(supportContents, supportContents.contains("WinRTSystemProjectionMarshalers.copyTypeNameTo("))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.DISPOSE_ABI"))
        assertTrue(supportContents, supportContents.contains("WinRTSystemProjectionMarshalers.disposeTypeNameAbi("))
        assertFalse(contents.contains("PlatformAbi.allocatePointerSlot(__scope)"))
        assertFalse(contents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_marks_raw_abi_inspectable_factory_return_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555580"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "Color",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("A", "Byte"),
                                WinRTFieldDefinition("R", "Byte"),
                                WinRTFieldDefinition("G", "Byte"),
                                WinRTFieldDefinition("B", "Byte"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555581"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = emptyList(),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555582"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateWithHandler",
                                    returnTypeName = "Sample.UI.Widget",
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
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.UI.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.UI.IWidget", isDefault = true),
                            ),
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                activatableFactoryInterfaceName = "Sample.UI.IWidgetFactory",
                            ),
                        ),
                    ),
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
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteResult: IInspectableReference = winRTProjectionCallSiteArguments("))
        assertTrue(colorContents, colorContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertFalse(supportContents, supportContents.contains("name = \"sample.ui.Color\""))
        assertFalse(supportContents, supportContents.contains("Color.Metadata.copyTo"))
        assertTrue(supportContents, supportContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertFalse(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertFalse(contents.contains("it.asInspectable()"))
        assertFalse(contents.contains("WinRTProjectionIntrinsic.callProjectedInterface("))
        assertFalse(contents.contains("ComVtableInvoker.invokeGenericArgs(instance = acquire().pointer"))
    }

    @Test
    fun generator_marks_composable_factory_return_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555583"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555584"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.UI.Widget",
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
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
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
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("Widget.kt").contents
        val callSiteSupport = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents
        val createInstance = contents.substringAfter("internal fun createInstance").substringBefore("public fun acquire")

        assertTrue(createInstance.contains("@WinRTProjectionCallSite("))
        assertTrue(createInstance.contains("WinRTCallSiteResultKind.CALLER_OWNED"))
        assertTrue(createInstance.contains("WinRTComposableFactoryResult"))
        assertFalse(createInstance.contains("CALLER_OUT"))
        assertFalse(createInstance.contains("resultFactory"))
        assertTrue(createInstance.contains("ComWrappersSupport.attachComposableFactoryResult(__factoryResult,"))
        assertFalse(createInstance.contains("__resultRef"))
        assertTrue(createInstance.contains("DEFAULT_INTERFACE_IID"))
        assertTrue(createInstance.contains("PlatformAbi.nullPointer"))
        assertFalse(createInstance.contains("__innerOut"))
        assertFalse(createInstance.contains("return __result"))
        assertFalse(createInstance.contains("__resultOut"))
        assertFalse(createInstance.contains("WinRTProjectionIntrinsic.callProjectedInterface("))
        assertFalse(createInstance.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_ignores_composable_factory_methods_returning_other_runtime_classes() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555593"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IOtherWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555594"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "OtherWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.UI.IOtherWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.UI.IOtherWidget", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555595"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.UI.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("baseInterface", "Object"),
                                        WinRTParameterDefinition("innerInterface", "Object"),
                                    ),
                                    methodRowId = 26,
                                ),
                                WinRTMethodDefinition(
                                    name = "CreateOther",
                                    returnTypeName = "Sample.UI.OtherWidget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("baseInterface", "Object"),
                                        WinRTParameterDefinition("innerInterface", "Object"),
                                    ),
                                    methodRowId = 27,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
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
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Widget.kt")
            .contents

        assertTrue(contents.contains("public constructor() : this(ComposableFactory.createInstance(), kotlin.Unit)"))
        assertTrue(contents.contains("internal fun createInstance()"))
        assertFalse(contents.contains("ComposableFactory.createOther"))
        assertFalse(contents.contains("internal fun createOther()"))
    }

    @Test
    fun generator_emits_composable_constructors_from_all_attributed_factory_interfaces() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555585"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555586"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.UI.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("baseInterface", "System.Object"),
                                        WinRTParameterDefinition("innerInterface", "System.Object"),
                                    ),
                                    methodRowId = 27,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidgetNamedFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555587"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateWithName",
                                    returnTypeName = "Sample.UI.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("name", "String"),
                                        WinRTParameterDefinition("baseInterface", "System.Object"),
                                        WinRTParameterDefinition("innerInterface", "System.Object"),
                                    ),
                                    methodRowId = 28,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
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
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Widget.kt")
            .contents

        assertTrue(contents.contains("public constructor() : this(ComposableFactory.createInstance(), kotlin.Unit)"))
        assertTrue(contents.contains("public constructor(name: String) : this(ComposableFactory.createWithName(name), kotlin.Unit)"))
        assertTrue(contents.contains("internal fun createInstance()"))
        assertTrue(contents.contains("internal fun createWithName(name: String)"))
        assertTrue(contents.contains("IWidgetFactory.Metadata.CREATEINSTANCE_SLOT"))
        assertTrue(contents.contains("IWidgetNamedFactory.Metadata.CREATEWITHNAME_SLOT"))
        assertTrue(contents.contains("private val _iWidgetFactory: IUnknownReference by"))
        assertTrue(contents.contains("private val _iWidgetNamedFactory: IUnknownReference by"))
        assertTrue(contents.contains("val __factory = _iWidgetFactory"))
        assertTrue(contents.contains("val __factory = _iWidgetNamedFactory"))
        assertFalse(contents.contains("fun acquire(factoryInterfaceIid: Guid)"))
    }

    @Test
    fun generator_marks_derived_composable_factory_call_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555585"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555586"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.UI.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("baseInterface", "System.Object"),
                                        WinRTParameterDefinition("innerInterface", "System.Object"),
                                    ),
                                    methodRowId = 27,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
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
                    ),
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
        val createInstanceForSubclass = contents.substringAfter("internal fun createInstanceForSubclass")
            .substringBefore("public fun acquire")

        assertTrue(publicConstructor.contains("WinRTAuthoringSupportIntrinsic.ensureInitialized()"))
        assertTrue(publicConstructor.indexOf("WinRTAuthoringSupportIntrinsic.ensureInitialized()") < publicConstructor.indexOf("ComposableFactory.createInstanceForSubclass"))
        assertTrue(publicConstructor.contains("ComposableFactory.createInstanceForSubclass"))
        assertTrue(publicConstructor.contains("Metadata.DEFAULT_INTERFACE_IID"))
        assertTrue(createInstanceForSubclass.contains("createComposableCCWForObject"))
        assertTrue(createInstanceForSubclass.contains("outerInterfaceId"))
        assertTrue(createInstanceForSubclass.contains("DEFAULT_INTERFACE_IID"))
        assertEquals(0, createInstanceForSubclass.projectionCallSiteCount())
        assertTrue(createInstanceForSubclass.contains("WinRTModulePlatformAbiCall.callSite_"))
        assertEquals(1, callSiteSupport.projectionCallSiteCount())
        assertTrue(callSiteSupport.contains("WinRTCallSiteResultKind.CALLER_OWNED"))
        assertTrue(callSiteSupport.contains("WinRTComposableFactoryResult"))
        assertFalse(createInstanceForSubclass.contains("CALLER_OUT"))
        assertFalse(createInstanceForSubclass.contains("resultFactory"))
        assertTrue(createInstanceForSubclass.contains("__baseInterface"))
        assertFalse(createInstanceForSubclass.contains("__innerOut"))
        assertFalse(createInstanceForSubclass.contains("__resultOut"))
        assertFalse(createInstanceForSubclass.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(createInstanceForSubclass.contains("ComVtableInvoker.invokeArgs"))
        assertFalse(createInstanceForSubclass.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_queries_composable_overridable_interfaces_from_non_delegating_inner() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555585"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidgetOverrides",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555586"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "OnPulse", returnTypeName = "Unit", methodRowId = 27),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555587"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.UI.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("baseInterface", "System.Object"),
                                        WinRTParameterDefinition("innerInterface", "System.Object"),
                                    ),
                                    methodRowId = 28,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.UI.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.UI.IWidget", isDefault = true),
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.UI.IWidgetOverrides",
                                    isOverridable = true,
                                ),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(name = "OnPulse", returnTypeName = "Unit", methodRowId = 27),
                            ),
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                factories = listOf(composableFactory("Sample.UI.IWidgetFactory")),
                            ),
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
        assertTrue(contents.contains("protected open fun onPulse()"))
        assertTrue(contents.contains("__winrtAuthoringInvokeOnPulse"))
    }

    @Test
    fun generator_marks_mapped_collection_return_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "Orientation",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("Horizontal", 0u),
                                WinRTEnumMemberDefinition("Vertical", 1u),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "SnapPointsAlignment",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("Near", 0u),
                                WinRTEnumMemberDefinition("Far", 1u),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IScrollSnapPointsInfo",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555585"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetIrregularSnapPoints",
                                    returnTypeName = "Windows.Foundation.Collections.IVectorView<Float>",
                                    parameters = listOf(
                                        WinRTParameterDefinition("orientation", "Sample.UI.Orientation"),
                                        WinRTParameterDefinition("alignment", "Sample.UI.SnapPointsAlignment"),
                                    ),
                                    methodRowId = 27,
                                ),
                            ),
                        ),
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

        assertTrue(contents.contains("private class NativeProjection("))
        assertTrue(contents.contains("@WinRTProjectionCallSite("))
        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(
            contents,
            normalizedContents.contains(
                "@WinRTProjectionCallSite(returnAbiType = \"Windows.Foundation.Collections.IVectorView<Float>\")",
            ),
        )
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteResult: List<Float>? = winRTProjectionCallSiteArguments("))
        assertTrue(supportContents, supportContents.contains("name = \"Windows.Foundation.Collections.IVectorView<Float>\""))
        assertFalse(supportContents, supportContents.contains("kind = WinRTProjectionAbiTypeKind.ENUM"))
        assertTrue(supportContents, supportContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertFalse(contents.contains("object : AbstractList<Float>(), List<Float>, IWinRTObject"))
        assertFalse(contents.contains("PlatformAbi.allocatePointerSlot(__scope)"))
        assertFalse(contents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_marks_struct_and_array_result_abi_calls_at_the_call_points() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.UI",
            name = "ICoordinateConverter",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555586"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "ConvertLocalToScreen",
                    returnTypeName = "Sample.Foundation.PointInt32",
                    parameters = listOf(
                        WinRTParameterDefinition("localPoint", "Sample.Foundation.Point"),
                    ),
                    methodRowId = 30,
                ),
                WinRTMethodDefinition(
                    name = "ConvertLocalToScreen",
                    returnTypeName = "Array<Sample.Foundation.PointInt32>",
                    parameters = listOf(
                        WinRTParameterDefinition("localPoints", "Array<Sample.Foundation.Point>"),
                    ),
                    methodRowId = 31,
                ),
                WinRTMethodDefinition(
                    name = "ConvertLocalToScreen",
                    returnTypeName = "Array<Sample.Foundation.PointInt32>",
                    parameters = listOf(
                        WinRTParameterDefinition("localPoints", "Array<Sample.Foundation.Point>"),
                        WinRTParameterDefinition("roundingMode", "Sample.UI.RoundingMode"),
                    ),
                    methodRowId = 32,
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Point",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("X", "Float"),
                                WinRTFieldDefinition("Y", "Float"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "PointInt32",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("X", "Int32"),
                                WinRTFieldDefinition("Y", "Int32"),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "RoundingMode",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("None", 0u),
                                WinRTEnumMemberDefinition("Nearest", 1u),
                            ),
                        ),
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "CoordinateConverter",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.UI.ICoordinateConverter",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    "Sample.UI.ICoordinateConverter",
                                    isDefault = true,
                                ),
                            ),
                            methods = contract.methods,
                        ),
                    ),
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
        assertTrue(interfaceContents.contains("fun convertLocalToScreen(localPoint: Point): PointInt32"))
        assertTrue(interfaceContents.contains("ICoordinateConverter.Metadata.CONVERTLOCALTOSCREEN_30_SLOT"))
        assertEquals(3, support.projectionCallSiteCount())
        assertEquals(
            2,
            Regex("WinRTCallSiteParameterDirection\\.PASS_ARRAY").findAll(support).count(),
        )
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IBindableItemsView",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("87654321-2222-3333-4444-555555555555"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Microsoft.UI.Xaml.Interop.IBindableIterable",
                                ),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "snapshot",
                                    returnTypeName = "Microsoft.UI.Xaml.Interop.IBindableVector",
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Items",
                                    typeName = "Microsoft.UI.Xaml.Interop.IBindableVector",
                                    getterMethodName = "get_Items",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val file = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("/IBindableItemsView.kt") }

        assertTrue(file.contents, file.contents.contains("public interface IBindableItemsView : Iterable<Any?>"))
        assertTrue(file.contents, file.contents.contains("fun snapshot(): MutableList<Any?>"))
        assertTrue(file.contents, file.contents.contains("val items: MutableList<Any?>"))
    }

    @Test
    fun generator_projects_read_only_iterable_and_vector_view_runtime_surfaces() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IIterable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555551"),
                            genericParameterCount = 1,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IVectorView",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555552"),
                            genericParameterCount = 1,
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "INameIterable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555551"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IIterable<String>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "INameList",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555552"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IVectorView<String>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "NameIterable",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.INameIterable",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.INameIterable",
                                    isDefault = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "NameList",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.INameList",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.INameList",
                                    isDefault = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val iterableContents = files.getValue("NameIterable.kt").contents
        val listContents = files.getValue("NameList.kt").contents

        assertTrue(iterableContents, iterableContents.contains("Iterable<String> {"))
        assertTrue(iterableContents, iterableContents.contains("override fun iterator(): Iterator<String>"))
        if (iterableContents.contains("_iNameIterableProjection")) {
            assertTrue(iterableContents, iterableContents.contains("_iNameIterableProjection.iterator()"))
        } else {
            assertTrue(
                iterableContents,
                iterableContents.contains("IIterable.Metadata.FIRST_SLOT") ||
                    iterableContents.contains("WinRTIterableProjection.fromAbi"),
            )
            if (!iterableContents.contains("WinRTIterableProjection.fromAbi")) {
                assertTrue(iterableContents, iterableContents.contains("IIterator.Metadata.CURRENT_GETTER_SLOT"))
                assertTrue(iterableContents, iterableContents.contains("IIterator.Metadata.HASCURRENT_GETTER_SLOT"))
                assertTrue(iterableContents, iterableContents.contains("IIterator.Metadata.MOVENEXT_SLOT"))
            }
        }

        assertTrue(listContents, listContents.contains("List<String> {"))
        assertTrue(listContents, listContents.contains("override val size: Int"))
        assertTrue(listContents, listContents.contains("override fun `get`(index: Int): String"))
        assertTrue(listContents, listContents.contains("private val _iVectorView: IUnknownReference"))
        assertTrue(listContents, listContents.contains("WinRTReadOnlyListProjection.fromAbi(_iVectorView.acquireOwnedPointer().asRawAddress()"))
    }

    @Test
    fun generator_projects_read_only_map_view_runtime_surface() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "INameMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555553"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IMapView<String, Int>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "NameMap",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.INameMap",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.INameMap",
                                    isDefault = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val mapContents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("NameMap.kt")
            .contents

        assertTrue(mapContents, mapContents.contains("Map<String, Int>"))
        assertTrue(mapContents, mapContents.contains("WinRTReadOnlyDictionaryProjection.fromAbi"))
        assertTrue(mapContents, mapContents.contains("WinRTReadOnlyDictionaryProjection.count("))
        val iid = WinRTCollectionInterfaceIds.mapView(WinRTTypeSignature.string(), WinRTTypeSignature.int32())
        assertTrue(mapContents, mapContents.contains("Guid(\"$iid\")"))
        if (!mapContents.contains("WinRTReadOnlyDictionaryProjection.fromAbi")) {
            assertTrue(mapContents, mapContents.contains("IMapView.Metadata.LOOKUP_SLOT"))
            assertTrue(mapContents, mapContents.contains("IMapView.Metadata.HASKEY_SLOT"))
            assertTrue(mapContents, mapContents.contains("IIterable.Metadata.FIRST_SLOT"))
            assertTrue(mapContents, mapContents.contains("IIterator.Metadata.CURRENT_GETTER_SLOT"))
            assertTrue(mapContents, mapContents.contains("IKeyValuePair.Metadata.KEY_GETTER_SLOT"))
            assertTrue(mapContents, mapContents.contains("IKeyValuePair.Metadata.VALUE_GETTER_SLOT"))
        }
    }

    @Test
    fun generator_substitutes_generic_collection_closure_arguments() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IKeyValuePair",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            genericParameterCount = 2,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IIterable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            genericParameterCount = 1,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IVector",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("55555555-5555-5555-5555-555555555555"),
                            genericParameterCount = 1,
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
                            properties = listOf(
                                WinRTPropertyDefinition("Size", "UInt", getterMethodName = "get_Size"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("66666666-6666-6666-6666-666666666666"),
                            genericParameterCount = 2,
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
                            properties = listOf(
                                WinRTPropertyDefinition("Size", "UInt", getterMethodName = "get_Size"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IMapView",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                            genericParameterCount = 2,
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IIterable<Windows.Foundation.Collections.IKeyValuePair<T0, T1>>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IObservableVector",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("77777777-7777-7777-7777-777777777777"),
                            genericParameterCount = 1,
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IVector<T0>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IObservableMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("88888888-8888-8888-8888-888888888888"),
                            genericParameterCount = 2,
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IMap<T0, T1>",
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IObjectMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("44444444-4444-4444-4444-444444444444"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IMapView<String, System.Object>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ObjectMap",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IObjectMap",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IObjectMap",
                                    isDefault = true,
                                ),
                            ),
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
        assertFalse(mapViewInterfaceContents, mapViewInterfaceContents.contains("import T0"))
        assertFalse(mapViewInterfaceContents, mapViewInterfaceContents.contains("import T1"))

        val iterableInterfaceContents = filesByName.getValue("IIterable.kt").contents
        assertTrue(iterableInterfaceContents, iterableInterfaceContents.contains("public interface IIterable<T0>"))
        assertFalse(iterableInterfaceContents, iterableInterfaceContents.contains("private class NativeProjection"))
        assertFalse(iterableInterfaceContents, iterableInterfaceContents.contains("import T0"))

        val observableVectorContents = filesByName.getValue("IObservableVector.kt").contents
        assertTrue(observableVectorContents, observableVectorContents.contains("MutableList<T0>"))
        assertFalse(observableVectorContents, observableVectorContents.contains("private class NativeProjection"))
        assertEquals(0, observableVectorContents.projectionCallSiteCount())

        val observableMapContents = filesByName.getValue("IObservableMap.kt").contents
        assertTrue(observableMapContents, observableMapContents.contains("MutableMap<T0, T1>"))
        assertFalse(observableMapContents, observableMapContents.contains("private class NativeProjection"))
        assertEquals(0, observableMapContents.projectionCallSiteCount())

        val mapContents = filesByName
            .getValue("ObjectMap.kt")
            .contents

        assertTrue(mapContents, mapContents.contains("Map<String, Any?>,"))
        assertTrue(mapContents, mapContents.contains("Map.Entry<String, Any?>"))
        assertFalse(mapContents, mapContents.contains("T0"))
        assertFalse(mapContents, mapContents.contains("T1"))
        assertFalse(mapContents, mapContents.contains("Unsupported"))
        val generatedContents = filesByName.combinedContents()
        assertFalse(
            generatedContents,
            Regex("(?:returnAbiType|abiType|name|type) = \\\"[^\\\"]*\\bT[01]\\b[^\\\"]*\\\"")
                .containsMatchIn(generatedContents),
        )
    }

    @Test
    fun generator_suppresses_redundant_collection_surfaces_for_runtime_class_mappings() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IKeyValuePair",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            genericParameterCount = 2,
                            properties = listOf(
                                WinRTPropertyDefinition("Key", "T0", getterMethodName = "get_Key"),
                                WinRTPropertyDefinition("Value", "T1", getterMethodName = "get_Value"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IIterable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            genericParameterCount = 1,
                            methods = listOf(WinRTMethodDefinition("First", "Windows.Foundation.Collections.IIterator<T0>")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IIterator",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222223"),
                            genericParameterCount = 1,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IVector",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                            genericParameterCount = 1,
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
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("44444444-4444-4444-4444-444444444444"),
                            genericParameterCount = 2,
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
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IStringVector",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("55555555-5555-5555-5555-555555555555"),
                            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IVector<String>")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "StringVector",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IStringVector",
                            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IStringVector", isDefault = true)),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IStringIntMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("66666666-6666-6666-6666-666666666666"),
                            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IMap<String, Int>")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "StringIntMap",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IStringIntMap",
                            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IStringIntMap", isDefault = true)),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val vectorContents = filesByName.getValue("StringVector.kt").contents
        val mapContents = filesByName.getValue("StringIntMap.kt").contents
        val vectorInterfaceContents = filesByName.getValue("IStringVector.kt").contents
        val mapInterfaceContents = filesByName.getValue("IStringIntMap.kt").contents

        assertTrue(vectorContents, vectorContents.contains("MutableList<String> {"))
        assertFalse(vectorContents, vectorContents.contains("__iStringVectorIterableCollection"))
        assertFalse(vectorContents, vectorContents.contains("Iterable<String>,"))
        assertFalse(vectorContents, vectorContents.contains("fun first("))
        assertFalse(vectorContents, vectorContents.contains("fun getAt("))
        assertFalse(vectorContents, vectorContents.contains("public fun clear("))
        assertFalse(vectorContents, vectorContents.contains("public val size"))
        assertTrue(vectorContents, vectorContents.contains("private var __iStringVectorVectorCollectionCache: MutableList<String>? = null"))
        assertTrue(vectorContents, vectorContents.contains("private val __iStringVectorVectorCollection: MutableList<String>"))
        assertTrue(vectorContents, vectorContents.contains("publishGeneratedWinRTValue("))
        assertFalse(vectorContents, vectorContents.contains("by lazy(LazyThreadSafetyMode.PUBLICATION)"))
        assertTrue(vectorInterfaceContents, vectorInterfaceContents.contains("private class NativeProjection("))
        assertTrue(vectorInterfaceContents, vectorInterfaceContents.contains("private var __iStringVectorVectorCollectionCache: MutableList<String>? = null"))
        assertTrue(vectorInterfaceContents, vectorInterfaceContents.contains("publishGeneratedWinRTValue("))
        assertFalse(vectorInterfaceContents, vectorInterfaceContents.contains("by lazy(LazyThreadSafetyMode.PUBLICATION)"))

        assertTrue(mapContents, mapContents.contains("MutableMap<String, Int>,"))
        assertFalse(mapContents, mapContents.contains("__iStringIntMapIterableCollection"))
        assertTrue(mapContents, mapContents.contains("Iterable<Map.Entry<String, Int>> {"))
        assertFalse(mapContents, mapContents.contains("fun first("))
        assertFalse(mapContents, mapContents.contains("fun lookup("))
        assertFalse(mapContents, mapContents.contains("fun hasKey("))
        assertFalse(mapContents, mapContents.contains("public fun remove(key: String)"))
        assertFalse(mapContents, mapContents.contains("public val size"))
        assertTrue(mapContents, mapContents.contains("private var __iStringIntMapMapCollectionCache: MutableMap<String, Int>? = null"))
        assertTrue(mapContents, mapContents.contains("private val __iStringIntMapMapCollection: MutableMap<String, Int>"))
        assertTrue(mapContents, mapContents.contains("publishGeneratedWinRTValue("))
        assertFalse(mapContents, mapContents.contains("by lazy(LazyThreadSafetyMode.PUBLICATION)"))
        assertTrue(mapInterfaceContents, mapInterfaceContents.contains("private class NativeProjection("))
        assertTrue(mapInterfaceContents, mapInterfaceContents.contains("private var __iStringIntMapMapCollectionCache: MutableMap<String, Int>? = null"))
        assertTrue(mapInterfaceContents, mapInterfaceContents.contains("publishGeneratedWinRTValue("))
        assertFalse(mapInterfaceContents, mapInterfaceContents.contains("by lazy(LazyThreadSafetyMode.PUBLICATION)"))
    }

    @Test
    fun generator_keeps_custom_members_named_like_collection_abi_members() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IIterable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555601"),
                            genericParameterCount = 1,
                            methods = listOf(WinRTMethodDefinition("First", "Windows.Foundation.Collections.IIterator<T0>")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IIterator",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555603"),
                            genericParameterCount = 1,
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IRemovableGroup",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555602"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IIterable<String>"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition("Remove", "Unit", parameters = listOf(WinRTParameterDefinition("value", "String"))),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "RemovableGroup",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IRemovableGroup",
                            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IRemovableGroup", isDefault = true)),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("RemovableGroup.kt")
            .contents

        assertTrue(contents, contents.contains("Iterable<String> {"))
        assertTrue(contents, contents.contains("override fun remove(`value`: String)"))
        assertFalse(contents, contents.contains("override fun first("))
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
