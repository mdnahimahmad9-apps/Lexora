#include <jni.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <vector>

#if defined(__ARM_NEON) && defined(__aarch64__)
#include <arm_neon.h>
#endif

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

namespace {

constexpr int kSampleRate = 16000;
constexpr int kFrameLen = 400;     // 25ms @ 16kHz
constexpr int kHopLen = 160;       // 10ms @ 16kHz
constexpr int kFftSize = 512;
constexpr int kFftBins = (kFftSize / 2) + 1;  // 257
constexpr int kNumMelBands = 20;
constexpr int kNumMfcc = 12;

static_assert(kNumMfcc == 12, "NEON DTW assumes 12 MFCC dimensions");

std::atomic<float> gAdaptiveNoiseFloor{0.006f};

float computeRmsFast(const jshort* data, jsize count) noexcept {
    if (count <= 0) return 0.0f;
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
    return static_cast<float>(std::sqrt(sumSq / static_cast<double>(count)));
}

struct MfccTables {
    std::array<float, kFrameLen> hamming{};
    std::array<int, kNumMelBands + 2> melBins{};
    std::array<std::array<float, kNumMelBands>, kNumMfcc> dctMatrix{};
    std::array<int, kFftSize> bitRev{};
    std::array<float, 10> stageCos{};
    std::array<float, 10> stageSin{};

