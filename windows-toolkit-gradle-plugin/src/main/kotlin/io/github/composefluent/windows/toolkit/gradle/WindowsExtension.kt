package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.runtime.XamlFramework
import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.Named
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Nested
import java.nio.file.Path
import javax.inject.Inject

private const val DEFAULT_XAML_COMPILER_VERSION = "0.1.0-preview.8"
private val xamlCompilerChecksums = mapOf(
    (XamlFramework.WinUI to "win-x64") to "f4fbd1eb41a651fdc091c53167034d81f0c4143f7e22c6ba268dbdb9164ba177",
    (XamlFramework.UWP to "win-x64") to "964d67b6db8fb2b489b0e74ddfeeb879798ddf5cdd6bd44a9b1c796a39699845",
    (XamlFramework.WinUI to "win-arm64") to "b6b29be988aa915255fd3e8d84e33217b0ca7b13d50cd12b1d96c9d1812d97ed",
    (XamlFramework.UWP to "win-arm64") to "1b3d3bdf1ee85b579a60423b43eabff4a56ed7b9aa319d4ec769134c3e2f11c3",
)

internal fun xamlHostArch(arch: String = System.getProperty("os.arch")) =
    if (arch.lowercase() in setOf("aarch64", "arm64")) "win-arm64" else "win-x64"

internal fun xamlArchDirectory(host: String): String = when (host) {
    "win-x64" -> "x64"
    "win-arm64" -> "arm64"
    else -> error("Expected windows.xaml.hostArch to be win-x64 or win-arm64, got $host")
}

typealias NamedNuGetPackageContainer = NamedDomainObjectContainer<KotlinWinRTNuGetPackage>

interface PackageReferencesConfiguration {
    val includeNamespaces: ListProperty<String>
    val includeTypes: ListProperty<String>
    val excludeNamespaces: ListProperty<String>
    val excludeTypes: ListProperty<String>
    val additionExcludeNamespaces: ListProperty<String>
    val metadataInputs: ListProperty<String>
    val windowsSdkDeclared: Property<Boolean>
    val windowsSdkVersion: Property<String>
    val includeWindowsSdkExtensions: Property<Boolean>
    val generateWindowsSdkProjection: Property<Boolean>
    val restoreNuGetPackages: Property<Boolean>
    val nugetConfigFile: RegularFileProperty
    val nugetConfigDirectory: DirectoryProperty
    val nugetPackages: NamedNuGetPackageContainer

    /** Uses NuGet's normal hierarchy from the selected file's directory and its ancestors. */
    fun nugetConfig(input: Any)

    fun namespace(name: String)

    fun type(name: String)

    fun excludeNamespace(name: String)

    fun excludeType(name: String)

    fun excludeAdditionNamespace(name: String)

    fun winmd(input: Any)

    fun windowsSdk(
        version: String? = null,
        includeExtensions: Boolean = false,
        generateProjection: Boolean = false,
    )

    fun nugetPackage(packageId: String, version: String)

    fun nugetPackage(packageId: String, version: String, action: Action<in KotlinWinRTNuGetPackage>)

    fun nugetPackage(packageId: String, action: Action<in KotlinWinRTNuGetPackage>)
}

