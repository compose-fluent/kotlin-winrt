package io.github.composefluent.winrt.ide.xaml

import io.github.composefluent.winrt.metadata.*
import io.github.composefluent.winrt.runtime.XamlFramework

data class WinUIXamlMember(val name: String, val typeName: String, val owner: String, val isEvent: Boolean = false, val isWritable: Boolean = false,
    val requirement: XamlRequirement? = null, val range: IntRange? = null,
    val defaultValue: String? = null, val isVariant: Boolean = false)
data class WinUIXamlContentMember(val name: String, val collection: Boolean)

/** An editor view of normalized WinMD, not a second control or projection registry. */
class WinUIXamlCatalog(
    val model: WinRTMetadataModel,
    val documentation: WinRTXmlDocumentation = WinRTXmlDocumentation.EMPTY,
) {
    fun templateParts(type: WinRTTypeDefinition) = model.effectiveTemplateParts(type)
    fun visualStates(type: WinRTTypeDefinition) = model.effectiveVisualStates(type)
    fun styleTypedProperties(type: WinRTTypeDefinition) = model.effectiveStyleTypedProperties(type)
    fun markupExtensionReturnType(type: WinRTTypeDefinition) = type.markupExtensionReturnType

    val types = model.namespaces.flatMap { it.types }.associateBy { it.qualifiedName }
    private val closure = model.closureResolver()
    private val specialTypes = model.specialTypeResolver()

    private val framework = if (model.namespaces.none { it.name.startsWith("Microsoft.UI.Xaml") } &&
        model.namespaces.any { it.name.startsWith("Windows.UI.Xaml") }) XamlFramework.UWP else XamlFramework.WinUI

    fun candidates(uri: String): List<WinRTTypeDefinition> = WinUIXamlNamespaces.namespaces(uri.substringBefore('?'), framework).flatMap { ns ->
        model.namespaces.firstOrNull { it.name == ns }?.types.orEmpty()
    }.filter { !it.isProjectionInternal && it.genericParameterCount == 0 &&
        it.kind in setOf(WinRTTypeKind.RuntimeClass, WinRTTypeKind.Struct, WinRTTypeKind.Enum) }

    fun resolve(uri: String, name: String): WinRTTypeDefinition? = WinUIXamlNamespaces.namespaces(uri.substringBefore('?'), framework).firstNotNullOfOrNull { types["$it.$name"] }

    /** The SDK hierarchy decides what can be retained inside a design-time
     * placeholder; brushes, templates and other object values are not visuals. */
    fun isVisual(type: WinRTTypeDefinition): Boolean {
        val seen = hashSetOf<String>()
        var current: WinRTTypeDefinition? = type
        while (current != null && seen.add(current.qualifiedName)) {
            if (current.qualifiedName in setOf("Microsoft.UI.Xaml.UIElement", "Windows.UI.Xaml.UIElement")) return true
            current = current.baseTypeName?.let(types::get)
        }
        return false
    }

    /** ContentPropertyAttribute and the existing normalized collection closure
     * determine traversal; no IDE list of container controls is maintained. */
    fun contentMember(type: WinRTTypeDefinition): WinUIXamlContentMember? {
        val seen = hashSetOf<String>()
        var current: WinRTTypeDefinition? = type
        while (current != null && seen.add(current.qualifiedName)) {
            val definition = current
            val name = definition.customAttributes.firstOrNull { it.typeName in setOf(
                "Microsoft.UI.Xaml.Markup.ContentPropertyAttribute", "Windows.UI.Xaml.Markup.ContentPropertyAttribute") }
                ?.namedArguments?.firstOrNull { it.name == "Name" }?.value?.stringValue
            if (name != null) return propertyContent(type, name)
            current = definition.baseTypeName?.let(types::get)
        }
        return null
    }

    fun propertyContent(type: WinRTTypeDefinition, name: String): WinUIXamlContentMember? {
        val member = members(type).firstOrNull { it.name == name && !it.isEvent } ?: return null
        val reference = WinRTTypeRef.fromDisplayName(member.typeName)
        val collection = closure.mutableVectorElementType(reference, type.namespace, specialTypes) != null
        return WinUIXamlContentMember(name, collection)
    }

    /** Uses the same normalized vector element contract as CsWinRT collection emission. */
    fun acceptsContent(owner: WinRTTypeDefinition, child: WinRTTypeDefinition): Boolean {
        val content = contentMember(owner) ?: return false
        val member = members(owner).firstOrNull { it.name == content.name && !it.isEvent } ?: return false
        val reference = WinRTTypeRef.fromDisplayName(member.typeName)
        val expected = if (content.collection)
            closure.mutableVectorElementType(reference, owner.namespace, specialTypes)?.qualifiedName ?: return false
        else if (member.isWritable) reference.qualifiedName else return false
        return acceptsType(expected ?: return false, child)
    }

    fun propertyValueType(type: WinRTTypeDefinition, name: String): String? = members(type)
        .firstOrNull { it.name == name && !it.isEvent }?.let { member ->
            val reference = WinRTTypeRef.fromDisplayName(member.typeName)
            closure.mutableVectorElementType(reference, type.namespace, specialTypes)?.qualifiedName ?: reference.qualifiedName
        }

    fun acceptsType(expected: String, child: WinRTTypeDefinition): Boolean {
        if (expected in setOf("Object", "System.Object")) return true
        val seen = hashSetOf<String>()
        var current: WinRTTypeDefinition? = child
        while (current != null && seen.add(current.qualifiedName)) {
            if (current.qualifiedName == expected) return true
            if (current.kind == WinRTTypeKind.RuntimeClass && closure.resolveRuntimeClass(current).instanceInterfaceClosure.any { it.interfaceType.qualifiedName == expected }) return true
            current = current.baseTypeName?.let(types::get)
        }
        return false
    }

    private val versions = java.util.concurrent.ConcurrentHashMap<String, Map<String, XamlRequirement>>()

    // Index only the types visited by the editor. A class declaration can repeat
    // an unannotated member whose introducing interface carries the contract.
    internal fun requirements(type: WinRTTypeDefinition) = versions.computeIfAbsent(type.qualifiedName) {
        val result = mutableMapOf<String, XamlRequirement>()
        fun record(name: String, value: XamlRequirement?) {
            if (value != null && (result[name]?.version ?: -1L) < value.version) result[name] = value
        }
        record("", type.xamlRequirement())
        for (source in listOf(type) + interfaces(type)) {
            val inherited = if (source === type) null else source.xamlRequirement()
            fun member(name: String, declaration: WinRTAttributedDefinition) {
                record(name, inherited)
                record(name, declaration.xamlRequirement())
            }
            source.properties.forEach { member(it.name, it) }
            source.events.forEach { member(it.name, it) }
            source.methods.forEach {
                when {
                    it.name.startsWith("Set") && it.parameters.size == 2 -> member("." + it.name.drop(3), it)
                    it.name.startsWith("Get") && it.parameters.size == 1 -> member("." + it.name.drop(3), it)
                    it.name.startsWith("put_") || it.name.startsWith("add_") -> member(it.name.drop(4), it)
                }
            }
        }
        result
    }

    fun members(type: WinRTTypeDefinition): List<WinUIXamlMember> = buildList {
        val seen = hashSetOf<String>()
        var current: WinRTTypeDefinition? = type
        while (current != null && seen.add(current.qualifiedName)) {
            val owner = current
            // CsWinRT code_writers.h's class-member writers use the default and
            // implemented interfaces. Their closure stays in the metadata owner.
            val versions = requirements(owner)
            val definitions = listOf(owner) + if (owner.kind == WinRTTypeKind.RuntimeClass)
                closure.resolveRuntimeClass(owner).instanceInterfaceClosure.mapNotNull { it.definitionType } else emptyList()
            val ranges = mutableMapOf<String, IntRange>()
            val defaults = mutableMapOf<String, String>()
            val variants = mutableSetOf<String>()
            for (source in definitions) {
                for (property in source.properties) {
                    property.range?.let { ranges.putIfAbsent(property.name, it) }
                    propertyDefaultValue(property)?.let { defaults.putIfAbsent(property.name, it) }
                    if (property.isVariant) variants += property.name
                }
            }
            definitions.forEach { definition ->
                definition.properties.filter { !it.isStatic && it.hasValidAccessors }.forEach {
                    add(WinUIXamlMember(it.name, it.typeName, owner.qualifiedName, isWritable = !it.isReadOnly,
                        requirement = versions[it.name], range = ranges[it.name],
                        defaultValue = defaults[it.name], isVariant = it.name in variants))
                }
                definition.events.filter { !it.isStatic && it.hasValidAccessors }.forEach {
                    add(WinUIXamlMember(it.name, it.delegateTypeName, owner.qualifiedName, true, requirement = versions[it.name]))
                }
            }
            current = owner.baseTypeName?.let { types[it] }
        }
    }.distinctBy { it.name }

    private fun interfaces(type: WinRTTypeDefinition): List<WinRTTypeDefinition> {
        if (type.kind != WinRTTypeKind.RuntimeClass) return emptyList()
        val shape = closure.resolveRuntimeClass(type)
        return shape.instanceInterfaceClosure.mapNotNull { it.definitionType } +
            shape.activation.staticInterfaces.mapNotNull { it.definitionType }
    }

    fun animatability(member: WinUIXamlMember): WinRTPropertyAnimatability {
        val owner = types.getValue(member.owner)
        val name = member.name.substringAfterLast('.')
        val marker = model.effectivePropertyAnimatability(owner, name)
        if (marker != WinRTPropertyAnimatability.Dependent || owner.kind != WinRTTypeKind.RuntimeClass) return marker
        return interfaces(owner).maxOfOrNull { it.effectivePropertyAnimatability(name) } ?: marker
    }

    fun isDependencyProperty(member: WinUIXamlMember): Boolean = types[member.owner]?.let {
        closure.xamlDependencyPropertyOwner(it, member.name.substringAfterLast('.')) != null
    } == true

    fun attachedMembers(type: WinRTTypeDefinition): List<WinUIXamlMember> {
        val staticInterfaces = if (type.kind == WinRTTypeKind.RuntimeClass)
            closure.resolveRuntimeClass(type).activation.staticInterfaces.mapNotNull { it.definitionType } else emptyList()
        val methods = type.methods.filter { it.isStatic } + staticInterfaces.flatMap { it.methods }
        // XAMLC/System.Xaml LookupAttachableMember accepts a getter without a
        // setter for read-only collections such as VisualStateGroups. A paired
        // setter must agree with that getter; the IDE maintains no control list.
        return methods.filter { it.name.startsWith("Get") && it.name.length > 3 && it.parameters.size == 1 &&
            !isWinRTVoidTypeName(it.returnTypeName) }.mapNotNull { getter ->
            val name = getter.name.removePrefix("Get")
            val setter = methods.firstOrNull { it.name == "Set$name" && it.parameters.size == 2 }
            if (setter != null && getter.returnTypeName != setter.parameters[1].typeName) return@mapNotNull null
            WinUIXamlMember(name, getter.returnTypeName, type.qualifiedName, isWritable = setter != null, requirement = requirements(type)[".$name"],
                range = setter?.parameters?.lastOrNull()?.range)
        }.distinctBy { it.name }
    }

    companion object {
        const val PRESENTATION = WinUIXamlNamespaces.PRESENTATION
        const val XAML = WinUIXamlNamespaces.XAML
        fun namespaces(uri: String): List<String> = WinUIXamlNamespaces.namespaces(uri.substringBefore('?'))
    }
}
