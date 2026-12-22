#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <cstdint>
#include <cstring>
#include <exception>
#include <limits>
#include <memory>
#include <mutex>
#include <unordered_map>

namespace {

constexpr const char *kLogTag = "MediaProSourceSep";
// Cap a single native chunk at ~60s @ 48 kHz (2,880,000 samples per channel) to bound
// native heap allocations and prevent integer overflow on untrusted/malformed callers.
constexpr int32_t kMaxChunkSamples = 48000 * 60;
// Allow up to 2x output upsampling (e.g. 24 kHz -> 48 kHz) while preventing multi-GB NewFloatArray allocations.
constexpr int32_t kMaxOutputSamplesPerChannel = kMaxChunkSamples * 2;

// Exact ABI-matched structs from k2-fsa/sherpa-onnx v2.0.2 sherpa-onnx/c-api/c-api.h
// (lines 4847-4962). Keep synchronized with SHERPA_VERSION in scripts/fetch_native_deps.sh.
struct SherpaOnnxOfflineSourceSeparationSpleeterModelConfig {
    const char *vocals;
    const char *accompaniment;
};

struct SherpaOnnxOfflineSourceSeparationUvrModelConfig {
    const char *model;
};

struct SherpaOnnxOfflineSourceSeparationModelConfig {
    SherpaOnnxOfflineSourceSeparationSpleeterModelConfig spleeter;
    SherpaOnnxOfflineSourceSeparationUvrModelConfig uvr;
    int32_t num_threads;
    int32_t debug;
    const char *provider;
};

struct SherpaOnnxOfflineSourceSeparationConfig {
    SherpaOnnxOfflineSourceSeparationModelConfig model;
};

struct SherpaOnnxOfflineSourceSeparation;

struct SherpaOnnxSourceSeparationStem {
    float **samples;
    int32_t num_channels;
    int32_t n;
};

struct SherpaOnnxSourceSeparationOutput {
    const SherpaOnnxSourceSeparationStem *stems;
    int32_t num_stems;
    int32_t sample_rate;
};

using FnCreate = const SherpaOnnxOfflineSourceSeparation *(*)(
    const SherpaOnnxOfflineSourceSeparationConfig *);
using FnDestroy = void (*)(const SherpaOnnxOfflineSourceSeparation *);
using FnGetSampleRate = int32_t (*)(const SherpaOnnxOfflineSourceSeparation *);
using FnGetNumStems = int32_t (*)(const SherpaOnnxOfflineSourceSeparation *);
using FnProcess = const SherpaOnnxSourceSeparationOutput *(*)(
    const SherpaOnnxOfflineSourceSeparation *,
    const float *const *,
    int32_t,
    int32_t,
    int32_t);
using FnDestroyOutput = void (*)(const SherpaOnnxSourceSeparationOutput *);

struct SourceSepCApi {
    void *dlHandle = nullptr;
    FnCreate create = nullptr;
    FnDestroy destroy = nullptr;
    FnGetSampleRate getSampleRate = nullptr;
    FnGetNumStems getNumStems = nullptr;
    FnProcess process = nullptr;
    FnDestroyOutput destroyOutput = nullptr;
    bool initialized = false;
    bool available = false;
};

std::mutex g_apiMutex;
SourceSepCApi g_api;
struct HandleEntry {
    const SherpaOnnxOfflineSourceSeparation *ptr;
    std::mutex processMutex;
    explicit HandleEntry(const SherpaOnnxOfflineSourceSeparation *p) : ptr(p) {}
    ~HandleEntry() {
        if (ptr != nullptr && g_api.destroy != nullptr) {
            try {
                g_api.destroy(ptr);
            } catch (...) {
                __android_log_print(ANDROID_LOG_ERROR, kLogTag, "C++ exception destroying separator handle");
            }
        }
    }
};

std::mutex g_handlesMutex;
std::unordered_map<uintptr_t, std::shared_ptr<HandleEntry>> g_activeHandles;

bool ensureCApiLoaded() {
    std::lock_guard<std::mutex> lock(g_apiMutex);
    if (g_api.initialized) {
        return g_api.available;
    }
    g_api.initialized = true;

    bool ownsHandle = false;
    void *handle = dlopen("libsherpa-onnx-c-api.so", RTLD_NOW | RTLD_NOLOAD);
    if (handle == nullptr) {
        handle = dlopen("libsherpa-onnx-c-api.so", RTLD_NOW);
        ownsHandle = (handle != nullptr);
    }
    if (handle == nullptr) {
        const char *err = dlerror();
        __android_log_print(ANDROID_LOG_WARN, kLogTag,
                            "dlopen(libsherpa-onnx-c-api.so) failed: %s",
                            err != nullptr ? err : "unknown");
        return false;
    }

    auto create = reinterpret_cast<FnCreate>(
        dlsym(handle, "SherpaOnnxCreateOfflineSourceSeparation"));
    auto destroy = reinterpret_cast<FnDestroy>(
        dlsym(handle, "SherpaOnnxDestroyOfflineSourceSeparation"));
    auto getSampleRate = reinterpret_cast<FnGetSampleRate>(
        dlsym(handle, "SherpaOnnxOfflineSourceSeparationGetOutputSampleRate"));
    auto getNumStems = reinterpret_cast<FnGetNumStems>(
        dlsym(handle, "SherpaOnnxOfflineSourceSeparationGetNumberOfStems"));
    auto process = reinterpret_cast<FnProcess>(
        dlsym(handle, "SherpaOnnxOfflineSourceSeparationProcess"));
    auto destroyOutput = reinterpret_cast<FnDestroyOutput>(
        dlsym(handle, "SherpaOnnxDestroySourceSeparationOutput"));

    if (create == nullptr || destroy == nullptr || getSampleRate == nullptr ||
        getNumStems == nullptr || process == nullptr || destroyOutput == nullptr) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag,
                            "Missing SherpaOnnxOfflineSourceSeparation symbols in libsherpa-onnx-c-api.so");
        if (ownsHandle) {
            dlclose(handle);
        }
        return false;
    }

    g_api.dlHandle = handle;
    g_api.create = create;
    g_api.destroy = destroy;
    g_api.getSampleRate = getSampleRate;
    g_api.getNumStems = getNumStems;
    g_api.process = process;
    g_api.destroyOutput = destroyOutput;
    g_api.available = true;
    return true;
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_projectmediapro_feature_captions_SherpaSourceSeparationNativeBridge_nativeIsCApiAvailable(
        JNIEnv * /* env */,
        jobject /* thiz */) {
    return ensureCApiLoaded() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_com_projectmediapro_feature_captions_SherpaSourceSeparationNativeBridge_nativeCreateSpleeter(
        JNIEnv *env,
        jobject /* thiz */,
        jstring vocalsModelPathStr,
        jstring accompanimentModelPathStr,
        jint numThreads) {
    if (!ensureCApiLoaded() || vocalsModelPathStr == nullptr || accompanimentModelPathStr == nullptr) {
        return 0L;
    }
    const char *vocalsPath = env->GetStringUTFChars(vocalsModelPathStr, nullptr);
    if (vocalsPath == nullptr) {
        return 0L;
    }
    const char *accompanimentPath = env->GetStringUTFChars(accompanimentModelPathStr, nullptr);
    if (accompanimentPath == nullptr) {
        env->ReleaseStringUTFChars(vocalsModelPathStr, vocalsPath);
        return 0L;
    }

    SherpaOnnxOfflineSourceSeparationConfig cfg{};
    cfg.model.spleeter.vocals = vocalsPath;
    cfg.model.spleeter.accompaniment = accompanimentPath;
    cfg.model.uvr.model = "";
    cfg.model.num_threads = (numThreads > 0) ? (numThreads > 8 ? 8 : numThreads) : 2;
    cfg.model.debug = 0;
    cfg.model.provider = "cpu";

    const SherpaOnnxOfflineSourceSeparation *ss = nullptr;
    try {
        ss = g_api.create(&cfg);
    } catch (const std::exception &e) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "C++ exception creating Spleeter separator: %s", e.what());
    } catch (...) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Unknown C++ exception creating Spleeter separator");
    }
    env->ReleaseStringUTFChars(accompanimentModelPathStr, accompanimentPath);
    env->ReleaseStringUTFChars(vocalsModelPathStr, vocalsPath);
    if (ss == nullptr) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "Failed to create Spleeter separator");
        return 0L;
    }
    try {
        auto entry = std::make_shared<HandleEntry>(ss);
        ss = nullptr; // Ownership transferred to HandleEntry; destructor releases on emplace failure.
        std::lock_guard<std::mutex> lock(g_handlesMutex);
        g_activeHandles.emplace(reinterpret_cast<uintptr_t>(entry->ptr), entry);
        return reinterpret_cast<jlong>(entry->ptr);
    } catch (const std::exception &e) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "C++ exception registering Spleeter handle: %s", e.what());
    } catch (...) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Unknown C++ exception registering Spleeter handle");
    }
    if (ss != nullptr && g_api.destroy != nullptr) {
        try {
            g_api.destroy(ss);
        } catch (...) {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag, "C++ exception cleaning up Spleeter handle");
        }
    }
    return 0L;
}

