// Copyright (c) Microsoft Corporation. Licensed under the MIT License.
package io.github.composefluent.winrt.gallery.controls

import microsoft.ui.xaml.*
import microsoft.ui.xaml.controls.UserControl
import microsoft.ui.xaml.media.*
// #if WINUI3
import microsoft.ui.composition.systembackdrops.MicaKind
// #endif
import windows.applicationmodel.datatransfer.*

internal class ColorTile : UserControl() {
    private var ready = false
    var ColorName: String
        get() = getValue(ColorNameProperty) as? String ?: ""
        set(value) { setValue(ColorNameProperty, value) }
    var ColorExplanation: String
        get() = getValue(ColorExplanationProperty) as? String ?: ""
        set(value) { setValue(ColorExplanationProperty, value) }
    var ColorBrushName: String
        get() = getValue(ColorBrushNameProperty) as? String ?: ""
        set(value) { setValue(ColorBrushNameProperty, value) }
    var ShowSeparator: Boolean
        get() = getValue(ShowSeparatorProperty) as Boolean
        set(value) { setValue(ShowSeparatorProperty, value) }
    var Comment: Any?
        get() = getValue(CommentProperty)
        set(value) { setValue(CommentProperty, value) }
    var Backdrop: ColorTileBackdropKind
        get() = getValue(BackdropProperty) as ColorTileBackdropKind
        set(value) { setValue(BackdropProperty, value) }
    override fun initializeComponent() {
        super.initializeComponent()
        ready = true
        UpdateComment()
        ApplyBackdrop()
    }
    private fun UpdateComment() {
        if (ready) CommentHost.visibility = if (Comment == null) Visibility.Collapsed else Visibility.Visible
    }
    private fun ApplyBackdrop() {
        if (!ready) return
// #if WINUI3
        BackdropHost.systemBackdrop = when (Backdrop) {
            ColorTileBackdropKind.None -> null
            ColorTileBackdropKind.Acrylic -> DesktopAcrylicBackdrop()
            ColorTileBackdropKind.Mica -> MicaBackdrop().apply { kind = MicaKind.Base }
            ColorTileBackdropKind.MicaAlt -> MicaBackdrop().apply { kind = MicaKind.BaseAlt }
        }
        BackdropHost.visibility = if (Backdrop == ColorTileBackdropKind.None) Visibility.Collapsed else Visibility.Visible
// #else
        BackdropHost.visibility = if (Backdrop == ColorTileBackdropKind.Acrylic) Visibility.Visible else Visibility.Collapsed
// #endif
    }
    private fun CopyBrushNameButton_Click(sender: Any?, args: RoutedEventArgs?) {
        Clipboard.setContent(DataPackage().apply { setText(ColorBrushName) })
    }
    companion object {
        val ColorNameProperty: DependencyProperty = DependencyProperty.register<ColorTile, String>("ColorName", "")
        val ColorExplanationProperty: DependencyProperty = DependencyProperty.register<ColorTile, String>("ColorExplanation", "")
        val ColorBrushNameProperty: DependencyProperty = DependencyProperty.register<ColorTile, String>("ColorBrushName", "")
        val ShowSeparatorProperty: DependencyProperty = DependencyProperty.register<ColorTile, Boolean>("ShowSeparator", true)
        val CommentProperty: DependencyProperty = DependencyProperty.register<ColorTile, Any>("Comment") { UpdateComment() }
        val BackdropProperty: DependencyProperty = DependencyProperty.register<ColorTile, ColorTileBackdropKind>("Backdrop", ColorTileBackdropKind.None) { ApplyBackdrop() }
    }
}
