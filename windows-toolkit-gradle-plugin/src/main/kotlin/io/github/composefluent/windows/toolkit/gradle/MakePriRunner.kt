package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.GradleException
import org.gradle.api.logging.Logger
import java.io.IOException
import java.nio.file.Path

internal fun interface MakePriRunner {
    fun run(arguments: List<String>, workingDirectory: Path, description: String): Boolean

    companion object {
        fun resolve(
            sdkTools: WinAppSdkTools,
            configuredExecutable: String,
            windowsSdkVersion: String,
            runtimeIdentifier: String,
            registryRoots: List<String>,
            logger: Logger,
        ): MakePriRunner? {
            if (configuredExecutable.isBlank()) {
                val winApp = sdkTools.resolve("makepri", logger)
                if (winApp != null) {
                    return MakePriRunner { arguments, _, description ->
                        try {
                            winApp.run(listOf("tool", "makepri") + arguments, description)
                            true
                        } catch (error: GradleException) {
                            logger.warn(error.message.orEmpty())
                            false
                        }
                    }
                }
            }
            return ProjectPriToolResolver.makePriExecutable(
                configuredExecutable, windowsSdkVersion, runtimeIdentifier, registryRoots.orNullIfEmpty(),
            )?.let { executable -> usingExecutable(executable, logger) }
        }

        fun usingExecutable(executable: Path, logger: Logger): MakePriRunner = MakePriRunner { arguments, directory, description ->
            val process = try {
                ProcessBuilder(listOf(executable.toString()) + arguments)
                    .directory(directory.toFile())
                    .redirectErrorStream(true)
                    .start()
            } catch (exception: IOException) {
                logger.warn("Skipping application PRI generation because makepri could not be started for $description: ${exception.message}")
                return@MakePriRunner false
            }
            val output = decodeProcessOutput(process.inputStream.readBytes())
            val exitCode = process.waitFor()
            if (exitCode != 0) {
                logger.warn("Skipping application PRI generation after makepri failed to $description with exit code $exitCode:\n$output")
            }
            exitCode == 0
        }

        private fun decodeProcessOutput(bytes: ByteArray): String {
            if (bytes.size >= 4 && bytes[1] == 0.toByte() && bytes[3] == 0.toByte()) {
                return bytes.toString(Charsets.UTF_16LE)
            }
            return bytes.toString(Charsets.UTF_8)
        }
    }
}
