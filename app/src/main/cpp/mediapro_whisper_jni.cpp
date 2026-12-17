#include <jni.h>
#include <atomic>
#include <cstring>
#include <new>
#include "whisper.h"


namespace {
// Lock-free abort flag: written by the Kotlin deletion/cancel path, read by whisper's
// abort callback on the inference thread. Never takes a mutex, so it cannot deadlock
// against the Java-side native lock held during transcription.
std::atomic<bool> g_whisper_abort{false};


bool mediapro_whisper_abort_cb(void *user_data) {
    if (user_data != nullptr) {
        auto *call_abort = reinterpret_cast<std::atomic<bool> *>(user_data);
        if (call_abort->load(std::memory_order_relaxed)) {
            return true;
        }
    }
    return g_whisper_abort.load(std::memory_order_relaxed);
}
} // namespace


extern "C" {


JNIEXPORT void JNICALL
Java_com_projectmediapro_feature_captions_WhisperNativeBridge_nativeRequestAbort(
        JNIEnv * /* env */,
        jobject /* thiz */) {
    g_whisper_abort.store(true, std::memory_order_relaxed);
}

JNIEXPORT jlong JNICALL
Java_com_projectmediapro_feature_captions_WhisperNativeBridge_nativeCreateAbortFlag(
        JNIEnv * /* env */,
        jobject /* thiz */) {
    auto *flag = new (std::nothrow) std::atomic<bool>(false);
    return reinterpret_cast<jlong>(flag);
}

JNIEXPORT void JNICALL
Java_com_projectmediapro_feature_captions_WhisperNativeBridge_nativeSetAbortFlag(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong flagPtr) {
    if (flagPtr != 0L) {
        reinterpret_cast<std::atomic<bool> *>(flagPtr)->store(true, std::memory_order_relaxed);
    }
}

JNIEXPORT void JNICALL
Java_com_projectmediapro_feature_captions_WhisperNativeBridge_nativeDestroyAbortFlag(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong flagPtr) {
    if (flagPtr != 0L) {
        delete reinterpret_cast<std::atomic<bool> *>(flagPtr);
    }
}


JNIEXPORT jlong JNICALL
Java_com_projectmediapro_feature_captions_WhisperNativeBridge_nativeInitContext(
        JNIEnv *env,
        jobject /* thiz */,
        jstring modelPathStr) {
    if (modelPathStr == nullptr) {
        return 0L;
    }
    const char *modelPath = env->GetStringUTFChars(modelPathStr, nullptr);
    if (modelPath == nullptr) {
        return 0L;
    }
    struct whisper_context_params cparams = whisper_context_default_params();
    g_whisper_abort.store(false, std::memory_order_relaxed);
    struct whisper_context *ctx = whisper_init_from_file_with_params(modelPath, cparams);
    env->ReleaseStringUTFChars(modelPathStr, modelPath);
    return reinterpret_cast<jlong>(ctx);
}


JNIEXPORT void JNICALL
Java_com_projectmediapro_feature_captions_WhisperNativeBridge_nativeFreeContext(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong contextPtr) {
    if (contextPtr == 0L) {
        return;
    }
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    whisper_free(ctx);
}


JNIEXPORT jint JNICALL
Java_com_projectmediapro_feature_captions_WhisperNativeBridge_nativeFullTranscribe(
        JNIEnv *env,
        jobject /* thiz */,
        jlong contextPtr,
        jint numThreads,
        jfloatArray audioData,
        jlong abortFlagPtr) {
    if (contextPtr == 0L || audioData == nullptr) {
        return -1;
    }
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    const jsize length = env->GetArrayLength(audioData);
    if (length <= 0) {
        return 0;
    }
    jfloat *samples = env->GetFloatArrayElements(audioData, nullptr);
    if (samples == nullptr) {
        return -2;
    }


    struct whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = (numThreads > 0 && numThreads <= 6) ? numThreads : 4;
    params.print_progress = false;
    params.print_special = false;
    params.print_realtime = false;
    params.print_timestamps = false;
    params.translate = false;
    params.language = "auto";
    params.no_context = true;
    params.single_segment = false;
    params.token_timestamps = false;
    params.greedy.best_of = 1;
    // Single-pass greedy decoding avoids multi-retry temperature stalls on 4 GB RAM phones.
    params.temperature = 0.0f;
    params.temperature_inc = 0.0f;
    params.max_initial_ts = 1.0f;
    params.suppress_blank = true;
    params.suppress_nst = true;
    // Per-call abort flag via abort_callback_user_data prevents cross-job abort races.
    params.abort_callback = mediapro_whisper_abort_cb;
    params.abort_callback_user_data = reinterpret_cast<void *>(abortFlagPtr);


    const int result = whisper_full(ctx, params, samples, static_cast<int>(length));
    env->ReleaseFloatArrayElements(audioData, samples, JNI_ABORT);
    return result;
}


JNIEXPORT jint JNICALL
Java_com_projectmediapro_feature_captions_WhisperNativeBridge_nativeGetSegmentCount(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong contextPtr) {
    if (contextPtr == 0L) {
        return 0;
    }
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    return whisper_full_n_segments(ctx);
}


JNIEXPORT jbyteArray JNICALL
Java_com_projectmediapro_feature_captions_WhisperNativeBridge_nativeGetSegmentTextBytes(
        JNIEnv *env,
        jobject /* thiz */,
        jlong contextPtr,
        jint index) {
    if (contextPtr == 0L || index < 0) {
        return env->NewByteArray(0);
    }
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    if (index >= whisper_full_n_segments(ctx)) {
        return env->NewByteArray(0);
    }
    const char *text = whisper_full_get_segment_text(ctx, index);
    if (text == nullptr) {
        return env->NewByteArray(0);
    }
    const jsize len = static_cast<jsize>(std::strlen(text));
    jbyteArray out = env->NewByteArray(len);
    if (out != nullptr && len > 0) {
        env->SetByteArrayRegion(out, 0, len, reinterpret_cast<const jbyte *>(text));
    }
    return out;
}


JNIEXPORT jlong JNICALL
Java_com_projectmediapro_feature_captions_WhisperNativeBridge_nativeGetSegmentT0Ms(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong contextPtr,
        jint index) {
    if (contextPtr == 0L || index < 0) {
        return 0L;
    }
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    if (index >= whisper_full_n_segments(ctx)) {
        return 0L;
    }
    // whisper_full_get_segment_t0 returns centiseconds (10 ms units).
    return static_cast<jlong>(whisper_full_get_segment_t0(ctx, index)) * 10L;
}


JNIEXPORT jlong JNICALL
Java_com_projectmediapro_feature_captions_WhisperNativeBridge_nativeGetSegmentT1Ms(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong contextPtr,
        jint index) {
    if (contextPtr == 0L || index < 0) {
        return 0L;
    }
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    if (index >= whisper_full_n_segments(ctx)) {
        return 0L;
    }
    return static_cast<jlong>(whisper_full_get_segment_t1(ctx, index)) * 10L;
}


} // extern "C"
