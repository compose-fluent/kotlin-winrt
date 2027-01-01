package io.github.composefluent.winrt.compiler

/** Shared by projection generation and consumer discovery. Owners are relative to the XAML family. */
class XamlAttachedProperty private constructor(
    val name: String,
    val receiver: String,
    val owner: String,
    val member: String,
) {
    val packageSuffix = if (owner.startsWith("Controls.")) ".controls" else ""
    val getter = "get$member"
    val setter = "set$member"

    companion object {
        val families = listOf("Microsoft.UI.Xaml", "Windows.UI.Xaml")
        val properties = buildList {
            fun group(owner: String, receiver: String, prefix: String, vararg members: String) {
                for (member in members) add(XamlAttachedProperty(prefix + member, receiver, owner, member))
            }
            group("Controls.Grid", "FrameworkElement", "grid", "Row", "Column", "RowSpan", "ColumnSpan")
            group("Controls.Canvas", "UIElement", "canvas", "Left", "Top", "ZIndex")
            group("Automation.AutomationProperties", "DependencyObject", "automation", "Name", "HelpText", "HeadingLevel")
            add(XamlAttachedProperty("automationId", "DependencyObject", "Automation.AutomationProperties", "AutomationId"))
            add(XamlAttachedProperty("toolTip", "DependencyObject", "Controls.ToolTipService", "ToolTip"))
            group("Controls.ScrollViewer", "DependencyObject", "scrollViewer",
                "HorizontalScrollBarVisibility", "VerticalScrollBarVisibility", "HorizontalScrollMode", "VerticalScrollMode")
        }.associateBy { it.name }
    }
}
