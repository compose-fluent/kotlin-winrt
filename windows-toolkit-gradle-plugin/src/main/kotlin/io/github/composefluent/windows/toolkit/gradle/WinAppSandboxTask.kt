package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.*
import org.gradle.api.tasks.options.Option
import org.gradle.work.DisableCachingByDefault
import java.nio.file.Files

@DisableCachingByDefault(because = "Operates on the current Windows Sandbox session.")
abstract class WinAppSandboxTask : DefaultTask() {
    @get:Input @get:Option(option = "action", description = "snapshot, push, pull, screenshot or record")
    abstract val operation: Property<String>
    @get:Input @get:Optional @get:Option(option = "local", description = "Local input or output path, relative to the module.")
    abstract val localPath: Property<String>
    @get:Input @get:Optional @get:Option(option = "guest", description = "Path relative to WinApp's guest work area.")
    abstract val guestPath: Property<String>
    @get:Input @get:Optional @get:Option(option = "expect-sandbox", description = "Use the sandbox with this provider GUID.")
    abstract val expectedSandbox: Property<String>
    @get:Input @get:Option(option = "seconds", description = "Duration of the desktop recording, in seconds.")
    abstract val seconds: Property<String>
    @get:Internal abstract val moduleDirectory: DirectoryProperty
    @get:Internal abstract val evidenceDirectory: DirectoryProperty
    @get:Nested abstract val winAppCli: WinAppSdkTools

    init { operation.convention("snapshot"); seconds.convention("10") }

    @TaskAction fun run() {
        val action = operation.get()
        val base = moduleDirectory.get().asFile.toPath()
        val local = localPath.orNull?.let { base.resolve(it).normalize().toAbsolutePath() }
        val guest = guestPath.orNull
        val args = mutableListOf("target", action, "sandbox")
        when (action) {
            "push", "pull" -> {
                require(local != null && !guest.isNullOrBlank()) { "Supply --local and --guest for $action." }
                if (action == "push") {
                    require(Files.exists(local)) { "No input at $local" }
                    args.addAll(listOf(local.toString(), guest))
                } else args.addAll(listOf(guest, local.toString()))
            }
            "screenshot", "record" -> {
                val ext = if (action == "record") "mp4" else "png"
                val output = local ?: evidenceDirectory.get().asFile.toPath().resolve("sandbox-${java.util.UUID.randomUUID()}.$ext")
                Files.createDirectories(output.parent)
                args.addAll(listOf("--output", output.toString()))
                if (action == "record") {
                    val duration = seconds.get().toInt()
                    require(duration > 0) { "--seconds must be positive." }
                    args.addAll(listOf("--duration-sec", duration.toString()))
                }
            }
            "snapshot" -> Unit
            else -> error("Unknown sandbox action: $action")
        }
        expectedSandbox.orNull?.let { args.addAll(listOf("--expect-sandbox", it)) }
        args.add("--json")
        logger.lifecycle(winAppCli.cliSupport(logger).run(args, base, description = "$action in Windows Sandbox").output.trim())
    }
}
