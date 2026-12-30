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
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                foundationEventHandler("11111111-2222-3333-4444-555555555551"),
                WinRTTypeDefinition("Windows.Foundation", "TypedEventHandler", WinRTTypeKind.Delegate,
                    iid = Guid("11111111-2222-3333-4444-555555555556"),
                    genericParameterCount = 2,
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "Unit",
                            parameters = listOf(
                                WinRTParameterDefinition("sender", "T0"),
                                WinRTParameterDefinition("args", "T1"),
                            ),
                        ),
                    ),
                ),
                foundationInterface("IReference", "11111111-2222-3333-4444-555555555552", 1).copy(
                    properties = listOf(WinRTPropertyDefinition("Value", "T0", getterMethodName = "get_Value")),
                ),
            ),
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "IBox", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555568"),
                    genericParameterCount = 1,
                    properties = listOf(WinRTPropertyDefinition("Value", "T0", getterMethodName = "get_Value")),
                ),
                sampleWidgetInterface("11111111-2222-3333-4444-555555555553").copy(
                    methods = listOf(
                        WinRTMethodDefinition("EchoObject", "System.Object",
                            parameters = listOf(WinRTParameterDefinition("input", "System.Object")),
                            methodRowId = 6,
                        ),
                        WinRTMethodDefinition("EchoWidget", "Sample.Foundation.Widget",
                            parameters = listOf(WinRTParameterDefinition("input", "Sample.Foundation.Widget")),
                            methodRowId = 7,
                        ),
                        WinRTMethodDefinition("RoundTripPoint", "Sample.Foundation.WidgetPoint",
                            parameters = listOf(WinRTParameterDefinition("point", "Sample.Foundation.WidgetPoint")),
                            methodRowId = 8,
                        ),
                        WinRTMethodDefinition("RoundTripHandler", "Sample.Foundation.WidgetHandler",
                            parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetHandler")),
                            methodRowId = 9,
                        ),
                        WinRTMethodDefinition("SumValues", "Int",
                            parameters = listOf(WinRTParameterDefinition("values", "Array<Int>", isInParameter = true)),
                            methodRowId = 10,
                        ),
                        WinRTMethodDefinition("RoundTripNames", "Array<String>",
                            parameters = listOf(
                                WinRTParameterDefinition("names", "Array<String>", isInParameter = true),
                            ),
                            methodRowId = 11,
                        ),
                        WinRTMethodDefinition("FillNames", "Unit",
                            parameters = listOf(
                                WinRTParameterDefinition("names", "Array<String>", isOutParameter = true),
                            ),
                            methodRowId = 12,
                        ),
                        WinRTMethodDefinition("ReceiveNames", "Unit",
                            parameters = listOf(
                                WinRTParameterDefinition("names", "Array<String>", typeIsByRef = true, isOutParameter = true),
                            ),
                            methodRowId = 13,
                        ),
                        WinRTMethodDefinition("ReceiveNamesForPrefix", "Unit",
                            parameters = listOf(
                                WinRTParameterDefinition("prefix", "String"),
                                WinRTParameterDefinition("names", "Array<String>", typeIsByRef = true, isOutParameter = true),
                            ),
                            methodRowId = 14,
                        ),
                        WinRTMethodDefinition("RoundTripGeneric", "M0",
                            genericParameterCount = 1,
                            genericParameters = listOf(WinRTGenericParameterDefinition("M0", 0)),
                            parameters = listOf(WinRTParameterDefinition("value", "M0")),
                            methodRowId = 15,
                        ),
                        WinRTMethodDefinition("RoundTripGenericArray", "Array<M0>",
                            genericParameterCount = 1,
                            genericParameters = listOf(WinRTGenericParameterDefinition("M0", 0)),
                            parameters = listOf(WinRTParameterDefinition("values", "Array<M0>", isInParameter = true)),
                            methodRowId = 16,
                        ),
                    ),
                    events = listOf(
                        eventWithAccessors("Changed", "Windows.Foundation.EventHandler<Int>", 17, 18),
                        eventWithAccessors("Ticked", "Sample.Foundation.WidgetHandler", 19, 20),
                        eventWithAccessors("Typed", "Windows.Foundation.TypedEventHandler<Sample.Foundation.Widget,Int>", 21, 22),
                        eventWithAccessors("MapChanged", "Windows.Foundation.Collections.MapChangedEventHandler<String,Int>", 23, 24),
                    ),
                ),
                WinRTTypeDefinition("Sample.Foundation", "WidgetPoint", WinRTTypeKind.Struct,
                    fields = listOf(
                        WinRTFieldDefinition(name = "X", typeName = "Float"),
                        WinRTFieldDefinition(name = "Y", typeName = "Float"),
                    ),
                ),
                WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                    iid = Guid("11111111-2222-3333-4444-555555555555"),
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "Unit",
                            parameters = listOf(WinRTParameterDefinition("value", "Int")),
                        ),
                    ),
                ),
                WinRTTypeDefinition("Sample.Foundation", "DefaultWidget", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Foundation.IWidget",
                    activation = WinRTActivationShape(isActivatable = true),
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Sample.Foundation.IWidget",
                            isDefault = true,
                        ),
                    ),
                ),
                WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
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
                        WinRTMethodDefinition("boxed", "Windows.Foundation.IReference<Int>"),
                        WinRTMethodDefinition("boxedPoint", "Sample.Foundation.IBox<Sample.Foundation.WidgetPoint>"),
                    ),
                ),
                sampleInterface("IWidgetFactory", "11111111-2222-3333-4444-555555555554").copy(
                    methods = listOf(
                        WinRTMethodDefinition("CreateInstance", "Sample.Foundation.Widget", methodRowId = 13),
                    ),
                ),
                sampleInterface("IComposableWidgetFactory", "11111111-2222-3333-4444-555555555556").copy(
                    methods = listOf(
                        WinRTMethodDefinition("CreateInstance", "Sample.Foundation.Widget",
                            parameters = listOf(
                                WinRTParameterDefinition("baseInterface", "System.Object"),
                                WinRTParameterDefinition("innerInterface", "System.Object"),
                            ),
                            methodRowId = 15,
                        ),
                    ),
                ),
                sampleInterface("IWidgetStatics", "11111111-2222-3333-4444-555555555557").copy(
                    methods = listOf(
                        WinRTMethodDefinition("Describe", "String",
                            parameters = listOf(WinRTParameterDefinition("prefix", "String")),
                            methodRowId = 14,
                        ),
                        WinRTMethodDefinition("TryDescribe", "Boolean",
                            parameters = listOf(
                                WinRTParameterDefinition("prefix", "String"),
                                WinRTParameterDefinition("description", "String",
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
            namespaceOf("Windows.Foundation.Collections",
                collectionInterface("IKeyValuePair", "11111111-2222-3333-4444-555555555550", 2),
                collectionInterface("IIterable", "11111111-2222-3333-4444-55555555554f", 1),
                collectionInterface("IMap", "11111111-2222-3333-4444-55555555554e", 2).copy(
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
                collectionInterface("IObservableMap", "11111111-2222-3333-4444-555555555557", 2).copy(
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IMap<T0, T1>",
                        ),
                    ),
                    events = listOf(
                        eventWithAccessors("MapChanged", "Windows.Foundation.Collections.MapChangedEventHandler<T0,T1>", 10, 11),
                    ),
                ),
                WinRTTypeDefinition("Windows.Foundation.Collections", "IPropertySet", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-55555555555a"),
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IObservableMap<String, System.Object>",
                        ),
                    ),
                ),
                collectionInterface("IMapChangedEventArgs", "11111111-2222-3333-4444-555555555558", 1).copy(
                    properties = listOf(
                        WinRTPropertyDefinition("CollectionChange", "Windows.Foundation.Collections.CollectionChange", getterMethodName = "get_CollectionChange"),
                        WinRTPropertyDefinition("Key", "T0", getterMethodName = "get_Key"),
                    ),
                ),
                WinRTTypeDefinition("Windows.Foundation.Collections", "CollectionChange", WinRTTypeKind.Enum,
                    enumUnderlyingType = WinRTIntegralType.Int32,
                    enumMembers = listOf(
                        WinRTEnumMemberDefinition("Reset", 0u),
                        WinRTEnumMemberDefinition("ItemInserted", 1u),
                        WinRTEnumMemberDefinition("ItemRemoved", 2u),
                        WinRTEnumMemberDefinition("ItemChanged", 3u),
                    ),
                ),
                WinRTTypeDefinition("Windows.Foundation.Collections", "MapChangedEventHandler", WinRTTypeKind.Delegate,
                    iid = Guid("11111111-2222-3333-4444-555555555559"),
                    genericParameterCount = 2,
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "Unit",
                            parameters = listOf(
                                WinRTParameterDefinition("sender", "Windows.Foundation.Collections.IObservableMap<T0,T1>"),
                                WinRTParameterDefinition("event", "Windows.Foundation.Collections.IMapChangedEventArgs<T0>"),
                            ),
                        ),
                    ),
                ),
            ),
            namespaceOf("Windows.UI.Core",
                WinRTTypeDefinition("Windows.UI.Core", "ICoreDispatcher", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555560"),
                    events = listOf(
                        eventWithAccessors("AcceleratorKeyActivated", "Windows.Foundation.TypedEventHandler<Windows.UI.Core.ICoreDispatcher,Windows.UI.Core.AcceleratorKeyEventArgs>", 12, 13),
                    ),
                ),
                WinRTTypeDefinition("Windows.UI.Core", "AcceleratorKeyEventArgs", WinRTTypeKind.RuntimeClass,
                    iid = Guid("11111111-2222-3333-4444-555555555564"),
                    defaultInterfaceName = "Windows.UI.Core.IAcceleratorKeyEventArgs",
                ),
                WinRTTypeDefinition("Windows.UI.Core", "IAcceleratorKeyEventArgs", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555567"),
                ),
            ),
            namespaceOf("Microsoft.UI.Dispatching",
                WinRTTypeDefinition("Microsoft.UI.Dispatching", "IDispatcherQueueTimer", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555565"),
                    events = listOf(
                        eventWithAccessors("Tick", "Windows.Foundation.TypedEventHandler<Microsoft.UI.Dispatching.DispatcherQueueTimer,System.Object>", 14, 15),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Dispatching", "DispatcherQueueTimer", WinRTTypeKind.RuntimeClass,
                    iid = Guid("11111111-2222-3333-4444-555555555566"),
                    defaultInterfaceName = "Microsoft.UI.Dispatching.IDispatcherQueueTimer",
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
        windowNative.assertContainsAll(
            "package winrt.interop", "public object WindowNative",
            "Guid(\"EECDBF0E-BAE9-4CB6-A68E-9598E1CB57BB\")",
        )
        assertEquals(1, windowNative.projectionCallSiteCount())
        windowNative.assertContainsAll(
            "val __winrtCallSiteResult: io.github.composefluent.winrt.runtime.RawAddress",
            "preventReleaseOnDispose = true", "kotlin.Int = 3",
        )
        windowNative.assertNoSlowPath()

        val initializeWithWindow = filesByPath.getValue("winrt/interop/InitializeWithWindow.kt").contents
        initializeWithWindow.assertContainsAll(
            "public object InitializeWithWindow",
            "Guid(\"3E68D4BD-7135-4D10-8018-9FB6D9F33FA1\")",
            "public fun initialize(target: Any, hwnd: RawAddress)",
            "WinRTModulePlatformAbiCall.", "preventReleaseOnDispose = true",
        )
        initializeWithWindow.assertNoSlowPath()

        val inputPaneInterop = filesByPath.getValue("windows/ui/viewmanagement/InputPaneInterop.kt").contents
        inputPaneInterop.assertInteropSlot(6)
        inputPaneInterop.assertContainsAll(
            "package windows.ui.viewmanagement", "public object InputPaneInterop",
            "Guid(\"75CF2C57-9195-4931-8332-F0B409E916AF\")",
            "public fun getForWindow(appWindow: RawAddress): InputPane",
            "ActivationFactory.get(InputPane.Metadata.TYPE_NAME, I_INPUT_PANE_INTEROP_IID)",
            "InputPane.Metadata.DEFAULT_INTERFACE_IID", "InputPane.Metadata.wrap(",
            "WinRTModulePlatformAbiCall.",
        )
        inputPaneInterop.assertNoSlowPath()

        val win32Interop = filesByPath.getValue("microsoft/ui/Win32Interop.kt").contents
        win32Interop.assertContainsAll(
            "package microsoft.ui", "public object Win32Interop", "Windowing_GetWindowIdFromWindow",
            "Windowing_GetIconFromIconId", "Microsoft.Internal.FrameworkUdk.dll",
            "WinRTNativeExportInvoker.invokeHResultAddressAddress",
            "WinRTNativeExportInvoker.invokeHResultStruct8Address",
        )

        val namespaceAdditions = filesByPath.getValue("io/github/composefluent/winrt/projections/support/WinRTNamespaceAdditions.kt").contents
        namespaceAdditions.assertContainsAll(
            "microsoft.ui.Win32Interop", "windows.ui.viewmanagement.InputPaneInterop",
            "winrt.interop.WindowNative", "winrt.interop.InitializeWithWindow",
        )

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
        dataTransfer.assertInteropSlot(4)
        dataTransfer.assertContainsAll(
            "Guid(\"A5CAEE9B-8708-49D1-8D36-67D25A8DA00C\")",
            "public fun showShareUIForWindow(appWindow: RawAddress)",
            "WinRTModulePlatformAbiCall.",
        )
        dataTransfer.assertExcludesAll("WinRTProjectionIntrinsic")

        val playTo = filesByPath.getValue("windows/media/playto/PlayToManagerInterop.kt").contents
        playTo.assertInteropSlot(7)
        playTo.assertContainsAll(
            "public fun showPlayToUIForWindow(appWindow: RawAddress)",
            "WinRTModulePlatformAbiCall.",
        )
        playTo.assertExcludesAll("WinRTProjectionIntrinsic")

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
        moduleCallSites.assertContainsAll("IInspectableReference", "): Unit")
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
            callSiteSupport.assertContainsAll(
                "val $name: Guid = Guid(\"$iid\")",
                "interfaceId = WinRTModulePlatformAbiCall.$name,",
            )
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
        userConsent.assertContainsAll("resultIid,")
        userConsent.assertExcludesAll("HString.createReference", "__messageAbi")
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
        webAuthentication.assertExcludesAll("winRTProjectionMarshaler(", "ProjectionMarshaler.abi")
        assertTrue(callSiteSupport.contains("fromOwnedOperation<WebTokenRequestResult?>("))
        webAuthentication.assertContainsAll("import windows.security.credentials.WebAccount")
        webAuthentication.assertExcludesAll("import io.github.composefluent.winrt.runtime.winRTProjectionMarshaler")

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
            codec.assertContainsAll("role = WinRTProjectionAbiCodecRole.FROM_ABI", "consumesOwnedAbi = true")
        }
        callSiteSupport.assertExcludesAll(
            "IUnknownReference", "role = WinRTProjectionAbiCodecRole.TO_ABI",
            "role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER",
        )

        listOf(printManager, userConsent, webAuthentication, accountsSettings).forEach { source ->
            source.assertContainsAll("WINRT_E_NULL_ABI_RETURN")
            source.assertNoSlowPath()
            source.assertExcludesAll(
                "__asyncReference", ".pointer.asRawAddress()", "WinRTAsyncProjectionInterop",
                "invokeGenericArgs",
            )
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
            source.assertContainsAll("import windows.foundation.IAsyncOperation")
            source.assertExcludesAll("import windows.foundation.IAsyncOperation`1")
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
                        namespaceOf("Windows.Foundation",
                            WinRTTypeDefinition("Windows.Foundation", "IStringable", WinRTTypeKind.Interface),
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
        addition.assertContainsAll(
            "package microsoft.ui.dispatching", "@OptIn(InternalWinRTApi::class)",
            "public class DispatcherQueueCoroutineDispatcher",
            ": CoroutineDispatcher()", "private val dispatcherQueue: DispatcherQueue",
            "private val drainHandler: DispatcherQueueHandler = DispatcherQueueHandler",
            "override fun dispatch(context: CoroutineContext, block: Runnable)",
            "public fun post(action: () -> Unit): Boolean", "dispatcherQueue.tryEnqueue(drainHandler)",
            "DispatcherQueueHandler(posts::drain)", "posts.post(action, enqueue)",
            "public fun DispatcherQueue.asCoroutineDispatcher(): DispatcherQueueCoroutineDispatcher",
        )
        addition.assertExcludesAll("removeAt(0)", "enqueueReusable")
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

        generatedContents.assertContainsAll("data class NamespaceAdditionEntry_sample_lib_jar")
        generatedContents.assertExcludesAll("data class NamespaceAdditionEntry(")
    }

    @Test
    fun generator_projects_mutable_vector_runtime_surface() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("INameVector", "11111111-2222-3333-4444-555555555557").copy(
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Windows.Foundation.Collections.IVector<String>",
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "NameVector", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.INameVector",
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.INameVector",
                        isDefault = true,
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
                contents.assertContainsAll(
                    "override fun add(index: Int, element: String)",
                    "override fun subList(fromIndex: Int, toIndex: Int): MutableList<String>",
                    "AbstractMutableList<String>()",
                )
            }
        }
        assertFalse(contents, contents.contains("Iterable<String> by __iNameVectorIterableCollection"))
        if (!contents.contains("WinRTListProjection.fromAbi")) {
            contents.assertContainsAll(
                "IVector.Metadata.GETAT_SLOT", "IVector.Metadata.SETAT_SLOT", "IVector.Metadata.INSERTAT_SLOT",
                "IVector.Metadata.REMOVEAT_SLOT", "IVector.Metadata.APPEND_SLOT",
                "IVector.Metadata.CLEAR_SLOT",
            )
        }
        contents.assertContainsAll(
            "REQUIRED_MAPPED_HELPER_PLANS",
            "Windows.Foundation.Collections.IVector<String>|IList|idic",
            "removeGeneric=System.Collections.Generic.IEnumerable<String>",
            "ParameterizedInterfaceId.createFromSignature(WinRTCollectionInterfaceIds.vectorSignature(WinRTTypeSignature.string()))",
        )
        contents.assertExcludesAll("Metadata.acquireInterface(_inner, IVector.Metadata.IID)")
    }

    private fun assertOwnerScopedSupport(
        files: Map<String, KotlinProjectionFile>,
        owner: String,
        suffix: String,
    ) {
        val manifest = files.getValue("compiler-support.tsv").contents
        manifest.assertContainsAll(
            "projection-registrar\tio.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic\tprojection-registrar.tsv\t",
            "\t$owner",
        )
        manifest.assertExcludesAll("generic-type-instantiation\t", "generic-abi-registry\t")

        val anchor = files.getValue("WinRTProjectionSupportAnchor_$suffix.kt").contents
        anchor.assertContainsAll(
            "@PublishedApi",
            "internal fun WinRTProjectionSupportAnchor_${suffix}Initialize()",
            "WinRTProjectionSupportIntrinsic.ensureInitialized()",
        )
        assertEquals(1, files.keys.count { it.startsWith("WinRTProjectionSupportAnchor_") })
        assertTrue(files.keys.any { it.startsWith("WinRTEventProjectionHelper_${suffix}_") })
        assertFalse(files.containsKey("WinRTEventProjectionHelper_000.kt"))

        val generics = files.filterKeys { it.startsWith("WinRTClosedGenericProjectionHelper_${suffix}_") }
            .values.joinToString("\n", transform = KotlinProjectionFile::contents)
        generics.assertContainsAll("WinRTClosedProjection_", "_$suffix")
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
        compilerSupportManifest.assertContainsAll(
            "kind\tclassName\tsourceFile\tentries\towner",
            "projection-registrar\tio.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic\tprojection-registrar.tsv",
        )
        compilerSupportManifest.assertExcludesAll(
            "event-source\t", "generic-type-instantiation\t", "generic-abi-registry\t",
        )

        val typeShapeDescriptors = filesByName.getValue("type-shape-descriptors.tsv").contents
        typeShapeDescriptors.assertContainsAll("projectedTypeName\tkey\tvalue", "\tWRITES_ABI_DECLARATION\t")
        assertFalse(
            filesByName.values
                .filter { file -> file.relativePath.endsWith(".kt") }
                .any { file -> file.contents.contains("WRITES_ABI_DECLARATION") },
        )

        val closedGenericHelpers = filesByName
            .filterKeys { fileName -> fileName.startsWith("WinRTClosedGenericProjectionHelper_") }
            .values
            .joinToString("\n", transform = KotlinProjectionFile::contents)
        closedGenericHelpers.assertContainsAll(
            "@file:OptIn(\n  InternalWinRTApi::class,\n  ExperimentalAtomicApi::class,\n)",
            "@Volatile", "publishGeneratedWinRTObjectReference(", "internal object WinRTClosedProjection_",
        )
        closedGenericHelpers.assertExcludesAll("AtomicReference<IUnknownReference?>")
        assertTrue(
            closedGenericHelpers,
            closedGenericHelpers.contains("IBox<WidgetPoint>") &&
                closedGenericHelpers.contains("override val `value`: WidgetPoint") &&
                closedGenericHelpers.projectionCallSiteCount() > 0 &&
                closedGenericHelpers.contains("val __winrtCallSiteResult: WidgetPoint") &&
                closedGenericHelpers.contains("winRTProjectionCallSiteArguments("),
        )
        closedGenericHelpers.assertContainsAll("referenceValueAdapter", "generatedInterface(")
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
        eventProjectionHelpers.assertContainsAll(
            "@file:Suppress(", "\"USELESS_IS_CHECK\"", "\"USELESS_CAST\"", "WinRTEventHandlerBinding<",
            "argsKind =", "@WinRTProjectionInboundCallSite", "handler: EventHandler<Int>", "sender: Any?",
            "args: Int",
        )
        eventProjectionHelpers.assertExcludesAll(
            "eventSourceEntriesChunk000", "fun register()", "eventSourceFactoryFor",
            "eventHandlerEventSourceFactoryFor", "WinRTEventSourceFactory?",
        )
        assertTrue(eventProjectionHelpers.normalizedSource().contains("WinRTEventHandlerBinding<Int>(argsKind ="))
        assertTrue(eventProjectionHelpers.contains(Regex("""private val binding_[0-9a-f]{16}: WinRTEventBinding<\*>""")))
        assertTrue(eventProjectionHelpers.normalizedSource().contains(".createEvent(objectReference, vtableIndexForAddHandler, xamlLifetime)"))
        eventProjectionHelpers.assertContainsAll(
            "abiType = \"System.Object\"", "abiType = \"kotlin.Int\"", "handler.invoke(sender, args)",
        )
        assertTrue(
            eventProjectionHelpers.normalizedSource()
                .contains("abiEntryPoint = winRTProjectionInboundEntryPoint(::invokeEvent_"),
        )
        assertTrue(Regex("internal fun invokeEvent_[0-9a-f]{16}\\(").findAll(eventProjectionHelpers).count() >= 1)
        assertFalse(eventProjectionHelpers.contains("\"_EventSource_Windows_Foundation_TypedEventHandler"))
        eventProjectionHelpers.normalizedSource().assertContainsAll(
            "WinRTTypedEventHandlerBinding<Widget?, Int>(",
            "winRTProjectionInboundEntryPoint(::invokeEvent_",
        )
        eventProjectionHelpers.assertContainsAll("WinRTEventBinding<WidgetHandler>")
        eventProjectionHelpers.assertExcludesAll(
            "usesSharedEventHandlerSource = true,\n    genericArgumentTypeNames = listOf(\"Sample.Foundation.Widget\", \"Int\")",
            "internal class _EventSource_Sample_Foundation_WidgetHandler",
        )
        eventProjectionHelpers.normalizedSource().assertContainsAll(
            "object : EventSourceState<WidgetHandler>(",
            "override fun createEventInvoke(): WidgetHandler = this",
        )
        eventProjectionHelpers.assertContainsAll(
            "WinRTDelegateBridge.createProjectedDelegateHandle(handler)",
            "private object Marshaler",
        )
        assertTrue(eventProjectionHelpers.normalizedSource().contains("WinRTDelegateBridge.createDelegate(Marshaler.descriptor)"))
        eventProjectionHelpers.assertExcludesAll(
            "return handler.createWinRTDelegateHandle()",
            "\"_EventSource_Sample_Foundation_WidgetHandler\" ->",
        )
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
        eventProjectionHelpers.assertContainsAll("internal object WinRTEventProjectionHelper_", "fun createEvent_")
        eventProjectionHelpers.assertExcludesAll(
            "fun installEventSources()", "WinRTEventProjectionRegistry", "fun createEventSource(",
            "WinRTEventSourceRuntime.createEventSource(", "No WinRT event source registered",
            "ownerType = \"Sample.Foundation.IWidget\"", "install:", "EventSourceEntry",
        )
        assertFalse(filesByName.containsKey("WinRTAbiImplementationPlan.kt"))
        assertFalse(filesByName.containsKey("WinRTTypeShapeWriterPlan.kt"))
    }

    private fun assertAuthoringWrappers(filesByName: Map<String, KotlinProjectionFile>) {
        val authoringMetadataMappingHelper = filesByName.getValue("AuthoringMetadataTypeMappingHelper.kt").contents
        authoringMetadataMappingHelper.assertContainsAll(
            "object AuthoringMetadataTypeMappingHelper",
            "Sample.Foundation.Widget->ABI.Sample.Foundation.Widget",
            "fun initialize()",
            "ComWrappersSupport.registerAuthoringMetadataTypeMappings",
            "fun getMetadataTypeMapping(", "projectedTypeName: String",
        )
        val authoringWrapperPlan = filesByName.getValue("WinRTAuthoringWrapperPlan.kt").contents
        authoringWrapperPlan.assertContainsAll(
            "data class AuthoringWrapperEntry",
            "projectedTypeName = \"Sample.Foundation.Widget\"",
            "metadataTypeName = \"ABI.Sample.Foundation.Widget\"",
            "defaultInterfaceName = \"Sample.Foundation.IWidget\"",
            "implementedInterfaceNames = listOf(\"Sample.Foundation.IWidget\")",
        )
        val widgetWrapperEntry = authoringWrapperPlan.substringAfter("projectedTypeName = \"Sample.Foundation.Widget\"")
            .substringBefore("AuthoringWrapperEntry(")
        widgetWrapperEntry.assertContainsAll(
            "\"Sample.Foundation.IWidgetFactory\"", "\"Sample.Foundation.IWidgetStatics\"",
        )
        authoringWrapperPlan.assertContainsAll(
            "fun wrapperForProjectedType(", "projectedTypeName: String", "AuthoringWrapperEntry?",
        )
        val authoringAbiClassPlan = filesByName.getValue("WinRTAuthoringAbiClassPlan.kt").contents
        authoringAbiClassPlan.assertContainsAll(
            "data class AuthoringAbiClassEntry",
            "projectedTypeName = \"Sample.Foundation.Widget\"",
            "abiTypeName = \"ABI.Sample.Foundation.Widget\"",
            "defaultInterfaceName = \"Sample.Foundation.IWidget\"",
            "marshalerFamily = \"MarshalInterface\"", "ABI_OPERATIONS", "\"CreateMarshaler2\"",
            "\"FromManagedArray\"", "fun abiClassForProjectedType(", "projectedTypeName: String",
            "AuthoringAbiClassEntry?",
        )
        val authoringWrappers = filesByName.getValue("WinRTAuthoringWrappers.kt").contents
        authoringWrappers.assertContainsAll(
            "object _AuthoringWrapper_Sample_Foundation_Widget",
            "projectedTypeName: String = \"Sample.Foundation.Widget\"",
            "metadataTypeName: String = \"ABI.Sample.Foundation.Widget\"",
            "defaultInterfaceName: String? = \"Sample.Foundation.IWidget\"",
            "fun wrap(instance: IInspectableReference): Widget",
            "ComWrappersSupport.findObject(instance.pointer.asRawAddress(),",
            "Widget::class",
            "Authored ABI instance for Sample.Foundation.Widget is not backed by a registered Kotlin authored object.",
            "fun fromAbi(pointer: RawAddress): Widget?",
            "return wrap(IInspectableReference(pointer.asRawComPtr()))",
            "object WinRTAuthoringWrappers",
            "fun fromAbi(runtimeClassName: String, pointer: RawAddress): Any?",
        )
        authoringWrappers.assertExcludesAll("Widget.Metadata.wrap(instance)")
        val authoringAbiClasses = filesByName.getValue("WinRTAuthoringAbiClasses.kt").contents
        authoringAbiClasses.assertContainsAll(
            "object _AuthoringAbiClass_Sample_Foundation_Widget",
            "defaultInterfaceId: Guid = IWidget.Metadata.IID",
            "fun CreateMarshaler(", "fun CreateMarshaler2(", "ComWrappersSupport.tryUnwrapObject(it) ?:",
            "ComWrappersSupport.createCCWForObject", "interfaceId", "fun GetAbi(",
        )
        assertTrue(authoringAbiClasses.replace(Regex("\\s+"), " ").contains("marshaler?.pointer?.let({ it.asRawAddress() })"))
        authoringAbiClasses.assertContainsAll(
            "fun FromAbi(",
            "_AuthoringWrapper_Sample_Foundation_Widget.fromAbi(pointer)",
            "marshaler.acquireOwnedPointer().asRawAddress()",
            "fun DisposeAbi(pointer: RawAddress)",
            "private fun arrayMarshaler(): Marshaler<Widget>",
            "Marshaler.interfaceType(",
            "WinRTTypeHandle(projectedTypeName, defaultInterfaceId)",
            "_AuthoringWrapper_Sample_Foundation_Widget.fromAbi(value.nativeObject.pointer.asRawAddress())",
            "fun CreateMarshalerArray(", "createMarshalerArray(values)",
            "fun GetAbiArray(marshaler: WinRTAbiArray?)", "fun FromAbiArray(", "fromAbiArray(length, data)",
            "fun CopyAbiArray(", "values[index] = value", "fun FromManagedArray(", "fromManagedArray(values)",
            "fun DisposeMarshalerArray(", "fun DisposeAbiArray(", "object WinRTAuthoringAbiClasses",
        )
        authoringAbiClasses.assertExcludesAll("unsupportedAuthoringAbiArrayOperation")
    }

    private fun assertProjectedArrayCalls(model: WinRTMetadataModel) {
        val projectionFilesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetInterface = projectionFilesByName.getValue("IWidget.kt").contents
        val widgetClass = projectionFilesByName.getValue("Widget.kt").contents
        widgetInterface.assertContainsAll(
            "fun roundTripNames(names: Array<String>): Array<String>",
            "fun fillNames(names: Array<String>)", "fun receiveNames(): Array<String>",
            "fun receiveNamesForPrefix(prefix: String): Array<String>",
        )
        widgetInterface.assertExcludesAll("receiveNames(names: Array<String>)")
        widgetClass.assertContainsAll("WinRTModulePlatformAbiCall.callSite_", "IWidget.Metadata.RECEIVENAMES_SLOT")
        widgetClass.assertExcludesAll("WinRTProjectionIntrinsic.getArray(", "__namesArrayMarshaler")
        val moduleCallSites = projectionFilesByName.getValue("WinRTModulePlatformAbiCall.kt").contents
        moduleCallSites.assertContainsAll(
            "@WinRTProjectionCallSite(", "Array<String>", "codec_create_", "codec_copyFromAbi_",
            "WinRTCallSiteParameterDirection.PASS_ARRAY", "@WinRTProjectionAbiType(",
            "kind = WinRTProjectionAbiTypeKind.ARRAY",
        )
        moduleCallSites.assertExcludesAll("codec_fromAbiArray_", "codec_disposeAbiArray_", "abiShape", "vararg")
    }

    private fun assertAuthoringActivation(filesByName: Map<String, KotlinProjectionFile>) {
        val customQiPlan = filesByName.getValue("WinRTAuthoringCustomQueryInterfacePlan.kt").contents
        customQiPlan.assertContainsAll(
            "data class AuthoringCustomQueryInterfaceEntry",
            "projectedTypeName = \"Sample.Foundation.Widget\"",
            "overridableInterfaceNames = listOf(\"Sample.Foundation.IWidget\")",
            "notHandledInterfaceNames = NOT_HANDLED_INTERFACE_NAMES",
            "IInspectable", "IWeakReferenceSource", "forwardTarget = \"NativeObject.TryAs\"",
            "fun customQueryInterfaceForProjectedType(", "AuthoringCustomQueryInterfaceEntry?",
        )
        val activationFactoryPlan = filesByName.getValue("WinRTAuthoringActivationFactoryPlan.kt").contents
        assertTrue(activationFactoryPlan.contains("data class AuthoringActivationFactoryEntry"))
        fun activationEntryFor(projectedTypeName: String): String {
            val entry = activationFactoryPlan.substringAfter("projectedTypeName = \"$projectedTypeName\"")
            return entry.substringBefore("AuthoringActivationFactoryEntry(")
        }
        val defaultWidgetActivationEntry = activationEntryFor("Sample.Foundation.DefaultWidget")
        val widgetActivationEntry = activationEntryFor("Sample.Foundation.Widget")
        defaultWidgetActivationEntry.assertContainsAll(
            "serverFactoryTypeName = \"ABI.Sample.Foundation.DefaultWidgetServerActivationFactory\"",
            "isActivatable = true", "implementsIActivationFactory = true",
            "factoryInterfaceNames = emptyList()",
            "activatableFactoryInterfaceNames = emptyList()",
            "staticFactoryInterfaceNames = emptyList()", "activatableFactoryMemberNames = emptyList()",
            "staticFactoryMemberNames = emptyList()", "composableFactoryMemberNames = emptyList()",
            "makeMethod = \"MarshalInspectable.CreateMarshaler2(IID.IActivationFactory).Detach\"",
            "activateInstanceBehavior = \"newProjectedInstanceToMarshalInspectable\"",
            "runClassConstructorTypeName = \"Sample.Foundation.DefaultWidget\"",
        )
        widgetActivationEntry.assertContainsAll(
            "serverFactoryTypeName = \"ABI.Sample.Foundation.WidgetServerActivationFactory\"",
            "isActivatable = false", "implementsIActivationFactory = true",
        )
        val widgetFactoryInterfaceNames = widgetActivationEntry
            .substringAfter("factoryInterfaceNames = listOf(")
            .substringBefore(")")
        widgetFactoryInterfaceNames.assertContainsAll(
            "\"Sample.Foundation.IWidgetFactory\"", "\"Sample.Foundation.IWidgetStatics\"",
            "\"Sample.Foundation.IComposableWidgetFactory\"",
        )
        widgetActivationEntry.assertContainsAll(
            "activatableFactoryInterfaceNames = listOf(\"Sample.Foundation.IWidgetFactory\")",
            "staticFactoryInterfaceNames = listOf(\"Sample.Foundation.IWidgetStatics\")",
            "activatableFactoryMemberNames = listOf(\"Sample.Foundation.IWidgetFactory.CreateInstance\")",
        )
        val staticFactoryMemberNames = widgetActivationEntry
            .substringAfter("staticFactoryMemberNames =")
            .substringBefore("composableFactoryMemberNames =")
        staticFactoryMemberNames.assertContainsAll(
            "\"Sample.Foundation.IWidgetStatics.Describe\"",
            "\"Sample.Foundation.IWidgetStatics.TryDescribe\"",
        )
        widgetActivationEntry.assertContainsAll(
            "composableFactoryMemberNames =",
            "\"Sample.Foundation.IComposableWidgetFactory.CreateInstance\"",
            "makeMethod = \"MarshalInspectable.CreateMarshaler2(IID.IActivationFactory).Detach\"",
            "activateInstanceBehavior = \"notImplemented\"",
            "runClassConstructorTypeName = \"Sample.Foundation.Widget\"",
        )
        activationFactoryPlan.assertContainsAll("fun factoryForProjectedType(", "fun installActivationFactories(")
        val moduleActivationFactoryPlan = filesByName.getValue("WinRTAuthoringModuleActivationFactoryPlan.kt").contents
        moduleActivationFactoryPlan.assertContainsAll(
            "data class AuthoringModuleActivationFactoryEntry",
            "runtimeClassName = \"Sample.Foundation.DefaultWidget\"",
            "runtimeClassName = \"Sample.Foundation.Widget\"",
            "serverFactoryTypeName = \"ABI.Sample.Foundation.DefaultWidgetServerActivationFactory\"",
            "serverFactoryTypeName = \"ABI.Sample.Foundation.WidgetServerActivationFactory\"",
            "fun entryForRuntimeClassName(", "fun getActivationFactory(", "factory(entry, interfaceId)",
            "fallback(runtimeClassName, interfaceId)", "fun installModuleActivationFactories(",
            "fun registerModuleActivationFactories(",
            "ComWrappersSupport.registerAuthoringActivationFactory",
            "createFactory(entry)",
        )
        val serverActivationFactories = filesByName.getValue("WinRTAuthoringServerActivationFactories.kt").contents
        serverActivationFactories.assertContainsAll(
            "internal class _ServerActivationFactory_Sample_Foundation_DefaultWidget",
            "internal class _ServerActivationFactory_Sample_Foundation_Widget",
            "WinRTActivationFactory",
            "override fun activateInstance(): ComObjectReference",
            "DefaultWidget()", "does not expose default activation",
            "object WinRTAuthoringServerActivationFactories",
            "WinRTAuthoringModuleActivationFactoryPlan.registerModuleActivationFactories",
            "ComWrappersSupport.createCCWForObject", "fun factoryInterfaces()",
            "WinRTInspectableInterfaceDefinition", "IWidgetFactory.Metadata.IID",
            "IComposableWidgetFactory.Metadata.IID", "IWidgetStatics.Metadata.IID",
            "WinRTInspectableMethodDefinition", "val __result = Widget(",
            "val __result = Widget.describe(__arg0)", "val __arg1 = WinRTOut<String>()",
            "val __result = Widget.tryDescribe(__arg0, __arg1)",
        )
        val normalizedServerActivationFactories = serverActivationFactories.replace(Regex("\\s+"), " ")
        assertTrue(
            serverActivationFactories,
            normalizedServerActivationFactories.contains(
                "PlatformAbi.writePointer(rawArgs[1] as RawAddress, NativeStringMarshaller.toOwnedAbi(__arg1.value))",
            ),
        )
        serverActivationFactories.assertContainsAll(
            "PlatformAbi.writePointer(rawArgs[1] as RawAddress, PlatformAbi.nullPointer)",
            "ComWrappersSupport.detachCCWForObject(__result",
            "Guid(\"11111111-2222-3333-4444-555555555553\")",
        )
        val composableFactoryDefinition = serverActivationFactories
            .substringAfter("IComposableWidgetFactory.Metadata.IID")
            .substringBefore("IWidgetFactory.Metadata.IID")
        composableFactoryDefinition.assertExcludesAll("val __arg0", "val __arg1")
        serverActivationFactories.assertContainsAll(
            "_ServerActivationFactory_Sample_Foundation_Widget()",
            "ComWrappersSupport.createCCWForActivationFactory",
            "IID.IActivationFactory",
        )
        serverActivationFactories.assertExcludesAll(
            "val __result = Widget(prefix)", "ComVtableInvoker", "invokeGenericArgs",
        )
        val hostExports = filesByName.getValue("WinRTAuthoringHostExports.kt").contents
        hostExports.assertContainsAll(
            "object WinRTAuthoringHostExports",
            "WinRTAuthoringHostExportRegistry.registerHostExports",
            "\"io.github.composefluent.winrt.projections.support.WinRTAuthoringHostExports\"",
            "WinRTAuthoringServerActivationFactories.register()",
            "override fun dllGetActivationFactory(", "registerActivationFactories()",
            "WinRTAuthoringHostBridge.dllGetActivationFactory(activatableClassId, factoryOut)",
        )
        assertTrue(hostExports.contains("@JvmStatic") || hostExports.contains("@kotlin.jvm.JvmStatic"))
        hostExports.assertContainsAll(
            "fun dllGetActivationFactoryAddress(activatableClassId: Long, factoryOut: Long): Int",
            "RawAddress(activatableClassId)", "fun dllCanUnloadNow(): Int",
            "WinRTAuthoringHostBridge.dllCanUnloadNow()", "fun dllCanUnloadNowAddress(): Int",
        )
    }

    private fun assertScopedHostExports(scopedHostFilesByName: Map<String, KotlinProjectionFile>) {
        val scopedModuleActivationFactoryPlan = scopedHostFilesByName.getValue("WinRTAuthoringModuleActivationFactoryPlan_sample_component_jar.kt").contents
        val scopedServerActivationFactories = scopedHostFilesByName.getValue("WinRTAuthoringServerActivationFactories_sample_component_jar.kt").contents
        val scopedHostExports = scopedHostFilesByName.getValue("WinRTAuthoringHostExports_sample_component_jar.kt").contents
        assertTrue(scopedModuleActivationFactoryPlan.contains("object WinRTAuthoringModuleActivationFactoryPlan_sample_component_jar"))
        scopedServerActivationFactories.assertContainsAll(
            "object WinRTAuthoringServerActivationFactories_sample_component_jar",
            "WinRTAuthoringModuleActivationFactoryPlan_sample_component_jar.registerModuleActivationFactories",
        )
        scopedHostExports.assertContainsAll(
            "object WinRTAuthoringHostExports_sample_component_jar",
            "\"io.github.composefluent.winrt.projections.support.WinRTAuthoringHostExports_sample_component_jar\"",
            "WinRTAuthoringServerActivationFactories_sample_component_jar.register()",
        )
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
        nativeCommonHostExports.assertContainsAll(
            "object WinRTAuthoringHostExports_sample_component_dll",
            "WinRTAuthoringHostExportRegistry.registerHostExports",
            "WinRTAuthoringServerActivationFactories_sample_component_dll.register()",
            "@CName(\"DllGetActivationFactory\")", "@CName(\"DllCanUnloadNow\")",
        )
        nativeCommonHostExports.assertExcludesAll("WinRTAuthoringHostManifestLoader", "@JvmStatic")
    }

    private fun assertAuthoringCcwFactories(filesByName: Map<String, KotlinProjectionFile>) {
        val ccwFactories = filesByName.getValue("WinRTAuthoringCcwFactories.kt").contents
        ccwFactories.assertContainsAll(
            "object WinRTAuthoringCcwFactories",
            "ComWrappersSupport.registerStaticCcwDefinition(",
            "Widget::class",
        )
        assertTrue(
            ccwFactories.contains("private object AuthoredTypeCcwDefinitionHolder_Sample_Foundation_Widget"),
        )
        assertTrue(
            ccwFactories.contains("AuthoredTypeCcwDefinitionHolder_Sample_Foundation_Widget.definition"),
        )
        ccwFactories.assertContainsAll(
            "queryInterfaceFallback = { obj, requestedInterfaceId ->",
            "queryInterfaceForSample_Foundation_Widget(obj, requestedInterfaceId)",
            "requestedInterfaceId == IID.IInspectable",
            "val winRTObject = value as? IWinRTObject ?: return null",
            "winRTObject.nativeObject", "tryQueryInterface(requestedInterfaceId)", "WinRTCcwDefinition",
            "WinRTInspectableInterfaceDefinition", "interfaceId = IWidget.Metadata.IID", "methods = listOf(",
            "WinRTInspectableMethodDefinition", "managedHandler = { managedValue, rawArgs ->",
            "val value = managedValue as Widget",
            "signature = ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer)",
            "val __arg0 = WinRTObjectMarshaller.fromAbi(rawArgs[0] as RawAddress)",
        )
        ccwFactories.assertExcludesAll(
            "ComWrappersSupport.registerCcwFactory(Widget::class",
            "createCcwDefinitionForSample_Foundation_Widget",
            "queryInterfaceForSample_Foundation_Widget(obj as Widget, requestedInterfaceId)",
        )
        val widgetCcwDefinition = ccwFactories
            .substringAfter("private object AuthoredTypeCcwDefinitionHolder_Sample_Foundation_Widget")
            .substringBefore("internal object WinRTAuthoringCcwFactories")
        widgetCcwDefinition.assertContainsAll("value.__winrtAuthoringInvokeEchoObject(__arg0)")
        widgetCcwDefinition.assertExcludesAll("value.echoObject(__arg0)")
        ccwFactories.assertContainsAll(
            "WinRTObjectMarshaller.createMarshaler(__result).use",
            "ComAbiValueKind.Struct(WidgetPoint.Metadata.layout.abiLayout)",
            "WidgetPoint.Metadata.fromAbi(rawArgs[0] as RawAddress)",
        )
        widgetCcwDefinition.assertContainsAll("value.__winrtAuthoringInvokeRoundTripPoint(__arg0)")
        widgetCcwDefinition.assertExcludesAll("value.roundTripPoint(__arg0)")
        ccwFactories.assertContainsAll("WidgetPoint.Metadata.copyTo(__result")
        ccwFactories.assertExcludesAll(
            "acquireBorrowedInterfaceReference(", "preventReleaseOnDispose = true",
            ".use { __borrowed -> __borrowed.acquireOwnedPointer() }",
        )
        assertTrue(ccwFactories.normalizedSource().contains("WinRTBorrowedDelegateReference(__delegatePointer,"))
        ccwFactories.assertContainsAll("WinRTDelegateVftblSlots.Invoke")
        ccwFactories.assertExcludesAll(
            "override val nativeObject", "WidgetHandler.Metadata.fromAbi(", "EventHandler.Metadata",
            "WinRTDelegateReference.fromAbi(", "WinRTDelegateDescriptor", "MarshalDelegate.fromBorrowedAbi(",
            "Authored delegate argument Sample.Foundation.WidgetHandler was null.",
        )
        widgetCcwDefinition.assertContainsAll("value.__winrtAuthoringInvokeRoundTripHandler(__arg0)")
        widgetCcwDefinition.assertExcludesAll("value.roundTripHandler(__arg0)")
        assertTrue(ccwFactories.contains("ComWrappersSupport.detachCCWForObject(__result"))
        assertTrue(filesByName.values.any { it.contents.contains("Guid(\"11111111-2222-3333-4444-555555555555\")") })
        ccwFactories.assertContainsAll(
            "ComAbiValueKind.Int32", "val __arg0 = run {", "val __arrayLength = rawArgs[0] as Int",
            "Array(__arrayLength) { __index ->", "value.sumValues(__arg0)",
            "val __arrayMarshaler = Marshaler.string()",
            "__arrayMarshaler.fromAbiArray(__arrayLength, __arrayData)",
            "value.roundTripNames(__arg0)",
        )
        assertTrue(ccwFactories.normalizedSource().contains("PlatformAbi.zeroBytes(__arrayData, __arrayLength.toLong() * NativeAbiLayout.ADDRESS.byteSize)"))
        ccwFactories.assertContainsAll(
            "Array(__arrayLength) { \"\" }", "value.fillNames(__arg0)",
            "__arrayMarshaler.copyManagedArray(__arg0, rawArgs[1] as RawAddress)",
            "val __returnArrayMarshaler = Marshaler.string()",
            "val __returnArray = __returnArrayMarshaler.fromManagedArray(__result)",
            "PlatformAbi.writeInt32(rawArgs[2] as RawAddress, __returnArray?.length ?: 0)",
            "PlatformAbi.writePointer(rawArgs[3] as RawAddress",
            "val __result = value.receiveNames()",
            "PlatformAbi.writeInt32(rawArgs[0] as RawAddress, __returnArray?.length ?: 0)",
            "PlatformAbi.writePointer(rawArgs[1] as RawAddress",
            "val __arg0 = NativeStringMarshaller.fromAbi(rawArgs[0] as RawAddress)",
            "val __result = value.receiveNamesForPrefix(__arg0)",
            "PlatformAbi.writeInt32(rawArgs[1] as RawAddress, __returnArray?.length ?: 0)",
            "PlatformAbi.writePointer(rawArgs[2] as RawAddress",
        )
        ccwFactories.assertExcludesAll(
            "Authored ReceiveArray parameter", "value.receiveNamesThenSuffix(", "value.receiveTwoNameArrays(",
        )
        assertTrue(
            ccwFactories.normalizedSource().contains(
                "WinRTGenericParameterProjection.fromAbi<M0>(rawArgs[0] as RawAddress)",
            ),
        )
        ccwFactories.assertContainsAll(
            "value.roundTripGeneric(__arg0)",
            "WinRTGenericParameterProjection.createReference(__result).use",
            "__returnReference?.acquireOwnedPointer()", "PlatformAbi.nullPointer",
            "val __arrayMarshaler = Marshaler.genericParameter<M0>()",
            "value.roundTripGenericArray(__arg0)",
            "val __returnArrayMarshaler = Marshaler.genericParameter<M0>()",
            "return value.addChanged(handler).value.also",
            "value.removeChanged(EventRegistrationToken(token))",
            "ExceptionHelpers.hResultFromException(error).value",
            "defaultInterfaceId = IWidget.Metadata.IID",
            "runtimeClassName = \"Sample.Foundation.Widget\"",
        )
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
                WinRTWindowsSdkContract(name = "Windows.Foundation.UniversalApiContract", version = "$uac.0.0.0"),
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
                namespaceOf("Microsoft.UI",
                    WinRTTypeDefinition("Microsoft.UI", "WindowId", WinRTTypeKind.Struct,
                        fields = listOf(WinRTFieldDefinition("Value", "UInt64")),
                    ),
                    WinRTTypeDefinition("Microsoft.UI", "DisplayId", WinRTTypeKind.Struct,
                        fields = listOf(WinRTFieldDefinition("Value", "UInt64")),
                    ),
                    WinRTTypeDefinition("Microsoft.UI", "IconId", WinRTTypeKind.Struct,
                        fields = listOf(WinRTFieldDefinition("Value", "UInt64")),
                    ),
                ),
                namespaceOf("WinRT.Interop",
                    WinRTTypeDefinition("WinRT.Interop", "IWindowNative", WinRTTypeKind.Interface,
                        iid = Guid("EECDBF0E-BAE9-4CB6-A68E-9598E1CB57BB"),
                    ),
                    WinRTTypeDefinition("WinRT.Interop", "IInitializeWithWindow", WinRTTypeKind.Interface,
                        iid = Guid("3E68D4BD-7135-4D10-8018-9FB6D9F33FA1"),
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
            WinRTTypeDefinition("Windows.Security.Credentials.UI", "UserConsentVerificationResult", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
            ),
            foundationInterface("IAsyncAction", "5A648006-843A-4DA9-865B-9D26E5DFAD7B"),
            foundationInterface("IAsyncOperation", "9FC2B0BB-E446-44E2-AA61-9CAB8F636AF2", 1),
        )
        return types
            .groupBy(WinRTTypeDefinition::namespace)
            .map { (namespace, namespaceTypes) -> WinRTNamespace(namespace, namespaceTypes) }
    }

    @Test
    fun buffer_extensions_follow_the_projection_owner_and_share_the_native_recipe() {
        val namespace = "Windows.Storage.Streams"
        val path = "windows/storage/streams/WinRTBufferExtensions.kt"
        val renderer = KotlinProjectionSupportRenderer()
        val names = setOf("$namespace.IBuffer", "$namespace.Buffer")
        assertTrue(renderer.renderProjectionExtensions(names - "$namespace.IBuffer").isEmpty())
        val limited = renderer.renderProjectionExtensions(names - "$namespace.Buffer").single()
        assertEquals(path, limited.relativePath)
        limited.contents.assertContainsAll(
            "fun IBuffer.toByteArray()", "fun IBuffer.copyTo(", "fun IBuffer.copyFrom(",
            "count: Int = length.toInt() - sourceOffset", "count: Int = source.size - sourceOffset",
            "length = count.toUInt()",
        )
        assertFalse("toWinRTBuffer" in limited.contents)
        val model = modelIn(namespace,
            WinRTTypeDefinition(namespace, "IBuffer", WinRTTypeKind.Interface,
                iid = Guid("905A0FE0-BC53-11DF-8C49-001E4FC686DA")),
            WinRTTypeDefinition(namespace, "Buffer", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "$namespace.IBuffer"),
        )
        val full = KotlinProjectionGenerator(emitSupportFiles = true).generate(model).single { it.relativePath == path }
        full.contents.assertContainsAll("fun ByteArray.toWinRTBuffer(", "Buffer(count.toUInt())",
            "buffer.copyFrom(this, offset, count)", "buffer.nativeObject.close()")
        assertTrue(isProjectionImplementationSourceHeader(full.contents.lines().take(32)))
        val root = temporary.newFolder().toPath()
        KotlinProjectionGenerator(emitSupportFiles = true, referenceProjection = true, supportOwnerIdentity = "buffers")
            .generateReferenceTo(model, root)
        assertEquals(full.contents, Files.readString(root.resolve(path)))
        assertFalse(Files.exists(root.resolve(NativeProjectionRecipe.BUSINESS_OVERLAYS_DIRECTORY).resolve(path)))
        val recipe = NativeProjectionRecipe.read(root.resolve("kotlin-winrt-native-recipe"))
        val output = temporary.newFolder().toPath()
        val usage = io.github.composefluent.winrt.compiler.ProjectionUsage(
            names, emptySet(), setOf("$namespace.IBuffer\tcapacity", "$namespace.IBuffer\tlength"),
            emptySet(), setOf("$namespace.Buffer"),
        )
        ProjectionImplementationPlan(listOf(recipe), listOf(usage)).generate(recipe, output)
        assertEquals(full.contents, Files.readString(output.resolve(path)))
        ProjectionImplementationPlan(listOf(recipe), emptyList()).generate(recipe, output)
        assertFalse(Files.exists(output.resolve(path)))
    }

    @Test
    fun stream_extensions_follow_interface_availability_and_independent_native_demand() {
        val ns = "Windows.Storage.Streams"
        val path = "windows/storage/streams/WinRTStreamExtensions.kt"
        val names = setOf("IBuffer", "Buffer", "IInputStream", "InputStreamOptions", "IOutputStream",
            "IRandomAccessStream", "InMemoryRandomAccessStream").mapTo(sortedSetOf()) { "$ns.$it" }
        val renderer = KotlinProjectionSupportRenderer()
        fun stream(types: Set<String>) = renderer.renderProjectionExtensions(types).singleOrNull { it.relativePath == path }
        assertEquals(null, stream(names - "$ns.Buffer"))
        assertEquals(null, stream(names - "$ns.IBuffer"))
        assertEquals(null, stream(names - "$ns.IOutputStream" - "$ns.InputStreamOptions"))
        val read = checkNotNull(stream(names - "$ns.IOutputStream"))
        assertFalse("writeBytes" in read.contents)
        assertFalse("toRandomAccessStream" in read.contents)
        assertFalse("readAllBytes" in checkNotNull(stream(names - "$ns.IInputStream")).contents)
        assertFalse("toRandomAccessStream" in checkNotNull(stream(names - "$ns.IRandomAccessStream")).contents)
        val full = checkNotNull(stream(names))
        assertTrue(isProjectionImplementationSourceHeader(full.contents.lines().take(32)))
        full.contents.assertContainsAll("fun IInputStream.readAllBytes(chunkSize: Int = 65536)",
            "InputStreamOptions.Partial", "fun IOutputStream.writeBytes(bytes: ByteArray, flush: Boolean = true)",
            "fun ByteArray.toRandomAccessStream()", "stream.seek(0uL)")
        assertFalse("IRandomAccessStream.readAllBytes" in full.contents)

        val model = modelIn(ns,
            WinRTTypeDefinition(ns, "IBuffer", WinRTTypeKind.Interface, iid = Guid("905A0FE0-BC53-11DF-8C49-001E4FC686DA")),
            WinRTTypeDefinition(ns, "Buffer", WinRTTypeKind.RuntimeClass, defaultInterfaceName = "$ns.IBuffer"),
            WinRTTypeDefinition(ns, "IInputStream", WinRTTypeKind.Interface, iid = Guid("905A0FE2-BC53-11DF-8C49-001E4FC686DA")),
            WinRTTypeDefinition(ns, "InputStreamOptions", WinRTTypeKind.Enum, enumUnderlyingType = WinRTIntegralType.UInt32),
        )
        val root = temporary.newFolder().toPath()
        KotlinProjectionGenerator(emitSupportFiles = true, referenceProjection = true, supportOwnerIdentity = "streams")
            .generateReferenceTo(model, root)
        assertEquals(read.contents, Files.readString(root.resolve(path)))
        assertFalse(Files.exists(root.resolve(NativeProjectionRecipe.BUSINESS_OVERLAYS_DIRECTORY).resolve(path)))
        val recipe = NativeProjectionRecipe.read(root.resolve("kotlin-winrt-native-recipe"))
        val output = temporary.newFolder().toPath()
        val usage = io.github.composefluent.winrt.compiler.ProjectionUsage(
            model.typesByQualifiedName.keys, emptySet(),
            setOf("$ns.IBuffer\tcapacity", "$ns.IBuffer\tlength", "$ns.IInputStream\treadAsync"),
            emptySet(), setOf("$ns.Buffer"),
        )
        val direct = usage.copy(instanceMembers = usage.instanceMembers + "$ns.IInputStream\textension:readAllBytes")
        ProjectionImplementationPlan(listOf(recipe), listOf(direct)).generate(recipe, output)
        assertEquals(read.contents, Files.readString(output.resolve(path)))
        ProjectionImplementationPlan(listOf(recipe), listOf(usage)).generate(recipe, output)
        assertFalse(Files.exists(output.resolve(path)))
    }

    @Test
    fun concrete_event_argument_overloads_are_separate_from_the_delegate_and_sliced_by_method() {
        val model = modelIn("Sample",
            WinRTTypeDefinition("Sample", "ChangedHandler", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555555"),
                methods = listOf(WinRTMethodDefinition("Invoke", "Unit", parameters = listOf(
                    WinRTParameterDefinition("sender", "Int"), WinRTParameterDefinition("args", "UInt"))))),
        )
        val root = temporary.newFolder().toPath()
        KotlinProjectionGenerator(emitSupportFiles = true, referenceProjection = true, supportOwnerIdentity = "events")
            .generateReferenceTo(model, root)
        val path = "sample/ChangedHandlerEventExtensions.kt"
        Files.readString(root.resolve(path)).assertContainsAll("subscribe(handler: ChangedHandler)", "Flow<UInt>", "awaitOnce(): UInt")
        val recipe = NativeProjectionRecipe.read(root.resolve("kotlin-winrt-native-recipe"))
        val output = temporary.newFolder().toPath()
        val usage = io.github.composefluent.winrt.compiler.ProjectionUsage(
            setOf("Sample.ChangedHandler"), emptySet(), setOf("Sample.ChangedHandler\textension:asFlow"),
            emptySet(), emptySet(),
        )
        ProjectionImplementationPlan(listOf(recipe), listOf(usage)).generate(recipe, output)
        val contents = Files.readString(output.resolve(path))
        assertTrue("Flow<UInt>" in contents)
        assertFalse("awaitOnce" in contents || "subscribe" in contents)
        ProjectionImplementationPlan(listOf(recipe), listOf(usage.copy(instanceMembers = emptySet()))).generate(recipe, output)
        assertFalse(Files.exists(output.resolve(path)))
    }

    @Test
    fun core_dispatcher_addition_requires_the_dispatcher_handler_and_priority() {
        val names = setOf("Windows.UI.Core.CoreDispatcher", "Windows.UI.Core.DispatchedHandler", "Windows.UI.Core.CoreDispatcherPriority")
        val renderer = KotlinProjectionSupportRenderer()
        for (absent in names) {
            assertTrue(renderer.renderProjectionExtensions(names - absent).isEmpty())
        }
        val file = renderer.renderProjectionExtensions(names).single()
        assertEquals("windows/ui/core/CoreDispatcherCoroutineDispatcher.kt", file.relativePath)
        file.contents.assertContainsAll("class CoreDispatcherCoroutineDispatcher(",
            "fun CoreDispatcher.asCoroutineDispatcher()", "dispatcher.runAsync(CoreDispatcherPriority.Normal,", "DispatchedHandler(")
    }

    private fun dispatcherQueueHandlerOnlyModel(): WinRTMetadataModel =
        modelIn("Microsoft.UI.Dispatching",
            WinRTTypeDefinition("Microsoft.UI.Dispatching", "DispatcherQueueHandler", WinRTTypeKind.Delegate,
                iid = Guid("2e0872a9-4e29-5f14-b688-fb96d5f9d5f8"),
                methods = listOf(WinRTMethodDefinition("Invoke", "Unit")),
            ),
        )

    private fun dispatcherQueueModel(includeHandler: Boolean): WinRTMetadataModel =
        modelOf(
            WinRTNamespace(
                name = "Microsoft.UI.Dispatching",
                types = buildList {
                    if (includeHandler) {
                        add(
                            WinRTTypeDefinition("Microsoft.UI.Dispatching", "DispatcherQueueHandler", WinRTTypeKind.Delegate,
                                iid = Guid("2e0872a9-4e29-5f14-b688-fb96d5f9d5f8"),
                                methods = listOf(WinRTMethodDefinition("Invoke", "Unit")),
                            ),
                        )
                    }
                    add(
                        WinRTTypeDefinition("Microsoft.UI.Dispatching", "IDispatcherQueue", WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555571"),
                            methods = listOf(
                                WinRTMethodDefinition("TryEnqueue", "Boolean",
                                    parameters = listOf(
                                        WinRTParameterDefinition("callback", "Microsoft.UI.Dispatching.DispatcherQueueHandler"),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    )
                    add(
                        WinRTTypeDefinition("Microsoft.UI.Dispatching", "DispatcherQueue", WinRTTypeKind.RuntimeClass,
                            iid = Guid("11111111-2222-3333-4444-555555555572"),
                            defaultInterfaceName = "Microsoft.UI.Dispatching.IDispatcherQueue",
                        ),
                    )
                },
            ),
        )
}

private fun String.assertInteropSlot(slot: Int) {
    val call = Regex("""WinRTModulePlatformAbiCall\.\w+\(\s*\w+,\s*$slot\s*,""")
    assertTrue("Expected interop slot $slot in\n$this", call.containsMatchIn(this))
}
