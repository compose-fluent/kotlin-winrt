package io.github.composefluent.winrt.runtime

/**
 * Construction dispatch and markup loading are independent. A user hook can call
 * super.initializeComponent() more than once or fail after markup has loaded.
 * Neither guard retains the page or a bound method.
 */
class WinUIXamlLoadState {
    private var constructionStarted = false
    private var constructionFailure: Throwable? = null
    private var markupStarted = false
    private var markupFailure: Throwable? = null

    @InternalWinRTApi
    fun completeConstruction(component: WinUIXamlComponent) {
        if (constructionStarted) return checkPrevious(constructionFailure)
        constructionStarted = true
        try {
            component.initializeComponent()
        } catch (error: Throwable) {
            constructionFailure = error
            throw error
        }
    }

    @OptIn(InternalWinRTApi::class)
    fun load(action: () -> Unit) = loadMarkup(action)

    /** Inline the private page load call without materializing a callable reference. */
    @InternalWinRTApi
    inline fun loadMarkup(crossinline action: () -> Unit) {
        if (!beginMarkup()) return
        try {
            action()
        } catch (error: Throwable) {
            failMarkup(error)
            throw error
        }
    }

    @PublishedApi
    internal fun beginMarkup(): Boolean {
        if (markupStarted) {
            checkPrevious(markupFailure)
            return false
        }
        markupStarted = true
        return true
    }

    @PublishedApi
    internal fun failMarkup(error: Throwable) { markupFailure = error }

    private fun checkPrevious(failure: Throwable?) {
        if (failure != null) throw IllegalStateException("XAML component initialization previously failed", failure)
    }
}

fun <T : Any> requireXamlNamedElement(value: T?, page: String, element: String): T =
    requireNotNull(value) { "XAML element '$element' in '$page' has not been connected; call initializeComponent() first" }
