package io.github.composefluent.winrt.runtime

/** Versioned producer facts. Consumers must ignore unknown versions and capabilities. */
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.CONSTRUCTOR, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.PROPERTY_SETTER, AnnotationTarget.FUNCTION)
@InternalWinRTApi
annotation class WinRTAbiContract(
    val kind: String,
    val slot: Int = -1,
    val version: Int = 1,
    val iidLow: Long = 0,
    val iidHigh: Long = 0,
    val hierarchyIndex: Int = -1,
    val baseCount: Int = 0,
    val progress: String = "",
    val input: String = "",
    val output: String = "",
    val readerProvider: String = "",
    val factory: String = "",
    val factorySlot: Int = -1,
)