abstract class PackageReferencesConfigurationSupport @Inject constructor(
    objects: ObjectFactory,
    private val project: Project,
) : PackageReferencesConfiguration {
    override val includeNamespaces: ListProperty<String> = objects.listProperty(String::class.java).convention(emptyList())
    override val includeTypes: ListProperty<String> = objects.listProperty(String::class.java).convention(emptyList())
    // Compiler-discovered roots affect generation, but do not declare a local projection owner.
    // Keeping them separate also prevents source discovery from deciding its own source roots.
    internal val compilerRequiredTypes: ListProperty<String> = objects.listProperty(String::class.java).convention(emptyList())
    internal val effectiveIncludeTypes = includeTypes.zip(compilerRequiredTypes) { declared, required ->
        (declared + required).distinct()
    }
    override val excludeNamespaces: ListProperty<String> = objects.listProperty(String::class.java).convention(emptyList())
    override val excludeTypes: ListProperty<String> = objects.listProperty(String::class.java).convention(emptyList())
    override val additionExcludeNamespaces: ListProperty<String> = objects.listProperty(String::class.java).convention(emptyList())
    override val metadataInputs: ListProperty<String> = objects.listProperty(String::class.java).convention(emptyList())
    override val windowsSdkDeclared: Property<Boolean> = objects.property(Boolean::class.java).convention(false)
    override val windowsSdkVersion: Property<String> = objects.property(String::class.java)
    override val includeWindowsSdkExtensions: Property<Boolean> = objects.property(Boolean::class.java).convention(false)
    override val generateWindowsSdkProjection: Property<Boolean> =
        objects.property(Boolean::class.java).convention(false)
    override val restoreNuGetPackages: Property<Boolean> = objects.property(Boolean::class.java).convention(true)
    override val nugetConfigFile: RegularFileProperty = objects.fileProperty()
    override val nugetConfigDirectory: DirectoryProperty = objects.directoryProperty()

    @get:Nested
    override val nugetPackages: NamedNuGetPackageContainer =
        objects.domainObjectContainer(KotlinWinRTNuGetPackage::class.java) { name ->
            objects.newInstance(KotlinWinRTNuGetPackage::class.java, name).also { nugetPackage ->
                nugetPackage.generateProjectionProperty.convention(true)
            }
        }

    override fun namespace(name: String) {
        includeNamespaces.add(name)
    }

    override fun type(name: String) {
        includeTypes.add(name)
    }

    override fun excludeNamespace(name: String) {
        excludeNamespaces.add(name)
    }

    override fun excludeType(name: String) {
        excludeTypes.add(name)
    }

    override fun excludeAdditionNamespace(name: String) {
        additionExcludeNamespaces.add(name)
    }

    override fun winmd(input: Any) {
        metadataInputs.add(input.toString())
    }

    override fun nugetConfig(input: Any) {
        nugetConfigFile.set(project.file(input))
        nugetConfigDirectory.set(project.layout.dir(nugetConfigFile.map { file -> file.asFile.parentFile }))
    }

    override fun windowsSdk(
        version: String?,
        includeExtensions: Boolean,
        generateProjection: Boolean,
    ) {
        windowsSdkDeclared.set(true)
        version?.let(windowsSdkVersion::set)
        includeWindowsSdkExtensions.set(includeExtensions)
        generateWindowsSdkProjection.set(generateProjection)
    }

    override fun nugetPackage(packageId: String, version: String) {
        val versionValue = version
        nugetPackages.create(packageId, Action<KotlinWinRTNuGetPackage> { nugetPackage ->
            nugetPackage.version.set(versionValue)
        })
    }

    override fun nugetPackage(
        packageId: String,
        version: String,
        action: Action<in KotlinWinRTNuGetPackage>,
    ) {
        val versionValue = version
        nugetPackages.create(packageId, Action<KotlinWinRTNuGetPackage> { nugetPackage ->
            nugetPackage.version.set(versionValue)
            action.execute(nugetPackage)
        })
    }

    override fun nugetPackage(packageId: String, action: Action<in KotlinWinRTNuGetPackage>) {
        nugetPackages.create(packageId, action)
    }

}

abstract class WindowsShrinkConfiguration {
    /** JVM producers use direct class literals by default. Set to "shrinkable" for name-based registration. */
    abstract val registrationMode: Property<String>
    /** JVM binary names used only by dynamically loaded markup. */
    abstract val keepTypes: org.gradle.api.provider.SetProperty<String>
    /** Kotlin package names, including their subpackages. */
    abstract val keepNamespaces: org.gradle.api.provider.SetProperty<String>
    abstract val preserveAllXamlControls: Property<Boolean>
}

