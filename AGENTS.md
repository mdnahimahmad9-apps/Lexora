# AGENTS.md — Lexora Architecture & Non-Destructive Rules

> Read this document completely before making **any** change to this repository.

## 1. Repository Overview

- **App Name:** Lexora (`1.5.0-PRISM`, creator: NAHIM)
- **Gradle Namespace / Package:** `com.lexora.app`
- **Android `applicationId`:** `com.lexora.os`
- **SDK Targets:** `minSdk = 30` (Android 11), `targetSdk = 37`, `compileSdk = 37` (minor 1)
- **Toolchain:** Kotlin + Jetpack Compose (Material 3 Expressive, Navigation 3), AGP `9.5.3`, KSP `2.3.15`, JDK 21, Gradle `9.6.0`, CMake `3.22.1`, NDK `30.0.16248370`
- **Key Pre-existing Dependencies:** `androidx.work:work-runtime:2.12.0`, `com.ibm.icu:icu4j:77.1`, `com.google.oboe:oboe:1.11.2`, Room + SQLCipher, Tink, DataStore, CameraX, Glance, Tesseract4Android, ML Kit OCR, PdfBox, MuPDF, OpenCV, ObjectBox, LiteRT / LiteRT-LM, `libs/sherpa-onnx-1.13.8.aar` (fetched by `:app:prepareOfflineAiModels`).
- **Git LFS:** `.apk`, `.onnx`, `.bin`, `.litertlm`, `.traineddata` are tracked via LFS (`.gitattributes`).

## 2. Existing Working Features (DO NOT BREAK)

| Area | Key Files | What Must Keep Working |
| --- | --- | --- |
| **App Entry & Navigation** | `MainActivity.kt`, `ui/LexoraSquircleDesign.kt`, `ui/LexoraDesignSystem.kt`, `ui/LexoraHubModules.kt` | Edge-to-edge UI, splash screen, biometric lock, secure screen shield, 11 tabs (`CORE`, `VOICE`, `AUDIO_DSP`, `BRAIN`, `CALENDAR`, `RAMADAN`, `KNOWLEDGE`, `FINANCE`, `FOCUS`, `SHIELD`, `SYSTEM`), 7 subpages, 7 themes, Bangla/English `tr()` UI. |
| **Notification Listener & Audio Core** | `service/LexoraListenerService.kt`, `engine/MasterAudioPipeline.kt`, `engine/StudioChimeEngine.kt`, `engine/AlarmVolumeLink.kt`, `engine/NativeAudioBridge.kt` | 24/7 notification reading, caller ID, VIP repeats, chimes, haptics, media ducking/pause, alarm-linked volume, independent app volume, screen-off diagnostic test, replay, hands-free reply, BT auto-profiles. |
| **Voice & Text Layer** | `voice/SmartMultilingualVoiceEngine.kt`, `voice/TextNormalizer.kt`, `voice/TtsScriptRouter.kt`, `voice/TtsLanguageRouter.kt`, `voice/NeuralTtsEngine.kt`, `voice/SherpaVoice.kt`, `voice/OwnerVoiceBiometricEngine.kt`, `ui/VoiceSystemTabScreen.kt` | Currently uses Android System TTS persona exclusively (`TtsLanguageRouter.useInternalVoice` returns `false`), Unicode NFC + Arabic BiDi isolation, owner voice biometrics, wake service, speech rate/pitch controls. |
| **Keep-Alive & System Services** | `service/ImmortalKeepAliveService.kt`, `service/IslamicVoiceService.kt`, `service/LexoraVoiceWakeService.kt`, `service/LexoraVolumeAccessibilityService.kt`, `service/LexoraQuickTileService.kt`, `service/HealthWatchdogWorker.kt` | Persistent foreground anchor, exact-alarm Islamic reminders (Sehri/Iftar/5 prayers), mic wake word service, floating volume orb accessibility service, Quick Settings tile, periodic watchdog worker. |
| **Receivers & Widgets** | `receiver/*`, `widget/LexoraWidgetProvider.kt`, `widget/LexoraGlanceWidget.kt`, `agent/BaseLexoraAppFunctionService.kt` | Boot/unlock/package-replace recovery, anti-theft SMS & SIM guard, Device Admin receiver, classic & Glance widgets, AppFunctions service. |
| **Calendar, Ramadan & Knowledge** | `calendar/*`, `books/*`, `ai/LiteRtLmRouter.kt`, `data/*`, `security/*` | Triple calendar (Gregorian/Bangla/Hijri), OCR import, Islamic reminder scheduling, offline book search (FTS5 + sqlite-vec + Model2Vec), encrypted DataStore & Keystore crypto. |
| **Native C++ (`app/src/main/cpp/`)** | `CMakeLists.txt`, `lexora_core.cpp`, `lexora_oboe_engine.cpp`, `lexora_wake_dsp.cpp`, `onnx_embed.cpp`, `sqlite_vec_bridge.cpp`, `third_party/{zstd,sqlite,sqlite_vec,onnxruntime}` | `liblexora_oboe.so` (Oboe DSP + wake DSP) and `liblexora_core.so` (zstd + sqlite3 + sqlite-vec + embeddings). |
| **Device Memory Guard** | `device/MemoryGuard.kt`, `device/DeviceCapabilityManager.kt` | `ComponentCallbacks2` listener releasing heavy engines on low RAM. |
| **Existing Unit Tests** | `app/src/test/java/com/lexora/app/*` | `ApexEdgeUnitTest`, `LexoraCoreUnitTest`, `Model2VecUnitTest`, `SmartVoiceEngineUnitTest`. |

