# kotlinx.serialization ships its own consumer ProGuard/R8 rules inside the library artifact.
# CI runs `assembleRelease` with isMinifyEnabled = true to verify R8 shrinking + serialization.


# Keep the native JNI bridge for offline vocal source separation (Spleeter / UVR MDX-Net).
-keep class com.projectmediapro.feature.captions.SherpaSourceSeparationNativeBridge { *; }
-keep class com.projectmediapro.app.playback.dsp.NativeVoiceDenoiser { *; }
-keep class com.projectmediapro.app.playback.dsp.NativePitchShifter { *; }
-keep class com.projectmediapro.app.editor.NativeInkStrokeModeler { *; }
-keep class com.projectmediapro.app.playback.effects.AutoCutoutNativeBridge { *; }
-keep class com.projectmediapro.app.playback.effects.DepthBlurNativeBridge { *; }


# Keep sherpa-onnx Kotlin/Java JNI classes and native methods for R8 release builds.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}


# commons-compress 1.26.2 optionally references unbundled codecs/OSGi; silence R8 missing-class errors.
-dontwarn org.tukaani.xz.**
-dontwarn org.brotli.dec.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.objectweb.asm.**
-dontwarn org.osgi.framework.**


# Keep Kotlin serialization metadata & enum valueOf/values used across schema v1 JSON.
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations
-keepclassmembers enum com.projectmediapro.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}


# Keep every custom Media3 GL effect (chroma key, optical flow, live grade, rain glass).
-keep class com.projectmediapro.app.data.export.**GlEffect** { *; }
-keep class com.projectmediapro.app.playback.effects.**GlEffect** { *; }
