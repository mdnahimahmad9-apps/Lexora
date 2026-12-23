// Neural text embedding on top of the ONNX Runtime that the Sherpa-ONNX AAR
// already ships (libonnxruntime.so, ORT 1.28.2).
//
// Why dlopen: the app must contain exactly ONE copy of libonnxruntime.so, and
// Sherpa already provides it. Loading it by name reuses that copy, so there is
// no duplicate-library clash, no second runtime in memory, and the build does
// not need to link any extra native library.

#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>

#include <cmath>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "onnxruntime_c_api.h"

#define LOG_TAG "LexoraOrt"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

const OrtApi* g_api = nullptr;
OrtEnv* g_env = nullptr;
std::once_flag g_once;
bool g_loaded = false;

struct Session {
    OrtSession* session = nullptr;
    OrtMemoryInfo* memInfo = nullptr;
    std::string inIds;
    std::string inMask;
    std::string inTypes;
    std::string outName;
    int hidden = 0;
};

bool loadApi() {
    std::call_once(g_once, [] {
        void* handle = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_LOCAL);
        if (handle == nullptr) {
            LOGE("dlopen(libonnxruntime.so) failed: %s", dlerror());
            return;
        }
        using GetApiBaseFn = const OrtApiBase*(*)();
        auto getBase = reinterpret_cast<GetApiBaseFn>(dlsym(handle, "OrtGetApiBase"));
        if (getBase == nullptr) {
            LOGE("dlsym(OrtGetApiBase) failed: %s", dlerror());
            return;
        }
        const OrtApiBase* base = getBase();
        if (base == nullptr) {
            LOGE("OrtGetApiBase returned null");
            return;
        }
        g_api = base->GetApi(ORT_API_VERSION);
        if (g_api == nullptr) {
            LOGE("ORT API version %d not supported by bundled runtime (it has %s)",
                 ORT_API_VERSION, base->GetVersionString());
            return;
        }
        OrtStatus* st = g_api->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "lexora_embed", &g_env);
        if (st != nullptr) {
            LOGE("CreateEnv: %s", g_api->GetErrorMessage(st));
            g_api->ReleaseStatus(st);
            g_api = nullptr;
            return;
        }
        g_loaded = true;
        LOGI("ONNX Runtime %s ready", base->GetVersionString());
    });
    return g_loaded;
}

std::string jstr(JNIEnv* env, jstring s) {
    if (s == nullptr) return {};
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string out = c == nullptr ? std::string() : std::string(c);
    if (c != nullptr) env->ReleaseStringUTFChars(s, c);
    return out;
}

OrtAllocator* allocator() {
    OrtAllocator* a = nullptr;
    g_api->GetAllocatorWithDefaultOptions(&a);
    return a;
}

std::vector<std::string> inputNames(OrtSession* session) {
    std::vector<std::string> names;
    size_t count = 0;
    if (g_api->SessionGetInputCount(session, &count) != nullptr) return names;
    OrtAllocator* alloc = allocator();
    for (size_t i = 0; i < count; ++i) {
        char* name = nullptr;
        OrtStatus* st = g_api->SessionGetInputName(session, i, alloc, &name);
        if (st != nullptr) {
            g_api->ReleaseStatus(st);
            continue;
        }
        names.emplace_back(name == nullptr ? "" : name);
        if (name != nullptr) alloc->Free(alloc, name);
    }
    return names;
}

std::string firstOutputName(OrtSession* session) {
    OrtAllocator* alloc = allocator();
    char* name = nullptr;
    OrtStatus* st = g_api->SessionGetOutputName(session, 0, alloc, &name);
    if (st != nullptr) {
        g_api->ReleaseStatus(st);
        return {};
    }
    std::string out = name == nullptr ? std::string() : std::string(name);
    if (name != nullptr) alloc->Free(alloc, name);
    return out;
}

