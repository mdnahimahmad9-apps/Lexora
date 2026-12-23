#include <jni.h>
#include <oboe/Oboe.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>

#if defined(__ARM_NEON) && defined(__aarch64__)
#include <arm_neon.h>
#endif

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

namespace {

constexpr size_t kRingCapacity = 1u << 19;  // 524,288 floats (~5.4s stereo @ 48kHz)
constexpr size_t kRingMask = kRingCapacity - 1u;
constexpr size_t kDspChunkFrames = 2048;

struct BiquadFilter {
    double b0 = 1.0, b1 = 0.0, b2 = 0.0, a1 = 0.0, a2 = 0.0;
    double z1 = 0.0, z2 = 0.0;

    inline void resetState() noexcept {
        z1 = 0.0;
        z2 = 0.0;
    }

    inline double process(double x) noexcept {
        const double y = b0 * x + z1;
        z1 = b1 * x - a1 * y + z2;
        z2 = b2 * x - a2 * y;
        return y;
    }

    static BiquadFilter highPass(int sr, double freq, double q) noexcept {
        const double f = std::clamp(freq, 20.0, sr * 0.45);
        const double w0 = 2.0 * M_PI * f / sr;
        const double alpha = std::sin(w0) / (2.0 * std::max(q, 0.4));
        const double c = std::cos(w0);
        const double a0 = 1.0 + alpha;
        return {((1.0 + c) * 0.5) / a0, -(1.0 + c) / a0, ((1.0 + c) * 0.5) / a0,
                (-2.0 * c) / a0, (1.0 - alpha) / a0, 0.0, 0.0};
    }

    static BiquadFilter lowPass(int sr, double freq, double q) noexcept {
        const double f = std::clamp(freq, 20.0, sr * 0.45);
        const double w0 = 2.0 * M_PI * f / sr;
        const double alpha = std::sin(w0) / (2.0 * std::max(q, 0.4));
        const double c = std::cos(w0);
        const double a0 = 1.0 + alpha;
        return {((1.0 - c) * 0.5) / a0, (1.0 - c) / a0, ((1.0 - c) * 0.5) / a0,
                (-2.0 * c) / a0, (1.0 - alpha) / a0, 0.0, 0.0};
    }

    static BiquadFilter peaking(int sr, double freq, double q, double gainDb) noexcept {
        const double f = std::clamp(freq, 20.0, sr * 0.45);
        const double amp = std::pow(10.0, gainDb / 40.0);
        const double w0 = 2.0 * M_PI * f / sr;
        const double alpha = std::sin(w0) / (2.0 * std::max(q, 0.4));
        const double c = std::cos(w0);
        const double a0 = 1.0 + alpha / amp;
        return {(1.0 + alpha * amp) / a0, (-2.0 * c) / a0, (1.0 - alpha * amp) / a0,
                (-2.0 * c) / a0, (1.0 - alpha / amp) / a0, 0.0, 0.0};
    }
};

struct PersistentDspState {
    BiquadFilter hpf;
    BiquadFilter presence;
    BiquadFilter air;
    BiquadFilter deEsserFilter;
    BiquadFilter crossfeedLpf;
    double dcPrevIn = 0.0;
    double dcPrevOut = 0.0;
    double envFollower = 0.0;
    std::array<float, 64> haasRing{};
    size_t ringIdx = 0;

    int32_t lastOutRate = 0;
    int32_t lastEqMode = -1;
    int32_t lastClarity = -1;
    bool lastWhisper = false;
    bool hasPresence = false;
    bool hasAir = false;

