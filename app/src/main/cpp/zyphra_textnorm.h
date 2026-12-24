/* Pure C++ pass-through ABI matching Zyphra/zyphra-textnorm (include/zyphra_textnorm.h).
 *
 * On Android, Lexora performs multilingual text normalization (English, Bangla, Arabic)
 * in Kotlin via MultilingualTextNormalizer before invoking JNI, avoiding any Rust
 * cross-compiler dependency in Android NDK and GitHub Actions builds.
 */
#ifndef ZYPHRA_TEXTNORM_H
#define ZYPHRA_TEXTNORM_H

#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct zyphra_textnorm zyphra_textnorm;

zyphra_textnorm *zyphra_textnorm_new(const char *tags, size_t tags_len);
zyphra_textnorm *zyphra_textnorm_new_prepass(const char *tags, size_t tags_len);
zyphra_textnorm *zyphra_textnorm_new_parity(const char *tags, size_t tags_len);
void zyphra_textnorm_delete(zyphra_textnorm *tn);

char *zyphra_textnorm_normalize(const zyphra_textnorm *tn,
                                const char *text,
                                size_t text_len,
                                const char *language,
                                size_t language_len);

char *zyphra_textnorm_collapse_line_breaks(const char *text, size_t text_len);
int zyphra_textnorm_supported(const char *language, size_t language_len);
void zyphra_textnorm_free(char *s);

#ifdef __cplusplus
}
#endif

#endif /* ZYPHRA_TEXTNORM_H */
