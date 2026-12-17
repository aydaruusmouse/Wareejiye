# ---- Keep rules for Wareejiye release (R8 obfuscation on) ----

# JS bridge is referenced by name from WebView JavaScript.
-keepclassmembers class com.wareejiye.system.bridge.HageBridge { *; }

# Room entities: their field names map to DB columns; keep them intact.
-keep class com.wareejiye.system.data.** { *; }

# Keep enum machinery (valueOf / values used across the app).
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep annotations and generic signatures (needed by Room/reflection-lite).
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# Silence notes for optional desugaring/okio classes if pulled transitively.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Optional annotations referenced by Tink (security-crypto); not needed at runtime.
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.annotations.**
