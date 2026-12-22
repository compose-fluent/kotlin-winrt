package io.github.composefluent.winrt.runtime

internal object ManagedReferenceHostSupport {
    fun <T> detachReference(
        createReference: () -> T,
        releaseManagedReference: () -> Unit,
    ): T {
        val reference = createReference()
        releaseManagedReference()
        return reference
    }
}
