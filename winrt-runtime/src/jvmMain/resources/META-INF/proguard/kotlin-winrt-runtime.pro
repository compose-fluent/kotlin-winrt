# JVM reflection, including Kotlin declarations on surviving projection types.
-keepattributes RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations,RuntimeVisibleParameterAnnotations,RuntimeInvisibleParameterAnnotations,AnnotationDefault,Signature,InnerClasses,EnclosingMethod,MethodParameters
-keep class kotlin.Metadata { *; }
-keep @interface io.github.composefluent.winrt.runtime.WinRTMetadataType { *; }
# Reflection needs the names and signatures, but not the original method bodies.
-keep,allowshrinking,allowoptimization @io.github.composefluent.winrt.runtime.WinRTMetadataType class **
-keepclassmembers,allowoptimization @io.github.composefluent.winrt.runtime.WinRTMetadataType class ** { *; }
# ProGuard evaluates -if against input classes, including dead ones. The retained
# owner field references its companion. Preserve that companion only while live.
-if @io.github.composefluent.winrt.runtime.WinRTMetadataType class **
-keep,allowshrinking,allowoptimization class <1>$Metadata
-keepclassmembers,allowoptimization class **$Metadata { *; }

# Dependency anchors are resolved by binary name from the producer's class loader.
-keep class io.github.composefluent.winrt.projections.support.WinRTProjectionSupportAnchor_* { public static void *Initialize(); }

# VarHandle lookups in PlatformCaches and CompactManagedCcwOwner.
-keepclassmembers class ** { java.lang.Object __kotlinWinRTManagedProjectionBinding; }
-keepclassmembers class io.github.composefluent.winrt.runtime.JvmCompactManagedOwner { boolean transition; }
-keepclassmembers class io.github.composefluent.winrt.runtime.CompactSlot { boolean transition; }

# JNI and MethodHandles.lookup().findStatic upcall targets.
-keepclasseswithmembers class ** { static *** kotlinWinRTInbound_*(...); }
-keep class io.github.composefluent.winrt.runtime.JvmNativeBridge* { *; }
-keep class io.github.composefluent.winrt.runtime.WinRTProjectionInbound* { *; }
-keep class io.github.composefluent.winrt.runtime.ComCallbacks* { *; }
# The optional coroutine progress adapter is called directly from Kotlin.
-keep class !io.github.composefluent.winrt.runtime.ProgressCallback,io.github.composefluent.winrt.runtime.*Callback* { *; }
-keep class io.github.composefluent.winrt.runtime.*Trampoline* { *; }
-keep class io.github.composefluent.winrt.runtime.CompactWeakHandles* { *; }
-keep class io.github.composefluent.winrt.runtime.AsyncUpcall { *; }
# Generated ABI call sites have direct references. Only the named inbound
# targets above are looked up by the runtime.
-keep,allowshrinking,allowoptimization class io.github.composefluent.winrt.projections.support.WinRTModulePlatformAbiCall_* { *; }
