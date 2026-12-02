package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.tasks.Internal
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import java.io.File
import javax.inject.Inject

@DisableCachingByDefault(because = "Changes the local Windows application registration.")
abstract class UnregisterWinAppDevelopmentTask @Inject constructor(execOperations: ExecOperations) : WinAppCliTask(execOperations) {
    // These files describe an existing registration. Cleanup must not build or launch them.
    @get:Internal
    abstract val stagedManifests: ConfigurableFileCollection

    init { arguments.convention(emptyList()) }

    override fun runCommands() {
        if (arguments.get().isNotEmpty()) {
            super.runCommands()
            return
        }
        val manifests = stagedManifests.files.filter(File::isFile)
        if (manifests.isEmpty()) logger.lifecycle("No staged development manifests found for $path.")
        for (manifest in manifests) {
            // WinApp trusts the manifest directory and its working directory.
            runCommand(listOf("unregister", "--manifest", manifest.absolutePath, "--json"), manifest.parentFile)
        }
    }
}
