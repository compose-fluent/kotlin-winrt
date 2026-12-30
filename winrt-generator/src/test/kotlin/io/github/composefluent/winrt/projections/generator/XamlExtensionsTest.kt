package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.runtime.Guid
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XamlExtensionsTest {
    @Test fun bothFamiliesRequireMatchingStaticAccessorsAndProjectedEnum() {
        for (ns in listOf("Windows.UI.Xaml", "Microsoft.UI.Xaml")) {
            val automation = "$ns.Automation"
            val obj = WinRTTypeDefinition(ns, "DependencyObject", WinRTTypeKind.RuntimeClass)
            val level = WinRTTypeDefinition("$automation.Peers", "AutomationHeadingLevel", WinRTTypeKind.Enum)
            val receiver = WinRTParameterDefinition("element", obj.qualifiedName)
            val value = WinRTParameterDefinition("value", level.qualifiedName)
            val get = WinRTMethodDefinition("GetHeadingLevel", level.qualifiedName, listOf(receiver), isStatic = true)
            val set = WinRTMethodDefinition("SetHeadingLevel", "Void", listOf(receiver, value), isStatic = true)
            fun files(vararg methods: WinRTMethodDefinition, includeLevel: Boolean = true): List<KotlinProjectionFile> {
                val statics = WinRTTypeDefinition(automation, "IStatics", WinRTTypeKind.Interface,
                    iid = Guid("22222222-2222-3333-4444-555555555555"), methods = methods.map { it.copy(isStatic = false) })
                val owner = WinRTTypeDefinition(automation, "AutomationProperties", WinRTTypeKind.RuntimeClass,
                    activation = WinRTActivationShape(staticInterfaceNames = listOf(statics.qualifiedName)))
                val model = modelOf(namespaceOf(ns, obj), namespaceOf(automation, owner, statics), namespaceOf(level.namespace, level))
                val plans = KotlinProjectionPlanner().declarations(model).types.filter { includeLevel || it.type.qualifiedName != level.qualifiedName }
                val renderer = KotlinProjectionRenderer()
                renderer.projectionTypesByQualifiedName = model.typesByQualifiedName
                return renderer.xamlExtensions(plans.mapTo(hashSetOf()) { it.type.qualifiedName }, plans, null, null)
            }
            assertTrue(files(get).isEmpty())
            assertTrue(files(get, set, includeLevel = false).isEmpty())
            assertTrue(files(get, set.copy(parameters = listOf(receiver, receiver))).isEmpty())
            files(get, set).single().contents.assertContainsAll("public var ${ns.lowercase()}.DependencyObject.automationHeadingLevel",
                "AutomationProperties.getHeadingLevel(this)", "AutomationProperties.setHeadingLevel(this, value)")
        }
    }

    @Test fun nativeSliceDoesNotPromoteDirectCallsToExtensions() {
        val ns = "Microsoft.UI.Xaml"
        val dp = WinRTTypeDefinition(ns, "DependencyProperty", WinRTTypeKind.RuntimeClass)
        val parameter = WinRTParameterDefinition("dp", dp.qualifiedName)
        val obj = WinRTTypeDefinition(ns, "DependencyObject", WinRTTypeKind.RuntimeClass, methods = listOf(
            WinRTMethodDefinition("GetValue", "Object", listOf(parameter)),
            WinRTMethodDefinition("SetValue", "Void", listOf(parameter, WinRTParameterDefinition("value", "Object"))),
        ))
        val model = modelIn(ns, dp, obj)
        val plans = KotlinProjectionPlanner().declarations(model).types
        fun files(vararg uses: String): List<KotlinProjectionFile> {
            val demand = NativeInstanceMemberDemand.create(model,
                uses.mapTo(hashSetOf()) { "${obj.qualifiedName}\t$it" }, emptySet(), emptySet())
            return KotlinProjectionRenderer().xamlExtensions(model.typesByQualifiedName.keys, plans, demand, emptySet())
        }
        assertTrue(files("getValue", "setValue").isEmpty())
        val read = files("getValue", "extension:getValueOrNull").single().contents
        assertFalse("setValue" in read || "getValueOrDefault" in read)
        val nullable = files("getValue", "setValue", "extension:getValueOrNull", "extension:nullableDependencyProperty")
            .single().contents
        nullable.assertContainsAll("getValueOrNull", "nullableDependencyProperty(", "thisRef.setValue(dp, value)")
        assertFalse(" dependencyProperty(" in nullable)
    }
}
