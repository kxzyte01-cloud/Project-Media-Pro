#include <jni.h>
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <new>
#include <unordered_map>
#include <vector>

namespace {

constexpr int kMinSampleRate = 8000;
constexpr int kMaxSampleRate = 96000;
constexpr int kMaxChannels = 8;
constexpr int kMaxFramesPerCall = 480000; // 10 s @ 48 kHz guard against hostile JNI calls
constexpr float kPi = 3.14159265358979323846f;
constexpr float kTwoPi = 6.28318530717958647692f;
// Periodic Hann window at 75% overlap (4x OLA) satisfies sum_{m=0..3} w[i + m*hop]^2 == 1.5
constexpr float kOlaNorm = 1.0f / 1.5f;

inline float wrapPi(float phase) {
    float p = std::fmod(phase + kPi, kTwoPi);
    if (p < 0.0f) p += kTwoPi;
    return p - kPi;
}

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
        const float angle = sign * kTwoPi / static_cast<float>(len);
        const float wLenRe = std::cos(angle);
        const float wLenIm = std::sin(angle);
        const int half = len >> 1;
        for (int i = 0; i < n; i += len) {
            float wRe = 1.0f;
            float wIm = 0.0f;
            for (int k = 0; k < half; ++k) {
                const int u = i + k;
                const int v = u + half;
                const float tRe = re[v] * wRe - im[v] * wIm;
                const float tIm = re[v] * wIm + im[v] * wRe;
                re[v] = re[u] - tRe;
                im[v] = im[u] - tIm;
                re[u] += tRe;
                im[u] += tIm;
                const float nextRe = wRe * wLenRe - wIm * wLenIm;
                wIm = wRe * wLenIm + wIm * wLenRe;
                wRe = nextRe;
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

/**
 * Self-contained 75%-overlap phase-locked STFT pitch shifter with smooth log-spectral
 * formant envelope preservation (Laroche & Dolson identity phase vocoder).
 */
struct ChannelPitchState {
    int sampleRate = 48000;
    int fftSize = 2048;
    int hopSize = 512;
    int bins = 1025;

    std::vector<float> window;
    std::vector<float> inRing;
    std::vector<float> olaBuf;
    std::vector<float> outHop;
    std::vector<float> fftRe;
    std::vector<float> fftIm;

    std::vector<float> mag;
    std::vector<float> phase;
    std::vector<float> prevPhase;
    std::vector<float> instFreq;
    std::vector<float> synthMag;
    std::vector<float> maxBinMag;
    std::vector<float> synthPhase;
    std::vector<float> sumPhase;
    std::vector<float> logMag;
    std::vector<float> envLog;
    std::vector<int> nearestPeak;

    int inCursor = 0;

    void init(int sr) {
        sampleRate = std::clamp(sr, kMinSampleRate, kMaxSampleRate);
        fftSize = (sampleRate <= 24000) ? 1024 : 2048;
        hopSize = fftSize / 4;
        bins = fftSize / 2 + 1;

        window.resize(fftSize);
        for (int i = 0; i < fftSize; ++i) {
            window[i] = 0.5f * (1.0f - std::cos(kTwoPi * static_cast<float>(i) / static_cast<float>(fftSize)));
        }

        inRing.assign(fftSize, 0.0f);
        olaBuf.assign(fftSize, 0.0f);
        outHop.assign(hopSize, 0.0f);
        fftRe.assign(fftSize, 0.0f);
        fftIm.assign(fftSize, 0.0f);

        mag.assign(bins, 0.0f);
        phase.assign(bins, 0.0f);
        prevPhase.assign(bins, 0.0f);
        instFreq.assign(bins, 0.0f);
        synthMag.assign(bins, 0.0f);
        maxBinMag.assign(bins, 0.0f);
        synthPhase.assign(bins, 0.0f);
        sumPhase.assign(bins, 0.0f);
        logMag.assign(bins, -14.0f);
        envLog.assign(bins, -14.0f);
        nearestPeak.assign(bins, 0);
        inCursor = 0;
    }

    void reset() {
        std::fill(inRing.begin(), inRing.end(), 0.0f);
        std::fill(olaBuf.begin(), olaBuf.end(), 0.0f);
        std::fill(outHop.begin(), outHop.end(), 0.0f);
        std::fill(prevPhase.begin(), prevPhase.end(), 0.0f);
        std::fill(sumPhase.begin(), sumPhase.end(), 0.0f);
        inCursor = 0;
    }

    void computeSpectralEnvelope() {
        for (int k = 0; k < bins; ++k) {
            logMag[k] = std::log(std::max(mag[k], 1e-6f));
        }
        const int radius = std::max(4, fftSize / 64);
        for (int k = 0; k < bins; ++k) {
            const int lo = std::max(0, k - radius);
            const int hi = std::min(bins - 1, k + radius);
            float acc = 0.0f;
            float wSum = 0.0f;
            for (int j = lo; j <= hi; ++j) {
                const float w = static_cast<float>(radius + 1 - std::abs(j - k));
                acc += logMag[j] * w;
                wSum += w;
            }
            envLog[k] = (wSum > 0.0f) ? (acc / wSum) : logMag[k];
        }
    }

    void processHop(float semitones, bool formantPreserve) {
        const float clampedSemi = std::isfinite(semitones) ? std::clamp(semitones, -24.0f, 24.0f) : 0.0f;
        const float ratio = std::pow(2.0f, clampedSemi / 12.0f);

        for (int i = 0; i < fftSize; ++i) {
            fftRe[i] = inRing[i] * window[i];
            fftIm[i] = 0.0f;
        }
        fftRadix2(fftRe, fftIm, false);

        const float expPhaseStep = kTwoPi * static_cast<float>(hopSize) / static_cast<float>(fftSize);
        for (int k = 0; k < bins; ++k) {
            const float re = fftRe[k];
            const float im = fftIm[k];
            mag[k] = std::sqrt(re * re + im * im);
            phase[k] = std::atan2(im, re);
            const float expected = static_cast<float>(k) * expPhaseStep;
            const float dev = wrapPi(phase[k] - prevPhase[k] - expected);
            instFreq[k] = expected + dev;
            prevPhase[k] = phase[k];
        }

        if (std::fabs(clampedSemi) <= 0.01f) {
            // Identity reconstruction: keep exact bins and update sumPhase cleanly
            for (int k = 0; k < bins; ++k) {
                sumPhase[k] = phase[k];
            }
        } else {
            if (formantPreserve) {
                computeSpectralEnvelope();
            }

            // Detect spectral peaks and map each bin to its nearest peak for phase locking
            int lastPeak = 0;
            for (int k = 1; k < bins - 1; ++k) {
                if (mag[k] > mag[k - 1] && mag[k] >= mag[k + 1]) {
                    lastPeak = k;
                }
                nearestPeak[k] = lastPeak;
            }
            nearestPeak[0] = 0;
            nearestPeak[bins - 1] = lastPeak;

            // Backward-pass to snap each bin to truly closest peak
            int nextPeak = bins - 1;
            for (int k = bins - 2; k >= 1; --k) {
                if (mag[k] > mag[k - 1] && mag[k] >= mag[k + 1]) {
                    nextPeak = k;
                }
                if (std::abs(nextPeak - k) < std::abs(k - nearestPeak[k])) {
                    nearestPeak[k] = nextPeak;
                }
            }

            std::fill(synthMag.begin(), synthMag.end(), 0.0f);
            std::fill(maxBinMag.begin(), maxBinMag.end(), 0.0f);
            std::fill(synthPhase.begin(), synthPhase.end(), 0.0f);

            // Advance synthesis phase per source bin and scatter to shifted target bin
            for (int k = 0; k < bins; ++k) {
                const int target = static_cast<int>(std::lround(static_cast<float>(k) * ratio));
                if (target < 0 || target >= bins) continue;

                float m = mag[k];
                if (formantPreserve) {
                    const float formantScale = std::clamp(std::exp(envLog[target] - envLog[k]), 0.25f, 4.0f);
                    m *= formantScale;
                }

                // Select phase from the truly strongest contributing source bin (not accumulated sum)
                if (m > maxBinMag[target]) {
                    maxBinMag[target] = m;
                    const int pk = nearestPeak[k];
                    const float peakStep = instFreq[pk] * ratio;
                    const float lockedPhase = wrapPi(sumPhase[pk] + peakStep + (phase[k] - phase[pk]));
                    synthPhase[target] = lockedPhase;
                }
                synthMag[target] += m;
            }

            // Keep sumPhase strictly in source-bin domain so peak transitions stay phase-continuous
            for (int k = 0; k < bins; ++k) {
                sumPhase[k] = wrapPi(sumPhase[k] + instFreq[k] * ratio);
            }

            // Reconstruct conjugate-symmetric spectrum
            fftRe[0] = synthMag[0] * std::cos(synthPhase[0]);
            fftIm[0] = 0.0f;
            for (int k = 1; k < bins - 1; ++k) {
                const float re = synthMag[k] * std::cos(synthPhase[k]);
                const float im = synthMag[k] * std::sin(synthPhase[k]);
                fftRe[k] = re;
                fftIm[k] = im;
                fftRe[fftSize - k] = re;
                fftIm[fftSize - k] = -im;
            }
            fftRe[bins - 1] = synthMag[bins - 1] * std::cos(synthPhase[bins - 1]);
            fftIm[bins - 1] = 0.0f;
        }

        fftRadix2(fftRe, fftIm, true);
        for (int i = 0; i < fftSize; ++i) {
            olaBuf[i] += fftRe[i] * window[i] * kOlaNorm;
        }
        for (int i = 0; i < hopSize; ++i) {
            outHop[i] = olaBuf[i];
        }
        std::memmove(olaBuf.data(), olaBuf.data() + hopSize, static_cast<size_t>(fftSize - hopSize) * sizeof(float));
        std::fill(olaBuf.begin() + (fftSize - hopSize), olaBuf.end(), 0.0f);

        std::memmove(inRing.data(), inRing.data() + hopSize, static_cast<size_t>(fftSize - hopSize) * sizeof(float));
    }

    float processSample(float x, float semitones, bool formantPreserve) {
        x = std::isfinite(x) ? std::clamp(x, -16.0f, 16.0f) : 0.0f;
        inRing[(fftSize - hopSize) + inCursor] = x;
        const float y = outHop[inCursor];
        inCursor++;
        if (inCursor >= hopSize) {
            processHop(semitones, formantPreserve);
            inCursor = 0;
        }
        return std::isfinite(y) ? y : 0.0f;
    }
};

struct MultiChannelPitchShifter {
    int channelCount = 1;
    std::mutex mutex;
    std::vector<ChannelPitchState> channels;
};

std::mutex gPitchRegistryMutex;
std::unordered_map<jlong, std::shared_ptr<MultiChannelPitchShifter>> gPitchRegistry;
std::atomic<jlong> gNextPitchHandle{1};

std::shared_ptr<MultiChannelPitchShifter> lookupPitchShifter(jlong handle) {
    if (handle <= 0L) return nullptr;
    std::lock_guard<std::mutex> lock(gPitchRegistryMutex);
    auto it = gPitchRegistry.find(handle);
    return (it != gPitchRegistry.end()) ? it->second : nullptr;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_projectmediapro_app_playback_dsp_NativePitchShifter_nativeCreate(
    JNIEnv*,
    jclass,
    jint sampleRate,
    jint channelCount
) {
    const int sr = std::clamp(static_cast<int>(sampleRate), kMinSampleRate, kMaxSampleRate);
    const int ch = std::clamp(static_cast<int>(channelCount), 1, kMaxChannels);
    try {
        auto ctx = std::make_shared<MultiChannelPitchShifter>();
        ctx->channelCount = ch;
        ctx->channels.resize(static_cast<size_t>(ch));
        for (int i = 0; i < ch; ++i) {
            ctx->channels[i].init(sr);
        }
        const jlong id = gNextPitchHandle.fetch_add(1, std::memory_order_relaxed);
        std::lock_guard<std::mutex> lock(gPitchRegistryMutex);
        gPitchRegistry[id] = std::move(ctx);
        return id;
    } catch (...) {
        return 0L;
    }
}

JNIEXPORT void JNICALL
Java_com_projectmediapro_app_playback_dsp_NativePitchShifter_nativeProcess(
    JNIEnv* env,
    jclass,
    jlong handle,
    jfloatArray pcmInterleaved,
    jint frameCount,
    jfloat semitones,
    jboolean formantPreserve
) {
    if (handle <= 0L || pcmInterleaved == nullptr || frameCount <= 0) return;
    if (frameCount > kMaxFramesPerCall) return;
    auto ctx = lookupPitchShifter(handle);
    if (!ctx) return;
    const int ch = ctx->channelCount;
    const jsize arrLen = env->GetArrayLength(pcmInterleaved);
    const int64_t required = static_cast<int64_t>(frameCount) * static_cast<int64_t>(ch);
    if (required <= 0 || required > static_cast<int64_t>(arrLen)) return;

    const float safeSemi = std::isfinite(semitones) ? std::clamp(semitones, -24.0f, 24.0f) : 0.0f;
    const bool preserveFormants = (formantPreserve != JNI_FALSE);
    jfloat* data = env->GetFloatArrayElements(pcmInterleaved, nullptr);
    if (!data) return;

    try {
        std::lock_guard<std::mutex> lock(ctx->mutex);
        for (int f = 0; f < frameCount; ++f) {
            const int base = f * ch;
            for (int c = 0; c < ch; ++c) {
                data[base + c] = ctx->channels[c].processSample(data[base + c], safeSemi, preserveFormants);
            }
        }
    } catch (...) {
        // Guarantee ReleaseFloatArrayElements executes and never unwinds across JNI.
    }
    env->ReleaseFloatArrayElements(pcmInterleaved, data, 0);
}

JNIEXPORT void JNICALL
Java_com_projectmediapro_app_playback_dsp_NativePitchShifter_nativeReset(
    JNIEnv*,
    jclass,
    jlong handle
) {
    auto ctx = lookupPitchShifter(handle);
    if (!ctx) return;
    std::lock_guard<std::mutex> lock(ctx->mutex);
    for (auto& chState : ctx->channels) {
        chState.reset();
    }
}

JNIEXPORT void JNICALL
Java_com_projectmediapro_app_playback_dsp_NativePitchShifter_nativeDestroy(
    JNIEnv*,
    jclass,
    jlong handle
) {
    if (handle <= 0L) return;
    std::lock_guard<std::mutex> lock(gPitchRegistryMutex);
    gPitchRegistry.erase(handle);
}

} // extern "C"
