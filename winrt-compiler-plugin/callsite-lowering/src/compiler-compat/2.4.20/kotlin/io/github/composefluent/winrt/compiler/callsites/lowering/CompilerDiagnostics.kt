package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation
import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactoryToRendererMap
import org.jetbrains.kotlin.diagnostics.KtDiagnosticsContainer
import org.jetbrains.kotlin.diagnostics.errorWithoutSource
import org.jetbrains.kotlin.diagnostics.rendering.BaseSourcelessDiagnosticRendererFactory
import org.jetbrains.kotlin.diagnostics.warningWithoutSource

private object WinRTDiagnostics : KtDiagnosticsContainer() {
    val WINRT_ERROR by errorWithoutSource()
    val WINRT_WARNING by warningWithoutSource()

    override fun getRendererFactory(): BaseSourcelessDiagnosticRendererFactory = Messages

    private object Messages : BaseSourcelessDiagnosticRendererFactory() {
        override val MAP by KtDiagnosticFactoryToRendererMap("Kotlin/WinRT") { messages ->
            messages.put(WINRT_ERROR, MESSAGE_PLACEHOLDER)
            messages.put(WINRT_WARNING, MESSAGE_PLACEHOLDER)
        }
    }
}

fun IrPluginContext.reportWinRTError(message: String, location: CompilerMessageSourceLocation? = null) {
    diagnosticReporter.report(WinRTDiagnostics.WINRT_ERROR, message, location)
}

fun IrPluginContext.reportWinRTWarning(message: String) {
    diagnosticReporter.report(WinRTDiagnostics.WINRT_WARNING, message)
}
