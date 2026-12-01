package io.github.composefluent.winrt.ide.project

import com.intellij.execution.configurations.GeneralCommandLine
import com.google.gson.JsonParser
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import io.github.composefluent.winrt.ide.gradle.WinRTModuleData
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path

@Service(Service.Level.PROJECT)
internal class WinAppClient(private val project: Project) {
    private val lock = Mutex()
    private val executables = mutableMapOf<String, Path>()

    private suspend fun executable(module: WinRTModuleData): Path = lock.withLock {
        executables[module.buildDirectory]?.takeIf(Files::isRegularFile)?.let { return it }
        val finished = CompletableDeferred<Boolean>()
        ApplicationManager.getApplication().invokeLater {
            if (project.isDisposed) finished.complete(false)
            else runCatching {
                WinRTGradleTasks.run(project, module, listOf("resolveWinAppCli"), "Resolve WinApp CLI",
                    onFinished = { finished.complete(it) })
            }.onFailure { finished.completeExceptionally(it) }
        }
        check(finished.await()) { "Gradle could not resolve WinApp CLI. See the Run output." }
        val path = Path.of(Files.readString(Path.of(module.buildDirectory, "kotlin-winrt/tools/winapp-cli.txt")).trim())
        check(path.isAbsolute && path.fileName.toString().endsWith(".exe", true) && Files.isRegularFile(path)) {
            "Gradle did not resolve a Windows executable."
        }
        executables[module.buildDirectory] = path
        path
    }

    suspend fun run(module: WinRTModuleData, arguments: List<String>, directory: Path = Path.of(module.projectDirectory),
        acceptedJsonError: String? = null): String =
        withContext(Dispatchers.IO) {
            val command = GeneralCommandLine(listOf(executable(module).toString()) + arguments)
                .withWorkDirectory(directory.toFile()).withCharset(Charsets.UTF_8)
            val handler = CapturingProcessHandler(command)
            try {
                val output = runInterruptible { handler.runProcess(60_000) }
                check(!output.isTimeout) { "WinApp timed out." }
                if (output.exitCode != 0) {
                    val error = runCatching { JsonParser.parseString(output.stdout).asJsonObject.getAsJsonObject("error") }.getOrNull()
                    check(acceptedJsonError != null && error?.get("token")?.asString == acceptedJsonError) {
                        error?.get("message")?.asString ?: (output.stderr + "\n" + output.stdout).trim().take(4000)
                    }
                }
                output.stdout.trim()
            } finally {
                if (!handler.isProcessTerminated) handler.destroyProcess()
            }
        }
}
