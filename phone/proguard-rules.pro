# Keep Kotlinx Serialization & Concentus fallback classes intact if R8 is later enabled.
-keepattributes *Annotation*,InnerClasses,Signature
-dontwarn io.github.jaredmdobson.concentus.**
-keep class com.watchtalk.wear.audio.NativeOpus { *; }
