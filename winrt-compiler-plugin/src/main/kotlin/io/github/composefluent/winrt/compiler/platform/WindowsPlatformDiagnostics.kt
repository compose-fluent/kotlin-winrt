package io.github.composefluent.winrt.compiler.platform

import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactoryToRendererMap
import org.jetbrains.kotlin.diagnostics.KtDiagnosticsContainer
import org.jetbrains.kotlin.diagnostics.rendering.BaseDiagnosticRendererFactory
import org.jetbrains.kotlin.diagnostics.rendering.CommonRenderers
import org.jetbrains.kotlin.diagnostics.warning3
import org.jetbrains.kotlin.diagnostics.warning4
import org.jetbrains.kotlin.psi.KtElement

internal object WindowsPlatformDiagnostics : KtDiagnosticsContainer() {
    // K2 binds the renderer to the factory when the delegate is initialized.
    override fun getRendererFactory(): BaseDiagnosticRendererFactory = Messages

    private object Messages : BaseDiagnosticRendererFactory() {
        override val MAP by KtDiagnosticFactoryToRendererMap("WinRT") {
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
    val WINRT_UNSAFE_PROJECTION_CAST by warning3<KtElement, String, String, Boolean>()
    val WINRT_API_REQUIRES_HIGHER_WINDOWS_VERSION by warning4<KtElement, String, String, String, List<String>>()
}
