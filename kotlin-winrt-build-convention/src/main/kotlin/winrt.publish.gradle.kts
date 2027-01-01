import io.github.composefluent.winrt.build.alignKotlinArchiveCapabilities
import org.gradle.api.publish.tasks.GenerateModuleMetadata
import java.util.Properties

plugins {
    id("com.vanniktech.maven.publish")
}

val releaseTagRegex = Regex("v\\d+\\.\\d+\\.\\d+(-.*)?")

fun resolveWinRTVersion() = providers
    .gradleProperty("winrt.baseVersion")
    .orElse(
        providers.fileContents(rootProject.layout.projectDirectory.file("../gradle.properties")).asText.map { text ->
            Properties().apply { load(text.reader()) }.getProperty("winrt.baseVersion")
        },
    )
    .orElse("0.2.0")
    .zip(
        providers
            .gradleProperty("winrt.releaseTag")
            .orElse(
                providers.environmentVariable("GITHUB_REF_TYPE")
                    .zip(providers.environmentVariable("GITHUB_REF_NAME")) { refType, refName ->
                        if (refType == "tag") refName else ""
                    },
            )
            .orElse(""),
    ) { baseVersion, releaseTag ->
        if (releaseTag.isNotBlank() && releaseTag.matches(releaseTagRegex)) {
            releaseTag.removePrefix("v")
        } else {
            "$baseVersion-SNAPSHOT"
        }
    }

group = "io.github.compose-fluent"
version = resolveWinRTVersion().get()

if (providers.gradleProperty("kotlin.publicationFormat").orNull == "KOTLIN_ARCHIVE") {
    val projectName = project.name
    tasks.withType<GenerateModuleMetadata>().configureEach {
        if (name == "generateMetadataFileForKotlinMultiplatformPublication") {
            val metadata = outputFile
            doLast { alignKotlinArchiveCapabilities(metadata.get().asFile, projectName) }
        }
    }
}

// IDE distributions carry the normal Maven publications for standalone JVM
// projects. This repository is local; it never publishes to an external feed.
extensions.configure<org.gradle.api.publish.PublishingExtension> {
    repositories.maven {
        name = "IdeToolchain"
        // The bundle includes every module at the chosen version. Keep previous
        // legacy -mingwx64 publications out of an archive bundle and vice versa.
        val directory = if (providers.gradleProperty("kotlin.publicationFormat").orNull == "KOTLIN_ARCHIVE")
            "repository-kar" else "repository"
        url = uri(providers.gradleProperty("winrt.ide.repository").orElse(
            rootProject.layout.projectDirectory.dir("../.gradle/ide-toolchain/$directory").asFile.absolutePath).get())
    }
}

mavenPublishing {
    publishToMavenCentral()
    // Sign only when a real in-memory key and password are present. GitHub Actions maps
    // missing secrets to empty Gradle properties, and enabling signing for those values
    // makes Gradle fail later while evaluating the signing task onlyIf predicate.
    val hasSigningKey = providers.gradleProperty("signingInMemoryKey")
        .map(String::isNotBlank)
        .orElse(false)
    val hasSigningPassword = providers.gradleProperty("signingInMemoryKeyPassword")
        .map(String::isNotBlank)
        .orElse(false)
    if (hasSigningKey.zip(hasSigningPassword, Boolean::and).get()) {
        signAllPublications()
    }

    pom {
        name.set(project.name)
        // Each module sets its own `description` in its build.gradle.kts.
        description.set(provider { project.description ?: project.name })
        url.set("https://github.com/compose-fluent/kotlin-winrt")
        licenses {
            license {
                name.set("MIT License")
                url.set("https://opensource.org/licenses/MIT")
            }
        }
        developers {
            developer {
                id.set("compose-fluent")
                name.set("Compose Fluent")
                url.set("https://github.com/compose-fluent")
            }
        }
        scm {
            url.set("https://github.com/compose-fluent/kotlin-winrt")
            connection.set("scm:git:git://github.com/compose-fluent/kotlin-winrt.git")
            developerConnection.set("scm:git:ssh://git@github.com/compose-fluent/kotlin-winrt.git")
        }
    }
}
