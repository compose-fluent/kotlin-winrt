package io.github.composefluent.windows.toolkit.gradle

import java.nio.file.Files
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class RunWinAppHostExecutionTest {
    @Test fun devtools_attaches_to_the_started_host_with_the_hot_reload_session() {
        assumeTrue(isWindowsHost())
        val root = Files.createTempDirectory("winrt-devtools-launch-")
        val work = Files.createDirectory(root.resolve("work"))
        val session = root.resolve("hot reload session")
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = 'devtools-launch'")
        Files.writeString(root.resolve("build.gradle"), """
            plugins { id 'io.github.compose-fluent.windows-toolkit' apply false }
            tasks.register('launch', io.github.composefluent.windows.toolkit.gradle.RunWinAppHostTask) {
                hostExecutable.set(new File(System.getProperty('java.home'), 'bin/java.exe'))
                workingDirectory.set(layout.projectDirectory.dir('work'))
                args.set(['Application.java'])
                supportsXamlHotReload.set(true)
                nativeCompilerHome.set('fixture')
                noLaunch.set(false)
                detach.set(false)
                designPreview.set(false)
                winAppCliExecutable.set(file('fake-winapp.cmd').absolutePath)
                winAppCliCacheDirectory.set(layout.buildDirectory.dir('winapp-cache'))
            }
        """.trimIndent())
        Files.writeString(work.resolve("Application.java"), """
            import java.nio.file.Files;
            import java.nio.file.Path;
            class Application {
                public static void main(String[] args) throws Exception {
                    Files.writeString(Path.of("session.txt"), System.getenv("KOTLIN_WINRT_HOT_RELOAD_DIRECTORY"));
                    Files.writeString(Path.of("source.txt"), System.getenv("ENABLE_XAML_DIAGNOSTICS_SOURCE_INFO") + "|" + System.getenv("WINAPP_DEVTOOLS_SOURCE_ROOT"));
                    Files.move(Files.writeString(Path.of("pid.tmp"), Long.toString(ProcessHandle.current().pid())), Path.of("pid.txt"));
                    long deadline = System.nanoTime() + 30_000_000_000L;
                    while (!Files.exists(Path.of("attached.txt"))) {
                        if (System.nanoTime() > deadline) throw new IllegalStateException("DevTools did not attach");
                        Thread.sleep(100);
                    }
                }
            }
        """.trimIndent())
        Files.writeString(root.resolve("fake-winapp.cmd"), """
            @echo off
            if /I "%~1"=="--version" (
              echo ${WinAppCliDefaults.VERSION}
              exit /b 0
            )
            if /I "%~2"=="list" (
              if not "%~4"=="--json" exit /b 1
              if not "%~5"=="" exit /b 1
              if not exist work\pid.txt (
                echo {"apps":[]}
              ) else (
                for /f %%P in (work\pid.txt) do echo {"apps":[{"processId":%%P,"status":"available"}]}
              )
              exit /b 0
            )
            if /I "%~2"=="attach" (
              echo %*>work\attached.txt
              exit /b 0
            )
            if /I "%~1"=="perf" (
              >work\attached.txt echo %*
              echo {"captureId":"test-recording"}
              exit /b 0
            )
            exit /b 1
        """.trimIndent())

        val result = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
            .withArguments("launch", "--devtools=on", "--hot-reload-directory=$session",
                "--configuration-cache", "--offline", "--max-workers=1").build()

        val pid = Files.readString(work.resolve("pid.txt"))
        assertEquals(session.toString(), Files.readString(work.resolve("session.txt")))
        val attach = Files.readString(work.resolve("attached.txt"))
        assertTrue(attach, attach.startsWith("devtools attach --pid $pid "))
        assertTrue(attach, attach.trimEnd().endsWith("--overlay"))
        assertEquals("1|$root", Files.readString(work.resolve("source.txt")))
        Files.delete(work.resolve("pid.txt"))
        Files.delete(work.resolve("attached.txt"))
        val profile = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
            .withArguments("launch", "--profile-directory=traces", "--profile-duration-sec=3", "--profile-max-size-mib=8",
                "--hot-reload-directory=$session", "--offline", "--configuration-cache", "--max-workers=1").build()
        val profiledPid = Files.readString(work.resolve("pid.txt"))
        val perf = Files.readString(work.resolve("attached.txt"))
        assertTrue(perf, perf.startsWith("perf start --app $profiledPid --output "))
        assertTrue(perf, perf.contains(root.resolve("traces").toString()))
        assertTrue(perf, perf.contains("--duration-sec 3 --max-size-mib 8"))
        assertTrue(profile.output, profile.output.contains("test-recording"))
        assertTrue(result.output, result.output.contains("WinApp DevTools attached to PID $pid"))
    }

    @Test fun unchanged_host_runs_again_with_and_without_an_output_log() {
        val root = Files.createTempDirectory("winrt-repeat-launch-")
        Files.createDirectories(root.resolve("work"))
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = 'repeat-launch'")
        Files.writeString(root.resolve("build.gradle"), """
            plugins { id 'io.github.compose-fluent.windows-toolkit' apply false }
            ['launch', 'loggedLaunch'].each { taskName ->
                tasks.register(taskName, io.github.composefluent.windows.toolkit.gradle.RunWinAppHostTask) {
                    hostExecutable.set(new File(System.getProperty('java.home'), 'bin/java.exe'))
                    workingDirectory.set(layout.projectDirectory.dir('work'))
                    args.set(['-version'])
                    noLaunch.set(false)
                    detach.set(false)
                    designPreview.set(false)
                    if (taskName == 'loggedLaunch') outputLog.set(layout.projectDirectory.file('logs/application.log'))
                }
            }
        """.trimIndent())
        fun run() = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
            .withArguments("launch", "loggedLaunch", "--offline", "--max-workers=2", "--stacktrace").build()
        val first = run()
        val second = run()
        for (name in listOf(":launch", ":loggedLaunch")) {
            assertEquals(first.output, TaskOutcome.SUCCESS, first.task(name)?.outcome)
            assertEquals(second.output, TaskOutcome.SUCCESS, second.task(name)?.outcome)
        }
        assertTrue(Files.readString(root.resolve("logs/application.log")).contains("version"))
    }
}
