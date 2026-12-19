#include <jni.h>
#include <algorithm>
#include <climits>
#include <cmath>
#include <cstdint>
#include <deque>
#include <vector>

namespace {

constexpr int kMaxRawPoints = 4096;
constexpr int kMaxOutPoints = 16384;
// Virtual 1000-unit canvas makes Google's ink-stroke-modeler physics constants resolution-independent.
constexpr float kVirtualScale = 1000.0f;
constexpr float kInvVirtualScale = 1.0f / kVirtualScale;

// Verified google/ink-stroke-modeler defaults (Apache-2.0):
constexpr float kBaseSpringMass = 11.0f / 32400.0f; // m/k ~= 0.0003395 s^2
constexpr float kBaseDrag = 72.0f;                  // c = 72 s^-1
constexpr float kMinOutputRateHz = 180.0f;          // dt <= 5.56 ms -> stable semi-implicit Euler
constexpr float kMaxSubstepDt = 0.010f;             // hard stability ceiling
constexpr int kEndOfStrokeMaxIters = 20;
constexpr float kStopDistance = 0.5f;               // virtual units (0.05% of canvas)

struct Vec2 {
    float x = 0.0f;
    float y = 0.0f;
};

struct RawSample {
    Vec2 pos;
    float timeSec = 0.0f;
    float pressure = 0.5f;
};

struct ModeledPoint {
    float x = 0.0f;
    float y = 0.0f;
    float vx = 0.0f;
    float vy = 0.0f;
    float pressure = 0.5f;
};

struct WobbleEntry {
    Vec2 pos;
    float timeSec = 0.0f;
    float dt = 0.0f;
    float dist = 0.0f;
};

/**
 * Time-weighted sliding-window wobble smoother (google/ink-stroke-modeler algorithm).
 * Smooths slow hand jitter while passing fast deliberate strokes directly through.
 */
class WobbleSmoother {
public:
    explicit WobbleSmoother(float smoothing) {
        const float s = std::clamp(smoothing, 0.0f, 1.0f);
        timeout_ = 0.012f + 0.036f * s; // 12 ms .. 48 ms
        speedFloor_ = 25.0f + 25.0f * s;
        speedCeiling_ = speedFloor_ + 30.0f;
    }

