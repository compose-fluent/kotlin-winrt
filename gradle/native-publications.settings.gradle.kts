// Configure the distribution before KGP caches kotlin.native.version during plugin application.
// The toolkit producer and Maven publications share KLIBs with all supported Native compilers.
val publishes = gradle.startParameter.taskNames.any { it.substringAfterLast(':').startsWith("publish") }
val nativePublication = providers.gradleProperty("kotlinWinRT.nativePublication").map(String::toBooleanStrict).orElse(publishes)
if (nativePublication.get() && !providers.gradleProperty("kotlin.native.version").isPresent) {
    gradle.beforeProject {
        extensions.extraProperties.set("kotlin.native.version", "2.4.0")
    }
}
