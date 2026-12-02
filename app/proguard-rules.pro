# kotlinx.serialization ships its own consumer ProGuard/R8 rules inside the library artifact.
# CI runs `assembleRelease` with isMinifyEnabled = true to verify R8 shrinking + serialization.


# Keep the native JNI bridge for offline Open Whisper (whisper.cpp) — names must match C++ symbols.
-keep class com.projectmediapro.feature.captions.WhisperNativeBridge { *; }


# Keep Kotlin serialization metadata & enum valueOf/values used across schema v1 JSON.
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations
-keepclassmembers enum com.projectmediapro.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}


# Keep every custom Media3 GL effect (chroma key, optical flow, live grade, rain glass).
-keep class com.projectmediapro.app.data.export.**GlEffect** { *; }
-keep class com.projectmediapro.app.editor.**GlEffect** { *; }
