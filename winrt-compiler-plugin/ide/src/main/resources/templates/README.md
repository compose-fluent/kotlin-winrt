Application assets are the 122 original PNG files supplied by the repository owner
in `Assets (1).zip`. The archive excludes macOS metadata. Templates preserve all
resource qualifier names and use the same AppX logo paths as the gallery sample.
The launcher ICO wraps original AppList PNG variants without altering the images.

The offline manifest is the output of WinApp CLI 0.8.0. To regenerate it in an empty directory, run `winapp manifest generate . --template packaged --package-name Kotlin.WinRT.Template --publisher-name CN=Developer --description TemplateDisplayName` and copy `Package.appxmanifest` to `WinApp.appxmanifest` here. The wizard accepts a local WinApp executable for live generation. Both paths apply the Kotlin launcher name, the project's original tile and splash artwork, and the Gradle-managed device-family versions.
