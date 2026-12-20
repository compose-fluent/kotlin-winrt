package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.ClassName
import io.github.composefluent.winrt.runtime.WinRTCollectionInterfaceIds
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinCollectionDelegateOwnershipTest {
    @Test
    fun delegate_collection_inputs_are_borrowed_and_results_transfer_the_closed_interface() {
        val renderer = KotlinProjectionRenderer()
        val string = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String")
        val collection = KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.MappedMap, "Windows.Foundation.Collections.IMap`2",
            typeArguments = listOf(string, string), referenceNullable = true,
        )
        val shape = KotlinProjectionDelegateInvokeShape(
            parameterBindings = listOf("first", "second").map { KotlinProjectionAbiParameterBinding(it, collection) },
            returnBinding = collection,
        )
        val callback = renderer.delegateCallbackInvocationCode(shape).toString()
        assertTrue(callback, callback.contains("WinRTDictionaryProjection.fromManaged(this("))
        assertTrue(callback, callback.contains("WinRTDelegateBridge.borrowedInterfaceAbi(__args[0])"))
        assertFalse(callback, callback.contains(".pointer.asRawAddress()"))
        assertFalse(callback, callback.contains("acquireOwnedPointer()"))

        val invoke = renderer.dynamicDelegateInvokeBodyCode(shape).toString()
        val first = invoke.indexOf(".use { __firstMarshaler ->")
        val second = invoke.indexOf("createMarshaler(second,")
        assertTrue(invoke, first >= 0 && second > first)
        assertTrue(invoke, invoke.contains("?.use { __reference ->"))
        assertTrue(invoke, invoke.contains("WinRTDelegateBridge.borrowedInterfaceAbi(__reference)"))
    }

    @Test
    fun nested_collection_callbacks_use_the_runtime_ownership_adapter() {
        val renderer = KotlinProjectionRenderer()
        val string = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String")
        val kinds = listOf(
            KotlinProjectionAbiValueKind.MappedIterable to "Windows.Foundation.Collections.IIterable`1",
            KotlinProjectionAbiValueKind.MappedVectorView to "Windows.Foundation.Collections.IVectorView`1",
            KotlinProjectionAbiValueKind.MappedVector to "Windows.Foundation.Collections.IVector`1",
            KotlinProjectionAbiValueKind.MappedMapView to "Windows.Foundation.Collections.IMapView`2",
            KotlinProjectionAbiValueKind.MappedMap to "Windows.Foundation.Collections.IMap`2",
        )
        kinds.forEach { (kind, name) ->
            val binding = KotlinProjectionAbiTypeBinding(
                kind, name, typeArguments = List(if (name.endsWith("`2")) 2 else 1) { string },
            )
            val source = requireNotNull(renderer.collectionReferenceAdapterCode(binding)).toString()
            assertTrue(source, source.contains(".referenceAdapter(\"$name\","))
            assertFalse(source, source.contains("reference.pointer"))
        }
    }

    @Test
    fun vector_view_reader_uses_the_closed_element_iid_when_known() {
        // The C++/WinRT IVectorView<T> consumer specializes guid_v for its element type.
        val renderer = KotlinProjectionRenderer()
        val string = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String", guidSignature = "string")
        val expected = WinRTCollectionInterfaceIds.vectorView(WinRTTypeSignature.string())
        assertTrue(renderer.closedVectorViewInterfaceId(string).toString().contains(expected.toString()))
        assertTrue(renderer.closedVectorViewInterfaceId(string.copy(guidSignature = null)).toString().contains(expected.toString()))
        val unknown = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.ProjectedInterface, "Sample.IUnknownSignature")
        assertTrue(renderer.closedVectorViewInterfaceId(unknown) == null)
    }

    @Test
    fun substituting_an_enclosing_generic_preserves_the_shared_closed_vector_reader() {
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ModulePlatformAbi"))
        val renderer = KotlinProjectionRenderer(modulePlatformAbiCalls = support)
        val string = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String", guidSignature = "string")
        val view = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.MappedVectorView,
            "Windows.Foundation.Collections.IVectorView<String>", typeArguments = listOf(string))
        val substituted = view.substituteGenericTypeArguments(listOf(string))
        val direct = renderer.buildCallSiteRecipe(view, category = null).outputCodecs.values.single().body
        assertTrue(renderer.buildCallSiteRecipe(substituted, category = null).outputCodecs.values.single().body == direct)
        // A discarded recipe must not pin its IID. An IR provider, however, names the
        // same reader from outside the generated Kotlin source and needs its dependencies.
        val layout = KotlinProjectionGenerationLayout.SingleSourceSet
        assertTrue(support.renderFiles(layout).isEmpty())
        val provider = requireNotNull(renderer.vectorSizeReaderProvider(view))
        val source = support.renderFiles(layout).joinToString("\n") { it.contents }
        assertTrue(source, source.contains("val ${provider.substringAfterLast('.')}"))
        assertTrue(source, source.contains(WinRTCollectionInterfaceIds.vectorView(WinRTTypeSignature.string()).toString()))
    }

    @Test
    fun closed_map_facades_embed_their_own_iid_and_unresolved_arguments_keep_the_adapter_path() {
        // CsWinRT emits the PIID for each closed IMap / IMapView; the two interfaces are distinct.
        val renderer = KotlinProjectionRenderer()
        val key = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String", guidSignature = "string")
        val value = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int", guidSignature = "i4")
        val keySig = WinRTTypeSignature.string()
        val valueSig = WinRTTypeSignature.int32()
        val entry = WinRTCollectionInterfaceIds.keyValuePairSignature(keySig, valueSig)
        for (kind in listOf(KotlinProjectionAbiValueKind.MappedMap, KotlinProjectionAbiValueKind.MappedMapView)) {
            val binding = KotlinProjectionAbiTypeBinding(kind, "Sample.Map", typeArguments = listOf(key, value))
            val ids = renderer.closedMapIterationArguments(binding).map { it.toString() }
            assertTrue(ids.size == 2)
            assertTrue(ids[0].contains(WinRTCollectionInterfaceIds.iterable(entry).toString()))
            assertTrue(ids[1].contains(WinRTCollectionInterfaceIds.iterator(entry).toString()))
            val unresolvedValue = value.copy(guidSignature = null)
            assertTrue(renderer.closedMapIterationArguments(binding.copy(typeArguments = listOf(key, unresolvedValue))).isEmpty())
            val iid = WinRTCollectionInterfaceIds.iMap
            val runtimeSignature = WinRTTypeSignature.runtimeClass("Sample.Widget", WinRTTypeSignature.guid(iid))
            val widget = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
                "Sample.Widget", interfaceId = iid, guidSignature = runtimeSignature.render())
            val projected = binding.copy(typeArguments = listOf(key, widget))
            val pair = WinRTCollectionInterfaceIds.keyValuePairSignature(keySig, runtimeSignature)
            val projectedIds = renderer.closedMapIterationArguments(projected)
            assertTrue(projectedIds[0].toString().contains(WinRTCollectionInterfaceIds.iterable(pair).toString()))
            assertTrue(projectedIds[1].toString().contains(WinRTCollectionInterfaceIds.iterator(pair).toString()))
            assertTrue(renderer.closedMapIterationArguments(projected.copy(typeArguments = listOf(key, widget.copy(interfaceId = null)))).isEmpty())
        }
        val map = KotlinProjectionMutableCollectionBinding(
            KotlinProjectionMutableCollectionKind.Map, "Sample.Map", "_owner", "Sample.Map", "delegate",
            keyBinding = key, valueBinding = value,
        )
        val view = KotlinProjectionReadOnlyCollectionBinding(
            KotlinProjectionReadOnlyCollectionKind.MapView, "Sample.View", "_owner", "Sample.View", "delegate",
            keyBinding = key, valueBinding = value,
        )
        val mapCode = renderer.renderMutableCollectionDelegateInitializer(map).toString()
        val viewCode = renderer.renderReadOnlyCollectionDelegateInitializer(view).toString()
        assertTrue(mapCode, mapCode.contains(WinRTCollectionInterfaceIds.map(keySig, valueSig).toString()))
        assertTrue(viewCode, viewCode.contains(WinRTCollectionInterfaceIds.mapView(keySig, valueSig).toString()))
        renderer.withFileIids("Sample") {
            val field = renderer.closedMapInterfaceId(WinRTCollectionInterfaceIds.iMap, key, value).toString()
            val facade = renderer.renderMutableCollectionDelegateInitializer(map).toString()
            assertTrue(facade, facade.contains(field))
            assertTrue(requireNotNull(renderer.fileIids).properties.size == 1)
        }
        val unresolved = renderer.renderMutableCollectionDelegateInitializer(map.copy(valueBinding = value.copy(guidSignature = null))).toString()
        assertFalse(unresolved, unresolved.contains("Guid("))
        assertTrue(unresolved, unresolved.contains("_owner.acquireOwnedPointer()"))
    }

    @Test
    fun collection_facades_retain_the_cached_interface_before_transferring_ownership() {
        // CsWinRT IList.net5.cs keeps its facade's object reference alive independently.
        // Kotlin collection fromAbi consumes its pointer; the owner's cache remains borrowed.
        val renderer = KotlinProjectionRenderer()
        val string = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String")
        val initializers = KotlinProjectionMutableCollectionKind.entries.map { kind ->
            renderer.renderMutableCollectionDelegateInitializer(KotlinProjectionMutableCollectionBinding(
                kind, "Sample.Collection", "_owner", "Sample.Collection", "delegate",
                elementBinding = string, keyBinding = string, valueBinding = string,
            )).toString()
        } + KotlinProjectionReadOnlyCollectionKind.entries.map { kind ->
            renderer.renderReadOnlyCollectionDelegateInitializer(KotlinProjectionReadOnlyCollectionBinding(
                kind, "Sample.Collection", "_owner", "Sample.Collection", "delegate",
                elementBinding = string, keyBinding = string, valueBinding = string,
            )).toString()
        }
        initializers.forEach { source ->
            assertTrue(source, source.contains("fromAbi(") && source.contains("_owner.acquireOwnedPointer()"))
            assertFalse(source, source.contains("_owner.pointer"))
        }
    }
}
