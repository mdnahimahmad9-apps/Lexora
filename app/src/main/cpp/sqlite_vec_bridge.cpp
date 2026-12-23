#include <jni.h>
#include <sqlite3.h>

#include <android/log.h>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "LexoraVec", __VA_ARGS__)

extern "C" int sqlite3_vec_init(sqlite3 *db, char **pzErrMsg, const sqlite3_api_routines *pApi);

namespace {
void ensureVecRegistered() {
    static bool done = false;
    if (done) return;
    sqlite3_auto_extension((void (*)(void))sqlite3_vec_init);
    done = true;
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_lexora_app_books_VecBridge_nativeOpen(JNIEnv* env, jclass, jstring path) {
    ensureVecRegistered();
    const char* p = env->GetStringUTFChars(path, nullptr);
    if (!p) return 0;
    sqlite3* db = nullptr;
    int rc = sqlite3_open(p, &db);
    env->ReleaseStringUTFChars(path, p);
    if (rc != SQLITE_OK || !db) {
        if (db) sqlite3_close(db);
        return 0;
    }
    // Performance pragmas.
    sqlite3_exec(db, "PRAGMA journal_mode=WAL;", nullptr, nullptr, nullptr);
    sqlite3_exec(db, "PRAGMA synchronous=OFF;", nullptr, nullptr, nullptr);
    return reinterpret_cast<jlong>(db);
}

extern "C" JNIEXPORT void JNICALL
Java_com_lexora_app_books_VecBridge_nativeClose(JNIEnv*, jclass, jlong dbPtr) {
    if (dbPtr) sqlite3_close(reinterpret_cast<sqlite3*>(dbPtr));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_lexora_app_books_VecBridge_nativeCreateTable(JNIEnv* env, jclass, jlong dbPtr, jint dim) {
    if (!dbPtr || dim <= 0) return JNI_FALSE;
    sqlite3* db = reinterpret_cast<sqlite3*>(dbPtr);
    char sql[128];
    std::snprintf(sql, sizeof(sql), "CREATE VIRTUAL TABLE IF NOT EXISTS vec_items USING vec0(embedding float[%d]);", dim);
    // Need cstdio include
    char errBuf[256] = {0};
    char* errMsg = nullptr;
    int rc = sqlite3_exec(db, sql, nullptr, nullptr, &errMsg);
    if (rc != SQLITE_OK) {
        if (errMsg) { LOGE("createTable: %s", errMsg); sqlite3_free(errMsg); }
        return JNI_FALSE;
    }
    // metadata table
    sqlite3_exec(db, "CREATE TABLE IF NOT EXISTS vec_meta(id INTEGER PRIMARY KEY, label TEXT);", nullptr, nullptr, nullptr);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_lexora_app_books_VecBridge_nativeInsert(JNIEnv* env, jclass, jlong dbPtr, jlong id, jfloatArray vec) {
    if (!dbPtr || !vec) return JNI_FALSE;
    sqlite3* db = reinterpret_cast<sqlite3*>(dbPtr);
    jsize n = env->GetArrayLength(vec);
    jfloat* v = env->GetFloatArrayElements(vec, nullptr);
    if (!v) return JNI_FALSE;

    // Build embedding blob as raw floats.
    std::vector<unsigned char> blob(n * sizeof(float));
    std::memcpy(blob.data(), v, n * sizeof(float));
    env->ReleaseFloatArrayElements(vec, v, JNI_ABORT);

    sqlite3_stmt* stmt = nullptr;
    const char* sql = "INSERT OR REPLACE INTO vec_items(rowid, embedding) VALUES (?, ?);";
    if (sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) != SQLITE_OK) return JNI_FALSE;
    sqlite3_bind_int64(stmt, 1, id);
    sqlite3_bind_blob(stmt, 2, blob.data(), static_cast<int>(blob.size()), SQLITE_TRANSIENT);
    int rc = sqlite3_step(stmt);
    sqlite3_finalize(stmt);
    if (rc != SQLITE_DONE) return JNI_FALSE;

    // meta
    sqlite3_stmt* m = nullptr;
    sqlite3_prepare_v2(db, "INSERT OR REPLACE INTO vec_meta(id, label) VALUES (?, ?);", -1, &m, nullptr);
    if (m) {
        sqlite3_bind_int64(m, 1, id);
        sqlite3_bind_null(m, 2);
        sqlite3_step(m);
        sqlite3_finalize(m);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_lexora_app_books_VecBridge_nativeSearch(JNIEnv* env, jclass, jlong dbPtr, jfloatArray q, jint limit) {
    if (!dbPtr || !q) return nullptr;
    sqlite3* db = reinterpret_cast<sqlite3*>(dbPtr);
    jsize n = env->GetArrayLength(q);
    jfloat* qv = env->GetFloatArrayElements(q, nullptr);
    if (!qv) return nullptr;
    std::vector<unsigned char> blob(n * sizeof(float));
    std::memcpy(blob.data(), qv, n * sizeof(float));
    env->ReleaseFloatArrayElements(q, qv, JNI_ABORT);

    const char* sql = "SELECT rowid, distance FROM vec_items WHERE embedding MATCH ? ORDER BY distance LIMIT ?;";
    sqlite3_stmt* stmt = nullptr;
    if (sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) != SQLITE_OK) return nullptr;

    sqlite3_bind_blob(stmt, 1, blob.data(), static_cast<int>(blob.size()), SQLITE_TRANSIENT);
    sqlite3_bind_int(stmt, 2, limit);

    std::vector<jlong> flat;
    while (sqlite3_step(stmt) == SQLITE_ROW) {
        flat.push_back(sqlite3_column_int64(stmt, 0));
        // distance as double bits stored as long for simplicity (scaled by 1e6)
        double d = sqlite3_column_double(stmt, 1);
        flat.push_back(static_cast<jlong>(d * 1e6));
    }
    sqlite3_finalize(stmt);

    jlongArray res = env->NewLongArray(static_cast<jsize>(flat.size()));
    if (res && !flat.empty()) {
        env->SetLongArrayRegion(res, 0, static_cast<jsize>(flat.size()), flat.data());
    }
    return res;
}