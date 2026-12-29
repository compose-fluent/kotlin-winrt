package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.compiler.NativeProjectionEvidence
import io.github.composefluent.winrt.metadata.semanticHelpers

import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryKind
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryShape
import io.github.composefluent.winrt.metadata.WinRTEnumMemberDefinition
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTGenericParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataSource
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTParameterDirection
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTWindowsSdkContract
import io.github.composefluent.winrt.metadata.WinRTWindowsSdkSelection
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTComInteropAdapters
import io.github.composefluent.winrt.metadata.WinRTComInteropMethodDescriptor
import io.github.composefluent.winrt.metadata.WinRTComInteropParameterDescriptor
import io.github.composefluent.winrt.metadata.WinRTComInteropParameterType
import io.github.composefluent.winrt.metadata.WinRTComInteropResultDescriptor
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import io.github.composefluent.winrt.runtime.WinRTCollectionInterfaceIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile

class KotlinProjectionSupportTest {
    @get:Rule
    val temporary = TemporaryFolder.builder().assureDeletion().build()

    @Test
    fun generator_emits_reference_writer_support_handoffs_when_enabled() {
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
                            name = "TypedEventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555556"),
                            genericParameterCount = 2,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "T0"),
                                        WinRTParameterDefinition("args", "T1"),
                                    ),
                                ),
                            ),
                        ),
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
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IBox",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555568"),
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
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555553"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "EchoObject",
                                    returnTypeName = "System.Object",
                                    parameters = listOf(
                                        WinRTParameterDefinition("input", "System.Object"),
                                    ),
                                    methodRowId = 6,
                                ),
                                WinRTMethodDefinition(
                                    name = "EchoWidget",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("input", "Sample.Foundation.Widget"),
                                    ),
                                    methodRowId = 7,
                                ),
                                WinRTMethodDefinition(
                                    name = "RoundTripPoint",
                                    returnTypeName = "Sample.Foundation.WidgetPoint",
                                    parameters = listOf(
                                        WinRTParameterDefinition("point", "Sample.Foundation.WidgetPoint"),
                                    ),
                                    methodRowId = 8,
                                ),
                                WinRTMethodDefinition(
                                    name = "RoundTripHandler",
                                    returnTypeName = "Sample.Foundation.WidgetHandler",
                                    parameters = listOf(
                                        WinRTParameterDefinition("handler", "Sample.Foundation.WidgetHandler"),
                                    ),
                                    methodRowId = 9,
                                ),
                                WinRTMethodDefinition(
                                    name = "SumValues",
                                    returnTypeName = "Int",
                                    parameters = listOf(
                                        WinRTParameterDefinition("values", "Array<Int>", isInParameter = true),
                                    ),
                                    methodRowId = 10,
                                ),
                                WinRTMethodDefinition(
                                    name = "RoundTripNames",
                                    returnTypeName = "Array<String>",
                                    parameters = listOf(
                                        WinRTParameterDefinition("names", "Array<String>", isInParameter = true),
                                    ),
                                    methodRowId = 11,
                                ),
                                WinRTMethodDefinition(
                                    name = "FillNames",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            "names",
                                            "Array<String>",
                                            isOutParameter = true,
                                        ),
                                    ),
                                    methodRowId = 12,
                                ),
                                WinRTMethodDefinition(
                                    name = "ReceiveNames",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("names", "Array<String>", typeIsByRef = true, isOutParameter = true),
                                    ),
                                    methodRowId = 13,
                                ),
                                WinRTMethodDefinition(
                                    name = "ReceiveNamesForPrefix",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("prefix", "String"),
                                        WinRTParameterDefinition("names", "Array<String>", typeIsByRef = true, isOutParameter = true),
                                    ),
                                    methodRowId = 14,
                                ),
                                WinRTMethodDefinition(
                                    name = "RoundTripGeneric",
                                    returnTypeName = "M0",
                                    genericParameterCount = 1,
                                    genericParameters = listOf(WinRTGenericParameterDefinition("M0", 0)),
                                    parameters = listOf(
                                        WinRTParameterDefinition("value", "M0"),
                                    ),
                                    methodRowId = 15,
                                ),
                                WinRTMethodDefinition(
                                    name = "RoundTripGenericArray",
                                    returnTypeName = "Array<M0>",
                                    genericParameterCount = 1,
                                    genericParameters = listOf(WinRTGenericParameterDefinition("M0", 0)),
                                    parameters = listOf(
                                        WinRTParameterDefinition("values", "Array<M0>", isInParameter = true),
                                    ),
                                    methodRowId = 16,
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Changed",
                                    delegateTypeName = "Windows.Foundation.EventHandler<Int>",
                                    addMethodName = "add_Changed",
                                    removeMethodName = "remove_Changed",
                                    addMethodRowId = 17,
                                    removeMethodRowId = 18,
                                ),
                                WinRTEventDefinition(
                                    name = "Ticked",
                                    delegateTypeName = "Sample.Foundation.WidgetHandler",
                                    addMethodName = "add_Ticked",
                                    removeMethodName = "remove_Ticked",
                                    addMethodRowId = 19,
                                    removeMethodRowId = 20,
                                ),
                                WinRTEventDefinition(
                                    name = "Typed",
                                    delegateTypeName = "Windows.Foundation.TypedEventHandler<Sample.Foundation.Widget,Int>",
                                    addMethodName = "add_Typed",
                                    removeMethodName = "remove_Typed",
                                    addMethodRowId = 21,
                                    removeMethodRowId = 22,
                                ),
                                WinRTEventDefinition(
                                    name = "MapChanged",
                                    delegateTypeName = "Windows.Foundation.Collections.MapChangedEventHandler<String,Int>",
                                    addMethodName = "add_MapChanged",
                                    removeMethodName = "remove_MapChanged",
                                    addMethodRowId = 23,
                                    removeMethodRowId = 24,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetPoint",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition(name = "X", typeName = "Float"),
                                WinRTFieldDefinition(name = "Y", typeName = "Float"),
                            ),
                        ),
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
                                        WinRTParameterDefinition("value", "Int"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "DefaultWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(isActivatable = true),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IWidget",
                                    isDefault = true,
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
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                                factories = listOf(
                                    WinRTAttributedFactoryShape(
                                        interfaceName = "Sample.Foundation.IWidgetFactory",
                                        kind = WinRTAttributedFactoryKind.Activatable,
                                    ),
                                    composableFactory("Sample.Foundation.IComposableWidgetFactory"),
                                ),
                            ),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IWidget",
                                    isDefault = true,
                                    isOverridable = true,
                                ),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "boxed",
                                    returnTypeName = "Windows.Foundation.IReference<Int>",
                                ),
                                WinRTMethodDefinition(
                                    name = "boxedPoint",
                                    returnTypeName = "Sample.Foundation.IBox<Sample.Foundation.WidgetPoint>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555554"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    methodRowId = 13,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IComposableWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555556"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("baseInterface", "System.Object"),
                                        WinRTParameterDefinition("innerInterface", "System.Object"),
                                    ),
                                    methodRowId = 15,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555557"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Describe",
                                    returnTypeName = "String",
                                    parameters = listOf(
                                        WinRTParameterDefinition("prefix", "String"),
                                    ),
                                    methodRowId = 14,
                                ),
                                WinRTMethodDefinition(
                                    name = "TryDescribe",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(
                                        WinRTParameterDefinition("prefix", "String"),
                                        WinRTParameterDefinition(
                                            name = "description",
                                            typeName = "String",
                                            direction = WinRTParameterDirection.Out,
                                            typeIsByRef = true,
                                            isOutParameter = true,
                                        ),
                                    ),
                                    methodRowId = 16,
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IKeyValuePair",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555550"),
                            genericParameterCount = 2,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IIterable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-55555555554f"),
                            genericParameterCount = 1,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-55555555554e"),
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
                            name = "IObservableMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555557"),
                            genericParameterCount = 2,
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IMap<T0, T1>",
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "MapChanged",
                                    delegateTypeName = "Windows.Foundation.Collections.MapChangedEventHandler<T0,T1>",
                                    addMethodName = "add_MapChanged",
                                    removeMethodName = "remove_MapChanged",
                                    addMethodRowId = 10,
                                    removeMethodRowId = 11,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IPropertySet",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-55555555555a"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IObservableMap<String, System.Object>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IMapChangedEventArgs",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555558"),
                            genericParameterCount = 1,
                            properties = listOf(
                                WinRTPropertyDefinition("CollectionChange", "Windows.Foundation.Collections.CollectionChange", getterMethodName = "get_CollectionChange"),
                                WinRTPropertyDefinition("Key", "T0", getterMethodName = "get_Key"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "CollectionChange",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("Reset", 0u),
                                WinRTEnumMemberDefinition("ItemInserted", 1u),
                                WinRTEnumMemberDefinition("ItemRemoved", 2u),
                                WinRTEnumMemberDefinition("ItemChanged", 3u),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "MapChangedEventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555559"),
                            genericParameterCount = 2,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            "sender",
                                            "Windows.Foundation.Collections.IObservableMap<T0,T1>",
                                        ),
                                        WinRTParameterDefinition(
                                            "event",
                                            "Windows.Foundation.Collections.IMapChangedEventArgs<T0>",
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Windows.UI.Core",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.UI.Core",
                            name = "ICoreDispatcher",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555560"),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "AcceleratorKeyActivated",
                                    delegateTypeName = "Windows.Foundation.TypedEventHandler<Windows.UI.Core.ICoreDispatcher,Windows.UI.Core.AcceleratorKeyEventArgs>",
                                    addMethodName = "add_AcceleratorKeyActivated",
                                    removeMethodName = "remove_AcceleratorKeyActivated",
                                    addMethodRowId = 12,
                                    removeMethodRowId = 13,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.UI.Core",
                            name = "AcceleratorKeyEventArgs",
                            kind = WinRTTypeKind.RuntimeClass,
                            iid = Guid("11111111-2222-3333-4444-555555555564"),
                            defaultInterfaceName = "Windows.UI.Core.IAcceleratorKeyEventArgs",
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.UI.Core",
                            name = "IAcceleratorKeyEventArgs",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555567"),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Dispatching",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Dispatching",
                            name = "IDispatcherQueueTimer",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555565"),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Tick",
                                    delegateTypeName = "Windows.Foundation.TypedEventHandler<Microsoft.UI.Dispatching.DispatcherQueueTimer,System.Object>",
                                    addMethodName = "add_Tick",
                                    removeMethodName = "remove_Tick",
                                    addMethodRowId = 14,
                                    removeMethodRowId = 15,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Dispatching",
                            name = "DispatcherQueueTimer",
                            kind = WinRTTypeKind.RuntimeClass,
                            iid = Guid("11111111-2222-3333-4444-555555555566"),
                            defaultInterfaceName = "Microsoft.UI.Dispatching.IDispatcherQueueTimer",
                        ),
                    ),
                ),
            ),
        )

        fun component(owner: String? = null, jvm: Boolean = true) = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            supportOwnerIdentity = owner,
            emitJvmAuthoringHostExports = jvm,
        ).generate(model).associateBy { it.relativePath.substringAfterLast('/') }

        val files = component()
        assertCompilerSupport(files)
        assertEventProjectionHelpers(files)
        assertAuthoringWrappers(files)
        assertProjectedArrayCalls(model)
        assertAuthoringActivation(files)
        assertAuthoringCcwFactories(files)

        val library = component("sample-component.jar")
        val app = component("sample-app.jar")
        assertOwnerScopedSupport(library, "sample-component.jar", "sample_component_jar")
        assertOwnerScopedSupport(app, "sample-app.jar", "sample_app_jar")
        assertDistinctEventSymbols(library.values, app.values)
        assertScopedHostExports(library)
        assertNativeHostExports(component("sample-component.dll", jvm = false))
    }

    @Test
    fun generator_emits_owner_scoped_winrt_and_wasdk_interop_source_additions() {
        val filesByPath = interopSourceAdditionGenerator()
            .generate(interopSourceAdditionModel())
            .associateBy(KotlinProjectionFile::relativePath)

        val windowNative = filesByPath.getValue("winrt/interop/WindowNative.kt").contents
        assertTrue(windowNative.contains("package winrt.interop"))
        assertTrue(windowNative.contains("public object WindowNative"))
        assertTrue(windowNative.contains("Guid(\"EECDBF0E-BAE9-4CB6-A68E-9598E1CB57BB\")"))
        assertEquals(1, windowNative.projectionCallSiteCount())
        assertTrue(windowNative.contains("val __winrtCallSiteResult: io.github.composefluent.winrt.runtime.RawAddress"))
        assertTrue(windowNative.contains("preventReleaseOnDispose = true"))
        assertTrue(windowNative.contains("kotlin.Int = 3"))
        assertFalse(windowNative.contains("WinRTProjectionIntrinsic"))
        assertFalse(windowNative.contains("ComVtableInvoker"))

        val initializeWithWindow = filesByPath.getValue("winrt/interop/InitializeWithWindow.kt").contents
        assertTrue(initializeWithWindow.contains("public object InitializeWithWindow"))
        assertTrue(initializeWithWindow.contains("Guid(\"3E68D4BD-7135-4D10-8018-9FB6D9F33FA1\")"))
        assertTrue(initializeWithWindow.contains("public fun initialize(target: Any, hwnd: RawAddress)"))
        assertTrue(initializeWithWindow.contains("WinRTModulePlatformAbiCall."))
        assertFalse(initializeWithWindow.contains("WinRTProjectionIntrinsic"))
        assertTrue(initializeWithWindow.contains("preventReleaseOnDispose = true"))
        assertFalse(initializeWithWindow.contains("ComVtableInvoker"))

        val inputPaneInterop = filesByPath.getValue("windows/ui/viewmanagement/InputPaneInterop.kt").contents
        assertTrue(inputPaneInterop.contains("package windows.ui.viewmanagement"))
        assertTrue(inputPaneInterop.contains("public object InputPaneInterop"))
        assertTrue(inputPaneInterop.contains("Guid(\"75CF2C57-9195-4931-8332-F0B409E916AF\")"))
        assertTrue(inputPaneInterop.contains("public fun getForWindow(appWindow: RawAddress): InputPane"))
        assertTrue(inputPaneInterop.contains("ActivationFactory.get(InputPane.Metadata.TYPE_NAME, I_INPUT_PANE_INTEROP_IID)"))
        assertTrue(inputPaneInterop.contains("InputPane.Metadata.DEFAULT_INTERFACE_IID"))
        assertTrue(inputPaneInterop.contains("InputPane.Metadata.wrap("))
        assertTrue(inputPaneInterop.contains("WinRTModulePlatformAbiCall."))
        assertFalse(inputPaneInterop.contains("WinRTProjectionIntrinsic"))
        assertTrue(inputPaneInterop.contains("6,"))
        assertFalse(inputPaneInterop.contains("ComVtableInvoker"))

        val win32Interop = filesByPath.getValue("microsoft/ui/Win32Interop.kt").contents
        assertTrue(win32Interop.contains("package microsoft.ui"))
        assertTrue(win32Interop.contains("public object Win32Interop"))
        assertTrue(win32Interop.contains("Windowing_GetWindowIdFromWindow"))
        assertTrue(win32Interop.contains("Windowing_GetIconFromIconId"))
        assertTrue(win32Interop.contains("Microsoft.Internal.FrameworkUdk.dll"))
        assertTrue(win32Interop.contains("WinRTNativeExportInvoker.invokeHResultAddressAddress"))
        assertTrue(win32Interop.contains("WinRTNativeExportInvoker.invokeHResultStruct8Address"))

        val namespaceAdditions = filesByPath.getValue("io/github/composefluent/winrt/projections/support/WinRTNamespaceAdditions.kt").contents
        assertTrue(namespaceAdditions.contains("microsoft.ui.Win32Interop"))
        assertTrue(namespaceAdditions.contains("windows.ui.viewmanagement.InputPaneInterop"))
        assertTrue(namespaceAdditions.contains("winrt.interop.WindowNative"))
        assertTrue(namespaceAdditions.contains("winrt.interop.InitializeWithWindow"))

        val sourceAdditions = filesByPath.getValue("kotlin-winrt-support/source-additions.tsv").contents
        assertEquals(
            (setOf("microsoft.ui.Win32Interop") + windowsComInteropSourceAdditionTypeNames)
                .sorted()
                .joinToString(separator = "\n", prefix = "generatedTypeName\n", postfix = "\n"),
            sourceAdditions,
        )
    }

    @Test
    fun generator_emits_runtime_class_and_unit_com_interop_methods_from_catalog() {
        val filesByPath = interopSourceAdditionGenerator()
            .generate(interopSourceAdditionModel())
            .associateBy(KotlinProjectionFile::relativePath)
        val runtimeMethods = listOf(
            RuntimeComInteropExpectation(
                "windows/applicationmodel/datatransfer/DataTransferManagerInterop.kt",
                "3A3DCD6C-3EAB-43DC-BCDE-45671CE800C8",
                "public fun getForWindow(appWindow: RawAddress): DataTransferManager",
                3,
            ),
            RuntimeComInteropExpectation(
                "windows/applicationmodel/datatransfer/dragdrop/core/DragDropManagerInterop.kt",
                "5AD8CBA7-4C01-4DAC-9074-827894292D63",
                "public fun getForWindow(appWindow: RawAddress): CoreDragDropManager",
                6,
            ),
            RuntimeComInteropExpectation(
                "windows/graphics/display/DisplayInformationInterop.kt",
                "7449121C-382B-4705-8DA7-A795BA482013",
                "public fun getForMonitor(monitor: RawAddress): DisplayInformation",
                7,
            ),
            RuntimeComInteropExpectation(
                "windows/graphics/printing/PrintManagerInterop.kt",
                "C5435A42-8D43-4E7B-A68A-EF311E392087",
                "public fun getForWindow(appWindow: RawAddress): PrintManager",
                6,
            ),
            RuntimeComInteropExpectation(
                "windows/media/SystemMediaTransportControlsInterop.kt",
                "DDB0472D-C911-4A1F-86D9-DC3D71A95F5A",
                "public fun getForWindow(appWindow: RawAddress): SystemMediaTransportControls",
                6,
            ),
            RuntimeComInteropExpectation(
                "windows/media/playto/PlayToManagerInterop.kt",
                "24394699-1F2C-4EB3-8CD7-0EC1DA42A540",
                "public fun getForWindow(appWindow: RawAddress): PlayToManager",
                6,
            ),
            RuntimeComInteropExpectation(
                "windows/ui/applicationsettings/AccountsSettingsPaneInterop.kt",
                "D3EE12AD-3865-4362-9746-B75A682DF0E6",
                "public fun getForWindow(appWindow: RawAddress): AccountsSettingsPane",
                6,
            ),
            RuntimeComInteropExpectation(
                "windows/ui/input/RadialControllerConfigurationInterop.kt",
                "787CDAAC-3186-476D-87E4-B9374A7B9970",
                "public fun getForWindow(hwnd: RawAddress): RadialControllerConfiguration",
                6,
            ),
            RuntimeComInteropExpectation(
                "windows/ui/input/RadialControllerInterop.kt",
                "1B0535C9-57AD-45C1-9D79-AD5C34360513",
                "public fun createForWindow(hwnd: RawAddress): RadialController",
                6,
            ),
            RuntimeComInteropExpectation(
                "windows/ui/input/core/RadialControllerIndependentInputSourceInterop.kt",
                "3D577EFF-4CEE-11E6-B535-001BDC06AB3B",
                "public fun createForWindow(hwnd: RawAddress): RadialControllerIndependentInputSource",
                6,
            ),
            RuntimeComInteropExpectation(
                "windows/ui/input/spatial/SpatialInteractionManagerInterop.kt",
                "5C4EE536-6A98-4B86-A170-587013D6FD4B",
                "public fun getForWindow(window: RawAddress): SpatialInteractionManager",
                6,
            ),
            RuntimeComInteropExpectation(
                "windows/ui/viewmanagement/InputPaneInterop.kt",
                "75CF2C57-9195-4931-8332-F0B409E916AF",
                "public fun getForWindow(appWindow: RawAddress): InputPane",
                6,
            ),
            RuntimeComInteropExpectation(
                "windows/ui/viewmanagement/UIViewSettingsInterop.kt",
                "3694DBF9-8F68-44BE-8FF5-195C98EDE8A6",
                "public fun getForWindow(hwnd: RawAddress): UIViewSettings",
                6,
            ),
        )

        runtimeMethods.forEach { expected ->
            val source = filesByPath.getValue(expected.relativePath).contents
            assertTrue(expected.relativePath, source.contains("Guid(\"${expected.queryIid}\")"))
            assertTrue(expected.relativePath, source.contains(expected.publicSignature))
            assertTrue(expected.relativePath, source.contains("Metadata.wrap("))
            assertTrue(expected.relativePath, source.contains("WinRTModulePlatformAbiCall."))
            assertTrue(expected.relativePath, source.contains("${expected.slot},"))
            assertFalse(expected.relativePath, source.contains("WinRTProjectionIntrinsic"))
            assertFalse(expected.relativePath, source.contains("ComVtableInvoker"))
        }

        val dataTransfer = filesByPath.getValue("windows/applicationmodel/datatransfer/DataTransferManagerInterop.kt").contents
        assertTrue(dataTransfer.contains("Guid(\"A5CAEE9B-8708-49D1-8D36-67D25A8DA00C\")"))
        assertTrue(dataTransfer.contains("public fun showShareUIForWindow(appWindow: RawAddress)"))
        assertTrue(dataTransfer.contains("WinRTModulePlatformAbiCall."))
        assertFalse(dataTransfer.contains("WinRTProjectionIntrinsic"))
        assertTrue(dataTransfer.contains("4,"))

        val playTo = filesByPath.getValue("windows/media/playto/PlayToManagerInterop.kt").contents
        assertTrue(playTo.contains("public fun showPlayToUIForWindow(appWindow: RawAddress)"))
        assertTrue(playTo.contains("WinRTModulePlatformAbiCall."))
        assertFalse(playTo.contains("WinRTProjectionIntrinsic"))
        assertTrue(playTo.contains("7,"))

        windowsComInteropSourceAdditionTypeNames.forEach { typeName ->
            val relativePath = typeName.replace('.', '/') + ".kt"
            assertTrue("Missing catalog helper source $relativePath", relativePath in filesByPath)
        }

        WinRTComInteropAdapters.all.forEach { adapter ->
            val source = filesByPath.getValue("${adapter.projectedTypeName.replace('.', '/')}.kt").contents
            assertFalse(source, source.contains("WinRTProjectionIntrinsic"))
            adapter.methods.forEach { method ->
                val parameters = method.parameters.joinToString(", ") { parameter ->
                    "${parameter.name}: ${comInteropGeneratedParameterType(parameter)}"
                }
                val returnType = comInteropGeneratedReturnType(method.result)
                val signature = if (returnType == null) {
                    "public fun ${method.name}($parameters) {"
                } else {
                    "public fun ${method.name}($parameters): $returnType"
                }
                assertTrue(
                    "Missing catalog method signature ${adapter.projectedTypeName}.${method.name}",
                    source.contains(signature),
                )
                assertTrue(
                    "Missing catalog vtable slot ${adapter.projectedTypeName}.${method.name}",
                    source.contains("${method.slot},") || source.contains("kotlin.Int = ${method.slot}"),
                )
            }
        }

        val moduleCallSites = filesByPath.values
            .single { file -> file.relativePath.endsWith("/WinRTModulePlatformAbiCall.kt") }
            .contents
        assertTrue(moduleCallSites.projectionCallSiteCount() > 0)
        assertTrue(moduleCallSites.contains("IInspectableReference"))
        assertTrue(moduleCallSites.contains("): Unit"))
        val declaredReferences = moduleCallSites.split("@WinRTProjectionAbiType(").drop(1)
            .filter { it.substringBefore(")").contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE") }
        assertTrue(declaredReferences.all { it.substringBefore(")").contains("Windows.Foundation.IAsync") })
        assertFalse(moduleCallSites.contains("winRTProjectionMarshaler("))
    }

    @Test
    fun com_interop_renderer_rejects_unsupported_catalog_method_shapes() {
        val base = WinRTComInteropAdapters.all.single { adapter -> adapter.name == "InputPaneInterop" }
        val descriptor = base.copy(
            methods = base.methods + WinRTComInteropMethodDescriptor(
                name = "unsupported",
                slot = 99,
                parameters = listOf(
                    WinRTComInteropParameterDescriptor(
                        name = "value",
                        type = WinRTComInteropParameterType.StringValue,
                    ),
                ),
                result = WinRTComInteropResultDescriptor.UnitResult,
            ),
        )

        val failure = runCatching {
            KotlinComInteropSourceRenderer().render(descriptor, interopSourceAdditionModel())
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure?.message.orEmpty().contains("unsupported"))
        assertTrue(failure?.message.orEmpty().contains("InputPaneInterop"))
    }

    @Test
    fun generator_emits_async_com_interop_methods_with_scoped_abi_marshalling() {
        val model = interopSourceAdditionModel()
        val filesByPath = interopSourceAdditionGenerator()
            .generate(model)
            .associateBy(KotlinProjectionFile::relativePath)
        val callSiteSupport = filesByPath.values
            .single { file -> file.relativePath.endsWith("/WinRTModulePlatformAbiCall.kt") }
            .contents
        fun methodBlock(source: String, methodName: String): String {
            val start = source.indexOf("public fun $methodName(")
            assertTrue("Missing $methodName", start >= 0)
            val nextMethod = source.indexOf("\n    public fun ", start + 1)
            val end = if (nextMethod >= 0) nextMethod else source.lastIndexOf("\n}")
            return source.substring(start, end)
        }
        fun callSiteBlock(methodSource: String): String {
            val start = methodSource.indexOf(".use { interop ->")
            assertTrue(methodSource, start >= 0)
            return methodSource.substring(start)
        }
        fun assertOperationId(methodSource: String, signature: WinRTTypeSignature) {
            val iid = ParameterizedInterfaceId.createFromParameterizedInterface(
                io.github.composefluent.winrt.runtime.WinRTAsyncInterfaceIds.IAsyncOperationGeneric, signature,
            )
            val name = requireNotNull(Regex("metadata_[a-f0-9]{16}").find(methodSource)) { methodSource }.value
            assertTrue(callSiteSupport, callSiteSupport.contains("val $name: Guid = Guid(\"$iid\")"))
            assertTrue(callSiteSupport, callSiteSupport.contains("interfaceId = WinRTModulePlatformAbiCall.$name,"))
        }
        fun assertResultIidIsLastAbiArgument(methodSource: String) {
            val callSite = callSiteBlock(methodSource)
            val resultIidIndex = callSite.lastIndexOf("resultIid")
            assertTrue(callSite, resultIidIndex >= 0)
            assertFalse(
                callSite,
                callSite.substring(resultIidIndex + "resultIid".length).contains("val __winrtCallSiteArgument"),
            )
        }

        val printManager = filesByPath.getValue("windows/graphics/printing/PrintManagerInterop.kt").contents
        val showPrintUi = methodBlock(printManager, "showPrintUIForWindowAsync")
        assertTrue(showPrintUi.contains("public fun showPrintUIForWindowAsync(appWindow: RawAddress): WinRTAsyncOperationReference<Boolean>"))
        assertOperationId(showPrintUi, WinRTTypeSignature.boolean())
        assertTrue(callSiteBlock(showPrintUi).contains("Windows.Foundation.IAsyncOperation<Boolean>"))
        assertFalse(printManager.contains("WinRTProjectionIntrinsic"))
        assertTrue(callSiteSupport.contains("WinRTAsyncProjectionInterop.fromOwnedOperation<Boolean>("))

        val userConsent = filesByPath.getValue("windows/security/credentials/ui/UserConsentVerifierInterop.kt").contents
        val requestVerification = methodBlock(userConsent, "requestVerificationForWindowAsync")
        assertTrue(requestVerification.contains("public fun requestVerificationForWindowAsync(appWindow: RawAddress, message: String): WinRTAsyncOperationReference<UserConsentVerificationResult>"))
        assertOperationId(
            requestVerification,
            WinRTTypeSignature.enum("Windows.Security.Credentials.UI.UserConsentVerificationResult", WinRTTypeSignature.int32()),
        )
        val requestVerificationCallSite = callSiteBlock(requestVerification)
        assertTrue(
            requestVerificationCallSite,
            requestVerificationCallSite.normalizedSource()
                .contains("val __winrtCallSiteArgument3: kotlin.String = message"),
        )
        assertFalse(userConsent.contains("HString.createReference"))
        assertFalse(userConsent.contains("__messageAbi"))
        assertTrue(userConsent.contains("resultIid,"))
        assertTrue(callSiteSupport.contains("fromOwnedOperation<UserConsentVerificationResult>("))

        val webAuthentication = filesByPath
            .getValue("windows/security/authentication/web/core/WebAuthenticationCoreManagerInterop.kt")
            .contents
        val requestToken = methodBlock(webAuthentication, "requestTokenForWindowAsync")
        val requestTokenWithWebAccount = methodBlock(webAuthentication, "requestTokenWithWebAccountForWindowAsync")
        assertTrue(requestToken.contains("public fun requestTokenForWindowAsync(appWindow: RawAddress, request: WebTokenRequest): WinRTAsyncOperationReference<WebTokenRequestResult?>"))
        assertTrue(requestTokenWithWebAccount.contains("public fun requestTokenWithWebAccountForWindowAsync(appWindow: RawAddress, request: WebTokenRequest, webAccount: WebAccount): WinRTAsyncOperationReference<WebTokenRequestResult?>"))
        val resultName = "Windows.Security.Authentication.Web.Core.WebTokenRequestResult"
        val resultInterface = requireNotNull(model.typesByQualifiedName[resultName]?.defaultInterfaceName)
        val defaultIid = requireNotNull(model.typesByQualifiedName[resultInterface]?.iid)
        assertOperationId(requestToken, WinRTTypeSignature.runtimeClass(resultName, WinRTTypeSignature.guid(defaultIid)))
        assertFalse(requestToken.contains("WebTokenRequestResult.Metadata.DEFAULT_INTERFACE_IID"))
        assertFalse(webAuthentication.contains("winRTProjectionMarshaler("))
        assertFalse(webAuthentication.contains("ProjectionMarshaler.abi"))
        assertTrue(callSiteSupport.contains("fromOwnedOperation<WebTokenRequestResult?>("))
        assertFalse(webAuthentication.contains("import io.github.composefluent.winrt.runtime.winRTProjectionMarshaler"))
        assertTrue(webAuthentication.contains("import windows.security.credentials.WebAccount"))

        val accountsSettings = filesByPath.getValue("windows/ui/applicationsettings/AccountsSettingsPaneInterop.kt").contents
        val showManageAccounts = methodBlock(accountsSettings, "showManageAccountsForWindowAsync")
        val showAddAccount = methodBlock(accountsSettings, "showAddAccountForWindowAsync")
        assertTrue(showManageAccounts.contains("public fun showManageAccountsForWindowAsync(appWindow: RawAddress): WinRTAsyncActionReference"))
        assertTrue(showAddAccount.contains("public fun showAddAccountForWindowAsync(appWindow: RawAddress): WinRTAsyncActionReference"))
        assertTrue(accountsSettings.contains("WinRTAsyncInterfaceIds.IAsyncAction"))
        assertTrue(callSiteSupport.contains("WinRTAsyncProjectionInterop.fromOwnedAction(__abi)"))

        listOf(showPrintUi, requestVerification, requestToken, requestTokenWithWebAccount, showManageAccounts, showAddAccount)
            .forEach(::assertResultIidIsLastAbiArgument)
        val requestTokenCall = callSiteBlock(requestToken)
        val requestTokenWithWebAccountCall = callSiteBlock(requestTokenWithWebAccount)
        assertTrue(
            requestTokenCall,
            requestTokenCall.contains("val __winrtCallSiteArgument3: WebTokenRequest? = request"),
        )
        assertTrue(
            requestTokenWithWebAccountCall,
            requestTokenWithWebAccountCall.contains("val __winrtCallSiteArgument3: WebTokenRequest? = request"),
        )
        assertTrue(
            requestTokenWithWebAccountCall,
            requestTokenWithWebAccountCall.contains(
                "val __winrtCallSiteArgument4: windows.security.credentials.WebAccount? = webAccount",
            ),
        )
        val resultCodecs = callSiteSupport.split("@WinRTProjectionAbiCodec(").drop(1).map { it.substringBefore(")") }
        assertEquals(4, resultCodecs.size)
        for (codec in resultCodecs) {
            assertTrue(codec, codec.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
            assertTrue(codec, codec.contains("consumesOwnedAbi = true"))
        }
        assertFalse(callSiteSupport.contains("IUnknownReference"))
        assertFalse(callSiteSupport.contains("role = WinRTProjectionAbiCodecRole.TO_ABI"))
        assertFalse(callSiteSupport.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))

        listOf(printManager, userConsent, webAuthentication, accountsSettings).forEach { source ->
            assertFalse(source, source.contains("__asyncReference"))
            assertFalse(source, source.contains(".pointer.asRawAddress()"))
            assertFalse(source, source.contains("WinRTAsyncProjectionInterop"))
            assertTrue(source, source.contains("WINRT_E_NULL_ABI_RETURN"))
            assertFalse(source.contains("WinRTProjectionIntrinsic"))
            assertFalse(source.contains("ComVtableInvoker"))
            assertFalse(source.contains("invokeGenericArgs"))
        }
    }

    @Test
    fun generator_canonicalizes_arity_qualified_com_interop_catalog_imports_against_base_named_metadata_definition() {
        val filesByPath = interopSourceAdditionGenerator()
            .generate(interopSourceAdditionModel())
            .associateBy(KotlinProjectionFile::relativePath)

        listOf(
            "windows/graphics/printing/PrintManagerInterop.kt",
            "windows/security/authentication/web/core/WebAuthenticationCoreManagerInterop.kt",
            "windows/security/credentials/ui/UserConsentVerifierInterop.kt",
        ).forEach { relativePath ->
            val source = filesByPath.getValue(relativePath).contents
            assertTrue(source, source.contains("import windows.foundation.IAsyncOperation"))
            assertFalse(source, source.contains("import windows.foundation.IAsyncOperation`1"))
        }
    }

    @Test
    fun generator_suppresses_dependency_owned_interop_source_additions() {
        val filesByPath = interopSourceAdditionGenerator(
            suppressedSourceAdditionTypeNames = windowsComInteropSourceAdditionTypeNames + "microsoft.ui.Win32Interop",
        ).generate(interopSourceAdditionModel()).associateBy(KotlinProjectionFile::relativePath)

        assertFalse("microsoft/ui/Win32Interop.kt" in filesByPath)
        assertFalse("windows/ui/viewmanagement/InputPaneInterop.kt" in filesByPath)
        assertFalse("winrt/interop/InitializeWithWindow.kt" in filesByPath)
        assertFalse("winrt/interop/WindowNative.kt" in filesByPath)
        assertFalse("kotlin-winrt-support/source-additions.tsv" in filesByPath)
        val namespaceAdditions = filesByPath
            .getValue("io/github/composefluent/winrt/projections/support/WinRTNamespaceAdditions.kt")
            .contents
        (windowsComInteropSourceAdditionTypeNames + "microsoft.ui.Win32Interop").forEach { typeName ->
            assertFalse(typeName, namespaceAdditions.contains(typeName))
        }
    }

    @Test
    fun only_native_business_interop_objects_are_marked_for_lazy_evidence() {
        val generator = interopSourceAdditionGenerator()
        val model = interopSourceAdditionModel()
        val marker = NativeProjectionEvidence.LAZY_OBJECT_MARKER
        assertFalse(generator.generate(model).any { marker in it.contents })
        val output = Files.createTempDirectory("interop-overlays")
        try {
            generator.generateBusinessOverlaysTo(model, output)
            val marked = output.toFile().walkTopDown().filter { it.isFile && marker in it.readText() }
                .map { it.relativeTo(output.toFile()).invariantSeparatorsPath }.toSet()
            assertEquals(setOf("winrt/interop/WindowNative.kt", "winrt/interop/InitializeWithWindow.kt"), marked)
        } finally {
            output.toFile().deleteRecursively()
        }
    }

    @Test
    fun generator_emits_winrt_interop_source_additions_for_windows_projection_owner() {
        val filesByPath = interopSourceAdditionGenerator()
            .generate(
                WinRTMetadataModel(
                    namespaces = listOf(
                        WinRTNamespace(
                            name = "Windows.Foundation",
                            types = listOf(
                                WinRTTypeDefinition(
                                    namespace = "Windows.Foundation",
                                    name = "IStringable",
                                    kind = WinRTTypeKind.Interface,
                                ),
                            ),
                        ),
                    ),
                    windowsSdkSelections = windowsSdkSelections(1),
                ),
            )
            .associateBy(KotlinProjectionFile::relativePath)

        assertTrue("winrt/interop/WindowNative.kt" in filesByPath)
        assertTrue("winrt/interop/InitializeWithWindow.kt" in filesByPath)
        assertTrue(
            filesByPath.getValue("kotlin-winrt-support/source-additions.tsv").contents.contains("winrt.interop.WindowNative"),
        )
    }

    @Test
    fun generator_preserves_caller_windows_sdk_selection_after_include_model_completion() {
        val fixture = supplementalWindowsSdkFixture()
        val model = interopSourceAdditionModel()
        val projectionContext = WinRTMetadataProjectionContext(
            sources = listOf(
                WinRTMetadataSource.windowsSdk(
                    version = fixture.version,
                    sdkRoot = fixture.root,
                ),
            ),
            include = setOf("SimpleMathComponent") + model.namespaces.map(WinRTNamespace::name),
        )

        val filesByPath = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = projectionContext,
        )
            .generate(model)
            .associateBy(KotlinProjectionFile::relativePath)

        assertTrue(projectionContext.sources.single() is WinRTMetadataSource.WindowsSdk)
        windowsComInteropSourceAdditionTypeNames.forEach { typeName ->
            assertTrue("Missing UAC-gated helper $typeName", "${typeName.replace('.', '/')}.kt" in filesByPath)
        }
        assertTrue(
            filesByPath.getValue("kotlin-winrt-support/source-additions.tsv").contents.contains(
                "windows.security.authentication.web.core.WebAuthenticationCoreManagerInterop",
            ),
        )
    }

    @Test
    fun generator_preserves_supplemental_windows_sdk_selection_after_include_model_completion() {
        val fixture = supplementalWindowsSdkFixture(universalApiContractMajorVersion = 15)
        val model = interopSourceAdditionModel().copy(windowsSdkSelections = windowsSdkSelections(1))
        val projectionContext = WinRTMetadataProjectionContext(
            sources = listOf(
                WinRTMetadataSource.windowsSdk(
                    version = fixture.version,
                    sdkRoot = fixture.root,
                ),
            ),
            include = setOf("SimpleMathComponent") + model.namespaces.map(WinRTNamespace::name),
        )

        val filesByPath = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = projectionContext,
        )
            .generate(model)
            .associateBy(KotlinProjectionFile::relativePath)

        assertTrue("windows/graphics/display/DisplayInformationInterop.kt" in filesByPath)
        assertTrue(
            filesByPath.getValue("kotlin-winrt-support/source-additions.tsv").contents.contains(
                "windows.graphics.display.DisplayInformationInterop",
            ),
        )
    }

    @Test
    fun generator_emits_dispatcher_queue_coroutine_dispatcher_projection_addition() {
        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(dispatcherQueueModel(includeHandler = true))
            .associateBy { file -> file.relativePath.substringAfterLast('/') }

        val addition = filesByName.getValue("DispatcherQueueCoroutineDispatcher.kt").contents
        assertTrue(addition.contains("package microsoft.ui.dispatching"))
        assertTrue(addition.contains("@OptIn(InternalWinRTApi::class)"))
        assertTrue(addition.contains("public class DispatcherQueueCoroutineDispatcher"))
        assertTrue(addition.contains(": CoroutineDispatcher()"))
        assertTrue(addition.contains("private val dispatcherQueue: DispatcherQueue"))
        assertTrue(addition.contains("private val drainHandler: DispatcherQueueHandler = DispatcherQueueHandler"))
        assertTrue(addition.contains("override fun dispatch(context: CoroutineContext, block: Runnable)"))
        assertTrue(addition.contains("public fun post(action: () -> Unit): Boolean"))
        assertTrue(addition.contains("dispatcherQueue.tryEnqueue(drainHandler)"))
        assertTrue(addition.contains("DispatcherQueueHandler(posts::drain)"))
        assertTrue(addition.contains("posts.post(action, enqueue)"))
        assertFalse(addition.contains("removeAt(0)"))
        assertTrue(addition.contains("public fun DispatcherQueue.asCoroutineDispatcher(): DispatcherQueueCoroutineDispatcher"))
        assertFalse(addition.contains("enqueueReusable"))
    }

    @Test
    fun reference_recipe_shares_executable_business_overlays_and_demand_owns_only_projection_files() {
        val output = Files.createTempDirectory("dispatcher-overlays")
        try {
            val model = dispatcherQueueModel(includeHandler = true)
            val reference = KotlinProjectionGenerator(emitSupportFiles = true, referenceProjection = true, supportOwnerIdentity = "app")
            val root = output.resolve("reference")
            val path = "microsoft/ui/dispatching/DispatcherQueueCoroutineDispatcher.kt"
            reference.generateReferenceTo(model, root)
            val overlay = root.resolve(NativeProjectionRecipe.BUSINESS_OVERLAYS_DIRECTORY)
            val marker = overlay.resolve(NativeProjectionRecipe.BUSINESS_OVERLAYS_MARKER)
            assertTrue(Files.isRegularFile(marker))
            assertFalse(Files.exists(root.resolve(path)))
            val recipe = NativeProjectionRecipe.read(root.resolve("kotlin-winrt-native-recipe"))
            recipe.generateBusinessOverlays(output.resolve("fallback"))
            assertEquals(Files.readString(overlay.resolve(path)), Files.readString(output.resolve("fallback").resolve(path)))
            val usage = io.github.composefluent.winrt.compiler.ProjectionUsage(
                recipe.ownedTypes, emptySet(), emptySet(), emptySet(), emptySet(),
            )
            val implementation = output.resolve("implementation")
            ProjectionImplementationPlan(listOf(recipe), listOf(usage)).generate(recipe, implementation)
            assertFalse(Files.exists(implementation.resolve(path)))
            assertTrue(implementation.toFile().walk().filter { it.extension == "kt" }.all {
                isProjectionImplementationSourceHeader(it.readLines().take(32))
            })
            assertEquals(0, reference.generateReferenceTo(model, root).writtenFiles)
            reference.generateTo(model, root)
            assertFalse(Files.exists(marker))
            assertTrue(Files.isRegularFile(root.resolve(path)))
        } finally { output.toFile().deleteRecursively() }
    }

    @Test
    fun generator_skips_dispatcher_queue_coroutine_dispatcher_without_dispatcher_queue_projection() {
        val files = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(dispatcherQueueHandlerOnlyModel())

        assertFalse(files.any { file -> file.relativePath.endsWith("DispatcherQueueCoroutineDispatcher.kt") })
    }

    @Test
    fun generator_skips_dependency_owned_dispatcher_queue_coroutine_dispatcher() {
        val files = KotlinProjectionGenerator(
            emitSupportFiles = true,
            suppressedProjectionTypeNames = setOf(
                "Microsoft.UI.Dispatching.DispatcherQueue",
                "Microsoft.UI.Dispatching.DispatcherQueueHandler",
            ),
        ).generate(dispatcherQueueModel(includeHandler = true))

        assertFalse(files.any { file -> file.relativePath.endsWith("DispatcherQueueCoroutineDispatcher.kt") })
    }

    @Test
    fun generator_scopes_namespace_addition_entry_to_support_owner() {
        val generatedContents = interopSourceAdditionGenerator(
            supportOwnerIdentity = "sample-lib.jar",
        ).generate(interopSourceAdditionModel()).joinToString("\n", transform = KotlinProjectionFile::contents)

        assertTrue(generatedContents.contains("data class NamespaceAdditionEntry_sample_lib_jar"))
        assertFalse(generatedContents.contains("data class NamespaceAdditionEntry("))
    }

    @Test
    fun generator_projects_mutable_vector_runtime_surface() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "INameVector",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555557"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IVector<String>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "NameVector",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.INameVector",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.INameVector",
                                    isDefault = true,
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
            .getValue("NameVector.kt")
            .contents

        assertTrue(contents, contents.contains("MutableList<String> {"))
        if (contents.contains("_iNameVectorProjection")) {
            assertTrue(contents, contents.contains("_iNameVectorProjection.set(index, element)"))
        } else {
            assertTrue(
                contents,
                contents.contains("override fun set(index: Int, element: String): String") ||
                    contents.contains("WinRTListProjection.fromAbi"),
            )
            if (!contents.contains("WinRTListProjection.fromAbi")) {
                assertTrue(contents, contents.contains("override fun add(index: Int, element: String)"))
                assertTrue(contents, contents.contains("override fun subList(fromIndex: Int, toIndex: Int): MutableList<String>"))
                assertTrue(contents, contents.contains("AbstractMutableList<String>()"))
            }
        }
        assertFalse(contents, contents.contains("Iterable<String> by __iNameVectorIterableCollection"))
        if (!contents.contains("WinRTListProjection.fromAbi")) {
            assertTrue(contents, contents.contains("IVector.Metadata.GETAT_SLOT"))
            assertTrue(contents, contents.contains("IVector.Metadata.SETAT_SLOT"))
            assertTrue(contents, contents.contains("IVector.Metadata.INSERTAT_SLOT"))
            assertTrue(contents, contents.contains("IVector.Metadata.REMOVEAT_SLOT"))
            assertTrue(contents, contents.contains("IVector.Metadata.APPEND_SLOT"))
            assertTrue(contents, contents.contains("IVector.Metadata.CLEAR_SLOT"))
        }
        assertTrue(contents, contents.contains("REQUIRED_MAPPED_HELPER_PLANS"))
        assertTrue(contents, contents.contains("Windows.Foundation.Collections.IVector<String>|IList|idic"))
        assertTrue(contents, contents.contains("removeGeneric=System.Collections.Generic.IEnumerable<String>"))
        assertTrue(contents, contents.contains("ParameterizedInterfaceId.createFromSignature(WinRTCollectionInterfaceIds.vectorSignature(WinRTTypeSignature.string()))"))
        assertFalse(contents, contents.contains("Metadata.acquireInterface(_inner, IVector.Metadata.IID)"))
    }

    private fun assertOwnerScopedSupport(
        files: Map<String, KotlinProjectionFile>,
        owner: String,
        suffix: String,
    ) {
        val manifest = files.getValue("compiler-support.tsv").contents
        assertTrue(manifest.contains("projection-registrar\tio.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic\tprojection-registrar.tsv\t"))
        assertTrue(manifest.contains("\t$owner"))
        assertFalse(manifest.contains("generic-type-instantiation\t"))
        assertFalse(manifest.contains("generic-abi-registry\t"))

        val anchor = files.getValue("WinRTProjectionSupportAnchor_$suffix.kt").contents
        assertTrue(anchor, anchor.contains("@PublishedApi"))
        assertTrue(anchor, anchor.contains("internal fun WinRTProjectionSupportAnchor_${suffix}Initialize()"))
        assertTrue(anchor, anchor.contains("WinRTProjectionSupportIntrinsic.ensureInitialized()"))
        assertEquals(1, files.keys.count { it.startsWith("WinRTProjectionSupportAnchor_") })
        assertTrue(files.keys.any { it.startsWith("WinRTEventProjectionHelper_${suffix}_") })
        assertFalse(files.containsKey("WinRTEventProjectionHelper_000.kt"))

        val generics = files.filterKeys { it.startsWith("WinRTClosedGenericProjectionHelper_${suffix}_") }
            .values.joinToString("\n", transform = KotlinProjectionFile::contents)
        assertTrue(generics.contains("WinRTClosedProjection_"))
        assertTrue(generics.contains("_$suffix"))
    }

    private fun assertDistinctEventSymbols(component: Collection<KotlinProjectionFile>, app: Collection<KotlinProjectionFile>) {
        fun assertDisjoint(pattern: Regex) {
            fun symbols(files: Collection<KotlinProjectionFile>) = files.flatMap { file ->
                pattern.findAll(file.contents).map { it.groupValues[1] }
            }.toSet()
            val first = symbols(component)
            val second = symbols(app)
            assertTrue("Missing event symbols for $pattern", first.isNotEmpty() && second.isNotEmpty())
            assertEquals(emptySet<String>(), first.intersect(second))
        }
        assertDisjoint(Regex("internal (?:class|object) ((?:_EventSource_|WinRTEventProjectionHelper_)[A-Za-z0-9_]+)"))
        assertDisjoint(Regex("internal fun (invokeEvent_[0-9a-f]{16})\\("))
    }

    private fun assertCompilerSupport(filesByName: Map<String, KotlinProjectionFile>) {
        val compilerSupportManifest = filesByName.getValue("compiler-support.tsv").contents
        assertTrue(compilerSupportManifest.contains("kind\tclassName\tsourceFile\tentries\towner"))
        assertTrue(compilerSupportManifest.contains("projection-registrar\tio.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic\tprojection-registrar.tsv"))
        assertFalse(compilerSupportManifest.contains("event-source\t"))
        assertFalse(compilerSupportManifest.contains("generic-type-instantiation\t"))
        assertFalse(compilerSupportManifest.contains("generic-abi-registry\t"))

        val typeShapeDescriptors = filesByName.getValue("type-shape-descriptors.tsv").contents
        assertTrue(typeShapeDescriptors.contains("projectedTypeName\tkey\tvalue"))
        assertTrue(typeShapeDescriptors.contains("\tWRITES_ABI_DECLARATION\t"))
        assertFalse(
            filesByName.values
                .filter { file -> file.relativePath.endsWith(".kt") }
                .any { file -> file.contents.contains("WRITES_ABI_DECLARATION") },
        )

        val closedGenericHelpers = filesByName
            .filterKeys { fileName -> fileName.startsWith("WinRTClosedGenericProjectionHelper_") }
            .values
            .joinToString("\n", transform = KotlinProjectionFile::contents)
        assertTrue(closedGenericHelpers.contains("@file:OptIn(\n  InternalWinRTApi::class,\n  ExperimentalAtomicApi::class,\n)"))
        assertFalse(closedGenericHelpers.contains("AtomicReference<IUnknownReference?>"))
        assertTrue(closedGenericHelpers.contains("@Volatile"))
        assertTrue(closedGenericHelpers.contains("publishGeneratedWinRTObjectReference("))
        assertTrue(closedGenericHelpers.contains("internal object WinRTClosedProjection_"))
        assertTrue(
            closedGenericHelpers,
            closedGenericHelpers.contains("IBox<WidgetPoint>") &&
                closedGenericHelpers.contains("override val `value`: WidgetPoint") &&
                closedGenericHelpers.projectionCallSiteCount() > 0 &&
                closedGenericHelpers.contains("val __winrtCallSiteResult: WidgetPoint") &&
                closedGenericHelpers.contains("winRTProjectionCallSiteArguments("),
        )
        assertTrue(closedGenericHelpers.contains("referenceValueAdapter"))
        assertTrue(closedGenericHelpers.contains("generatedInterface("))
        val generatedKotlin = filesByName.values
            .filter { file -> file.relativePath.endsWith(".kt") }
            .joinToString("\n", transform = KotlinProjectionFile::contents)
        assertTrue(
            generatedKotlin,
            Regex("WinRTClosedProjection_IObservableMap_[A-Za-z0-9_]+\\.wrap")
                .containsMatchIn(generatedKotlin),
        )
        listOf(
            "generic-abi-registry.tsv",
            "generic-instantiations.tsv",
            "WinRTGenericAbiSupport.kt",
            "WinRTGenericAbiSupport_000.kt",
            "WinRTGenericTypeInstantiations.kt",
        ).forEach { staleFileName ->
            assertFalse(filesByName.containsKey(staleFileName))
        }
    }

    private fun assertEventProjectionHelpers(filesByName: Map<String, KotlinProjectionFile>) {
        val eventProjectionHelpers = filesByName.values
            .filter { file -> file.relativePath.contains("/WinRTEventProjectionHelper_") || file.relativePath.contains("/_EventSource_") }
            .joinToString("\n") { file -> file.contents }
        assertFalse(filesByName.containsKey("event-sources.tsv"))
        assertTrue(eventProjectionHelpers.contains("@file:Suppress("))
        assertTrue(eventProjectionHelpers.contains("\"USELESS_IS_CHECK\""))
        assertTrue(eventProjectionHelpers.contains("\"USELESS_CAST\""))
        assertFalse(eventProjectionHelpers.contains("eventSourceEntriesChunk000"))
        assertFalse(eventProjectionHelpers.contains("fun register()"))
        assertFalse(eventProjectionHelpers.contains("eventSourceFactoryFor"))
        assertFalse(eventProjectionHelpers.contains("eventHandlerEventSourceFactoryFor"))
        assertFalse(eventProjectionHelpers.contains("WinRTEventSourceFactory?"))
        assertTrue(eventProjectionHelpers.contains("WinRTEventHandlerBinding<"))
        assertTrue(eventProjectionHelpers, eventProjectionHelpers.contains("argsKind ="))
        assertTrue(eventProjectionHelpers.contains("@WinRTProjectionInboundCallSite"))
        assertTrue(eventProjectionHelpers.contains("handler: EventHandler<Int>"))
        assertTrue(eventProjectionHelpers.contains("sender: Any?"))
        assertTrue(eventProjectionHelpers.contains("args: Int"))
        assertTrue(eventProjectionHelpers.normalizedSource().contains("WinRTEventHandlerBinding<Int>(argsKind ="))
        assertTrue(eventProjectionHelpers.contains("private val binding: WinRTEventBinding<*>"))
        assertTrue(eventProjectionHelpers.normalizedSource().contains("binding.createEvent(objectReference, vtableIndexForAddHandler, xamlLifetime)"))
        assertTrue(eventProjectionHelpers.contains("abiType = \"System.Object\""))
        assertTrue(eventProjectionHelpers.contains("abiType = \"kotlin.Int\""))
        assertTrue(eventProjectionHelpers.contains("handler.invoke(sender, args)"))
        assertTrue(
            eventProjectionHelpers.normalizedSource()
                .contains("abiEntryPoint = winRTProjectionInboundEntryPoint(::invokeEvent_"),
        )
        assertTrue(Regex("internal fun invokeEvent_[0-9a-f]{16}\\(").findAll(eventProjectionHelpers).count() >= 1)
        assertFalse(eventProjectionHelpers.contains("\"_EventSource_Windows_Foundation_TypedEventHandler"))
        assertTrue(eventProjectionHelpers.contains(Regex("""internal class _EventSource_[0-9a-f]{16}""")))
        assertTrue(eventProjectionHelpers.contains("WinRTEventBinding<TypedEventHandler<Widget?, Int>>"))
        // The C++/WinRT TypedEventHandler<TSender, TResult> implementation calls the closed
        // delegate directly. The projected widget sender still follows its borrowed ABI recipe.
        val typedMarshaler = eventProjectionHelpers.substringAfter("WinRTEventBinding<TypedEventHandler<Widget?, Int>>")
            .substringBefore("override fun createEventSourceState").normalizedSource()
        assertTrue(typedMarshaler, typedMarshaler.contains("createEventSourceDelegate(Marshaler.descriptor, handler,"))
        assertTrue(typedMarshaler, typedMarshaler.contains("winRTProjectionInboundEntryPoint(::invokeEvent_"))
        assertFalse(typedMarshaler.contains(" is io.github.composefluent.winrt.runtime.WinRTProjectedDelegate"))
        val typedState = eventProjectionHelpers.normalizedSource()
        assertTrue(typedState, typedState.contains(
            "override fun createEventSourceState(pointer: RawAddress, eventIndex: Int): EventSourceState<TypedEventHandler<Widget?, Int>> = " +
                "typedEventHandlerState(RawAddress(pointer.value), eventIndex)"
        ))
        assertTrue(typedState, typedState.contains(
            "object : EventSourceState.Callback<TypedEventHandler<S, A>>(publisher, index), TypedEventHandler<S, A>"
        ))
        assertTrue(typedState, typedState.contains("override fun createEventInvoke(): TypedEventHandler<S, A> = this"))
        assertTrue(typedState, typedState.contains("forEachHandler { it(sender, args) }"))
        assertFalse(eventProjectionHelpers.contains("usesSharedEventHandlerSource = true,\n    genericArgumentTypeNames = listOf(\"Sample.Foundation.Widget\", \"Int\")"))
        assertFalse(eventProjectionHelpers.contains("internal class _EventSource_Sample_Foundation_WidgetHandler"))
        assertTrue(eventProjectionHelpers.contains("WinRTEventBinding<WidgetHandler>"))
        assertTrue(typedState, typedState.contains("object : EventSourceState<WidgetHandler>("))
        assertTrue(typedState, typedState.contains("override fun createEventInvoke(): WidgetHandler = this"))
        assertTrue(eventProjectionHelpers.contains("WinRTDelegateBridge.createProjectedDelegateHandle(handler)"))
        assertTrue(eventProjectionHelpers.contains("private object Marshaler"))
        assertTrue(eventProjectionHelpers.normalizedSource().contains("WinRTDelegateBridge.createDelegate(Marshaler.descriptor)"))
        assertFalse(eventProjectionHelpers.contains("return handler.createWinRTDelegateHandle()"))
        assertFalse(eventProjectionHelpers.contains("\"_EventSource_Sample_Foundation_WidgetHandler\" ->"))
        assertTrue(eventProjectionHelpers.contains(Regex("""_EventSource_[0-9a-f]{16}\(\)""")))
        assertFalse(eventProjectionHelpers.contains("internal class _EventSource_Windows_Foundation_Collections_MapChangedEventHandler"))
        val observableMapType = "Windows.Foundation.Collections.IObservableMap<String, System.Object>"
        val mapChangedType = "Windows.Foundation.Collections.MapChangedEventHandler<String, System.Object>"
        assertTrue(
            eventProjectionHelpers,
            eventProjectionHelpers.contains(
                "internal object ${
                    eventSourceOwnerHelperName(
                        ownerType = observableMapType,
                        eventType = mapChangedType,
                    )
                }",
            ),
        )
        assertTrue(
            eventProjectionHelpers.contains(
                "fun ${eventSourceCreateFunctionName(mapChangedType, observableMapType)}",
            ),
        )
        assertFalse(
            eventProjectionHelpers.contains(
                "fun ${eventSourceCreateFunctionName("Windows.Foundation.Collections.MapChangedEventHandler<T0, T1>", "Windows.Foundation.Collections.IObservableMap")}",
            ),
        )
        assertTrue(
            eventProjectionHelpers,
            Regex("WinRTClosedProjection_IObservableMap_[0-9a-f]{16}\\.wrap").containsMatchIn(eventProjectionHelpers),
        )
        assertTrue(
            eventProjectionHelpers,
            Regex("WinRTClosedProjection_IMapChangedEventArgs_[0-9a-f]{16}\\.wrap").containsMatchIn(eventProjectionHelpers),
        )
        if (eventProjectionHelpers.contains("Windows.UI.Core.ICoreDispatcher")) {
            assertTrue(
                eventProjectionHelpers.contains(
                    "internal object ${
                        eventSourceOwnerHelperName(
                            ownerType = "Windows.UI.Core.ICoreDispatcher",
                            eventType = "Windows.Foundation.TypedEventHandler<Windows.UI.Core.ICoreDispatcher,Windows.UI.Core.AcceleratorKeyEventArgs>",
                        )
                    }",
                ),
            )
            assertTrue(eventProjectionHelpers.contains("fun ${eventSourceCreateFunctionName("Windows.Foundation.TypedEventHandler<Windows.UI.Core.ICoreDispatcher, Windows.UI.Core.AcceleratorKeyEventArgs>", "Windows.UI.Core.ICoreDispatcher")}"))
        }
        assertFalse(eventProjectionHelpers.contains("fun installEventSources()"))
        assertFalse(eventProjectionHelpers.contains("WinRTEventProjectionRegistry"))
        assertFalse(eventProjectionHelpers.contains("fun createEventSource("))
        assertFalse(eventProjectionHelpers.contains("WinRTEventSourceRuntime.createEventSource("))
        assertTrue(eventProjectionHelpers.contains("internal object WinRTEventProjectionHelper_"))
        assertTrue(eventProjectionHelpers.contains("fun createEvent_"))
        assertFalse(eventProjectionHelpers.contains("No WinRT event source registered"))
        assertFalse(eventProjectionHelpers.contains("ownerType = \"Sample.Foundation.IWidget\""))
        assertFalse(eventProjectionHelpers.contains("install:"))
        assertFalse(eventProjectionHelpers.contains("EventSourceEntry"))
        assertFalse(filesByName.containsKey("WinRTAbiImplementationPlan.kt"))
        assertFalse(filesByName.containsKey("WinRTTypeShapeWriterPlan.kt"))
    }

    private fun assertAuthoringWrappers(filesByName: Map<String, KotlinProjectionFile>) {
        val authoringMetadataMappingHelper = filesByName.getValue("AuthoringMetadataTypeMappingHelper.kt").contents
        assertTrue(authoringMetadataMappingHelper.contains("object AuthoringMetadataTypeMappingHelper"))
        assertTrue(authoringMetadataMappingHelper.contains("Sample.Foundation.Widget->ABI.Sample.Foundation.Widget"))
        assertTrue(authoringMetadataMappingHelper.contains("fun initialize()"))
        assertTrue(authoringMetadataMappingHelper.contains("ComWrappersSupport.registerAuthoringMetadataTypeMappings"))
        assertTrue(authoringMetadataMappingHelper.contains("fun getMetadataTypeMapping("))
        assertTrue(authoringMetadataMappingHelper.contains("projectedTypeName: String"))
        val authoringWrapperPlan = filesByName.getValue("WinRTAuthoringWrapperPlan.kt").contents
        assertTrue(authoringWrapperPlan.contains("data class AuthoringWrapperEntry"))
        assertTrue(authoringWrapperPlan.contains("projectedTypeName = \"Sample.Foundation.Widget\""))
        assertTrue(authoringWrapperPlan.contains("metadataTypeName = \"ABI.Sample.Foundation.Widget\""))
        assertTrue(authoringWrapperPlan.contains("defaultInterfaceName = \"Sample.Foundation.IWidget\""))
        assertTrue(authoringWrapperPlan.contains("implementedInterfaceNames = listOf(\"Sample.Foundation.IWidget\")"))
        val widgetWrapperEntry = authoringWrapperPlan.substringAfter("projectedTypeName = \"Sample.Foundation.Widget\"")
            .substringBefore("AuthoringWrapperEntry(")
        assertTrue(widgetWrapperEntry.contains("\"Sample.Foundation.IWidgetFactory\""))
        assertTrue(widgetWrapperEntry.contains("\"Sample.Foundation.IWidgetStatics\""))
        assertTrue(authoringWrapperPlan.contains("fun wrapperForProjectedType("))
        assertTrue(authoringWrapperPlan.contains("projectedTypeName: String"))
        assertTrue(authoringWrapperPlan.contains("AuthoringWrapperEntry?"))
        val authoringAbiClassPlan = filesByName.getValue("WinRTAuthoringAbiClassPlan.kt").contents
        assertTrue(authoringAbiClassPlan.contains("data class AuthoringAbiClassEntry"))
        assertTrue(authoringAbiClassPlan.contains("projectedTypeName = \"Sample.Foundation.Widget\""))
        assertTrue(authoringAbiClassPlan.contains("abiTypeName = \"ABI.Sample.Foundation.Widget\""))
        assertTrue(authoringAbiClassPlan.contains("defaultInterfaceName = \"Sample.Foundation.IWidget\""))
        assertTrue(authoringAbiClassPlan.contains("marshalerFamily = \"MarshalInterface\""))
        assertTrue(authoringAbiClassPlan.contains("ABI_OPERATIONS"))
        assertTrue(authoringAbiClassPlan.contains("\"CreateMarshaler2\""))
        assertTrue(authoringAbiClassPlan.contains("\"FromManagedArray\""))
        assertTrue(authoringAbiClassPlan.contains("fun abiClassForProjectedType("))
        assertTrue(authoringAbiClassPlan.contains("projectedTypeName: String"))
        assertTrue(authoringAbiClassPlan.contains("AuthoringAbiClassEntry?"))
        val authoringWrappers = filesByName.getValue("WinRTAuthoringWrappers.kt").contents
        assertTrue(authoringWrappers.contains("object _AuthoringWrapper_Sample_Foundation_Widget"))
        assertTrue(authoringWrappers.contains("projectedTypeName: String = \"Sample.Foundation.Widget\""))
        assertTrue(authoringWrappers.contains("metadataTypeName: String = \"ABI.Sample.Foundation.Widget\""))
        assertTrue(authoringWrappers.contains("defaultInterfaceName: String? = \"Sample.Foundation.IWidget\""))
        assertTrue(authoringWrappers.contains("fun wrap(instance: IInspectableReference): Widget"))
        assertTrue(authoringWrappers.contains("ComWrappersSupport.findObject(instance.pointer.asRawAddress(),"))
        assertTrue(authoringWrappers.contains("Widget::class"))
        assertTrue(authoringWrappers.contains("Authored ABI instance for Sample.Foundation.Widget is not backed by a registered Kotlin authored object."))
        assertFalse(authoringWrappers.contains("Widget.Metadata.wrap(instance)"))
        assertTrue(authoringWrappers.contains("fun fromAbi(pointer: RawAddress): Widget?"))
        assertTrue(authoringWrappers.contains("return wrap(IInspectableReference(pointer.asRawComPtr()))"))
        assertTrue(authoringWrappers.contains("object WinRTAuthoringWrappers"))
        assertTrue(authoringWrappers.contains("fun fromAbi(runtimeClassName: String, pointer: RawAddress): Any?"))
        val authoringAbiClasses = filesByName.getValue("WinRTAuthoringAbiClasses.kt").contents
        assertTrue(authoringAbiClasses.contains("object _AuthoringAbiClass_Sample_Foundation_Widget"))
        assertTrue(authoringAbiClasses.contains("defaultInterfaceId: Guid = IWidget.Metadata.IID"))
        assertTrue(authoringAbiClasses.contains("fun CreateMarshaler("))
        assertTrue(authoringAbiClasses.contains("fun CreateMarshaler2("))
        assertTrue(authoringAbiClasses.contains("ComWrappersSupport.tryUnwrapObject(it) ?:"))
        assertTrue(authoringAbiClasses.contains("ComWrappersSupport.createCCWForObject"))
        assertTrue(authoringAbiClasses.contains("interfaceId"))
        assertTrue(authoringAbiClasses.contains("fun GetAbi("))
        assertTrue(authoringAbiClasses.replace(Regex("\\s+"), " ").contains("marshaler?.pointer?.let({ it.asRawAddress() })"))
        assertTrue(authoringAbiClasses.contains("fun FromAbi("))
        assertTrue(authoringAbiClasses.contains("_AuthoringWrapper_Sample_Foundation_Widget.fromAbi(pointer)"))
        assertTrue(authoringAbiClasses.contains("marshaler.acquireOwnedPointer().asRawAddress()"))
        assertTrue(authoringAbiClasses.contains("fun DisposeAbi(pointer: RawAddress)"))
        assertTrue(authoringAbiClasses.contains("private fun arrayMarshaler(): Marshaler<Widget>"))
        assertTrue(authoringAbiClasses.contains("Marshaler.interfaceType("))
        assertTrue(authoringAbiClasses.contains("WinRTTypeHandle(projectedTypeName, defaultInterfaceId)"))
        assertTrue(authoringAbiClasses.contains("_AuthoringWrapper_Sample_Foundation_Widget.fromAbi(value.nativeObject.pointer.asRawAddress())"))
        assertTrue(authoringAbiClasses.contains("fun CreateMarshalerArray("))
        assertTrue(authoringAbiClasses.contains("createMarshalerArray(values)"))
        assertTrue(authoringAbiClasses.contains("fun GetAbiArray(marshaler: WinRTAbiArray?)"))
        assertTrue(authoringAbiClasses.contains("fun FromAbiArray("))
        assertTrue(authoringAbiClasses.contains("fromAbiArray(length, data)"))
        assertTrue(authoringAbiClasses.contains("fun CopyAbiArray("))
        assertTrue(authoringAbiClasses.contains("values[index] = value"))
        assertTrue(authoringAbiClasses.contains("fun FromManagedArray("))
        assertTrue(authoringAbiClasses.contains("fromManagedArray(values)"))
        assertTrue(authoringAbiClasses.contains("fun DisposeMarshalerArray("))
        assertTrue(authoringAbiClasses.contains("fun DisposeAbiArray("))
        assertFalse(authoringAbiClasses.contains("unsupportedAuthoringAbiArrayOperation"))
        assertTrue(authoringAbiClasses.contains("object WinRTAuthoringAbiClasses"))
    }

    private fun assertProjectedArrayCalls(model: WinRTMetadataModel) {
        val projectionFilesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetInterface = projectionFilesByName.getValue("IWidget.kt").contents
        val widgetClass = projectionFilesByName.getValue("Widget.kt").contents
        assertTrue(widgetInterface.contains("fun roundTripNames(names: Array<String>): Array<String>"))
        assertTrue(widgetInterface.contains("fun fillNames(names: Array<String>)"))
        assertTrue(widgetInterface.contains("fun receiveNames(): Array<String>"))
        assertTrue(widgetInterface.contains("fun receiveNamesForPrefix(prefix: String): Array<String>"))
        assertFalse(widgetInterface.contains("receiveNames(names: Array<String>)"))
        assertTrue(widgetClass.contains("WinRTModulePlatformAbiCall.callSite_"))
        assertTrue(widgetClass.contains("IWidget.Metadata.RECEIVENAMES_SLOT"))
        assertFalse(widgetClass.contains("WinRTProjectionIntrinsic.getArray("))
        assertFalse(widgetClass.contains("__namesArrayMarshaler"))
        val moduleCallSites = projectionFilesByName.getValue("WinRTModulePlatformAbiCall.kt").contents
        assertTrue(moduleCallSites.contains("@WinRTProjectionCallSite("))
        assertTrue(moduleCallSites.contains("Array<String>"))
        assertTrue(moduleCallSites.contains("codec_create_"))
        assertTrue(moduleCallSites.contains("codec_copyFromAbi_"))
        assertFalse(moduleCallSites.contains("codec_fromAbiArray_"))
        assertFalse(moduleCallSites.contains("codec_disposeAbiArray_"))
        assertFalse(moduleCallSites.contains("abiShape"))
        assertFalse(moduleCallSites.contains("vararg"))
        assertTrue(moduleCallSites.contains("WinRTCallSiteParameterDirection.PASS_ARRAY"))
        assertTrue(moduleCallSites.contains("@WinRTProjectionAbiType("))
        assertTrue(moduleCallSites.contains("kind = WinRTProjectionAbiTypeKind.ARRAY"))
    }

    private fun assertAuthoringActivation(filesByName: Map<String, KotlinProjectionFile>) {
        val customQiPlan = filesByName.getValue("WinRTAuthoringCustomQueryInterfacePlan.kt").contents
        assertTrue(customQiPlan.contains("data class AuthoringCustomQueryInterfaceEntry"))
        assertTrue(customQiPlan.contains("projectedTypeName = \"Sample.Foundation.Widget\""))
        assertTrue(customQiPlan.contains("overridableInterfaceNames = listOf(\"Sample.Foundation.IWidget\")"))
        assertTrue(customQiPlan.contains("notHandledInterfaceNames = NOT_HANDLED_INTERFACE_NAMES"))
        assertTrue(customQiPlan.contains("IInspectable"))
        assertTrue(customQiPlan.contains("IWeakReferenceSource"))
        assertTrue(customQiPlan.contains("forwardTarget = \"NativeObject.TryAs\""))
        assertTrue(customQiPlan.contains("fun customQueryInterfaceForProjectedType("))
        assertTrue(customQiPlan.contains("AuthoringCustomQueryInterfaceEntry?"))
        val activationFactoryPlan = filesByName.getValue("WinRTAuthoringActivationFactoryPlan.kt").contents
        assertTrue(activationFactoryPlan.contains("data class AuthoringActivationFactoryEntry"))
        fun activationEntryFor(projectedTypeName: String): String {
            val entry = activationFactoryPlan.substringAfter("projectedTypeName = \"$projectedTypeName\"")
            return entry.substringBefore("AuthoringActivationFactoryEntry(")
        }
        val defaultWidgetActivationEntry = activationEntryFor("Sample.Foundation.DefaultWidget")
        val widgetActivationEntry = activationEntryFor("Sample.Foundation.Widget")
        assertTrue(defaultWidgetActivationEntry.contains("serverFactoryTypeName = \"ABI.Sample.Foundation.DefaultWidgetServerActivationFactory\""))
        assertTrue(defaultWidgetActivationEntry.contains("isActivatable = true"))
        assertTrue(defaultWidgetActivationEntry.contains("implementsIActivationFactory = true"))
        assertTrue(defaultWidgetActivationEntry.contains("factoryInterfaceNames = emptyList()"))
        assertTrue(defaultWidgetActivationEntry.contains("activatableFactoryInterfaceNames = emptyList()"))
        assertTrue(defaultWidgetActivationEntry.contains("staticFactoryInterfaceNames = emptyList()"))
        assertTrue(defaultWidgetActivationEntry.contains("activatableFactoryMemberNames = emptyList()"))
        assertTrue(defaultWidgetActivationEntry.contains("staticFactoryMemberNames = emptyList()"))
        assertTrue(defaultWidgetActivationEntry.contains("composableFactoryMemberNames = emptyList()"))
        assertTrue(defaultWidgetActivationEntry.contains("makeMethod = \"MarshalInspectable.CreateMarshaler2(IID.IActivationFactory).Detach\""))
        assertTrue(defaultWidgetActivationEntry.contains("activateInstanceBehavior = \"newProjectedInstanceToMarshalInspectable\""))
        assertTrue(defaultWidgetActivationEntry.contains("runClassConstructorTypeName = \"Sample.Foundation.DefaultWidget\""))
        assertTrue(widgetActivationEntry.contains("serverFactoryTypeName = \"ABI.Sample.Foundation.WidgetServerActivationFactory\""))
        assertTrue(widgetActivationEntry.contains("isActivatable = false"))
        assertTrue(widgetActivationEntry.contains("implementsIActivationFactory = true"))
        val widgetFactoryInterfaceNames = widgetActivationEntry
            .substringAfter("factoryInterfaceNames = listOf(")
            .substringBefore(")")
        assertTrue(widgetFactoryInterfaceNames.contains("\"Sample.Foundation.IWidgetFactory\""))
        assertTrue(widgetFactoryInterfaceNames.contains("\"Sample.Foundation.IWidgetStatics\""))
        assertTrue(widgetFactoryInterfaceNames.contains("\"Sample.Foundation.IComposableWidgetFactory\""))
        assertTrue(widgetActivationEntry.contains("activatableFactoryInterfaceNames = listOf(\"Sample.Foundation.IWidgetFactory\")"))
        assertTrue(widgetActivationEntry.contains("staticFactoryInterfaceNames = listOf(\"Sample.Foundation.IWidgetStatics\")"))
        assertTrue(widgetActivationEntry.contains("activatableFactoryMemberNames = listOf(\"Sample.Foundation.IWidgetFactory.CreateInstance\")"))
        val staticFactoryMemberNames = widgetActivationEntry
            .substringAfter("staticFactoryMemberNames =")
            .substringBefore("composableFactoryMemberNames =")
        assertTrue(staticFactoryMemberNames.contains("\"Sample.Foundation.IWidgetStatics.Describe\""))
        assertTrue(staticFactoryMemberNames.contains("\"Sample.Foundation.IWidgetStatics.TryDescribe\""))
        assertTrue(widgetActivationEntry.contains("composableFactoryMemberNames ="))
        assertTrue(widgetActivationEntry.contains("\"Sample.Foundation.IComposableWidgetFactory.CreateInstance\""))
        assertTrue(widgetActivationEntry.contains("makeMethod = \"MarshalInspectable.CreateMarshaler2(IID.IActivationFactory).Detach\""))
        assertTrue(widgetActivationEntry.contains("activateInstanceBehavior = \"notImplemented\""))
        assertTrue(widgetActivationEntry.contains("runClassConstructorTypeName = \"Sample.Foundation.Widget\""))
        assertTrue(activationFactoryPlan.contains("fun factoryForProjectedType("))
        assertTrue(activationFactoryPlan.contains("fun installActivationFactories("))
        val moduleActivationFactoryPlan = filesByName.getValue("WinRTAuthoringModuleActivationFactoryPlan.kt").contents
        assertTrue(moduleActivationFactoryPlan.contains("data class AuthoringModuleActivationFactoryEntry"))
        assertTrue(moduleActivationFactoryPlan.contains("runtimeClassName = \"Sample.Foundation.DefaultWidget\""))
        assertTrue(moduleActivationFactoryPlan.contains("runtimeClassName = \"Sample.Foundation.Widget\""))
        assertTrue(moduleActivationFactoryPlan.contains("serverFactoryTypeName = \"ABI.Sample.Foundation.DefaultWidgetServerActivationFactory\""))
        assertTrue(moduleActivationFactoryPlan.contains("serverFactoryTypeName = \"ABI.Sample.Foundation.WidgetServerActivationFactory\""))
        assertTrue(moduleActivationFactoryPlan.contains("fun entryForRuntimeClassName("))
        assertTrue(moduleActivationFactoryPlan.contains("fun getActivationFactory("))
        assertTrue(moduleActivationFactoryPlan.contains("factory(entry, interfaceId)"))
        assertTrue(moduleActivationFactoryPlan.contains("fallback(runtimeClassName, interfaceId)"))
        assertTrue(moduleActivationFactoryPlan.contains("fun installModuleActivationFactories("))
        assertTrue(moduleActivationFactoryPlan.contains("fun registerModuleActivationFactories("))
        assertTrue(moduleActivationFactoryPlan.contains("ComWrappersSupport.registerAuthoringActivationFactory"))
        assertTrue(moduleActivationFactoryPlan.contains("createFactory(entry)"))
        val serverActivationFactories = filesByName.getValue("WinRTAuthoringServerActivationFactories.kt").contents
        assertTrue(serverActivationFactories.contains("internal class _ServerActivationFactory_Sample_Foundation_DefaultWidget"))
        assertTrue(serverActivationFactories.contains("internal class _ServerActivationFactory_Sample_Foundation_Widget"))
        assertTrue(serverActivationFactories.contains("WinRTActivationFactory"))
        assertTrue(serverActivationFactories.contains("override fun activateInstance(): ComObjectReference"))
        assertTrue(serverActivationFactories.contains("DefaultWidget()"))
        assertTrue(serverActivationFactories.contains("does not expose default activation"))
        assertTrue(serverActivationFactories.contains("object WinRTAuthoringServerActivationFactories"))
        assertTrue(serverActivationFactories.contains("WinRTAuthoringModuleActivationFactoryPlan.registerModuleActivationFactories"))
        assertTrue(serverActivationFactories.contains("ComWrappersSupport.createCCWForObject"))
        assertTrue(serverActivationFactories.contains("fun factoryInterfaces()"))
        assertTrue(serverActivationFactories.contains("WinRTInspectableInterfaceDefinition"))
        assertTrue(serverActivationFactories.contains("IWidgetFactory.Metadata.IID"))
        assertTrue(serverActivationFactories.contains("IComposableWidgetFactory.Metadata.IID"))
        assertTrue(serverActivationFactories.contains("IWidgetStatics.Metadata.IID"))
        assertTrue(serverActivationFactories.contains("WinRTInspectableMethodDefinition"))
        assertTrue(serverActivationFactories.contains("val __result = Widget("))
        assertTrue(serverActivationFactories.contains("val __result = Widget.describe(__arg0)"))
        assertTrue(serverActivationFactories.contains("val __arg1 = WinRTOut<String>()"))
        assertTrue(serverActivationFactories.contains("val __result = Widget.tryDescribe(__arg0, __arg1)"))
        val normalizedServerActivationFactories = serverActivationFactories.replace(Regex("\\s+"), " ")
        assertTrue(
            serverActivationFactories,
            normalizedServerActivationFactories.contains(
                "PlatformAbi.writePointer(rawArgs[1] as RawAddress, NativeStringMarshaller.toOwnedAbi(__arg1.value))",
            ),
        )
        assertTrue(serverActivationFactories.contains("PlatformAbi.writePointer(rawArgs[1] as RawAddress, PlatformAbi.nullPointer)"))
        assertTrue(serverActivationFactories.contains("ComWrappersSupport.detachCCWForObject(__result"))
        assertTrue(serverActivationFactories.contains("Guid(\"11111111-2222-3333-4444-555555555553\")"))
        val composableFactoryDefinition = serverActivationFactories
            .substringAfter("IComposableWidgetFactory.Metadata.IID")
            .substringBefore("IWidgetFactory.Metadata.IID")
        assertFalse(composableFactoryDefinition.contains("val __arg0"))
        assertFalse(composableFactoryDefinition.contains("val __arg1"))
        assertFalse(serverActivationFactories.contains("val __result = Widget(prefix)"))
        assertFalse(serverActivationFactories.contains("ComVtableInvoker"))
        assertFalse(serverActivationFactories.contains("invokeGenericArgs"))
        assertTrue(serverActivationFactories.contains("_ServerActivationFactory_Sample_Foundation_Widget()"))
        assertTrue(serverActivationFactories.contains("ComWrappersSupport.createCCWForActivationFactory"))
        assertTrue(serverActivationFactories.contains("IID.IActivationFactory"))
        val hostExports = filesByName.getValue("WinRTAuthoringHostExports.kt").contents
        assertTrue(hostExports.contains("object WinRTAuthoringHostExports"))
        assertTrue(hostExports.contains("WinRTAuthoringHostExportRegistry.registerHostExports"))
        assertTrue(hostExports.contains("\"io.github.composefluent.winrt.projections.support.WinRTAuthoringHostExports\""))
        assertTrue(hostExports.contains("WinRTAuthoringServerActivationFactories.register()"))
        assertTrue(hostExports.contains("override fun dllGetActivationFactory("))
        assertTrue(hostExports.contains("registerActivationFactories()"))
        assertTrue(hostExports.contains("WinRTAuthoringHostBridge.dllGetActivationFactory(activatableClassId, factoryOut)"))
        assertTrue(hostExports.contains("@JvmStatic") || hostExports.contains("@kotlin.jvm.JvmStatic"))
        assertTrue(hostExports.contains("fun dllGetActivationFactoryAddress(activatableClassId: Long, factoryOut: Long): Int"))
        assertTrue(hostExports.contains("RawAddress(activatableClassId)"))
        assertTrue(hostExports.contains("fun dllCanUnloadNow(): Int"))
        assertTrue(hostExports.contains("WinRTAuthoringHostBridge.dllCanUnloadNow()"))
        assertTrue(hostExports.contains("fun dllCanUnloadNowAddress(): Int"))
    }

    private fun assertScopedHostExports(scopedHostFilesByName: Map<String, KotlinProjectionFile>) {
        val scopedModuleActivationFactoryPlan = scopedHostFilesByName.getValue("WinRTAuthoringModuleActivationFactoryPlan_sample_component_jar.kt").contents
        val scopedServerActivationFactories = scopedHostFilesByName.getValue("WinRTAuthoringServerActivationFactories_sample_component_jar.kt").contents
        val scopedHostExports = scopedHostFilesByName.getValue("WinRTAuthoringHostExports_sample_component_jar.kt").contents
        assertTrue(scopedModuleActivationFactoryPlan.contains("object WinRTAuthoringModuleActivationFactoryPlan_sample_component_jar"))
        assertTrue(scopedServerActivationFactories.contains("object WinRTAuthoringServerActivationFactories_sample_component_jar"))
        assertTrue(scopedServerActivationFactories.contains("WinRTAuthoringModuleActivationFactoryPlan_sample_component_jar.registerModuleActivationFactories"))
        assertTrue(scopedHostExports.contains("object WinRTAuthoringHostExports_sample_component_jar"))
        assertTrue(scopedHostExports.contains("\"io.github.composefluent.winrt.projections.support.WinRTAuthoringHostExports_sample_component_jar\""))
        assertTrue(scopedHostExports.contains("WinRTAuthoringServerActivationFactories_sample_component_jar.register()"))
        assertFalse(scopedHostFilesByName.containsKey("WinRTAuthoringHostExports.kt"))
        val scopedCcwFactories = scopedHostFilesByName.getValue("WinRTAuthoringCcwFactories.kt").contents
        assertTrue(
            scopedCcwFactories.contains(
                "private object AuthoredTypeCcwDefinitionHolder_Sample_Foundation_Widget_sample_component_jar",
            ),
        )
        assertTrue(
            scopedCcwFactories.contains(
                "AuthoredTypeCcwDefinitionHolder_Sample_Foundation_Widget_sample_component_jar.definition",
            ),
        )
    }

    private fun assertNativeHostExports(nativeCommonFilesByName: Map<String, KotlinProjectionFile>) {
        assertTrue(nativeCommonFilesByName.containsKey("WinRTAuthoringServerActivationFactories_sample_component_dll.kt"))
        val nativeCommonHostExports = nativeCommonFilesByName.getValue("WinRTAuthoringHostExports_sample_component_dll.kt").contents
        assertTrue(nativeCommonHostExports.contains("object WinRTAuthoringHostExports_sample_component_dll"))
        assertTrue(nativeCommonHostExports.contains("WinRTAuthoringHostExportRegistry.registerHostExports"))
        assertTrue(nativeCommonHostExports.contains("WinRTAuthoringServerActivationFactories_sample_component_dll.register()"))
        assertTrue(nativeCommonHostExports.contains("@CName(\"DllGetActivationFactory\")"))
        assertTrue(nativeCommonHostExports.contains("@CName(\"DllCanUnloadNow\")"))
        assertFalse(nativeCommonHostExports.contains("WinRTAuthoringHostManifestLoader"))
        assertFalse(nativeCommonHostExports.contains("@JvmStatic"))
    }

    private fun assertAuthoringCcwFactories(filesByName: Map<String, KotlinProjectionFile>) {
        val ccwFactories = filesByName.getValue("WinRTAuthoringCcwFactories.kt").contents
        assertTrue(ccwFactories.contains("object WinRTAuthoringCcwFactories"))
        assertTrue(ccwFactories.contains("ComWrappersSupport.registerStaticCcwDefinition("))
        assertTrue(ccwFactories.contains("Widget::class"))
        assertTrue(
            ccwFactories.contains("private object AuthoredTypeCcwDefinitionHolder_Sample_Foundation_Widget"),
        )
        assertTrue(
            ccwFactories.contains("AuthoredTypeCcwDefinitionHolder_Sample_Foundation_Widget.definition"),
        )
        assertFalse(ccwFactories.contains("ComWrappersSupport.registerCcwFactory(Widget::class"))
        assertFalse(ccwFactories.contains("createCcwDefinitionForSample_Foundation_Widget"))
        assertTrue(ccwFactories.contains("queryInterfaceFallback = { obj, requestedInterfaceId ->"))
        assertTrue(ccwFactories.contains("queryInterfaceForSample_Foundation_Widget(obj, requestedInterfaceId)"))
        assertFalse(ccwFactories.contains("queryInterfaceForSample_Foundation_Widget(obj as Widget, requestedInterfaceId)"))
        assertTrue(ccwFactories.contains("requestedInterfaceId == IID.IInspectable"))
        assertTrue(ccwFactories.contains("val winRTObject = value as? IWinRTObject ?: return null"))
        assertTrue(ccwFactories.contains("winRTObject.nativeObject"))
        assertTrue(ccwFactories.contains("tryQueryInterface(requestedInterfaceId)"))
        assertTrue(ccwFactories.contains("WinRTCcwDefinition"))
        assertTrue(ccwFactories.contains("WinRTInspectableInterfaceDefinition"))
        assertTrue(ccwFactories.contains("interfaceId = IWidget.Metadata.IID"))
        assertTrue(ccwFactories.contains("methods = listOf("))
        assertTrue(ccwFactories.contains("WinRTInspectableMethodDefinition"))
        assertTrue(ccwFactories.contains("managedHandler = { managedValue, rawArgs ->"))
        assertTrue(ccwFactories.contains("val value = managedValue as Widget"))
        assertTrue(ccwFactories.contains("signature = ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer)"))
        assertTrue(ccwFactories.contains("val __arg0 = WinRTObjectMarshaller.fromAbi(rawArgs[0] as RawAddress)"))
        val widgetCcwDefinition = ccwFactories
            .substringAfter("private object AuthoredTypeCcwDefinitionHolder_Sample_Foundation_Widget")
            .substringBefore("internal object WinRTAuthoringCcwFactories")
        assertFalse(widgetCcwDefinition.contains("value.echoObject(__arg0)"))
        assertTrue(widgetCcwDefinition.contains("value.__winrtAuthoringInvokeEchoObject(__arg0)"))
        assertTrue(ccwFactories.contains("WinRTObjectMarshaller.createMarshaler(__result).use"))
        assertTrue(ccwFactories.contains("ComAbiValueKind.Struct(WidgetPoint.Metadata.layout.abiLayout)"))
        assertTrue(ccwFactories.contains("WidgetPoint.Metadata.fromAbi(rawArgs[0] as RawAddress)"))
        assertFalse(widgetCcwDefinition.contains("value.roundTripPoint(__arg0)"))
        assertTrue(widgetCcwDefinition.contains("value.__winrtAuthoringInvokeRoundTripPoint(__arg0)"))
        assertTrue(ccwFactories.contains("WidgetPoint.Metadata.copyTo(__result"))
        assertFalse(ccwFactories.contains("acquireBorrowedInterfaceReference("))
        assertFalse(ccwFactories.contains("preventReleaseOnDispose = true"))
        assertFalse(ccwFactories.contains(".use { __borrowed -> __borrowed.acquireOwnedPointer() }"))
        assertTrue(ccwFactories.normalizedSource().contains("WinRTBorrowedDelegateReference(__delegatePointer,"))
        assertFalse(ccwFactories.contains("override val nativeObject"))
        assertTrue(ccwFactories.contains("WinRTDelegateVftblSlots.Invoke"))
        assertFalse(ccwFactories.contains("WidgetHandler.Metadata.fromAbi("))
        assertFalse(ccwFactories.contains("EventHandler.Metadata"))
        assertFalse(ccwFactories.contains("WinRTDelegateReference.fromAbi("))
        assertFalse(ccwFactories.contains("WinRTDelegateDescriptor"))
        assertFalse(ccwFactories.contains("MarshalDelegate.fromBorrowedAbi("))
        assertFalse(ccwFactories.contains("Authored delegate argument Sample.Foundation.WidgetHandler was null."))
        assertFalse(widgetCcwDefinition.contains("value.roundTripHandler(__arg0)"))
        assertTrue(widgetCcwDefinition.contains("value.__winrtAuthoringInvokeRoundTripHandler(__arg0)"))
        assertTrue(ccwFactories.contains("ComWrappersSupport.detachCCWForObject(__result"))
        assertTrue(filesByName.values.any { it.contents.contains("Guid(\"11111111-2222-3333-4444-555555555555\")") })
        assertTrue(ccwFactories.contains("ComAbiValueKind.Int32"))
        assertTrue(ccwFactories.contains("val __arg0 = run {"))
        assertTrue(ccwFactories.contains("val __arrayLength = rawArgs[0] as Int"))
        assertTrue(ccwFactories.contains("Array(__arrayLength) { __index ->"))
        assertTrue(ccwFactories.contains("value.sumValues(__arg0)"))
        assertTrue(ccwFactories.contains("val __arrayMarshaler = Marshaler.string()"))
        assertTrue(ccwFactories.contains("__arrayMarshaler.fromAbiArray(__arrayLength, __arrayData)"))
        assertTrue(ccwFactories.contains("value.roundTripNames(__arg0)"))
        assertTrue(ccwFactories.normalizedSource().contains("PlatformAbi.zeroBytes(__arrayData, __arrayLength.toLong() * NativeAbiLayout.ADDRESS.byteSize)"))
        assertTrue(ccwFactories.contains("Array(__arrayLength) { \"\" }"))
        assertTrue(ccwFactories.contains("value.fillNames(__arg0)"))
        assertTrue(ccwFactories.contains("__arrayMarshaler.copyManagedArray(__arg0, rawArgs[1] as RawAddress)"))
        assertTrue(ccwFactories.contains("val __returnArrayMarshaler = Marshaler.string()"))
        assertTrue(ccwFactories.contains("val __returnArray = __returnArrayMarshaler.fromManagedArray(__result)"))
        assertTrue(ccwFactories.contains("PlatformAbi.writeInt32(rawArgs[2] as RawAddress, __returnArray?.length ?: 0)"))
        assertTrue(ccwFactories.contains("PlatformAbi.writePointer(rawArgs[3] as RawAddress"))
        assertTrue(ccwFactories.contains("val __result = value.receiveNames()"))
        assertTrue(ccwFactories.contains("PlatformAbi.writeInt32(rawArgs[0] as RawAddress, __returnArray?.length ?: 0)"))
        assertTrue(ccwFactories.contains("PlatformAbi.writePointer(rawArgs[1] as RawAddress"))
        assertTrue(ccwFactories.contains("val __arg0 = NativeStringMarshaller.fromAbi(rawArgs[0] as RawAddress)"))
        assertTrue(ccwFactories.contains("val __result = value.receiveNamesForPrefix(__arg0)"))
        assertTrue(ccwFactories.contains("PlatformAbi.writeInt32(rawArgs[1] as RawAddress, __returnArray?.length ?: 0)"))
        assertTrue(ccwFactories.contains("PlatformAbi.writePointer(rawArgs[2] as RawAddress"))
        assertFalse(ccwFactories.contains("Authored ReceiveArray parameter"))
        assertFalse(ccwFactories.contains("value.receiveNamesThenSuffix("))
        assertFalse(ccwFactories.contains("value.receiveTwoNameArrays("))
        assertTrue(
            ccwFactories.normalizedSource().contains(
                "WinRTGenericParameterProjection.fromAbi<M0>(rawArgs[0] as RawAddress)",
            ),
        )
        assertTrue(ccwFactories.contains("value.roundTripGeneric(__arg0)"))
        assertTrue(ccwFactories.contains("WinRTGenericParameterProjection.createReference(__result).use"))
        assertTrue(ccwFactories.contains("__returnReference?.acquireOwnedPointer()"))
        assertTrue(ccwFactories.contains("PlatformAbi.nullPointer"))
        assertTrue(ccwFactories.contains("val __arrayMarshaler = Marshaler.genericParameter<M0>()"))
        assertTrue(ccwFactories.contains("value.roundTripGenericArray(__arg0)"))
        assertTrue(ccwFactories.contains("val __returnArrayMarshaler = Marshaler.genericParameter<M0>()"))
        assertTrue(ccwFactories.contains("return value.addChanged(handler).value.also"))
        assertTrue(ccwFactories.contains("value.removeChanged(EventRegistrationToken(token))"))
        assertTrue(ccwFactories.contains("ExceptionHelpers.hResultFromException(error).value"))
        assertTrue(ccwFactories.contains("defaultInterfaceId = IWidget.Metadata.IID"))
        assertTrue(ccwFactories.contains("runtimeClassName = \"Sample.Foundation.Widget\""))
        assertTrue(filesByName.getValue("WinRTNamespaceAdditions.kt").contents.contains("Windows.Foundation"))
        assertTrue(filesByName.getValue("WinRTNamespaceAdditions.kt").contents.contains("SourceAddition"))
        assertTrue(filesByName.getValue("WinRTNamespaceAdditions.kt").contents.contains("fun installNamespaceAdditions"))
        assertTrue(filesByName.getValue("WinRTNamespaceAdditions.kt").contents.contains("sourceFiles"))
        assertTrue(filesByName.getValue("WinRTNamespaceAdditions.kt").contents.contains("generatedTypeNames"))
        assertTrue(filesByName.getValue("WinRTNamespaceAdditions.kt").contents.contains("strings/additions/Windows.Foundation/AsyncInfo.kt"))
    }

    private data class RuntimeComInteropExpectation(
        val relativePath: String,
        val queryIid: String,
        val publicSignature: String,
        val slot: Int,
    )

    private fun comInteropGeneratedParameterType(
        parameter: WinRTComInteropParameterDescriptor,
    ): String = when (val type = parameter.type) {
        WinRTComInteropParameterType.RawAddress -> "RawAddress"
        WinRTComInteropParameterType.StringValue -> "String"
        is WinRTComInteropParameterType.ProjectedObject -> type.typeName.substringAfterLast('.')
    }

    private fun comInteropGeneratedReturnType(
        result: WinRTComInteropResultDescriptor,
    ): String? = when (result) {
        WinRTComInteropResultDescriptor.UnitResult -> null
        is WinRTComInteropResultDescriptor.ProjectedRuntimeClass -> result.typeName.substringAfterLast('.')
        WinRTComInteropResultDescriptor.AsyncAction -> "WinRTAsyncActionReference"
        is WinRTComInteropResultDescriptor.AsyncOperation -> {
            val nullable = interopSourceAdditionModel().semanticHelpers()
                .isNullableReferenceProjection(result.resultTypeName)
            "WinRTAsyncOperationReference<${result.resultTypeName.substringAfterLast('.')}${if (nullable) "?" else ""}>"
        }
    }

    private val windowsComInteropSourceAdditionTypeNames = setOf(
        "windows.applicationmodel.datatransfer.DataTransferManagerInterop",
        "windows.applicationmodel.datatransfer.dragdrop.core.DragDropManagerInterop",
        "windows.graphics.display.DisplayInformationInterop",
        "windows.graphics.printing.PrintManagerInterop",
        "windows.media.SystemMediaTransportControlsInterop",
        "windows.media.playto.PlayToManagerInterop",
        "windows.security.authentication.web.core.WebAuthenticationCoreManagerInterop",
        "windows.security.credentials.ui.UserConsentVerifierInterop",
        "windows.ui.applicationsettings.AccountsSettingsPaneInterop",
        "windows.ui.input.RadialControllerConfigurationInterop",
        "windows.ui.input.RadialControllerInterop",
        "windows.ui.input.core.RadialControllerIndependentInputSourceInterop",
        "windows.ui.input.spatial.SpatialInteractionManagerInterop",
        "windows.ui.viewmanagement.InputPaneInterop",
        "windows.ui.viewmanagement.UIViewSettingsInterop",
        "winrt.interop.InitializeWithWindow",
        "winrt.interop.WindowNative",
    )

    private fun windowsSdkSelections(uac: Int): List<WinRTWindowsSdkSelection> = listOf(
        WinRTWindowsSdkSelection(
            version = "10.0.22621.0",
            contracts = listOf(
                WinRTWindowsSdkContract(
                    name = "Windows.Foundation.UniversalApiContract",
                    version = "$uac.0.0.0",
                ),
            ),
        ),
    )

    private data class SupplementalWindowsSdkFixture(
        val root: Path,
        val version: String,
    )

    private fun supplementalWindowsSdkFixture(
        universalApiContractMajorVersion: Int? = null,
    ): SupplementalWindowsSdkFixture {
        val version = "10.0.22621.0"
        val root = temporary.newFolder().toPath()
        val repositoryRoot = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
            .first { Files.isDirectory(it.resolve("winrt-projections")) }
        val contractName = "SimpleMathComponent"
        val contractVersion = "1.0.0.0"
        val platformXml = root.resolve("Platforms/UAP/$version/Platform.xml")
        Files.createDirectories(platformXml.parent)
        val contracts = buildList {
            add("""<ApiContract name="$contractName" version="$contractVersion" />""")
            universalApiContractMajorVersion?.let { uac ->
                add("""<ApiContract name="Windows.Foundation.UniversalApiContract" version="$uac.0.0.0" />""")
            }
        }
        Files.writeString(
            platformXml,
            """
            <ApplicationPlatform xmlns="urn:schemas-microsoft-com:platform">
              <ContainedApiContracts>
                ${contracts.joinToString("\n                ")}
              </ContainedApiContracts>
            </ApplicationPlatform>
            """.trimIndent(),
        )
        val contractWinmd = root.resolve("References/$version/$contractName/$contractVersion/$contractName.winmd")
        Files.createDirectories(contractWinmd.parent)
        Files.copy(repositoryRoot.resolve("winrt-projections/src/main/winrt/SimpleMathComponent.winmd"), contractWinmd)
        universalApiContractMajorVersion?.let { uac ->
            val universalApiContractWinmd = root.resolve(
                "References/$version/Windows.Foundation.UniversalApiContract/$uac.0.0.0/Windows.Foundation.UniversalApiContract.winmd",
            )
            Files.createDirectories(universalApiContractWinmd.parent)
            Files.copy(repositoryRoot.resolve("winrt-projections/src/main/winrt/SimpleMathComponent.winmd"), universalApiContractWinmd)
        }

        return SupplementalWindowsSdkFixture(root, version)
    }

    private fun interopSourceAdditionGenerator(
        suppressedSourceAdditionTypeNames: Set<String> = emptySet(),
        supportOwnerIdentity: String? = null,
    ): KotlinProjectionGenerator = KotlinProjectionGenerator(
        emitSupportFiles = true,
        projectionContext = WinRTMetadataProjectionContext(
            sources = listOf(WinRTMetadataSource.windowsSdk(version = "10.0.22621.0")),
        ),
        suppressedSourceAdditionTypeNames = suppressedSourceAdditionTypeNames,
        supportOwnerIdentity = supportOwnerIdentity,
    )

    private fun interopSourceAdditionModel(): WinRTMetadataModel =
        WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI",
                            name = "WindowId",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("Value", "UInt64")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI",
                            name = "DisplayId",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("Value", "UInt64")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI",
                            name = "IconId",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("Value", "UInt64")),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "WinRT.Interop",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "WinRT.Interop",
                            name = "IWindowNative",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("EECDBF0E-BAE9-4CB6-A68E-9598E1CB57BB"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "WinRT.Interop",
                            name = "IInitializeWithWindow",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("3E68D4BD-7135-4D10-8018-9FB6D9F33FA1"),
                        ),
                    ),
                ),
            ) + comInteropProjectionNamespaces(),
            windowsSdkSelections = windowsSdkSelections(15),
        )

    private fun comInteropProjectionNamespaces(): List<WinRTNamespace> {
        val runtimeClasses = listOf(
            "Windows.ApplicationModel.DataTransfer" to "DataTransferManager",
            "Windows.ApplicationModel.DataTransfer.DragDrop.Core" to "CoreDragDropManager",
            "Windows.Graphics.Display" to "DisplayInformation",
            "Windows.Graphics.Printing" to "PrintManager",
            "Windows.Media" to "SystemMediaTransportControls",
            "Windows.Media.PlayTo" to "PlayToManager",
            "Windows.Security.Authentication.Web.Core" to "WebAuthenticationCoreManager",
            "Windows.Security.Authentication.Web.Core" to "WebTokenRequest",
            "Windows.Security.Authentication.Web.Core" to "WebTokenRequestResult",
            "Windows.Security.Credentials" to "WebAccount",
            "Windows.Security.Credentials.UI" to "UserConsentVerifier",
            "Windows.UI.ApplicationSettings" to "AccountsSettingsPane",
            "Windows.UI.Input" to "RadialController",
            "Windows.UI.Input" to "RadialControllerConfiguration",
            "Windows.UI.Input.Core" to "RadialControllerIndependentInputSource",
            "Windows.UI.Input.Spatial" to "SpatialInteractionManager",
            "Windows.UI.ViewManagement" to "InputPane",
            "Windows.UI.ViewManagement" to "UIViewSettings",
        )
        val types = runtimeClasses.flatMapIndexed { index, (namespace, name) ->
            val interfaceName = "I$name"
            listOf(
                WinRTTypeDefinition(
                    namespace = namespace,
                    name = interfaceName,
                    kind = WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-${(index + 700).toString().padStart(12, '0')}"),
                ),
                WinRTTypeDefinition(
                    namespace = namespace,
                    name = name,
                    kind = WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "$namespace.$interfaceName",
                ),
            )
        } + listOf(
            WinRTTypeDefinition(
                namespace = "Windows.Security.Credentials.UI",
                name = "UserConsentVerificationResult",
                kind = WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
            ),
            WinRTTypeDefinition(
                namespace = "Windows.Foundation",
                name = "IAsyncAction",
                kind = WinRTTypeKind.Interface,
                iid = Guid("5A648006-843A-4DA9-865B-9D26E5DFAD7B"),
            ),
            WinRTTypeDefinition(
                namespace = "Windows.Foundation",
                name = "IAsyncOperation",
                kind = WinRTTypeKind.Interface,
                iid = Guid("9FC2B0BB-E446-44E2-AA61-9CAB8F636AF2"),
                genericParameterCount = 1,
            ),
        )
        return types
            .groupBy(WinRTTypeDefinition::namespace)
            .map { (namespace, namespaceTypes) -> WinRTNamespace(namespace, namespaceTypes) }
    }

    private fun dispatcherQueueHandlerOnlyModel(): WinRTMetadataModel =
        WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Dispatching",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Dispatching",
                            name = "DispatcherQueueHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("2e0872a9-4e29-5f14-b688-fb96d5f9d5f8"),
                            methods = listOf(WinRTMethodDefinition("Invoke", "Unit")),
                        ),
                    ),
                ),
            ),
        )

    private fun dispatcherQueueModel(includeHandler: Boolean): WinRTMetadataModel =
        WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Dispatching",
                    types = buildList {
                        if (includeHandler) {
                            add(
                                WinRTTypeDefinition(
                                    namespace = "Microsoft.UI.Dispatching",
                                    name = "DispatcherQueueHandler",
                                    kind = WinRTTypeKind.Delegate,
                                    iid = Guid("2e0872a9-4e29-5f14-b688-fb96d5f9d5f8"),
                                    methods = listOf(WinRTMethodDefinition("Invoke", "Unit")),
                                ),
                            )
                        }
                        add(
                            WinRTTypeDefinition(
                                namespace = "Microsoft.UI.Dispatching",
                                name = "IDispatcherQueue",
                                kind = WinRTTypeKind.Interface,
                                iid = Guid("11111111-2222-3333-4444-555555555571"),
                                methods = listOf(
                                    WinRTMethodDefinition(
                                        "TryEnqueue",
                                        "Boolean",
                                        parameters = listOf(
                                            WinRTParameterDefinition(
                                                "callback",
                                                "Microsoft.UI.Dispatching.DispatcherQueueHandler",
                                            ),
                                        ),
                                        methodRowId = 6,
                                    ),
                                ),
                            ),
                        )
                        add(
                            WinRTTypeDefinition(
                                namespace = "Microsoft.UI.Dispatching",
                                name = "DispatcherQueue",
                                kind = WinRTTypeKind.RuntimeClass,
                                iid = Guid("11111111-2222-3333-4444-555555555572"),
                                defaultInterfaceName = "Microsoft.UI.Dispatching.IDispatcherQueue",
                            ),
                        )
                    },
                ),
            ),
        )
}
