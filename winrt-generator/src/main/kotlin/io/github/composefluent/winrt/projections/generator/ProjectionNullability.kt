package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.ParameterizedTypeName
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.TypeName
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTTypeRef

// Keep contracts on the projected member. A nullable ABI codec can serve required
// methods, nullable properties and Try methods returning the same interface.
internal fun KotlinProjectionRenderer.methodResult(
    owner: String,
    method: WinRTMethodDefinition,
    name: String = method.projectedKotlinReturnTypeName(),
): TypeName {
    val result = resolveMethodType(method, name)
    if (!result.isNullable || name.endsWith('?')) return result
    val member = method.projectedMethodName()
    if (member.startsWith("try") && member.getOrNull(3)?.isUpperCase() == true) return result
    val raw = name.substringBefore('<')
    val required = when {
        raw in asyncInterfaces -> true
        member == "register" || member == "registerAttached" ->
            raw in dependencyProperties && (owner == raw || owner == raw.removeSuffix("DependencyProperty") + "IDependencyPropertyStatics")
        member.startsWith("create") -> compositorOwner.matches(owner)
        member == "getElementVisual" -> elementPreviewOwner.matches(owner)
        else -> false
    }
    return if (required) result.copy(nullable = false) else result
}

private val asyncInterfaces = setOf(
    "Windows.Foundation.IAsyncAction", "Windows.Foundation.IAsyncOperation",
    "Windows.Foundation.IAsyncActionWithProgress", "Windows.Foundation.IAsyncOperationWithProgress",
)
private val dependencyProperties = setOf("Microsoft.UI.Xaml.DependencyProperty", "Windows.UI.Xaml.DependencyProperty")
private val compositorOwner = Regex("""(Microsoft|Windows)[.]UI[.]Composition[.](Compositor|ICompositor[0-9]*)""")
private val elementPreviewOwner = Regex("""(Microsoft|Windows)[.]UI[.]Xaml[.]Hosting[.](ElementCompositionPreview|IElementCompositionPreviewStatics)""")

internal fun isCreatingCompositor(owner: String, name: String): Boolean =
    (name == "Microsoft.UI.Composition.Compositor" || name == "Windows.UI.Composition.Compositor") &&
        (owner == name.removeSuffix("Compositor") + "CompositionObject" ||
            owner == name.removeSuffix("Compositor") + "ICompositionObject")

// Expander.cpp raises both events with nullptr. SwipeItems.cpp does the
// same for VectorChanged. Their handlers must be able to deliver that value.
private val optionalEventArgs = setOf(
    "Microsoft.UI.Xaml.Controls.ExpanderExpandingEventArgs",
    "Microsoft.UI.Xaml.Controls.ExpanderCollapsedEventArgs",
    "Windows.UI.Xaml.Controls.ExpanderExpandingEventArgs",
    "Windows.UI.Xaml.Controls.ExpanderCollapsedEventArgs",
    "Windows.Foundation.Collections.IVectorChangedEventArgs",
)

internal fun KotlinProjectionRenderer.isEventArgs(name: String): Boolean =
    name.endsWith("EventArgs") && name !in optionalEventArgs && when (projectionTypesByQualifiedName[name]?.kind) {
        WinRTTypeKind.RuntimeClass, WinRTTypeKind.Interface -> true
        else -> false
    }

internal fun String.isClosedEventHandler(): Boolean =
    startsWith("Windows.Foundation.TypedEventHandler<") || startsWith("Windows.Foundation.EventHandler<")

// WinMD uses both EventHandler<TArgs> (e.g. ScrollViewer.ViewChanging) and
// TypedEventHandler<TSender, TArgs>. Only specialize event declarations.
internal fun KotlinProjectionRenderer.eventType(name: String): TypeName {
    val handler = resolveTypeName(name)
    if (handler !is ParameterizedTypeName || !name.isClosedEventHandler()) return handler
    val args = WinRTTypeRef.fromDisplayName(name).typeArguments.lastOrNull() ?: return handler
    if (!isEventArgs(args.typeName)) return handler
    return handler.rawType.parameterizedBy(handler.typeArguments.dropLast(1) + handler.typeArguments.last().copy(nullable = false))
}

internal fun KotlinProjectionRenderer.requiresEventArgs(method: WinRTMethodDefinition): Boolean =
    method.parameters.size == 2 && isEventArgs(method.parameters[1].typeName)

internal fun KotlinProjectionRenderer.delegateParameter(method: WinRTMethodDefinition, index: Int): TypeName {
    val value = resolveValueTypeName(method.parameters[index].typeName)
    return if (index == 1 && requiresEventArgs(method)) value.copy(nullable = false) else value
}