    Vec2 update(Vec2 pos, float timeSec, bool isFirst) {
        if (isFirst || entries_.empty()) {
            entries_.clear();
            weightedPosX_ = 0.0;
            weightedPosY_ = 0.0;
            distSum_ = 0.0;
            durSum_ = 0.0;
            entries_.push_back({pos, timeSec, 0.0f, 0.0f});
            return pos;
        }

        const auto& prev = entries_.back();
        const float dt = std::max(0.0f, timeSec - prev.timeSec);
        const float dx = pos.x - prev.pos.x;
        const float dy = pos.y - prev.pos.y;
        const float dist = std::sqrt(dx * dx + dy * dy);

        entries_.push_back({pos, timeSec, dt, dist});
        weightedPosX_ += static_cast<double>(pos.x) * static_cast<double>(dt);
        weightedPosY_ += static_cast<double>(pos.y) * static_cast<double>(dt);
        distSum_ += static_cast<double>(dist);
        durSum_ += static_cast<double>(dt);

        while (entries_.size() > 1 && entries_.front().timeSec < timeSec - timeout_) {
            const auto& front = entries_.front();
            weightedPosX_ -= static_cast<double>(front.pos.x) * static_cast<double>(front.dt);
            weightedPosY_ -= static_cast<double>(front.pos.y) * static_cast<double>(front.dt);
            distSum_ -= static_cast<double>(front.dist);
            durSum_ -= static_cast<double>(front.dt);
            entries_.pop_front();
        }
        if (durSum_ <= 1e-6) return pos;

        const Vec2 avgPos{
            static_cast<float>(weightedPosX_ / durSum_),
            static_cast<float>(weightedPosY_ / durSum_),
        };
        const float avgSpeed = static_cast<float>(std::max(0.0, distSum_) / durSum_);
        const float alpha = std::clamp(
            (avgSpeed - speedFloor_) / std::max(1e-4f, speedCeiling_ - speedFloor_),
            0.0f,
            1.0f
        );
        return {
            avgPos.x + (pos.x - avgPos.x) * alpha,
            avgPos.y + (pos.y - avgPos.y) * alpha,
        };
    }

private:
    float timeout_ = 0.035f;
    float speedFloor_ = 35.0f;
    float speedCeiling_ = 65.0f;
    std::deque<WobbleEntry> entries_;
    double weightedPosX_ = 0.0;
    double weightedPosY_ = 0.0;
    double distSum_ = 0.0;
    double durSum_ = 0.0;
};

/**
 * Spring-mass semi-implicit Euler position modeler (google/ink-stroke-modeler algorithm).
 */
struct PositionState {
    Vec2 pos{0.0f, 0.0f};
    Vec2 vel{0.0f, 0.0f};
    float timeSec = 0.0f;
};

inline PositionState stepSpring(const PositionState& cur, Vec2 anchor, float dt, float invMassK, float drag) {
    const float safeDt = std::clamp(dt, 1e-5f, kMaxSubstepDt);
    const float ax = (anchor.x - cur.pos.x) * invMassK - drag * cur.vel.x;
    const float ay = (anchor.y - cur.pos.y) * invMassK - drag * cur.vel.y;
    PositionState next;
    next.vel.x = cur.vel.x + safeDt * ax;
    next.vel.y = cur.vel.y + safeDt * ay;
    next.pos.x = cur.pos.x + safeDt * next.vel.x;
    next.pos.y = cur.pos.y + safeDt * next.vel.y;
    next.timeSec = cur.timeSec + safeDt;
    return next;
}

inline float segmentClosestT(Vec2 a, Vec2 b, Vec2 p) {
    const float abx = b.x - a.x;
    const float aby = b.y - a.y;
    const float len2 = abx * abx + aby * aby;
    if (len2 <= 1e-8f) return 1.0f;
    return ((p.x - a.x) * abx + (p.y - a.y) * aby) / len2;
}

void modelStroke(
    const std::vector<RawSample>& raw,
    float smoothing,
    std::vector<ModeledPoint>& out
) {
    out.clear();
    if (raw.empty()) return;

    const float s = std::clamp(smoothing, 0.0f, 1.0f);
    // Scale spring mass gently with smoothing: 0 -> snappy (0.35x mass), 1 -> silky (1.45x mass)
    const float massK = kBaseSpringMass * (0.35f + 1.10f * s);
    const float invMassK = 1.0f / std::max(1e-6f, massK);
    const float drag = kBaseDrag;

    WobbleSmoother smoother(s);
    PositionState state;
    state.pos = raw[0].pos;
    state.vel = {0.0f, 0.0f};
    state.timeSec = raw[0].timeSec;
    smoother.update(raw[0].pos, raw[0].timeSec, true);

    out.push_back({
        state.pos.x * kInvVirtualScale,
        state.pos.y * kInvVirtualScale,
        0.0f,
        0.0f,
        raw[0].pressure,
    });

    if (raw.size() == 1) return;

    Vec2 prevAnchor = raw[0].pos;
    float prevPressure = raw[0].pressure;
    float prevTime = raw[0].timeSec;

    for (size_t i = 1; i < raw.size() && static_cast<int>(out.size()) < kMaxOutPoints; ++i) {
        const float tCur = std::max(prevTime + 1e-4f, raw[i].timeSec);
        const Vec2 anchor = smoother.update(raw[i].pos, tCur, false);
        const float dtTotal = std::min(0.25f, tCur - prevTime);
        const int steps = std::clamp(
            static_cast<int>(std::ceil(dtTotal * kMinOutputRateHz)),
            1,
            32
        );
        const float subDt = dtTotal / static_cast<float>(steps);

        for (int step = 1; step <= steps && static_cast<int>(out.size()) < kMaxOutPoints; ++step) {
            const float u = static_cast<float>(step) / static_cast<float>(steps);
            const Vec2 interpAnchor{
                prevAnchor.x + (anchor.x - prevAnchor.x) * u,
                prevAnchor.y + (anchor.y - prevAnchor.y) * u,
            };
            const float interpP = prevPressure + (raw[i].pressure - prevPressure) * u;
            state = stepSpring(state, interpAnchor, subDt, invMassK, drag);
            out.push_back({
                state.pos.x * kInvVirtualScale,
                state.pos.y * kInvVirtualScale,
                state.vel.x * kInvVirtualScale,
                state.vel.y * kInvVirtualScale,
                interpP,
            });
        }
        prevAnchor = anchor;
        prevPressure = raw[i].pressure;
        prevTime = tCur;
    }

    // End-of-stroke catch-up toward the final raw point (with overshoot halving)
    const Vec2 endAnchor = raw.back().pos;
    const float endPressure = raw.back().pressure;
    float dt = 1.0f / kMinOutputRateHz;
    for (int iter = 0; iter < kEndOfStrokeMaxIters && static_cast<int>(out.size()) < kMaxOutPoints; ++iter) {
        const PositionState cand = stepSpring(state, endAnchor, dt, invMassK, drag);
        const float stepDx = cand.pos.x - state.pos.x;
        const float stepDy = cand.pos.y - state.pos.y;
        const float stepDist = std::sqrt(stepDx * stepDx + stepDy * stepDy);
        const float remDx = endAnchor.x - cand.pos.x;
        const float remDy = endAnchor.y - cand.pos.y;
        const float remDist = std::sqrt(remDx * remDx + remDy * remDy);

        if (segmentClosestT(state.pos, cand.pos, endAnchor) < 1.0f) {
            dt *= 0.5f;
            if (dt < 1e-4f) break;
            continue;
        }
        state = cand;
        out.push_back({
            state.pos.x * kInvVirtualScale,
            state.pos.y * kInvVirtualScale,
            state.vel.x * kInvVirtualScale,
            state.vel.y * kInvVirtualScale,
            endPressure,
        });
        if (stepDist < kStopDistance || remDist < kStopDistance) break;
    }
}

} // namespace

