-keep class com.hyouka.quasarplayer.data.** { *; }
-keep class com.hyouka.quasarplayer.source.** { *; }
-keep class com.hyouka.quasarplayer.sync.** { *; }
-keep class androidx.media3.** { *; }
-keep class com.yausername.youtubedl_android.** { *; }
-keep class com.yausername.ffmpeg.** { *; }
-keepclassmembers class * { @com.squareup.moshi.Json <fields>; }
-keep class kotlin.Metadata { *; }
-keep class com.hyouka.quasarplayer.ui.settings.** { *; }
-keep class io.ktor.** { *; }
-keep,includedescriptorclasses class com.hyouka.quasarplayer.**$$serializer { *; }
-keepclassmembers class com.hyouka.quasarplayer.** {
    *** Companion;
}
-keepclasseswithmembers class com.hyouka.quasarplayer.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.fasterxml.jackson.** { *; }
-keep class org.apache.commons.compress.** { *; }
-keep class org.jaudiotagger.** { *; }
-dontwarn com.fasterxml.jackson.**
-dontwarn java.beans.**
-dontwarn org.w3c.dom.**
-dontwarn org.apache.commons.compress.**
-dontwarn org.jaudiotagger.**
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
-dontwarn kotlinx.serialization.**
