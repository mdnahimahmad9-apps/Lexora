// Lexora Phase 4 — Native C++/ggml JNI wrapper for Zyphra ZONOS3-Mini.
//
// Targets: com.lexora.app.voice.zonos.ZonosNativeBridge
// Backend: ggml CPU (arm64-v8a NEON + dotprod + FP16 + Q4_0 runtime repack)
// Models:
//   - spk-encoder.gguf (~45 MB, MECT-B2 + ASTP, loaded transiently and freed immediately)
//   - backbone-ptq.gguf (~663 MB, 886M latent MoE / 100M active, embedded SuperBPE-8192)
//   - zac-keep2.gguf (~450 MB, ZAC-1 causal keep2_plain iSTFT decoder -> 44.1 kHz mono)

#include <jni.h>
#include <android/log.h>
#include <fcntl.h>
#include <unistd.h>

#include "ggml.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#include "spk-encoder.h"
#include "zac.h"
#include "zonos3.h"
#include "zonos3-generation.h"
#include "zonos3-sampler.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

#define ZONOS_LOG_TAG "LexoraZonosJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  ZONOS_LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  ZONOS_LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, ZONOS_LOG_TAG, __VA_ARGS__)

namespace {

constexpr int EXPECTED_SPEAKER_DIM = 192;
constexpr int FIRST_STREAM_CHUNK_FRAMES = 12;  // ~800 ms audio batch to minimize ZAC decode overhead
constexpr int STREAM_CHUNK_FRAMES = 12;        // ~800 ms audio batch for faster throughput
constexpr int MAX_UTTERANCE_SECONDS = 25;      // Safety cap per synthesized sentence chunk
constexpr double TAIL_FADE_OUT_MS = 12.0;      // Soft cosine fade-out to prevent click artifacts
constexpr int MAX_MOBILE_THREADS = 6;

// Engine global state guarded by g_engine_mutex.
// Cancellation uses a lock-free atomic flag so requestCancel() returns immediately from any thread.
std::mutex g_engine_mutex;
std::mutex g_error_mutex;
std::atomic<bool> g_cancel_requested{false};
std::atomic<bool> g_engine_ready{false};

zonos3_model g_backbone;
zac_model g_zac;
int g_num_threads = 4;
std::string g_last_error;

void set_last_error(const std::string & msg) {
    {
        std::lock_guard<std::mutex> lk(g_error_mutex);
        g_last_error = msg;
    }
    LOGE("%s", msg.c_str());
}

void clear_last_error() {
    std::lock_guard<std::mutex> lk(g_error_mutex);
    g_last_error.clear();
}

std::string get_last_error() {
    std::lock_guard<std::mutex> lk(g_error_mutex);
    return g_last_error;
}

std::string jstring_to_utf8(JNIEnv * env, jstring jstr) {
    if (!jstr) return {};
    const jsize len = env->GetStringLength(jstr);
    if (len <= 0) return {};
    // Android ART JNI GetStringUTFChars emits Modified UTF-8 (CESU-8 for astral code points).
    // Convert via UTF-16 so 4-byte emoji/symbols or rare scripts encode cleanly as standard UTF-8.
    const jchar * chars = env->GetStringChars(jstr, nullptr);
    if (!chars) return {};
    std::string out;
    out.reserve(static_cast<size_t>(len) * 2);
    for (jsize i = 0; i < len; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < len) {
            const uint32_t low = chars[i + 1];
            if (low >= 0xDC00 && low <= 0xDFFF) {
                cp = 0x10000 + (((cp - 0xD800) << 10) | (low - 0xDC00));
                ++i;
            } else {
                cp = 0xFFFD;
            }
        } else if (cp >= 0xDC00 && cp <= 0xDFFF) {
            cp = 0xFFFD;
        }
        if (cp < 0x80) {
            out.push_back(static_cast<char>(cp));
        } else if (cp < 0x800) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp < 0x10000) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }
    env->ReleaseStringChars(jstr, chars);
    return out;
}

int clamp_threads(int requested) {
    if (requested > 0) return std::clamp(requested, 1, 8);
    const unsigned hw = std::thread::hardware_concurrency();
    if (hw == 0) return 4;
    // Prefer up to half/most cores capped for mobile thermal headroom.
    const int recommended = hw >= 8 ? 4 : static_cast<int>(std::max(2u, hw / 2));
    return std::clamp(recommended, 1, MAX_MOBILE_THREADS);
}

bool file_readable(const std::string & path) {
    if (path.empty()) return false;
    std::ifstream in(path, std::ios::binary);
    return in.good();
}