JNIEXPORT jlong JNICALL
Java_com_projectmediapro_feature_captions_SherpaSourceSeparationNativeBridge_nativeCreateUvr(
        JNIEnv *env,
        jobject /* thiz */,
        jstring uvrModelPathStr,
        jint numThreads) {
    if (!ensureCApiLoaded() || uvrModelPathStr == nullptr) {
        return 0L;
    }
    const char *uvrPath = env->GetStringUTFChars(uvrModelPathStr, nullptr);
    if (uvrPath == nullptr) {
        return 0L;
    }

    SherpaOnnxOfflineSourceSeparationConfig cfg{};
    cfg.model.spleeter.vocals = "";
    cfg.model.spleeter.accompaniment = "";
    cfg.model.uvr.model = uvrPath;
    cfg.model.num_threads = (numThreads > 0) ? (numThreads > 8 ? 8 : numThreads) : 2;
    cfg.model.debug = 0;
    cfg.model.provider = "cpu";

    const SherpaOnnxOfflineSourceSeparation *ss = nullptr;
    try {
        ss = g_api.create(&cfg);
    } catch (const std::exception &e) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "C++ exception creating UVR separator: %s", e.what());
    } catch (...) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Unknown C++ exception creating UVR separator");
    }
    env->ReleaseStringUTFChars(uvrModelPathStr, uvrPath);
    if (ss == nullptr) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "Failed to create UVR MDX-Net separator");
        return 0L;
    }
    try {
        auto entry = std::make_shared<HandleEntry>(ss);
        ss = nullptr; // Ownership transferred to HandleEntry; destructor releases on emplace failure.
        std::lock_guard<std::mutex> lock(g_handlesMutex);
        g_activeHandles.emplace(reinterpret_cast<uintptr_t>(entry->ptr), entry);
        return reinterpret_cast<jlong>(entry->ptr);
    } catch (const std::exception &e) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "C++ exception registering UVR handle: %s", e.what());
    } catch (...) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Unknown C++ exception registering UVR handle");
    }
    if (ss != nullptr && g_api.destroy != nullptr) {
        try {
            g_api.destroy(ss);
        } catch (...) {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag, "C++ exception cleaning up UVR handle");
        }
    }
    return 0L;
}