## 3. Strict Non-Destructive Rules

1. **NEVER delete, overwrite, or disable** any existing working feature, UI screen, Compose tab/subpage, service, receiver, widget, shortcut, theme, or native library (`lexora_core`, `lexora_oboe`).
2. **NEVER remove existing permissions** in `AndroidManifest.xml` (except preserving `AD_ID` removal). Do not break `MainLauncherAlias` or `StealthLauncherAlias`.
3. **NEVER bundle large model weights (`.gguf`) inside the APK.** Keep APK size lean; download weights post-install into `context.filesDir/zonos_models/`.
4. **Always preserve existing System TTS fallback.** `ZonosNotificationEngine` must be strictly additive and opt-in/fallback-safe: if GGUF weights are missing, RAM is low, or native inference fails, notifications MUST continue to be spoken through Android `TextToSpeech` with zero loss.
5. **Respect `arm64-v8a` only** for native ZONOS3-Mini GGUF builds (do not re-add `armeabi-v7a` to ZONOS3 native CMake targets).
6. **Follow strict CI-first testing.** The repository owner tests on an Android phone (no PC/laptop). Always keep `.github/workflows/build.yml` green so every push produces a downloadable `arm64-v8a` debug `.apk` artifact.
7. **Keep edits minimal and phased.** Do not mix multiple phases in one commit; stop for review and APK test after each phase.
8. **Use ONLY verified upstream Zyphra `ZONOS3-Mini` artifacts.** Never invent fake filenames, fake URLs, or mock inference libraries.
9. **Keep `LexoraPrefs` backward compatible.** Never rename or repurpose existing `SharedPreferences` keys.

## 4. Verified ZONOS3-Mini Architecture (`Zyphra/ZONOS3-Mini`, Apache 2.0)

- **Weights Repo:** `https://huggingface.co/Zyphra/ZONOS3-Mini` (`resolve/main/gguf/`)
- **Runtime Reference:** `https://github.com/Zyphra/ZONOS3-Mini` (`servers/ggml`)
- **Required GGUF Set (~1.16 GB total, downloaded to `context.filesDir/zonos_models/`):**
  1. `backbone-ptq.gguf` (~663 MB) — 886M latent MoE / ~100M active per token backbone (Q4_0 routed experts, Q8_0 GDN/attention mixers, embedded SuperBPE-8192 tokenizer).
  2. `zac-keep2.gguf` (~450 MB) — ZAC-1 causal `keep2_plain` multi-resolution iSTFT decoder (44.1 kHz mono output).
  3. `spk-encoder.gguf` (~45 MB) — MECT-B2 + ASTP speaker encoder extracting a 192-d speaker embedding vector.
- **Audio Format:** 15 Hz codec frames (10 × 4,096 codebooks, hop size 2,940 samples) → 44,100 Hz mono 16-bit PCM.
- **Permission Note:** `android.permission.INTERNET` is enabled strictly for post-install GGUF model downloading (with user trigger and optional Wi-Fi-only constraint). `AD_ID` remains removed; core notification reading remains 100% offline.

## 5. Phased Upgrade Roadmap

- **Phase 0 + Phase 1 (Current):** Repo audit, `AGENTS.md`, `.github/workflows/build.yml` (debug `arm64-v8a` APK builder), Gradle `arm64-v8a` + Manifest `largeHeap` / `INTERNET` / `FOREGROUND_SERVICE_DATA_SYNC`, and Resumable GGUF Model Downloader (`WorkManager` + UI card in Voice Studio).
- **Phase 2:** `MultilingualTextNormalizer` (ICU4J NFC, Bangla কার/ফলা + Arabic Harakat protection, unified mixed-script prompts, number/time/date/currency/abbreviation expansion) + Kotlin unit tests.
- **Phase 3:** Locale-Aware System TTS Auto-Sampler (`tts.defaultVoice` monitor, `synthesizeToFile()` 5–8s calibration WAV generator `ref_system_voice.wav`).
- **Phase 4:** Native C++/JNI Integration (`libzonos_jni.so` wrapping `ggml`/`ZONOS3` + `spk-encoder.gguf` -> `target_speaker_emb.bin` + `backbone-ptq.gguf` + streaming `zac-keep2.gguf` -> `AudioTrack` `MODE_STREAM` 44.1 kHz mono).
- **Phase 5:** `ZonosNotificationEngine` singleton queue manager, `ActivityManager.MemoryInfo` RAM guard, `onTrimMemory()` hook in `MemoryGuard`, integration with `LexoraListenerService`, idle unload, and seamless Android System TTS fallback.
