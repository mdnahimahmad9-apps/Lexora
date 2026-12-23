// Lexora native core (C++20, Android NDK) with Zstandard + mmap.
//
// The book index is a Zstd-compressed, chunked file:
//
//   "LXZ1" (4 bytes)
//   uint32 chunkCount                        (little-endian)
//   uint32 rawSize[chunkCount]               (uncompressed bytes per chunk)
//   uint32 frameOff[chunkCount + 1]          (file offsets; frame i = [i, i+1))
//   Zstd frames (one independent Zstandard frame per chunk)
//
// nativeBuildIndex() receives the chunk texts from Kotlin and writes the file
// with ZSTD_compress(). nativeSearch() mmaps the file (no copy into the JVM
// heap), and for each chunk it decompresses the single Zstd frame with
// ZSTD_decompress() into one reusable buffer, so a search reads only the
// pages it needs and keeps the RAM footprint tiny on a 6 GB phone.

#include <jni.h>
#include <zstd.h>

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <unordered_set>
#include <vector>

namespace {

constexpr uint32_t kRawChunk = 128u * 1024u;  // 128 KiB per Zstd frame
constexpr char kMagic[4] = {'L', 'X', 'Z', '1'};

inline uint32_t readLe32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) |
           (static_cast<uint32_t>(p[3]) << 24);
}

inline void writeLe32(uint8_t* p, uint32_t v) {
    p[0] = static_cast<uint8_t>(v & 0xFF);
    p[1] = static_cast<uint8_t>((v >> 8) & 0xFF);
    p[2] = static_cast<uint8_t>((v >> 16) & 0xFF);
    p[3] = static_cast<uint8_t>((v >> 24) & 0xFF);
}

inline uint8_t asciiLower(uint8_t c) {
    return (c >= 'A' && c <= 'Z') ? static_cast<uint8_t>(c + ('a' - 'A')) : c;
}

bool isSeparator(uint8_t c) {
    switch (c) {
        case ' ': case '\t': case '\n': case '\r':
        case ',': case '.': case ';': case ':': case '!': case '?':
        case '"': case '\'': case '(': case ')': case '[': case ']':
        case '{': case '}': case '-': case '_': case '/': case '\\':
        case '|': case '<': case '>': case '=': case '+': case '*':
        case '&': case '^': case '%': case '$': case '#': case '@': case '~': case '`':
            return true;
        default:
            return false;
    }
}

std::string lowerAscii(const std::string& s) {
    std::string out;
    out.reserve(s.size());
    for (unsigned char c : s) out.push_back(static_cast<char>(asciiLower(c)));
    return out;
}

// Splits a UTF-8 query into terms. Bytes >= 0x80 (Bangla / Arabic) are kept
// as part of the term, so non-Latin words match exactly on their UTF-8 bytes.
std::vector<std::string> splitTerms(const std::string& query) {
    std::vector<std::string> terms;
    std::string cur;
    for (unsigned char c : query) {
        if (c < 0x80 && isSeparator(c)) {
            if (!cur.empty()) {
                terms.push_back(cur);
                cur.clear();
            }
        } else {
            cur.push_back(static_cast<char>(c < 0x80 ? asciiLower(c) : c));
        }
    }
    if (!cur.empty()) terms.push_back(cur);

    std::vector<std::string> unique;
    std::unordered_set<std::string> seen;
    for (auto& t : terms) {
        bool latin = true;
        for (unsigned char c : t) {
            if (c >= 0x80) { latin = false; break; }
        }
        if (latin && t.size() < 2) continue;
        if (seen.insert(t).second) unique.push_back(t);
    }
    return unique;
}