void releaseSession(Session* s) {
    if (s == nullptr) return;
    if (s->session != nullptr) g_api->ReleaseSession(s->session);
    if (s->memInfo != nullptr) g_api->ReleaseMemoryInfo(s->memInfo);
    delete s;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_lexora_app_books_OrtBridge_nativeCreateSession(JNIEnv* env, jclass, jstring modelPath, jint threads) {
    if (!loadApi()) return 0L;
    const std::string path = jstr(env, modelPath);
    if (path.empty()) return 0L;

    OrtSessionOptions* options = nullptr;
    OrtStatus* st = g_api->CreateSessionOptions(&options);
    if (st != nullptr) {
        LOGE("CreateSessionOptions: %s", g_api->GetErrorMessage(st));
        g_api->ReleaseStatus(st);
        return 0L;
    }
    g_api->SetIntraOpNumThreads(options, threads < 1 ? 1 : threads);
    g_api->SetSessionGraphOptimizationLevel(options, ORT_ENABLE_ALL);

    OrtSession* session = nullptr;
    st = g_api->CreateSession(g_env, path.c_str(), options, &session);
    g_api->ReleaseSessionOptions(options);
    if (st != nullptr) {
        LOGE("CreateSession(%s): %s", path.c_str(), g_api->GetErrorMessage(st));
        g_api->ReleaseStatus(st);
        return 0L;
    }

    auto* s = new Session();
    s->session = session;
    st = g_api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &s->memInfo);
    if (st != nullptr) {
        LOGE("CreateCpuMemoryInfo: %s", g_api->GetErrorMessage(st));
        g_api->ReleaseStatus(st);
        releaseSession(s);
        return 0L;
    }

    for (const auto& name : inputNames(session)) {
        if (name == "input_ids") s->inIds = name;
        else if (name == "attention_mask") s->inMask = name;
        else if (name == "token_type_ids") s->inTypes = name;
    }
    s->outName = firstOutputName(session);
    if (s->inIds.empty() || s->inMask.empty() || s->outName.empty()) {
        LOGE("model is missing input_ids / attention_mask / output");
        releaseSession(s);
        return 0L;
    }
    LOGI("session ready: ids=%s mask=%s types=%s out=%s",
         s->inIds.c_str(), s->inMask.c_str(),
         s->inTypes.empty() ? "-" : s->inTypes.c_str(), s->outName.c_str());
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT jint JNICALL
Java_com_lexora_app_books_OrtBridge_nativeHiddenSize(JNIEnv*, jclass, jlong handle) {
    auto* s = reinterpret_cast<Session*>(handle);
    if (s == nullptr) return 0;
    return s->hidden;
}

JNIEXPORT jfloatArray JNICALL
Java_com_lexora_app_books_OrtBridge_nativeEmbed(JNIEnv* env, jclass, jlong handle,
                                                jlongArray ids, jlongArray mask, jlongArray types) {
    auto* s = reinterpret_cast<Session*>(handle);
    if (s == nullptr || !g_loaded) return nullptr;
    const jsize len = env->GetArrayLength(ids);
    if (len <= 0) return nullptr;

    auto* idBuf = env->GetLongArrayElements(ids, nullptr);
    auto* maskBuf = env->GetLongArrayElements(mask, nullptr);
    auto* typeBuf = env->GetLongArrayElements(types, nullptr);
    if (idBuf == nullptr || maskBuf == nullptr || typeBuf == nullptr) {
        if (idBuf) env->ReleaseLongArrayElements(ids, idBuf, JNI_ABORT);
        if (maskBuf) env->ReleaseLongArrayElements(mask, maskBuf, JNI_ABORT);
        if (typeBuf) env->ReleaseLongArrayElements(types, typeBuf, JNI_ABORT);
        return nullptr;
    }

    const int64_t dims[2] = {1, static_cast<int64_t>(len)};
    const size_t bytes = sizeof(int64_t) * static_cast<size_t>(len);

    const char* inNames[3];
    OrtValue* inValues[3];
    int inCount = 0;
    auto addInput = [&](const std::string& name, int64_t* data) -> bool {
        if (name.empty()) return true;
        OrtValue* value = nullptr;
        OrtStatus* st = g_api->CreateTensorWithDataAsOrtValue(
                s->memInfo, data, bytes, dims, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &value);
        if (st != nullptr) {
            LOGE("CreateTensor: %s", g_api->GetErrorMessage(st));
            g_api->ReleaseStatus(st);
            return false;
        }
        inNames[inCount] = name.c_str();
        inValues[inCount] = value;
        ++inCount;
        return true;
    };

    bool ok = addInput(s->inIds, idBuf) && addInput(s->inMask, maskBuf);
    if (ok && !s->inTypes.empty()) ok = addInput(s->inTypes, typeBuf);

    jfloatArray result = nullptr;
    if (ok) {
        const char* outNames[1] = {s->outName.c_str()};
        OrtValue* output = nullptr;
        OrtStatus* st = g_api->Run(s->session, nullptr, inNames, inValues, inCount,
                                   outNames, 1, &output);
        if (st != nullptr) {
            LOGE("Run: %s", g_api->GetErrorMessage(st));
            g_api->ReleaseStatus(st);
        } else {
            OrtTensorTypeAndShapeInfo* info = nullptr;
            if (g_api->GetTensorTypeAndShape(output, &info) == nullptr) {
                size_t rank = 0;
                g_api->GetDimensionsCount(info, &rank);
                int64_t shape[3] = {0, 0, 0};
                g_api->GetDimensions(info, shape, rank < 3 ? rank : 3);
                float* data = nullptr;
                g_api->GetTensorMutableData(output, reinterpret_cast<void**>(&data));
                if (data != nullptr) {
                    int hidden = 0;
                    int seq = 1;
                    if (rank == 3) {
                        seq = static_cast<int>(shape[1]);
                        hidden = static_cast<int>(shape[2]);
                    } else if (rank == 2) {
                        hidden = static_cast<int>(shape[1]);
                    }
                    if (hidden > 0) {
                        std::vector<float> pooled(static_cast<size_t>(hidden), 0.0f);
                        if (rank == 3) {
                            int used = 0;
                            for (int t = 0; t < seq; ++t) {
                                if (maskBuf[t] == 0) continue;
                                const float* row = data + static_cast<size_t>(t) * hidden;
                                for (int h = 0; h < hidden; ++h) pooled[h] += row[h];
                                ++used;
                            }
                            if (used == 0) used = 1;
                            for (int h = 0; h < hidden; ++h) pooled[h] /= static_cast<float>(used);
                        } else {
                            std::memcpy(pooled.data(), data, sizeof(float) * static_cast<size_t>(hidden));
                        }
                        double norm = 0.0;
                        for (float v : pooled) norm += static_cast<double>(v) * v;
                        norm = std::sqrt(norm);
                        if (norm > 1e-8) {
                            for (float& v : pooled) v = static_cast<float>(v / norm);
                        }
                        s->hidden = hidden;
                        result = env->NewFloatArray(hidden);
                        if (result != nullptr) {
                            env->SetFloatArrayRegion(result, 0, hidden, pooled.data());
                        }
                    }
                }
                g_api->ReleaseTensorTypeAndShapeInfo(info);
            }
            g_api->ReleaseValue(output);
        }
    }

    for (int i = 0; i < inCount; ++i) g_api->ReleaseValue(inValues[i]);
    env->ReleaseLongArrayElements(ids, idBuf, JNI_ABORT);
    env->ReleaseLongArrayElements(mask, maskBuf, JNI_ABORT);
    env->ReleaseLongArrayElements(types, typeBuf, JNI_ABORT);
    return result;
}

JNIEXPORT void JNICALL
Java_com_lexora_app_books_OrtBridge_nativeRelease(JNIEnv*, jclass, jlong handle) {
    auto* s = reinterpret_cast<Session*>(handle);
    if (s == nullptr || !g_loaded) return;
    releaseSession(s);
}

}  // extern "C"