    void configure(int32_t outRate, int32_t eqMode, int32_t clarityPct, bool whisperMode, bool resetFilterHistory) noexcept {
        const bool configChanged = (outRate != lastOutRate) ||
                                   (eqMode != lastEqMode) ||
                                   (clarityPct != lastClarity) ||
                                   (whisperMode != lastWhisper);

        if (configChanged) {
            const double clarity = std::clamp(clarityPct / 100.0, 0.0, 1.0);
            hpf = BiquadFilter::highPass(outRate, 85.0, 0.707);
            hasPresence = true;
            if (whisperMode) {
                presence = BiquadFilter::lowPass(outRate, 3400.0, 0.707);
            } else if (eqMode == 1) {
                presence = BiquadFilter::peaking(outRate, 2600.0, 1.1, 3.2 + clarity * 3.0);
            } else if (eqMode == 2) {
                presence = BiquadFilter::peaking(outRate, 2400.0, 0.9, 5.5 + clarity * 3.5);
            } else if (eqMode == 3) {
                presence = BiquadFilter::peaking(outRate, 220.0, 0.85, 3.8);
            } else if (eqMode == 4) {
                presence = BiquadFilter::lowPass(outRate, 4200.0, 0.707);
            } else if (eqMode == 5) {
                presence = BiquadFilter::peaking(outRate, 3100.0, 1.0, 4.5 + clarity * 3.8);
            } else if (clarity > 0.0) {
                presence = BiquadFilter::peaking(outRate, 2700.0, 1.1, clarity * 4.0);
            } else {
                hasPresence = false;
            }

            hasAir = (!whisperMode && (eqMode == 1 || eqMode == 5));
            air = BiquadFilter::peaking(outRate, 5600.0, 1.0, 2.2);
            deEsserFilter = BiquadFilter::peaking(outRate, 6500.0, 1.4, -4.5);
            crossfeedLpf = BiquadFilter::lowPass(outRate, 2100.0, 0.707);

            lastOutRate = outRate;
            lastEqMode = eqMode;
            lastClarity = clarityPct;
            lastWhisper = whisperMode;
        }

        if (resetFilterHistory || configChanged) {
            hpf.resetState();
            presence.resetState();
            air.resetState();
            deEsserFilter.resetState();
            crossfeedLpf.resetState();
            dcPrevIn = 0.0;
            dcPrevOut = 0.0;
            envFollower = 0.0;
            haasRing.fill(0.0f);
            ringIdx = 0;
        }
    }
};

std::atomic<bool> gStopRequested{false};
std::atomic<bool> gTelemetryEnabled{true};
std::atomic<float> gLiveRms{0.0f};
std::array<std::atomic<float>, 8> gLiveBands{};
std::atomic<float*> gSharedTelemetryPtr{nullptr};

void clearLiveTelemetry() noexcept {
    gLiveRms.store(0.0f, std::memory_order_relaxed);
    for (auto& b : gLiveBands) {
        b.store(0.0f, std::memory_order_relaxed);
    }
    float* ptr = gSharedTelemetryPtr.load(std::memory_order_acquire);
    if (ptr != nullptr) {
        for (int i = 0; i < 9; ++i) ptr[i] = 0.0f;
    }
}

inline double sampleAt(const jshort* raw, jsize n, jsize idx) noexcept {
    const jsize clamped = std::clamp<jsize>(idx, 0, n - 1);
    return static_cast<double>(raw[clamped]) / 32768.0;
}

inline double cubicHermiteResample(const jshort* raw, jsize n, double pos) noexcept {
    const jsize i1 = static_cast<jsize>(pos);
    const double t = pos - static_cast<double>(i1);
    const double y0 = sampleAt(raw, n, i1 - 1);
    const double y1 = sampleAt(raw, n, i1);
    const double y2 = sampleAt(raw, n, i1 + 1);
    const double y3 = sampleAt(raw, n, i1 + 2);
    const double c0 = y1;
    const double c1 = 0.5 * (y2 - y0);
    const double c2 = y0 - 2.5 * y1 + 2.0 * y2 - 0.5 * y3;
    const double c3 = 0.5 * (y3 - y0) + 1.5 * (y1 - y2);
    return ((c3 * t + c2) * t + c1) * t + c0;
}

double computeShortRmsNeon(const jshort* data, jsize count) noexcept {
    if (count <= 0) return 0.0;
    double sumSq = 0.0;
    jsize i = 0;

#if defined(__ARM_NEON) && defined(__aarch64__)
    float32x4_t vSum = vdupq_n_f32(0.0f);
    const float32x4_t vScale = vdupq_n_f32(1.0f / 32768.0f);
    for (; i + 4 <= count; i += 4) {
        int16x4_t s16 = vld1_s16(data + i);
        int32x4_t s32 = vmovl_s16(s16);
        float32x4_t f32 = vmulq_f32(vcvtq_f32_s32(s32), vScale);
        vSum = vfmaq_f32(vSum, f32, f32);
    }
    sumSq = static_cast<double>(vaddvq_f32(vSum));
#endif

    for (; i < count; ++i) {
        const double s = static_cast<double>(data[i]) / 32768.0;
        sumSq += s * s;
    }
    return std::sqrt(sumSq / static_cast<double>(count));
}

inline double computeFloatSumSqNeon(const float* src, size_t count) noexcept {
    double sumSq = 0.0;
    size_t i = 0;
#if defined(__ARM_NEON) && defined(__aarch64__)
    float32x4_t vSum = vdupq_n_f32(0.0f);
    for (; i + 4 <= count; i += 4) {
        float32x4_t v = vld1q_f32(src + i);
        vSum = vfmaq_f32(vSum, v, v);
    }
    sumSq = static_cast<double>(vaddvq_f32(vSum));
#endif
    for (; i < count; ++i) {
        const double s = static_cast<double>(src[i]);
        sumSq += s * s;
    }
    return sumSq;
}

class PersistentOboeEngine final : public oboe::AudioStreamDataCallback,
                                   public oboe::AudioStreamErrorCallback {
public:
    static PersistentOboeEngine& instance() {
        static PersistentOboeEngine sInstance;
        return sInstance;
    }

    bool ensureStream(int32_t sampleRate, int32_t usageType) {
        std::lock_guard<std::mutex> lock(mStreamMutex);
        mLastActivityMs.store(nowMs(), std::memory_order_relaxed);

        constexpr int32_t kStereoChannels = 2;
        const bool sameConfig = (mStream != nullptr) &&
                                !mStreamBroken.load(std::memory_order_acquire) &&
                                (mSampleRate == sampleRate) &&
                                (mChannels == kStereoChannels) &&
                                (mUsageType == usageType) &&
                                (mStream->getState() == oboe::StreamState::Started ||
                                 mStream->getState() == oboe::StreamState::Starting);

        if (sameConfig) return true;

        closeStreamLocked();
        configureGoertzel(sampleRate);
        mFadeFramesTotal = std::max<int32_t>(64, (sampleRate * 12) / 1000);
        mFadeFramesLeft.store(0, std::memory_order_relaxed);
        mReadPos.store(0, std::memory_order_relaxed);
        mWritePos.store(0, std::memory_order_relaxed);
        mStreamBroken.store(false, std::memory_order_release);

        oboe::AudioStreamBuilder builder;
        builder.setDirection(oboe::Direction::Output)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(oboe::SharingMode::Shared)
            ->setFormat(oboe::AudioFormat::Float)
            ->setChannelCount(kStereoChannels)
            ->setSampleRate(sampleRate)
            ->setContentType(oboe::ContentType::Speech)
            ->setDataCallback(this)
            ->setErrorCallback(this);

        if (usageType == 4) builder.setUsage(oboe::Usage::Alarm);
        else if (usageType == 5) builder.setUsage(oboe::Usage::Notification);
        else if (usageType == 11) builder.setUsage(oboe::Usage::AssistanceAccessibility);
        else builder.setUsage(oboe::Usage::Media);

        std::shared_ptr<oboe::AudioStream> stream;
        if (builder.openStream(stream) != oboe::Result::OK || !stream) return false;

        const int32_t burst = stream->getFramesPerBurst();
        if (burst > 0) stream->setBufferSizeInFrames(burst * 2);

        if (stream->requestStart() != oboe::Result::OK) {
            stream->close();
            return false;
        }

        mStream = std::move(stream);
        mSampleRate = sampleRate;
        mChannels = kStereoChannels;
        mUsageType = usageType;
        startIdleReaperIfNeeded();
        return true;
    }

    bool pushSamplesBlocking(const float* samples, size_t count) {
        if (samples == nullptr || count == 0) return true;
        size_t offset = 0;

        while (offset < count &&
               !gStopRequested.load(std::memory_order_acquire) &&
               !mStreamBroken.load(std::memory_order_acquire)) {
            const uint64_t w = mWritePos.load(std::memory_order_relaxed);
            const uint64_t r = mReadPos.load(std::memory_order_acquire);
            const uint64_t used = (w >= r) ? (w - r) : 0ULL;
            const uint64_t freeSlots = (used < kRingCapacity) ? (kRingCapacity - used) : 0ULL;

            if (freeSlots == 0ULL) {
                std::this_thread::sleep_for(std::chrono::milliseconds(5));
                continue;
            }

            const size_t toWrite = static_cast<size_t>(
                std::min<uint64_t>(freeSlots, static_cast<uint64_t>(count - offset))
            );
            const size_t startIdx = static_cast<size_t>(w & kRingMask);
            const size_t firstPart = std::min(toWrite, kRingCapacity - startIdx);
            std::copy_n(samples + offset, firstPart, mRing.data() + startIdx);
            if (toWrite > firstPart) {
                std::copy_n(samples + offset + firstPart, toWrite - firstPart, mRing.data());
            }

            mWritePos.store(w + toWrite, std::memory_order_release);
            offset += toWrite;
        }

        mLastActivityMs.store(nowMs(), std::memory_order_relaxed);
        return !mStreamBroken.load(std::memory_order_acquire) &&
               !gStopRequested.load(std::memory_order_acquire);
    }

    bool drainPlayback(int64_t maxWaitMs) {
        const uint64_t targetReadPos = mWritePos.load(std::memory_order_acquire);
        const auto deadline = std::chrono::steady_clock::now() +
                              std::chrono::milliseconds(std::max<int64_t>(400LL, maxWaitMs));

        while (!gStopRequested.load(std::memory_order_acquire) &&
               !mStreamBroken.load(std::memory_order_acquire)) {
            if (mReadPos.load(std::memory_order_acquire) >= targetReadPos) break;
            if (std::chrono::steady_clock::now() >= deadline) break;
            std::this_thread::sleep_for(std::chrono::milliseconds(6));
        }

        mLastActivityMs.store(nowMs(), std::memory_order_relaxed);
        return !mStreamBroken.load(std::memory_order_acquire);
    }

    bool streamPcmZeroHeap(
        const jshort* raw, jsize n, int32_t sampleRate, int32_t outRate,
        int32_t usageType, jfloat volScale, jint preAmpDb, jint clarityPct,
        jint eqMode, jboolean ambientBoost, jboolean spatialStereo,
        jboolean whisperMode, jboolean deEsser, jboolean fadeInRamp,
        jboolean nightSoft, const jshort* chimeRaw, jsize chimeLenIn,
        jint chimeSampleRate, jfloat chimeGain, bool resetDspHistory, bool waitForDrain) {

        if (!ensureStream(outRate, usageType)) {
            clearLiveTelemetry();
            return false;
        }

        mActiveProducers.fetch_add(1, std::memory_order_acq_rel);
        gStopRequested.store(false, std::memory_order_release);

        std::array<float, kDspChunkFrames * 2> chunkBuf{};

        size_t outChimeFrames = 0;
        size_t gapFrames = 0;
        if (chimeRaw != nullptr && chimeLenIn > 0 && chimeSampleRate >= 8000) {
            outChimeFrames = (chimeSampleRate == outRate)
                ? static_cast<size_t>(chimeLenIn)
                : static_cast<size_t>(static_cast<double>(chimeLenIn) * outRate / chimeSampleRate);
            gapFrames = static_cast<size_t>(outRate * 0.018);

            const double cRatio = static_cast<double>(chimeSampleRate) / static_cast<double>(outRate);
            size_t chimePos = 0;
            while (chimePos < outChimeFrames && !gStopRequested.load(std::memory_order_acquire)) {
                const size_t framesNow = std::min(kDspChunkFrames, outChimeFrames - chimePos);
                for (size_t i = 0; i < framesNow; ++i) {
                    const size_t globalIdx = chimePos + i;
                    float s = (chimeSampleRate == outRate)
                        ? (static_cast<float>(chimeRaw[globalIdx]) / 32768.0f) * chimeGain
                        : static_cast<float>(cubicHermiteResample(chimeRaw, chimeLenIn, static_cast<double>(globalIdx) * cRatio) * chimeGain);
                    chunkBuf[i * 2] = s;
                    chunkBuf[i * 2 + 1] = s;
                }
                if (!pushSamplesBlocking(chunkBuf.data(), framesNow * 2)) {
                    mActiveProducers.fetch_sub(1, std::memory_order_acq_rel);
                    return false;
                }
                chimePos += framesNow;
            }

            if (gapFrames > 0 && !gStopRequested.load(std::memory_order_acquire)) {
                size_t gapRem = gapFrames;
                chunkBuf.fill(0.0f);
                while (gapRem > 0) {
                    const size_t framesNow = std::min(kDspChunkFrames, gapRem);
                    if (!pushSamplesBlocking(chunkBuf.data(), framesNow * 2)) {
                        mActiveProducers.fetch_sub(1, std::memory_order_acq_rel);
                        return false;
                    }
                    gapRem -= framesNow;
                }
            }
        }

        const size_t outSpeechFrames = (sampleRate == outRate)
            ? static_cast<size_t>(n)
            : static_cast<size_t>(static_cast<double>(n) * outRate / sampleRate);

        if (outSpeechFrames == 0) {
            mActiveProducers.fetch_sub(1, std::memory_order_acq_rel);
            return false;
        }

        const double inputRms = computeShortRmsNeon(raw, n);
        double loudnessTrim = 1.0;
        if (inputRms > 0.008) {
            if (ambientBoost && !whisperMode && inputRms < 0.19) {
                loudnessTrim = std::clamp(0.19 / inputRms, 1.0, 1.90);
            } else if (inputRms > 0.28) {
                loudnessTrim = std::clamp(0.22 / inputRms, 0.72, 1.0);
            }
        }

        {
            std::lock_guard<std::mutex> dspLock(mDspMutex);
            mDsp.configure(outRate, eqMode, clarityPct, whisperMode, resetDspHistory);

            const double preAmpGain = (preAmpDb > 0 && !whisperMode)
                ? std::pow(10.0, std::clamp<int>(preAmpDb, 0, 18) / 20.0)
                : 1.0;
            const double nightScale = nightSoft ? 0.58 : 1.0;
            const double whisperScale = whisperMode ? 0.42 : 1.0;
            const double eqMakeUp = (eqMode == 2 && !whisperMode) ? 1.15 : 1.0;
            const double masterDrive = static_cast<double>(volScale) * preAmpGain * loudnessTrim *
                                       eqMakeUp * nightScale * whisperScale;
            const bool useRumbleCut = (eqMode != 0 && eqMode != 3);
            const size_t rampInSamples = fadeInRamp ? std::max<size_t>(1, static_cast<size_t>(outRate * 0.055)) : 0;
            const size_t rampOutSamples = std::max<size_t>(1, static_cast<size_t>(outRate * 0.015));
            const double speechRatio = static_cast<double>(sampleRate) / static_cast<double>(outRate);
            const size_t delaySamples = std::clamp<size_t>(static_cast<size_t>(outRate * 0.00048), 6, 56);

            size_t frameOffset = 0;
            while (frameOffset < outSpeechFrames && !gStopRequested.load(std::memory_order_acquire)) {
                const size_t framesNow = std::min(kDspChunkFrames, outSpeechFrames - frameOffset);

                for (size_t k = 0; k < framesNow; ++k) {
                    const size_t i = frameOffset + k;
                    double y = (sampleRate == outRate)
                        ? static_cast<double>(raw[i]) / 32768.0
                        : cubicHermiteResample(raw, n, static_cast<double>(i) * speechRatio);

                    const double dcOut = y - mDsp.dcPrevIn + 0.995 * mDsp.dcPrevOut;
                    mDsp.dcPrevIn = y;
                    mDsp.dcPrevOut = dcOut;
                    y = dcOut;

                    if (useRumbleCut) y = mDsp.hpf.process(y);
                    if (mDsp.hasPresence) y = mDsp.presence.process(y);
                    if (mDsp.hasAir) y = mDsp.air.process(y);
                    if (deEsser) y = mDsp.deEsserFilter.process(y);

                    const double rampIn = (rampInSamples > 0 && i < rampInSamples)
                        ? static_cast<double>(i) / static_cast<double>(rampInSamples) : 1.0;
                    const size_t framesRemaining = outSpeechFrames - 1 - i;
                    const double rampOut = (framesRemaining < rampOutSamples)
                        ? static_cast<double>(framesRemaining) / static_cast<double>(rampOutSamples) : 1.0;

                    double driven = y * masterDrive * rampIn * rampOut;
                    const double absVal = std::fabs(driven);
                    mDsp.envFollower = (absVal > mDsp.envFollower)
                        ? (mDsp.envFollower * 0.68 + absVal * 0.32)
                        : (mDsp.envFollower * 0.996 + absVal * 0.004);
                    if (mDsp.envFollower > 0.76) {
                        driven *= (0.76 / mDsp.envFollower);
                    }

                    const float fDriven = static_cast<float>(driven);
                    const float fa = std::fabs(fDriven);
                    const float finalSample = (fa > 0.86f)
                        ? ((fDriven >= 0.0f ? 1.0f : -1.0f) * (0.86f + 0.125f * static_cast<float>(std::tanh((fa - 0.86f) / 0.125f))))
                        : fDriven;

                    if (spatialStereo) {
                        mDsp.haasRing[mDsp.ringIdx] = finalSample;
                        const float delayed = mDsp.haasRing[(mDsp.ringIdx + 64 - delaySamples) & 63];
                        mDsp.ringIdx = (mDsp.ringIdx + 1) & 63;
                        const float warmDelay = static_cast<float>(mDsp.crossfeedLpf.process(static_cast<double>(delayed)));
                        chunkBuf[k * 2] = finalSample;
                        chunkBuf[k * 2 + 1] = finalSample * 0.76f + warmDelay * 0.24f;
                    } else {
                        chunkBuf[k * 2] = finalSample;
                        chunkBuf[k * 2 + 1] = finalSample;
                    }
                }

                if (!pushSamplesBlocking(chunkBuf.data(), framesNow * 2)) {
                    mActiveProducers.fetch_sub(1, std::memory_order_acq_rel);
                    return false;
                }
                frameOffset += framesNow;
            }
        }

        bool ok = !gStopRequested.load(std::memory_order_acquire) &&
                  !mStreamBroken.load(std::memory_order_acquire);

        if (ok && waitForDrain) {
            const int64_t totalDurMs = (static_cast<int64_t>(outChimeFrames + gapFrames + outSpeechFrames) * 1000LL) / outRate;
            ok = drainPlayback(totalDurMs + 1600LL);
        }

        mActiveProducers.fetch_sub(1, std::memory_order_acq_rel);
        return ok;
    }

    void requestSoftStop() noexcept {
        gStopRequested.store(true, std::memory_order_release);
        mFadeFramesLeft.store(mFadeFramesTotal, std::memory_order_release);
        clearLiveTelemetry();
    }

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream*, void* audioData, int32_t numFrames) override {
        auto* out = static_cast<float*>(audioData);
        const int32_t channels = std::max(mChannels, 1);
        const int32_t totalSamples = numFrames * channels;

        if (gStopRequested.load(std::memory_order_acquire)) {
            const int32_t fadeTotal = std::max(mFadeFramesTotal, 1);
            const int32_t fadeLeft = mFadeFramesLeft.load(std::memory_order_relaxed);
            const uint64_t r = mReadPos.load(std::memory_order_relaxed);
            const uint64_t w = mWritePos.load(std::memory_order_acquire);
            const uint64_t availSamples = (w > r) ? (w - r) : 0ULL;

            if (fadeLeft > 0 && availSamples > 0ULL) {
                const int32_t availFrames = static_cast<int32_t>(availSamples / static_cast<uint64_t>(channels));
                const int32_t framesToFade = std::min({numFrames, fadeLeft, availFrames});
                for (int32_t f = 0; f < framesToFade; ++f) {
                    const float gain = static_cast<float>(fadeLeft - f) / static_cast<float>(fadeTotal);
                    for (int32_t c = 0; c < channels; ++c) {
                        const uint64_t idx = (r + static_cast<uint64_t>(f * channels + c)) & kRingMask;
                        out[f * channels + c] = mRing[idx] * gain;
                    }
                }
                if (framesToFade * channels < totalSamples) {
                    std::fill(out + framesToFade * channels, out + totalSamples, 0.0f);
                }
                const int32_t newFade = fadeLeft - framesToFade;
                mFadeFramesLeft.store(newFade, std::memory_order_relaxed);
                mReadPos.store(newFade <= 0 ? w : (r + static_cast<uint64_t>(framesToFade * channels)), std::memory_order_release);
            } else {
                std::fill(out, out + totalSamples, 0.0f);
                mReadPos.store(w, std::memory_order_release);
                mFadeFramesLeft.store(0, std::memory_order_relaxed);
            }
            clearLiveTelemetry();
            return oboe::DataCallbackResult::Continue;
        }

        const uint64_t r = mReadPos.load(std::memory_order_relaxed);
        const uint64_t w = mWritePos.load(std::memory_order_acquire);
        const uint64_t availSamples = (w > r) ? (w - r) : 0ULL;

        if (availSamples == 0ULL) {
            std::fill(out, out + totalSamples, 0.0f);
            if (gTelemetryEnabled.load(std::memory_order_relaxed)) {
                mSmoothRms *= 0.6f;
                if (mSmoothRms < 0.004f) {
                    clearLiveTelemetry();
                } else {
                    gLiveRms.store(mSmoothRms, std::memory_order_relaxed);
                    float* sharedPtr = gSharedTelemetryPtr.load(std::memory_order_acquire);
                    if (sharedPtr != nullptr) sharedPtr[0] = mSmoothRms;
                }
            }
            return oboe::DataCallbackResult::Continue;
        }

        const int32_t samplesToCopy = static_cast<int32_t>(
            std::min<uint64_t>(static_cast<uint64_t>(totalSamples), availSamples)
        );
        const size_t startIdx = static_cast<size_t>(r & kRingMask);
        const size_t firstPart = std::min(static_cast<size_t>(samplesToCopy), kRingCapacity - startIdx);

        std::copy_n(mRing.data() + startIdx, firstPart, out);
        const size_t secondPart = static_cast<size_t>(samplesToCopy) - firstPart;
        if (secondPart > 0) std::copy_n(mRing.data(), secondPart, out + firstPart);
        if (samplesToCopy < totalSamples) std::fill(out + samplesToCopy, out + totalSamples, 0.0f);

        mReadPos.store(r + static_cast<uint64_t>(samplesToCopy), std::memory_order_release);

        if (gTelemetryEnabled.load(std::memory_order_relaxed)) {
            const double sumSq = computeFloatSumSqNeon(out, static_cast<size_t>(samplesToCopy));
            const float rms = samplesToCopy > 0
                ? static_cast<float>(std::min(1.0, std::sqrt(sumSq / samplesToCopy) * 2.8))
                : 0.0f;
            mSmoothRms = mSmoothRms * 0.28f + rms * 0.72f;
            gLiveRms.store(mSmoothRms, std::memory_order_relaxed);

            float* sharedPtr = gSharedTelemetryPtr.load(std::memory_order_acquire);
            if (sharedPtr != nullptr) sharedPtr[0] = mSmoothRms;

            const int32_t framesCopied = samplesToCopy / channels;
            const int specN = std::min<int>(framesCopied, 160);
            if (specN >= 24) {
                const float denom = static_cast<float>(specN) * 0.24f;
                for (int b = 0; b < 8; ++b) {
                    const float c = mGoertzelCoeff[b];
                    float q1 = 0.0f, q2 = 0.0f;
                    for (int k = 0; k < specN; ++k) {
                        const float x = out[k * channels];
                        const float q0 = c * q1 - q2 + x;
                        q2 = q1;
                        q1 = q0;
                    }
                    const float magSq = std::max(0.0f, q1 * q1 + q2 * q2 - c * q1 * q2);
                    const float norm = std::min(1.0f, std::sqrt(magSq) / denom);
                    mSmoothBands[b] = mSmoothBands[b] * 0.34f + norm * 0.66f;
                    gLiveBands[b].store(mSmoothBands[b], std::memory_order_relaxed);
                    if (sharedPtr != nullptr) sharedPtr[1 + b] = mSmoothBands[b];
                }
            }
        }

        return oboe::DataCallbackResult::Continue;
    }

