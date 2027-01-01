package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.compiler.XamlAttachedProperty
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition

internal fun KotlinProjectionRenderer.xamlExtensions(
    names: Set<String>,
    plans: List<KotlinTypeProjectionPlan>,
    demand: NativeInstanceMemberDemand?,
    staticMembers: Set<String>?,
): List<KotlinProjectionFile> = buildList {
    for (ns in XamlAttachedProperty.families) {
        if ("$ns.DependencyObject" !in names) continue
        val pkg = projectionClassNameForQualifiedName("$ns.DependencyObject").packageName
        val types = plans.filter { it.type.namespace.startsWith(ns) }.associateBy { it.type.qualifiedName }
        val methods = mutableMapOf<String, List<WinRTMethodDefinition>>()
        val attached = XamlAttachedProperty.properties.values.groupBy { it.packageSuffix }
        for ((suffix, properties) in attached) {
            val body = buildString {
                for (property in properties) {
                    val owner = "$ns.${property.owner}"
                    val receiver = "$ns.${property.receiver}"
                    if (receiver !in names || demand?.usesExtension(owner, property.name) == false) continue
                    val plan = types[owner] ?: continue
                    val accessors = methods.getOrPut(owner) {
                        mergedStaticMethods(plan, plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedStaticMethod))
                    }
                    val getter = accessors.firstOrNull {
                        it.name == "Get${property.member}" && it.parameters.singleOrNull()?.typeName == receiver
                    } ?: continue
                    if (accessors.none {
                        it.name == "Set${property.member}" && it.parameters.size == 2 &&
                            it.parameters[0].typeName == receiver && it.parameters[1].typeName == getter.returnTypeName
                    }) continue
                    if (getter.returnTypeName.startsWith("$ns.") && getter.returnTypeName !in names) continue
                    if (!retainsNativeStaticMember(staticMembers, owner, property.getter) ||
                        !retainsNativeStaticMember(staticMembers, owner, property.setter)) continue

                    val target = projectionClassNameForQualifiedName(owner)
                    val result = resolveValueTypeName(getter.returnTypeName)
                    // Native may split interface registration into a private identity object
                    // (e.g. ScrollViewer's IScrollAnchorProvider). Keep that out of inline ABI.
                    appendLine()
                    appendLine("public var $pkg.${property.receiver}.${property.name}: $result")
                    appendLine("  get() = $target.${property.getter}(this)")
                    appendLine("  set(value) { $target.${property.setter}(this, value) }")
                }
            }
            if (body.isNotEmpty()) add(xamlFile(pkg + suffix, "WinRTXamlAttachedProperties", body))
        }

        val dp = "$ns.DependencyProperty"
        if (listOf(dp, "$ns.PropertyMetadata", "$ns.PropertyChangedCallback", "$ns.DependencyPropertyChangedEventArgs")
                .all { it in names }) {
            val registration = buildString {
                for (attachedProperty in listOf(false, true)) {
                    val method = if (attachedProperty) "registerAttached" else "register"
                    if (demand?.usesExtension(dp, method) == false || !retainsNativeStaticMember(staticMembers, dp, method)) continue
                    val plan = types[dp] ?: continue
                    if (mergedStaticMethods(plan, plan.type.methods.filter(WinRTMethodDefinition::isOrdinaryProjectedStaticMethod))
                            .none { it.projectedMethodName() == method && it.parameters.size == 4 }) continue
                    val bound = if (attachedProperty) "Any" else "DependencyObject"
                    val receiver = if (attachedProperty) "DependencyObject" else "Owner"
                    val sender = if (attachedProperty) "checkNotNull(sender)" else "checkNotNull(sender).asWinRT<Owner>()"
                    // Projected companions are named Metadata. Null metadata is the
                    // documented null-default overload and needs no activation.
                    appendLine("""

                        @WinRTProjectionLookup
                        public inline fun <reified Owner : $bound, reified T : Any> DependencyProperty.Metadata.$method(
                          name: String,
                          defaultValue: T? = null,
                          noinline onChanged: ($receiver.(DependencyPropertyChangedEventArgs) -> Unit)? = null,
                        ): DependencyProperty {
                          val metadata = when {
                            onChanged != null -> PropertyMetadata(defaultValue, PropertyChangedCallback { sender, args ->
                              onChanged($sender, args)
                            })
                            defaultValue != null -> PropertyMetadata(defaultValue)
                            else -> null
                          }
                          return $method(name, T::class, Owner::class, metadata)
                        }
                    """.trimIndent())
                }
            }
            if (registration.isNotEmpty()) add(xamlFile(pkg, "WinRTXamlRegistration", """
                import io.github.composefluent.winrt.runtime.WinRTProjectionLookup
                import io.github.composefluent.winrt.runtime.asWinRT
            """.trimIndent() + "\n" + registration))
        }

        val dependencyObject = "$ns.DependencyObject"
        val dictionary = "$ns.ResourceDictionary"
        val canRead = "$ns.DependencyProperty" in names &&
            types[dependencyObject]?.type?.methods?.any { it.name == "GetValue" } == true &&
            demand?.retain(dependencyObject, "getValue") != false
        val canWrite = canRead && types.getValue(dependencyObject).type.methods.any { it.name == "SetValue" } &&
            demand?.retain(dependencyObject, "setValue") != false
        fun used(name: String) = demand?.usesExtension(dependencyObject, name) != false
        val helpers = buildString {
            if (canRead && used("getValueOrNull")) appendLine("""

                @WinRTProjectionLookup
                public inline fun <reified T : Any> DependencyObject.getValueOrNull(property: DependencyProperty): T? =
                  getValue(property)?.asWinRTOrNull<T>()
            """.trimIndent())
            if (canRead && used("getValueOrDefault")) appendLine("""

                @WinRTProjectionLookup
                public inline fun <reified T : Any> DependencyObject.getValueOrDefault(property: DependencyProperty, default: T): T =
                  getValueOrNull<T>(property) ?: default
            """.trimIndent())
            if (types[dictionary]?.mutableCollectionBindings?.isNotEmpty() == true &&
                demand?.usesExtension(dictionary, "getWinRTOrNull") != false) appendLine("""

                @WinRTProjectionLookup
                public inline fun <reified T : Any> ResourceDictionary.getWinRTOrNull(key: Any): T? =
                  this[key]?.asWinRTOrNull<T>()
            """.trimIndent())
            if (canWrite) for (nullable in listOf(false, true)) {
                val name = if (nullable) "nullableDependencyProperty" else "dependencyProperty"
                if (!used(name)) continue
                val type = if (nullable) "T?" else "T"
                val default = if (nullable) "" else ", default: T"
                val fallback = if (nullable) "" else " ?: default"
                appendLine("""

                    @WinRTProjectionLookup
                    public inline fun <reified T : Any> $name(
                      dp: DependencyProperty$default,
                    ): ReadWriteProperty<DependencyObject, $type> = object : ReadWriteProperty<DependencyObject, $type> {
                      override fun getValue(thisRef: DependencyObject, property: KProperty<*>): $type =
                        thisRef.getValueOrNull<T>(dp)$fallback

                      override fun setValue(thisRef: DependencyObject, property: KProperty<*>, value: $type) {
                        thisRef.setValue(dp, value)
                      }
                    }
                """.trimIndent())
            }
        }
        if (helpers.isNotEmpty()) add(xamlFile(pkg, "WinRTXamlValueExtensions", """
            import io.github.composefluent.winrt.runtime.WinRTProjectionLookup
            import io.github.composefluent.winrt.runtime.asWinRTOrNull
            import kotlin.properties.ReadWriteProperty
            import kotlin.reflect.KProperty
        """.trimIndent() + "\n" + helpers))
    }
}

private fun xamlFile(pkg: String, name: String, body: String) = KotlinProjectionFile(
    relativePath = "${pkg.replace('.', '/')}/$name.kt",
    packageName = pkg,
    contents = """
        @file:Suppress("$KOTLIN_WINRT_GENERATED_SUPPRESS_MARKER")
        @file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

        package $pkg
    """.trimIndent() + "\n\n" + body.trimStart(),
)
