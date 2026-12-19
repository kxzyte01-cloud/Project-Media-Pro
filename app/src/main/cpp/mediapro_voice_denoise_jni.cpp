#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <atomic>
#include <memory>
#include <mutex>
#include <new>
#include <unordered_map>
#include <vector>

namespace {

constexpr float kPi = 3.14159265358979323846f;
constexpr int kMinSampleRate = 8000;
constexpr int kMaxSampleRate = 96000;
constexpr int kMaxChannels = 8;
constexpr int kMaxFramesPerCall = 48000 * 10; // 10 s safety cap per JNI call

void fftRadix2(std::vector<float>& re, std::vector<float>& im, bool inverse) {
    const int n = static_cast<int>(re.size());
    int j = 0;
    for (int i = 1; i < n; ++i) {
        int bit = n >> 1;
        while (j & bit) {
            j ^= bit;
            bit >>= 1;
        }
        j ^= bit;
        if (i < j) {
            std::swap(re[i], re[j]);
            std::swap(im[i], im[j]);
        }
    }

    const float sign = inverse ? 1.0f : -1.0f;
    for (int len = 2; len <= n; len <<= 1) {
        const float ang = sign * (2.0f * kPi / static_cast<float>(len));
        const float wLenRe = std::cos(ang);
        const float wLenIm = std::sin(ang);
        const int half = len >> 1;
        for (int i = 0; i < n; i += len) {
            float wRe = 1.0f;
            float wIm = 0.0f;
            for (int k = 0; k < half; ++k) {
                const int uIdx = i + k;
                const int vIdx = uIdx + half;
                const float vRe = re[vIdx] * wRe - im[vIdx] * wIm;
                const float vIm = re[vIdx] * wIm + im[vIdx] * wRe;
                re[vIdx] = re[uIdx] - vRe;
                im[vIdx] = im[uIdx] - vIm;
                re[uIdx] += vRe;
                im[uIdx] += vIm;
                const float nextWRe = wRe * wLenRe - wIm * wLenIm;
                wIm = wRe * wLenIm + wIm * wLenRe;
                wRe = nextWRe;
            }
        }
    }

    if (inverse) {
        const float invN = 1.0f / static_cast<float>(n);
        for (int i = 0; i < n; ++i) {
            re[i] *= invN;
            im[i] *= invN;
        }
    }
}

struct ChannelDenoiserState {
    int fftSize = 1024;
    int hopSize = 512;
    int bins = 513;
    int sampleRate = 48000;
    int inCursor = 0;
    int framesSeen = 0;

    std::vector<float> window;
    std::vector<float> inRing;     // length = fftSize (holds previous hop + incoming hop)
    std::vector<float> olaTail;    // length = hopSize (previous overlap-add tail)
    std::vector<float> outHop;     // length = hopSize (ready output samples)
    std::vector<float> fftRe;
    std::vector<float> fftIm;
    std::vector<float> noisePsd;
    std::vector<float> prevGain;
    std::vector<float> prevPostSnr;

    void init(int sr) {
        sampleRate = std::clamp(sr, kMinSampleRate, kMaxSampleRate);
        fftSize = (sampleRate <= 24000) ? 512 : 1024;
        hopSize = fftSize / 2;
        bins = hopSize + 1;

        window.resize(fftSize);
        // Periodic sqrt-Hann analysis/synthesis window: w[i]^2 + w[i + hop]^2 == 1.0 everywhere.
        for (int i = 0; i < fftSize; ++i) {
            const float h = 0.5f * (1.0f - std::cos(2.0f * kPi * static_cast<float>(i) / static_cast<float>(fftSize)));
            window[i] = std::sqrt(std::max(0.0f, h));
        }

        inRing.assign(fftSize, 0.0f);
        olaTail.assign(hopSize, 0.0f);
        outHop.assign(hopSize, 0.0f);
        fftRe.assign(fftSize, 0.0f);
        fftIm.assign(fftSize, 0.0f);
        noisePsd.assign(bins, 1e-6f);
        prevGain.assign(bins, 1.0f);
        prevPostSnr.assign(bins, 1.0f);
        inCursor = 0;
        framesSeen = 0;
    }

