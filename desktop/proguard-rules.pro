# Quasar Player Desktop ProGuard Rules
# Obfuscates & shrinks application classes while preserving Kotlin reflection (Moshi),
# JNA native calls (Windows DWM), Compose/Skiko, and JAudioTagger metadata codecs.

-keepparameternames
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions,SourceFile,LineNumberTable,MethodParameters,LocalVariableTable,LocalVariableTypeTable
-keep class kotlin.Metadata { *; }

# Keep Kotlin reflection metadata for Moshi KotlinJsonAdapterFactory
-keep class kotlin.reflect.jvm.internal.** { *; }
-keep class com.squareup.moshi.** { *; }
-keepclasseswithmembers class * {
    @com.squareup.moshi.Json <fields>;
}
-keepclasseswithmembers class * {
    @com.squareup.moshi.FromJson <methods>;
    @com.squareup.moshi.ToJson <methods>;
}

# Keep serialized data models (settings.json, track/playlist cache, QTR1/QPL2, LAN sync JSON)
-keep class com.hyouka.quasarplayer.desktop.DesktopSettingsData { *; }
-keep class com.hyouka.quasarplayer.data.** { *; }
-keep class com.hyouka.quasarplayer.sync.** { *; }
-keep class com.hyouka.quasarplayer.source.** { *; }
-keep class com.hyouka.quasarplayer.ui.settings.** { *; }

# Keep enums used in settings & sync
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep JNA native interfaces & Windows DWM bridge
-keep class com.sun.jna.** { *; }
-keep interface * extends com.sun.jna.Library { *; }
-keep class * extends com.sun.jna.Structure { *; }
-keep class * extends com.sun.jna.Callback { *; }

# Keep Compose Desktop / Skiko / Skia JNI entrypoints
-keep class org.jetbrains.skiko.** { *; }
-keep class org.jetbrains.skia.** { *; }
-keep class androidx.compose.** { *; }

# Keep JAudioTagger dynamic tag readers, OkHttp/Okio, Ktor, and kotlinx.serialization internals
-keep class org.jaudiotagger.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-keep class io.ktor.** { *; }
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.hyouka.quasarplayer.**$$serializer { *; }
-keepclassmembers class com.hyouka.quasarplayer.** {
    *** Companion;
}
-keepclasseswithmembers class com.hyouka.quasarplayer.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Silence noisy ProGuard notes (duplicate META-INF/MANIFEST.MF, Ktor kept entrypoints)
# and missing optional platform/compile-time references in third-party JARs
-dontnote
-dontwarn androidx.compose.**
-dontwarn org.jaudiotagger.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
-dontwarn kotlinx.serialization.**
-dontwarn com.sun.jna.**
-dontwarn org.jetbrains.skiko.**
-dontwarn org.jetbrains.skia.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn kotlin.reflect.**
-dontwarn kotlin.jvm.internal.EnhancedNullability
-dontwarn kotlin.concurrent.atomics.**
-dontwarn com.squareup.moshi.**
-dontwarn java.lang.invoke.**
-dontwarn sun.misc.**
-dontwarn sun.awt.**
-dontwarn com.apple.**
