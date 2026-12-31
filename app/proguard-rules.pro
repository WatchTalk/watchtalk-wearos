# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.watchtalk.wear.**$$serializer { *; }
-keepclassmembers class com.watchtalk.wear.** {
    *** Companion;
}
-keepclasseswithmembers class com.watchtalk.wear.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Concentus pure-Java Opus codec & OkHttp platform warnings
-keep class io.github.jaredmdobson.concentus.** { *; }
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Keep Native C libopus JNI bridge (Java_com_watchtalk_wear_audio_NativeOpus_*)
-keep class com.watchtalk.wear.audio.NativeOpus { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