size_t countOccurrences(const uint8_t* text, size_t len, const std::string& term) {
    if (term.empty() || len < term.size()) return 0;
    const size_t m = term.size();
    size_t count = 0;
    size_t pos = 0;
    while (pos + m <= len) {
        bool ok = true;
        for (size_t j = 0; j < m; ++j) {
            uint8_t tc = text[pos + j];
            if (tc < 0x80) tc = asciiLower(tc);
            if (tc != static_cast<uint8_t>(term[j])) { ok = false; break; }
        }
        if (ok) {
            ++count;
            pos += m;
        } else {
            ++pos;
        }
    }
    return count;
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_lexora_app_books_NativeCore_nativeZstdVersion(JNIEnv* env, jobject /* thiz */) {
    return env->NewStringUTF(ZSTD_versionString());
}

// Builds the Zstd-compressed chunk index from the chunk texts (in DB order).
extern "C" JNIEXPORT jboolean JNICALL
Java_com_lexora_app_books_NativeCore_nativeBuildIndex(
    JNIEnv* env,
    jobject /* thiz */,
    jstring outPath,
    jobjectArray texts) {

    if (outPath == nullptr || texts == nullptr) return JNI_FALSE;

    const jsize textCount = env->GetArrayLength(texts);
    std::vector<std::string> pieces;
    pieces.reserve(static_cast<size_t>(textCount));
    size_t total = 0;
    for (jsize i = 0; i < textCount; ++i) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(texts, i));
        if (item == nullptr) {
            pieces.emplace_back();
            continue;
        }
        const char* chars = env->GetStringUTFChars(item, nullptr);
        if (chars != nullptr) {
            pieces.emplace_back(chars);
            total += pieces.back().size();
            env->ReleaseStringUTFChars(item, chars);
        } else {
            pieces.emplace_back();
        }
        env->DeleteLocalRef(item);
    }

    std::string blob;
    blob.reserve(total);
    for (const auto& p : pieces) blob.append(p);
    pieces.clear();
    pieces.shrink_to_fit();

    const uint32_t chunkCount =
        static_cast<uint32_t>(std::max<size_t>(1, (blob.size() + kRawChunk - 1) / kRawChunk));

    std::vector<uint32_t> rawSize(chunkCount, 0);
    std::vector<uint32_t> frameOff(static_cast<size_t>(chunkCount) + 1, 0);
    const uint64_t headerSize =
        8ull + 4ull * chunkCount + 4ull * (static_cast<uint64_t>(chunkCount) + 1ull);
    std::vector<std::vector<uint8_t>> frames;
    frames.resize(chunkCount);

    uint64_t cursor = headerSize;
    for (uint32_t i = 0; i < chunkCount; ++i) {
        const size_t start = static_cast<size_t>(i) * kRawChunk;
        const size_t len = start < blob.size() ? std::min<size_t>(kRawChunk, blob.size() - start) : 0;
        rawSize[i] = static_cast<uint32_t>(len);
        frameOff[i] = static_cast<uint32_t>(cursor);
        frames[i].resize(ZSTD_compressBound(len));
        const size_t written = ZSTD_compress(
            frames[i].data(), frames[i].size(),
            blob.data() + start, len, 3);
        if (ZSTD_isError(written)) return JNI_FALSE;
        frames[i].resize(written);
        cursor += written;
    }
    frameOff[chunkCount] = static_cast<uint32_t>(cursor);

    const char* pathChars = env->GetStringUTFChars(outPath, nullptr);
    if (pathChars == nullptr) return JNI_FALSE;
    FILE* f = std::fopen(pathChars, "wb");
    env->ReleaseStringUTFChars(outPath, pathChars);
    if (f == nullptr) return JNI_FALSE;

    bool ok = true;
    std::vector<uint8_t> header(static_cast<size_t>(headerSize), 0);
    std::memcpy(header.data(), kMagic, 4);
    writeLe32(header.data() + 4, chunkCount);
    uint8_t* p = header.data() + 8;
    for (uint32_t i = 0; i < chunkCount; ++i, p += 4) writeLe32(p, rawSize[i]);
    for (uint32_t i = 0; i <= chunkCount; ++i, p += 4) writeLe32(p, frameOff[i]);

    ok = ok && std::fwrite(header.data(), 1, header.size(), f) == header.size();
    for (uint32_t i = 0; i < chunkCount && ok; ++i) {
        ok = std::fwrite(frames[i].data(), 1, frames[i].size(), f) == frames[i].size();
    }
    if (std::fclose(f) != 0) ok = false;
    return ok ? JNI_TRUE : JNI_FALSE;
}

