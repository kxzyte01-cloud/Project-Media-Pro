#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <exception>
#include <limits>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

#include "third_party/onnxruntime_c_api.h"

namespace {

constexpr const char *kLogTag = "MediaProAutoCutout";
constexpr int32_t kInputSize = 320;
constexpr int32_t kPixels = kInputSize * kInputSize;          // 102,400
constexpr int32_t kRgbaBytes = kPixels * 4;                   // 409,600
constexpr int32_t kInputFloats = kPixels * 3;                 // 307,200
constexpr int32_t kMaxThreads = 4;

// ImageNet RGB mean/std matching ailia-ai/ailia-models u2net_utils.py
constexpr float kMeanR = 0.485f;
constexpr float kMeanG = 0.456f;
constexpr float kMeanB = 0.406f;
constexpr float kInvStdR = 1.0f / 0.229f;
constexpr float kInvStdG = 1.0f / 0.224f;
constexpr float kInvStdB = 1.0f / 0.225f;

using FnOrtGetApiBase = const OrtApiBase *(*)();

struct OrtRuntimeHolder {
    void *dlHandle = nullptr;
    const OrtApi *api = nullptr;
    OrtEnv *env = nullptr;
    bool initialized = false;
    bool available = false;
};

std::mutex gOrtMutex;
OrtRuntimeHolder gOrt;

void releaseStatus(const OrtApi *api, OrtStatus *status) {
    if (status != nullptr && api != nullptr) {
        const char *msg = api->GetErrorMessage(status);
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "ORT error: %s", msg ? msg : "unknown");
        api->ReleaseStatus(status);
    }
}

bool ensureOrtLoadedLocked() {
    if (gOrt.initialized) return gOrt.available;
    gOrt.initialized = true;

    void *handle = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_NOLOAD);
    if (handle == nullptr) {
        handle = dlopen("libonnxruntime.so", RTLD_NOW);
    }
    if (handle == nullptr) {
        __android_log_print(
            ANDROID_LOG_WARN,
            kLogTag,
            "dlopen(libonnxruntime.so) failed: %s",
            dlerror() ? dlerror() : "unknown");
        return false;
    }

    auto fnGetApiBase = reinterpret_cast<FnOrtGetApiBase>(dlsym(handle, "OrtGetApiBase"));
    if (fnGetApiBase == nullptr) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "dlsym(OrtGetApiBase) failed");
        dlclose(handle);
        return false;
    }

    const OrtApiBase *base = fnGetApiBase();
    if (base == nullptr || base->GetApi == nullptr) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "OrtGetApiBase returned null");
        dlclose(handle);
        return false;
    }

    const OrtApi *api = base->GetApi(ORT_API_VERSION);
    if (api == nullptr) {
        __android_log_print(
            ANDROID_LOG_WARN,
            kLogTag,
            "OrtApi version %d unavailable in libonnxruntime.so",
            ORT_API_VERSION);
        dlclose(handle);
        return false;
    }

    OrtEnv *env = nullptr;
    OrtStatus *status = api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "MediaProAutoCutout", &env);
    if (status != nullptr || env == nullptr) {
        releaseStatus(api, status);
        dlclose(handle);
        return false;
    }

    gOrt.dlHandle = handle;
    gOrt.api = api;
    gOrt.env = env;
    gOrt.available = true;
    return true;
}

struct AutoCutoutSession {
    const OrtApi *api = nullptr;
    OrtSession *session = nullptr;
    OrtMemoryInfo *cpuMemInfo = nullptr;
    std::string inputName;
    std::string outputName;
    std::vector<float> inputNchw;
    std::vector<uint8_t> outputMask;
    std::mutex runMutex;

    ~AutoCutoutSession() {
        if (api != nullptr) {
            if (session != nullptr) api->ReleaseSession(session);
            if (cpuMemInfo != nullptr) api->ReleaseMemoryInfo(cpuMemInfo);
        }
    }
};

std::mutex gSessionMutex;
int64_t gNextHandle = 1;
std::unordered_map<int64_t, std::shared_ptr<AutoCutoutSession>> gSessions;

