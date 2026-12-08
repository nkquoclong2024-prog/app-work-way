# Wordway Android Release R8 / ProGuard Keep Rules

# Preserve source metadata for crash deobfuscation
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# ------------------------------------------------------------------------------
# Kotlin & kotlinx.serialization
# ------------------------------------------------------------------------------
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-dontwarn kotlinx.serialization.**

-keep,includedescriptorclasses class com.wordway.shared.**$$serializer { *; }
-keepclassmembers class com.wordway.shared.** {
    *** Companion;
}
-keepclasseswithmembers class com.wordway.shared.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class * implements kotlinx.serialization.KSerializer {
    *;
}
-keep @kotlinx.serialization.Serializable class * {
    *;
}

# ------------------------------------------------------------------------------
# KMP Shared Contracts & Canonical Enums (GlossaryTypes, Cloud/Moments DTOs)
# ------------------------------------------------------------------------------
-keep class com.wordway.shared.contracts.** { *; }
-keepclassmembers enum com.wordway.shared.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# ------------------------------------------------------------------------------
# SQLDelight Runtime & Generated Database
# ------------------------------------------------------------------------------
-keep class app.cash.sqldelight.** { *; }
-keep class com.wordway.shared.db.** { *; }
-dontwarn app.cash.sqldelight.**

# ------------------------------------------------------------------------------
# Kotlin Coroutines
# ------------------------------------------------------------------------------
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# ------------------------------------------------------------------------------
# AndroidX CameraX
# ------------------------------------------------------------------------------
-keep class androidx.camera.** { *; }
-keepclassmembers class * implements androidx.camera.core.CameraXConfig$Provider {
    public <init>();
    public androidx.camera.core.CameraXConfig getCameraXConfig();
}
-dontwarn androidx.camera.**

# ------------------------------------------------------------------------------
# Google ML Kit Face Detection, Play Integrity & Play Services
# ------------------------------------------------------------------------------
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.vision.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_face.** { *; }
-keep class com.google.android.play.core.integrity.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
-dontwarn com.google.android.play.core.integrity.**

# ------------------------------------------------------------------------------
# AndroidX Credentials & Google Identity Services (Google Sign-In for Moments)
# ------------------------------------------------------------------------------
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-dontwarn androidx.credentials.**
-dontwarn com.google.android.libraries.identity.googleid.**

# ------------------------------------------------------------------------------
# Google AI Edge LiteRT-LM & LiteRT Runtime (JNI + Kotlin API)
# ------------------------------------------------------------------------------
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
-dontwarn com.google.ai.edge.litertlm.**
-dontwarn com.google.ai.edge.litert.**

# ------------------------------------------------------------------------------
# Google MediaPipe Tasks Vision (MagicTouch InteractiveSegmenterLegacy)
# ------------------------------------------------------------------------------
-keep class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**

# ------------------------------------------------------------------------------
# Microsoft ONNX Runtime for Android (MIT License — on-device TTS/ASR)
# ------------------------------------------------------------------------------
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# ------------------------------------------------------------------------------
# Android Activity, Jetpack Compose, and AppWidget Components
# ------------------------------------------------------------------------------
-keep public class com.wordway.android.MainActivity { *; }
-keep public class com.wordway.android.widget.WordwayMomentWidgetProvider { *; }
-keep class androidx.compose.** { *; }
-dontwarn androidx.compose.**