// Zero-copy mmap + on-demand Zstd decompression search.
extern "C" JNIEXPORT jlongArray JNICALL
Java_com_lexora_app_books_NativeCore_nativeSearch(
    JNIEnv* env,
    jobject /* thiz */,
    jstring indexPath,
    jstring query,
    jint limit,
    jlongArray chunkOrder) {

    if (indexPath == nullptr || query == nullptr || chunkOrder == nullptr) return nullptr;
    const jsize limitClamped = std::clamp<jint>(limit, 1, 200);

    const char* pathChars = env->GetStringUTFChars(indexPath, nullptr);
    if (pathChars == nullptr) return nullptr;
    int fd = ::open(pathChars, O_RDONLY);
    env->ReleaseStringUTFChars(indexPath, pathChars);
    if (fd < 0) return nullptr;

    struct stat st{};
    if (::fstat(fd, &st) != 0 || st.st_size < 12) {
        ::close(fd);
        return nullptr;
    }
    const size_t fileSize = static_cast<size_t>(st.st_size);
    void* mapped = ::mmap(nullptr, fileSize, PROT_READ, MAP_PRIVATE, fd, 0);
    ::close(fd);
    if (mapped == MAP_FAILED) return nullptr;

    const uint8_t* base = static_cast<const uint8_t*>(mapped);
    jlongArray result = nullptr;

    do {
        if (std::memcmp(base, kMagic, 4) != 0) break;
        const uint32_t chunkCount = readLe32(base + 4);
        const uint64_t headerSize =
            8ull + 4ull * chunkCount + 4ull * (static_cast<uint64_t>(chunkCount) + 1ull);
        if (headerSize > fileSize) break;

        const uint8_t* rawSizeTable = base + 8;
        const uint8_t* frameOffTable = base + 8 + 4ull * chunkCount;

        const char* qChars = env->GetStringUTFChars(query, nullptr);
        if (qChars == nullptr) break;
        std::string queryStr(qChars);
        env->ReleaseStringUTFChars(query, qChars);

        std::vector<std::string> terms = splitTerms(queryStr);
        if (terms.empty()) break;

        std::string phrase = lowerAscii(queryStr);
        while (!phrase.empty() && phrase.front() == ' ') phrase.erase(phrase.begin());
        while (!phrase.empty() && phrase.back() == ' ') phrase.pop_back();

        const jsize orderLen = env->GetArrayLength(chunkOrder);
        std::vector<jlong> order(static_cast<size_t>(orderLen));
        if (orderLen > 0) {
            env->GetLongArrayRegion(chunkOrder, 0, orderLen, order.data());
        }

        struct Hit {
            jlong chunkId;
            jlong score;
        };
        std::vector<Hit> hits;
        hits.reserve(64);
        uint32_t maxRaw = 0;
        for (uint32_t c = 0; c < chunkCount; ++c) {
            maxRaw = std::max(maxRaw, readLe32(rawSizeTable + 4ull * c));
        }
        std::vector<uint8_t> raw(maxRaw);

        const uint32_t scan = std::min<uint32_t>(chunkCount, static_cast<uint32_t>(orderLen));
        for (uint32_t i = 0; i < scan; ++i) {
            const uint32_t rawLen = readLe32(rawSizeTable + 4ull * i);
            const uint32_t frameBegin = readLe32(frameOffTable + 4ull * i);
            const uint32_t frameEnd = readLe32(frameOffTable + 4ull * (i + 1ull));
            if (frameEnd <= frameBegin || frameEnd > fileSize || frameBegin < headerSize) continue;

            const size_t decompressed = ZSTD_decompress(
                raw.data(), raw.size(),
                base + frameBegin, static_cast<size_t>(frameEnd - frameBegin));
            if (ZSTD_isError(decompressed) || decompressed != rawLen) continue;

            const uint8_t* text = raw.data();
            const size_t len = decompressed;
            int64_t score = 0;
            for (const auto& term : terms) {
                const size_t occ = countOccurrences(text, len, term);
                if (occ > 0) {
                    score += static_cast<int64_t>(occ) * (1000 + static_cast<int64_t>(term.size()) * 25);
                }
            }
            if (score > 0 && phrase.size() >= 3) {
                const size_t pOcc = countOccurrences(text, len, phrase);
                score += static_cast<int64_t>(pOcc) * 4000;
            }
            if (score > 0) {
                score = score * 1000 / (1000 + static_cast<int64_t>(len) / 8);
                hits.push_back({order[i], score});
            }
        }

        if (hits.empty()) break;

        std::sort(hits.begin(), hits.end(), [](const Hit& a, const Hit& b) {
            if (a.score != b.score) return a.score > b.score;
            return a.chunkId < b.chunkId;
        });
        if (static_cast<jsize>(hits.size()) > limitClamped) hits.resize(static_cast<size_t>(limitClamped));

        result = env->NewLongArray(static_cast<jsize>(hits.size() * 2));
        if (result == nullptr) break;
        std::vector<jlong> flat;
        flat.reserve(hits.size() * 2);
        for (const auto& h : hits) {
            flat.push_back(h.chunkId);
            flat.push_back(h.score);
        }
        env->SetLongArrayRegion(result, 0, static_cast<jsize>(flat.size()), flat.data());
    } while (false);

    ::munmap(mapped, fileSize);
    return result;
}
