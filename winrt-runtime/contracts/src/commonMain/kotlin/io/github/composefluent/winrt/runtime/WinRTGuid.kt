package io.github.composefluent.winrt.runtime

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS, AnnotationTarget.PROPERTY_GETTER)
annotation class WinRTGuid(
    val value: String,
)
