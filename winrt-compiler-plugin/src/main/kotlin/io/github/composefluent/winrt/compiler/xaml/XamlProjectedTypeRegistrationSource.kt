package io.github.composefluent.winrt.compiler.xaml

import io.github.composefluent.winrt.metadata.*
import io.github.composefluent.winrt.runtime.XamlFramework
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

/** The SDK owns literal conversion for both project and SDK designer accessors. */
internal fun writeXamlMemberConversionSource(root: Path, framework: XamlFramework = XamlFramework.WinUI) {
    val file = root.resolve("io/github/composefluent/winrt/generated/xaml/KotlinXamlMemberValue.kt")
    Files.createDirectories(file.parent)
    file.writeText("""
        package io.github.composefluent.winrt.generated.xaml
        internal inline fun <reified T> kotlinWinUIXamlMemberValue(value: Any?): T {
          if (value is T || value !is String) return value as T
          return io.github.composefluent.winrt.runtime.convertWinUIXamlLiteral(T::class, value, kotlinWinUIXamlSdkConvert) as T
        }
        internal val kotlinWinUIXamlSdkConvert: (kotlin.reflect.KClass<*>, String) -> Any? = { type, text ->
          ${framework.xamlKotlinNamespace}.markup.XamlBindingHelper.convertValue(type, text)
        }
    """.trimIndent() + "\n")
}

/** CSharpTypeInfoPass2 creates typed activators for referenced WinMD classes too.
 * Non-bindable library classes may be absent from the library's native type table.
 * These entries supplement that provider; they do not export Kotlin components.
 */
internal fun writeXamlProjectedTypeRegistrationSource(
    root: Path,
    references: List<Path>,
    names: Set<String>,
    assemblyName: String?,
    framework: XamlFramework = XamlFramework.WinUI,
): String? {
    if (names.isEmpty()) return null
    val model = WinRTMetadataLoader.loadSources(references.map(WinRTMetadataSource::path))
    return writeXamlProjectedTypeRegistrationSource(root, model, names, assemblyName, framework)
}

