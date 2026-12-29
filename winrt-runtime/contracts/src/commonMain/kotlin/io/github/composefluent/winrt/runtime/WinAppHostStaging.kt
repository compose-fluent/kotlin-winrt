package io.github.composefluent.winrt.runtime

enum class WinAppPackageIdentity {
    Packaged,
    Unpackaged,
}

/** Application activation/lifetime model, independent of the package format. */
enum class WinAppApplicationModel {
    Desktop,
    UWP,
}

enum class WindowsAppSdkDeploymentMode {
    None,
    FrameworkDependent,
    SelfContained,
    ExternallyInitialized,
}

/** The staging protocol needs no platform asset discovery or SDK bootstrap. */
@InternalWinRTApi
object WinAppHostStaging {
    const val STAGED_CONFIGURATION_FILE_NAME: String = "kotlin-winrt-host.properties"

    fun properties(
        packageIdentity: WinAppPackageIdentity,
        windowsAppSdkDeployment: WindowsAppSdkDeploymentMode,
        applicationModel: WinAppApplicationModel,
        xamlFramework: XamlFramework,
    ): String {
        validate(packageIdentity, windowsAppSdkDeployment, applicationModel, xamlFramework)
        return "schemaVersion=1\npackageIdentity=${packageIdentity.name}\nwindowsAppSdkDeployment=${windowsAppSdkDeployment.name}\n" +
            "applicationModel=${applicationModel.name}\nxamlFramework=${xamlFramework.name}\n"
    }

    fun validate(
        packageIdentity: WinAppPackageIdentity,
        windowsAppSdkDeployment: WindowsAppSdkDeploymentMode,
        applicationModel: WinAppApplicationModel,
        xamlFramework: XamlFramework,
    ) {
        if (applicationModel == WinAppApplicationModel.UWP) {
            require(packageIdentity == WinAppPackageIdentity.Packaged) {
                "UWP applications require package identity and AppContainer activation."
            }
            require(windowsAppSdkDeployment == WindowsAppSdkDeploymentMode.None) {
                "UWP applications use system XAML and must not bootstrap the Windows App SDK."
            }
            require(xamlFramework == XamlFramework.UWP) {
                "UWP applications require the Windows.UI.Xaml projection framework."
            }
        }
    }
}
