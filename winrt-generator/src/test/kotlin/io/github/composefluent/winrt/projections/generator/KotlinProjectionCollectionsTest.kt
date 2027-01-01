package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTEnumMemberDefinition
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataSource
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeLayout
import io.github.composefluent.winrt.metadata.WinRTTypeLayoutKind
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataLoader
import io.github.composefluent.winrt.metadata.filterProjectionSurface
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import io.github.composefluent.winrt.runtime.WinRTCollectionInterfaceIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile

class KotlinProjectionCollectionsTest {
    @Test
    fun mapped_collection_runtime_property_filter_keeps_row_id_only_unmapped_property() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555557"),
            properties = listOf(WinRTPropertyDefinition("Size", "Int", getterMethodRowId = 6)),
        )
        val model = modelIn("Sample.Foundation",
            contract,
            sampleInterface("INameVector", "11111111-2222-3333-4444-555555555558").copy(
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Windows.Foundation.Collections.IVector<String>",
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "NameVector", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IWidget",
                        isDefault = true,
                    ),
                    WinRTInterfaceImplementationDefinition(interfaceName = "Sample.Foundation.INameVector"),
                ),
                properties = contract.properties,
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("NameVector.kt")
            .contents

        contents.assertContainsAll("MutableList<String> {", "override val size: Int")
    }

    @Test
    fun generator_routes_mutable_vector_unit_calls_through_projection_intrinsic() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IFloatVector", "11111111-2222-3333-4444-555555555557").copy(
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Windows.Foundation.Collections.IVector<Float>",
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "FloatVector", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IFloatVector",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IFloatVector",
                        isDefault = true,
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("FloatVector.kt")
            .contents

        assertTrue(contents.contains("MutableList<Float> {"))
        assertTrue(
            contents,
            contents.contains("WinRTProjectionIntrinsic.callUnit(") ||
                contents.contains("WinRTListProjection.fromAbi"),
        )
        if (contents.contains("WinRTProjectionIntrinsic.callUnit(")) {
            contents.assertContainsAll(
                "\"UInt32,Float\"", "\"Float\"", "IVector.Metadata.SETAT_SLOT",
                "IVector.Metadata.INSERTAT_SLOT", "IVector.Metadata.APPEND_SLOT",
            )
            contents.assertExcludesAll(
                "return WinRTProjectionIntrinsic.callUnit(", "ComVtableInvoker.invokeGenericArgs",
            )
        } else {
            assertTrue(contents, contents.contains("WinRTCollectionInterfaceIds.vectorSignature(WinRTTypeSignature.float32())"))
        }
    }

    @Test
    fun generator_marks_struct_argument_unit_calls_at_the_call_points() {
        val model = modelIn("Sample.Foundation",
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
            WinRTTypeDefinition("Sample.Foundation", "Rect", WinRTTypeKind.Struct,
                fields = listOf(
                    WinRTFieldDefinition("X", "Float", rowId = 3, offset = 0, abiSize = 4, abiAlignment = 4, isBlittable = true),
                    WinRTFieldDefinition("Y", "Float", rowId = 4, offset = 4, abiSize = 4, abiAlignment = 4, isBlittable = true),
                    WinRTFieldDefinition("Width", "Float", rowId = 5, offset = 8, abiSize = 4, abiAlignment = 4, isBlittable = true),
                    WinRTFieldDefinition("Height", "Float", rowId = 6, offset = 12, abiSize = 4, abiAlignment = 4, isBlittable = true),
                ),
                layout = WinRTTypeLayout(WinRTTypeLayoutKind.Sequential, packingSize = 4, classSize = 16),
                isBlittable = true,
                abiSize = 16,
                abiAlignment = 4,
            ),
            sampleInterface("IEasingFunction", "11111111-2222-3333-4444-555555555558"),
            WinRTTypeDefinition("Sample.Foundation", "EasingFunction", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IEasingFunction",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IEasingFunction",
                        isDefault = true,
                    ),
                ),
            ),
            sampleInterface("IKeyFrameAnimation", "11111111-2222-3333-4444-555555555559").copy(
                methods = listOf(
                    WinRTMethodDefinition("InsertKeyFrame", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("progress", "Float"),
                            WinRTParameterDefinition("value", "Sample.Foundation.Point"),
                        ),
                        methodRowId = 10,
                    ),
                    WinRTMethodDefinition("InsertKeyFrame", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("progress", "Float"),
                            WinRTParameterDefinition("value", "Sample.Foundation.Point"),
                            WinRTParameterDefinition("easingFunction", "Sample.Foundation.EasingFunction"),
                        ),
                        methodRowId = 11,
                    ),
                    WinRTMethodDefinition("ClipTo", "Unit",
                        parameters = listOf(WinRTParameterDefinition("bounds", "Sample.Foundation.Rect")),
                        methodRowId = 12,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("IKeyFrameAnimation.kt").contents
        val pointContents = filesByName.getValue("Point.kt").contents
        val rectContents = filesByName.getValue("Rect.kt").contents

        assertEquals(3, contents.projectionCallSiteCount())
        assertTrue(contents, contents.normalizedSource().contains("val __winrtCallSiteArgument3: Point = value"))
        assertTrue(contents, contents.normalizedSource().contains("val __winrtCallSiteArgument2: Rect = bounds"))
        assertTrue(contents, contents.normalizedSource().contains("val __winrtCallSiteArgument4: EasingFunction? = easingFunction"))
        pointContents.assertContainsAll("kind = WinRTProjectionAbiTypeKind.STRUCT", "size = 8")
        rectContents.assertContainsAll("kind = WinRTProjectionAbiTypeKind.STRUCT", "size = 16")
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        contents.assertExcludesAll(
            "Point.Metadata", "Rect.Metadata", "winRTProjectionMarshaler(", "easingFunction as IWinRTObject",
            "WinRTProjectionIntrinsic.callUnit(", "PlatformAbi.allocateBytes",
            "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun generator_marks_projected_object_struct_argument_call_at_the_call_point() {
        val model = modelIn("Sample.Foundation",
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
            sampleInterface("IBrush", "11111111-2222-3333-4444-555555555560"),
            WinRTTypeDefinition("Sample.Foundation", "Brush", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IBrush",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IBrush",
                        isDefault = true,
                    ),
                ),
            ),
            sampleInterface("IBrushFactory", "11111111-2222-3333-4444-555555555561").copy(
                methods = listOf(
                    WinRTMethodDefinition("CreateBrush", "Sample.Foundation.Brush",
                        parameters = listOf(
                            WinRTParameterDefinition("offset", "Float"),
                            WinRTParameterDefinition("origin", "Sample.Foundation.Point"),
                        ),
                        methodRowId = 12,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("IBrushFactory.kt").contents
        val pointContents = filesByName.getValue("Point.kt").contents
        val normalizedContents = contents.normalizedSource()

        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteArgument2: Float = offset"))
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteArgument3: Point = origin"))
        normalizedContents.assertCallSiteResult("Brush?")
        pointContents.assertContainsAll("kind = WinRTProjectionAbiTypeKind.STRUCT", "size = 8")
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        contents.assertExcludesAll(
            "PlatformAbi.allocateBytes", "ComVtableInvoker.invokeGenericArgs",
            "WinRTProjectionIntrinsic.callProjectedRuntimeClass(",
        )
    }

    @Test
    fun generator_routes_struct_result_descriptor_calls_through_projection_intrinsic() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "Rect", WinRTTypeKind.Struct,
                fields = listOf(
                    WinRTFieldDefinition("X", "Float"),
                    WinRTFieldDefinition("Y", "Float"),
                    WinRTFieldDefinition("Width", "Float"),
                    WinRTFieldDefinition("Height", "Float"),
                ),
            ),
            sampleInterface("ITextBox", "11111111-2222-3333-4444-555555555576").copy(
                methods = listOf(
                    WinRTMethodDefinition("GetRectFromCharacterIndex", "Sample.Foundation.Rect",
                        parameters = listOf(
                            WinRTParameterDefinition("charIndex", "Int"),
                            WinRTParameterDefinition("trailingEdge", "Boolean"),
                        ),
                        methodRowId = 20,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("ITextBox.kt").contents
        val rectContents = filesByName.getValue("Rect.kt").contents

        assertTrue(contents.contains("private class NativeProjection("))
        assertEquals(1, contents.projectionCallSiteCount())
        contents.assertCallSiteResult("Rect")
        assertTrue(rectContents, rectContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        contents.assertExcludesAll("WinRTProjectionIntrinsic.callStruct(", "Rect.Metadata")
        assertTrue(contents, contents.normalizedSource().contains("val __winrtCallSiteArgument2: Int = charIndex"))
        assertTrue(contents, contents.normalizedSource().contains("val __winrtCallSiteArgument3: Boolean = trailingEdge"))
        contents.assertExcludesAll("PlatformAbi.allocateBytes", "ComVtableInvoker.invokeGenericArgs")
    }

    @Test
    fun generator_marks_single_use_multi_projected_object_unit_call_at_the_call_point() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IPath", "11111111-2222-3333-4444-555555555562"),
            WinRTTypeDefinition("Sample.Foundation", "Path", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IPath",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IPath",
                        isDefault = true,
                    ),
                ),
            ),
            sampleInterface("IEasingFunction", "11111111-2222-3333-4444-555555555563"),
            WinRTTypeDefinition("Sample.Foundation", "EasingFunction", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IEasingFunction",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IEasingFunction",
                        isDefault = true,
                    ),
                ),
            ),
            sampleInterface("IPathKeyFrameAnimation", "11111111-2222-3333-4444-555555555564").copy(
                methods = listOf(
                    WinRTMethodDefinition("InsertKeyFrame", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("progress", "Float"),
                            WinRTParameterDefinition("path", "Sample.Foundation.Path"),
                            WinRTParameterDefinition("easingFunction", "Sample.Foundation.EasingFunction"),
                        ),
                        methodRowId = 13,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("IPathKeyFrameAnimation.kt").contents
        val normalizedContents = contents.normalizedSource()

        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteArgument3: Path? = path"))
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteArgument4: EasingFunction? = easingFunction"))
        normalizedContents.assertCallSiteResult("Unit")
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        contents.assertExcludesAll(
            "winRTProjectionMarshaler(", "path as IWinRTObject", "easingFunction as IWinRTObject",
            "WinRTProjectionIntrinsic.callUnit(", "WinRTModulePlatformAbiCall.",
            "ComVtableInvoker.invokeGenericArgs",
            "WinRTProjectionIntrinsic.callProjectedInterface(",
        )
    }

    @Test
    fun generator_uses_vector_interface_cache_for_observable_vector_runtime_collection_surface() {
        val model = modelOf(
            namespaceOf("Windows.Foundation.Collections",
                collectionInterface("IIterable", "11111111-1111-1111-1111-111111111111", 1),
                collectionInterface("IVector", "22222222-2222-2222-2222-222222222222", 1).copy(
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IIterable<T0>",
                        ),
                    ),
                ),
                WinRTTypeDefinition("Windows.Foundation.Collections", "VectorChangedEventHandler", WinRTTypeKind.Delegate,
                    iid = Guid("44444444-4444-4444-4444-444444444444"),
                    genericParameterCount = 1,
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "Unit",
                            parameters = listOf(
                                WinRTParameterDefinition("sender", "Windows.Foundation.Collections.IObservableVector<T0>"),
                                WinRTParameterDefinition("event", "System.Object"),
                            ),
                        ),
                    ),
                ),
                collectionInterface("IObservableVector", "33333333-3333-3333-3333-333333333333", 1).copy(
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IVector<T0>",
                        ),
                    ),
                    events = listOf(
                        eventWithAccessors("VectorChanged", "Windows.Foundation.Collections.VectorChangedEventHandler<T0>", 6, 7),
                    ),
                ),
            ),
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "ObjectItems", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Windows.Foundation.Collections.IObservableVector`1<System.Object>",
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IObservableVector`1<System.Object>",
                            isDefault = true,
                        ),
                    ),
                    events = listOf(
                        eventWithAccessors("VectorChanged", "Windows.Foundation.Collections.VectorChangedEventHandler<System.Object>", 6, 7),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("ObjectItems.kt")
            .contents

        contents.assertContainsAll(
            "private val _iVector: IUnknownReference",
            "WinRTListProjection.fromAbi(_iVector.acquireOwnedPointer().asRawAddress()",
            "override val vectorChanged: WinRTEvent<VectorChangedEventHandler<Any?>>",
            "override fun addVectorChanged(handler: VectorChangedEventHandler<Any?>?): EventRegistrationToken",
            "override fun removeVectorChanged(token: EventRegistrationToken)",
            "const val VECTORCHANGED_ADD_SLOT: Int =",
        )
        contents.assertExcludesAll(
            "WinRTListProjection.fromAbi(_defaultInterface.acquireOwnedPointer().asRawAddress()",
            "VECTORCHANGED_ADD_SLOT_OWNER_CACHE",
            "Metadata.acquireInterface(_inner, IObservableVector.Metadata.IID)",
        )
    }

    @Test
    fun generator_binds_winui_bindable_observable_vector_event_on_narrow_runtime_surface() {
        val model = modelOf(
            namespaceOf("Microsoft.UI.Xaml.Interop",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableIterable", WinRTTypeKind.Interface,
                    iid = Guid("11111111-1111-1111-1111-111111111111"),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableVector", WinRTTypeKind.Interface,
                    iid = Guid("22222222-2222-2222-2222-222222222222"),
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Microsoft.UI.Xaml.Interop.IBindableIterable",
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "BindableVectorChangedEventHandler", WinRTTypeKind.Delegate,
                    iid = Guid("33333333-3333-3333-3333-333333333333"),
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "Unit",
                            parameters = listOf(
                                WinRTParameterDefinition("vector", "Microsoft.UI.Xaml.Interop.IBindableObservableVector"),
                                WinRTParameterDefinition("event", "System.Object"),
                            ),
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableObservableVector", WinRTTypeKind.Interface,
                    iid = Guid("44444444-4444-4444-4444-444444444444"),
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Microsoft.UI.Xaml.Interop.IBindableVector",
                        ),
                    ),
                    events = listOf(
                        eventWithAccessors("VectorChanged", "Microsoft.UI.Xaml.Interop.BindableVectorChangedEventHandler", 6, 7),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Xaml.Controls",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Controls", "ItemCollection", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.Interop.IBindableObservableVector",
                    implementedInterfaces = listOf(
                        io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                            interfaceName = "Microsoft.UI.Xaml.Interop.IBindableObservableVector",
                            isDefault = true,
                        ),
                    ),
                    events = listOf(
                        WinRTEventDefinition(
                            name = "VectorChanged",
                            delegateTypeName = "Microsoft.UI.Xaml.Interop.BindableVectorChangedEventHandler",
                            addMethodName = "add_VectorChanged",
                            removeMethodName = "remove_VectorChanged",
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("ItemCollection.kt")
            .contents

        contents.assertContainsAll(
            "WinRTBindableVectorProjection.fromAbi(_inner)",
            "override val vectorChanged: WinRTEvent<BindableVectorChangedEventHandler>",
            "override fun addVectorChanged(handler: BindableVectorChangedEventHandler?): EventRegistrationToken",
            "const val VECTORCHANGED_ADD_SLOT: Int =",
        )
        contents.assertExcludesAll("VECTORCHANGED_ADD_SLOT_OWNER_CACHE")
    }

    @Test
    fun generator_binds_external_observable_vector_event_slot_from_dependency_projection_surface() {
        val model = modelOf(
            namespaceOf("Windows.Foundation.Collections",
                WinRTTypeDefinition("Windows.Foundation.Collections", "VectorChangedEventHandler", WinRTTypeKind.Delegate,
                    iid = Guid("44444444-4444-4444-4444-444444444444"),
                    genericParameterCount = 1,
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "Unit",
                            parameters = listOf(
                                WinRTParameterDefinition("sender", "Windows.Foundation.Collections.IObservableVector<T0>"),
                                WinRTParameterDefinition("event", "System.Object"),
                            ),
                        ),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Xaml.Controls",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Controls", "ItemCollection", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Windows.Foundation.Collections.IObservableVector<System.Object>",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.Collections.IObservableVector<System.Object>",
                            isDefault = true,
                        ),
                    ),
                    events = listOf(
                        WinRTEventDefinition(
                            name = "VectorChanged",
                            delegateTypeName = "Windows.Foundation.Collections.VectorChangedEventHandler<System.Object>",
                            addMethodName = "add_VectorChanged",
                            removeMethodName = "remove_VectorChanged",
                        ),
                    ),
                ),
            ),
        )

        val plan = KotlinProjectionPlanner().plan(model)
            .first { it.type.qualifiedName == "Microsoft.UI.Xaml.Controls.ItemCollection" }
        val binding = plan.instanceMemberBindings.firstOrNull { it.bindingName == "VECTORCHANGED_ADD_SLOT" }

        assertNotNull(binding)
        assertEquals(
            "Windows.Foundation.Collections.IObservableVector<System.Object>",
            binding!!.ownerInterfaceQualifiedName,
        )
        assertEquals("Windows.Foundation.Collections.IObservableVector", binding.slotInterfaceQualifiedName)
        assertEquals(null, binding.slot)
    }

    @Test
    fun generator_binds_windows_app_sdk_item_collection_vector_changed_from_filtered_winmd() {
        val packages = System.getenv("NUGET_PACKAGES")?.takeIf(String::isNotBlank)?.let { Path.of(it) }
            ?: Path.of(System.getProperty("user.home"), ".nuget", "packages")
        val winmd = packages.resolve("microsoft.windowsappsdk.winui/2.1.0/metadata/Microsoft.UI.Xaml.winmd")
        assumeTrue("Windows App SDK 2.1.0 WinMD not available at $winmd", Files.isRegularFile(winmd))

        val model = WinRTMetadataLoader.loadSources(
            listOf(WinRTMetadataSource.windowsSdk(version = "10.0.26100.0"), WinRTMetadataSource.path(winmd)),
        ).filterProjectionSurface(
            types = setOf(
                "Windows.Foundation.Collections.IObservableVector",
                "Windows.Foundation.Collections.IVector",
                "Windows.Foundation.Collections.VectorChangedEventHandler",
                "Microsoft.UI.Xaml.Controls.ItemCollection",
            ),
        )
        val itemCollection = model.namespaces
            .flatMap(WinRTNamespace::types)
            .first { it.qualifiedName == "Microsoft.UI.Xaml.Controls.ItemCollection" }
        val plan = KotlinProjectionPlanner().plan(model)
            .first { it.type.qualifiedName == itemCollection.qualifiedName }

        assertTrue(
            "ItemCollection interfaces=${itemCollection.defaultInterfaceName}|${itemCollection.implementedInterfaces.map { it.interfaceName }} events=${itemCollection.events.map { "${it.name}:${it.delegateTypeName}:add=${it.addMethodName}/${it.addMethodRowId}:remove=${it.removeMethodName}/${it.removeMethodRowId}:valid=${it.hasValidAccessors}" }} bindings=${plan.instanceMemberBindings.map { it.bindingName to it.ownerInterfaceQualifiedName }}",
            plan.instanceMemberBindings.any { it.bindingName == "VECTORCHANGED_ADD_SLOT" },
        )
    }

    @Test
    fun generator_projects_mapped_vector_method_and_property_returns() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IVectorProvider", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555558"),
            methods = listOf(WinRTMethodDefinition("items", "Windows.Foundation.Collections.IVector<String>")),
            properties = listOf(
                WinRTPropertyDefinition("MutableItems", "Windows.Foundation.Collections.IVector<String>",
                    getterMethodName = "get_MutableItems",
                ),
            ),
        )
        val model = modelIn("Sample.Foundation",
            contract,
            WinRTTypeDefinition("Sample.Foundation", "VectorProvider", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IVectorProvider",
                methods = contract.methods,
                properties = contract.properties,
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IVectorProvider",
                        isDefault = true,
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator().generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = files.getValue("VectorProvider.kt").contents
        val support = files.combinedContents()

        contents.assertContainsAll("fun items(): MutableList<String>?", "val mutableItems: MutableList<String>",
            "WINRT_E_NULL_ABI_RETURN")
        assertFalse(contents, contents.contains("val mutableItems: MutableList<String>?"))
        assertTrue(contents, contents.memberBody("override fun items").contains("_defaultInterface"))
        assertTrue(contents, contents.memberBody("override val mutableItems").contains("_defaultInterface"))
        support.assertContainsAll("WinRTListProjection.fromAbi(", "WinRTReferenceValueAdapters.string")
        assertFalse(contents, contents.contains("return object : AbstractMutableList"))

    }

    @Test
    fun generator_projects_mutable_map_runtime_surface() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("INameMap", "11111111-2222-3333-4444-555555555559").copy(
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Windows.Foundation.Collections.IMap<String, Int>",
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

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("INameMap.kt")
            .contents

        assertTrue(contents, contents.contains("MutableMap<String, Int>"))
        assertTrue(
            contents,
            contents.contains("override fun put(key: String, value: Int): Int?") ||
                contents.contains("override fun put(key: String, `value`: Int): Int?"),
        )
        assertTrue(contents, contents.contains("override fun remove(key: String): Int?"))
        assertTrue(
            contents,
            contents.contains("AbstractMutableMap<String, Int>()") ||
                contents.contains("WinRTDictionaryProjection.fromAbi"),
        )
        contents.assertContainsAll("Iterable<Map.Entry<String, Int>>", "WinRTDictionaryProjection.count(")
        val iid = WinRTCollectionInterfaceIds.map(WinRTTypeSignature.string(), WinRTTypeSignature.int32())
        assertTrue(contents, contents.contains("Guid(\"$iid\")"))
        if (!contents.contains("WinRTDictionaryProjection.fromAbi")) {
            contents.assertContainsAll(
                "IMap.Metadata.HASKEY_SLOT", "IMap.Metadata.LOOKUP_SLOT", "IMap.Metadata.INSERT_SLOT",
                "IMap.Metadata.REMOVE_SLOT", "IMap.Metadata.CLEAR_SLOT", "IIterable.Metadata.FIRST_SLOT",
                "IKeyValuePair.Metadata.KEY_GETTER_SLOT",
            )
        }
    }

    @Test
    fun generator_projects_mapped_map_method_and_property_returns() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IMapProvider", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555560"),
            methods = listOf(WinRTMethodDefinition("items", "Windows.Foundation.Collections.IMap<String, Int>")),
            properties = listOf(
                WinRTPropertyDefinition("MutableItems", "Windows.Foundation.Collections.IMap<String, Int>",
                    getterMethodName = "get_MutableItems",
                ),
            ),
        )
        val model = modelIn("Sample.Foundation",
            contract,
            WinRTTypeDefinition("Sample.Foundation", "MapProvider", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IMapProvider",
                methods = contract.methods,
                properties = contract.properties,
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IMapProvider",
                        isDefault = true,
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator().generate(model)
        val filesByName = generated.associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName
            .getValue("IMapProvider.kt")
            .contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        contents.assertContainsAll(
            "fun items(): MutableMap<String, Int>", "val mutableItems: MutableMap<String, Int>",
        )
        assertEquals(2, contents.projectionCallSiteCount())
        assertTrue(contents, contents.normalizedSource().contains("returnAbiType = \"Windows.Foundation.Collections.IMap<String,Int>\""))
        contents.assertCallSiteResult("MutableMap<String, Int>?")
        supportContents.assertContainsAll(
            "WinRTDictionaryProjection.fromAbi", "role = WinRTProjectionAbiCodecRole.FROM_ABI",
        )
        contents.assertExcludesAll(
            "return object : AbstractMutableMap<String, Int>(), MutableMap<String, Int>, IWinRTObject",
            "IMap.Metadata.HASKEY_SLOT", "IMap.Metadata.LOOKUP_SLOT", "IMap.Metadata.INSERT_SLOT",
            "IMap.Metadata.REMOVE_SLOT", "IMap.Metadata.CLEAR_SLOT",
        )
    }

    @Test
    fun generator_projects_mapped_collection_method_and_property_returns() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "ICollectionProvider", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555554"),
            methods = listOf(
                WinRTMethodDefinition("names", "Windows.Foundation.Collections.IIterable<String>"),
                WinRTMethodDefinition("readOnlyNames", "Windows.Foundation.Collections.IVectorView<String>"),
            ),
            properties = listOf(
                WinRTPropertyDefinition("NameMap", "Windows.Foundation.Collections.IMapView<String, Int>",
                    getterMethodName = "get_NameMap",
                ),
            ),
        )
        val model = modelIn("Sample.Foundation",
            contract,
            WinRTTypeDefinition("Sample.Foundation", "CollectionProvider", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.ICollectionProvider",
                methods = contract.methods,
                properties = contract.properties,
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.ICollectionProvider",
                        isDefault = true,
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator().generate(model)
        val filesByName = generated.associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName
            .getValue("ICollectionProvider.kt")
            .contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        contents.assertContainsAll(
            "fun names(): Iterable<String>", "fun readOnlyNames(): List<String>",
            "val nameMap: Map<String, Int>",
        )
        assertEquals(3, contents.projectionCallSiteCount())
        assertTrue(contents, contents.normalizedSource().contains("returnAbiType = \"Windows.Foundation.Collections.IIterable<String>\""))
        assertTrue(supportContents, supportContents.contains("WinRTIterableProjection.fromAbi"))
        assertFalse(contents, contents.contains("return object : Iterable<String>, IWinRTObject"))
        assertTrue(supportContents, supportContents.contains("WinRTReadOnlyListProjection.fromAbi"))
        assertFalse(contents, contents.contains("return object : AbstractList<String>(), List<String>, IWinRTObject"))
        supportContents.assertContainsAll(
            "WinRTReadOnlyDictionaryProjection.fromAbi",
            "WinRTReferenceValueAdapters.valueType(Int::class",
            "\"Int\", WinRTTypeSignature.int32())",
        )
        contents.assertExcludesAll(
            "return object : AbstractMap<String, Int>(), Map<String, Int>, IWinRTObject",
            "IIterable.Metadata.FIRST_SLOT", "IVectorView.Metadata.GETAT_SLOT",
            "IMapView.Metadata.LOOKUP_SLOT", "IKeyValuePair.Metadata.KEY_GETTER_SLOT",
        )
    }

    @Test
    fun generator_projects_nested_mapped_collection_return_element_binding() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "INestedCollectionProvider", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555556"),
            methods = listOf(
                WinRTMethodDefinition("items", "Windows.Foundation.Collections.IVectorView<Windows.Foundation.Collections.IMapView<String, Int>>"),
            ),
        )
        val model = modelIn("Sample.Foundation",
            contract,
            WinRTTypeDefinition("Sample.Foundation", "NestedCollectionProvider", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.INestedCollectionProvider",
                methods = contract.methods,
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.INestedCollectionProvider",
                        isDefault = true,
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator().generate(model)
        val filesByName = generated.associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName
            .getValue("INestedCollectionProvider.kt")
            .contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(contents, contents.contains("fun items(): List<Map<String, Int>?>?"))
        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(
            contents,
            contents.normalizedSource().contains(
                "returnAbiType = \"Windows.Foundation.Collections.IVectorView<Windows.Foundation.Collections.IMapView<String,Int>>\"",
            ),
        )
        supportContents.assertContainsAll(
            "WinRTReadOnlyListProjection.fromAbi",
            "WinRTReadOnlyDictionaryProjection.referenceAdapter",
        )
        contents.assertExcludesAll("IVectorView.Metadata.GETAT_SLOT", "IMapView.Metadata.LOOKUP_SLOT")
    }

    @Test
    fun generator_projects_interface_mapped_collection_return_element_binding() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidgetProvider", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555556"),
            methods = listOf(
                WinRTMethodDefinition("widgets", "Windows.Foundation.Collections.IVectorView<Sample.Foundation.IWidget>"),
            ),
        )
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            contract,
            WinRTTypeDefinition("Sample.Foundation", "WidgetProvider", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidgetProvider",
                methods = contract.methods,
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IWidgetProvider",
                        isDefault = true,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("IWidgetProvider.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(contents, contents.contains("fun widgets(): List<IWidget?>?"))
        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(
            contents,
            contents.normalizedSource().contains(
                "returnAbiType = \"Windows.Foundation.Collections.IVectorView<Sample.Foundation.IWidget>\"",
            ),
        )
        assertFalse(contents, contents.contains("WinRTReadOnlyListProjection.fromAbi"))
        supportContents.assertContainsAll(
            "WinRTReadOnlyListProjection.fromAbi", "IWidget.Metadata.wrap",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI",
        )
    }

    @Test
    fun generator_uses_runtime_dictionary_projection_for_projected_value_map_returns() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidgetMapProvider", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555556"),
            methods = listOf(
                WinRTMethodDefinition("widgets", "Windows.Foundation.Collections.IMap<String, Sample.Foundation.Widget>"),
            ),
            properties = listOf(
                WinRTPropertyDefinition("WidgetMap", "Windows.Foundation.Collections.IMapView<String, Sample.Foundation.Widget>",
                    getterMethodName = "get_WidgetMap",
                ),
            ),
        )
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            sampleWidget(),
            contract,
            WinRTTypeDefinition("Sample.Foundation", "WidgetMapProvider", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidgetMapProvider",
                methods = contract.methods,
                properties = contract.properties,
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetMapProvider", isDefault = true),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator().generate(model)
        val filesByName = generated.associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName
            .getValue("IWidgetMapProvider.kt")
            .contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        contents.assertContainsAll(
            "fun widgets(): MutableMap<String, Widget?>?", "val widgetMap: Map<String, Widget?>",
        )
        for (name in listOf("IWidgetMapProvider.kt", "WidgetMapProvider.kt")) {
            val source = filesByName.getValue(name).contents
            assertFalse(source, source.contains("val widgetMap: Map<String, Widget?>?"))
            source.assertContainsAll("val widgetMap: Map<String, Widget?>", "WINRT_E_NULL_ABI_RETURN")
        }
        assertEquals(2, contents.projectionCallSiteCount())
        supportContents.assertContainsAll(
            "WinRTDictionaryProjection.fromAbi", "WinRTReadOnlyDictionaryProjection.fromAbi",
            "Widget.Metadata.wrap",
        )
        val module = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
            .filter { it.relativePath.substringAfterLast('/').startsWith("WinRTModulePlatformAbiCall") }
            .joinToString("\n") { it.contents }
        assertTrue(module, module.contains("WinRTClosedCollectionReader<"))
        assertEquals(1, Regex("WinRTDictionaryProjection\\.ownedReader").findAll(module).count())
        assertEquals(1, Regex("WinRTReadOnlyDictionaryProjection\\.ownedReader").findAll(module).count())
        contents.assertExcludesAll(
            "return object : AbstractMutableMap<String, Widget?>?(), MutableMap<String, Widget?>?, IWinRTObject",
            "return object : AbstractMap<String, Widget?>?(), Map<String, Widget?>?, IWinRTObject",
        )
    }

    @Test
    fun generator_rejects_invalid_collection_owner_bindings_before_rendering() {
        data class Case(val name: String, val iid: String, val binding: String, val diagnostic: String)
        listOf(
            Case("IHandles", "11111111-2222-3333-4444-555555555557",
                "Windows.Foundation.Collections.IVector<Sample.Foundation.NativeHandle>",
                "Generator mutable collection parity does not yet support IVector owner element Unsupported(Sample.Foundation.NativeHandle) on Sample.Foundation.IHandles.",
            ),
            Case("IHandleMap", "11111111-2222-3333-4444-555555555558",
                "Windows.Foundation.Collections.IMap<Sample.Foundation.NativeHandle, Int>",
                "Generator mutable collection parity does not yet support IMap owner key Unsupported(Sample.Foundation.NativeHandle) on Sample.Foundation.IHandleMap.",
            ),
            Case("IHandles", "11111111-2222-3333-4444-555555555561",
                "Windows.Foundation.Collections.IVector",
                "Generator mutable collection parity requires IVector owner binding on Sample.Foundation.IHandles to carry 1 type argument before projection rendering; found 0.",
            ),
        ).forEach { case ->
            val owner = sampleInterface(case.name, case.iid).copy(
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition(case.binding)),
            )
            assertProjectionRejected(modelIn("Sample.Foundation", owner), case.diagnostic)
        }
    }

    @Test
    fun generator_rejects_mapped_map_view_return_without_value_type_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IMapProvider", "11111111-2222-3333-4444-555555555562").copy(
                properties = listOf(
                    WinRTPropertyDefinition("Items", "Windows.Foundation.Collections.IMapView<String>",
                        getterMethodName = "get_Items",
                        getterMethodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IMapProvider ABI binding ITEMS_GETTER_SLOT return collection Windows.Foundation.Collections.IMapView to carry 2 type argument(s) before projection rendering; found 1.",
        )
    }

    @Test
    fun generator_rejects_mapped_key_value_pair_return_without_value_type_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IEntryProvider", "11111111-2222-3333-4444-555555555563").copy(
                methods = listOf(
                    WinRTMethodDefinition("getEntry", "Windows.Foundation.Collections.IKeyValuePair<String>",
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IEntryProvider ABI binding GETENTRY_SLOT return key-value pair Windows.Foundation.Collections.IKeyValuePair to carry 2 type argument(s) before projection rendering; found 1.",
        )
    }

    @Test
    fun generator_rejects_mapped_key_value_pair_return_without_renderable_value_signature_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555569"),
                methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
            ),
            sampleInterface("IEntryProvider", "11111111-2222-3333-4444-55555555556a").copy(
                methods = listOf(
                    WinRTMethodDefinition("getEntry", "Windows.Foundation.Collections.IKeyValuePair<String, Sample.Foundation.WidgetHandler>",
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IEntryProvider ABI binding GETENTRY_SLOT return key-value pair Windows.Foundation.Collections.IKeyValuePair value Sample.Foundation.WidgetHandler to have a renderable WinRT type signature before projection rendering.",
        )
    }

    @Test
    fun generator_rejects_reference_return_without_value_type_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-2222-3333-4444-555555555564").copy(
                methods = listOf(WinRTMethodDefinition("getValue", "Windows.Foundation.IReference", methodRowId = 6)),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IWidget ABI binding GETVALUE_SLOT return reference Windows.Foundation.IReference to carry 1 type argument before projection rendering; found 0.",
        )
    }

    @Test
    fun generator_rejects_reference_return_without_renderable_element_signature_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555567"),
                methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
            ),
            sampleWidgetInterface("11111111-2222-3333-4444-555555555568").copy(
                methods = listOf(
                    WinRTMethodDefinition("getValue", "Windows.Foundation.IReference<Sample.Foundation.WidgetHandler>",
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IWidget ABI binding GETVALUE_SLOT return reference Windows.Foundation.IReference element Sample.Foundation.WidgetHandler to have a renderable WinRT type signature before projection rendering.",
        )
    }

    @Test
    fun generator_rejects_async_operation_without_result_type_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-2222-3333-4444-555555555559").copy(
                methods = listOf(
                    WinRTMethodDefinition("fetchAsync", "Windows.Foundation.IAsyncOperation",
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IWidget ABI binding FETCHASYNC_SLOT return async Windows.Foundation.IAsyncOperation to carry 1 type argument(s) before projection rendering; found 0.",
        )
    }

    @Test
    fun generator_rejects_async_operation_with_progress_without_progress_type_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-2222-3333-4444-555555555560").copy(
                methods = listOf(
                    WinRTMethodDefinition("fetchAsync", "Windows.Foundation.IAsyncOperationWithProgress<String>",
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IWidget ABI binding FETCHASYNC_SLOT return async Windows.Foundation.IAsyncOperationWithProgress to carry 2 type argument(s) before projection rendering; found 1.",
        )
    }

    @Test
    fun generator_rejects_async_operation_without_renderable_result_signature_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555561"),
                methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
            ),
            sampleWidgetInterface("11111111-2222-3333-4444-555555555562").copy(
                methods = listOf(
                    WinRTMethodDefinition("fetchAsync", "Windows.Foundation.IAsyncOperation<Sample.Foundation.WidgetHandler>",
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IWidget ABI binding FETCHASYNC_SLOT return async Windows.Foundation.IAsyncOperation result Sample.Foundation.WidgetHandler to have a renderable WinRT type signature before projection rendering.",
        )
    }

    @Test
    fun generator_rejects_collection_parameter_without_supported_reference_adapter_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555565"),
                methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
            ),
            sampleWidgetInterface("11111111-2222-3333-4444-555555555566").copy(
                methods = listOf(
                    WinRTMethodDefinition("setHandlers", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("handlers", "Windows.Foundation.Collections.IIterable<Sample.Foundation.WidgetHandler>"),
                        ),
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IWidget ABI binding SETHANDLERS_SLOT parameter handlers collection Windows.Foundation.Collections.IIterable element Sample.Foundation.WidgetHandler to have a supported collection reference adapter before projection rendering.",
        )
    }

    @Test
    fun generator_marshals_projected_interface_collection_parameters_at_an_inline_call_site() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidgetSink", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555556"),
            methods = listOf(
                WinRTMethodDefinition("setWidgets", "Unit",
                    parameters = listOf(
                        WinRTParameterDefinition("widgets", "Windows.Foundation.Collections.IIterable<Sample.Foundation.IWidget>"),
                    ),
                ),
            ),
        )
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            contract,
            WinRTTypeDefinition("Sample.Foundation", "WidgetSink", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidgetSink",
                methods = contract.methods,
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IWidgetSink",
                        isDefault = true,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName
            .getValue("IWidgetSink.kt")
            .contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(contents, contents.contains("fun setWidgets(widgets: Iterable<IWidget?>?)"))
        assertEquals(1, Regex("WinRTModulePlatformAbiCall\\.callSite_").findAll(contents).count())
        assertTrue(supportContents, supportContents.normalizedSource().contains("arg0: Iterable<IWidget?>?"))
        assertFalse(contents, contents.contains("WinRTIterableProjection.createMarshaler"))
        supportContents.assertContainsAll(
            "WinRTIterableProjection.createMarshaler",
            "WinRTReferenceValueAdapters.generatedInterface(",
            "role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER",
        )
        contents.assertContainsAll("WinRTModulePlatformAbiCall.callSite_")
        contents.assertExcludesAll("WinRTProjectionIntrinsic.callUnit(")
        assertEquals(1, supportContents.projectionCallSiteCount())
        assertFalse(contents, contents.contains("ComVtableInvoker.invokeArgs"))
    }

    @Test
    fun generator_uses_runtime_class_collection_adapter_for_concrete_rcw_recovery() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidgetSink", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555556"),
            methods = listOf(
                WinRTMethodDefinition("setWidgets", "Unit",
                    parameters = listOf(
                        WinRTParameterDefinition("widgets", "Windows.Foundation.Collections.IIterable<Sample.Foundation.Widget>"),
                    ),
                ),
            ),
        )
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            contract,
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IWidget",
                        isDefault = true,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetSink", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidgetSink",
                methods = contract.methods,
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IWidgetSink",
                        isDefault = true,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }

        val runtimeClassContents = filesByName
            .getValue("WidgetSink.kt")
            .contents
        val interfaceContents = filesByName
            .getValue("IWidgetSink.kt")
            .contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(runtimeClassContents, runtimeClassContents.contains("fun setWidgets(widgets: Iterable<Widget?>?)"))
        assertEquals(1, interfaceContents.projectionCallSiteCount())
        assertFalse(interfaceContents, interfaceContents.contains("WinRTReferenceValueAdapters.generatedRuntimeClass("))
        supportContents.assertContainsAll(
            "WinRTReferenceValueAdapters.generatedRuntimeClass(",
            "Widget::class", "Widget.Metadata.TYPE_HANDLE", "Widget.Metadata.wrap(it)",
        )
        supportContents.assertExcludesAll("Widget::class, \"Sample.Foundation.Widget\"")
    }

    @Test
    fun generator_marshals_string_collection_parameters_with_runtime_value_adapter() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IStringSink", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555557"),
            methods = listOf(
                WinRTMethodDefinition("setNames", "Unit",
                    parameters = listOf(
                        WinRTParameterDefinition("names", "Windows.Foundation.Collections.IIterable<String>"),
                    ),
                ),
            ),
        )
        val model = modelIn("Sample.Foundation",
            contract,
            WinRTTypeDefinition("Sample.Foundation", "StringSink", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IStringSink",
                methods = contract.methods,
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IStringSink", isDefault = true),
                ),
            ),
        )

        val files = KotlinProjectionGenerator().generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = files.getValue("StringSink.kt").contents
        val support = files.combinedContents()

        assertTrue(contents, contents.memberBody("override fun setNames").contains("_defaultInterface"))
        support.assertContainsAll("WinRTIterableProjection.createMarshaler(", "WinRTReferenceValueAdapters.string")
    }

    @Test
    fun generator_marshals_map_return_with_vector_view_value_adapter() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "TextSegment", WinRTTypeKind.Struct,
                layout = WinRTTypeLayout(kind = WinRTTypeLayoutKind.Sequential, classSize = 8),
                fields = listOf(
                    WinRTFieldDefinition("StartPosition", "UInt"),
                    WinRTFieldDefinition("Length", "UInt"),
                ),
            ),
            sampleInterface("IQueryResult", "11111111-2222-3333-4444-555555555558").copy(
                methods = listOf(
                    WinRTMethodDefinition("getMatchingPropertiesWithRanges", "Windows.Foundation.Collections.IMap<String, Windows.Foundation.Collections.IVectorView<Sample.Foundation.TextSegment>>",
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator().generate(model)
        val filesByName = generated.associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName
            .getValue("IQueryResult.kt")
            .contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(contents, contents.contains("fun getMatchingPropertiesWithRanges(): MutableMap<String, List<TextSegment>?>?"))
        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(
            contents,
            contents.normalizedSource().contains(
                "returnAbiType = \"Windows.Foundation.Collections.IMap<String,Windows.Foundation.Collections.IVectorView<Sample.Foundation.TextSegment>>\"",
            ),
        )
        supportContents.assertContainsAll(
            "WinRTReadOnlyListProjection.referenceAdapter(",
            "WinRTReferenceValueAdapters.valueType(TextSegment::class",
            "WinRTDictionaryProjection.fromAbi", "MutableMap<String, List<TextSegment>?>?",
            "WinRTReferenceValueAdapters.string",
        )
    }

    @Test
    fun generator_marshals_iterable_return_with_iterable_value_adapter() {
        val model = modelIn("Microsoft.UI.Xaml",
            WinRTTypeDefinition("Microsoft.UI.Xaml", "IUIElement", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555567"),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "UIElement", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Microsoft.UI.Xaml.IUIElement",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IUIElement", isDefault = true),
                ),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "IUIElementOverrides", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555568"),
                methods = listOf(
                    WinRTMethodDefinition("findSubElementsForTouchTargeting", "Windows.Foundation.Collections.IIterable<Windows.Foundation.Collections.IIterable<Microsoft.UI.Xaml.UIElement>>",
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("IUIElementOverrides.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(contents, contents.contains("fun findSubElementsForTouchTargeting(): Iterable<Iterable<UIElement?>?>?"))
        assertEquals(1, contents.projectionCallSiteCount())
        assertFalse(contents, contents.contains("WinRTIterableProjection.fromAbi"))
        supportContents.assertContainsAll(
            "WinRTIterableProjection.fromAbi", "WinRTIterableProjection.referenceAdapter",
            "WinRTReferenceValueAdapters.nullableReference(",
            "WinRTReferenceValueAdapters.generatedRuntimeClass(UIElement::class",
        )
    }

    @Test
    fun generator_marshals_vector_view_return_with_enum_value_adapter() {
        val model = modelIn("Windows.System",
            WinRTTypeDefinition("Windows.System", "UserWatcherUpdateKind", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
                enumMembers = listOf(
                    WinRTEnumMemberDefinition("Properties", 0u),
                    WinRTEnumMemberDefinition("Picture", 1u),
                ),
            ),
            WinRTTypeDefinition("Windows.System", "IUserChangedEventArgs2", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555559"),
                properties = listOf(
                    WinRTPropertyDefinition("ChangedPropertyKinds", "Windows.Foundation.Collections.IVectorView<Windows.System.UserWatcherUpdateKind>",
                        getterMethodName = "get_ChangedPropertyKinds",
                        getterMethodRowId = 6,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("IUserChangedEventArgs2.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(contents, contents.contains("val changedPropertyKinds: List<UserWatcherUpdateKind>"))
        assertEquals(1, contents.projectionCallSiteCount())
        assertFalse(contents, contents.contains("WinRTReadOnlyListProjection.fromAbi"))
        supportContents.assertContainsAll(
            "WinRTReadOnlyListProjection.fromAbi", "WinRTReferenceValueAdapters.valueType(",
            "UserWatcherUpdateKind::class",
            "WinRTTypeSignature.enum(\"Windows.System.UserWatcherUpdateKind\"",
            "WinRTTypeSignature.int32())",
        )
    }

    @Test
    fun generator_marshals_winui_bindable_collection_parameters_and_returns() {
        val contract = WinRTTypeDefinition("Sample.UI", "IBindableHost", WinRTTypeKind.Interface,
            iid = Guid("87654321-2222-3333-4444-555555555551"),
            methods = listOf(
                WinRTMethodDefinition("snapshot", "Windows.UI.Xaml.Interop.IBindableVectorView"),
                WinRTMethodDefinition("setItems", "Unit",
                    parameters = listOf(WinRTParameterDefinition("items", "Microsoft.UI.Xaml.Interop.IBindableVector")),
                ),
            ),
        )
        val model = modelIn("Sample.UI",
            contract,
            WinRTTypeDefinition("Sample.UI", "BindableHost", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.UI.IBindableHost",
                methods = contract.methods,
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.UI.IBindableHost",
                        isDefault = true,
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator().generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = files.getValue("BindableHost.kt").contents
        val support = files.combinedContents()

        contents.assertContainsAll("fun snapshot(): List<Any?>", "fun setItems(items: MutableList<Any?>?)")
        assertTrue(contents, contents.memberBody("override fun setItems").contains("_defaultInterface"))
        assertTrue(contents, contents.memberBody("override fun snapshot").contains("_defaultInterface"))
        support.assertContainsAll(
            "WinRTBindableVectorViewProjection.fromAbi",
            "WinRTBindableVectorProjection.createMarshaler(",
        )
    }

    @Test
    fun generator_projects_required_notify_data_error_info_helper_surface() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "EventHandler", WinRTTypeKind.Delegate,
                    iid = Guid("9de1c535-6ae1-11e0-84e1-18a905bcc53f"),
                    genericParameterCount = 1,
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "Void",
                            parameters = listOf(
                                WinRTParameterDefinition("sender", "Object"),
                                WinRTParameterDefinition("args", "T0"),
                            ),
                            methodRowId = 6,
                        ),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Xaml.Data",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Data", "DataErrorsChangedEventArgs", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.Data.IDataErrorsChangedEventArgs",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Data.IDataErrorsChangedEventArgs", isDefault = true),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Data", "IDataErrorsChangedEventArgs", WinRTTypeKind.Interface,
                    iid = Guid("d026dd64-5f26-5f15-a86a-0dec8a431796"),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Data", "INotifyDataErrorInfo", WinRTTypeKind.Interface,
                    iid = Guid("0ee6c2cc-273e-567d-bc0a-1dd87ee51eba"),
                    events = listOf(
                        eventWithAccessors("ErrorsChanged", "Windows.Foundation.EventHandler<Microsoft.UI.Xaml.Data.DataErrorsChangedEventArgs>", 6, 7),
                    ),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("IValidatedObject", "11111111-2222-3333-4444-555555555563").copy(
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Data.INotifyDataErrorInfo"),
                    ),
                ),
                sampleRuntimeClass("ValidatedObject"),
                WinRTTypeDefinition("Sample.Foundation", "DirectValidatedObject", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.Data.INotifyDataErrorInfo",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Data.INotifyDataErrorInfo", isDefault = true),
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = files.getValue("ValidatedObject.kt").contents

        contents.assertContainsAll(
            "INotifyDataErrorInfo {",
            "INotifyDataErrorInfoProjection.fromAbi(nativeObject)",
            "override val hasErrors: Boolean",
            "override fun getErrors(propertyName: String?): Iterable<Any?>?",
            "override fun addErrorsChanged(handler: DataErrorsChangedEventHandler)",
            "override fun removeErrorsChanged(handler: DataErrorsChangedEventHandler)",
        )
        contents.assertExcludesAll("INotifyDataErrorInfo.Metadata.IID")

        val directContents = files.getValue("DirectValidatedObject.kt").contents
        directContents.assertContainsAll("INotifyDataErrorInfo {", "override val hasErrors: Boolean")
        directContents.assertExcludesAll("INotifyDataErrorInfo.Metadata.IID")

        val eventHelpers = files.values
            .filter { file -> file.relativePath.contains("/WinRTEventProjectionHelper_") || file.relativePath.contains("/_EventSource_") }
            .joinToString("\n") { file -> file.contents }
        // The helper stores the closed EventHandler IID, not the argument's default IID.
        eventHelpers.assertContainsAll(
            "Guid(\"ABA7F52E-2991-5BCD-BCB8-24145B8F2649\")",
            "abiType = \"Microsoft.UI.Xaml.Data.DataErrorsChangedEventArgs\"",
        )
        eventHelpers.assertExcludesAll("WinRTDataErrorsChangedEventArgs.Metadata")
    }

    @Test
    fun generator_projects_required_notify_property_changed_helper_surface() {
        val model = modelOf(
            namespaceOf("Microsoft.UI.Xaml.Data",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Data", "INotifyPropertyChanged", WinRTTypeKind.Interface,
                    iid = Guid("90b17601-b065-586e-83d9-9adc3a695284"),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("INotifyWidget", "11111111-2222-3333-4444-555555555564").copy(
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Data.INotifyPropertyChanged"),
                    ),
                ),
                sampleRuntimeClass("NotifyWidget"),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("NotifyWidget.kt")
            .contents

        contents.assertContainsAll(
            "INotifyPropertyChanged {",
            "INotifyPropertyChangedProjection.fromAbi(nativeObject)",
            "override fun addPropertyChanged(handler: PropertyChangedEventHandler)",
            "override fun removePropertyChanged(handler: PropertyChangedEventHandler)",
        )
        contents.assertExcludesAll("INotifyPropertyChanged.Metadata.IID")
    }

    @Test
    fun generator_projects_required_closable_helper_surface() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                foundationInterface("IClosable", "30d5a829-7fa4-4026-83bb-d75bae4ea99e").copy(
                    methods = listOf(
                        WinRTMethodDefinition(name = "Close", returnTypeName = "System.Void", methodRowId = 6),
                    ),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("IClosableOwner", "11111111-2222-3333-4444-555555555564").copy(
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Windows.Foundation.IClosable"),
                    ),
                ),
                sampleRuntimeClass("ClosableOwner"),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("ClosableOwner.kt")
            .contents

        contents.assertContainsAll(
            "AutoCloseable {", "override fun close()", "WinRTClosableObject(nativeObject).close()",
        )
        contents.assertExcludesAll(
            "IClosable.Metadata.IID", "private val _iClosable", "import windows.foundation.IClosable",
        )
    }

    @Test
    fun generator_maps_projected_closable_interface_close_to_kotlin_close() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                foundationInterface("IClosable", "30d5a829-7fa4-4026-83bb-d75bae4ea99e").copy(
                    methods = listOf(WinRTMethodDefinition(name = "Close", returnTypeName = "Unit", methodRowId = 6)),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("IOutputStream", "11111111-2222-3333-4444-555555555565").copy(
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Windows.Foundation.IClosable"),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("IOutputStream.kt").contents

        contents.assertContainsAll(
            "public interface IOutputStream : AutoCloseable",
            "private class NativeProjection(",
            "fun wrap(instance: IUnknownReference): IOutputStream = NativeProjection(instance)",
        )
        contents.assertExcludesAll("override fun Close()", "AutoCloseable.Metadata")
    }

    @Test
    fun generator_marks_default_interface_cache_open_and_override_across_runtime_class_hierarchy() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IBaseWidget", "11111111-2222-3333-4444-555555555566"),
            sampleInterface("IDerivedWidget", "11111111-2222-3333-4444-555555555567"),
            WinRTTypeDefinition("Sample.Foundation", "BaseWidget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IBaseWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IBaseWidget", isDefault = true),
                ),
                isSealedType = false,
            ),
            WinRTTypeDefinition("Sample.Foundation", "RootWidget", WinRTTypeKind.RuntimeClass,
                baseTypeName = "Object",
                defaultInterfaceName = "Sample.Foundation.IBaseWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IBaseWidget", isDefault = true),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "DerivedWidget", WinRTTypeKind.RuntimeClass,
                baseTypeName = "Sample.Foundation.BaseWidget",
                defaultInterfaceName = "Sample.Foundation.IDerivedWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IDerivedWidget", isDefault = true),
                ),
            ),
        )

        val files = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }

        assertTrue(files.getValue("BaseWidget.kt").contents.contains("private val _defaultInterface"))
        assertTrue(files.getValue("DerivedWidget.kt").contents.contains("private val _defaultInterface"))
        assertFalse(files.getValue("RootWidget.kt").contents.contains(": Object("))
    }

    @Test
    fun generator_projects_required_bindable_vector_helper_surface() {
        val model = modelOf(
            namespaceOf("Microsoft.UI.Xaml.Interop",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableIterable", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555571"),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableVector", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555572"),
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Interop.IBindableIterable"),
                    ),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("IBindableOwner", "11111111-2222-3333-4444-555555555573").copy(
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Interop.IBindableVector"),
                    ),
                ),
                sampleRuntimeClass("BindableOwner"),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("BindableOwner.kt")
            .contents

        contents.assertContainsAll(
            "MutableList<Any?> {",
            "override fun `set`(index: Int, element: Any?): Any?",
            "override fun add(index: Int, element: Any?)", "WinRTBindableVectorProjection",
        )
        contents.assertExcludesAll("Iterable<Any?>,")
    }

    @Test
    fun generator_projects_required_iterator_helper_surface() {
        val model = modelOf(
            namespaceOf("Windows.Foundation.Collections",
                collectionInterface("IIterator", "11111111-2222-3333-4444-555555555581", 1).copy(
                    methods = listOf(
                        WinRTMethodDefinition(name = "MoveNext", returnTypeName = "Boolean", methodRowId = 8),
                    ),
                    properties = listOf(
                        WinRTPropertyDefinition("Current", "T0",
                            getterMethodName = "get_Current",
                            getterMethodRowId = 6,
                        ),
                        WinRTPropertyDefinition("HasCurrent", "Boolean",
                            getterMethodName = "get_HasCurrent",
                            getterMethodRowId = 7,
                        ),
                    ),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("IStringIteratorOwner", "11111111-2222-3333-4444-555555555582").copy(
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IIterator<String>"),
                    ),
                ),
                sampleRuntimeClass("StringIteratorOwner"),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("StringIteratorOwner.kt")
            .contents

        contents.assertContainsAll(
            "Iterator<String> {", "throw NoSuchElementException()", "override fun hasNext(): Boolean",
            "override fun next(): String", "IIterator.Metadata.CURRENT_GETTER_SLOT",
            "IIterator.Metadata.HASCURRENT_GETTER_SLOT", "IIterator.Metadata.MOVENEXT_SLOT",
            "Metadata.acquireInterface(", "ParameterizedInterfaceId.createFromSignature(",
            "WinRTCollectionInterfaceIds.iteratorSignature(WinRTTypeSignature.string())",
        )
        contents.assertExcludesAll(
            "import java.util.NoSuchElementException",
            "Metadata.acquireInterface(_inner, IIterator.Metadata.IID)",
            "override val current: String", "override val hasCurrent: Boolean", "override fun MoveNext",
        )
    }

    @Test
    fun generator_resolves_required_iterator_projected_runtime_class_elements() {
        val model = modelOf(
            namespaceOf("Windows.Foundation.Collections",
                collectionInterface("IKeyValuePair", "11111111-2222-3333-4444-555555555583", 2).copy(
                    properties = listOf(
                        WinRTPropertyDefinition("Key", "T0",
                            getterMethodName = "get_Key",
                            getterMethodRowId = 6,
                        ),
                        WinRTPropertyDefinition("Value", "T1",
                            getterMethodName = "get_Value",
                            getterMethodRowId = 7,
                        ),
                    ),
                ),
                collectionInterface("IIterator", "11111111-2222-3333-4444-555555555584", 1).copy(
                    methods = listOf(
                        WinRTMethodDefinition(name = "MoveNext", returnTypeName = "Boolean", methodRowId = 8),
                    ),
                    properties = listOf(
                        WinRTPropertyDefinition("Current", "T0",
                            getterMethodName = "get_Current",
                            getterMethodRowId = 6,
                        ),
                        WinRTPropertyDefinition("HasCurrent", "Boolean",
                            getterMethodName = "get_HasCurrent",
                            getterMethodRowId = 7,
                        ),
                    ),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("INamedResource", "11111111-2222-3333-4444-555555555585"),
                sampleRuntimeClass("NamedResource"),
                sampleInterface("IResourceIteratorOwner", "11111111-2222-3333-4444-555555555586").copy(
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition(
                            "Windows.Foundation.Collections.IIterator<Windows.Foundation.Collections.IKeyValuePair<String, Sample.Foundation.NamedResource>>",
                        ),
                    ),
                ),
                sampleRuntimeClass("ResourceIteratorOwner"),
            ),
        )

        val generated = KotlinProjectionGenerator().generate(model)
        val filesByName = generated.associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName
            .getValue("ResourceIteratorOwner.kt")
            .contents
        val generatedContents = filesByName.combinedContents()

        assertTrue(contents, contents.contains("Iterator<Map.Entry<String, NamedResource?>> {"))
        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(
            contents,
            contents.normalizedSource().contains(
                "returnAbiType = \"Windows.Foundation.Collections.IKeyValuePair<String,Sample.Foundation.NamedResource>\"",
            ),
        )
        generatedContents.assertContainsAll(
            "internal object WinRTClosedProjection_IKeyValuePair_",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI", "NamedResource.Metadata.wrap",
        )
        assertFalse(contents, contents.contains("Unsupported"))
    }

    @Test
    fun generator_substitutes_required_interface_generic_closure_members() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IBox", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555561"),
                genericParameterCount = 1,
                methods = listOf(WinRTMethodDefinition(name = "current", returnTypeName = "T0", methodRowId = 6)),
                properties = listOf(
                    WinRTPropertyDefinition("BoxValue", "T0",
                        getterMethodName = "get_BoxValue",
                        getterMethodRowId = 7,
                    ),
                ),
            ),
            sampleInterface("IStringBox", "11111111-2222-3333-4444-555555555562").copy(
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IBox<String>",
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "StringBox", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IStringBox",
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IStringBox",
                        isDefault = true,
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("StringBox.kt")
            .contents

        contents.assertContainsAll(
            "override fun current(): String", "override val boxValue: String",
            "Metadata.acquireInterface(nativeObject,",
        )
        val iid = ParameterizedInterfaceId.createFromSignature(
            WinRTTypeSignature.parameterizedInterface(Guid("11111111-2222-3333-4444-555555555561"), WinRTTypeSignature.string()),
        )
        contents.assertContainsAll("Guid(\"$iid\")", "_iBox")
        contents.assertExcludesAll("Metadata.acquireInterface(_inner, IBox.Metadata.IID)", "T0")
    }

    @Test
    fun planner_rejects_interface_surface_without_iid() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
                methods = listOf(WinRTMethodDefinition(name = "ping", returnTypeName = "Unit")),
            ),
        )

        val error = runCatching { KotlinProjectionPlanner().plan(model) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(error!!.message.orEmpty().contains("requires interface Sample.Foundation.IWidget to carry metadata IID"))
    }

    @Test
    fun generator_rejects_static_runtime_surface_without_static_interface_metadata() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                methods = listOf(
                    WinRTMethodDefinition("create", "Widget",
                        parameters = listOf(WinRTParameterDefinition("name", "String")),
                        isStatic = true,
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(error!!.message.orEmpty().contains("requires runtime class Sample.Foundation.Widget to carry static interface metadata"))
    }

    @Test
    fun generator_rejects_static_runtime_surface_without_static_interface_iid() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IWidgetStatics", WinRTTypeKind.Interface),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty()
                .contains("requires runtime class Sample.Foundation.Widget static interface Sample.Foundation.IWidgetStatics to carry metadata IID before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_static_runtime_surface_without_static_interface_definition() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty()
                .contains("requires runtime class Sample.Foundation.Widget static interface Sample.Foundation.IWidgetStatics to be present in the metadata model"),
        )
    }

    @Test
    fun generator_emits_factory_convenience_constructor_for_runtime_class_with_default_and_factory_activatable_metadata() {
        val model = modelIn("Sample.Xaml",
            WinRTTypeDefinition("Sample.Xaml", "DependencyProperty", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Xaml.IDependencyProperty",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Xaml.IDependencyProperty", isDefault = true),
                ),
            ),
            WinRTTypeDefinition("Sample.Xaml", "IDependencyProperty", WinRTTypeKind.Interface,
                iid = Guid("33333333-2222-3333-4444-555555555555"),
            ),
            WinRTTypeDefinition("Sample.Xaml", "ISetterFactory", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555555"),
                methods = listOf(
                    WinRTMethodDefinition("CreateInstance", "Sample.Xaml.Setter",
                        parameters = listOf(
                            WinRTParameterDefinition("property", "Sample.Xaml.DependencyProperty"),
                            WinRTParameterDefinition("value", "System.Object"),
                        ),
                        methodRowId = 6,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Xaml", "ISetter", WinRTTypeKind.Interface,
                iid = Guid("22222222-2222-3333-4444-555555555555"),
            ),
            WinRTTypeDefinition("Sample.Xaml", "Setter", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Xaml.ISetter",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Xaml.ISetter", isDefault = true),
                ),
                activation = WinRTActivationShape(
                    isActivatable = true,
                    activatableFactoryInterfaceName = "Sample.Xaml.ISetterFactory",
                ),
            ),
        )

        val setterContents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Setter.kt")
            .contents

        setterContents.assertContainsAll(
            "public constructor() :",
            "this(Metadata.__winrtActivate(), kotlin.Unit)",
            "_activationFactoryCache ?: _activationFactoryMake()",
        )
        assertTrue(
            setterContents,
            setterContents.contains(
                "_activationFactory.activateDefaultInstance(Metadata.DEFAULT_INTERFACE_IID)",
            ),
        )
        setterContents.assertExcludesAll(
            "ActivationFactoryReference by lazy",
            "ActivationFactory.activateInstance(Metadata.TYPE_NAME)",
        )
        assertTrue(
            setterContents,
            setterContents.contains(
                "public constructor(`property`: DependencyProperty?, `value`: Any?) :",
            ),
        )
        setterContents.assertContainsAll(
            "this(Metadata.__winrtFactory_createInstance(property, value), kotlin.Unit)",
            "_factoryInterfaceCache ?: _factoryInterfaceMake()",
            "internal fun __winrtFactory_createInstance(`property`: DependencyProperty?, `value`: Any?):",
            "IInspectableReference",
        )
    }

    @Test
    fun generator_rejects_activatable_runtime_surface_without_factory_interface_definition() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                activation = WinRTActivationShape(
                    isActivatable = true,
                    activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty()
                .contains("requires runtime class Sample.Foundation.Widget activatable factory interface Sample.Foundation.IWidgetFactory to be present in the metadata model"),
        )
    }

    @Test
    fun generator_rejects_activatable_runtime_surface_without_factory_interface_iid() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IWidgetFactory", WinRTTypeKind.Interface),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                activation = WinRTActivationShape(
                    isActivatable = true,
                    activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty()
                .contains("requires runtime class Sample.Foundation.Widget activatable factory interface Sample.Foundation.IWidgetFactory to carry metadata IID before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_activatable_factory_create_interface_unsupported_parameter_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(
                    isActivatable = true,
                    activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                ),
            ),
            sampleInterface("IWidgetFactory", "11111111-2222-3333-4444-555555555563").copy(
                methods = listOf(
                    WinRTMethodDefinition("CreateInstance", "Sample.Foundation.Widget",
                        parameters = listOf(WinRTParameterDefinition("handle", "Sample.Foundation.NativeHandle")),
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidgetFactory ABI binding CREATEINSTANCE_SLOT parameter handle to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)",
        )
    }

    @Test
    fun generator_rejects_instance_runtime_surface_without_default_interface_definition() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                methods = listOf(WinRTMethodDefinition(name = "getTitle", returnTypeName = "String")),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty()
                .contains("requires runtime class Sample.Foundation.Widget default interface Sample.Foundation.IWidget to be present in the metadata model"),
        )
    }

    @Test
    fun generator_rejects_instance_runtime_surface_without_default_interface_iid() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                methods = listOf(WinRTMethodDefinition(name = "getTitle", returnTypeName = "String")),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        val message = error!!.message.orEmpty()
        assertTrue(
            message,
            message.contains("requires runtime class Sample.Foundation.Widget default interface Sample.Foundation.IWidget to carry metadata IID before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_runtime_surface_without_implemented_interface_definition() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetExtra"),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty()
                .contains("requires runtime class Sample.Foundation.Widget implemented interface Sample.Foundation.IWidgetExtra to be present in the metadata model"),
        )
    }

    @Test
    fun generator_omits_explicitly_excluded_runtime_implemented_interface() {
        val model = modelIn("Sample.Xaml",
            WinRTTypeDefinition("Sample.Xaml", "IXamlRoot", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555555"),
            ),
            WinRTTypeDefinition("Sample.Xaml", "IXamlRoot3", WinRTTypeKind.Interface,
                iid = Guid("22222222-2222-3333-4444-555555555555"),
            ),
            WinRTTypeDefinition("Sample.Xaml", "XamlRoot", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Xaml.IXamlRoot",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Xaml.IXamlRoot", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.Xaml.IXamlRoot3"),
                ),
            ),
        )

        val files = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(
                sources = emptyList(),
                exclude = setOf("Sample.Xaml.IXamlRoot3"),
                excludedTypes = setOf("Sample.Xaml.IXamlRoot3"),
            ),
        ).generate(model)

        val xamlRootContents = files
            .first { file -> file.relativePath.endsWith("sample/xaml/XamlRoot.kt") }
            .contents
        assertFalse(xamlRootContents, xamlRootContents.contains("IXamlRoot3"))
    }

    @Test
    fun generator_omits_member_that_references_explicitly_excluded_type() {
        val contract = WinRTTypeDefinition("Sample.Xaml", "IXamlRoot", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            methods = listOf(
                WinRTMethodDefinition("GetCoordinateConverter", "Sample.Content.ContentCoordinateConverter",
                    methodRowId = 6,
                ),
            ),
        )
        val model = modelOf(
            namespaceOf("Sample.Xaml",
                contract,
                WinRTTypeDefinition("Sample.Xaml", "XamlRoot", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Xaml.IXamlRoot",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Sample.Xaml.IXamlRoot", isDefault = true),
                    ),
                    methods = contract.methods,
                ),
            ),
            namespaceOf("Sample.Content",
                WinRTTypeDefinition("Sample.Content", "ContentCoordinateConverter", WinRTTypeKind.RuntimeClass),
            ),
        )

        val files = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(
                sources = emptyList(),
                exclude = setOf("Sample.Content.ContentCoordinateConverter"),
                excludedTypes = setOf("Sample.Content.ContentCoordinateConverter"),
            ),
        ).generate(model)

        val xamlRootContents = files
            .first { file -> file.relativePath.endsWith("sample/xaml/XamlRoot.kt") }
            .contents
        assertFalse(xamlRootContents, xamlRootContents.contains("CoordinateConverter"))
    }

    @Test
    fun generator_rejects_runtime_surface_without_implemented_interface_iid() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            WinRTTypeDefinition("Sample.Foundation", "IWidgetExtra", WinRTTypeKind.Interface),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetExtra"),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty()
                .contains("requires runtime class Sample.Foundation.Widget implemented interface Sample.Foundation.IWidgetExtra to carry metadata IID before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_runtime_surface_without_required_interface_definition() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetRequired"),
                ),
            ),
            sampleWidget(),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidget required interface Sample.Foundation.IWidgetRequired to be present in the metadata model",
        )
    }
}
