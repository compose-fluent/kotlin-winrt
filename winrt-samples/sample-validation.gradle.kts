import java.io.ByteArrayOutputStream
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

abstract class VerifyWinRTSampleIdentityTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val identityFile: RegularFileProperty

    @get:Input
    abstract val winuiEnabled: Property<Boolean>

    @get:Input
    abstract val windowsAppSdkVersion: Property<String>

    @TaskAction
    fun verify() {
        val identityJson = identityFile.get().asFile.readText()
        check("\"model\": \"application\"" in identityJson) {
            "Expected sample application identity JSON to use the application model."
        }
        check("winrt-projections" in identityJson) {
            "Expected sample application identity JSON to include the winrt-projections identity dependency."
        }
        check("winrt-runtime" !in identityJson) {
            "Runtime implementation dependencies must not be treated as Kotlin WinRT identity metadata."
        }
        if (!winuiEnabled.get()) {
            check("Microsoft.WindowsAppSDK" !in identityJson) {
                "WindowsAppSDK must not be declared when kotlinWinRT.samples.enableWinUI=false."
            }
        } else {
            val expectedPackage = "Microsoft.WindowsAppSDK@${windowsAppSdkVersion.get()}"
            check(expectedPackage in identityJson) {
                "Expected sample application identity JSON to include $expectedPackage."
            }
        }
    }
}

abstract class VerifyWinRTSampleRuntimeAssetsTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val runtimeAssetsDirectory: DirectoryProperty

    @TaskAction
    fun verify() {
        check(runtimeAssetsDirectory.get().asFile.resolve("SimpleMathComponent.dll").isFile) {
            "Expected SimpleMathComponent.dll to be staged as a local WinRT component runtime asset."
        }
    }
}

val sampleWinUIEnabled = providers.gradleProperty("kotlinWinRT.samples.enableWinUI")
    .map(String::toBooleanStrict)
    .orElse(true)
val sampleWindowsAppSdkVersion = providers.gradleProperty("kotlinWinRT.samples.windowsAppSdkVersion")
    .orElse("2.5.1")

val verifyWinRTSampleIdentity by tasks.registering(VerifyWinRTSampleIdentityTask::class) {
    group = "verification"
    description = "Verifies the sample application aggregates Kotlin WinRT identity metadata from projection dependencies."
    dependsOn("generateWinAppIdentityWinuiJvmMain")
    identityFile = layout.buildDirectory.file(
        "generated/kotlin-winrt/identity/variant-WinuiJvmMain/kotlin-winrt-application.json",
    )
    winuiEnabled = sampleWinUIEnabled
    windowsAppSdkVersion = sampleWindowsAppSdkVersion
}

val verifyWinRTSampleRuntimeAssets by tasks.registering(VerifyWinRTSampleRuntimeAssetsTask::class) {
    group = "verification"
    description = "Verifies the sample application stages local WinRT component runtime assets."
    runtimeAssetsDirectory = layout.dir(tasks.named("stageWindowsPackageRuntimeAssetsWinuiJvmMain")
        .map { it.outputs.files.singleFile })
}

val verifyWinRTSampleRun by tasks.registering {
    group = "verification"
    description = "Runs the sample application through the native Kotlin/WinRT host without opt-in native WinRT smoke tests."
    dependsOn("runWinAppHostWinuiJvmMain")
}

val verifyWinRTSampleMingwRun by tasks.registering {
    group = "verification"
    description = "Runs the sample application through the mingwX64 executable."
    dependsOn("runReleaseExecutableMingwX64")
}

val verifyWinRTSampleShimmer by tasks.registering(Exec::class) {
    group = "verification"
    description = "Checks loading and shutdown of a real Shimmer on the WinUI thread."
    dependsOn("stageWinAppPackageMingwX64MainReleaseExecutable")
    val release = tasks.named<Exec>("runReleaseExecutableMingwX64").get()
    workingDir(release.workingDir)
    executable(checkNotNull(release.executable))
    environment("kotlin.winrt.samples.runWinUISmoke", "true")
    environment("kotlin.winrt.samples.enableShimmerLoading", "true")
    environment("kotlin.winrt.samples.autoExitWinUI", "true")
    environment("kotlin.winrt.samples.autoShowMenuFlyout", "false")
    doFirst { (this as Exec).standardOutput = ByteArrayOutputStream() }
    doLast {
        val output = (this as Exec).standardOutput.toString()
        val started = output.indexOf("applied WinUIEssential Shimmer loading")
        val stopped = output.indexOf("stopped WinUIEssential Shimmer loading")
        check(started >= 0 && stopped > started) { "Expected Shimmer to start and stop before exit:\n$output" }
    }
}

val validateWinRTSampleIntegration by tasks.registering {
    group = "verification"
    description = "Runs the sample-specific identity, asset, and JVM/native smoke checks."
    dependsOn("verifyWinRTSampleMode")
    dependsOn(verifyWinRTSampleIdentity)
    dependsOn(verifyWinRTSampleRuntimeAssets)
    dependsOn(verifyWinRTSampleRun)
    dependsOn(verifyWinRTSampleMingwRun)
    if (sampleWinUIEnabled.get()) dependsOn(verifyWinRTSampleShimmer)
}