abstract class WindowsExtension @Inject constructor(
    objects: ObjectFactory,
    private val project: Project,
) {
    @get:Nested
    val shrink = objects.newInstance(WindowsShrinkConfiguration::class.java).apply {
        registrationMode.convention(project.providers.gradleProperty("kotlinWinRT.projectionRegistrationMode").orElse("direct"))
        preserveAllXamlControls.convention(false)
    }

    fun shrink(action: Action<in WindowsShrinkConfiguration>) = action.execute(shrink)

    /** WinMD, Windows SDK metadata, projection filters and NuGet restore inputs. */
    @get:Nested
    val packageReferences: PackageReferencesConfigurationSupport =
        objects.newInstance(PackageReferencesConfigurationSupport::class.java, project)

    /** Shared CLI control used by package restore and Windows application packaging. */
    val winAppCliExecutable: Property<String> = objects.property(String::class.java).convention("winapp")
    /** NuGet SDK toolchain revision, independent of the Windows API and OS version numbers. */
    val windowsSdkToolsVersion: Property<String> = objects.property(String::class.java)
        .convention(WinAppConfigurationDefaults.WINDOWS_SDK_TOOLS_VERSION)

    val applicationEnabled: Property<Boolean> = objects.property(Boolean::class.java).convention(false)

    internal val generatedSourceRoots = objects.listProperty(Path::class.java)

    /** The forked compiler package; local overrides use the same versioned protocol. */
    @get:Nested
    val xaml: WinUIXamlConfiguration = objects.newInstance(WinUIXamlConfiguration::class.java).apply {
        framework.convention(project.provider {
            if (application.applicationModel.get() == WindowsApplicationModel.UWP)
                io.github.composefluent.winrt.runtime.XamlFramework.UWP
            else io.github.composefluent.winrt.runtime.XamlFramework.WinUI
        })
        val projectDirectory = project.layout.projectDirectory
        compilerDirectory.convention(project.providers.gradleProperty("kotlinWinRT.xaml.compilerDirectory").map { projectDirectory.dir(it) })
        genXbfDirectory.convention(project.providers.gradleProperty("kotlinWinRT.xaml.genXbfDirectory").map { projectDirectory.dir(it) })
        // Each framework has its own archive and checksum. Explicit versions must
        // provide a matching checksum instead of inheriting a different release's pin.
        hostArch.convention(project.providers.gradleProperty("kotlinWinRT.xaml.hostArch")
            .orElse(project.providers.systemProperty("os.arch").map(::xamlHostArch)))
        compilerVersion.convention(project.providers.gradleProperty("kotlinWinRT.xaml.version")
            .orElse(DEFAULT_XAML_COMPILER_VERSION))
        val packageKey = framework.zip(hostArch) { selected, host ->
            xamlArchDirectory(host)
            selected to host
        }
        archiveSha256.convention(project.providers.gradleProperty("kotlinWinRT.xaml.sha256").orElse(
            packageKey.zip(compilerVersion) { key, version ->
                if (version == DEFAULT_XAML_COMPILER_VERSION) xamlCompilerChecksums.getValue(key) else ""
            },
        ))
        archiveUrl.convention(compilerVersion.zip(packageKey) { version, (selected, host) ->
            if (version.isBlank()) "" else {
                val frameworkSuffix = if (selected == XamlFramework.UWP) "-uwp" else ""
                "https://github.com/compose-fluent/microsoft-ui-xaml/releases/download/kotlin-xamlc-v$version/" +
                    "kotlin-xamlc-$version$frameworkSuffix-$host.zip"
            }
        })
        exportLibrarySchema.convention(project.providers.gradleProperty("kotlinWinRT.xaml.exportLibrarySchema")
            .map(String::toBoolean).orElse(true))
    }

    fun xaml(action: Action<in WinUIXamlConfiguration>) = action.execute(xaml)
    /** Stable namespace owned by this module's generated AppX resource accessor. */
    val appxResourcePackageName: Property<String> = objects.property(String::class.java).convention(
        defaultAppxResourcePackageName(project.name),
    )
    private val applicationConfiguredActions = mutableListOf<() -> Unit>()

    @get:Nested
    val application: WinAppConfiguration = objects.newInstance(WinAppConfiguration::class.java, project)

    /** One minimum for all consumers of the same compiled classes, independent of package variants. */
    internal val compilerMinimumWindowsVersion get() = application.minWindowsVersion.orElse(xaml.minimumWindowsVersion)

    fun packageReferences(action: Action<in PackageReferencesConfigurationSupport>) {
        action.execute(packageReferences)
    }

    fun application(action: Action<in WinAppConfiguration>) {
        applicationEnabled.set(true)
        registerWinAppApplicationModule(project)
        action.execute(application)
        applicationConfiguredActions.forEach { it() }
        applicationConfiguredActions.clear()
    }

    internal fun whenApplicationConfigured(action: () -> Unit) {
        if (applicationEnabled.get()) {
            action()
        } else {
            applicationConfiguredActions += action
        }
    }

    internal val includeNamespaces get() = packageReferences.includeNamespaces
    internal val includeTypes get() = packageReferences.effectiveIncludeTypes
    internal val excludeNamespaces get() = packageReferences.excludeNamespaces
    internal val excludeTypes get() = packageReferences.excludeTypes
    internal val additionExcludeNamespaces get() = packageReferences.additionExcludeNamespaces
    internal val metadataInputs get() = packageReferences.metadataInputs
    internal val windowsSdkDeclared get() = packageReferences.windowsSdkDeclared
    internal val windowsSdkVersion get() = packageReferences.windowsSdkVersion
    internal val includeWindowsSdkExtensions get() = packageReferences.includeWindowsSdkExtensions
    internal val generateWindowsSdkProjection get() = packageReferences.generateWindowsSdkProjection
    internal val restoreNuGetPackages get() = packageReferences.restoreNuGetPackages
    internal val nugetConfigFile get() = packageReferences.nugetConfigFile
    internal val nugetConfigDirectory get() = packageReferences.nugetConfigDirectory
    internal val nugetPackages get() = packageReferences.nugetPackages
    internal val runtimeAssets get() = application.runtimeAssets
}