void release_engine_locked() {
    g_engine_ready.store(false);
    zac_free(g_zac);
    g_zac = zac_model{};
    zonos3_model_free(g_backbone);
    g_backbone = zonos3_model{};
}

// ---------- RIFF/WAVE Reader (mono/multi-channel PCM 8/16/24/32 or IEEE Float32) ----------

uint16_t read_u16_le(const uint8_t * p) {
    return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}

uint32_t read_u32_le(const uint8_t * p) {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) |
           (static_cast<uint32_t>(p[3]) << 24);
}

int16_t read_i16_le(const uint8_t * p) {
    return static_cast<int16_t>(read_u16_le(p));
}

int32_t read_i32_le(const uint8_t * p) {
    return static_cast<int32_t>(read_u32_le(p));
}

float read_f32_le(const uint8_t * p) {
    const uint32_t bits = read_u32_le(p);
    float f = 0.0f;
    std::memcpy(&f, &bits, sizeof(float));
    return std::isfinite(f) ? std::clamp(f, -1.0f, 1.0f) : 0.0f;
}

bool read_wav_mono_f32(const std::string & path,
                       std::vector<float> & out_pcm,
                       int & out_sample_rate,
                       std::string & out_err) {
    out_pcm.clear();
    out_sample_rate = 0;

    std::ifstream in(path, std::ios::binary | std::ios::ate);
    if (!in) {
        out_err = "Cannot open WAV file: " + path;
        return false;
    }
    const std::streamsize sz = in.tellg();
    if (sz < 44) {
        out_err = "WAV file too small: " + path;
        return false;
    }
    in.seekg(0, std::ios::beg);
    std::vector<uint8_t> bytes(static_cast<size_t>(sz));
    if (!in.read(reinterpret_cast<char *>(bytes.data()), sz)) {
        out_err = "Failed to read WAV file: " + path;
        return false;
    }
    if (std::memcmp(bytes.data(), "RIFF", 4) != 0 || std::memcmp(bytes.data() + 8, "WAVE", 4) != 0) {
        out_err = "Invalid RIFF/WAVE header: " + path;
        return false;
    }

    uint16_t format = 0;
    uint16_t channels = 0;
    uint32_t sample_rate = 0;
    uint16_t bits_per_sample = 0;
    size_t data_offset = 0;
    size_t data_size = 0;
    bool has_fmt = false;
    bool has_data = false;

    size_t offset = 12;
    while (offset + 8 <= bytes.size()) {
        const uint8_t * hdr = bytes.data() + offset;
        const uint32_t chunk_size_raw = read_u32_le(hdr + 4);
        const size_t chunk_data = offset + 8;
        const size_t avail = bytes.size() - chunk_data;
        const size_t chunk_size = std::min<size_t>(chunk_size_raw, avail);

        if (std::memcmp(hdr, "fmt ", 4) == 0 && chunk_size >= 16) {
            const uint8_t * p = bytes.data() + chunk_data;
            format = read_u16_le(p);
            channels = read_u16_le(p + 2);
            sample_rate = read_u32_le(p + 4);
            bits_per_sample = read_u16_le(p + 14);
            if (format == 0xFFFE && chunk_size >= 40) {
                // WAVEFORMATEXTENSIBLE subformat code (first 2 bytes of GUID).
                static const uint8_t kGuidTail[14] = {
                    0x00, 0x00, 0x00, 0x00, 0x10, 0x00, 0x80, 0x00,
                    0x00, 0xAA, 0x00, 0x38, 0x9B, 0x71
                };
                if (read_u16_le(p + 26) == 0 && std::memcmp(p + 28, kGuidTail, sizeof(kGuidTail)) == 0) {
                    format = read_u16_le(p + 24);
                }
            }
            has_fmt = true;
        } else if (std::memcmp(hdr, "data", 4) == 0) {
            data_offset = chunk_data;
            data_size = chunk_size;
            has_data = true;
            if (has_fmt) break;
        }

        const size_t padded = static_cast<size_t>(chunk_size_raw) + (chunk_size_raw & 1u);
        if (chunk_data + padded <= offset || chunk_data + padded > bytes.size()) break;
        offset = chunk_data + padded;
    }

    if (!has_fmt || !has_data || channels == 0 || sample_rate == 0 || bits_per_sample == 0 || (bits_per_sample % 8) != 0) {
        out_err = "Malformed WAV chunks in: " + path;
        return false;
    }
    if (format != 1 && format != 3) {
        out_err = "Unsupported WAV format code " + std::to_string(format);
        return false;
    }
    const size_t bps = bits_per_sample / 8;
    const size_t frame_bytes = bps * channels;
    const size_t frames = data_size / frame_bytes;
    if (frames == 0) {
        out_err = "WAV contains no audio frames: " + path;
        return false;
    }

    out_pcm.resize(frames);
    const uint8_t * base = bytes.data() + data_offset;
    for (size_t i = 0; i < frames; ++i) {
        const uint8_t * fptr = base + i * frame_bytes;
        double sum = 0.0;
        for (uint16_t ch = 0; ch < channels; ++ch) {
            const uint8_t * sp = fptr + ch * bps;
            double v = 0.0;
            if (format == 1) {
                switch (bits_per_sample) {
                    case 8:  v = (static_cast<int>(sp[0]) - 128) / 128.0; break;
                    case 16: v = read_i16_le(sp) / 32768.0; break;
                    case 24: {
                        int32_t s = static_cast<int32_t>(sp[0]) |
                                    (static_cast<int32_t>(sp[1]) << 8) |
                                    (static_cast<int32_t>(static_cast<int8_t>(sp[2])) << 16);
                        v = s / 8388608.0;
                        break;
                    }
                    case 32: v = read_i32_le(sp) / 2147483648.0; break;
                    default:
                        out_err = "Unsupported PCM bit depth: " + std::to_string(bits_per_sample);
                        return false;
                }
            } else {
                if (bits_per_sample != 32) {
                    out_err = "Unsupported float bit depth: " + std::to_string(bits_per_sample);
                    return false;
                }
                v = read_f32_le(sp);
            }
            sum += v;
        }
        out_pcm[i] = static_cast<float>(std::clamp(sum / static_cast<double>(channels), -1.0, 1.0));
    }
    out_sample_rate = static_cast<int>(sample_rate);
    return true;
}

