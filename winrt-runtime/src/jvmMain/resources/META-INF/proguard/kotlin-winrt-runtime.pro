# JVM reflection, including Kotlin declarations on surviving projection types.
-keepattributes RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations,RuntimeVisibleParameterAnnotations,RuntimeInvisibleParameterAnnotations,AnnotationDefault,Signature,InnerClasses,EnclosingMethod,MethodParameters
-keep class kotlin.Metadata { *; }
-keep @interface io.github.composefluent.winrt.runtime.WinRTMetadataType { *; }
# Reflection needs the names and signatures, but not the original method bodies.
-keep,allowshrinking,allowoptimization @io.github.composefluent.winrt.runtime.WinRTMetadataType class **
# The value types below expose WinMD fields through constructors and getters.
# Kotlin arithmetic, conversions, componentN and copy are ordinary direct calls.
-keepclassmembers,allowoptimization @io.github.composefluent.winrt.runtime.WinRTMetadataType class
    !windows.foundation.numerics.Vector?,!windows.foundation.numerics.Matrix?x?,!windows.foundation.numerics.Quaternion,
    !windows.foundation.Point,!windows.foundation.Size,!windows.foundation.Rect,
    !windows.graphics.PointInt32,!windows.graphics.SizeInt32,!windows.graphics.RectInt32,
    !windows.ui.xaml.Thickness,!microsoft.ui.xaml.Thickness,
    !windows.ui.xaml.Duration,!microsoft.ui.xaml.Duration,** {
    <fields>;
    <init>(...);
    # Flags operators (including contains and hasFlag) are mangled static
    # Kotlin calls. Retain the unmangled API, value class ABI and default
    # bridges while letting unused operator bodies disappear independently.
    !static *** *(...);
    static *** !*-*(...);
    static *** *-impl*(...);
    static *** *$default(...);
}
-keepclassmembers,allowoptimization @io.github.composefluent.winrt.runtime.WinRTMetadataType class ** {
    <fields>;
    *** get*();
    *** access$*(...);
    boolean equals(java.lang.Object);
    int hashCode();
    java.lang.String toString();
}
-keepclassmembers,allowoptimization @io.github.composefluent.winrt.runtime.WinRTMetadataType class
    !windows.ui.xaml.Duration,!microsoft.ui.xaml.Duration,** { <init>(...); }
# Duration's WinMD fields are TimeSpan and DurationType. Its single-argument
# convenience constructor can disappear independently of the field constructor.
-keepclassmembers,allowoptimization class windows.ui.xaml.Duration,microsoft.ui.xaml.Duration {
    <init>(long,int,...);
}
# ProGuard evaluates -if against input classes, including dead ones. The retained
# owner field references its companion. Preserve that companion only while live.
-if @io.github.composefluent.winrt.runtime.WinRTMetadataType class **
-keep,allowshrinking,allowoptimization class <1>$Metadata
-keepclassmembers,allowoptimization class
    !windows.foundation.numerics.Vector?$Metadata,!windows.foundation.numerics.Matrix?x?$Metadata,
    !windows.foundation.numerics.Quaternion$Metadata,!windows.ui.text.FontWeight$Metadata,
    !windows.ui.xaml.Duration$Metadata,!microsoft.ui.xaml.Duration$Metadata,**$Metadata { *; }
# Retain the struct ABI adapter independently of optional Kotlin preset getters.
-keepclassmembers,allowoptimization class **$Metadata implements io.github.composefluent.winrt.runtime.NativeStructAdapter {
    <fields>;
    <init>(...);
    *** getLayout();
    *** read*(...);
    *** write*(...);
    *** fromAbi*(...);
    *** copyTo*(...);
    *** disposeAbi*(...);
}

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
