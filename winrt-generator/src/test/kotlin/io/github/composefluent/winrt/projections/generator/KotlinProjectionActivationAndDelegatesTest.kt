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
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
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
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-1111-1111-1111-111111111111"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "ToString",
                    returnTypeName = "System.String",
                    methodRowId = 10,
                ),
                WinRTMethodDefinition(
                    name = "Equals",
                    returnTypeName = "Boolean",
                    parameters = listOf(WinRTParameterDefinition("obj", "System.Object")),
                    isObjectEquals = true,
                    methodRowId = 11,
                ),
                WinRTMethodDefinition(
                    name = "GetHashCode",
                    returnTypeName = "Int",
                    isObjectGetHashCode = true,
                    methodRowId = 12,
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
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true)),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "CustomIdentityWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true)),
                            methods = contract.methods,
                        ),
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = generated.getValue("Widget.kt").contents
        val customIdentityContents = generated.getValue("CustomIdentityWidget.kt").contents

        assertTrue(widgetContents.contains("override fun equals(other: Any?): Boolean"))
        assertTrue(widgetContents.contains("if (other !is Widget)"))
        assertTrue(widgetContents.contains("return false"))
        assertTrue(widgetContents.contains("_defaultInterface.pointer =="))
        assertTrue(widgetContents.contains("other._defaultInterface.pointer"))
        assertTrue(widgetContents.contains("override fun hashCode(): Int"))
        assertTrue(widgetContents.contains("_defaultInterface.pointer.hashCode()"))
        assertTrue(customIdentityContents.contains("override fun toString(): String"))
        assertTrue(customIdentityContents.contains("override fun equals(other: Any?): Boolean"))
        assertTrue(customIdentityContents, customIdentityContents.contains("return false"))
        assertTrue(customIdentityContents.contains("override fun hashCode(): Int"))
        assertFalse(customIdentityContents.contains("fun ToString()"))
        assertFalse(customIdentityContents.contains("fun Equals("))
        assertFalse(customIdentityContents.contains("fun GetHashCode("))
    }

    @Test
    fun generator_emits_runtime_class_base_inheritance() {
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
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetBase",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidgetBase",
                            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetBase", isDefault = true)),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            baseTypeName = "Sample.Foundation.WidgetBase",
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true)),
                            isSealedType = true,
                        ),
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val baseContents = generated.getValue("WidgetBase.kt").contents
        val widgetContents = generated.getValue("Widget.kt").contents

        assertTrue(baseContents, baseContents.contains("public open class WidgetBase protected constructor("))
        assertTrue(baseContents, baseContents.contains("WinRTObjectBase<IInspectableReference>(_inner, Metadata.TYPE_HANDLE)"))
        assertFalse(baseContents, baseContents.contains("override val nativeObject"))
        assertTrue(baseContents, baseContents.contains("if (this::class == WidgetBase::class)"))
        assertTrue(baseContents, baseContents.contains("ComWrappersSupport.registerRuntimeClassWrapper(this, nativeObject)"))
        assertTrue(widgetContents.contains("public class Widget internal constructor("))
        assertTrue(
            widgetContents,
            Regex("""\) : WidgetBase\(castOwnedInspectableReference\(_inner,\s*Metadata.DEFAULT_INTERFACE_IID\), kotlin.Unit\),""")
                .containsMatchIn(widgetContents),
        )
        assertTrue(widgetContents.contains("IWidget"))
        assertFalse(widgetContents.contains("override val nativeObject"))
        assertTrue(widgetContents.contains("primaryTypeHandle = Metadata.TYPE_HANDLE"))
        assertFalse(widgetContents.contains("if (this::class == Widget::class)"))
        assertTrue(widgetContents.contains("ComWrappersSupport.registerRuntimeClassWrapper(this, nativeObject)"))
    }

    @Test
    fun generator_emits_protected_overridable_runtime_class_members() {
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
                                WinRTMethodDefinition(name = "Refresh", returnTypeName = "Unit", methodRowId = 10),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition("Title", "String", getterMethodName = "get_Title"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    "Sample.Foundation.IWidget",
                                    isDefault = true,
                                    isOverridable = true,
                                ),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(name = "Refresh", returnTypeName = "Unit", methodRowId = 10),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition("Title", "String", getterMethodName = "get_Title"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = generated.getValue("Widget.kt").contents

        assertFalse(widgetContents.contains("IWidget,\n"))
        assertTrue(widgetContents.contains("protected open fun refresh()"))
        assertFalse(widgetContents.contains("inline fun refresh()"))
        assertFalse(widgetContents.contains("override fun refresh()"))
        assertFalse(widgetContents.contains("val _inner: IInspectableReference"))
        assertTrue(widgetContents.contains("protected open val title: String"))
        assertFalse(widgetContents.contains("override val title: String"))
        assertFalse(widgetContents.contains("protected open inline val title: String"))
    }

    @Test
    fun generator_emits_protected_runtime_class_property_setters_for_protected_interfaces() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IInputCursor",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "InputCursor",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IInputCursor",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    "Sample.Foundation.IInputCursor",
                                    isDefault = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IElement",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IElementProtected",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                            isProjectionInternal = true,
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    "ProtectedCursor",
                                    "Sample.Foundation.InputCursor",
                                    getterMethodName = "get_ProtectedCursor",
                                    setterMethodName = "put_ProtectedCursor",
                                    getterMethodRowId = 20,
                                    setterMethodRowId = 21,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Element",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IElement",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    "Sample.Foundation.IElement",
                                    isDefault = true,
                                ),
                                WinRTInterfaceImplementationDefinition(
                                    "Sample.Foundation.IElementProtected",
                                    isProtected = true,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    "ProtectedCursor",
                                    "Sample.Foundation.InputCursor",
                                    getterMethodName = "get_ProtectedCursor",
                                    setterMethodName = "put_ProtectedCursor",
                                    getterMethodRowId = 20,
                                    setterMethodRowId = 21,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val elementContents = generated.getValue("Element.kt").contents
        val protectedInterfaceContents = generated.getValue("IElementProtected.kt").contents

        assertTrue(protectedInterfaceContents.contains("internal interface IElementProtected"))
        assertTrue(protectedInterfaceContents.contains("public var protectedCursor: InputCursor"))
        assertTrue(elementContents.contains("protected var protectedCursor: InputCursor"))
        for (slot in listOf(6, 7)) {
            val ownerAndSlot = Regex("ComObjectReference = _iElementProtected\\s+val __winrtCallSiteArgument1: Int = $slot\\b")
            assertTrue(elementContents, ownerAndSlot.containsMatchIn(elementContents))
        }
        assertFalse(elementContents.contains("_iElementProtectedProjection"))
        assertFalse(elementContents.contains("override var protectedCursor"))
    }

    @Test
    fun generator_leaves_winui_application_resource_initialization_to_xaml_pipeline() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IApplication",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Exit",
                                    returnTypeName = "Unit",
                                    methodRowId = 17,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IApplicationInitializationCallbackParams",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("66666666-6666-6666-6666-666666666666"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "ApplicationInitializationCallbackParams",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.IApplicationInitializationCallbackParams",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    "Microsoft.UI.Xaml.IApplicationInitializationCallbackParams",
                                    isDefault = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "ApplicationInitializationCallback",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("55555555-5555-5555-5555-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("p", "Microsoft.UI.Xaml.ApplicationInitializationCallbackParams")),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IApplicationOverrides",
                            kind = WinRTTypeKind.Interface,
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
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IApplicationFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Microsoft.UI.Xaml.Application",
                                    parameters = listOf(
                                        WinRTParameterDefinition("baseInterface", "System.Object"),
                                        WinRTParameterDefinition("innerInterface", "System.Object"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IApplicationStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("44444444-4444-4444-4444-444444444444"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Start",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("callback", "Microsoft.UI.Xaml.ApplicationInitializationCallback"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "Application",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.IApplication",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    "Microsoft.UI.Xaml.IApplication",
                                    isDefault = true,
                                ),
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
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val application = filesByName.getValue("Application.kt").contents
        val applicationOverrides = filesByName.getValue("IApplicationOverrides.kt").contents

        assertFalse(application, application.contains("WinRTWinUIResourceManagerBootstrap"))
        assertFalse(application, application.contains("_winUIResourceManagerRegistration"))
        assertTrue(application, application.contains("protected constructor(_inner: IInspectableReference, __winrtWrapper: Unit)"))
        assertTrue(applicationOverrides, applicationOverrides.contains("public interface IApplicationOverrides"))
        assertFalse(applicationOverrides, applicationOverrides.contains("internal interface IApplicationOverrides"))
        assertTrue(application, application.contains("public constructor()"))
        val constructor = application.substringAfter("public constructor()").substringBefore("override fun equals")
        assertTrue(constructor, constructor.contains("WinRTAuthoringSupportIntrinsic.ensureInitialized()"))
        val start = application.substringAfter("public fun start(").substringBefore("override fun")
        assertFalse(start, start.contains("WinRTAuthoringSupportIntrinsic.ensureInitialized()"))
        assertFalse(start, start.contains("WinUIXamlProjectionSupportIntrinsic"))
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
        val model = WinRTMetadataModel(
            listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "EventRegistrationToken",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("value", "Long"),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Component",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Component",
                            name = "IWidgetOverrides",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                            isExclusiveTo = true,
                            customAttributes = listOf(
                                WinRTCustomAttributeDefinition(
                                    typeName = "Windows.Foundation.Metadata.ExclusiveToAttribute",
                                    fixedArguments = listOf(
                                        WinRTCustomAttributeValue.TypeValue("Sample.Component.Widget"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Component",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Component.IWidgetOverrides",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Component.IWidgetOverrides",
                                    isDefault = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(
            projectionContext = WinRTMetadataProjectionContext(
                sources = emptyList(),
                publicExclusiveTo = true,
            ),
        )
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceSource = filesByName.getValue("IWidgetOverrides.kt").contents

        assertTrue(interfaceSource, interfaceSource.contains("public interface IWidgetOverrides"))
        assertFalse(interfaceSource, interfaceSource.contains("internal interface IWidgetOverrides"))
    }

    @Test
    fun generator_rejects_events_without_add_remove_accessor_pair_before_rendering() {
        val model = WinRTMetadataModel(
            listOf(
                WinRTNamespace(
                    name = "Sample.Component",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Component",
                            name = "WidgetChangedHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-2222-3333-4444-555555555556"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "Object"),
                                        WinRTParameterDefinition("args", "Object"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Component",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555557"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "add_Changed",
                                    returnTypeName = "Windows.Foundation.EventRegistrationToken",
                                    parameters = listOf(
                                        WinRTParameterDefinition("handler", "Sample.Component.WidgetChangedHandler"),
                                    ),
                                ),
                                WinRTMethodDefinition(
                                    name = "remove_Changed",
                                    returnTypeName = "Unit",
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
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetChangedHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                            methods = listOf(WinRTMethodDefinition("Invoke", "Unit")),
                        ),
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true)),
                            methods = contract.methods,
                            properties = contract.properties,
                            events = contract.events,
                        ),
                    ),
                ),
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
        assertTrue(interfaceContents.contains("const val NAME_GETTER_SLOT: Int = 6"))
        assertTrue(interfaceContents.contains("const val NAME_SETTER_SLOT: Int = 7"))
        assertTrue(interfaceContents.contains("const val CHANGED_ADD_SLOT: Int = 8"))
        assertTrue(interfaceContents.contains("const val CHANGED_REMOVE_SLOT: Int = 9"))
        assertTrue(interfaceContents.contains("const val REFRESH_SLOT: Int = 10"))
    }

    @Test
    fun generator_binds_struct_and_non_unit_delegate_member_marshaling() {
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
                                WinRTFieldDefinition("X", "Single"),
                                WinRTFieldDefinition("Y", "Single"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "location", returnTypeName = "Sample.Foundation.Point", methodRowId = 10),
                                WinRTMethodDefinition(
                                    name = "setHandler",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetHandler")),
                                    methodRowId = 11,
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
                                WinRTMethodDefinition(name = "location", returnTypeName = "Sample.Foundation.Point"),
                                WinRTMethodDefinition(
                                    name = "setHandler",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetHandler")),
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
        val widgetContents = filesByName.getValue("IWidget.kt").contents
        val pointContents = filesByName.getValue("Point.kt").contents
        val callSiteSupport = filesByName["WinRTModulePlatformAbiCall.kt"]?.contents.orEmpty()

        assertTrue(widgetContents.contains("fun location(): Point"))
        assertTrue(widgetContents.contains("fun setHandler(handler: WidgetHandler?)"))
        assertTrue(widgetContents, widgetContents.projectionCallSiteCount() >= 2)
        assertTrue(widgetContents, widgetContents.contains("val __winrtCallSiteResult: Point"))
        assertTrue(widgetContents, widgetContents.contains("val __winrtCallSiteArgument2: WidgetHandler"))
        assertTrue(pointContents, pointContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertFalse(callSiteSupport, callSiteSupport.contains("name = \"sample.foundation.Point\""))
        assertFalse(callSiteSupport, callSiteSupport.contains("Point.Metadata.fromAbi"))
        assertFalse(callSiteSupport, callSiteSupport.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertFalse(callSiteSupport, callSiteSupport.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertFalse(widgetContents.contains("fun location(): Point = error(\"WinRT ABI binding is unavailable\")"))
        assertFalse(widgetContents.contains("fun setHandler(handler: WidgetHandler?) = error(\"WinRT ABI binding is unavailable\")"))
    }

    @Test
    fun generator_binds_guid_and_struct_delegate_abi_shapes() {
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
                                WinRTFieldDefinition("X", "Single"),
                                WinRTFieldDefinition("Y", "Single"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "TransformHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Sample.Foundation.Point",
                                    parameters = listOf(
                                        WinRTParameterDefinition("id", "System.Guid"),
                                        WinRTParameterDefinition("point", "Sample.Foundation.Point"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ITransformer",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setTransform",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.TransformHandler")),
                                    methodRowId = 10,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Transformer",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.ITransformer",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.ITransformer", isDefault = true),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setTransform",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.TransformHandler")),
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
        val pointContents = filesByName.getValue("Point.kt").contents
        val delegateContents = filesByName.getValue("TransformHandler.kt").contents
        val transformerContents = filesByName.getValue("ITransformer.kt").contents
        val callSiteSupport = filesByName["WinRTModulePlatformAbiCall.kt"]?.contents.orEmpty()

        assertTrue(pointContents.contains("WinRTValueBoxingRegistration.registerPackedStruct("))
        assertFalse(pointContents.contains("internal fun register()"))
        assertTrue(pointContents.contains("Point::class"))
        assertTrue(pointContents.contains("\"Sample.Foundation.Point\""))
        assertTrue(pointContents.contains("\"struct(Sample.Foundation.Point;f4;f4)\""))
        assertTrue(pointContents.contains("emptyArray<Point>()::class"))
        assertTrue(delegateContents.contains("WinRTDelegateValueKind.GUID"))
        assertTrue(delegateContents.contains("WinRTDelegateValueKind.STRUCT"))
        assertTrue(delegateContents.contains("parameterStructAdapters = listOf(null, Point.Metadata)"))
        assertTrue(delegateContents.contains("returnStructAdapter = Point.Metadata"))
        assertTrue(delegateContents.contains("operator fun invoke(id: Guid, point: Point): Point"))
        assertTrue(delegateContents, delegateContents.projectionCallSiteCount() > 0)
        assertTrue(delegateContents.contains("WinRTDelegateVftblSlots.Invoke"))
        assertTrue(delegateContents.contains("val __winrtCallSiteArgument2: Guid = id"))
        assertTrue(delegateContents.contains("val __winrtCallSiteArgument3: Point = point"))
        assertTrue(delegateContents.contains("val __winrtCallSiteResult: Point"))
        assertFalse(delegateContents.contains(".invoke(listOf("))
        assertTrue(transformerContents, transformerContents.projectionCallSiteCount() > 0)
        assertTrue(transformerContents, transformerContents.contains("val __winrtCallSiteArgument2: TransformHandler"))
        assertFalse(callSiteSupport, callSiteSupport.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertFalse(callSiteSupport, callSiteSupport.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertFalse(transformerContents.contains("fun setTransform(handler: TransformHandler) = error(\"WinRT ABI binding is unavailable\")"))
    }

    @Test
    fun generator_binds_runtime_mapped_windows_foundation_struct_getters_and_setters() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "Point",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("X", "Single"),
                                WinRTFieldDefinition("Y", "Single"),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Graphics",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Graphics",
                            name = "IAdvancedColorInfo",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "RedPrimary",
                                    typeName = "Windows.Foundation.Point",
                                    getterMethodName = "get_RedPrimary",
                                    getterMethodRowId = 10,
                                    setterMethodName = "put_RedPrimary",
                                    setterMethodRowId = 11,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Graphics",
                            name = "AdvancedColorInfo",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Graphics.IAdvancedColorInfo",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    "Sample.Graphics.IAdvancedColorInfo",
                                    isDefault = true,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "RedPrimary",
                                    typeName = "Windows.Foundation.Point",
                                    getterMethodName = "get_RedPrimary",
                                    setterMethodName = "put_RedPrimary",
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetMode",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.UInt16,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("Off", 0u),
                                WinRTEnumMemberDefinition("On", 1u),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetState",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("Mode", "Sample.Foundation.WidgetMode"),
                                WinRTFieldDefinition("Generation", "UInt32"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val mode = filesByName.getValue("WidgetMode.kt").contents
        val state = filesByName.getValue("WidgetState.kt").contents.normalizedSource()

        assertTrue(mode, mode.contains("public value class WidgetMode"))
        assertTrue(mode, mode.contains("public val abiValue: UShort"))
        assertTrue(mode, mode.contains("public fun fromAbi("))
        assertTrue(mode, mode.contains("UShort): WidgetMode"))
        assertTrue(state, state.contains("NativeStructField(\"mode\", 4, 2)"))
        assertTrue(state, state.contains("\"struct(Sample.Foundation.WidgetState;u4;enum(Sample.Foundation.WidgetMode;i4))\""))
        assertTrue(state, state.contains("WidgetMode.Metadata.fromAbi(PlatformAbi.readInt16(PlatformAbi.slice(source, 4, 2)).toUShort())"))
        assertTrue(state, state.contains("PlatformAbi.writeInt16(PlatformAbi.slice(destination, 4, 2),"))
        assertTrue(state, state.contains("WidgetMode.Metadata.toAbi(value.mode).toShort())"))
    }

    @Test
    fun generator_binds_non_blittable_struct_abi_helpers() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "NamedValue",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("Id", "Int32"),
                                WinRTFieldDefinition("Name", "String"),
                                WinRTFieldDefinition("Value", "System.Object"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IRecordSource",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555556"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "current",
                                    returnTypeName = "Sample.Foundation.NamedValue",
                                    methodRowId = 6,
                                ),
                                WinRTMethodDefinition(
                                    name = "setCurrent",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("value", "Sample.Foundation.NamedValue")),
                                    methodRowId = 7,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "RecordSource",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IRecordSource",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IRecordSource", isDefault = true),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "current",
                                    returnTypeName = "Sample.Foundation.NamedValue",
                                ),
                                WinRTMethodDefinition(
                                    name = "setCurrent",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("value", "Sample.Foundation.NamedValue")),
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
        val namedValue = filesByName.getValue("NamedValue.kt").contents.normalizedSource()
        val recordSource = filesByName.getValue("RecordSource.kt").contents

        assertTrue(namedValue, namedValue.contains("NativeStructField(\"name\", 8, 8)"))
        assertTrue(namedValue, namedValue.contains("NativeStructField(\"value\", 16, 8)"))
        assertTrue(namedValue, namedValue.contains("\"struct(Sample.Foundation.NamedValue;i4;string;cinterface(IInspectable))\""))
        assertTrue(namedValue, namedValue.contains("NativeStringMarshaller.fromAbi("))
        assertTrue(namedValue, namedValue.contains("PlatformAbi.readPointer(PlatformAbi.slice(source, 8, 8))"))
        assertFalse(namedValue, namedValue.contains("HString"))
        assertTrue(namedValue, namedValue.contains("PlatformAbi.writePointer("))
        assertTrue(namedValue, namedValue.contains("PlatformAbi.slice(destination, 8, 8)"))
        assertTrue(namedValue, namedValue.contains("NativeStringMarshaller.toOwnedAbi(value.name)"))
        assertTrue(namedValue, namedValue.contains(".asRawComPtr()"))
        assertTrue(namedValue, namedValue.contains("preventReleaseOnDispose = true"))
        assertTrue(namedValue, namedValue.contains("IInspectableReference(it.acquireOwnedPointer(), IID.IInspectable)"))
        assertTrue(namedValue, namedValue.contains("disposeComAbi(PlatformAbi.readPointer(PlatformAbi.slice(source, 16, 8)))"))
        assertTrue(recordSource, recordSource.memberBody("override fun current").contains("_defaultInterface"))
        assertTrue(recordSource, recordSource.memberBody("override fun setCurrent").contains("_defaultInterface"))
        val support = filesByName.combinedContents()
        assertEquals(2, recordSource.projectionCallSiteCount())
        assertTrue(support, support.normalizedSource().contains("val __winrtCallSiteResult: NamedValue ="))
        assertTrue(support, support.contains("val __winrtCallSiteArgument2: NamedValue = value"))
    }

    @Test
    fun generator_binds_unit_delegate_parameters_for_methods_and_events() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-1111-1111-1111-111111111111"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "setHandler",
                    returnTypeName = "Unit",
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        contract,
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
                                    name = "setHandler",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetHandler")),
                                ),
                            ),
                            events = contract.events,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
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

        val generatedFiles = KotlinProjectionGenerator().generate(model)
        val filesByName = generatedFiles.associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName
            .getValue("IWidget.kt")
            .contents
        val callSiteSupport = generatedFiles.singleOrNull { generated ->
            generated.relativePath.endsWith("/WinRTModulePlatformAbiCall.kt")
        }?.contents.orEmpty()

        assertTrue(widgetContents.contains("fun setHandler(handler: WidgetHandler?)"))
        assertTrue(widgetContents.contains("fun addUpdated(handler: WidgetHandler?): EventRegistrationToken"))
        assertEquals(1, widgetContents.projectionCallSiteCount())
        assertTrue(
            widgetContents,
            widgetContents.normalizedSource().contains("val __winrtCallSiteArgument2: WidgetHandler? = handler"),
        )
        assertEquals(0, callSiteSupport.projectionCallSiteCount())
        assertFalse(callSiteSupport, callSiteSupport.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertFalse(callSiteSupport.contains("codec_create_"))
        assertFalse(widgetContents.contains("__handlerHandle.createReference().use { __handlerAbi ->"))
        assertFalse(widgetContents.contains("fun setHandler(handler: WidgetHandler?) = error(\"WinRT ABI binding is unavailable\")"))
        assertFalse(widgetContents.contains("fun addUpdated(handler: WidgetHandler?): EventRegistrationToken = error(\"WinRT ABI binding is unavailable\")"))
    }

    @Test
    fun generator_projects_delegate_from_abi_wrappers_and_delegate_returns() {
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
                                    name = "getHandler",
                                    returnTypeName = "Sample.Foundation.WidgetHandler",
                                    methodRowId = 10,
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
                                    name = "getHandler",
                                    returnTypeName = "Sample.Foundation.WidgetHandler",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Boolean",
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
        val delegateContents = filesByName.getValue("WidgetHandler.kt").contents
        val callSiteSupport = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(delegateContents.contains("val DESCRIPTOR: WinRTDelegateDescriptor"))
        assertTrue(delegateContents.contains("WinRTValueBoxingRegistration.registerDelegate(WidgetHandler::class, DESCRIPTOR, ::fromAbi)"))
        assertTrue(delegateContents.contains("const val TYPE_NAME: String = \"Sample.Foundation.WidgetHandler\""))
        assertTrue(delegateContents.contains("val TYPE_HANDLE: WinRTTypeHandle = WinRTTypeHandle(TYPE_NAME, DESCRIPTOR.interfaceId)"))
        assertTrue(delegateContents.contains("ComWrappersSupport.createRcwForOwnedDelegateResult("))
        assertFalse(delegateContents.contains("handleFactoryProperty"))
        assertTrue(delegateContents.contains("factory = RCW_FACTORY"))
        assertTrue(delegateContents.contains("private val RCW_FACTORY:"))
        assertFalse(delegateContents.contains("factory = ::createRcw"))
        assertFalse(delegateContents.contains("WinRTDelegateReference.fromOwnedReference("))
        assertTrue(delegateContents.contains("WinRTGeneratedDelegateReference(reference), WidgetHandler"))
        assertFalse(delegateContents.contains("override val nativeObject"))
        assertTrue(delegateContents.contains("override val primaryTypeHandle: WinRTTypeHandle get() = TYPE_HANDLE"))
        assertTrue(delegateContents.contains("override fun invoke("))
        assertTrue(delegateContents.contains("): Boolean"))
        assertTrue(delegateContents, delegateContents.projectionCallSiteCount() > 0)
        assertTrue(delegateContents.contains("WinRTDelegateVftblSlots.Invoke"))
        assertTrue(delegateContents.contains("val __winrtCallSiteResult: Boolean"))
        assertFalse(delegateContents.contains(".invoke(listOf("))
        assertTrue(callSiteSupport, callSiteSupport.contains("consumesOwnedAbi = true"))
        assertTrue(widgetContents, widgetContents.memberBody("override fun getHandler").contains("_defaultInterface"))
        assertTrue(callSiteSupport, callSiteSupport.contains("WidgetHandler.Metadata.fromAbi("))
        assertFalse(widgetContents.contains("fun getHandler(): WidgetHandler = error(\"WinRT ABI binding is unavailable\")"))
    }

    @Test
    fun generator_keeps_zero_parameter_delegate_return_expression_attached_to_return() {
        // Mirrors .cswinrt/src/cswinrt/code_writers.h delegate invocation: a non-void result is
        // returned from the one generated ABI call even when formatting wraps a long call owner.
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "CreateDefaultValueCallback",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "System.Object",
                                    parameters = emptyList(),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator(supportOwnerIdentity = "windows-app-sdk.dll")
            .generate(model)
            .single { it.relativePath.substringAfterLast('/') == "CreateDefaultValueCallback.kt" }
            .contents

        assertTrue(contents, contents.contains("override fun invoke(): Any?"))
        assertTrue(contents, contents.contains("return("))
        assertFalse(
            contents,
            Regex("""return[ \t]*\R""").containsMatchIn(contents),
        )
    }

    @Test
    fun generator_uses_static_inbound_entry_for_zero_parameter_scalar_delegate() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ScalarHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Int",
                                    parameters = emptyList(),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .single { it.relativePath.substringAfterLast('/') == "ScalarHandler.kt" }
            .contents

        assertTrue(contents, contents.contains("prepareDelegateStatic("))
        assertTrue(contents, contents.contains("Metadata.CCW_FACTORY.create(this)"))
        assertTrue(contents, contents.contains("handleFactoryProperty = \"CCW_FACTORY\""))
        assertTrue(
            contents,
            contents.contains("@WinRTProjectionInboundCallSite(returnAbiType = \"kotlin.Int\")"),
        )
        assertTrue(
            contents,
            Regex("private fun invokeWinRTDelegate_.*\\(target: ScalarHandler\\): Int")
                .containsMatchIn(contents),
        )
        assertTrue(contents, contents.contains("winRTProjectionInboundEntryPoint(::invokeWinRTDelegate_"))
        assertFalse(contents, contents.contains("createDelegate(\n      descriptor = Metadata.DESCRIPTOR"))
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
                    WinRTMethodDefinition(
                        name = "Invoke",
                        returnTypeName = returnTypeName,
                        parameters = parameters,
                    ),
                ),
            )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = namespace,
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = namespace,
                            name = "Point",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("X", "Single"),
                                WinRTFieldDefinition("Y", "Single"),
                            ),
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
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }

        listOf("BooleanHandler.kt", "LongHandler.kt", "UnitHandler.kt", "ParameterizedHandler.kt").forEach { fileName ->
            val contents = filesByName.getValue(fileName).contents
            assertTrue(contents, contents.contains("prepareDelegateStatic("))
            assertTrue(contents, contents.contains("winRTProjectionInboundEntryPoint(::invokeWinRTDelegate_"))
        }
        listOf(
            "StringHandler.kt",
            "StructHandler.kt",
            "EnumHandler.kt",
        ).forEach { fileName ->
            val contents = filesByName.getValue(fileName).contents
            assertTrue(contents, contents.contains("createDelegate("))
            assertFalse(contents, contents.contains("prepareDelegateStatic("))
            assertFalse(contents, contents.contains("winRTProjectionInboundEntryPoint(::invokeWinRTDelegate_"))
        }
    }

    @Test
    fun generator_decodes_delegate_runtime_class_callback_parameters_as_inspectable_references() {
        // Mirrors .cswinrt/src/cswinrt/code_writers.h write_abi_delegate -> write_managed_method_call:
        // ABI delegate parameters are marshaled according to their signature before invoking the projected delegate.
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "TappedEventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "System.Object"),
                                        WinRTParameterDefinition("args", "Sample.Foundation.TappedRoutedEventArgs"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "TappedRoutedEventArgs",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.ITappedRoutedEventArgs",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.ITappedRoutedEventArgs", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ITappedRoutedEventArgs",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.substringAfterLast('/') == "TappedEventHandler.kt" }
            .contents

        assertTrue(contents.contains("listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.IINSPECTABLE)"))
        assertTrue(contents, contents.normalizedSource().contains("if (__args[1] == null) null else TappedRoutedEventArgs.Metadata.wrap(__args[1] as IInspectableReference)"))
        assertTrue(contents.contains("TappedRoutedEventArgs.Metadata.wrap(__args[1] as IInspectableReference)"))
        assertFalse(contents.contains("(__args[0] as IUnknownReference).asInspectable()"))
        assertFalse(contents.contains("TappedRoutedEventArgs.Metadata.wrap((__args[1] as IUnknownReference).asInspectable())"))
    }

    @Test
    fun generator_binds_delegate_mapped_collection_and_uint8_array_parameters() {
        // Mirrors .cswinrt/src/cswinrt/code_writers.h delegate ABI marshaling: WinRT collection
        // parameters stay interface pointers, while arrays expand to their ABI length/data pair.
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "TokenizingHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("tokens", "Windows.Foundation.Collections.IIterable<String>"),
                                        WinRTParameterDefinition("payload", "Array<UByte>"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ITokenizer",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setHandler",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.TokenizingHandler")),
                                    methodRowId = 10,
                                ),
                                WinRTMethodDefinition(
                                    name = "readBytes",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("buffer", "Array<UByte>", isOutParameter = true)),
                                    methodRowId = 11,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Tokenizer",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.ITokenizer",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.ITokenizer", isDefault = true),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setHandler",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.TokenizingHandler")),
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
        val delegateContents = filesByName.getValue("TokenizingHandler.kt").contents
        val tokenizerContents = filesByName.getValue("ITokenizer.kt").contents
        val callSiteSupport = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(delegateContents, delegateContents.contains("operator fun invoke(tokens: Iterable<String>?, payload: Array<UByte>)"))
        assertTrue(callSiteSupport, callSiteSupport.contains("WinRTAbiArray.allocateInput(__length, 1, 1)"))
        assertTrue(callSiteSupport, callSiteSupport.contains("__abi.copyUInt8To(__value)"))
        assertTrue(delegateContents, delegateContents.contains("WinRTDelegateValueKind.IUNKNOWN"))
        assertTrue(delegateContents, delegateContents.contains("WinRTDelegateValueKind.UINT8_ARRAY"))
        assertTrue(delegateContents, delegateContents.projectionCallSiteCount() > 0)
        assertTrue(delegateContents, delegateContents.contains("WinRTDelegateVftblSlots.Invoke"))
        assertTrue(delegateContents, delegateContents.contains("val __winrtCallSiteArgument2: Iterable<String>? = tokens"))
        assertTrue(delegateContents, delegateContents.contains("val __winrtCallSiteArgument3: Array<UByte> = payload"))
        assertTrue(delegateContents, delegateContents.contains("direction = WinRTCallSiteParameterDirection.PASS_ARRAY"))
        assertFalse(delegateContents, delegateContents.contains(".invoke(listOf("))
        assertTrue(tokenizerContents, tokenizerContents.projectionCallSiteCount() > 0)
        assertTrue(tokenizerContents, tokenizerContents.contains("val __winrtCallSiteArgument2: TokenizingHandler"))
        assertTrue(callSiteSupport, callSiteSupport.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(callSiteSupport, callSiteSupport.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertFalse(tokenizerContents, tokenizerContents.contains("fun setHandler(handler: TokenizingHandler) = error(\"WinRT ABI binding is unavailable\")"))
    }

    @Test
    fun generator_binds_delegate_generic_parameter_arguments_and_returns() {
        // Mirrors .cswinrt generic parameter ABI behavior: a bare T parameter is marshaled as
        // inspectable object ABI, not rejected just because it is not wrapped in a collection.
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "GenericHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "T0",
                                    parameters = listOf(WinRTParameterDefinition("value", "T0")),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IGenericHandlerSource",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setHandler",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.GenericHandler<String>")),
                                    methodRowId = 10,
                                ),
                                WinRTMethodDefinition(
                                    name = "getHandler",
                                    returnTypeName = "Sample.Foundation.GenericHandler<String>",
                                    methodRowId = 11,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "GenericHandlerSource",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IGenericHandlerSource",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IGenericHandlerSource", isDefault = true),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setHandler",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.GenericHandler<String>")),
                                ),
                                WinRTMethodDefinition(
                                    name = "getHandler",
                                    returnTypeName = "Sample.Foundation.GenericHandler<String>",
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
        val delegateContents = filesByName.getValue("GenericHandler.kt").contents
        val sourceContents = filesByName.getValue("IGenericHandlerSource.kt").contents
        val callSiteSupport = filesByName["WinRTModulePlatformAbiCall.kt"]?.contents.orEmpty()

        assertTrue(delegateContents, delegateContents.contains("public fun interface GenericHandler<T0>"))
        assertTrue(delegateContents, delegateContents.contains("public operator fun invoke(`value`: T0): T0"))
        assertTrue(delegateContents, delegateContents.contains("listOf(WinRTDelegateValueKind.OBJECT)"))
        assertTrue(delegateContents, delegateContents.contains("returnKind = WinRTDelegateValueKind.OBJECT"))
        assertTrue(delegateContents, delegateContents.contains("return this.nativeObject.invoke(listOf(value)) as T0"))
        assertTrue(delegateContents, delegateContents.contains("interfaceId: Guid"))
        assertTrue(delegateContents, delegateContents.contains("ComWrappersSupport.createRcwForOwnedComObject("))
        assertTrue(delegateContents, delegateContents.contains("factory = RCW_FACTORY"))
        assertTrue(delegateContents, delegateContents.contains("createRcw<Any?>(reference, typeHandle)"))
        assertFalse(delegateContents, delegateContents.contains("factory = { reference, typeHandle"))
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            methods = listOf(
                                WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "GenericHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-2222-2222-2222-222222222224"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("value", "T0")),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IGenericHandlerSource",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111113"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setHandler",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            "handler",
                                            "Sample.Foundation.GenericHandler<Sample.Foundation.WidgetHandler>",
                                        ),
                                    ),
                                    methodRowId = 10,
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
            message.contains(
                "Generator requires interface Sample.Foundation.IGenericHandlerSource ABI binding SETHANDLER_SLOT parameter handler delegate Sample.Foundation.GenericHandler generic arguments to have renderable WinRT type signatures before projection rendering.",
            ),
        )
    }

    @Test
    fun generator_rejects_delegates_without_a_single_invoke_method() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(error!!.message.orEmpty().contains("must expose exactly one Invoke method"))
    }

    @Test
    fun generator_accepts_winmd_delegate_constructor_method_alongside_invoke() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = ".ctor",
                                    returnTypeName = "Unit",
                                    isSpecialName = true,
                                    isRuntimeSpecialName = true,
                                ),
                                WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .single { it.relativePath.endsWith("WidgetHandler.kt") }
            .contents

        assertTrue(contents.contains("public fun interface WidgetHandler"))
        assertTrue(contents.contains("public operator fun invoke()"))
        assertFalse(contents.contains(".ctor"))
    }

    @Test
    fun generator_keeps_delegate_invoke_members_referencing_namespace_excluded_dependencies() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "Object"),
                                        WinRTParameterDefinition("e", "Windows.Foundation.IInspectable"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "IInspectable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("af86e2e0-b12d-4c6a-9c5a-d7aa65101e90"),
                        ),
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator(
            projectionContext = WinRTMetadataProjectionContext(
                sources = emptyList(),
                exclude = setOf("Windows"),
            ),
        ).generate(model)

        assertTrue(files.any { it.relativePath.endsWith("WidgetHandler.kt") })
    }

    @Test
    fun generator_rejects_delegate_without_iid_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            methods = listOf(
                                WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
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
            message.contains("requires delegate Sample.Foundation.WidgetHandler Invoke to carry metadata IID before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_delegate_invoke_unsupported_return_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Sample.Foundation.NativeHandle",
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
            message.contains("requires delegate Sample.Foundation.WidgetHandler ABI binding Invoke return to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)"),
        )
    }

    @Test
    fun generator_rejects_delegate_invoke_unsupported_array_parameter_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("values", "Array<Int>"),
                                    ),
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
            message.contains("requires delegate Sample.Foundation.WidgetHandler ABI binding Invoke parameter values delegate array Array to use supported delegate array ABI metadata before projection rendering; found Array(Int32)"),
        )
    }

    @Test
    fun generator_emits_interface_local_abi_slots_after_iinspectable() {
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
                            methods = listOf(
                                WinRTMethodDefinition(name = "ping", returnTypeName = "Unit", methodRowId = 10),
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
                            properties = listOf(
                                WinRTPropertyDefinition(name = "Title", typeName = "String", getterMethodName = "get_Title", getterMethodRowId = 20),
                            ),
                            events = listOf(
                                WinRTEventDefinition(name = "Updated", delegateTypeName = "Sample.Foundation.WidgetHandler", addMethodRowId = 21, removeMethodRowId = 22),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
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
        val baseContents = filesByName.getValue("IWidgetBase.kt").contents
        val widgetContents = filesByName.getValue("IWidget.kt").contents

        assertTrue(baseContents.contains("const val PING_SLOT: Int = 6"))
        assertTrue(widgetContents.contains("const val TITLE_GETTER_SLOT: Int = 6"))
        assertTrue(widgetContents.contains("const val UPDATED_ADD_SLOT: Int = 7"))
        assertTrue(widgetContents.contains("const val UPDATED_REMOVE_SLOT: Int = 8"))
    }

    @Test
    fun renderer_resolves_cross_namespace_projection_supertypes() {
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
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "IWidgetView",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IWidgetBase",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.UI",
                            name = "WidgetView",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidgetBase",
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }

        val interfaceContents = filesByName.getValue("IWidgetView.kt").contents
        val classContents = filesByName.getValue("WidgetView.kt").contents

        assertTrue(interfaceContents.contains("import sample.foundation.IWidgetBase"))
        assertTrue(interfaceContents.contains("interface IWidgetView : IWidgetBase"))
        assertTrue(classContents.contains("import sample.foundation.IWidgetBase"))
        assertTrue(classContents.contains("class WidgetView protected constructor("))
        assertTrue(classContents.contains("IWidgetBase {"))
    }

    @Test
    fun renderer_uses_specialized_attribute_shell_builder() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetAttribute",
                            kind = WinRTTypeKind.RuntimeClass,
                            isAttributeType = true,
                            isSealedType = true,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = ".ctor",
                                    returnTypeName = "Unit",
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
                    ),
                ),
            ),
        )

        val file = KotlinProjectionGenerator().generate(model).single()

        assertTrue(file.contents.contains("public annotation class WidgetAttribute"))
        assertTrue(file.contents.contains("val name: String"))
        assertTrue(file.contents.contains("val version: Long"))
        assertTrue(file.contents.contains("val aliasCode: Char"))
        assertTrue(file.contents.contains("val Category: String = \"\""))
        assertTrue(file.contents.contains("val Enabled: Boolean = false"))
        assertTrue(file.contents.contains("val Priority: Long = 0L"))
        assertTrue(file.contents.contains("val Ratio: Float = 0.0f"))
        assertTrue(file.contents.contains("val SourceType: KClass<*> = Any::class"))
        assertTrue(file.contents.contains("val AliasType: KClass<*> = Any::class"))
        assertTrue(file.contents.contains("attribute WinRT class shell"))
    }

    @Test
    fun generator_emits_custom_winrt_attribute_annotations_with_constructor_and_named_values() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetAttribute",
                            kind = WinRTTypeKind.RuntimeClass,
                            isAttributeType = true,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = ".ctor",
                                    returnTypeName = "Unit",
                                    isRuntimeSpecialName = true,
                                    parameters = listOf(
                                        WinRTParameterDefinition("name", "String"),
                                        WinRTParameterDefinition("version", "UInt32"),
                                    ),
                                ),
                            ),
                            fields = listOf(WinRTFieldDefinition("Category", "String")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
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
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val attributeContents = files.getValue("WidgetAttribute.kt").contents
        val interfaceContents = files.getValue("IWidget.kt").contents

        assertTrue(attributeContents.contains("public annotation class WidgetAttribute("))
        assertTrue(attributeContents.contains("val name: String"))
        assertTrue(attributeContents.contains("val version: Long"))
        assertTrue(attributeContents.contains("val Category: String = \"\""))
        assertTrue(interfaceContents.contains("@WidgetAttribute("))
        assertTrue(interfaceContents.contains("\"alpha\""))
        assertTrue(interfaceContents.contains("7L"))
        assertTrue(interfaceContents.contains("Category = \"ui\""))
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

        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "FundamentalAliases",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("Id", "System.Int32"),
                                WinRTFieldDefinition("Flags", "System.Byte"),
                                WinRTFieldDefinition("Code", "Char16"),
                                WinRTFieldDefinition("Weight", "System.Single"),
                                WinRTFieldDefinition("Name", "System.String"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .single { it.relativePath.endsWith("FundamentalAliases.kt") }
            .contents

        assertTrue(contents, contents.contains("\"struct(Sample.Foundation.FundamentalAliases;c2;u1;i4;string;f4)\""))
        assertTrue(contents, contents.contains("val flags: UByte"))
        assertTrue(contents, contents.containsIgnoringWhitespace("NativeStructField(\"name\", 8, 8)"))
        assertTrue(contents, contents.containsIgnoringWhitespace("NativeStructLayout.fromMetadata(24, 8,"))
        assertTrue(contents, contents.contains("NativeStringMarshaller.fromAbi("))
        assertTrue(contents, contents.contains("NativeStringMarshaller.toOwnedAbi(value.name)"))
        assertTrue(contents, contents.containsIgnoringWhitespace("NativeStringMarshaller.disposeAbi(PlatformAbi.readPointer(PlatformAbi.slice(source, 8, 8)))"))
        assertTrue(contents, contents.contains("hstringMask = 2"))
        assertFalse(contents, Regex("""\bHString\b""").containsMatchIn(contents))
        assertFalse(contents, contents.containsIgnoringWhitespace("IUnknownReference((PlatformAbi.readPointer(PlatformAbi.slice(source, 8, 8))).asRawComPtr()).close()"))
    }

    @Test
    fun generator_classifies_activation_factory_delegate_parameters_from_projection_model() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ChangedCallback",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555551"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    isSpecialName = true,
                                    parameters = listOf(WinRTParameterDefinition("value", "Int")),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555552"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Create",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(WinRTParameterDefinition("callback", "Sample.Foundation.ChangedCallback")),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555553"),
                        ),
                    ),
                ),
            ),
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
    fun generator_composes_projected_interface_input_ccw_from_metadata_shape() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "EventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("C50898F6-C536-5F47-8583-8B2C2438A13B"),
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
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ChangedHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555550"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "System.Object"),
                                        WinRTParameterDefinition("value", "Int"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ICallback",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555551"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetValue",
                                    returnTypeName = "Int",
                                    methodRowId = 6,
                                ),
                                WinRTMethodDefinition(
                                    name = "SetHandler",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("handler", "Sample.Foundation.ChangedHandler"),
                                    ),
                                    methodRowId = 7,
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Changed",
                                    delegateTypeName = "Windows.Foundation.EventHandler<Int>",
                                    addMethodName = "add_Changed",
                                    removeMethodName = "remove_Changed",
                                    addMethodRowId = 8,
                                    removeMethodRowId = 9,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IUnused",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555552"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555553"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Create",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("callback", "Sample.Foundation.ICallback"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555554"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                            ),
                        ),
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
            ccwFactories.contains("private object ProjectedInterfaceCcwDefinitionHolder_Sample_Foundation_ICallback"),
        )
        assertTrue(
            ccwFactories,
            ccwFactories.contains(
                "ComWrappersSupport.registerStaticCcwDefinition(ICallback::class,\n" +
                    "        ProjectedInterfaceCcwDefinitionHolder_Sample_Foundation_ICallback.definition)",
            ),
        )
        assertFalse(ccwFactories, ccwFactories.contains("ComWrappersSupport.registerCcwFactory(ICallback::class"))
        assertFalse(
            ccwFactories,
            ccwFactories.contains("createProjectedInterfaceCcwDefinitionFor_Sample_Foundation_ICallback"),
        )
        // C++/WinRT event producers have direct pointer/token entries alongside the scalar getter.
        assertTrue(ccwFactories, ccwFactories.contains("handlerPointer: RawAddress"))
        assertTrue(ccwFactories, ccwFactories.contains("return value.addChanged(handler).value.also"))
        assertTrue(ccwFactories, ccwFactories.contains("value.removeChanged(EventRegistrationToken(token))"))
        val normalizedCcwFactories = ccwFactories.normalizedSource()
        assertEquals(
            3,
            Regex("abiEntryPoint\\s*=\\s*winRTProjectionInboundEntryPoint").findAll(ccwFactories).count(),
        )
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
        assertTrue(ccwFactories, ccwFactories.contains("WinRTDelegateVftblSlots.Invoke"))
        assertTrue(ccwFactories, ccwFactories.contains("managedHandler = { managedValue, rawArgs ->"))
        assertTrue(ccwFactories, normalizedCcwFactories.contains("WinRTBorrowedDelegateReference(__delegatePointer,"))
        assertFalse(ccwFactories, setHandlerMethod.contains("ParameterizedInterfaceId.createFromSignature"))
        assertTrue(filesByName.values.any { it.contents.contains("Guid(\"$eventHandlerIntInterfaceId\")") })
        assertFalse(ccwFactories, ccwFactories.contains("val __delegateInterfaceId ="))
        assertFalse(ccwFactories, ccwFactories.contains("Guid.fromAbiWords("))
        assertFalse(ccwFactories, ccwFactories.contains("Guid(\"$eventHandlerIntInterfaceId\")"))
        assertFalse(ccwFactories, ccwFactories.contains("private object __ClosedDelegateInterfaceId_"))
        assertFalse(ccwFactories, ccwFactories.contains("private val __closedDelegateInterfaceId_changed_add_slot"))
        assertFalse(
            ccwFactories,
            ccwFactories.contains("val __delegateInterfaceId = Guid(\"$eventHandlerIntInterfaceId\")"),
        )
        assertFalse(ccwFactories, ccwFactories.contains(".let { __closedDelegateInterfaceId"))
        assertFalse(ccwFactories, ccwFactories.contains("__native.invoke(listOf("))
        assertFalse(ccwFactories, ccwFactories.contains("IUnused::class"))
        assertFalse(ccwFactories, ccwFactories.contains("IEvents"))

        val scopedHolderNames = listOf("sample-lib.jar", "sample-app.jar").map { owner ->
            val scopedFactories = KotlinProjectionGenerator(
                emitSupportFiles = true,
                supportOwnerIdentity = owner,
            )
                .generate(model)
                .single { file -> file.relativePath.substringAfterLast('/').startsWith("WinRTProjectedInterfaceCcwFactories_") }
                .contents
            requireNotNull(
                Regex("private object (ProjectedInterfaceCcwDefinitionHolder_[A-Za-z0-9_]+)")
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
                                WinRTCustomAttributeDefinition(
                                    typeName = "Windows.Foundation.Metadata.ExperimentalAttribute",
                                ),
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

        assertTrue(contents.contains("@WinRTAttributeUsage("))
        assertTrue(contents.contains("targets = 16L"))
        assertTrue(contents.contains("allowMultiple = true"))
        assertTrue(contents.contains("@WinRTSupportedOSPlatform(\"Windows10.0.14393.0\")"))
        assertTrue(contents.contains("@WinRTContractVersion("))
        assertTrue(contents.contains("contract = \"Windows.Foundation.UniversalApiContract\""))
        assertTrue(contents.contains("version = 196_608L"))
        assertTrue(contents.contains("@WinRTExperimental"))
        assertTrue(contents.contains("val PROJECTED_ATTRIBUTES: List<String>"))
        assertTrue(contents.contains("listOf("))
        assertTrue(contents.contains("System.Runtime.Versioning.SupportedOSPlatform"))
        assertTrue(contents.contains("Windows.Foundation.Metadata.Experimental"))
        assertTrue(groupedContents.contains("@WinRTExperimental"))
        assertTrue(groupedContents.contains("@WinRTContractVersion("))
        assertTrue(groupedContents.contains("val PROJECTED_ATTRIBUTES: List<String>"))
    }

    @Test
    fun generator_rejects_unrenderable_projected_attribute_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555596"),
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
            message.contains(
                "Generator requires interface Sample.Foundation.IWidget type projected attribute Windows.Foundation.Metadata.ContractVersionAttribute to use renderable attribute metadata before projection rendering.",
            ),
        )
    }

    @Test
    fun generator_renders_contract_version_attribute_with_type_contract_argument() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "FoundationContract",
                            kind = WinRTTypeKind.Struct,
                            isApiContract = true,
                            customAttributes = listOf(
                                WinRTCustomAttributeDefinition(
                                    typeName = "Windows.Foundation.Metadata.ContractVersionAttribute",
                                    fixedArguments = listOf(
                                        WinRTCustomAttributeValue.IntegralValue(0x00040000),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator().generate(model).single { it.relativePath.endsWith("FoundationContract.kt") }.contents

        assertTrue(contents.contains("@WinRTContractVersion("))
        assertTrue(contents.contains("contract = \"Windows.Foundation.FoundationContract\""))
        assertTrue(contents.contains("version = 262_144L"))
    }
}