// Simple linear resampler fallback when reference WAV sample rate is neither 16000 nor 44100 Hz.
std::vector<float> resample_linear(const std::vector<float> & in, int src_rate, int dst_rate) {
    if (src_rate == dst_rate || in.empty() || src_rate <= 0 || dst_rate <= 0) return in;
    const double ratio = static_cast<double>(src_rate) / static_cast<double>(dst_rate);
    const size_t out_n = std::max<size_t>(1, static_cast<size_t>(std::llround(in.size() / ratio)));
    std::vector<float> out(out_n);
    for (size_t i = 0; i < out_n; ++i) {
        const double pos = i * ratio;
        const size_t idx = std::min(in.size() - 1, static_cast<size_t>(pos));
        const size_t next = std::min(in.size() - 1, idx + 1);
        const float frac = static_cast<float>(pos - static_cast<double>(idx));
        out[i] = in[idx] * (1.0f - frac) + in[next] * frac;
    }
    return out;
}

// ---------- Atomic binary speaker embedding I/O ----------

bool write_embedding_atomic(const std::string & out_path, const std::vector<float> & emb, std::string & err) {
    if (emb.empty()) {
        err = "Empty speaker embedding vector";
        return false;
    }
    for (float v : emb) {
        if (!std::isfinite(v)) {
            err = "Speaker embedding contains non-finite values";
            return false;
        }
    }
    const std::string tmp_path = out_path + ".tmp";
    const int fd = ::open(tmp_path.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if (fd < 0) {
        err = "Cannot create temp embedding file: " + tmp_path;
        return false;
    }
    const auto * data = reinterpret_cast<const uint8_t *>(emb.data());
    size_t remaining = emb.size() * sizeof(float);
    size_t written_total = 0;
    while (remaining > 0) {
        const ssize_t w = ::write(fd, data + written_total, remaining);
        if (w <= 0) {
            ::close(fd);
            ::unlink(tmp_path.c_str());
            err = "Failed writing speaker embedding bytes to: " + tmp_path;
            return false;
        }
        written_total += static_cast<size_t>(w);
        remaining -= static_cast<size_t>(w);
    }
    const bool synced = (::fsync(fd) == 0);
    const bool closed = (::close(fd) == 0);
    if (!synced || !closed) {
        ::unlink(tmp_path.c_str());
        err = "Failed to flush/close temp embedding file: " + tmp_path;
        return false;
    }
    if (::rename(tmp_path.c_str(), out_path.c_str()) != 0) {
        ::unlink(tmp_path.c_str());
        err = "Failed to atomically rename embedding file to: " + out_path;
        return false;
    }
    return true;
}

bool load_embedding_file(const std::string & path,
                         uint32_t expected_dim,
                         std::vector<float> & out_emb,
                         std::string & err) {
    out_emb.clear();
    std::ifstream in(path, std::ios::binary | std::ios::ate);
    if (!in) {
        err = "Cannot open speaker embedding file: " + path;
        return false;
    }
    const std::streamsize sz = in.tellg();
    const std::streamsize expected_bytes = static_cast<std::streamsize>(expected_dim) * static_cast<std::streamsize>(sizeof(float));
    if (sz != expected_bytes) {
        err = "Invalid speaker embedding size: got " + std::to_string(sz) +
              " bytes, expected " + std::to_string(expected_bytes);
        return false;
    }
    in.seekg(0, std::ios::beg);
    out_emb.resize(expected_dim);
    if (!in.read(reinterpret_cast<char *>(out_emb.data()), expected_bytes)) {
        err = "Failed reading speaker embedding file: " + path;
        out_emb.clear();
        return false;
    }
    for (float v : out_emb) {
        if (!std::isfinite(v)) {
            err = "Speaker embedding contains non-finite value";
            out_emb.clear();
            return false;
        }
    }
    return true;
}

// ---------- Condition buckets & PCM helpers ----------

std::vector<int32_t> build_notification_condition_buckets(const zonos3_model & model, float speed_scale) {
    const auto & hp = model.hp;
    if (hp.n_cond == 0) return {};
    std::vector<int32_t> buckets(hp.cond_bucket_counts.begin(), hp.cond_bucket_counts.end());

    const auto set_bucket_value = [&](const char * name, double value) {
        const int idx = zonos3_condition_index(model, name);
        if (idx < 0 || idx >= static_cast<int>(hp.n_cond)) return;
        if (idx >= static_cast<int>(hp.cond_edges.size()) || hp.cond_edges[idx].empty()) return;
        const int b = zonos3_condition_bucket(model, idx, value);
        if (b >= 0 && b <= static_cast<int>(hp.cond_bucket_counts[idx])) {
            buckets[idx] = b;
        }
    };

    // Crisp notification defaults: clear loudness (-16 LUFS) and full 44.1 kHz bandwidth (22.05 kHz).
    set_bucket_value("loudness", -16.0);
    set_bucket_value("fmax", 22050.0);

    // Speaking rate: derive baseline from the checkpoint's own edge distribution so it stays valid
    // across model checkpoints and multilingual scripts, then scale by user's speed_scale.
    const int rate_idx = zonos3_condition_index(model, "speaking_rate");
    if (rate_idx >= 0 && rate_idx < static_cast<int>(hp.cond_edges.size()) && !hp.cond_edges[rate_idx].empty()) {
        const auto & edges = hp.cond_edges[rate_idx];
        const double median_edge = static_cast<double>(edges[edges.size() / 2]);
        const double safe_speed = std::clamp(static_cast<double>(speed_scale), 0.6, 1.8);
        if (std::isfinite(median_edge) && median_edge > 0.0) {
            set_bucket_value("speaking_rate", median_edge * safe_speed);
        }
    }
    return buckets;
}

void apply_fade_out(std::vector<float> & pcm, double fade_ms, int sample_rate) {
    if (fade_ms <= 0.0 || pcm.empty() || sample_rate <= 0) return;
    const size_t n = std::min(pcm.size(), static_cast<size_t>(fade_ms * 0.001 * sample_rate));
    if (n == 0) return;
    for (size_t i = 0; i < n; ++i) {
        const float t = static_cast<float>(i) / static_cast<float>(n);
        pcm[pcm.size() - n + i] *= 0.5f * (1.0f + std::cos(static_cast<float>(M_PI) * t));
    }
}

void finish_and_convert_pcm16(std::vector<float> & pcm,
                              int64_t & skip_samples,
                              float gain,
                              bool is_final_chunk,
                              int sample_rate,
                              std::vector<int16_t> & out_i16) {
    out_i16.clear();
    if (skip_samples > 0) {
        const size_t drop = std::min(pcm.size(), static_cast<size_t>(skip_samples));
        pcm.erase(pcm.begin(), pcm.begin() + static_cast<std::ptrdiff_t>(drop));
        skip_samples -= static_cast<int64_t>(drop);
    }
    if (pcm.empty()) return;

    if (gain != 1.0f) {
        for (float & v : pcm) v *= gain;
    }
    zonos3_soft_limit(pcm.data(), pcm.size());
    if (is_final_chunk) {
        apply_fade_out(pcm, TAIL_FADE_OUT_MS, sample_rate);
    }

    out_i16.resize(pcm.size());
    for (size_t i = 0; i < pcm.size(); ++i) {
        float v = pcm[i];
        if (std::isnan(v)) v = 0.0f;
        v = std::clamp(v, -1.0f, 1.0f);
        // Matches upstream wav.cpp (nearbyint half-to-even quantization).
        out_i16[i] = static_cast<int16_t>(std::nearbyint(v * 32767.0f));
    }
}

// Reusable JNI short[] emitter helper to avoid per-chunk heap churn.
struct JniPcmEmitter {
    JNIEnv * env = nullptr;
    jobject callback = nullptr;
    jmethodID on_chunk = nullptr;
    jshortArray reusable_buf = nullptr;
    jsize buf_cap = 0;

    ~JniPcmEmitter() {
        if (env && reusable_buf) {
            env->DeleteLocalRef(reusable_buf);
            reusable_buf = nullptr;
        }
    }

    bool emit(const std::vector<int16_t> & samples) {
        if (samples.empty()) return true;
        if (!env || !callback || !on_chunk) return false;

        const jsize count = static_cast<jsize>(samples.size());
        if (!reusable_buf || buf_cap < count) {
            if (reusable_buf) {
                env->DeleteLocalRef(reusable_buf);
                reusable_buf = nullptr;
                buf_cap = 0;
            }
            const jsize alloc_cap = std::max(count, static_cast<jsize>(16384));
            reusable_buf = env->NewShortArray(alloc_cap);
            if (!reusable_buf) {
                if (env->ExceptionCheck()) env->ExceptionClear();
                set_last_error("Out of memory allocating JNI PCM buffer");
                return false;
            }
            buf_cap = alloc_cap;
        }

        env->SetShortArrayRegion(reusable_buf, 0, count, reinterpret_cast<const jshort *>(samples.data()));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            set_last_error("JNI exception copying PCM chunk");
            return false;
        }

        const jboolean keep_going = env->CallBooleanMethod(callback, on_chunk, reusable_buf, count);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            set_last_error("Exception thrown inside SynthesisCallback.onPcmChunk");
            return false;
        }
        return keep_going == JNI_TRUE;
    }
};