abstract class WinUIXamlConfiguration @Inject constructor(objects: ObjectFactory) {
    /** Overrides source discovery, e.g. when a task generates XAML after configuration. */
    val enabled: Property<Boolean> = objects.property(Boolean::class.java)
    /** UI framework used by the XAML schema and compiler; independent of AppX packaging. */
    val framework: Property<io.github.composefluent.winrt.runtime.XamlFramework> =
        objects.property(io.github.composefluent.winrt.runtime.XamlFramework::class.java)
    val hostArch: Property<String> = objects.property(String::class.java)
    val compilerVersion: Property<String> = objects.property(String::class.java)
    val archiveSha256: Property<String> = objects.property(String::class.java)
    val archiveUrl: Property<String> = objects.property(String::class.java)
    val compilerDirectory: DirectoryProperty = objects.directoryProperty()
    val genXbfDirectory: DirectoryProperty = objects.directoryProperty()
    /** Also the Kotlin WinRT API checker's fallback when windows.application.minWindowsVersion is unset. */
    val minimumWindowsVersion: Property<String> = objects.property(String::class.java).convention("10.0.19041.0")
    /**
     * Whether a library without XAML exports a XAML schema of its public classes, which takes a
     * second compilation of its sources. A library whose classes no markup names can do without.
     */
    val exportLibrarySchema: Property<Boolean> = objects.property(Boolean::class.java)
}

abstract class WinAppConfiguration @Inject constructor(
    objects: ObjectFactory,
    project: Project,
) : WinAppOptions(objects, project) {
    @get:Nested
    val variants: NamedDomainObjectContainer<NamedWinAppOptions> =
        objects.domainObjectContainer(NamedWinAppOptions::class.java) { name ->
            objects.newInstance(NamedWinAppOptions::class.java, name, project).also { variant ->
                variant.inheritFrom(this)
            }
        }

    fun variants(action: Action<in NamedDomainObjectContainer<NamedWinAppOptions>>) {
        action.execute(variants)
    }
}

abstract class NamedWinAppOptions @Inject constructor(
    private val applicationName: String,
    objects: ObjectFactory,
    project: Project,
) : WinAppOptions(objects, project), Named {
    override fun getName(): String = applicationName

    /** Exact Kotlin variant bound to this named application's task graph. */
    val variantName: Property<String> = objects.property(String::class.java)

    fun variant(name: String) {
        variantName.set(name)
    }
}

class AzureSigningOptions internal constructor(objects: ObjectFactory) {
    val metadataFile: RegularFileProperty = objects.fileProperty()
    val subscription: Property<String> = objects.property(String::class.java)
    val resourceGroup: Property<String> = objects.property(String::class.java)
    val account: Property<String> = objects.property(String::class.java)
    val profile: Property<String> = objects.property(String::class.java)
}

