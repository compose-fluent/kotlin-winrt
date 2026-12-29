@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

/** Development protocol, separate from XAMLC's compilation/declaration protocol. */
@InternalWinRTApi
object WinUIXamlHotReloadProtocol {
    const val VERSION = 18
    const val MAX_IMAGE_DIMENSION = 4096
    const val MAX_ARTBOARD_DIMENSION = 16384
    const val MAX_VISUAL_NODES = 65536
    const val VISUAL_PAGE_SIZE = 2048
    const val MAX_VISUAL_DEPTH = 128
    const val PREVIEW_POPUP_OPEN_KEY = "__KotlinWinRT_DesignPopupOpen_86220cb49a98480ca48340ca11d02704"
    const val PREVIEW_COMPONENT_KEY = "__KotlinWinRT_DesignComponent_86220cb49a98480ca48340ca11d02704"
    const val PREVIEW_CONNECTION_KEY = "__KotlinWinRT_DesignConnection_86220cb49a98480ca48340ca11d02704"
    const val PREVIEW_SOURCE_KEY = "__KotlinWinRT_DesignSource_86220cb49a98480ca48340ca11d02704"
    const val MAGIC = 0x4B585248
    const val SESSION_DIRECTORY = "KOTLIN_WINRT_HOT_RELOAD_DIRECTORY"
    const val PREVIEW_ARGUMENT = "--kotlin-winrt-xaml-preview"
    const val PREVIEW_ENVIRONMENT = "KOTLIN_WINRT_XAML_PREVIEW"
    const val PREVIEW_THEME_ENVIRONMENT = "KOTLIN_WINRT_XAML_PREVIEW_THEME"
    const val PREVIEW_THEME_ARGUMENT = "--kotlin-winrt-xaml-preview-theme="
    const val PREVIEW_CLASS = "KotlinWinRT.XamlPreview"
    const val APPLIED = 0
    const val REJECTED = 1
    const val UNAVAILABLE = 2
    const val RESTART_REQUIRED = 3
}
