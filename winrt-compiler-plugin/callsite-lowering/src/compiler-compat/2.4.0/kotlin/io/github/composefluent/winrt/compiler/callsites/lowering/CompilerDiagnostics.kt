@file:Suppress("DEPRECATION")

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation

fun IrPluginContext.reportWinRTError(message: String, location: CompilerMessageSourceLocation? = null) {
    messageCollector.report(CompilerMessageSeverity.ERROR, message, location)
}

fun IrPluginContext.reportWinRTWarning(message: String) {
    messageCollector.report(CompilerMessageSeverity.WARNING, message, null)
}