    void onErrorAfterClose(oboe::AudioStream*, oboe::Result) override {
        mStreamBroken.store(true, std::memory_order_release);
        clearLiveTelemetry();
    }

private:
    PersistentOboeEngine() : mRing(kRingCapacity, 0.0f) {}

    static int64_t nowMs() noexcept {
        return std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now().time_since_epoch()
        ).count();
    }

    void configureGoertzel(int32_t sampleRate) noexcept {
        constexpr std::array<float, 8> kBandFreqs = {135.f, 260.f, 500.f, 920.f, 1550.f, 2500.f, 4000.f, 6400.f};
        const float maxF = static_cast<float>(sampleRate) * 0.44f;
        for (size_t b = 0; b < 8; ++b) {
            const float f = std::min(kBandFreqs[b], maxF);
            mGoertzelCoeff[b] = 2.0f * std::cos(2.0f * static_cast<float>(M_PI) * f / static_cast<float>(sampleRate));
        }
    }

    void closeStreamLocked() {
        if (mStream) {
            mStream->stop();
            mStream->close();
            mStream.reset();
        }
    }

    void startIdleReaperIfNeeded() {
        if (mReaperStarted.exchange(true, std::memory_order_acq_rel)) return;
        std::thread([this]() {
            while (true) {
                std::this_thread::sleep_for(std::chrono::milliseconds(700));
                if (mActiveProducers.load(std::memory_order_acquire) > 0) continue;
                if (mWritePos.load(std::memory_order_acquire) > mReadPos.load(std::memory_order_acquire)) continue;
                if ((nowMs() - mLastActivityMs.load(std::memory_order_relaxed)) >= 2500) {
                    std::lock_guard<std::mutex> lock(mStreamMutex);
                    if (mStream && mActiveProducers.load(std::memory_order_acquire) == 0 &&
                        mWritePos.load(std::memory_order_acquire) <= mReadPos.load(std::memory_order_acquire) &&
                        (nowMs() - mLastActivityMs.load(std::memory_order_relaxed)) >= 2500) {
                        closeStreamLocked();
                        clearLiveTelemetry();
                    }
                }
            }
        }).detach();
    }

    std::mutex mStreamMutex;
    std::mutex mDspMutex;
    std::shared_ptr<oboe::AudioStream> mStream;
    std::vector<float> mRing;
    PersistentDspState mDsp;
    std::atomic<uint64_t> mReadPos{0};
    std::atomic<uint64_t> mWritePos{0};
    std::atomic<int32_t> mActiveProducers{0};
    std::atomic<int64_t> mLastActivityMs{0};
    std::atomic<int32_t> mFadeFramesLeft{0};
    std::atomic<bool> mStreamBroken{false};
    std::atomic<bool> mReaperStarted{false};

    int32_t mSampleRate = 48000;
    int32_t mChannels = 2;
    int32_t mUsageType = 1;
    int32_t mFadeFramesTotal = 576;
    std::array<float, 8> mGoertzelCoeff{};
    std::array<float, 8> mSmoothBands{};
    float mSmoothRms = 0.0f;
};

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_lexora_app_engine_NativeAudioBridge_nativePlayPcm(
    JNIEnv* env, jobject, jshortArray pcmMonoArray, jint sampleRate, jint targetOutputRate,
    jint usageType, jfloat volScale, jint preAmpDb, jint clarityPct, jint eqMode,
    jboolean ambientBoost, jboolean spatialStereo, jboolean whisperMode, jboolean deEsser,
    jboolean fadeInRamp, jboolean nightSoft, jshortArray chimeMonoArray, jint chimeSampleRate, jfloat chimeGain) {

    if (pcmMonoArray == nullptr || sampleRate < 8000) return JNI_FALSE;
    const jsize n = env->GetArrayLength(pcmMonoArray);
    if (n <= 0) return JNI_FALSE;

    const int32_t outRate = (targetOutputRate >= 8000 && targetOutputRate <= 96000) ? targetOutputRate : sampleRate;
    jshort* raw = env->GetShortArrayElements(pcmMonoArray, nullptr);
    if (raw == nullptr) return JNI_FALSE;

    jsize chimeLen = 0;
    jshort* craw = nullptr;
    if (chimeMonoArray != nullptr && chimeSampleRate >= 8000) {
        chimeLen = env->GetArrayLength(chimeMonoArray);
        if (chimeLen > 0) craw = env->GetShortArrayElements(chimeMonoArray, nullptr);
    }

    const bool ok = PersistentOboeEngine::instance().streamPcmZeroHeap(
        raw, n, sampleRate, outRate, usageType, volScale, preAmpDb, clarityPct,
        eqMode, ambientBoost, spatialStereo, whisperMode, deEsser, fadeInRamp, nightSoft,
        craw, chimeLen, chimeSampleRate, chimeGain, true, true
    );

    if (craw != nullptr) env->ReleaseShortArrayElements(chimeMonoArray, craw, JNI_ABORT);
    env->ReleaseShortArrayElements(pcmMonoArray, raw, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_lexora_app_engine_NativeAudioBridge_nativeStreamPcmChunk(
    JNIEnv* env, jobject, jshortArray pcmMonoArray, jint sampleRate, jint targetOutputRate,
    jint usageType, jfloat volScale, jint preAmpDb, jint clarityPct, jint eqMode,
    jboolean ambientBoost, jboolean spatialStereo, jboolean whisperMode, jboolean deEsser,
    jboolean fadeInRamp, jboolean nightSoft, jshortArray chimeMonoArray, jint chimeSampleRate,
    jfloat chimeGain, jboolean resetDspHistory, jboolean waitForDrain) {

    if (pcmMonoArray == nullptr || sampleRate < 8000) return JNI_FALSE;
    const jsize n = env->GetArrayLength(pcmMonoArray);
    if (n <= 0) return JNI_FALSE;

    const int32_t outRate = (targetOutputRate >= 8000 && targetOutputRate <= 96000) ? targetOutputRate : sampleRate;
    jshort* raw = env->GetShortArrayElements(pcmMonoArray, nullptr);
    if (raw == nullptr) return JNI_FALSE;

    jsize chimeLen = 0;
    jshort* craw = nullptr;
    if (chimeMonoArray != nullptr && chimeSampleRate >= 8000) {
        chimeLen = env->GetArrayLength(chimeMonoArray);
        if (chimeLen > 0) craw = env->GetShortArrayElements(chimeMonoArray, nullptr);
    }

    const bool ok = PersistentOboeEngine::instance().streamPcmZeroHeap(
        raw, n, sampleRate, outRate, usageType, volScale, preAmpDb, clarityPct,
        eqMode, ambientBoost, spatialStereo, whisperMode, deEsser, fadeInRamp, nightSoft,
        craw, chimeLen, chimeSampleRate, chimeGain, resetDspHistory == JNI_TRUE, waitForDrain == JNI_TRUE
    );

    if (craw != nullptr) env->ReleaseShortArrayElements(chimeMonoArray, craw, JNI_ABORT);
    env->ReleaseShortArrayElements(pcmMonoArray, raw, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_lexora_app_engine_NativeAudioBridge_nativeDrain(JNIEnv*, jobject, jlong maxWaitMs) {
    return PersistentOboeEngine::instance().drainPlayback(static_cast<int64_t>(maxWaitMs)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_lexora_app_engine_NativeAudioBridge_nativeStop(JNIEnv*, jobject) {
    PersistentOboeEngine::instance().requestSoftStop();
}

JNIEXPORT void JNICALL
Java_com_lexora_app_engine_NativeAudioBridge_nativeBindTelemetryBuffer(JNIEnv* env, jobject, jobject directBuf) {
    if (directBuf == nullptr) {
        gSharedTelemetryPtr.store(nullptr, std::memory_order_release);
        return;
    }
    const jlong cap = env->GetDirectBufferCapacity(directBuf);
    void* addr = env->GetDirectBufferAddress(directBuf);
    if (addr != nullptr && cap >= static_cast<jlong>(9 * sizeof(float))) {
        gSharedTelemetryPtr.store(static_cast<float*>(addr), std::memory_order_release);
    }
}

JNIEXPORT void JNICALL
Java_com_lexora_app_engine_NativeAudioBridge_nativeSetTelemetryEnabled(JNIEnv*, jobject, jboolean enabled) {
    const bool on = (enabled == JNI_TRUE);
    gTelemetryEnabled.store(on, std::memory_order_relaxed);
    if (!on) clearLiveTelemetry();
}

JNIEXPORT jfloat JNICALL
Java_com_lexora_app_engine_NativeAudioBridge_nativeGetLiveRms(JNIEnv*, jobject) {
    return gLiveRms.load(std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_lexora_app_engine_NativeAudioBridge_nativeGetLiveSpectrum(JNIEnv* env, jobject, jfloatArray out8) {
    if (out8 == nullptr || env->GetArrayLength(out8) < 8) return;
    jfloat buf[8];
    for (int i = 0; i < 8; ++i) buf[i] = gLiveBands[i].load(std::memory_order_relaxed);
    env->SetFloatArrayRegion(out8, 0, 8, buf);
}

}  // extern "C"
