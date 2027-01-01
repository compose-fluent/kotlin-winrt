package io.github.composefluent.winrt.metadata

import org.junit.Assert.*
import org.junit.Test

class WinRTStaticFactoryDemandTest {
    @Test fun implementation_skips_reader_only_attributes_but_keeps_contracts_and_explicit_references() {
        val metadata = "Windows.Foundation.Metadata"
        val guid = WinRTTypeDefinition(metadata, "GuidAttribute", WinRTTypeKind.RuntimeClass)
        val api = WinRTTypeDefinition(metadata, "ApiContractAttribute", WinRTTypeKind.RuntimeClass)
        val custom = WinRTTypeDefinition("App", "TagAttribute", WinRTTypeKind.RuntimeClass)
        val owner = WinRTTypeDefinition("App", "Widget", WinRTTypeKind.RuntimeClass,
            customAttributes = listOf(guid, api, custom).map { WinRTCustomAttributeDefinition(it.qualifiedName) })
        val model = WinRTMetadataModel(listOf(WinRTNamespace("App", listOf(custom, owner)),
            WinRTNamespace(metadata, listOf(guid, api))))
        val roots = setOf(owner.qualifiedName)
        val names = model.typesByQualifiedName.keys
        assertEquals(names, model.projectionClosureForUsage(roots).contracts.typesByQualifiedName.keys)
        assertEquals(names - guid.qualifiedName, model.projectionTypeNamesForUsage(roots))
        assertEquals(names, model.projectionTypeNamesForUsage(roots + guid.qualifiedName))
        val parents = model.traceProjectionDependencies(roots) { _, _, _, _ -> }
        assertEquals(model.projectionDependencyParents(roots), parents)
        assertEquals(model.projectionTypeNamesForUsage(roots), roots + parents.keys)
    }

    @Test fun a_closed_default_interface_only_attributes_the_interface_itself_to_the_default_slot() {
        val api = WinRTTypeDefinition("App", "IVector", WinRTTypeKind.Interface, genericParameterCount = 1)
        val item = WinRTTypeDefinition("App", "Item", WinRTTypeKind.RuntimeClass)
        val owner = WinRTTypeDefinition("App", "Items", WinRTTypeKind.RuntimeClass,
            defaultInterfaceName = "App.IVector<App.Item>")
        val model = WinRTMetadataModel(listOf(WinRTNamespace("App", listOf(owner, api, item))))
        val roots = setOf(owner.qualifiedName)
        val edges = mutableListOf<String>()
        val parents = model.traceProjectionDependencies(roots) { _, child, role, _ -> edges += "$role/$child" }
        assertEquals(model.projectionDependencyParents(roots), parents)
        assertEquals(listOf("default-interface/App.IVector", "type-argument/App.Item"), edges)
    }

    @Test fun tracing_keeps_dependencies_between_roots_and_distinguishes_overloads_without_changing_the_walk() {
        val api = WinRTTypeDefinition("App", "IWidget", WinRTTypeKind.Interface)
        val result = WinRTTypeDefinition("App", "Result", WinRTTypeKind.RuntimeClass)
        val base = WinRTTypeDefinition("App", "Base", WinRTTypeKind.RuntimeClass)
        val owner = WinRTTypeDefinition("App", "Widget", WinRTTypeKind.RuntimeClass,
            baseTypeName = base.qualifiedName, defaultInterfaceName = api.qualifiedName,
            methods = listOf("Int32", "String").map { parameter ->
                WinRTMethodDefinition("Get", result.qualifiedName, listOf(WinRTParameterDefinition("key", parameter)))
            })
        val model = WinRTMetadataModel(listOf(WinRTNamespace("App", listOf(owner, base, api, result))))
        val roots = setOf(owner.qualifiedName, api.qualifiedName)
        val edges = mutableListOf<String>()
        val parents = model.traceProjectionDependencies(roots) { source, child, role, member ->
            edges += "$source/$role/$member/$child"
        }
        assertEquals(model.projectionDependencyParents(roots), parents)
        assertEquals(model.projectionTypeNamesForUsage(roots), roots + parents.keys)
        assertFalse(api.qualifiedName in parents)
        assertTrue("App.Widget/default-interface//App.IWidget" in edges)
        assertTrue("App.Widget/base//App.Base" in edges)
        assertEquals(setOf("App.Widget/method/Get(Int32)->App.Result/App.Result",
            "App.Widget/method/Get(String)->App.Result/App.Result"), edges.filter { "/method/" in it }.toSet())
        assertTrue(model.traceProjectionDependencies(emptySet()) { _, _, _, _ -> fail() }.isEmpty())
    }

    @Test fun static_abi_role_does_not_hide_projected_or_factory_uses() {
        // CsWinRT code_writers.h: raw static objrefs are distinct from RCW interfaces.
        val statics = WinRTTypeDefinition("App", "IStatics", WinRTTypeKind.Interface, isExclusiveTo = true)
        val tools = WinRTTypeDefinition("App", "Tools", WinRTTypeKind.RuntimeClass,
            customAttributes = listOf(WinRTCustomAttributeDefinition("Windows.Foundation.Metadata.StaticAttribute",
                fixedArguments = listOf(WinRTCustomAttributeValue.TypeValue(statics.qualifiedName)))),
            activation = WinRTActivationShape(staticInterfaceNames = listOf(statics.qualifiedName),
                factories = listOf(WinRTAttributedFactoryShape(statics.qualifiedName, WinRTAttributedFactoryKind.Static))))
        fun model(owner: WinRTTypeDefinition = tools) = WinRTMetadataModel(listOf(WinRTNamespace("App", listOf(statics, owner))))
        assertEquals(setOf(statics.qualifiedName), model().staticFactoryInterfacesWithoutProjectedUses(setOf(tools.qualifiedName)))
        assertTrue(model().staticFactoryInterfacesWithoutProjectedUses(setOf(statics.qualifiedName)).isEmpty())
        assertTrue(model(tools.copy(methods = listOf(WinRTMethodDefinition("GetInterface", statics.qualifiedName))))
            .staticFactoryInterfacesWithoutProjectedUses(emptySet()).isEmpty())
        assertTrue(model(tools.copy(activation = tools.activation.copy(activatableFactoryInterfaceName = statics.qualifiedName)))
            .staticFactoryInterfacesWithoutProjectedUses(emptySet()).isEmpty())
        val selfReturningStatics = statics.copy(methods = listOf(WinRTMethodDefinition("GetSelf", statics.qualifiedName)))
        assertTrue(WinRTMetadataModel(listOf(WinRTNamespace("App", listOf(selfReturningStatics, tools))))
            .staticFactoryInterfacesWithoutProjectedUses(emptySet()).isEmpty())
        assertEquals(listOf(statics.qualifiedName), tools.activation.staticInterfaceNames)
        val edges = mutableListOf<String>()
        val roots = setOf(tools.qualifiedName)
        val parents = model().traceProjectionDependencies(roots) { _, child, role, _ -> edges += "$role/$child" }
        assertEquals(model().projectionDependencyParents(roots), parents)
        assertEquals(listOf("static-factory/App.IStatics"), edges)
    }
}
