package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.TypeName
import io.github.composefluent.winrt.compiler.ProjectionMemberId
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition

// A Kotlin getter contract only. Writable collections (e.g. GradientBrush.GradientStops
// in both XAML families) must accept null on assignment, including split setters.
internal fun KotlinProjectionRenderer.resolvePropertyType(
    owner: String,
    property: WinRTPropertyDefinition,
    projectedName: String,
): TypeName {
    val value = resolveValueTypeName(projectedName)
    val required = collectionProperties.isRequired(owner, property) ||
        (property.isReadOnly && property.name == "Compositor" && isCreatingCompositor(owner, property.typeName))
    return if (value.isNullable && required) {
        value.copy(nullable = false)
    } else value
}

internal class CollectionPropertyContracts(private val types: Map<String, WinRTTypeDefinition>) {
    private val collections = mutableMapOf<String, Boolean>()

    fun isRequired(owner: String, property: WinRTPropertyDefinition): Boolean =
        property.isReadOnly && property.hasNativeProjectionGetterAccessor() &&
            !property.typeName.endsWith('?') && isCollection(property.typeName) &&
            (property.isStatic || ProjectionMemberId(owner.substringBefore('<'), property.name) !in nullable)

    private fun isCollection(name: String): Boolean {
        val raw = name.substringBefore('<').removeSuffix("?")
        collections[raw]?.let { return it }
        collections[raw] = false // Break cycles in malformed metadata.
        val result = when (raw) {
            "Windows.Foundation.Collections.IVector", "Windows.Foundation.Collections.IVectorView",
            "Windows.Foundation.Collections.IMap", "Windows.Foundation.Collections.IMapView",
            "Windows.Foundation.Collections.IObservableVector", "Windows.Foundation.Collections.IObservableMap" -> true
            else -> types[raw]?.let { type ->
                type.defaultInterfaceName?.let(::isCollection) == true ||
                    type.implementedInterfaces.any { isCollection(it.interfaceName) } ||
                    type.baseTypeName?.let(::isCollection) == true
            } == true
        }
        collections[raw] = result
        return result
    }

    // WinMD can split the getter and setter across interfaces. A nullable var
    // must also keep every inherited val nullable, including diamond joins and
    // intermediate classes which do not repeat the PropertyDef.
    private val nullable by lazy(LazyThreadSafetyMode.NONE) {
        val families = MemberFamilies()
        // The SDK documents these results as absent in normal use. Mark the
        // declaring interface as well, since projections can select it alone.
        fun optional(namespace: String, owner: String, slot: String, property: String) {
            families.keep(ProjectionMemberId("$namespace.$owner", property))
            families.keep(ProjectionMemberId("$namespace.$slot", property))
        }
        optional("Windows.Devices.Bluetooth.GenericAttributeProfile", "GattDeviceService", "IGattDeviceService2", "ParentServices")
        optional("Windows.Services.Maps", "MapRouteFinderResult", "IMapRouteFinderResult2", "AlternateRoutes")
        // Legacy XAML permits a missing Items collection. WinUI creates these
        // collections in PrepareState or on first access (ItemsControl::get_Items).
        for (control in listOf("ItemsControl", "MenuFlyout", "MenuFlyoutSubItem")) {
            optional("Windows.UI.Xaml.Controls", control, "I$control", "Items")
        }
        val surfaces = mutableMapOf<String, Set<String>>()
        fun surface(owner: String): Set<String> {
            surfaces[owner]?.let { return it }
            val type = types[owner] ?: return emptySet()
            val names = mutableSetOf<String>()
            surfaces[owner] = names
            fun inherit(parent: String) {
                val raw = parent.substringBefore('<')
                for (name in surface(raw)) {
                    names += name
                    families.connect(ProjectionMemberId(owner, name), ProjectionMemberId(raw, name))
                }
            }
            type.baseTypeName?.let(::inherit)
            type.defaultInterfaceName?.let(::inherit)
            type.implementedInterfaces.forEach { inherit(it.interfaceName) }
            for (property in type.properties) {
                if (property.isStatic) continue
                if (isCollection(property.typeName) || !property.isReadOnly) names += property.name
                if (!property.isReadOnly || property.typeName.endsWith('?')) {
                    families.keep(ProjectionMemberId(owner, property.name))
                }
            }
            return names
        }
        types.keys.forEach(::surface)
        families
    }
}
