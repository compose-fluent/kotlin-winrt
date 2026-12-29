package io.github.composefluent.winrt.projections.generator


import com.squareup.kotlinpoet.ClassName
import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryKind
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryShape
import io.github.composefluent.winrt.metadata.WinRTAvailabilityMetadata
import io.github.composefluent.winrt.metadata.WinRTContractVersionMetadata
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTGenericParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDeclarationDescriptor
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.filterProjectionSurface
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinProjectionMemberTest {
    @Test
    fun generator_propagates_declaring_interface_platform_attributes_to_runtime_members() {
        val interfaceAvailability = WinRTAvailabilityMetadata(
            contractVersion = WinRTContractVersionMetadata(
                contractName = "Windows.Foundation.UniversalApiContract",
                version = 0x000a0000,
                platformVersion = "10.0.22621.0",
            ),
        )
        val interfaceAttributes = listOf(
            WinRTCustomAttributeDefinition(
                typeName = "Windows.Foundation.Metadata.ContractVersionAttribute",
                fixedArguments = listOf(
                    WinRTCustomAttributeValue.StringValue("Windows.Foundation.UniversalApiContract"),
                    WinRTCustomAttributeValue.IntegralValue(0x000a0000),
                ),
            ),
        )
        val getName = WinRTMethodDefinition(name = "getName", returnTypeName = "String")
        val count = WinRTPropertyDefinition(name = "Count", typeName = "Int", getterMethodName = "get_Count")
        val create = WinRTMethodDefinition(name = "createWidget", returnTypeName = "Widget", isStatic = true)
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            availability = interfaceAvailability,
                            customAttributes = interfaceAttributes,
                            methods = listOf(getName),
                            properties = listOf(count),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                            availability = interfaceAvailability,
                            customAttributes = interfaceAttributes,
                            methods = listOf(create),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IWidget",
                                    isDefault = true,
                                ),
                            ),
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
                            methods = listOf(getName, create),
                            properties = listOf(count),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath == "sample/foundation/Widget.kt" }
            .contents

        assertTrue(contents.contains("@WinRTSupportedOSPlatform(\"Windows10.0.22621.0\")\n  override fun getName(): String"))
        assertTrue(contents.contains("@WinRTSupportedOSPlatform(\"Windows10.0.22621.0\")\n  override val count: Int"))
        assertTrue(contents.contains("@WinRTSupportedOSPlatform(\"Windows10.0.22621.0\")\n    public fun createWidget(): Widget"))
    }

    @Test
    fun generator_suppresses_hresult_throw_for_declaring_interface_noexception_members() {
        val noThrowMethod = WinRTMethodDefinition(
            name = "tryRefresh",
            returnTypeName = "Boolean",
            isNoException = true,
        )
        val noThrowProperty = WinRTPropertyDefinition(
            name = "Status",
            typeName = "Int",
            getterMethodName = "get_Status",
            setterMethodName = "put_Status",
            isNoException = true,
        )
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            methods = listOf(noThrowMethod),
            properties = listOf(noThrowProperty),
            events = listOf(
                WinRTEventDefinition(
                    name = "Changed",
                    delegateTypeName = "Sample.Foundation.WidgetHandler",
                    addMethodName = "add_Changed",
                    removeMethodName = "remove_Changed",
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                            methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IWidget",
                                    isDefault = true,
                                ),
                            ),
                            methods = listOf(noThrowMethod.copy(isNoException = false)),
                            properties = listOf(noThrowProperty.copy(isNoException = false)),
                            events = contract.events,
                        ),
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
        val contents = generated
            .single { it.relativePath == "sample/foundation/Widget.kt" }
            .contents
        val interfaceContents = generated
            .single { it.relativePath == "sample/foundation/IWidget.kt" }
            .contents
        assertTrue(interfaceContents.contains("WinRTProjectionIntrinsic.getNoExceptionBoolean("))
        assertTrue(contents, contents.contains("WinRTProjectionIntrinsic.getNoExceptionBoolean("))
        assertFalse(contents, contents.contains("_iWidgetProjection"))
        assertFalse(contents.memberBody("override fun tryRefresh").contains("requireSuccess()"))
        assertFalse(contents.memberBody("override var status").contains("requireSuccess()"))
        assertTrue(
            contents.memberBody("override fun addChanged").contains("requireSuccess()") ||
                contents.memberBody("override fun addChanged").contains("changed.add(handler)") ||
                contents.memberBody("override fun addChanged").contains("_iWidgetProjection.addChanged(handler)"),
        )
        assertFalse(contents.memberBody("override fun removeChanged").contains("requireSuccess()"))
    }

    @Test
    fun generator_emits_deterministic_shell_files_for_equivalent_metadata() {
        val left = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "WidgetView",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                staticInterfaceNames = listOf("Sample.UI.IWidgetViewStatics"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(name = "create", returnTypeName = "WidgetView", isStatic = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidgetViewStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                    ),
                ),
            ),
        )
        val right = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "WidgetView",
                            kind = WinRTTypeKind.RuntimeClass,
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.UI.IWidgetViewStatics"),
                                isActivatable = true,
                            ),
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            methods = listOf(
                                WinRTMethodDefinition(name = "create", returnTypeName = "WidgetView", isStatic = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidgetViewStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                        ),
                    ),
                ),
            ),
        )

        val leftFiles = KotlinProjectionGenerator().generate(left).associateBy(KotlinProjectionFile::relativePath)
        val rightFiles = KotlinProjectionGenerator().generate(right).associateBy(KotlinProjectionFile::relativePath)

        assertEquals(leftFiles.keys, rightFiles.keys)
        assertEquals(leftFiles.mapValues { it.value.contents }, rightFiles.mapValues { it.value.contents })
    }

    @Test
    fun generator_emits_member_surfaces_for_runtime_class_and_interfaces() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            properties = listOf(
                                WinRTPropertyDefinition(name = "Title", typeName = "String", getterMethodName = "get_Title", setterMethodName = "set_Title"),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Updated",
                                    delegateTypeName = "Sample.Foundation.WidgetHandler",
                                    addMethodName = "add_Updated",
                                    removeMethodName = "remove_Updated",
                                    addMethodRowId = 20,
                                    removeMethodRowId = 21,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetExtra",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("dddddddd-bbbb-cccc-dddd-eeeeeeeeeeee"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    methodRowId = 40,
                                    parameters = listOf(
                                        WinRTParameterDefinition("baseInterface", "Object"),
                                        WinRTParameterDefinition("innerInterface", "Object"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("cccccccc-bbbb-cccc-dddd-eeeeeeeeeeee"),
                            properties = listOf(
                                WinRTPropertyDefinition(name = "MaxCount", typeName = "Int", getterMethodName = "get_MaxCount", getterMethodRowId = 30),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Reset",
                                    delegateTypeName = "Sample.Foundation.WidgetHandler",
                                    addMethodName = "add_Reset",
                                    removeMethodName = "remove_Reset",
                                    addMethodRowId = 31,
                                    removeMethodRowId = 32,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetExtra"),
                            ),
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                                factories = listOf(
                                    WinRTAttributedFactoryShape(
                                        interfaceName = "Sample.Foundation.IWidgetFactory",
                                        kind = WinRTAttributedFactoryKind.Activatable,
                                    ),
                                    composableFactory("Sample.Foundation.IWidgetFactory"),
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(name = "Title", typeName = "String", getterMethodName = "get_Title", setterMethodName = "set_Title", getterMethodRowId = 10, setterMethodRowId = 11),
                                WinRTPropertyDefinition(name = "MaxCount", typeName = "Int", isStatic = true, getterMethodName = "get_MaxCount", getterMethodRowId = 30),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Updated",
                                    delegateTypeName = "Sample.Foundation.WidgetHandler",
                                    addMethodName = "add_Updated",
                                    removeMethodName = "remove_Updated",
                                    addMethodRowId = 20,
                                    removeMethodRowId = 21,
                                ),
                                WinRTEventDefinition(
                                    name = "Reset",
                                    delegateTypeName = "Sample.Foundation.WidgetHandler",
                                    isStatic = true,
                                    addMethodName = "add_Reset",
                                    removeMethodName = "remove_Reset",
                                    addMethodRowId = 31,
                                    removeMethodRowId = 32,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents

        assertTrue(widgetContents.contains("public open class Widget"))
        assertTrue(widgetContents, widgetContents.contains(", IWidget,"))
        assertTrue(widgetContents.contains("IWidgetExtra"))
        assertTrue(widgetContents.contains("WinRTObjectBase<IInspectableReference>"))
        assertFalse(widgetContents.contains("val _inner: IInspectableReference"))
        assertTrue(widgetContents.contains("@Volatile\n  private var _iWidgetExtraCache: IUnknownReference? = null"))
        assertTrue(widgetContents.contains("get() = _iWidgetExtraCache ?: _iWidgetExtraMake()"))
        assertFalse(widgetContents.contains("override fun resolveInterfaceForMarshaling"))
        assertTrue(widgetContents.contains("publishGeneratedWinRTObjectReference("))
        assertTrue(widgetContents.contains("{ _iWidgetExtraCache },"))
        assertTrue(widgetContents.contains("_iWidgetExtraCache = value"))
        assertFalse(widgetContents.contains("WinRTObjectReferenceCache"))
        assertFalse(widgetContents.contains("private val _iWidgetExtra: IUnknownReference by lazy"))
        assertFalse(widgetContents.contains("TITLE_GETTER_SLOT_OWNER_INTERFACE"))
        assertFalse(widgetContents.contains("TITLE_GETTER_SLOT_OWNER_CACHE"))
        assertTrue(
            widgetContents.contains("const val TITLE_GETTER_SLOT: Int =") ||
                widgetContents.contains("val TITLE_GETTER_SLOT: Int ="),
        )
        assertTrue(widgetContents.contains("var title: String"))
        assertTrue(widgetContents.contains("val maxCount: Int"))
        assertTrue(widgetContents.contains("fun addUpdated(handler: WidgetHandler?): EventRegistrationToken"))
        assertTrue(widgetContents, widgetContents.contains("updated.add(handler)"))
        assertTrue(widgetContents.contains("updated.remove(token)") || widgetContents.contains("removeUpdated(token)"))
        assertTrue(widgetContents.contains("fun addReset(handler: WidgetHandler?): EventRegistrationToken"))
        assertTrue(widgetContents.contains("public val reset: WinRTEvent<WidgetHandler>"))
        assertTrue(widgetContents.contains("public fun removeReset(token: EventRegistrationToken)"))
        assertFalse(widgetContents.contains("fun addUpdated(handler: WidgetHandler?): EventRegistrationToken {\n        return __handlerHandle.createReference().use"))
        assertTrue(widgetContents.contains("public const val FACTORY_INTERFACE: String = \"Sample.Foundation.IWidgetFactory\""))
        assertTrue(widgetContents.contains("Projections.registerDefaultInterfaceType(Widget::class, IWidget::class, DEFAULT_INTERFACE_IID)"))
        assertTrue(widgetContents.filterNot(Char::isWhitespace).contains(
            "Projections.registerDefaultInterfaceTypeName(TYPE_NAME,DEFAULT_INTERFACE,\"{11111111-2222-3333-4444-555555555555}\")"
        ))

        fun supportedFiles(reference: Boolean) = KotlinProjectionGenerator(
            emitSupportFiles = true, supportOwnerIdentity = "sample.jar", referenceProjection = reference,
        ).generate(model).associate { it.relativePath.substringAfterLast('/') to it.contents }
        val supported = supportedFiles(false)
        val helper = "registerRuntimeClass_sample_jar"
        val widget = supported.getValue("Widget.kt")
        val anchor = supported.getValue("WinRTProjectionSupportAnchor_sample_jar.kt")
        assertTrue(widget, widget.indexOf("$helper(") > widget.indexOf("registerRuntimeClassFactory("))
        assertTrue(widget, widget.filterNot(Char::isWhitespace).contains(
            "IWidget::class,DEFAULT_INTERFACE,\"{11111111-2222-3333-4444-555555555555}\""
        ))
        assertFalse(widget.contains("registerCustomAbiTypeMapping("))
        assertTrue(anchor, anchor.contains("internal fun $helper("))
        assertTrue(anchor, anchor.contains("private fun Projections.registerGeneratedRuntimeClass("))
        assertTrue(anchor, anchor.contains("registerDefaultInterfaceType(type, defaultInterface, handle.interfaceId)"))
        val reference = supportedFiles(true)
        val referenceAnchor = reference.getValue("WinRTProjectionSupportAnchor_sample_jar.kt")
        assertTrue(referenceAnchor.contains("internal fun $helper("))
        assertFalse(referenceAnchor.contains("registerCustomAbiTypeMapping("))
        assertFalse(reference.getValue("Widget.kt").contains(helper))
    }

    @Test
    fun generator_registers_generic_default_interface_by_name_and_signature_without_kclass_literal() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IBox",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"),
                            genericParameterCount = 1,
                            genericParameters = listOf(WinRTGenericParameterDefinition("T", 0)),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "StringBox",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IBox<String>",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IBox<String>", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .first { it.relativePath.endsWith("StringBox.kt") }
            .contents

        assertTrue(contents.contains("public const val DEFAULT_INTERFACE: String = \"Sample.Foundation.IBox<String>\""))
        assertTrue(contents.contains("Projections.registerDefaultInterfaceTypeName(TYPE_NAME, DEFAULT_INTERFACE"))
        assertTrue(contents.contains("WinRTTypeSignature.parameterizedInterface("))
        assertTrue(contents.contains("IBox.Metadata.IID"))
        assertTrue(contents.contains("WinRTTypeSignature.string()"))
        assertFalse(contents.contains("IBox<String>::class"))
    }

    @Test
    fun generator_emits_runtime_member_binding_descriptors_from_default_and_extra_interfaces() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetBase",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            properties = listOf(
                                WinRTPropertyDefinition(name = "Name", typeName = "String", getterMethodName = "get_Name", getterMethodRowId = 10),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetBase"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetExtra",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "refresh", returnTypeName = "Unit", methodRowId = 20),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetExtra"),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(name = "Name", typeName = "String", getterMethodName = "get_Name"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(name = "refresh", returnTypeName = "Unit"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val widgetContents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Widget.kt")
            .contents

        assertFalse(widgetContents.contains("NAME_GETTER_SLOT_OWNER_INTERFACE"))
        assertFalse(widgetContents.contains("NAME_GETTER_SLOT_OWNER_CACHE"))
        assertTrue(widgetContents.contains("const val NAME_GETTER_SLOT: Int ="))
        assertFalse(widgetContents.contains("REFRESH_SLOT_OWNER_INTERFACE"))
        assertFalse(widgetContents.contains("REFRESH_SLOT_OWNER_CACHE"))
        assertTrue(widgetContents.contains("const val REFRESH_SLOT: Int ="))
    }

    @Test
    fun runtime_class_required_interface_members_use_declaring_interface_reference() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IValue",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Value",
                                    typeName = "Int",
                                    getterMethodName = "get_Value",
                                    getterMethodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            isExclusiveTo = true,
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IValue"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IValue"),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Value",
                                    typeName = "Int",
                                    getterMethodName = "get_Value",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val widgetContents = KotlinProjectionGenerator()
            .generate(model)
            .first { it.relativePath.substringAfterLast('/') == "Widget.kt" }
            .contents

        assertTrue(widgetContents, Regex("""getInt32\(\s*_iValue,\s*6,""").containsMatchIn(widgetContents))
        assertFalse(widgetContents, Regex("""getInt32\(\s*_defaultInterface,\s*6,""").containsMatchIn(widgetContents))
        assertFalse(widgetContents, widgetContents.contains("IWidget.Metadata.wrap(_iValue)"))
    }

    @Test
    fun runtime_class_projection_forwarding_chooses_owner_cache_with_mixed_declaring_interfaces() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IValue",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Value",
                                    typeName = "Int",
                                    getterMethodName = "get_Value",
                                    getterMethodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            isExclusiveTo = true,
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IValue"),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Name",
                                    typeName = "String",
                                    getterMethodName = "get_Name",
                                    getterMethodRowId = 7,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IValue"),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Value",
                                    typeName = "Int",
                                    getterMethodName = "get_Value",
                                ),
                                WinRTPropertyDefinition(
                                    name = "Name",
                                    typeName = "String",
                                    getterMethodName = "get_Name",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val widgetContents = KotlinProjectionGenerator()
            .generate(model)
            .first { it.relativePath.substringAfterLast('/') == "Widget.kt" }
            .contents

        assertFalse(widgetContents, widgetContents.contains("_iWidgetProjection"))
        // The inherited IValue slot still uses its own queried reference.
        assertTrue(widgetContents, widgetContents.normalizedSource().contains("WinRTProjectionIntrinsic.getInt32( _iValue, 6,"))
        assertTrue(widgetContents, widgetContents.normalizedSource().contains("WinRTProjectionIntrinsic.getString( _defaultInterface, 6,"))
        assertFalse(widgetContents, widgetContents.contains("IWidget.Metadata.wrap(_iValue)"))
    }

    @Test
    fun generator_binds_simple_runtime_getters_and_no_arg_methods() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "refresh", returnTypeName = "Unit", methodRowId = 10),
                                WinRTMethodDefinition(name = "version", returnTypeName = "Int", methodRowId = 11),
                                WinRTMethodDefinition(name = "isReady", returnTypeName = "Boolean", methodRowId = 12),
                                WinRTMethodDefinition(name = "label", returnTypeName = "String", methodRowId = 13),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(name = "Name", typeName = "String", getterMethodName = "get_Name", getterMethodRowId = 14),
                                WinRTPropertyDefinition(name = "Count", typeName = "Int", getterMethodName = "get_Count", getterMethodRowId = 15),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(name = "refresh", returnTypeName = "Unit"),
                                WinRTMethodDefinition(name = "version", returnTypeName = "Int"),
                                WinRTMethodDefinition(name = "isReady", returnTypeName = "Boolean"),
                                WinRTMethodDefinition(name = "label", returnTypeName = "String"),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(name = "Name", typeName = "String", getterMethodName = "get_Name"),
                                WinRTPropertyDefinition(name = "Count", typeName = "Int", getterMethodName = "get_Count"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val interfaceContents = filesByName.getValue("IWidget.kt").contents

        assertFalse(widgetContents.contains("WinRTAbiMarshalers"))
        assertTrue(widgetContents.contains("fun refresh()"))
        assertTrue(widgetContents.contains("REFRESH_SLOT"))
        assertTrue(widgetContents, widgetContents.memberBody("override fun refresh").contains("_defaultInterface"))
        assertTrue(widgetContents.contains("fun version(): Int"))
        assertTrue(widgetContents.contains("VERSION_SLOT"))
        assertTrue(widgetContents, widgetContents.memberBody("override fun version").contains("WinRTProjectionIntrinsic.getInt32("))
        assertTrue(widgetContents.contains("fun isReady(): Boolean"))
        assertTrue(widgetContents.contains("ISREADY_SLOT"))
        assertTrue(widgetContents, widgetContents.memberBody("override fun isReady").contains("WinRTProjectionIntrinsic.getBoolean("))
        assertTrue(widgetContents.contains("fun label(): String"))
        assertFalse(widgetContents.contains("invokeAbi("))
        assertTrue(widgetContents, widgetContents.memberBody("override fun label").contains("WinRTProjectionIntrinsic.getString("))
        assertTrue(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.getString("))
        assertTrue(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.getInt32("))
        assertTrue(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.getBoolean("))
        assertEquals(0, interfaceContents.projectionCallSiteCount())
        assertTrue(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.invokeVoid("))
        assertTrue(widgetContents.contains("LABEL_SLOT"))
        assertTrue(widgetContents.contains("NAME_GETTER_SLOT"))
        assertTrue(widgetContents.contains("COUNT_GETTER_SLOT"))
    }

    @Test
    fun generator_binds_string_and_uint32_members_through_descriptor_intrinsics() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "getNamedString",
                                    returnTypeName = "String",
                                    parameters = listOf(WinRTParameterDefinition("name", "String")),
                                    methodRowId = 10,
                                ),
                                WinRTMethodDefinition(
                                    name = "getStringAt",
                                    returnTypeName = "String",
                                    parameters = listOf(WinRTParameterDefinition("index", "UInt")),
                                    methodRowId = 11,
                                ),
                                WinRTMethodDefinition(
                                    name = "rename",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("name", "String")),
                                    methodRowId = 12,
                                ),
                                WinRTMethodDefinition(
                                    name = "setSelectedIndex",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("index", "UInt")),
                                    methodRowId = 13,
                                ),
                                WinRTMethodDefinition(
                                    name = "getNamedStringOrDefault",
                                    returnTypeName = "String",
                                    parameters = listOf(
                                        WinRTParameterDefinition("name", "String"),
                                        WinRTParameterDefinition("defaultValue", "String"),
                                    ),
                                    methodRowId = 16,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Title",
                                    typeName = "String",
                                    getterMethodName = "get_Title",
                                    getterMethodRowId = 14,
                                    setterMethodName = "put_Title",
                                    setterMethodRowId = 15,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "getNamedString",
                                    returnTypeName = "String",
                                    parameters = listOf(WinRTParameterDefinition("name", "String")),
                                ),
                                WinRTMethodDefinition(
                                    name = "getStringAt",
                                    returnTypeName = "String",
                                    parameters = listOf(WinRTParameterDefinition("index", "UInt")),
                                ),
                                WinRTMethodDefinition(
                                    name = "rename",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("name", "String")),
                                ),
                                WinRTMethodDefinition(
                                    name = "setSelectedIndex",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("index", "UInt")),
                                ),
                                WinRTMethodDefinition(
                                    name = "getNamedStringOrDefault",
                                    returnTypeName = "String",
                                    parameters = listOf(
                                        WinRTParameterDefinition("name", "String"),
                                        WinRTParameterDefinition("defaultValue", "String"),
                                    ),
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Title",
                                    typeName = "String",
                                    getterMethodName = "get_Title",
                                    setterMethodName = "put_Title",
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
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val interfaceContents = filesByName.getValue("IWidget.kt").contents

        assertFalse(widgetContents.contains("WinRTAbiMarshalers"))
        assertTrue(widgetContents.contains("fun getNamedString(name: String): String"))
        assertTrue(widgetContents.contains("fun getNamedStringOrDefault(name: String, defaultValue: String): String"))
        assertTrue(widgetContents, widgetContents.memberBody("override fun getNamedString").contains("_defaultInterface"))
        val support = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents
        assertEquals(3, support.projectionCallSiteCount())
        val normalizedInterface = support.normalizedSource()
        assertEquals(0, Regex("withWinRTOwnedHStringResult\\s*\\{").findAll(normalizedInterface).count())
        assertTrue(support, normalizedInterface.contains("arg0: String"))
        assertTrue(
            interfaceContents,
            normalizedInterface.contains(
                "arg0: UInt",
            ),
        )
        assertTrue(support, normalizedInterface.contains("arg1: String"))
        assertFalse(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.callScalar("))
        assertTrue(interfaceContents, interfaceContents.contains("WinRTModulePlatformAbiCall.callSite_"))
        assertTrue(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(interfaceContents, interfaceContents.contains("HString.createReference(name)"))
        assertFalse(interfaceContents, interfaceContents.contains("HString.createReference(defaultValue)"))
        assertFalse(interfaceContents, interfaceContents.contains("PlatformAbi.confinedScope()"))
        assertTrue(widgetContents.contains("GETNAMEDSTRING_SLOT"))
        assertTrue(widgetContents.contains("fun getStringAt(index: UInt): String"))
        assertTrue(widgetContents, widgetContents.memberBody("override fun getStringAt").contains("_defaultInterface"))
        assertTrue(widgetContents.contains("GETSTRINGAT_SLOT"))
        assertTrue(widgetContents.contains("fun rename(name: String)"))
        assertTrue(widgetContents.contains("RENAME_SLOT"))
        assertTrue(widgetContents.contains("fun setSelectedIndex(index: UInt)"))
        assertTrue(widgetContents.contains("SETSELECTEDINDEX_SLOT"))
        assertTrue(widgetContents.contains("var title: String"))
        assertTrue(widgetContents.contains("TITLE_SETTER_SLOT"))
    }

    @Test
    fun generator_binds_single_parameter_boolean_and_double_members() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setReady",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("ready", "Boolean")),
                                    methodRowId = 10,
                                ),
                                WinRTMethodDefinition(
                                    name = "createNumberValue",
                                    returnTypeName = "Sample.Foundation.WidgetValue",
                                    parameters = listOf(WinRTParameterDefinition("value", "Double")),
                                    methodRowId = 11,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Ready",
                                    typeName = "Boolean",
                                    getterMethodName = "get_Ready",
                                    getterMethodRowId = 12,
                                    setterMethodName = "put_Ready",
                                    setterMethodRowId = 13,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetValue",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidgetValue",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetValue", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetValue",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setReady",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("ready", "Boolean")),
                                ),
                                WinRTMethodDefinition(
                                    name = "createNumberValue",
                                    returnTypeName = "Sample.Foundation.WidgetValue",
                                    parameters = listOf(WinRTParameterDefinition("value", "Double")),
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Ready",
                                    typeName = "Boolean",
                                    getterMethodName = "get_Ready",
                                    setterMethodName = "put_Ready",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val widgetContents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Widget.kt")
            .contents

        assertFalse(widgetContents.contains("WinRTAbiMarshalers"))
        assertTrue(widgetContents.contains("fun setReady(ready: Boolean)"))
        assertTrue(widgetContents.contains("SETREADY_SLOT"))
        assertTrue(widgetContents.contains("fun createNumberValue("))
        assertTrue(widgetContents.contains("Double): WidgetValue"))
        assertTrue(widgetContents.contains("CREATENUMBERVALUE_SLOT"))
        assertTrue(widgetContents, widgetContents.memberBody("override fun createNumberValue").contains("_defaultInterface"))
        assertTrue(widgetContents.contains("var ready: Boolean"))
        assertTrue(widgetContents.contains("READY_SETTER_SLOT"))
    }

    @Test
    fun generator_routes_nullable_value_properties_through_runtime_reference_projection_interop() {
        val referenceIntBinding = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.Reference,
            typeName = "Windows.Foundation.IReference<Int>",
            interfaceId = Guid("61C17706-2D65-11E0-9AE8-D48564015472"),
            typeArguments = listOf(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int")),
        )
        val property = KotlinProjectionRenderer().renderBoundProperty(
            plan = KotlinTypeProjectionPlan(
                type = WinRTTypeDefinition(
                    namespace = "Sample.Foundation",
                    name = "Widget",
                    kind = WinRTTypeKind.RuntimeClass,
                    isSealedType = true,
                ),
                packageName = "sample.foundation",
                relativePath = "sample/foundation/Widget.kt",
                declarationKind = KotlinProjectionDeclarationKind.Class,
                typeDeclarationDescriptor = WinRTTypeDeclarationDescriptor(
                    typeName = "Sample.Foundation.Widget",
                    declarationKind = WinRTTypeKind.RuntimeClass,
                    writesProjectedDeclaration = true,
                    writesAbiDeclaration = true,
                    writesWrapperDeclaration = true,
                    writesImplementationClass = false,
                    writesHelperClass = true,
                    netStandardBranch = false,
                ),
                instanceMemberBindings = listOf(
                    KotlinProjectionInstanceMemberBinding(
                        bindingName = "SELECTION_GETTER_SLOT",
                        ownerInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        ownerCachePropertyName = "_defaultInterface",
                        slotInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        slotConstantName = "SELECTION_GETTER_SLOT",
                        slot = 6,
                        returnBinding = referenceIntBinding,
                    ),
                    KotlinProjectionInstanceMemberBinding(
                        bindingName = "SELECTION_SETTER_SLOT",
                        ownerInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        ownerCachePropertyName = "_defaultInterface",
                        slotInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        slotConstantName = "SELECTION_SETTER_SLOT",
                        slot = 7,
                        returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                        parameterBindings = listOf(KotlinProjectionAbiParameterBinding("value", referenceIntBinding)),
                    ),
                ),
            ),
            property = WinRTPropertyDefinition(
                name = "Selection",
                typeName = "Windows.Foundation.IReference<Int>",
                getterMethodName = "get_Selection",
                setterMethodName = "put_Selection",
            ),
        ).toString()

        assertTrue(property, property.contains("var selection: kotlin.Int?"))
        assertEquals(property, 2, property.projectionCallSiteCount())
        val normalizedProperty = property.normalizedSource()
        assertTrue(property, normalizedProperty.contains("val __winrtCallSiteResult: kotlin.Int? = io.github.composefluent.winrt.runtime.winRTProjectionCallSiteArguments("))
        assertTrue(property, normalizedProperty.contains("val __winrtCallSiteArgument2: kotlin.Int? = value"))
        assertTrue(
            property,
            normalizedProperty.contains(
                "@io.github.composefluent.winrt.runtime.WinRTProjectionCallSite(" +
                    "returnAbiType = \"Windows.Foundation.IReference<Int>\")",
            ),
        )
        assertTrue(
            property,
            normalizedProperty.contains(
                "@io.github.composefluent.winrt.runtime.WinRTProjectionParameter(" +
                    "abiType = \"Windows.Foundation.IReference<Int>\")",
            ),
        )
        assertFalse(property.contains("WinRTProjectionIntrinsic.getInt32"))
        assertFalse(property.contains("WinRTProjectionIntrinsic.setInt32"))
        assertFalse(property.contains("WinRTReferenceProjection.fromAbi(PlatformAbi.readPointer(__resultOut)"))
        assertFalse(property.contains("WinRTReferenceProjection.createMarshaler(value"))
    }

    @Test
    fun generator_omits_plain_runtime_class_output_codec_for_plugin_direct_wrap() {
        val method = WinRTMethodDefinition(
            name = "GetChild",
            returnTypeName = "Sample.Foundation.WidgetChild",
        )
        val support = KotlinModulePlatformAbiCallSupport(
            className = ClassName("sample.foundation", "WinRTModulePlatformAbiCall"),
            enabledCalls = emptySet(),
        )
        val methodSource = KotlinProjectionRenderer(modulePlatformAbiCalls = support).renderBoundMethod(
            plan = KotlinTypeProjectionPlan(
                type = WinRTTypeDefinition(
                    namespace = "Sample.Foundation",
                    name = "Widget",
                    kind = WinRTTypeKind.RuntimeClass,
                    methods = listOf(method),
                ),
                packageName = "sample.foundation",
                relativePath = "sample/foundation/Widget.kt",
                declarationKind = KotlinProjectionDeclarationKind.Class,
                typeDeclarationDescriptor = WinRTTypeDeclarationDescriptor(
                    typeName = "Sample.Foundation.Widget",
                    declarationKind = WinRTTypeKind.RuntimeClass,
                    writesProjectedDeclaration = true,
                    writesAbiDeclaration = true,
                    writesWrapperDeclaration = true,
                    writesImplementationClass = false,
                    writesHelperClass = true,
                    netStandardBranch = false,
                ),
                instanceMemberBindings = listOf(
                    KotlinProjectionInstanceMemberBinding(
                        bindingName = "GETCHILD_SLOT",
                        ownerInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        ownerCachePropertyName = "_defaultInterface",
                        slotInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        slotConstantName = "GETCHILD_SLOT",
                        slot = 6,
                        returnBinding = KotlinProjectionAbiTypeBinding(
                            kind = KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
                            typeName = "Sample.Foundation.WidgetChild",
                            resolvedTypeName = "Sample.Foundation.WidgetChild",
                        ),
                    ),
                ),
            ),
            method = method,
        ).toString()
        val supportFiles = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)

        assertEquals(1, methodSource.projectionCallSiteCount())
        assertTrue(methodSource, methodSource.contains("override fun getChild"))
        assertTrue(methodSource, methodSource.normalizedSource().contains("val __winrtCallSiteResult: sample.foundation.WidgetChild = io.github.composefluent.winrt.runtime.winRTProjectionCallSiteArguments("))
        assertTrue(supportFiles.isEmpty())
    }

    @Test
    fun generator_routes_scalar_property_getters_through_projection_intrinsics() {
        val property = KotlinProjectionRenderer().renderBoundProperty(
            plan = KotlinTypeProjectionPlan(
                type = WinRTTypeDefinition(
                    namespace = "Sample.Foundation",
                    name = "Widget",
                    kind = WinRTTypeKind.RuntimeClass,
                    isSealedType = true,
                ),
                packageName = "sample.foundation",
                relativePath = "sample/foundation/Widget.kt",
                declarationKind = KotlinProjectionDeclarationKind.Class,
                typeDeclarationDescriptor = WinRTTypeDeclarationDescriptor(
                    typeName = "Sample.Foundation.Widget",
                    declarationKind = WinRTTypeKind.RuntimeClass,
                    writesProjectedDeclaration = true,
                    writesAbiDeclaration = true,
                    writesWrapperDeclaration = true,
                    writesImplementationClass = false,
                    writesHelperClass = true,
                    netStandardBranch = false,
                ),
                instanceMemberBindings = listOf(
                    KotlinProjectionInstanceMemberBinding(
                        bindingName = "COUNT_GETTER_SLOT",
                        ownerInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        ownerCachePropertyName = "_defaultInterface",
                        slotInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        slotConstantName = "COUNT_GETTER_SLOT",
                        slot = 6,
                        returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int"),
                    ),
                ),
            ),
            property = WinRTPropertyDefinition(
                name = "Count",
                typeName = "Int",
                getterMethodName = "get_Count",
            ),
        ).toString()

        assertTrue(property, property.contains("val count: kotlin.Int"))
        assertTrue(property, property.contains("WinRTProjectionIntrinsic.getInt32("))
        assertFalse(property.contains("WinRTInstanceProjectionInterop.getInt32"))
        assertFalse(property.contains("PlatformAbi.confinedScope()"))
        assertFalse(property.contains("ComVtableInvoker.invokeArgs"))
    }

    @Test
    fun generator_routes_interface_proxy_scalar_property_getters_through_projection_intrinsics() {
        val interfaceType = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555570"),
            properties = listOf(
                WinRTPropertyDefinition(
                    name = "Ready",
                    typeName = "Boolean",
                    getterMethodName = "get_Ready",
                    getterMethodRowId = 6,
                ),
            ),
        )

        val property = KotlinProjectionRenderer().renderInterfaceProxyProperty(
            slotInterfaceType = interfaceType,
            property = interfaceType.properties.single(),
            typesByQualifiedName = mapOf(interfaceType.qualifiedName to interfaceType),
        ).toString()

        assertTrue(property, property.contains("override val ready: kotlin.Boolean"))
        assertTrue(property, property.contains("WinRTProjectionIntrinsic.getBoolean("))
        assertFalse(property.contains("WinRTInstanceProjectionInterop.getBoolean"))
        assertFalse(property.contains("PlatformAbi.confinedScope()"))
        assertFalse(property.contains("ComVtableInvoker.invokeArgs"))
    }

    @Test
    fun generator_routes_struct_properties_through_projection_intrinsics() {
        val property = KotlinProjectionRenderer().renderBoundProperty(
            plan = KotlinTypeProjectionPlan(
                type = WinRTTypeDefinition(
                    namespace = "Sample.Foundation",
                    name = "Widget",
                    kind = WinRTTypeKind.RuntimeClass,
                    isSealedType = true,
                ),
                packageName = "sample.foundation",
                relativePath = "sample/foundation/Widget.kt",
                declarationKind = KotlinProjectionDeclarationKind.Class,
                typeDeclarationDescriptor = WinRTTypeDeclarationDescriptor(
                    typeName = "Sample.Foundation.Widget",
                    declarationKind = WinRTTypeKind.RuntimeClass,
                    writesProjectedDeclaration = true,
                    writesAbiDeclaration = true,
                    writesWrapperDeclaration = true,
                    writesImplementationClass = false,
                    writesHelperClass = true,
                    netStandardBranch = false,
                ),
                instanceMemberBindings = listOf(
                    KotlinProjectionInstanceMemberBinding(
                        bindingName = "CENTER_GETTER_SLOT",
                        ownerInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        ownerCachePropertyName = "_defaultInterface",
                        slotInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        slotConstantName = "CENTER_GETTER_SLOT",
                        slot = 6,
                        returnBinding = KotlinProjectionAbiTypeBinding(
                            kind = KotlinProjectionAbiValueKind.Struct,
                            typeName = "Sample.Foundation.Point",
                            sourceTypeKind = WinRTTypeKind.Struct,
                            abiSize = 8,
                            abiAlignment = 4,
                            structFieldBindings = listOf(
                                KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Float, "Float"),
                                KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Float, "Float"),
                            ),
                            structFieldOffsets = listOf(0, 4),
                        ),
                    ),
                    KotlinProjectionInstanceMemberBinding(
                        bindingName = "CENTER_SETTER_SLOT",
                        ownerInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        ownerCachePropertyName = "_defaultInterface",
                        slotInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        slotConstantName = "CENTER_SETTER_SLOT",
                        slot = 7,
                        returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                        parameterBindings = listOf(
                            KotlinProjectionAbiParameterBinding(
                                name = "value",
                                typeBinding = KotlinProjectionAbiTypeBinding(
                                    kind = KotlinProjectionAbiValueKind.Struct,
                                    typeName = "Sample.Foundation.Point",
                                    sourceTypeKind = WinRTTypeKind.Struct,
                                    abiSize = 8,
                                    abiAlignment = 4,
                                    structFieldBindings = listOf(
                                        KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Float, "Float"),
                                        KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Float, "Float"),
                                    ),
                                    structFieldOffsets = listOf(0, 4),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
            property = WinRTPropertyDefinition(
                name = "Center",
                typeName = "Sample.Foundation.Point",
                getterMethodName = "get_Center",
                setterMethodName = "put_Center",
            ),
        ).toString()

        assertEquals(2, property.projectionCallSiteCount())
        assertTrue(property, property.contains("val __winrtCallSiteResult: sample.foundation.Point"))
        assertTrue(property, property.contains("val __winrtCallSiteArgument2: sample.foundation.Point = value"))
        assertFalse(property.contains("WinRTProjectionIntrinsic"))
        assertFalse(property.contains("\"Struct8_4\""))
        assertFalse(property.contains("WinRTInstanceProjectionInterop"))
        assertFalse(property.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_routes_projected_object_property_getters_through_projection_intrinsics() {
        val property = KotlinProjectionRenderer().renderBoundProperty(
            plan = KotlinTypeProjectionPlan(
                type = WinRTTypeDefinition(
                    namespace = "Sample.Foundation",
                    name = "Widget",
                    kind = WinRTTypeKind.RuntimeClass,
                    isSealedType = true,
                ),
                packageName = "sample.foundation",
                relativePath = "sample/foundation/Widget.kt",
                declarationKind = KotlinProjectionDeclarationKind.Class,
                typeDeclarationDescriptor = WinRTTypeDeclarationDescriptor(
                    typeName = "Sample.Foundation.Widget",
                    declarationKind = WinRTTypeKind.RuntimeClass,
                    writesProjectedDeclaration = true,
                    writesAbiDeclaration = true,
                    writesWrapperDeclaration = true,
                    writesImplementationClass = false,
                    writesHelperClass = true,
                    netStandardBranch = false,
                ),
                instanceMemberBindings = listOf(
                    KotlinProjectionInstanceMemberBinding(
                        bindingName = "OWNER_GETTER_SLOT",
                        ownerInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        ownerCachePropertyName = "_defaultInterface",
                        slotInterfaceQualifiedName = "Sample.Foundation.IWidget",
                        slotConstantName = "OWNER_GETTER_SLOT",
                        slot = 6,
                        returnBinding = KotlinProjectionAbiTypeBinding(
                            kind = KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
                            typeName = "Sample.Foundation.Widget",
                            sourceTypeKind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
            ),
            property = WinRTPropertyDefinition(
                name = "Owner",
                typeName = "Sample.Foundation.Widget",
                getterMethodName = "get_Owner",
            ),
        ).toString()

        assertTrue(property, property.contains("val owner: sample.foundation.Widget"))
        assertEquals(1, property.projectionCallSiteCount())
        assertTrue(property, property.normalizedSource().contains("val __winrtCallSiteResult: sample.foundation.Widget = io.github.composefluent.winrt.runtime.winRTProjectionCallSiteArguments("))
        assertFalse(property.contains("WinRTInstanceProjectionInterop.getProjectedRuntimeClass"))
        assertFalse(property.contains("PlatformAbi.confinedScope()"))
        assertFalse(property.contains("ComVtableInvoker.invokeArgs"))
    }

    @Test
    fun generator_routes_interface_proxy_projected_object_property_getters_through_projection_intrinsics() {
        val widgetType = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "Widget",
            kind = WinRTTypeKind.RuntimeClass,
        )
        val interfaceType = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555571"),
            properties = listOf(
                WinRTPropertyDefinition(
                    name = "Owner",
                    typeName = "Widget",
                    getterMethodName = "get_Owner",
                    getterMethodRowId = 6,
                ),
            ),
        )

        val property = KotlinProjectionRenderer().renderInterfaceProxyProperty(
            slotInterfaceType = interfaceType,
            property = interfaceType.properties.single(),
            typesByQualifiedName = mapOf(
                interfaceType.qualifiedName to interfaceType,
                widgetType.qualifiedName to widgetType,
            ),
        ).toString()

        assertTrue(property, property.contains("override val owner: Widget?"))
        assertEquals(1, property.projectionCallSiteCount())
        assertTrue(property, property.normalizedSource().contains("val __winrtCallSiteResult: Widget? = io.github.composefluent.winrt.runtime.winRTProjectionCallSiteArguments("))
        assertFalse(property.contains("WinRTInstanceProjectionInterop.getProjectedRuntimeClass"))
        assertFalse(property.contains("PlatformAbi.confinedScope()"))
        assertFalse(property.contains("ComVtableInvoker.invokeArgs"))
    }

    @Test
    fun generator_projects_known_nullable_xaml_object_properties_as_nullable() {
        val systemBackdropProperty = WinRTPropertyDefinition(
            name = "SystemBackdrop",
            typeName = "Microsoft.UI.Xaml.Media.SystemBackdrop",
            getterMethodName = "get_SystemBackdrop",
            setterMethodName = "put_SystemBackdrop",
            getterMethodRowId = 6,
            setterMethodRowId = 7,
        )
        val clipProperty = WinRTPropertyDefinition(
            name = "Clip",
            typeName = "Microsoft.UI.Xaml.Media.RectangleGeometry",
            getterMethodName = "get_Clip",
            setterMethodName = "put_Clip",
            getterMethodRowId = 6,
            setterMethodRowId = 7,
        )
        val contentProperty = WinRTPropertyDefinition(
            name = "Content",
            typeName = "System.Object",
            getterMethodName = "get_Content",
            setterMethodName = "put_Content",
            getterMethodRowId = 6,
            setterMethodRowId = 7,
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Media",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media",
                            name = "ISystemBackdrop",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555580"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media",
                            name = "SystemBackdrop",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.Media.ISystemBackdrop",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Media.ISystemBackdrop", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media",
                            name = "IRectangleGeometry",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555581"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media",
                            name = "RectangleGeometry",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.Media.IRectangleGeometry",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Media.IRectangleGeometry", isDefault = true),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IWindow",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555582"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "SetOptions",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("options", "Microsoft.UI.Xaml.IWindow2"),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IWindow2",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555585"),
                            properties = listOf(systemBackdropProperty),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "Window",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.IWindow",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IWindow", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IWindow2"),
                            ),
                            properties = listOf(systemBackdropProperty),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IUIElement",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555583"),
                            properties = listOf(clipProperty),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "UIElement",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.IUIElement",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IUIElement", isDefault = true),
                            ),
                            properties = listOf(clipProperty),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Controls",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Controls",
                            name = "IContentControl",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555584"),
                            properties = listOf(contentProperty),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Controls",
                            name = "ContentControl",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.Controls.IContentControl",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Controls.IContentControl", isDefault = true),
                            ),
                            properties = listOf(contentProperty),
                        ),
                    ),
                ),
            ),
        )

        val plansByName = KotlinProjectionPlanner().plan(model).associateBy { it.type.qualifiedName }
        val renderer = KotlinProjectionRenderer()
        val windowPlan = plansByName.getValue("Microsoft.UI.Xaml.Window")
        val window2Plan = plansByName.getValue("Microsoft.UI.Xaml.IWindow2")
        val uiElementPlan = plansByName.getValue("Microsoft.UI.Xaml.UIElement")
        val contentControlPlan = plansByName.getValue("Microsoft.UI.Xaml.Controls.ContentControl")

        assertEquals(
            "Microsoft.UI.Xaml.Media.SystemBackdrop?",
            windowPlan.instanceMemberBindings.first { it.bindingName == "SYSTEMBACKDROP_GETTER_SLOT" }.returnBinding.typeName,
        )
        assertEquals(
            "Microsoft.UI.Xaml.Media.SystemBackdrop?",
            window2Plan.instanceMemberBindings.first { it.bindingName == "SYSTEMBACKDROP_GETTER_SLOT" }.returnBinding.typeName,
        )
        assertEquals(
            "Microsoft.UI.Xaml.Media.RectangleGeometry?",
            uiElementPlan.instanceMemberBindings.first { it.bindingName == "CLIP_SETTER_SLOT" }.parameterBindings.single().typeBinding.typeName,
        )
        assertEquals(
            "System.Object?",
            contentControlPlan.instanceMemberBindings.first { it.bindingName == "CONTENT_GETTER_SLOT" }.returnBinding.typeName,
        )

        val windowProperty = renderer.renderBoundProperty(windowPlan, systemBackdropProperty).toString()
        val clipPropertySource = renderer.renderBoundProperty(uiElementPlan, clipProperty).toString()
        val contentPropertySource = renderer.renderBoundProperty(contentControlPlan, contentProperty).toString()

        assertTrue(windowProperty, windowProperty.contains("var systemBackdrop: microsoft.ui.xaml.media.SystemBackdrop?"))
        assertEquals(2, windowProperty.projectionCallSiteCount())
        assertTrue(
            windowProperty,
            windowProperty.normalizedSource().contains(
                "val __winrtCallSiteResult: microsoft.ui.xaml.media.SystemBackdrop? = io.github.composefluent.winrt.runtime.winRTProjectionCallSiteArguments(",
            ),
        )
        assertTrue(
            windowProperty,
            windowProperty.normalizedSource().contains(
                "val __winrtCallSiteArgument2: microsoft.ui.xaml.media.SystemBackdrop? = value",
            ),
        )
        assertFalse(windowProperty.contains("WINRT_E_NULL_ABI_RETURN"))

        assertTrue(clipPropertySource, clipPropertySource.contains("var clip: microsoft.ui.xaml.media.RectangleGeometry?"))
        assertEquals(2, clipPropertySource.projectionCallSiteCount())
        assertTrue(
            clipPropertySource,
            clipPropertySource.normalizedSource().contains(
                "val __winrtCallSiteResult: microsoft.ui.xaml.media.RectangleGeometry? = io.github.composefluent.winrt.runtime.winRTProjectionCallSiteArguments(",
            ),
        )
        assertTrue(
            clipPropertySource,
            clipPropertySource.normalizedSource().contains(
                "val __winrtCallSiteArgument2: microsoft.ui.xaml.media.RectangleGeometry? = value",
            ),
        )
        assertFalse(clipPropertySource.contains("WINRT_E_NULL_ABI_RETURN"))

        assertTrue(contentPropertySource, contentPropertySource.contains("var content: kotlin.Any?"))
        assertEquals(2, contentPropertySource.projectionCallSiteCount())
        assertTrue(contentPropertySource, contentPropertySource.normalizedSource().contains("val __winrtCallSiteResult: kotlin.Any? = io.github.composefluent.winrt.runtime.winRTProjectionCallSiteArguments("))
        assertTrue(contentPropertySource, contentPropertySource.normalizedSource().contains("val __winrtCallSiteArgument2: kotlin.Any? = value"))
        assertFalse(contentPropertySource.contains("WINRT_E_NULL_ABI_RETURN"))

        val projectedInterfaceCcwFactories = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .single { file -> file.relativePath.endsWith("WinRTProjectedInterfaceCcwFactories.kt") }
            .contents
        val normalizedCcwFactories = projectedInterfaceCcwFactories.normalizedSource()
        assertTrue(
            projectedInterfaceCcwFactories,
            normalizedCcwFactories.contains("SystemBackdrop? = (value.systemBackdrop).also"),
        )
        assertTrue(
            projectedInterfaceCcwFactories,
            normalizedCcwFactories.contains(
                "@WinRTProjectionParameter(abiType = \"Microsoft.UI.Xaml.Media.SystemBackdrop\") __arg0: SystemBackdrop?",
            ),
        )
        assertFalse(
            projectedInterfaceCcwFactories,
            projectedInterfaceCcwFactories.contains(
                "returnAbiType = \"Microsoft.UI.Xaml.Media.SystemBackdrop?\"",
            ),
        )
        assertFalse(
            projectedInterfaceCcwFactories,
            projectedInterfaceCcwFactories.contains(
                "abiType = \"Microsoft.UI.Xaml.Media.SystemBackdrop?\"",
            ),
        )
    }

    @Test
    fun generator_projects_xaml_collection_properties_as_nullable_references() {
        val settersProperty = WinRTPropertyDefinition(
            name = "Setters",
            typeName = "Microsoft.UI.Xaml.SetterBaseCollection",
            getterMethodName = "get_Setters",
            getterMethodRowId = 6,
        )
        val basedOnProperty = WinRTPropertyDefinition(
            name = "BasedOn",
            typeName = "Microsoft.UI.Xaml.Style",
            getterMethodName = "get_BasedOn",
            setterMethodName = "put_BasedOn",
            getterMethodRowId = 7,
            setterMethodRowId = 8,
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "ISetterBaseCollection",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555590"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "SetterBaseCollection",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.ISetterBaseCollection",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.ISetterBaseCollection", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IStyle",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555591"),
                            properties = listOf(settersProperty, basedOnProperty),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "Style",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.IStyle",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IStyle", isDefault = true),
                            ),
                            properties = listOf(settersProperty, basedOnProperty),
                        ),
                    ),
                ),
            ),
        )

        val stylePlan = KotlinProjectionPlanner().plan(model)
            .single { it.type.qualifiedName == "Microsoft.UI.Xaml.Style" }
        val renderer = KotlinProjectionRenderer()
        val settersPropertySource = renderer.renderBoundProperty(stylePlan, settersProperty).toString()
        val basedOnPropertySource = renderer.renderBoundProperty(stylePlan, basedOnProperty).toString()

        assertEquals(
            "Microsoft.UI.Xaml.SetterBaseCollection?",
            stylePlan.instanceMemberBindings.first { it.bindingName == "SETTERS_GETTER_SLOT" }.returnBinding.typeName,
        )
        assertTrue(
            settersPropertySource,
            settersPropertySource.contains("val setters: microsoft.ui.xaml.SetterBaseCollection"),
        )
        assertTrue(settersPropertySource.contains("val setters: microsoft.ui.xaml.SetterBaseCollection?"))
        assertEquals(
            "Microsoft.UI.Xaml.Style?",
            stylePlan.instanceMemberBindings.first { it.bindingName == "BASEDON_GETTER_SLOT" }.returnBinding.typeName,
        )
        assertTrue(
            basedOnPropertySource,
            basedOnPropertySource.contains("var basedOn: microsoft.ui.xaml.Style?"),
        )
    }

    @Test
    fun generator_projects_setter_only_interface_property_with_exclusive_to_peer_getter() {
        val getterProperty = WinRTPropertyDefinition(
            name = "SystemBackdrop",
            typeName = "Microsoft.UI.Xaml.Media.SystemBackdrop",
            getterMethodName = "get_SystemBackdrop",
            getterMethodRowId = 6,
        )
        val setterProperty = WinRTPropertyDefinition(
            name = "SystemBackdrop",
            typeName = "Microsoft.UI.Xaml.Media.SystemBackdrop",
            setterMethodName = "put_SystemBackdrop",
            setterMethodRowId = 6,
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Media",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media",
                            name = "ISystemBackdrop",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555590"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media",
                            name = "SystemBackdrop",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.Media.ISystemBackdrop",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Media.ISystemBackdrop", isDefault = true),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Composition",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "IBackdropSource",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555591"),
                            properties = listOf(getterProperty),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "ICompositionSupportsSystemBackdrop",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555592"),
                            isExclusiveTo = true,
                            customAttributes = listOf(
                                WinRTCustomAttributeDefinition(
                                    typeName = "Windows.Foundation.Metadata.ExclusiveToAttribute",
                                    fixedArguments = listOf(
                                        WinRTCustomAttributeValue.TypeValue("Microsoft.UI.Composition.CompositionTarget"),
                                    ),
                                ),
                            ),
                            properties = listOf(setterProperty),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "CompositionTarget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Composition.IBackdropSource",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.IBackdropSource", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val supportsBackdrop = filesByName.getValue("ICompositionSupportsSystemBackdrop.kt").contents

        assertTrue(supportsBackdrop, supportsBackdrop.contains("public var systemBackdrop: SystemBackdrop?"))
        assertTrue(supportsBackdrop, supportsBackdrop.contains("get() = this.asWinRT<IBackdropSource>().systemBackdrop"))
        assertTrue(supportsBackdrop, supportsBackdrop.contains("set(`value`)"))
        assertTrue(supportsBackdrop, supportsBackdrop.contains("SYSTEMBACKDROP_SETTER_SLOT"))
        assertFalse(supportsBackdrop, supportsBackdrop.contains("SYSTEMBACKDROP_GETTER_SLOT"))

        val expectActualSources = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).joinToString("\n") { it.contents }
        assertTrue(expectActualSources, expectActualSources.contains("var systemBackdrop: SystemBackdrop?"))
        assertTrue(
            expectActualSources,
            expectActualSources.contains("get() = this.asWinRT<IBackdropSource>().systemBackdrop"),
        )
    }

    @Test
    fun generator_finds_property_interface_before_recursing_to_base_getter() {
        val getterProperty = WinRTPropertyDefinition(
            name = "SystemBackdrop",
            typeName = "Microsoft.UI.Xaml.Media.SystemBackdrop",
            getterMethodName = "get_SystemBackdrop",
            getterMethodRowId = 6,
        )
        val setterProperty = WinRTPropertyDefinition(
            name = "SystemBackdrop",
            typeName = "Microsoft.UI.Xaml.Media.SystemBackdrop",
            setterMethodName = "put_SystemBackdrop",
            setterMethodRowId = 6,
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Media",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media",
                            name = "ISystemBackdrop",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555593"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media",
                            name = "SystemBackdrop",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.Media.ISystemBackdrop",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Media.ISystemBackdrop", isDefault = true),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Composition",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "IBackdropSource",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555594"),
                            properties = listOf(getterProperty),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "IBackdropForwarder",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555595"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.IBackdropSource"),
                            ),
                            properties = listOf(setterProperty),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "ICompositionSupportsSystemBackdrop",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555596"),
                            isExclusiveTo = true,
                            customAttributes = listOf(
                                WinRTCustomAttributeDefinition(
                                    typeName = "Windows.Foundation.Metadata.ExclusiveToAttribute",
                                    fixedArguments = listOf(
                                        WinRTCustomAttributeValue.TypeValue("Microsoft.UI.Composition.CompositionTarget"),
                                    ),
                                ),
                            ),
                            properties = listOf(setterProperty),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "CompositionTarget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Composition.IBackdropForwarder",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.IBackdropForwarder", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val sources = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val supportsBackdrop = sources.getValue("ICompositionSupportsSystemBackdrop.kt").contents
        val forwarder = sources.getValue("IBackdropForwarder.kt").contents

        assertTrue(
            supportsBackdrop,
            supportsBackdrop.contains("get() = this.asWinRT<IBackdropForwarder>().systemBackdrop"),
        )
        assertTrue(
            forwarder,
            forwarder.contains("get() = this.asWinRT<IBackdropSource>().systemBackdrop"),
        )
        val nativeProjection = forwarder.substringAfter("private class NativeProjection")
        assertEquals(
            nativeProjection,
            1,
            Regex("override (?:val|var) systemBackdrop:").findAll(nativeProjection).count(),
        )
    }

    @Test
    fun generator_projects_setter_only_exclusive_interface_reached_from_overridable_signature() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IXamlRoot",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-5555555555a0"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "XamlRoot",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.IXamlRoot",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IXamlRoot", isDefault = true),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Media",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media",
                            name = "ISystemBackdrop",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-5555555555a1"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media",
                            name = "ISystemBackdropOverrides",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-5555555555a2"),
                            isExclusiveTo = true,
                            customAttributes = listOf(
                                WinRTCustomAttributeDefinition(
                                    typeName = "Windows.Foundation.Metadata.ExclusiveToAttribute",
                                    fixedArguments = listOf(
                                        WinRTCustomAttributeValue.TypeValue("Microsoft.UI.Xaml.Media.SystemBackdrop"),
                                    ),
                                ),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "OnTargetConnected",
                                    returnTypeName = "Unit",
                                    methodRowId = 6,
                                    parameters = listOf(
                                        WinRTParameterDefinition("connectedTarget", "Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop"),
                                        WinRTParameterDefinition("xamlRoot", "Microsoft.UI.Xaml.XamlRoot"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media",
                            name = "SystemBackdrop",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.Media.ISystemBackdrop",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Media.ISystemBackdrop", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Media.ISystemBackdropOverrides", isOverridable = true),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Composition",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "IBackdropSource",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-5555555555a3"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "SystemBackdrop",
                                    typeName = "Microsoft.UI.Xaml.Media.SystemBackdrop",
                                    getterMethodName = "get_SystemBackdrop",
                                    getterMethodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "ICompositionSupportsSystemBackdrop",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-5555555555a4"),
                            isExclusiveTo = true,
                            customAttributes = listOf(
                                WinRTCustomAttributeDefinition(
                                    typeName = "Windows.Foundation.Metadata.ExclusiveToAttribute",
                                    fixedArguments = listOf(
                                        WinRTCustomAttributeValue.TypeValue("Microsoft.UI.Composition.CompositionTarget"),
                                    ),
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "SystemBackdrop",
                                    typeName = "Microsoft.UI.Xaml.Media.SystemBackdrop",
                                    setterMethodName = "put_SystemBackdrop",
                                    setterMethodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "CompositionTarget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Composition.IBackdropSource",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.IBackdropSource", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop"),
                            ),
                        ),
                    ),
                ),
            ),
        ).filterProjectionSurface(types = setOf("Microsoft.UI.Xaml.Media.SystemBackdrop"))

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val supportsBackdrop = filesByName.getValue("ICompositionSupportsSystemBackdrop.kt").contents

        assertTrue(supportsBackdrop, supportsBackdrop.contains("public var systemBackdrop: SystemBackdrop?"))
        assertTrue(supportsBackdrop, supportsBackdrop.contains("get() = this.asWinRT<IBackdropSource>().systemBackdrop"))
        assertTrue(supportsBackdrop, supportsBackdrop.contains("set(`value`)"))
    }

    @Test
    fun generator_projects_winappsdk_composition_members_that_reference_windows_composition_abi_types() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.UI.Composition",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.UI.Composition",
                            name = "ICompositionBrush",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-5555555555b0"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.UI.Composition",
                            name = "CompositionBrush",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Windows.UI.Composition.ICompositionBrush",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.UI.Composition.ICompositionBrush", isDefault = true),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Composition",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "ICompositionBrush",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-5555555555b1"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "CompositionBrush",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Composition.ICompositionBrush",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.ICompositionBrush", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "ICompositionSupportsSystemBackdrop",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-5555555555b2"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "SystemBackdrop",
                                    typeName = "Windows.UI.Composition.CompositionBrush",
                                    getterMethodName = "get_SystemBackdrop",
                                    getterMethodRowId = 6,
                                    setterMethodName = "put_SystemBackdrop",
                                    setterMethodRowId = 7,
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
        val supportsBackdrop = filesByName.getValue("ICompositionSupportsSystemBackdrop.kt").contents

        assertTrue(supportsBackdrop, supportsBackdrop.contains("import windows.ui.composition.CompositionBrush"))
        assertTrue(supportsBackdrop, supportsBackdrop.contains("public var systemBackdrop: CompositionBrush?"))
        assertTrue(supportsBackdrop, supportsBackdrop.contains("SYSTEMBACKDROP_GETTER_SLOT"))
        assertTrue(supportsBackdrop, supportsBackdrop.contains("SYSTEMBACKDROP_SETTER_SLOT"))
        assertEquals(2, supportsBackdrop.projectionCallSiteCount())
        assertFalse(supportsBackdrop, supportsBackdrop.contains("returnAbiType ="))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(supportsBackdrop, supportsBackdrop.contains("Microsoft.UI.Composition.CompositionBrush"))
    }

    @Test
    fun generator_splits_grouped_projection_files_when_imported_type_simple_names_collide() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.UI.Composition",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.UI.Composition",
                            name = "IVisual",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-5555555555c0"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.UI.Composition",
                            name = "Visual",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Windows.UI.Composition.IVisual",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.UI.Composition.IVisual", isDefault = true),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Composition",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "IVisual",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-5555555555c1"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Composition",
                            name = "Visual",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Composition.IVisual",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.IVisual", isDefault = true),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Content",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Content",
                            name = "IContentIslandStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-5555555555c2"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Create",
                                    returnTypeName = "Microsoft.UI.Content.ContentIsland",
                                    parameters = listOf(
                                        WinRTParameterDefinition("root", "Microsoft.UI.Composition.Visual"),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Content",
                            name = "IContentIslandStatics2",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-5555555555c3"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateForSystemVisual",
                                    returnTypeName = "Microsoft.UI.Content.ContentIsland",
                                    parameters = listOf(
                                        WinRTParameterDefinition("root", "Windows.UI.Composition.Visual"),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Content",
                            name = "IContentIsland",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-5555555555c4"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Content",
                            name = "ContentIsland",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Content.IContentIsland",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Content.IContentIsland", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contentFiles = KotlinProjectionGenerator()
            .generate(model)
            .filter { it.packageName == "microsoft.ui.content" }

        assertTrue(contentFiles.size > 1)
        contentFiles.forEach { file ->
            assertFalse(
                file.contents,
                file.contents.contains("import microsoft.ui.composition.Visual\n") &&
                    file.contents.contains("import windows.ui.composition.Visual\n"),
            )
        }
    }

    @Test
    fun generator_keeps_interface_proxy_custom_struct_getters_on_inline_abi_readback() {
        val interfaceType = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555572"),
            properties = listOf(
                WinRTPropertyDefinition(
                    name = "Created",
                    typeName = "Windows.Foundation.DateTime",
                    getterMethodName = "get_Created",
                    getterMethodRowId = 6,
                ),
            ),
        )

        val callSiteSupport = KotlinModulePlatformAbiCallSupport(
            className = ClassName("sample.foundation", "TestPlatformAbi"),
            enabledCalls = emptySet(),
        )
        val property = KotlinProjectionRenderer(modulePlatformAbiCalls = callSiteSupport).renderInterfaceProxyProperty(
            slotInterfaceType = interfaceType,
            property = interfaceType.properties.single(),
            typesByQualifiedName = mapOf(interfaceType.qualifiedName to interfaceType),
        ).toString()
        val supportContents = callSiteSupport
            .renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
            .single()
            .contents

        assertEquals(1, property.projectionCallSiteCount())
        assertTrue(property, property.normalizedSource().contains("returnAbiType = \"Windows.Foundation.DateTime\""))
        assertTrue(property, property.normalizedSource().contains("val __winrtCallSiteResult: kotlin.time.Instant = io.github.composefluent.winrt.runtime.winRTProjectionCallSiteArguments("))
        assertTrue(supportContents, supportContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertTrue(supportContents, supportContents.contains("size = 8"))
        assertTrue(supportContents, supportContents.contains("WinRTSystemProjectionMarshalers.dateTimeFromAbiValue"))
        assertFalse(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.DISPOSE_ABI"))
        assertFalse(property, property.contains("WinRTProjectionIntrinsic.getStruct"))
        assertFalse(property, property.contains("Instant.Metadata"))
    }

    @Test
    fun generator_keeps_interface_proxy_custom_object_getters_on_inline_abi_readback() {
        val interfaceType = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555573"),
            properties = listOf(
                WinRTPropertyDefinition(
                    name = "Command",
                    typeName = "Microsoft.UI.Xaml.Input.ICommand",
                    getterMethodName = "get_Command",
                    getterMethodRowId = 6,
                ),
            ),
        )

        val callSiteSupport = KotlinModulePlatformAbiCallSupport(
            className = ClassName("sample.foundation", "TestPlatformAbi"),
            enabledCalls = emptySet(),
        )
        val property = KotlinProjectionRenderer(modulePlatformAbiCalls = callSiteSupport).renderInterfaceProxyProperty(
            slotInterfaceType = interfaceType,
            property = interfaceType.properties.single(),
            typesByQualifiedName = mapOf(interfaceType.qualifiedName to interfaceType),
        ).toString()
        val supportContents = callSiteSupport
            .renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
            .single()
            .contents

        assertEquals(1, property.projectionCallSiteCount())
        assertTrue(
            property,
            property.normalizedSource().contains("returnAbiType = \"Microsoft.UI.Xaml.Input.ICommand\""),
        )
        assertTrue(property, property.normalizedSource().contains("val __winrtCallSiteResult: microsoft.ui.xaml.input.ICommand = io.github.composefluent.winrt.runtime.winRTProjectionCallSiteArguments("))
        assertTrue(supportContents, supportContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertTrue(supportContents, supportContents.contains("WinRTSystemProjectionMarshalers.objectFromOwnedAbi"))
        assertFalse(property, property.contains("WinRTInstanceProjectionInterop.getProjectedInterface"))
        assertFalse(property, property.contains("WinRTCommand.Metadata"))
    }

    @Test
    fun generator_applies_reference_collection_async_and_custom_type_mappings() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "IUriRuntimeClass",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("9E365E57-48B2-4160-956F-C7385120BBFC"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "Uri",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Windows.Foundation.IUriRuntimeClass",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.IUriRuntimeClass",
                                    isDefault = true,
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
                            name = "IWidgetCollection",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("12345678-2222-3333-4444-555555555555"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IIterable<String>",
                                ),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "asReadOnly",
                                    returnTypeName = "Windows.Foundation.Collections.IVectorView<String>",
                                ),
                                WinRTMethodDefinition(
                                    name = "asMap",
                                    returnTypeName = "Windows.Foundation.Collections.IMap<String, Int>",
                                ),
                                WinRTMethodDefinition(
                                    name = "refreshAsync",
                                    returnTypeName = "Windows.Foundation.IAsyncAction",
                                ),
                                WinRTMethodDefinition(
                                    name = "fetchAsync",
                                    returnTypeName = "Windows.Foundation.IAsyncOperation<String>",
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "SourceUri",
                                    typeName = "Windows.Foundation.Uri",
                                    getterMethodName = "get_SourceUri",
                                ),
                                WinRTPropertyDefinition(
                                    name = "Selection",
                                    typeName = "Windows.Foundation.IReference<Int>",
                                    getterMethodName = "get_Selection",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val file = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("IWidgetCollection.kt") }

        assertFalse(file.contents, file.contents.contains("import java.net.URI"))
        assertFalse(file.contents, file.contents.contains("import java.util.NoSuchElementException"))
        assertTrue(file.contents, file.contents.contains("import windows.foundation.Uri"))
        assertTrue(file.contents, file.contents.contains("import io.github.composefluent.winrt.runtime.WinRTAsyncActionReference"))
        assertTrue(file.contents, file.contents.contains("import io.github.composefluent.winrt.runtime.WinRTAsyncOperationReference"))
        assertTrue(file.contents, file.contents.contains("public interface IWidgetCollection : Iterable<String>"))
        assertTrue(file.contents, file.contents.contains("fun asReadOnly(): List<String>"))
        assertTrue(file.contents, file.contents.contains("fun asMap(): MutableMap<String, Int>"))
        assertTrue(file.contents, file.contents.contains("fun refreshAsync(): WinRTAsyncActionReference"))
        assertTrue(file.contents, file.contents.contains("fun fetchAsync(): WinRTAsyncOperationReference<String>"))
        assertTrue(file.contents, file.contents.contains("val sourceUri: Uri"))
        assertTrue(file.contents, file.contents.contains("val selection: Int?"))
    }

    @Test
    fun generator_hands_custom_mapped_member_call_modes_to_companions_without_source_plan_table() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IIterable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            genericParameterCount = 1,
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val iterableContents = filesByName.getValue("IIterable.kt").contents

        if (iterableContents.contains("CUSTOM_MAPPED_MEMBER_PLANS")) {
            assertTrue(iterableContents, iterableContents.contains("val CUSTOM_MAPPED_MEMBER_PLANS: List<String>"))
            assertTrue(iterableContents, iterableContents.contains("const val CUSTOM_MAPPED_MEMBER_CALL_MODE: String = \"static-abi\""))
            assertTrue(iterableContents, iterableContents.contains("const val CUSTOM_MAPPED_MEMBER_EXPLICIT: Boolean = true"))
            assertTrue(iterableContents, iterableContents.contains("const val CUSTOM_MAPPED_MEMBER_PRIVATE: Boolean = false"))
        }
        assertFalse(filesByName.containsKey("WinRTTypeShapeWriterPlan.kt"))
    }

    @Test
    fun generator_emits_kmp_metadata_structs_instead_of_dotnet_value_type_aliases() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "TimeSpan",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("Duration", "Int64")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "Point",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("X", "Float"),
                                WinRTFieldDefinition("Y", "Float"),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Windows.Foundation.Numerics",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Numerics",
                            name = "Vector3",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("X", "Float"),
                                WinRTFieldDefinition("Y", "Float"),
                                WinRTFieldDefinition("Z", "Float"),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Windows.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.UI",
                            name = "Color",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("A", "Byte"),
                                WinRTFieldDefinition("R", "Byte"),
                                WinRTFieldDefinition("G", "Byte"),
                                WinRTFieldDefinition("B", "Byte"),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "CornerRadius",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("TopLeft", "Double")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "Duration",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("TimeSpan", "Windows.Foundation.TimeSpan")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "GridLength",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("Value", "Double")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "Thickness",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("Left", "Double")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "CornerRadiusHelper",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IXamlServiceProvider",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555551"),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Controls.Primitives",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Controls.Primitives",
                            name = "GeneratorPosition",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("Index", "Int")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Controls.Primitives",
                            name = "GeneratorPositionHelper",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Media",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media",
                            name = "Matrix",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("M11", "Double"),
                                WinRTFieldDefinition("M12", "Double"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media",
                            name = "MatrixHelper",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Media.Animation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media.Animation",
                            name = "KeyTime",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("TimeSpan", "Windows.Foundation.TimeSpan")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media.Animation",
                            name = "RepeatBehavior",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("Count", "Double")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media.Animation",
                            name = "KeyTimeHelper",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Media.Media3D",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media.Media3D",
                            name = "Matrix3D",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("M11", "Double")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Media.Media3D",
                            name = "Matrix3DHelper",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }

        assertTrue(filesByName.getValue("Point.kt").contents.contains("package windows.foundation"))
        assertTrue(filesByName.getValue("Vector3.kt").contents.contains("package windows.foundation.numerics"))
        assertTrue(filesByName.getValue("Color.kt").contents.contains("public class Color("))
        assertTrue(filesByName.getValue("CornerRadius.kt").contents.contains("public class CornerRadius("))
        val durationContents = filesByName.getValue("Duration.kt").contents
        assertTrue(durationContents.contains("public class Duration("))
        assertTrue(durationContents, durationContents.contains("NativeStructField(\"timeSpan\", 0, 8)"))
        assertTrue(durationContents, durationContents.contains("WinRTSystemProjectionMarshalers.timeSpanFromAbi("))
        assertTrue(durationContents, durationContents.contains("WinRTSystemProjectionMarshalers.copyTimeSpanTo(value.timeSpan"))
        assertFalse(durationContents, durationContents.contains("kotlin.time.Duration.Metadata"))
        assertTrue(filesByName.getValue("GridLength.kt").contents.contains("public class GridLength("))
        assertTrue(filesByName.getValue("Thickness.kt").contents.contains("public class Thickness("))
        assertTrue(filesByName.getValue("GeneratorPosition.kt").contents.contains("public class GeneratorPosition("))
        assertTrue(filesByName.getValue("Matrix.kt").contents.contains("public class Matrix("))
        assertTrue(filesByName.getValue("KeyTime.kt").contents.contains("public class KeyTime("))
        assertTrue(filesByName.getValue("RepeatBehavior.kt").contents.contains("public class RepeatBehavior("))
        assertTrue(filesByName.getValue("Matrix3D.kt").contents.contains("public class Matrix3D("))
        assertFalse(filesByName.containsKey("CornerRadiusHelper.kt"))
        assertFalse(filesByName.containsKey("GeneratorPositionHelper.kt"))
        assertFalse(filesByName.containsKey("MatrixHelper.kt"))
        assertFalse(filesByName.containsKey("KeyTimeHelper.kt"))
        assertFalse(filesByName.containsKey("Matrix3DHelper.kt"))
        assertFalse(filesByName.containsKey("IXamlServiceProvider.kt"))
        assertEquals(null, mappedTypeByAbiName("Windows.Foundation.Point"))
        assertEquals(null, mappedTypeByAbiName("Windows.Foundation.Numerics.Vector3"))
        assertEquals(null, mappedTypeByAbiName("Windows.UI.Color"))
        assertEquals(null, mappedTypeByAbiName("Microsoft.UI.Xaml.CornerRadius"))
        assertEquals(null, mappedTypeByAbiName("Microsoft.UI.Xaml.Duration"))
        assertEquals(null, mappedTypeByAbiName("Microsoft.UI.Xaml.GridLength"))
        assertEquals(null, mappedTypeByAbiName("Microsoft.UI.Xaml.Thickness"))
        assertEquals(null, mappedTypeByAbiName("Microsoft.UI.Xaml.Controls.Primitives.GeneratorPosition"))
        assertEquals(null, mappedTypeByAbiName("Microsoft.UI.Xaml.Media.Matrix"))
        assertEquals(null, mappedTypeByAbiName("Microsoft.UI.Xaml.Media.Animation.KeyTime"))
        assertEquals(null, mappedTypeByAbiName("Microsoft.UI.Xaml.Media.Animation.RepeatBehavior"))
        assertEquals(null, mappedTypeByAbiName("Microsoft.UI.Xaml.Media.Media3D.Matrix3D"))
        assertEquals("IXamlServiceProvider", mappedTypeByAbiName("Microsoft.UI.Xaml.IXamlServiceProvider")?.descriptionName)
    }

    @Test
    fun generator_skips_reference_mapped_declarations_without_kotlin_support_surfaces() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "IReference",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555552"),
                            genericParameterCount = 1,
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Value",
                                    typeName = "T0",
                                    getterMethodName = "get_Value",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "IPropertyValue",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555553"),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IVector",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555554"),
                            genericParameterCount = 1,
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }

        assertFalse(filesByName.containsKey("IReference.kt"))
        assertFalse(filesByName.containsKey("IPropertyValue.kt"))
        assertTrue(filesByName.getValue("IVector.kt").contents.contains("public interface IVector<T0>"))
    }

    @Test
    fun generator_skips_runtime_owned_xaml_delegate_mapped_declarations() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Data",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Data",
                            name = "PropertyChangedEventArgs",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Data",
                            name = "PropertyChangedEventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("e3de52f6-1e32-5da6-bb2d-b5b6096c962d"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "System.Void",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "System.Object"),
                                        WinRTParameterDefinition("e", "Microsoft.UI.Xaml.Data.PropertyChangedEventArgs"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Data",
                            name = "INotifyPropertyChanged",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("90b17601-b065-586e-83d9-9adc3a695284"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "add_PropertyChanged",
                                    returnTypeName = "Windows.Foundation.EventRegistrationToken",
                                    parameters = listOf(
                                        WinRTParameterDefinition("handler", "Microsoft.UI.Xaml.Data.PropertyChangedEventHandler"),
                                    ),
                                    isSpecialName = true,
                                    methodRowId = 6,
                                ),
                                WinRTMethodDefinition(
                                    name = "remove_PropertyChanged",
                                    returnTypeName = "System.Void",
                                    parameters = listOf(
                                        WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken"),
                                    ),
                                    isSpecialName = true,
                                    methodRowId = 7,
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "PropertyChanged",
                                    delegateTypeName = "Microsoft.UI.Xaml.Data.PropertyChangedEventHandler",
                                    addMethodName = "add_PropertyChanged",
                                    removeMethodName = "remove_PropertyChanged",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Xaml",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.Data.INotifyPropertyChanged",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Data.INotifyPropertyChanged", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        ).generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val eventProjectionHelpers = filesByName
            .filterKeys { it.startsWith("WinRTEventProjectionHelper_") || it.startsWith("_EventSource_") }
            .values
            .joinToString("\n") { it.contents }

        assertFalse(filesByName.containsKey("PropertyChangedEventHandler.kt"))
        assertTrue(eventProjectionHelpers, eventProjectionHelpers.contains("WinRTEventHandlerBinding<PropertyChangedEventArgs?>"))
        assertTrue(eventProjectionHelpers, eventProjectionHelpers.contains("private val EVENT_HANDLER_IID_"))
        assertTrue(eventProjectionHelpers, eventProjectionHelpers.contains("Guid(\"E3DE52F6-1E32-5DA6-BB2D-B5B6096C962D\")"))
        assertFalse(eventProjectionHelpers, eventProjectionHelpers.contains("_EventSource_"))
    }

    @Test
    fun generator_skips_runtime_owned_windows_foundation_event_handler_declaration() {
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
                                    returnTypeName = "System.Void",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "System.Object"),
                                        WinRTParameterDefinition("args", "T0"),
                                    ),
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
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555553"),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Changed",
                                    delegateTypeName = "Windows.Foundation.EventHandler<Int>",
                                    addMethodName = "add_Changed",
                                    removeMethodName = "remove_Changed",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("IWidget.kt").contents

        assertFalse(filesByName.containsKey("EventHandler.kt"))
        assertTrue(widgetContents, widgetContents.contains("import windows.foundation.EventHandler"))
        assertTrue(widgetContents, widgetContents.contains("fun addChanged(handler: EventHandler<Int>?): EventRegistrationToken"))
    }

    @Test
    fun generator_skips_runtime_owned_windows_foundation_typed_event_handler_declaration() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "TypedEventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("9de1c535-6ae1-11e0-84e1-18a905bcc53f"),
                            genericParameterCount = 2,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "System.Void",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "T0"),
                                        WinRTParameterDefinition("args", "T1"),
                                    ),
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
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555553"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "add_Changed",
                                    returnTypeName = "Windows.Foundation.EventRegistrationToken",
                                    parameters = listOf(
                                        WinRTParameterDefinition("handler", "Windows.Foundation.TypedEventHandler<Sample.Foundation.IWidget, System.Object>"),
                                    ),
                                    isSpecialName = true,
                                    methodRowId = 6,
                                ),
                                WinRTMethodDefinition(
                                    name = "remove_Changed",
                                    returnTypeName = "System.Void",
                                    parameters = listOf(
                                        WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken"),
                                    ),
                                    isSpecialName = true,
                                    methodRowId = 7,
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Changed",
                                    delegateTypeName = "Windows.Foundation.TypedEventHandler<Sample.Foundation.IWidget, System.Object>",
                                    addMethodName = "add_Changed",
                                    removeMethodName = "remove_Changed",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        ).generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("IWidget.kt").contents
        val eventProjectionHelpers = filesByName
            .filterKeys { it.startsWith("WinRTEventProjectionHelper_") || it.startsWith("_EventSource_") }
            .values
            .joinToString("\n") { it.contents }

        assertFalse(filesByName.containsKey("TypedEventHandler.kt"))
        assertTrue(widgetContents, widgetContents.contains("import windows.foundation.TypedEventHandler"))
        assertTrue(widgetContents, widgetContents.contains("fun addChanged(handler: TypedEventHandler<IWidget?, Any?>?): EventRegistrationToken"))
        assertTrue(eventProjectionHelpers, eventProjectionHelpers.contains("internal class _EventSource_"))
    }

    @Test
    fun generator_preserves_null_expander_event_arguments() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "TypedEventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("9de1c535-6ae1-11e0-84e1-18a905bcc53f"),
                            genericParameterCount = 2,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "System.Void",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "T0"),
                                        WinRTParameterDefinition("args", "T1"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Controls",
                    types = listOf(
                        WinRTTypeDefinition(namespace = "Microsoft.UI.Xaml.Controls", name = "ExpanderExpandingEventArgs", kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.Controls.IExpanderExpandingEventArgs"),
                        WinRTTypeDefinition(namespace = "Microsoft.UI.Xaml.Controls", name = "IExpanderExpandingEventArgs", kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555554")),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Controls",
                            name = "IExpander",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555553"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "add_Expanding",
                                    returnTypeName = "Windows.Foundation.EventRegistrationToken",
                                    parameters = listOf(
                                        WinRTParameterDefinition("handler", "Windows.Foundation.TypedEventHandler<Microsoft.UI.Xaml.Controls.IExpander, Microsoft.UI.Xaml.Controls.ExpanderExpandingEventArgs>"),
                                    ),
                                    isSpecialName = true,
                                    methodRowId = 6,
                                ),
                                WinRTMethodDefinition(
                                    name = "remove_Expanding",
                                    returnTypeName = "System.Void",
                                    parameters = listOf(
                                        WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken"),
                                    ),
                                    isSpecialName = true,
                                    methodRowId = 7,
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Expanding",
                                    delegateTypeName = "Windows.Foundation.TypedEventHandler<Microsoft.UI.Xaml.Controls.IExpander, Microsoft.UI.Xaml.Controls.ExpanderExpandingEventArgs>",
                                    addMethodName = "add_Expanding",
                                    removeMethodName = "remove_Expanding",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        ).generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("IExpander.kt").contents
        val eventProjectionHelpers = filesByName
            .filterKeys { it.startsWith("WinRTEventProjectionHelper_") || it.startsWith("_EventSource_") }
            .values
            .joinToString("\n") { it.contents }

        // Expander.cpp sends nullptr; CsWinRT Marshaler<T>.FromAbi preserves it.
        val expander = model.namespaces.last().types.single { it.name == "IExpander" }.normalized()
        val event = expander.events.single()
        assertEquals(event.delegateTypeName, io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers(model).eventInvokeDescriptor(expander, event).delegateTypeName)
        assertEquals(expander, expander.normalized())
        assertFalse(event.delegateType.typeName.contains('?'))
        assertTrue(eventProjectionHelpers, eventProjectionHelpers.contains("TypedEventHandler<IExpander?, ExpanderExpandingEventArgs?>"))
        val normalizedHelpers = eventProjectionHelpers.normalizedSource()
        assertTrue(eventProjectionHelpers, normalizedHelpers.contains(
            "@WinRTProjectionParameter(abiType = \"microsoft.ui.xaml.controls.ExpanderExpandingEventArgs?\") args: ExpanderExpandingEventArgs?",
        ))
        assertTrue(eventProjectionHelpers, normalizedHelpers.contains("handler.invoke(sender, args)"))
        assertTrue(widgetContents, widgetContents.contains("import windows.foundation.TypedEventHandler"))
        assertTrue(widgetContents, widgetContents.replace(Regex("\\s+"), " ").contains("fun addExpanding(handler: TypedEventHandler<IExpander?, ExpanderExpandingEventArgs?>?): EventRegistrationToken"))
        assertTrue(eventProjectionHelpers, eventProjectionHelpers.contains("internal class _EventSource_"))
    }
}