JNIEXPORT jfloatArray JNICALL
Java_com_projectmediapro_feature_captions_SherpaSourceSeparationNativeBridge_nativeProcessStereoVocals(
        JNIEnv *env,
        jobject /* thiz */,
        jlong handle,
        jfloatArray leftArr,
        jfloatArray rightArr,
        jint sampleRate,
        jintArray outSampleRateArr) {
    if (!ensureCApiLoaded() || handle == 0L || leftArr == nullptr || rightArr == nullptr ||
        sampleRate < 8000 || sampleRate > 96000) {
        return nullptr;
    }
    const jsize leftLen = env->GetArrayLength(leftArr);
    const jsize rightLen = env->GetArrayLength(rightArr);
    if (leftLen <= 0 || leftLen != rightLen || leftLen > kMaxChunkSamples) {
        return nullptr;
    }

    jfloat *leftPtr = env->GetFloatArrayElements(leftArr, nullptr);
    if (leftPtr == nullptr) {
        return nullptr;
    }
    jfloat *rightPtr = env->GetFloatArrayElements(rightArr, nullptr);
    if (rightPtr == nullptr) {
        env->ReleaseFloatArrayElements(leftArr, leftPtr, JNI_ABORT);
        return nullptr;
    }

    std::shared_ptr<HandleEntry> handleRef;
    {
        std::lock_guard<std::mutex> lock(g_handlesMutex);
        auto it = g_activeHandles.find(static_cast<uintptr_t>(handle));
        if (it == g_activeHandles.end()) {
            env->ReleaseFloatArrayElements(rightArr, rightPtr, JNI_ABORT);
            env->ReleaseFloatArrayElements(leftArr, leftPtr, JNI_ABORT);
            return nullptr;
        }
        handleRef = it->second;
    }
    const float *channels[2] = {leftPtr, rightPtr};
    const auto *ss = handleRef->ptr;
    const SherpaOnnxSourceSeparationOutput *out = nullptr;
    try {
        // Serialize concurrent process calls on the same native separator handle.
        std::lock_guard<std::mutex> processLock(handleRef->processMutex);
        out = g_api.process(ss, channels, 2, static_cast<int32_t>(leftLen), static_cast<int32_t>(sampleRate));
    } catch (const std::exception &e) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "C++ exception during vocal separation: %s", e.what());
    } catch (...) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Unknown C++ exception during vocal separation");
    }

    env->ReleaseFloatArrayElements(rightArr, rightPtr, JNI_ABORT);
    env->ReleaseFloatArrayElements(leftArr, leftPtr, JNI_ABORT);

    if (out == nullptr) {
        return nullptr;
    }

    jfloatArray packedResult = nullptr;
    if (out->stems != nullptr && out->num_stems >= 1) {
        // sherpa-onnx contract: stems[0] is vocals for both Spleeter 2-stems and UVR MDX-Net.
        const SherpaOnnxSourceSeparationStem &vocals = out->stems[0];
        if (vocals.samples != nullptr && vocals.num_channels >= 1 &&
            vocals.n > 0 && vocals.n <= kMaxOutputSamplesPerChannel &&
            vocals.samples[0] != nullptr) {
            const jsize outN = static_cast<jsize>(vocals.n);
            const jsize totalLen = outN * 2;
            packedResult = env->NewFloatArray(totalLen);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                packedResult = nullptr;
            }
            if (packedResult != nullptr) {
                env->SetFloatArrayRegion(packedResult, 0, outN, vocals.samples[0]);
                if (env->ExceptionCheck()) {
                    env->ExceptionClear();
                    packedResult = nullptr;
                } else {
                    const float *rightSrc = (vocals.num_channels >= 2 && vocals.samples[1] != nullptr)
                        ? vocals.samples[1]
                        : vocals.samples[0];
                    env->SetFloatArrayRegion(packedResult, outN, outN, rightSrc);
                    if (env->ExceptionCheck()) {
                        env->ExceptionClear();
                        packedResult = nullptr;
                    } else if (outSampleRateArr != nullptr && env->GetArrayLength(outSampleRateArr) >= 1) {
                        const jint outSr = out->sample_rate > 0 ? static_cast<jint>(out->sample_rate) : sampleRate;
                        env->SetIntArrayRegion(outSampleRateArr, 0, 1, &outSr);
                        if (env->ExceptionCheck()) {
                            env->ExceptionClear();
                            packedResult = nullptr;
                        }
                    }
                }
            }
        }
    }

    try {
        g_api.destroyOutput(out);
    } catch (...) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "C++ exception destroying separation output");
    }
    return packedResult;
}

JNIEXPORT void JNICALL
Java_com_projectmediapro_feature_captions_SherpaSourceSeparationNativeBridge_nativeDestroy(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong handle) {
    if (handle == 0L || !ensureCApiLoaded()) {
        return;
    }
    std::shared_ptr<HandleEntry> removed;
    {
        std::lock_guard<std::mutex> lock(g_handlesMutex);
        auto it = g_activeHandles.find(static_cast<uintptr_t>(handle));
        if (it == g_activeHandles.end()) {
            return;
        }
        removed = std::move(it->second);
        g_activeHandles.erase(it);
    }
    // Destruction happens outside g_handlesMutex when the last shared_ptr ref drops.
    removed.reset();
}

} // extern "C"