extern "C" {

/**
 * Models a raw touch/stylus stroke into a spring-mass stabilized polyline.
 *
 * @param rawPacked4  [x, y, timeSec, pressure, ...] in normalized [0..1] canvas coordinates.
 * @param pointCount  Number of raw points (1..4096).
 * @param smoothing   Stabilization factor in [0..1].
 * @return packed FloatArray [x, y, vx, vy, pressure, ...] (5 floats per modeled point), or null on failure.
 */
JNIEXPORT jfloatArray JNICALL
Java_com_projectmediapro_app_editor_NativeInkStrokeModeler_nativeModelStroke(
    JNIEnv* env,
    jclass,
    jfloatArray rawPacked4,
    jint pointCount,
    jfloat smoothing
) {
    if (rawPacked4 == nullptr || pointCount <= 0) return nullptr;
    const int safeCount = std::min(static_cast<int>(pointCount), kMaxRawPoints);
    const jsize arrLen = env->GetArrayLength(rawPacked4);
    const int64_t required = static_cast<int64_t>(safeCount) * 4LL;
    if (required <= 0 || required > static_cast<int64_t>(arrLen)) return nullptr;

    jfloat* rawData = env->GetFloatArrayElements(rawPacked4, nullptr);
    if (!rawData) return nullptr;

    std::vector<ModeledPoint> modeled;
    try {
        std::vector<RawSample> samples;
        samples.reserve(static_cast<size_t>(safeCount));
        float lastTime = 0.0f;
        for (int i = 0; i < safeCount; ++i) {
            const int base = i * 4;
            const float rx = std::isfinite(rawData[base]) ? std::clamp(rawData[base], -0.5f, 1.5f) : 0.5f;
            const float ry = std::isfinite(rawData[base + 1]) ? std::clamp(rawData[base + 1], -0.5f, 1.5f) : 0.5f;
            float rt = std::isfinite(rawData[base + 2]) ? std::max(0.0f, rawData[base + 2]) : lastTime;
            if (i > 0 && rt < lastTime) rt = lastTime;
            lastTime = rt;
            const float rp = std::isfinite(rawData[base + 3]) ? std::clamp(rawData[base + 3], 0.0f, 1.0f) : 0.5f;
            samples.push_back({{rx * kVirtualScale, ry * kVirtualScale}, rt, rp});
        }
        const float safeSmooth = std::isfinite(smoothing) ? std::clamp(smoothing, 0.0f, 1.0f) : 0.65f;
        modelStroke(samples, safeSmooth, modeled);
    } catch (...) {
        env->ReleaseFloatArrayElements(rawPacked4, rawData, JNI_ABORT);
        return nullptr;
    }
    env->ReleaseFloatArrayElements(rawPacked4, rawData, JNI_ABORT);

    const int outCount = static_cast<int>(modeled.size());
    if (outCount <= 0) return nullptr;
    const int64_t outLen64 = static_cast<int64_t>(outCount) * 5LL;
    if (outLen64 <= 0 || outLen64 > static_cast<int64_t>(INT32_MAX)) return nullptr;
    const jsize outLen = static_cast<jsize>(outLen64);
    jfloatArray outArr = env->NewFloatArray(outLen);
    if (!outArr) return nullptr;

    try {
        std::vector<jfloat> packed(static_cast<size_t>(outLen));
        for (int i = 0; i < outCount; ++i) {
            const int b = i * 5;
            packed[b] = modeled[i].x;
            packed[b + 1] = modeled[i].y;
            packed[b + 2] = modeled[i].vx;
            packed[b + 3] = modeled[i].vy;
            packed[b + 4] = modeled[i].pressure;
        }
        env->SetFloatArrayRegion(outArr, 0, outLen, packed.data());
    } catch (...) {
        return nullptr;
    }
    return outArr;
}

} // extern "C"
