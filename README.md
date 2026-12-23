# Lexora

**Offline voice · Calendar · Books** — a 100% offline Android app that reads
notifications and answers questions in Bangla, Arabic and English with the
phone's own system TTS voice, reads printed triple calendars (English + Bangla +
Hijri) from photos or PDFs, and answers questions from your own book library.

No internet permission is requested. Everything is stored on the phone.

---

## What is inside

### 1. Voice system (system TTS only — no extra neural TTS)
| Piece | File | What it does |
|---|---|---|
| Engine gateway | `voice/LexoraVoiceEngine.kt` | Owns the single Android `TextToSpeech` engine, speaks queued script chunks, exposes state to Compose. |
| One-voice lock | `LexoraVoiceEngine.resolveVoice()` | Keeps the selected system voice for every language. `Smart` mode uses the locked voice wherever the engine supports the language, else the closest offline voice of the same engine with the same rate/pitch. `Force` mode sends every language to the locked voice. |
| Script router | `voice/TtsScriptRouter.kt` | Splits mixed text by Unicode script (Bangla U+0980–09FF, Arabic U+0600–06FF + presentation forms, Latin) and keeps digits/punctuation with the right language chunk. |
| Zero-touch capture | `voice/ReferenceSampler.kt` | Renders a 5–7 s calibration sentence with `synthesizeToFile()` into `ref_system_voice.wav` — no microphone — and measures pitch (autocorrelation), brightness and loudness. Re-captures automatically when the system voice changes. |
| Text normaliser | `voice/TextNormalizer.kt` | ICU4J NFC (fixes broken `ে + া → ো`), Arabic BiDi isolates (`U+2067 … U+2069`), abbreviation/time/currency expansion, markdown & emoji removal. |
| Notification reader | `service/LexoraNotificationService.kt` | Reads new notifications with the locked voice, de-duplicates, skips media/own notifications. |
| Hands-free questions | `service/LexoraAssistantService.kt`, `voice/SherpaVoice.kt` | Foreground microphone service. **Silero VAD** finds speech start/stop and **Sherpa-ONNX streaming Zipformer** transcribes fully offline (bundled Bangla, Arabic and English models in `assets/sherpa`). Routes the question to the calendar or book reasoner and speaks the answer. |

> **Note on timbre:** Android's `TextToSpeech` API has no cross-language voice
> cloning. Lexora locks the selected system voice and keeps rate/pitch, so the
> character stays the same; on engines whose voice only covers one language,
> Smart mode falls back to that engine's closest offline voice. The reference
> WAV + fingerprint is captured for every voice change, so a neural tone-colour
> converter can be attached later without touching the routing layer.

### 2. Calendar (classic + autonomous pipeline)
| Piece | File | What it does |
|---|---|---|
| Triple date math | `calendar/TripleDateEngine.kt` | Bangla Academy revised 2019 calendar (Boishakh–Ashwin 31, Kartik–Magh 30, Falgun 29/30, Choitro 30; 1 Boishakh = 14 April), Hijri via Umm al-Qura with a ±2 day user offset, digits, ordinals, weekdays in three languages. |
| Autonomous ingest | `calendar/CalendarImporter.kt`, `calendar/CalendarImageOps.kt` | Image/PDF → **MuPDF** renders PDF pages at high resolution → **OpenCV** deskew (Hough lines + warpAffine), HSV red-ink mask and grid cell boxes → Tesseract OCR (`ben+ara+eng`, bundled in assets) → spatial parser → SQLite. |
| Grid parser | `calendar/CalendarGridParser.kt` | Clusters tokens into cells; biggest English number = English day, small Bangla and Arabic-Indic numbers = Bangla/Hijri days; red ink = holiday; bottom legend → holiday name; second month from header starts where the small day becomes 1; missing cells healed from the formula (printed values always win). |
| Store | `calendar/CalendarStore.kt` | SQLite (§ days per month, unique date), imported month replaces previous import. |
| Reasoner | `calendar/CalendarReasoner.kt` | Resolves আজ / কাল / পরশু / আগামী শুক্রবার / specific dates / “এই মাসে কবে ছুটি” and answers in natural sentences with English, Bangla and Hijri dates plus holiday names. Fixed national holidays are built in. |

