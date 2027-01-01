package io.github.composefluent.windows.toolkit.gradle

import kotlinx.serialization.json.*
import io.github.composefluent.winrt.metadata.WinRTNuGetPackageResolver
import org.gradle.api.logging.Logger
import java.io.File
import io.github.composefluent.winrt.runtime.XamlFramework

internal fun validateXamlCompilerFramework(manifest: JsonObject, framework: XamlFramework,
    metadataReferences: Iterable<File>, genXbf: File, windowsAppSdk: String?, windowsSdk: String?,
    logger: Logger? = null) {
    val compatibility = manifest["compatibility"]?.jsonObject
        ?: error("The Kotlin XamlCompiler package must declare framework compatibility.")
    val frameworks = compatibility["frameworks"]?.jsonArray?.map { it.jsonPrimitive.content } ?: listOf("winui")
    require(framework.name.lowercase() in frameworks) { "The selected XamlCompiler package does not support ${framework.name}." }
    if (framework == XamlFramework.WinUI) {
        validateXamlCompilerWinui(manifest, metadataReferences, genXbf, windowsAppSdk, logger)
        return
    }
    val arch = xamlArchDirectory(compatibility.getValue("genXbfHost").jsonPrimitive.content)
    require(File(genXbf, "$arch/GenXbf.dll").isFile) { "UWP XAML requires the Windows SDK's $arch GenXbf.dll." }
    require(!windowsSdk.isNullOrBlank()) { "UWP XAML requires a resolved Windows SDK version." }
    val tested = compatibility["windowsSdkVersions"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
    if (tested.isNotEmpty() && windowsSdk !in tested) {
        logger?.info("XamlCompiler {} was tested with UWP Windows SDK {}, using selected Windows SDK {} with its matching GenXbf.dll.",
            manifest["version"]?.jsonPrimitive?.content, tested, windowsSdk)
    }
}

internal fun findUWPGenXbfDirectory(metadataReferences: Iterable<File>, windowsSdk: String?, hostArch: String = xamlHostArch()): File {
    val arch = xamlArchDirectory(hostArch)
    val roots = metadataReferences.mapNotNull { reference ->
        generateSequence(reference.parentFile) { it.parentFile }
            .firstOrNull { it.name.equals("References", true) }?.parentFile
    }.distinct()
    fun locate(binRoots: Iterable<File>) = binRoots.flatMap { listOf(it.resolve("XamlCompiler"), it) }
        .firstOrNull { File(it, "$arch/GenXbf.dll").isFile }
    return locate(roots.mapNotNull { root -> windowsSdk?.let { root.resolve("bin/$it") } })
        ?: locate(listOfNotNull(findWindowsSdk(windowsSdk)?.binRoot?.toFile()))
        ?: error("The selected Windows SDK has no $arch GenXbf.dll; configure windows.xaml.genXbfDirectory with its bin/version/XamlCompiler directory.")
}

/** The selected WinUI NuGet package owns GenXbf and must pair with its own Microsoft.UI.Xaml.winmd. */
internal fun validateXamlCompilerWinui(manifest: JsonObject, metadataReferences: Iterable<File>, genXbf: File,
    windowsAppSdk: String?, logger: Logger? = null) {
    val compatibility = manifest["compatibility"]?.jsonObject
        ?: error("The Kotlin XamlCompiler package must declare WinUI compatibility.")
    val arch = xamlArchDirectory(compatibility.getValue("genXbfHost").jsonPrimitive.content)
    require(File(genXbf, "$arch/GenXbf.dll").isFile) {
        "Kotlin XamlCompiler requires the selected WinUI package's Windows $arch GenXbf.dll."
    }
    val winui = metadataReferences.filter { it.name.equals("Microsoft.UI.Xaml.winmd", true) }
        .distinctBy { it.toPath().toAbsolutePath().normalize().toString().lowercase() }.singleOrNull()
        ?: error("Kotlin XAML requires one resolved Microsoft.UI.Xaml.winmd reference.")
    val packageId = compatibility.getValue("winuiPackage").jsonPrimitive.content
    fun findPackageRoot(file: File) = generateSequence(file) { it.parentFile }
        .firstOrNull { it.isDirectory && it.listFiles()?.any { file -> file.extension.equals("nuspec", true) } == true }
    val packageRoot = findPackageRoot(winui.parentFile)
        ?: error("Cannot determine the selected WinUI NuGet package identity for $winui.")
    val identity = WinRTNuGetPackageResolver.packageIdentity(packageRoot.toPath())
    val selectedId = identity.packageId
    val selectedVersion = identity.version
    val genXbfIdentity = findPackageRoot(genXbf)?.let { WinRTNuGetPackageResolver.packageIdentity(it.toPath()) }
    require(genXbfIdentity == identity) {
        "GenXbf must come from $selectedId $selectedVersion, matching the selected WinUI metadata."
    }
    require(selectedId.equals(packageId, true)) {
        "XamlCompiler ${manifest["version"]?.jsonPrimitive?.content} requires $packageId metadata and GenXbf; found $selectedId $selectedVersion."
    }
    val testedAppSdk = compatibility["windowsAppSdk"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
    val testedWinui = compatibility["winuiVersions"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
    if ((windowsAppSdk != null && testedAppSdk.isNotEmpty() && windowsAppSdk !in testedAppSdk) ||
        (testedWinui.isNotEmpty() && selectedVersion !in testedWinui)) {
        logger?.info(
            "XamlCompiler {} was verified with Windows App SDK {} / {} {}; using selected Windows App SDK {} / {} {} with its matching GenXbf.dll.",
            manifest["version"]?.jsonPrimitive?.content, testedAppSdk, packageId, testedWinui,
            windowsAppSdk ?: "(unspecified)", selectedId, selectedVersion
        )
    }
}
