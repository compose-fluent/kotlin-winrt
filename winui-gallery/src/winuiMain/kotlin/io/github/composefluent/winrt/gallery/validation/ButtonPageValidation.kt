package io.github.composefluent.winrt.gallery.validation

import io.github.composefluent.winrt.gallery.*
import io.github.composefluent.winrt.gallery.basicinput.ButtonPage
import io.github.composefluent.winrt.runtime.asWinRT
import microsoft.ui.xaml.TextWrapping
import microsoft.ui.xaml.automation.peers.ButtonAutomationPeer
import microsoft.ui.xaml.automation.peers.ToggleButtonAutomationPeer
import microsoft.ui.xaml.controls.StackPanel
import microsoft.ui.xaml.controls.TextBlock
import microsoft.ui.xaml.controls.Image
import microsoft.ui.xaml.controls.Grid
// #if WINUI3
import microsoft.ui.xaml.controls.SelectorBar
// #else
import uwppackage.Segmented as SelectorBar
// #endif

internal fun ButtonPage.standardClickApplied(): Boolean =
    textOutput.text == "You clicked: Standard XAML button"

internal fun ButtonPage.disableStateApplied(disabled: Boolean): Boolean =
    disableButton.isChecked == disabled && standardButton.isEnabled == !disabled

internal fun validateButtonPage(page: ButtonPage) = with(page) {
    GalleryXamlValidation.onLoaded("Button", this, trigger = {
        ButtonAutomationPeer(standardButton).invoke()
        ButtonAutomationPeer(imageButton).invoke()
        ToggleButtonAutomationPeer(disableButton).toggle()
        textExample.sourcePresenter.isExpanded = true
    }, verify = {
        check(standardClickApplied())
        check(imageOutput.text == "You clicked: Image button")
        check(disableStateApplied(true))
        check(checkNotNull(content).asWinRT<StackPanel>().children.size == 4)
        check(accentButton.style != null && subtleButton.style != null)
        check(wrappedFirst.maxWidth == 240.0 && wrappedSecond.maxWidth == 240.0)
        check(checkNotNull(wrappedFirst.content).asWinRT<TextBlock>().textWrapping == TextWrapping.WrapWholeWords)
        check(checkNotNull(imageButton.content).asWinRT<Image>().source != null)
        check(textExample.sourcePresenter.content != null)
        check(checkNotNull(GalleryCodeCatalog.xamlDocument("Button")).source.contains("Click=\"onStandardClick\""))
        check(checkNotNull(GalleryCodeCatalog.document("Button", "", 0)).source.contains("private fun onStandardClick"))
        val textMarkup = checkNotNull(GalleryCodeCatalog.xamlDocument("Button", "A simple Button with text content.", 0)).source
        val imageMarkup = checkNotNull(GalleryCodeCatalog.xamlDocument("Button", "A Button with image content.", 1)).source
        check("imageButton" !in textMarkup && "<Page" !in textMarkup)
        check("Slices.png" in imageMarkup && "standardButton" !in imageMarkup)
        check("onImageClick" !in checkNotNull(GalleryCodeCatalog.document("Button", "", 0)).source)
        stylesExample.sourcePresenter.isExpanded = true
        val tabs = checkNotNull(stylesExample.sourcePresenter.content).asWinRT<Grid>().children[0]!!.asWinRT<SelectorBar>()
// #if WINUI3
        check(tabs.items.size == 1 && tabs.items[0]!!.text == "XAML")
// #else
        val items = checkNotNull(tabs.items)
        check(items.size == 1 && items[0]!!.asWinRT<uwppackage.SegmentedItem>().content == "XAML")
// #endif
    })
}
