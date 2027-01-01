package io.github.composefluent.winrt.compiler.platform

import org.jetbrains.kotlin.compiler.plugin.CliOption
import org.jetbrains.kotlin.compiler.plugin.CliOptionProcessingException
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.CompilerConfigurationKey
import org.jetbrains.kotlin.fir.analysis.extensions.FirAdditionalCheckersExtension
import org.jetbrains.kotlin.fir.extensions.FirExtensionRegistrar

internal data class WindowsVersion(val major: Int, val minor: Int, val build: Int, val revision: Int) :
    Comparable<WindowsVersion> {
    override fun compareTo(other: WindowsVersion) =
        compareValuesBy(this, other, WindowsVersion::major, WindowsVersion::minor, WindowsVersion::build, WindowsVersion::revision)

    override fun toString() = "$major.$minor.$build.$revision"

    companion object {
        fun parse(value: String): WindowsVersion? {
            val numeric = if (value.startsWith("windows", ignoreCase = true)) value.drop(7) else value
            val parts = numeric.split('.')
            if (parts.size != 4) return null
            val numbers = parts.map { part ->
                if (part.any { it !in '0'..'9' }) return null
                part.toIntOrNull() ?: return null
            }
            return WindowsVersion(numbers[0], numbers[1], numbers[2], numbers[3])
        }
    }
}

/** Shared by the CLI and the frontend-only IntelliJ compiler plugin. */
internal object WindowsPlatformOptions {
    val minimum = CliOption("minWindowsVersion", "<major.minor.build.revision>",
        "Minimum Windows version for WinRT API availability checks", required = false)
    val applicationModel = CliOption("applicationModel", "<UWP|Desktop>", "Windows application model", required = false)
    private val uwpKey = CompilerConfigurationKey<Boolean>("kotlin-winrt UWP application")

    fun setApplicationModel(configuration: CompilerConfiguration, value: String) {
        if (value != "UWP" && value != "Desktop") throw CliOptionProcessingException("Invalid applicationModel '$value'")
        configuration.put(uwpKey, value == "UWP")
    }

    val isolated = CompilerConfigurationKey<Boolean>("kotlin-winrt isolated projection")
    private val minimumKey = CompilerConfigurationKey<WindowsVersion>("kotlin-winrt minimum Windows version")

    fun setMinimum(configuration: CompilerConfiguration, value: String) {
        configuration.put(minimumKey, WindowsVersion.parse(value) ?: throw CliOptionProcessingException(
            "Invalid minWindowsVersion '$value'. Expected four numeric components, e.g. 10.0.19041.0 or windows10.0.19041.0."
        ))
    }

    fun registrar(configuration: CompilerConfiguration): FirExtensionRegistrar? {
        if (configuration[isolated] == true) return null
        val version = configuration[minimumKey]
        val uwp = configuration[uwpKey] == true
        return object : FirExtensionRegistrar() {
            override fun ExtensionRegistrarContext.configurePlugin() {
                +FirAdditionalCheckersExtension.Factory { ProjectionCastCheckers(it) }
                +FirAdditionalCheckersExtension.Factory { WindowsPlatformCheckers(it, version, uwp) }
            }
        }
    }
}
