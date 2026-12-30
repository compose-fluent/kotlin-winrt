package io.github.composefluent.winrt.ide.analysis

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.session.analyze as analyzeInContext
import org.jetbrains.kotlin.psi.KtElement

// The session entry point supplies a context parameter. Keep the session as
// receiver for the member extensions shared by the 262 and 263 Kotlin plugins.
internal inline fun <R> analyze(element: KtElement, action: KaSession.() -> R): R =
    analyzeInContext(element) { action(contextOf<KaSession>()) }