### 3. Books (offline hybrid search)
| Piece | File | What it does |
|---|---|---|
| Import | `books/BookImporter.kt` | PDF (**MuPDF** `StructuredText`, per-page), EPUB (OPF spine), TXT and JSON → sanitised text → ~1100-character paragraph chunks with book/chapter/page labels. |
| Sanitizer | `books/BookSanitizer.kt` | NFC, Arabic NFKC for Arabic runs only (harakat kept), zero-width/control removal, partial Bijoy legacy map. |
| Store | `books/BookStore.kt`, `books/BookVector.java`, `books/VectorStore.java`, `books/VectorIndex.kt` | SQLite: books, chunks, FTS5 (bm25, unicode61; FTS4 fallback). **ObjectBox 5.4** with an `@HnswIndex` vector field stores the chunk embeddings for fast nearest-neighbour search. |
| Embeddings | `books/NeuralEmbedder.kt`, `books/WordPieceTokenizer.kt`, `books/OrtBridge.kt`, `cpp/onnx_embed.cpp` | **ONNX Runtime** (the same `libonnxruntime.so` that Sherpa-ONNX ships) runs `paraphrase-multilingual-MiniLM-L12-v2` (int8, 118 MB) fully offline — one shared vector space for Bangla, Arabic and English, so paraphrases and other-language questions still match. Loaded in the background; search falls back to FTS5 + hashed vectors while it loads. |
| Hybrid ranker | `books/HybridSearch.kt` | Reciprocal Rank Fusion of FTS5 rank + ObjectBox HNSW cosine rank + native Zstd/mmap phrase rank; snippet builder. |
| Native core | `cpp/lexora_core.cpp`, `cpp/third_party/zstd` | C++20 JNI with **Zstandard 1.5.7** compiled in: writes the chunk index as 128 KiB Zstd frames, `mmap`s the `.zst` file and decompresses one frame at a time on search; ASCII/UTF-8 term frequency + phrase bonus. |
| Dialog framer | `books/BookReasoner.kt` | Picks the best sentences and answers like a speaker: “«বইয়ের নাম» বইয়ের ১২ পৃষ্ঠা অনুযায়ী, …” with related reference. |

### 4. UI
Jetpack Compose, Material 3, custom Lexora theme:
- Animated aurora background, glass cards with gradient borders.
- Home dashboard (today's triple date, quick actions, latest answer).
- Voice studio (voice picker, lock mode, rate/pitch, three-language samples, capture card, notification reader, hands-free ask).
- Calendar (today card, month grid with three dates per cell, holiday tint, import report, ask box).
- Library (book shelf, import, ask with sources and RRF scores).
- Settings (language, TTS settings, notification access, data, about).

---

## Build

Requirements: JDK 21, Android SDK platform 37.1, build-tools 37.0.0, NDK 30.0.16248370, CMake 4.4.5.

```bash
export JAVA_HOME=/path/to/jdk21
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleDebug        # debug APK
./gradlew assembleRelease      # release APK (debug key unless lexora-release.jks + env keys are set)
./gradlew testDebugUnitTest    # pure-JVM unit tests
```

- Output: `app/build/outputs/apk/debug/app-debug.apk` (arm64-v8a, ~643 MB with the bundled OCR data, Sherpa models and the neural embedder).
- Third-party native components: OpenCV 4.14 (`org.opencv:opencv`), MuPDF 1.27 (`net.timelegend.mupdf:fitz`, AGPL — check its licence for your release), ObjectBox 5.4 (`io.objectbox:objectbox-android`), Sherpa-ONNX 1.13.8 (`app/libs/sherpa-onnx-1.13.8.aar`), Zstandard 1.5.7 (source in `cpp/third_party/zstd`), and the ONNX Runtime 1.28.2 that the Sherpa AAR ships (no second copy).
- The `prepareOcrAssets` Gradle task downloads `eng/ben/ara.traineddata` from
  tesseract-ocr/tessdata_fast into `app/src/main/assets/tessdata` once, so the
  APK works with no internet on the phone.
- CI: `.github/workflows/build_apk.yml` builds and uploads the release APK.

## Project layout

```
app/src/main/java/com/lexora/app/
  MainActivity.kt            single activity, 5 tabs, file pickers, permissions
  LexoraApp.kt               init prefs, voice engine, PDFBox, channels
  data/                      LexoraPrefs, HijriPrefs
  voice/                     LexoraVoiceEngine, TtsScriptRouter, TextNormalizer, ReferenceSampler
  calendar/                  TripleDateEngine, CalendarGridParser, CalendarImporter, CalendarStore, CalendarReasoner
  books/                     BookModels, BookSanitizer, BookImporter, BookStore, HashingEmbedder, NeuralEmbedder, WordPieceTokenizer, OrtBridge, HybridSearch, NativeCore, BookReasoner
  service/                   LexoraNotificationService, LexoraAssistantService, AssistantBus
  ui/                        Components, HomeScreen, VoiceScreen, CalendarScreen, BooksScreen, SettingsScreen, theme/
app/src/main/cpp/            CMakeLists.txt, lexora_core.cpp
app/src/test/java/...        LexoraCoreUnitTest.kt
```

## Privacy & permissions
- No `INTERNET` permission.
- Microphone only while a hands-free question is being asked (on-device recognition only).
- Notification access is optional (reader).
- Library, calendar imports and voice fingerprint stay in app-private storage.
