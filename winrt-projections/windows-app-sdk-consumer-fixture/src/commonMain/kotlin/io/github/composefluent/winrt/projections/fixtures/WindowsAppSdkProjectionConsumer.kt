package io.github.composefluent.winrt.projections.fixtures

import microsoft.ui.windowing.AppWindow
import microsoft.ui.xaml.controls.WebView2
import microsoft.web.webview2.core.CoreWebView2
import microsoft.windows.ai.machinelearning.CatalogModelInfo
import microsoft.windows.ai.text.ConversationItem
import microsoft.windows.applifecycle.AppInstance
import microsoft.windows.search.appcontentindex.AppContentIndexer
import microsoft.windows.widgets.providers.IWidgetProvider
import windows.foundation.Point

internal data class WindowsAppSdkProjectionConsumer(
    val appWindow: AppWindow,
    val webView: WebView2,
    val coreWebView: CoreWebView2,
    val appInstance: AppInstance,
    val widgetProvider: IWidgetProvider,
    val conversationItem: ConversationItem,
    val model: CatalogModelInfo,
    val indexer: AppContentIndexer,
    val point: Point,
)
