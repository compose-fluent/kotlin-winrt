package io.github.composefluent.winrt.projections.generator


import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTEnumMemberDefinition
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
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
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555557"),
            properties = listOf(
                WinRTPropertyDefinition(
                    name = "Size",
                    typeName = "Int",
                    getterMethodRowId = 6,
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
                            name = "INameVector",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555558"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IVector<String>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "NameVector",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IWidget",
                                    isDefault = true,
                                ),
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.INameVector",
                                ),
                            ),
                            properties = contract.properties,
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
        assertTrue(contents, contents.contains("override val size: Int"))
    }

    @Test
    fun generator_routes_mutable_vector_unit_calls_through_projection_intrinsic() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IFloatVector",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555557"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IVector<Float>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "FloatVector",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IFloatVector",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IFloatVector",
                                    isDefault = true,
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
            .getValue("FloatVector.kt")
            .contents

        assertTrue(contents.contains("MutableList<Float> {"))
        assertTrue(
            contents,
            contents.contains("WinRTProjectionIntrinsic.callUnit(") ||
                contents.contains("WinRTListProjection.fromAbi"),
        )
        if (contents.contains("WinRTProjectionIntrinsic.callUnit(")) {
            assertTrue(contents.contains("\"UInt32,Float\""))
            assertTrue(contents.contains("\"Float\""))
            assertTrue(contents.contains("IVector.Metadata.SETAT_SLOT"))
            assertTrue(contents.contains("IVector.Metadata.INSERTAT_SLOT"))
            assertTrue(contents.contains("IVector.Metadata.APPEND_SLOT"))
            assertFalse(contents.contains("return WinRTProjectionIntrinsic.callUnit("))
            assertFalse(contents.contains("ComVtableInvoker.invokeGenericArgs"))
        } else {
            assertTrue(contents, contents.contains("WinRTCollectionInterfaceIds.vectorSignature(WinRTTypeSignature.float32())"))
        }
    }

    @Test
    fun generator_marks_struct_argument_unit_calls_at_the_call_points() {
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
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Rect",
                            kind = WinRTTypeKind.Struct,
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
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IEasingFunction",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555558"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "EasingFunction",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IEasingFunction",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IEasingFunction",
                                    isDefault = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IKeyFrameAnimation",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555559"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "InsertKeyFrame",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("progress", "Float"),
                                        WinRTParameterDefinition("value", "Sample.Foundation.Point"),
                                    ),
                                    methodRowId = 10,
                                ),
                                WinRTMethodDefinition(
                                    name = "InsertKeyFrame",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("progress", "Float"),
                                        WinRTParameterDefinition("value", "Sample.Foundation.Point"),
                                        WinRTParameterDefinition("easingFunction", "Sample.Foundation.EasingFunction"),
                                    ),
                                    methodRowId = 11,
                                ),
                                WinRTMethodDefinition(
                                    name = "ClipTo",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("bounds", "Sample.Foundation.Rect"),
                                    ),
                                    methodRowId = 12,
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
        val contents = filesByName.getValue("IKeyFrameAnimation.kt").contents
        val pointContents = filesByName.getValue("Point.kt").contents
        val rectContents = filesByName.getValue("Rect.kt").contents

        assertEquals(3, contents.projectionCallSiteCount())
        assertTrue(contents, contents.normalizedSource().contains("val __winrtCallSiteArgument3: Point = value"))
        assertTrue(contents, contents.normalizedSource().contains("val __winrtCallSiteArgument2: Rect = bounds"))
        assertTrue(contents, contents.normalizedSource().contains("val __winrtCallSiteArgument4: EasingFunction? = easingFunction"))
        assertTrue(pointContents, pointContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertTrue(pointContents, pointContents.contains("size = 8"))
        assertTrue(rectContents, rectContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertTrue(rectContents, rectContents.contains("size = 16"))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(contents.contains("Point.Metadata"))
        assertFalse(contents.contains("Rect.Metadata"))
        assertFalse(contents.contains("winRTProjectionMarshaler("))
        assertFalse(contents.contains("easingFunction as IWinRTObject"))
        assertFalse(contents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(contents.contains("PlatformAbi.allocateBytes"))
        assertFalse(contents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_marks_projected_object_struct_argument_call_at_the_call_point() {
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
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IBrush",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555560"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Brush",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IBrush",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IBrush",
                                    isDefault = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IBrushFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555561"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateBrush",
                                    returnTypeName = "Sample.Foundation.Brush",
                                    parameters = listOf(
                                        WinRTParameterDefinition("offset", "Float"),
                                        WinRTParameterDefinition("origin", "Sample.Foundation.Point"),
                                    ),
                                    methodRowId = 12,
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
        val contents = filesByName.getValue("IBrushFactory.kt").contents
        val pointContents = filesByName.getValue("Point.kt").contents
        val normalizedContents = contents.normalizedSource()

        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteArgument2: Float = offset"))
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteArgument3: Point = origin"))
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteResult: Brush? = winRTProjectionCallSiteArguments("))
        assertTrue(pointContents, pointContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertTrue(pointContents, pointContents.contains("size = 8"))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(contents.contains("PlatformAbi.allocateBytes"))
        assertFalse(contents.contains("ComVtableInvoker.invokeGenericArgs"))
        assertFalse(contents.contains("WinRTProjectionIntrinsic.callProjectedRuntimeClass("))
    }

    @Test
    fun generator_routes_struct_result_descriptor_calls_through_projection_intrinsic() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Rect",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("X", "Float"),
                                WinRTFieldDefinition("Y", "Float"),
                                WinRTFieldDefinition("Width", "Float"),
                                WinRTFieldDefinition("Height", "Float"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ITextBox",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555576"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetRectFromCharacterIndex",
                                    returnTypeName = "Sample.Foundation.Rect",
                                    parameters = listOf(
                                        WinRTParameterDefinition("charIndex", "Int"),
                                        WinRTParameterDefinition("trailingEdge", "Boolean"),
                                    ),
                                    methodRowId = 20,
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
        val contents = filesByName.getValue("ITextBox.kt").contents
        val rectContents = filesByName.getValue("Rect.kt").contents

        assertTrue(contents.contains("private class NativeProjection("))
        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(contents, contents.normalizedSource().contains("val __winrtCallSiteResult: Rect = winRTProjectionCallSiteArguments("))
        assertTrue(rectContents, rectContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(contents.contains("WinRTProjectionIntrinsic.callStruct("))
        assertFalse(contents.contains("Rect.Metadata"))
        assertTrue(contents, contents.normalizedSource().contains("val __winrtCallSiteArgument2: Int = charIndex"))
        assertTrue(contents, contents.normalizedSource().contains("val __winrtCallSiteArgument3: Boolean = trailingEdge"))
        assertFalse(contents.contains("PlatformAbi.allocateBytes"))
        assertFalse(contents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_marks_single_use_multi_projected_object_unit_call_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IPath",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555562"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Path",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IPath",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IPath",
                                    isDefault = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IEasingFunction",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555563"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "EasingFunction",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IEasingFunction",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IEasingFunction",
                                    isDefault = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IPathKeyFrameAnimation",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555564"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "InsertKeyFrame",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("progress", "Float"),
                                        WinRTParameterDefinition("path", "Sample.Foundation.Path"),
                                        WinRTParameterDefinition("easingFunction", "Sample.Foundation.EasingFunction"),
                                    ),
                                    methodRowId = 13,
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
        val contents = filesByName.getValue("IPathKeyFrameAnimation.kt").contents
        val normalizedContents = contents.normalizedSource()

        assertEquals(1, contents.projectionCallSiteCount())
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteArgument3: Path? = path"))
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteArgument4: EasingFunction? = easingFunction"))
        assertTrue(contents, normalizedContents.contains("val __winrtCallSiteResult: Unit = winRTProjectionCallSiteArguments("))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(contents.contains("winRTProjectionMarshaler("))
        assertFalse(contents.contains("path as IWinRTObject"))
        assertFalse(contents.contains("easingFunction as IWinRTObject"))
        assertFalse(contents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(contents.contains("WinRTModulePlatformAbiCall."))
        assertFalse(contents.contains("ComVtableInvoker.invokeGenericArgs"))
        assertFalse(contents.contains("WinRTProjectionIntrinsic.callProjectedInterface("))
    }

    @Test
    fun generator_uses_vector_interface_cache_for_observable_vector_runtime_collection_surface() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IIterable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            genericParameterCount = 1,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IVector",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            genericParameterCount = 1,
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IIterable<T0>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "VectorChangedEventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("44444444-4444-4444-4444-444444444444"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "Windows.Foundation.Collections.IObservableVector<T0>"),
                                        WinRTParameterDefinition("event", "System.Object"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IObservableVector",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                            genericParameterCount = 1,
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IVector<T0>",
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "VectorChanged",
                                    delegateTypeName = "Windows.Foundation.Collections.VectorChangedEventHandler<T0>",
                                    addMethodName = "add_VectorChanged",
                                    removeMethodName = "remove_VectorChanged",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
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
                            name = "ObjectItems",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Windows.Foundation.Collections.IObservableVector`1<System.Object>",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IObservableVector`1<System.Object>",
                                    isDefault = true,
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "VectorChanged",
                                    delegateTypeName = "Windows.Foundation.Collections.VectorChangedEventHandler<System.Object>",
                                    addMethodName = "add_VectorChanged",
                                    removeMethodName = "remove_VectorChanged",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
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
            .getValue("ObjectItems.kt")
            .contents

        assertTrue(contents, contents.contains("private val _iVector: IUnknownReference"))
        assertTrue(contents, contents.contains("WinRTListProjection.fromAbi(_iVector.acquireOwnedPointer().asRawAddress()"))
        assertFalse(contents, contents.contains("WinRTListProjection.fromAbi(_defaultInterface.acquireOwnedPointer().asRawAddress()"))
        assertTrue(contents, contents.contains("override val vectorChanged: WinRTEvent<VectorChangedEventHandler<Any?>>"))
        assertTrue(contents, contents.contains("override fun addVectorChanged(handler: VectorChangedEventHandler<Any?>?): EventRegistrationToken"))
        assertTrue(contents, contents.contains("override fun removeVectorChanged(token: EventRegistrationToken)"))
        assertFalse(contents, contents.contains("VECTORCHANGED_ADD_SLOT_OWNER_CACHE"))
        assertTrue(contents, contents.contains("const val VECTORCHANGED_ADD_SLOT: Int ="))
        assertFalse(contents, contents.contains("Metadata.acquireInterface(_inner, IObservableVector.Metadata.IID)"))
    }

    @Test
    fun generator_binds_winui_bindable_observable_vector_event_on_narrow_runtime_surface() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Interop",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Interop",
                            name = "IBindableIterable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Interop",
                            name = "IBindableVector",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Microsoft.UI.Xaml.Interop.IBindableIterable",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Interop",
                            name = "BindableVectorChangedEventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("vector", "Microsoft.UI.Xaml.Interop.IBindableObservableVector"),
                                        WinRTParameterDefinition("event", "System.Object"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Interop",
                            name = "IBindableObservableVector",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("44444444-4444-4444-4444-444444444444"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Microsoft.UI.Xaml.Interop.IBindableVector",
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "VectorChanged",
                                    delegateTypeName = "Microsoft.UI.Xaml.Interop.BindableVectorChangedEventHandler",
                                    addMethodName = "add_VectorChanged",
                                    removeMethodName = "remove_VectorChanged",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Controls",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Controls",
                            name = "ItemCollection",
                            kind = WinRTTypeKind.RuntimeClass,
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
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("ItemCollection.kt")
            .contents

        assertTrue(contents, contents.contains("WinRTBindableVectorProjection.fromAbi(_inner)"))
        assertTrue(contents, contents.contains("override val vectorChanged: WinRTEvent<BindableVectorChangedEventHandler>"))
        assertTrue(contents, contents.contains("override fun addVectorChanged(handler: BindableVectorChangedEventHandler?): EventRegistrationToken"))
        assertTrue(contents, contents.contains("const val VECTORCHANGED_ADD_SLOT: Int ="))
        assertFalse(contents, contents.contains("VECTORCHANGED_ADD_SLOT_OWNER_CACHE"))
    }

    @Test
    fun generator_binds_external_observable_vector_event_slot_from_dependency_projection_surface() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "VectorChangedEventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("44444444-4444-4444-4444-444444444444"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "Windows.Foundation.Collections.IObservableVector<T0>"),
                                        WinRTParameterDefinition("event", "System.Object"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Controls",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Controls",
                            name = "ItemCollection",
                            kind = WinRTTypeKind.RuntimeClass,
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
            listOf(
                WinRTMetadataSource.windowsSdk(version = "10.0.26100.0"),
                WinRTMetadataSource.path(winmd),
            ),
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
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IVectorProvider",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555558"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "items",
                    returnTypeName = "Windows.Foundation.Collections.IVector<String>",
                ),
            ),
            properties = listOf(
                WinRTPropertyDefinition(
                    name = "MutableItems",
                    typeName = "Windows.Foundation.Collections.IVector<String>",
                    getterMethodName = "get_MutableItems",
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
                            name = "VectorProvider",
                            kind = WinRTTypeKind.RuntimeClass,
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
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator().generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = files.getValue("VectorProvider.kt").contents
        val support = files.combinedContents()

        assertTrue(contents, contents.contains("fun items(): MutableList<String>"))
        assertTrue(contents, contents.contains("val mutableItems: MutableList<String>"))
        assertTrue(contents, contents.memberBody("override fun items").contains("_defaultInterface"))
        assertTrue(contents, contents.memberBody("override val mutableItems").contains("_defaultInterface"))
        assertTrue(support, support.contains("WinRTListProjection.fromAbi("))
        assertTrue(support, support.contains("WinRTReferenceValueAdapters.string"))
        assertFalse(contents, contents.contains("return object : AbstractMutableList"))

    }

    @Test
    fun generator_projects_mutable_map_runtime_surface() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "INameMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555559"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IMap<String, Int>",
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
        assertTrue(contents, contents.contains("Iterable<Map.Entry<String, Int>>"))
        assertTrue(contents, contents.contains("WinRTDictionaryProjection.count("))
        val iid = WinRTCollectionInterfaceIds.map(WinRTTypeSignature.string(), WinRTTypeSignature.int32())
        assertTrue(contents, contents.contains("Guid(\"$iid\")"))
        if (!contents.contains("WinRTDictionaryProjection.fromAbi")) {
            assertTrue(contents, contents.contains("IMap.Metadata.HASKEY_SLOT"))
            assertTrue(contents, contents.contains("IMap.Metadata.LOOKUP_SLOT"))
            assertTrue(contents, contents.contains("IMap.Metadata.INSERT_SLOT"))
            assertTrue(contents, contents.contains("IMap.Metadata.REMOVE_SLOT"))
            assertTrue(contents, contents.contains("IMap.Metadata.CLEAR_SLOT"))
            assertTrue(contents, contents.contains("IIterable.Metadata.FIRST_SLOT"))
            assertTrue(contents, contents.contains("IKeyValuePair.Metadata.KEY_GETTER_SLOT"))
        }
    }

    @Test
    fun generator_projects_mapped_map_method_and_property_returns() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IMapProvider",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555560"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "items",
                    returnTypeName = "Windows.Foundation.Collections.IMap<String, Int>",
                ),
            ),
            properties = listOf(
                WinRTPropertyDefinition(
                    name = "MutableItems",
                    typeName = "Windows.Foundation.Collections.IMap<String, Int>",
                    getterMethodName = "get_MutableItems",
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
                            name = "MapProvider",
                            kind = WinRTTypeKind.RuntimeClass,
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

        assertTrue(contents, contents.contains("fun items(): MutableMap<String, Int>"))
        assertTrue(contents, contents.contains("val mutableItems: MutableMap<String, Int>"))
        assertEquals(2, contents.projectionCallSiteCount())
        assertTrue(contents, contents.normalizedSource().contains("returnAbiType = \"Windows.Foundation.Collections.IMap<String,Int>\""))
        assertTrue(contents, contents.normalizedSource().contains("val __winrtCallSiteResult: MutableMap<String, Int>? = winRTProjectionCallSiteArguments("))
        assertTrue(supportContents, supportContents.contains("WinRTDictionaryProjection.fromAbi"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertFalse(contents, contents.contains("return object : AbstractMutableMap<String, Int>(), MutableMap<String, Int>, IWinRTObject"))
        assertFalse(contents, contents.contains("IMap.Metadata.HASKEY_SLOT"))
        assertFalse(contents, contents.contains("IMap.Metadata.LOOKUP_SLOT"))
        assertFalse(contents, contents.contains("IMap.Metadata.INSERT_SLOT"))
        assertFalse(contents, contents.contains("IMap.Metadata.REMOVE_SLOT"))
        assertFalse(contents, contents.contains("IMap.Metadata.CLEAR_SLOT"))
    }

    @Test
    fun generator_projects_mapped_collection_method_and_property_returns() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "ICollectionProvider",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555554"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "names",
                    returnTypeName = "Windows.Foundation.Collections.IIterable<String>",
                ),
                WinRTMethodDefinition(
                    name = "readOnlyNames",
                    returnTypeName = "Windows.Foundation.Collections.IVectorView<String>",
                ),
            ),
            properties = listOf(
                WinRTPropertyDefinition(
                    name = "NameMap",
                    typeName = "Windows.Foundation.Collections.IMapView<String, Int>",
                    getterMethodName = "get_NameMap",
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
                            name = "CollectionProvider",
                            kind = WinRTTypeKind.RuntimeClass,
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

        assertTrue(contents, contents.contains("fun names(): Iterable<String>"))
        assertTrue(contents, contents.contains("fun readOnlyNames(): List<String>"))
        assertTrue(contents, contents.contains("val nameMap: Map<String, Int>"))
        assertEquals(3, contents.projectionCallSiteCount())
        assertTrue(contents, contents.normalizedSource().contains("returnAbiType = \"Windows.Foundation.Collections.IIterable<String>\""))
        assertTrue(supportContents, supportContents.contains("WinRTIterableProjection.fromAbi"))
        assertFalse(contents, contents.contains("return object : Iterable<String>, IWinRTObject"))
        assertTrue(supportContents, supportContents.contains("WinRTReadOnlyListProjection.fromAbi"))
        assertFalse(contents, contents.contains("return object : AbstractList<String>(), List<String>, IWinRTObject"))
        assertTrue(supportContents, supportContents.contains("WinRTReadOnlyDictionaryProjection.fromAbi"))
        assertTrue(supportContents, supportContents.contains("WinRTReferenceValueAdapters.valueType(Int::class"))
        assertTrue(supportContents, supportContents.contains("\"Int\", WinRTTypeSignature.int32())"))
        assertFalse(contents, contents.contains("return object : AbstractMap<String, Int>(), Map<String, Int>, IWinRTObject"))
        assertFalse(contents, contents.contains("IIterable.Metadata.FIRST_SLOT"))
        assertFalse(contents, contents.contains("IVectorView.Metadata.GETAT_SLOT"))
        assertFalse(contents, contents.contains("IMapView.Metadata.LOOKUP_SLOT"))
        assertFalse(contents, contents.contains("IKeyValuePair.Metadata.KEY_GETTER_SLOT"))
    }

    @Test
    fun generator_projects_nested_mapped_collection_return_element_binding() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "INestedCollectionProvider",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555556"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "items",
                    returnTypeName = "Windows.Foundation.Collections.IVectorView<Windows.Foundation.Collections.IMapView<String, Int>>",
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
                            name = "NestedCollectionProvider",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.INestedCollectionProvider",
                            methods = contract.methods,
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.INestedCollectionProvider",
                                    isDefault = true,
                                ),
                            ),
                        ),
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
        assertTrue(supportContents, supportContents.contains("WinRTReadOnlyListProjection.fromAbi"))
        assertTrue(supportContents, supportContents.contains("WinRTReadOnlyDictionaryProjection.referenceAdapter"))
        assertFalse(contents, contents.contains("IVectorView.Metadata.GETAT_SLOT"))
        assertFalse(contents, contents.contains("IMapView.Metadata.LOOKUP_SLOT"))
    }

    @Test
    fun generator_projects_interface_mapped_collection_return_element_binding() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidgetProvider",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555556"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "widgets",
                    returnTypeName = "Windows.Foundation.Collections.IVectorView<Sample.Foundation.IWidget>",
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetProvider",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidgetProvider",
                            methods = contract.methods,
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IWidgetProvider",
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
        assertTrue(supportContents, supportContents.contains("WinRTReadOnlyListProjection.fromAbi"))
        assertTrue(supportContents, supportContents.contains("IWidget.Metadata.wrap"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
    }

    @Test
    fun generator_uses_runtime_dictionary_projection_for_projected_value_map_returns() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidgetMapProvider",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555556"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "widgets",
                    returnTypeName = "Windows.Foundation.Collections.IMap<String, Sample.Foundation.Widget>",
                ),
            ),
            properties = listOf(
                WinRTPropertyDefinition(
                    name = "WidgetMap",
                    typeName = "Windows.Foundation.Collections.IMapView<String, Sample.Foundation.Widget>",
                    getterMethodName = "get_WidgetMap",
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                        sampleWidget(),
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetMapProvider",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidgetMapProvider",
                            methods = contract.methods,
                            properties = contract.properties,
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetMapProvider", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator().generate(model)
        val filesByName = generated.associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName
            .getValue("IWidgetMapProvider.kt")
            .contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(contents, contents.contains("fun widgets(): MutableMap<String, Widget?>?"))
        assertTrue(contents, contents.contains("val widgetMap: Map<String, Widget?>?"))
        assertEquals(2, contents.projectionCallSiteCount())
        assertTrue(supportContents, supportContents.contains("WinRTDictionaryProjection.fromAbi"))
        assertTrue(supportContents, supportContents.contains("WinRTReadOnlyDictionaryProjection.fromAbi"))
        assertTrue(supportContents, supportContents.contains("Widget.Metadata.wrap"))
        val module = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
            .filter { it.relativePath.substringAfterLast('/').startsWith("WinRTModulePlatformAbiCall") }
            .joinToString("\n") { it.contents }
        assertTrue(module, module.contains("WinRTClosedCollectionReader<"))
        assertEquals(1, Regex("WinRTDictionaryProjection\\.ownedReader").findAll(module).count())
        assertEquals(1, Regex("WinRTReadOnlyDictionaryProjection\\.ownedReader").findAll(module).count())
        assertFalse(contents, contents.contains("return object : AbstractMutableMap<String, Widget?>?(), MutableMap<String, Widget?>?, IWinRTObject"))
        assertFalse(contents, contents.contains("return object : AbstractMap<String, Widget?>?(), Map<String, Widget?>?, IWinRTObject"))
    }

    @Test
    fun generator_rejects_mapped_vector_owner_unsupported_element_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IHandles",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555557"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IVector<Sample.Foundation.NativeHandle>"),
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
                "Generator mutable collection parity does not yet support IVector owner element Unsupported(Sample.Foundation.NativeHandle) on Sample.Foundation.IHandles.",
            ),
        )
    }

    @Test
    fun generator_rejects_mapped_map_owner_unsupported_key_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IHandleMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555558"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IMap<Sample.Foundation.NativeHandle, Int>"),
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
                "Generator mutable collection parity does not yet support IMap owner key Unsupported(Sample.Foundation.NativeHandle) on Sample.Foundation.IHandleMap.",
            ),
        )
    }

    @Test
    fun generator_rejects_mapped_vector_owner_without_element_type_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IHandles",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555561"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IVector"),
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
                "Generator mutable collection parity requires IVector owner binding on Sample.Foundation.IHandles to carry 1 type argument before projection rendering; found 0.",
            ),
        )
    }

    @Test
    fun generator_rejects_mapped_map_view_return_without_value_type_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IMapProvider",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555562"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Items",
                                    typeName = "Windows.Foundation.Collections.IMapView<String>",
                                    getterMethodName = "get_Items",
                                    getterMethodRowId = 6,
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
                "Generator requires interface Sample.Foundation.IMapProvider ABI binding ITEMS_GETTER_SLOT return collection Windows.Foundation.Collections.IMapView to carry 2 type argument(s) before projection rendering; found 1.",
            ),
        )
    }

    @Test
    fun generator_rejects_mapped_key_value_pair_return_without_value_type_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IEntryProvider",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555563"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "getEntry",
                                    returnTypeName = "Windows.Foundation.Collections.IKeyValuePair<String>",
                                    methodRowId = 6,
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
                "Generator requires interface Sample.Foundation.IEntryProvider ABI binding GETENTRY_SLOT return key-value pair Windows.Foundation.Collections.IKeyValuePair to carry 2 type argument(s) before projection rendering; found 1.",
            ),
        )
    }

    @Test
    fun generator_rejects_mapped_key_value_pair_return_without_renderable_value_signature_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555569"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IEntryProvider",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-55555555556a"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "getEntry",
                                    returnTypeName = "Windows.Foundation.Collections.IKeyValuePair<String, Sample.Foundation.WidgetHandler>",
                                    methodRowId = 6,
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
                "Generator requires interface Sample.Foundation.IEntryProvider ABI binding GETENTRY_SLOT return key-value pair Windows.Foundation.Collections.IKeyValuePair value Sample.Foundation.WidgetHandler to have a renderable WinRT type signature before projection rendering.",
            ),
        )
    }

    @Test
    fun generator_rejects_reference_return_without_value_type_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555564"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "getValue",
                                    returnTypeName = "Windows.Foundation.IReference",
                                    methodRowId = 6,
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
                "Generator requires interface Sample.Foundation.IWidget ABI binding GETVALUE_SLOT return reference Windows.Foundation.IReference to carry 1 type argument before projection rendering; found 0.",
            ),
        )
    }

    @Test
    fun generator_rejects_reference_return_without_renderable_element_signature_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555567"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555568"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "getValue",
                                    returnTypeName = "Windows.Foundation.IReference<Sample.Foundation.WidgetHandler>",
                                    methodRowId = 6,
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
                "Generator requires interface Sample.Foundation.IWidget ABI binding GETVALUE_SLOT return reference Windows.Foundation.IReference element Sample.Foundation.WidgetHandler to have a renderable WinRT type signature before projection rendering.",
            ),
        )
    }

    @Test
    fun generator_rejects_async_operation_without_result_type_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555559"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "fetchAsync",
                                    returnTypeName = "Windows.Foundation.IAsyncOperation",
                                    methodRowId = 6,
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
                "Generator requires interface Sample.Foundation.IWidget ABI binding FETCHASYNC_SLOT return async Windows.Foundation.IAsyncOperation to carry 1 type argument(s) before projection rendering; found 0.",
            ),
        )
    }

    @Test
    fun generator_rejects_async_operation_with_progress_without_progress_type_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555560"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "fetchAsync",
                                    returnTypeName = "Windows.Foundation.IAsyncOperationWithProgress<String>",
                                    methodRowId = 6,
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
                "Generator requires interface Sample.Foundation.IWidget ABI binding FETCHASYNC_SLOT return async Windows.Foundation.IAsyncOperationWithProgress to carry 2 type argument(s) before projection rendering; found 1.",
            ),
        )
    }

    @Test
    fun generator_rejects_async_operation_without_renderable_result_signature_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555561"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555562"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "fetchAsync",
                                    returnTypeName = "Windows.Foundation.IAsyncOperation<Sample.Foundation.WidgetHandler>",
                                    methodRowId = 6,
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
                "Generator requires interface Sample.Foundation.IWidget ABI binding FETCHASYNC_SLOT return async Windows.Foundation.IAsyncOperation result Sample.Foundation.WidgetHandler to have a renderable WinRT type signature before projection rendering.",
            ),
        )
    }

    @Test
    fun generator_rejects_collection_parameter_without_supported_reference_adapter_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555565"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555566"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setHandlers",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            "handlers",
                                            "Windows.Foundation.Collections.IIterable<Sample.Foundation.WidgetHandler>",
                                        ),
                                    ),
                                    methodRowId = 6,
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
                "Generator requires interface Sample.Foundation.IWidget ABI binding SETHANDLERS_SLOT parameter handlers collection Windows.Foundation.Collections.IIterable element Sample.Foundation.WidgetHandler to have a supported collection reference adapter before projection rendering.",
            ),
        )
    }

    @Test
    fun generator_marshals_projected_interface_collection_parameters_at_an_inline_call_site() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidgetSink",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555556"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "setWidgets",
                    returnTypeName = "Unit",
                    parameters = listOf(
                        WinRTParameterDefinition(
                            "widgets",
                            "Windows.Foundation.Collections.IIterable<Sample.Foundation.IWidget>",
                        ),
                    ),
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetSink",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidgetSink",
                            methods = contract.methods,
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IWidgetSink",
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
        val contents = filesByName
            .getValue("IWidgetSink.kt")
            .contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(contents, contents.contains("fun setWidgets(widgets: Iterable<IWidget?>?)"))
        assertEquals(1, Regex("WinRTModulePlatformAbiCall\\.callSite_").findAll(contents).count())
        assertTrue(supportContents, supportContents.normalizedSource().contains("arg0: Iterable<IWidget?>?"))
        assertFalse(contents, contents.contains("WinRTIterableProjection.createMarshaler"))
        assertTrue(supportContents, supportContents.contains("WinRTIterableProjection.createMarshaler"))
        assertTrue(supportContents, supportContents.contains("WinRTReferenceValueAdapters.generatedInterface("))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertFalse(contents, contents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertTrue(contents, contents.contains("WinRTModulePlatformAbiCall.callSite_"))
        assertEquals(1, supportContents.projectionCallSiteCount())
        assertFalse(contents, contents.contains("ComVtableInvoker.invokeArgs"))
    }

    @Test
    fun generator_uses_runtime_class_collection_adapter_for_concrete_rcw_recovery() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidgetSink",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555556"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "setWidgets",
                    returnTypeName = "Unit",
                    parameters = listOf(
                        WinRTParameterDefinition(
                            "widgets",
                            "Windows.Foundation.Collections.IIterable<Sample.Foundation.Widget>",
                        ),
                    ),
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IWidget",
                                    isDefault = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetSink",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidgetSink",
                            methods = contract.methods,
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IWidgetSink",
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
        assertTrue(supportContents, supportContents.contains("WinRTReferenceValueAdapters.generatedRuntimeClass("))
        assertTrue(supportContents, supportContents.contains("Widget::class"))
        assertTrue(supportContents, supportContents.contains("Widget.Metadata.TYPE_HANDLE"))
        assertFalse(supportContents, supportContents.contains("Widget::class, \"Sample.Foundation.Widget\""))
        assertTrue(supportContents, supportContents.contains("Widget.Metadata.wrap(it)"))
    }

    @Test
    fun generator_marshals_string_collection_parameters_with_runtime_value_adapter() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IStringSink",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555557"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "setNames",
                    returnTypeName = "Unit",
                    parameters = listOf(
                        WinRTParameterDefinition("names", "Windows.Foundation.Collections.IIterable<String>"),
                    ),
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
                            name = "StringSink",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IStringSink",
                            methods = contract.methods,
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IStringSink", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator().generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = files.getValue("StringSink.kt").contents
        val support = files.combinedContents()

        assertTrue(contents, contents.memberBody("override fun setNames").contains("_defaultInterface"))
        assertTrue(support, support.contains("WinRTIterableProjection.createMarshaler("))
        assertTrue(support, support.contains("WinRTReferenceValueAdapters.string"))
    }

    @Test
    fun generator_marshals_map_return_with_vector_view_value_adapter() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "TextSegment",
                            kind = WinRTTypeKind.Struct,
                            layout = WinRTTypeLayout(
                                kind = WinRTTypeLayoutKind.Sequential,
                                classSize = 8,
                            ),
                            fields = listOf(
                                WinRTFieldDefinition("StartPosition", "UInt"),
                                WinRTFieldDefinition("Length", "UInt"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IQueryResult",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555558"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "getMatchingPropertiesWithRanges",
                                    returnTypeName = "Windows.Foundation.Collections.IMap<String, Windows.Foundation.Collections.IVectorView<Sample.Foundation.TextSegment>>",
                                    methodRowId = 6,
                                ),
                            ),
                        ),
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
        assertTrue(supportContents, supportContents.contains("WinRTReadOnlyListProjection.referenceAdapter("))
        assertTrue(supportContents, supportContents.contains("WinRTReferenceValueAdapters.valueType(TextSegment::class"))
        assertTrue(supportContents, supportContents.contains("WinRTDictionaryProjection.fromAbi"))
        assertTrue(supportContents, supportContents.contains("MutableMap<String, List<TextSegment>?>?"))
        assertTrue(supportContents, supportContents.contains("WinRTReferenceValueAdapters.string"))
    }

    @Test
    fun generator_marshals_iterable_return_with_iterable_value_adapter() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IUIElement",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555567"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "UIElement",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.IUIElement",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IUIElement", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IUIElementOverrides",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555568"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "findSubElementsForTouchTargeting",
                                    returnTypeName = "Windows.Foundation.Collections.IIterable<Windows.Foundation.Collections.IIterable<Microsoft.UI.Xaml.UIElement>>",
                                    methodRowId = 6,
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
        val contents = filesByName.getValue("IUIElementOverrides.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(contents, contents.contains("fun findSubElementsForTouchTargeting(): Iterable<Iterable<UIElement?>?>?"))
        assertEquals(1, contents.projectionCallSiteCount())
        assertFalse(contents, contents.contains("WinRTIterableProjection.fromAbi"))
        assertTrue(supportContents, supportContents.contains("WinRTIterableProjection.fromAbi"))
        assertTrue(supportContents, supportContents.contains("WinRTIterableProjection.referenceAdapter"))
        assertTrue(supportContents, supportContents.contains("WinRTReferenceValueAdapters.nullableReference("))
        assertTrue(supportContents, supportContents.contains("WinRTReferenceValueAdapters.generatedRuntimeClass(UIElement::class"))
    }

    @Test
    fun generator_marshals_vector_view_return_with_enum_value_adapter() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.System",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.System",
                            name = "UserWatcherUpdateKind",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("Properties", 0u),
                                WinRTEnumMemberDefinition("Picture", 1u),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.System",
                            name = "IUserChangedEventArgs2",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555559"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "ChangedPropertyKinds",
                                    typeName = "Windows.Foundation.Collections.IVectorView<Windows.System.UserWatcherUpdateKind>",
                                    getterMethodName = "get_ChangedPropertyKinds",
                                    getterMethodRowId = 6,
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
        val contents = filesByName.getValue("IUserChangedEventArgs2.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(contents, contents.contains("val changedPropertyKinds: List<UserWatcherUpdateKind>"))
        assertEquals(1, contents.projectionCallSiteCount())
        assertFalse(contents, contents.contains("WinRTReadOnlyListProjection.fromAbi"))
        assertTrue(supportContents, supportContents.contains("WinRTReadOnlyListProjection.fromAbi"))
        assertTrue(supportContents, supportContents.contains("WinRTReferenceValueAdapters.valueType("))
        assertTrue(supportContents, supportContents.contains("UserWatcherUpdateKind::class"))
        assertTrue(supportContents, supportContents.contains("WinRTTypeSignature.enum(\"Windows.System.UserWatcherUpdateKind\""))
        assertTrue(supportContents, supportContents.contains("WinRTTypeSignature.int32())"))
    }

    @Test
    fun generator_marshals_winui_bindable_collection_parameters_and_returns() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.UI",
            name = "IBindableHost",
            kind = WinRTTypeKind.Interface,
            iid = Guid("87654321-2222-3333-4444-555555555551"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "snapshot",
                    returnTypeName = "Windows.UI.Xaml.Interop.IBindableVectorView",
                ),
                WinRTMethodDefinition(
                    name = "setItems",
                    returnTypeName = "Unit",
                    parameters = listOf(
                        WinRTParameterDefinition("items", "Microsoft.UI.Xaml.Interop.IBindableVector"),
                    ),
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
                            name = "BindableHost",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.UI.IBindableHost",
                            methods = contract.methods,
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.UI.IBindableHost",
                                    isDefault = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator().generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = files.getValue("BindableHost.kt").contents
        val support = files.combinedContents()

        assertTrue(contents, contents.contains("fun snapshot(): List<Any?>"))
        assertTrue(contents, contents.contains("fun setItems(items: MutableList<Any?>?)"))
        assertTrue(contents, contents.memberBody("override fun setItems").contains("_defaultInterface"))
        assertTrue(contents, contents.memberBody("override fun snapshot").contains("_defaultInterface"))
        assertTrue(support, support.contains("WinRTBindableVectorViewProjection.fromAbi"))
        assertTrue(support, support.contains("WinRTBindableVectorProjection.createMarshaler("))
    }

    @Test
    fun generator_projects_required_notify_data_error_info_helper_surface() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "EventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("9de1c535-6ae1-11e0-84e1-18a905bcc53f"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Void",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "Object"),
                                        WinRTParameterDefinition("args", "T0"),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Data",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Data",
                            name = "DataErrorsChangedEventArgs",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.Data.IDataErrorsChangedEventArgs",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Data.IDataErrorsChangedEventArgs", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Data",
                            name = "IDataErrorsChangedEventArgs",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("d026dd64-5f26-5f15-a86a-0dec8a431796"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Data",
                            name = "INotifyDataErrorInfo",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("0ee6c2cc-273e-567d-bc0a-1dd87ee51eba"),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "ErrorsChanged",
                                    delegateTypeName = "Windows.Foundation.EventHandler<Microsoft.UI.Xaml.Data.DataErrorsChangedEventArgs>",
                                    addMethodName = "add_ErrorsChanged",
                                    removeMethodName = "remove_ErrorsChanged",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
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
                            name = "IValidatedObject",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555563"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Data.INotifyDataErrorInfo"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ValidatedObject",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IValidatedObject",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IValidatedObject", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "DirectValidatedObject",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.Data.INotifyDataErrorInfo",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Data.INotifyDataErrorInfo", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = files.getValue("ValidatedObject.kt").contents

        assertTrue(contents, contents.contains("INotifyDataErrorInfo {"))
        assertTrue(contents, contents.contains("INotifyDataErrorInfoProjection.fromAbi(nativeObject)"))
        assertTrue(contents, contents.contains("override val hasErrors: Boolean"))
        assertTrue(contents, contents.contains("override fun getErrors(propertyName: String?): Iterable<Any?>?"))
        assertTrue(contents, contents.contains("override fun addErrorsChanged(handler: DataErrorsChangedEventHandler)"))
        assertTrue(contents, contents.contains("override fun removeErrorsChanged(handler: DataErrorsChangedEventHandler)"))
        assertFalse(contents, contents.contains("INotifyDataErrorInfo.Metadata.IID"))

        val directContents = files.getValue("DirectValidatedObject.kt").contents
        assertTrue(directContents, directContents.contains("INotifyDataErrorInfo {"))
        assertTrue(directContents, directContents.contains("override val hasErrors: Boolean"))
        assertFalse(directContents, directContents.contains("INotifyDataErrorInfo.Metadata.IID"))

        val eventHelpers = files.values
            .filter { file -> file.relativePath.contains("/WinRTEventProjectionHelper_") || file.relativePath.contains("/_EventSource_") }
            .joinToString("\n") { file -> file.contents }
        // The helper stores the closed EventHandler IID, not the argument's default IID.
        assertTrue(eventHelpers, eventHelpers.contains("Guid(\"ABA7F52E-2991-5BCD-BCB8-24145B8F2649\")"))
        assertTrue(eventHelpers, eventHelpers.contains("abiType = \"Microsoft.UI.Xaml.Data.DataErrorsChangedEventArgs\""))
        assertFalse(eventHelpers, eventHelpers.contains("WinRTDataErrorsChangedEventArgs.Metadata"))
    }

    @Test
    fun generator_projects_required_notify_property_changed_helper_surface() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Data",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Data",
                            name = "INotifyPropertyChanged",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("90b17601-b065-586e-83d9-9adc3a695284"),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "INotifyWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555564"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Data.INotifyPropertyChanged"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "NotifyWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.INotifyWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.INotifyWidget", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("NotifyWidget.kt")
            .contents

        assertTrue(contents, contents.contains("INotifyPropertyChanged {"))
        assertTrue(contents, contents.contains("INotifyPropertyChangedProjection.fromAbi(nativeObject)"))
        assertTrue(contents, contents.contains("override fun addPropertyChanged(handler: PropertyChangedEventHandler)"))
        assertTrue(contents, contents.contains("override fun removePropertyChanged(handler: PropertyChangedEventHandler)"))
        assertFalse(contents, contents.contains("INotifyPropertyChanged.Metadata.IID"))
    }

    @Test
    fun generator_projects_required_closable_helper_surface() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "IClosable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("30d5a829-7fa4-4026-83bb-d75bae4ea99e"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "Close", returnTypeName = "System.Void", methodRowId = 6),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IClosableOwner",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555564"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.Foundation.IClosable"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ClosableOwner",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IClosableOwner",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IClosableOwner", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("ClosableOwner.kt")
            .contents

        assertTrue(contents, contents.contains("AutoCloseable {"))
        assertTrue(contents, contents.contains("override fun close()"))
        assertTrue(contents, contents.contains("WinRTClosableObject(nativeObject).close()"))
        assertFalse(contents, contents.contains("IClosable.Metadata.IID"))
        assertFalse(contents, contents.contains("private val _iClosable"))
        assertFalse(contents, contents.contains("import windows.foundation.IClosable"))
    }

    @Test
    fun generator_maps_projected_closable_interface_close_to_kotlin_close() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "IClosable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("30d5a829-7fa4-4026-83bb-d75bae4ea99e"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "Close", returnTypeName = "Unit", methodRowId = 6),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IOutputStream",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555565"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.Foundation.IClosable"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.getValue("IOutputStream.kt").contents

        assertTrue(contents, contents.contains("public interface IOutputStream : AutoCloseable"))
        assertTrue(contents, contents.contains("private class NativeProjection("))
        assertTrue(contents, contents.contains("fun wrap(instance: IUnknownReference): IOutputStream = NativeProjection(instance)"))
        assertFalse(contents, contents.contains("override fun Close()"))
        assertFalse(contents, contents.contains("AutoCloseable.Metadata"))
    }

    @Test
    fun generator_marks_default_interface_cache_open_and_override_across_runtime_class_hierarchy() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IBaseWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555566"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IDerivedWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555567"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "BaseWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IBaseWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IBaseWidget", isDefault = true),
                            ),
                            isSealedType = false,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "RootWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            baseTypeName = "Object",
                            defaultInterfaceName = "Sample.Foundation.IBaseWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IBaseWidget", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "DerivedWidget",
                            kind = WinRTTypeKind.RuntimeClass,
                            baseTypeName = "Sample.Foundation.BaseWidget",
                            defaultInterfaceName = "Sample.Foundation.IDerivedWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IDerivedWidget", isDefault = true),
                            ),
                        ),
                    ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Interop",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Interop",
                            name = "IBindableIterable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555571"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Interop",
                            name = "IBindableVector",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555572"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Interop.IBindableIterable"),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IBindableOwner",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555573"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Interop.IBindableVector"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "BindableOwner",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IBindableOwner",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IBindableOwner", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("BindableOwner.kt")
            .contents

        assertTrue(contents, contents.contains("MutableList<Any?> {"))
        assertTrue(contents, contents.contains("override fun `set`(index: Int, element: Any?): Any?"))
        assertTrue(contents, contents.contains("override fun add(index: Int, element: Any?)"))
        assertTrue(contents, contents.contains("WinRTBindableVectorProjection"))
        assertFalse(contents, contents.contains("Iterable<Any?>,"))
    }

    @Test
    fun generator_projects_required_iterator_helper_surface() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IIterator",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555581"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(name = "MoveNext", returnTypeName = "Boolean", methodRowId = 8),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Current",
                                    typeName = "T0",
                                    getterMethodName = "get_Current",
                                    getterMethodRowId = 6,
                                ),
                                WinRTPropertyDefinition(
                                    name = "HasCurrent",
                                    typeName = "Boolean",
                                    getterMethodName = "get_HasCurrent",
                                    getterMethodRowId = 7,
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
                            name = "IStringIteratorOwner",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555582"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IIterator<String>"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "StringIteratorOwner",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IStringIteratorOwner",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IStringIteratorOwner", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("StringIteratorOwner.kt")
            .contents

        assertTrue(contents, contents.contains("Iterator<String> {"))
        assertFalse(contents, contents.contains("import java.util.NoSuchElementException"))
        assertTrue(contents, contents.contains("throw NoSuchElementException()"))
        assertTrue(contents, contents.contains("override fun hasNext(): Boolean"))
        assertTrue(contents, contents.contains("override fun next(): String"))
        assertTrue(contents, contents.contains("IIterator.Metadata.CURRENT_GETTER_SLOT"))
        assertTrue(contents, contents.contains("IIterator.Metadata.HASCURRENT_GETTER_SLOT"))
        assertTrue(contents, contents.contains("IIterator.Metadata.MOVENEXT_SLOT"))
        assertTrue(contents, contents.contains("Metadata.acquireInterface("))
        assertTrue(contents, contents.contains("ParameterizedInterfaceId.createFromSignature("))
        assertTrue(contents, contents.contains("WinRTCollectionInterfaceIds.iteratorSignature(WinRTTypeSignature.string())"))
        assertFalse(contents, contents.contains("Metadata.acquireInterface(_inner, IIterator.Metadata.IID)"))
        assertFalse(contents, contents.contains("override val current: String"))
        assertFalse(contents, contents.contains("override val hasCurrent: Boolean"))
        assertFalse(contents, contents.contains("override fun MoveNext"))
    }

    @Test
    fun generator_resolves_required_iterator_projected_runtime_class_elements() {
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
                                WinRTPropertyDefinition(
                                    name = "Key",
                                    typeName = "T0",
                                    getterMethodName = "get_Key",
                                    getterMethodRowId = 6,
                                ),
                                WinRTPropertyDefinition(
                                    name = "Value",
                                    typeName = "T1",
                                    getterMethodName = "get_Value",
                                    getterMethodRowId = 7,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IIterator",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555584"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(name = "MoveNext", returnTypeName = "Boolean", methodRowId = 8),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Current",
                                    typeName = "T0",
                                    getterMethodName = "get_Current",
                                    getterMethodRowId = 6,
                                ),
                                WinRTPropertyDefinition(
                                    name = "HasCurrent",
                                    typeName = "Boolean",
                                    getterMethodName = "get_HasCurrent",
                                    getterMethodRowId = 7,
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
                            name = "INamedResource",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555585"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "NamedResource",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.INamedResource",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.INamedResource", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IResourceIteratorOwner",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555586"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    "Windows.Foundation.Collections.IIterator<Windows.Foundation.Collections.IKeyValuePair<String, Sample.Foundation.NamedResource>>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ResourceIteratorOwner",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IResourceIteratorOwner",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IResourceIteratorOwner", isDefault = true),
                            ),
                        ),
                    ),
                ),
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
        assertTrue(generatedContents, generatedContents.contains("internal object WinRTClosedProjection_IKeyValuePair_"))
        assertTrue(generatedContents, generatedContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertTrue(generatedContents, generatedContents.contains("NamedResource.Metadata.wrap"))
        assertFalse(contents, contents.contains("Unsupported"))
    }

    @Test
    fun generator_substitutes_required_interface_generic_closure_members() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IBox",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555561"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(name = "current", returnTypeName = "T0", methodRowId = 6),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "BoxValue",
                                    typeName = "T0",
                                    getterMethodName = "get_BoxValue",
                                    getterMethodRowId = 7,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IStringBox",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555562"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IBox<String>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "StringBox",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IStringBox",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IStringBox",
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
            .getValue("StringBox.kt")
            .contents

        assertTrue(contents, contents.contains("override fun current(): String"))
        assertTrue(contents, contents.contains("override val boxValue: String"))
        assertTrue(contents, contents.contains("Metadata.acquireInterface(nativeObject,"))
        val iid = ParameterizedInterfaceId.createFromSignature(
            WinRTTypeSignature.parameterizedInterface(Guid("11111111-2222-3333-4444-555555555561"), WinRTTypeSignature.string()),
        )
        assertTrue(contents, contents.contains("Guid(\"$iid\")"))
        assertFalse(contents, contents.contains("Metadata.acquireInterface(_inner, IBox.Metadata.IID)"))
        assertTrue(contents, contents.contains("_iBox"))
        assertFalse(contents, contents.contains("T0"))
    }

    @Test
    fun planner_rejects_interface_surface_without_iid() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            methods = listOf(WinRTMethodDefinition(name = "ping", returnTypeName = "Unit")),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionPlanner().plan(model) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(error!!.message.orEmpty().contains("requires interface Sample.Foundation.IWidget to carry metadata IID"))
    }

    @Test
    fun generator_rejects_static_runtime_surface_without_static_interface_metadata() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "create",
                                    returnTypeName = "Widget",
                                    parameters = listOf(WinRTParameterDefinition("name", "String")),
                                    isStatic = true,
                                ),
                            ),
                        ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
                        ),
                    ),
                ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
                        ),
                    ),
                ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Xaml",
                            name = "DependencyProperty",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Xaml.IDependencyProperty",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Xaml.IDependencyProperty", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Xaml",
                            name = "IDependencyProperty",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-2222-3333-4444-555555555555"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Xaml",
                            name = "ISetterFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.Xaml.Setter",
                                    parameters = listOf(
                                        WinRTParameterDefinition("property", "Sample.Xaml.DependencyProperty"),
                                        WinRTParameterDefinition("value", "System.Object"),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Xaml",
                            name = "ISetter",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Xaml",
                            name = "Setter",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Xaml.ISetter",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Xaml.ISetter", isDefault = true),
                            ),
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                activatableFactoryInterfaceName = "Sample.Xaml.ISetterFactory",
                            ),
                        ),
                    ),
                ),
            ),
        )

        val setterContents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("Setter.kt")
            .contents

        assertTrue(setterContents.contains("public constructor() :"))
        assertTrue(setterContents.contains("this(ActivationFactory.activate(), kotlin.Unit)"))
        assertTrue(setterContents.contains("private val _activationFactory: ActivationFactoryReference ="))
        assertTrue(
            setterContents,
            setterContents.contains(
                "_activationFactory.activateDefaultInstance(Metadata.DEFAULT_INTERFACE_IID)",
            ),
        )
        assertFalse(setterContents.contains("ActivationFactoryReference by lazy"))
        assertFalse(setterContents.contains("ActivationFactory.activateInstance(Metadata.TYPE_NAME)"))
        assertTrue(
            setterContents,
            setterContents.contains(
                "public constructor(`property`: DependencyProperty?, `value`: Any?) :",
            ),
        )
        assertTrue(setterContents.contains("this(ActivationFactory.createInstance(property, value), kotlin.Unit)"))
        assertTrue(setterContents.contains("public const val FACTORY_INTERFACE: String = \"Sample.Xaml.ISetterFactory\""))
        assertTrue(setterContents.contains("internal fun createInstance(`property`: DependencyProperty?, `value`: Any?):"))
        assertTrue(setterContents.contains("IInspectableReference"))
    }

    @Test
    fun generator_rejects_activatable_runtime_surface_without_factory_interface_definition() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                            ),
                        ),
                    ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                            ),
                        ),
                    ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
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
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555563"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("handle", "Sample.Foundation.NativeHandle"),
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
            message.contains("requires interface Sample.Foundation.IWidgetFactory ABI binding CREATEINSTANCE_SLOT parameter handle to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)"),
        )
    }

    @Test
    fun generator_rejects_instance_runtime_surface_without_default_interface_definition() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            methods = listOf(
                                WinRTMethodDefinition(name = "getTitle", returnTypeName = "String"),
                            ),
                        ),
                    ),
                ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            methods = listOf(
                                WinRTMethodDefinition(name = "getTitle", returnTypeName = "String"),
                            ),
                        ),
                    ),
                ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetExtra"),
                            ),
                        ),
                    ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Xaml",
                            name = "IXamlRoot",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Xaml",
                            name = "IXamlRoot3",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Xaml",
                            name = "XamlRoot",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Xaml.IXamlRoot",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Xaml.IXamlRoot", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Sample.Xaml.IXamlRoot3"),
                            ),
                        ),
                    ),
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
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Xaml",
            name = "IXamlRoot",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "GetCoordinateConverter",
                    returnTypeName = "Sample.Content.ContentCoordinateConverter",
                    methodRowId = 6,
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
                            name = "XamlRoot",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Xaml.IXamlRoot",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Xaml.IXamlRoot", isDefault = true),
                            ),
                            methods = contract.methods,
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Content",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Content",
                            name = "ContentCoordinateConverter",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetExtra",
                            kind = WinRTTypeKind.Interface,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetExtra"),
                            ),
                        ),
                    ),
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
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetRequired"),
                            ),
                        ),
                        sampleWidget(),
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
            message
                .contains("requires interface Sample.Foundation.IWidget required interface Sample.Foundation.IWidgetRequired to be present in the metadata model"),
        )
    }
}