std::shared_ptr<AutoCutoutSession> findSession(int64_t handle) {
    if (handle <= 0) return nullptr;
    std::lock_guard<std::mutex> lock(gSessionMutex);
    auto it = gSessions.find(handle);
    return (it != gSessions.end()) ? it->second : nullptr;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_projectmediapro_app_playback_effects_AutoCutoutNativeBridge_nativeIsAvailable(
    JNIEnv *,
    jobject) {
    try {
        std::lock_guard<std::mutex> lock(gOrtMutex);
        return ensureOrtLoadedLocked() ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        return JNI_FALSE;
    }
}

JNIEXPORT jlong JNICALL
Java_com_projectmediapro_app_playback_effects_AutoCutoutNativeBridge_nativeCreate(
    JNIEnv *env,
    jobject,
    jstring jModelPath,
    jint numThreads) {
    if (jModelPath == nullptr) return 0L;
    try {
        const OrtApi *api = nullptr;
        OrtEnv *ortEnv = nullptr;
        {
            std::lock_guard<std::mutex> lock(gOrtMutex);
            if (!ensureOrtLoadedLocked()) return 0L;
            api = gOrt.api;
            ortEnv = gOrt.env;
        }

        const char *pathChars = env->GetStringUTFChars(jModelPath, nullptr);
        if (pathChars == nullptr) return 0L;
        std::string modelPath(pathChars);
        env->ReleaseStringUTFChars(jModelPath, pathChars);
        if (modelPath.empty()) return 0L;

        OrtSessionOptions *opts = nullptr;
        OrtStatus *status = api->CreateSessionOptions(&opts);
        if (status != nullptr || opts == nullptr) {
            releaseStatus(api, status);
            return 0L;
        }

        const int32_t safeThreads = std::clamp(static_cast<int32_t>(numThreads), 1, kMaxThreads);
        status = api->SetIntraOpNumThreads(opts, safeThreads);
        if (status != nullptr) {
            releaseStatus(api, status);
            api->ReleaseSessionOptions(opts);
            return 0L;
        }
        status = api->SetInterOpNumThreads(opts, 1);
        if (status != nullptr) {
            releaseStatus(api, status);
            api->ReleaseSessionOptions(opts);
            return 0L;
        }
        status = api->SetSessionGraphOptimizationLevel(opts, ORT_ENABLE_BASIC);
        if (status != nullptr) {
            releaseStatus(api, status);
            api->ReleaseSessionOptions(opts);
            return 0L;
        }

        OrtSession *session = nullptr;
        status = api->CreateSession(ortEnv, modelPath.c_str(), opts, &session);
        api->ReleaseSessionOptions(opts);
        if (status != nullptr || session == nullptr) {
            releaseStatus(api, status);
            return 0L;
        }

        OrtAllocator *allocator = nullptr;
        status = api->GetAllocatorWithDefaultOptions(&allocator);
        if (status != nullptr || allocator == nullptr) {
            releaseStatus(api, status);
            api->ReleaseSession(session);
            return 0L;
        }

        char *inNameAlloc = nullptr;
        status = api->SessionGetInputName(session, 0, allocator, &inNameAlloc);
        if (status != nullptr || inNameAlloc == nullptr) {
            releaseStatus(api, status);
            api->ReleaseSession(session);
            return 0L;
        }
        std::string inName(inNameAlloc);
        OrtStatus *freeInStatus = api->AllocatorFree(allocator, inNameAlloc);
        if (freeInStatus != nullptr) releaseStatus(api, freeInStatus);

        char *outNameAlloc = nullptr;
        status = api->SessionGetOutputName(session, 0, allocator, &outNameAlloc);
        if (status != nullptr || outNameAlloc == nullptr) {
            releaseStatus(api, status);
            api->ReleaseSession(session);
            return 0L;
        }
        std::string outName(outNameAlloc);
        OrtStatus *freeOutStatus = api->AllocatorFree(allocator, outNameAlloc);
        if (freeOutStatus != nullptr) releaseStatus(api, freeOutStatus);

        OrtMemoryInfo *memInfo = nullptr;
        status = api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &memInfo);
        if (status != nullptr || memInfo == nullptr) {
            releaseStatus(api, status);
            api->ReleaseSession(session);
            return 0L;
        }

        auto holder = std::make_shared<AutoCutoutSession>();
        holder->api = api;
        holder->session = session;
        holder->cpuMemInfo = memInfo;
        holder->inputName = std::move(inName);
        holder->outputName = std::move(outName);
        holder->inputNchw.resize(static_cast<size_t>(kInputFloats));
        holder->outputMask.resize(static_cast<size_t>(kPixels));

        std::lock_guard<std::mutex> lock(gSessionMutex);
        const int64_t handle = gNextHandle++;
        gSessions.emplace(handle, std::move(holder));
        return static_cast<jlong>(handle);
    } catch (const std::exception &ex) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "nativeCreate exception: %s", ex.what());
        return 0L;
    } catch (...) {
        return 0L;
    }
}

