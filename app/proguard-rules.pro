# Frame Launcher release R8 / ProGuard rules

# kotlinx-serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class app.frame.launcher.**$$serializer { *; }
-keepclassmembers class app.frame.launcher.** {
    *** Companion;
}
-keepclasseswithmembers class app.frame.launcher.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class app.frame.launcher.** { *; }

# Ktor Client (uses bundled consumer keep rules; silence optional JVM/SLF4J warnings)
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**

# Coil 3 (uses bundled consumer keep rules)
-dontwarn coil3.**

# Kotlin coroutines
-dontwarn kotlinx.coroutines.**

# WebView JavaScript bridge (in-Frame trailer player, §8.16): keep @JavascriptInterface methods
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