internal fun writeXamlProjectedTypeRegistrationSource(root: Path, model: WinRTMetadataModel,
    names: Set<String>, assemblyName: String?, framework: XamlFramework = XamlFramework.WinUI): String? {
    if (names.isEmpty()) return null
    val semantics = model.semanticHelpers()
    val closure = model.closureResolver()
    val specialTypes = model.specialTypeResolver()
    val definitions = model.typesByQualifiedName
    val sdkNamespaces = WinUIXamlNamespaces.namespaces(WinUIXamlNamespaces.PRESENTATION, framework).toSet()
    fun sdk(type: WinRTTypeDefinition) = type.qualifiedName.substringBeforeLast('.') in sdkNamespaces
    val requested = names.toMutableSet()
    names.mapNotNull(definitions::get).filter(::sdk).forEach { original ->
        var type: WinRTTypeDefinition? = original
        while (type != null && requested.add(type.baseTypeName.orEmpty())) type = definitions[type.baseTypeName]
    }
    val types = model.namespaces.flatMap { it.types }.filter { type ->
        type.qualifiedName in requested && type.kind == WinRTTypeKind.RuntimeClass &&
            // The projection emits the parameterless ActivationFactory constructor
            // from WinMD activation metadata, rather than a physical .ctor method.
            type.genericParameterCount == 0 && (sdk(type) ||
                !type.isStaticType &&
                type.activation.isActivatable && type.customAttributes.none { it.typeName.substringAfterLast('.') == "BindableAttribute" })
    }.sortedBy { it.qualifiedName }
    if (types.isEmpty()) return null
    val suffix = assemblyName.orEmpty().replace(Regex("[^A-Za-z0-9_]"), "_")
    val register = "registerKotlinWinUIXamlProjectedTypes_$suffix"
    val packageName = "io.github.composefluent.winrt.generated.xaml"
    val file = root.resolve("${packageName.replace('.', '/')}/KotlinXamlProjectedTypes_$suffix.kt")
    Files.createDirectories(file.parent)
    fun literal(value: String) = JsonPrimitive(value).toString()
    file.writeText(buildString {
        appendLine("@file:Suppress(\"UNCHECKED_CAST\", \"DEPRECATION\")")
        appendLine("@file:OptIn(kotlin.ExperimentalUnsignedTypes::class, io.github.composefluent.winrt.runtime.InternalWinRTApi::class)")
        appendLine("package $packageName")
        val sdkPackage = framework.xamlKotlinNamespace
        var usesLocalValues = false
        fun emit(type: WinRTTypeDefinition, development: Boolean) {
            val name = type.qualifiedName
            val owner = xamlTypeClassId(name).asSingleFqName().asString()
            val baseName = type.baseTypeName ?: "System.Object"
            val base = xamlTypeClassId(baseName).asSingleFqName().asString()
            val registration = if (development) "registerWinUIXamlHotReloadAccessors" else "registerWinUIXamlProjectedTypeDefinition"
            appendLine("  io.github.composefluent.winrt.runtime.$registration(io.github.composefluent.winrt.runtime.WinUIXamlTypeDefinition(")
            appendLine("    type = $owner::class, name = ${literal(name)},")
            appendLine("    baseName = ${literal(baseName)}, baseType = $base::class,")
            type.customAttributes.firstOrNull { it.typeName == framework.xamlTypeName("Markup.ContentPropertyAttribute") }
                ?.namedArguments?.firstOrNull { it.name == "Name" }?.value?.stringValue?.let {
                    appendLine("    contentProperty = ${literal(it)},")
                }
            if (!development) appendLine("    activate = { $owner() },")
            else appendLine("    isWinRTComponent = false,")
            appendLine("    isBindable = false,")
            appendLine("    members = listOf(")
            val convert: (String, String) -> String = { value, target -> "kotlinWinUIXamlMemberValue<$target>($value)" }
            fun localValueSource(property: String): String? {
                if (!development) return null
                val declaring = closure.xamlDependencyPropertyOwner(type, property) ?: return null
                val declaringOwner = xamlTypeClassId(declaring.qualifiedName).asSingleFqName().asString()
                val accessor = (property + "Property").replaceFirstChar(Char::lowercase)
                usesLocalValues = true
                return "{ captureLocalValue(it as $sdkPackage.DependencyObject, requireNotNull($declaringOwner.`$accessor`)) }"
            }
            val inherited = definitions[type.baseTypeName]?.let { semantics.classMemberMergeDescriptor(it).mergedProperties }
                .orEmpty().associateBy { it.propertyName }
            for (member in semantics.classMemberMergeDescriptor(type).mergedProperties.filter { it.isPublic && !it.isPrivate && it.getterTarget != null }) {
                // The runtime walks base definitions. SDK inspection should not
                // duplicate the same inherited accessor on every derived class.
                if (development && inherited[member.propertyName]?.let {
                    it.getterTarget == member.getterTarget && it.setterTarget == member.setterTarget
                } == true) continue
                val ref = WinRTTypeRef.fromDisplayName(member.propertyTypeName)
                val property = WinUIXamlApplicationProperty(member.propertyName, ref, isReadOnly = member.setterTarget == null)
                // Match the projection's shared property nullability and collection mappings.
                val nullable = WinRTPropertyDefinition(member.propertyName, member.propertyTypeName)
                    .isNullablePropertyProjection(name, definitions)
                val kotlinType = xamlProjectedPropertySourceType(ref, specialTypes, semantics).let { if (nullable && !it.endsWith('?')) "$it?" else it }
                appendLine(xamlPropertyRegistrationSource(owner, property, kotlinType, convert,
                    accessorName = member.propertyName.replaceFirstChar(Char::lowercase),
                    localValueSource = localValueSource(member.propertyName),
                    isCollection = closure.mutableVectorElementType(ref, type.namespace, specialTypes) != null).prependIndent("      ") + ",")
            }
            if (development) {
                val staticTypes = closure.resolveRuntimeClass(type).activation.staticInterfaces.mapNotNull { it.definitionType }
                val methods = (type.methods.filter { it.isStatic } + staticTypes.flatMap { it.methods })
                    .distinctBy { it.name to it.parameters.map { p -> p.typeName } }
                val accessors = methods.map { method ->
                    val signature = WinUIXamlApplicationMethod(method.name, WinRTTypeRef.fromDisplayName(method.returnTypeName),
                        method.parameters.map { WinRTTypeRef.fromDisplayName(it.typeName) }, isStatic = true)
                    XamlStaticAccessor(signature, xamlProjectedPropertySourceType(signature.returnType, specialTypes, semantics),
                        signature.parameterTypes.map { xamlProjectedPropertySourceType(it, specialTypes, semantics) })
                }
                val properties = (type.properties.filter { it.isStatic } + staticTypes.flatMap { it.properties }).distinctBy { it.name }
                val schema = WinUIXamlApplicationTypeMembers(properties = properties.map {
                    WinUIXamlApplicationProperty(it.name, WinRTTypeRef.fromDisplayName(it.typeName), isStatic = true)
                })
                xamlAttachedRegistrationSources(owner, schema, accessors, convert,
                    accessorName = { it.replaceFirstChar(Char::lowercase) }, memberName = { "$name.$it" }, localValueSource = ::localValueSource).forEach {
                    appendLine(it.prependIndent("      ") + ",")
                }
            }
            appendLine("    )," )
            appendLine("  ))")
        }
        // Keep SDK-wide registration below JVM method limits. Each helper owns
        // one type, just as generated XamlTypeInfo owns its member table.
        types.forEachIndexed { index, type ->
            // Development accessors serve both JVM and Native sessions.
            appendLine("private fun ${register}_$index() {")
            emit(type, sdk(type))
            appendLine("}")
        }
        // Only the property lookup varies by member. Share the snapshot logic
        // and the two closure classes, never the captured value or its target.
        if (usesLocalValues) appendLine("""
            private fun captureLocalValue(target: $sdkPackage.DependencyObject, property: $sdkPackage.DependencyProperty): io.github.composefluent.winrt.runtime.WinUIXamlLocalValue {
              val previous = target.readLocalValue(property)
              val unset = previous == $sdkPackage.DependencyProperty.unsetValue
              return io.github.composefluent.winrt.runtime.WinUIXamlLocalValue(
                clear = { target.clearValue(property) },
                restore = { if (unset) target.clearValue(property) else target.setValue(property, previous) })
            }
        """.trimIndent())
        appendLine("@Suppress(\"UNUSED_EXPRESSION\")")
        appendLine("internal fun $register() {")
        // XAML creates SDK objects without a Kotlin constructor. Like Runtime2's
        // external type map, root their identity independently of development accessors.
        // Native's typed-use pass initializes generated Metadata; runtime-owned mappings
        // keep their existing registration without requiring a Metadata companion.
        types.filter(::sdk).forEach { type ->
            appendLine("  ${xamlTypeClassId(type.qualifiedName).asSingleFqName().asString()}::class")
        }
        types.forEachIndexed { index, type -> if (!sdk(type)) appendLine("  ${register}_$index()") }
        if (types.any(::sdk)) {
            appendLine("  if (io.github.composefluent.winrt.runtime.isWinUIXamlHotReloadEnabled()) {")
            types.forEachIndexed { index, type -> if (sdk(type)) appendLine("    ${register}_$index()") }
            appendLine("  }")
        }
        appendLine("}")
    })
    return "$packageName.$register"
}

