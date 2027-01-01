// Copyright (c) Microsoft Corporation. Licensed under the MIT License.
package io.github.composefluent.winrt.gallery.helpers

import microsoft.ui.xaml.*

/** Gallery's host reads this attached property when a sample manages its own scrolling. */
internal object PageScrollBehaviorHelper {
    private val SuppressHostScrollingProperty: DependencyProperty =
        DependencyProperty.registerAttached<PageScrollBehaviorHelper, Boolean>("SuppressHostScrolling", false)
    fun GetSuppressHostScrolling(element: DependencyObject): Boolean = element.getValue(SuppressHostScrollingProperty) as Boolean
    fun SetSuppressHostScrolling(element: DependencyObject, value: Boolean) { element.setValue(SuppressHostScrollingProperty, value) }
}