    MfccTables() {
        for (int n = 0; n < kFrameLen; ++n) {
            hamming[n] = 0.54f - 0.46f * std::cos(2.0f * static_cast<float>(M_PI) * n / (kFrameLen - 1));
        }

        const float melLow = 2595.0f * std::log10f(1.0f + 100.0f / 700.0f);
        const float melHigh = 2595.0f * std::log10f(1.0f + 7200.0f / 700.0f);
        for (int i = 0; i < kNumMelBands + 2; ++i) {
            const float mel = melLow + (melHigh - melLow) * (static_cast<float>(i) / (kNumMelBands + 1));
            const float hz = 700.0f * (std::pow(10.0f, mel / 2595.0f) - 1.0f);
            const int bin = static_cast<int>(std::floor((kFftSize + 1) * hz / static_cast<float>(kSampleRate)));
            melBins[i] = std::clamp(bin, 0, kFftBins - 1);
        }

        const float norm = std::sqrt(2.0f / static_cast<float>(kNumMelBands));
        for (int k = 0; k < kNumMfcc; ++k) {
            const int cIdx = k + 1;
            for (int m = 0; m < kNumMelBands; ++m) {
                dctMatrix[k][m] = norm * std::cos(static_cast<float>(M_PI) * cIdx * (m + 0.5f) / kNumMelBands);
            }
        }

        int j = 0;
        for (int i = 0; i < kFftSize; ++i) {
            bitRev[i] = j;
            int m = kFftSize >> 1;
            while (m >= 1 && j >= m) {
                j -= m;
                m >>= 1;
            }
            j += m;
        }
        for (int s = 1; s <= 9; ++s) {
            const float angle = -2.0f * static_cast<float>(M_PI) / static_cast<float>(1 << s);
            stageCos[s] = std::cos(angle);
            stageSin[s] = std::sin(angle);
        }
    }
};

const MfccTables& getTables() {
    static const MfccTables kTables;
    return kTables;
}

void fft512Real(
    std::array<float, kFftSize>& real,
    std::array<float, kFftSize>& imag,
    const MfccTables& tbl) noexcept {

    imag.fill(0.0f);
    for (int i = 0; i < kFftSize; ++i) {
        const int j = tbl.bitRev[i];
        if (i < j) std::swap(real[i], real[j]);
    }
    for (int s = 1; s <= 9; ++s) {
        const int len = 1 << s;
        const int half = len >> 1;
        const float wLenR = tbl.stageCos[s];
        const float wLenI = tbl.stageSin[s];
        for (int i = 0; i < kFftSize; i += len) {
            float wR = 1.0f, wI = 0.0f;
            for (int k = 0; k < half; ++k) {
                const int uIdx = i + k;
                const int vIdx = uIdx + half;
                const float tR = wR * real[vIdx] - wI * imag[vIdx];
                const float tI = wR * imag[vIdx] + wI * real[vIdx];
                real[vIdx] = real[uIdx] - tR;
                imag[vIdx] = imag[uIdx] - tI;
                real[uIdx] += tR;
                imag[uIdx] += tI;
                const float nextWR = wR * wLenR - wI * wLenI;
                wI = wR * wLenI + wI * wLenR;
                wR = nextWR;
            }
        }
    }
}

inline void computePowerSpectrumNeon(
    const std::array<float, kFftSize>& real,
    const std::array<float, kFftSize>& imag,
    std::array<float, kFftBins>& power) noexcept {
    int b = 0;
#if defined(__ARM_NEON) && defined(__aarch64__)
    for (; b + 4 <= kFftBins - 1; b += 4) {
        float32x4_t vr = vld1q_f32(real.data() + b);
        float32x4_t vi = vld1q_f32(imag.data() + b);
        vst1q_f32(power.data() + b, vfmaq_f32(vmulq_f32(vr, vr), vi, vi));
    }
#endif
    for (; b < kFftBins; ++b) {
        power[b] = real[b] * real[b] + imag[b] * imag[b];
    }
}

std::vector<float> extractNormalizedMfcc(const jshort* raw, jsize n) {
    if (n < kFrameLen + kHopLen) return {};

    thread_local std::vector<float> clean;
    thread_local std::vector<float> subRms;
    thread_local std::vector<float> sig;

    clean.resize(static_cast<size_t>(n));
    double hpPrevIn = 0.0, hpPrevOut = 0.0;
    float peakAbs = 0.0f;
    for (jsize i = 0; i < n; ++i) {
        const double x = static_cast<double>(raw[i]) / 32768.0;
        const double hp = 0.968 * (hpPrevOut + x - hpPrevIn);
        hpPrevIn = x;
        hpPrevOut = hp;
        const float f = static_cast<float>(hp);
        clean[i] = f;
        peakAbs = std::max(peakAbs, std::fabs(f));
    }
    if (peakAbs < 0.010f) return {};

    const int totalSubFrames = static_cast<int>(n / kHopLen);
    if (totalSubFrames < 14) return {};
    subRms.resize(static_cast<size_t>(totalSubFrames));
    float maxSubRms = 0.0f;
    for (int sf = 0; sf < totalSubFrames; ++sf) {
        double sq = 0.0;
        const int base = sf * kHopLen;
        for (int k = 0; k < kHopLen; ++k) {
            const float s = clean[base + k];
            sq += static_cast<double>(s) * static_cast<double>(s);
        }
        subRms[sf] = static_cast<float>(std::sqrt(sq / kHopLen));
        maxSubRms = std::max(maxSubRms, subRms[sf]);
    }
    if (maxSubRms < 0.012f) return {};

    const float thresh = std::max(0.008f, maxSubRms * 0.14f);
    int firstSf = -1, lastSf = -1;
    for (int sf = 0; sf < totalSubFrames; ++sf) {
        if (subRms[sf] >= thresh) {
            if (firstSf < 0) firstSf = sf;
            lastSf = sf;
        }
    }
    if (firstSf < 0 || (lastSf - firstSf) < 12) return {};

    firstSf = std::max(0, firstSf - 3);
    lastSf = std::min(totalSubFrames - 1, lastSf + 3);
    const int startSample = firstSf * kHopLen;
    const int endSample = std::min<int>(static_cast<int>(n), (lastSf + 1) * kHopLen);
    const int activeLen = endSample - startSample;
    if (activeLen < kFrameLen + kHopLen) return {};

    float activePeak = 0.0f;
    for (int i = startSample; i < endSample; ++i) {
        activePeak = std::max(activePeak, std::fabs(clean[i]));
    }
    const float gainScale = (activePeak > 1e-4f) ? (0.85f / activePeak) : 1.0f;

    sig.resize(static_cast<size_t>(activeLen));
    sig[0] = clean[startSample] * gainScale;
    for (int i = 1; i < activeLen; ++i) {
        sig[i] = (clean[startSample + i] * gainScale) - 0.97f * (clean[startSample + i - 1] * gainScale);
    }

    const auto& tbl = getTables();
    const int numFrames = ((activeLen - kFrameLen) / kHopLen) + 1;
    if (numFrames < 6) return {};

    std::vector<float> mfcc(static_cast<size_t>(numFrames * kNumMfcc), 0.0f);
    std::array<float, kFftSize> real{};
    std::array<float, kFftSize> imag{};
    std::array<float, kFftBins> power{};
    std::array<float, kNumMelBands> logMel{};

    for (int f = 0; f < numFrames; ++f) {
        real.fill(0.0f);
        const int offset = f * kHopLen;
        for (int k = 0; k < kFrameLen; ++k) real[k] = sig[offset + k] * tbl.hamming[k];
        fft512Real(real, imag, tbl);
        computePowerSpectrumNeon(real, imag, power);

        for (int m = 0; m < kNumMelBands; ++m) {
            const int left = tbl.melBins[m], center = tbl.melBins[m + 1], right = tbl.melBins[m + 2];
            float sum = 0.0f;
            if (center > left) {
                const float invL = 1.0f / static_cast<float>(center - left);
                for (int b = left; b < center; ++b) sum += power[b] * (static_cast<float>(b - left) * invL);
            }
            if (right > center) {
                const float invR = 1.0f / static_cast<float>(right - center);
                for (int b = center; b <= right; ++b) sum += power[b] * (static_cast<float>(right - b) * invR);
            } else {
                sum += power[center];
            }
            logMel[m] = std::log(std::max(sum, 1e-6f));
        }

        for (int c = 0; c < kNumMfcc; ++c) {
            float val = 0.0f;
            for (int m = 0; m < kNumMelBands; ++m) val += logMel[m] * tbl.dctMatrix[c][m];
            mfcc[static_cast<size_t>(f * kNumMfcc + c)] = val;
        }
    }

    for (int c = 0; c < kNumMfcc; ++c) {
        double sum = 0.0;
        for (int f = 0; f < numFrames; ++f) sum += mfcc[static_cast<size_t>(f * kNumMfcc + c)];
        const double mean = sum / static_cast<double>(numFrames);
        double varSum = 0.0;
        for (int f = 0; f < numFrames; ++f) {
            const double d = mfcc[static_cast<size_t>(f * kNumMfcc + c)] - mean;
            varSum += d * d;
        }
        const double invStd = 1.0 / std::sqrt((varSum / static_cast<double>(numFrames)) + 1e-4);
        for (int f = 0; f < numFrames; ++f) {
            const float normVal = static_cast<float>((mfcc[static_cast<size_t>(f * kNumMfcc + c)] - mean) * invStd);
            mfcc[static_cast<size_t>(f * kNumMfcc + c)] = std::clamp(normVal, -4.0f, 4.0f);
        }
    }
    return mfcc;
}

inline float mfccFrameDistanceNeon(const float* qVec, const float* rVec) noexcept {
#if defined(__ARM_NEON) && defined(__aarch64__)
    float32x4_t d0 = vsubq_f32(vld1q_f32(qVec), vld1q_f32(rVec));
    float32x4_t d1 = vsubq_f32(vld1q_f32(qVec + 4), vld1q_f32(rVec + 4));
    float32x4_t d2 = vsubq_f32(vld1q_f32(qVec + 8), vld1q_f32(rVec + 8));
    float32x4_t acc = vmulq_f32(d0, d0);
    acc = vfmaq_f32(acc, d1, d1);
    acc = vfmaq_f32(acc, d2, d2);
    return std::sqrt(vaddvq_f32(acc) / 12.0f);
#else
    float sq = 0.0f;
    for (int d = 0; d < kNumMfcc; ++d) {
        const float diff = qVec[d] - rVec[d];
        sq += diff * diff;
    }
    return std::sqrt(sq / static_cast<float>(kNumMfcc));
#endif
}

float dtwDistance(const float* q, int t1, const float* ref, int t2) noexcept {
    if (t1 < 6 || t2 < 6) return 999.0f;
    if (t1 > t2 * 2.4f || t2 > t1 * 2.4f) return 999.0f;

    const int band = std::max(8, std::max(t1, t2) / 3);
    constexpr float kInf = 1e9f;

    thread_local std::vector<float> prev;
    thread_local std::vector<float> curr;
    prev.assign(static_cast<size_t>(t2 + 1), kInf);
    curr.assign(static_cast<size_t>(t2 + 1), kInf);
    prev[0] = 0.0f;

    for (int i = 1; i <= t1; ++i) {
        std::fill(curr.begin(), curr.end(), kInf);
        const int centerJ = (i * t2) / t1;
        const int jStart = std::max(1, centerJ - band);
        const int jEnd = std::min(t2, centerJ + band);

        const float* qVec = q + (i - 1) * kNumMfcc;
        for (int j = jStart; j <= jEnd; ++j) {
            const float* rVec = ref + (j - 1) * kNumMfcc;
            const float dist = mfccFrameDistanceNeon(qVec, rVec);
            const float bestPrev = std::min(prev[j - 1], std::min(prev[j] * 1.02f, curr[j - 1] * 1.02f));
            if (bestPrev < kInf * 0.5f) curr[j] = bestPrev + dist;
        }
        prev.swap(curr);
    }

    if (prev[t2] >= kInf * 0.5f) return 999.0f;
    return prev[t2] / (0.5f * static_cast<float>(t1 + t2));
}

float computeAcousticLiveness(const jshort* raw, jsize n) noexcept {
    if (n < kFftSize) return 1.0f;
    const auto& tbl = getTables();
    std::array<float, kFftSize> real{};
    std::array<float, kFftSize> imag{};
    std::array<float, kFftBins> power{};

    const int mid = std::max<int>(0, (static_cast<int>(n) / 2) - (kFftSize / 2));
    for (int i = 0; i < kFftSize; ++i) {
        const float win = (i < kFrameLen) ? tbl.hamming[i] : 0.5f;
        real[i] = (static_cast<float>(raw[mid + i]) / 32768.0f) * win;
    }
    fft512Real(real, imag, tbl);
    computePowerSpectrumNeon(real, imag, power);

    double lowBand = 0.0, midBand = 0.0;
    for (int b = 3; b <= 9; ++b) lowBand += power[b];
    for (int b = 10; b <= 80; ++b) midBand += power[b];
    const double ratio = lowBand / std::max(midBand, 1e-6);
    return static_cast<float>(std::clamp(ratio * 4.5, 0.0, 1.0));
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_lexora_app_voice_NativeWakeBridge_nativeAnalyzeVadFrame(JNIEnv* env, jobject, jshortArray frame16k, jfloatArray outMetrics3) {
    if (frame16k == nullptr) return JNI_FALSE;
    const jsize n = env->GetArrayLength(frame16k);
    if (n < 160) return JNI_FALSE;
    jshort* raw = env->GetShortArrayElements(frame16k, nullptr);
    if (raw == nullptr) return JNI_FALSE;

    const float rms = computeRmsFast(raw, n);
    int zeroCrossings = 0;
    double highBandEnergy = 0.0, lowRumbleEnergy = 0.0, lpPrev = 0.0;
    for (jsize i = 1; i < n; ++i) {
        if ((raw[i] >= 0 && raw[i - 1] < 0) || (raw[i] < 0 && raw[i - 1] >= 0)) zeroCrossings++;
        const double x = static_cast<double>(raw[i]) / 32768.0;
        const double xPrev = static_cast<double>(raw[i - 1]) / 32768.0;
        const double diff = x - xPrev;
        highBandEnergy += diff * diff;
        lpPrev = lpPrev * 0.90 + x * 0.10;
        lowRumbleEnergy += lpPrev * lpPrev;
    }
    env->ReleaseShortArrayElements(frame16k, raw, JNI_ABORT);

    const float zcr = static_cast<float>(zeroCrossings) / static_cast<float>(n);
    const float bandRatio = static_cast<float>(highBandEnergy / std::max(lowRumbleEnergy, 1e-7));
    float floor = gAdaptiveNoiseFloor.load(std::memory_order_relaxed);
    const bool speechSpectrum = (zcr > 0.025f && zcr < 0.42f && bandRatio > 0.06f);
    const bool isSpeech = (rms >= std::max(0.011f, floor * 2.55f)) && speechSpectrum;

    if (!isSpeech) {
        floor = floor * 0.96f + std::min(rms, 0.060f) * 0.04f;
        gAdaptiveNoiseFloor.store(std::clamp(floor, 0.003f, 0.060f), std::memory_order_relaxed);
    }
    if (outMetrics3 != nullptr && env->GetArrayLength(outMetrics3) >= 3) {
        jfloat metrics[3] = {rms, bandRatio, floor};
        env->SetFloatArrayRegion(outMetrics3, 0, 3, metrics);
    }
    return isSpeech ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jfloatArray JNICALL
Java_com_lexora_app_voice_NativeWakeBridge_nativeExtractMfcc(JNIEnv* env, jobject, jshortArray pcm16k) {
    if (pcm16k == nullptr) return env->NewFloatArray(0);
    const jsize n = env->GetArrayLength(pcm16k);
    if (n < kFrameLen + kHopLen) return env->NewFloatArray(0);
    jshort* raw = env->GetShortArrayElements(pcm16k, nullptr);
    if (raw == nullptr) return env->NewFloatArray(0);

    std::vector<float> features = extractNormalizedMfcc(raw, n);
    env->ReleaseShortArrayElements(pcm16k, raw, JNI_ABORT);

    if (features.empty()) return env->NewFloatArray(0);
    jfloatArray out = env->NewFloatArray(static_cast<jsize>(features.size()));
    if (out != nullptr) env->SetFloatArrayRegion(out, 0, static_cast<jsize>(features.size()), features.data());
    return out;
}

JNIEXPORT jfloat JNICALL
Java_com_lexora_app_voice_NativeWakeBridge_nativeCompareTemplates(JNIEnv* env, jobject, jfloatArray queryFlat, jfloatArray targetFlat) {
    if (queryFlat == nullptr || targetFlat == nullptr) return 999.0f;
    const jsize qL = env->GetArrayLength(queryFlat);
    const jsize tL = env->GetArrayLength(targetFlat);
    if (qL < kNumMfcc * 6 || tL < kNumMfcc * 6 || (qL % kNumMfcc) != 0 || (tL % kNumMfcc) != 0) return 999.0f;

    jfloat* qPtr = env->GetFloatArrayElements(queryFlat, nullptr);
    jfloat* tPtr = env->GetFloatArrayElements(targetFlat, nullptr);
    if (qPtr == nullptr || tPtr == nullptr) {
        if (qPtr != nullptr) env->ReleaseFloatArrayElements(queryFlat, qPtr, JNI_ABORT);
        if (tPtr != nullptr) env->ReleaseFloatArrayElements(targetFlat, tPtr, JNI_ABORT);
        return 999.0f;
    }

    const float dist = dtwDistance(qPtr, qL / kNumMfcc, tPtr, tL / kNumMfcc);
    env->ReleaseFloatArrayElements(queryFlat, qPtr, JNI_ABORT);
    env->ReleaseFloatArrayElements(targetFlat, tPtr, JNI_ABORT);
    return dist;
}

JNIEXPORT jfloat JNICALL
Java_com_lexora_app_voice_NativeWakeBridge_nativeComputeLivenessScore(JNIEnv* env, jobject, jshortArray pcm16k) {
    if (pcm16k == nullptr) return 1.0f;
    const jsize n = env->GetArrayLength(pcm16k);
    if (n < kFftSize) return 1.0f;
    jshort* raw = env->GetShortArrayElements(pcm16k, nullptr);
    if (raw == nullptr) return 1.0f;
    const float score = computeAcousticLiveness(raw, n);
    env->ReleaseShortArrayElements(pcm16k, raw, JNI_ABORT);
    return score;
}

JNIEXPORT void JNICALL
Java_com_lexora_app_voice_NativeWakeBridge_nativeResetVadNoiseFloor(JNIEnv*, jobject) {
    gAdaptiveNoiseFloor.store(0.006f, std::memory_order_relaxed);
}

}  // extern "C"
