package io.github.composefluent.winrt.compiler.platform

import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactoryToRendererMap
import org.jetbrains.kotlin.diagnostics.KtDiagnosticsContainer
import org.jetbrains.kotlin.diagnostics.rendering.BaseDiagnosticRendererFactory
import org.jetbrains.kotlin.diagnostics.rendering.CommonRenderers
import org.jetbrains.kotlin.diagnostics.warning1
import org.jetbrains.kotlin.diagnostics.warning2
import org.jetbrains.kotlin.diagnostics.warning3
import org.jetbrains.kotlin.diagnostics.warning4
import org.jetbrains.kotlin.psi.KtElement

internal object WindowsPlatformDiagnostics : KtDiagnosticsContainer() {
    // K2 binds the renderer to the factory when the delegate is initialized.
    override fun getRendererFactory(): BaseDiagnosticRendererFactory = Messages

    private object Messages : BaseDiagnosticRendererFactory() {
        override val MAP by KtDiagnosticFactoryToRendererMap("WinRT") {
            it.put(WINRT_DISABLED_FEATURE, "Windows feature {0} is {1}. Check feature availability before use.",
                CommonRenderers.STRING, CommonRenderers.STRING)
            it.put(WINRT_OUT_OF_RANGE, "WinRT argument {0} is outside the allowed range {1}.",
                CommonRenderers.STRING, CommonRenderers.STRING)
            it.put(WINRT_NON_MARSHALABLE_THREAD_CROSSING,
                "Apartment-bound WinRT value {0} cannot be marshaled to a background thread.", CommonRenderers.STRING)
            it.put(WINRT_UNSUPPORTED_VARIANT_VALUE,
                "{0} is not a WinRT runtime value or a PropertyValue-boxable type.", CommonRenderers.STRING)
            it.put(WINRT_STA_ACTIVATION, "Activate {0} on an STA thread outside this MTA scope.", CommonRenderers.STRING)
            it.put(WINRT_DESKTOP_ONLY, "Desktop-only WinRT type {0} is unavailable to UWP applications.", CommonRenderers.STRING)
            it.put(WINRT_UNSAFE_PROJECTION_CAST,
                "WinRT cast to {0} using ''{1}'' is not projection-safe; use WinRT projection cast helpers instead.",
                CommonRenderers.STRING, CommonRenderers.STRING, CommonRenderers.EMPTY)
            it.put(WINRT_API_REQUIRES_HIGHER_WINDOWS_VERSION,
                "WinRT API ''{0}'' requires Windows {1} (minimum configured Windows version is {2}). " +
                    "Guard with ApiInformation or annotate the enclosing declaration with @WinRTSupportedOSPlatform(\"windows{1}\").",
                CommonRenderers.STRING, CommonRenderers.STRING, CommonRenderers.STRING, CommonRenderers.EMPTY)
        }
    }

    // Use only Analysis API portable parameters across the IDE compiler plugin classloader.
    val WINRT_DISABLED_FEATURE by warning2<KtElement, String, String>()
    val WINRT_OUT_OF_RANGE by warning2<KtElement, String, String>()
    val WINRT_NON_MARSHALABLE_THREAD_CROSSING by warning1<KtElement, String>()
    val WINRT_UNSUPPORTED_VARIANT_VALUE by warning1<KtElement, String>()
    val WINRT_STA_ACTIVATION by warning1<KtElement, String>()
    val WINRT_DESKTOP_ONLY by warning1<KtElement, String>()
    val WINRT_UNSAFE_PROJECTION_CAST by warning3<KtElement, String, String, Boolean>()
    val WINRT_API_REQUIRES_HIGHER_WINDOWS_VERSION by warning4<KtElement, String, String, String, List<String>>()
}
