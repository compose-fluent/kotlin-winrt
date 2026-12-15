plugins {
    kotlin("multiplatform") version "2.5.0"
    id("io.github.compose-fluent.windows-toolkit")
}

repositories {
    maven {
        url = uri(providers.gradleProperty("kotlinWinRT.test.repository").get())
    }
    google {
        content {
            includeGroup("androidx.collection")
            includeGroup("androidx.annotation")
        }
    }
    mavenCentral()
}

kotlin {
    jvm()
    mingwX64()
}

dependencies {
    val windowsSdkCoordinate = providers.gradleProperty("kotlinWinRT.test.windowsSdkCoordinate").get()
    val projectionCoordinate = providers.gradleProperty("kotlinWinRT.test.coordinate").get()
    commonMainImplementation(windowsSdkCoordinate)
    commonMainImplementation(projectionCoordinate)
}
