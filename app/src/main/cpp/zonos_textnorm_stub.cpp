// Pure C++ pass-through implementation of the zyphra-textnorm C ABI.
// Lexora's MultilingualTextNormalizer (Kotlin, Phase 2) already performs full
// ICU4J NFC + English/Bangla/Arabic normalization prior to entering native code.

#include "zyphra_textnorm.h"

#include <cstdlib>
#include <cstring>
#include <string>

struct zyphra_textnorm {
    int stub_tag;
};

namespace {

char * dup_cstr(const std::string & s) {
    char * out = static_cast<char *>(std::malloc(s.size() + 1));
    if (!out) return nullptr;
    if (!s.empty()) std::memcpy(out, s.data(), s.size());
    out[s.size()] = '\0';
    return out;
}

bool is_ascii_ws(unsigned char c) {
    return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\v';
}

bool is_non_space_ascii_ws(unsigned char c) {
    return c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\v';
}

// Replaces every whitespace run containing a line break, tab, or other non-space
// ASCII whitespace character with a single plain ASCII space ' '.
std::string collapse_line_breaks_impl(const char * text, size_t len) {
    if (!text || len == 0) return {};
    std::string out;
    out.reserve(len);
    size_t i = 0;
    while (i < len) {
        const auto c = static_cast<unsigned char>(text[i]);
        if (is_ascii_ws(c)) {
            const size_t start = i;
            bool has_special = false;
            while (i < len && is_ascii_ws(static_cast<unsigned char>(text[i]))) {
                if (is_non_space_ascii_ws(static_cast<unsigned char>(text[i]))) {
                    has_special = true;
                }
                ++i;
            }
            if (has_special) {
                out.push_back(' ');
            } else {
                out.append(text + start, i - start);
            }
        } else {
            out.push_back(text[i]);
            ++i;
        }
    }
    return out;
}

} // namespace

extern "C" {

zyphra_textnorm * zyphra_textnorm_new(const char * /*tags*/, size_t /*tags_len*/) {
    auto * tn = static_cast<zyphra_textnorm *>(std::malloc(sizeof(zyphra_textnorm)));
    if (tn) tn->stub_tag = 0;
    return tn;
}

zyphra_textnorm * zyphra_textnorm_new_prepass(const char * tags, size_t tags_len) {
    return zyphra_textnorm_new(tags, tags_len);
}

zyphra_textnorm * zyphra_textnorm_new_parity(const char * tags, size_t tags_len) {
    return zyphra_textnorm_new(tags, tags_len);
}

void zyphra_textnorm_delete(zyphra_textnorm * tn) {
    std::free(tn);
}

char * zyphra_textnorm_normalize(const zyphra_textnorm * /*tn*/,
                                 const char * text,
                                 size_t text_len,
                                 const char * /*language*/,
                                 size_t /*language_len*/) {
    // Pass-through with line-break collapsing; Kotlin MultilingualTextNormalizer
    // handles English/Bangla/Arabic normalization before calling JNI.
    return dup_cstr(collapse_line_breaks_impl(text, text_len));
}

char * zyphra_textnorm_collapse_line_breaks(const char * text, size_t text_len) {
    return dup_cstr(collapse_line_breaks_impl(text, text_len));
}

int zyphra_textnorm_supported(const char * /*language*/, size_t /*language_len*/) {
    return 0;
}

void zyphra_textnorm_free(char * s) {
    std::free(s);
}

} // extern "C"