    void reset() {
        std::fill(inRing.begin(), inRing.end(), 0.0f);
        std::fill(olaTail.begin(), olaTail.end(), 0.0f);
        std::fill(outHop.begin(), outHop.end(), 0.0f);
        std::fill(noisePsd.begin(), noisePsd.end(), 1e-6f);
        std::fill(prevGain.begin(), prevGain.end(), 1.0f);
        std::fill(prevPostSnr.begin(), prevPostSnr.end(), 1.0f);
        inCursor = 0;
        framesSeen = 0;
    }

    void processHop(float strength) {
        const float s = std::clamp(strength, 0.0f, 1.0f);
        for (int i = 0; i < fftSize; ++i) {
            fftRe[i] = inRing[i] * window[i];
            fftIm[i] = 0.0f;
        }
        fftRadix2(fftRe, fftIm, false);

        // Adaptive SpeexDSP / Ephraim-Malah decision-directed Wiener spectral gain.
        const float minGain = std::pow(10.0f, (-18.0f * s) / 20.0f); // up to -18 dB suppression floor
        const float overSub = 1.0f + 1.15f * s;
        const float alphaDd = 0.96f;
        const float binHz = static_cast<float>(sampleRate) / static_cast<float>(fftSize);

        for (int k = 0; k < bins; ++k) {
            const float re = fftRe[k];
            const float im = fftIm[k];
            const float mag2 = re * re + im * im;

            if (framesSeen < 4) {
                // Fast initial noise floor seed during the first ~40 ms.
                noisePsd[k] = (framesSeen == 0)
                    ? std::max(mag2, 1e-8f)
                    : (0.65f * noisePsd[k] + 0.35f * mag2);
            } else {
                const float ratio = mag2 / std::max(noisePsd[k], 1e-10f);
                // Fast downward tracking, slow upward tracking only when speech presence is low.
                if (mag2 < noisePsd[k]) {
                    noisePsd[k] = 0.82f * noisePsd[k] + 0.18f * mag2;
                } else if (ratio < 2.2f) {
                    noisePsd[k] = 0.985f * noisePsd[k] + 0.015f * mag2;
                } else {
                    noisePsd[k] = 0.9985f * noisePsd[k] + 0.0015f * mag2;
                }
            }
            noisePsd[k] = std::max(noisePsd[k], 1e-10f);

            const float postSnr = std::min(mag2 / (noisePsd[k] * overSub), 100.0f);
            const float priorTerm = prevGain[k] * prevGain[k] * prevPostSnr[k];
            const float instTerm = std::max(postSnr - 1.0f, 0.0f);
            const float xi = std::max(0.0f, alphaDd * priorTerm + (1.0f - alphaDd) * instTerm);

            // Speech-presence probability soft boost in fundamental voice band (85 Hz - 4.5 kHz).
            const float freq = static_cast<float>(k) * binHz;
            const float voiceWeight = (freq >= 85.0f && freq <= 4500.0f) ? 1.15f : 0.92f;
            const float rawGain = (xi * voiceWeight) / (1.0f + xi * voiceWeight);
            const float clampedGain = std::clamp(rawGain, minGain, 1.0f);
            const float finalGain = 1.0f + (clampedGain - 1.0f) * s;

            prevGain[k] = finalGain;
            prevPostSnr[k] = postSnr;

            fftRe[k] *= finalGain;
            fftIm[k] *= finalGain;
            if (k > 0 && k < hopSize) {
                const int mirror = fftSize - k;
                fftRe[mirror] = fftRe[k];
                fftIm[mirror] = -fftIm[k];
            }
        }
        framesSeen++;

        fftRadix2(fftRe, fftIm, true);
        for (int i = 0; i < hopSize; ++i) {
            outHop[i] = olaTail[i] + fftRe[i] * window[i];
            olaTail[i] = fftRe[i + hopSize] * window[i + hopSize];
        }
        // Shift second half of inRing to first half for next 50% overlap frame.
        std::memmove(inRing.data(), inRing.data() + hopSize, static_cast<size_t>(hopSize) * sizeof(float));
    }

