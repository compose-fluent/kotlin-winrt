package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionPropertyContractsTest {
    private fun getter(type: String) = WinRTPropertyDefinition("Items", type, getterMethodRowId = 1)
    private fun implements(name: String) = WinRTInterfaceImplementationDefinition(name)
    private val vector = "Windows.Foundation.Collections.IVector<String>"

    @Test fun onlyRealCollectionGettersQualify() {
        val contracts = CollectionPropertyContracts(emptyMap())
        for (name in listOf("IVector", "IVectorView", "IObservableVector", "IMap", "IMapView", "IObservableMap")) {
            val args = if ("Map" in name) "String, String" else "String"
            assertTrue(name, contracts.isRequired("Sample.View", getter("Windows.Foundation.Collections.$name<$args>")))
        }
        for (type in listOf("Windows.Foundation.Collections.IIterable<String>", "Sample.IVector<String>",
            "Sample.ItemCollection", "$vector?", "Array<$vector>", "Windows.Foundation.IReference<Int>")) {
            assertFalse(type, contracts.isRequired("Sample.View", getter(type)))
        }
        assertFalse(contracts.isRequired("Sample.View", getter(vector).copy(setterMethodRowId = 2)))
        assertFalse(contracts.isRequired("Sample.View", getter(vector).copy(setterMethodName = "put_Items")))
        assertFalse(contracts.isRequired("Sample.View", getter(vector).copy(hasValidAccessors = false)))
    }

    @Test fun splitSetterKeepsTheWholeOverrideFamilyNullable() {
        val items = getter(vector)
        val base = WinRTTypeDefinition("Sample", "IBase", WinRTTypeKind.Interface, properties = listOf(items))
        val middle = WinRTTypeDefinition("Sample", "Middle", WinRTTypeKind.RuntimeClass,
            defaultInterfaceName = base.qualifiedName)
        val setter = WinRTTypeDefinition("Sample", "ISetter", WinRTTypeKind.Interface,
            properties = listOf(items.copy(getterMethodRowId = null, setterMethodRowId = 2)))
        val child = WinRTTypeDefinition("Sample", "Child", WinRTTypeKind.RuntimeClass,
            baseTypeName = middle.qualifiedName, implementedInterfaces = listOf(implements(setter.qualifiedName)))
        val other = base.copy(name = "IUnrelated")
        val types = listOf(child, other, base, middle, setter).associateBy { it.qualifiedName }
        val contracts = CollectionPropertyContracts(types)
        for (type in listOf(child, middle, base)) assertFalse(contracts.isRequired(type.qualifiedName, items))
        assertTrue(contracts.isRequired(other.qualifiedName, items))
    }

    @Test fun concreteCollectionResolvesThroughBaseAndDefaultInterface() {
        val collection = WinRTTypeDefinition("Sample", "IEntries", WinRTTypeKind.Interface,
            implementedInterfaces = listOf(implements("Windows.Foundation.Collections.IMap<String, Int>")))
        val base = WinRTTypeDefinition("Sample", "Entries", WinRTTypeKind.RuntimeClass,
            defaultInterfaceName = collection.qualifiedName)
        val derived = base.copy(name = "SpecialEntries", baseTypeName = base.qualifiedName, defaultInterfaceName = null)
        val contracts = CollectionPropertyContracts(listOf(collection, base, derived).associateBy { it.qualifiedName })
        assertTrue(contracts.isRequired("Sample.View", getter(derived.qualifiedName)))
        assertFalse(contracts.isRequired("Sample.View", getter(derived.qualifiedName).copy(setterMethodRowId = 2)))
    }

    @Test fun documentedMissingResultsRemainNullable() {
        val contracts = CollectionPropertyContracts(emptyMap())
        val view = getter("Windows.Foundation.Collections.IVectorView<String>")
        assertFalse(contracts.isRequired("Windows.Services.Maps.MapRouteFinderResult", view.copy(name = "AlternateRoutes")))
        assertFalse(contracts.isRequired("Windows.Devices.Bluetooth.GenericAttributeProfile.IGattDeviceService2",
            view.copy(name = "ParentServices")))
        assertFalse(contracts.isRequired("Windows.UI.Xaml.Controls.ItemsControl", getter(vector)))
        assertTrue(contracts.isRequired("Microsoft.UI.Xaml.Controls.ItemsControl", getter(vector)))
    }
}