abstract class WinAppOptions @Inject constructor(
    objects: ObjectFactory,
    private val project: Project,
) {
    internal val runTaskRegistrations = mutableListOf<WinAppRunTaskRegistration>()
    private var runTaskRegistrar: ((WinAppRunTaskRegistration) -> Unit)? = null

    /** Selects desktop or the packaged UWP AppContainer application model. */
    val applicationModel: Property<WindowsApplicationModel> =
        objects.property(WindowsApplicationModel::class.java).convention(WindowsApplicationModel.Desktop)

    /**
     * Default packaging for packageWinApp. Applications are packaged by default; use
     * [WindowsPackageType.None] for a loose layout. Explicit packaging-format tasks override
     * this default without changing compilation or the application DSL.
     */
    val packageType: Property<WindowsPackageType> =
        objects.property(WindowsPackageType::class.java).convention(WindowsPackageType.Packaged)

    /**
     * Minimum supported Windows version. Required when staging an AppX manifest.
     * The application-wide value takes precedence over windows.xaml.minimumWindowsVersion
     * for Kotlin API checks. Named packaging variants do not recompile Kotlin.
     */
    val minWindowsVersion: Property<String> = objects.property(String::class.java)
    /** Defaults to the module's selected Windows SDK; may describe a separately tested OS version. */
    val maxVersionTested: Property<String> = objects.property(String::class.java)
    val mainClass: Property<String> = objects.property(String::class.java)
    /** Launcher filename without .exe; defaults to the root project name, plus this module when there are multiple apps. */
    val executableBaseName: Property<String> = objects.property(String::class.java)
        .convention(defaultWinAppExecutableBaseName(project))
    /** Win32 .ico file embedded in the JVM launcher or Kotlin/Native executable. */
    val launcherIcon: RegularFileProperty = objects.fileProperty()
    val visualAssetSource: RegularFileProperty = objects.fileProperty()
    val lightVisualAssetSource: RegularFileProperty = objects.fileProperty()
    val sparseTrustedLaunch: Property<Boolean> = objects.property(Boolean::class.java).convention(false)
    val console: Property<Boolean> = objects.property(Boolean::class.java).convention(false)
    val generateProjectPri: Property<Boolean> = objects.property(Boolean::class.java).convention(true)
    val projectPriIndexName: Property<String> = objects.property(String::class.java).convention("")
    val projectPriInitialPath: Property<String> = objects.property(String::class.java).convention("")
    val projectPriDefaultLanguage: Property<String> = objects.property(String::class.java).convention("")
    val projectPriDefaultQualifiers: ListProperty<String> =
        objects.listProperty(String::class.java).convention(listOf("scale-200", "contrast-standard"))
    val enableDefaultProjectPriResources: Property<Boolean> = objects.property(Boolean::class.java).convention(true)
    val appxManifestFiles: ConfigurableFileCollection = objects.fileCollection()
    val projectPriResourceFiles: ConfigurableFileCollection = objects.fileCollection()
    val projectPriLayoutFiles: ConfigurableFileCollection = objects.fileCollection()
    val projectPriContentFiles: ConfigurableFileCollection = objects.fileCollection()
    val projectPriEmbedFiles: ConfigurableFileCollection = objects.fileCollection()
    val packagePayloadFiles: ConfigurableFileCollection = objects.fileCollection()
    /** Explicit files supplied to the Windows package asset staging task. */
    val runtimeAssets: ListProperty<String> = objects.listProperty(String::class.java).convention(emptyList())
    val projectPriTargetPaths: MapProperty<String, String> =
        objects.mapProperty(String::class.java, String::class.java).convention(emptyMap())
    val projectPriExcludedFromBuildPaths: SetProperty<String> =
        objects.setProperty(String::class.java).convention(emptySet())
    val makePriExecutable: Property<String> = objects.property(String::class.java).convention("")
    val generatePackage: Property<Boolean> = objects.property(Boolean::class.java).convention(true)
    val packageOutputFile: RegularFileProperty = objects.fileProperty()
    val makeAppxExecutable: Property<String> = objects.property(String::class.java).convention("")
    val verifyPackage: Property<Boolean> = objects.property(Boolean::class.java).convention(true)
    val signPackage: Property<Boolean> = objects.property(Boolean::class.java).convention(false)
    val signedPackageOutputFile: RegularFileProperty = objects.fileProperty()
    val signToolExecutable: Property<String> = objects.property(String::class.java).convention("")
    val signingCertificateThumbprint: Property<String> = objects.property(String::class.java).convention("")
    val signingCertificateFile: RegularFileProperty = objects.fileProperty()
    internal val azure = AzureSigningOptions(objects)
    internal val azureConfigured = objects.property(Boolean::class.java).convention(false)
    val azureSigningMetadataFile: RegularFileProperty get() = azure.metadataFile

    fun azureSigning(action: Action<in AzureSigningOptions>) {
        azureConfigured.set(true)
        action.execute(azure)
    }

    val signingCertificatePassword: Property<String> = objects.property(String::class.java).convention("")
    val signingTimestampUrl: Property<String> = objects.property(String::class.java).convention("")
    val signingHashAlgorithm: Property<String> = objects.property(String::class.java).convention("SHA256")
    val installPackage: Property<Boolean> = objects.property(Boolean::class.java).convention(false)
    val installPackageFile: RegularFileProperty = objects.fileProperty()
    /** Optional framework packages supplied to Add-AppxPackage during local installation. */
    val dependencyPackageFiles: ConfigurableFileCollection = objects.fileCollection()
    val installPowerShellExecutable: Property<String> = objects.property(String::class.java).convention("powershell.exe")
    val installForceApplicationShutdown: Property<Boolean> = objects.property(Boolean::class.java).convention(true)
    /** Controls whether the application carries a JVM image or expects one on the machine. */
    val jvmRuntimeMode: Property<WinAppJvmRuntimeMode> =
        objects.property(WinAppJvmRuntimeMode::class.java).convention(WinAppJvmRuntimeMode.Bundled)
    /** Optional prebuilt image. When absent, the plugin creates one with the selected JDK's jlink. */
    val jvmRuntimeImage: DirectoryProperty = objects.directoryProperty()
    /** JVM home used only when [jvmRuntimeMode] is [WinAppJvmRuntimeMode.External]. */
    val externalJvmHome: DirectoryProperty = objects.directoryProperty()
    /** Modules used by jlink for the default bundled image. */
    val jvmRuntimeModules: ListProperty<String> = objects.listProperty(String::class.java).convention(
        listOf(
            "java.base",
            "java.desktop",
            "java.logging",
            "java.management",
            "java.naming",
            "jdk.crypto.ec",
            "jdk.management",
            "jdk.unsupported",
        ),
    )
    /** Java major version used for JNI headers, jlink, and the runtime image contract. */
    val jvmToolchainVersion: Property<Int> = objects.property(Int::class.java).convention(25)
    /** Default SDK deployment; explicit packaging-format tasks select their own deployment mode. */
    val windowsAppSdkDeployment: Property<WindowsAppSdkDeployment> =
        objects.property(WindowsAppSdkDeployment::class.java)
            .convention(WindowsAppSdkDeployment.Auto)
    /** Opt in to the WinApp CLI inspector for normal desktop development launches. */
    val devTools: Property<WinAppDevToolsMode> =
        objects.property(WinAppDevToolsMode::class.java).convention(WinAppDevToolsMode.Off)
    /** Give each staged development layout a package identity derived from its path. */
    val uniqueDevelopmentIdentity: Property<Boolean> = objects.property(Boolean::class.java).convention(false)

    internal fun inheritFrom(defaults: WinAppOptions) {
        applicationModel.convention(defaults.applicationModel)
        packageType.convention(defaults.packageType)
        minWindowsVersion.convention(defaults.minWindowsVersion)
        maxVersionTested.convention(defaults.maxVersionTested)
        mainClass.convention(defaults.mainClass)
        executableBaseName.convention(defaults.executableBaseName)
        launcherIcon.convention(defaults.launcherIcon)
        visualAssetSource.convention(defaults.visualAssetSource)
        lightVisualAssetSource.convention(defaults.lightVisualAssetSource)
        sparseTrustedLaunch.convention(defaults.sparseTrustedLaunch)
        console.convention(defaults.console)
        generateProjectPri.convention(defaults.generateProjectPri)
        projectPriIndexName.convention(defaults.projectPriIndexName)
        projectPriInitialPath.convention(defaults.projectPriInitialPath)
        projectPriDefaultLanguage.convention(defaults.projectPriDefaultLanguage)
        projectPriDefaultQualifiers.convention(defaults.projectPriDefaultQualifiers)
        enableDefaultProjectPriResources.convention(defaults.enableDefaultProjectPriResources)
        appxManifestFiles.convention(defaults.appxManifestFiles)
        projectPriResourceFiles.convention(defaults.projectPriResourceFiles)
        projectPriLayoutFiles.convention(defaults.projectPriLayoutFiles)
        projectPriContentFiles.convention(defaults.projectPriContentFiles)
        projectPriEmbedFiles.convention(defaults.projectPriEmbedFiles)
        packagePayloadFiles.convention(defaults.packagePayloadFiles)
        runtimeAssets.convention(defaults.runtimeAssets)
        projectPriTargetPaths.convention(defaults.projectPriTargetPaths)
        projectPriExcludedFromBuildPaths.convention(defaults.projectPriExcludedFromBuildPaths)
        makePriExecutable.convention(defaults.makePriExecutable)
        generatePackage.convention(defaults.generatePackage)
        packageOutputFile.convention(defaults.packageOutputFile)
        makeAppxExecutable.convention(defaults.makeAppxExecutable)
        verifyPackage.convention(defaults.verifyPackage)
        signPackage.convention(defaults.signPackage)
        signedPackageOutputFile.convention(defaults.signedPackageOutputFile)
        signToolExecutable.convention(defaults.signToolExecutable)
        signingCertificateThumbprint.convention(defaults.signingCertificateThumbprint)
        signingCertificateFile.convention(defaults.signingCertificateFile)
        azureSigningMetadataFile.convention(defaults.azureSigningMetadataFile)
        azureConfigured.convention(defaults.azureConfigured)
        azure.subscription.convention(defaults.azure.subscription)
        azure.resourceGroup.convention(defaults.azure.resourceGroup)
        azure.account.convention(defaults.azure.account)
        azure.profile.convention(defaults.azure.profile)
        signingCertificatePassword.convention(defaults.signingCertificatePassword)
        signingTimestampUrl.convention(defaults.signingTimestampUrl)
        signingHashAlgorithm.convention(defaults.signingHashAlgorithm)
        installPackage.convention(defaults.installPackage)
        installPackageFile.convention(defaults.installPackageFile)
        dependencyPackageFiles.convention(defaults.dependencyPackageFiles)
        installPowerShellExecutable.convention(defaults.installPowerShellExecutable)
        installForceApplicationShutdown.convention(defaults.installForceApplicationShutdown)
        jvmRuntimeMode.convention(defaults.jvmRuntimeMode)
        jvmRuntimeImage.convention(defaults.jvmRuntimeImage)
        externalJvmHome.convention(defaults.externalJvmHome)
        jvmRuntimeModules.convention(defaults.jvmRuntimeModules)
        jvmToolchainVersion.convention(defaults.jvmToolchainVersion)
        windowsAppSdkDeployment.convention(defaults.windowsAppSdkDeployment)
        devTools.convention(defaults.devTools)
        uniqueDevelopmentIdentity.convention(defaults.uniqueDevelopmentIdentity)
    }

    internal fun bindRunTasks(registrar: (WinAppRunTaskRegistration) -> Unit) {
        runTaskRegistrar = registrar
        runTaskRegistrations.forEach(registrar)
        runTaskRegistrations.clear()
    }

    fun appxManifest(input: Any) {
        appxManifestFiles.from(input)
    }

    fun runtimeAsset(input: Any) {
        runtimeAssets.add(input.toString())
    }

    fun frameworkDependent() {
        windowsAppSdkDeployment.set(WindowsAppSdkDeployment.FrameworkDependent)
    }

    fun selfContained() {
        windowsAppSdkDeployment.set(WindowsAppSdkDeployment.SelfContained)
    }

    fun bundledJvmRuntime(image: Any? = null) {
        jvmRuntimeMode.set(WinAppJvmRuntimeMode.Bundled)
        if (image != null) {
            jvmRuntimeImage.set(project.layout.dir(project.provider { project.file(image) }))
        }
    }

    fun externalJvmRuntime(home: Any) {
        jvmRuntimeMode.set(WinAppJvmRuntimeMode.External)
        externalJvmHome.set(project.layout.dir(project.provider { project.file(home) }))
    }

    fun jvmToolchain(version: Int) {
        require(version > 0) { "JVM toolchain version must be positive." }
        jvmToolchainVersion.set(version)
    }

    fun runTask(name: String) {
        runTask(name, Action {})
    }

    fun runTask(name: String, action: Action<in RunWinAppHostTask>) {
        val registration = WinAppRunTaskRegistration(name, action)
        runTaskRegistrar?.invoke(registration) ?: run { runTaskRegistrations += registration }
    }

    fun projectPriResource(input: Any) {
        projectPriResourceFiles.from(input)
    }

    fun projectPriResource(input: Any, targetPath: String) {
        projectPriResource(input)
        projectPriTargetPaths.put(project.file(input).toPath().toAbsolutePath().normalize().toString(), targetPath)
    }

    fun projectPriPage(input: Any) {
        projectPriLayoutFiles.from(input)
    }

    fun projectPriPage(input: Any, targetPath: String) {
        projectPriPage(input)
        projectPriTargetPaths.put(project.file(input).toPath().toAbsolutePath().normalize().toString(), targetPath)
    }

    fun projectPriApplicationDefinition(input: Any) {
        projectPriLayoutFiles.from(input)
    }

    fun projectPriApplicationDefinition(input: Any, targetPath: String) {
        projectPriApplicationDefinition(input)
        projectPriTargetPaths.put(project.file(input).toPath().toAbsolutePath().normalize().toString(), targetPath)
    }

    fun projectPriContent(input: Any) {
        projectPriContentFiles.from(input)
    }

    fun projectPriContent(input: Any, targetPath: String) {
        projectPriContent(input)
        projectPriTargetPaths.put(project.file(input).toPath().toAbsolutePath().normalize().toString(), targetPath)
    }

    fun projectPriImage(input: Any) {
        projectPriContentFiles.from(input)
    }

    fun projectPriImage(input: Any, targetPath: String) {
        projectPriImage(input)
        projectPriTargetPaths.put(project.file(input).toPath().toAbsolutePath().normalize().toString(), targetPath)
    }

    fun projectPriEmbedFile(input: Any) {
        projectPriEmbedFiles.from(input)
    }

    fun projectPriEmbedFile(input: Any, targetPath: String) {
        projectPriEmbedFile(input)
        projectPriTargetPaths.put(project.file(input).toPath().toAbsolutePath().normalize().toString(), targetPath)
    }

    fun packagePayload(input: Any) {
        packagePayloadFiles.from(input)
    }

    fun dependencyPackage(input: Any) {
        dependencyPackageFiles.from(input)
    }

    fun packagePayload(input: Any, targetPath: String) {
        packagePayload(input)
        projectPriTargetPaths.put(project.file(input).toPath().toAbsolutePath().normalize().toString(), targetPath)
    }

    fun projectPriExcludedFromBuild(input: Any) {
        projectPriExcludedFromBuildPaths.add(project.file(input).toPath().toAbsolutePath().normalize().toString())
    }

    fun projectPriDefaultQualifier(qualifier: String) {
        projectPriDefaultQualifiers.add(qualifier)
    }
}

internal fun defaultAppxResourcePackageName(projectName: String): String {
    val module = projectName
        .map { character -> if (character.isLetterOrDigit()) character else '_' }
        .joinToString("")
        .trim('_')
        .ifBlank { "module" }
    return "io.github.composefluent.winrt.appx.$module"
}

enum class WinAppJvmRuntimeMode {
    Bundled,
    External,
}

enum class WindowsAppSdkDeployment {
    Auto,
    None,
    FrameworkDependent,
    SelfContained,
}

internal data class WinAppRunTaskRegistration(
    val name: String,
    val action: Action<in RunWinAppHostTask>,
)

enum class WinAppDevToolsMode {
    Off,
    On,
    Headless,
}

enum class WindowsPackageType {
    Packaged,
    None,
}

abstract class KotlinWinRTNuGetPackage @Inject constructor(
    val packageId: String,
    objects: ObjectFactory,
) : Named {
    val version: Property<String> = objects.property(String::class.java)
    internal val generateProjectionProperty: Property<Boolean> = objects.property(Boolean::class.java)
    var generateProjection: Boolean
        get() = generateProjectionProperty.get()
        set(value) = generateProjectionProperty.set(value)

    override fun getName(): String = packageId
}