/** Render the same mapped property shape as KotlinProjectionTypeResolver. */
internal fun xamlProjectedPropertySourceType(ref: WinRTTypeRef, specialTypes: WinRTMetadataSpecialTypeResolver, semantics: WinRTMetadataSemanticHelpers): String {
    val descriptor = specialTypes.resolveType(ref, "")
    val reference = descriptor as? WinRTReferenceTypeDescriptor
    if (reference?.kind == WinRTReferenceInterfaceKind.Reference)
        return xamlProjectedPropertySourceType(ref.typeArguments.single(), specialTypes, semantics).removeSuffix("?") + "?"
    val name = ref.qualifiedName ?: ref.typeName
    val source = (descriptor as? WinRTCollectionTypeDescriptor)?.kind?.kotlinProjectedName
        ?: xamlTypeClassId(name).asSingleFqName().asString()
    // CsWinRT maps TypeName to System.Type; the Kotlin projection owns
    // KClass<*>?, including nullable native TypeName values (Style.TargetType).
    val projectedType = isWinRTTypeTypeName(name)
    val args = if (projectedType) "<*>" else
        ref.typeArguments.takeIf { it.isNotEmpty() }?.joinToString(", ", "<", ">") { xamlProjectedPropertySourceType(it, specialTypes, semantics) }.orEmpty()
    return source + args + if (semantics.isNullableReferenceProjection(ref.typeName) || projectedType) "?" else ""
}
