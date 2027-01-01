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
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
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
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                availability = interfaceAvailability,
                customAttributes = interfaceAttributes,
                methods = listOf(getName),
                properties = listOf(count),
            ),
            sampleInterface("IWidgetStatics", "22222222-3333-4444-5555-666666666666").copy(
                availability = interfaceAvailability,
                customAttributes = interfaceAttributes,
                methods = listOf(create),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IWidget",
                        isDefault = true,
                    ),
                ),
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
                methods = listOf(getName, create),
                properties = listOf(count),
            ),
        )

        val contents = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath == "sample/foundation/Widget.kt" }
            .contents

        contents.assertContainsAll(
            "@WinRTSupportedOSPlatform(\"Windows10.0.22621.0\")\n  override fun getName(): String",
            "@WinRTSupportedOSPlatform(\"Windows10.0.22621.0\")\n  override val count: Int",
            "@WinRTSupportedOSPlatform(\"Windows10.0.22621.0\")\n    public fun createWidget(): Widget",
        )
    }

    @Test
    fun generator_suppresses_hresult_throw_for_declaring_interface_noexception_members() {
        val noThrowMethod = WinRTMethodDefinition("tryRefresh", "Boolean", isNoException = true)
        val noThrowProperty = WinRTPropertyDefinition("Status", "Int",
            getterMethodName = "get_Status",
            setterMethodName = "put_Status",
            isNoException = true,
        )
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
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
        val model = modelIn("Sample.Foundation",
            contract,
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("22222222-3333-4444-5555-666666666666"),
                methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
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
        )

        val generated = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
        val contents = generated
            .single { it.relativePath == "sample/foundation/Widget.kt" }
            .contents
        val interfaceContents = generated
            .single { it.relativePath == "sample/foundation/IWidget.kt" }
            .contents
        assertTrue(interfaceContents.contains("WinRTProjectionIntrinsic.getNoExceptionBoolean("))
        contents.assertContainsAll("WinRTProjectionIntrinsic.getNoExceptionBoolean(")
        contents.assertExcludesAll("_iWidgetProjection")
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
        val left = modelOf(
            namespaceOf("Sample.UI",
                WinRTTypeDefinition("Sample.UI", "WidgetView", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Foundation.IWidget",
                    activation = WinRTActivationShape(
                        isActivatable = true,
                        staticInterfaceNames = listOf("Sample.UI.IWidgetViewStatics"),
                    ),
                    methods = listOf(
                        WinRTMethodDefinition(name = "create", returnTypeName = "WidgetView", isStatic = true),
                    ),
                ),
                WinRTTypeDefinition("Sample.UI", "IWidgetViewStatics", WinRTTypeKind.Interface,
                    iid = Guid("22222222-3333-4444-5555-666666666666"),
                ),
            ),
            namespaceOf("Sample.Foundation", sampleWidgetInterface()),
        )
        val right = modelOf(
            namespaceOf("Sample.Foundation", sampleWidgetInterface()),
            namespaceOf("Sample.UI",
                WinRTTypeDefinition("Sample.UI", "WidgetView", WinRTTypeKind.RuntimeClass,
                    activation = WinRTActivationShape(
                        staticInterfaceNames = listOf("Sample.UI.IWidgetViewStatics"),
                        isActivatable = true,
                    ),
                    defaultInterfaceName = "Sample.Foundation.IWidget",
                    methods = listOf(
                        WinRTMethodDefinition(name = "create", returnTypeName = "WidgetView", isStatic = true),
                    ),
                ),
                WinRTTypeDefinition("Sample.UI", "IWidgetViewStatics", WinRTTypeKind.Interface,
                    iid = Guid("22222222-3333-4444-5555-666666666666"),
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
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                properties = listOf(
                    WinRTPropertyDefinition(name = "Title", typeName = "String", getterMethodName = "get_Title", setterMethodName = "set_Title"),
                ),
                events = listOf(eventWithAccessors("Updated", "Sample.Foundation.WidgetHandler", 20, 21)),
            ),
            sampleInterface("IWidgetExtra", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
            sampleInterface("IWidgetFactory", "dddddddd-bbbb-cccc-dddd-eeeeeeeeeeee").copy(
                methods = listOf(
                    WinRTMethodDefinition("CreateInstance", "Sample.Foundation.Widget",
                        methodRowId = 40,
                        parameters = listOf(
                            WinRTParameterDefinition("baseInterface", "Object"),
                            WinRTParameterDefinition("innerInterface", "Object"),
                        ),
                    ),
                ),
            ),
            sampleInterface("IWidgetStatics", "cccccccc-bbbb-cccc-dddd-eeeeeeeeeeee").copy(
                properties = listOf(
                    WinRTPropertyDefinition(name = "MaxCount", typeName = "Int", getterMethodName = "get_MaxCount", getterMethodRowId = 30),
                ),
                events = listOf(eventWithAccessors("Reset", "Sample.Foundation.WidgetHandler", 31, 32)),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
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
                    eventWithAccessors("Updated", "Sample.Foundation.WidgetHandler", 20, 21),
                    eventWithAccessors("Reset", "Sample.Foundation.WidgetHandler", 31, 32, isStatic = true),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(WinRTParameterDefinition("value", "String")),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents

        widgetContents.assertContainsAll(
            "public open class Widget", ", IWidget,", "IWidgetExtra", "WinRTObjectBase<IInspectableReference>",
            "@Volatile\n  private var _iWidgetExtraCache: IUnknownReference? = null",
            "get() = _iWidgetExtraCache ?: _iWidgetExtraMake()",
            "publishGeneratedWinRTObjectReference(", "{ _iWidgetExtraCache },", "_iWidgetExtraCache = value",
        )
        widgetContents.assertExcludesAll(
            "val _inner: IInspectableReference", "override fun resolveInterfaceForMarshaling",
            "WinRTObjectReferenceCache",
            "private val _iWidgetExtra: IUnknownReference by lazy",
            "TITLE_GETTER_SLOT_OWNER_INTERFACE", "TITLE_GETTER_SLOT_OWNER_CACHE",
        )
        assertTrue(
            widgetContents.contains("const val TITLE_GETTER_SLOT: Int =") ||
                widgetContents.contains("val TITLE_GETTER_SLOT: Int ="),
        )
        widgetContents.assertContainsAll(
            "var title: String", "val maxCount: Int",
            "fun addUpdated(handler: WidgetHandler?): EventRegistrationToken",
            "updated.add(handler)",
        )
        assertTrue(widgetContents.contains("updated.remove(token)") || widgetContents.contains("removeUpdated(token)"))
        widgetContents.assertContainsAll(
            "fun addReset(handler: WidgetHandler?): EventRegistrationToken",
            "public val reset: WinRTEvent<WidgetHandler>",
            "public fun removeReset(token: EventRegistrationToken)",
            "_factoryInterfaceCache ?: _factoryInterfaceMake()",
            "Projections.registerDefaultInterfaceType(Widget::class, IWidget::class, DEFAULT_INTERFACE_IID)",
        )
        widgetContents.assertExcludesAll("fun addUpdated(handler: WidgetHandler?): EventRegistrationToken {\n        return __handlerHandle.createReference().use")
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
        anchor.assertContainsAll(
            "internal fun $helper(",
            "private fun Projections.registerGeneratedRuntimeClass(",
            "registerDefaultInterfaceType(type, defaultInterface, handle.interfaceId)",
        )
        val reference = supportedFiles(true)
        val referenceAnchor = reference.getValue("WinRTProjectionSupportAnchor_sample_jar.kt")
        referenceAnchor.assertContainsAll("internal fun $helper(")
        referenceAnchor.assertExcludesAll("registerCustomAbiTypeMapping(")
        assertFalse(reference.getValue("Widget.kt").contains(helper))
    }

    @Test
    fun generator_registers_generic_default_interface_by_name_and_signature_without_kclass_literal() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IBox", WinRTTypeKind.Interface,
                iid = Guid("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"),
                genericParameterCount = 1,
                genericParameters = listOf(WinRTGenericParameterDefinition("T", 0)),
            ),
            WinRTTypeDefinition("Sample.Foundation", "StringBox", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IBox<String>",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IBox<String>", isDefault = true),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .first { it.relativePath.endsWith("StringBox.kt") }
            .contents

        contents.assertContainsAll(
            "public const val DEFAULT_INTERFACE: String = \"Sample.Foundation.IBox<String>\"",
            "Projections.registerDefaultInterfaceTypeName(TYPE_NAME, DEFAULT_INTERFACE",
            "WinRTTypeSignature.parameterizedInterface(", "IBox.Metadata.IID", "WinRTTypeSignature.string()",
        )
        contents.assertExcludesAll("IBox<String>::class")
    }

    @Test
    fun generator_emits_runtime_member_binding_descriptors_from_default_and_extra_interfaces() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IWidgetBase", "11111111-1111-1111-1111-111111111111").copy(
                properties = listOf(
                    WinRTPropertyDefinition(name = "Name", typeName = "String", getterMethodName = "get_Name", getterMethodRowId = 10),
                ),
            ),
            sampleWidgetInterface("22222222-2222-2222-2222-222222222222").copy(
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetBase"),
                ),
            ),
            sampleInterface("IWidgetExtra", "33333333-3333-3333-3333-333333333333").copy(
                methods = listOf(WinRTMethodDefinition(name = "refresh", returnTypeName = "Unit", methodRowId = 20)),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetExtra"),
                ),
                properties = listOf(
                    WinRTPropertyDefinition(name = "Name", typeName = "String", getterMethodName = "get_Name"),
                ),
                methods = listOf(WinRTMethodDefinition(name = "refresh", returnTypeName = "Unit")),
            ),
        )

        val widgetContents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Widget.kt")
            .contents

        widgetContents.assertContainsAll("const val NAME_GETTER_SLOT: Int =", "const val REFRESH_SLOT: Int =")
        widgetContents.assertExcludesAll(
            "NAME_GETTER_SLOT_OWNER_INTERFACE", "NAME_GETTER_SLOT_OWNER_CACHE", "REFRESH_SLOT_OWNER_INTERFACE",
            "REFRESH_SLOT_OWNER_CACHE",
        )
    }

    @Test
    fun runtime_class_required_interface_members_use_declaring_interface_reference() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IValue", "11111111-1111-1111-1111-111111111111").copy(
                properties = listOf(
                    WinRTPropertyDefinition("Value", "Int",
                        getterMethodName = "get_Value",
                        getterMethodRowId = 6,
                    ),
                ),
            ),
            sampleWidgetInterface("22222222-2222-2222-2222-222222222222").copy(
                isExclusiveTo = true,
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IValue")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IValue"),
                ),
                properties = listOf(WinRTPropertyDefinition("Value", "Int", getterMethodName = "get_Value")),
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
        val model = modelIn("Sample.Foundation",
            sampleInterface("IValue", "11111111-1111-1111-1111-111111111111").copy(
                properties = listOf(
                    WinRTPropertyDefinition("Value", "Int",
                        getterMethodName = "get_Value",
                        getterMethodRowId = 6,
                    ),
                ),
            ),
            sampleWidgetInterface("22222222-2222-2222-2222-222222222222").copy(
                isExclusiveTo = true,
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IValue")),
                properties = listOf(
                    WinRTPropertyDefinition("Name", "String",
                        getterMethodName = "get_Name",
                        getterMethodRowId = 7,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IValue"),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Value", "Int", getterMethodName = "get_Value"),
                    WinRTPropertyDefinition("Name", "String", getterMethodName = "get_Name"),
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
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-1111-1111-1111-111111111111").copy(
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
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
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
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val interfaceContents = filesByName.getValue("IWidget.kt").contents

        widgetContents.assertContainsAll("fun refresh()", "REFRESH_SLOT")
        widgetContents.assertExcludesAll("WinRTAbiMarshalers")
        assertTrue(widgetContents, widgetContents.memberBody("override fun refresh").contains("_defaultInterface"))
        widgetContents.assertContainsAll("fun version(): Int", "VERSION_SLOT")
        assertTrue(widgetContents, widgetContents.memberBody("override fun version").contains("WinRTProjectionIntrinsic.getInt32("))
        widgetContents.assertContainsAll("fun isReady(): Boolean", "ISREADY_SLOT")
        assertTrue(widgetContents, widgetContents.memberBody("override fun isReady").contains("WinRTProjectionIntrinsic.getBoolean("))
        widgetContents.assertContainsAll("fun label(): String")
        widgetContents.assertExcludesAll("invokeAbi(")
        assertTrue(widgetContents, widgetContents.memberBody("override fun label").contains("WinRTProjectionIntrinsic.getString("))
        interfaceContents.assertContainsAll(
            "WinRTProjectionIntrinsic.getString(", "WinRTProjectionIntrinsic.getInt32(",
            "WinRTProjectionIntrinsic.getBoolean(",
        )
        assertEquals(0, interfaceContents.projectionCallSiteCount())
        assertTrue(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.invokeVoid("))
        widgetContents.assertContainsAll("LABEL_SLOT", "NAME_GETTER_SLOT", "COUNT_GETTER_SLOT")
    }

    @Test
    fun generator_binds_string_and_uint32_members_through_descriptor_intrinsics() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(
                    WinRTMethodDefinition("getNamedString", "String",
                        parameters = listOf(WinRTParameterDefinition("name", "String")),
                        methodRowId = 10,
                    ),
                    WinRTMethodDefinition("getStringAt", "String",
                        parameters = listOf(WinRTParameterDefinition("index", "UInt")),
                        methodRowId = 11,
                    ),
                    WinRTMethodDefinition("rename", "Unit",
                        parameters = listOf(WinRTParameterDefinition("name", "String")),
                        methodRowId = 12,
                    ),
                    WinRTMethodDefinition("setSelectedIndex", "Unit",
                        parameters = listOf(WinRTParameterDefinition("index", "UInt")),
                        methodRowId = 13,
                    ),
                    WinRTMethodDefinition("getNamedStringOrDefault", "String",
                        parameters = listOf(
                            WinRTParameterDefinition("name", "String"),
                            WinRTParameterDefinition("defaultValue", "String"),
                        ),
                        methodRowId = 16,
                    ),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Title", "String",
                        getterMethodName = "get_Title",
                        getterMethodRowId = 14,
                        setterMethodName = "put_Title",
                        setterMethodRowId = 15,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                methods = listOf(
                    WinRTMethodDefinition("getNamedString", "String",
                        parameters = listOf(WinRTParameterDefinition("name", "String")),
                    ),
                    WinRTMethodDefinition("getStringAt", "String",
                        parameters = listOf(WinRTParameterDefinition("index", "UInt")),
                    ),
                    WinRTMethodDefinition("rename", "Unit",
                        parameters = listOf(WinRTParameterDefinition("name", "String")),
                    ),
                    WinRTMethodDefinition("setSelectedIndex", "Unit",
                        parameters = listOf(WinRTParameterDefinition("index", "UInt")),
                    ),
                    WinRTMethodDefinition("getNamedStringOrDefault", "String",
                        parameters = listOf(
                            WinRTParameterDefinition("name", "String"),
                            WinRTParameterDefinition("defaultValue", "String"),
                        ),
                    ),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Title", "String",
                        getterMethodName = "get_Title",
                        setterMethodName = "put_Title",
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val interfaceContents = filesByName.getValue("IWidget.kt").contents

        widgetContents.assertContainsAll(
            "fun getNamedString(name: String): String",
            "fun getNamedStringOrDefault(name: String, defaultValue: String): String",
        )
        widgetContents.assertExcludesAll("WinRTAbiMarshalers")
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
        interfaceContents.assertContainsAll("WinRTModulePlatformAbiCall.callSite_")
        interfaceContents.assertExcludesAll("WinRTProjectionIntrinsic.callScalar(")
        assertTrue(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        interfaceContents.assertExcludesAll(
            "HString.createReference(name)", "HString.createReference(defaultValue)",
            "PlatformAbi.confinedScope()",
        )
        widgetContents.assertContainsAll("GETNAMEDSTRING_SLOT", "fun getStringAt(index: UInt): String")
        assertTrue(widgetContents, widgetContents.memberBody("override fun getStringAt").contains("_defaultInterface"))
        widgetContents.assertContainsAll(
            "GETSTRINGAT_SLOT", "fun rename(name: String)", "RENAME_SLOT", "fun setSelectedIndex(index: UInt)",
            "SETSELECTEDINDEX_SLOT", "var title: String", "TITLE_SETTER_SLOT",
        )
    }

    @Test
    fun generator_binds_single_parameter_boolean_and_double_members() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(
                    WinRTMethodDefinition("setReady", "Unit",
                        parameters = listOf(WinRTParameterDefinition("ready", "Boolean")),
                        methodRowId = 10,
                    ),
                    WinRTMethodDefinition("createNumberValue", "Sample.Foundation.WidgetValue",
                        parameters = listOf(WinRTParameterDefinition("value", "Double")),
                        methodRowId = 11,
                    ),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Ready", "Boolean",
                        getterMethodName = "get_Ready",
                        getterMethodRowId = 12,
                        setterMethodName = "put_Ready",
                        setterMethodRowId = 13,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetValue", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidgetValue",
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetValue", isDefault = true),
                ),
            ),
            sampleInterface("IWidgetValue", "22222222-2222-2222-2222-222222222222"),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                methods = listOf(
                    WinRTMethodDefinition("setReady", "Unit",
                        parameters = listOf(WinRTParameterDefinition("ready", "Boolean")),
                    ),
                    WinRTMethodDefinition("createNumberValue", "Sample.Foundation.WidgetValue",
                        parameters = listOf(WinRTParameterDefinition("value", "Double")),
                    ),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Ready", "Boolean",
                        getterMethodName = "get_Ready",
                        setterMethodName = "put_Ready",
                    ),
                ),
            ),
        )

        val widgetContents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Widget.kt")
            .contents

        widgetContents.assertContainsAll(
            "fun setReady(ready: Boolean)", "SETREADY_SLOT", "fun createNumberValue(", "Double): WidgetValue",
            "CREATENUMBERVALUE_SLOT",
        )
        widgetContents.assertExcludesAll("WinRTAbiMarshalers")
        assertTrue(widgetContents, widgetContents.memberBody("override fun createNumberValue").contains("_defaultInterface"))
        widgetContents.assertContainsAll("var ready: Boolean", "READY_SETTER_SLOT")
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
                type = WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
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
            property = WinRTPropertyDefinition("Selection", "Windows.Foundation.IReference<Int>",
                getterMethodName = "get_Selection",
                setterMethodName = "put_Selection",
            ),
        ).toString()

        assertTrue(property, property.contains("var selection: kotlin.Int?"))
        assertEquals(property, 2, property.projectionCallSiteCount())
        val normalizedProperty = property.normalizedSource()
        normalizedProperty.assertCallSiteResult("kotlin.Int?", qualified = true)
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
        property.assertExcludesAll(
            "WinRTProjectionIntrinsic.getInt32", "WinRTProjectionIntrinsic.setInt32",
            "WinRTReferenceProjection.fromAbi(PlatformAbi.readPointer(__resultOut)",
            "WinRTReferenceProjection.createMarshaler(value",
        )
    }

    @Test
    fun generator_omits_plain_runtime_class_output_codec_for_plugin_direct_wrap() {
        val method = WinRTMethodDefinition("GetChild", "Sample.Foundation.WidgetChild")
        val support = KotlinModulePlatformAbiCallSupport(
            className = ClassName("sample.foundation", "WinRTModulePlatformAbiCall"),
            enabledCalls = emptySet(),
        )
        val methodSource = KotlinProjectionRenderer(modulePlatformAbiCalls = support).renderBoundMethod(
            plan = KotlinTypeProjectionPlan(
                type = WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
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
        methodSource.assertCallSiteResult("sample.foundation.WidgetChild", qualified = true)
        assertTrue(supportFiles.isEmpty())
    }

    @Test
    fun generator_routes_scalar_property_getters_through_projection_intrinsics() {
        val property = KotlinProjectionRenderer().renderBoundProperty(
            plan = KotlinTypeProjectionPlan(
                type = WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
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
            property = WinRTPropertyDefinition("Count", "Int", getterMethodName = "get_Count"),
        ).toString()

        property.assertContainsAll("val count: kotlin.Int", "WinRTProjectionIntrinsic.getInt32(")
        property.assertExcludesAll(
            "WinRTInstanceProjectionInterop.getInt32", "PlatformAbi.confinedScope()",
            "ComVtableInvoker.invokeArgs",
        )
    }

    @Test
    fun generator_routes_interface_proxy_scalar_property_getters_through_projection_intrinsics() {
        val interfaceType = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555570"),
            properties = listOf(
                WinRTPropertyDefinition("Ready", "Boolean",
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

        property.assertContainsAll("override val ready: kotlin.Boolean", "WinRTProjectionIntrinsic.getBoolean(")
        property.assertExcludesAll(
            "WinRTInstanceProjectionInterop.getBoolean", "PlatformAbi.confinedScope()",
            "ComVtableInvoker.invokeArgs",
        )
    }

    @Test
    fun generator_routes_struct_properties_through_projection_intrinsics() {
        val property = KotlinProjectionRenderer().renderBoundProperty(
            plan = KotlinTypeProjectionPlan(
                type = WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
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
            property = WinRTPropertyDefinition("Center", "Sample.Foundation.Point",
                getterMethodName = "get_Center",
                setterMethodName = "put_Center",
            ),
        ).toString()

        assertEquals(2, property.projectionCallSiteCount())
        property.assertContainsAll(
            "val __winrtCallSiteResult: sample.foundation.Point",
            "val __winrtCallSiteArgument2: sample.foundation.Point = value",
        )
        property.assertExcludesAll(
            "WinRTProjectionIntrinsic", "\"Struct8_4\"", "WinRTInstanceProjectionInterop",
            "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun generator_routes_projected_object_property_getters_through_projection_intrinsics() {
        val property = KotlinProjectionRenderer().renderBoundProperty(
            plan = KotlinTypeProjectionPlan(
                type = WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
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
            property = WinRTPropertyDefinition("Owner", "Sample.Foundation.Widget", getterMethodName = "get_Owner"),
        ).toString()

        assertTrue(property, property.contains("val owner: sample.foundation.Widget"))
        assertEquals(1, property.projectionCallSiteCount())
        property.assertCallSiteResult("sample.foundation.Widget", qualified = true)
        property.assertExcludesAll(
            "WinRTInstanceProjectionInterop.getProjectedRuntimeClass",
            "PlatformAbi.confinedScope()", "ComVtableInvoker.invokeArgs",
        )
    }

    @Test
    fun generator_routes_interface_proxy_projected_object_property_getters_through_projection_intrinsics() {
        val widgetType = WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass)
        val interfaceType = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555571"),
            properties = listOf(
                WinRTPropertyDefinition("Owner", "Widget",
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
        property.assertCallSiteResult("Widget?", qualified = true)
        property.assertExcludesAll(
            "WinRTInstanceProjectionInterop.getProjectedRuntimeClass",
            "PlatformAbi.confinedScope()", "ComVtableInvoker.invokeArgs",
        )
    }

    @Test
    fun generator_projects_known_nullable_xaml_object_properties_as_nullable() {
        val systemBackdropProperty = WinRTPropertyDefinition("SystemBackdrop", "Microsoft.UI.Xaml.Media.SystemBackdrop",
            getterMethodName = "get_SystemBackdrop",
            setterMethodName = "put_SystemBackdrop",
            getterMethodRowId = 6,
            setterMethodRowId = 7,
        )
        val clipProperty = WinRTPropertyDefinition("Clip", "Microsoft.UI.Xaml.Media.RectangleGeometry",
            getterMethodName = "get_Clip",
            setterMethodName = "put_Clip",
            getterMethodRowId = 6,
            setterMethodRowId = 7,
        )
        val contentProperty = WinRTPropertyDefinition("Content", "System.Object",
            getterMethodName = "get_Content",
            setterMethodName = "put_Content",
            getterMethodRowId = 6,
            setterMethodRowId = 7,
        )
        val model = modelOf(
            namespaceOf("Microsoft.UI.Xaml.Media",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "ISystemBackdrop", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555580"),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "SystemBackdrop", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.Media.ISystemBackdrop",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Media.ISystemBackdrop", isDefault = true),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "IRectangleGeometry", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555581"),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "RectangleGeometry", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.Media.IRectangleGeometry",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Media.IRectangleGeometry", isDefault = true),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Xaml",
                WinRTTypeDefinition("Microsoft.UI.Xaml", "IWindow", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555582"),
                    methods = listOf(
                        WinRTMethodDefinition("SetOptions", "Unit",
                            parameters = listOf(WinRTParameterDefinition("options", "Microsoft.UI.Xaml.IWindow2")),
                            methodRowId = 6,
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "IWindow2", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555585"),
                    properties = listOf(systemBackdropProperty),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "Window", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.IWindow",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IWindow", isDefault = true),
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IWindow2"),
                    ),
                    properties = listOf(systemBackdropProperty),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "IUIElement", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555583"),
                    properties = listOf(clipProperty),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "UIElement", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.IUIElement",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IUIElement", isDefault = true),
                    ),
                    properties = listOf(clipProperty),
                ),
            ),
            namespaceOf("Microsoft.UI.Xaml.Controls",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Controls", "IContentControl", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555584"),
                    properties = listOf(contentProperty),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Controls", "ContentControl", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.Controls.IContentControl",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Controls.IContentControl", isDefault = true),
                    ),
                    properties = listOf(contentProperty),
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
        contentPropertySource.assertCallSiteResult("kotlin.Any?", qualified = true)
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
        val settersProperty = WinRTPropertyDefinition("Setters", "Microsoft.UI.Xaml.SetterBaseCollection",
            getterMethodName = "get_Setters",
            getterMethodRowId = 6,
        )
        val basedOnProperty = WinRTPropertyDefinition("BasedOn", "Microsoft.UI.Xaml.Style",
            getterMethodName = "get_BasedOn",
            setterMethodName = "put_BasedOn",
            getterMethodRowId = 7,
            setterMethodRowId = 8,
        )
        val model = modelIn("Microsoft.UI.Xaml",
            WinRTTypeDefinition("Microsoft.UI.Xaml", "ISetterBaseCollection", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555590"),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "SetterBaseCollection", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Microsoft.UI.Xaml.ISetterBaseCollection",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.ISetterBaseCollection", isDefault = true),
                ),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "IStyle", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555591"),
                properties = listOf(settersProperty, basedOnProperty),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "Style", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Microsoft.UI.Xaml.IStyle",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IStyle", isDefault = true),
                ),
                properties = listOf(settersProperty, basedOnProperty),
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
        val getterProperty = WinRTPropertyDefinition("SystemBackdrop", "Microsoft.UI.Xaml.Media.SystemBackdrop",
            getterMethodName = "get_SystemBackdrop",
            getterMethodRowId = 6,
        )
        val setterProperty = WinRTPropertyDefinition("SystemBackdrop", "Microsoft.UI.Xaml.Media.SystemBackdrop",
            setterMethodName = "put_SystemBackdrop",
            setterMethodRowId = 6,
        )
        val model = modelOf(
            namespaceOf("Microsoft.UI.Xaml.Media",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "ISystemBackdrop", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555590"),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "SystemBackdrop", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.Media.ISystemBackdrop",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Media.ISystemBackdrop", isDefault = true),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Composition",
                WinRTTypeDefinition("Microsoft.UI.Composition", "IBackdropSource", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555591"),
                    properties = listOf(getterProperty),
                ),
                WinRTTypeDefinition("Microsoft.UI.Composition", "ICompositionSupportsSystemBackdrop", WinRTTypeKind.Interface,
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
                WinRTTypeDefinition("Microsoft.UI.Composition", "CompositionTarget", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Composition.IBackdropSource",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.IBackdropSource", isDefault = true),
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop"),
                    ),
                ),
            ),
        )

        val context = WinRTMetadataProjectionContext(sources = emptyList(), publicExclusiveTo = true)
        val filesByName = KotlinProjectionGenerator(projectionContext = context).generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val supportsBackdrop = filesByName.getValue("ICompositionSupportsSystemBackdrop.kt").contents

        supportsBackdrop.assertContainsAll(
            "public var systemBackdrop: SystemBackdrop?",
            "get() = this.asWinRT<IBackdropSource>().systemBackdrop",
            "set(`value`)", "SYSTEMBACKDROP_SETTER_SLOT",
        )
        supportsBackdrop.assertExcludesAll("SYSTEMBACKDROP_GETTER_SLOT")

        val expectActualSources = KotlinProjectionGenerator(
            projectionContext = context,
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
        val getterProperty = WinRTPropertyDefinition("SystemBackdrop", "Microsoft.UI.Xaml.Media.SystemBackdrop",
            getterMethodName = "get_SystemBackdrop",
            getterMethodRowId = 6,
        )
        val setterProperty = WinRTPropertyDefinition("SystemBackdrop", "Microsoft.UI.Xaml.Media.SystemBackdrop",
            setterMethodName = "put_SystemBackdrop",
            setterMethodRowId = 6,
        )
        val model = modelOf(
            namespaceOf("Microsoft.UI.Xaml.Media",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "ISystemBackdrop", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555593"),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "SystemBackdrop", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.Media.ISystemBackdrop",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Media.ISystemBackdrop", isDefault = true),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Composition",
                WinRTTypeDefinition("Microsoft.UI.Composition", "IBackdropSource", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555594"),
                    properties = listOf(getterProperty),
                ),
                WinRTTypeDefinition("Microsoft.UI.Composition", "IBackdropForwarder", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555595"),
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.IBackdropSource"),
                    ),
                    properties = listOf(setterProperty),
                ),
                WinRTTypeDefinition("Microsoft.UI.Composition", "ICompositionSupportsSystemBackdrop", WinRTTypeKind.Interface,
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
                WinRTTypeDefinition("Microsoft.UI.Composition", "CompositionTarget", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Composition.IBackdropForwarder",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.IBackdropForwarder", isDefault = true),
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop"),
                    ),
                ),
            ),
        )

        val sources = KotlinProjectionGenerator(
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), publicExclusiveTo = true),
        ).generate(model).associateBy { it.relativePath.substringAfterLast('/') }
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
        val model = modelOf(
            namespaceOf("Microsoft.UI.Xaml",
                WinRTTypeDefinition("Microsoft.UI.Xaml", "IXamlRoot", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-5555555555a0"),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "XamlRoot", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.IXamlRoot",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IXamlRoot", isDefault = true),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Xaml.Media",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "ISystemBackdrop", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-5555555555a1"),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "ISystemBackdropOverrides", WinRTTypeKind.Interface,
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
                        WinRTMethodDefinition("OnTargetConnected", "Unit",
                            methodRowId = 6,
                            parameters = listOf(
                                WinRTParameterDefinition("connectedTarget", "Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop"),
                                WinRTParameterDefinition("xamlRoot", "Microsoft.UI.Xaml.XamlRoot"),
                            ),
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "SystemBackdrop", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.Media.ISystemBackdrop",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Media.ISystemBackdrop", isDefault = true),
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Media.ISystemBackdropOverrides", isOverridable = true),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Composition",
                WinRTTypeDefinition("Microsoft.UI.Composition", "IBackdropSource", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-5555555555a3"),
                    properties = listOf(
                        WinRTPropertyDefinition("SystemBackdrop", "Microsoft.UI.Xaml.Media.SystemBackdrop",
                            getterMethodName = "get_SystemBackdrop",
                            getterMethodRowId = 6,
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Composition", "ICompositionSupportsSystemBackdrop", WinRTTypeKind.Interface,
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
                        WinRTPropertyDefinition("SystemBackdrop", "Microsoft.UI.Xaml.Media.SystemBackdrop",
                            setterMethodName = "put_SystemBackdrop",
                            setterMethodRowId = 6,
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Composition", "CompositionTarget", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Composition.IBackdropSource",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.IBackdropSource", isDefault = true),
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop"),
                    ),
                ),
            ),
        ).filterProjectionSurface(types = setOf("Microsoft.UI.Xaml.Media.SystemBackdrop"))

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val supportsBackdrop = filesByName.getValue("ICompositionSupportsSystemBackdrop.kt").contents

        supportsBackdrop.assertContainsAll(
            "public var systemBackdrop: SystemBackdrop?",
            "get() = this.asWinRT<IBackdropSource>().systemBackdrop",
            "set(`value`)",
        )
    }

    @Test
    fun generator_projects_winappsdk_composition_members_that_reference_windows_composition_abi_types() {
        val model = modelOf(
            namespaceOf("Windows.UI.Composition",
                WinRTTypeDefinition("Windows.UI.Composition", "ICompositionBrush", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-5555555555b0"),
                ),
                WinRTTypeDefinition("Windows.UI.Composition", "CompositionBrush", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Windows.UI.Composition.ICompositionBrush",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Windows.UI.Composition.ICompositionBrush", isDefault = true),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Composition",
                WinRTTypeDefinition("Microsoft.UI.Composition", "ICompositionBrush", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-5555555555b1"),
                ),
                WinRTTypeDefinition("Microsoft.UI.Composition", "CompositionBrush", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Composition.ICompositionBrush",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.ICompositionBrush", isDefault = true),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Composition", "ICompositionSupportsSystemBackdrop", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-5555555555b2"),
                    properties = listOf(
                        WinRTPropertyDefinition("SystemBackdrop", "Windows.UI.Composition.CompositionBrush",
                            getterMethodName = "get_SystemBackdrop",
                            getterMethodRowId = 6,
                            setterMethodName = "put_SystemBackdrop",
                            setterMethodRowId = 7,
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val supportsBackdrop = filesByName.getValue("ICompositionSupportsSystemBackdrop.kt").contents

        supportsBackdrop.assertContainsAll(
            "import windows.ui.composition.CompositionBrush",
            "public var systemBackdrop: CompositionBrush?", "SYSTEMBACKDROP_GETTER_SLOT",
            "SYSTEMBACKDROP_SETTER_SLOT",
        )
        assertEquals(2, supportsBackdrop.projectionCallSiteCount())
        assertFalse(supportsBackdrop, supportsBackdrop.contains("returnAbiType ="))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(supportsBackdrop, supportsBackdrop.contains("Microsoft.UI.Composition.CompositionBrush"))
    }

    @Test
    fun generator_splits_grouped_projection_files_when_imported_type_simple_names_collide() {
        val model = modelOf(
            namespaceOf("Windows.UI.Composition",
                WinRTTypeDefinition("Windows.UI.Composition", "IVisual", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-5555555555c0"),
                ),
                WinRTTypeDefinition("Windows.UI.Composition", "Visual", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Windows.UI.Composition.IVisual",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Windows.UI.Composition.IVisual", isDefault = true),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Composition",
                WinRTTypeDefinition("Microsoft.UI.Composition", "IVisual", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-5555555555c1"),
                ),
                WinRTTypeDefinition("Microsoft.UI.Composition", "Visual", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Composition.IVisual",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.IVisual", isDefault = true),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Content",
                WinRTTypeDefinition("Microsoft.UI.Content", "IContentIslandStatics", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-5555555555c2"),
                    methods = listOf(
                        WinRTMethodDefinition("Create", "Microsoft.UI.Content.ContentIsland",
                            parameters = listOf(WinRTParameterDefinition("root", "Microsoft.UI.Composition.Visual")),
                            methodRowId = 6,
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Content", "IContentIslandStatics2", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-5555555555c3"),
                    methods = listOf(
                        WinRTMethodDefinition("CreateForSystemVisual", "Microsoft.UI.Content.ContentIsland",
                            parameters = listOf(WinRTParameterDefinition("root", "Windows.UI.Composition.Visual")),
                            methodRowId = 6,
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Content", "IContentIsland", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-5555555555c4"),
                ),
                WinRTTypeDefinition("Microsoft.UI.Content", "ContentIsland", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Content.IContentIsland",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Content.IContentIsland", isDefault = true),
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
        val interfaceType = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555572"),
            properties = listOf(
                WinRTPropertyDefinition("Created", "Windows.Foundation.DateTime",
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
        property.assertCallSiteResult("kotlin.time.Instant", qualified = true)
        supportContents.assertContainsAll(
            "kind = WinRTProjectionAbiTypeKind.STRUCT", "size = 8",
            "WinRTSystemProjectionMarshalers.dateTimeFromAbiValue",
        )
        supportContents.assertExcludesAll("role = WinRTProjectionAbiCodecRole.DISPOSE_ABI")
        property.assertExcludesAll("WinRTProjectionIntrinsic.getStruct", "Instant.Metadata")
    }

    @Test
    fun generator_keeps_interface_proxy_custom_object_getters_on_inline_abi_readback() {
        val interfaceType = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555573"),
            properties = listOf(
                WinRTPropertyDefinition("Command", "Microsoft.UI.Xaml.Input.ICommand",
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
        property.assertCallSiteResult("microsoft.ui.xaml.input.ICommand", qualified = true)
        supportContents.assertContainsAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI",
            "WinRTSystemProjectionMarshalers.objectFromOwnedAbi",
        )
        property.assertExcludesAll("WinRTInstanceProjectionInterop.getProjectedInterface", "WinRTCommand.Metadata")
    }

    @Test
    fun generator_applies_reference_collection_async_and_custom_type_mappings() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                foundationInterface("IUriRuntimeClass", "9E365E57-48B2-4160-956F-C7385120BBFC"),
                WinRTTypeDefinition("Windows.Foundation", "Uri", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Windows.Foundation.IUriRuntimeClass",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.IUriRuntimeClass",
                            isDefault = true,
                        ),
                    ),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("IWidgetCollection", "12345678-2222-3333-4444-555555555555").copy(
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IIterable<String>",
                        ),
                    ),
                    methods = listOf(
                        WinRTMethodDefinition("asReadOnly", "Windows.Foundation.Collections.IVectorView<String>"),
                        WinRTMethodDefinition("asMap", "Windows.Foundation.Collections.IMap<String, Int>"),
                        WinRTMethodDefinition("refreshAsync", "Windows.Foundation.IAsyncAction"),
                        WinRTMethodDefinition("fetchAsync", "Windows.Foundation.IAsyncOperation<String>"),
                    ),
                    properties = listOf(
                        WinRTPropertyDefinition("SourceUri", "Windows.Foundation.Uri",
                            getterMethodName = "get_SourceUri",
                        ),
                        WinRTPropertyDefinition("Selection", "Windows.Foundation.IReference<Int>",
                            getterMethodName = "get_Selection",
                        ),
                    ),
                ),
            ),
        )

        val file = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("IWidgetCollection.kt") }

        file.contents.assertContainsAll(
            "import windows.foundation.Uri",
            "import io.github.composefluent.winrt.runtime.WinRTAsyncActionReference",
            "import io.github.composefluent.winrt.runtime.WinRTAsyncOperationReference",
            "public interface IWidgetCollection : Iterable<String>",
            "fun asReadOnly(): List<String>", "fun asMap(): MutableMap<String, Int>",
            "fun refreshAsync(): WinRTAsyncActionReference",
            "fun fetchAsync(): WinRTAsyncOperationReference<String>",
            "val sourceUri: Uri", "val selection: Int?",
        )
        file.contents.assertExcludesAll("import java.net.URI", "import java.util.NoSuchElementException")
    }

    @Test
    fun generator_hands_custom_mapped_member_call_modes_to_companions_without_source_plan_table() {
        val model = modelIn("Windows.Foundation.Collections",
            collectionInterface("IIterable", "22222222-2222-2222-2222-222222222222", 1),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val iterableContents = filesByName.getValue("IIterable.kt").contents

        if (iterableContents.contains("CUSTOM_MAPPED_MEMBER_PLANS")) {
            iterableContents.assertContainsAll(
                "val CUSTOM_MAPPED_MEMBER_PLANS: List<String>",
                "const val CUSTOM_MAPPED_MEMBER_CALL_MODE: String = \"static-abi\"",
                "const val CUSTOM_MAPPED_MEMBER_EXPLICIT: Boolean = true",
                "const val CUSTOM_MAPPED_MEMBER_PRIVATE: Boolean = false",
            )
        }
        assertFalse(filesByName.containsKey("WinRTTypeShapeWriterPlan.kt"))
    }

    @Test
    fun generator_emits_kmp_metadata_structs_instead_of_dotnet_value_type_aliases() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "TimeSpan", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("Duration", "Int64")),
                ),
                WinRTTypeDefinition("Windows.Foundation", "Point", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("X", "Float"), WinRTFieldDefinition("Y", "Float")),
                ),
            ),
            namespaceOf("Windows.Foundation.Numerics",
                WinRTTypeDefinition("Windows.Foundation.Numerics", "Vector3", WinRTTypeKind.Struct,
                    fields = listOf(
                        WinRTFieldDefinition("X", "Float"),
                        WinRTFieldDefinition("Y", "Float"),
                        WinRTFieldDefinition("Z", "Float"),
                    ),
                ),
            ),
            namespaceOf("Windows.UI",
                WinRTTypeDefinition("Windows.UI", "Color", WinRTTypeKind.Struct,
                    fields = listOf(
                        WinRTFieldDefinition("A", "Byte"),
                        WinRTFieldDefinition("R", "Byte"),
                        WinRTFieldDefinition("G", "Byte"),
                        WinRTFieldDefinition("B", "Byte"),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Xaml",
                WinRTTypeDefinition("Microsoft.UI.Xaml", "CornerRadius", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("TopLeft", "Double")),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "Duration", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("TimeSpan", "Windows.Foundation.TimeSpan")),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "GridLength", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("Value", "Double")),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "Thickness", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("Left", "Double")),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "CornerRadiusHelper", WinRTTypeKind.RuntimeClass),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "IXamlServiceProvider", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555551"),
                ),
            ),
            namespaceOf("Microsoft.UI.Xaml.Controls.Primitives",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Controls.Primitives", "GeneratorPosition", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("Index", "Int")),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Controls.Primitives", "GeneratorPositionHelper", WinRTTypeKind.RuntimeClass),
            ),
            namespaceOf("Microsoft.UI.Xaml.Media",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "Matrix", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("M11", "Double"), WinRTFieldDefinition("M12", "Double")),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "MatrixHelper", WinRTTypeKind.RuntimeClass),
            ),
            namespaceOf("Microsoft.UI.Xaml.Media.Animation",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media.Animation", "KeyTime", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("TimeSpan", "Windows.Foundation.TimeSpan")),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media.Animation", "RepeatBehavior", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("Count", "Double")),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media.Animation", "KeyTimeHelper", WinRTTypeKind.RuntimeClass),
            ),
            namespaceOf("Microsoft.UI.Xaml.Media.Media3D",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media.Media3D", "Matrix3D", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("M11", "Double")),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media.Media3D", "Matrix3DHelper", WinRTTypeKind.RuntimeClass),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }

        assertTrue(filesByName.getValue("Point.kt").contents.contains("package windows.foundation"))
        assertTrue(filesByName.getValue("Vector3.kt").contents.contains("package windows.foundation.numerics"))
        assertTrue(filesByName.getValue("Color.kt").contents.contains("public data class Color("))
        assertTrue(filesByName.getValue("CornerRadius.kt").contents.contains("public data class CornerRadius("))
        val durationContents = filesByName.getValue("Duration.kt").contents
        durationContents.assertContainsAll(
            "public data class Duration(", "NativeStructField(\"timeSpan\", 0, 8)",
            "WinRTSystemProjectionMarshalers.timeSpanFromAbi(",
            "WinRTSystemProjectionMarshalers.copyTimeSpanTo(value.timeSpan",
        )
        durationContents.assertExcludesAll("kotlin.time.Duration.Metadata")
        assertTrue(filesByName.getValue("GridLength.kt").contents.contains("public data class GridLength("))
        assertTrue(filesByName.getValue("Thickness.kt").contents.contains("public data class Thickness("))
        assertTrue(filesByName.getValue("GeneratorPosition.kt").contents.contains("public data class GeneratorPosition("))
        assertTrue(filesByName.getValue("Matrix.kt").contents.contains("public data class Matrix("))
        assertTrue(filesByName.getValue("KeyTime.kt").contents.contains("public data class KeyTime("))
        assertTrue(filesByName.getValue("RepeatBehavior.kt").contents.contains("public data class RepeatBehavior("))
        assertTrue(filesByName.getValue("Matrix3D.kt").contents.contains("public data class Matrix3D("))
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
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                foundationInterface("IReference", "11111111-2222-3333-4444-555555555552", 1).copy(
                    properties = listOf(WinRTPropertyDefinition("Value", "T0", getterMethodName = "get_Value")),
                ),
                foundationInterface("IPropertyValue", "11111111-2222-3333-4444-555555555553"),
            ),
            namespaceOf("Windows.Foundation.Collections",
                collectionInterface("IVector", "11111111-2222-3333-4444-555555555554", 1),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }

        assertFalse(filesByName.containsKey("IReference.kt"))
        assertFalse(filesByName.containsKey("IPropertyValue.kt"))
        assertTrue(filesByName.getValue("IVector.kt").contents.contains("public interface IVector<T0>"))
    }

    @Test
    fun generator_skips_runtime_owned_xaml_delegate_mapped_declarations() {
        val model = modelOf(
            namespaceOf("Microsoft.UI.Xaml.Data",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Data", "PropertyChangedEventArgs", WinRTTypeKind.RuntimeClass),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Data", "PropertyChangedEventHandler", WinRTTypeKind.Delegate,
                    iid = Guid("e3de52f6-1e32-5da6-bb2d-b5b6096c962d"),
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "System.Void",
                            parameters = listOf(
                                WinRTParameterDefinition("sender", "System.Object"),
                                WinRTParameterDefinition("e", "Microsoft.UI.Xaml.Data.PropertyChangedEventArgs"),
                            ),
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Data", "INotifyPropertyChanged", WinRTTypeKind.Interface,
                    iid = Guid("90b17601-b065-586e-83d9-9adc3a695284"),
                    methods = listOf(
                        WinRTMethodDefinition("add_PropertyChanged", "Windows.Foundation.EventRegistrationToken",
                            parameters = listOf(
                                WinRTParameterDefinition("handler", "Microsoft.UI.Xaml.Data.PropertyChangedEventHandler"),
                            ),
                            isSpecialName = true,
                            methodRowId = 6,
                        ),
                        WinRTMethodDefinition("remove_PropertyChanged", "System.Void",
                            parameters = listOf(
                                WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken"),
                            ),
                            isSpecialName = true,
                            methodRowId = 7,
                        ),
                    ),
                    events = listOf(
                        eventWithAccessors("PropertyChanged", "Microsoft.UI.Xaml.Data.PropertyChangedEventHandler", 6, 7),
                    ),
                ),
            ),
            namespaceOf("Sample.Xaml",
                WinRTTypeDefinition("Sample.Xaml", "Widget", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.Data.INotifyPropertyChanged",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Data.INotifyPropertyChanged", isDefault = true),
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
        eventProjectionHelpers.assertContainsAll(
            "WinRTEventHandlerBinding<PropertyChangedEventArgs>",
            "private val EVENT_HANDLER_IID_",
            "Guid(\"E3DE52F6-1E32-5DA6-BB2D-B5B6096C962D\")",
        )
        eventProjectionHelpers.assertExcludesAll("_EventSource_")
    }

    @Test
    fun generator_skips_runtime_owned_windows_foundation_event_handler_declaration() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "EventHandler", WinRTTypeKind.Delegate,
                    iid = Guid("11111111-2222-3333-4444-555555555551"),
                    genericParameterCount = 1,
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "System.Void",
                            parameters = listOf(
                                WinRTParameterDefinition("sender", "System.Object"),
                                WinRTParameterDefinition("args", "T0"),
                            ),
                        ),
                    ),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleWidgetInterface("11111111-2222-3333-4444-555555555553").copy(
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
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("IWidget.kt").contents

        assertFalse(filesByName.containsKey("EventHandler.kt"))
        widgetContents.assertContainsAll(
            "import windows.foundation.EventHandler",
            "fun addChanged(handler: EventHandler<Int>?): EventRegistrationToken",
        )
    }

    @Test
    fun generator_skips_runtime_owned_windows_foundation_typed_event_handler_declaration() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "TypedEventHandler", WinRTTypeKind.Delegate,
                    iid = Guid("9de1c535-6ae1-11e0-84e1-18a905bcc53f"),
                    genericParameterCount = 2,
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "System.Void",
                            parameters = listOf(
                                WinRTParameterDefinition("sender", "T0"),
                                WinRTParameterDefinition("args", "T1"),
                            ),
                        ),
                    ),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleWidgetInterface("11111111-2222-3333-4444-555555555553").copy(
                    methods = listOf(
                        WinRTMethodDefinition("add_Changed", "Windows.Foundation.EventRegistrationToken",
                            parameters = listOf(
                                WinRTParameterDefinition("handler", "Windows.Foundation.TypedEventHandler<Sample.Foundation.IWidget, System.Object>"),
                            ),
                            isSpecialName = true,
                            methodRowId = 6,
                        ),
                        WinRTMethodDefinition("remove_Changed", "System.Void",
                            parameters = listOf(
                                WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken"),
                            ),
                            isSpecialName = true,
                            methodRowId = 7,
                        ),
                    ),
                    events = listOf(
                        eventWithAccessors("Changed", "Windows.Foundation.TypedEventHandler<Sample.Foundation.IWidget, System.Object>", 6, 7),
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
        widgetContents.assertContainsAll(
            "import windows.foundation.TypedEventHandler",
            "fun addChanged(handler: TypedEventHandler<IWidget?, Any?>?): EventRegistrationToken",
        )
        assertTrue(eventProjectionHelpers, eventProjectionHelpers.contains("WinRTTypedEventHandlerBinding<"))
    }

    @Test
    fun methodContractsOnlyNarrowTheOuterResultAndPreserveTryMethods() {
        val renderer = KotlinProjectionRenderer()
        val ns = "Windows.Foundation"
        val results = listOf("IAsyncAction", "IAsyncOperation<Object>",
            "IAsyncActionWithProgress<Int>", "IAsyncOperationWithProgress<Object, Int>")
        for (result in results) {
            val type = "$ns.$result"
            val definition = WinRTTypeDefinition(ns, result.substringBefore('<'), WinRTTypeKind.Interface)
            renderer.projectionTypesByQualifiedName = mapOf(definition.qualifiedName to definition)
            val abi = renderer.resolveValueTypeName(type)
            assertTrue(type, abi.isNullable)
            for (owner in listOf("Sample.IWorker", "Sample.Worker")) {
                for (name in listOf("RunAsync", "runAsync", "TryoutAsync")) {
                    assertEquals(abi.copy(nullable = false), renderer.methodResult(owner, WinRTMethodDefinition(name, type)))
                }
                for (name in listOf("TryRunAsync", "tryRunAsync")) {
                    assertEquals(abi, renderer.methodResult(owner, WinRTMethodDefinition(name, type)))
                }
            }
        }
    }

    @Test
    fun closedEventsGetConcreteRequiredArguments() {
        val renderer = KotlinProjectionRenderer()
        val args = WinRTTypeDefinition("Sample", "ChangedEventArgs", WinRTTypeKind.RuntimeClass)
        val sender = WinRTTypeDefinition("Sample", "Window", WinRTTypeKind.RuntimeClass)
        renderer.projectionTypesByQualifiedName = listOf(args, sender).associateBy { it.qualifiedName }
        val prefix = "Windows.Foundation.TypedEventHandler<Sample.Window, "
        val handler = "$prefix${args.qualifiedName}>"
        val typed = renderer.eventType(handler) as com.squareup.kotlinpoet.ParameterizedTypeName
        val closed = renderer.eventType("Windows.Foundation.EventHandler<Sample.ChangedEventArgs>")
        assertFalse((closed as com.squareup.kotlinpoet.ParameterizedTypeName).typeArguments.single().isNullable)
        assertTrue(typed.typeArguments.first().isNullable)
        assertFalse(typed.typeArguments.last().isNullable)
        assertTrue((renderer.resolveTypeName(handler) as com.squareup.kotlinpoet.ParameterizedTypeName).typeArguments.last().isNullable)
        for (type in listOf("Object", "Windows.Foundation.IReference<Int>", "Sample.Window")) {
            val optional = "$prefix$type>"
            assertEquals(renderer.resolveTypeName(optional), renderer.eventType(optional))
        }
    }

    @Test
    fun generator_preserves_null_expander_event_arguments() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "TypedEventHandler", WinRTTypeKind.Delegate,
                    iid = Guid("9de1c535-6ae1-11e0-84e1-18a905bcc53f"),
                    genericParameterCount = 2,
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "System.Void",
                            parameters = listOf(
                                WinRTParameterDefinition("sender", "T0"),
                                WinRTParameterDefinition("args", "T1"),
                            ),
                        ),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Xaml.Controls",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Controls", "ExpanderExpandingEventArgs", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.Controls.IExpanderExpandingEventArgs"),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Controls", "IExpanderExpandingEventArgs", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555554")),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Controls", "IExpander", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555553"),
                    methods = listOf(
                        WinRTMethodDefinition("add_Expanding", "Windows.Foundation.EventRegistrationToken",
                            parameters = listOf(
                                WinRTParameterDefinition("handler", "Windows.Foundation.TypedEventHandler<Microsoft.UI.Xaml.Controls.IExpander, Microsoft.UI.Xaml.Controls.ExpanderExpandingEventArgs>"),
                            ),
                            isSpecialName = true,
                            methodRowId = 6,
                        ),
                        WinRTMethodDefinition("remove_Expanding", "System.Void",
                            parameters = listOf(
                                WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken"),
                            ),
                            isSpecialName = true,
                            methodRowId = 7,
                        ),
                    ),
                    events = listOf(
                        eventWithAccessors("Expanding", "Windows.Foundation.TypedEventHandler<Microsoft.UI.Xaml.Controls.IExpander, Microsoft.UI.Xaml.Controls.ExpanderExpandingEventArgs>", 6, 7),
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
        assertTrue(eventProjectionHelpers, eventProjectionHelpers.contains("WinRTTypedEventHandlerBinding<"))
    }
}