    float processSample(float x, float strength) {
        x = std::isfinite(x) ? std::clamp(x, -16.0f, 16.0f) : 0.0f;
        inRing[hopSize + inCursor] = x;
        const float y = outHop[inCursor];
        inCursor++;
        if (inCursor >= hopSize) {
            processHop(strength);
            inCursor = 0;
        }
        return std::isfinite(y) ? y : 0.0f;
    }
};

struct MultiChannelDenoiser {
    int channelCount = 1;
    std::mutex mutex;
    std::vector<ChannelDenoiserState> channels;
};

std::mutex gDenoiserRegistryMutex;
std::unordered_map<jlong, std::shared_ptr<MultiChannelDenoiser>> gDenoiserRegistry;
std::atomic<jlong> gNextDenoiserHandle{1};

std::shared_ptr<MultiChannelDenoiser> lookupDenoiser(jlong handle) {
    if (handle <= 0L) return nullptr;
    std::lock_guard<std::mutex> lock(gDenoiserRegistryMutex);
    auto it = gDenoiserRegistry.find(handle);
    return (it != gDenoiserRegistry.end()) ? it->second : nullptr;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_projectmediapro_app_playback_dsp_NativeVoiceDenoiser_nativeCreate(
    JNIEnv*,
    jclass,
    jint sampleRate,
    jint channelCount
) {
    const int sr = std::clamp(static_cast<int>(sampleRate), kMinSampleRate, kMaxSampleRate);
    const int ch = std::clamp(static_cast<int>(channelCount), 1, kMaxChannels);
    try {
        auto ctx = std::make_shared<MultiChannelDenoiser>();
        ctx->channelCount = ch;
        ctx->channels.resize(static_cast<size_t>(ch));
        for (int i = 0; i < ch; ++i) {
            ctx->channels[i].init(sr);
        }
        const jlong handle = gNextDenoiserHandle.fetch_add(1, std::memory_order_relaxed);
        std::lock_guard<std::mutex> lock(gDenoiserRegistryMutex);
        gDenoiserRegistry.emplace(handle, std::move(ctx));
        return handle;
    } catch (...) {
        return 0L;
    }
}

JNIEXPORT void JNICALL
Java_com_projectmediapro_app_playback_dsp_NativeVoiceDenoiser_nativeProcess(
    JNIEnv* env,
    jclass,
    jlong handle,
    jfloatArray pcmInterleaved,
    jint frameCount,
    jfloat strength
) {
    if (handle <= 0L || pcmInterleaved == nullptr || frameCount <= 0) return;
    if (frameCount > kMaxFramesPerCall) return;
    auto ctx = lookupDenoiser(handle);
    if (!ctx) return;
    const int ch = ctx->channelCount;
    const jsize arrLen = env->GetArrayLength(pcmInterleaved);
    const int64_t required = static_cast<int64_t>(frameCount) * static_cast<int64_t>(ch);
    if (required <= 0 || required > static_cast<int64_t>(arrLen)) return;

    const float safeStrength = std::isfinite(strength) ? std::clamp(strength, 0.0f, 1.0f) : 0.0f;
    jfloat* data = env->GetFloatArrayElements(pcmInterleaved, nullptr);
    if (!data) return;

    try {
        std::lock_guard<std::mutex> lock(ctx->mutex);
        for (int f = 0; f < frameCount; ++f) {
            const int base = f * ch;
            for (int c = 0; c < ch; ++c) {
                data[base + c] = ctx->channels[c].processSample(data[base + c], safeStrength);
            }
        }
    } catch (...) {
        // Guarantee ReleaseFloatArrayElements executes and never unwinds across JNI.
    }
    env->ReleaseFloatArrayElements(pcmInterleaved, data, 0);
}

JNIEXPORT void JNICALL
Java_com_projectmediapro_app_playback_dsp_NativeVoiceDenoiser_nativeReset(
    JNIEnv*,
    jclass,
    jlong handle
) {
    auto ctx = lookupDenoiser(handle);
    if (!ctx) return;
    std::lock_guard<std::mutex> lock(ctx->mutex);
    for (auto& chState : ctx->channels) {
        chState.reset();
    }
}

JNIEXPORT void JNICALL
Java_com_projectmediapro_app_playback_dsp_NativeVoiceDenoiser_nativeDestroy(
    JNIEnv*,
    jclass,
    jlong handle
) {
    if (handle <= 0L) return;
    std::lock_guard<std::mutex> lock(gDenoiserRegistryMutex);
    gDenoiserRegistry.erase(handle);
}

} // extern "C"
