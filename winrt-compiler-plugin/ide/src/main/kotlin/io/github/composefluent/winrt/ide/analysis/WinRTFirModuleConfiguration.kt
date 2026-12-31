package io.github.composefluent.winrt.ide.analysis

import com.intellij.facet.FacetManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import io.github.composefluent.winrt.ide.gradle.WinRTModuleData
import io.github.composefluent.winrt.ide.project.winRTSourcePath
import org.jetbrains.kotlin.cli.common.arguments.copyBean
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinCompilerSettingsListener
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import java.nio.file.Path

/** Shared KMP source sets have their own IDE facets. Cast checks apply even
 * without a Windows minimum or an XAML declaration input.
 */
internal object WinRTFirModuleConfiguration {
    private const val OPTION = "plugin:io.github.composefluent.winrt.compiler:"
    private const val DECLARATIONS = "${OPTION}xamlDeclarations="
    private const val MINIMUM = "${OPTION}minWindowsVersion="

    fun configure(project: Project, models: List<WinRTModuleData>) {
        val adapter = winRTFirAdapterJar()?.toString() ?: return
        val modules = ModuleManager.getInstance(project).modules
        var changed = false
        modules.filterNot { it.isDisposed }.forEach { module ->
            val facet = KotlinFacet.get(module) ?: return@forEach
            val roots = ModuleRootManager.getInstance(module).sourceRoots
            val compilation = models.flatMap { it.xamlCompilations }.filter { candidate ->
                roots.any { root -> candidate.sourceRoots.any { source -> sameRoot(root.path, source) } }
            }.sortedBy { it.taskName }.firstOrNull()
            val sourceSets = models.flatMap { it.sourceSets }.filter { set ->
                set.kotlinRoots.any { source -> roots.any { sameRoot(it.path, source) } }
            }
            if (sourceSets.isEmpty() && compilation == null) return@forEach
            val minimum = sourceSets.firstOrNull { !it.compilerMinimumWindowsVersion.isNullOrBlank() }
                ?.compilerMinimumWindowsVersion
            val settings = facet.configuration.settings
            val original = settings.compilerArguments ?: return@forEach
            // A target facet already supplied by KGP keeps its build options and
            // original jar; the bundled provider substitutes only its frontend.
            val paths = original.pluginClasspaths.orEmpty().toList()
            val updatedPaths = if (paths.any { Path.of(it).fileName.toString().contains("winrt-compiler-plugin") ||
                    Path.of(it).fileName.toString() == "kotlin-winrt-ide-fir.jar" }) paths else paths + adapter
            val options = original.pluginOptions.orEmpty().toList()
            if ("${OPTION}isolatedProjection=true" in options) return@forEach
            val updatedOptions = options.filterNot {
                (compilation != null && it.startsWith(DECLARATIONS)) || (minimum != null && it.startsWith(MINIMUM))
            } + listOfNotNull(compilation?.let { DECLARATIONS + it.declarationsFile }, minimum?.let { MINIMUM + it })
            if (paths == updatedPaths && options == updatedOptions) return@forEach
            val updated = copyBean(original).apply {
                pluginClasspaths = updatedPaths.toTypedArray()
                pluginOptions = updatedOptions.toTypedArray()
            }
            settings.compilerArguments = updated
            settings.updateMergedArguments()
            FacetManager.getInstance(module).facetConfigurationChanged(facet)
            changed = true
        }
        if (changed) project.messageBus.syncPublisher(KotlinCompilerSettingsListener.TOPIC).settingsChanged(null, models)
    }

    fun restore(project: Project, models: List<WinRTModuleData>) {
        ApplicationManager.getApplication().invokeLater {
            if (!project.isDisposed && project.service<io.github.composefluent.winrt.ide.project.WinRTProjectService>().modules.value == models)
                ApplicationManager.getApplication().runWriteAction { configure(project, models) }
        }
    }

    private fun sameRoot(left: String, right: String) = runCatching {
        winRTSourcePath(Path.of(left)) == winRTSourcePath(Path.of(right))
    }.getOrDefault(false)
}
