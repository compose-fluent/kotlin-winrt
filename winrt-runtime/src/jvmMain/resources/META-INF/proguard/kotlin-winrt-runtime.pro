# JVM reflection, including Kotlin declarations on surviving projection types.
-keepattributes RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations,RuntimeVisibleParameterAnnotations,RuntimeInvisibleParameterAnnotations,AnnotationDefault,Signature,InnerClasses,EnclosingMethod,MethodParameters
-keep class kotlin.Metadata { *; }
-keep @interface io.github.composefluent.winrt.runtime.WinRTMetadataType { *; }
-keep,allowshrinking @io.github.composefluent.winrt.runtime.WinRTMetadataType class **
-keepclassmembers @io.github.composefluent.winrt.runtime.WinRTMetadataType class ** { *; }
# ProGuard evaluates -if against input classes, including dead ones. The retained
# owner field references its companion. Preserve that companion only while live.
-if @io.github.composefluent.winrt.runtime.WinRTMetadataType class **
-keep,allowshrinking class <1>$Metadata
-keepclassmembers class **$Metadata { *; }

# Dependency anchors are resolved by binary name from the producer's class loader.
-keep class io.github.composefluent.winrt.projections.support.WinRTProjectionSupportAnchor_* { public static void *Initialize(); }

# JNI and MethodHandles.lookup().findStatic upcall targets.
-keep class io.github.composefluent.winrt.runtime.JvmNativeBridge* { *; }
-keep class io.github.composefluent.winrt.runtime.WinRTProjectionInbound* { *; }
-keep class io.github.composefluent.winrt.runtime.ComCallbacks* { *; }
-keep class io.github.composefluent.winrt.runtime.*Callback* { *; }
-keep class io.github.composefluent.winrt.runtime.*Trampoline* { *; }
-keep class io.github.composefluent.winrt.runtime.CompactWeakHandles* { *; }
-keep class io.github.composefluent.winrt.runtime.AsyncUpcall { *; }
-keep class io.github.composefluent.winrt.projections.support.WinRTModulePlatformAbiCall_* { *; }
