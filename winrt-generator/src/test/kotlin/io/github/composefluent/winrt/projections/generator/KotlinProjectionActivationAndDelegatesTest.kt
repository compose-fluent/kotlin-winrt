package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.asClassName
import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTAvailabilityMetadata
import io.github.composefluent.winrt.metadata.WinRTContractVersionMetadata
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeNamedArgument
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue
import io.github.composefluent.winrt.metadata.WinRTEnumMemberDefinition
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KotlinProjectionActivationAndDelegatesTest {
    @get:Rule
    val temporary = TemporaryFolder.builder().assureDeletion().build()

    @Test
    fun generator_emits_runtime_class_pointer_identity_members() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("11111111-1111-1111-1111-111111111111"),
            methods = listOf(
                WinRTMethodDefinition("ToString", "System.String", methodRowId = 10),
                WinRTMethodDefinition("Equals", "Boolean",
                    parameters = listOf(WinRTParameterDefinition("obj", "System.Object")),
                    isObjectEquals = true,
                    methodRowId = 11,
                ),
                WinRTMethodDefinition("GetHashCode", "Int",
                    isObjectGetHashCode = true,
                    methodRowId = 12,
                ),
            ),
        )
        val model = modelIn("Sample.Foundation",
            contract,
            sampleRuntimeClass("Widget"),
            WinRTTypeDefinition("Sample.Foundation", "CustomIdentityWidget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true)),
                methods = contract.methods,
            ),
        )

        val generated = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = generated.getValue("Widget.kt").contents
        val customIdentityContents = generated.getValue("CustomIdentityWidget.kt").contents

        widgetContents.assertContainsAll(
            "override fun equals(other: Any?): Boolean", "if (other !is Widget)", "return false",
            "_defaultInterface.pointer ==", "other._defaultInterface.pointer", "override fun hashCode(): Int",
            "_defaultInterface.pointer.hashCode()",
        )
        customIdentityContents.assertContainsAll(
            "override fun toString(): String", "override fun equals(other: Any?): Boolean", "return false",
            "override fun hashCode(): Int",
        )
        customIdentityContents.assertExcludesAll("fun ToString()", "fun Equals(", "fun GetHashCode(")
    }

    @Test
    fun generator_emits_runtime_class_base_inheritance() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IWidgetBase", "11111111-1111-1111-1111-111111111111"),
            sampleWidgetInterface("22222222-2222-2222-2222-222222222222"),
            sampleRuntimeClass("WidgetBase"),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                baseTypeName = "Sample.Foundation.WidgetBase",
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true)),
                isSealedType = true,
            ),
        )

        val generated = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val baseContents = generated.getValue("WidgetBase.kt").contents
        val widgetContents = generated.getValue("Widget.kt").contents

        baseContents.assertContainsAll(
            "public open class WidgetBase protected constructor(",
            "WinRTObjectBase<IInspectableReference>(_inner, Metadata.TYPE_HANDLE)",
            "if (this::class == WidgetBase::class)",
            "ComWrappersSupport.registerRuntimeClassWrapper(this, nativeObject)",
        )
        baseContents.assertExcludesAll("override val nativeObject")
        assertTrue(widgetContents.contains("public class Widget internal constructor("))
        assertTrue(
            widgetContents,
            Regex("""\) : WidgetBase\(castOwnedInspectableReference\(_inner,\s*Metadata.DEFAULT_INTERFACE_IID\), kotlin.Unit\),""")
                .containsMatchIn(widgetContents),
        )
        widgetContents.assertContainsAll(
            "IWidget", "primaryTypeHandle = Metadata.TYPE_HANDLE",
            "ComWrappersSupport.registerRuntimeClassWrapper(this, nativeObject)",
        )
        widgetContents.assertExcludesAll("override val nativeObject", "if (this::class == Widget::class)")
    }

    @Test
    fun generator_emits_protected_overridable_runtime_class_members() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(WinRTMethodDefinition(name = "Refresh", returnTypeName = "Unit", methodRowId = 10)),
                properties = listOf(WinRTPropertyDefinition("Title", "String", getterMethodName = "get_Title")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        "Sample.Foundation.IWidget",
                        isDefault = true,
                        isOverridable = true,
                    ),
                ),
                methods = listOf(WinRTMethodDefinition(name = "Refresh", returnTypeName = "Unit", methodRowId = 10)),
                properties = listOf(WinRTPropertyDefinition("Title", "String", getterMethodName = "get_Title")),
            ),
        )

        val generated = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = generated.getValue("Widget.kt").contents

        widgetContents.assertContainsAll("protected open fun refresh()", "protected open val title: String")
        widgetContents.assertExcludesAll(
            "IWidget,\n", "inline fun refresh()", "override fun refresh()",
            "val _inner: IInspectableReference", "override val title: String",
            "protected open inline val title: String",
        )
    }

    @Test
    fun generator_emits_protected_runtime_class_property_setters_for_protected_interfaces() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IInputCursor", "11111111-1111-1111-1111-111111111111"),
            sampleRuntimeClass("InputCursor"),
            sampleInterface("IElement", "22222222-2222-2222-2222-222222222222"),
            sampleInterface("IElementProtected", "33333333-3333-3333-3333-333333333333").copy(
                isExclusiveTo = true,
                isProjectionInternal = true,
                properties = listOf(
                    WinRTPropertyDefinition("ProtectedCursor", "Sample.Foundation.InputCursor",
                        getterMethodName = "get_ProtectedCursor",
                        setterMethodName = "put_ProtectedCursor",
                        getterMethodRowId = 20,
                        setterMethodRowId = 21,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Element", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IElement",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IElement", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IElementProtected", isProtected = true),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("ProtectedCursor", "Sample.Foundation.InputCursor",
                        getterMethodName = "get_ProtectedCursor",
                        setterMethodName = "put_ProtectedCursor",
                        getterMethodRowId = 20,
                        setterMethodRowId = 21,
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val elementContents = generated.getValue("Element.kt").contents
        val protectedInterfaceContents = generated.getValue("IElementProtected.kt").contents

        protectedInterfaceContents.assertContainsAll(
            "internal interface IElementProtected", "public var protectedCursor: InputCursor",
        )
        assertTrue(elementContents.contains("protected var protectedCursor: InputCursor"))
        for (slot in listOf(6, 7)) {
            val ownerAndSlot = Regex("ComObjectReference = _iElementProtected\\s+val __winrtCallSiteArgument1: Int = $slot\\b")
            assertTrue(elementContents, ownerAndSlot.containsMatchIn(elementContents))
        }
        elementContents.assertExcludesAll("_iElementProtectedProjection", "override var protectedCursor")
    }

    @Test
    fun generator_leaves_winui_application_resource_initialization_to_xaml_pipeline() {
        val model = modelIn("Microsoft.UI.Xaml",
            WinRTTypeDefinition("Microsoft.UI.Xaml", "IApplication", WinRTTypeKind.Interface,
                iid = Guid("11111111-1111-1111-1111-111111111111"),
                methods = listOf(WinRTMethodDefinition("Exit", "Unit", methodRowId = 17)),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "IApplicationInitializationCallbackParams", WinRTTypeKind.Interface,
                iid = Guid("66666666-6666-6666-6666-666666666666"),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "ApplicationInitializationCallbackParams", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Microsoft.UI.Xaml.IApplicationInitializationCallbackParams",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        "Microsoft.UI.Xaml.IApplicationInitializationCallbackParams",
                        isDefault = true,
                    ),
                ),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "ApplicationInitializationCallback", WinRTTypeKind.Delegate,
                iid = Guid("55555555-5555-5555-5555-555555555555"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(WinRTParameterDefinition("p", "Microsoft.UI.Xaml.ApplicationInitializationCallbackParams")),
                        methodRowId = 6,
                    ),
                ),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "IApplicationOverrides", WinRTTypeKind.Interface,
                iid = Guid("22222222-2222-2222-2222-222222222222"),
                isExclusiveTo = true,
                customAttributes = listOf(
                    io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition(
                        typeName = "Windows.Foundation.Metadata.ExclusiveToAttribute",
                        fixedArguments = listOf(
                            io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue.TypeValue(
                                "Microsoft.UI.Xaml.Application",
                            ),
                        ),
                    ),
                ),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "IApplicationFactory", WinRTTypeKind.Interface,
                iid = Guid("33333333-3333-3333-3333-333333333333"),
                methods = listOf(
                    WinRTMethodDefinition("CreateInstance", "Microsoft.UI.Xaml.Application",
                        parameters = listOf(
                            WinRTParameterDefinition("baseInterface", "System.Object"),
                            WinRTParameterDefinition("innerInterface", "System.Object"),
                        ),
                    ),
                ),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "IApplicationStatics", WinRTTypeKind.Interface,
                iid = Guid("44444444-4444-4444-4444-444444444444"),
                methods = listOf(
                    WinRTMethodDefinition("Start", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("callback", "Microsoft.UI.Xaml.ApplicationInitializationCallback"),
                        ),
                    ),
                ),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "Application", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Microsoft.UI.Xaml.IApplication",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IApplication", isDefault = true),
                    WinRTInterfaceImplementationDefinition(
                        "Microsoft.UI.Xaml.IApplicationOverrides",
                        isOverridable = true,
                    ),
                ),
                activation = WinRTActivationShape(
                    factories = listOf(composableFactory("Microsoft.UI.Xaml.IApplicationFactory")),
                    staticInterfaceNames = listOf("Microsoft.UI.Xaml.IApplicationStatics"),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val application = filesByName.getValue("Application.kt").contents
        val applicationOverrides = filesByName.getValue("IApplicationOverrides.kt").contents

        application.assertContainsAll("protected constructor(_inner: IInspectableReference, __winrtWrapper: Unit)")
        application.assertExcludesAll("WinRTWinUIResourceManagerBootstrap", "_winUIResourceManagerRegistration")
        applicationOverrides.assertContainsAll("public interface IApplicationOverrides")
        applicationOverrides.assertExcludesAll("internal interface IApplicationOverrides")
        assertTrue(application, application.contains("public constructor()"))
        val constructor = application.substringAfter("public constructor()").substringBefore("override fun equals")
        assertTrue(constructor, constructor.contains("WinRTAuthoringSupportIntrinsic.ensureInitialized()"))
        val start = application.substringAfter("public fun start(").substringBefore("override fun")
        start.assertExcludesAll(
            "WinRTAuthoringSupportIntrinsic.ensureInitialized()",
            "WinUIXamlProjectionSupportIntrinsic",
        )
        assertTrue(start, start.projectionCallSiteCount() > 0)
        assertTrue(start, start.contains("val __winrtCallSiteArgument2:"))
        val callSiteSupport = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents
        assertTrue(callSiteSupport, callSiteSupport.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertFalse(start, start.contains("createReference().use"))
        assertTrue(application, application.contains("override fun exit()"))
        val exit = application.substringAfter("override fun exit()").substringBefore("override fun")
        assertFalse(exit, exit.contains("WinUIXamlProjectionSupportIntrinsic"))
        assertTrue(exit, exit.projectionCallSiteCount() > 0)
        assertTrue(exit, exit.contains("val __winrtCallSiteResult: Unit"))
    }

    @Test
    fun public_exclusiveto_context_keeps_exclusive_interfaces_public() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "EventRegistrationToken", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("value", "Long")),
                ),
            ),
            namespaceOf("Sample.Component",
                WinRTTypeDefinition("Sample.Component", "IWidgetOverrides", WinRTTypeKind.Interface,
                    iid = Guid("22222222-2222-3333-4444-555555555555"),
                    isExclusiveTo = true,
                    customAttributes = listOf(
                        WinRTCustomAttributeDefinition(
                            typeName = "Windows.Foundation.Metadata.ExclusiveToAttribute",
                            fixedArguments = listOf(WinRTCustomAttributeValue.TypeValue("Sample.Component.Widget")),
                        ),
                    ),
                ),
                WinRTTypeDefinition("Sample.Component", "Widget", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Component.IWidgetOverrides",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition(
                            interfaceName = "Sample.Component.IWidgetOverrides",
                            isDefault = true,
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), publicExclusiveTo = true),
        )
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceSource = filesByName.getValue("IWidgetOverrides.kt").contents

        interfaceSource.assertContainsAll("public interface IWidgetOverrides")
        interfaceSource.assertExcludesAll("internal interface IWidgetOverrides")
    }

    @Test
    fun generator_rejects_events_without_add_remove_accessor_pair_before_rendering() {
        val model = modelIn("Sample.Component",
            WinRTTypeDefinition("Sample.Component", "WidgetChangedHandler", WinRTTypeKind.Delegate,
                iid = Guid("22222222-2222-3333-4444-555555555556"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("sender", "Object"),
                            WinRTParameterDefinition("args", "Object"),
                        ),
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Component", "IWidget", WinRTTypeKind.Interface,
                iid = Guid("22222222-2222-3333-4444-555555555557"),
                methods = listOf(
                    WinRTMethodDefinition("add_Changed", "Windows.Foundation.EventRegistrationToken",
                        parameters = listOf(
                            WinRTParameterDefinition("handler", "Sample.Component.WidgetChangedHandler"),
                        ),
                    ),
                    WinRTMethodDefinition("remove_Changed", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken"),
                        ),
                    ),
                ),
                events = listOf(
                    WinRTEventDefinition(
                        name = "Changed",
                        delegateTypeName = "Sample.Component.WidgetChangedHandler",
                        addMethodName = "add_Changed",
                    ),
                ),
            ),
        )

        val error = runCatching {
            KotlinProjectionGenerator().generate(model)
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error!!.message.orEmpty(), error.message.orEmpty().contains("InvalidEventAccessors"))
        assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("valid add/remove accessor pair"))
    }

    @Test
    fun generator_skips_special_name_accessors_as_ordinary_methods() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("11111111-1111-1111-1111-111111111111"),
            methods = listOf(
                WinRTMethodDefinition("get_Name", "String", isSpecialName = true, methodRowId = 6),
                WinRTMethodDefinition("put_Name", "Unit", parameters = listOf(WinRTParameterDefinition("value", "String")), isSpecialName = true, methodRowId = 7),
                WinRTMethodDefinition("add_Changed", "Windows.Foundation.EventRegistrationToken", parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetChangedHandler")), isSpecialName = true, methodRowId = 8),
                WinRTMethodDefinition("remove_Changed", "Unit", parameters = listOf(WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken")), isSpecialName = true, methodRowId = 9),
                WinRTMethodDefinition("Refresh", "Unit", methodRowId = 10),
            ),
            properties = listOf(
                WinRTPropertyDefinition("Name", "String", getterMethodName = "get_Name", setterMethodName = "put_Name", getterMethodRowId = 6, setterMethodRowId = 7),
            ),
            events = listOf(
                WinRTEventDefinition("Changed", "Sample.Foundation.WidgetChangedHandler", addMethodName = "add_Changed", removeMethodName = "remove_Changed", addMethodRowId = 8, removeMethodRowId = 9),
            ),
        )
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetChangedHandler", WinRTTypeKind.Delegate,
                iid = Guid("33333333-3333-3333-3333-333333333333"),
                methods = listOf(WinRTMethodDefinition("Invoke", "Unit")),
            ),
            contract,
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true)),
                methods = contract.methods,
                properties = contract.properties,
                events = contract.events,
            ),
        )

        val generated = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = generated.getValue("IWidget.kt").contents
        val widgetContents = generated.getValue("Widget.kt").contents

        assertTrue(interfaceContents.contains("fun refresh()"))
        assertTrue(widgetContents.contains("override fun refresh()"))
        assertTrue(interfaceContents.contains("var name: String"))
        assertTrue(widgetContents.contains("override var name: String"))
        assertTrue(interfaceContents.contains("val changed: WinRTEvent<WidgetChangedHandler>"))
        assertTrue(widgetContents.contains("override val changed: WinRTEvent<WidgetChangedHandler>"))
        listOf("get_Name", "put_Name", "add_Changed", "remove_Changed").forEach { accessorName ->
            assertFalse(interfaceContents.contains("fun $accessorName"))
            assertFalse(widgetContents.contains("fun $accessorName"))
        }
        interfaceContents.assertContainsAll(
            "const val NAME_GETTER_SLOT: Int = 6", "const val NAME_SETTER_SLOT: Int = 7",
            "const val CHANGED_ADD_SLOT: Int = 8", "const val CHANGED_REMOVE_SLOT: Int = 9",
            "const val REFRESH_SLOT: Int = 10",
        )
    }

    @Test
    fun generator_binds_struct_and_non_unit_delegate_member_marshaling() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "Point", WinRTTypeKind.Struct,
                fields = listOf(WinRTFieldDefinition("X", "Single"), WinRTFieldDefinition("Y", "Single")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("33333333-3333-3333-3333-333333333333"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Boolean",
                        parameters = listOf(WinRTParameterDefinition("value", "String")),
                    ),
                ),
            ),
            sampleWidgetInterface("11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(
                    WinRTMethodDefinition(name = "location", returnTypeName = "Sample.Foundation.Point", methodRowId = 10),
                    WinRTMethodDefinition("setHandler", "Unit",
                        parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetHandler")),
                        methodRowId = 11,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                methods = listOf(
                    WinRTMethodDefinition(name = "location", returnTypeName = "Sample.Foundation.Point"),
                    WinRTMethodDefinition("setHandler", "Unit",
                        parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetHandler")),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("IWidget.kt").contents
        val pointContents = filesByName.getValue("Point.kt").contents
        val callSiteSupport = filesByName["WinRTModulePlatformAbiCall.kt"]?.contents.orEmpty()

        widgetContents.assertContainsAll("fun location(): Point", "fun setHandler(handler: WidgetHandler?)")
        assertTrue(widgetContents, widgetContents.projectionCallSiteCount() >= 2)
        widgetContents.assertContainsAll(
            "val __winrtCallSiteResult: Point", "val __winrtCallSiteArgument2: WidgetHandler",
        )
        assertTrue(pointContents, pointContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        callSiteSupport.assertExcludesAll(
            "name = \"sample.foundation.Point\"", "Point.Metadata.fromAbi",
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER",
        )
        widgetContents.assertExcludesAll(
            "fun location(): Point = error(\"WinRT ABI binding is unavailable\")",
            "fun setHandler(handler: WidgetHandler?) = error(\"WinRT ABI binding is unavailable\")",
        )
    }

    @Test
    fun generator_binds_guid_and_struct_delegate_abi_shapes() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "Point", WinRTTypeKind.Struct,
                fields = listOf(WinRTFieldDefinition("X", "Single"), WinRTFieldDefinition("Y", "Single")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "TransformHandler", WinRTTypeKind.Delegate,
                iid = Guid("33333333-3333-3333-3333-333333333333"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Sample.Foundation.Point",
                        parameters = listOf(
                            WinRTParameterDefinition("id", "System.Guid"),
                            WinRTParameterDefinition("point", "Sample.Foundation.Point"),
                        ),
                    ),
                ),
            ),
            sampleInterface("ITransformer", "11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(
                    WinRTMethodDefinition("setTransform", "Unit",
                        parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.TransformHandler")),
                        methodRowId = 10,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Transformer", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.ITransformer",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.ITransformer", isDefault = true),
                ),
                methods = listOf(
                    WinRTMethodDefinition("setTransform", "Unit",
                        parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.TransformHandler")),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val pointContents = filesByName.getValue("Point.kt").contents
        val delegateContents = filesByName.getValue("TransformHandler.kt").contents
        val transformerContents = filesByName.getValue("ITransformer.kt").contents
        val callSiteSupport = filesByName["WinRTModulePlatformAbiCall.kt"]?.contents.orEmpty()

        pointContents.assertContainsAll(
            "WinRTValueBoxingRegistration.registerPackedStruct(",
            "Point::class", "\"Sample.Foundation.Point\"", "\"struct(Sample.Foundation.Point;f4;f4)\"",
            "emptyArray<Point>()::class",
        )
        pointContents.assertExcludesAll("internal fun register()")
        delegateContents.assertContainsAll(
            "WinRTDelegateValueKind.GUID", "WinRTDelegateValueKind.STRUCT",
            "parameterStructAdapters = listOf(null, Point.Metadata)",
            "returnStructAdapter = Point.Metadata",
            "operator fun invoke(id: Guid, point: Point): Point",
        )
        assertTrue(delegateContents, delegateContents.projectionCallSiteCount() > 0)
        delegateContents.assertContainsAll(
            "WinRTDelegateVftblSlots.Invoke", "val __winrtCallSiteArgument2: Guid = id",
            "val __winrtCallSiteArgument3: Point = point", "val __winrtCallSiteResult: Point",
        )
        delegateContents.assertExcludesAll(".invoke(listOf(")
        assertTrue(transformerContents, transformerContents.projectionCallSiteCount() > 0)
        assertTrue(transformerContents, transformerContents.contains("val __winrtCallSiteArgument2: TransformHandler"))
        callSiteSupport.assertExcludesAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER",
        )
        assertFalse(transformerContents.contains("fun setTransform(handler: TransformHandler) = error(\"WinRT ABI binding is unavailable\")"))
    }

    @Test
    fun generator_binds_runtime_mapped_windows_foundation_struct_getters_and_setters() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "Point", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("X", "Single"), WinRTFieldDefinition("Y", "Single")),
                ),
            ),
            namespaceOf("Sample.Graphics",
                WinRTTypeDefinition("Sample.Graphics", "IAdvancedColorInfo", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555555"),
                    properties = listOf(
                        WinRTPropertyDefinition("RedPrimary", "Windows.Foundation.Point",
                            getterMethodName = "get_RedPrimary",
                            getterMethodRowId = 10,
                            setterMethodName = "put_RedPrimary",
                            setterMethodRowId = 11,
                        ),
                    ),
                ),
                WinRTTypeDefinition("Sample.Graphics", "AdvancedColorInfo", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Graphics.IAdvancedColorInfo",
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            "Sample.Graphics.IAdvancedColorInfo",
                            isDefault = true,
                        ),
                    ),
                    properties = listOf(
                        WinRTPropertyDefinition("RedPrimary", "Windows.Foundation.Point",
                            getterMethodName = "get_RedPrimary",
                            setterMethodName = "put_RedPrimary",
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("AdvancedColorInfo.kt").contents

        assertTrue(contents, contents.contains("override var redPrimary: Point"))
        assertTrue(contents, contents.memberBody("override var redPrimary").contains("_defaultInterface"))
        val support = filesByName.combinedContents()
        assertEquals(2, contents.projectionCallSiteCount())
        assertTrue(support, support.normalizedSource().contains("val __winrtCallSiteResult: Point ="))
        assertTrue(support, support.contains("val __winrtCallSiteArgument2: Point = value"))
        assertTrue(filesByName.containsKey("Point.kt"))
    }

    @Test
    fun generator_uses_enum_underlying_type_for_native_struct_fields() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetMode", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.UInt16,
                enumMembers = listOf(WinRTEnumMemberDefinition("Off", 0u), WinRTEnumMemberDefinition("On", 1u)),
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetState", WinRTTypeKind.Struct,
                fields = listOf(
                    WinRTFieldDefinition("Mode", "Sample.Foundation.WidgetMode"),
                    WinRTFieldDefinition("Generation", "UInt32"),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val mode = filesByName.getValue("WidgetMode.kt").contents
        val state = filesByName.getValue("WidgetState.kt").contents.normalizedSource()

        mode.assertContainsAll(
            "public value class WidgetMode", "public val abiValue: UShort", "public fun fromAbi(",
            "UShort): WidgetMode",
        )
        state.assertContainsAll(
            "NativeStructField(\"mode\", 4, 2)",
            "\"struct(Sample.Foundation.WidgetState;u4;enum(Sample.Foundation.WidgetMode;i4))\"",
            "WidgetMode.Metadata.fromAbi(PlatformAbi.readInt16(PlatformAbi.slice(source, 4, 2)).toUShort())",
            "PlatformAbi.writeInt16(PlatformAbi.slice(destination, 4, 2),",
            "WidgetMode.Metadata.toAbi(value.mode).toShort())",
        )
    }

    @Test
    fun generator_binds_non_blittable_struct_abi_helpers() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "NamedValue", WinRTTypeKind.Struct,
                fields = listOf(
                    WinRTFieldDefinition("Id", "Int32"),
                    WinRTFieldDefinition("Name", "String"),
                    WinRTFieldDefinition("Value", "System.Object"),
                ),
            ),
            sampleInterface("IRecordSource", "11111111-2222-3333-4444-555555555556").copy(
                methods = listOf(
                    WinRTMethodDefinition("current", "Sample.Foundation.NamedValue", methodRowId = 6),
                    WinRTMethodDefinition("setCurrent", "Unit",
                        parameters = listOf(WinRTParameterDefinition("value", "Sample.Foundation.NamedValue")),
                        methodRowId = 7,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "RecordSource", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IRecordSource",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IRecordSource", isDefault = true),
                ),
                methods = listOf(
                    WinRTMethodDefinition("current", "Sample.Foundation.NamedValue"),
                    WinRTMethodDefinition("setCurrent", "Unit",
                        parameters = listOf(WinRTParameterDefinition("value", "Sample.Foundation.NamedValue")),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val namedValue = filesByName.getValue("NamedValue.kt").contents.normalizedSource()
        val recordSource = filesByName.getValue("RecordSource.kt").contents

        namedValue.assertContainsAll(
            "NativeStructField(\"name\", 8, 8)", "NativeStructField(\"value\", 16, 8)",
            "\"struct(Sample.Foundation.NamedValue;i4;string;cinterface(IInspectable))\"",
            "NativeStringMarshaller.fromAbi(",
            "PlatformAbi.readPointer(PlatformAbi.slice(source, 8, 8))",
            "PlatformAbi.writePointer(", "PlatformAbi.slice(destination, 8, 8)",
            "NativeStringMarshaller.toOwnedAbi(value.name)", ".asRawComPtr()",
            "preventReleaseOnDispose = true",
            "IInspectableReference(it.acquireOwnedPointer(), IID.IInspectable)",
            "disposeComAbi(PlatformAbi.readPointer(PlatformAbi.slice(source, 16, 8)))",
        )
        namedValue.assertExcludesAll("HString")
        assertTrue(recordSource, recordSource.memberBody("override fun current").contains("_defaultInterface"))
        assertTrue(recordSource, recordSource.memberBody("override fun setCurrent").contains("_defaultInterface"))
        val support = filesByName.combinedContents()
        assertEquals(2, recordSource.projectionCallSiteCount())
        assertTrue(support, support.normalizedSource().contains("val __winrtCallSiteResult: NamedValue ="))
        assertTrue(support, support.contains("val __winrtCallSiteArgument2: NamedValue = value"))
    }

    @Test
    fun generator_binds_unit_delegate_parameters_for_methods_and_events() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("11111111-1111-1111-1111-111111111111"),
            methods = listOf(
                WinRTMethodDefinition("setHandler", "Unit",
                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetHandler")),
                    methodRowId = 10,
                ),
            ),
            events = listOf(
                WinRTEventDefinition(
                    name = "Updated",
                    delegateTypeName = "Sample.Foundation.WidgetHandler",
                    addMethodRowId = 11,
                    removeMethodRowId = 12,
                ),
            ),
        )
        val model = modelIn("Sample.Foundation",
            contract,
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                methods = listOf(
                    WinRTMethodDefinition("setHandler", "Unit",
                        parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetHandler")),
                    ),
                ),
                events = contract.events,
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("22222222-2222-2222-2222-222222222222"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(WinRTParameterDefinition("value", "String")),
                    ),
                ),
            ),
        )

        val generatedFiles = KotlinProjectionGenerator().generate(model)
        val filesByName = generatedFiles.associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName
            .getValue("IWidget.kt")
            .contents
        val callSiteSupport = generatedFiles.singleOrNull { generated ->
            generated.relativePath.endsWith("/WinRTModulePlatformAbiCall.kt")
        }?.contents.orEmpty()

        widgetContents.assertContainsAll(
            "fun setHandler(handler: WidgetHandler?)",
            "fun addUpdated(handler: WidgetHandler?): EventRegistrationToken",
        )
        assertEquals(1, widgetContents.projectionCallSiteCount())
        assertTrue(
            widgetContents,
            widgetContents.normalizedSource().contains("val __winrtCallSiteArgument2: WidgetHandler? = handler"),
        )
        assertEquals(0, callSiteSupport.projectionCallSiteCount())
        callSiteSupport.assertExcludesAll("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER", "codec_create_")
        widgetContents.assertExcludesAll(
            "__handlerHandle.createReference().use { __handlerAbi ->",
            "fun setHandler(handler: WidgetHandler?) = error(\"WinRT ABI binding is unavailable\")",
            "fun addUpdated(handler: WidgetHandler?): EventRegistrationToken = error(\"WinRT ABI binding is unavailable\")",
        )
    }

    @Test
    fun generator_projects_delegate_from_abi_wrappers_and_delegate_returns() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(
                    WinRTMethodDefinition("getHandler", "Sample.Foundation.WidgetHandler",
                        methodRowId = 10,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                methods = listOf(WinRTMethodDefinition("getHandler", "Sample.Foundation.WidgetHandler")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("22222222-2222-2222-2222-222222222222"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Boolean",
                        parameters = listOf(WinRTParameterDefinition("value", "String")),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val delegateContents = filesByName.getValue("WidgetHandler.kt").contents
        val callSiteSupport = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        delegateContents.assertContainsAll(
            "val DESCRIPTOR: WinRTDelegateDescriptor",
            "WinRTValueBoxingRegistration.registerDelegate(WidgetHandler::class, DESCRIPTOR) { fromAbi(it)",
            "const val TYPE_NAME: String = \"Sample.Foundation.WidgetHandler\"",
            "val TYPE_HANDLE: WinRTTypeHandle = WinRTTypeHandle(TYPE_NAME, DESCRIPTOR.interfaceId)",
            "ComWrappersSupport.createRcwForOwnedDelegateResult(",
            "factory = RCW_FACTORY", "private val RCW_FACTORY:",
            "WinRTGeneratedDelegateReference(reference), WidgetHandler",
            "override val primaryTypeHandle: WinRTTypeHandle get() = TYPE_HANDLE",
            "override fun invoke(", "): Boolean",
        )
        delegateContents.assertExcludesAll(
            "handleFactoryProperty", "::createRcw", "::fromAbi", "::NativeReference", "WinRTDelegateReference.fromOwnedReference(",
            "override val nativeObject",
        )
        assertTrue(delegateContents, delegateContents.projectionCallSiteCount() > 0)
        delegateContents.assertContainsAll("WinRTDelegateVftblSlots.Invoke", "val __winrtCallSiteResult: Boolean")
        delegateContents.assertExcludesAll(".invoke(listOf(")
        assertTrue(callSiteSupport, callSiteSupport.contains("consumesOwnedAbi = true"))
        assertTrue(widgetContents, widgetContents.memberBody("override fun getHandler").contains("_defaultInterface"))
        assertTrue(callSiteSupport, callSiteSupport.contains("WidgetHandler.Metadata.fromAbi("))
        assertFalse(widgetContents.contains("fun getHandler(): WidgetHandler = error(\"WinRT ABI binding is unavailable\")"))
    }

    @Test
    fun generator_keeps_zero_parameter_delegate_return_expression_attached_to_return() {
        // Mirrors .cswinrt/src/cswinrt/code_writers.h delegate invocation: a non-void result is
        // returned from the one generated ABI call even when formatting wraps a long call owner.
        val model = modelIn("Microsoft.UI.Xaml",
            WinRTTypeDefinition("Microsoft.UI.Xaml", "CreateDefaultValueCallback", WinRTTypeKind.Delegate,
                iid = Guid("22222222-2222-2222-2222-222222222222"),
                methods = listOf(WinRTMethodDefinition("Invoke", "System.Object", parameters = emptyList())),
            ),
        )

        val contents = KotlinProjectionGenerator(supportOwnerIdentity = "windows-app-sdk.dll")
            .generate(model)
            .single { it.relativePath.substringAfterLast('/') == "CreateDefaultValueCallback.kt" }
            .contents

        contents.assertContainsAll("override fun invoke(): Any?", "return __winrtCallSiteResult")
        assertFalse(
            contents,
            Regex("""return[ \t]*\R""").containsMatchIn(contents),
        )
    }

    @Test
    fun generator_uses_static_inbound_entry_for_zero_parameter_scalar_delegate() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "ScalarHandler", WinRTTypeKind.Delegate,
                iid = Guid("33333333-3333-3333-3333-333333333333"),
                methods = listOf(WinRTMethodDefinition("Invoke", "Int", parameters = emptyList())),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .single { it.relativePath.substringAfterLast('/') == "ScalarHandler.kt" }
            .contents

        contents.assertContainsAll(
            "prepareDelegateStatic(", "Metadata.CCW_FACTORY.create(this)",
            "handleFactoryProperty = \"CCW_FACTORY\"",
        )
        assertTrue(
            contents,
            contents.contains("@WinRTProjectionInboundCallSite(returnAbiType = \"kotlin.Int\")"),
        )
        assertTrue(
            contents,
            Regex("private fun invokeWinRTDelegate_.*\\(target: ScalarHandler\\): Int")
                .containsMatchIn(contents),
        )
        contents.assertContainsAll("winRTProjectionInboundEntryPoint(::invokeWinRTDelegate_")
        contents.assertExcludesAll("createDelegate(\n      descriptor = Metadata.DESCRIPTOR")
    }

    @Test
    fun generator_limits_static_inbound_to_scalar_inputs_and_scalar_or_unit_results() {
        val namespace = "Sample.Foundation"
        fun delegate(
            name: String,
            returnTypeName: String,
            parameters: List<WinRTParameterDefinition> = emptyList(),
        ) =
            WinRTTypeDefinition(
                namespace = namespace,
                name = name,
                kind = WinRTTypeKind.Delegate,
                iid = Guid("33333333-3333-3333-3333-${name.hashCode().toUInt().toString(16).padStart(12, '0')}"),
                methods = listOf(
                    WinRTMethodDefinition(name = "Invoke", returnTypeName = returnTypeName, parameters = parameters),
                ),
            )
        val model = modelOf(
            WinRTNamespace(
                name = namespace,
                types = listOf(
                    WinRTTypeDefinition(
                        namespace = namespace,
                        name = "Point",
                        kind = WinRTTypeKind.Struct,
                        fields = listOf(WinRTFieldDefinition("X", "Single"), WinRTFieldDefinition("Y", "Single")),
                    ),
                    WinRTTypeDefinition(
                        namespace = namespace,
                        name = "Status",
                        kind = WinRTTypeKind.Enum,
                        enumUnderlyingType = WinRTIntegralType.Int32,
                        enumMembers = listOf(WinRTEnumMemberDefinition("Ready", 0uL)),
                    ),
                    delegate("BooleanHandler", "Boolean"),
                    delegate("LongHandler", "Long"),
                    delegate("UnitHandler", "Unit"),
                    delegate("StringHandler", "String"),
                    delegate(
                        "ParameterizedHandler",
                        "Int",
                        listOf(WinRTParameterDefinition("value", "Int")),
                    ),
                    delegate("StructHandler", "${namespace}.Point"),
                    delegate("EnumHandler", "${namespace}.Status"),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }

        listOf("BooleanHandler.kt", "LongHandler.kt", "UnitHandler.kt", "ParameterizedHandler.kt").forEach { fileName ->
            val contents = filesByName.getValue(fileName).contents
            contents.assertContainsAll(
                "prepareDelegateStatic(",
                "winRTProjectionInboundEntryPoint(::invokeWinRTDelegate_",
            )
        }
        listOf("StringHandler.kt", "StructHandler.kt", "EnumHandler.kt").forEach { fileName ->
            val contents = filesByName.getValue(fileName).contents
            contents.assertContainsAll("createDelegate(")
            contents.assertExcludesAll(
                "prepareDelegateStatic(",
                "winRTProjectionInboundEntryPoint(::invokeWinRTDelegate_",
            )
        }
    }

    @Test
    fun generator_decodes_delegate_runtime_class_callback_parameters_as_inspectable_references() {
        // Mirrors .cswinrt/src/cswinrt/code_writers.h write_abi_delegate -> write_managed_method_call:
        // ABI delegate parameters are marshaled according to their signature before invoking the projected delegate.
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "TappedEventHandler", WinRTTypeKind.Delegate,
                iid = Guid("22222222-2222-2222-2222-222222222222"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("sender", "System.Object"),
                            WinRTParameterDefinition("args", "Sample.Foundation.TappedRoutedEventArgs"),
                        ),
                    ),
                ),
            ),
            sampleRuntimeClass("TappedRoutedEventArgs"),
            sampleInterface("ITappedRoutedEventArgs", "11111111-1111-1111-1111-111111111111"),
        )

        val contents = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.substringAfterLast('/') == "TappedEventHandler.kt" }
            .contents

        assertTrue(contents.contains("listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.IINSPECTABLE)"))
        assertTrue(contents, contents.normalizedSource().contains("if (__args[1] == null) null else TappedRoutedEventArgs.Metadata.wrap(__args[1] as IInspectableReference)"))
        contents.assertContainsAll("TappedRoutedEventArgs.Metadata.wrap(__args[1] as IInspectableReference)")
        contents.assertExcludesAll(
            "(__args[0] as IUnknownReference).asInspectable()",
            "TappedRoutedEventArgs.Metadata.wrap((__args[1] as IUnknownReference).asInspectable())",
        )
    }

    @Test
    fun generator_binds_delegate_mapped_collection_and_uint8_array_parameters() {
        // Mirrors .cswinrt/src/cswinrt/code_writers.h delegate ABI marshaling: WinRT collection
        // parameters stay interface pointers, while arrays expand to their ABI length/data pair.
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "TokenizingHandler", WinRTTypeKind.Delegate,
                iid = Guid("22222222-2222-2222-2222-222222222222"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("tokens", "Windows.Foundation.Collections.IIterable<String>"),
                            WinRTParameterDefinition("payload", "Array<UByte>"),
                        ),
                    ),
                ),
            ),
            sampleInterface("ITokenizer", "11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(
                    WinRTMethodDefinition("setHandler", "Unit",
                        parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.TokenizingHandler")),
                        methodRowId = 10,
                    ),
                    WinRTMethodDefinition("readBytes", "Unit",
                        parameters = listOf(WinRTParameterDefinition("buffer", "Array<UByte>", isOutParameter = true)),
                        methodRowId = 11,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Tokenizer", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.ITokenizer",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.ITokenizer", isDefault = true),
                ),
                methods = listOf(
                    WinRTMethodDefinition("setHandler", "Unit",
                        parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.TokenizingHandler")),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val delegateContents = filesByName.getValue("TokenizingHandler.kt").contents
        val tokenizerContents = filesByName.getValue("ITokenizer.kt").contents
        val callSiteSupport = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(delegateContents, delegateContents.contains("operator fun invoke(tokens: Iterable<String>?, payload: Array<UByte>)"))
        callSiteSupport.assertContainsAll("WinRTAbiArray.allocateInput(__length, 1, 1)", "__abi.copyUInt8To(__value)")
        delegateContents.assertContainsAll("WinRTDelegateValueKind.IUNKNOWN", "WinRTDelegateValueKind.UINT8_ARRAY")
        assertTrue(delegateContents, delegateContents.projectionCallSiteCount() > 0)
        delegateContents.assertContainsAll(
            "WinRTDelegateVftblSlots.Invoke",
            "val __winrtCallSiteArgument2: Iterable<String>? = tokens",
            "val __winrtCallSiteArgument3: Array<UByte> = payload",
            "direction = WinRTCallSiteParameterDirection.PASS_ARRAY",
        )
        delegateContents.assertExcludesAll(".invoke(listOf(")
        assertTrue(tokenizerContents, tokenizerContents.projectionCallSiteCount() > 0)
        assertTrue(tokenizerContents, tokenizerContents.contains("val __winrtCallSiteArgument2: TokenizingHandler"))
        callSiteSupport.assertContainsAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER",
        )
        assertFalse(tokenizerContents, tokenizerContents.contains("fun setHandler(handler: TokenizingHandler) = error(\"WinRT ABI binding is unavailable\")"))
    }

    @Test
    fun generator_binds_delegate_generic_parameter_arguments_and_returns() {
        // Mirrors .cswinrt generic parameter ABI behavior: a bare T parameter is marshaled as
        // inspectable object ABI, not rejected just because it is not wrapped in a collection.
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "GenericHandler", WinRTTypeKind.Delegate,
                iid = Guid("22222222-2222-2222-2222-222222222222"),
                genericParameterCount = 1,
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "T0",
                        parameters = listOf(WinRTParameterDefinition("value", "T0")),
                    ),
                ),
            ),
            sampleInterface("IGenericHandlerSource", "11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(
                    WinRTMethodDefinition("setHandler", "Unit",
                        parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.GenericHandler<String>")),
                        methodRowId = 10,
                    ),
                    WinRTMethodDefinition("getHandler", "Sample.Foundation.GenericHandler<String>",
                        methodRowId = 11,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "GenericHandlerSource", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IGenericHandlerSource",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IGenericHandlerSource", isDefault = true),
                ),
                methods = listOf(
                    WinRTMethodDefinition("setHandler", "Unit",
                        parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.GenericHandler<String>")),
                    ),
                    WinRTMethodDefinition("getHandler", "Sample.Foundation.GenericHandler<String>"),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val delegateContents = filesByName.getValue("GenericHandler.kt").contents
        val sourceContents = filesByName.getValue("IGenericHandlerSource.kt").contents
        val callSiteSupport = filesByName["WinRTModulePlatformAbiCall.kt"]?.contents.orEmpty()

        delegateContents.assertContainsAll(
            "public fun interface GenericHandler<T0>", "public operator fun invoke(`value`: T0): T0",
            "listOf(WinRTDelegateValueKind.OBJECT)", "returnKind = WinRTDelegateValueKind.OBJECT",
            "return this.nativeObject.invoke(listOf(value)) as T0",
            "interfaceId: Guid",
            "ComWrappersSupport.createRcwForOwnedComObject(",
            "factory = RCW_FACTORY", "createRcw<Any?>(reference, typeHandle)",
        )
        delegateContents.assertExcludesAll("factory = { reference, typeHandle")
        assertTrue(delegateContents, delegateContents.normalizedSource().contains("WinRTDelegateReference.fromOwnedReference(reference, DESCRIPTOR)"))
        assertTrue(sourceContents, sourceContents.projectionCallSiteCount() > 0)
        assertTrue(sourceContents, sourceContents.contains("val __winrtCallSiteArgument2: GenericHandler<String>"))
        assertFalse(callSiteSupport, callSiteSupport.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        val closedIid = ParameterizedInterfaceId.createFromSignature("pinterface({22222222-2222-2222-2222-222222222222};string)")
        assertTrue(
            callSiteSupport,
            callSiteSupport.normalizedSource().contains("GenericHandler.Metadata.fromAbi<String>(__abi, Guid(\"$closedIid\"))"),
        )
        assertFalse(sourceContents, sourceContents.contains("fun setHandler(handler: GenericHandler<String>) = error(\"WinRT ABI binding is unavailable\")"))
    }

    @Test
    fun generator_rejects_generic_delegate_argument_without_renderable_iid_signature_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "GenericHandler", WinRTTypeKind.Delegate,
                iid = Guid("22222222-2222-2222-2222-222222222224"),
                genericParameterCount = 1,
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(WinRTParameterDefinition("value", "T0")),
                    ),
                ),
            ),
            sampleInterface("IGenericHandlerSource", "11111111-1111-1111-1111-111111111113").copy(
                methods = listOf(
                    WinRTMethodDefinition("setHandler", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("handler", "Sample.Foundation.GenericHandler<Sample.Foundation.WidgetHandler>"),
                        ),
                        methodRowId = 10,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IGenericHandlerSource ABI binding SETHANDLER_SLOT parameter handler delegate Sample.Foundation.GenericHandler generic arguments to have renderable WinRT type signatures before projection rendering.",
        )
    }

    @Test
    fun generator_rejects_delegates_without_a_single_invoke_method() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(error!!.message.orEmpty().contains("must expose exactly one Invoke method"))
    }

    @Test
    fun generator_accepts_winmd_delegate_constructor_method_alongside_invoke() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555555"),
                methods = listOf(
                    WinRTMethodDefinition(".ctor", "Unit",
                        isSpecialName = true,
                        isRuntimeSpecialName = true,
                    ),
                    WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .single { it.relativePath.endsWith("WidgetHandler.kt") }
            .contents

        contents.assertContainsAll("public fun interface WidgetHandler", "public operator fun invoke()")
        contents.assertExcludesAll(".ctor")
    }

    @Test
    fun generator_keeps_delegate_invoke_members_referencing_namespace_excluded_dependencies() {
        val model = modelOf(
            namespaceOf("Microsoft.UI.Xaml",
                WinRTTypeDefinition("Microsoft.UI.Xaml", "WidgetHandler", WinRTTypeKind.Delegate,
                    iid = Guid("11111111-2222-3333-4444-555555555555"),
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "Unit",
                            parameters = listOf(
                                WinRTParameterDefinition("sender", "Object"),
                                WinRTParameterDefinition("e", "Windows.Foundation.IInspectable"),
                            ),
                        ),
                    ),
                ),
            ),
            namespaceOf("Windows.Foundation",
                foundationInterface("IInspectable", "af86e2e0-b12d-4c6a-9c5a-d7aa65101e90"),
            ),
        )

        val files = KotlinProjectionGenerator(
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), exclude = setOf("Windows")),
        ).generate(model)

        assertTrue(files.any { it.relativePath.endsWith("WidgetHandler.kt") })
    }

    @Test
    fun generator_rejects_delegate_without_iid_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
            ),
        )

        assertProjectionRejected(model,
            "requires delegate Sample.Foundation.WidgetHandler Invoke to carry metadata IID before projection rendering",
        )
    }

    @Test
    fun generator_rejects_delegate_invoke_unsupported_return_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555555"),
                methods = listOf(WinRTMethodDefinition("Invoke", "Sample.Foundation.NativeHandle")),
            ),
        )

        assertProjectionRejected(model,
            "requires delegate Sample.Foundation.WidgetHandler ABI binding Invoke return to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)",
        )
    }

    @Test
    fun generator_rejects_delegate_invoke_unsupported_array_parameter_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555555"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(WinRTParameterDefinition("values", "Array<Int>")),
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires delegate Sample.Foundation.WidgetHandler ABI binding Invoke parameter values delegate array Array to use supported delegate array ABI metadata before projection rendering; found Array(Int32)",
        )
    }

    @Test
    fun generator_emits_interface_local_abi_slots_after_iinspectable() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IWidgetBase", "11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(WinRTMethodDefinition(name = "ping", returnTypeName = "Unit", methodRowId = 10)),
            ),
            sampleWidgetInterface("22222222-2222-2222-2222-222222222222").copy(
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetBase"),
                ),
                properties = listOf(
                    WinRTPropertyDefinition(name = "Title", typeName = "String", getterMethodName = "get_Title", getterMethodRowId = 20),
                ),
                events = listOf(
                    WinRTEventDefinition(name = "Updated", delegateTypeName = "Sample.Foundation.WidgetHandler", addMethodRowId = 21, removeMethodRowId = 22),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("33333333-3333-3333-3333-333333333333"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(WinRTParameterDefinition("value", "String")),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val baseContents = filesByName.getValue("IWidgetBase.kt").contents
        val widgetContents = filesByName.getValue("IWidget.kt").contents

        assertTrue(baseContents.contains("const val PING_SLOT: Int = 6"))
        widgetContents.assertContainsAll(
            "const val TITLE_GETTER_SLOT: Int = 6", "const val UPDATED_ADD_SLOT: Int = 7",
            "const val UPDATED_REMOVE_SLOT: Int = 8",
        )
    }

    @Test
    fun renderer_resolves_cross_namespace_projection_supertypes() {
        val model = modelOf(
            namespaceOf("Sample.Foundation",
                sampleInterface("IWidgetBase", "11111111-1111-1111-1111-111111111111"),
            ),
            namespaceOf("Sample.UI",
                WinRTTypeDefinition("Sample.UI", "IWidgetView", WinRTTypeKind.Interface,
                    iid = Guid("22222222-2222-2222-2222-222222222222"),
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Sample.Foundation.IWidgetBase",
                        ),
                    ),
                ),
                WinRTTypeDefinition("Sample.UI", "WidgetView", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Foundation.IWidgetBase",
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }

        val interfaceContents = filesByName.getValue("IWidgetView.kt").contents
        val classContents = filesByName.getValue("WidgetView.kt").contents

        interfaceContents.assertContainsAll(
            "import sample.foundation.IWidgetBase", "interface IWidgetView : IWidgetBase",
        )
        classContents.assertContainsAll(
            "import sample.foundation.IWidgetBase", "class WidgetView protected constructor(", "IWidgetBase {",
        )
    }

    @Test
    fun renderer_uses_specialized_attribute_shell_builder() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetAttribute", WinRTTypeKind.RuntimeClass,
                isAttributeType = true,
                isSealedType = true,
                methods = listOf(
                    WinRTMethodDefinition(".ctor", "Unit",
                        isRuntimeSpecialName = true,
                        parameters = listOf(
                            WinRTParameterDefinition("name", "String"),
                            WinRTParameterDefinition("version", "UInt32"),
                            WinRTParameterDefinition("aliasCode", "Char16"),
                        ),
                    ),
                ),
                fields = listOf(
                    WinRTFieldDefinition("Category", "String"),
                    WinRTFieldDefinition("Enabled", "Boolean"),
                    WinRTFieldDefinition("Priority", "System.Int32"),
                    WinRTFieldDefinition("Ratio", "System.Single"),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("SourceType", "System.Type", getterMethodName = "get_SourceType"),
                    WinRTPropertyDefinition("AliasType", "Type", getterMethodName = "get_AliasType"),
                ),
            ),
        )

        val file = KotlinProjectionGenerator().generate(model).single()

        file.contents.assertContainsAll(
            "public annotation class WidgetAttribute", "val name: String", "val version: Long",
            "val aliasCode: Char", "val Category: String = \"\"", "val Enabled: Boolean = false",
            "val Priority: Long = 0L", "val Ratio: Float = 0.0f", "val SourceType: KClass<*> = Any::class",
            "val AliasType: KClass<*> = Any::class", "attribute WinRT class shell",
        )
    }

    @Test
    fun generator_emits_custom_winrt_attribute_annotations_with_constructor_and_named_values() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetAttribute", WinRTTypeKind.RuntimeClass,
                isAttributeType = true,
                methods = listOf(
                    WinRTMethodDefinition(".ctor", "Unit",
                        isRuntimeSpecialName = true,
                        parameters = listOf(
                            WinRTParameterDefinition("name", "String"),
                            WinRTParameterDefinition("version", "UInt32"),
                        ),
                    ),
                ),
                fields = listOf(WinRTFieldDefinition("Category", "String")),
            ),
            sampleWidgetInterface().copy(
                customAttributes = listOf(
                    WinRTCustomAttributeDefinition(
                        typeName = "Sample.Foundation.WidgetAttribute",
                        fixedArguments = listOf(
                            WinRTCustomAttributeValue.StringValue("alpha"),
                            WinRTCustomAttributeValue.IntegralValue(7),
                        ),
                        namedArguments = listOf(
                            WinRTCustomAttributeNamedArgument(
                                name = "Category",
                                value = WinRTCustomAttributeValue.StringValue("ui"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val attributeContents = files.getValue("WidgetAttribute.kt").contents
        val interfaceContents = files.getValue("IWidget.kt").contents

        attributeContents.assertContainsAll(
            "public annotation class WidgetAttribute(", "val name: String", "val version: Long",
            "val Category: String = \"\"",
        )
        interfaceContents.assertContainsAll("@WidgetAttribute(", "\"alpha\"", "7L", "Category = \"ui\"")
    }

    @Test
    fun planner_treats_split_metadata_winrt_interface_references_as_projected_interfaces() {
        val binding = KotlinProjectionPlanner().classifyAbiTypeBinding(
            typeName = "Windows.Graphics.IGeometrySource2D",
            currentNamespace = "Microsoft.UI.Composition",
            typesByQualifiedName = emptyMap(),
        )

        assertEquals(KotlinProjectionAbiValueKind.ProjectedInterface, binding.kind)
        assertEquals("Windows.Graphics.IGeometrySource2D", binding.resolvedTypeName)
    }

    @Test
    fun planner_and_renderer_classify_void_type_aliases_as_unit_abi() {
        val planner = KotlinProjectionPlanner()
        val renderer = KotlinProjectionRenderer()

        listOf("Unit", "Void", "System.Void").forEach { voidTypeName ->
            val plannedBinding = planner.classifyAbiTypeBinding(
                typeName = voidTypeName,
                currentNamespace = "Sample.Foundation",
                typesByQualifiedName = emptyMap(),
            )
            val renderedBinding = renderer.renderAbiTypeBinding(voidTypeName)

            assertEquals(KotlinProjectionAbiValueKind.Unit, plannedBinding.kind)
            assertEquals(KotlinProjectionAbiValueKind.Unit, renderedBinding.kind)
        }
    }

    @Test
    fun planner_renderer_and_native_struct_helpers_classify_guid_aliases_as_guid_abi() {
        val planner = KotlinProjectionPlanner()
        val renderer = KotlinProjectionRenderer()

        listOf("Guid", "System.Guid").forEach { guidTypeName ->
            val plannedBinding = planner.classifyAbiTypeBinding(
                typeName = guidTypeName,
                currentNamespace = "Sample.Foundation",
                typesByQualifiedName = emptyMap(),
            )
            val renderedBinding = renderer.renderAbiTypeBinding(guidTypeName)

            assertEquals(KotlinProjectionAbiValueKind.GuidValue, plannedBinding.kind)
            assertEquals(KotlinProjectionAbiValueKind.GuidValue, renderedBinding.kind)
            assertEquals(GUID_CLASS_NAME, renderer.resolveTypeName(guidTypeName))
            assertEquals("GUID", renderer.nativeStructScalarKind(guidTypeName))
        }
    }

    @Test
    fun planner_renderer_and_type_resolver_use_metadata_fundamental_aliases() {
        val planner = KotlinProjectionPlanner()
        val renderer = KotlinProjectionRenderer()

        listOf(
            Triple("System.Int32", KotlinProjectionAbiValueKind.Int32, Int::class.asClassName()),
            Triple("Int8", KotlinProjectionAbiValueKind.Int8, Byte::class.asClassName()),
            Triple("Single", KotlinProjectionAbiValueKind.Float, Float::class.asClassName()),
            Triple("System.Byte", KotlinProjectionAbiValueKind.UInt8, KOTLIN_UBYTE_CLASS_NAME),
        ).forEach { (typeName, expectedKind, expectedTypeName) ->
            val plannedBinding = planner.classifyAbiTypeBinding(
                typeName = typeName,
                currentNamespace = "Sample.Foundation",
                typesByQualifiedName = emptyMap(),
            )
            val renderedBinding = renderer.renderAbiTypeBinding(typeName)

            assertEquals(expectedKind, plannedBinding.kind)
            assertEquals(expectedKind, renderedBinding.kind)
            assertEquals(expectedTypeName, renderer.resolveTypeName(typeName))
        }
    }

    @Test
    fun type_resolver_uses_metadata_object_aliases() {
        val renderer = KotlinProjectionRenderer()

        listOf("Any", "Object", "System.Object").forEach { objectTypeName ->
            assertEquals(Any::class.asClassName().copy(nullable = true), renderer.resolveTypeName(objectTypeName))
        }
    }

    @Test
    fun native_struct_helpers_use_metadata_fundamental_aliases() {
        val renderer = KotlinProjectionRenderer()

        data class NativeStructAliasCase(
            val typeName: String,
            val scalarKind: String?,
            val readSnippet: String,
            val writeSnippet: String,
        )

        listOf(
            NativeStructAliasCase("System.Int32", "INT32", "readInt32(source)", "writeInt32(destination, value.value)"),
            NativeStructAliasCase("System.Byte", "INT8", "readInt8(source).toUByte()", "writeInt8(destination, value.value.toByte())"),
            NativeStructAliasCase("Char16", "CHAR16", "readChar16(source)", "writeChar16(destination, value.value)"),
            NativeStructAliasCase("System.Single", "FLOAT32", "readFloat(source)", "writeFloat(destination, value.value)"),
            NativeStructAliasCase("System.String", null, "NativeStringMarshaller.fromAbi", "NativeStringMarshaller.toOwnedAbi(value.value)"),
        ).forEach { (typeName, scalarKind, readSnippet, writeSnippet) ->
            val field = WinRTFieldDefinition("Value", typeName)
            val fieldSpec = renderer.nativeStructFieldSpec(field, "Sample.Foundation", emptyMap()).toString()
            val readCode = renderer.nativeStructFieldReadCode(field, CodeBlock.of("source"), "Sample.Foundation", emptyMap()).toString()
            val writeCode = renderer.nativeStructFieldWriteCode(field, "value", CodeBlock.of("destination"), "Sample.Foundation", emptyMap()).toString()

            assertEquals(scalarKind, renderer.nativeStructScalarKind(typeName))
            if (scalarKind == null) {
                assertTrue(fieldSpec, fieldSpec.contains("NativeStructScalarKind.ADDRESS"))
            } else {
                assertTrue(fieldSpec, fieldSpec.contains("NativeStructScalarKind.$scalarKind"))
            }
            assertTrue(readCode, readCode.contains(readSnippet))
            assertTrue(writeCode, writeCode.contains(writeSnippet))
        }

        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "FundamentalAliases", WinRTTypeKind.Struct,
                fields = listOf(
                    WinRTFieldDefinition("Id", "System.Int32"),
                    WinRTFieldDefinition("Flags", "System.Byte"),
                    WinRTFieldDefinition("Code", "Char16"),
                    WinRTFieldDefinition("Weight", "System.Single"),
                    WinRTFieldDefinition("Name", "System.String"),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .single { it.relativePath.endsWith("FundamentalAliases.kt") }
            .contents

        contents.assertContainsAll(
            "\"struct(Sample.Foundation.FundamentalAliases;c2;u1;i4;string;f4)\"",
            "val flags: UByte",
        )
        assertTrue(contents, contents.containsIgnoringWhitespace("NativeStructField(\"name\", 8, 8)"))
        assertTrue(contents, contents.containsIgnoringWhitespace("NativeStructLayout.fromMetadata(24, 8,"))
        contents.assertContainsAll("NativeStringMarshaller.fromAbi(", "NativeStringMarshaller.toOwnedAbi(value.name)")
        assertTrue(contents, contents.containsIgnoringWhitespace("NativeStringMarshaller.disposeAbi(PlatformAbi.readPointer(PlatformAbi.slice(source, 8, 8)))"))
        assertTrue(contents, contents.contains("hstringMask = 2"))
        assertFalse(contents, Regex("""\bHString\b""").containsMatchIn(contents))
        assertFalse(contents, contents.containsIgnoringWhitespace("IUnknownReference((PlatformAbi.readPointer(PlatformAbi.slice(source, 8, 8))).asRawComPtr()).close()"))
    }

    @Test
    fun generator_classifies_activation_factory_delegate_parameters_from_projection_model() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "ChangedCallback", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555551"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        isSpecialName = true,
                        parameters = listOf(WinRTParameterDefinition("value", "Int")),
                    ),
                ),
            ),
            sampleInterface("IWidgetFactory", "11111111-2222-3333-4444-555555555552").copy(
                methods = listOf(
                    WinRTMethodDefinition("Create", "Sample.Foundation.Widget",
                        parameters = listOf(WinRTParameterDefinition("callback", "Sample.Foundation.ChangedCallback")),
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(
                    isActivatable = true,
                    activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                ),
            ),
            sampleWidgetInterface("11111111-2222-3333-4444-555555555553"),
        )

        val filesByName = KotlinProjectionGenerator().generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("Widget.kt").contents
        val callSiteSupport = filesByName["WinRTModulePlatformAbiCall.kt"]?.contents.orEmpty()

        assertTrue(contents.contains("callback: ChangedCallback"))
        assertTrue(contents, contents.projectionCallSiteCount() > 0)
        assertTrue(contents, contents.contains("val __winrtCallSiteArgument2: ChangedCallback"))
        assertFalse(callSiteSupport, callSiteSupport.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
    }

    @Test
    fun projected_interface_ccw_chunks_preserve_registration_and_inbound_functions() {
        val callbacks = List(17) { index ->
            sampleInterface("ICallback$index", "11111111-2222-3333-4444-" + index.toString().padStart(12, '0'))
                .copy(methods = listOf(WinRTMethodDefinition("GetValue", "Int", methodRowId = 6)))
        }
        val sink = sampleInterface("ISink", "11111111-2222-3333-4444-555555555555").copy(
            methods = callbacks.mapIndexed { index, callback ->
                WinRTMethodDefinition("Set$index", "Unit",
                    parameters = listOf(WinRTParameterDefinition("callback", callback.qualifiedName)),
                    methodRowId = 6 + index)
            },
        )
        fun render(types: List<WinRTTypeDefinition>) = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(modelIn("Sample.Foundation", sink, *types.toTypedArray()))
            .filter { it.relativePath.contains("WinRTProjectedInterfaceCcwFactories") }
            .associate { it.relativePath.substringAfterLast('/') to it.contents }
        val files = render(callbacks)
        assertEquals(files, render(callbacks.reversed()))
        val facade = files.getValue("WinRTProjectedInterfaceCcwFactories.kt")
        assertFalse(facade.contains("invokeWinRTInbound_"))
        assertEquals(17, Regex("fun register_").findAll(facade).count())
        listOf(16, 1).forEachIndexed { index, count ->
            val chunk = files.getValue("WinRTProjectedInterfaceCcwFactories_00$index.kt")
            assertEquals(count, Regex("internal object CcwHolder_").findAll(chunk).count())
            assertEquals(count, Regex("@WinRTProjectionInboundCallSite").findAll(chunk).count())
        }
    }

    @Test
    fun generator_composes_projected_interface_input_ccw_from_metadata_shape() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                foundationEventHandler("C50898F6-C536-5F47-8583-8B2C2438A13B"),
            ),
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "ChangedHandler", WinRTTypeKind.Delegate,
                    iid = Guid("11111111-2222-3333-4444-555555555550"),
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "Unit",
                            parameters = listOf(
                                WinRTParameterDefinition("sender", "System.Object"),
                                WinRTParameterDefinition("value", "Int"),
                            ),
                        ),
                    ),
                ),
                sampleInterface("ICallback", "11111111-2222-3333-4444-555555555551").copy(
                    methods = listOf(
                        WinRTMethodDefinition("GetValue", "Int", methodRowId = 6),
                        WinRTMethodDefinition("SetHandler", "Unit",
                            parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.ChangedHandler")),
                            methodRowId = 7,
                        ),
                    ),
                    events = listOf(eventWithAccessors("Changed", "Windows.Foundation.EventHandler<Int>", 8, 9)),
                ),
                sampleInterface("IUnused", "11111111-2222-3333-4444-555555555552"),
                sampleInterface("IWidgetFactory", "11111111-2222-3333-4444-555555555553").copy(
                    methods = listOf(
                        WinRTMethodDefinition("Create", "Sample.Foundation.Widget",
                            parameters = listOf(WinRTParameterDefinition("callback", "Sample.Foundation.ICallback")),
                        ),
                    ),
                ),
                sampleWidgetInterface("11111111-2222-3333-4444-555555555554"),
                WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Foundation.IWidget",
                    activation = WinRTActivationShape(
                        isActivatable = true,
                        activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                    ),
                ),
            ),
        )

        val callbackInterface = model.namespaces
            .single { namespace -> namespace.name == "Sample.Foundation" }
            .types
            .single { type -> type.name == "ICallback" }
        val eventDescriptor = WinRTMetadataSemanticHelpers(model)
            .eventHelperSubclassDescriptors(callbackInterface)
            .single()
        val eventHandlerIntInterfaceId = ParameterizedInterfaceId.createFromParameterizedInterface(
            Guid("C50898F6-C536-5F47-8583-8B2C2438A13B"),
            WinRTTypeSignature.int32(),
        )
        assertEquals("Windows.Foundation.EventHandler<Int>", eventDescriptor.eventTypeName)
        assertEquals(eventHandlerIntInterfaceId, eventDescriptor.interfaceId)

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { file -> file.relativePath.substringAfterLast('/') }
        val callback = filesByName.getValue("ICallback.kt").contents
        val ccwFactories = filesByName.getValue("WinRTProjectedInterfaceCcwFactories.kt").contents

        assertTrue(
            callback,
            callback.contains(
                "WinRTProjectedInterfaceCcwFactories.register_Sample_Foundation_ICallback()",
            ),
        )
        assertTrue(callback, callback.contains(".also({"))
        assertFalse(callback, Regex("""\.also\s*\R\s*\{""").containsMatchIn(callback))
        assertTrue(ccwFactories, ccwFactories.contains("ComWrappersSupport.registerStaticCcwDefinition(ICallback::class"))
        assertTrue(
            ccwFactories,
            ccwFactories.contains("interfaceId = Guid(\"11111111-2222-3333-4444-555555555551\")"),
        )
        assertTrue(
            ccwFactories,
            ccwFactories.contains("defaultInterfaceId = Guid(\"11111111-2222-3333-4444-555555555551\")"),
        )
        assertFalse(ccwFactories, ccwFactories.contains("ICallback.Metadata.IID"))
        assertTrue(
            ccwFactories,
            ccwFactories.contains("private object CcwHolder_fb83909dd5d72ac0"),
        )
        assertTrue(
            ccwFactories,
            ccwFactories.contains(
                "ComWrappersSupport.registerStaticCcwDefinition(ICallback::class,\n" +
                    "        CcwHolder_fb83909dd5d72ac0.definition)",
            ),
        )
        assertFalse(ccwFactories, ccwFactories.contains("ComWrappersSupport.registerCcwFactory(ICallback::class"))
        assertFalse(
            ccwFactories,
            ccwFactories.contains("createProjectedInterfaceCcwDefinitionFor_Sample_Foundation_ICallback"),
        )
        // C++/WinRT event producers have direct pointer/token entries alongside the scalar getter.
        ccwFactories.assertContainsAll(
            "handlerPointer: RawAddress", "return value.addChanged(handler).value.also",
            "value.removeChanged(EventRegistrationToken(token))",
        )
        val normalizedCcwFactories = ccwFactories.normalizedSource()
        assertEquals(3, Regex("abiEntryPoint\\s*=\\s*winRTProjectionInboundEntryPoint").findAll(ccwFactories).count())
        assertTrue(
            ccwFactories,
            normalizedCcwFactories.contains(
                "@WinRTProjectionInboundCallSite(returnAbiType = \"kotlin.Int\")",
            ),
        )
        assertTrue(ccwFactories, normalizedCcwFactories.contains("Int = (value.getValue()).also"))
        val setHandlerInvocation = "value.setHandler(__arg0)"
        val setHandlerIndex = ccwFactories.indexOf(setHandlerInvocation)
        assertTrue(ccwFactories, setHandlerIndex >= 0)
        val setHandlerMethodStart = ccwFactories.lastIndexOf("WinRTInspectableMethodDefinition(", setHandlerIndex)
        val setHandlerMethod = ccwFactories.substring(setHandlerMethodStart, setHandlerIndex)
        assertTrue(ccwFactories, setHandlerMethod.contains("managedHandler = { managedValue, rawArgs ->"))
        assertTrue(ccwFactories, setHandlerMethod.contains("val value = managedValue as ICallback"))
        assertFalse(ccwFactories, setHandlerMethod.contains("abiEntryPoint"))
        ccwFactories.assertContainsAll(
            "WinRTDelegateVftblSlots.Invoke", "managedHandler = { managedValue, rawArgs ->",
        )
        assertTrue(ccwFactories, normalizedCcwFactories.contains("WinRTBorrowedDelegateReference(__delegatePointer,"))
        assertFalse(ccwFactories, setHandlerMethod.contains("ParameterizedInterfaceId.createFromSignature"))
        assertTrue(filesByName.values.any { it.contents.contains("Guid(\"$eventHandlerIntInterfaceId\")") })
        ccwFactories.assertExcludesAll(
            "val __delegateInterfaceId =", "Guid.fromAbiWords(", "Guid(\"$eventHandlerIntInterfaceId\")",
            "private object __ClosedDelegateInterfaceId_",
            "private val __closedDelegateInterfaceId_changed_add_slot",
        )
        assertFalse(
            ccwFactories,
            ccwFactories.contains("val __delegateInterfaceId = Guid(\"$eventHandlerIntInterfaceId\")"),
        )
        ccwFactories.assertExcludesAll(
            ".let { __closedDelegateInterfaceId", "__native.invoke(listOf(", "IUnused::class", "IEvents",
        )

        val scopedHolderNames = listOf("sample-lib.jar", "sample-app.jar").map { owner ->
            val scopedFactories = KotlinProjectionGenerator(
                emitSupportFiles = true,
                supportOwnerIdentity = owner,
            )
                .generate(model)
                .single { file -> file.relativePath.substringAfterLast('/').startsWith("WinRTProjectedInterfaceCcwFactories_") }
                .contents
            requireNotNull(
                Regex("private object (CcwHolder_[A-Za-z0-9_]+)")
                    .find(scopedFactories)
                    ?.groupValues
                    ?.get(1),
            )
        }
        assertEquals(2, scopedHolderNames.toSet().size)
        assertTrue(scopedHolderNames[0], scopedHolderNames[0].endsWith("_sample_lib_jar"))
        assertTrue(scopedHolderNames[1], scopedHolderNames[1].endsWith("_sample_app_jar"))
    }

    @Test
    fun generator_emits_projected_winrt_annotations_from_metadata_attributes() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                availability = WinRTAvailabilityMetadata(
                    contractVersion = WinRTContractVersionMetadata(
                        contractName = "Windows.Foundation.UniversalApiContract",
                        version = 0x00030000,
                        platformVersion = "10.0.14393.0",
                    ),
                ),
                customAttributes = listOf(
                    WinRTCustomAttributeDefinition(
                        typeName = "Windows.Foundation.Metadata.ContractVersionAttribute",
                        fixedArguments = listOf(
                            WinRTCustomAttributeValue.StringValue("Windows.Foundation.UniversalApiContract"),
                            WinRTCustomAttributeValue.IntegralValue(0x00030000),
                        ),
                    ),
                    WinRTCustomAttributeDefinition(typeName = "Windows.Foundation.Metadata.ExperimentalAttribute"),
                    WinRTCustomAttributeDefinition(
                        typeName = "Windows.Foundation.Metadata.AttributeUsageAttribute",
                        fixedArguments = listOf(
                            WinRTCustomAttributeValue.EnumValue("Windows.Foundation.Metadata.AttributeTargets", 0x10),
                        ),
                        namedArguments = listOf(
                            WinRTCustomAttributeNamedArgument(
                                name = "AllowMultiple",
                                value = WinRTCustomAttributeValue.BooleanValue(true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator().generate(model).single { it.relativePath.endsWith("IWidget.kt") }.contents
        val groupedOutputRoot = temporary.root.toPath()
        KotlinProjectionGenerator(groupProjectionFilesByPackageOnWrite = true)
            .generateTo(model, groupedOutputRoot)
        val groupedContents = groupedOutputRoot
            .resolve("sample/foundation/sample_foundation.kt")
            .toFile()
            .readText()

        contents.assertContainsAll(
            "@WinRTAttributeUsage(", "targets = 16L", "allowMultiple = true",
            "@WinRTSupportedOSPlatform(\"Windows10.0.14393.0\")",
            "@WinRTContractVersion(",
            "contract = \"Windows.Foundation.UniversalApiContract\"",
            "version = 196_608L", "@WinRTExperimental", "val PROJECTED_ATTRIBUTES: List<String>", "listOf(",
            "System.Runtime.Versioning.SupportedOSPlatform", "Windows.Foundation.Metadata.Experimental",
        )
        groupedContents.assertContainsAll(
            "@WinRTExperimental", "@WinRTContractVersion(", "val PROJECTED_ATTRIBUTES: List<String>",
        )
    }

    @Test
    fun generator_rejects_unrenderable_projected_attribute_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-2222-3333-4444-555555555596").copy(
                customAttributes = listOf(
                    WinRTCustomAttributeDefinition(
                        typeName = "Windows.Foundation.Metadata.ContractVersionAttribute",
                        fixedArguments = listOf(
                            WinRTCustomAttributeValue.StringValue("Windows.Foundation.UniversalApiContract"),
                            WinRTCustomAttributeValue.StringValue("not-a-version"),
                        ),
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IWidget type projected attribute Windows.Foundation.Metadata.ContractVersionAttribute to use renderable attribute metadata before projection rendering.",
        )
    }

    @Test
    fun generator_renders_contract_version_attribute_with_type_contract_argument() {
        val model = modelIn("Windows.Foundation",
            WinRTTypeDefinition("Windows.Foundation", "FoundationContract", WinRTTypeKind.Struct,
                isApiContract = true,
                customAttributes = listOf(
                    WinRTCustomAttributeDefinition(
                        typeName = "Windows.Foundation.Metadata.ContractVersionAttribute",
                        fixedArguments = listOf(WinRTCustomAttributeValue.IntegralValue(0x00040000)),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator().generate(model).single { it.relativePath.endsWith("FoundationContract.kt") }.contents

        contents.assertContainsAll(
            "@WinRTContractVersion(",
            "contract = \"Windows.Foundation.FoundationContract\"",
            "version = 262_144L",
        )
    }
}
