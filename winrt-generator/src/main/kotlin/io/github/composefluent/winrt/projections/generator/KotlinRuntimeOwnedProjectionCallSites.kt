package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteCatalog
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteDeclaration

internal object KotlinRuntimeOwnedProjectionCallSites {
    val catalog: WinRTProjectionCallSiteCatalog by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val bytes = requireNotNull(javaClass.getResourceAsStream("/META-INF/winrt/projection-intrinsics.bin")) {
            "Missing runtime-owned WinRT projection call-site catalog"
        }.use { it.readBytes() }
        WinRTProjectionCallSiteCatalog.fromJvmClassFile(bytes)
    }

    fun declarationFor(
        plan: KotlinTypedProjectionCallSitePlan,
    ): WinRTProjectionCallSiteDeclaration? =
        catalog[plan.runtimeOwnedCatalogKey()]
}
