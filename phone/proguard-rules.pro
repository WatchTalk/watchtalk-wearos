-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.watchtalk.phone.**$$serializer { *; }
-keepclassmembers class com.watchtalk.phone.** {
    *** Companion;
}
-keepclasseswithmembers class com.watchtalk.phone.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Native C libopus JNI & Concentus fallback
-keep class com.watchtalk.wear.audio.NativeOpus { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class io.github.jaredmdobson.concentus.** { *; }

-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
