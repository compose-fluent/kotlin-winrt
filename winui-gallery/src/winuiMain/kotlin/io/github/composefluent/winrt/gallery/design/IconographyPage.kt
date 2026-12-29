// Copyright (c) Microsoft Corporation. Licensed under the MIT License.
package io.github.composefluent.winrt.gallery.design

import io.github.composefluent.winrt.gallery.*
import io.github.composefluent.winrt.gallery.models.IconData
import io.github.composefluent.winrt.runtime.*
import kotlinx.coroutines.*
import microsoft.ui.xaml.*
import microsoft.ui.xaml.controls.*

@GalleryPage(route = "Iconography", title = "Iconography", group = "DesignItem", order = 2, glyph = "\uED58")
internal class IconographyPage : Page() {
    val FontSizes: List<Double> = listOf(16.0, 24.0, 32.0, 48.0)
    private val tasks = GalleryPageTasks(this)
    private val icons: List<IconData> by lazy { galleryIcons.map(::IconData) }
    private var filtered: List<IconData> = emptyList()
    private var searchJob: Job? = null
    private var searchGeneration = 0
    private var loadedIcons = false
    var SelectedItem: IconData?
        get() = getValue(SelectedItemProperty) as? IconData
        set(value) { setValue(SelectedItemProperty, value); value?.let(::SetSampleCodePresenterCode) }
    override fun initializeComponent() {
        super.initializeComponent()
// #if WINUI3
        // ItemsView needs a XamlRoot before its scroll presenter can arrange the icon grid.
        IconsItemsView.visibility = Visibility.Collapsed
        loaded.add { _, _ -> IconsItemsView.visibility = Visibility.Visible }
// #endif
        IconsItemsView.loaded.add(::IconsItemsView_Loaded)
    }
    private fun IconsItemsView_Loaded(sender: Any?, args: RoutedEventArgs?) {
        if (loadedIcons) return
        loadedIcons = true
        tasks.launch {
            filtered = withContext(Dispatchers.Default) { icons }
            IconsItemsView.itemsSource = filtered
            SelectedItem = filtered.firstOrNull()
// #if WINUI3
            if (filtered.isNotEmpty()) IconsItemsView.select(0)
// #else
            if (filtered.isNotEmpty()) IconsItemsView.selectedIndex = 0
// #endif
            SidePanel.visibility = Visibility.Visible
        }
    }
    private fun SetSampleCodePresenterCode(value: IconData) {
        XAMLCodePresenterFont.Code = "<FontIcon Glyph=\"${value.TextGlyph}\" />"
        CSharpCodePresenterFont.Code = "val icon = FontIcon().apply {\n    glyph = \"${value.CodeGlyph}\"\n}"
        XAMLCodePresenterSymbol.Code = value.SymbolName?.let { "<SymbolIcon Symbol=\"$it\" />" }.orEmpty()
        CSharpCodePresenterSymbol.Code = value.SymbolName?.let { "val icon = SymbolIcon(Symbol.$it)" }.orEmpty()
    }
    private fun SearchTextBox_TextChanged(sender: AutoSuggestBox?, args: AutoSuggestBoxTextChangedEventArgs?) = run { requireNotNull(sender); Filter(sender.text) }
    fun Filter(search: String) {
        IconsItemsView.itemsSource = null
        val generation = ++searchGeneration
        searchJob?.cancel()
        searchJob = tasks.launch {
            val terms = search.split(' ').filter(String::isNotEmpty)
            val result = withContext(Dispatchers.Default) {
                icons.filter { icon ->
                    ensureActive()
                    terms.all { term -> icon.Code.contains(term, true) || icon.Name.contains(term, true) || icon.Tags.any { it.contains(term, true) } }
                }
            }
            if (generation != searchGeneration) return@launch
            filtered = result
            IconsItemsView.itemsSource = result
// #if WINUI3
            if (result.isNotEmpty()) { SelectedItem = result.first(); IconsItemsView.select(0) }
// #else
            if (result.isNotEmpty()) { SelectedItem = result.first(); IconsItemsView.selectedIndex = 0 }
// #endif
            announce(IconsAutoSuggestBox, when (result.size) { 0 -> "No icons found."; 1 -> "1 icon found."; else -> "${result.size} icons found." }, "AutoSuggestBoxNumberIconsFoundId")
        }
    }
// #if WINUI3
    private fun IconsItemsView_SelectionChanged(sender: ItemsView?, args: ItemsViewSelectionChangedEventArgs?) { requireNotNull(sender);
        filtered.getOrNull(sender.currentItemIndex)?.let { SelectedItem = it }
    }
// #else
    private fun IconsItemsView_SelectionChanged(sender: Any?, args: SelectionChangedEventArgs?) {
        filtered.getOrNull(IconsItemsView.selectedIndex)?.let { SelectedItem = it }
    }
// #endif
// #if WINUI3
    private fun TagsItemsView_ItemInvoked(sender: ItemsView?, args: ItemsViewItemInvokedEventArgs?) { requireNotNull(args);
        (args.invokedItem as? String)?.let { IconsAutoSuggestBox.text = it }
    }
// #else
    private fun TagsItemsView_ItemInvoked(sender: Any?, args: ItemClickEventArgs?) {
        (args?.clickedItem as? String)?.let { IconsAutoSuggestBox.text = it }
    }
// #endif
    companion object {
        val SelectedItemProperty: DependencyProperty = DependencyProperty.register("SelectedItem", IconData::class, IconographyPage::class, PropertyMetadata(null))!!
    }
}