// RAII guards for upstream structs.
struct SpkModelGuard {
    spk_model m{};
    ~SpkModelGuard() { spk_free(m); }
};

struct BatchCtxGuard {
    zonos3_batch_ctx bc{};
    ~BatchCtxGuard() { zonos3_batch_free(bc); }
};

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_lexora_app_voice_zonos_ZonosNativeBridge_nativeExtractSpeakerEmbedding(
        JNIEnv * env,
        jobject /*thiz*/,
        jstring j_wav_path,
        jstring j_spk_encoder_path,
        jstring j_out_emb_path) {
    clear_last_error();

    const std::string wav_path = jstring_to_utf8(env, j_wav_path);
    const std::string spk_path = jstring_to_utf8(env, j_spk_encoder_path);
    const std::string out_path = jstring_to_utf8(env, j_out_emb_path);

    if (wav_path.empty() || spk_path.empty() || out_path.empty()) {
        set_last_error("extractSpeakerEmbedding: path argument is empty");
        return JNI_FALSE;
    }
    if (!file_readable(wav_path)) {
        set_last_error("extractSpeakerEmbedding: WAV file not readable: " + wav_path);
        return JNI_FALSE;
    }
    if (!file_readable(spk_path)) {
        set_last_error("extractSpeakerEmbedding: speaker encoder GGUF not readable: " + spk_path);
        return JNI_FALSE;
    }

    std::vector<float> audio;
    int sample_rate = 0;
    std::string wav_err;
    if (!read_wav_mono_f32(wav_path, audio, sample_rate, wav_err)) {
        set_last_error("extractSpeakerEmbedding: " + wav_err);
        return JNI_FALSE;
    }
    if (sample_rate != 16000 && sample_rate != 44100) {
        LOGI("Resampling reference WAV from %d Hz to 16000 Hz for speaker encoder", sample_rate);
        audio = resample_linear(audio, sample_rate, 16000);
        sample_rate = 16000;
    }

    // Clamp thread count for spk-encoder so mobile extraction finishes quickly without overheating.
    const int spk_threads = clamp_threads(0);
    setenv("SPK_THREADS", std::to_string(spk_threads).c_str(), 1);

    std::vector<float> embedding;
    bool ok = false;
    {
        // Scoped guard guarantees spk-encoder.gguf (~45 MB) is IMMEDIATELY freed upon exit.
        SpkModelGuard guard;
        if (!spk_load(guard.m, spk_path.c_str(), /*use_gpu=*/false)) {
            set_last_error("extractSpeakerEmbedding: spk_load failed for " + spk_path);
            return JNI_FALSE;
        }
        if (guard.m.backend_cpu) {
            ggml_backend_cpu_set_n_threads(guard.m.backend_cpu, spk_threads);
        }
        ok = spk_embed(guard.m, audio.data(), static_cast<int64_t>(audio.size()), sample_rate, embedding);
        if (!ok) {
            set_last_error("extractSpeakerEmbedding: spk_embed inference failed");
            return JNI_FALSE;
        }
    } // spk_free() has already executed here — RAM reclaimed immediately.

    if (static_cast<int>(embedding.size()) != EXPECTED_SPEAKER_DIM) {
        set_last_error("extractSpeakerEmbedding: unexpected embedding dimension " + std::to_string(embedding.size()));
        return JNI_FALSE;
    }

    std::string write_err;
    if (!write_embedding_atomic(out_path, embedding, write_err)) {
        set_last_error("extractSpeakerEmbedding: " + write_err);
        return JNI_FALSE;
    }

    LOGI("Extracted %zu-d speaker embedding from %zu samples (%d Hz) -> %s",
         embedding.size(), audio.size(), sample_rate, out_path.c_str());
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_lexora_app_voice_zonos_ZonosNativeBridge_nativeInitEngine(
        JNIEnv * env,
        jobject /*thiz*/,
        jstring j_backbone_path,
        jstring j_zac_path,
        jint j_num_threads) {
    clear_last_error();

    const std::string backbone_path = jstring_to_utf8(env, j_backbone_path);
    const std::string zac_path = jstring_to_utf8(env, j_zac_path);
    const int threads = clamp_threads(static_cast<int>(j_num_threads));

    if (!file_readable(backbone_path)) {
        set_last_error("initEngine: backbone GGUF not readable: " + backbone_path);
        return JNI_FALSE;
    }
    if (!file_readable(zac_path)) {
        set_last_error("initEngine: ZAC decoder GGUF not readable: " + zac_path);
        return JNI_FALSE;
    }

    g_cancel_requested.store(true);
    std::lock_guard<std::mutex> lk(g_engine_mutex);
    release_engine_locked();

    setenv("ZAC_THREADS", std::to_string(threads).c_str(), 1);

    LOGI("Loading ZONOS3-Mini backbone (%s) and ZAC decoder (%s) with %d CPU threads...",
         backbone_path.c_str(), zac_path.c_str(), threads);

    if (!zonos3_model_load(g_backbone, backbone_path.c_str(), /*use_gpu=*/false)) {
        release_engine_locked();
        set_last_error("initEngine: zonos3_model_load failed");
        return JNI_FALSE;
    }
    if (g_backbone.backend && !g_backbone.is_gpu) {
        ggml_backend_cpu_set_n_threads(g_backbone.backend, threads);
    }

    if (!zac_load(g_zac, zac_path.c_str(), /*use_gpu=*/false)) {
        release_engine_locked();
        set_last_error("initEngine: zac_load failed");
        return JNI_FALSE;
    }
    if (g_zac.backend && !g_zac.is_gpu) {
        ggml_backend_cpu_set_n_threads(g_zac.backend, threads);
    }

    if (static_cast<int>(g_backbone.hp.n_codebooks) != g_zac.n_codebooks || g_zac.sample_rate <= 0) {
        const std::string err = "initEngine: incompatible backbone/ZAC codec config (cb=" +
                                std::to_string(g_backbone.hp.n_codebooks) + "/" +
                                std::to_string(g_zac.n_codebooks) + ", sr=" +
                                std::to_string(g_zac.sample_rate) + ")";
        release_engine_locked();
        set_last_error(err);
        return JNI_FALSE;
    }

    g_num_threads = threads;
    g_cancel_requested.store(false);
    g_engine_ready.store(true);

    LOGI("ZONOS3-Mini engine ready (layers=%u, n_embd=%u, codebooks=%d, sr=%d Hz, threads=%d)",
         g_backbone.hp.n_layer, g_backbone.hp.n_embd, g_zac.n_codebooks, g_zac.sample_rate, g_num_threads);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_lexora_app_voice_zonos_ZonosNativeBridge_nativeReleaseEngine(
        JNIEnv * /*env*/,
        jobject /*thiz*/) {
    g_cancel_requested.store(true);
    std::lock_guard<std::mutex> lk(g_engine_mutex);
    release_engine_locked();
    LOGI("ZONOS3-Mini engine released");
}

JNIEXPORT jboolean JNICALL
Java_com_lexora_app_voice_zonos_ZonosNativeBridge_nativeIsEngineReady(
        JNIEnv * /*env*/,
        jobject /*thiz*/) {
    return g_engine_ready.load() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_lexora_app_voice_zonos_ZonosNativeBridge_nativeRequestCancel(
        JNIEnv * /*env*/,
        jobject /*thiz*/) {
    g_cancel_requested.store(true);
}

JNIEXPORT jstring JNICALL
Java_com_lexora_app_voice_zonos_ZonosNativeBridge_nativeGetLastError(
        JNIEnv * env,
        jobject /*thiz*/) {
    const std::string err = get_last_error();
    return env->NewStringUTF(err.c_str());
}

JNIEXPORT jboolean JNICALL
Java_com_lexora_app_voice_zonos_ZonosNativeBridge_nativeSynthesizeStreaming(
        JNIEnv * env,
        jobject /*thiz*/,
        jstring j_normalized_text,
        jstring j_speaker_emb_path,
        jfloat j_speed_scale,
        jobject j_callback) {
    clear_last_error();

    const std::string text = jstring_to_utf8(env, j_normalized_text);
    const std::string emb_path = jstring_to_utf8(env, j_speaker_emb_path);
    const float speed_scale = std::isfinite(j_speed_scale) ? std::clamp(static_cast<float>(j_speed_scale), 0.6f, 1.8f) : 1.0f;

    if (text.empty()) {
        set_last_error("synthesizeStreaming: input text is empty");
        return JNI_FALSE;
    }
    if (!j_callback) {
        set_last_error("synthesizeStreaming: SynthesisCallback is null");
        return JNI_FALSE;
    }

    jclass cb_cls = env->GetObjectClass(j_callback);
    if (!cb_cls) {
        set_last_error("synthesizeStreaming: failed to resolve callback class");
        return JNI_FALSE;
    }
    jmethodID on_chunk_mid = env->GetMethodID(cb_cls, "onPcmChunk", "([SI)Z");
    env->DeleteLocalRef(cb_cls);
    if (!on_chunk_mid) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        set_last_error("synthesizeStreaming: missing onPcmChunk(short[], int): boolean method");
        return JNI_FALSE;
    }

    std::lock_guard<std::mutex> lk(g_engine_mutex);
    if (!g_engine_ready.load()) {
        set_last_error("synthesizeStreaming: engine is not initialized");
        return JNI_FALSE;
    }

    g_cancel_requested.store(false);

    // Load optional 192-d speaker embedding.
    std::vector<float> speaker_emb;
    if (!emb_path.empty()) {
        std::string emb_err;
        if (!load_embedding_file(emb_path, g_backbone.hp.speaker_dim, speaker_emb, emb_err)) {
            set_last_error("synthesizeStreaming: " + emb_err);
            return JNI_FALSE;
        }
    }

    // Build prompt with embedded SuperBPE-8192 tokenizer + notification conditioning controls.
    const auto & gen_cfg = zonos3_generation();
    zonos3_prompt_options opt;
    opt.speaker_embedding = speaker_emb.empty() ? nullptr : speaker_emb.data();
    opt.condition_buckets = build_notification_condition_buckets(g_backbone, speed_scale);
    opt.silence_prefill_frames = std::clamp(gen_cfg.silence_prefill_default_frames, 0, gen_cfg.silence_prefill_max_frames);

    zonos3_prompt prompt;
    std::string prompt_err;
    if (!zonos3_build_prompt(g_backbone, text, opt, prompt, &prompt_err)) {
        set_last_error("synthesizeStreaming: prompt build failed: " + prompt_err);
        return JNI_FALSE;
    }

    const int n0 = prompt.n_rows;
    const int n_ctx = static_cast<int>(g_backbone.hp.n_ctx_train);
    const int avail_frames = n_ctx - n0 - 8;
    if (avail_frames <= static_cast<int>(g_backbone.hp.n_codebooks)) {
        set_last_error("synthesizeStreaming: prompt exceeds model context window");
        return JNI_FALSE;
    }
    const int max_frames = std::min({avail_frames, gen_cfg.max_frames, static_cast<int>(ZONOS3_FRAME_RATE) * MAX_UTTERANCE_SECONDS});

    // Allocate single-slot KV/GDN cache strictly sized for this chunk.
    BatchCtxGuard bc_guard;
    if (!zonos3_batch_init(bc_guard.bc, g_backbone, /*n_slots=*/1, n0 + max_frames + 8)) {
        set_last_error("synthesizeStreaming: zonos3_batch_init failed");
        return JNI_FALSE;
    }

    const int ncb = static_cast<int>(g_backbone.hp.n_codebooks);
    const int av = static_cast<int>(g_backbone.hp.audio_vocab);
    std::vector<float> prompt_ids_f(prompt.ids.begin(), prompt.ids.end());
    std::vector<float> logits(static_cast<size_t>(av) * static_cast<size_t>(ncb));

    if (!zonos3_batch_slot_prefill(bc_guard.bc, /*slot=*/0, prompt_ids_f.data(), n0, prompt.cond, logits.data())) {
        set_last_error("synthesizeStreaming: prompt prefill failed");
        return JNI_FALSE;
    }
    if (g_cancel_requested.load()) {
        return JNI_FALSE;
    }

    zonos3_sampling sp;
    // Use upstream registry sampling defaults (tuned for natural prosody in ZONOS3-Mini).
    zonos3_sampler sampler(sp, g_backbone.hp);

    zonos3_slot slot;
    slot.index = 0;
    slot.active = true;
    slot.n_past = n0;
    slot.prefill = prompt.prefill_frames;

    std::vector<int32_t> all_codes = zonos3_prefill_codes(g_backbone, prompt);
    all_codes.reserve(static_cast<size_t>(prompt.prefill_frames + max_frames) * static_cast<size_t>(ncb));

    int64_t skip_samples = static_cast<int64_t>(prompt.prefill_frames) * static_cast<int64_t>(zac_samples_per_frame(g_zac));
    const float out_gain = zac_output_gain(g_zac, -1.0);
    const int sample_rate = g_zac.sample_rate;

    JniPcmEmitter emitter;
    emitter.env = env;
    emitter.callback = j_callback;
    emitter.on_chunk = on_chunk_mid;

    std::vector<float> pcm_f32;
    std::vector<int16_t> pcm_i16;
    std::vector<zonos3_slot *> active_slots{&slot};

    bool cancelled = false;
    bool ok = true;

    {
        // zac_stream MUST be destroyed before zac_free() can run.
        zac_stream dst;

        while (!slot.done) {
            if (g_cancel_requested.load()) {
                cancelled = true;
                break;
            }

            zonos3_slot_sample(g_backbone, slot, sampler, logits.data(), all_codes, max_frames, {});

            // Decode newly completed causal frames from the delayed (sheared) matrix.
            const int H = static_cast<int>(all_codes.size() / static_cast<size_t>(ncb));
            int complete = H - (ncb - 1);
            if (slot.eos_frame >= 0) {
                complete = std::min(complete, slot.eos_frame);
            }
            const int chunk_target = (dst.n_done == 0) ? FIRST_STREAM_CHUNK_FRAMES : STREAM_CHUNK_FRAMES;
            if (complete > dst.n_done && (complete - dst.n_done >= chunk_target || slot.done)) {
                pcm_f32.clear();
                if (!zac_stream_decode(g_zac, dst, all_codes.data(), H, complete, pcm_f32)) {
                    set_last_error("synthesizeStreaming: zac_stream_decode failed");
                    ok = false;
                    break;
                }
                finish_and_convert_pcm16(pcm_f32, skip_samples, out_gain, /*is_final_chunk=*/false, sample_rate, pcm_i16);
                if (!pcm_i16.empty() && !emitter.emit(pcm_i16)) {
                    cancelled = true;
                    break;
                }
            }

            if (slot.done) break;
            if (g_cancel_requested.load()) {
                cancelled = true;
                break;
            }

            if (!zonos3_batch_step(bc_guard.bc, active_slots)) {
                set_last_error("synthesizeStreaming: zonos3_batch_step failed");
                ok = false;
                break;
            }
            std::memcpy(logits.data(), zonos3_batch_slot_logits(bc_guard.bc, 0), logits.size() * sizeof(float));
        }

        // Flush any remaining complete frames and iSTFT/FIR/resampler tail.
        if (ok && !cancelled && !g_cancel_requested.load()) {
            const int H = static_cast<int>(all_codes.size() / static_cast<size_t>(ncb));
            const int E = std::min(slot.eos_frame >= 0 ? slot.eos_frame : H, H - ncb + 1);
            pcm_f32.clear();
            if (E > dst.n_done) {
                if (!zac_stream_decode(g_zac, dst, all_codes.data(), H, E, pcm_f32)) {
                    set_last_error("synthesizeStreaming: final zac_stream_decode failed");
                    ok = false;
                }
            }
            if (ok && dst.n_done > 0) {
                if (!zac_stream_flush(g_zac, dst, pcm_f32)) {
                    set_last_error("synthesizeStreaming: zac_stream_flush failed");
                    ok = false;
                }
            }
            if (ok && !pcm_f32.empty()) {
                finish_and_convert_pcm16(pcm_f32, skip_samples, out_gain, /*is_final_chunk=*/true, sample_rate, pcm_i16);
                if (!pcm_i16.empty() && !emitter.emit(pcm_i16)) {
                    cancelled = true;
                }
            }
        }
    }

    if (cancelled || g_cancel_requested.load()) {
        return JNI_FALSE;
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