JNIEXPORT jbyteArray JNICALL
Java_com_projectmediapro_app_playback_effects_AutoCutoutNativeBridge_nativeSegmentRgba320(
    JNIEnv *env,
    jobject,
    jlong handle,
    jbyteArray jRgbaBytes) {
    if (jRgbaBytes == nullptr) return nullptr;
    if (env->GetArrayLength(jRgbaBytes) != kRgbaBytes) return nullptr;

    auto holder = findSession(static_cast<int64_t>(handle));
    if (!holder) return nullptr;

    try {
        std::lock_guard<std::mutex> runLock(holder->runMutex);
        const OrtApi *api = holder->api;

        std::vector<uint8_t> rgba(static_cast<size_t>(kRgbaBytes));
        env->GetByteArrayRegion(
            jRgbaBytes,
            0,
            kRgbaBytes,
            reinterpret_cast<jbyte *>(rgba.data()));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return nullptr;
        }

        // Compute max channel value matching u2net_utils.py (image / np.max(image)).
        uint8_t maxByte = 0;
        for (int32_t i = 0; i < kPixels; ++i) {
            const size_t base = static_cast<size_t>(i) * 4u;
            maxByte = std::max(maxByte, rgba[base]);
            maxByte = std::max(maxByte, rgba[base + 1u]);
            maxByte = std::max(maxByte, rgba[base + 2u]);
        }
        if (maxByte == 0) {
            jbyteArray zeroOut = env->NewByteArray(kPixels);
            if (zeroOut != nullptr) {
                std::fill(holder->outputMask.begin(), holder->outputMask.end(), uint8_t{0});
                env->SetByteArrayRegion(
                    zeroOut,
                    0,
                    kPixels,
                    reinterpret_cast<const jbyte *>(holder->outputMask.data()));
            }
            return zeroOut;
        }

        const float invMax = 1.0f / static_cast<float>(maxByte);
        float *planeR = holder->inputNchw.data();
        float *planeG = planeR + kPixels;
        float *planeB = planeG + kPixels;
        for (int32_t i = 0; i < kPixels; ++i) {
            const size_t base = static_cast<size_t>(i) * 4u;
            const float r = static_cast<float>(rgba[base]) * invMax;
            const float g = static_cast<float>(rgba[base + 1u]) * invMax;
            const float b = static_cast<float>(rgba[base + 2u]) * invMax;
            planeR[i] = (r - kMeanR) * kInvStdR;
            planeG[i] = (g - kMeanG) * kInvStdG;
            planeB[i] = (b - kMeanB) * kInvStdB;
        }

        const int64_t inputShape[4] = {1, 3, kInputSize, kInputSize};
        OrtValue *inputTensor = nullptr;
        OrtStatus *status = api->CreateTensorWithDataAsOrtValue(
            holder->cpuMemInfo,
            holder->inputNchw.data(),
            holder->inputNchw.size() * sizeof(float),
            inputShape,
            4,
            ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT,
            &inputTensor);
        if (status != nullptr || inputTensor == nullptr) {
            releaseStatus(api, status);
            return nullptr;
        }

        const char *inputNames[1] = {holder->inputName.c_str()};
        const char *outputNames[1] = {holder->outputName.c_str()};
        OrtValue *outputTensor = nullptr;
        status = api->Run(
            holder->session,
            nullptr,
            inputNames,
            &inputTensor,
            1,
            outputNames,
            1,
            &outputTensor);
        api->ReleaseValue(inputTensor);
        if (status != nullptr || outputTensor == nullptr) {
            releaseStatus(api, status);
            return nullptr;
        }

        OrtTensorTypeAndShapeInfo *typeInfo = nullptr;
        status = api->GetTensorTypeAndShape(outputTensor, &typeInfo);
        if (status != nullptr || typeInfo == nullptr) {
            releaseStatus(api, status);
            api->ReleaseValue(outputTensor);
            return nullptr;
        }

        ONNXTensorElementDataType elemType = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;
        size_t elemCount = 0;
        OrtStatus *sType = api->GetTensorElementType(typeInfo, &elemType);
        OrtStatus *sCount = api->GetTensorShapeElementCount(typeInfo, &elemCount);
        api->ReleaseTensorTypeAndShapeInfo(typeInfo);
        if (sType != nullptr || sCount != nullptr ||
            elemType != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT ||
            elemCount < static_cast<size_t>(kPixels)) {
            releaseStatus(api, sType);
            releaseStatus(api, sCount);
            api->ReleaseValue(outputTensor);
            return nullptr;
        }

        float *outData = nullptr;
        status = api->GetTensorMutableData(outputTensor, reinterpret_cast<void **>(&outData));
        if (status != nullptr || outData == nullptr) {
            releaseStatus(api, status);
            api->ReleaseValue(outputTensor);
            return nullptr;
        }

        float minVal = std::numeric_limits<float>::infinity();
        float maxVal = -std::numeric_limits<float>::infinity();
        for (int32_t i = 0; i < kPixels; ++i) {
            const float v = outData[i];
            if (std::isfinite(v)) {
                if (v < minVal) minVal = v;
                if (v > maxVal) maxVal = v;
            }
        }

        const float span = maxVal - minVal;
        if (!std::isfinite(span) || span < 1e-6f) {
            std::fill(holder->outputMask.begin(), holder->outputMask.end(), uint8_t{0});
        } else {
            const float invSpan = 1.0f / span;
            for (int32_t i = 0; i < kPixels; ++i) {
                const float raw = outData[i];
                const float norm = std::isfinite(raw)
                    ? std::clamp((raw - minVal) * invSpan, 0.0f, 1.0f)
                    : 0.0f;
                holder->outputMask[static_cast<size_t>(i)] =
                    static_cast<uint8_t>(norm * 255.0f + 0.5f);
            }
        }
        api->ReleaseValue(outputTensor);

        jbyteArray result = env->NewByteArray(kPixels);
        if (result == nullptr) return nullptr;
        env->SetByteArrayRegion(
            result,
            0,
            kPixels,
            reinterpret_cast<const jbyte *>(holder->outputMask.data()));
        return result;
    } catch (const std::exception &ex) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "nativeSegmentRgba320 exception: %s", ex.what());
        return nullptr;
    } catch (...) {
        return nullptr;
    }
}

JNIEXPORT void JNICALL
Java_com_projectmediapro_app_playback_effects_AutoCutoutNativeBridge_nativeDestroy(
    JNIEnv *,
    jobject,
    jlong handle) {
    if (handle <= 0) return;
    try {
        std::shared_ptr<AutoCutoutSession> toRelease;
        {
            std::lock_guard<std::mutex> lock(gSessionMutex);
            auto it = gSessions.find(static_cast<int64_t>(handle));
            if (it != gSessions.end()) {
                toRelease = std::move(it->second);
                gSessions.erase(it);
            }
        }
        // Destroyed outside gSessionMutex; any active nativeSegmentRgba320 holds its own shared_ptr.
    } catch (...) {
        // Never allow C++ exceptions to cross JNI boundary.
    }
}

}  // extern "C"
