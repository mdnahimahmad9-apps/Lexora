<div align="center">

# Lexora

### The Offline, Privacy-First Smart Assistant for Android

**Designed & Engineered by [NAHIM](https://github.com/mdnahimahmad9)**

[![Version](https://img.shields.io/badge/version-1.5.0--PRISM-FF8A2B?style=for-the-badge)](https://github.com/mdnahimahmad9-apps/Lexora/releases)
[![Platform](https://img.shields.io/badge/Android-11%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://www.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Offline](https://img.shields.io/badge/Offline-Default-3DDC84?style=for-the-badge)](#-privacy--security)
[![License](https://img.shields.io/badge/license-Private%20%2F%20All%20Rights%20Reserved-94A3B8?style=for-the-badge)](#-license)

</div>

---

## About

**Lexora** is an offline-first smart assistant for Android. It speaks with you, reads your notifications, manages your day, protects your device, and reminds you of Ramadan and prayer times on your phone. Online calendar and online speech are optional and OFF by default; the network is used only when you turn them on.

Lexora is built as a product, not a demo: fast, modern, smooth, privacy-first, and designed to be left alone once installed.

> **Creator:** NAHIM — Founder & Lead Developer  
> **GitHub:** [@mdnahimahmad9](https://github.com/mdnahimahmad9)

---

## Highlights

| System | What it does |
| --- | --- |
| **Pulse** | Voice controls, quick actions, smart profiles, live audio core, 5-second screen-off test, mute and replay. |
| **Voice** | 24/7 voice wake, Bangla / Arabic / English speech, caller name, quick reply, owner voice lock and TTS voice browser. |
| **Studio** | Independent app-only volume, floating volume logo, parametric EQ, pre-amp boost, spatial stereo, night whisper mode. |
| **Mind** | On-device cognitive engine, message understanding, smart summaries and hands-free replies. |
| **Apex Calendar** | Deterministic Gregorian + Bangla + Hijri dates computed on device in SQLite, photo scan with a mandatory Verify & Edit Grid, red holiday flags, voice date answers. |
| **Knowledge** | Offline book library (PDF, EPUB, TXT, JSON), tri-hybrid FTS5 + sqlite-vec + rank-fusion search, verbatim answers with book, chapter and page. |
| **Ledger** | Finance, OTP and sensitive-message protection with encrypted storage. |
| **Flow** | Pomodoro focus sessions and daily routine automation. |
| **Guard** | Anti-theft, intruder camera, SIM-swap guard, device admin lock and Titanium Vault. |
| **System** | Theme studio, OLED pure black, biometric lock, encrypted backup, analytics and creator credits. |
| **Smart Device Center** | Brand and OS detection (Xiaomi/Redmi, Samsung, Pixel, OnePlus, OPPO, realme, vivo, Huawei, HONOR, Nothing and more), per-brand autostart and battery pages, phone readiness checklist and Android 12–17 feature status. |

---

## Key Features

### Automatic Islamic Voice Reminders
- **Sehri:** Arabic dua at Sehri start, 15-minute countdown, and a beautiful Bangla announcement with a call to go to the mosque for Fajr.
- **Iftar:** Long, calm reminders one hour and thirty minutes before, authentic Arabic dua at Iftar time, and a Bangla announcement with a call to go to the mosque for Maghrib.
- **Prayers:** 15 minutes before, at prayer time, and a gentle follow-up after — for all five daily prayers, with a special Jumu'ah reminder on Friday.
- Works with the **screen off** and the **app closed** using exact alarms and a dedicated background voice service.
- **Per-feature switches** for every reminder, plus a master switch.
- Calm male voice is used **only for Bangla and Arabic**; all other languages follow the phone's default TTS voice.
- Voice questions work anytime: *"আজ ইফতার কখন"*, *"আজ সেহরি কখন"*, *"রমজান ক্যালেন্ডার বল"*, *"নামাজের সময় বল"*.

### Triple Calendar with Photo Import & Offline/Online Source
- Import an English, Bangla or Hijri calendar from **photo, PDF, CSV or JSON**.
- Position-aware OCR pairs each Bangla and Arabic number with the English date cell beside it, even when OCR reads the lines in mixed order. The month-wide day sequence is checked, so a single misread number (for example Arabic 9 read as 10) is corrected from the rest of the month.
- Choose the date source: **Offline** (phone calculation, no internet), **Online** (Bangladesh calendar website) or **Auto** (try online first, fall back to offline). Imported photo/file dates always have first priority.
- Encrypted photo vault (AES-256 via Android Keystore) with optional Hijri anchor and day-offset adjustment.
- Answers date questions by voice in Bangla or English.

### Independent App Volume
- Lexora has its **own volume**, separate from the phone's media, ring and alarm volume.
- A floating **Lexora logo** stays on top of the home screen and lock screen.
- **Tap the logo** to open one vertical, colored slider that changes only the Lexora app volume.
- Drag the logo up or down to move it. The phone's volume keys are never intercepted.

### Privacy & Security
- **Offline by default** — the calendar source starts in Offline mode and online speech starts OFF, so nothing leaves the phone until you turn an online option on.
- **Optional online calendar** — when you pick Online or Auto, the app fetches today's Bangla/Hijri date from the Bangladesh calendar website and keeps it in an encrypted local cache. If the network fails, the app uses the offline calculation.
- **No ads or tracking** — the advertising ID permission is removed at manifest level.
- **AES-256 / SQLCipher / Hardware Keystore** encryption for local vaults and backups.
- **Direct Boot** aware security core.
- Biometric lock with hardware-backed crypto verification.
- Lock-screen privacy shield, screenshot protection and stealth launcher disguise.

### Voice System
- Offline, closed-domain voice assistant for calendar, Ramadan, prayer, device and system commands.
- Gapless chunked audio pipeline with C++ Oboe / NEON DSP.
- On-device speech recognition and owner-voice biometric lock.
- 24/7 always-on voice wake with pocket double-shake backup.

---

## Interface

- **10 system tabs** in a scrollable bottom capsule dock — pinned to the very bottom, with full edge-to-edge inset handling so content is never covered.
- **Wide screens** use a side rail layout.
- Modern Material 3 Expressive motion, squircle cards, glass surfaces and 7 color themes (Solar Ember default).
- Full **Bangla and English** interface.

---

## Tech Stack

- **Language:** Kotlin
- **UI:** Jetpack Compose, Material 3 Expressive, Navigation 3
- **Audio:** C++ Oboe + NEON DSP, Android `TextToSpeech`, offline speech engine
- **On-device OCR:** ML Kit Text Recognition + Tesseract (Bangla, Arabic, English)
- **Storage:** SQLCipher, Encrypted DataStore, Android Keystore
- **Background:** Foreground services, exact alarms, boot/time-change recovery receivers
- **Min SDK:** Android 11 (API 30) · **Target:** Latest Android (API 37)

---

## Build

Lexora is built automatically with **GitHub Actions**.

1. Open the **Actions** tab of this repository.
2. Run the latest successful workflow (or push a commit to `main`).
3. Download the artifact **`lexora-prism-apks`**.
4. Extract it and install **`app-arm64-v8a-release.apk`** on your Android phone.

### Required phone permissions
For the full experience, allow:
- Notification access
- Accessibility service (**Lexora Volume Orb**) for the floating volume logo
- Microphone (voice wake)
- Exact alarms (automatic Islamic reminders)
- Battery optimization exemption (24/7 reliability)
- Bangla and Arabic TTS voices in **Settings → Accessibility → Text-to-speech** for the best pronunciation

---

## Changelog

### v1.5.0-PRISM — Exact Calendar Matching + Offline/Online/Auto Source

- **Calendar OCR rebuilt with word positions:** Tesseract now returns the pixel box of every word. Each Bangla and Arabic number is matched to the English date cell on its left in the same row, so RTL/mixed OCR order and an Arabic column shifted by one cell no longer give a wrong date.
- **Self-checking dates:** day columns must run 1,2,3... forward. A single wrong value (for example Arabic 9 read as 10 on 19 December) is dropped and rebuilt from the month's majority day offset (9 Rajab 1448 for 19 Dec 2026).
- **Offline / Online / Auto calendar source** in the Calendar screen: Offline uses only the phone; Online fetches the Bangladesh Bangla + Hijri date; Auto tries online first and falls back to offline. Photo/file imports keep first priority in every mode. The online source is OFF by default and cached encrypted.
- Added `INTERNET` permission for the optional online calendar only; offline mode does not use it.
- New tests cover the 19 Dec 2026 printed grid with Bangla 4 Poush and Arabic 9 Rajab, a misread Arabic 10 correction, and the online JSON response.

### v1.4.0-PRISM — Smart Device Center for All Brands, Android 12 → 17

- New **Smart Device Center** in the System tab: detects your phone brand and OS skin (MIUI / HyperOS, One UI, Pixel, OxygenOS / ColorOS, OriginOS, HarmonyOS, MagicOS, Nothing OS and others), Android version, RAM, CPU cores and performance tier.
- Opens the correct **autostart / battery protection** page for Xiaomi, Samsung, Google, OnePlus, OPPO, realme, vivo / iQOO, Huawei, HONOR, ASUS and Transsion phones, with app-info fallback.
- Phone readiness checklist with live status: notification access, unrestricted battery, exact alarm, notifications, accessibility and microphone — each with a one-tap fix.
- Android 12 → 17 feature status card for the current phone.
- One APK supports Android 11 (API 30) up to Android 17 (API 37); Redmi Note 10 on Android 12 is fully supported.
- iPhone uses iOS and cannot install Android APKs. Closed brand services (Samsung DeX, Bixby, Pixel Now Playing and similar) cannot be controlled by third-party apps.

### v1.3.0-PRISM — Column-Safe Calendar OCR, Edge Arrow, Android 11+

- Calendar OCR now reads Bangla and Hijri day columns separately, checks the 1..31 day order, swaps columns back if OCR mixed them, and drops a single misread day so the whole month is filled from the correct anchor.
- Printed month-grid fallback reads the day columns straight from the OCR number stream (row or column layout).
- New unit tests use the December 2026 printed calendar (19 Dec = 4 Poush 1433, 9 Rajab 1448).
- Visible "Lexora" strings renamed to "Lexora" (backup files `.lexora`, default secret `#LEXORA99`; old `.lexora` backups and `#LEXORA99` still open).
- Volume control is now a small edge arrow, hidden by default: tap it to open the slider, drag it up/down, it hides again with the slider.
- Voice training list is marked optional; added "Clear All Training". Optional online speech recognition switch (OFF by default; nothing leaves the phone when off).
- Minimum Android lowered to 11 (API 30) so Redmi Note 10 and other Android 11 phones can install it.

### v1.2.0-PRISM — Smart Calendar OCR & Phone TTS
- **Calendar photo/file reader rebuilt for Bangla and Arabic:** every photo or PDF now runs the Bangla+Arabic+English reader (Tesseract best models) in addition to the Latin reader, with auto-rotation, upscale and contrast clean-up.
- Reads trilingual grids (English + Bangla + Arabic columns), Bangla month pages and Hijri month pages; dates are matched for the whole month and stored, so today's Bangla and Arabic dates show correctly and stay after re-import.
- Text calendar files (`.txt`) in Bangla/Arabic/English now import with the same reader.
- **Voice system follows the phone's own TTS everywhere.** The separate English / বাংলা / العربية switches are removed. Pick up to 3 voices (male or female, any language) from the in-app TTS voice browser; each language speaks with the picked voice for that language, everything else uses the phone's default TTS voice.
- The app's internal offline neural voice is off by default and only runs for Bangla when turned on.

### v1.1.0-PRISM — Peak Performance
- Lifecycle-aware state collection in every screen: live audio, telemetry and history streams stop when the app is in the background, so the app uses less battery and stays smooth.
- Bengali system labels for widgets, app shortcuts and the volume orb description.
- Per-app language support: the app language can be changed from Android system settings, and the in-app language toggle also updates shortcut and widget labels.
- Keyboard-safe layout: text fields stay visible when the keyboard opens.

### v1.0.5-PRISM — Final Polish
- Unified the **Lexora** brand across every screen, notification, quick tile, widget, voice line, exported file name and backup.
- Bangla and English now cover the background notification, quick tile, widget status, shortcut messages and screen-off test voice.
- Wake word also accepts **"Hey Lexora"** / **"Lexora"** (Bangla and English), while old trained words still work.
- Core header shows the live version tag; cleaned unused code and updated the README.

### v1.0.4-PRISM
- Fixed calendar photo import: matched days now fill the entire month, so today's Bangla and Hijri dates appear and voice answers work.
- New independent app volume system: floating Lexora logo on home and lock screen with a vertical colored app-volume slider. Old hardware-key volume panel removed.
- Bottom tab dock pinned to the very bottom with proper content insets — no screen content is covered.
- Bangla and Arabic voices use the calm male voice; all other languages follow the phone's TTS default voice.
- Professional README and creator branding for **NAHIM** in the app and documentation.

### v1.0.3-PRISM
- Automatic Sehri, Iftar and five daily prayer voice reminders with per-feature switches.
- Authentic Arabic duas and Bangla announcements.
- Background voice service with exact-alarm scheduling.

### v1.0.2-PRISM
- Bangla/Arabic calendar tiles, Ramadan tab with photo/PDF import, and voice answers.
- Calendar OCR crash fix.

---

## Creator

<div align="center">

**NAHIM**  
*Founder & Lead Developer — Lexora*

Built with care, for privacy and peace of mind.

</div>

---

## License

Copyright © 2026 **NAHIM**. All rights reserved.  
This is a private project. Unauthorized copying, redistribution or commercial use is not permitted without written permission from the creator.
